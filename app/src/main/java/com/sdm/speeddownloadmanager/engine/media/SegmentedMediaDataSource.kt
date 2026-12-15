package com.sdm.speeddownloadmanager.engine.media

import android.media.MediaDataSource
import androidx.annotation.VisibleForTesting
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.Arrays

/**
 * Zero-concatenation [MediaDataSource] that presents an ordered sequence of downloaded HLS or
 * MPEG-DASH segment files (plus an optional `#EXT-X-MAP` / DASH initialization segment at index 0)
 * as a single virtually contiguous byte stream to Android [android.media.MediaExtractor].
 *
 * - Pre-computes cumulative byte offsets in `init` while safely skipping missing or 0-byte files.
 * - Locates the target segment for any byte offset in `O(log N)` via binary search.
 * - Seamlessly reads across multiple segment boundaries within a single [readAt] call.
 * - Maintains a 256 KB in-memory read-ahead window (cleared on [close]) so tiny 188-byte MPEG-TS
 *   reads and small backward seeks hit RAM via `System.arraycopy` instead of JNI/kernel `FileChannel`
 *   syscalls.
 * - Prevents `EMFILE` (Too Many Open Files) on 1,500+ segment streams by keeping at most
 *   [maxOpenChannels] (default 2) [FileChannel] handles open in a tiny LRU slots array, always
 *   closing the evicted channel before opening a new one.
 * - Thread-safe (`@Synchronized`) for concurrent native `MediaExtractor` reader threads.
 */
