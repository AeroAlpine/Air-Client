package pingplus.voicechat.client.hud.editor;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.InputWithModifiers;
import pingplus.voicechat.client.gui.glass.GlassStyle;
import pingplus.voicechat.client.gui.air.AirUi;
import pingplus.voicechat.client.gui.air.AirShapes;
import pingplus.voicechat.client.gui.air.AirCanvas;
import pingplus.voicechat.client.gui.SpatialPanel;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import java.io.IOException;
import java.util.*;
import java.util.function.*;

/** Shared draw transforms and hit testing for every mod HUD widget. */
public final class HudEditor {
    @FunctionalInterface public interface Renderer { void draw(GuiGraphicsExtractor g, int mx, int my, float dt, boolean editing); }
    public record Entry(String id, String label, IntSupplier width, IntSupplier height, IntBinaryOperator defaultX,
                        IntBinaryOperator defaultY, BooleanSupplier visible, Renderer renderer, Supplier<List<Button>> controls,
                        boolean growDown) {
        public Entry(String id, String label, IntSupplier width, IntSupplier height, IntBinaryOperator defaultX,
                     IntBinaryOperator defaultY, BooleanSupplier visible, Renderer renderer, Supplier<List<Button>> controls) {
            this(id, label, width, height, defaultX, defaultY, visible, renderer, controls, false);
        }
    }
    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();
    private static final Map<Button, ControlProxy> PROXIES = new IdentityHashMap<>();
    private static final HudLayout LAYOUT = new HudLayout(FabricLoader.getInstance().getConfigDir().resolve("voicechat-hud-layout.properties"));
    private static String selected;
    private static boolean resizing, dirty;
    private static HudLayout.Bounds initial;
    private static double startX, startY;
    private static int screenWidth, screenHeight;
    private HudEditor() {}
    public static void register(Entry entry) { ENTRIES.put(entry.id(), entry); }
    static Collection<Entry> entries() { return ENTRIES.values(); }
    static SpatialPanel window(Entry e) {
        return SpatialPanel.get("hud."+e.id(),e.label(),SpatialPanel.Kind.HUD);
    }
    public static Map<String, HudLayout.Position> layoutSnapshot() { return LAYOUT.snapshot(); }
    public static void applyLayout(Map<String, HudLayout.Position> positions) {
        finish();
        LAYOUT.replace(positions);
        save();
    }
    public static void unregister(String id) {
        Entry e = ENTRIES.remove(id);
        if (e != null) e.controls().get().forEach(PROXIES::remove);
        if (id.equals(selected)) finish();
    }
    public static HudLayout.Bounds bounds(String id, int sw, int sh) {
        Entry e = ENTRIES.get(id);
        return LAYOUT.bounds(id, sw, sh, e.width().getAsInt(), e.height().getAsInt(), e.defaultX().applyAsInt(sw, sh), e.defaultY().applyAsInt(sw, sh), e.growDown());
    }
    private static boolean active() {
        var client = Minecraft.getInstance(); return client.player != null && !client.gui.hud.isHidden();
    }
    public static void render(GuiGraphicsExtractor g, int mx, int my, float dt, boolean editing) {
        if (!active()) return;
        screenWidth = g.guiWidth(); screenHeight = g.guiHeight();
        boolean designing = editing && !AirUi.legacy();
        Entry hovered = designing ? hit(mx,my) : null;
        if (designing) {
            AirShapes.grid(g,0,0,screenWidth,screenHeight,0x68101827);
            g.nextStratum();
        }
        for (Entry e : ENTRIES.values()) if (e.visible().getAsBoolean()) {
            var window=window(e);
            if (window!=null && window.enabled()) {
                drawWindow(e,window,g,mx,my,dt,editing,true);
                continue;
            }
            var b = bounds(e.id(), screenWidth, screenHeight);
            for (Button source : e.controls().get()) source.setFocused(proxy(source, b).isFocused());
            g.pose().pushMatrix();
            g.pose().translate((float)b.x(), (float)b.y()); g.pose().scale((float)b.scale());
            // scaled HUD text: use the font raster that is pixel-exact at this size
            GlassStyle.textScale((float)(Minecraft.getInstance().getWindow().getGuiScale() * b.scale()));
            try {
                e.renderer().draw(g, editing ? (int)b.localX(mx) : -100, editing ? (int)b.localY(my) : -100, dt, editing);
            } finally {
                GlassStyle.textScale(0);
            }
            g.pose().popMatrix();
            for (Button source : e.controls().get()) proxy(source, b);
            if (editing) {
                g.nextStratum();
                int x = (int)b.x(), y = (int)b.y(), r = (int)Math.ceil(b.right()), bottom = (int)Math.ceil(b.bottom());
                if (designing) {
                    boolean active = selected == null ? hovered == e : e.id().equals(selected);
                    int edge = active ? AirCanvas.ICE : 0x7daccbf4;
                    AirShapes.rim(g,x-2,y-2,r-x+4,bottom-y+4,6,edge);
                    AirShapes.rect(g,r-4,bottom-4,6,6,2,edge);
                    if (active) {
                        g.requestCursor(CursorTypes.RESIZE_ALL);
                        var label=GlassStyle.label(e.label()+"   "+Math.round(b.scale()*100)+"%");
                        var font=Minecraft.getInstance().font;
                        int w=font.width(label)+16;
                        int tx=Math.max(2,Math.min(x,screenWidth-w-2));
                        int ty=y>23 ? y-22 : Math.min(screenHeight-50,bottom+5);
                        AirShapes.rect(g,tx,ty,w,17,5,0xfa0b192c);
                        g.text(font,label,tx+8,ty+4,AirCanvas.ICE,false);
                    }
                    continue;
                }
                int color = e.id().equals(selected) || b.contains(mx, my) ? GlassStyle.STATUS : 0x889DCBBB;
                g.fill(x - 1, y - 1, r + 1, y, color); g.fill(x - 1, bottom, r + 1, bottom + 1, color);
                g.fill(x - 1, y, x, bottom, color); g.fill(r, y, r + 1, bottom, color);
                g.fill(r - 5, bottom - 5, r + 2, bottom + 2, color);
                if (b.contains(mx, my) || e.id().equals(selected)) {
                    String name = e.label() + "  " + Math.round(b.scale() * 100) + "%";
                    g.text(Minecraft.getInstance().font, GlassStyle.label(name), x, Math.max(0, y - 11), color, true);
                }
            }
        }
        if (editing && AirUi.legacy()) {
            var key = pingplus.voicechat.client.VoicechatClient.hudEditorKey();
            String closeKey = key == null ? "Esc" : key.getTranslatedKeyMessage().getString() + " / Esc";
            g.text(Minecraft.getInstance().font, GlassStyle.label(
                    "Drag to move  |  Corner / wheel to resize  |  Right-click to reset  |  " + closeKey + " to close"),
                    8, screenHeight - 28, GlassStyle.MUTED, true);
        }
    }
    static void drawWindow(Entry entry,SpatialPanel panel,GuiGraphicsExtractor g,int mx,int my,
                           float dt,boolean editing,boolean available) {
        int w=Math.max(1,entry.width().getAsInt()), h=Math.max(1,entry.height().getAsInt());
        if (!available) { w=Math.max(w,150); h=Math.max(h,42); }
        if (!panel.begin(g,w,h,!editing)) return;
        try {
            var pos=panel.local(mx,my);
            boolean interactive=editing && !panel.arranging();
            GlassStyle.textScale(Minecraft.getInstance().getWindow().getGuiScale()*panel.textScale());
            if (available) {
                entry.renderer().draw(g,interactive?(int)pos.x:-100,interactive?(int)pos.y:-100,dt,editing);
            } else {
                AirShapes.panel(g,0,0,w,h,7,AirCanvas.PANEL);
                g.text(Minecraft.getInstance().font,GlassStyle.label(entry.label()),7,7,AirCanvas.TEXT,false);
                g.text(Minecraft.getInstance().font,GlassStyle.label("Off or unavailable here"),7,23,AirCanvas.MUTED,false);
            }
            if (interactive) AirShapes.rim(g,-2,-2,w+4,h+4,5,panel.contains(mx,my)?AirCanvas.ICE:0x7daccbf4);
        } finally {
            GlassStyle.textScale(0);
            panel.end(g);
        }
    }

