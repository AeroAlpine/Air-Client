package com.coflnet.pathing.astar;

import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/** Cross-sections of the connected, supported space around the route's walking segments. */
public final class PathCorridor {
    private static final double SPACING = 0.25;
    private static final double WIDTH_LIMIT = 2.0;
    private static final double FOOT_INSET = 0.20;

    public record Slice(double floor, double left, double right) {
        public boolean allows(double offset, double margin) {
            return offset + margin <= left && offset - margin >= -right;
        }
    }

    public record Section(AStarPathfinder.Kind kind, Vec3 from, Vec3 to, double dx, double dz,
                          double length, List<Slice> slices, Vec3 takeoff) {
        public double along(Vec3 pos) {
            return (pos.x - from.x) * dx + (pos.z - from.z) * dz;
        }

        public double lateral(Vec3 pos) {
            return (pos.x - from.x) * dz - (pos.z - from.z) * dx;
        }

        public Vec3 point(double distance) {
            double d = Math.clamp(distance, 0.0, length);
            return new Vec3(from.x + dx * d, slice(d).floor, from.z + dz * d);
        }

        public Slice slice(double distance) {
            double at = length == 0 ? 0 : Math.clamp(distance / length, 0.0, 1.0) * (slices.size() - 1);
            int lower = (int) at;
            Slice a = slices.get(lower), b = slices.get(Math.min(lower + 1, slices.size() - 1));
            if (at == lower) return a;
            return new Slice(a.floor + (b.floor - a.floor) * (at - lower),
                    Math.min(a.left, b.left), Math.min(a.right, b.right));
        }

        public boolean wideAhead(Vec3 pos, double ahead, double margin) {
            double along = Math.clamp(along(pos), 0.0, length);
            if (!slice(along).allows(lateral(pos), margin)) return false;
            for (double d = along; d < Math.min(length, along + ahead); d += SPACING) {
                if (!slice(d).allows(0, margin)) return false;
            }
            return slice(along + ahead).allows(0, margin);
        }
    }

    private final List<Section> sections;

    public PathCorridor(AStarPathfinder.World world, AStarPathfinder.Path path) {
        List<Section> route = new ArrayList<>(path.kinds().size());
        for (int i = 0; i < path.kinds().size(); i++) {
            var kind = path.kinds().get(i);
            Vec3 from = center(path.nodes().get(i)), to = center(path.nodes().get(i + 1));
            double length = Math.hypot(to.x - from.x, to.z - from.z);
            double dx = length == 0 ? 0 : (to.x - from.x) / length;
            double dz = length == 0 ? 0 : (to.z - from.z) / length;
            int steps = kind == AStarPathfinder.Kind.WALK ? Math.max(1, (int) Math.ceil(length / SPACING)) : 1;
            List<Slice> slices = new ArrayList<>(steps + 1);
            for (int j = 0; j <= steps; j++) {
                double t = (double) j / steps;
                Vec3 point = from.lerp(to, t);
                double floor = kind == AStarPathfinder.Kind.WALK ? walkFloor(world, point) : point.y;
                double left = kind == AStarPathfinder.Kind.WALK ? clearance(world, point.x, point.z, floor, dz, -dx) : 0;
                double right = kind == AStarPathfinder.Kind.WALK ? clearance(world, point.x, point.z, floor, -dz, dx) : 0;
                slices.add(new Slice(floor, left, right));
            }
            Vec3 takeoff = from;
            if (kind == AStarPathfinder.Kind.JUMP) {
                // Keep a supported strip in front of the source center available for the launch.
                double maxAdvance = to.y > from.y + 0.65 ? 0.12 : 0.32;
                for (double advance = 0.08; advance <= maxAdvance + 0.001; advance += 0.08) {
                    Vec3 candidate = from.add(dx * advance, 0, dz * advance);
                    if (!supported(world, candidate.x, candidate.z, from.y)) break;
                    takeoff = candidate;
                }
            }
            route.add(new Section(kind, from, to, dx, dz, length, List.copyOf(slices), takeoff));
        }
        sections = List.copyOf(route);
    }

    public Section get(int index) {
        return sections.get(index);
    }

    public int size() {
        return sections.size();
    }

    static Vec3 center(AStarPathfinder.Node node) {
        return new Vec3(node.x() + 0.5, node.y(), node.z() + 0.5);
    }

    static boolean supported(AStarPathfinder.World world, double x, double z, double y) {
        if (!world.bodyClear(x, z, y)) return false;
        boolean touchesFloor = world.supports(x, z, y);
        // A footprint can straddle both halves of a stair. Keep support under
        // each corner and require contact at the actual standing height.
        for (int ix = -1; ix <= 1; ix += 2) {
            for (int iz = -1; iz <= 1; iz += 2) {
                double px = x + ix * FOOT_INSET, pz = z + iz * FOOT_INSET;
                if (world.supports(px, pz, y)) touchesFloor = true;
                else if (world.surfacesAt(px, pz, y - 0.51, y + 0.06).isEmpty()) return false;
            }
        }
        return touchesFloor;
    }

    private static double clearance(AStarPathfinder.World world, double x, double z, double floor, double nx, double nz) {
        if (!supported(world, x, z, floor)) return 0;
        for (double d = 0.125; d <= WIDTH_LIMIT; d += 0.125) {
            if (!supported(world, x + nx * d, z + nz * d, floor)) return d - 0.125;
        }
        return WIDTH_LIMIT;
    }

    private static double walkFloor(AStarPathfinder.World world, Vec3 point) {
        double nearest = point.y, error = Double.POSITIVE_INFINITY;
        for (double y : world.surfacesAt(point.x, point.z, point.y - 0.65, point.y + 0.65)) {
            double diff = Math.abs(y - point.y);
            if (diff < error && world.bodyClear(point.x, point.z, y)) {
                nearest = y;
                error = diff;
            }
        }
        return nearest;
    }
}
