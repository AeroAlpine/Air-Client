package pingplus.voicechat.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.renderer.RenderPipelines;
import pingplus.voicechat.client.gui.SkyblockModules.*;
import pingplus.voicechat.client.gui.air.*;

import java.util.*;
import static org.lwjgl.glfw.GLFW.*;
import static pingplus.voicechat.client.gui.air.AirCanvas.*;
import static pingplus.voicechat.client.gui.air.AirIcon.*;

/** A single input barrier for lists, context actions, number entry, confirmations and key recording. */
final class AirOverlay {
    private enum Mode { CHOICE, PICKER, MENU, CONFIRM, NUMBER, KEY }
    record Command(String label,String detail,Runnable action) {}
    private record Row(String label,String detail,boolean checked,Runnable action) {}
    private final AirControls ui;
    private final AirActions actions;
    private final AirControls.Scroll scroll = new AirControls.Scroll();
    private final AirField input = new AirField(160);
    private final Motion intro = new Motion(0);
    private final List<Row> rows = new ArrayList<>();
    private Mode mode;
    private String title="",detail="",warning="";
    private record IndexedOption(Option option,String search) {}
    private List<IndexedOption> options=List.of();
    private List<Command> commands=List.of();
    private Picker picker;
    private KeyMapping binding;
    private Slider slider;
    private Runnable confirm;
    private int x,y,w,h,selected,viewport,atX,atY;
    private boolean anchored;

    AirOverlay(AirControls ui,AirActions actions) { this.ui=ui; this.actions=actions; }
    boolean recording() { return mode==Mode.KEY; }
    boolean open() { return mode!=null; }
    void close() {
        mode=null;
        ui.invalidate();
        rows.clear();
        options=List.of();
        commands=List.of();
        picker=null;
        binding=null;
        confirm=null;
    }

    private void begin(Mode mode,String title,String detail) {
        close();
        this.mode=mode;
        this.title=title;
        this.detail=detail;
        warning="";
        anchored=false;
        selected=0;
        input.set("");
        input.focused=true;
        scroll.reset();
        intro.snap(0);
    }

    void record(Key key) {
        KeyMapping mapping=key.key().get();
        if(mapping==null) { actions.tell("Shortcut unavailable",true); return; }
        begin(Mode.KEY,key.name(),"Press a key or click a mouse button. Esc clears the binding. Backspace cancels.");
        binding=mapping;
    }
    void confirm(String title,String message,Runnable action) {
        begin(Mode.CONFIRM,title,message);
        confirm=action;
    }
    void number(Slider s) {
        begin(Mode.NUMBER,s.name(),"Enter a value between "+AirInspector.format(s.min())+" and "+AirInspector.format(s.max())+" "+s.unit());
        slider=s;
        input.set(AirInspector.format(s.get().getAsDouble()));
        input.selectAll();
    }
    void choice(Choice choice,int x,int y) {
        begin(Mode.CHOICE,choice.name(),"");
        anchored=true;
        atX=AirUi.spatial()?ui.pointerX:x; atY=AirUi.spatial()?ui.pointerY:y;
        for(var value:choice.options()) {
            boolean current=value.equals(choice.get().get());
            if(current) selected=rows.size();
            rows.add(new Row(value,"",current,()->{ close(); actions.choice(choice,value); }));
        }
    }
    void menu(String name,List<Command> commands,boolean context) {
        begin(Mode.MENU,name,"");
        anchored=context;
        atX=ui.pointerX; atY=ui.pointerY;
        this.commands=commands;
        filter();
    }
    void pick(Picker p) {
        begin(Mode.PICKER,p.name(),p.description());
        picker=p;
        options=p.hasOptions()?p.options().get().stream()
                .map(o -> new IndexedOption(o,AirSearch.normalize(o.value()+" "+o.detail()))).toList():List.of();
        filter();
    }

    private void update(String value,boolean remove) {
        var op=remove?picker.remove():picker.add();
        if (op==null || !op.apply(value)) {
            warning=remove?"This entry is no longer selected.":"Could not add that entry. Check the name or selection limit.";
            return;
        }
        picker.save().run();
        if(!remove) input.set("");
        filter();
    }

