package pingplus.voicechat.client.gui.air;

import com.mojang.blaze3d.platform.cursor.CursorTypes;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import pingplus.voicechat.client.gui.glass.MenuBackground;
import pingplus.voicechat.client.updater.ClientUpdater;

import java.util.ArrayList;
import java.util.List;

import static pingplus.voicechat.client.gui.air.AirCanvas.*;
import static pingplus.voicechat.client.gui.air.AirIcon.*;

/** Reflow the actual title buttons. Their callbacks, focus, localized labels and account restrictions stay native. */
public final class AirTitle {
    private enum Type { PRIMARY, PLAY_ROW, UTILITY, SHORTCUT, LINK, CREDIT }
    private record Item(Button source, AirIcon icon, Type type, int x, int y, int w, int h, Motion hover) {}
    private final AirCanvas c = new AirCanvas();
    private final Motion.Clock clock = new Motion.Clock();
    private final Motion intro = new Motion(0);
    private final List<Item> items = new ArrayList<>();
    private final List<AbstractWidget> others = new ArrayList<>();
    private final Component multiplayerReason;
    private Button realms;
    private final float scale;
    private final int w, h, x, top;
    private final String version = "Air " + ClientUpdater.get().version() + "   /   Minecraft " + net.minecraft.SharedConstants.getCurrentVersion().name();
    private final String player = Minecraft.getInstance().getUser().getName();
    private final boolean premium = com.coflnet.ahflipper.PriorityAccess.isLocalPriority();

    public AirTitle(TitleScreen screen, Button legacy, Button settings, Button update, Button background, Component multiplayerReason) {
        this.multiplayerReason=multiplayerReason;
        scale = scaleFor(screen.width,screen.height);
        w = (int)(screen.width/scale);
        h = (int)(screen.height/scale);
        x = Math.max(34,Math.min(w/11,135));
        top = h/2-127;
        int menu = 220;
        int main = top+75;
        place(legacy,WINDOW,Type.LINK,w-115,20,91,25);
        place(settings,SLIDERS,Type.UTILITY,x,main+123,menu,33);
        place(background,SUMMIT,Type.LINK,w-236,20,111,25);
        place(update,DOWNLOAD,Type.LINK,w-338,20,92,25);
        int shortcut = 0;
        for (var child : screen.children()) {
            if (!(child instanceof AbstractWidget widget) || child==legacy || child==settings || child==update || child==background) continue;
            if (!(widget instanceof Button button)) { others.add(widget); continue; }
            String key = button.getMessage().getContents() instanceof TranslatableContents t ? t.getKey() : "";
            if (button instanceof PlainTextButton) {
                place(button,null,Type.CREDIT,w-271,h-34,247,18);
            } else if (button instanceof SpriteIconButton) {
                var icon = button instanceof FriendsButton ? PEOPLE : shortcut <= 1 ? WORLD : ACCESS;
                place(button,icon,Type.SHORTCUT,x+shortcut++*32,main+166,26,26);
            } else switch (key) {
                case "menu.singleplayer", "menu.playdemo" -> place(button,CUBE,Type.PRIMARY,x,main,menu,35);
                case "menu.multiplayer", "menu.resetdemo" -> place(button,WORLD,Type.PLAY_ROW,x,main+41,menu,35);
                case "menu.online" -> {
                    realms=button;
                    place(button,GEM,Type.PLAY_ROW,x,main+82,menu,35);
                }
                case "menu.options" -> place(button,SLIDERS,Type.SHORTCUT,x+menu-58,main+166,26,26);
                case "menu.quit" -> place(button,POWER,Type.SHORTCUT,x+menu-26,main+166,26,26);
                default -> {
                    if ("TW".equals(button.getMessage().getString())) place(button,PLAY,Type.SHORTCUT,x+menu+7,main+4,26,26);
                    else others.add(button);
                }
            }
        }
    }

    private void place(Button source, AirIcon icon, Type type, int x, int y, int width, int height) {
        if (source == null) return;
        source.setPosition(Math.round(x*scale), Math.round(y*scale));
        source.setSize(Math.round(width*scale),Math.round(height*scale));
        if (type == Type.SHORTCUT) source.setTooltip(Tooltip.create(source.getMessage()));
        items.add(new Item(source,icon,type,x,y,width,height,new Motion(0)));
    }

