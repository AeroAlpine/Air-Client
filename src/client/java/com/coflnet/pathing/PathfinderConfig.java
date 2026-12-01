package com.coflnet.pathing;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

/** Global Baritone tuning (Pathfinder tab), saved in CoflSky/pathfinder.json. */
public final class PathfinderConfig {
    /** Use the independent A* corridor for mob chases and destination walking. */
    public boolean corridorPathing = true;
    /** Jumps (ascends, high jumps). The lowballer forbids them for itself anyway. */
    public boolean allowJumps = true;
    public boolean serverRotationView;
    public boolean movementDiagnostics = true;
    public boolean allowParkour = true;
    public boolean allowSprint = true;
    /** Extra cost of every jump; higher = jumps only when they save a lot. */
    public double jumpPenalty = 2.0;
    /** A* heuristic weight: higher = faster search, slightly less optimal paths. */
    public double costHeuristic = 3.0;
    /** A single movement that takes longer than this is treated as failed (Baritone default 100). */
    public int movementTimeoutTicks = 100;
    /** Max time Baritone searches before it gives up on a path. */
    public long failureTimeoutMs = 3500L;
    /**
     * Extra cost (ticks) per side where the next block borders a drop of 2+
     * blocks: paths keep a gap to edges when there is room. 0 = off.
     */
    public double edgeSafetyCost = 2.0;
    /** Extra cost (ticks) per side where the next block touches a wall at body height. */
    public double wallSafetyCost = 0.5;

    /** Detect stuck situations and make Baritone avoid those blocks next time. */
    public boolean learnFromFaults = true;
    /** Cost multiplier added per fault at a block (1 fault = x(1+strength)). */
    public double faultPenaltyStrength = 3.0;
    /** Faults needed before a block is avoided at all (one-off lag is ignored). */
    public double faultMinCount = 2.0;
    /** Highest cost multiplier a learned fault can give. */
    public double faultMaxMultiplier = 10.0;
    /** Learned faults fade away with this half-life. */
    public double faultHalfLifeHours = 24.0;
    /** Write every detected fault to the chat. */
    public boolean showFaultsInChat = false;

    /** Aspect of the Void while pathing: OFF, TELEPORT, ETHERWARP or BOTH. */
    public String aotvMode = "OFF";
    /** Blocks a normal right-click teleport goes (8 + tuned transmission). */
    public int aotvTeleportBlocks = 12;
    /** Only warp when it saves at least as much time as walking this many blocks. */
    public int aotvMinGain = 6;
    /**
     * Extra cost of one etherwarp in ticks on top of the time it really takes (switching,
     * sneaking, turning): stands for the mana. Higher = etherwarp only for clearly better routes.
     */
    public double etherwarpCostTicks = 18.0;
    /** Extra cost of one teleport (mana) in ticks. */
    public double teleportCostTicks = 3.0;
    /** Most etherwarps planned in a row. */
    public int etherwarpMaxChain = 20;
    /** Old shared value; kept so old configs migrate cleanly. */
    public double warpRotationSpeed = 650.0;
    /** How fast the camera turns while lining up an etherwarp (degrees per second). */
    public double etherwarpRotationSpeed = 650.0;
    /** How fast the camera turns while lining up a teleport (degrees per second). */
    public double teleportRotationSpeed = 650.0;
    /** How fast the view (= walking direction) turns while walking (degrees per second). */
    public double pathTurnDegPerSec = 600.0;

    /** Static NPCs / mobs that block the way count as obstacles. */
    public boolean avoidStandingEntities = true;
    /** After a server setback: no parkour / sprint jumps for a while and in that area. */
    public boolean setbackGuard = true;
    /** Dashed path line on the floor and a box on the bot's target (replaces Baritone's render). */
    public boolean showPathOverlay = true;
    /** Path recorder: every pathing run is written to logs/pathfinder (plan vs. what happened). */
    public boolean recordPaths = true;
    /** One summary line in chat after each recorded run. */
    public boolean recorderChat = true;
    /** How calm the camera moves while a bot walks (0 = snappy, 100 = very calm). */
    public double movementCalmness = 70.0;
    /** Walk Baritone's path as a tightened line (LineFollower) instead of block by block. */
    public boolean lineFollow = true;
    /** How much the camera looks around while walking (drift, side glances, idle glances), 0-100 %; 0 = never. */
    public double lookAround = 40.0;
    /** Maximum Baritone yaw change per tick. At 90 degrees, stationary turns can use the full step. */
    public double maxTurnPerTick = 60.0;

    /** Bumped when defaults change; older files (no field = 0) get the new defaults once. */
    public int configVersion;
    static final int CURRENT_VERSION = 6;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile PathfinderConfig instance;

    public static PathfinderConfig get() {
        PathfinderConfig current = instance;
        if (current == null) {
            synchronized (PathfinderConfig.class) {
                if (instance == null) {
                    instance = load();
                }
                current = instance;
            }
        }
        return current;
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("CoflSky").resolve("pathfinder.json");
    }

