package com.coflnet.ahflipper;

import com.coflnet.ahflipper.NpcFlipProgress.Batch;
import com.coflnet.failsafe.Failsafe;
import com.coflnet.flipper.FlipperMod;
import com.coflnet.flipper.trading.BazaarChatEvent;
import com.coflnet.flipper.trading.BazaarDailyLimit;
import com.coflnet.flipper.trading.ScreenUtil;
import com.coflnet.flipper.trading.SignInput;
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

public final class NpcFlipper implements ClientModInitializer {
    static final String OWNER = "npc-flipper";
    static final int ORDER_SIZE = 71_680;
    static final int MAX_ORDERS = 2;
    private static final String RAW = "HARD_STONE";
    private static final String ENCHANTED = "ENCHANTED_HARD_STONE";
    private static final long SCREEN_TIMEOUT = 7_000L;
    private static final long PASS_INTERVAL = 15_000L;
    private static final long ORDER_CHECK_FALLBACK = 300_000L;
    private static final long DROP_SETTLE_MS = 1_500L;
    private static final int DROP_SLOTS_PER_TICK = 3;
    private static final int FIRST_INVENTORY_SLOT = 9;
    private static final int LAST_INVENTORY_SLOT = 45;

    private enum Step {
        IDLE, ORDERS, PRODUCT, AMOUNT, PRICE, CONFIRM_BUY, BUY_ACK, FLIP_OPTIONS, FLIP_ACK,
        CANCEL_OPTIONS, CANCEL_ACK, DROP, PICKUP_SETTLE, STASH, STASH_ACK, SACKS_MENU, BAGS,
        SACKS, MINING_SACK, CLAIM_ACK, TRADES_MENU, RECIPES, TRADES, SALE_ACK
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
    private static long nextPass;
    private static boolean waitingForOrders;
    private static boolean orderChanged;
    private static long orderCheckAt;
    private static int lastOwnBuys;
    private static ClientLevel orderLevel;
    private static long expectedSale;
    private static boolean stashInsertTried;
    private static int nextDropSlot;
    private static NpcFlipProgress progress;
    private static UUID account;

    @Override public void onInitializeClient() {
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
    public static boolean ownsGui() { return lease != null; }
    public static String status() { return status; }
    public static String dailyUsage() { return ScreenUtil.formatCoins(sold) + " / 200M"; }
    public static boolean isReservedItem(String idOrName) {
        if (idOrName == null) return false;
        String cleaned = ScreenUtil.cleanName(idOrName).trim();
        return cleaned.equalsIgnoreCase(RAW) || cleaned.equalsIgnoreCase(ENCHANTED)
                || cleaned.equalsIgnoreCase("Hard Stone") || cleaned.equalsIgnoreCase("Enchanted Hard Stone");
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
    }

    // Called after the higher-priority lease replaces ours. It runs before the next queued AH click.
    static void preempted(AutomationGate.Lease displaced) {
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> {
            if (lease == displaced) finish(client, "Warte auf AH", 1_000);
        });
    }

    private static void tick(Minecraft client) {
        try {
            if (client.level != orderLevel) {
                orderLevel = client.level;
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
                account = client.player.getUUID();
            }
            progress.roll();
            sold = progress.sold();
            if (!enabled) return;
            if (progress.atLimit()) {
                pause(client, "NPC-Tageslimit erreicht");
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
                else finish(client, "Kein bestätigter Übergang bei " + step, PASS_INTERVAL);
                return;
            }
            advance(client, now);
        } catch (IOException | RuntimeException error) {
            System.out.println("[NPC Flipping] " + error);
            pause(client, "Fehler beim NPC-Flipper. Details im Client-Log.");
        }
    }

    private static void begin(Minecraft client) throws IOException {
        if (client.gui.screen() != null) return;
        var acquired = AutomationGate.tryAcquire(OWNER, false);
        if (acquired == null) return;
        lease = acquired;
        waitingForOrders = false;
        orderChanged = false;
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
        if (!enabled || !waitingForOrders || lease != null || client.player == null
                || orderLevel != client.level || progress == null || !ordersScreenReady(client)) return;
        var buys = ownHardStoneOrders(client, orders).stream().filter(order -> !order.sellSide).toList();
        if (buys.stream().anyMatch(order -> isFilledBuy(client, order))
                || buys.size() < lastOwnBuys && button(client, "Next Page") < 0
                && !BazaarDailyLimit.reached() && enoughRoomForOrder()) {
            orderChanged = true;
        }
        // The Bazaar flipper already refreshed our view. An idle safety scan is unnecessary.
        orderCheckAt = System.currentTimeMillis() + ORDER_CHECK_FALLBACK;
    }