    public void draw(GuiGraphicsExtractor g,int mx,int my,float dt) {
        MenuBackground.draw(g);
        // A soft print shadow keeps the white lettering legible even on the oil painting.
        g.pose().pushMatrix();
        g.pose().translate(0,g.guiHeight());
        g.pose().rotate((float)(-Math.PI/2));
        g.fillGradient(0,0,g.guiHeight(),(int)(g.guiWidth()*.64),0xb0030b19,0x00030b19);
        g.pose().popMatrix();
        g.fillGradient(0,0,g.guiWidth(),g.guiHeight(),0x0b020612,0x55040912);
        g.nextStratum();
        double seconds = clock.frame();
        float t = intro.step(1,seconds,21);
        c.begin(g,scale,t);
        try {
            boolean paint=AirUi.impasto();
            int suffix=55+c.width(player,BODY,true);
            String rank=premium?"Premium":"Standard";
            if (paint) c.stroke(Impasto.NAVY,15,19,suffix+c.width(rank,CAPTION,false)+1,26,0xffd4defc);
            c.icon(PLAYER,25,32,14,paint?Impasto.SKY:ICE);
            c.text(player,46,32,BODY,true,paint?Impasto.PAPER:TEXT);
            c.text(rank,suffix,32,CAPTION,false,paint?Impasto.SKY:SECONDARY);
            int y = top + Math.round((1-t)*9);
            AirIcon.wordmark(g,x,y,220,c.fade(0xffffffff));
            if (paint) c.stroke(Impasto.NAVY,14,h-34,c.width(version,CAPTION,false)+22,19,0xf5cddaff);
            c.text(version,24,h-25,CAPTION,false,paint?Impasto.SKY:SECONDARY);
            if (AirUi.failed()) c.text("Interface preference could not be saved",24,56,CAPTION,false,DANGER);
            for (Item item : items) drawItem(item,mx,my,seconds);
        } finally { c.end(); }
        for (var widget : others) widget.extractRenderState(g,mx,my,dt);
    }

    /** Anchor the existing notification sprites next to the relocated Realms button. */
    public void drawNotifications(GuiGraphicsExtractor g,com.mojang.realmsclient.gui.screens.RealmsNotificationsScreen screen,
                                  int mx,int my,float delta) {
        if (realms==null || !realms.active) return;
        g.pose().pushMatrix();
        try {
            g.pose().translate(realms.getRight()+75*scale,realms.getY()+realms.getHeight()*.5f);
            g.pose().scale(scale);
            g.pose().translate(-screen.width/2-97,-screen.height/4-106);
            screen.extractRenderState(g,mx,my,delta);
        } finally { g.pose().popMatrix(); }
    }

    private void painted(Item item,String label,float hot) {
        int x=item.x,y=item.y,w=item.w,h=item.h,cy=y+h/2;
        int fg=item.source.active?blend(Impasto.PAPER,0xffffffff,hot):0xff9aa7cf;
        int lift=Math.round(hot*3);
        switch (item.type) {
            case PRIMARY,PLAY_ROW,UTILITY -> {
                boolean primary=item.type==Type.PRIMARY;
                int row=primary?Impasto.WHITE:item.icon==WORLD?Impasto.BLUE:Impasto.NAVY;
                c.stroke(row,x-5,y-1,w+12+lift,h+2,primary?0xffffffff:0xffe6ecff);
                if (primary) fg=Impasto.INDIGO;
                if (hot>.01f) {
                    c.stroke(primary?Impasto.LILAC:Impasto.WHITE,x+9,y+h-4,w-20+lift,4,alpha(0xffffffff,hot));
                    if (!primary) c.stroke(Impasto.LILAC,x-5,y,w+12+lift,h,alpha(0xffffffff,.36f*hot));
                }
                c.icon(item.icon,x+13,cy,16,fg);
                c.line(label,x+40,cy,w-72,1.32f,true,fg);
                c.icon(primary?ARROW:NEXT,x+w-29+lift,cy,14,fg);
            }
            case LINK,SHORTCUT -> {
                boolean iconOnly=item.type==Type.SHORTCUT;
                Impasto.button(c.g,x-2,y,w+4,h,hot,c.opacity);
                if (item.source.isFocused()) c.stroke(Impasto.WHITE,x+2,y+h-3,w-4,2,Impasto.PAPER);
                c.icon(item.icon,x+(iconOnly?6:10),cy,iconOnly?14:12,fg);
                if (!iconOnly) c.line(label,x+29,cy,w-34,BODY,true,fg);
            }
            case CREDIT -> {
                String text=c.fit(label,w-12,CAPTION,false);
                int span=c.width(text,CAPTION,false)+20;
                c.stroke(Impasto.NAVY,x+w-span+5,y,span,h+1,0xfccfdeff);
                c.right(text,x+w-6,cy,CAPTION,false,blend(Impasto.SKY,Impasto.PAPER,hot));
            }
        }
    }

