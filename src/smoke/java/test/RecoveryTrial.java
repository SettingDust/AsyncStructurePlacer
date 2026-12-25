package test;

import java.nio.file.*;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.storage.LevelResource;
import settingdust.async_structure_placer.*;

/** Each round owns a new GameTestServer and a fresh temporary save. */
public final class RecoveryTrial {
    public static final boolean MIXED = Boolean.getBoolean("asp.mixedTrial");
    public static final boolean ENABLED = MIXED || Boolean.getBoolean("asp.recoveryTrial");
    enum Mode {
        SOURCE, CHANGED_PLACEMENT, CHANGED_PLACEMENT_FIRST,
        BAD_DIRECTORY, BAD_DIRECTORY_FIRST, BAD_SIBLING, BAD_SIBLING_FIRST,
        INTACT, TRUNCATED, MISSING_TEMPLATE, SHRUNK,
        INTACT_FIRST, TRUNCATED_FIRST, MISSING_TEMPLATE_FIRST,
        NO_MANIFEST, NO_MANIFEST_FIRST, WRONG_SET, WRONG_SET_FIRST, BROKEN_NAME, BROKEN_NAME_FIRST,
        BROKEN_BOTH, BROKEN_BOTH_FIRST, DUPLICATE, DUPLICATE_FIRST,
        UNIDENTIFIED, UNIDENTIFIED_FIRST,
        FAILED_PROFILE, FAILED_SAVE, FAILED_SAVE_FIRST,
        REJECT_FIRST_DRAW, VILLAGE_FIRST_DRAW, MIXED_SAVE, MIXED_SAVE_FIRST,
        REPLACEMENT_ONLY, REMOVED, REMOVED_FIRST;

        boolean shrunk() { return this == SHRUNK || fixture() == BROKEN_NAME || fixture() == UNIDENTIFIED; }

        boolean originFirst() { return name().endsWith("_FIRST"); }
        Mode fixture() { return originFirst() ? valueOf(name().replace("_FIRST", "")) : this; }
    }
    private static final ChunkPos ORIGIN = new ChunkPos(346, 5), EDGE = new ChunkPos(356, 5);
    private static final String ROOT = "async_structure_placer/v2";
    private static Path source, relative;
    private static int pieces;
    private static long baseline;
    private static final StringBuffer attempts = new StringBuffer();
    private static volatile boolean failProfile;

    public static void checkProfile(ServerLevel level, net.minecraft.world.level.levelgen.structure.Structure structure) {
        if (failProfile && structure == level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .get(ResourceLocation.withDefaultNamespace("village_plains")))
            throw new IllegalStateException("smoke village profile failure");
    }

    static Mode[] modes() {
        return MIXED ? new Mode[]{Mode.SOURCE, Mode.REJECT_FIRST_DRAW, Mode.VILLAGE_FIRST_DRAW,
                Mode.REPLACEMENT_ONLY, Mode.REMOVED, Mode.REMOVED_FIRST, Mode.MIXED_SAVE, Mode.MIXED_SAVE_FIRST}
                : Arrays.copyOf(Mode.values(), Mode.REJECT_FIRST_DRAW.ordinal());
    }

    public static void observe(net.minecraft.core.RegistryAccess registry,
            net.minecraft.world.level.levelgen.structure.Structure structure, ChunkPos pos) {
        if (!ORIGIN.equals(pos)) return;
        var id = registry.registryOrThrow(Registries.STRUCTURE).getKey(structure);
        if (ResourceLocation.withDefaultNamespace("village_plains").equals(id)) attempts.append("V");
        if (ResourceLocation.withDefaultNamespace("reject_mine").equals(id)) attempts.append("R");
        if (ResourceLocation.withDefaultNamespace("replacement").equals(id)) attempts.append("N");
    }

