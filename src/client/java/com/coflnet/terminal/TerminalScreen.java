package com.coflnet.terminal;

import com.coflnet.ahflipper.AhFlipperMod;
import com.coflnet.terminal.TerminalFeed.*;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import pingplus.voicechat.client.gui.air.*;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static com.coflnet.terminal.TerminalUi.*;
import static org.lwjgl.glfw.GLFW.*;

/** Read-only, full-screen SkyBlock market workspace. Only local watch and paper positions are editable. */
public final class TerminalScreen extends Screen {
    private static final String STORE="terminal.book.v1";
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final String[] PAGES={"Markets","Heatmap","Craft Lab","Portfolio"};
    private static final AirIcon[] ICONS={AirIcon.TREND,AirIcon.GRID,AirIcon.CUBE,AirIcon.LAYERS};
    private static final List<String> TICKERS=List.of("BOOSTER_COOKIE","HYPERION","ENCHANTED_GOLD","SUMMONING_EYE",
            "ENCHANTED_DIAMOND","ENCHANTED_BLAZE_ROD","ASPECT_OF_THE_END","ENCHANTED_IRON");
    private static final int TOP=76, LEFT=254, ROW=23;
    private static final Comparator<Quote> ACTIVE=Comparator.comparingDouble(Quote::volume).reversed().thenComparing(Quote::id);
    private final Screen parent;
    private final TerminalSource feed;
    private final TerminalBook book;
    private final TerminalUi t=new TerminalUi();
    private final AirControls ui=t.ui;
    private final AirCanvas c=t.c;
    private final TerminalChart chart=new TerminalChart(t);
    private final AirControls.Scroll scroll=new AirControls.Scroll();
    private final AirField search=new AirField(60);
    private final AirField target=new AirField(18);
    private final TerminalTools tools;
    private final Map<String,Quote> quotes=new HashMap<>();
    private final List<Quote> tape=new ArrayList<>();
    private List<Quote> rows=List.of(), heat=List.of();
    private Snapshot snapshot;
    private Quote selected;
    private float scale;
    private int sw,sh,right,bottom,page,venue,sort,heatOffset;
    private boolean restored,spreadMap;
    private int heatSort;
    private boolean depthMap;
    private boolean heatChoice;
    private boolean ascending,above=true;
    private String message="";
    private long messageUntil;

    public TerminalScreen(Screen parent) {
        this(parent,TerminalFeed.live(),TerminalBook.decode(AirUi.preference(STORE,"")));
    }

    TerminalScreen(Screen parent,TerminalSource feed,TerminalBook book) {
        super(Component.literal("Air Market Terminal"));
        this.parent=parent;
        this.feed=feed;
        this.book=book;
        tools=new TerminalTools(t,book,this::notifyUser,this::openQuote);
    }

    @Override protected void init() {
        scale=Math.min(width/1056f,height/550f);
        sw=Math.round(width/scale);
        sh=Math.round(height/scale);
        bottom=sh-29; right=sw-234;
        ui.invalidate();
        tick();
    }

    @Override public void tick() {
        feed.tick(page==0 && selected!=null?selected.id():"");
        Snapshot next=feed.snapshot();
        if (snapshot==next) return;
        snapshot=next;
        quotes.clear();
        for (var q:next.quotes()) quotes.put(q.id(),q);
        tape.clear();
        for(String id:TICKERS) if (quotes.containsKey(id)) tape.add(quotes.get(id));
        if(tape.size()<5) for (var q:next.quotes()) {
            if (!tape.contains(q)) tape.add(q);
            if(tape.size()>=5) break;
        }
        if (!restored && quotes.containsKey(book.selected)) {
            venue=quotes.get(book.selected).auction()?1:0;
            selected=null;
            restored=true;
        }
        if (!restored && !next.loading() && next.bazaarAt()==0 && next.auctionAt()>0) venue=1;
        if (!next.loading()) restored=true;
        rebuild(false);
        var hits=book.check(quotes);
        if (!hits.isEmpty()) {
            var q=hits.getFirst();
            notifyUser("Target hit   /   "+q.name()+"   "+exact(q.price())+(hits.size()>1?"   + "+(hits.size()-1)+" more":""));
            for (var hit:hits) if(minecraft.player!=null) minecraft.player.sendSystemMessage(
                    Component.literal("[Air] Price target reached: "+hit.name()+"  "+exact(hit.price())));
        }
    }

