package com.coflnet.flipper.trading;

import com.coflnet.CoflModClient;
import com.coflnet.flipper.FlipperConfig;
import com.coflnet.flipper.analysis.FlipAnalyzer;
import com.coflnet.flipper.data.BazaarApi;
import com.coflnet.flipper.data.BazaarPriceHistory;
import com.coflnet.flipper.data.ItemNames;
import com.coflnet.flipper.data.MarketData;

import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoublePredicate;

public class Trader {

    private static final long CHAT_MIN_INTERVAL_MS = 1300L;
    private static final long CLICK_MIN_INTERVAL_MS = 180L;
    private static final long RECONCILE_INTERVAL_MS = 2 * 60 * 1000L;
    private static final long STUCK_LIMIT_MS = 90_000L;
    private static final long SCAN_MIN_INTERVAL_MS = 30_000L;
    private static final long BUSY_SCAN_INTERVAL_MS = 5_000L;
    /** Rescan interval while the order screen is already open (no command, no waiting). */
    private static final long OPEN_SCAN_INTERVAL_MS = 3_000L;
    /** An open order screen is reopened after this long, in case Hypixel does not refresh it. */
    private static final long ORDERS_REFRESH_MS = 60_000L;
    private static final long CLAIM_LIST_RETRY_MS = 30_000L;
    private static final long MAX_MARKET_AGE_MS = 120_000L;
    private static final long AH_PRIORITY_DEFAULT_MS = 60_000L;
    private static final long AH_PRIORITY_MIN_MS = 2_000L;
    private static final long AH_PRIORITY_MAX_MS = 60_000L;

    public enum State {
        IDLE, RUNNING, STOPPING
    }

    private static final class TraderStoppedException extends RuntimeException {
        private TraderStoppedException() {
            super("Trader stopped");
        }
    }

    private static volatile Trader instance;

    private final FlipperConfig cfg;
    private final OrderLedger ledger;
    private volatile State state = State.IDLE;
    private volatile boolean running;
    /**
     * Idle on the open order screen: between cycles the flipper keeps "Manage Orders" open and
     * watches it, instead of opening and closing it every few seconds. Not a GUI claim: the AH
     * flipper, the lowballer and the NPC flipper may take the screen at any time.
     */
    private volatile boolean parked;
    /** True while a cycle works (orders, crafting, Ender Chest): nobody else may open a menu. */
    private volatile boolean cycleBusy;
    private volatile long ordersOpenedAt;
    private String parkedRows = "";
    private long parkedMarketStamp;
    private long lastParkLiveLogAt;
    private volatile boolean paused;
    private final java.util.concurrent.atomic.AtomicBoolean resumeAfterAh = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean ahPriorityActive;
    private volatile long ahPriorityUntil;
    private volatile long guiHoldUntil;
    private volatile boolean stopRequested;
    private Thread thread;
    /** Latest Bazaar data from the market service (null before the first fetch). */
    private static MarketData market() {
        return com.coflnet.flipper.analysis.MarketService.market();
    }

    private static MarketData orElse(MarketData first, MarketData second) {
        return first != null ? first : second;
    }

    static <T> java.util.concurrent.CompletableFuture<T> analyze(java.util.function.Supplier<T> action) {
        return com.coflnet.flipper.analysis.MarketService.async(action);
    }
    private volatile long lastReconciliationAt;
    private volatile long lastChatAt;
    private volatile long lastClickAt;
    private volatile boolean traderOwnsGui;
    private volatile long lastBazaarFailAt;
    private volatile long lastOrdersFailAt;
    private volatile long lastLowBankrollAt;
    private volatile boolean manualClaimFlow;
    private volatile long flowStartAt;
    private volatile boolean lastScanHadOrders;
    private volatile long lastScannedSnapshot;
    private volatile long lastFullScanAt;
    private static final class NpcOrderHandoff extends RuntimeException {
        NpcOrderHandoff() { super(null, null, false, false); }
    }

    private final Map<String, Long> cancelRetryAfter = new java.util.HashMap<>();
    private volatile long lastOrdersScanAt;
    private volatile boolean ordersBusy;
    private volatile boolean recentFillChat;
    private volatile boolean orderLimitReached;
    /** Hypixel said the inventory is full (or items went to the stash). */
    private volatile long inventoryFullAt;
    private volatile boolean stashPending;
    private int inventoryClearPasses;
    private long inventoryClearBlockedUntil;
    private long lastInventoryLogAt;
    private volatile boolean lastFailureItemSpecific;
    private volatile int lastScannedOrderCount;
    private volatile long lastDailyLimitLogAt;
    private volatile long heartbeat = System.currentTimeMillis();
    /** Stuck guard: no progress for this long while something keeps failing -> flipper off. */
    private static final long STUCK_STOP_MS = 60_000L;
    /** First failure since the last successful Bazaar action, 0 = none. */
    private volatile long troubleSince;
    private volatile String lastTrouble = "";
    /** A sell offer was started but Hypixel did not confirm one since, 0 = none. */
    private volatile long sellPendingSince;
    /** Hypixel: "Placing orders is on cooldown for up to 1 minute!" - no orders until then. */
    private volatile long orderCooldownUntil;
    private volatile long orderCooldownAt;
    /**
     * Prices of our own open sell offers per item (key: {@link #sellKey}), from the last order
     * scan plus the offers placed since. If the best offer is one of these, a new offer for the
     * same item takes the same price instead of undercutting ourselves, and offers that are all
     * on the best price are left alone instead of being merged.
     */
    private final Map<String, List<Double>> ownSellPrices = new java.util.concurrent.ConcurrentHashMap<>();
    /** Learned from the inventory: true = one item per slot (Summoning Eye ...), false = stacks. */
    private final Map<String, Boolean> singleStack = new java.util.concurrent.ConcurrentHashMap<>();
    private Thread supervisor;
    private final List<ScreenUtil.GuiOrder> lastScannedBuyOrders = new ArrayList<>();
    private final List<ScreenUtil.GuiOrder> lastScannedSellOffers = new ArrayList<>();
    private long lastLimitLogAt;
    private long lastReplaceLogAt;
    private String lastReplaceLog = "";
    private volatile List<ScreenUtil.GuiOrder> lastScannedOrders = List.of();
    private volatile List<PlanView> lastPlans = List.of();

    public record OrderView(String itemName, String productId, boolean sellSide,
                            double unitPrice, long amount, long filled) {
    }

    public record PlanView(String itemName, String productId, double buyPrice,
                           double sellPrice, double marginPercent,
                           long expectedProfit, double coinsPerHour) {
    }

    public static List<OrderView> ordersView() {
        List<OrderView> result = new ArrayList<>();
        Trader trader = instance;
        if (trader == null) {
            return result;
        }
        for (ScreenUtil.GuiOrder order : trader.lastScannedOrders) {
            if (order == null || order.itemName == null || order.itemName.isBlank()) {
                continue;
            }
            result.add(new OrderView(order.itemName, com.coflnet.flipper.data.ItemNames.productId(order.itemName), order.sellSide,
                    order.unitPrice, order.amount, order.filled));
        }
        return result;
    }

    public static List<PlanView> lastPlansView() {
        return Trader.instance == null ? List.of() : Trader.instance.lastPlans;
    }

    public static int scannedOrderCount() {
        Trader trader = instance;
        return trader == null ? 0 : trader.lastScannedOrderCount + com.coflnet.ahflipper.NpcFlipper.activeOrderRows();
    }

    private void cachePlans(List<FlipAnalyzer.FlipPlan> plans) {
        List<PlanView> views = new ArrayList<>();
        if (plans != null) {
            for (FlipAnalyzer.FlipPlan plan : plans) {
                views.add(new PlanView(plan.displayName, plan.productId,
                        plan.buyPrice, plan.sellPrice, plan.marginPercent,
                        (long) plan.expectedProfit(), (long) plan.coinsPerHour));
            }
        }
        lastPlans = List.copyOf(views);
    }
    private final Map<String, MarketData.Product> productByName = new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<String> scannedOrderProductIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Map<String, Long> itemBlacklist = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Integer> blacklistCounts = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Long> sellRepriceCooldown = new java.util.concurrent.ConcurrentHashMap<>();

    private final CraftDesk crafts = new CraftDesk(this);
    public static int reservedNormalSells(List<ScreenUtil.GuiOrder> rows) {
        return CraftDesk.normalSellReserve(rows,instance==null?Set.of():instance.crafts.ids());
    }
    public static String craftPlans() { return instance==null?"":instance.crafts.plans; }
    public static String craftStatus() { return instance == null ? "Idle" : instance.crafts.status; }
    public static String modules() {
        var c=com.coflnet.flipper.FlipperMod.CONFIG;
        return "Normal "+on(c.normalFlipping)+"  Craft "+on(c.craftFlipping)+"  AH-Craft "+on(c.craftFlipping && c.craftAuction)
                +"  Compactor "+on(c.compactorFlipping)+"  NPC "+on(c.npcFlipping);
    }
    private static String on(boolean value) { return value ? "ON" : "off"; }
    boolean craftCanClick() { return running && !paused && !isStopRequested() && !isAhPriority()
            && crafts.sameProfile(); }
    void craftProgress() { beat(); }
    void craftCommand(String command) {
        if (!craftCanClick()) return;
        cleanupGui();
        if (!craftCanClick()) return;
        traderOwnsGui=true;
        flowStartAt=System.currentTimeMillis();
        sendCommand(command);
    }
    boolean craftSearch(String name,String id) {
        return craftCanClick() && searchProduct(name,id) && productPageMatches(id,name);
    }
    boolean craftBuy(String id,int quantity,double price, java.util.function.BooleanSupplier affordable, Runnable beforeConfirm) {
        var p=new FlipAnalyzer.FlipPlan();
        p.productId=id; p.displayName=ItemNames.displayName(id); p.qty=quantity; p.buyPrice=price;
        MarketData current=market();
        var quote=current==null?null:current.products.get(id);
        if (quote==null || !craftCanClick()) return false;
        p.sellPrice=quote.bestAsk;
        return placeBuyOrder(new Trade(),p,affordable,beforeConfirm);
    }
    boolean craftSell(Trade output,MarketData data) {
        return craftCanClick() && createSellOfferFromInventory(output,data,true);
    }
    boolean craftCancel(ScreenUtil.GuiOrder o) {
        return craftCanClick() && ScreenUtil.clickOrderSlotByIndex(o.slot,o.itemName,o.sellSide,1)
                && waitForScreenCancel(ScreenUtil.BzScreen.ORDER_OPTIONS,3000) && craftCanClick() && cancelInOptions();
    }
    /**
     * Frees an order slot for a crafted item that waits to be listed: cancels the normal buy
     * order with the least expected profit that has not filled at all (only coins come back).
     */
    boolean craftFreeSlot(List<ScreenUtil.GuiOrder> rows, String forItem) {
        ScreenUtil.GuiOrder weakest = null;
        double weakestProfit = Double.MAX_VALUE;
        for (ScreenUtil.GuiOrder o : rows) {
            if (o.sellSide || o.filled > 0 || o.coinsClaimable || !canManageOrder(o)) continue;
            double profit = buyOrderExpectedProfit(o);
            if (profit < weakestProfit) {
                weakest = o;
                weakestProfit = profit;
            }
        }
        if (weakest == null) {
            return false;
        }
        log("Craft: alle Order-Slots belegt, storniere schwächste Buy Order " + weakest.itemName
                + " (erwartet " + ScreenUtil.formatCoins((long) weakestProfit) + ") für " + forItem);
        Trade trade = ensureTradeFor(weakest);
        if (!craftCancel(weakest)) {
            return false;
        }
        trade.state = Trade.State.CANCELLED;
        ledger.update(trade);
        chat("§6[Flipper] §cBuy order cancelled: §f" + weakest.itemName
                + " §7(Slot für Craft " + forItem + ")");
        return true;
    }
    /** Products of the normal flipper's open trades (bought, held for sale, on sale). */
    Set<String> normalTradeIds() {
        Set<String> ids = new HashSet<>();
        for (Trade trade : ledger.all()) {
            if (trade.isOpen() && trade.productId != null) ids.add(trade.productId);
        }
        return ids;
    }
    List<FlipAnalyzer.FlipPlan> craftAlternatives(MarketData data,double cash,Set<String> excluded,int slots) {
        if(!cfg.normalFlipping || slots<2) return List.of();
        if(BazaarLimits.itemModeActive(cfg)) return itemModePlans(data,cash,slots/2,excluded);
        return normalCandidates(data,cash).stream().filter(plan -> !excluded.contains(plan.productId)
                && plan.stake <= cash && !cfg.isBlocked(plan.productId,plan.displayName)).toList();
    }
    List<ScreenUtil.GuiOrder> craftBook() {
        if (!craftCanClick() || !openOrdersGui()) return null;
        waitForOrderGuiStable(2500);
        if(!ScreenUtil.ordersListReady() || ScreenUtil.findButton("Next Page")>=0) return null;
        var rows=scanOrdersForTrading();
        if (!ScreenUtil.completeOrderPage(rows.size()+com.coflnet.ahflipper.NpcFlipper.activeOrderRows())) return null;
        lastScannedOrders=List.copyOf(rows); lastScannedOrderCount=BazaarLimits.countedOrders(rows);
        return rows;
    }

    private Trader(FlipperConfig cfg, OrderLedger ledger) {
        this.cfg = cfg;
        this.ledger = ledger;
    }

    public static void init(FlipperConfig cfg, OrderLedger ledger) {
        instance = new Trader(cfg, ledger);
    }

    public static Trader get() {
        return instance;
    }

    public synchronized boolean isRunning() {
        return state == State.RUNNING;
    }

    public State state() {
        return state;
    }

    public boolean isPaused() {
        return paused;
    }

    public synchronized void start() {
        if (state != State.IDLE) {
            return;
        }
        running = true;
        paused = false;
        stopRequested = false;
        state = State.RUNNING;
        heartbeat = System.currentTimeMillis();
        troubleSince = 0;
        sellPendingSince = 0;
        crafts.onTraderStart();
        com.coflnet.flipper.analysis.MarketService.hold("bazaar-flipper");
        thread = Thread.ofVirtual().name("skycofl-flipper").start(this::run);
        supervisor = Thread.ofVirtual().name("skycofl-flipper-supervisor").start(this::supervise);
    }

    private void supervise() {
        while (!stopRequested) {
            ScreenUtil.sleep(5_000);
            if (stopRequested || state != State.RUNNING) return;
            long nowMs = System.currentTimeMillis();
            boolean ahBusy = com.coflnet.ahflipper.AhFlipperMod.isRunningGuiAction()
                    || com.coflnet.ahflipper.AhFlipperMod.isBusy();
            if (paused || isAhPriority() || ahBusy || nowMs < orderCooldownUntil) {
                // Waiting for the AH (or Hypixel's order cooldown) is no lack of progress:
                // the minute starts again afterwards.
                if (troubleSince > 0) troubleSince = nowMs;
                if (sellPendingSince > 0) sellPendingSince = nowMs;
            } else if (sellPendingSince > 0 && nowMs - sellPendingSince > STUCK_STOP_MS) {
                recoverBecause("Selling has not worked for 1 minute");
            } else if (troubleSince > 0 && nowMs - troubleSince > STUCK_STOP_MS) {
                recoverBecause("No progress for 1 minute (" + lastTrouble + ")");
            }
            long idle = System.currentTimeMillis() - heartbeat;
            if (idle > 45_000L) {
                log("SUPERVISOR: Trader seit " + idle + "ms ohne Herzschlag. screen="
                        + ScreenUtil.currentScreen() + " market=" + (market() != null ? market().products.size() : -1)
                        + " threadAlive=" + (thread != null && thread.isAlive()));
                closeOwnGuiOnly();
                traderOwnsGui = false;
                SignInput.clear();
                flowStartAt = 0;
                heartbeat = System.currentTimeMillis();
                if ((thread == null || !thread.isAlive()) && state == State.RUNNING) {
                    log("SUPERVISOR: Trader-Thread tot - starte neu");
                    stopRequested = false;
                    running = true;
                    thread = Thread.ofVirtual().name("skycofl-flipper").start(this::run);
                }
            }
        }
    }

    /**
     * No progress for a minute (order menu not reached - often because the AH flipper had the
     * menu): no stop any more. Close our menu, reset the flags and timers and go on; the
     * flipper keeps running and tries again.
     */
    private void recoverBecause(String reason) {
        log("Recover: " + reason);
        chat("§6[Flipper] §e" + reason + " - closing the menu and trying again.");
        closeOwnGuiOnly();
        traderOwnsGui = false;
        SignInput.clear();
        flowStartAt = 0;
        long nowMs = System.currentTimeMillis();
        if (troubleSince > 0) troubleSince = nowMs;
        if (sellPendingSince > 0) sellPendingSince = nowMs;
        heartbeat = nowMs;
    }

    /**
     * Turns only the Bazaar flipper off and closes the open menu (unless the AH flipper is
     * working in it).
     */
    private void stopBecause(String reason) {
        log("Stop: " + reason);
        chat("\u00a76[Flipper] \u00a7c" + reason + " - Bazaar flipper stopped.");
        stop();
        ScreenUtil.onClient(() -> {
            if (net.minecraft.client.Minecraft.getInstance().gui.screen() != null
                    && !com.coflnet.ahflipper.AhFlipperMod.isRunningGuiAction()) {
                ScreenUtil.closeCurrentScreen();
            }
        });
    }

    public synchronized void stop() {
        if (state == State.IDLE) {
            return;
        }
        state = State.STOPPING;
        stopRequested = true;
        ahPriorityActive = false;
        ahPriorityUntil = 0;
        SignInput.clear();
        traderOwnsGui = false;
        ScreenUtil.onClient(() -> {
            if (isBazaarScreen(ScreenUtil.currentScreen()) && !isAhPriority()) {
                ScreenUtil.closeCurrentScreen();
            }
        });
        // Stop requests also come from the GUI; never sleep on the render thread.
        if (thread != null) thread.interrupt();
        if (supervisor != null) supervisor.interrupt();
        chat("\u00a76[Flipper] \u00a7cStopping.");
    }

    public void setPaused(boolean value) {
        paused = value;
    }

    /**
     * True while another automation owns the GUI: the AH flipper (its flows use
     * this priority) or the lowballing bot (see {@link #holdGuiFor}).
     */
    public boolean isAhPriority() {
        if (com.coflnet.ahflipper.NpcFlipper.ownsGui()) return true;
        if (System.currentTimeMillis() < guiHoldUntil) {
            return true;
        }
        if (!ahPriorityActive) {
            return false;
        }
        if (System.currentTimeMillis() < ahPriorityUntil) {
            return true;
        }
        ahPriorityActive = false;
        return false;
    }

    public void yieldToAhFlipper() {
        yieldToAhFlipper(AH_PRIORITY_DEFAULT_MS);
    }

    public void yieldToAhFlipper(long holdMs) {
        boolean wasActive = isAhPriority();
        long hold = Math.max(AH_PRIORITY_MIN_MS, Math.min(AH_PRIORITY_MAX_MS, holdMs));
        long until = System.currentTimeMillis() + hold;
        ahPriorityActive = true;
        if (until > ahPriorityUntil) {
            ahPriorityUntil = until;
        }
        if (!wasActive) {
            handOverGui();
            log("AH-Priority aktiv (" + hold + "ms) - Bazaar-GUI geschlossen und pausiert");
        }
    }

    /**
     * Keeps the flipper away from the GUI for a moment, for the lowballing bot:
     * "/bz" in the middle of a trade closes the trade window. Unlike the AH
     * priority this is not ended by the AH flipper going idle.
     */
    public void holdGuiFor(long holdMs) {
        boolean wasActive = isAhPriority();
        guiHoldUntil = Math.max(guiHoldUntil, System.currentTimeMillis() + holdMs);
        if (!wasActive) {
            handOverGui();
            log("GUI-Hold aktiv (" + holdMs + "ms) - Bazaar pausiert");
        }
    }

    /**
     * Only once, when the priority starts. It is refreshed every few seconds while
     * an AH flow runs, and doing this every time deleted the price of that flow
     * (SignInput is shared) and closed its price sign.
     */
    private void handOverGui() {
        if (com.coflnet.ahflipper.NpcFlipper.ownsGui()) return;
        if (traderOwnsGui) ScreenUtil.sync(() -> {
            var client=net.minecraft.client.Minecraft.getInstance();
            String title=String.valueOf(ScreenUtil.screenTitle());
            if (client.gui.screen()!=null && (title.equals("Craft Item") || title.startsWith("Ender Chest (")
                    || title.equals("Confirm Instant Buy") || title.endsWith(" Recipe") || title.equals("Sack of Sacks"))) {
                client.gui.screen().onClose();
            }
            return true;
        });
        traderOwnsGui = false;
        SignInput.clear();
        flowStartAt = 0;
        for (int i = 0; i < 3 && isBazaarScreen(ScreenUtil.currentScreen()); i++) {
            ScreenUtil.closeCurrentScreen();
            ScreenUtil.sleep(10);
        }
    }

