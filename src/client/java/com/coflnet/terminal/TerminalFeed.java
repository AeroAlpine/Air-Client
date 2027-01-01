package com.coflnet.terminal;

import com.coflnet.ahflipper.AhMarketData;
import com.coflnet.flipper.analysis.MarketService;
import com.coflnet.flipper.data.BazaarApi;
import com.coflnet.flipper.data.ItemNames;
import com.coflnet.flipper.data.MarketData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Read-only terminal feed. The screen drives tick on the client thread. Workers build
 * immutable results, with at most one outstanding request per venue and one for history.
 * Closing the screen stops scheduling work and retains the session's last good data.
 */
public final class TerminalFeed implements TerminalSource {
    public record Level(double price, long quantity) {}
    public record Quote(String id, String name, boolean auction, double price, double bid, double ask,
                        double volume, double reference, List<Level> bids, List<Level> asks) {}
    public record Point(long time, double price, double volume, double low, double high) {
        public Point(long time, double price, double volume) {
            this(time, price, volume, price, price);
        }
    }
    public record Snapshot(List<Quote> quotes, long bazaarAt, long auctionAt, boolean loading, String status) {}

    private static final long WEEK = 7L * 24 * 3_600_000;
    private static final long BAZAAR_INTERVAL = 30_000, AUCTION_INTERVAL = 60_000;
    private static final class Live {
        static final TerminalFeed INSTANCE = new TerminalFeed(() -> {
            // Reuse a fresh feed if another screen/module already requested it.
            MarketData current = MarketService.market();
            if (current != null && System.currentTimeMillis() - current.lastUpdated < BAZAAR_INTERVAL)
                return current;
            return BazaarApi.fetch();
        }, AhMarketData::marketSnapshot, AhMarketData::weeklyPrices,
                id -> AhMarketData.soldForInvestment(id, 1), task -> Thread.ofVirtual().name("air-terminal").start(task));
    }

    public static TerminalFeed live() { return Live.INSTANCE; }

    private record Batch(long at, List<Quote> quotes, boolean stale) {}
    private record Series(long requestedAt, String source, List<Point> points) {}
    private final class Venue {
        final long interval;
        final Supplier<Batch> fetch;
        Batch last = new Batch(0, List.of(), false);
        long requestedAt;
        boolean refresh;
        boolean failed;
        CompletableFuture<Batch> pending;

        Venue(long interval, Supplier<Batch> fetch) {
            this.interval = interval;
            this.fetch = fetch;
        }

        boolean poll(long now) {
            if (pending != null) {
                if (!pending.isDone()) return false;
                Batch incoming = pending.join();
                pending = null;
                failed = incoming == null || incoming.quotes().isEmpty() || incoming.at() <= 0
                        || incoming.at() > now + 60_000 || incoming.at() < last.at();
                if (!failed) {
                    last = incoming;
                    failed = incoming.stale();
                }
                return true;
            }
            if (requestedAt > 0 && now - requestedAt < (refresh ? 10_000 : interval)) return false;
            requestedAt = now;
            refresh = false;
            pending = CompletableFuture.supplyAsync(fetch, executor).exceptionally(e -> null);
            return true;
        }

        void requestRefresh() {
            // Manual refresh never bypasses an in-flight request or the minimum spacing.
            if (pending == null) refresh = true;
        }
    }

    private final Venue bazaar, auction;
    private final Function<String, List<AhMarketData.PriceSample>> prices;
    private final Function<String, List<AhMarketData.Sold>> sold;
    private final Executor executor;
    private final Map<String, Double> opening = new HashMap<>();
    private final Map<String, Quote> book = new LinkedHashMap<>();
    private Snapshot snapshot = new Snapshot(List.of(), 0, 0, true, "Connecting");

    private final LinkedHashMap<String, Series> history = new LinkedHashMap<>(64, 0.75f, true);
    private final LinkedHashMap<String, List<Point>> local = new LinkedHashMap<>(64, 0.75f, true);
    private String selected = "", fetching = "";
    private long selectedAt;
    private CompletableFuture<Series> chart;

    TerminalFeed(Supplier<MarketData> bz, Supplier<AhMarketData.MarketSnapshot> ah,
                 Function<String, List<AhMarketData.PriceSample>> prices,
                 Function<String, List<AhMarketData.Sold>> sold, Executor executor) {
        this.executor = executor;
        this.prices = prices;
        this.sold = sold;
        bazaar = new Venue(BAZAAR_INTERVAL, () -> bazaarQuotes(bz.get()));
        auction = new Venue(AUCTION_INTERVAL, () -> auctionQuotes(ah.get()));
    }

    @Override public Snapshot snapshot() { return snapshot; }
    @Override public void refresh() {
        bazaar.requestRefresh();
        auction.requestRefresh();
    }

    @Override public void tick(String selectedId) { tick(selectedId, System.currentTimeMillis()); }

