package com.coflnet.mining.bot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import com.coflnet.pathing.PathEngine;
import pingplus.voicechat.client.FollowFeature;

public final class ForgeExitGameTest {
    public static void check(ClientGameTestContext context) {
        var start = new Vec3(0.5, 149, -68.5);
        var end = new Vec3(-8.5, 149, -39.5);
        context.runOnClient(mc -> {
            var server = mc.getSingleplayerServer();
            server.execute(() -> {
                var commands = server.getCommands();
                var source = server.createCommandSourceStack().withSuppressedOutput();
                for (String command : new String[]{
                        "forceload add -16 -80 16 -32",
                        "fill -16 146 -72 6 146 -37 stone",
                        "fill -16 147 -72 6 147 -37 lava",
                        "fill -12 148 -71 3 148 -66 stone",
                        "fill -13 148 -66 -5 148 -61 stone",
                        "fill -13 148 -61 -9 148 -47 stone",
                        "fill -12 148 -47 -7 148 -38 stone",
                        "fill -13 149 -59 -9 149 -57 smooth_stone_slab[type=bottom]",
                        "fill -13 149 -52 -9 149 -52 stone_brick_stairs[facing=south]",
                        "fill -13 149 -51 -9 149 -51 stone",
                        "fill -13 149 -50 -9 149 -50 stone_brick_stairs[facing=north]",
                        "fill -12 149 -43 -7 149 -41 smooth_stone_slab[type=bottom]",
                        "tp @p 0.5 149 -68.5 0 0"}) {
                    commands.performPrefixedCommand(source, command);
                }
            });
        });
        context.waitFor(mc -> mc.player.onGround() && mc.player.position().distanceTo(start) < 0.1, 160);
        context.runOnClient(mc -> {
            var player = mc.player;
            var velocity = player.getDeltaMovement();
            var pos = player.position();
            baritone.pathing.movement.RouteSafety.mineRoute = mc.level;
            try {
                player.setPos(-0.5, 149, -65.35);
                player.setDeltaMovement(0, 0, 0.3);
                if (!baritone.pathing.movement.RouteSafety.brakingAtLava(player))
                    throw new AssertionError("Moving off the deck toward lava did not brake");
                player.setDeltaMovement(0, 0, -0.3);
                if (baritone.pathing.movement.RouteSafety.brakingAtLava(player))
                    throw new AssertionError("Brake active while moving back onto safe deck");
            } finally {
                player.setPos(pos);
                player.setDeltaMovement(velocity);
                baritone.pathing.movement.RouteSafety.mineRoute = null;
            }
        });
        var walker = new RouteWalker();
        context.runOnClient(mc -> walker.start(end, 1, false));
        try {
            context.waitFor(mc -> {
                if (mc.player.isInLava() || mc.player.getY() < 148.5) throw new AssertionError("Left forge deck");
                var result = walker.tick(mc);
                if (result == RouteWalker.Result.FAILED) throw new AssertionError(walker.status());
                return result == RouteWalker.Result.ARRIVED;
            }, 440);
            var slab = new BlockPos(-9, 149, -42);
            context.runOnClient(mc -> FollowFeature.walkCommissionTo(slab, 0, false));
            context.waitFor(mc -> FollowFeature.walkResult() == PathEngine.Result.ARRIVED
                    && mc.player.blockPosition().equals(slab) && Math.abs(mc.player.getY() - 149.5) < 0.01, 180);
        } finally {
            context.runOnClient(mc -> walker.stop());
        }
        checkTitaniumDrop(context);
        checkCombat(context);
        System.out.println("PASS Forge west walkway, slab ascent/descent and exact slab goal");
    }
    private static void checkCombat(ClientGameTestContext context) {
        context.runOnClient(mc -> {
            var server = mc.getSingleplayerServer();
            server.execute(() -> {
                var source = server.createCommandSourceStack().withSuppressedOutput();
                for (String command : new String[]{"tp @p 4.5 151 -69.5 -90 19",
                        "item replace entity @p hotbar.8 with diamond_sword",
                        "summon cow 6.5 151 -69.5 {NoAI:1b}"})
                    server.getCommands().performPrefixedCommand(source, command);
            });
        });
        context.waitFor(mc -> mc.player.getInventory().getItem(8).is(net.minecraft.world.item.Items.DIAMOND_SWORD)
                && mc.player.position().distanceTo(new Vec3(4.5, 151, -69.5)) < 0.05
                && !mc.level.getEntitiesOfClass(net.minecraft.world.entity.animal.cow.Cow.class,
                    mc.player.getBoundingBox().inflate(3)).isEmpty(), 80);
        var mob = context.computeOnClient(mc -> mc.level.getEntitiesOfClass(net.minecraft.world.entity.animal.cow.Cow.class,
                mc.player.getBoundingBox().inflate(3)).getFirst());
        try {
            context.runOnClient(mc -> {
                mc.player.getInventory().setSelectedSlot(0);
                pingplus.voicechat.client.KillAuraFeature.setForcedTarget(e -> e == mob, 4, 4);
                pingplus.voicechat.client.KillAuraFeature.tick(mc);
                if (mc.player.getInventory().getSelectedSlot() != 8
                        || pingplus.voicechat.client.KillAuraFeature.lastAttackId() == mob.getId())
                    throw new AssertionError("Combat did not equip the sword before attacking");
            });
            context.waitFor(mc -> {
                pingplus.voicechat.client.KillAuraFeature.setForcedTarget(e -> e == mob, 4, 4);
                pingplus.voicechat.client.KillAuraFeature.tick(mc);
                return pingplus.voicechat.client.KillAuraFeature.lastAttackId() == mob.getId()
                        && (mob.getHealth() < mob.getMaxHealth() || !mob.isAlive());
            }, 80);
        } finally {
            context.runOnClient(mc -> pingplus.voicechat.client.KillAuraFeature.setForcedTarget(null));
        }
        System.out.println("PASS Combat selected sword before attack and integrated server applied damage");
    }

