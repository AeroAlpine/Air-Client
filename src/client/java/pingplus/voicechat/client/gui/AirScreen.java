package pingplus.voicechat.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import pingplus.voicechat.client.PlayerSettings;
import pingplus.voicechat.client.VoicechatClient;
import pingplus.voicechat.client.gui.AirCatalog.*;
import pingplus.voicechat.client.gui.AirOverlay.Command;
import pingplus.voicechat.client.gui.air.*;
import pingplus.voicechat.client.gui.glass.MenuBackground;
import pingplus.voicechat.client.hud.ArraylistHud;
import pingplus.voicechat.client.hud.CoordinatesHud;
import pingplus.voicechat.client.hud.FpsHud;
import pingplus.voicechat.client.hud.editor.HudEditorScreen;
import pingplus.voicechat.client.updater.ClientUpdater;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;
import static pingplus.voicechat.client.gui.air.AirCanvas.*;
import static pingplus.voicechat.client.gui.air.AirIcon.*;

/** One workspace, with independent panes for navigation, search results and settings. */
public final class AirScreen extends Screen {
    private static final int ALL=-3,FAVORITES=-2,RECENTS=-1, HEADER=47,FOOTER=34;
    private static final Category[] CATEGORIES=Category.values();
    private final Screen parent;
    private final AirCatalog catalog;
    private final AirSearch index;
    private final AirControls ui=new AirControls();
    private final AirCanvas c=ui.c;
    private final AirActions actions=new AirActions();
    private final AirOverlay overlay=new AirOverlay(ui,actions);
    private final AirInspector inspector=new AirInspector(ui,actions,overlay);
    private final AirControls.Scroll scroll=new AirControls.Scroll();
    private final AirField search=new AirField(100);
    private final Motion entrance=new Motion(0);
    private final Motion marker=new Motion(-1);
    private final List<AirSearch.Match> results=new ArrayList<>();
    private final String version="v"+ClientUpdater.get().version();
    private int page=Category.HUD.ordinal(), selected;
    private int sw,sh,x,y,w,h,nav,list,split,top,bottom,view,moduleStep;
    private float scale;
    private boolean activeOnly;
    private long closing;
    private int recordingKey=GLFW_KEY_UNKNOWN;
    private Item current;
    private int lastActive=-1, lastPinned=-1;

    public AirScreen(Screen parent,FpsHud fps,CoordinatesHud pos,ArraylistHud array) {
        super(Component.literal("Air Client settings"));
        this.parent=parent;
        catalog=new AirCatalog(fps,pos,array);
        index=new AirSearch(catalog.items);
    }

    @Override protected void init() {
        scale=scaleFor(Math.round(width*.89f),Math.round(height*.89f));
        sw=(int)(width/scale);
        sh=(int)(height/scale);
        w=Math.min(sw-42,816);
        h=Math.min(sh-36,478);
        x=(sw-w)/2;
        nav=Math.clamp(w/5,127,150);
        list=Math.clamp(w*29/100,177,228);
        split=x+nav+list;
        view=h-HEADER-FOOTER-44;
        // Fit a whole number of module rows between the header and the footer.
        moduleStep=Math.max(29,view/Math.max(1,Math.round(view/33f)));
        marker.snap(-1);
        ui.invalidate();
        inspector.invalidate();
        if (results.isEmpty()) refresh(false);
    }

    private boolean searching() { return !search.value().isBlank(); }
    private void refresh(boolean preserve) {
        results.clear();
        if(searching()) results.addAll(index.find(search.value()));
        else if(page==RECENTS) {
            for(String id:AirUi.recent()) for(var m:catalog.items) if(m.id().equals(id)) results.add(new AirSearch.Match(m,null,0));
        } else for(var m:catalog.items)
            if(page==ALL || (page==FAVORITES && AirUi.favorite(m.id())) || page==m.category().ordinal())
                results.add(new AirSearch.Match(m,null,0));
        if(activeOnly) results.removeIf(r->!r.item().on());
        int next=0;
        if(preserve) for(int i=0;i<results.size();i++) if(results.get(i).item()==current) next=i;
        if(!preserve) scroll.reset();
        choose(next,false);
    }

