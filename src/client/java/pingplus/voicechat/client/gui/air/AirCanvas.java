package pingplus.voicechat.client.gui.air;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import pingplus.voicechat.client.gui.glass.GlassStyle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Design units are independent of vanilla GUI scale. Measurements and drawing use the same font strike. */
public final class AirCanvas {
    public static final int TEXT = 0xfff0f6ff, SECONDARY = 0xffb5c3d6, MUTED = 0xff8a9db7,
            ICE = 0xff82ddff, INK = 0xff092333, DANGER = 0xffff9e99, GOOD = 0xff86ead4,
            LINE = 0x19b1d5ff, FOCUS = 0x2971cdff, FIELD = 0x12d5e9ff, PANEL = 0xff0c1320;
    public static final float CAPTION = .94f, BODY = 1.12f, LABEL = 1.18f, HEADING = 1.7f;
    private static final int[] SIZES = {100,125,150,175,200,225,250,300,350,400,500,600};
    private static final Style[] STYLES = new Style[SIZES.length*2];
    static {
        for (int i=0; i<STYLES.length; i++) {
            String name = (i >= SIZES.length ? "air_bold" : "air") + SIZES[i%SIZES.length];
            STYLES[i] = Style.EMPTY.withFont(new FontDescription.Resource(Identifier.fromNamespaceAndPath("voicechat", name)));
        }
    }

    private record Run(Component label, int width) {}
    private final Map<String,Run>[] cache;
    private final Font font;
    private float physical;
    public float opacity = 1;
    public GuiGraphicsExtractor g;

    @SuppressWarnings("unchecked")
    public AirCanvas() {
        font = Minecraft.getInstance().font;
        cache = (Map<String,Run>[])new Map<?,?>[STYLES.length];
        for (int i=0;i<cache.length;i++) cache[i] = new HashMap<>();
    }

    public void begin(GuiGraphicsExtractor graphics, float scale, float alpha) {
        g = graphics;
        opacity = alpha;
        physical = scale * Minecraft.getInstance().getWindow().getGuiScale();
        g.pose().pushMatrix();
        g.pose().scale(scale);
    }

    public void end() {
        g.pose().popMatrix();
        g = null;
    }

    private int strike(float size, boolean bold) {
        return nearest(physical*size + (physical<=1.05f && size>=1.1f ? .025f : 0)) + (bold ? SIZES.length : 0);
    }

    public static Style style(float physical) { return STYLES[nearest(physical)]; }

    private static int nearest(float physical) {
        float wanted = physical*100;
        int i = 0;
        while (i+1 < SIZES.length && wanted > (SIZES[i]+SIZES[i+1])*.5f) i++;
        return i;
    }

    private Run run(String value, int strike) {
        var entries = cache[strike];
        var r = entries.get(value);
        if (r != null) return r;
        if (entries.size() >= 768) entries.clear();
        Component text = Component.literal(value);
        if (!Minecraft.getInstance().options.forceUnicodeFont().get()) text = text.copy().withStyle(STYLES[strike]);
        r = new Run(text,font.width(text));
        entries.put(value,r);
        return r;
    }

    private float scale(int strike, float size) {
        float snapped = SIZES[strike%SIZES.length]/(100*physical);
        return Math.abs(snapped-size) < size*.13f ? snapped : size;
    }

    public int width(String s, float size, boolean bold) {
        int i = strike(size,bold);
        return (int)Math.ceil(run(s,i).width * scale(i,size));
    }

    public String fit(String value, int max, float size, boolean bold) {
        if (max <= 0) return "";
        if (width(value,size,bold) <= max) return value;
        int lo=0, hi=value.codePointCount(0,value.length());
        while (lo < hi) {
            int mid=(lo+hi+1)/2;
            if (width(value.substring(0,value.offsetByCodePoints(0,mid))+"…",size,bold)<=max) lo=mid;
            else hi=mid-1;
        }
        return value.substring(0,value.offsetByCodePoints(0,lo)).stripTrailing()+"…";
    }

