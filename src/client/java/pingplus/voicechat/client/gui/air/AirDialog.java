package pingplus.voicechat.client.gui.air;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.joml.Vector2f;
import pingplus.voicechat.client.gui.SpatialPanel;
import pingplus.voicechat.client.gui.glass.GlassStyle;
import pingplus.voicechat.client.gui.glass.MenuBackground;

/** Hosts native focusable dialog controls in the same design units as the workspace. */
public abstract class AirDialog extends Screen {
    protected static final int WINDOW_WIDTH=690;
    private float scale = 1, offset, left;
    private SpatialPanel placement;
    protected final AirCanvas canvas = new AirCanvas();

    protected AirDialog(Component title) { super(title); }
    protected abstract void initDialog();
    protected int preferredHeight() { return 412; }
    protected boolean tracker() { return false; }

    protected final SpatialPanel window() {
        return SpatialPanel.get("window."+getClass().getSimpleName(),getTitle().getString(),
                tracker()?SpatialPanel.Kind.TRACKER:SpatialPanel.Kind.DIALOG);
    }

    private boolean projected() { return placement!=null && placement.enabled(); }
    private boolean arranging() { return placement!=null && placement.arranging(); }

    @Override protected final void init() {
        placement=window();
        if (placement!=null) {
            // A stable size keeps a tracker in exactly the same place after closing its controls.
            int w=minecraft.getWindow().getGuiScaledWidth(),h=minecraft.getWindow().getGuiScaledHeight();
            width=WINDOW_WIDTH;
            height=preferredHeight();
            scale=Math.min(w/704f,h/(height+68f));
            left=(w-width*scale)*.5f;
            offset=(h-height*scale)*.5f-16*scale;
        } else if (!AirUi.legacy()) {
            var window = minecraft.getWindow();
            int w = window.getGuiScaledWidth(), h = window.getGuiScaledHeight();
            scale = Math.min(GlassStyle.sharpScale(Math.min(w/690f,h/455f)),Math.min(w/624f,h/400f));
            width = (int)(w/scale);
            height = Math.min((int)(h/scale),preferredHeight());
            offset = (h-height*scale)*.5f;
        }
        initDialog();
    }

    public float scale() { return scale; }

    protected void styleField(EditBox field) {
        if (AirUi.legacy()) return;
        field.setBordered(false);
        field.setTextColor(AirCanvas.TEXT);
        field.setPosition(field.getX()+7,field.getY()+6);
        field.setSize(field.getWidth()-14,12);
    }

    protected void fieldFrame(EditBox field) {
        if (AirUi.legacy()) return;
        int x=field.getX()-7,y=field.getY()-6,w=field.getWidth()+14;
        canvas.box(x,y,w,20,5,AirCanvas.FIELD);
        canvas.edge(x,y,w,20,5,field.isFocused()?AirCanvas.ICE:0x49547695);
    }

    protected void surface(GuiGraphicsExtractor g,int x,int y,int w,int h,float alpha,float light) {
        if (AirUi.legacy()) GlassStyle.surface(g,x,y,w,h,alpha,light);
        else AirShapes.panel(g,x,y,w,h,12,AirCanvas.PANEL);
    }

    protected void backdrop(GuiGraphicsExtractor g,int mx,int my,float delta) {
        if (AirUi.legacy()) super.extractBackground(g,mx,my,delta);
    }

    protected void content(GuiGraphicsExtractor g,int mx,int my,float delta) {
        super.extractRenderState(g,mx,my,delta);
    }

    @Override public final void extractBackground(GuiGraphicsExtractor g,int mx,int my,float delta) {
        if (!AirUi.legacy()) {
            if (minecraft.level==null) MenuBackground.draw(g);
            AirStyle.shade(g,g.guiWidth(),g.guiHeight(),0x62030a13,0x99050914);
            g.nextStratum();
        }
        draw(g,mx,my,delta,true);
    }

    @Override public final void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float delta) {
        draw(g,mx,my,delta,false);
        if (placement!=null) placement.toolbar(g,mx,my);
    }

    private void draw(GuiGraphicsExtractor g,int mx,int my,float delta,boolean background) {
        if (AirUi.legacy()) {
            if (background) backdrop(g,mx,my,delta);
            else content(g,mx,my,delta);
            return;
        }
        boolean spatial=projected();
        if (spatial && !placement.begin(g,width,height,false)) return;
        if (!spatial) {
            g.pose().pushMatrix();
            g.pose().translate(left,offset);
        }
        canvas.begin(g,spatial?1:scale,1);
        try {
            var p=logical(mx,my);
            int x=arranging()?-10000:(int)p.x, y=arranging()?-10000:(int)p.y;
            if (background) backdrop(g,x,y,delta);
            else content(g,x,y,delta);
        } finally {
            canvas.end();
            if (spatial) placement.end(g);
            else g.pose().popMatrix();
        }
    }

    private Vector2f logical(double x,double y) {
        if (projected()) return placement.local(x,y);
        return new Vector2f((float)(x-left)/scale,(float)(y-offset)/scale);
    }

    private MouseButtonEvent logical(MouseButtonEvent e) {
        var p=logical(e.x(),e.y());
        return new MouseButtonEvent(p.x,p.y,e.buttonInfo());
    }

    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice) {
        if (placement!=null && placement.click(e)) return true;
        if (projected() && !placement.contains(e.x(),e.y())) return true;
        return super.mouseClicked(logical(e),twice);
    }

    @Override public boolean mouseReleased(MouseButtonEvent e) {
        if (placement!=null) placement.release();
        if (arranging()) return true;
        return super.mouseReleased(logical(e));
    }

    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy) {
        if (arranging()) { placement.drag(e); return true; }
        var p=logical(e.x()-dx,e.y()-dy);
        var current=logical(e);
        return super.mouseDragged(current,current.x()-p.x,current.y()-p.y);
    }

    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical) {
        if (arranging()) { placement.wheel(x,y,vertical); return true; }
        var p=logical(x,y);
        return super.mouseScrolled(p.x,p.y,horizontal,vertical);
    }

    @Override public void mouseMoved(double x,double y) {
        var p=logical(x,y);
        if (!arranging()) super.mouseMoved(p.x,p.y);
    }

    @Override public boolean keyPressed(KeyEvent e) {
        if (!arranging()) return super.keyPressed(e);
        if (e.key()==org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) placement.finish();
        return true;
    }

    @Override public boolean charTyped(net.minecraft.client.input.CharacterEvent e) {
        return arranging() || super.charTyped(e);
    }

    @Override public void removed() {
        if (placement!=null) placement.finish();
        super.removed();
    }
}
