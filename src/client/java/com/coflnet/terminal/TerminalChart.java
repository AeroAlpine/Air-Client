package com.coflnet.terminal;

import com.coflnet.terminal.TerminalFeed.*;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import org.joml.Matrix3x2f;
import pingplus.voicechat.client.gui.air.AirCanvas;
import pingplus.voicechat.client.gui.air.AirControls;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.coflnet.terminal.TerminalUi.*;

/** Time-aligned quote chart, order-book staircase and hypothetical equity curve. */
final class TerminalChart {
    private static final DateTimeFormatter TIME=clock("HH:mm"), DATE=clock("MMM d"), STAMP=clock("MMM d  HH:mm");
    private static DateTimeFormatter clock(String pattern) {
        return DateTimeFormatter.ofPattern(pattern,Locale.US).withZone(ZoneId.systemDefault());
    }
    private static final String[] MODES={"Line","Candles","Depth","Backtest"};
    private static final long HOUR=3600000;
    private static final int[] HOURS={12,24,72,168};
    private static final String[] RANGES={"12H","1D","3D","7D"};
    private static final double[] FEES={0,.5,1,1.25,2};
    private final TerminalUi t;
    private final AirCanvas c;
    private final AirControls ui;
    private int mode, range=3, fee=1;
    private int x,y,w,h;
    private List<Point> original=List.of(), points=List.of();
    private List<Bar> bars=List.of(), line=List.of(), equity=List.of();
    private DeskAnalytics.Backtest simulation;
    private int oldRange=-1,oldFee=-1;

    TerminalChart(TerminalUi t) { this.t=t; c=t.c; ui=t.ui; }

    /** Opens and closes are observed prices. A lone sample opens at the prior observation.
     * Reported volume may be rolling, so keep the peak within a bin instead of summing. */
    record Bar(long time,double open,double high,double low,double close,double volume) {}
    static List<Bar> bars(List<Point> series,int max) {
        if (series.isEmpty()) return List.of();
        long first=series.getFirst().time(), step=(series.getLast().time()-first)/max+1;
        var result=new ArrayList<Bar>();
        for (int i=0;i<series.size();) {
            Point p=series.get(i);
            long bucket=(p.time()-first)/step;
            double open=p.price(),low=open,high=open,close=open,volume=0;
            int start=i;
            do {
                Point next=series.get(i++);
                close=next.price();
                low=Math.min(low,next.low());
                high=Math.max(high,next.high());
                volume=Math.max(volume,next.volume());
            } while (i<series.size() && (series.get(i).time()-first)/step==bucket);
            if (i==start+1 && start>0) open=series.get(start-1).price();
            result.add(new Bar(p.time(),open,Math.max(high,open),Math.min(low,open),close,volume));
        }
        return result;
    }

    private void update(List<Point> raw) {
        if (original==raw && oldRange==range && oldFee==fee) return;
        original=raw;
        oldRange=range;
        oldFee=fee;
        int i=0;
        if (!raw.isEmpty()) {
            long since=raw.getLast().time()-HOURS[range]*HOUR;
            while (i<raw.size() && raw.get(i).time()<since) i++;
        }
        points=raw.subList(i,raw.size());
        bars=bars(points,74);
        line=bars(points,240);
        simulation=DeskAnalytics.backtest(points,FEES[fee]);
        if (simulation!=null) {
            var series=new ArrayList<Point>();
            for (i=0;i<simulation.samples();i++) series.add(new Point(points.get(i).time(),simulation.equity().get(i),0));
            equity=bars(series,220);
        }
    }

