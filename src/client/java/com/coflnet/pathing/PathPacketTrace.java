package com.coflnet.pathing;

import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;

/** Read-only capture of vanilla movement traffic for comparing manual and automatic walking. */
public final class PathPacketTrace {
    private static final Logger LOG = LoggerFactory.getLogger("AirClient.PathTrace");
    private static final int HISTORY = 36;
    private static final long CAPTURE_NS = 12_000_000_000L;
    private static final Deque<Sample> recent = new ArrayDeque<>();
    private static ClientLevel world;
    private static String captureMode;
    private static long captureStarted;

    private record Sample(long at, Packet<?> packet, boolean sprint, String driver) {}

    private PathPacketTrace() {}

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommands.literal("pathtrace")
                .then(ClientCommands.literal("manual").executes(ctx -> begin(ctx.getSource(), "manual")))
                .then(ClientCommands.literal("auto").executes(ctx -> begin(ctx.getSource(), "auto"))));
    }

    private static int begin(FabricClientCommandSource source, String mode) {
        Minecraft client = Minecraft.getInstance();
        updateWorld(client);
        if (client.player == null || client.level == null) return 0;
        recent.clear();
        captureMode = mode;
        captureStarted = System.nanoTime();
        LOG.info("capture start {} stats={} speedAttributeBase={} sprinting={}", mode,
                PlayerMovementStats.read(client.player).summary(),
                client.player.getAttributeBaseValue(Attributes.MOVEMENT_SPEED), client.player.isSprinting());
        source.sendFeedback(Component.literal("Pathfinder-Trace läuft 12 Sekunden (" + mode + ")."));
        return 1;
    }

    public static void outgoing(Connection connection, Packet<?> packet) {
        if (!(packet instanceof ServerboundMovePlayerPacket || packet instanceof ServerboundPlayerInputPacket
                || packet instanceof ServerboundClientTickEndPacket || packet instanceof ServerboundPlayerCommandPacket
                || packet instanceof ServerboundAcceptTeleportationPacket)) return;
        Minecraft client = Minecraft.getInstance();
        if (!client.isSameThread() || client.player == null || client.getConnection() == null
                || client.getConnection().getConnection() != connection) return;
        updateWorld(client);
        if (!enabled()) return;

        long now = System.nanoTime();
        var player = client.player;
        var sample = new Sample(now, packet, player.isSprinting(), player.input.getClass().getSimpleName());
        recent.addLast(sample);
        if (recent.size() > HISTORY) recent.removeFirst();
        if (captureMode != null) {
            LOG.info("{} +{}ms {}", captureMode, ms(now - captureStarted), describe(sample));
        }
    }

    private static String describe(Sample sample) {
        return switch (sample.packet()) {
            case ServerboundMovePlayerPacket m -> {
                String position = m.hasPosition()
                        ? format("%.3f,%.3f,%.3f", m.getX(0), m.getY(0), m.getZ(0)) : "-";
                String rotation = m.hasRotation() ? format("%.2f,%.2f", m.getYRot(0), m.getXRot(0)) : "-";
                yield "move pos=" + position + " rot=" + rotation + " ground=" + m.isOnGround()
                        + " collision=" + m.horizontalCollision() + " sprint=" + sample.sprint()
                        + " driver=" + sample.driver();
            }
            case ServerboundPlayerInputPacket input -> "keys " + input.input();
            case ServerboundPlayerCommandPacket command -> "action " + command.getAction();
            case ServerboundAcceptTeleportationPacket ignored -> "teleport ack";
            default -> "tick end";
        };
    }

    public static long correctionStart(Minecraft client) {
        updateWorld(client);
        return enabled() ? System.nanoTime() : 0;
    }

    public static void correction(Minecraft client, ClientboundPlayerPositionPacket packet, long at,
                                  double previousX, double previousY, double previousZ) {
        if (at == 0 || client.player == null) return;
        var player = client.player;
        double distance = player.distanceToSqr(previousX, previousY, previousZ);
        if (distance < 0.01 || distance > 144 || AotvAssist.isBusy()) return;
        if (captureMode == null && !PathVisuals.pathingActive()) return;

        StringBuilder line = new StringBuilder("correction id=").append(packet.id())
                .append(" before=").append(format("%.3f,%.3f,%.3f", previousX, previousY, previousZ))
                .append(" after=").append(player.position()).append(" flags=").append(packet.relatives())
                .append(" packetVel=").append(packet.change().deltaMovement()).append(" history=");
        for (Sample sample : recent) {
            if (sample.at() <= at && at - sample.at() < 1_000_000_000L) {
                line.append('[').append(ms(sample.at() - at)).append("ms ").append(describe(sample)).append(']');
            }
        }
        LOG.info("{}", line);
    }

    private static void updateWorld(Minecraft client) {
        if (world == client.level) return;
        world = client.level;
        recent.clear();
        captureMode = null;
    }

    private static boolean enabled() {
        if (captureMode != null && System.nanoTime() - captureStarted >= CAPTURE_NS) {
            LOG.info("capture end {}", captureMode);
            captureMode = null;
        }
        return captureMode != null || PathfinderConfig.get().movementDiagnostics;
    }

    private static String format(String pattern, Object... values) {
        return String.format(Locale.ROOT, pattern, values);
    }

    private static long ms(long nanos) { return nanos / 1_000_000L; }
}