class SegmentedMediaDataSource(
    segments: List<File>,
    initSegment: File? = null,
    stripLeadingId3v2: Boolean = false,
    maxOpenChannels: Int = DEFAULT_MAX_OPEN_CHANNELS
) : MediaDataSource() {

    constructor(segments: List<File>) : this(
        segments = segments,
        initSegment = null,
        stripLeadingId3v2 = false,
        maxOpenChannels = DEFAULT_MAX_OPEN_CHANNELS
    )

    private val channelSlotLimit: Int = maxOpenChannels.coerceIn(1, MAX_ALLOWED_OPEN_CHANNELS)
    private val activeFiles: Array<File>
    private val segmentPayloadOffsets: LongArray
    private val cumulativeOffsets: LongArray
    private val totalSizeBytes: Long

    private val openSegmentIndices = IntArray(channelSlotLimit) { -1 }
    private val openChannels = arrayOfNulls<FileChannel>(channelSlotLimit)
    private var readAheadBuffer: ByteArray? = null
    private var windowStart: Long = 0L
    private var windowLength: Int = 0
    private var underlyingChannelReadCalls: Long = 0L
    private var closed: Boolean = false

    init {
        val capacityHint = segments.size + (if (initSegment != null) 1 else 0)
        val acceptedFiles = ArrayList<File>(capacityHint.coerceAtLeast(1))
        val acceptedStartOffsets = LongArray(capacityHint.coerceAtLeast(1))
        val acceptedLengths = LongArray(capacityHint.coerceAtLeast(1))
        var count = 0

        if (initSegment != null && initSegment.exists() && initSegment.isFile) {
            val initLen = initSegment.length()
            if (initLen > 0L) {
                acceptedFiles.add(initSegment)
                acceptedStartOffsets[count] = 0L
                acceptedLengths[count] = initLen
                count++
            }
        }

        val skipDuplicateFirstInit = initSegment != null &&
            count == 1 &&
            segments.firstOrNull()?.absolutePath == initSegment.absolutePath

        for (i in segments.indices) {
            if (i == 0 && skipDuplicateFirstInit) continue
            val seg = segments[i]
            if (!seg.exists() || !seg.isFile) continue
            val rawLen = seg.length()
            if (rawLen <= 0L) continue

            val payloadStart = if (stripLeadingId3v2) {
                computeLeadingId3v2FileOffset(seg, rawLen)
            } else {
                0L
            }
            val effectiveLen = rawLen - payloadStart
            if (effectiveLen <= 0L) continue

            acceptedFiles.add(seg)
            acceptedStartOffsets[count] = payloadStart
            acceptedLengths[count] = effectiveLen
            count++
        }

        activeFiles = acceptedFiles.toTypedArray()
        segmentPayloadOffsets = acceptedStartOffsets.copyOf(count)
        cumulativeOffsets = LongArray(count + 1)
        var runningOffset = 0L
        for (i in 0 until count) {
            cumulativeOffsets[i] = runningOffset
            runningOffset += acceptedLengths[i]
        }
        cumulativeOffsets[count] = runningOffset
        totalSizeBytes = runningOffset
    }

    @get:VisibleForTesting
    internal val segmentCount: Int
        get() = activeFiles.size

    @get:VisibleForTesting
    internal val openChannelCount: Int
        @Synchronized get() = openChannels.count { it != null && it.isOpen }

    @get:VisibleForTesting
    internal val isReadAheadBufferAllocated: Boolean
        @Synchronized get() = readAheadBuffer != null

    @get:VisibleForTesting
    internal val underlyingReadCallCount: Long
        @Synchronized get() = underlyingChannelReadCalls

    @Synchronized
    override fun getSize(): Long = totalSizeBytes

    @Synchronized
    @Throws(IOException::class)
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed) {
            throw IOException("SegmentedMediaDataSource is already closed")
        }
        if (offset < 0 || size < 0 || offset > buffer.size - size) {
            throw IndexOutOfBoundsException(
                "Invalid buffer slice: offset=$offset, size=$size, buffer.size=${buffer.size}"
            )
        }
        if (position < 0L || position >= totalSizeBytes || activeFiles.isEmpty()) {
            return -1
        }
        if (size == 0) {
            return 0
        }

        val effectiveSize = minOf(size.toLong(), totalSizeBytes - position).toInt()
        var currentPos = position
        var totalRead = 0

        while (totalRead < effectiveSize) {
            val windowBuf = readAheadBuffer
            if (windowBuf != null && windowLength > 0 && currentPos >= windowStart) {
                val offsetInWindowLong = currentPos - windowStart
                if (offsetInWindowLong < windowLength) {
                    val offsetInWindow = offsetInWindowLong.toInt()
                    val availableInWindow = windowLength - offsetInWindow
                    val toCopy = minOf(effectiveSize - totalRead, availableInWindow)
                    System.arraycopy(windowBuf, offsetInWindow, buffer, offset + totalRead, toCopy)
                    totalRead += toCopy
                    currentPos += toCopy
                    continue
                }
            }

            val remaining = effectiveSize - totalRead
            if (remaining >= READ_AHEAD_WINDOW_BYTES) {
                val directRead = readUncachedLocked(currentPos, buffer, offset + totalRead, remaining)
                if (directRead <= 0) break
                totalRead += directRead
                currentPos += directRead
            } else {
                if (!refillWindowLocked(currentPos)) break
            }
        }

        return if (totalRead == 0) -1 else totalRead
    }

    @Throws(IOException::class)
    private fun refillWindowLocked(targetPos: Long): Boolean {
        val buf = readAheadBuffer ?: ByteArray(READ_AHEAD_WINDOW_BYTES).also { readAheadBuffer = it }
        val fillStart = when {
            totalSizeBytes <= READ_AHEAD_WINDOW_BYTES.toLong() -> 0L
            targetPos + READ_AHEAD_WINDOW_BYTES.toLong() > totalSizeBytes ->
                totalSizeBytes - READ_AHEAD_WINDOW_BYTES.toLong()
            windowLength > 0 && targetPos < windowStart ->
                (targetPos - BACKWARD_SEEK_MARGIN_BYTES.toLong()).coerceAtLeast(0L)
            else -> targetPos
        }
        val toFill = minOf(READ_AHEAD_WINDOW_BYTES.toLong(), totalSizeBytes - fillStart).toInt()
        val filled = readUncachedLocked(fillStart, buf, 0, toFill)
        if (filled <= 0) {
            windowStart = 0L
            windowLength = 0
            return false
        }
        windowStart = fillStart
        windowLength = filled
        return targetPos >= windowStart && targetPos < windowStart + windowLength
    }

    @Throws(IOException::class)
    private fun readUncachedLocked(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        size: Int
    ): Int {
        var segIdx = findSegmentIndex(position)
        var currentLogicalPos = position
        var totalRead = 0

        while (totalRead < size && currentLogicalPos < totalSizeBytes && segIdx < activeFiles.size) {
            val segLogicalStart = cumulativeOffsets[segIdx]
            val segLogicalEnd = cumulativeOffsets[segIdx + 1]
            val localOffsetInSeg = currentLogicalPos - segLogicalStart
            val availableInSeg = segLogicalEnd - currentLogicalPos
            val wantedFromSeg = minOf((size - totalRead).toLong(), availableInSeg).toInt()

            val channel = getOrOpenChannelLocked(segIdx)
            val physicalOffset = segmentPayloadOffsets[segIdx] + localOffsetInSeg
            val dst = ByteBuffer.wrap(buffer, offset + totalRead, wantedFromSeg)

            var readFromSeg = 0
            while (readFromSeg < wantedFromSeg) {
                underlyingChannelReadCalls++
                val n = channel.read(dst, physicalOffset + readFromSeg)
                if (n <= 0) break
                readFromSeg += n
            }

            if (readFromSeg <= 0) {
                break
            }

            totalRead += readFromSeg
            currentLogicalPos += readFromSeg

            if (readFromSeg < wantedFromSeg) {
                // Underlying file ended earlier than pre-computed length
                break
            }
            if (currentLogicalPos >= segLogicalEnd) {
                segIdx++
            }
        }

        return totalRead
    }

    @Synchronized
    override fun close() {
        closed = true
        readAheadBuffer = null
        windowStart = 0L
        windowLength = 0
        for (i in openChannels.indices) {
            val ch = openChannels[i]
            openChannels[i] = null
            openSegmentIndices[i] = -1
            if (ch != null) {
                runCatching { ch.close() }
            }
        }
    }

    /**
     * Locates the segment index `i` such that `cumulativeOffsets[i] <= position < cumulativeOffsets[i + 1]`
     * in `O(log N)` time.
     */
    private fun findSegmentIndex(position: Long): Int {
        val rawIdx = Arrays.binarySearch(cumulativeOffsets, 0, activeFiles.size, position)
        return if (rawIdx >= 0) rawIdx else (-rawIdx - 2)
    }

    /**
     * Returns an open read-only [FileChannel] for [segmentIndex] using a tiny MRU-ordered slot
     * array. If all slots are occupied, closes the oldest channel BEFORE opening the new one so
     * open file descriptors never spike across thousands of segments.
     */
    @Throws(IOException::class)
    private fun getOrOpenChannelLocked(segmentIndex: Int): FileChannel {
        // Fast hit on MRU slot 0
        val firstCh = openChannels[0]
        if (openSegmentIndices[0] == segmentIndex && firstCh != null && firstCh.isOpen) {
            return firstCh
        }

        // Check secondary LRU slot(s) and promote to MRU slot 0
        for (slot in 1 until channelSlotLimit) {
            val ch = openChannels[slot]
            if (openSegmentIndices[slot] == segmentIndex && ch != null && ch.isOpen) {
                for (k in slot downTo 1) {
                    openChannels[k] = openChannels[k - 1]
                    openSegmentIndices[k] = openSegmentIndices[k - 1]
                }
                openChannels[0] = ch
                openSegmentIndices[0] = segmentIndex
                return ch
            }
        }

        // Evict & close the LRU slot BEFORE opening a new FileChannel to prevent EMFILE
        val lastSlot = channelSlotLimit - 1
        val evicted = openChannels[lastSlot]
        openChannels[lastSlot] = null
        openSegmentIndices[lastSlot] = -1
        if (evicted != null) {
            runCatching { evicted.close() }
        }

        val opened = FileChannel.open(activeFiles[segmentIndex].toPath(), StandardOpenOption.READ)
        for (k in lastSlot downTo 1) {
            openChannels[k] = openChannels[k - 1]
            openSegmentIndices[k] = openSegmentIndices[k - 1]
        }
        openChannels[0] = opened
        openSegmentIndices[0] = segmentIndex
        return opened
    }

    companion object {
        private const val DEFAULT_MAX_OPEN_CHANNELS = 2
        private const val MAX_ALLOWED_OPEN_CHANNELS = 2
        internal const val READ_AHEAD_WINDOW_BYTES = 256 * 1024
        private const val BACKWARD_SEEK_MARGIN_BYTES = 16 * 1024

        /**
         * Computes the byte offset past any consecutive leading ID3v2 tags (such as RFC 8216 HLS
         * `com.apple.streaming.transportStreamTimestamp` PRIV tags on raw `.aac` ADTS segments)
         * by reading only the 10-byte ID3v2 header(s).
         */
        internal fun computeLeadingId3v2FileOffset(file: File, fileLength: Long): Long {
            if (fileLength < 10L) return 0L
            return runCatching {
                FileInputStream(file).channel.use { ch ->
                    val header = ByteArray(10)
                    val buf = ByteBuffer.wrap(header)
                    var offset = 0L
                    while (offset + 10L <= fileLength) {
                        buf.clear()
                        var read = 0
                        while (read < 10) {
                            val n = ch.read(buf, offset + read)
                            if (n <= 0) break
                            read += n
                        }
                        if (read < 10) break
                        val tagSize = FastStreamRemuxer.computeLeadingId3v2Size(header, 10)
                        if (tagSize <= 0 || offset + tagSize > fileLength) break
                        offset += tagSize.toLong()
                    }
                    offset
                }
            }.getOrDefault(0L)
        }
    }
}
