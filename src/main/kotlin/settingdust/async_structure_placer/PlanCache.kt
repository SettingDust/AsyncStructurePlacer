package settingdust.async_structure_placer

import kotlinx.coroutines.*
import kotlinx.coroutines.future.future
import java.util.concurrent.CompletableFuture

/** A cancelled chunk must not cancel the plan shared with other chunks. */
internal class PlanCache<K, V>(
    dispatcher: CoroutineDispatcher,
    predictionDispatcher: CoroutineDispatcher,
    private val capacity: Int
) : AutoCloseable {
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    // Both dispatchers share the level Job. Promotion keeps the original task and dispatcher.
    val predictionScope = scope + predictionDispatcher
    private val pending = mutableMapOf<K, Deferred<V>>()
    private val ready = LinkedHashMap<K, Deferred<V>>(16, 0.75f, true)
    private val required = mutableSetOf<Deferred<V>>()
    private var idle: CompletableDeferred<Unit>? = null

    @Synchronized
    fun contains(key: K) = key in pending || key in ready

    @Synchronized
    fun ready(key: K) = key in ready

    fun request(key: K, compute: suspend () -> V): Deferred<V> = request(key, true, compute)

    @Synchronized
    fun request(key: K, demand: Boolean, compute: suspend () -> V): Deferred<V> {
        ready[key]?.let { return it }
        pending[key]?.takeUnless { it.isCancelled }?.let {
            if (demand) required.add(it)
            return it
        }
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
                if (required.remove(plan) && required.isEmpty()) idle.also { idle = null } else null
            }
            wake?.complete(Unit)
        }
        return plan
    }

    // Only the serial prediction loop submits here. Admission and promotion share one lock.
    suspend fun admitPrediction(submit: () -> Deferred<*>?): Deferred<*>? {
        while (true) {
            val wait = synchronized(this) {
                if (!scope.isActive) return null
                if (required.isEmpty()) return submit()
                idle ?: CompletableDeferred<Unit>().also { idle = it }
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
        synchronized(this) { ready.clear() }
    }
}

internal inline fun cells(x: Int, z: Int, radius: Int, spacing: Int, visit: (Int, Int) -> Unit) {
    for (cx in Math.floorDiv(x - radius, spacing)..Math.floorDiv(x + radius, spacing)) {
        for (cz in Math.floorDiv(z - radius, spacing)..Math.floorDiv(z + radius, spacing)) {
            visit(cx * spacing, cz * spacing)
        }
    }
}
