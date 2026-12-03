package com.coflnet.ahflipper;

import com.google.gson.Gson;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import java.util.regex.Pattern;

final class NpcFlipProgress {
    static final long LIMIT = 200_000_000;
    static final int NPC_PRICE = 576;
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final Pattern SALE = Pattern.compile("^You sold .+ for ([0-9][0-9,]*(?:\\.[0-9]+)?) Coins!$", Pattern.CASE_INSENSITIVE);
    private static final Gson JSON = new Gson();
    enum Batch { NONE, FLIP, CANCEL, DROP, STASH, SELL, REFILL }

    private String day;
    private long coins;
    private Batch batch = Batch.NONE;
    private int refundQuantity;
    private Double flipUnitPrice;
    private boolean flipQuantityConfirmed;
    private boolean recovering;
    private boolean enchantedOffer;
    private boolean refundSeen;

    private static final int CYCLES_PER_SALE = 5;
    private record SackStock(int cycles, int quantity) {}
    private java.util.Map<String, SackStock> sacks = new java.util.HashMap<>();

    int bufferedQuantity(String id) {
        SackStock stock = sacks == null ? null : sacks.get(id);
        return stock == null ? 0 : stock.quantity();
    }

    void refundSeen() throws IOException {
        if (refundSeen) return;
        refundSeen = true;
        save();
    }

    void stashFinished(boolean transferred) throws IOException {
        if (enchantedOffer) {
            batch(Batch.SELL, refundQuantity);
            return;
        }
        if (!(transferred || refundSeen) || refundQuantity <= 0) {
            batch(Batch.REFILL, 0);
            return;
        }
        if (sacks == null) sacks = new java.util.HashMap<>();
        String id = productId();
        SackStock previous = sacks.get(id);
        int cycles = previous == null ? 1 : previous.cycles() + 1;
        int quantity = bufferedQuantity(id) + refundQuantity;
        if (cycles >= CYCLES_PER_SALE) {
            sacks.remove(id);
            batch(Batch.SELL, quantity);
        } else {
            sacks.put(id, new SackStock(cycles, quantity));
            batch(Batch.REFILL, 0);
        }
    }

    boolean recovering() { return recovering; }
    boolean enchantedOffer() { return enchantedOffer; }

    void recoverRefund(int quantity) throws IOException {
        recovering = true;
        batch(Batch.DROP, quantity);
    }

    void confirmFlipQuantity(int quantity) throws IOException {
        flipQuantityConfirmed = true;
        batch(Batch.FLIP, quantity);
    }

    void cancelEnchantedOffer(int quantity, double price) throws IOException {
        productId = "HARD_STONE";
        enchantedOffer = true;
        flipQuantityConfirmed = true;
        flipUnitPrice = price;
        batch(Batch.CANCEL, quantity * NPC_PRICE);
    }
    private String productId = "HARD_STONE";
    private int pendingUnits;
    String productId() { return productId == null ? "HARD_STONE" : productId; }
    void select(String id) throws IOException {
        if (id.equals(productId())) return;
        productId = id;
        save();
    }
    void nextClaim() throws IOException { claimed = false; claimBefore = null; save(); }
    void saleSent(int units) throws IOException { pendingUnits = units; saleSent(); }
    private boolean npcRefused;
    private boolean pendingSale;
    private boolean claimed;
    private Integer claimBefore;
    private int replacementTarget;
    private transient Path file;

    static LocalDate tradingDay(LocalDateTime local) { return local.minusHours(2).toLocalDate(); }

