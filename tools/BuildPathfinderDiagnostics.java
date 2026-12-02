import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipInputStream;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;

import static org.objectweb.asm.Opcodes.*;

/** Adds the current diagnostics and camera view to the archived ahfix.1 binary. */
public final class BuildPathfinderDiagnostics {
    private static final String FOLLOW = "pingplus/voicechat/client/FollowFeature";
    private static final String PATHING = "com/coflnet/pathing/";
    private static final String VISUALS = PATHING + "PathVisuals";
    private static final String CLIENT = "Lnet/minecraft/client/Minecraft;";
    private static final String GUI = "pingplus/voicechat/client/gui/ClickGuiScreen";
    private static final String NPC_FLIPPER = "com/coflnet/ahflipper/NpcFlipper";
    private static final String MODULES = "pingplus/voicechat/client/gui/SkyblockModules";
    private static final String CAMERA = "pingplus/voicechat/mixin/client/ShoulderCamCameraMixin";
    private static final String SETBACK = "com/coflnet/mixin/PathSetbackMixin.class";
    private static final String MOVEMENT_PACKETS = "com/coflnet/mixin/PathMovementPacketsMixin.class";
    private static final String BARITONE = "META-INF/jars/baritone-air-1.19.0+air.1.jar";
    private static final String EXECUTOR = "baritone/pathing/path/PathExecutor";
    private static final String LOOK = "baritone/behavior/LookBehavior";
    private static final String ROTATION = "Lbaritone/api/utils/Rotation;";
    private static final String MOVEMENT = "baritone/pathing/movement/Movement";
    private static final String DIRECT_LINE = "baritone/pathing/path/DirectWalkLine";
    private static final String PLAYER_INPUT = "baritone/utils/PlayerMovementInput";
    private static final String LEAVES = "baritone/pathing/movement/LeafClearance";
    private static final String MOVE_HELPER = "baritone/pathing/movement/MovementHelper";
    private static final String HIGH_ASCEND = "baritone/pathing/movement/movements/MovementHighAscend";
    private static final String VISIBLE_GOAL = PATHING + "VisibleGoal";
    private static final String BLOCK_STATE = "Lnet/minecraft/world/level/block/state/BlockState;";
    private static final String BLOCK_POS = "Lnet/minecraft/core/BlockPos;";
    private static final String TERNARY = "baritone/pathing/precompute/Ternary";
    private static final String HIGH_INPUTS = "Lbaritone/pathing/movement/CalculationContext;IIILnet/minecraft/core/Direction;";
    private static final String MOVE_RESULT = "baritone/utils/pathing/MutableMoveResult";
    private static final String BASELINE = "0.4.1-ahfix.1";
    private static final String VERSION = "0.4.1-ahfix.diagnostics.23";

