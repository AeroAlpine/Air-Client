/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.pathing.path;

import baritone.Baritone;
import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.movement.ActionCosts;
import baritone.api.pathing.movement.IMovement;
import baritone.api.pathing.movement.MovementStatus;
import baritone.api.pathing.path.IPathExecutor;
import baritone.api.utils.*;
import baritone.api.utils.input.Input;
import baritone.behavior.PathingBehavior;
import baritone.pathing.calc.AbstractNodeCostSearch;
import baritone.pathing.movement.CalculationContext;
import baritone.pathing.movement.Movement;
import baritone.pathing.movement.MovementHelper;
import baritone.pathing.movement.movements.*;
import baritone.pathing.follow.PathFollower;
import baritone.pathing.follow.PlayerSim;
import baritone.utils.BlockStateInterface;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import java.util.*;

import static baritone.api.pathing.movement.MovementStatus.*;

/**
 * Behavior to execute a precomputed path
 *
 * @author leijurv
 */
public class PathExecutor implements IPathExecutor, Helper {

    private static final double MAX_MAX_DIST_FROM_PATH = 3;
    private static final double MAX_DIST_FROM_PATH = 2;

    /**
     * Default value is equal to 10 seconds. It's find to decrease it, but it must be at least 5.5s (110 ticks).
     * For more information, see issue #102.
     *
     * @see <a href="https://github.com/cabaletta/baritone/issues/102">Issue #102</a>
     * @see <a href="https://i.imgur.com/5s5GLnI.png">Anime</a>
     */
    // Air Client: 2-3 blocks off the path for a second is enough to plan again (was 10 s: the
    // bot walked on beside the path or stood until the watchdog came)
    private static final double MAX_TICKS_AWAY = 20;

    private final IPath path;
    private int pathPosition;
    private int ticksAway;
    /** Air Client: ticks off the path while on the ground. */
    private int groundAwayTicks;
    private Movement airborneJump;
    private int ticksOnCurrent;
    private Double currentMovementOriginalCostEstimate;
    private Integer costEstimateIndex;
    private boolean failed;
    private boolean recalcBP = true;
    private HashSet<BlockPos> toBreak = new HashSet<>();
    private HashSet<BlockPos> toPlace = new HashSet<>();
    private HashSet<BlockPos> toWalkInto = new HashSet<>();

    private final PathingBehavior behavior;
    private final IPlayerContext ctx;

    private boolean sprintNextTick;

    public PathExecutor(PathingBehavior behavior, IPath path) {
        this.behavior = behavior;
        this.ctx = behavior.ctx;
        this.path = path;
        this.pathPosition = 0;
    }

    private MovementTraverse landingWalk;
    private int landingTicks;

    private boolean rejoinAfterLanding() {
        var moves = path.movements();
        if (pathPosition >= moves.size() && landingWalk == null) return false;
        if (DirectWalkLine.coastingPastMove(ctx, moves, pathPosition)) {
            clearKeys();
            sprintNextTick = false;
            return true;
        }
        if (landingWalk != null) {
            if (ctx.playerFeet().equals(landingWalk.getDest())) {
                landingWalk = null;
                pathPosition++;
                onChangeInPathPosition();
                return false;
            }
            // Momentum can carry us onto an even later segment during the connector itself.
            if (DirectWalkLine.landingIndex(ctx, moves, pathPosition) > pathPosition + 1) landingWalk = null;
        }
        if (landingWalk == null) {
            int best = DirectWalkLine.landingIndex(ctx, moves, pathPosition);
            if (best <= pathPosition) return false;
            var node = moves.get(best - 1).getDest();
            boolean reached = ctx.playerFeet().equals(node);
            pathPosition = reached ? best : best - 1;
            onChangeInPathPosition();
            if (reached) return false;
            // Drive the short connector before handing control to the movement beyond it.
            // The old executor's off-path check would otherwise snap back to an earlier move.
            landingWalk = new MovementTraverse(behavior.baritone, ctx.playerFeet(), node);
            landingTicks = 0;
        }
        if (++landingTicks > 24 || !DirectWalkLine.clearJoin(ctx, landingWalk.getDest())) {
            landingWalk = null;
            cancel();
            return true;
        }
        var result = landingWalk.update();
        if (result == SUCCESS) {
            landingWalk = null;
            pathPosition++;
            onChangeInPathPosition();
        } else if (result == UNREACHABLE || result == FAILED) {
            landingWalk = null;
            cancel();
        }
        return true;
    }