    static long saleCoins(String text) {
        var match = SALE.matcher(text);
        if (!match.matches()) return 0;
        try {
            return (long) Math.ceil(Double.parseDouble(match.group(1).replace(",", "")));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    static NpcFlipProgress load(UUID player) throws IOException {
        Path path = FabricLoader.getInstance().getConfigDir().resolve("CoflSky")
                .resolve("npc-flipper").resolve(player + ".json");
        var progress = Files.exists(path) ? JSON.fromJson(Files.readString(path), NpcFlipProgress.class) : new NpcFlipProgress();
        if (progress == null || progress.batch == null) throw new IOException("NPC ledger is invalid");
        progress.file = path;
        progress.roll();
        return progress;
    }

    void roll() throws IOException {
        String today = tradingDay(LocalDateTime.now(BERLIN)).toString();
        if (!today.equals(day)) {
            day = today;
            coins = 0;
            npcRefused = false;
            pendingSale = false;
            save();
        }
    }

    Batch batch() { return batch; }
    int refundQuantity() { return refundQuantity; }

    void startFlip(String id, int quantity) throws IOException {
        productId = id;
        enchantedOffer = false;
        flipQuantityConfirmed = false;
        recovering = false;
        refundSeen = false;
        flipUnitPrice = 0.0;
        batch(Batch.FLIP, quantity);
    }

    void expectFlipPrice(double price) throws IOException {
        flipUnitPrice = price;
        save();
    }

    boolean noFlipSubmitted() { return flipUnitPrice != null && flipUnitPrice == 0; }

    boolean matchesFlipOffer(double price, long quantity) {
        // Older ledgers used a one-coin listing and did not store its price.
        double expectedPrice = flipUnitPrice == null ? 1.0 : flipUnitPrice;
        return expectedPrice > 0 && Double.compare(price, expectedPrice) == 0
                && quantity > 0 && quantity == offerQuantity();
    }

    boolean canMatchSmallerOffer(double price, long quantity) {
        return batch == Batch.FLIP && !flipQuantityConfirmed && flipUnitPrice != null && flipUnitPrice > 0
                && Double.compare(price, flipUnitPrice) == 0 && quantity > 0 && quantity < offerQuantity();
    }

    private int offerQuantity() {
        return enchantedOffer ? refundQuantity / NPC_PRICE : refundQuantity;

    }
    long sold() { return coins; }
    boolean atLimit() { return npcRefused || coins > LIMIT - NPC_PRICE; }
    boolean saleUnconfirmed() { return pendingSale; }
    boolean claimed() { return claimed; }
    boolean claimArrived(int count) { return claimBefore != null && count > claimBefore; }
    void claimSent(int previousCount) throws IOException {
        claimBefore = previousCount;
        save();
    }
    void noteClaim() throws IOException {
        claimed = true;
        claimBefore = null;
        save();
    }

    int replacementTarget() { return replacementTarget; }
    void expectReplacement(int target) throws IOException {
        replacementTarget = target;
        save();
    }
    boolean canSell(int count) { return !atLimit() && count * NPC_PRICE <= LIMIT - coins; }

    void batch(Batch next, int quantity) throws IOException {
        batch = next;
        if (next == Batch.NONE) {
            flipUnitPrice = null;
            flipQuantityConfirmed = false;
            recovering = false;
            enchantedOffer = false;
            refundSeen = false;
            claimed = false;
            claimBefore = null;
            replacementTarget = 0;
        }
        refundQuantity = quantity;
        save();
    }

    void saleSent() throws IOException {
        pendingSale = true;
        save();
    }

    void saleNotSent() throws IOException {
        pendingSale = false;
        save();
    }

    void saleRejected() throws IOException {
        pendingSale = false;
        npcRefused = true;
        save();
    }

    void saleConfirmed(long gross, boolean confirmedOwn) throws IOException {
        roll();
        coins = Math.min(LIMIT, coins + Math.min(gross, LIMIT));
        if (confirmedOwn) {
            pendingSale = false;
            refundQuantity = Math.max(0, refundQuantity - pendingUnits);
            pendingUnits = 0;
        }
        save();
    }

    void save() throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "npc-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(this));
            for (int attempt = 0; ; attempt++) {
                try {
                    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    break;
                } catch (java.nio.file.FileSystemException busy) {
                    if (attempt == 4 || busy instanceof java.nio.file.AtomicMoveNotSupportedException) throw busy;
                    try {
                        Thread.sleep(10L << attempt);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("NPC ledger save interrupted", interrupted);
                    }
                }
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
