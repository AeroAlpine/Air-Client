package pingplus.voicechat.client.gui.air;

import com.mojang.blaze3d.platform.cursor.CursorTypes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import static pingplus.voicechat.client.gui.air.AirCanvas.*;

/** Hit regions are emitted alongside their paint, clipped in the same logical coordinates. */
public final class AirControls {
    public interface Drag { void move(int x,int y,boolean start); }
    public record Hit(String id,String hint,int x,int y,int w,int h,Runnable click,Runnable menu,
                      Drag drag,IntConsumer change,int plane) {
        public boolean contains(double mx,double my) { return mx>=x && mx<x+w && my>=y && my<y+h; }
        void activate(int mx,int my,boolean right) {
            if (right) { if (menu!=null) menu.run(); }
            else if (drag!=null) drag.move(mx,my,true);
            else if (click!=null) click.run();
        }
    }

    public final AirCanvas c = new AirCanvas();
    private final List<Hit> hits = new ArrayList<>();
    private final Map<String,Motion> motion = new HashMap<>();
    private final Motion.Clock clock = new Motion.Clock();
    private Hit pressed;
    private int top,bottom;
    private String hoverId="",focus="";
    private long hoverTime;
    public int mx,my,width,height,pointerX,pointerY;
    public double dt;
    public boolean blocked;
    // Independent planes can have overlapping local rectangles. Zero is the screen itself.
    public int plane,pointerPlane;
    public boolean projected() { return plane!=0; }

    public void begin(int mouseX,int mouseY,int w,int h,boolean modal) {
        dt=clock.frame();
        mx=pointerX=mouseX; my=pointerY=mouseY; width=w; height=h;
        hits.clear();
        blocked=modal;
        plane=pointerPlane=0;
        top=0; bottom=h;
    }

    public void startOverlay() {
        c.g.nextStratum();
        plane=pointerPlane=0;
        blocked=false;
        hits.clear();
    }

    public void clip(int x,int y,int w,int h) {
        top=y; bottom=y+h;
        // A framebuffer scissor cannot follow a tilted plane. Projected lists emit whole rows only.
        if (!projected()) c.g.enableScissor(x,y,x+w,bottom);
    }
    public void unclip() { top=0; bottom=height; if(!projected()) c.g.disableScissor(); }
    public boolean visible(int y,int h) { return y+h>top && y<bottom; }
    public boolean over(int x,int y,int w,int h) {
        return !blocked && plane==pointerPlane && mx>=x && mx<x+w && my>=Math.max(y,top) && my<Math.min(y+h,bottom);
    }

    public void hit(String id,String hint,int x,int y,int w,int h,Runnable click) {
        hit(id,hint,x,y,w,h,click,null,null,null);
    }

    public void hit(String id,String hint,int x,int y,int w,int h,Runnable click,Runnable menu,Drag drag,IntConsumer change) {
        if (blocked || !visible(y,h)) return;
        int start=Math.max(y,top), end=Math.min(y+h,bottom);
        hits.add(new Hit(id,hint,x,start,w,end-start,click,menu,drag,change,plane));
        if (focus.equals(id)) c.edge(x,start,w,end-start,5,ICE);
    }

    private Hit hitAt(int x,int y) {
        for(int i=hits.size()-1;i>=0;i--) {
            Hit hit=hits.get(i);
            if (hit.plane==pointerPlane && hit.contains(x,y)) return hit;
        }
        return null;
    }

    public boolean click(int x,int y,int button) {
        Hit hit=hitAt(x,y);
        focus="";
        if (hit==null) return false;
        if (button==0) pressed=hit;
        hit.activate(x,y,button!=0);
        return true;
    }
    public void drag(int x,int y) { if (pressed!=null && pressed.drag!=null) pressed.drag.move(x,y,false); }
    public void release() { pressed=null; }
    public void invalidate() { hits.clear(); pressed=null; focus=""; }
    public boolean focused() { return !focus.isEmpty(); }
    public String focus() {
        for (var hit:hits) if (hit.id.equals(focus))
            return hit.hint.isBlank() ? hit.id.replace('-',' ') : hit.hint;
        return "";
    }
    public void blur() { focus=""; }

    public void tab(int direction) {
        if (hits.isEmpty()) return;
        int index=direction>0 ? -1 : 0;
        for(int i=0;i<hits.size();i++) if(hits.get(i).id.equals(focus)) { index=i; break; }
        focus=hits.get(Math.floorMod(index+direction,hits.size())).id;
    }
    public boolean activate(int direction) {
        for (Hit hit:hits) if (hit.id.equals(focus)) {
            if (direction!=0 && hit.change!=null) hit.change.accept(direction);
            else if (hit.click!=null) hit.click.run();
            else if (hit.drag!=null && direction==0) hit.drag.move(hit.x+hit.w/2,hit.y+hit.h/2,true);
            return true;
        }
        return false;
    }