    /**
     * Tick this executor
     *
     * @return True if a movement just finished (and the player is therefore in a "stable" state, like,
     * not sneaking out over lava), false otherwise
     */
    public boolean onTick() {
        if (rejoinAfterLanding()) return false;
        if (pathPosition == path.length() - 1) {
            pathPosition++;
        }
        if (pathPosition >= path.length()) {
            return true; // stop bugging me, I'm done
        }
        Movement movement = (Movement) path.movements().get(pathPosition);
        BetterBlockPos whereAmI = ctx.playerFeet();
        // Air Client: our own steering (PathFollower) knows where on the path it is itself
        boolean follow = Baritone.settings().ownSteering.value && PathFollower.canFollow(movement);
        if (!follow && isJump(movement)) {
            if (ctx.player().onGround() && airborneJump == movement) {
                airborneJump = null;
                int landed = landingAfterJump(whereAmI, new BlockStateInterface(ctx));
                if (landed >= 0) {
                    logDebug("Continuing from a later landing on the path: " + whereAmI);
                    pathPosition = landed;
                    onChangeInPathPosition();
                    return onTick();
                }
            } else if (!ctx.player().onGround() && ticksOnCurrent > 0 && !ctx.player().isInWater()
                    && !ctx.player().isInLava() && !ctx.player().onClimbable() && !ctx.player().isFallFlying()) {
                airborneJump = movement;
                if (coastsToLaterLanding()) {
                    clearKeys();
                    sprintNextTick = false;
                    ticksOnCurrent++;
                    return false;
                }
            }
        }
        if (!follow && airborneJump != movement && !movement.getValidPositions().contains(whereAmI)) {
            for (int i = 0; i < pathPosition && i < path.length(); i++) {//this happens for example when you lag out and get teleported back a couple blocks
                if (((Movement) path.movements().get(i)).getValidPositions().contains(whereAmI)) {
                    if (Baritone.settings().offPathReplanDistance.value > 0) {
                        // Air Client: back on an earlier part of the path (slid past a corner, set
                        // back): never walk back along the old path - plan a new one from here
                        logDebug("Behind on the path (move " + i + " of " + pathPosition + "): new path from here");
                        cancel();
                        return false;
                    }
                    int previousPos = pathPosition;
                    pathPosition = i;
                    for (int j = pathPosition; j <= previousPos; j++) {
                        path.movements().get(j).reset();
                    }
                    onChangeInPathPosition();
                    onTick();
                    return false;
                }
            }
            for (int i = pathPosition + 3; i < path.length() - 1; i++) { //dont check pathPosition+1. the movement tells us when it's done (e.g. sneak placing)
                // also don't check pathPosition+2 because reasons
                if (((Movement) path.movements().get(i)).getValidPositions().contains(whereAmI)) {
                    if (i - pathPosition > 2) {
                        logDebug("Skipping forward " + (i - pathPosition) + " steps, to " + i);
                    }
                    //System.out.println("Double skip sundae");
                    pathPosition = i - 1;
                    onChangeInPathPosition();
                    onTick();
                    return false;
                }
            }
        }
        Pair<Double, BlockPos> status = closestPathPos(path);
        if (possiblyOffPath(status, MAX_DIST_FROM_PATH)) {
            ticksAway++;
            System.out.println("FAR AWAY FROM PATH FOR " + ticksAway + " TICKS. Current distance: " + status.first() + ". Threshold: " + MAX_DIST_FROM_PATH);
            if (ticksAway > MAX_TICKS_AWAY) {
                logDebug("Too far away from path for too long, cancelling path");
                cancel();
                return false;
            }
        } else {
            ticksAway = 0;
        }
        // Air Client: lost on the ground = plan a new path from here right away. Walking back to the
        // old path was what went wrong (turning back, fighting the slide, falling off edges).
        // (not right after a warp: the landing is up to 2 blocks off and the next move walks there)
        boolean afterWarp = path.movements().get(pathPosition) instanceof MovementWarp
                || pathPosition > 0 && path.movements().get(pathPosition - 1) instanceof MovementWarp
                && ticksOnCurrent < 15;
        if (!afterWarp && ctx.player().onGround() && !ctx.player().isInWater()
                && status.first() > Baritone.settings().offPathReplanDistance.value) {
            if (++groundAwayTicks > Baritone.settings().offPathReplanTicks.value) {
                logDebug("Off the path (" + String.format(java.util.Locale.ROOT, "%.1f", status.first())
                        + " blocks): new path from here");
                groundAwayTicks = 0;
                cancel();
                return false;
            }
        } else {
            groundAwayTicks = 0;
        }
        if (possiblyOffPath(status, MAX_MAX_DIST_FROM_PATH)) { // ok, stop right away, we're way too far.
            logDebug("too far from path");
            cancel();
            return false;
        }
        //long start = System.nanoTime() / 1000000L;
        BlockStateInterface bsi = new BlockStateInterface(ctx);
        for (int i = pathPosition - 10; i < pathPosition + 10; i++) {
            if (i < 0 || i >= path.movements().size()) {
                continue;
            }
            Movement m = (Movement) path.movements().get(i);
            List<BlockPos> prevBreak = m.toBreak(bsi);
            List<BlockPos> prevPlace = m.toPlace(bsi);
            List<BlockPos> prevWalkInto = m.toWalkInto(bsi);
            m.resetBlockCache();
            if (!prevBreak.equals(m.toBreak(bsi))) {
                recalcBP = true;
            }
            if (!prevPlace.equals(m.toPlace(bsi))) {
                recalcBP = true;
            }
            if (!prevWalkInto.equals(m.toWalkInto(bsi))) {
                recalcBP = true;
            }
        }
        if (recalcBP) {
            HashSet<BlockPos> newBreak = new HashSet<>();
            HashSet<BlockPos> newPlace = new HashSet<>();
            HashSet<BlockPos> newWalkInto = new HashSet<>();
            for (int i = pathPosition; i < path.movements().size(); i++) {
                Movement m = (Movement) path.movements().get(i);
                newBreak.addAll(m.toBreak(bsi));
                newPlace.addAll(m.toPlace(bsi));
                newWalkInto.addAll(m.toWalkInto(bsi));
            }
            toBreak = newBreak;
            toPlace = newPlace;
            toWalkInto = newWalkInto;
            recalcBP = false;
        }
        /*long end = System.nanoTime() / 1000000L;
        if (end - start > 0) {
            System.out.println("Recalculating break and place took " + (end - start) + "ms");
        }*/
        if (pathPosition < path.movements().size() - 1) {
            IMovement next = path.movements().get(pathPosition + 1);
            if (!behavior.baritone.bsi.worldContainsLoadedChunk(next.getDest().x, next.getDest().z)) {
                logDebug("Pausing since destination is at edge of loaded chunks");
                clearKeys();
                return true;
            }
        }
        boolean canCancel = movement.safeToCancel();
        if (costEstimateIndex == null || costEstimateIndex != pathPosition) {
            costEstimateIndex = pathPosition;
            // do this only once, when the movement starts, and deliberately get the cost as cached when this path was calculated, not the cost as it is right now
            currentMovementOriginalCostEstimate = movement.getCost();
            for (int i = 1; i < Baritone.settings().costVerificationLookahead.value && pathPosition + i < path.length() - 1; i++) {
                if (((Movement) path.movements().get(pathPosition + i)).calculateCost(behavior.secretInternalGetCalculationContext()) >= ActionCosts.COST_INF && canCancel) {
                    logDebug("Something has changed in the world and a future movement has become impossible. Cancelling.");
                    cancel();
                    return true;
                }
            }
        }
        double currentCost = movement.recalculateCost(behavior.secretInternalGetCalculationContext());
        if (currentCost >= ActionCosts.COST_INF && canCancel) {
            logDebug("Something has changed in the world and this movement has become impossible. Cancelling.");
            cancel();
            return true;
        }
        if (!movement.calculatedWhileLoaded() && currentCost - currentMovementOriginalCostEstimate > Baritone.settings().maxCostIncrease.value && canCancel) {
            // don't do this if the movement was calculated while loaded
            // that means that this isn't a cache error, it's just part of the path interfering with a later part
            logDebug("Original cost " + currentMovementOriginalCostEstimate + " current cost " + currentCost + ". Cancelling.");
            cancel();
            return true;
        }
        if (shouldPause()) {
            logDebug("Pausing since current best path is a backtrack");
            clearKeys();
            return true;
        }
        if (follow && movement.toBreak(bsi).isEmpty() && movement.toPlace(bsi).isEmpty()) {
            return followTick();
        }
        follower = null;
        // Air Client: already standing at the end of the NEXT walking movement (two ahead).
        // Baritone only skips ahead from three movements on; on half-slab stairs the player is
        // a block further than counted (half steps), the current movement led him back to the
        // previous block and he stepped back and forth on the spot (path recorder: 70 ticks,
        // 143 rotation snaps until the watchdog stopped it). Walking moves only, on the ground.
        // (Its own end is reported by the movement, three and more ahead by the skip above.)
        if (ctx.player().onGround() && pathPosition + 1 < path.movements().size()) {
            IMovement next = path.movements().get(pathPosition + 1);
            if (isWalkingMove(movement) && isWalkingMove(next) && next.getDest().equals(whereAmI)) {
                pathPosition += 2;
                onChangeInPathPosition();
                onTick();
                return false;
            }
        }
        movement.setCarrot(null);
        if (Baritone.settings().pathSmoothing.value) {
            int ahead = smoothingTarget(whereAmI);
            if (Baritone.settings().smoothingZigZagOnly.value && !zigZag(pathPosition, ahead)) {
                ahead = pathPosition; // a real corner: walk it block by block
            }
            if (ahead > pathPosition) {
                // Cut a corner and stand on a later movement's start already: those before it
                // are done. Without this the current movement led us back to its block centre.
                for (int j = pathPosition + 1; j <= ahead; j++) {
                    if (path.movements().get(j).getSrc().equals(whereAmI)) {
                        pathPosition = j;
                        onChangeInPathPosition();
                        onTick();
                        return false;
                    }
                }
                Vec3 carrot = VecUtils.getBlockPosCenter(path.movements().get(ahead).getDest());
                double fx = carrot.x - ctx.player().position().x;
                double fz = carrot.z - ctx.player().position().z;
                if (fx * fx + fz * fz > 1.0) {
                    // never a point (almost) under our feet: the aim towards it flips every tick
                    movement.setCarrot(carrot);
                }
            }
        }
        movement.setNextYaw(nextYaw(pathPosition));
        movement.setRemainingAfter(remainingAfter(pathPosition));
        IMovement following = pathPosition + 1 < path.movements().size() ? path.movements().get(pathPosition + 1) : null;
        movement.setNextIsWalk(following instanceof MovementTraverse || following instanceof MovementDiagonal);
        movement.setStopAtDestination(following instanceof MovementLongJump || following instanceof MovementParkour
                || following instanceof MovementHighAscend || following instanceof MovementFall
                || following instanceof MovementDescend descend && descend.needsControlledDrop()
                || following instanceof MovementTraverse traverse && traverse.needsControlledDrop());
        MovementStatus movementStatus = movement.update();
        if (movementStatus == UNREACHABLE || movementStatus == FAILED) {
            logDebug("Movement returns status " + movementStatus);
            cancel();
            return true;
        }
        if (movementStatus == SUCCESS) {
            //System.out.println("Movement done, next path");
            pathPosition++;
            onChangeInPathPosition();
            onTick();
            return true;
        } else {
            sprintNextTick = shouldSprintNextTick();
            if (!sprintNextTick) {
                ctx.player().setSprinting(false); // letting go of control doesn't make you stop sprinting actually
            }
            ticksOnCurrent++;
            if (ticksOnCurrent > currentMovementOriginalCostEstimate + Baritone.settings().movementTimeoutTicks.value) {
                // only cancel if the total time has exceeded the initial estimate
                // as you break the blocks required, the remaining cost goes down, to the point where
                // ticksOnCurrent is greater than recalculateCost + 100
                // this is why we cache cost at the beginning, and don't recalculate for this comparison every tick
                logDebug("This movement has taken too long (" + ticksOnCurrent + " ticks, expected " + currentMovementOriginalCostEstimate + "). Cancelling.");
                cancel();
                return true;
            }
        }
        return canCancel; // movement is in progress, but if it reports cancellable, PathingBehavior is good to cut onto the next path
    }

