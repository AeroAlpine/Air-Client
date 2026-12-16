package pingplus.voicechat.client.gui.glass;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import pingplus.voicechat.client.gui.air.AirShapes;
import pingplus.voicechat.client.gui.air.AirUi;
import pingplus.voicechat.client.gui.air.AirIcon;

/** Lightweight common backdrop; original loading text, progress and cancel actions stay intact. */
public final class GlassTransition {
    public static void draw(GuiGraphicsExtractor g) {
        int w=g.guiWidth(), h=g.guiHeight();
        MenuBackground.draw(g);
        g.fillGradient(0,0,w,h,0x30101920,0x60101920);
        if (!AirUi.legacy()) {
            g.fill(0,0,w,h,0x74030914);
            int pw=Math.min(374,w-24), ph=Math.min(172,h-16);
            AirShapes.panel(g,(w-pw)/2,(h-ph)/2,pw,ph,13,0xff0c1522);
            if (ph>=152) {
                if (AirUi.impasto()) AirIcon.wordmark(g,w/2-53,(h-ph)/2+11,106,0xffffffff);
                else AirIcon.WING.draw(g,w/2-12,(h-ph)/2+12,24,0xff94dcff);
            }
            g.nextStratum();
            return;
        }
        GlassStyle.surface(g,16,20,Math.max(1,w-32),Math.max(1,h-40),1,.3f);
        g.nextStratum();
    }
    private GlassTransition() {}
}
