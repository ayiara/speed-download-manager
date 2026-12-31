package com.sdm.speeddownloadmanager.engine.dash

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.DirectMuxExportRequest
import com.sdm.speeddownloadmanager.engine.ExportedFileInfo
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.StorageSpaceGuard
import com.sdm.speeddownloadmanager.engine.media.FastStreamRemuxer
import com.sdm.speeddownloadmanager.engine.media.RemuxInputSource
import com.sdm.speeddownloadmanager.engine.media.RemuxPerfTelemetry
import com.sdm.speeddownloadmanager.engine.media.RemuxTrackSummary
import com.sdm.speeddownloadmanager.engine.media.ThrottledProgressReporter
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class DashMuxResult(
    val outputFile: File,
    val mimeType: String,
    val fileExtension: String,
    val usedFallback: Boolean = false,
    val fallbackReason: String? = null,
    val directExportedInfo: ExportedFileInfo? = null,
    val directExportedSizeBytes: Long = 0L,
    val engineUsed: String = RemuxPerfTelemetry.ENGINE_FAST_CACHE_COPY
)

interface DashMuxer {
    suspend fun concatenateAndMux(
        taskDir: File,
        videoInitFile: File?,
        videoSegmentFiles: List<File>,
        audioInitFile: File?,
        audioSegmentFiles: List<File>
    ): DashMuxResult

    suspend fun concatenateAndMux(
        taskDir: File,
        videoInitFile: File?,
        videoSegmentFiles: List<File>,
        audioInitFile: File?,
        audioSegmentFiles: List<File>,
        onProgress: ((Int) -> Unit)?
    ): DashMuxResult = concatenateAndMux(
        taskDir = taskDir,
        videoInitFile = videoInitFile,
        videoSegmentFiles = videoSegmentFiles,
        audioInitFile = audioInitFile,
        audioSegmentFiles = audioSegmentFiles
    )

    suspend fun concatenateAndMux(
        taskDir: File,
        videoInitFile: File?,
        videoSegmentFiles: List<File>,
        audioInitFile: File?,
        audioSegmentFiles: List<File>,
        directExportRequest: DirectMuxExportRequest?,
        onProgress: ((Int) -> Unit)?
    ): DashMuxResult = concatenateAndMux(
        taskDir = taskDir,
        videoInitFile = videoInitFile,
        videoSegmentFiles = videoSegmentFiles,
        audioInitFile = audioInitFile,
        audioSegmentFiles = audioSegmentFiles,
        onProgress = onProgress
    )
}

/**
 * Zero-concatenation MPEG-DASH packet-copy remuxer ("Turbo Remux").
 *
 * Reads DASH `init` + `.m4s` segment lists directly via
 * [com.sdm.speeddownloadmanager.engine.media.SegmentedMediaDataSource] (zero intermediate
 * `concat_video.m4v` / `concat_audio.m4a` files on the fast path), muxes via [FastStreamRemuxer]
 * into a temporary `.mp4`/`.m4a` in app-private `cacheDir` (pure kernel `f2fs/ext4` I/O — NEVER
 * passing a `MediaStore` or SAF FUSE `ParcelFileDescriptor` directly to `MediaMuxer`), verifies
 * expected video + audio tracks in `<25 ms`, and bulk-copies into `MediaStore.Downloads`
 * (`IS_PENDING = 1 -> 0`) or SAF with a 4 MB buffer (`FAST_CACHE_COPY`).
 *
 * Lazily concatenates raw segments on demand ONLY if `FastStreamRemuxer` fails and falls back
 * strictly to Media3 [Transformer] transmux-only mode, deleting all temporary cache `.mp4` and
 * scratch files in `finally`.
 */
