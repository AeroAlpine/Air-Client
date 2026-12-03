package com.coflnet.ahflipper;

import com.coflnet.ahflipper.NpcFlipProgress.Batch;
import com.coflnet.failsafe.Failsafe;
import com.coflnet.flipper.FlipperMod;
import com.coflnet.flipper.data.BazaarApi;
import com.coflnet.flipper.data.MarketData;
import com.coflnet.flipper.trading.BazaarChatEvent;
import com.coflnet.flipper.trading.BazaarDailyLimit;
import com.coflnet.flipper.trading.ScreenUtil;
import com.coflnet.flipper.trading.SignInput;
import com.coflnet.flipper.trading.Trader;
import com.coflnet.lowballing.LowballingMod;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import pingplus.voicechat.client.AimSmoothing;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class NpcFlipper implements ClientModInitializer {
    static final String OWNER = "npc-flipper";
    static final int ORDER_SIZE = 71_680;
    static final int MAX_ORDERS = 3;
    private static final String RAW = "HARD_STONE";
    private static final String ENCHANTED = "ENCHANTED_HARD_STONE";
    private enum Product {
        STONE(RAW, "Hard Stone", 1),
        AMETHYST("ROUGH_AMETHYST_GEM", "Rough Amethyst Gemstone", 4),
        PERIDOT("ROUGH_PERIDOT_GEM", "Rough Peridot Gemstone", 6),
        SAPPHIRE("ROUGH_SAPPHIRE_GEM", "Rough Sapphire Gemstone", 4);

        final String id, name;
        final int value;
        Product(String id, String name, int value) { this.id = id; this.name = name; this.value = value; }
        static Product lookup(String key) {
            for (Product p : values()) if (p.id.equals(key) || p.name.equalsIgnoreCase(key)) return p;
            return null;
        }
        int units(String item) {
            if (this == STONE) return ENCHANTED.equals(item) ? 576 : 0;
            if (id.equals(item)) return 1;
            if (id.replace("ROUGH", "FLAWED").equals(item)) return 80;
            if (id.replace("ROUGH", "FINE").equals(item)) return 6400;
            return 0;
        }
    }
    /** All items the NPC flipper knows, for the item picker. */
    public static List<String> productNames() {
        return java.util.Arrays.stream(Product.values()).map(p -> p.name).toList();
    }
    /** The picked items; all of them while nothing was configured. */
    public static List<String> selectedNames() {
        var list = FlipperMod.CONFIG.npcItems;
        return list == null ? productNames() : List.copyOf(list);
    }
    private static boolean allowed(Product p) {
        var list = FlipperMod.CONFIG.npcItems;
        return list == null || list.stream().anyMatch(p.name::equalsIgnoreCase);
    }
    /** Order rows the NPC flipper uses: one per picked item, three at most. */
    static int maxOrders() {
        int n = 0;
        for (Product p : Product.values()) if (allowed(p)) n++;
        return Math.min(MAX_ORDERS, n);
    }
    private static Product active() {
        return progress == null ? Product.STONE : java.util.Objects.requireNonNull(Product.lookup(progress.productId()));
    }
    private static String raw() { return active().id; }
    private static double buyPrice = 0.1;
    private static String saleName = "Enchanted Hard Stone";
    private static volatile int reservedRows;
    public static int regularSlots(int configured) {
        // While NPC flipping is on, its rows (one per picked item) always stay reserved. Rows it
        // already uses are part of the counted orders, so only the missing ones are held back.
        boolean active = enabled && (progress == null || !progress.atLimit() && enoughRoomForOrder());
        return Math.max(0, Math.min(14, configured) - (active ? Math.max(0, maxOrders() - reservedRows) : 0));
    }
    public static long budgetReserve(MarketData market) {
        if (!enabled || progress != null && (progress.atLimit() || !enoughRoomForOrder() && reservedRows == 0)) return 0;
        double ratio = 0;
        for (Product p : Product.values()) {
            if (!allowed(p)) continue;
            var quote = market == null ? null : market.products.get(p.id);
            double bid = p == Product.STONE ? 0.1 : quote == null ? p.value : quote.bestBid;
            if (bid >= p.value && quote != null) continue;
            ratio = Math.max(ratio, bid / p.value);
        }
        return (long) Math.ceil((NpcFlipProgress.LIMIT - sold) * ratio);
    }
    private static String plain(String name) { return name == null ? "" : name.replaceAll("\\p{Co}", "").strip(); }
    private static final long SCREEN_TIMEOUT = 7_000L;
    private static final long FLIP_QUOTE_TIMEOUT = 18_000L;
    private static final long FLIP_QUOTE_MAX_AGE = 30_000L;
    private static final long PASS_INTERVAL = 15_000L;
    private static final long ORDER_CHECK_FALLBACK = 300_000L;
    private static final long DROP_SETTLE_MS = 1_500L;
    private static final int DROP_SLOTS_PER_TICK = 3;
    private static final int FIRST_INVENTORY_SLOT = 9;
    private static final int LAST_INVENTORY_SLOT = 45;

    private enum Step {
        IDLE, ORDERS, PRODUCT, AMOUNT, PRICE, CONFIRM_BUY, BUY_ACK, FLIP_OPTIONS, FLIP_ACK,
        CANCEL_OPTIONS, CANCEL_ACK, DROP, PICKUP_SETTLE, STASH, STASH_ACK, SACKS_MENU, BAGS,
        SACKS, MINING_SACK, CLAIM_ACK, TRADES_MENU, RECIPES, TRADES, SALE_ACK, SPLIT_STACK, SPLIT_ACK
    }

    private static KeyMapping toggleKey;
    private static volatile boolean enabled;
    private static volatile String status = "Aus";
    private static volatile long sold;
    private static volatile AutomationGate.Lease lease;
    private static Screen ownedScreen;
    private static Step step = Step.IDLE;
    private static long nextAction;
    private static long deadline;
    private static Screen actionScreen;
    private static boolean shortSearch;
    private static Screen searchPage;
    private static int searchSlot;
    private static long searchClickedAt;
    private static int retries;
    private static long retryAt;
    private static long checkMissingOfferAt;
    private static long nextMessageAt;
    private static long nextPass;
    private static boolean waitingForOrders;
    private static List<ScreenUtil.GuiOrder> sharedOrders;
    private static final java.util.Map<Product, FillNotice> personalFills = new java.util.EnumMap<>(Product.class);
    private static final java.util.Map<Product, Long> flipRetryAfter = new java.util.EnumMap<>(Product.class);
    private record FillNotice(long quantity, long at) {}
    private static int pendingBuySlot = -1;
    private static ItemStack pendingBuyItem;
    private static boolean orderChanged;
    private static long orderCheckAt;
    private static int lastOwnBuys;
    private static CompletableFuture<Double> flipQuote;
    private static ClientLevel orderLevel;
    private static long expectedSale;
    private static boolean stashInsertTried;
    private static boolean refundObserved;
    private static NpcFlipProgress progress;
    private static UUID account;

    @Override public void onInitializeClient() {
        enabled = FlipperMod.CONFIG.npcFlipping;
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("coflnet", "npc_flipper"));
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("keybinding.coflmod.npc_flipper",
                InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), category));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (toggleKey.consumeClick()) toggle();
            tick(client);
        });
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) onChat(Minecraft.getInstance(), ScreenUtil.cleanName(message.getString()));
        });
    }

    public static ItemStack icon() { return new ItemStack(net.minecraft.world.item.Items.STONE); }

    public static KeyMapping toggleKey() { return toggleKey; }

    public static void resetKey() {
        if (toggleKey != null) toggleKey.setKey(toggleKey.getDefaultKey());
    }

    public static boolean isEnabled() { return enabled; }
    public static int activeOrderRows() { return reservedRows; }
    public static boolean ownsGui() { return lease != null; }
    public static String status() { return status; }
    public static String dailyUsage() { return ScreenUtil.formatCoins(sold) + " / 200M"; }
    public static boolean isReservedItem(String idOrName) {
        if (idOrName == null) return false;
        String key = plain(ScreenUtil.cleanName(idOrName))
                .replaceFirst("(?i)^(?:BUY|SELL)\\s+", "").replaceFirst("(?i)\\s+x[0-9,]+$", "")
                .toUpperCase(Locale.ROOT).replace(' ', '_');
        if (key.endsWith("_GEMSTONE")) key = key.substring(0, key.length() - "STONE".length());
        if (RAW.equals(key) || ENCHANTED.equals(key)) return true;
        for (Product p : Product.values()) if (p.units(key) > 0) return true;
        return false;
    }

    public static void toggle() {
        var client = Minecraft.getInstance();
        if (enabled) {
            enabled = false;
            finish(client, "Aus", 0);
        } else {
            enabled = true;
            status = "Warte auf Bazaar";
            waitingForOrders = false;
            orderChanged = false;
            nextPass = 0;
        }
        FlipperMod.CONFIG.npcFlipping = enabled;
        FlipperMod.CONFIG.save();
    }

    // Called after the higher-priority lease replaces ours. It runs before the next queued AH click.
    static void preempted(AutomationGate.Lease displaced) {
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> {
            if (lease == displaced) finish(client, "Warte auf AH", 0);
        });
    }

    private static void tick(Minecraft client) {
        try {
            if (client.level != orderLevel) {
                orderLevel = client.level;
                reservedRows = 0;
                priceRetry.clear();
                flipRetryAfter.clear();
                personalFills.clear();
                waitingForOrders = false;
                orderChanged = false;
                nextPass = 0;
            }
            if (client.player == null || client.level == null) {
                if (lease != null) finish(client, "Warte auf SkyBlock", 1_000);
                return;
            }
            if (!client.player.getUUID().equals(account)) {
                if (lease != null) finish(client, "Profilwechsel", 1_000);
                progress = NpcFlipProgress.load(client.player.getUUID());
                refundObserved = false;
                account = client.player.getUUID();
            }
            progress.roll();
            sold = progress.sold();
            if (!enabled) return;
            if (!FlipperMod.isRunning() || Trader.get().isPaused()) {
                if (lease != null) finish(client, "Warte auf Bazaar", 500);
                return;
            }
            if (progress.atLimit()) {
                if (lease != null || !status.equals("NPC-Tageslimit erreicht")) finish(client, "NPC-Tageslimit erreicht", 0);
                return;
            }
            long now = System.currentTimeMillis();
            if (lease == null) {
                if (progress.saleUnconfirmed()) {
                    if (now >= nextPass) pause(client, "NPC-Verkauf ohne Bestätigung. Tageszähler prüfen.");
                    return;
                }
                if (now >= nextPass && (progress.batch() != Batch.NONE
                        || shouldOpenOrders(now, waitingForOrders, orderChanged, orderCheckAt, FlipperMod.isRunning()))
                        && ScreenUtil.onSkyBlock() && !ScreenUtil.inCombatOrDead()
                        && !Failsafe.holding() && !LowballingMod.holdsGui()) begin(client);
                return;
            }
            if (!AutomationGate.owns(lease) || Failsafe.holding() || LowballingMod.holdsGui() || ScreenUtil.inCombatOrDead()) {
                finish(client, "Unterbrochen", 1_000);
                return;
            }
            if (now < nextAction) return;
            if (now > deadline) {
                if (step == Step.SALE_ACK) pause(client, "NPC-Verkauf ohne Bestätigung. Tageszähler prüfen.");
                else if (step == Step.FLIP_OPTIONS) deferUnsubmittedFlip(client, "Order-Optionen nicht bestätigt");
                else {
                    System.out.println("[NPC Flipping] Timeout " + step + " for " + raw() + " " + ScreenUtil.screenDebugInfo());
                    finish(client, "Kein bestätigter Übergang bei " + step, PASS_INTERVAL);
                }
                return;
            }
            advance(client, now);
        } catch (IOException | RuntimeException error) {
            System.out.println("[NPC Flipping] " + error);
            pause(client, "Fehler beim NPC-Flipper. Details im Client-Log.");
        }
    }

    private static void begin(Minecraft client) throws IOException {
        // The Bazaar flipper idling on its open order screen does not block us: we take it.
        if (Trader.workingCycle()) return;
        boolean parked = client.gui.screen() != null && Trader.parkedInOrders();
        if (client.gui.screen() != null && !parked) return;
        if (!acquireGui()) return;
        if (parked && client.gui.screen() != null) client.gui.screen().onClose();
        continueBatch(client);
    }

    private static boolean acquireGui() {
        var acquired = AutomationGate.tryAcquire(OWNER, false);
        if (acquired == null) return false;
        lease = acquired;
        waitingForOrders = false;
        orderChanged = false;
        return true;
    }

    private static void continueBatch(Minecraft client) throws IOException {
        if (progress.batch() == Batch.DROP) beginDrop(client);
        else if (progress.batch() == Batch.STASH) openStash(client);
        else if (progress.batch() == Batch.SELL) openForSaleOrClaim(client);
        else command(client, "managebazaarorders", Step.ORDERS);
    }

    static boolean shouldOpenOrders(long now, boolean waiting, boolean changed, long fallbackAt, boolean bazaarRunning) {
        return !waiting || changed || !bazaarRunning && now >= fallbackAt;
    }

    private static void waitForOrders(Minecraft client, int count) {
        lastOwnBuys = count;
        waitingForOrders = true;
        orderCheckAt = System.currentTimeMillis() + ORDER_CHECK_FALLBACK;
        finish(client, "Warte auf Fill-Meldung oder Bazaar-Scan", 500);
    }

    public static void observeBazaarOrders(List<ScreenUtil.GuiOrder> orders) {
        Minecraft client = Minecraft.getInstance();
        if (!ordersScreenReady(client)) return;
        reservedRows = (int) orders.stream().filter(ScreenUtil::isNpcOrder).count();
        if (!enabled || !waitingForOrders || lease != null || client.player == null
                || orderLevel != client.level || progress == null) return;
        orderChanged |= hasOrderWork(client, orders);
        orderCheckAt = System.currentTimeMillis() + ORDER_CHECK_FALLBACK;
    }

    private static boolean roomForNpc(List<ScreenUtil.GuiOrder> orders) {
        var regular=orders.stream().filter(o->!ScreenUtil.isNpcOrder(o)).toList();
        return ScreenUtil.completeOrderPage(orders.size()) && com.coflnet.flipper.trading.BazaarLimits.countedOrders(orders)
                +Trader.reservedNormalSells(regular)<Math.min(14,FlipperMod.CONFIG.maxOrders);
    }

    private static boolean hasOrderWork(Minecraft client, List<ScreenUtil.GuiOrder> orders) {
        var own = ownNpcOrders(client, orders);
        var buys = own.stream().filter(order -> !order.sellSide).toList();
        return own.stream().anyMatch(order -> isStrandedStone(client, order) || readyToFlip(client, order))
                || (buys.size() < lastOwnBuys || buys.size() < maxOrders()
                        && roomForNpc(orders) && missing(client, buys) != null)
                    && button(client, "Next Page") < 0 && !BazaarDailyLimit.reached() && enoughRoomForOrder();
    }

    /** The regular trader can hand over a populated orders screen without closing it. */
    public static void takeScannedOrders(List<ScreenUtil.GuiOrder> orders) {
        var client = Minecraft.getInstance();
        if (!enabled || lease != null || progress == null || client.player == null
                || !client.player.getUUID().equals(account) || progress.atLimit() || progress.saleUnconfirmed()
                || orderLevel != client.level || System.currentTimeMillis() < nextPass || !ordersScreenReady(client)
                || !FlipperMod.isRunning() || Trader.get().isPaused() || !ScreenUtil.onSkyBlock()
                || ScreenUtil.inCombatOrDead() || Failsafe.holding() || LowballingMod.holdsGui()) return;
        Batch batch = progress.batch();
        if (batch == Batch.NONE && !hasOrderWork(client, orders)) return;
        if (!acquireGui()) return;
        ownedScreen = client.gui.screen();
        sharedOrders = List.copyOf(orders);
        try {
            if (batch == Batch.DROP || batch == Batch.STASH || batch == Batch.SELL) continueBatch(client);
            else set(Step.ORDERS, 0, SCREEN_TIMEOUT);
            System.out.println("[NPC Flipping] Bazaar-Orderliste übernommen");
        } catch (IOException | RuntimeException error) {
            System.out.println("[NPC Flipping] " + error);
            pause(client, "Orderliste konnte nicht übernommen werden.");
        }
    }

    private static boolean ordersScreenReady(Minecraft client) {
        return title(client).contains("bazaar orders") && button(client, "Close") >= 0;
    }

    private static boolean enoughRoomForOrder() {
        return sold <= NpcFlipProgress.LIMIT - ORDER_SIZE;
    }

    private static List<ScreenUtil.GuiOrder> ownNpcOrders(Minecraft client, List<ScreenUtil.GuiOrder> orders) {
        var own = new ArrayList<ScreenUtil.GuiOrder>();
        var unknown = new ArrayList<ScreenUtil.GuiOrder>();
        String player = client.player.getGameProfile().name();
        for (var order : orders) {
            String id = itemId(slotItem(client, order.slot));
            if (Product.lookup(id) == null && !ENCHANTED.equals(id)) continue;
            if (order.owner != null && !order.owner.isBlank()) {
                if (order.owner.equalsIgnoreCase(player)) own.add(order);
            } else if (isFilledBuy(client, order)) {
                unknown.add(order);
            }
        }
        for (var order : unknown) {
            String id = itemId(slotItem(client, order.slot));
            FillNotice notice = personalFills.get(Product.lookup(id));
            if (notice == null || notice.quantity() != order.amount
                    || System.currentTimeMillis() - notice.at() > 15 * 60_000L) continue;
            long matching = orders.stream().filter(candidate -> !candidate.sellSide && candidate.amount == order.amount
                    && (candidate.owner == null || !candidate.belongsToOtherPlayer(player))
                    && id.equals(itemId(slotItem(client, candidate.slot))) && isFilledBuy(client, candidate)).count();
            if (matching == 1) own.add(order);
        }
        return own;
    }

    private static boolean isFilledBuy(Minecraft client, ScreenUtil.GuiOrder order) {
        return !order.sellSide && order.claimable > 0 && clearlyFilled(lore(slotItem(client, order.slot)));
    }

    private static boolean readyToFlip(Minecraft client, ScreenUtil.GuiOrder order) {
        var product = Product.lookup(itemId(slotItem(client, order.slot)));
        return product != null && isFilledBuy(client, order)
                && System.currentTimeMillis() >= flipRetryAfter.getOrDefault(product, 0L);
    }

    static boolean isHardStoneFillNotice(String text) {
        return personalFill(text) != null;
    }

    private static BazaarChatEvent personalFill(String text) {
        if (!text.startsWith("[Bazaar] Your Buy Order ") || !text.endsWith(" was filled!")) return null;
        var event = BazaarChatEvent.parse(text);
        return event != null && event.type == BazaarChatEvent.Type.BUY_FILLED
                && event.qty > 0 && Product.lookup(plain(event.item)) != null ? event : null;
    }

    private static void advance(Minecraft client, long now) throws IOException {
        var player = client.player;
        Screen current = client.gui.screen();
        if (current instanceof AbstractSignEditScreen || recognized(title(client))) ownedScreen = current;
        switch (step) {
            case ORDERS -> {
                if (current == null && now > deadline - SCREEN_TIMEOUT + 1_000 && actionScreen != null) {
                    actionScreen = null;
                    command(client, "managebazaarorders", Step.ORDERS);
                } else scanOrders(client);
            }
            case PRODUCT -> {
                int create = button(client, "Create Buy Order");
                if (create >= 0 && productMatches(client, "Create Buy Order")) {
                    click(client, create, 0, Step.AMOUNT);
                } else if (create < 0 && (recognized(title(client)) || title(client).contains("➜"))) {
                    int slot = findMenuItem(client, raw());
                    if (slot < 0) slot = button(client, active().name);
                    if (slot < 0 && active() != Product.STONE) slot = button(client, gemFamily() + " Gemstones");
                    if (slot >= 0) {
                        if (current != searchPage || slot != searchSlot || now - searchClickedAt >= 550) {
                            ownedScreen = current;
                            ScreenUtil.clickNow(slot, 0);
                            searchPage = current;
                            searchSlot = slot;
                            searchClickedAt = now;
                        }
                    } else if (active() != Product.STONE && !shortSearch && title(client).contains("bazaar")
                            && now + SCREEN_TIMEOUT - 1200 >= deadline) {
                        command(client, "bazaar " + gemFamily(), Step.PRODUCT);
                        shortSearch = true;
                    }
                }
            }
            case AMOUNT -> {
                if (title(client).contains("how many do you want")) sign(client, button(client, "Custom Amount"), "71680", Step.PRICE);
                else if (productMatches(client, "Create Buy Order")) retryButton(client, "Create Buy Order", now);
            }
            case PRICE -> {
                if (!title(client).contains("how much do you want to pay")) return;
                if (active() == Product.STONE) {
                    buyPrice = 0.1;
                    sign(client, button(client, "Custom Price"), "0.1", Step.CONFIRM_BUY);
                } else {
                    String label = button(client, "Same as Top Order") >= 0 ? "Same as Top Order" : "Same as Best Order";
                    buyPrice = ScreenUtil.buttonUnitPrice(label);
                    if (buyPrice <= 0) return;
                    if (buyPrice < active().value) click(client, button(client, label), 0, Step.CONFIRM_BUY);
                    else skipExpensive(client);
                }
            }
            case CONFIRM_BUY -> {
                int slot = button(client, "Buy Order");
                if (title(client).contains("confirm buy order") && slot >= 0 && buyConfirmation(slotItem(client, slot))) {
                    click(client, slot, 0, Step.BUY_ACK);
                }
            }
            case FLIP_OPTIONS -> {
                if (!title(client).endsWith("order options")) {
                    if (current == actionScreen && ordersScreenReady(client) && pendingBuySlot >= 0
                            && raw().equals(itemId(slotItem(client, pendingBuySlot)))
                            && clearlyFilled(lore(slotItem(client, pendingBuySlot)))
                            && ItemStack.isSameItemSameComponents(slotItem(client, pendingBuySlot), pendingBuyItem)) {
                        retryOrderClick(client, now);
                    }
                    return;
                }
                int slot = button(client, "Flip Order");
                if (slot < 0 || flipQuote == null || !flipQuote.isDone()) return;
                double price = flipQuote.getNow(0.0);
                if (price <= 0) {
                    deferUnsubmittedFlip(client, "Kein aktuelles Sell Offer");
                    return;
                }
                progress.expectFlipPrice(price);
                sign(client, slot, ScreenUtil.formatPrice(price), Step.FLIP_ACK);
            }
            case FLIP_ACK -> {
                if (SignInput.pendingText != null) retryButton(client, "Flip Order", now);
            }
            case CANCEL_ACK -> retryButton(client, "Cancel Order", now);
            case CANCEL_OPTIONS -> {
                if (title(client).endsWith("order options")) click(client, button(client, "Cancel Order"), 0, Step.CANCEL_ACK);
            }
            case DROP -> {
                if (current == ownedScreen && (title(client).contains("bazaar orders") || title(client).equals("order options"))) {
                    close(client);
                    return;
                }
                if (count(client, raw()) == 0) {
                    set(Step.PICKUP_SETTLE, DROP_SETTLE_MS, SCREEN_TIMEOUT);
                } else {
                    dropRefundStacks(client, lease);
                }
            }
            case PICKUP_SETTLE -> {
                // Give dropped stacks time to enter the sack before emptying the material stash.
                if (refundObserved && progress.recovering()) progress.refundSeen();
                progress.batch(Batch.STASH, progress.refundQuantity());
                openStash(client);
            }
            case STASH -> {
                if (!title(client).equals("view stash")) return;
                int insert = button(client, "Insert Into Sacks");
                if (insert < 0) return;
                if (materialInStash(client, insert)) {
                    if (progress.recovering()) progress.refundSeen();
                    if (!stashInsertTried) stashInsertTried = click(client, insert, 0, Step.STASH_ACK);
                    else if (now > deadline - 1_000)
                        pause(client, "Material bleibt im Stash. Freien Sackplatz prüfen.");
                } else {
                    stashTransferred(client);
                }
            }
            case SACKS_MENU -> { if (title(client).equals("skyblock menu")) click(client, button(client, "Your Bags"), 0, Step.BAGS); }
            case BAGS -> { if (title(client).equals("your bags")) click(client, button(client, "Sack of Sacks"), 0, Step.SACKS); }
            case SACKS -> {
                if (title(client).equals("sack of sacks")) click(client, button(client, active() == Product.STONE ? "Large Enchanted Mining Sack" : "Medium Gemstone Sack"), 1, Step.MINING_SACK);
            }
            case MINING_SACK -> {
                if (active() != Product.STONE) {
                    if (!title(client).equals("gemstones sack")) return;
                    int gem = findMenuItem(client, raw());
                    if (gem < 0) return;
                    if (lore(slotItem(client, gem)).stream().anyMatch(line -> line.startsWith("Stored: 0/"))) {
                        completeBatch(client);
                        return;
                    }
                    progress.claimSent(saleInventory(client));
                    click(client, gem, 0, Step.CLAIM_ACK);
                    return;
                }
                if (!title(client).equals("enchanted mining sack")) return;
                int slot = findMenuItem(client, ENCHANTED);
                if (slot < 0) return;
                if (lore(slotItem(client, slot)).stream().anyMatch(line -> line.startsWith("Stored: 0/"))) {
                    if (progress.recovering() || progress.refundQuantity() < NpcFlipProgress.NPC_PRICE) completeBatch(client);
                    else if (System.currentTimeMillis() > deadline - 1_000)
                        pause(client, "Kein Enchanted Hard Stone im Sack. Komprimierung prüfen.");
                    return;
                }
                progress.claimSent(count(client, ENCHANTED));
                click(client, slot, 0, Step.CLAIM_ACK);
            }
            case CLAIM_ACK -> {
                if (progress.claimArrived(saleInventory(client))) {
                    progress.noteClaim();
                    openMenu(client, Step.TRADES_MENU);
                }
            }
            case TRADES_MENU -> { if (title(client).equals("skyblock menu")) click(client, button(client, "Recipe Book"), 0, Step.RECIPES); }
            case RECIPES -> { if (title(client).equals("recipe book")) click(client, button(client, "Trades"), 0, Step.TRADES); }
            case TRADES -> sellStack(client);
            case SPLIT_STACK -> splitInventoryStack(client);
            case SPLIT_ACK -> {
                if (current == ownedScreen && current instanceof InventoryScreen inventory
                        && inventory.getMenu().getCarried().isEmpty()) openMenu(client, Step.TRADES_MENU);
            }
            case STASH_ACK -> {
                if (title(client).equals("view stash") && button(client, "Insert Into Sacks") >= 0
                        && !materialInStash(client, button(client, "Insert Into Sacks"))) stashTransferred(client);
            }
            default -> { /* Wait for the server message. */ }
        }
    }

    private static void scanOrders(Minecraft client) throws IOException {
        if (!ordersScreenReady(client)) return;
        var all = sharedOrders != null && ownedScreen == client.gui.screen() ? sharedOrders : ScreenUtil.scanAllOrders();
        sharedOrders = null;
        ownedScreen = client.gui.screen();
        var own = ownNpcOrders(client, all);

        var filled = own.stream().filter(order -> readyToFlip(client, order))
                .findFirst().orElse(null);
        if (progress.batch() == Batch.FLIP || progress.batch() == Batch.CANCEL) {
            String offerId = progress.enchantedOffer() ? ENCHANTED : raw();
            var sales = own.stream().filter(order -> order.sellSide
                    && offerId.equals(itemId(slotItem(client, order.slot)))).toList();
            var sourceBuy = own.stream().filter(order -> isFilledBuy(client, order)
                    && raw().equals(itemId(slotItem(client, order.slot)))
                    && order.amount == progress.refundQuantity()).findFirst().orElse(null);
            var matches = sales.stream()
                    .filter(order -> progress.matchesFlipOffer(order.unitPrice, order.amount)).toList();
            if (matches.isEmpty() && sourceBuy == null) {
                matches = sales.stream()
                        .filter(order -> progress.canMatchSmallerOffer(order.unitPrice, order.amount)).toList();
            }
            if (matches.size() == 1) {
                checkMissingOfferAt = 0;
                var sale = matches.getFirst();
                int units = progress.enchantedOffer() ? NpcFlipProgress.NPC_PRICE : 1;
                if (sale.remaining() == 0 && !sale.coinsClaimable) {
                    recoverMissingOffer(client, all);
                } else {
                    progress.batch(Batch.CANCEL, (int) sale.amount * units);
                    openOfferOptions(client, sale);
                }
                return;
            }
            if (matches.isEmpty() && progress.batch() == Batch.FLIP && sourceBuy != null) {
                flipBuy(client, sourceBuy);
                return;
            }
            if (progress.batch() == Batch.FLIP && progress.noFlipSubmitted() && matches.isEmpty()
                    && button(client, "Next Page") < 0) {
                progress.batch(Batch.NONE, 0);
            } else {
                recoverMissingOffer(client, all);
                return;
            }
        }
        var strandedStone = own.stream().filter(order -> isStrandedStone(client, order)).findFirst().orElse(null);
        if (strandedStone != null) {
            progress.cancelEnchantedOffer((int) strandedStone.amount, strandedStone.unitPrice);
            openOfferOptions(client, strandedStone);
            return;
        }
        int count = (int) own.stream().filter(order -> !order.sellSide).count();
        var missing = missing(client, own);
        boolean full = !roomForNpc(all);
        if (progress.batch() == Batch.REFILL) {
            if (missing == null || full) { finishRefill(client, count); return; }
            progress.select(missing.id);
            orderChanged |= filled != null;
            refillOrder(client, count);
            return;
        }
        if (filled != null) {
            flipBuy(client, filled);
            return;
        }
        if (count == 0 && !enoughRoomForOrder()) {
            waitForOrders(client, count);
            return;
        }
        if (missing == null || full || count >= maxOrders() || button(client, "Next Page") >= 0 || BazaarDailyLimit.reached()
                || !enoughRoomForOrder()) {
            waitForOrders(client, count);
            return;
        }
        progress.select(missing.id);
        lastOwnBuys = count;
        command(client, "bazaar " + active().name, Step.PRODUCT);
    }

    private static boolean isStrandedStone(Minecraft client, ScreenUtil.GuiOrder order) {
        return order.sellSide && order.remaining() > 0 && ENCHANTED.equals(itemId(slotItem(client, order.slot)));
    }

    private static void flipBuy(Minecraft client, ScreenUtil.GuiOrder buy) throws IOException {
        progress.startFlip(itemId(slotItem(client, buy.slot)), (int) buy.amount);
        pendingBuySlot = buy.slot;
        pendingBuyItem = slotItem(client, buy.slot).copy();
        if (click(client, buy.slot, 1, Step.FLIP_OPTIONS)) {
            flipQuote = requestFlipQuote();
            deadline = System.currentTimeMillis() + FLIP_QUOTE_TIMEOUT;
        }
    }

    private static void retryOrderClick(Minecraft client, long now) {
        if (now < retryAt || retries >= 4 || !AutomationGate.owns(lease)) return;
        if (ScreenUtil.clickNow(pendingBuySlot, 1)) {
            retries++;
            retryAt = now + 550;
        }
    }

    private static void deferUnsubmittedFlip(Minecraft client, String reason) throws IOException {
        var product = active();
        progress.batch(Batch.NONE, 0);
        flipRetryAfter.put(product, System.currentTimeMillis() + 25_000);
        System.out.println("[NPC Flipping] " + reason + ": " + product.name + " " + ScreenUtil.screenDebugInfo());
        orderChanged = true;
        finish(client, reason + " für " + product.name, 700);
    }

    private static void openOfferOptions(Minecraft client, ScreenUtil.GuiOrder sale) {
        if (sale.coinsClaimable) click(client, sale.slot, 0, Step.ORDERS);
        else click(client, sale.slot, 0, Step.CANCEL_OPTIONS);
    }

    private static void recoverMissingOffer(Minecraft client, List<ScreenUtil.GuiOrder> orders) throws IOException {
        if (button(client, "Next Page") >= 0) {
            pause(client, "Weitere Bazaar-Orderseite offen. Prüfe den Flip erneut.");
            return;
        }
        long now = System.currentTimeMillis();
        if (checkMissingOfferAt == 0) checkMissingOfferAt = now + 650;
        if (now < checkMissingOfferAt) return;
        if (progress.refundQuantity() <= 0) {
            completeBatch(client);
            return;
        }
        System.out.println("[NPC Flipping] Recovering " + raw() + " from inventory, stash or sack"
                + " (" + orders.size() + " orders visible)");
        progress.recoverRefund(progress.refundQuantity());
        beginDrop(client);
    }

    private static final java.util.Map<Product, Long> priceRetry = new java.util.EnumMap<>(Product.class);
    private static void skipExpensive(Minecraft client) {
        priceRetry.put(active(), System.currentTimeMillis() + 60_000);
        finish(client, "Kein profitabler Kaufpreis für " + active().name, 1000);
    }
    private static Product missing(Minecraft client, List<ScreenUtil.GuiOrder> orders) {
        long available = NpcFlipProgress.LIMIT - progress.sold();
        for (Product p : Product.values()) available -= (long) p.value * progress.bufferedQuantity(p.id);
        for (var order : orders) {
            var product = Product.lookup(itemId(slotItem(client, order.slot)));
            if (product != null) available -= product.value * order.amount;
        }
        var market = Trader.get() == null ? null : Trader.get().marketSnapshot();
        var ranked = new ArrayList<Product>();
        if (allowed(Product.STONE)) ranked.add(Product.STONE);
        java.util.Arrays.stream(Product.values()).filter(p -> p != Product.STONE && allowed(p) && npcHourly(p, market) > 0)
                .sorted(java.util.Comparator.comparingDouble((Product p) -> npcHourly(p, market)).reversed())
                .limit(maxOrders() - ranked.size()).forEach(ranked::add);
        for (Product p : ranked) {
            if (available < (long) p.value * ORDER_SIZE) continue;
            if (priceRetry.getOrDefault(p, 0L) > System.currentTimeMillis()) continue;
            if (orders.stream().noneMatch(o -> p.id.equals(itemId(slotItem(client, o.slot))))) return p;
        }
        return null;
    }

    private static double npcHourly(Product p, MarketData market) {
        var q = market == null ? null : market.products.get(p.id);
        if (q == null || q.bestBid <= 0 || q.sellMovingWeek <= 0) return 0;
        double flow = q.sellMovingWeek / 168 * FlipperMod.CONFIG.npcVolumeSharePercent / 100;
        return (p.value - q.bestBid) * ORDER_SIZE / (ORDER_SIZE / flow + 13.0 / 3600);
    }

    private static CompletableFuture<Double> requestFlipQuote() {
        Product selected = active();
        var trader = Trader.get();
        double cached = bestSellOffer(trader == null ? null : trader.marketSnapshot(), System.currentTimeMillis(), selected);
        if (cached > 0) return CompletableFuture.completedFuture(cached);
        return CompletableFuture.supplyAsync(() -> bestSellOffer(BazaarApi.fetch(), System.currentTimeMillis(), selected))
                .exceptionally(error -> 0.0);
    }

    static double bestSellOffer(MarketData market, long now) {
        return bestSellOffer(market, now, active());
    }

    private static double bestSellOffer(MarketData market, long now, Product selected) {
        if (market == null || market.lastUpdated < now - FLIP_QUOTE_MAX_AGE) return 0;
        var product = market.products.get(selected.id);
        if (product == null || !Double.isFinite(product.bestAsk) || product.bestAsk <= 0) return 0;
        return Math.round(product.bestAsk * 10) / 10.0;
    }

    private static void refillOrder(Minecraft client, int count) throws IOException {
        if (count >= maxOrders() || progress.replacementTarget() > 0 && count >= progress.replacementTarget()
                || button(client, "Next Page") >= 0 || BazaarDailyLimit.reached() || !enoughRoomForOrder()) {
            finishRefill(client, count);
            return;
        }
        if (progress.replacementTarget() == 0) progress.expectReplacement(count + 1);
        lastOwnBuys = count;
        command(client, "bazaar " + active().name, Step.PRODUCT);
    }

    private static void finishRefill(Minecraft client, int count) throws IOException {
        progress.batch(Batch.NONE, 0);
        waitForOrders(client, count);
    }

    private static void beginDrop(Minecraft client) throws IOException {
        close(client);
        if (progress.batch() != Batch.DROP) progress.batch(Batch.DROP, progress.refundQuantity());
        set(Step.DROP, 200, 8_000);
    }

    private static void dropRefundStacks(Minecraft client, AutomationGate.Lease permit) {
        var player = client.player;
        if (!AutomationGate.owns(permit) || player == null || client.gameMode == null
                || client.gui.screen() != null || player.containerMenu != player.inventoryMenu
                || !player.inventoryMenu.getCarried().isEmpty()) return;
        player.setXRot(AimSmoothing.step(player.getXRot(), 89f, 540f, 0.05, 22.0));
        if (player.getXRot() < 87f) return;
        var menu = player.inventoryMenu;
        int sent = 0;
        for (int slot = FIRST_INVENTORY_SLOT; slot <= LAST_INVENTORY_SLOT && sent < DROP_SLOTS_PER_TICK; slot++) {
            if (!raw().equals(itemId(menu.slots.get(slot).getItem()))) continue;
            client.gameMode.handleContainerInput(menu.containerId, slot, 1, ContainerInput.THROW, player);
            refundObserved = true;
            sent++;
        }
    }

    private static boolean hasRefundToDrop(Minecraft client) {
        return progress != null && client.player != null && client.player.getUUID().equals(account)
                && (progress.batch() == Batch.DROP || progress.batch() == Batch.STASH)
                && count(client, raw()) > 0;
    }

    /** Called by the AH worker after it has sequenced the purchase, before it opens a claim menu. */
    static boolean clearRefundBeforeAhClaim() {
        var client = Minecraft.getInstance();
        if (!Boolean.TRUE.equals(ScreenUtil.sync(() -> hasRefundToDrop(client)))) return true;
        var permit = AutomationGate.currentLease();
        if (permit == null || OWNER.equals(permit.owner)) return false;
        if (AhScreenUtil.currentScreen() != AhScreenUtil.AhScreen.NONE) ScreenUtil.closeAndWait(100);
        long deadline = System.currentTimeMillis() + 5_000;
        long emptySince = 0;
        while (AutomationGate.owns(permit) && System.currentTimeMillis() < deadline) {
            Boolean empty = ScreenUtil.sync(() -> {
                if (!hasRefundToDrop(client)) return true;
                if (!Failsafe.holding() && !LowballingMod.holdsGui() && !ScreenUtil.inCombatOrDead())
                    dropRefundStacks(client, permit);
                return false;
            });
            long now = System.currentTimeMillis();
            if (Boolean.TRUE.equals(empty)) {
                if (emptySince == 0) emptySince = now;
                else if (now - emptySince >= 200) return true;
            } else emptySince = 0;
            ScreenUtil.sleep(50);
        }
        System.out.println("[NPC Flipping] AH-Claim wartet auf ausstehende Materialabwürfe");
        return false;
    }

    private static void sellStack(Minecraft client) throws IOException {
        if (!title(client).equals("trades") || !(client.gui.screen() instanceof AbstractContainerScreen<?> screen))
            return;
        var slots = screen.getMenu().slots;
        boolean any = false;
        boolean mixedStack = false;
        for (int i = menuSize(screen); i < slots.size(); i++) {
            var stack = slots.get(i).getItem();
            int units = active().units(itemId(stack)) * stack.getCount();
            if (units == 0) continue;
            if (active() != Product.STONE && units > progress.refundQuantity()) {
                mixedStack |= progress.refundQuantity() >= active().units(itemId(stack));
                continue;
            }
            any = true;
            if ((long) units * active().value > NpcFlipProgress.LIMIT - progress.sold()) continue;
            if (!AutomationGate.owns(lease)) return;
            expectedSale = (long) units * active().value;
            saleName = plain(ScreenUtil.cleanName(stack.getHoverName().getString())).replaceFirst(" x[0-9,]+$", "");
            progress.saleSent(units);
            if (!click(client, i, 0, Step.SALE_ACK)) progress.saleNotSent();
            return;
        }
        if (any) pause(client, "NPC-Tageslimit fast erreicht. Rest bleibt im Inventar.");
        else if (mixedStack) {
            close(client);
            set(Step.SPLIT_STACK, 250, SCREEN_TIMEOUT);
        }
        else if (active() != Product.STONE && progress.refundQuantity() > 0) {
            progress.nextClaim();
            openMenu(client, Step.SACKS_MENU);
        } else completeBatch(client);
    }

    private static void splitInventoryStack(Minecraft client) {
        if (client.gui.screen() != null || !AutomationGate.owns(lease)) return;
        var inventory = new InventoryScreen(client.player);
        client.gui.setScreen(inventory);
        ownedScreen = inventory;
        var menu = inventory.getMenu();
        if (!menu.getCarried().isEmpty()) { finish(client, "Inventarcursor belegt", PASS_INTERVAL); return; }
        int source = -1, destination = -1;
        for (int i = FIRST_INVENTORY_SLOT; i < LAST_INVENTORY_SLOT; i++) {
            var stack = menu.slots.get(i).getItem();
            int unit = active().units(itemId(stack));
            if (stack.isEmpty()) destination = i;
            else if (unit > 0 && unit <= progress.refundQuantity() && stack.getCount() * unit > progress.refundQuantity())
                source = i;
        }
        if (source < 0) { openMenu(client, Step.TRADES_MENU); return; }
        if (destination < 0) { pause(client, "Ein freier Inventarplatz zum Teilen des Verkaufsstapels fehlt."); return; }
        client.gameMode.handleContainerInput(menu.containerId, source, 1, ContainerInput.PICKUP, client.player);
        client.gameMode.handleContainerInput(menu.containerId, destination, 0, ContainerInput.PICKUP, client.player);
        set(Step.SPLIT_ACK, 250, SCREEN_TIMEOUT);
    }

    private static int saleInventory(Minecraft client) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            var stack = client.player.getInventory().getItem(i);
            if (active().units(itemId(stack)) > 0) count += stack.getCount();
        }
        return count;
    }

    private static void completeBatch(Minecraft client) throws IOException {
        progress.batch(Batch.REFILL, 0);
        command(client, "managebazaarorders", Step.ORDERS);
    }

    private static void onChat(Minecraft client, String text) {
        if (client.player == null || progress == null || !client.player.getUUID().equals(account)) return;
        try {
            long gross = NpcFlipProgress.saleCoins(text);
            if (gross > 0) {
                boolean confirms = progress.saleUnconfirmed() && plain(text).replaceAll(" +", " ").startsWith("You sold " + saleName + " ")
                        && expectedSale == gross;
                progress.saleConfirmed(gross, confirms);
                sold = progress.sold();
                if (confirms && step == Step.SALE_ACK) set(Step.TRADES, 350, SCREEN_TIMEOUT);
                return;
            }
            String lower = text.toLowerCase(Locale.ROOT);
            if (progress.saleUnconfirmed() && !lower.contains("[bazaar]")
                    && (lower.contains("daily") || lower.contains("today"))
                    && lower.contains("limit") && lower.contains("sell")) {
                progress.saleRejected();
                pause(client, "NPC-Tageslimit vom Server bestätigt");
                return;
            }
            var fill = personalFill(text);
            if (fill != null) {
                personalFills.put(Product.lookup(plain(fill.item)), new FillNotice(fill.qty, System.currentTimeMillis()));
                if (enabled) orderChanged = true;
            }
            boolean ownsFlow = lease != null && AutomationGate.owns(lease);
            if ((progress.batch() == Batch.FLIP || progress.batch() == Batch.CANCEL) && recordCancelReceipt(text)) {
                refundObserved = true;
                if (ownsFlow) beginDrop(client);
                else nextPass = 0;
                return;
            }
            if (progress.batch() == Batch.FLIP && recordFlipReceipt(text)) {
                personalFills.remove(active());
                if (ownsFlow) set(Step.ORDERS, 250, SCREEN_TIMEOUT);
                else nextPass = 0;
                return;
            }
            if (!ownsFlow) return;
            if (step == Step.BUY_ACK && buyAcknowledged(text)) {
                ++lastOwnBuys;
                if (progress.batch() == Batch.REFILL) finishRefill(client, lastOwnBuys);
                else if (lastOwnBuys >= maxOrders() && !orderChanged) waitForOrders(client, lastOwnBuys);
                else finish(client, "Buy Order eingestellt", 1_250);
            } else if (step == Step.FLIP_ACK && text.equals("[Bazaar] You are overbidding too much!")) {
                progress.expectFlipPrice(0);
                finish(client, "Bazaar hat den Flippreis abgelehnt. Prüfe den Markt erneut.", PASS_INTERVAL);
            } else if (step == Step.STASH_ACK && lower.contains("successfully transferred") && lower.contains("stash")) {
                stashTransferred(client);
            } else if (step == Step.STASH && lower.contains("stash")
                    && (lower.contains("stash is empty") || lower.contains("no items in your") || lower.contains("have any items in your"))) {
                stashTransferred(client);
            }
        } catch (IOException | RuntimeException error) {
            System.out.println("[NPC Flipping] " + error);
            pause(client, "NPC-Zähler oder Batch konnte nicht gespeichert werden");
        }
    }

    private static boolean recordFlipReceipt(String text) throws IOException {
        var event = BazaarChatEvent.parse(text);
        if (event == null || event.type != BazaarChatEvent.Type.FLIPPED
                || !active().name.equalsIgnoreCase(plain(event.item))
                || event.qty <= 0 || event.qty > progress.refundQuantity()) return false;
        // A previously claimed part is excluded from the sell offer created by the server.
        progress.confirmFlipQuantity((int) event.qty);
        return true;
    }

    private static final java.util.regex.Pattern CANCEL_RECEIPT = java.util.regex.Pattern.compile(
            "^\\[Bazaar] Cancelled! Refunded ([0-9,]+)x (.+?) from cancelling Sell Offer!$", java.util.regex.Pattern.CASE_INSENSITIVE);

    private static boolean recordCancelReceipt(String text) throws IOException {
        var match = CANCEL_RECEIPT.matcher(text);
        if (!match.matches()) return false;
        String expected = progress.enchantedOffer() ? "Enchanted Hard Stone" : active().name;
        if (!expected.equalsIgnoreCase(plain(match.group(2)))) return false;
        int units = progress.enchantedOffer() ? NpcFlipProgress.NPC_PRICE : 1;
        long refunded = Long.parseLong(match.group(1).replace(",", "")) * units;
        if (refunded <= 0 || refunded > progress.refundQuantity()) return false;
        if (progress.enchantedOffer()) progress.recoverRefund((int) refunded);
        else progress.batch(Batch.DROP, (int) refunded);
        return true;
    }

    private static boolean materialInStash(Minecraft client, int insert) {
        if (findMenuItem(client, raw()) >= 0 || active() == Product.STONE && findMenuItem(client, ENCHANTED) >= 0)
            return true;
        return lore(slotItem(client, insert)).stream().anyMatch(line -> plain(line).endsWith(active().name));
    }

    private static boolean buyAcknowledged(String text) {
        var event = BazaarChatEvent.parse(text);
        return event != null && event.type == BazaarChatEvent.Type.BUY_SETUP
                && active().name.equalsIgnoreCase(plain(event.item)) && event.qty == ORDER_SIZE
                && Math.abs(event.price - ORDER_SIZE * buyPrice) < 0.51;
    }

    private static void openStash(Minecraft client) {
        stashInsertTried = false;
        command(client, "viewstash material", Step.STASH);
        if (step == Step.STASH) System.out.println("[NPC Flipping] Materialstash angefordert (/viewstash material)");
    }

    private static void stashTransferred(Minecraft client) throws IOException {
        progress.stashFinished(!progress.recovering() || refundObserved);
        refundObserved = false;
        if (title(client).equals("view stash")) ownedScreen = client.gui.screen();
        if (progress.batch() == Batch.SELL) openForSaleOrClaim(client);
        else command(client, "managebazaarorders", Step.ORDERS);
    }

    private static void openForSaleOrClaim(Minecraft client) throws IOException {
        int items = saleInventory(client);
        if (!progress.claimed() && (progress.claimArrived(items) || items > 0 && progress.recovering())) progress.noteClaim();
        if (!progress.claimed()) openMenu(client, Step.SACKS_MENU);
        else if (items > 0) openMenu(client, Step.TRADES_MENU);
        else if (active() != Product.STONE && progress.refundQuantity() > 0) { progress.nextClaim(); openMenu(client, Step.SACKS_MENU); }
        else completeBatch(client);
    }

    private static void openMenu(Minecraft client, Step next) {
        if (!AutomationGate.owns(lease)) return;
        close(client);
        int selected = client.player.getInventory().getSelectedSlot();
        for (int i = 0; i < 9; i++) {
            if (!"SKYBLOCK_MENU".equals(itemId(client.player.getInventory().getItem(i)))) continue;
            client.player.getInventory().setSelectedSlot(i);
            client.gameMode.useItem(client.player, InteractionHand.MAIN_HAND);
            client.player.getInventory().setSelectedSlot(selected);
            set(next, 400, SCREEN_TIMEOUT);
            return;
        }
        pause(client, "SkyBlock-Menü fehlt in der Hotbar.");
    }

    private static void sign(Minecraft client, int slot, String text, Step next) {
        if (slot < 0 || !AutomationGate.owns(lease)) return;
        SignInput.set(text);
        click(client, slot, 0, next);
    }

    private static boolean click(Minecraft client, int slot, int button, Step next) {
        if (slot < 0 || !AutomationGate.owns(lease)) return false;
        ownedScreen = client.gui.screen();
        if (!ScreenUtil.clickNow(slot, button)) return false;
        actionScreen = ownedScreen;
        retries = 0;
        retryAt = System.currentTimeMillis() + 550;
        set(next, 180, SCREEN_TIMEOUT);
        return true;
    }

    private static void retryButton(Minecraft client, String name, long now) {
        if (retries >= 4 || now < retryAt || client.gui.screen() != actionScreen || !AutomationGate.owns(lease)) return;
        int slot = button(client, name);
        if (slot >= 0 && ScreenUtil.clickNow(slot, 0)) { retries++; retryAt = now + 550; }
    }

    private static void command(Minecraft client, String command, Step next) {
        if (!AutomationGate.owns(lease) || client.getConnection() == null) return;
        close(client);
        if (next == Step.PRODUCT) { searchPage = null; shortSearch = false; }
        client.getConnection().sendCommand(command);
        set(next, 400, SCREEN_TIMEOUT);
    }

    private static void close(Minecraft client) {
        Screen screen = client.gui.screen();
        if (screen != null && screen == ownedScreen) screen.onClose();
        ownedScreen = null;
    }

    private static void set(Step next, long delay, long timeout) {
        step = next;
        if (next == Step.ORDERS) checkMissingOfferAt = 0;
        long now = System.currentTimeMillis();
        nextAction = now + delay;
        deadline = now + timeout;
        status = switch (next) {
            case ORDERS -> "Prüfe NPC-Orders";
            case PRODUCT, AMOUNT, PRICE, CONFIRM_BUY, BUY_ACK -> "Buy Order 71.680 × " + active().name;
            case FLIP_OPTIONS, FLIP_ACK, CANCEL_OPTIONS, CANCEL_ACK -> "Gefüllte Order wird umgewandelt";
            case DROP -> "Werfe " + active().name + " ab";
            case PICKUP_SETTLE -> "Warte kurz auf Aufnahme der Stapel";
            case STASH, STASH_ACK -> "Materialstash in die Säcke übertragen";
            case SACKS_MENU, BAGS, SACKS, MINING_SACK, CLAIM_ACK -> "Material aus dem Sack entnehmen";
            case SPLIT_STACK, SPLIT_ACK -> "Verkaufsstapel teilen";
            case TRADES_MENU, RECIPES, TRADES, SALE_ACK -> "Material beim NPC verkaufen";
            case IDLE -> "Wartet";
        };
    }

    private static void finish(Minecraft client, String reason, long retry) {
        if (lease != null) {
            SignInput.clear();
            close(client);
        }
        AutomationGate.release(lease);
        lease = null;
        flipQuote = null;
        actionScreen = null;
        sharedOrders = null;
        pendingBuySlot = -1;
        pendingBuyItem = null;
        step = Step.IDLE;
        status = reason;
        nextPass = System.currentTimeMillis() + retry;
    }

    private static void pause(Minecraft client, String reason) {
        finish(client, reason, PASS_INTERVAL);
        long now = System.currentTimeMillis();
        if (enabled && client.player != null && now >= nextMessageAt) {
            nextMessageAt = now + 60_000;
            client.player.sendSystemMessage(Component.literal("[NPC Flipping] " + reason));
        }
    }

    private static boolean recognized(String title) {
        return title.contains("bazaar") || title.contains("hard stone") || title.endsWith("order options")
                || title.equals("view stash") || title.equals("your bags") || title.equals("sack of sacks")
                || title.equals("gemstones sack") || title.contains("gemstone") || title.equals("enchanted mining sack") || title.equals("skyblock menu")
                || title.equals("recipe book") || title.equals("trades")
                || title.startsWith("how many do you want") || title.startsWith("how much do you want");
    }

    private static int menuSize(AbstractContainerScreen<?> screen) {
        return screen.getMenu() instanceof ChestMenu chest ? chest.getContainer().getContainerSize() : 0;
    }

    private static ItemStack slotItem(Minecraft client, int slot) {
        if (client.gui.screen() instanceof AbstractContainerScreen<?> screen && slot >= 0
                && slot < screen.getMenu().slots.size()) return screen.getMenu().slots.get(slot).getItem();
        return ItemStack.EMPTY;
    }

    private static int count(Minecraft client, String id) {
        int count = 0;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack item = client.player.getInventory().getItem(slot);
            if (id.equals(itemId(item))) count += item.getCount();
        }
        ItemStack offhand = client.player.getOffhandItem();
        if (id.equals(raw()) && id.equals(itemId(offhand))) count += offhand.getCount();
        return count;
    }

    private static String title(Minecraft client) {
        Screen screen = client.gui.screen();
        return screen == null ? "" : ScreenUtil.cleanName(screen.getTitle().getString()).toLowerCase(Locale.ROOT);
    }

    private static String itemId(ItemStack item) {
        var data = item.get(DataComponents.CUSTOM_DATA);
        return data == null ? "" : data.copyTag().getStringOr("id", "");
    }

    private static List<String> lore(ItemStack item) {
        var lore = item.get(DataComponents.LORE);
        return lore == null ? List.of() : lore.lines().stream().map(line -> ScreenUtil.cleanName(line.getString())).toList();
    }

    private static int button(Minecraft client, String label) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> screen)) return -1;
        for (int i = 0; i < menuSize(screen); i++) {
            ItemStack stack = slotItem(client, i);
            if (!stack.isEmpty() && plain(ScreenUtil.cleanName(stack.getHoverName().getString())).equalsIgnoreCase(label)) return i;
        }
        return -1;
    }

    private static int findMenuItem(Minecraft client, String id) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> screen)) return -1;
        for (int i = 0; i < menuSize(screen); i++) if (id.equals(itemId(slotItem(client, i)))) return i;
        return -1;
    }

    private static String gemFamily() {
        return active().name.substring("Rough ".length(), active().name.length() - " Gemstone".length());
    }

    private static boolean productMatches(Minecraft client, String label) {
        int create = button(client, label);
        if (create < 0) return false;
        // The order button is a map. The actual Bazaar product is the central preview.
        ItemStack preview = slotItem(client, 13);
        String id = itemId(preview);
        if (!id.isEmpty()) return raw().equals(id);
        if (active().name.equalsIgnoreCase(plain(ScreenUtil.cleanName(preview.getHoverName().getString())))) return true;
        var lines = lore(slotItem(client, create));
        if (!lines.isEmpty() && active().name.equalsIgnoreCase(plain(lines.getFirst()))) return true;
        return raw().equals(itemId(slotItem(client, create)))
                || plain(title(client)).endsWith(active().name.toLowerCase(Locale.ROOT)) && !title(client).contains("enchanted");
    }

    private static final java.util.regex.Pattern EXACT_FILL = java.util.regex.Pattern.compile(
            "(?i)^Filled:\\s*([0-9][0-9,]*)\\s*/\\s*([0-9][0-9,]*)(?:[ !)\\t(].*)?$");

    static boolean clearlyFilled(List<String> lines) {
        for (String line : lines) {
            if (line.matches("(?i)^Filled:.*(?:\\s|\\()100%(?:[)!\\s]*)$")) return true;
            var exact = EXACT_FILL.matcher(line);
            if (exact.matches()) {
                String filled = exact.group(1).replace(",", "");
                String total = exact.group(2).replace(",", "");
                if (!filled.equals("0") && filled.equals(total)) return true;
            }
        }
        return false;
    }

    static boolean buyConfirmation(ItemStack stack) {
        List<String> lines = lore(stack);
        if (!itemId(stack).isEmpty() && !raw().equals(itemId(stack))) return false;
        boolean quantity = false, price = false, total = false;
        for (String line : lines) {
            String normalized = plain(line).replace(",", "").replaceAll(" +", " ");
            if (normalized.equals("Order: " + ORDER_SIZE + "x " + active().name)) quantity = true;
            if (normalized.startsWith("Price per unit: ")) price = matchesCoins(normalized.substring(16), buyPrice);
            if (normalized.startsWith("Total price: ")) total = matchesCoins(normalized.substring(13), ORDER_SIZE * buyPrice);
        }
        return quantity && price && total && BazaarDailyLimit.remaining() >= ORDER_SIZE * buyPrice;
    }
    private static boolean matchesCoins(String value, double expected) {
        try { return Math.abs(Double.parseDouble(value.split(" ")[0]) - expected) < 0.01; }
        catch (NumberFormatException ignored) { return false; }
    }
}
