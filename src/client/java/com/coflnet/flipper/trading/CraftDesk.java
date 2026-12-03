package com.coflnet.flipper.trading;

import com.coflnet.ahflipper.AhFlipperMod;
import com.coflnet.ahflipper.NpcFlipper;
import com.coflnet.collections.CollectionTracker;
import com.coflnet.flipper.FlipperConfig;
import com.coflnet.flipper.analysis.FlipAnalyzer;
import com.coflnet.flipper.data.ItemNames;
import com.coflnet.flipper.data.MarketData;
import com.google.gson.Gson;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

final class CraftDesk {
    private static final Gson JSON=new Gson();
    private final Trader trader;
    private final CraftMenu menu;
    private Path file;
    private volatile String profile="";
    private volatile boolean loaded;
    private volatile Set<String> owned=Set.of();
    volatile String status="Idle";
    private State state=new State();
    private long nextPlan, nextAction;
    private java.util.concurrent.CompletableFuture<CraftPlanner.Choice> marketPlan;
    private long marketPlanStarted;
    private final Map<String,Long> unavailable=new HashMap<>();
    private boolean verifiedThisSession;
    private volatile boolean startupStorageScan = true;
    private final Map<Integer, Stored> scannedStorage = new TreeMap<>();

    void onTraderStart() {
        startupStorageScan = true;
        marketPlan = null;
        nextPlan = 0;
    }
    private volatile double reservedCash, reservedVolume;
    volatile String plans="";
    private void updateSummary() {
        var labels=new ArrayList<String>();
        for(var j:state.jobs) labels.add(j.plan.recipe().name()+" "+ScreenUtil.formatCoins(j.plan.hourly())+"/h"
                +(j.parked?" (parked)":""));
        plans=String.join(" · ",labels);
    }
    private long nextReview, lastActionAt, nextAhCheck;
    private Set<String> stocked=Set.of();
    private Set<String> cheapInstant=Set.of();
    boolean wantsTick() { return marketPlan != null && marketPlan.isDone() || !owned.isEmpty() && (fillNotice || System.currentTimeMillis() >= nextAction)
            && System.currentTimeMillis()-lastActionAt >= 900; }
    double dailyReserve() { return reservedVolume; }

