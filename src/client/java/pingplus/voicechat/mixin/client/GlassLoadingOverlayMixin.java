package pingplus.voicechat.mixin.client;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pingplus.voicechat.client.gui.glass.GlassStyle;
import pingplus.voicechat.client.gui.glass.LoadingTitleTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import pingplus.voicechat.client.gui.glass.LoadingTitleRenderer;
import java.util.function.IntSupplier;
import pingplus.voicechat.client.gui.air.AirUi;
import pingplus.voicechat.client.gui.air.AirIcon;
import pingplus.voicechat.client.gui.air.Impasto;

/** Changes visuals only. Vanilla owns completion callbacks, failures, timing and overlay removal. */
@Mixin(LoadingOverlay.class)
public abstract class GlassLoadingOverlayMixin {
    @Shadow @Final private ReloadInstance reload;
    @Shadow private long fadeOutStart;
    @Shadow private long fadeInStart;
    @Shadow @Final private boolean fadeIn;

    @Inject(method="registerTextures", at=@At("TAIL"))
    private static void registerTitle(TextureManager textures, CallbackInfo ci) {
        textures.registerAndLoad(LoadingTitleTexture.ID, new LoadingTitleTexture());
        textures.registerAndLoad(AirIcon.ATLAS, new LoadingTitleTexture(AirIcon.ATLAS));
        if (AirUi.impasto()) {
            textures.registerAndLoad(Impasto.BRAND, new LoadingTitleTexture(Impasto.BRAND));
            textures.registerAndLoad(Impasto.BRUSH, new LoadingTitleTexture(Impasto.BRUSH));
        }
    }

    @Redirect(method="extractRenderState", at=@At(value="INVOKE",target="Ljava/util/function/IntSupplier;getAsInt()I"))
    private int glassBackground(IntSupplier supplier) { return AirUi.legacy() ? 0xFFF4F3F1 : 0xFF080F1D; }

    @Redirect(method="extractRenderState", at=@At(value="INVOKE",target="Lnet/minecraft/client/gui/GuiGraphicsExtractor;blit(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIIIII)V"))
    private void hideLogo(GuiGraphicsExtractor g, RenderPipeline p, Identifier texture, int x,int y,float u,float v,int w,int h,int rw,int rh,int tw,int th,int color) {}

    @Inject(method="extractProgressBar",at=@At("HEAD"),cancellable=true)
    private void hideOldProgress(GuiGraphicsExtractor g,int x,int y,int right,int bottom,float alpha,CallbackInfo ci) { ci.cancel(); }

    @Inject(method="extractRenderState",at=@At("TAIL"))
    private void drawIdentity(GuiGraphicsExtractor g,int mx,int my,float dt,CallbackInfo ci) {
        long now=Util.getMillis();
        float opacity=fadeOutStart >= 0 ? 1-Math.clamp((now-fadeOutStart-1000)/1000f,0,1)
                : fadeIn ? Math.clamp((now-fadeInStart)/500f,0,1) : 1;
        if (!AirUi.legacy()) {
            int cx = g.guiWidth()/2, cy = g.guiHeight()/2;
            int size = Math.min(76, g.guiHeight()/5);
            if (AirUi.impasto()) {
                int w=Math.min(g.guiWidth()-32,size*4);
                Impasto.wordmark(g,cx-w/2,cy-w/8-8,w,GlassStyle.alpha(0xffffffff,opacity));
                int y=cy+w/8+10;
                int complete=Math.round(w*Math.clamp(reload.getActualProgress(),0,1));
                Impasto.stroke(g,Impasto.NAVY,cx-w/2,y,w,6,GlassStyle.alpha(0xffffffff,opacity));
                Impasto.stroke(g,Impasto.WHITE,cx-w/2,y,complete,6,GlassStyle.alpha(0xffffffff,opacity));
                return;
            }
            AirIcon.WING.draw(g,cx-size/2,cy-size/2-9,size,GlassStyle.alpha(0xffffffff,opacity));
            int width = size*2, x=cx-size, y=cy+size/2+13;
            g.fill(x,y,x+width,y+2,GlassStyle.alpha(0xff21334d,opacity));
            int complete = Math.round(width*Math.clamp(reload.getActualProgress(),0,1));
            if (complete>0) g.fill(x,y,x+complete,y+2,GlassStyle.alpha(0xff82ddff,opacity));
            return;
        }
        // Preserve the supplied artwork's aspect ratio, with only a slim progress bar below it.
        double scale = Math.min(g.guiWidth() * 0.82 / 1024.0, (g.guiHeight() - 52) / 559.0);
        int w = Math.max(1, (int)Math.round(1024 * scale));
        int h = Math.max(1, (int)Math.round(559 * scale));
        int x = (g.guiWidth() - w) / 2;
        int y = (g.guiHeight() - h - 18) / 2;
        LoadingTitleRenderer.draw(g, x, y, w, h, opacity);
        int barWidth = Math.max(20, (int)(w * 0.55));
        int barX = (g.guiWidth() - barWidth) / 2;
        int barY = y + h + 6;
        GlassStyle.round(g, barX, barY, barWidth, 4, 2, GlassStyle.alpha(0xFFD7DEE0, opacity));
        int progress = Math.round(barWidth * Math.clamp(reload.getActualProgress(), 0, 1));
        GlassStyle.round(g, barX, barY, progress, 4, 2, GlassStyle.alpha(0xFF526E7C, opacity));
        if (progress > 2) {
            g.fill(barX + 1, barY + 1, barX + progress - 1, barY + 2, GlassStyle.alpha(0xFF9DB4C0, opacity));
        }
    }
}
