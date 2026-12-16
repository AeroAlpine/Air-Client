package pingplus.voicechat.client.gui.air;

import com.mojang.blaze3d.platform.cursor.CursorTypes;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import pingplus.voicechat.client.gui.glass.MenuBackground;

import static org.lwjgl.glfw.GLFW.*;
import static pingplus.voicechat.client.gui.air.AirCanvas.*;

/** A live fullscreen preview, shared by title and in-world settings. */
public final class AirGallery extends Screen {
    private static final AirArtwork[] OPTIONS = AirArtwork.values();
    private static final int STEP = 75, TILE = 68, HEIGHT = 44;
    private static final int WIDTH = STEP * OPTIONS.length + 20;
    private final Screen parent;
    private final AirCanvas c = new AirCanvas();
    private final Motion.Clock clock = new Motion.Clock();
    private final Button[] buttons = new Button[OPTIONS.length];
    private final Motion[] hover = new Motion[OPTIONS.length];
    private Button done, style;
    private int x, y;
    private float scale;

    public AirGallery(Screen parent) {
        super(Component.literal("Background"));
        this.parent = parent;
    }

    @Override protected void init() {
        scale = scaleFor(width,height);
        x = ((int)(width/scale) - WIDTH)/2;
        y = (int)(height/scale) - 123;
        for (var option : OPTIONS) {
            int i = option.ordinal();
            hover[i] = new Motion(0);
            buttons[i] = button(option.label,x+15+i*STEP,y+43,TILE,HEIGHT,() -> AirUi.setBackground(option));
        }
        style = button("Impasto UI",x+WIDTH-190,y+10,104,23,AirUi::toggleImpasto);
        done = button("Done", x+WIDTH-78,y+10,63,23,this::onClose);
    }

    private Button button(String text,int x,int y,int w,int h,Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(text),button -> action.run())
                .bounds(Math.round(x*scale),Math.round(y*scale),Math.round(w*scale),Math.round(h*scale)).build());
    }

    @Override public void extractBackground(GuiGraphicsExtractor g,int mx,int my,float delta) {
        MenuBackground.draw(g);
        g.fillGradient(0,height/2,width,height,0x00020a16,0x96020a16);
        g.nextStratum();
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float delta) {
        double seconds = clock.frame();
        c.begin(g,scale,1);
        try {
            c.surface(x,y,WIDTH,102,14);
            g.nextStratum();
            c.icon(AirIcon.SUMMIT,x+16,y+21,15,ICE);
            c.text("Background",x+39,y+21,1.42f,true,TEXT);
            c.box(x+137,y+14,1,14,0,LINE);
            c.text(AirUi.background().label,x+151,y+21,LABEL,true,ICE);
            if (AirUi.failed()) c.right("Save failed",x+WIDTH-199,y+21,CAPTION,false,DANGER);
            boolean paint=AirUi.impasto();
            boolean overStyle=over(style,mx,my);
            int styleX=x+WIDTH-190;
            if (paint) Impasto.button(g,styleX,y+10,104,23,overStyle?1:0,1);
            else c.box(styleX,y+10,104,23,6,overStyle?FOCUS:FIELD);
            c.text("Impasto UI",styleX+7,y+21,BODY,true,paint?Impasto.PAPER:TEXT);
            c.toggle(styleX+74,y+21,paint?1:0,overStyle);
            if (style.isFocused()) c.edge(styleX,y+10,104,23,6,ICE);
            boolean hot = over(done,mx,my);
            if (paint) c.stroke(Impasto.WHITE,x+WIDTH-78,y+10,63,23,hot ? 0xffffffff : Impasto.SKY);
            else c.box(x+WIDTH-78,y+10,63,23,7,hot ? TEXT : ICE);
            c.center("Done",x+WIDTH-47,y+21,BODY,true,INK);
            for (var option : OPTIONS) {
                int i = option.ordinal(), left = x+15+i*STEP, top = y+43;
                boolean selected = AirUi.background()==option;
                boolean over = over(buttons[i],mx,my);
                float t = hover[i].step(over?1:0,seconds,30);
                c.box(left,top,TILE,HEIGHT,7,blend(selected ? 0x2858c3ff : FIELD,0x464e8aba,t));
                var a = option.image;
                g.blit(AirShapes.art(),a.id(),left+4,top+4,0f,0f,TILE-8,HEIGHT-8,
                        a.width(),a.height(),a.width(),a.height());
                c.edge(left,top,TILE,HEIGHT,7,selected ? ICE : blend(LINE,TEXT,t));
                if (selected) {
                    c.box(left+TILE-21,top+HEIGHT-21,14,14,7,ICE);
                    c.icon(AirIcon.CHECK,left+TILE-19,top+HEIGHT-14,10,INK);
                } else if (over) {
                    int size = c.width(option.label,BODY,true)+18;
                    int tx = Math.clamp(left+(TILE-size)/2,4,(int)(width/scale)-size-4);
                    c.box(tx,y-31,size,23,6,PANEL);
                    c.text(option.label,tx+9,y-20,BODY,true,TEXT);
                }
            }
        } finally { c.end(); }
    }

    private boolean over(Button button,int mx,int my) {
        boolean inside = button.isMouseOver(mx,my);
        if (inside) c.g.requestCursor(CursorTypes.POINTING_HAND);
        return inside || button.isFocused();
    }

    @Override public boolean keyPressed(KeyEvent key) {
        if (key.key()==GLFW_KEY_RIGHT || key.key()==GLFW_KEY_LEFT) {
            int direction = key.key()==GLFW_KEY_RIGHT ? 1 : -1;
            int index = Math.floorMod(AirUi.background().ordinal()+direction,OPTIONS.length);
            AirUi.setBackground(OPTIONS[index]);
            setFocused(buttons[index]);
            return true;
        }
        return super.keyPressed(key);
    }

    @Override public void removed() {
        // The texture manager loads these lazily. Only the chosen image is needed after preview.
        for (var option : OPTIONS) if (option!=AirUi.background())
            minecraft.getTextureManager().release(option.image.id());
        super.removed();
    }

    @Override public void onClose() { minecraft.gui.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