    private void choose(int i,boolean touched) {
        selected=Math.clamp(i,0,Math.max(0,results.size()-1));
        var match=results.isEmpty()?null:results.get(selected);
        current=match==null?null:match.item();
        inspector.select(current,match==null?null:match.setting());
        if(current!=null && touched) AirUi.touch(current.id());
        if(selected*moduleStep<scroll.position()) scroll.jump(selected*moduleStep);
        else if((selected+1)*moduleStep>scroll.position()+view) scroll.jump((selected+1)*moduleStep-view);
    }

    private void navigate(int target) {
        page=target;
        search.set("");
        activeOnly=false;
        search.focused=false;
        refresh(false);
    }

    private void background() { minecraft.gui.setScreen(new AirGallery(this)); }
    private void profiles() { minecraft.gui.setScreen(new ProfilesScreen(this,VoicechatClient.profiles())); }
    private void hud() {
        if (minecraft.player==null) { actions.tell("Join a world to edit HUD placement.",true); return; }
        minecraft.gui.setScreen(new HudEditorScreen().withParent(this));
    }
    private void voice() { minecraft.gui.setScreen(VoicechatClient.voiceMenu(this)); }
    private void legacy() {
        AirUi.setLegacy(true);
        minecraft.gui.setScreen(VoicechatClient.controls(parent==null?null:new TitleScreen()));
    }
    private void allOff() {
        overlay.confirm("Turn everything off?","Disable every module and its optional toggles, including HUD elements and SkyBlock settings.",()->{
            actions.clear();
            catalog.allOff();
            actions.tell("All toggles switched off",false);
            refresh(true);
        });
    }

    private void commands() {
        var entries=new ArrayList<Command>();
        entries.add(new Command("Search modules and settings","Ctrl F",search::selectAll));
        entries.add(new Command("Background",AirUi.background().label,this::background));
        entries.add(new Command("Impasto UI",AirUi.impasto()?"On":"Off",AirUi::toggleImpasto));
        entries.add(new Command("Profiles","",this::profiles));
        entries.add(new Command("HUD editor","",this::hud));
        entries.add(new Command("Voice chat","",this::voice));
        entries.add(new Command("Keybinds","",()->navigate(Category.KEYBINDS.ordinal())));
        entries.add(new Command(AirUi.reduced()?"Enable motion":"Reduce motion","",AirUi::toggleMotion));
        entries.add(new Command("Legacy UI","",this::legacy));
        entries.add(new Command("All off","",this::allOff));
        for(var item:catalog.items) entries.add(new Command(item.name(),item.category().label,()->{
            navigate(item.category().ordinal());
            for(int i=0;i<results.size();i++) if(results.get(i).item()==item) { choose(i,true); break; }
        }));
        overlay.menu("Commands",entries,false);
    }

    private void context(int i) {
        choose(i,true);
        var m=current;
        var options=new ArrayList<Command>();
        if(m.switchable()) options.add(new Command(m.on()?"Disable":"Enable","",()->actions.flip(m)));
        options.add(new Command(AirUi.favorite(m.id())?"Remove favorite":"Add favorite","Ctrl D",()->AirUi.pin(m.id())));
        options.add(new Command("Show in "+m.category().label,"",()->{
            navigate(m.category().ordinal());
            for(int j=0;j<results.size();j++) if(results.get(j).item()==m) { choose(j,true); break; }
        }));
        overlay.menu(m.name(),options,true);
    }

