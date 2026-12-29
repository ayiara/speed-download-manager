package com.sdm.speeddownloadmanager.engine.hls

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil

data class HlsLocalSegment(
    val file: File,
    val durationSeconds: Double
)

data class HlsMuxResult(
    val outputFile: File,
    val mimeType: String,
    val fileExtension: String,
    val usedFallback: Boolean,
    val fallbackReason: String? = null,
    val directExportedInfo: ExportedFileInfo? = null,
    val directExportedSizeBytes: Long = 0L,
    val engineUsed: String = RemuxPerfTelemetry.ENGINE_FAST_CACHE_COPY
)

interface HlsMuxer {
    suspend fun mergeAndRemux(
        taskDir: File,
        initSegmentFile: File?,
        videoSegments: List<HlsLocalSegment>,
        audioInitSegmentFile: File? = null,
        audioSegments: List<HlsLocalSegment> = emptyList(),
        clipStartMs: Long? = null,
        clipEndMs: Long? = null,
        onProgress: ((Int) -> Unit)? = null
    ): HlsMuxResult

    suspend fun mergeAndRemux(
        taskDir: File,
        initSegmentFile: File?,
        videoSegments: List<HlsLocalSegment>,
        audioInitSegmentFile: File? = null,
        audioSegments: List<HlsLocalSegment> = emptyList(),
        clipStartMs: Long? = null,
        clipEndMs: Long? = null,
        directExportRequest: DirectMuxExportRequest?,
        onProgress: ((Int) -> Unit)? = null
    ): HlsMuxResult = mergeAndRemux(
        taskDir = taskDir,
        initSegmentFile = initSegmentFile,
        videoSegments = videoSegments,
        audioInitSegmentFile = audioInitSegmentFile,
        audioSegments = audioSegments,
        clipStartMs = clipStartMs,
        clipEndMs = clipEndMs,
        onProgress = onProgress
    )
}

/**
 * High-speed, zero-concatenation HLS segment packet-copy remuxer ("Turbo Remux").
 *
 * 1. Verifies sufficient free storage before touching disk (`1x` output + headroom).
 * 2. Reads raw downloaded segments + `#EXT-X-MAP` init files directly in-place via
 *    [com.sdm.speeddownloadmanager.engine.media.SegmentedMediaDataSource] (zero intermediate
 *    600 MB `.ts`/`.m4s` concatenation files on disk).
 * 3. Muxes via [FastStreamRemuxer] into a temporary `.mp4`/`.m4a` in app-private `cacheDir`
 *    (pure kernel `f2fs/ext4` I/O — NEVER passing a `MediaStore` or SAF FUSE `ParcelFileDescriptor`
 *    directly to `MediaMuxer`), verifies expected video + audio tracks in `<25 ms`, and then
 *    bulk-copies into `MediaStore.Downloads` (`IS_PENDING = 1 -> 0`) or SAF using a 4 MB buffer
 *    (`FAST_CACHE_COPY`).
 * 4. Keeps raw segments intact until verification + export succeed; if `FastStreamRemuxer` fails,
 *    falls back strictly to Media3 [Transformer] transmux-only mode (concatenating raw segments
 *    lazily on demand only if playlist transmux also fails), and deletes all temporary cache `.mp4`
 *    and scratch artifacts in `finally`.
 */
