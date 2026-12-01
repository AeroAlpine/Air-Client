package com.coflnet.mining.bot;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import com.coflnet.pathing.PathEngine;
import com.coflnet.pathing.AotvAssist;
import com.coflnet.pathing.WarpPlanner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import pingplus.voicechat.client.FollowFeature;

import java.util.ArrayList;
import java.util.List;

/**
 * Travel in the Dwarven Mines: "/warp forge" first when the map says that is quicker, then
 * one planned path to the target ({@link PathEngine}: Baritone plans it with teleports,
 * etherwarps and the player's etherwarp points as moves; the engine follows it as a line and
 * only plans again when it is really off).
 */
final class RouteWalker {
    enum Result { RUNNING, ARRIVED, FAILED }

    // Recorded west walkway. The bend at the platform and the straight deck over
    // the channel are separate legs so Baritone cannot cut across the basin.
    private static final List<Vec3> FORGE_EXIT = List.of(
            new Vec3(-4.5, 149, -67.5), new Vec3(-9.5, 149, -63.5),
            new Vec3(-10.5, 149, -56.5), new Vec3(-10.5, 149, -49.5),
            new Vec3(-8.5, 149, -44.5));
    private int forgeLegs;
    private boolean wasAirborne;
    private long nextEscape;
    private int escapeTries;
    private boolean escapeWarp;

    private Vec3 target;
    private double radius;
    private boolean allowWarp;
    private boolean decided;
    private boolean warpingForge;
    private long warpSentAt;
    private int warpTries;
    private String status = "";
    /** The current part goal on the way to the target (the target itself on the last part). */
    private Vec3 leg;
    /** The chosen way (map points, target last) and where on it we are. */
    private List<Vec3> legs;
    private int legIndex;
    private long progressAt;
    private double bestDistance = Double.MAX_VALUE;
    private int reroutes;

    void start(Vec3 target, double radius, boolean allowWarp) {
        wasAirborne = false;
        escapeWarp = false;
        nextEscape = 0;
        escapeTries = 0;
        this.target = target;
        this.radius = radius;
        this.allowWarp = allowWarp;
        decided = false;
        warpingForge = false;
        warpTries = 0;
        warpSentAt = 0;
        leg = null;
        legs = null;
        reroutes = 0;
        status = "Planning";
    }

    String status() {
        return status;
    }

    Vec3 target() {
        return target;
    }

    /** The camera is steered by the path engine (through Combat's look); nothing extra here. */
    Vec3 lookPoint() {
        return null;
    }

