package com.coflnet.pathing;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

import java.util.HashSet;
import java.util.Set;

/**
 * One place for the sneak key of all bots (miner, etherwarp, stopping on a goal). Sneaking that
 * flickered on and off for a tick or two looked like a tweak, and the hand-over from the miner
 * to the etherwarp and back let go of sneak in between. Now:
 * <ul>
 *   <li>once down, sneak stays at least {@link #MIN_TICKS} ticks (half a second);</li>
 *   <li>when the last user lets go it is released a few ticks later - the next user (miner after
 *       an etherwarp) takes it over without a gap;</li>
 *   <li>{@link #releaseNow()}: at once, for a plain AOTV teleport (sneaking makes it an etherwarp).</li>
 * </ul>
 */
public final class SneakControl {
    public static final int MIN_TICKS = 10;
    private static final int HANDOVER_TICKS = 3;
    private static final Set<String> owners = new HashSet<>();
    private static boolean down;
    private static int tick;
    private static int startedAt;
    private static int lastWantAt;

    private SneakControl() {
    }

    /** {@code owner} wants to sneak (until {@link #release}). */
    public static synchronized void hold(String owner) {
        owners.add(owner);
        lastWantAt = tick;
        if (!down) {
            down = true;
            startedAt = tick;
        }
        Minecraft.getInstance().options.keyShift.setDown(true);
    }

    /** {@code owner} no longer needs sneak (released later, see the class comment). */
    public static synchronized void release(String owner) {
        if (owners.remove(owner)) {
            lastWantAt = tick;
        }
    }

    public static synchronized void releaseImmediately(String owner) {
        owners.remove(owner);
        if (owners.isEmpty() && down) releaseNow();
    }

    /** Let go right now, whoever wants it (a plain teleport must not be sneaking). */
    public static synchronized void releaseNow() {
        owners.clear();
        if (down) {
            down = false;
            Minecraft.getInstance().options.keyShift.setDown(false);
            KeyMapping.setAll();
        }
    }

    public static synchronized boolean isDown() {
        return down;
    }

    /** Every client tick (Pathfinder system). */
    static synchronized void tick(Minecraft mc) {
        tick++;
        if (!down) return;
        if (!owners.isEmpty()) {
            mc.options.keyShift.setDown(true); // somebody else may have touched the key
            return;
        }
        if (tick - startedAt >= MIN_TICKS && tick - lastWantAt >= HANDOVER_TICKS) {
            down = false;
            mc.options.keyShift.setDown(false);
        }
    }
}
