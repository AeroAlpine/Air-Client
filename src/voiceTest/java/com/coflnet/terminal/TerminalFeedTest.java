package com.coflnet.terminal;

import com.coflnet.ahflipper.AhMarketData;
import com.coflnet.flipper.data.MarketData;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic clock and executor. No API credentials, network or game needed. */
public final class TerminalFeedTest {
    private static void check(boolean value, String test) {
        if (!value) throw new AssertionError(test);
    }

    private static MarketData bazaar(long time, double ask) {
        var data = new MarketData();
        data.lastUpdated = time;
        var item = new MarketData.Product();
        item.bestBid = 42;
        item.bestAsk = ask;
        item.bids = List.of(new MarketData.Product.Bid(42, 17), new MarketData.Product.Bid(41, 5),
                new MarketData.Product.Bid(Double.NaN, 1));
        item.asks = List.of(new MarketData.Product.Ask(ask, 20), new MarketData.Product.Ask(48, 0));
        item.buyMovingWeek = 110;
        item.sellMovingWeek = 80;
        data.products.put("TEST_BZ", item);
        return data;
    }

    public static void main(String[] args) {
        final long start = 1_800_000_000_000L;
        var jobs = new ArrayDeque<Runnable>();
        var requests = new AtomicInteger();
        var candles = new AtomicInteger();
        var ah = new AhMarketData.MarketEntry();
        ah.now = 600;
        ah.recent = 500;
        var feed = new TerminalFeed(
                () -> switch (requests.getAndIncrement()) {
                    case 0 -> bazaar(start, 45.5);
                    case 1 -> bazaar(start + 30_000, 47);
                    case 2 -> bazaar(start - 100, 44);
                    default -> null;
                },
                () -> new AhMarketData.MarketSnapshot(Map.of("TEST_AH", ah, "TEST_BZ", ah), start - 60_000, false),
                id -> {
                    candles.incrementAndGet();
                    if (id.equals("TEST_AH")) return List.of();
                    return List.of(new AhMarketData.PriceSample(start - 10, 43.1, 41, 48, 240),
                            new AhMarketData.PriceSample(start - 20, 42, Double.NaN, 39, 130),
                            new AhMarketData.PriceSample(start - 30, Double.NaN, 1, 100, 20),
                            new AhMarketData.PriceSample(start + 100_000, 500, 300, 555, 42));
                },
                id -> {
                    var sale = new AhMarketData.Sold();
                    sale.end = start;
                    sale.price = 1_500;
                    sale.count = 3;
                    return List.of(sale);
                }, jobs::add);

        feed.tick("TEST_BZ", start);
        feed.refresh();
        feed.tick("TEST_BZ", start + 1);
        check(jobs.size() == 2 && feed.snapshot().loading(), "at most one job per venue");
        jobs.removeFirst().run();
        feed.tick("TEST_BZ", start + 50);
        check(feed.snapshot().quotes().size() == 1 && feed.snapshot().loading(), "independent venue delivery");
        jobs.removeFirst().run();
        feed.tick("TEST_BZ", start + 100);
        var snapshot = feed.snapshot();
        check(snapshot.quotes().size() == 2 && !snapshot.loading(), "no duplicate listings");
        check(snapshot.auctionAt() == start - 60_000 && snapshot.bazaarAt() == start, "retain source ages");
        var bz = snapshot.quotes().getFirst();
        check(!bz.auction() && bz.price() == 45.5 && bz.reference() == 45.5 && bz.volume() == 190, "BZ open");
        check(bz.bids().size() == 2 && bz.asks().size() == 1 && bz.bids().getFirst().price() == 42, "valid depth");
        var item = snapshot.quotes().getLast();
        check(item.auction() && item.reference() == 500 && item.price() == 600, "AH recent reference");

        feed.tick("TEST_BZ", start + 400);
        check(jobs.size() == 1, "only request history for stable selection");
        jobs.removeFirst().run();
        feed.tick("TEST_BZ", start + 500);
        var points = feed.history("TEST_BZ");
        check(points.size() == 2 && points.getLast().price() == 43.1, "sorted, fractional, no mixed local observations");
        check(points.getFirst().low() == 42 && points.getFirst().high() == 42, "invalid range clamped");
        check(points.getLast().low() == 41 && points.getLast().high() == 48, "retain valid ranges");

        feed.tick("TEST_AH", start + 600);
        feed.tick("TEST_AH", start + 1_000);
        jobs.removeFirst().run();
        feed.tick("TEST_AH", start + 1_100);
        check(feed.history("TEST_AH").getFirst().price() == 500, "normalize stack price for AH history fallback");
        feed.tick("TEST_BZ", start + 30_000);
        jobs.removeFirst().run();
        feed.tick("TEST_BZ", start + 30_100);
        bz = feed.snapshot().quotes().getFirst();
        check(bz.reference() == 45.5 && bz.price() == 47 && candles.get() == 2, "fixed open and cached chart");
        for (int i = 0; i < 10; i++) feed.refresh();
        feed.tick("TEST_BZ", start + 31_000);
        check(jobs.size() == 1, "manual refresh rate limit per venue");
        jobs.removeFirst().run();
        feed.tick("TEST_BZ", start + 40_000);
        jobs.removeFirst().run();
        feed.tick("TEST_BZ", start + 40_050);
        check(feed.snapshot().bazaarAt() == start + 30_000, "ignore older data");

        var cached = new TerminalFeed(() -> null,
                () -> new AhMarketData.MarketSnapshot(Map.of("TEST_AH", ah), start - 60_000, true),
                id -> List.of(), id -> List.of(), Runnable::run);
        cached.tick("", start);
        cached.tick("", start + 10);
        check(cached.snapshot().status().equals("Offline") && cached.snapshot().quotes().size() == 1
                && cached.snapshot().auctionAt() == start - 60_000, "stale AH data never looks freshly fetched");

        var fallback = new TerminalFeed(() -> bazaar(start, 0), () -> { throw new IllegalStateException(); },
                id -> List.of(), id -> List.of(), Runnable::run);
        fallback.tick("TEST_BZ", start);
        fallback.tick("TEST_BZ", start + 400);
        fallback.tick("TEST_BZ", start + 450);
        check(fallback.snapshot().status().equals("AH unavailable"), "provider outage isolated");
        check(fallback.history("TEST_BZ").size() == 1 && fallback.history("TEST_BZ").getFirst().price() == 42,
                "bid-only local quote, no repeated ticks");
        System.out.println("Terminal quote, freshness, history and fallback tests passed");
    }
}
