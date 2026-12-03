package com.coflnet.flipper.trading;

import com.coflnet.flipper.FlipperConfig;
import com.coflnet.flipper.analysis.FlipAnalyzer;
import com.coflnet.flipper.data.MarketData;
import com.coflnet.ahflipper.AhFlipperMod;
import com.coflnet.ahflipper.AhItem;
import com.coflnet.ahflipper.AhMarketData;
import com.coflnet.ahflipper.AhValuation;
import com.google.gson.Gson;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;

final class CraftPlanner {
    enum Mode { BAZAAR, AUCTION, COMPACTOR }
    record Recipe(String output, String name, int count, String requirement, String[] grid) {
        Map<String,Integer> ingredients(int batches) {
            var amounts = new TreeMap<String,Integer>();
            for (String cell : grid) {
                if (cell.isEmpty()) continue;
                int colon = cell.lastIndexOf(':');
                amounts.merge(cell.substring(0,colon), batches * Integer.parseInt(cell.substring(colon+1)), Integer::sum);
            }
            return amounts;
        }
        boolean unlocked(Map<String,Integer> tiers) {
            if (requirement.isBlank()) return true;
            String value = requirement.replaceFirst("^Requires:? ", "");
            int space = value.lastIndexOf(' ');
            if (space <= 0) return false;
            int tier = List.of("", "I","II","III","IV","V","VI","VII","VIII","IX","X","XI","XII").indexOf(value.substring(space+1));
            String key = value.substring(0,space).toUpperCase(Locale.ROOT).replace(' ','_');
            return tier > 0 && tiers.getOrDefault(key,0) >= tier;
        }
    }
    record Plan(Recipe recipe, Mode mode, int batches, Map<String,Integer> materials, Set<String> instant,
                double cost, double gross, double profit, double roi, double sellHours, double workHours, double hourly) {
        Set<String> buys() { var ids = new HashSet<>(materials.keySet()); ids.removeAll(instant); return ids; }
        double score() { return weighted(hourly,roi); }
    }
    record AuctionQuote(double price, double unitsPerHour,long updated) {}
    private static volatile Map<String,AuctionQuote> auctions = Map.of();
    private static volatile CompletableFuture<Void> refresh;
    private static long refreshed;
    private static final List<Recipe> recipes = readRecipes();
    private static final Set<String> COMPACT = Set.of("ENCHANTED_GOLD_BLOCK","ENCHANTED_SAND");
    private static List<Recipe> readRecipes() {
        try (var in = CraftPlanner.class.getResourceAsStream("/assets/coflmod/craft-recipes.json");
             var reader = new InputStreamReader(Objects.requireNonNull(in), StandardCharsets.UTF_8)) {
            return List.of(new Gson().fromJson(reader, Recipe[].class));
        } catch (Exception e) { throw new IllegalStateException("Craft recipe catalog",e); }
    }
    // Quotes of clean fresh crafts use the same valuation as the AH listing worker.
    static synchronized void refreshAuctions(MarketData market, Map<String,Integer> tiers, double bankroll) {
        if (refresh != null && !refresh.isDone() || System.currentTimeMillis()-refreshed < 180_000) return;
        refreshed = System.currentTimeMillis();
        refresh = CompletableFuture.runAsync(() -> {
            var quotes = new HashMap<String,AuctionQuote>();
            var summary = AhMarketData.market();
            var cheap = new HashMap<Recipe,Double>();
            for (Recipe r : recipes) {
                var hint = summary.get(r.output);
                if (hint == null || market.products.containsKey(r.output) || !r.unlocked(tiers) || r.count != 1) continue;
                double cost = 0;
                for (var entry : r.ingredients(1).entrySet()) {
                    var q = market.products.get(entry.getKey());
                    if (q == null || q.bestBid <= 0) { cost = Double.POSITIVE_INFINITY; break; }
                    cost += (q.bestBid + .1)*entry.getValue();
                }
                if (cost < bankroll && hint.value()-cost >= 2_000_000) cheap.put(r,cost);
            }
            var candidates = new ArrayList<>(cheap.keySet());
            candidates.sort(Comparator.comparingDouble((Recipe r) ->
                    (summary.get(r.output).value()-cheap.get(r))*summary.get(r.output).volume).reversed());
            for (Recipe r : candidates.stream().limit(40).toList()) {
                AhItem clean = new AhItem();
                clean.tag = r.output;
                clean.displayName = r.name;
                var valuation = AhValuation.estimate(clean,"");
                if (valuation.estimated-cheap.get(r) < 2_000_000) continue;
                var sold = AhMarketData.sold(r.output);
                if (sold == null) continue;
                long cutoff = System.currentTimeMillis()-48L*3_600_000;
                var cleanSales = sold.stream().filter(s -> s.bin && s.count == 1 && s.end >= cutoff
                        && s.enchants.isEmpty() && s.price > 0 && s.nbt.keySet().stream()
                        .allMatch(Set.of("uid","uuid","color","cc")::contains)).map(s -> s.price).sorted().toList();
                if (cleanSales.isEmpty()) continue;
                double price = Math.min(valuation.estimated, cleanSales.get((cleanSales.size()-1)/2));
                quotes.put(r.output, new AuctionQuote(price, cleanSales.size()/48.0,System.currentTimeMillis()));
                var usable=new HashMap<>(auctions);
                usable.put(r.output,quotes.get(r.output));
                auctions=Map.copyOf(usable);
            }
            auctions = Map.copyOf(quotes);
        });
    }

