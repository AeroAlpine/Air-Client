package baritone.pathing.path;

import baritone.api.pathing.movement.IMovement;
import baritone.api.utils.BetterBlockPos;
import baritone.api.utils.IPlayerContext;
import baritone.pathing.movement.Movement;
import baritone.pathing.movement.MovementHelper;
import baritone.pathing.movement.movements.MovementDiagonal;
import baritone.pathing.movement.movements.MovementTraverse;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Pulls short, level runs tight while keeping the original executor and movement guards. */
public final class DirectWalkLine {
    private static final int LOOKAHEAD = 7;
    private static final double SIDE_ROOM = 0.34;
    private static final double MAX_CROSS_TRACK = 0.78;

    private DirectWalkLine() {}

    public static int landingIndex(IPlayerContext ctx, List<IMovement> moves, int pathPosition) {
        if (!ctx.player().onGround() || pathPosition >= moves.size()) return pathPosition;
        var pos = ctx.player().position();
        var feet = ctx.playerFeet();
        var current = moves.get(pathPosition);
        if (feet.equals(current.getSrc()) || feet.equals(current.getDest())) return pathPosition;
        int stop = Math.min(moves.size(), pathPosition + 48);
        // Exact footing wins. A flat overshoot and the final waypoint count as landings too.
        for (int i = pathPosition + 1; i <= stop; i++) {
            var node = moves.get(i - 1).getDest();
            if (node.equals(feet) && Math.abs(pos.y - MovementHelper.floorHeight(ctx, node)) < 0.55) return i;
        }
        int best = pathPosition;
        double bestDistance = Math.min(3.5 * 3.5, segmentDistance(pos, current) - 0.1);
        for (int i = pathPosition + 1; i < stop; i++) {
            var move = moves.get(i);
            if (!(move instanceof MovementTraverse || move instanceof MovementDiagonal)) continue;
            if (move.getSrc().getY() != move.getDest().getY()) continue;
            double distance = segmentDistance(pos, move);
            if (distance >= bestDistance || !clearJoin(ctx, move.getDest())) continue;
            best = i + 1;
            bestDistance = distance;
        }
        return best;
    }

    public static boolean coastingPastMove(IPlayerContext ctx, List<IMovement> moves, int index) {
        var player = ctx.player();
        if (index >= moves.size() || player.onGround() || player.getDeltaMovement().y >= 0
                || player.isInWater() || player.isInLava() || player.onClimbable() || player.isFallFlying()) return false;
        var move = moves.get(index);
        if (!(move instanceof MovementTraverse || move instanceof MovementDiagonal
                || move instanceof baritone.pathing.movement.movements.MovementFall
                || move instanceof baritone.pathing.movement.movements.MovementDescend)) return false;
        Vec3 pos = player.position(), v = player.getDeltaMovement();
        Vec3 past = pos.subtract(Vec3.atBottomCenterOf(move.getDest()));
        if (Math.hypot(v.x, v.z) < 0.12 || past.x * v.x + past.z * v.z < 0.1) return false;
        double nextX = pos.x + v.x, nextZ = pos.z + v.z;
        for (int i = index + 1; i < Math.min(index + 32, moves.size()); i++) {
            var node = moves.get(i).getDest();
            if (Math.abs(node.getX() + 0.5 - nextX) > 0.75 || Math.abs(node.getZ() + 0.5 - nextZ) > 0.75) continue;
            double height = pos.y - MovementHelper.floorHeight(ctx, node);
            if (height > 0 && height <= 3 && ctx.world().hasChunkAt(node)
                    && MovementHelper.canWalkOn(ctx, node.below()) && ctx.world().getFluidState(node).isEmpty()) return true;
        }
        return false;
    }

    private static double segmentDistance(Vec3 pos, IMovement move) {
        Vec3 from = Vec3.atBottomCenterOf(move.getSrc());
        Vec3 delta = Vec3.atBottomCenterOf(move.getDest()).subtract(from);
        double t = Math.clamp(pos.subtract(from).dot(delta) / Math.max(0.001, delta.lengthSqr()), 0, 1);
        return pos.distanceToSqr(from.add(delta.scale(t)));
    }

