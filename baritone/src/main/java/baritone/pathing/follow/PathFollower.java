package baritone.pathing.follow;

import baritone.Baritone;
import baritone.api.pathing.movement.IMovement;
import baritone.api.utils.BetterBlockPos;
import baritone.behavior.LookBehavior;
import baritone.pathing.movement.Movement;
import baritone.pathing.movement.movements.*;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.core.Direction;

import java.util.ArrayList;
import java.util.List;

/**
 * Air Client: our own steering along Baritone's path (Baritone only plans the blocks).
 *
 * <p>Like the player in his recorded runs: the view (= what the server sees) turns towards a point
 * a little ahead on the path with the human turn profile, W and sprint are held, and nothing
 * else is pressed unless it is needed. Whether it is needed is not guessed per case (Baritone's
 * movements braked, sneaked and jumped with rules made for vanilla speed - at 400 % each one went
 * wrong somewhere else): every tick the follower tries its choices on a copy of the vanilla
 * movement physics ({@link PlayerSim}) about a second ahead:
 * <ul>
 * <li>full speed now, if after it there is still a way to stop or go on without falling
 *     (letting go, sneaking or a jump, a few ticks later);</li>
 * <li>otherwise let go of W (the slide stops in ~1 block);</li>
 * <li>sneak only when even that slides off (a tight corner, the last block before an edge) -
 *     at least half a second, never on a straight;</li>
 * <li>jump where the path needs one, at the first tick the jump lands on the path.</li>
 * </ul>
 * Never S on a straight, never a turn round for a path that is just behind (a short step back
 * with the keys instead).
 */
public final class PathFollower {

    public static final int FULL = 0, COAST = 1, SNEAK_W = 2, SNEAK = 3;
    private static final double NEG = Double.NEGATIVE_INFINITY;
    private static final int[] JS = {0, 1, 2, 3, 4, 6, 8, 11, 15};
    private static final int SNEAK_MIN_TICKS = 10;

    /** The followed line: node feet points (standing height), arc length, jump segments. */
    private double[] px = new double[0], py = new double[0], pz = new double[0], cum = new double[0];
    private boolean[] jumpSeg = new boolean[0];
    private double[] minYAround = new double[0];
    private int nSeg;
    /** Segments of the current path (the rest come from the next path). */
    private int ownSegs;
    /** Nothing follows the line's end: stop there. */
    private boolean hardEnd;
    /** The movement index where Baritone's own movement code takes over again (-1: none). */
    private int cutAt = -1;
    private Object builtFor, builtForNext;
    private int builtFrom;

    private PlayerSim sim;
    private float maxTurn;

    // real-tick state
    private int progressSeg;
    private int sneakUntil;
    private int backTicks, lastBackTick;
    private PlayerSim.State predicted;
    private static double errSum, errMax;
    private static int errN, ticks;
    private static final int[] modeCount = new int[6];

    // per-policy-call outputs
    private float lastDesiredYaw;
    private boolean lastBack;
    private boolean jumpZone;
    private double jumpTargetArc;

    /** Which movements this follower walks itself (no block breaking or placing, no warps). */
    public static boolean canFollow(IMovement m) {
        if (!(m instanceof MovementTraverse || m instanceof MovementDiagonal || m instanceof MovementAscend
                || m instanceof MovementDescend || m instanceof MovementFall || m instanceof MovementParkour
                || m instanceof MovementLongJump || m instanceof MovementHighAscend)) {
            return false;
        }
        Movement mm = (Movement) m;
        return (mm.toBreakCached == null || mm.toBreakCached.isEmpty())
                && (mm.toPlaceCached == null || mm.toPlaceCached.isEmpty());
    }

    /** Result of one real tick: the movement index the player is on now, -1 = done with this path. */
    public static final class Tick {
        public int pathPosition;
        public boolean forward, back, left, right, jump, sneak, sprint;
        public float yaw;
        public boolean turn;
        public boolean safeToCancel;
    }

    public void reset(int pathPosition) {
        progressSeg = pathPosition;
        predicted = null;
    }