    @Override public void extractBackground(GuiGraphicsExtractor g,int mx,int my,float delta) {
        if(minecraft.level==null) MenuBackground.draw(g);
        g.fillGradient(0,0,width,height,0x61040a13,0x95030712);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float delta) {
        ui.begin((int)(mx/scale),(int)(my/scale),sw,sh,overlay.open());
        float opacity=entrance.step(closing==0?1:0,ui.dt,closing==0?25:44);
        y=(sh-h)/2+Math.round(11*(1-opacity));
        top=y+HEADER; bottom=y+h-FOOTER;
        int active=0, pinned=0;
        for(var m:catalog.items) { if(m.on()) active++; if(AirUi.favorite(m.id())) pinned++; }
        if((activeOnly && active!=lastActive) || (page==FAVORITES && pinned!=lastPinned)) refresh(true);
        lastActive=active; lastPinned=pinned;
        g.nextStratum();
        c.begin(g,scale,opacity);
        try {
            c.surface(x,y,w,h,15);
            g.nextStratum();
            if (AirUi.impasto()) {
                c.box(x+nav,top,list,bottom-top,0,0x38000c24);
                c.stroke(Impasto.LILAC,x+5,top-1,w-10,2,0x8686acff);
                c.stroke(Impasto.LILAC,x+5,bottom-1,w-10,2,0x8686acff);
                c.box(x+nav,top,.7f,bottom-top,0,0x424e76c4);
                c.box(split,top,.7f,bottom-top,0,0x424e76c4);
            } else {
                c.box(x+nav,top,list,bottom-top,0,0x0d829cc4);
                c.box(x,top,w,.6f,0,LINE);
                c.box(x,bottom,w,.6f,0,LINE);
                c.box(x+nav,top,.6f,bottom-top,0,LINE);
                c.box(split,top,.6f,bottom-top,0,LINE);
            }
            header();
            navigation(pinned);
            modules();
            inspector.draw(split,top,x+w-split,bottom-top);
            footer(active);
            if(overlay.open()) overlay.draw();
            ui.finish();
        } finally { c.end(); }
    }

    private void header() {
        int cy=y+24, right=x+w;
        if (AirUi.impasto()) AirIcon.wordmark(c.g,x+13,cy-14,103,c.fade(0xffffffff));
        else {
            c.icon(WING,x+15,cy,23,0xffffffff);
            c.text("Air Client",x+46,cy,1.52f,true,TEXT);
        }
        int after=AirUi.impasto()?x+121:x+53+c.width("Air Client",1.52f,true);
        if(after+c.width(version,CAPTION,false)<x+nav+4) c.text(version,after,cy,CAPTION,false,MUTED);
        int sx=x+nav+12, width=Math.min(w-nav-222,346);
        if (AirUi.impasto()) {
            c.stroke(Impasto.NAVY,sx-4,cy-14,width+9,28,0xffa4accc);
            c.stroke(Impasto.WHITE,sx+3,cy+11,width-6,2,search.focused?Impasto.SKY:0x7a82acff);
        } else {
            c.box(sx,cy-13,width,26,7,0x12d4ebff);
            c.edge(sx,cy-13,width,26,7,search.focused?ICE:LINE);
        }
        c.icon(SEARCH,sx+9,cy,13,search.focused?ICE:SECONDARY);
        search.draw(c,sx+29,cy,width-79,"Search modules or settings",ui.dt);
        ui.hit("field:search","Search everywhere",sx,cy-13,width-34,26,search::selectAll,null,
                (px,py,down)->search.point(c,px,!down),null);
        if(searching()) ui.button("clear","",CLOSE,sx+width-24,cy-10,20,20,SECONDARY,"Clear search",()->{search.set("");refresh(false);});
        else {
            c.box(sx+width-42,cy-8,36,16,4,FIELD);
            c.center("Ctrl F",sx+width-24,cy,CAPTION,false,SECONDARY);
            ui.hit("focus-search","Focus search",sx+width-44,cy-11,44,22,search::selectAll);
        }
        ui.button("background","",SUMMIT,right-201,cy-11,24,22,SECONDARY,"Background  ·  "+AirUi.background().label,this::background);
        ui.button("motion","",PULSE,right-170,cy-11,24,22,AirUi.reduced()?MUTED:ICE,AirUi.reduced()?"Enable motion":"Reduce motion",AirUi::toggleMotion);
        ui.button("legacy","Legacy UI",WINDOW,right-139,cy-11,96,22,SECONDARY,"Switch to the original interface",this::legacy);
        ui.button("close","",CLOSE,right-35,cy-11,23,22,SECONDARY,"Close  ·  Esc",this::onClose);
    }

