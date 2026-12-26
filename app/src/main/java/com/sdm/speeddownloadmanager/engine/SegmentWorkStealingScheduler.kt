package com.sdm.speeddownloadmanager.engine

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Work item claimed by a worker from either its home contiguous partition or stolen
 * from the incomplete partition with the most remaining unclaimed items.
 */
data class ClaimedWorkItem<T>(
    val partitionIndex: Int,
    val item: T,
    val stolenFromOtherPartition: Boolean
)

/**
 * Lightweight snapshot input for mapping HTTP byte-range chunks into N per-thread progress blocks.
 */
data class HttpChunkProgressInput(
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long,
    val isCompleted: Boolean,
    val isActive: Boolean
)

/**
 * Contiguous-partition work-stealing scheduler for segmented downloads (HLS & MPEG-DASH).
 *
 * - Splits [allItems] into N contiguous zones matching the configured [threadCount] (up to
 *   `allItems.size`), with zero gaps and zero duplicates.
 * - Each persistent worker drains its own partition from the front so all N 1DM+-style blocks
 *   progress in parallel from left to right.
 * - When a worker finishes its own partition early, it automatically steals unclaimed items from
 *   the incomplete partition with the largest remaining backlog, keeping all N threads saturated
 *   until the final tail segments.
 */