    static void prepare(Mode mode, Path world, Path structure, Path smallSet) throws Exception {
        attempts.setLength(0);
        failProfile = mode == Mode.FAILED_PROFILE || mode.fixture() == Mode.FAILED_SAVE;
        if (mode == Mode.SOURCE) return;
        // Give a second, vanilla-range set exactly the same candidate origins.
        Files.writeString(smallSet, """
                {"structures":[{"structure":"minecraft:small","weight":1}],
                 "placement":{"type":"minecraft:random_spread","spacing":34,"separation":8,"salt":10387312}}
                """);
        if (mode == Mode.FAILED_PROFILE) return;
        if (mode.fixture() == Mode.CHANGED_PLACEMENT) {
            Files.writeString(smallSet.resolveSibling("villages.json"), """
                    {"structures":[{"structure":"minecraft:village_plains","weight":1}],
                     "placement":{"type":"minecraft:concentric_rings","distance":8,"spread":1,"count":1,
                     "salt":0,"preferred_biomes":"#minecraft:stronghold_biased_to"}}
                    """);
        }
        if (mode == Mode.REPLACEMENT_ONLY || mode.fixture() == Mode.REMOVED) {
            // Keep village_plains registered for deserialization, but remove it from villages.
            Files.copy(structure.resolveSibling("small.json"), structure.resolveSibling("replacement.json"));
            Files.writeString(smallSet.resolveSibling("villages.json"),
                    Files.readString(smallSet).replace("minecraft:small", "minecraft:replacement"));
            if (mode == Mode.REPLACEMENT_ONLY) return;
        } else if (MIXED) {
            Files.writeString(structure.resolveSibling("reject_mine.json"), """
                    {"type":"minecraft:mineshaft","biomes":"minecraft:the_end",
                     "mineshaft_type":"normal","spawn_overrides":{},"step":"underground_structures"}
                    """);
            boolean villageFirst = mode == Mode.VILLAGE_FIRST_DRAW;
            Files.writeString(smallSet.resolveSibling("villages.json"), """
                    {"structures":[{"structure":"minecraft:reject_mine","weight":%d},{"structure":"minecraft:village_plains","weight":%d}],
                     "placement":{"type":"minecraft:random_spread","spacing":34,"separation":8,"salt":10387312}}
                    """.formatted(villageFirst ? 1 : 7, villageFirst ? 7 : 1));
            if (mode.fixture() != Mode.MIXED_SAVE) return;
        }
        if (mode.shrunk()) {
            Files.writeString(structure, Files.readString(structure.resolveSibling("small.json")));
            Files.writeString(smallSet.resolveSibling("villages.json"), """
                    {"structures":[{"structure":"minecraft:village_plains","weight":1}],
                     "placement":{"type":"minecraft:random_spread","spacing":34,"separation":8,"salt":10387312}}
                    """);
        }
        var file = fixturePath(world.resolve(ROOT), mode);
        Files.createDirectories(file.getParent());
        // A regular file in place of a directory fails even when the test runs as administrator.
        if (mode.fixture() == Mode.BAD_DIRECTORY) {
            Files.writeString(file, "not a directory", StandardOpenOption.CREATE_NEW);
            return;
        }
        if (mode.fixture() == Mode.BAD_SIBLING) {
            var hash = com.google.common.hash.Hashing.murmur3_128()
                    .hashString("minecraft:strongholds", java.nio.charset.StandardCharsets.UTF_8);
            Files.writeString(file.getParent().resolveSibling(hash.toString()), "not a directory", StandardOpenOption.CREATE_NEW);
        }
        var manifest = file.resolveSibling("set.txt");
        if (mode.fixture() == Mode.WRONG_SET) Files.writeString(manifest, "minecraft:strongholds");
        else if (mode.fixture() != Mode.NO_MANIFEST) Files.copy(source.resolveSibling("set.txt"), manifest);
        if (mode.fixture() == Mode.DUPLICATE) Files.copy(source, file.resolveSibling("346.5.0.0.1.1.nbt"));
        if (mode.fixture() == Mode.BROKEN_BOTH || mode.fixture() == Mode.UNIDENTIFIED) {
            Files.write(file, new byte[]{1, 2, 3});
            return;
        }
        if (mode.fixture() == Mode.TRUNCATED) {
            Files.write(file, Arrays.copyOf(Files.readAllBytes(source), 12), StandardOpenOption.CREATE_NEW);
        } else if (mode.fixture() == Mode.MISSING_TEMPLATE) {
            var tag = NbtIo.readCompressed(source, NbtAccounter.unlimitedHeap());
            var element = tag.getList("Children", 10).getCompound(0).getCompound("pool_element");
            if (!element.contains("location", 8)) throw new AssertionError("expected template");
            element.putString("location", "asp_smoke:absent_template");
            NbtIo.writeCompressed(tag, file);
        } else Files.copy(source, file);
    }

