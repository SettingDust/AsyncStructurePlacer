package settingdust.async_structure_placer

import kotlinx.coroutines.*
import kotlinx.coroutines.future.future
import java.util.concurrent.CompletableFuture

internal const val PREDICTION_PARALLELISM = 2

/** A cancelled chunk must not cancel the plan shared with other chunks. */
internal class PlanCache<K, V>(
    dispatcher: CoroutineDispatcher,
    predictionDispatcher: CoroutineDispatcher,
    private val capacity: Int
) : AutoCloseable {
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    // Both dispatchers share the level Job. Promotion keeps the original task and dispatcher.
    private val predictionScope = scope + predictionDispatcher
    private val pending = mutableMapOf<K, Deferred<V>>()
    private val ready = LinkedHashMap<K, Deferred<V>>(16, 0.75f, true)
    private val required = mutableSetOf<Deferred<V>>()
    private var capacityAvailable: CompletableDeferred<Unit>? = null

    @Synchronized
    fun contains(key: K) = key in pending || key in ready || reserved(key)

    // Only speculative admission consults these keys. They never stand in for a plan.
    private var active = mutableMapOf<K, Int>()
    private val recent = linkedSetOf<K>()

    @Synchronized
    fun reserved(key: K) = key in active || key in recent

    @Synchronized
    fun invalidateStarts() {
        active = mutableMapOf()
        recent.clear()
    }

    @Synchronized
    fun beginStarts() = Starts(active)

    inner class Starts(private val generation: MutableMap<K, Int>) {
        private val claims = mutableMapOf<K, Deferred<V>?>()

        // Reserve even a promoted task. Its failure can remove it from pending
        // before the awaiting coroutine hands the set back to vanilla.
        fun take(key: K): Deferred<V>? = synchronized(this@PlanCache) {
            if (key !in claims) generation[key] = (generation[key] ?: 0) + 1
            claim(key).also { claims[key] = it }
        }

        fun finish(success: Boolean) = synchronized(this@PlanCache) {
            if (generation !== active) return@synchronized
            for ((key, plan) in claims) {
                val count = generation.getValue(key)
                if (count == 1) generation.remove(key) else generation[key] = count - 1
                if (success && (plan == null || plan.isCancelled)) {
                    recent.remove(key)
                    recent.add(key)
                    if (recent.size > capacity) recent.remove(recent.first())
                }
            }
            claims.clear()
        }
    }

    @Synchronized
    fun ready(key: K) = key in ready

    fun request(key: K, compute: suspend () -> V): Deferred<V> = request(key, true, compute)

    /** Promote a prediction without starting a computation on a cache miss. */
    @Synchronized
    fun claim(key: K): Deferred<V>? = existing(key, true)

    // Promotion and expiration must agree on which side owns the task. Cancellation can
    // synchronously run completion handlers, so never cancel while iterating pending.
    @Synchronized
    fun cancelPredictionsOutside(keep: (K) -> Boolean) {
        val stale = pending.filter { (key, task) -> task !in required && !keep(key) }
        for ((key, task) in stale) {
            if (task in required) continue // A previous cancellation callback may have promoted it.
            task.cancel()
            if (task.isCancelled) pending.remove(key, task)
        }
    }

    private fun existing(key: K, demand: Boolean): Deferred<V>? {
        ready[key]?.let { return it }
        val task = pending[key]?.takeUnless { it.isCancelled } ?: return null
        if (demand) required.add(task)
        return task
    }

    @Synchronized
    fun request(key: K, demand: Boolean, compute: suspend () -> V): Deferred<V> {
        existing(key, demand)?.let { return it }
        val owner = if (demand) scope else predictionScope
        val plan = owner.async { compute() }
        if (demand) required.add(plan)
        pending[key] = plan
        plan.invokeOnCompletion { error ->
            val wake = synchronized(this) {
                if (pending.remove(key, plan) && error == null && scope.isActive) {
                    ready[key] = plan
                    if (ready.size > capacity) ready.remove(ready.keys.first())
                }
                required.remove(plan)
                if (canAdmitPrediction()) {
                    capacityAvailable.also { capacityAvailable = null }
                } else null
            }
            wake?.complete(Unit)
        }
        return plan
    }

    private fun canAdmitPrediction() = pending.size < PREDICTION_PARALLELISM

    // Admission and promotion share one lock.
    suspend fun admitPrediction(submit: () -> Deferred<*>?): Deferred<*>? {
        while (true) {
            val wait = synchronized(this) {
                if (!scope.isActive) return null
                // Count each unfinished plan once, even after promotion. Demand bypasses
                // this gate and never preempts a shared computation already in flight.
                if (canAdmitPrediction()) return submit()
                capacityAvailable ?: CompletableDeferred<Unit>().also { capacityAvailable = it }
            }
            wait.await()
        }
    }

    // Only the waiter belongs to the chunk. Plans are siblings in the level scope.
    fun <R> collect(tasks: List<Deferred<V>>, transform: (List<V>) -> R): CompletableFuture<R> =
        scope.future(start = CoroutineStart.UNDISPATCHED) {
            ensureActive()
            transform(tasks.awaitAll())
        }

    override fun close() {
        scope.cancel()
        synchronized(this) {
            invalidateStarts()
            ready.clear()
        }
    }
}
