package baritone.pathing.movement;

import baritone.Baritone;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Air Client: can the landing of a jump be walked to in a few steps? Then the jump is only a
 * shortcut (across the hole of a turn, a U-turn) - the player walks those, and the bot's
 * shortcut jumps were where it fell (big course). Walking = floor under, two blocks of room,
 * one block up or down per step.
 */
public final class WalkReach {
    private WalkReach() {
    }

    /** A jump from (sx,sy,sz) to (tx,ty,tz) is only a shortcut of a short walk. */
    public static boolean shortcut(CalculationContext context, int sx, int sy, int sz, int tx, int ty, int tz) {
        int maxSteps = Baritone.settings().shortcutJumpWalkSteps.value;
        if (maxSteps <= 0) return false;
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        Set<Long> seen = new HashSet<>();
        queue.add(new int[]{sx, sy, sz, 0});
        seen.add(key(sx, sy, sz));
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!queue.isEmpty() && seen.size() < 600) {
            int[] n = queue.poll();
            if (n[0] == tx && n[2] == tz && Math.abs(n[1] - ty) <= 1) return true;
            if (n[3] >= maxSteps) continue;
            for (int[] d : dirs) {
                int x = n[0] + d[0], z = n[2] + d[1];
                for (int dy = 1; dy >= -1; dy--) {
                    int y = n[1] + dy;
                    if (!standable(context, x, y, z)) continue;
                    if (dy == 1 && !MovementHelper.canWalkThrough(context, n[0], n[1] + 2, n[2])) continue;
                    if (seen.add(key(x, y, z))) queue.add(new int[]{x, y, z, n[3] + 1});
                    break;
                }
            }
        }
        return false;
    }

    private static boolean standable(CalculationContext context, int x, int y, int z) {
        return MovementHelper.canWalkOn(context, x, y - 1, z)
                && MovementHelper.canWalkThrough(context, x, y, z)
                && MovementHelper.canWalkThrough(context, x, y + 1, z);
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }
}
