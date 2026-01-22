package settingdust.async_structure_placer.util

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Generic Tiered Task Scheduler for parallel structure generation.
 *
 * Implements a Breadth-First Search (BFS) approach with depth-based synchronization:
 * 1. Processes tasks layer by layer (depth).
 * 2. Tasks within the same layer are executed in parallel (up to maxConcurrentBranches).
 * 3. All tasks in the current layer must complete before the next layer begins.
 *
 * @param T The type of the task context object.
 * @param maxDepth The maximum depth of the generation tree.
 * @param maxConcurrentBranches The maximum number of concurrent coroutines.
 */
class TieredTaskScheduler<T>(
    private val maxDepth: Int,
    private val maxConcurrentBranches: Int
) {
    private val semaphore = Semaphore(maxConcurrentBranches)

    /**
     * Executes the scheduling process.
     *
     * @param initialTasks The list of root tasks to start with.
     * @param taskProcessor A suspend function that processes a single task and returns a list of child tasks.
     */
    suspend fun execute(
        initialTasks: List<T>,
        taskProcessor: suspend (T) -> List<T>
    ) = coroutineScope {
        var currentLayerTasks = initialTasks
        var currentDepth = 0

        while (currentDepth < maxDepth && currentLayerTasks.isNotEmpty()) {
            val nextLayerTasks = ConcurrentLinkedQueue<T>()

            // Process current layer in parallel
            val jobs = currentLayerTasks.map { task ->
                launch {
                    semaphore.withPermit {
                        val newTasks = taskProcessor(task)
                        nextLayerTasks.addAll(newTasks)
                    }
                }
            }

            // synchronization barrier: Wait for all tasks in the current layer to complete
            jobs.joinAll()

            // Move to next layer
            currentLayerTasks = nextLayerTasks.toList()
            currentDepth++
        }
    }
}