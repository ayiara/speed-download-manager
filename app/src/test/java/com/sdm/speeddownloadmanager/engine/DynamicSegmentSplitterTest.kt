package com.sdm.speeddownloadmanager.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DynamicSegmentSplitterTest {

    @Test
    fun `selectBestDonorAndReserveSplit picks segment with largest remaining tail`() {
        val small = ManagedSegmentState(
            chunkId = 1L,
            chunkIndex = 0,
            startByte = 0L,
            initialEndByte = 5L * 1024L * 1024L - 1L, // 5 MB remaining
            initialDownloadedBytes = 0L,
            initialCompleted = false
        )
        val largest = ManagedSegmentState(
            chunkId = 2L,
            chunkIndex = 1,
            startByte = 5L * 1024L * 1024L,
            initialEndByte = 17L * 1024L * 1024L - 1L, // 12 MB total, 2 MB done -> 10 MB remaining
            initialDownloadedBytes = 2L * 1024L * 1024L,
            initialCompleted = false
        )
        val completed = ManagedSegmentState(
            chunkId = 3L,
            chunkIndex = 2,
            startByte = 17L * 1024L * 1024L,
            initialEndByte = 37L * 1024L * 1024L - 1L,
            initialDownloadedBytes = 20L * 1024L * 1024L,
            initialCompleted = true
        )

        val result = DynamicSegmentSplitter.selectBestDonorAndReserveSplit(
            candidates = listOf(small, largest, completed),
            inFlightChunkIds = setOf(1L, 2L),
            supportsRange = true,
            activeWorkerCount = 2,
            maxWorkers = 4,
            totalChunksCount = 3,
            maxTotalChunks = 64,
            minSplitBytes = 2L * 1024L * 1024L
        )

        assertNotNull(result)
        val (donor, split) = result!!
        assertEquals(2L, donor.chunkId)
        assertEquals(7L * 1024L * 1024L, split.donorNewEnd - (5L * 1024L * 1024L - 1L))
        // Donor remaining before split = 10 MB at [7MB..17MB-1]. Mid = 12MB-1, stolen = [12MB..17MB-1]
        assertEquals(12L * 1024L * 1024L - 1L, split.donorNewEnd)
        assertEquals(12L * 1024L * 1024L, split.stolenStart)
        assertEquals(17L * 1024L * 1024L - 1L, split.stolenEnd)
        assertEquals(5L * 1024L * 1024L, split.stolenLength)
        assertEquals(split.donorNewEnd, donor.dynamicEndByte.get())
    }

    @Test
    fun `never splits when remaining bytes are below 2x minSplitBytes or Range unsupported`() {
        val minSplit = 2L * 1024L * 1024L // 2 MB -> threshold = 4 MB
        val justBelowThreshold = ManagedSegmentState(
            chunkId = 10L,
            chunkIndex = 0,
            startByte = 0L,
            initialEndByte = (2L * minSplit) - 2L, // 4 MB - 1 byte remaining
            initialDownloadedBytes = 0L,
            initialCompleted = false
        )

        val deniedSmall = DynamicSegmentSplitter.selectBestDonorAndReserveSplit(
            candidates = listOf(justBelowThreshold),
            inFlightChunkIds = setOf(10L),
            supportsRange = true,
            activeWorkerCount = 2,
            maxWorkers = 4,
            totalChunksCount = 1,
            maxTotalChunks = 64,
            minSplitBytes = minSplit
        )
        assertNull(deniedSmall)

        val largeChunk = ManagedSegmentState(
            chunkId = 11L,
            chunkIndex = 1,
            startByte = 0L,
            initialEndByte = 16L * 1024L * 1024L - 1L,
            initialDownloadedBytes = 0L,
            initialCompleted = false
        )
        val deniedNoRange = DynamicSegmentSplitter.selectBestDonorAndReserveSplit(
            candidates = listOf(largeChunk),
            inFlightChunkIds = setOf(11L),
            supportsRange = false,
            activeWorkerCount = 2,
            maxWorkers = 4,
            totalChunksCount = 1,
            maxTotalChunks = 64,
            minSplitBytes = minSplit
        )
        assertNull(deniedNoRange)

        val deniedMaxChunks = DynamicSegmentSplitter.selectBestDonorAndReserveSplit(
            candidates = listOf(largeChunk),
            inFlightChunkIds = setOf(11L),
            supportsRange = true,
            activeWorkerCount = 2,
            maxWorkers = 4,
            totalChunksCount = 64,
            maxTotalChunks = 64,
            minSplitBytes = minSplit
        )
        assertNull(deniedMaxChunks)
    }

    @Test
    fun `rollbackSplit restores original donor endByte cleanly`() {
        val donor = ManagedSegmentState(
            chunkId = 1L,
            chunkIndex = 0,
            startByte = 0L,
            initialEndByte = 999_999L,
            initialDownloadedBytes = 0L,
            initialCompleted = false
        )
        val split = donor.tryShrinkForSplit(minSplitBytes = 100_000L)
        assertNotNull(split)
        assertEquals(499_999L, donor.dynamicEndByte.get())

        donor.rollbackSplit(split!!)
        assertEquals(999_999L, donor.dynamicEndByte.get())
    }

    @Test
    fun `concurrent writes and repeated dynamic splits produce zero overlap zero gap and exact byte integrity across pause and resume`() = runBlocking {
        val totalSize = 512 * 1024 // 512 KB deterministic payload
        val sourcePayload = ByteArray(totalSize) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
        val outputFile = ByteArray(totalSize)
        val writeCounts = IntArray(totalSize) // Every byte MUST be written EXACTLY ONCE!

        val minSplitBytes = 32 * 1024L // 32 KB per half -> splits any chunk >= 64 KB
        val chunks = CopyOnWriteArrayList<ManagedSegmentState>()
        val inFlight = java.util.Collections.synchronizedSet(HashSet<Long>())
        val nextId = AtomicInteger(1)

        // Start with 1 large segment covering the entire payload; 4 concurrent workers steal from it
        val initial = ManagedSegmentState(
            chunkId = nextId.getAndIncrement().toLong(),
            chunkIndex = 0,
            startByte = 0L,
            initialEndByte = totalSize - 1L,
            initialDownloadedBytes = 0L,
            initialCompleted = false
        )
        chunks.add(initial)
        inFlight.add(initial.chunkId)

        val splitCount = AtomicInteger(0)
        val writeLock = Any()

        // Phase 1: run until half the file is written, performing dynamic splits concurrently, then simulate PAUSE
        val pauseTargetBytes = totalSize / 2
        val totalWrittenPhase1 = AtomicInteger(0)

        fun claimNextSegment(workerIdx: Int): ManagedSegmentState? {
            synchronized(chunks) {
                val idleUnclaimed = chunks.firstOrNull { !it.isCompleted.get() && it.chunkId !in inFlight }
                if (idleUnclaimed != null) {
                    inFlight.add(idleUnclaimed.chunkId)
                    return idleUnclaimed
                }
                val stolen = DynamicSegmentSplitter.selectBestDonorAndReserveSplit(
                    candidates = chunks,
                    inFlightChunkIds = inFlight,
                    supportsRange = true,
                    activeWorkerCount = 4,
                    maxWorkers = 4,
                    totalChunksCount = chunks.size,
                    maxTotalChunks = 64,
                    minSplitBytes = minSplitBytes
                ) ?: return null
                val (_, res) = stolen
                val newChunk = ManagedSegmentState(
                    chunkId = nextId.getAndIncrement().toLong(),
                    chunkIndex = chunks.size,
                    startByte = res.stolenStart,
                    initialEndByte = res.stolenEnd,
                    initialDownloadedBytes = 0L,
                    initialCompleted = false
                )
                chunks.add(newChunk)
                inFlight.add(newChunk.chunkId)
                splitCount.incrementAndGet()
                return newChunk
            }
        }

        // Launch 4 concurrent workers writing 4 KB blocks until pause threshold
        val phase1Jobs = List(4) { workerIdx ->
            async(Dispatchers.Default) {
                var current: ManagedSegmentState? = if (workerIdx == 0) initial else null
                while (totalWrittenPhase1.get() < pauseTargetBytes) {
                    val seg = current ?: claimNextSegment(workerIdx) ?: break
                    val reservation = seg.reserveWrite(4096)
                    if (reservation.bytesAllowed > 0) {
                        val start = reservation.writeOffset.toInt()
                        val len = reservation.bytesAllowed
                        System.arraycopy(sourcePayload, start, outputFile, start, len)
                        synchronized(writeLock) {
                            for (i in start until start + len) {
                                writeCounts[i]++
                            }
                        }
                        seg.commitWrite(len)
                        totalWrittenPhase1.addAndGet(len)
                    }
                    if (reservation.reachedDynamicEnd) {
                        seg.markCompleted(seg.currentTotalBytes())
                        synchronized(chunks) { inFlight.remove(seg.chunkId) }
                        current = null
                    } else {
                        current = seg
                    }
                }
                if (current != null && !current.isCompleted.get()) {
                    synchronized(chunks) { inFlight.remove(current.chunkId) }
                }
            }
        }
        phase1Jobs.awaitAll()

        assertTrue("Expected at least one dynamic split during concurrent phase", splitCount.get() >= 1)

        // Simulate PAUSE -> RESUME by reconstructing fresh ManagedSegmentState instances from persisted bounds
        val resumedChunks = CopyOnWriteArrayList(
            chunks.map { persisted ->
                ManagedSegmentState(
                    chunkId = persisted.chunkId,
                    chunkIndex = persisted.chunkIndex,
                    startByte = persisted.startByte,
                    initialEndByte = persisted.dynamicEndByte.get(),
                    initialDownloadedBytes = persisted.downloadedBytes.get(),
                    initialCompleted = persisted.isCompleted.get()
                )
            }
        )

        // Verify persisted chunk boundaries cover [0 .. totalSize - 1] with ZERO gaps and ZERO overlaps
        val sortedRanges = resumedChunks.sortedBy { it.startByte }
        var expectedNextStart = 0L
        for (chunk in sortedRanges) {
            assertEquals("Gap or overlap detected across persisted split chunks", expectedNextStart, chunk.startByte)
            assertTrue(chunk.dynamicEndByte.get() >= chunk.startByte)
            expectedNextStart = chunk.dynamicEndByte.get() + 1L
        }
        assertEquals(totalSize.toLong(), expectedNextStart)

        // Phase 2: Resume remaining incomplete segments to 100% completion
        val phase2InFlight = java.util.Collections.synchronizedSet(HashSet<Long>())
        val phase2Jobs = List(4) {
            async(Dispatchers.Default) {
                while (true) {
                    val seg = synchronized(resumedChunks) {
                        val next = resumedChunks.firstOrNull { !it.isCompleted.get() && it.chunkId !in phase2InFlight }
                        if (next != null) {
                            phase2InFlight.add(next.chunkId)
                        }
                        next
                    } ?: break

                    while (true) {
                        val reservation = seg.reserveWrite(4096)
                        if (reservation.bytesAllowed > 0) {
                            val start = reservation.writeOffset.toInt()
                            val len = reservation.bytesAllowed
                            System.arraycopy(sourcePayload, start, outputFile, start, len)
                            synchronized(writeLock) {
                                for (i in start until start + len) {
                                    writeCounts[i]++
                                }
                            }
                            seg.commitWrite(len)
                        }
                        if (reservation.reachedDynamicEnd) {
                            seg.markCompleted(seg.currentTotalBytes())
                            synchronized(resumedChunks) { phase2InFlight.remove(seg.chunkId) }
                            break
                        }
                    }
                }
            }
        }
        phase2Jobs.awaitAll()

        // Every single byte must be written EXACTLY once and match sourcePayload bit-for-bit
        for (i in 0 until totalSize) {
            assertEquals("Byte $i write count mismatch (overlap or gap)", 1, writeCounts[i])
        }
        assertArrayEquals(sourcePayload, outputFile)
    }
}
