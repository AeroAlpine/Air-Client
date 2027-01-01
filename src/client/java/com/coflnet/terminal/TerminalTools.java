package com.coflnet.terminal;

import com.coflnet.terminal.DeskAnalytics.Craft;
import com.coflnet.terminal.TerminalFeed.Quote;
import pingplus.voicechat.client.gui.air.*;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Consumer;

import static com.coflnet.terminal.TerminalUi.*;

/** The two calculation desks. Neither needs Minecraft inventory access or trading permissions. */
final class TerminalTools {
    private final TerminalUi t;
    private final AirCanvas c;
    private final AirControls ui;
    private final TerminalBook book;
    private final Consumer<String> notify,open;
    private final AirControls.Scroll scroll=new AirControls.Scroll();
    final AirField recipeSearch=new AirField(60), units=new AirField(15), entry=new AirField(20);
    private List<Quote> previous;
    private List<Craft> recipes=List.of(), filtered=List.of();
    private String recipe="",lastQuery="";
    private boolean margin,deep;
    private int batches=1;

    TerminalTools(TerminalUi t,TerminalBook book,Consumer<String> notify,Consumer<String> open) {
        this.t=t; c=t.c; ui=t.ui;
        this.book=book; this.notify=notify; this.open=open;
    }
    void resetScroll() { scroll.reset(); }
    void wheel(double dy) { scroll.wheel(dy); }
    void edit(Quote q) {
        if (q==null) return;
        var p=book.holdings.get(q.id());
        units.set(p==null?"1":Long.toString(p.units()));
        entry.set(BigDecimal.valueOf(p==null?q.price():p.entry()).stripTrailingZeros().toPlainString());
    }
    void save(Quote q) {
        if(q==null) return;
        double n=TerminalBook.amount(units.value()),price=TerminalBook.amount(entry.value());
        if (n<1 || n>1e9 || n!=Math.floor(n) || price<=0) {
            notify.accept("Enter 1 to 1B whole units and a positive cost per unit."); return;
        }
        book.holdings.put(q.id(),new TerminalBook.Position((long)n,price));
        t.focus(null);
        scroll.reset();
        notify.accept("Paper position saved   /   "+q.name());
    }

    private void stat(String label,String value,int x,int y,int w,int color) {
        c.text(label,x,y,S,true,DIM);
        c.line(value,x,y+24,w,1.9f,true,color);
    }

