package pingplus.voicechat.client.gui.air;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Interface preferences live outside the profile, gameplay and legacy layout files. */
public final class AirUi {
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("air-interface.properties");
    private static final Properties values = read(FILE);
    private static final Set<String> favorites = ids("favorites");
    private static final LinkedHashSet<String> recent = ids("recent");
    private static boolean legacy = flag("legacy"), reduced = flag("reduceMotion"), impasto = flag("impasto");
    private static AirArtwork background = AirArtwork.from(values.getProperty("background"));
    private static boolean dirty, failed;
    private static int retries;

    private AirUi() {}

    static Properties read(Path path) {
        Properties data = new Properties();
        if (Files.exists(path)) {
            try (var in = Files.newBufferedReader(path)) {
                data.load(in);
            } catch (IOException | IllegalArgumentException e) {
                data.clear();
                LoggerFactory.getLogger(AirUi.class).warn("Cannot read interface preferences", e);
            }
        }
        return data;
    }

    private static boolean flag(String key) { return Boolean.parseBoolean(values.getProperty(key)); }
    private static LinkedHashSet<String> ids(String key) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String id : values.getProperty(key, "").split(",")) if (!id.isBlank()) result.add(id);
        return result;
    }

    public static AirArtwork background() { return background; }

    public static void setBackground(AirArtwork choice) {
        background = Objects.requireNonNull(choice);
        values.setProperty("background", choice.key);
        dirty = true;
        flush();
    }

    public static boolean legacy() { return legacy; }
    public static String preference(String key, String fallback) {
        return values.getProperty(key, fallback);
    }

    /** Batch geometry and slider edits until release or screen close. */
    public static void preferenceChanged(String key, String value) {
        if (value == null) dirty |= values.remove(key) != null;
        else dirty |= !value.equals(values.setProperty(key, value));
    }

    /** The main menu and each individual spatial window are independent opt-ins. */
    public static boolean spatial() { return !legacy && flag("spatial"); }

    public static void toggleSpatial() {
        preferenceChanged("spatial", Boolean.toString(!spatial()));
        flush();
    }

    public static boolean glass() { return !legacy && !impasto && !"solid".equals(values.getProperty("material")); }
    public static String material() { return impasto ? "Impasto" : glass() ? "Glass" : "Solid"; }
    public static void material(String choice) {
        impasto = choice.equals("Impasto");
        if (!impasto) preferenceChanged("material",choice.equals("Solid") ? "solid" : "glass");
        dirty = true;
        flush();
    }

    /** Independent of wallpaper and profiles. Switching to Legacy temporarily masks the preference. */
    public static boolean impasto() { return !legacy && impasto; }
    public static void toggleImpasto() {
        impasto = !impasto;
        dirty = true;
        flush();
    }

    public static boolean reduced() { return reduced; }
    public static boolean failed() { return failed; }
    public static boolean favorite(String id) { return favorites.contains(id); }
    public static int recentCount() { return recent.size(); }
    public static List<String> recent() { return List.copyOf(recent); }
    public static void touch(String id) {
        if (!recent.isEmpty() && id.equals(recent.getFirst())) return;
        recent.addFirst(id);
        if (recent.size() > 12) recent.removeLast();
        dirty = true;
    }

    public static void pin(String id) {
        if (!favorites.remove(id)) favorites.add(id);
        dirty = true;
        flush();
    }

    public static void setLegacy(boolean useLegacy) {
        legacy = useLegacy;
        dirty = true;
        flush();
    }

    public static void toggleMotion() {
        reduced = !reduced;
        dirty = true;
        flush();
    }

    public static void flush() { save(4); }

    /** Sync clients can briefly hold the destination on Windows. Retry the latest state off the hot path. */
    public static void retrySave() {
        if (retries>0) save(retries-1);
    }

    private static void save(int remaining) {
        retries=0;
        if (!dirty) return;
        values.setProperty("legacy", Boolean.toString(legacy));
        values.setProperty("reduceMotion", Boolean.toString(reduced));
        values.setProperty("impasto", Boolean.toString(impasto));
        values.setProperty("favorites", String.join(",", favorites));
        values.setProperty("recent", String.join(",", recent));
        try {
            Files.createDirectories(FILE.getParent());
            Path temp = Files.createTempFile(FILE.getParent(), "air-interface-", ".tmp");
            try {
                try (var out = Files.newBufferedWriter(temp)) { values.store(out, "Air interface"); }
                try {
                    Files.move(temp, FILE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING);
                }
                dirty = failed = false;
            } finally { Files.deleteIfExists(temp); }
        } catch (IOException e) {
            if (e instanceof AccessDeniedException && remaining>0) {
                retries=remaining;
                return;
            }
            failed = true;
            LoggerFactory.getLogger(AirUi.class).warn("Interface change applied only to this session", e);
        }
    }
}