    /**
     * Order rows a craft needs: its ingredient buy orders. The Bazaar sell offer takes the row
     * of the last buy order, which is filled before the craft can be listed (one row if every
     * ingredient is bought instantly). AH crafts sell outside the Bazaar.
     */
    static int rows(int buyOrders, boolean auction) {
        return auction ? buyOrders : Math.max(1, buyOrders);
    }

    static AuctionQuote auctionQuote(String id) {
        var quote=auctions.get(id);
        return quote!=null && System.currentTimeMillis()-quote.updated()<600_000 ? quote : null;
    }
    /** Craft vs normal flip weight from the settings (1 = neutral). */
    static double craftWeight(FlipperConfig cfg) {
        return Double.isFinite(cfg.craftWeight) && cfg.craftWeight > 0 ? cfg.craftWeight : 1;
    }
    static double weighted(double hourly, double roi) { return FlipAnalyzer.portfolioScore(hourly,roi); }
    static double buyHours(MarketData data, String id, int quantity) {
        var q = data.products.get(id);
        return q == null || q.sellMovingWeek <= 0 ? Double.POSITIVE_INFINITY : quantity*168/(.6*q.sellMovingWeek);
    }
    static boolean qualifies(Mode mode, double net, double roi, double hourly, double hours, FlipperConfig cfg) {
        // All limits come from the settings (in-game sliders); only a loss is never accepted.
        double floor = switch(mode) {
            case BAZAAR -> cfg.craftMinProfitMillions*1_000_000;
            case AUCTION -> cfg.craftAuctionMinProfitMillions*1_000_000;
            case COMPACTOR -> 20_000;
        };
        return Double.isFinite(hourly) && net > 0 && net >= floor && roi >= cfg.craftMinRoiPercent/100
                && hourly >= cfg.craftMinHourlyMillions*1_000_000
                && hours <= cfg.craftMaxHours;
    }
    static boolean preferCheapInstant(MarketData.Product quote, int quantity) {
        if (quote == null || quantity <= 0 || quote.bestBid <= 0) return false;
        double orderCost = (quote.bestBid + .1) * quantity;
        return orderCost <= 1_000_000 && quote.instantCost(quantity) - orderCost <= 250_000;
    }

    /**
     * Materials bought instantly while the extra cost of all of them stays within {@code budget}
     * (a share of the craft's profit): saves order rows and waiting. Cheapest premium first.
     */
    static int instantMask(MarketData data, List<String> keys, Map<String,Integer> inputs, double budget) {
        var order = new ArrayList<Integer>();
        var premium = new double[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            var q = data.products.get(keys.get(i));
            int n = inputs.get(keys.get(i));
            premium[i] = q == null ? Double.POSITIVE_INFINITY : q.instantCost(n) - n*(q.bestBid+.1);
            order.add(i);
        }
        order.sort(Comparator.comparingDouble(i -> premium[i]));
        int mask = 0;
        double used = 0;
        for (int i : order) {
            if (!Double.isFinite(premium[i]) || used + Math.max(0, premium[i]) > budget) break;
            used += Math.max(0, premium[i]);
            mask |= 1 << i;
        }
        return mask;
    }

