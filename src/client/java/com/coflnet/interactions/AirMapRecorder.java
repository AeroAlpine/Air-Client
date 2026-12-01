package com.coflnet.interactions;

import com.coflnet.mining.MiningState;
import com.google.gson.stream.JsonWriter;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPOutputStream;

/** Records the volume of chunks already delivered to the client. */
public final class AirMapRecorder implements ClientModInitializer {
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS");
    private static final int CHUNKS_PER_TICK = 4;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final String KEY = "key.voicechat.air_map";
    private static Recording recording;
    private static CompletableFuture<Path> saving;

    @Override
    public void onInitializeClient() {
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("voicechat", "air_map"));
        var key = KeyMappingHelper.registerKeyMapping(new KeyMapping(KEY, GLFW.GLFW_KEY_F12, category));
        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            if (recording != null && !recording.stopping && recording.level == world && !recording.leftArea())
                recording.queue(chunk);
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((world, chunk) -> {
            if (recording != null && recording.level == world) recording.captureIfPending(chunk);
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (key.consumeClick()) {
                if (client.gui.screen() == null) toggle(client);
            }
            tick(client);
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            if (recording != null) {
                recording.capture(Integer.MAX_VALUE);
                finish();
            }
            if (saving != null) saving.handle((file, failure) -> null).join();
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("voicechat", "air_map"), (graphics, delta) -> {
            if (recording == null && saving == null) return;
            String status = recording == null ? "3D-Luftkarte wird gespeichert"
                    : "3D-Luftkarte  |  " + recording.chunks.size() + " Chunks"
                    + (recording.stopping ? "  |  Aufnahme beendet" : "");
            graphics.text(Minecraft.getInstance().font, status, 6, 6, 0xFFE2F5FF, true);
        });
    }

    static Path folder() {
        return FabricLoader.getInstance().getGameDir().resolve("logs").resolve("air-maps");
    }

