package baritone.pathing.movement;

import baritone.api.pathing.movement.ActionCosts;
import baritone.utils.pathing.MutableMoveResult;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;

/** Restrictions shared by route execution and the A* search started after a correction. */
public final class RouteSafety {
    public static volatile Level mineRoute;
    public static volatile Level combatWorld;
    private record Rejected(Level world, BlockPos from, BlockPos to, long until) {}
    private static volatile Rejected rejected;

    private RouteSafety() {}

    public static void reject(Level world, BlockPos from, BlockPos to) {
        rejected = new Rejected(world, from, to, System.nanoTime() + 4_000_000_000L);
    }

    public static void apply(Moves move, CalculationContext ctx, int x, int y, int z, MutableMoveResult out) {
        move.apply(ctx, x, y, z, out);
        if (out.cost >= ActionCosts.COST_INF) return;
        Rejected edge = rejected;
        if (edge != null && edge.world == ctx.world && edge.from.getX() == x && edge.from.getY() == y
                && edge.from.getZ() == z && edge.to.getX() == out.x && edge.to.getY() == out.y
                && edge.to.getZ() == out.z && System.nanoTime() < edge.until) {
            out.cost = ActionCosts.COST_INF;
            return;
        }
        if (ctx.world == combatWorld && !move.name().startsWith("TELEPORT") && !move.name().startsWith("ETHERWARP")) {
            int height = out.y - y;
            if (move.name().startsWith("PARKOUR")) out.cost += 6;
            if (height > 1) out.cost += 3 * (height - 1);
            if (height < -1) out.cost += 2 * (-height - 1);
        }
        if (ctx.world != mineRoute) return;
        if (overLava(ctx, out.x, out.y, out.z)) {
            out.cost = ActionCosts.COST_INF;
            return;
        }
        if (move.name().startsWith("TELEPORT") || move.name().startsWith("ETHERWARP")) return;
        int dx = out.x - x, dz = out.z - z;
        if (dx == 0 || dz == 0) {
            if (Math.abs(dx) + Math.abs(dz) <= 1) return;
        }
        int steps = 2 * Math.max(Math.abs(dx), Math.abs(dz));
        for (int i = 1; i < steps; i++) {
            double t = (double) i / steps;
            double cx = x + 0.5 + dx * t, cz = z + 0.5 + dz * t;
            int cy = (int) Math.floor(y + (out.y - y) * t);
            for (int sx = -1; sx <= 1; sx += 2) for (int sz = -1; sz <= 1; sz += 2) {
                if (overLava(ctx, (int) Math.floor(cx + 0.30 * sx), cy, (int) Math.floor(cz + 0.30 * sz))) {
                    out.cost = ActionCosts.COST_INF;
                    return;
                }
            }
        }
    }

    public static boolean brakingAtLava(net.minecraft.client.player.LocalPlayer player) {
        var level = mineRoute;
        if (level == null || player == null || player.level() != level || !player.onGround() || player.isInLava()) return false;
        var velocity = player.getDeltaMovement();
        double speed = Math.hypot(velocity.x, velocity.z);
        if (speed < 0.04) return false;
        double lead = 2.0 + 0.30 / speed;
        var sample = BlockPos.containing(player.getX() + lead * velocity.x, player.getY() - 0.01,
                player.getZ() + lead * velocity.z);
        for (int depth = 0; depth <= 8; depth++) {
            var at = sample.below(depth);
            var state = level.getBlockState(at);
            if (state.getFluidState().is(FluidTags.LAVA)) return true;
            if (!state.getCollisionShape(level, at).isEmpty()) return false;
        }
        return false;
    }

    private static boolean overLava(CalculationContext ctx, int x, int y, int z) {
        for (int depth = 0; depth <= 8; depth++) {
            var state = ctx.get(x, y - depth, z);
            if (state.getFluidState().is(FluidTags.LAVA)) return true;
            if (!state.isAir() && MovementHelper.canWalkOn(ctx, x, y - depth, z)) return false;
        }
        return false;
    }
}