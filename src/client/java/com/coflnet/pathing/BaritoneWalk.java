package com.coflnet.pathing;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.utils.BetterBlockPos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Movement through Baritone's own walker. Baritone owns W/A/S/D, jumping and the
 * silent server rotation; this class only watches the goal, fires an AOTV teleport
 * on a straight stretch, and exposes a smooth camera point along Baritone's path.
 */
public final class BaritoneWalk {
    static {
        BaritoneWarpExecutor.install();
    }

    /**
     * Walking (not combat): Baritone turns the real camera ({@link BaritoneCamera}) - camera and
     * walking direction are one, no separate server rotation.
     */
    private final boolean cameraFollows;

    public BaritoneWalk() {
        this(false);
    }

    public BaritoneWalk(boolean cameraFollows) {
        this.cameraFollows = cameraFollows;
    }

    private static BaritoneWalk activeWalk;

    private BlockPos goal;
    private int radius;
    private boolean warps;
    private PathEngine.Result result = PathEngine.Result.IDLE;
    private String status = "";
    private long startedAt;
    private long lastProgressAt;
    private long planningSince;
    private long replanAt;
    private Vec3 lastPos = Vec3.ZERO;
    private Vec3 look;
    private int replans;
    private int corrections;
    private boolean recovering;

    public boolean same(BlockPos target, int r, boolean allowWarps) {
        return goal != null && goal.equals(target) && radius == r && warps == allowWarps;
    }

    /** Combat retargets a moving mob often; a nearby new block keeps the current path. */
    public void goTo(BlockPos target, int r, boolean allowWarps) {
        if (target == null) return;
        if (goal != null && (recovering || goal.distSqr(target) <= 9)
                && radius == Math.max(0, r) && warps == allowWarps) {
            goal = target;
            return;
        }
        start(target, r, allowWarps);
    }

    public void allowShortcuts(boolean on) {
    }

    public void allowTeleports(boolean on) {
    }

    public boolean cameraCritical() {
        return aimingWarp();
    }
    /**
     * A new goal while walking (next point of a route): the current path goes on and the next
     * segment is planned from its end - no stop. Not walking: like {@link #start}.
     */
    public void retarget(BlockPos target, int r, boolean allowWarps) {
        if (target == null || same(target, r, allowWarps)) return;
        IBaritone baritone = baritone();
        boolean walking = baritone != null && goal != null && warps == allowWarps
                && result == PathEngine.Result.RUNNING
                && (baritone.getPathingBehavior().isPathing() || baritone.getPathingBehavior().hasPath());
        if (!walking || !(baritone.getCustomGoalProcess() instanceof baritone.process.CustomGoalProcess process)) {
            start(target, r, allowWarps);
            return;
        }
        goal = target;
        radius = Math.max(0, r);
        long now = com.coflnet.pathing.sim.SimClock.millis();
        lastProgressAt = now;
        replans = 0;
        brakeTicks = 0;
        process.retarget(new GoalNear(goal, radius));
    }

    public void start(BlockPos target, int r, boolean allowWarps) {
        if (same(target, r, allowWarps)) return;
        stop();
        goal = target;
        radius = Math.max(0, r);
        warps = allowWarps;
        result = PathEngine.Result.PLANNING;
        status = "Planning";
        long now = com.coflnet.pathing.sim.SimClock.millis();
        startedAt = now;
        lastProgressAt = now;
        planningSince = now;
        replanAt = 0;
        replans = 0;
        rewalks = 0;
        lastPos = playerPos();
        configure();
        beginPath();
    }

