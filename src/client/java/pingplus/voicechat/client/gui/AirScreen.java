package pingplus.voicechat.client.gui;

import com.coflnet.ahflipper.AhFlipperMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import org.joml.Vector2f;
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
    private static final String MODIFIER=InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY?"Cmd ":"Ctrl ";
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
    private static AirScreen display;
    private static ClientLevel displayLevel;
    private boolean spatial;
    private DimensionLayout layout;
    private DimensionEditor editor;
    private DimensionLayout.Panel pressedPanel;
    private final DimensionPreview preview=new DimensionPreview();
    private final Motion gazeX=new Motion(0),gazeY=new Motion(0);

    public AirScreen(Screen parent,FpsHud fps,CoordinatesHud pos,ArraylistHud array) {
        super(Component.literal("Air Client settings"));
        this.parent=parent;
        catalog=new AirCatalog(fps,pos,array);
        index=new AirSearch(catalog.items);
    }

    @Override protected void init() {
        configure(width,height);
    }

    private void configure(int width,int height) {
        spatial=AirUi.spatial();
        scale=spatial ? Math.min(width/1000f,height/558f) : scaleFor(Math.round(width*.89f),Math.round(height*.89f));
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
        if (spatial) {
            if (layout==null || !layout.currentLevel()) layout=new DimensionLayout(DimensionLayout.scope());
            editor=new DimensionEditor(layout);
            view=32*7;
            moduleStep=32;
        }
        pressedPanel=null;
        marker.snap(-1);
        ui.invalidate();
        inspector.invalidate();
        if (results.isEmpty()) {
            refresh(false);
            if (spatial) showItem(AirUi.preference("dimension.selected","crosshair"));
        } else choose(selected,false);
    }

    private void showItem(String id) {
        for (var item:catalog.items) if (item.id().equals(id)) {
            navigate(item.category().ordinal());
            for (int i=0;i<results.size();i++) if (results.get(i).item()==item) { choose(i,false); break; }
            return;
        }
    }

    private void toggleLayout() {
        AirUi.toggleSpatial();
        entrance.snap(0);
        configure(width,height);
    }

    /** A visible desktop is passive: no Screen or key hooks while the player is moving. */
    public static void renderDesktop(GuiGraphicsExtractor g) {
        var mc=Minecraft.getInstance();
        if (mc.player==null || mc.level==null || mc.gui.screen()!=null || mc.gui.hud.isHidden() || !AirUi.spatial()) return;
        DimensionPreview.sample(mc.getFps());
        if (displayLevel!=mc.level) {
            display=null;
            displayLevel=mc.level;
            var layout=new DimensionLayout(DimensionLayout.scope());
            if (layout.persistent()) {
                display=(AirScreen)VoicechatClient.controls(null);
                display.layout=layout;
            }
        }
        if (display==null) return;
        if (display.editor==null || display.width!=g.guiWidth() || display.height!=g.guiHeight()) {
            display.width=g.guiWidth(); display.height=g.guiHeight();
            display.configure(display.width,display.height);
        }
        display.draw(g,-1,-1,true);
    }

    public static void clearDesktop() {
        display=null;
        displayLevel=null;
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
        entries.add(new Command("Search modules and settings",MODIFIER+"F",search::selectAll));
        entries.add(new Command("Spatial UI",spatial?"On":"Off",this::toggleLayout));
        if(spatial) entries.add(new Command("Arrange panels","",editor::toggle));
        entries.add(new Command("Background",AirUi.background().label,this::background));
        entries.add(new Command("Impasto UI",AirUi.impasto()?"On":"Off",AirUi::toggleImpasto));
        entries.add(new Command("Profiles","",this::profiles));
        entries.add(new Command("HUD editor","",this::hud));
        entries.add(new Command("Voice chat","",this::voice));
        entries.add(new Command("Open Market Terminal","Trading",AhFlipperMod::openTerminal));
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
        options.add(new Command(AirUi.favorite(m.id())?"Remove favorite":"Add favorite",MODIFIER+"D",()->AirUi.pin(m.id())));
        options.add(new Command("Show in "+m.category().label,"",()->{
            navigate(m.category().ordinal());
            for(int j=0;j<results.size();j++) if(results.get(j).item()==m) { choose(j,true); break; }
        }));
        overlay.menu(m.name(),options,true);
    }

    @Override public void extractBackground(GuiGraphicsExtractor g,int mx,int my,float delta) {
        if(minecraft.level==null) MenuBackground.draw(g);
        AirStyle.shade(g,width,height,0x61040a13,0x95030712);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float delta) {
        if (spatial!=AirUi.spatial() || spatial && !layout.currentLevel()) configure(width,height);
        draw(g,mx,my,false);
    }

    private void draw(GuiGraphicsExtractor g,int mx,int my,boolean hud) {
        ui.begin((int)(mx/scale),(int)(my/scale),sw,sh,hud || overlay.open() || spatial && editor.open);
        float opacity=hud?1:entrance.step(closing==0?1:0,ui.dt,closing==0?25:44);
        y=(sh-h)/2+Math.round(11*(1-opacity));
        top=y+HEADER; bottom=y+h-FOOTER;
        int active=0, pinned=0;
        for(var m:catalog.items) { if(m.on()) active++; if(AirUi.favorite(m.id())) pinned++; }
        if((activeOnly && active!=lastActive) || (page==FAVORITES && pinned!=lastPinned)) refresh(true);
        lastActive=active; lastPinned=pinned;
        g.nextStratum();
        c.begin(g,scale,opacity);
        try {
            if (spatial) {
                dimension(opacity,active,hud);
                return;
            }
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
            modules(x+nav,top,list);
            inspector.draw(split,top,x+w-split,bottom-top);
            footer(active);
            if(overlay.open()) overlay.draw();
            ui.finish();
        } finally { c.end(); }
    }

    private void dimension(float opacity,int active,boolean hud) {
        if (!hud) DimensionPreview.sample(minecraft.getFps());
        int mx=ui.pointerX,my=ui.pointerY;
        boolean still=hud || editor.open || AirUi.reduced();
        float amount=still?0:AirStyle.PARALLAX.factor();
        float px=gazeX.step((mx*2f/sw-1)*amount,ui.dt,16);
        float py=gazeY.step((my*2f/sh-1)*amount,ui.dt,16);
        var panels=layout.layout(sw,sh,opacity,px,py,hud,editor.selected());
        var point=pointer(mx,my);
        ui.mx=(int)point.x; ui.my=(int)point.y;
        for (var panel:panels) {
            var pane=panel.pane;
            int left=panel.x,top=panel.y;
            panel.projection.begin(c.g,scale);
            ui.plane=pane.ordinal()+1;
            c.opacity=panel.pose.visible?1:opacity;
            try {
                c.surface(left,top,pane.w,pane.h,16);
                c.g.nextStratum();
                if (editor.selected()==panel) {
                    c.edge(left-3,top-3,pane.w+6,pane.h+6,19,ICE);
                    c.edge(left-5,top-5,pane.w+10,pane.h+10,21,FOCUS);
                }
                switch(pane) {
                    case MODULES -> {
                        c.icon(LAYERS,left+15,top+22,18,ICE);
                        c.text("Modules",left+41,top+22,1.52f,true,TEXT);
                        category(ALL,"All modules",GRID,left+126,top+10);
                        category(FAVORITES,"Favorites",STAR,left+155,top+10);
                        category(RECENTS,"Recent",RECENT,left+184,top+10);
                        for (var cat:CATEGORIES)
                            category(cat.ordinal(),cat.label,cat.icon,left+9+cat.ordinal()*26,top+45);
                        c.box(left+12,top+77,pane.w-24,.65f,0,LINE);
                        modules(left,top+78,pane.w);
                    }
                    case SETTINGS -> {
                        c.icon(WING,left+16,top+23,21,ICE);
                        c.text("Air Client",left+45,top+23,1.42f,true,TEXT);
                        searchBar(left+123,top+23,226);
                        ui.button("design","",SLIDERS,left+355,top+11,26,24,ICE,
                                "Glass & layout",()->showItem("design"));
                        c.box(left+16,top+44,pane.w-32,.65f,0,LINE);
                        inspector.draw(left,top+45,pane.w,pane.h-48);
                    }
                    case PREVIEW, MAP, STATS, MUSIC -> preview.draw(ui,layout,editor,panel,scale,active);
                }
            } finally {
                AirProjection.end(c.g);
                ui.plane=0;
                c.opacity=opacity;
            }
        }
        if (hud) return;
        ui.mx=mx; ui.my=my;
        if (editor.open) {
            ui.blocked=false;
            editor.draw(ui);
        } else dock();
        if (overlay.open()) overlay.draw();
        else if (!editor.open) { ui.mx=(int)point.x; ui.my=(int)point.y; }
        ui.finish(mx,my);
    }

    private Vector2f pointer(float mx,float my) {
        ui.pointerPlane=0;
        if (!spatial || editor.open || overlay.open() || my>=sh-49) return new Vector2f(mx,my);
        var hit=layout.hit(mx,my);
        if (hit==null) return new Vector2f(-10000,-10000);
        ui.pointerPlane=hit.pane.ordinal()+1;
        return hit.projection.toPanel(mx,my);
    }

    private void category(int id,String label,AirIcon icon,int left,int top) {
        String key="nav"+id;
        boolean on=!searching() && page==id;
        float hot=ui.heat(key,left,top,24,24);
        c.box(left,top,24,24,6,on?FOCUS:alpha(FIELD,hot));
        if(on) c.edge(left,top,24,24,6,alpha(AirStyle.theme(ICE),.5f));
        c.icon(icon,left+5,top+12,14,on?ICE:blend(AirStyle.theme(SECONDARY),TEXT,hot));
        ui.hit(key,label,left,top,24,24,()->navigate(id));
    }

    private void dock() {
        int left=sw/2-361,cy=sh-29;
        c.g.nextStratum();
        c.surface(left,cy-19,722,38,13);
        c.g.nextStratum();
        ui.button("arrange","Arrange",LAYOUT,left+9,cy-12,84,24,ICE,"Move, tilt, resize or pin panels",()->{
            search.focused=false;
            editor.toggle();
        });
        ui.button("spatial","Flat UI",WINDOW,left+99,cy-12,74,24,TEXT,"Return to one window",this::toggleLayout);
        ui.button("profiles","Profiles",LAYERS,left+185,cy-12,76,24,TEXT,"Manage saved settings",this::profiles);
        ui.button("hud","HUD editor",DISPLAY,left+267,cy-12,95,24,TEXT,"Move and resize widgets",this::hud);
        ui.button("voice","",MIC,left+368,cy-12,26,24,TEXT,"Voice chat and devices",this::voice);
        ui.button("background","",SUMMIT,left+400,cy-12,26,24,TEXT,"Background",this::background);
        ui.button("motion","",PULSE,left+432,cy-12,26,24,AirUi.reduced()?MUTED:ICE,
                AirUi.reduced()?"Enable motion":"Reduce motion",AirUi::toggleMotion);
        ui.button("undo","",UNDO,left+464,cy-12,26,24,actions.undoLabel().isEmpty()?MUTED:ICE,
                "Undo "+actions.undoLabel(),actions::undo);
        ui.button("commands",MODIFIER+"K",KEYS,left+502,cy-12,66,24,TEXT,"Commands",this::commands);
        ui.button("legacy","",FOLDER,left+574,cy-12,26,24,SECONDARY,"Legacy UI",this::legacy);
        ui.button("off","All off",POWER,left+606,cy-12,72,24,DANGER,"Disable all toggles",this::allOff);
        ui.button("close","",CLOSE,left+686,cy-12,26,24,SECONDARY,"Close  ·  Esc",this::onClose);
        String message=AirUi.failed()?"Preferences could not be saved":actions.notice();
        if(message.isEmpty() && layout.panels.stream().anyMatch(p->p.pose.pinned() && p.projection==null))
            message="Panel out of view   ·   Arrange → Recall";
        if (!message.isEmpty()) {
            int span=Math.min(520,c.width(message,BODY,true)+30);
            c.box((sw-span)/2,cy-52,span,24,8,0xf5101c30);
            c.center(c.fit(message,span-20,BODY,true),sw/2,cy-40,BODY,true,AirUi.failed()||actions.error()?DANGER:TEXT);
        }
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
        int sx=x+nav+12, width=Math.min(w-nav-334,346);
        searchBar(sx,cy,width);
        ui.button("spatial","Spatial",LAYERS,right-312,cy-11,78,22,ICE,"Open spatial panels",this::toggleLayout);
        ui.button("design","",SLIDERS,right-229,cy-11,23,22,ICE,"Glass & layout",()->showItem("design"));
        ui.button("background","",SUMMIT,right-201,cy-11,24,22,SECONDARY,"Background  ·  "+AirUi.background().label,this::background);
        ui.button("motion","",PULSE,right-170,cy-11,24,22,AirUi.reduced()?MUTED:ICE,AirUi.reduced()?"Enable motion":"Reduce motion",AirUi::toggleMotion);
        ui.button("legacy","Legacy UI",WINDOW,right-139,cy-11,96,22,SECONDARY,"Switch to the original interface",this::legacy);
        ui.button("close","",CLOSE,right-35,cy-11,23,22,SECONDARY,"Close  ·  Esc",this::onClose);
    }

    private void searchBar(int sx,int cy,int width) {
        if (AirUi.impasto()) {
            c.stroke(Impasto.NAVY,sx-4,cy-14,width+9,28,0xffa4accc);
            c.stroke(Impasto.WHITE,sx+3,cy+11,width-6,2,search.focused?Impasto.SKY:0x7a82acff);
        } else {
            c.box(sx,cy-13,width,26,7,0x12d4ebff);
            c.edge(sx,cy-13,width,26,7,search.focused?ICE:LINE);
        }
        c.icon(SEARCH,sx+9,cy,13,search.focused?ICE:SECONDARY);
        search.draw(c,sx+29,cy,width-79,width<245?"Search settings":"Search modules or settings",ui.dt,ui.projected());
        ui.hit("field:search","Search everywhere",sx,cy-13,width-34,26,search::selectAll,null,
                (px,py,down)->search.point(c,px,!down),null);
        if(searching()) ui.button("clear","",CLOSE,sx+width-24,cy-10,20,20,SECONDARY,"Clear search",()->{search.set("");refresh(false);});
        else {
            c.box(sx+width-42,cy-8,36,16,4,FIELD);
            c.center(MODIFIER+"F",sx+width-24,cy,CAPTION,false,SECONDARY);
            ui.hit("focus-search","Focus search",sx+width-44,cy-11,44,22,search::selectAll);
        }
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
                c.box(left,pos-height/2f,width,height,6,AirUi.glass()?alpha(AirStyle.accent(),.14f):0x2271cbff);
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

    private void modules(int left,int top,int list) {
        int split=left+list, cy=top+21;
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
                int accent=AirUi.glass()?alpha(AirStyle.accent(),.14f):0x246ccfff;
                c.box(rowX,ry,rowW,rowH,6,blend(blend(0x00ffffff,AirStyle.theme(FIELD),hot),accent,selectedHeat));
                if(chosen) c.edge(rowX,ry,rowW,rowH,6,AirUi.glass()?alpha(AirStyle.accent(),.23f):0x357acaff);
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
        if(!actions.undoLabel().isEmpty()) ui.button("undo","Undo",UNDO,right-220,cy-11,60,22,ICE,"Undo "+actions.undoLabel()+" · "+MODIFIER+"Z",actions::undo);
        ui.button("commands",MODIFIER+"K",KEYS,right-152,cy-11,62,22,SECONDARY,"Commands",this::commands);
        ui.button("off","All off",POWER,right-84,cy-11,71,22,DANGER,"Disable all toggles",this::allOff);
    }

    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice) {
        if(closing!=0) return true;
        float mx=(float)(e.x()/scale),my=(float)(e.y()/scale);
        ui.pointerX=(int)mx; ui.pointerY=(int)my;
        var point=pointer(mx,my);
        int px=(int)point.x,py=(int)point.y;
        if(overlay.open()) {
            overlay.click(px,py,e.button());
            inspector.invalidate();
        } else if(VoicechatClient.openGuiKey().matchesMouse(e)) onClose();
        else if (spatial && editor.open && editor.press(mx,my,e.button(),sh)) return true;
        else {
            pressedPanel=spatial && !editor.open && my<sh-49?layout.hit(mx,my):null;
            search.focused=false;
            ui.click(px,py,e.button());
            if(twice && search.focused) search.selectAll();
        }
        return true;
    }
    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy) {
        if(closing!=0) return true;
        float mx=(float)(e.x()/scale),my=(float)(e.y()/scale);
        if (spatial && editor.open) editor.drag(mx,my);
        else if (pressedPanel!=null && !overlay.open()) {
            var p=layout.local(mx,my,pressedPanel);
            ui.drag((int)p.x,(int)p.y);
        } else ui.drag((int)mx,(int)my);
        return true;
    }
    @Override public boolean mouseReleased(MouseButtonEvent event) {
        ui.release();
        pressedPanel=null;
        if (spatial) editor.release();
        AirUi.flush();
        return true;
    }
    @Override public boolean mouseScrolled(double mx,double my,double horizontal,double n) {
        if(overlay.open()) overlay.wheel(n);
        else if(spatial) {
            float sx=(float)(mx/scale),sy=(float)(my/scale);
            if (editor.open) editor.wheel(sx,sy,n,sh);
            else if (sy<sh-49) {
                var panel=layout.hit(sx,sy);
                if (panel!=null && panel.pane==DimensionLayout.Pane.SETTINGS) inspector.wheel(n);
                if (panel!=null && panel.pane==DimensionLayout.Pane.MODULES) scroll.wheel(n);
            }
        }
        else if(mx/scale>=split) inspector.wheel(n);
        else scroll.wheel(n);
        ui.blur();
        return true;
    }

    @Override public boolean keyReleased(KeyEvent e) {
        if (e.key()==recordingKey) recordingKey=GLFW_KEY_UNKNOWN;
        AirUi.flush();
        return super.keyReleased(e);
    }

    @Override public boolean charTyped(CharacterEvent e) {
        if (spatial && editor.open) return true;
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
        if (spatial && editor.open) {
            if (k==GLFW_KEY_ESCAPE || VoicechatClient.openGuiKey().matches(e)) editor.toggle();
            else if (k==GLFW_KEY_TAB) ui.tab(e.hasShiftDown()?-1:1);
            else if (k==GLFW_KEY_ENTER) ui.activate(0);
            return true;
        }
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
        if(closing!=0 && System.nanoTime()-closing>=140_000_000L/AirStyle.SPEED.factor()) minecraft.gui.setScreen(parent);
    }
    @Override public void removed() {
        if (spatial && current!=null) AirUi.preferenceChanged("dimension.selected",current.id());
        clearDesktop();
        ui.invalidate();
        actions.clear();
        AirUi.flush();
        PlayerSettings.save();
        super.removed();
    }
    @Override public boolean isPauseScreen() { return false; }
}
