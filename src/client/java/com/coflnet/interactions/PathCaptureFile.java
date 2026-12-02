package com.coflnet.interactions;

import com.google.gson.Gson;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

/** Bounded asynchronous writer. The client thread only passes detached snapshots. */
final class PathCaptureFile {
    private static final Gson JSON = new Gson();
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS");
    private final ArrayBlockingQueue<Object> queue = new ArrayBlockingQueue<>(2048);
    private final Path path;
    private final CompletableFuture<Void> task;
    private volatile boolean finished;
    private volatile Throwable failure;
    private volatile long omitted;

    private record Terrain(int tick, long us, int world, int x, int y, int z, LevelChunkSection section) {
        Map<String, ?> encode() {
            Map<BlockState, Integer> ids = new LinkedHashMap<>();
            List<Integer> runs = new ArrayList<>();
            if (section == null) {
                return Map.of("type", "terrain", "tick", tick, "us", us, "world", world,
                        "section", new int[]{x,y,z}, "palette", List.of("minecraft:air"), "runs", List.of(4096, 0));
            }
            int previous = -1, length = 0;
            for (int index = 0; index < 4096; index++) {
                var state = section.getBlockState(index & 15, index >> 8, (index >> 4) & 15);
                int id = ids.computeIfAbsent(state, unused -> ids.size());
                if (id != previous && length > 0) { runs.add(length); runs.add(previous); length = 0; }
                previous = id;
                length++;
            }
            runs.add(length);
            runs.add(previous);
            return Map.of("type", "terrain", "tick", tick, "us", us, "world", world, "section", new int[]{x,y,z},
                    "palette", ids.keySet().stream().map(BlockStateParser::serialize).toList(), "runs", runs);
        }
    }

    PathCaptureFile() throws IOException {
        this(FabricLoader.getInstance().getGameDir().resolve("logs/pathfinder-captures"));
    }

    PathCaptureFile(Path folder) throws IOException {
        Files.createDirectories(folder);
        String name = "pathfinder-" + FILE_TIME.format(LocalDateTime.now());
        path = folder.resolve(name + ".jsonl.gz");
        Path partial = Files.createTempFile(folder, name + "-", ".part");
        task = CompletableFuture.runAsync(() -> write(partial));
    }

    void event(Map<String, ?> row) { enqueue(row); }

    void terrain(int tick, long elapsed, int world, int x, int y, int z, LevelChunkSection section) {
        enqueue(new Terrain(tick, elapsed / 1_000, world, x, y, z, section));
    }

    private void enqueue(Object event) {
        if (!finished && !queue.offer(event)) omitted++;
    }

    void finish() { finished = true; }
    boolean done() { return task.isDone(); }
    void await() { task.join(); }
    Path path() { return path; }
    long lost() { return omitted; }
    Throwable failure() { return failure; }

    private void write(Path partial) {
        try {
            try (var writer = new BufferedWriter(new OutputStreamWriter(
                    new GZIPOutputStream(Files.newOutputStream(partial), 64 * 1024, true), StandardCharsets.UTF_8))) {
                long flushInterval = TimeUnit.SECONDS.toNanos(1);
                long nextFlush = System.nanoTime() + flushInterval;
                boolean dirty = false;
                while (!finished || !queue.isEmpty()) {
                    Object message = queue.poll(200, TimeUnit.MILLISECONDS);
                    if (message != null) {
                        line(writer, message instanceof Terrain terrain ? terrain.encode() : message);
                        dirty = true;
                    }
                    long now = System.nanoTime();
                    if (dirty && now >= nextFlush) {
                        writer.flush();
                        dirty = false;
                        nextFlush = now + flushInterval;
                    }
                }
                line(writer, Map.of("type", "end", "omitted", omitted));
            }
            Files.move(partial, path);
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            failure = e;
            System.err.println("[Pathfinder Capture] " + partial + ": " + e);
        }
    }

    private static void line(BufferedWriter writer, Object row) throws IOException {
        writer.write(JSON.toJson(row));
        writer.newLine();
    }
}