    private void rebuild(boolean reset) {
        if (reset) { scroll.reset(); heatOffset=0; }
        String key=search.value().strip().toLowerCase(Locale.ROOT).replace('_',' ');
        Comparator<Quote> order=switch(sort) {
            case 1 -> Comparator.comparing(Quote::name,String.CASE_INSENSITIVE_ORDER).reversed();
            case 2 -> Comparator.comparingDouble(Quote::price).reversed();
            case 3 -> Comparator.comparingDouble((Quote q)-> {
                double n=spreadMap?spread(q):change(q);
                return Double.isFinite(n)?n:0;
            }).reversed();
            default -> ACTIVE;
        };
        if (ascending) order=order.reversed();
        var filtered=snapshot.quotes().stream()
                .filter(q->venue==2?book.stars.contains(q.id()):q.auction()==(venue==1))
                .filter(q->key.isEmpty() || q.name().toLowerCase(Locale.ROOT).contains(key)
                        || q.id().toLowerCase(Locale.ROOT).replace('_',' ').contains(key))
                .toList();
        spreadMap=venue==0 && filtered.stream().noneMatch(r->Math.abs(change(r))>.001);
        if (!heatChoice) depthMap=spreadMap;
        rows=filtered.stream().sorted(order.thenComparing(Quote::id)).toList();
        String wanted=selected==null?book.selected:selected.id();
        if (wanted.isBlank()) wanted="ENCHANTED_DIAMOND";
        Quote q=quotes.get(wanted);
        if (q==null || !rows.contains(q)) q=rows.isEmpty()?null:rows.getFirst();
        boolean changed=selected==null && q!=null || selected!=null && (q==null || !selected.id().equals(q.id()));
        selected=q;
        if(changed) resetEditor();
        if(reset || changed) reveal();

        rankHeat();
    }

    private void rankHeat() {
        Comparator<Quote> metric=switch(heatSort) {
            case 1 -> Comparator.comparingDouble((Quote r) -> {
                double v=depthMap?imbalance(r):change(r);
                return Double.isFinite(v)?Math.abs(v):-1;
            }).reversed().thenComparing(ACTIVE);
            case 2 -> Comparator.comparingDouble(Quote::price).reversed().thenComparing(ACTIVE);
            default -> ACTIVE;
        };
        heat=rows.stream().sorted(metric).toList();
    }

    private void resetEditor() {
        target.set("");
        above=true;
        tools.edit(selected);
    }
    private void select(Quote q) {
        if (q==null) return;
        selected=q;
        resetEditor();
        reveal();
    }
    private void reveal() {
        if(selected==null) return;
        int offset=rows.indexOf(selected)*ROW, view=listHeight();
        if (offset<scroll.position() || offset+ROW>scroll.position()+view)
            scroll.jump(Math.clamp(offset-(view/ROW/2)*ROW,0,Math.max(0,rows.size()*ROW-view)));
    }
    private void openQuote(String id) {
        var q=quotes.get(id);
        if(q==null) { notifyUser("No current quote for "+id); return; }
        changePage(0);
        if (!rows.contains(q)) {
            venue=q.auction()?1:0;
            heatChoice=false;
            search.set("");
            rebuild(true);
        }
        select(q);
    }
    private void changePage(int next) {
        t.focus(null);
        ui.blur();
        page=next;
        tools.resetScroll();
    }
    private void venue(int i) {
        restored=true;
        venue=i;
        heatChoice=false;
        search.set("");
        sort=0; ascending=false;
        rebuild(true);
    }
    private void star(Quote q) {
        if (!book.stars.remove(q.id())) book.stars.add(q.id());
        if (venue==2) rebuild(false);
    }
    private void notifyUser(String text) {
        message=text;
        messageUntil=System.currentTimeMillis()+5500;
    }

