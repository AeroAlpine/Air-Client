package pingplus.voicechat.client.gui;

import com.mojang.blaze3d.platform.cursor.CursorTypes;
import pingplus.voicechat.client.gui.DimensionLayout.Panel;
import pingplus.voicechat.client.gui.air.AirControls;
import pingplus.voicechat.client.gui.air.AirUi;

import java.util.Locale;
import static pingplus.voicechat.client.gui.air.AirCanvas.*;
import static pingplus.voicechat.client.gui.air.AirIcon.*;

/** The editor stays in screen space, even with every plane left in another room. */
final class DimensionEditor {
    private final DimensionLayout layout;
    private Panel selected,dragging;
    private boolean rotating;
    private float lastX,lastY;
    boolean open;

    DimensionEditor(DimensionLayout layout) {
        this.layout=layout;
        selected=layout.panels.size()==1?layout.panels.getFirst():layout.panel(DimensionLayout.Pane.PREVIEW);
    }
    void arrange(Panel panel) {
        if (!panel.enabled()) layout.reset(panel);
        selected=panel;
        if (!open) toggle();
    }
    void toggle() {
        open=!open;
        release();
        AirUi.flush();
    }
    Panel selected() { return open?selected:null; }
    void release() { dragging=null; }
    boolean press(float x,float y,int button,int height) {
        if (y>=height-73) return false;
        dragging=layout.hit(x,y);
        if (dragging!=null) {
            selected=dragging;
            rotating=button==1;
            lastX=x; lastY=y;
        }
        return true;
    }
    void drag(float x,float y) {
        if (dragging==null) return;
        float dx=x-lastX,dy=y-lastY;
        lastX=x; lastY=y;
        if (rotating) {
            var p=dragging.pose;
            p.yaw=Math.clamp(p.yaw+dx*.42f,-60,60);
            p.pitch=Math.clamp(p.pitch+dy*.42f,-50,50);
            layout.save(dragging);
        } else layout.move(dragging,dx,dy);
    }
    void wheel(float x,float y,double n,int height) {
        Panel hover=y<height-73?layout.hit(x,y):null;
        if (hover!=null) selected=hover;
        resize((float)n*.05f);
    }
    private void resize(float amount) {
        selected.pose.scale=Math.clamp(selected.pose.scale+amount,.25f,2);
        layout.save(selected);
    }
    void draw(AirControls ui) { draw(ui,null); }

    void draw(AirControls ui,SpatialPanel.Kind kind) {
        var c=ui.c;
        int x=ui.width/2-432,y=ui.height-73;
        if (dragging!=null || (ui.my<y && layout.hit(ui.mx,ui.my)!=null)) c.g.requestCursor(CursorTypes.RESIZE_ALL);
        c.g.nextStratum();
        c.surface(x,y,864,65,13);
        c.g.nextStratum();
        int left=x+10, row=y+8;
        if (kind!=null) {
            c.line(selected.label,left+6,y+20,153,LABEL,true,TEXT);
            ui.button("flat","Flat",WINDOW,left+167,y+8,78,23,TEXT,"Clear this placement and return to the flat layout",()->{
                layout.dock(selected);
                toggle();
            });
        } else for (Panel panel:layout.panels) {
            if (!panel.enabled()) continue;
            if (panel.pane.extra() && row==y+8) {
                row=y+36;
                left=x+10;
            }
            String id="select/"+panel.pane.name();
            if (panel==selected) c.box(left,row,78,23,6,FOCUS);
            ui.button(id,panel.pane.label,null,left,row,78,23,panel==selected?ICE:TEXT,"Select this panel",()->selected=panel);
            left+=82;
        }
        var p=selected.pose;
        boolean pinned=p.pinned(), world=layout.canPin();
        ui.button("anchor",pinned?"Follow":"Pin here",pinned?PINNED:WORLD,x+266,y+8,90,23,
                world?ICE:MUTED,!world?"Join a world to pin this panel":pinned?"Bring it back in front of you":
                        "Leave this panel at its current world position",()->{
                    if (pinned) layout.follow(selected);
                    else if (world) layout.pin(selected);
                });
        if (kind==SpatialPanel.Kind.HUD || kind==SpatialPanel.Kind.DIALOG)
            c.center(kind==SpatialPanel.Kind.HUD?"HUD widget":"While open",x+410,y+20,BODY,false,SECONDARY);
        else ui.button("keep",p.visible?"Stay on":"Menu only",EYE,x+362,y+8,96,23,p.visible?ICE:SECONDARY,
                "Stay on keeps this panel visible when you close settings. Reopen to interact.",()->{
                    p.visible=!p.visible;
                    layout.save(selected);
                });
        ui.button("shrink","",MINUS,x+472,y+8,22,23,TEXT,"Smaller",()->resize(-.05f));
        c.center(Math.round(p.scale*100)+"%",x+517,y+20,BODY,true,TEXT);
        ui.button("grow","",PLUS,x+540,y+8,22,23,TEXT,"Larger",()->resize(.05f));
        ui.button("near","Near",null,x+574,y+8,44,23,TEXT,"Move closer",()->layout.depth(selected,-.25f));
        ui.button("far","Far",null,x+624,y+8,40,23,TEXT,"Move away",()->layout.depth(selected,.25f));
        ui.button("recenter","Recall",UNDO,x+677,y+8,78,23,ICE,"Reset the selected panel and bring it back",()->{
            layout.reset(selected);
            if (kind==SpatialPanel.Kind.HUD) { selected.pose.visible=true; layout.save(selected); }
        });
        ui.button("done","Done",CHECK,x+768,y+8,86,23,ICE,"Save this placement",this::toggle);
        String status=p.pinned()?"World":"Follow";
        if (selected.projection==null) status+=" · Out of view";
        if (row==y+8)
            c.text("Drag to move    ·    Right-drag to tilt    ·    Scroll to resize    ·    Esc to finish",x+15,y+48,BODY,false,SECONDARY);
        else c.text("Drag to move   ·   Right-drag to tilt   ·   Scroll to resize",x+266,y+48,CAPTION,false,SECONDARY);
        c.right(String.format(Locale.ROOT,"%s    %.2f m    %d° / %d°",status,selected.distance,
                Math.round(p.yaw),Math.round(p.pitch)),x+848,y+48,BODY,true,ICE);
    }
}