    public static void main(String[] args) throws IOException {
        if (args.length != 3) throw new IllegalArgumentException("Expected original JAR, compiled client classes, output JAR");
        Path original = Path.of(args[0]), classes = Path.of(args[1]), output = Path.of(args[2]);
        try (ZipFile jar = new ZipFile(original.toFile())) {
            String manifest = new String(read(jar, jar.getEntry("fabric.mod.json")), StandardCharsets.UTF_8);
            if (!manifest.contains("\"version\":\"" + BASELINE + "\"")) {
                throw new IllegalArgumentException("The input JAR must be ahfix.1");
            }
            manifest = manifest.replace("\"version\":\"" + BASELINE + "\"", "\"version\":\"" + VERSION + "\"")
                    .replace("\"com.coflnet.CoflModClient\"]", "\"com.coflnet.CoflModClient\",\"com.coflnet.pathing.PathVisuals\",\"com.coflnet.interactions.AirMapRecorder\",\"com.coflnet.ahflipper.NpcFlipper\"]");
            if (!manifest.contains("com.coflnet.pathing.PathVisuals")) throw new IllegalStateException("Missing client entry point");
            try (var out = new ZipOutputStream(Files.newOutputStream(output))) {
                for (ZipEntry entry : jar.stream().toList()) {
                    if (entry.isDirectory()) continue;
                    String name = entry.getName();
                    byte[] bytes = switch (name) {
                        case "pingplus/voicechat/client/KillAuraFeature.class" -> mergeMethods(read(jar, entry), Files.readAllBytes(classes.resolve(name)),
                                "tick", "valid");
                        case "com/coflnet/mining/bot/CommissionBot.class" -> mergeMethods(read(jar, entry), Files.readAllBytes(classes.resolve(name)),
                                "selectWeapon", "swordSlot", "readyForCombat", "toolAfterWarp");
                        case PATHING + "WarpPlanner.class" -> mergeMethods(read(jar, entry), Files.readAllBytes(classes.resolve(name)),
                                "simulateTeleport", "fallToGround", "fitTeleport", "teleportFloor");
                        case PATHING + "AotvAssist.class" -> patchWarps(read(jar, entry), Files.readAllBytes(classes.resolve(name)));
                        case FOLLOW + ".class" -> mergeMethods(patchCommissionWalk(read(jar, entry), Files.readAllBytes(classes.resolve(name))),
                                Files.readAllBytes(classes.resolve(name)), "findTarget", "effectiveDistance", "rebuildQueue", "pollQueue", "lambda$pollQueue$0");
                        case PATHING + "FaultMemory.class" -> mergeMethods(read(jar, entry), Files.readAllBytes(classes.resolve(name)), "extraWalkTicks");
                        case PATHING + "EntityObstacles.class" -> mergeMethods(read(jar, entry), Files.readAllBytes(classes.resolve(name)), "setTarget", "setCombatTarget");
                        case PATHING + "WalkSearch.class" -> Files.readAllBytes(classes.resolve(name));
                        case "com/coflnet/flipper/FlipperConfig.class",
                             "com/coflnet/flipper/trading/BazaarChatEvent.class",
                             "com/coflnet/flipper/trading/BazaarDailyLimit.class",
                             "com/coflnet/flipper/trading/BazaarDailyLimit$1.class",
                             "com/coflnet/flipper/trading/BazaarDailyLimit$Data.class" -> Files.readAllBytes(classes.resolve(name));
                        case "com/coflnet/flipper/trading/Trader.class" -> mergeMethods(read(jar, entry),
                                Files.readAllBytes(classes.resolve(name)), "isAhPriority", "closeBazaarGui",
                                "handOverGui", "createSellOfferFromInventory", "bazaarProductId", "placeBuyOrder",
                                "itemModePlans", "onChatEvent", "sendCommand", "lambda$sendCommand$0", "searchProductOnce", "fitsDailyBudget", "placeNewBuyOrders", "replaceWorstOrderIfWorthwhile", "processBuyEntry",
                                "isNpcTrade", "maybeReconcile", "click", "clickDelay", "clickByName", "clickExactName", "currentGui", "lambda$currentGui$0",
                                "openInventoryProduct", "lambda$openInventoryProduct$0", "rightClickInventoryProduct", "openSellForm",
                                "clickMenuButton", "lambda$clickMenuButton$0", "submitFlip", "cancelInOptions", "listClaimed",
                                "confirmCancel", "cancelBuyOrder", "cancelBuyOrdersBatch", "cancelSellOffer");
                        case "com/coflnet/flipper/trading/ScreenUtil.class" -> patchOrderScan(read(jar, entry),
                                Files.readAllBytes(classes.resolve(name)));
                        case "com/coflnet/ahflipper/AhFlipperMod.class" -> mergeMethods(read(jar, entry),
                                Files.readAllBytes(classes.resolve(name)), "isBusy");
                        case "com/coflnet/ahflipper/AutomationGate.class",
                             "com/coflnet/mixin/FlipperSignFillMixin.class" -> Files.readAllBytes(classes.resolve(name));
                        case MODULES + ".class" -> mergeMethods(patchBazaarSettings(patch(read(jar, entry))), Files.readAllBytes(classes.resolve(name)),
                                "<clinit>", "npcFlipperSettings", "lambda$npcFlipperSettings$0", "lambda$npcFlipperSettings$1");
                        case "com/coflnet/mining/bot/RouteWalker.class", "com/coflnet/mining/bot/DwarvenMiner.class",
                             "com/coflnet/mining/bot/DwarvenMiner$State.class", "com/coflnet/mining/bot/DwarvenMiner$1.class",
                             PATHING + "SneakControl.class" -> Files.readAllBytes(classes.resolve(name));
                        case PATHING + "BaritoneWalk.class" -> patch(read(jar, entry));
                        case BARITONE -> patchBaritone(read(jar, entry), classes);
                        case "fabric.mod.json" -> manifest.getBytes(StandardCharsets.UTF_8);
                        case "assets/voicechat/lang/en_us.json" -> {
                            String lang = new String(read(jar, entry), StandardCharsets.UTF_8);
                            yield lang.replaceFirst("\\{", "{\n  \"key.category.voicechat.air_map\": \"Air Client 3D Map\","
                                    + "\n  \"key.voicechat.air_map\": \"Record 3D Air Map\","
                                    + "\n  \"keybinding.coflmod.npc_flipper\": \"NPC Flipper\","
                                    + "\n  \"key.category.coflnet.npc_flipper\": \"Air NPC Flipper\",")
                                    .getBytes(StandardCharsets.UTF_8);
                        }
                        case CAMERA + ".class", SETBACK -> Files.readAllBytes(classes.resolve(name));
                        case "coflmod.client.mixins.json" -> patchMixinList(read(jar, entry));
                        case GUI + ".class", VISIBLE_GOAL + ".class",
                             PATHING + "PathfinderConfig.class",
                             PATHING + "PathRecorder.class",
                             "pingplus/voicechat/client/FrameHooks.class" -> patch(read(jar, entry));
                        default -> read(jar, entry);
                    };
                    write(out, name, bytes);
                }
                write(out, MOVEMENT_PACKETS, Files.readAllBytes(classes.resolve(MOVEMENT_PACKETS)));
                String recorder = "com/coflnet/interactions/AirMapRecorder";
                for (String suffix : new String[]{".class", "$Recording.class", "$Chunk.class"}) {
                    write(out, recorder + suffix, Files.readAllBytes(classes.resolve(recorder + suffix)));
                }
                Path ah = classes.resolve("com/coflnet/ahflipper");
                try (var files = Files.list(ah)) {
                    for (Path file : files.filter(p -> p.getFileName().toString().matches("(?:NpcFlipper|NpcFlipProgress)(?:\\$.*)?\\.class")).toList()) {
                        write(out, "com/coflnet/ahflipper/" + file.getFileName(), Files.readAllBytes(file));
                    }
                }
                Path visuals = classes.resolve(VISUALS);
                try (var files = Files.list(visuals.getParent())) {
                    for (Path file : files.filter(p -> p.getFileName().toString().matches("(?:PathVisuals|PathPacketTrace|CombatRoutes)(?:\\$.*)?\\.class")).toList()) {
                        write(out, PATHING + file.getFileName(), Files.readAllBytes(file));
                    }
                }
            }
        }
    }

