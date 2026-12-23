package com.coflnet.flipper.trading;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SignItem;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

public final class ScreenUtil {

    private ScreenUtil() {
    }

    public enum BzScreen {
        NONE, BAZAAR, SEARCH, PRODUCT, BUY_AMOUNT, BUY_PRICE, BUY_CONFIRM,
        SELL_AMOUNT, SELL_PRICE, SELL_CONFIRM, ORDERS, ORDER_OPTIONS, SIGN, UNKNOWN
    }

    public static void onClient(Runnable action) {
        Minecraft.getInstance().execute(action);
    }

    public static <T> T sync(java.util.concurrent.Callable<T> callable) {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.isSameThread()) {
            try {
                return callable.call();
            } catch (Throwable t) {
                return null;
            }
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        client.execute(() -> {
            try {
                future.complete(callable.call());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    private static int containerSize(AbstractContainerScreen<?> container) {
        if (container.getMenu() instanceof net.minecraft.world.inventory.ChestMenu chest) {
            return chest.getContainer().getContainerSize();
        }
        return container.getMenu().getItems().size();
    }

    private static ItemStack itemAt(AbstractContainerScreen<?> container, int index) {
        if (container.getMenu() instanceof net.minecraft.world.inventory.ChestMenu chest) {
            return chest.getContainer().getItem(index);
        }
        return container.getMenu().getItems().get(index);
    }

    public static String cleanName(String raw) {
        if (raw == null) {
            return "";
        }
        String stripped = ChatFormatting.stripFormatting(raw);
        if (stripped == null) {
            stripped = raw;
        }
        // Hypixel also hides invalid codes (\u00A7q, \u00A7v ...) in scoreboard lines against scrapers.
        return stripped.replaceAll("\u00A7.", "").replace('\u00A0', ' ').trim();
    }

    public static String normalize(String raw) {
        return cleanName(raw).toLowerCase().replaceAll("\\s+", " ");
    }

    public static String cleanSpecials(String raw) {
        if (raw == null) {
            return "";
        }
        return cleanName(raw).replaceAll("[^\\p{L}\\p{N}\\s]", "").replaceAll("\\s+", " ").trim();
    }

    public static int freeInventorySlots() {
        Integer free = sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.player == null) {
                return 36;
            }
            int count = 0;
            for (int i = 0; i < 36; i++) {
                if (client.player.getInventory().getItem(i).isEmpty()) {
                    count++;
                }
            }
            return count;
        });
        return free == null ? 36 : free;
    }

    public static boolean fuzzyTextMatch(String name, String text) {
        String n = normalize(name);
        String t = normalize(text);
        if (t.isEmpty()) {
            return false;
        }
        if (n.contains(t)) {
            return true;
        }
        String[] tokens = t.split(" ");
        for (String token : tokens) {
            if (token.length() >= 3 && !n.contains(token)) {
                return false;
            }
        }
        return tokens.length > 0;
    }

    public static boolean fuzzyItemMatch(String name, String target) {
        String n = cleanSpecials(normalize(name));
        String t = cleanSpecials(normalize(target));
        if (n.isEmpty() || t.isEmpty()) {
            return false;
        }
        if (n.equals(t)) {
            return true;
        }
        if (n.contains(t) || t.contains(n)) {
            return true;
        }
        int maxDist = Math.max(1, Math.min(n.length(), t.length()) / 5);
        return levenshtein(n, t) <= maxDist;
    }

    private static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] swap = prev;
            prev = curr;
            curr = swap;
        }
        return prev[b.length()];
    }

    public static boolean sameName(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String left = cleanSpecials(normalize(a));
        String right = cleanSpecials(normalize(b));
        return !left.isEmpty() && left.equals(right);
    }

    public static boolean clickIfNameContains(String text, int button) {
        return Boolean.TRUE.equals(sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return false;
            }
            if (client.player == null) {
                return false;
            }
            int size = containerSize(container);
            for (int i = 0; i < size; i++) {
                ItemStack stack = itemAt(container, i);
                if (stack.isEmpty() || stack.getCustomName() == null) {
                    continue;
                }
                if (fuzzyTextMatch(stack.getCustomName().getString(), text)) {
                    client.gameMode.handleContainerInput(
                            container.getMenu().containerId, i, button, ContainerInput.PICKUP, client.player);
                    return true;
                }
            }
            return false;
        }));
    }

    public static boolean clickIfNameExact(String text, int button) {
        return Boolean.TRUE.equals(sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return false;
            }
            if (client.player == null) {
                return false;
            }
            int size = containerSize(container);
            for (int i = 0; i < size; i++) {
                ItemStack stack = itemAt(container, i);
                if (stack.isEmpty() || stack.getCustomName() == null) {
                    continue;
                }
                if (sameName(stack.getCustomName().getString(), text)) {
                    client.gameMode.handleContainerInput(
                            container.getMenu().containerId, i, button, ContainerInput.PICKUP, client.player);
                    return true;
                }
            }
            return false;
        }));
    }

    public static String productName() {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return null;
            }
            ItemStack stack = itemAt(container, 13);
            if (stack.isEmpty() || stack.getCustomName() == null) {
                return null;
            }
            return cleanName(stack.getCustomName().getString());
        });
    }

    public static boolean clickSignSlot(int button) {
        return Boolean.TRUE.equals(sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return false;
            }
            if (client.player == null) {
                return false;
            }
            int size = containerSize(container);
            for (int i = 0; i < size; i++) {
                ItemStack stack = itemAt(container, i);
                if (stack.isEmpty()) {
                    continue;
                }
                if (stack.getItem() instanceof SignItem
                        || (stack.getCustomName() != null
                        && normalize(stack.getCustomName().getString()).contains("custom"))) {
                    client.gameMode.handleContainerInput(
                            container.getMenu().containerId, i, button, ContainerInput.PICKUP, client.player);
                    return true;
                }
            }
            return false;
        }));
    }

    public static class GuiOrder {
        public String itemName;
        public String productId;
        public boolean sellSide;
        public double unitPrice;
        public long amount;
        public long filled;
        public long claimable;
        public boolean coinsClaimable;
        public int slot;
        public String owner;
        public boolean otherCoopMember;

        public boolean belongsToOtherPlayer(String player) {
            return owner != null && !owner.equalsIgnoreCase(player);
        }

        /** Items not filled yet (what a cancel gives back for a sell offer). */
        public long remaining() {
            return amount > 0 ? Math.max(0, amount - filled) : 0;
        }
    }

    public static List<GuiOrder> scanOrders() {
        return scanOrders(false);
    }

    static List<GuiOrder> scanOrders(boolean offerToNpc) {
        var orders = sync(() -> scanNonReservedOrdersOnClient(offerToNpc));
        return orders == null ? new ArrayList<>() : orders;
    }

    private static boolean reservedStack(ItemStack stack) {
        if (stack.isEmpty()) return false;
        var data = stack.get(DataComponents.CUSTOM_DATA);
        return (data != null && com.coflnet.ahflipper.NpcFlipper.isReservedItem(data.copyTag().getStringOr("id", "")))
                || com.coflnet.ahflipper.NpcFlipper.isReservedItem(stack.getHoverName().getString());
    }

    /** Called on the client thread while the order list is open. */
    public static boolean isNpcOrder(GuiOrder order) {
        if (com.coflnet.ahflipper.NpcFlipper.isReservedItem(order.itemName)) return true;
        return Minecraft.getInstance().gui.screen() instanceof AbstractContainerScreen<?> screen
                && order.slot >= 0 && order.slot < containerSize(screen) && reservedStack(itemAt(screen, order.slot));
    }

    public static boolean completeOrderPage(int parsedRows) {
        return Boolean.TRUE.equals(sync(()-> {
            if (!(Minecraft.getInstance().gui.screen() instanceof AbstractContainerScreen<?> s)
                    || readScreen()!=BzScreen.ORDERS || !hasButton(s,"Close") || hasButton(s,"Next Page")) return false;
            int labeled=0;
            for (int i=0;i<containerSize(s);i++) {
                String name=cleanName(itemAt(s,i).getHoverName().getString()).strip().toLowerCase(java.util.Locale.ROOT);
                if (name.startsWith("buy ") || name.startsWith("sell ")) labeled++;
            }
            return labeled<=parsedRows;
        }));
    }

    static boolean ordersListReady() {
        return currentScreen() == BzScreen.ORDERS && findButton("Close") >= 0;
    }

    private static List<GuiOrder> scanNonReservedOrdersOnClient(boolean offerToNpc) {
        var orders = scanAllOrders();
        com.coflnet.ahflipper.NpcFlipper.observeBazaarOrders(orders);
        if (offerToNpc) com.coflnet.ahflipper.NpcFlipper.takeScannedOrders(orders);
        for (var it = orders.iterator(); it.hasNext();) {
            if (isNpcOrder(it.next())) it.remove();
        }
        return orders;
    }

    public static List<GuiOrder> scanAllOrders() {
        List<GuiOrder> result = sync(() -> {
            List<GuiOrder> list = new ArrayList<>();
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return list;
            }
            int size = containerSize(container);
            for (int i = 0; i < size; i++) {
                ItemStack stack = itemAt(container, i);
                if (stack.isEmpty() || stack.getItem() == Items.STAINED_GLASS_PANE.black()) {
                    continue;
                }
                // Arrows are tradable products too. Navigation controls are filtered by name and lore.
                if (stack.getCustomName() == null) {
                    continue;
                }
                String title = cleanName(stack.getCustomName().getString());
                String lowerTitle = title.toLowerCase();
                var lore = stack.get(DataComponents.LORE);
                if (lore == null) {
                    continue;
                }
                GuiOrder order = new GuiOrder();
                order.slot = i;
                boolean hasBuyPrefix = lowerTitle.startsWith("buy ");
                boolean hasSellPrefix = lowerTitle.startsWith("sell ");
                boolean loreLooksLikeOrder = false;
                boolean sawClaimLine = false;
                double filledPct = -1;
                long filledFromRatio = -1;
                long totalFromRatio = 0;
                for (Component line : lore.lines()) {
                    String text = cleanName(line.getString());
                    String lower = text.toLowerCase();
                    if (lower.startsWith("by:")) order.owner = orderOwner(text);
                    if (lower.contains("to claim") || lower.contains("click to claim")) {
                        sawClaimLine = true;
                        order.claimable = Math.max(order.claimable, firstQuantity(text));
                        if (lower.contains("coins")) order.coinsClaimable = true;
                        loreLooksLikeOrder = true;
                    }
                    var fill = FILL_RATIO.matcher(text);
                    if (fill.find()) {
                        filledFromRatio = abbreviatedQuantity(fill.group(1), fill.group(2));
                        totalFromRatio = abbreviatedQuantity(fill.group(3), fill.group(4));
                        if (fill.group(5) != null) filledPct = percentage(fill.group(5));
                        loreLooksLikeOrder = true;
                    } else if (lower.contains("filled") || lower.contains("progress")) {
                        var percentage = FILL_PERCENT.matcher(text);
                        if (percentage.find()) filledPct = percentage(percentage.group(1));
                        loreLooksLikeOrder = true;
                    }
                    if (lower.contains("order amount")) {
                        order.amount = parseFirstNumber(text);
                        loreLooksLikeOrder = true;
                    }
                    if (lower.contains("offer amount")) {
                        order.amount = parseFirstNumber(text);
                        if (!hasSellPrefix && !hasBuyPrefix) {
                            order.sellSide = true;
                        }
                        loreLooksLikeOrder = true;
                    }
                    if (lower.contains("unit")) {
                        double price = parseNumberAfter(text, "unit:");
                        if (price <= 0) {
                            price = parseNumberAfter(text, "unit");
                        }
                        if (price > 0) {
                            order.unitPrice = price;
                        }
                        loreLooksLikeOrder = true;
                    }
                }
                if (!hasBuyPrefix && !hasSellPrefix && !loreLooksLikeOrder) {
                    continue;
                }
                if (hasBuyPrefix) {
                    order.sellSide = false;
                    order.itemName = title.substring(4).trim();
                } else if (hasSellPrefix) {
                    order.sellSide = true;
                    order.itemName = title.substring(5).trim();
                } else {
                    order.itemName = title.trim();
                }
                var extra = stack.get(DataComponents.CUSTOM_DATA);
                order.productId = extra == null ? "" : extra.copyTag().getStringOr("id","");
                if (order.productId.isBlank() || order.productId.equals("ENCHANTED_BOOK"))
                    order.productId = com.coflnet.flipper.data.ItemNames.productId(order.itemName);
                if (order.amount <= 0) order.amount = totalFromRatio;
                order.filled = filledQuantity(order.amount, filledFromRatio, filledPct);
                if (order.claimable <= 0 && sawClaimLine) {
                    order.claimable = order.filled > 0 ? order.filled : order.amount;
                }
                if (!order.sellSide && order.amount > 0) {
                    order.claimable = Math.min(order.amount, order.claimable);
                    if (order.claimable <= 0 && order.filled >= order.amount) order.claimable = order.amount;
                }
                if (order.owner != null && order.owner.isBlank()) order.owner = null;
                if (client.player != null) order.otherCoopMember = order.belongsToOtherPlayer(client.player.getGameProfile().name());
                if (order.unitPrice > 0 && order.amount > 0) list.add(order);
            }
            return list;
        });
        return result == null ? new ArrayList<>() : result;
    }

    private static final java.util.regex.Pattern FILL_RATIO = java.util.regex.Pattern.compile(
            "(?i)^Filled:\\s*([\\d,.]+)([kmb]?)\\s*/\\s*([\\d,.]+)([kmb]?)(?:\\s*\\(?\\s*([\\d.]+)%)?");
    private static final java.util.regex.Pattern FILL_PERCENT = java.util.regex.Pattern.compile("([\\d.]+)%");
    private static final java.util.regex.Pattern QUANTITY = java.util.regex.Pattern.compile("([\\d,.]+)([kmb]?)",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    public static String orderOwner(String line) {
        return cleanName(line).substring(3).replaceFirst("^(?:\\s*\\[[^]]+\\])*\\s*", "").trim();
    }

    static long filledQuantity(long total, long ratio, double percent) {
        if (total <= 0) return 0;
        if (percent >= 100) return total;
        long estimate = ratio >= 0 ? ratio : Math.round(total * Math.max(0, percent) / 100);
        return Math.min(percent >= 0 ? total - 1 : total, estimate);
    }

    private static double percentage(String value) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static long firstQuantity(String text) {
        var matcher = QUANTITY.matcher(text);
        return matcher.find() ? abbreviatedQuantity(matcher.group(1), matcher.group(2)) : 0;
    }

    private static long abbreviatedQuantity(String number, String suffix) {
        try {
            long scale = switch (suffix.toLowerCase(java.util.Locale.ROOT)) {
                case "k" -> 1_000;
                case "m" -> 1_000_000;
                case "b" -> 1_000_000_000;
                default -> 1;
            };
            return Math.round(Double.parseDouble(number.replace(",", "")) * scale);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static long parseFirstNumber(String text) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("[\\d,]{1,}").matcher(text);
        if (matcher.find()) {
            try {
                return Long.parseLong(matcher.group().replace(",", ""));
            } catch (NumberFormatException ignored) {
            }
        }
        return 0;
    }

    private static double parseNumberAfter(String text, String word) {
        int index = text.toLowerCase().indexOf(word);
        if (index < 0) {
            return 0;
        }
        String rest = text.substring(index + word.length());
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("[\\d,]+(?:\\.\\d+)?").matcher(rest);
        if (matcher.find()) {
            try {
                return Double.parseDouble(matcher.group().replace(",", ""));
            } catch (NumberFormatException ignored) {
            }
        }
        return 0;
    }



    public static boolean clickConfirmItem(String acceptContains) {
        return Boolean.TRUE.equals(sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return false;
            }
            return clickNow(confirmSlot(container, acceptContains), 0);
        }));
    }

    private static int confirmSlot(AbstractContainerScreen<?> container, String action) {
        ItemStack preferred = itemAt(container, 13);
        if (!preferred.isEmpty() && preferred.getCustomName() != null
                && fuzzyTextMatch(preferred.getCustomName().getString(), action)) {
            return 13;
        }
        for (int i = 0; i < containerSize(container); i++) {
            ItemStack stack = itemAt(container, i);
            if (!stack.isEmpty() && stack.getCustomName() != null
                    && fuzzyTextMatch(stack.getCustomName().getString(), "Confirm")) {
                return i;
            }
        }
        return -1;
    }

    record SellConfirmation(double price, boolean clicked) {
    }

    /** Reads the price on the actual confirmation button and checks it on the click's client tick. */
    static SellConfirmation clickSellConfirmation(Screen origin, java.util.function.DoublePredicate canSell) {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client.gui.screen() != origin || readScreen() != BzScreen.SELL_CONFIRM || client.player == null
                    || !(client.gui.screen() instanceof AbstractContainerScreen<?> container)
                    || client.player.containerMenu != container.getMenu()) {
                return null;
            }
            int slot = confirmSlot(container, "Sell Offer");
            if (slot < 0) {
                return null;
            }
            double price = unitPrice(itemAt(container, slot));
            if (price <= 0) {
                return null;
            }
            return new SellConfirmation(price, canSell.test(price) && clickNow(slot, 0));
        });
    }

    public static boolean clickOrderSlotByIndex(int slot, String displayName, boolean sellSide, int button) {
        return Boolean.TRUE.equals(sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return false;
            }
            if (client.player == null) {
                return false;
            }
            if (slot < 0 || slot >= containerSize(container)) {
                return false;
            }
            ItemStack stack = itemAt(container, slot);
            if (matchesOrderEntry(stack, displayName, sellSide)) {
                client.gameMode.handleContainerInput(
                        container.getMenu().containerId, slot, button, ContainerInput.PICKUP, client.player);
                return true;
            }
            return false;
        }));
    }

    public static boolean clickOrderEntry(String displayName, boolean sellSide, int button) {
        return Boolean.TRUE.equals(sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return false;
            }
            if (client.player == null) {
                return false;
            }
            int size = containerSize(container);
            for (int i = 0; i < size; i++) {
                ItemStack stack = itemAt(container, i);
                if (matchesOrderEntry(stack, displayName, sellSide)) {
                    client.gameMode.handleContainerInput(
                            container.getMenu().containerId, i, button, ContainerInput.PICKUP, client.player);
                    return true;
                }
            }
            return false;
        }));
    }

    private static boolean matchesOrderEntry(ItemStack stack, String displayName, boolean sellSide) {
        if (com.coflnet.ahflipper.NpcFlipper.isReservedItem(displayName) || reservedStack(stack)) return false;
        if (stack.isEmpty() || stack.getItem() == Items.STAINED_GLASS_PANE.black()) {
            return false;
        }
        if (stack.getCustomName() == null) {
            return false;
        }
        String name = cleanName(stack.getCustomName().getString());
        String lower = name.toLowerCase();
        String target = displayName.toLowerCase();
        boolean nameMatches = fuzzyItemMatch(name, displayName)
                || lower.contains(target) || target.contains(lower);
        if (!nameMatches) {
            return false;
        }
        boolean hasSell = lower.contains("sell");
        boolean hasBuy = lower.contains("buy");
        boolean sideMatches = sellSide ? hasSell : (hasBuy || !hasSell);
        if (!sideMatches) {
            return false;
        }
        var player = Minecraft.getInstance().player;
        var orderLore = stack.get(DataComponents.LORE);
        if (player != null && orderLore != null) {
            String nameOfPlayer = player.getGameProfile().name();
            for (Component line : orderLore.lines()) {
                String text = cleanName(line.getString());
                if (text.regionMatches(true, 0, "By:", 0, 3)) {
                    String owner = orderOwner(text);
                    if (!owner.isBlank() && !owner.equalsIgnoreCase(nameOfPlayer)) return false;
                }
            }
        }
        if (lower.startsWith("buy ") || lower.startsWith("sell ")) {
            return true;
        }
        var lore = stack.get(DataComponents.LORE);
        if (lore == null) {
            return false;
        }
        for (Component line : lore.lines()) {
            String text = cleanName(line.getString()).toLowerCase();
            if (text.contains("order amount") || text.contains("offer amount")
                    || text.contains("unit") || text.contains("filled")
                    || text.contains("coins") || text.contains("claim")) {
                return true;
            }
        }
        return false;
    }

    public static BzScreen currentScreen() {
        return sync(ScreenUtil::readScreen);
    }

    private static BzScreen readScreen() {
        Screen screen = Minecraft.getInstance().gui.screen();
        if (screen == null) {
            return BzScreen.NONE;
        }
        if (screen instanceof AbstractSignEditScreen) {
            return BzScreen.SIGN;
        }
        if (screen instanceof AbstractContainerScreen<?> container) {
            String title = cleanName(container.getTitle().getString());
            String titleLower = title.toLowerCase();
            int size = containerSize(container);
            if (titleLower.contains("orders")) {
                return BzScreen.ORDERS;
            }
            if (titleLower.contains("order options")) {
                return BzScreen.ORDER_OPTIONS;
            }
            if (hasButton(container, "Create Buy Order")
                    || hasButton(container, "Create Sell Offer")
                    || hasButton(container, "Sell Instantly")
                    || hasButton(container, "Buy Instantly")) {
                return BzScreen.PRODUCT;
            }
            if (titleLower.contains("bazaar")) {
                if (size == 54 && title.contains("\"")) {
                    return BzScreen.SEARCH;
                }
                return BzScreen.BAZAAR;
            }
            if (titleLower.contains("how many do you want?")) {
                return BzScreen.BUY_AMOUNT;
            }
            if (titleLower.contains("how much do you want to pay?")) {
                return BzScreen.BUY_PRICE;
            }
            if (titleLower.contains("confirm buy order")) {
                return BzScreen.BUY_CONFIRM;
            }
            if (titleLower.contains("how many are you selling?")) {
                return BzScreen.SELL_AMOUNT;
            }
            if (titleLower.contains("at what price are you selling?")) {
                return BzScreen.SELL_PRICE;
            }
            if (titleLower.contains("confirm sell offer")) {
                return BzScreen.SELL_CONFIRM;
            }
            return BzScreen.UNKNOWN;
        }
        return BzScreen.UNKNOWN;
    }

    public static boolean waitForScreen(BzScreen target, long timeoutMs) {
        return waitForScreen(target, timeoutMs, null);
    }

    public static boolean waitForScreen(BzScreen target, long timeoutMs,
                                        java.util.function.BooleanSupplier cancel) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        long lastUnknownLog = 0;
        int noneStreak = 0;
        while (System.currentTimeMillis() < deadline) {
            if (cancel != null && cancel.getAsBoolean()) {
                return false;
            }
            Trader trader = Trader.get();
            if (trader != null && trader.isAhPriority()) {
                return false;
            }
            BzScreen current = currentScreen();
            if (current == target) {
                return true;
            }
            if (current == BzScreen.UNKNOWN) {
                long now = System.currentTimeMillis();
                if (now - lastUnknownLog > 3000) {
                    lastUnknownLog = now;
                    System.out.println("[Flipper] Unbekannter Screen beim Warten auf " + target
                            + ": " + screenDebugInfo());
                }
            }
            if (current == BzScreen.NONE) {
                noneStreak++;
                if (noneStreak > 30) {
                    return false;
                }
            } else {
                noneStreak = 0;
            }
            sleep(80 + ThreadLocalRandom.current().nextLong(140));
        }
        return false;
    }

    /** Thrown inside an automation flow whose bot was switched off meanwhile. */
    public static final class AutomationAborted extends RuntimeException {
        public AutomationAborted() {
            super("automation stopped", null, false, false);
        }
    }

    private static final ThreadLocal<java.util.function.BooleanSupplier> ABORT_CHECK = new ThreadLocal<>();

    /**
     * Lets a worker thread's GUI flow stop as soon as {@code check} turns true: the
     * next sleep, click, command or close throws {@link AutomationAborted} instead
     * of touching the menu - so a stopped bot no longer clicks in, or closes, a
     * menu the player opened himself. {@code null} removes the check.
     */
    public static void setAbortCheck(java.util.function.BooleanSupplier check) {
        if (check == null) {
            ABORT_CHECK.remove();
        } else {
            ABORT_CHECK.set(check);
        }
    }

    public static void checkAbort() {
        java.util.function.BooleanSupplier check = ABORT_CHECK.get();
        if (check != null && check.getAsBoolean()) {
            throw new AutomationAborted();
        }
    }

    public static void sleep(long ms) {
        checkAbort();
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static long jitter(long baseMs) {
        return (long) (baseMs * (0.8 + ThreadLocalRandom.current().nextDouble() * 0.4));
    }

    /** Never negative: a spread larger than the base used to crash Thread.sleep. */
    public static long jitterAround(long baseMs, long spreadMs) {
        long spread = Math.max(0, spreadMs);
        return Math.max(0, baseMs + ThreadLocalRandom.current().nextLong(-spread, spread + 1));
    }

    public static void jitterSleep(long baseMs, long spreadMs) {
        sleep(jitterAround(baseMs, spreadMs));
    }

    public static void clickSlot(int slot, int button) {
        checkAbort();
        onClient(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return;
            }
            Player player = client.player;
            if (player == null) {
                return;
            }
            client.gameMode.handleContainerInput(
                    container.getMenu().containerId,
                    slot,
                    button,
                    ContainerInput.PICKUP,
                    player
            );
        });
    }

    /**
     * Middle click on a menu slot, like the experiment table macro. Survival players get no
     * local pickup prediction for it: nothing jumps onto the cursor, and Hypixel menus treat
     * it like any other click on a button.
     */
    public static void middleClickSlot(int slot) {
        checkAbort();
        onClient(() -> middleClickNow(slot));
    }

    /** Normal click on the calling (client) thread, without a frame of delay. */
    public static boolean clickNow(int slot, int button) {
        Minecraft client = Minecraft.getInstance();
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)
                || client.player == null || client.gameMode == null || slot < 0) {
            return false;
        }
        client.gameMode.handleContainerInput(container.getMenu().containerId, slot, button,
                ContainerInput.PICKUP, client.player);
        return true;
    }

    /** {@link #middleClickSlot} on the calling (client) thread, without a frame of delay. */
    public static boolean middleClickNow(int slot) {
        Minecraft client = Minecraft.getInstance();
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)
                || client.player == null || client.gameMode == null || slot < 0) {
            return false;
        }
        client.gameMode.handleContainerInput(container.getMenu().containerId, slot, 2,
                ContainerInput.CLONE, client.player);
        return true;
    }

    public static String screenTitle() {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            Screen screen = client.gui.screen();
            if (screen == null) {
                return null;
            }
            String title = cleanName(screen.getTitle().getString());
            return title;
        });
    }

    public static long[] orderProgress(int slot) {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return null;
            }
            ItemStack stack = itemAt(container, slot);
            if (stack.isEmpty()) {
                return null;
            }
            var lore = stack.get(DataComponents.LORE);
            if (lore == null) {
                return null;
            }
            for (Component line : lore.lines()) {
                String text = cleanName(line.getString());
                java.util.regex.Matcher matcher = java.util.regex.Pattern
                        .compile("[Ff]illed[^\\d]*([\\d,]+)\\s*/\\s*([\\d,]+)")
                        .matcher(text);
                if (matcher.find()) {
                    try {
                        long filled = Long.parseLong(matcher.group(1).replace(",", ""));
                        long total = Long.parseLong(matcher.group(2).replace(",", ""));
                        return new long[]{filled, total};
                    } catch (NumberFormatException ignored) {
                        return null;
                    }
                }
            }
            return null;
        });
    }

    public static String inventoryItemNames() {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.player == null) {
                return "kein Spieler";
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 36 && sb.length() < 400; i++) {
                ItemStack stack = client.player.getInventory().getItem(i);
                if (!stack.isEmpty() && stack.getCustomName() != null) {
                    sb.append('[').append(cleanName(stack.getCustomName().getString()))
                            .append(" x").append(stack.getCount()).append("] ");
                }
            }
            return sb.toString();
        });
    }

    public static String containerSignature() {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            int size = containerSize(container);
            for (int i = 0; i < size; i++) {
                ItemStack stack = itemAt(container, i);
                sb.append(i).append(':')
                        .append(stack.isEmpty() ? "-" : (stack.getCustomName() != null
                                ? cleanName(stack.getCustomName().getString()) : stack.getItem().toString()))
                        .append('|');
            }
            return sb.toString();
        });
    }

    public static String screenDebugInfo() {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            Screen screen = client.gui.screen();
            if (!(screen instanceof AbstractContainerScreen<?> container)) {
                return screen == null ? "kein Screen" : screen.getClass().getSimpleName();
            }
            String title = cleanName(container.getTitle().getString());
            StringBuilder sb = new StringBuilder();
            sb.append("title='").append(title).append("' size=").append(containerSize(container)).append(" slots=[");
            for (int i = 0; i < containerSize(container); i++) {
                ItemStack stack = itemAt(container, i);
                if (stack.isEmpty() || stack.getCustomName() == null) {
                    continue;
                }
                String name = cleanName(stack.getCustomName().getString());
                if (sb.length() > 400) {
                    sb.append("...");
                    break;
                }
                sb.append(i).append(":").append(name).append(" | ");
            }
            sb.append("]");
            return sb.toString();
        });
    }

    public static String slotName(int slot) {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return null;
            }
            ItemStack stack = itemAt(container, slot);
            if (stack.isEmpty() || stack.getCustomName() == null) {
                return null;
            }
            String name = cleanName(stack.getCustomName().getString());
            return name;
        });
    }

    public static boolean hasButton(AbstractContainerScreen<?> container, String text) {
        for (int i = 0; i < containerSize(container); i++) {
            ItemStack stack = itemAt(container, i);
            if (stack.isEmpty() || stack.getCustomName() == null) {
                continue;
            }
            if (fuzzyTextMatch(stack.getCustomName().getString(), text)) {
                return true;
            }
        }
        return false;
    }

    public static int findButton(String text) {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return -1;
            }
            for (int i = 0; i < containerSize(container); i++) {
                ItemStack stack = itemAt(container, i);
                if (stack.isEmpty() || stack.getCustomName() == null) {
                    continue;
                }
                if (fuzzyTextMatch(stack.getCustomName().getString(), text)) {
                    return i;
                }
            }
            return -1;
        });
    }

    public static int findSignSlot() {
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return -1;
            }
            int containerSize = containerSize(container);
            for (int i = 0; i < containerSize; i++) {
                ItemStack stack = itemAt(container, i);
                if (stack.isEmpty()) {
                    continue;
                }
                if (stack.getItem() instanceof SignItem) {
                    return i;
                }
                if (stack.getCustomName() != null) {
                    String name = cleanName(stack.getCustomName().getString());
                    if (name.toLowerCase().contains("custom")) {
                        return i;
                    }
                }
            }
            return -1;
        });
    }

    public static int findItemSlot(String displayName) {
        return findItemSlot(displayName, false);
    }

    public static int findItemSlot(String displayName, boolean exactOnly) {
        Integer result = sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return -1;
            }
            int containerSize = containerSize(container);
            int containsMatch = -1;
            int containsBestLength = Integer.MAX_VALUE;
            for (int i = 0; i < containerSize; i++) {
                ItemStack stack = itemAt(container, i);
                if (stack.isEmpty()) {
                    continue;
                }
                if (stack.getItem() == Items.STAINED_GLASS_PANE.black()) {
                    continue;
                }
                if (stack.getCustomName() == null) {
                    continue;
                }
                String name = cleanName(stack.getCustomName().getString());
                String lower = name.toLowerCase();
                if (lower.contains("search") || lower.contains("go back") || lower.contains("close")) {
                    continue;
                }
                if (name.equalsIgnoreCase(displayName)) {
                    return i;
                }
                if (exactOnly) {
                    continue;
                }
                String target = displayName.toLowerCase();
                boolean fuzzy = fuzzyItemMatch(name, displayName);
                if ((fuzzy || lower.contains(target) || target.contains(lower))
                        && name.length() <= displayName.length() + 15) {
                    if (name.length() < containsBestLength) {
                        containsBestLength = name.length();
                        containsMatch = i;
                    }
                }
            }
            return containsMatch;
        });
        return result == null ? -1 : result;
    }

    public static int findOrderSlot(String displayName, boolean sellSide) {
        if (com.coflnet.ahflipper.NpcFlipper.isReservedItem(displayName)) return -1;
        return sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return -1;
            }
            int containerSize = containerSize(container);
            for (int i = 0; i < containerSize; i++) {
                ItemStack stack = itemAt(container, i);
                if (matchesOrderEntry(stack, displayName, sellSide)) {
                    return i;
                }
            }
            return -1;
        });
    }

    public static void closeCurrentScreen() {
        checkAbort();
        onClient(() -> {
            Minecraft client = Minecraft.getInstance();
            Screen screen = client.gui.screen();
            if (screen != null) {
                screen.onClose();
            }
        });
    }

    public static boolean closeAndWait(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(50L, timeoutMs);
        do {
            if (Boolean.TRUE.equals(sync(() -> Minecraft.getInstance().gui.screen() == null))) {
                return true;
            }
            closeCurrentScreen();
            sleep(10L);
        } while (System.currentTimeMillis() < deadline);
        return Boolean.TRUE.equals(sync(() -> Minecraft.getInstance().gui.screen() == null));
    }

    private static volatile long lastPurseDebugAt;

    public static long readPurse() {
        Long purse = sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.level == null || client.player == null) {
                return null;
            }
            Scoreboard scoreboard = client.level.getScoreboard();
            Objective objective = scoreboard.getDisplayObjective(DisplaySlot.BY_ID.apply(1));
            if (objective == null) {
                return null;
            }
            List<String> lines = new ArrayList<>();
            for (ScoreHolder holder : scoreboard.getTrackedPlayers()) {
                if (scoreboard.getPlayerScoreInfo(holder, objective) == null) {
                    continue;
                }
                PlayerTeam team = scoreboard.getPlayersTeam(holder.getScoreboardName());
                if (team != null) {
                    String line = team.getPlayerPrefix().getString() + team.getPlayerSuffix().getString();
                    if (!line.trim().isEmpty()) {
                        lines.add(cleanName(line));
                    }
                }
            }
            for (String line : lines) {
                if (line.startsWith("Purse")) {
                    String number = line.substring("Purse".length()).replace(":", "")
                            .replace(",", "").replace(" ", "").trim();
                    if (number.isEmpty()) {
                        continue;
                    }
                    try {
                        return (long) Double.parseDouble(number);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            long now = System.currentTimeMillis();
            if (now - lastPurseDebugAt > 30_000L) {
                lastPurseDebugAt = now;
                System.out.println("[Flipper] Purse nicht gefunden. Sidebar-Zeilen: " + lines);
            }
            return null;
        });
        return purse == null ? -1L : purse;
    }

    public static boolean onSkyBlock() {
        return Boolean.TRUE.equals(sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.player == null) {
                return false;
            }
            if (client.getCurrentServer() != null && client.getCurrentServer().ip != null
                    && client.getCurrentServer().ip.toLowerCase().contains("hypixel")) {
                return true;
            }
            return hasSkyBlockScoreboard(client);
        }));
    }

    private static boolean hasSkyBlockScoreboard(Minecraft client) {
        if (client.level == null) {
            return false;
        }
        Scoreboard scoreboard = client.level.getScoreboard();
        Objective objective = scoreboard.getDisplayObjective(DisplaySlot.BY_ID.apply(1));
        if (objective == null) {
            return false;
        }
        if (cleanName(objective.getDisplayName().getString()).toUpperCase().contains("SKYBLOCK")) {
            return true;
        }
        for (ScoreHolder holder : scoreboard.getTrackedPlayers()) {
            if (scoreboard.getPlayerScoreInfo(holder, objective) == null) {
                continue;
            }
            PlayerTeam team = scoreboard.getPlayersTeam(holder.getScoreboardName());
            if (team == null) {
                continue;
            }
            String line = cleanName(team.getPlayerPrefix().getString() + team.getPlayerSuffix().getString());
            if (line.startsWith("Purse") || line.startsWith("Bits")) {
                return true;
            }
        }
        return false;
    }

    public static boolean inCombatOrDead() {
        return Boolean.TRUE.equals(sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.player == null) {
                return true;
            }
            if (client.player.isDeadOrDying()) {
                return true;
            }
            int sinceHurt = client.player.tickCount - client.player.getLastHurtByMobTimestamp();
            return sinceHurt >= 0 && sinceHurt < 100;
        }));
    }

    /**
     * "Unit price: 1,259,734.7 coins" from the lore of the menu button named exactly
     * {@code buttonName} (e.g. "Same as Best Offer"), or -1.
     */
    public static double buttonUnitPrice(String buttonName) {
        Double price = sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> container)) {
                return -1.0;
            }
            for (int i = 0; i < containerSize(container); i++) {
                ItemStack stack = itemAt(container, i);
                if (!stack.isEmpty() && stack.getCustomName() != null
                        && cleanName(stack.getCustomName().getString()).equalsIgnoreCase(buttonName)) {
                    return unitPrice(stack);
                }
            }
            return -1.0;
        });
        return price == null ? -1 : price;
    }

    private static final java.util.regex.Pattern UNIT_PRICE = java.util.regex.Pattern.compile(
            "(?i)^(?:unit price|price per unit|price per item):\\s*([\\d,]+(?:\\.\\d+)?)\\s*(?:coins?)?$");

    private static double unitPrice(ItemStack stack) {
        var lore = stack.get(DataComponents.LORE);
        return lore == null ? -1 : unitPrice(lore.lines().stream().map(Component::getString).toList());
    }

    static double unitPrice(List<String> lore) {
        for (String line : lore) {
            var matcher = UNIT_PRICE.matcher(cleanName(line));
            if (matcher.matches()) {
                try {
                    double price = Double.parseDouble(matcher.group(1).replace(",", ""));
                    return Double.isFinite(price) && price > 0 ? price : -1;
                } catch (NumberFormatException ignored) {
                    return -1;
                }
            }
        }
        return -1;
    }

    /** {stacks, items} of this item in the player inventory (to learn if it stacks). */
    public static long[] inventoryStacks(String displayName) {
        long[] result = sync(() -> {
            Minecraft client = Minecraft.getInstance();
            long[] counts = new long[2];
            if (client == null || client.player == null) {
                return counts;
            }
            for (int i = 0; i < 36; i++) {
                long count = matchingCount(client.player.getInventory().getItem(i), displayName);
                if (count > 0) {
                    counts[0]++;
                    counts[1] += count;
                }
            }
            return counts;
        });
        return result == null ? new long[2] : result;
    }

    public static long countItemsInInventory(String displayName) {
        Long count = sync(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.player == null) {
                return 0L;
            }
            long total = 0;
            for (int i = 0; i < 36; i++) {
                total += matchingCount(client.player.getInventory().getItem(i), displayName);
            }
            return total;
        });
        return count == null ? 0L : count;
    }

    private static long matchingCount(ItemStack stack, String displayName) {
        if (stack.isEmpty()) {
            return 0;
        }
        if (stack.getCustomName() != null) {
            String name = cleanName(stack.getCustomName().getString());
            if (fuzzyItemMatch(name, displayName)) {
                return stack.getCount();
            }
        }
        var lore = stack.get(DataComponents.LORE);
        if (lore != null) {
            for (Component line : lore.lines()) {
                String text = cleanName(line.getString());
                if (fuzzyItemMatch(text, displayName)) {
                    return stack.getCount();
                }
            }
        }
        return 0;
    }

    public static String formatCoins(double coins) {
        if (coins >= 1_000_000_000) {
            return String.format(java.util.Locale.US, "%.2fB", coins / 1_000_000_000.0);
        }
        if (coins >= 1_000_000) {
            return String.format(java.util.Locale.US, "%.1fM", coins / 1_000_000.0);
        }
        if (coins >= 1_000) {
            return String.format(java.util.Locale.US, "%.1fK", coins / 1_000.0);
        }
        return String.format(java.util.Locale.US, "%.0f", coins);
    }

    public static String formatPrice(double price) {
        if (price == Math.floor(price)) {
            return String.valueOf((long) price);
        }
        return String.format(java.util.Locale.US, "%.1f", price);
    }
}
