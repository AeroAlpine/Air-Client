package com.coflnet.flipper.analysis;

import com.coflnet.flipper.FlipperConfig;
import com.coflnet.flipper.data.BazaarPriceHistory;
import com.coflnet.flipper.data.MarketData;

import java.util.List;

/** The analysis never waits for the network: histories come from the cache only. */
public final class AnalyzerOfflineTest {
    private static void require(boolean value, String what) {
        if (!value) throw new AssertionError(what);
    }

    private static MarketData.Product product(String id) {
        var p = new MarketData.Product();
        p.productId = id;
        p.bestBid = 1_000_000;
        p.bestAsk = 1_100_000;
        p.sellMovingWeek = 168 * 50;
        p.buyMovingWeek = 168 * 50;
        p.avgSellPrice = 1_000_000;
        p.avgBuyPrice = 1_100_000;
        return p;
    }

    private static BazaarPriceHistory.Snapshot history(double price) {
        var h = new BazaarPriceHistory.Snapshot();
        h.median = price;
        h.volume = 1_000;
        return h;
    }

    public static void main(String[] args) {
        var cfg = new FlipperConfig();
        cfg.requireHistoricalPrice = true;
        cfg.minOrderCoins = 1_000_000;
        var data = new MarketData();
        data.lastUpdated = System.currentTimeMillis();
        data.products.put("OFFLINE_KNOWN", product("OFFLINE_KNOWN"));
        data.products.put("OFFLINE_FAILED", product("OFFLINE_FAILED"));
        BazaarPriceHistory.putForTest("OFFLINE_KNOWN", history(1_050_000));
        // A failed lookup is remembered: no new request for it right away.
        BazaarPriceHistory.putForTest("OFFLINE_FAILED", null);

        long start = System.nanoTime();
        var view = MarketService.compute(data, cfg, 500_000_000, 30);
        long ms = (System.nanoTime() - start) / 1_000_000;

        List<String> ids = view.candidates().stream().map(p -> p.productId).toList();
        require(ids.contains("OFFLINE_KNOWN"), "item with history is a candidate: " + ids);
        require(!ids.contains("OFFLINE_FAILED"), "item without history is skipped: " + ids);
        require(BazaarPriceHistory.pendingCount() == 0, "no network request was started");
        require(ms < 2_000, "analysis does not wait (" + ms + " ms)");

        var plan = FlipAnalyzer.select(data, cfg, 50_000_000, java.util.Set.of(), 3, view.candidates());
        require(plan.size() == 1 && plan.getFirst().stake <= 50_000_000 * cfg.maxBankFractionPerItem + 1,
                "select trims the plan to the bankroll");
        System.out.println("AnalyzerOfflineTest passed (" + ms + " ms)");
    }
}
