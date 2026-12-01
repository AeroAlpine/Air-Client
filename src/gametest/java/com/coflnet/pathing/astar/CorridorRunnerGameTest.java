package com.coflnet.pathing.astar;

import baritone.pathing.follow.PlayerSim;
import com.coflnet.pathing.PathEngine;
import java.util.List;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import pingplus.voicechat.client.FollowFeature;

/** Drive actual local player input across a raised bridge and a boosted gap. */
public final class CorridorRunnerGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            context.waitFor(mc -> mc.player != null && mc.player.onGround());
            BlockPos floor = context.computeOnClient(mc -> mc.player.blockPosition().above(10));
            command(context, "fill " + xyz(floor.offset(-7, 0, -2)) + " " + xyz(floor.offset(2, 0, 2)) + " stone");
            command(context, "fill " + xyz(floor.offset(0, 0, 3)) + " " + xyz(floor.offset(0, 0, 12)) + " stone");
            command(context, "fill " + xyz(floor.offset(-2, 0, 15)) + " " + xyz(floor.offset(2, 0, 18)) + " stone");
            command(context, "effect give @p minecraft:speed 300 3 true");
            command(context, "effect give @p minecraft:jump_boost 300 2 true");
            at(context, floor, -6.5, 1.5);
            context.runOnClient(mc -> mc.player.setYRot(-90));
            context.waitFor(mc -> mc.level.getBlockState(floor.offset(0, 0, 6)).is(net.minecraft.world.level.block.Blocks.STONE)
                    && mc.level.getBlockState(floor.offset(0, 0, 16)).is(net.minecraft.world.level.block.Blocks.STONE));
            checkInputs(context, floor);
            run(context, floor.offset(0, 1, 10), false, false);
            at(context, floor, 0.85, 4.5);
            run(context, floor.offset(0, 1, 10), true, false);
            at(context, floor, 0.5, 3.5);
            context.runOnClient(mc -> FollowFeature.walkTo(floor.offset(0, 1, 10), 0));
            context.waitFor(mc -> mc.player.getZ() > floor.getZ() + 4.5);
            at(context, floor, 0.85, 2.5);
            run(context, floor.offset(0, 1, 10), false, false);
            at(context, floor, 0.5, 9.5);
            run(context, floor.offset(0, 1, 16), false, true);
            command(context, "effect clear @p");
            command(context, "attribute @p minecraft:movement_speed base set 0.4");
            command(context, "attribute @p minecraft:jump_strength base set 1.02");
            command(context, "fill " + xyz(floor.offset(-2, -1, 19)) + " " + xyz(floor.offset(2, -1, 22)) + " stone");
            command(context, "fill " + xyz(floor.offset(-2, -2, 23)) + " " + xyz(floor.offset(2, -2, 26)) + " stone");
            at(context, floor, -6.5, 1.5);
            context.waitFor(mc -> PlayerSim.from(mc.player).moveSpeed > 0.39 && PlayerSim.from(mc.player).jumpPower > 1.01);
            run(context, floor.offset(0, 1, 16), false, true);
            run(context, floor.offset(0, -1, 25), false, false);
            var wolves = context.computeOnClient(mc -> RecordedLevel.load(8));
            if (wolves != null) {
                context.runOnClient(mc -> {
                    var server = mc.getSingleplayerServer();
                    server.execute(() -> wolves.build(server.overworld(), BlockPos.ZERO));
                });
                at(context, new BlockPos(-225, 91, 55), 0.49, 0.30);
                context.waitFor(mc -> !mc.level.isEmptyBlock(new BlockPos(-225, 91, 55))
                        && !mc.level.isEmptyBlock(new BlockPos(-227, 96, 54)));
                context.runOnClient(mc -> FollowFeature.walkTo(new BlockPos(-227, 97, 54), 2));
                try {
                    context.waitFor(mc -> {
                        if (FollowFeature.walkResult() == PathEngine.Result.FAILED)
                            throw new AssertionError("Wolf approach: " + mc.player.position() + " " + FollowFeature.walkStatus());
                        return FollowFeature.walkResult() == PathEngine.Result.ARRIVED;
                    }, 240);
                    System.out.println("PASS recorded wolf approach");
                } finally {
                    context.runOnClient(mc -> FollowFeature.stopWalking());
                }
            }
        }
    }

    private static void checkInputs(ClientGameTestContext context, BlockPos floor) {
        context.runOnClient(mc -> {
            var sim = PlayerSim.from(mc.player);
            int x = floor.getX(), y = floor.getY() + 1, z = floor.getZ();
            var a = new AStarPathfinder.Node(x, 2 * y, z + 3);
            var b = new AStarPathfinder.Node(x, 2 * y, z + 11);
            var section = new PathCorridor(new MinecraftWorld(mc.level), new AStarPathfinder.Path(
                    List.of(a, b), List.of(AStarPathfinder.Kind.WALK), 0, 0)).get(0);
            var state = PlayerSim.State.from(mc.player);
            state.x = x + 0.5; state.y = y; state.z = z + 6.5; state.yaw = 0;
            state.vx = state.vz = 0; state.vy = -0.0784; state.onGround = true;
            if (CorridorMotion.edgeRisk(sim, state, false)) throw new AssertionError("Centered on bridge at " + state.x + ", " + state.y + ", " + state.z + " block=" + mc.level.getBlockState(floor.offset(0, 0, 6)) + " support=" + sim.floorUnder(state.x, state.y, state.z));
            for (int sign : new int[]{-1, 1}) {
                state.x = x + 0.5 + sign * 0.26;
                state.vx = sign * 0.05;
                var key = CorridorMotion.walk(sim, state, section, section.point(4), false, true, CorridorMotion.COAST);
                if (key.strafe() != -sign || !key.sneak()) throw new AssertionError("Expected inward strafe: " + key);
            }
            state.x = x + 0.5; state.vx = 0; state.vz = 0.19; state.z = z + 11.35;
            var brake = CorridorMotion.walk(sim, state, section, section.to(), true, false, CorridorMotion.WALK);
            if (brake.forward() != -1) throw new AssertionError("Expected braking before endpoint: " + brake);
            state.z = z + 6.5; state.vz = 0;
            var steady = CorridorMotion.walk(sim, state, section, section.point(4), false, false, CorridorMotion.COAST);
            if (!steady.equals(CorridorMotion.WALK)) throw new AssertionError("Expected W alone: " + steady);
        });
    }

    private static void at(ClientGameTestContext context, BlockPos floor, double x, double z) {
        double px = floor.getX() + x, pz = floor.getZ() + z;
        command(context, "tp @p " + px + " " + (floor.getY() + 1) + " " + pz + " 0 0");
        context.waitFor(mc -> mc.player.position().distanceToSqr(px, floor.getY() + 1, pz) < 0.01
                && mc.player.onGround());
    }

    private static void run(ClientGameTestContext context, BlockPos goal, boolean requireGuard, boolean requireJump) {
        boolean[] seen = new boolean[2];
        context.runOnClient(mc -> FollowFeature.walkTo(goal, 0));
        float[] yaw = {context.computeOnClient(mc -> mc.player.getYRot())};
        long[] tick = {context.computeOnClient(mc -> mc.level.getGameTime())};
        try {
            context.waitFor(mc -> {
                long currentTick = mc.level.getGameTime();
                if (currentTick == tick[0] + 1) {
                    float turn = Math.abs(net.minecraft.util.Mth.wrapDegrees(mc.player.getYRot() - yaw[0]));
                    double limit = Math.clamp(com.coflnet.pathing.PathfinderConfig.get().pathTurnDegPerSec / 20.0, 5, 42);
                    if (turn > limit + 0.01) throw new AssertionError("Double turn: " + turn);
                }
                yaw[0] = mc.player.getYRot();
                tick[0] = currentTick;
                seen[0] |= mc.options.keyShift.isDown();
                seen[1] |= mc.player.getY() > goal.getY() + 0.7;
                if (mc.player.getY() < goal.getY() - 0.65 || FollowFeature.walkResult() == PathEngine.Result.FAILED)
                    throw new AssertionError("Lost route at " + mc.player.position() + " " + FollowFeature.walkStatus());
                return FollowFeature.walkResult() == PathEngine.Result.ARRIVED;
            }, 240);
            if (requireGuard && !seen[0]) throw new AssertionError("Exposed bridge start did not engage crouch");
            if (requireJump && !seen[1]) throw new AssertionError("No jump over gap");
            System.out.println("PASS corridor arrival guard=" + seen[0] + " jump=" + seen[1]);
        } finally {
            context.runOnClient(mc -> FollowFeature.stopWalking());
        }
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(mc -> {
            var server = mc.getSingleplayerServer();
            server.execute(() -> server.getCommands().performPrefixedCommand(
                    server.createCommandSourceStack().withSuppressedOutput(), command));
        });
    }

    private static String xyz(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
