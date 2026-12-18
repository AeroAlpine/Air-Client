package pingplus.voicechat.client.gui;

import com.coflnet.flipper.trading.ScreenUtil;
import com.coflnet.profit.ProfitTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.PlayerSkinWidget;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import pingplus.voicechat.client.gui.DimensionLayout.Pane;
import pingplus.voicechat.client.gui.air.*;
import pingplus.voicechat.client.hud.SpotifyWidget;
import pingplus.voicechat.client.spotify.SpotifyClient;
import pingplus.voicechat.client.spotify.SpotifySettings;

import static pingplus.voicechat.client.gui.air.AirCanvas.*;
import static pingplus.voicechat.client.gui.air.AirIcon.*;

/** The right wing can double as a small live display during play. */
final class DimensionPreview {
    private final Minecraft mc=Minecraft.getInstance();
    private PlayerSkinWidget skin;
    private float rotation=18;
    private int grab;
    private static final String[] TABS={"Player","Map","Stats","Music"};
    private final DimensionMap map=new DimensionMap();
    private String tab=AirUi.preference("dimension.preview","Player");

    private void select(String name) {
        tab=name;
        AirUi.preferenceChanged("dimension.preview",name);
    }

    private static DimensionLayout.Panel window(DimensionLayout layout,String name) {
        return switch (name) {
            case "Map" -> layout.panel(Pane.MAP);
            case "Stats" -> layout.panel(Pane.STATS);
            case "Music" -> layout.panel(Pane.MUSIC);
            default -> null;
        };
    }

    void draw(AirControls ui,DimensionLayout layout,DimensionEditor editor,DimensionLayout.Panel p,float scale,int active) {
        var c=ui.c;
        int x=p.x,y=p.y,cx=p.cx();
        boolean extra=p.pane.extra();
        var target=window(layout,tab);
        String content=extra?p.pane.label:target!=null && target.enabled()?"Player":tab;
        c.icon(WING,x+16,y+22,19,ICE);
        c.text(p.pane.label,x+43,y+22,1.52f,true,TEXT);
        if (extra) {
            ui.button("dock/"+content,"",CLOSE,x+158,y+11,24,22,SECONDARY,
                    "Close this window and return it to Preview",()->{ layout.dock(p); select(content); });
        } else if (target!=null && !target.enabled()) {
            ui.button("detach","",WINDOW,x+158,y+11,24,22,ICE,
                    "Move "+content+" into its own window",()->{ select("Player"); editor.arrange(target); });
        }
        c.box(x+15,y+43,p.pane.w-30,.75f,0,LINE);
        switch (content) {
            case "Map" -> map.draw(ui,cx,y+53);
            case "Stats" -> stats(ui,x+16,y+55,p.pane.w-32);
            case "Music" -> music(ui,cx,y+60);
            default -> player(ui,cx,y+51,scale);
        }
        if (extra) return;
        c.center(mc.getFps()+" FPS   ·   "+active+" enabled",cx,y+267,BODY,false,SECONDARY);
        int tx=x+10;
        for (String name:TABS) {
            var panel=window(layout,name);
            boolean on=content.equals(name), open=panel!=null && panel.enabled();
            if (on) c.box(tx,y+292,42,25,6,FOCUS);
            if (open) c.edge(tx,y+292,42,25,6,ICE);
            ui.button("preview/"+name,name,null,tx,y+292,42,25,on?ICE:TEXT,
                    open?"Arrange the "+name+" window":"Show "+name,()->{
                        if (open) editor.arrange(panel);
                        else select(name);
                    });
            tx+=45;
        }
    }

    private void player(AirControls ui,int x,int y,float scale) {
        var c=ui.c;
        var g=c.g;
        // A shallow, luminous plinth below the feet.
        g.pose().pushMatrix();
        g.pose().translate(x,y+163);
        g.pose().scale(1,.21f);
        c.box(-60,-57,120,120,60,alpha(AirStyle.theme(ICE),.22f));
        c.edge(-60,-60,120,120,60,ICE);
        c.edge(-51,-51,102,102,51,alpha(AirStyle.theme(ICE),.64f));
        g.pose().popMatrix();
        g.nextStratum();
        int left=Math.round((x-86)*scale),top=Math.round(y*scale),right=Math.round((x+86)*scale),bottom=Math.round((y+173)*scale);
        if (mc.player==null) {
            if (skin==null) skin=new PlayerSkinWidget(1,1,mc.getEntityModels(),mc.getSkinManager().createLookup(mc.getGameProfile(),false));
            skin.setPosition(left,top);
            skin.setSize(right-left,bottom-top);
            skin.extractRenderState(g,-1,-1,0);
        } else {
            // Entity picture-in-picture takes GUI coordinates directly, ignoring the 2D pose stack.
            var renderer=mc.getEntityRenderDispatcher().getRenderer(mc.player);
            if (renderer.createRenderState(mc.player,1) instanceof LivingEntityRenderState state) {
                state.shadowPieces.clear();
                state.outlineColor=0;
                state.bodyRot=180+rotation;
                state.yRot=0;
                state.xRot=0;
                state.scale=1;
                var tilt=new Quaternionf().rotateX(.10f);
                g.entity(state,76*scale,new Vector3f(0,1,0),new Quaternionf().rotateZ((float)Math.PI).mul(tilt),
                        tilt,left,top,right,bottom);
            }
            ui.hit("avatar","Drag to turn your player",x-81,y,162,175,null,null,(mx,my,down)->{
                if (!down) rotation=(rotation+(mx-grab)*1.8f)%360;
                grab=mx;
            },n->rotation+=n*10);
        }
        c.center(c.fit(mc.getUser().getName(),162,1.32f,true),x,y+198,1.32f,true,TEXT);
    }