    public float animate(String key,float target,float initial,double speed) {
        Motion spring=motion.get(key);
        if (spring==null) {
            if (motion.size()>1200) motion.clear();
            motion.put(key,spring=new Motion(initial));
        }
        return spring.step(target,dt,speed);
    }
    public float heat(String key,int x,int y,int w,int h) {
        boolean down=pressed!=null && pressed.id.equals(key);
        float wanted=down?1:over(x,y,w,h)||(!blocked&&focus.equals(key))?.75f:0;
        return animate(key,wanted,0,34);
    }

    public void button(String id,String label,AirIcon icon,int x,int y,int w,int h,int color,String hint,Runnable click) {
        float hot=heat(id,x,y,w,h);
        if (AirUi.impasto()) Impasto.button(c.g,x-1,y,w+2,h,hot,c.opacity);
        else c.box(x,y,w,h,6,blend(AirStyle.theme(FIELD),AirStyle.theme(FOCUS),hot));
        int fg=blend(AirStyle.theme(color),TEXT,hot);
        int iconWidth=icon==null?0:17;
        float size=BODY;
        if (c.width(label,size,true)>w-iconWidth-7) size=CAPTION;
        String text=c.fit(label,w-iconWidth-6,size,true);
        int start=x+(w-c.width(text,size,true)-iconWidth)/2;
        if(icon!=null) c.icon(icon,text.isEmpty()?x+(w-12)/2:start,y+h/2,12,fg);
        c.text(text,start+iconWidth,y+h/2,size,true,fg);
        hit(id,hint,x,y,w,h,click);
    }

    public void field(String id,AirField field,int x,int cy,int w,String hint) {
        c.box(x,cy-12,w,24,6,FIELD);
        c.edge(x,cy-12,w,24,6,field.focused?ICE:LINE);
        field.draw(c,x+8,cy,w-16,hint,dt);
        hit(id,"",x,cy-12,w,24,()->field.selectAll(),null,(px,py,down)->field.point(c,px,!down),null);
    }

    public void finish() { finish(mx,my); }
    public void finish(int screenX,int screenY) {
        Hit hovered=hitAt(mx,my);
        String id=hovered==null ? "" : hovered.id;
        if (!id.equals(hoverId)) { hoverId=id; hoverTime=System.nanoTime(); }
        if (hovered==null) return;
        c.g.requestCursor(id.startsWith("field")?CursorTypes.IBEAM:
                hovered.change!=null?CursorTypes.RESIZE_EW:CursorTypes.POINTING_HAND);
        if (hovered.hint.isBlank() || pressed!=null || System.nanoTime()-hoverTime<530_000_000L) return;
        if (id.startsWith("nav") && !AirUi.spatial()) return;
        if (id.startsWith("section/")) return;
        int w=Math.min(244,c.width(hovered.hint,BODY,false)+22);
        var lines=c.wrap(hovered.hint,w-18,BODY);
        int limit=Math.max(1,(height-44)/14);
        if (lines.size()>limit) {
            lines=lines.subList(0,limit);
            lines.set(limit-1,c.fit(lines.getLast()+"…",w-18,BODY,false));
        }
        int h=lines.size()*14+13;
        int x=Math.clamp(screenX+10,5,width-w-5);
        int y=screenY+h+19>height ? Math.max(4,screenY-h-8):screenY+13;
        c.g.nextStratum();
        c.box(x,y,w,h,6,0xff192538);
        c.edge(x,y,w,h,6,0x4089d6ff);
        for (int i=0;i<lines.size();i++) c.text(lines.get(i),x+9,y+13+14*i,BODY,false,TEXT);
    }

    public static final class Scroll {
        private final Motion motion=new Motion(0);
        private int max;
        private double target;
        public void reset() { jump(0); }
        public void jump(int value) { target=value; motion.snap(value); }
        public void wheel(double amount) { target=Math.clamp(target-amount*34,0,max); }
        public int position() { return Math.round(motion.value()); }
        public int layout(int content,int viewport,double dt) {
            max=Math.max(0,content-viewport);
            target=Math.clamp(target,0,max);
            return Math.clamp(Math.round(motion.step(target,dt,28)),0,max);
        }
        public void bar(AirControls ui,String id,int x,int y,int h) {
            if(max<=0 || h<=17) return;
            int thumb=Math.max(17,h*h/(max+h));
            int travel=h-thumb;
            int top=y+Math.round(travel*Math.clamp(motion.value()/max,0,1));
            boolean hot=ui.over(x-4,y,10,h);
            ui.c.box(x,top,hot?3:2,thumb,1,hot?ICE:0x5495acc8);
            ui.hit(id,"",x-3,y,9,h,null,null,(mx,my,down)->jump(Math.clamp((my-y-thumb/2)*max/travel,0,max)),n->wheel(-n));
        }
    }
}
