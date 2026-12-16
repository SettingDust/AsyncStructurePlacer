package settingdust.async_structure_placer;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

// Query-only snapshot. Vanilla passes the exact set from getAllStructuresAt to
// fillStartsForStructure for spawn overrides, without the queried chunk position.
public final class QueryReferences extends LongOpenHashSet {
    private final List<StructureStart> remote = new ArrayList<>();

    private QueryReferences(LongSet local) {
        super(local);
    }

    private void include(StructureStart start) {
        if (add(start.getChunkPos().toLong())) remote.add(start);
    }

    public static LongSet merge(LongSet local, Structure structure, List<StructureStart> starts) {
        QueryReferences result = null;
        for (var start : starts) {
            if (start.getStructure() != structure) continue;
            if (result == null) result = new QueryReferences(local);
            result.include(start);
        }
        return result == null ? local : result;
    }

    public static Map<Structure, LongSet> merge(Map<Structure, LongSet> local, List<StructureStart> starts) {
        if (starts.isEmpty()) return local;
        var result = new LinkedHashMap<>(local);
        for (var start : starts) {
            var structure = start.getStructure();
            var refs = result.getOrDefault(structure, LongSets.EMPTY_SET);
            var combined = refs instanceof QueryReferences query ? query : new QueryReferences(refs);
            combined.include(start);
            result.put(structure, combined);
        }
        return Collections.unmodifiableMap(result);
    }

    public void fill(Structure structure, Consumer<LongSet> vanilla, Consumer<StructureStart> output) {
        var local = new LongOpenHashSet(this);
        for (var start : remote) local.remove(start.getChunkPos().toLong());
        vanilla.accept(local);
        for (var start : remote) {
            if (start.getStructure() == structure && contains(start.getChunkPos().toLong())) output.accept(start);
        }
    }
}
