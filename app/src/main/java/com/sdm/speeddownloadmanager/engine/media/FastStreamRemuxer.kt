package com.sdm.speeddownloadmanager.engine.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import com.sdm.speeddownloadmanager.BuildConfig
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.abs

/**
 * Normalizes raw sample presentation timestamps (microseconds) across HLS/DASH segment boundaries,
 * `#EXT-X-DISCONTINUITY` resets, non-zero initial timestamps, and backward/duplicate sample timestamps.
 *
 * - For audio tracks (`strictMonotonic = true`): guarantees strictly increasing non-negative PTS.
 * - For video tracks (`strictMonotonic = false`): preserves normal B-frame reordering within
 *   [maxBFrameReorderWindowUs] while smoothly shifting large backward discontinuities or forward
 *   timestamp jumps onto a continuous zero-based timeline.
 */
class MonotonicTimestampNormalizer(
    private val strictMonotonic: Boolean,
    defaultFrameDurationUs: Long = if (strictMonotonic) 21_333L else 33_333L,
    private val maxBFrameReorderWindowUs: Long = DEFAULT_BFRAME_REORDER_WINDOW_US,
    private val maxForwardGapUs: Long = DEFAULT_MAX_FORWARD_GAP_US,
    initialBasePtsUs: Long? = null
) {
    private var basePtsUs: Long? = initialBasePtsUs
    private var offsetAdjustmentUs: Long = 0L
    private var maxRawPtsSeenUs: Long = Long.MIN_VALUE
    private var lastRawPtsUs: Long = Long.MIN_VALUE
    private var maxNormalizedPtsUs: Long = Long.MIN_VALUE
    private var lastNormalizedPtsUs: Long = Long.MIN_VALUE
    private var estimatedFrameDurationUs: Long = defaultFrameDurationUs.coerceAtLeast(1_000L)
    private var pendingDiscontinuity: Boolean = false
    private var sampleCount: Long = 0L

    /**
     * Explicitly marks a known stream discontinuity (e.g. `#EXT-X-DISCONTINUITY`) so the next
     * sample will be re-anchored seamlessly after the highest normalized timestamp seen so far.
     */
    fun notifyDiscontinuity() {
        if (sampleCount > 0L) {
            pendingDiscontinuity = true
        }
    }

    /**
     * Normalizes [rawPtsUs] to a valid non-negative timestamp for [MediaMuxer.writeSampleData].
     */
    fun normalize(rawPtsUs: Long): Long {
        if (sampleCount == 0L) {
            val base = basePtsUs ?: rawPtsUs
            basePtsUs = base
            val initial = (rawPtsUs - base).coerceAtLeast(0L)
            offsetAdjustmentUs = initial - (rawPtsUs - base)
            maxRawPtsSeenUs = rawPtsUs
            lastRawPtsUs = rawPtsUs
            maxNormalizedPtsUs = initial
            lastNormalizedPtsUs = initial
            sampleCount = 1L
            return initial
        }

        val base = basePtsUs ?: 0L

        if (pendingDiscontinuity) {
            pendingDiscontinuity = false
            val targetStart = maxNormalizedPtsUs + estimatedFrameDurationUs
            offsetAdjustmentUs = targetStart - (rawPtsUs - base)
            maxRawPtsSeenUs = rawPtsUs
            lastRawPtsUs = rawPtsUs
            maxNormalizedPtsUs = targetStart
            lastNormalizedPtsUs = targetStart
            sampleCount++
            return targetStart
        }

        val backwardFromMax = if (maxRawPtsSeenUs > rawPtsUs) maxRawPtsSeenUs - rawPtsUs else 0L
        val forwardFromMax = if (rawPtsUs > maxRawPtsSeenUs) rawPtsUs - maxRawPtsSeenUs else 0L

        val isDiscontinuity = when {
            strictMonotonic -> {
                val backwardFromLast = if (lastRawPtsUs > rawPtsUs) lastRawPtsUs - rawPtsUs else 0L
                backwardFromLast > AUDIO_BACKWARD_DISCONTINUITY_US || forwardFromMax > maxForwardGapUs
            }
            else -> {
                backwardFromMax > maxBFrameReorderWindowUs || forwardFromMax > maxForwardGapUs
            }
        }

        if (isDiscontinuity) {
            val anchor = maxNormalizedPtsUs + estimatedFrameDurationUs
            offsetAdjustmentUs = anchor - (rawPtsUs - base)
            maxRawPtsSeenUs = rawPtsUs
            lastRawPtsUs = rawPtsUs
            val normalized = anchor.coerceAtLeast(0L)
            maxNormalizedPtsUs = maxOf(maxNormalizedPtsUs, normalized)
            lastNormalizedPtsUs = normalized
            sampleCount++
            return normalized
        }

        // Update running frame duration estimate on normal forward steps
        val positiveStep = rawPtsUs - maxRawPtsSeenUs
        if (positiveStep in MIN_VALID_FRAME_DELTA_US..MAX_VALID_FRAME_DELTA_US) {
            estimatedFrameDurationUs = ((estimatedFrameDurationUs * 3L) + positiveStep) / 4L
        }

        var candidate = (rawPtsUs - base) + offsetAdjustmentUs
        if (candidate < 0L) {
            // Shift timeline upward so MediaMuxer never receives negative timestamps
            val shift = -candidate
            offsetAdjustmentUs += shift
            candidate = 0L
        }

        if (strictMonotonic) {
            if (candidate <= lastNormalizedPtsUs) {
                val nudged = lastNormalizedPtsUs + estimatedFrameDurationUs.coerceAtMost(1_000L).coerceAtLeast(1L)
                candidate = nudged
            }
        } else if (candidate == lastNormalizedPtsUs) {
            candidate = lastNormalizedPtsUs + 1L
        }

        if (rawPtsUs > maxRawPtsSeenUs) {
            maxRawPtsSeenUs = rawPtsUs
        }
        lastRawPtsUs = rawPtsUs
        if (candidate > maxNormalizedPtsUs) {
            maxNormalizedPtsUs = candidate
        }
        lastNormalizedPtsUs = candidate
        sampleCount++
        return candidate
    }

    val highestNormalizedPtsUs: Long
        get() = if (sampleCount > 0L) maxNormalizedPtsUs else 0L

    companion object {
        const val DEFAULT_BFRAME_REORDER_WINDOW_US = 2_000_000L // 2s allows deep H.264/HEVC B-frame GOPs
        const val AUDIO_BACKWARD_DISCONTINUITY_US = 500_000L    // 0.5s backward jump in audio = discontinuity
        const val DEFAULT_MAX_FORWARD_GAP_US = 10_000_000L      // 10s sudden forward jump = discontinuity
        private const val MIN_VALID_FRAME_DELTA_US = 1_000L     // 1 ms
        private const val MAX_VALID_FRAME_DELTA_US = 500_000L   // 500 ms
        internal const val MAX_AV_INITIAL_OFFSET_US = 1_000_000L // 1s max preserved A/V start offset (avoids 1.4s TS/fMP4 clock drift)

        /**
         * Computes initial timeline bases for video & audio tracks so synced tracks keep their
         * natural A/V offset while desynchronized epoch bases (e.g. MPEG-TS rollover vs 0-based
         * audio) each align cleanly to 0.
         */
        fun computeCommonTimelineBase(
            videoFirstPtsUs: Long?,
            audioFirstPtsUs: Long?
        ): Pair<Long?, Long?> {
            if (videoFirstPtsUs == null || audioFirstPtsUs == null) {
                return videoFirstPtsUs to audioFirstPtsUs
            }
            return if (abs(videoFirstPtsUs - audioFirstPtsUs) <= MAX_AV_INITIAL_OFFSET_US) {
                val common = minOf(videoFirstPtsUs, audioFirstPtsUs)
                common to common
            } else {
                videoFirstPtsUs to audioFirstPtsUs
            }
        }
    }
}

/**
 * Throttles integer progress updates (0..100) so Room/UI/Notification layers receive smooth,
 * strictly monotonic progress updates without flooding.
 */
class ThrottledProgressReporter(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
    private val minDeltaPercent: Int = DEFAULT_MIN_DELTA_PERCENT,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val onProgress: ((Int) -> Unit)?
) {
    private var lastEmittedPercent: Int = -1
    private var lastEmitTimeMs: Long = Long.MIN_VALUE

    fun report(rawPercent: Int, force: Boolean = false) {
        val callback = onProgress ?: return
        val clamped = rawPercent.coerceIn(0, 100)
        if (clamped < lastEmittedPercent) return
        if (clamped == lastEmittedPercent && lastEmittedPercent >= 0) return

        val now = clockMs()
        val isFirst = lastEmittedPercent < 0
        val isComplete = clamped == 100
        val deltaMet = !isFirst && (clamped - lastEmittedPercent) >= minDeltaPercent
        val intervalMet = !isFirst && (now - lastEmitTimeMs) >= minIntervalMs

        if (force || isFirst || isComplete || deltaMet || intervalMet) {
            lastEmittedPercent = clamped
            lastEmitTimeMs = now
            callback(clamped)
        }
    }

    fun reportFraction(fraction: Float, force: Boolean = false) {
        val pct = (fraction.coerceIn(0f, 1f) * 100f).toInt().coerceIn(0, 100)
        report(pct, force = force)
    }

    fun complete() {
        report(100, force = true)
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS = 250L
        const val DEFAULT_MIN_DELTA_PERCENT = 2
    }
}

data class RemuxTrackSummary(
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val sampleCount: Long,
    val durationUs: Long,
    val videoSampleCount: Long = 0L,
    val audioSampleCount: Long = 0L,
    val firstVideoPtsUs: Long = -1L,
    val firstAudioPtsUs: Long = -1L
)

data class AdtsFrameHeader(
    val headerLength: Int,
    val frameLength: Int,
    val audioObjectType: Int,
    val samplingFreqIndex: Int,
    val channelConfig: Int
)

internal data class PreparedAudioTrack(
    val format: MediaFormat,
    val stripAdtsHeaders: Boolean,
    val aacFrameDurationUs: Long = DEFAULT_AAC_FRAME_DURATION_US
) {
    companion object {
        const val DEFAULT_AAC_FRAME_DURATION_US = 21_333L
    }
}

/**
 * Debug-only telemetry emitter for Turbo Remux performance tracking.
 * Emits a single concise `SDM_REMUX_PERF` Info-level line via [AppLog.i] in debug builds
 * (visible on OEM ROMs such as Infinix XOS that suppress `Log.d`) and nothing in release builds.
 */
object RemuxPerfTelemetry {
    const val TAG = "SDM_REMUX_PERF"
    const val ENGINE_IN_PROCESS_CACHE_COPY = "IN_PROCESS_CACHE_COPY"
    const val ENGINE_FAST_DIRECT_FD = "FAST_DIRECT_FD"
    const val ENGINE_FAST_CACHE_COPY = "FAST_CACHE_COPY"
    const val ENGINE_MEDIA3_FALLBACK = "MEDIA3_FALLBACK"

    fun logCompletion(
        engine: String,
        segments: Int,
        outputBytes: Long,
        remuxMs: Long,
        exportMs: Long,
        totalMs: Long
    ) {
        if (BuildConfig.DEBUG) {
            val outputMb = String.format(Locale.US, "%.2f", outputBytes.toDouble() / (1024.0 * 1024.0))
            val message = "engine=$engine segments=$segments outputMb=$outputMb " +
                "remuxMs=$remuxMs exportMs=$exportMs totalMs=$totalMs"
            AppLog.i(TAG, message)
        }
    }
}

/**
 * Abstracts either a single local file or a zero-concatenation [SegmentedMediaDataSource]
 * sequence of segment files for [FastStreamRemuxer].
 */
sealed class RemuxInputSource {
    abstract val displayLabel: String
    abstract fun totalBytes(): Long
    abstract fun attachToExtractor(extractor: MediaExtractor): Closeable?

    data class FileSource(val file: File) : RemuxInputSource() {
        override val displayLabel: String
            get() = file.name

        override fun totalBytes(): Long = if (file.exists()) file.length() else 0L

