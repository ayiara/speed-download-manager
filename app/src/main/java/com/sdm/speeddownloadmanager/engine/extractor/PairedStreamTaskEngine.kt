package com.sdm.speeddownloadmanager.engine.extractor

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.annotation.StringRes
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
import com.sdm.speeddownloadmanager.engine.DownloadRuntimeMetrics
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.muxer.MuxContainer
import com.sdm.speeddownloadmanager.engine.muxer.NativeMp4Muxer
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamRequest
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamStage
import com.sdm.speeddownloadmanager.engine.muxer.StreamSourceSpec
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.FileCategory
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Room-backed download engine adapter for [DownloadType.PAIRED_STREAM] tasks.
 *
 * Handles both:
 * 1. Pre-resolved adaptive video + audio pairs via [PairedStreamDownloadCoordinator] +
 *    [com.sdm.speeddownloadmanager.engine.muxer.NativeMp4Muxer], or worker-first via
 *    `ytdlp_worker.py` for TikTok tasks.
 * 2. Lazy playlist items (`--flat-playlist`) whose formats are resolved via
 *    [MediaPageExtractor.extractVideoFormats] right before downloading, isolating per-item
 *    failures so one unavailable video never aborts the rest of the batch.
 */
class PairedStreamTaskEngine(
    private val context: Context,
    private val repository: DownloadRepository,
    private val settingsRepository: SettingsRepository,
    private val coordinator: PairedStreamDownloadCoordinator,
    private val directDownloadEngine: MultiThreadDownloadEngine,
    private val extractorProvider: () -> MediaPageExtractor,
    private val apiLevelProvider: () -> Int = { Build.VERSION.SDK_INT },
    private val fileExporter: FileExporter? = null,
    private val ytDlpStreamFallbackProvider: (() -> YtDlpStreamFallback?)? = null,
    private val silentWebViewResolverProvider: (() -> SilentWebViewMediaResolver?)? = null,
    private val muxer: suspend (
        videoFile: File,
        audioFile: File,
        outputFile: File,
        onProgress: (Float) -> Unit
    ) -> Result<File> = { videoFile, audioFile, outputFile, onProgress ->
        NativeMp4Muxer.muxVideoAndAudio(videoFile, audioFile, outputFile, onProgress)
    },
    private val containerInspector: suspend (videoFile: File, audioFile: File) -> MuxContainer? = { videoFile, audioFile ->
        NativeMp4Muxer.inspectContainerForFiles(videoFile, audioFile)
    }
) {

    @androidx.annotation.VisibleForTesting
    internal var silentWebViewTimeoutMs: Long = SilentWebViewMediaResolver.DEFAULT_TIMEOUT_MS

    suspend fun downloadTask(
        taskId: Long,
        onProgressSnapshot: (DownloadProgressSnapshot) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val initialTask = repository.getTask(taskId)
            ?: throw IOException("Paired stream task #$taskId not found")
        if (initialTask.status == DownloadStatus.COMPLETED) return@withContext

        repository.updateTaskStatus(
            taskId = taskId,
            status = DownloadStatus.DOWNLOADING,
            errorMessage = null
        )

        val descriptor = PairedStreamTaskDescriptor.decode(initialTask.audioPlaylistUrl)
            ?: run {
                val msg = "Missing paired stream metadata for task #$taskId"
                repository.updateTaskStatus(taskId, DownloadStatus.FAILED, msg)
                throw IOException(msg)
            }

        val isTikTok = isTikTokTask(initialTask)
        if (isTikTok) {
            YtDlpExtractor.logTikTokDebug(
                "PairedStreamTaskEngine.downloadTask: task#$taskId descriptor=${descriptor.javaClass.simpleName} " +
                    "sourceHost=${YtDlpExtractor.hostOf(initialTask.sourcePageUrl.orEmpty())} " +
                    "urlHost=${YtDlpExtractor.hostOf(initialTask.url)} hasCookie=${!initialTask.cookie.isNullOrBlank()} " +
                    "workerEligible=${isEligibleForTikTokWorker(initialTask)}"
            )
        }

        try {
            when (descriptor) {
                is PairedStreamTaskDescriptor.Paired -> {
                    val workerStream = if (isEligibleForTikTokWorker(initialTask) && fileExporter != null) {
                        ytDlpStreamFallbackProvider?.invoke()
                    } else {
                        null
                    }
                    if (workerStream != null && fileExporter != null) {
                        try {
                            runTikTokWorkerPairedDownload(
                                task = initialTask,
                                descriptor = descriptor,
                                workerStream = workerStream,
                                exporter = fileExporter,
                                onProgressSnapshot = onProgressSnapshot
                            )
                            return@withContext
                        } catch (_: YtDlpNotInstalledException) {
                            YtDlpExtractor.logTikTokDebug(
                                "PairedStreamTaskEngine: yt-dlp not installed for task#$taskId; falling back to OkHttp coordinator"
                            )
                        } catch (workerErr: Throwable) {
                            if (trySilentWebViewFallbackForPairedTask(initialTask, workerErr, onProgressSnapshot)) {
                                return@withContext
                            }
                            throw workerErr
                        }
                    }
                    val request = buildPairedRequestFromTask(initialTask, descriptor)
                    runPairedCoordinator(
                        task = initialTask,
                        request = request,
                        onProgressSnapshot = onProgressSnapshot
                    )
                }

                is PairedStreamTaskDescriptor.LazyPlaylistExtract -> {
                    runLazyPlaylistItem(
                        task = initialTask,
                        descriptor = descriptor,
                        onProgressSnapshot = onProgressSnapshot
                    )
                }
            }
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                repository.clearRuntimeMetrics(taskId)
            }
            throw ce
        } catch (t: Throwable) {
            val message = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            if (isTikTok) {
                YtDlpExtractor.logTikTokDebug(
                    "PairedStreamTaskEngine: task#$taskId FAILED err=${t.javaClass.simpleName}: $message"
                )
            }
            AppLog.w(TAG, "Paired stream task #$taskId failed: $message", t)
            withContext(NonCancellable) {
                repository.updateTaskStatus(
                    taskId = taskId,
                    status = DownloadStatus.FAILED,
                    errorMessage = message
                )
            }
            throw t
        }
    }

    private suspend fun runLazyPlaylistItem(
        task: DownloadTaskEntity,
        descriptor: PairedStreamTaskDescriptor.LazyPlaylistExtract,
        onProgressSnapshot: (DownloadProgressSnapshot) -> Unit
    ) {
        val taskId = task.id
        val resolvingLabel = localizedString(R.string.paired_stream_resolving_video)
        repository.updateRuntimeMetrics(
            taskId = taskId,
            metrics = DownloadRuntimeMetrics(
                speedBytesPerSec = 0L,
                activeThreads = 0,
                statusMessage = resolvingLabel
            )
        )
        onProgressSnapshot(
            DownloadProgressSnapshot(
                taskId = taskId,
                fileName = task.fileName,
                downloadedBytes = 0L,
                totalBytes = -1L,
                speedBytesPerSec = 0L,
                etaSeconds = null,
                activeThreads = 0,
                downloadType = DownloadType.PAIRED_STREAM,
                isMerging = false
            )
        )

        val video = extractorProvider()
            .extractVideoFormats(descriptor.pageUrl, descriptor.headers)
            .getOrElse { error ->
                throw IOException(error.message ?: "Failed to resolve video formats", error)
            }

        val plan = MediaQualityPresetSelector.select(
            video = video,
            preset = descriptor.preset,
            apiLevel = apiLevelProvider()
        ) ?: throw IOException("No compatible stream formats found for ${video.title}")

        val threadCount = task.threadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)

        when (plan) {
            is ResolvedDownloadPlan.SingleStream -> {
                val (cookie, referer, userAgent, customJson) = splitHeaders(plan.headers)
                val mime = plan.mimeType
                    ?: if (plan.format.isAudioOnly) "audio/mp4" else "video/mp4"
                repository.updateTaskFileNameAndMime(
                    taskId = taskId,
                    fileName = plan.filename,
                    mimeType = mime
                )
                repository.refreshTaskUrlAndSession(
                    taskId = taskId,
                    newUrl = plan.url,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent
                )
                if (customJson.isNotEmpty()) {
                    // Best-effort custom headers preserved via direct task metadata if needed
                    AppLog.d(TAG, "Resolved playlist item #$taskId to single stream: ${plan.filename}")
                }
                repository.updateTaskStatus(taskId, DownloadStatus.DOWNLOADING, null)
                directDownloadEngine.downloadTask(taskId, onProgressSnapshot)
            }

            is ResolvedDownloadPlan.PairedStreams -> {
                val mime = plan.targetContainer.mimeType
                repository.updateTaskFileNameAndMime(
                    taskId = taskId,
                    fileName = plan.filename,
                    mimeType = mime
                )
                val refreshedTask = repository.getTask(taskId) ?: task.copy(
                    fileName = plan.filename,
                    mimeType = mime
                )
                val workerStream = if (isEligibleForTikTokWorker(refreshedTask) && fileExporter != null) {
                    ytDlpStreamFallbackProvider?.invoke()
                } else {
                    null
                }
                if (workerStream != null && fileExporter != null) {
                    val syntheticDescriptor = PairedStreamTaskDescriptor.Paired(
                        audioUrl = plan.audioUrl,
                        videoMimeType = plan.videoMimeType,
                        audioMimeType = plan.audioMimeType,
                        videoExpectedBytes = plan.videoFormat.filesizeBytes ?: -1L,
                        audioExpectedBytes = plan.audioFormat.filesizeBytes ?: -1L,
                        videoFormatId = plan.videoFormat.formatId,
                        audioFormatId = plan.audioFormat.formatId
                    )
                    try {
                        runTikTokWorkerPairedDownload(
                            task = refreshedTask,
                            descriptor = syntheticDescriptor,
                            workerStream = workerStream,
                            exporter = fileExporter,
                            onProgressSnapshot = onProgressSnapshot
                        )
                        return
                    } catch (_: YtDlpNotInstalledException) {
                        YtDlpExtractor.logTikTokDebug(
                            "PairedStreamTaskEngine: yt-dlp not installed for lazy task#$taskId; falling back to OkHttp coordinator"
                        )
                    } catch (workerErr: Throwable) {
                        if (trySilentWebViewFallbackForPairedTask(refreshedTask, workerErr, onProgressSnapshot)) {
                            return
                        }
                        throw workerErr
                    }
                }
                val baseRequest = plan.toPairedStreamRequest(
                    targetSubdir = refreshedTask.targetSubdir.takeIf { it.isNotBlank() },
                    threadCount = threadCount
                )
                val request = baseRequest.copy(
                    videoSpec = baseRequest.videoSpec.copy(sourcePageUrl = refreshedTask.sourcePageUrl),
                    audioSpec = baseRequest.audioSpec.copy(sourcePageUrl = refreshedTask.sourcePageUrl),
                    sourcePageUrl = refreshedTask.sourcePageUrl,
                    groupTitle = refreshedTask.groupTitle
                )
                runPairedCoordinator(
                    task = refreshedTask,
                    request = request,
                    onProgressSnapshot = onProgressSnapshot
                )
            }
        }
    }

    private suspend fun runPairedCoordinator(
        task: DownloadTaskEntity,
        request: PairedStreamRequest,
        onProgressSnapshot: (DownloadProgressSnapshot) -> Unit
    ) = coroutineScope {
        val taskId = task.id
        val downloadingLabel = localizedString(R.string.paired_stream_downloading_streams)
        val mergingLabel = localizedString(R.string.paired_stream_merging)
        val markedMerging = AtomicBoolean(false)
        val lastDbUpdateMs = AtomicLong(0L)
        val lastKnownTotalBytes = AtomicLong(task.totalBytes)

        val result = coordinator.downloadAndMux(request) { progress ->
            val nowMs = SystemClock.elapsedRealtime()
            val etaSeconds = if (
                progress.stage == PairedStreamStage.DOWNLOADING &&
                progress.totalBytes > 0L &&
                progress.speedBytesPerSec > 0L
            ) {
                ((progress.totalBytes - progress.downloadedBytes).coerceAtLeast(0L) / progress.speedBytesPerSec)
            } else {
                null
            }

            when (progress.stage) {
                PairedStreamStage.DOWNLOADING -> {
                    val prevTotal = lastKnownTotalBytes.get()
                    if (progress.totalBytes > 0L && progress.totalBytes != prevTotal &&
                        lastKnownTotalBytes.compareAndSet(prevTotal, progress.totalBytes)
                    ) {
                        val capturedTotal = progress.totalBytes
                        launch(Dispatchers.IO) {
                            repository.updateTaskMetadata(
                                taskId = taskId,
                                fileName = task.fileName,
                                mimeType = task.mimeType.ifBlank { "video/mp4" },
                                tempFilePath = "",
                                totalBytes = capturedTotal,
                                supportsRange = true,
                                threadCount = task.threadCount
                            )
                        }
                    }
                    val prevTick = lastDbUpdateMs.get()
                    if (nowMs - prevTick >= DB_PROGRESS_THROTTLE_MS &&
                        lastDbUpdateMs.compareAndSet(prevTick, nowMs)
                    ) {
                        val capturedBytes = progress.downloadedBytes
                        launch(Dispatchers.IO) {
                            repository.updateTaskProgress(taskId, capturedBytes)
                        }
                    }
                    repository.updateRuntimeMetrics(
                        taskId = taskId,
                        metrics = DownloadRuntimeMetrics(
                            speedBytesPerSec = progress.speedBytesPerSec,
                            etaSeconds = etaSeconds,
                            activeThreads = task.threadCount.coerceAtLeast(2),
                            statusMessage = downloadingLabel
                        )
                    )
                    onProgressSnapshot(
                        DownloadProgressSnapshot(
                            taskId = taskId,
                            fileName = task.fileName,
                            downloadedBytes = progress.downloadedBytes,
                            totalBytes = progress.totalBytes,
                            speedBytesPerSec = progress.speedBytesPerSec,
                            etaSeconds = etaSeconds,
                            activeThreads = task.threadCount.coerceAtLeast(2),
                            downloadType = DownloadType.PAIRED_STREAM,
                            isMerging = false
                        )
                    )
                }

                PairedStreamStage.MERGING,
                PairedStreamStage.EXPORTING -> {
                    if (markedMerging.compareAndSet(false, true)) {
                        launch(Dispatchers.IO) {
                            repository.updateTaskStatus(
                                taskId = taskId,
                                status = DownloadStatus.MERGING,
                                errorMessage = null
                            )
                        }
                    }
                    val mergePercent = (progress.muxProgress * 100f).toInt().coerceIn(0, 100)
                    val stageLabel = if (progress.stage == PairedStreamStage.MERGING) {
                        mergingLabel
                    } else {
                        progress.statusLabel
                    }
                    repository.updateRuntimeMetrics(
                        taskId = taskId,
                        metrics = DownloadRuntimeMetrics(
                            speedBytesPerSec = 0L,
                            etaSeconds = null,
                            activeThreads = 0,
                            mergeProgressPercent = mergePercent,
                            statusMessage = stageLabel
                        )
                    )
                    onProgressSnapshot(
                        DownloadProgressSnapshot(
                            taskId = taskId,
                            fileName = task.fileName,
                            downloadedBytes = progress.downloadedBytes,
                            totalBytes = progress.totalBytes,
                            speedBytesPerSec = 0L,
                            etaSeconds = null,
                            activeThreads = 0,
                            downloadType = DownloadType.PAIRED_STREAM,
                            isMerging = true,
                            mergeProgressPercent = mergePercent
                        )
                    )
                }

                PairedStreamStage.COMPLETED -> Unit
            }
        }

        val pairedResult = result.getOrElse { error ->
            throw error
        }

        val targetSubdir = task.targetSubdir.takeIf { it.isNotBlank() }
        val category = task.category.takeIf { it.isNotBlank() } ?: FileCategory.VIDEO.folderName

        repository.markTaskCompleted(
            taskId = taskId,
            downloadedBytes = pairedResult.outputBytes,
            totalBytes = pairedResult.outputBytes,
            exportedUri = pairedResult.exportedFile.uriString,
            fileName = pairedResult.exportedFile.actualFileName,
            exportedRelativePath = pairedResult.exportedFile.actualRelativePath,
            category = category,
            targetSubdir = targetSubdir
        )
    }

    private fun buildPairedRequestFromTask(
        task: DownloadTaskEntity,
        descriptor: PairedStreamTaskDescriptor.Paired
    ): PairedStreamRequest {
        val baseCustomHeaders = CustomHeadersParser.parseJson(task.customHeadersJson)
        val audioCustomHeaders = LinkedHashMap<String, String>(baseCustomHeaders)
        var audioCookie = task.cookie
        var audioReferer = task.referer
        var audioUserAgent = task.userAgent

        for ((key, value) in descriptor.audioHeaders) {
            when (key.trim().lowercase(Locale.ROOT)) {
                "cookie" -> audioCookie = value
                "referer" -> audioReferer = value
                "user-agent" -> audioUserAgent = value
                else -> audioCustomHeaders[key] = value
            }
        }

        val effectiveThreads = task.threadCount.coerceIn(
            AppSettings.MIN_THREADS,
            settingsRepository.currentSettings.defaultThreadCount.coerceIn(
                AppSettings.MIN_THREADS,
                AppSettings.MAX_THREADS
            ).coerceAtLeast(task.threadCount)
        )

        return PairedStreamRequest(
            videoSpec = StreamSourceSpec(
                url = task.url,
                mimeType = descriptor.videoMimeType,
                expectedBytes = descriptor.videoExpectedBytes,
                cookie = task.cookie,
                referer = task.referer,
                userAgent = task.userAgent,
                customHeaders = baseCustomHeaders,
                sourcePageUrl = task.sourcePageUrl
            ),
            audioSpec = StreamSourceSpec(
                url = descriptor.audioUrl,
                mimeType = descriptor.audioMimeType,
                expectedBytes = descriptor.audioExpectedBytes,
                cookie = audioCookie,
                referer = audioReferer,
                userAgent = audioUserAgent,
                customHeaders = audioCustomHeaders,
                sourcePageUrl = task.sourcePageUrl
            ),
            outputBaseFileName = task.fileName.substringBeforeLast('.', task.fileName),
            targetSubdir = task.targetSubdir.takeIf { it.isNotBlank() },
            threadCount = effectiveThreads,
            sourcePageUrl = task.sourcePageUrl,
            groupTitle = task.groupTitle
        )
    }

    /**
     * Worker-first TikTok download inside [PairedStreamTaskEngine]: runs inside the live
     * `ytdlp_worker.py` session (`ydl.cookiejar` + Python TLS stack). If `yt-dlp` yields a
     * combined progressive MP4, exports it directly without muxing; if only separate video-only
     * and audio-only streams exist, downloads both in the same `ydl` session and remuxes them
     * via [NativeMp4Muxer]. Cleans up all temporary files on success, failure, or cancellation.
     */
    private suspend fun runTikTokWorkerPairedDownload(
        task: DownloadTaskEntity,
        descriptor: PairedStreamTaskDescriptor.Paired,
        workerStream: YtDlpStreamFallback,
        exporter: FileExporter,
        onProgressSnapshot: (DownloadProgressSnapshot) -> Unit
    ) {
        val taskId = task.id
        val sourcePageUrl = task.sourcePageUrl?.trim().orEmpty()
        val sessionDir = File(
            exporter.getTempDownloadsDir(context),
            "tiktok_paired_${taskId}_${UUID.randomUUID().toString().take(10)}"
        )
        if (!sessionDir.exists() && !sessionDir.mkdirs()) {
            throw IOException("Could not create TikTok paired temp dir: ${sessionDir.absolutePath}")
        }

        val videoTempFile = File(sessionDir, "video.part")
        val audioTempFile = File(sessionDir, "audio.part")
        val downloadingLabel = localizedString(R.string.paired_stream_downloading_streams)
        val mergingLabel = localizedString(R.string.paired_stream_merging)

        YtDlpExtractor.logTikTokDebug(
            "PairedStreamTaskEngine: entering worker-first ytdlp_worker.py path for task#$taskId " +
                "sourceHost=${YtDlpExtractor.hostOf(sourcePageUrl)} " +
                "vFmt=${descriptor.videoFormatId.orEmpty()} aFmt=${descriptor.audioFormatId.orEmpty()}"
        )

        val downloadedAtomic = AtomicLong(0L)
        val latestTotalAtomic = AtomicLong(task.totalBytes)
        val lastPersistedTotal = AtomicLong(task.totalBytes)
        val peakSpeedBps = AtomicLong(0L)

        try {
            val streamResult = coroutineScope {
                val dbSyncJob = launch {
                    while (isActive) {
                        delay(DB_PROGRESS_THROTTLE_MS)
                        val bytes = downloadedAtomic.get()
                        val total = latestTotalAtomic.get()
                        if (total > 0L && lastPersistedTotal.getAndSet(total) != total) {
                            repository.updateTaskMetadata(
                                taskId = taskId,
                                fileName = task.fileName,
                                mimeType = task.mimeType.ifBlank { "video/mp4" },
                                tempFilePath = videoTempFile.absolutePath,
                                totalBytes = total,
                                supportsRange = false,
                                threadCount = 1
                            )
                        }
                        if (bytes > 0L) {
                            repository.updateTaskProgress(taskId, bytes)
                        }
                    }
                }
                try {
                    workerStream.downloadStream(
                        sourcePageUrl = sourcePageUrl,
                        outputFile = videoTempFile,
                        referer = task.referer?.takeIf { it.isNotBlank() } ?: "https://www.tiktok.com/",
                        formatId = descriptor.videoFormatId,
                        audioOutputFile = audioTempFile,
                        audioFormatId = descriptor.audioFormatId,
                        audioOnly = false
                    ) { progress ->
                        val downloaded = progress.downloadedBytes.coerceAtLeast(0L)
                        val total = progress.totalBytes
                        val speed = progress.speedBytesPerSec.coerceAtLeast(0L)
                        downloadedAtomic.set(downloaded)
                        if (total > 0L) {
                            latestTotalAtomic.set(total)
                        }
                        val nextPeak = maxOf(peakSpeedBps.get(), speed)
                        peakSpeedBps.set(nextPeak)
                        val etaSeconds = if (total > 0L && speed > 0L) {
                            (total - downloaded).coerceAtLeast(0L) / speed
                        } else {
                            null
                        }
                        repository.updateRuntimeMetrics(
                            taskId = taskId,
                            metrics = DownloadRuntimeMetrics(
                                speedBytesPerSec = speed,
                                peakSpeedBytesPerSec = nextPeak,
                                etaSeconds = etaSeconds,
                                activeThreads = 1,
                                statusMessage = downloadingLabel
                            )
                        )
                        onProgressSnapshot(
                            DownloadProgressSnapshot(
                                taskId = taskId,
                                fileName = task.fileName,
                                downloadedBytes = downloaded,
                                totalBytes = total,
                                speedBytesPerSec = speed,
                                etaSeconds = etaSeconds,
                                activeThreads = 1,
                                downloadType = DownloadType.PAIRED_STREAM,
                                isMerging = false
                            )
                        )
                    }
                } finally {
                    dbSyncJob.cancel()
                }
            }

            val outcome = streamResult.getOrElse { err ->
                if (err is YtDlpNotInstalledException) throw err
                val statusCode = (err as? NonRetryableDownloadException)?.httpStatusCode
                    ?: (err as? YtDlpExecutionException)?.httpStatusCode
                throw YtDlpStreamFallbackExhaustedException(
                    message = err.message ?: localizedString(R.string.error_download_generic),
                    httpStatusCode = statusCode,
                    cause = err
                )
            }

            val videoSize = videoTempFile.takeIf { it.isFile }?.length() ?: 0L
            if (videoSize <= 0L) {
                throw YtDlpStreamFallbackExhaustedException(
                    message = localizedString(R.string.error_download_generic),
                    cause = IOException("Warm yt-dlp worker produced an empty video file")
                )
            }

            val hasSeparateAudio = !outcome.audioFilePath.isNullOrBlank() &&
                audioTempFile.isFile &&
                audioTempFile.length() > 0L

            val baseName = task.fileName.substringBeforeLast('.', task.fileName)
            val targetSubdir = task.targetSubdir.takeIf { it.isNotBlank() }
            val category = task.category.takeIf { it.isNotBlank() } ?: FileCategory.VIDEO.folderName

            val (fileToExport, finalFileName, finalMime) = if (hasSeparateAudio) {
                val combinedBytes = videoSize + audioTempFile.length()
                repository.updateTaskStatus(
                    taskId = taskId,
                    status = DownloadStatus.MERGING,
                    errorMessage = null
                )
                val resolvedContainer = containerInspector(videoTempFile, audioTempFile) ?: MuxContainer.MP4
                val muxedTempFile = File(sessionDir, "muxed.${resolvedContainer.fileExtension}")
                val muxed = muxer(videoTempFile, audioTempFile, muxedTempFile) { muxFrac ->
                    val pct = (muxFrac.coerceIn(0f, 1f) * 100f).toInt().coerceIn(0, 100)
                    repository.updateRuntimeMetrics(
                        taskId = taskId,
                        metrics = DownloadRuntimeMetrics(
                            speedBytesPerSec = 0L,
                            etaSeconds = null,
                            activeThreads = 0,
                            mergeProgressPercent = pct,
                            statusMessage = mergingLabel
                        )
                    )
                    onProgressSnapshot(
                        DownloadProgressSnapshot(
                            taskId = taskId,
                            fileName = task.fileName,
                            downloadedBytes = combinedBytes,
                            totalBytes = combinedBytes,
                            speedBytesPerSec = 0L,
                            etaSeconds = null,
                            activeThreads = 0,
                            downloadType = DownloadType.PAIRED_STREAM,
                            isMerging = true,
                            mergeProgressPercent = pct
                        )
                    )
                }.getOrElse { muxErr ->
                    throw IOException("Failed to remux TikTok paired streams: ${muxErr.message}", muxErr)
                }
                Triple(
                    muxed,
                    PairedStreamDownloadCoordinator.resolveOutputFileName(baseName, resolvedContainer.fileExtension),
                    resolvedContainer.mimeType
                )
            } else {
                val resolvedMime = outcome.mimeType?.takeIf { it.isNotBlank() } ?: "video/mp4"
                val ext = if (resolvedMime.contains("webm", ignoreCase = true)) "webm" else "mp4"
                Triple(
                    videoTempFile,
                    PairedStreamDownloadCoordinator.resolveOutputFileName(baseName, ext),
                    resolvedMime
                )
            }

            val finalSize = fileToExport.length()
            val exportedFile = exporter.exportToPublicDownloads(
                context = context,
                tempFile = fileToExport,
                fileName = finalFileName,
                mimeType = finalMime,
                targetSubdir = targetSubdir,
                groupTitle = task.groupTitle
            )

            YtDlpExtractor.logTikTokDebug(
                "PairedStreamTaskEngine: worker download COMPLETED task#$taskId size=$finalSize " +
                    "muxed=$hasSeparateAudio formatId=${outcome.formatId.orEmpty()} file=${exportedFile.actualFileName}"
            )

            repository.markTaskCompleted(
                taskId = taskId,
                downloadedBytes = finalSize,
                totalBytes = finalSize,
                exportedUri = exportedFile.uriString,
                fileName = exportedFile.actualFileName,
                exportedRelativePath = exportedFile.actualRelativePath,
                category = category,
                targetSubdir = targetSubdir
            )
        } catch (ce: CancellationException) {
            YtDlpExtractor.logTikTokDebug(
                "PairedStreamTaskEngine: worker-first cancelled for task#$taskId"
            )
            withContext(NonCancellable) {
                repository.updateTaskProgress(taskId, 0L)
                repository.clearRuntimeMetrics(taskId)
            }
            throw ce
        } finally {
            withContext(NonCancellable) {
                runCatching { sessionDir.deleteRecursively() }
            }
        }
    }

    private suspend fun trySilentWebViewFallbackForPairedTask(
        task: DownloadTaskEntity,
        workerErr: Throwable,
        onProgressSnapshot: (DownloadProgressSnapshot) -> Unit
    ): Boolean {
        if (workerErr is CancellationException) throw workerErr
        if (!isHttp401Or403Error(workerErr)) return false
        val sourcePageUrl = task.sourcePageUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val silentResolver = silentWebViewResolverProvider?.invoke() ?: return false

        YtDlpExtractor.logTikTokDebug(
            "PairedStreamTaskEngine: Layer A hit 401/403 on task#${task.id}; " +
                "triggering Layer B silent WebView resolver for host=${YtDlpExtractor.hostOf(sourcePageUrl)}"
        )
        val resolveResult = silentResolver.resolve(sourcePageUrl, silentWebViewTimeoutMs)
        val resolved = resolveResult.getOrElse { resolveErr ->
            if (resolveErr is CancellationException) throw resolveErr
            val reason = (resolveErr as? SilentWebViewResolveException)?.reason
                ?: SilentWebViewFailureReason.WEBVIEW_ERROR
            val msg = SilentWebViewMediaResolver.buildSmartReAuthFallbackMessage(
                reason = reason,
                originalErrorMessage = workerErr.message
            )
            throw YtDlpStreamFallbackExhaustedException(
                message = msg,
                httpStatusCode = 403,
                cause = resolveErr
            )
        }

        YtDlpExtractor.logTikTokDebug(
            "PairedStreamTaskEngine: Layer B resolved fresh MP4 for task#${task.id} " +
                "mediaHost=${YtDlpExtractor.hostOf(resolved.mediaUrl)}; handing off to MultiThreadDownloadEngine"
        )
        repository.refreshTaskUrlAndSession(
            taskId = task.id,
            newUrl = resolved.mediaUrl,
            cookie = resolved.cookie,
            referer = resolved.referer,
            userAgent = resolved.userAgent,
            customHeadersJson = resolved.toExtraCustomHeadersJson()
        )
        repository.updateTaskStatus(task.id, DownloadStatus.DOWNLOADING, errorMessage = null)
        directDownloadEngine.downloadTaskSkippingWorkerFirst(task.id, onProgressSnapshot)
        return true
    }

    private fun isHttp401Or403Error(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 6) {
            if (current is NonRetryableDownloadException) {
                val code = current.httpStatusCode
                if (code == 401 || code == 403) return true
                if (code != null) return false
            }
            if (current is YtDlpExecutionException) {
                val code = current.httpStatusCode
                if (code == 401 || code == 403) return true
                if (code != null) return false
            }
            val msg = current.message.orEmpty()
            if (msg.contains("401") || msg.contains("403")) return true
            current = current.cause
            depth++
        }
        return false
    }

    private fun isTikTokTask(task: DownloadTaskEntity): Boolean =
        (!task.sourcePageUrl.isNullOrBlank() && YtDlpExtractor.isTikTokHost(task.sourcePageUrl)) ||
            TikTokMediaCandidate.isTikTokHost(task.url)

    private fun isEligibleForTikTokWorker(task: DownloadTaskEntity): Boolean {
        val pageUrl = task.sourcePageUrl?.trim().orEmpty()
        if (pageUrl.isEmpty()) return false
        val lower = pageUrl.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (YtDlpWorkerProtocol.isYouTubeUrl(pageUrl)) return false
        return YtDlpExtractor.isTikTokHost(pageUrl) || TikTokMediaCandidate.isTikTokHost(task.url)
    }

    private fun localizedString(@StringRes resId: Int, vararg args: Any): String =
        LocaleHelper.localizedContext(context).getString(resId, *args)

    internal data class SplitHttpHeaders(
        val cookie: String?,
        val referer: String?,
        val userAgent: String?,
        val customHeadersJson: String
    )

    companion object {
        private const val TAG = "SDM_PAIRED_TASK_ENGINE"
        private const val DB_PROGRESS_THROTTLE_MS = 500L

        /**
         * Splits the extractor's merged `http_headers` into the columns
         * `DownloadTaskEntity` stores separately (`Cookie`, `Referer`, `User-Agent`) plus a
         * `customHeadersJson` blob for everything else.
         *
         * The three session headers must never leak into `customHeadersJson`: the engine writes
         * the dedicated columns **first** and then replays `customHeadersJson`, so a stray
         * `User-Agent` entry there silently replaces the real one and breaks the signed-CDN
         * session (TikTok answers HTTP 403).
         */
        internal fun splitHeaders(headers: Map<String, String>): SplitHttpHeaders {
            var cookie: String? = null
            var referer: String? = null
            var userAgent: String? = null
            val custom = LinkedHashMap<String, String>()
            for ((rawKey, rawVal) in headers) {
                val key = rawKey.trim()
                val value = rawVal.trim()
                if (key.isEmpty() || value.isEmpty()) continue
                when (key.lowercase(Locale.ROOT)) {
                    "cookie" -> cookie = value
                    "referer" -> referer = value
                    "user-agent" -> userAgent = value
                    else -> custom[key] = value
                }
            }
            val customJson = if (custom.isNotEmpty()) {
                CustomHeadersParser.serializeToJson(custom)
            } else {
                ""
            }
            return SplitHttpHeaders(
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeadersJson = customJson
            )
        }
    }
}
