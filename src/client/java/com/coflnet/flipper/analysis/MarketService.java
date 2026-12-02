package com.coflnet.flipper.analysis;

import com.coflnet.flipper.FlipperConfig;
import com.coflnet.flipper.FlipperMod;
import com.coflnet.flipper.data.BazaarApi;
import com.coflnet.flipper.data.MarketData;
import com.coflnet.flipper.data.UndercutTracker;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * The Bazaar market and its analysis, apart from the flipper that trades on it.
 *
 * <p>One background thread fetches the Hypixel API every {@code apiRefreshSeconds}, feeds the
 * {@link UndercutTracker} and recomputes the flip candidates whenever the data, the bankroll or
 * the free inventory changed (and every few seconds, so price histories that arrived in the
 * background are picked up). Readers never wait: they take the last {@link MarketView}.
 *
 * <p>It runs while someone holds it ({@link #hold}): the Bazaar flipper while it runs, the
 * Bazaar flips screen while it is open.
 */
public final class MarketService {
    /** One finished analysis: the market it was computed on and its candidates (best first). */
    public record MarketView(MarketData data, List<FlipAnalyzer.FlipPlan> candidates,
                             long computedAt, double bankroll, int inventory) {
    }

    private static final long RECOMPUTE_MS = 10_000L;
    private static final MarketView EMPTY = new MarketView(null, List.of(), 0, 0, 0);

    private static final Set<String> holders = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile MarketData market;
    private static volatile MarketView view = EMPTY;
    private static volatile double bankroll;
    private static volatile int inventory = 36;
    private static volatile boolean recompute;
    private static Thread thread;

    private MarketService() {
    }

    /** Keeps the service running for {@code who} (idempotent). */
    public static synchronized void hold(String who) {
        holders.add(who);
        if (thread == null || !thread.isAlive()) {
            thread = Thread.ofVirtual().name("bazaar-market").start(MarketService::loop);
        }
    }

    /** {@code who} does not need the service any more; it stops when nobody holds it. */
    public static synchronized void release(String who) {
        holders.remove(who);
        if (holders.isEmpty() && thread != null) {
            thread.interrupt();
            thread = null;
        }
    }

    public static boolean running() {
        return !holders.isEmpty();
    }

    /** The latest Bazaar data, or null before the first fetch. */
    public static MarketData market() {
        return market;
    }

    /** The latest analysis (empty before the first one). */
    public static MarketView view() {
        return view;
    }

    /**
     * What the analysis plans with: coins that may go into new flips and free inventory slots.
     * A noticeable change triggers a new analysis.
     */
    public static void updateBudget(double coins, int freeSlots) {
        double old = bankroll;
        if (Math.abs(old - coins) > Math.max(100_000, old * 0.05) || freeSlots != inventory) {
            recompute = true;
        }
        bankroll = Math.max(0, coins);
        inventory = freeSlots;
    }

    public static void requestRecompute() {
        recompute = true;
    }

    /** Background work for the analysis side (craft planning ...), never on the trader's thread. */
    public static <T> CompletableFuture<T> async(Supplier<T> action) {
        return CompletableFuture.supplyAsync(action,
                work -> Thread.ofVirtual().name("bazaar-analysis").start(work));
    }

    private static void loop() {
        long lastFetch = 0;
        long lastCompute = 0;
        long computedSnapshot = -1;
        while (!holders.isEmpty() && !Thread.currentThread().isInterrupted()) {
            FlipperConfig cfg = FlipperMod.CONFIG;
            long now = System.currentTimeMillis();
            if (now - lastFetch >= Math.max(1, cfg.apiRefreshSeconds) * 1000L) {
                lastFetch = now;
                MarketData fresh = BazaarApi.fetch();
                if (fresh != null && !fresh.products.isEmpty()) {
                    MarketData previous = market;
                    if (previous == null || previous.lastUpdated != fresh.lastUpdated) {
                        UndercutTracker.update(fresh);
                    }
                    market = fresh;
                }
            }
            MarketData data = market;
            now = System.currentTimeMillis();
            if (data != null && bankroll > 0 && (recompute || data.lastUpdated != computedSnapshot
                    || now - lastCompute >= RECOMPUTE_MS)) {
                recompute = false;
                lastCompute = now;
                computedSnapshot = data.lastUpdated;
                try {
                    view = compute(data, cfg, bankroll, inventory);
                } catch (RuntimeException e) {
                    System.out.println("[Market] analysis failed: " + e);
                }
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** One analysis, without waiting for anything (histories come from the cache). */
    public static MarketView compute(MarketData data, FlipperConfig cfg, double coins, int freeSlots) {
        List<FlipAnalyzer.FlipPlan> candidates = FlipAnalyzer.candidates(data, cfg, coins, Set.of(),
                null, 0L, freeSlots);
        return new MarketView(data, List.copyOf(candidates), System.currentTimeMillis(), coins, freeSlots);
    }
}