    private PathFollower follower;
    private static boolean followerErrorShown;

    /** One tick of our own steering (see {@link PathFollower}). */
    private boolean followTick() {
        if (follower == null) {
            follower = new PathFollower();
            if (Baritone.settings().followerDebug.value) System.out.println("[follower] new path, " + path.movements().size() + " moves");
            follower.reset(pathPosition);
        }
        PathExecutor nextEx = behavior.getNext();
        List<IMovement> nextMoves = nextEx == null ? null : nextEx.getPath().movements();
        PathFollower.Tick t;
        try {
            t = follower.tick(ctx.player(), path.movements(), nextMoves, pathPosition);
        } catch (RuntimeException e) {
            if (!followerErrorShown) {
                followerErrorShown = true;
                System.out.println("[follower] error, Baritone's movements take over: " + e);
                e.printStackTrace(System.out);
            }
            follower = null;
            Baritone.settings().ownSteering.value = false;
            return true;
        }
        if (t.pathPosition < 0) {
            pathPosition = path.length() - 1; // done: the next path (or the goal) takes over
            ticksOnCurrent = 0;
        } else if (t.pathPosition > pathPosition) {
            pathPosition = t.pathPosition;
            ticksOnCurrent = 0;
        }
        baritone.api.utils.input.Input[] all = {Input.MOVE_FORWARD, Input.MOVE_BACK, Input.MOVE_LEFT, Input.MOVE_RIGHT, Input.JUMP, Input.SNEAK};
        boolean[] down = {t.forward, t.back, t.left, t.right, t.jump, t.sneak};
        behavior.baritone.getInputOverrideHandler().clearAllKeys();
        for (int i = 0; i < all.length; i++) {
            behavior.baritone.getInputOverrideHandler().setInputForceState(all[i], down[i]);
        }
        sprintNextTick = t.sprint;
        if (!t.sprint) ctx.player().setSprinting(false);
        behavior.baritone.getLookBehavior().updateTarget(new Rotation(t.yaw, ctx.player().getXRot()), false);
        if (++ticksOnCurrent > currentMovementOriginalCostEstimate + Baritone.settings().movementTimeoutTicks.value + 40) {
            logDebug("No progress along the path for " + ticksOnCurrent + " ticks. Cancelling.");
            cancel();
        }
        return t.safeToCancel;
    }