        override fun attachToExtractor(extractor: MediaExtractor): Closeable? {
            extractor.setDataSource(file.absolutePath)
            return null
        }
    }

    data class SegmentedSource(
        val initFile: File? = null,
        val segmentFiles: List<File>,
        val stripLeadingId3v2: Boolean = false
    ) : RemuxInputSource() {
        override val displayLabel: String
            get() = "${segmentFiles.size} segments (${segmentFiles.firstOrNull()?.name.orEmpty()})"

        override fun totalBytes(): Long {
            var sum = if (initFile != null && initFile.exists()) initFile.length() else 0L
            for (seg in segmentFiles) {
                if (seg.exists()) sum += seg.length()
            }
            return sum
        }

        override fun attachToExtractor(extractor: MediaExtractor): Closeable {
            val ds = SegmentedMediaDataSource(
                segments = segmentFiles,
                initSegment = initFile,
                stripLeadingId3v2 = stripLeadingId3v2
            )
            try {
                extractor.setDataSource(ds)
                return ds
            } catch (t: Throwable) {
                runCatching { ds.close() }
                throw t
            }
        }
    }
}

/**
 * Encapsulates an opened [MediaMuxer] destination (a local app-private `cacheDir` [File] on
 * pure kernel `f2fs/ext4`, or a raw local [FileDescriptor]), along with post-mux flush, `<25 ms`
 * track verification, and failure/cancellation cleanup callbacks.
 *
 * Never pass a `MediaStore` or SAF `ParcelFileDescriptor` here: Android's userspace FUSE daemon
 * turns `MediaMuxer`'s tens of thousands of tiny per-frame `write()`/`lseek()` syscalls into a
 * multi-minute bottleneck. Always mux to `cacheDir` first and bulk-copy with a 4 MB buffer.
 */
class OpenedMuxSink(
    val muxer: MediaMuxer,
    val engineTag: String,
    val outputFile: File? = null,
    val closeOutputAfterMuxerRelease: () -> Unit = {},
    val verifyAction: (expectVideo: Boolean, expectAudio: Boolean) -> Pair<RemuxTrackSummary, Long>,
    val abortAction: () -> Unit = {}
)

data class RemuxExecutionResult(
    val summary: RemuxTrackSummary,
    val engineTag: String,
    val outputFile: File?,
    val outputBytes: Long
)

/**
 * Low-memory, zero-re-encoding streaming packet-copy remuxer built on Android [MediaExtractor]
 * and [MediaMuxer]. Processes arbitrarily large streams (700 MB+, 1,500+ segments) in a single
 * pass via [SegmentedMediaDataSource] (zero-concatenation reading) into a local app-private
 * `cacheDir` `.mp4` on pure kernel `f2fs/ext4`, with a bounded reusable 1 MB direct [ByteBuffer],
 * monotonic timestamp normalization, cooperative coroutine cancellation, and `<25 ms` post-remux
 * track verification before bulk 4 MB export to `MediaStore`/SAF.
 */
object FastStreamRemuxer {

    private const val TAG = "SDM_REMUX"
    const val REMUX_CACHE_DIR_NAME = "sdm_remux_cache"
    private const val COPY_BUFFER_SIZE = 64 * 1024
    internal const val INITIAL_SAMPLE_BUFFER_BYTES = 1024 * 1024 // 1 MB reusable direct buffer
    internal const val MAX_SAMPLE_BUFFER_BYTES = 8 * 1024 * 1024 // 8 MB hard cap for single I-frame
    internal const val HOT_LOOP_SAMPLE_BITMASK = 0xFF            // Check cancellation & progress every 256 samples
    private const val MAX_VERIFY_SAMPLES_PER_TRACK = 2L          // Read 1-2 samples per track (<25 ms)

    private val MERGE_ARTIFACT_EXACT_NAMES = setOf(
        "output_final.mp4",
        "output_final.m4a",
        "merged_stream.ts",
        "merged_stream.m4s",
        "local_media.m3u8",
        "local_video.m3u8",
        "local_audio.m3u8",
        "local_master.m3u8"
    )

