package pingplus.voicechat.client.gui.air;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector2f;

/** Project a whole GUI stratum, including vanilla glyphs, icons and the inventory player preview.
 * The same homography maps pointer input back into the flat panel's design units. */
public final class AirProjection {
    private final Matrix3f forward, inverse;

    public AirProjection(Matrix3f matrix) {
        forward=matrix;
        inverse=new Matrix3f(matrix).invert();
    }

    private static Vector2f project(Matrix3f m,float x,float y) {
        float w=m.m02()*x+m.m12()*y+m.m22();
        if (w<=.00001f) return new Vector2f(-10000,-10000);
        return new Vector2f((m.m00()*x+m.m10()*y+m.m20())/w,(m.m01()*x+m.m11()*y+m.m21())/w);
    }
    public Vector2f toScreen(float x,float y) { return project(forward,x,y); }
    public Vector2f toPanel(float x,float y) { return project(inverse,x,y); }

    public boolean intersects(int x,int y,int w,int h,int screenWidth,int screenHeight) {
        var a=toScreen(x,y);
        var b=toScreen(x+w,y);
        var c=toScreen(x,y+h);
        var d=toScreen(x+w,y+h);
        var min=new Vector2f(a).min(b).min(c).min(d);
        var max=a.max(b).max(c).max(d);
        return min.x<=screenWidth && min.y<=screenHeight && max.x>=0 && max.y>=0;
    }

    /** Conjugate by the GUI scale. Keep Z in the middle of the vanilla GUI depth interval
     * even after division by W. No additional framebuffers or rasterized text copies. */
    public Matrix4f modelView(float scale) {
        var m=forward;
        float z=-6000f;
        return new Matrix4f(
                m.m00(),m.m01(),z*m.m02()/scale,m.m02()/scale,
                m.m10(),m.m11(),z*m.m12()/scale,m.m12()/scale,
                0,0,1,0,
                scale*m.m20(),scale*m.m21(),z*m.m22(),m.m22());
    }

    public void begin(GuiGraphicsExtractor g,float scale) { boundary(g,modelView(scale)); }
    public static void end(GuiGraphicsExtractor g) { boundary(g,null); }
    private static void boundary(GuiGraphicsExtractor g,Matrix4f transform) {
        g.nextStratum();
        g.guiRenderState.addGuiElement(new Boundary(transform));
        g.nextStratum();
    }

    /** Consumed by GlassGuiRendererMixin during mesh preparation, never drawn. */
    public record Boundary(Matrix4f transform) implements GuiElementRenderState {
        @Override public RenderPipeline pipeline() { return RenderPipelines.GUI; }
        @Override public TextureSetup textureSetup() { return TextureSetup.noTexture(); }
        @Override public ScreenRectangle scissorArea() { return null; }
        @Override public ScreenRectangle bounds() { return new ScreenRectangle(0,0,1,1); }
        @Override public void buildVertices(VertexConsumer ignored) {}
    }
}
