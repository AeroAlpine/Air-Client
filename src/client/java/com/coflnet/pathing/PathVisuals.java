package com.coflnet.pathing;

import baritone.api.BaritoneAPI;
import baritone.pathing.movement.RouteSafety;
import baritone.api.IBaritone;
import baritone.api.pathing.calc.IPath;
import com.coflnet.failsafe.Failsafe;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Displays measured movement and frame events without changing the path executor. */
public final class PathVisuals implements ClientModInitializer {
    private static final long WINDOW = 5_000_000_000L;
    private static final long SLOW_FRAME = 50_000_000L;
    private static final Deque<Event> recent = new ArrayDeque<>();
    private static IPath previousPath;
    private static ClientLevel world;
    private static long lastActive;
    private static long lastFrame;
    private static long lastCorrectionReplan;
    private static boolean walking;
    private static net.minecraft.core.BlockPos correctionCell;
    private static long correctionTime, pendingUntil;

    private enum Kind { CORRECTION, PATH_CHANGE, FRAME, WARP_SEARCH }
    private record Event(long time, Kind kind, double value) {}

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> PathPacketTrace.register(dispatcher));
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("voicechat", "pathfinder_diagnostics"),
                (graphics, delta) -> render(graphics));
    }

    static boolean pathingActive() {
        return walking || AotvAssist.isBusy();
    }

    public static boolean rawCamera() {
        Minecraft client = Minecraft.getInstance();
        if (client.level != world || world == null || !PathfinderConfig.get().serverRotationView || Failsafe.ownsCamera()) return false;
        return walking || AotvAssist.isBusy();
    }

    public static BooleanSupplier serverViewEnabled() {
        return () -> PathfinderConfig.get().serverRotationView;
    }

    public static Runnable toggleServerView() {
        return () -> {
            var config = PathfinderConfig.get();
            config.serverRotationView = !config.serverRotationView;
            config.save();
        };
    }

    public static BooleanSupplier diagnosticsEnabled() {
        return () -> PathfinderConfig.get().movementDiagnostics;
    }

    public static Runnable toggleDiagnostics() {
        return () -> {
            var config = PathfinderConfig.get();
            config.movementDiagnostics = !config.movementDiagnostics;
            config.save();
        };
    }

    public static void tick(Minecraft client, IBaritone baritone) {
        if (world != client.level || client.player == null) {
            world = client.level;
            walking = false;
            previousPath = null;
            correctionCell = null;
            pendingUntil = correctionTime = 0;
            lastActive = lastFrame = lastCorrectionReplan = 0;
            recent.clear();
            return;
        }
        var executor = baritone == null ? null : baritone.getPathingBehavior().getCurrent();
        walking = executor != null || pingplus.voicechat.client.FollowFeature.walkPathing();
        if (pendingUntil != 0) {
            long now = System.nanoTime();
            if (!walking || now > pendingUntil) pendingUntil = 0;
            else if (client.player.onGround()) {
                pendingUntil = 0;
                replanAfterCorrection(client, now, true);
            }
        }
        if (!PathfinderConfig.get().movementDiagnostics) {
            previousPath = null;
            lastActive = lastFrame = 0;
            recent.clear();
            return;
        }
        long now = System.nanoTime();
        prune(now);
        if (walking || AotvAssist.isBusy()) lastActive = now;

        IPath path = executor == null ? null : executor.getPath();
        if (path != null && previousPath != null && path != previousPath
                && !path.getSrc().equals(previousPath.getDest())) {
            add(now, Kind.PATH_CHANGE, 0);
        }
        if (path != null || !visible(now)) previousPath = path;
    }

    public static void onPositionPacket(Minecraft client, double x, double y, double z) {
        var player = client.player;
        if (player == null || client.level != world || AotvAssist.isBusy()) return;
        long now = System.nanoTime();
        double dx = player.getX() - x, dy = player.getY() - y, dz = player.getZ() - z;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (distance > 12.0 || distance <= 0.05) return;

        if (PathfinderConfig.get().movementDiagnostics && visible(now)) add(now, Kind.CORRECTION, distance);
        if (!walking || !PathfinderConfig.get().setbackGuard) return;
        var cell = player.blockPosition();
        boolean repeat = correctionCell != null && cell.distSqr(correctionCell) <= 2
                && now - correctionTime < 1_500_000_000L;
        correctionTime = now;
        correctionCell = cell;
        if (repeat) {
            pendingUntil = now + 750_000_000L;
        } else if (Math.hypot(dx, dz) >= 0.75 && Math.abs(dy) <= 0.5) {
            replanAfterCorrection(client, now, false);
        }
    }

    private static void replanAfterCorrection(Minecraft client, long now, boolean repeated) {
        if (!PathfinderConfig.get().setbackGuard || !client.player.onGround()
                || lastCorrectionReplan != 0 && now - lastCorrectionReplan < 500_000_000L) return;
        IBaritone baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        if (baritone == null) return;
        var behavior = baritone.getPathingBehavior();
        var process = baritone.getCustomGoalProcess();
        var path = behavior.getCurrent();
        if (path == null || !process.isActive() || process.getGoal() == null) return;

        var moves = path.getPath().movements();
        int index = path.getPosition();
        if (index < 0 || index >= moves.size()) return;
        var current = moves.get(index);
        var corrected = client.player.blockPosition();
        if (repeated) {
            if (correctionCell == null || corrected.distSqr(correctionCell) > 2
                    || corrected.distSqr(current.getSrc()) > 5 && corrected.distSqr(current.getDest()) > 5) return;
            RouteSafety.reject(client.level, current.getSrc(), current.getDest());
        } else if (corrected.equals(current.getSrc()) || corrected.equals(current.getDest())) return;

        var goal = process.getGoal();
        lastCorrectionReplan = now;
        behavior.forceCancel();
        process.setGoalAndPath(goal);
        System.out.println("[Pathfinder] Pfad nach Positionskorrektur neu gestartet bei " + corrected.toShortString());
    }

    public static void frame(Minecraft client) {
        long now = System.nanoTime();
        if (client.level != world || !PathfinderConfig.get().movementDiagnostics || !visible(now) || client.gui.screen() != null) {
            lastFrame = 0;
            return;
        }
        if (lastFrame != 0 && now - lastFrame >= SLOW_FRAME) {
            add(now, Kind.FRAME, (now - lastFrame) / 1_000_000.0);
        }
        lastFrame = now;
    }

    static void onWarpSearch(double milliseconds) {
        if (milliseconds >= 10 && PathfinderConfig.get().movementDiagnostics) {
            add(System.nanoTime(), Kind.WARP_SEARCH, milliseconds);
        }
    }

    private static void add(long now, Kind kind, double value) {
        prune(now);
        recent.addLast(new Event(now, kind, value));
    }

    private static void prune(long now) {
        while (!recent.isEmpty() && now - recent.getFirst().time > WINDOW) recent.removeFirst();
    }

    private static boolean visible(long now) {
        return lastActive != 0 && now - lastActive <= WINDOW;
    }

    private static void render(GuiGraphicsExtractor graphics) {
        Minecraft client = Minecraft.getInstance();
        if (client.level != world || client.gui.screen() != null || !PathfinderConfig.get().movementDiagnostics) return;
        long now = System.nanoTime();
        if (!visible(now)) return;
        prune(now);
        int corrections = 0, changes = 0, frames = 0;
        double lastCorrection = 0, maxFrame = 0, maxSearch = 0;
        for (Event event : recent) {
            switch (event.kind) {
                case CORRECTION -> { corrections++; lastCorrection = event.value; }
                case PATH_CHANGE -> changes++;
                case WARP_SEARCH -> maxSearch = Math.max(maxSearch, event.value);
                case FRAME -> { frames++; maxFrame = Math.max(maxFrame, event.value); }
            }
        }
        String movement = String.format(Locale.ROOT,
                "Pathfinder (5s)  Setbacks %d (%.2f Bl.)  |  Pfadwechsel %d",
                corrections, lastCorrection, changes);
        String timing = String.format(Locale.ROOT,
                "Lange Frames %d (max. %.0f ms)  |  Warp-Suche max. %.0f ms",
                frames, maxFrame, maxSearch);
        int width = Math.max(client.font.width(movement), client.font.width(timing));
        int x = Math.max(4, (graphics.guiWidth() - width) / 2);
        int y = Math.max(graphics.guiHeight() / 2 + 12, graphics.guiHeight() - 108);
        graphics.fill(x - 3, y - 2, x + width + 3, y + 21, 0xC0000000);
        graphics.text(client.font, movement, x, y, 0xFFFFFFFF, true);
        graphics.text(client.font, timing, x, y + 11, 0xFFE5E7EB, true);
    }
}
