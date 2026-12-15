package com.sdm.speeddownloadmanager.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class PerThreadProgressAndWorkStealingTest {

    @Test
    fun httpChunks_eightThreads_mapsToExactlyEightThreadBlocksBeforeAndAfterWorkStealingSplits() {
        val totalBytes = 80_000_000L // 80 MB
        val chunkSize = 10_000_000L

        // 1-to-1 case: 8 chunks for 8 threads
        val initialChunks = List(8) { idx ->
            val start = idx * chunkSize
            val end = start + chunkSize - 1L
            HttpChunkProgressInput(
                startByte = start,
                endByte = end,
                downloadedBytes = (idx + 1) * 1_000_000L,
                isCompleted = false,
                isActive = idx % 2 == 0
            )
        }

        val blocks = SegmentWorkStealingScheduler.computeHttpThreadBlocks(
            chunks = initialChunks,
            totalBytes = totalBytes,
            targetThreads = 8,
            supportsRange = true
        )

        assertEquals(8, blocks.size)
        for (i in 0 until 8) {
            assertEquals(i, blocks[i].index)
            assertEquals((i + 1) * 0.1f, blocks[i].progress, 0.001f)
            assertEquals(i % 2 == 0, blocks[i].isActive)
            assertFalse(blocks[i].isCompleted)
        }

        // Dynamic work-stealing case: chunk 0 completed and chunk 7 split into 3 sub-chunks (total 10 chunks)
        // Visual bar must STILL produce exactly 8 thread blocks matching configured threadCount.
        val splitChunks = mutableListOf<HttpChunkProgressInput>()
        splitChunks.add(
            HttpChunkProgressInput(
                startByte = 0L,
                endByte = chunkSize - 1L,
                downloadedBytes = chunkSize,
                isCompleted = true,
                isActive = false
            )
        )
        for (idx in 1..6) {
            val start = idx * chunkSize
            splitChunks.add(
                HttpChunkProgressInput(
                    startByte = start,
                    endByte = start + chunkSize - 1L,
                    downloadedBytes = chunkSize / 2,
                    isCompleted = false,
                    isActive = true
                )
            )
        }
        // Chunk 7 split into 3 stolen sub-ranges covering [70MB..80MB)
        val c7Start = 7 * chunkSize
        splitChunks.add(HttpChunkProgressInput(c7Start, c7Start + 3_999_999L, 4_000_000L, true, false))
        splitChunks.add(HttpChunkProgressInput(c7Start + 4_000_000L, c7Start + 6_999_999L, 1_500_000L, false, true))
        splitChunks.add(HttpChunkProgressInput(c7Start + 7_000_000L, totalBytes - 1L, 500_000L, false, true))

        val splitBlocks = SegmentWorkStealingScheduler.computeHttpThreadBlocks(
            chunks = splitChunks,
            totalBytes = totalBytes,
            targetThreads = 8,
            supportsRange = true
        )

        assertEquals(8, splitBlocks.size)
        assertTrue(splitBlocks[0].isCompleted)
        assertFalse(splitBlocks[0].isActive)
        assertEquals(1f, splitBlocks[0].progress, 0.001f)
        // Block 7 combined progress: (4MB + 1.5MB + 0.5MB) / 10MB = 0.6f and still active
        assertEquals(0.6f, splitBlocks[7].progress, 0.001f)
        assertTrue(splitBlocks[7].isActive)
        assertFalse(splitBlocks[7].isCompleted)

        // Single-stream (non-range) HTTP always produces 1 block
        val singleStreamBlocks = SegmentWorkStealingScheduler.computeHttpThreadBlocks(
            chunks = listOf(HttpChunkProgressInput(0L, totalBytes - 1L, 20_000_000L, false, true)),
            totalBytes = totalBytes,
            targetThreads = 8,
            supportsRange = false
        )
        assertEquals(1, singleStreamBlocks.size)
        assertEquals(0.25f, singleStreamBlocks[0].progress, 0.001f)
        assertTrue(singleStreamBlocks[0].isActive)
    }

    @Test
    fun segmentedStream_1449SegmentsAcross8Threads_produces8ContiguousBlocksWithZeroGapsOrDuplicates() {
        val totalSegments = 1449
        val segments = List(totalSegments) { it }
        val scheduler = SegmentWorkStealingScheduler(
            allItems = segments,
            threadCount = 8
        )

        assertEquals(8, scheduler.partitionCount)
        val ranges = scheduler.partitionRangesSnapshot()
        assertEquals(8, ranges.size)

        val seen = HashSet<Int>(totalSegments)
        var expectedStart = 0
        for (range in ranges) {
            assertEquals("Partitions must be contiguous with zero gaps", expectedStart, range.first)
            assertTrue("Each partition must be non-empty", range.last >= range.first)
            for (seg in range) {
                assertTrue("Duplicate segment $seg detected", seen.add(seg))
            }
            expectedStart = range.last + 1
        }
        assertEquals(totalSegments, expectedStart)
        assertEquals(totalSegments, seen.size)

        val initialBlocks = scheduler.snapshotThreadBlocks()
        assertEquals(8, initialBlocks.size)
        assertTrue(initialBlocks.all { it.progress == 0f && !it.isActive && !it.isCompleted })
    }

    @Test
    fun workStealing_fastPartition0StealsFromSlowPartition1UntilAllComplete() = runBlocking {
        // 20 segments across 2 threads -> partition 0 = [0..9], partition 1 = [10..19]
        val segments = List(20) { it }
        val scheduler = SegmentWorkStealingScheduler(allItems = segments, threadCount = 2)
        val activeThreads = AtomicInteger(0)
        val processedByWorker = ConcurrentHashMap<Int, Int>()
        val stolenCount = AtomicInteger(0)
        val worker1FirstItemStarted = CompletableDeferred<Unit>()
        val releaseWorker1FirstItem = CompletableDeferred<Unit>()

        SegmentWorkStealingScheduler.runContinuousPool(
            scheduler = scheduler,
            activeThreadsAtomic = activeThreads,
            dispatcher = Dispatchers.Default
        ) { workerIndex, claimed ->
            if (claimed.stolenFromOtherPartition) {
                stolenCount.incrementAndGet()
            }
            if (workerIndex == 1 && claimed.item == 10) {
                // Hold worker 1 on its very first segment so worker 0 finishes partition 0 and steals from partition 1
                worker1FirstItemStarted.complete(Unit)
                releaseWorker1FirstItem.await()
            } else {
                if (workerIndex == 0 && claimed.item == 9) {
                    worker1FirstItemStarted.await()
                }
                if (claimed.stolenFromOtherPartition && stolenCount.get() >= 3) {
                    releaseWorker1FirstItem.complete(Unit)
                }
                delay(2)
            }
            processedByWorker[claimed.item] = workerIndex
        }

        assertEquals("All 20 segments must complete with zero drops", 20, processedByWorker.size)
        assertTrue(
            "Worker 0 must steal remaining segments from slower partition 1 (stolen=${stolenCount.get()})",
            stolenCount.get() >= 3
        )
        assertEquals("Active workers must return to 0 after pool finishes", 0, activeThreads.get())

        val finalBlocks = scheduler.snapshotThreadBlocks()
        assertEquals(2, finalBlocks.size)
        assertTrue(finalBlocks.all { it.isCompleted && !it.isActive && it.progress == 1f })
    }

    @Test
    fun continuousWorkerPool_maintainsFullConcurrencyWithoutMidDownloadDropsToOne() = runBlocking {
        val threadCount = 8
        val totalSegments = 80 // 10 segments per worker
        val segments = List(totalSegments) { it }
        val scheduler = SegmentWorkStealingScheduler(allItems = segments, threadCount = threadCount)
        val activeThreads = AtomicInteger(0)
        val peakActive = AtomicInteger(0)
        val minActiveWhileBacklogRemains = AtomicInteger(Int.MAX_VALUE)
        val allWorkersStarted = CompletableDeferred<Unit>()
        val startedWorkers = AtomicInteger(0)
        val processed = ConcurrentHashMap.newKeySet<Int>()

        SegmentWorkStealingScheduler.runContinuousPool(
            scheduler = scheduler,
            activeThreadsAtomic = activeThreads,
            dispatcher = Dispatchers.Default
        ) { _, claimed ->
            val currentActive = activeThreads.get()
            peakActive.accumulateAndGet(currentActive) { prev, next -> maxOf(prev, next) }

            if (startedWorkers.incrementAndGet() == threadCount) {
                allWorkersStarted.complete(Unit)
            }
            allWorkersStarted.await()

            // While plenty of pending segments remain across partitions, active count must remain saturated at 8
            if (scheduler.pendingCount() >= threadCount * 2) {
                val activeDuringMidDownload = activeThreads.get()
                minActiveWhileBacklogRemains.accumulateAndGet(activeDuringMidDownload) { prev, next ->
                    minOf(prev, next)
                }
            }

            delay(5)
            processed.add(claimed.item)
        }

        assertEquals(totalSegments, processed.size)
        assertEquals("All 8 workers must run concurrently", threadCount, peakActive.get())
        assertEquals(
            "Active workers must stay saturated at 8/8 while pending backlog remains (never dropping to 1/8)",
            threadCount,
            minActiveWhileBacklogRemains.get()
        )
        assertEquals("Active workers must cleanly return to 0 when done", 0, activeThreads.get())
    }
}
