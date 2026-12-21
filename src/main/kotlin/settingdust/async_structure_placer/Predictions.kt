package settingdust.async_structure_placer

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore

/** Refresh candidates independently of admission. Only the latest snapshot can submit. */
internal class Predictions<K>(
    private val cache: PlanCache<K, *>,
    coordinator: CoroutineDispatcher,
    private val expand: (K) -> Deferred<*>,
    private val failed: (K?, Exception) -> Unit
) : AutoCloseable {
    private val updates = Channel<() -> Set<K>>(Channel.CONFLATED)
    private val ranked = Channel<Pair<() -> Set<K>, Set<K>>>(Channel.CONFLATED)
    @Volatile private var latest: (() -> Set<K>)? = null

    init {
        cache.scope.launch(coordinator) {
            // Expired keys leave the cache before their cancelled jobs finish. Keep their
            // permits until completion so rapid movement cannot queue unbounded work.
            val slots = Semaphore(PREDICTION_PARALLELISM)
            for ((update, targets) in ranked) {
                for (key in targets) {
                    if (latest !== update) break
                    if (cache.contains(key)) continue
                    slots.acquire()
                    val plan = try {
                        cache.admitPrediction {
                            if (latest !== update || cache.contains(key)) null else expand(key)
                        }
                    } catch (error: Exception) {
                        ensureActive()
                        failed(key, error)
                        null
                    }
                    if (plan == null) slots.release()
                    else plan.invokeOnCompletion { error ->
                        slots.release()
                        if (error is Exception && error !is CancellationException) failed(key, error)
                    }
                }
            }
        }
        // Refresh even while both layout workers are busy or admission is suspended.
        cache.scope.launch(coordinator) {
            for (update in updates) {
                if (latest !== update) continue
                val targets = try {
                    update()
                } catch (error: Exception) {
                    ensureActive()
                    failed(null, error)
                    continue
                }
                if (latest === update) ranked.trySend(update to targets)
            }
        }
    }

    fun update(targets: () -> Set<K>) = update({ true }, targets)

    fun update(keep: (K) -> Boolean, targets: () -> Set<K>) {
        // Invalidate queued submissions before taking the admission lock. Both workers
        // can be busy in synchronous Jigsaw code when the player moves away.
        latest = targets
        cache.cancelPredictionsOutside(keep)
        updates.trySend(targets)
    }

    override fun close() {
        latest = null
        updates.cancel()
        ranked.cancel()
    }
}