    /**
     * Steer one tick. {@code movements}: the current path; {@code next}: the planned path after it
     * (may be null).
     */
    public Tick tick(LocalPlayer player, List<IMovement> movements, List<IMovement> next, int pathPosition) {
        sim = PlayerSim.from(player);
        maxTurn = Baritone.settings().maxYawChangePerTick.value;
        if (builtFor != movements || builtForNext != next || builtFrom > pathPosition) {
            build(movements, next, pathPosition);
        }
        if (progressSeg < pathPosition) progressSeg = pathPosition;
        PlayerSim.State now = PlayerSim.State.from(player);
        debugCompare(now);

        Proj pr = new Proj();
        project(now.x, now.y, now.z, progressSeg, pr);
        if (pr.ok && pr.seg > progressSeg) progressSeg = pr.seg;
        updateJumpZone(pr);

        int tick = player.tickCount;
        now.sneakHold = Math.max(0, sneakUntil - tick);

        int mode;
        boolean jump = false;
        if (now.onGround) {
            double vFull = planValue(now, FULL, false);
            double vJump = jumpZone ? planValue(now, FULL, true) : NEG;
            if (vJump > NEG && lastPlanArc >= jumpTargetArc - 0.3) {
                mode = FULL;
                jump = true;
            } else if (vFull > NEG) {
                mode = FULL;
            } else if (planValue(now, COAST, false) > NEG) {
                mode = COAST;
            } else if (planValue(now, SNEAK_W, false) > NEG) {
                mode = SNEAK_W;
            } else {
                mode = SNEAK_W; // nothing is safe: on along the path slowly, sneaking holds at edges
            }
        } else {
            double vFull = planValue(now, FULL, false);
            double vCoast = planValue(now, COAST, false);
            mode = vCoast > vFull + 0.3 ? COAST : FULL;
        }
        if ((mode == SNEAK_W || mode == SNEAK) && now.sneakHold == 0) {
            sneakUntil = tick + SNEAK_MIN_TICKS;
            now.sneakHold = SNEAK_MIN_TICKS;
        }
        modeCount[jump ? 4 : mode]++;

        // the real keys: the same policy as in the simulation
        PlayerSim.State s = now.copy();
        int[] seg = {progressSeg};
        PlayerSim.Keys k = new PlayerSim.Keys();
        control(s, seg, mode, jump, k);
        boolean back = lastBack;
        if (back) {
            if (tick - lastBackTick > 2) backTicks = 0;
            lastBackTick = tick;
            if (++backTicks > 20) {
                // stepped back long enough: turn towards it instead (never walk backwards for long)
                back = false;
            }
        }
        Tick t = new Tick();
        t.yaw = back ? player.getYRot() : lastDesiredYaw;
        t.turn = true;
        boolean sneak = k.sneak || now.sneakHold > 0;
        t.forward = k.forward > 0;
        t.back = k.forward < 0;
        t.left = k.strafe > 0;
        t.right = k.strafe < 0;
        t.jump = k.jump;
        t.sneak = sneak && now.onGround;
        t.sprint = k.sprint && k.forward > 0 && !sneak;
        sim.step(s, k);
        predicted = s;

        // where are we on Baritone's path
        t.safeToCancel = now.onGround;
        int pos = progressSeg;
        if (cutAt >= 0 && pos >= cutAt - 1 && pr.ok && (pos >= cutAt || pr.t > 0.999 && pr.hd < 0.45)) {
            t.pathPosition = cutAt; // Baritone's movement (a warp, breaking) goes on from here
        } else if (pos >= ownSegs) {
            t.pathPosition = -1; // on the next path already
        } else if (pos == ownSegs - 1 && pr.ok && pr.t > 0.999 && pr.hd < 0.45
                && (!hardEnd || now.onGround && now.speed() < 0.08 || ownSegs < nSeg)) {
            t.pathPosition = -1;
        } else {
            t.pathPosition = Math.max(pathPosition, pos);
        }
        if (Baritone.settings().followerDebug.value && ++ticks % 100 == 0) {
            System.out.printf(java.util.Locale.ROOT, "[follower] prediction error avg %.4f max %.3f over %d ticks, modes full %d coast %d sneakW %d sneak %d jump %d%n",
                    errN == 0 ? 0 : errSum / errN, errMax, errN, modeCount[0], modeCount[1], modeCount[2], modeCount[3], modeCount[4]);
            errSum = 0;
            errMax = 0;
            errN = 0;
            java.util.Arrays.fill(modeCount, 0);
        }
        return t;
    }

    private void debugCompare(PlayerSim.State now) {
        if (predicted == null) return;
        double e = Math.sqrt(sq(predicted.x - now.x) + sq(predicted.y - now.y) + sq(predicted.z - now.z));
        if (e < 2) {
            errSum += e;
            errMax = Math.max(errMax, e);
            errN++;
        }
        predicted = null;
    }

