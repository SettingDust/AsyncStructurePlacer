package settingdust.async_structure_placer

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** One speculative lane. Required requests bypass the queue and claim any running check. */
internal class Predictions<K, V : Any>(
    private val scope: CoroutineScope,
    private val known: (K) -> Boolean,
    private val check: suspend (K) -> V?,
    private val expand: (K) -> Deferred<*>,
    private val failed: (K?, Exception) -> Unit
) : AutoCloseable {
    private val staged = mutableMapOf<K, Deferred<V?>>()
    private val updates = Channel<() -> Map<K, Boolean>>(Channel.CONFLATED)

    init {
        scope.launch {
            for (update in updates) {
                val targets = try {
                    update()
                } catch (error: Exception) {
                    ensureActive()
                    failed(null, error)
                    continue
                }
                synchronized(staged) { staged.keys.retainAll(targets.keys) }
                for ((key, nearby) in targets) {
                    ensureActive()
                    if (latest !== update) break
                    try {
                        if (known(key)) continue
                        if (nearby) {
                            expand(key).await()
                        } else {
                            val task = synchronized(staged) {
                                if (!scope.isActive || known(key)) null
                                else staged.getOrPut(key) { scope.async { check(key) } }
                            }
                            task?.await()
                        }
                    } catch (error: Exception) {
                        ensureActive()
                        synchronized(staged) { staged.remove(key) }
                        failed(key, error)
                    }
                }
            }
        }
    }

    @Volatile private var latest: (() -> Map<K, Boolean>)? = null

    fun update(targets: () -> Map<K, Boolean>) {
        latest = targets
        updates.trySend(targets)
    }

    fun prepared(key: K) = synchronized(staged) { staged[key]?.isCompleted == true }

    suspend fun take(key: K): V? {
        val task = synchronized(staged) { staged.remove(key) } ?: return null
        return try {
            task.await()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null // A speculative failure must not prevent an ordinary request.
        }
    }

    override fun close() {
        updates.cancel()
        latest = null
        synchronized(staged) { staged.clear() }
    }
}
