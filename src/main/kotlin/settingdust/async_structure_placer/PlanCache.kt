package settingdust.async_structure_placer

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** A cancelled chunk must not cancel the plan shared with other chunks. */
internal class PlanCache<K, V>(private val executor: Executor, private val capacity: Int) {
    private val pending = mutableMapOf<K, CompletableFuture<V>>()
    private val ready = LinkedHashMap<K, V>(16, 0.75f, true)

    @Synchronized
    fun request(key: K, compute: () -> V): CompletableFuture<V> {
        if (ready.containsKey(key)) return CompletableFuture.completedFuture(ready.getValue(key))
        pending[key]?.let { return it.copy() }
        val future = CompletableFuture.supplyAsync(compute, executor)
        pending[key] = future
        future.whenComplete { value, error ->
            synchronized(this) {
                pending.remove(key)
                if (error == null) {
                    ready[key] = value
                    if (ready.size > capacity) ready.remove(ready.keys.first())
                }
            }
        }
        return future.copy()
    }
}

internal fun <T> gather(tasks: List<CompletableFuture<T>>): CompletableFuture<List<T>> =
    CompletableFuture.allOf(*tasks.toTypedArray()).thenApply { tasks.map { it.join() } }

internal inline fun cells(x: Int, z: Int, radius: Int, spacing: Int, visit: (Int, Int) -> Unit) {
    for (cx in Math.floorDiv(x - radius, spacing)..Math.floorDiv(x + radius, spacing)) {
        for (cz in Math.floorDiv(z - radius, spacing)..Math.floorDiv(z + radius, spacing)) {
            visit(cx * spacing, cz * spacing)
        }
    }
}
