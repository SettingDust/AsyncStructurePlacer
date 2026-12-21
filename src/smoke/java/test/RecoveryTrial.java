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
final class RecoveryTrial {
    static final boolean ENABLED = Boolean.getBoolean("asp.recoveryTrial");
    enum Mode {
        SOURCE, INTACT, TRUNCATED, MISSING_TEMPLATE, SHRUNK,
        INTACT_FIRST, TRUNCATED_FIRST, MISSING_TEMPLATE_FIRST;

        boolean originFirst() { return name().endsWith("_FIRST"); }
        Mode fixture() { return originFirst() ? valueOf(name().replace("_FIRST", "")) : this; }
    }
    private static final ChunkPos ORIGIN = new ChunkPos(346, 5), EDGE = new ChunkPos(356, 5);
    private static final String ROOT = "async_structure_placer/v2";
    private static Path source, relative;
    private static int pieces;
    private static long baseline;

    static void prepare(Mode mode, Path world, Path structure, Path smallSet) throws Exception {
        if (mode == Mode.SOURCE) return;
        // Give a second, vanilla-range set exactly the same candidate origins.
        Files.writeString(smallSet, """
                {"structures":[{"structure":"minecraft:small","weight":1}],
                 "placement":{"type":"minecraft:random_spread","spacing":34,"separation":8,"salt":10387312}}
                """);
        if (mode == Mode.SHRUNK) {
            Files.writeString(structure, Files.readString(structure.resolveSibling("small.json")));
            Files.writeString(smallSet.resolveSibling("villages.json"), """
                    {"structures":[{"structure":"minecraft:village_plains","weight":1}],
                     "placement":{"type":"minecraft:random_spread","spacing":34,"separation":8,"salt":10387312}}
                    """);
        }
        var file = world.resolve(ROOT).resolve(relative);
        Files.createDirectories(file.getParent());
        Files.copy(source.resolveSibling("set.txt"), file.resolveSibling("set.txt"));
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

    static void verify(Mode mode, ServerLevel level) throws Exception {
        var root = level.getServer().getWorldPath(LevelResource.ROOT).resolve(ROOT);
        var village = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .get(ResourceLocation.withDefaultNamespace("village_plains"));
        var profile = StructureProfile.Companion.analyze(level, village, (JigsawStructureAccess) village);
        if ((profile.getRadius() <= 8) != (mode == Mode.SHRUNK)) throw new AssertionError(profile);
        var before = mode == Mode.SOURCE ? null : Files.readAllBytes(root.resolve(relative));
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
        if (sibling == null || !sibling.isValid()) throw new AssertionError("unrelated set suppressed");
        int local = center != null && center.isValid() ? center.getPieces().size() : 0;
        System.out.printf("ASP_RECOVERY mode=%s radius=%d remote=%d query=%d blocks=%d local=%d shared=%s%n",
                mode, profile.getRadius(), remote == null ? 0 : remote.getPieces().size(), query.size(), blocks, local,
                center != null && center == remote);
        if (!Arrays.equals(before, Files.readAllBytes(root.resolve(relative)))) throw new AssertionError("save rewritten");
        if (mode.fixture() == Mode.INTACT || mode == Mode.SHRUNK) {
            if (local != pieces || center != remote || blocks != baseline) throw new AssertionError("lost saved layout");
        } else {
            if (remote != null || blocks != 0 || local != 0) throw new AssertionError("unreadable layout regenerated");
            System.out.println("ASP_RECOVERY_SKIP_OK " + mode);
        }
    }
}
