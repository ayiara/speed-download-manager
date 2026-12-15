package com.sdm.speeddownloadmanager.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DownloadQueueCoordinatorTest {

    @Test
    fun selectTasksToPromote_respectsConcurrencyLimitAndFifoOrder() {
        val promoted = DownloadQueueCoordinator.selectTasksToPromote(
            activeTaskIds = setOf(1L),
            queuedTaskIdsInFifoOrder = listOf(2L, 3L, 4L, 5L),
            maxConcurrentDownloads = 3
        )
        assertEquals(listOf(2L, 3L), promoted)
    }

    @Test
    fun selectTasksToPromote_returnsEmptyWhenAtOrAboveLimit() {
        assertEquals(
            emptyList<Long>(),
            DownloadQueueCoordinator.selectTasksToPromote(
                activeTaskIds = setOf(1L, 2L),
                queuedTaskIdsInFifoOrder = listOf(3L, 4L),
                maxConcurrentDownloads = 2
            )
        )
        assertEquals(
            emptyList<Long>(),
            DownloadQueueCoordinator.selectTasksToPromote(
                activeTaskIds = setOf(1L, 2L, 3L),
                queuedTaskIdsInFifoOrder = listOf(4L),
                maxConcurrentDownloads = 2
            )
        )
    }

    @Test
    fun selectTasksToPromote_skipsActiveAndDuplicateQueuedIds() {
        val promoted = DownloadQueueCoordinator.selectTasksToPromote(
            activeTaskIds = setOf(10L),
            queuedTaskIdsInFifoOrder = listOf(10L, 20L, 20L, 30L, 40L),
            maxConcurrentDownloads = 3
        )
        assertEquals(listOf(20L, 30L), promoted)
    }

    @Test
    fun controller_enqueuingFiveWithLimitTwoStartsTwoAndKeepsThreeQueued() = runTest {
        val startedIds = mutableListOf<Long>()
        val controller = DownloadQueueController(
            initialMaxConcurrent = 2,
            onPromote = { id -> startedIds.add(id) }
        )

        val promoted = controller.enqueueBatch(listOf(1L, 2L, 3L, 4L, 5L))

        assertEquals(listOf(1L, 2L), promoted)
        assertEquals(listOf(1L, 2L), startedIds)
        assertEquals(setOf(1L, 2L), controller.activeSnapshot())
        assertEquals(listOf(3L, 4L, 5L), controller.queuedSnapshot())
    }

    @Test
    fun controller_promotesFifoOnFinishPauseFailAndCancel() = runTest {
        val promotionLog = mutableListOf<Long>()
        val controller = DownloadQueueController(
            initialMaxConcurrent = 2,
            onPromote = { id -> promotionLog.add(id) }
        )

        // Enqueue 6 tasks -> only first 2 start immediately, remaining 4 stay QUEUED
        val initialPromoted = controller.enqueueBatch(listOf(1L, 2L, 3L, 4L, 5L, 6L))
        assertEquals(listOf(1L, 2L), initialPromoted)
        assertEquals(setOf(1L, 2L), controller.activeSnapshot())
        assertEquals(listOf(3L, 4L, 5L, 6L), controller.queuedSnapshot())

        // Finish #1 -> promotes #3
        assertEquals(listOf(3L), controller.onTaskFinished(1L))
        assertEquals(setOf(2L, 3L), controller.activeSnapshot())

        // Pause #2 -> promotes #4
        assertEquals(listOf(4L), controller.onTaskPaused(2L))
        assertEquals(setOf(3L, 4L), controller.activeSnapshot())

        // Fail #3 -> promotes #5
        assertEquals(listOf(5L), controller.onTaskFailed(3L))
        assertEquals(setOf(4L, 5L), controller.activeSnapshot())

        // Cancel #4 -> promotes #6
        assertEquals(listOf(6L), controller.onTaskCancelled(4L))
        assertEquals(setOf(5L, 6L), controller.activeSnapshot())
        assertTrue(controller.queuedSnapshot().isEmpty())

        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), promotionLog)
    }

    @Test
    fun controller_updateMaxConcurrentPromotesAdditionalQueuedTasks() = runTest {
        val controller = DownloadQueueController(initialMaxConcurrent = 1)
        controller.enqueueBatch(listOf(1L, 2L, 3L, 4L))
        assertEquals(setOf(1L), controller.activeSnapshot())
        assertEquals(listOf(2L, 3L, 4L), controller.queuedSnapshot())

        val newlyPromoted = controller.updateMaxConcurrent(3)
        assertEquals(listOf(2L, 3L), newlyPromoted)
        assertEquals(setOf(1L, 2L, 3L), controller.activeSnapshot())
        assertEquals(listOf(4L), controller.queuedSnapshot())
    }

    @Test
    fun controller_emptyQueueAndAllRemainingPausedOrFailedDoesNotCrashOrLoop() = runTest {
        val controller = DownloadQueueController(initialMaxConcurrent = 2)

        // Operations on an empty queue safely return empty promotions
        assertTrue(controller.onTaskFinished(999L).isEmpty())
        assertTrue(controller.onTaskPaused(999L).isEmpty())
        assertTrue(controller.onTaskFailed(999L).isEmpty())
        assertTrue(controller.onTaskCancelled(999L).isEmpty())
        assertTrue(controller.updateMaxConcurrent(4).isEmpty())

        // Enqueue 4 tasks: [1, 2] active, [3, 4] queued
        controller.enqueueBatch(listOf(1L, 2L, 3L, 4L))

        // Pause/fail the queued tasks before active slots free up
        assertTrue(controller.onTaskPaused(3L).isEmpty())
        assertTrue(controller.onTaskFailed(4L).isEmpty())
        assertTrue(controller.queuedSnapshot().isEmpty())
        assertEquals(setOf(1L, 2L), controller.activeSnapshot())

        // Finishing active tasks when no queued items remain produces empty promotions cleanly
        assertTrue(controller.onTaskFinished(1L).isEmpty())
        assertTrue(controller.onTaskFinished(2L).isEmpty())
        // Duplicate completion notification is a safe no-op
        assertTrue(controller.onTaskFinished(2L).isEmpty())
        assertTrue(controller.activeSnapshot().isEmpty())
        assertTrue(controller.queuedSnapshot().isEmpty())
    }

    @Test
    fun controller_simultaneousCompletionsNeverExceedLimitOrPromoteTwice() = runBlocking {
        val maxConcurrent = 3
        val totalTasks = 30
        val currentActive = AtomicInteger(0)
        val peakActive = AtomicInteger(0)
        val promotedIds = mutableListOf<Long>()
        val logMutex = Mutex()

        val controller = DownloadQueueController(
            initialMaxConcurrent = maxConcurrent,
            onPromote = { id ->
                val activeNow = currentActive.incrementAndGet()
                peakActive.accumulateAndGet(activeNow) { prev, next -> maxOf(prev, next) }
                logMutex.withLock { promotedIds.add(id) }
            }
        )

        val allIds = (1L..totalTasks.toLong()).toList()
        controller.enqueueBatch(allIds)

        // Repeatedly finish/pause/fail/cancel currently active tasks simultaneously from multiple workers
        var round = 0
        while (true) {
            val activeBatch = controller.activeSnapshot().toList()
            if (activeBatch.isEmpty()) break
            val currentRound = round++
            activeBatch.mapIndexed { idx, taskId ->
                async(Dispatchers.Default) {
                    delay(2L)
                    currentActive.decrementAndGet()
                    when ((currentRound + idx) % 4) {
                        0 -> controller.onTaskFinished(taskId)
                        1 -> controller.onTaskPaused(taskId)
                        2 -> controller.onTaskFailed(taskId)
                        else -> controller.onTaskCancelled(taskId)
                    }
                }
            }.awaitAll()
        }

        assertTrue(
            "Peak active ($peakActive) exceeded maxConcurrent ($maxConcurrent)",
            peakActive.get() <= maxConcurrent
        )
        assertEquals("Every task must be promoted exactly once", totalTasks, promotedIds.size)
        assertEquals("No task may be promoted twice", allIds.toSet(), promotedIds.toSet())
        assertTrue(controller.activeSnapshot().isEmpty())
        assertTrue(controller.queuedSnapshot().isEmpty())
    }
}
