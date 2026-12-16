package settingdust.async_structure_placer

import kotlinx.coroutines.*
import kotlinx.coroutines.future.future
import java.util.concurrent.CompletableFuture

/** A cancelled chunk must not cancel the plan shared with other chunks. */
internal class PlanCache<K, V>(dispatcher: CoroutineDispatcher, private val capacity: Int) : AutoCloseable {
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val pending = mutableMapOf<K, Deferred<V>>()
    private val ready = LinkedHashMap<K, Deferred<V>>(16, 0.75f, true)

    @Synchronized
    fun contains(key: K) = key in pending || key in ready

    @Synchronized
    fun ready(key: K) = key in ready

    @Synchronized
    fun request(key: K, compute: suspend () -> V): Deferred<V> {
        ready[key]?.let { return it }
        pending[key]?.takeUnless { it.isCancelled }?.let { return it }
        val plan = scope.async { compute() }
        pending[key] = plan
        plan.invokeOnCompletion { error ->
            synchronized(this) {
                if (pending.remove(key, plan) && error == null && scope.isActive) {
                    ready[key] = plan
                    if (ready.size > capacity) ready.remove(ready.keys.first())
                }
            }
        }
        return plan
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