    private static double sq(double v) {
        return v * v;
    }

    // ------------------------------------------------------------------ the line

    private void build(List<IMovement> movements, List<IMovement> next, int from) {
        builtFor = movements;
        builtForNext = next;
        builtFrom = from;
        List<IMovement> line = new ArrayList<>();
        // the whole current path (indices = movement indices), cut at the first move we do not walk
        int own = movements.size();
        boolean cut = false;
        for (int i = 0; i < movements.size(); i++) {
            if (i >= from && !canFollow(movements.get(i))) {
                own = i;
                cut = true;
                break;
            }
            line.add(movements.get(i));
        }
        ownSegs = own;
        cutAt = cut ? own : -1;
        if (!cut && next != null && !next.isEmpty()
                && next.get(0).getSrc().equals(movements.get(movements.size() - 1).getDest())) {
            for (IMovement m : next) {
                if (!canFollow(m)) break;
                line.add(m);
            }
        }
        hardEnd = line.size() == own;
        nSeg = line.size();
        int n = nSeg + 1;
        px = new double[n];
        py = new double[n];
        pz = new double[n];
        cum = new double[n];
        jumpSeg = new boolean[Math.max(1, nSeg)];
        for (int i = 0; i < nSeg; i++) {
            IMovement m = line.get(i);
            BetterBlockPos a = m.getSrc();
            if (i == 0) setNode(0, a);
            setNode(i + 1, m.getDest());
        }
        for (int i = 0; i < nSeg; i++) {
            IMovement m = line.get(i);
            double h = Math.hypot(px[i + 1] - px[i], pz[i + 1] - pz[i]);
            cum[i + 1] = cum[i] + h + Math.abs(py[i + 1] - py[i]) * 0.3;
            jumpSeg[i] = m instanceof MovementParkour || m instanceof MovementLongJump || m instanceof MovementHighAscend
                    || py[i + 1] - py[i] > sim.stepHeight + 0.01;
        }
        minYAround = new double[n];
        for (int i = 0; i < n; i++) {
            double min = py[i];
            for (int j = Math.max(0, i - 1); j <= Math.min(n - 1, i + 9); j++) min = Math.min(min, py[j]);
            minYAround[i] = min;
        }
    }

    private void setNode(int i, BetterBlockPos p) {
        px[i] = p.x + 0.5;
        pz[i] = p.z + 0.5;
        py[i] = standY(p);
    }

    /** The height the player stands at on this path node (slabs, carpets, stairs). */
    private double standY(BetterBlockPos p) {
        VoxelShape feet = sim.shapeAt(p.x, p.y, p.z);
        if (!feet.isEmpty()) {
            double top = feet.max(Direction.Axis.Y) - p.y;
            if (top <= 0.6) return p.y + top;
        }
        VoxelShape below = sim.shapeAt(p.x, p.y - 1, p.z);
        if (!below.isEmpty()) return below.max(Direction.Axis.Y);
        return p.y;
    }

    private static final class Proj {
        boolean ok;
        int seg;
        double t, hd, yRef, yLo, arc;
    }

    private void project(double x, double y, double z, int hint, Proj out) {
        out.ok = false;
        if (nSeg == 0) return;
        int a = Math.max(0, hint - 1), b = Math.min(nSeg - 1, hint + 8);
        double best = Double.MAX_VALUE;
        for (int i = a; i <= b; i++) {
            double ax = px[i], az = pz[i], dx = px[i + 1] - ax, dz = pz[i + 1] - az;
            double l2 = dx * dx + dz * dz;
            double t = l2 < 1.0E-9 ? 1 : Mth.clamp(((x - ax) * dx + (z - az) * dz) / l2, 0, 1);
            double cx = ax + dx * t, cz = az + dz * t;
            double hd = Math.hypot(x - cx, z - cz);
            double lo = Math.min(py[i], py[i + 1]) - 1.0, hi = Math.max(py[i], py[i + 1]) + 6.0;
            double pen = y < lo ? lo - y : y > hi ? y - hi : 0;
            double cost = hd + pen * 2;
            if (cost <= best + 1.0E-6) {
                best = cost;
                out.ok = true;
                out.seg = i;
                out.t = t;
                out.hd = hd;
                out.yRef = py[i] + (py[i + 1] - py[i]) * t;
                out.yLo = Math.min(py[i], py[i + 1]);
                out.arc = cum[i] + (cum[i + 1] - cum[i]) * t;
            }
        }
    }