    private void filter() {
        rows.clear(); selected=0; scroll.reset(); warning="";
        String typed=input.value().strip(), q=AirSearch.normalize(typed);
        if(mode==Mode.MENU) {
            for(Command cmd:commands) if(AirSearch.score(AirSearch.normalize(cmd.label),q)>=0)
                rows.add(new Row(cmd.label,cmd.detail,false,()->{close(); cmd.action.run();}));
        } else if (mode==Mode.PICKER) {
            var chosen=new LinkedHashSet<>(picker.selected().get());
            if(!typed.isBlank() && picker.add()!=null && !chosen.contains(typed)
                    && options.stream().noneMatch(o->o.option.value().equalsIgnoreCase(typed)))
                rows.add(new Row("Add “"+typed+"”","",false,()->update(typed,false)));
            for(String value:chosen) if(AirSearch.score(AirSearch.normalize(value),q)>=0)
                rows.add(new Row(value,"Remove",true,()->update(value,true)));
            for(var entry:options) {
                var opt=entry.option;
                if (!chosen.contains(opt.value()) && (q.isEmpty() || AirSearch.score(entry.search,q)>=0))
                    rows.add(new Row(opt.value(),opt.detail(),false,()->update(opt.value(),false)));
            }
        }
    }

    private boolean field() { return mode==Mode.NUMBER || mode==Mode.PICKER || mode==Mode.MENU && !anchored; }

    private void submit() {
        if (mode==Mode.CONFIRM) {
            var task=confirm;
            close(); task.run();
        } else if (mode==Mode.NUMBER) {
            try {
                double n=Double.parseDouble(input.value().strip().replace(',','.'));
                if (!Double.isFinite(n) || n<slider.min() || n>slider.max()) throw new NumberFormatException();
                actions.number(slider,n,true); close();
            } catch (NumberFormatException e) { warning="Enter a finite number within the range."; }
        } else if (!rows.isEmpty()) rows.get(selected).action.run();
    }

    boolean key(KeyEvent e) {
        int k=e.key();
        if(mode==Mode.KEY) {
            if(k!=GLFW_KEY_BACKSPACE) actions.bind(binding,k==GLFW_KEY_ESCAPE?InputConstants.UNKNOWN:InputConstants.getKey(e));
            close(); return true;
        }
        if(k==GLFW_KEY_ESCAPE) close();
        else if(k==GLFW_KEY_TAB) ui.tab(e.hasShiftDown()?-1:1);
        else if(k==GLFW_KEY_ENTER || k==GLFW_KEY_KP_ENTER) {
            if(!ui.focused() || !ui.activate(0)) submit();
        } else if ((k==GLFW_KEY_DOWN || k==GLFW_KEY_UP) && !rows.isEmpty()) {
            ui.blur();
            selected=Math.floorMod(selected+(k==GLFW_KEY_UP?-1:1),rows.size());
            if(selected*26<scroll.position()) scroll.jump(selected*26);
            else if((selected+1)*26>scroll.position()+viewport) scroll.jump((selected+1)*26-viewport);
        } else if(field()) {
            String previous=input.value();
            input.key(e);
            if(!previous.equals(input.value())) filter();
        }
        return true;
    }

    void type(CharacterEvent e) { if(field() && input.type(e)) { ui.blur(); filter(); } }
    void wheel(double n) { scroll.wheel(n); }

    void click(int px,int py,int button) {
        if (mode==Mode.KEY) {
            actions.bind(binding,InputConstants.Type.MOUSE.getOrCreate(button));
            close();
        } else if(px<x || py<y || px>=x+w || py>=y+h) close();
        else ui.click(px,py,button);
    }