    private void navigation(int pinned) {
        int step=Math.min(27,(bottom-top-16)/12);
        int cy=top+step/2+9;
        nav(ALL,"All modules",GRID,cy,catalog.items.size(),step);
        nav(FAVORITES,"Favorites",STAR,cy+step,pinned,step);
        nav(RECENTS,"Recent",RECENT,cy+step*2,AirUi.recentCount(),step);
        cy+=3*step;
        if (AirUi.impasto()) c.stroke(Impasto.LILAC,x+14,cy+10,68,2,0xb7b8d2ff);
        c.text("CATEGORIES",x+17,cy+2,CAPTION,true,MUTED);
        cy+=step;
        for (var category:CATEGORIES) {
            nav(category.ordinal(),category.label,category.icon,cy,-1,step);
            cy+=step;
        }
    }

    private void nav(int id,String name,AirIcon icon,int cy,int count,int step) {
        boolean on=!searching() && page==id;
        int left=x+9, width=nav-18, height=step-2;
        String key="nav"+id;
        float hot=ui.heat(key,left,cy-height/2,width,height);
        if(on) {
            if(marker.value()<0) marker.snap(cy);
            float pos=marker.step(cy,ui.dt,28);
            if (AirUi.impasto()) c.stroke(Impasto.BLUE,left-1,Math.round(pos-height/2f),width+2,height,0xffcbd6ff);
            else {
                c.box(left,pos-height/2f,width,height,6,0x2271cbff);
                c.box(left,pos-5,2,10,1,ICE);
            }
        } else if (AirUi.impasto()) c.stroke(Impasto.BLUE,left,cy-height/2,width,height,alpha(0xffc7d7ff,hot*.6f));
        else c.box(left,cy-height/2,width,height,6,blend(0x00ffffff,FIELD,hot));
        int fg=on?ICE:blend(SECONDARY,TEXT,hot);
        c.icon(icon,left+8,cy,13,fg);
        c.text(name,left+29,cy,BODY,on,fg);
        if(count>=0) c.right(Integer.toString(count),left+width-8,cy,CAPTION,false,MUTED);
        ui.hit(key,name,left,cy-height/2,width,height,()->navigate(id));
    }

