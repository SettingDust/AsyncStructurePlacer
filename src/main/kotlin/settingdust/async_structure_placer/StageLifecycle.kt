package settingdust.async_structure_placer

import java.util.concurrent.CompletableFuture

/** One registration per stage, plus one for the owner until prediction shutdown finishes. */
internal class StageLifecycle(private val onClosed: () -> Unit) {
    private var remaining = 1
    @Volatile var open = true
        private set

    fun <T> track(start: () -> CompletableFuture<T>): CompletableFuture<T> {
        synchronized(this) {
            check(open) { "Structure planner is closing" }
            remaining++
        }
        val task = try {
            start()
        } catch (error: Throwable) {
            release()
            throw error
        }
        // Cancelling a waiter must not suppress cleanup or release a running stage.
        return task.whenComplete { _, _ -> release() }.copy()
    }

    fun close(stopPredictions: () -> Unit) {
        synchronized(this) {
            if (!open) return
            open = false
        }
        try {
            stopPredictions()
        } finally {
            release()
        }
    }

    private fun release() {
        if (synchronized(this) { --remaining == 0 }) onClosed()
    }
}