class DashSegmentMuxer internal constructor(
    private val context: Context,
    private val fastRemuxRunner: (suspend (
        videoSourceFile: File?,
        audioSourceFile: File?,
        outputFile: File,
        onProgressFraction: ((Float) -> Unit)?
    ) -> RemuxTrackSummary)? = null,
    private val outputVerifier: (
        outputFile: File,
        expectVideo: Boolean,
        expectAudio: Boolean
    ) -> RemuxTrackSummary = { out, expectVideo, expectAudio ->
        FastStreamRemuxer.verifyRemuxedOutput(
            outputFile = out,
            expectVideo = expectVideo,
            expectAudio = expectAudio
        )
    },
    private val media3FallbackRunner: (suspend (
        videoFile: File?,
        audioFile: File?,
        outputFile: File,
        onProgressPercent: (Int) -> Unit
    ) -> Unit)? = null
) : DashMuxer {

    constructor(context: Context) : this(
        context = context,
        fastRemuxRunner = null
    )

    override suspend fun concatenateAndMux(
        taskDir: File,
        videoInitFile: File?,
        videoSegmentFiles: List<File>,
        audioInitFile: File?,
        audioSegmentFiles: List<File>
    ): DashMuxResult = concatenateAndMux(
        taskDir = taskDir,
        videoInitFile = videoInitFile,
        videoSegmentFiles = videoSegmentFiles,
        audioInitFile = audioInitFile,
        audioSegmentFiles = audioSegmentFiles,
        directExportRequest = null,
        onProgress = null
    )

    override suspend fun concatenateAndMux(
        taskDir: File,
        videoInitFile: File?,
        videoSegmentFiles: List<File>,
        audioInitFile: File?,
        audioSegmentFiles: List<File>,
        onProgress: ((Int) -> Unit)?
    ): DashMuxResult = concatenateAndMux(
        taskDir = taskDir,
        videoInitFile = videoInitFile,
        videoSegmentFiles = videoSegmentFiles,
        audioInitFile = audioInitFile,
        audioSegmentFiles = audioSegmentFiles,
        directExportRequest = null,
        onProgress = onProgress
    )

    @OptIn(UnstableApi::class)
    override suspend fun concatenateAndMux(
        taskDir: File,
        videoInitFile: File?,
        videoSegmentFiles: List<File>,
        audioInitFile: File?,
        audioSegmentFiles: List<File>,
        directExportRequest: DirectMuxExportRequest?,
        onProgress: ((Int) -> Unit)?
    ): DashMuxResult = withContext(Dispatchers.IO) {
        val mergeTotalStartMs = SystemClock.elapsedRealtime()
        val hasVideo = videoSegmentFiles.isNotEmpty()
        val hasAudio = audioSegmentFiles.isNotEmpty()
        if (!hasVideo && !hasAudio) {
            throw IOException(localizedString(R.string.error_dash_no_segments))
        }

        for (seg in videoSegmentFiles) {
            if (!seg.exists() || seg.length() <= 0L) {
                throw IOException(localizedString(R.string.error_dash_mux_segment_missing, seg.name))
            }
        }
        for (seg in audioSegmentFiles) {
            if (!seg.exists() || seg.length() <= 0L) {
                throw IOException(localizedString(R.string.error_dash_mux_segment_missing, seg.name))
            }
        }

        val validVideoInit = videoInitFile?.takeIf { it.exists() && it.length() > 0L }
        val validAudioInit = audioInitFile?.takeIf { it.exists() && it.length() > 0L }
        val totalSegmentCount = videoSegmentFiles.size + audioSegmentFiles.size

        val totalInputBytes = (validVideoInit?.length() ?: 0L) +
            (validAudioInit?.length() ?: 0L) +
            videoSegmentFiles.sumOf { it.length() } +
            audioSegmentFiles.sumOf { it.length() }

        if (totalInputBytes <= 0L) {
            throw IOException(localizedString(R.string.error_dash_no_segments))
        }

        // Single-pass storage check: zero intermediate concatenation files created on the fast path
        val requiredFreeBytes = totalInputBytes +
            (totalInputBytes / 10L).coerceIn(MIN_STORAGE_HEADROOM_BYTES, MAX_STORAGE_HEADROOM_BYTES)
        val spaceCheckDir = if (directExportRequest != null) context.cacheDir else taskDir
        StorageSpaceGuard.ensureSufficientSpace(context, spaceCheckDir, requiredFreeBytes)

        val progressReporter = ThrottledProgressReporter(
            minIntervalMs = MERGE_PROGRESS_THROTTLE_MS,
            minDeltaPercent = MERGE_PROGRESS_MIN_DELTA_PERCENT,
            onProgress = onProgress
        )
        progressReporter.report(0, force = true)

        val tempVideoFile = if (hasVideo) File(taskDir, TEMP_VIDEO_FILE_NAME) else null
        val tempAudioFile = if (hasAudio) File(taskDir, TEMP_AUDIO_FILE_NAME) else null
        val outputMime = if (hasVideo) "video/mp4" else "audio/mp4"
        val outputExt = if (hasVideo) "mp4" else "m4a"
        val outputFile = if (directExportRequest != null) {
            File(
                FastStreamRemuxer.getRemuxCacheDir(context),
                "dash_${taskDir.name}_${System.nanoTime()}.$outputExt"
            )
        } else {
            File(taskDir, if (hasVideo) OUTPUT_MP4_NAME else OUTPUT_M4A_NAME)
        }

        var muxVerifiedSuccess = false
        var concatAssembled = false

        suspend fun ensureConcatFilesAssembledOnDemand() {
            if (concatAssembled) return
            if (tempVideoFile != null) {
                FastStreamRemuxer.assembleSegmentsToFile(
                    initFile = validVideoInit,
                    segmentFiles = videoSegmentFiles,
                    destinationFile = tempVideoFile,
                    deleteConsumedSegments = false,
                    missingSegmentError = { missing ->
                        localizedString(R.string.error_dash_mux_segment_missing, missing.name)
                    }
                )
            }
            if (tempAudioFile != null) {
                FastStreamRemuxer.assembleSegmentsToFile(
                    initFile = validAudioInit,
                    segmentFiles = audioSegmentFiles,
                    destinationFile = tempAudioFile,
                    deleteConsumedSegments = false,
                    missingSegmentError = { missing ->
                        localizedString(R.string.error_dash_mux_segment_missing, missing.name)
                    }
                )
            }
            concatAssembled = true
        }

        try {
            currentCoroutineContext().ensureActive()

            if (outputFile.exists()) {
                outputFile.delete()
            }

            // Fast Path (0% -> 100% single pass): Zero-concatenation SegmentedMediaDataSource +
            // Direct MediaStore / SAF FileDescriptor MediaMuxer output
            val primaryError: Throwable? = try {
                val fastStartMs = SystemClock.elapsedRealtime()

                if (fastRemuxRunner != null) {
                    fastRemuxRunner.invoke(
                        tempVideoFile,
                        tempAudioFile,
                        outputFile
                    ) { remuxFraction ->
                        progressReporter.reportFraction(remuxFraction)
                    }
                    if (!outputFile.exists() || outputFile.length() <= 0L) {
                        throw IOException(localizedString(R.string.error_dash_mux_empty_output))
                    }
                    val verified = outputVerifier(outputFile, hasVideo, hasAudio)
                    if ((hasVideo && !verified.hasVideo) || (hasAudio && !verified.hasAudio)) {
                        throw IOException(
                            "DASH post-remux verification failed: expected video=$hasVideo/audio=$hasAudio " +
                                "but got video=${verified.hasVideo}/audio=${verified.hasAudio}"
                        )
                    }
                    val remuxMs = (SystemClock.elapsedRealtime() - fastStartMs).coerceAtLeast(0L)
                    val base = DashMuxResult(
                        outputFile = outputFile,
                        mimeType = outputMime,
                        fileExtension = outputExt,
                        usedFallback = false
                    )
                    val completed = completeCacheExportAndLog(
                        baseResult = base,
                        engineTag = RemuxPerfTelemetry.ENGINE_FAST_CACHE_COPY,
                        remuxMs = remuxMs,
                        totalSegmentCount = totalSegmentCount,
                        mergeTotalStartMs = mergeTotalStartMs,
                        directExportRequest = directExportRequest
                    )
                    muxVerifiedSuccess = true
                    progressReporter.complete()
                    return@withContext completed
                }

                val videoSource = if (hasVideo) {
                    RemuxInputSource.SegmentedSource(
                        initFile = validVideoInit,
                        segmentFiles = videoSegmentFiles
                    )
                } else {
                    null
                }
                val audioSource = if (hasAudio) {
                    RemuxInputSource.SegmentedSource(
                        initFile = validAudioInit,
                        segmentFiles = audioSegmentFiles
                    )
                } else {
                    null
                }

                val remuxProgressScale = if (directExportRequest != null) 0.90f else 1.0f
                val execResult = FastStreamRemuxer.remuxSourcesToCacheFile(
                    videoSource = videoSource,
                    audioSource = audioSource,
                    defaultOutputFile = outputFile,
                    onProgressFraction = { remuxFraction ->
                        progressReporter.reportFraction(remuxFraction * remuxProgressScale)
                    }
                )

                val verified = execResult.summary
                if ((hasVideo && !verified.hasVideo) || (hasAudio && !verified.hasAudio)) {
                    throw IOException(
                        "DASH post-remux verification failed: expected video=$hasVideo/audio=$hasAudio " +
                            "but got video=${verified.hasVideo}/audio=${verified.hasAudio}"
                    )
                }

                val remuxMs = (SystemClock.elapsedRealtime() - fastStartMs).coerceAtLeast(0L)
                val cacheFile = execResult.outputFile ?: outputFile
                if (!cacheFile.exists() || cacheFile.length() <= 0L) {
                    throw IOException(localizedString(R.string.error_dash_mux_empty_output))
                }
                if (directExportRequest != null) {
                    progressReporter.report(92)
                }
                val engineUsed = execResult.engineTag
                val base = DashMuxResult(
                    outputFile = cacheFile,
                    mimeType = outputMime,
                    fileExtension = outputExt,
                    usedFallback = false,
                    engineUsed = engineUsed
                )
                val completed = completeCacheExportAndLog(
                    baseResult = base,
                    engineTag = engineUsed,
                    remuxMs = remuxMs,
                    totalSegmentCount = totalSegmentCount,
                    mergeTotalStartMs = mergeTotalStartMs,
                    directExportRequest = directExportRequest
                )
                muxVerifiedSuccess = true
                progressReporter.complete()
                return@withContext completed
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                runCatching { if (outputFile.exists()) outputFile.delete() }
                StorageSpaceGuard.rethrowIfNoSpace(context, t)
                AppLog.w(
                    DEBUG_TAG,
                    "FastStreamRemuxer failed or failed audio verification on DASH " +
                        "(${t.javaClass.simpleName}: ${t.message}); assembling concat files lazily for Media3 transmux fallback",
                    t
                )
                t
            }

            // Fallback A: Lazily concatenate raw segments ONLY on fallback, then run Media3 transmux-only
            val fallbackStartMs = SystemClock.elapsedRealtime()
            val secondaryError: Throwable? = try {
                ensureConcatFilesAssembledOnDemand()
                val progressMapper: (Int) -> Unit = { media3Pct ->
                    progressReporter.report(media3Pct.coerceIn(0, 99))
                }
                val customRunner = media3FallbackRunner
                if (customRunner != null) {
                    customRunner(tempVideoFile, tempAudioFile, outputFile, progressMapper)
                } else {
                    runStrictMedia3Transmux(
                        videoFile = tempVideoFile,
                        audioFile = tempAudioFile,
                        outputFile = outputFile,
                        onProgressPercent = progressMapper
                    )
                }
                if (!outputFile.exists() || outputFile.length() <= 0L) {
                    throw IOException(localizedString(R.string.error_dash_mux_empty_output))
                }
                val verified = outputVerifier(outputFile, hasVideo, hasAudio)
                if ((hasVideo && !verified.hasVideo) || (hasAudio && !verified.hasAudio)) {
                    throw IOException(
                        "DASH Media3 transmux verification failed: expected video=$hasVideo/audio=$hasAudio " +
                            "but got video=${verified.hasVideo}/audio=${verified.hasAudio}"
                    )
                }
                val remuxMs = (SystemClock.elapsedRealtime() - fallbackStartMs).coerceAtLeast(0L)
                val base = DashMuxResult(
                    outputFile = outputFile,
                    mimeType = outputMime,
                    fileExtension = outputExt,
                    usedFallback = false,
                    engineUsed = RemuxPerfTelemetry.ENGINE_MEDIA3_FALLBACK
                )
                val completed = completeCacheExportAndLog(
                    baseResult = base,
                    engineTag = RemuxPerfTelemetry.ENGINE_MEDIA3_FALLBACK,
                    remuxMs = remuxMs,
                    totalSegmentCount = totalSegmentCount,
                    mergeTotalStartMs = mergeTotalStartMs,
                    directExportRequest = directExportRequest
                )
                muxVerifiedSuccess = true
                progressReporter.complete()
                return@withContext completed
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                runCatching { if (outputFile.exists()) outputFile.delete() }
                StorageSpaceGuard.rethrowIfNoSpace(context, t)
                t
            }

            val rootFailure = secondaryError ?: primaryError
                ?: IOException(localizedString(R.string.error_dash_mux_empty_output))
            val reason = "${rootFailure.javaClass.simpleName}: ${rootFailure.message}"

            if (tempVideoFile != null && tempAudioFile != null) {
                AppLog.e(
                    DEBUG_TAG,
                    "DASH dual-track remux failed permanently ($reason). Refusing silent video fallback.",
                    rootFailure
                )
                throw NonRetryableDownloadException(
                    localizedString(R.string.error_dash_dual_track_mux_failed, reason)
                )
            }

            // Single-track concatenated fMP4 (init + segments) is directly playable
            val rawStartMs = SystemClock.elapsedRealtime()
            ensureConcatFilesAssembledOnDemand()
            val singleSource = tempVideoFile ?: tempAudioFile!!
            AppLog.w(
                DEBUG_TAG,
                "DASH single-track remux failed ($reason). Using concatenated fMP4 fallback."
            )
            if (!singleSource.renameTo(outputFile)) {
                singleSource.copyTo(outputFile, overwrite = true)
            }
            val rawRemuxMs = (SystemClock.elapsedRealtime() - rawStartMs).coerceAtLeast(0L)
            val rawBase = DashMuxResult(
                outputFile = outputFile,
                mimeType = outputMime,
                fileExtension = outputExt,
                usedFallback = true,
                fallbackReason = reason,
                engineUsed = RemuxPerfTelemetry.ENGINE_MEDIA3_FALLBACK
            )
            val completedRaw = completeCacheExportAndLog(
                baseResult = rawBase,
                engineTag = RemuxPerfTelemetry.ENGINE_MEDIA3_FALLBACK,
                remuxMs = rawRemuxMs,
                totalSegmentCount = totalSegmentCount,
                mergeTotalStartMs = mergeTotalStartMs,
                directExportRequest = directExportRequest
            )
            muxVerifiedSuccess = true
            progressReporter.complete()
            completedRaw
        } catch (ce: CancellationException) {
            runCatching { if (outputFile.exists()) outputFile.delete() }
            throw ce
        } catch (e: Throwable) {
            runCatching { if (outputFile.exists()) outputFile.delete() }
            StorageSpaceGuard.rethrowIfNoSpace(context, e)
            throw e
        } finally {
            if (directExportRequest != null || !muxVerifiedSuccess) {
                runCatching { if (outputFile.exists()) outputFile.delete() }
            }
            runCatching { if (tempVideoFile != null && tempVideoFile.exists()) tempVideoFile.delete() }
            runCatching { if (tempAudioFile != null && tempAudioFile.exists()) tempAudioFile.delete() }
            if (muxVerifiedSuccess) {
                for (seg in videoSegmentFiles) {
                    runCatching { if (seg.exists()) seg.delete() }
                }
                for (seg in audioSegmentFiles) {
                    runCatching { if (seg.exists()) seg.delete() }
                }
                runCatching { if (validVideoInit != null && validVideoInit.exists()) validVideoInit.delete() }
                runCatching { if (validAudioInit != null && validAudioInit.exists()) validAudioInit.delete() }
            }
        }
    }

    private suspend fun completeCacheExportAndLog(
        baseResult: DashMuxResult,
        engineTag: String,
        remuxMs: Long,
        totalSegmentCount: Int,
        mergeTotalStartMs: Long,
        directExportRequest: DirectMuxExportRequest?
    ): DashMuxResult {
        val outputBytes = baseResult.outputFile.length()
        if (directExportRequest == null) {
            val totalMs = (SystemClock.elapsedRealtime() - mergeTotalStartMs).coerceAtLeast(0L)
            RemuxPerfTelemetry.logCompletion(
                engine = engineTag,
                segments = totalSegmentCount,
                outputBytes = outputBytes,
                remuxMs = remuxMs,
                exportMs = 0L,
                totalMs = totalMs
            )
            return baseResult.copy(engineUsed = engineTag)
        }

        val exportStartMs = SystemClock.elapsedRealtime()
        val finalName = directExportRequest.resolveFileName(
            directExportRequest.rawFileName,
            baseResult.fileExtension
        )
        val exportedInfo = directExportRequest.fileExporter.exportToPublicDownloads(
            context = context,
            tempFile = baseResult.outputFile,
            fileName = finalName,
            mimeType = baseResult.mimeType,
            targetSubdir = directExportRequest.targetSubdir,
            groupTitle = directExportRequest.groupTitle
        )
        val exportMs = (SystemClock.elapsedRealtime() - exportStartMs).coerceAtLeast(0L)
        val totalMs = (SystemClock.elapsedRealtime() - mergeTotalStartMs).coerceAtLeast(0L)
        RemuxPerfTelemetry.logCompletion(
            engine = engineTag,
            segments = totalSegmentCount,
            outputBytes = outputBytes,
            remuxMs = remuxMs,
            exportMs = exportMs,
            totalMs = totalMs
        )
        return baseResult.copy(
            directExportedInfo = exportedInfo,
            directExportedSizeBytes = outputBytes,
            engineUsed = engineTag
        )
    }

    @OptIn(UnstableApi::class)
    private suspend fun runStrictMedia3Transmux(
        videoFile: File?,
        audioFile: File?,
        outputFile: File,
        onProgressPercent: (Int) -> Unit
    ): ExportResult = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            val settled = AtomicBoolean(false)
            val mainHandler = Handler(Looper.getMainLooper())
            val progressHolder = ProgressHolder()
            lateinit var transformer: Transformer
            lateinit var pollRunnable: Runnable

            var lastObservedProgress = -1
            var lastObservedOutputBytes = -1L
            var lastAdvanceAtMs = SystemClock.elapsedRealtime()

            fun stopPolling() {
                mainHandler.removeCallbacks(pollRunnable)
            }

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (!settled.compareAndSet(false, true)) return
                    stopPolling()
                    AppLog.d(
                        DEBUG_TAG,
                        "Media3 strict transmux completed -> ${outputFile.name} " +
                            "(size=${exportResult.fileSizeBytes}, durationMs=${exportResult.approximateDurationMs})"
                    )
                    if (continuation.isActive) {
                        continuation.resume(exportResult)
                    }
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    if (!settled.compareAndSet(false, true)) return
                    stopPolling()
                    AppLog.e(
                        DEBUG_TAG,
                        "Media3 strict transmux error (code=${exportException.errorCodeName}): ${exportException.message}",
                        exportException
                    )
                    if (continuation.isActive) {
                        continuation.resumeWithException(exportException)
                    }
                }
            }

            transformer = Transformer.Builder(context.applicationContext)
                .addListener(listener)
                .build()

            pollRunnable = Runnable {
                if (settled.get()) return@Runnable
                val state = runCatching { transformer.getProgress(progressHolder) }
                    .getOrDefault(Transformer.PROGRESS_STATE_UNAVAILABLE)
                val now = SystemClock.elapsedRealtime()
                val currentBytes = if (outputFile.exists()) outputFile.length() else 0L

                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    val pct = progressHolder.progress.coerceIn(0, 100)
                    if (pct > lastObservedProgress) {
                        lastObservedProgress = pct
                        lastAdvanceAtMs = now
                        onProgressPercent(pct)
                    }
                }
                if (currentBytes > lastObservedOutputBytes) {
                    lastObservedOutputBytes = currentBytes
                    lastAdvanceAtMs = now
                }

                if ((now - lastAdvanceAtMs) >= MEDIA3_STALL_WATCHDOG_MS) {
                    if (settled.compareAndSet(false, true)) {
                        runCatching { transformer.cancel() }
                        runCatching { if (outputFile.exists()) outputFile.delete() }
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                IOException(localizedString(R.string.error_merge_stalled))
                            )
                        }
                    }
                    return@Runnable
                }
                mainHandler.postDelayed(pollRunnable, MEDIA3_PROGRESS_POLL_INTERVAL_MS)
            }

            val composition = when {
                videoFile != null && audioFile != null -> {
                    val videoEdited = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(videoFile)))
                        .setRemoveAudio(true)
                        .build()
                    val audioEdited = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(audioFile)))
                        .setRemoveVideo(true)
                        .build()
                    Composition.Builder(
                        EditedMediaItemSequence.withVideoFrom(listOf(videoEdited)),
                        EditedMediaItemSequence.withAudioFrom(listOf(audioEdited))
                    )
                        .setTransmuxVideo(true)
                        .setTransmuxAudio(true)
                        .build()
                }
                videoFile != null -> {
                    val edited = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(videoFile))).build()
                    Composition.Builder(EditedMediaItemSequence.withVideoFrom(listOf(edited)))
                        .setTransmuxVideo(true)
                        .setTransmuxAudio(true)
                        .build()
                }
                else -> {
                    val edited = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(audioFile!!))).build()
                    Composition.Builder(EditedMediaItemSequence.withAudioFrom(listOf(edited)))
                        .setTransmuxVideo(true)
                        .setTransmuxAudio(true)
                        .build()
                }
            }

            continuation.invokeOnCancellation {
                if (settled.compareAndSet(false, true)) {
                    val cancelOnMain = Runnable {
                        stopPolling()
                        runCatching { transformer.cancel() }
                        runCatching { if (outputFile.exists()) outputFile.delete() }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        cancelOnMain.run()
                    } else {
                        mainHandler.post(cancelOnMain)
                    }
                }
            }

            try {
                transformer.start(composition, outputFile.absolutePath)
                mainHandler.postDelayed(pollRunnable, MEDIA3_PROGRESS_POLL_INTERVAL_MS)
            } catch (e: Throwable) {
                if (settled.compareAndSet(false, true)) {
                    stopPolling()
                    runCatching { if (outputFile.exists()) outputFile.delete() }
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }
            }
        }
    }

    private fun localizedString(@StringRes resId: Int, vararg args: Any): String {
        val localized = LocaleHelper.localizedContext(context.applicationContext)
        return if (args.isEmpty()) localized.getString(resId) else localized.getString(resId, *args)
    }

    companion object {
        private const val DEBUG_TAG = "SDM_DASH"
        private const val MERGE_PROGRESS_THROTTLE_MS = 280L
        private const val MERGE_PROGRESS_MIN_DELTA_PERCENT = 4
        private const val MIN_STORAGE_HEADROOM_BYTES = 16L * 1024L * 1024L
        private const val MAX_STORAGE_HEADROOM_BYTES = 64L * 1024L * 1024L
        private const val MEDIA3_PROGRESS_POLL_INTERVAL_MS = 250L
        private const val MEDIA3_STALL_WATCHDOG_MS = 30_000L
        private const val TEMP_VIDEO_FILE_NAME = "concat_video.m4v"
        private const val TEMP_AUDIO_FILE_NAME = "concat_audio.m4a"
        private const val OUTPUT_MP4_NAME = "output_final.mp4"
        private const val OUTPUT_M4A_NAME = "output_final.m4a"
    }
}
