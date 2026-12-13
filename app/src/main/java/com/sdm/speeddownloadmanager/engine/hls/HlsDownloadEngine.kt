package com.sdm.speeddownloadmanager.engine.hls

import android.content.Context
import android.os.SystemClock
import androidx.annotation.StringRes
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.local.HlsSegmentEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.ConnectionLimitException
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
import com.sdm.speeddownloadmanager.engine.DownloadRuntimeMetrics
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.DynamicOkHttpClientProvider
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.StorageSpaceGuard
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.roundToLong

class HlsDownloadEngine(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val repository: DownloadRepository,
    private val fileExporter: FileExporter,
    private val playlistParser: HlsPlaylistParser,
    private val settingsRepository: SettingsRepository,
    private val bandwidthLimiter: BandwidthLimiter,
    private val segmentMuxer: HlsSegmentMuxer = HlsSegmentMuxer(context),
    private val clientProvider: (() -> OkHttpClient)? = null
) {

    private val fallbackClientProvider: DynamicOkHttpClientProvider by lazy {
        DynamicOkHttpClientProvider(okHttpClient, settingsRepository)
    }

    private fun resolveSessionClient(): OkHttpClient {
        return clientProvider?.invoke() ?: fallbackClientProvider.resolveClient()
    }

    suspend fun downloadTask(
        taskId: Long,
        onProgress: (DownloadProgressSnapshot) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val sessionClient = resolveSessionClient()
        val initialTask = repository.getTask(taskId)
            ?: throw NonRetryableDownloadException(
                localizedString(R.string.error_hls_task_not_found, taskId)
            )

        val taskDir = fileExporter.getHlsTaskDir(context, taskId, createIfMissing = true)

        AppLog.d(
            DEBUG_TAG,
            "HLS downloadTask start: taskId=$taskId, status=${initialTask.status}, " +
                "segments=${initialTask.completedSegments}/${initialTask.totalSegments}, " +
                "threads=${initialTask.threadCount}, url=${initialTask.url}"
        )

        repository.updateTaskStatus(taskId, DownloadStatus.DOWNLOADING, errorMessage = null)

        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val keyFetchMutex = Mutex()
        val totalDownloadedAtomic = AtomicLong(0L)
        val completedSegmentsAtomic = AtomicInteger(0)
        val activeThreadsAtomic = AtomicInteger(0)
        var totalSegmentsCount = initialTask.totalSegments

        try {
            val prepared = prepareSegments(initialTask, taskDir)
            val allSegments = prepared.segments
            totalSegmentsCount = allSegments.size

            // Reconcile disk state for clean resume after pause or process death
            val pendingSegments = mutableListOf<HlsSegmentEntity>()
            val segmentCompletionMap = ConcurrentHashMap<Long, Boolean>(allSegments.size)
            var alreadyCompletedCount = 0
            var alreadyDownloadedBytes = 0L

            for (segment in allSegments) {
                val segFile = File(segment.localFilePath)
                if (segment.isCompleted && segFile.exists() && segFile.length() > 0L) {
                    alreadyCompletedCount++
                    alreadyDownloadedBytes += segFile.length()
                    segmentCompletionMap[segment.id] = true
                } else {
                    if (segment.isCompleted) {
                        repository.markHlsSegmentCompleted(
                            segmentId = segment.id,
                            downloadedBytes = 0L,
                            isCompleted = false
                        )
                    }
                    segmentCompletionMap[segment.id] = false
                    pendingSegments.add(segment)
                }
            }

            completedSegmentsAtomic.set(alreadyCompletedCount)
            totalDownloadedAtomic.set(alreadyDownloadedBytes)

            repository.updateTaskHlsMetadata(
                taskId = taskId,
                totalSegments = totalSegmentsCount,
                completedSegments = alreadyCompletedCount,
                tempDirPath = taskDir.absolutePath,
                mimeType = "video/mp4"
            )
            repository.updateTaskHlsProgress(
                taskId = taskId,
                completedSegments = alreadyCompletedCount,
                totalSegments = totalSegmentsCount,
                downloadedBytes = alreadyDownloadedBytes
            )

            val videoSegments = allSegments
                .filter { it.trackType != HlsSegmentEntity.TRACK_TYPE_AUDIO }
                .sortedBy { it.segmentIndex }
            val audioSegments = allSegments
                .filter { it.trackType == HlsSegmentEntity.TRACK_TYPE_AUDIO }
                .sortedBy { it.segmentIndex }

            // Download fMP4 initialization segment (#EXT-X-MAP) for video & optional separate audio
            val videoInitMeta = videoSegments.firstOrNull { !it.initSegmentUrl.isNullOrBlank() }
            val videoInitSegmentUrl = videoInitMeta?.initSegmentUrl
            val customHeaders = CustomHeadersParser.parseJson(initialTask.customHeadersJson)
            val videoInitSegmentFile: File? = if (videoInitSegmentUrl != null) {
                val initFile = File(taskDir, "init_segment.mp4")
                if (!initFile.exists() || initFile.length() <= 0L) {
                    downloadInitSegmentWithRetry(
                        sessionClient = sessionClient,
                        url = videoInitSegmentUrl,
                        destinationFile = initFile,
                        byteRangeOffset = videoInitMeta.initByteRangeOffset,
                        byteRangeLength = videoInitMeta.initByteRangeLength,
                        cookie = initialTask.cookie,
                        referer = initialTask.referer,
                        userAgent = initialTask.userAgent,
                        customHeaders = customHeaders
                    )
                }
                initFile
            } else {
                null
            }

            val audioInitMeta = audioSegments.firstOrNull { !it.initSegmentUrl.isNullOrBlank() }
            val audioInitSegmentUrl = audioInitMeta?.initSegmentUrl
            val audioInitSegmentFile: File? = if (audioInitSegmentUrl != null) {
                val initFile = File(taskDir, "init_audio_segment.mp4")
                if (!initFile.exists() || initFile.length() <= 0L) {
                    downloadInitSegmentWithRetry(
                        sessionClient = sessionClient,
                        url = audioInitSegmentUrl,
                        destinationFile = initFile,
                        byteRangeOffset = audioInitMeta.initByteRangeOffset,
                        byteRangeLength = audioInitMeta.initByteRangeLength,
                        cookie = initialTask.cookie,
                        referer = initialTask.referer,
                        userAgent = initialTask.userAgent,
                        customHeaders = customHeaders
                    )
                }
                initFile
            } else {
                null
            }

            // Download remaining segments with slow-start parallel worker pool + 500ms ticker
            if (pendingSegments.isNotEmpty()) {
                coroutineScope {
                    val tickerJob = launch {
                        var lastSampleTime = SystemClock.elapsedRealtime()
                        var lastSampleBytes = totalDownloadedAtomic.get()
                        var smoothedSpeed = 0.0

                        while (isActive) {
                            delay(PROGRESS_FLUSH_INTERVAL_MS)
                            val now = SystemClock.elapsedRealtime()
                            val currentBytes = totalDownloadedAtomic.get()
                            val currentCompleted = completedSegmentsAtomic.get()
                            val elapsedMs = (now - lastSampleTime).coerceAtLeast(1L)
                            val deltaBytes = (currentBytes - lastSampleBytes).coerceAtLeast(0L)

                            val instantSpeed = (deltaBytes * 1000.0) / elapsedMs
                            smoothedSpeed = if (deltaBytes == 0L && instantSpeed == 0.0) {
                                val decayed = smoothedSpeed * 0.4
                                if (decayed < 128.0) 0.0 else decayed
                            } else if (smoothedSpeed == 0.0) {
                                instantSpeed
                            } else {
                                (smoothedSpeed * 0.65) + (instantSpeed * 0.35)
                            }

                            val speedBytesPerSec = smoothedSpeed.toLong()
                            val remainingSegments = (totalSegmentsCount - currentCompleted).coerceAtLeast(0)
                            val etaSeconds = if (
                                currentCompleted > 0 &&
                                remainingSegments > 0 &&
                                speedBytesPerSec > 0L
                            ) {
                                val avgBytesPerSegment = (currentBytes / currentCompleted).coerceAtLeast(1L)
                                (avgBytesPerSegment * remainingSegments) / speedBytesPerSec
                            } else {
                                null
                            }

                            val activeThreads = activeThreadsAtomic.get()
                            val segmentProgresses = computeSegmentMapProgresses(allSegments, segmentCompletionMap)

                            repository.updateTaskHlsProgress(
                                taskId = taskId,
                                completedSegments = currentCompleted,
                                totalSegments = totalSegmentsCount,
                                downloadedBytes = currentBytes
                            )
                            repository.updateRuntimeMetrics(
                                taskId,
                                DownloadRuntimeMetrics(
                                    speedBytesPerSec = speedBytesPerSec,
                                    etaSeconds = etaSeconds,
                                    activeThreads = activeThreads,
                                    chunkProgresses = segmentProgresses
                                )
                            )
                            onProgress(
                                DownloadProgressSnapshot(
                                    taskId = taskId,
                                    fileName = initialTask.fileName,
                                    downloadedBytes = currentBytes,
                                    totalBytes = -1L,
                                    speedBytesPerSec = speedBytesPerSec,
                                    etaSeconds = etaSeconds,
                                    activeThreads = activeThreads,
                                    downloadType = DownloadType.HLS,
                                    completedSegments = currentCompleted,
                                    totalSegments = totalSegmentsCount,
                                    isMerging = false
                                )
                            )

                            lastSampleTime = now
                            lastSampleBytes = currentBytes
                        }
                    }

                    try {
                        runSlowStartWorkerPool(
                            sessionClient = sessionClient,
                            taskId = taskId,
                            task = initialTask,
                            pendingSegments = pendingSegments,
                            targetThreads = initialTask.threadCount.coerceIn(
                                AppSettings.MIN_THREADS,
                                AppSettings.MAX_THREADS
                            ),
                            keyCache = keyCache,
                            keyFetchMutex = keyFetchMutex,
                            totalDownloadedAtomic = totalDownloadedAtomic,
                            completedSegmentsAtomic = completedSegmentsAtomic,
                            activeThreadsAtomic = activeThreadsAtomic,
                            onSegmentCompleted = { segId -> segmentCompletionMap[segId] = true }
                        )
                    } finally {
                        tickerJob.cancel()
                    }
                }
            }

            // Final progress flush before merging
            val orderedVideoFiles = videoSegments.map { File(it.localFilePath) }
            val orderedAudioFiles = audioSegments.map { File(it.localFilePath) }
            val missingSegment = (orderedVideoFiles + orderedAudioFiles)
                .firstOrNull { !it.exists() || it.length() <= 0L }
            if (missingSegment != null) {
                throw IOException(
                    localizedString(R.string.error_hls_segment_missing, missingSegment.name)
                )
            }

            val totalSegmentBytes = orderedVideoFiles.sumOf { it.length() } +
                orderedAudioFiles.sumOf { it.length() } +
                (videoInitSegmentFile?.length() ?: 0L) +
                (audioInitSegmentFile?.length() ?: 0L)
            completedSegmentsAtomic.set(totalSegmentsCount)
            totalDownloadedAtomic.set(totalSegmentBytes)
            repository.updateTaskHlsProgress(
                taskId = taskId,
                completedSegments = totalSegmentsCount,
                totalSegments = totalSegmentsCount,
                downloadedBytes = totalSegmentBytes
            )

            // Transition to MERGING status
            repository.updateTaskStatus(taskId, DownloadStatus.MERGING, errorMessage = null)
            repository.clearRuntimeMetrics(taskId)
            onProgress(
                DownloadProgressSnapshot(
                    taskId = taskId,
                    fileName = initialTask.fileName,
                    downloadedBytes = totalSegmentBytes,
                    totalBytes = totalSegmentBytes,
                    speedBytesPerSec = 0L,
                    etaSeconds = null,
                    activeThreads = 0,
                    downloadType = DownloadType.HLS,
                    completedSegments = totalSegmentsCount,
                    totalSegments = totalSegmentsCount,
                    isMerging = true
                )
            )

            AppLog.d(
                DEBUG_TAG,
                "HLS task #$taskId mulai menggabungkan ${orderedVideoFiles.size} segmen video + " +
                    "${orderedAudioFiles.size} segmen audio di ${taskDir.absolutePath}"
            )

            val localVideoSegments = videoSegments.map { seg ->
                HlsLocalSegment(
                    file = File(seg.localFilePath),
                    durationSeconds = seg.durationSeconds
                )
            }
            val localAudioSegments = audioSegments.map { seg ->
                HlsLocalSegment(
                    file = File(seg.localFilePath),
                    durationSeconds = seg.durationSeconds
                )
            }

            val trimStart = initialTask.trimStartSec
            val trimEnd = initialTask.trimEndSec
            val videoWindowStartSec = prepared.trimWindowStartSec
            var clipStartMs: Long? = null
            var clipEndMs: Long? = null
            if (trimStart != null && trimEnd != null && trimEnd > trimStart && videoWindowStartSec != null) {
                val downloadedVideoDurationSec = videoSegments.sumOf { it.durationSeconds.coerceAtLeast(0.0) }
                if (downloadedVideoDurationSec > 0.0) {
                    val relativeStartSec = (trimStart - videoWindowStartSec).coerceAtLeast(0.0)
                    val relativeEndSec = (trimEnd - videoWindowStartSec)
                        .coerceAtMost(downloadedVideoDurationSec)
                        .coerceAtLeast(relativeStartSec + 0.05)
                    val needsStartClip = relativeStartSec > 0.05
                    val needsEndClip = (downloadedVideoDurationSec - relativeEndSec) > 0.05
                    if (needsStartClip || needsEndClip) {
                        clipStartMs = (relativeStartSec * 1000.0).roundToLong().coerceAtLeast(0L)
                        clipEndMs = (relativeEndSec * 1000.0).roundToLong().coerceAtLeast(clipStartMs + 50L)
                    }
                }
            }

            val muxResult = segmentMuxer.mergeAndRemux(
                taskDir = taskDir,
                initSegmentFile = videoInitSegmentFile,
                videoSegments = localVideoSegments,
                audioInitSegmentFile = audioInitSegmentFile,
                audioSegments = localAudioSegments,
                clipStartMs = clipStartMs,
                clipEndMs = clipEndMs
            )

            val finalFileName = resolveExportFileName(initialTask.fileName, muxResult.fileExtension)
            val finalFileSize = muxResult.outputFile.length()

            if (finalFileName != initialTask.fileName || muxResult.mimeType != initialTask.mimeType) {
                repository.updateTaskFileNameAndMime(
                    taskId = taskId,
                    fileName = finalFileName,
                    mimeType = muxResult.mimeType
                )
            }

            val exportInfo = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = muxResult.outputFile,
                fileName = finalFileName,
                mimeType = muxResult.mimeType,
                targetSubdir = initialTask.targetSubdir
            )

            // Export succeeded: clean up entire temporary HLS segment directory
            runCatching {
                if (taskDir.exists()) {
                    taskDir.deleteRecursively()
                }
            }

            AppLog.d(
                DEBUG_TAG,
                "HLS downloadTask completed: taskId=$taskId, file=${exportInfo.actualFileName}, " +
                    "size=$finalFileSize, fallback=${muxResult.usedFallback}, exportedUri=${exportInfo.uriString}"
            )

            repository.markTaskCompleted(
                taskId = taskId,
                downloadedBytes = finalFileSize,
                totalBytes = finalFileSize,
                exportedUri = exportInfo.uriString,
                fileName = exportInfo.actualFileName,
                exportedRelativePath = exportInfo.actualRelativePath,
                category = exportInfo.category,
                targetSubdir = exportInfo.targetSubdir
            )
        } catch (e: CancellationException) {
            AppLog.d(
                DEBUG_TAG,
                "HLS downloadTask cancelled: taskId=$taskId, segments=${completedSegmentsAtomic.get()}/$totalSegmentsCount"
            )
            withContext(NonCancellable) {
                repository.updateTaskHlsProgress(
                    taskId = taskId,
                    completedSegments = completedSegmentsAtomic.get(),
                    totalSegments = totalSegmentsCount,
                    downloadedBytes = totalDownloadedAtomic.get()
                )
                repository.clearRuntimeMetrics(taskId)
            }
            throw e
        } catch (e: Throwable) {
            AppLog.d(
                DEBUG_TAG,
                "HLS downloadTask failed: taskId=$taskId, error=${e.javaClass.simpleName}: ${e.message}"
            )
            withContext(NonCancellable) {
                repository.updateTaskHlsProgress(
                    taskId = taskId,
                    completedSegments = completedSegmentsAtomic.get(),
                    totalSegments = totalSegmentsCount,
                    downloadedBytes = totalDownloadedAtomic.get()
                )
                repository.updateTaskStatus(
                    taskId = taskId,
                    status = DownloadStatus.FAILED,
                    errorMessage = e.message ?: localizedString(R.string.error_hls_download_generic)
                )
            }
            throw e
        }
    }

    private suspend fun prepareSegments(
        task: DownloadTaskEntity,
        taskDir: File
    ): PreparedHlsTask {
        val existingSegments = repository.getHlsSegments(task.id)
        if (existingSegments.isNotEmpty()) {
            val videoCount = existingSegments.count { it.trackType != HlsSegmentEntity.TRACK_TYPE_AUDIO }
            val audioCount = existingSegments.size - videoCount
            val persistedWindowStart = readTrimWindowStart(taskDir)
            AppLog.d(
                DEBUG_TAG,
                "HLS task #${task.id}: melanjutkan dari ${existingSegments.size} segmen tersimpan di Room " +
                    "(video=$videoCount, audio=$audioCount, trimWindowStart=$persistedWindowStart)"
            )
            return PreparedHlsTask(
                segments = existingSegments,
                trimWindowStartSec = persistedWindowStart
            )
        }

        val resolved = playlistParser.resolveMediaPlaylists(
            url = task.url,
            explicitAudioPlaylistUrl = task.audioPlaylistUrl,
            cookie = task.cookie,
            referer = task.referer,
            userAgent = task.userAgent,
            customHeaders = CustomHeadersParser.parseJson(task.customHeadersJson)
        )
        val mediaPlaylist = resolved.videoPlaylist
        val audioPlaylist = resolved.audioPlaylist

        if (mediaPlaylist.isLiveStream) {
            throw NonRetryableDownloadException(
                localizedString(R.string.error_hls_live_unsupported)
            )
        }

        if (mediaPlaylist.segments.isEmpty()) {
            throw NonRetryableDownloadException(
                localizedString(R.string.error_hls_no_segments)
            )
        }

        val unsupportedEncrypted = mediaPlaylist.segments.any {
            it.encryptionMethod == HlsEncryptionMethod.UNSUPPORTED
        } || (audioPlaylist?.segments?.any {
            it.encryptionMethod == HlsEncryptionMethod.UNSUPPORTED
        } == true)
        if (unsupportedEncrypted) {
            throw NonRetryableDownloadException(
                localizedString(R.string.error_hls_drm_unsupported)
            )
        }

        val trimStart = task.trimStartSec
        val trimEnd = task.trimEndSec
        val isTrimActive = trimStart != null && trimEnd != null && trimEnd > trimStart

        val videoSelection = if (trimStart != null && trimEnd != null && trimEnd > trimStart) {
            selectSegmentsForTrimWindow(mediaPlaylist.segments, trimStart, trimEnd)
        } else {
            TrimmedSegmentSelection(
                segments = mediaPlaylist.segments,
                windowStartSec = 0.0,
                windowEndSec = mediaPlaylist.totalDurationSeconds
            )
        }
        val selectedVideoSegments = videoSelection.segments

        // Align separate audio segments to the selected video segment boundaries to avoid A/V desync
        val selectedAudioSegments = if (audioPlaylist != null && audioPlaylist.segments.isNotEmpty()) {
            if (isTrimActive) {
                alignAudioSegmentsToVideoWindow(
                    audioSegments = audioPlaylist.segments,
                    videoWindowStartSec = videoSelection.windowStartSec,
                    videoWindowEndSec = videoSelection.windowEndSec
                )
            } else {
                audioPlaylist.segments
            }
        } else {
            emptyList()
        }

        if (isTrimActive) {
            writeTrimWindowStart(taskDir, videoSelection.windowStartSec)
        } else {
            deleteTrimWindowStart(taskDir)
        }

        val videoExt = if (mediaPlaylist.hasInitSegment) "m4s" else "ts"
        val videoEntities = selectedVideoSegments.mapIndexed { trimmedIdx, seg ->
            val fileName = String.format(Locale.US, "seg_%06d.%s", trimmedIdx, videoExt)
            val segFile = File(taskDir, fileName)
            val alreadyOnDisk = segFile.exists() && segFile.length() > 0L
            val effectiveIvHex = when {
                seg.keyUri == null -> null
                !seg.ivHex.isNullOrBlank() -> seg.ivHex
                else -> formatMediaSequenceAsIvHex(seg.mediaSequence)
            }
            HlsSegmentEntity(
                taskId = task.id,
                segmentIndex = trimmedIdx,
                segmentUrl = seg.url,
                durationSeconds = seg.durationSeconds,
                keyUri = seg.keyUri,
                ivHex = effectiveIvHex,
                initSegmentUrl = seg.initSegmentUrl,
                localFilePath = segFile.absolutePath,
                downloadedBytes = if (alreadyOnDisk) segFile.length() else 0L,
                isCompleted = alreadyOnDisk,
                trackType = HlsSegmentEntity.TRACK_TYPE_VIDEO,
                byteRangeOffset = seg.byteRangeOffset,
                byteRangeLength = seg.byteRangeLength,
                initByteRangeOffset = seg.initSegmentByteRangeOffset,
                initByteRangeLength = seg.initSegmentByteRangeLength
            )
        }

        val audioEntities = if (audioPlaylist != null && selectedAudioSegments.isNotEmpty()) {
            val firstAudioPath = selectedAudioSegments.first().url
                .substringBefore('?')
                .substringBefore('#')
                .lowercase(Locale.US)
            val audioExt = when {
                audioPlaylist.hasInitSegment -> "m4s"
                firstAudioPath.endsWith(".aac") -> "aac"
                else -> "ts"
            }
            selectedAudioSegments.mapIndexed { trimmedIdx, seg ->
                val fileName = String.format(Locale.US, "aud_seg_%06d.%s", trimmedIdx, audioExt)
                val segFile = File(taskDir, fileName)
                val alreadyOnDisk = segFile.exists() && segFile.length() > 0L
                val effectiveIvHex = when {
                    seg.keyUri == null -> null
                    !seg.ivHex.isNullOrBlank() -> seg.ivHex
                    else -> formatMediaSequenceAsIvHex(seg.mediaSequence)
                }
                HlsSegmentEntity(
                    taskId = task.id,
                    segmentIndex = trimmedIdx,
                    segmentUrl = seg.url,
                    durationSeconds = seg.durationSeconds,
                    keyUri = seg.keyUri,
                    ivHex = effectiveIvHex,
                    initSegmentUrl = seg.initSegmentUrl,
                    localFilePath = segFile.absolutePath,
                    downloadedBytes = if (alreadyOnDisk) segFile.length() else 0L,
                    isCompleted = alreadyOnDisk,
                    trackType = HlsSegmentEntity.TRACK_TYPE_AUDIO,
                    byteRangeOffset = seg.byteRangeOffset,
                    byteRangeLength = seg.byteRangeLength,
                    initByteRangeOffset = seg.initSegmentByteRangeOffset,
                    initByteRangeLength = seg.initSegmentByteRangeLength
                )
            }
        } else {
            emptyList()
        }

        val persisted = repository.replaceHlsSegments(task.id, videoEntities + audioEntities)
        AppLog.d(
            DEBUG_TAG,
            "HLS task #${task.id}: menyimpan ${persisted.size} segmen baru " +
                "(video=${videoEntities.size}, audio=${audioEntities.size}, " +
                "trim=${trimStart}..${trimEnd}, window=${videoSelection.windowStartSec}..${videoSelection.windowEndSec}, " +
                "fMP4=${mediaPlaylist.hasInitSegment}, encrypted=${mediaPlaylist.isEncrypted})"
        )
        return PreparedHlsTask(
            segments = persisted,
            trimWindowStartSec = if (isTrimActive) videoSelection.windowStartSec else null
        )
    }

    private fun selectSegmentsForTrimWindow(
        segments: List<HlsSegmentInfo>,
        trimStartSec: Double,
        trimEndSec: Double
    ): TrimmedSegmentSelection {
        if (segments.isEmpty()) {
            return TrimmedSegmentSelection(segments, 0.0, 0.0)
        }
        val filtered = ArrayList<HlsSegmentInfo>()
        var cursor = 0.0
        var firstStart: Double? = null
        var lastEnd = 0.0
        for (seg in segments) {
            val segStart = cursor
            val segDuration = seg.durationSeconds.coerceAtLeast(0.1)
            val segEnd = segStart + segDuration
            if (segEnd > trimStartSec && segStart < trimEndSec) {
                if (firstStart == null) firstStart = segStart
                lastEnd = segEnd
                filtered.add(seg)
            }
            cursor = segEnd
        }
        if (filtered.isNotEmpty()) {
            return TrimmedSegmentSelection(
                segments = filtered,
                windowStartSec = firstStart ?: 0.0,
                windowEndSec = lastEnd
            )
        }

        // Fallback: pick the single segment closest to trimStartSec so we never return empty
        var fallback = segments.first()
        var fallbackStart = 0.0
        var fallbackEnd = fallback.durationSeconds.coerceAtLeast(0.1)
        var acc = 0.0
        for (seg in segments) {
            val dur = seg.durationSeconds.coerceAtLeast(0.1)
            fallback = seg
            fallbackStart = acc
            fallbackEnd = acc + dur
            acc = fallbackEnd
            if (acc >= trimStartSec) break
        }
        return TrimmedSegmentSelection(
            segments = listOf(fallback),
            windowStartSec = fallbackStart,
            windowEndSec = fallbackEnd
        )
    }

    private fun alignAudioSegmentsToVideoWindow(
        audioSegments: List<HlsSegmentInfo>,
        videoWindowStartSec: Double,
        videoWindowEndSec: Double
    ): List<HlsSegmentInfo> {
        if (audioSegments.isEmpty()) return emptyList()
        val tolerance = if ((videoWindowEndSec - videoWindowStartSec) > 0.2) 0.05 else 0.0
        val alignedStart = videoWindowStartSec + tolerance
        val alignedEnd = videoWindowEndSec - tolerance

        val filtered = ArrayList<HlsSegmentInfo>()
        var cursor = 0.0
        for (seg in audioSegments) {
            val segStart = cursor
            val segEnd = segStart + seg.durationSeconds.coerceAtLeast(0.1)
            if (segEnd > alignedStart && segStart < alignedEnd) {
                filtered.add(seg)
            }
            cursor = segEnd
        }
        if (filtered.isNotEmpty()) return filtered

        // Fallback without tolerance if audio segments are very short or slightly misaligned
        return selectSegmentsForTrimWindow(audioSegments, videoWindowStartSec, videoWindowEndSec).segments
    }

    private fun writeTrimWindowStart(taskDir: File, windowStartSec: Double) {
        runCatching {
            File(taskDir, TRIM_WINDOW_META_FILE).writeText(windowStartSec.toString(), Charsets.UTF_8)
        }
    }

    private fun readTrimWindowStart(taskDir: File): Double? {
        return runCatching {
            val file = File(taskDir, TRIM_WINDOW_META_FILE)
            if (file.exists()) file.readText(Charsets.UTF_8).trim().toDoubleOrNull() else null
        }.getOrNull()
    }

    private fun deleteTrimWindowStart(taskDir: File) {
        runCatching {
            val file = File(taskDir, TRIM_WINDOW_META_FILE)
            if (file.exists()) file.delete()
        }
    }

    private fun computeSegmentMapProgresses(
        allSegments: List<HlsSegmentEntity>,
        completionMap: ConcurrentHashMap<Long, Boolean>
    ): List<Float> {
        val total = allSegments.size
        if (total == 0) return emptyList()
        val maxBlocks = 32
        if (total <= maxBlocks) {
            return allSegments.map { seg -> if (completionMap[seg.id] == true) 1f else 0f }
        }
        return List(maxBlocks) { bucket ->
            val startIdx = (bucket * total) / maxBlocks
            val endIdx = (((bucket + 1) * total) / maxBlocks).coerceAtLeast(startIdx + 1).coerceAtMost(total)
            var done = 0
            for (i in startIdx until endIdx) {
                if (completionMap[allSegments[i].id] == true) done++
            }
            done.toFloat() / (endIdx - startIdx).toFloat()
        }
    }

    private suspend fun runSlowStartWorkerPool(
        sessionClient: OkHttpClient,
        taskId: Long,
        task: DownloadTaskEntity,
        pendingSegments: List<HlsSegmentEntity>,
        targetThreads: Int,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        keyFetchMutex: Mutex,
        totalDownloadedAtomic: AtomicLong,
        completedSegmentsAtomic: AtomicInteger,
        activeThreadsAtomic: AtomicInteger,
        onSegmentCompleted: (Long) -> Unit
    ) = coroutineScope {
        val maxWorkers = minOf(
            targetThreads.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS),
            pendingSegments.size
        )
        val stopRampUp = AtomicBoolean(false)
        val aliveWorkers = AtomicInteger(1)
        val firstByteSignal = CompletableDeferred<Unit>()
        val queueMutex = Mutex()
        val segmentQueue = ArrayDeque<HlsSegmentEntity>(pendingSegments)
        var inFlight = 0
        var queueChanged = CompletableDeferred<Unit>()
        var rampUpJob: Job? = null

        fun signalQueueChangedLocked() {
            queueChanged.complete(Unit)
            queueChanged = CompletableDeferred()
        }

        fun launchWorker(workerIndex: Int): Job = launch(Dispatchers.IO) {
            while (true) {
                currentCoroutineContext().ensureActive()

                var waitDeferred: CompletableDeferred<Unit>? = null
                val nextSegment = queueMutex.withLock {
                    when {
                        segmentQueue.isNotEmpty() -> {
                            inFlight++
                            segmentQueue.removeFirst()
                        }
                        inFlight == 0 -> null
                        else -> {
                            waitDeferred = queueChanged
                            null
                        }
                    }
                }

                if (nextSegment == null) {
                    val deferred = waitDeferred
                    if (deferred != null) {
                        deferred.await()
                        continue
                    } else {
                        break
                    }
                }

                var scaledDown = false
                try {
                    val downloadedBytes = downloadSegmentWithRetry(
                        sessionClient = sessionClient,
                        taskId = taskId,
                        workerIndex = workerIndex,
                        segment = nextSegment,
                        cookie = task.cookie,
                        referer = task.referer,
                        userAgent = task.userAgent,
                        customHeaders = CustomHeadersParser.parseJson(task.customHeadersJson),
                        keyCache = keyCache,
                        keyFetchMutex = keyFetchMutex,
                        totalDownloadedAtomic = totalDownloadedAtomic,
                        activeThreadsAtomic = activeThreadsAtomic,
                        onFirstByte = { firstByteSignal.complete(Unit) },
                        isLastWorker = { aliveWorkers.get() <= 1 },
                        onConnectionLimitHit = { error ->
                            if (workerIndex > 0 && stopRampUp.compareAndSet(false, true)) {
                                AppLog.d(
                                    DEBUG_TAG,
                                    "HLS task #$taskId Worker #$workerIndex mendeteksi batas koneksi (${error.message}); menghentikan ramp-up"
                                )
                            }
                        },
                        tryScaleDown = { error ->
                            queueMutex.withLock {
                                if (aliveWorkers.get() > 1) {
                                    stopRampUp.set(true)
                                    val remaining = aliveWorkers.decrementAndGet()
                                    inFlight--
                                    segmentQueue.addLast(nextSegment)
                                    signalQueueChangedLocked()
                                    AppLog.d(
                                        DEBUG_TAG,
                                        "HLS task #$taskId scale-down ke $remaining thread karena ${error.message}; " +
                                            "segmen #${nextSegment.segmentIndex} dikembalikan ke antrean"
                                    )
                                    true
                                } else {
                                    false
                                }
                            }
                        }
                    )

                    if (downloadedBytes < 0L) {
                        // Worker scaled down cleanly
                        scaledDown = true
                    } else {
                        firstByteSignal.complete(Unit)
                        repository.markHlsSegmentCompleted(
                            segmentId = nextSegment.id,
                            downloadedBytes = downloadedBytes,
                            isCompleted = true
                        )
                        onSegmentCompleted(nextSegment.id)
                        completedSegmentsAtomic.incrementAndGet()

                        queueMutex.withLock {
                            inFlight--
                            if (segmentQueue.isEmpty() && inFlight == 0) {
                                signalQueueChangedLocked()
                                rampUpJob?.cancel()
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                }

                if (scaledDown) {
                    break
                }
            }
        }

        // Start Worker #0 first (Slow-Start)
        launchWorker(0)

        if (maxWorkers > 1) {
            rampUpJob = launch(Dispatchers.IO) {
                firstByteSignal.await()
                for (workerIndex in 1 until maxWorkers) {
                    delay(RAMP_UP_INTERVAL_MS)
                    if (stopRampUp.get()) break

                    val hasWork = queueMutex.withLock { segmentQueue.isNotEmpty() }
                    if (!hasWork) break

                    aliveWorkers.incrementAndGet()
                    AppLog.d(
                        DEBUG_TAG,
                        "HLS task #$taskId slow-start: menambah Worker #$workerIndex (total worker=${aliveWorkers.get()})"
                    )
                    launchWorker(workerIndex)
                }
            }
        }
    }

    /**
     * Downloads and optionally AES-128 decrypts a single HLS segment with up to 3 retries.
     * Returns downloaded byte count, or -1L if the worker scaled down and re-queued the segment.
     */
    private suspend fun downloadSegmentWithRetry(
        sessionClient: OkHttpClient,
        taskId: Long,
        workerIndex: Int,
        segment: HlsSegmentEntity,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        keyFetchMutex: Mutex,
        totalDownloadedAtomic: AtomicLong,
        activeThreadsAtomic: AtomicInteger,
        onFirstByte: () -> Unit,
        isLastWorker: () -> Boolean,
        onConnectionLimitHit: (Throwable) -> Unit,
        tryScaleDown: suspend (Throwable) -> Boolean
    ): Long {
        var attempt = 0
        var lastError: Throwable? = null

        while (true) {
            currentCoroutineContext().ensureActive()
            val maxRetries = settingsRepository.currentSettings.maxRetries
                .coerceIn(AppSettings.MIN_RETRIES, AppSettings.MAX_RETRIES)
            try {
                return downloadSingleSegmentOnce(
                    sessionClient = sessionClient,
                    segment = segment,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = customHeaders,
                    keyCache = keyCache,
                    keyFetchMutex = keyFetchMutex,
                    totalDownloadedAtomic = totalDownloadedAtomic,
                    activeThreadsAtomic = activeThreadsAtomic,
                    onFirstByte = onFirstByte
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: NonRetryableDownloadException) {
                throw e
            } catch (e: Throwable) {
                StorageSpaceGuard.rethrowIfNoSpace(context, e)
                lastError = e
                val isConnLimit = isConnectionLimitError(e)
                if (isConnLimit) {
                    onConnectionLimitHit(e)
                    if (workerIndex > 0 && attempt >= 1 && !isLastWorker()) {
                        if (tryScaleDown(e)) {
                            return -1L
                        }
                    }
                }
                attempt++
                if (attempt > maxRetries) {
                    break
                }
                val backoffMs = RETRY_BASE_DELAY_MS * (1L shl (attempt - 1).coerceAtMost(4))
                AppLog.w(
                    DEBUG_TAG,
                    "HLS task #$taskId segmen #${segment.segmentIndex} gagal (percobaan $attempt/$maxRetries): ${e.message}. Retry dalam ${backoffMs}ms"
                )
                delay(backoffMs)
            }
        }

        throw lastError ?: IOException(
            localizedString(R.string.error_hls_segment_failed, segment.segmentIndex + 1)
        )
    }

    private suspend fun downloadSingleSegmentOnce(
        sessionClient: OkHttpClient,
        segment: HlsSegmentEntity,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        keyFetchMutex: Mutex,
        totalDownloadedAtomic: AtomicLong,
        activeThreadsAtomic: AtomicInteger,
        onFirstByte: () -> Unit
    ): Long {
        val cipher: Cipher? = segment.keyUri?.takeIf { it.isNotBlank() }?.let { keyUri ->
            val keyBytes = getOrFetchAesKey(
                sessionClient = sessionClient,
                keyUri = keyUri,
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeaders = customHeaders,
                keyCache = keyCache,
                keyFetchMutex = keyFetchMutex
            )
            val ivBytes = resolveIvBytes(segment)
            Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
            }
        }

        val rangeLength = segment.byteRangeLength?.takeIf { it > 0L }
        val rangeOffset = segment.byteRangeOffset ?: 0L
        val requestBuilder = Request.Builder()
            .url(segment.segmentUrl)
            .get()
            .applySessionHeaders(cookie, referer, userAgent, customHeaders)
        if (rangeLength != null) {
            val rangeEnd = rangeOffset + rangeLength - 1L
            requestBuilder.header("Range", "bytes=$rangeOffset-$rangeEnd")
        }
        val request = requestBuilder.build()

        val call = sessionClient.newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }

        val finalFile = File(segment.localFilePath)
        val tempFile = File("${segment.localFilePath}.tmp")
        var markedActive = false
        var attemptNetworkBytes = 0L
        var writtenBytes = 0L
        var succeeded = false

        try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                validateHttpResponse(
                    response.code,
                    localizedString(R.string.error_hls_segment_label, segment.segmentIndex + 1)
                )

                if (rangeLength != null && response.code == 200) {
                    val contentLength = response.header("Content-Length")?.toLongOrNull()
                    if (contentLength != rangeLength) {
                        call.cancel()
                        throw NonRetryableDownloadException(
                            localizedString(R.string.error_hls_segment_range_ignored, segment.segmentIndex + 1)
                        )
                    }
                }

                val body = response.body
                    ?: throw IOException(
                        localizedString(R.string.error_hls_segment_empty_response, segment.segmentIndex + 1)
                    )

                activeThreadsAtomic.incrementAndGet()
                markedActive = true

                if (tempFile.exists()) {
                    tempFile.delete()
                }

                body.byteStream().use { inputStream ->
                    BufferedOutputStream(FileOutputStream(tempFile), IO_BUFFER_SIZE).use { outputStream ->
                        val buffer = ByteArray(IO_BUFFER_SIZE)
                        var notifiedFirstByte = false

                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val bytesRead = inputStream.read(buffer)
                            if (bytesRead == -1) break

                            bandwidthLimiter.acquire(bytesRead)
                            currentCoroutineContext().ensureActive()

                            if (!notifiedFirstByte && bytesRead > 0) {
                                notifiedFirstByte = true
                                onFirstByte()
                            }

                            attemptNetworkBytes += bytesRead
                            totalDownloadedAtomic.addAndGet(bytesRead.toLong())

                            if (cipher != null) {
                                val decrypted = cipher.update(buffer, 0, bytesRead)
                                if (decrypted != null && decrypted.isNotEmpty()) {
                                    outputStream.write(decrypted)
                                    writtenBytes += decrypted.size
                                }
                            } else {
                                outputStream.write(buffer, 0, bytesRead)
                                writtenBytes += bytesRead
                            }
                        }

                        if (cipher != null) {
                            val finalBlock = cipher.doFinal()
                            if (finalBlock != null && finalBlock.isNotEmpty()) {
                                outputStream.write(finalBlock)
                                writtenBytes += finalBlock.size
                            }
                        }
                        outputStream.flush()
                    }
                }
            }

            if (writtenBytes <= 0L || !tempFile.exists() || tempFile.length() <= 0L) {
                throw IOException(
                    localizedString(R.string.error_hls_segment_empty_after_download, segment.segmentIndex + 1)
                )
            }

            if (finalFile.exists()) {
                finalFile.delete()
            }
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }

            succeeded = true
            return finalFile.length()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            StorageSpaceGuard.rethrowIfNoSpace(context, e)
            throw e
        } finally {
            cancelHandle.dispose()
            if (markedActive) {
                activeThreadsAtomic.decrementAndGet()
            }
            if (!succeeded) {
                // Roll back in-flight byte count so retries don't double-count downloadedBytes
                if (attemptNetworkBytes > 0L) {
                    totalDownloadedAtomic.addAndGet(-attemptNetworkBytes)
                }
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }

    private suspend fun downloadInitSegmentWithRetry(
        sessionClient: OkHttpClient,
        url: String,
        destinationFile: File,
        byteRangeOffset: Long? = null,
        byteRangeLength: Long? = null,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ) {
        var attempt = 0
        var lastError: Throwable? = null
        val rangeLength = byteRangeLength?.takeIf { it > 0L }
        val rangeOffset = byteRangeOffset ?: 0L

        while (true) {
            currentCoroutineContext().ensureActive()
            val maxRetries = settingsRepository.currentSettings.maxRetries
                .coerceIn(AppSettings.MIN_RETRIES, AppSettings.MAX_RETRIES)
            val requestBuilder = Request.Builder()
                .url(url)
                .get()
                .applySessionHeaders(cookie, referer, userAgent, customHeaders)
            if (rangeLength != null) {
                val rangeEnd = rangeOffset + rangeLength - 1L
                requestBuilder.header("Range", "bytes=$rangeOffset-$rangeEnd")
            }
            val request = requestBuilder.build()

            val call = sessionClient.newCall(request)
            val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }

            val tempFile = File("${destinationFile.absolutePath}.tmp")
            try {
                call.execute().use { response ->
                    currentCoroutineContext().ensureActive()
                    validateHttpResponse(
                        response.code,
                        localizedString(R.string.error_hls_init_segment_label)
                    )
                    if (rangeLength != null && response.code == 200) {
                        val contentLength = response.header("Content-Length")?.toLongOrNull()
                        if (contentLength != rangeLength) {
                            call.cancel()
                            throw NonRetryableDownloadException(
                                localizedString(R.string.error_hls_init_range_ignored)
                            )
                        }
                    }
                    val body = response.body ?: throw IOException(
                        localizedString(R.string.error_hls_init_empty_response)
                    )

                    body.byteStream().use { input ->
                        BufferedOutputStream(FileOutputStream(tempFile), IO_BUFFER_SIZE).use { output ->
                            val buffer = ByteArray(IO_BUFFER_SIZE)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read == -1) break
                                bandwidthLimiter.acquire(read)
                                currentCoroutineContext().ensureActive()
                                output.write(buffer, 0, read)
                            }
                            output.flush()
                        }
                    }
                }

                if (destinationFile.exists()) destinationFile.delete()
                if (!tempFile.renameTo(destinationFile)) {
                    tempFile.copyTo(destinationFile, overwrite = true)
                    tempFile.delete()
                }
                return
            } catch (e: CancellationException) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
                throw e
            } catch (e: NonRetryableDownloadException) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
                throw e
            } catch (e: Throwable) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
                StorageSpaceGuard.rethrowIfNoSpace(context, e)
                lastError = e
                attempt++
                if (attempt > maxRetries) break
                delay(RETRY_BASE_DELAY_MS * attempt)
            } finally {
                cancelHandle.dispose()
            }
        }

        throw lastError ?: IOException(localizedString(R.string.error_hls_init_failed))
    }

    private suspend fun getOrFetchAesKey(
        sessionClient: OkHttpClient,
        keyUri: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        keyFetchMutex: Mutex
    ): ByteArray {
        keyCache[keyUri]?.let { return it }

        return keyFetchMutex.withLock {
            keyCache[keyUri]?.let { return@withLock it }

            var attempt = 0
            var lastError: Throwable? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                val maxRetries = settingsRepository.currentSettings.maxRetries
                    .coerceIn(AppSettings.MIN_RETRIES, AppSettings.MAX_RETRIES)
                val request = Request.Builder()
                    .url(keyUri)
                    .get()
                    .applySessionHeaders(cookie, referer, userAgent, customHeaders)
                    .build()

                val call = sessionClient.newCall(request)
                val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
                    if (cause != null) call.cancel()
                }

                try {
                    val keyBytes = call.execute().use { response ->
                        currentCoroutineContext().ensureActive()
                        validateHttpResponse(
                            response.code,
                            localizedString(R.string.error_hls_aes_key_label)
                        )
                        response.body?.bytes()
                            ?: throw IOException(localizedString(R.string.error_hls_aes_key_empty))
                    }
                    if (keyBytes.size != AES_128_KEY_BYTES) {
                        throw NonRetryableDownloadException(
                            localizedString(R.string.error_hls_aes_key_invalid_size, keyBytes.size)
                        )
                    }
                    keyCache[keyUri] = keyBytes
                    return@withLock keyBytes
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NonRetryableDownloadException) {
                    throw e
                } catch (e: Throwable) {
                    lastError = e
                    attempt++
                    if (attempt > maxRetries) break
                    delay(RETRY_BASE_DELAY_MS * attempt)
                } finally {
                    cancelHandle.dispose()
                }
            }
            throw lastError ?: IOException(localizedString(R.string.error_hls_aes_key_failed))
        }
    }

    private fun resolveIvBytes(segment: HlsSegmentEntity): ByteArray {
        val rawIv = segment.ivHex?.trim()
        if (!rawIv.isNullOrEmpty()) {
            val cleanedHex = rawIv
                .removePrefix("0x")
                .removePrefix("0X")
                .padStart(32, '0')
                .takeLast(32)
            val bytes = ByteArray(16)
            for (i in 0 until 16) {
                val hi = Character.digit(cleanedHex[i * 2], 16)
                val lo = Character.digit(cleanedHex[i * 2 + 1], 16)
                if (hi == -1 || lo == -1) {
                    throw NonRetryableDownloadException(
                        localizedString(R.string.error_hls_aes_iv_invalid, rawIv)
                    )
                }
                bytes[i] = ((hi shl 4) or lo).toByte()
            }
            return bytes
        }

        // Default RFC 8216 IV: 16-byte big-endian sequence number
        return ByteBuffer.allocate(16)
            .putLong(0L)
            .putLong(segment.segmentIndex.toLong())
            .array()
    }

    private fun formatMediaSequenceAsIvHex(mediaSequence: Long): String {
        return String.format(Locale.US, "0x%032x", mediaSequence)
    }

    private fun resolveExportFileName(originalName: String, extension: String): String {
        val base = originalName
            .replace(Regex("\\.(mp4|ts|m4s|m3u8?)$", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { "hls_video_${System.currentTimeMillis()}" }
        return "$base.$extension"
    }

    private fun validateHttpResponse(code: Int, contextLabel: String) {
        when {
            code in 200..299 -> return
            code == 401 || code == 403 || code == 404 || code == 410 -> {
                throw NonRetryableDownloadException(
                    localizedString(R.string.error_hls_http_expired, code, contextLabel)
                )
            }
            code == 429 || code == 503 -> {
                throw ConnectionLimitException(
                    localizedString(R.string.error_hls_http_rate_limited, code, contextLabel)
                )
            }
            else -> {
                throw IOException(
                    localizedString(R.string.error_hls_http_generic, code, contextLabel)
                )
            }
        }
    }

    private fun localizedString(@StringRes resId: Int, vararg args: Any): String =
        LocaleHelper.localizedContext(context).getString(resId, *args)

    private fun isConnectionLimitError(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 5) {
            if (current is ConnectException ||
                current is SocketTimeoutException ||
                current is ConnectionLimitException
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    private fun Request.Builder.applySessionHeaders(
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Request.Builder {
        val sanitizedUserAgent = MultiThreadDownloadEngine.sanitizeHeaderValue(userAgent)
            ?: BrowserUserAgentProvider.getMobileUserAgent(context)
        header("User-Agent", sanitizedUserAgent)
        MultiThreadDownloadEngine.sanitizeHeaderValue(cookie)?.let { header("Cookie", it) }
        MultiThreadDownloadEngine.sanitizeHeaderValue(referer)?.let { header("Referer", it) }
        CustomHeadersParser.applyToRequestBuilder(this, customHeaders, skipProtectedHeaders = true)
        return this
    }

    private data class TrimmedSegmentSelection(
        val segments: List<HlsSegmentInfo>,
        val windowStartSec: Double,
        val windowEndSec: Double
    )

    private data class PreparedHlsTask(
        val segments: List<HlsSegmentEntity>,
        val trimWindowStartSec: Double? = null
    )

    companion object {
        private const val DEBUG_TAG = "SDM_DEBUG"
        private const val TRIM_WINDOW_META_FILE = "trim_window_start.txt"
        private const val PROGRESS_FLUSH_INTERVAL_MS = 500L
        private const val IO_BUFFER_SIZE = 16 * 1024 // 16 KB
        private const val RAMP_UP_INTERVAL_MS = 450L
        private const val RETRY_BASE_DELAY_MS = 1000L
        private const val AES_128_KEY_BYTES = 16
    }
}
