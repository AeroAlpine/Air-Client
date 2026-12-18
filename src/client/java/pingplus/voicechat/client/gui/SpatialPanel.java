package pingplus.voicechat.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import org.joml.Vector2f;
import pingplus.voicechat.client.gui.air.AirControls;
import pingplus.voicechat.client.gui.air.AirIcon;
import pingplus.voicechat.client.gui.air.AirUi;

import java.util.HashMap;
import java.util.Map;

import static pingplus.voicechat.client.gui.air.AirCanvas.*;

/** A standalone dialog or registered HUD entry uses the same camera, hit test and editor
 * as the workspace. Its opt-in is independent of the Right Shift layout. */
public final class SpatialPanel {
    public enum Kind { HUD, DIALOG, TRACKER }
    private static final Map<String,SpatialPanel> WINDOWS=new HashMap<>();
    private static ClientLevel level;
    private static String scope;

    private final DimensionLayout layout;
    private final DimensionLayout.Panel panel;
    private final Kind kind;
    private final DimensionEditor editor;
    private AirControls controls;
    private float scale=1,units=1;
    private int width,height;

    public static void clear() {
        WINDOWS.clear();
        level=null;
    }

    public static SpatialPanel get(String id,String label,Kind kind) {
        var current=Minecraft.getInstance().level;
        if (AirUi.legacy() || current==null) return null;
        if (level!=current) {
            clear();
            level=current;
            scope=DimensionLayout.scope();
        }
        var result=WINDOWS.get(id);
        if (result==null) {
            result=new SpatialPanel(id,label,kind);
            WINDOWS.put(id,result);
        }
        return result;
    }

    private SpatialPanel(String id,String label,Kind kind) {
        this.kind=kind;
        panel=new DimensionLayout.Panel(id,label);
        layout=new DimensionLayout(scope,panel);
        editor=new DimensionEditor(layout);
    }

    public boolean enabled() { return panel.enabled() && layout.currentLevel() && !AirUi.legacy(); }
    public boolean staysOn() { return enabled() && panel.pose.visible; }
    public boolean arranging() { return editor.open; }
    public String mode() { return !enabled()?"Flat":panel.pose.pinned()?"Pinned":"Follow"; }

    public void arrange() {
        editor.arrange(panel);
        if (kind==Kind.HUD && !panel.pose.visible) {
            panel.pose.visible=true;
            layout.save(panel);
        }
    }

    public void finish() {
        if (editor.open) editor.toggle();
        controls=null;
        AirUi.flush();
    }

    private void viewport(GuiGraphicsExtractor g) {
        scale=Math.min(g.guiWidth()/1000f,g.guiHeight()/558f);
        width=(int)(g.guiWidth()/scale);
        height=(int)(g.guiHeight()/scale);
    }

    /** Push the same logical coordinates used in the flat renderer. Pair a true result with end. */
    public boolean begin(GuiGraphicsExtractor g,int w,int h,boolean passive) {
        if (!enabled() || w<=0 || h<=0) return false;
        viewport(g);
        units=kind==Kind.HUD?1.55f:1;
        panel.w=Math.round(w*units);
        panel.h=Math.round(h*units);
        layout.layout(width,height,1,0,0,passive,null);
        if (panel.projection==null) return false;
        panel.projection.begin(g,scale);
        g.pose().pushMatrix();
        g.pose().scale(scale);
        g.pose().translate(panel.x,panel.y);
        g.pose().scale(units);
        return true;
    }

    public void end(GuiGraphicsExtractor g) {
        g.pose().popMatrix();
        if (editor.open) {
            g.pose().pushMatrix();
            g.pose().scale(scale);
            pingplus.voicechat.client.gui.air.AirShapes.rim(g,panel.x-3,panel.y-3,panel.w+6,panel.h+6,10,ICE);
            g.pose().popMatrix();
        }
        pingplus.voicechat.client.gui.air.AirProjection.end(g);
    }

    public float textScale() { return scale*units; }

    public Vector2f local(double x,double y) {
        if (panel.projection==null) return new Vector2f(-10000,-10000);
        return panel.projection.toPanel((float)x/scale,(float)y/scale).sub(panel.x,panel.y).div(units);
    }

    public boolean contains(double x,double y) {
        return enabled() && panel.contains((float)x/scale,(float)y/scale);
    }

    /** Fixed controls remain accessible even when a pin is behind the camera. */
    public void toolbar(GuiGraphicsExtractor g,int mx,int my) {
        viewport(g);
        if (controls==null) controls=new AirControls();
        var ui=controls;
        ui.begin((int)(mx/scale),(int)(my/scale),width,height,false);
        g.nextStratum();
        ui.c.begin(g,scale,1);
        try {
            if (editor.open) editor.draw(ui,kind);
            else {
                int x=width/2-67,y=height-36;
                ui.c.surface(x,y,134,30,10);
                g.nextStratum();
                String label=!enabled()?"Spatial":panel.projection==null?"Recall / Arrange":"Arrange";
                ui.button("spatial",label,AirIcon.LAYOUT,x+5,y+4,124,22,ICE,
                        "Move, tilt, resize or pin this window",this::arrange);
            }
            ui.finish();
        } finally { ui.c.end(); }
    }

    public boolean click(MouseButtonEvent e) {
        if (controls==null) return false;
        float x=(float)e.x()/scale,y=(float)e.y()/scale;
        if (editor.open && editor.press(x,y,e.button(),height)) return true;
        return controls.click((int)x,(int)y,e.button()) || editor.open;
    }
    public void drag(MouseButtonEvent e) { editor.drag((float)e.x()/scale,(float)e.y()/scale); }
    public void wheel(double x,double y,double n) { editor.wheel((float)x/scale,(float)y/scale,n,height); }
    public void release() {
        if (controls!=null) controls.release();
        editor.release();
        AirUi.flush();
    }
}
