package com.coflnet.pathing;

import baritone.api.BaritoneAPI;
import baritone.api.event.events.PlayerUpdateEvent;
import baritone.api.event.events.RotationMoveEvent;
import baritone.api.event.events.type.EventState;
import baritone.api.utils.Rotation;
import baritone.api.pathing.path.IPathExecutor;
import baritone.api.pathing.movement.IMovement;
import baritone.api.utils.BetterBlockPos;
import baritone.pathing.movement.CalculationContext;
import baritone.pathing.movement.movements.MovementHighAscend;
import baritone.pathing.movement.movements.MovementTraverse;
import baritone.utils.pathing.MutableMoveResult;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.LeavesBlock;
import baritone.pathing.path.DirectWalkLine;
import net.minecraft.world.level.block.Blocks;

import java.util.List;
import com.coflnet.mixin.LocalPlayerRotationAccessor;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.util.Mth;
import pingplus.voicechat.client.FollowFeature;
import pingplus.voicechat.client.gui.ClickGuiScreen;
import pingplus.voicechat.client.VoicechatClient;
import pingplus.voicechat.client.hud.ArraylistHud;
import pingplus.voicechat.client.hud.CoordinatesHud;
import pingplus.voicechat.client.hud.FpsHud;

public final class PathVisualsGameTest implements FabricClientGameTest {
    private static void checkWalkingRotation(net.minecraft.client.player.LocalPlayer player) {
        var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        var look = (baritone.behavior.LookBehavior) baritone.getLookBehavior();
        var settings = BaritoneAPI.getSettings();
        var previousFreeLook = settings.freeLook.value;
        var previousCompatibility = settings.antiCheatCompatibility.value;
        var previousHumanTurn = settings.humanTurn.value;
        var previousMaxTurn = settings.maxYawChangePerTick.value;
        var previousJitter = settings.humanTurnJitter.value;
        var oldYaw = player.getYRot();
        var oldPitch = player.getXRot();
        try {
            settings.freeLook.value = true;
            settings.antiCheatCompatibility.value = true;
            settings.humanTurn.value = true;
            settings.maxYawChangePerTick.value = 15f;
            settings.humanTurnJitter.value = 0.5;
            var from = look.getEffectiveRotation().orElse(new Rotation(oldYaw, oldPitch));
            look.updateTarget(new Rotation(from.getYaw() + 2, from.getPitch()), false);
            var movement = new RotationMoveEvent(RotationMoveEvent.Type.MOTION_UPDATE, oldYaw, oldPitch);
            var jump = new RotationMoveEvent(RotationMoveEvent.Type.JUMP, oldYaw, oldPitch);
            look.onPlayerRotationMove(movement);
            look.onPlayerRotationMove(jump);
            look.onPlayerUpdate(new PlayerUpdateEvent(EventState.PRE));
            System.out.println("Walking tick angles: move=" + movement.getYaw() + " jump=" + jump.getYaw()
                    + " packet=" + player.getYRot());
            if (movement.getYaw() != player.getYRot() || jump.getYaw() != player.getYRot()
                    || movement.getPitch() != player.getXRot() || jump.getPitch() != player.getXRot()) {
                throw new AssertionError("Rotation mismatch: movement=" + movement.getYaw() + " jump="
                        + jump.getYaw() + " packet=" + player.getYRot());
            }
        } finally {
            look.onPlayerUpdate(new PlayerUpdateEvent(EventState.POST));
            player.setYRot(oldYaw);
            player.setXRot(oldPitch);
            settings.freeLook.value = previousFreeLook;
            settings.antiCheatCompatibility.value = previousCompatibility;
            settings.humanTurn.value = previousHumanTurn;
            settings.maxYawChangePerTick.value = previousMaxTurn;
            settings.humanTurnJitter.value = previousJitter;
        }
    }

