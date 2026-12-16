package pingplus.voicechat.client.gui.air;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;

/** One quad per shape. Solid ink and canvas materials never sample the scene. */
public final class AirShapes {
    private static final RenderPipeline ART=artPipeline(false), BRISTLE=artPipeline(true);
    private static final RenderPipeline INK = pipeline(false), OIL = pipeline(true);
    private static final int FILL = 0, RIM = 1, PANEL = 2, GRID = 3, SPECTRUM = 4, SHADOW = 5, CANVAS = 6;
    private static final boolean SIMPLE=Boolean.getBoolean("air.simpleShapes");
    private AirShapes() {}

    public static void initialize() {}

    static RenderPipeline art() {
        return SIMPLE || Minecraft.getInstance().gui.overlay() instanceof LoadingOverlay ? RenderPipelines.GUI_TEXTURED : ART;
    }

    static RenderPipeline icon() {
        return AirUi.impasto() && art()==ART ? BRISTLE : art();
    }

    private static RenderPipeline artPipeline(boolean paint) {
        var shader=Identifier.fromNamespaceAndPath("voicechat","core/air_art");
        var builder=RenderPipeline.builder(RenderPipelines.GUI_TEXTURED_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("voicechat",paint?"pipeline/air_bristle":"pipeline/air_art"))
                .withVertexShader(shader).withFragmentShader(shader).withCull(false);
        if (paint) builder.withShaderDefine("BRISTLE");
        return RenderPipelines.register(builder.build());
    }

    private static RenderPipeline pipeline(boolean paint) {
        var shader = Identifier.fromNamespaceAndPath("voicechat", "core/air");
        var builder = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("voicechat", paint ? "pipeline/air_canvas" : "pipeline/air_ink"))
                .withVertexShader(shader).withFragmentShader(shader)
                .withBindGroupLayout(BindGroupLayouts.MATRICES_PROJECTION)
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                .withPrimitiveTopology(PrimitiveTopology.QUADS).withCull(false);
        if (paint) builder.withShaderDefine("OIL").withBindGroupLayout(BindGroupLayouts.SAMPLER0);
        return RenderPipelines.register(builder.build());
    }

    public static void rect(GuiGraphicsExtractor g, float x, float y, float w, float h, float radius, int color) {
        shape(g,x,y,w,h,radius,color,FILL);
    }

    public static void rim(GuiGraphicsExtractor g, float x, float y, float w, float h, float radius, int color) {
        shape(g,x,y,w,h,radius,color,RIM);
    }

    public static void grid(GuiGraphicsExtractor g, float x, float y, float w, float h, int color) {
        shape(g,x,y,w,h,x==0 && y==0 ? 0 : 7,color,GRID);
    }

    public static void spectrum(GuiGraphicsExtractor g, float x, float y, float w, float h, int color) {
        shape(g,x,y,w,h,4,color,SPECTRUM);
    }

    public static void panel(GuiGraphicsExtractor g, float x, float y, float w, float h, float radius, int color) {
        shape(g,x,y+3,w,h,radius,Math.round((color >>> 24)*.54f)<<24,SHADOW);
        shape(g,x,y,w,h,radius,color,AirUi.impasto() ? CANVAS : PANEL);
    }

    /** Single clipped painting, including the corners. The brush texture never crosses panel bounds. */
    public static void canvas(GuiGraphicsExtractor g,float x,float y,float w,float h,float radius,int color) {
        shape(g,x,y,w,h,radius,color,CANVAS);
    }

    private static void shape(GuiGraphicsExtractor g, float x, float y, float w, float h, float r, int color, int kind) {
        if (w <= 0 || h <= 0 || color >>> 24 == 0) return;
        if (Minecraft.getInstance().gui.overlay() instanceof LoadingOverlay || SIMPLE) {
            if (kind == RIM) g.outline((int)x,(int)y,(int)w,(int)h,color);
            else if (kind == SPECTRUM) {
                for (int i=0;i<32;i++) {
                    int hue = java.awt.Color.HSBtoRGB((i+.5f)/32,1,1);
                    int left=(int)(x+w*i/32), right=(int)(x+w*(i+1)/32);
                    g.fillGradient(left,(int)y,right,(int)(y+h/2),0xffffffff,hue);
                    g.fillGradient(left,(int)(y+h/2),right,(int)(y+h),hue,0xff000000);
                }
            } else if (kind != SHADOW && kind != GRID) g.fill((int)x,(int)y,(int)(x+w),(int)(y+h),color);
            return;
        }
        float pad = kind == SHADOW ? 24 : 1;
        var pose = new Matrix3x2f(g.pose());
        var scissor = g.scissorStack.peek();
        ScreenRectangle bounds = new ScreenRectangle((int)Math.floor(x-pad), (int)Math.floor(y-pad),
                (int)Math.ceil(w+pad*2)+1, (int)Math.ceil(h+pad*2)+1).transformMaxBounds(pose);
        if (scissor != null) bounds = bounds.intersection(scissor);
        if (bounds == null) return;
        // The signed UVs carry corner, quarter-unit extents and kind/radius without changing vertex formats.
        int u = Math.clamp(Math.round(w*4),1,32767) + 32768 * Math.clamp(Math.round(r*4),0,511);
        int v = Math.clamp(Math.round(h*4),1,32767) + 32768 * kind;
        g.guiRenderState.addGuiElement(new Quad(pose,x-pad,y-pad,x+w+pad,y+h+pad,u,v,color,kind==CANVAS,scissor,bounds));
    }

    private record Quad(Matrix3x2f pose, float left, float top, float right, float bottom,
                        int u, int v, int color,boolean paint,
                        ScreenRectangle scissorArea, ScreenRectangle bounds) implements GuiElementRenderState {
        @Override public RenderPipeline pipeline() { return paint ? OIL : INK; }
        @Override public TextureSetup textureSetup() {
            if (!paint) return TextureSetup.noTexture();
            var texture=Minecraft.getInstance().getTextureManager().getTexture(Impasto.SURFACE);
            return TextureSetup.singleTexture(texture.getTextureView(),texture.getSampler());
        }
        @Override public void buildVertices(VertexConsumer out) {
            out.addVertexWith2DPose(pose,left,top).setUv(-u,-v).setColor(color);
            out.addVertexWith2DPose(pose,left,bottom).setUv(-u,v).setColor(color);
            out.addVertexWith2DPose(pose,right,bottom).setUv(u,v).setColor(color);
            out.addVertexWith2DPose(pose,right,top).setUv(u,-v).setColor(color);
        }
    }
}
