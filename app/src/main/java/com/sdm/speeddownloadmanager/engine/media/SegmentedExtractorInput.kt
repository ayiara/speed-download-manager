package com.sdm.speeddownloadmanager.engine.media

import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.ExtractorInput
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.Arrays

/**
 * 100% in-process, zero-IPC [DataReader] presenting an ordered sequence of downloaded HLS or
 * MPEG-DASH segment files (plus an optional `#EXT-X-MAP` / DASH initialization segment at index 0)
 * as a single virtually contiguous byte stream for Media3 [ExtractorInput]s.
 *
 * - Zero `android.media.MediaDataSource`, zero `android.media.MediaExtractor`, zero Binder IPC.
 * - Zero disk concatenation: reads directly from raw downloaded segment files in-place.
 * - Uses a 256 KB in-memory read-ahead `ByteArray` window so tiny 188-byte MPEG-TS and ADTS reads
 *   hit L1/L2 RAM via `System.arraycopy` instead of per-packet kernel `read()` syscalls.
 * - Keeps at most a single active [FileChannel] open at a time (closing the previous channel
 *   before opening the next) to prevent `EMFILE` across 1,500+ segment streams.
 * - Supports O(log N) binary-search seeking for containers that seek (e.g., `Mp4Extractor` reading
 *   a trailing `moov` box and seeking back to `mdat`).
 */