    @Override public void extractBackground(GuiGraphicsExtractor g,int mx,int my,float delta) {
        g.fill(0,0,width,height,BASE);
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float delta) {
        ui.begin((int)(mx/scale),(int)(my/scale),sw,sh,false);
        g.nextStratum();
        c.begin(g,scale,1);
        try {
            c.box(0,0,sw+1,sh+1,0,BASE);
            header();
            if (page!=2) sidebar();
            if (page==2) tools.crafts(snapshot.quotes(),sw,bottom);
            else if (page==3) tools.portfolio(quotes,selected,right,bottom);
            else if (rows.isEmpty()) empty();
            else if (page==1) heatmap(LEFT,TOP,sw-LEFT-8,bottom-TOP,false);
            else {
                int split=bottom-127;
                quoteHeader(split);
                heatmap(LEFT,split+6,right-LEFT-6,bottom-split-6,true);
                orderBook(split);
                alerts(split+6);
            }
            footer();
            ui.finish();
        } finally { c.end(); }
    }

    private void header() {
        c.box(0,0,sw,42,0,PANEL);
        c.box(0,0,sw,2,0,AMBER);
        c.box(12,9,26,26,4,AMBER);
        c.icon(AirIcon.WING,15,22,20,BASE);
        c.text("AIR",46,22,1.72f,true,WHITE);
        c.text("TERMINAL",78,22,1.56f,true,AMBER);
        c.box(170,12,1,20,0,EDGE);
        for (int i=0;i<4;i++) {
            int k=i,x=184+i*100;
            boolean active=page==i;
            float hot=ui.heat("page"+i,x,3,98,39);
            c.box(x,3,98,39,0,AirCanvas.alpha(active?WARM:SOFT,active?.68f:hot));
            if(active) c.box(x,40,98,2,0,AMBER);
            int color=active?GOLD:hot>.2?WHITE:SILVER;
            c.icon(ICONS[i],x+10,22,14,color);
            c.text(PAGES[i],x+30,22,M,true,color);
            ui.hit("page"+i,PAGES[i]+"   /   Ctrl or Cmd + "+(i+1),x,3,98,39,()->changePage(k));
        }
        int status=snapshot.status().equals("Ready")?GREEN:snapshot.status().equals("Offline")?RED:GOLD;
        c.box(sw-312,19,6,6,3,status);
        c.line(snapshot.status().toUpperCase(Locale.ROOT),sw-298,22,144,S,true,status);
        c.right(CLOCK.format(LocalTime.now()),sw-83,22,M,true,SILVER);
        t.icon("refresh",AirIcon.UNDO,sw-55,22,AMBER,"Refresh market quotes. Provider cache limits apply.",()->{
            feed.refresh(); notifyUser("Refresh requested");
        });
        t.icon("close",AirIcon.CLOSE,sw-20,22,WHITE,"Close terminal",this::onClose);
        t.rule(0,42,sw);
        c.box(0,43,sw,26,0,0xff0c1015);
        int step=sw/5;
        for(int i=0;i<Math.min(5,tape.size());i++) {
            var q=tape.get(i);
            int x=i*step;
            if(ui.over(x,43,step,26)) c.box(x,43,step,26,0,RAISED);
            c.text(q.auction()?"AH":"BZ",x+12,56,S,true,AMBER);
            c.line(abbreviated(q.name()),x+30,56,step-130,S,true,SILVER);
            t.right(price(q.price()),x+step-55,56,43,S,true,WHITE);
            t.right(pct(change(q)),x+step-8,56,46,S,true,tone(change(q)));
            c.box(x+step-1,49,1,14,0,EDGE);
            ui.hit("tape/"+i,quoteHint(q),x,43,step,26,()->openQuote(q.id()));
        }
        t.rule(0,69,sw);
    }

