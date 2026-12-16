package pingplus.voicechat.client.hud.editor;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import pingplus.voicechat.client.VoicechatClient;
import net.minecraft.client.gui.components.Button;
import pingplus.voicechat.client.gui.air.*;
import java.util.ArrayDeque;
import java.util.Map;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_Z;

/** Dedicated HUD layout screen; chat is no longer used as the editor. */
public final class HudEditorScreen extends Screen {
    private final AirCanvas c = new AirCanvas();
    private final ArrayDeque<Map<String,HudLayout.Position>> history = new ArrayDeque<>();
    private Map<String,HudLayout.Position> before;
    private Button undo, done;
    private int left, barWidth;
    private long wheelTime;

    public HudEditorScreen() {
        super(Component.literal("Edit HUD"));
    }

    @Override protected void init() {
        HudEditor.finish();
        HudEditor.controls().forEach(this::addWidget);
        if (!AirUi.legacy()) {
            barWidth=Math.min(450,width-12);
            left=(width-barWidth)/2;
            undo=addWidget(Button.builder(Component.literal("Undo"),b -> restore())
                    .bounds(left+barWidth-108,height-26,48,20).build());
            undo.active=!history.isEmpty();
            done=addWidget(Button.builder(Component.literal("Done"),b -> onClose())
                    .bounds(left+barWidth-55,height-26,49,20).build());
        }
    }

    @Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        HudEditor.render(graphics, mouseX, mouseY, delta, true);
        if (AirUi.legacy()) return;
        graphics.nextStratum();
        c.begin(graphics,1,1);
        try {
            c.surface(left,height-30,barWidth,28,8);
            c.icon(AirIcon.LAYOUT,left+9,height-16,13,AirCanvas.ICE);
            String hint=barWidth<396 ? "Drag · Scroll · Right-click reset" : "Drag to move   ·   Scroll to resize   ·   Right-click to reset";
            c.line(hint,left+28,height-16,barWidth-141,1,false,AirCanvas.TEXT);
        } finally { c.end(); }
        undo.extractRenderState(graphics,mouseX,mouseY,delta);
        done.extractRenderState(graphics,mouseX,mouseY,delta);
    }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (VoicechatClient.hudEditorKey() != null && VoicechatClient.hudEditorKey().matchesMouse(event)) {
            onClose();
            return true;
        }
        if (AirUi.legacy()) return HudEditor.click(this,event,doubleClick) || super.mouseClicked(event,doubleClick);
        if (event.y()>=height-30 && event.x()>=left && event.x()<left+barWidth)
            return super.mouseClicked(event,doubleClick);
        before=HudEditor.layoutSnapshot();
        wheelTime=0;
        if (HudEditor.click(this,event,doubleClick)) {
            if (event.button()!=0) remember();
            return true;
        }
        before=null;
        return super.mouseClicked(event,doubleClick);
    }

    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        return HudEditor.drag(event.x(), event.y()) || super.mouseDragged(event, dx, dy);
    }

    @Override public boolean mouseReleased(MouseButtonEvent event) {
        boolean handled=HudEditor.finish();
        if (!AirUi.legacy()) remember();
        return handled || super.mouseReleased(event);
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (AirUi.legacy()) return HudEditor.scroll(mouseX,mouseY,vertical) || super.mouseScrolled(mouseX,mouseY,horizontal,vertical);
        if (before!=null || mouseY>=height-30) return false;
        long now=System.nanoTime();
        if (now-wheelTime>350_000_000L) before=HudEditor.layoutSnapshot();
        if (!HudEditor.scroll(mouseX,mouseY,vertical)) { before=null; return false; }
        remember();
        wheelTime=now;
        return true;
    }

    private void remember() {
        if (before!=null && !before.equals(HudEditor.layoutSnapshot())) {
            if (history.size()>=30) history.removeFirst();
            history.addLast(before);
            undo.active=true;
        }
        before=null;
    }

    private void restore() {
        HudEditor.finish();
        remember();
        if (!history.isEmpty()) HudEditor.applyLayout(history.removeLast());
        undo.active=!history.isEmpty();
        wheelTime=0;
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (!AirUi.legacy() && event.key()==GLFW_KEY_Z && event.hasControlDownWithQuirk()) {
            restore();
            return true;
        }
        if (VoicechatClient.hudEditorKey() != null && VoicechatClient.hudEditorKey().matches(event)) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    /** Screen to go back to on close (the SkyBlock menu's Customize); null = back to the game. */
    private Screen parent;

    public HudEditorScreen withParent(Screen parent) {
        this.parent = parent;
        return this;
    }

    @Override public void removed() {
        HudEditor.finish();
        super.removed();
    }

    @Override public void onClose() {
        HudEditor.finish();
        HudEditor.controls().forEach(control -> control.setFocused(false));
        minecraft.gui.setScreen(parent);
    }

    @Override protected void updateNarrationState(NarrationElementOutput output) {
        super.updateNarrationState(output);
        output.add(NarratedElementType.HINT, Component.literal(
                "HUD editing. Drag a widget to move it. Drag its bottom right corner or scroll to resize. "
                + "Right click to reset. Press Escape to close."));
    }

    @Override public boolean isPauseScreen() { return false; }
}