    void draw(Quote q,List<Point> history,String source,int left,int top,int width,int height) {
        update(history);
        if (q.auction() && mode==2) mode=0;
        int cy=top+13;
        for(int i=0;i<MODES.length;i++) {
            if(i==2 && q.auction()) continue;
            int k=i;
            t.pill("plot/"+i,MODES[i],left+5+i*56,cy,55,mode==i,
                    switch(i) {
                        case 0 -> "Historical per-unit prices. Hover to inspect a sample.";
                        case 1 -> "OHLC of observed prices. A single sample opens at the previous price.";
                        case 2 -> "Cumulative visible bids and asks by distance from the best level.";
                        default -> "Simulate a 5 / 20 moving average crossover against holding.";
                    },()->mode=k);
        }
        if (mode!=2) for(int i=0;i<RANGES.length;i++) {
            int k=i;
            t.pill("span/"+i,RANGES[i],left+width-140+i*33,cy,32,range==i,
                    "Last "+HOURS[i]+" hours of available history",()->range=k);
        }
        else c.right("CUMULATIVE UNITS",left+width-12,cy,S,true,DIM);
        t.rule(left,top+27,width);
        x=left+14; y=top+58; w=width-84; h=height-84;
        if (mode==2) { depth(q); return; }
        boolean test=mode==3;
        c.text(test?"SMA 5 / 20    •    EQUITY FROM 100":source+"    /    "+points.size()+" samples",x,top+41,S,true,SILVER);
        if (test) t.pill("fee","Fee / side  "+exact(FEES[fee])+"%",left+width-116,top+41,105,true,
                "Cycle the assumed fee for each buy and sale. First trade after 20 samples. No slippage.",
                ()->fee=(fee+1)%FEES.length);
        if (points.size()<2 || test && simulation==null) {
            c.center(test?"Backtest needs 22 observations":source.equals("Loading")?"Loading price history…":"Waiting for more observations",
                    x+w/2+26,y+h/2-9,L,true,SILVER);
            c.center(q.auction()?"Try a wider range or a more active item.":"Inspect Depth to see the current order book.",
                    x+w/2+26,y+h/2+12,M,false,DIM);
            return;
        }
        if (test) {
            var a=simulation;
            String[] labels={"STRATEGY","HOLD","DRAWDOWN","TRADES"};
            String[] values={pct(a.strategyPercent()),pct(a.holdPercent()),pct(-a.drawdownPercent()),""+a.trades()};
            for (int i=0;i<4;i++) {
                int dx=x+i*(width-24)/4;
                c.text(labels[i],dx,y+4,S,true,DIM);
                c.text(values[i],dx,y+20,L,true,i==0?tone(a.strategyPercent()):i==2?RED:WHITE);
            }
            y+=38; h-=38;
        } else {
            double move=(points.getLast().price()/points.getFirst().price()-1)*100;
            c.right(RANGES[range]+"    "+pct(move),left+width-13,top+41,M,true,tone(move));
        }
        plot(test?equity:mode==1?bars:line,test,mode==1);
    }