    private static String age(long stamp) {
        if (stamp<=0) return "—";
        long sec=Math.max(0,System.currentTimeMillis()-stamp)/1000;
        return sec<60?sec+"s":sec<3600?sec/60+"m":sec/3600+"h";
    }
    private void footer() {
        int y=sh-11;
        t.rule(0,sh-22,sw);
        c.text("SKYBLOCK",13,y,S,true,AMBER);
        c.text("BZ   "+age(snapshot.bazaarAt())+"      AH   "+age(snapshot.auctionAt())+"      /      "+exact(quotes.size())+" items",86,y,S,true,SILVER);
        if (messageUntil>System.currentTimeMillis()) c.line(message,319,y,sw-550,M,true,GOLD);
        else c.line("Hypixel  /  SkyCofl      •      BZ change vs session start      •      AH vs recent",319,y,sw-550,S,false,DIM);
        c.right("Ctrl / Cmd + F   Search       Esc   Back",sw-13,y,S,true,SILVER);
    }

    private String quoteHint(Quote q) {
        return q.name()+"  /  "+(q.auction()?"AH estimate":q.ask()>0?"Best ask":"Best bid")+"  "+exact(q.price())
                +" coins  /  "+(q.auction()?"Reported volume":"7d volume")+"  "+exact(q.volume());
    }

    private int listHeight() { return ((bottom-164)/ROW)*ROW; }

