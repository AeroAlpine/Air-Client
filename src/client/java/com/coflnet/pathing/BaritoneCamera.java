package com.coflnet.pathing;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;

/**
 * While walking, Baritone turns the real camera itself (no separate server direction): the
 * camera is exactly the walking direction and what the server sees. Baritone decides 20 times a
 * second; between two ticks this moves the camera smoothly from this tick's rotation to the one
 * Baritone will have next tick (same turn limit), so the turn looks fluid and arrives exactly
 * where Baritone continues - no catching up, no snapping.
 */
public final class BaritoneCamera {
    private static volatile boolean active;
    private static float fromYaw, fromPitch, toYaw, toPitch;
    private static long tickNanos;

    private BaritoneCamera() {
    }

    /** End of a client tick: Baritone's rotation now and where it will be next tick. */
    public static void record(LocalPlayer player, float nextYaw, float nextPitch) {
        fromYaw = player.getYRot();
        fromPitch = player.getXRot();
        toYaw = nextYaw;
        toPitch = nextPitch;
        tickNanos = System.nanoTime();
        active = true;
    }

    public static void stop() {
        active = false;
    }

    public static boolean active() {
        return active;
    }

    /** Every rendered frame. */
    public static void frame(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (!active || player == null || AotvAssist.isBusy()) return;
        double since = (System.nanoTime() - tickNanos) / 50_000_000.0; // ticks since the record
        if (since > 3) { // no Baritone tick for a while: stop steering the camera
            active = false;
            return;
        }
        float f = (float) Math.clamp(since, 0.0, 1.0);
        float yaw = fromYaw + Mth.wrapDegrees(toYaw - fromYaw) * f;
        float pitch = fromPitch + (toPitch - fromPitch) * f;
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(Mth.clamp(pitch, -90f, 90f));
    }
}
