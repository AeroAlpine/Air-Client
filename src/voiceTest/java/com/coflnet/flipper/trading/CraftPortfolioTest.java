package com.coflnet.flipper.trading;

import com.coflnet.flipper.FlipperConfig;
import com.coflnet.flipper.analysis.FlipAnalyzer;
import com.coflnet.flipper.data.MarketData;
import com.google.gson.Gson;
import java.util.*;

public final class CraftPortfolioTest {
    private static void require(boolean value,String what) { if(!value) throw new AssertionError(what); }
    private static CraftPlanner.Plan craft(String id, CraftPlanner.Mode mode, double cost) {
        var grid=new String[]{"SHARED:10","","","","","","","",""};
        var recipe=new CraftPlanner.Recipe(id,id,1,"",grid);
        return new CraftPlanner.Plan(recipe,mode,1,recipe.ingredients(1),Set.of(),cost,cost+3_000_000,
                3_000_000,3_000_000/cost,.02,20.0/3600,100_000_000);
    }
    private static ScreenUtil.GuiOrder row(String id,boolean sell,boolean foreign) {
        var o=new ScreenUtil.GuiOrder();o.itemName=id;o.productId=id;o.sellSide=sell;o.otherCoopMember=foreign;o.amount=1;return o;
    }
    public static void main(String[] args) {
        var cfg=new FlipperConfig();
        require(!cfg.compactorFlipping && cfg.normalFlipping && cfg.craftFlipping,"module defaults");
        var data=new MarketData();var q=new MarketData.Product();
        q.sellMovingWeek=168*100_000;q.asks=List.of(new MarketData.Product.Ask(1,10),new MarketData.Product.Ask(3,10));
        data.products.put("SHARED",q);
        require(Math.abs(q.instantCost(15)-26)<1e-8,"depth and observed instant confirmation fee");
        require(!Double.isFinite(q.instantCost(21)),"insufficient depth");
        var a=craft("A",CraftPlanner.Mode.BAZAAR,5_000_000);
        var b=craft("B",CraftPlanner.Mode.BAZAAR,5_000_000);
        var both=List.of(List.of(a),List.of(b));
        require(CraftPlanner.allocate(both,List.of(),data,cfg,10e6,30e6,3,0).crafts().size()==2,"one shared buy and two sales");
        // The first sale reuses the shared buy order's row once it is filled: two rows for both.
        require(CraftPlanner.allocate(both,List.of(),data,cfg,10e6,30e6,2,0).crafts().size()==2,"sale reuses the buy row");
        require(CraftPlanner.allocate(both,List.of(),data,cfg,10e6,30e6,1,0).crafts().size()==1,"both sell slots must fit");
        require(CraftPlanner.rows(0,false)==1 && CraftPlanner.rows(3,false)==3 && CraftPlanner.rows(2,true)==2,"rows per craft");
        require(CraftPlanner.allocate(both,List.of(),data,cfg,8e6,30e6,3,0).crafts().size()==1,"capital cannot be spent twice");
        require(CraftPlanner.allocate(both,List.of(),data,cfg,10e6,9e6,3,0).crafts().isEmpty(),"daily limit includes sale");
        var ah=List.of(List.of(craft("AH",CraftPlanner.Mode.AUCTION,5e6)));
        require(CraftPlanner.allocate(ah,List.of(),data,cfg,10e6,20e6,1,0).crafts().isEmpty(),"AH full");
        require(CraftPlanner.allocate(ah,List.of(),data,cfg,10e6,20e6,1,1).crafts().size()==1,"AH uses its own sale slot");
        var n=new FlipAnalyzer.FlipPlan();n.productId="NORMAL";n.qty=1;n.buyPrice=2e6;n.sellPrice=3e6;n.stake=2e6;n.marginPercent=50;n.coinsPerHour=300e6;
        require(CraftPlanner.allocate(both,List.of(n),data,cfg,10e6,30e6,1,0).crafts().size()<=1,"normal pair competes for rows");
        require(CraftDesk.normalSellReserve(List.of(row("X",false,false),row("X",false,false),row("X",true,false),
                row("Y",false,false),row("Y",true,true),row("Z",false,true),row("A",false,false)),Set.of("A"))==0,"single-item buys reuse their row");
        var part=row("P",false,false);part.amount=7;part.filled=2;
        var big=row("Q",false,false);big.amount=5;
        var foreignPart=row("F",false,true);foreignPart.amount=4;foreignPart.filled=1;
        require(CraftDesk.normalSellReserve(List.of(part,big,foreignPart),Set.of())==2,"partial fill row plus one spare");
        var listed=row("P",true,false);
        require(CraftDesk.normalSellReserve(List.of(part,listed),Set.of())==0,"partial fill already listed");
        require(!CraftPlanner.qualifies(CraftPlanner.Mode.AUCTION,1_999_999,.5,20e6,.1,cfg),"AH minimum net");
        require(!CraftPlanner.qualifies(CraftPlanner.Mode.BAZAAR,1e6,.09,11e6,.1,cfg),"ROI floor");
        require(!CraftPlanner.qualifies(CraftPlanner.Mode.COMPACTOR,20_000,.5,9_999_999,.1,cfg),"hourly floor");
        {
            var loose=new com.coflnet.flipper.FlipperConfig();
            loose.craftMinHourlyMillions=5;loose.craftMinRoiPercent=5;loose.craftMinProfitMillions=.05;loose.craftMaxHours=4;
            require(CraftPlanner.qualifies(CraftPlanner.Mode.BAZAAR,60_000,.06,6e6,3,loose),"in-game filters below the old floors apply");
            require(!CraftPlanner.qualifies(CraftPlanner.Mode.BAZAAR,-1,.06,6e6,3,loose),"never a loss");
            loose.craftWeight=0;
            require(CraftPlanner.craftWeight(loose)==1,"invalid weight falls back to neutral");
        }
        var bazaar=new MarketData();
        for(String id:List.of("GRIFFIN_FEATHER","SOUL_STRING","BRAIDED_GRIFFIN_FEATHER")) {
            var book=new MarketData.Product();
            book.bestBid=1000;book.bestAsk=1002;book.sellMovingWeek=5_000_000;
            book.buyMovingWeek=5_000_000;book.asks=List.of(new MarketData.Product.Ask(1002,10_000));
            bazaar.products.put(id,book);
        }
        cfg.craftAuction=false;
        bazaar.products.get("BRAIDED_GRIFFIN_FEATHER").bestAsk=2e6;
        var ranked=CraftPlanner.candidates(bazaar,cfg,Map.of(),Set.of(),20e6,25,0);
        require(ranked.size()==1 && ranked.getFirst().stream().anyMatch(p->p.instant().size()==2)
                && ranked.getFirst().stream().noneMatch(p->p.instant().isEmpty()),"prefer instant for cheap ingredients when profitable");
        require(CraftPlanner.preferCheapInstant(bazaar.products.get("SOUL_STRING"),35),"cheap remainder frees a slot");
        require(!CraftPlanner.preferCheapInstant(bazaar.products.get("SOUL_STRING"),1100),"larger orders stay eligible");
        require(CraftMenu.matchesInstantAmountTitle("Enchanted Ancient Claw \u279c Instan", "Enchanted Ancient Claw"),
                "truncated amount menu from the Hypixel log");
        require(!CraftMenu.matchesInstantAmountTitle("Enchanted Ancient Claw \u279c Instan", "Daedalus Stick"),
                "do not enter a quantity for another product");
        require(CraftMenu.gridBurstSize(32,32)==8, "batch right clicks for a full ingredient");
        require(CraftMenu.gridBurstSize(3,14)==3 && CraftMenu.gridBurstSize(8,2)==2
                && CraftMenu.gridBurstSize(0,4)==0, "never overfill or click with an empty cursor");
        require(CraftMenu.canPlaceExactStack(false,0,32,32) && CraftMenu.canPlaceExactStack(false,0,64,64)
                && CraftMenu.canPlaceExactStack(false,0,64,40),
                "place a full, exactly split or smaller stack in one move");
        require(!CraftMenu.canPlaceExactStack(true,0,32,32) && !CraftMenu.canPlaceExactStack(false,4,28,28)
                && !CraftMenu.canPlaceExactStack(false,0,32,64), "never repeat bulk placement or click into a populated grid slot");
        var clip=List.of("Magma Cream","Amount: 3x","Per unit: 10.0 coins","Price: 31.2 coins","Click to buy now!");
        require(CraftMenu.acceptsQuote(clip,3,31.2),"recorded confirm price and quantity");
        require(!CraftMenu.acceptsQuote(clip,3,30) && !CraftMenu.acceptsQuote(clip,64,1000),"reject changed fee or quantity");
        require(!CraftDesk.releaseForAlternative(12e6,20e6,.6,3),"protect an advanced partial fill");
        require(!CraftDesk.releaseForAlternative(12e6,20e6,.3,1),"one quote does not move a slot");
        require(CraftDesk.releaseForAlternative(12e6,20e6,.3,2),"two stronger quotes release the partial buy");
        var ticket=new CraftDesk.Ticket(64,100);
        require(!CraftDesk.ticketQuantityMatches(ticket,40),"a smaller foreign order is not our order");
        ticket.claimed=24;
        require(CraftDesk.ticketQuantityMatches(ticket,40) && CraftDesk.ticketQuantityMatches(ticket,64)
                && !CraftDesk.ticketQuantityMatches(ticket,39),"reprice after a partial claim with either server quantity format");
        var s=new CraftDesk.State();s.jobs.add(new CraftDesk.Job(a));s.jobs.getFirst().parked=true;
        s.orders.put("SHARED",new CraftDesk.Ticket(10,12.5));s.storage.put(11,new CraftDesk.Stored("SHARED",4));
        var gson=new Gson();var copy=gson.fromJson(gson.toJson(s),CraftDesk.State.class);
        require(copy.jobs.getFirst().parked && copy.jobs.getFirst().plan.recipe().ingredients(1).get("SHARED")==10
                && copy.storage.get(11).quantity()==4 && copy.orders.get("SHARED").amount==10,"partial fill and parked route survive restart");
        System.out.println("Craft portfolio, capacity, pricing and journal tests passed");
    }
}
