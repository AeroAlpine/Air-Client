package com.coflnet.ahflipper;

import com.coflnet.flipper.FlipperConfig;
import com.coflnet.flipper.data.MarketData;
import com.coflnet.flipper.trading.ScreenUtil;
import com.coflnet.flipper.trading.SignInput;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import pingplus.voicechat.client.VoicechatClient;
import pingplus.voicechat.client.gui.ClickGuiScreen;
import pingplus.voicechat.client.hud.ArraylistHud;
import pingplus.voicechat.client.hud.CoordinatesHud;
import pingplus.voicechat.client.hud.FpsHud;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class NpcFlipperGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            context.waitFor(mc -> mc.player != null && mc.player.onGround());
            context.waitTicks(2);
            context.runOnClient(mc -> {
                checkDailyLedger();
                checkLockedLedger();
                checkBazaarAccounting();
                checkPriority();
                var menu = new SimpleContainer(27);
                String player = mc.player.getGameProfile().name();
                menu.setItem(10, hardStoneOrder(player, "Filled: 71.7k/71.7k 100%!"));
                menu.setItem(11, item("SELL Enchanted Hard Stone", "Offer amount: 64x", "Price per unit: 550.1 coins"));
                menu.setItem(12, item("BUY Coal", "Order amount: 128x", "Price per unit: 4.1 coins"));
                menu.setItem(22, item("Close"));
                var screen = new ContainerScreen(new ChestMenu(MenuType.GENERIC_9x3, 5, mc.player.getInventory(), menu, 3),
                        mc.player.getInventory(), Component.literal("Co-op Bazaar Orders"));
                mc.gui.setScreen(screen);
                try {
                    var all = ScreenUtil.scanAllOrders();
                    if (all.size() != 3 || all.getFirst().amount != NpcFlipper.ORDER_SIZE
                            || all.getFirst().filled != NpcFlipper.ORDER_SIZE)
                        throw new AssertionError("Recorded compact 100% order did not parse");
                    var ordinary = ScreenUtil.scanOrders();
                    if (ordinary.size() != 1 || !ordinary.getFirst().itemName.equals("Coal")
                            || ScreenUtil.findOrderSlot("Hard Stone", false) != -1)
                        throw new AssertionError("Ordinary Bazaar reached reserved item");
                    checkSharedOrderScan(mc, menu, screen, player);
                    checkCoopFillOwnership(mc, menu, player);
                    checkPausedNpcOwnership(mc, menu);
                } finally {
                    mc.gui.setScreen(null);
                }
                checkModule();
                if (!NpcFlipper.clearlyFilled(List.of("Filled: 71.7k/71.7k 100%!"))
                        || !NpcFlipper.clearlyFilled(List.of("Filled: 1/1 (100%)"))
                        || !NpcFlipper.clearlyFilled(List.of("Filled: 1,664/1,664"))
                        || NpcFlipper.clearlyFilled(List.of("Filled: 717/71.7k 1%!"))
                        || NpcFlipper.clearlyFilled(List.of("Filled: 71/71.7k (0.1%)")))
                    throw new AssertionError("Filled-order parsing");
                var config = new FlipperConfig();
                if (!config.isBlocked("HARD_STONE", "Hard Stone") || !config.isBlocked("ENCHANTED_HARD_STONE", "Enchanted Hard Stone"))
                    throw new AssertionError("Hard Stone is not reserved in planning");
                var confirm = item("Buy Order", "Price per unit: 0.1 coins", "Order: 71,680x Hard Stone", "Total price: 7,168 coins");
                confirm.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(
                        net.minecraft.nbt.CompoundTag.CODEC.parse(com.mojang.serialization.JsonOps.INSTANCE,
                                com.google.gson.JsonParser.parseString("{\"id\":\"HARD_STONE\"}")).getOrThrow()));
                if (!NpcFlipper.buyConfirmation(confirm)) throw new AssertionError("Recorded confirmation did not verify");
                confirm.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Price per unit: 0.2 coins"),
                        Component.literal("Order: 71,680x Hard Stone"), Component.literal("Total price: 14,336 coins"))));
                if (NpcFlipper.buyConfirmation(confirm)) throw new AssertionError("Wrong Buy Order price accepted");
            });
            checkDropAndStash(context);
            context.runOnClient(NpcFlipperGameTest::checkStashToReplacement);
            context.runOnClient(NpcFlipperGameTest::checkGemSack);
            checkDirectSearch(context);
            checkClaimShortcut(context);
            checkFlipRetry(context);
            checkHotkey(context);
            context.runOnClient(NpcFlipperGameTest::checkFlipPrice);
        }
        System.out.println("PASS NPC Flipping module, fixed order price, recorded fill, Bazaar exclusion, cap and AH priority");
        System.out.println("PASS NPC order wait uses chat or shared scan before idle fallback");
        System.out.println("PASS NPC handles a manually filled order and opens the stash after a returned stack");
        System.out.println("PASS NPC stash acknowledgement, single sack visit, replacement handoff and hotkey");
        System.out.println("PASS NPC ownership after pause and locked Windows ledger recovery");
        System.out.println("PASS gemstone product navigation, claimed-stack right click and flip retry");
        System.out.println("PASS Four NPC slots, embedded setting, three gemstone sack sales, combined daily budget");
        System.out.println("PASS NPC uses the best sell offer and persists the matching cancellation price");
    }

    private static ItemStack hardStoneOrder(String player, String filled) {
        var stack = item("BUY Hard Stone", "Order amount: 71,680x", filled, "Price per unit: 0.1 coins",
                "By: " + player, "You have 71,680 items to claim!");
        var tag = new net.minecraft.nbt.CompoundTag();
        tag.putString("id", "HARD_STONE");
        stack.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
        return stack;
    }

    private static void checkCoopFillOwnership(Minecraft mc, SimpleContainer menu, String player) {
        try {
            var chat = NpcFlipper.class.getDeclaredMethod("onChat", Minecraft.class, String.class);
            chat.setAccessible(true);
            var own = NpcFlipper.class.getDeclaredMethod("ownNpcOrders", Minecraft.class, List.class);
            own.setAccessible(true);
            var peridot = tagged(item("BUY \\uE051 Rough Peridot Gemstone", "Order amount: 71,680x",
                    "Filled: 71.7k/71.7k 100%!", "Price per unit: 2.6 coins",
                    "You have 71.7k items to claim!"), "ROUGH_PERIDOT_GEM");
            menu.setItem(14, peridot);
            chat.invoke(null, mc, "[Bazaar] Your Buy Order for 71,680x \\uE051 Rough Peridot Gemstone was filled!");
            var rows = ScreenUtil.scanAllOrders();
            var gem = rows.stream().filter(row -> row.slot == 14).findFirst().orElseThrow();
            if (gem.filled != 71680 || gem.claimable != 71680 || !((List<?>) own.invoke(null, mc, rows)).contains(gem))
                throw new AssertionError("Unique personal Coop fill was missed");
            menu.setItem(15, peridot.copy());
            rows = ScreenUtil.scanAllOrders();
            if (((List<?>) own.invoke(null, mc, rows)).stream()
                    .anyMatch(o -> ((ScreenUtil.GuiOrder)o).slot == 14 || ((ScreenUtil.GuiOrder)o).slot == 15))
                throw new AssertionError("Ambiguous Coop buys matched a personal fill");
            menu.setItem(15, item("BUY Iron Ingot", "Order amount: 24x", "Price per unit: 4.1 coins", "By: [VIP+] OtherPlayer"));
            var foreign = ScreenUtil.scanAllOrders().stream().filter(row -> row.slot == 15).findFirst().orElseThrow();
            if (!foreign.otherCoopMember || ScreenUtil.clickOrderSlotByIndex(15, "Iron Ingot", false, 1)
                    || !foreign.belongsToOtherPlayer(player))
                throw new AssertionError("Coop member's row could be modified");
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        } finally {
            menu.setItem(14, ItemStack.EMPTY);
            menu.setItem(15, ItemStack.EMPTY);
        }
    }

    private static void checkPausedNpcOwnership(Minecraft mc, SimpleContainer menu) {
        try {
            var enabled = npcField("enabled");
            boolean before = NpcFlipper.isEnabled();
            try {
                for (boolean running : List.of(true, false)) {
                    enabled.setBoolean(null, running);
                    for (String gem : List.of("Amethyst", "Peridot", "Sapphire")) {
                        for (String tier : List.of("Rough", "Flawed", "Fine")) {
                            String name = tier + " " + gem + " Gemstone";
                            String id = (tier + "_" + gem + "_GEM").toUpperCase(java.util.Locale.ROOT);
                            if (!NpcFlipper.isReservedItem(id) || !NpcFlipper.isReservedItem("§f\uE008 " + name))
                                throw new AssertionError("Gem escaped reservation: " + id);
                        }
                    }
                    menu.setItem(14, tagged(item("BUY \uE008 Rough Amethyst Gemstone", "Order amount: 71,680x",
                            "Filled: 71,680/71,680 100%!", "Price per unit: 1.6 coins"), "ROUGH_AMETHYST_GEM"));
                    menu.setItem(15, tagged(item("SELL Unknown label", "Offer amount: 2,048x", "Price per unit: 3.7 coins"), "ROUGH_AMETHYST_GEM"));
                    if (ScreenUtil.scanAllOrders().size() != 5 || ScreenUtil.scanOrders().size() != 1
                            || ScreenUtil.clickOrderSlotByIndex(14, "Amethyst", false, 0)
                            || ScreenUtil.clickOrderSlotByIndex(15, "Unknown label", true, 0)
                            || ScreenUtil.findOrderSlot("Amethyst", false) >= 0)
                        throw new AssertionError("Regular order scan or click accepted NPC goods");
                }
                if (NpcFlipper.isReservedItem("ROUGH_RUBY_GEM") || NpcFlipper.isReservedItem("Perfect Amethyst Gemstone"))
                    throw new AssertionError("Unrelated items blocked");
            } finally {
                enabled.setBoolean(null, before);
                menu.setItem(14, ItemStack.EMPTY);
                menu.setItem(15, ItemStack.EMPTY);
            }
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static void checkLockedLedger() {
        if (!System.getProperty("os.name").startsWith("Windows")) return;
        try {
            var id = UUID.randomUUID();
            var progress = NpcFlipProgress.load(id);
            var path = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir()
                    .resolve("CoflSky/npc-flipper").resolve(id + ".json");
            try (var lock = java.nio.channels.FileChannel.open(path, java.nio.file.StandardOpenOption.READ,
                    com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)) {
                var release = Thread.startVirtualThread(() -> {
                    try { Thread.sleep(35); lock.close(); }
                    catch (Exception e) { throw new AssertionError(e); }
                });
                progress.startFlip("ROUGH_AMETHYST_GEM", 71680);
                release.join();
            }
            var restored = NpcFlipProgress.load(id);
            if (!restored.productId().equals("ROUGH_AMETHYST_GEM") || restored.batch() != NpcFlipProgress.Batch.FLIP
                    || restored.refundQuantity() != 71680) throw new AssertionError("NPC batch lost after sharing violation");
        } catch (Exception e) { throw new AssertionError(e); }
    }

    private static void checkSharedOrderScan(net.minecraft.client.Minecraft mc, SimpleContainer menu,
                                             ContainerScreen screen, String player) {
        long now = System.currentTimeMillis();
        if (NpcFlipper.shouldOpenOrders(now, true, false, now + 300_000, false)
                || !NpcFlipper.shouldOpenOrders(now, true, true, now + 300_000, true)
                || !NpcFlipper.shouldOpenOrders(now, true, false, now, false)
                || NpcFlipper.shouldOpenOrders(now, true, false, now, true))
            throw new AssertionError("Wait, fill and safety-reconciliation timing");

        if (!NpcFlipper.isHardStoneFillNotice("[Bazaar] Your Buy Order for 71,680x Hard Stone was filled!")
                || NpcFlipper.isHardStoneFillNotice("[Bazaar] Your co-op Buy Order for 71,680x Hard Stone was filled!")
                || NpcFlipper.isHardStoneFillNotice("[Bazaar] Your Buy Order for 71,680x Coal was filled!")
                || !NpcFlipper.isHardStoneFillNotice("[Bazaar] Your Buy Order for 160x Hard Stone was filled!"))
            throw new AssertionError("Fill-notice routing");

        try {
            var waiting = npcField("waitingForOrders");
            var changed = npcField("orderChanged");
            var fallback = npcField("orderCheckAt");
            var count = npcField("lastOwnBuys");
            boolean previousEnabled = NpcFlipper.isEnabled();
            if (!previousEnabled) NpcFlipper.toggle();
            try {
                if (NpcFlipper.regularSlots(14) != 10 || !NpcFlipper.isReservedItem("Rough Peridot Gemstone"))
                    throw new AssertionError("Four NPC slots or gem ownership missing");
                waiting.setBoolean(null, true);
                changed.setBoolean(null, false);
                fallback.setLong(null, now);
                count.setInt(null, 1);
                menu.setItem(10, hardStoneOrder(player, "Filled: 70k/71.7k 97%!"));
                ScreenUtil.scanOrders();
                if (!changed.getBoolean(null) || fallback.getLong(null) <= now || mc.gui.screen() != screen)
                    throw new AssertionError("Only one of four products present: shared scan must request refill without using the GUI");
                changed.setBoolean(null, false);
                var manual = hardStoneOrder(player, "Filled: 160/160 (100%)");
                manual.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Order amount: 160x"),
                        Component.literal("Filled: 160/160 (100%)"), Component.literal("Price per unit: 0.2 coins"),
                        Component.literal("By: " + player), Component.literal("You have 160 items to claim!"))));
                menu.setItem(10, manual);
                ScreenUtil.scanOrders();
                if (!changed.getBoolean(null) || mc.gui.screen() != screen || NpcFlipper.ownsGui())
                    throw new AssertionError("Shared scan should wake the NPC without taking the Bazaar menu");
            } finally {
                if (!previousEnabled) NpcFlipper.toggle();
            }
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static void checkDropAndStash(ClientGameTestContext context) {
        var opened = new java.util.concurrent.atomic.AtomicBoolean();
        net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents.COMMAND.register(command -> {
            if (command.equals("viewstash material")) opened.set(true);
        });
        String hardStone = "stone[minecraft:custom_data={id:\"HARD_STONE\"}]";
        context.runOnClient(mc -> mc.getSingleplayerServer().execute(() -> {
            var server = mc.getSingleplayerServer();
            var source = server.createCommandSourceStack().withSuppressedOutput();
            server.getCommands().performPrefixedCommand(source, "item replace entity @p hotbar.0 with shears");
            for (int slot = 1; slot <= 4; slot++) {
                server.getCommands().performPrefixedCommand(source,
                        "item replace entity @p hotbar." + slot + " with " + hardStone + " 64");
            }
        }));
        context.waitFor(mc -> mc.player.getInventory().getItem(4).getCount() == 64
                && mc.player.getInventory().getItem(0).is(Items.SHEARS) && !ScreenUtil.inCombatOrDead(), 180);
        try {
            context.runOnClient(mc -> {
                try {
                    var trader = com.coflnet.flipper.trading.Trader.get();
                    var state = trader.getClass().getDeclaredField("state");
                    state.setAccessible(true);
                    state.set(trader, com.coflnet.flipper.trading.Trader.State.RUNNING);
                    NpcFlipper.toggle();
                    var lease = AutomationGate.tryAcquire(NpcFlipper.OWNER, false);
                    if (lease == null) throw new AssertionError("Could not start drop fixture");
                    npcField("lease").set(null, lease);
                    var progress = (NpcFlipProgress) npcField("progress").get(null);
                    progress.batch(NpcFlipProgress.Batch.CANCEL, NpcFlipper.ORDER_SIZE);
                    var begin = NpcFlipper.class.getDeclaredMethod("beginDrop", net.minecraft.client.Minecraft.class);
                    begin.setAccessible(true);
                    mc.player.setXRot(30);
                    begin.invoke(null, mc);
                } catch (ReflectiveOperationException | java.io.IOException error) {
                    throw new AssertionError(error);
                }
            });
            context.waitFor(mc -> {
                try { return npcField("step").get(null).toString().equals("PICKUP_SETTLE"); }
                catch (ReflectiveOperationException error) { throw new AssertionError(error); }
            }, 100);
            context.runOnClient(mc -> {
                if (!mc.player.getInventory().getItem(0).is(Items.SHEARS))
                    throw new AssertionError("Dropped an unrelated tool");
                for (int slot = 1; slot <= 4; slot++) {
                    if (!mc.player.getInventory().getItem(slot).isEmpty()) throw new AssertionError("Skipped a Hard Stone stack");
                }
                // Simulate a returned stack before the short pickup wait has elapsed.
                var returned = new ItemStack(Items.STONE, 64);
                var tag = new net.minecraft.nbt.CompoundTag();
                tag.putString("id", "HARD_STONE");
                returned.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
                mc.player.getInventory().setItem(1, returned);
            });
            context.waitFor(mc -> opened.get(), 100);
        } finally {
            context.runOnClient(mc -> {
                if (NpcFlipper.isEnabled()) NpcFlipper.toggle();
                try {
                    var trader = com.coflnet.flipper.trading.Trader.get();
                    var state = trader.getClass().getDeclaredField("state");
                    state.setAccessible(true);
                    state.set(trader, com.coflnet.flipper.trading.Trader.State.IDLE);
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
        }
    }

    private static void checkStashToReplacement(Minecraft mc) {
        try {
            var progress = (NpcFlipProgress) npcField("progress").get(null);
            var step = npcField("step");
            var ownedLease = AutomationGate.tryAcquire(NpcFlipper.OWNER, false);
            if (ownedLease == null) throw new AssertionError("Could not acquire NPC fixture lease");
            npcField("lease").set(null, ownedLease);
            var inventory = mc.player.getInventory();
            var previous = inventory.getItem(8);
            try {
                var menuItem = new ItemStack(Items.NETHER_STAR);
                var tag = new net.minecraft.nbt.CompoundTag();
                tag.putString("id", "SKYBLOCK_MENU");
                menuItem.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
                inventory.setItem(8, menuItem);
                var onChat = NpcFlipper.class.getDeclaredMethod("onChat", Minecraft.class, String.class);
                onChat.setAccessible(true);

                for (int i = 0; i < 4; i++) {
                    progress.batch(NpcFlipProgress.Batch.STASH, NpcFlipper.ORDER_SIZE);
                    progress.stashFinished(true);
                    if (progress.batch() != NpcFlipProgress.Batch.REFILL)
                        throw new AssertionError("Claimed a sack before the fifth transfer");
                    progress.batch(NpcFlipProgress.Batch.NONE, 0);
                }
                progress.batch(NpcFlipProgress.Batch.STASH, NpcFlipper.ORDER_SIZE);
                setNpcStep(step, "STASH_ACK");
                onChat.invoke(null, mc, "You have successfully transferred your items from this stash to your sacks!");
                if (progress.batch() != NpcFlipProgress.Batch.SELL || !step.get(null).toString().equals("SACKS_MENU"))
                    throw new AssertionError("Stash transfer did not go directly to the sack");

                progress.noteClaim();
                var openForSale = NpcFlipper.class.getDeclaredMethod("openForSaleOrClaim", Minecraft.class);
                openForSale.setAccessible(true);
                openForSale.invoke(null, mc);
                if (progress.batch() != NpcFlipProgress.Batch.REFILL || !AutomationGate.owns(ownedLease)
                        || !step.get(null).toString().equals("ORDERS"))
                    throw new AssertionError("Finished sale reopened the sack or released Bazaar before replacement");

                var menu = new SimpleContainer(27);
                menu.setItem(10, hardStoneOrder(mc.player.getGameProfile().name(), "Filled: 71.7k/71.7k 100%!"));
                menu.setItem(22, item("Close"));
                mc.gui.setScreen(new ContainerScreen(new ChestMenu(MenuType.GENERIC_9x3, 5, inventory, menu, 3),
                        inventory, Component.literal("Co-op Bazaar Orders")));
                var scan = NpcFlipper.class.getDeclaredMethod("scanOrders", Minecraft.class);
                scan.setAccessible(true);
                scan.invoke(null, mc);
                if (!step.get(null).toString().equals("PRODUCT") || progress.replacementTarget() != 2
                        || !AutomationGate.owns(ownedLease))
                    throw new AssertionError("Another filled order took priority over the single replacement");

                if (!progress.productId().equals("ROUGH_AMETHYST_GEM")) throw new AssertionError("Duplicate Hard Stone replacement");
                setNpcStep(step, "BUY_ACK");
                onChat.invoke(null, mc, "[Bazaar] Buy Order Setup! 71,680x Rough Amethyst Gemstone for 7,168 coins.");
                progress.select("HARD_STONE");
                if (progress.batch() != NpcFlipProgress.Batch.NONE || NpcFlipper.ownsGui()
                        || !npcField("waitingForOrders").getBoolean(null) || !npcField("orderChanged").getBoolean(null))
                    throw new AssertionError("Confirmed replacement did not release Bazaar while preserving the other fill");
            } finally {
                inventory.setItem(8, previous);
                var finish = NpcFlipper.class.getDeclaredMethod("finish", Minecraft.class, String.class, long.class);
                finish.setAccessible(true);
                finish.invoke(null, mc, "Test", 0L);
            }
        } catch (ReflectiveOperationException | java.io.IOException error) {
            throw new AssertionError(error);
        }
    }

    private static void checkFlipPrice(Minecraft mc) {
        long now = System.currentTimeMillis();
        var market = new MarketData();
        market.lastUpdated = now;
        var hardStone = new MarketData.Product();
        hardStone.bestAsk = 0.7;
        hardStone.bestBid = 0.1;
        market.products.put("HARD_STONE", hardStone);
        double quote = NpcFlipper.bestSellOffer(market, now);
        if (quote != 0.7 || NpcFlipper.bestSellOffer(market, now + 60_000) != 0)
            throw new AssertionError("Flip price did not use a fresh best sell offer");

        var ledgerId = UUID.randomUUID();
        try {
            var ledger = NpcFlipProgress.load(ledgerId);
            ledger.batch(NpcFlipProgress.Batch.FLIP, 160);
            if (!NpcFlipProgress.load(ledgerId).matchesFlipOffer(1, 160))
                throw new AssertionError("Legacy pending 1-coin listing became unrecognizable");

            var progress = (NpcFlipProgress) npcField("progress").get(null);
            var step = npcField("step");
            var ownedLease = AutomationGate.tryAcquire(NpcFlipper.OWNER, false);
            if (ownedLease == null) throw new AssertionError("Could not acquire price fixture lease");
            npcField("lease").set(null, ownedLease);
            try {
                progress.startFlip("HARD_STONE", 160);
                if (progress.matchesFlipOffer(1, 160))
                    throw new AssertionError("An unsubmitted flip matched an existing 1-coin listing");

                var menu = new SimpleContainer(27);
                menu.setItem(14, item("Flip Order"));
                var inventory = mc.player.getInventory();
                mc.gui.setScreen(new ContainerScreen(new ChestMenu(MenuType.GENERIC_9x3, 5, inventory, menu, 3),
                        inventory, Component.literal("Order Options")));
                setNpcStep(step, "FLIP_OPTIONS");
                npcField("flipQuote").set(null, CompletableFuture.completedFuture(quote));
                var advance = NpcFlipper.class.getDeclaredMethod("advance", Minecraft.class, long.class);
                advance.setAccessible(true);
                advance.invoke(null, mc, now);
                var persisted = NpcFlipProgress.load(mc.player.getUUID());
                if (!step.get(null).toString().equals("FLIP_ACK") || !"0.7".equals(SignInput.pendingText)
                        || !persisted.matchesFlipOffer(0.7, 160) || persisted.matchesFlipOffer(1, 160)
                        || persisted.matchesFlipOffer(0.7, 161))
                    throw new AssertionError("Sign and recovery did not use the same exact price and amount");
                var receipt = NpcFlipper.class.getDeclaredMethod("recordFlipReceipt", String.class);
                receipt.setAccessible(true);
                if ((Boolean)receipt.invoke(null, "[Bazaar] Order Flipped! 120x Coal for 12 coins of total expected profit.")
                        || !(Boolean)receipt.invoke(null, "[Bazaar] Order Flipped! 120x Hard Stone for 12 coins of total expected profit.")
                        || !NpcFlipProgress.load(mc.player.getUUID()).matchesFlipOffer(0.7, 120))
                    throw new AssertionError("Partially claimed buy order did not retain the confirmed residual quantity");
            } finally {
                progress.batch(NpcFlipProgress.Batch.NONE, 0);
                var finish = NpcFlipper.class.getDeclaredMethod("finish", Minecraft.class, String.class, long.class);
                finish.setAccessible(true);
                finish.invoke(null, mc, "Test", 0L);
            }
        } catch (ReflectiveOperationException | java.io.IOException error) {
            throw new AssertionError(error);
        }
    }

    private static void setNpcStep(java.lang.reflect.Field field, String name) throws ReflectiveOperationException {
        for (Object value : field.getType().getEnumConstants()) {
            if (value.toString().equals(name)) {
                field.set(null, value);
                return;
            }
        }
        throw new AssertionError("NPC step unavailable: " + name);
    }

    private static void checkDirectSearch(ClientGameTestContext context) {
        var received = new java.util.concurrent.atomic.AtomicBoolean();
        net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents.COMMAND.register(command -> {
            if (command.equals("bazaar Stonk of Stonks")) received.set(true);
        });
        context.runOnClient(mc -> mc.gui.setScreen(null));
        var result = CompletableFuture.supplyAsync(() -> {
            try {
                var trader = com.coflnet.flipper.trading.Trader.get();
                var search = trader.getClass().getDeclaredMethod("searchProductOnce", String.class, String.class);
                search.setAccessible(true);
                return (Boolean) search.invoke(trader, "Stonk of Stonks", null);
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        });
        context.waitFor(mc -> received.get(), 150);
        context.runOnClient(mc -> {
            var menu = new SimpleContainer(27);
            menu.setItem(13, item("Stonk of Stonks"));
            menu.setItem(10, item("Create Buy Order"));
            mc.gui.setScreen(new ContainerScreen(new ChestMenu(MenuType.GENERIC_9x3, 5, mc.player.getInventory(), menu, 3),
                    mc.player.getInventory(), Component.literal("Bazaar ➜ Stonk of Stonks")));
        });
        context.waitFor(mc -> result.isDone(), 160);
        if (!result.join()) throw new AssertionError("Direct Bazaar search did not verify the returned product");
        context.runOnClient(mc -> mc.gui.setScreen(null));
    }

    private static void checkClaimShortcut(ClientGameTestContext context) {
        var trade = new com.coflnet.flipper.trading.Trade();
        trade.displayName = "Coal";
        trade.productId = "COAL";
        var market = new MarketData();
        market.products.put("COAL", new MarketData.Product());
        context.runOnClient(mc -> {
            var inv = mc.player.getInventory();
            var items = new SimpleContainer(27);
            items.setItem(10, tagged(item("BUY Coal"), "COAL"));
            var menu = new ChestMenu(MenuType.GENERIC_9x3, 13, inv, items, 3);
            var original = inv.getItem(7);
            var previousMenu = mc.player.containerMenu;
            try {
                mc.gui.setScreen(new ContainerScreen(menu, inv, Component.literal("Co-op Bazaar Orders")));
                mc.player.containerMenu = menu;
                inv.setItem(7, ItemStack.EMPTY);
                var trader = com.coflnet.flipper.trading.Trader.get();
                var click = trader.getClass().getDeclaredMethod("rightClickInventoryProduct", trade.getClass(), MarketData.class);
                click.setAccessible(true);
                if ((Boolean) click.invoke(trader, trade, market)) throw new AssertionError("Clicked a menu row as inventory");
                var coal = tagged(item("Coal"), "COAL");
                coal.setCount(8);
                inv.setItem(7, coal);
                if (!(Boolean) click.invoke(trader, trade, market) || menu.getCarried().getCount() != 4
                        || inv.getItem(7).getCount() != 4) throw new AssertionError("Expected right click on the claimed inventory stack");
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            finally {
                menu.setCarried(ItemStack.EMPTY);
                mc.player.containerMenu = previousMenu;
                inv.setItem(7, original);
                mc.gui.setScreen(null);
            }
        });
    }

    private static void checkFlipRetry(ClientGameTestContext context) {
        var target = new ScreenUtil.GuiOrder();
        target.itemName = "Coal";
        target.amount = 2;
        context.runOnClient(mc -> {
            var menu = new SimpleContainer(27);
            menu.setItem(14, item("Flip Order"));
            mc.gui.setScreen(new ContainerScreen(new ChestMenu(MenuType.GENERIC_9x3, 7, mc.player.getInventory(), menu, 3),
                    mc.player.getInventory(), Component.literal("Order Options")));
            SignInput.clear();
        });
        var result = CompletableFuture.supplyAsync(() -> {
            try {
                var trader = com.coflnet.flipper.trading.Trader.get();
                var submit = trader.getClass().getDeclaredMethod("submitFlip", ScreenUtil.GuiOrder.class, double.class);
                submit.setAccessible(true);
                return (Boolean) submit.invoke(trader, target, 4.5);
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        });
        context.waitFor(mc -> "4.5".equals(SignInput.pendingText), 60);
        long first = SignInput.pendingAt;
        context.waitFor(mc -> SignInput.pendingAt > first, 60);
        context.runOnClient(mc -> SignInput.takeIfFresh(3000));
        context.waitTicks(16);
        if (SignInput.pendingText != null) throw new AssertionError("Retried a submitted flip");
        context.runOnClient(mc -> net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents.GAME.invoker()
                .onReceiveGameMessage(Component.literal("[Bazaar] Order Flipped! 2x Coal for 3 coins of total expected profit."), false));
        context.waitFor(mc -> result.isDone(), 100);
        if (!result.join()) throw new AssertionError("Missed the matching flip receipt");
        context.runOnClient(mc -> mc.gui.setScreen(null));
    }

    private static void checkBazaarAccounting() {
        try {
            var limit = com.coflnet.flipper.trading.BazaarDailyLimit.class;
            var receive = limit.getDeclaredMethod("onEvent", com.coflnet.flipper.trading.BazaarChatEvent.class);
            receive.setAccessible(true);
            long start = com.coflnet.flipper.trading.BazaarDailyLimit.remaining();
            for (String line : List.of("[Bazaar] Buy Order Setup! 10x Coal for 20 coins.",
                    "[Bazaar] Sell Offer Setup! 2x Coal for 10 coins.")) {
                receive.invoke(null, com.coflnet.flipper.trading.BazaarChatEvent.parse(line));
            }
            receive.invoke(null, com.coflnet.flipper.trading.BazaarChatEvent.parse("[Bazaar] Sold 1x Coal for 4.2 coins!"));
            receive.invoke(null, com.coflnet.flipper.trading.BazaarChatEvent.parse("[Bazaar] Bought 1x Coal for 5.8 coins!"));
            receive.invoke(null, com.coflnet.flipper.trading.BazaarChatEvent.parse(
                    "[Bazaar] Order Flipped! 10x Coal for 20 coins of total expected profit."));
            receive.invoke(null, com.coflnet.flipper.trading.BazaarChatEvent.parse(
                    "[Bazaar] Your Buy Order for 10x Coal was filled!"));
            receive.invoke(null, com.coflnet.flipper.trading.BazaarChatEvent.parse(
                    "[Bazaar] Cancelled! Refunded 10x Coal from cancelling Sell Offer!"));
            if (start - com.coflnet.flipper.trading.BazaarDailyLimit.remaining() != 40
                    || com.coflnet.flipper.trading.BazaarDailyLimit.LIMIT_COINS != 15_000_000_000L)
                throw new AssertionError("Combined daily budget did not count each new setup and instant trade exactly once");
            if (com.coflnet.flipper.trading.BazaarChatEvent.parse(
                    "You reached the daily limit of coins you may create orders for on the Bazaar!").type
                    != com.coflnet.flipper.trading.BazaarChatEvent.Type.DAILY_BUY_LIMIT)
                throw new AssertionError("Missing server limit signal");
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static void checkGemSack(Minecraft mc) {
        try {
            var progress = (NpcFlipProgress) npcField("progress").get(null);
            var inventory = mc.player.getInventory();
            var step = npcField("step");
            var advance = NpcFlipper.class.getDeclaredMethod("advance", Minecraft.class, long.class);
            advance.setAccessible(true);
            var onChat = NpcFlipper.class.getDeclaredMethod("onChat", Minecraft.class, String.class);
            onChat.setAccessible(true);
            var lease = AutomationGate.tryAcquire(NpcFlipper.OWNER, false);
            if (lease == null) throw new AssertionError("Missing gem test lease");
            npcField("lease").set(null, lease);
            try {
                for (String gem : List.of("AMETHYST","PERIDOT","SAPPHIRE")) {
                    int price = gem.equals("PERIDOT") ? 6 : 4;
                    String raw = "ROUGH_" + gem + "_GEM";
                    progress.select(raw);
                    progress.batch(NpcFlipProgress.Batch.SELL, 2048);
                    String name = gem.charAt(0) + gem.substring(1).toLowerCase(java.util.Locale.ROOT);
                    var menu = new SimpleContainer(27);
                    menu.setItem(13, tagged(item("\uE008 Rough " + name + " Gemstone"), raw));
                    menu.setItem(15, tagged(item("Create Buy Order"), "MENU_MAP"));
                    mc.gui.setScreen(new ContainerScreen(new ChestMenu(MenuType.GENERIC_9x3, 5, inventory, menu, 3),
                            inventory, Component.literal("Mining ➜ Rough " + name)));
                    setNpcStep(step, "PRODUCT");
                    advance.invoke(null, mc, System.currentTimeMillis());
                    if (!step.get(null).toString().equals("AMOUNT")) throw new AssertionError("Gem product preview did not open amount");
                    menu = new SimpleContainer(27);
                    menu.setItem(10, tagged(item("Same as Top Order", "Unit price: 2.4 coins"), raw));
                    mc.gui.setScreen(new ContainerScreen(new ChestMenu(MenuType.GENERIC_9x3, 5, inventory, menu, 3),
                            inventory, Component.literal("How much do you want to pay?")));
                    setNpcStep(step, "PRICE");
                    advance.invoke(null, mc, System.currentTimeMillis());
                    if (!step.get(null).toString().equals("CONFIRM_BUY")
                            || !NpcFlipper.buyConfirmation(tagged(item("Buy Order", "Price per unit: 2.4 coins",
                            "Order: 71,680x \uE008 Rough " + name + " Gemstone", "Total price: 172,032 coins"), raw)))
                        throw new AssertionError("Matching top order for " + name);
                    menu = new SimpleContainer(27);
                    var gemButton = tagged(item(name + " Gemstones", "Rough: 48 (48)", "Flawed: 25 (2,000)", "Stored: 2,048/512k"), raw);
                    menu.setItem(14, gemButton);
                    mc.gui.setScreen(new ContainerScreen(new ChestMenu(MenuType.GENERIC_9x3, 5, inventory, menu, 3),
                            inventory, Component.literal("Gemstones Sack")));
                    setNpcStep(step, "MINING_SACK");
                    advance.invoke(null, mc, System.currentTimeMillis());
                    if (!step.get(null).toString().equals("CLAIM_ACK")) throw new AssertionError("Gemstone sack pickup");
                    var trades = new SimpleContainer(27);
                    mc.gui.setScreen(new ContainerScreen(new ChestMenu(MenuType.GENERIC_9x3, 5, inventory, trades, 3),
                            inventory, Component.literal("Trades")));
                    long before = progress.sold();
                    for (String tier : List.of("Flawed", "Rough")) {
                        int count = tier.equals("Rough") ? 48 : 25;
                        int amount = count * price * (tier.equals("Rough") ? 1 : 80);
                        String label = "\uE008 " + tier + " " + name + " Gemstone";
                        var stack = tagged(item(label), tier.toUpperCase(java.util.Locale.ROOT) + "_" + gem + "_GEM");
                        stack.setCount(count);
                        inventory.setItem(7,stack);
                        setNpcStep(step,"TRADES");
                        advance.invoke(null, mc, System.currentTimeMillis());
                        if (!step.get(null).toString().equals("SALE_ACK")) throw new AssertionError("Gem sale");
                        onChat.invoke(null, mc, "You sold " + label + " x" + count + " for " + amount + " Coins!");
                        inventory.setItem(7,ItemStack.EMPTY);
                        if (!step.get(null).toString().equals("TRADES")) throw new AssertionError("Gem receipt");
                    }
                    if (progress.refundQuantity() != 0 || progress.sold()-before != 2048L*price) throw new AssertionError("Gem accounting");
                    progress.batch(NpcFlipProgress.Batch.NONE, 0);
                }
            } finally {
                progress.select("HARD_STONE");
                var finish = NpcFlipper.class.getDeclaredMethod("finish", Minecraft.class, String.class, long.class);
                finish.setAccessible(true);
                finish.invoke(null, mc, "Test", 0L);
            }
        } catch (ReflectiveOperationException | java.io.IOException e) { throw new AssertionError(e); }
    }

    private static ItemStack tagged(ItemStack item, String id) {
        var tag = new net.minecraft.nbt.CompoundTag();
        tag.putString("id", id);
        item.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
        return item;
    }

    private static void checkHotkey(ClientGameTestContext context) {
        var key = NpcFlipper.toggleKey();
        var binding = InputConstants.getKey(key.saveString());
        var testKey = InputConstants.getKey("key.keyboard.f12");
        var fps = new FpsHud();
        var coordinates = new CoordinatesHud();
        context.setScreen(() -> new ClickGuiScreen(fps, VoicechatClient.openGuiKey(), coordinates,
                new ArraylistHud(fps, coordinates)));
        try {
            context.runOnClient(mc -> {
                if (mc.gui.screen().children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .noneMatch(button -> button.getMessage().getString().startsWith("NPC Flipper: ")))
                    throw new AssertionError("NPC hotkey missing from KEYS");
                mc.gui.setScreen(null);
                key.setKey(testKey);
                KeyMapping.resetMapping();
                KeyMapping.click(testKey);
            });
            context.waitFor(mc -> NpcFlipper.isEnabled(), 20);
            context.runOnClient(mc -> KeyMapping.click(testKey));
            context.waitFor(mc -> !NpcFlipper.isEnabled(), 20);
        } finally {
            context.runOnClient(mc -> {
                key.setKey(binding);
                KeyMapping.resetMapping();
            });
        }
    }

    private static java.lang.reflect.Field npcField(String name) throws ReflectiveOperationException {
        var field = NpcFlipper.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static ItemStack item(String name, String... lines) {
        ItemStack stack = new ItemStack(Items.STONE);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        stack.set(DataComponents.LORE, new ItemLore(Arrays.stream(lines).map(Component::literal).map(c -> (Component)c).toList()));
        return stack;
    }

    private static void checkDailyLedger() {
        var before = NpcFlipProgress.tradingDay(LocalDateTime.of(2026, 12, 1, 1, 59));
        var after = NpcFlipProgress.tradingDay(LocalDateTime.of(2026, 12, 1, 2, 0));
        if (!before.equals(LocalDate.of(2026, 11, 30)) || !after.equals(LocalDate.of(2026, 12, 1)))
            throw new AssertionError("02:00 reset");
        if (NpcFlipProgress.saleCoins("You sold Enchanted Hard Stone x58 for 33,408 Coins!") != 33_408
                || NpcFlipProgress.saleCoins("[Bazaar] Sell Offer Setup! 71,680x Hard Stone") != 0)
            throw new AssertionError("Merchant confirmation parsing");
        try {
            var id = UUID.randomUUID();
            var progress = NpcFlipProgress.load(id);
            progress.saleConfirmed(199_963_137, false);
            progress.saleSent();
            progress = NpcFlipProgress.load(id);
            if (!progress.saleUnconfirmed() || progress.canSell(64) || !progress.canSell(63))
                throw new AssertionError("Cross-cap stack or persisted acknowledgement");
            progress.saleConfirmed(36_288, true);
            if (!progress.atLimit() || progress.saleUnconfirmed()) throw new AssertionError("Cap was not reached");
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
    }

    private static void checkPriority() {
        var npc = AutomationGate.tryAcquire(NpcFlipper.OWNER, false);
        if (npc == null || AhFlipperMod.isBusy()) throw new AssertionError("NPC blocks AH queue");
        var ah = AutomationGate.tryAcquire("buy-current", false);
        try {
            AutomationGate.release(npc);
            if (ah == null || AutomationGate.owns(npc) || !AutomationGate.owns(ah)
                    || AutomationGate.tryAcquire(NpcFlipper.OWNER, false) != null)
                throw new AssertionError("AH failed to take or retain priority");
        } finally {
            AutomationGate.release(ah);
            AutomationGate.release(npc);
        }
    }

    private static void checkModule() {
        try {
            var modules = Class.forName("pingplus.voicechat.client.gui.SkyblockModules");
            var field = modules.getDeclaredField("MODULES");
            field.setAccessible(true);
            var ids = new java.util.ArrayList<String>();
            for (var module : (List<?>) field.get(null)) {
                var id = module.getClass().getDeclaredMethod("id");
                id.setAccessible(true);
                ids.add((String) id.invoke(module));
                if ("bazaar".equals(id.invoke(module))) {
                    var groups = module.getClass().getDeclaredMethod("groups");
                    groups.setAccessible(true);
                    if (!groups.invoke(module).toString().contains("Toggle[name=NPC Flipping")) throw new AssertionError("Missing embedded NPC toggle");
                }
            }
            if (ids.contains("npc_flipper") || !ids.contains("bazaar"))
                throw new AssertionError("Trading modules are out of order");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