    public PathEngine.Result tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (goal == null || player == null || mc.level == null) {
            stop();
            return PathEngine.Result.IDLE;
        }
        long now = com.coflnet.pathing.sim.SimClock.millis();
        if (recovering) {
            if (!RepathGate.playerSettled(player) || player.getDeltaMovement().horizontalDistanceSqr() > 0.08 * 0.08) {
                if (now - lastProgressAt > 4_000L) fail("could not settle after a position correction");
                return result;
            }
            recovering = false;
            lastPos = player.position();
            lastProgressAt = now;
            if (inGoal(player)) arrive();
            else beginPath();
            return result;
        }
        if (braking && !steppingBack && player.onGround()
                && Math.hypot(player.getDeltaMovement().x, player.getDeltaMovement().z) > 0.03) {
            // still sliding after the stop on an exact goal: keep sneaking until we stand, even when
            // the slide carried us over the goal block's edge (letting go there slid us off the end)
            brake(mc, player, player.getDeltaMovement());
            status = "Stopping";
            return result == PathEngine.Result.ARRIVED ? result : PathEngine.Result.RUNNING;
        }
        if (braking && player.onGround() && !inGoal(player) && goal != null && overhanging(mc, player)) {
            // stopped hanging over the edge behind the goal block: letting go of sneak there drops
            // us - sneak back onto the goal (keys towards it from the yaw we have now)
            Vec3 to = Vec3.atBottomCenterOf(goal).subtract(player.position());
            Vec3 f = Vec3.directionFromRotation(0, player.getYRot());
            // left of the view (f) is (f.z, -f.x): yaw 0 looks south, A walks east
            double fwd = to.x * f.x + to.z * f.z, left = to.x * f.z - to.z * f.x;
            mc.options.keyUp.setDown(fwd > 0.1);
            mc.options.keyDown.setDown(fwd < -0.1);
            mc.options.keyLeft.setDown(left > 0.1);
            mc.options.keyRight.setDown(left < -0.1);
            SneakControl.hold("walk");
            steppingBack = true;
            status = "Back onto the spot";
            return PathEngine.Result.RUNNING;
        }
        if (result == PathEngine.Result.ARRIVED && radius == 0 && player.onGround() && !inGoal(player)
                && rewalks < 3) {
            // an exact goal (a spot) and we slid off it again: walk back onto it
            rewalks++;
            result = PathEngine.Result.RUNNING;
            status = "Back onto the spot";
            brakeTicks = 0;
            beginPath();
        }
        if (result == PathEngine.Result.ARRIVED || result == PathEngine.Result.FAILED) {
            return result;
        }
        if (RepathGate.playerSettled(player) && inGoal(player)) {
            // an exact goal (radius 0: a pillar top, a spot): there means standing still on it. At
            // SkyBlock speed the slide after the last step carried the bot over the edge.
            Vec3 v = player.getDeltaMovement();
            if (radius == 0 && player.onGround() && Math.hypot(v.x, v.z) > 0.05 && brakeTicks < 20) {
                brakeTicks++;
                stopBaritone();
                brake(mc, player, v);
                result = PathEngine.Result.RUNNING;
                status = "Stopping";
                return result;
            }
            releaseBrake(mc);
            arrive();
            return result;
        }
        brakeTicks = 0;
        releaseBrake(mc);
        if (warps && AotvAssist.isBusy()) {
            // Baritone's MovementWarp owns this pause; the frame mixin lets AOTV aim.
            result = PathEngine.Result.RUNNING;
            status = "Warping";
            return result;
        }
        IBaritone baritone = baritone();
        if (baritone == null) {
            fail("no Baritone");
            return result;
        }
        boolean active = baritone.getCustomGoalProcess().isActive()
                || baritone.getPathingBehavior().isPathing()
                || baritone.getPathingBehavior().hasPath()
                || baritone.getPathingBehavior().getInProgress().isPresent();
        if (active) {
            planningSince = 0;
            Vec3 feet = player.position();
            if (feet.distanceTo(lastPos) > 0.12) {
                lastPos = feet;
                lastProgressAt = now;
                if (replans > 0 && now - replanAt > 5_000L) replans = 0; // going again: fresh tries
            }
            result = PathEngine.Result.RUNNING;
            status = "Walking";
        } else {
            if (planningSince == 0) planningSince = now;
            status = "Planning";
            // Baritone has no path and no goal active any more: arrived is checked above,
            // so this is either a failed calculation or a cancelled path.
            // Baritone dropped the path (off it, cancelled): plan again at once instead of after
            // 3 s, and keep trying a few times (backing off) before giving up
            if (now - planningSince > 400L) {
                if (replans < 5 && now >= replanAt) {
                    replans++;
                    replanAt = now + 400L * replans;
                    beginPath();
                    lastProgressAt = now;
                } else if (replans >= 5) {
                    fail("Baritone has no path");
                }
            }
        }
        if (now - lastProgressAt > 4_000L) {
            if (replans < 5) {
                replans++;
                lastProgressAt = now;
                beginPath();
                status = "Replanning";
            } else {
                fail("no progress");
            }
        }
        Vec3 ahead = lookAlongPath(baritone, player);
        // no point (end of the path, a warp): no look target - the camera stays where it is (an old
        // point kept here was passed at the end and turned the camera round in circles)
        look = ahead == null ? null : steadyInAir(player, calm(player, ahead));
        if (cameraFollows) cameraTick(baritone, player);
        return result;
    }

    private void beginPath() {
        IBaritone baritone = baritone();
        Minecraft mc = Minecraft.getInstance();
        if (baritone == null || goal == null || mc.player == null) return;
        configure();
        try {
            baritone.getCustomGoalProcess().setGoalAndPath(new GoalNear(goal, Math.max(0, radius)));
            activeWalk = this;
            result = PathEngine.Result.RUNNING;
            status = "Walking";
            planningSince = 0;
        } catch (RuntimeException e) {
            fail("Baritone error: " + e.getMessage());
        }
    }

    private void configure() {
        baritone.api.Settings s = BaritoneAPI.getSettings();
        s.randomLooking.value = 0.0;
        s.randomLooking113.value = 0.0;
        s.allowBreak.value = false;
        s.allowPlace.value = false;
        s.allowInventory.value = false;
        s.antiCheatCompatibility.value = true;
        // walking: Baritone turns the real camera (= what the server sees); combat: the camera is
        // ours (it aims at the mob) and the server gets Baritone's walking rotation
        s.freeLook.value = !cameraFollows;
        // Baritone plans the warp moves; BaritoneWarpExecutor only performs the AOTV click.
        s.allowTeleportMoves.value = warps;
        s.allowEtherwarpMoves.value = warps && AotvAssist.etherwarpAllowed()
                && pingplus.voicechat.client.PlayerSettings.miningBotEtherwarp;
        PathfinderTuning.apply(s, false);
        if (cameraFollows) {
            // the turn speed of the walking view (setting in degrees per second)
            s.maxYawChangePerTick.value = (float) Math.clamp(PathfinderConfig.get().pathTurnDegPerSec / 20.0, 1.0, 60.0);
        }
    }

    private boolean inGoal(LocalPlayer player) {
        if (goal == null) return true;
        BlockPos feet = pingplus.voicechat.client.FollowFeature.arrivalCell(player, this);
        double dy = feet.getY() - goal.getY();
        double dx = feet.getX() - goal.getX();
        double dz = feet.getZ() - goal.getZ();
        int r = Math.max(0, radius);
        if (r <= 0) return dx == 0 && dy == 0 && dz == 0;
        return dx * dx + dy * dy + dz * dz <= r * r;
    }

    /**
     * Where the camera looks while walking: a point on the path ahead - continuous along the
     * path, not jumping from block to block - at head height above the path's floor there. On flat
     * ground that is a level look straight down the path; up a slope or before a drop the floor
     * there is higher or lower and the view follows (calmly, see {@link #steadyInAir}). Faster =
     * further ahead, so single-block zig-zags do not swing the view.
     */
    private static Vec3 lookAlongPath(IBaritone baritone, LocalPlayer player) {
        baritone.api.pathing.path.IPathExecutor executor = baritone.getPathingBehavior().getCurrent();
        if (executor == null || executor.getPath() == null) return null;
        List<BetterBlockPos> positions = executor.getPath().positions();
        if (positions.isEmpty()) return null;
        Vec3 v = player.getDeltaMovement();
        double speed = Math.hypot(v.x, v.z);
        // the player looks at the floor ~6 blocks ahead (15 degrees down at SkyBlock speed)
        double ahead = Math.clamp(4.5 + speed * 2.5, 4.0, 8.0);
        Vec3 p = MovementStyle.pointAlongPath(positions, executor.getPosition() + 1, player.position(), ahead);
        if (p == null || Math.hypot(p.x - player.getX(), p.z - player.getZ()) < 1.5) return null;
        return new Vec3(p.x, p.y, p.z); // the path's floor there (slopes and drops follow)
    }

    /**
     * Walking with the camera = Baritone's rotation: the pitch is ours (head height along the
     * path, calm in the air), the yaw Baritone's; the camera glides to next tick's rotation.
     */
    private void cameraTick(IBaritone b, LocalPlayer player) {
        baritone.behavior.LookBehavior.walkPitch = look == null ? Float.NaN
                : (float) Math.toDegrees(-Math.atan2(look.y - player.getEyeY(),
                Math.max(0.5, Math.hypot(look.x - player.getX(), look.z - player.getZ()))));
        if (AotvAssist.isBusy() || !(b.getLookBehavior() instanceof baritone.behavior.LookBehavior lb)) {
            BaritoneCamera.stop();
            return;
        }
        lb.predictNextRotation().ifPresentOrElse(
                r -> BaritoneCamera.record(player, r.getYaw(), r.getPitch()),
                BaritoneCamera::stop);
    }

    /** The calm walking yaw (see {@link #calm}). */
    private Float calmYaw;

    /**
     * Calm view direction: small left/right swings of the point ahead (zig-zags, diagonal steps,
     * the path wobbling around blocks) are damped hard, real turns are followed smoothly. The
     * camera only shows the walk (Baritone steers with its own rotation).
     */
    private Vec3 calm(LocalPlayer player, Vec3 point) {
        if (point == null) {
            calmYaw = null;
            return null;
        }
        double dx = point.x - player.getX(), dz = point.z - player.getZ();
        double flat = Math.hypot(dx, dz);
        float want = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        if (calmYaw == null) {
            calmYaw = want;
        } else {
            float delta = net.minecraft.util.Mth.wrapDegrees(want - calmYaw);
            float step = Math.abs(delta) > 50f
                    ? Math.clamp(delta * 0.3f, -12f, 12f)   // a real corner: turn with it
                    : Math.clamp(delta * 0.12f, -2.5f, 2.5f); // a wobble: hardly move
            calmYaw = calmYaw + step;
        }
        double rad = Math.toRadians(calmYaw + 90.0);
        return new Vec3(player.getX() + Math.cos(rad) * flat, point.y, player.getZ() + Math.sin(rad) * flat);
    }

    /** Pitch towards the look point when we left the ground (null on the ground). */
    private Float airPitch;
    /** The calm pitch of the walking view (rate limited). */
    private Float walkPitch;

    /**
     * In the air the look point stays at the pitch of the take-off; only the direction follows the
     * path. A Jump Boost jump lifts the eyes 4 blocks over the path, and the point 2-5 blocks ahead
     * switched from block to block: the camera went up, down, up by 20-30 degrees a tick
     * (path recorder, combat runs: 36 such jumps in 50 s).
     */
    private Vec3 steadyInAir(LocalPlayer player, Vec3 point) {
        if (point == null) return null;
        double dx = point.x - player.getX(), dz = point.z - player.getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);
        if (flat < 0.3) return point;
        float wanted = (float) Math.toDegrees(-Math.atan2(point.y - player.getEyeY(), flat));
        if (player.onGround() || player.isInWater() || player.onClimbable()) {
            // on the ground: the view follows slopes and steps, but calmly - at most 4 degrees a
            // tick and within -30..25 (path recorder: Ascend steps flipped the pitch 20-44 degrees
            // up and down within two ticks)
            float target = Math.clamp(wanted, -25f, 20f);
            float from = walkPitch == null ? target : walkPitch;
            walkPitch = from + Math.clamp(target - from, -3f, 3f);
            airPitch = walkPitch;
        } else if (airPitch != null) {
            walkPitch = airPitch; // in the air: the pitch of the take-off stays
        } else {
            return point;
        }
        double y = player.getEyeY() - Math.tan(Math.toRadians(walkPitch)) * flat;
        return new Vec3(point.x, y, point.z);
    }

    public Vec3 lookPoint() {
        return cameraFollows ? null : look; // walking: Baritone turns the camera itself
    }

    public boolean aimingWarp() {
        return AotvAssist.isBusy();
    }

    public double warpAimSpeedDegPerSecond() {
        return PathfinderConfig.get().teleportRotationSpeed;
    }

    public String status() {
        return status;
    }

    public boolean busy() {
        return goal != null && result != PathEngine.Result.IDLE
                && result != PathEngine.Result.ARRIVED && result != PathEngine.Result.FAILED;
    }

    /** Compatibility with the old key-driven walker: Baritone owns the keys. */
    public void releaseKeys(Minecraft mc) {
    }

    public void stop() {
        if (activeWalk == this) activeWalk = null;
        corrections = 0;
        recovering = false;
        if (cameraFollows) {
            BaritoneCamera.stop();
            baritone.behavior.LookBehavior.walkPitch = Float.NaN;
        }
        IBaritone baritone = baritone();
        if (baritone != null) {
            try {
                baritone.getCustomGoalProcess().onLostControl();
                baritone.getPathingBehavior().cancelEverything();
            } catch (RuntimeException ignored) {
            }
        }
        goal = null;
        radius = 0;
        warps = false;
        result = PathEngine.Result.IDLE;
        status = "";
        look = null;

        planningSince = 0;
        replans = 0;
        brakeTicks = 0;
        releaseBrake(Minecraft.getInstance()); // held brake keys carried the player away after the walk
    }

    private int brakeTicks;
    private boolean braking;
    private int rewalks;
    /** Sneaking back onto the goal block from the edge behind it. */
    private boolean steppingBack;

    /**
     * Stopping on an exact goal: let go of every direction key and sneak. Ground friction stops
     * the slide (~0.7 blocks at SkyBlock speed) and vanilla sneaking never steps off a block edge.
     * Counter keys were relative to the camera, which was still turning at the end of the path:
     * the "brake" pushed sideways off the last block (speed course, dead end).
     */
    private void brake(Minecraft mc, LocalPlayer player, Vec3 v) {
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        SneakControl.hold("walk");
        braking = true;
    }

    /** No block under the middle of the feet (standing on an edge only thanks to sneaking). */
    private static boolean overhanging(Minecraft mc, LocalPlayer player) {
        BlockPos below = BlockPos.containing(player.getX(), player.getY() - 0.2, player.getZ());
        return mc.level.getBlockState(below).getCollisionShape(mc.level, below).isEmpty();
    }

    private void releaseBrake(Minecraft mc) {
        if (!braking) return;
        mc.options.keyDown.setDown(false);
        mc.options.keyUp.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        SneakControl.release("walk"); // stays down at least half a second, then goes
        braking = false;
        steppingBack = false;
    }

    static void onPositionCorrection(Minecraft mc, Vec3 before) {
        BaritoneWalk walk = activeWalk;
        LocalPlayer player = mc.player;
        if (walk == null || !walk.busy() || player == null || player.position().distanceToSqr(before) < 0.25 * 0.25) {
            return;
        }
        if (AotvAssist.isExpectedArrival(player)) return;

        IBaritone baritone = baritone();
        if (baritone == null) return;
        baritone.getPathingBehavior().forceCancel();
        baritone.getInputOverrideHandler().clearAllKeys();
        AotvAssist.cancelUnexpectedArrival(mc, player, baritone);
        walk.releaseBrake(mc);
        walk.look = null;
        if (walk.cameraFollows) BaritoneCamera.stop();
        if (++walk.corrections > 1) {
            walk.fail("repeated server position corrections");
            return;
        }
        walk.recovering = true;
        walk.result = PathEngine.Result.PLANNING;
        walk.status = "Waiting for a stable position after server correction";
        walk.lastProgressAt = com.coflnet.pathing.sim.SimClock.millis();
    }

    private void stopBaritone() {
        IBaritone baritone = baritone();
        if (baritone == null) return;
        try {
            if (baritone.getPathingBehavior().isPathing()) baritone.getPathingBehavior().cancelEverything();
        } catch (RuntimeException ignored) {
        }
    }

    private void arrive() {
        if (cameraFollows) {
            BaritoneCamera.stop();
            baritone.behavior.LookBehavior.walkPitch = Float.NaN;
        }
        releaseBrake(Minecraft.getInstance());
        look = null;
        result = PathEngine.Result.ARRIVED;
        status = "Arrived";
        IBaritone baritone = baritone();
        if (baritone != null) {
            try {
                baritone.getCustomGoalProcess().onLostControl();
                baritone.getPathingBehavior().cancelEverything();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void fail(String why) {
        if (activeWalk == this) activeWalk = null;
        recovering = false;
        if (cameraFollows) {
            BaritoneCamera.stop();
            baritone.behavior.LookBehavior.walkPitch = Float.NaN;
        }
        releaseBrake(Minecraft.getInstance());
        result = PathEngine.Result.FAILED;
        status = "No way: " + why;
        try {
            IBaritone b = baritone();
            LocalPlayer player = Minecraft.getInstance().player;
            System.out.println("[BaritoneWalk] FAIL " + why + " goal=" + goal
                    + " at=" + (player == null ? "null" : player.position())
                    + " path=" + (b == null ? "null" : b.getPathingBehavior().getPath().orElse(null))
                    + " inProgress=" + (b == null ? "null" : b.getPathingBehavior().getInProgress().isPresent())
                    + " jump=" + BaritoneAPI.getSettings().jumpHeight.value
                    + " jumpPenalty=" + BaritoneAPI.getSettings().jumpPenalty.value
                    + " parkour=" + BaritoneAPI.getSettings().allowParkour.value);
        } catch (RuntimeException e) {
            System.out.println("[BaritoneWalk] diag error: " + e);
        }
    }

    private Vec3 playerPos() {
        LocalPlayer player = Minecraft.getInstance().player;
        return player == null ? Vec3.ZERO : player.position();
    }

    public static IBaritone baritone() {
        try {
            return BaritoneAPI.getProvider().getPrimaryBaritone();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