    static void toggle(Minecraft client) {
        if (recording != null) {
            recording.stopping = true;
        } else if (saving == null && client.player != null && client.level != null) {
            recording = new Recording(client.level);
            var position = client.player.chunkPosition();
            int radius = client.options.getEffectiveRenderDistance() + 3;
            for (int ring = 0; ring <= radius; ring++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    for (int dz = -ring; dz <= ring; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                        int x = position.x() + dx;
                        int z = position.z() + dz;
                        LevelChunk loaded = client.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                        if (loaded != null) recording.queue(loaded);
                    }
                }
            }
            message(client, "Aufnahme gestartet. Dieselbe Taste beendet und speichert sie.");
        }
    }

    private static void tick(Minecraft client) {
        if (recording != null) {
            if (client.level != recording.level || recording.leftArea()) recording.stopping = true;
            recording.capture(CHUNKS_PER_TICK);
            if (recording.stopping && recording.pending.isEmpty()) finish();
        }
        if (saving != null && saving.isDone()) {
            try {
                Path file = saving.join();
                message(client, "Gespeichert unter logs/air-maps/" + file.getFileName());
            } catch (RuntimeException error) {
                message(client, "Speichern fehlgeschlagen. Details stehen in latest.log.");
            }
            saving = null;
        }
    }

    private static void message(Minecraft client, String text) {
        if (client.player != null) client.player.sendSystemMessage(Component.literal("[3D-Luftkarte] " + text));
    }

    private static void finish() {
        Recording completed = recording;
        recording = null;
        if (completed.chunks.isEmpty()) return;
        saving = CompletableFuture.supplyAsync(() -> {
            try {
                Path file = completed.write();
                System.out.println("[AirMap] Saved " + completed.chunks.size() + " chunks to " + file);
                return file;
            } catch (IOException | RuntimeException error) {
                error.printStackTrace();
                throw new IllegalStateException("Could not save 3D air map", error);
            }
        });
    }

    private static long chunkKey(int x, int z) {
        return (long) x << 32 | (z & 0xFFFFFFFFL);
    }

    private static final class Recording {
        private final ClientLevel level;
        private final String dimension;
        private final String island = MiningState.area();
        private final String started = FILE_TIME.format(LocalDateTime.now());
        private final Map<Long, LevelChunk> pending = new LinkedHashMap<>();
        private final Map<Long, Chunk> chunks = new LinkedHashMap<>();
        private boolean stopping;

        Recording(ClientLevel level) {
            this.level = level;
            this.dimension = level.dimension().identifier().toString();
        }

        boolean leftArea() {
            String area = MiningState.area();
            return !island.isBlank() && !area.isBlank() && !island.equals(area);
        }

        void queue(LevelChunk chunk) {
            long key = chunkKey(chunk.getPos().x(), chunk.getPos().z());
            if (!chunks.containsKey(key)) pending.put(key, chunk);
        }

        void captureIfPending(LevelChunk chunk) {
            long key = chunkKey(chunk.getPos().x(), chunk.getPos().z());
            if (pending.remove(key, chunk)) snapshot(key, chunk);
        }

        void capture(int limit) {
            var next = pending.entrySet().iterator();
            for (int i = 0; i < limit && next.hasNext(); i++) {
                var entry = next.next();
                snapshot(entry.getKey(), entry.getValue());
                next.remove();
            }
        }

        private void snapshot(long key, LevelChunk chunk) {
            var original = chunk.getSections();
            var sections = new LevelChunkSection[original.length];
            for (int y = 0; y < sections.length; y++) {
                if (original[y] != null && !original[y].hasOnlyAir()) sections[y] = original[y].copy();
            }
            chunks.put(key, new Chunk(chunk.getPos().x(), chunk.getPos().z(), chunk.getMinSectionY(), sections));
        }

        Path write() throws IOException {
            Files.createDirectories(folder());
            Path file = folder().resolve("air-map-" + started + ".json.gz");
            Path temporary = Files.createTempFile(folder(), "air-map-", ".part");
            try {
                var palette = new LinkedHashMap<BlockState, Integer>();
                try (var writer = new JsonWriter(new OutputStreamWriter(
                        new GZIPOutputStream(Files.newOutputStream(temporary), 64 * 1024), StandardCharsets.UTF_8))) {
                    writer.beginObject();
                    writer.name("format").value("air-client-air-map");
                    writer.name("version").value(1);
                    writer.name("dimension").value(dimension);
                    writer.name("island").value(island);
                    writer.name("started").value(started);
                    writer.name("sectionOrder").value("y,z,x; x changes fastest");
                    writer.name("encoding").value("runs: [length,paletteIndex,...]; missing chunks or sections are unknown");
                    writer.name("chunkCount").value(chunks.size());
                    writer.name("chunks").beginArray();
                    for (Chunk chunk : chunks.values()) writeChunk(writer, palette, chunk);
                    writer.endArray();
                    writer.name("palette").beginArray();
                    writer.value("minecraft:air");
                    writer.value("airmap:solid_interior");
                    for (BlockState state : palette.keySet()) writer.value(BlockStateParser.serialize(state));
                    writer.endArray();
                    writer.endObject();
                }
                return Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }

        private void writeChunk(JsonWriter writer, Map<BlockState, Integer> palette, Chunk chunk) throws IOException {
            writer.beginObject();
            writer.name("x").value(chunk.x);
            writer.name("z").value(chunk.z);
            writer.name("minSectionY").value(chunk.minSectionY);
            writer.name("sections").beginArray();
            Chunk west = chunks.get(chunkKey(chunk.x - 1, chunk.z));
            Chunk east = chunks.get(chunkKey(chunk.x + 1, chunk.z));
            Chunk north = chunks.get(chunkKey(chunk.x, chunk.z - 1));
            Chunk south = chunks.get(chunkKey(chunk.x, chunk.z + 1));
            for (int index = 0; index < chunk.sections.length; index++) {
                writer.beginArray();
                var section = chunk.sections[index];
                if (section == null) {
                    writer.value(4096).value(0);
                } else {
                    LevelChunkSection below = index > 0 ? chunk.sections[index - 1] : null;
                    LevelChunkSection above = index + 1 < chunk.sections.length ? chunk.sections[index + 1] : null;
                    int sectionY = chunk.minSectionY + index;
                    int runId = -1;
                    int runLength = 0;
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                BlockState state = section.getBlockState(x, y, z);
                                int id;
                                if (state.isAir()) {
                                    id = 0;
                                } else if (full(state)
                                        && full(x == 0 ? stateAt(west, sectionY, 15, y, z) : section.getBlockState(x - 1, y, z))
                                        && full(x == 15 ? stateAt(east, sectionY, 0, y, z) : section.getBlockState(x + 1, y, z))
                                        && full(z == 0 ? stateAt(north, sectionY, x, y, 15) : section.getBlockState(x, y, z - 1))
                                        && full(z == 15 ? stateAt(south, sectionY, x, y, 0) : section.getBlockState(x, y, z + 1))
                                        && full(y == 0 ? stateAt(below, x, 15, z) : section.getBlockState(x, y - 1, z))
                                        && full(y == 15 ? stateAt(above, x, 0, z) : section.getBlockState(x, y + 1, z))) {
                                    id = 1;
                                } else {
                                    id = palette.computeIfAbsent(state, unused -> palette.size() + 2);
                                }
                                if (id == runId) {
                                    runLength++;
                                } else {
                                    if (runLength > 0) writer.value(runLength).value(runId);
                                    runId = id;
                                    runLength = 1;
                                }
                            }
                        }
                    }
                    writer.value(runLength).value(runId);
                }
                writer.endArray();
            }
            writer.endArray();
            writer.endObject();
        }
    }

    private static boolean full(BlockState state) {
        return state.isSolidRender() && state.getFluidState().isEmpty();
    }

    private static BlockState stateAt(Chunk chunk, int sectionY, int x, int y, int z) {
        if (chunk == null) return AIR; // Keep exact states next to unknown terrain.
        int index = sectionY - chunk.minSectionY;
        return index < 0 || index >= chunk.sections.length ? AIR : stateAt(chunk.sections[index], x, y, z);
    }

    private static BlockState stateAt(LevelChunkSection section, int x, int y, int z) {
        return section == null ? AIR : section.getBlockState(x, y, z);
    }

    private record Chunk(int x, int z, int minSectionY, LevelChunkSection[] sections) {}
}
