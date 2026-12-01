package com.coflnet.pathing;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.path.IPathExecutor;
import baritone.api.process.IBaritoneProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.utils.BetterBlockPos;
import baritone.api.utils.Rotation;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.phys.Vec3;
import pingplus.voicechat.client.etherwarp.EtherwarpHelper;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The pathfinder's three stages, in this order - only the ones switched on (Pathfinder tab,
 * AOTV mode) take part:
 * <ol>
 *   <li><b>Etherwarp</b>: up to three warps onto visible blocks, for goals that are hard to walk
 *       to (a ledge, a single block in a wall, out of a cave).</li>
 *   <li><b>Teleport</b>: AOTV right click, 12 blocks along the look; for long straight ways,
 *       over rough ground after a jump, and straight down onto the floor while falling.</li>
 *   <li><b>Walking</b> with Baritone - always, whenever no warp saves enough time.</li>
 * </ol>
 * {@link WarpPlanner} compares all of them in ticks (a warp costs its time plus an extra for
 * the mana). While a warp runs Baritone is paused by a high-priority process; the camera turns
 * smoothly to every warp direction first. The lowballer never warps.
 */
public final class AotvAssist {

    public enum Mode { OFF, TELEPORT, ETHERWARP, BOTH }

    private enum Step { IDLE, PREPARE, JUMP, AIM, USE, WAIT }

    private static final String ID_AOTE = "ASPECT_OF_THE_END";
    private static final String ID_AOTV = "ASPECT_OF_THE_VOID";
    /** Without a path for this long Baritone counts as stuck: walking is then very expensive. */
    private static final long NO_PATH_STUCK_MS = 1_500L;

    private static Step step = Step.IDLE;
    private static List<WarpPlanner.Hop> route = List.of();
    private static int hopIndex;
    private static int slot = -1;
    private static int stepTicks;
    private static int previousSlot = -1;
    private static boolean sneakOwned;
    private static boolean jumpOwned;
    private static Vec3 startPos;
    private static double jumpStartY;
    private static long cooldownUntil;
    private static int evaluateCounter;
    private static IBaritone registeredOn;
    private static int warps;
    private static long noPathSince;
    private static int alignedTicks;
    private static long lastFrameNanos;
    /** Teleports done in a row without walking in between (each one re-planned). */
    private static int chain;
    /** The current route was planned in the air (cutting a jump short): stale once we land. */
    private static boolean plannedInAir;
    private static boolean wasOnGround = true;
    /** Etherwarp: times the aim was refined after the last check before firing failed. */
    private static int fireRetries;
    private static int useAttempts;
    private static int etherCounter;
    private static boolean forwardOwned;
    private static int teleportReach = 12;
    private static long lastSlowPlanLogAt;
    private static double lastPlanMs;
    private static double planMsAverage;
    private static int slowPlanPenalty;
    private static long planStatsAt;
    private static String lastWarpPlanLog = "";
    private static long lastWarpPlanLogAt;
    /** Ticks an in-air teleport needs to turn and fire; the plan starts from there. */
    private static final int AIR_AIM_TICKS = 3;
    private static WalkSearch walkCache;
    private static List<BlockPos> walkCacheCenters = List.of();
    private static long walkCacheAt;
    private static net.minecraft.world.level.Level walkCacheLevel;

    /** Holds Baritone still while a warp is in progress. */
    private static final IBaritoneProcess PAUSE = new IBaritoneProcess() {
        @Override
        public boolean isActive() {
            return step != Step.IDLE;
        }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }

        @Override
        public boolean isTemporary() {
            return true;
        }

        @Override
        public void onLostControl() {
        }

        @Override
        public double priority() {
            return 1_000.0;
        }

