package com.coflnet.mining;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import pingplus.voicechat.client.PlayerSettings;
import pingplus.voicechat.client.gui.glass.GlassStyle;

import java.util.Locale;

/**
 * Small glass tag under the crosshair: which ore you look at, its strength and how long it takes.
 * The time comes from your own measured break times (the real number, lag included) and, when the
 * tab list shows your mining speed, from the formula as well.
 */
final class MiningBlockInfo {
    private MiningBlockInfo() {
    }

    private static String label="";
    private static int color;

    static int width() { return Minecraft.getInstance().font.width(label)+12; }

    static boolean visible() {
        Minecraft mc = Minecraft.getInstance();
        if (!PlayerSettings.miningOres || !PlayerSettings.miningBlockInfo || mc.player == null
                || mc.gui.screen() != null || !MiningState.inMiningIsland()) return false;
        MiningBlock block = MiningFeatures.targetBlock(mc);
        if (block == null) return false;
        StringBuilder text = new StringBuilder(block.label).append("  ").append(block.strength);
        double speed = MiningState.miningSpeed();
        int ticks = block.ticks(speed);
        if (ticks > 0) {
            text.append("  ·  ").append(ticks).append(ticks == 1 ? " tick" : " ticks");
            double next = block.speedForNextTick(speed);
            if (next > 0) text.append(" (+").append(Math.round(next)).append(" speed = -1)");
        }
        long measured = MiningFeatures.stats().avgMs(block);
        if (measured > 0) text.append("  ·  ⌀ ").append(String.format(Locale.ROOT, "%.2fs", measured / 1000.0));
        label=text.toString();
        color=block.color;
        return true;
    }

    static void render(GuiGraphicsExtractor g) {
        g.nextStratum();
        GlassStyle.surface(g,0,0,width(),14,.85f,.08f,false);
        g.nextStratum();
        g.fill(3,4,5,10,color);
        g.text(Minecraft.getInstance().font,label,8,3,GlassStyle.TEXT,false);
    }
}
