package settingdust.async_structure_placer

import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

/** Only spans a synchronous Structure.generate call. Never suspend with a job installed. */
internal object PlanningCancellation {
    private val current = ThreadLocal<Job>()

    fun <T> during(job: Job, generate: () -> T): T {
        val previous = current.get()
        current.set(job)
        try {
            return generate()
        } finally {
            if (previous == null) current.remove() else current.set(previous)
        }
    }

    @JvmStatic
    fun check() {
        current.get()?.ensureActive()
    }
}