    private static Path fixturePath(Path root, Mode mode) {
        var path = root.resolve(relative);
        return switch (mode.fixture()) {
            case BAD_DIRECTORY -> path.getParent();
            case BROKEN_NAME, UNIDENTIFIED -> path.resolveSibling("unknown.nbt");
            case BROKEN_BOTH -> path.resolveSibling("346.5.bad.nbt");
            default -> path;
        };
    }

    static void verify(Mode mode, ServerLevel level) throws Exception {
        var root = level.getServer().getWorldPath(LevelResource.ROOT).resolve(ROOT);
        var village = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .get(ResourceLocation.withDefaultNamespace("village_plains"));
        var profile = StructureProfile.Companion.analyze(level, village, (JigsawStructureAccess) village);
        if ((profile.getRadius() <= 8) != mode.shrunk()) throw new AssertionError(profile);
        if (mode.fixture() == Mode.CHANGED_PLACEMENT) {
            var set = level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET)
                    .get(ResourceLocation.withDefaultNamespace("villages"));
            if (!(set.placement() instanceof net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement)
                || set.placement().isStructureChunk(level.getChunkSource().getGeneratorState(), ORIGIN.x, ORIGIN.z))
                throw new AssertionError("old origin still eligible");
        }
        if (failProfile || mode.fixture() == Mode.CHANGED_PLACEMENT) {
            var plans = ((PlanOwner) level).aspPlans();
            var groups = (java.util.Map<?, ?>) Probe.read(plans, "getPredictedGroups");
            if (groups.containsKey(ResourceLocation.withDefaultNamespace("villages"))
                    || !groups.containsKey(ResourceLocation.withDefaultNamespace("strongholds")))
                throw new AssertionError("profile isolation " + groups.keySet());
        }
        if (mode == Mode.REPLACEMENT_ONLY) {
            var origin = level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS);
            var replacement = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                    .get(ResourceLocation.withDefaultNamespace("replacement"));
            var start = origin.getStartForStructure(replacement);
            if (!"N".contentEquals(attempts) || start == null || !start.isValid() || origin.getStartForStructure(village) != null)
                throw new AssertionError("replacement control " + attempts);
            System.out.println("ASP_REPLACEMENT_OK pieces=" + start.getPieces().size());
            return;
        }
        if (mode == Mode.REJECT_FIRST_DRAW || mode == Mode.VILLAGE_FIRST_DRAW || mode == Mode.FAILED_PROFILE) {
            var edge = level.getChunk(EDGE.x, EDGE.z, ChunkStatus.STRUCTURE_REFERENCES);
            boolean planned = mode != Mode.FAILED_PROFILE;
            var remote = ((LocalView) edge).aspStarts().stream()
                    .filter(s -> s.getStructure() == village && s.getChunkPos().equals(ORIGIN)).findFirst().orElse(null);
            if ((remote != null) != planned || !(planned ? "V" : "").contentEquals(attempts))
                throw new AssertionError("unexpected remote planning: " + attempts);
            var origin = level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS);
            var start = origin.getStartForStructure(village);
            if (!"V".contentEquals(attempts) || start == null || start.getPieces().size() != pieces
                    || planned && start != remote || Files.exists(root.resolve(relative)) != planned)
                throw new AssertionError("mixed fallback " + attempts);
            var context = net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext.fromLevel(level);
            if (!start.createTag(context, ORIGIN).equals(NbtIo.readCompressed(source, NbtAccounter.unlimitedHeap())))
                throw new AssertionError("mixed layout differs from source");
            System.out.printf("ASP_FALLBACK mode=%s attempts=%s pieces=%d%n", mode, attempts, pieces);
            return;
        }
        var file = mode == Mode.SOURCE ? null : fixturePath(root, mode);
        var before = file == null ? null : Files.readAllBytes(file);
        if (mode.originFirst()) level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS);
        var chunk = level.getChunk(EDGE.x, EDGE.z, ChunkStatus.STRUCTURE_REFERENCES);
        var remote = ((LocalView) chunk).aspStarts().stream().filter(s -> s.getStructure() == village
                && s.getChunkPos().equals(ORIGIN)).findFirst().orElse(null);
        if (!mode.originFirst() && level.getChunkSource().getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
            throw new AssertionError("discovery loaded origin");
        var placed = level.getChunk(EDGE.x, EDGE.z, ChunkStatus.FEATURES);
        var query = level.structureManager().startsForStructure(EDGE, s -> s == village).stream()
                .filter(s -> s.getChunkPos().equals(ORIGIN)).toList();
        if (remote == null ? !query.isEmpty() : !query.equals(java.util.List.of(remote)))
            throw new AssertionError("query and view disagree");
        long blocks = BlockPos.betweenClosedStream(EDGE.getMinBlockX(), level.getMinBuildHeight(), EDGE.getMinBlockZ(),
                EDGE.getMaxBlockX(), level.getMinBuildHeight() + 64, EDGE.getMaxBlockZ()).map(placed::getBlockState)
                .filter(b -> b.is(Blocks.DIRT_PATH) || b.is(Blocks.COBBLESTONE) || b.is(Blocks.OAK_PLANKS)).count();
        if (mode == Mode.SOURCE) {
            if (remote == null || blocks == 0) throw new AssertionError("empty fixture");
            pieces = remote.getPieces().size();
            baseline = blocks;
            try (var files = Files.walk(root)) {
                source = files.filter(p -> p.getFileName().toString().startsWith("346.5.") && p.toString().endsWith(".nbt"))
                        .filter(p -> { try { return Files.readString(p.resolveSibling("set.txt")).equals("minecraft:villages"); }
                            catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); } }).findFirst().orElseThrow();
                relative = root.relativize(source);
            }
            System.out.printf("ASP_RECOVERY source pieces=%d blocks=%d%n", pieces, blocks);
            return;
        }
        var origin = level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS);
        var center = origin.getStartForStructure(village);
        var small = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .get(ResourceLocation.withDefaultNamespace("small"));
        var sibling = origin.getStartForStructure(small);
        if (mode.fixture() == Mode.BAD_SIBLING) {
            if (sibling != null && sibling.isValid()) throw new AssertionError("unreadable set generated");
        } else if (sibling == null || !sibling.isValid()) throw new AssertionError("unrelated set suppressed");
        int local = center != null && center.isValid() ? center.getPieces().size() : 0;
        System.out.printf("ASP_RECOVERY mode=%s radius=%d remote=%d query=%d blocks=%d local=%d shared=%s%n",
                mode, profile.getRadius(), remote == null ? 0 : remote.getPieces().size(), query.size(), blocks, local,
                center != null && center == remote);
        if (!Arrays.equals(before, Files.readAllBytes(file))) throw new AssertionError("save rewritten");
        if (!attempts.isEmpty()) throw new AssertionError("regenerated saved set " + attempts);
        var manifest = file.resolveSibling("set.txt");
        if (mode.fixture() == Mode.WRONG_SET && !Files.readString(manifest).equals("minecraft:strongholds"))
            throw new AssertionError("manifest overwritten");
        if (mode.fixture() == Mode.BROKEN_NAME && Files.exists(root.resolve(relative)))
            throw new AssertionError("saved a second copy");
        if (mode.fixture() == Mode.REMOVED) {
            var replacement = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                    .get(ResourceLocation.withDefaultNamespace("replacement"));
            var extra = origin.getStartForStructure(replacement);
            if (extra != null) throw new AssertionError("second start pieces=" + extra.getPieces().size());
        }
        if (mode.fixture() == Mode.INTACT || mode == Mode.SHRUNK || mode.fixture() == Mode.MIXED_SAVE
                || mode.fixture() == Mode.REMOVED || mode.fixture() == Mode.NO_MANIFEST
                || mode.fixture() == Mode.FAILED_SAVE || mode.fixture() == Mode.BAD_SIBLING
                || mode.fixture() == Mode.CHANGED_PLACEMENT
                || mode.fixture() == Mode.WRONG_SET || mode.fixture() == Mode.BROKEN_NAME) {
            if (local != pieces || center != remote || blocks != baseline) throw new AssertionError("lost saved layout");
        } else {
            if (remote != null || blocks != 0 || local != 0) throw new AssertionError("unreadable layout regenerated");
            System.out.println("ASP_RECOVERY_SKIP_OK " + mode);
        }
    }
}