    private static void commands(ClientGameTestContext context, String... batch) {
        context.runOnClient(mc -> {
            var server = mc.getSingleplayerServer();
            server.execute(() -> {
                var source = server.createCommandSourceStack().withSuppressedOutput();
                for (String cmd : batch) server.getCommands().performPrefixedCommand(source, cmd);
            });
        });
    }

    private static void checkMinerRecovery(ClientGameTestContext context) {
        commands(context, "fill 28 180 -3 65 180 6 stone", "tp @p 30.5 181 0.5 -90 0");
        context.waitFor(mc -> mc.player.onGround() && Math.abs(mc.player.getX() - 30.5) < 0.01, 80);
        var goal = new net.minecraft.core.BlockPos(60, 181, 0);
        boolean guard = context.computeOnClient(mc -> PathfinderConfig.get().setbackGuard);
        try {
            context.runOnClient(mc -> {
                PathfinderConfig.get().setbackGuard = false; // This packet represents a forward landing.
                FollowFeature.walkCommissionTo(goal, 1, false);
            });
            context.waitFor(mc -> mc.player.getX() >= 32 && mc.player.getX() < 38, 100);
            commands(context, "tp @p 44.5 182 2.5 -90 0");
            context.waitFor(mc -> mc.player.getX() >= 44, 40);
            context.waitFor(mc -> {
                if (mc.player.getX() < 43) throw new AssertionError("Walked backwards after flat lateral overshoot");
                return FollowFeature.walkResult() == PathEngine.Result.ARRIVED && mc.player.getX() >= 59;
            }, 180);
        } finally {
            context.runOnClient(mc -> {
                FollowFeature.stopWalking();
                PathfinderConfig.get().setbackGuard = guard;
            });
        }
        commands(context, "tp @p 33.5 181 2.5 -90 0",
                "item replace entity @p hotbar.7 with snowball[minecraft:custom_data={id:'ASPECT_OF_THE_VOID'}] 8");
        context.waitFor(mc -> mc.player.onGround() && Math.abs(mc.player.getX() - 33.5) < 0.01
                && AotvAssist.warpItemSlot(mc.player, false) == 7, 80);
        var landing = context.computeOnClient(mc -> {
            int reach = AotvAssist.teleportReach(mc.player);
            var end = new net.minecraft.world.phys.Vec3(33.5 + reach, 181, 0.5);
            var dir = new net.minecraft.world.phys.Vec3(1, 0, 0);
            var floor = WarpPlanner.teleportFloor(mc.level, mc.player.getEyePosition(), dir, reach);
            if (floor == null || floor.closerThan(end, 1.95)) throw new AssertionError("Stale warp ray fixture");
            if (!AotvAssist.execute(List.of(new WarpPlanner.Hop(WarpPlanner.Kind.TELEPORT,
                    mc.player.getEyePosition().add(dir.scale(4)), end, false, dir))))
                throw new AssertionError("Plain warp did not start");
            return end;
        });
        context.waitFor(mc -> !mc.level.getEntities(mc.player, mc.player.getBoundingBox().inflate(15),
                entity -> entity instanceof net.minecraft.world.entity.projectile.Projectile).isEmpty(), 140);
        // The vanilla server confirms use by spawning the projectile. Supply the plugin's arrival separately.
        commands(context, "tp @p " + landing.x + " " + landing.y + " " + landing.z);
        context.waitFor(mc -> !AotvAssist.isBusy() && mc.player.position().distanceTo(landing) < 0.2, 80);
        System.out.println("PASS Miner forward lateral landing and server-observed warp item use from offset start");
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            context.waitFor(mc -> mc.player != null && mc.player.onGround());
            context.setScreen(() -> {
                var fps = new FpsHud();
                var coords = new CoordinatesHud();
                return new ClickGuiScreen(fps, VoicechatClient.openGuiKey(), coords, new ArraylistHud(fps, coords));
            });
            context.waitTicks(4);
            context.setScreen(() -> null);
            var start = context.computeOnClient(mc -> mc.player.blockPosition().above(12));
            context.runOnClient(mc -> {
                var server = mc.getSingleplayerServer();
                server.execute(() -> {
                    var source = server.createCommandSourceStack().withSuppressedOutput();
                    var from = start.offset(-2, -1, -2);
                    var to = start.offset(18, -1, 2);
                    server.getCommands().performPrefixedCommand(source, "fill " + from.getX() + " " + from.getY()
                            + " " + from.getZ() + " " + to.getX() + " " + to.getY() + " " + to.getZ() + " stone");
                    server.getCommands().performPrefixedCommand(source, "tp @p " + (start.getX() + 0.5) + " "
                            + start.getY() + " " + (start.getZ() + 0.5) + " 0 0");
                    server.getCommands().performPrefixedCommand(source, "attribute @p minecraft:movement_speed base set 0.4");
                });
            });
            context.waitFor(mc -> mc.player.position().distanceToSqr(net.minecraft.world.phys.Vec3.atBottomCenterOf(start)) < 0.0001
                    && mc.player.onGround() && !mc.level.isEmptyBlock(start.east(15).below()));
            context.waitFor(mc -> PlayerMovementStats.read(mc.player).speedPercent() >= 390, 80);
            context.runOnClient(mc -> {
                var pathing = BaritoneAPI.getProvider().getPrimaryBaritone();
                var a = new BetterBlockPos(start);
                var b = new BetterBlockPos(start.offset(1, 0, 0));
                var c = new BetterBlockPos(start.offset(1, 0, 1));
                var d = new BetterBlockPos(start.offset(2, 0, 1));
                var e = new BetterBlockPos(start.offset(2, 0, 2));
                List<IMovement> zigzag = List.of(new MovementTraverse(pathing, a, b), new MovementTraverse(pathing, b, c),
                        new MovementTraverse(pathing, c, d), new MovementTraverse(pathing, d, e));
                var ctx = pathing.getPlayerContext();
                // Keep the stationary fixture grounded across a client physics tick.
                mc.player.setOnGround(true);
                checkWalkingRotation(mc.player);
                var straight = new java.util.ArrayList<IMovement>();
                for (int x = 0; x < 16; x++) straight.add(new MovementTraverse(pathing, a.east(x), a.east(x+1)));
                var original = mc.player.position();
                var velocity = mc.player.getDeltaMovement();
                try {
                    mc.player.setPos(original.add(8, 0, 2));
                    int next = DirectWalkLine.landingIndex(ctx, straight, 0);
                    if (next < 8 || next > 9) throw new AssertionError("Missed level re-entry two blocks to the side: " + next);
                    mc.player.setPos(original.add(8, 1.5, 0));
                    mc.player.setOnGround(false);
                    mc.player.setDeltaMovement(0.5, -0.2, 0);
                    if (!DirectWalkLine.coastingPastMove(ctx, straight, 0))
                        throw new AssertionError("Tried steering toward a passed waypoint in the air");
                } finally {
                    mc.player.setPos(original);
                    mc.player.setDeltaMovement(velocity);
                    mc.player.setOnGround(true);
                }

                if (DirectWalkLine.target(ctx, zigzag, 0, a) != 3) {
                    throw new AssertionError("Open staircase path did not reduce to the direct diagonal");
                }
                var block = mc.level.getBlockState(c);
                mc.level.setBlock(c, Blocks.STONE.defaultBlockState(), 3);
                try {
                    if (DirectWalkLine.target(ctx, zigzag, 0, a) == 3) {
                        throw new AssertionError("A wall did not block the direct diagonal");
                    }
                } finally {
                    mc.level.setBlock(c, block, 3);
                }
                var floor = mc.level.getBlockState(c.below());
                mc.level.setBlock(c.below(), Blocks.AIR.defaultBlockState(), 3);
                try {
                    if (DirectWalkLine.target(ctx, zigzag, 0, a) == 3) {
                        throw new AssertionError("A gap did not block the direct diagonal");
                    }
                } finally {
                    mc.level.setBlock(c.below(), floor, 3);
                }
                var source = start.offset(4, 0, 1);
                var ledge = source.east();
                var canopy = source.above(5);
                var stone = Blocks.STONE.defaultBlockState();
                var leaves = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
                var jumpHeight = BaritoneAPI.getSettings().jumpHeight;
                double originalJumpHeight = jumpHeight.value;
                jumpHeight.value = 6.13;
                mc.level.setBlock(ledge, stone, 3);
                mc.level.setBlock(ledge.above(), stone, 3);
                try {
                    var result = new MutableMoveResult();
                    MovementHighAscend.cost(new CalculationContext(pathing), source.getX(), source.getY(), source.getZ(),
                            Direction.EAST, result);
                    if (result.cost >= 1_000_000) throw new AssertionError("Open ledge was rejected");
                    mc.level.setBlock(canopy, leaves, 3);
                    result = new MutableMoveResult();
                    MovementHighAscend.cost(new CalculationContext(pathing), source.getX(), source.getY(), source.getZ(),
                            Direction.EAST, result);
                    if (result.cost < 1_000_000 || VisibleGoal.standable(mc.level, canopy.above())) {
                        throw new AssertionError("Leaves were accepted as jump clearance or target footing");
                    }
                } finally {
                    jumpHeight.value = originalJumpHeight;
                    for (var pos : List.of(ledge, ledge.above(), canopy)) {
                        mc.level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                    }
                }
                var config = PathfinderConfig.get();
                if (!config.movementDiagnostics) throw new AssertionError("Diagnostics default missing");
                if (!PathVisuals.serverViewEnabled().getAsBoolean()) PathVisuals.toggleServerView().run();
                if (!PathVisuals.serverViewEnabled().getAsBoolean()) throw new AssertionError("Toggle did not persist");
                mc.player.connection.sendCommand("pathtrace auto");
                var goal = mc.player.blockPosition().east(15);
                FollowFeature.walkTo(goal, 1);
                if (BaritoneAPI.getSettings().freeLook.value) throw new AssertionError("Normal walk mode");
                FollowFeature.walkCommissionTo(goal, 1, true);
                if (!BaritoneAPI.getSettings().freeLook.value || !BaritoneAPI.getSettings().allowTeleportMoves.value)
                    throw new AssertionError("Commission route must use combat steering with route warps");
            });
            try {
                context.waitFor(mc -> PathVisuals.rawCamera(), 160);
                context.waitFor(mc -> {
                    var camera = mc.gameRenderer.mainCamera();
                    var player = (LocalPlayerRotationAccessor) mc.player;
                    return PathVisuals.rawCamera() && camera.entity() == mc.player
                            && Math.abs(Mth.wrapDegrees(camera.yRot() - player.cofl$getYRotLast())) < 0.01
                            && Math.abs(camera.xRot() - player.cofl$getXRotLast()) < 0.01;
                }, 100);
                context.waitFor(mc -> mc.player.isSprinting() && mc.player.input.keyPresses.sprint(), 100);
                context.waitFor(mc -> mc.player.getX() >= start.getX() + 3.0 && mc.player.onGround(), 100);
                IPathExecutor previous = context.computeOnClient(mc -> {
                    if (!BaritoneAPI.getSettings().allowSprint.value) throw new AssertionError("Sprint was capped");
                    return BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().getCurrent();
                });
                // A real position packet in the middle of an active walk exercises the
                // same client packet handler as a server setback.
                context.runOnClient(mc -> {
                    var server = mc.getSingleplayerServer();
                    server.execute(() -> server.getCommands().performPrefixedCommand(
                            server.createCommandSourceStack().withSuppressedOutput(),
                            "tp @p " + (start.getX() + 0.5) + " " + start.getY() + " " + (start.getZ() + 0.5)));
                });
                context.waitFor(mc -> mc.player.getX() < start.getX() + 2.0, 60);
                context.waitFor(mc -> {
                    var next = BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().getCurrent();
                    return next != null && next != previous && next.getPath().getSrc().equals(start);
                }, 90);
                context.takeScreenshot("pathfinder-server-setback");
                context.waitFor(mc -> FollowFeature.walkResult() == PathEngine.Result.ARRIVED
                        && mc.player.blockPosition().distSqr(start.east(15)) <= 1.0, 160);
                context.runOnClient(mc -> {
                    PathVisuals.toggleServerView().run();
                    if (PathVisuals.rawCamera()) throw new AssertionError("Raw view remained active");
                    PathVisuals.toggleDiagnostics().run();
                    if (PathVisuals.diagnosticsEnabled().getAsBoolean()) throw new AssertionError("HUD toggle remained active");
                    PathVisuals.toggleDiagnostics().run();
                });
            } finally {
                context.runOnClient(mc -> FollowFeature.stopWalking());
            }
            context.runOnClient(mc -> {
                var server = mc.getSingleplayerServer();
                server.execute(() -> server.getCommands().performPrefixedCommand(
                        server.createCommandSourceStack().withSuppressedOutput(),
                        "tp @p " + (start.getX() + 0.5) + " " + start.getY() + " " + (start.getZ() + 0.5) + " -90 0"));
            });
            context.waitFor(mc -> mc.player.blockPosition().equals(start) && mc.player.onGround(), 60);
            context.runOnClient(mc -> {
                mc.player.connection.sendCommand("pathtrace manual");
                mc.options.keyUp.setDown(true);
                mc.options.keySprint.setDown(true);
            });
            try {
                context.waitFor(mc -> mc.player.getX() >= start.getX() + 5.0, 60);
            } finally {
                context.runOnClient(mc -> {
                    mc.options.keyUp.setDown(false);
                    mc.options.keySprint.setDown(false);
                });
            }
            com.coflnet.mining.bot.ForgeExitGameTest.check(context);
            checkMinerRecovery(context);
            com.coflnet.mining.bot.ForgeExitGameTest.checkTitaniumRule(context);
            commands(context, "fill 42 201 -1 44 204 1 glass", "fill 43 201 0 43 203 0 air",
                    "summon sheep 43.5 201 0.5 {NoAI:1b}", "summon sheep 48.5 201 2.5 {NoAI:1b}");
            context.waitFor(mc -> mc.level.getBlockState(new net.minecraft.core.BlockPos(42, 202, 0)).is(Blocks.GLASS)
                    && mc.level.getBlockState(new net.minecraft.core.BlockPos(43, 204, 0)).is(Blocks.GLASS)
                    && mc.level.getEntities(mc.player, mc.player.getBoundingBox().inflate(15),
                    e -> e instanceof net.minecraft.world.entity.animal.sheep.Sheep).size() == 2, 80);
            context.runOnClient(mc -> {
                var mobs = mc.level.getEntities(mc.player, mc.player.getBoundingBox().inflate(15),
                        e -> e instanceof net.minecraft.world.entity.animal.sheep.Sheep);
                var choice = CombatRoutes.pick(mc.player, mobs);
                if (choice.getX() < 46) throw new AssertionError("Enclosed sheep selected from " + mc.player.position()
                        + ": " + mobs.stream().map(m -> m.position() + "=" + CombatRoutes.score(mc.player, m)).toList());
                FollowFeature.borrow(List.of("sheep"));
                try {
                    FollowFeature.tick(mc);
                    if (EntityObstacles.target() != choice || baritone.pathing.movement.RouteSafety.combatWorld != mc.level)
                        throw new AssertionError("Combat chase did not use the ranked target");
                } finally { FollowFeature.giveBack(); }
                var enclosed = mobs.stream().filter(e -> e != choice).findFirst().orElseThrow();
                if (CombatRoutes.pick(mc.player, List.of(enclosed)) != enclosed)
                    throw new AssertionError("Dropped the only eligible mob");
            });
            System.out.println("PASS Combat chose reachable mob over closer enclosed mob and kept single-target fallback");
        }
        System.out.println("PASS Pathfinder direct line, leaf clearance, synchronized sprint input, and replan at 400% speed");
    }
}