    /**
     * A menu the flipper opened itself (Ender Chest, crafting table, recipe, sack, instant buy
     * ...) is in the way: close it right away, nobody else is going to. True when it is gone.
     */
    private boolean closeOwnScreen() {
        String title = String.valueOf(ScreenUtil.screenTitle());
        boolean craftMenu = title.equals("Craft Item") || title.startsWith("Ender Chest (") || title.equals("Storage")
                || title.equals("Confirm Instant Buy") || title.endsWith(" Recipe") || title.equals("Sack of Sacks");
        if (!traderOwnsGui && !craftMenu) {
            return false;
        }
        ScreenUtil.closeAndWait(250);
        traderOwnsGui = false;
        return ScreenUtil.currentScreen() == ScreenUtil.BzScreen.NONE;
    }

    /** A Bazaar menu is open (a sign does not count: it can belong to anyone). */
    public boolean hasBazaarContainer() {
        ScreenUtil.BzScreen screen = ScreenUtil.currentScreen();
        return isBazaarScreen(screen) && screen != ScreenUtil.BzScreen.SIGN;
    }

    public void releaseAhPriority() {
        if (!ahPriorityActive) return;
        ahPriorityUntil = 0;
        ahPriorityActive = false;
        resumeAfterAh.set(true);
        log("AH-Priority beendet - Bazaar darf fortsetzen");
    }

    public boolean hasBazaarGui() {
        return isBazaarScreen(ScreenUtil.currentScreen());
    }

    public boolean isGuiOwned() {
        return traderOwnsGui && !parked;
    }

    /** The flipper only idles on the open order screen: anyone may close it and take over. */
    /**
     * The flipper is in the middle of a cycle (crafting, Ender Chest, orders) and not idling
     * on the order screen. The NPC flipper used to open its menus in the short gaps between
     * two crafter screens: the crafting grid closed and the placed items came back out.
     */
    public static boolean workingCycle() {
        Trader trader = instance;
        return trader != null && trader.running && trader.cycleBusy && !trader.parked;
    }

    public static boolean parkedInOrders() {
        Trader trader = instance;
        return trader != null && trader.running && trader.parked;
    }

    /**
     * Closes Bazaar menus. Signs stay open: while the AH flipper or the lowballing
     * bot own the GUI, an open sign is theirs (the flipper's loop calls this every
     * 100 ms during the priority and used to close the AH price sign).
     */
    public void closeBazaarGui() {
        if (com.coflnet.ahflipper.NpcFlipper.ownsGui()) return;
        for (int i = 0; i < 3 && hasBazaarContainer(); i++) {
            ScreenUtil.closeCurrentScreen();
            ScreenUtil.sleep(10);
        }
    }

    /** Self-healing: only ever a menu of the flipper itself, never someone else's. */
    private void closeOwnGuiOnly() {
        if (!isAhPriority() && isBazaarScreen(ScreenUtil.currentScreen())) {
            ScreenUtil.closeCurrentScreen();
        }
    }

    private static boolean isBazaarScreen(ScreenUtil.BzScreen screen) {
        return screen == ScreenUtil.BzScreen.BAZAAR
                || screen == ScreenUtil.BzScreen.SEARCH
                || screen == ScreenUtil.BzScreen.PRODUCT
                || screen == ScreenUtil.BzScreen.BUY_AMOUNT
                || screen == ScreenUtil.BzScreen.BUY_PRICE
                || screen == ScreenUtil.BzScreen.BUY_CONFIRM
                || screen == ScreenUtil.BzScreen.SELL_AMOUNT
                || screen == ScreenUtil.BzScreen.SELL_PRICE
                || screen == ScreenUtil.BzScreen.SELL_CONFIRM
                || screen == ScreenUtil.BzScreen.ORDERS
                || screen == ScreenUtil.BzScreen.ORDER_OPTIONS
                || screen == ScreenUtil.BzScreen.SIGN;
    }

    public MarketData marketSnapshot() {
        return market();
    }

    public boolean isBlacklisted(String productId) {
        Long expiry = itemBlacklist.get(productId);
        if (expiry == null) {
            return false;
        }
        if (System.currentTimeMillis() > expiry) {
            itemBlacklist.remove(productId);
            return false;
        }
        return true;
    }

    public void clearBlacklist() {
        itemBlacklist.clear();
        blacklistCounts.clear();
    }

    private void blacklistProduct(String productId, String displayName) {
        long blacklistMs = (long) Math.max(1.0, cfg.blacklistMinutes * 60_000.0);
        itemBlacklist.put(productId, System.currentTimeMillis() + blacklistMs);
        int count = blacklistCounts.merge(productId, 1, Integer::sum);
        if (count >= 3 && !cfg.blacklist.contains(productId)) {
            cfg.blacklist.add(productId);
            cfg.save();
            chat("\u00a76[Flipper] \u00a7cItem permanently blacklisted after repeated failures: \u00a7f" + displayName);
        }
    }

    /**
     * After a failed buy order. Interrupted by the AH flipper: not the item's fault
     * and no failure at all (these interruptions made items end up on the permanent
     * blacklist). GUI hiccup: skip the item for now, without a strike.
     *
     * @return false if the order was only interrupted
     */
    private boolean onBuyOrderFailed(FlipAnalyzer.FlipPlan plan) {
        if (isAhPriority()) {
            log("Buy Order unterbrochen (AH hat Vorrang): " + plan.displayName);
            return false;
        }
        if (orderCooldownActive()) {
            // Hypixel's order cooldown, not the item: no blacklist.
            log("Buy Order wegen Bazaar-Cooldown nicht gesetzt: " + plan.displayName);
            return false;
        }
        if (lastFailureItemSpecific) {
            blacklistProduct(plan.productId, plan.displayName);
        } else {
            itemBlacklist.put(plan.productId, System.currentTimeMillis()
                    + (long) Math.max(1.0, cfg.blacklistMinutes * 60_000.0));
        }
        return true;
    }

    /** A new order counts as existing right away, the next scan can be 60 s away. */
    private void rememberPlacedOrder(FlipAnalyzer.FlipPlan plan) {
        scannedOrderProductIds.add(plan.productId);
        lastScannedOrderCount++;
        markProductSuccess(plan.productId);
    }

    /** The sign text is shared: during a priority it belongs to the AH / lowballing flow. */
    private void setSign(String text) {
        if (!isAhPriority()) {
            SignInput.set(text);
        }
    }

    private void markProductSuccess(String productId) {
        if (productId != null) {
            blacklistCounts.remove(productId);
        }
    }

    public int blacklistCount() {
        return itemBlacklist.size();
    }

    public OrderLedger ledger() {
        return ledger;
    }

    private void chat(String message) {
        CoflModClient.displayModMessage(Component.literal(message));
    }

    private void log(String message) {
        System.out.println("[Flipper] " + message);
    }

    private void beat() {
        heartbeat = System.currentTimeMillis();
    }

    private void checkStop() {
        if (stopRequested || Thread.currentThread().isInterrupted()) {
            throw new TraderStoppedException();
        }
    }

    private boolean isStopRequested() {
        return stopRequested || Thread.currentThread().isInterrupted();
    }

    private boolean waitForScreenCancel(ScreenUtil.BzScreen target, long timeoutMs) {
        return ScreenUtil.waitForScreen(target, timeoutMs, this::isStopRequested);
    }

    private boolean waitForChatCancel(String contains, long timeoutMs) {
        // Small look-back: the chat line often arrives while the click that
        // caused it is still being verified.
        return BazaarChatListener.waitForChatSince(contains,
                System.currentTimeMillis() - 1500L, timeoutMs, this::isStopRequested);
    }

    /** Time of the last verified confirm click (Setup messages come right after it). */
    private volatile long lastConfirmClickAt;

    /**
     * Waits for the confirmation of the last confirm click. The old version only
     * looked at chat lines from the moment the wait started; clickConfirmAtomic
     * waits for the GUI after the click, so "Sell Offer Setup!" was often
     * already there and got missed ("Keine 'Sell Offer Setup!' Bestaetigung"),
     * which paused/stopped the flipper although the order was placed.
     */
    private boolean waitForConfirmChat(String contains, long timeoutMs) {
        long now = System.currentTimeMillis();
        long since = lastConfirmClickAt > 0 && now - lastConfirmClickAt < 15_000L
                ? lastConfirmClickAt - 250L : now - 1500L;
        // Hypixel's order cooldown answers instead of "Setup!": stop waiting right away.
        return BazaarChatListener.waitForChatSince(contains, since, timeoutMs,
                () -> isStopRequested() || orderCooldownAt >= since);
    }

    /** Hypixel's order cooldown is running (set from chat). */
    private boolean orderCooldownActive() {
        return System.currentTimeMillis() < orderCooldownUntil;
    }

    private static String sellKey(String itemName) {
        return ScreenUtil.cleanSpecials(itemName).toLowerCase();
    }

    /** Is {@code price} the price of one of our own open sell offers for this item? */
    private boolean ownsSellPrice(String itemName, double price) {
        List<Double> prices = ownSellPrices.get(sellKey(itemName));
        if (prices == null || price <= 0) {
            return false;
        }
        synchronized (prices) {
            for (double own : prices) {
                if (Math.abs(own - price) < 0.05) {
                    return true;
                }
            }
        }
        return false;
    }

    private void rememberOwnSellPrice(String itemName, double price) {
        if (price <= 0) {
            return;
        }
        List<Double> prices = ownSellPrices.computeIfAbsent(sellKey(itemName),
                k -> java.util.Collections.synchronizedList(new ArrayList<>()));
        prices.add(price);
    }

    /** Learns from the inventory whether this item stacks (call while the items are in it). */
    private void learnStacking(String itemName) {
        long[] stacks = ScreenUtil.inventoryStacks(itemName);
        if (stacks[1] > stacks[0]) {
            singleStack.put(sellKey(itemName), false);
        } else if (stacks[0] >= 2) {
            singleStack.put(sellKey(itemName), true);
        }
    }

    /** Inventory slots {@code qty} items need (unknown items count as stacking to 64). */
    private int slotsNeeded(String itemName, long qty) {
        if (qty <= 0) {
            return 0;
        }
        boolean single = Boolean.TRUE.equals(singleStack.get(sellKey(itemName)));
        return (int) Math.min(36, single ? qty : (qty + 63) / 64);
    }

    /**
     * Room for {@code qty} items coming back from a cancelled sell offer, with one slot to
     * spare. A cancelled offer returns all its items at once; what does not fit goes to the
     * stash and the inventory is full.
     */
    private boolean inventoryRoomFor(String itemName, long qty) {
        return ScreenUtil.freeInventorySlots() - 1 >= slotsNeeded(itemName, qty);
    }