    private static boolean isJump(IMovement movement) {
        return movement instanceof MovementAscend || movement instanceof MovementHighAscend
                || movement instanceof MovementParkour || movement instanceof MovementLongJump;
    }

    /** Reuse the existing flight physics to coast across a later step only if it is a valid landing. */
    private boolean coastsToLaterLanding() {
        var player = ctx.player();
        if (player.isInWater() || player.isInLava() || player.onClimbable() || player.isFallFlying()
                || player.getAbilities().flying
                || player.getDeltaMovement().y > 0 && player.getY() < airborneJump.getDest().getY()
                || player.getDeltaMovement().horizontalDistanceSqr() < 0.03 * 0.03
                || pathPosition + 1 >= path.movements().size()) {
            return false;
        }
        PlayerSim sim = PlayerSim.from(player);
        PlayerSim.State state = PlayerSim.State.from(player);
        PlayerSim.Keys released = new PlayerSim.Keys();
        BlockStateInterface blocks = new BlockStateInterface(ctx);
        for (int i = 0; i < 28; i++) {
            sim.step(state, released);
            BetterBlockPos feet = new BetterBlockPos(state.x, state.y + 0.1251, state.z);
            if (state.hCollision || !blocks.worldContainsLoadedChunk(feet.x, feet.z)
                    || !blocks.get0(feet).getFluidState().isEmpty()) return false;
            if (state.onGround) {
                // Path feet are normalized above slabs and stairs. Requiring the center of the
                // feet to have support keeps a shoulder grazing a platform from qualifying.
                var block = blocks.get0(feet).getBlock();
                if (block instanceof net.minecraft.world.level.block.SlabBlock
                        || block instanceof net.minecraft.world.level.block.StairBlock) feet = feet.above();
                return sim.floorUnder(state.x, state.y, state.z) && landingAfterJump(feet, blocks) >= 0;
            }
        }
        return false;
    }

    /** First exact landing on the next eight uninterrupted walking/jump movements. */
    private int landingAfterJump(BetterBlockPos feet, BlockStateInterface blocks) {
        if (!blocks.worldContainsLoadedChunk(feet.x, feet.z) || !MovementHelper.canWalkOn(ctx, feet.below())) return -1;
        int end = Math.min(pathPosition + 9, path.movements().size());
        for (int i = pathPosition; i < end; i++) {
            Movement candidate = (Movement) path.movements().get(i);
            if (!(isWalkingMove(candidate) || isJump(candidate)) || !candidate.toBreak(blocks).isEmpty()
                    || !candidate.toPlace(blocks).isEmpty()) return -1;
            if (candidate.getDest().equals(feet)) return i == pathPosition ? -1 : i + 1;
        }
        return -1;
    }

    private static boolean isWalkingMove(IMovement movement) {
        return movement instanceof MovementTraverse || movement instanceof MovementDiagonal
                || movement instanceof MovementDescend || movement instanceof MovementAscend;
    }

