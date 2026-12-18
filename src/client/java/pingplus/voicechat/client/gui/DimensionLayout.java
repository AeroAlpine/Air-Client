package pingplus.voicechat.client.gui;

import com.google.gson.Gson;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import pingplus.voicechat.client.gui.air.AirProjection;
import pingplus.voicechat.client.gui.air.AirStyle;
import pingplus.voicechat.client.gui.air.AirUi;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** A plane has a local design rectangle, an independent pose and an optional fixed world basis.
 * Keep world coordinates in doubles until after subtracting the camera, including on large maps. */
final class DimensionLayout {
    enum Pane {
        MODULES("Modules",224,350,-340,24), SETTINGS("Settings",396,398,0,0), PREVIEW("Preview",196,332,326,-24),
        MAP("Map",-150), STATS("Stats",0), MUSIC("Music",150);
        final String label;
        final int w,h,offset,angle;
        Pane(String label,int offset) { this(label,196,271,offset,0); }
        boolean extra() { return this==MAP || this==STATS || this==MUSIC; }
        Pane(String label,int w,int h,int offset,int angle) {
            this.label=label; this.w=w; this.h=h; this.offset=offset; this.angle=angle;
        }
    }

    private static final Gson JSON=new Gson();
    private static final float FOCAL=720;
    private static final Minecraft MC=Minecraft.getInstance();

