package com.coflnet.interactions;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Objects;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/** Visible markers are route evidence, even when their role in the planner is unknown. */
final class PathCaptureMarkers {
    static final int RANGE = 40;
    private static final double PASS_DISTANCE = 1.3;
    private final BiConsumer<String, Map<String, ?>> record;
    private Map<String, Marker> observed = Map.of();
    private final Map<InteractionHand, GlobalPos> tracked = new EnumMap<>(InteractionHand.class);
    private String previousPass;

    private record Marker(String key, String kind, Vec3 position, String state, int color) {
        Map<String, ?> data() {
            return Map.of("key", key, "kind", kind, "pos", xyz(position), "state", state, "color", color);
        }
    }

    PathCaptureMarkers(BiConsumer<String, Map<String, ?>> record) { this.record = record; }

    void reset() {
        observed = Map.of();
        tracked.clear();
        previousPass = null;
    }

    void sample(ClientLevel world, LocalPlayer player, int tick) {
        if (tick % 5 == 1) {
            var next = new HashMap<String, Marker>();
            scanNoteBlocks(world, player.blockPosition(), next);
            scanDisplayEntities(world, player, next);
            var changes = new ArrayList<Map<String, ?>>();
            for (Marker marker : next.values()) {
                if (!marker.equals(observed.get(marker.key()))) changes.add(marker.data());
            }
            var missing = observed.keySet().stream().filter(key -> !next.containsKey(key)).toList();
            if (!changes.isEmpty() || !missing.isEmpty()) {
                record.accept("markers", Map.of("foundOrChanged", changes, "noLongerObserved", missing,
                        "center", xyz(player.position()), "radius", RANGE));
            }
            observed = next;
            sampleLodestones(player);
        }

        Marker closest = null;
        double best = PASS_DISTANCE * PASS_DISTANCE;
        for (Marker marker : observed.values()) {
            double dist = marker.position().distanceToSqr(player.position());
            if (dist >= best) continue;
            closest = marker;
            best = dist;
        }
        String key = closest == null ? null : closest.key();
        if (closest != null && !key.equals(previousPass)) {
            record.accept("marker_pass", Map.of("marker", closest.data(), "playerPos", xyz(player.position()),
                    "distance", Math.sqrt(best)));
        }
        previousPass = key;
    }

    private static void scanNoteBlocks(ClientLevel world, BlockPos center, Map<String, Marker> markers) {
        for (int z = (center.getZ() - RANGE) >> 4; z <= (center.getZ() + RANGE) >> 4; z++) {
            for (int x = (center.getX() - RANGE) >> 4; x <= (center.getX() + RANGE) >> 4; x++) {
                var chunk = world.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                var sections = chunk.getSections();
                int minimum = chunk.getMinSectionY();
                int bottom = Math.max(0, ((center.getY() - 24) >> 4) - minimum);
                int top = Math.min(sections.length - 1, ((center.getY() + 24) >> 4) - minimum);
                for (int i = bottom; i <= top; i++) {
                    var section = sections[i];
                    if (section == null || !section.maybeHas(state -> state.is(Blocks.NOTE_BLOCK))) continue;
                    for (int index = 0; index < 4096; index++) {
                        var state = section.getBlockState(index & 15, index >> 8, (index >> 4) & 15);
                        if (!state.is(Blocks.NOTE_BLOCK)) continue;
                        var pos = new BlockPos((x << 4) + (index & 15), ((i + minimum) << 4) + (index >> 8),
                                (z << 4) + ((index >> 4) & 15));
                        if (Math.abs(pos.getX() - center.getX()) > RANGE || Math.abs(pos.getZ() - center.getZ()) > RANGE
                                || Math.abs(pos.getY() - center.getY()) > 24) continue;
                        String key = "block:" + pos.asLong();
                        markers.put(key, new Marker(key, "note_block", Vec3.atCenterOf(pos), BlockStateParser.serialize(state), -1));
                    }
                }
            }
        }
    }

    private static void scanDisplayEntities(ClientLevel world, LocalPlayer player, Map<String, Marker> markers) {
        for (var entity : world.getEntities(player, player.getBoundingBox().inflate(RANGE, 24, RANGE))) {
            String state;
            String kind;
            Vec3 pos = entity.position();
            int color = -1;
            if (entity instanceof Display.BlockDisplay block && !block.getBlockState().isAir()) {
                kind = "block_display";
                state = BlockStateParser.serialize(block.getBlockState());
            } else if (entity instanceof Display.ItemDisplay item && !item.getItemStack().isEmpty()) {
                kind = "item_display";
                state = itemKey(item.getItemStack());
            } else if (entity instanceof ArmorStand stand && stand.isMarker()
                    && !stand.getItemBySlot(EquipmentSlot.HEAD).isEmpty()) {
                kind = "armor_stand_head";
                state = itemKey(stand.getItemBySlot(EquipmentSlot.HEAD));
            } else continue;
            if (entity instanceof Display display) {
                color = display.getGlowColorOverride();
                if (display.renderState() != null) {
                    var translation = display.renderState().transformation().get(1f).translation();
                    pos = pos.add(translation.x(), translation.y(), translation.z());
                }
            }
            String key = "entity:" + entity.getId();
            markers.put(key, new Marker(key, kind, pos, state, color));
        }
    }

    private void sampleLodestones(LocalPlayer p) {
        for (var hand : InteractionHand.values()) {
            var item = p.getItemInHand(hand);
            var tracker = item.get(DataComponents.LODESTONE_TRACKER);
            var target = tracker == null ? null : tracker.target().orElse(null);
            var old = target == null ? tracked.remove(hand) : tracked.put(hand, target);
            if (Objects.equals(old, target)) continue;
            if (target == null) record.accept("goal_hint_removed", Map.of("source", "lodestone", "hand", hand.name()));
            else record.accept("goal_hint", Map.of("source", "lodestone", "hand", hand.name(),
                    "dimension", target.dimension().identifier().toString(),
                    "pos", new int[]{target.pos().getX(), target.pos().getY(), target.pos().getZ()}));
        }
    }

    private static String itemKey(ItemStack stack) { return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(); }

    private static double[] xyz(Vec3 v) { return new double[]{v.x, v.y, v.z}; }
}
