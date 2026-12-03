package com.coflnet.flipper.data;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class BazaarPriceHistory {
    public static class Snapshot {
        public double min;
        public double median;
        public double mean;
        public double mode;
        public double volume;
        public double max;

        public double referencePrice() {
            if (mode > 0) {
                return mode;
            }
            return median > 0 ? median : mean;
        }
    }

    private static final String BASE = "https://sky.coflnet.com/api/item/price/";
    private static final long CACHE_MS = 30 * 60 * 1000L;
    private static final long FAIL_CACHE_MS = 60 * 1000L;
    private static final Map<String, Cached> CACHE = new ConcurrentHashMap<>();
    private static final com.coflnet.utils.SafeHttpClient CLIENT =
            new com.coflnet.utils.SafeHttpClient("BazaarPriceHistory", Duration.ofSeconds(5));

    private static class Cached {
        final Snapshot snapshot;
        final long at;

        Cached(Snapshot snapshot, long at) {
            this.snapshot = snapshot;
            this.at = at;
        }
    }

    public static Snapshot cached(String tag) {
        Cached entry = tag == null ? null : CACHE.get(tag.toUpperCase(java.util.Locale.ROOT));
        return entry != null && System.currentTimeMillis() - entry.at < CACHE_MS ? entry.snapshot : null;
    }

    /** At most this many history requests run at the same time. */
    private static final int PREFETCH_THREADS = 4;
    private static final java.util.concurrent.ExecutorService PREFETCH =
            java.util.concurrent.Executors.newFixedThreadPool(PREFETCH_THREADS, work -> {
                Thread thread = new Thread(work, "bazaar-history");
                thread.setDaemon(true);
                return thread;
            });
    private static final java.util.Set<String> PENDING = ConcurrentHashMap.newKeySet();

    /**
     * The cached history, never blocking. Unknown (or expired) items are fetched in the background
     * and show up in a later call; a failed lookup is retried after {@link #FAIL_CACHE_MS}.
     */
    public static Snapshot cachedOrPrefetch(String tag) {
        if (tag == null || tag.isBlank()) {
            return null;
        }
        String key = tag.toUpperCase(java.util.Locale.ROOT);
        Cached entry = CACHE.get(key);
        long now = System.currentTimeMillis();
        if (entry != null) {
            long ttl = entry.snapshot == null ? FAIL_CACHE_MS : CACHE_MS;
            if (now - entry.at < ttl) {
                return entry.snapshot;
            }
        }
        if (PENDING.add(key)) {
            try {
                PREFETCH.execute(() -> {
                    try {
                        CACHE.put(key, new Cached(fetch(key), System.currentTimeMillis()));
                    } finally {
                        PENDING.remove(key);
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) {
                PENDING.remove(key);
            }
        }
        // An expired entry is still better than nothing while the new one loads.
        return entry != null && entry.snapshot != null && now - entry.at < 2 * CACHE_MS ? entry.snapshot : null;
    }

    /** History requests that are still running. */
    public static int pendingCount() {
        return PENDING.size();
    }

    /** For offline tests: put a snapshot into the cache. */
    public static void putForTest(String tag, Snapshot snapshot) {
        CACHE.put(tag.toUpperCase(java.util.Locale.ROOT), new Cached(snapshot, System.currentTimeMillis()));
    }

    public static Snapshot lookup(String tag) {
        if (tag == null || tag.isBlank()) {
            return null;
        }
        String key = tag.toUpperCase(java.util.Locale.ROOT);
        long now = System.currentTimeMillis();
        Cached cached = CACHE.get(key);
        if (cached != null) {
            long ttl = cached.snapshot == null ? FAIL_CACHE_MS : CACHE_MS;
            if (now - cached.at < ttl) {
                return cached.snapshot;
            }
        }
        Snapshot snapshot = fetch(key);
        CACHE.put(key, new Cached(snapshot, now));
        return snapshot;
    }

    private static Snapshot fetch(String tag) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(BASE + tag))
                    .timeout(Duration.ofSeconds(8))
                    .header("User-Agent", "Mozilla/5.0 (SkyCofl-BazaarFlipper)")
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return null;
            }
            JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
            Snapshot snapshot = new Snapshot();
            snapshot.min = num(json, "min");
            snapshot.median = num(json, "median");
            snapshot.mean = num(json, "mean");
            snapshot.mode = num(json, "mode");
            snapshot.volume = num(json, "volume");
            snapshot.max = num(json, "max");
            return snapshot.referencePrice() > 0 ? snapshot : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static double num(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) {
            return 0;
        }
        try {
            return json.get(key).getAsDouble();
        } catch (Exception ignored) {
            return 0;
        }
    }
}
