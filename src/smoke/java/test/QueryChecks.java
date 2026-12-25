package test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import settingdust.async_structure_placer.LocalView;
import settingdust.async_structure_placer.RemoteView;
import settingdust.async_structure_placer.WorldPlans;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

final class QueryChecks {
    static void verify(ServerLevel level, ChunkAccess generated, StructureStart start) {
        var origin = start.getChunkPos();
        var target = generated.getPos();
        var source = level.getChunkSource();
        var before = source.getChunk(origin.x, origin.z, ChunkStatus.STRUCTURE_STARTS, false);
        check(level.structureManager(), generated, start);
        if (before == null && source.getChunk(origin.x, origin.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
            throw new AssertionError("structure queries loaded origin");

        // Do not promote the live target: FULL would itself require more neighbors.
        var proto = new ProtoChunk(target, UpgradeData.EMPTY, level, level.registryAccess().registryOrThrow(Registries.BIOME), null);
        ((LocalView) proto).aspSetView(((LocalView) generated).aspView());
        var full = new LevelChunk(level, proto, null);
        var proxy = new ImposterProtoChunk(full, false);
        checkRegion(level, full, start);
        checkRegion(level, proxy, start);
        var history = new RemoteView(((LocalView) full).aspView().getOrigins(), List.of());
        ((LocalView) full).aspSetView(history);
        try (var reloaded = new WorldPlans(level)) {
            reloaded.generateView(proxy, true, () -> CompletableFuture.completedFuture(proxy))
                .orTimeout(30, TimeUnit.SECONDS).join();
            var restored = ((LocalView) full).aspStarts().stream()
                .filter(s -> s.getChunkPos().equals(origin) && s.getStructure() == start.getStructure())
                .findFirst().orElseThrow();
            if (restored.getPieces().size() != start.getPieces().size()) throw new AssertionError("reload");
            Probe.verifyIndex(restored);
            checkRegion(level, full, restored);
        }
        verifyShutdown(level, target, start, history);
        verifyShutdown(level, target, start, null);
        System.out.println("ASP_DRAIN_OK " + target);
        System.out.println("ASP_QUERIES_OK " + target);
    }

    private static void verifyShutdown(ServerLevel level, net.minecraft.world.level.ChunkPos target,
                                       StructureStart expected, RemoteView history) {
        boolean restore = history != null;
        var chunk = new ProtoChunk(target, UpgradeData.EMPTY, level, level.registryAccess().registryOrThrow(Registries.BIOME), null);
        if (restore) ((LocalView) chunk).aspSetView(history);
        var plans = new WorldPlans(level);
        var job = FallbackOwners.cache(plans).getScope().getCoroutineContext().get(kotlinx.coroutines.Job.Key);
        var starts = new CompletableFuture<ChunkAccess>();
        var refs = new CompletableFuture<ChunkAccess>() {
            CompletionStage<?> layout;

            @Override public <U, V> CompletableFuture<V> thenCombine(
                    CompletionStage<? extends U> other, BiFunction<? super ChunkAccess, ? super U, ? extends V> publish) {
                layout = other;
                return super.thenCombine(other, publish);
            }
        };
        var queued = new CompletableFuture<Runnable>();
        var entered = new CompletableFuture<Void>();
        var waiter = plans.generateStarts(chunk, queued::complete, ignored -> {
            entered.complete(null);
            return starts;
        });
        // A cold preparation may finish before registration. Otherwise hold its publication across close.
        CompletableFuture.anyOf(queued, entered).orTimeout(30, TimeUnit.SECONDS).join();
        var view = plans.generateView(chunk, restore, () -> refs);
        // Wait for the exact layout consumed by this stage, leaving vanilla pending.
        refs.layout.toCompletableFuture().copy().orTimeout(30, TimeUnit.SECONDS).join();
        plans.close();
        plans.close();
        if (!waiter.cancel(false)) throw new AssertionError("STARTS waiter already completed");
        if (queued.isDone()) {
            if (entered.isDone() || !job.isActive()) throw new AssertionError("early STARTS publication");
            queued.join().run();
            if (!entered.isDone()) throw new AssertionError("cancelled queued publication");
        }
        try {
            plans.generateStarts(chunk, Runnable::run, ignored -> { throw new AssertionError("late generation"); });
            throw new AssertionError("accepted after shutdown");
        } catch (IllegalStateException expectedRejection) { /* admission closed */ }
        if (restore) starts.complete(chunk);
        if (!job.isActive()) throw new AssertionError("planner released before publication");
        if (view.isDone() || !((LocalView) chunk).aspStarts().isEmpty())
            throw new AssertionError("view published before vanilla completed");
        refs.complete(chunk);
        view.orTimeout(30, TimeUnit.SECONDS).join();
        if (((LocalView) chunk).aspStarts().stream().noneMatch(s -> s.getChunkPos().equals(expected.getChunkPos())
                && s.getStructure() == expected.getStructure())) throw new AssertionError("lost view");
        if (!restore) {
            if (!job.isActive()) throw new AssertionError("waiter released STARTS");
            starts.completeExceptionally(new IllegalStateException("injected failure"));
        }
        if (!job.isCancelled()) throw new AssertionError("planner still active");
    }

    private static void checkRegion(ServerLevel level, ChunkAccess chunk, StructureStart start) {
        var pos = chunk.getPos();
        // A remote lookup cannot succeed in this single-chunk region.
        var cache = StaticCache2D.<GenerationChunkHolder>create(pos.x, pos.z, 0, (x, z) -> new GenerationChunkHolder(pos) {
            @Override public int getTicketLevel() { return 33; }
            @Override public int getQueueLevel() { return 0; }
            @Override public ChunkAccess getChunkIfPresentUnchecked(ChunkStatus status) { return chunk; }
        });
        var step = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES);
        var region = new WorldGenRegion(level, cache, step, chunk);
        check(level.structureManager().forWorldGenRegion(region), chunk, start);
    }

    private static void check(StructureManager manager, ChunkAccess chunk, StructureStart start) {
        var target = chunk.getPos();
        var structure = start.getStructure();
        var origin = start.getChunkPos().toLong();
        var box = start.getBoundingBox();
        var pos = new BlockPos(Math.max(target.getMinBlockX(), box.minX()), box.minY(), Math.max(target.getMinBlockZ(), box.minZ()));
        var byType = manager.startsForStructure(SectionPos.of(pos), structure);
        var byFilter = manager.startsForStructure(target, s -> s == structure);
        if (Collections.frequency(byType, start) != 1 || !byType.equals(byFilter))
            throw new AssertionError("inconsistent structure starts");
        if (!manager.startsForStructure(target, s -> false).isEmpty()) throw new AssertionError("ignored filter");
        if (!manager.hasAnyStructureAt(pos) || manager.getStructureAt(pos, structure) != start)
            throw new AssertionError("missing remote structure");
        var piece = start.getPieces().stream().map(p -> p.getBoundingBox())
                .filter(b -> b.intersects(target.getMinBlockX(), target.getMinBlockZ(), target.getMaxBlockX(), target.getMaxBlockZ()))
                .findFirst().orElseThrow();
        var inside = new BlockPos(Math.max(target.getMinBlockX(), piece.minX()), piece.minY(), Math.max(target.getMinBlockZ(), piece.minZ()));
        if (manager.getStructureWithPieceAt(inside, structure) != start ||
                manager.getStructureWithPieceAt(inside, holder -> holder.value() == structure) != start)
            throw new AssertionError("missing piece lookup");
        var refs = manager.getAllStructuresAt(pos).get(structure);
        if (refs == null || !refs.contains(origin)) throw new AssertionError("missing remote reference");
        var filled = new ArrayList<StructureStart>();
        manager.fillStartsForStructure(structure, refs, filled::add);
        if (!filled.equals(byType)) throw new AssertionError("inconsistent spawning starts");
        if (chunk.getReferencesForStructure(structure).contains(origin)) throw new AssertionError("polluted chunk references");
    }
}
