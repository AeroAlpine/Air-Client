package pingplus.voicechat.client.gui.air;

import java.util.Locale;
import static pingplus.voicechat.client.gui.air.AirCanvas.*;

/** Validated, live design controls. Never change the Legacy effect settings. */
public enum AirStyle {
    OPACITY("Panel opacity", "Darken the glass without fading text or icons.", 15, 100, 15),
    CONTROL("Button opacity", "Title and Minecraft button backgrounds.", 15, 100, 20),
    HUD("HUD opacity", "Applies to enabled widget panels and the hotbar.", 0, 100, 31),
    BLUR("Frost blur", "Softens the view behind menu panels. Set to 0 to skip scene capture.", 0, 8, 8, ""),
    DIM("Background dim", "Darken the scene behind client settings and dialogs.", 0, 90, 22),
    CORNER("Corner radius", "Round the panel and button corners.", 0, 180, 110),
    EDGE("Rim light", "Brightness of the accent around each panel.", 0, 100, 69),
    SHADOW("Shadow", "Strength of panel shadows.", 0, 100, 46),
    RED("Tint red", "Red component of the glass.", 0, 255, 13, ""),
    GREEN("Tint green", "Green component of the glass.", 0, 255, 24, ""),
    BLUE("Tint blue", "Blue component of the glass.", 0, 255, 49, ""),
    ACCENT_R("Accent red", "Red component of selected controls.", 0, 255, 115, ""),
    ACCENT_G("Accent green", "Green component of selected controls.", 0, 255, 222, ""),
    ACCENT_B("Accent blue", "Blue component of selected controls.", 0, 255, 255, ""),
    SPEED("Animation speed", "Opening, scrolling and control animations. Reduce motion overrides this.", 40, 200, 100),
    PARALLAX("Parallax", "How far floating panels respond to pointer movement.", 0, 100, 35),
    RANGE("Pin range", "Hide world panels beyond this distance.", 4, 64, 24, " m");

    public final String label, hint, unit;
    public final int min, max;
    private final String key;
    private final int initial;
    private int value;

    AirStyle(String label,String hint,int min,int max,int initial) { this(label,hint,min,max,initial,"%"); }
    AirStyle(String label,String hint,int min,int max,int initial,String unit) {
        this.label=label;
        this.hint=hint;
        this.min=min;
        this.max=max;
        this.initial=initial;
        this.unit=unit;
        key="style."+name().toLowerCase(Locale.ROOT);
        try { value=Math.clamp(Integer.parseInt(AirUi.preference(key,""+initial)),min,max); }
        catch(NumberFormatException ignored) { value=initial; }
    }

    public int get() { return value; }
    public float factor() { return value*.01f; }
    public void set(double n) {
        value=Double.isFinite(n) ? Math.clamp(Math.round(n),min,max) : initial;
        AirUi.preferenceChanged(key,Integer.toString(value));
    }
    public static void reset() {
        for (var option:values()) option.set(option.initial);
        AirUi.flush();
    }
    public static int tint() { return 0xff000000 | RED.value<<16 | GREEN.value<<8 | BLUE.value; }
    public static int accent() { return 0xff000000 | ACCENT_R.value<<16 | ACCENT_G.value<<8 | ACCENT_B.value; }
    public static void color(boolean accent,int rgb) {
        (accent?ACCENT_R:RED).set(rgb>>16 & 255);
        (accent?ACCENT_G:GREEN).set(rgb>>8 & 255);
        (accent?ACCENT_B:BLUE).set(rgb & 255);
    }

    public static int theme(int color) {
        if (!AirUi.glass()) return color;
        return switch (color) {
            case ICE -> accent();
            case FOCUS -> alpha(accent(),.24f);
            case LINE -> 0x31cbe4ff;
            case FIELD -> 0x1de1efff;
            case SECONDARY -> 0xffd5e1f3;
            case MUTED -> 0xffb0c1dd;
            default -> color;
        };
    }

    public static void shade(net.minecraft.client.gui.GuiGraphicsExtractor g,int w,int h,int top,int bottom) {
        if (AirUi.glass()) {
            top=alpha(0xff030a19,DIM.factor()*.72f);
            bottom=alpha(0xff030a19,DIM.factor());
        }
        g.fillGradient(0,0,w,h,top,bottom);
    }
}