    private static byte[] patchBazaarSettings(byte[] original) {
        var reader = new ClassReader(original);
        var type = new ClassNode();
        reader.accept(type, 0);
        for (var method : type.methods) {
            if (!method.name.startsWith("lambda$bazaarFlipper$")) continue;
            for (var insn : method.instructions) {
                if (!(insn instanceof LdcInsnNode literal) || !"Item mode".equals(literal.cst)) continue;
                var before = new InsnList();
                before.add(new InsnNode(DUP));
                before.add(new MethodInsnNode(INVOKESTATIC, MODULES, "npcFlipperSettings", "(L" + MODULES + "$Builder;)V", false));
                method.instructions.insertBefore(insn, before);
                return writeType(reader, type);
            }
        }
        throw new IllegalStateException("Bazaar settings builder missing");
    }

    private static byte[] patchOrderScan(byte[] original, byte[] compiled) {
        var reader = new ClassReader(original);
        var type = new ClassNode();
        reader.accept(type, 0);
        method(type, "scanOrders", "()Ljava/util/List;").name = "scanAllOrders";
        return mergeMethods(writeType(reader, type), compiled, "scanOrders", "scanNonReservedOrdersOnClient", "isNpcOrder", "reservedStack", "matchesOrderEntry", "findOrderSlot");
    }