@OptIn(UnstableApi::class)
class SegmentedDataReader(
    segments: List<File>,
    initSegment: File? = null,
    stripLeadingId3v2: Boolean = false
) : DataReader, Closeable {

    private val activeFiles: Array<File>
    private val segmentPayloadOffsets: LongArray
    private val cumulativeOffsets: LongArray
    val totalSizeBytes: Long

    private var openSegmentIndex: Int = -1
    private var openChannel: FileChannel? = null

    private var readAheadBuffer: ByteArray? = null
    private var windowStart: Long = 0L
    private var windowLength: Int = 0
    private var position: Long = 0L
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
                SegmentedMediaDataSource.computeLeadingId3v2FileOffset(seg, rawLen)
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
        get() = if (openChannel?.isOpen == true) 1 else 0

    @get:VisibleForTesting
    internal val isReadAheadBufferAllocated: Boolean
        get() = readAheadBuffer != null

    @get:VisibleForTesting
    internal val underlyingReadCallCount: Long
        get() = underlyingChannelReadCalls

    internal val currentPosition: Long
        get() = position

    /**
     * Repositions the reader to [newPosition] in the logical segmented byte stream.
     * Preserves the 256 KB read-ahead window if [newPosition] still lies inside it.
     */
    @Throws(IOException::class)
    fun seekTo(newPosition: Long) {
        if (closed) throw IOException("SegmentedDataReader is closed")
        if (newPosition < 0L || newPosition > totalSizeBytes) {
            throw IOException(
                "Seek position out of bounds: position=$newPosition, totalSizeBytes=$totalSizeBytes"
            )
        }
        position = newPosition
    }

    /**
     * Creates a Media3 [DefaultExtractorInput] positioned at [startPosition] backed directly by
     * this in-process [SegmentedDataReader].
     */
    @Throws(IOException::class)
    fun openExtractorInput(startPosition: Long = 0L): ExtractorInput {
        seekTo(startPosition)
        return DefaultExtractorInput(this, startPosition, totalSizeBytes)
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (closed) throw IOException("SegmentedDataReader is closed")
        if (length == 0) return 0
        if (position >= totalSizeBytes) return C.RESULT_END_OF_INPUT

        val window = readAheadBuffer
        if (window != null && windowLength > 0 &&
            position >= windowStart && position < windowStart + windowLength
        ) {
            val inWindowOffset = (position - windowStart).toInt()
            val available = windowLength - inWindowOffset
            val toCopy = minOf(length, available)
            System.arraycopy(window, inWindowOffset, buffer, offset, toCopy)
            position += toCopy
            return toCopy
        }

        val remainingInStream = totalSizeBytes - position
        val cappedRequest = minOf(length.toLong(), remainingInStream).toInt()

        // Bypass the 256 KB window for unusually large single reads (e.g., giant I-frame >= 256 KB)
        if (cappedRequest >= READ_AHEAD_WINDOW_BYTES) {
            val directRead = readDirectlyFromSegments(position, buffer, offset, cappedRequest)
            if (directRead <= 0) return C.RESULT_END_OF_INPUT
            position += directRead
            return directRead
        }

        val activeWindow = window ?: ByteArray(READ_AHEAD_WINDOW_BYTES).also {
            readAheadBuffer = it
        }
        val fillTarget = minOf(READ_AHEAD_WINDOW_BYTES.toLong(), remainingInStream).toInt()
        val filled = readDirectlyFromSegments(position, activeWindow, 0, fillTarget)
        if (filled <= 0) {
            windowStart = 0L
            windowLength = 0
            return C.RESULT_END_OF_INPUT
        }

        windowStart = position
        windowLength = filled
        val toCopy = minOf(cappedRequest, filled)
        System.arraycopy(activeWindow, 0, buffer, offset, toCopy)
        position += toCopy
        return toCopy
    }

    @Throws(IOException::class)
    private fun readDirectlyFromSegments(
        startPos: Long,
        target: ByteArray,
        targetOffset: Int,
        bytesToRead: Int
    ): Int {
        if (bytesToRead <= 0 || activeFiles.isEmpty()) return 0

        var segIdx = findSegmentIndex(startPos)
        var currentLogicalPos = startPos
        var totalRead = 0

        while (totalRead < bytesToRead && segIdx in activeFiles.indices) {
            val segLogicalStart = cumulativeOffsets[segIdx]
            val segLogicalEnd = cumulativeOffsets[segIdx + 1]
            val inSegmentOffset = currentLogicalPos - segLogicalStart
            val availableInSeg = (segLogicalEnd - currentLogicalPos).coerceAtLeast(0L)
            if (availableInSeg == 0L) {
                segIdx++
                continue
            }

            val wantedFromSeg = minOf((bytesToRead - totalRead).toLong(), availableInSeg).toInt()
            val channel = getOrOpenSingleChannel(segIdx)
            val physicalOffset = segmentPayloadOffsets[segIdx] + inSegmentOffset
            val dst = ByteBuffer.wrap(target, targetOffset + totalRead, wantedFromSeg)

            var readFromSeg = 0
            while (readFromSeg < wantedFromSeg) {
                underlyingChannelReadCalls++
                val n = channel.read(dst, physicalOffset + readFromSeg)
                if (n <= 0) break
                readFromSeg += n
            }

            if (readFromSeg <= 0) break

            totalRead += readFromSeg
            currentLogicalPos += readFromSeg
            if (readFromSeg < wantedFromSeg) {
                break
            }
            if (currentLogicalPos >= segLogicalEnd) {
                segIdx++
            }
        }

        return totalRead
    }

    private fun findSegmentIndex(pos: Long): Int {
        val rawIdx = Arrays.binarySearch(cumulativeOffsets, 0, activeFiles.size, pos)
        return if (rawIdx >= 0) rawIdx else (-rawIdx - 2)
    }

    @Throws(IOException::class)
    private fun getOrOpenSingleChannel(segmentIndex: Int): FileChannel {
        val current = openChannel
        if (openSegmentIndex == segmentIndex && current != null && current.isOpen) {
            return current
        }

        // Always close the previous channel BEFORE opening the next to guarantee <= 1 open FD
        openChannel = null
        openSegmentIndex = -1
        if (current != null) {
            runCatching { current.close() }
        }

        val opened = FileChannel.open(activeFiles[segmentIndex].toPath(), StandardOpenOption.READ)
        openChannel = opened
        openSegmentIndex = segmentIndex
        return opened
    }

    override fun close() {
        closed = true
        readAheadBuffer = null
        windowStart = 0L
        windowLength = 0
        val current = openChannel
        openChannel = null
        openSegmentIndex = -1
        if (current != null) {
            runCatching { current.close() }
        }
    }

    companion object {
        internal const val READ_AHEAD_WINDOW_BYTES = 256 * 1024
    }
}