    void draw() {
        ui.startOverlay();
        var c=ui.c;
        float t=intro.step(1,ui.dt,36);
        c.box(0,0,ui.width,ui.height,0,anchored?0x4903060c:0x9a03060d);
        w=anchored?214:Math.min(364,ui.width-44);
        var lines=detail.isEmpty()?List.<String>of():c.wrap(detail,w-32,BODY);
        int body=38+lines.size()*14+(detail.isEmpty()?0:8);
        int start=body+(field()?34:0);
        viewport=switch(mode) {
            case KEY -> 0;
            case NUMBER,CONFIRM -> 42;
            case PICKER -> Math.min(208,ui.height-start-50);
            default -> Math.min(Math.max(1,rows.size())*26,Math.min(234,ui.height-start-50));
        };
        h=start+viewport+12+(warning.isEmpty()?0:18);
        x=anchored?Math.clamp(atX,6,ui.width-w-6):(ui.width-w)/2;
        y=(anchored?Math.clamp(atY,6,ui.height-h-10):(ui.height-h)/2)+Math.round((1-t)*5);
        c.g.nextStratum();
        c.surface(x,y,w,h,12);
        c.g.nextStratum();
        c.line(title,x+15,y+19,w-54,1.35f,true,TEXT);
        if(mode!=Mode.KEY) ui.button("dismiss","",CLOSE,x+w-32,y+8,22,22,MUTED,"Close",this::close);
        for(int i=0;i<lines.size();i++) c.text(lines.get(i),x+16,y+43+i*14,BODY,false,SECONDARY);
        if(field()) {
            String hint=mode==Mode.PICKER && !picker.hint().isBlank()?picker.hint():"Search";
            ui.field("field:modal",input,x+13,y+body+12,w-26,hint);
        }
        if(mode==Mode.CONFIRM || mode==Mode.NUMBER) {
            ui.button("cancel","Cancel",null,x+w-163,y+start+12,68,24,SECONDARY,"",this::close);
            ui.button("accept",mode==Mode.NUMBER?"Apply":"Confirm",null,x+w-88,y+start+12,74,24,mode==Mode.NUMBER?ICE:DANGER,"",this::submit);
        } else if(mode!=Mode.KEY) {
            int top=y+start;
            int offset=scroll.layout(rows.size()*26,viewport,ui.dt);
            ui.clip(x+7,top,w-14,viewport);
            if(rows.isEmpty()) c.center(mode==Mode.PICKER && input.value().isBlank()?"No entries yet":"No matches",x+w/2,top+14,BODY,false,MUTED);
            for (int i=offset/26;i<rows.size() && i*26<offset+viewport;i++) {
                Row row=rows.get(i);
                int ry=top+i*26-offset;
                boolean hot=ui.over(x+9,ry,w-18,25);
                if (hot || i==selected) {
                    if (AirUi.impasto()) c.stroke(Impasto.BLUE,x+9,ry,w-18,25,hot?0xffecf4ff:0xffa3bee3);
                    else c.box(x+9,ry,w-18,25,5,hot?FOCUS:FIELD);
                }
                int tx=x+18;
                if(mode==Mode.PICKER || mode==Mode.CHOICE) {
                    c.box(tx,ry+6,13,13,4,row.checked?ICE:FIELD);
                    if(row.checked) c.icon(CHECK,tx+1,ry+12,11,INK);
                    tx+=20;
                }
                if(mode==Mode.PICKER && picker.heads() && !row.label.startsWith("Add “")) {
                    head(c,row.label,tx,ry+6); tx+=20;
                }
                String info=c.fit(row.detail,w/3,CAPTION,false);
                c.line(row.label,tx,ry+12,x+w-tx-28-c.width(info,CAPTION,false),BODY,false,row.checked?ICE:TEXT);
                c.right(info,x+w-19,ry+12,CAPTION,false,MUTED);
                ui.hit("option"+i,row.label+"  "+row.detail,x+9,ry,w-18,25,row.action);
            }
            ui.unclip();
            scroll.bar(ui,"popupscroll",x+w-6,top,viewport);
        }
        if(!warning.isEmpty()) c.line(warning,x+14,y+h-14,w-28,CAPTION,false,DANGER);
    }

    private static void head(AirCanvas c,String mob,int x,int y) {
        var f=SkyblockMobs.face(mob);
        c.g.blit(RenderPipelines.GUI_TEXTURED,f.texture(),x,y,f.u(),f.v(),13,13,f.w(),f.h(),f.texW(),f.texH());
        if (f.overlay()!=null) c.g.blit(RenderPipelines.GUI_TEXTURED,f.overlay(),x,y,f.u(),f.v(),13,13,f.w(),f.h(),f.texW(),f.texH());
    }
}
