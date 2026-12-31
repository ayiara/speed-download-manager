package com.sdm.speeddownloadmanager.engine.dash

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
import com.sdm.speeddownloadmanager.engine.DirectMuxExportRequest
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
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
import com.sdm.speeddownloadmanager.engine.hls.HlsDownloadEngine
import com.sdm.speeddownloadmanager.engine.media.FastStreamRemuxer
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Multi-threaded MPEG-DASH (.mpd) segment downloader and Media3 MP4 muxing engine.
 *
 * - Automatically inherits the app's configured OkHttpClient (proxy + custom HTTP headers).
 * - Supports pause/resume via Room segment persistence (`hls_segments`) and clean cancellation cleanup.
 * - Reports combined video + audio segment progress, speed, and ETA accurately.
 * - Exports final `.mp4` / `.m4a` via [FileExporter] (MediaStore Auto-Categorize + SAF custom folder).
 */
class DashDownloadEngine(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val repository: DownloadRepository,
    private val fileExporter: FileExporter,
    private val manifestParser: DashManifestParser,
    private val settingsRepository: SettingsRepository,
    private val bandwidthLimiter: BandwidthLimiter,
    private val segmentMuxer: DashMuxer = DashSegmentMuxer(context),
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
                localizedString(R.string.error_dash_task_not_found, taskId)
            )

        val taskDir = fileExporter.getDashTaskDir(context, taskId, createIfMissing = true)

        AppLog.d(
            DEBUG_TAG,
            "DASH downloadTask start: taskId=$taskId, status=${initialTask.status}, " +
                "segments=${initialTask.completedSegments}/${initialTask.totalSegments}, " +
                "threads=${initialTask.threadCount}, url=${initialTask.url}"
        )

        repository.clearRuntimeMetrics(taskId)
        repository.updateTaskStatus(taskId, DownloadStatus.DOWNLOADING, errorMessage = null)

        val totalDownloadedAtomic = AtomicLong(0L)
        val completedSegmentsAtomic = AtomicInteger(0)
        val activeThreadsAtomic = AtomicInteger(0)
        var totalSegmentsCount = initialTask.totalSegments
        var completedSuccessfully = false

        try {
            val allSegments = prepareSegments(initialTask, taskDir)
            totalSegmentsCount = allSegments.size
            if (allSegments.isEmpty()) {
                throw NonRetryableDownloadException(localizedString(R.string.error_dash_no_segments))
            }

            // Reconcile on-disk segment state for clean resume after pause or process death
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

            val videoSegments = allSegments
                .filter { it.trackType != HlsSegmentEntity.TRACK_TYPE_AUDIO }
                .sortedBy { it.segmentIndex }
            val audioSegments = allSegments
                .filter { it.trackType == HlsSegmentEntity.TRACK_TYPE_AUDIO }
                .sortedBy { it.segmentIndex }

            val targetMimeType = if (videoSegments.isNotEmpty()) "video/mp4" else "audio/mp4"
            repository.updateTaskHlsMetadata(
                taskId = taskId,
                totalSegments = totalSegmentsCount,
                completedSegments = alreadyCompletedCount,
                tempDirPath = taskDir.absolutePath,
                mimeType = targetMimeType
            )
            repository.updateTaskHlsProgress(
                taskId = taskId,
                completedSegments = alreadyCompletedCount,
                totalSegments = totalSegmentsCount,
                downloadedBytes = alreadyDownloadedBytes
            )

            val customHeaders = CustomHeadersParser.parseJson(initialTask.customHeadersJson)

            // Download initialization segments (video + audio) if present
            val videoInitMeta = videoSegments.firstOrNull { !it.initSegmentUrl.isNullOrBlank() }
            val videoInitFile: File? = videoInitMeta?.initSegmentUrl?.let { initUrl ->
                val file = File(taskDir, "init_video.m4v")
                if (!file.exists() || file.length() <= 0L) {
                    downloadBinaryWithRetry(
                        sessionClient = sessionClient,
                        url = initUrl,
                        destinationFile = file,
                        byteRangeOffset = videoInitMeta.initByteRangeOffset,
                        byteRangeLength = videoInitMeta.initByteRangeLength,
                        cookie = initialTask.cookie,
                        referer = initialTask.referer,
                        userAgent = initialTask.userAgent,
                        customHeaders = customHeaders,
                        segmentIndexForError = 0,
                        totalDownloadedAtomic = totalDownloadedAtomic
                    )
                }
                file
            }

            val audioInitMeta = audioSegments.firstOrNull { !it.initSegmentUrl.isNullOrBlank() }
            val audioInitFile: File? = audioInitMeta?.initSegmentUrl?.let { initUrl ->
                val file = File(taskDir, "init_audio.m4a")
                if (!file.exists() || file.length() <= 0L) {
                    downloadBinaryWithRetry(
                        sessionClient = sessionClient,
                        url = initUrl,
                        destinationFile = file,
                        byteRangeOffset = audioInitMeta.initByteRangeOffset,
                        byteRangeLength = audioInitMeta.initByteRangeLength,
                        cookie = initialTask.cookie,
                        referer = initialTask.referer,
                        userAgent = initialTask.userAgent,
                        customHeaders = customHeaders,
                        segmentIndexForError = 0,
                        totalDownloadedAtomic = totalDownloadedAtomic
                    )
                }
                file
            }

            // Emit initial progress snapshot
            onProgress(
                DownloadProgressSnapshot(
                    taskId = taskId,
                    fileName = initialTask.fileName,
                    downloadedBytes = totalDownloadedAtomic.get(),
                    totalBytes = -1L,
                    speedBytesPerSec = 0L,
                    etaSeconds = null,
                    activeThreads = 0,
                    downloadType = DownloadType.DASH,
                    completedSegments = completedSegmentsAtomic.get(),
                    totalSegments = totalSegmentsCount,
                    isMerging = false
                )
            )

            // Download all remaining segments using a continuous partitioned work-stealing pool + 500ms ticker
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
                            val completed = completedSegmentsAtomic.get()
                            val elapsedMs = (now - lastSampleTime).coerceAtLeast(1L)
                            val deltaBytes = (currentBytes - lastSampleBytes).coerceAtLeast(0L)
                            val instantSpeed = (deltaBytes * 1000.0) / elapsedMs.toDouble()
                            smoothedSpeed = if (smoothedSpeed == 0.0) {
                                instantSpeed
                            } else {
                                (0.4 * instantSpeed) + (0.6 * smoothedSpeed)
                            }
                            lastSampleTime = now
                            lastSampleBytes = currentBytes

                            val speedBps = smoothedSpeed.toLong().coerceAtLeast(0L)
                            sessionPeakSpeedBps = maxOf(sessionPeakSpeedBps, speedBps)
                            val remainingSegments = (totalSegmentsCount - completed).coerceAtLeast(0)
                            val avgBytesPerSeg = if (completed > 0) currentBytes / completed else 0L
                            val etaSec = if (speedBps > 0L && avgBytesPerSeg > 0L && remainingSegments > 0) {
                                (avgBytesPerSeg * remainingSegments) / speedBps
                            } else {
                                null
                            }

                            val threadBlocks = scheduler.snapshotThreadBlocks()
                            val progressList = threadBlocks.map { it.progress }

                            repository.updateTaskHlsProgress(
                                taskId = taskId,
                                completedSegments = completed,
                                totalSegments = totalSegmentsCount,
                                downloadedBytes = currentBytes
                            )
                            repository.updateRuntimeMetrics(
                                taskId = taskId,
                                metrics = DownloadRuntimeMetrics(
                                    speedBytesPerSec = speedBps,
                                    peakSpeedBytesPerSec = sessionPeakSpeedBps,
                                    etaSeconds = etaSec,
                                    activeThreads = activeThreadsAtomic.get(),
                                    chunkProgresses = progressList,
                                    threadBlocks = threadBlocks
                                )
                            )
                            onProgress(
                                DownloadProgressSnapshot(
                                    taskId = taskId,
                                    fileName = initialTask.fileName,
                                    downloadedBytes = currentBytes,
                                    totalBytes = -1L,
                                    speedBytesPerSec = speedBps,
                                    etaSeconds = etaSec,
                                    activeThreads = activeThreadsAtomic.get(),
                                    downloadType = DownloadType.DASH,
                                    completedSegments = completed,
                                    totalSegments = totalSegmentsCount,
                                    isMerging = false
                                )
                            )
                        }
                    }

                    try {
                        SegmentWorkStealingScheduler.runContinuousPool(
                            scheduler = scheduler,
                            activeThreadsAtomic = activeThreadsAtomic
                        ) { _, claimed ->
                            val segment = claimed.item
                            val destFile = File(segment.localFilePath)

                            downloadBinaryWithRetry(
                                sessionClient = sessionClient,
                                url = segment.segmentUrl,
                                destinationFile = destFile,
                                byteRangeOffset = segment.byteRangeOffset,
                                byteRangeLength = segment.byteRangeLength,
                                cookie = initialTask.cookie,
                                referer = initialTask.referer,
                                userAgent = initialTask.userAgent,
                                customHeaders = customHeaders,
                                segmentIndexForError = segment.segmentIndex + 1,
                                totalDownloadedAtomic = totalDownloadedAtomic
                            )

                            val segBytes = destFile.length()
                            repository.markHlsSegmentCompleted(
                                segmentId = segment.id,
                                downloadedBytes = segBytes,
                                isCompleted = true
                            )
                            segmentCompletionMap[segment.id] = true
                            completedSegmentsAtomic.incrementAndGet()
                        }
                    } finally {
                        tickerJob.cancel()
                    }
                }
            }

            currentCoroutineContext().ensureActive()

            val orderedVideoFiles = videoSegments.map { File(it.localFilePath) }
            val orderedAudioFiles = audioSegments.map { File(it.localFilePath) }
            val totalSegmentBytes = orderedVideoFiles.sumOf { it.length() } +
                orderedAudioFiles.sumOf { it.length() } +
                (videoInitFile?.length() ?: 0L) +
                (audioInitFile?.length() ?: 0L)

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
                    downloadType = DownloadType.DASH,
                    completedSegments = totalSegmentsCount,
                    totalSegments = totalSegmentsCount,
                    isMerging = true,
                    mergeProgressPercent = 0
                )
            )

            AppLog.d(
                DEBUG_TAG,
                "DASH task #$taskId muxing ${orderedVideoFiles.size} video + ${orderedAudioFiles.size} audio segments"
            )

            val directExportReq = DirectMuxExportRequest(
                fileExporter = fileExporter,
                rawFileName = initialTask.fileName,
                targetSubdir = initialTask.targetSubdir,
                groupTitle = initialTask.groupTitle,
                resolveFileName = ::resolveExportFileName
            )

            val muxResult = segmentMuxer.concatenateAndMux(
                taskDir = taskDir,
                videoInitFile = videoInitFile,
                videoSegmentFiles = orderedVideoFiles,
                audioInitFile = audioInitFile,
                audioSegmentFiles = orderedAudioFiles,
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
                            downloadType = DownloadType.DASH,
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

            AppLog.d(
                DEBUG_TAG,
                "DASH task #$taskId completed -> ${exportInfo.actualFileName} ($finalFileSize bytes)"
            )
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                FastStreamRemuxer.cleanupMergeArtifacts(taskDir)
                repository.clearRuntimeMetrics(taskId)
                val latestTask = repository.getTask(taskId)
                if (latestTask == null || latestTask.status == DownloadStatus.CANCELLED) {
                    runCatching {
                        if (taskDir.exists()) taskDir.deleteRecursively()
                    }
                } else if (latestTask.status == DownloadStatus.DOWNLOADING ||
                    latestTask.status == DownloadStatus.MERGING
                ) {
                    repository.updateTaskHlsProgress(
                        taskId = taskId,
                        completedSegments = completedSegmentsAtomic.get(),
                        totalSegments = totalSegmentsCount,
                        downloadedBytes = totalDownloadedAtomic.get()
                    )
                    repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)
                }
            }
            throw ce
        } catch (e: Throwable) {
            AppLog.e(
                DEBUG_TAG,
                "DASH downloadTask failed: taskId=$taskId, error=${e.javaClass.simpleName}: ${e.message}",
                e
            )
            withContext(NonCancellable) {
                FastStreamRemuxer.cleanupMergeArtifacts(taskDir)
                repository.clearRuntimeMetrics(taskId)
                val latestTask = repository.getTask(taskId)
                if (latestTask != null && latestTask.status != DownloadStatus.PAUSED &&
                    latestTask.status != DownloadStatus.CANCELLED
                ) {
                    repository.updateTaskStatus(
                        taskId = taskId,
                        status = DownloadStatus.FAILED,
                        errorMessage = e.message ?: localizedString(R.string.error_dash_no_segments)
                    )
                }
            }
            throw e
        } finally {
            withContext(NonCancellable) {
                repository.clearRuntimeMetrics(taskId)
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
    ): List<HlsSegmentEntity> {
        val existingSegments = repository.getHlsSegments(task.id)
        if (existingSegments.isNotEmpty()) {
            return existingSegments
        }

        val customHeaders = CustomHeadersParser.parseJson(task.customHeadersJson)
        val manifest = manifestParser.fetchAndParse(
            url = task.url,
            cookie = task.cookie,
            referer = task.referer,
            userAgent = task.userAgent,
            customHeaders = customHeaders
        )

        if (manifest.isLiveStream) {
            throw NonRetryableDownloadException(localizedString(R.string.dash_live_unsupported_title))
        }
        if (manifest.isDrmProtected || !manifest.hasPlayableTracks) {
            val schemes = manifest.drmSchemes.joinToString(", ")
            val msg = if (schemes.isNotEmpty()) {
                localizedString(R.string.error_dash_drm_unsupported_schemes, schemes)
            } else {
                localizedString(R.string.error_dash_drm_unsupported)
            }
            throw NonRetryableDownloadException(msg)
        }

        val selection = DashTrackSelection.decode(task.audioPlaylistUrl)
        val isExplicitAudioOnly = selection != null &&
            selection.videoTrackId.isNullOrBlank() &&
            !selection.audioTrackId.isNullOrBlank()

        val selectedVideo: DashVideoTrack? = if (isExplicitAudioOnly) {
            null
        } else {
            selection?.videoTrackId?.let { vid ->
                manifest.playableVideoTracks.firstOrNull { it.id == vid }
            } ?: manifest.playableVideoTracks.firstOrNull()
        }

        val selectedAudio: DashAudioTrack? = when {
            selection != null -> {
                selection.audioTrackId?.let { aid ->
                    manifest.playableAudioTracks.firstOrNull { it.id == aid }
                }
            }
            else -> manifest.playableAudioTracks.firstOrNull()
        }

        val entities = mutableListOf<HlsSegmentEntity>()

        selectedVideo?.segments?.forEachIndexed { idx, seg ->
            val segFile = File(taskDir, String.format(Locale.US, "vseg_%06d.m4s", idx))
            entities.add(
                HlsSegmentEntity(
                    taskId = task.id,
                    segmentIndex = idx,
                    segmentUrl = seg.url,
                    durationSeconds = seg.durationSeconds,
                    initSegmentUrl = selectedVideo.initSegmentUrl,
                    localFilePath = segFile.absolutePath,
                    downloadedBytes = 0L,
                    isCompleted = false,
                    trackType = HlsSegmentEntity.TRACK_TYPE_VIDEO,
                    byteRangeOffset = seg.byteRangeOffset,
                    byteRangeLength = seg.byteRangeLength,
                    initByteRangeOffset = selectedVideo.initByteRangeOffset,
                    initByteRangeLength = selectedVideo.initByteRangeLength
                )
            )
        }

        selectedAudio?.segments?.forEachIndexed { idx, seg ->
            val segFile = File(taskDir, String.format(Locale.US, "aseg_%06d.m4s", idx))
            entities.add(
                HlsSegmentEntity(
                    taskId = task.id,
                    segmentIndex = idx,
                    segmentUrl = seg.url,
                    durationSeconds = seg.durationSeconds,
                    initSegmentUrl = selectedAudio.initSegmentUrl,
                    localFilePath = segFile.absolutePath,
                    downloadedBytes = 0L,
                    isCompleted = false,
                    trackType = HlsSegmentEntity.TRACK_TYPE_AUDIO,
                    byteRangeOffset = seg.byteRangeOffset,
                    byteRangeLength = seg.byteRangeLength,
                    initByteRangeOffset = selectedAudio.initByteRangeOffset,
                    initByteRangeLength = selectedAudio.initByteRangeLength
                )
            )
        }

        if (entities.isEmpty()) {
            throw NonRetryableDownloadException(localizedString(R.string.error_dash_no_segments))
        }

        return repository.replaceHlsSegments(task.id, entities)
    }

    private suspend fun downloadBinaryWithRetry(
        sessionClient: OkHttpClient,
        url: String,
        destinationFile: File,
        byteRangeOffset: Long?,
        byteRangeLength: Long?,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        segmentIndexForError: Int,
        totalDownloadedAtomic: AtomicLong
    ) {
        var attempt = 0
        var lastError: Throwable? = null

        while (attempt < MAX_SEGMENT_RETRIES) {
            currentCoroutineContext().ensureActive()
            attempt++
            val tempFile = File(destinationFile.parentFile, "${destinationFile.name}.tmp")
            var writtenThisAttempt = 0L
            var retryDelayOverrideMs: Long? = null
            var cancelHandle: kotlinx.coroutines.DisposableHandle? = null

            try {
                if (tempFile.exists()) tempFile.delete()
                val reqBuilder = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept-Encoding", "identity")
                    .header("Cache-Control", "no-cache")
                    .header(
                        "User-Agent",
                        MultiThreadDownloadEngine.sanitizeHeaderValue(userAgent)
                            ?: BrowserUserAgentProvider.getMobileUserAgent(context)
                    )
                MultiThreadDownloadEngine.sanitizeHeaderValue(cookie)?.let { reqBuilder.header("Cookie", it) }
                MultiThreadDownloadEngine.sanitizeHeaderValue(referer)?.let { reqBuilder.header("Referer", it) }
                CustomHeadersParser.applyToRequestBuilder(
                    reqBuilder,
                    customHeaders,
                    skipProtectedHeaders = true
                )
                val requestingRange = byteRangeOffset != null && byteRangeLength != null && byteRangeLength > 0L
                if (requestingRange) {
                    val endByte = byteRangeOffset + byteRangeLength - 1L
                    reqBuilder.header("Range", "bytes=$byteRangeOffset-$endByte")
                }

                val call = sessionClient.newCall(reqBuilder.build())
                cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
                    if (cause != null) call.cancel()
                }
                val response = call.execute()
                response.use { res ->
                    currentCoroutineContext().ensureActive()
                    if (!res.isSuccessful && res.code != 206) {
                        val httpMsg = localizedString(
                            R.string.error_dash_segment_http,
                            segmentIndexForError,
                            res.code
                        )
                        if (res.code == 401 || res.code == 403 || res.code == 404 || res.code == 410) {
                            throw NonRetryableDownloadException(httpMsg)
                        }
                        if (res.code == 429 || res.code == 503) {
                            retryDelayOverrideMs = HlsDownloadEngine.parseRetryAfterMs(res.header("Retry-After"))
                                ?.coerceIn(MIN_RATE_LIMIT_RETRY_MS, MAX_RATE_LIMIT_RETRY_MS)
                                ?: (RATE_LIMIT_FALLBACK_DELAY_MS * attempt)
                                    .coerceAtMost(MAX_RATE_LIMIT_RETRY_MS)
                        }
                        throw IOException(httpMsg)
                    }

                    // If we requested a byte range and the server ignored it with HTTP 200,
                    // reject unless Content-Length matches the exact slice size to avoid
                    // writing the entire media file into a single segment.
                    if (requestingRange && res.code == 200) {
                        val contentLength = res.header("Content-Length")?.toLongOrNull()
                        if (contentLength != byteRangeLength) {
                            call.cancel()
                            throw NonRetryableDownloadException(
                                localizedString(R.string.error_dash_segment_http, segmentIndexForError, 200)
                            )
                        }
                    }

                    val body = res.body ?: throw IOException(
                        localizedString(R.string.error_dash_segment_incomplete, segmentIndexForError)
                    )
                    val expectedLength = body.contentLength()
                    if (expectedLength > 0L) {
                        StorageSpaceGuard.ensureSufficientSpace(
                            context = context,
                            targetDir = destinationFile.parentFile ?: context.filesDir,
                            requiredBytes = expectedLength
                        )
                    }

                    val buffer = ByteArray(IO_BUFFER_SIZE)
                    body.byteStream().use { input ->
                        BufferedOutputStream(FileOutputStream(tempFile), IO_BUFFER_SIZE).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read == -1) break
                                bandwidthLimiter.acquire(read)
                                output.write(buffer, 0, read)
                                writtenThisAttempt += read.toLong()
                                totalDownloadedAtomic.addAndGet(read.toLong())
                            }
                            output.flush()
                        }
                    }

                    if (expectedLength > 0L && writtenThisAttempt < expectedLength) {
                        throw IOException(
                            localizedString(R.string.error_dash_segment_incomplete, segmentIndexForError)
                        )
                    }
                    if (tempFile.length() <= 0L) {
                        throw IOException(
                            localizedString(R.string.error_dash_segment_incomplete, segmentIndexForError)
                        )
                    }
                }

                if (destinationFile.exists()) {
                    destinationFile.delete()
                }
                if (!tempFile.renameTo(destinationFile)) {
                    tempFile.copyTo(destinationFile, overwrite = true)
                    tempFile.delete()
                }
                return
            } catch (ce: CancellationException) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
                if (writtenThisAttempt > 0L) {
                    totalDownloadedAtomic.addAndGet(-writtenThisAttempt)
                }
                throw ce
            } catch (e: NonRetryableDownloadException) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
                if (writtenThisAttempt > 0L) {
                    totalDownloadedAtomic.addAndGet(-writtenThisAttempt)
                }
                throw e
            } catch (e: Throwable) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
                if (writtenThisAttempt > 0L) {
                    totalDownloadedAtomic.addAndGet(-writtenThisAttempt)
                }
                StorageSpaceGuard.rethrowIfNoSpace(context, e)
                lastError = e
                if (attempt < MAX_SEGMENT_RETRIES) {
                    delay(retryDelayOverrideMs ?: (RETRY_BASE_DELAY_MS * attempt))
                }
            } finally {
                cancelHandle?.dispose()
            }
        }

        throw lastError ?: IOException(
            localizedString(R.string.error_dash_segment_incomplete, segmentIndexForError)
        )
    }

    private fun resolveExportFileName(rawName: String, targetExtension: String): String {
        val cleanExt = targetExtension.trimStart('.').lowercase(Locale.US)
        val sanitized = DownloadRepository.sanitizeFileName(rawName)
        val lower = sanitized.lowercase(Locale.US)
        return when {
            lower.endsWith(".$cleanExt") -> sanitized
            lower.endsWith(".mp4") || lower.endsWith(".m4a") || lower.endsWith(".mpd") ->
                sanitized.substringBeforeLast('.') + ".$cleanExt"
            else -> "$sanitized.$cleanExt"
        }
    }

    private fun localizedString(@StringRes resId: Int, vararg args: Any): String {
        val localized = LocaleHelper.localizedContext(context.applicationContext)
        return if (args.isEmpty()) localized.getString(resId) else localized.getString(resId, *args)
    }

    companion object {
        private const val DEBUG_TAG = "SDM_DASH"
        private const val IO_BUFFER_SIZE = 32 * 1024
        private const val PROGRESS_FLUSH_INTERVAL_MS = 500L
        private const val MAX_SEGMENT_RETRIES = 3
        private const val RETRY_BASE_DELAY_MS = 400L
        private const val MIN_RATE_LIMIT_RETRY_MS = 1_000L
        private const val RATE_LIMIT_FALLBACK_DELAY_MS = 2_000L
        private const val MAX_RATE_LIMIT_RETRY_MS = 30_000L
    }
}