    static List<List<Plan>> candidates(MarketData data, FlipperConfig cfg, Map<String,Integer> tiers,
                                       Set<String> excluded, double bankroll, int inventory, int ahSlots) {
        if (cfg.craftFlipping && cfg.craftAuction) refreshAuctions(data,tiers,bankroll);
        Map<String,List<Plan>> groups = new HashMap<>();
        for (Recipe recipe : recipes) {
            if (!recipe.unlocked(tiers) || excluded.contains(recipe.output) || cfg.isBlocked(recipe.output,recipe.name)
                    || cfg.craftRecipeBlocked(recipe.output)) continue;
            var target = data.products.get(recipe.output);
            var ah = auctionQuote(recipe.output);
            boolean auction = target == null;
            if (auction && (ah == null || !cfg.craftAuction || ahSlots == 0 || recipe.count != 1)) continue;
            if (!auction && (target.bestAsk <= .1 || target.buyMovingWeek <= 0)) continue;
            var unit = recipe.ingredients(1);
            if (unit.keySet().stream().anyMatch(k -> excluded.contains(k) || k.equals(recipe.output)
                    || cfg.isBlocked(k,k) || !data.products.containsKey(k) || data.products.get(k).bestBid <= 0)) continue;
            for (Mode mode : Mode.values()) {
                if (mode == Mode.COMPACTOR ? !cfg.compactorFlipping || !COMPACT.contains(recipe.output)
                        : !cfg.craftFlipping || (mode == Mode.AUCTION) != auction) continue;
                int maxBatch = mode == Mode.COMPACTOR ? Math.min(126, Math.max(0,inventory-2)*64 /
                        unit.values().stream().mapToInt(Integer::intValue).sum()) : 1;
                if (maxBatch <= 0) continue;
                var inputs = recipe.ingredients(maxBatch);
                var keys = List.copyOf(inputs.keySet());
                double gross = recipe.count * maxBatch * (auction ? ah.price : target.bestAsk-.1);
                double revenue = gross*(1-(auction ? AhFlipperMod.CONFIG.ahFeePercent : cfg.taxPercent)/100);
                double sellHours = auction ? recipe.count/(.3*ah.unitsPerHour) : recipe.count*maxBatch*168/(.6*target.buyMovingWeek);
                double base = 0;
                for (String id : keys) base += inputs.get(id)*(data.products.get(id).bestBid+.1);
                if (base > bankroll || revenue <= base) continue;
                int cheapMask = 0;
                for (int i = 0; i < keys.size(); i++) {
                    String id = keys.get(i);
                    if (preferCheapInstant(data.products.get(id), inputs.get(id))) cheapMask |= 1 << i;
                }
                cheapMask |= instantMask(data, keys, inputs, cfg.craftInstaMaxLossPercent/100*(revenue-base));
                Map<Integer, Plan> variants = new HashMap<>();
                for (int mask=0; mask < (1<<keys.size()); mask++) {
                    var instant = new HashSet<String>();
                    double cost = base, wait = 0;
                    for (int i=0; i<keys.size(); i++) {
                        String id = keys.get(i);
                        var q = data.products.get(id);
                        int n = inputs.get(id);
                        if ((mask & (1<<i)) != 0) {
                            cost += q.instantCost(n) - n*(q.bestBid+.1);
                            instant.add(id);
                        } else wait = Math.max(wait,buyHours(data,id,n));
                    }
                    double work = (mode == Mode.COMPACTOR ? 13 : 20)/3600.0;
                    double hours = wait + work + sellHours, net = revenue-cost, hourly = net/hours, roi = net/cost;
                    if (cost > bankroll || !cfg.fitsCraftInvestment(cost) || cost-base > cfg.craftInstaMaxLossPercent/100*(revenue-base)+.01
                            || !qualifies(mode,net,roi,hourly,hours,cfg)) continue;
                    variants.put(mask, new Plan(recipe,mode,maxBatch,
                            inputs,Set.copyOf(instant),cost,gross,net,roi,sellHours,work,hourly));
                }
                for (var entry : variants.entrySet()) {
                    int remainingCheap = cheapMask & ~entry.getKey();
                    boolean redundant = false;
                    for (int bit = remainingCheap; bit != 0; bit &= bit - 1) {
                        if (variants.containsKey(entry.getKey() | Integer.lowestOneBit(bit))) {
                            redundant = true;
                            break;
                        }
                    }
                    if (!redundant) groups.computeIfAbsent(recipe.output,k -> new ArrayList<>()).add(entry.getValue());
                }
            }
        }
        for (var group : groups.values()) group.sort(Comparator.comparingDouble(Plan::score).reversed());
        return groups.values().stream().sorted(Comparator.comparingDouble((List<Plan> p)->p.getFirst().score()).reversed())
                .limit(5).toList();
    }

