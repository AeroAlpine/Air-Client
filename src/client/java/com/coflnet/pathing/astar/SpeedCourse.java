package com.coflnet.pathing.astar;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Level 12: a course that tests steering at speed (the prediction of where we are next tick).
 * A 1-wide path of single blocks with open edges - sliding past a corner, missing a take-off or
 * not stopping in time means falling off. Built flat at the course height:
 * <ol>
 *   <li>a long straight (full speed), a corner, a straight, a corner the other way;</li>
 *   <li>a diagonal zig-zag of single blocks (corner after corner);</li>
 *   <li>straights with a gap of 1-2 and later 2-3 blocks (parkour at full speed);</li>
 *   <li>a last corner and a dead end: the goal is its last block (stop exactly there).</li>
 * </ol>
 * The seed mirrors the corners left/right and picks the gap widths.
 */
public record SpeedCourse(List<int[]> floor, int[] goal, int gaps) {

    public static SpeedCourse generate(long seed) {
        Random rnd = new Random(seed * 31L + 12L);
        int side = rnd.nextBoolean() ? 1 : -1;
        int gap1 = 1 + rnd.nextInt(2);
        int gap2 = 2 + rnd.nextInt(2);
        Builder b = new Builder();
        // start pad 3x3
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                b.add(dx, dz);
            }
        }
        b.walk(1, 0, 12);
        b.walk(0, side, 6);
        b.walk(1, 0, 8);
        for (int i = 0; i < 4; i++) { // zig-zag: diagonal staircase of single blocks
            b.walk(1, 0, 1);
            b.walk(0, side, 1);
        }
        b.walk(1, 0, 6);
        b.skip(1, 0, gap1);
        b.walk(1, 0, 6);
        b.walk(0, -side, 5);
        b.walk(1, 0, 6);
        b.skip(1, 0, gap2);
        b.walk(1, 0, 5);
        b.walk(0, side, 4);
        b.walk(1, 0, 7); // dead end
        return new SpeedCourse(new ArrayList<>(b.cells), new int[]{b.x, b.z}, gap1 * 10 + gap2);
    }

    private static final class Builder {
        final Set<int[]> cells = new LinkedHashSet<>();
        int x, z;

        void add(int cx, int cz) {
            for (int[] c : cells) {
                if (c[0] == cx && c[1] == cz) return;
            }
            cells.add(new int[]{cx, cz});
        }

        void walk(int dx, int dz, int n) {
            for (int i = 0; i < n; i++) {
                x += dx;
                z += dz;
                add(x, z);
            }
        }

        void skip(int dx, int dz, int n) {
            x += dx * n;
            z += dz * n;
        }
    }
}
