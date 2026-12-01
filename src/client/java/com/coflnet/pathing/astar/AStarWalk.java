package com.coflnet.pathing.astar;

import baritone.pathing.follow.PlayerSim;
import com.coflnet.pathing.AotvAssist;
import com.coflnet.pathing.PathEngine;
import com.coflnet.pathing.PathfinderConfig;
import com.coflnet.pathing.PlayerMovementStats;
import com.coflnet.pathing.WarpPlanner;
import com.coflnet.pathing.sim.SimClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Independent executor for the A* walking corridor and its explicit crossing actions. */
public final class AStarWalk {
    private BlockPos goal;
    private int radius;
    private boolean warps;
    private PathEngine.Result result = PathEngine.Result.IDLE;
    private String status = "";
    private AStarPathfinder.Path path;
    private PathCorridor corridor;
    private Vec3[] takeoffs;
    private MinecraftWorld world;
    private int index;
    private long lastProgressAt;
    private double furthest;
    private int replans;
    private final Set<AStarPathfinder.Transition> failedTransitions = new HashSet<>();
    private boolean warping;
    private boolean ownsKeys;
    private boolean guardingEdge;
    private CorridorMotion.Input previous = CorridorMotion.COAST;
    private boolean airborneAction;
    private boolean riseFirst;
    private int launchTicks;
    private int blockedTicks;
    private long recoverAfter;

    public boolean same(BlockPos target, int r, boolean allowWarps) {
        return goal != null && goal.equals(target) && radius == r && warps == allowWarps;
    }

    /** Keep the currently committed section for small movements of a combat target. */
    public void goTo(BlockPos target, int r, boolean allowWarps) {
        if (target == null) return;
        var player = Minecraft.getInstance().player;
        if (same(target, r, allowWarps)) {
            if (result != PathEngine.Result.ARRIVED || player == null || inGoal(player)) return;
            stop();
        }
        if (busy() && (warping || player != null && !player.onGround())) return;
        if (busy() && goal != null && goal.distSqr(target) <= 9 && radius == r && warps == allowWarps) return;
        start(target, r, allowWarps);
    }

    public void start(BlockPos target, int r, boolean allowWarps) {
        if (same(target, r, allowWarps)) return;
        stop();
        goal = target;
        radius = Math.max(0, r);
        warps = allowWarps;
        result = PathEngine.Result.PLANNING;
        status = "Planning corridor";
        replans = 0;
        failedTransitions.clear();
        plan();
    }