    /**
     * Returns the app-private `cacheDir` directory (pure kernel `f2fs/ext4`, bypassing FUSE)
     * used for temporary `MediaMuxer` outputs before 4 MB bulk export to `MediaStore`/SAF.
     */
    fun getRemuxCacheDir(context: Context): File {
        val dir = File(context.cacheDir, REMUX_CACHE_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * Deletes any orphan temporary remux output files left in [REMUX_CACHE_DIR_NAME] (for
     * example after a hard process kill during merging).
     */
    fun cleanupRemuxCacheDir(context: Context?) {
        val dir = context?.cacheDir?.let { File(it, REMUX_CACHE_DIR_NAME) } ?: return
        if (!dir.exists() || !dir.isDirectory) return
        runCatching {
            dir.listFiles()?.forEach { child ->
                if (child.isFile) {
                    runCatching { child.delete() }
                }
            }
        }
    }

    /**
     * Deletes partial/temporary merge artifacts inside [taskDir] without deleting raw downloaded
     * segments (`seg_*.ts`, `seg_*.m4s`, `init_*`), keeping paused tasks resumable while reclaiming
     * merge scratch space after cancellation, failure, or process death.
     */
    fun cleanupMergeArtifacts(taskDir: File?) {
        if (taskDir == null || !taskDir.exists() || !taskDir.isDirectory) return
        runCatching {
            taskDir.listFiles()?.forEach { child ->
                val name = child.name
                val isMergeArtifact = name in MERGE_ARTIFACT_EXACT_NAMES ||
                    name.startsWith("concat_video.") ||
                    name.startsWith("concat_audio.") ||
                    name.endsWith(".tmp")
                if (isMergeArtifact && child.isFile) {
                    runCatching { child.delete() }
                }
            }
        }
    }

    /**
     * Streams [initFile] + [segmentFiles] sequentially into [destinationFile] using a fixed 64 KB
     * buffer, checking coroutine cancellation on every chunk and optionally deleting each consumed
     * raw segment file right after it is written to keep peak disk usage bounded.
     */
    suspend fun assembleSegmentsToFile(
        initFile: File?,
        segmentFiles: List<File>,
        destinationFile: File,
        deleteConsumedSegments: Boolean,
        missingSegmentError: (File) -> String,
        stripLeadingId3v2: Boolean = false,
        onBytesCopied: ((Long) -> Unit)? = null
    ) {
        if (destinationFile.exists()) {
            destinationFile.delete()
        }

        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var totalCopied = 0L

        try {
            BufferedOutputStream(FileOutputStream(destinationFile), COPY_BUFFER_SIZE).use { output ->
                if (initFile != null && initFile.exists() && initFile.length() > 0L) {
                    totalCopied += copyFileToStream(
                        source = initFile,
                        output = output,
                        buffer = buffer,
                        stripLeadingId3v2 = false
                    ) { delta ->
                        onBytesCopied?.invoke(totalCopied + delta)
                    }
                    onBytesCopied?.invoke(totalCopied)
                }

                for (segmentFile in segmentFiles) {
                    currentCoroutineContext().ensureActive()
                    if (!segmentFile.exists() || segmentFile.length() <= 0L) {
                        throw IOException(missingSegmentError(segmentFile))
                    }
                    totalCopied += copyFileToStream(
                        source = segmentFile,
                        output = output,
                        buffer = buffer,
                        stripLeadingId3v2 = stripLeadingId3v2
                    ) { delta ->
                        onBytesCopied?.invoke(totalCopied + delta)
                    }
                    output.flush()
                    if (deleteConsumedSegments) {
                        runCatching { segmentFile.delete() }
                    }
                    onBytesCopied?.invoke(totalCopied)
                }
                output.flush()
            }
        } catch (ce: CancellationException) {
            runCatching { if (destinationFile.exists()) destinationFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { if (destinationFile.exists()) destinationFile.delete() }
            throw t
        }
    }

    /**
     * Fast packet-copy remux from one or two local media files (`.ts`, `.m4v`/`.m4a`/fMP4, `.aac`,
     * `.mp4`) into a standard MP4/M4A container using [MediaExtractor] + [MediaMuxer].
     *
     * Never performs video or audio decoding/re-encoding.
     */
    suspend fun remuxMediaFiles(
        videoSourceFile: File?,
        audioSourceFile: File?,
        outputFile: File,
        clipStartUs: Long? = null,
        clipEndUs: Long? = null,
        onProgressFraction: ((Float) -> Unit)? = null
    ): RemuxTrackSummary {
        require(videoSourceFile != null || audioSourceFile != null) {
            "At least one media source file must be provided"
        }
        val result = remuxSources(
            videoSource = videoSourceFile?.let { RemuxInputSource.FileSource(it) },
            audioSource = audioSourceFile?.let { RemuxInputSource.FileSource(it) },
            clipStartUs = clipStartUs,
            clipEndUs = clipEndUs,
            onProgressFraction = onProgressFraction,
            sinkFactory = { _, _ -> createFileMuxSink(outputFile) }
        )
        return result.summary
    }

    /**
     * Zero-concatenation packet-copy remux directly from raw downloaded segment lists into a
     * local [outputFile] without writing intermediate `concat_video` / `concat_audio` files.
     */
    suspend fun remuxSegmentsToFile(
        videoInitFile: File? = null,
        videoSegmentFiles: List<File> = emptyList(),
        stripVideoLeadingId3v2: Boolean = false,
        audioInitFile: File? = null,
        audioSegmentFiles: List<File> = emptyList(),
        stripAudioLeadingId3v2: Boolean = false,
        outputFile: File,
        knownDurationHintUs: Long = 0L,
        clipStartUs: Long? = null,
        clipEndUs: Long? = null,
        onProgressFraction: ((Float) -> Unit)? = null
    ): RemuxTrackSummary {
        require(videoSegmentFiles.isNotEmpty() || audioSegmentFiles.isNotEmpty()) {
            "At least one video or audio segment list must be non-empty"
        }
        val videoSource = if (videoSegmentFiles.isNotEmpty()) {
            RemuxInputSource.SegmentedSource(
                initFile = videoInitFile,
                segmentFiles = videoSegmentFiles,
                stripLeadingId3v2 = stripVideoLeadingId3v2
            )
        } else {
            null
        }
        val audioSource = if (audioSegmentFiles.isNotEmpty()) {
            RemuxInputSource.SegmentedSource(
                initFile = audioInitFile,
                segmentFiles = audioSegmentFiles,
                stripLeadingId3v2 = stripAudioLeadingId3v2
            )
        } else {
            null
        }
        return remuxSourcesToCacheFile(
            videoSource = videoSource,
            audioSource = audioSource,
            defaultOutputFile = outputFile,
            knownDurationHintUs = knownDurationHintUs,
            clipStartUs = clipStartUs,
            clipEndUs = clipEndUs,
            onProgressFraction = onProgressFraction
        ).summary
    }

    /**
     * Tiered zero-concatenation remux into a local `cacheDir` file:
     * - **Tier 1 (`IN_PROCESS_CACHE_COPY`)**: 100% in-process Media3 extractors + pure-Java
     *   [androidx.media3.muxer.Mp4Muxer] (zero `MediaExtractor` Binder IPC).
     * - **Tier 2 (`FAST_CACHE_COPY`)**: Automatic fallback to [MediaExtractor] + [MediaMuxer] if
     *   Tier 1 throws or fails `<25 ms` post-remux verification.
     */
    suspend fun remuxSourcesToCacheFile(
        videoSource: RemuxInputSource?,
        audioSource: RemuxInputSource?,
        defaultOutputFile: File,
        knownDurationHintUs: Long = 0L,
        clipStartUs: Long? = null,
        clipEndUs: Long? = null,
        onProgressFraction: ((Float) -> Unit)? = null,
        resolveOutputFile: ((hasVideo: Boolean, hasAudio: Boolean) -> File)? = null
    ): RemuxExecutionResult {
        require(videoSource != null || audioSource != null) {
            "At least one media source must be provided"
        }

        // Tier 1: 100% In-Process Zero-IPC Remuxer (Media3 extractors + Media3 Mp4Muxer)
        try {
            return InProcessStreamRemuxer.remuxSourcesToFile(
                videoSource = videoSource,
                audioSource = audioSource,
                outputFile = defaultOutputFile,
                knownDurationHintUs = knownDurationHintUs,
                clipStartUs = clipStartUs,
                clipEndUs = clipEndUs,
                onProgressFraction = onProgressFraction,
                resolveOutputFile = resolveOutputFile
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLog.w(
                TAG,
                "Tier-1 IN_PROCESS_CACHE_COPY failed (${t.javaClass.simpleName}: ${t.message}); " +
                    "falling back to Tier-2 FAST_CACHE_COPY (MediaExtractor)",
                t
            )
        }

        // Tier 2: Existing MediaExtractor + MediaMuxer fast cache copy fallback
        return remuxSources(
            videoSource = videoSource,
            audioSource = audioSource,
            knownDurationHintUs = knownDurationHintUs,
            clipStartUs = clipStartUs,
            clipEndUs = clipEndUs,
            onProgressFraction = onProgressFraction,
            sinkFactory = { outHasVideo, outHasAudio ->
                val targetFile = resolveOutputFile?.invoke(outHasVideo, outHasAudio) ?: defaultOutputFile
                createFileMuxSink(targetFile)
            }
        )
    }

    /**
     * Zero-concatenation, zero-copy packet-copy remux directly from raw segment lists into a
     * seekable `"rw"` [outputFileDescriptor] (e.g., pending `MediaStore.Downloads` entry or SAF FD).
     */
    suspend fun remuxSegmentsToDescriptor(
        videoInitFile: File? = null,
        videoSegmentFiles: List<File> = emptyList(),
        stripVideoLeadingId3v2: Boolean = false,
        audioInitFile: File? = null,
        audioSegmentFiles: List<File> = emptyList(),
        stripAudioLeadingId3v2: Boolean = false,
        outputFileDescriptor: FileDescriptor,
        knownDurationHintUs: Long = 0L,
        clipStartUs: Long? = null,
        clipEndUs: Long? = null,
        onProgressFraction: ((Float) -> Unit)? = null
    ): RemuxTrackSummary {
        require(videoSegmentFiles.isNotEmpty() || audioSegmentFiles.isNotEmpty()) {
            "At least one video or audio segment list must be non-empty"
        }
        val videoSource = if (videoSegmentFiles.isNotEmpty()) {
            RemuxInputSource.SegmentedSource(
                initFile = videoInitFile,
                segmentFiles = videoSegmentFiles,
                stripLeadingId3v2 = stripVideoLeadingId3v2
            )
        } else {
            null
        }
        val audioSource = if (audioSegmentFiles.isNotEmpty()) {
            RemuxInputSource.SegmentedSource(
                initFile = audioInitFile,
                segmentFiles = audioSegmentFiles,
                stripLeadingId3v2 = stripAudioLeadingId3v2
            )
        } else {
            null
        }
        return remuxSources(
            videoSource = videoSource,
            audioSource = audioSource,
            knownDurationHintUs = knownDurationHintUs,
            clipStartUs = clipStartUs,
            clipEndUs = clipEndUs,
            onProgressFraction = onProgressFraction,
            sinkFactory = { _, _ -> createRawDescriptorMuxSink(outputFileDescriptor) }
        ).summary
    }

    fun createFileMuxSink(outputFile: File): OpenedMuxSink {
        if (outputFile.exists()) {
            outputFile.delete()
        }
        outputFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        return OpenedMuxSink(
            muxer = muxer,
            engineTag = RemuxPerfTelemetry.ENGINE_FAST_CACHE_COPY,
            outputFile = outputFile,
            verifyAction = { expectVideo, expectAudio ->
                val verified = verifyRemuxedOutput(
                    outputFile = outputFile,
                    expectVideo = expectVideo,
                    expectAudio = expectAudio
                )
                verified to outputFile.length()
            },
            abortAction = {
                runCatching { if (outputFile.exists()) outputFile.delete() }
            }
        )
    }

    fun createRawDescriptorMuxSink(outputFileDescriptor: FileDescriptor): OpenedMuxSink {
        val muxer = MediaMuxer(outputFileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        return OpenedMuxSink(
            muxer = muxer,
            engineTag = RemuxPerfTelemetry.ENGINE_FAST_DIRECT_FD,
            outputFile = null,
            verifyAction = { expectVideo, expectAudio ->
                runCatching { Os.lseek(outputFileDescriptor, 0L, OsConstants.SEEK_SET) }
                val verified = verifyRemuxedOutput(
                    fileDescriptor = outputFileDescriptor,
                    expectVideo = expectVideo,
                    expectAudio = expectAudio
                )
                val sizeBytes = runCatching { Os.fstat(outputFileDescriptor).st_size }.getOrDefault(0L)
                if (sizeBytes <= 0L) {
                    throw IOException("Post-remux verification failed: output FileDescriptor is empty")
                }
                verified to sizeBytes
            },
            abortAction = {
                runCatching {
                    if (outputFileDescriptor.valid()) {
                        Os.ftruncate(outputFileDescriptor, 0L)
                    }
                }
            }
        )
    }

    /**
     * Core single-pass packet-copy remux pipeline reading from [RemuxInputSource]s and writing
     * directly to the [OpenedMuxSink] produced by [sinkFactory] once source tracks are resolved.
     */
    suspend fun remuxSources(
        videoSource: RemuxInputSource?,
        audioSource: RemuxInputSource?,
        knownDurationHintUs: Long = 0L,
        clipStartUs: Long? = null,
        clipEndUs: Long? = null,
        onProgressFraction: ((Float) -> Unit)? = null,
        sinkFactory: suspend (outputHasVideo: Boolean, outputHasAudio: Boolean) -> OpenedMuxSink
    ): RemuxExecutionResult {
        require(videoSource != null || audioSource != null) {
            "At least one media source must be provided"
        }

        var primaryExtractor: MediaExtractor? = null
        var secondaryExtractor: MediaExtractor? = null
        var primaryDataSource: Closeable? = null
        var secondaryDataSource: Closeable? = null
        var openedSink: OpenedMuxSink? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var sinkVerified = false

        try {
            currentCoroutineContext().ensureActive()

            return when {
                videoSource != null && audioSource == null -> {
                    val src = videoSource
                    val ext = MediaExtractor()
                    primaryExtractor = ext
                    primaryDataSource = src.attachToExtractor(ext)

                    val videoTrackIdx = findTrackIndex(ext, "video/")
                    val audioTrackIdx = findTrackIndex(ext, "audio/")
                    if (videoTrackIdx < 0 && audioTrackIdx < 0) {
                        throw IOException("No supported video or audio tracks found in ${src.displayLabel}")
                    }

                    val totalInputBytes = src.totalBytes().coerceAtLeast(1L)
                    var muxerVideoTrack = -1
                    var muxerAudioTrack = -1
                    var stripAudioAdts = false
                    var aacFrameDurationUs = PreparedAudioTrack.DEFAULT_AAC_FRAME_DURATION_US
                    var rotationDegrees = 0
                    var videoDurationUs = 0L
                    var audioDurationUs = 0L

                    var preparedVideoFmt: MediaFormat? = null
                    if (videoTrackIdx >= 0) {
                        val rawVideoFmt = ext.getTrackFormat(videoTrackIdx)
                        validateMp4CompatibleFormat(rawVideoFmt)
                        ext.selectTrack(videoTrackIdx)
                        preparedVideoFmt = prepareVideoTrackForMp4Muxer(rawVideoFmt, ext)
                        if (preparedVideoFmt.containsKey(MediaFormat.KEY_ROTATION)) {
                            rotationDegrees = preparedVideoFmt.getInteger(MediaFormat.KEY_ROTATION)
                        }
                        if (preparedVideoFmt.containsKey(MediaFormat.KEY_DURATION)) {
                            videoDurationUs = preparedVideoFmt.getLong(MediaFormat.KEY_DURATION)
                        }
                    }

                    var preparedAudio: PreparedAudioTrack? = null
                    if (audioTrackIdx >= 0) {
                        val rawAudioFmt = ext.getTrackFormat(audioTrackIdx)
                        validateMp4CompatibleFormat(rawAudioFmt)
                        val peekSample = if (videoTrackIdx < 0) {
                            ext.selectTrack(audioTrackIdx)
                            peekCurrentExtractorSample(ext)
                        } else if (needsAudioSamplePeek(rawAudioFmt)) {
                            peekFirstSampleFromSource(src, audioTrackIdx)
                        } else {
                            null
                        }
                        val prep = prepareAudioTrackForMp4Muxer(
                            sourceFormat = rawAudioFmt,
                            firstSampleData = peekSample?.first,
                            firstSampleSize = peekSample?.second ?: 0
                        )
                        preparedAudio = prep
                        stripAudioAdts = prep.stripAdtsHeaders
                        aacFrameDurationUs = prep.aacFrameDurationUs
                        if (videoTrackIdx >= 0) {
                            ext.selectTrack(audioTrackIdx)
                        }
                        if (rawAudioFmt.containsKey(MediaFormat.KEY_DURATION)) {
                            audioDurationUs = rawAudioFmt.getLong(MediaFormat.KEY_DURATION)
                        }
                    }

                    val sink = sinkFactory(videoTrackIdx >= 0, audioTrackIdx >= 0)
                    openedSink = sink
                    muxer = sink.muxer

                    if (preparedVideoFmt != null) {
                        muxerVideoTrack = sink.muxer.addTrack(preparedVideoFmt)
                    }
                    if (preparedAudio != null) {
                        muxerAudioTrack = sink.muxer.addTrack(preparedAudio.format)
                    }
                    if (rotationDegrees != 0) {
                        sink.muxer.setOrientationHint(rotationDegrees)
                    }

                    sink.muxer.start()
                    muxerStarted = true

                    val estimatedDurationUs = maxOf(videoDurationUs, audioDurationUs, knownDurationHintUs)
                    val summary = copySingleExtractorSamples(
                        extractor = ext,
                        muxer = sink.muxer,
                        sourceVideoTrackIdx = videoTrackIdx,
                        sourceAudioTrackIdx = audioTrackIdx,
                        muxerVideoTrackIdx = muxerVideoTrack,
                        muxerAudioTrackIdx = muxerAudioTrack,
                        stripAudioAdtsHeaders = stripAudioAdts,
                        aacFrameDurationUs = aacFrameDurationUs,
                        totalInputBytes = totalInputBytes,
                        estimatedDurationUs = estimatedDurationUs,
                        clipStartUs = clipStartUs,
                        clipEndUs = clipEndUs,
                        onProgressFraction = onProgressFraction
                    )

                    sink.muxer.stop()
                    muxerStarted = false
                    sink.muxer.release()
                    muxer = null
                    sink.closeOutputAfterMuxerRelease()

                    val (verified, outputBytes) = sink.verifyAction(videoTrackIdx >= 0, audioTrackIdx >= 0)
                    sinkVerified = true
                    onProgressFraction?.invoke(1f)
                    val mergedSummary = summary.copy(
                        hasVideo = verified.hasVideo,
                        hasAudio = verified.hasAudio,
                        sampleCount = maxOf(summary.sampleCount, verified.sampleCount),
                        videoSampleCount = maxOf(summary.videoSampleCount, verified.videoSampleCount),
                        audioSampleCount = maxOf(summary.audioSampleCount, verified.audioSampleCount),
                        firstVideoPtsUs = verified.firstVideoPtsUs,
                        firstAudioPtsUs = verified.firstAudioPtsUs
                    )
                    RemuxExecutionResult(
                        summary = mergedSummary,
                        engineTag = sink.engineTag,
                        outputFile = sink.outputFile,
                        outputBytes = outputBytes
                    )
                }

                videoSource == null -> {
                    val src = checkNotNull(audioSource)
                    val ext = MediaExtractor()
                    primaryExtractor = ext
                    primaryDataSource = src.attachToExtractor(ext)

                    val audioTrackIdx = findTrackIndex(ext, "audio/")
                    if (audioTrackIdx < 0) {
                        throw IOException("No supported audio track found in ${src.displayLabel}")
                    }
                    val rawAudioFmt = ext.getTrackFormat(audioTrackIdx)
                    validateMp4CompatibleFormat(rawAudioFmt)
                    ext.selectTrack(audioTrackIdx)

                    val peekSample = peekCurrentExtractorSample(ext)
                    val preparedAudio = prepareAudioTrackForMp4Muxer(
                        sourceFormat = rawAudioFmt,
                        firstSampleData = peekSample?.first,
                        firstSampleSize = peekSample?.second ?: 0
                    )
                    val audioDurationUs = if (rawAudioFmt.containsKey(MediaFormat.KEY_DURATION)) {
                        rawAudioFmt.getLong(MediaFormat.KEY_DURATION)
                    } else {
                        0L
                    }

                    val sink = sinkFactory(false, true)
                    openedSink = sink
                    muxer = sink.muxer

                    val muxerAudioTrack = sink.muxer.addTrack(preparedAudio.format)
                    sink.muxer.start()
                    muxerStarted = true

                    val summary = copySingleExtractorSamples(
                        extractor = ext,
                        muxer = sink.muxer,
                        sourceVideoTrackIdx = -1,
                        sourceAudioTrackIdx = audioTrackIdx,
                        muxerVideoTrackIdx = -1,
                        muxerAudioTrackIdx = muxerAudioTrack,
                        stripAudioAdtsHeaders = preparedAudio.stripAdtsHeaders,
                        aacFrameDurationUs = preparedAudio.aacFrameDurationUs,
                        totalInputBytes = src.totalBytes().coerceAtLeast(1L),
                        estimatedDurationUs = maxOf(audioDurationUs, knownDurationHintUs),
                        clipStartUs = clipStartUs,
                        clipEndUs = clipEndUs,
                        onProgressFraction = onProgressFraction
                    )

                    sink.muxer.stop()
                    muxerStarted = false
                    sink.muxer.release()
                    muxer = null
                    sink.closeOutputAfterMuxerRelease()

                    val (verified, outputBytes) = sink.verifyAction(false, true)
                    sinkVerified = true
                    onProgressFraction?.invoke(1f)
                    val mergedSummary = summary.copy(
                        hasVideo = verified.hasVideo,
                        hasAudio = verified.hasAudio,
                        sampleCount = maxOf(summary.sampleCount, verified.sampleCount),
                        videoSampleCount = maxOf(summary.videoSampleCount, verified.videoSampleCount),
                        audioSampleCount = maxOf(summary.audioSampleCount, verified.audioSampleCount),
                        firstVideoPtsUs = verified.firstVideoPtsUs,
                        firstAudioPtsUs = verified.firstAudioPtsUs
                    )
                    RemuxExecutionResult(
                        summary = mergedSummary,
                        engineTag = sink.engineTag,
                        outputFile = sink.outputFile,
                        outputBytes = outputBytes
                    )
                }

                else -> {
                    // Dual-source remux: separate video source + separate audio source
                    val vSrc = videoSource
                    val aSrc = checkNotNull(audioSource)
                    val vExt = MediaExtractor()
                    primaryExtractor = vExt
                    primaryDataSource = vSrc.attachToExtractor(vExt)

                    val aExt = MediaExtractor()
                    secondaryExtractor = aExt
                    secondaryDataSource = aSrc.attachToExtractor(aExt)

                    val videoTrackIdx = findTrackIndex(vExt, "video/")
                    val audioTrackIdx = findTrackIndex(aExt, "audio/")
                    if (videoTrackIdx < 0) {
                        throw IOException("No video track found in ${vSrc.displayLabel}")
                    }
                    if (audioTrackIdx < 0) {
                        throw IOException("No audio track found in ${aSrc.displayLabel}")
                    }

                    val rawVideoFmt = vExt.getTrackFormat(videoTrackIdx)
                    val rawAudioFmt = aExt.getTrackFormat(audioTrackIdx)
                    validateMp4CompatibleFormat(rawVideoFmt)
                    validateMp4CompatibleFormat(rawAudioFmt)

                    vExt.selectTrack(videoTrackIdx)
                    aExt.selectTrack(audioTrackIdx)

                    val videoFmt = prepareVideoTrackForMp4Muxer(rawVideoFmt, vExt)
                    val peekAudioSample = peekCurrentExtractorSample(aExt)
                    val preparedAudio = prepareAudioTrackForMp4Muxer(
                        sourceFormat = rawAudioFmt,
                        firstSampleData = peekAudioSample?.first,
                        firstSampleSize = peekAudioSample?.second ?: 0
                    )

                    val videoDurationUs = if (videoFmt.containsKey(MediaFormat.KEY_DURATION)) {
                        videoFmt.getLong(MediaFormat.KEY_DURATION)
                    } else {
                        0L
                    }
                    val audioDurationUs = if (rawAudioFmt.containsKey(MediaFormat.KEY_DURATION)) {
                        rawAudioFmt.getLong(MediaFormat.KEY_DURATION)
                    } else {
                        0L
                    }

                    val sink = sinkFactory(true, true)
                    openedSink = sink
                    muxer = sink.muxer

                    val muxerVideoTrack = sink.muxer.addTrack(videoFmt)
                    val muxerAudioTrack = sink.muxer.addTrack(preparedAudio.format)
                    if (videoFmt.containsKey(MediaFormat.KEY_ROTATION)) {
                        val rotation = videoFmt.getInteger(MediaFormat.KEY_ROTATION)
                        if (rotation != 0) sink.muxer.setOrientationHint(rotation)
                    }
                    sink.muxer.start()
                    muxerStarted = true

                    val totalInputBytes = (vSrc.totalBytes() + aSrc.totalBytes()).coerceAtLeast(1L)
                    val summary = copyDualExtractorSamplesInterleaved(
                        videoExtractor = vExt,
                        audioExtractor = aExt,
                        muxer = sink.muxer,
                        muxerVideoTrackIdx = muxerVideoTrack,
                        muxerAudioTrackIdx = muxerAudioTrack,
                        stripAudioAdtsHeaders = preparedAudio.stripAdtsHeaders,
                        aacFrameDurationUs = preparedAudio.aacFrameDurationUs,
                        totalInputBytes = totalInputBytes,
                        estimatedDurationUs = maxOf(videoDurationUs, audioDurationUs, knownDurationHintUs),
                        clipStartUs = clipStartUs,
                        clipEndUs = clipEndUs,
                        onProgressFraction = onProgressFraction
                    )

                    sink.muxer.stop()
                    muxerStarted = false
                    sink.muxer.release()
                    muxer = null
                    sink.closeOutputAfterMuxerRelease()

                    val (verified, outputBytes) = sink.verifyAction(true, true)
                    sinkVerified = true
                    onProgressFraction?.invoke(1f)
                    val mergedSummary = summary.copy(
                        hasVideo = verified.hasVideo,
                        hasAudio = verified.hasAudio,
                        sampleCount = maxOf(summary.sampleCount, verified.sampleCount),
                        videoSampleCount = maxOf(summary.videoSampleCount, verified.videoSampleCount),
                        audioSampleCount = maxOf(summary.audioSampleCount, verified.audioSampleCount),
                        firstVideoPtsUs = verified.firstVideoPtsUs,
                        firstAudioPtsUs = verified.firstAudioPtsUs
                    )
                    RemuxExecutionResult(
                        summary = mergedSummary,
                        engineTag = sink.engineTag,
                        outputFile = sink.outputFile,
                        outputBytes = outputBytes
                    )
                }
            }
        } finally {
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            runCatching { primaryExtractor?.release() }
            runCatching { secondaryExtractor?.release() }
            runCatching { primaryDataSource?.close() }
            runCatching { secondaryDataSource?.close() }
            if (!sinkVerified) {
                runCatching { openedSink?.abortAction?.invoke() }
            }
        }
    }

    private suspend fun copySingleExtractorSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        sourceVideoTrackIdx: Int,
        sourceAudioTrackIdx: Int,
        muxerVideoTrackIdx: Int,
        muxerAudioTrackIdx: Int,
        stripAudioAdtsHeaders: Boolean,
        aacFrameDurationUs: Long,
        totalInputBytes: Long,
        estimatedDurationUs: Long,
        clipStartUs: Long?,
        clipEndUs: Long?,
        onProgressFraction: ((Float) -> Unit)?
    ): RemuxTrackSummary {
        val coroutineCtx = currentCoroutineContext()
        var buffer = ByteBuffer.allocateDirect(INITIAL_SAMPLE_BUFFER_BYTES)
        val bufferInfo = MediaCodec.BufferInfo()
        val adtsHeaderProbe = ByteArray(9)

        val hasClipping = (clipStartUs != null && clipStartUs > 0L) || (clipEndUs != null && clipEndUs > 0L)
        val effectiveStartUs = (clipStartUs ?: 0L).coerceAtLeast(0L)
        val effectiveEndUs = clipEndUs?.takeIf { it > effectiveStartUs }

        var videoNormalizer: MonotonicTimestampNormalizer? = null
        var audioNormalizer: MonotonicTimestampNormalizer? = null
        var anchorRawPtsUs: Long? = null
        var clipStarted = !hasClipping || effectiveStartUs <= 0L
        var clipBaseOffsetUs: Long? = null

        var packetsWritten = 0L
        var videoSamplesWritten = 0L
        var audioSamplesWritten = 0L
        var firstWrittenVideoPtsUs = -1L
        var firstWrittenAudioPtsUs = -1L
        var bytesWritten = 0L
        var sampleCounter = 0

        if (hasClipping && effectiveStartUs > 0L) {
            runCatching {
                extractor.seekTo(effectiveStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
        }

        while (true) {
            if ((sampleCounter++ and HOT_LOOP_SAMPLE_BITMASK) == 0) {
                coroutineCtx.ensureActive()
            }

            val trackIndex = extractor.sampleTrackIndex
            if (trackIndex < 0) break

            val isVideo = trackIndex == sourceVideoTrackIdx
            val isAudio = trackIndex == sourceAudioTrackIdx
            if (!isVideo && !isAudio) {
                extractor.advance()
                continue
            }

            val rawPtsUs = extractor.sampleTime
            if (rawPtsUs < 0L) {
                extractor.advance()
                continue
            }

            val sampleFlags = extractor.sampleFlags
            val readResult = readSampleIntoResizableBuffer(extractor, buffer)
            buffer = readResult.first
            val sampleSize = readResult.second
            if (sampleSize < 0) break

            val normPtsUs = if (isVideo) {
                val normalizer = videoNormalizer ?: run {
                    val base = resolveLazyTrackBase(anchorRawPtsUs, rawPtsUs)
                    if (anchorRawPtsUs == null) anchorRawPtsUs = base
                    MonotonicTimestampNormalizer(strictMonotonic = false, initialBasePtsUs = base).also {
                        videoNormalizer = it
                    }
                }
                normalizer.normalize(rawPtsUs)
            } else {
                val normalizer = audioNormalizer ?: run {
                    val base = resolveLazyTrackBase(anchorRawPtsUs, rawPtsUs)
                    if (anchorRawPtsUs == null) anchorRawPtsUs = base
                    MonotonicTimestampNormalizer(strictMonotonic = true, initialBasePtsUs = base).also {
                        audioNormalizer = it
                    }
                }
                normalizer.normalize(rawPtsUs)
            }

            if (hasClipping) {
                if (!clipStarted) {
                    val isSyncFrame = (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    val readyForVideo = sourceVideoTrackIdx < 0 || (isVideo && isSyncFrame)
                    if (normPtsUs >= effectiveStartUs && readyForVideo) {
                        clipStarted = true
                        clipBaseOffsetUs = normPtsUs
                    } else {
                        extractor.advance()
                        continue
                    }
                }
                if (effectiveEndUs != null && normPtsUs > effectiveEndUs) {
                    if (sourceVideoTrackIdx < 0 || isVideo) {
                        break
                    } else {
                        extractor.advance()
                        continue
                    }
                }
            }

            val finalPtsUs = if (clipBaseOffsetUs != null) {
                (normPtsUs - clipBaseOffsetUs).coerceAtLeast(0L)
            } else {
                normPtsUs
            }

            val bufferFlags = convertExtractorFlagsToBufferFlags(sampleFlags)
            var currentOutPts = finalPtsUs

            if (isVideo) {
                buffer.position(0)
                buffer.limit(sampleSize)
                bufferInfo.offset = 0
                bufferInfo.size = sampleSize
                bufferInfo.presentationTimeUs = finalPtsUs
                bufferInfo.flags = bufferFlags
                muxer.writeSampleData(muxerVideoTrackIdx, buffer, bufferInfo)
                if (firstWrittenVideoPtsUs < 0L) firstWrittenVideoPtsUs = finalPtsUs
                packetsWritten++
                videoSamplesWritten++
                bytesWritten += sampleSize
            } else {
                val outcome = writeAudioSampleOrSplitAdts(
                    buffer = buffer,
                    sampleSize = sampleSize,
                    rawPtsUs = rawPtsUs,
                    baseOutPtsUs = finalPtsUs,
                    bufferFlags = bufferFlags,
                    stripAudioAdtsHeaders = stripAudioAdtsHeaders,
                    aacFrameDurationUs = aacFrameDurationUs,
                    audioNormalizer = audioNormalizer!!,
                    clipBaseOffsetUs = clipBaseOffsetUs,
                    effectiveEndUs = effectiveEndUs,
                    muxer = muxer,
                    muxerAudioTrackIdx = muxerAudioTrackIdx,
                    bufferInfo = bufferInfo,
                    adtsHeaderProbe = adtsHeaderProbe
                )
                if (firstWrittenAudioPtsUs < 0L && outcome.samplesWritten > 0L) {
                    firstWrittenAudioPtsUs = finalPtsUs
                }
                val prevPackets = packetsWritten
                packetsWritten += outcome.samplesWritten
                audioSamplesWritten += outcome.samplesWritten
                bytesWritten += outcome.bytesWritten
                currentOutPts = outcome.lastPtsUs
                if (onProgressFraction != null &&
                    (prevPackets ushr 8) != (packetsWritten ushr 8)
                ) {
                    val fraction = computeRemuxProgressFraction(
                        bytesWritten = bytesWritten,
                        totalInputBytes = totalInputBytes,
                        currentPtsUs = currentOutPts,
                        estimatedDurationUs = estimatedDurationUs
                    )
                    onProgressFraction.invoke(fraction)
                }
                extractor.advance()
                continue
            }

            if (onProgressFraction != null && (packetsWritten and 0xFFL) == 0L) {
                val fraction = computeRemuxProgressFraction(
                    bytesWritten = bytesWritten,
                    totalInputBytes = totalInputBytes,
                    currentPtsUs = currentOutPts,
                    estimatedDurationUs = estimatedDurationUs
                )
                onProgressFraction.invoke(fraction)
            }

            extractor.advance()
        }

        if (packetsWritten == 0L) {
            throw IOException("Remuxer wrote zero media samples")
        }
        if (sourceVideoTrackIdx >= 0 && videoSamplesWritten == 0L) {
            throw IOException("Remuxer wrote zero video samples for expected video track")
        }
        if (sourceAudioTrackIdx >= 0 && audioSamplesWritten == 0L) {
            throw IOException("Remuxer wrote zero audio samples for expected audio track")
        }

        val finalDurationUs = maxOf(
            videoNormalizer?.highestNormalizedPtsUs ?: 0L,
            audioNormalizer?.highestNormalizedPtsUs ?: 0L
        )
        return RemuxTrackSummary(
            hasVideo = videoSamplesWritten > 0L,
            hasAudio = audioSamplesWritten > 0L,
            sampleCount = packetsWritten,
            durationUs = finalDurationUs,
            videoSampleCount = videoSamplesWritten,
            audioSampleCount = audioSamplesWritten,
            firstVideoPtsUs = firstWrittenVideoPtsUs,
            firstAudioPtsUs = firstWrittenAudioPtsUs
        )
    }

    private suspend fun copyDualExtractorSamplesInterleaved(
        videoExtractor: MediaExtractor,
        audioExtractor: MediaExtractor,
        muxer: MediaMuxer,
        muxerVideoTrackIdx: Int,
        muxerAudioTrackIdx: Int,
        stripAudioAdtsHeaders: Boolean,
        aacFrameDurationUs: Long,
        totalInputBytes: Long,
        estimatedDurationUs: Long,
        clipStartUs: Long?,
        clipEndUs: Long?,
        onProgressFraction: ((Float) -> Unit)?
    ): RemuxTrackSummary {
        val coroutineCtx = currentCoroutineContext()
        val hasClipping = (clipStartUs != null && clipStartUs > 0L) || (clipEndUs != null && clipEndUs > 0L)
        val effectiveStartUs = (clipStartUs ?: 0L).coerceAtLeast(0L)
        val effectiveEndUs = clipEndUs?.takeIf { it > effectiveStartUs }

        if (hasClipping && effectiveStartUs > 0L) {
            runCatching {
                videoExtractor.seekTo(effectiveStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                audioExtractor.seekTo(effectiveStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }
        }

        val videoFirstPts = videoExtractor.sampleTime.takeIf { it >= 0L }
        val audioFirstPts = audioExtractor.sampleTime.takeIf { it >= 0L }
        val (videoBase, audioBase) = MonotonicTimestampNormalizer.computeCommonTimelineBase(
            videoFirstPtsUs = videoFirstPts,
            audioFirstPtsUs = audioFirstPts
        )

        val videoNormalizer = MonotonicTimestampNormalizer(
            strictMonotonic = false,
            initialBasePtsUs = videoBase
        )
        val audioNormalizer = MonotonicTimestampNormalizer(
            strictMonotonic = true,
            initialBasePtsUs = audioBase
        )

        var buffer = ByteBuffer.allocateDirect(INITIAL_SAMPLE_BUFFER_BYTES)
        val bufferInfo = MediaCodec.BufferInfo()
        val adtsHeaderProbe = ByteArray(9)

        var videoDone = videoExtractor.sampleTrackIndex < 0
        var audioDone = audioExtractor.sampleTrackIndex < 0

        var videoLastNormPts = 0L
        var audioLastNormPts = 0L

        var clipBaseOffsetUs: Long? = null
        var clipVideoStarted = !hasClipping || effectiveStartUs <= 0L

        var packetsWritten = 0L
        var videoSamplesWritten = 0L
        var audioSamplesWritten = 0L
        var firstWrittenVideoPtsUs = -1L
        var firstWrittenAudioPtsUs = -1L
        var bytesWritten = 0L
        var sampleCounter = 0

        while (!videoDone || !audioDone) {
            if ((sampleCounter++ and HOT_LOOP_SAMPLE_BITMASK) == 0) {
                coroutineCtx.ensureActive()
            }

            val prevPackets = packetsWritten
            val pickVideo = when {
                videoDone -> false
                audioDone -> true
                else -> videoLastNormPts <= audioLastNormPts
            }

            if (pickVideo) {
                val rawPts = videoExtractor.sampleTime
                if (rawPts < 0L || videoExtractor.sampleTrackIndex < 0) {
                    videoDone = true
                    continue
                }
                val flags = videoExtractor.sampleFlags
                val readResult = readSampleIntoResizableBuffer(videoExtractor, buffer)
                buffer = readResult.first
                val sampleSize = readResult.second
                if (sampleSize < 0) {
                    videoDone = true
                    continue
                }

                val normPts = videoNormalizer.normalize(rawPts)
                videoLastNormPts = normPts

                var shouldWrite = true
                if (hasClipping) {
                    if (!clipVideoStarted) {
                        val isSync = (flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        if (normPts >= effectiveStartUs && isSync) {
                            clipVideoStarted = true
                            clipBaseOffsetUs = normPts
                        } else {
                            shouldWrite = false
                        }
                    }
                    if (effectiveEndUs != null && normPts > effectiveEndUs) {
                        videoDone = true
                        shouldWrite = false
                    }
                }

                if (shouldWrite) {
                    val outPts = if (clipBaseOffsetUs != null) {
                        (normPts - clipBaseOffsetUs).coerceAtLeast(0L)
                    } else {
                        normPts
                    }
                    buffer.position(0)
                    buffer.limit(sampleSize)
                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = outPts
                    bufferInfo.flags = convertExtractorFlagsToBufferFlags(flags)
                    muxer.writeSampleData(muxerVideoTrackIdx, buffer, bufferInfo)
                    if (firstWrittenVideoPtsUs < 0L) firstWrittenVideoPtsUs = outPts
                    packetsWritten++
                    videoSamplesWritten++
                    bytesWritten += sampleSize
                }

                if (!videoExtractor.advance()) {
                    videoDone = true
                }
            } else {
                val rawPts = audioExtractor.sampleTime
                if (rawPts < 0L || audioExtractor.sampleTrackIndex < 0) {
                    audioDone = true
                    continue
                }
                val flags = audioExtractor.sampleFlags
                val readResult = readSampleIntoResizableBuffer(audioExtractor, buffer)
                buffer = readResult.first
                val sampleSize = readResult.second
                if (sampleSize < 0) {
                    audioDone = true
                    continue
                }

                val normPts = audioNormalizer.normalize(rawPts)
                audioLastNormPts = normPts

                var shouldWrite = true
                if (hasClipping) {
                    val clipAnchor = clipBaseOffsetUs ?: effectiveStartUs
                    if (normPts < clipAnchor) {
                        shouldWrite = false
                    } else if (effectiveEndUs != null && normPts > effectiveEndUs) {
                        audioDone = true
                        shouldWrite = false
                    }
                }

                if (shouldWrite) {
                    val outPts = if (clipBaseOffsetUs != null) {
                        (normPts - clipBaseOffsetUs).coerceAtLeast(0L)
                    } else {
                        normPts
                    }
                    val bufferFlags = convertExtractorFlagsToBufferFlags(flags)
                    val outcome = writeAudioSampleOrSplitAdts(
                        buffer = buffer,
                        sampleSize = sampleSize,
                        rawPtsUs = rawPts,
                        baseOutPtsUs = outPts,
                        bufferFlags = bufferFlags,
                        stripAudioAdtsHeaders = stripAudioAdtsHeaders,
                        aacFrameDurationUs = aacFrameDurationUs,
                        audioNormalizer = audioNormalizer,
                        clipBaseOffsetUs = clipBaseOffsetUs,
                        effectiveEndUs = effectiveEndUs,
                        muxer = muxer,
                        muxerAudioTrackIdx = muxerAudioTrackIdx,
                        bufferInfo = bufferInfo,
                        adtsHeaderProbe = adtsHeaderProbe
                    )
                    if (firstWrittenAudioPtsUs < 0L && outcome.samplesWritten > 0L) {
                        firstWrittenAudioPtsUs = outPts
                    }
                    packetsWritten += outcome.samplesWritten
                    audioSamplesWritten += outcome.samplesWritten
                    bytesWritten += outcome.bytesWritten
                    audioLastNormPts = maxOf(audioLastNormPts, audioNormalizer.highestNormalizedPtsUs)
                }

                if (!audioExtractor.advance()) {
                    audioDone = true
                }
            }

            if (onProgressFraction != null &&
                packetsWritten > 0L &&
                ((packetsWritten and 0xFFL) == 0L || (prevPackets ushr 8) != (packetsWritten ushr 8))
            ) {
                val currentPts = maxOf(videoLastNormPts, audioLastNormPts)
                val fraction = computeRemuxProgressFraction(
                    bytesWritten = bytesWritten,
                    totalInputBytes = totalInputBytes,
                    currentPtsUs = currentPts,
                    estimatedDurationUs = estimatedDurationUs
                )
                onProgressFraction.invoke(fraction)
            }
        }

        if (videoSamplesWritten == 0L || audioSamplesWritten == 0L) {
            throw IOException(
                "Dual-track remux incomplete (videoSamples=$videoSamplesWritten, " +
                    "audioSamples=$audioSamplesWritten, packets=$packetsWritten)"
            )
        }

        val finalDurationUs = maxOf(
            videoNormalizer.highestNormalizedPtsUs,
            audioNormalizer.highestNormalizedPtsUs
        )
        AppLog.d(
            TAG,
            "FastStreamRemuxer dual-track selesai: videoSamples=$videoSamplesWritten, " +
                "audioSamples=$audioSamplesWritten, bytes=$bytesWritten, " +
                "durationMs=${finalDurationUs / 1000L}"
        )
        return RemuxTrackSummary(
            hasVideo = true,
            hasAudio = true,
            sampleCount = packetsWritten,
            durationUs = finalDurationUs,
            videoSampleCount = videoSamplesWritten,
            audioSampleCount = audioSamplesWritten,
            firstVideoPtsUs = firstWrittenVideoPtsUs,
            firstAudioPtsUs = firstWrittenAudioPtsUs
        )
    }

    /**
     * Ultra-fast (`<25 ms`) strict post-remux MP4 integrity verification using Android [MediaExtractor].
     * Confirms expected video and/or audio tracks exist with valid MP4 codec configuration (e.g., AAC
     * has valid `csd-0` and `KEY_IS_ADTS != 1`), reads 1-2 samples per expected track to verify physical
     * `mdat` readability without scanning the entire 600 MB file, and checks timeline start alignment.
     */
    fun verifyRemuxedOutput(
        outputFile: File,
        expectVideo: Boolean,
        expectAudio: Boolean
    ): RemuxTrackSummary {
        if (!outputFile.exists() || outputFile.length() <= 0L) {
            throw IOException("Post-remux verification failed: output file is missing or empty")
        }

        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(outputFile.absolutePath)
            verifyExtractorTracks(
                extractor = extractor,
                expectVideo = expectVideo,
                expectAudio = expectAudio
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Ultra-fast (`<25 ms`) strict post-remux MP4 integrity verification directly on an open
     * [FileDescriptor] (e.g., pending `MediaStore.Downloads` entry or SAF custom folder document).
     */
    fun verifyRemuxedOutput(
        fileDescriptor: FileDescriptor,
        expectVideo: Boolean,
        expectAudio: Boolean
    ): RemuxTrackSummary {
        if (!fileDescriptor.valid()) {
            throw IOException("Post-remux verification failed: invalid FileDescriptor")
        }
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(fileDescriptor)
            verifyExtractorTracks(
                extractor = extractor,
                expectVideo = expectVideo,
                expectAudio = expectAudio
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Ultra-fast (`<25 ms`) strict post-remux MP4 integrity verification on a `content://` or
     * `file://` [Uri] via [android.content.ContentResolver.openFileDescriptor].
     */
    fun verifyRemuxedOutput(
        context: Context,
        uri: Uri,
        expectVideo: Boolean,
        expectAudio: Boolean
    ): RemuxTrackSummary {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Post-remux verification failed: unable to open descriptor for $uri")
        return pfd.use {
            val statSize = runCatching { it.statSize }.getOrDefault(-1L)
            if (statSize == 0L) {
                throw IOException("Post-remux verification failed: destination URI is 0 bytes")
            }
            verifyRemuxedOutput(
                fileDescriptor = it.fileDescriptor,
                expectVideo = expectVideo,
                expectAudio = expectAudio
            )
        }
    }

    private fun verifyExtractorTracks(
        extractor: MediaExtractor,
        expectVideo: Boolean,
        expectAudio: Boolean
    ): RemuxTrackSummary {
        val videoTrackIdx = findTrackIndex(extractor, "video/")
        val audioTrackIdx = findTrackIndex(extractor, "audio/")

        if (expectVideo && videoTrackIdx < 0) {
            throw IOException("Post-remux verification failed: output MP4 is missing expected video track")
        }
        if (expectAudio && audioTrackIdx < 0) {
            throw IOException("Post-remux verification failed: output MP4 is missing expected audio track")
        }
        if (videoTrackIdx < 0 && audioTrackIdx < 0) {
            throw IOException("Post-remux verification failed: output MP4 has no video or audio tracks")
        }

        var videoSamples = 0L
        var firstVideoPtsUs = -1L
        var maxVideoPtsUs = 0L
        var videoDurationUs = 0L

        var audioSamples = 0L
        var firstAudioPtsUs = -1L
        var maxAudioPtsUs = 0L
        var audioDurationUs = 0L

        if (audioTrackIdx >= 0) {
            val audioFmt = extractor.getTrackFormat(audioTrackIdx)
            val audioMime = audioFmt.getString(MediaFormat.KEY_MIME)?.lowercase().orEmpty()
            if (audioMime.isEmpty()) {
                throw IOException("Post-remux verification failed: audio track has empty MIME type")
            }
            if (audioMime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                if (isAdtsFormatFlagSet(audioFmt)) {
                    throw IOException("Post-remux verification failed: MP4 AAC track still has KEY_IS_ADTS=1")
                }
                if (!hasValidAacCsd0(audioFmt)) {
                    throw IOException("Post-remux verification failed: MP4 AAC track is missing valid csd-0 AudioSpecificConfig")
                }
            }
            if (audioFmt.containsKey(MediaFormat.KEY_DURATION)) {
                audioDurationUs = audioFmt.getLong(MediaFormat.KEY_DURATION)
            }

            extractor.selectTrack(audioTrackIdx)
            var audioProbeBuf = ByteBuffer.allocateDirect(64 * 1024)
            while (audioSamples < MAX_VERIFY_SAMPLES_PER_TRACK) {
                if (extractor.sampleTrackIndex != audioTrackIdx) break
                val pts = extractor.sampleTime
                val readPair = runCatching {
                    readSampleIntoResizableBuffer(extractor, audioProbeBuf)
                }.getOrElse { audioProbeBuf to -1 }
                audioProbeBuf = readPair.first
                val size = readPair.second
                if (size <= 0) break
                if (pts >= 0L) {
                    if (firstAudioPtsUs < 0L || pts < firstAudioPtsUs) firstAudioPtsUs = pts
                    if (pts > maxAudioPtsUs) maxAudioPtsUs = pts
                }
                audioSamples++
                if (!extractor.advance()) break
            }
            extractor.unselectTrack(audioTrackIdx)

            if (expectAudio && audioSamples <= 0L) {
                throw IOException("Post-remux verification failed: output MP4 audio track has 0 readable samples")
            }
            val audioSpanUs = if (firstAudioPtsUs >= 0L) (maxAudioPtsUs - firstAudioPtsUs) else 0L
            if (expectAudio && audioDurationUs <= 0L && audioSpanUs <= 0L && audioSamples > 1L) {
                throw IOException("Post-remux verification failed: output MP4 audio track has 0 duration")
            }
        }

        if (videoTrackIdx >= 0) {
            val videoFmt = extractor.getTrackFormat(videoTrackIdx)
            val videoMime = videoFmt.getString(MediaFormat.KEY_MIME)?.lowercase().orEmpty()
            if (videoMime.isEmpty()) {
                throw IOException("Post-remux verification failed: video track has empty MIME type")
            }
            if (videoFmt.containsKey(MediaFormat.KEY_DURATION)) {
                videoDurationUs = videoFmt.getLong(MediaFormat.KEY_DURATION)
            }

            extractor.selectTrack(videoTrackIdx)
            extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var videoProbeBuf = ByteBuffer.allocateDirect(INITIAL_SAMPLE_BUFFER_BYTES)
            while (videoSamples < MAX_VERIFY_SAMPLES_PER_TRACK) {
                if (extractor.sampleTrackIndex != videoTrackIdx) break
                val pts = extractor.sampleTime
                val readPair = runCatching {
                    readSampleIntoResizableBuffer(extractor, videoProbeBuf)
                }.getOrElse { videoProbeBuf to -1 }
                videoProbeBuf = readPair.first
                val size = readPair.second
                if (size <= 0) break
                if (pts >= 0L) {
                    if (firstVideoPtsUs < 0L || pts < firstVideoPtsUs) firstVideoPtsUs = pts
                    if (pts > maxVideoPtsUs) maxVideoPtsUs = pts
                }
                videoSamples++
                if (!extractor.advance()) break
            }
            extractor.unselectTrack(videoTrackIdx)

            if (expectVideo && videoSamples <= 0L) {
                throw IOException("Post-remux verification failed: output MP4 video track has 0 readable frames")
            }
        }

        if (expectVideo && expectAudio && firstVideoPtsUs >= 0L && firstAudioPtsUs >= 0L) {
            val avDriftUs = abs(firstAudioPtsUs - firstVideoPtsUs)
            if (firstVideoPtsUs > MAX_VERIFIED_INITIAL_PTS_US ||
                firstAudioPtsUs > MAX_VERIFIED_INITIAL_PTS_US ||
                avDriftUs > MAX_VERIFIED_AV_START_DRIFT_US
            ) {
                throw IOException(
                    "Post-remux verification failed: audio PTS misaligned with video " +
                        "(firstVideoPtsUs=$firstVideoPtsUs, firstAudioPtsUs=$firstAudioPtsUs, driftUs=$avDriftUs)"
                )
            }
        }

        val totalDurationUs = maxOf(videoDurationUs, audioDurationUs, maxVideoPtsUs, maxAudioPtsUs)
        return RemuxTrackSummary(
            hasVideo = videoSamples > 0L,
            hasAudio = audioSamples > 0L,
            sampleCount = videoSamples + audioSamples,
            durationUs = totalDurationUs,
            videoSampleCount = videoSamples,
            audioSampleCount = audioSamples,
            firstVideoPtsUs = firstVideoPtsUs,
            firstAudioPtsUs = firstAudioPtsUs
        )
    }

    /**
     * Parses a 7-byte (no CRC) or 9-byte (with CRC) ISO/IEC 13818-7 ADTS frame header.
     */
    fun parseAdtsHeader(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): AdtsFrameHeader? {
        if (offset < 0 || length < 7 || offset + 7 > data.size) return null
        val b0 = data[offset].toInt() and 0xFF
        val b1 = data[offset + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return null

        val protectionAbsent = (b1 and 0x01) == 1
        val headerLength = if (protectionAbsent) 7 else 9
        if (length < headerLength) return null

        val b2 = data[offset + 2].toInt() and 0xFF
        val b3 = data[offset + 3].toInt() and 0xFF
        val b4 = data[offset + 4].toInt() and 0xFF
        val b5 = data[offset + 5].toInt() and 0xFF

        val profile = (b2 shr 6) and 0x03
        val audioObjectType = profile + 1
        val samplingFreqIndex = (b2 shr 2) and 0x0F
        val channelConfig = ((b2 and 0x01) shl 2) or ((b3 shr 6) and 0x03)
        val frameLength = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 and 0xE0) shr 5)

        if (samplingFreqIndex > 12 || channelConfig == 0 || frameLength < headerLength) {
            return null
        }

        return AdtsFrameHeader(
            headerLength = headerLength,
            frameLength = frameLength,
            audioObjectType = audioObjectType,
            samplingFreqIndex = samplingFreqIndex,
            channelConfig = channelConfig
        )
    }

    /**
     * Builds the 2-byte ISO/IEC 14496-3 AudioSpecificConfig (`csd-0`) required by MP4 `esds` boxes.
     */
    fun buildAacAudioSpecificConfig(
        audioObjectType: Int,
        samplingFreqIndex: Int,
        channelConfig: Int
    ): ByteArray {
        val b0 = (((audioObjectType and 0x1F) shl 3) or ((samplingFreqIndex and 0x0E) shr 1)).toByte()
        val b1 = (((samplingFreqIndex and 0x01) shl 7) or ((channelConfig and 0x0F) shl 3)).toByte()
        return byteArrayOf(b0, b1)
    }

    /**
     * Computes total byte length of consecutive leading ID3v2 tags (including optional 10-byte
     * footers) at the start of [bytes]. Returns `0` if [bytes] does not start with an ID3v2 header.
     */
    fun computeLeadingId3v2Size(bytes: ByteArray, length: Int = bytes.size): Int {
        var offset = 0
        while (offset + 10 <= length) {
            val tagSize = parseSingleId3v2HeaderTotalSize(bytes, offset) ?: break
            if (tagSize <= 0 || offset + tagSize > length) {
                // Header claims more bytes than buffer holds; return its declared span when starting at 0
                return if (offset == 0) tagSize else offset
            }
            offset += tagSize
        }
        return offset
    }

    /**
     * Probes the first bytes of [file] (skipping any leading HLS ID3v2 timestamp tag) to determine
     * whether the segment contains raw ADTS-framed AAC audio.
     */
    fun isRawAdtsAacFile(file: File?): Boolean {
        if (file == null || !file.exists() || file.length() < 7L) return false
        return runCatching {
            BufferedInputStream(FileInputStream(file), 4096).use { input ->
                skipLeadingId3v2Tags(input)
                val probe = ByteArray(9)
                var readTotal = 0
                while (readTotal < 7) {
                    val n = input.read(probe, readTotal, probe.size - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                readTotal >= 7 && parseAdtsHeader(probe, 0, readTotal) != null
            }
        }.getOrDefault(false)
    }

    internal fun prepareAudioTrackForMp4Muxer(
        sourceFormat: MediaFormat,
        firstSampleData: ByteArray?,
        firstSampleSize: Int
    ): PreparedAudioTrack {
        val mime = sourceFormat.getString(MediaFormat.KEY_MIME)?.lowercase().orEmpty()
        if (mime != MediaFormat.MIMETYPE_AUDIO_AAC) {
            return PreparedAudioTrack(format = sourceFormat, stripAdtsHeaders = false)
        }

        val isAdtsFlag = isAdtsFormatFlagSet(sourceFormat)
        val parsedFirstAdts = if (firstSampleData != null && firstSampleSize >= 7) {
            parseAdtsHeader(firstSampleData, 0, minOf(firstSampleSize, firstSampleData.size))
        } else {
            null
        }
        val firstSampleHasAdtsFrames = parsedFirstAdts != null && (
            (parsedFirstAdts.frameLength == firstSampleSize && firstSampleSize > parsedFirstAdts.headerLength) ||
                (parsedFirstAdts.frameLength < firstSampleSize &&
                    firstSampleData != null &&
                    isContiguousMultiFrameAdts(firstSampleData, firstSampleSize))
            )

        val stripAdts = isAdtsFlag || firstSampleHasAdtsFrames
        val existingCsd0 = extractCsd0Bytes(sourceFormat)
        val sampleRateFromFmt = if (sourceFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            sourceFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else {
            parsedFirstAdts?.let { ADTS_SAMPLE_RATES.getOrNull(it.samplingFreqIndex) } ?: 0
        }
        val channelsFromFmt = if (sourceFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            sourceFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else {
            parsedFirstAdts?.channelConfig ?: 0
        }
        val frameDurationUs = if (sampleRateFromFmt > 0) {
            (1_024_000_000L / sampleRateFromFmt).coerceAtLeast(1_000L)
        } else {
            PreparedAudioTrack.DEFAULT_AAC_FRAME_DURATION_US
        }

        val resolvedCsd0: ByteArray = when {
            existingCsd0 != null && existingCsd0.size >= 2 -> existingCsd0
            parsedFirstAdts != null -> buildAacAudioSpecificConfig(
                audioObjectType = parsedFirstAdts.audioObjectType,
                samplingFreqIndex = parsedFirstAdts.samplingFreqIndex,
                channelConfig = parsedFirstAdts.channelConfig
            )
            sampleRateFromFmt > 0 && channelsFromFmt in 1..7 -> {
                val freqIdx = samplingFreqIndexForRate(sampleRateFromFmt)
                if (freqIdx < 0) {
                    throw IOException("Unsupported AAC sample rate for MP4 csd-0 synthesis: $sampleRateFromFmt")
                }
                val profile = if (sourceFormat.containsKey(MediaFormat.KEY_AAC_PROFILE)) {
                    sourceFormat.getInteger(MediaFormat.KEY_AAC_PROFILE).coerceIn(1, 4)
                } else {
                    2 // AAC-LC
                }
                buildAacAudioSpecificConfig(profile, freqIdx, channelsFromFmt)
            }
            else -> throw IOException("AAC audio track is missing valid csd-0 AudioSpecificConfig")
        }

        if (sampleRateFromFmt <= 0 || channelsFromFmt <= 0) {
            throw IOException("AAC audio track is missing valid sampleRate=$sampleRateFromFmt or channels=$channelsFromFmt")
        }

        // Fast path: already clean non-ADTS AAC with valid csd-0
        if (!stripAdts && existingCsd0 != null && existingCsd0.size >= 2) {
            return PreparedAudioTrack(
                format = sourceFormat,
                stripAdtsHeaders = false,
                aacFrameDurationUs = frameDurationUs
            )
        }

        // Rebuild a clean MP4-compliant MediaFormat WITHOUT KEY_IS_ADTS=1 and WITH valid csd-0
        val cleanFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            sampleRateFromFmt,
            channelsFromFmt
        )
        cleanFormat.setByteBuffer("csd-0", ByteBuffer.wrap(resolvedCsd0))
        if (sourceFormat.containsKey(MediaFormat.KEY_AAC_PROFILE)) {
            cleanFormat.setInteger(
                MediaFormat.KEY_AAC_PROFILE,
                sourceFormat.getInteger(MediaFormat.KEY_AAC_PROFILE)
            )
        } else if (parsedFirstAdts != null) {
            cleanFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, parsedFirstAdts.audioObjectType)
        }
        if (sourceFormat.containsKey(MediaFormat.KEY_BIT_RATE)) {
            cleanFormat.setInteger(MediaFormat.KEY_BIT_RATE, sourceFormat.getInteger(MediaFormat.KEY_BIT_RATE))
        }
        if (sourceFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            cleanFormat.setInteger(
                MediaFormat.KEY_MAX_INPUT_SIZE,
                sourceFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            )
        }
        if (sourceFormat.containsKey(MediaFormat.KEY_DURATION)) {
            cleanFormat.setLong(MediaFormat.KEY_DURATION, sourceFormat.getLong(MediaFormat.KEY_DURATION))
        }
        if (sourceFormat.containsKey(MediaFormat.KEY_LANGUAGE)) {
            sourceFormat.getString(MediaFormat.KEY_LANGUAGE)?.let {
                cleanFormat.setString(MediaFormat.KEY_LANGUAGE, it)
            }
        }
        return PreparedAudioTrack(
            format = cleanFormat,
            stripAdtsHeaders = stripAdts,
            aacFrameDurationUs = frameDurationUs
        )
    }

    private data class AudioWriteOutcome(
        val samplesWritten: Long,
        val bytesWritten: Long,
        val lastPtsUs: Long
    )

    /**
     * Writes an audio sample directly to [muxer], stripping 7/9-byte ADTS headers in-place on the
     * direct [ByteBuffer] and seamlessly splitting multi-frame MPEG-TS PES ADTS payloads into
     * individual MP4 AAC access units without falling back to Media3 `Transformer`.
     */
    private fun writeAudioSampleOrSplitAdts(
        buffer: ByteBuffer,
        sampleSize: Int,
        rawPtsUs: Long,
        baseOutPtsUs: Long,
        bufferFlags: Int,
        stripAudioAdtsHeaders: Boolean,
        aacFrameDurationUs: Long,
        audioNormalizer: MonotonicTimestampNormalizer,
        clipBaseOffsetUs: Long?,
        effectiveEndUs: Long?,
        muxer: MediaMuxer,
        muxerAudioTrackIdx: Int,
        bufferInfo: MediaCodec.BufferInfo,
        adtsHeaderProbe: ByteArray
    ): AudioWriteOutcome {
        if (!stripAudioAdtsHeaders || sampleSize < 7) {
            buffer.position(0)
            buffer.limit(sampleSize)
            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = baseOutPtsUs
            bufferInfo.flags = bufferFlags
            muxer.writeSampleData(muxerAudioTrackIdx, buffer, bufferInfo)
            return AudioWriteOutcome(1L, sampleSize.toLong(), baseOutPtsUs)
        }

        val probeLen = minOf(adtsHeaderProbe.size, sampleSize)
        buffer.position(0)
        buffer.limit(probeLen)
        buffer.get(adtsHeaderProbe, 0, probeLen)

        val firstAdts = parseAdtsHeader(adtsHeaderProbe, 0, probeLen)
        if (firstAdts == null ||
            firstAdts.frameLength <= firstAdts.headerLength ||
            firstAdts.frameLength > sampleSize
        ) {
            buffer.position(0)
            buffer.limit(sampleSize)
            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = baseOutPtsUs
            bufferInfo.flags = bufferFlags
            muxer.writeSampleData(muxerAudioTrackIdx, buffer, bufferInfo)
            return AudioWriteOutcome(1L, sampleSize.toLong(), baseOutPtsUs)
        }

        // Fast path: single ADTS frame in sample (zero extra work)
        if (firstAdts.frameLength == sampleSize) {
            val writeOffset = firstAdts.headerLength
            val writeSize = sampleSize - writeOffset
            buffer.position(writeOffset)
            buffer.limit(sampleSize)
            bufferInfo.offset = writeOffset
            bufferInfo.size = writeSize
            bufferInfo.presentationTimeUs = baseOutPtsUs
            bufferInfo.flags = bufferFlags
            muxer.writeSampleData(muxerAudioTrackIdx, buffer, bufferInfo)
            return AudioWriteOutcome(1L, writeSize.toLong(), baseOutPtsUs)
        }

        // Multi-frame ADTS PES payload: split each ADTS frame directly out of `buffer`
        var cursor = 0
        var subCount = 0L
        var payloadBytesTotal = 0L
        var lastPts = baseOutPtsUs

        while (cursor + 7 <= sampleSize) {
            val rem = sampleSize - cursor
            val pLen = minOf(adtsHeaderProbe.size, rem)
            buffer.position(cursor)
            buffer.limit(cursor + pLen)
            buffer.get(adtsHeaderProbe, 0, pLen)
            val hdr = parseAdtsHeader(adtsHeaderProbe, 0, pLen) ?: break
            if (hdr.frameLength <= hdr.headerLength || cursor + hdr.frameLength > sampleSize) break

            val subOutPts = if (subCount == 0L) {
                baseOutPtsUs
            } else {
                val subNorm = audioNormalizer.normalize(rawPtsUs + (subCount * aacFrameDurationUs))
                if (clipBaseOffsetUs != null) {
                    (subNorm - clipBaseOffsetUs).coerceAtLeast(0L)
                } else {
                    subNorm
                }
            }
            if (effectiveEndUs != null && subCount > 0L) {
                val normCheck = if (clipBaseOffsetUs != null) subOutPts + clipBaseOffsetUs else subOutPts
                if (normCheck > effectiveEndUs) break
            }

            val payloadOff = cursor + hdr.headerLength
            val payloadLen = hdr.frameLength - hdr.headerLength
            buffer.position(payloadOff)
            buffer.limit(payloadOff + payloadLen)
            bufferInfo.offset = payloadOff
            bufferInfo.size = payloadLen
            bufferInfo.presentationTimeUs = subOutPts
            bufferInfo.flags = bufferFlags
            muxer.writeSampleData(muxerAudioTrackIdx, buffer, bufferInfo)

            cursor += hdr.frameLength
            subCount++
            payloadBytesTotal += payloadLen
            lastPts = subOutPts
        }

        if (subCount == 0L) {
            buffer.position(0)
            buffer.limit(sampleSize)
            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = baseOutPtsUs
            bufferInfo.flags = bufferFlags
            muxer.writeSampleData(muxerAudioTrackIdx, buffer, bufferInfo)
            return AudioWriteOutcome(1L, sampleSize.toLong(), baseOutPtsUs)
        }

        return AudioWriteOutcome(subCount, payloadBytesTotal, lastPts)
    }

    private fun isContiguousMultiFrameAdts(sampleBytes: ByteArray, fullSampleSize: Int): Boolean {
        val available = minOf(sampleBytes.size, fullSampleSize)
        if (available < 14) return false
        var cursor = 0
        var framesChecked = 0
        while (cursor + 7 <= available) {
            val hdr = parseAdtsHeader(sampleBytes, cursor, available - cursor) ?: return false
            if (hdr.frameLength <= hdr.headerLength) return false
            cursor += hdr.frameLength
            framesChecked++
            if (cursor == fullSampleSize) {
                return framesChecked >= 2
            }
            if (cursor > fullSampleSize) {
                return false
            }
        }
        return framesChecked >= 2
    }

    /**
     * Synthesizes `csd-0` (SPS) and `csd-1` (PPS) from the first Annex-B H.264 access unit when an
     * MPEG-TS stream's [MediaFormat] lacks codec-specific data, keeping video remuxing on the fast path.
     */
    private fun prepareVideoTrackForMp4Muxer(
        sourceFormat: MediaFormat,
        extractor: MediaExtractor
    ): MediaFormat {
        val mime = sourceFormat.getString(MediaFormat.KEY_MIME)?.lowercase().orEmpty()
        if (mime != MediaFormat.MIMETYPE_VIDEO_AVC || sourceFormat.containsKey("csd-0")) {
            return sourceFormat
        }
        val peek = peekCurrentExtractorSample(extractor, maxPeekBytes = 65_536) ?: return sourceFormat
        val spsPps = extractAnnexBAvcSpsPps(peek.first) ?: return sourceFormat
        sourceFormat.setByteBuffer("csd-0", ByteBuffer.wrap(spsPps.first))
        sourceFormat.setByteBuffer("csd-1", ByteBuffer.wrap(spsPps.second))
        return sourceFormat
    }

    private fun extractAnnexBAvcSpsPps(data: ByteArray): Pair<ByteArray, ByteArray>? {
        val startCode4 = byteArrayOf(0, 0, 0, 1)
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        var i = 0
        val len = data.size

        fun findNextStartCode(from: Int): Pair<Int, Int>? {
            var k = from
            while (k + 3 <= len) {
                if (data[k].toInt() == 0 && data[k + 1].toInt() == 0) {
                    if (data[k + 2].toInt() == 1) return k to 3
                    if (k + 4 <= len && data[k + 2].toInt() == 0 && data[k + 3].toInt() == 1) return k to 4
                }
                k++
            }
            return null
        }

        var current = findNextStartCode(0)
        while (current != null && (sps == null || pps == null)) {
            val nalStart = current.first + current.second
            val next = findNextStartCode(nalStart)
            val nalEnd = next?.first ?: len
            if (nalStart < nalEnd) {
                val nalType = data[nalStart].toInt() and 0x1F
                if (nalType == 7 && sps == null) {
                    val out = ByteArrayOutputStream(4 + (nalEnd - nalStart))
                    out.write(startCode4)
                    out.write(data, nalStart, nalEnd - nalStart)
                    sps = out.toByteArray()
                } else if (nalType == 8 && pps == null) {
                    val out = ByteArrayOutputStream(4 + (nalEnd - nalStart))
                    out.write(startCode4)
                    out.write(data, nalStart, nalEnd - nalStart)
                    pps = out.toByteArray()
                }
            }
            current = next
            i++
            if (i > 64) break
        }
        return if (sps != null && pps != null) sps to pps else null
    }

    private fun resolveLazyTrackBase(anchorRawPtsUs: Long?, trackFirstRawPtsUs: Long): Long {
        if (anchorRawPtsUs == null) return trackFirstRawPtsUs
        return if (abs(trackFirstRawPtsUs - anchorRawPtsUs) <= MonotonicTimestampNormalizer.MAX_AV_INITIAL_OFFSET_US) {
            anchorRawPtsUs
        } else {
            trackFirstRawPtsUs
        }
    }

    private fun needsAudioSamplePeek(format: MediaFormat): Boolean {
        val mime = format.getString(MediaFormat.KEY_MIME)?.lowercase().orEmpty()
        return mime == MediaFormat.MIMETYPE_AUDIO_AAC &&
            (isAdtsFormatFlagSet(format) || !hasValidAacCsd0(format))
    }

    private fun peekCurrentExtractorSample(
        extractor: MediaExtractor,
        maxPeekBytes: Int = 16 * 1024
    ): Pair<ByteArray, Int>? {
        if (extractor.sampleTrackIndex < 0) return null
        val reportedSize = runCatching { extractor.sampleSize }.getOrDefault(-1L)
        val cap = when {
            reportedSize in 1L..262_144L -> reportedSize.toInt() + 16
            else -> maxOf(64 * 1024, maxPeekBytes)
        }
        val buf = ByteBuffer.allocateDirect(cap)
        val readSize = runCatching { extractor.readSampleData(buf, 0) }.getOrDefault(-1)
        if (readSize <= 0) return null
        val peekBytes = ByteArray(minOf(readSize, maxPeekBytes))
        buf.position(0)
        buf.limit(readSize)
        buf.get(peekBytes, 0, peekBytes.size)
        return peekBytes to readSize
    }

    private fun peekFirstSampleFromSource(
        source: RemuxInputSource,
        trackIndex: Int
    ): Pair<ByteArray, Int>? {
        val probeExtractor = MediaExtractor()
        var closeable: Closeable? = null
        return try {
            closeable = source.attachToExtractor(probeExtractor)
            probeExtractor.selectTrack(trackIndex)
            peekCurrentExtractorSample(probeExtractor)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { probeExtractor.release() }
            runCatching { closeable?.close() }
        }
    }

    private fun isAdtsFormatFlagSet(format: MediaFormat): Boolean {
        if (!format.containsKey(MediaFormat.KEY_IS_ADTS)) return false
        return runCatching { format.getInteger(MediaFormat.KEY_IS_ADTS) != 0 }.getOrDefault(false)
    }

    private fun hasValidAacCsd0(format: MediaFormat): Boolean {
        val bytes = extractCsd0Bytes(format)
        return bytes != null && bytes.size >= 2
    }

    private fun extractCsd0Bytes(format: MediaFormat): ByteArray? {
        if (!format.containsKey("csd-0")) return null
        val csdBuf = runCatching { format.getByteBuffer("csd-0") }.getOrNull() ?: return null
        val dup = csdBuf.duplicate()
        val remaining = dup.remaining()
        if (remaining <= 0) return null
        val out = ByteArray(remaining)
        dup.get(out)
        return out
    }

    private fun samplingFreqIndexForRate(sampleRate: Int): Int {
        return ADTS_SAMPLE_RATES.indexOf(sampleRate)
    }

    private fun parseSingleId3v2HeaderTotalSize(bytes: ByteArray, offset: Int): Int? {
        if (offset + 10 > bytes.size) return null
        if (bytes[offset] != 0x49.toByte() ||
            bytes[offset + 1] != 0x44.toByte() ||
            bytes[offset + 2] != 0x33.toByte()
        ) {
            return null
        }
        val major = bytes[offset + 3].toInt() and 0xFF
        val rev = bytes[offset + 4].toInt() and 0xFF
        if (major == 0xFF || rev == 0xFF) return null

        val s0 = bytes[offset + 6].toInt() and 0xFF
        val s1 = bytes[offset + 7].toInt() and 0xFF
        val s2 = bytes[offset + 8].toInt() and 0xFF
        val s3 = bytes[offset + 9].toInt() and 0xFF
        if ((s0 and 0x80) != 0 || (s1 and 0x80) != 0 || (s2 and 0x80) != 0 || (s3 and 0x80) != 0) {
            return null
        }

        val payloadSize = (s0 shl 21) or (s1 shl 14) or (s2 shl 7) or s3
        val flags = bytes[offset + 5].toInt() and 0xFF
        val footerSize = if ((flags and 0x10) != 0) 10 else 0
        return 10 + payloadSize + footerSize
    }

    private fun skipLeadingId3v2Tags(input: BufferedInputStream) {
        val header = ByteArray(10)
        while (true) {
            input.mark(16)
            var read = 0
            while (read < 10) {
                val n = input.read(header, read, 10 - read)
                if (n <= 0) break
                read += n
            }
            if (read < 10) {
                input.reset()
                return
            }
            val totalTagSize = parseSingleId3v2HeaderTotalSize(header, 0)
            if (totalTagSize == null) {
                input.reset()
                return
            }
            var remainingToSkip = (totalTagSize - 10).toLong()
            while (remainingToSkip > 0L) {
                val skipped = input.skip(remainingToSkip)
                if (skipped > 0L) {
                    remainingToSkip -= skipped
                } else {
                    if (input.read() == -1) return
                    remainingToSkip -= 1L
                }
            }
        }
    }

    private fun readSampleIntoResizableBuffer(
        extractor: MediaExtractor,
        currentBuffer: ByteBuffer
    ): Pair<ByteBuffer, Int> {
        var buffer = currentBuffer
        val reportedSize = runCatching { extractor.sampleSize }.getOrDefault(-1L)
        if (reportedSize > buffer.capacity() && reportedSize <= MAX_SAMPLE_BUFFER_BYTES) {
            val newCapacity = (reportedSize.toInt() + 65_536).coerceAtMost(MAX_SAMPLE_BUFFER_BYTES)
            buffer = ByteBuffer.allocateDirect(newCapacity)
        }

        while (true) {
            buffer.clear()
            try {
                val size = extractor.readSampleData(buffer, 0)
                if (size >= 0) {
                    buffer.limit(size)
                    buffer.position(0)
                }
                return buffer to size
            } catch (e: IllegalArgumentException) {
                // Buffer too small for large I-frame; grow up to MAX_SAMPLE_BUFFER_BYTES and retry
                val nextCap = (buffer.capacity() * 2).coerceAtMost(MAX_SAMPLE_BUFFER_BYTES)
                if (nextCap <= buffer.capacity()) {
                    throw IOException("Media sample exceeds max buffer capacity ($MAX_SAMPLE_BUFFER_BYTES bytes)", e)
                }
                buffer = ByteBuffer.allocateDirect(nextCap)
            }
        }
    }

    private fun computeRemuxProgressFraction(
        bytesWritten: Long,
        totalInputBytes: Long,
        currentPtsUs: Long,
        estimatedDurationUs: Long
    ): Float {
        val byBytes = (bytesWritten.toDouble() / totalInputBytes.coerceAtLeast(1L).toDouble())
            .toFloat()
            .coerceIn(0f, 0.98f)
        val byDuration = if (estimatedDurationUs > 0L && currentPtsUs > 0L) {
            (currentPtsUs.toDouble() / estimatedDurationUs.toDouble())
                .toFloat()
                .coerceIn(0f, 0.98f)
        } else {
            0f
        }
        return maxOf(byBytes, byDuration).coerceIn(0f, 0.98f)
    }

    private fun findTrackIndex(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix, ignoreCase = true)) {
                return i
            }
        }
        return -1
    }

    private fun validateMp4CompatibleFormat(format: MediaFormat) {
        val mime = format.getString(MediaFormat.KEY_MIME)?.lowercase().orEmpty()
        if (mime.isEmpty()) {
            throw IOException("Media track has missing MIME type")
        }
    }

    private fun convertExtractorFlagsToBufferFlags(extractorFlags: Int): Int {
        var flags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    private suspend fun copyFileToStream(
        source: File,
        output: BufferedOutputStream,
        buffer: ByteArray,
        stripLeadingId3v2: Boolean = false,
        onDeltaBytes: (Long) -> Unit
    ): Long {
        var copiedFromFile = 0L
        BufferedInputStream(FileInputStream(source), COPY_BUFFER_SIZE).use { input ->
            if (stripLeadingId3v2) {
                skipLeadingId3v2Tags(input)
            }
            while (true) {
                currentCoroutineContext().ensureActive()
                val bytesRead = input.read(buffer)
                if (bytesRead == -1) break
                output.write(buffer, 0, bytesRead)
                copiedFromFile += bytesRead
                onDeltaBytes(copiedFromFile)
            }
        }
        return copiedFromFile
    }

    private const val MAX_VERIFIED_INITIAL_PTS_US = 5_000_000L
    private const val MAX_VERIFIED_AV_START_DRIFT_US = 5_000_000L
    private val ADTS_SAMPLE_RATES = intArrayOf(
        96_000, 88_200, 64_000, 48_000, 44_100, 32_000,
        24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350
    )
}