    public List<String> wrap(String value, int max, float size) {
        List<String> lines = new ArrayList<>();
        String line="";
        for (String word : value.split(" ")) {
            String test = line.isEmpty() ? word : line+" "+word;
            if (!line.isEmpty() && width(test,size,false)>max) {
                lines.add(fit(line,max,size,false));
                line = word;
            } else line = test;
        }
        if (!line.isBlank()) lines.add(fit(line,max,size,false));
        return lines;
    }

    /** y is the optical center of the line, snapped to a physical pixel. */
    public void text(String s, float x, float y, float size, boolean bold, int color) {
        if (s.isEmpty() || opacity <= .01f) return;
        int i = strike(size,bold);
        float k = scale(i,size);
        var pose = g.pose();
        pose.pushMatrix();
        pose.translate(Math.round(x*physical)/physical, Math.round((y-4.25f*k)*physical)/physical);
        pose.scale(k);
        if (AirUi.impasto()) color=switch(color) {
            case TEXT -> Impasto.PAPER;
            case SECONDARY -> 0xffd0dbf1;
            case MUTED -> 0xffa9bbdc;
            case ICE -> 0xffabcfff;
            default -> color;
        };
        g.text(font,run(s,i).label,0,0,fade(color),false);
        pose.popMatrix();
    }

    public void right(String s, int x, int cy, float size, boolean bold, int color) {
        text(s,x-width(s,size,bold),cy,size,bold,color);
    }

    public void center(String s, int x, int cy, float size, boolean bold, int color) {
        text(s,x-width(s,size,bold)*.5f,cy,size,bold,color);
    }

    public void line(String s, int x, int cy, int max, float size, boolean bold, int color) {
        text(fit(s,max,size,bold),x,cy,size,bold,color);
    }

    public static int alpha(int color,float opacity) {
        return (Math.round((color>>>24)*Math.clamp(opacity,0,1))<<24) | (color&0xffffff);
    }
    public int fade(int color) { return alpha(AirStyle.theme(color),opacity); }
    public void stroke(int row,int x,int y,int w,int h,int color) {
        Impasto.stroke(g,row,x,y,w,h,fade(color));
    }
    public void icon(AirIcon icon, int x, int cy, int size, int color) {
        icon.draw(g,x,cy-size/2,size,fade(color));
    }
    public void box(float x,float y,float w,float h,float r,int color) {
        if (AirUi.impasto() && h>=13 && (color==FIELD || color==FOCUS)) {
            stroke(color==FOCUS?Impasto.BLUE:Impasto.NAVY,Math.round(x),Math.round(y),Math.round(w),Math.round(h),0xffbdc8e5);
        } else AirShapes.rect(g,x,y,w,h,r,fade(color));
    }
    public void edge(float x,float y,float w,float h,float r,int color) {
        AirShapes.rim(g,x,y,w,h,r,fade(color));
    }
    public void surface(int x,int y,int w,int h,int radius) {
        AirShapes.panel(g,x,y,w,h,radius,fade(PANEL));
    }
    public void toggle(int x, int cy, float on, boolean hot) {
        if (AirUi.impasto()) {
            stroke(Impasto.WHITE,x-1,cy-7,25,14,blend(hot?0xff687994:0xff454f68,0xff88d0ff,on));
            int knob=x+6+Math.round(on*11);
            box(knob-4,cy-4,8,8,4,blend(TEXT,Impasto.INDIGO,on));
            return;
        }
        box(x,cy-6,23,12,6,blend(hot ? 0xff57677e : 0xff39455a,AirStyle.theme(ICE),on));
        box(x+2+11*on,cy-4,8,8,4,blend(TEXT,INK,on));
    }

    public static int blend(int a, int b, float t) {
        if (t <= 0) return a;
        if (t >= 1) return b;
        int result=0;
        for (int shift=0;shift<32;shift+=8) {
            int from=(a>>>shift)&255;
            result |= Math.round(from+(((b>>>shift)&255)-from)*t)<<shift;
        }
        return result;
    }

    public static float scaleFor(int w,int h) {
        int gui = Minecraft.getInstance().getWindow().getGuiScale();
        float k = Math.min(w/810f,h/502f);
        float snapped = GlassStyle.sharpScale(k);
        if (snapped * 662 > w || snapped * 416 > h) return Math.min(w/662f,h/416f);
        return Math.max(1f/gui,snapped);
    }
}
