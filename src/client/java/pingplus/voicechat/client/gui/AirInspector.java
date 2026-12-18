package pingplus.voicechat.client.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import net.minecraft.util.Mth;
import pingplus.voicechat.client.gui.AirCatalog.Item;
import pingplus.voicechat.client.gui.SkyblockModules.*;
import pingplus.voicechat.client.gui.air.*;
import pingplus.voicechat.client.hud.CustomCrosshairHud;
import static pingplus.voicechat.client.gui.air.AirCanvas.*;
import static pingplus.voicechat.client.gui.air.AirIcon.*;

/** The inspector measures on selection or resize. Only visible rows read live values. */
final class AirInspector {
    private final AirControls ui;
    private final AirCanvas c;
    private final AirActions actions;
    private final AirOverlay overlay;
    private final AirControls.Scroll scroll=new AirControls.Scroll();
    private final Motion entrance=new Motion(0);
    private Item item;
    private Setting jump;
    private final List<Block> blocks=new ArrayList<>();
    private List<String> summary=List.of();
    private int measuredWidth=-1;

    private record Row(String id, Setting setting, Slider pair, List<String> lines, int offset, int height) {}
    private static final class Block {
        final String title;
        final List<Row> rows=new ArrayList<>();
        final Motion reveal=new Motion(1);
        boolean expanded=true;
        int full,shown;
        Block(String title) { this.title=title; }
    }

    AirInspector(AirControls ui,AirActions actions,AirOverlay overlay) {
        this.ui=ui; c=ui.c; this.actions=actions; this.overlay=overlay;
    }