    private static boolean ordersScreenReady(Minecraft client) {
        return title(client).contains("bazaar orders") && button(client, "Close") >= 0;
    }

    private static boolean enoughRoomForOrder() {
        return progress.sold() <= NpcFlipProgress.LIMIT - ORDER_SIZE - NpcFlipProgress.NPC_PRICE;
    }

    private static List<ScreenUtil.GuiOrder> ownHardStoneOrders(Minecraft client, List<ScreenUtil.GuiOrder> orders) {
        var own = new ArrayList<ScreenUtil.GuiOrder>();
        for (var order : orders) {
            ItemStack stack = slotItem(client, order.slot);
            if (RAW.equals(itemId(stack)) && ownedBy(client, stack)) own.add(order);
        }
        return own;
    }

    private static boolean isFilledBuy(Minecraft client, ScreenUtil.GuiOrder order) {
        return !order.sellSide && order.claimable > 0 && clearlyFilled(lore(slotItem(client, order.slot)));
    }

    static boolean isHardStoneFillNotice(String text) {
        if (!text.startsWith("[Bazaar] Your Buy Order ") || !text.endsWith(" was filled!")) return false;
        var event = BazaarChatEvent.parse(text);
        return event != null && event.type == BazaarChatEvent.Type.BUY_FILLED
                && event.qty > 0 && "Hard Stone".equals(event.item);
    }

    private static void advance(Minecraft client, long now) throws IOException {
        var player = client.player;
        Screen current = client.gui.screen();
        if (current instanceof AbstractSignEditScreen || recognized(title(client))) ownedScreen = current;
        switch (step) {
            case ORDERS -> scanOrders(client);
            case PRODUCT -> {
                if (!title(client).contains("bazaar") && !title(client).contains("hard stone")) return;
                if (button(client, "Create Buy Order") >= 0 && productIsHardStone(client, "Create Buy Order")) {
                    click(client, button(client, "Create Buy Order"), 0, Step.AMOUNT);
                } else if (button(client, "Hard Stone") >= 0) {
                    click(client, button(client, "Hard Stone"), 0, Step.PRODUCT);
                } else if (title(client).contains("bazaar") && button(client, "Search") >= 0) {
                    sign(client, button(client, "Search"), "Hard Stone", Step.PRODUCT);
                }
            }
            case AMOUNT -> { if (title(client).contains("how many do you want")) sign(client, button(client, "Custom Amount"), "71680", Step.PRICE); }
            case PRICE -> { if (title(client).contains("how much do you want to pay")) sign(client, button(client, "Custom Price"), "0.1", Step.CONFIRM_BUY); }
            case CONFIRM_BUY -> {
                int slot = button(client, "Buy Order");
                if (title(client).contains("confirm buy order") && slot >= 0 && buyConfirmation(slotItem(client, slot))) {
                    click(client, slot, 0, Step.BUY_ACK);
                }
            }
            case FLIP_OPTIONS -> {
                if (title(client).equals("order options") && button(client, "Flip Order") >= 0)
                    sign(client, button(client, "Flip Order"), "1", Step.FLIP_ACK);
            }
            case CANCEL_OPTIONS -> {
                if (title(client).equals("order options")) click(client, button(client, "Cancel Order"), 0, Step.CANCEL_ACK);
            }
            case DROP -> {
                if (count(client, RAW) == 0) {
                    set(Step.PICKUP_SETTLE, DROP_SETTLE_MS, SCREEN_TIMEOUT);
                    return;
                }
                if (!player.onGround() || player.getDeltaMovement().horizontalDistance() > 0.065) return;
                if (title(client).contains("bazaar orders") || title(client).equals("order options")) {
                    close(client);
                    nextAction = now + 250;
                    return;
                }
                if (!(current == null || current == ownedScreen && ownedScreen instanceof InventoryScreen)) return;
                player.setXRot(AimSmoothing.step(player.getXRot(), 89f, 360f, 0.05, 22.0));
                if (player.getXRot() < 87f) return;
                if (current == null) {
                    client.gui.setScreen(new InventoryScreen(player));
                    ownedScreen = client.gui.screen();
                }
                if (!(ownedScreen instanceof InventoryScreen inventory)) return;
                nextDropSlot = dropInventoryPass(client, inventory, nextDropSlot);
                if (nextDropSlot > LAST_INVENTORY_SLOT) {
                    close(client);
                    set(Step.PICKUP_SETTLE, DROP_SETTLE_MS, SCREEN_TIMEOUT);
                }
            }
            case PICKUP_SETTLE -> {
                // Give dropped stacks time to enter the sack before emptying the material stash.
                progress.batch(Batch.STASH, progress.refundQuantity());
                openStash(client);
            }
            case STASH -> {
                if (!title(client).equals("view stash")) return;
                int insert = button(client, "Insert Into Sacks");
                if (insert < 0) return;
                boolean hardStoneInStash = findMenuItem(client, RAW) >= 0
                        || lore(slotItem(client, insert)).stream().anyMatch(line -> line.endsWith("x Hard Stone"));
                if (hardStoneInStash) {
                    if (!stashInsertTried) stashInsertTried = click(client, insert, 0, Step.STASH_ACK);
                    else if (now > deadline - 1_000)
                        pause(client, "Hard Stone bleibt im Stash. Freien Sackplatz prüfen.");
                } else {
                    stashTransferred(client);
                }
            }
            case SACKS_MENU -> { if (title(client).equals("skyblock menu")) click(client, button(client, "Your Bags"), 0, Step.BAGS); }
            case BAGS -> { if (title(client).equals("your bags")) click(client, button(client, "Sack of Sacks"), 0, Step.SACKS); }
            case SACKS -> {
                if (title(client).equals("sack of sacks")) click(client, button(client, "Large Enchanted Mining Sack"), 1, Step.MINING_SACK);
            }
            case MINING_SACK -> {
                if (!title(client).equals("enchanted mining sack")) return;
                int slot = findMenuItem(client, ENCHANTED);
                if (slot < 0) return;
                if (lore(slotItem(client, slot)).stream().anyMatch(line -> line.startsWith("Stored: 0/"))) {
                    if (progress.refundQuantity() < NpcFlipProgress.NPC_PRICE) completeBatch(client);
                    else if (System.currentTimeMillis() > deadline - 1_000)
                        pause(client, "Kein Enchanted Hard Stone im Sack. Komprimierung prüfen.");
                    return;
                }
                progress.claimSent(count(client, ENCHANTED));
                click(client, slot, 0, Step.CLAIM_ACK);
            }
            case CLAIM_ACK -> {
                if (progress.claimArrived(count(client, ENCHANTED))) {
                    progress.noteClaim();
                    openMenu(client, Step.TRADES_MENU);
                }
            }
            case TRADES_MENU -> { if (title(client).equals("skyblock menu")) click(client, button(client, "Recipe Book"), 0, Step.RECIPES); }
            case RECIPES -> { if (title(client).equals("recipe book")) click(client, button(client, "Trades"), 0, Step.TRADES); }
            case TRADES -> sellStack(client);
            case STASH_ACK -> {
                if (title(client).equals("view stash") && button(client, "Insert Into Sacks") >= 0
                        && findMenuItem(client, RAW) < 0 && !lore(slotItem(client, button(client, "Insert Into Sacks")))
                        .stream().anyMatch(line -> line.endsWith("x Hard Stone"))) stashTransferred(client);
            }
            default -> { /* Wait for the server message. */ }
        }
    }

