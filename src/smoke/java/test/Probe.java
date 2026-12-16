package test;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import java.nio.file.*;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.storage.LevelStorageSource;
import settingdust.async_structure_placer.*;

public class Probe implements PreLaunchEntrypoint {
    public static volatile ChunkPos delayed;
    public static volatile boolean checked;

    private static void verifyIndex(net.minecraft.world.level.levelgen.structure.StructureStart start) {
        var index = ((IndexedStart) (Object) start).aspPieceIndex();
        if (index == null) throw new AssertionError("missing piece index");
        var pieces = start.getPieces();
        var box = start.getBoundingBox();
        if (index.candidates(pieces, box) != pieces) throw new AssertionError("multi-chunk clip");
        long scanned = 0, indexed = 0;
        for (int x = box.minX() >> 4; x <= (box.maxX() >> 4); x++) {
            for (int z = box.minZ() >> 4; z <= (box.maxZ() >> 4); z++) {
                var clip = new net.minecraft.world.level.levelgen.structure.BoundingBox(
                    x * 16, -63, z * 16, x * 16 + 15, 319, z * 16 + 15);
                var candidates = index.candidates(pieces, clip);
                var expected = pieces.stream().filter(p -> p.getBoundingBox().intersects(clip)).toList();
                var actual = candidates.stream().filter(p -> p.getBoundingBox().intersects(clip)).toList();
                if (!expected.equals(actual)) throw new AssertionError("piece order at " + x + "," + z);
                scanned += pieces.size();
                indexed += candidates.size();
            }
        }
        if (indexed >= scanned) throw new AssertionError("no pruning");
        System.out.println("ASP_INDEX scanned=" + scanned + " candidates=" + indexed);
    }

    private static void verifySharing() {
        var queue = new java.util.ArrayDeque<Runnable>();
        var dispatcher = kotlinx.coroutines.ExecutorsKt.from((java.util.concurrent.Executor) queue::add);
        var cache = new PlanCache<String, Integer>(dispatcher, 2);
        var computations = new java.util.concurrent.atomic.AtomicInteger();
        var plan = cache.request("a", continuation -> { computations.incrementAndGet(); return 42; });
        var shared = cache.request("a", continuation -> { computations.incrementAndGet(); return 0; });
        if (plan != shared) throw new AssertionError("deduplication");
        var cancelled = cache.collect(List.of(plan), List::getFirst);
        var observer = cache.<Integer>collect(List.of(shared), List::getFirst);
        cancelled.cancel(false);
        while (!queue.isEmpty()) queue.remove().run();
        if (computations.get() != 1) throw new AssertionError("expected exactly one computation");
        if (observer.getNow(0) != 42) throw new AssertionError("cancellation leaked");
        var failed = cache.request("b", continuation -> { throw new IllegalStateException(); });
        var failure = cache.collect(List.of(failed), List::getFirst);
        while (!queue.isEmpty()) queue.remove().run();
        if (!failure.isCompletedExceptionally()) throw new AssertionError("failure swallowed");
        var retry = cache.<Integer>collect(List.of(cache.request("b", continuation -> 1)), List::getFirst);
        while (!queue.isEmpty()) queue.remove().run();
        if (retry.getNow(0) != 1) throw new AssertionError("failed plan cached");
        var queued = cache.request("c", continuation -> { throw new AssertionError("ran after close"); });
        var waiting = cache.collect(List.of(queued), List::getFirst);
        cache.close();
        while (!queue.isEmpty()) queue.remove().run();
        if (!waiting.isCancelled() || !queued.isCancelled()) throw new AssertionError("level cancellation");
    }

