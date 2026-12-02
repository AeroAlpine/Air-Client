package com.coflnet.interactions;

import com.coflnet.pathing.PlayerMovementStats;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Observes the same client state regardless of which mod drives the player. */
public final class PathfinderCapture {
    private static final String KEY = "key.voicechat.pathfinder_capture";
    private static final long MAX_NS = TimeUnit.HOURS.toNanos(1);
    private static final int[] VERTICAL_OFFSETS = {0, -1, 1, -2, 2};
    private static PathfinderCapture active;
    private static PathCaptureFile saving;

    private final PathCaptureFile file;
    private final long started = System.nanoTime();
    private ClientLevel world;
    private final Set<Section> sections = new HashSet<>();
    private int worldIndex = -1;
    private int tick;
    private int particleRows;
    private final PathCaptureMarkers markers = new PathCaptureMarkers(this::event);
    private static final Set<String> MARKER_PARTICLES = Set.of("minecraft:note", "minecraft:dust",
            "minecraft:dust_color_transition", "minecraft:end_rod");

    private record Section(int x, int y, int z) {}

    private PathfinderCapture(PathCaptureFile file) { this.file = file; }

    static void register() {
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("voicechat", "pathfinder_capture"));
        // The physical key to the right of P is Ü on a German QWERTZ layout.
        var key = KeyMappingHelper.registerKeyMapping(new KeyMapping(KEY, GLFW.GLFW_KEY_LEFT_BRACKET, category));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (key.consumeClick()) if (client.gui.screen() == null) toggle(client);
            if (active != null && client.player != null && client.level != null) {
                try {
                    active.sample(client);
                } catch (RuntimeException error) {
                    recordingFailed(error);
                }
            }
            if (active != null && (active.elapsedNanos() >= MAX_NS || active.file.done())) finish();
            if (saving != null && saving.done()) {
                var completed = saving;
                saving = null;
                if (completed.failure() != null) message(client, "Speichern fehlgeschlagen. Details in latest.log.");
                else message(client, "Gespeichert: logs/pathfinder-captures/" + completed.path().getFileName()
                        + (completed.lost() == 0 ? "" : " (ausgelassene Datensätze: " + completed.lost() + ")"));
            }
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((world, chunk) -> {
            if (active == null || active.world != world) return;
            int y = chunk.getMinSectionY();
            for (int i = 0; i < chunk.getSections().length; i++)
                active.sections.remove(new Section(chunk.getPos().x(), y + i, chunk.getPos().z()));
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            finish();
            if (saving != null) saving.await();
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("voicechat", "pathfinder_capture"), (graphics, delta) -> {
            if (active == null && saving == null) return;
            String label = active == null ? "Pathfinder-Aufnahme wird gespeichert" :
                    "Pathfinder REC  " + TimeUnit.NANOSECONDS.toSeconds(active.elapsedNanos()) + " s";
            graphics.text(Minecraft.getInstance().font, label, 6, 20, 0xFFFF8A84, true);
        });
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
                ClientCommands.literal("pathcapture")
                        .executes(ctx -> { toggle(Minecraft.getInstance()); return 1; })
                        .then(ClientCommands.literal("aim").executes(ctx -> markCrosshair()))
                        .then(ClientCommands.literal("mark").then(ClientCommands.argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> annotate("mark", StringArgumentType.getString(ctx, "text")))))
                        .then(ClientCommands.literal("goal")
                                .then(ClientCommands.argument("x", DoubleArgumentType.doubleArg())
                                .then(ClientCommands.argument("y", DoubleArgumentType.doubleArg())
                                .then(ClientCommands.argument("z", DoubleArgumentType.doubleArg())
                                .executes(ctx -> annotate("goal", new double[]{DoubleArgumentType.getDouble(ctx, "x"),
                                        DoubleArgumentType.getDouble(ctx, "y"), DoubleArgumentType.getDouble(ctx, "z")}))))))));
    }

    private static void toggle(Minecraft client) {
        if (active != null) { finish(); return; }
        if (saving != null || client.player == null || client.level == null) return;
        try {
            active = new PathfinderCapture(new PathCaptureFile());
            active.file.event(Map.of("type", "header", "version", 2, "format", "air-client-pathfinder",
                    "markerHint", "Visible markers and observed passes are evidence, not a confirmed planner goal.",
                    "keys", "bit order: forward, backward, left, right, jump, sneak, sprint",
                    "terrain", "16x16x16 sections, runs [length,paletteIndex,...], x fastest then z then y",
                    "position", "x,y,z; rotations yaw,pitch; bounding boxes minX,minY,minZ,maxX,maxY,maxZ"));
            active.selectWorld(client.level);
            message(client, "Aufnahme läuft. Ü beendet und speichert. /pathcapture goal x y z markiert ein Ziel.");
        } catch (IOException e) {
            System.err.println("[Pathfinder Capture] " + e);
            message(client, "Aufnahme konnte nicht gestartet werden.");
        }
    }

    public static boolean isRecording() { return active != null; }

    public static void recordingFailed(RuntimeException error) {
        var client = Minecraft.getInstance();
        if (!client.isSameThread()) {
            client.execute(() -> recordingFailed(error));
            return;
        }
        if (active == null) return;
        error.printStackTrace();
        active.event("recorder_error", Map.of("exception", error.getClass().getName()));
        finish();
        message(client, "Recorderfehler. Bisherige Daten werden gespeichert.");
    }

    private static void finish() {
        if (active == null) return;
        saving = active.file;
        saving.finish();
        active = null;
    }

    private static int annotate(String type, Object value) {
        Minecraft client = Minecraft.getInstance();
        if (active == null || client.player == null) {
            message(client, "Starte zuerst die Aufnahme mit Ü.");
            return 0;
        }
        active.event(type, Map.of("value", value, "pos", xyz(client.player.position())));
        message(client, "Markierung gespeichert.");
        return 1;
    }

    private static int markCrosshair() {
        var client = Minecraft.getInstance();
        if (!(client.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
            message(client, "Visiere zuerst einen sichtbaren Block an.");
            return 0;
        }
        var pos = hit.getBlockPos();
        return annotate("aim_hint", new int[]{pos.getX(), pos.getY(), pos.getZ()});
    }

    private long elapsedNanos() { return System.nanoTime() - started; }

    private void selectWorld(ClientLevel level) {
        if (world == level) return;
        world = level;
        sections.clear();
        markers.reset();
        worldIndex++;
        event("world", Map.of("dimension", level.dimension().identifier().toString()));
    }

    private void sample(Minecraft client) {
        selectWorld(client.level);
        tick++;
        particleRows = 0;
        var p = client.player;
        var o = client.options;
        var stats = PlayerMovementStats.read(p);
        Input input = p.input == null ? Input.EMPTY : p.input.keyPresses;
        var movement = p.input == null ? net.minecraft.world.phys.Vec2.ZERO : p.input.getMoveVector();
        int mapped = mask(o.keyUp.isDown(), o.keyDown.isDown(), o.keyLeft.isDown(), o.keyRight.isDown(),
                o.keyJump.isDown(), o.keyShift.isDown(), o.keySprint.isDown());
        event("tick", Map.ofEntries(
                Map.entry("pos", xyz(p.position())), Map.entry("vel", xyz(p.getDeltaMovement())),
                Map.entry("rot", new float[]{p.getYRot(), p.getXRot()}),
                Map.entry("ground", p.onGround()), Map.entry("collision", new boolean[]{p.horizontalCollision, p.verticalCollision}),
                Map.entry("pose", p.getPose().name()), Map.entry("box", box(p.getBoundingBox())),
                Map.entry("sprint", p.isSprinting()), Map.entry("flying", p.getAbilities().flying),
                Map.entry("water", p.isInWater()), Map.entry("lava", p.isInLava()), Map.entry("climbable", p.onClimbable()),
                Map.entry("keys", keys(input)), Map.entry("mappedKeys", mapped),
                Map.entry("moveVector", new float[]{movement.x, movement.y}),
                Map.entry("stats", stats), Map.entry("slot", p.getInventory().getSelectedSlot()),
                Map.entry("gameTick", world.getGameTime())));
        if (tick % 4 == 0) {
            var nearby = new ArrayList<double[]>();
            for (var entity : world.getEntities(p, p.getBoundingBox().inflate(5))) {
                if (entity.isAlive() && !entity.isSpectator()) nearby.add(box(entity.getBoundingBox()));
            }
            if (!nearby.isEmpty()) event("entities", Map.of("boxes", nearby));
        }
        markers.sample(world, p, tick);
        captureTerrain(p.blockPosition());
    }

    private void captureTerrain(BlockPos pos) {
        int cx = pos.getX() >> 4;
        int cy = pos.getY() >> 4;
        int cz = pos.getZ() >> 4;
        int remaining = 3;
        for (int ring = 0; ring <= 1; ring++) {
            for (int dz = -ring; dz <= ring; dz++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    var chunk = world.getChunkSource().getChunk(cx + dx, cz + dz, ChunkStatus.FULL, false);
                    if (chunk == null) continue;
                    var data = chunk.getSections();
                    for (int dy : VERTICAL_OFFSETS) {
                        int y = cy + dy;
                        int index = y - chunk.getMinSectionY();
                        if (index < 0 || index >= data.length) continue;
                        var section = new Section(cx + dx, y, cz + dz);
                        if (!sections.add(section)) continue;
                        var state = data[index];
                        file.terrain(tick, elapsedNanos(), worldIndex, section.x, section.y, section.z,
                                state == null || state.hasOnlyAir() ? null : state.copy());
                        if (--remaining == 0) return;
                    }
                }
            }
        }
    }

    public static void blockChanges(Minecraft client, ClientboundSectionBlocksUpdatePacket packet) {
        if (active == null || !client.isSameThread()) return;
        packet.runUpdates((pos, state) -> blockChange(client, pos, state));
    }

    public static void blockChange(Minecraft client, BlockPos pos, BlockState state) {
        var capture = active;
        if (capture == null || !client.isSameThread() || client.player == null || client.level != capture.world) return;
        var section = new Section(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
        double dx = pos.getX() + 0.5 - client.player.getX();
        double dy = pos.getY() + 0.5 - client.player.getY();
        double dz = pos.getZ() + 0.5 - client.player.getZ();
        if (dx * dx + dy * dy + dz * dz <= PathCaptureMarkers.RANGE * PathCaptureMarkers.RANGE) {
            var previous = client.level.getBlockState(pos);
            if (!previous.equals(state) && (previous.is(Blocks.NOTE_BLOCK) || state.is(Blocks.NOTE_BLOCK))) {
                capture.event("server_note_change", Map.of("pos", new int[]{pos.getX(), pos.getY(), pos.getZ()},
                        "before", BlockStateParser.serialize(previous), "after", BlockStateParser.serialize(state)));
            }
        }
        if (!capture.sections.contains(section)) return;
        capture.event("block", Map.of("pos", new int[]{pos.getX(), pos.getY(), pos.getZ()},
                "state", BlockStateParser.serialize(state)));
    }

    public static void noteEvent(Minecraft client, ClientboundBlockEventPacket packet) {
        var capture = active;
        if (capture == null || packet.getBlock() != Blocks.NOTE_BLOCK) return;
        var pos = Vec3.atCenterOf(packet.getPos());
        if (capture.markerNear(client, pos)) {
            capture.event("server_note_event", Map.of("pos", xyz(pos), "event", packet.getB0(), "parameter", packet.getB1()));
        }
    }

    public static void particleEvent(Minecraft client, ClientboundLevelParticlesPacket packet) {
        var capture = active;
        if (capture == null || !client.isSameThread() || capture.particleRows >= 64) return;
        var particle = packet.getParticle();
        var id = BuiltInRegistries.PARTICLE_TYPE.getKey(particle.getType());
        if (id == null || !MARKER_PARTICLES.contains(id.toString())) return;
        var position = new Vec3(packet.getX(), packet.getY(), packet.getZ());
        if (!capture.markerNear(client, position)) return;
        var color = particle instanceof DustParticleOptions dust ? dust.getColor() : null;
        capture.particleRows++;
        capture.event("server_particle", Map.of("particle", id.toString(), "pos", xyz(position), "count", packet.getCount(),
                "spread", new float[]{packet.getXDist(), packet.getYDist(), packet.getZDist()},
                "color", color == null ? new float[0] : new float[]{color.x(), color.y(), color.z()}));
    }

    private boolean markerNear(Minecraft client, Vec3 pos) {
        return client.isSameThread() && client.player != null && client.level == world
                && client.player.position().distanceToSqr(pos) <= PathCaptureMarkers.RANGE * PathCaptureMarkers.RANGE;
    }

    public static void outgoing(Connection connection, Packet<?> packet) {
        var capture = active;
        if (capture == null) return;
        if (!(packet instanceof ServerboundMovePlayerPacket || packet instanceof ServerboundPlayerInputPacket
                || packet instanceof ServerboundPlayerCommandPacket || packet instanceof ServerboundUseItemPacket
                || packet instanceof ServerboundUseItemOnPacket)) return;
        Minecraft client = Minecraft.getInstance();
        if (!client.isSameThread() || client.level != capture.world || client.getConnection() == null
                || client.getConnection().getConnection() != connection) return;
        switch (packet) {
            case ServerboundMovePlayerPacket move -> {
                var fields = new java.util.LinkedHashMap<String, Object>();
                if (move.hasPosition()) fields.put("pos", new double[]{move.getX(0), move.getY(0), move.getZ(0)});
                if (move.hasRotation()) fields.put("rot", new float[]{move.getYRot(0), move.getXRot(0)});
                fields.put("ground", move.isOnGround());
                fields.put("collision", move.horizontalCollision());
                capture.event("move", fields);
            }
            case ServerboundPlayerInputPacket input -> capture.event("input", Map.of("keys", keys(input.input())));
            case ServerboundPlayerCommandPacket command -> capture.event("action", Map.of("action", command.getAction().name()));
            case ServerboundUseItemPacket use -> capture.event("use", Map.of("hand", use.getHand().name(),
                    "rot", new float[]{use.getYRot(), use.getXRot()}));
            case ServerboundUseItemOnPacket use -> capture.event("use_on", Map.of("hand", use.getHand().name(),
                    "hit", xyz(use.getHitResult().getLocation())));
            default -> { }
        }
    }

    public static void correction(Minecraft client, ClientboundPlayerPositionPacket packet, double x, double y, double z) {
        var capture = active;
        if (capture == null || client.player == null || client.level != capture.world) return;
        var p = client.player;
        capture.event("correction", Map.of("id", packet.id(), "before", new double[]{x, y, z},
                "pos", xyz(p.position()), "rot", new float[]{p.getYRot(), p.getXRot()},
                "packetVel", xyz(packet.change().deltaMovement()), "relative", packet.relatives()));
    }

    private void event(String type, Map<String, ?> fields) {
        var row = new java.util.LinkedHashMap<String, Object>(fields);
        row.put("type", type);
        row.put("world", worldIndex);
        row.put("tick", tick);
        row.put("us", elapsedNanos() / 1_000);
        file.event(row);
    }

    private static int keys(Input i) {
        return mask(i.forward(), i.backward(), i.left(), i.right(), i.jump(), i.shift(), i.sprint());
    }

    private static int mask(boolean... keys) {
        int result = 0;
        for (int i = 0; i < keys.length; i++) if (keys[i]) result |= 1 << i;
        return result;
    }

    private static double[] xyz(Vec3 v) { return new double[]{v.x, v.y, v.z}; }

    private static double[] box(AABB b) {
        return new double[]{b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ};
    }

    private static void message(Minecraft client, String text) {
        if (client.player != null) client.player.sendSystemMessage(Component.literal("[Pathfinder REC] " + text));
    }
}
