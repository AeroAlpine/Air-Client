package pingplus.voicechat.client.hud.editor;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import pingplus.voicechat.client.gui.SpatialPanel;
import pingplus.voicechat.client.gui.air.AirControls;

import static org.lwjgl.glfw.GLFW.*;
import static pingplus.voicechat.client.gui.air.AirCanvas.*;
import static pingplus.voicechat.client.gui.air.AirIcon.*;

/** A fixed picker can retrieve a pin behind the camera or a server-only widget while offline. */
final class HudWindows {
    private static final int PAGE=24;
    private final AirControls ui=new AirControls();
    private HudEditor.Entry entry;
    private SpatialPanel panel;
    private int page;
    private float scale;
    boolean open;

    void choose() {
        open=true;
        ui.invalidate();
    }

    void arrange(HudEditor.Entry e) {
        open=true;
        entry=e;
        panel=HudEditor.window(e);
        panel.arrange();
    }

    void close() {
        if (panel!=null) panel.finish();
        panel=null;
        entry=null;
        open=false;
    }

    void draw(GuiGraphicsExtractor g,int mx,int my,float dt) {
        if (panel!=null) {
            HudEditor.drawWindow(entry,panel,g,mx,my,dt,true,entry.visible().getAsBoolean());
            panel.toolbar(g,mx,my);
            return;
        }
        scale=Math.min(g.guiWidth()/900f,g.guiHeight()/500f);
        int w=(int)(g.guiWidth()/scale),h=(int)(g.guiHeight()/scale);
        int left=w/2-388,top=h/2-204;
        ui.begin((int)(mx/scale),(int)(my/scale),w,h,false);
        g.fill(0,0,g.guiWidth(),g.guiHeight(),0x80040a17);
        g.nextStratum();
        var c=ui.c;
        c.begin(g,scale,1);
        try {
            c.surface(left,top,776,408,14);
            g.nextStratum();
            c.icon(LAYERS,left+20,top+27,19,ICE);
            c.text("Spatial HUD",left+46,top+27,HEADING,true,TEXT);
            c.text("Select a widget to position it. Its visibility rules stay the same.",left+20,top+53,BODY,false,SECONDARY);
            ui.button("back","Back",UNDO,left+674,top+15,80,24,TEXT,"Return to HUD editor",this::close);
            int i=0;
            for (var widget:HudEditor.entries()) {
                int slot=i++-page*PAGE;
                if (slot<0 || slot>=PAGE) continue;
                int x=left+18+slot%3*248,y=top+74+slot/3*36;
                var window=HudEditor.window(widget);
                String id="place/"+widget.id();
                float hot=ui.heat(id,x,y,242,31);
                c.box(x,y,242,31,6,hot>0?FOCUS:FIELD);
                c.box(x+10,y+13,5,5,3,widget.visible().getAsBoolean()?GOOD:MUTED);
                c.line(widget.label(),x+23,y+16,146,BODY,true,TEXT);
                c.right(window.mode(),x+230,y+16,CAPTION,true,window.enabled()?ICE:SECONDARY);
                ui.hit(id,"Arrange "+widget.label(),x,y,242,31,()->arrange(widget));
            }
            c.text("Green dots mark active widgets. Select Flat in Arrange to restore your HUD layout.",left+20,top+382,BODY,false,SECONDARY);
            if (page>0) ui.button("prev","Previous",null,left+592,top+370,81,23,TEXT,"Previous page",()->page--);
            if (i>(page+1)*PAGE) ui.button("next","Next",NEXT,left+680,top+370,76,23,TEXT,"Next page",()->page++);
            ui.finish();
        } finally { c.end(); }
    }

    void click(MouseButtonEvent e) {
        if (panel==null) ui.click((int)(e.x()/scale),(int)(e.y()/scale),e.button());
        else {
            panel.click(e);
            if (!panel.arranging()) close();
        }
    }

    void drag(MouseButtonEvent e) { if (panel!=null) panel.drag(e); }
    void release() {
        ui.release();
        if (panel!=null) panel.release();
    }
    void scroll(double x,double y,double n) { if (panel!=null) panel.wheel(x,y,n); }
    void key(KeyEvent e) {
        if (e.key()==GLFW_KEY_ESCAPE) close();
        else if (panel==null && e.key()==GLFW_KEY_TAB) ui.tab(e.hasShiftDown()?-1:1);
        else if (panel==null && e.key()==GLFW_KEY_ENTER) ui.activate(0);
    }
}