    /** Farthest movement ahead whose destination: flat path, straight line walkable. */
    /** Yaw of the horizontal step of the movement after {@code index}, or null. */
    private Float nextYaw(int index) {
        if (index + 1 >= path.movements().size()) return null;
        IMovement next = path.movements().get(index + 1);
        int dx = next.getDest().x - next.getSrc().x, dz = next.getDest().z - next.getSrc().z;
        if (dx == 0 && dz == 0) return null;
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    /**
     * The moves from..to approximate one straight line: exactly two step directions 45 degrees
     * apart (straight and diagonal) that alternate at least twice - Baritone's staircase on a
     * slanted line. A real corner (one direction, then another) is not a zig-zag.
     */
    private boolean zigZag(int from, int to) {
        java.util.List<String> dirs = new java.util.ArrayList<>();
        for (int i = from; i <= to && i < path.movements().size(); i++) {
            IMovement m = path.movements().get(i);
            int dx = Integer.signum(m.getDest().x - m.getSrc().x), dz = Integer.signum(m.getDest().z - m.getSrc().z);
            if (dx == 0 && dz == 0) return false;
            dirs.add(dx + "," + dz);
        }
        java.util.Set<String> distinct = new java.util.LinkedHashSet<>(dirs);
        if (distinct.size() != 2) return false;
        java.util.Iterator<String> it = distinct.iterator();
        String[] a = it.next().split(","), b = it.next().split(",");
        int ax = Integer.parseInt(a[0]), az = Integer.parseInt(a[1]), bx = Integer.parseInt(b[0]), bz = Integer.parseInt(b[1]);
        boolean diagonalA = ax != 0 && az != 0, diagonalB = bx != 0 && bz != 0;
        if (diagonalA == diagonalB) return false;
        // the straight one is one component of the diagonal one: 45 degrees apart
        boolean neighbours = diagonalA ? (bx == 0 ? bz == az : bx == ax) : (ax == 0 ? az == bz : ax == bx);
        if (!neighbours) return false;
        int changes = 0;
        for (int i = 1; i < dirs.size(); i++) if (!dirs.get(i).equals(dirs.get(i - 1))) changes++;
        return changes >= 2;
    }

    private int smoothingTarget(BetterBlockPos feet) {
        return DirectWalkLine.target(ctx, path.movements(), pathPosition, feet);
    }

    private Pair<Double, BlockPos> closestPathPos(IPath path) {
        double best = -1;
        BlockPos bestPos = null;
        for (IMovement movement : path.movements()) {
            for (BlockPos pos : ((Movement) movement).getValidPositions()) {
                double dist = VecUtils.entityDistanceToCenter(ctx.player(), pos);
                if (dist < best || best == -1) {
                    best = dist;
                    bestPos = pos;
                }
            }
        }
        return new Pair<>(best, bestPos);
    }

    private boolean shouldPause() {
        Optional<AbstractNodeCostSearch> current = behavior.getInProgress();
        if (!current.isPresent()) {
            return false;
        }
        if (!ctx.player().onGround()) {
            return false;
        }
        if (!MovementHelper.canWalkOn(ctx, ctx.playerFeet().below())) {
            // we're in some kind of sketchy situation, maybe parkouring
            return false;
        }
        if (!MovementHelper.canWalkThrough(ctx, ctx.playerFeet()) || !MovementHelper.canWalkThrough(ctx, ctx.playerFeet().above())) {
            // suffocating?
            return false;
        }
        if (!path.movements().get(pathPosition).safeToCancel()) {
            return false;
        }
        Optional<IPath> currentBest = current.get().bestPathSoFar();
        if (!currentBest.isPresent()) {
            return false;
        }
        List<BetterBlockPos> positions = currentBest.get().positions();
        if (positions.size() < 3) {
            return false; // not long enough yet to justify pausing, its far from certain we'll actually take this route
        }
        // the first block of the next path will always overlap
        // no need to pause our very last movement when it would have otherwise cleanly exited with MovementStatus SUCCESS
        positions = positions.subList(1, positions.size());
        return positions.contains(ctx.playerFeet());
    }

    /**
     * Air Client: flat length of the path after movement {@code index}, when the path ends in the
     * goal (we have to stop there); NaN when it goes on into another segment.
     */
    private double remainingAfter(int index) {
        if (path.getGoal() == null || !path.getGoal().isInGoal(path.getDest())) return Double.NaN;
        List<BetterBlockPos> positions = path.positions();
        double sum = 0;
        for (int i = index + 1; i + 1 < positions.size() && i < index + 12; i++) {
            BetterBlockPos a = positions.get(i), b = positions.get(i + 1);
            sum += Math.hypot(b.x - a.x, b.z - a.z);
        }
        return index + 12 < positions.size() - 1 ? Double.NaN : sum;
    }

    private boolean possiblyOffPath(Pair<Double, BlockPos> status, double leniency) {
        double distanceFromPath = status.first();
        if (distanceFromPath > leniency) {
            // when we're midair in the middle of a fall, we're very far from both the beginning and the end, but we aren't actually off path
            if (path.movements().get(pathPosition) instanceof MovementFall) {
                BlockPos fallDest = path.positions().get(pathPosition + 1); // .get(pathPosition) is the block we fell off of
                return VecUtils.entityFlatDistanceToCenter(ctx.player(), fallDest) >= leniency; // ignore Y by using flat distance
            }
            // Air Client: a fast drop (walking off stairs or a ledge at full speed) carries the
            // player a few blocks further along the path than the movement planned. Cancelling
            // mid-air re-planned from the air and the bot hung at every drop. While falling only
            // the flat distance to the next path positions counts, with extra room; after the
            // landing the normal check (and the skip-forward above) takes over again.
            if (!ctx.player().onGround() && ctx.player().getDeltaMovement().y < 0.1 && !ctx.player().isInWater()) {
                double nearest = Double.MAX_VALUE;
                int end = Math.min(path.positions().size(), pathPosition + 8);
                for (int i = pathPosition; i < end; i++) {
                    nearest = Math.min(nearest, VecUtils.entityFlatDistanceToCenter(ctx.player(), path.positions().get(i)));
                }
                return nearest >= leniency + 3.0;
            }
            // Air Client: a high jump (jump boost) lifts the player several blocks above the
            // path. Cancelling there re-planned from mid-air: a fall from the apex, during which
            // the server set the player back again and again. Above the path only the flat
            // distance counts while in the air.
            if (!ctx.player().onGround() && status.second() != null
                    && ctx.player().position().y > status.second().getY()) {
                return VecUtils.entityFlatDistanceToCenter(ctx.player(), status.second()) >= leniency;
            }
            return true;
        } else {
            return false;
        }
    }

    /**
     * Regardless of current path position, snap to the current player feet if possible
     *
     * @return Whether or not it was possible to snap to the current player feet
     */
    public boolean snipsnapifpossible() {
        if (!ctx.player().onGround() && ctx.world().getFluidState(ctx.playerFeet()).isEmpty()) {
            // if we're falling in the air, and not in water, don't splice
            return false;
        } else {
            // we are either onGround or in liquid
            if (ctx.player().getDeltaMovement().y < -0.1) {
                // if we are strictly moving downwards (not stationary)
                // we could be falling through water, which could be unsafe to splice
                return false; // so don't
            }
        }
        int index = path.positions().indexOf(ctx.playerFeet());
        if (index == -1) {
            return false;
        }
        pathPosition = index; // jump directly to current position
        clearKeys();
        return true;
    }

    private boolean shouldSprintNextTick() {
        boolean requested = behavior.baritone.getInputOverrideHandler().isInputForcedDown(Input.SPRINT);

        // we'll take it from here, no need for minecraft to see we're holding down control and sprint for us
        behavior.baritone.getInputOverrideHandler().setInputForceState(Input.SPRINT, false);

        // first and foremost, if allowSprint is off, or if we don't have enough hunger, don't try and sprint
        if (!new CalculationContext(behavior.baritone, false).canSprint) {
            return false;
        }
        IMovement current = path.movements().get(pathPosition);
        if (current instanceof MovementDescend descend && descend.needsControlledDrop()
                || current instanceof MovementTraverse traverse && traverse.needsControlledDrop()) return false;

        // traverse requests sprinting, so we need to do this check first
        if (current instanceof MovementTraverse && pathPosition < path.length() - 3) {
            IMovement next = path.movements().get(pathPosition + 1);
            if (next instanceof MovementAscend && sprintableAscend(ctx, (MovementTraverse) current, (MovementAscend) next, path.movements().get(pathPosition + 2))) {
                if (skipNow(ctx, current)) {
                    logDebug("Skipping traverse to straight ascend");
                    pathPosition++;
                    onChangeInPathPosition();
                    onTick();
                    // Air Client: a stair is walked up, a sprint jump onto it only hops and stutters
                    if (!isStairStep((MovementAscend) next)) {
                        behavior.baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, true);
                    }
                    return true;
                } else {
                    logDebug("Too far to the side to safely sprint ascend");
                }
            }
        }

        // if the movement requested sprinting, then we're done
        if (requested) {
            return true;
        }

        // however, descend and ascend don't request sprinting, because they don't know the context of what movement comes after it
        if (current instanceof MovementDescend) {

            if (pathPosition < path.length() - 2) {
                // keep this out of onTick, even if that means a tick of delay before it has an effect
                IMovement next = path.movements().get(pathPosition + 1);
                if (MovementHelper.canUseFrostWalker(ctx, next.getDest().below())) {
                    // frostwalker only works if you cross the edge of the block on ground so in some cases we may not overshoot
                    // Since MovementDescend can't know the next movement we have to tell it
                    if (next instanceof MovementTraverse || next instanceof MovementParkour) {
                        boolean couldPlaceInstead = Baritone.settings().allowPlace.value && behavior.baritone.getInventoryBehavior().hasGenericThrowaway() && next instanceof MovementParkour; // traverse doesn't react fast enough
                        // this is true if the next movement does not ascend or descends and goes into the same cardinal direction (N-NE-E-SE-S-SW-W-NW) as the descend
                        // in that case current.getDirection() is e.g. (0, -1, 1) and next.getDirection() is e.g. (0, 0, 3) so the cross product of (0, 0, 1) and (0, 0, 3) is taken, which is (0, 0, 0) because the vectors are colinear (don't form a plane)
                        // since movements in exactly the opposite direction (e.g. descend (0, -1, 1) and traverse (0, 0, -1)) would also pass this check we also have to rule out that case
                        // we can do that by adding the directions because traverse is always 1 long like descend and parkour can't jump through current.getSrc().down()
                        boolean sameFlatDirection = !current.getDirection().above().offset(next.getDirection()).equals(BlockPos.ZERO)
                                && current.getDirection().above().cross(next.getDirection()).equals(BlockPos.ZERO); // here's why you learn maths in school
                        if (sameFlatDirection && !couldPlaceInstead) {
                            ((MovementDescend) current).forceSafeMode();
                        }
                    }
                }
            }
            if (((MovementDescend) current).safeMode() && !((MovementDescend) current).skipToAscend()) {
                logDebug("Sprinting would be unsafe");
                return false;
            }

            if (pathPosition < path.length() - 2) {
                IMovement next = path.movements().get(pathPosition + 1);
                if (next instanceof MovementAscend && current.getDirection().above().equals(next.getDirection().below())) {
                    // a descend then an ascend in the same direction
                    pathPosition++;
                    onChangeInPathPosition();
                    onTick();
                    // okay to skip clearKeys and / or onChangeInPathPosition here since this isn't possible to repeat, since it's asymmetric
                    logDebug("Skipping descend to straight ascend");
                    return true;
                }
                if (canSprintFromDescendInto(ctx, current, next)) {

                    if (next instanceof MovementDescend && pathPosition < path.length() - 3) {
                        IMovement next_next = path.movements().get(pathPosition + 2);
                        if (next_next instanceof MovementDescend && !canSprintFromDescendInto(ctx, next, next_next)) {
                            return false;
                        }

                    }
                    if (ctx.playerFeet().equals(current.getDest())) {
                        pathPosition++;
                        onChangeInPathPosition();
                        onTick();
                    }

                    return true;
                }
                //logDebug("Turning off sprinting " + movement + " " + next + " " + movement.getDirection() + " " + next.getDirection().down() + " " + next.getDirection().down().equals(movement.getDirection()));
            }
        }
        if (current instanceof MovementAscend && pathPosition != 0) {
            IMovement prev = path.movements().get(pathPosition - 1);
            if (prev instanceof MovementDescend && prev.getDirection().above().equals(current.getDirection().below())) {
                BlockPos center = current.getSrc().above();
                // playerFeet adds 0.1251 to account for soul sand
                // farmland is 0.9375
                // 0.07 is to account for farmland
                if (ctx.player().position().y >= center.getY() - 0.07) {
                    behavior.baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, false);
                    return true;
                }
            }
            if (pathPosition < path.length() - 2 && prev instanceof MovementTraverse && sprintableAscend(ctx, (MovementTraverse) prev, (MovementAscend) current, path.movements().get(pathPosition + 1))) {
                return true;
            }
        }
        if (current instanceof MovementFall) {
            Pair<Vec3, BlockPos> data = overrideFall((MovementFall) current);
            if (data != null) {
                BetterBlockPos fallDest = new BetterBlockPos(data.second());
                if (!path.positions().contains(fallDest)) {
                    throw new IllegalStateException(String.format(
                            "Fall override at %s %s %s returned illegal destination %s %s %s",
                            current.getSrc(), fallDest));
                }
                if (ctx.playerFeet().equals(fallDest)) {
                    pathPosition = path.positions().indexOf(fallDest);
                    onChangeInPathPosition();
                    onTick();
                    return true;
                }
                clearKeys();
                behavior.baritone.getLookBehavior().updateTarget(RotationUtils.calcRotationFromVec3d(ctx.playerHead(), data.first(), ctx.playerRotations()), false);
                behavior.baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_FORWARD, true);
                return true;
            }
        }
        return false;
    }

    private Pair<Vec3, BlockPos> overrideFall(MovementFall movement) {
        Vec3i dir = movement.getDirection();
        if (dir.getY() < -3) {
            return null;
        }
        if (!movement.toBreakCached.isEmpty()) {
            return null; // it's breaking
        }
        Vec3i flatDir = new Vec3i(dir.getX(), 0, dir.getZ());
        int i;
        outer:
        for (i = pathPosition + 1; i < path.length() - 1 && i < pathPosition + 3; i++) {
            IMovement next = path.movements().get(i);
            if (!(next instanceof MovementTraverse)) {
                break;
            }
            if (!flatDir.equals(next.getDirection())) {
                break;
            }
            for (int y = next.getDest().y; y <= movement.getSrc().y + 1; y++) {
                BlockPos chk = new BlockPos(next.getDest().x, y, next.getDest().z);
                if (!MovementHelper.fullyPassable(ctx, chk)) {
                    break outer;
                }
            }
            if (!MovementHelper.canWalkOn(ctx, next.getDest().below())) {
                break;
            }
        }
        i--;
        if (i == pathPosition) {
            return null; // no valid extension exists
        }
        double len = i - pathPosition - 0.4;
        return new Pair<>(
                new Vec3(flatDir.getX() * len + movement.getDest().x + 0.5, movement.getDest().y, flatDir.getZ() * len + movement.getDest().z + 0.5),
                movement.getDest().offset(flatDir.getX() * (i - pathPosition), 0, flatDir.getZ() * (i - pathPosition)));
    }

    private static boolean skipNow(IPlayerContext ctx, IMovement current) {
        double offTarget = Math.abs(current.getDirection().getX() * (current.getSrc().z + 0.5D - ctx.player().position().z)) + Math.abs(current.getDirection().getZ() * (current.getSrc().x + 0.5D - ctx.player().position().x));
        if (offTarget > 0.1) {
            return false;
        }
        // we are centered
        BlockPos headBonk = current.getSrc().subtract(current.getDirection()).above(2);
        if (MovementHelper.fullyPassable(ctx, headBonk)) {
            return true;
        }
        // wait 0.3
        double flatDist = Math.abs(current.getDirection().getX() * (headBonk.getX() + 0.5D - ctx.player().position().x)) + Math.abs(current.getDirection().getZ() * (headBonk.getZ() + 0.5 - ctx.player().position().z));
        return flatDist > 0.8;
    }

    private boolean isStairStep(MovementAscend ascend) {
        BlockPos onto = ascend.getDest().below();
        return MovementHelper.isStairStepUp(ctx.world().getBlockState(onto),
                ascend.getDest().getX() - ascend.getSrc().getX(), ascend.getDest().getZ() - ascend.getSrc().getZ());
    }

    private static boolean sprintableAscend(IPlayerContext ctx, MovementTraverse current, MovementAscend next, IMovement nextnext) {
        if (!Baritone.settings().sprintAscends.value) {
            return false;
        }
        if (!current.getDirection().equals(next.getDirection().below())) {
            return false;
        }
        if (nextnext.getDirection().getX() != next.getDirection().getX() || nextnext.getDirection().getZ() != next.getDirection().getZ()) {
            return false;
        }
        if (!MovementHelper.canWalkOn(ctx, current.getDest().below())) {
            return false;
        }
        if (!MovementHelper.canWalkOn(ctx, next.getDest().below())) {
            return false;
        }
        if (!next.toBreakCached.isEmpty()) {
            return false; // it's breaking
        }
        for (int x = 0; x < 2; x++) {
            for (int y = 0; y < 3; y++) {
                BlockPos chk = current.getSrc().above(y);
                if (x == 1) {
                    chk = chk.offset(current.getDirection());
                }
                if (!MovementHelper.fullyPassable(ctx, chk)) {
                    return false;
                }
            }
        }
        if (MovementHelper.avoidWalkingInto(ctx.world().getBlockState(current.getSrc().above(3)))) {
            return false;
        }
        return !MovementHelper.avoidWalkingInto(ctx.world().getBlockState(next.getDest().above(2))); // codacy smh my head
    }

    private static boolean canSprintFromDescendInto(IPlayerContext ctx, IMovement current, IMovement next) {
        if (next instanceof MovementDescend && next.getDirection().equals(current.getDirection())) {
            return true;
        }
        if (!MovementHelper.canWalkOn(ctx, current.getDest().offset(current.getDirection()))) {
            return false;
        }
        if (next instanceof MovementTraverse && next.getDirection().equals(current.getDirection())) {
            return true;
        }
        return next instanceof MovementDiagonal && Baritone.settings().allowOvershootDiagonalDescend.value;
    }

    private void onChangeInPathPosition() {
        airborneJump = null;
        clearKeys();
        ticksOnCurrent = 0;
    }

    private void clearKeys() {
        // i'm just sick and tired of this snippet being everywhere lol
        behavior.baritone.getInputOverrideHandler().clearAllKeys();
    }

    private void cancel() {
        clearKeys();
        behavior.baritone.getInputOverrideHandler().getBlockBreakHelper().stopBreakingBlock();
        pathPosition = path.length() + 3;
        failed = true;
    }

    @Override
    public int getPosition() {
        return pathPosition;
    }

    public PathExecutor trySplice(PathExecutor next) {
        if (next == null) {
            return cutIfTooLong();
        }
        return SplicedPath.trySplice(path, next.path, false).map(path -> {
            if (!path.getDest().equals(next.getPath().getDest())) {
                throw new IllegalStateException(String.format(
                        "Path has end %s instead of %s after splicing",
                        path.getDest(), next.getPath().getDest()));
            }
            PathExecutor ret = new PathExecutor(behavior, path);
            ret.pathPosition = pathPosition;
            ret.currentMovementOriginalCostEstimate = currentMovementOriginalCostEstimate;
            ret.costEstimateIndex = costEstimateIndex;
            ret.ticksOnCurrent = ticksOnCurrent;
            ret.airborneJump = airborneJump;
            return ret;
        }).orElseGet(this::cutIfTooLong); // dont actually call cutIfTooLong every tick if we won't actually use it, use a method reference
    }

    private PathExecutor cutIfTooLong() {
        if (pathPosition > Baritone.settings().maxPathHistoryLength.value) {
            int cutoffAmt = Baritone.settings().pathHistoryCutoffAmount.value;
            CutoffPath newPath = new CutoffPath(path, cutoffAmt, path.length() - 1);
            if (!newPath.getDest().equals(path.getDest())) {
                throw new IllegalStateException(String.format(
                        "Path has end %s instead of %s after trimming its start",
                        newPath.getDest(), path.getDest()));
            }
            logDebug("Discarding earliest segment movements, length cut from " + path.length() + " to " + newPath.length());
            PathExecutor ret = new PathExecutor(behavior, newPath);
            ret.pathPosition = pathPosition - cutoffAmt;
            ret.currentMovementOriginalCostEstimate = currentMovementOriginalCostEstimate;
            if (costEstimateIndex != null) {
                ret.costEstimateIndex = costEstimateIndex - cutoffAmt;
            }
            ret.ticksOnCurrent = ticksOnCurrent;
            ret.airborneJump = airborneJump;
            return ret;
        }
        return this;
    }

    @Override
    public IPath getPath() {
        return path;
    }

    public boolean failed() {
        return failed;
    }

    public boolean finished() {
        return pathPosition >= path.length();
    }

    public Set<BlockPos> toBreak() {
        return Collections.unmodifiableSet(toBreak);
    }

    public Set<BlockPos> toPlace() {
        return Collections.unmodifiableSet(toPlace);
    }

    public Set<BlockPos> toWalkInto() {
        return Collections.unmodifiableSet(toWalkInto);
    }

    public boolean isSprinting() {
        return sprintNextTick;
    }
}
