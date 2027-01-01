package com.coflnet.terminal;

import com.coflnet.terminal.TerminalFeed.Level;
import com.coflnet.terminal.TerminalFeed.Point;
import com.coflnet.terminal.TerminalFeed.Quote;
import com.google.gson.Gson;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Snapshot-only calculations. Neither the trading modules nor their settings are needed. */
public final class DeskAnalytics {
    private DeskAnalytics() {}

    public record Ingredient(String id, String name, int quantity, double cost, boolean thin) {}
    public record Craft(String id, String name, int count, String requirement,
                        List<Ingredient> ingredients, double cost, double proceeds, double profit,
                        double margin, boolean auction, boolean thin) {}

    private record Recipe(String output, String name, int count, String requirement, Map<String, Integer> inputs) {}
    private record Fill(double total, boolean thin) {}

    // Load on first use of the crafting desk. Combine repeated slots before consuming depth.
    private static final class Catalog {
        private record RawRecipe(String output, String name, int count, String requirement, String[] grid) {}
        static final List<Recipe> RECIPES = read();

        private static List<Recipe> read() {
            var recipes = new ArrayList<Recipe>();
            try (var stream = DeskAnalytics.class.getResourceAsStream("/assets/coflmod/craft-recipes.json");
                 var reader = new InputStreamReader(Objects.requireNonNull(stream), StandardCharsets.UTF_8)) {
                for (RawRecipe recipe : new Gson().fromJson(reader, RawRecipe[].class)) {
                    var ingredients = new LinkedHashMap<String, Integer>();
                    for (String cell : recipe.grid()) {
                        if (cell.isEmpty()) continue;
                        int split = cell.lastIndexOf(':');
                        ingredients.merge(cell.substring(0, split), Integer.parseInt(cell.substring(split + 1)), Integer::sum);
                    }
                    recipes.add(new Recipe(recipe.output(), recipe.name(), recipe.count(), recipe.requirement(), ingredients));
                }
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read the built-in recipe catalog", e);
            }
            return List.copyOf(recipes);
        }
    }

    /** One batch per output, choosing the cheapest inputs per unit. All margins are gross percentages. */
    public static List<Craft> crafts(List<Quote> quotes) {
        var book = new HashMap<String, Quote>();
        for (Quote q : quotes) book.put(q.id(), q);
        var best = new HashMap<String, Craft>();
        for (Recipe recipe : Catalog.RECIPES) {
            Quote output = book.get(recipe.output());
            if (output == null) continue;
            Fill sale = output.auction() ? new Fill(output.price() * recipe.count(), true)
                    : fill(output.bids(), output.bid(), recipe.count());
            if (!validPrice(sale.total())) continue;

            var inputs = new ArrayList<Ingredient>();
            double cost = 0;
            boolean thin = sale.thin();
            for (var input : recipe.inputs().entrySet()) {
                Quote material = book.get(input.getKey());
                if (material == null || material.auction()) break;
                Fill buy = fill(material.asks(), material.ask(), input.getValue());
                if (!validPrice(buy.total())) break;
                cost += buy.total();
                thin |= buy.thin();
                inputs.add(new Ingredient(material.id(), material.name(), input.getValue(), buy.total(), buy.thin()));
            }
            if (inputs.size() != recipe.inputs().size() || !validPrice(cost)) continue;
            double profit = sale.total() - cost;
            var craft = new Craft(recipe.output(), recipe.name(), recipe.count(), recipe.requirement(),
                    List.copyOf(inputs), cost, sale.total(), profit, profit / cost * 100, output.auction(), thin);
            best.merge(recipe.output(), craft, (a, b) -> a.cost() / a.count() <= b.cost() / b.count() ? a : b);
        }
        return best.values().stream().sorted(Comparator.comparingDouble(Craft::profit).reversed()
                .thenComparing(Craft::id)).toList();
    }

    // The feed orders both sides best-first. Any unquoted remainder uses the last visible
    // price and flags the whole estimate as thin, including top-only quotes with no depth.
    private static Fill fill(List<Level> levels, double price, int amount) {
        double total = 0;
        for (Level level : levels) {
            if (level.quantity() <= 0 || !validPrice(level.price())) continue;
            price = level.price();
            int take = (int) Math.min(amount, level.quantity());
            total += take * price;
            amount -= take;
            if (amount == 0) return new Fill(total, false);
        }
        return new Fill(total + amount * price, true);
    }

    private static boolean validPrice(double value) {
        return value > 0 && Double.isFinite(value);
    }

    public record Backtest(int samples, int trades, double strategyPercent, double holdPercent,
                           double drawdownPercent, List<Double> equity) {}
    private static final int FAST = 5, SLOW = 20;

    /**
     * Simulate long or cash, fractional units, deducting feePercent from capital on each side.
     * Signals use only prior observations. Both paths start after the same warmup and close on
     * the final sample. Equity includes the flat warmup, and drawdown is a positive percentage.
     * Returns null if there are fewer than two tradable observations after warmup.
     */
    public static Backtest backtest(List<Point> history, double feePercent) {
        if (!(feePercent >= 0 && feePercent < 100)) throw new IllegalArgumentException("Invalid fee");
        var prices = new ArrayList<Double>(history.size());
        long last = Long.MIN_VALUE;
        for (Point point : history) {
            if (!validPrice(point.price()) || point.time() <= last) continue;
            prices.add(point.price());
            last = point.time();
        }
        int n = prices.size();
        if (n < SLOW + 2) return null;

        var equity = new ArrayList<Double>(n);
        double keep = 1 - feePercent / 100;
        double value = 100, peak = 100, drawdown = 0;
        int trades = 0;
        boolean invested = false;
        for (int i = 0; i < n; i++) {
            if (invested) value *= prices.get(i) / prices.get(i - 1);
            boolean target = i >= SLOW && i < n - 1 && bullish(prices, i);
            if (invested != target) {
                value *= keep;
                if (invested) trades++;
                invested = target;
            }
            peak = Math.max(peak, value);
            drawdown = Math.max(drawdown, (peak - value) / peak);
            equity.add(value);
        }
        double hold = prices.getLast() / prices.get(SLOW) * keep * keep;
        return new Backtest(n, trades, value - 100, (hold - 1) * 100, drawdown * 100, List.copyOf(equity));
    }

    private static boolean bullish(List<Double> prices, int executionIndex) {
        double fast = 0, slow = 0;
        for (int age = 1; age <= SLOW; age++) {
            double price = prices.get(executionIndex - age);
            if (age <= FAST) fast += price;
            slow += price;
        }
        // Avoid spurious crossovers from summing identical fractional prices.
        return fast / FAST > slow / SLOW * (1 + 1e-12);
    }
}