class HlsSegmentMuxer internal constructor(
    private val context: Context,
    private val fastRemuxRunner: (suspend (
        videoSourceFile: File?,
        audioSourceFile: File?,
        outputFile: File,
        clipStartUs: Long?,
        clipEndUs: Long?,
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
    private val media3PlaylistFallbackRunner: (suspend (
        playlistFile: File,
        outputFile: File,
        clipStartMs: Long?,
        clipEndMs: Long?,
        onProgressPercent: (Int) -> Unit
    ) -> Unit)? = null,
    private val media3ConcatFallbackRunner: (suspend (
        videoFile: File,
        audioFile: File?,
        outputFile: File,
        clipStartMs: Long?,
        clipEndMs: Long?,
        onProgressPercent: (Int) -> Unit
    ) -> Unit)? = null
) : HlsMuxer {

    constructor(context: Context) : this(
        context = context,
        fastRemuxRunner = null
    )

    override suspend fun mergeAndRemux(
        taskDir: File,
        initSegmentFile: File?,
        videoSegments: List<HlsLocalSegment>,
        audioInitSegmentFile: File?,
        audioSegments: List<HlsLocalSegment>,
        clipStartMs: Long?,
        clipEndMs: Long?,
        onProgress: ((Int) -> Unit)?
    ): HlsMuxResult = mergeAndRemux(
        taskDir = taskDir,
        initSegmentFile = initSegmentFile,
        videoSegments = videoSegments,
        audioInitSegmentFile = audioInitSegmentFile,
        audioSegments = audioSegments,
        clipStartMs = clipStartMs,
        clipEndMs = clipEndMs,
        directExportRequest = null,
        onProgress = onProgress
    )

    @OptIn(UnstableApi::class)
    override suspend fun mergeAndRemux(
        taskDir: File,
        initSegmentFile: File?,
        videoSegments: List<HlsLocalSegment>,
        audioInitSegmentFile: File?,
        audioSegments: List<HlsLocalSegment>,
        clipStartMs: Long?,
        clipEndMs: Long?,
        directExportRequest: DirectMuxExportRequest?,
        onProgress: ((Int) -> Unit)?
    ): HlsMuxResult = withContext(Dispatchers.IO) {
        val mergeTotalStartMs = SystemClock.elapsedRealtime()
        if (videoSegments.isEmpty()) {
            throw IOException(localizedString(R.string.error_hls_mux_no_segments))
        }

        val validVideoInit = initSegmentFile?.takeIf { it.exists() && it.length() > 0L }
        val validAudioInit = audioInitSegmentFile?.takeIf { it.exists() && it.length() > 0L }
        val hasSeparateAudio = audioSegments.isNotEmpty()
        val firstVideoFile = videoSegments.first().file
        val firstAudioFile = audioSegments.firstOrNull()?.file

        val isVideoFmp4 = validVideoInit != null ||
            firstVideoFile.name.endsWith(".m4s", ignoreCase = true) ||
            firstVideoFile.name.endsWith(".mp4", ignoreCase = true) ||
            firstVideoFile.name.endsWith(".m4v", ignoreCase = true) ||
            firstVideoFile.name.endsWith(".m4a", ignoreCase = true)
        val isVideoAac = !isVideoFmp4 && (
            firstVideoFile.name.endsWith(".aac", ignoreCase = true) ||
                FastStreamRemuxer.isRawAdtsAacFile(firstVideoFile)
            )
        val isAudioFmp4 = validAudioInit != null ||
            firstAudioFile?.name?.endsWith(".m4s", ignoreCase = true) == true ||
            firstAudioFile?.name?.endsWith(".m4a", ignoreCase = true) == true ||
            firstAudioFile?.name?.endsWith(".mp4", ignoreCase = true) == true
        val isAudioAac = hasSeparateAudio && !isAudioFmp4 && (
            firstAudioFile?.name?.endsWith(".aac", ignoreCase = true) == true ||
                FastStreamRemuxer.isRawAdtsAacFile(firstAudioFile)
            )

        val videoFiles = videoSegments.map { it.file }
        val audioFiles = audioSegments.map { it.file }

        for (seg in videoFiles) {
            if (!seg.exists() || seg.length() <= 0L) {
                throw IOException(localizedString(R.string.error_hls_mux_segment_missing, seg.name))
            }
        }
        for (seg in audioFiles) {
            if (!seg.exists() || seg.length() <= 0L) {
                throw IOException(localizedString(R.string.error_hls_mux_segment_missing, seg.name))
            }
        }

        val totalSegmentCount = videoFiles.size + audioFiles.size
        val totalInputBytes = (validVideoInit?.length() ?: 0L) +
            (validAudioInit?.length() ?: 0L) +
            videoFiles.sumOf { it.length() } +
            audioFiles.sumOf { it.length() }

        if (totalInputBytes <= 0L) {
            throw IOException(localizedString(R.string.error_hls_mux_no_segments))
        }

        val knownDurationHintUs = (
            videoSegments.sumOf { it.durationSeconds.coerceAtLeast(0.0) } * 1_000_000.0
            ).toLong().coerceAtLeast(0L)

        // Single-pass storage check: zero intermediate concatenation files are created on the fast path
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

        val videoConcatExt = when {
            isVideoFmp4 -> "m4v"
            isVideoAac -> "aac"
            else -> "ts"
        }
        val audioConcatExt = when {
            isAudioFmp4 -> "m4a"
            isAudioAac -> "aac"
            else -> "ts"
        }

        val tempVideoFile = File(taskDir, "concat_video.$videoConcatExt")
        val tempAudioFile = if (hasSeparateAudio) File(taskDir, "concat_audio.$audioConcatExt") else null
        val cacheStamp = System.nanoTime()
        val outputMp4File = if (directExportRequest != null) {
            File(FastStreamRemuxer.getRemuxCacheDir(context), "hls_${taskDir.name}_$cacheStamp.mp4")
        } else {
            File(taskDir, OUTPUT_MP4_NAME)
        }
        val outputM4aFile = if (directExportRequest != null) {
            File(FastStreamRemuxer.getRemuxCacheDir(context), "hls_${taskDir.name}_$cacheStamp.m4a")
        } else {
            File(taskDir, OUTPUT_M4A_NAME)
        }
        var rawFallbackFile: File? = null
        val generatedPlaylists = mutableListOf<File>()

        val clipStartUs = clipStartMs?.takeIf { it > 0L }?.times(1_000L)
        val clipEndUs = clipEndMs?.takeIf { it > 0L }?.times(1_000L)

        var muxVerifiedSuccess = false
        var concatFilesAssembled = false

        suspend fun ensureConcatFilesAssembledOnDemand() {
            if (concatFilesAssembled) return
            FastStreamRemuxer.assembleSegmentsToFile(
                initFile = validVideoInit,
                segmentFiles = videoFiles,
                destinationFile = tempVideoFile,
                deleteConsumedSegments = false,
                stripLeadingId3v2 = isVideoAac,
                missingSegmentError = { missing ->
                    localizedString(R.string.error_hls_mux_segment_missing, missing.name)
                }
            )
            if (tempAudioFile != null) {
                FastStreamRemuxer.assembleSegmentsToFile(
                    initFile = validAudioInit,
                    segmentFiles = audioFiles,
                    destinationFile = tempAudioFile,
                    deleteConsumedSegments = false,
                    stripLeadingId3v2 = isAudioAac,
                    missingSegmentError = { missing ->
                        localizedString(R.string.error_hls_mux_segment_missing, missing.name)
                    }
                )
            }
            concatFilesAssembled = true
        }

        try {
            currentCoroutineContext().ensureActive()

            if (outputMp4File.exists()) outputMp4File.delete()
            if (outputM4aFile.exists()) outputM4aFile.delete()

            // Fast Path (0% -> 100% single pass): Zero-concatenation SegmentedMediaDataSource +
            // Direct MediaStore / SAF FileDescriptor MediaMuxer output
            val primaryError: Throwable? = try {
                val fastStartMs = SystemClock.elapsedRealtime()

                if (fastRemuxRunner != null) {
                    val summary = fastRemuxRunner.invoke(
                        tempVideoFile,
                        tempAudioFile,
                        outputMp4File,
                        clipStartUs,
                        clipEndUs
                    ) { remuxFraction ->
                        progressReporter.reportFraction(remuxFraction)
                    }
                    if (!outputMp4File.exists() || outputMp4File.length() <= 0L) {
                        throw IOException(localizedString(R.string.error_hls_mux_empty_output))
                    }
                    val verified = outputVerifier(
                        outputMp4File,
                        hasSeparateAudio || summary.hasVideo,
                        hasSeparateAudio || summary.hasAudio
                    )
                    if (hasSeparateAudio && (!verified.hasVideo || !verified.hasAudio)) {
                        throw IOException(
                            "Post-remux verification failed: expected video+audio but got " +
                                "hasVideo=${verified.hasVideo}, hasAudio=${verified.hasAudio}"
                        )
                    }
                    val remuxMs = (SystemClock.elapsedRealtime() - fastStartMs).coerceAtLeast(0L)
                    val baseResult = finalizeVerifiedOutput(
                        outputMp4File = outputMp4File,
                        outputM4aFile = outputM4aFile,
                        verified = verified
                    )
                    val completed = completeCacheExportAndLog(
                        baseResult = baseResult,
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

                val videoSource = RemuxInputSource.SegmentedSource(
                    initFile = validVideoInit,
                    segmentFiles = videoFiles,
                    stripLeadingId3v2 = isVideoAac
                )
                val audioSource = if (hasSeparateAudio) {
                    RemuxInputSource.SegmentedSource(
                        initFile = validAudioInit,
                        segmentFiles = audioFiles,
                        stripLeadingId3v2 = isAudioAac
                    )
                } else {
                    null
                }

                var chosenMime = "video/mp4"
                var chosenExt = "mp4"

                val remuxProgressScale = if (directExportRequest != null) 0.90f else 1.0f
                val execResult = FastStreamRemuxer.remuxSourcesToCacheFile(
                    videoSource = videoSource,
                    audioSource = audioSource,
                    defaultOutputFile = outputMp4File,
                    knownDurationHintUs = knownDurationHintUs,
                    clipStartUs = clipStartUs,
                    clipEndUs = clipEndUs,
                    onProgressFraction = { remuxFraction ->
                        progressReporter.reportFraction(remuxFraction * remuxProgressScale)
                    },
                    resolveOutputFile = { outHasVideo, outHasAudio ->
                        val isAudioOnlyOut = !outHasVideo && outHasAudio
                        chosenExt = if (isAudioOnlyOut) "m4a" else "mp4"
                        chosenMime = if (isAudioOnlyOut) "audio/mp4" else "video/mp4"
                        if (isAudioOnlyOut) outputM4aFile else outputMp4File
                    }
                )

                val verified = execResult.summary
                if (hasSeparateAudio && (!verified.hasVideo || !verified.hasAudio)) {
                    throw IOException(
                        "Post-remux verification failed: expected video+audio but got " +
                            "hasVideo=${verified.hasVideo}, hasAudio=${verified.hasAudio}"
                    )
                }

                val remuxMs = (SystemClock.elapsedRealtime() - fastStartMs).coerceAtLeast(0L)
                val cacheFile = execResult.outputFile ?: outputMp4File
                if (!cacheFile.exists() || cacheFile.length() <= 0L) {
                    throw IOException(localizedString(R.string.error_hls_mux_empty_output))
                }
                if (directExportRequest != null) {
                    progressReporter.report(92)
                }
                val engineUsed = execResult.engineTag
                val baseResult = HlsMuxResult(
                    outputFile = cacheFile,
                    mimeType = chosenMime,
                    fileExtension = chosenExt,
                    usedFallback = false,
                    engineUsed = engineUsed
                )
                val completed = completeCacheExportAndLog(
                    baseResult = baseResult,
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
                runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
                runCatching { if (outputM4aFile.exists()) outputM4aFile.delete() }
                StorageSpaceGuard.rethrowIfNoSpace(context, t)
                AppLog.w(
                    DEBUG_TAG,
                    "FastStreamRemuxer failed or failed audio verification on HLS " +
                        "(${t.javaClass.simpleName}: ${t.message}); falling back to Media3 strict transmux",
                    t
                )
                t
            }

            // Fallback A1: Strict Media3 transmux via local HLS master/media playlists
            // referencing intact raw segments + #EXT-X-MAP init files (still ZERO disk concatenation!).
            val fallbackA1StartMs = SystemClock.elapsedRealtime()
            val playlistFallbackError: Throwable? = try {
                val entryPlaylistFile = buildLocalPlaylists(
                    taskDir = taskDir,
                    videoInitSegmentFile = validVideoInit,
                    videoSegments = videoSegments,
                    audioInitSegmentFile = validAudioInit,
                    audioSegments = audioSegments,
                    createdFiles = generatedPlaylists
                )
                if (outputMp4File.exists()) outputMp4File.delete()

                val progressMapper: (Int) -> Unit = { media3Pct ->
                    progressReporter.report(media3Pct.coerceIn(0, 99))
                }
                val customPlaylistRunner = media3PlaylistFallbackRunner
                if (customPlaylistRunner != null) {
                    customPlaylistRunner(entryPlaylistFile, outputMp4File, clipStartMs, clipEndMs, progressMapper)
                } else {
                    transmuxPlaylistStrictlyWithMedia3(
                        playlistFile = entryPlaylistFile,
                        outputMp4File = outputMp4File,
                        clipStartMs = clipStartMs,
                        clipEndMs = clipEndMs,
                        onProgressPercent = progressMapper
                    )
                }

                if (!outputMp4File.exists() || outputMp4File.length() <= 0L) {
                    throw IOException(localizedString(R.string.error_hls_mux_empty_output))
                }

                val verified = outputVerifier(
                    outputMp4File,
                    hasSeparateAudio,
                    hasSeparateAudio
                )
                if (hasSeparateAudio && (!verified.hasVideo || !verified.hasAudio)) {
                    throw IOException(
                        "Media3 playlist transmux verification failed: expected video+audio but got " +
                            "hasVideo=${verified.hasVideo}, hasAudio=${verified.hasAudio}"
                    )
                }

                val remuxMs = (SystemClock.elapsedRealtime() - fallbackA1StartMs).coerceAtLeast(0L)
                val baseResult = finalizeVerifiedOutput(
                    outputMp4File = outputMp4File,
                    outputM4aFile = outputM4aFile,
                    verified = verified
                )
                val completed = completeCacheExportAndLog(
                    baseResult = baseResult,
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
                runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
                StorageSpaceGuard.rethrowIfNoSpace(context, t)
                AppLog.w(
                    DEBUG_TAG,
                    "Media3 local-playlist strict transmux failed (${t.javaClass.simpleName}: ${t.message}); " +
                        "assembling concat files lazily for Media3 Composition fallback",
                    t
                )
                t
            }

            // Fallback A2: Lazily concatenate raw segments on demand ONLY now, then run Media3 Composition transmux
            val fallbackA2StartMs = SystemClock.elapsedRealtime()
            val concatFallbackError: Throwable? = try {
                ensureConcatFilesAssembledOnDemand()
                if (outputMp4File.exists()) outputMp4File.delete()
                val progressMapper: (Int) -> Unit = { media3Pct ->
                    progressReporter.report(media3Pct.coerceIn(0, 99))
                }
                val customConcatRunner = media3ConcatFallbackRunner
                if (customConcatRunner != null) {
                    customConcatRunner(tempVideoFile, tempAudioFile, outputMp4File, clipStartMs, clipEndMs, progressMapper)
                } else {
                    transmuxStrictlyWithMedia3(
                        videoFile = tempVideoFile,
                        audioFile = tempAudioFile,
                        outputMp4File = outputMp4File,
                        clipStartMs = clipStartMs,
                        clipEndMs = clipEndMs,
                        onProgressPercent = progressMapper
                    )
                }

                if (!outputMp4File.exists() || outputMp4File.length() <= 0L) {
                    throw IOException(localizedString(R.string.error_hls_mux_empty_output))
                }

                val verified = outputVerifier(
                    outputMp4File,
                    hasSeparateAudio,
                    hasSeparateAudio
                )
                if (hasSeparateAudio && (!verified.hasVideo || !verified.hasAudio)) {
                    throw IOException(
                        "Media3 concat transmux verification failed: expected video+audio but got " +
                            "hasVideo=${verified.hasVideo}, hasAudio=${verified.hasAudio}"
                    )
                }

                val remuxMs = (SystemClock.elapsedRealtime() - fallbackA2StartMs).coerceAtLeast(0L)
                val baseResult = finalizeVerifiedOutput(
                    outputMp4File = outputMp4File,
                    outputM4aFile = outputM4aFile,
                    verified = verified
                )
                val completed = completeCacheExportAndLog(
                    baseResult = baseResult,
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
                runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
                StorageSpaceGuard.rethrowIfNoSpace(context, t)
                t
            }

            val rootFailure = concatFallbackError ?: playlistFallbackError ?: primaryError
                ?: IOException(localizedString(R.string.error_hls_mux_empty_output))
            val reason = "${rootFailure.javaClass.simpleName}: ${rootFailure.message}"

            // Never silently fall back to video-only concatenation when separate audio exists
            if (hasSeparateAudio) {
                AppLog.e(
                    DEBUG_TAG,
                    "HLS dual-track remux failed permanently ($reason). Refusing silent fallback.",
                    rootFailure
                )
                throw NonRetryableDownloadException(
                    localizedString(R.string.error_hls_dual_track_mux_failed, reason)
                )
            }

            // Fallback B (single-track only): lazily assemble if needed and deliver raw single-track stream
            AppLog.w(
                DEBUG_TAG,
                "HLS remux failed ($reason). Delivering assembled raw single-track stream."
            )
            val rawFallbackStartMs = SystemClock.elapsedRealtime()
            ensureConcatFilesAssembledOnDemand()
            val fallbackFile = File(taskDir, if (isVideoFmp4) "merged_stream.m4s" else "merged_stream.ts")
            rawFallbackFile = fallbackFile
            if (fallbackFile.exists()) fallbackFile.delete()
            if (!tempVideoFile.renameTo(fallbackFile)) {
                tempVideoFile.copyTo(fallbackFile, overwrite = true)
            }
            val rawRemuxMs = (SystemClock.elapsedRealtime() - rawFallbackStartMs).coerceAtLeast(0L)

            val rawBase = if (isVideoFmp4) {
                HlsMuxResult(
                    outputFile = fallbackFile,
                    mimeType = "video/mp4",
                    fileExtension = "mp4",
                    usedFallback = true,
                    fallbackReason = reason,
                    engineUsed = RemuxPerfTelemetry.ENGINE_MEDIA3_FALLBACK
                )
            } else {
                HlsMuxResult(
                    outputFile = fallbackFile,
                    mimeType = "video/mp2t",
                    fileExtension = "ts",
                    usedFallback = true,
                    fallbackReason = reason,
                    engineUsed = RemuxPerfTelemetry.ENGINE_MEDIA3_FALLBACK
                )
            }
            val completedFallback = completeCacheExportAndLog(
                baseResult = rawBase,
                engineTag = RemuxPerfTelemetry.ENGINE_MEDIA3_FALLBACK,
                remuxMs = rawRemuxMs,
                totalSegmentCount = totalSegmentCount,
                mergeTotalStartMs = mergeTotalStartMs,
                directExportRequest = directExportRequest
            )
            muxVerifiedSuccess = true
            progressReporter.complete()
            completedFallback
        } catch (ce: CancellationException) {
            runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
            runCatching { if (outputM4aFile.exists()) outputM4aFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
            runCatching { if (outputM4aFile.exists()) outputM4aFile.delete() }
            StorageSpaceGuard.rethrowIfNoSpace(context, t)
            throw t
        } finally {
            // Always delete temporary cache outputs when exported directly or on failure/cancellation
            if (directExportRequest != null || !muxVerifiedSuccess) {
                runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
                runCatching { if (outputM4aFile.exists()) outputM4aFile.delete() }
                runCatching { rawFallbackFile?.let { if (it.exists()) it.delete() } }
            }
            // Always clean up temporary merge scratch files
            runCatching { if (tempVideoFile.exists()) tempVideoFile.delete() }
            runCatching { if (tempAudioFile != null && tempAudioFile.exists()) tempAudioFile.delete() }
            for (playlist in generatedPlaylists) {
                runCatching { if (playlist.exists()) playlist.delete() }
            }
            // Only delete consumed raw segments + init segments AFTER verified remux success
            if (muxVerifiedSuccess) {
                for (seg in videoFiles) {
                    runCatching { if (seg.exists()) seg.delete() }
                }
                for (seg in audioFiles) {
                    runCatching { if (seg.exists()) seg.delete() }
                }
                runCatching { if (validVideoInit != null && validVideoInit.exists()) validVideoInit.delete() }
                runCatching { if (validAudioInit != null && validAudioInit.exists()) validAudioInit.delete() }
            }
        }
    }

    private suspend fun completeCacheExportAndLog(
        baseResult: HlsMuxResult,
        engineTag: String,
        remuxMs: Long,
        totalSegmentCount: Int,
        mergeTotalStartMs: Long,
        directExportRequest: DirectMuxExportRequest?
    ): HlsMuxResult {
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

    private fun finalizeVerifiedOutput(
        outputMp4File: File,
        outputM4aFile: File,
        verified: RemuxTrackSummary
    ): HlsMuxResult {
        if (!verified.hasVideo && verified.hasAudio) {
            val finalAudioOut = if (outputMp4File.renameTo(outputM4aFile)) outputM4aFile else outputMp4File
            return HlsMuxResult(
                outputFile = finalAudioOut,
                mimeType = "audio/mp4",
                fileExtension = "m4a",
                usedFallback = false
            )
        }
        return HlsMuxResult(
            outputFile = outputMp4File,
            mimeType = "video/mp4",
            fileExtension = "mp4",
            usedFallback = false
        )
    }

    private suspend fun buildLocalPlaylists(
        taskDir: File,
        videoInitSegmentFile: File?,
        videoSegments: List<HlsLocalSegment>,
        audioInitSegmentFile: File?,
        audioSegments: List<HlsLocalSegment>,
        createdFiles: MutableList<File>
    ): File {
        if (audioSegments.isEmpty()) {
            val localMediaPlaylist = File(taskDir, LOCAL_MEDIA_PLAYLIST_NAME)
            writeMediaPlaylist(
                playlistFile = localMediaPlaylist,
                initSegmentFile = videoInitSegmentFile,
                segments = videoSegments
            )
            createdFiles.add(localMediaPlaylist)
            return localMediaPlaylist
        }

        val localVideoPlaylist = File(taskDir, LOCAL_VIDEO_PLAYLIST_NAME)
        val localAudioPlaylist = File(taskDir, LOCAL_AUDIO_PLAYLIST_NAME)
        val localMasterPlaylist = File(taskDir, LOCAL_MASTER_PLAYLIST_NAME)

        writeMediaPlaylist(
            playlistFile = localVideoPlaylist,
            initSegmentFile = videoInitSegmentFile,
            segments = videoSegments
        )
        createdFiles.add(localVideoPlaylist)

        writeMediaPlaylist(
            playlistFile = localAudioPlaylist,
            initSegmentFile = audioInitSegmentFile,
            segments = audioSegments
        )
        createdFiles.add(localAudioPlaylist)

        val masterVersion = if (videoInitSegmentFile != null || audioInitSegmentFile != null) 7 else 3
        val masterContent = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:$masterVersion")
            appendLine(
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Default\",DEFAULT=YES,AUTOSELECT=YES,URI=\"${localAudioPlaylist.name}\""
            )
            appendLine("#EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO=\"aud\"")
            appendLine(localVideoPlaylist.name)
        }
        localMasterPlaylist.writeText(masterContent, Charsets.UTF_8)
        createdFiles.add(localMasterPlaylist)
        return localMasterPlaylist
    }

    private suspend fun writeMediaPlaylist(
        playlistFile: File,
        initSegmentFile: File?,
        segments: List<HlsLocalSegment>
    ) {
        var maxDuration = 0.0
        for (segment in segments) {
            currentCoroutineContext().ensureActive()
            if (!segment.file.exists() || segment.file.length() <= 0L) {
                throw IOException(
                    localizedString(R.string.error_hls_mux_segment_missing, segment.file.name)
                )
            }
            val effectiveDuration = segment.durationSeconds.takeIf { it > 0.0 } ?: DEFAULT_SEGMENT_DURATION_SEC
            if (effectiveDuration > maxDuration) {
                maxDuration = effectiveDuration
            }
        }

        val targetDuration = ceil(maxDuration).toInt().coerceAtLeast(1)
        val hlsVersion = if (initSegmentFile != null) 7 else 3

        val content = buildString(segments.size * 48) {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:$hlsVersion")
            appendLine("#EXT-X-TARGETDURATION:$targetDuration")
            appendLine("#EXT-X-MEDIA-SEQUENCE:0")
            appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
            if (initSegmentFile != null) {
                appendLine("#EXT-X-MAP:URI=\"${initSegmentFile.name}\"")
            }
            for (segment in segments) {
                val dur = segment.durationSeconds.takeIf { it > 0.0 } ?: DEFAULT_SEGMENT_DURATION_SEC
                appendLine(String.format(Locale.US, "#EXTINF:%.6f,", dur))
                appendLine(segment.file.name)
            }
            appendLine("#EXT-X-ENDLIST")
        }

        playlistFile.writeText(content, Charsets.UTF_8)
    }

    @OptIn(UnstableApi::class)
    private suspend fun transmuxPlaylistStrictlyWithMedia3(
        playlistFile: File,
        outputMp4File: File,
        clipStartMs: Long?,
        clipEndMs: Long?,
        onProgressPercent: (Int) -> Unit
    ): ExportResult {
        val mediaItemBuilder = MediaItem.Builder()
            .setUri(Uri.fromFile(playlistFile))
            .setMimeType(MimeTypes.APPLICATION_M3U8)
        val hasClipping = (clipStartMs != null && clipStartMs > 0L) || (clipEndMs != null && clipEndMs > 0L)
        if (hasClipping) {
            val clipBuilder = MediaItem.ClippingConfiguration.Builder()
            if (clipStartMs != null && clipStartMs > 0L) clipBuilder.setStartPositionMs(clipStartMs)
            if (clipEndMs != null && clipEndMs > 0L) clipBuilder.setEndPositionMs(clipEndMs)
            mediaItemBuilder.setClippingConfiguration(clipBuilder.build())
        }
        val edited = EditedMediaItem.Builder(mediaItemBuilder.build()).build()
        val composition = Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(listOf(edited)))
            .setTransmuxVideo(true)
            .setTransmuxAudio(true)
            .build()
        return runMedia3CompositionTransmux(
            composition = composition,
            outputMp4File = outputMp4File,
            onProgressPercent = onProgressPercent
        )
    }

    @OptIn(UnstableApi::class)
    private suspend fun transmuxStrictlyWithMedia3(
        videoFile: File,
        audioFile: File?,
        outputMp4File: File,
        clipStartMs: Long?,
        clipEndMs: Long?,
        onProgressPercent: (Int) -> Unit
    ): ExportResult {
        val videoItemBuilder = MediaItem.Builder().setUri(Uri.fromFile(videoFile))
        val hasClipping = (clipStartMs != null && clipStartMs > 0L) || (clipEndMs != null && clipEndMs > 0L)
        if (hasClipping) {
            val clipBuilder = MediaItem.ClippingConfiguration.Builder()
            if (clipStartMs != null && clipStartMs > 0L) clipBuilder.setStartPositionMs(clipStartMs)
            if (clipEndMs != null && clipEndMs > 0L) clipBuilder.setEndPositionMs(clipEndMs)
            videoItemBuilder.setClippingConfiguration(clipBuilder.build())
        }

        val composition = if (audioFile != null) {
            val audioItemBuilder = MediaItem.Builder().setUri(Uri.fromFile(audioFile))
            if (hasClipping) {
                val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                if (clipStartMs != null && clipStartMs > 0L) clipBuilder.setStartPositionMs(clipStartMs)
                if (clipEndMs != null && clipEndMs > 0L) clipBuilder.setEndPositionMs(clipEndMs)
                audioItemBuilder.setClippingConfiguration(clipBuilder.build())
            }
            val videoEdited = EditedMediaItem.Builder(videoItemBuilder.build())
                .setRemoveAudio(true)
                .build()
            val audioEdited = EditedMediaItem.Builder(audioItemBuilder.build())
                .setRemoveVideo(true)
                .build()
            Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(listOf(videoEdited)),
                EditedMediaItemSequence.withAudioFrom(listOf(audioEdited))
            )
                .setTransmuxVideo(true)
                .setTransmuxAudio(true)
                .build()
        } else {
            val edited = EditedMediaItem.Builder(videoItemBuilder.build()).build()
            Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(listOf(edited)))
                .setTransmuxVideo(true)
                .setTransmuxAudio(true)
                .build()
        }

        return runMedia3CompositionTransmux(
            composition = composition,
            outputMp4File = outputMp4File,
            onProgressPercent = onProgressPercent
        )
    }

    @OptIn(UnstableApi::class)
    private suspend fun runMedia3CompositionTransmux(
        composition: Composition,
        outputMp4File: File,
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
                        "Media3 strict transmux completed -> ${outputMp4File.name} " +
                            "(videoEncoder=${exportResult.videoEncoderName}, " +
                            "audioEncoder=${exportResult.audioEncoderName}, " +
                            "videoMime=${exportResult.videoMimeType}, " +
                            "audioMime=${exportResult.audioMimeType}, " +
                            "size=${exportResult.fileSizeBytes})"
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
                val currentBytes = if (outputMp4File.exists()) outputMp4File.length() else 0L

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
                        runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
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

            continuation.invokeOnCancellation {
                if (settled.compareAndSet(false, true)) {
                    val cancelOnMain = Runnable {
                        stopPolling()
                        runCatching { transformer.cancel() }
                        runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        cancelOnMain.run()
                    } else {
                        mainHandler.post(cancelOnMain)
                    }
                }
            }

            try {
                transformer.start(composition, outputMp4File.absolutePath)
                mainHandler.postDelayed(pollRunnable, MEDIA3_PROGRESS_POLL_INTERVAL_MS)
            } catch (t: Throwable) {
                if (settled.compareAndSet(false, true)) {
                    stopPolling()
                    runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
                    if (continuation.isActive) {
                        continuation.resumeWithException(t)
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
        private const val DEBUG_TAG = "SDM_DEBUG"
        private const val MERGE_PROGRESS_THROTTLE_MS = 280L
        private const val MERGE_PROGRESS_MIN_DELTA_PERCENT = 4
        private const val DEFAULT_SEGMENT_DURATION_SEC = 4.0
        private const val MIN_STORAGE_HEADROOM_BYTES = 16L * 1024L * 1024L
        private const val MAX_STORAGE_HEADROOM_BYTES = 64L * 1024L * 1024L
        private const val MEDIA3_PROGRESS_POLL_INTERVAL_MS = 250L
        private const val MEDIA3_STALL_WATCHDOG_MS = 30_000L
        private const val OUTPUT_MP4_NAME = "output_final.mp4"
        private const val OUTPUT_M4A_NAME = "output_final.m4a"
        private const val LOCAL_MEDIA_PLAYLIST_NAME = "local_media.m3u8"
        private const val LOCAL_VIDEO_PLAYLIST_NAME = "local_video.m3u8"
        private const val LOCAL_AUDIO_PLAYLIST_NAME = "local_audio.m3u8"
        private const val LOCAL_MASTER_PLAYLIST_NAME = "local_master.m3u8"
    }
}
