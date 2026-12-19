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
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Room-backed download engine adapter for [DownloadType.PAIRED_STREAM] tasks.
 *
 * Handles both:
 * 1. Pre-resolved adaptive video + audio pairs via [PairedStreamDownloadCoordinator] +
 *    [com.sdm.speeddownloadmanager.engine.muxer.NativeMp4Muxer].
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
    private val apiLevelProvider: () -> Int = { Build.VERSION.SDK_INT }
) {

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

        try {
            when (descriptor) {
                is PairedStreamTaskDescriptor.Paired -> {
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
            repository.clearRuntimeMetrics(taskId)
            throw ce
        } catch (t: Throwable) {
            val message = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            AppLog.w(TAG, "Paired stream task #$taskId failed: $message", t)
            repository.updateTaskStatus(
                taskId = taskId,
                status = DownloadStatus.FAILED,
                errorMessage = message
            )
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
                val request = plan.toPairedStreamRequest(
                    targetSubdir = refreshedTask.targetSubdir.takeIf { it.isNotBlank() },
                    threadCount = threadCount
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
                customHeaders = baseCustomHeaders
            ),
            audioSpec = StreamSourceSpec(
                url = descriptor.audioUrl,
                mimeType = descriptor.audioMimeType,
                expectedBytes = descriptor.audioExpectedBytes,
                cookie = audioCookie,
                referer = audioReferer,
                userAgent = audioUserAgent,
                customHeaders = audioCustomHeaders
            ),
            outputBaseFileName = task.fileName.substringBeforeLast('.', task.fileName),
            targetSubdir = task.targetSubdir.takeIf { it.isNotBlank() },
            threadCount = effectiveThreads
        )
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
