package com.coflnet.ahflipper;


import com.coflnet.flipper.trading.ScreenUtil;
import com.coflnet.profit.ProfitTracker;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

public final class AhBidMacro {
    private static final int MAX_PAGES = 32;
    private static final int MAX_TRACKED = 50;
    private static final long RECENT_TTL_MS = 10 * 60_000L;
    private static final Map<String, Tracked> TRACKED = new ConcurrentHashMap<>();
    private static final Map<String, Long> RECENT = new ConcurrentHashMap<>();
    /**
     * Auctions the detailed valuation rejected, with the bid they were checked at. The same
     * auction at the same bid is not analysed again for a while: before, the same few
     * unprofitable auctions (Guardian pet 397 times a day) used up the analysis budget of every
     * scan and new, good auctions were never looked at.
     */
    private static final Map<String, long[]> REJECTED_AT_BID = new ConcurrentHashMap<>();
    private static final long REJECTED_TTL_MS = 10 * 60_000L;
    /** Auctions of one item type analysed per scan (was 1: one bad pet hid all others). */
    private static final int PER_TAG = 3;
    private static final Map<String, String> REBID_COMMANDS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> REBID_ATTEMPTS = new ConcurrentHashMap<>();
    private static final List<ScoredCandidate> PENDING_BIDS = new ArrayList<>();
    private static volatile boolean running;
    private static volatile Thread worker;
    private static volatile boolean rebidRequested;
    /**
     * Set by an outbid chat message. Stays set while the flipper is busy (e.g. a
     * listing that is already running is allowed to finish), and forces a fresh
     * check of every tracked auction as soon as it is free again.
     */
    private static volatile boolean outbidCheckPending;
    private static volatile long lastScanAt;
    private static volatile long lastOutbidAt;
    private static volatile BidAttempt pendingBid;
    private static volatile int generation;
    private static volatile long lastBusyReportAt;
    private static volatile long rebidNotBefore;
    private static volatile long lastAuctionViewClosedAt;
    private static volatile boolean pendingBidWork;
    private static final long AUCTION_VIEW_SETTLE_MS = 350L;
    private static final int MAX_REBID_ATTEMPTS = 4;

    private AhBidMacro() {
    }

    private static final class Tracked {
        final String uuid;
        final String tag;
        final String name;
        volatile long bid;
        volatile long value;
        volatile long end;
        volatile int listingTries;
        volatile boolean claimed;
        volatile boolean refunded;
        /**
         * Outbid in chat after our last bid (cleared only by a new bid of ours). The chat is the
         * truth: the API often still showed us as highest bidder for a minute, which cleared the
         * rebid and showed "Highest bidder" in the panel.
         */
        volatile boolean outbid;
        /** The new highest bid from the outbid message (our bid + "outbid you by X"), 0 = unknown. */
        volatile long outbidHighest;
        /** Matching items in the inventory when the bid was placed. */
        final int inventoryBaseline;

        private Tracked(String uuid, String tag, String name, long bid, long value, long end) {
            this.inventoryBaseline = AhScreenUtil.countInventoryMatches(tag, name);
            this.uuid = uuid;
            this.tag = tag;
            this.name = name;
            this.bid = bid;
            this.value = value;
            this.end = end;
        }
    }

    private record Candidate(AhMarketData.ActiveAuction auction, long nextBid,
                             double profitPercent, long marketValue) {
    }

    private record ReportRow(String name, String tag, String uuid, long end, long bid,
                             long value, double profit, double score, String reason) {
    }

    private record ScoredCandidate(AhMarketData.AuctionDetails details, long nextBid,
                                   AhAnalyzer.Result result) {
    }

