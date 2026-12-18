package pingplus.voicechat.mixin.client;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pingplus.voicechat.client.gui.air.AirProjection;
import pingplus.voicechat.client.gui.glass.GlassBackdrop;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

@Mixin(GuiRenderer.class)
public abstract class GlassGuiRendererMixin {
    @Shadow @Final private List<?> draws;
    @Shadow private RenderPipeline previousPipeline;
    @Unique private final Map<Integer,AirProjection.Boundary> air$planes=new HashMap<>();
    @Unique private final Map<GpuTextureView,TextureSetup> air$fonts=new IdentityHashMap<>();
    @Unique private boolean air$projecting;

    @Inject(method = "render", at = @At("HEAD"))
    private void voicechat$prepareGlass(CallbackInfo ci) {
        air$planes.clear();
        air$fonts.clear();
        air$projecting=false;
        GlassBackdrop.beginFrame(Minecraft.getInstance().gameRenderer.mainRenderTarget());
    }

    @Inject(method="addElementToMesh",at=@At("HEAD"),cancellable=true)
    private void air$panelBoundary(GuiElementRenderState state,CallbackInfo ci) {
        if (state instanceof AirProjection.Boundary boundary) {
            // Prevent the first glyph/quad of a new plane from joining a batch on the old one.
            previousPipeline=null;
            air$projecting=boundary.transform()!=null;
            air$planes.put(draws.size(),boundary);
            ci.cancel();
        }
    }

    // A tilted text line cannot be snapped to screen pixels. Filter only those glyph atlases.
    @ModifyExpressionValue(method="addElementToMesh", at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/state/gui/GuiElementRenderState;textureSetup()Lnet/minecraft/client/gui/render/TextureSetup;"))
    private TextureSetup air$filterGlyphs(TextureSetup textures,GuiElementRenderState state) {
        if (!air$projecting || textures.texure0()==null ||
                (state.pipeline()!=RenderPipelines.GUI_TEXT && state.pipeline()!=RenderPipelines.GUI_TEXT_GRAYSCALE))
            return textures;
        return air$fonts.computeIfAbsent(textures.texure0(),atlas->
                TextureSetup.singleTexture(atlas,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)));
    }

    @WrapMethod(method = "executeDrawRange")
    private void voicechat$captureBeforeGlass(Supplier<String> label, RenderTarget target,
                                             GpuBufferSlice transforms, int start, int end,
                                             Operation<Void> original) {
        if (!GlassBackdrop.hasLayers() && air$planes.isEmpty()) {
            original.call(label, target, transforms, start, end);
            return;
        }
        int pendingStart = start;
        var current = transforms;
        for (int i = start; i < end; i++) {
            var plane = air$planes.isEmpty() ? null : air$planes.get(i);
            var textures = ((GlassGuiDrawAccessor) draws.get(i)).voicechat$getTextureSetup();
            var layer = GlassBackdrop.pendingCapture(textures);
            if (layer == null && plane == null) continue;
            // Finish preceding HUD/background draws before capturing each layer independently.
            // HUD and screen glass can occur in the same range when a screen skips vanilla blur.
            if (i > pendingStart) original.call(label, target, current, pendingStart, i);
            if (layer != null) layer.capture(target);
            if (plane != null) current = plane.transform()==null ? transforms :
                    RenderSystem.getDynamicUniforms().writeTransform(plane.transform());
            pendingStart = i;
        }
        if (pendingStart < end) original.call(label, target, current, pendingStart, end);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void voicechat$closeGlass(CallbackInfo ci) {
        GlassBackdrop.close();
    }
}