        @Override
        public String displayName0() {
            return "AOTV warp";
        }
    };

    /** Set by the Commission Bot: warp much more often (scales the minimum gain), or never. */
    private static volatile double gainScale = 1.0;
    private static volatile double teleportCostScale = 1.0;
    private static volatile boolean forceBoth;
    private static volatile boolean suppressed;
    private static volatile boolean etherwarpAllowed = true;

    private AotvAssist() {
    }

    /**
     * Warp eagerness for another bot. {@code gain} below 1 = warp even for small savings,
     * {@code both} = teleport and etherwarp even when the Pathfinder tab says OFF.
     */
    public static void setBias(double gain, double teleportCost, boolean both) {
        gainScale = Math.clamp(gain, 0.05, 1.0);
        teleportCostScale = Math.clamp(teleportCost, 0.0, 1.0);
        forceBoth = both;
    }

    public static void clearBias() {
        gainScale = 1.0;
        teleportCostScale = 1.0;
        forceBoth = false;
        suppressed = false;
        etherwarpAllowed = true;
    }

    /** Mining setting: off = no etherwarp planning (teleports stay available). */
    public static void setEtherwarpAllowed(boolean on) {
        etherwarpAllowed = on;
    }

    public static boolean etherwarpAllowed() {
        var player = Minecraft.getInstance().player;
        return (player == null || !player.isInLava()) && etherwarpAllowed && com.coflnet.pathing.sim.SimClock.millis() >= etherwarpPausedUntil;
    }

    /**
     * An etherwarp that did not fire (the ray no longer hits its block) pauses all etherwarps for a
     * while: Baritone planned the same warp again and again from the Forge start and the bot never
     * walked off (Mines log: 3x "Warp verworfen", then OSCILLATION at MovementWarp, then the
     * Commission Bot gave up).
     */
    private static volatile long etherwarpPausedUntil;

    private static void pauseEtherwarps(String why) {
        etherwarpPausedUntil = com.coflnet.pathing.sim.SimClock.millis() + 30_000L;
        // Baritone re-plans on its own on the way (not through the walk's settings): switch the
        // moves off right here, the walk switches them on again when the pause is over
        try {
            baritone.api.BaritoneAPI.getSettings().allowEtherwarpMoves.value = false;
        } catch (RuntimeException ignored) {
        }
        System.out.println("[Pathfinder] etherwarps paused for 30 s (" + why + ") - walking instead");
    }

    /** The eye the server uses for an etherwarp: the player sneaks for it. */
    private static Vec3 etherEye(LocalPlayer player) {
        return player.position().add(0, WarpPlanner.SNEAK_EYE, 0);
    }

    /** No automatic warps while set (Combat for the Commission Bot walks only). */
    public static void suppress(boolean on) {
        suppressed = on;
        if (on && step != Step.IDLE) {
            abort(Minecraft.getInstance());
        }
    }

    /**
     * Runs a warp route chosen by another bot (the miner: teleport down, etherwarp up). Returns
     * false when a warp is already running or the item is missing.
     */
    public static boolean execute(List<WarpPlanner.Hop> hops) {
        return execute(hops, false);
    }

    /**
     * Like {@link #execute(List)}; {@code keepItem} leaves the AOTV in the hand afterwards (the
     * next warp of a chain comes right after: no swapping back and forth).
     */
    public static boolean execute(List<WarpPlanner.Hop> hops, boolean keepItem) {
        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        if (player == null || hops == null || hops.isEmpty() || step != Step.IDLE
                || com.coflnet.failsafe.Failsafe.slotFrozen()) {
            return false;
        }
        boolean ether = hops.get(0).kind() == WarpPlanner.Kind.ETHERWARP;
        if ((ether && player.isInLava()) || hotbarSlot(player, ether) < 0) {
            return false;
        }
        cooldownUntil = 0;
        keepSlot = keepItem;
        start(client, player, new WarpPlanner.Route(List.copyOf(hops), 0, 0));
        external = true;
        return true;
    }

    private static boolean forcedNoPath;
    /** PREPARE: the warp item was already in the hand. */
    private static boolean slotWasReady;
    /**
     * The route came from another bot (Baritone's warp move, the miner): after it no teleports of
     * our own. Chaining our own plan after Baritone's teleport took the bot off Baritone's path,
     * which then planned again - the stop after every teleport.
     */
    private static boolean external;
    private static volatile long lastWarpAt;

    /** When our last AOTV / etherwarp went off (the fail-safe knows the teleport is ours). */
    public static long lastWarpAt() {
        return lastWarpAt;
    }
    /** Leave the warp item selected when the current route ends (set per route). */
    private static boolean keepSlot;
    /**
     * After a teleport the old item comes back only after a short quiet moment: Baritone's warp
     * chains swapped AOTV -> sword -> AOTV between every two teleports (slot flicker, 2 extra
     * ticks per teleport).
     */
    private static int restoreSlot = -1;
    private static int restoreFromSlot = -1;
    private static long restoreAt;

    /**
     * Another bot found no walking way to {@code goal}: plan a teleport / etherwarp route there
     * right now (as if walking were impossible) and start it. False when no warp gets closer.
     */
    public static boolean warpToward(Goal goal) {
        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        IBaritone baritone;
        try {
            baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        } catch (RuntimeException e) {
            return false;
        }
        if (player == null || client.level == null || baritone == null || goal == null || step != Step.IDLE
                || suppressed || !player.onGround()) {
            return false;
        }
        Mode mode = forceBoth ? Mode.BOTH : mode();
        if (mode == Mode.OFF) {
            return false;
        }
        Optional<WarpPlanner.Route> found;
        forcedNoPath = true;
        try {
            found = plan(client, player, baritone, goal, mode, false, true);
        } finally {
            forcedNoPath = false;
        }
        found.ifPresent(r -> start(client, player, r));
        return found.isPresent();
    }

    /** The reach of the teleport item in the hotbar (12 for an AOTV), -1 without one. */
    public static int teleportReach(LocalPlayer player) {
        int slot = hotbarSlot(player, false);
        if (slot < 0) {
            return -1;
        }
        return teleportBlocks(player.getInventory().getItem(slot), PathfinderConfig.get().aotvTeleportBlocks);
    }

    /** Hotbar slot of the AOTV (etherwarp: an item that can etherwarp), -1 without one. */
    public static int warpItemSlot(LocalPlayer player, boolean etherwarp) {
        return hotbarSlot(player, etherwarp);
    }

    /** Another bot clicked an AOTV itself (recorded routes): the fail-safe knows the teleport is ours. */
    public static void markOwnWarp() {
        lastWarpAt = com.coflnet.pathing.sim.SimClock.millis();
    }

    /** True when the hotbar holds an item that can etherwarp. */
    public static boolean canEtherwarp(LocalPlayer player) {
        return !player.isInLava() && hotbarSlot(player, true) >= 0;
    }

    /** True while aiming/warping: other camera control must stay out. */
    public static boolean isBusy() {
        return step != Step.IDLE;
    }

    static boolean isExpectedArrival(LocalPlayer player) {
        WarpPlanner.Hop current = hop();
        return step == Step.WAIT && current != null && player.position().closerThan(current.landing(), 2.0);
    }

    static void cancelUnexpectedArrival(Minecraft client, LocalPlayer player, IBaritone baritone) {
        if (isBusy()) finish(client, player, baritone, false);
    }

    public static int warps() {
        return warps;
    }

    public static Mode mode() {
        try {
            return Mode.valueOf(PathfinderConfig.get().aotvMode.toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            return Mode.OFF;
        }
    }

    private static boolean etherwarpOn(Mode mode) {
        return mode == Mode.ETHERWARP || mode == Mode.BOTH;
    }

    private static boolean teleportOn(Mode mode) {
        return mode == Mode.TELEPORT || mode == Mode.BOTH;
    }

    // ================================================================ planning

    /** Called every client tick by {@link PathfinderSystem}. */
    static void tick(Minecraft client, IBaritone baritone) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || baritone == null) {
            abort(client);
            return;
        }
        if (registeredOn != baritone) {
            baritone.getPathingControlManager().registerProcess(PAUSE);
            registeredOn = baritone;
        }
        if (step != Step.IDLE) {
            if (client.gui.screen() != null || com.coflnet.lowballing.LowballingMod.isRunning()) {
                abort(client);
                return;
            }
            runStep(client, player, baritone);
            return;
        }
        if (restoreSlot >= 0 && com.coflnet.pathing.sim.SimClock.millis() >= restoreAt) {
            // no further teleport came: back to the item from before (only if nobody changed it)
            if (player.getInventory().getSelectedSlot() == restoreFromSlot) {
                player.getInventory().setSelectedSlot(restoreSlot);
            }
            restoreSlot = -1;
        }
        Goal goal = baritone.getPathingBehavior().getGoal();
        boolean botWalking = goal != null && baritone.getPathingControlManager().mostRecentInControl()
                .filter(process -> process != PAUSE && process != baritone.getFollowProcess()
                        && !(process instanceof PlayerFollowProcess)).isPresent();
        long now = com.coflnet.pathing.sim.SimClock.millis();
        if (!botWalking || baritone.getPathingBehavior().hasPath()) {
            noPathSince = 0;
        } else if (noPathSince == 0) {
            noPathSince = now;
        }
        Mode mode = forceBoth ? Mode.BOTH : mode();
        if (suppressed || com.coflnet.failsafe.Failsafe.slotFrozen() || mode == Mode.OFF || !botWalking || now < cooldownUntil || client.gui.screen() != null
                // the lowballer always walks: no AOTV, no etherwarp
                || com.coflnet.lowballing.LowballingMod.isRunning()) {
            chain = 0;
            return;
        }
        // In the air (a jump - with Jump Boost 20+ ticks - or a drop): check often, a teleport
        // can cut the flight short. On the ground every half second is enough.
        boolean inAir = !player.onGround() && !player.onClimbable()
                && airTicksLeft(client, player) >= 6;
        // Every jump: check the teleport stage right at take-off - the earlier the teleport,
        // the more of the (Jump Boost) flight it saves.
        boolean takeOff = inAir && wasOnGround && player.getDeltaMovement().y > 0.2;
        wasOnGround = player.onGround();
        // If the warp check itself gets expensive (walk search, many raycasts), check less often:
        // the repeated planning on the client thread was the stutter right before a teleport.
        // (combat chases replan all the time: there every warp check costs a frame)
        boolean combat = pingplus.voicechat.client.FollowFeature.isBorrowed()
                || pingplus.voicechat.client.PlayerSettings.combatEnabled;
        int every = (inAir ? 2 : combat ? 8 : 4) + slowPlanPenalty;
        if ((!takeOff && ++evaluateCounter % every != 0) || (!player.onGround() && !inAir)
                || player.isInWater() || player.isInLava()) {
            return;
        }
        // the teleport check is cheap: every 4 ticks on the ground; the etherwarp search only
        // every third time
        boolean withEther = player.onGround() && ++etherCounter % 3 == 0 && !combat
                && etherwarpAllowed();
        long planAt = com.coflnet.pathing.sim.SimClock.nanos();
        Optional<WarpPlanner.Route> found = plan(client, player, baritone, goal, mode, false, withEther);
        lastPlanMs = (com.coflnet.pathing.sim.SimClock.nanos() - planAt) / 1_000_000.0;
        PathVisuals.onWarpSearch(lastPlanMs);
        planMsAverage = planMsAverage <= 0 ? lastPlanMs : planMsAverage * 0.9 + lastPlanMs * 0.1;
        if (lastPlanMs >= 20.0) {
            // 20-78 ms on the render thread = 1-5 missing frames: the camera "lag". Pause the
            // automatic warp checks for a moment instead of only checking a little less often.
            cooldownUntil = now + 2_500L;
        }
        if (lastPlanMs >= 10.0) {
            slowPlanPenalty = Math.min(16, slowPlanPenalty + (lastPlanMs >= 20.0 ? 3 : 1));
            if (now - lastSlowPlanLogAt > 1_500L) {
                lastSlowPlanLogAt = now;
                System.out.println(String.format(Locale.ROOT,
                        "[Pathfinder] warp plan slow: %.1f ms (client thread, %s%s), throttle +%d ticks",
                        lastPlanMs, inAir ? "in air" : "on ground", withEther ? ", etherwarp search" : "",
                        slowPlanPenalty));
            }
        } else if (lastPlanMs < 4.0) {
            slowPlanPenalty = Math.max(0, slowPlanPenalty - 1);
        }
        if (now - planStatsAt > 10_000L && planMsAverage > 3.0) {
            planStatsAt = now;
            System.out.println(String.format(Locale.ROOT,
                    "[Pathfinder] warp planning avg %.1f ms, throttle +%d ticks (cached walk search)",
                    planMsAverage, slowPlanPenalty));
        }
        found.ifPresent(r -> start(client, player, r));
    }

    private static Optional<WarpPlanner.Route> plan(Minecraft client, LocalPlayer player, IBaritone baritone,
                                                    Goal goal, Mode mode, boolean chained, boolean withEther) {
        PathfinderConfig config = PathfinderConfig.get();
        WarpPlanner.Context c = new WarpPlanner.Context();
        c.level = client.level;
        c.feet = player.position();
        c.eye = player.getEyePosition();
        c.yaw = player.getYRot();
        c.pitch = player.getXRot();
        c.onGround = player.onGround();
        c.verticalSpeed = player.getDeltaMovement().y;
        c.airTicksLeft = c.onGround ? 0 : airTicksLeft(client, player);
        if (!c.onGround) {
            // In the air the player keeps flying while the camera turns: plan from where he
            // will be when the teleport fires, not from where he is now (the ray then went into
            // the ground: "There are blocks in the way!").
            Vec3 ahead = predictFlight(player, AIR_AIM_TICKS);
            c.eye = ahead.add(0, player.getEyePosition().y - player.getY(), 0);
            c.feet = ahead;
            c.airTicksLeft = Math.max(0, c.airTicksLeft - AIR_AIM_TICKS);
        }
        c.goal = goal;
        PlayerMovementStats stats = PathfinderTuning.stats();
        c.speedFactor = Math.clamp(0.1 / Math.max(0.02, stats.speed()), 0.15, 1.5);
        c.jumpHeight = stats.jumpHeight();
        // one jump in the walking search: the air time of a jump onto a block (25+ ticks with
        // strong Jump Boost) minus the walking part that is counted anyway
        c.jumpTicks = Math.max(3.0, PlayerMovementStats.airTicksOntoBlock(stats.jumpVelocity(), stats.gravity()) - 3.0);
        c.turnSpeed = turnSpeed();
        c.maxChain = config.etherwarpMaxChain;
        c.etherwarpExtraTicks = config.etherwarpCostTicks;
        c.teleportExtraTicks = config.teleportCostTicks * teleportCostScale;
        // Hard part ahead (gap, 1-block corridor, jump after jump): walking it may fail and get
        // stuck, so walking counts more expensive and an etherwarp over it cheaper.
        double difficulty = PathDifficulty.level();
        c.walkRisk = 1.0 + difficulty;
        c.etherwarpExtraTicks *= 1.0 - 0.6 * difficulty;

        // Reuse the walking search (its block reads and answers) while the goal stays put:
        // a landing spot that can not reach the goal costs the full search every time.
        List<BlockPos> centers = WarpPlanner.goalCenters(goal);
        long nowMs = com.coflnet.pathing.sim.SimClock.millis();
        if (walkCache == null || !centers.equals(walkCacheCenters) || nowMs - walkCacheAt > 3_000L
                || walkCacheLevel != client.level) {
            walkCache = WarpPlanner.newWalk(c);
            walkCacheCenters = centers;
            walkCacheAt = nowMs;
            walkCacheLevel = client.level;
        }
        c.walk = walkCache;

        IPathExecutor executor = baritone.getPathingBehavior().getCurrent();
        IPath path = executor == null ? null : executor.getPath();
        if (path != null && !chained) {
            int from = Math.max(0, executor.getPosition());
            List<BetterBlockPos> positions = path.positions();
            c.path = from < positions.size() ? positions.subList(from, positions.size()) : List.of();
            BlockPos end = path.getDest();
            c.walkVanillaTicks = path.ticksRemainingFrom(from)
                    + (goal.isInGoal(end) ? 0 : WarpPlanner.walkTicks(c, end));
        } else if (chained) {
            if (path != null) {
                c.path = path.positions();
            }
            c.walkVanillaTicks = WarpPlanner.walkTicks(c, player.blockPosition());
        } else if (forcedNoPath || noPathSince > 0 && com.coflnet.pathing.sim.SimClock.millis() - noPathSince > NO_PATH_STUCK_MS) {
            // Baritone finds no way (a ledge, a hole in a wall): walking is not an option
            c.walkVanillaTicks = WarpPlanner.walkTicks(c, player.blockPosition()) * 2.0 + 200.0;
        } else {
            return Optional.empty(); // still planning the first path
        }
        if (c.walkVanillaTicks <= 0) {
            return Optional.empty();
        }
        double minSaving = Math.max(6.0 * gainScale, config.aotvMinGain * 3.6 * c.speedFactor * gainScale);
        if (!c.onGround) {
            // cutting a running jump short: every saved tick of flight counts
            minSaving *= 0.5;
        }

        WarpPlanner.Route best = null;
        int etherSlot = hotbarSlot(player, true);
        if (withEther && etherwarpAllowed && etherwarpOn(mode) && etherSlot >= 0 && c.onGround) {
            best = better(best, WarpPlanner.etherwarp(c), minSaving, 0.15 * gainScale);
        }
        int teleSlot = hotbarSlot(player, false);
        if (teleportOn(mode) && teleSlot >= 0) {
            ItemStack item = player.getInventory().getItem(teleSlot);
            c.teleportReach = teleportBlocks(item, config.aotvTeleportBlocks);
            teleportReach = c.teleportReach;
            best = better(best, WarpPlanner.teleport(c), minSaving, c.onGround ? 0.15 * gainScale : 0.0);
        }
        if (best != null) {
            WarpPlanner.Hop first = best.hops().get(0);
            String text = "[Pathfinder] Warp-Plan: " + best.hops().size() + "x "
                    + first.kind() + (first.jumpFirst() ? " (nach Sprung)" : "")
                    + (c.onGround ? "" : " (in der Luft)") + String.format(Locale.ROOT,
                    " %.0f statt %.0f Ticks, von %.1f %.1f %.1f nach %.1f %.1f %.1f",
                    best.ticks(), best.walkTicks(), c.feet.x, c.feet.y, c.feet.z,
                    best.hops().get(best.hops().size() - 1).landing().x,
                    best.hops().get(best.hops().size() - 1).landing().y,
                    best.hops().get(best.hops().size() - 1).landing().z);
            long planNow = com.coflnet.pathing.sim.SimClock.millis();
            // The same route is re-found every few ticks while walking: one line is enough.
            if (!text.equals(lastWarpPlanLog) || planNow - lastWarpPlanLogAt > 2_000L) {
                lastWarpPlanLog = text;
                lastWarpPlanLogAt = planNow;
                System.out.println(text);
            }
        }
        return Optional.ofNullable(best);
    }

    /** Where the feet will be in {@code ticks} ticks of free flight (gravity, air drag). */
    static Vec3 predictFlight(LocalPlayer player, int ticks) {
        Vec3 pos = player.position();
        Vec3 v = player.getDeltaMovement();
        double gravity = PathfinderTuning.stats().gravity();
        double x = pos.x, y = pos.y, z = pos.z;
        double vx = v.x, vy = v.y, vz = v.z;
        for (int i = 0; i < ticks; i++) {
            x += vx;
            y += vy;
            z += vz;
            vy = (vy - gravity) * 0.98;
            vx *= 0.91;
            vz *= 0.91;
        }
        return new Vec3(x, y, z);
    }

    /** Ticks until the player lands, simulated from the vertical speed and the floor below. */
    static double airTicksLeft(Minecraft client, LocalPlayer player) {
        if (player.onGround()) {
            return 0;
        }
        BlockPos feet = player.blockPosition();
        double floor = Double.NaN;
        for (int i = 0; i <= 40; i++) {
            BlockPos below = feet.below(i);
            if (!client.level.getBlockState(below).getCollisionShape(client.level, below).isEmpty()) {
                floor = below.getY() + 1.0;
                break;
            }
        }
        if (Double.isNaN(floor)) {
            return 0; // nothing below within reach: no teleport "down onto the floor"
        }
        double y = player.getY();
        double v = player.getDeltaMovement().y;
        double gravity = PathfinderTuning.stats().gravity();
        for (int tick = 1; tick < 120; tick++) {
            y += v;
            v = (v - gravity) * 0.98;
            if (y <= floor) {
                return tick;
            }
        }
        return 120;
    }

    private static WarpPlanner.Route better(WarpPlanner.Route current, Optional<WarpPlanner.Route> candidate,
                                            double minSaving, double relative) {
        if (candidate.isEmpty()) {
            return current;
        }
        WarpPlanner.Route r = candidate.get();
        // clearly cheaper than walking: a fixed minimum and (on the ground) 15 % of the walk
        if (r.saving() < minSaving || r.saving() < r.walkTicks() * relative) {
            return current;
        }
        return current == null || r.ticks() < current.ticks() ? r : current;
    }

    // ================================================================ execution

    private static void start(Minecraft client, LocalPlayer player, WarpPlanner.Route r) {
        external = false;
        plannedInAir = !player.onGround();
        fireRetries = 0;
        useAttempts = 0;
        baritone.behavior.LookBehavior.suspendSmoothing = true;
        route = r.hops();
        hopIndex = 0;
        if (previousSlot < 0) {
            // a teleport right after the last one: the item from before the chain comes back later
            previousSlot = restoreSlot >= 0 && restoreFromSlot == player.getInventory().getSelectedSlot()
                    ? restoreSlot : player.getInventory().getSelectedSlot();
        }
        restoreSlot = -1;
        next(Step.PREPARE);
    }

    private static WarpPlanner.Hop hop() {
        return hopIndex < route.size() ? route.get(hopIndex) : null;
    }

    private static void runStep(Minecraft client, LocalPlayer player, IBaritone baritone) {
        var current = hop();
        if (step != Step.WAIT && current != null && current.kind() == WarpPlanner.Kind.ETHERWARP && player.isInLava()) {
            cancelQuietly(client, player, baritone);
            return;
        }
        if (current != null && current.kind() == WarpPlanner.Kind.TELEPORT && current.dir() != null
                && (step == Step.PREPARE && stepTicks == 1 || step == Step.USE && fireRetries < 2
                && !stillLands(client, baritone, player, current))) {
            var adjusted = WarpPlanner.fitTeleport(client.level, player.getEyePosition(), current.landing(),
                    current.dir(), teleportReach(player));
            if (adjusted != null && adjusted.dir().distanceToSqr(current.dir()) > 0.00001) {
                var hops = new java.util.ArrayList<>(route);
                hops.set(hopIndex, new WarpPlanner.Hop(current.kind(), adjusted.aim(), current.landing(),
                        current.jumpFirst(), adjusted.dir()));
                route = List.copyOf(hops);
                if (step == Step.USE) {
                    fireRetries++;
                    next(Step.AIM);
                    return;
                }
            }
        }
        advanceWarp(client, player, baritone);
    }

    private static void advanceWarp(Minecraft client, LocalPlayer player, IBaritone baritone) {
        WarpPlanner.Hop hop = hop();
        if (hop == null) {
            finish(client, player, baritone, true);
            return;
        }
        boolean ether = hop.kind() == WarpPlanner.Kind.ETHERWARP;
        stepTicks++;
        if (step != Step.WAIT) {
            steerServerRotation(baritone, player, hop);
            // Keep going while turning: Baritone is paused and let go of all keys, which
            // braked every jump mid-air ("something holds him back"). Not for etherwarp:
            // sneaking, and the target block is fixed anyway.
            // in the air only: on the ground walking on while turning just moved us off the plan
            holdForward(client, !ether && (!player.onGround() || walkOn(player, baritone, hop)));
        }
        switch (step) {
            case PREPARE -> {
                if (stepTicks == 1) {
                    useAttempts = 0;
                    slot = hotbarSlot(player, ether);
                    if (slot < 0) {
                        finish(client, player, baritone, false);
                        return;
                    }
                    slotWasReady = player.getInventory().getSelectedSlot() == slot;
                    player.getInventory().setSelectedSlot(slot);
                    setSneak(client, ether);
                    if (!ether && SneakControl.isDown()) SneakControl.releaseNow();
                }
                // the server needs a moment to see the new slot and the sneaking
                // etherwarp: the server needs the sneaking for sure before the warp.
                // A teleport also gets 2 ticks: one tick was sometimes too fast and the
                // first right-click was lost (the slot packet had not arrived yet).
                // AOTV already in the hand: aim at once (the slot packet is not needed)
                if (stepTicks >= (ether ? 4 : slotWasReady ? 1 : 2)) {
                    next(hop.jumpFirst() && player.onGround() ? Step.JUMP : Step.AIM);
                }
            }
            case JUMP -> {
                if (stepTicks == 1) {
                    jumpStartY = player.getY();
                    client.options.keyJump.setDown(true);
                    jumpOwned = true;
                } else if (stepTicks >= 3) {
                    releaseJump(client);
                    next(Step.AIM);
                }
            }
            case AIM -> {
                if (plannedInAir && player.onGround()) {
                    // landed before the turn was done: the jump is over, walk on
                    cancelQuietly(client, player, baritone);
                    return;
                }
                // The camera turns smoothly in frame(). Warp once it has been on target for a
                // moment, so the server has the exact direction too.
                // the camera AND what the server last got must point there: the teleport goes
                // where the server thinks we look
                float error = Math.max(aimError(player, hop), serverAimError(baritone, player, hop));
                boolean inAir = !player.onGround();
                // etherwarp has to hit one block exactly: steadier and more precise
                float tolerance = ether ? 0.2f : inAir ? 3.0f : 2.0f;
                int steady = ether ? 5 : 1;
                alignedTicks = error < tolerance ? alignedTicks + 1 : 0;
                boolean ready = alignedTicks >= steady;
                if (ether) {
                    // an etherwarp only standing still on the ground: sliding even a little moved the
                    // sneaking eye off the line to the block (the warp went past it)
                    double slide = Math.hypot(player.getDeltaMovement().x, player.getDeltaMovement().z);
                    ready &= (player.onGround() && slide < 0.01) || stepTicks >= 24;
                }
                if (hop.jumpFirst()) {
                    // teleport from the top of the jump; with strong Jump Boost already at
                    // 3.5 blocks (the planner assumes at most 4)
                    double risen = player.getY() - jumpStartY;
                    ready &= player.getDeltaMovement().y <= 0.05 || risen >= 3.5;
                }
                if (ready) {
                    next(Step.USE);
                } else if (stepTicks >= 30) {
                    // never warp in a direction we did not reach: the old timeout did exactly
                    // that and came out somewhere completely wrong
                    System.out.println("[Pathfinder] Warp abgebrochen: Ausrichtung nicht erreicht");
                    finish(client, player, baritone, false);
                }
            }
            case USE -> {
                // Never set the rotation instantly: if the smooth aim is not there yet, go back
                // to the AIM step (same human turn-rate limit) instead of snapping the camera.
                float error = Math.max(aimError(player, hop), serverAimError(baritone, player, hop));
                float tolerance = ether ? 0.2f : 3.0f;
                if (error > tolerance) {
                    System.out.println(String.format(Locale.ROOT,
                            "[Pathfinder] warp aim not ready (%.1f deg) - turning instead of snapping", error));
                    next(Step.AIM);
                    return;
                }
                if (!stillLands(client, baritone, player, hop)) {
                    if (ether && fireRetries < 2) {
                        // not quite on the block yet: aim again instead of giving the warp up
                        fireRetries++;
                        next(Step.AIM);
                        return;
                    }
                    // from where we are now this warp would not land where it should (fell
                    // further, walked on): better not fire than come out somewhere wrong
                    System.out.println("[Pathfinder] Warp verworfen: wuerde nicht mehr am Ziel landen");
                    if (ether) pauseEtherwarps("etherwarp would miss its block");
                    cancelQuietly(client, player, baritone);
                    return;
                }
                fireRetries = 0;
                // let go at the click: the momentum dies down in the ticks until the server moves
                // us, so we land without sliding on past the landing (fell off after teleports)
                holdForward(client, false);
                // Make sure the AOTV is still in the selected hand; a server slot change may
                // have swapped it between PREPARE and here.
                int currentSlot = hotbarSlot(player, ether);
                if (currentSlot < 0) {
                    System.out.println("[Pathfinder] AOTV/Etherwarp item missing before use");
                    cancelQuietly(client, player, baritone);
                    return;
                }
                if (currentSlot != player.getInventory().getSelectedSlot()) {
                    player.getInventory().setSelectedSlot(currentSlot);
                    return; // one tick for the server to see the slot
                }
                if (player.isUsingItem()) {
                    return; // still using another item: do not spam a second right-click
                }
                if (player.getCooldowns().isOnCooldown(player.getMainHandItem())) {
                    System.out.println("[Pathfinder] warp item on cooldown - skipping");
                    cancelQuietly(client, player, baritone);
                    return;
                }
                startPos = player.position();
                useAttempts++;
                net.minecraft.world.InteractionResult result = client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
                lastWarpAt = com.coflnet.pathing.sim.SimClock.millis();
                if (result == net.minecraft.world.InteractionResult.FAIL) {
                    System.out.println("[Pathfinder] right-click was rejected - retrying");
                    next(Step.AIM);
                    return;
                }
                next(Step.WAIT);
            }
            case WAIT -> {
                double moved = startPos == null ? 0 : player.position().distanceTo(startPos);
                boolean arrived = isExpectedArrival(player);
                // The click packet sometimes gets lost (lag / anticheat). One clean retry with
                // the same aim instead of abandoning the warp.
                // an etherwarp often comes back a few ticks later than a teleport: wait for it
                // (the camera stays) instead of turning to the path and back again
                int retryAfter = ether ? 16 : 8;
                int giveUpAfter = ether ? 30 : 12;
                if (moved <= 0.05 && stepTicks >= retryAfter && useAttempts < 2) {
                    System.out.println("[Pathfinder] right-click did not register - retrying ("
                            + useAttempts + "/2)");
                    next(Step.AIM);
                    return;
                }
                boolean reachedLanding = arrived && moved > 2.0 && RepathGate.playerSettled(player);
                if (reachedLanding || stepTicks >= giveUpAfter || !arrived && moved > 2.0 && stepTicks >= 3) {
                    if (!reachedLanding) {
                        finish(client, player, baritone, false);
                        return;
                    }
                    useAttempts = 0;
                    warps++;
                    hopIndex++;
                    if (hop() != null) {
                        next(Step.PREPARE);
                    } else {
                        afterRoute(client, player, baritone, hop);
                    }
                }
            }
            default -> {
            }
        }
    }

    /**
     * Route done. After a teleport the next one is planned at once (40 blocks straight = a few
     * teleports in a row, no walking in between); otherwise Baritone takes over again.
     */
    private static void afterRoute(Minecraft client, LocalPlayer player, IBaritone baritone, WarpPlanner.Hop last) {
        if (!external && last.kind() == WarpPlanner.Kind.TELEPORT && chain < 6) {
            Goal goal = baritone.getPathingBehavior().getGoal();
            Mode mode = forceBoth ? Mode.BOTH : mode();
            if (goal != null && !suppressed && teleportOn(mode) && !goal.isInGoal(player.blockPosition())) {
                Optional<WarpPlanner.Route> again = plan(client, player, baritone, goal, Mode.TELEPORT, true, false);
                if (again.isPresent()) {
                    chain++;
                    route = again.get().hops();
                    hopIndex = 0;
                    next(Step.PREPARE);
                    return;
                }
            }
        }
        finish(client, player, baritone, true);
    }

    /**
     * Last check before firing, from the current eye along the direction the server has: does
     * the teleport still end near its planned landing, does the etherwarp ray still hit its block?
     */
    private static boolean stillLands(Minecraft client, IBaritone baritone, LocalPlayer player, WarpPlanner.Hop hop) {
        Rotation server = BaritoneAPI.getSettings().freeLook.value
                ? baritone.getPlayerContext().playerRotations()
                : new Rotation(player.getYRot(), player.getXRot());
        Vec3 dir = Vec3.directionFromRotation(server.getPitch(), server.getYaw());
        Vec3 eye = player.getEyePosition();
        if (hop.kind() == WarpPlanner.Kind.ETHERWARP) {
            eye = etherEye(player); // the server checks from the sneaking eye
            BlockPos target = BlockPos.containing(hop.landing()).below();
            return EtherwarpHelper.raycast(client.level, eye, dir, EtherwarpHelper.MAX_RANGE)
                    .map(hit -> hit.pos().equals(target)).orElse(false);
        }
        if (!teleportLands(client, eye, dir, hop)) {
            return false;
        }
        if (!player.onGround()) {
            // In the air the server still has us about a tick behind: a third of the in-air
            // teleports came back "There are blocks in the way!" although the check from the
            // current position passed. Fire only when the position a tick ago works too.
            Vec3 previousEye = new Vec3(player.xo, player.yo + player.getEyeHeight(), player.zo);
            return teleportLands(client, previousEye, dir, hop);
        }
        return true;
    }

    private static boolean teleportLands(Minecraft client, Vec3 eye, Vec3 dir, WarpPlanner.Hop hop) {
        // the reach of the item in the hand - the same the warp was planned with (the stored
        // default of 12 threw away every teleport planned with another reach)
        int reach = client.player == null ? teleportReach : teleportReach(client.player);
        Vec3 floor = WarpPlanner.teleportFloor(client.level, eye, dir, reach > 0 ? reach : teleportReach);
        return floor != null && floor.closerThan(hop.landing(), 1.95) && Math.abs(floor.y - hop.landing().y) <= 1.0;
    }

    /**
     * Keep W down during a teleport on the ground: only when the camera already looks roughly the
     * way of the warp (then W walks the way we teleport) and the warp is not steep up or down.
     * Standing still for the aim and the landing made the bot stop at every teleport.
     */
    private static boolean walkOn(LocalPlayer player, IBaritone baritone, WarpPlanner.Hop hop) {
        if (hop == null || hop.kind() != WarpPlanner.Kind.TELEPORT) {
            return false;
        }
        float[] wanted = aimRotation(player, hop);
        if (Math.abs(wanted[1]) > 45f) {
            return false;
        }
        return Math.abs(net.minecraft.util.Mth.wrapDegrees(player.getYRot() - wanted[0])) < 25f;
    }

    private static void holdForward(Minecraft client, boolean down) {
        if (client.player != null && (client.player.isInLava() || external)) down = false;
        if (down) {
            client.options.keyUp.setDown(true);
            forwardOwned = true;
        } else if (forwardOwned) {
            client.options.keyUp.setDown(false);
            forwardOwned = false;
        }
    }

    private static float aimError(LocalPlayer player, WarpPlanner.Hop hop) {
        float[] wanted = aimRotation(player, hop);
        return Math.max(Math.abs(net.minecraft.util.Mth.wrapDegrees(wanted[0] - player.getYRot())),
                Math.abs(wanted[1] - player.getXRot()));
    }

    /**
     * With Baritone's free look the server gets Baritone's (silent) rotation, not the camera:
     * while walking that is the walking direction, maybe far from where the camera looks. Turn
     * that rotation towards the warp too - through Baritone, so its turn limit applies and the
     * server never sees a jump of 100+ degrees in one tick when the warp starts.
     */
    private static void steerServerRotation(IBaritone baritone, LocalPlayer player, WarpPlanner.Hop hop) {
        if (!BaritoneAPI.getSettings().freeLook.value) {
            return; // the server gets the camera rotation anyway
        }
        float[] wanted = aimRotation(player, hop);
        baritone.getLookBehavior().updateTarget(new Rotation(wanted[0], wanted[1]), false);
    }

    /** How far the rotation the server last received is from the warp direction. */
    private static float serverAimError(IBaritone baritone, LocalPlayer player, WarpPlanner.Hop hop) {
        Rotation server = baritone.getPlayerContext().playerRotations();
        float[] wanted = aimRotation(player, hop);
        return Math.max(Math.abs(net.minecraft.util.Mth.wrapDegrees(wanted[0] - server.getYaw())),
                Math.abs(wanted[1] - server.getPitch()));
    }

    /** Where a hop has to look: its fixed direction (teleport) or its block (etherwarp). */
    private static float[] aimRotation(LocalPlayer player, WarpPlanner.Hop hop) {
        if (hop.dir() != null) {
            Vec3 d = hop.dir();
            double flat = Math.sqrt(d.x * d.x + d.z * d.z);
            float yaw = (float) (Math.toDegrees(Math.atan2(d.z, d.x)) - 90.0);
            float pitch = (float) Math.toDegrees(-Math.atan2(d.y, flat));
            return new float[]{yaw, Math.clamp(pitch, -90.0f, 90.0f)};
        }
        if (hop.kind() == WarpPlanner.Kind.ETHERWARP) {
            // from the sneaking eye: aimed from the standing eye the ray from 1.27 went past the
            // block top and the last check threw the warp away
            Vec3 look = hop.aim().subtract(etherEye(player));
            double flat = Math.sqrt(look.x * look.x + look.z * look.z);
            float yaw = (float) (Math.toDegrees(Math.atan2(look.z, look.x)) - 90.0);
            float pitch = (float) Math.toDegrees(-Math.atan2(look.y, flat));
            return new float[]{yaw, Math.clamp(pitch, -90.0f, 90.0f)};
        }
        return rotationTo(player, hop.aim());
    }

    private static float[] rotationTo(LocalPlayer player, Vec3 point) {
        Vec3 look = point.subtract(player.getEyePosition());
        double flat = Math.sqrt(look.x * look.x + look.z * look.z);
        float yaw = (float) (Math.toDegrees(Math.atan2(look.z, look.x)) - 90.0);
        float pitch = (float) Math.toDegrees(-Math.atan2(look.y, flat));
        return new float[]{yaw, Math.clamp(pitch, -90.0f, 90.0f)};
    }

    /** Per-warp turn speed from the Pathfinder settings, capped at the human ceiling. */
    private static float turnSpeed(WarpPlanner.Kind kind) {
        PathfinderConfig config = PathfinderConfig.get();
        double configured = kind == WarpPlanner.Kind.ETHERWARP
                ? config.etherwarpRotationSpeed : config.teleportRotationSpeed;
        return (float) Math.clamp(Math.min(configured, TurnProfile.HUMAN_MAX_DEG_PER_SEC),
                120.0, TurnProfile.HUMAN_MAX_DEG_PER_SEC);
    }

    /** Planning cost: use the slower of both warp types. */
    private static float turnSpeed() {
        return Math.min(turnSpeed(WarpPlanner.Kind.TELEPORT), turnSpeed(WarpPlanner.Kind.ETHERWARP));
    }

    /** Every frame while preparing / aiming: turn the camera smoothly towards the warp direction. */
    public static void frame(Minecraft client) {
        long now = com.coflnet.pathing.sim.SimClock.nanos();
        double dt = lastFrameNanos == 0 ? 0 : Math.min(0.05, (now - lastFrameNanos) / 1e9);
        lastFrameNanos = now;
        LocalPlayer player = client.player;
        WarpPlanner.Hop hop = hop();
        if (player == null || hop == null
                || (step != Step.AIM && step != Step.PREPARE && step != Step.JUMP)) {
            return;
        }
        float[] wanted = aimRotation(player, hop);
        // a calm, eased turn to the warp direction (never a snap)
        float speed = turnSpeed(hop.kind());
        boolean ether = hop.kind() == WarpPlanner.Kind.ETHERWARP;
        // teleport: a quick, still smooth turn; etherwarp: calm and exact
        double ease = ether ? 9.0 : 18.0;
        float yaw = pingplus.voicechat.client.AimSmoothing.step(player.getYRot(), wanted[0], speed, dt, ease);
        float pitch = pingplus.voicechat.client.AimSmoothing.step(player.getXRot(), wanted[1], speed * 0.8f, dt, ease);
        if (!ether) {
            // the last degree at once (invisible): the easing made the end of every turn crawl
            if (Math.abs(net.minecraft.util.Mth.wrapDegrees(wanted[0] - yaw)) < 0.7f) yaw = wanted[0];
            if (Math.abs(wanted[1] - pitch) < 0.7f) pitch = wanted[1];
        }
        // never move the view more than 15 deg in one rendered frame (no visible snap at low FPS)
        float dy = net.minecraft.util.Mth.wrapDegrees(yaw - player.getYRot());
        float dp = pitch - player.getXRot();
        if (Math.abs(dy) > 15f) yaw = player.getYRot() + Math.signum(dy) * 15f;
        if (Math.abs(dp) > 15f) pitch = player.getXRot() + Math.signum(dp) * 15f;
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.setYHeadRot(yaw);
    }

    private static void next(Step nextStep) {
        step = nextStep;
        stepTicks = 0;
        alignedTicks = 0;
    }

    private static void finish(Minecraft client, LocalPlayer player, IBaritone baritone, boolean success) {
        boolean teleport = success && !route.isEmpty()
                && route.get(route.size() - 1).kind() == WarpPlanner.Kind.TELEPORT;
        if (success && !keepSlot && player != null) {
            int selected = player.getInventory().getSelectedSlot();
            if (selected == slot) {
                int wanted = com.coflnet.mining.bot.CommissionBot.toolAfterWarp(player, previousSlot);
                if (wanted >= 0 && wanted != selected) {
                    restoreSlot = wanted;
                    restoreFromSlot = selected;
                    restoreAt = com.coflnet.pathing.sim.SimClock.millis() + 150L;
                }
            }
            keepSlot = true; // A manual switch made during the warp takes priority.
        }
        restore(client, player);
        step = Step.IDLE;
        route = List.of();
        hopIndex = 0;
        chain = 0;
        long now = com.coflnet.pathing.sim.SimClock.millis();
        if (success) {
            cooldownUntil = now + (teleport ? 350L : 800L);
        } else {
            // no teleport: no mana, wrong item, blocked - do not spam it
            cooldownUntil = now + 6_000L;
            System.out.println("[Pathfinder] AOTV ohne Wirkung - Pause 6s");
        }
    }

    private static void cancelQuietly(Minecraft client, LocalPlayer player, IBaritone baritone) {
        restore(client, player);
        step = Step.IDLE;
        route = List.of();
        hopIndex = 0;
        chain = 0;
        cooldownUntil = com.coflnet.pathing.sim.SimClock.millis() + 300L;
    }

    private static void setSneak(Minecraft client, boolean sneak) {
        if (sneak && !sneakOwned) {
            SneakControl.hold("aotv");
            sneakOwned = true;
        } else if (!sneak && sneakOwned) {
            // after the etherwarp: let go gently (whoever sneaks next - the miner - takes it over)
            SneakControl.release("aotv");
            sneakOwned = false;
        }
    }

    private static void releaseJump(Minecraft client) {
        if (jumpOwned) {
            client.options.keyJump.setDown(false);
            jumpOwned = false;
        }
    }

    private static void restore(Minecraft client, LocalPlayer player) {
        setSneak(client, false);
        releaseJump(client);
        holdForward(client, false);
        baritone.behavior.LookBehavior.suspendSmoothing = false;
        if (player != null && previousSlot >= 0 && !keepSlot) {
            player.getInventory().setSelectedSlot(previousSlot);
        }
        keepSlot = false;
        previousSlot = -1;
        slot = -1;
    }

    private static void abort(Minecraft client) {
        if (step != Step.IDLE) {
            restore(client, client.player);
            step = Step.IDLE;
            route = List.of();
            hopIndex = 0;
            chain = 0;
        }
    }

    // ================================================================ items

    /** Hotbar slot of an Aspect of the End/Void (with Etherwarp if {@code etherwarp}). */
    static int hotbarSlot(LocalPlayer player, boolean etherwarp) {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (etherwarp ? EtherwarpHelper.isEtherwarpItem(stack) : isAspect(stack)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isAspect(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        try {
            CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
            CompoundTag tag = custom == null ? null : custom.copyTag();
            String id = tag == null ? "" : tag.getStringOr("id", "");
            return ID_AOTV.equals(id) || ID_AOTE.equals(id);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static final java.util.regex.Pattern TELEPORT_BLOCKS =
            java.util.regex.Pattern.compile("(?i)teleport\\s+(\\d+)\\s+blocks");

    /** "Teleport 12 blocks ahead" from the item's lore (Transmission Tuners change it). */
    static int teleportBlocks(ItemStack stack, int fallback) {
        try {
            var lore = stack.get(DataComponents.LORE);
            if (lore != null) {
                for (var line : lore.lines()) {
                    java.util.regex.Matcher m = TELEPORT_BLOCKS.matcher(line.getString());
                    if (m.find()) {
                        int blocks = Integer.parseInt(m.group(1));
                        if (blocks >= 4 && blocks <= 30) {
                            return blocks;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return fallback;
    }
}