    static final class State {
        List<Job> jobs=new ArrayList<>();
        Map<String,Ticket> orders=new TreeMap<>();
        Map<Integer,Stored> storage=new TreeMap<>();
        Map<String,Integer> instantTarget=new TreeMap<>();
        Map<String,Long> instantAt=new TreeMap<>();
        Map<String,Integer> instantQty=new TreeMap<>();
        Set<String> confirmedInstant=new HashSet<>();
        int page=1;
    }
    static final class Job {
        CraftPlanner.Plan plan;
        boolean verified, produced, listed, listingAttempt, compactStarted, parked;
        int remaining;
        long retryAfter, lastRepriceAt, openedAt=System.currentTimeMillis(), reconsiderAfter, producedAt;
        int betterScans;
        boolean crafting;
        Job(CraftPlanner.Plan p) { plan=p; remaining=p.batches()*p.recipe().count(); }
        String id() { return plan.recipe().output(); }
    }
    static final class Ticket {
        int amount, claimed, pendingClaim, claimBaseline;
        long claimAt;
        double price;
        boolean observed;
        long missingSince;
        long at;
        Ticket(int n,double p) { amount=n;price=p;at=System.currentTimeMillis(); }
    }
    record Stored(String id,int quantity,boolean transferring) {
        Stored(String id,int quantity) { this(id,quantity,false); }
    }
    CraftDesk(Trader trader) { this.trader=trader;menu=new CraftMenu(trader); }
    private static String currentProfile() {
        var client=Minecraft.getInstance();
        String name=CollectionTracker.activeProfile();
        return client.player==null || name==null ? "" : client.player.getUUID()+"/"+name.toLowerCase(Locale.ROOT);
    }
    boolean sameProfile() { return loaded && profile.equals(currentProfile()); }
    boolean profileReady() { return loaded; }
    Set<String> ids() { return owned; }
    boolean reserved(String id) { return id!=null && owned.contains(id); }
    private void publish() {
        var ids=new HashSet<String>();
        if(state.jobs.isEmpty()) { stocked=Set.of(); cheapInstant=Set.of(); reservedCash=0; reservedVolume=0; }
        for(var j:state.jobs) { ids.add(j.id()); ids.addAll(j.plan.materials().keySet()); }
        ids.addAll(state.orders.keySet());
        state.storage.values().forEach(s->ids.add(s.id));
        owned=Set.copyOf(ids);updateSummary();
    }
    void loadProfile() {
        String key=ScreenUtil.sync(CraftDesk::currentProfile);
        if(key==null) key="";
        if(key.equals(profile) && loaded) return;
        loaded=false;
        if(key.isEmpty()) { status="Waiting for SkyBlock profile"; return; }
        file=FabricLoader.getInstance().getConfigDir().resolve("CoflSky/craft-flipper").resolve(key+".json");
        try {
            state=Files.exists(file)?JSON.fromJson(Files.readString(file),State.class):new State();
            Objects.requireNonNull(state.jobs);
            profile=key; marketPlan=null;publish();loaded=true;nextPlan=0;nextAction=0;nextReview=0;reservedCash=0;reservedVolume=0;unavailable.clear();instantRetryAt.clear();fillNotice=false;verifiedThisSession=false;startupStorageScan=true;scannedStorage.clear();
        } catch(Exception ex) { status="Cannot read "+file.getFileName(); throw new IllegalStateException(status,ex); }
    }
    private void save() {
        if(!sameProfile()) throw new IllegalStateException("Profile changed during craft");
        Path tmp=file.resolveSibling(file.getFileName()+".tmp");
        try {
            Files.createDirectories(file.getParent()); Files.writeString(tmp,JSON.toJson(state));
            try { Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException ex) { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING); }
            publish();
        } catch(IOException ex) { loaded=false; throw new IllegalStateException("Cannot save craft progress",ex); }
    }
    private static boolean enabled(Job j,FlipperConfig cfg) {
        return switch(j.plan.mode()) {
            case BAZAAR -> cfg.craftFlipping;
            case AUCTION -> cfg.craftFlipping && cfg.craftAuction;
            case COMPACTOR -> cfg.compactorFlipping;
        };
    }
    /**
     * Rows kept free for sell offers of normal flips. A filled buy order frees its own row for
     * the sell offer, so a buy order needs no second row. Only a partly filled order does: its
     * claimed part is listed while the rest still waits (one row each), plus one spare row while
     * any order with more than one item could fill partly next.
     */
    static int normalSellReserve(List<ScreenUtil.GuiOrder> rows,Set<String> craft) {
        var sells=new HashSet<String>(); var partial=new HashSet<String>();
        boolean couldSplit=false;
        for(var o:rows) {
            String id=id(o);
            if(o.otherCoopMember || craft.contains(id)) continue;
            if(o.sellSide) { sells.add(id); continue; }
            if(o.filled>0 && o.filled<o.amount) partial.add(id);
            else if(o.filled==0 && o.amount>1) couldSplit=true;
        }
        partial.removeAll(sells);
        return partial.size()+(couldSplit?1:0);
    }
    int freeSlots(FlipperConfig cfg,List<ScreenUtil.GuiOrder> rows) {
        return Math.max(0,rawFree(cfg,rows));
    }
    private int rawFree(FlipperConfig cfg,List<ScreenUtil.GuiOrder> rows) {
        var slots=new HashSet<String>();
        for(var j:state.jobs) {
            if(!enabled(j,cfg) || j.parked) continue;
            // The sell offer reuses the row of the last ingredient buy order: that order is
            // filled and claimed before anything can be crafted and listed.
            var jobSlots=new HashSet<String>();
            if(!j.produced && !j.listed && !j.compactStarted) for(String id:j.plan.buys()) if(!stocked.contains(id) && !cheapInstant.contains(id)) jobSlots.add("B"+id);
            if(j.plan.mode()!=CraftPlanner.Mode.AUCTION && jobSlots.isEmpty()) jobSlots.add("S"+j.id());
            slots.addAll(jobSlots);
        }
        for(var o:rows) if(!o.otherCoopMember) slots.remove((o.sellSide?"S":"B")+id(o));
        return NpcFlipper.regularSlots(cfg.maxOrders)-BazaarLimits.countedOrders(rows)-normalSellReserve(rows,owned)-slots.size();
    }
    private final Map<String,Integer> verifyFailures = new HashMap<>();
    private volatile long craftDemandAt;
    private volatile int craftDemandRows;
    private int activeJobs(FlipperConfig cfg) {
        return (int) state.jobs.stream().filter(j -> enabled(j,cfg) && !j.parked && !j.listed).count();
    }
    /**
     * Order rows the normal flipper leaves free for a craft the planner chose but could not
     * start for lack of rows (four at most, for ten minutes, while fewer than
     * {@code craftParallel} crafts run). Nothing is held back for crafts that are not worth it.
     */
    int craftReserve(FlipperConfig cfg) {
        if (!cfg.craftFlipping && !cfg.compactorFlipping) return 0;
        if (System.currentTimeMillis() - craftDemandAt > 10 * 60_000L) return 0;
        if (activeJobs(cfg) >= Math.max(1, cfg.craftParallel)) return 0;
        return Math.max(0, Math.min(4, craftDemandRows));
    }
    /** Free order rows the normal flipper may use. */
    int normalFreeSlots(FlipperConfig cfg, List<ScreenUtil.GuiOrder> rows) {
        return Math.max(0, rawFree(cfg,rows) - craftReserve(cfg));
    }
    double cashReserve() { return state.jobs.isEmpty()?0:reservedCash; }
    private void reserves(Map<String,Integer> needed,Map<String,Integer> held,MarketData market,FlipperConfig cfg) {
        double cash=0, volume=0;
        for(var e:needed.entrySet()) {
            int n=Math.max(0,e.getValue()-held.getOrDefault(e.getKey(),0));
            var q=market.products.get(e.getKey());
            if(n==0 || q==null || state.orders.containsKey(e.getKey())) continue;
            boolean instant=cheapInstant.contains(e.getKey()) || state.jobs.stream().anyMatch(j->j.plan.instant().contains(e.getKey()));
            cash+=instant?q.instantCost(n):(q.bestBid+.1)*n;
        }
        for(var j:state.jobs) if(enabled(j,cfg) && !j.parked && !j.listed && j.plan.mode()!=CraftPlanner.Mode.AUCTION)
            volume+=j.plan.gross();
        var complete=new HashSet<String>();
        needed.forEach((id,n)->{if(held.getOrDefault(id,0)>=n) complete.add(id);});
        stocked=Set.copyOf(complete);
        reservedCash=cash;reservedVolume=cash+volume;
    }
    static boolean releaseForAlternative(double ownScore,double extraScore,double fill,int betterScans) {
        return fill<.5 && betterScans>=2 && extraScore>1.3*ownScore;
    }
    private void review(MarketData market,FlipperConfig cfg,List<ScreenUtil.GuiOrder> rows,double cash) {
        var stock=held();
        double daily=BazaarDailyLimit.remaining()-NpcFlipper.budgetReserve(market);
        long now=System.currentTimeMillis();
        var excluded=new HashSet<>(owned);
        rows.forEach(o->excluded.add(id(o)));
        int free=freeSlots(cfg,rows);
        var alternatives=trader.craftAlternatives(market,Math.max(0,cash),excluded,14);
        double baseline=CraftPlanner.allocate(List.of(),alternatives,market,cfg,Math.max(0,cash-cashReserve()),daily,free,0).score();
        boolean changed=false;
        for(var j:List.copyOf(state.jobs)) {
            if(j.produced || j.listed || !enabled(j,cfg) || j.compactStarted || j.crafting) continue;
            if(j.plan.materials().entrySet().stream().allMatch(e->stock.getOrDefault(e.getKey(),0)>=e.getValue())) {
                if(j.parked && rawFree(cfg,rows)>0) {j.parked=false;changed=true;}
                continue;
            }
            boolean viable=viable(j,null,0,0,false,market,cfg);
            if(viable && !j.parked && now-j.openedAt>90_000 && alternatives.size()>0) {
                var uniqueBuys=j.plan.buys();
                for(var other:state.jobs) if(other!=j && !other.parked) uniqueBuys.removeAll(other.plan.buys());
                double progress=0;
                for(var e:j.plan.materials().entrySet()) {
                    long filled=rows.stream().filter(o->!o.otherCoopMember && !o.sellSide && id(o).equals(e.getKey()))
                            .mapToLong(o->o.claimable).sum();
                    progress+=Math.min(1,(stock.getOrDefault(e.getKey(),0)+filled)/(double)e.getValue());
                }
                progress/=j.plan.materials().size();
                int released=CraftPlanner.rows(uniqueBuys.size(),j.plan.mode()==CraftPlanner.Mode.AUCTION);
                double extra=CraftPlanner.allocate(List.of(),alternatives,market,cfg,Math.max(0,cash),daily,free+released,0).score()-baseline;
                j.betterScans=extra>1.3*CraftPlanner.craftWeight(cfg)*j.plan.score()?j.betterScans+1:0;
                if(releaseForAlternative(CraftPlanner.craftWeight(cfg)*j.plan.score(),extra,progress,j.betterScans)) {
                    j.parked=true;j.reconsiderAfter=now+120_000;j.betterScans=0;changed=true;
                    nextPlan=0;
                    break;
                }
            }
            if(!viable && !j.parked) { j.parked=true;changed=true; }
            else if(viable && j.parked && now>=j.reconsiderAfter) {
                j.parked=false;
                int available=rawFree(cfg,rows);
                if(available<0) j.parked=true; else changed=true;
            }
            if(j.parked && now>=j.reconsiderAfter && !j.listingAttempt && Collections.disjoint(j.plan.materials().keySet(),state.orders.keySet())
                    && Collections.disjoint(j.plan.materials().keySet(),state.instantTarget.keySet())) {
                var h=held();
                if(j.plan.materials().keySet().stream().allMatch(k->h.getOrDefault(k,0)==0)) {
                    state.jobs.remove(j);changed=true;
                }
            }
        }
        if(changed) save();
    }
    private Map<Integer, Stored> storageContents() {
        var contents = new TreeMap<>(scannedStorage);
        contents.putAll(state.storage);
        return contents;
    }

    private Map<String,Integer> held() {
        var count=new HashMap<>(CraftMenu.inventory());
        storageContents().values().forEach(s->count.merge(s.id,s.quantity,Integer::sum));
        return count;
    }
    private Map<String,Integer> need(FlipperConfig cfg) {
        var out=new TreeMap<String,Integer>();
        for(var j:state.jobs) if(!j.produced && !j.listed && !j.compactStarted && enabled(j,cfg) && !j.parked)
            j.plan.materials().forEach((id,n)->out.merge(id,n,Integer::sum));
        return out;
    }
    private static String id(ScreenUtil.GuiOrder o) { return o.productId == null ? ItemNames.productId(o.itemName) : o.productId; }
    private boolean defer(String why) {
        long now = System.currentTimeMillis();
        if (!why.equals(status) || now >= nextWaitLog) {
            System.out.println("[Craft] " + why);
            nextWaitLog = now + 60_000;
        }
        status = why;
        nextAction = now + 12_000;
        return false;
    }
    private long nextWaitLog;
    private static final long ORPHAN_OUTPUT_MS = 30_000L;
    private final Map<String, Long> missingOutputSince = new HashMap<>();
    private String lastPlanLog = "";
    private long lastPlanLogAt;
    /** Planner decisions: logged when they change, otherwise at most every 5 minutes. */
    private void planLog(String text) {
        long now = System.currentTimeMillis();
        if (!text.equals(lastPlanLog) || now - lastPlanLogAt > 300_000L) {
            lastPlanLog = text;
            lastPlanLogAt = now;
            System.out.println("[Craft] " + text);
        }
    }
    private final Map<String, Long> instantRetryAt = new HashMap<>();
    private volatile boolean fillNotice;
    void onFillNotice() { fillNotice = true; }

    private boolean waitForOrders(String reason) {
        defer(reason);
        nextAction = System.currentTimeMillis() + 30_000;
        return false;
    }
    boolean step(MarketData market,FlipperConfig cfg,long purse,double invest,List<ScreenUtil.GuiOrder> snapshot) {
        if(!loaded || !trader.craftCanClick() || (!fillNotice && (marketPlan == null || !marketPlan.isDone()) && System.currentTimeMillis()<nextAction)) return false;
        fillNotice = false;
        long now=System.currentTimeMillis();
        lastActionAt=now;
        if (startupStorageScan && cfg.craftFlipping) {
            if (state.jobs.isEmpty() && state.storage.isEmpty()) state.page = Math.max(1, cfg.craftStoragePage);
            if (!reconcileStorage()) return defer("Cannot scan Ender Chest page " + state.page);
            startupStorageScan = false;
            verifiedThisSession = true;
            nextPlan = 0;
            nextReview = 0;
            nextAction = 0;
            status = "Ender Chest checked";
            System.out.println("[Craft] Ender Chest page " + state.page + ": " + scannedStorage.size() + " occupied slots");
            return true;
        }
        var inv = CraftMenu.inventory();
        if (!verifiedThisSession && (!state.storage.isEmpty() || !scannedStorage.isEmpty())) {
            if (!reconcileStorage()) return defer("Cannot verify Ender Chest page " + state.page);
            verifiedThisSession = true;
        }
        if (craftReadyJob(cfg, inv, now)) return true;

        if (market.lastUpdated < now-120_000) {
            if (marketPlan != null && marketPlan.isDone()) {
                marketPlan = null;
                nextPlan = 0;
            }
            return defer("Waiting for fresh Bazaar prices");
        }
        if(now>=nextReview && !state.jobs.isEmpty()) {
            if(cfg.craftAuction && state.jobs.stream().anyMatch(j->j.plan.mode()==CraftPlanner.Mode.AUCTION)) {
                var tiers=ScreenUtil.sync(()->CollectionTracker.tiers(Minecraft.getInstance()));
                if(tiers!=null) CraftPlanner.refreshAuctions(market,tiers,purse+cashReserve());
                if(!AhFlipperMod.hasCraftAuctionCount() && now>=nextAhCheck) {nextAhCheck=now+120_000;menu.checkAuctionCapacity();return true;}
            }
            review(market,cfg,snapshot,Math.min(purse-cfg.reserveCoins,invest));
            nextReview=now+30_000;
        }
        List<ScreenUtil.GuiOrder> rows = null;
        if (marketPlan != null && marketPlan.isDone()) {
            var choice = marketPlan.getNow(null);
            marketPlan = null;
            planLog(choice == null || choice.crafts().isEmpty()
                    ? "Plan: kein lohnender Craft-Flip (oder normale Flips sind besser)"
                    : "Plan: " + choice.crafts().stream().map(p -> p.recipe().output() + " ("
                    + ScreenUtil.formatCoins((long) p.profit()) + ")").toList());
            if (choice != null && !choice.crafts().isEmpty() && now-marketPlanStarted < 45_000
                    && (cfg.craftFlipping || cfg.compactorFlipping)
                    && !BazaarDailyLimit.reached() && !BazaarLimits.sessionCapReached(cfg)) {
                rows = trader.craftBook();
                if (rows == null) { nextPlan=0; return defer("Waiting for complete order book"); }
                if (applyMarketPlan(choice,cfg,purse,invest,rows)) return true;
            }
        }

        boolean canPlan = (cfg.craftFlipping || cfg.compactorFlipping)
                && !BazaarDailyLimit.reached() && !BazaarLimits.sessionCapReached(cfg);
        if (marketPlan == null && canPlan && now >= nextPlan && activeJobs(cfg)<Math.max(1,cfg.craftParallel) && state.jobs.size()<6 && !state.jobs.isEmpty()
                && state.jobs.stream().noneMatch(j->j.parked || j.listed) && freeSlots(cfg,snapshot)<2) {
            planLog("Kein neuer Craft-Plan: nur " + freeSlots(cfg,snapshot) + " freie Order-Slots (Orders="
                    + snapshot.size() + ", davon Coop=" + snapshot.stream().filter(o->o.otherCoopMember).count()
                    + ", offene Jobs=" + state.jobs.stream().map(Job::id).toList() + ")");
        } else if ((cfg.craftFlipping || cfg.compactorFlipping) && !canPlan) {
            planLog("Kein neuer Craft-Plan: Tageslimit oder Session-Limit erreicht");
        }
        if (marketPlan == null && canPlan && now >= nextPlan && activeJobs(cfg)<Math.max(1,cfg.craftParallel) && state.jobs.size()<6
                && (state.jobs.isEmpty() || state.jobs.stream().anyMatch(j->j.parked || j.listed) || freeSlots(cfg,snapshot)>=2)) {
            if (rows == null) rows = trader.craftBook();
            if (rows == null) return defer("Waiting for complete order book");
            if (cfg.craftAuction && cfg.craftFlipping && !AhFlipperMod.hasCraftAuctionCount() && now>=nextAhCheck) {
                nextAhCheck=now+120_000;
                menu.checkAuctionCapacity();
                return true;
            }
            queueMarketPlan(market,cfg,purse,invest,rows,now);
        }
        if (state.jobs.isEmpty() && state.orders.isEmpty()) return false;

        // Validate the server's actual pattern before funding the first member of a shared batch.
        for(var j:List.copyOf(state.jobs)) if(!j.parked && !j.verified && enabled(j,cfg)) {
            if(menu.verify(j.plan.recipe())) j.verified=true;
            else if(trader.craftCanClick()) {
                unavailable.put(j.id(),now+900_000);
                state.jobs.remove(j);status="Recipe unavailable: "+j.id();
                System.out.println("[Craft] " + status);
                // Twice not craftable (locked, or a different recipe than the catalog): for good.
                if (verifyFailures.merge(j.id(),1,Integer::sum) >= 2 && cfg.blockCraftRecipe(j.id())) {
                    com.coflnet.flipper.FlipperMod.message("§6[Craft] §c" + j.plan.recipe().name()
                            + " dauerhaft gesperrt: §7Rezept nicht craftbar (gesperrt oder anders als erwartet).");
                }
                nextPlan=0;
            }
            save();return true;
        }
        if (rows == null) rows=trader.craftBook();
        if(rows==null) return defer("Waiting for complete order book");
        for(var j:state.jobs) {
            if(!j.produced && inv.getOrDefault(j.id(),0)>=j.remaining) {
                j.produced=true;j.producedAt=System.currentTimeMillis();j.crafting=false;j.retryAfter=0;save();
            }
            if(j.retryAfter>now || !enabled(j,cfg)) continue;
            if(j.produced || j.listed || j.listingAttempt) {
                if(finish(j,rows,market,inv,now)) return true;
            }
        }
        for(var j:state.jobs) if(j.compactStarted && !j.produced && enabled(j,cfg) && j.retryAfter<=now) {
            String input=j.plan.materials().keySet().iterator().next();
            if(inv.getOrDefault(input,0)==0) {
                j.produced=menu.withdrawCompacted(j.id(),j.remaining);j.retryAfter=now+30_000;save();
                status="Waiting for compacted "+j.id();return true;
            }
        }
        var needed=need(cfg);
        var held=held();
        var preferred = new HashSet<String>();
        for (var entry : needed.entrySet()) {
            String id = entry.getKey();
            int missing = entry.getValue() - held.getOrDefault(id, 0);
            var quote = market.products.get(id);
            if (CraftPlanner.preferCheapInstant(quote, missing)
                    && purchaseAllowed(id, quote.instantCost(missing)/missing, missing, true, market,cfg)) {
                preferred.add(id);
            }
        }
        preferred.addAll(withinInstantBudget(needed, held, market, cfg));
        cheapInstant = Set.copyOf(preferred);
        reserves(needed,held,market,cfg);
        for(String id:List.copyOf(state.instantTarget.keySet())) {
            // A craft consumes what was bought: the target never exceeds what open jobs still need.
            int missing=Math.min(state.instantTarget.get(id),needed.getOrDefault(id,0))-held.getOrDefault(id,0);
            if(missing<=0) {
                state.instantTarget.remove(id);state.instantAt.remove(id);state.instantQty.remove(id);
                state.confirmedInstant.remove(id);save();
            } else {
                long at=state.instantAt.getOrDefault(id,now);
                boolean bought=BazaarChatListener.since(at).stream().map(row->row.event).filter(Objects::nonNull)
                        .anyMatch(ev->ev.type==BazaarChatEvent.Type.OTHER && ev.side==BazaarChatEvent.Side.BUY
                                && id.equals(ItemNames.productId(ev.item)) && ev.qty==state.instantQty.getOrDefault(id,-1));
                // Split purchases (2x 64) never match the quantity: after 20 s check the sacks anyway.
                if((bought || now-at>20_000) && state.confirmedInstant.add(id)) save();
                if(state.confirmedInstant.contains(id) && now-at>3500 && ScreenUtil.freeInventorySlots()*64L>=missing+64) {
                    state.instantAt.put(id,now+15_000);save();
                    int before=inv.getOrDefault(id,0);
                    if(!menu.withdrawFromSack(id,missing,before+missing)) {
                        // Not (or not all) in the sacks: the delivery is over. Buy what is still missing.
                        System.out.println("[Craft] "+id+": Lieferung nicht (vollständig) im Sack, kaufe Rest neu");
                        state.instantTarget.remove(id);state.instantAt.remove(id);state.instantQty.remove(id);
                        state.confirmedInstant.remove(id);instantRetryAt.remove(id);save();
                    }
                    return true;
                }
            }
        }
        for(String id:List.copyOf(state.orders.keySet())) {
            Ticket t=state.orders.get(id);
            var same=rows.stream().filter(o->!o.sellSide && !o.otherCoopMember && id(o).equals(id)).toList();
            if(same.size()>1) {status="Ambiguous ingredient order: "+id;continue;}
            if(same.isEmpty()) {
                if(t.observed && t.missingSince>0 && now-t.missingSince>=2500) { state.orders.remove(id);save(); }
                else if(t.observed && t.missingSince==0) { t.missingSince=now;save(); }
                else {status="Waiting for order confirmation: "+id;}
                continue;
            }
            var o=same.getFirst();
            if(t.pendingClaim>0) {
                int received=held.getOrDefault(id,0)-t.claimBaseline;
                if(received>0 && received<=t.pendingClaim) {
                    t.claimed+=received;t.pendingClaim=0;save();
                } else if(now-t.claimAt<3500) continue;
            }
            if(Math.abs(o.unitPrice-t.price)>.051 || !ticketQuantityMatches(t,o.amount)) {status="Order changed externally: "+id;continue;}
            if(!t.observed || t.missingSince>0) {t.observed=true;t.missingSince=0;save();}
            var q=market.products.get(id);
            boolean outbid=q!=null && q.bestBid>t.price+.05 && now-t.at>30_000;
            boolean release=needed.getOrDefault(id,0)==0 || cheapInstant.contains(id) || !purchaseAllowed(id,q==null?Double.POSITIVE_INFINITY:q.bestBid+.1,market,cfg);
            if(o.claimable>0 && (release || outbid || o.filled>=o.amount)) {
                if(ScreenUtil.freeInventorySlots()*64L<o.claimable+64) return defer("Inventory space for "+id);
                t.pendingClaim=(int)o.claimable;t.claimBaseline=held.getOrDefault(id,0);t.claimAt=now;save();
                if(trader.craftCanClick() && ScreenUtil.clickOrderSlotByIndex(o.slot,o.itemName,false,0)) {
                    status="Claim "+id;nextAction=now+900;return true;
                }
            } else if((release || outbid) && o.claimable==0 && o.remaining()>0) {
                if(trader.craftCancel(o)) {
                    state.orders.remove(id);
                    save();
                    // The receipt confirms cancellation. Reuse the returned Orders menu
                    // for the next ingredient order while its counts and slots are fresh.
                    var refreshed = trader.craftBook();
                    if (refreshed == null) return true;
                    rows = refreshed;
                    if (rows.stream().anyMatch(row -> !row.sellSide && !row.otherCoopMember && id(row).equals(id))) {
                        nextAction = System.currentTimeMillis() + 1_000;
                        return true;
                    }
                    continue;
                }
                status="Releasing ingredient slot: "+id;return true;
            }
        }
        // Store partial inventory when no recipe can use it yet. The cell reservation is persisted before moving.
        var stagedIngredients = new HashSet<String>();
        for (var job : state.jobs) if (job.crafting && !job.produced) stagedIngredients.addAll(job.plan.materials().keySet());
        var toStore = owned.stream().filter(id -> inv.getOrDefault(id,0)>0 && !stagedIngredients.contains(id)
                && state.jobs.stream().noneMatch(job -> job.id().equals(id))).sorted().toList();
        if (!toStore.isEmpty()) {
            if (!menu.storage(state.page)) return defer("Cannot open Ender Chest for partial fills");
            for (String id : toStore) {
                if (!deposit(id)) {
                    CraftMenu.closeOwnMenu();
                    return defer("Storage unavailable for " + id);
                }
            }
            return true;
        }
        for (String id : needed.keySet()) {
            if (cfg.isBlocked(id, ItemNames.displayName(id)) && !NpcFlipper.isReservedItem(id)) {
                abandonFor(id, cfg, now);
                return true;
            }
        }
        var blockedPurchases = new ArrayList<String>();
        // Cheapest purchase first: an ingredient that can't be bought (a Garden mutation)
        // shows up before the expensive ones were paid for.
        // Buy orders first (they take time to fill), instant buys only once a craft's buy
        // orders are complete: no coins and no inventory tied up in half a craft, and the
        // order rows are known before anything is paid instantly.
        java.util.function.Predicate<String> instantInput = k -> cheapInstant.contains(k)
                || state.jobs.stream().anyMatch(j -> enabled(j,cfg) && j.plan.instant().contains(k));
        var purchaseOrder = new ArrayList<>(needed.entrySet());
        purchaseOrder.sort(Comparator.comparing((Map.Entry<String,Integer> e) -> instantInput.test(e.getKey()))
                .thenComparingDouble(e -> {
            var q = market.products.get(e.getKey());
            int n = Math.max(0, e.getValue() - held.getOrDefault(e.getKey(), 0));
            return q == null || q.bestBid <= 0 ? Double.MAX_VALUE : n * (q.bestBid + .1);
        }));
        var waitingForOrders = new HashSet<String>();
        for (var j : state.jobs) {
            if (!enabled(j,cfg) || j.parked || j.produced || j.listed || j.compactStarted) continue;
            boolean ordersOpen = j.plan.materials().keySet().stream().anyMatch(k -> !instantInput.test(k)
                    && held.getOrDefault(k,0) < needed.getOrDefault(k,0));
            if (ordersOpen) waitingForOrders.addAll(j.plan.materials().keySet());
        }
        for(var e:purchaseOrder) {
            String id=e.getKey();
            if (instantInput.test(id) && waitingForOrders.contains(id)
                    && state.jobs.stream().filter(j -> enabled(j,cfg) && !j.parked && j.plan.materials().containsKey(id))
                    .allMatch(j -> j.plan.materials().keySet().stream().anyMatch(k -> !instantInput.test(k)
                            && held.getOrDefault(k,0) < needed.getOrDefault(k,0)))) {
                continue;
            }
            int missing=e.getValue()-held.getOrDefault(id,0);
            if(missing<=0 || state.orders.containsKey(id) || state.instantTarget.containsKey(id)) continue;
            if(rows.stream().anyMatch(o->!o.otherCoopMember && !o.sellSide && id(o).equals(id))) continue;
            var q=market.products.get(id);
            if(q==null || q.bestBid<=0 || BazaarDailyLimit.reached() || BazaarLimits.sessionCapReached(cfg)) continue;
            boolean instant=cheapInstant.contains(id) || state.jobs.stream().anyMatch(j->enabled(j,cfg) && j.plan.instant().contains(id));
            double price=instant?q.instantCost(missing)/missing:q.bestBid+.1;
            if(!cfg.fitsCraftInvestment(price*missing) || !purchaseAllowed(id,price,missing,instant,market,cfg) || !Double.isFinite(price) || price*missing>Math.min(purse-cfg.reserveCoins,invest)
                    || price*missing>BazaarDailyLimit.remaining()-NpcFlipper.budgetReserve(market)) {
                blockedPurchases.add(id + " (price, profitability or budget)");
                continue;
            }
            if(instant) {
                if (instantRetryAt.getOrDefault(id, 0L) > now) continue;
                if(ScreenUtil.freeInventorySlots()*64L < missing+64) {
                    blockedPurchases.add(id + " (inventory space)");
                    continue;
                }
                boolean submitted=menu.instant(id,missing,price*missing,
                        () -> cfg.fitsCraftInvestment(price*missing) && purchaseAllowed(id,price,missing,instant,market,cfg), ()->{
                    state.instantTarget.put(id,e.getValue());state.instantAt.put(id,System.currentTimeMillis());
                    state.instantQty.put(id,missing);save();
                });
                if (!submitted) {
                    instantRetryAt.put(id, System.currentTimeMillis() + 60_000);
                    continue;
                }
            } else {
                if(BazaarLimits.countedOrders(rows)>=NpcFlipper.regularSlots(cfg.maxOrders)-normalSellReserve(rows,owned)) continue;
                if(trader.craftBuy(id,missing,price,
                        () -> cfg.fitsCraftInvestment(price*missing) && purchaseAllowed(id,price,missing,instant,market,cfg), ()->{state.orders.put(id,new Ticket(missing,price));save();})) {
                    var ticket=state.orders.get(id);
                    ticket.observed=true;save();
                }
            }
            status=(instant?"Instant buy ":"Buy order ")+id;nextAction=now+600;return true;
        }
        if (!blockedPurchases.isEmpty()) return defer("Ingredient purchases blocked: " + blockedPurchases);
        if (!state.instantTarget.isEmpty()) return defer("Waiting for instant-buy delivery " + state.instantTarget.keySet());
        return waitForOrders("Waiting for ingredient orders " + state.orders.keySet());
    }
    /**
     * Instant buys whose extra cost keeps every craft that needs them within
     * {@code craftInstaMaxLossPercent} of its profit. Cheapest premium first.
     */
    private Set<String> withinInstantBudget(Map<String,Integer> needed, Map<String,Integer> held,
                                            MarketData market, FlipperConfig cfg) {
        var premiums = new HashMap<String,Double>();
        for (var e : needed.entrySet()) {
            int missing = e.getValue() - held.getOrDefault(e.getKey(), 0);
            var q = market.products.get(e.getKey());
            if (missing <= 0 || q == null || q.bestBid <= 0) continue;
            double premium = q.instantCost(missing) - missing * (q.bestBid + .1);
            if (Double.isFinite(premium)) premiums.put(e.getKey(), Math.max(0, premium));
        }
        var used = new HashMap<Job,Double>();
        var chosen = new HashSet<String>();
        var ids = new ArrayList<>(premiums.keySet());
        ids.sort(Comparator.comparingDouble(premiums::get));
        for (String id : ids) {
            double premium = premiums.get(id);
            var users = state.jobs.stream().filter(j -> enabled(j,cfg) && !j.parked && !j.produced && !j.listed
                    && j.plan.materials().containsKey(id)).toList();
            if (users.isEmpty()) continue;
            boolean fits = true;
            for (var j : users) {
                double share = premium * j.plan.materials().get(id) / Math.max(1, needed.get(id));
                if (used.getOrDefault(j, 0.0) + share > cfg.craftInstaMaxLossPercent / 100 * Math.max(0, j.plan.profit())) {
                    fits = false;
                    break;
                }
            }
            if (!fits || !purchaseAllowed(id, market.products.get(id).instantCost(needed.get(id) - held.getOrDefault(id, 0))
                    / (needed.get(id) - held.getOrDefault(id, 0)), needed.get(id) - held.getOrDefault(id, 0), true, market, cfg)) continue;
            for (var j : users) used.merge(j, premium * j.plan.materials().get(id) / Math.max(1, needed.get(id)), Double::sum);
            chosen.add(id);
        }
        return chosen;
    }

    /** An ingredient that cannot be bought on the Bazaar: every craft that needs it is given up. */
    private void abandonFor(String material, FlipperConfig cfg, long now) {
        for (var j : List.copyOf(state.jobs)) {
            if (j.produced || j.listed || j.compactStarted || j.crafting || !j.plan.materials().containsKey(material)) continue;
            unavailable.put(j.id(), now + 24 * 3_600_000L);
            cfg.blockCraftRecipe(j.id());
            state.jobs.remove(j);
            System.out.println("[Craft] " + j.id() + " abgebrochen: " + material + " ist im Bazaar nicht kaufbar");
            com.coflnet.flipper.FlipperMod.message("\u00a76[Craft] \u00a7c" + j.plan.recipe().name()
                    + " dauerhaft gesperrt: \u00a7f" + ItemNames.displayName(material) + "\u00a7c ist nicht im Bazaar kaufbar."
                    + " \u00a77Gekaufte Zutaten bleiben in der Ender Chest.");
        }
        var stillNeeded = need(cfg).keySet();
        // Ingredients no craft needs any more are handed back: the bot stops owning those cells.
        state.storage.entrySet().removeIf(e -> !stillNeeded.contains(e.getValue().id())
                && state.jobs.stream().noneMatch(j -> j.id().equals(e.getValue().id())));
        nextPlan = 0;
        status = "Gave up crafts needing " + material;
        save();
    }

    private void queueMarketPlan(MarketData quotes, FlipperConfig cfg, long purse, double invest,
                                 List<ScreenUtil.GuiOrder> rows, long now) {
        var excluded = new HashSet<>(CraftMenu.inventory().keySet());
        excluded.addAll(owned);
        rows.forEach(row -> excluded.add(id(row)));
        unavailable.forEach((id,until) -> { if (until>now) excluded.add(id); });
        double cash = Math.max(0, Math.min(purse-cfg.reserveCoins,invest)-cashReserve());
        double daily = BazaarDailyLimit.remaining()-NpcFlipper.budgetReserve(quotes)-dailyReserve();
        int slots = freeSlots(cfg,rows);
        int inventorySlots = ScreenUtil.freeInventorySlots();
        int auctionSlots = Math.max(0,AhFlipperMod.freeCraftAuctionSlots()-(int)state.jobs.stream()
                .filter(j->!j.parked && j.plan.mode()==CraftPlanner.Mode.AUCTION).count());
        var tiers = ScreenUtil.sync(() -> CollectionTracker.tiers(Minecraft.getInstance()));
        if (tiers == null) return;
        var normal = trader.craftAlternatives(quotes,cash,excluded,slots);
        int reserve = Math.min(slots, craftReserve(cfg));
        planLog("Plane: Cash=" + ScreenUtil.formatCoins((long) cash) + " Tageslimit=" + ScreenUtil.formatCoins((long) daily)
                + " Order-Slots=" + slots + " Inventar=" + inventorySlots + " AH-Slots=" + auctionSlots);
        nextPlan = now+30_000;
        marketPlanStarted = now;
        marketPlan = Trader.analyze(() -> {
            var candidates = CraftPlanner.candidates(quotes,cfg,tiers,excluded,cash,inventorySlots,auctionSlots);
            return CraftPlanner.allocate(candidates,normal,quotes,cfg,cash,daily,slots,auctionSlots,reserve);
        }).exceptionally(error -> {
            System.out.println("[Craft] Market analysis failed: " + error.getMessage());
            return null;
        });
    }

    private boolean applyMarketPlan(CraftPlanner.Choice choice, FlipperConfig cfg, long purse, double invest,
                                    List<ScreenUtil.GuiOrder> rows) {
        var excluded = new HashSet<>(owned);
        excluded.addAll(CraftMenu.inventory().keySet());
        rows.forEach(row -> excluded.add(id(row)));
        // Materials are only off limits when another flip uses them: our own orders, items
        // the normal flipper holds for sale. Leftovers in the inventory (a stack of Soul String
        // from the last craft) are simply used, they used to block the recipe for good.
        var busyMaterials = new HashSet<>(owned);
        rows.forEach(row -> { if (!row.otherCoopMember) busyMaterials.add(id(row)); });
        busyMaterials.addAll(trader.normalTradeIds());
        int slots = freeSlots(cfg,rows);
        double cash = Math.max(0,Math.min(purse-cfg.reserveCoins,invest)-cashReserve());
        double daily = BazaarDailyLimit.remaining()-NpcFlipper.budgetReserve(trader.marketSnapshot())-dailyReserve();
        int auctionSlots = Math.max(0,AhFlipperMod.freeCraftAuctionSlots()-(int)state.jobs.stream()
                .filter(j -> !j.parked && j.plan.mode()==CraftPlanner.Mode.AUCTION).count());
        var sharedBuys = new HashSet<String>();
        int added = 0;
        for (var plan : choice.crafts()) {
            var job = new Job(plan);
            boolean auction = plan.mode()==CraftPlanner.Mode.AUCTION;
            var buys = plan.buys();
            buys.removeAll(sharedBuys);
            int requiredSlots = CraftPlanner.rows(buys.size(), auction);
            double volume = plan.cost() + (auction ? 0 : plan.gross());
            String skip = !enabled(job,cfg) ? "disabled"
                    : unavailable.getOrDefault(job.id(),0L)>System.currentTimeMillis() ? "recipe unavailable"
                    : cfg.isBlocked(job.id(),plan.recipe().name()) ? "blocked"
                    : excluded.contains(job.id()) ? "output already held or traded"
                    : !Collections.disjoint(busyMaterials,plan.materials().keySet()) ? "material used by another flip "
                            + plan.materials().keySet().stream().filter(busyMaterials::contains).toList()
                    : !cfg.fitsCraftInvestment(plan.cost()) ? "above max craft investment"
                    : plan.cost()>cash ? "not enough coins" : volume>daily ? "daily limit"
                    : requiredSlots>slots ? "needs " + requiredSlots + " order slots, " + slots + " free"
                    : auction && auctionSlots==0 ? "no AH slot" : null;
            if (skip != null) {
                if (requiredSlots > slots && skip.startsWith("needs ")) {
                    craftDemandAt = System.currentTimeMillis();
                    craftDemandRows = requiredSlots;
                }
                planLog("Plan " + job.id() + " verworfen: " + skip);
                continue;
            }
            slots -= requiredSlots;
            if (auction) auctionSlots--;
            cash -= plan.cost();
            daily -= volume;
            sharedBuys.addAll(buys);
            state.jobs.add(job);
            added++;
            craftDemandAt = 0;
            if (activeJobs(cfg) >= Math.max(1,cfg.craftParallel) || state.jobs.size() >= 6) break;
        }
        if (added == 0) return false;
        stocked = Set.of();
        save();
        status = "Checking recipes";
        return true;
    }

    static boolean ticketQuantityMatches(Ticket t,long shown) {
        return shown>0 && shown<=t.amount && shown>=t.amount-t.claimed;
    }
    private boolean purchaseAllowed(String id,double price,MarketData market,FlipperConfig cfg) {
        return purchaseAllowed(id,price,Integer.MAX_VALUE,false,market,cfg);
    }
    private boolean purchaseAllowed(String id,double price,int quantity,boolean instant,MarketData market,FlipperConfig cfg) {
        for(var j:state.jobs) {
            var p=j.plan;
            if(!enabled(j,cfg) || j.parked || j.produced || !p.materials().containsKey(id)) continue;
            if(!viable(j,id,price,quantity,instant,market,cfg)) return false;
        }
        return true;
    }
    private boolean viable(Job j,String id,double price,int quantity,boolean instant,MarketData market,FlipperConfig cfg) {
            var p=j.plan;
            double cost=0,base=0, wait=0;
            for(var e:p.materials().entrySet()) {
                String k=e.getKey();int n=e.getValue();var q=market.products.get(k);
                if(q==null || q.bestBid<=0) return false;
                base+=n*(q.bestBid+.1);
                boolean current = k.equals(id);
                boolean instantInput = p.instant().contains(k) || current && instant;
                if (current) {
                    int units = Math.min(n, quantity);
                    cost += units*price + (n-units)*(q.bestBid+.1);
                } else {
                    cost += instantInput ? q.instantCost(n) : n*(q.bestBid+.1);
                }
                if (!instantInput) wait=Math.max(wait,CraftPlanner.buyHours(market,k,n));
            }
            if (!cfg.fitsCraftInvestment(Math.max(cost, p.cost()))) return false;
            boolean ah=p.mode()==CraftPlanner.Mode.AUCTION;
            if(ah && AhFlipperMod.freeCraftAuctionSlots()==0) return false;
            var output=market.products.get(j.id());
            if(!ah && (output==null || output.bestAsk<=.1 || output.buyMovingWeek<=0)) return false;
            double n=p.recipe().count()*p.batches();
            var quote=ah?CraftPlanner.auctionQuote(j.id()):null;
            if(ah && quote==null) return false;
            double gross=ah?Math.min(p.gross(),quote.price()):(output.bestAsk-.1)*n;
            double net=gross*(1-(ah?AhFlipperMod.CONFIG.ahFeePercent:cfg.taxPercent)/100)-cost;
            double hours=wait+p.workHours()+(ah?n/(.3*quote.unitsPerHour()):168*n/(.6*output.buyMovingWeek));
            if(cost-base>(net+cost-base)*cfg.craftInstaMaxLossPercent/100+.01 ||
                    !CraftPlanner.qualifies(p.mode(),net,net/cost,net/hours,hours,cfg)) return false;
        return true;
    }
    private boolean reconcileStorage() {
        var contents = menu.scanStorage(state.page);
        if (contents == null) return false;
        scannedStorage.clear();
        scannedStorage.putAll(contents);
        for (var e : List.copyOf(state.storage.entrySet())) {
            var recorded = e.getValue();
            var present = contents.get(e.getKey());
            int actual = present != null && present.id.equals(recorded.id) ? present.quantity : 0;
            if (actual <= 0 || !recorded.transferring && actual != recorded.quantity
                    || recorded.transferring && actual > recorded.quantity) {
                // A manual edit to this cell invalidates ownership. Leave the chest contents alone.
                System.out.println("[Craft] Ender Chest cell " + e.getKey() + " changed, releasing " + recorded.id);
                state.storage.remove(e.getKey());
            } else {
                state.storage.put(e.getKey(), new Stored(recorded.id,actual));
            }
        }
        save();return true;
    }
    private boolean deposit(String id) {
        for(int moves=0;moves<36 && CraftMenu.inventory().getOrDefault(id,0)>0;moves++) {
            int pos=menu.emptyStorage(state.page,state.storage.keySet());
            if(pos<0) return false;
            int expected=menu.depositQuantity(state.page,id);
            if(expected<=0) return false;
            state.storage.put(pos,new Stored(id,expected,true));verifiedThisSession=false;save();
            boolean moved=menu.moveStorage(state.page,pos,id,true);
            // Wait for the server to confirm the stack instead of a fixed 160 ms.
            int n=-1;
            long until=System.currentTimeMillis()+1500;
            do {
                ScreenUtil.sleep(80);
                n=menu.stored(state.page,pos,id);
            } while(moved && n!=expected && System.currentTimeMillis()<until);
            if(!moved || n!=expected) {verifiedThisSession=false;return false;}
            scannedStorage.remove(pos);
            state.storage.put(pos,new Stored(id,n));verifiedThisSession=true;save();
        }
        status="Stored "+id;return true;
    }
    private boolean craftReadyJob(FlipperConfig cfg, Map<String,Integer> inventory, long now) {
        var stock = held();
        var ordered = new ArrayList<>(state.jobs);
        ordered.sort(Comparator.comparing((Job job) -> !job.crafting));
        for (var job : ordered) {
            if (!enabled(job,cfg) || !job.verified || job.produced || job.listed
                    || job.compactStarted || job.listingAttempt
                    || inventory.getOrDefault(job.id(),0) >= job.remaining) continue;
            var plan = job.plan;
            if (!hasIngredients(plan,stock)) {
                // Closing the server's crafting GUI can return ingredients in
                // several packets. Keep this batch staged while they arrive.
                if (job.crafting && System.currentTimeMillis() < job.retryAfter + 2_000) {
                    nextAction = job.retryAfter + 2_000;
                    return true;
                }
                continue;
            }
            if (plan.mode()==CraftPlanner.Mode.AUCTION && AhFlipperMod.freeCraftAuctionSlots()==0) continue;
            if (job.retryAfter > now) {
                if (job.crafting) {
                    nextAction = job.retryAfter;
                    return true;
                }
                continue;
            }
            if (!job.crafting) {
                job.crafting = true;
                save();
            }
            if (!hasIngredients(plan,inventory) && !withdrawIngredients(plan.materials())) {
                defer("Waiting for storage space or ingredients for " + job.id());
                nextAction = System.currentTimeMillis() + 2_000;
                return true;
            }
            boolean success;
            if (plan.mode()==CraftPlanner.Mode.COMPACTOR) {
                job.compactStarted=true;
                save();
                success=menu.compact(job.id(),job.remaining,plan.materials().keySet().iterator().next());
            } else {
                success=menu.craft(plan.recipe());
            }
            if (success) {
                job.produced=true;job.producedAt=System.currentTimeMillis();
                job.crafting=false;
                job.retryAfter=0;
            } else {
                job.retryAfter=System.currentTimeMillis()+3_000;
                nextAction=job.retryAfter;
            }
            save();
            status=(success?"Crafted ":"Waiting for craft ")+plan.recipe().name();
            System.out.println("[Craft] " + status);
            return true;
        }
        return false;
    }

    private static boolean hasIngredients(CraftPlanner.Plan plan, Map<String,Integer> stock) {
        return plan.materials().entrySet().stream().allMatch(entry -> stock.getOrDefault(entry.getKey(),0) >= entry.getValue());
    }

    private boolean withdrawIngredients(Map<String,Integer> required) {
        if (!reconcileStorage()) return false;
        verifiedThisSession = true;
        var inventory = CraftMenu.inventory();
        for (var entry : storageContents().entrySet()) {
            var stored = entry.getValue();
            String item = stored.id;
            if (inventory.getOrDefault(item,0) >= required.getOrDefault(item,0)) continue;
            int slot = entry.getKey();
            if (menu.stored(state.page,slot,item) != stored.quantity) {
                verifiedThisSession=false;
                return false;
            }
            scannedStorage.remove(slot);
            state.storage.put(slot,new Stored(item,stored.quantity,true));
            verifiedThisSession=false;
            save();
            if (!menu.moveStorage(state.page,slot,item,false)) return false;
            int left = menu.waitForStorageDecrease(state.page,slot,item,stored.quantity);
            if (left < 0) return false;
            if (left == 0) state.storage.remove(slot);
            else state.storage.put(slot,new Stored(item,left));
            verifiedThisSession=true;
            save();
            inventory=CraftMenu.inventory();
        }
        for (var entry : required.entrySet()) {
            if (inventory.getOrDefault(entry.getKey(),0) < entry.getValue()) return false;
        }
        return true;
    }
    private static final long PRODUCED_WAIT_MS = 15 * 60_000L;
    /**
     * Whether the craft may be listed at {@code price}. Before crafting the planned return must
     * hold. Once crafted the coins are spent: holding the item earns nothing, so it is listed as
     * long as it does not lose more than 5% of the cost, and after 15 minutes at any price above
     * a 15% loss (a short dip should not dump it, a falling market should not freeze it).
     */
    private boolean canList(Job job,double price) {
        double gross=price*job.plan.recipe().count()*job.plan.batches();
        var cfg=com.coflnet.flipper.FlipperMod.CONFIG;
        double cost=job.plan.cost();
        double net=gross*(1-cfg.taxPercent/100)-cost;
        if(net>=cost*cfg.craftMinRoiPercent/100
                && net>=(job.plan.mode()==CraftPlanner.Mode.COMPACTOR?20_000:100_000)) return true;
        if(!job.produced || price<=0) return false;
        if(job.producedAt==0) job.producedAt=System.currentTimeMillis();
        boolean waited=System.currentTimeMillis()-job.producedAt>=PRODUCED_WAIT_MS;
        return net>=-.05*cost || waited && net>=-.15*cost;
    }
    boolean canList(String id,double price) {
        return state.jobs.stream().filter(j->j.id().equals(id)).findFirst().map(j->canList(j,price)).orElse(false);
    }
    private boolean finish(Job j,List<ScreenUtil.GuiOrder> rows,MarketData market,Map<String,Integer> inv,long now) {
        boolean ah=j.plan.mode()==CraftPlanner.Mode.AUCTION;
        var offers=rows.stream().filter(o->!o.otherCoopMember && o.sellSide && id(o).equals(j.id())).toList();
        if(offers.size()>1) return defer("Ambiguous craft sell offer: "+j.id());
        if(!offers.isEmpty()) {
            var o=offers.getFirst();
            if(!j.listed) {j.listed=true;j.listingAttempt=false;save();}
            if(o.coinsClaimable && trader.craftCanClick() && ScreenUtil.clickOrderSlotByIndex(o.slot,o.itemName,true,0)) {
                status="Claim sale "+j.id();return true;
            }
            var q=market.products.get(j.id());
            if(o.remaining()>0 && q!=null && canList(j,q.bestAsk-.1) && q.bestAsk<o.unitPrice-.11 && now-j.lastRepriceAt>=90_000 && ScreenUtil.freeInventorySlots()*64L>o.remaining()) {
                if(trader.craftCancel(o)) {
                    j.remaining=(int)o.remaining();j.listed=false;j.listingAttempt=false;j.retryAfter=0;j.lastRepriceAt=now;save();
                }
                return true;
            }
            return false;
        }
        if(j.listed) {state.jobs.remove(j);save();status="Sold "+j.id();return true;}
        int have=inv.getOrDefault(j.id(),0);
        if(have<j.remaining) {
            long since=missingOutputSince.computeIfAbsent(j.id(),k->now);
            if(now-since>=ORPHAN_OUTPUT_MS) {
                // Neither in the inventory nor an own sell offer for minutes: listed or sold outside
                // the bot (by hand, ...). Waiting longer would block every new craft flip.
                System.out.println("[Craft] "+j.id()+": weder im Inventar ("+have+"/"+j.remaining
                        +") noch als eigene Sell Offer - außerhalb des Bots eingestellt/verkauft, Job beendet");
                missingOutputSince.remove(j.id());
                state.jobs.remove(j);save();nextPlan=0;status="Dropped "+j.id();return true;
            }
            return defer("Awaiting listing receipt: "+j.id()+" ("+have+"/"+j.remaining+" im Inventar)");
        }
        missingOutputSince.remove(j.id());
        if(ah && AhFlipperMod.freeCraftAuctionSlots()<=0) return defer("Waiting for free AH slot");
        var quote=market.products.get(j.id());
        if(!ah && (quote==null || !canList(j,quote.bestAsk-.1))) return defer("Craft sale below minimum: "+j.id()
                +" (best offer "+(quote==null?"-":ScreenUtil.formatCoins((long)quote.bestAsk))+", cost "
                +ScreenUtil.formatCoins((long)j.plan.cost())+")");
        if(!ah && BazaarLimits.countedOrders(rows)>=NpcFlipper.regularSlots(com.coflnet.flipper.FlipperMod.CONFIG.maxOrders)) {
            if(trader.craftFreeSlot(rows,j.id())) {status="Freed order slot for "+j.id();return true;}
            return defer("All order slots used, waiting to list "+j.id());
        }
        if(j.listingAttempt && now<j.retryAfter) return false;
        j.listingAttempt=true;j.retryAfter=now+30_000;save();
        if(ah) {
            if(AhFlipperMod.listCrafted(j.id(),j.plan.recipe().name(),(long)j.plan.gross(),(long)j.plan.cost())) {
                state.jobs.remove(j);save();
            }
        } else {
            var trade=new Trade();
            trade.productId=j.id();trade.displayName=ItemNames.displayName(j.id());trade.qty=j.remaining;
            trade.buyPrice=j.plan.cost()/(j.plan.recipe().count()*j.plan.batches());
            trade.sellPrice=j.plan.gross()/(j.plan.recipe().count()*j.plan.batches());
            if(trader.craftSell(trade,market)) {j.listed=true;j.listingAttempt=false;save();}
        }
        status="Listing "+j.id();return true;
    }
}