    private void modules() {
        int left=x+nav, cy=top+21;
        String title=searching()?"Results":switch(page) {
            case ALL -> "All modules";
            case FAVORITES -> "Favorites";
            case RECENTS -> "Recent";
            default -> CATEGORIES[page].label;
        };
        c.text(title,left+15,cy,1.48f,true,TEXT);
        c.text(Integer.toString(results.size()),left+22+c.width(title,1.48f,true),cy,CAPTION,true,MUTED);
        ui.button("filter","",FILTER,split-35,cy-10,22,20,activeOnly?ICE:SECONDARY,activeOnly?"Show all":"Enabled only",()->{activeOnly=!activeOnly;refresh(false);});
        int start=top+41;
        int rowH=moduleStep-3;
        int offset=scroll.layout(results.size()*moduleStep,view,ui.dt);
        ui.clip(left+4,start,list-8,view);
        if(results.isEmpty()) {
            c.center(activeOnly?"Nothing enabled":searching()?"No matches":page==FAVORITES?"No favorites yet":"No recent modules",left+list/2,start+43,BODY,true,TEXT);
            c.center(activeOnly?"Clear the filter":searching()?"Try a shorter query":"Browse all modules",left+list/2,start+64,BODY,false,ICE);
            ui.hit("browse","",left+8,start+52,list-16,24,()->navigate(ALL));
        }
        for(int i=offset/moduleStep;i<results.size() && i*moduleStep<offset+view;i++) {
            var match=results.get(i);
            var item=match.item();
            int index=i, ry=start+i*moduleStep-offset, mid=ry+rowH/2;
            if (ry<start || ry+rowH>start+view) continue;
            int rowX=left+8, rowW=list-16;
            String id="module/"+item.id();
            float hot=ui.heat(id,rowX,ry,rowW,rowH);
            boolean chosen=i==selected;
            float selectedHeat=ui.animate("chosen/"+id,chosen?1:0,chosen?1:0,30);
            if (AirUi.impasto()) {
                c.stroke(Impasto.BLUE,rowX,ry,rowW,rowH,alpha(0xffacbfe7,Math.max(selectedHeat,hot*.6f)));
            } else {
                c.box(rowX,ry,rowW,rowH,6,blend(blend(0x00ffffff,FIELD,hot),0x246ccfff,selectedHeat));
                if(chosen) c.edge(rowX,ry,rowW,rowH,6,0x357acaff);
            }
            int fg=chosen?TEXT:blend(SECONDARY,TEXT,hot);
            c.icon(AirUi.favorite(item.id())?PINNED:item.icon(),rowX+9,mid,13,chosen?ICE:MUTED);
            c.line(item.name(),rowX+29,mid-(match.setting()!=null?5:0),rowW-66,BODY,chosen,fg);
            if(match.setting()!=null) c.line(match.setting().name(),rowX+29,mid+7,rowW-66,CAPTION,false,ICE);
            ui.hit(id,item.description(),rowX,ry,rowW,rowH,()->choose(index,true),()->context(index),null,null);
            int tx=rowX+rowW-31;
            if(item.switchable()) {
                float on=item.on()?1:0;
                c.toggle(tx,mid,ui.animate("toggle/"+id,on,on,35),ui.over(tx-4,ry,32,rowH));
                ui.hit("flip/"+id,(on==1?"Disable ":"Enable ")+item.name(),tx-4,ry+1,33,rowH-2,()->actions.flip(item),()->context(index),null,null);
            } else c.icon(NEXT,tx+11,mid,12,MUTED);
        }
        ui.unclip();
        scroll.bar(ui,"modules-scroll",split-5,start,view);
    }

