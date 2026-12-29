package com.sdm.speeddownloadmanager.engine

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Result of atomically claiming a write window from [ManagedSegmentState] before issuing
 * positional disk I/O (`pwrite` / `FileChannel.write`).
 */
internal data class WriteReservation(
    val writeOffset: Long,
    val bytesAllowed: Int,
    val reachedDynamicEnd: Boolean
)

/**
 * Result of atomically bisecting a slow in-flight donor segment so an idle worker can steal
 * the second half (`[stolenStart .. stolenEnd]`) without overlapping any in-flight write.
 */
internal data class SplitReservation(
    val donorChunkId: Long,
    val donorChunkIndex: Int,
    val donorOldEnd: Long,
    val donorNewEnd: Long,
    val donorDownloadedAtSplit: Long,
    val stolenStart: Long,
    val stolenEnd: Long
) {
    val stolenLength: Long
        get() = (stolenEnd - stolenStart + 1L).coerceAtLeast(0L)
}

/**
 * Thread-safe runtime state for a single HTTP byte-range segment (`[startByte .. dynamicEndByte]`).
 *
 * ## Zero-Overlap / Zero-Gap Invariant
 * Every write claim ([reserveWrite]) and every work-stealing bisection ([tryShrinkForSplit])
 * synchronizes briefly on [boundLock] (pure in-memory arithmetic; never held across network or
 * disk I/O). Because [tryShrinkForSplit] computes `currentPos = startByte + reservedDownloadedBytes`
 * using the high-water mark of bytes *already claimed for writing*, an in-flight disk write on the
 * donor worker can **never** cross into the stolen range `[mid + 1 .. oldEnd]`, and subsequent
 * writes on the donor are immediately clamped to `dynamicEndByte = mid`.
 */
internal class ManagedSegmentState(
    val chunkId: Long,
    val chunkIndex: Int,
    val startByte: Long,
    initialEndByte: Long,
    initialDownloadedBytes: Long,
    initialCompleted: Boolean
) {
    private val boundLock = Any()

    @Volatile
    private var reservedDownloadedBytes: Long = initialDownloadedBytes.coerceAtLeast(0L)

    val dynamicEndByte = AtomicLong(initialEndByte)
    val downloadedBytes = AtomicLong(initialDownloadedBytes.coerceAtLeast(0L))
    val isCompleted = AtomicBoolean(initialCompleted)
    val isActive = AtomicBoolean(false)

    fun currentTotalBytes(): Long {
        val end = dynamicEndByte.get()
        return if (end >= startByte) (end - startByte + 1L) else -1L
    }

    fun remainingBytes(): Long {
        val total = currentTotalBytes()
        return if (total > 0L) (total - downloadedBytes.get()).coerceAtLeast(0L) else 0L
    }

    fun reservedRemainingBytes(): Long = synchronized(boundLock) {
        val end = dynamicEndByte.get()
        if (end < startByte || isCompleted.get()) return@synchronized 0L
        val total = end - startByte + 1L
        (total - reservedDownloadedBytes).coerceAtLeast(0L)
    }

    /**
     * Atomically reserves up to [requestedBytes] within `[startByte .. dynamicEndByte]`.
     * Returns `bytesAllowed == 0` when the segment has already reached its (possibly shortened)
     * dynamic upper bound.
     */
    fun reserveWrite(requestedBytes: Int): WriteReservation = synchronized(boundLock) {
        if (requestedBytes <= 0) {
            val end = dynamicEndByte.get()
            val total = if (end >= startByte) (end - startByte + 1L) else -1L
            return@synchronized WriteReservation(
                writeOffset = startByte + reservedDownloadedBytes,
                bytesAllowed = 0,
                reachedDynamicEnd = total > 0L && reservedDownloadedBytes >= total
            )
        }

        val end = dynamicEndByte.get()
        val offset = startByte + reservedDownloadedBytes
        if (end >= startByte) {
            val total = end - startByte + 1L
            val remaining = total - reservedDownloadedBytes
            if (remaining <= 0L) {
                return@synchronized WriteReservation(
                    writeOffset = offset,
                    bytesAllowed = 0,
                    reachedDynamicEnd = true
                )
            }
            val allowed = minOf(requestedBytes.toLong(), remaining).toInt()
            reservedDownloadedBytes += allowed
            val reachedEnd = reservedDownloadedBytes >= total
            WriteReservation(
                writeOffset = offset,
                bytesAllowed = allowed,
                reachedDynamicEnd = reachedEnd
            )
        } else {
            // Unknown total length (single-stream non-Range download)
            reservedDownloadedBytes += requestedBytes
            WriteReservation(
                writeOffset = offset,
                bytesAllowed = requestedBytes,
                reachedDynamicEnd = false
            )
        }
    }

    /**
     * Commits a previously reserved write after durable `writer.writeAt` succeeds.
     */
    fun commitWrite(bytesWritten: Int): Long {
        if (bytesWritten <= 0) return downloadedBytes.get()
        return downloadedBytes.addAndGet(bytesWritten.toLong())
    }

    /**
     * Rolls back an uncommitted reservation if `writer.writeAt` threw an `IOException`.
     */
    fun rollbackWriteReservation(bytesReserved: Int) {
        if (bytesReserved <= 0) return
        synchronized(boundLock) {
            reservedDownloadedBytes = (reservedDownloadedBytes - bytesReserved)
                .coerceAtLeast(downloadedBytes.get())
        }
    }

    /**
     * Resets both reserved and committed progress to 0 (used on single-stream HTTP 200 restarts).
     */
    fun resetProgressToZero() {
        synchronized(boundLock) {
            reservedDownloadedBytes = 0L
            downloadedBytes.set(0L)
        }
    }

    /**
     * Synchronizes both counters when marking a segment completed.
     */
    fun markCompleted(finalBytes: Long) {
        synchronized(boundLock) {
            val clamped = finalBytes.coerceAtLeast(0L)
            reservedDownloadedBytes = clamped
            downloadedBytes.set(clamped)
            isCompleted.set(true)
        }
    }

    /**
     * Atomically bisects this segment's unreserved remaining tail when
     * `remaining >= 2 * minSplitBytes`, shrinking [dynamicEndByte] to `mid` so the stolen half
     * `[mid + 1 .. oldEnd]` is strictly disjoint from all past and in-flight writes.
     */
    fun tryShrinkForSplit(minSplitBytes: Long): SplitReservation? = synchronized(boundLock) {
        if (minSplitBytes <= 0L || isCompleted.get()) return@synchronized null
        val oldEnd = dynamicEndByte.get()
        if (oldEnd < startByte) return@synchronized null

        val currentPos = startByte + reservedDownloadedBytes
        val remaining = oldEnd - currentPos + 1L
        if (remaining < 2L * minSplitBytes) return@synchronized null

        val mid = currentPos + (remaining / 2L) - 1L
        val stolenStart = mid + 1L
        if (mid < currentPos || stolenStart > oldEnd) return@synchronized null

        val donorRemainingAfter = mid - currentPos + 1L
        val stolenLength = oldEnd - stolenStart + 1L
        if (donorRemainingAfter < minSplitBytes || stolenLength < minSplitBytes) {
            return@synchronized null
        }

        dynamicEndByte.set(mid)
        SplitReservation(
            donorChunkId = chunkId,
            donorChunkIndex = chunkIndex,
            donorOldEnd = oldEnd,
            donorNewEnd = mid,
            donorDownloadedAtSplit = downloadedBytes.get(),
            stolenStart = stolenStart,
            stolenEnd = oldEnd
        )
    }

    /**
     * Restores [dynamicEndByte] if persisting the split transaction to Room fails.
     */
    fun rollbackSplit(reservation: SplitReservation) {
        synchronized(boundLock) {
            dynamicEndByte.compareAndSet(reservation.donorNewEnd, reservation.donorOldEnd)
        }
    }
}