    void portfolio(Map<String,Quote> quotes,Quote selected,int right,int bottom) {
        int x=254,w=right-x-6;
        t.panel(x,76,w,bottom-76);
        t.title(AirIcon.LAYERS,"Paper portfolio",x+14,95);
        c.right("MANUAL    /    PRE-FEE",right-20,95,S,true,AMBER);
        double value=0,cost=0;
        int missing=0;
        for(var e:book.holdings.entrySet()) {
            var q=quotes.get(e.getKey());
            if(q==null) { missing++; continue; }
            cost+=e.getValue().cost(); value+=e.getValue().units()*q.price();
        }
        stat("MARKET VALUE",compact(value),x+14,130,w/3-14,WHITE);
        stat("COST BASIS",compact(cost),x+w/3+14,130,w/3-14,SILVER);
        stat("UNREALIZED P&L",signed(value-cost),x+2*w/3+14,130,w/3-20,tone(value-cost));
        int pos=x+14,palette=0;
        int[] colors={AMBER,BLUE,GREEN,0xffc19bff,RED,0xff94d0e5};
        if(value==0) c.box(pos,181,w-28,6,1,EDGE);
        else for(var e:book.holdings.entrySet()) {
            var q=quotes.get(e.getKey());
            if(q==null) continue;
            int width=(int)((w-28)*q.price()*e.getValue().units()/value);
            c.box(pos,181,width-1,6,1,colors[palette++%colors.length]);
            pos+=width;
        }
        c.line(missing>0?missing+" unpriced positions excluded from totals":"Marked at the displayed quote. Actual sale proceeds may differ.",
                x+14,204,w-30,S,false,missing>0?GOLD:DIM);
        t.rule(x,220,w);
        c.text("POSITION",x+16,237,S,true,DIM);
        c.right("UNITS",x+w-287,237,S,true,DIM);
        c.right("ENTRY",x+w-205,237,S,true,DIM);
        c.right("VALUE",x+w-125,237,S,true,DIM);
        c.right("P&L",x+w-44,237,S,true,DIM);
        int height=bottom-254;
        int cy=267-scroll.layout(34*(Math.max(1,book.holdings.size())+book.alerts.size())+46,height,ui.dt);
        ui.clip(x+1,251,w-2,height);
        palette=0;
        for(var e:book.holdings.entrySet()) {
            String id=e.getKey();
            var q=quotes.get(id);
            var p=e.getValue();
            double mark=q==null?Double.NaN:p.units()*q.price();
            if(q!=null) c.box(x+8,cy-7,3,14,1,colors[palette++%colors.length]);
            positionRow(id,q,x,cy,w,w-395);
            t.right(compact(p.units()),x+w-287,cy,57,M,false,SILVER);
            t.right(compact(p.entry()),x+w-205,cy,75,M,false,SILVER);
            t.right(compact(mark),x+w-125,cy,75,M,true,WHITE);
            t.right(signed(mark-p.cost()),x+w-44,cy,75,M,true,tone(mark-p.cost()));
            t.icon("del/"+id,AirIcon.TRASH,x+w-21,cy,DIM,"Remove paper position",()->{
                book.holdings.remove(id); if(q==selected) edit(q);
            });
            cy+=34;
        }
        if(book.holdings.isEmpty()) {
            c.text("Select an item and save a position to track it here.",x+16,cy,M,false,SILVER);
            cy+=34;
        }
        if(!book.alerts.isEmpty()) {
            t.rule(x,cy-12,w);
            c.text("PRICE TARGETS    /    WHILE OPEN",x+16,cy+6,S,true,GOLD);
            cy+=34;
            for(var e:book.alerts.entrySet()) {
                String id=e.getKey(); var a=e.getValue();
                positionRow(id,quotes.get(id),x,cy,w,w-236);
                c.right((a.above()?"Above   ":"Below   ")+exact(a.target()),x+w-44,cy,M,true,SILVER);
                t.icon("cancel/"+id,AirIcon.CLOSE,x+w-21,cy,DIM,"Delete target",()->book.alerts.remove(id));
                cy+=34;
            }
        }
        ui.unclip();
        scroll.bar(ui,"portfolio",x+w-5,251,height);
        t.panel(right,76,226,bottom-76);
        int l=right+13;
        t.title(AirIcon.PLUS,"Position editor",l,95);
        if(selected==null) { c.text("Select a market item",l,136,M,false,SILVER); return; }
        t.item(selected.id(),l,131,19);
        c.line(selected.name(),l+27,131,175,L,true,WHITE);
        c.text("QUANTITY",l,161,S,true,DIM);
        t.field("units",units,l,183,200,"Units",false);
        c.text("COINS PER UNIT",l,211,S,true,DIM);
        t.field("entry",entry,l,232,200,"Entry price",false);
        t.button("save","Save position",l,271,200,true,()->save(selected));
        t.button("mark","Use quote  "+price(selected.price()),l,303,200,false,()->entry.set(
                BigDecimal.valueOf(selected.price()).stripTrailingZeros().toPlainString()));
        t.rule(l,330,200);
        c.text("ESTIMATED COST",l,351,S,true,DIM);
        c.line(compact(TerminalBook.amount(units.value())*TerminalBook.amount(entry.value())),l,374,198,1.9f,true,GOLD);
        c.text("Saving replaces this item's position.",l,410,S,false,SILVER);
        c.text("No coins or inventory are moved.",l,427,S,false,SILVER);
        t.button("inspect","Open chart",l,bottom-27,200,false,()->open.accept(selected.id()));
    }

    private void positionRow(String id,Quote q,int x,int cy,int w,int titleWidth) {
        if(ui.over(x,cy-16,w-35,32)) c.box(x+12,cy-16,w-47,32,1,RAISED);
        t.item(id,x+16,cy,16);
        c.line(q==null?id:q.name(),x+40,cy,titleWidth,M,true,WHITE);
        ui.hit("asset/"+id+cy,"Open chart",x+12,cy-16,w-47,32,()->open.accept(id));
    }

