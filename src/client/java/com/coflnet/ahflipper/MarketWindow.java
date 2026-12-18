package com.coflnet.ahflipper;

import com.coflnet.flipper.analysis.BazaarFlipTracker;
import com.coflnet.gui.RenderUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import pingplus.voicechat.client.gui.air.AirDialog;
import pingplus.voicechat.client.gui.air.AirCanvas;
import pingplus.voicechat.client.gui.air.AirShapes;
import pingplus.voicechat.client.gui.air.AirStyle;
import pingplus.voicechat.client.gui.air.AirUi;

import java.util.List;

/** Passive trackers reuse the table and snapshot without creating buttons or opening a Screen. */
public abstract class MarketWindow extends AirDialog {
    protected MarketWindow(Component title) { super(title); }
    @Override protected final boolean tracker() { return true; }
    protected abstract void layoutTable();

    // The pinned view is drawn without an active Screen. Use the same theme in both views.
    protected static void tableTitle(GuiGraphicsExtractor g, String title, int x, int y) {
        if (AirUi.legacy()) RenderUtils.drawStringWithShadow(g, "§6" + title, x, y, 0xFFFFFFFF);
        else g.text(RenderUtils.textRenderer, title, x, y, AirStyle.theme(AirCanvas.ICE), false);
    }

    protected static void tableLabel(GuiGraphicsExtractor g, String text, int x, int y) {
        if (AirUi.legacy()) RenderUtils.drawString(g, "§8" + text, x, y, 0xFF888888);
        else g.text(RenderUtils.textRenderer, text, x, y, AirStyle.theme(AirCanvas.SECONDARY), false);
    }

    protected static void labelStrip(GuiGraphicsExtractor g, int x, int y, int width) {
        if (AirUi.glass()) AirShapes.rect(g, x + 6, y - 2, width - 12, 12, 3, 0x990c1a31);
    }

    private static final class Views {
        static final MarketWindow BAZAAR=new BazaarFlipScreen();
        static final List<MarketWindow> ALL=List.of(new AhInvestmentScreen(),AhFireSaleSkinScreen.PREVIEW,BAZAAR);
    }

    private static boolean monitoringBazaar;

    public static void tick(Minecraft mc) {
        boolean wanted=false;
        if (mc.player!=null && mc.level!=null && !AirUi.legacy()) {
            var panel=Views.BAZAAR.window();
            wanted=panel!=null && panel.staysOn();
        }
        if (wanted==monitoringBazaar) return;
        monitoringBazaar=wanted;
        if (wanted) BazaarFlipTracker.start();
        else if (!(mc.gui.screen() instanceof BazaarFlipScreen)) BazaarFlipTracker.stop();
    }

    public static void disconnect() {
        if (monitoringBazaar) BazaarFlipTracker.stop();
        monitoringBazaar=false;
    }

    public static void render(GuiGraphicsExtractor graphics) {
        var mc=Minecraft.getInstance();
        if (mc.player==null || mc.level==null || mc.gui.screen()!=null || mc.gui.hud.isHidden() || AirUi.legacy()) return;
        for (var view:Views.ALL) {
            var panel=view.window();
            if (panel==null || !panel.staysOn()) continue;
            view.width=WINDOW_WIDTH;
            view.height=view.preferredHeight();
            if (!panel.begin(graphics,view.width,view.height,true)) continue;
            try {
                view.layoutTable();
                view.backdrop(graphics,-10000,-10000,0);
            } finally { panel.end(graphics); }
        }
    }
}