    public static void init() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) {
                onChat(message);
            }
        });
        ClientReceiveMessageEvents.ALLOW_GAME.register((message, overlay) -> {
            if (overlay || message == null) {
                return true;
            }
            String text = ScreenUtil.cleanName(message.getString());
            if (!isPremiumBidRestriction(text)) {
                return true;
            }
            System.out.println("[AH-Flipper] Premium-Auktionsmeldung aus dem Chat gefiltert: "
                    + text);
            return false;
        });
    }

    /**
     * "You cannot bid on this auction because the creator is a Premium member."
     * Hiding this line keeps the bot chat clean; it is not actionable for us.
     */
    static boolean isPremiumBidRestriction(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("premium")
                && (lower.contains("auction") || lower.contains("bid")
                || lower.contains("outbid"));
    }

    public static boolean isRunning() {
        return running;
    }

    static boolean hasPendingWork() {
        return pendingBidWork || !REBID_COMMANDS.isEmpty();
    }

    public record BidView(String uuid, String tag, String name, long ownBid,
                          long estimatedValue, long end, String status) {
    }

    public static List<BidView> bidsView() {
        long now = System.currentTimeMillis();
        List<BidView> result = new ArrayList<>();
        for (Tracked tracked : TRACKED.values()) {
            if (tracked.end > 0 && now - tracked.end > 30_000L) {
                continue;
            }
            if (AhFlipperMod.CONFIG.isBlockedItem(tracked.tag, tracked.name)) {
                continue;
            }
            String status = tracked.end > 0 && tracked.end <= now
                    ? "ENDED"
                    : tracked.outbid || REBID_COMMANDS.containsKey(uuidKey(tracked.uuid))
                    ? "OUTBID" : "HIGHEST";
            result.add(new BidView(tracked.uuid, tracked.tag, tracked.name,
                    tracked.bid, tracked.value, tracked.end, status));
        }
        result.sort((first, second) -> Long.compare(first.end(), second.end()));
        if (result.size() > 5) {
            return new ArrayList<>(result.subList(0, 5));
        }
        return result;
    }

    public static void start() {
        if (running) {
            return;
        }
        AhProtectedBidders.warmUp();
        Thread previous = worker;
        if (previous != null && previous.isAlive()) {
            previous.interrupt();
            try {
                previous.join(2000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        int gen = ++generation;
        running = true;
        lastScanAt = 0;
        REBID_COMMANDS.clear();
        REBID_DUE.clear();
        PENDING_BIDS.clear();
        pendingBidWork = false;
        System.out.println("[AH-Flipper] Bid-Macro gestartet (SkyBlock="
                + ScreenUtil.onSkyBlock() + ")");
        Thread thread = new Thread(() -> loop(gen), "skycofl-ah-bid-macro");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
        AhFlipperMod.message("\u00a76[AH-Flipper] \u00a7aBid macro active \u00a77(target \u00a7f"
                + String.format(Locale.US, "%.0f", AhFlipperMod.CONFIG.bidMacroMinProfitPercent)
                + "%\u00a77, \u00a7f" + AhFlipperMod.CONFIG.bidMacroMaxRemainingMinutes
                + " min\u00a77).");
    }

    public static void stop() {
        if (!running) {
            return;
        }
        running = false;
        generation++;
        rebidRequested = false;
        outbidCheckPending = false;
        PENDING_BIDS.clear();
        pendingBidWork = false;
        REBID_COMMANDS.clear();
        REBID_DUE.clear();
        REBID_ATTEMPTS.clear();
        AhFlipperMod.clearBidPriority();
        Thread thread = worker;
        if (thread != null) {
            thread.interrupt();
        }
        AhFlipperMod.message("\u00a76[AH-Flipper] \u00a7cBid macro stopped.");
    }

    private static void loop(int gen) {
        while (running && generation == gen) {
            try {
                if (!ScreenUtil.onSkyBlock()) {
                    ScreenUtil.sleep(2000);
                    continue;
                }
                long now = System.currentTimeMillis();
                if (rebidDueWithin(1_500L) || (outbidCheckPending && REBID_COMMANDS.isEmpty())) {
                    // Keep the bid priority alive while we wait: the running
                    // task may finish, but no new listing/claim/buy may start
                    // before the outbid is handled.
                    AhFlipperMod.requestBidPriority(5_000L);
                }
                if (AhFlipperMod.isBusy()) {
                    if (now - lastBusyReportAt > 60_000L) {
                        lastBusyReportAt = now;
                        writeBidReport("busy",
                                "Scan uebersprungen: AH-Flipper busy (Auto-Buy/Claim/Listing).\n"
                                        + "Aktive Auktionen: " + AhFlipperMod.activeAuctionCount()
                                        + "/" + AhFlipperMod.maxActiveAuctions() + "\n");
                    }
                    ScreenUtil.sleep(250);
                    continue;
                }
                int maxBids = Math.max(1, Math.min(15,
                        AhFlipperMod.CONFIG.bidMacroMaxBidsPerScan));
                // only rebids whose cooldown is over hold up the loop; one that waits a
                // minute (auction still runs for hours) lets the scan go on meanwhile
                if (rebidDueWithin(0L)) {
                    if (now < rebidNotBefore) {
                        ScreenUtil.sleep(Math.min(100L, Math.max(1L, rebidNotBefore - now)));
                        continue;
                    }
                    processPendingRebids(maxBids);
                    rebidRequested = false;
                    if (rebidDueWithin(0L)) {
                        ScreenUtil.sleep(nearestRebidWaitMs());
                        continue;
                    }
                }
                int pendingBids = processPendingBids(maxBids);
                if (pendingBids > 0) {
                    ScreenUtil.sleep(75);
                }
                long interval = Math.max(30, AhFlipperMod.CONFIG.bidMacroScanIntervalSeconds) * 1000L;
                boolean outbidCheck = outbidCheckPending;
                if (rebidRequested || outbidCheck || now - lastScanAt >= interval) {
                    rebidRequested = false;
                    outbidCheckPending = false;
                    lastScanAt = now;
                    if (outbidCheck) {
                        // fresh data, not the 15 s cache from before the outbid
                        invalidateTracked();
                        System.out.println("[AH-Flipper] Outbid-Check: pruefe "
                                + TRACKED.size() + " Gebote neu.");
                    }
                    int rebids = processTracked(maxBids);
                    if (running) {
                        scanNew(Math.max(0, maxBids - rebids));
                    }
                }
                ScreenUtil.sleep(Math.min(nearestRebidWaitMs(), AhFlipperMod.isBidPriorityActive()
                        || rebidRequested ? 50 : 100));
            } catch (Exception e) {
                System.out.println("[AH-Flipper] Bid-Macro Fehler: " + e.getMessage());
                e.printStackTrace();
                ScreenUtil.sleep(2000);
            }
        }
    }

    private static void onChat(Component message) {
        if (!running || message == null) {
            return;
        }
        String text = ScreenUtil.cleanName(message.getString());
        BidAttempt attempt = pendingBid;
        if (attempt != null && attempt.acceptReceipt(text, uuidFromCommand(findRunCommand(message)))) {
            System.out.println("[AH-Flipper] Bid-Bestaetigung im Chat: " + text);
            return;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (!(lower.contains("outbid you for") || lower.contains("you were outbid")
                || lower.contains("you have been outbid")
                || (lower.contains("outbid") && lower.contains("click"))
                || (lower.contains("outbid") && lower.contains("your bid")))) {
            return;
        }
        long now = System.currentTimeMillis();
        String outbidder = AhProtectedBidders.outbidder(ScreenUtil.cleanName(message.getString()));
        if (AhProtectedBidders.isProtectedName(outbidder)) {
            // "Don't outbid player": let them have it - no rebid, no new bid
            String uuid = uuidFromCommand(findRunCommand(message));
            if (!uuid.isBlank()) {
                Tracked lost = trackedFor(uuid);
                if (lost != null && !lost.refunded) {
                    ProfitTracker.receive(ProfitTracker.AH, lost.bid);
                    lost.refunded = true;
                }
                if (lost != null) {
                    TRACKED.remove(lost.uuid);
                }
                REBID_COMMANDS.remove(uuidKey(uuid));
                REBID_DUE.remove(uuidKey(uuid));
                REBID_ATTEMPTS.remove(uuidKey(uuid));
                remember(dashedUuid(uuid));
            }
            AhFlipperMod.message("\u00a7e[Bid-Macro] \u00a7f" + outbidder
                    + " \u00a77hat dich ueberboten - steht auf 'Dont outbid', kein Rebid.");
            System.out.println("[AH-Flipper] Outbid von geschuetztem Spieler " + outbidder
                    + " - kein Rebid: " + message.getString());
            return;
        }
        lastOutbidAt = now;
        outbidCheckPending = true;
        rebidNotBefore = now;
        String clickCommand = findRunCommand(message);
        String clickUuid = uuidFromCommand(clickCommand);
        boolean soon = true;
        if (!clickUuid.isBlank()) {
            Tracked outbid = trackedFor(clickUuid);
            if (outbid != null && !outbid.refunded) {
                ProfitTracker.receive(ProfitTracker.AH, outbid.bid);
                outbid.refunded = true;
            }
            if (outbid != null) {
                outbid.outbid = true;
                long by = outbidAmount(ScreenUtil.cleanName(message.getString()));
                if (by > 0) {
                    outbid.outbidHighest = Math.max(outbid.outbidHighest, outbid.bid + by);
                }
            }
            REBID_DUE.remove(uuidKey(clickUuid)); // a new outbid: a new cooldown
            soon = rebidDue(clickUuid) - now <= 1_500L;
            REBID_COMMANDS.put(clickUuid, clickCommand);
            REBID_ATTEMPTS.remove(clickUuid);
            AhMarketData.invalidateAuction(clickUuid);
        }
        if (soon) {
            // rebid right away (end of the auction near, or cooldown off): take the GUI now
            rebidRequested = true;
            AhFlipperMod.requestBidPriority(20_000L);
            if (!clickUuid.isBlank()) {
                AhFlipperMod.closeGuiForBidPriority();
            }
        }
        System.out.println("[AH-Flipper] Outbid-Chat erkannt: " + message.getString()
                + (clickCommand.isBlank() ? "" : " -> " + clickCommand));
    }

    /** A "don't outbid" player holds the highest bid: stop bidding on that auction. */
    private static void concedeToProtected(String uuid, String name) {
        if (uuid == null || uuid.isBlank()) {
            return;
        }
        Tracked tracked = trackedFor(uuid);
        if (tracked != null) {
            if (!tracked.refunded) {
                ProfitTracker.receive(ProfitTracker.AH, tracked.bid);
                tracked.refunded = true;
            }
            TRACKED.remove(tracked.uuid);
        }
        REBID_COMMANDS.remove(uuidKey(uuid));
        REBID_DUE.remove(uuidKey(uuid));
        REBID_ATTEMPTS.remove(uuidKey(uuid));
        remember(uuid);
        System.out.println("[AH-Flipper] Dont-outbid-Spieler ist Highest-Bidder - kein Gebot: "
                + name + " (" + uuid + ")");
    }

    private static String findRunCommand(Component component) {
        if (component == null) {
            return "";
        }
        ClickEvent event = component.getStyle().getClickEvent();
        if (event instanceof ClickEvent.RunCommand runCommand) {
            return runCommand.command();
        }
        for (Component sibling : component.getSiblings()) {
            String found = findRunCommand(sibling);
            if (!found.isBlank()) {
                return found;
            }
        }
        return "";
    }

    private static String uuidKey(String uuid) {
        return uuid == null ? "" : uuid.replace("-", "").toLowerCase(Locale.ROOT);
    }

    private static Tracked trackedFor(String key) {
        String normalized = uuidKey(key);
        Tracked direct = TRACKED.get(dashedUuid(key));
        if (direct != null) {
            return direct;
        }
        for (Tracked tracked : TRACKED.values()) {
            if (uuidKey(tracked.uuid).equals(normalized)) {
                return tracked;
            }
        }
        return null;
    }

    private static AhMarketData.AuctionDetails chatDetails(String key) {
        String uuid = dashedUuid(key);
        if (uuid.length() != 36) {
            return null;
        }
        AhMarketData.AuctionDetails details = new AhMarketData.AuctionDetails();
        details.uuid = uuid;
        details.bin = false;
        details.rawStartingBid = 1;
        details.highestBidAmount = 1;
        details.startingBid = 1;
        return details;
    }

    private static AhMarketData.AuctionDetails syntheticDetails(Tracked tracked) {
        AhMarketData.AuctionDetails details = new AhMarketData.AuctionDetails();
        details.uuid = tracked.uuid;
        details.tag = tracked.tag;
        details.itemName = tracked.name;
        details.end = tracked.end;
        details.bin = false;
        details.rawStartingBid = Math.max(0, tracked.bid);
        details.highestBidAmount = Math.max(0, Math.max(tracked.bid, tracked.outbidHighest));
        details.startingBid = details.highestBidAmount;
        return details;
    }

    private static String dashedUuid(String uuid) {
        String key = uuidKey(uuid);
        if (key.length() != 32) {
            return uuid == null ? "" : uuid;
        }
        return key.substring(0, 8) + "-" + key.substring(8, 12) + "-"
                + key.substring(12, 16) + "-" + key.substring(16, 20) + "-"
                + key.substring(20);
    }

    private static String uuidFromCommand(String command) {
        if (command == null || command.isBlank()) {
            return "";
        }
        for (String token : command.split("\\s+")) {
            String cleaned = token.replace("-", "");
            if (cleaned.matches("[0-9a-fA-F]{32}")) {
                return cleaned.toLowerCase(Locale.ROOT);
            }
        }
        return "";
    }

    private static void invalidateTracked() {
        for (Tracked tracked : TRACKED.values()) {
            AhMarketData.invalidateAuction(tracked.uuid);
        }
    }

    private static boolean rebidWaiting() {
        return rebidRequested || rebidDueWithin(1_500L);
    }

    /** Milliseconds until the next rebid is due (100 when none waits), at least 1. */
    private static long nearestRebidWaitMs() {
        long now = System.currentTimeMillis();
        long best = 100L;
        for (String key : REBID_COMMANDS.keySet()) {
            Long due = REBID_DUE.get(uuidKey(key));
            long wait = due == null ? 0 : due - now;
            best = Math.min(best, Math.max(1L, wait));
        }
        return best;
    }

    private static int processTracked(int maxBids) {
        if (TRACKED.isEmpty()) {
            return 0;
        }
        int rebids = 0;
        for (Tracked tracked : new ArrayList<>(TRACKED.values())) {
            if (!running || rebids >= maxBids || rebidWaiting()) {
                return rebids;
            }
            try {
                AhMarketData.AuctionDetails details = AhMarketData.auction(tracked.uuid);
                if (details == null) {
                    if (tracked.end > 0
                            && tracked.end <= System.currentTimeMillis()) {
                        settle(tracked);
                    }
                    continue;
                }
                if (details.end > 0) {
                    tracked.end = details.end;
                }
                tracked.value = Math.max(tracked.value, 0);
                long highest = Math.max(0, details.highestBidAmount);
                boolean bidderMissing = details.highestBidder == null
                        || details.highestBidder.isBlank();
                boolean own = !tracked.outbid && (AhFlipperMod.isOwnSeller(details.highestBidder, "")
                        || (bidderMissing && tracked.bid > 0 && highest <= tracked.bid));
                if (details.end > 0 && details.end <= System.currentTimeMillis()) {
                    if (own) {
                        settle(tracked);
                    } else {
                        if (!tracked.refunded) {
                            ProfitTracker.receive(ProfitTracker.AH, tracked.bid);
                            tracked.refunded = true;
                        }
                        TRACKED.remove(tracked.uuid);
                        remember(tracked.uuid);
                        System.out.println("[AH-Flipper] Bid-Macro verloren: " + tracked.name);
                    }
                    continue;
                }
                if (own) {
                    REBID_COMMANDS.remove(uuidKey(tracked.uuid));
                    REBID_DUE.remove(uuidKey(tracked.uuid));
                    continue;
                }
                if (AhProtectedBidders.isProtectedBidder(details.highestBidder)) {
                    concedeToProtected(tracked.uuid, tracked.name);
                    continue;
                }
                if (tracked.outbid && recentlyRejected(tracked.uuid)
                        && !REBID_COMMANDS.containsKey(uuidKey(tracked.uuid))) {
                    // outbid and the rebid was not worth it: this auction is lost
                    TRACKED.remove(tracked.uuid);
                    continue;
                }
                if (highest <= tracked.bid) {
                    if (tracked.outbid) {
                        continue; // the API is behind the outbid message: wait for the rebid
                    }
                    REBID_DUE.remove(uuidKey(tracked.uuid));
                    REBID_COMMANDS.remove(uuidKey(tracked.uuid));
                    REBID_DUE.remove(uuidKey(tracked.uuid));
                    continue;
                }
                if (details.end > 0
                        && details.end <= System.currentTimeMillis() + 3000L) {
                    continue;
                }
                if (rebidDue(tracked.uuid) > System.currentTimeMillis()) {
                    continue; // outbid, but its cooldown is not over yet
                }
                if (tryBid(details, true, null, true)) {
                    rebids++;
                    REBID_DUE.remove(uuidKey(tracked.uuid));
                    tracked.value = Math.max(tracked.value, 0);
                } else if (recentlyRejected(tracked.uuid)) {
                    TRACKED.remove(tracked.uuid);
                }
            } catch (Exception e) {
                System.out.println("[AH-Flipper] Bid-Macro Tracked-Fehler f\u00fcr "
                        + tracked.name + ": " + e.getMessage());
            }
        }
        return rebids;
    }

    private static int processPendingRebids(int maxBids) {
        if (REBID_COMMANDS.isEmpty()) {
            AhFlipperMod.clearBidPriority();
            return 0;
        }
        if (System.currentTimeMillis() < rebidNotBefore) {
            return 0;
        }
        int bids = 0;
        for (Map.Entry<String, String> entry : new ArrayList<>(REBID_COMMANDS.entrySet())) {
            if (!running || bids >= maxBids || AhFlipperMod.isBusy()) {
                break;
            }
            if (rebidDue(entry.getKey()) > System.currentTimeMillis()) {
                continue; // still in its cooldown
            }
            Tracked tracked = trackedFor(entry.getKey());
            AhMarketData.AuctionDetails details = tracked != null
                    ? syntheticDetails(tracked)
                    : chatDetails(entry.getKey());
            if (details == null) {
                REBID_COMMANDS.remove(entry.getKey());
                REBID_DUE.remove(uuidKey(entry.getKey()));
                REBID_ATTEMPTS.remove(entry.getKey());
                continue;
            }
            if (details.bin || (details.end > 0 && details.end <= System.currentTimeMillis())
                    || AhFlipperMod.isOwnSeller(details.highestBidder, "")) {
                REBID_COMMANDS.remove(entry.getKey());
                REBID_DUE.remove(uuidKey(entry.getKey()));
                REBID_ATTEMPTS.remove(entry.getKey());
                continue;
            }
            if (AhProtectedBidders.isProtectedBidder(details.highestBidder)) {
                concedeToProtected(details.uuid, details.itemName);
                continue;
            }
            if (recentlyRejected(details.uuid) || RECENT.containsKey(entry.getKey())) {
                REBID_COMMANDS.remove(entry.getKey());
                REBID_DUE.remove(uuidKey(entry.getKey()));
                REBID_ATTEMPTS.remove(entry.getKey());
                continue;
            }
            if (!rebidStillProfitable(details, tracked)) {
                REBID_COMMANDS.remove(entry.getKey());
                REBID_DUE.remove(uuidKey(entry.getKey()));
                REBID_ATTEMPTS.remove(entry.getKey());
                remember(details.uuid);
                continue;
            }
            if (tryBid(details, true, null, true, true)) {
                bids++;
                REBID_ATTEMPTS.remove(entry.getKey());
                REBID_DUE.remove(uuidKey(entry.getKey()));
            } else {
                if (recentlyRejected(details.uuid)
                        || RECENT.containsKey(entry.getKey())) {
                    REBID_COMMANDS.remove(entry.getKey());
                    REBID_DUE.remove(uuidKey(entry.getKey()));
                    REBID_ATTEMPTS.remove(entry.getKey());
                    System.out.println("[AH-Flipper] Outbid verworfen (nicht profitabel/blockiert): "
                            + entry.getKey());
                    continue;
                }
                int attempts = REBID_ATTEMPTS.merge(entry.getKey(), 1, Integer::sum);
                if (attempts >= MAX_REBID_ATTEMPTS) {
                    REBID_COMMANDS.remove(entry.getKey());
                    REBID_DUE.remove(uuidKey(entry.getKey()));
                    REBID_ATTEMPTS.remove(entry.getKey());
                    remember(details.uuid);
                    System.out.println("[AH-Flipper] Outbid-Retry aufgegeben nach "
                            + attempts + " Versuchen: " + entry.getKey());
                } else {
                    rebidNotBefore = System.currentTimeMillis() + 750L;
                    AhFlipperMod.requestBidPriority(15_000L);
                    System.out.println("[AH-Flipper] Outbid-Retry " + attempts
                            + "/" + MAX_REBID_ATTEMPTS + " in 0.8s: " + entry.getKey());
                }
            }
        }
        if (!rebidDueWithin(1_500L)) {
            AhFlipperMod.clearBidPriority(); // nothing due soon: the AH flipper may go on
        }
        return bids;
    }

    private static void settle(Tracked tracked) {
        if (!AhFlipperMod.beginBidAction()) {
            return;
        }
        try {
            if (!tracked.claimed) {
                if (!AhFlipperMod.claimWonAuction(tracked.tag, tracked.name,
                        tracked.inventoryBaseline)) {
                    TRACKED.remove(tracked.uuid);
                    AhFlipperMod.message("\u00a7cClaim failed - purchase not received: \u00a7f"
                            + tracked.name);
                    System.out.println("[AH-Flipper] Claim(2x, 3s) fehlgeschlagen, "
                            + "Kauf wird als nicht gewonnen betrachtet: " + tracked.name);
                    if (AhFlipperMod.CONFIG.bidMacroAutoList) {
                        AhFlipperMod.rememberUnclaimed(tracked.tag, tracked.name,
                                tracked.value, tracked.bid, tracked.uuid);
                    }
                    return;
                }
                tracked.claimed = true;
                AhFlipperMod.message("\u00a7aBid macro won: \u00a7f" + tracked.name);
            }
            if (!AhFlipperMod.CONFIG.bidMacroAutoList) {
                TRACKED.remove(tracked.uuid);
                return;
            }
            if (AhFlipperMod.listPurchased(tracked.tag, tracked.name,
                    tracked.value, tracked.bid, tracked.uuid)) {
                TRACKED.remove(tracked.uuid);
                return;
            }
            // Do not keep a won item in the bid tracker (it used to be dropped
            // after 5 tries and then never listed): the listing worker retries it
            // and lists it as soon as it shows up in the inventory.
            TRACKED.remove(tracked.uuid);
            AhFlipperMod.enqueueListingRetry(tracked.tag, tracked.name,
                    tracked.value, tracked.bid, tracked.uuid);
            AhFlipperMod.message("\u00a7eListing queued for retry: \u00a7f"
                    + tracked.name);
        } finally {
            AhFlipperMod.endBidAction();
        }
    }

    private static void scanNew(int budget) {
        if (budget <= 0 || AhFlipperMod.isBusy() || !running || rebidWaiting()) {
            return;
        }
        long now = System.currentTimeMillis();
        long horizon = now + Math.max(1,
                AhFlipperMod.CONFIG.bidMacroMaxRemainingMinutes) * 60_000L;
        RECENT.entrySet().removeIf(entry -> now - entry.getValue() > RECENT_TTL_MS);
        List<AhMarketData.ActiveAuction> auctions =
                AhMarketData.activeNonBinEndingSoon(MAX_PAGES, horizon,
                        AhBidMacro::rebidWaiting);
        if (rebidWaiting()) {
            return;
        }
        if (auctions.isEmpty()) {
            System.out.println("[AH-Flipper] Bid-Macro Scan: keine Auktionen im Zeitfenster");
            writeBidReport("empty", "Keine Non-BIN-Auktionen im "
                    + AhFlipperMod.CONFIG.bidMacroMaxRemainingMinutes
                    + "-Minuten-Fenster.\nAktive Auktionen: "
                    + AhFlipperMod.activeAuctionCount() + "/"
                    + AhFlipperMod.maxActiveAuctions() + "\n");
            return;
        }
        Map<String, AhMarketData.MarketEntry> market = AhMarketData.market();
        System.out.println("[AH-Flipper] Bid-Macro Scan: " + auctions.size()
                + " Auktionen, " + market.size() + " Markt-Tags");
        double target = Math.max(1.0, AhFlipperMod.CONFIG.bidMacroMinProfitPercent);
        List<Candidate> candidates = new ArrayList<>();
        int skipTracked = 0;
        int skipEnding = 0;
        int skipBlocked = 0;
        int skipNoMarket = 0;
        int skipVolume = 0;
        int skipBid = 0;
        int skipRejected = 0;
        REJECTED_AT_BID.entrySet().removeIf(e -> now - e.getValue()[1] > REJECTED_TTL_MS);
        // No minimum-value cut here: the market value is the clean item's price, but good bid
        // flips are exactly the items whose worth is in their addons (enchants, stars, recomb).
        // A pre-filter on it (v0.3.4) dropped two thirds of the auctions and almost every bid.
        for (AhMarketData.ActiveAuction auction : auctions) {
            if (rebidWaiting()) {
                return;
            }
            if (auction.uuid.isBlank() || TRACKED.containsKey(auction.uuid)
                    || recentlyRejected(auction.uuid)) {
                skipTracked++;
                continue;
            }
            if (auction.end <= now + 5000L) {
                skipEnding++;
                continue;
            }
            if (!AhFlipperMod.CONFIG.petsEnabled && (AhItem.isPetTag(auction.tag)
                    || (auction.itemName != null && auction.itemName.startsWith("[Lvl")))) {
                skipBlocked++;
                continue;
            }
            if (AhFlipperMod.CONFIG.isBlockedItem(auction.tag, auction.itemName)) {
                skipBlocked++;
                continue;
            }
            AhMarketData.MarketEntry entry = market.get(auction.tag);
            long value;
            if (entry == null) {
                int runeLevel = AhItem.runeLevel(auction.itemName);
                AhMarketData.RuneStats rune = runeLevel > 0
                        && AhItem.isRuneTag(auction.tag)
                        ? AhMarketData.runeStats(auction.tag, runeLevel) : null;
                // no clean market price: the detailed valuation (addons, comparable sales) may
                // still find the value - analysed after the ones with a known price
                value = rune != null && rune.sales >= 2 && rune.median > 0 ? rune.median : 0;
                if (value <= 0) {
                    skipNoMarket++;
                }
            } else {
                // low volume is no reason to skip here: the valuation checks the sales itself
                // (this cut dropped most auctions before they were ever looked at)
                if (entry.volume < AhFlipperMod.CONFIG.scanMinVolume) {
                    skipVolume++;
                }
                value = entry.value();
            }
            long bid = nextBid(auction.startingBid, auction.highestBidAmount);
            if (bid <= 0) {
                skipBid++;
                continue;
            }
            long[] rejected = REJECTED_AT_BID.get(uuidKey(auction.uuid));
            if (rejected != null && rejected[0] == bid) {
                skipRejected++;
                continue; // checked at exactly this bid a moment ago: still not worth it
            }
            candidates.add(new Candidate(auction, bid, profitPercent(value, bid), value));
        }
        List<ReportRow> analyzedRows = new ArrayList<>();
        System.out.println("[AH-Flipper] Bid-Macro Filter: tracked=" + skipTracked
                + " ending=" + skipEnding + " blocked=" + skipBlocked
                + " noMarket=" + skipNoMarket + " volume=" + skipVolume
                + " bid=" + skipBid + " rejectedBefore=" + skipRejected);
        candidates.sort(Comparator.comparingLong(
                (Candidate candidate) -> Math.max(0, candidate.marketValue() - candidate.nextBid()))
                .reversed()
                .thenComparing(Comparator.comparingLong(Candidate::marketValue).reversed()));
        int maxCandidates = Math.max(1, Math.min(15,
                AhFlipperMod.CONFIG.bidMacroMaxCandidatesPerScan));
        int maxBids = Math.max(1, Math.min(budget, 15));
        List<Candidate> uniqueCandidates = new ArrayList<>();
        Map<String, Integer> perTag = new HashMap<>();
        for (Candidate candidate : candidates) {
            String tag = candidate.auction().tag == null
                    ? "" : candidate.auction().tag.toLowerCase(Locale.ROOT);
            if (perTag.merge(tag, 1, Integer::sum) <= PER_TAG) {
                uniqueCandidates.add(candidate);
            }
        }
        int analysisLimit = Math.min(160, Math.max(uniqueCandidates.size(),
                Math.max(maxCandidates, maxBids) * 3));
        List<ScoredCandidate> scored = new ArrayList<>();
        int analyzed = 0;
        for (Candidate candidate : uniqueCandidates) {
            // the analysis only asks the API - it may go on while the AH flipper uses the menu
            if (!running || analyzed >= analysisLimit || rebidWaiting()) {
                break;
            }
            analyzed++;
            AhMarketData.AuctionDetails details = AhMarketData.auction(candidate.auction().uuid);
            if (details == null) {
                analyzedRows.add(new ReportRow(candidate.auction().itemName,
                        candidate.auction().tag, candidate.auction().uuid,
                        candidate.auction().end, candidate.nextBid(),
                        candidate.marketValue(), candidate.profitPercent(), 0,
                        "Details nicht abrufbar"));
                continue;
            }
            if (details.bin || details.end <= 0) {
                remember(candidate.auction().uuid);
                analyzedRows.add(new ReportRow(details.itemName, details.tag, details.uuid,
                        details.end, candidate.nextBid(), candidate.marketValue(),
                        candidate.profitPercent(), 0, "BIN oder Ende fehlt"));
                continue;
            }
            if (details.end > horizon) {
                analyzedRows.add(new ReportRow(details.itemName, details.tag, details.uuid,
                        details.end, candidate.nextBid(), candidate.marketValue(),
                        candidate.profitPercent(), 0, "Ende ausserhalb Zeitfenster"));
                continue;
            }
            if (AhFlipperMod.isOwnSeller(details.highestBidder, "")) {
                analyzedRows.add(new ReportRow(details.itemName, details.tag, details.uuid,
                        details.end, candidate.nextBid(), candidate.marketValue(),
                        candidate.profitPercent(), 0, "Eigener Highest-Bidder"));
                continue;
            }
            if (AhProtectedBidders.isProtectedBidder(details.highestBidder)) {
                remember(details.uuid);
                analyzedRows.add(new ReportRow(details.itemName, details.tag, details.uuid,
                        details.end, candidate.nextBid(), candidate.marketValue(),
                        candidate.profitPercent(), 0, "Dont-outbid-Spieler ist Highest-Bidder"));
                continue;
            }
            long bid = nextBid(details);
            AhItem apiItem = AhItem.fromAuction(details);
            if (apiItem.isPet() && !AhFlipperMod.CONFIG.petsEnabled) {
                remember(details.uuid);
                analyzedRows.add(new ReportRow(details.itemName, details.tag, details.uuid,
                        details.end, bid, candidate.marketValue(), 0, 0,
                        "Pets deaktiviert"));
                continue;
            }
            AhAnalyzer.Result result = AhAnalyzer.analyze(apiItem, bid, 1, details.uuid, 0);
            String reason = bidValue(result, bid, target, details.itemName, false, 0) > 0
                    ? "" : lastBidReject;
            analyzedRows.add(new ReportRow(details.itemName, details.tag, details.uuid,
                    details.end, bid,
                    result == null ? 0 : result.expectedValue,
                    result == null ? 0 : result.profitPercent,
                    result == null ? 0 : result.score,
                    reason));
            if (!reason.isBlank()) {
                REJECTED_AT_BID.put(uuidKey(details.uuid), new long[]{bid, System.currentTimeMillis()});
                continue;
            }
            scored.add(new ScoredCandidate(details, bid, result));
        }
        if (rebidWaiting()) {
            return;
        }
        scored.sort(Comparator.comparingDouble(
                (ScoredCandidate candidate) -> candidate.result().score).reversed());
        System.out.println("[AH-Flipper] Bid-Macro Scan: " + auctions.size() + " aktiv, "
                + candidates.size() + " Kandidaten, " + scored.size()
                + " bewertet, max " + maxBids + " Gebote");
        queuePendingBids(scored);
        int bids = processPendingBids(maxBids);
        if (bids == 0) {
            writeScanReport(auctions.size(), market.size(), candidates,
                    uniqueCandidates.size(), analyzedRows,
                    analyzed, target, skipTracked, skipEnding, skipBlocked,
                    skipNoMarket, skipVolume, skipBid);
        }
    }

    private static String rejectionReason(AhAnalyzer.Result result, double target) {
        if (result == null) {
            return "Analyse fehlgeschlagen";
        }
        List<String> reasons = new ArrayList<>(result.reasons);
        if (!result.buyable && reasons.isEmpty()) {
            reasons.add("buyable=false");
        }
        if (result.expectedValue <= 0) {
            reasons.add("Wert <= 0");
        }
        if (result.expectedValue > 0
                && result.expectedValue < AhFlipperMod.CONFIG.bidMacroMinValueCoins) {
            reasons.add("Wert < " + (AhFlipperMod.CONFIG.bidMacroMinValueCoins / 1_000_000)
                    + "M");
        }
        if (result.cleanPrice <= 0) {
            reasons.add("cleanPrice <= 0");
        }
        if (result.profitPercent < target) {
            reasons.add(String.format(Locale.US, "Profit %.1f%% < %.1f%%",
                    result.profitPercent, target));
        }
        return String.join("; ", reasons);
    }

    private static void writeScanReport(int activeAuctions, int marketTags,
                                        List<Candidate> candidates, int uniqueTags,
                                        List<ReportRow> analyzedRows,
                                        int analyzed, double target,
                                        int skipTracked, int skipEnding, int skipBlocked,
                                        int skipNoMarket, int skipVolume, int skipBid) {
        List<ReportRow> sortedAnalyzed = new ArrayList<>(analyzedRows);
        sortedAnalyzed.sort(Comparator.comparingDouble(ReportRow::score).reversed());
        StringBuilder body = new StringBuilder();
        body.append("Aktive Auktionen: ").append(AhFlipperMod.activeAuctionCount())
                .append("/").append(AhFlipperMod.maxActiveAuctions()).append('\n');
        body.append("Auktionen im Zeitfenster: ").append(activeAuctions).append('\n');
        body.append("Markt-Tags: ").append(marketTags).append('\n');
        body.append("Roh-Kandidaten: ").append(candidates.size())
                .append(" | unique Tags: ").append(uniqueTags)
                .append(" | analysiert: ").append(analyzed)
                .append(" | Ziel-Profit: ").append(String.format(Locale.US, "%.1f%%", target))
                .append('\n');
        body.append("Filter: tracked=").append(skipTracked)
                .append(" ending=").append(skipEnding)
                .append(" blocked/pets=").append(skipBlocked)
                .append(" noMarket=").append(skipNoMarket)
                .append(" volume=").append(skipVolume)
                .append(" bid=").append(skipBid).append('\n');
        body.append("Gebote in diesem Scan: 0\n\n");

        Map<String, Integer> reasonCounts = new java.util.TreeMap<>();
        for (ReportRow row : analyzedRows) {
            String reason = row.reason() == null || row.reason().isBlank()
                    ? "BUYABLE" : row.reason();
            for (String part : reason.split(";")) {
                String key = part.trim();
                if (!key.isEmpty()) {
                    reasonCounts.merge(key, 1, Integer::sum);
                }
            }
        }
        body.append("=== ABLEHNUNGSGRUENDE (analysiert) ===\n");
        reasonCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(15)
                .forEach(entry -> body.append(entry.getValue()).append("x ")
                        .append(entry.getKey()).append('\n'));
        if (reasonCounts.isEmpty()) {
            body.append("keine\n");
        }
        body.append('\n');

        body.append("=== TOP 15 ANALYSIERT (Score) ===\n");
        int analyzedLimit = Math.min(15, sortedAnalyzed.size());
        for (int i = 0; i < analyzedLimit; i++) {
            appendReportRow(body, i + 1, sortedAnalyzed.get(i));
        }
        if (sortedAnalyzed.isEmpty()) {
            body.append("keine analysierten Kandidaten\n");
        }

        body.append("\n=== TOP 15 ROH (absolutes Markt-Potenzial) ===\n");
        int rawLimit = Math.min(15, candidates.size());
        for (int i = 0; i < rawLimit; i++) {
            Candidate candidate = candidates.get(i);
            AhMarketData.ActiveAuction auction = candidate.auction();
            body.append(i + 1).append(". ").append(auction.itemName)
                    .append(" [").append(auction.tag).append("]")
                    .append(" uuid=").append(auction.uuid)
                    .append(" endIn=").append(Math.max(0,
                            (auction.end - System.currentTimeMillis()) / 60_000L)).append("m")
                    .append(" nextBid=").append(ScreenUtil.formatCoins(candidate.nextBid()))
                    .append(" market=").append(ScreenUtil.formatCoins(candidate.marketValue()))
                    .append(" potential=").append(ScreenUtil.formatCoins(
                            Math.max(0, candidate.marketValue() - candidate.nextBid())))
                    .append(" marketProfit=").append(String.format(Locale.US, "%.1f%%",
                            candidate.profitPercent()))
                    .append('\n');
        }
        writeBidReport("scan", body.toString());
    }

    private static void appendReportRow(StringBuilder body, int index, ReportRow row) {
        body.append(index).append(". ").append(row.name())
                .append(" [").append(row.tag()).append("]")
                .append(" uuid=").append(row.uuid())
                .append(" endIn=").append(Math.max(0,
                        (row.end() - System.currentTimeMillis()) / 60_000L)).append("m")
                .append(" nextBid=").append(ScreenUtil.formatCoins(row.bid()))
                .append(" value=").append(ScreenUtil.formatCoins(row.value()))
                .append(" profit=").append(String.format(Locale.US, "%.1f%%", row.profit()))
                .append(" score=").append(String.format(Locale.US, "%.0f", row.score()))
                .append(" reason=").append(row.reason().isBlank()
                        ? "kaufbar, aber kein Bid ausgefuehrt" : row.reason())
                .append('\n');
    }

    private static void writeBidReport(String tag, String body) {
        try {
            Path dir = FabricLoader.getInstance().getConfigDir()
                    .resolve("CoflSky").resolve("bidmacro");
            Files.createDirectories(dir);
            String stamp = LocalDateTime.now()
                    .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            String content = "Bid-Macro Report " + LocalDateTime.now() + "\n"
                    + body + "\n";
            Files.write(dir.resolve("bidmacro-" + stamp + "-" + tag + ".txt"),
                    content.getBytes(StandardCharsets.UTF_8));
            Files.write(dir.resolve("latest-" + tag + ".txt"),
                    content.getBytes(StandardCharsets.UTF_8));
            System.out.println("[AH-Flipper] Bid-Macro Report: " + dir);
        } catch (Exception e) {
            System.out.println("[AH-Flipper] Bid-Macro Report Fehler: " + e.getMessage());
        }
    }

    private static boolean tryBid(AhMarketData.AuctionDetails details, boolean rebid) {
        return tryBid(details, rebid, null, false);
    }

    private static boolean tryBid(AhMarketData.AuctionDetails details, boolean rebid,
                                  AhAnalyzer.Result precomputed) {
        return tryBid(details, rebid, precomputed, false);
    }

    private static boolean tryBid(AhMarketData.AuctionDetails details, boolean rebid,
                                  AhAnalyzer.Result precomputed, boolean priority) {
        return tryBid(details, rebid, precomputed, priority, false);
    }

    private static boolean tryBid(AhMarketData.AuctionDetails details, boolean rebid,
                                  AhAnalyzer.Result precomputed, boolean priority,
                                  boolean skipPreAnalysis) {
        if (details == null || details.uuid.isBlank() || details.bin) {
            return false;
        }
        if (running && AhProtectedBidders.isProtectedBidder(details.highestBidder)) {
            concedeToProtected(details.uuid, details.itemName);
            return false;
        }
        if (!running || AhFlipperMod.isOwnSeller(details.highestBidder, "")) {
            return false;
        }
        long bid = nextBid(details);
        if (bid <= 0) {
            return false;
        }
        double target = Math.max(1.0, AhFlipperMod.CONFIG.bidMacroMinProfitPercent);
        AhItem apiItem = AhItem.fromAuction(details);
        if (apiItem.isPet() && !AhFlipperMod.CONFIG.petsEnabled) {
            remember(details.uuid);
            return false;
        }
        if (AhFlipperMod.CONFIG.isBlockedItem(apiItem.tag, apiItem.displayName)) {
            remember(details.uuid);
            return false;
        }
        AhAnalyzer.Result result = precomputed;
        if (result != null && result.expectedValue > 0
                && (result.expectedValue < AhFlipperMod.CONFIG.bidMacroMinValueCoins
                || profitPercent(result.expectedValue, bid) < target)) {
            remember(details.uuid);
            return false;
        }
        Tracked before = trackedFor(details.uuid);
        long fallbackValue = rebid && before != null ? before.value : 0;
        if (!skipPreAnalysis && result == null) {
            result = AhAnalyzer.analyze(apiItem, bid, 1, details.uuid, 0);
            if (bidValue(result, bid, target, details.itemName, rebid, fallbackValue) <= 0) {
                remember(details.uuid);
                return false;
            }
        }
        long maxBid = maxBidForPurse();
        if (maxBid > 0 && bid > maxBid) {
            System.out.println("[AH-Flipper] Bid-Macro Bankroll-Gate: " + details.itemName
                    + " bid=" + bid + " max=" + maxBid);
            remember(details.uuid);
            return false;
        }
        if (details.end > 0 && details.end <= System.currentTimeMillis() + 1000L) {
            remember(details.uuid);
            return false;
        }
        long sinceClose = System.currentTimeMillis() - lastAuctionViewClosedAt;
        if (sinceClose >= 0 && sinceClose < AUCTION_VIEW_SETTLE_MS) {
            ScreenUtil.sleep(AUCTION_VIEW_SETTLE_MS - sinceClose);
        }
        if (!AhFlipperMod.beginBidAction(priority)) {
            return false;
        }
        boolean openAttempted = false;
        try {
            String openCommand = REBID_COMMANDS.get(uuidKey(details.uuid));
            if (openCommand == null || openCommand.isBlank()) {
                openCommand = "/viewauction " + details.uuid;
            }
            if (!AhFlipperMod.sendCommandSilent(openCommand)) {
                return false;
            }
            openAttempted = true;
            if (!waitForAuctionView(3000)) {
                System.out.println("[AH-Flipper] Bid-Macro: Auction-View nicht ge\u00f6ffnet: "
                        + details.itemName);
                return false;
            }
            if (!waitForBidReady(3000)) {
                System.out.println("[AH-Flipper] Bid-Macro: Bid-Screen nicht bereit: "
                        + details.itemName);
                return false;
            }
            BidViewSnapshot auctionView = ScreenUtil.sync(() -> {
                Screen screen = Minecraft.getInstance().gui.screen();
                return new BidViewSnapshot(screen, AhScreenUtil.currentAuctionItem());
            });
            if (auctionView == null || !(auctionView.screen() instanceof AbstractContainerScreen<?>)) {
                return false;
            }
            AhItem item = AhItem.fromStackWithTooltip(auctionView.item());
            if (item == null || item.tag == null || item.tag.isBlank()) {
                item = apiItem;
            }
            if (item == null || item.tag == null || item.tag.isBlank()) {
                System.out.println("[AH-Flipper] Bid-Macro: Item nicht lesbar: " + details.itemName);
                AhScreenUtil.dumpScreen();
                return false;
            }
            long required = AhScreenUtil.currentRequiredBid();
            if (required > 0) {
                bid = required;
            } else {
                long screenBid = AhScreenUtil.currentBidPrice();
                if (screenBid > details.highestBidAmount && screenBid > details.rawStartingBid) {
                    bid = Math.max(bid, nextBid(details.rawStartingBid, screenBid));
                }
            }
            result = AhAnalyzer.analyze(item, bid, 1, details.uuid, 0);
            long value = bidValue(result, bid, target, item.displayName, rebid, fallbackValue);
            if (value <= 0) {
                remember(details.uuid);
                return false;
            }
            if (maxBid > 0 && bid > maxBid) {
                System.out.println("[AH-Flipper] Bid-Macro Bankroll-Gate (Screen): "
                        + item.displayName + " bid=" + bid + " max=" + maxBid);
                remember(details.uuid);
                return false;
            }
            if (details.end > 0 && details.end <= System.currentTimeMillis() + 1000L) {
                remember(details.uuid);
                return false;
            }
            PriorityAccess.applyDelay();
            int bidDelay = Math.clamp(AhFlipperMod.CONFIG.bidMacroDelayMs, 0, 1000);
            if (bidDelay > 0) {
                // configured wait before the bid, +-1 ms so it is never exactly the same
                ScreenUtil.sleep(Math.max(0, bidDelay
                        + java.util.concurrent.ThreadLocalRandom.current().nextInt(-1, 2)));
            }
            BidAttempt attempt = new BidAttempt(details.uuid, item.displayName, item.count, bid);
            if (!submitAndConfirmBid(auctionView, attempt)) {
                System.out.println("[AH-Flipper] Bid-Macro: Gebot nicht bestätigt: "
                        + item.displayName);
                AhScreenUtil.dumpScreen();
                return false;
            }
            String rebidKey = uuidKey(details.uuid);
            REBID_COMMANDS.remove(rebidKey);
            REBID_DUE.remove(uuidKey(rebidKey));
            REBID_ATTEMPTS.remove(rebidKey);
            Tracked previous = TRACKED.get(details.uuid);
            if (previous != null && !previous.refunded) {
                ProfitTracker.receive(ProfitTracker.AH, previous.bid);
            }
            Tracked tracked = new Tracked(details.uuid, item.tag, item.displayName,
                    bid, value, details.end);
            ProfitTracker.spend(ProfitTracker.AH, bid);
            TRACKED.put(details.uuid, tracked);
            if (TRACKED.size() > MAX_TRACKED) {
                TRACKED.entrySet().stream()
                        .min(Comparator.comparingLong(entry -> entry.getValue().end))
                        .ifPresent(entry -> TRACKED.remove(entry.getKey()));
            }
            RECENT.remove(details.uuid);
            AhFlipperMod.message((rebid ? "\u00a7eRebid" : "\u00a7aBid")
                    + "\u00a77: \u00a7f" + item.displayName + " \u00a77@ \u00a7f"
                    + ScreenUtil.formatCoins(bid) + " \u00a77(+\u00a7a"
                    + String.format(Locale.US, "%.0f", profitPercent(value, bid)) + "%\u00a77)");
            return true;
        } catch (Exception e) {
            System.out.println("[AH-Flipper] Bid-Macro Fehler: " + e.getMessage());
            e.printStackTrace();
            return false;
        } finally {
            if (openAttempted) {
                closeAuctionScreens();
                lastAuctionViewClosedAt = System.currentTimeMillis();
            }
            if (priority) {
                AhFlipperMod.clearBidPriority();
            }
            AhFlipperMod.endBidAction();
        }
    }

    private static final Pattern BID_RECEIPT = Pattern.compile(
            "(?i)^(?:\\[Auction]\\s+)?Bid of ([0-9][0-9,]*) coins? placed for (.+)!$");
    private static final Pattern STACK_PREFIX = Pattern.compile("(?i)^([0-9][0-9,]*)x\\s+(.+)$");
    private static final long BID_OUTCOME_TIMEOUT_MS = 5_000L;

    private record BidViewSnapshot(Screen screen, ItemStack item) {
    }

    static final class BidAttempt {
        private final String auctionUuid;
        private final String name;
        private final int count;
        private final long amount;
        private volatile boolean accepted;
        /** Read and set on the client thread. */
        private boolean confirmationClicked;

        BidAttempt(String auctionUuid, String name, int count, long amount) {
            this.auctionUuid = auctionUuid;
            this.name = name;
            this.count = Math.max(1, count);
            this.amount = amount;
        }

        boolean acceptReceipt(String text, String receiptUuid) {
            var receipt = BID_RECEIPT.matcher(ScreenUtil.cleanName(text));
            if (!receipt.matches() || AhScreenUtil.parseCoins(receipt.group(1)) != amount
                    || !receiptUuid.isBlank() && !uuidKey(auctionUuid).equals(uuidKey(receiptUuid))) {
                return false;
            }
            String receiptName = receipt.group(2);
            var stack = STACK_PREFIX.matcher(receiptName);
            if (stack.matches()) {
                if (AhScreenUtil.parseCoins(stack.group(1)) != count) {
                    return false;
                }
                receiptName = stack.group(2);
            }
            if (!ScreenUtil.sameName(name, receiptName)) {
                return false;
            }
            accepted = true;
            return true;
        }

        boolean accepted(boolean sameAuctionView, boolean highestBidder, long shownBid) {
            return accepted || sameAuctionView && highestBidder && shownBid == amount;
        }

        boolean takeConfirmation() {
            if (confirmationClicked || accepted) {
                return false;
            }
            confirmationClicked = true;
            return true;
        }
    }

    private static boolean submitAndConfirmBid(BidViewSnapshot auctionView, BidAttempt attempt) {
        long deadline = System.currentTimeMillis() + BID_OUTCOME_TIMEOUT_MS;
        int run = generation;
        try {
            Boolean submitted = ScreenUtil.sync(() -> {
                if (!running || generation != run || System.currentTimeMillis() >= deadline
                        || activeBidScreen() != auctionView.screen() || AhScreenUtil.currentIsHighestBidder()
                        || !auctionView.item().isEmpty() && !AhPurchaseConfirmation.sameItem(
                                auctionView.item(), AhScreenUtil.currentAuctionItem())) {
                    return false;
                }
                long quotedBid = AhScreenUtil.currentRequiredBid();
                if (quotedBid > 0 && quotedBid != attempt.amount) {
                    return false;
                }
                int slot = AhScreenUtil.findBidButton();
                if (slot < 0) {
                    return false;
                }
                pendingBid = attempt;
                return ScreenUtil.clickNow(slot, 0);
            });
            if (!Boolean.TRUE.equals(submitted)) {
                return false;
            }

            while (running && generation == run && System.currentTimeMillis() < deadline) {
                if (attempt.accepted) {
                    return true;
                }
                if (Boolean.TRUE.equals(ScreenUtil.sync(() -> observeBidOutcome(auctionView, attempt, run, deadline)))) {
                    return true;
                }
                ScreenUtil.sleep(100);
            }
            return attempt.accepted;
        } finally {
            if (pendingBid == attempt) {
                pendingBid = null;
            }
        }
    }

    private static AbstractContainerScreen<?> activeBidScreen() {
        Minecraft client = Minecraft.getInstance();
        if (client.gui.screen() instanceof AbstractContainerScreen<?> screen && client.player != null
                && client.player.containerMenu == screen.getMenu()) {
            return screen;
        }
        return null;
    }

    private static boolean observeBidOutcome(BidViewSnapshot auctionView, BidAttempt attempt, int run, long deadline) {
        if (!running || generation != run || System.currentTimeMillis() >= deadline) {
            return false;
        }
        AbstractContainerScreen<?> screen = activeBidScreen();
        if (screen == null) {
            // Menus can close during a normal transition or after a rejected bid. Wait for a receipt.
            return false;
        }
        String title = ScreenUtil.cleanName(screen.getTitle().getString());
        if (title.equalsIgnoreCase(ScreenUtil.cleanName(auctionView.screen().getTitle().getString()))) {
            boolean sameAuction = screen == auctionView.screen()
                    || AhPurchaseConfirmation.sameItem(auctionView.item(), AhScreenUtil.currentAuctionItem());
            boolean highest = sameAuction && AhScreenUtil.currentIsHighestBidder();
            return attempt.accepted(sameAuction, highest, highest ? AhScreenUtil.currentBidPrice() : -1);
        }

        String lower = title.toLowerCase(Locale.ROOT);
        if (lower.contains("confirm") && lower.contains("bid")) {
            int confirm = AhScreenUtil.findSlotNamedExactly("Confirm Bid", "Confirm");
            long quotedBid = AhScreenUtil.currentRequiredBid();
            if (quotedBid <= 0) {
                quotedBid = AhScreenUtil.currentBidPrice();
            }
            ItemStack shown = AhScreenUtil.currentAuctionItem();
            boolean sameItem = shown.isEmpty() || auctionView.item().isEmpty()
                    || AhPurchaseConfirmation.sameItem(auctionView.item(), shown);
            if (confirm >= 0 && sameItem && (quotedBid <= 0 || quotedBid == attempt.amount)
                    && attempt.takeConfirmation()) {
                ScreenUtil.clickNow(confirm, 0);
            }
        }
        return false;
    }

    /** Why the last {@link #bidValue} said no (for the scan report). */
    private static volatile String lastBidReject = "";

    /**
     * The value to bid against, or -1 when the auction is not worth {@code bid}. Looser than
     * the BIN flipper's verdict on purpose:
     * <ul>
     *   <li>its own profit target ("Gewinn x% < y%") does not count; the bid target does;</li>
     *   <li>addon comparison unusable: the item is valued at its clean price (addons worth
     *       nothing) instead of being thrown out - a 5-star Spicy AOTD at half its clean price
     *       was rejected for that;</li>
     *   <li>total sales: half the BIN minimum is enough (we hold a bid, not a bought item);</li>
     *   <li>rebid: the item was accepted already - only the price counts (the same Weird Tuba
     *       flipped between 119 and 121 sales and lost its rebid for it).</li>
     * </ul>
     */
    private static long bidValue(AhAnalyzer.Result result, long bid, double target, String name,
                                 boolean rebid, long fallbackValue) {
        if (result == null) {
            return rejectBid(name, "keine Analyse");
        }
        long value = result.expectedValue;
        List<String> blocking = new ArrayList<>();
        for (String reason : result.reasons) {
            String r = reason == null ? "" : reason;
            if (r.startsWith("Gewinn ")) {
                continue;
            }
            if (r.startsWith("Addon-Vergleich unbrauchbar")) {
                value = result.cleanPrice > 0 ? Math.min(Math.max(value, 0), result.cleanPrice) : -1;
                if (value <= 0 && !rebid) {
                    blocking.add(r);
                }
                continue;
            }
            if (r.startsWith("Zu wenig Gesamt-Verk")
                    && result.overallSales * 2 >= AhFlipperMod.CONFIG.minTotalSales) {
                continue;
            }
            blocking.add(r);
        }
        if (rebid) {
            blocking.clear();
            if (value <= 0) {
                value = fallbackValue;
            }
        }
        if (!blocking.isEmpty()) {
            return rejectBid(name, "Filter: " + String.join("; ", blocking));
        }
        if (value <= 0) {
            return rejectBid(name, "kein Wert");
        }
        if (value < AhFlipperMod.CONFIG.bidMacroMinValueCoins) {
            return rejectBid(name, "Wert < " + ScreenUtil.formatCoins(AhFlipperMod.CONFIG.bidMacroMinValueCoins));
        }
        double percent = profitPercent(value, bid);
        if (percent < target) {
            return rejectBid(name, String.format(Locale.US, "Profit %.1f%% < %.1f%% (Wert %s, Gebot %s)",
                    percent, target, ScreenUtil.formatCoins(value), ScreenUtil.formatCoins(bid)));
        }
        lastBidReject = "";
        return value;
    }

    private static long rejectBid(String name, String why) {
        lastBidReject = why;
        System.out.println("[AH-Flipper] Bid-Macro: " + name + " nicht profitabel: " + why);
        return -1;
    }

    private static final java.util.regex.Pattern OUTBID_BY = java.util.regex.Pattern
            .compile("outbid you by ([\\d,.]+)\\s*coins", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** "x outbid you by 1,784,494 coins for ..." -> 1784494 (0 = not found). */
    static long outbidAmount(String text) {
        if (text == null) {
            return 0;
        }
        java.util.regex.Matcher m = OUTBID_BY.matcher(text);
        if (!m.find()) {
            return 0;
        }
        try {
            return Long.parseLong(m.group(1).replace(",", "").replace(".", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static boolean profitable(AhAnalyzer.Result result, double target, String name) {
        // Name the condition that actually failed; the old log always printed
        // "x% < target%" even when the profit was fine and e.g. the minimum
        // value or the clean price was the reason.
        String why;
        if (result == null) {
            why = "keine Analyse";
        } else if (!result.buyable) {
            why = "Filter: " + result.reasons;
        } else if (result.expectedValue <= 0) {
            why = "kein Wert";
        } else if (result.expectedValue < AhFlipperMod.CONFIG.bidMacroMinValueCoins) {
            why = "Wert unter Minimum " + ScreenUtil.formatCoins(
                    AhFlipperMod.CONFIG.bidMacroMinValueCoins);
        } else if (result.cleanPrice <= 0) {
            why = "kein Clean-Preis";
        } else if (result.profitPercent < target) {
            why = String.format(Locale.US, "Gewinn %.1f%% < %.1f%%",
                    result.profitPercent, target);
        } else {
            return true;
        }
        System.out.println("[AH-Flipper] Bid-Macro: " + name + " nicht profitabel (Wert="
                + (result == null ? "?" : String.format(Locale.US, "%.2fM",
                result.expectedValue / 1_000_000.0))
                + "): " + why);
        return false;
    }

    private static long maxBidForPurse() {
        long purse = ScreenUtil.readPurse();
        long bankroll = purse > 0 ? purse - AhFlipperMod.CONFIG.reserveCoins : -1;
        if (bankroll > 0 && AhFlipperMod.CONFIG.maxBankrollCoins > 0) {
            bankroll = Math.min(bankroll, AhFlipperMod.CONFIG.maxBankrollCoins);
        }
        return bankroll > 0
                ? Math.round(bankroll * AhFlipperMod.CONFIG.bidMacroMaxBankrollFraction)
                : -1;
    }

    private static void queuePendingBids(List<ScoredCandidate> scored) {
        for (ScoredCandidate candidate : scored) {
            boolean duplicate = false;
            for (ScoredCandidate pending : PENDING_BIDS) {
                if (pending.details().uuid.equalsIgnoreCase(candidate.details().uuid)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                PENDING_BIDS.add(candidate);
            }
        }
        PENDING_BIDS.sort(Comparator.comparingDouble(
                (ScoredCandidate candidate) -> candidate.result().score).reversed());
        while (PENDING_BIDS.size() > 50) {
            PENDING_BIDS.remove(PENDING_BIDS.size() - 1);
        }
        pendingBidWork = !PENDING_BIDS.isEmpty();
    }

    private static int processPendingBids(int maxBids) {
        int bids = 0;
        while (running && !PENDING_BIDS.isEmpty() && bids < maxBids) {
            if (AhFlipperMod.isBusy()) {
                break;
            }
            ScoredCandidate candidate = PENDING_BIDS.get(0);
            if (candidate.details().end > 0
                    && candidate.details().end <= System.currentTimeMillis() + 1000L) {
                PENDING_BIDS.remove(0);
                continue;
            }
            try {
                if (tryBid(candidate.details(), false, candidate.result(), false)) {
                    PENDING_BIDS.remove(0);
                    bids++;
                } else if (!AhFlipperMod.isBusy()) {
                    PENDING_BIDS.remove(0);
                }
            } catch (Exception e) {
                System.out.println("[AH-Flipper] Bid-Macro Pending-Fehler: " + e.getMessage());
                PENDING_BIDS.remove(0);
            }
        }
        pendingBidWork = !PENDING_BIDS.isEmpty();
        AhFlipperMod.releaseAhPriorityIfIdle();
        return bids;
    }

    private static void closeAuctionScreens() {
        ScreenUtil.closeAndWait(250);
    }

    private static boolean waitForBidReady(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(500, timeoutMs);
        while (running && System.currentTimeMillis() < deadline) {
            if (AhScreenUtil.findBidButton() >= 0) {
                return true;
            }
            if (AhScreenUtil.currentAuctionUnavailable()) {
                return false;
            }
            ScreenUtil.sleep(50);
        }
        return false;
    }

    private static boolean waitForAuctionView(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(500, timeoutMs);
        while (running && System.currentTimeMillis() < deadline) {
            String title = AhScreenUtil.currentScreenTitle().toLowerCase(Locale.ROOT);
            if (title.contains("auction") && !title.contains("house")
                    && !title.contains("browser") && !title.contains("manage")
                    && !title.contains("create") && !title.contains("confirm")) {
                return true;
            }
            if (AhScreenUtil.findBidButton() >= 0) {
                return true;
            }
            ScreenUtil.sleep(50);
        }
        return false;
    }

    private static long nextBid(AhMarketData.AuctionDetails details) {
        return nextBid(details.rawStartingBid, details.highestBidAmount);
    }

    private static long nextBid(long startingBid, long highestBid) {
        long start = Math.max(0, startingBid);
        long high = Math.max(0, highestBid);
        if (high <= 0) {
            return start;
        }
        long next = (long) Math.ceil(high * 1.025);
        return Math.max(high + 1, next);
    }

    private static double profitPercent(long value, long price) {
        if (value <= 0 || price <= 0) {
            return -1;
        }
        double fee = Math.max(0, Math.min(100, AhFlipperMod.CONFIG.ahFeePercent)) / 100.0;
        long profit = Math.round(value * (1.0 - fee)) - price;
        return profit * 100.0 / price;
    }

    private static boolean rebidStillProfitable(AhMarketData.AuctionDetails details,
                                                Tracked tracked) {
        if (tracked == null || tracked.value <= 0) {
            return true;
        }
        long bid = nextBid(details);
        if (bid <= 0) {
            return false;
        }
        if (tracked.value < AhFlipperMod.CONFIG.bidMacroMinValueCoins) {
            return false;
        }
        double target = Math.max(1.0, AhFlipperMod.CONFIG.bidMacroMinProfitPercent);
        double percent = profitPercent(tracked.value, bid);
        if (percent < target) {
            System.out.println("[AH-Flipper] Rebid verworfen: " + tracked.name
                    + " bid=" + ScreenUtil.formatCoins(bid)
                    + " Wert=" + ScreenUtil.formatCoins(tracked.value)
                    + " -> " + String.format(Locale.US, "%.1f%%", percent)
                    + " < " + String.format(Locale.US, "%.1f%%", target));
            return false;
        }
        return true;
    }

    /** Outbid on an auction: not before this time (ms) is the bid raised again, per auction. */
    private static final Map<String, Long> REBID_DUE = new ConcurrentHashMap<>();
    /** Above this much time left the far cooldown applies in full. */
    static final long COOLDOWN_FAR_MS = 120 * 60_000L;
    /** At or below this much time left the near cooldown (milliseconds) applies. */
    static final long COOLDOWN_NEAR_MS = 5 * 60_000L;

    /**
     * Wait before raising the bid after being outbid, by the time the auction still runs:
     * {@code farMin..farMax} ms with two hours or more left, {@code nearMin..nearMax} ms in the
     * last five minutes, and exponential (log scale) in between - an hour before the end it
     * waits seconds, half an hour before about one. Never below {@code nearMin}.
     *
     * @param random 0..1, where in the range the wait lands
     */
    static long rebidCooldownMs(long remainingMs, double farMin, double farMax,
                                double nearMin, double nearMax, double random) {
        double nMin = Math.max(1.0, nearMin);
        double nMax = Math.max(nMin, nearMax);
        double fMin = Math.max(nMin, farMin);
        double fMax = Math.max(fMin, farMax);
        double r = Math.clamp((double) remainingMs, (double) COOLDOWN_NEAR_MS, (double) COOLDOWN_FAR_MS);
        double f = (Math.log(r) - Math.log(COOLDOWN_NEAR_MS))
                / (Math.log(COOLDOWN_FAR_MS) - Math.log(COOLDOWN_NEAR_MS));
        double lo = Math.exp(Math.log(nMin) + f * (Math.log(fMin) - Math.log(nMin)));
        double hi = Math.exp(Math.log(nMax) + f * (Math.log(fMax) - Math.log(nMax)));
        double pick = lo + Math.clamp(random, 0.0, 1.0) * (hi - lo);
        return Math.max(Math.round(nMin), Math.round(pick));
    }

    /** The configured cooldown for an auction with {@code remainingMs} left (0 = setting off). */
    private static long rebidCooldownMs(long remainingMs) {
        AhFlipperConfig c = AhFlipperMod.CONFIG;
        if (!c.bidMacroRebidCooldown) {
            return 0;
        }
        return rebidCooldownMs(remainingMs, c.bidMacroRebidFarMinSeconds * 1000.0,
                c.bidMacroRebidFarMaxSeconds * 1000.0, 1.0, c.bidMacroRebidNearMaxMs,
                ThreadLocalRandom.current().nextDouble());
    }

    /** Time left of an outbid auction, as far as we know it (0 = unknown: treat as ending). */
    private static long remainingMs(String key) {
        Tracked tracked = trackedFor(key);
        long end = tracked != null ? tracked.end : 0;
        if (end <= 0) {
            AhMarketData.AuctionDetails details = chatDetails(key);
            end = details == null ? 0 : details.end;
        }
        return end <= 0 ? 0 : Math.max(0, end - System.currentTimeMillis());
    }

    /** Sets (once per outbid) when this auction may be bid on again; returns that time. */
    private static long rebidDue(String key) {
        String k = uuidKey(key);
        return REBID_DUE.computeIfAbsent(k, ignored -> {
            long wait = rebidCooldownMs(remainingMs(k));
            if (wait > 1000) {
                System.out.println("[AH-Flipper] Outbid-Cooldown " + (wait / 1000) + "s fuer " + k);
            }
            return System.currentTimeMillis() + wait;
        });
    }

    /** A rebid is due within {@code withinMs} (or right now). */
    private static boolean rebidDueWithin(long withinMs) {
        long limit = System.currentTimeMillis() + withinMs;
        for (String key : REBID_COMMANDS.keySet()) {
            Long due = REBID_DUE.get(uuidKey(key));
            if (due == null || due <= limit) {
                return true;
            }
        }
        return false;
    }

    private static boolean recentlyRejected(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long at = RECENT.get(uuid);
        if (at == null) {
            at = RECENT.get(uuidKey(uuid));
        }
        return at != null && now - at <= RECENT_TTL_MS;
    }

    private static void remember(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();
        RECENT.put(uuid, now);
        RECENT.put(uuidKey(uuid), now);
    }
}


