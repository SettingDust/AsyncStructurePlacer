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
import settingdust.async_structure_placer.WorldPlans;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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
        ((LocalView) proto).aspSetStarts(List.of(start));
        var full = new LevelChunk(level, proto, null);
        var proxy = new ImposterProtoChunk(full, false);
        checkRegion(level, full, start);
        checkRegion(level, proxy, start);
        ((LocalView) full).aspSetStarts(List.of());
        try (var reloaded = new WorldPlans(level)) {
            var saved = reloaded.restoreView(proxy).join();
            ((LocalView) proxy).aspSetStarts(saved);
            var restored = saved.stream().filter(s -> s.getChunkPos().equals(origin) && s.getStructure() == start.getStructure())
                    .findFirst().orElseThrow();
            checkRegion(level, full, restored);
        }
        System.out.println("ASP_QUERIES_OK " + target);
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
