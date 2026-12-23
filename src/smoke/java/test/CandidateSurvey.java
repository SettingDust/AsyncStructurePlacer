package test;

import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.placement.*;

/** Compare production grid enumeration with every coordinate, including negative cells. */
final class CandidateSurvey {
    static final boolean ENABLED = Boolean.getBoolean("asp.candidateSurvey");

    static void run(MinecraftServer server) {
        int dimensions = 0;
        for (var level : server.getAllLevels()) {
            dimensions++;
            var state = level.getChunkSource().getGeneratorState();
            var candidates = new settingdust.async_structure_placer.CandidateOrigins(state);
            int checked = 0;
            for (var holder : state.possibleStructureSets()) {
                if (!(holder.value().placement() instanceof RandomSpreadStructurePlacement placement)) continue;
                checked++;
                var center = new ChunkPos(-3, 7);
                var expected = new ArrayList<ChunkPos>();
                for (int x = center.x - 40; x <= center.x + 40; x++)
                    for (int z = center.z - 40; z <= center.z + 40; z++)
                        if (placement.isStructureChunk(state, x, z)) expected.add(new ChunkPos(x, z));
                int spacing = placement.spacing();
                expected.sort(Comparator.comparingInt((ChunkPos p) -> Math.floorDiv(p.x, spacing))
                        .thenComparingInt(p -> Math.floorDiv(p.z, spacing)));
                var id = holder.unwrapKey().orElseThrow().location();
                int radius = 40;
                for (int min : new int[] {0, 9}) {
                    var actual = new ArrayList<ChunkPos>();
                    candidates.forEach(placement, center, radius, min, (pos, distance) -> {
                        if (distance != center.getChessboardDistance(pos) || !candidates.contains(placement, pos))
                            throw new AssertionError(id + " invalid candidate " + pos);
                        actual.add(pos);
                        return kotlin.Unit.INSTANCE;
                    });
                    if (!actual.equals(expected.stream().filter(p -> center.getChessboardDistance(p) >= min).toList()))
                        throw new AssertionError(id + " candidate order or coverage " + min + ".." + radius);
                }
            }
            if (checked == 0) throw new AssertionError(level.dimension());
        }
        if (dimensions != 3) throw new AssertionError(dimensions);
        System.out.println("ASP_SURVEY_OK");
    }
}