    private void footer(int active) {
        int cy=bottom+17, right=x+w;
        ui.button("profiles","Profiles",LAYERS,x+12,cy-11,76,22,TEXT,"Manage saved settings",this::profiles);
        ui.button("hud","HUD editor",LAYOUT,x+94,cy-11,94,22,TEXT,"Move and resize widgets",this::hud);
        ui.button("voice","Voice",MIC,x+194,cy-11,67,22,TEXT,"Voice chat and devices",this::voice);
        String notice=AirUi.failed()?"Preferences could not be saved":actions.notice();
        if(notice.isEmpty()) {
            c.box(x+275,cy-2,5,5,3,GOOD);
            c.text(active+" enabled",x+285,cy,BODY,false,SECONDARY);
        } else {
            int room=w-(actions.undoLabel().isEmpty()?430:496);
            int color=actions.error()||AirUi.failed()?DANGER:GOOD;
            if (c.width(notice,BODY,false)<=room) c.text(notice,x+270,cy,BODY,false,color);
            else {
                int tw=Math.min(w-32,c.width(notice,BODY,false)+36);
                int tx=x+(w-tw)/2;
                c.g.nextStratum();
                c.box(tx,cy-51,tw,26,7,0xff15263a);
                c.edge(tx,cy-51,tw,26,7,0x4467aed2);
                c.icon(color==DANGER?INFO:CHECK,tx+9,cy-38,12,color);
                c.line(notice,tx+27,cy-38,tw-33,BODY,false,color);
            }
        }
        if(!actions.undoLabel().isEmpty()) ui.button("undo","Undo",UNDO,right-220,cy-11,60,22,ICE,"Undo "+actions.undoLabel()+" · Ctrl Z",actions::undo);
        ui.button("commands","Ctrl K",KEYS,right-152,cy-11,62,22,SECONDARY,"Commands",this::commands);
        ui.button("off","All off",POWER,right-84,cy-11,71,22,DANGER,"Disable all toggles",this::allOff);
    }

    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice) {
        if(closing!=0) return true;
        int px=(int)(e.x()/scale),py=(int)(e.y()/scale);
        if(overlay.open()) {
            overlay.click(px,py,e.button());
            inspector.invalidate();
        } else if(VoicechatClient.openGuiKey().matchesMouse(e)) onClose();
        else {
            search.focused=false;
            ui.click(px,py,e.button());
            if(twice && search.focused) search.selectAll();
        }
        return true;
    }
    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy) {
        if(closing==0) ui.drag((int)(e.x()/scale),(int)(e.y()/scale));
        return true;
    }
    @Override public boolean mouseReleased(MouseButtonEvent event) { ui.release(); return true; }
    @Override public boolean mouseScrolled(double mx,double my,double horizontal,double n) {
        if(overlay.open()) overlay.wheel(n);
        else if(mx/scale>=split) inspector.wheel(n);
        else scroll.wheel(n);
        ui.blur();
        return true;
    }

    @Override public boolean keyReleased(KeyEvent e) {
        if (e.key()==recordingKey) recordingKey=GLFW_KEY_UNKNOWN;
        return super.keyReleased(e);
    }

    @Override public boolean charTyped(CharacterEvent e) {
        if(recordingKey!=GLFW_KEY_UNKNOWN) return true;
        if(closing!=0) return true;
        if(overlay.open()) { overlay.type(e); return true; }
        if(!search.focused && e.codepoint()==' ') return true;
        search.focused=true;
        ui.blur();
        if(search.type(e)) refresh(false);
        return true;
    }

    @Override public boolean keyPressed(KeyEvent e) {
        if(closing!=0) return true;
        if(overlay.open()) {
            if (overlay.recording()) recordingKey=e.key();
            inspector.invalidate();
            return overlay.key(e);
        }
        int k=e.key();
        boolean ctrl=e.hasControlDownWithQuirk();
        if(k==GLFW_KEY_ESCAPE) {
            if(search.focused || searching()) {search.focused=false;search.set("");refresh(false);}
            else onClose();
        } else if(ctrl && k==GLFW_KEY_F) { search.selectAll(); ui.blur(); }
        else if(ctrl && k==GLFW_KEY_K) { search.focused=false; commands(); }
        else if(ctrl && k==GLFW_KEY_D && current!=null) AirUi.pin(current.id());
        else if(ctrl && k==GLFW_KEY_Z) actions.undo();
        else if(k==GLFW_KEY_TAB) { search.focused=false;ui.tab(e.hasShiftDown()?-1:1);triggerImmediateNarration(true); }
        else if(k==GLFW_KEY_UP || k==GLFW_KEY_DOWN) { ui.blur();choose(selected+(k==GLFW_KEY_UP?-1:1),true); }
        else if(k==GLFW_KEY_ENTER || k==GLFW_KEY_KP_ENTER) {
            if(!ui.activate(0)) { search.focused=false; choose(selected,true); }
        } else if(search.focused) {
            String before=search.value();
            search.key(e);
            if(!before.equals(search.value())) refresh(false);
        } else if(VoicechatClient.openGuiKey().matches(e)) onClose();
        else if(k==GLFW_KEY_SPACE && !ui.activate(0) && current!=null) actions.flip(current);
        else if(k==GLFW_KEY_RIGHT || k==GLFW_KEY_LEFT) ui.activate(k==GLFW_KEY_RIGHT?1:-1);
        else if(k==GLFW_KEY_PAGE_UP || k==GLFW_KEY_PAGE_DOWN) inspector.wheel(k==GLFW_KEY_PAGE_UP?5:-5);
        return true;
    }

    @Override public Component getNarrationMessage() {
        return Component.literal("Air settings. "+(current==null?"":current.name()+". ")+ui.focus());
    }
    @Override public void onClose() {
        if(AirUi.reduced()) minecraft.gui.setScreen(parent);
        else closing=System.nanoTime();
    }
    @Override public void tick() {
        if(closing!=0 && System.nanoTime()-closing>=140_000_000L) minecraft.gui.setScreen(parent);
    }
    @Override public void removed() {
        ui.invalidate();
        actions.clear();
        AirUi.flush();
        PlayerSettings.save();
        super.removed();
    }
    @Override public boolean isPauseScreen() { return false; }
}