    @Override public void onPreLaunch() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        verifySharing();
        try {
            var directory = Files.createTempDirectory(Path.of("."), "test-");
            try (var access = LevelStorageSource.createDefault(directory).createAccess("world")) {
                var pack = access.getLevelPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR).resolve("extended");
                var structure = pack.resolve("data/minecraft/worldgen/structure/village_plains.json");
                Files.createDirectories(structure.getParent());
                Files.writeString(pack.resolve("pack.mcmeta"), """
                    {"pack":{"pack_format":48,"description":"test"}}
                    """);
                try (var input = Probe.class.getResourceAsStream("/village.json")) { Files.copy(input, structure); }
                var dummy = new TestFunction("asp", "asp", "empty", 60, 0L, true, h -> h.succeed());
                try (var server = GameTestServer.create(Thread.currentThread(), access,
                        ServerPacksSource.createPackRepository(access), List.of(dummy), new BlockPos(0, 80, 0))) {
                    server.initServer();
                    var level = server.overworld();
                    var state = level.getChunkSource().getGeneratorState();
                    var villages = state.possibleStructureSets().stream().filter(s ->
                            s.unwrapKey().orElseThrow().location().getPath().equals("villages")).findFirst().orElseThrow();
                    var placement = (RandomSpreadStructurePlacement) villages.value().placement();
                    System.out.println("ASP_GENERATE " + server.getWorldData().worldGenOptions().generateStructures());
                    for (var e : villages.value().structures()) {
                        System.out.println("ASP_RANGE " + e.structure().unwrapKey() + " " + ((JigsawRange) e.structure().value()).aspDistance());
                    }
                    for (int i = 10; i < 30; i++) {
                        var origin = placement.getPotentialStructureChunk(0, i * placement.spacing(), 0);
                        var target = new ChunkPos(origin.x + 10, origin.z);
                        delayed = target;
                        checked = false;
                        var edge = level.getChunk(target.x, target.z, ChunkStatus.STRUCTURE_REFERENCES);
                        if (!checked) throw new AssertionError("reference stage escaped delayed plan");
                        delayed = null; // the separate disk restore below runs after publication
                        var view = ((LocalView) edge).aspStarts();
                        var match = view.stream().filter(s -> s.getChunkPos().equals(origin)).findFirst();
                        if (match.isEmpty()) continue;
                        var start = match.get();
                        verifyIndex(start);
                        System.out.println("ASP_EDGE " + target + " origin=" + origin + " pieces=" + start.getPieces().size());
                        try (var restored = new WorldPlans(level)) {
                            var copy = restored.prepareView(edge).join().stream().filter(s -> s.getChunkPos().equals(origin)).findFirst().orElseThrow();
                            if (copy.getPieces().size() != start.getPieces().size()) throw new AssertionError("reload");
                            verifyIndex(copy);
                        }
                        if (level.getChunkSource().getChunk(origin.x, origin.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
                            throw new AssertionError("origin loaded during discovery");
                        var generated = level.getChunk(target.x, target.z, ChunkStatus.FEATURES);
                        long villageBlocks = BlockPos.betweenClosedStream(target.getMinBlockX(), level.getMinBuildHeight(), target.getMinBlockZ(),
                                target.getMaxBlockX(), level.getMinBuildHeight() + 64, target.getMaxBlockZ())
                            .map(generated::getBlockState)
                            .filter(b -> b.is(net.minecraft.world.level.block.Blocks.DIRT_PATH)
                                || b.is(net.minecraft.world.level.block.Blocks.OAK_PLANKS)
                                || b.is(net.minecraft.world.level.block.Blocks.COBBLESTONE))
                            .count();
                        System.out.println("ASP_BLOCKS " + villageBlocks);
                        if (villageBlocks == 0) continue;
                        var center = level.getChunk(origin.x, origin.z, ChunkStatus.STRUCTURE_STARTS);
                        if (center.getStartForStructure(start.getStructure()) != start) throw new AssertionError("plan reuse");
                        System.out.println("ASP_WORLDGEN_OK");
                        return;
                    }
                    throw new AssertionError("no remote village");
                }
            }
        } catch (Exception exception) { throw new RuntimeException(exception); }
    }
}