    static String format(double n) {
        if(Math.abs(Math.rint(n)-n)<.00001) return Long.toString(Math.round(n));
        return java.math.BigDecimal.valueOf(n).setScale(4,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    void select(Item next,Setting target) {
        if(next!=item) {
            item=next;
            actions.select(next);
            entrance.snap(0);
            measuredWidth=-1;
            scroll.reset();
        }
        jump=target;
        if(target!=null) measuredWidth=-1;
    }
    void invalidate() { measuredWidth=-1; }
    void wheel(double n) { scroll.wheel(n); }

    private boolean appearance() { return item.id().equals("appearance"); }
    private boolean preview() { return item.id().equals("crosshair"); }
    private boolean color(Block b) {
        return preview() && b.title.equals("Color") || item.id().equals("design") &&
                (b.title.equals("Panel tint") || b.title.equals("Accent"));
    }
    private void measure(int w) {
        measuredWidth=w;
        blocks.clear();
        summary=c.wrap(item.description(),w,BODY);
        int n=0;
        for(var group:item.groups()) {
            var block=new Block(group.title());
            block.full=color(block)?48:0;
            var settings=group.settings();
            for(int i=0;i<settings.size();i++) {
                Setting s=settings.get(i);
                Slider pair=null;
                if(s instanceof Slider && s.name().equals("Min CPS") && i+1<settings.size()
                        && settings.get(i+1) instanceof Slider hi && hi.name().equals("Max CPS")) { pair=hi; i++; }
                var lines=item.worldOnly()?c.wrap(s.description(),w-8,CAPTION):List.<String>of();
                int height=lines.isEmpty()?30:29+12*lines.size();
                if (s instanceof Picker p && !p.selected().get().isEmpty()) height+=14;
                block.rows.add(new Row(item.id()+"/"+n++,s,pair,lines,block.full,height));
                block.full+=height;
            }
            blocks.add(block);
        }
    }

    void draw(int x,int y,int w,int h) {
        if (item==null) {
            c.icon(SEARCH,x+w/2-12,y+h/2-22,24,MUTED);
            c.center("No module selected",x+w/2,y+h/2+6,LABEL,true,TEXT);
            c.center("Choose a category or change your search.",x+w/2,y+h/2+24,BODY,false,MUTED);
            return;
        }
        int inner=w-40, left=x+19, right=left+inner;
        if(measuredWidth!=inner) measure(inner);
        float entering=entrance.step(1,ui.dt,30);
        int cy=y+23;
        c.icon(item.icon(),left,cy,19,ICE);
        c.line(item.name(),left+27,cy,inner-99,HEADING,true,TEXT);
        boolean pinned=AirUi.favorite(item.id());
        int star=right-(item.switchable()?57:19);
        boolean hovering=ui.over(star-5,cy-11,23,22);
        c.icon(pinned?PINNED:STAR,star,cy,14,pinned||hovering?ICE:MUTED);
        ui.hit("pin",pinned?"Remove from favorites":"Add to favorites",star-5,cy-11,23,22,()->AirUi.pin(item.id()));
        if(item.switchable()) {
            boolean on=item.on();
            c.toggle(right-24,cy,ui.animate("state/"+item.id(),on?1:0,on?1:0,32),ui.over(right-30,cy-12,32,24));
            ui.hit("toggle",on?"Disable "+item.name():"Enable "+item.name(),right-30,cy-12,32,24,()->actions.flip(item));
        }
        int first=y+43;
        for(var line:summary) { c.text(line,left,first,BODY,false,SECONDARY); first+=14; }
        first+=4;
        c.box(left,first,inner,.65f,0,LINE);
        int top=first+4, available=y+h-top-5;
        int total=preview()?94:appearance()?121:0;
        for(var block:blocks) {
            block.shown=Math.round(block.full*block.reveal.step(block.expanded?1:0,ui.dt,34));
            total+=25;
            if(jump!=null) for(var row:block.rows) if(row.setting==jump || row.pair==jump) {
                scroll.jump(Math.max(0,total+row.offset-29)); jump=null;
            }
            total+=block.shown;
        }
        int cursor=top-scroll.layout(total+12,available,ui.dt)+Math.round((1-entering)*8);
        ui.clip(x+7,top,w-14,available);
        if(preview()) {
            if(ui.visible(cursor,94) && (!ui.projected() || cursor+7>=top && cursor+90<=top+available)) {
                if (AirUi.impasto()) {
                    AirShapes.canvas(c.g,left,cursor+7,inner,83,7,c.fade(0xff11214a));
                    AirShapes.grid(c.g,left,cursor+7,inner,83,c.fade(0x910e2044));
                    c.stroke(Impasto.LILAC,left+3,cursor+88,inner-6,2,0x9489baff);
                } else AirShapes.grid(c.g,left,cursor+7,inner,83,c.fade(0xff101f31));
                c.text("LIVE PREVIEW",left+10,cursor+19,CAPTION,true,MUTED);
                if (!ui.projected()) c.g.enableScissor(left,cursor+7,right,cursor+90);
                CustomCrosshairHud.INSTANCE.render(c.g,left+inner/2,cursor+49,
                        AirUi.reduced()?1:(System.nanoTime()%1_500_000_000L)/1_500_000_000f);
                if (!ui.projected()) c.g.disableScissor();
            }
            cursor+=94;
        }
        if (appearance()) {
            if (ui.visible(cursor,121) && (!ui.projected() || cursor+5>=top && cursor+121<=top+available)) {
                var art=AirUi.background();
                var a=art.image;
                int pw=Math.min(inner,202), ph=Math.round(pw*a.height()/(float)a.width());
                c.g.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED,a.id(),
                        left,cursor+5,0f,0f,pw,ph,a.width(),a.height(),a.width(),a.height(),c.fade(0xffffffff));
                ui.hit("wallpaper",art.label,left,cursor+5,pw,ph,()->{
                    var gui=net.minecraft.client.Minecraft.getInstance().gui;
                    gui.setScreen(new AirGallery(gui.screen()));
                });
                if (inner>pw+78) {
                    c.text("CURRENT",left+pw+15,cursor+42,CAPTION,true,MUTED);
                    c.line(art.label,left+pw+15,cursor+62,inner-pw-15,LABEL,true,TEXT);
                }
            }
            cursor+=121;
        }
        if(blocks.isEmpty()) {
            c.icon(item.icon(),x+w/2-15,cursor+62,30,item.on()?ICE:MUTED);
            c.center(item.on()?"Enabled":"Disabled",x+w/2,cursor+93,1.45f,true,TEXT);
            ui.button("switch",item.on()?"Disable":"Enable",POWER,x+w/2-53,cursor+111,106,26,ICE,item.description(),()->actions.flip(item));
        }
        for(var b:blocks) {
            if(cursor>=top && cursor+24<=top+available) {
                if (AirUi.impasto()) {
                    int span=Math.min(inner-18,c.width(b.title.toUpperCase(Locale.ROOT),CAPTION,true)+14);
                    c.stroke(Impasto.BLUE,left-6,cursor+4,span,18,0xffb8c5f7);
                }
                c.text(b.title.toUpperCase(Locale.ROOT),left,cursor+13,CAPTION,true,ICE);
                c.icon(b.expanded?DOWN:NEXT,right-13,cursor+13,11,MUTED);
                ui.hit("section/"+b.title,b.expanded?"Collapse":"Expand",left,cursor,inner,24,()->b.expanded=!b.expanded);
            }
            cursor+=25;
            if(b.shown>0 && ui.visible(cursor,b.shown)) {
                boolean animating=b.shown!=b.full;
                if(animating && !ui.projected()) c.g.enableScissor(left-4,cursor,right+4,cursor+b.shown);
                if(color(b) && (!ui.projected() || b.shown>=45) && cursor>=top && cursor+45<=top+available)
                    drawColor(left,cursor,inner,b.title);
                for(var row:b.rows) {
                    if(row.offset+row.height>b.shown && animating) break;
                    int rowY=cursor+row.offset;
                    // Don't leave severed labels, sliders or hit regions at a viewport boundary.
                    if (row.height>available ? ui.visible(rowY,row.height) :
                            rowY>=top && rowY+row.height<=top+available) drawRow(row,left,rowY,inner);
                }
                if(animating && !ui.projected()) c.g.disableScissor();
            }
            cursor+=b.shown;
        }
        ui.unclip();
        scroll.bar(ui,"settings-scroll",x+w-7,top,available);
    }

    private void drawColor(int x,int y,int w,String name) {
        var cross=CustomCrosshairHud.INSTANCE;
        boolean accent=name.equals("Accent");
        int rgb=preview()?cross.color():(accent?AirStyle.accent():AirStyle.tint())&0xffffff, width=w-79;
        java.util.function.IntConsumer apply=preview()?cross::setColor:n->AirStyle.color(accent,n);
        AirShapes.spectrum(c.g,x,y+2,width,38,c.fade(0xffffffff));
        c.box(x+width+9,y+2,70,19,4,0xff000000|rgb);
        c.center(String.format(Locale.ROOT,"#%06X",rgb),x+width+44,y+33,CAPTION,true,SECONDARY);
        ui.hit("color/"+name,"Drag to pick a color. Use the sliders below for exact RGB values.",x,y+2,width,38,null,null,(mx,my,down)->{
            if(down) actions.remember(name,()->apply.accept(rgb));
            float u=Math.clamp((mx-x)/(float)width,0,1),v=Math.clamp((my-y-2)/38f,0,1);
            apply.accept(Mth.hsvToRgb(u,Math.min(1,v*2),Math.min(1,2-v*2))&0xffffff);
        },null);
    }

    private void drawRow(Row row,int x,int y,int w) {
        var s=row.setting;
        int cy=y+14, right=x+w;
        float hot=ui.heat(row.id,x,y,w,row.height);
        c.box(x-5,y,w+10,row.height-1,5,blend(0x00ffffff,0x10c2e0ff,hot));
        int control=s instanceof Toggle ? 34 : s instanceof Slider ? w/2 : s instanceof Info ? w*3/5 : Math.min(140,w/2);
        String name=row.pair==null?s.name():"Clicks per second";
        String hint=name+(s.description().isBlank()?"":"  ·  "+s.description());
        c.line(name,x,cy,w-control-6,BODY,true,TEXT);
        int lineY=y+29;
        for(String line:row.lines) { c.text(line,x,lineY,CAPTION,false,MUTED); lineY+=12; }
        if (AirUi.impasto()) c.stroke(Impasto.WHITE,x,y+row.height-2,w,1,0x29b0ccff);
        else c.box(x,y+row.height-1,w,.5f,0,LINE);
        switch(s) {
            case Toggle t -> {
                boolean on=t.get().getAsBoolean();
                c.toggle(right-24,cy,ui.animate(row.id+"/on",on?1:0,on?1:0,36),hot>.1f);
                ui.hit(row.id,hint,x,y,w,row.height,()->actions.change(t));
            }
            case Slider slider -> slider(row,slider,right-control,cy,control,hint);
            case Choice choice -> {
                if (choice.options().size()<=4 && choice.options().stream().allMatch(v->c.width(v,CAPTION,true)<control/choice.options().size()-4)) {
                    int seg=control/choice.options().size(), px=right-control;
                    c.box(px,cy-10,control,20,5,FIELD);
                    for(String value:choice.options()) {
                        boolean active=value.equals(choice.get().get());
                        if(active) {
                            if (AirUi.impasto()) c.stroke(Impasto.BLUE,px,cy-10,seg,20,0xffc7d7ff);
                            else c.box(px+1,cy-9,seg-2,18,4,FOCUS);
                        }
                        c.center(value,px+seg/2,cy,CAPTION,true,active?ICE:SECONDARY);
                        ui.hit(row.id+value,hint,px,cy-10,seg,20,()->actions.choice(choice,value));
                        px+=seg;
                    }
                } else ui.button(row.id,choice.get().get(),DOWN,right-control,cy-10,control,20,ICE,hint,
                        ()->overlay.choice(choice,right-214,cy+12));
            }
            case Picker p -> {
                List<String> chosen=p.selected().get();
                ui.button(row.id,chosen.size()+" selected",DOWN,right-control,cy-10,control,20,ICE,hint,()->overlay.pick(p));
                if (!chosen.isEmpty()) {
                    String list=String.join(", ",chosen);
                    c.line(list,x,lineY,w,CAPTION,true,ICE);
                    ui.hit(row.id+"/list",list,x,lineY-6,w,13,()->overlay.pick(p));
                }
            }
            case Key key -> {
                var mapping=key.key().get();
                String keyName=mapping==null?"Unavailable":mapping.getTranslatedKeyMessage().getString();
                ui.button(row.id,keyName,KEYS,right-control,cy-10,control,20,ICE,hint,()->overlay.record(key));
            }
            case Info info -> {
                String value=Objects.toString(info.text().get(),"");
                c.right(c.fit(value,control,BODY,false),right,cy,BODY,false,info.color().getAsInt());
                ui.hit(row.id,value,x,y,w,row.height,()->overlay.menu(info.name(),List.of(
                        new AirOverlay.Command("Copy value","",()->net.minecraft.client.Minecraft.getInstance().keyboardHandler.setClipboard(value))),true));
            }
            case Action a -> ui.button(row.id,a.button(),null,right-control,cy-10,control,20,ICE,hint,()->{
                if(!actions.canRun(item)) return;
                if (a.button().equals("Reset") || a.button().equals("Clear") || a.button().equals("Test"))
                    overlay.confirm(a.name(),a.description(),()->{actions.clear();a.run().run();});
                else a.run().run();
            });
        }
    }

    private void slider(Row row,Slider s,int x,int cy,int width,String hint) {
        if(item.id().equals("scale")) {
            ui.button(row.id,Float.toString((float)s.get().getAsDouble()),null,x,cy-10,width,20,ICE,hint,()->overlay.number(s));
            return;
        }
        double raw=s.get().getAsDouble();
        float start=(float)((raw-s.min())/(s.max()-s.min()));
        int track=width-(row.pair!=null?76:65);
        float pos=ui.animate(row.id+"/value",start,start,42);
        int knob=x+Math.round(track*Math.clamp(pos,0,1));
        if (AirUi.impasto()) c.stroke(Impasto.WHITE,x,cy-2,track,4,0xff4a5e87);
        else c.box(x,cy-1.5f,track,3,1.5f,0xff364254);
        int high=knob;
        if(row.pair!=null) high=x+(int)Math.round(track*(row.pair.get().getAsDouble()-s.min())/(s.max()-s.min()));
        AirWidgets.progress(c.g,row.pair==null?x:knob,cy-1.5f,row.pair==null?knob-x:high-knob,3,c.fade(ICE));
        if (AirUi.impasto()) {
            c.stroke(Impasto.NAVY,x+track+8,cy-10,width-track-4,20,0xffcddeff);
            c.box(knob-5,cy-5,10,10,5,Impasto.INDIGO);
        }
        c.box(knob-4,cy-4,8,8,4,TEXT);
        if(row.pair!=null) c.box(high-4,cy-4,8,8,4,TEXT);
        String value=format(raw)+(row.pair==null?"":" – "+format(row.pair.get().getAsDouble()))+s.unit();
        c.right(c.fit(value,width-track-8,BODY,true),x+width-(AirUi.impasto()?3:0),cy,BODY,true,ICE);
        int divider=(knob+high)/2;
        if(row.pair==null) track(row.id,s,x,cy,track,x-5,x+track+5,hint);
        else {
            track(row.id,s,x,cy,track,x-5,divider,hint);
            track(row.id+"/upper",row.pair,x,cy,track,divider,x+track+5,row.pair.description());
        }
        int field=x+track+6, span=width-track-6;
        int lower=row.pair==null ? span : span/2;
        ui.hit(row.id+"/edit","Enter an exact value",field,cy-11,lower,22,()->overlay.number(s));
        if(row.pair!=null) ui.hit(row.id+"/upper/edit","Enter the upper value",field+lower,cy-11,span-lower,22,()->overlay.number(row.pair));
    }

    private void track(String id,Slider s,int x,int cy,int track,int left,int right,String hint) {
        ui.hit(id,hint,left,cy-11,right-left,22,()->overlay.number(s),()->overlay.number(s),
                (mx,my,down)->actions.number(s,s.min()+Math.clamp((mx-x)/(double)track,0,1)*(s.max()-s.min()),down),
                n->actions.number(s,s.get().getAsDouble()+n*s.step(),true));
    }
}
