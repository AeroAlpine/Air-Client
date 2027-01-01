package com.coflnet.terminal;

import com.coflnet.terminal.TerminalFeed.Level;
import com.coflnet.terminal.TerminalFeed.Point;
import com.coflnet.terminal.TerminalFeed.Quote;

import java.util.ArrayList;
import java.util.List;

public final class DeskAnalyticsTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void near(double actual, double expected) {
        require(Math.abs(actual - expected) < 1e-8, "Expected " + expected + ", got " + actual);
    }

    private static Quote bazaar(String id, List<Level> bids, List<Level> asks) {
        double bid = bids.isEmpty() ? 0 : bids.getFirst().price();
        double ask = asks.isEmpty() ? 0 : asks.getFirst().price();
        return new Quote(id, id, false, ask > 0 ? ask : bid, bid, ask, 0, 0, bids, asks);
    }

    private static Quote material(String id, double ask) {
        return bazaar(id, List.of(), List.of(new Level(ask, 500)));
    }

    private static void crafting() {
        Quote pearl = bazaar("ENCHANTED_ENDER_PEARL", List.of(), List.of(new Level(1, 60), new Level(2, 20)));
        Quote absolute = bazaar("ABSOLUTE_ENDER_PEARL", List.of(new Level(150, 1)), List.of(new Level(500, 1)));
        Quote powder = bazaar("BLAZE_POWDER", List.of(new Level(8, 1), new Level(6, 2)), List.of());
        var crafts = DeskAnalytics.crafts(List.of(powder, material("BLAZE_ROD", 10), absolute, pearl));
        require(crafts.size() == 2, "Only fully priced recipes");
        var first = crafts.getFirst();
        require(first.id().equals(absolute.id()) && !first.thin(), "Ranked by batch profit");
        require(first.requirement().contains("Ender Pearl VII"), "Collection requirement retained");
        require(first.ingredients().size() == 1 && first.ingredients().getFirst().quantity() == 80, "Merged recipe slots");
        near(first.cost(), 100);
        near(first.proceeds(), 150);
        near(first.profit(), 50);
        near(first.margin(), 50);
        require(crafts.getLast().count() == 2, "Multi-output batch");
        near(crafts.getLast().proceeds(), 14);
        near(crafts.getLast().profit(), 4);

        Quote shallow = bazaar(pearl.id(), List.of(), List.of(new Level(1, 60), new Level(3, 5)));
        var thin = DeskAnalytics.crafts(List.of(absolute, shallow)).getFirst();
        require(thin.thin() && thin.ingredients().getFirst().thin(), "Unfilled quantity marked");
        near(thin.cost(), 120);
        require(DeskAnalytics.crafts(List.of(absolute, bazaar(pearl.id(), List.of(new Level(2, 80)), List.of()))).isEmpty(),
                "A bid cannot price a missing ask");
        Quote charcoal = new Quote("ENCHANTED_CHARCOAL", "Charcoal", true, 250, 0, 0, 0, 100, List.of(), List.of());
        var variants = DeskAnalytics.crafts(List.of(charcoal, material("COAL", 1), material("LOG", 10), material("LOG_2", 5)));
        require(variants.size() == 1 && variants.getFirst().auction() && variants.getFirst().thin(), "AH estimate marked");
        near(variants.getFirst().cost(), 128 + 32 * 5);
        near(variants.getFirst().profit(), -38);
    }

    private static void backtest() {
        var history = new ArrayList<Point>();
        for (int i = 1; i <= 20; i++) history.add(new Point(i, i, 0));
        history.add(new Point(21, 100, 0));
        history.add(new Point(21, 500, 0));
        history.add(new Point(22, Double.NaN, 0));
        require(DeskAnalytics.backtest(history, 1) == null, "Duplicates and invalid prices do not complete warmup");
        history.add(new Point(23, 110, 0));
        var trend = DeskAnalytics.backtest(history, 1);
        require(trend.samples() == 22 && trend.trades() == 1, "First valid entry and forced liquidation");
        near(trend.strategyPercent(), 110 * .99 * .99 - 100);
        near(trend.holdPercent(), trend.strategyPercent());
        near(trend.drawdownPercent(), 1);
        near(trend.equity().get(19), 100);
        near(trend.equity().get(20), 99);

        history.clear();
        for (int i = 0; i < 20; i++) history.add(new Point(i, 10, 0));
        for (double price : new double[]{20, 40, 20, 20}) history.add(new Point(history.size(), price, 0));
        var delayed = DeskAnalytics.backtest(history, 0);
        near(delayed.equity().get(21), 100);
        near(delayed.strategyPercent(), -50);
        near(delayed.drawdownPercent(), 50);
        near(delayed.holdPercent(), 0);
        history.replaceAll(p -> new Point(p.time(), .1, 0));
        require(DeskAnalytics.backtest(history, 1).trades() == 0, "No crossover on a flat series");
    }

    public static void main(String[] args) {
        crafting();
        backtest();
        System.out.println("Terminal crafting and backtest checks passed");
    }
}