    static String scope() {
        if (MC.level==null) return "";
        String world;
        if (MC.getSingleplayerServer()!=null)
            world="save:"+MC.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        else if (MC.getCurrentServer()!=null) world="server:"+MC.getCurrentServer().ip;
        else return "";
        String id=world+"|"+MC.level.dimension().identifier();
        return UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private record Point(double x,double y,double z) {
        Point(Vec3 v) { this(v.x,v.y,v.z); }
        Vec3 vec() { return new Vec3(x,y,z); }
        boolean valid() { return vec().lengthSqr()<1.e16; }
    }

    /** Local X/Y are screen-right and down. Depth is along the original sight line. */
    private record Anchor(Point center,Point right,Point down,Point forward) {
        boolean valid() {
            return center!=null && center.valid() && axis(right) && axis(down) && axis(forward);
        }
        private static boolean axis(Point p) {
            return p!=null && p.vec().lengthSqr()>1.e-10 && p.vec().lengthSqr()<.25;
        }
        Vec3 direction(Vector3f v) {
            return right.vec().scale(v.x).add(down.vec().scale(v.y)).add(forward.vec().scale(v.z));
        }
    }

    static final class Pose {
        float x,y,scale,yaw,pitch,depth;
        boolean visible,detached;
        private Anchor anchor;
        Pose(Pane pane) {
            if (pane==null) {
                y=-36; scale=1; depth=2.5f;
                return;
            }
            x=pane.offset; y=-23; scale=pane.extra()?.8f:1; yaw=pane.angle; depth=pane.extra()?2:2.5f;
        }
        boolean pinned() { return anchor!=null; }
        boolean valid() {
            return Math.abs(x)<10000 && Math.abs(y)<10000 && scale>=.25f && scale<=2
                    && Math.abs(yaw)<=60 && Math.abs(pitch)<=50 && depth>=.5f && depth<=12
                    && (anchor==null || anchor.valid());
        }
    }

    static final class Panel {
        final Pane pane;
        final String id,label;
        Pose pose;
        int x,y,w,h;
        float distance;
        AirProjection projection;
        Panel(Pane pane) {
            this.pane=pane;
            id=pane.name(); label=pane.label;
            w=pane.w; h=pane.h;
            pose=new Pose(pane);
        }
        // Standalone HUD entries and dialogs supply their own logical size at draw time.
        Panel(String id,String label) {
            this.id=id; this.label=label; pane=null;
            pose=new Pose(null);
        }
        int cx() { return x+w/2; }
        int cy() { return y+h/2; }
        boolean enabled() { return pane!=null && !pane.extra() || pose.detached; }
        boolean contains(float mx,float my) {
            if (projection==null) return false;
            var p=projection.toPanel(mx,my);
            return p.x>=x && p.y>=y && p.x<x+w && p.y<y+h;
        }
    }

    private final String scope;
    private final ClientLevel level=MC.level;
    final List<Panel> panels=new ArrayList<>();
    private final List<Panel> visible=new ArrayList<>();
    private int width,height;
    private final Camera camera;
    private final Matrix4f view=new Matrix4f();

    DimensionLayout(String scope) { this(scope,null); }

    DimensionLayout(String scope,Panel standalone) {
        this.scope=scope;
        camera=MC.gameRenderer.mainCamera();
        if (standalone!=null) panels.add(standalone);
        else for (Pane pane:Pane.values()) panels.add(new Panel(pane));
        for (var p:panels) {
            try {
                String saved=AirUi.preference(key(p),AirUi.preference(globalKey(p),""));
                Pose pose=JSON.fromJson(saved,Pose.class);
                if (pose!=null && pose.valid() && (!pose.pinned() || !scope.isEmpty())) p.pose=pose;
            } catch (RuntimeException ignored) { /* A damaged panel falls back independently. */ }
        }
    }

    boolean currentLevel() { return level==MC.level; }
    private String globalKey(Panel p) { return "dimension.follow."+p.id; }
    private String key(Panel p) { return scope.isEmpty()?globalKey(p):"dimension."+scope+"."+p.id; }
    void save(Panel panel) {
        var pose=panel.pose;
        if (!pose.valid()) return;
        if (pose.pinned()) AirUi.preferenceChanged(key(panel),JSON.toJson(pose));
        else {
            if (!scope.isEmpty()) AirUi.preferenceChanged(key(panel),null);
            AirUi.preferenceChanged(globalKey(panel),JSON.toJson(pose));
        }
    }
    Panel panel(Pane pane) { return panels.get(pane.ordinal()); }
    void reset(Panel p) {
        p.pose=new Pose(p.pane);
        p.pose.detached=p.pane==null || p.pane.extra();
        save(p);
    }
    void dock(Panel p) {
        p.pose=new Pose(p.pane);
        save(p);
    }
    boolean canPin() { return !scope.isEmpty() && MC.player!=null && camera.isInitialized(); }
    boolean persistent() {
        for (Panel p:panels) if (p.enabled() && p.pose.visible) return true;
        return false;
    }

    private float focal() {
        return (float)(height*.5/Math.tan(Math.toRadians(Math.clamp(camera.getFov(),1,175))*.5));
    }
    private Vec3 screenOffset(float x,float y,double depth) {
        double unit=-depth/focal();
        return new Vec3(camera.leftVector()).scale(x*unit).add(new Vec3(camera.upVector()).scale(y*unit));
    }
    private HitResult obstruction(Vec3 point) {
        return MC.level.clip(new ClipContext(camera.position(),point,ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,MC.player));
    }

    void pin(Panel panel) {
        if (!canPin()) return;
        Pose p=panel.pose;
        Vec3 forward=new Vec3(camera.forwardVector());
        Vec3 rel=forward.scale(p.depth).add(screenOffset(p.x,p.y,p.depth));
        // If a wall is closer than the chosen depth, mount just in front of it.
        var hit=obstruction(camera.position().add(rel));
        if (hit.getType()!=HitResult.Type.MISS) {
            double ratio=Math.clamp((camera.position().distanceTo(hit.getLocation())-.045)/rel.length(),.02,1);
            rel=rel.scale(ratio);
        }
        double d=rel.dot(forward);
        if (d<.15) return;
        p.anchor=new Anchor(new Point(camera.position().add(rel)),new Point(screenOffset(1,0,d)),
                new Point(screenOffset(0,1,d)),new Point(forward.scale(d/FOCAL)));
        p.visible=true;
        save(panel);
    }

    void follow(Panel panel) {
        panel.pose.anchor=null;
        save(panel);
    }

    void move(Panel panel,float dx,float dy) {
        var p=panel.pose;
        if (p.pinned()) {
            Anchor a=p.anchor;
            Vec3 center=a.center.vec().add(screenOffset(dx,dy,panel.distance));
            p.anchor=new Anchor(new Point(center),a.right,a.down,a.forward);
        } else {
            p.x+=dx; p.y+=dy;
            clamp(panel);
        }
        save(panel);
    }

    void depth(Panel panel,float step) {
        var p=panel.pose;
        if (p.pinned()) {
            var a=p.anchor;
            Vec3 rel=a.center.vec().subtract(camera.position());
            double next=Math.clamp(panel.distance+step,.4f,12);
            p.anchor=new Anchor(new Point(camera.position().add(rel.scale(next/Math.max(.05,panel.distance)))),a.right,a.down,a.forward);
        } else {
            float next=Math.clamp(p.depth+step,.5f,12);
            p.scale=Math.clamp(p.scale*p.depth/next,.25f,2);
            p.depth=next;
        }
        save(panel);
    }

    private void clamp(Panel panel) {
        var p=panel.pose;
        float x=width*.5f-Math.min(width*.4f,panel.w*p.scale*.5f+6);
        float y=height*.5f-Math.min(height*.38f,panel.h*p.scale*.5f+6);
        p.x=Math.clamp(p.x,-x,x);
        p.y=Math.clamp(p.y,-y,y-48);
    }

    /** Homogeneous design coordinates (pixel * W, pixel * W, W) from relative world vectors. */
    private Vector3f project(Vec3 rel,float w) {
        var clip=view.transform(new Vector4f(rel.toVector3f(),w));
        return new Vector3f((clip.x+clip.w)*width*.5f,(clip.w-clip.y)*height*.5f,clip.w);
    }
    private Vector3f followVector(Vector3f v) {
        return new Vector3f(v.x+width*.5f*v.z/FOCAL,v.y+height*.5f*v.z/FOCAL,v.z/FOCAL);
    }

    List<Panel> layout(int w,int h,float entrance,float parallaxX,float parallaxY,boolean hud,Panel selected) {
        width=w; height=h;
        visible.clear();
        if (canPin()) camera.getViewRotationProjectionMatrix(view);
        for (var panel:panels) {
            var pane=panel.pane;
            var p=panel.pose;
            panel.x=w/2+(pane==null?0:pane.offset)-panel.w/2;
            panel.y=h/2-23-panel.h/2;
            panel.projection=null;
            if (!panel.enabled() || hud && !p.visible) continue;
            float t=p.visible?1:entrance;
            float size=p.scale*(.83f+.17f*t);
            var rotation=new Matrix3f().rotationY((float)Math.toRadians(-p.yaw*(1.55f-.55f*t)))
                    .rotateX((float)Math.toRadians(p.pitch)).scale(size);
            Vector3f u=rotation.getColumn(0,new Vector3f()),v=rotation.getColumn(1,new Vector3f()),center;
            if (p.pinned()) {
                if (!canPin()) continue;
                var a=p.anchor;
                var rel=a.center.vec().subtract(camera.position());
                if (rel.lengthSqr()>Math.pow(AirStyle.RANGE.get(),2)) continue;
                center=project(rel,1);
                if (center.z<.15f) continue;
                panel.distance=center.z;
                u=project(a.direction(u),0);
                v=project(a.direction(v),0);
            } else {
                clamp(panel);
                panel.distance=p.depth;
                float px=parallaxX*(pane==Pane.SETTINGS?2:6);
                float py=parallaxY*(pane==Pane.SETTINGS?2:6);
                center=new Vector3f(w*.5f+p.x*(.84f+.16f*t)+px,h*.5f+p.y+py+12*(1-t),1);
                u=followVector(u);
                v=followVector(v);
            }
            // Reject back faces and any panel crossing the eye plane before inverting it.
            if (center.z<=Math.abs(u.z)*panel.w*.5f+Math.abs(v.z)*panel.h*.5f+.025f) continue;
            Vector3f origin=center.fma(-panel.cx(),u).fma(-panel.cy(),v);
            Matrix3f m=new Matrix3f(u,v,origin);
            if (!(m.determinant()>1e-6f) || !m.isFinite()) continue;
            var projection=new AirProjection(m);
            if (p.pinned()) {
                if (!projection.intersects(panel.x,panel.y,panel.w,panel.h,width,height)) continue;
                if (hud && obstruction(p.anchor.center.vec()).getType()!=HitResult.Type.MISS) continue;
            }
            panel.projection=projection;
            visible.add(panel);
        }
        visible.sort(Comparator.comparingDouble(p->p==selected ? 0 : -p.distance));
        return visible;
    }

    Panel hit(float x,float y) {
        for (int i=visible.size()-1;i>=0;i--) if (visible.get(i).contains(x,y)) return visible.get(i);
        return null;
    }
    Vector2f local(float x,float y,Panel pressed) {
        Panel panel=pressed!=null?pressed:hit(x,y);
        return panel==null || panel.projection==null ? new Vector2f(-10000,-10000) : panel.projection.toPanel(x,y);
    }
}
