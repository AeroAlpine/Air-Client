package com.coflnet.flipper.trading;

import net.minecraft.client.Minecraft;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What the other members of the co-op do on the Bazaar, read from "Co-op Bazaar Orders".
 * Their orders ("By: someone else") are never touched; this only watches them.
 *
 * <p>A co-op order that was not there in the last scan means a member is placing orders right
 * now, most likely with this same flipper. While that is so, items are split between the
 * accounts without talking to each other: every bot computes the same owner per item from the
 * item and the players' names, and only buys its own ones (before, both placed Bobbin' Time III
 * at the same price at the same moment). The value of every new co-op order also goes into the
 * daily limit: Hypixel counts the whole co-op.
 */
public final class CoopActivity {
    static final long ACTIVE_MS = 10 * 60_000L;

    private static Set<String> seen;
    private static final Set<String> members = new HashSet<>();
    private static volatile long activeAt;

    private CoopActivity() {
    }

    /** Every complete scan of the order menu. */
    static synchronized void observe(List<ScreenUtil.GuiOrder> rows) {
        Set<String> now = new HashSet<>();
        long newCoins = 0;
        for (ScreenUtil.GuiOrder row : rows) {
            if (!row.otherCoopMember) continue;
            if (row.owner != null) members.add(row.owner.toLowerCase(Locale.ROOT));
            String key = (row.sellSide ? "S|" : "B|") + row.itemName + "|" + row.unitPrice + "|" + row.amount;
            now.add(key);
            if (seen != null && !seen.contains(key)) {
                newCoins += Math.round(row.unitPrice * row.amount);
            }
        }
        if (seen != null && newCoins > 0) {
            if (!partnerActive()) {
                System.out.println("[Flipper] Coop-Mitglied platziert gerade Orders - Items werden aufgeteilt");
            }
            activeAt = System.currentTimeMillis();
            BazaarDailyLimit.addCoopVolume(newCoins);
        }
        seen = now;
    }

    public static boolean partnerActive() {
        return System.currentTimeMillis() - activeAt < ACTIVE_MS;
    }

    /** Whether this account buys the item while a co-op member flips at the same time. */
    static synchronized boolean mine(String productId) {
        if (!partnerActive() || members.isEmpty() || productId == null) return true;
        var player = Minecraft.getInstance().player;
        if (player == null) return true;
        String me = player.getGameProfile().name().toLowerCase(Locale.ROOT);
        long best = score(productId, me);
        for (String member : members) {
            if (!member.equals(me) && score(productId, member) > best) return false;
        }
        return true;
    }

    private static long score(String productId, String player) {
        // Same result on every account: no String.hashCode-only bias for similar names.
        long h = 1125899906842597L;
        for (char c : (productId + "#" + player).toCharArray()) h = 31 * h + c;
        h ^= (h >>> 33);
        h *= 0xff51afd7ed558ccdL;
        h ^= (h >>> 33);
        return h;
    }
}
