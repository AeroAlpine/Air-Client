package com.coflnet.collections;

import com.coflnet.ahflipper.AhFlipperMod;
import com.coflnet.flipper.trading.ScreenUtil;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

public final class CollectionTracker {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern PROFILE = Pattern.compile("^You are playing on profile: ([A-Za-z0-9_]+)\\b.*");
    private static final Pattern CATEGORY = Pattern.compile("^(Farming|Mining|Combat|Foraging|Fishing|Rift|Hunting|Lotus) Collections$");
    private static final Pattern DETAIL = Pattern.compile("^(.+) Collection$");
    private static final String NUMBER = "[0-9][0-9,]*(?:\\.[0-9]+)?[kmb]?";
    private static final Pattern TOTAL = Pattern.compile("^Total collected:\\s*(" + NUMBER + ")$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PROGRESS_COUNT = Pattern.compile("(" + NUMBER + ")\\s*/\\s*" + NUMBER + "$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NEXT_TIER = Pattern.compile("^Progress to .+ ([IVX]+):");
    private static final Pattern DISPLAY_TIER = Pattern.compile("^(.+) ([IVX]+)$");

    private static final Map<String, Entry> entries = new HashMap<>();
    private static String profile;
    private static Path file;
    private static int ticks;
    private static boolean dirty;

    private CollectionTracker() {}

    public static void init() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (overlay) return;
            var match = PROFILE.matcher(ScreenUtil.cleanName(message.getString()));
            if (match.matches() && !match.group(1).equalsIgnoreCase(profile)) {
                reset();
                profile = match.group(1);
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
        ClientTickEvents.END_CLIENT_TICK.register(CollectionTracker::tick);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
                literal("aircollections")
                        .executes(ctx -> show(Minecraft.getInstance(), ""))
                        .then(literal("update").executes(ctx -> update(Minecraft.getInstance())))
                        .then(argument("collection", StringArgumentType.greedyString()).executes(ctx ->
                                show(Minecraft.getInstance(), StringArgumentType.getString(ctx, "collection"))))));
    }

    public static int update(Minecraft client) {
        if (client.player == null || !ScreenUtil.onSkyBlock()) {
            return message(client, "Join SkyBlock to update your collections.");
        }
        if (!openProfile(client)) {
            return message(client, "SkyBlock profile unknown. Rejoin SkyBlock, then try again.");
        }
        if (AhFlipperMod.automationBusyExcept(null)) {
            return message(client, "Another module is using the menu. Try again when it finishes.");
        }
        client.gui.setScreen(null);
        client.player.connection.sendCommand("collections");
        return message(client, "Open each category once to save its values for " + profile + ".");
    }

    public static int show(Minecraft client, String search) {
        if (!openProfile(client)) return message(client, "SkyBlock profile unknown. Join SkyBlock to load its snapshot.");
        if (entries.isEmpty()) return message(client, "No collections saved for " + profile + ". Use Update Collections.");
        if (search.isBlank()) {
            var categories = entries.values().stream().map(Entry::category).filter(category -> !category.isEmpty())
                    .distinct().sorted().toList();
            return message(client, summary(client)
                    + (categories.isEmpty() ? "" : " · " + String.join(", ", categories))
                    + ". Use /aircollections <name> or read " + file.getFileName() + ".");
        }
        var matches = entries.values().stream()
                .filter(entry -> entry.name().toLowerCase(Locale.ROOT).contains(search.toLowerCase(Locale.ROOT)))
                .sorted(Comparator.comparing(Entry::name)).limit(12).toList();
        if (matches.isEmpty()) return message(client, "No saved collection matches " + search + ".");
        for (Entry entry : matches) {
            var count = entry.amount() == null ? "" : " · " + (entry.approximate() ? "~" : "")
                    + String.format(Locale.US, "%,d", entry.amount()) + " collected";
            var tier = entry.maxed() ? " · Maxed" : entry.tier() == null ? "" : " · Tier " + entry.tier();
            message(client, entry.name() + tier + count);
        }
        return 1;
    }

    public static String summary(Minecraft client) {
        return openProfile(client) ? profile + " · " + entries.size() + " saved" : "No active SkyBlock profile";
    }

    private static void tick(Minecraft client) {
        if (++ticks % 5 != 0 || profile == null || client.player == null
                || !(client.gui.screen() instanceof AbstractContainerScreen<?> screen)
                || !(screen.getMenu() instanceof ChestMenu chest)) return;
        var title = ScreenUtil.cleanName(screen.getTitle().getString());
        var category = CATEGORY.matcher(title);
        var detail = DETAIL.matcher(title);
        if (!category.matches() && !detail.matches()) return;
        if (!openProfile(client)) return;

        int size = chest.getContainer().getContainerSize();
        if (category.matches()) {
            for (int slot = 0; slot < size; slot++) {
                read(chest.getContainer().getItem(slot), "", category.group(1));
            }
        } else if (size > 4) {
            read(chest.getContainer().getItem(4), detail.group(1), "");
        }
        save();
    }

    private static void read(ItemStack stack, String detailName, String category) {
        var lore = stack.get(DataComponents.LORE);
        if (stack.isEmpty() || lore == null) return;
        List<String> lines = lore.lines().stream().map(line -> ScreenUtil.cleanName(line.getString())).toList();
        if (detailName.isEmpty() && lines.stream().noneMatch(line -> line.equalsIgnoreCase("Click to view!"))) return;

        String label = detailName.isEmpty() ? ScreenUtil.cleanName(stack.getHoverName().getString()) : detailName;
        var displayTier = DISPLAY_TIER.matcher(label);
        Integer tier = null;
        if (displayTier.matches() && detailName.isEmpty()) {
            label = displayTier.group(1);
            tier = romanTier(displayTier.group(2));
        }
        if (label.isBlank() || label.endsWith(" Collections")) return;
        var data = stack.get(DataComponents.CUSTOM_DATA);
        String id = data == null ? "" : data.copyTag().getStringOr("id", "");
        if (id.isEmpty()) id = label.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
        if (id.equals("MUSHROOM_COLLECTION")) id = "RED_MUSHROOM";

        Count total = null;
        Count progress = null;
        List<Count> contributions = new ArrayList<>();
        boolean inContributions = false;
        boolean maxed = false;
        for (String line : lines) {
            var totalMatch = TOTAL.matcher(line);
            var progressMatch = PROGRESS_COUNT.matcher(line);
            var nextTier = NEXT_TIER.matcher(line);
            if (totalMatch.matches()) total = parseCount(totalMatch.group(1));
            if (progressMatch.find()) progress = parseCount(progressMatch.group(1));
            if (nextTier.find()) tier = Math.max(0, romanTier(nextTier.group(1)) - 1);
            if (line.equalsIgnoreCase("Co-op Contributions:")) {
                inContributions = true;
                continue;
            }
            if (inContributions) {
                int colon = line.lastIndexOf(": ");
                Count count = colon < 0 ? null : parseCount(line.substring(colon + 2));
                if (count != null) contributions.add(count);
                else inContributions = false;
            }
            String lower = line.toLowerCase(Locale.ROOT);
            maxed |= lower.contains("maxed out") || lower.equals("maxed!") || lower.equals("maxed");
        }
        Count count = total != null ? total : progress;
        if (count == null && !contributions.isEmpty()) {
            count = new Count(contributions.stream().mapToLong(Count::amount).sum(),
                    contributions.stream().anyMatch(Count::approximate));
        }
        if (count == null && tier == null && !maxed) return;

        Entry previous = entries.get(id);
        if (previous != null) {
            if (category.isEmpty()) category = previous.category();
            if (tier == null) tier = previous.tier();
            maxed |= progress == null && previous.maxed();
            if (count == null || (count.approximate() && previous.amount() != null
                    && !previous.approximate() && count.amount() <= previous.amount())) {
                if (previous.amount() != null) count = new Count(previous.amount(), previous.approximate());
            }
        }
        var entry = new Entry(label, category, tier, count == null ? null : count.amount(),
                count != null && count.approximate(), maxed);
        if (!entry.equals(previous)) {
            entries.put(id, entry);
            dirty = true;
        }
    }

    private static int romanTier(String roman) {
        int result = 0;
        int right = 0;
        for (int i = roman.length() - 1; i >= 0; i--) {
            int value = switch (roman.charAt(i)) {
                case 'X' -> 10;
                case 'V' -> 5;
                default -> 1;
            };
            result += value < right ? -value : value;
            right = value;
        }
        return result;
    }

    private static Count parseCount(String text) {
        String number = text.toLowerCase(Locale.ROOT).replace(",", "").trim();
        if (!number.matches("[0-9]+(?:\\.[0-9]+)?[kmb]?")) return null;
        int places = switch (number.charAt(number.length() - 1)) {
            case 'k' -> 3;
            case 'm' -> 6;
            case 'b' -> 9;
            default -> 0;
        };
        try {
            if (places > 0) number = number.substring(0, number.length() - 1);
            return new Count(new BigDecimal(number).movePointRight(places).longValueExact(), places > 0);
        } catch (ArithmeticException ignored) {
            return null;
        }
    }

    public static String activeProfile() { return profile; }

    public static Map<String, Integer> tiers(Minecraft client) {
        var result = new java.util.HashMap<String, Integer>();
        if (openProfile(client)) entries.forEach((id, e) -> {
            if (e.tier() != null) {
                result.put(id, e.tier());
                result.put(e.name().toUpperCase(Locale.ROOT).replace(' ', '_'), e.tier());
            }
        });
        return result;
    }

    private static boolean openProfile(Minecraft client) {
        if (profile == null || client.player == null) return false;
        if (file != null) return true;
        file = FabricLoader.getInstance().getConfigDir().resolve("CoflSky").resolve("collections")
                .resolve(client.player.getUUID().toString()).resolve(profile.toLowerCase(Locale.ROOT) + ".json");
        if (!Files.isRegularFile(file)) return true;
        try (var reader = Files.newBufferedReader(file)) {
            var snapshot = GSON.fromJson(reader, Snapshot.class);
            if (snapshot != null && snapshot.entries() != null) entries.putAll(snapshot.entries());
        } catch (IOException | JsonParseException exception) {
            System.err.println("[Collections] Cannot read " + file + ": " + exception.getMessage());
        }
        return true;
    }

    private static void save() {
        if (!dirty) return;
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(temporary, GSON.toJson(new Snapshot(profile, Instant.now().toString(), new TreeMap<>(entries))));
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException exception) {
            System.err.println("[Collections] Cannot save " + file + ": " + exception.getMessage());
        }
    }

    private static void reset() {
        save();
        profile = null;
        file = null;
        dirty = false;
        entries.clear();
    }

    private static int message(Minecraft client, String text) {
        if (client.player != null) client.player.sendSystemMessage(Component.literal("[Collections] " + text));
        return 1;
    }

    private record Count(long amount, boolean approximate) {}
    private record Entry(String name, String category, Integer tier, Long amount, boolean approximate, boolean maxed) {}
    private record Snapshot(String profile, String updatedAt, Map<String, Entry> entries) {}
}