    void crafts(List<Quote> quotes,int sw,int bottom) {
        String query=recipeSearch.value().toLowerCase(Locale.ROOT).strip().replace('_',' ');
        if(previous!=quotes || !query.equals(lastQuery)) {
            if (previous!=quotes) recipes=DeskAnalytics.crafts(quotes);
            lastQuery=query; previous=quotes;
            filtered=recipes.stream().filter(r->!deep || !r.thin())
                    .filter(r->r.name().toLowerCase(Locale.ROOT).contains(query))
                    .sorted(margin?Comparator.comparingDouble(Craft::margin).reversed():Comparator.comparingDouble(Craft::profit).reversed())
                    .toList();
        }
        int x=8,w=sw*62/100;
        t.panel(x,76,w,bottom-76);
        t.title(AirIcon.CUBE,"Craft Lab",x+13,98);
        c.text(filtered.size()+" recipes",x+115,98,M,false,DIM);
        t.field("recipes",recipeSearch,x+w-244,98,232,"Find a recipe",true);
        t.pill("byProfit","Gross profit",x+10,131,84,!margin,"Sort by batch profit",()->sort(false));
        t.pill("byMargin","Margin",x+98,131,70,margin,"Sort by gross return on cost",()->sort(true));
        t.pill("liquidity","Full depth only",x+176,131,104,deep,"Hide estimates with AH or insufficient depth",()->{
            deep=!deep; sort(margin);
        });
        c.right("ONE BATCH    /    BEFORE FEES",x+w-15,131,S,true,GOLD);
        t.rule(x,148,w);
        c.text("OUTPUT",x+14,164,S,true,DIM);
        String[] labels={"COST","PROCEEDS","PROFIT","MARGIN"};
        for (int i=0;i<4;i++) c.right(labels[i],x+w-18-(3-i)*95,164,S,true,DIM);
        int height=bottom-180;
        int offset=scroll.layout(filtered.size()*30,height,ui.dt);
        Craft pick=filtered.stream().filter(r->r.id().equals(recipe)).findFirst().orElse(filtered.isEmpty()?null:filtered.getFirst());
        ui.clip(x+1,178,w-2,height);
        for(int i=offset/30;i<filtered.size();i++) {
            var r=filtered.get(i);
            int y=178+i*30-offset,cy=y+15;
            if(y>=bottom) break;
            if (r==pick || ui.over(x,y,w,30)) c.box(x+1,y,w-2,30,0,r==pick?WARM:SOFT);
            else if(i%2==0) c.box(x+1,y,w-2,30,0,RAISED);
            t.item(r.id(),x+13,cy,17);
            c.line(r.name(),x+38,cy,w-440,M,true,WHITE);
            c.right(r.thin()?"EST":"BZ",x+w-383,cy,S,true,r.thin()?GOLD:DIM);
            t.right(compact(r.cost()),x+w-303,cy,74,M,false,SILVER);
            t.right(compact(r.proceeds()),x+w-208,cy,88,M,false,SILVER);
            t.right(signed(r.profit()),x+w-113,cy,88,M,true,tone(r.profit()));
            t.right(pct(r.margin()),x+w-18,cy,88,M,true,tone(r.margin()));
            ui.hit("recipe/"+r.id(),r.name()+(r.thin()?"  /  Estimated, limited depth":""),x,y,w-6,30,()->{
                recipe=r.id(); batches=1;
            });
        }
        ui.unclip();
        scroll.bar(ui,"crafts",x+w-5,178,height);
        int left=x+w+6,wide=sw-left-8;
        t.panel(left,76,wide,bottom-76);
        if (pick==null) {
            c.center("No fully priced recipes match.",left+wide/2,182,L,true,SILVER);
            c.center("Check the filters or wait for Bazaar quotes.",left+wide/2,208,M,false,DIM);
            return;
        }
        t.item(pick.id(),left+14,107,28);
        c.line(pick.name(),left+54,99,wide-68,1.65f,true,WHITE);
        c.line(pick.requirement().isBlank()?"No listed requirement":pick.requirement(),left+54,119,wide-68,M,false,GOLD);
        t.rule(left,140,wide);
        t.pill("batches",batches+" x batch",left+12,158,80,true,"Scale the single-batch estimate linearly",()->batches=batches==1?10:batches==10?64:1);
        c.right("OUTPUT   "+(pick.count()*batches)+"    /    "+(pick.auction()?"AH EST.":"BAZAAR BID"),left+wide-14,158,S,true,SILVER);
        int y=190;
        for(var ing:pick.ingredients()) {
            if (ui.over(left,y-11,wide,22)) c.box(left+1,y-11,wide-2,22,0,SOFT);
            t.item(ing.id(),left+14,y,14);
            c.line((ing.quantity()*batches)+" × "+ing.name(),left+36,y,wide-144,M,false,SILVER);
            c.right(compact(ing.cost()*batches),left+wide-14,y,M,true,ing.thin()?GOLD:WHITE);
            ui.hit("ingredient/"+ing.id(),"Inspect "+ing.name(),left,y-11,wide,22,()->open.accept(ing.id()));
            y+=22;
        }
        t.rule(left,bottom-136,wide);
        stat("COST",compact(pick.cost()*batches),left+14,bottom-113,wide/2-20,WHITE);
        stat("GROSS PROFIT",signed(pick.profit()*batches),left+wide/2,bottom-113,wide/2-14,tone(pick.profit()));
        c.line(batches>1?"Linear estimate. Additional depth is not included.":pick.thin()?"Estimate uses AH pricing or incomplete depth.":"Visible Bazaar depth covers one batch.",
                left+14,bottom-59,wide-28,M,false,pick.thin() || batches>1?GOLD:SILVER);
        t.button("output","View market",left+14,bottom-28,wide-28,true,()->open.accept(pick.id()));
    }

    private void sort(boolean byMargin) {
        margin=byMargin;
        lastQuery=null;
        recipe="";
        scroll.reset();
    }
}
