package pingplus.voicechat.client.gui.air;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

import static pingplus.voicechat.client.gui.air.AirCanvas.blend;

/** Paint only the surfaces. The client owns the live labels, focus, hit regions and shortcuts. */
public final class Impasto {
    public static final Identifier BRAND = Identifier.fromNamespaceAndPath("voicechat","textures/gui/impasto_wordmark.png");
    public static final Identifier BRUSH = Identifier.fromNamespaceAndPath("voicechat","textures/gui/impasto_strokes.png");
    public static final Identifier SURFACE = Identifier.fromNamespaceAndPath("voicechat","textures/gui/impasto_canvas.png");
    private Impasto() {}

    public static final int PAPER=0xfffaf7ee, INDIGO=0xff081437, SKY=0xffbfd6ff;
    public static final int WHITE=0, BLUE=1, NAVY=2, LILAC=3;

    public static void wordmark(GuiGraphicsExtractor g,int x,int y,int width,int tint) {
        // Align the baseline and cap height with the regular title, excluding the clear margins.
        g.blit(AirShapes.art(),BRAND,x,y+Math.round(width*.014f),0,93,width,Math.round(width*.222f),
                2172,482,2172,724,tint);
    }

    /** Each atlas band has its own bristle profile. Retain the dry tip on every size of control. */
    public static void stroke(GuiGraphicsExtractor g,int row,int x,int y,int w,int h,int tint) {
        if(w<=0 || h<=0 || (tint>>>24)==0) return;
        int pad=Math.max(1,Math.round(h*.09f));
        g.blit(AirShapes.art(),BRUSH,x,y-pad,22,18+row*256,w,h+2*pad,1492,229,1536,1024,tint);
    }

    public static void button(GuiGraphicsExtractor g,int x,int y,int w,int h,float hot,float alpha) {
        int base=blend(0xffafbce3,0xffffffff,hot);
        stroke(g,NAVY,x,y,w,h,AirCanvas.alpha(base,alpha));
        if (hot>.005f) stroke(g,BLUE,x,y,w,h,AirCanvas.alpha(0xffdfecff,alpha*hot*.86f));
    }

}