    Result tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || target == null) return Result.FAILED;
        Vec3 feet = player.position();
        long now = System.currentTimeMillis();
        if (!decided) {
            decided = true;
            if (allowWarp && feet.distanceTo(target) > 40) {
                DwarvenGraph.Route route = DwarvenGraph.get().route(feet, target, true);
                warpingForge = route.warpFirst();
                if (warpingForge) CommissionBot.log("/warp forge first (quicker)");
            }
        }
        if (warpingForge) return tickForgeWarp(mc, player, now);
        baritone.pathing.movement.RouteSafety.mineRoute = mc.level;
        if (player.isInLava()) return escapeLava(mc, player, now);
        if (escapeTries != 0 && (AotvAssist.isBusy() || !player.onGround())) return Result.RUNNING;
        if (escapeTries != 0 && !AotvAssist.isBusy() && player.onGround()) {
            legs = null;
            escapeTries = 0;
        }
        if (legs == null) {
            planLegs(feet); // once: this way stays until we are really stuck
        }
        if (player.onGround() && wasAirborne && legIndex >= forgeLegs) {
            int forward = legAfterLanding(legs, legIndex, feet);
            if (forward > legIndex) {
                legIndex = forward;
                progressAt = now;
                bestDistance = Double.MAX_VALUE;
            }
        }
        wasAirborne = !player.onGround();
        Vec3 leg = legs.get(legIndex);
        boolean finalLeg = legIndex == legs.size() - 1;
        // the next map point 12 blocks before we reach this one: Baritone goes on from the end of
        // its path towards it (no stop, no new plan from scratch)
        while (!finalLeg && (legIndex < forgeLegs
                ? player.onGround() && Math.abs(feet.y - leg.y) <= 0.65 && feet.distanceTo(leg) < 2.0 : feet.distanceTo(leg) < 12)) {
            legIndex++;
            leg = legs.get(legIndex);
            finalLeg = legIndex == legs.size() - 1;
            progressAt = now;
            bestDistance = Double.MAX_VALUE;
        }
        boolean newLeg = !leg.equals(this.leg);
        this.leg = leg;
        boolean onForgeExit = legIndex < forgeLegs;
        int legRadius = onForgeExit ? 1 : finalLeg ? (int) Math.max(1, Math.floor(radius)) : 3;
        FollowFeature.walkCommissionTo(BlockPos.containing(leg), legRadius, !onForgeExit);
        PathEngine.Result r = newLeg ? PathEngine.Result.PLANNING : FollowFeature.walkResult();
        status = FollowFeature.walkStatus() + " (" + (legIndex + 1) + "/" + legs.size() + ")";
        if (r == PathEngine.Result.ARRIVED && !finalLeg) {
            legIndex++;
            return Result.RUNNING;
        }
        if (r == PathEngine.Result.ARRIVED || feet.distanceTo(target) <= radius && player.onGround()) {
            FollowFeature.stopWalking();
            baritone.pathing.movement.RouteSafety.mineRoute = null;
            status = "Arrived";
            return Result.ARRIVED;
        }
        // really stuck: no step closer to this map point for 20 s, or the walk failed
        double d = feet.distanceTo(leg);
        if (d < bestDistance - 2.0) {
            bestDistance = d;
            progressAt = now;
        }
        boolean stuck = now - progressAt > 20_000L;
        if (r == PathEngine.Result.FAILED || stuck) {
            if (reroutes >= 3) {
                FollowFeature.stopWalking();
                baritone.pathing.movement.RouteSafety.mineRoute = null;
                status = "No way";
                return Result.FAILED;
            }
            reroutes++;
            CommissionBot.log((stuck ? "Stuck" : "Point not reachable") + " on the way - new route ("
                    + reroutes + "/3)");
            FollowFeature.stopWalking();
            if (onForgeExit) {
                progressAt = now;
                bestDistance = Double.MAX_VALUE;
            } else {
                planLegs(feet);
            }
        }
        return Result.RUNNING;
    }

    /**
     * The whole way as points of the map, about every 45 blocks (the target at the end). Chosen
     * once; only changed when we are really stuck.
     */
    static int legAfterLanding(List<Vec3> points, int current, Vec3 feet) {
        int best = current;
        double nearest = 3.5 * 3.5;
        for (int i = current; i + 1 < Math.min(points.size(), current + 4); i++) {
            Vec3 start = points.get(i), delta = points.get(i + 1).subtract(start);
            double length = delta.length();
            if (length < 1.0) continue;
            double t = feet.subtract(start).dot(delta) / (length * length);
            if (t <= 0 || t > 1 || length * t < 2) continue;
            Vec3 projected = start.add(delta.scale(t));
            double distance = feet.distanceToSqr(projected);
            if (Math.abs(feet.y - projected.y) < 1.25 && distance < nearest) {
                best = i + 1;
                nearest = distance;
            }
        }
        return best;
    }

    private void planLegs(Vec3 feet) {
        List<Vec3> points = new ArrayList<>();
        Vec3 forge = DwarvenGraph.get().place("forgeWarp");
        if (forge != null && feet.distanceTo(forge) < 6
                && (target.z > FORGE_EXIT.getLast().z || target.distanceTo(forge) > 40)) {
            points.addAll(FORGE_EXIT);
            feet = points.getLast();
        }
        forgeLegs = points.size();
        if (feet.distanceTo(target) > 60) {
            DwarvenGraph.Route route = DwarvenGraph.get().route(feet, target, false);
            Vec3 last = feet;
            Vec3 candidate = null;
            for (Vec3 p : route.points()) {
                if (p.distanceTo(target) < 30) break;
                if (p.distanceTo(last) > 45 && candidate != null) {
                    points.add(candidate);
                    last = candidate;
                }
                candidate = p;
            }
        }
        points.add(target);
        legs = points;
        legIndex = 0;
        progressAt = System.currentTimeMillis();
        bestDistance = Double.MAX_VALUE;
        CommissionBot.log("Route: " + legs.size() + " map points to the target");
    }

    private Result escapeLava(Minecraft mc, LocalPlayer player, long now) {
        status = "Lava: looking for a dry landing";
        if (AotvAssist.isBusy() || now < nextEscape) return Result.RUNNING;
        FollowFeature.stopWalking();
        nextEscape = now + 1000;
        if (++escapeTries > 3) {
            if (allowWarp) {
                escapeWarp = true;
                warpingForge = true;
                warpTries = 0;
                warpSentAt = 0;
                legs = null;
                escapeTries = 0;
                return tickForgeWarp(mc, player, now);
            }
            baritone.pathing.movement.RouteSafety.mineRoute = null;
            return Result.FAILED;
        }
        int reach = AotvAssist.teleportReach(player);
        if (reach < 1) return Result.RUNNING;
        Vec3 eye = player.getEyePosition();
        WarpPlanner.Hop best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int yaw = 0; yaw < 360; yaw += 15) {
            for (int pitch = -60; pitch <= 0; pitch += 15) {
                Vec3 dir = Vec3.directionFromRotation(pitch, yaw);
                Vec3 end = WarpPlanner.simulateTeleport(mc.level, eye, dir, reach);
                if (end == null) continue;
                Vec3 floor = WarpPlanner.fallToGround(mc.level, end);
                if (floor == null || floor.distanceTo(player.position()) < 2) continue;
                double score = floor.distanceTo(target) + 2 * (end.y - floor.y);
                if (score < bestScore) {
                    bestScore = score;
                    best = new WarpPlanner.Hop(WarpPlanner.Kind.TELEPORT,
                            eye.add(dir.scale(4)), floor, false, dir);
                }
            }
        }
        if (best != null) AotvAssist.execute(List.of(best));
        return Result.RUNNING;
    }

    private Result tickForgeWarp(Minecraft mc, LocalPlayer player, long now) {
        Vec3 forge = DwarvenGraph.get().place("forgeWarp");
        if (forge != null && player.position().distanceTo(forge) < 6 && player.onGround()
                && mc.level != null && mc.level.hasChunkAt(player.blockPosition()) && !player.isInLava()) {
            warpingForge = false;
            escapeWarp = false;
            return Result.RUNNING;
        }
        if (warpSentAt == 0 || now - warpSentAt > 8_000L) {
            if (++warpTries > 3) {
                if (escapeWarp) {
                    baritone.pathing.movement.RouteSafety.mineRoute = null;
                    return Result.FAILED;
                }
                warpingForge = false; // no warp (not unlocked?): walk
                return Result.RUNNING;
            }
            FollowFeature.stopWalking();
            if (mc.getConnection() != null) mc.getConnection().sendCommand("warp forge");
            warpSentAt = now;
        }
        status = "/warp forge";
        return Result.RUNNING;
    }

    /** Stand still (keys free) but keep the target. */
    void pause() {
        baritone.pathing.movement.RouteSafety.mineRoute = null;
        FollowFeature.stopWalking();
        progressAt = System.currentTimeMillis();
    }

    /** Go on after a pause: the engine plans from where we are. */
    void resume() {
    }

    void stop() {
        baritone.pathing.movement.RouteSafety.mineRoute = null;
        FollowFeature.stopWalking();
        target = null;
        status = "";
    }

    private static IBaritone baritone() {
        try {
            return BaritoneAPI.getProvider().getPrimaryBaritone();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Ends any walking. */
    static void stopBaritone() {
        FollowFeature.stopWalking();
        IBaritone b = baritone();
        if (b == null) return;
        try {
            b.getCustomGoalProcess().onLostControl();
            b.getPathingBehavior().cancelEverything();
        } catch (RuntimeException ignored) {
        }
    }
}
