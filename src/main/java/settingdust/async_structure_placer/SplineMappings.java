package settingdust.async_structure_placer;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.levelgen.DensityFunction;

import java.util.IdentityHashMap;
import java.util.function.Supplier;

/** Only synchronous ASP layout work may reuse mappings, and only within a single noise column. */
public final class SplineMappings {
    private static final boolean ENABLED = !Boolean.getBoolean("asp.disableSplineCache");
    private static final ThreadLocal<SplineMappings> CURRENT = new ThreadLocal<>();

    private final IdentityHashMap<DensityFunction, DensityFunction> mapped = new IdentityHashMap<>(8);
    private DensityFunction.Visitor visitor;
    private boolean inColumn;

    private SplineMappings() {}

    public static <T> T planning(Supplier<T> work) {
        if (!ENABLED) return work.get();
        var previous = CURRENT.get();
        CURRENT.set(new SplineMappings());
        try {
            return work.get();
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    public static SplineMappings current() {
        return CURRENT.get();
    }

    public <T> T column(Supplier<T> work) {
        // A nested column must leave the outer visitor and wrappers intact.
        if (inColumn) return planning(() -> current().column(work));
        inColumn = true;
        try {
            return work.get();
        } finally {
            inColumn = false;
            visitor = null;
            mapped.clear();
        }
    }

    public DensityFunction map(DensityFunction source, DensityFunction.Visitor next, Operation<DensityFunction> original) {
        if (!inColumn) return original.call(source, next);
        if (visitor != next) {
            mapped.clear();
            visitor = next;
        }
        var result = mapped.get(source);
        if (result != null) return result;
        result = original.call(source, next);
        if (visitor == next) mapped.put(source, result);
        return result;
    }
}