    void tick(String selectedId, long now) {
        boolean bazaarChanged = bazaar.poll(now);
        boolean auctionChanged = auction.poll(now);
        if (bazaarChanged || auctionChanged) publish();
        if (selectedId == null) selectedId = "";
        if (!selected.equals(selectedId)) {
            selected = selectedId;
            selectedAt = now;
        }
        if (chart != null && chart.isDone()) {
            Series result = chart.join();
            chart = null;
            // Keep the last valid series through a temporary provider outage.
            if (!result.points().isEmpty() || !history.containsKey(fetching))
                history.put(fetching, result);
            else {
                Series old = history.get(fetching);
                history.put(fetching, new Series(now, old.source(), old.points()));
            }
            if (history.size() > 64) history.pollFirstEntry();
        }
        Quote q = book.get(selected);
        if (q == null) return;
        if (!q.auction()) observe(q);
        if (chart != null || now - selectedAt < 350) return;
        Series cached = history.get(selected);
        if (cached != null && now - cached.requestedAt() < (cached.points().isEmpty() ? 60_000 : 600_000)) return;
        fetching = q.id();
        chart = CompletableFuture.supplyAsync(() -> loadHistory(q, now), executor)
                .exceptionally(e -> new Series(now, "Unavailable", List.of()));
    }

    private void publish() {
        boolean loading = bazaar.pending != null || auction.pending != null;
        String status = bazaar.failed && auction.failed ? "Offline" : bazaar.failed ? "BZ unavailable"
                : auction.failed ? "AH unavailable" : loading ? "Updating" : "Ready";
        book.clear();
        for (Quote q : bazaar.last.quotes()) book.put(q.id(), q);
        for (Quote q : auction.last.quotes()) book.putIfAbsent(q.id(), q);
        snapshot = new Snapshot(List.copyOf(book.values()), bazaar.last.at(), auction.last.at(), loading, status);
    }

    private Batch bazaarQuotes(MarketData data) {
        if (data == null) return null;
        List<Quote> quotes = new ArrayList<>();
        data.products.forEach((id, p) -> {
            double bid = price(p.bestBid), ask = price(p.bestAsk);
            double last = ask > 0 ? ask : bid;
            if (id.isBlank() || last == 0) return;
            // The first observation stays fixed for the session, including after a reconnect.
            double reference = opening.computeIfAbsent(id, key -> last);
            var bids = p.bids.stream().filter(b -> price(b.price()) > 0 && b.quantity() > 0)
                    .map(b -> new Level(b.price(), b.quantity())).toList();
            var asks = p.asks.stream().filter(a -> price(a.price()) > 0 && a.quantity() > 0)
                    .map(a -> new Level(a.price(), a.quantity())).toList();
            quotes.add(new Quote(id, ItemNames.displayName(id), false, last, bid, ask,
                    volume(p.sellMovingWeek) + volume(p.buyMovingWeek), reference, bids, asks));
        });
        return new Batch(data.lastUpdated, List.copyOf(quotes), false);
    }

    private static Batch auctionQuotes(AhMarketData.MarketSnapshot data) {
        var knownBazaar = ItemNames.allProducts();
        List<Quote> quotes = new ArrayList<>();
        data.entries().forEach((id, e) -> {
            if (id.isBlank() || knownBazaar.containsKey(id) || price(e.now) == 0) return;
            quotes.add(new Quote(id, ItemNames.displayName(id), true, e.now, 0, 0, volume(e.volume),
                    price(e.recent), List.of(), List.of()));
        });
        return new Batch(data.at(), List.copyOf(quotes), data.stale());
    }

    // Reject malformed quotes and absurd magnitudes before any chart or ratio arithmetic.
    private static double price(double value) { return value > 0 && value <= 1e15 ? value : 0; }
    private static double volume(double value) { return value > 0 && value <= Long.MAX_VALUE ? value : 0; }

    private void observe(Quote q) {
        List<Point> points = local.getOrDefault(q.id(), List.of());
        if (!points.isEmpty() && points.getLast().time() >= snapshot.bazaarAt()) return;
        var next = new ArrayList<>(points);
        next.add(new Point(snapshot.bazaarAt(), q.price(), 0));
        if (next.size() > 256) next.removeFirst();
        local.put(q.id(), List.copyOf(next));
        if (local.size() > 64) local.pollFirstEntry();
    }

    private Series loadHistory(Quote q, long now) {
        var points = new TreeMap<Long, Point>();
        for (var s : prices.apply(q.id())) {
            double avg = price(s.average()), low = price(s.min()), high = price(s.max());
            if (s.time() < now - WEEK || s.time() > now || avg == 0) continue;
            points.put(s.time(), new Point(s.time(), avg, volume(s.volume()),
                    low > 0 && low <= avg ? low : avg, high >= avg ? high : avg));
        }
        if (!points.isEmpty()) return new Series(now, "SkyCofl avg", List.copyOf(points.values()));
        if (q.auction()) {
            List<AhMarketData.Sold> sales = sold.apply(q.id());
            if (sales != null) for (var trade : sales) {
                if (trade.end < now - WEEK || trade.end > now || trade.count < 1) continue;
                double unit = price((double) trade.price / trade.count);
                if (unit > 0) points.put(trade.end, new Point(trade.end, unit, trade.count));
            }
            if (!points.isEmpty()) return new Series(now, "Sold / unit", List.copyOf(points.values()));
        }
        return new Series(now, "Unavailable", List.of());
    }

    /** Never splice live asks into a provider's interval averages or per-unit sale prices. */
    @Override public List<Point> history(String id) {
        Series result = history.get(id);
        if (result != null && !result.points().isEmpty()) return result.points();
        return local.getOrDefault(id, List.of());
    }

    @Override public String historySource(String id) {
        Series result = history.get(id);
        if (result != null && !result.points().isEmpty()) return result.source();
        List<Point> samples = local.get(id);
        if (samples != null && (result != null || samples.size() > 1)) return "Local quotes";
        return result == null ? "Loading" : "Unavailable";
    }
}