    public static void checkTitaniumRule(ClientGameTestContext context) {
        var ore = new BlockPos(41, 201, 0);
        var other = ore.south();
        context.runOnClient(mc -> {
            var server = mc.getSingleplayerServer();
            server.execute(() -> {
                var source = server.createCommandSourceStack().withSuppressedOutput();
                for (String cmd : new String[]{"fill 35 200 -4 55 200 4 stone", "setblock 41 201 0 polished_diorite",
                        "setblock 41 201 1 prismarine", "attribute @p minecraft:movement_speed base set 0",
                        "tp @p 39.5 201 0.5 -90 25", "gamemode survival @p"})
                    server.getCommands().performPrefixedCommand(source, cmd);
            });
        });
        context.waitFor(mc -> mc.player.onGround() && mc.player.blockPosition().equals(ore.west(2))
                && mc.level.getBlockState(ore).is(net.minecraft.world.level.block.Blocks.POLISHED_DIORITE), 100);
        var miner = new DwarvenMiner();
        try {
            context.runOnClient(mc -> {
                var titanium = com.coflnet.mining.MiningBlock.TITANIUM;
                miner.start(b -> b == titanium || b.isMithril(), b -> b == titanium);
                miner.tick(mc);
                if (!miner.status().endsWith("Titanium")) throw new AssertionError("Pre-existing titanium deferred");
                miner.stop();
                mc.level.setBlock(ore, net.minecraft.world.level.block.Blocks.PRISMARINE.defaultBlockState(), 3);
                mc.level.setBlock(other, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                miner.start(b -> b == titanium || b.isMithril(), b -> b == titanium);
                miner.tick(mc);
                mineAndReplace(mc, miner, ore, net.minecraft.world.level.block.Blocks.POLISHED_DIORITE);
                if (miner.broken() != 1) throw new AssertionError("Mithril-to-titanium replacement missed");
                mc.level.setBlock(other, net.minecraft.world.level.block.Blocks.PRISMARINE.defaultBlockState(), 3);
            });
            context.waitFor(mc -> { miner.tick(mc); return miner.breaking(); }, 80);
            context.runOnClient(mc -> {
                if (!miner.status().endsWith("Mithril")) throw new AssertionError("Expected reachable mithril after conversion, got " + miner.status() + " at " + mc.player.position());
                mineAndReplace(mc, miner, other, net.minecraft.world.level.block.Blocks.BEDROCK);
                if (miner.broken() != 2) throw new AssertionError("Second break missed");
            });
            context.waitFor(mc -> { miner.tick(mc); return miner.breaking(); }, 80);
            context.runOnClient(mc -> {
                if (!miner.status().endsWith("Titanium")) throw new AssertionError("Titanium remained deferred");
            });
        } finally { context.runOnClient(mc -> miner.stop()); }
        System.out.println("PASS Existing titanium immediately, converted titanium after one different block");
    }

    private static void mineAndReplace(net.minecraft.client.Minecraft mc, DwarvenMiner miner, BlockPos at,
                                        net.minecraft.world.level.block.Block replacement) {
        Vec3 point = Vec3.atCenterOf(at).add(-0.49, 0, 0);
        var d = point.subtract(mc.player.getEyePosition());
        mc.player.setYRot((float) Math.toDegrees(Math.atan2(-d.x, d.z)));
        mc.player.setXRot((float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z))));
        mc.hitResult = new net.minecraft.world.phys.BlockHitResult(point, net.minecraft.core.Direction.WEST, at, false);
        miner.tick(mc);
        miner.tick(mc);
        mc.level.setBlock(at, replacement.defaultBlockState(), 3);
        miner.tick(mc);
    }

    private static void checkTitaniumDrop(ClientGameTestContext context) {
        var start = new Vec3(0.5, 155, -68.5);
        var ore = new BlockPos(10, 151, -69);
        context.runOnClient(mc -> {
            var server = mc.getSingleplayerServer();
            server.execute(() -> {
                var source = server.createCommandSourceStack().withSuppressedOutput();
                for (var cmd : new String[]{"fill -2 154 -71 2 154 -66 stone",
                        "fill 3 150 -73 14 150 -65 stone", "setblock 10 151 -69 polished_diorite",
                        "tp @p 0.5 155 -68.5 -90 0"}) server.getCommands().performPrefixedCommand(source, cmd);
            });
        });
        context.waitFor(mc -> mc.player.onGround() && mc.player.position().distanceTo(start) < 0.05
                && mc.level.getBlockState(ore).is(net.minecraft.world.level.block.Blocks.POLISHED_DIORITE), 100);
        context.runOnClient(mc -> {
            var cell = new BlockPos(-2, 155, -68);
            var gate = net.minecraft.world.level.block.Blocks.SPRUCE_FENCE_GATE.defaultBlockState();
            mc.level.setBlock(cell.west().below(2), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 3);
            for (boolean open : new boolean[]{false, true}) {
                mc.level.setBlock(cell, gate.setValue(net.minecraft.world.level.block.FenceGateBlock.OPEN, open), 3);
                var ctx = new baritone.pathing.movement.CalculationContext(baritone.api.BaritoneAPI.getProvider().getPrimaryBaritone());
                var move = new baritone.utils.pathing.MutableMoveResult();
                baritone.pathing.movement.movements.MovementDescend.cost(ctx, cell.getX(), cell.getY(), cell.getZ(),
                        cell.getX() - 1, cell.getZ(), move);
                if (open != (move.cost < baritone.api.pathing.movement.ActionCosts.COST_INF)) {
                    throw new AssertionError("Incorrect descent through gate with open=" + open);
                }
            }
            mc.level.setBlock(cell, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
        });
        context.runOnClient(mc -> {
            var idleMiner = new DwarvenMiner();
            idleMiner.start(b -> false, b -> false);
            try {
                for (int block = 0; block < 3; block++) {
                    idleMiner.tick(mc);
                    if (!mc.options.keyShift.isDown()) throw new AssertionError("SELECT released mining sneak");
                }
            } finally { idleMiner.stop(); }
            var inv = mc.player.getInventory();
            var old = inv.getItem(8).copy();
            int selected = inv.getSelectedSlot();
            try {
                inv.setItem(8, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD));
                inv.setSelectedSlot(0);
                if (CommissionBot.readyForCombat(mc.player) || inv.getSelectedSlot() != 8
                        || !CommissionBot.readyForCombat(mc.player)) throw new AssertionError("Attack before sword selection");
            } finally { inv.setItem(8, old); inv.setSelectedSlot(selected); }
        });
        context.runOnClient(mc -> {
            var bot = baritone.api.BaritoneAPI.getProvider().getPrimaryBaritone();
            var feet = bot.getPlayerContext().playerFeet();
            var moves = new java.util.ArrayList<baritone.api.pathing.movement.IMovement>();
            moves.add(new baritone.pathing.movement.movements.MovementFall(bot, feet.west(3).above(4), feet.west(2)));
            for (int x = -2; x <= 0; x++)
                moves.add(new baritone.pathing.movement.movements.MovementTraverse(bot, feet.east(x), feet.east(x + 1)));
            if (baritone.pathing.path.DirectWalkLine.landingIndex(bot.getPlayerContext(), moves, 0) != 3)
                throw new AssertionError("Landing on a later node did not advance the path");
            var at = new BlockPos(5, 151, -67);
            var old = mc.level.getBlockState(at);
            try {
                var flowing = net.minecraft.world.level.material.Fluids.FLOWING_LAVA.getFlowing(4, false).createLegacyBlock();
                mc.level.setBlock(at, flowing, 3);
                if (com.coflnet.pathing.WarpPlanner.fallToGround(mc.level, Vec3.atBottomCenterOf(at.above())) != null)
                    throw new AssertionError("Flowing lava above a floor accepted as a landing");
                if (com.coflnet.pathing.WarpPlanner.fallToGround(mc.level, Vec3.atBottomCenterOf(at.east().above())) == null)
                    throw new AssertionError("Dry landing beside lava rejected");
            } finally { mc.level.setBlock(at, old, 3); }
        });
        var miner = new DwarvenMiner();
        try {
            context.runOnClient(mc -> miner.start(b -> b == com.coflnet.mining.MiningBlock.TITANIUM,
                    b -> b == com.coflnet.mining.MiningBlock.TITANIUM));
            context.waitFor(mc -> {
                miner.tick(mc);
                if (mc.player.getY() > 151.1 && (mc.options.keyShift.isDown()
                        || mc.player.position().distanceTo(start) > 0.15 && mc.player.input.keyPresses.shift()))
                    throw new AssertionError("Miner held shift during titanium approach");
                return miner.breaking() && mc.player.onGround() && Math.abs(mc.player.getY() - 151) < 0.01;
            }, 240);
        } finally {
            context.runOnClient(mc -> miner.stop());
        }
        System.out.println("PASS Miner descended to titanium without sneak");
    }

}
