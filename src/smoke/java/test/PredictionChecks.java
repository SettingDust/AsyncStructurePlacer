package test;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.storage.LevelResource;
import settingdust.async_structure_placer.WorldPlans;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class PredictionChecks {
    static List<net.minecraft.world.level.levelgen.structure.StructureStart> starts(WorldPlans plans,
            net.minecraft.world.level.chunk.ChunkAccess chunk) {
        return starts(plans, chunk, Runnable::run);
    }

    private static List<net.minecraft.world.level.levelgen.structure.StructureStart> starts(WorldPlans plans,
            net.minecraft.world.level.chunk.ChunkAccess chunk, java.util.concurrent.Executor resume) {
        var result = new ArrayList<net.minecraft.world.level.levelgen.structure.StructureStart>();
        plans.generateStarts(chunk, resume, starts -> {
            result.addAll(starts);
            return java.util.concurrent.CompletableFuture.completedFuture(chunk);
        }).join();
        return result;
    }

    private static List<java.nio.file.Path> layouts(ServerLevel level) throws java.io.IOException {
        var root = level.getServer().getWorldPath(LevelResource.ROOT).resolve("async_structure_placer/v2");
        if (!Files.exists(root)) return List.of();
        try (var files = Files.walk(root)) {
            return files.filter(p -> p.toString().endsWith(".nbt")).sorted().toList();
        }
    }

    static void verifyLocal(ServerLevel level, net.minecraft.world.level.levelgen.structure.StructureSet small,
                            net.minecraft.world.level.levelgen.structure.Structure local) throws Exception {
        var placement = (RandomSpreadStructurePlacement) small.placement();
        var pos = placement.getPotentialStructureChunk(level.getSeed(), -2048, 0);
        var planner = ((settingdust.async_structure_placer.PlanOwner) level).aspPlans();
        var id = ResourceLocation.withDefaultNamespace("strongholds");
        var baseline = layouts(level);
        planner.predict(Set.of(new ChunkPos(pos.x + 40, pos.z)));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (!planner.isReady(id, pos)) {
            if (System.nanoTime() >= deadline) throw new AssertionError("local prediction timeout");
            Thread.sleep(10);
        }
        planner.predict(Set.of());
        if (level.getChunkSource().getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
            throw new AssertionError("prediction loaded local origin");
        var blank = level.getChunk(pos.x, pos.z, ChunkStatus.EMPTY);
        var predicted = starts(planner, blank, task -> { throw new AssertionError("ready prediction queued"); }).stream()
                .filter(s -> s.isValid() && s.getStructure() == local).findFirst().orElseThrow();
        var actual = level.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(local);
        if (actual != predicted) throw new AssertionError("local prediction regenerated");
        if (!layouts(level).equals(baseline)) throw new AssertionError("local layout persisted");
        System.out.println("ASP_LOCAL_REUSE_OK distance=40 origin=" + pos);
    }

    static void verify(ServerLevel level, ResourceLocation id, RandomSpreadStructurePlacement placement) throws Exception {
        var players = new LinkedHashSet<ChunkPos>();
        var baseline = layouts(level); // Server initialization may already have committed spawn layouts.
        try (var planner = new WorldPlans(level)) {
            var select = WorldPlans.class.getDeclaredMethod("targets", Set.class);
            select.setAccessible(true);
            for (int count : new int[]{1, 4, 16, 64}) {
                while (players.size() < count) {
                    int i = players.size();
                    var pos = placement.getPotentialStructureChunk(level.getSeed(), (100 + 10 * i) * placement.spacing(), 0);
                    players.add(pos);
                }
                var queue = (Set<?>) select.invoke(planner, players);
                if (queue.size() > 64 || queue.size() < count) throw new AssertionError("budget: " + queue.size());
                var first = new HashSet<ChunkPos>();
                for (var key : queue) {
                    first.add((ChunkPos) Probe.read(key, "getPos"));
                    if (first.size() == count) break;
                }
                if (!first.equals(players)) throw new AssertionError("unfair first round: " + first);
            }
            var nearby = new LinkedHashSet<>(players.stream().limit(4).toList());
            var first = nearby.iterator().next();
            nearby.add(new ChunkPos(first.x + 1, first.z));
            var selected = (Set<?>) select.invoke(planner, nearby);
            if (selected.size() > 64) throw new AssertionError("overlap budget");
            nearby.remove(new ChunkPos(first.x + 1, first.z));
            long begin = System.nanoTime();
            planner.predict(nearby);
            while (!nearby.stream().allMatch(pos -> planner.isReady(id, pos))) {
                if (System.nanoTime() - begin > TimeUnit.SECONDS.toNanos(60)) throw new AssertionError("four layouts timeout");
                Thread.sleep(5);
            }
            planner.invalidatePredictions();
            for (var p : nearby) {
                if (planner.isReady(id, p)) throw new AssertionError("stale prediction");
                if (level.getChunkSource().getChunk(p.x, p.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
                    throw new AssertionError("loaded origin " + p);
            }
            if (!layouts(level).equals(baseline)) throw new AssertionError("speculation persisted");
            System.out.println("ASP_MULTI_OK players=4");
        }
    }
}
