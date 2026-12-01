package com.coflnet.interactions;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.stream.Collectors;

public final class AirMapGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            context.waitFor(mc -> mc.player != null && mc.player.onGround());
            commands(context,
                    "fill 0 170 0 4 174 4 stone",
                    "setblock 6 172 1 smooth_stone_slab[type=bottom]",
                    "tp @p 5.5 175 2.5");
            var slab = new BlockPos(6, 172, 1);
            context.waitFor(mc -> mc.player.getX() == 5.5 && mc.level.getBlockState(slab).is(Blocks.SMOOTH_STONE_SLAB), 120);
            Set<Path> previous = exports();
            pressHotkey(context);
            context.waitTicks(10);
            commands(context,
                    "forceload add 520 520",
                    "setblock 520 175 520 polished_andesite",
                    "tp @p 520.5 176 520.5");
            var marker = new BlockPos(520, 175, 520);
            context.waitFor(mc -> mc.player.getX() == 520.5 && mc.level.getBlockState(marker).is(Blocks.POLISHED_ANDESITE), 200);
            pressHotkey(context);
            context.waitFor(mc -> exports().stream().anyMatch(path -> !previous.contains(path)), 600);
            Path file = exports().stream().filter(path -> !previous.contains(path)).findFirst().orElseThrow();
            try (var reader = new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8)) {
                JsonObject map = JsonParser.parseReader(reader).getAsJsonObject();
                expect(map, new BlockPos(2, 172, 2), "airmap:solid_interior");
                expect(map, new BlockPos(4, 172, 2), "minecraft:stone");
                expect(map, new BlockPos(5, 172, 2), "minecraft:air");
                expect(map, new BlockPos(5, 224, 2), "minecraft:air");
                expect(map, slab, "minecraft:smooth_stone_slab[type=bottom");
                expect(map, marker, "minecraft:polished_andesite");
                expect(map, new BlockPos(2048, 172, 2048), null);
            } catch (IOException error) {
                throw new AssertionError("Could not read the exported air map", error);
            }
            System.out.println("PASS Air map hotkey, newly loaded chunks, known air, unknown chunks, solid interiors and exact surfaces");
        }
    }

    private static void pressHotkey(ClientGameTestContext context) {
        context.runOnClient(mc -> KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_F12)));
    }

    private static void commands(ClientGameTestContext context, String... batch) {
        context.runOnClient(mc -> mc.getSingleplayerServer().execute(() -> {
            var server = mc.getSingleplayerServer();
            var source = server.createCommandSourceStack().withSuppressedOutput();
            for (String command : batch) server.getCommands().performPrefixedCommand(source, command);
        }));
    }

    private static Set<Path> exports() {
        var root = AirMapRecorder.folder();
        if (!Files.isDirectory(root)) return Set.of();
        try (var files = Files.list(root)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".json.gz")).collect(Collectors.toSet());
        } catch (IOException error) {
            throw new AssertionError("Could not find air map exports", error);
        }
    }

    private static void expect(JsonObject map, BlockPos pos, String expected) {
        String actual = stateAt(map, pos);
        if (expected == null ? actual != null : actual == null || !actual.startsWith(expected))
            throw new AssertionError(pos + " expected " + expected + " but was " + actual);
    }

    private static String stateAt(JsonObject map, BlockPos pos) {
        for (var entry : map.getAsJsonArray("chunks")) {
            var chunk = entry.getAsJsonObject();
            if (chunk.get("x").getAsInt() != pos.getX() >> 4 || chunk.get("z").getAsInt() != pos.getZ() >> 4)
                continue;
            var sections = chunk.getAsJsonArray("sections");
            int section = (pos.getY() >> 4) - chunk.get("minSectionY").getAsInt();
            if (section < 0 || section >= sections.size()) return null;
            var runs = sections.get(section).getAsJsonArray();
            int index = (pos.getY() & 15) * 256 + (pos.getZ() & 15) * 16 + (pos.getX() & 15);
            for (int i = 0; i < runs.size(); i += 2) {
                index -= runs.get(i).getAsInt();
                if (index < 0) return map.getAsJsonArray("palette").get(runs.get(i + 1).getAsInt()).getAsString();
            }
            throw new AssertionError("Section runs ended too soon");
        }
        return null;
    }
}