    private void updateJumpZone(Proj pr) {
        jumpZone = false;
        if (!pr.ok) return;
        for (int i = pr.seg; i < nSeg && i <= pr.seg + 6; i++) {
            if (cum[i] - pr.arc > 6.0) break;
            if (jumpSeg[i]) {
                jumpZone = true;
                jumpTargetArc = cum[i + 1];
                return;
            }
        }
    }

    /** Point {@code dist} blocks (horizontally) further along the line from the projection. */
    private double[] along(Proj pr, double dist) {
        int i = pr.seg;
        double t = pr.t;
        double left = dist;
        while (true) {
            double sx = px[i + 1] - px[i], sz = pz[i + 1] - pz[i];
            double len = Math.hypot(sx, sz);
            double rest = len * (1 - t);
            if (rest >= left || i == nSeg - 1) {
                double f = len < 1.0E-9 ? 1 : Math.min(1, t + left / len);
                return new double[]{px[i] + sx * f, py[i] + (py[i + 1] - py[i]) * f, pz[i] + sz * f, i};
            }
            left -= rest;
            i++;
            t = 0;
        }
    }

    private boolean supported(double x, double y, double z) {
        return !sim.shapeAt(Mth.floor(x), Mth.floor(y - 1.0E-3), Mth.floor(z)).isEmpty();
    }

