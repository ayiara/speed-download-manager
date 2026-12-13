package com.sdm.speeddownloadmanager.engine

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Pure Kotlin FIFO queue promotion helper enforcing [maxConcurrentDownloads].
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
}

/**
 * Thread-safe, coroutine-serialized FIFO queue controller that enforces `maxConcurrentDownloads`
 * across enqueue, completion, pause, failure, cancellation, and concurrency limit updates.
 */
class DownloadQueueController(
    initialMaxConcurrent: Int,
    private val onPromote: suspend (Long) -> Unit = {}
) {
    private val mutex = Mutex()
    private var maxConcurrent: Int = initialMaxConcurrent.coerceAtLeast(1)
    private val activeIds = LinkedHashSet<Long>()
    private val queuedIds = ArrayDeque<Long>()

    suspend fun enqueue(taskId: Long): List<Long> = enqueueBatch(listOf(taskId))

    suspend fun enqueueBatch(taskIds: List<Long>): List<Long> {
        val promoted = mutex.withLock {
            for (id in taskIds) {
                if (id !in activeIds && id !in queuedIds) {
                    queuedIds.addLast(id)
                }
            }
            promoteLocked()
        }
        for (id in promoted) {
            onPromote(id)
        }
        return promoted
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
            promoteLocked()
        }
        for (id in promoted) {
            onPromote(id)
        }
        return promoted
    }

    private fun promoteLocked(): List<Long> {
        val toPromote = DownloadQueueCoordinator.selectTasksToPromote(
            activeTaskIds = activeIds,
            queuedTaskIdsInFifoOrder = queuedIds.toList(),
            maxConcurrentDownloads = maxConcurrent
        )
        for (id in toPromote) {
            queuedIds.remove(id)
            activeIds.add(id)
        }
        return toPromote
    }
}