    private void sidebar() {
        t.panel(8,TOP,240,bottom-TOP);
        t.field("search",search,16,98,search.value().isEmpty()?224:201,"Search items or ID",true);
        if (!search.value().isEmpty()) t.icon("clear",AirIcon.CLOSE,229,98,DIM,"Clear filter",()->{search.set("");rebuild(true);});
        String[] tabs={"Bazaar","Auctions","Watchlist"};
        for (int i=0;i<3;i++) {
            int k=i;
            t.pill("venue"+i,tabs[i],16+i*75,126,74,venue==i,tabs[i],()->venue(k));
        }
        t.rule(9,141,238);
        column("ITEM",1,16,90);
        column("PRICE",2,135,49);
        column(spreadMap?"GAP %":"CHG %",3,186,55);
        t.icon("volume",AirIcon.SORT,119,152,sort==0?AMBER:DIM,"Sort by volume",()->sort(0));
        int view=listHeight();
        int offset=scroll.layout(rows.size()*ROW,view,ui.dt);
        ui.clip(9,163,238,view);
        for (int i=offset/ROW;i<rows.size();i++) {
            int y=163+i*ROW-offset;
            if(y>=163+view) break;
            Quote q=rows.get(i);
            boolean active=q==selected;
            if (active || ui.over(9,y,238,ROW)) {
                c.box(9,y,238,ROW,0,active?WARM:SOFT);
                if (active) c.box(9,y,2,ROW,0,AMBER);
            } else if (i%2==0) c.box(9,y,238,ROW,0,0xff14191f);
            int cy=y+ROW/2;
            t.item(q.id(),16,cy,14);
            if(book.stars.contains(q.id())) c.box(28,cy-7,4,4,2,AMBER);
            c.line(abbreviated(q.name()),35,cy,96,M,active,active?GOLD:WHITE);
            t.right(price(q.price()),181,cy,47,M,false,SILVER);
            double move=spreadMap?spread(q):change(q);
            t.right(pct(move),238,cy,54,M,true,spreadMap?BLUE:tone(move));
            ui.hit("quote/"+q.id(),quoteHint(q)+"  /  Right-click to star",9,y,235,ROW,()->{
                select(q); if(page==1) changePage(0);
            },()->star(q),null,null);
        }
        ui.unclip();
        scroll.bar(ui,"symbols",244,163,view);
        if(rows.isEmpty()) c.center("No items",128,191,M,false,DIM);
    }
    private void column(String label,int id,int x,int w) {
        c.text(label+(sort==id?ascending?" ↑":" ↓":""),x,152,S,true,sort==id?AMBER:DIM);
        ui.hit("sort/"+label,label.equals("GAP %")?"Ask vs bid until session prices change":"Sort by "+label,x,142,w,20,()->sort(id));
    }
    private void sort(int id) {
        ascending=sort==id?!ascending:id==1;
        sort=id; rebuild(false); scroll.reset();
    }
    private void empty() {
        int cx=(LEFT+sw-8)/2,y=(TOP+bottom)/2;
        t.panel(LEFT,TOP,sw-LEFT-8,bottom-TOP);
        c.icon(AirIcon.PULSE,cx-18,y-60,36,AMBER);
        boolean filter=!search.value().isBlank(), watch=venue==2;
        c.center(filter?"No matching items":watch?"Your watchlist is empty":snapshot.loading()?"Connecting to markets…":"No quotes available",
                cx,y-2,1.8f,true,WHITE);
        c.center(filter?"Try another name or ID.":watch?"Right-click a quote or select the star beside its name.":
                "Bazaar and auction quotes load independently.",cx,y+22,M,false,DIM);
        if (filter || watch) t.button("reset","Show market",cx-54,y+57,108,true,()->venue(venue==1?1:0));
        else if (!snapshot.loading()) t.button("retry","Retry",cx-48,y+57,96,true,feed::refresh);
    }
    private void quoteHeader(int split) {
        int x=LEFT,w=right-x-6;
        Quote q=selected;
        t.panel(x,TOP,w,split-TOP);
        t.item(q.id(),x+13,TOP+30,30);
        c.line(q.name(),x+53,TOP+19,w-306,1.65f,true,WHITE);
        c.line((q.auction()?"AH":"BZ")+"    /    "+q.id(),x+53,TOP+42,w-306,S,true,DIM);
        t.right(exact(q.price()),x+w-76,TOP+19,165,1.9f,true,WHITE);
        String mark=q.auction()?"ESTIMATE":q.ask()>0?"BEST ASK":"BEST BID";
        c.right(mark+"     "+pct(change(q)),x+w-76,TOP+42,M,true,tone(change(q)));
        boolean star=book.stars.contains(q.id());
        t.icon("star",AirIcon.STAR,x+w-46,TOP+20,star?AMBER:SILVER,star?"Remove from watchlist":"Add to watchlist",()->star(q));
        t.icon("position",AirIcon.PLUS,x+w-19,TOP+20,SILVER,"Edit a paper position",()->changePage(3));
        t.rule(x+1,TOP+60,w-2);
        chart.draw(q,feed.history(q.id()),feed.historySource(q.id()),x+1,TOP+62,w-2,split-TOP-64);
    }