    private static String coins(long amount) {
        return (amount<0?"−":"+")+ScreenUtil.formatCoins(Math.abs((double)amount));
    }

    private void stats(AirControls ui,int x,int y,int w) {
        var c=ui.c;
        c.text("NET CASH FLOW",x,y+10,CAPTION,true,SECONDARY);
        long net=ProfitTracker.overallNet();
        c.line(coins(net),x,y+36,w,2.1f,true,net<0?DANGER:GOOD);
        row(c,x,y+63,w,"Bazaar",ProfitTracker.BAZAAR);
        row(c,x,y+88,w,"Auctions",ProfitTracker.AH);
        row(c,x,y+113,w,"Lowballing",ProfitTracker.LOWBALLING);
        c.text("Includes open investments",x,y+134,CAPTION,false,SECONDARY);
        graph(ui,x,y+148,w);
    }

    // Keep the last 16 seconds across the transition from gameplay to interactive settings.
    private static final int[] history=new int[32];
    private static int samples;
    private static long last;
    static void sample(int fps) {
        long time=System.nanoTime();
        if (time-last<500_000_000L) return;
        if (time-last>1_500_000_000L) samples=0;
        last=time;
        System.arraycopy(history,1,history,0,history.length-1);
        history[history.length-1]=fps;
        samples=Math.min(samples+1,history.length);
    }

    private void graph(AirControls ui,int x,int y,int w) {
        var c=ui.c;
        int first=history.length-samples, max=1;
        for (int i=first;i<history.length;i++) max=Math.max(max,history[i]);
        boolean inspect=ui.over(x,y,w,49) && samples>0;
        int selected=inspect?Math.max(first,(ui.mx-x)*history.length/w):history.length-1;
        c.text(history[selected]+" FPS",x,y+7,BODY,true,TEXT);
        float ago=(history.length-1-selected)*.5f;
        c.right(ago==0?"LIVE":ago+" s ago",x+w,y+7,CAPTION,true,ICE);
        c.box(x,y+18,w,31,5,FIELD);
        float step=(w-4f)/history.length;
        for (int i=first;i<history.length;i++) {
            float h=Math.max(1,history[i]*25f/max);
            c.box(x+2+i*step,y+46-h,step-1,h,1,i==selected?TEXT:alpha(AirStyle.theme(ICE),.75f));
        }
    }

    private static void row(AirCanvas c,int x,int y,int w,String label,String key) {
        long net=ProfitTracker.net(key);
        c.box(x,y-12,w,.7f,0,LINE);
        c.text(label,x,y,BODY,true,TEXT);
        c.right(c.fit(coins(net),w-71,BODY,true),x+w,y,BODY,true,net<0?DANGER:GOOD);
    }

    private void music(AirControls ui,int x,int y) {
        var c=ui.c;
        var service=SpotifyClient.INSTANCE;
        var state=service.state();
        var track=state.playback();
        if (mc.player==null || !SpotifySettings.enabled() || track==null) {
            c.icon(MEDIA,x-19,y+44,38,ICE);
            String message=mc.player==null?"Join a world to see playback":!SpotifySettings.enabled()?"Enable Spotify in HUD":state.message();
            int lineY=y+94;
            for (String s:c.wrap(message,158,BODY)) {
                c.center(s,x,lineY,BODY,false,TEXT);
                lineY+=15;
            }
            return;
        }
        if (!SpotifyWidget.INSTANCE.cover(c.g,x-42,y,84)) c.icon(MEDIA,x-17,y+42,34,ICE);
        c.center(c.fit(track.title(),166,LABEL,true),x,y+103,LABEL,true,TEXT);
        c.center(c.fit(track.artist(),166,BODY,false),x,y+121,BODY,false,SECONDARY);
        c.box(x-76,y+138,152,3,1.5f,FIELD);
        if (track.duration()>0) c.box(x-76,y+138,152f*track.position(System.nanoTime())/track.duration(),3,1.5f,ICE);
        ui.button("previous","Prev",null,x-78,y+157,48,25,track.previous()?TEXT:MUTED,"Previous track",()->{
            if (track.previous()) service.command("previous");
        });
        ui.button("play",track.playing()?"Pause":"Play",null,x-24,y+157,48,25,track.toggle()?ICE:MUTED,"Play or pause",()->{
            if (track.toggle()) service.command(track.playing()?"pause":"play");
        });
        ui.button("next","Next",null,x+30,y+157,48,25,track.next()?TEXT:MUTED,"Next track",()->{
            if (track.next()) service.command("next");
        });
    }
}
