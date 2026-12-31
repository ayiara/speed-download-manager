package com.sdm.speeddownloadmanager.engine

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PrioritizedQueuedTask(
    val taskId: Long,
    val priority: Int = DownloadPriority.NORMAL
)

/**
 * Pure Kotlin priority-aware FIFO queue promotion helper enforcing [maxConcurrentDownloads].
 */
object DownloadQueueCoordinator {

    /**
     * Selects the next queued task IDs to promote in strict FIFO order without exceeding
     * [maxConcurrentDownloads]. Any task already in [activeTaskIds] is excluded, and duplicate
     * entries in [queuedTaskIdsInFifoOrder] are ignored while preserving FIFO order.
     */
    fun selectTasksToPromote(
        activeTaskIds: Set<Long>,
        queuedTaskIdsInFifoOrder: List<Long>,
        maxConcurrentDownloads: Int
    ): List<Long> {
        val limit = maxConcurrentDownloads.coerceAtLeast(1)
        val availableSlots = (limit - activeTaskIds.size).coerceAtLeast(0)
        if (availableSlots == 0 || queuedTaskIdsInFifoOrder.isEmpty()) {
            return emptyList()
        }

        val promoted = ArrayList<Long>(minOf(availableSlots, queuedTaskIdsInFifoOrder.size))
        val seen = HashSet<Long>(activeTaskIds.size + availableSlots)
        seen.addAll(activeTaskIds)

        for (candidateId in queuedTaskIdsInFifoOrder) {
            if (promoted.size >= availableSlots) break
            if (seen.add(candidateId)) {
                promoted.add(candidateId)
            }
        }
        return promoted
    }

    /**
     * Selects queued tasks ordered by descending [DownloadPriority] (`HIGH > NORMAL > LOW`)
     * while preserving FIFO order among tasks with identical priority.
     */
    fun selectTasksToPromoteByPriority(
        activeTaskIds: Set<Long>,
        queuedTasksInFifoOrder: List<PrioritizedQueuedTask>,
        maxConcurrentDownloads: Int
    ): List<Long> {
        if (queuedTasksInFifoOrder.isEmpty()) return emptyList()
        val orderedIds = queuedTasksInFifoOrder
            .withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<PrioritizedQueuedTask>> {
                    DownloadPriority.normalize(it.value.priority)
                }.thenBy { it.index }
            )
            .map { it.value.taskId }
        return selectTasksToPromote(activeTaskIds, orderedIds, maxConcurrentDownloads)
    }
}

/**
 * Thread-safe, coroutine-serialized priority + FIFO queue controller that enforces
 * `maxConcurrentDownloads` across enqueue, completion, pause, failure, cancellation,
 * priority updates, and concurrency limit updates.
 */
class DownloadQueueController(
    initialMaxConcurrent: Int,
    private val onPromote: suspend (Long) -> Unit = {}
) {
    private val mutex = Mutex()
    private var maxConcurrent: Int = initialMaxConcurrent.coerceAtLeast(1)
    private val activeIds = LinkedHashSet<Long>()
    private val queuedIds = ArrayDeque<Long>()
    private val priorities = HashMap<Long, Int>()

    suspend fun enqueue(taskId: Long, priority: Int = DownloadPriority.NORMAL): List<Long> =
        enqueueBatchWithPriorities(listOf(PrioritizedQueuedTask(taskId, priority)))

    suspend fun enqueueBatch(taskIds: List<Long>): List<Long> =
        enqueueBatchWithPriorities(taskIds.map { PrioritizedQueuedTask(it, DownloadPriority.NORMAL) })

    suspend fun enqueueBatchWithPriorities(tasks: List<PrioritizedQueuedTask>): List<Long> {
        val promoted = mutex.withLock {
            for (item in tasks) {
                priorities[item.taskId] = DownloadPriority.normalize(item.priority)
                if (item.taskId !in activeIds && item.taskId !in queuedIds) {
                    queuedIds.addLast(item.taskId)
                }
            }
            promoteLocked()
        }
        for (id in promoted) {
            onPromote(id)
        }
        return promoted
    }

    suspend fun updatePriority(taskId: Long, priority: Int) {
        mutex.withLock {
            priorities[taskId] = DownloadPriority.normalize(priority)
        }
    }

    suspend fun onTaskFinished(taskId: Long): List<Long> = releaseSlotAndPromote(taskId)

    suspend fun onTaskPaused(taskId: Long): List<Long> = releaseSlotAndPromote(taskId)

    suspend fun onTaskFailed(taskId: Long): List<Long> = releaseSlotAndPromote(taskId)

    suspend fun onTaskCancelled(taskId: Long): List<Long> = releaseSlotAndPromote(taskId)

    suspend fun updateMaxConcurrent(newLimit: Int): List<Long> {
        val promoted = mutex.withLock {
            maxConcurrent = newLimit.coerceAtLeast(1)
            promoteLocked()
        }
        for (id in promoted) {
            onPromote(id)
        }
        return promoted
    }

    suspend fun activeSnapshot(): Set<Long> = mutex.withLock { activeIds.toSet() }

    suspend fun queuedSnapshot(): List<Long> = mutex.withLock { queuedIds.toList() }

    private suspend fun releaseSlotAndPromote(taskId: Long): List<Long> {
        val promoted = mutex.withLock {
            activeIds.remove(taskId)
            queuedIds.remove(taskId)
            priorities.remove(taskId)
            promoteLocked()
        }
        for (id in promoted) {
            onPromote(id)
        }
        return promoted
    }

    private fun promoteLocked(): List<Long> {
        val prioritized = queuedIds.map { id ->
            PrioritizedQueuedTask(
                taskId = id,
                priority = priorities[id] ?: DownloadPriority.NORMAL
            )
        }
        val toPromote = DownloadQueueCoordinator.selectTasksToPromoteByPriority(
            activeTaskIds = activeIds,
            queuedTasksInFifoOrder = prioritized,
            maxConcurrentDownloads = maxConcurrent
        )
        for (id in toPromote) {
            queuedIds.remove(id)
            activeIds.add(id)
        }
        return toPromote
    }
}
