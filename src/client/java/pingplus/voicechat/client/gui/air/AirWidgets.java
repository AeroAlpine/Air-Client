package pingplus.voicechat.client.gui.air;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import java.util.WeakHashMap;

import static pingplus.voicechat.client.gui.air.AirCanvas.*;

/** Native button skins and the compact HUD material. Never read legacy effect preferences. */
public final class AirWidgets {
    private record Hover(Motion.Clock clock, Motion heat) {}
    private static final WeakHashMap<AbstractWidget,Hover> HOVERS=new WeakHashMap<>();
    private AirWidgets() {}

    public static void button(GuiGraphicsExtractor g, AbstractWidget widget) {
        int x=widget.getX(), y=widget.getY(), w=widget.getWidth(), h=widget.getHeight();
        if (w<=0 || h<=0 || widget.getAlpha()<=0) return;
        var state=HOVERS.computeIfAbsent(widget,key->new Hover(new Motion.Clock(),new Motion(0)));
        float hot=state.heat.step(widget.active && widget.isHoveredOrFocused()?1:0,state.clock.frame(),30);
        float opacity=widget.getAlpha();
        if (AirUi.impasto()) {
            Impasto.button(g,x,y,w,h,hot,opacity*(widget.active?1:.56f));
            if (widget.isFocused()) Impasto.stroke(g,Impasto.WHITE,x+3,y+h-3,w-6,2,alpha(Impasto.SKY,opacity));
        } else if (AirUi.glass()) {
            AirShapes.button(g,x,y,w,h,5,hot,opacity*(widget.active?1:.6f),false);
        } else {
            int fill=widget.active?blend(0xff1a293e,0xff264664,hot):0xff131e2e;
            int edge=blend(0x41678eb3,0xd78cdcff,hot);
            AirShapes.rect(g,x,y,w,h,5,alpha(fill,opacity));
            AirShapes.rim(g,x,y,w,h,5,alpha(edge,opacity));
        }
    }

    public static void hud(GuiGraphicsExtractor g,int x,int y,int w,int h,float opacity,float light,boolean square,boolean outline) {
        // HUD backgrounds were authored at 88% base opacity. Preserve chat fade and key feedback.
        float a=Math.min(1,opacity/.88f);
        float pressed=Math.clamp((light-.12f)/.61f,0,1);
        float radius=square?0:Math.min(7,h*.24f);
        if (AirUi.impasto()) {
            if (h<=40) Impasto.button(g,x,y,w,h,pressed,a);
            else AirShapes.canvas(g,x,y,w,h,radius,alpha(0xff0a1532,a));
            if (outline) Impasto.stroke(g,Impasto.LILAC,x+1,y+h-2,w-2,2,alpha(Impasto.SKY,a));
        } else if (AirUi.glass()) {
            AirShapes.glass(g,x,y,w,h,radius*AirStyle.CORNER.factor(),
                    blend(AirStyle.tint(),AirStyle.accent(),pressed*.4f),a,AirStyle.HUD.get(),
                    outline?AirStyle.EDGE.factor():0,false);
        } else {
            AirShapes.rect(g,x,y,w,h,radius,alpha(blend(0xff101c30,0xff24597a,pressed),a));
            if (outline) AirShapes.rim(g,x,y,w,h,radius,alpha(blend(0xff42617f,ICE,pressed),a));
        }
    }