    private void sleepOrStop(long ms) {
        long end = System.currentTimeMillis() + Math.max(1L, ms);
        while (System.currentTimeMillis() < end) {
            checkStop();
            long remaining = end - System.currentTimeMillis();
            if (remaining <= 0) {
                break;
            }
            try {
                Thread.sleep(Math.min(remaining, 100L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                checkStop();
            }
        }
    }

    /** Start message: is item mode on, and which items it flips. */
    private String itemModeLine() {
        if (!cfg.onlyItemsMode) {
            return "§6[Flipper] §7Item mode §cOFF §7· flips the best Bazaar items (analyzer)";
        }
        java.util.List<String> items = cfg.onlyItems == null ? java.util.List.of() : cfg.onlyItems;
        if (items.isEmpty()) {
            return "§6[Flipper] §7Item mode §eON §7but the list is empty §8· §7flips the best Bazaar items (analyzer)";
        }
        String shown = items.size() <= 4 ? String.join(", ", items)
                : String.join(", ", items.subList(0, 4)) + " +" + (items.size() - 4);
        return "§6[Flipper] §7Item mode §aON §7· " + items.size() + " item"
                + (items.size() == 1 ? "" : "s") + ": §f" + shown;
    }

    private void jitterSleepOrStop(long base, long spread) {
        sleepOrStop(ScreenUtil.jitterAround(base, spread));
    }

    private void run() {
        chat("\u00a76[Flipper] \u00a7aBazaar flipper started \u00a77\u00b7 reserve \u00a7f" + ScreenUtil.formatCoins(cfg.reserveCoins) + " \u00a77\u00b7 max orders \u00a7f" + cfg.maxOrders + " \u00a77\u00b7 tax \u00a7f" + cfg.taxPercent + "%"
                + (cfg.maxCoinsPerItem > 0 ? " \u00a77\u00b7 max/item \u00a7f" + ScreenUtil.formatCoins(cfg.maxCoinsPerItem) : ""));
        chat(itemModeLine());
        long lastCycleAt = 0;
        long lastHeartbeatAt = System.currentTimeMillis();
        int watchdogStrikes = 0;
        long sessionStartAt = System.currentTimeMillis();
        long sessionMs = cfg.sessionMinutes * 60_000L;
        long pauseMs = cfg.pauseMinutes * 60_000L;
        while (!stopRequested) {
            try {
                checkStop();
                heartbeat = System.currentTimeMillis();
                long heartbeatNow = System.currentTimeMillis();
                if (heartbeatNow - lastHeartbeatAt > 30_000L) {
                    lastHeartbeatAt = heartbeatNow;
                    watchdogStrikes++;
                    log("WATCHDOG: screen=" + ScreenUtil.currentScreen() + " paused=" + paused
                            + " onSkyBlock=" + ScreenUtil.onSkyBlock() + " combat=" + ScreenUtil.inCombatOrDead()
                            + " market=" + (market() != null ? market().products.size() : -1)
                            + " ownsGui=" + traderOwnsGui + " stop=" + stopRequested);
                    if (watchdogStrikes >= 3 && !isAhPriority()) {
                        log("WATCHDOG: Selbstheilung - schließe GUI und setze Flags zurück");
                        closeOwnGuiOnly();
                        traderOwnsGui = false;
                        SignInput.clear();
                        flowStartAt = 0;
                        watchdogStrikes = 0;
                    }
                }
                if (sessionMs > 0 && System.currentTimeMillis() - sessionStartAt >= sessionMs) {
                    cleanupGui();
                    chat("\u00a76[Flipper] \u00a77Session ended - pause " + cfg.pauseMinutes + " min.");
                    pauseInterruptibly(pauseMs);
                    if (stopRequested) {
                        break;
                    }
                    sessionStartAt = System.currentTimeMillis();
                    chat("\u00a76[Flipper] \u00a7aNew session started.");
                    continue;
                }
                if (!waitUntilSafe()) {
                    continue;
                }
                MarketData data = market();
                if (data == null) data = new MarketData();
                long now = System.currentTimeMillis();
                boolean urgent = crafts.wantsTick() || (cfg.normalFlipping || cfg.npcFlipping) && recentFillChat || cfg.normalFlipping
                        && (!ledger.inState(Trade.State.FILLED).isEmpty()
                        || !ledger.inState(Trade.State.SOLD).isEmpty()
                        || !ledger.inState(Trade.State.CLAIMED).isEmpty());
                boolean wake = parkedWake(data) || analysisArrived();
                if (resumeAfterAh.getAndSet(false) || now - lastCycleAt >= cfg.cycleIntervalSeconds * 1000L || urgent || wake) {
                    lastCycleAt = now;
                    cycleBusy = true;
                    try {
                        runTradingCycle(data);
                    } finally {
                        cycleBusy = false;
                    }
                }
                watchdogStrikes = 0;
                lastHeartbeatAt = System.currentTimeMillis();
                jitterSleepOrStop(400, 200);
            } catch (NpcOrderHandoff handoff) {
                cleanupGui();
                resumeAfterAh.set(true);
            } catch (TraderStoppedException stopped) {
                break;
            } catch (InterruptedException e) {
                stopRequested = true;
            } catch (Exception e) {
                System.out.println("[Flipper] cycle error: " + e.getMessage());
                e.printStackTrace();
                failPause("Unerwarteter Fehler: " + e.getMessage());
            }
        }
        running = false;
        state = State.IDLE;
        com.coflnet.flipper.analysis.MarketService.release("bazaar-flipper");
        cleanupGui();
    }

    private void runTradingCycle(MarketData data) {
        beat();
        parked = false;
        if (isAhPriority()) {
            closeBazaarGui();
            return;
        }
        if (orderCooldownActive()) {
            // Every order placed now fails anyway; wait for Hypixel's cooldown to end.
            logLimit("Bazaar-Cooldown aktiv - warte noch "
                    + (orderCooldownUntil - System.currentTimeMillis()) / 1000 + "s");
            cleanupGui();
            return;
        }
        long purse = ScreenUtil.readPurse();
        for (int attempt = 0; attempt < 3 && purse < 0; attempt++) {
            sleepOrStop(400);
            purse = ScreenUtil.readPurse();
        }
        if (purse < 0) {
            log("Purse nicht lesbar - Zyklus übersprungen");
            return;
        }
        crafts.loadProfile();
        if (cfg.normalFlipping && crafts.profileReady() && clearFullInventory(data)) {
            cleanupGui();
            return;
        }
        beat();
        if (stopRequested) {
            return;
        }
        boolean craftAction = crafts.step(data,cfg,purse,Math.max(0, investRoom()),lastScannedOrders);
        if (craftAction) {
            lastFullScanAt=0; lastOrdersScanAt=0;
            cleanupGui();
            return;
        }
        if (System.currentTimeMillis() - data.lastUpdated > MAX_MARKET_AGE_MS) {
            cleanupGui();
            return;
        }
        if (cfg.normalFlipping && !BazaarLimits.itemModeActive(cfg)) {
            normalCandidates(data,Math.max(0,Math.min(purse-cfg.reserveCoins-crafts.cashReserve(),investRoom())));
        }
        boolean ordersBusy = (cfg.normalFlipping || cfg.npcFlipping) && prioritizeExistingOrders(data);
        if (!ordersBusy && cfg.normalFlipping && crafts.profileReady()) {
            boolean placed = placeNewBuyOrders(data, purse);
            if (!placed) {
                replaceWorstOrderIfWorthwhile(data, purse);
            }
        } else if (cfg.normalFlipping && ordersBusy) {
            log("Orders noch nicht up-to-date - keine neuen Käufe");
        }
        if (cfg.normalFlipping && crafts.profileReady()) maybeReconcile();
        beat();
        park(data);
    }

    /** Ends a cycle on the open order screen (see {@link #parked}). */
    private void park(MarketData data) {
        if (stopRequested || isAhPriority() || !(cfg.normalFlipping || cfg.npcFlipping)
                || com.coflnet.lowballing.LowballingMod.holdsGui()) {
            cleanupGui();
            return;
        }
        SignInput.clear();
        if (ScreenUtil.currentScreen() != ScreenUtil.BzScreen.ORDERS) {
            cleanupGui();
            if (!openOrdersGui()) {
                return;
            }
            waitForOrderGuiStable(2500);
        }
        if (ScreenUtil.currentScreen() != ScreenUtil.BzScreen.ORDERS || isAhPriority()) {
            return;
        }
        flowStartAt = 0;
        parkedRows = parkedRowsKey();
        parkedMarketStamp = data == null ? 0 : data.lastUpdated;
        parked = true;
    }

    private static String parkedRowsKey() {
        StringBuilder key = new StringBuilder();
        for (ScreenUtil.GuiOrder o : ScreenUtil.scanOrders()) {
            key.append(o.sellSide ? 'S' : 'B').append(o.itemName).append(':').append(o.filled).append('/')
                    .append(o.amount).append('@').append(o.unitPrice).append(o.claimable).append(';');
        }
        return key.toString();
    }

    /**
     * While parked: true when something needs a look right now (new Bazaar prices, the open
     * order screen changed). When someone else closed the screen the flipper just stops
     * idling there; its next regular cycle opens it again.
     */
    private boolean parkedWake(MarketData data) {
        if (!parked) {
            return false;
        }
        if (isAhPriority() || ScreenUtil.currentScreen() != ScreenUtil.BzScreen.ORDERS) {
            // Someone else took the screen (AH, NPC flipper, the player): it is theirs now.
            parked = false;
            traderOwnsGui = false;
            return false;
        }
        if (data != null && data.lastUpdated != parkedMarketStamp) {
            return true;
        }
        String rows = parkedRowsKey();
        if (!rows.equals(parkedRows)) {
            long now = System.currentTimeMillis();
            if (now - lastParkLiveLogAt > 60_000L) {
                lastParkLiveLogAt = now;
                log("Order-Screen hat sich live geändert - prüfe sofort");
            }
            lastOrdersScanAt = 0;
            return true;
        }
        return false;
    }

    private void cleanupGui() {
        if (isAhPriority()) {
            // The GUI and the sign text belong to someone else now.
            traderOwnsGui = false;
            flowStartAt = 0;
            closeBazaarGui();
            return;
        }
        if (traderOwnsGui) {
            traderOwnsGui = false;
            ScreenUtil.closeAndWait(250);
        }
        SignInput.clear();
        flowStartAt = 0;
    }

    private boolean stuck() {
        return flowStartAt > 0 && System.currentTimeMillis() - flowStartAt > STUCK_LIMIT_MS;
    }

    private void pauseInterruptibly(long totalMs) {
        checkStop();
        long deadline = System.currentTimeMillis() + totalMs;
        while (System.currentTimeMillis() < deadline && !stopRequested) {
            beat();
            sleepOrStop(500);
        }
    }

    private void failPause(String reason) {
        if (isAhPriority()) {
            log("Unterbrochen (AH hat Vorrang): " + reason);
            cleanupGui();
            return;
        }
        log("Bazaar-Aktion nicht bestätigt: " + reason);
        if (troubleSince == 0) {
            troubleSince = System.currentTimeMillis();
        }
        lastTrouble = reason;
        cleanupGui();
        ScreenUtil.BzScreen current = ScreenUtil.currentScreen();
        if (current == ScreenUtil.BzScreen.BAZAAR || current == ScreenUtil.BzScreen.PRODUCT
                || current == ScreenUtil.BzScreen.SEARCH || current == ScreenUtil.BzScreen.BUY_AMOUNT
                || current == ScreenUtil.BzScreen.BUY_PRICE || current == ScreenUtil.BzScreen.BUY_CONFIRM
                || current == ScreenUtil.BzScreen.SELL_AMOUNT || current == ScreenUtil.BzScreen.SELL_PRICE
                || current == ScreenUtil.BzScreen.SELL_CONFIRM || current == ScreenUtil.BzScreen.ORDERS
                || current == ScreenUtil.BzScreen.ORDER_OPTIONS || current == ScreenUtil.BzScreen.SIGN) {
            ScreenUtil.closeCurrentScreen();
        }
        if (!isAhPriority()) sleepOrStop(750);
    }

    private boolean waitUntilSafe() throws InterruptedException {
        checkStop();
        long lastHeartbeatAt = System.currentTimeMillis();
        int watchdogStrikes = 0;
        while (!stopRequested) {
            heartbeat = System.currentTimeMillis();
            long heartbeatNow = System.currentTimeMillis();
            if (isAhPriority()) {
                // Waiting for the AH flipper is no hang. This watchdog used to
                // close whatever was open after 90 s, also the AH's listing menu.
                lastHeartbeatAt = heartbeatNow;
                watchdogStrikes = 0;
                closeBazaarGui();
                sleepOrStop(100);
                continue;
            }
            if (heartbeatNow - lastHeartbeatAt > 30_000L) {
                lastHeartbeatAt = heartbeatNow;
                watchdogStrikes++;
                log("WATCHDOG(wait): screen=" + ScreenUtil.currentScreen() + " paused=" + paused
                        + " onSkyBlock=" + ScreenUtil.onSkyBlock() + " combat=" + ScreenUtil.inCombatOrDead()
                        + " market=" + (market() != null ? market().products.size() : -1)
                        + " ownsGui=" + traderOwnsGui + " stop=" + stopRequested);
                if (watchdogStrikes >= 3) {
                    log("WATCHDOG: Selbstheilung - schließe GUI und setze Flags zurück");
                    closeOwnGuiOnly();
                    traderOwnsGui = false;
                    SignInput.clear();
                    flowStartAt = 0;
                    watchdogStrikes = 0;
                }
            }
            boolean blocked = paused || !ScreenUtil.onSkyBlock() || ScreenUtil.inCombatOrDead();
            if (blocked && parked) {
                // Paused, left SkyBlock or fighting: stop idling on the order screen.
                parked = false;
                cleanupGui();
            }
            if (paused) {
                sleepOrStop(500);
                continue;
            }
            if (!ScreenUtil.onSkyBlock()) {
                sleepOrStop(1000);
                continue;
            }
            if (ScreenUtil.inCombatOrDead()) {
                sleepOrStop(1000);
                continue;
            }
            ScreenUtil.BzScreen screen = ScreenUtil.currentScreen();
            if (parked && traderOwnsGui && screen == ScreenUtil.BzScreen.ORDERS) {
                // Idling on the open order screen (see parked): that is the safe state.
                return true;
            }
            if (traderOwnsGui) {
                traderOwnsGui = false;
                ScreenUtil.closeAndWait(250);
                continue;
            }
            if (screen == ScreenUtil.BzScreen.BAZAAR || screen == ScreenUtil.BzScreen.PRODUCT
                    || screen == ScreenUtil.BzScreen.SEARCH || screen == ScreenUtil.BzScreen.ORDERS
                    || screen == ScreenUtil.BzScreen.ORDER_OPTIONS || screen == ScreenUtil.BzScreen.BUY_AMOUNT
                    || screen == ScreenUtil.BzScreen.BUY_PRICE || screen == ScreenUtil.BzScreen.BUY_CONFIRM
                    || screen == ScreenUtil.BzScreen.SELL_AMOUNT || screen == ScreenUtil.BzScreen.SELL_PRICE
                    || screen == ScreenUtil.BzScreen.SELL_CONFIRM || screen == ScreenUtil.BzScreen.SIGN) {
                log("Übrig gebliebene Bazaar-GUI geschlossen: " + screen);
                ScreenUtil.closeAndWait(250);
                continue;
            }
            if (screen == ScreenUtil.BzScreen.NONE) {
                return true;
            }
            sleepOrStop(250);
        }
        return false;
    }

    /**
     * The analysis of the market service, if it is recent and planned for at least the current
     * free inventory (the plans are trimmed to {@code bankroll} by {@link FlipAnalyzer#select}).
     * Also tells the service what to plan with next.
     */
    private List<FlipAnalyzer.FlipPlan> normalCandidates(MarketData quotes, double bankroll) {
        int inventory = ScreenUtil.freeInventorySlots();
        com.coflnet.flipper.analysis.MarketService.updateBudget(bankroll, inventory);
        var view = com.coflnet.flipper.analysis.MarketService.view();
        long age = System.currentTimeMillis() - view.computedAt();
        boolean usable = view.inventory() <= inventory && age < 45_000;
        // No usable analysis yet: the run loop starts the next cycle as soon as one arrives,
        // instead of waiting a whole cycle with free slots.
        awaitingAnalysisAfter = usable ? -1 : view.computedAt();
        return usable ? view.candidates() : List.of();
    }

    /** computedAt of the analysis that was not usable; -1 when nothing waits for one. */
    private volatile long awaitingAnalysisAfter = -1;

    private boolean analysisArrived() {
        long after = awaitingAnalysisAfter;
        return after >= 0 && com.coflnet.flipper.analysis.MarketService.view().computedAt() > after;
    }

    private void sendCommand(String command) {
        checkStop();
        if (isAhPriority()) {
            return;
        }
        long now = System.currentTimeMillis();
        long wait = lastChatAt + CHAT_MIN_INTERVAL_MS - now;
        if (wait > 0) {
            sleepOrStop(wait + 150);
        }
        ScreenUtil.onClient(() -> {
            net.minecraft.client.Minecraft client = net.minecraft.client.Minecraft.getInstance();
            if (!isAhPriority() && client.player != null && client.getConnection() != null) {
                client.getConnection().sendCommand(command);
            }
        });
        lastChatAt = System.currentTimeMillis();
    }

    private void click(int slot, int button) {
        checkStop();
        if (isAhPriority()) {
            return;
        }
        if (stuck()) {
            log("Stuck erkannt - erzwinge GUI-Close (Esc)");
            cleanupGui();
            return;
        }
        long now = System.currentTimeMillis();
        long wait = lastClickAt + CLICK_MIN_INTERVAL_MS - now;
        if (wait > 0) {
            sleepOrStop(wait);
        }
        String name = ScreenUtil.slotName(slot);
        log("Klick Slot " + slot + " (button " + button + ") Item: " + name);
        ScreenUtil.clickSlot(slot, button);
        lastClickAt = System.currentTimeMillis();
    }

    private void clickDelay() {
        checkStop();
        long now = System.currentTimeMillis();
        long wait = lastClickAt + CLICK_MIN_INTERVAL_MS - now;
        if (wait > 0) {
            sleepOrStop(wait);
        }
        lastClickAt = System.currentTimeMillis();
    }

    private boolean screenGone() {
        ScreenUtil.BzScreen screen = ScreenUtil.currentScreen();
        if (screen == ScreenUtil.BzScreen.NONE) {
            traderOwnsGui = false;
            log("GUI wurde extern geschlossen - breche Schritt ab");
            return true;
        }
        return false;
    }

    private boolean clickByName(String text, int button, long timeoutMs, String what) {
        checkStop();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !stopRequested) {
            beat();
            if (isAhPriority()) {
                return false;
            }
            if (stuck() || screenGone()) {
                cleanupGui();
                return false;
            }
            clickDelay();
            if (ScreenUtil.clickIfNameContains(text, button)) {
                log("Klick verifiziert: " + what);
                return true;
            }
            sleepOrStop(100);
        }
        log("Klick-Ziel nicht gefunden: " + what);
        return false;
    }

    private boolean clickExactName(String text, int button, long timeoutMs, String what) {
        checkStop();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !stopRequested) {
            beat();
            if (isAhPriority()) {
                return false;
            }
            if (stuck() || screenGone()) {
                cleanupGui();
                return false;
            }
            clickDelay();
            if (ScreenUtil.clickIfNameExact(text, button)) {
                log("Klick verifiziert (exakt): " + what);
                return true;
            }
            sleepOrStop(100);
        }
        log("Exaktes Klick-Ziel nicht gefunden: " + what);
        return false;
    }

