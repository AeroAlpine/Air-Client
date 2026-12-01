package com.coflnet.pathing.astar;

import baritone.pathing.follow.PlayerSim;
import net.minecraft.world.phys.Vec3;

/** Short predictions for the sections where a steering mistake can leave the floor. */
final class CorridorMotion {
    record Input(int forward, int strafe, boolean jump, boolean sneak, boolean sprint) {
        private PlayerSim.Keys keys() {
            var keys = new PlayerSim.Keys();
            keys.forward = forward;
            keys.strafe = strafe;
            keys.jump = jump;
            keys.sneak = sneak;
            keys.sprint = sprint;
            return keys;
        }
    }

    static final Input COAST = new Input(0, 0, false, false, false);
    static final Input WALK = new Input(1, 0, false, false, false);
    private static final Input SNEAK = new Input(0, 0, false, true, false);
    private static final Input FINE_STEP = new Input(1, 0, false, true, false);
    private static final Input BACK = new Input(-1, 0, false, false, false);
    private static final Input[] NORMAL = {WALK, COAST, BACK, FINE_STEP};
    private static final Input[] GUARDED = {FINE_STEP, SNEAK, new Input(-1, 0, false, true, false)};
    private static final int[] STRAIGHT = {0};
    private static final int[] STRAFE_CHOICES = {0, 1, -1};

    private CorridorMotion() {}

    // 989 consecutive grounded coast samples had a median velocity ratio of 0.546.
    // On ordinary ground the remaining displacement is v + v*r + v*r*r ...
    private static final double COAST_TICKS = 1.0 / (1.0 - 0.546);

    /** Check actual floor under the player's footprint, including where the next W tick could lead. */
    static boolean edgeRisk(PlayerSim sim, PlayerSim.State state, boolean alreadyGuarded) {
        if (!state.onGround) return false;
        double inset = alreadyGuarded ? 0.36 : 0.29;
        var probe = state.copy();
        var forward = WALK.keys();
        var coast = COAST.keys();
        for (int tick = 0; tick < 5; tick++) {
            for (int x = -1; x <= 1; x += 2) {
                for (int z = -1; z <= 1; z += 2) {
                    if (!sim.floorUnder(probe.x + x * inset, probe.y, probe.z + z * inset)) return true;
                }
            }
            sim.step(probe, tick == 0 ? forward : coast);
        }
        return false;
    }

    static Input walk(PlayerSim sim, PlayerSim.State state, PathCorridor.Section section, Vec3 aim,
                      boolean stopAtEnd, boolean guard, Input previous) {
        Vec3 feet = new Vec3(state.x, state.y, state.z);
        Vec3 resting = feet.add(state.vx * COAST_TICKS, 0, state.vz * COAST_TICKS);
        double startOffset = Math.abs(section.lateral(feet));
        boolean lateralRisk = Math.abs(section.lateral(resting)) > (previous.strafe != 0 ? 0.13 : 0.22);
        boolean overshoot = stopAtEnd && section.along(resting) > section.length() + 0.08;
        double yaw = Math.toRadians(state.yaw);
        double forwardSpeed = state.vz * Math.cos(yaw) - state.vx * Math.sin(yaw);
        boolean brake = overshoot && forwardSpeed > 0.04;
        double best = Double.NEGATIVE_INFINITY;
        Input selected = guard ? SNEAK : COAST;
        // Prefer straight motion. A correction must improve the prediction enough to pay its cost.
        for (Input candidate : guard ? GUARDED : NORMAL) {
            int forward = candidate.forward;
            if (forward < 0 && !brake) continue;
            for (int strafe : lateralRisk && forward >= 0 ? STRAFE_CHOICES : STRAIGHT) {
                Input input = new Input(forward, strafe, false, candidate.sneak, false);
                var next = state.copy();
                var applied = input.keys();
                var coast = (input.sneak ? SNEAK : COAST).keys();
                boolean safe = true;
                for (int tick = 0; tick < 6; tick++) {
                    sim.step(next, tick == 0 ? applied : coast);
                    Vec3 p = new Vec3(next.x, next.y, next.z);
                    double s = section.along(p), offset = section.lateral(p);
                    var slice = section.slice(s);
                    boolean recovering = startOffset > Math.abs(offset) + 0.01;
                    if (p.y < slice.floor() - 0.65 || (!slice.allows(offset, -0.12) && !recovering)
                            || (stopAtEnd && s > section.length() + 0.22)) {
                        safe = false;
                        break;
                    }
                }
                if (!safe) continue;
                double dx = next.x - aim.x, dz = next.z - aim.z;
                double score = -Math.hypot(dx, dz) - next.speed() * 0.20 - Math.abs(section.lateral(new Vec3(next.x, next.y, next.z))) * 0.35;
                if (input.sneak && !guard) score -= 0.08;
                if (strafe != 0) score -= strafe == previous.strafe ? 0.025 : 0.055;
                if (forward < 0) score -= 0.03;
                if (score > best) {
                    best = score;
                    selected = input;
                }
            }
        }
        return selected;
    }