    private void drawItem(Item item,int mx,int my,double seconds) {
        var b = item.source;
        if (!b.visible) return;
        boolean over = mx>=b.getX() && mx<b.getRight() && my>=b.getY() && my<b.getBottom();
        float hot=item.hover.step(b.active && (over || b.isFocused()) ? 1 : 0,seconds,32);
        if (over) {
            c.g.requestCursor(b.active ? CursorTypes.POINTING_HAND : CursorTypes.NOT_ALLOWED);
            if (!b.active && multiplayerReason!=null && item.type==Type.PLAY_ROW)
                c.g.setTooltipForNextFrame(multiplayerReason,mx,my);
            else if (item.icon==DOWNLOAD)
                c.g.setTooltipForNextFrame(Component.literal(ClientUpdater.get().snapshot().message()),mx,my);
            else if (item.type==Type.SHORTCUT || !b.active) c.g.setTooltipForNextFrame(b.getMessage(),mx,my);
        }
        int x=item.x, y=item.y, w=item.w, h=item.h, cy=y+h/2;
        String label = b.getMessage().getString();
        if (AirUi.impasto()) {
            painted(item,label,hot);
            return;
        }
        int fg = !b.active ? MUTED : blend(TEXT,AirStyle.theme(ICE),hot);
        boolean glass=AirUi.glass();
        switch (item.type) {
            case PRIMARY, PLAY_ROW, UTILITY -> {
                boolean primary=item.type==Type.PRIMARY;
                if (glass) {
                    AirShapes.button(c.g,x,y,w,h,9,primary?.58f+.42f*hot:hot,c.opacity,true);
                } else if (primary) {
                    c.box(x,y,w,h,9,blend(ICE,0xffcbf3ff,hot));
                    fg=INK;
                } else {
                    c.box(x,y,w,h,9,blend(0xff112135,0xff203b55,hot));
                    c.edge(x,y,w,h,9,blend(0x35d7ecff,0x8e94dfff,hot));
                }
                c.icon(item.icon,x+13,cy,16,fg);
                c.line(label,x+40,cy,w-72,1.28f,true,fg);
                c.icon(primary?ARROW:NEXT,x+w-29+Math.round(hot*3),cy,14,primary&&!glass?INK:fg);
            }
            case LINK -> {
                if (glass) AirShapes.button(c.g,x,y,w,h,7,hot,c.opacity,true);
                else {
                    c.box(x,y,w,h,7,blend(0xff101c30,0xff22384f,hot));
                    c.edge(x,y,w,h,7,0x36c8ebff);
                }
                c.icon(item.icon,x+10,cy,12,fg);
                c.line(label,x+29,cy,w-34,BODY,false,fg);
            }
            case SHORTCUT -> {
                if (glass) AirShapes.button(c.g,x,y,w,h,7,hot,c.opacity,true);
                else c.box(x,y,w,h,7,blend(0xff112135,0xff27435b,hot));
                c.icon(item.icon,x+6,cy,14,fg);
                if (b.isFocused()) c.edge(x,y,w,h,7,ICE);
            }
            case CREDIT -> c.right(c.fit(label,w,CAPTION,false),x+w,cy,CAPTION,false,blend(SECONDARY,ICE,hot));
        }
    }
}
