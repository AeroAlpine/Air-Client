package com.coflnet.pathing.astar;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * The big steering course (the player runs it to teach the bot how he steers). Five variants,
 * each with every kind of task, in another order, mirrored and with other sizes:
 * straights on 1-3 blocks width, 90 degree corners, 45 degree runs and 135 degree turns
 * (corner + diagonal back), U-turns, zig-zags, stairs, slab steps, single steps, high steps
 * (jump boost), drops of 2-10 blocks, gaps of 1-4 blocks, a low tunnel with a corner, a long
 * 1-wide ridge and an open square with pillars. Every task starts at a checkpoint (fall = back
 * to it). Coordinates are relative to the course origin; y is the floor top (feet height).
 */
public final class BigCourse {
    public enum Kind { FLOOR, CHECK, SLAB, STAIRS, WALL, CEILING, PILLAR, FINISH }

    public record Cell(int x, int y, int z, Kind kind, int facing) {
    }

    public record Checkpoint(int x, int y, int z, float yaw, String task) {
    }

    private static final int[][] DIRS = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}}; // east south west north
    private static final float[] YAWS = {-90f, 0f, 90f, 180f};

    public final List<Cell> cells = new ArrayList<>();
    public final List<Checkpoint> checkpoints = new ArrayList<>();
    public int finishX, finishY, finishZ;
    public final List<String> tasks = new ArrayList<>();

    // turtle
    private int x, y, z, dir, width = 3;
    private int section;
    private final Map<Long, int[]> occupied = new HashMap<>(); // column -> {section, y}
    private boolean collided;

    private BigCourse() {
    }

    public static BigCourse generate(int variant) {
        for (int attempt = 0; attempt < 200; attempt++) {
            BigCourse c = new BigCourse();
            c.build(new Random(variant * 7919L + attempt * 104729L));
            if (!c.collided) return c;
        }
        BigCourse c = new BigCourse();
        c.build(new Random(variant));
        return c;
    }

    private void build(Random rnd) {
        y = 0;
        // start pad
        for (int a = -2; a <= 2; a++) for (int b = -2; b <= 2; b++) put(a, y - 1, b, Kind.FLOOR, 0);
        List<String> plan = new ArrayList<>(List.of("corner", "corner", "corner", "diag", "turn135", "uturn",
                "zigzag", "stairs", "slabs", "step", "highstep", "drop", "drop", "gap", "gap", "gap", "tunnel",
                "ridge", "plaza", "corner1", "corner1", "stairsdown", "diag"));
        java.util.Collections.shuffle(plan, rnd);
        straight(6);
        for (String t : plan) {
            if (collided) return;
            section++;
            // keep the height in a band (drops lower it, stairs raise it)
            if (t.equals("drop") && y < -30) t = "stairs";
            if ((t.equals("stairs") || t.equals("highstep")) && y > 30) t = "drop";
            width = t.equals("ridge") || t.equals("zigzag") || t.equals("corner1") ? 1 : 1 + rnd.nextInt(3);
            checkpoint(t);
            tasks.add(t);
            boolean right = rnd.nextBoolean();
            switch (t) {
                case "corner", "corner1" -> { straight(2 + rnd.nextInt(3)); corner(right); straight(3 + rnd.nextInt(4)); corner(!right); }
                case "diag" -> { straight(2); diag(4 + rnd.nextInt(4), right ? 1 : -1); straight(3); }
                case "turn135" -> { straight(3); corner(right); diag(3 + rnd.nextInt(3), right ? 1 : -1); straight(2);
                    corner(!right); straight(3); }
                case "uturn" -> { straight(3); corner(right); straight(width + 4); corner(right); straight(6 + rnd.nextInt(5));
                    corner(!right); straight(width + 4); corner(!right); straight(3); }
                case "zigzag" -> { straight(2); for (int i = 0; i < 4 + rnd.nextInt(3); i++) diag(1, i % 2 == 0 ? 1 : -1); straight(3); }
                case "stairs" -> { straight(2); stairs(3 + rnd.nextInt(3)); straight(3); }
                case "stairsdown" -> { straight(2); stairsDown(3 + rnd.nextInt(3)); straight(3); }
                case "slabs" -> { straight(2); slabs(4 + rnd.nextInt(3)); straight(3); }
                case "step" -> { straight(3); step(); straight(2); step(); straight(3); }
                case "highstep" -> { straight(3); highStep(2 + rnd.nextInt(2)); straight(3); }
                case "drop" -> { straight(3); drop(new int[]{2, 4, 7, 10}[rnd.nextInt(4)]); straight(4); }
                case "gap" -> { straight(3); gap(1 + rnd.nextInt(4)); straight(4); }
                case "tunnel" -> { int n = 4 + rnd.nextInt(3); tunnel(n); cornerTunnel(right); tunnel(n); }
                case "ridge" -> { straight(12 + rnd.nextInt(6)); }
                case "plaza" -> plaza(rnd);
                default -> straight(4);
            }
            straight(2 + rnd.nextInt(3));
        }
        // finish platform
        section++;
        checkpoint("finish");
        width = 3;
        straight(2);
        for (int a = -1; a <= 1; a++) for (int b = 1; b <= 3; b++) {
            int[] c = at(b, a);
            put(c[0], y - 1, c[1], Kind.FINISH, 0);
        }
        int[] f = at(2, 0);
        finishX = f[0];
        finishY = y;
        finishZ = f[1];
    }

    // ------------------------------------------------------------------ turtle helpers

    private int[] at(int forward, int lateral) {
        int[] d = DIRS[dir];
        // right of the heading: (-dz, dx)
        return new int[]{x + d[0] * forward - d[1] * lateral, z + d[1] * forward + d[0] * lateral};
    }

    private void row(Kind kind) {
        int half = (width - 1) / 2;
        for (int a = -half; a <= width - 1 - half; a++) {
            int[] c = at(0, a);
            put(c[0], y - 1, c[1], kind, 0);
        }
    }

    private void forward() {
        x += DIRS[dir][0];
        z += DIRS[dir][1];
    }

    private void straight(int n) {
        for (int i = 0; i < n; i++) {
            forward();
            row(Kind.FLOOR);
        }
    }

    private void corner(boolean right) {
        int half = (width - 1) / 2;
        for (int b = 1; b <= width; b++) {
            for (int a = -half; a <= width - 1 - half; a++) {
                int[] c = at(b, a);
                put(c[0], y - 1, c[1], Kind.FLOOR, 0);
            }
        }
        for (int i = 0; i <= half; i++) forward();
        dir = (dir + (right ? 1 : 3)) % 4;
    }

    private void cornerTunnel(boolean right) {
        int half = (width - 1) / 2;
        for (int b = 1; b <= width; b++) {
            for (int a = -half; a <= width - 1 - half; a++) {
                int[] c = at(b, a);
                put(c[0], y - 1, c[1], Kind.FLOOR, 0);
                put(c[0], y + 2, c[1], Kind.CEILING, 0);
            }
        }
        for (int i = 0; i <= half; i++) forward();
        dir = (dir + (right ? 1 : 3)) % 4;
    }

    /** 45 degrees: one step forward and one sideways each time (a staircase of blocks). */
    private void diag(int n, int side) {
        for (int i = 0; i < n; i++) {
            forward();
            row(Kind.FLOOR);
            int[] r = at(0, side);
            x = r[0];
            z = r[1];
            row(Kind.FLOOR);
        }
    }

    private void stairs(int n) {
        for (int i = 0; i < n; i++) {
            forward();
            int half = (width - 1) / 2;
            for (int a = -half; a <= width - 1 - half; a++) {
                int[] c = at(0, a);
                put(c[0], y - 1, c[1], Kind.FLOOR, 0);
                put(c[0], y, c[1], Kind.STAIRS, dir);
            }
            y++;
        }
    }

    private void stairsDown(int n) {
        for (int i = 0; i < n; i++) {
            forward();
            y--;
            int half = (width - 1) / 2;
            for (int a = -half; a <= width - 1 - half; a++) {
                int[] c = at(0, a);
                put(c[0], y - 1, c[1], Kind.FLOOR, 0);
                put(c[0], y, c[1], Kind.STAIRS, (dir + 2) % 4); // ascending towards where we came from
            }
        }
        forward();
        row(Kind.FLOOR);
    }

    /** Half-block steps: slab, full block, slab, ... */
    private void slabs(int n) {
        for (int i = 0; i < n; i++) {
            forward();
            int half = (width - 1) / 2;
            for (int a = -half; a <= width - 1 - half; a++) {
                int[] c = at(0, a);
                put(c[0], y - 1, c[1], Kind.FLOOR, 0);
                if (i % 2 == 0) put(c[0], y, c[1], Kind.SLAB, 0);
            }
            if (i % 2 == 1) {
                // the full step: floor one up
                int h2 = (width - 1) / 2;
                for (int a = -h2; a <= width - 1 - h2; a++) {
                    int[] c = at(0, a);
                    put(c[0], y, c[1], Kind.FLOOR, 0);
                }
                y++;
            }
        }
        if (n % 2 == 1) { // ended on a slab: one full block up
            forward();
            int half = (width - 1) / 2;
            for (int a = -half; a <= width - 1 - half; a++) {
                int[] c = at(0, a);
                put(c[0], y, c[1], Kind.FLOOR, 0);
            }
            y++;
        }
    }

    private void step() {
        forward();
        y++;
        row(Kind.FLOOR);
    }

    /** A wall of {@code h} blocks to jump up (jump boost). */
    private void highStep(int h) {
        forward();
        int half = (width - 1) / 2;
        for (int a = -half; a <= width - 1 - half; a++) {
            int[] c = at(0, a);
            for (int k = 0; k < h; k++) put(c[0], y - 1 + k, c[1], Kind.WALL, 0);
        }
        y += h;
        row(Kind.FLOOR);
    }

    private void drop(int h) {
        forward();
        y -= h;
        row(Kind.FLOOR);
    }

    private void gap(int n) {
        for (int i = 0; i < n; i++) forward();
        forward();
        row(Kind.FLOOR);
    }

    private void tunnel(int n) {
        for (int i = 0; i < n; i++) {
            forward();
            row(Kind.FLOOR);
            int half = (width - 1) / 2;
            for (int a = -half; a <= width - 1 - half; a++) {
                int[] c = at(0, a);
                put(c[0], y + 2, c[1], Kind.CEILING, 0);
            }
        }
    }

    /** An open 9x9 square with a few 2-high pillars to weave through; out on the far side. */
    private void plaza(Random rnd) {
        forward();
        for (int b = 0; b < 9; b++) {
            for (int a = -4; a <= 4; a++) {
                int[] c = at(b, a);
                put(c[0], y - 1, c[1], Kind.FLOOR, 0);
            }
        }
        for (int i = 0; i < 5; i++) {
            int b = 2 + rnd.nextInt(5), a = -3 + rnd.nextInt(7);
            int[] c = at(b, a);
            put(c[0], y, c[1], Kind.PILLAR, 0);
            put(c[0], y + 1, c[1], Kind.PILLAR, 0);
        }
        int side = rnd.nextInt(5) - 2;
        for (int i = 0; i < 8; i++) forward();
        int[] r = at(0, side);
        x = r[0];
        z = r[1];
        width = 1;
        straight(1);
    }

    private void checkpoint(String task) {
        // stand on the current floor, looking along the course
        checkpoints.add(new Checkpoint(x, y, z, YAWS[dir], task));
        put(x, y - 1, z, Kind.CHECK, 0);
    }

    private void put(int px, int py, int pz, Kind kind, int facing) {
        long key = ((long) px << 32) ^ (pz & 0xffffffffL);
        int[] old = occupied.get(key);
        if (old != null && old[0] < section - 1 && Math.abs(old[1] - py) < 5) {
            collided = true; // the course would run into an older part of itself
        }
        if (old == null || old[0] < section) occupied.put(key, new int[]{section, py});
        cells.add(new Cell(px, py, pz, kind, facing));
    }
}
