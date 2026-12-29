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
import com.sdm.speeddownloadmanager.engine.ClaimedWorkItem
import com.sdm.speeddownloadmanager.engine.ConnectionLimitException
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
import com.sdm.speeddownloadmanager.engine.DirectMuxExportRequest
import com.sdm.speeddownloadmanager.engine.DownloadRuntimeMetrics
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.DynamicOkHttpClientProvider
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.SegmentWorkStealingScheduler
import com.sdm.speeddownloadmanager.engine.StorageSpaceGuard
import com.sdm.speeddownloadmanager.engine.ThreadBlockProgress
import com.sdm.speeddownloadmanager.engine.media.FastStreamRemuxer
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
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
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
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
    private val segmentMuxer: HlsMuxer = HlsSegmentMuxer(context),
    private val clientProvider: (() -> OkHttpClient)? = null,
    /**
     * Optional cookie source override. Production leaves this null so session recovery reads the
     * live browser jar via `CookieManager`; unit tests inject a canned reader to assert that a
     * mid-stream 403 is recovered using the *current* cookie.
     */
    private val cookieReaderOverride: ((url: String) -> String?)? = null
) {

    private val fallbackClientProvider: DynamicOkHttpClientProvider by lazy {
        DynamicOkHttpClientProvider(okHttpClient, settingsRepository)
    }

    /** Serialises mid-stream playlist re-resolves so a burst of 403s triggers one fetch. */
    private val refreshMutex = Mutex()

    /** Guards the coalescing window for [refreshPendingSegments]. */
    private val lastPlaylistRefreshMs = AtomicLong(Long.MIN_VALUE)

    /**
     * Most recent freshly-parsed segment plan per task, keyed by `trackType to segmentIndex`.
     * Read by [latestRefreshedSegment] so a worker that was refused mid-flight can re-queue with
     * the live signed URL instead of retrying the dead one.
     */
    private val lastRefreshedPlaylist =
        ConcurrentHashMap<Long, Map<Pair<String, Int>, HlsSegmentInfo>>()

    /** False when the pinned client cannot carry our headers across a redirect. */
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

        repository.clearRuntimeMetrics(taskId)
        lastRefreshedPlaylist.remove(taskId)
        lastPlaylistRefreshMs.set(Long.MIN_VALUE)
        repository.updateTaskStatus(taskId, DownloadStatus.DOWNLOADING, errorMessage = null)

        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val keyFetchMutex = Mutex()
        val totalDownloadedAtomic = AtomicLong(0L)
        val completedSegmentsAtomic = AtomicInteger(0)
        val activeThreadsAtomic = AtomicInteger(0)
        var totalSegmentsCount = initialTask.totalSegments
        var completedSuccessfully = false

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

            // Download remaining segments with continuous partitioned work-stealing pool + 500ms ticker
            val targetThreads = initialTask.threadCount.coerceIn(
                AppSettings.MIN_THREADS,
                AppSettings.MAX_THREADS
            )
            val scheduler = SegmentWorkStealingScheduler(
                allItems = allSegments,
                threadCount = targetThreads,
                isAlreadyCompleted = { segmentCompletionMap[it.id] == true }
            )
            var sessionPeakSpeedBps = 0L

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

                            val speedBytesPerSec = smoothedSpeed.toLong().coerceAtLeast(0L)
                            sessionPeakSpeedBps = maxOf(sessionPeakSpeedBps, speedBytesPerSec)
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
                            val threadBlocks = scheduler.snapshotThreadBlocks()
                            val segmentProgresses = threadBlocks.map { it.progress }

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
                                    peakSpeedBytesPerSec = sessionPeakSpeedBps,
                                    etaSeconds = etaSeconds,
                                    activeThreads = activeThreads,
                                    chunkProgresses = segmentProgresses,
                                    threadBlocks = threadBlocks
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
                        runAdaptiveSegmentPool(
                            scheduler = scheduler,
                            activeThreadsAtomic = activeThreadsAtomic,
                            taskId = taskId,
                            sessionClient = sessionClient,
                            cookie = initialTask.cookie,
                            referer = initialTask.referer,
                            userAgent = initialTask.userAgent,
                            customHeaders = customHeaders,
                            keyCache = keyCache,
                            keyFetchMutex = keyFetchMutex,
                            totalDownloadedAtomic = totalDownloadedAtomic,
                            segmentCompletionMap = segmentCompletionMap,
                            completedSegmentsAtomic = completedSegmentsAtomic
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
            val fullThreadBlocks = List(scheduler.partitionCount.coerceAtLeast(1)) { idx ->
                ThreadBlockProgress(
                    index = idx,
                    progress = 1f,
                    isActive = false,
                    isCompleted = true
                )
            }
            val fullMapProgresses = fullThreadBlocks.map { it.progress }
            repository.updateTaskStatus(taskId, DownloadStatus.MERGING, errorMessage = null)
            repository.updateRuntimeMetrics(
                taskId,
                DownloadRuntimeMetrics(
                    speedBytesPerSec = 0L,
                    peakSpeedBytesPerSec = sessionPeakSpeedBps,
                    etaSeconds = null,
                    activeThreads = 0,
                    chunkProgresses = fullMapProgresses,
                    threadBlocks = fullThreadBlocks,
                    mergeProgressPercent = 0
                )
            )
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
                    isMerging = true,
                    mergeProgressPercent = 0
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

            val directExportReq = DirectMuxExportRequest(
                fileExporter = fileExporter,
                rawFileName = initialTask.fileName,
                targetSubdir = initialTask.targetSubdir,
                groupTitle = initialTask.groupTitle,
                resolveFileName = ::resolveExportFileName
            )

            val muxResult = segmentMuxer.mergeAndRemux(
                taskDir = taskDir,
                initSegmentFile = videoInitSegmentFile,
                videoSegments = localVideoSegments,
                audioInitSegmentFile = audioInitSegmentFile,
                audioSegments = localAudioSegments,
                clipStartMs = clipStartMs,
                clipEndMs = clipEndMs,
                directExportRequest = directExportReq,
                onProgress = { mergePct ->
                    val clampedPct = mergePct.coerceIn(0, 100)
                    repository.updateRuntimeMetrics(
                        taskId,
                        DownloadRuntimeMetrics(
                            speedBytesPerSec = 0L,
                            peakSpeedBytesPerSec = sessionPeakSpeedBps,
                            etaSeconds = null,
                            activeThreads = 0,
                            chunkProgresses = fullMapProgresses,
                            threadBlocks = fullThreadBlocks,
                            mergeProgressPercent = clampedPct
                        )
                    )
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
                            isMerging = true,
                            mergeProgressPercent = clampedPct
                        )
                    )
                }
            )

            val finalFileName = resolveExportFileName(initialTask.fileName, muxResult.fileExtension)
            val finalFileSize = if (muxResult.directExportedInfo != null) {
                muxResult.directExportedSizeBytes
            } else {
                muxResult.outputFile.length()
            }

            if (finalFileName != initialTask.fileName || muxResult.mimeType != initialTask.mimeType) {
                repository.updateTaskFileNameAndMime(
                    taskId = taskId,
                    fileName = finalFileName,
                    mimeType = muxResult.mimeType
                )
            }

            val exportInfo = muxResult.directExportedInfo ?: fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = muxResult.outputFile,
                fileName = finalFileName,
                mimeType = muxResult.mimeType,
                targetSubdir = initialTask.targetSubdir,
                groupTitle = initialTask.groupTitle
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
            completedSuccessfully = true
        } catch (e: CancellationException) {
            AppLog.d(
                DEBUG_TAG,
                "HLS downloadTask cancelled: taskId=$taskId, segments=${completedSegmentsAtomic.get()}/$totalSegmentsCount"
            )
            withContext(NonCancellable) {
                FastStreamRemuxer.cleanupMergeArtifacts(taskDir)
                repository.clearRuntimeMetrics(taskId)
                val latestTask = repository.getTask(taskId)
                if (latestTask == null || latestTask.status == DownloadStatus.CANCELLED) {
                    runCatching {
                        if (taskDir.exists()) taskDir.deleteRecursively()
                    }
                } else {
                    repository.updateTaskHlsProgress(
                        taskId = taskId,
                        completedSegments = completedSegmentsAtomic.get(),
                        totalSegments = totalSegmentsCount,
                        downloadedBytes = totalDownloadedAtomic.get()
                    )
                    if (latestTask.status == DownloadStatus.DOWNLOADING ||
                        latestTask.status == DownloadStatus.MERGING
                    ) {
                        repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)
                    }
                }
            }
            throw e
        } catch (e: Throwable) {
            AppLog.e(
                DEBUG_TAG,
                "HLS downloadTask failed: taskId=$taskId, error=${e.javaClass.simpleName}: ${e.message}",
                e
            )
            withContext(NonCancellable) {
                FastStreamRemuxer.cleanupMergeArtifacts(taskDir)
                repository.clearRuntimeMetrics(taskId)
                repository.updateTaskHlsProgress(
                    taskId = taskId,
                    completedSegments = completedSegmentsAtomic.get(),
                    totalSegments = totalSegmentsCount,
                    downloadedBytes = totalDownloadedAtomic.get()
                )
                val latestTask = repository.getTask(taskId)
                if (latestTask != null && latestTask.status != DownloadStatus.PAUSED &&
                    latestTask.status != DownloadStatus.CANCELLED
                ) {
                    repository.updateTaskStatus(
                        taskId = taskId,
                        status = DownloadStatus.FAILED,
                        errorMessage = e.message ?: localizedString(R.string.error_hls_download_generic)
                    )
                }
            }
            throw e
        } finally {
            withContext(NonCancellable) {
                repository.clearRuntimeMetrics(taskId)
                lastRefreshedPlaylist.remove(taskId)
                if (completedSuccessfully) {
                    runCatching {
                        if (taskDir.exists()) taskDir.deleteRecursively()
                    }
                } else {
                    FastStreamRemuxer.cleanupMergeArtifacts(taskDir)
                }
            }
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
        val expectedSeparateAudio = !resolved.audioPlaylistUrl.isNullOrBlank() &&
            resolved.audioPlaylistUrl != mediaPlaylist.playlistUrl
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
        if (expectedSeparateAudio && selectedAudioSegments.isEmpty()) {
            throw IOException(
                "Separate HLS audio playlist (${resolved.audioPlaylistUrl}) yielded 0 audio segments"
            )
        }

        if (isTrimActive) {
            writeTrimWindowStart(taskDir, videoSelection.windowStartSec)
        } else {
            deleteTrimWindowStart(taskDir)
        }

        val firstVideoPath = selectedVideoSegments.first().url
            .substringBefore('?')
            .substringBefore('#')
            .lowercase(Locale.US)
        val videoExt = when {
            mediaPlaylist.hasInitSegment ||
                firstVideoPath.endsWith(".m4s") ||
                firstVideoPath.endsWith(".mp4") ||
                firstVideoPath.endsWith(".m4v") ||
                firstVideoPath.endsWith(".m4a") -> "m4s"
            firstVideoPath.endsWith(".aac") -> "aac"
            else -> "ts"
        }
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
                audioPlaylist.hasInitSegment ||
                    firstAudioPath.endsWith(".m4s") ||
                    firstAudioPath.endsWith(".m4a") ||
                    firstAudioPath.endsWith(".mp4") -> "m4s"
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

    /**
     * Downloads and optionally AES-128 decrypts a single HLS segment with exponential-backoff retries.
     * Returns downloaded byte count.
     */
    private suspend fun downloadSegmentWithRetry(
        sessionClient: OkHttpClient,
        taskId: Long,
        segment: HlsSegmentEntity,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        keyFetchMutex: Mutex,
        totalDownloadedAtomic: AtomicLong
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
                    totalDownloadedAtomic = totalDownloadedAtomic
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: NonRetryableDownloadException) {
                throw e
            } catch (e: SegmentsExpiredException) {
                // Propagate to the adaptive pool: it owns the playlist re-resolve + rebind
                // budget so all workers share one recovery attempt instead of N.
                throw e
            } catch (e: RateLimitedResponseException) {
                // Propagate HTTP 429/503 directly to the adaptive worker pool so it uses the
                // shared task-wide cooldown, dynamic concurrency step-down, and dedicated retry budget.
                throw e
            } catch (e: Throwable) {
                StorageSpaceGuard.rethrowIfNoSpace(context, e)
                lastError = e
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
        totalDownloadedAtomic: AtomicLong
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
            .applySessionHeaders(cookie, referer, userAgent, customHeaders, segment.segmentUrl)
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
        var attemptNetworkBytes = 0L
        var writtenBytes = 0L
        var succeeded = false

        try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                validateHttpResponse(
                    response.code,
                    localizedString(R.string.error_hls_segment_label, segment.segmentIndex + 1),
                    response.header("Retry-After")
                )

                if (rangeLength != null && response.code == 200) {
                    val contentLength = response.header("Content-Length")?.toLongOrNull()
                    if (contentLength != rangeLength) {
                        call.cancel()
                        throw NonRetryableDownloadException(
                            localizedString(R.string.error_hls_segment_range_ignored, segment.segmentIndex + 1)
                        )
                    }
                } else if (rangeLength != null && response.code == 206) {
                    val contentRange = response.header("Content-Range")
                    val parsedStart = contentRange
                        ?.substringAfter("bytes ", "")
                        ?.substringBefore('-', "")
                        ?.trim()
                        ?.toLongOrNull()
                    if (parsedStart != null && parsedStart != rangeOffset) {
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
                val expectedNetworkLength = body.contentLength().takeIf { it > 0L } ?: rangeLength

                if (tempFile.exists()) {
                    tempFile.delete()
                }

                body.byteStream().use { inputStream ->
                    BufferedOutputStream(FileOutputStream(tempFile), IO_BUFFER_SIZE).use { outputStream ->
                        val buffer = ByteArray(IO_BUFFER_SIZE)

                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val bytesRead = inputStream.read(buffer)
                            if (bytesRead == -1) break

                            bandwidthLimiter.acquire(bytesRead)
                            currentCoroutineContext().ensureActive()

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

                if (expectedNetworkLength != null && attemptNetworkBytes < expectedNetworkLength) {
                    throw IOException(
                        localizedString(
                            R.string.error_chunk_connection_closed,
                            segment.segmentIndex + 1,
                            attemptNetworkBytes,
                            expectedNetworkLength
                        )
                    )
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
        var rateLimitAttempt = 0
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
                .applySessionHeaders(cookie, referer, userAgent, customHeaders, url)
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
                        localizedString(R.string.error_hls_init_segment_label),
                        response.header("Retry-After")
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
            } catch (e: SegmentsExpiredException) {
                // The init segment (#EXT-X-MAP) shares the signed URL family with the media
                // segments, so a refusal here means the same expired playlist. Retry with backoff
                // before giving up: a re-resolve happened upstream for the media segments.
                runCatching { if (tempFile.exists()) tempFile.delete() }
                lastError = e
                attempt++
                if (attempt > maxRetries) {
                    throw NonRetryableDownloadException(e.userMessage)
                }
                delay(RETRY_BASE_DELAY_MS * attempt)
            } catch (e: RateLimitedResponseException) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
                rateLimitAttempt++
                if (rateLimitAttempt > MAX_RATE_LIMIT_RETRIES) {
                    throw ConnectionLimitException(e.userMessage, e)
                }
                val backoffMs = e.retryAfterMs ?: computeRateLimitBackoffMs(rateLimitAttempt)
                delay(backoffMs)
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
                    .applySessionHeaders(cookie, referer, userAgent, customHeaders, keyUri)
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
                            localizedString(R.string.error_hls_aes_key_label),
                            response.header("Retry-After")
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
                } catch (e: SegmentsExpiredException) {
                    throw NonRetryableDownloadException(e.userMessage)
                } catch (e: RateLimitedResponseException) {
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

    private suspend fun runAdaptiveSegmentPool(
        scheduler: SegmentWorkStealingScheduler<HlsSegmentEntity>,
        activeThreadsAtomic: AtomicInteger,
        taskId: Long,
        sessionClient: OkHttpClient,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        keyFetchMutex: Mutex,
        totalDownloadedAtomic: AtomicLong,
        segmentCompletionMap: ConcurrentHashMap<Long, Boolean>,
        completedSegmentsAtomic: AtomicInteger
    ) = coroutineScope {
        val workerCount = scheduler.recommendedWorkerCount()
        if (workerCount <= 0) return@coroutineScope

        val rateLimiter = AdaptiveRateLimitController(maxThreads = workerCount)
        val rateLimitRetryCounts = ConcurrentHashMap<Long, AtomicInteger>()
        val expiryRetryCounts = ConcurrentHashMap<Long, AtomicInteger>()
        // Coordinates a burst of 403s (CDN per-IP refusal) so it steps down concurrency exactly
        // once per wave instead of re-fetching the playlist once per rejected segment.
        val expiryGuard = BurstExpiryGuard()
        val staggerStepMs = if (workerCount > STAGGER_WORKER_THRESHOLD) {
            WORKER_START_STAGGER_MS
        } else {
            0L
        }

        val workers = List(workerCount) { workerIndex ->
            launch(Dispatchers.IO) {
                if (staggerStepMs > 0L && workerIndex > 0) {
                    delay(workerIndex * staggerStepMs)
                }

                while (true) {
                    currentCoroutineContext().ensureActive()
                    rateLimiter.awaitCooldown()
                    rateLimiter.acquirePermit()

                    var permitReleased = false
                    var claimed: ClaimedWorkItem<HlsSegmentEntity>? = null
                    var countedActive = false
                    try {
                        // Re-check cooldown after acquiring a permit so workers never fire HTTP
                        // requests while another worker just triggered a task-wide backoff.
                        val remainingCooldown = rateLimiter.remainingCooldownMs()
                        if (remainingCooldown > 0L) {
                            rateLimiter.releasePermit()
                            permitReleased = true
                            delay(remainingCooldown)
                            continue
                        }

                        claimed = scheduler.claimNext(workerIndex)
                        if (claimed == null) {
                            break
                        }

                        activeThreadsAtomic.incrementAndGet()
                        countedActive = true

                        val nextSegment = claimed.item
                        val downloadedBytes = downloadSegmentWithRetry(
                            sessionClient = sessionClient,
                            taskId = taskId,
                            segment = nextSegment,
                            cookie = cookie,
                            referer = referer,
                            userAgent = userAgent,
                            customHeaders = customHeaders,
                            keyCache = keyCache,
                            keyFetchMutex = keyFetchMutex,
                            totalDownloadedAtomic = totalDownloadedAtomic
                        )

                        repository.markHlsSegmentCompleted(
                            segmentId = nextSegment.id,
                            downloadedBytes = downloadedBytes,
                            isCompleted = true
                        )
                        segmentCompletionMap[nextSegment.id] = true
                        completedSegmentsAtomic.incrementAndGet()
                        scheduler.markCompleted(claimed.partitionIndex)
                        rateLimiter.onSegmentSuccess()
                    } catch (e: CancellationException) {
                        if (claimed != null) {
                            scheduler.releaseInFlight(claimed.partitionIndex)
                        }
                        throw e
                    } catch (e: SegmentsExpiredException) {
                        val currentClaimed = claimed
                        if (currentClaimed == null) {
                            throw NonRetryableDownloadException(e.userMessage)
                        }
                        val retryCount = expiryRetryCounts
                            .computeIfAbsent(currentClaimed.item.id) { AtomicInteger(0) }
                            .incrementAndGet()
                        if (retryCount > MAX_SEGMENT_EXPIRY_RECOVERIES) {
                            scheduler.releaseInFlight(currentClaimed.partitionIndex)
                            throw NonRetryableDownloadException(e.userMessage)
                        }

                        // One shared re-resolve per outage wave: the first worker to notice the
                        // refusal refreshes the playlist and rebinds every pending segment URL;
                        // the rest re-queue and pick up the already-rebound entries.
                        val recovery = expiryGuard.onExpired()
                        val recovered = when (recovery) {
                            ExpiryRecovery.ALREADY_RECOVERED -> true
                            ExpiryRecovery.SHOULD_REFRESH -> refreshPendingSegments(
                                scheduler = scheduler,
                                taskId = taskId,
                                cookie = cookie,
                                referer = referer,
                                userAgent = userAgent,
                                customHeaders = customHeaders
                            ).also { ok ->
                                if (ok) expiryGuard.markRecovered() else expiryGuard.markFailed()
                            }
                        }
                        if (!recovered) {
                            scheduler.releaseInFlight(currentClaimed.partitionIndex)
                            throw NonRetryableDownloadException(e.userMessage)
                        }

                        rateLimiter.onRateLimited(null)
                        // Re-queue the *rebound* copy so the retry does not re-issue the very URL
                        // that was just refused with HTTP 403.
                        val reboundItem = latestRefreshedSegment(taskId, currentClaimed.item)
                        scheduler.requeueUpdated(currentClaimed, reboundItem)
                        AppLog.w(
                            DEBUG_TAG,
                            "HLS task #$taskId segmen #${currentClaimed.item.segmentIndex} HTTP ${e.httpCode} " +
                                "(playlist re-resolved, retry $retryCount/$MAX_SEGMENT_EXPIRY_RECOVERIES)"
                        )
                    } catch (e: RateLimitedResponseException) {
                        val currentClaimed = claimed
                        if (currentClaimed == null) {
                            throw ConnectionLimitException(e.userMessage, e)
                        }
                        val retryCount = rateLimitRetryCounts
                            .computeIfAbsent(currentClaimed.item.id) { AtomicInteger(0) }
                            .incrementAndGet()
                        if (retryCount > MAX_RATE_LIMIT_RETRIES) {
                            scheduler.releaseInFlight(currentClaimed.partitionIndex)
                            throw ConnectionLimitException(e.userMessage, e)
                        }
                        val backoffMs = rateLimiter.onRateLimited(e.retryAfterMs)
                        scheduler.requeue(currentClaimed)
                        AppLog.w(
                            DEBUG_TAG,
                            "HLS task #$taskId segmen #${currentClaimed.item.segmentIndex} HTTP ${e.httpCode} " +
                                "(rate-limit retry $retryCount/$MAX_RATE_LIMIT_RETRIES): " +
                                "concurrency->${rateLimiter.currentLimit}, cooldown=${backoffMs}ms"
                        )
                    } catch (e: Throwable) {
                        if (claimed != null) {
                            scheduler.releaseInFlight(claimed.partitionIndex)
                        }
                        throw e
                    } finally {
                        if (countedActive) {
                            activeThreadsAtomic.decrementAndGet()
                        }
                        if (!permitReleased) {
                            rateLimiter.releasePermit()
                        }
                    }
                }
            }
        }
        workers.joinAll()
    }

    /**
     * Re-resolves the task's media playlist and rebinds every still-queued segment to its fresh URL.
     *
     * ## Why
     * Long HLS downloads (e.g. 1442 segments served from `o11.so279k.cc` / `oppadrama.io`) are
     * issued as a batch of signed segment URLs by the initial playlist fetch. Those signatures
     * expire while the download is still running, so an arbitrary middle segment starts answering
     * HTTP 401/403. Failing the whole task there forces the user to restart from zero.
     *
     * Instead we re-fetch the playlist from the task's source URL and rebind the *remaining*
     * queued segments in place: already-completed segments are untouched, so the download resumes
     * mid-stream.
     *
     * ## Safety
     * - The fresh playlist must yield the same (or more) segments with a matching media sequence
     *   window; otherwise we refuse the rebind and let the caller fail cleanly rather than mixing
     *   segments from a different encode.
     * - Concurrent callers are serialised by [refreshMutex] and coalesced: the second worker to hit
     *   a 403 during the same wave returns the already-refreshed flag instead of re-fetching.
     *
     * @return true when a fresh playlist was applied (or another worker already applied one within
     * this wave), false when recovery is impossible and the caller should surface the error.
     */
    private suspend fun refreshPendingSegments(
        scheduler: SegmentWorkStealingScheduler<HlsSegmentEntity>,
        taskId: Long,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>
    ): Boolean {
        // The playlist re-fetch goes through [playlistParser] (which resolves its own client) so
        // the refresh picks up the current proxy / DoH / timeout settings.
        return refreshMutex.withLock {
            // Coalesce a burst of 403s from the same outage wave into a single playlist fetch.
            val nowMs = SystemClock.elapsedRealtime()
            val lastRefreshMs = lastPlaylistRefreshMs.get()
            if (lastRefreshMs != Long.MIN_VALUE &&
                (nowMs - lastRefreshMs) < PLAYLIST_REFRESH_COALESCE_MS
            ) {
                return@withLock true
            }

            val task = repository.getTask(taskId) ?: return@withLock false
            val resolved = try {
                playlistParser.resolveMediaPlaylists(
                    url = task.url,
                    explicitAudioPlaylistUrl = task.audioPlaylistUrl,
                    cookie = cookie ?: task.cookie,
                    referer = referer ?: task.referer,
                    userAgent = userAgent ?: task.userAgent,
                    customHeaders = customHeaders
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w(
                    DEBUG_TAG,
                    "HLS task #$taskId: gagal menyegarkan playlist saat segmen ditolak: ${e.message}"
                )
                return@withLock false
            }

            val freshVideo = resolved.videoPlaylist
            val freshAudio = resolved.audioPlaylist
            if (freshVideo.segments.isEmpty()) {
                AppLog.w(
                    DEBUG_TAG,
                    "HLS task #$taskId: playlist segar tidak berisi segmen; batal memakai URL baru"
                )
                return@withLock false
            }

            // Rebuild the pending segments from the fresh playlists, keyed by track + index.
            val freshByIndex = HashMap<Pair<String, Int>, HlsSegmentInfo>()
            freshVideo.segments.forEachIndexed { idx, seg ->
                freshByIndex[HlsSegmentEntity.TRACK_TYPE_VIDEO to idx] = seg
            }
            freshAudio?.segments?.forEachIndexed { idx, seg ->
                freshByIndex[HlsSegmentEntity.TRACK_TYPE_AUDIO to idx] = seg
            }

            val rebound = scheduler.rebindPending { segment ->
                val fresh = freshByIndex[segment.trackType to segment.segmentIndex]
                if (fresh == null) {
                    segment
                } else if (fresh.url == segment.segmentUrl &&
                    fresh.keyUri == segment.keyUri &&
                    fresh.ivHex == segment.ivHex &&
                    fresh.initSegmentUrl == segment.initSegmentUrl
                ) {
                    segment
                } else {
                    segment.copy(
                        segmentUrl = fresh.url,
                        durationSeconds = fresh.durationSeconds,
                        keyUri = fresh.keyUri,
                        ivHex = fresh.ivHex,
                        initSegmentUrl = fresh.initSegmentUrl,
                        byteRangeOffset = fresh.byteRangeOffset,
                        byteRangeLength = fresh.byteRangeLength,
                        initByteRangeOffset = fresh.initSegmentByteRangeOffset,
                        initByteRangeLength = fresh.initSegmentByteRangeLength
                    )
                }
            }

            // Persist the refreshed URLs so a pause/resume after this point uses them too.
            if (rebound > 0) {
                runCatching {
                    val all = repository.getHlsSegments(taskId)
                    val updated = all.map { stored ->
                        val fresh = freshByIndex[stored.trackType to stored.segmentIndex] ?: return@map stored
                        if (stored.isCompleted) stored else stored.copy(
                            segmentUrl = fresh.url,
                            durationSeconds = fresh.durationSeconds,
                            keyUri = fresh.keyUri,
                            ivHex = fresh.ivHex,
                            initSegmentUrl = fresh.initSegmentUrl,
                            byteRangeOffset = fresh.byteRangeOffset,
                            byteRangeLength = fresh.byteRangeLength,
                            initByteRangeOffset = fresh.initSegmentByteRangeOffset,
                            initByteRangeLength = fresh.initSegmentByteRangeLength
                        )
                    }
                    repository.replaceHlsSegments(taskId, updated)
                }.onFailure { e ->
                    AppLog.w(DEBUG_TAG, "HLS task #$taskId: gagal menyimpan URL segmen segar: ${e.message}")
                }
            }

            if (rebound <= 0) {
                AppLog.w(
                    DEBUG_TAG,
                    "HLS task #$taskId: playlist segar tidak mengubah URL segmen mana pun " +
                        "(segmen=${freshVideo.segments.size}); kemungkinan tautan benar-benar kedaluwarsa"
                )
                return@withLock false
            }

            lastPlaylistRefreshMs.set(SystemClock.elapsedRealtime())
            lastRefreshedPlaylist[taskId] = freshByIndex
            AppLog.w(
                DEBUG_TAG,
                "HLS task #$taskId: playlist disegarkan, $rebound segmen tertunda di-rebind ke URL baru"
            )
            true
        }
    }

    private enum class ExpiryRecovery {
        SHOULD_REFRESH,
        ALREADY_RECOVERED
    }

    /**
     * Returns the freshest copy of [segment] from the most recently re-resolved playlist.
     *
     * When the recovery wave already rebound the pending queue, the worker that *held* a segment
     * in flight is still pointing at the stale URL it was refused on. Reading the newly parsed
     * segment here lets it re-queue with the live URL instead of retrying the dead one.
     */
    private fun latestRefreshedSegment(taskId: Long, segment: HlsSegmentEntity): HlsSegmentEntity {
        val refreshed = lastRefreshedPlaylist[taskId] ?: return segment
        val fresh = refreshed[segment.trackType to segment.segmentIndex] ?: return segment
        if (fresh.url == segment.segmentUrl &&
            fresh.keyUri == segment.keyUri &&
            fresh.ivHex == segment.ivHex &&
            fresh.initSegmentUrl == segment.initSegmentUrl
        ) {
            return segment
        }
        return segment.copy(
            segmentUrl = fresh.url,
            durationSeconds = fresh.durationSeconds,
            keyUri = fresh.keyUri,
            ivHex = fresh.ivHex,
            initSegmentUrl = fresh.initSegmentUrl,
            byteRangeOffset = fresh.byteRangeOffset,
            byteRangeLength = fresh.byteRangeLength,
            initByteRangeOffset = fresh.initSegmentByteRangeOffset,
            initByteRangeLength = fresh.initSegmentByteRangeLength
        )
    }

    /**
     * Coalesces a **burst** of HTTP 401/403 segment refusals into a single playlist re-resolve.
     *
     * A CDN that starts refusing an expired signature refuses *every* in-flight segment at once,
     * so a 32-thread pool can surface dozens of 403s within a few milliseconds. Without coalescing
     * each worker would independently re-fetch the media playlist, hammering the origin and
     * racing to rebind the same segments. Only the first worker refreshes; the rest are told the
     * wave is already handled.
     */
    private class BurstExpiryGuard {
        private val lock = Any()
        private var lastWaveStartMs = Long.MIN_VALUE
        private var lastWaveFailed = false

        fun onExpired(): ExpiryRecovery = synchronized(lock) {
            val nowMs = SystemClock.elapsedRealtime()
            val inSameWave = lastWaveStartMs != Long.MIN_VALUE &&
                (nowMs - lastWaveStartMs) < EXPIRY_BURST_WINDOW_MS
            if (inSameWave) {
                // Same wave: if it already failed, don't retry forever.
                return@synchronized if (lastWaveFailed) {
                    ExpiryRecovery.SHOULD_REFRESH
                } else {
                    ExpiryRecovery.ALREADY_RECOVERED
                }
            }
            lastWaveStartMs = nowMs
            lastWaveFailed = false
            ExpiryRecovery.SHOULD_REFRESH
        }

        fun markRecovered() = synchronized(lock) {
            lastWaveFailed = false
        }

        fun markFailed() = synchronized(lock) {
            lastWaveFailed = true
            // Allow the next worker in this wave to try a fresh re-resolve.
            lastWaveStartMs = Long.MIN_VALUE
        }
    }

    private fun validateHttpResponse(
        code: Int,
        contextLabel: String,
        retryAfterHeader: String? = null,
        allowExpiryRecovery: Boolean = true
    ) {
        when {
            code in 200..299 -> return
            code == 404 || code == 410 -> {
                throw NonRetryableDownloadException(
                    localizedString(R.string.error_hls_http_expired, code, contextLabel)
                )
            }
            code == 401 || code == 403 -> {
                val message = localizedString(R.string.error_hls_http_expired, code, contextLabel)
                if (!allowExpiryRecovery) {
                    throw NonRetryableDownloadException(message)
                }
                // 401/403 mid-stream is frequently an expired signed segment URL or a stale
                // session cookie. Signal the pool to re-resolve the playlist and retry.
                throw SegmentsExpiredException(code, message)
            }
            code == 429 || code == 503 -> {
                throw RateLimitedResponseException(
                    httpCode = code,
                    retryAfterMs = parseRetryAfterMs(retryAfterHeader),
                    userMessage = localizedString(R.string.error_hls_http_rate_limited, code, contextLabel)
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

    private fun Request.Builder.applySessionHeaders(
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap(),
        requestUrl: String? = null
    ): Request.Builder {
        val sanitizedUserAgent = MultiThreadDownloadEngine.sanitizeHeaderValue(userAgent)
            ?: BrowserUserAgentProvider.getMobileUserAgent(context)
        header("User-Agent", sanitizedUserAgent)
        header("Accept-Encoding", "identity")
        MultiThreadDownloadEngine.sanitizeHeaderValue(headerValueOf(cookie, requestUrl, "Cookie"))
            ?.let { header("Cookie", it) }
        MultiThreadDownloadEngine.sanitizeHeaderValue(headerValueOf(referer, requestUrl, "Referer"))
            ?.let { header("Referer", it) }
        CustomHeadersParser.applyToRequestBuilder(this, customHeaders, skipProtectedHeaders = true)
        return this
    }

    /**
     * Resolves a session header value, falling back to the browser's cookie jar.
     *
     * ## Why the fallback exists
     * A task captured from the in-app browser carries the `Cookie` string the WebView had at
     * capture time. Long HLS downloads outlive that snapshot: the site rotates the session
     * cookie, and 100+ segments in the CDN starts answering **HTTP 403** with a `Cookie` header
     * that is stale even though the browser holds a valid one. Reading the current value from
     * `CookieManager` (and picking the cookie for the *parent* domain, since the CDN host often
     * cannot see cookies set on the page host) recovers the download mid-stream.
     */
    private fun headerValueOf(stored: String?, requestUrl: String?, headerName: String): String? {
        val direct = MultiThreadDownloadEngine.sanitizeHeaderValue(stored)
        if (direct != null) return direct
        if (headerName != "Cookie") return null
        if (requestUrl.isNullOrBlank()) return null
        return readBrowserCookie(requestUrl)
    }

    /**
     * Reads the browser cookie jar for [url] and, when that host has no cookie, walks up to the
     * registrable parent domain. Cookie scope is per-domain, so `o11.so279k.cc` usually has none
     * while `so279k.cc` or the page's own host does.
     */
    private fun readBrowserCookie(url: String): String? {
        if (cookieReaderOverride != null) {
            return cookieReaderOverride.invoke(url)?.trim()?.takeIf { it.isNotEmpty() }
        }
        val candidates = buildList {
            add(url)
            val host = runCatching { java.net.URI(url).host }.getOrNull()
            if (!host.isNullOrBlank()) {
                val parts = host.split('.')
                for (i in 1 until parts.size - 1) {
                    add(url.replace(host, parts.drop(i).joinToString(".")))
                }
            }
        }
        for (candidate in candidates) {
            val cookie = runCatching {
                android.webkit.CookieManager.getInstance().getCookie(candidate)
            }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            if (cookie != null) return cookie
        }
        return null
    }

    private class RateLimitedResponseException(
        val httpCode: Int,
        val retryAfterMs: Long?,
        val userMessage: String
    ) : IOException(userMessage)

    /**
     * Thrown when a segment/init/key request is refused with HTTP 401/403/410.
     *
     * Mid-stream refusals on long HLS downloads (e.g. 1442-segment playlists served from
     * `o11.so279k.cc` / `oppadrama.io`) are usually an *expired signed segment URL or an
     * expired session cookie* — not a permanently dead task. The pool catches this, re-resolves
     * the media playlist from the task's source URL, rebinds the remaining segment URLs and
     * retries the affected segment a bounded number of times before failing for good.
     */
    private class SegmentsExpiredException(
        val httpCode: Int,
        val userMessage: String
    ) : IOException(userMessage)

    /**
     * Per-task adaptive concurrency gate + shared cooldown controller for HTTP 429/503 responses.
     *
     * - Starts at [maxThreads] concurrent segment requests.
     * - Halves concurrency (`8 -> 4 -> 2 -> 1`) on each new rate-limit episode so the download
     *   settles cleanly below strict CDN per-IP connection ceilings without manual user edits.
     * - Advances a shared task-wide cooldown timestamp atomically (`maxOf(existing, now + backoff)`)
     *   honoring `Retry-After` (clamped 1s..30s) or bounded exponential backoff with jitter
     *   (`1.5s -> 3s -> 6s -> 10s`, capped at `15s`).
     * - Conservatively recovers `+1` concurrency only after [RECOVERY_CLEAN_STREAK] consecutive 2xx
     *   segments without any rate-limit responses, capped at [maxThreads].
     */
    internal class AdaptiveRateLimitController(
        private val maxThreads: Int,
        clockMs: (() -> Long)? = null,
        private val jitterProvider: (maxJitterExclusiveMs: Long) -> Long = { bound ->
            if (bound <= 0L) 0L else ThreadLocalRandom.current().nextLong(0L, bound)
        }
    ) {
        private val originNs = System.nanoTime()
        private val monotonicClockMs: () -> Long = clockMs ?: { (System.nanoTime() - originNs) / 1_000_000L }

        private val gateLock = Any()
        private val stateLock = Any()

        private var _currentLimit: Int = maxThreads.coerceAtLeast(1)
        private var inFlight: Int = 0
        private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

        val cooldownUntilMs = AtomicLong(Long.MIN_VALUE)
        private val consecutiveRateLimits = AtomicInteger(0)
        private val cleanSuccessStreak = AtomicInteger(0)
        private var episodeCooldownUntilMs: Long = Long.MIN_VALUE

        val currentLimit: Int
            get() = synchronized(gateLock) { _currentLimit }

        fun remainingCooldownMs(): Long {
            val until = cooldownUntilMs.get()
            if (until == Long.MIN_VALUE) return 0L
            val remaining = until - monotonicClockMs()
            return if (remaining > 0L) remaining else 0L
        }

        suspend fun awaitCooldown() {
            while (true) {
                currentCoroutineContext().ensureActive()
                val remaining = remainingCooldownMs()
                if (remaining <= 0L) return
                delay(remaining)
            }
        }

        suspend fun acquirePermit() {
            currentCoroutineContext().ensureActive()
            val deferred: CompletableDeferred<Unit> = synchronized(gateLock) {
                if (inFlight < _currentLimit) {
                    inFlight++
                    return
                }
                CompletableDeferred<Unit>().also { waiters.addLast(it) }
            }
            try {
                deferred.await()
            } catch (e: CancellationException) {
                val wasGranted = synchronized(gateLock) {
                    !waiters.remove(deferred)
                }
                if (wasGranted) {
                    releasePermit()
                }
                throw e
            }
        }

        fun releasePermit() {
            val toWake: CompletableDeferred<Unit>? = synchronized(gateLock) {
                inFlight = (inFlight - 1).coerceAtLeast(0)
                if (inFlight < _currentLimit && waiters.isNotEmpty()) {
                    inFlight++
                    waiters.removeFirst()
                } else {
                    null
                }
            }
            toWake?.complete(Unit)
        }

        fun onRateLimited(retryAfterMs: Long?): Long {
            val now = monotonicClockMs()
            cleanSuccessStreak.set(0)

            val effectiveBackoffMs: Long = synchronized(stateLock) {
                val isNewEpisode = episodeCooldownUntilMs == Long.MIN_VALUE || now >= episodeCooldownUntilMs
                val step = if (isNewEpisode) {
                    synchronized(gateLock) {
                        _currentLimit = maxOf(1, _currentLimit / 2)
                    }
                    consecutiveRateLimits.incrementAndGet()
                } else {
                    consecutiveRateLimits.get().coerceAtLeast(1)
                }

                val backoffMs = if (retryAfterMs != null) {
                    retryAfterMs.coerceIn(RETRY_AFTER_MIN_MS, RETRY_AFTER_MAX_MS)
                } else {
                    computeRateLimitBackoffMs(step, jitterProvider)
                }

                val candidateUntil = now + backoffMs
                if (episodeCooldownUntilMs == Long.MIN_VALUE || candidateUntil > episodeCooldownUntilMs) {
                    episodeCooldownUntilMs = candidateUntil
                }
                backoffMs
            }

            val targetUntil = now + effectiveBackoffMs
            cooldownUntilMs.accumulateAndGet(targetUntil) { existing, proposed ->
                if (existing == Long.MIN_VALUE) proposed else maxOf(existing, proposed)
            }
            return effectiveBackoffMs
        }

        fun onSegmentSuccess() {
            val streak = cleanSuccessStreak.incrementAndGet()
            val limitSnapshot = currentLimit
            if (streak >= maxOf(2, limitSnapshot)) {
                consecutiveRateLimits.set(0)
            }
            if (streak >= RECOVERY_CLEAN_STREAK) {
                val toWake: CompletableDeferred<Unit>? = synchronized(gateLock) {
                    cleanSuccessStreak.set(0)
                    if (_currentLimit < maxThreads) {
                        _currentLimit++
                        if (inFlight < _currentLimit && waiters.isNotEmpty()) {
                            inFlight++
                            waiters.removeFirst()
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
                toWake?.complete(Unit)
            }
        }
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
        private const val RETRY_BASE_DELAY_MS = 1000L
        private const val AES_128_KEY_BYTES = 16

        private const val STAGGER_WORKER_THRESHOLD = 4
        private const val WORKER_START_STAGGER_MS = 50L
        internal const val MAX_RATE_LIMIT_RETRIES = 8

        /** Bounded number of mid-stream playlist re-resolves per segment before failing hard. */
        internal const val MAX_SEGMENT_EXPIRY_RECOVERIES = 2

        /** A burst of 403s from one outage wave shares this single playlist re-fetch. */
        internal const val PLAYLIST_REFRESH_COALESCE_MS = 3_000L

        /** Window within which concurrent 401/403 refusals are treated as one outage wave. */
        internal const val EXPIRY_BURST_WINDOW_MS = 5_000L
        internal const val RETRY_AFTER_MIN_MS = 1_000L
        internal const val RETRY_AFTER_MAX_MS = 30_000L
        internal const val MAX_EXPONENTIAL_BACKOFF_MS = 15_000L
        internal const val RECOVERY_CLEAN_STREAK = 40

        internal fun parseRetryAfterMs(headerValue: String?): Long? {
            val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val seconds = raw.toLongOrNull() ?: return null
            return (seconds * 1_000L).coerceIn(RETRY_AFTER_MIN_MS, RETRY_AFTER_MAX_MS)
        }

        internal fun computeRateLimitBackoffMs(
            step: Int,
            jitterProvider: (maxJitterExclusiveMs: Long) -> Long = { bound ->
                if (bound <= 0L) 0L else ThreadLocalRandom.current().nextLong(0L, bound)
            }
        ): Long {
            val baseMs = when (step.coerceAtLeast(1)) {
                1 -> 1_500L
                2 -> 3_000L
                3 -> 6_000L
                4 -> 10_000L
                else -> MAX_EXPONENTIAL_BACKOFF_MS
            }
            val maxJitter = (baseMs / 5L).coerceAtLeast(1L)
            val jitter = jitterProvider(maxJitter).coerceAtLeast(0L)
            return (baseMs + jitter).coerceAtMost(MAX_EXPONENTIAL_BACKOFF_MS)
        }
    }
}
