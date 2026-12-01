package com.coflnet.ahflipper;

import com.coflnet.flipper.FlipperConfig;
import com.coflnet.flipper.trading.ScreenUtil;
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

public final class NpcFlipperGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            context.waitFor(mc -> mc.player != null && mc.player.onGround());
            context.waitTicks(2);
            context.runOnClient(mc -> {
                checkDailyLedger();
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
                    if (all.size() != 3 || all.getFirst().amount != NpcFlipper.ORDER_SIZE)
                        throw new AssertionError("Recorded order layout did not parse");
                    var ordinary = ScreenUtil.scanOrders();
                    if (ordinary.size() != 1 || !ordinary.getFirst().itemName.equals("Coal")
                            || ScreenUtil.findOrderSlot("Hard Stone", false) != -1)
                        throw new AssertionError("Ordinary Bazaar reached reserved item");
                    checkSharedOrderScan(mc, menu, screen, player);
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
            checkHotkey(context);
        }
        System.out.println("PASS NPC Flipping module, fixed order price, recorded fill, Bazaar exclusion, cap and AH priority");
        System.out.println("PASS NPC order wait uses chat or shared scan before idle fallback");
        System.out.println("PASS NPC handles a manually filled order and opens the stash after a returned stack");
        System.out.println("PASS NPC stash acknowledgement, single sack visit, replacement handoff and hotkey");
    }

    private static ItemStack hardStoneOrder(String player, String filled) {
        var stack = item("BUY Hard Stone", "Order amount: 71,680x", filled, "Price per unit: 0.1 coins",
                "By: " + player, "You have 71,680 items to claim!");
        var tag = new net.minecraft.nbt.CompoundTag();
        tag.putString("id", "HARD_STONE");
        stack.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
        return stack;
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
                waiting.setBoolean(null, true);
                changed.setBoolean(null, false);
                fallback.setLong(null, now);
                count.setInt(null, 1);
                menu.setItem(10, hardStoneOrder(player, "Filled: 70k/71.7k 97%!"));
                ScreenUtil.scanOrders();
                if (changed.getBoolean(null) || fallback.getLong(null) <= now || mc.gui.screen() != screen)
                    throw new AssertionError("Partial shared order should extend the idle wait without using the GUI");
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
            context.runOnClient(mc -> { if (NpcFlipper.isEnabled()) NpcFlipper.toggle(); });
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

                setNpcStep(step, "BUY_ACK");
                onChat.invoke(null, mc, "[Bazaar] Buy Order Setup! 71,680x Hard Stone for 7,168 coins.");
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

    private static void setNpcStep(java.lang.reflect.Field field, String name) throws ReflectiveOperationException {
        for (Object value : field.getType().getEnumConstants()) {
            if (value.toString().equals(name)) {
                field.set(null, value);
                return;
            }
        }
        throw new AssertionError("NPC step unavailable: " + name);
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
            }
            if (!ids.contains("npc_flipper") || ids.indexOf("npc_flipper") + 1 != ids.indexOf("bazaar"))
                throw new AssertionError("Trading modules are out of order");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
