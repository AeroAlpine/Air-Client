package baritone.pathing.movement;

import baritone.Baritone;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;

/** Solid foliage cannot be used as footing or crossed by the player's boosted jump. */
public final class LeafClearance {
    private LeafClearance() {}

    public static boolean isLeaves(BlockState state) {
        return state.is(BlockTags.LEAVES);
    }

    public static boolean highJumpClear(CalculationContext context, int x, int y, int z, Direction direction) {
        int nextX = x + direction.getStepX(), nextZ = z + direction.getStepZ();
        int top = y + Math.clamp((int) Math.ceil(Baritone.settings().jumpHeight.value) + 1, 3, 16);
        for (int height = y + 2; height <= top; height++) {
            if (isLeaves(context.get(x, height, z)) || isLeaves(context.get(nextX, height, nextZ))) return false;
        }
        return true;
    }
}
