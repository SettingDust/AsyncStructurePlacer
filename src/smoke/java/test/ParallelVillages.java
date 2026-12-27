package test;

import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import kotlinx.coroutines.Deferred;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import settingdust.async_structure_placer.*;

/** Two live expansions, only one of which is needed by a real chunk. */
public final class ParallelVillages {
    private static volatile ParallelVillages active;
    private final ResourceLocation id;
    private final Gate a, b;
    private volatile Deferred<?> demand;

    private static final class Gate {
        final ChunkPos pos;
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        volatile Deferred<?> prediction;
        volatile Object expansion;

        Gate(ChunkPos pos) { this.pos = pos; }

        StructureStart result() {
            if (prediction.getCompleted() instanceof StartAction.Install install) return install.getStart();
            throw new AssertionError("expected a complete village layout");
        }
    }

    private ParallelVillages(ResourceLocation id, ChunkPos a, ChunkPos b) {
        this.id = id;
        this.a = new Gate(a);
        this.b = new Gate(b);
    }

    private Gate gate(ChunkPos pos) { return a.pos.equals(pos) ? a : b.pos.equals(pos) ? b : null; }

    public static void request(Object key, boolean required, Deferred<?> task) {
        var trial = active;
        if (trial == null || !trial.id.equals(Probe.read(key, "getId"))) return;
        var gate = trial.gate((ChunkPos) Probe.read(key, "getPos"));
        if (gate == null) return;
        if (!required) gate.prediction = task;
        else if (gate == trial.a) {
            trial.demand = task;
            gate.release.countDown();
        } else throw new AssertionError("unexpected demand for B");
    }

    public static void afterParent(ChunkPos pos, Object expansion) {
        var trial = active;
        if (trial == null) return;
        var gate = trial.gate(pos);
        if (gate == null || gate.expansion == expansion) return;
        if (gate.expansion != null) throw new AssertionError("duplicate expansion " + pos);
        gate.expansion = expansion;
        gate.entered.countDown();
        // Never let an unrelated dependency hang the test server indefinitely.
        try {
            if (!gate.release.await(60, TimeUnit.SECONDS)) throw new AssertionError("stalled expansion " + pos);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    static void verify(ServerLevel level, ResourceLocation id, RandomSpreadStructurePlacement placement,
                       Structure village) throws Exception {
        var a = placement.getPotentialStructureChunk(level.getSeed(), 100 * placement.spacing(), 0);
        var b = placement.getPotentialStructureChunk(level.getSeed(), 110 * placement.spacing(), 0);
        new ParallelVillages(id, a, b).check(level, village);
    }

    private static boolean loaded(ServerLevel level, ChunkPos pos) {
        return level.getChunkSource().getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, false) != null;
    }

    private void check(ServerLevel level, Structure village) throws Exception {
        var plans = ((PlanOwner) level).aspPlans();
        var before = PredictionChecks.layouts(level);
        var ctx = StructurePieceSerializationContext.fromLevel(level);
        active = this;
        try {
            plans.predict(Set.of(a.pos, b.pos));
            if (!a.entered.await(60, TimeUnit.SECONDS) || !b.entered.await(60, TimeUnit.SECONDS)
                    || loaded(level, a.pos) || loaded(level, b.pos))
                throw new AssertionError("expected two concurrent cold predictions");
            FallbackOwners.await(() -> a.prediction != null && b.prediction != null, "missing village predictions");
            var chunk = level.getChunk(a.pos.x, a.pos.z, ChunkStatus.STRUCTURE_STARTS);
            if (demand != a.prediction || chunk.getStartForStructure(village) != a.result()
                    || b.prediction.isCompleted() || b.release.getCount() == 0)
                throw new AssertionError("STARTS must reuse A while B remains suspended");
            var saved = PredictionChecks.layouts(level);
            var added = new ArrayList<>(saved);
            added.removeAll(before);
            if (added.size() != 1 || !added.getFirst().getFileName().toString().startsWith(a.pos.x + "." + a.pos.z + ".")
                    || !Files.readString(added.getFirst().resolveSibling("set.txt")).equals(id.toString()))
                throw new AssertionError("expected only A on disk: " + added);
            var disk = NbtIo.readCompressed(added.getFirst(), NbtAccounter.unlimitedHeap());
            if (!disk.equals(a.result().createTag(ctx, a.pos))) throw new AssertionError("saved layout differs from A");
            b.release.countDown();
            FallbackOwners.await(() -> plans.isReady(id, b.pos), "B did not finish");
            if (loaded(level, b.pos) || !PredictionChecks.layouts(level).equals(saved))
                throw new AssertionError("unconsumed B loaded or persisted");
        } finally {
            a.release.countDown();
            b.release.countDown();
            active = null;
            plans.predict(Set.of());
        }
        var gen = level.getChunkSource().getGenerator();
        for (var gate : List.of(a, b)) {
            var direct = village.generate(level.registryAccess(), gen, gen.getBiomeSource(),
                    level.getChunkSource().getGeneratorState().randomState(), level.getStructureManager(),
                    level.getSeed(), gate.pos, 0, level, village.biomes()::contains);
            if (!direct.isValid() || !direct.createTag(ctx, gate.pos).equals(gate.result().createTag(ctx, gate.pos)))
                throw new AssertionError("parallel layout mismatch " + gate.pos);
        }
        System.out.println("ASP_PARALLEL_OK A=" + a.pos + " B=" + b.pos);
    }
}