    record Choice(List<Plan> crafts, double score) {}
    static Choice allocate(List<List<Plan>> groups, List<FlipAnalyzer.FlipPlan> normal, MarketData market,
                           FlipperConfig cfg, double cash, double daily, int slots, int ahSlots) {
        return allocate(groups,normal,market,cfg,cash,daily,slots,ahSlots,0);
    }
    /**
     * {@code craftRows}: rows kept for crafts. Normal flips may not use them, so a craft that
     * qualifies on its own is not pushed out by a normal flip with a slightly better score.
     */
    static Choice allocate(List<List<Plan>> groups, List<FlipAnalyzer.FlipPlan> normal, MarketData market,
                           FlipperConfig cfg, double cash, double daily, int slots, int ahSlots, int craftRows) {
        // Bound planning latency when many recipes have up to 512 instant-buy combinations.
        long deadline=System.nanoTime()+450_000_000L;
        return choose(groups,0,new ArrayList<>(),normal,market,cfg,cash,daily,slots,ahSlots,deadline,slots,craftRows);
    }
    private static Choice choose(List<List<Plan>> groups, int index, List<Plan> selected,
                                 List<FlipAnalyzer.FlipPlan> normal, MarketData market, FlipperConfig cfg,
                                 double cash, double daily, int slots, int ahSlots,long deadline,
                                 int startSlots, int craftRows) {
        if (slots < 0 || cash < 0 || daily < 0 || ahSlots < 0) return new Choice(List.of(),-1);
        if (index < groups.size() && System.nanoTime()<deadline) {
            Choice best = choose(groups,index+1,selected,normal,market,cfg,cash,daily,slots,ahSlots,deadline,startSlots,craftRows);
            var seen = new HashSet<String>();
            for (Plan p : groups.get(index)) {
                if (System.nanoTime()>=deadline) break;
                if (!seen.add(p.mode+"|"+p.buys())) continue;
                var previousBuys = new HashSet<String>();
                for (Plan s : selected) previousBuys.addAll(s.buys());
                if (selected.stream().anyMatch(s -> s.materials.containsKey(p.recipe.output)
                        || p.materials.containsKey(s.recipe.output)
                        || !Collections.disjoint(s.buys(),p.instant) || !Collections.disjoint(s.instant,p.buys()))) continue;
                var buys = p.buys(); buys.removeAll(previousBuys);
                selected.add(p);
                Choice next = choose(groups,index+1,selected,normal,market,cfg,cash-p.cost,
                        daily-p.cost-(p.mode == Mode.AUCTION ? 0 : p.gross),
                        slots-rows(buys.size(),p.mode == Mode.AUCTION), ahSlots-(p.mode == Mode.AUCTION ? 1 : 0),deadline,
                        startSlots,craftRows);
                selected.removeLast();
                if (next.score > best.score) best=next;
            }
            return best;
        }
        var totals = new HashMap<String,Integer>();
        var ids = new HashSet<String>();
        for (Plan p : selected) {
            ids.add(p.recipe.output);
            ids.addAll(p.materials.keySet());
            for (String id : p.buys()) totals.merge(id,p.materials.get(id),Integer::sum);
        }
        double score=0;
        for (Plan p : selected) {
            double wait=p.buys().stream().mapToDouble(id -> buyHours(market,id,totals.get(id))).max().orElse(0);
            double hours=wait+p.sellHours+p.workHours;
            if (!qualifies(p.mode,p.profit,p.roi,p.profit/hours,hours,cfg)) return new Choice(List.of(),-1);
            score+=craftWeight(cfg)*weighted(p.profit/hours,p.roi);
        }
        // Rows kept for crafts that the chosen crafts did not use stay out of reach of normal flips.
        slots -= Math.max(0, craftRows - (startSlots - slots));
        for (var n : normal) {
            if(slots<2) break;
            if(ids.contains(n.productId) || n.stake>cash || n.qty*(n.buyPrice+n.sellPrice)>daily) continue;
            score+=weighted(n.coinsPerHour,n.marginPercent/100);
            slots-=2; cash-=n.stake; daily-=n.qty*(n.buyPrice+n.sellPrice);
        }
        return new Choice(List.copyOf(selected),score);
    }
}
