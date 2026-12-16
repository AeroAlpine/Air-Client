package pingplus.voicechat.client.gui.air;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import pingplus.voicechat.client.gui.glass.GlassStyle;
import pingplus.voicechat.client.gui.glass.MenuBackground;

/** Hosts native focusable dialog controls in the same design units as the workspace. */
public abstract class AirDialog extends Screen {
    private float scale = 1, offset;
    protected final AirCanvas canvas = new AirCanvas();

    protected AirDialog(Component title) { super(title); }
    protected abstract void initDialog();
    protected int preferredHeight() { return 412; }

    @Override protected final void init() {
        if (!AirUi.legacy()) {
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
            g.fillGradient(0,0,g.guiWidth(),g.guiHeight(),0x62030a13,0x99050914);
            g.nextStratum();
        }
        draw(g,mx,my,delta,true);
    }

    @Override public final void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float delta) {
        draw(g,mx,my,delta,false);
    }

    private void draw(GuiGraphicsExtractor g,int mx,int my,float delta,boolean background) {
        if (AirUi.legacy()) {
            if (background) backdrop(g,mx,my,delta);
            else content(g,mx,my,delta);
            return;
        }
        g.pose().pushMatrix();
        g.pose().translate(0,offset);
        canvas.begin(g,scale,1);
        try {
            int x = (int)(mx/scale), y = (int)((my-offset)/scale);
            if (background) backdrop(g,x,y,delta);
            else content(g,x,y,delta);
        } finally {
            canvas.end();
            g.pose().popMatrix();
        }
    }

    private MouseButtonEvent logical(MouseButtonEvent e) {
        return AirUi.legacy() ? e : new MouseButtonEvent(e.x()/scale,(e.y()-offset)/scale,e.buttonInfo());
    }

    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice) {
        return super.mouseClicked(logical(e),twice);
    }

    @Override public boolean mouseReleased(MouseButtonEvent e) {
        return super.mouseReleased(logical(e));
    }

    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy) {
        return super.mouseDragged(logical(e),dx/scale,dy/scale);
    }

    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical) {
        return super.mouseScrolled(x/scale,(y-offset)/scale,horizontal,vertical);
    }

    @Override public void mouseMoved(double x,double y) {
        super.mouseMoved(x/scale,(y-offset)/scale);
    }
}
