package settingdust.async_structure_placer

import net.minecraft.resources.ResourceLocation
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.function.BiConsumer

/** Confidence in the Jigsaw search model, not a bound on arbitrary processor writes. */
internal enum class RangeConfidence { KNOWN, ESTIMATED, UNKNOWN }

/** Owned by one catalog, including requests that finish after a template reload. */
internal class RangeDiagnostics(
    private val dimension: ResourceLocation,
    private val report: BiConsumer<String, Throwable?> = BiConsumer { message, error ->
        LoggerFactory.getLogger("async_structure_placer").warn(message, error)
    }
) {
    enum class Reason(val advice: String) {
        ESTIMATED("Search radius is estimated; check root pool elements, aliases and template bounds."),
        ANALYSIS_FAILED("New layouts use vanilla; check the template pools and the exception below."),
        PLACEMENT("New layouts use vanilla; use random_spread for extended Jigsaw sets."),
        UNKEYED("New layouts use vanilla; register the structure set with a stable ID."),
        SHARED("Shared sets use vanilla; check overlapping members and split unsupported combinations."),
        UNSUPPORTED_JIGSAW("Unrecognized Jigsaw implementation; check the structure type and mod compatibility."),
        UNRESOLVED("An unsupported draw uses vanilla; separate large Jigsaws from unsupported candidates.")
    }

    private val seen = ConcurrentHashMap.newKeySet<Pair<String, Reason>>()

    fun warn(set: String, reason: Reason, radius: Int? = null, error: Throwable? = null) {
        if (!seen.add(set to reason)) return
        val limit = if (reason == Reason.ESTIMATED) "the estimated search radius" else "vanilla’s 8-chunk range"
        report.accept("[ASP] dimension=$dimension set=$set reason=$reason radiusChunks=${radius ?: "unknown"}. " +
            "Jigsaw pieces beyond $limit may be missing. ${reason.advice}", error)
    }
}