    private static void scanOrders(Minecraft client) throws IOException {
        if (!ordersScreenReady(client)) return;
        ownedScreen = client.gui.screen();
        var own = ownHardStoneOrders(client, ScreenUtil.scanAllOrders());

        if (progress.batch() == Batch.FLIP || progress.batch() == Batch.CANCEL) {
            var sales = own.stream().filter(order -> order.sellSide && order.unitPrice == 1
                    && order.amount <= ORDER_SIZE && (progress.refundQuantity() == 0
                    || order.amount == progress.refundQuantity())).toList();
            if (sales.size() > 1) {
                pause(client, "Mehrere passende Hard-Stone-Sell-Orders. Zuordnung prüfen.");
                return;
            }
            if (sales.size() == 1) {
                var sale = sales.getFirst();
                progress.batch(Batch.CANCEL, (int) sale.amount);
                click(client, sale.slot, 0, Step.CANCEL_OPTIONS);
                return;
            }
            if (progress.batch() == Batch.CANCEL) {
                beginDrop(client);
                return;
            }
        }
        var filled = own.stream().filter(order -> isFilledBuy(client, order)).findFirst().orElse(null);
        int count = (int) own.stream().filter(order -> !order.sellSide).count();
        if (progress.batch() == Batch.REFILL) {
            orderChanged |= filled != null;
            refillOrder(client, count);
            return;
        }
        if (filled != null) {
            progress.batch(Batch.FLIP, 0);
            click(client, filled.slot, 1, Step.FLIP_OPTIONS);
            return;
        }
        if (progress.batch() == Batch.FLIP) {
            pause(client, "Offener Flip nicht mehr eindeutig im Orderbuch.");
            return;
        }
        if (count == 0 && !enoughRoomForOrder()) {
            pause(client, "NPC-Tageslimit fast erreicht. Keine neue volle Order.");
            return;
        }
        if (count >= MAX_ORDERS || button(client, "Next Page") >= 0 || BazaarDailyLimit.reached()
                || !enoughRoomForOrder()) {
            waitForOrders(client, count);
            return;
        }
        lastOwnBuys = count;
        command(client, "bz", Step.PRODUCT);
    }