/**
 * Coordinates IDM-style dynamic segment splitting (work-stealing) across active HTTP workers:
 * selects the in-flight segment with the largest unreserved tail (`>= 2 * minSplitBytes`),
 * enforces range & concurrency limits, and atomically reserves a disjoint upper half.
 */
internal object DynamicSegmentSplitter {

    /**
     * Minimum size for EACH half after a split (2 MB), meaning a donor must have at least
     * `2 * 2 MB = 4 MB` remaining before a split occurs so tiny tails never waste HTTP handshakes.
     */
    const val DEFAULT_MIN_DYNAMIC_SPLIT_BYTES = 2L * 1024L * 1024L

    fun selectBestDonorAndReserveSplit(
        candidates: Collection<ManagedSegmentState>,
        inFlightChunkIds: Set<Long>,
        supportsRange: Boolean,
        activeWorkerCount: Int,
        maxWorkers: Int,
        totalChunksCount: Int,
        maxTotalChunks: Int,
        minSplitBytes: Long = DEFAULT_MIN_DYNAMIC_SPLIT_BYTES
    ): Pair<ManagedSegmentState, SplitReservation>? {
        if (!supportsRange) return null
        if (minSplitBytes <= 0L) return null
        if (maxWorkers <= 1 || activeWorkerCount > maxWorkers) return null
        if (totalChunksCount >= maxTotalChunks) return null

        val minRemainingToSplit = 2L * minSplitBytes
        var bestDonor: ManagedSegmentState? = null
        var bestRemaining = 0L

        for (candidate in candidates) {
            if (candidate.chunkId !in inFlightChunkIds) continue
            if (candidate.isCompleted.get()) continue
            val rem = candidate.reservedRemainingBytes()
            if (rem >= minRemainingToSplit && rem > bestRemaining) {
                bestRemaining = rem
                bestDonor = candidate
            }
        }

        val donor = bestDonor ?: return null
        val reservation = donor.tryShrinkForSplit(minSplitBytes) ?: return null
        return donor to reservation
    }
}