class SegmentWorkStealingScheduler<T>(
    allItems: List<T>,
    threadCount: Int,
    isAlreadyCompleted: (T) -> Boolean = { false }
) {
    private class PartitionState<T>(
        val index: Int,
        val range: IntRange,
        val totalCount: Int,
        var completedCount: Int,
        val pending: ArrayDeque<T>,
        var inFlightCount: Int = 0
    )

    private val lock = Any()
    private val partitions: List<PartitionState<T>>
    private val configuredWorkerLimit: Int

    val partitionCount: Int
        get() = partitions.size

    init {
        val safeThreads = threadCount.coerceAtLeast(1)
        configuredWorkerLimit = safeThreads
        val ranges = partitionRanges(allItems.size, safeThreads)
        partitions = ranges.mapIndexed { partitionIdx, range ->
            var completed = 0
            val pendingQueue = ArrayDeque<T>()
            for (idx in range) {
                val item = allItems[idx]
                if (isAlreadyCompleted(item)) {
                    completed++
                } else {
                    pendingQueue.addLast(item)
                }
            }
            PartitionState(
                index = partitionIdx,
                range = range,
                totalCount = range.last - range.first + 1,
                completedCount = completed,
                pending = pendingQueue
            )
        }
    }

    fun pendingCount(): Int = synchronized(lock) {
        partitions.sumOf { it.pending.size }
    }

    fun recommendedWorkerCount(): Int = synchronized(lock) {
        val remaining = partitions.sumOf { it.pending.size }
        if (remaining <= 0) 0 else minOf(configuredWorkerLimit, remaining)
    }

    fun partitionRangesSnapshot(): List<IntRange> = partitions.map { it.range }

    /**
     * Claims the next work item for [workerIndex]:
     * 1. Pulls from the front of the worker's own partition if unclaimed work remains.
     * 2. Otherwise steals from the tail of the incomplete partition with the most unclaimed work.
     * Returns `null` only when no unclaimed items remain in any partition.
     */
    fun claimNext(workerIndex: Int): ClaimedWorkItem<T>? = synchronized(lock) {
        if (workerIndex in partitions.indices) {
            val own = partitions[workerIndex]
            if (own.pending.isNotEmpty()) {
                val item = own.pending.removeFirst()
                own.inFlightCount++
                return@synchronized ClaimedWorkItem(
                    partitionIndex = own.index,
                    item = item,
                    stolenFromOtherPartition = false
                )
            }
        }

        // Work-stealing: pick the incomplete partition with the largest remaining backlog
        var donor: PartitionState<T>? = null
        var maxPending = 0
        for (partition in partitions) {
            val pendingSize = partition.pending.size
            if (pendingSize > maxPending) {
                maxPending = pendingSize
                donor = partition
            }
        }

        if (donor != null) {
            val stolenItem = donor.pending.removeLast()
            donor.inFlightCount++
            return@synchronized ClaimedWorkItem(
                partitionIndex = donor.index,
                item = stolenItem,
                stolenFromOtherPartition = true
            )
        }

        null
    }

    fun markCompleted(partitionIndex: Int) = synchronized(lock) {
        val partition = partitions.getOrNull(partitionIndex) ?: return@synchronized
        partition.inFlightCount = (partition.inFlightCount - 1).coerceAtLeast(0)
        partition.completedCount = (partition.completedCount + 1).coerceAtMost(partition.totalCount)
    }

    fun releaseInFlight(partitionIndex: Int) = synchronized(lock) {
        val partition = partitions.getOrNull(partitionIndex) ?: return@synchronized
        partition.inFlightCount = (partition.inFlightCount - 1).coerceAtLeast(0)
    }

    /**
     * Returns an in-flight item back to its partition queue (for example, after an HTTP 429/503
     * rate-limit response) so it can be cleanly retried after a shared cooldown.
     */
    fun requeue(claimed: ClaimedWorkItem<T>) = synchronized(lock) {
        val partition = partitions.getOrNull(claimed.partitionIndex) ?: return@synchronized
        partition.inFlightCount = (partition.inFlightCount - 1).coerceAtLeast(0)
        if (claimed.stolenFromOtherPartition) {
            partition.pending.addLast(claimed.item)
        } else {
            partition.pending.addFirst(claimed.item)
        }
    }

    /**
     * Replaces every still-queued work item with its updated form, keeping partition order intact.
     *
     * Used by long-running HLS downloads: mid-stream HTTP 401/403 usually means the signed
     * segment URLs in the media playlist have expired, so the coordinator re-resolves the playlist
     * and then rebinds the remaining queued segments to their fresh URLs without restarting the
     * already-completed portion of the download.
     *
     * @return number of queued items that were actually rebound.
     */
    fun rebindPending(transform: (T) -> T): Int = synchronized(lock) {
        var rebound = 0
        for (partition in partitions) {
            if (partition.pending.isEmpty()) continue
            val updated = ArrayDeque<T>(partition.pending.size)
            for (item in partition.pending) {
                val next = transform(item)
                if (next !== item) rebound++
                updated.addLast(next)
            }
            partition.pending.clear()
            partition.pending.addAll(updated)
        }
        rebound
    }

    /**
     * Returns an in-flight item to its partition queue, replacing it with [updated] first.
     *
     * Used when the item itself had to change while the worker held it (e.g. its segment URL was
     * re-signed after a mid-stream HTTP 403), so the retry does not re-issue the rejected URL.
     */
    fun requeueUpdated(claimed: ClaimedWorkItem<T>, updated: T) = synchronized(lock) {
        val partition = partitions.getOrNull(claimed.partitionIndex) ?: return@synchronized
        partition.inFlightCount = (partition.inFlightCount - 1).coerceAtLeast(0)
        if (claimed.stolenFromOtherPartition) {
            partition.pending.addLast(updated)
        } else {
            partition.pending.addFirst(updated)
        }
    }

    fun snapshotThreadBlocks(): List<ThreadBlockProgress> = synchronized(lock) {
        partitions.map { partition ->
            val total = partition.totalCount
            val completed = partition.completedCount.coerceIn(0, total)
            val isCompleted = total == 0 || completed >= total
            val progress = if (total == 0) {
                1f
            } else {
                (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            }
            val isActive = !isCompleted && partition.inFlightCount > 0
            ThreadBlockProgress(
                index = partition.index,
                progress = progress,
                isActive = isActive,
                isCompleted = isCompleted
            )
        }
    }

    companion object {
        /**
         * Splits [totalItems] indices (`0 until totalItems`) into `min(threadCount, totalItems)`
         * contiguous non-empty [IntRange] partitions with zero gaps and zero duplicates.
         */
        fun partitionRanges(totalItems: Int, threadCount: Int): List<IntRange> {
            if (totalItems <= 0) return emptyList()
            val count = threadCount.coerceAtLeast(1).coerceAtMost(totalItems)
            return List(count) { p ->
                val start = (p * totalItems) / count
                val endExclusive = (((p + 1) * totalItems) / count)
                    .coerceAtLeast(start + 1)
                    .coerceAtMost(totalItems)
                start until endExclusive
            }
        }

        /**
         * Runs a continuous persistent worker pool of `recommendedWorkerCount()` coroutines with
         * zero wave/batch barriers. Each worker increments [activeThreadsAtomic] when it starts
         * downloading and holds its active slot continuously across consecutive segments until
         * no unclaimed work remains (decrementing cleanly in `finally`).
         */
        suspend fun <T> runContinuousPool(
            scheduler: SegmentWorkStealingScheduler<T>,
            activeThreadsAtomic: AtomicInteger,
            dispatcher: CoroutineDispatcher = Dispatchers.IO,
            processItem: suspend (workerIndex: Int, claimed: ClaimedWorkItem<T>) -> Unit
        ) = coroutineScope {
            val workerCount = scheduler.recommendedWorkerCount()
            if (workerCount <= 0) return@coroutineScope

            val workers = List(workerCount) { workerIndex ->
                launch(dispatcher) {
                    var markedActive = false
                    try {
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val claimed = scheduler.claimNext(workerIndex) ?: break
                            if (!markedActive) {
                                activeThreadsAtomic.incrementAndGet()
                                markedActive = true
                            }
                            try {
                                processItem(workerIndex, claimed)
                                scheduler.markCompleted(claimed.partitionIndex)
                            } catch (e: Throwable) {
                                scheduler.releaseInFlight(claimed.partitionIndex)
                                throw e
                            }
                        }
                    } finally {
                        if (markedActive) {
                            activeThreadsAtomic.decrementAndGet()
                        }
                    }
                }
            }
            workers.joinAll()
        }

        /**
         * Maps HTTP byte-range chunks into exactly `N` 1DM+-style [ThreadBlockProgress] entries
         * matching the configured thread count (1-to-1 when `chunks.size == N`, or contiguous
         * byte-range projection if dynamic work-stealing split chunks).
         */
        fun computeHttpThreadBlocks(
            chunks: List<HttpChunkProgressInput>,
            totalBytes: Long,
            targetThreads: Int,
            supportsRange: Boolean
        ): List<ThreadBlockProgress> {
            if (chunks.isEmpty()) return emptyList()
            val sorted = chunks.sortedBy { it.startByte }
            val blockCount = if (!supportsRange || totalBytes <= 0L) {
                1
            } else {
                targetThreads.coerceAtLeast(1)
            }

            if (blockCount == 1) {
                val downloaded = sorted.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
                val allCompleted = sorted.all { it.isCompleted }
                val anyActive = sorted.any { !it.isCompleted && it.isActive }
                val progress = when {
                    allCompleted -> 1f
                    totalBytes > 0L -> (downloaded.toDouble() / totalBytes.toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                    else -> 0f
                }
                return listOf(
                    ThreadBlockProgress(
                        index = 0,
                        progress = progress,
                        isActive = !allCompleted && anyActive,
                        isCompleted = allCompleted || progress >= 0.999f
                    )
                )
            }

            if (sorted.size == blockCount) {
                return sorted.mapIndexed { idx, chunk ->
                    val chunkTotal = if (chunk.endByte >= chunk.startByte) {
                        chunk.endByte - chunk.startByte + 1L
                    } else {
                        totalBytes
                    }
                    val progress = when {
                        chunk.isCompleted -> 1f
                        chunkTotal > 0L -> (chunk.downloadedBytes.toDouble() / chunkTotal.toDouble())
                            .toFloat()
                            .coerceIn(0f, 1f)
                        else -> 0f
                    }
                    val completed = chunk.isCompleted || progress >= 0.999f
                    ThreadBlockProgress(
                        index = idx,
                        progress = progress,
                        isActive = !completed && chunk.isActive,
                        isCompleted = completed
                    )
                }
            }

            // Dynamic work-stealing split chunks beyond blockCount: project byte coverage cleanly onto N zones
            return List(blockCount) { blockIdx ->
                val zoneStart = (blockIdx.toLong() * totalBytes) / blockCount.toLong()
                val zoneEndExclusive = (((blockIdx + 1).toLong() * totalBytes) / blockCount.toLong())
                    .coerceAtLeast(zoneStart + 1L)
                    .coerceAtMost(totalBytes)
                val zoneSize = (zoneEndExclusive - zoneStart).coerceAtLeast(1L)

                var zoneDownloaded = 0L
                var zoneActive = false
                for (chunk in sorted) {
                    val chunkStart = chunk.startByte
                    val chunkEndExclusive = if (chunk.endByte >= chunk.startByte) {
                        chunk.endByte + 1L
                    } else {
                        totalBytes
                    }
                    if (chunkEndExclusive <= zoneStart || chunkStart >= zoneEndExclusive) continue

                    val chunkDownloadedEnd = if (chunk.isCompleted) {
                        chunkEndExclusive
                    } else {
                        (chunkStart + chunk.downloadedBytes.coerceAtLeast(0L))
                            .coerceAtMost(chunkEndExclusive)
                    }
                    val overlapStart = maxOf(chunkStart, zoneStart)
                    val overlapEnd = minOf(chunkDownloadedEnd, zoneEndExclusive)
                    if (overlapEnd > overlapStart) {
                        zoneDownloaded += (overlapEnd - overlapStart)
                    }
                    if (!chunk.isCompleted && chunk.isActive) {
                        zoneActive = true
                    }
                }

                val progress = (zoneDownloaded.toDouble() / zoneSize.toDouble())
                    .toFloat()
                    .coerceIn(0f, 1f)
                val completed = zoneDownloaded >= zoneSize || progress >= 0.999f
                ThreadBlockProgress(
                    index = blockIdx,
                    progress = progress,
                    isActive = !completed && zoneActive,
                    isCompleted = completed
                )
            }
        }
    }
}