    private void heatmap(int x,int y,int w,int h,boolean mini) {
        t.panel(x,y,w,h);
        int cols=mini?5:Math.max(5,w/127),n=mini?2:Math.max(4,(h-40)/66);
        int start=mini?0:Math.min(heatOffset,Math.max(0,heat.size()-cols*n));
        int count=Math.min(cols*n,heat.size()-start);
        t.title(AirIcon.GRID,depthMap?"Book imbalance":"Market heat",x+12,y+16);
        if (venue==0) ui.hit("mapMetric",depthMap
                ?"Bid minus ask units divided by total visible units. Click for price change."
                :"Price change since the first session quote. Click for book imbalance.",
                x+7,y+3,119,23,()->{heatChoice=true;depthMap=!depthMap;rankHeat();});
        String[] choices={"Volume",depthMap?"Imbalance":"Top movers","Price"};
        if (mini) c.text(choices[heatSort].toUpperCase(Locale.ROOT),x+130,y+16,S,true,DIM);
        else for (int j=0;j<choices.length;j++) {
            int k=j;
            t.pill("heatSort/"+j,choices[j],x+135+j*80,y+16,78,heatSort==j,
                    j==1?"Rank by absolute percentage":"Rank by "+choices[j],()->{
                        heatSort=k; heatOffset=0; rankHeat();
                    });
        }
        if (mini) t.pill("expand","Open heatmap",x+w-100,y+16,92,false,"Explore all filtered items",()->changePage(1));
        else {
            c.right((start+1)+" – "+(start+count)+"   /   "+heat.size(),x+w-105,y+16,M,true,SILVER);
            t.pill("prev","Prev",x+w-96,y+16,42,false,"Previous items",()->heatOffset=Math.max(0,start-cols*n));
            t.pill("next","Next",x+w-50,y+16,42,false,"Next items",()->heatOffset=Math.min(Math.max(0,heat.size()-cols*n),start+cols*n));
        }
        int tw=(w-14)/cols,th=(h-36)/n;
        for (int i=0;i<count;i++) {
            Quote q=heat.get(start+i);
            int px=x+(w-cols*tw)/2+i%cols*tw,py=y+30+i/cols*th;
            double move=depthMap?imbalance(q):change(q);
            int accent=tone(move);
            float strength=Double.isFinite(move)?Math.clamp((float)Math.abs(move)/(depthMap?165:12),.1f,.56f):0;
            int color=AirCanvas.blend(RAISED,accent,strength);
            boolean hover=ui.over(px,py,tw-3,th-3);
            c.box(px,py,tw-3,th-3,2,color);
            if(hover || q==selected) c.edge(px,py,tw-3,th-3,2,hover?WHITE:AMBER);
            String name=abbreviated(q.name());
            c.line(name,px+7,py+11,tw-15,S,true,WHITE);
            if (mini) c.line(pct(move),px+7,py+26,tw-15,M,true,strength>.34?WHITE:accent);
            else {
                c.line(pct(move),px+7,py+th/2,tw-40,L,true,WHITE);
                t.item(q.id(),px+tw-29,py+th/2,18);
                c.line(price(q.price())+" coins",px+7,py+th-16,tw-14,S,false,WHITE);
            }
            ui.hit("heat/"+q.id(),quoteHint(q)+(depthMap?"  /  Imbalance "+pct(move):""),px,py,tw-3,th-3,()->openQuote(q.id()));
        }
    }


