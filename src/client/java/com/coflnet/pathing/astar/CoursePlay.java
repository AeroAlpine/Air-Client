package com.coflnet.pathing.astar;

import com.coflnet.interactions.InteractionLogger;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.Locale;

/**
 * {@code /kurs <variant 1-5> [speed %]}: builds the big steering course ({@link BigCourse}) in the
 * singleplayer world, sets the speed (SkyBlock percent, e.g. 200 300 400 450 500) and Jump Boost
 * VI, starts the recording (clipping tool, with the per-tick steering data) and lets the player
 * run it. Falling = back to the last checkpoint; the finish saves the recording as
 * "kurs_v&lt;variant&gt;_&lt;speed&gt;". {@code /kurs stop} ends it early (saved as "..._abgebrochen").
 * No cheats needed: everything runs through the integrated server.
 */
public final class CoursePlay {
    private static final int VARIANTS = 5;
    private static boolean initialized;
    private static BigCourse course;
    private static BlockPos origin;
    private static int variant;
    private static int speed;
    private static int checkpoint;
    private static int falls;
    private static long startedAt;
    private static boolean active;

    private CoursePlay() {
    }

    public static void init() {
        if (initialized) return;
        initialized = true;
        ClientTickEvents.END_CLIENT_TICK.register(CoursePlay::tick);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) ->
                dispatcher.register(ClientCommands.literal("kurs")
                        .then(ClientCommands.literal("stop").executes(c -> {
                            finish(false);
                            return 1;
                        }))
                        .then(ClientCommands.argument("variante", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, VARIANTS))
                                .executes(c -> {
                                    start(com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "variante"), 400);
                                    return 1;
                                })
                                .then(ClientCommands.argument("speed", com.mojang.brigadier.arguments.IntegerArgumentType.integer(100, 800))
                                        .executes(c -> {
                                            start(com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "variante"),
                                                    com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "speed"));
                                            return 1;
                                        })))));
    }

    private static void start(int v, int speedPercent) {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        LocalPlayer player = mc.player;
        if (server == null || player == null) {
            say("§cNur in einer Einzelspieler-Welt.");
            return;
        }
        if (active) finish(false);
        variant = v;
        speed = speedPercent;
        course = BigCourse.generate(v);
        origin = new BlockPos(8000 + 600 * v, 150, 1000);
        checkpoint = 0;
        falls = 0;
        String name = player.getName().getString();
        BigCourse c = course;
        BlockPos o = origin;
        server.execute(() -> {
            ServerLevel world = server.overworld();
            for (BigCourse.Cell cell : c.cells) {
                world.setBlock(o.offset(cell.x(), cell.y(), cell.z()), state(cell), 2);
            }
            run(server, "difficulty peaceful");
            run(server, "gamemode adventure " + name);
            run(server, "effect clear " + name);
            run(server, "effect give " + name + " minecraft:jump_boost 1000000 5 true");
            run(server, "effect give " + name + " minecraft:resistance 1000000 255 true");
            run(server, "effect give " + name + " minecraft:saturation 1000000 0 true");
            run(server, String.format(Locale.ROOT, "attribute %s minecraft:movement_speed base set %.4f", name, speedPercent / 1000.0));
            BigCourse.Checkpoint first = c.checkpoints.get(0);
            run(server, String.format(Locale.ROOT, "tp %s %.2f %d %.2f %.1f 10", name,
                    o.getX() + 0.5, o.getY(), o.getZ() + 0.5, -90f));
        });
        startedAt = System.currentTimeMillis();
        active = true;
        InteractionLogger.startAuto();
        say("§aKurs Variante " + v + " mit " + speedPercent + " % Speed - " + course.tasks.size()
                + " Aufgaben, " + course.checkpoints.size() + " Checkpoints. Runterfallen = zurück zum letzten Checkpoint. "
                + "§7Die Aufnahme läuft, am Ziel (Goldblock) wird sie gespeichert. /kurs stop bricht ab.");
    }

    private static void tick(Minecraft mc) {
        if (!active || course == null) return;
        LocalPlayer p = mc.player;
        MinecraftServer server = mc.getSingleplayerServer();
        if (p == null || server == null) {
            active = false;
            return;
        }
        double px = p.getX() - origin.getX(), py = p.getY() - origin.getY(), pz = p.getZ() - origin.getZ();
        // reached a later checkpoint (skipping one is fine)
        for (int i = checkpoint + 1; i < course.checkpoints.size(); i++) {
            BigCourse.Checkpoint cp = course.checkpoints.get(i);
            if (Math.hypot(px - (cp.x() + 0.5), pz - (cp.z() + 0.5)) < 1.6 && Math.abs(py - cp.y()) < 2.0) {
                checkpoint = i;
                break;
            }
        }
        BigCourse.Checkpoint cp = course.checkpoints.get(checkpoint);
        if (py < cp.y() - 12) {
            falls++;
            String name = p.getName().getString();
            BlockPos o = origin;
            server.execute(() -> run(server, String.format(Locale.ROOT, "tp %s %.2f %d %.2f %.1f 10", name,
                    o.getX() + cp.x() + 0.5, o.getY() + cp.y(), o.getZ() + cp.z() + 0.5, cp.yaw())));
        }
        if (p.onGround() && Math.hypot(px - (course.finishX + 0.5), pz - (course.finishZ + 0.5)) < 1.8
                && Math.abs(py - course.finishY) < 1.2) {
            finish(true);
        }
    }

    private static void finish(boolean done) {
        if (!active) return;
        active = false;
        double secs = (System.currentTimeMillis() - startedAt) / 1000.0;
        String name = "kurs_v" + variant + "_" + speed + (done ? "" : "_abgebrochen");
        InteractionLogger.stopAndSave(name);
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server != null && mc.player != null) {
            String player = mc.player.getName().getString();
            server.execute(() -> {
                run(server, "attribute " + player + " minecraft:movement_speed base set 0.1");
                run(server, "effect clear " + player);
            });
        }
        say((done ? "§aZiel! " : "§eAbgebrochen. ") + String.format(Locale.ROOT, "§7%.1f s, %d mal runtergefallen. Gespeichert als §f%s",
                secs, falls, name));
    }

    /** Block for a course cell (the simulation builds the same course). */
    public static BlockState stateOf(BigCourse.Cell cell) {
        return state(cell);
    }

    private static BlockState state(BigCourse.Cell cell) {
        return switch (cell.kind()) {
            case FLOOR, WALL -> Blocks.STONE.defaultBlockState();
            case CHECK -> Blocks.POLISHED_ANDESITE.defaultBlockState();
            case SLAB -> Blocks.SMOOTH_STONE_SLAB.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.SlabBlock.TYPE, SlabType.BOTTOM);
            case STAIRS -> Blocks.STONE_BRICK_STAIRS.defaultBlockState()
                    .setValue(StairBlock.FACING, switch (cell.facing()) {
                        case 0 -> Direction.EAST;
                        case 1 -> Direction.SOUTH;
                        case 2 -> Direction.WEST;
                        default -> Direction.NORTH;
                    });
            case CEILING -> Blocks.GLASS.defaultBlockState();
            case PILLAR -> Blocks.STONE_BRICKS.defaultBlockState();
            case FINISH -> Blocks.GOLD_BLOCK.defaultBlockState();
        };
    }

    private static void run(MinecraftServer server, String command) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
    }

    private static void say(String text) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) p.sendSystemMessage(Component.literal("§b[Kurs] §r" + text));
    }
}