    /** The straight line on this floor height has a floor under it all the way (cutting a corner). */
    private boolean lineSupported(double x0, double z0, double x1, double z1, double y) {
        double d = Math.hypot(x1 - x0, z1 - z0);
        for (double t = 0.3; t < d; t += 0.3) {
            double f = t / d;
            if (!supported(x0 + (x1 - x0) * f, y, z0 + (z1 - z0) * f)) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ the policy

    private final Proj cp = new Proj();

    /** Keys and turn of one tick for this mode (the same in the simulation and for real). */
    private void control(PlayerSim.State s, int[] seg, int mode, boolean jump, PlayerSim.Keys k) {
        k.forward = 0;
        k.strafe = 0;
        k.jump = false;
        k.sneak = false;
        k.sprint = false;
        project(s.x, s.y, s.z, seg[0], cp);
        lastBack = false;
        if (!cp.ok) {
            lastDesiredYaw = s.yaw;
            return;
        }
        if (cp.seg > seg[0]) seg[0] = cp.seg;
        double speed = s.speed();
        double reach = Mth.clamp(0.9 + speed * 2.2, 1.0, 3.0);
        double[] p = along(cp, reach);
        if (s.onGround && (int) p[3] != cp.seg) {
            // cutting a corner: only as far as there is floor under the straight line
            while (reach > 0.8 && Math.abs(p[1] - s.y) < 0.3 && !lineSupported(s.x, s.z, p[0], p[2], s.y)) {
                reach -= 0.5;
                p = along(cp, reach);
            }
        }
        double tx = p[0] - s.x, tz = p[2] - s.z;
        double dist = Math.hypot(tx, tz);
        float desired = dist < 0.05 ? s.yaw : (float) Math.toDegrees(Math.atan2(-tx, tz));
        float delta = Mth.wrapDegrees(desired - s.yaw);
        boolean back = Math.abs(delta) > 110f && dist < 2.5 && s.onGround;
        lastBack = back;
        lastDesiredYaw = s.yaw + delta;
        if (!back) {
            s.yaw += Math.signum(delta) * LookBehavior.humanTurnStep(Math.abs(delta), maxTurn);
        }
        if (mode == COAST || mode == SNEAK) {
            k.sneak = mode == SNEAK;
            return;
        }
        float rel = Mth.wrapDegrees(desired - s.yaw);
        if (back) {
            double r = Math.toRadians(rel);
            double f = Math.cos(r), left = -Math.sin(r);
            k.forward = f > 0.38 ? 1 : f < -0.38 ? -1 : 0;
            k.strafe = left > 0.38 ? 1 : left < -0.38 ? -1 : 0;
        } else {
            k.forward = 1;
            if (rel < -30f) k.strafe = 1;
            else if (rel > 30f) k.strafe = -1;
        }
        k.sneak = mode == SNEAK_W;
        k.sprint = mode == FULL && k.forward > 0;
        k.jump = jump;
    }

    // ------------------------------------------------------------------ the search

    private final Proj ck = new Proj();
    /** Arc reached by the last {@link #planValue} plan (for the jump decision). */
    private double lastPlanArc;

    /** One checked tick: false = this plan falls (or leaves the path). */
    private boolean stepChecked(PlayerSim.State s, int[] seg, int mode, boolean jump, PlayerSim.Keys k) {
        control(s, seg, mode, jump, k);
        sim.step(s, k);
        project(s.x, s.y, s.z, seg[0], ck);
        int idx = Math.min(seg[0], minYAround.length - 1);
        if (s.y < minYAround[idx] - 1.2) return false; // fell below the path
        if (s.onGround) {
            if (!ck.ok || ck.hd > 1.2 || s.y < ck.yLo - 0.7) return false;
            if (ck.seg > seg[0]) seg[0] = ck.seg;
        }
        return true;
    }

    private double score(PlayerSim.State s, int seg) {
        project(s.x, s.y, s.z, seg, ck);
        if (!ck.ok) return NEG;
        return ck.arc - 0.5 * ck.hd;
    }

    /** Best safe continuation after doing {@code mode} now (NEG: every continuation falls). */
    private double planValue(PlayerSim.State s0, int mode, boolean jump) {
        PlayerSim.State s = s0.copy();
        int[] seg = {progressSeg};
        PlayerSim.Keys k = new PlayerSim.Keys();
        lastPlanArc = NEG;
        if (jump) {
            double v = tailJump(s, seg[0], true, false);
            lastPlanArc = v;
            return v;
        }
        if (!stepChecked(s, seg, mode, false, k)) return NEG;
        boolean sneakNow = mode == SNEAK || mode == SNEAK_W;
        if (sneakNow && s.sneakHold == 0) s.sneakHold = SNEAK_MIN_TICKS - 1;
        double best = NEG;
        PlayerSim.State p = s.copy();
        int[] sg = {seg[0]};
        int ji = 0;
        for (int step = 0; step <= JS[JS.length - 1]; step++) {
            if (step == JS[ji]) {
                ji++;
                double c = tailCoast(p, sg[0]);
                if (c == NEG) c = tailSneak(p, sg[0]);
                if (jumpZone && p.onGround) c = Math.max(c, tailJump(p, sg[0], false, true));
                if (c > best) best = c;
            }
            if (!stepChecked(p, sg, FULL, false, k)) break;
        }
        lastPlanArc = best;
        return best;
    }

    private double tailCoast(PlayerSim.State s0, int seg0) {
        PlayerSim.State s = s0.copy();
        int[] seg = {seg0};
        PlayerSim.Keys k = new PlayerSim.Keys();
        for (int i = 0; i < 40; i++) {
            if (s.onGround && s.speed() < 0.03) break;
            if (!stepChecked(s, seg, COAST, false, k)) return NEG;
        }
        if (!s.onGround) return NEG;
        // at rest the middle of the feet has a floor (an edge-hang is a sim error away from a fall)
        if (!supported(s.x, s.y, s.z)) return NEG;
        return score(s, seg[0]);
    }

    private double tailSneak(PlayerSim.State s0, int seg0) {
        PlayerSim.State s = s0.copy();
        int[] seg = {seg0};
        PlayerSim.Keys k = new PlayerSim.Keys();
        if (!s.onGround) return NEG;
        for (int i = 0; i < 20; i++) {
            if (!stepChecked(s, seg, SNEAK_W, false, k)) return NEG;
        }
        return score(s, seg[0]) - 1.0;
    }

    /** Jump now (on the ground), steer in the air with or without W, slide out after landing. */
    private double tailJump(PlayerSim.State s0, int seg0, boolean both, boolean ignored) {
        if (!s0.onGround) return NEG;
        double best = NEG;
        for (int variant = 0; variant < 2; variant++) {
            PlayerSim.State s = s0.copy();
            int[] seg = {seg0};
            PlayerSim.Keys k = new PlayerSim.Keys();
            if (!stepChecked(s, seg, FULL, true, k)) continue;
            boolean ok = true;
            for (int i = 0; i < 60 && !s.onGround; i++) {
                if (!stepChecked(s, seg, variant == 0 ? FULL : COAST, false, k)) {
                    ok = false;
                    break;
                }
            }
            if (!ok || !s.onGround) continue;
            double v = tailCoast(s, seg[0]);
            if (v == NEG) v = tailSneak(s, seg[0]);
            if (v > best) best = v;
        }
        return best;
    }

}