    public static boolean clearJoin(IPlayerContext ctx, BlockPos node) {
        var player = ctx.player();
        Vec3 from = player.position();
        if (!ctx.world().hasChunkAt(node) || Math.abs(MovementHelper.floorHeight(ctx, node) - from.y) > 0.06)
            return false;
        double dx = node.getX() + 0.5 - from.x, dz = node.getZ() + 0.5 - from.z;
        double length = Math.hypot(dx, dz);
        if (length > 4.75) return false;
        int steps = Math.max(1, (int)Math.ceil(length / 0.25));
        var body = player.getBoundingBox().deflate(0.001);
        for (int step = 0; step <= steps; step++) {
            double t = (double) step / steps;
            var box = body.move(dx * t, 0, dz * t);
            if (!ctx.world().noCollision(player, box)) return false;
            for (double x : new double[]{box.minX, box.maxX}) for (double z : new double[]{box.minZ, box.maxZ}) {
                var under = BlockPos.containing(x, from.y - 0.02, z);
                if (!ctx.world().hasChunkAt(under) || !ctx.world().getFluidState(under).isEmpty()) return false;
                var support = new AABB(x - 0.001, from.y - 0.04, z - 0.001, x + 0.001, from.y, z + 0.001);
                if (!ctx.world().getBlockCollisions(player, support).iterator().hasNext()) return false;
            }
        }
        return true;
    }

    public static int target(IPlayerContext ctx, List<IMovement> moves, int first, BetterBlockPos feet) {
        var player = ctx.player();
        if (!player.onGround() || player.isInWater() || player.isInLava()
                || Math.abs(player.getY() - feet.getY()) > 0.06) {
            return first;
        }

        int end = first;
        while (end < moves.size() && end < first + LOOKAHEAD) {
            IMovement move = moves.get(end);
            if (!(move instanceof MovementTraverse || move instanceof MovementDiagonal)
                    || move.getSrc().getY() != feet.getY() || move.getDest().getY() != feet.getY()) break;
            end++;
        }
        Vec3 from = player.position();
        for (int i = end - 1; i > first; i--) {
            BlockPos destination = moves.get(i).getDest();
            if (withinPath(moves, first, i, from, destination) && clear(ctx, moves, first, i, from, destination)) return i;
        }
        return first;
    }

    private static boolean withinPath(List<IMovement> moves, int first, int last, Vec3 from, BlockPos target) {
        double dx = target.getX() + 0.5 - from.x, dz = target.getZ() + 0.5 - from.z;
        double length = Math.hypot(dx, dz);
        if (length < 1.0) return false;
        double lastProgress = -0.35;
        for (int i = first; i < last; i++) {
            var node = moves.get(i).getDest();
            double x = node.getX() + 0.5 - from.x, z = node.getZ() + 0.5 - from.z;
            double progress = (x * dx + z * dz) / length;
            if (progress < lastProgress || Math.abs((x * dz - z * dx) / length) > MAX_CROSS_TRACK) return false;
            lastProgress = progress;
        }
        return true;
    }

    private static boolean clear(IPlayerContext ctx, List<IMovement> moves, int first, int last, Vec3 from, BlockPos target) {
        double dx = target.getX() + 0.5 - from.x, dz = target.getZ() + 0.5 - from.z;
        int steps = (int) Math.ceil(Math.hypot(dx, dz) / 0.30);
        int y = target.getY();
        var world = ctx.world();
        int progress = first;
        for (int step = 0; step <= steps; step++) {
            double t = (double) step / steps;
            double x = from.x + dx * t, z = from.z + dz * t;
            BetterBlockPos at = new BetterBlockPos(x, y, z);
            // Each sampled tile must belong to the original moves in order.
            // This keeps Baritone's own completion and validity checks applicable.
            while (progress <= last && !((Movement) moves.get(progress)).getValidPositions().contains(at)) progress++;
            if (progress > last) return false;
            if (world.getBlockCollisions(ctx.player(), new AABB(x - SIDE_ROOM, y + 0.01, z - SIDE_ROOM,
                    x + SIDE_ROOM, y + ctx.player().getBbHeight(), z + SIDE_ROOM)).iterator().hasNext()) return false;
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    BlockPos floor = BlockPos.containing(x + sx * SIDE_ROOM, y - 1, z + sz * SIDE_ROOM);
                    if (!world.hasChunk(floor.getX() >> 4, floor.getZ() >> 4)
                            || !world.getBlockState(floor).isCollisionShapeFullBlock(world, floor)
                            || !MovementHelper.canWalkOn(ctx, BetterBlockPos.from(floor))) return false;
                }
            }
        }
        return true;
    }
}