    public static List<Button> controls() {
        if (!active()) return List.of();
        var window = Minecraft.getInstance().getWindow();
        screenWidth = window.getGuiScaledWidth(); screenHeight = window.getGuiScaledHeight();
        List<Button> result = new ArrayList<>();
        for (Entry e : ENTRIES.values()) if (e.visible().getAsBoolean()) {
            var panel=window(e);
            if (panel!=null && panel.enabled()) continue;
            var b = bounds(e.id(), screenWidth, screenHeight);
            for (Button source : e.controls().get()) result.add(proxy(source, b));
        }
        return result;
    }
    private static ControlProxy proxy(Button source, HudLayout.Bounds b) {
        ControlProxy proxy = PROXIES.computeIfAbsent(source, ControlProxy::new);
        proxy.setX((int)Math.floor(b.x() + source.getX() * b.scale()));
        proxy.setY((int)Math.floor(b.y() + source.getY() * b.scale()));
        proxy.setWidth((int)Math.ceil(source.getWidth() * b.scale()));
        proxy.setHeight((int)Math.ceil(source.getHeight() * b.scale()));
        proxy.active = source.active; proxy.setMessage(source.getMessage());
        return proxy;
    }
    /** Native focus/narration use screen bounds; sources draw only in logical widget coordinates. */
    private static final class ControlProxy extends Button {
        private final Button source;
        ControlProxy(Button source) {
            super(0, 0, 1, 1, source.getMessage(), b -> {}, supplier -> supplier.get()); this.source = source;
        }
        @Override public void onPress(InputWithModifiers input) { if (source.active) source.onPress(input); }
        @Override protected void extractContents(GuiGraphicsExtractor g, int mx, int my, float dt) {}
    }
    static Entry hit(double mx, double my) {
        if (!active()) return null;
        var entries = new ArrayList<>(ENTRIES.values()); Collections.reverse(entries);
        for (Entry e : entries) if (e.visible().getAsBoolean()) {
            var panel=window(e);
            if (panel!=null && panel.enabled()) {
                if (panel.contains(mx,my)) return e;
                continue;
            }
            var b = bounds(e.id(), screenWidth, screenHeight);
            if (mx >= b.x() - 3 && mx <= b.right() + 4 && my >= b.y() - 3 && my <= b.bottom() + 4) return e;
        }
        return null;
    }
    public static boolean click(Screen screen, MouseButtonEvent event, boolean doubleClick) {
        screenWidth = screen.width; screenHeight = screen.height;
        Entry e = hit(event.x(), event.y());
        if (e == null) return false;
        var panel=window(e);
        if (panel!=null && (panel.enabled() || event.button()==2) && screen instanceof HudEditorScreen editor) {
            if (event.button()==0 && panel.enabled()) {
                var p=panel.local(event.x(),event.y());
                for (var button:e.controls().get()) if (button.isMouseOver(p.x,p.y)) {
                    button.mouseClicked(new MouseButtonEvent(p.x,p.y,event.buttonInfo()),doubleClick);
                    return true;
                }
            }
            editor.arrange(e);
            return true;
        }
        if (event.button() == 1) { LAYOUT.reset(e.id()); save(); return true; }
        if (event.button() != 0) return true;
        var b = bounds(e.id(), screenWidth, screenHeight);
        boolean corner = event.x() >= b.right() - 9 && event.y() >= b.bottom() - 9;
        if (!corner) {
            var local = new MouseButtonEvent(b.localX(event.x()), b.localY(event.y()), event.buttonInfo());
            for (Button control : e.controls().get()) if (control.isMouseOver(local.x(), local.y())) {
                Button nativeControl = proxy(control, b);
                if (nativeControl.mouseClicked(event, doubleClick)) screen.setFocused(nativeControl);
                return true; // Disabled controls must never accidentally start a drag.
            }
        }
        selected = e.id(); resizing = corner; initial = b; startX = event.x(); startY = event.y();
        return true;
    }
    public static boolean drag(double mx, double my) {
        if (selected == null) return false;
        Entry e = ENTRIES.get(selected);
        int w = e.width().getAsInt(), h = e.height().getAsInt();
        if (resizing) {
            // Project the pointer delta onto the size diagonal: smooth proportional scaling.
            double delta = ((mx - startX) * w + (my - startY) * h) /
                    (w * (double)w + h * (double)h);
            LAYOUT.place(selected, initial.x(), initial.y(), initial.scale() + delta, screenWidth, screenHeight, w, h, e.growDown());
        } else LAYOUT.place(selected, initial.x() + mx - startX, initial.y() + my - startY, initial.scale(), screenWidth, screenHeight, w, h, e.growDown());
        dirty = true; return true;
    }
    public static boolean scroll(double mx, double my, double amount) {
        Entry e = hit(mx, my); if (e == null || amount == 0) return false;
        var panel=window(e);
        if (panel!=null && panel.enabled()) return false;
        var b = bounds(e.id(), screenWidth, screenHeight);
        LAYOUT.place(e.id(), b.x(), b.y(), b.scale() + Math.signum(amount) * .1, screenWidth, screenHeight, e.width().getAsInt(), e.height().getAsInt(), e.growDown());
        save(); return true;
    }
    public static boolean finish() {
        boolean handled = selected != null; selected = null;
        if (dirty) { dirty = false; save(); }
        return handled;
    }
    private static void save() {
        try { LAYOUT.save(); } catch (IOException e) { pingplus.voicechat.client.VoicechatClient.LOG.warn("Could not save HUD layout", e); }
    }
}