    static Vec3 findTakeoff(PlayerSim sim, AStarPathfinder.World world, PathCorridor.Section section,
                                net.minecraft.client.player.LocalPlayer player, boolean allowSprint) {
        Vec3 target = section.to();
        for (Vec3 feet : new Vec3[]{player.position(), section.takeoff(), section.from()}) {
            if (feet.subtract(section.takeoff()).horizontalDistance() > 0.65
                    || Math.abs(feet.y - section.from().y) > 0.25
                    || !PathCorridor.supported(world, feet.x, feet.z, feet.y)) continue;
            var state = PlayerSim.State.from(player);
            state.x = feet.x;
            state.y = feet.y;
            state.z = feet.z;
            state.yaw = (float) (Math.toDegrees(Math.atan2(target.z - feet.z, target.x - feet.x)) - 90);
            state.vx = state.vz = 0;
            state.vy = -0.0784;
            state.sprinting = false;
            state.onGround = true;
            if (launch(sim, state, world, section, allowSprint) != null) return feet;
        }
        return null;
    }

    /** Pick a launch only if its resulting air control actually lands inside the planned area. */
    static Input launch(PlayerSim sim, PlayerSim.State state, AStarPathfinder.World world,
                        PathCorridor.Section section, boolean allowSprint) {
        // On tall ledges try rising beside the wall before steering across its lip.
        boolean tall = section.to().y > state.y + 1.0;
        for (int variant = tall ? -1 : 0; variant <= (allowSprint ? 1 : 0); variant++) {
            Input launch = new Input(variant == -1 ? 0 : 1, 0, true, false, variant == 1);
            var next = state.copy();
            sim.step(next, launch.keys());
            double low = Math.min(section.from().y, section.to().y) - 0.8;
            for (int tick = 0; tick < 64 && !next.onGround && next.y >= low; tick++) {
                sim.step(next, flight(sim, next, section.to(), launch.forward == 0).keys());
            }
            if (next.onGround && landed(world, section, next.x, next.y, next.z)) return launch;
        }
        return null;
    }

    static Input flight(PlayerSim sim, PlayerSim.State state, Vec3 target, boolean riseFirst) {
        if (riseFirst && state.vy > 0 && state.y < target.y - 0.08) return COAST;
        double y = state.y, vy = state.vy, drag = 1, coast = 0;
        for (int tick = 0; tick < 50; tick++) {
            y += vy;
            coast += drag;
            drag *= 0.91;
            if (y <= target.y && vy < 0) break;
            vy = (vy - sim.gravity) * 0.98;
        }
        double x = target.x - state.x - coast * state.vx;
        double z = target.z - state.z - coast * state.vz;
        double yaw = Math.toRadians(state.yaw), sin = Math.sin(yaw), cos = Math.cos(yaw);
        double forward = z * cos - x * sin, left = x * cos + z * sin;
        return new Input(key(forward), key(left), false, false, false);
    }

    private static int key(double error) {
        return error > 0.16 ? 1 : error < -0.16 ? -1 : 0;
    }

    /** Keep facing the landing while positioning the feet. Test the step and its runout. */
    static Input approach(PlayerSim sim, PlayerSim.State state, Vec3 target) {
        double best = Math.hypot(target.x - state.x, target.z - state.z);
        Input selected = SNEAK;
        for (int forward = -1; forward <= 1; forward++) {
            for (int strafe = -1; strafe <= 1; strafe++) {
                Input input = new Input(forward, strafe, false, true, false);
                var next = state.copy();
                boolean safe = true;
                for (int tick = 0; tick < 4; tick++) {
                    sim.step(next, tick == 0 ? input.keys() : SNEAK.keys());
                    if (!sim.floorUnder(next.x, next.y, next.z) || Math.abs(next.y - state.y) > 0.61) {
                        safe = false;
                        break;
                    }
                }
                double error = Math.hypot(target.x - next.x, target.z - next.z);
                if (safe && error + 0.005 < best) {
                    best = error;
                    selected = input;
                }
            }
        }
        return selected;
    }

    static boolean landed(AStarPathfinder.World world, PathCorridor.Section section, double x, double y, double z) {
        Vec3 to = section.to();
        double distance = Math.hypot(to.x - x, to.z - z);
        if (distance > 1.5 || Math.abs(to.y - y) >= 0.25) return false;
        int steps = Math.max(1, (int) Math.ceil(distance / 0.125));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            if (!PathCorridor.supported(world, x + t * (to.x - x), z + t * (to.z - z), y)) return false;
        }
        return true;
    }

}