    /** Handle the common vanilla chrome without touching content sprites, payloads or input. */
    public static boolean sprite(GuiGraphicsExtractor g,String id,int x,int y,int w,int h,int tint) {
        float a=(tint>>>24)/255f;
        boolean paint=AirUi.impasto();
        switch (id) {
            case "widget/text_field","widget/text_field_highlighted" -> {
                boolean focus=id.endsWith("_highlighted");
                if (AirUi.glass()) AirShapes.button(g,x,y,w,h,4,focus?.3f:0,a,false);
                else AirShapes.rect(g,x,y,w,h,4,alpha(0xff0a1424,a));
                if (paint) Impasto.stroke(g,focus?Impasto.WHITE:Impasto.LILAC,x,y+h-3,w,3,alpha(Impasto.SKY,a));
                else if (!AirUi.glass() || focus) AirShapes.rim(g,x,y,w,h,4,alpha(focus?AirStyle.theme(ICE):0xff405674,a));
            }
            case "widget/checkbox","widget/checkbox_highlighted","widget/checkbox_selected","widget/checkbox_selected_highlighted" -> {
                boolean on=id.contains("_selected"), focus=id.endsWith("_highlighted");
                if (paint) Impasto.stroke(g,on?Impasto.WHITE:Impasto.NAVY,x,y,w,h,alpha(0xffffffff,a));
                else AirShapes.rect(g,x,y,w,h,4,alpha(on?AirStyle.theme(ICE):0xff14253a,a));
                if (focus || !on) AirShapes.rim(g,x,y,w,h,4,alpha(focus?TEXT:0xff47617b,a));
                if (on) AirIcon.CHECK.draw(g,x+1,y+1,Math.min(w,h)-2,alpha(INK,a));
            }
            case "widget/tab","widget/tab_selected","widget/tab_highlighted","widget/tab_selected_highlighted",
                    "widget/button","widget/button_disabled","widget/button_highlighted" -> {
                boolean selected=id.contains("_selected"), hot=id.endsWith("_highlighted");
                if (paint) Impasto.button(g,x,y,w,h,selected||hot?1:0,a);
                else if (AirUi.glass()) AirShapes.button(g,x,y,w,h,5,selected||hot?1:0,a,false);
                else AirShapes.rect(g,x,y,w,h,5,alpha(selected||hot?0xff254260:0xff152337,a));
                if (selected) progress(g,x+4,y+h-2,w-8,2,alpha(ICE,a));
            }
            case "widget/scroller_background" -> AirShapes.rect(g,x,y,w,h,3,alpha(0xff0a1424,a));
            case "widget/scroller" -> {
                if (paint) Impasto.stroke(g,Impasto.LILAC,x,y,w,h,alpha(0xffffffff,a));
                else AirShapes.rect(g,x,y,w,h,3,alpha(0xff6893b1,a));
            }
            case "tooltip/background","tooltip/frame" -> {
                // Vanilla atlas includes nine clear pixels all around each tooltip.
                if (w<=18 || h<=18) return false;
                if (id.endsWith("background")) AirShapes.rect(g,x+7,y+7,w-14,h-14,4,alpha(0xff101c30,a));
                else if (paint) Impasto.stroke(g,Impasto.LILAC,x+9,y+8,w-18,2,alpha(0xffffffff,a));
                else AirShapes.rim(g,x+7,y+7,w-14,h-14,4,alpha(0xff395575,a));
            }
            case "hud/hotbar","hud/hotbar_offhand_left","hud/hotbar_offhand_right" ->
                hud(g,x,y,w,h,a*.88f,0,false,true);
            case "hud/hotbar_selection" -> {
                if (paint) Impasto.stroke(g,Impasto.BLUE,x,y,w,h,alpha(0xffecf6ff,a));
                else {
                    AirShapes.rect(g,x+1,y+1,w-2,h-2,5,alpha(AirUi.glass()?AirStyle.theme(FOCUS):0xff1a3b54,a));
                    AirShapes.rim(g,x+1,y+1,w-2,h-2,5,alpha(AirStyle.theme(ICE),a));
                }
            }
            default -> { return false; }
        }
        return true;
    }

    public static void progress(GuiGraphicsExtractor g,float x,float y,float width,float height,int color) {
        if (width<=0 || height<=0) return;
        if (AirUi.impasto() && width>=3) {
            Impasto.stroke(g,Impasto.WHITE,Math.round(x),Math.round(y),Math.round(width),Math.max(1,Math.round(height)),color);
        } else AirShapes.rect(g,x,y,width,height,height*.5f,color);
    }
}