    private static void refillOrder(Minecraft client, int count) throws IOException {
        if (count >= MAX_ORDERS || progress.replacementTarget() > 0 && count >= progress.replacementTarget()
                || button(client, "Next Page") >= 0 || BazaarDailyLimit.reached() || !enoughRoomForOrder()) {
            finishRefill(client, count);
            return;
        }
        if (progress.replacementTarget() == 0) progress.expectReplacement(count + 1);
        lastOwnBuys = count;
        command(client, "bz", Step.PRODUCT);
    }

    private static void finishRefill(Minecraft client, int count) throws IOException {
        progress.batch(Batch.NONE, 0);
        waitForOrders(client, count);
    }

    private static void beginDrop(Minecraft client) throws IOException {
        close(client);
        if (progress.batch() != Batch.DROP) progress.batch(Batch.DROP, progress.refundQuantity());
        nextDropSlot = FIRST_INVENTORY_SLOT;
        set(Step.DROP, 200, 8_000);
    }

    private static int dropInventoryPass(Minecraft client, InventoryScreen inventory, int slot) {
        int sent = 0;
        while (slot <= LAST_INVENTORY_SLOT && sent < DROP_SLOTS_PER_TICK && AutomationGate.owns(lease)) {
            if (RAW.equals(itemId(inventory.getMenu().slots.get(slot).getItem()))) {
                client.gameMode.handleContainerInput(inventory.getMenu().containerId,
                        slot, 1, ContainerInput.THROW, client.player);
                sent++;
            }
            slot++;
        }
        return slot;
    }