    private void orderBook(int split) {
        int x=right,w=226,h=split-TOP;
        t.panel(x,TOP,w,h);
        Quote q=selected;
        if(q.auction()) {
            t.title(AirIcon.LAYERS,"Auction snapshot",x+12,TOP+17);
            t.rule(x,TOP+33,w);
            var history=feed.history(q.id());
            String[] labels={"Current estimate","Recent reference","Reported volume","Change"};
            String[] numbers={exact(q.price()),q.reference()>0?exact(q.reference()):"—",compact(q.volume()),pct(change(q))};
            for(int i=0;i<4;i++) {
                int cy=TOP+52+23*i;
                c.text(labels[i],x+12,cy,M,false,SILVER);
                t.right(numbers[i],x+w-12,cy,100,M,true,i==3?tone(change(q)):WHITE);
            }
            t.rule(x,TOP+140,w);
            c.text("RECENT OBSERVATIONS",x+12,TOP+156,S,true,DIM);
            for (int i=0;i<Math.min(history.size(),(h-200)/19);i++) {
                var point=history.get(history.size()-1-i);
                int cy=TOP+179+i*19;
                c.text(age(point.time())+" ago",x+12,cy,M,false,SILVER);
                c.right(exact(point.price()),x+w-12,cy,M,true,WHITE);
            }
            c.text("Estimates vary by item upgrades.",x+12,split-15,S,false,GOLD);
            return;
        }
        t.title(AirIcon.LAYERS,"Order book",x+12,TOP+17);
        c.right("7D   "+compact(q.volume()),x+w-12,TOP+17,S,true,SILVER);
        t.rule(x,TOP+33,w);
        c.text("PRICE",x+12,TOP+46,S,true,DIM);
        c.right("SIZE",x+143,TOP+46,S,true,DIM);
        c.right("TOTAL",x+w-12,TOP+46,S,true,DIM);
        int levels=Math.max(1,(h-128)/32);
        int center=TOP+57+levels*16+15;
        double bids=total(q.bids(),levels),asks=total(q.asks(),levels);
        side(q.bids(),levels,center,1,Math.max(bids,asks));
        side(q.asks(),levels,center,-1,Math.max(bids,asks));
        c.box(x+1,center-14,w-2,28,0,RAISED);
        c.text("Spread",x+12,center,M,true,SILVER);
        c.right(q.bid()>0 && q.ask()>0?compact(q.ask()-q.bid())+"     "+pct(spread(q)):"—",x+w-12,center,M,true,GOLD);
        if(asks+bids>0) {
            double ratio=bids/(asks+bids);
            c.text("Bid  "+exact(ratio*100)+"%",x+12,split-27,S,true,GREEN);
            c.right("Ask  "+exact(100-ratio*100)+"%",x+w-12,split-27,S,true,RED);
            int k=(int)Math.round((w-24)*ratio);
            c.box(x+12,split-14,k,4,1,GREEN);
            c.box(x+12+k,split-14,w-24-k,4,1,RED);
        }
    }

    private static double total(List<Level> levels,int n) {
        double total=0;
        for(int i=0;i<Math.min(levels.size(),n);i++) total+=levels.get(i).quantity();
        return total;
    }
    private void side(List<Level> levels,int count,int center,int dir,double max) {
        double sum=0;
        for(int i=0;i<Math.min(count,levels.size());i++) {
            var l=levels.get(i);
            sum+=l.quantity();
            int y=center+dir*(23+i*16);
            int depth=(int)(220*sum/max);
            c.box(right+223-depth,y-7,depth,14,0,dir>0?UP:DOWN);
            String price=exact(l.price());
            c.text(c.width(price,M,true)>76?compact(l.price()):price,right+12,y,M,true,dir>0?GREEN:RED);
            t.right(compact(l.quantity()),right+143,y,52,M,false,WHITE);
            t.right(compact(sum),right+214,y,65,M,false,SILVER);
        }
    }