    private void plot(List<Bar> chart,boolean test,boolean candles) {
        var first=chart.getFirst();
        var last=chart.getLast();
        double min=Double.MAX_VALUE,max=0,vol=0;
        for (Bar b:chart) {
            max=Math.max(max,candles?b.high:b.close); min=Math.min(min,candles?b.low:b.close);
            vol=Math.max(vol,b.volume);
        }
        double pad=Math.max((max-min)*.09,max*.0004);
        min-=pad; max+=pad;
        int vh=vol>0?Math.max(14,h/6):0,ph=h-vh;
        grid(min,max,ph,Math.round(row(last.close,min,max,ph)));
        long from=first.time, span=Math.max(1,last.time-from);
        int color=test?BLUE:AMBER;
        float[] xs=new float[chart.size()],ys=new float[xs.length];
        int nearest=0;
        float bar=Math.clamp(.65f*w/chart.size(),1.4f,12);
        for (int i=0;i<chart.size();i++) {
            Bar b=chart.get(i);
            xs[i]=x+w*((float)(b.time-from)/span);
            ys[i]=row(b.close,min,max,ph);
            if (Math.abs(xs[i]-ui.mx)<Math.abs(xs[nearest]-ui.mx)) nearest=i;
            int col=b.close>=b.open?GREEN:RED;
            if (vh>0) {
                float v=(float)((vh-5)*b.volume/vol);
                c.box(xs[i]-bar/2,y+h-v,bar,v,0,AirCanvas.alpha(col,.52f));
            }
            if (candles) {
                float a=row(b.open,min,max,ph),topY=row(b.high,min,max,ph);
                c.box(xs[i]-.45f,topY,.9f,Math.max(1,row(b.low,min,max,ph)-topY),0,col);
                c.box(xs[i]-bar/2,Math.min(a,ys[i]),bar,Math.max(1,Math.abs(a-ys[i])),0,col);
            }
        }
        if (!candles) trace(xs,ys,y+ph,color);
        for (int i=0;i<=4;i++) {
            var time=Instant.ofEpochMilli(from+span*i/4);
            c.center((span>48*HOUR?DATE:TIME).format(time),x+6+(w-12)*i/4,y+h+13,S,false,DIM);
        }
        int endY=Math.round(ys[ys.length-1]);
        if(candles) color=last.close>=last.open?GREEN:RED;
        for(int i=x;i<x+w;i+=6) c.box(i,endY,3,.6f,0,AirCanvas.alpha(color,.5f));
        c.box(x+w+5,endY-8,58,16,2,color);
        c.center(c.fit(compact(last.close),56,S,true),x+w+34,endY,S,true,BASE);
        if (!candles) dot(x+w,endY,color);
        if (ui.over(x,y,w+1,h)) {
            var b=chart.get(nearest);
            int px=Math.round(xs[nearest]),py=Math.round(ys[nearest]);
            c.box(px,y,.8f,h,0,0x88afbed2);
            c.box(x,py,w,.8f,0,0x55afbed2);
            dot(px,py,WHITE);
            String details=candles?"O "+compact(b.open)+"   H "+compact(b.high)+"   L "+compact(b.low)+"   C "+compact(b.close)
                    :(test?"Equity  ":"Price  ")+exact(b.close)+(b.volume>0?"    Vol  "+compact(b.volume):"");
            tooltip(px,STAMP.format(Instant.ofEpochMilli(b.time)),details);
        }
    }

    private float row(double n,double min,double max,int ph) { return y+(float)(ph*(max-n)/(max-min)); }
    private void grid(double min,double max,int ph,int marker) {
        for(int i=0;i<=4;i++) {
            int sy=y+ph*i/4;
            c.box(x,sy,w,.6f,0,EDGE);
            double n=max-(max-min)*i/4;
            if (Math.abs(sy-marker)>15)
                t.right(max-min<.01*max && marker>=0 ? exact(n):compact(n),x+w+60,sy,58,S,false,DIM);
        }
        for(int i=0;i<=8;i++) c.box(x+w*i/8f,y,.6f,ph,0,SOFT);
    }
    private void dot(int px,int py,int color) {
        c.box(px-6,py-6,12,12,6,AirCanvas.alpha(color,.19f));
        c.box(px-2.5f,py-2.5f,5,5,2.5f,color);
    }
    private void tooltip(int px,String label,String details) {
        int wide=Math.min(w,Math.max(c.width(label,S,true),c.width(details,M,true))+20);
        int left=Math.clamp(px>x+w/2?px-wide-10:px+10,x,x+w-wide);
        c.box(left,y+5,wide,37,3,0xfc1b232e);
        c.edge(left,y+5,wide,37,3,0xff556579);
        c.text(label,left+9,y+16,S,true,GOLD);
        c.line(details,left+9,y+30,wide-15,M,true,WHITE);
    }