    private static PathfinderConfig load() {
        try {
            Path path = file();
            if (Files.exists(path)) {
                PathfinderConfig loaded = GSON.fromJson(Files.readString(path), PathfinderConfig.class);
                if (loaded != null) {
                    loaded.migrate();
                    loaded.clamp();
                    return loaded;
                }
            }
        } catch (Exception e) {
            System.out.println("[Pathfinder] Config nicht lesbar: " + e.getMessage());
        }
        PathfinderConfig fresh = new PathfinderConfig();
        fresh.configVersion = CURRENT_VERSION;
        return fresh;
    }

    private void migrate() {
        if (configVersion < 2) {
            // old defaults were too strict for lag (20 ticks) and kept faults too long
            movementTimeoutTicks = Math.max(movementTimeoutTicks, 100);
            faultHalfLifeHours = Math.min(faultHalfLifeHours, 24.0);
            failureTimeoutMs = 3500L;
            edgeSafetyCost = 2.0;
            wallSafetyCost = 0.5;
            faultMinCount = 2.0;
            faultMaxMultiplier = 10.0;
            avoidStandingEntities = true;
            setbackGuard = true;
            configVersion = 2;
            save();
        }
        if (configVersion < 3) {
            // etherwarp chains used to stop at 3; warp turn speed is new
            if (etherwarpMaxChain <= 3) {
                etherwarpMaxChain = 20;
            }
            if (warpRotationSpeed <= 0) {
                warpRotationSpeed = 650.0;
            }
            configVersion = 3;
            save();
        }
        if (configVersion < 4) {
            // warp a little more readily (only values still at the old defaults)
            if (etherwarpCostTicks == 25.0) {
                etherwarpCostTicks = 18.0;
            }
            if (teleportCostTicks == 4.0) {
                teleportCostTicks = 3.0;
            }
            if (aotvMinGain == 8) {
                aotvMinGain = 6;
            }
            configVersion = 4;
            save();
        }
        if (configVersion < 5) {
            // rotation is now one fast, configurable limit (old 95 deg/tick snaps are gone)
            if (maxTurnPerTick < 10.0 || maxTurnPerTick > 60.0) {
                maxTurnPerTick = 60.0;
            }
            configVersion = 5;
            save();
        }
        if (configVersion < 6) {
            // separate etherwarp / teleport turn speeds; old config has one shared value
            etherwarpRotationSpeed = warpRotationSpeed > 0 ? warpRotationSpeed : 650.0;
            teleportRotationSpeed = warpRotationSpeed > 0 ? warpRotationSpeed : 650.0;
            configVersion = 6;
            save();
        }
    }

    void clamp() {
        jumpPenalty = clamp(jumpPenalty, 0.0, 20.0);
        costHeuristic = clamp(costHeuristic, 1.0, 5.0);
        movementTimeoutTicks = (int) clamp(movementTimeoutTicks, 10, 200);
        failureTimeoutMs = (long) clamp(failureTimeoutMs, 1000, 10_000);
        edgeSafetyCost = clamp(edgeSafetyCost, 0.0, 10.0);
        wallSafetyCost = clamp(wallSafetyCost, 0.0, 5.0);
        faultMinCount = clamp(faultMinCount, 1.0, 5.0);
        faultMaxMultiplier = clamp(faultMaxMultiplier, 2.0, 60.0);
        faultPenaltyStrength = clamp(faultPenaltyStrength, 0.5, 20.0);
        faultHalfLifeHours = clamp(faultHalfLifeHours, 1.0, 24.0 * 30);
        aotvTeleportBlocks = (int) clamp(aotvTeleportBlocks, 4, 20);
        movementCalmness = clamp(movementCalmness, 0.0, 100.0);
        aotvMinGain = (int) clamp(aotvMinGain, 3, 40);
        etherwarpCostTicks = clamp(etherwarpCostTicks, 0.0, 200.0);
        teleportCostTicks = clamp(teleportCostTicks, 0.0, 100.0);
        etherwarpMaxChain = (int) clamp(etherwarpMaxChain, 1, 20);
        maxTurnPerTick = clamp(maxTurnPerTick, 2.0, baritone.api.Settings.MAX_WALK_TURN_PER_TICK);
        warpRotationSpeed = clamp(warpRotationSpeed, 120.0, TurnProfile.HUMAN_MAX_DEG_PER_SEC);
        etherwarpRotationSpeed = clamp(etherwarpRotationSpeed, 120.0, TurnProfile.HUMAN_MAX_DEG_PER_SEC);
        teleportRotationSpeed = clamp(teleportRotationSpeed, 120.0, TurnProfile.HUMAN_MAX_DEG_PER_SEC);
        // 360 was the first default; the player's own turns peak at ~600 deg/s
        if (pathTurnDegPerSec <= 0 || pathTurnDegPerSec == 360.0) pathTurnDegPerSec = 600.0;
        pathTurnDegPerSec = clamp(pathTurnDegPerSec, 60.0, 1200.0);
        if (aotvMode == null || aotvMode.isBlank()) {
            aotvMode = "OFF";
        }
    }

    private static double clamp(double value, double min, double max) {
        return Double.isNaN(value) ? min : Math.max(min, Math.min(max, value));
    }

    public void save() {
        try {
            clamp();
            Path path = file();
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(this));
        } catch (Exception e) {
            System.out.println("[Pathfinder] Config nicht speicherbar: " + e.getMessage());
        }
    }
}