    private void alerts(int y) {
        int x=right;
        t.panel(x,y,226,bottom-y);
        var alert=book.alerts.get(selected.id());
        t.title(AirIcon.PULSE,"Price alert",x+12,y+17);
        t.pill("alerts","All  "+book.alerts.size(),x+156,y+17,58,false,"Manage saved targets in Portfolio",()->changePage(3));
        if (alert!=null) {
            c.text((alert.above()?"At or above   ":"At or below   ")+exact(alert.target()),x+12,y+48,M,true,GOLD);
            t.button("remove","Cancel alert",x+12,y+79,202,false,()->{
                book.alerts.remove(selected.id());
                notifyUser("Price target removed for "+selected.name());
            });
        } else {
            t.pill("direction",above?"Above ↑":"Below ↓",x+12,y+47,62,true,"Switch direction",()->above=!above);
            t.field("target",target,x+80,y+47,134,"Price in coins",false);
            t.button("arm","Set target",x+12,y+80,202,true,this::arm);
        }
        c.center("Checked while terminal is open",x+113,y+105,S,false,DIM);
    }
    private void arm() {
        double n=TerminalBook.amount(target.value());
        if (selected==null || n<=0) { notifyUser("Enter a positive price, e.g. 25.5k"); return; }
        var a=new TerminalBook.Alert(n,above);
        if (a.matches(selected.price())) { notifyUser("Target already reached. Change the price or direction."); return; }
        book.alerts.put(selected.id(),a);
        target.set("");
        t.focus(null);
        notifyUser("Price target saved for "+selected.name());
    }

    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice) {
        t.focus(null);
        return ui.click((int)(e.x()/scale),(int)(e.y()/scale),e.button());
    }
    @Override public boolean mouseReleased(MouseButtonEvent e) { ui.release(); return true; }
    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy) {
        ui.drag((int)(e.x()/scale),(int)(e.y()/scale)); return true;
    }
    @Override public boolean mouseScrolled(double mx,double my,double dx,double dy) {
        if(page==2 || page==3 && mx/scale>=LEFT) tools.wheel(dy);
        else if(page==1 && mx/scale>=LEFT) {
            int cols=Math.max(5,(sw-LEFT-8)/127);
            heatOffset=Math.clamp(heatOffset-(int)Math.signum(dy)*cols,0,
                    Math.max(0,heat.size()-cols*Math.max(4,(bottom-TOP-40)/66)));
        } else scroll.wheel(dy);
        return true;
    }
    private AirField filter() { return page==2?tools.recipeSearch:search; }
    private void filterChanged() {
        if (t.focus==search) { heatOffset=0; rebuild(true); }
        if (t.focus==tools.recipeSearch) tools.resetScroll();
    }
    @Override public boolean charTyped(CharacterEvent e) {
        if(t.focus==null) t.focus(filter());
        if(t.focus.type(e)) filterChanged();
        return true;
    }
    @Override public boolean keyPressed(KeyEvent e) {
        int key=e.key();
        boolean ctrl=e.hasControlDownWithQuirk();
        if (key==GLFW_KEY_ESCAPE) {
            if(t.focus!=null) t.focus(null);
            else if (!filter().value().isEmpty()) { filter().set(""); rebuild(true); tools.resetScroll(); }
            else onClose();
        } else if(ctrl && key>=GLFW_KEY_1 && key<=GLFW_KEY_4) changePage(key-GLFW_KEY_1);
        else if(ctrl && key==GLFW_KEY_F) t.focus(filter());
        else if(key==GLFW_KEY_TAB) { t.focus(null); ui.tab(e.hasShiftDown()?-1:1); }
        else if(key==GLFW_KEY_ENTER || key==GLFW_KEY_KP_ENTER) {
            if (t.focus==target) arm();
            else if (t.focus==tools.units || t.focus==tools.entry) tools.save(selected);
            else if(!ui.activate(0)) t.focus(null);
        } else if (page!=2 && (t.focus==null || t.focus==search) && !rows.isEmpty() && (key==GLFW_KEY_UP || key==GLFW_KEY_DOWN)) {
            select(rows.get(Math.clamp(rows.indexOf(selected)+(key==GLFW_KEY_UP?-1:1),0,rows.size()-1)));
        } else if(t.focus!=null) {
            String before=t.focus.value();
            t.focus.key(e);
            if(!before.equals(t.focus.value())) filterChanged();
        } else if (AhFlipperMod.terminalKey()!=null && AhFlipperMod.terminalKey().matches(e)) onClose();
        else if (ctrl && key==GLFW_KEY_D && selected!=null && page!=2) star(selected);
        else if(key==GLFW_KEY_PAGE_DOWN || key==GLFW_KEY_PAGE_UP) mouseScrolled(0,0,0,key==GLFW_KEY_PAGE_UP?8:-8);
        return true;
    }
    @Override public Component getNarrationMessage() {
        return Component.literal("Market Terminal. "+PAGES[page]+". "+(selected==null?"":quoteHint(selected))+" "+ui.focus());
    }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.gui.setScreen(parent); }
    @Override public void removed() {
        if (feed instanceof TerminalFeed) {
            if (selected!=null) book.selected=selected.id();
            AirUi.preferenceChanged(STORE,book.encode());
            AirUi.flush();
        }
        super.removed();
    }
}