    private static void sellStack(Minecraft client) throws IOException {
        if (!title(client).equals("trades") || !(client.gui.screen() instanceof AbstractContainerScreen<?> screen))
            return;
        var slots = screen.getMenu().slots;
        boolean any = false;
        for (int i = menuSize(screen); i < slots.size(); i++) {
            var stack = slots.get(i).getItem();
            if (!ENCHANTED.equals(itemId(stack))) continue;
            any = true;
            if (!progress.canSell(stack.getCount())) continue;
            if (!AutomationGate.owns(lease)) return;
            expectedSale = (long) stack.getCount() * NpcFlipProgress.NPC_PRICE;
            progress.saleSent();
            if (!click(client, i, 0, Step.SALE_ACK)) progress.saleNotSent();
            return;
        }
        if (any) pause(client, "NPC-Tageslimit fast erreicht. Rest bleibt im Inventar.");
        else completeBatch(client);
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
                boolean confirms = progress.saleUnconfirmed() && text.startsWith("You sold Enchanted Hard Stone")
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
            if (enabled && isHardStoneFillNotice(text)) orderChanged = true;
            if (lease == null || !AutomationGate.owns(lease)) return;
            if (step == Step.BUY_ACK && buyAcknowledged(text)) {
                ++lastOwnBuys;
                if (progress.batch() == Batch.REFILL) finishRefill(client, lastOwnBuys);
                else if (lastOwnBuys >= MAX_ORDERS && !orderChanged) waitForOrders(client, lastOwnBuys);
                else finish(client, "Hard Stone für 0,1 eingestellt", 1_250);
            } else if (step == Step.FLIP_ACK && lower.contains("order flipped") && lower.contains("hard stone")) {
                int qty = firstQuantity(text.substring(text.indexOf('!') + 1));
                if (qty > 0) progress.batch(Batch.FLIP, qty);
                set(Step.ORDERS, 450, SCREEN_TIMEOUT);
            } else if (step == Step.CANCEL_ACK && lower.contains("cancelled")
                    && lower.contains("hard stone") && lower.contains("sell offer")) {
                int refunded = firstQuantity(text.substring(lower.indexOf("refunded") + 8));
                if (refunded > 0) progress.batch(Batch.CANCEL, refunded);
                // The refund message arrives before Bazaar opens its refreshed order list.
                set(Step.ORDERS, 450, SCREEN_TIMEOUT);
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

    private static boolean buyAcknowledged(String text) {
        var event = BazaarChatEvent.parse(text);
        return event != null && event.type == BazaarChatEvent.Type.BUY_SETUP
                && "Hard Stone".equalsIgnoreCase(event.item) && event.qty == ORDER_SIZE
                && event.price == ORDER_SIZE / 10.0;
    }

    private static int firstQuantity(String text) {
        var m = java.util.regex.Pattern.compile("(\\d[\\d,]*)x", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(text);
        return m.find() ? Integer.parseInt(m.group(1).replace(",", "")) : 0;
    }

    private static void openStash(Minecraft client) {
        stashInsertTried = false;
        command(client, "viewstash material", Step.STASH);
        if (step == Step.STASH) System.out.println("[NPC Flipping] Materialstash angefordert (/viewstash material)");
    }

    private static void stashTransferred(Minecraft client) throws IOException {
        progress.batch(Batch.SELL, progress.refundQuantity());
        if (title(client).equals("view stash")) ownedScreen = client.gui.screen();
        openForSaleOrClaim(client);
    }

    private static void openForSaleOrClaim(Minecraft client) throws IOException {
        int items = count(client, ENCHANTED);
        if (!progress.claimed() && progress.claimArrived(items)) progress.noteClaim();
        if (!progress.claimed()) openMenu(client, Step.SACKS_MENU);
        else if (items > 0) openMenu(client, Step.TRADES_MENU);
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
        set(next, 400, SCREEN_TIMEOUT);
        return true;
    }

    private static void command(Minecraft client, String command, Step next) {
        if (!AutomationGate.owns(lease) || client.getConnection() == null) return;
        close(client);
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
        long now = System.currentTimeMillis();
        nextAction = now + delay;
        deadline = now + timeout;
        status = switch (next) {
            case ORDERS -> "Prüfe Hard-Stone-Orders";
            case PRODUCT, AMOUNT, PRICE, CONFIRM_BUY, BUY_ACK -> "Buy Order 71.680 × 0,1";
            case FLIP_OPTIONS, FLIP_ACK, CANCEL_OPTIONS, CANCEL_ACK -> "Gefüllte Order wird umgewandelt";
            case DROP -> "Werfe Hard-Stone-Stapel ab";
            case PICKUP_SETTLE -> "Warte kurz auf Aufnahme der Stapel";
            case STASH, STASH_ACK -> "Materialstash in die Säcke übertragen";
            case SACKS_MENU, BAGS, SACKS, MINING_SACK, CLAIM_ACK -> "Enchanted Hard Stone entnehmen";
            case TRADES_MENU, RECIPES, TRADES, SALE_ACK -> "Enchanted Hard Stone verkaufen";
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
        step = Step.IDLE;
        status = reason;
        nextPass = System.currentTimeMillis() + retry;
    }

    private static void pause(Minecraft client, String reason) {
        boolean wasEnabled = enabled;
        enabled = false;
        finish(client, reason, 3_000);
        if (wasEnabled && client.player != null)
            client.player.sendSystemMessage(Component.literal("[NPC Flipping] " + reason));
    }

    private static boolean recognized(String title) {
        return title.contains("bazaar") || title.contains("hard stone") || title.equals("order options")
                || title.equals("view stash") || title.equals("your bags") || title.equals("sack of sacks")
                || title.equals("enchanted mining sack") || title.equals("skyblock menu")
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
        if (RAW.equals(id) && RAW.equals(itemId(offhand))) count += offhand.getCount();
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
            if (!stack.isEmpty() && ScreenUtil.cleanName(stack.getHoverName().getString()).equalsIgnoreCase(label)) return i;
        }
        return -1;
    }

    private static int findMenuItem(Minecraft client, String id) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> screen)) return -1;
        for (int i = 0; i < menuSize(screen); i++) if (id.equals(itemId(slotItem(client, i)))) return i;
        return -1;
    }

    private static boolean productIsHardStone(Minecraft client, String label) {
        var stack = slotItem(client, button(client, label));
        return RAW.equals(itemId(stack)) || title(client).endsWith("hard stone") && !title(client).endsWith("enchanted hard stone");
    }

    private static boolean ownedBy(Minecraft client, ItemStack stack) {
        String name = client.player.getGameProfile().name();
        return lore(stack).stream().anyMatch(line -> line.startsWith("By: ")
                && line.substring(4).replaceFirst("^(?:\\[[^]]+\\]\\s*)+", "").trim().equalsIgnoreCase(name));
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
        return RAW.equals(itemId(stack)) && lines.contains("Price per unit: 0.1 coins")
                && lines.contains("Order: 71,680x Hard Stone") && lines.contains("Total price: 7,168 coins");
    }
}