    private boolean clickSign(long timeoutMs, String what) {
        checkStop();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !stopRequested) {
            beat();
            if (isAhPriority()) {
                return false;
            }
            if (stuck() || screenGone()) {
                cleanupGui();
                return false;
            }
            clickDelay();
            if (ScreenUtil.clickSignSlot(0)) {
                log("Klick verifiziert: " + what);
                return true;
            }
            sleepOrStop(150);
        }
        log("Sign nicht gefunden: " + what);
        return false;
    }

    private boolean clickOrder(String displayName, boolean sellSide, int button, long timeoutMs, String what) {
        checkStop();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !stopRequested) {
            beat();
            if (isAhPriority()) {
                return false;
            }
            if (stuck() || screenGone()) {
                cleanupGui();
                return false;
            }
            clickDelay();
            if (ScreenUtil.clickOrderEntry(displayName, sellSide, button)) {
                log("Klick verifiziert: " + what);
                return true;
            }
            sleepOrStop(400);
        }
        log("Order-Eintrag nicht gefunden: " + what);
        return false;
    }

    private boolean clickConfirmAtomic(String acceptContains, long timeoutMs) {
        checkStop();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !stopRequested) {
            beat();
            if (isAhPriority()) {
                return false;
            }
            if (stuck() || screenGone()) {
                cleanupGui();
                return false;
            }
            clickDelay();
            long clickAt = System.currentTimeMillis();
            if (ScreenUtil.clickConfirmItem(acceptContains)) {
                lastConfirmClickAt = clickAt;
                log("Klick verifiziert: Confirm (" + acceptContains + ")");
                return true;
            }
            sleepOrStop(400);
        }
        log("Confirm-Button nicht gefunden: " + acceptContains);
        return false;
    }

    /** Returns the confirmed unit price, or zero when the offer must be deferred. */
    private double clickSellConfirm(DoublePredicate canSell, long timeoutMs) {
        var origin = currentGui();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !isStopRequested() && !isAhPriority()
                && ScreenUtil.currentScreen() == ScreenUtil.BzScreen.SELL_CONFIRM) {
            beat();
            clickDelay();
            long clickAt = System.currentTimeMillis();
            ScreenUtil.SellConfirmation confirm = ScreenUtil.clickSellConfirmation(origin,
                    price -> System.currentTimeMillis() < deadline && !isStopRequested()
                            && !isAhPriority() && canSell.test(price));
            if (confirm != null) {
                if (confirm.clicked()) {
                    lastConfirmClickAt = clickAt;
                    return confirm.price();
                }
                return 0;
            }
            sleepOrStop(150);
        }
        return 0;
    }

    private boolean openBazaar() {
        if (isAhPriority()) {
            return false;
        }
        ScreenUtil.BzScreen screen = ScreenUtil.currentScreen();
        if (screen == ScreenUtil.BzScreen.NONE) {
            long now = System.currentTimeMillis();
            if (now - lastBazaarFailAt < 15_000L) {
                return false;
            }
            sendCommand("bz");
            if (waitForScreenCancel(ScreenUtil.BzScreen.BAZAAR, 10_000)) {
                traderOwnsGui = true;
                flowStartAt = System.currentTimeMillis();
                return true;
            }
            if (waitForScreenCancel(ScreenUtil.BzScreen.PRODUCT, 3000)) {
                traderOwnsGui = true;
                flowStartAt = System.currentTimeMillis();
                return true;
            }
            if (isAhPriority()) {
                return false;
            }
            lastBazaarFailAt = now;
            chat("\u00a76[Flipper] \u00a7cCould not open Bazaar (Booster Cookie active?).");
            return false;
        }
        if (screen == ScreenUtil.BzScreen.BAZAAR || screen == ScreenUtil.BzScreen.PRODUCT
                || screen == ScreenUtil.BzScreen.SEARCH) {
            traderOwnsGui = true;
            return true;
        }
        if (screen == ScreenUtil.BzScreen.ORDERS || screen == ScreenUtil.BzScreen.ORDER_OPTIONS) {
            ScreenUtil.closeCurrentScreen();
            sleepOrStop(300);
            return openBazaar();
        }
        if (closeOwnScreen()) {
            return openBazaar();
        }
        log("Fremder Screen offen - warte auf Schließen: " + screen + " '" + ScreenUtil.screenTitle() + "'");
        long deadline = System.currentTimeMillis() + 25_000;
        while (System.currentTimeMillis() < deadline && !stopRequested) {
            beat();
            sleepOrStop(250);
            screen = ScreenUtil.currentScreen();
            if (screen == ScreenUtil.BzScreen.NONE) {
                return openBazaar();
            }
            if (screen == ScreenUtil.BzScreen.BAZAAR || screen == ScreenUtil.BzScreen.PRODUCT
                    || screen == ScreenUtil.BzScreen.SEARCH) {
                traderOwnsGui = true;
                return true;
            }
            if (screen == ScreenUtil.BzScreen.ORDERS || screen == ScreenUtil.BzScreen.ORDER_OPTIONS) {
                ScreenUtil.closeCurrentScreen();
                sleepOrStop(300);
            }
        }
        log("Fremder Screen blieb offen");
        return false;
    }

    private boolean openOrdersGui() {
        if (isAhPriority()) {
            return false;
        }
        ScreenUtil.BzScreen screen = ScreenUtil.currentScreen();
        if (screen == ScreenUtil.BzScreen.NONE) {
            long now = System.currentTimeMillis();
            if (now - lastOrdersFailAt < 15_000L) {
                return false;
            }
            sendCommand("managebazaarorders");
            if (waitForScreenCancel(ScreenUtil.BzScreen.ORDERS, 12_000)) {
                ordersOpenedAt = System.currentTimeMillis();
                lastOrdersFailAt = 0;
                traderOwnsGui = true;
                flowStartAt = System.currentTimeMillis();
                return true;
            }
            if (isAhPriority()) {
                return false;
            }
            lastOrdersFailAt = now;
            chat("\u00a76[Flipper] \u00a7cCould not open Orders GUI.");
            return false;
        }
        if (screen == ScreenUtil.BzScreen.ORDERS) {
            traderOwnsGui = true;
            return true;
        }
        if (screen == ScreenUtil.BzScreen.BAZAAR || screen == ScreenUtil.BzScreen.PRODUCT
                || screen == ScreenUtil.BzScreen.SEARCH || screen == ScreenUtil.BzScreen.ORDER_OPTIONS) {
            ScreenUtil.closeCurrentScreen();
            sleepOrStop(300);
            return openOrdersGui();
        }
        if (closeOwnScreen()) {
            return openOrdersGui();
        }
        log("Fremder Screen offen - warte auf Schließen: " + screen + " '" + ScreenUtil.screenTitle() + "'");
        long deadline = System.currentTimeMillis() + 25_000;
        while (System.currentTimeMillis() < deadline && !stopRequested) {
            beat();
            sleepOrStop(250);
            screen = ScreenUtil.currentScreen();
            if (screen == ScreenUtil.BzScreen.NONE) {
                return openOrdersGui();
            }
            if (screen == ScreenUtil.BzScreen.ORDERS) {
                traderOwnsGui = true;
                return true;
            }
        }
        log("Fremder Screen blieb offen");
        return false;
    }

    private boolean searchProduct(String displayName, String productId) {
        String remembered = cfg.searchNameOverrides.get(displayName);
        if (remembered != null) {
            log("Gespeicherter Suchname: " + remembered);
            if (searchProductOnce(remembered, productId)) {
                return true;
            }
        }
        if (searchProductOnce(displayName, productId)) {
            return true;
        }
        String cleaned = displayName.replaceAll("[^\\p{L}\\p{N}\\s]", "").trim();
        if (!cleaned.isEmpty() && !cleaned.equalsIgnoreCase(displayName)) {
            log("2. Such-Versuch ohne Sonderzeichen: " + cleaned);
            if (searchProductOnce(cleaned, productId)) {
                cfg.searchNameOverrides.put(displayName, cleaned);
                cfg.save();
                log("Suchname gemerkt: " + displayName + " -> " + cleaned);
                return true;
            }
        }
        return false;
    }

    private boolean productPageMatches(String productId, String fallbackName) {
        String actual = ScreenUtil.productName();
        if (actual == null || actual.isBlank()) {
            log("Produktname nicht lesbar - breche sicher ab");
            return false;
        }
        String expected = productId != null ? ItemNames.displayName(productId) : fallbackName;
        if (!ScreenUtil.sameName(actual, expected)) {
            log("Falsche Produktseite: erwartet='" + expected + "' tatsächlich='" + actual + "'");
            return false;
        }
        return true;
    }

    private boolean actualProductPriceSane(String productId, double buyPrice, double sellPrice) {
        BazaarPriceHistory.Snapshot history = BazaarPriceHistory.cached(productId);
        if (cfg.requireHistoricalPrice) {
            if (history == null || history.volume < cfg.minHistoryVolume) {
                log("Weekly-Avg-Check: keine ausreichende Historie fuer " + productId
                        + " volume=" + (history != null ? history.volume : -1));
                return false;
            }
            double reference = history.referencePrice();
            if (reference <= 0) {
                log("Weekly-Avg-Check: ungueltige Referenz fuer " + productId);
                return false;
            }
            double buyDeviation = Math.abs(buyPrice - reference) / reference * 100.0;
            double sellDeviation = Math.abs(sellPrice - reference) / reference * 100.0;
            if (buyDeviation > cfg.maxHistoricalDeviationPercent
                    || sellDeviation > cfg.maxHistoricalDeviationPercent) {
                log(String.format(java.util.Locale.US,
                        "Weekly-Avg-Check FAIL %s: ref=%.1f buy=%.1f(%.1f%%) sell=%.1f(%.1f%%) max=%.1f%%",
                        productId, reference, buyPrice, buyDeviation, sellPrice, sellDeviation,
                        cfg.maxHistoricalDeviationPercent));
                return false;
            }
            log(String.format(java.util.Locale.US,
                    "Weekly-Avg-Check PASS %s: ref=%.1f buy=%.1f(%.1f%%) sell=%.1f(%.1f%%)",
                    productId, reference, buyPrice, buyDeviation, sellPrice, sellDeviation));
        }

        MarketData current = market();
        MarketData.Product actual = current != null ? current.products.get(productId) : null;
        if (actual == null) {
            log("Live-Preis-Check: Produkt fehlt: " + productId);
            return false;
        }
        double liveBuyReference = actual.avgSellPrice > 0 ? actual.avgSellPrice : actual.bestAsk;
        double liveSellReference = actual.avgBuyPrice > 0 ? actual.avgBuyPrice : actual.bestBid;
        if (liveBuyReference > 0) {
            double deviation = Math.abs(buyPrice - liveBuyReference) / liveBuyReference * 100.0;
            if (deviation > cfg.maxHistoricalDeviationPercent) {
                log(String.format(java.util.Locale.US,
                        "Live-Preis-Check FAIL %s buy: ref=%.1f buy=%.1f (%.1f%%)",
                        productId, liveBuyReference, buyPrice, deviation));
                return false;
            }
        }
        if (liveSellReference > 0) {
            double deviation = Math.abs(sellPrice - liveSellReference) / liveSellReference * 100.0;
            if (deviation > cfg.maxHistoricalDeviationPercent) {
                log(String.format(java.util.Locale.US,
                        "Live-Preis-Check FAIL %s sell: ref=%.1f sell=%.1f (%.1f%%)",
                        productId, liveSellReference, sellPrice, deviation));
                return false;
            }
        }
        return true;
    }

    private boolean searchProductOnce(String displayName, String productId) {
        if (isAhPriority() || displayName == null || displayName.isBlank()) return false;
        var initial = ScreenUtil.currentScreen();
        if (initial != ScreenUtil.BzScreen.NONE) {
            if (!traderOwnsGui && initial != ScreenUtil.BzScreen.BAZAAR && initial != ScreenUtil.BzScreen.SEARCH
                    && initial != ScreenUtil.BzScreen.PRODUCT && initial != ScreenUtil.BzScreen.ORDERS
                    && initial != ScreenUtil.BzScreen.ORDER_OPTIONS) return false;
            traderOwnsGui = true;
            cleanupGui();
        }
        checkStop();
        if (isAhPriority()) return false;
        String query = displayName.replaceAll("[\\p{Cntrl}\\p{Co}]", "").strip();
        if (query.isBlank()) return false;
        sendCommand("bazaar " + query);
        traderOwnsGui = true;
        flowStartAt = System.currentTimeMillis();
        long deadline = flowStartAt + 10_000;
        int clicks = 0;
        while (System.currentTimeMillis() < deadline && !stopRequested && !isAhPriority()) {
            ScreenUtil.BzScreen current = ScreenUtil.currentScreen();
            if (current == ScreenUtil.BzScreen.PRODUCT) {
                if (productPageMatches(productId, displayName)) {
                    return true;
                }
                cleanupGui();
                return false;
            }
            if (stuck()) {
                cleanupGui();
                return false;
            }
            if (clicks < 2 && current != ScreenUtil.BzScreen.NONE
                    && current != ScreenUtil.BzScreen.SIGN
                    && current != ScreenUtil.BzScreen.UNKNOWN) {
                long clickStart = System.currentTimeMillis();
                if (clickExactName(displayName, 0, 2500, "Such-Ergebnis: " + displayName)) {
                    clicks++;
                    if (waitForScreenCancel(ScreenUtil.BzScreen.PRODUCT, 650) && productPageMatches(productId, displayName)) return true;
                    for (BazaarChatListener.ChatEntry entry : BazaarChatListener.since(clickStart)) {
                        if (entry.text.toLowerCase().contains("mutation")) {
                            if (productId != null && !cfg.blacklist.contains(productId)) {
                                cfg.blacklist.add(productId);
                                cfg.save();
                            }
                            chat("\u00a76[Flipper] \u00a7cNo Bazaar item - permanently blacklisted: \u00a7f" + displayName);
                            cleanupGui();
                            return false;
                        }
                    }
                    continue;
                }
            }
            sleepOrStop(100);
        }
        log("Produktseite nach Suche nicht erreicht. " + ScreenUtil.screenDebugInfo());
        return false;
    }

    private boolean placeBuyOrder(Trade trade, FlipAnalyzer.FlipPlan plan) {
        if (crafts.reserved(plan.productId) || !cfg.normalFlipping) return false;
        return placeBuyOrder(trade,plan,null,null);
    }

    private boolean placeBuyOrder(Trade trade, FlipAnalyzer.FlipPlan plan, java.util.function.BooleanSupplier affordable, Runnable craftConfirm) {
        if (com.coflnet.ahflipper.NpcFlipper.isReservedItem(plan.productId)) return false;
        checkStop();
        beat();
        lastFailureItemSpecific = false;
        log("Platziere Buy Order: " + plan.qty + "x " + plan.displayName + " @ " + plan.buyPrice);
        if (!searchProduct(plan.displayName, plan.productId)) {
            log("searchProduct fehlgeschlagen: " + plan.displayName);
            // With the menu gone, this says nothing about the item.
            lastFailureItemSpecific = !isAhPriority()
                    && ScreenUtil.currentScreen() != ScreenUtil.BzScreen.NONE;
            cleanupGui();
            return false;
        }
        if (ScreenUtil.currentScreen() != ScreenUtil.BzScreen.PRODUCT) {
            log("Nicht auf Produktseite vor Buy-Button. " + ScreenUtil.screenDebugInfo());
            cleanupGui();
            return false;
        }
        if (!productPageMatches(plan.productId, plan.displayName)) {
            chat("\u00a76[Flipper] \u00a7cWrong product detected - purchase cancelled: \u00a7f" + plan.displayName);
            lastFailureItemSpecific = true;
            cleanupGui();
            return false;
        }
        String actualId = ItemNames.productId(ScreenUtil.productName());
        if (craftConfirm == null && !actualProductPriceSane(actualId, plan.buyPrice, plan.sellPrice)) {
            chat("\u00a76[Flipper] \u00a7cWeekly average check failed - purchase cancelled: \u00a7f" + plan.displayName);
            lastFailureItemSpecific = true;
            cleanupGui();
            return false;
        }
        if (!clickByName("Create Buy Order", 0, 5000, "Create Buy Order")) {
            log("Create Buy Order Button nicht gefunden");
            cleanupGui();
            return false;
        }
        if (!waitForScreenCancel(ScreenUtil.BzScreen.BUY_AMOUNT, 6000)) {
            log("BUY_AMOUNT Screen nicht erreicht");
            cleanupGui();
            return false;
        }
        setSign(String.valueOf(plan.qty));
        if (!clickSign(5000, "Mengen-Sign")) {
            log("Mengen-Sign nicht gefunden");
            cleanupGui();
            return false;
        }
        if (!waitForScreenCancel(ScreenUtil.BzScreen.BUY_PRICE, 6000)) {
            log("BUY_PRICE Screen nicht erreicht");
            cleanupGui();
            return false;
        }
        sleepOrStop(ScreenUtil.jitter(200));
        setSign(ScreenUtil.formatPrice(plan.buyPrice));
        if (!clickSign(5000, "Preis-Sign")) {
            log("Preis-Sign nicht gefunden");
            cleanupGui();
            return false;
        }
        if (!waitForScreenCancel(ScreenUtil.BzScreen.BUY_CONFIRM, 6000)) {
            log("BUY_CONFIRM Screen nicht erreicht");
            cleanupGui();
            return false;
        }
        sleepOrStop(ScreenUtil.jitter(200));
        if (craftConfirm != null) {
            if (!craftCanClick() || !affordable.getAsBoolean()) return false;
            craftConfirm.run();
        }
        if (!clickConfirmAtomic("Buy Order", 8000)) {
            log("Confirm-Button nicht gefunden");
            cleanupGui();
            return false;
        }
        if (!waitForConfirmChat("Buy Order Setup!", 12_000)) {
            log("Keine 'Buy Order Setup!' Bestätigung im Chat");
            cleanupGui();
            return false;
        }
        trade.cost = plan.qty * plan.buyPrice;
        trade.buyPrice = plan.buyPrice;
        trade.sellPrice = plan.sellPrice;
        beat();
        cleanupGui();
        return true;
    }

    private boolean fitsDailyBudget(FlipAnalyzer.FlipPlan plan, MarketData data) {
        double needed = plan.qty * (plan.buyPrice + plan.sellPrice)
                + crafts.dailyReserve() + com.coflnet.ahflipper.NpcFlipper.budgetReserve(data);
        for (Trade.State state : List.of(Trade.State.BUY_OPEN, Trade.State.FILLED, Trade.State.CLAIMED)) {
            for (Trade trade : ledger.inState(state)) {
                if (isNpcTrade(trade)) continue;
                needed += trade.qty * Math.max(trade.buyPrice, trade.sellPrice);
            }
        }
        return needed <= BazaarDailyLimit.remaining();
    }

    private boolean placeNewBuyOrders(MarketData data, long purse) {
        if (BazaarDailyLimit.reached()) {
            long now = System.currentTimeMillis();
            if (now - lastDailyLimitLogAt > 60_000L) {
                lastDailyLimitLogAt = now;
                chat("\u00a76[Flipper] \u00a7cDaily Bazaar limit reached \u00a77("
                        + BazaarDailyLimit.summary()
                        + "). No new buy orders until 00:00 UTC.");
            }
            return false;
        }
        if (orderLimitReached) {
            log("Order-Limit erreicht - warte auf Claim/Cancel, keine neuen Käufe");
            return false;
        }
        if (BazaarLimits.sessionCapReached(cfg)) {
            if (BazaarLimits.announceCap()) {
                chat("§6[Flipper] §eSession limit "
                        + ScreenUtil.formatCoins(cfg.maxCoinsPerSessionMillions * 1_000_000.0)
                        + " in sell offers reached - no new buy orders, only selling.");
            }
            return false;
        }
        double bankroll = Math.max(0, purse - cfg.reserveCoins - crafts.cashReserve());
        double investRoom = investRoom();
        if (investRoom <= 0) {
            logLimit("Max investiert erreicht ("
                    + ScreenUtil.formatCoins(cfg.maxInvestedMillions * 1_000_000.0) + ") - keine neuen Käufe");
            return false;
        }
        bankroll = Math.min(bankroll, investRoom);
        if (bankroll <= 0) {
            long now = System.currentTimeMillis();
            if (now - lastLowBankrollAt > 10 * 60 * 1000L) {
                lastLowBankrollAt = now;
                chat("\u00a76[Flipper] \u00a7cNot enough coins \u00a77\u00b7 purse \u00a7f" + ScreenUtil.formatCoins(purse) + " \u00a77\u00b7 reserve \u00a7f" + ScreenUtil.formatCoins(cfg.reserveCoins));
            }
            return false;
        }
        if(crafts.normalFreeSlots(cfg,lastScannedOrders)<2) {
            logSkip("Keine neuen Käufe: Reihen " + BazaarLimits.countedOrders(lastScannedOrders) + "/"
                    + Math.min(14, cfg.maxOrders) + " belegt, NPC hält " + (Math.min(14, cfg.maxOrders)
                    - com.coflnet.ahflipper.NpcFlipper.regularSlots(cfg.maxOrders)) + ", Craft hält "
                    + crafts.craftReserve(cfg) + ", frei für normale Flips " + crafts.normalFreeSlots(cfg,lastScannedOrders));
            return false;
        }
        var refreshedBook=craftBook();
        if(refreshedBook==null) return false;
        int open = lastScannedOrderCount;
        int availableSlots = crafts.normalFreeSlots(cfg,refreshedBook)/2;
        if (availableSlots <= 0) {
            return false;
        }
        Set<String> existing = new HashSet<>();
        for (String id : itemBlacklist.keySet()) {
            if (isBlacklisted(id)) {
                existing.add(id);
            }
        }
        existing.addAll(crafts.ids());
        existing.addAll(scannedOrderProductIds);
        for (var o : lastScannedOrders) existing.add(ItemNames.productId(o.itemName));
        List<FlipAnalyzer.FlipPlan> plans;
        if (BazaarLimits.itemModeActive(cfg)) {
            // Item mode: no analysis, just buy the listed items (selling runs as usual).
            plans = itemModePlans(data, bankroll, availableSlots, existing);
        } else {
            existing.addAll(BazaarLimits.excludedByItemMode(cfg, data));
            // A co-op member flipping at the same time gets its share of the items (CoopActivity).
            plans = FlipAnalyzer.select(data,cfg,bankroll,existing,availableSlots,normalCandidates(data,bankroll)
                    .stream().filter(plan -> CoopActivity.mine(plan.productId)).toList());
        }
        cachePlans(plans);
        log("Neue Käufe: " + plans.size() + " Kandidaten, Bankroll=" + bankroll + ", Slots=" + availableSlots);
        int placed = 0;
        double plannedSpend = 0;
        for (FlipAnalyzer.FlipPlan plan : plans) {
            if (placed >= Math.min(availableSlots, cfg.maxNewOrdersPerCycle) || stopRequested) {
                break;
            }
            if (cfg.requireHistoricalPrice && BazaarPriceHistory.cachedOrPrefetch(plan.productId) == null) {
                continue;
            }
            double cost = plan.qty * plan.buyPrice;
            if (!fitsDailyBudget(plan, data) || plannedSpend + cost > investRoom) {
                continue; // would go over "max invested"
            }
            plannedSpend += cost;
            Trade trade = new Trade();
            trade.productId = plan.productId;
            trade.displayName = plan.displayName;
            trade.qty = plan.qty;
            trade.buyPrice = plan.buyPrice;
            trade.sellPrice = plan.sellPrice;
            trade.createdAt = System.currentTimeMillis();
            ledger.add(trade);
            if (placeBuyOrder(trade, plan)) {
                trade.state = Trade.State.BUY_OPEN;
                ledger.update(trade);
                chat("\u00a76[Flipper] \u00a7aBuy Order: \u00a7f" + plan.qty + "x " + plan.displayName + " \u00a77@ \u00a7f" + ScreenUtil.formatPrice(plan.buyPrice));
                log(String.format(java.util.Locale.US,
                        "Formel %s: B=%.1f S=%.1f m=%.2f v=%.2f/h u=%.2f/%.2f c=%.3f q=%d "
                                + "P=%.0f r=%.2f e=%.4f Lim/h=%.0f λ=%.4f Score=%.0f",
                        plan.displayName, plan.buyPrice, plan.sellPrice, plan.profitPerUnit,
                        plan.hourlyVolume, plan.uBuy, plan.uSell, plan.c, plan.qty,
                        plan.coinsPerHour, plan.r, plan.e, plan.limitPerHour, plan.lambda, plan.score));
                rememberPlacedOrder(plan);
                placed++;
            } else {
                trade.state = Trade.State.ABANDONED;
                ledger.update(trade);
                if (orderLimitReached) {
                    chat("\u00a76[Flipper] \u00a7eOrder limit reached - no new orders until claim/cancel.");
                    break;
                }
                if (!onBuyOrderFailed(plan)) {
                    break;
                }
                chat("\u00a76[Flipper] \u00a7cBuy order failed: \u00a7f" + plan.displayName + " \u00a77(blacklisted " + (int) Math.max(1.0, cfg.blacklistMinutes) + "m)");
                failPause("Buy Order fehlgeschlagen: " + plan.displayName);
                break;
            }
        }
        return placed > 0;
    }

    private static String formatHourly(double perHour) {
        if (perHour >= 1000) {
            return ScreenUtil.formatCoins(perHour);
        }
        return String.format(java.util.Locale.US, "%.1f", perHour);
    }

    private double buyOrderExpectedProfit(ScreenUtil.GuiOrder order) {
        MarketData.Product product = productFor(order.itemName);
        if (product == null || product.bestAsk <= 0 || order.unitPrice <= 0) {
            return -1;
        }
        double sellPrice = Math.round((product.bestAsk - 0.1) * 10.0) / 10.0;
        double perUnit = sellPrice * (1.0 - cfg.taxPercent / 100.0) - order.unitPrice;
        long remaining = Math.max(1, order.amount - order.filled);
        return perUnit * remaining;
    }

    /** Coins that may still go into new orders under "max invested" (no limit = MAX_VALUE). */
    private double investRoom() {
        if (cfg.maxInvestedMillions <= 0) {
            return Double.MAX_VALUE;
        }
        return cfg.maxInvestedMillions * 1_000_000.0
                - BazaarLimits.invested(lastScannedBuyOrders, lastScannedSellOffers);
    }

    private final Map<String, Long> skipLogAt = new java.util.HashMap<>();

    /** Logs the same line at most every 5 minutes. */
    private void logSkip(String text) {
        long now = System.currentTimeMillis();
        Long last = skipLogAt.get(text);
        if (last == null || now - last > 300_000L) {
            skipLogAt.put(text, now);
            log(text);
        }
    }

    /** The buy order of this item in the last scan (null when unknown). */
    private ScreenUtil.GuiOrder scannedBuyOrder(String displayName) {
        for (ScreenUtil.GuiOrder order : lastScannedBuyOrders) {
            if (order.itemName.equalsIgnoreCase(displayName) || ScreenUtil.fuzzyItemMatch(order.itemName, displayName)) {
                return order;
            }
        }
        return null;
    }

    private void logLimit(String text) {
        long now = System.currentTimeMillis();
        if (now - lastLimitLogAt > 60_000L) {
            lastLimitLogAt = now;
            log(text);
        }
    }

    /**
     * Item mode: one buy order per listed item that has no open order yet, at the best buy
     * order + 0.1, to be sold at the best offer - 0.1 like any other flip. No scoring, volume or
     * margin filters: the only thing checked is that the spread pays after tax.
     */
    private List<FlipAnalyzer.FlipPlan> itemModePlans(MarketData data, double bankroll, int slots,
                                                      Set<String> skip) {
        List<FlipAnalyzer.FlipPlan> plans = new ArrayList<>();
        List<String> products = BazaarLimits.itemModeProducts(cfg, data);
        if (products.isEmpty()) {
            log("Item-Modus: kein Listen-Item im Bazaar gefunden: " + cfg.onlyItems);
            return plans;
        }
        double budget = bankroll * cfg.maxBankFractionPerItem;
        if (cfg.maxCoinsPerItem > 0) {
            budget = Math.min(budget, cfg.maxCoinsPerItem);
        }
        int freeSlots = ScreenUtil.freeInventorySlots();
        double taxFactor = 1.0 - cfg.taxPercent / 100.0;
        for (String productId : products) {
            if (plans.size() >= slots) {
                break;
            }
            String name = ItemNames.displayName(productId);
            if (com.coflnet.ahflipper.NpcFlipper.isReservedItem(productId)) continue;
            if (skip.contains(productId)) {
                log("Item-Modus: " + name + " hat schon eine Order / ist gesperrt");
                continue;
            }
            MarketData.Product product = data.products.get(productId);
            if (product == null || product.bestBid <= 0 || product.bestAsk <= 0) {
                log("Item-Modus: keine Preise für " + name);
                continue;
            }
            double buy = Math.round((product.bestBid + 0.1) * 10.0) / 10.0;
            double sell = Math.round((product.bestAsk - 0.1) * 10.0) / 10.0;
            double profit = sell * taxFactor - buy;
            if (profit <= 0) {
                log(String.format(java.util.Locale.US,
                        "Item-Modus: %s lohnt gerade nicht (Kauf %.1f, Verkauf %.1f nach Steuer %.1f)",
                        name, buy, sell, sell * taxFactor));
                continue;
            }
            double hourly = Math.max(product.sellMovingWeek, product.buyMovingWeek) / 168.0;
            long qty = (long) Math.floor(budget / buy);
            qty = Math.min(qty, 71_680L);
            qty = Math.min(qty, (long) Math.max(1, freeSlots) * 64L);
            if (hourly > 0) {
                qty = Math.min(qty, Math.max(1L, (long) Math.ceil(hourly * 2.0)));
            }
            if (qty < 1) {
                log("Item-Modus: Budget reicht nicht für " + name + " (" + ScreenUtil.formatCoins(buy) + ")");
                continue;
            }
            FlipAnalyzer.FlipPlan plan = new FlipAnalyzer.FlipPlan();
            plan.productId = productId;
            plan.displayName = name;
            plan.buyPrice = buy;
            plan.sellPrice = sell;
            plan.profitPerUnit = profit;
            plan.marginPercent = profit / buy * 100.0;
            plan.hourlyVolume = hourly;
            plan.qty = qty;
            plan.stake = qty * buy;
            plan.score = profit * qty;
            plans.add(plan);
            log(String.format(java.util.Locale.US, "Item-Modus: %dx %s kaufen @ %.1f, verkaufen @ %.1f (+%.1f/Stück)",
                    qty, name, buy, sell, profit));
        }
        return plans;
    }

    private void replaceWorstOrderIfWorthwhile(MarketData data, long purse) {
        if (BazaarDailyLimit.reached() || BazaarLimits.sessionCapReached(cfg)
                || BazaarLimits.itemModeActive(cfg)) {
            return;
        }
        int open = lastScannedOrderCount;
        int availableSlots = Math.max(0, crafts.normalFreeSlots(cfg,lastScannedOrders) - Math.max(0,open-lastScannedOrders.size())*2) / 2;
        if (availableSlots > 0 || orderLimitReached || lastScannedBuyOrders.isEmpty()) {
            return;
        }
        ScreenUtil.GuiOrder worst = null;
        double worstScore = Double.MAX_VALUE;
        for (ScreenUtil.GuiOrder order : lastScannedBuyOrders) {
            if (!canManageOrder(order) || cancelRetryAfter.getOrDefault(order.itemName, 0L) > System.currentTimeMillis()
                    || !BazaarLimits.itemModeAllowsOrder(cfg, order.itemName)) {
                continue; // item mode: orders of other items are never cancelled
            }
            double score = buyOrderExpectedProfit(order);
            if (score < worstScore) {
                worstScore = score;
                worst = order;
            }
        }
        if (worst == null) {
            return;
        }
        double bankroll = Math.max(0, purse - cfg.reserveCoins - crafts.cashReserve());
        if (bankroll <= 0) {
            return;
        }
        Set<String> existing = new HashSet<>();
        for (String id : itemBlacklist.keySet()) {
            if (isBlacklisted(id)) {
                existing.add(id);
            }
        }
        existing.addAll(crafts.ids());
        existing.addAll(scannedOrderProductIds);
        for (var o : lastScannedOrders) existing.add(ItemNames.productId(o.itemName));
        existing.addAll(BazaarLimits.excludedByItemMode(cfg, data));
        // the worst order is cancelled, its coins are free again for the new one
        double worstValue = Math.max(0, worst.unitPrice) * Math.max(0, worst.amount - worst.filled);
        bankroll = Math.min(bankroll, investRoom() + worstValue);
        if (bankroll <= 0) {
            return;
        }
        List<FlipAnalyzer.FlipPlan> plans = FlipAnalyzer.select(data,cfg,bankroll,existing,1,normalCandidates(data,bankroll));
        cachePlans(plans);
        if (plans.isEmpty()) {
            return;
        }
        FlipAnalyzer.FlipPlan best = plans.get(0);
        if (open > com.coflnet.ahflipper.NpcFlipper.regularSlots(cfg.maxOrders) || !fitsDailyBudget(best, data)) return;
        double newScore = best.profitPerUnit * best.qty;
        boolean worthIt = worstScore <= 0 ? newScore > 0 : newScore >= worstScore * 1.2;
        if (!worthIt) {
            String text = "Ersatz nicht lohnend: neu=" + ScreenUtil.formatCoins(newScore)
                    + " alt=" + ScreenUtil.formatCoins(worstScore) + " (" + worst.itemName + ")";
            long logNow = System.currentTimeMillis();
            if (!text.equals(lastReplaceLog) || logNow - lastReplaceLogAt > 60_000L) {
                lastReplaceLog = text;
                lastReplaceLogAt = logNow;
                log(text);
            }
            return;
        }
        log("Ersetze schwächste Buy Order: " + worst.itemName + " (" + ScreenUtil.formatCoins(worstScore)
                + ") durch " + best.displayName + " (" + ScreenUtil.formatCoins(newScore) + ")");
        var remainingRows=new ArrayList<>(lastScannedOrders);
        remainingRows.remove(worst);
        if(worst.filled>0 || crafts.normalFreeSlots(cfg,remainingRows)<2) return;
        Trade base = ensureTradeFor(worst);
        if (!cancelBuyOrder(base, "Ersatz", data)) {
            cancelRetryAfter.put(worst.itemName, System.currentTimeMillis() + 30_000);
            failPause("Ersatz-Cancel fehlgeschlagen: " + worst.itemName);
            return;
        }
        chat("\u00a76[Flipper] \u00a7cBuy order replaced: \u00a7f" + worst.itemName + " \u00a77(" + ScreenUtil.formatCoins(worstScore) + ")");
        // A replaced partial buy can retain a live sell. Reconcile capacity before admitting its successor.
        var replacementBook=craftBook();
        if(replacementBook==null || crafts.normalFreeSlots(cfg,replacementBook)<2 || !fitsDailyBudget(best,data)) return;
        Trade trade = new Trade();
        trade.productId = best.productId;
        trade.displayName = best.displayName;
        trade.qty = best.qty;
        trade.buyPrice = best.buyPrice;
        trade.sellPrice = best.sellPrice;
        trade.createdAt = System.currentTimeMillis();
        ledger.add(trade);
        if (placeBuyOrder(trade, best)) {
            trade.state = Trade.State.BUY_OPEN;
            ledger.update(trade);
            rememberPlacedOrder(best);
            chat("\u00a76[Flipper] \u00a7aNew Buy Order: \u00a7f" + best.qty + "x " + best.displayName + " \u00a77@ \u00a7f" + ScreenUtil.formatPrice(best.buyPrice));
        } else {
            trade.state = Trade.State.ABANDONED;
            ledger.update(trade);
            if (orderLimitReached) {
                chat("\u00a76[Flipper] \u00a7eOrder limit reached - replacement cancelled.");
                return;
            }
            if (!onBuyOrderFailed(best)) {
                return;
            }
            chat("\u00a76[Flipper] \u00a7cReplacement buy failed: \u00a7f" + best.displayName + " \u00a77(blacklisted " + (int) Math.max(1.0, cfg.blacklistMinutes) + "m)");
        }
    }

    private List<ScreenUtil.GuiOrder> scanOrdersForTrading() {
        var orders = ScreenUtil.scanOrders(true);
        if (com.coflnet.ahflipper.NpcFlipper.ownsGui()) throw new NpcOrderHandoff();
        return orders;
    }

    private static boolean canManageOrder(ScreenUtil.GuiOrder order) {
        return !order.otherCoopMember && instance.cfg.normalFlipping && instance.crafts.profileReady()
                && !instance.crafts.reserved(order.productId) && !instance.crafts.reserved(ItemNames.productId(order.itemName));
    }

    private boolean prioritizeExistingOrders(MarketData data) {
        long now = System.currentTimeMillis();
        boolean force = now - lastFullScanAt >= 60_000L;
        boolean open = ScreenUtil.currentScreen() == ScreenUtil.BzScreen.ORDERS;
        long interval = recentFillChat ? 1_000L : open ? OPEN_SCAN_INTERVAL_MS
                : ordersBusy ? BUSY_SCAN_INTERVAL_MS : SCAN_MIN_INTERVAL_MS;
        if (!force && now - lastOrdersScanAt < interval) {
            return ordersBusy;
        }
        if (!force && !needsOrderScan(data)) {
            return ordersBusy;
        }
        boolean fill = recentFillChat;
        recentFillChat = false;
        if (open && (fill || now - ordersOpenedAt > ORDERS_REFRESH_MS)) {
            // An open menu may still show the old fills: open it again for the current state.
            ScreenUtil.closeAndWait(250);
            traderOwnsGui = false;
        }
        if (!openOrdersGui()) {
            return true;
        }
        waitForOrderGuiStable(4000);
        if (!ScreenUtil.ordersListReady() || isAhPriority()) {
            // Menu closed during the wait (AH priority ...): "no orders found" here
            // made the bot place the same buy orders a second time.
            log("Orders-GUI nicht mehr offen - Scan verworfen");
            cleanupGui();
            ordersBusy = true;
            return true;
        }
        List<ScreenUtil.GuiOrder> orders = scanOrdersForTrading();
        if (orders.isEmpty() && lastScannedOrderCount > 0) {
            // Items may just not have arrived yet.
            sleepOrStop(220);
            if (ScreenUtil.currentScreen() != ScreenUtil.BzScreen.ORDERS) {
                cleanupGui();
                ordersBusy = true;
                return true;
            }
            orders = scanOrdersForTrading();
        }
        lastScannedOrders = List.copyOf(orders);
        beat();
        lastOrdersScanAt = System.currentTimeMillis();
        lastFullScanAt = System.currentTimeMillis();
        lastScannedSnapshot = data.lastUpdated;
        lastScanHadOrders = !orders.isEmpty();
        scannedOrderProductIds.clear();
        if (orders.isEmpty()) {
            lastScannedBuyOrders.clear();
            lastScannedSellOffers.clear();
            ownSellPrices.clear();
            lastScannedOrderCount = 0;
            if (orderLimitReached) {
                log("Order-Limit aufgehoben: Scan zeigt keine Orders");
                orderLimitReached = false;
            }
            ordersBusy = false;
            return false;
        }
        StringBuilder rowsLog = new StringBuilder();
        for (ScreenUtil.GuiOrder o : orders) {
            rowsLog.append(rowsLog.length() == 0 ? "" : " | ")
                    .append(o.sellSide ? "S " : "B ").append(o.itemName)
                    .append(' ').append(o.filled).append('/').append(o.amount)
                    .append(" @").append(ScreenUtil.formatPrice(o.unitPrice))
                    .append(o.coinsClaimable ? " claim" : "")
                    .append(o.otherCoopMember ? " coop" : "");
        }
        log("Order-Scan: " + orders.size() + " Orders gefunden: " + rowsLog);
        BazaarLimits.learnCoopCount(cfg, orders, com.coflnet.ahflipper.NpcFlipper.activeOrderRows(), false);
        CoopActivity.observe(orders);
        lastScannedOrderCount = BazaarLimits.countedOrders(orders);
        if (orderLimitReached && lastScannedOrderCount < cfg.maxOrders) {
            log("Order-Limit aufgehoben: Scan zeigt nur " + lastScannedOrderCount + " eigene Orders");
            orderLimitReached = false;
        }
        lastScannedBuyOrders.clear();
        lastScannedSellOffers.clear();
        ownSellPrices.clear();
        for (ScreenUtil.GuiOrder order : orders) {
            if (!order.sellSide) {
                lastScannedBuyOrders.add(order);
            } else {
                lastScannedSellOffers.add(order);
                if (order.amount <= 0 || order.filled < order.amount) {
                    rememberOwnSellPrice(order.itemName, order.unitPrice);
                }
            }
        }
        productByName.clear();
        for (MarketData.Product product : data.products.values()) {
            productByName.putIfAbsent(ItemNames.nameKey(ItemNames.displayName(product.productId)), product);
        }

        boolean busy = false;
        Map<String, List<ScreenUtil.GuiOrder>> sellGroups = new java.util.LinkedHashMap<>();
        for (ScreenUtil.GuiOrder order : orders) {
            if (order.sellSide && canManageOrder(order)) {
                sellGroups.computeIfAbsent(order.itemName.toLowerCase(), k -> new ArrayList<>()).add(order);
            } else if (order.sellSide) {
                String why = order.otherCoopMember ? "Coop-Mitglied" : !cfg.normalFlipping ? "normalFlipping aus"
                        : !crafts.profileReady() ? "Craft-Profil nicht geladen" : "für Craft reserviert";
                logSkip("Sell Offer übersprungen: " + order.itemName + " (" + why + ")");
            }
        }
        for (List<ScreenUtil.GuiOrder> group : sellGroups.values()) {
            String itemName = group.get(0).itemName;
            if (!BazaarLimits.itemModeAllowsOrder(cfg, itemName)) {
                // Item mode: not in the list - only claim finished coins, never cancel or reprice.
                for (ScreenUtil.GuiOrder order : group) {
                    if (order.coinsClaimable && order.claimable > 0) {
                        busy |= !processSellEntry(order, data);
                    }
                }
                if (stopRequested) {
                    ordersBusy = true;
                    return true;
                }
                continue;
            }
            busy |= !handleSellGroup(group, data);
            if (stopRequested) {
                ordersBusy = true;
                return true;
            }
        }
        Map<String, List<ScreenUtil.GuiOrder>> buyGroups = new java.util.LinkedHashMap<>();
        List<ScreenUtil.GuiOrder> buyOrders = new ArrayList<>();
        for (ScreenUtil.GuiOrder order : orders) {
            if (!order.sellSide && canManageOrder(order)) {
                buyOrders.add(order);
                buyGroups.computeIfAbsent(ScreenUtil.cleanSpecials(order.itemName).toLowerCase(),
                        k -> new ArrayList<>()).add(order);
            }
        }
        List<Trade> batchCancel = new ArrayList<>();
        Set<ScreenUtil.GuiOrder> handled = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (List<ScreenUtil.GuiOrder> group : buyGroups.values()) {
            if (group.size() <= 1 || cancelRetryAfter.getOrDefault(group.get(0).itemName, 0L) > now
                    || !BazaarLimits.itemModeAllowsOrder(cfg, group.get(0).itemName)) {
                continue;
            }
            group.sort(Comparator.comparingDouble(o -> o.unitPrice));
            log("Mehrere Buy Orders für " + group.get(0).itemName + " (" + group.size()
                    + ") - behalte beste, cancel Rest");
            for (int i = 1; i < group.size(); i++) {
                ScreenUtil.GuiOrder extra = group.get(i);
                handled.add(extra);
                Trade trade = ensureTradeFor(extra);
                batchCancel.add(trade);
            }
        }
        for (ScreenUtil.GuiOrder order : buyOrders) {
            String productId = ItemNames.productId(order.itemName);
            scannedOrderProductIds.add(productId);
            if (handled.contains(order) || cancelRetryAfter.getOrDefault(order.itemName, 0L) > now) {
                continue;
            }
            boolean mayCancel = BazaarLimits.itemModeAllowsOrder(cfg, order.itemName);
            MarketData.Product product = productFor(order.itemName);
            boolean outdated = mayCancel && product != null && product.bestBid > order.unitPrice + 0.05;
            boolean unprofitable = mayCancel && isBuyOrderUnprofitable(order);
            boolean fullyFilled = order.filled >= order.amount && order.amount > 0;
            boolean claimable = order.claimable > 0;
            if ((outdated || unprofitable) && !claimable && !fullyFilled) {
                handled.add(order);
                Trade trade = ensureTradeFor(order);
                batchCancel.add(trade);
            } else if (fullyFilled || claimable || outdated || unprofitable) {
                busy |= !processBuyEntry(order, data);
            }
            if (stopRequested) {
                ordersBusy = true;
                return true;
            }
        }
        if (!batchCancel.isEmpty() && !stopRequested) {
            int cancelled = cancelBuyOrdersBatch(batchCancel, "Batch", data);
            if (cancelled < batchCancel.size()) {
                busy = true;
            }
        }
        ordersBusy = busy;
        return busy;
    }

    private boolean isBuyOrderUnprofitable(ScreenUtil.GuiOrder order) {
        MarketData.Product product = productFor(order.itemName);
        if (product == null || product.bestAsk <= 0 || order.unitPrice <= 0) {
            return false;
        }
        double sellPrice = Math.round((product.bestAsk - 0.1) * 10.0) / 10.0;
        double profitPerUnit = sellPrice * (1.0 - cfg.taxPercent / 100.0) - order.unitPrice;
        double margin = profitPerUnit / order.unitPrice * 100.0;
        if (margin < cfg.minBuyOrderMarginPercent) {
            return true;
        }
        long remaining = Math.max(1, order.amount - order.filled);
        return profitPerUnit * remaining < 200_000;
    }

    private int cancelBuyOrdersBatch(List<Trade> trades, String reason, MarketData data) {
        if (trades.isEmpty()) {
            return 0;
        }
        if (!openOrdersGui()) {
            return 0;
        }
        waitForOrderGuiStable(2500);
        int cancelled = 0;
        for (Trade trade : trades) {
            if (stopRequested) {
                break;
            }
            if (ScreenUtil.freeInventorySlots() < 4) {
                log("Inventar fast voll - verlasse GUI, Rest später");
                break;
            }
            int slot = findOrderSlotRetry(trade.displayName, false, 2500);
            if (slot < 0) {
                continue;
            }
            trade.notFoundChecks = 0;
            ledger.update(trade);
            // Nothing filled in the scan: straight to the cancel, no claim click and 2.5 s wait.
            ScreenUtil.GuiOrder scanned = scannedBuyOrder(trade.displayName);
            boolean maybeFilled = scanned == null || scanned.filled > 0 || scanned.claimable > 0;
            long claimedNow = 0;
            if (maybeFilled) {
                manualClaimFlow = true;
                long claimClickAt = System.currentTimeMillis();
                if (!clickOrder(trade.displayName, false, 0, 4000, "Batch-Cancel (Claim-Check): " + trade.displayName)) {
                    manualClaimFlow = false;
                    continue;
                }
                claimedNow = waitForClaimedItems(claimClickAt, 2500, trade.displayName);
                manualClaimFlow = false;
            }
            if (claimedNow > 0) {
                Trade batch = new Trade();
                batch.productId = trade.productId;
                batch.displayName = trade.displayName;
                batch.qty = claimedNow;
                batch.buyPrice = trade.buyPrice;
                batch.sellPrice = trade.sellPrice;
                batch.cost = claimedNow * trade.buyPrice;
                batch.state = Trade.State.CLAIMED;
                batch.createdAt = System.currentTimeMillis();
                ledger.add(batch);
                trade.qty = Math.max(0, trade.qty - claimedNow);
                trade.cost = trade.qty * trade.buyPrice;
                ledger.update(trade);
                chat("\u00a76[Flipper] \u00a7aClaimed: \u00a7f" + claimedNow + "x " + trade.displayName);
                if (ScreenUtil.freeInventorySlots() < 4) {
                    log("Inventar voll nach Claim - verlasse GUI");
                    cleanupGui();
                    return cancelled;
                }
            }
            if (ScreenUtil.currentScreen() != ScreenUtil.BzScreen.ORDER_OPTIONS) {
                if (!clickOrder(trade.displayName, false, 1, 4000, "Batch-Cancel (Rechtsklick): " + trade.displayName)) {
                    continue;
                }
                if (!waitForScreenCancel(ScreenUtil.BzScreen.ORDER_OPTIONS, 2500)) {
                    continue;
                }
            }
            boolean done = cancelInOptions();
            if (!done && !isAhPriority()) cancelRetryAfter.put(trade.displayName, System.currentTimeMillis() + 30_000);
            if (done) {
                trade.state = Trade.State.CANCELLED;
                ledger.update(trade);
                cancelled++;
                chat("\u00a76[Flipper] \u00a7cBuy order cancelled: \u00a7f" + trade.displayName + " \u00a77(" + reason + ")");
            }
            ScreenUtil.BzScreen screen = ScreenUtil.currentScreen();
            if (screen != ScreenUtil.BzScreen.ORDERS) {
                ScreenUtil.closeCurrentScreen();
                jitterSleepOrStop(150, 80);
            }
        }
        // Stay on the order menu: the next scan or cancel goes on right here.
        return cancelled;
    }

    /**
     * All our sell offers of one item. Offers are merged into one (fewer orders), but only as
     * many as fit into the free inventory slots: merging cancels them all at once, and 42
     * Summoning Eyes (one per slot) once filled the inventory, sent the rest to the stash and
     * the new offer hit Hypixel's order cooldown. The others stay as they are; several offers
     * on the best price are fine, Hypixel fills them one after the other. Offers are re-listed
     * when someone else undercuts all of them, one at a time and only if they fit.
     */
    private boolean handleSellGroup(List<ScreenUtil.GuiOrder> group, MarketData data) {
        checkStop();
        String itemName = group.get(0).itemName;
        boolean ok = claimSellCoins(group);
        if (stopRequested) {
            return false;
        }
        List<ScreenUtil.GuiOrder> open = new ArrayList<>();
        double ourBest = Double.MAX_VALUE;
        for (ScreenUtil.GuiOrder order : group) {
            if (order.amount > 0 && order.filled >= order.amount) {
                continue;
            }
            open.add(order);
            ourBest = Math.min(ourBest, order.unitPrice);
        }
        if (open.isEmpty()) {
            return ok;
        }
        MarketData.Product product = productFor(itemName);
        double bestAsk = product != null ? product.bestAsk : -1;
        boolean undercut = bestAsk > 0 && bestAsk < ourBest - 0.05;
        log("Sell-Check: " + itemName + " offers=" + group.size() + " undercut=" + undercut
                + " bestAsk=" + bestAsk + " ours=" + ourBest);
        // smallest first: they fit the inventory best
        open.sort(Comparator.comparingLong(ScreenUtil.GuiOrder::remaining));
        boolean merged = false;
        if (open.size() > 1) {
            List<ScreenUtil.GuiOrder> fit = mergeableOffers(open, itemName);
            if (fit.size() >= 2) {
                if (!canReprice(fit, marketSellPrice(itemName))) {
                    return ok;
                }
                if (!mergeSellOffers(fit, itemName, data)) {
                    return false;
                }
                merged = true;
                open.removeIf(order -> fit.stream().anyMatch(f -> f == order));
            } else {
                logInventory("Sell Offers für " + itemName + " passen zusammen nicht ins Inventar ("
                        + ScreenUtil.freeInventorySlots() + " Slots frei) - bleiben einzeln stehen");
            }
            if (stopRequested) {
                return false;
            }
        }
        if (!undercut || open.isEmpty()) {
            return ok;
        }
        Long last = sellRepriceCooldown.get(itemName.toLowerCase());
        if (!merged && last != null && System.currentTimeMillis() - last < 5_000L) {
            log("Reprice-Cooldown (busy): " + itemName);
            return false;
        }
        for (ScreenUtil.GuiOrder order : open) {
            if (!inventoryRoomFor(itemName, order.remaining())) {
                logInventory("Kein Platz im Inventar für " + order.remaining() + "x " + itemName
                        + " - Sell Offer bleibt vorerst stehen");
                break;
            }
            if (!relistSellOffer(order)) {
                return false;
            }
            if (stopRequested) {
                return false;
            }
        }
        return ok;
    }

    /**
     * The offers (smallest first) whose items together fit into the free inventory slots,
     * one slot to spare. Merging cancels them all at once, so 30 + 11 Summoning Eyes with 25
     * free slots are not merged; 2 + 5 + 11 are.
     */
    private List<ScreenUtil.GuiOrder> mergeableOffers(List<ScreenUtil.GuiOrder> sortedOpen, String itemName) {
        int free = ScreenUtil.freeInventorySlots() - 1;
        List<ScreenUtil.GuiOrder> fit = new ArrayList<>();
        long total = 0;
        for (ScreenUtil.GuiOrder order : sortedOpen) {
            long next = total + order.remaining();
            if (order.remaining() <= 0 || slotsNeeded(itemName, next) > free) {
                break;
            }
            fit.add(order);
            total = next;
        }
        return fit;
    }

    /**
     * Cancels these offers and lists all their items as one offer: fewer orders in the
     * Manage Orders menu. If the best offer is still one of ours (an offer that was not
     * merged), the new one takes the same price.
     */
    private boolean mergeSellOffers(List<ScreenUtil.GuiOrder> offers, String itemName, MarketData data) {
        long total = offers.stream().mapToLong(ScreenUtil.GuiOrder::remaining).sum();
        log("Führe " + offers.size() + " Sell Offers für " + itemName + " zusammen (" + total
                + "x, " + ScreenUtil.freeInventorySlots() + " Slots frei)");
        Trade merged = null;
        for (ScreenUtil.GuiOrder order : offers) {
            Trade base = ensureTradeFor(order);
            cancelSellOffer(base, order);
            if (base.state != Trade.State.CLAIMED) {
                break; // list what was returned before the failure
            }
            resizeTrade(base, order.remaining());
            if (merged == null) {
                merged = base;
                ledger.update(merged);
            } else {
                mergeClaimedTrades(merged, base);
            }
            if (stopRequested) {
                return false;
            }
        }
        if (merged == null || !createSellOfferFromInventory(merged, orElse(market(), data))) {
            return false;
        }
        sellRepriceCooldown.put(itemName.toLowerCase(), System.currentTimeMillis());
        chat("§6[Flipper] §aMerged sell offers: §f" + merged.qty + "x " + merged.displayName
                + " §7@ §f" + ScreenUtil.formatPrice(merged.sellPrice));
        return true;
    }

    private static void resizeTrade(Trade trade, long quantity) {
        trade.qty = quantity;
        trade.cost = quantity * trade.buyPrice;
    }

    private void mergeClaimedTrades(Trade batch, Trade returned) {
        batch.cost = batch.qty * batch.buyPrice + returned.cost;
        batch.qty += returned.qty;
        batch.buyPrice = batch.cost / batch.qty;
        returned.state = Trade.State.ABANDONED;
        ledger.update(batch);
    }

    private boolean canReprice(List<ScreenUtil.GuiOrder> offers, double price) {
        return offers.stream().allMatch(order -> {
            Trade trade = findSellOfferTrade(order);
            return Trade.coversCost(price, trade == null ? 0 : trade.buyPrice, cfg.taxPercent);
        });
    }

    private double marketSellPrice(String itemName) {
        MarketData data = market();
        if (data == null || System.currentTimeMillis() - data.lastUpdated > MAX_MARKET_AGE_MS) {
            return -1;
        }
        MarketData.Product product = productFor(itemName);
        if (product == null || !Double.isFinite(product.bestAsk) || product.bestAsk <= 0) {
            return -1;
        }
        return ownsSellPrice(itemName, product.bestAsk)
                ? product.bestAsk : undercutPrice(product.bestAsk);
    }

    private static double undercutPrice(double bestAsk) {
        return Math.round((bestAsk - 0.1) * 10.0) / 10.0;
    }

    /** Claims the coins of (partly) sold offers in the group. */
    private boolean claimSellCoins(List<ScreenUtil.GuiOrder> group) {
        String itemName = group.get(0).itemName;
        for (ScreenUtil.GuiOrder order : group) {
            if (!order.coinsClaimable || order.claimable <= 0) {
                continue;
            }
            if (!openOrdersGui()) {
                return false;
            }
            waitForOrderGuiStable(2500);
            List<ScreenUtil.GuiOrder> fresh = scanOrdersForTrading();
            ScreenUtil.GuiOrder target = null;
            for (ScreenUtil.GuiOrder entry : fresh) {
                if (entry.sellSide && entry.coinsClaimable && entry.claimable > 0
                        && ScreenUtil.fuzzyItemMatch(entry.itemName, itemName)) {
                    target = entry;
                    break;
                }
            }
            if (target != null) {
                ScreenUtil.clickOrderSlotByIndex(target.slot, target.itemName, true, 0);
                if (waitForChatCancel("Claimed", 3000)) {
                    Trade trade = findLedgerTrade(itemName, true, order.amount);
                    if (trade != null) {
                        trade.state = Trade.State.DONE;
                        markProductSuccess(trade.productId);
                        ledger.update(trade);
                    } else {
                        chat("§6[Flipper] §aCoins claimed: §f" + itemName);
                    }
                }
            }
            cleanupGui();
            if (stopRequested) {
                return false;
            }
        }
        return true;
    }

    /** Cancels this sell offer and lists its items again at the current best price. */
    private boolean relistSellOffer(ScreenUtil.GuiOrder order) {
        if (!canReprice(List.of(order), marketSellPrice(order.itemName))) {
            return true;
        }
        log("Sell Offer unterboten - stelle neu ein: " + order.itemName + " @ " + order.unitPrice);
        Trade base = ensureTradeFor(order);
        cancelSellOffer(base, order);
        if (base.state != Trade.State.CLAIMED || stopRequested) {
            return false;
        }
        if (order.remaining() > 0) {
            resizeTrade(base, order.remaining());
            ledger.update(base);
        }
        MarketData fresh = market();
        boolean listed = fresh != null && createSellOfferFromInventory(base, fresh);
        if (!listed) {
            log("Re-Listing fehlgeschlagen - Items bleiben im Inventar: " + order.itemName);
            return false;
        }
        base.outbidChecks = 0;
        base.lastRelistedAt = System.currentTimeMillis();
        ledger.update(base);
        sellRepriceCooldown.put(order.itemName.toLowerCase(), System.currentTimeMillis());
        chat("§6[Flipper] §aSell offer updated: §f" + base.qty + "x " + base.displayName
                + " §7@ §f" + ScreenUtil.formatPrice(base.sellPrice));
        return true;
    }

    private boolean processSellEntry(ScreenUtil.GuiOrder order, MarketData data) {
        com.coflnet.ahflipper.PriorityAccess.applyDelay();
        if (!openOrdersGui()) {
            return false;
        }
        waitForOrderGuiStable(2500);
        List<ScreenUtil.GuiOrder> freshOrders = scanOrdersForTrading();
        ScreenUtil.GuiOrder target = null;
        for (ScreenUtil.GuiOrder entry : freshOrders) {
            if (entry.sellSide && ScreenUtil.fuzzyItemMatch(entry.itemName, order.itemName)
                    && entry.coinsClaimable && entry.claimable > 0) {
                target = entry;
                break;
            }
        }
        if (target == null) {
            for (ScreenUtil.GuiOrder entry : freshOrders) {
                if (entry.sellSide && canManageOrder(entry) && ScreenUtil.fuzzyItemMatch(entry.itemName, order.itemName)) {
                    target = entry;
                    break;
                }
            }
        }
        boolean clicked;
        if (target != null) {
            clicked = ScreenUtil.clickOrderSlotByIndex(target.slot, target.itemName, true, 0);
            log(clicked ? "Klick Slot " + target.slot + " (gezielt): " + target.itemName
                    : "Gezielter Klick fehlgeschlagen: " + target.itemName);
        } else {
            clicked = clickOrder(order.itemName, true, 0, 5000, "Coin-Check: " + order.itemName);
        }
        if (!clicked) {
            cleanupGui();
            return false;
        }
        boolean claimed = waitForChatCancel("Claimed", 3000);
        if (claimed) {
            Trade trade = findLedgerTrade(order.itemName, true, order.amount);
            if (trade != null) {
                trade.state = Trade.State.DONE;
                markProductSuccess(trade.productId);
                ledger.update(trade);
            } else {
                chat("\u00a76[Flipper] \u00a7aCoins claimed: \u00a7f" + order.itemName);
            }
            cleanupGui();
            return true;
        }
        ScreenUtil.BzScreen screen = ScreenUtil.currentScreen();
        if (screen != ScreenUtil.BzScreen.ORDERS) {
            ScreenUtil.closeCurrentScreen();
            jitterSleepOrStop(200, 100);
        }
        MarketData.Product product = productFor(order.itemName);
        boolean outdated = product != null && product.bestAsk > 0 && product.bestAsk < order.unitPrice - 0.05;
        if (!outdated || !BazaarLimits.itemModeAllowsOrder(cfg, order.itemName)) {
            cleanupGui();
            return true;
        }
        if (!inventoryRoomFor(order.itemName, order.remaining())) {
            logInventory("Kein Platz im Inventar für " + order.remaining() + "x " + order.itemName
                    + " - Sell Offer bleibt vorerst stehen");
            cleanupGui();
            return true;
        }
        cleanupGui();
        return relistSellOffer(order);
    }

    private boolean claimEntryItems(ScreenUtil.GuiOrder target, MarketData data) {
        long claimed;
        manualClaimFlow = true;
        try {
            long claimClickAt = System.currentTimeMillis();
            if (!ScreenUtil.clickOrderSlotByIndex(target.slot, target.itemName, false, 0)) {
                return false;
            }
            claimed = waitForClaimedItems(claimClickAt, 3000, target.itemName);
        } finally {
            manualClaimFlow = false;
        }
        if (claimed <= 0) {
            return false;
        }
        listClaimedBuyEntry(target, claimed, data);
        return true;
    }

    private void listClaimedBuyEntry(ScreenUtil.GuiOrder target, long claimed, MarketData data) {
        Trade order = ensureTradeFor(target);
        order.buyPrice = target.unitPrice;
        if (claimed >= order.qty) {
            order.state = Trade.State.DONE;
        }
        listClaimed(addClaimed(null, order, claimed), data);
    }

    private boolean processBuyEntry(ScreenUtil.GuiOrder order, MarketData data) {
        com.coflnet.ahflipper.PriorityAccess.applyDelay();
        if (!openOrdersGui()) {
            return false;
        }
        waitForOrderGuiStable(2500);
        List<ScreenUtil.GuiOrder> fresh = scanOrdersForTrading();
        ScreenUtil.GuiOrder target = null;
        for (ScreenUtil.GuiOrder entry : fresh) {
            if (!entry.sellSide && canManageOrder(entry) && ScreenUtil.fuzzyItemMatch(entry.itemName, order.itemName)) {
                target = entry;
                break;
            }
        }
        if (target == null) {
            log("Buy Order nicht mehr vorhanden - überspringe: " + order.itemName);
            cleanupGui();
            return true;
        }
        MarketData.Product product = productFor(order.itemName);
        // Item mode: orders of items that are not listed are only claimed, never cancelled.
        boolean mayCancel = BazaarLimits.itemModeAllowsOrder(cfg, order.itemName);
        boolean outdated = mayCancel && product != null && product.bestBid > order.unitPrice + 0.05;
        boolean unprofitable = mayCancel && isBuyOrderUnprofitable(order);
        boolean fullyFilled = target.filled >= target.amount && target.amount > 0;
        boolean partiallyFilled = target.filled > 0 && !fullyFilled;
        boolean claimable = target.claimable > 0;
        if (!fullyFilled && !partiallyFilled && !outdated && !unprofitable && !claimable) {
            log("Buy Order gesund - nichts zu tun: " + order.itemName);
            cleanupGui();
            return true;
        }
        if (!fullyFilled && !outdated && !unprofitable && (claimable || partiallyFilled)) {
            log("Buy Order teilgefüllt - claime gefüllten Teil: " + order.itemName);
            claimEntryItems(target, data);
            cleanupGui();
            return true;
        }
        if (fullyFilled && (fresh.stream().anyMatch(o -> o.sellSide && canManageOrder(o)
                && ScreenUtil.sameName(o.itemName, order.itemName))
                || !Trade.coversCost(marketSellPrice(order.itemName), target.unitPrice, cfg.taxPercent))) {
            return claimEntryItems(target, data);
        }
        if (fullyFilled && !outdated && !unprofitable) {
            long claimedByClick;
            manualClaimFlow = true;
            try {
                long clickedAt = System.currentTimeMillis();
                boolean clicked = ScreenUtil.clickOrderSlotByIndex(target.slot, target.itemName, false, 1);
                if (!clicked) {
                    cleanupGui();
                    return false;
                }
                claimedByClick = waitForClaimedItems(clickedAt, 3000, target.itemName);
            } finally {
                manualClaimFlow = false;
            }
            if (claimedByClick > 0) {
                listClaimedBuyEntry(target, claimedByClick, data);
                return true;
            }
            if (waitForScreenCancel(ScreenUtil.BzScreen.ORDER_OPTIONS, 3000)) {
                double targetSell = marketSellPrice(target.itemName);
                if (Trade.coversCost(targetSell, target.unitPrice, cfg.taxPercent)) {
                    FlipResult result = submitFlip(target, targetSell);
                    if (result == FlipResult.FLIPPED) {
                        rememberOwnSellPrice(target.itemName, targetSell);
                        Trade trade = ensureTradeFor(target);
                        trade.buyPrice = target.unitPrice;
                        resizeTrade(trade, target.amount);
                        trade.sellPrice = targetSell;
                        trade.revenue = trade.qty * targetSell * (1.0 - cfg.taxPercent / 100.0);
                        trade.state = Trade.State.SELL_OPEN;
                        trade.listedAt = System.currentTimeMillis();
                        ledger.update(trade);
                        chat("§6[Flipper] §aSell offer created (flip): §f" + order.itemName
                                + " §7@ §f" + ScreenUtil.formatPrice(targetSell));
                        cleanupGui();
                        return true;
                    }
                    if (result == FlipResult.FAILED) {
                        failPause("Flip fehlgeschlagen: " + order.itemName);
                        cleanupGui();
                        return false;
                    }
                }
                // A price drop during menu navigation leaves the filled order to claim next pass.
                cleanupGui();
                return true;
            }
        }
        String reason = outdated ? "überboten" : "nicht profitabel";
        Trade base = ensureTradeFor(order);
        boolean cancelled = cancelBuyOrder(base, reason, data);
        if (cancelled) {
            chat("\u00a76[Flipper] \u00a7cBuy order cancelled: \u00a7f" + order.itemName + " \u00a77(" + reason + ")");
            return true;
        }
        return false;
    }

    private void waitForOrderGuiStable(long timeoutMs) {
        checkStop();
        long deadline = System.currentTimeMillis() + timeoutMs;
        String previous = null;
        while (System.currentTimeMillis() < deadline && !stopRequested && !isAhPriority()
                && ScreenUtil.currentScreen() == ScreenUtil.BzScreen.ORDERS) {
            beat();
            String current = ScreenUtil.containerSignature();
            if (current != null && current.equals(previous) && ScreenUtil.ordersListReady()) return;
            previous = current;
            sleepOrStop(140);
        }
    }

    private boolean needsOrderScan(MarketData data) {
        if (recentFillChat) {
            return true;
        }
        if (!ledger.inState(Trade.State.CLAIMED).isEmpty() || !ledger.inState(Trade.State.FILLED).isEmpty()
                || !ledger.inState(Trade.State.SOLD).isEmpty() || !ledger.inState(Trade.State.SELL_OPEN).isEmpty()) {
            return true;
        }
        if (lastScanHadOrders) {
            return true;
        }
        return data.lastUpdated != lastScannedSnapshot;
    }

    private MarketData.Product productFor(String itemName) {
        MarketData current = market();
        if (current != null) {
            MarketData.Product direct = current.products.get(ItemNames.productId(itemName));
            if (direct != null) {
                return direct;
            }
        }
        String key = ItemNames.nameKey(itemName);
        return productByName.get(key);
    }

    private Trade findLedgerTrade(String itemName, boolean sellSide, long amount) {
        Trade best = null;
        long bestDiff = Long.MAX_VALUE;
        for (Trade trade : ledger.all()) {
            if (!trade.isOpen() || !trade.displayName.equalsIgnoreCase(itemName)) {
                continue;
            }
            boolean tradeIsSell = trade.state == Trade.State.SELL_OPEN
                    || trade.state == Trade.State.SOLD || trade.state == Trade.State.CLAIMED;
            if (tradeIsSell != sellSide) {
                continue;
            }
            long diff = amount <= 0 ? 0 : Math.abs(trade.qty - amount);
            if (best == null || diff < bestDiff) {
                best = trade;
                bestDiff = diff;
            }
        }
        return best;
    }

    private Trade findSellOfferTrade(ScreenUtil.GuiOrder order) {
        // A claimed batch for this item is already in inventory, never the active sell offer.
        return ledger.all().stream()
                .filter(trade -> (trade.state == Trade.State.SELL_OPEN || trade.state == Trade.State.SOLD)
                        && trade.qty == order.amount && ScreenUtil.sameName(trade.displayName, order.itemName))
                .min(Comparator.comparingDouble(trade -> Math.abs(trade.sellPrice - order.unitPrice)))
                .orElse(null);
    }

    private Trade ensureTradeFor(ScreenUtil.GuiOrder order) {
        Trade matched = order.sellSide ? findSellOfferTrade(order)
                : findLedgerTrade(order.itemName, false, order.amount);
        if (matched != null) {
            return matched;
        }
        Trade trade = new Trade();
        trade.productId = ItemNames.productId(order.itemName);
        trade.displayName = order.itemName;
        trade.qty = order.amount;
        trade.buyPrice = order.sellSide ? 0 : order.unitPrice;
        trade.sellPrice = order.sellSide ? order.unitPrice : 0;
        trade.cost = order.sellSide ? 0 : order.amount * order.unitPrice;
        trade.createdAt = System.currentTimeMillis();
        trade.state = order.sellSide ? Trade.State.SELL_OPEN : Trade.State.FILLED;
        ledger.add(trade);
        log("Neuer Trade aus Order-Scan: " + order.itemName + " (" + trade.state + ")");
        return trade;
    }

    private int findOrderSlotRetry(String displayName, boolean sellSide, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !stopRequested) {
            beat();
            int slot = ScreenUtil.findOrderSlot(displayName, sellSide);
            if (slot >= 0) {
                return slot;
            }
            sleepOrStop(400);
        }
        return -1;
    }

    private long waitForClaimedItems(long start, long timeoutMs, String itemName) {
        long deadline = start + timeoutMs;
        int noneStreak = 0;
        while (System.currentTimeMillis() < deadline) {
            beat();
            for (BazaarChatListener.ChatEntry entry : BazaarChatListener.since(start)) {
                if (entry.event != null && entry.event.type == BazaarChatEvent.Type.CLAIMED_ITEMS
                        && entry.event.qty > 0 && ScreenUtil.sameName(entry.event.item, itemName)) {
                    return entry.event.qty;
                }
            }
            if (stuck() || isAhPriority()) return 0;
            ScreenUtil.BzScreen current = ScreenUtil.currentScreen();
            if (current == ScreenUtil.BzScreen.ORDER_OPTIONS) return 0;
            if (current == ScreenUtil.BzScreen.NONE) {
                noneStreak++;
                if (noneStreak > 18) {
                    traderOwnsGui = false;
                    log("GUI extern geschlossen während Claim-Warten");
                    return 0;
                }
            } else {
                noneStreak = 0;
                if (current != ScreenUtil.BzScreen.ORDERS && current != ScreenUtil.BzScreen.ORDER_OPTIONS
                        && current != ScreenUtil.BzScreen.SIGN) {
                    log("Screen verließ Orders-GUI während Claim-Warten: " + current
                            + " " + ScreenUtil.screenDebugInfo());
                    return 0;
                }
            }
            sleepOrStop(150);
        }
        return 0;
    }

    private boolean inventoryFullSince(long start) {
        for (BazaarChatListener.ChatEntry entry : BazaarChatListener.since(start)) {
            if (entry.event != null && entry.event.type == BazaarChatEvent.Type.INVENTORY_FULL) {
                return true;
            }
        }
        return false;
    }


    private enum FlipResult { FLIPPED, DEFERRED, FAILED }

    private FlipResult submitFlip(ScreenUtil.GuiOrder target, double price) {
        if (!Trade.coversCost(price, target.unitPrice, cfg.taxPercent)) {
            return FlipResult.DEFERRED;
        }
        var origin = currentGui();
        long start = System.currentTimeMillis();
        long retryAt = start;
        int attempts = 0;
        boolean submitted = false, confirmed = false;
        String quote = ScreenUtil.formatPrice(price);
        sellPendingSince = start;
        try {
            while (!isAhPriority() && System.currentTimeMillis() - start < 8000) {
                beat();
                for (var entry : BazaarChatListener.since(start)) {
                    var event = entry.event;
                    if (event != null && (event.type == BazaarChatEvent.Type.FLIPPED || event.type == BazaarChatEvent.Type.SELL_SETUP)
                            && event.qty == target.amount && ScreenUtil.sameName(event.item, target.itemName)) return FlipResult.FLIPPED;
                }
                var page = ScreenUtil.currentScreen();
                if (attempts > 0 && (page == ScreenUtil.BzScreen.SIGN || SignInput.pendingText == null
                        || currentGui() != origin)) submitted = true;
                long now = System.currentTimeMillis();
                if (!submitted && page == ScreenUtil.BzScreen.ORDER_OPTIONS && now >= retryAt && attempts < 5) {
                    setSign(quote);
                    if (clickMenuButton(origin, "Flip Order")) attempts++;
                    retryAt = now + 500;
                } else if (page == ScreenUtil.BzScreen.SELL_CONFIRM && !confirmed) {
                    confirmed = clickSellConfirm(quoted -> quoted == price
                            && Trade.coversCost(quoted, target.unitPrice, cfg.taxPercent), 3000) > 0;
                    if (!confirmed) {
                        return FlipResult.DEFERRED;
                    }
                }
                sleepOrStop(65);
            }
            return FlipResult.FAILED;
        } finally {
            sellPendingSince = 0;
            if (!isAhPriority() && quote.equals(SignInput.pendingText)) SignInput.clear();
        }
    }

    private void handleMissingOrder(Trade trade, MarketData data) {
        trade.notFoundChecks++;
        ledger.update(trade);
        if (trade.notFoundChecks >= 5) {
            ledger.remove(trade);
            log("Order existiert nicht mehr - Trade gelöscht: " + trade.displayName);
        }
        cleanupGui();
    }

    private boolean cancelInOptions() {
        checkStop();
        if (ScreenUtil.currentScreen() != ScreenUtil.BzScreen.ORDER_OPTIONS) return false;
        var origin = currentGui();
        long start = System.currentTimeMillis();
        long deadline = start + 8500;
        long retryAt = start;
        int attempts = 0;
        long lastConfirmClick = 0;
        int foreignStreak = 0;
        while (!isAhPriority() && System.currentTimeMillis() < deadline) {
            beat();
            if (cancelledChatSince(start)) {
                return true;
            }
            if (stuck()) {
                return false;
            }
            ScreenUtil.BzScreen current = ScreenUtil.currentScreen();
            if (current == ScreenUtil.BzScreen.BAZAAR || current == ScreenUtil.BzScreen.PRODUCT
                    || current == ScreenUtil.BzScreen.SEARCH || current == ScreenUtil.BzScreen.BUY_AMOUNT
                    || current == ScreenUtil.BzScreen.BUY_PRICE || current == ScreenUtil.BzScreen.BUY_CONFIRM
                    || current == ScreenUtil.BzScreen.SELL_AMOUNT || current == ScreenUtil.BzScreen.SELL_PRICE
                    || current == ScreenUtil.BzScreen.SELL_CONFIRM || current == ScreenUtil.BzScreen.SIGN) {
                foreignStreak++;
                if (foreignStreak > 20) {
                    log("Screen verließ Orders-Flow während Cancel-Warten");
                    return false;
                }
            } else {
                foreignStreak = 0;
            }
            long attemptAt = System.currentTimeMillis();
            if (current == ScreenUtil.BzScreen.ORDER_OPTIONS && attempts < 6 && attemptAt >= retryAt) {
                if (clickMenuButton(origin, "Cancel Order") || clickMenuButton(origin, "Cancel")) attempts++;
                retryAt = attemptAt + 550;
            }
            String title = ScreenUtil.screenTitle();
            if (title != null && title.toLowerCase().contains("confirm")) {
                long now = System.currentTimeMillis();
                if (now - lastConfirmClick > 1500) {
                    int confirm = ScreenUtil.findButton("Confirm");
                    if (confirm >= 0) {
                        click(confirm, 0);
                        lastConfirmClick = now;
                    }
                }
            }
            sleepOrStop(150);
        }
        return cancelledChatSince(start);
    }

    /** A player writing "cancelled", or an auction line, is no cancelled order. */
    private boolean cancelledChatSince(long start) {
        for (BazaarChatListener.ChatEntry entry : BazaarChatListener.since(start)) {
            if (BazaarChatEvent.isBazaarLine(entry.text)
                    && entry.text.toLowerCase().contains("cancelled")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Cancels a buy order. While it is being cancelled it can keep filling: every click claims
     * what filled since. Those claims are collected and listed as one sell offer at the end
     * (it used to be one offer per claim: 2x, 25x, 12x, 3x Summoning Eye, which then got
     * merged). If the inventory fills up, the claimed items are listed first and the cancel
     * waits for the next pass.
     */
    private boolean cancelBuyOrder(Trade trade, String reason, MarketData data) {
        checkStop();
        Trade claimed = null;
        for (int round = 0; round < 4 && !stopRequested; round++) {
            if (!openOrdersGui()) {
                listClaimed(claimed, data);
                return false;
            }
            int slot = findOrderSlotRetry(trade.displayName, false, 4000);
            if (slot < 0) {
                handleMissingOrder(trade, data);
                listClaimed(claimed, data);
                return false;
            }
            trade.notFoundChecks = 0;
            ledger.update(trade);
            manualClaimFlow = true;
            long clickAt = System.currentTimeMillis();
            if (!clickOrder(trade.displayName, false, 0, 5000, "Order-Eintrag (Cancel): " + trade.displayName)) {
                manualClaimFlow = false;
                break;
            }
            long claimedNow = waitForClaimedItems(clickAt, 3000, trade.displayName);
            manualClaimFlow = false;
            if (claimedNow > 0) {
                log("Cancel-Flow: " + claimedNow + "x geclaimt: " + trade.displayName);
                claimed = addClaimed(claimed, trade, claimedNow);
                if (inventoryFullSince(clickAt) || ScreenUtil.freeInventorySlots() < 2) {
                    log("Inventar voll beim Claim - erst verkaufen, Cancel später: " + trade.displayName);
                    listClaimed(claimed, data);
                    return false;
                }
                continue;
            }
            if (ScreenUtil.currentScreen() == ScreenUtil.BzScreen.ORDER_OPTIONS) {
                boolean done = confirmCancel(trade, reason);
                if (claimed != null) listClaimed(claimed, data);
                else cleanupGui();
                return done;
            }
            long optionsClickAt = System.currentTimeMillis();
            if (!clickOrder(trade.displayName, false, 1, 5000, "Order-Eintrag Rechtsklick (Cancel): " + trade.displayName)) {
                break;
            }
            if (waitForClaimedItems(optionsClickAt, 3000, trade.displayName) > 0) {
                continue;
            }
            if (ScreenUtil.currentScreen() == ScreenUtil.BzScreen.ORDER_OPTIONS
                    || waitForScreenCancel(ScreenUtil.BzScreen.ORDER_OPTIONS, 3000)) {
                boolean done = confirmCancel(trade, reason);
                if (claimed != null) listClaimed(claimed, data);
                else cleanupGui();
                return done;
            }
            break;
        }
        if (claimed != null) {
            // It kept filling while we tried to cancel: sell what we have, cancel next pass.
            listClaimed(claimed, data);
            return false;
        }
        cleanupGui();
        failPause("Cancel-Flow unklar: " + trade.displayName);
        return false;
    }

    /** Adds a claim from {@code order} to the collected batch (one ledger trade). */
    private Trade addClaimed(Trade batch, Trade order, long qty) {
        if (batch == null) {
            batch = new Trade();
            batch.productId = order.productId;
            batch.displayName = order.displayName;
            batch.buyPrice = order.buyPrice;
            batch.sellPrice = order.sellPrice;
            batch.state = Trade.State.CLAIMED;
            batch.createdAt = System.currentTimeMillis();
            batch.qty = qty;
            batch.cost = qty * order.buyPrice;
            ledger.add(batch);
        } else {
            batch.qty += qty;
            batch.cost = batch.qty * batch.buyPrice;
            ledger.update(batch);
        }
        order.qty = Math.max(0, order.qty - qty);
        order.cost = order.qty * order.buyPrice;
        ledger.update(order);
        chat("§6[Flipper] §aClaimed: §f" + qty + "x " + order.displayName);
        return batch;
    }

    private void listClaimed(Trade batch, MarketData data) {
        if (batch != null && data != null && !stopRequested) {
            createSellOfferFromInventory(batch, data);
        }
    }

    private boolean confirmCancel(Trade trade, String reason) {
        boolean cancelled = cancelInOptions();
        if (cancelled) {
            trade.state = Trade.State.CANCELLED;
            ledger.update(trade);
            chat("\u00a76[Flipper] \u00a7cBuy order cancelled: \u00a7f" + trade.displayName + " \u00a77(" + ScreenUtil.formatCoins(trade.cost) + ")");
            return true;
        }
        failPause("Cancel nicht bestätigt: " + trade.displayName);
        cleanupGui();
        return false;
    }

    /** Cancel only the offer whose remaining inventory and cost were checked. */
    private void cancelSellOffer(Trade trade, ScreenUtil.GuiOrder exact) {
        checkStop();
        if (!openOrdersGui()) {
            return;
        }
        waitForOrderGuiStable(2500);
        ScreenUtil.GuiOrder target = scanOrdersForTrading().stream()
                .filter(entry -> entry.sellSide && entry.amount == exact.amount && entry.filled == exact.filled
                        && Math.abs(entry.unitPrice - exact.unitPrice) < 0.05
                        && ScreenUtil.sameName(entry.itemName, exact.itemName))
                .findFirst().orElse(null);
        if (target == null) {
            cleanupGui();
            return;
        }
        trade.notFoundChecks = 0;
        ledger.update(trade);
        if (!ScreenUtil.clickOrderSlotByIndex(target.slot, target.itemName, true, 0)) {
            failPause("Order-Eintrag nicht klickbar (Sell-Cancel): " + trade.displayName);
            return;
        }
        if (!waitForScreenCancel(ScreenUtil.BzScreen.ORDER_OPTIONS, 3000)) {
            if (!ScreenUtil.clickOrderSlotByIndex(target.slot, target.itemName, true, 1)
                    || !waitForScreenCancel(ScreenUtil.BzScreen.ORDER_OPTIONS, 3000)) {
                failPause("Order-Options nicht erreichbar (Sell-Cancel): " + trade.displayName);
                return;
            }
        }
        boolean cancelled = cancelInOptions();
        if (cancelled) {
            // Hypixel keeps a cancelled offer on the daily limit, so it is not subtracted.
            trade.state = Trade.State.CLAIMED;
            ledger.update(trade);
            List<Double> prices = ownSellPrices.get(sellKey(trade.displayName));
            if (prices != null) {
                prices.removeIf(price -> Math.abs(price - exact.unitPrice) < 0.05);
            }
            chat("\u00a76[Flipper] \u00a77Sell offer cancelled for repricing: \u00a7f" + trade.displayName);
        } else {
            failPause("Sell-Cancel nicht bestätigt: " + trade.displayName);
        }
        cleanupGui();
    }

    private net.minecraft.client.gui.screens.Screen currentGui() {
        return ScreenUtil.sync(() -> net.minecraft.client.Minecraft.getInstance().gui.screen());
    }

    private boolean clickMenuButton(net.minecraft.client.gui.screens.Screen origin, String label) {
        return Boolean.TRUE.equals(ScreenUtil.sync(() -> !isAhPriority() && origin != null
                && net.minecraft.client.Minecraft.getInstance().gui.screen() == origin && ScreenUtil.clickIfNameExact(label, 0)));
    }

    private boolean openSellForm(Trade trade) {
        var origin = currentGui();
        long until = System.currentTimeMillis() + 4500;
        long retryAt = 0;
        int clicks = 0;
        while (!isAhPriority() && System.currentTimeMillis() < until) {
            var page = ScreenUtil.currentScreen();
            if (page == ScreenUtil.BzScreen.SELL_PRICE || page == ScreenUtil.BzScreen.SELL_AMOUNT) return true;
            long now = System.currentTimeMillis();
            if (page == ScreenUtil.BzScreen.PRODUCT && now >= retryAt && clicks < 5
                    && currentGui() == origin && productPageMatches(trade.productId, trade.displayName)) {
                for (String label : List.of("Create Sell Offer", "Sell Offer", "Create Offer", "Create Sell")) {
                    if (clickMenuButton(origin, label)) { clicks++; break; }
                }
                retryAt = now + 450;
            }
            sleepOrStop(65);
        }
        return false;
    }

    private boolean openInventoryProduct(Trade trade, MarketData data) {
        if (isAhPriority() || data == null || trade.productId == null) return false;
        var initial = ScreenUtil.currentScreen();
        if (initial == ScreenUtil.BzScreen.PRODUCT) return productPageMatches(trade.productId, trade.displayName);
        if (initial != ScreenUtil.BzScreen.ORDERS && initial != ScreenUtil.BzScreen.BAZAAR
                && initial != ScreenUtil.BzScreen.SEARCH && initial != ScreenUtil.BzScreen.ORDER_OPTIONS) return false;
        long start = System.currentTimeMillis();
        long nextTry = start;
        int clicks = 0;
        while (!isAhPriority() && System.currentTimeMillis() - start < 1800) {
            var page = ScreenUtil.currentScreen();
            if (page == ScreenUtil.BzScreen.PRODUCT) return productPageMatches(trade.productId, trade.displayName);
            long now = System.currentTimeMillis();
            if (now >= nextTry && clicks < 2) {
                if (Boolean.TRUE.equals(ScreenUtil.sync(() -> rightClickInventoryProduct(trade, data)))) {
                    clicks++;
                    traderOwnsGui = true;
                    flowStartAt = now;
                    nextTry = now + 550;
                } else nextTry = now + 100;
            }
            sleepOrStop(65);
        }
        return false;
    }

    private boolean rightClickInventoryProduct(Trade trade, MarketData data) {
        var client = net.minecraft.client.Minecraft.getInstance();
        if (isAhPriority() || client.player == null
                || !(client.gui.screen() instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> screen)
                || !(screen.getMenu() instanceof net.minecraft.world.inventory.ChestMenu menu)
                || !menu.getCarried().isEmpty()) return false;
        var page = ScreenUtil.currentScreen();
        if (page != ScreenUtil.BzScreen.ORDERS && page != ScreenUtil.BzScreen.BAZAAR && page != ScreenUtil.BzScreen.SEARCH
                && page != ScreenUtil.BzScreen.ORDER_OPTIONS && page != ScreenUtil.BzScreen.PRODUCT) return false;
        for (var slot : menu.slots) {
            if (slot.container != client.player.getInventory() || !slot.hasItem()) continue;
            if (trade.productId.equals(bazaarProductId(slot.getItem(), data))) return ScreenUtil.clickNow(slot.index, 1);
        }
        return false;
    }

    private boolean createSellOfferFromInventory(Trade trade, MarketData data) {
        return createSellOfferFromInventory(trade,data,false);
    }

    private boolean createSellOfferFromInventory(Trade trade, MarketData data, boolean craftOutput) {
        if (!craftOutput && isNpcTrade(trade)) return false;
        checkStop();
        if (!craftOutput && !mergeBeforeListing(trade)) {
            cleanupGui();
            return false;
        }
        MarketData fresh = orElse(market(), data);
        if (fresh == null) {
            cleanupGui();
            return false;
        }
        if (!openInventoryProduct(trade, fresh) && !searchProduct(trade.displayName, trade.productId)) {
            failPause("Item nicht gefunden (Sell): " + trade.displayName);
            return false;
        }
        if (ScreenUtil.currentScreen() != ScreenUtil.BzScreen.PRODUCT) {
            failPause("Nicht auf Produktseite (Sell): " + trade.displayName);
            return false;
        }
        log("Produktseite (Sell): " + trade.displayName + " " + ScreenUtil.screenDebugInfo());
        if (!openSellForm(trade)) {
            failPause("Sell-Button nicht bestätigt: " + trade.displayName);
            return false;
        }
        long inInventory = ScreenUtil.countItemsInInventory(trade.displayName);
        if (inInventory <= 0) {
            log("Keine Items im Inventar für " + trade.displayName + ". Inventar-Namen: "
                    + ScreenUtil.inventoryItemNames());
            failPause("Keine Items im Inventar: " + trade.displayName);
            return false;
        }
        learnStacking(trade.displayName);
        long qty = trade.qty > 0 ? Math.min(trade.qty, inInventory) : inInventory;
        resizeTrade(trade, qty);
        ledger.update(trade);
        if (ScreenUtil.currentScreen() == ScreenUtil.BzScreen.SELL_AMOUNT) {
            setSign(String.valueOf(qty));
            if (!clickSign(3000, "Mengen-Sign (Sell)") || !waitForScreenCancel(ScreenUtil.BzScreen.SELL_PRICE, 4000)) {
                failPause("SELL_PRICE nicht erreicht: " + trade.displayName);
                return false;
            }
        }
        log("SELL_PRICE Seite für: " + trade.displayName + " " + ScreenUtil.screenDebugInfo());
        double targetSell = trade.sellPrice;
        MarketData.Product product = fresh.products.get(trade.productId);
        if (product == null) {
            product = productFor(trade.displayName);
        }
        if (product != null && product.bestAsk > 0) {
            double freshPrice = undercutPrice(product.bestAsk);
            if (freshPrice > 0) {
                targetSell = freshPrice;
            }
        }
        // "Same as Best Offer" shows the best offer's unit price. If that is our own offer,
        // take the same price: undercutting ourselves only lowered the price step by step
        // and left several offers at different prices that later got merged.
        double bestOffer = ScreenUtil.buttonUnitPrice("Same as Best Offer");
        DoublePredicate canSell = craftOutput ? price -> crafts.canList(trade.productId, price)
                : price -> Trade.coversCost(price, trade.buyPrice, cfg.taxPercent);
        if (bestOffer > 0 && ownsSellPrice(trade.displayName, bestOffer)
                && canSell.test(bestOffer)
                && clickExactName("Same as Best Offer", 0, 3000, "Same as Best Offer")) {
            log("Best Offer ist schon unsere (" + ScreenUtil.formatPrice(bestOffer)
                    + ") - gleicher Preis statt -0.1: " + trade.displayName);
            return confirmSellOffer(trade, canSell);
        }
        if (bestOffer > 0) {
            targetSell = undercutPrice(bestOffer);
        }
        if ((bestOffer > 0 || craftOutput) && !canSell.test(targetSell)) {
            logSkip("Sell offer below minimum: " + trade.displayName);
            cleanupGui();
            return false;
        }
        boolean usedUndercut = clickByName("Best Offer -0.1", 0, 3000, "Best Offer -0.1");
        if (!usedUndercut) {
            usedUndercut = clickByName("Below", 0, 3000, "Below");
        }
        if (!usedUndercut) {
            usedUndercut = clickByName("0.1 Coins Less", 0, 3000, "0.1 Coins Less");
        }
        if (usedUndercut) {
            log("Nutze -0.1-Preset für: " + trade.displayName);
        } else {
            boolean usedPreset = clickByName("Best Offer", 0, 3000, "Best Offer");
            if (!usedPreset) {
                usedPreset = clickByName("Top Offer", 0, 3000, "Top Offer");
            }
            if (!usedPreset) {
                usedPreset = clickByName("Match", 0, 3000, "Match");
            }
            if (!usedPreset) {
                usedPreset = clickByName("Best", 0, 3000, "Best");
            }
            if (usedPreset) {
                log("Nutze Preis-Preset für: " + trade.displayName);
            } else {
                if (!canSell.test(targetSell) || bestOffer <= 0
                        && System.currentTimeMillis() - fresh.lastUpdated > MAX_MARKET_AGE_MS) {
                    cleanupGui();
                    return false;
                }
                log("Kein Preis-Preset gefunden - nutze Sign: " + trade.displayName);
                setSign(ScreenUtil.formatPrice(targetSell));
                if (!clickSign(5000, "Preis-Sign (Sell)")) {
                    failPause("Preis-Sign nicht gefunden (Sell): " + trade.displayName);
                    return false;
                }
            }
        }
        return confirmSellOffer(trade, canSell);
    }

    /** Consolidate the existing offer into inventory before posting any additional batch. */
    private boolean mergeBeforeListing(Trade batch) {
        if (System.currentTimeMillis()-lastOrdersScanAt<5000 && !ownSellPrices.containsKey(sellKey(batch.displayName))
                && lastScannedOrders.stream().noneMatch(o->o.sellSide && ScreenUtil.sameName(o.itemName,batch.displayName)))
            return true;
        if (!openOrdersGui()) return false;
        waitForOrderGuiStable(2500);
        if (!ScreenUtil.ordersListReady() || ScreenUtil.findButton("Next Page") >= 0) return false;
        var offers=scanOrdersForTrading().stream().filter(o -> o.sellSide && canManageOrder(o)
                && ScreenUtil.sameName(o.itemName,batch.displayName)).toList();
        if (offers.isEmpty()) return true;
        if (offers.stream().anyMatch(o -> o.coinsClaimable)) { claimSellCoins(offers); return false; }
        long returning=offers.stream().mapToLong(ScreenUtil.GuiOrder::remaining).sum();
        double price = marketSellPrice(batch.displayName);
        if (!inventoryRoomFor(batch.displayName, returning)
                || !Trade.coversCost(price, batch.buyPrice, cfg.taxPercent) || !canReprice(offers, price)) {
            return false;
        }
        for (var offer : offers) {
            var old = ensureTradeFor(offer);
            if (old == batch || offer.remaining() == 0) return false;
            cancelSellOffer(old, offer);
            if (old.state != Trade.State.CLAIMED) return false;
            resizeTrade(old, offer.remaining());
            mergeClaimedTrades(batch, old);
        }
        return true;
    }

    /** Sell price chosen: confirm the offer and wait for Hypixel's "Sell Offer Setup!". */
    private boolean confirmSellOffer(Trade trade, DoublePredicate canSell) {
        if (!waitForScreenCancel(ScreenUtil.BzScreen.SELL_CONFIRM, 6000)) {
            failPause("SELL_CONFIRM nicht erreicht: " + trade.displayName);
            return false;
        }
        sleepOrStop(ScreenUtil.jitter(200));
        sellPendingSince = System.currentTimeMillis();
        double targetSell;
        boolean accepted;
        try {
            targetSell = clickSellConfirm(canSell, 3000);
            accepted = targetSell > 0 && waitForConfirmChat("Sell Offer Setup!", 12_000);
        } finally {
            sellPendingSince = 0;
        }
        if (targetSell <= 0) {
            logSkip("Sell offer could not be verified above the minimum: " + trade.displayName);
            cleanupGui();
            return false;
        }
        if (!accepted) {
            if (orderCooldownActive()) {
                // Not our fault and not stuck: the items stay in the inventory and are
                // listed once the cooldown is over.
                log("Bazaar-Cooldown - Sell Offer später: " + trade.displayName);
                cleanupGui();
                return false;
            }
            failPause("Keine 'Sell Offer Setup!' Bestätigung: " + trade.displayName);
            return false;
        }
        rememberOwnSellPrice(trade.displayName, targetSell);
        trade.sellPrice = targetSell;
        trade.revenue = trade.qty * targetSell * (1.0 - cfg.taxPercent / 100.0);
        trade.state = Trade.State.SELL_OPEN;
        trade.listedAt = System.currentTimeMillis();
        ledger.update(trade);
        chat("\u00a76[Flipper] \u00a7aSell offer created: \u00a7f" + trade.qty + "x " + trade.displayName + " \u00a77@ \u00a7f" + ScreenUtil.formatPrice(targetSell));
        cleanupGui();
        return true;
    }

    /**
     * Inventory full (Hypixel said so, or at most one free slot): everything else waits.
     * Every Bazaar item in the inventory gets a sell offer, then the item stash is picked up
     * so its items can be listed in the next cycle. A claimed order that did not fit used to
     * leave the flipper stuck for half an hour with "Item nicht gefunden".
     */
    private boolean clearFullInventory(MarketData data) {
        long now = System.currentTimeMillis();
        boolean signal = inventoryFullAt > 0 && now - inventoryFullAt < 15 * 60_000L;
        int free = ScreenUtil.freeInventorySlots();
        if ((!signal && free > 1) || now < inventoryClearBlockedUntil || data == null) {
            if (!signal && free > 1) {
                inventoryClearPasses = 0;
            }
            return false;
        }
        if (BazaarDailyLimit.sellLimitReached()) {
            logInventory("Inventar voll, aber Sell-Tageslimit erreicht - kann nichts einstellen");
            inventoryClearBlockedUntil = now + 10 * 60_000L;
            return false;
        }
        if (inventoryClearPasses >= 3) {
            chat("\u00a76[Flipper] \u00a7cInventory still full after 3 tries \u00a77- back to normal flipping for 10 min.");
            inventoryClearPasses = 0;
            inventoryFullAt = 0;
            inventoryClearBlockedUntil = now + 10 * 60_000L;
            return false;
        }
        List<Trade> items = bazaarItemsInInventory(data);
        if (items.isEmpty()) {
            if (stashPending) {
                pickupStash();
                return true;
            }
            logInventory("Inventar voll, aber keine Bazaar-Items darin (frei: " + free + ")");
            inventoryFullAt = 0;
            inventoryClearBlockedUntil = now + 5 * 60_000L;
            return false;
        }
        inventoryClearPasses++;
        chat("\u00a76[Flipper] \u00a7eInventory full \u00a77- selling " + items.size()
                + " Bazaar item(s) from the inventory first");
        int listed = 0;
        for (Trade trade : items) {
            checkStop();
            if (isAhPriority()) {
                return true;
            }
            if (createSellOfferFromInventory(trade, data)) {
                listed++;
            }
        }
        if (stashPending) {
            pickupStash();
        } else if (ScreenUtil.freeInventorySlots() > 1) {
            inventoryFullAt = 0;
        }
        if (listed == items.size()) {
            inventoryClearPasses = 0;
        }
        return true;
    }

    private void logInventory(String text) {
        long now = System.currentTimeMillis();
        if (now - lastInventoryLogAt > 60_000L) {
            lastInventoryLogAt = now;
            log(text);
        }
    }

    /** Items that did not fit went to Hypixel's item stash: fetch them to sell them too. */
    private void pickupStash() {
        stashPending = false;
        cleanupGui();
        log("Hole Item-Stash ab (/pickupstash)");
        sendCommand("pickupstash");
        sleepOrStop(1500);
        inventoryFullAt = System.currentTimeMillis();
    }

    /** Every Bazaar product in the player inventory, as trades ready for a sell offer. */
    private List<Trade> bazaarItemsInInventory(MarketData data) {
        Map<String, Long> counts = ScreenUtil.sync(() -> {
            Map<String, Long> found = new java.util.LinkedHashMap<>();
            net.minecraft.client.Minecraft client = net.minecraft.client.Minecraft.getInstance();
            if (client.player == null) {
                return found;
            }
            for (int i = 0; i < 36; i++) {
                net.minecraft.world.item.ItemStack stack = client.player.getInventory().getItem(i);
                String id = bazaarProductId(stack, data);
                if (id != null) {
                    found.merge(id, (long) stack.getCount(), Long::sum);
                }
            }
            return found;
        });
        List<Trade> result = new ArrayList<>();
        if (counts == null) {
            return result;
        }
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> entry : counts.entrySet()) {
            if (crafts.reserved(entry.getKey())) continue;
            MarketData.Product product = data.products.get(entry.getKey());
            if (product == null || product.bestAsk <= 0) {
                continue;
            }
            String name = ItemNames.displayName(entry.getKey());
            Trade trade = ledger.inState(Trade.State.CLAIMED).stream()
                    .filter(held -> entry.getKey().equals(held.productId) || ScreenUtil.sameName(held.displayName, name))
                    .max(Comparator.comparingDouble(held -> held.buyPrice))
                    .orElse(null);
            if (trade == null) {
                trade = new Trade();
                trade.productId = entry.getKey();
                trade.displayName = name;
                trade.buyPrice = product.bestBid;
                trade.state = Trade.State.CLAIMED;
                trade.createdAt = now;
                trade.qty = entry.getValue();
                trade.cost = trade.qty * trade.buyPrice;
                ledger.add(trade);
            }
            trade.sellPrice = product.bestAsk;
            result.add(trade);
        }
        return result;
    }

    /** SkyBlock id of the stack if the Bazaar trades it (enchanted books by their enchant). */
    private static String bazaarProductId(net.minecraft.world.item.ItemStack stack, MarketData data) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        String tag = com.coflnet.ahflipper.AhItem.fromStack(stack).tag;
        if (com.coflnet.ahflipper.NpcFlipper.isReservedItem(tag)
                || com.coflnet.ahflipper.NpcFlipper.isReservedItem(stack.getHoverName().getString())) return null;
        if (tag != null && !tag.isBlank() && data.products.containsKey(tag)) {
            return tag;
        }
        String name = ScreenUtil.cleanName(stack.getHoverName().getString());
        if ("ENCHANTED_BOOK".equals(tag)) {
            var lore = stack.get(net.minecraft.core.component.DataComponents.LORE);
            if (lore != null && !lore.lines().isEmpty()) {
                name = ScreenUtil.cleanName(lore.lines().getFirst().getString());
            }
        }
        String byName = ItemNames.productId(name);
        return byName != null && data.products.containsKey(byName) ? byName : null;
    }

    private static boolean isNpcTrade(Trade trade) {
        return (instance != null && instance.crafts.reserved(trade.productId)) || com.coflnet.ahflipper.NpcFlipper.isReservedItem(trade.productId)
                || com.coflnet.ahflipper.NpcFlipper.isReservedItem(trade.displayName);
    }

    private void maybeReconcile() {
        List<Trade> sellable = ledger.inState(Trade.State.CLAIMED);
        sellable.removeIf(Trader::isNpcTrade);
        if (!sellable.isEmpty() && !stopRequested) {
            MarketData data = market();
            for (Trade trade : sellable) {
                beat();
                long nowMs = System.currentTimeMillis();
                if (nowMs - trade.lastRelistedAt < CLAIM_LIST_RETRY_MS) {
                    continue;
                }
                trade.lastRelistedAt = nowMs;
                ledger.update(trade);
                if (ScreenUtil.countItemsInInventory(trade.displayName) <= 0) {
                    ;
                    trade.state = Trade.State.ABANDONED;
                    ledger.update(trade);
                    continue;
                }
                if (data != null) {
                    createSellOfferFromInventory(trade, data);
                }
                if (stopRequested) {
                    return;
                }
            }
        }

        long now = System.currentTimeMillis();
        if (now - lastReconciliationAt < RECONCILE_INTERVAL_MS) {
            return;
        }
        List<ScreenUtil.GuiOrder> orders = lastScannedOrders;
        if (now - lastOrdersScanAt > 30_000L) {
            if (!openOrdersGui()) return;
            waitForOrderGuiStable(2500);
            if (!ScreenUtil.ordersListReady()) return;
            orders = scanOrdersForTrading();
            lastScannedOrders = List.copyOf(orders);
            lastOrdersScanAt = System.currentTimeMillis();
            cleanupGui();
        }
        if (orders == null) {
            orders = List.of();
        }
        Set<ScreenUtil.GuiOrder> used = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Trade trade : ledger.all()) {
            beat();
            if (isNpcTrade(trade) || !trade.isOpen() || trade.state == Trade.State.PLANNED || trade.state == Trade.State.CLAIMED) {
                continue;
            }
            if (trade.createdAt > lastOrdersScanAt) {
                continue;
            }
            boolean sellSide = trade.state == Trade.State.SELL_OPEN || trade.state == Trade.State.SOLD;
            ScreenUtil.GuiOrder match = findMatchingOrder(orders, trade.displayName, sellSide, used);
            if (match == null) {
                trade.notFoundChecks++;
                ledger.update(trade);
                if (trade.notFoundChecks >= 5) {
                    ledger.remove(trade);
                    ;
                }
                continue;
            }
            used.add(match);
            trade.notFoundChecks = 0;
            trade.filledQty = match.filled;
            if (trade.state == Trade.State.BUY_OPEN && match.filled >= match.amount && match.amount > 0) {
                trade.state = Trade.State.FILLED;
                trade.filledAt = System.currentTimeMillis();
                chat("\u00a76[Flipper] \u00a7aBuy order filled: \u00a7f" + trade.qty + "x " + trade.displayName);
            }
            if (trade.state == Trade.State.SELL_OPEN && match.filled >= match.amount && match.amount > 0) {
                trade.state = Trade.State.SOLD;
                trade.soldAt = System.currentTimeMillis();
                markProductSuccess(trade.productId);
                chat("\u00a76[Flipper] \u00a7aSell offer sold: \u00a7f" + trade.displayName + " \u00a77Revenue \u00a7f" + ScreenUtil.formatCoins(trade.revenue));
            }
            ledger.update(trade);
        }
        cleanupGui();
        lastReconciliationAt = System.currentTimeMillis();
    }

    private ScreenUtil.GuiOrder findMatchingOrder(List<ScreenUtil.GuiOrder> orders, String displayName,
            boolean sellSide, Set<ScreenUtil.GuiOrder> used) {
        for (ScreenUtil.GuiOrder order : orders) {
            if (used.contains(order) || !canManageOrder(order) || order.sellSide != sellSide || order.itemName == null) {
                continue;
            }
            if (order.itemName.equalsIgnoreCase(displayName)
                    || ScreenUtil.fuzzyItemMatch(order.itemName, displayName)) {
                return order;
            }
        }
        return null;
    }

    public synchronized void onChatEvent(BazaarChatEvent event) {
        if (event != null && crafts.reserved(ItemNames.productId(event.item))) {
            if (event.type == BazaarChatEvent.Type.BUY_FILLED || event.type == BazaarChatEvent.Type.SELL_FILLED
                    || event.type == BazaarChatEvent.Type.CLAIMED_ITEMS || event.type == BazaarChatEvent.Type.CLAIMED_COINS) {
                // Materials (or coins) arrived: the crafter looks right away, not after its wait.
                crafts.onFillNotice();
            }
            if(event.type==BazaarChatEvent.Type.SELL_SETUP) sellPendingSince=0;
            return;
        }
        if (event == null || com.coflnet.ahflipper.NpcFlipper.isReservedItem(event.item)) {
            return;
        }
        if (event.type == BazaarChatEvent.Type.DAILY_SELL_LIMIT) {
            // "You reached the daily limit in items value that you may sell on the bazaar!"
            if (state == State.RUNNING) {
                stopBecause("Daily Bazaar sell limit reached");
            }
            return;
        }
        switch (event.type) {
            case ORDER_LIMIT, INVENTORY_FULL, DAILY_BUY_LIMIT, COOLDOWN, OTHER -> {
            }
            default -> troubleSince = 0; // a Bazaar action went through
        }
        boolean managedSale = sellPendingSince > 0;
        if (event.type == BazaarChatEvent.Type.SELL_SETUP || event.type == BazaarChatEvent.Type.FLIPPED) {
            sellPendingSince = 0;
        }
        try {
            switch (event.type) {
                case BUY_SETUP -> {
                    Trade trade = ledger.firstMatching(event.item, Trade.State.PLANNED);
                    if (trade != null) {
                        trade.state = Trade.State.BUY_OPEN;
                        trade.createdAt = System.currentTimeMillis();
                        if (event.price > 0) {
                            trade.cost = event.price;
                        }
                        ledger.update(trade);
                    }
                }
                case SELL_SETUP, FLIPPED -> {
                    if (managedSale) {
                        break;
                    }
                    Trade trade = ledger.firstMatching(event.item, Trade.State.FILLED, Trade.State.CLAIMED);
                    if (trade != null) {
                        trade.state = Trade.State.SELL_OPEN;
                        trade.listedAt = System.currentTimeMillis();
                        if (event.price > 0) {
                            trade.revenue = event.price * (1.0 - cfg.taxPercent / 100.0);
                        }
                        ledger.update(trade);
                    }
                }
                case BUY_FILLED -> {
                    Trade trade = ledger.firstMatching(event.item, Trade.State.BUY_OPEN);
                    if (trade != null) {
                        trade.state = Trade.State.FILLED;
                        trade.filledAt = System.currentTimeMillis();
                        if (event.qty > 0) {
                            trade.filledQty = event.qty;
                        }
                        ledger.update(trade);
                        chat("\u00a76[Flipper] \u00a7aBuy order filled: \u00a7f" + trade.filledQty + "x " + trade.displayName);
                    } else {
                        recentFillChat = true;
                        log("Gefüllte Order erkannt (kein Ledger-Match): " + event.item);
                    }
                }
                case SELL_FILLED -> {
                    Trade trade = ledger.firstMatching(event.item, Trade.State.SELL_OPEN);
                    if (trade != null) {
                        trade.state = Trade.State.SOLD;
                        trade.soldAt = System.currentTimeMillis();
                        markProductSuccess(trade.productId);
                        ledger.update(trade);
                        chat("\u00a76[Flipper] \u00a7aSell offer sold: \u00a7f" + trade.displayName + " \u00a77Revenue \u00a7f" + ScreenUtil.formatCoins(trade.revenue));
                    } else {
                        recentFillChat = true;
                        log("Verkaufte Order erkannt (kein Ledger-Match): " + event.item);
                    }
                }
                case CLAIMED_COINS -> {
                    orderLimitReached = false;
                    Trade trade = null;
                    if (event.item != null && !event.item.isBlank()) {
                        trade = ledger.firstMatching(event.item, Trade.State.SOLD);
                    }
                    if (trade == null) {
                        List<Trade> sold = ledger.inState(Trade.State.SOLD);
                        if (!sold.isEmpty()) {
                            trade = sold.get(0);
                        }
                    }
                    if (trade != null) {
                        trade.state = Trade.State.DONE;
                        markProductSuccess(trade.productId);
                        ledger.update(trade);
                    }
                }
                case CLAIMED_ITEMS -> {
                    orderLimitReached = false;
                    if (manualClaimFlow) {
                        break;
                    }
                    Trade trade = ledger.firstMatching(event.item, Trade.State.FILLED);
                    if (trade != null) {
                        trade.state = Trade.State.CLAIMED;
                        ledger.update(trade);
                    }
                }
                case CANCELLED, EXPIRED -> {
                    orderLimitReached = false;
                    Trade trade = event.side == BazaarChatEvent.Side.SELL
                            ? ledger.firstMatching(event.item, Trade.State.SELL_OPEN)
                            : event.side == BazaarChatEvent.Side.BUY
                            ? ledger.firstMatching(event.item, Trade.State.BUY_OPEN, Trade.State.FILLED)
                            : ledger.firstMatching(event.item, Trade.State.BUY_OPEN, Trade.State.SELL_OPEN, Trade.State.FILLED);
                    if (trade != null) {
                        boolean wasBuy = trade.state == Trade.State.BUY_OPEN;
                        trade.state = wasBuy ? Trade.State.CANCELLED : Trade.State.CLAIMED;
                        ledger.update(trade);
                        if (wasBuy) {
                            chat("\u00a76[Flipper] \u00a7cBuy order cancelled: \u00a7f" + trade.displayName);
                        }
                    }
                }
                case INVENTORY_FULL -> {
                    inventoryFullAt = System.currentTimeMillis();
                    if (event.raw != null && event.raw.toLowerCase().contains("stash")) {
                        stashPending = true;
                    }
                    log("Inventar voll laut Chat: " + event.raw);
                }
                case COOLDOWN -> {
                    long now = System.currentTimeMillis();
                    boolean fresh = now >= orderCooldownUntil;
                    orderCooldownAt = now;
                    // "for up to 1 minute": wait the full minute plus a little.
                    orderCooldownUntil = now + 65_000L;
                    log("Bazaar-Cooldown: " + event.raw);
                    if (fresh) {
                        chat("§6[Flipper] §eBazaar order cooldown §7- waiting 1 min, then it goes on.");
                    }
                }
                case ORDER_LIMIT -> {
                    BazaarLimits.learnCoopCount(cfg, lastScannedOrders, com.coflnet.ahflipper.NpcFlipper.activeOrderRows()
                            + Math.max(0, lastScannedOrderCount - BazaarLimits.countedOrders(lastScannedOrders)), true);
                    orderLimitReached = true;
                    lastScannedOrderCount = Math.max(lastScannedOrderCount, cfg.maxOrders);
                    log("Order-Limit erreicht (max. " + cfg.maxOrders + " Orders) - warte auf Claim/Cancel");
                }
                default -> {
                }
            }
        } catch (Exception e) {
            System.out.println("[Flipper] chat event error: " + e.getMessage());
        }
    }
}







