package com.coflnet.flipper.trading;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;

/** Local estimate from confirmed order creations. Cancellations do not refund daily volume. */
public final class BazaarDailyLimit {
    public static final long LIMIT_COINS = 15_000_000_000L;
    private static boolean incomplete;
    private static double buyFraction, sellFraction;
    public static synchronized long remaining() {
        ensureLoaded();
        rollIfNeeded();
        return buyReached || sellReached ? 0 : Math.max(0, LIMIT_COINS - buyCoins - sellCoins - coopCoins);
    }
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static java.util.UUID account;
    private static boolean loaded;
    private static String tradeDay;
    private static long buyCoins;
    private static long sellCoins;
    private static boolean buyReached;
    private static boolean sellReached;
    private static long resetAt;
    /** Orders other co-op members created today (seen as new rows): Hypixel counts the co-op. */
    private static long coopCoins;

    private BazaarDailyLimit() {
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir()
                .resolve("CoflSky").resolve("bazaar-limit").resolve(account + ".json");
    }

    private static String currentTradeDay() {
        return LocalDate.now(ZoneOffset.UTC).toString();
    }

    private static void ensureLoaded() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null || loaded && player.getUUID().equals(account)) return;
        account = player.getUUID();
        loaded = true;
        tradeDay = null;
        try {
            Path path = file();
            Path legacy = path.getParent().getParent().resolve("bazaar-daily-limit.json");
            if (!Files.exists(path) && Files.isRegularFile(legacy)) {
                Files.createDirectories(path.getParent());
                Path owner = path.getParent().resolve("legacy-owner");
                try { Files.writeString(owner, account.toString(), java.nio.file.StandardOpenOption.CREATE_NEW); }
                catch (java.nio.file.FileAlreadyExistsException assigned) { /* Already assigned. */ }
                if (account.toString().equals(Files.readString(owner))) Files.copy(legacy, path);
            }
            if (Files.exists(path)) {
                Data data = GSON.fromJson(Files.readString(path), Data.class);
                if (data != null) {
                    tradeDay = data.day;
                    buyCoins = Math.max(0L, data.buy);
                    sellCoins = Math.max(0L, data.sold);
                    buyReached = data.buyReached;
                    sellReached = data.sellReached;
                    resetAt = data.resetAt;
                    coopCoins = Math.max(0L, data.coop);
                    buyFraction = data.buyFraction;
                    sellFraction = data.sellFraction;
                    incomplete = data.version < 2 || data.incomplete;
                }
            }
        } catch (Exception e) {
            System.out.println("[BazaarLimit] Load failed: " + e.getMessage());
        }
        rollIfNeeded();
    }

    private static void rollIfNeeded() {
        String today = currentTradeDay();
        if (!today.equals(tradeDay)) {
            tradeDay = today;
            incomplete = false;
            buyFraction = sellFraction = 0;
            buyCoins = 0L;
            sellCoins = 0L;
            buyReached = false;
            sellReached = false;
            coopCoins = 0L;
            resetAt = System.currentTimeMillis();
            save();
        }
    }

    /** Every Bazaar chat event: the source of truth for both counters. */
    static synchronized void onEvent(BazaarChatEvent event) {
        if (event == null) {
            return;
        }
        ensureLoaded();
        rollIfNeeded();
        switch (event.type) {
            case BUY_SETUP -> addAmount(event, true);
            case SELL_SETUP -> addAmount(event, false);
            case OTHER -> {
                if (event.raw.startsWith("[Bazaar] Bought ")) addAmount(event, true);
                else if (event.raw.startsWith("[Bazaar] Sold ")) addAmount(event, false);
                else return;
            }
            case DAILY_BUY_LIMIT -> {
                buyReached = true;
                System.out.println("[BazaarLimit] Hypixel: buy order limit reached (tracked "
                        + buyCoins + ")");
            }
            case DAILY_SELL_LIMIT -> {
                sellReached = true;
                System.out.println("[BazaarLimit] Hypixel: sell limit reached (tracked "
                        + sellCoins + ")");
            }
            default -> {
                return;
            }
        }
        save();
    }

    private static void addAmount(BazaarChatEvent event, boolean buy) {
        if (event.qty <= 0 || !Double.isFinite(event.price) || event.price <= 0) { incomplete = true; return; }
        double value = Math.min(Integer.MAX_VALUE, event.price) + (buy ? buyFraction : sellFraction);
        long rounded = Math.round(value);
        if (buy) { buyCoins += rounded; buyFraction = value - rounded; }
        else { sellCoins += rounded; sellFraction = value - rounded; }
    }

    public static synchronized long buyCoins() {
        ensureLoaded();
        rollIfNeeded();
        return buyCoins;
    }

    public static synchronized long sold() {
        ensureLoaded();
        rollIfNeeded();
        return sellCoins;
    }

    /** Hypixel refused buy orders today, or the tracked volume used up the whole limit. */
    public static synchronized boolean buyLimitReached() {
        ensureLoaded();
        rollIfNeeded();
        return buyReached || volumeLeft() == 0;
    }

    /**
     * Hypixel refused selling today, or the tracked volume used up the whole limit. A refused
     * buy order alone does not stop selling (the items in the inventory can still be listed).
     */
    public static synchronized boolean sellLimitReached() {
        ensureLoaded();
        rollIfNeeded();
        return sellReached || volumeLeft() == 0;
    }

    private static long volumeLeft() {
        return Math.max(0, LIMIT_COINS - buyCoins - sellCoins - coopCoins);
    }

    /** Value of orders a co-op member just created (new rows in the co-op order menu). */
    static synchronized void addCoopVolume(long coins) {
        if (coins <= 0) return;
        ensureLoaded();
        rollIfNeeded();
        coopCoins += coins;
        save();
    }

    /** No new buy orders: either they are refused, or what they buy could not be listed today. */
    public static synchronized boolean reached() {
        return buyLimitReached() || sellLimitReached();
    }

    public static synchronized String tradeDay() {
        ensureLoaded();
        rollIfNeeded();
        return tradeDay;
    }

    public static synchronized long resetAt() {
        ensureLoaded();
        rollIfNeeded();
        return resetAt;
    }

    public static synchronized String summary() {
        long left = remaining();
        return (incomplete ? "≈ " : "") + ScreenUtil.formatCoins(buyCoins + sellCoins + coopCoins) + "/15B"
                + " · Buy " + ScreenUtil.formatCoins(buyCoins) + " · Sell " + ScreenUtil.formatCoins(sellCoins)
                + (coopCoins > 0 ? " · Coop " + ScreenUtil.formatCoins(coopCoins) : "")
                + (left == 0 ? " · Limit" : "");
    }

    private static void save() {
        if (account == null) return;
        try {
            Path path = file();
            Files.createDirectories(path.getParent());
            Data data = new Data();
            data.buyFraction = buyFraction;
            data.sellFraction = sellFraction;
            data.version = 2;
            data.incomplete = incomplete;
            data.day = tradeDay;
            data.buy = buyCoins;
            data.sold = sellCoins;
            data.buyReached = buyReached;
            data.sellReached = sellReached;
            data.resetAt = resetAt;
            data.coop = coopCoins;
            Path temp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(temp, GSON.toJson(data), StandardCharsets.UTF_8);
            try {
                Files.move(temp, path,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, path,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            System.out.println("[BazaarLimit] Save failed: " + e.getMessage());
        }
    }

    private static final class Data {
        double buyFraction, sellFraction;
        int version;
        boolean incomplete;
        String day;
        long buy;
        long sold;
        long coop;
        boolean buyReached;
        boolean sellReached;
        long resetAt;
    }
}