    private void depth(Quote q) {
        double bids=q.bids().stream().mapToDouble(Level::quantity).sum();
        double asks=q.asks().stream().mapToDouble(Level::quantity).sum();
        double max=Math.max(asks,bids)*1.08;
        if (max<=0) { c.center("No visible depth",x+w/2,y+h/2,M,true,DIM); return; }
        c.text("BID    "+compact(bids),x,y-17,M,true,GREEN);
        c.right("ASK    "+compact(asks),x+w,y-17,M,true,RED);
        grid(0,max,h,-100);
        int left=x+w/2-4,right=left+8;
        c.center("Best price",x+w/2,y+h+13,S,false,SILVER);
        c.text("Bids by level",x,y+h+13,S,false,DIM);
        c.right("Asks by level",x+w,y+h+13,S,false,DIM);
        staircase(q.bids(),left,-1,max,GREEN);
        staircase(q.asks(),right,1,max,RED);
    }
    private void staircase(List<Level> levels,int start,int dir,double max,int color) {
        if(levels.isEmpty()) return;
        float[] xs=new float[levels.size()*2],ys=new float[xs.length];
        float step=(w/2f-4)/levels.size();
        double total=0;
        int selected=-1;
        double amount=0;
        for(int i=0;i<levels.size();i++) {
            total+=levels.get(i).quantity();
            int j=dir>0?2*i:xs.length-2*i-2;
            xs[j]=start+step*(dir>0?i:-i-1);
            xs[j+1]=xs[j]+step;
            ys[j]=ys[j+1]=row(total,0,max,h);
            if (ui.my>=y && ui.my<=y+h && ui.mx>=xs[j] && ui.mx<xs[j+1]) { selected=i; amount=total; }
        }
        trace(xs,ys,y+h,color);
        if (selected>=0) {
            c.box(ui.mx,y,1,h,0,SILVER);
            tooltip(ui.mx,(dir>0?"Ask":"Bid")+"  #"+(selected+1),"Price  "+exact(levels.get(selected).price())+"    Total  "+compact(amount));
        }
    }

    private void trace(float[] xs,float[] ys,int baseline,int color) {
        var pose=new Matrix3x2f(c.g.pose());
        var bounds=new ScreenRectangle(x-3,y-3,w+6,h+7).transformMaxBounds(pose);
        c.g.guiRenderState.addGuiElement(new Trace(pose,xs,ys,y,baseline,color,bounds));
    }
    /** One mesh for the entire gradient and its stroke. */
    private record Trace(Matrix3x2f pose,float[] xs,float[] ys,int top,int base,int color,
                         ScreenRectangle bounds) implements GuiElementRenderState {
        @Override public RenderPipeline pipeline() { return RenderPipelines.GUI; }
        @Override public TextureSetup textureSetup() { return TextureSetup.noTexture(); }
        @Override public ScreenRectangle scissorArea() { return null; }
        private int shade(float y) {
            return AirCanvas.alpha(color,.012f+.39f*(base-y)/(base-top));
        }
        private void band(VertexConsumer out,float x,float y,float u,float v,float dx,float dy,
                          float start,float end,int inner,int outer) {
            out.addVertexWith2DPose(pose,x+dx*start,y+dy*start).setColor(inner);
            out.addVertexWith2DPose(pose,x+dx*end,y+dy*end).setColor(outer);
            out.addVertexWith2DPose(pose,u+dx*end,v+dy*end).setColor(outer);
            out.addVertexWith2DPose(pose,u+dx*start,v+dy*start).setColor(inner);
        }
        @Override public void buildVertices(VertexConsumer out) {
            int b=AirCanvas.alpha(color,.012f);
            for (int i=1;i<xs.length;i++) {
                float x=xs[i-1],y=ys[i-1],u=xs[i],v=ys[i];
                out.addVertexWith2DPose(pose,x,y).setColor(shade(y));
                out.addVertexWith2DPose(pose,x,base).setColor(b);
                out.addVertexWith2DPose(pose,u,base).setColor(b);
                out.addVertexWith2DPose(pose,u,v).setColor(shade(v));
                float size=(float)Math.hypot(u-x,v-y);
                if (size==0) continue;
                float dx=(y-v)/size,dy=(u-x)/size;
                int clear=color & 0x00ffffff;
                band(out,x,y,u,v,dx,dy,-1.23f,-.5f,clear,color);
                band(out,x,y,u,v,dx,dy,-.5f,.5f,color,color);
                band(out,x,y,u,v,dx,dy,.5f,1.23f,color,clear);
            }
        }
    }
}
