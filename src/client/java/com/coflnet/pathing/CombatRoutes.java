package com.coflnet.pathing;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalNear;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Bounded estimates used for choosing a mob and previewing subsequent fights. */
public final class CombatRoutes {
    private record Approach(BlockPos from, int mob, BlockPos to) {}
    private record Estimate(long tick, double blocks) {}
    private static Level world;
    private static final Map<Approach, Estimate> cache = new HashMap<>();

    private CombatRoutes() {}

    public static Entity pick(Entity from, List<Entity> targets) {
        if (targets.isEmpty()) return null;
        if (targets.size() == 1) return targets.getFirst();
        resetCache(from.level());
        var ordered = new ArrayList<>(targets);
        ordered.sort(Comparator.comparingDouble(e -> rough(from, e)));
        Entity chosen = null;
        double best = Double.POSITIVE_INFINITY;
        // Bound synchronous work even in a crowded spawn. The full chase can still use warps.
        int searches = 0;
        for (Entity mob : ordered) {
            if (best < Math.max(0, from.distanceTo(mob) - 4.0)) continue;
            var saved = recent(from, mob);
            double cost;
            if (saved != null) {
                cost = saved.blocks;
            } else if (searches < 6) {
                cost = score(from, mob);
                searches++;
            } else {
                cost = rough(from, mob) + 18.0;
            }
            if (cost < best) {
                best = cost;
                chosen = mob;
            }
        }
        return chosen;
    }

    private static double rough(Entity from, Entity mob) {
        return from.distanceTo(mob) + Math.abs(from.getY() - mob.getY()) * 1.5;
    }

    private static void resetCache(Level level) {
        if (world != level || cache.size() >= 512) {
            cache.clear();
            world = level;
        }
    }

    private static Estimate recent(Entity from, Entity mob) {
        var key = new Approach(from.blockPosition(), mob.getId(), mob.blockPosition());
        var saved = cache.get(key);
        long age = saved == null ? Long.MAX_VALUE : from.level().getGameTime() - saved.tick;
        return age >= 0 && age <= 12 ? saved : null;
    }

    public static double score(Entity from, Entity mob) {
        var level = from.level();
        Vec3 eye = from.getEyePosition();
        if (mob.getBoundingBox().distanceToSqr(eye) <= 2.8 * 2.8 && VisibleGoal.seesAny(level, eye, mob))
            return from.distanceTo(mob) * 0.1;
        resetCache(level);
        var start = from.blockPosition();
        var dest = mob.blockPosition();
        var key = new Approach(start, mob.getId(), dest);
        long now = level.getGameTime();
        var previous = recent(from, mob);
        if (previous != null) return previous.blocks;
        var goal = new GoalNear(dest, 2) {
            @Override
            public boolean isInGoal(int x, int y, int z) {
                return super.isInGoal(x, y, z) && VisibleGoal.seesAny(level, new Vec3(x + 0.5, y + 1.62, z + 0.5), mob);
            }
        };
        int jump = Math.clamp(BaritoneAPI.getSettings().jumpHeight.value.intValue(), 1, 6);
        var search = new WalkSearch(level, goal, new WalkSearch.Settings(jump, 10, 96), FaultMemory::extraWalkTicks);
        double ticks = search.ticksToGoal(start);
        double cost = Double.isFinite(ticks) ? ticks / 3.6 + 2.0 : rough(from, mob) + 18.0;
        cache.put(key, new Estimate(now, cost));
        return cost;
    }
}