    private static byte[] patchMixinList(byte[] bytes) {
        String list = new String(bytes, StandardCharsets.UTF_8);
        if (!list.contains("\"PathSetbackMixin\"")) throw new IllegalStateException("Missing position packet mixin");
        return list.replace("\"PathSetbackMixin\"", "\"PathSetbackMixin\", \"PathMovementPacketsMixin\"")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] patchBaritone(byte[] bytes, Path clientClasses) throws IOException {
        Path project = clientClasses.toAbsolutePath().getParent().getParent().getParent().getParent();
        Path compiled = project.resolve("baritone/build/classes/java/main");
        var buffer = new ByteArrayOutputStream();
        try (var in = new ZipInputStream(new ByteArrayInputStream(bytes)); var out = new ZipOutputStream(buffer)) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null;) {
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                byte[] contents = in.readAllBytes();
                contents = switch (name) {
                    case "baritone/pathing/movement/movements/MovementWarp.class" ->
                            mergeMethods(contents, Files.readAllBytes(compiled.resolve(name)), "updateState");
                    case EXECUTOR + ".class" -> patchExecutor(contents, Files.readAllBytes(compiled.resolve(name)));
                    case "baritone/pathing/calc/AStarPathFinder.class" -> patchSearch(contents);
                    case MOVEMENT + ".class", MOVE_HELPER + ".class", HIGH_ASCEND + ".class" -> patch(contents);
                    case LOOK + ".class" -> patchWalkingTurn(contents, Files.readAllBytes(compiled.resolve(name)));
                    case "baritone/pathing/movement/movements/MovementDescend.class" -> patchDescend(contents, Files.readAllBytes(compiled.resolve(name)));
                    case PLAYER_INPUT + ".class" -> Files.readAllBytes(compiled.resolve(name));
                    default -> contents;
                };
                write(out, name, contents);
            }
            for (String name : new String[]{DIRECT_LINE, LEAVES, "baritone/pathing/movement/RouteSafety", "baritone/pathing/movement/RouteSafety$Rejected"}) {
                write(out, name + ".class", Files.readAllBytes(compiled.resolve(name + ".class")));
            }
        }
        return buffer.toByteArray();
    }

    private static byte[] mergeMethods(byte[] original, byte[] compiled, String... names) {
        var reader = new ClassReader(original);
        var type = new ClassNode();
        reader.accept(type, 0);
        var source = new ClassNode();
        new ClassReader(compiled).accept(source, 0);
        for (String name : names) {
            var additions = source.methods.stream().filter(m -> m.name.equals(name)).toList();
            if (additions.isEmpty()) throw new IllegalStateException(name);
            for (var replacement : additions) {
                type.methods.removeIf(m -> m.name.equals(name) && m.desc.equals(replacement.desc));
                type.methods.add(replacement);
            }
        }
        return writeType(reader, type);
    }

    private static byte[] writeType(ClassReader reader, ClassNode type) {
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static byte[] patchWarps(byte[] bytes, byte[] compiled) {
        var reader = new ClassReader(patch(bytes));
        var type = new ClassNode();
        reader.accept(type, 0);
        type.methods.stream().filter(m -> m.name.equals("runStep")).findFirst().orElseThrow().name = "advanceWarp";
        return mergeMethods(writeType(reader, type), compiled, "runStep", "execute", "canEtherwarp",
                "etherwarpAllowed", "finish", "start", "teleportLands", "holdForward");
    }

    private static byte[] patchExecutor(byte[] bytes, byte[] compiled) {
        var reader = new ClassReader(mergeMethods(patch(bytes), compiled, "rejoinAfterLanding"));
        var type = new ClassNode();
        reader.accept(type, 0);
        type.fields.add(new FieldNode(ACC_PRIVATE, "landingWalk", "Lbaritone/pathing/movement/movements/MovementTraverse;", null, null));
        type.fields.add(new FieldNode(ACC_PRIVATE, "landingTicks", "I", null, null));
        method(type, "onTick", "()Z").name = "tickExistingPath";
        var wrapper = new MethodNode(ACC_PUBLIC, "onTick", "()Z", null, null);
        var code = wrapper.instructions;
        var normal = new LabelNode();
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new MethodInsnNode(INVOKESPECIAL, EXECUTOR, "rejoinAfterLanding", "()Z", false));
        code.add(new JumpInsnNode(IFEQ, normal));
        code.add(new InsnNode(ICONST_0));
        code.add(new InsnNode(IRETURN));
        code.add(normal);
        code.add(new FrameNode(F_SAME, 0, null, 0, null));
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new MethodInsnNode(INVOKESPECIAL, EXECUTOR, "tickExistingPath", "()Z", false));
        code.add(new InsnNode(IRETURN));
        type.methods.add(wrapper);
        return writeType(reader, type);
    }

    private static byte[] patchSearch(byte[] bytes) {
        var reader = new ClassReader(bytes);
        var type = new ClassNode();
        reader.accept(type, 0);
        for (var m : type.methods) for (var n : m.instructions.toArray()) {
            if (n instanceof MethodInsnNode call && call.owner.equals("baritone/pathing/movement/Moves") && call.name.equals("apply")) {
                String args = "(L" + call.owner + ";" + call.desc.substring(1);
                m.instructions.set(call, new MethodInsnNode(INVOKESTATIC, "baritone/pathing/movement/RouteSafety", "apply", args, false));
                return writeType(reader, type);
            }
        }
        throw new IllegalStateException("Missing A* move expansion");
    }

    private static byte[] patchDescend(byte[] bytes, byte[] compiled) {
        var reader = new ClassReader(bytes);
        var type = new ClassNode();
        reader.accept(type, 0);
        var source = new ClassNode();
        new ClassReader(compiled).accept(source, 0);
        String desc = "(Lbaritone/pathing/movement/CalculationContext;IIIIIL" + MOVE_RESULT + ";)V";
        var original = method(type, "cost", desc);
        original.name = "costAfterGateCheck";
        original.access = ACC_PRIVATE | ACC_STATIC;
        type.methods.add(method(source, "cost", desc));
        type.methods.add(method(source, "closedGate", "(" + BLOCK_STATE + ")Z"));
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static byte[] patchWalkingTurn(byte[] original, byte[] compiled) {
        var reader = new ClassReader(original);
        var type = new ClassNode();
        reader.accept(type, 0);
        var source = new ClassNode();
        new ClassReader(compiled).accept(source, 0);
        String turnDescriptor = "(" + ROTATION + ")" + ROTATION;
        type.fields.add(new FieldNode(ACC_PRIVATE, "movementRotation", ROTATION, null, null));
        type.methods.add(method(source, "movementTurn", turnDescriptor));
        int replaced = 0;
        for (MethodNode m : type.methods) {
            for (var insn : m.instructions.toArray()) {
                if ((m.name.equals("onPlayerUpdate") || m.name.equals("onPlayerRotationMove"))
                        && insn instanceof MethodInsnNode call && call.owner.equals(LOOK) && call.name.equals("limitTurn")) {
                    call.name = "movementTurn";
                    replaced++;
                }
                if (m.name.equals("onTick") && insn instanceof MethodInsnNode call && call.name.equals("tick")
                        && call.owner.equals(LOOK + "$AimProcessor")) {
                    m.instructions.insertBefore(insn, clearMovementRotation());
                    replaced++;
                }
            }
            if (m.name.equals("onWorldEvent")) {
                m.instructions.insert(clearMovementRotation());
                replaced++;
            }
        }
        if (replaced != 4) throw new IllegalStateException("Unexpected LookBehavior layout: " + replaced);
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static InsnList clearMovementRotation() {
        var code = new InsnList();
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new InsnNode(ACONST_NULL));
        code.add(new FieldInsnNode(PUTFIELD, LOOK, "movementRotation", ROTATION));
        return code;
    }

    private static byte[] patchCommissionWalk(byte[] bytes, byte[] compiled) {
        var reader = new ClassReader(bytes);
        var type = new ClassNode();
        reader.accept(type, 0);
        var source = new ClassNode();
        new ClassReader(compiled).accept(source, 0);
        String args = "(" + BLOCK_POS + "IZ)V";
        for (var m : type.methods) for (var node : m.instructions.toArray()) {
            if (node instanceof MethodInsnNode call && call.owner.equals(PATHING + "EntityObstacles") && call.name.equals("setTarget"))
                call.name = "setCombatTarget";
        }
        var original = method(type, "walkTo", args);
        original.name = "setWalkGoal";
        original.access = ACC_PRIVATE | ACC_STATIC;
        type.fields.stream().filter(f -> f.name.equals("WALK")).findFirst().orElseThrow().access &= ~ACC_FINAL;
        type.fields.add(new FieldNode(ACC_PRIVATE | ACC_STATIC, "commissionWalk", "Z", null, null));
        type.methods.add(method(source, "walkTo", args));
        type.methods.add(method(source, "walkCommissionTo", args));
        type.methods.add(method(source, "commissionStandBlock", "(Lnet/minecraft/world/level/Level;" + BLOCK_POS + ")" + BLOCK_POS));
        type.methods.add(method(source, "arrivalCell", "(Lnet/minecraft/client/player/LocalPlayer;L" + PATHING + "BaritoneWalk;)" + BLOCK_POS));
        type.methods.add(method(source, "requestWalk", "(" + BLOCK_POS + "IZZ)V"));
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static byte[] patch(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassNode type = new ClassNode();
        reader.accept(type, 0);
        switch (type.name) {
            case PATHING + "BaritoneWalk" -> {
                var goal = method(type, "inGoal", "(Lnet/minecraft/client/player/LocalPlayer;)Z");
                boolean found = false;
                for (var node : goal.instructions.toArray()) {
                    if (node instanceof MethodInsnNode call && call.name.equals("blockPosition")) {
                        goal.instructions.insertBefore(call, new VarInsnNode(ALOAD, 0));
                        goal.instructions.set(call, new MethodInsnNode(INVOKESTATIC, FOLLOW, "arrivalCell",
                                "(Lnet/minecraft/client/player/LocalPlayer;L" + PATHING + "BaritoneWalk;)" + BLOCK_POS, false));
                        found = true;
                    }
                }
                if (!found) throw new IllegalStateException("Missing walk arrival check");
            }
            case EXECUTOR -> replaceSmoothingTarget(method(type, "smoothingTarget", "(Lbaritone/api/utils/BetterBlockPos;)I"));
            case MOVEMENT -> {
                for (String name : new String[]{"preTurn", "noTurnBack", "noLookBack"}) guardCarrot(method(type, name, "()V"));
            }
            case MOVE_HELPER -> {
                for (String name : new String[]{"canWalkThroughBlockState", "fullyPassableBlockState", "canWalkOnBlockState"}) {
                    patchLeafState(method(type, name, "(" + BLOCK_STATE + ")L" + TERNARY + ";"));
                }
            }
            case HIGH_ASCEND -> patchHighJump(method(type, "cost", "(" + HIGH_INPUTS + "L" + MOVE_RESULT + ";)V"));
            case VISIBLE_GOAL -> patchVisibleGoal(method(type, "standable", "(Lnet/minecraft/world/level/Level;" + BLOCK_POS + ")Z"));
            case GUI -> {
                patchGui(method(type, "buildLegacyPathfinderCategory", "()V"));
                patchNpcHotkey(method(type, "init", "()V"));
                method(type, "resetKeys", "()V").instructions.insert(
                        new MethodInsnNode(INVOKESTATIC, NPC_FLIPPER, "resetKey", "()V", false));
            }
            case MODULES -> patchModule(method(type, "lambda$pathfinder$1", "(L" + PATHING + "PathfinderConfig;L" + MODULES + "$Builder;)V"));
            case PATHING + "PathfinderConfig" -> patchConfig(type);
            case PATHING + "PathRecorder" -> patchRecorder(type);
            case PATHING + "AotvAssist" -> patchWarpTimer(type);
            case "pingplus/voicechat/client/FrameHooks" -> patchFrames(method(type, "run", "(" + CLIENT + ")V"));
            default -> throw new IllegalArgumentException(type.name);
        }
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static void patchLeafState(MethodNode method) {
        var valid = new LabelNode();
        var code = new InsnList();
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new MethodInsnNode(INVOKESTATIC, LEAVES, "isLeaves", "(" + BLOCK_STATE + ")Z", false));
        code.add(new JumpInsnNode(IFEQ, valid));
        code.add(new FieldInsnNode(GETSTATIC, TERNARY, "NO", "L" + TERNARY + ";"));
        code.add(new InsnNode(ARETURN));
        code.add(valid);
        code.add(new FrameNode(F_SAME, 0, null, 0, null));
        method.instructions.insert(code);
    }

    private static void patchVisibleGoal(MethodNode method) {
        var valid = new LabelNode();
        var code = new InsnList();
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new VarInsnNode(ALOAD, 1));
        code.add(new MethodInsnNode(INVOKEVIRTUAL, "net/minecraft/core/BlockPos", "below", "()" + BLOCK_POS, false));
        code.add(new MethodInsnNode(INVOKEVIRTUAL, "net/minecraft/world/level/Level", "getBlockState", "(" + BLOCK_POS + ")" + BLOCK_STATE, false));
        code.add(new MethodInsnNode(INVOKESTATIC, LEAVES, "isLeaves", "(" + BLOCK_STATE + ")Z", false));
        code.add(new JumpInsnNode(IFEQ, valid));
        code.add(new InsnNode(ICONST_0));
        code.add(new InsnNode(IRETURN));
        code.add(valid);
        code.add(new FrameNode(F_SAME, 0, null, 0, null));
        method.instructions.insert(code);
    }

    private static void patchHighJump(MethodNode method) {
        int heightAssignments = 0;
        for (var instruction : method.instructions.toArray()) {
            if (!(instruction instanceof FieldInsnNode field) || field.getOpcode() != PUTFIELD
                    || !field.owner.equals(MOVE_RESULT) || !field.name.equals("y")) continue;
            if (++heightAssignments != 2) continue;
            var valid = new LabelNode();
            var code = new InsnList();
            code.add(new VarInsnNode(ALOAD, 0));
            for (int local = 1; local <= 3; local++) code.add(new VarInsnNode(ILOAD, local));
            code.add(new VarInsnNode(ALOAD, 4));
            code.add(new MethodInsnNode(INVOKESTATIC, LEAVES, "highJumpClear", "(" + HIGH_INPUTS + ")Z", false));
            code.add(new JumpInsnNode(IFNE, valid));
            code.add(new InsnNode(RETURN));
            code.add(valid);
            code.add(new FrameNode(F_SAME, 0, null, 0, null));
            method.instructions.insert(instruction, code);
            return;
        }
        throw new IllegalStateException("High jump landing assignment was not found");
    }

    private static void replaceSmoothingTarget(MethodNode method) {
        method.instructions.clear();
        method.tryCatchBlocks.clear();
        if (method.localVariables != null) method.localVariables.clear();
        var code = method.instructions;
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new FieldInsnNode(GETFIELD, EXECUTOR, "ctx", "Lbaritone/api/utils/IPlayerContext;"));
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new FieldInsnNode(GETFIELD, EXECUTOR, "path", "Lbaritone/api/pathing/calc/IPath;"));
        code.add(new MethodInsnNode(INVOKEINTERFACE, "baritone/api/pathing/calc/IPath", "movements", "()Ljava/util/List;", true));
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new FieldInsnNode(GETFIELD, EXECUTOR, "pathPosition", "I"));
        code.add(new VarInsnNode(ALOAD, 1));
        code.add(new MethodInsnNode(INVOKESTATIC, DIRECT_LINE, "target",
                "(Lbaritone/api/utils/IPlayerContext;Ljava/util/List;ILbaritone/api/utils/BetterBlockPos;)I", false));
        code.add(new InsnNode(IRETURN));
    }

    private static void guardCarrot(MethodNode method) {
        var normal = new LabelNode();
        var head = new InsnList();
        head.add(new VarInsnNode(ALOAD, 0));
        head.add(new FieldInsnNode(GETFIELD, MOVEMENT, "carrot", "Lnet/minecraft/world/phys/Vec3;"));
        head.add(new JumpInsnNode(IFNULL, normal));
        head.add(new InsnNode(RETURN));
        head.add(normal);
        head.add(new FrameNode(F_SAME, 0, null, 0, null));
        method.instructions.insert(head);
    }

    private static void patchGui(MethodNode method) {
        for (var instruction : method.instructions.toArray()) {
            if (instruction instanceof LdcInsnNode label && "Allow jumps".equals(label.cst)) {
                var loadCategory = label.getPrevious();
                var loadScreen = loadCategory.getPrevious();
                if (!(loadCategory instanceof VarInsnNode category) || category.var != 1
                        || !(loadScreen instanceof VarInsnNode screen) || screen.var != 0) {
                    throw new IllegalStateException("Unexpected Pathfinder build layout");
                }
                var controls = new InsnList();
                addToggle(controls, "Server rotation view", "serverViewEnabled", "toggleServerView");
                addToggle(controls, "Movement diagnostics", "diagnosticsEnabled", "toggleDiagnostics");
                method.instructions.insertBefore(loadScreen, controls);
                return;
            }
        }
        throw new IllegalStateException("Pathfinder settings were not found");
    }

    private static void patchNpcHotkey(MethodNode method) {
        for (var instruction : method.instructions.toArray()) {
            if (!(instruction instanceof LdcInsnNode label) || !"Bazaar Flipper".equals(label.cst)) continue;
            if (!(label.getPrevious() instanceof VarInsnNode category) || category.getOpcode() != ALOAD
                    || !(label.getNext() instanceof MethodInsnNode mapping) || !"toggleKey".equals(mapping.name)
                    || !(mapping.getNext() instanceof MethodInsnNode row) || !"keyButton".equals(row.name)) {
                throw new IllegalStateException("Unexpected Bazaar key row");
            }
            var key = new InsnList();
            key.add(new VarInsnNode(ALOAD, 0));
            key.add(new VarInsnNode(ALOAD, category.var));
            key.add(new LdcInsnNode("NPC Flipper"));
            key.add(new MethodInsnNode(INVOKESTATIC, NPC_FLIPPER, "toggleKey", mapping.desc, false));
            key.add(new MethodInsnNode(row.getOpcode(), row.owner, row.name, row.desc, row.itf));
            method.instructions.insert(row, key);
            return;
        }
        throw new IllegalStateException("Missing Bazaar key row");
    }

    private static void addToggle(InsnList list, String label, String read, String toggle) {
        list.add(new VarInsnNode(ALOAD, 0));
        list.add(new VarInsnNode(ALOAD, 1));
        list.add(new LdcInsnNode(label));
        list.add(hook(read, "()Ljava/util/function/BooleanSupplier;"));
        list.add(hook(toggle, "()Ljava/lang/Runnable;"));
        list.add(new MethodInsnNode(INVOKEVIRTUAL, GUI, "toggle",
                "(L" + GUI + "$Category;Ljava/lang/String;Ljava/util/function/BooleanSupplier;Ljava/lang/Runnable;)V", false));
    }

    private static void patchModule(MethodNode method) {
        for (var instruction : method.instructions.toArray()) {
            if (instruction instanceof LdcInsnNode label && "Allow jumps".equals(label.cst)) {
                var controls = new InsnList();
                addModuleToggle(controls, "Server rotation view",
                        "Show the last sent yaw and pitch during pathing without camera smoothing.",
                        "serverViewEnabled", "toggleServerView");
                addModuleToggle(controls, "Movement diagnostics",
                        "Show server corrections, path changes and client frame times during pathing.",
                        "diagnosticsEnabled", "toggleDiagnostics");
                method.instructions.insertBefore(label, controls);
                return;
            }
        }
        throw new IllegalStateException("Pathfinder module was not found");
    }

    private static void addModuleToggle(InsnList list, String label, String description, String read, String toggle) {
        String builder = MODULES + "$Builder";
        list.add(new LdcInsnNode(label));
        list.add(new LdcInsnNode(description));
        list.add(hook(read, "()Ljava/util/function/BooleanSupplier;"));
        list.add(hook(toggle, "()Ljava/lang/Runnable;"));
        list.add(new MethodInsnNode(INVOKEVIRTUAL, builder, "toggle",
                "(Ljava/lang/String;Ljava/lang/String;Ljava/util/function/BooleanSupplier;Ljava/lang/Runnable;)L"
                        + builder + ";", false));
    }

    private static void patchConfig(ClassNode type) {
        type.fields.add(new FieldNode(ACC_PUBLIC, "serverRotationView", "Z", null, null));
        type.fields.add(new FieldNode(ACC_PUBLIC, "movementDiagnostics", "Z", null, null));
        var constructor = method(type, "<init>", "()V");
        var defaults = new InsnList();
        defaults.add(new VarInsnNode(ALOAD, 0));
        defaults.add(new InsnNode(ICONST_1));
        defaults.add(new FieldInsnNode(PUTFIELD, type.name, "movementDiagnostics", "Z"));
        for (var instruction : constructor.instructions.toArray()) {
            if (instruction.getOpcode() == RETURN) {
                constructor.instructions.insertBefore(instruction, defaults);
                return;
            }
        }
        throw new IllegalStateException("Pathfinder constructor has no return");
    }

    private static void patchRecorder(ClassNode type) {
        String tickArgs = CLIENT + "Lbaritone/api/IBaritone;";
        var tick = new InsnList();
        tick.add(new VarInsnNode(ALOAD, 0));
        tick.add(new VarInsnNode(ALOAD, 1));
        tick.add(hook("tick", "(" + tickArgs + ")V"));
        method(type, "tick", "(" + tickArgs + "J)V").instructions.insert(tick);

        var packet = new InsnList();
        packet.add(new VarInsnNode(ALOAD, 0));
        for (int local = 1; local <= 5; local += 2) packet.add(new VarInsnNode(DLOAD, local));
        packet.add(hook("onPositionPacket", "(" + CLIENT + "DDD)V"));
        method(type, "onServerTeleport", "(" + CLIENT + "DDD)V").instructions.insert(packet);
    }

    private static void patchWarpTimer(ClassNode type) {
        for (var method : type.methods) {
            for (var instruction : method.instructions.toArray()) {
                if (instruction instanceof FieldInsnNode field && field.getOpcode() == PUTSTATIC
                        && field.name.equals("lastPlanMs")) {
                    method.instructions.insertBefore(field, new InsnNode(DUP2));
                    method.instructions.insert(field, hook("onWarpSearch", "(D)V"));
                    return;
                }
            }
        }
        throw new IllegalStateException("Warp timer was not found");
    }

    private static void patchFrames(MethodNode method) {
        var measure = new InsnList();
        measure.add(new VarInsnNode(ALOAD, 0));
        measure.add(hook("frame", "(" + CLIENT + ")V"));
        method.instructions.insert(measure);
        for (var instruction : method.instructions.toArray()) {
            if (instruction instanceof MethodInsnNode call && call.owner.equals(PATHING + "BaritoneCamera")
                    && call.name.equals("active")) {
                var normal = new LabelNode();
                var gate = new InsnList();
                gate.add(hook("rawCamera", "()Z"));
                gate.add(new JumpInsnNode(IFEQ, normal));
                gate.add(new InsnNode(RETURN));
                gate.add(normal);
                gate.add(new FrameNode(F_SAME, 0, null, 0, null));
                method.instructions.insertBefore(call, gate);
                return;
            }
        }
        throw new IllegalStateException("Camera dispatch was not found");
    }

    private static MethodNode method(ClassNode type, String name, String descriptor) {
        return type.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(descriptor))
                .findFirst().orElseThrow(() -> new IllegalStateException(type.name + "." + name + descriptor));
    }

    private static MethodInsnNode hook(String name, String descriptor) {
        return new MethodInsnNode(INVOKESTATIC, VISUALS, name, descriptor, false);
    }

    private static byte[] read(ZipFile jar, ZipEntry entry) throws IOException {
        try (var in = jar.getInputStream(entry)) { return in.readAllBytes(); }
    }

    private static void write(ZipOutputStream out, String entry, byte[] bytes) throws IOException {
        out.putNextEntry(new ZipEntry(entry));
        out.write(bytes);
        out.closeEntry();
    }
}