    public PathEngine.Result tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (goal == null || player == null || mc.level == null) {
            stop();
            return result;
        }
        if (!busy()) {
            releaseKeys(mc);
            return result;
        }
        if (result == PathEngine.Result.PLANNING && corridor == null) {
            plan();
            return result;
        }
        long now = SimClock.millis();
        if (recoverAfter != 0) {
            if (now >= recoverAfter && player.onGround() && player.getDeltaMovement().horizontalDistance() < 0.10) {
                recoverAfter = 0;
                replan(mc, "position correction");
            } else if (now > recoverAfter + 3_000L) fail("could not settle after position correction");
            return result;
        }
        if (!warping && !airborneAction && inGoal(player) && player.onGround()
                && (radius > 0 || player.getDeltaMovement().horizontalDistanceSqr() < 0.09 * 0.09)) {
            releaseKeys(mc);
            result = PathEngine.Result.ARRIVED;
            status = "Arrived";
            return result;
        }
        if (warping) {
            if (AotvAssist.isBusy()) return result;
            warping = false;
            if (player.position().distanceTo(corridor.get(index).to()) > 1.4) {
                replan(mc, "warp missed the landing");
                return result;
            }
            advance(now);
        }
        if (index >= corridor.size()) {
            if (inGoal(player)) apply(mc, CorridorMotion.COAST);
            else replan(mc, "end of corridor");
            return result;
        }
        var section = corridor.get(index);
        double progress = section.along(player.position());
        if (progress > furthest + 0.08) {
            furthest = progress;
            lastProgressAt = now;
        }
        if (now - lastProgressAt > 4_000L) {
            rememberFailedAction();
            replan(mc, "no progress in " + status);
            return result;
        }
        switch (section.kind()) {
            case WALK -> walk(mc, player, section, now);
            case JUMP, DROP -> cross(mc, player, section, now);
            case TELEPORT, ETHERWARP -> {
                if (!executeWarp(section)) replan(mc, "warp unavailable");
            }
        }
        return result;
    }

    private void walk(Minecraft mc, LocalPlayer player, PathCorridor.Section section, long now) {
        Vec3 feet = player.position();
        double speed = player.getDeltaMovement().horizontalDistance();
        double s = section.along(feet), remaining = section.length() - s;
        var next = index + 1 < corridor.size() ? corridor.get(index + 1) : null;
        boolean stopAtEnd = next == null || next.kind() != AStarPathfinder.Kind.WALK
                || section.dx() * next.dx() + section.dz() * next.dz() < 0.72;
        double close = feet.subtract(section.to()).horizontalDistance();
        double captureRadius = stopAtEnd ? 0.32 : 0.46;
        if (Math.abs(feet.y - section.to().y) < 0.58 && (close < captureRadius
                || !stopAtEnd && remaining < 0 && Math.abs(section.lateral(feet)) < 0.45)
                && (!stopAtEnd || player.onGround() && speed < 0.12)) {
            advance(now);
            if (stopAtEnd) apply(mc, CorridorMotion.COAST);
            return;
        }
        if (feet.y < section.slice(s).floor() - 0.8) {
            replan(mc, "left the walking floor");
            return;
        }
        double preview = Math.max(1.1, speed * 5 + 0.65);
        boolean wide = (!stopAtEnd || remaining > preview)
                && section.wideAhead(feet, preview, 0.38 + speed * 0.95);
        Vec3 aim = section.point(s + (wide ? Math.max(2.5, preview) : 0.65));
        float off = face(player, aim);
        var sim = PlayerSim.from(player);
        var state = PlayerSim.State.from(player);
        guardingEdge = CorridorMotion.edgeRisk(sim, state, guardingEdge);
        if (wide && !guardingEdge) {
            apply(mc, off < 38 ? CorridorMotion.WALK : CorridorMotion.COAST);
            status = "Corridor: open";
        } else {
            apply(mc, CorridorMotion.walk(sim, state, section, aim, stopAtEnd, guardingEdge, previous));
            status = guardingEdge ? "Corridor: edge guard" : "Corridor: precision";
        }
    }

    private void cross(Minecraft mc, LocalPlayer player, PathCorridor.Section section, long now) {
        guardingEdge = false;
        boolean jump = section.kind() == AStarPathfinder.Kind.JUMP;
        Vec3 feet = player.position();
        var sim = PlayerSim.from(player);
        if (!player.onGround()) {
            if (jump && launchTicks == 0) {
                apply(mc, CorridorMotion.COAST);
                status = "Corridor: waiting for footing";
                return;
            }
            airborneAction = true;
            apply(mc, CorridorMotion.flight(sim, PlayerSim.State.from(player), section.to(), riseFirst));
            status = jump ? "Corridor: in jump" : "Corridor: in drop";
            return;
        }
        if (airborneAction) {
            if (CorridorMotion.landed(world, section, feet.x, feet.y, feet.z)) {
                advance(now);
                apply(mc, CorridorMotion.COAST);
            } else {
                rememberFailedAction();
                replan(mc, "missed planned landing");
            }
            return;
        }
        if (!jump) {
            float off = face(player, section.to());
            apply(mc, off < 22 && player.getDeltaMovement().horizontalDistance() < 0.19
                    ? CorridorMotion.WALK : CorridorMotion.COAST);
            status = "Corridor: drop approach";
            return;
        }
        Vec3 staging = takeoffs[index];
        double toTakeoff = staging.subtract(feet).horizontalDistance();
        boolean inLaunchArea = toTakeoff <= 0.65 && Math.abs(section.lateral(feet)) < 0.46;
        float off = face(player, inLaunchArea ? section.to() : staging);
        var state = PlayerSim.State.from(player);
        if (inLaunchArea && off < 12 && PathCorridor.supported(world, feet.x, feet.z, feet.y)) {
            var launch = CorridorMotion.launch(sim, state, world, section, PathfinderConfig.get().allowSprint);
            if (launch != null) {
                riseFirst = launch.forward() == 0;
                apply(mc, launch);
                status = "Corridor: takeoff";
                if (++launchTicks > 5) replan(mc, "jump input had no lift");
                return;
            }
        }
        var input = CorridorMotion.approach(sim, state, staging);
        apply(mc, input);
        if (off < 12 && state.speed() < 0.025 && input.forward() == 0 && input.strafe() == 0) {
            if (++blockedTicks >= 4) {
                rememberFailedAction();
                replan(mc, "no supported takeoff");
                return;
            }
        } else blockedTicks = 0;
        status = "Corridor: aligning for jump";
    }

    private static float face(LocalPlayer player, Vec3 aim) {
        Vec3 delta = aim.subtract(player.position());
        if (delta.horizontalDistanceSqr() < 0.008 * 0.008) return 0;
        float yaw = (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90);
        float off = Mth.wrapDegrees(yaw - player.getYRot());
        float max = (float) Math.clamp(PathfinderConfig.get().pathTurnDegPerSec / 20.0, 5, 42);
        player.setYRot(player.getYRot() + Math.clamp(off, -max, max));
        return Math.abs(Mth.wrapDegrees(yaw - player.getYRot()));
    }

    private void apply(Minecraft mc, CorridorMotion.Input keys) {
        mc.options.keyUp.setDown(keys.forward() > 0);
        mc.options.keyDown.setDown(keys.forward() < 0);
        mc.options.keyLeft.setDown(keys.strafe() > 0);
        mc.options.keyRight.setDown(keys.strafe() < 0);
        mc.options.keyJump.setDown(keys.jump());
        mc.options.keyShift.setDown(keys.sneak());
        mc.options.keySprint.setDown(keys.sprint());
        ownsKeys = true;
        previous = keys;
    }

    private void advance(long now) {
        index++;
        furthest = -0.5;
        lastProgressAt = now;
        airborneAction = false;
        riseFirst = false;
        launchTicks = 0;
        blockedTicks = 0;
    }

    private void rememberFailedAction() {
        if (index >= 0 && index < path.kinds().size() && path.kinds().get(index) != AStarPathfinder.Kind.WALK) {
            failedTransitions.add(new AStarPathfinder.Transition(path.nodes().get(index),
                    path.nodes().get(index + 1), path.kinds().get(index)));
        }
    }

    private void replan(Minecraft mc, String why) {
        releaseKeys(mc);
        // An excluded jump is progress in the search. Keep a separate bound for
        // repeated failures that leave the search with exactly the same options.
        if (mc.player.onGround() && ++replans <= 2 + Math.min(10, failedTransitions.size())) {
            String segment = index >= 0 && index < corridor.size()
                    ? path.nodes().get(index) + " -> " + path.nodes().get(index + 1) : "end";
            System.out.println("[AStarWalk] Replanning: " + why + " at " + mc.player.position() + " on " + segment);
            plan();
        } else if (!mc.player.onGround()) {
            recoverAfter = SimClock.millis() + 150L;
            status = "Corridor: waiting for landing";
        } else fail(why);
    }

    private boolean executeWarp(PathCorridor.Section section) {
        var action = path.warps().get(index);
        if (action == null) return false;
        Vec3 aim = new Vec3(action.aimX(), action.aimY(), action.aimZ());
        boolean teleport = action.kind() == AStarPathfinder.Kind.TELEPORT;
        Vec3 direction = teleport ? new Vec3(action.dirX(), action.dirY(), action.dirZ()).normalize() : null;
        var kind = teleport ? WarpPlanner.Kind.TELEPORT : WarpPlanner.Kind.ETHERWARP;
        releaseKeys(Minecraft.getInstance());
        warping = AotvAssist.execute(List.of(new WarpPlanner.Hop(kind, aim, section.to(), false, direction)), false);
        if (warping) status = "Warping";
        return warping;
    }

    private void plan() {
        Minecraft mc = Minecraft.getInstance();
        if (goal == null || mc.player == null || mc.level == null) {
            fail("no world");
            return;
        }
        var stats = PlayerMovementStats.read(mc.player);
        var config = PathfinderConfig.get();
        var settings = new AStarPathfinder.Settings(
                config.allowJumps ? stats.jumpHeight() : 0, Math.max(0.5, stats.stepHeight()),
                4.0, 80_000, 5.0, 7.0, 18.0 + config.jumpPenalty, 2.5, 25.0, 40.0);
        world = new MinecraftWorld(mc.level);
        AStarPathfinder.WarpProvider warpProvider = warps
                ? new AotvWarpProvider(mc.level, mc.player, goal) : AStarPathfinder.WarpProvider.NONE;
        AStarPathfinder search = new AStarPathfinder(world, settings, warpProvider,
                config.allowJumps && config.allowParkour ? Math.clamp((int) (2 + stats.jumpHeight()), 3, 6) : 0);
        int gx = goal.getX(), gy = goal.getY(), gz = goal.getZ();
        AStarPathfinder.Goal destination = new AStarPathfinder.Goal() {
            @Override
            public boolean reached(AStarPathfinder.Node node) {
                double dx = node.x() - gx, dy = node.y() - gy, dz = node.z() - gz;
                return dx * dx + dy * dy + dz * dz <= (double) radius * radius + 0.25;
            }

            @Override
            public double heuristic(AStarPathfinder.Node node) {
                double dx = node.x() - gx, dy = node.y() - gy, dz = node.z() - gz;
                return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - radius - 1.0) * 1.5;
            }
        };
        Vec3 feet = mc.player.position();
        var raw = search.find(feet.x, feet.y, feet.z, destination, failedTransitions);
        if (!raw.found()) {
            fail("A* found no path after " + raw.expanded() + " nodes");
            return;
        }
        path = AStarSmoother.smooth(world, raw);
        corridor = new PathCorridor(world, path);
        // Validate the proposed jumps before walking to them. Reject one edge per
        // search and yield to Minecraft before asking A* for an alternative.
        takeoffs = new Vec3[corridor.size()];
        PlayerSim sim = PlayerSim.from(mc.player);
        for (int i = 0; i < corridor.size(); i++) {
            var section = corridor.get(i);
            if (section.kind() != AStarPathfinder.Kind.JUMP) continue;
            takeoffs[i] = CorridorMotion.findTakeoff(sim, world, section, mc.player, config.allowSprint);
            if (takeoffs[i] != null) continue;
            failedTransitions.add(new AStarPathfinder.Transition(path.nodes().get(i), path.nodes().get(i + 1), section.kind()));
            corridor = null;
            releaseKeys(mc);
            if (failedTransitions.size() >= 32) fail("no executable jump route");
            else result = PathEngine.Result.PLANNING;
            return;
        }
        index = -1;
        advance(SimClock.millis());
        result = PathEngine.Result.RUNNING;
        status = "Corridor: walking";
        System.out.println("[AStarWalk] Corridor to " + goal.toShortString() + " with " + corridor.size() + " sections");
    }

    private boolean inGoal(LocalPlayer player) {
        if (goal == null) return false;
        if (radius > 0 && player.blockPosition().distSqr(goal) <= (double) radius * radius) return true;
        return player.position().distanceTo(Vec3.atBottomCenterOf(goal)) <= Math.max(0.75, radius + 0.15);
    }

    public void onPositionCorrection(Minecraft mc) {
        if (!busy() || warping) return;
        releaseKeys(mc);
        recoverAfter = SimClock.millis() + 150L;
        status = "Corridor: settling after position correction";
    }

    public boolean busy() {
        return result == PathEngine.Result.PLANNING || result == PathEngine.Result.RUNNING;
    }

    public String status() {
        return status;
    }

    public void stop() {
        releaseKeys(Minecraft.getInstance());
        guardingEdge = false;
        goal = null;
        path = null;
        corridor = null;
        world = null;
        warping = false;
        airborneAction = false;
        recoverAfter = 0;
        result = PathEngine.Result.IDLE;
        status = "";
    }

    public void releaseKeys(Minecraft mc) {
        if (!ownsKeys) return;
        apply(mc, CorridorMotion.COAST);
        ownsKeys = false;
    }

    private void fail(String why) {
        releaseKeys(Minecraft.getInstance());
        result = PathEngine.Result.FAILED;
        status = "No way: " + why;
    }
}
