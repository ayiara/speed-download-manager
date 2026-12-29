package com.sdm.speeddownloadmanager.engine

import android.content.Context
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.data.local.DownloadChunkEntity
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.extractor.SilentWebViewFailureReason
import com.sdm.speeddownloadmanager.engine.extractor.SilentWebViewMediaResolver
import com.sdm.speeddownloadmanager.engine.extractor.SilentWebViewResolveException
import com.sdm.speeddownloadmanager.engine.extractor.TikTokMediaCandidate
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpDirectFormatDescriptor
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExecutionException
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpNotInstalledException
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpStreamFallback
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpStreamFallbackExhaustedException
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpWorkerProtocol
import com.sdm.speeddownloadmanager.engine.hls.HlsDownloadEngine
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.FileCategory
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
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class DownloadProgressSnapshot(
    val taskId: Long,
    val fileName: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long?,
    val activeThreads: Int,
    val downloadType: DownloadType = DownloadType.DIRECT,
    val completedSegments: Int = 0,
    val totalSegments: Int = 0,
    val isMerging: Boolean = false,
    val mergeProgressPercent: Int? = null
)

open class NonRetryableDownloadException(
    message: String,
    val httpStatusCode: Int? = null,
    cause: Throwable? = null
) : IOException(message, cause)

class ConnectionLimitException(
    message: String,
    cause: Throwable? = null,
    val retryAfterMs: Long? = null
) : IOException(message, cause)

private class RangeAccessDeniedException(message: String) : IOException(message)

private class RemoteFileChangedException(message: String) : IOException(message)

internal data class ContentRangeBounds(
    val start: Long,
    val end: Long,
    val total: Long
)

private enum class ChunkWorkerOutcome {
    COMPLETED,
    SCALED_DOWN
}

private class TrackedChunkState(
    val chunkId: Long,
    val chunkIndex: Int,
    val startByte: Long,
    initialEndByte: Long,
    initialDownloadedBytes: Long,
    initialCompleted: Boolean
) {
    val dynamicEndByte = AtomicLong(initialEndByte)
    val downloadedBytes = AtomicLong(initialDownloadedBytes)
    val isCompleted = AtomicBoolean(initialCompleted)
    val isActive = AtomicBoolean(false)

    fun currentTotalBytes(): Long {
        val end = dynamicEndByte.get()
        return if (end >= startByte) (end - startByte + 1L) else -1L
    }

    fun remainingBytes(): Long {
        val total = currentTotalBytes()
        return if (total > 0L) (total - downloadedBytes.get()).coerceAtLeast(0L) else 0L
    }
}

class MultiThreadDownloadEngine(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val repository: DownloadRepository,
    private val fileExporter: FileExporter,
    private val settingsRepository: SettingsRepository,
    private val bandwidthLimiter: BandwidthLimiter,
    private val clientProvider: (() -> OkHttpClient)? = null,
    private val ytDlpStreamFallbackProvider: (() -> YtDlpStreamFallback?)? = null,
    private val silentWebViewResolverProvider: (() -> SilentWebViewMediaResolver?)? = null
) {

    private val fallbackClientProvider: DynamicOkHttpClientProvider by lazy {
        DynamicOkHttpClientProvider(okHttpClient, settingsRepository)
    }

    @VisibleForTesting
    internal var minMultithreadBytes: Long = MIN_MULTITHREAD_BYTES

    @VisibleForTesting
    internal var workStealMinRemainingBytes: Long = WORK_STEAL_MIN_REMAINING_BYTES

    @VisibleForTesting
    internal var rampUpIntervalMs: Long = RAMP_UP_INTERVAL_MS

    @VisibleForTesting
    internal var silentWebViewTimeoutMs: Long = SilentWebViewMediaResolver.DEFAULT_TIMEOUT_MS

    @VisibleForTesting
    internal var lastCompletionTelemetry: HttpDownloadCompletionTelemetry? = null

    private fun resolveSessionClient(): OkHttpClient {
        return clientProvider?.invoke() ?: fallbackClientProvider.resolveClient()
    }

    suspend fun downloadTask(
        taskId: Long,
        onProgress: (DownloadProgressSnapshot) -> Unit = {}
    ) = downloadTaskInternal(
        taskId = taskId,
        skipWorkerFirst = false,
        onProgress = onProgress
    )

    internal suspend fun downloadTaskSkippingWorkerFirst(
        taskId: Long,
        onProgress: (DownloadProgressSnapshot) -> Unit = {}
    ) = downloadTaskInternal(
        taskId = taskId,
        skipWorkerFirst = true,
        onProgress = onProgress
    )

    private suspend fun downloadTaskInternal(
        taskId: Long,
        skipWorkerFirst: Boolean,
        onProgress: (DownloadProgressSnapshot) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val sessionClient = resolveSessionClient()
        val initialTask = repository.getTask(taskId)
            ?: throw NonRetryableDownloadException(
                localizedString(R.string.error_download_task_not_found, taskId)
            )

        val existingChunks = repository.getChunks(taskId)
        val existingTempFile = initialTask.tempFilePath.takeIf { it.isNotBlank() }?.let(::File)

        AppLog.d(
            DEBUG_TAG,
            "downloadTask start: taskId=$taskId, status=${initialTask.status}, " +
                "downloaded=${initialTask.downloadedBytes}/${initialTask.totalBytes}, " +
                "chunks=${existingChunks.size}, tempFile=${existingTempFile?.absolutePath}, url=${initialTask.url}"
        )

        repository.clearRuntimeMetrics(taskId)
        repository.updateTaskStatus(taskId, DownloadStatus.DOWNLOADING, errorMessage = null)

        val totalDownloadedAtomic = AtomicLong(existingChunks.sumOf { it.downloadedBytes })
        val activeThreadsAtomic = AtomicInteger(0)

        val isTikTokTask = isTikTokSourceOrUrl(initialTask.url, initialTask.sourcePageUrl)
        if (isTikTokTask) {
            YtDlpExtractor.logTikTokDebug(
                "MultiThreadDownloadEngine.downloadTask: task#$taskId type=${initialTask.downloadType} " +
                    "downloaded=${totalDownloadedAtomic.get()} sourceHost=${YtDlpExtractor.hostOf(initialTask.sourcePageUrl.orEmpty())} " +
                    "urlHost=${YtDlpExtractor.hostOf(initialTask.url)} hasCookie=${!initialTask.cookie.isNullOrBlank()} " +
                    "workerEligible=${isEligibleForYtDlpStreamFallback(initialTask)}"
            )
        }

        var activeTask = initialTask
        var activeChunks = existingChunks
        var activeTempFile = existingTempFile

        // Worker-first (Layer A) for TikTok: single-session ytdlp_worker.py download sharing
        // live ydl.cookiejar. If Layer A still gets HTTP 401/403 (e.g. Python TLS blocked),
        // Layer B silently resolves a fresh WebView MP4 + cookies and hands off to OkHttp below.
        var workerFirstAttempted = skipWorkerFirst
        var resolvedViaSilentWebView = skipWorkerFirst
        if (!skipWorkerFirst &&
            totalDownloadedAtomic.get() == 0L &&
            isEligibleForYtDlpStreamFallback(activeTask)
        ) {
            val workerStream = ytDlpStreamFallbackProvider?.invoke()
            if (workerStream != null) {
                workerFirstAttempted = true
                YtDlpExtractor.logTikTokDebug(
                    "MultiThreadDownloadEngine: entering Layer A worker-first ytdlp_worker.py path for task#$taskId " +
                        "sourceHost=${YtDlpExtractor.hostOf(activeTask.sourcePageUrl.orEmpty())} " +
                        "formatId=${YtDlpDirectFormatDescriptor.decode(activeTask.audioPlaylistUrl).orEmpty()} " +
                        "audioOnly=${isAudioOnlyTask(activeTask)}"
                )
                try {
                    runYtDlpStreamFallback(
                        task = activeTask,
                        fallback = workerStream,
                        originalError = null,
                        totalDownloadedAtomic = totalDownloadedAtomic,
                        onProgress = onProgress
                    )
                    return@withContext
                } catch (ce: CancellationException) {
                    YtDlpExtractor.logTikTokDebug(
                        "MultiThreadDownloadEngine: worker-first cancelled for task#$taskId"
                    )
                    withContext(NonCancellable) {
                        repository.updateTaskProgress(taskId, 0L)
                        repository.clearRuntimeMetrics(taskId)
                    }
                    throw ce
                } catch (_: YtDlpNotInstalledException) {
                    YtDlpExtractor.logTikTokDebug(
                        "MultiThreadDownloadEngine: yt-dlp not installed for task#$taskId; falling back to OkHttp"
                    )
                } catch (workerErr: Throwable) {
                    YtDlpExtractor.logTikTokDebug(
                        "MultiThreadDownloadEngine: Layer A worker-first failed for task#$taskId " +
                            "err=${workerErr.javaClass.simpleName}: ${workerErr.message}"
                    )

                    val silentResolver = if (isHttp401Or403Error(workerErr) &&
                        !activeTask.sourcePageUrl.isNullOrBlank()
                    ) {
                        silentWebViewResolverProvider?.invoke()
                    } else {
                        null
                    }

                    if (silentResolver != null) {
                        val sourcePageUrl = activeTask.sourcePageUrl!!.trim()
                        YtDlpExtractor.logTikTokDebug(
                            "MultiThreadDownloadEngine: Layer A hit 401/403 on task#$taskId; " +
                                "triggering Layer B silent WebView resolver for host=${YtDlpExtractor.hostOf(sourcePageUrl)}"
                        )
                        val resolveResult = try {
                            silentResolver.resolve(sourcePageUrl, silentWebViewTimeoutMs)
                        } catch (ce: CancellationException) {
                            YtDlpExtractor.logTikTokDebug(
                                "MultiThreadDownloadEngine: Layer B silent WebView cancelled for task#$taskId"
                            )
                            withContext(NonCancellable) {
                                repository.updateTaskProgress(taskId, 0L)
                                repository.clearRuntimeMetrics(taskId)
                            }
                            throw ce
                        }

                        val resolved = resolveResult.getOrNull()
                        if (resolved != null) {
                            YtDlpExtractor.logTikTokDebug(
                                "MultiThreadDownloadEngine: Layer B resolved fresh MP4 for task#$taskId " +
                                    "mediaHost=${YtDlpExtractor.hostOf(resolved.mediaUrl)}; handing off to OkHttp"
                            )
                            val extraHeadersJson = resolved.toExtraCustomHeadersJson()
                            repository.refreshTaskUrlAndSession(
                                taskId = taskId,
                                newUrl = resolved.mediaUrl,
                                cookie = resolved.cookie,
                                referer = resolved.referer,
                                userAgent = resolved.userAgent,
                                customHeadersJson = extraHeadersJson
                            )
                            repository.updateTaskStatus(taskId, DownloadStatus.DOWNLOADING, errorMessage = null)
                            activeTask = repository.getTask(taskId) ?: activeTask.copy(
                                url = resolved.mediaUrl,
                                cookie = resolved.cookie,
                                referer = resolved.referer,
                                userAgent = resolved.userAgent,
                                customHeadersJson = extraHeadersJson,
                                status = DownloadStatus.DOWNLOADING
                            )
                            activeChunks = emptyList()
                            activeTempFile = null
                            resolvedViaSilentWebView = true
                        } else {
                            val resolveErr = resolveResult.exceptionOrNull()
                            val reason = (resolveErr as? SilentWebViewResolveException)?.reason
                                ?: SilentWebViewFailureReason.WEBVIEW_ERROR
                            val fallbackMsg = SilentWebViewMediaResolver.buildSmartReAuthFallbackMessage(
                                reason = reason,
                                originalErrorMessage = workerErr.message
                            )
                            val exhausted = YtDlpStreamFallbackExhaustedException(
                                message = fallbackMsg,
                                httpStatusCode = 403,
                                cause = resolveErr ?: workerErr
                            )
                            AppLog.w(
                                DEBUG_TAG,
                                "downloadTask Layer B silent WebView resolver failed: taskId=$taskId, reason=$reason, error=$fallbackMsg",
                                resolveErr ?: workerErr
                            )
                            withContext(NonCancellable) {
                                repository.updateTaskProgress(taskId, 0L)
                                repository.updateTaskStatus(
                                    taskId = taskId,
                                    status = DownloadStatus.FAILED,
                                    errorMessage = fallbackMsg
                                )
                            }
                            throw exhausted
                        }
                    } else {
                        AppLog.w(
                            DEBUG_TAG,
                            "downloadTask worker-first yt-dlp stream failed: taskId=$taskId, error=${workerErr.message}",
                            workerErr
                        )
                        withContext(NonCancellable) {
                            repository.updateTaskProgress(taskId, 0L)
                            repository.updateTaskStatus(
                                taskId = taskId,
                                status = DownloadStatus.FAILED,
                                errorMessage = workerErr.message ?: localizedString(R.string.error_download_generic)
                            )
                        }
                        throw workerErr
                    }
                }
            }
        }

        try {
            var prepared = prepareDownload(sessionClient, activeTask, activeChunks, activeTempFile)
            var restartCount = 0
            while (true) {
                val tempFile = prepared.tempFile
                val chunks = prepared.chunks
                val totalBytes = prepared.totalBytes
                var supportsRange = prepared.supportsRange
                val fileName = prepared.fileName
                val mimeType = prepared.mimeType
                var targetThreads = prepared.targetThreads
                val ifRangeValidator = resolveIfRangeValidator(prepared.etag, prepared.lastModified)

                val trackedChunks = CopyOnWriteArrayList(
                    chunks.map { entity ->
                        TrackedChunkState(
                            chunkId = entity.id,
                            chunkIndex = entity.chunkIndex,
                            startByte = entity.startByte,
                            initialEndByte = entity.endByte,
                            initialDownloadedBytes = entity.downloadedBytes,
                            initialCompleted = entity.isCompleted
                        )
                    }
                )

                totalDownloadedAtomic.set(chunks.sumOf { it.downloadedBytes })

                val incompleteStates = trackedChunks.filter { !it.isCompleted.get() }
                var useDirectPositional = supportsRange && totalBytes > 0L

                var needsCleanRestart = false
                if (incompleteStates.isNotEmpty()) {
                    val preallocateBytes = if (useDirectPositional) totalBytes else -1L
                    val positionalWriter = DirectPositionalWriter.open(
                        context = context,
                        file = tempFile,
                        preallocateBytes = preallocateBytes,
                        isResuming = prepared.isResuming
                    )
                    try {
                        coroutineScope {
                            val tickerJob = launch {
                                var lastSampleTime = SystemClock.elapsedRealtime()
                                var lastSampleBytes = totalDownloadedAtomic.get()
                                var smoothedSpeed = 0.0
                                var sessionPeakSpeedBps = 0L

                                while (isActive) {
                                    delay(PROGRESS_FLUSH_INTERVAL_MS)
                                    val now = SystemClock.elapsedRealtime()
                                    val currentBytes = totalDownloadedAtomic.get()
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
                                    val etaSeconds = if (totalBytes > 0L && speedBytesPerSec > 0L) {
                                        ((totalBytes - currentBytes).coerceAtLeast(0L)) / speedBytesPerSec
                                    } else {
                                        null
                                    }
                                    val activeThreads = activeThreadsAtomic.get()
                                    val threadBlocks = computeThreadBlocks(
                                        chunks = trackedChunks,
                                        totalBytes = totalBytes,
                                        targetThreads = targetThreads,
                                        supportsRange = supportsRange
                                    )
                                    val segmentMapProgresses = threadBlocks.map { it.progress }

                                    repository.updateTaskProgress(taskId, currentBytes)
                                    repository.updateRuntimeMetrics(
                                        taskId,
                                        DownloadRuntimeMetrics(
                                            speedBytesPerSec = speedBytesPerSec,
                                            peakSpeedBytesPerSec = sessionPeakSpeedBps,
                                            etaSeconds = etaSeconds,
                                            activeThreads = activeThreads,
                                            chunkProgresses = segmentMapProgresses,
                                            threadBlocks = threadBlocks
                                        )
                                    )
                                    onProgress(
                                        DownloadProgressSnapshot(
                                            taskId = taskId,
                                            fileName = fileName,
                                            downloadedBytes = currentBytes,
                                            totalBytes = totalBytes,
                                            speedBytesPerSec = speedBytesPerSec,
                                            etaSeconds = etaSeconds,
                                            activeThreads = activeThreads,
                                            isMerging = false
                                        )
                                    )

                                    lastSampleTime = now
                                    lastSampleBytes = currentBytes
                                }
                            }

                            try {
                                val customHeaders = CustomHeadersParser.parseJson(activeTask.customHeadersJson)
                                try {
                                    runAdaptiveWorkerPool(
                                        sessionClient = sessionClient,
                                        taskId = taskId,
                                        url = activeTask.url,
                                        cookie = activeTask.cookie,
                                        referer = activeTask.referer,
                                        userAgent = activeTask.userAgent,
                                        customHeaders = customHeaders,
                                        writer = positionalWriter,
                                        totalBytes = totalBytes,
                                        trackedChunks = trackedChunks,
                                        incompleteStates = incompleteStates,
                                        targetThreads = targetThreads,
                                        supportsRange = supportsRange,
                                        ifRangeValidator = ifRangeValidator,
                                        totalDownloadedAtomic = totalDownloadedAtomic,
                                        activeThreadsAtomic = activeThreadsAtomic
                                    )
                                } catch (changed: RemoteFileChangedException) {
                                    if (!prepared.isResuming || restartCount >= 1) {
                                        throw NonRetryableDownloadException(
                                            changed.message ?: localizedString(R.string.error_invalid_byte_range)
                                        )
                                    }
                                    AppLog.w(
                                        DEBUG_TAG,
                                        "Task #$taskId: remote file changed during resume (${changed.message}); restarting cleanly from byte 0"
                                    )
                                    needsCleanRestart = true
                                } catch (rangeDenied: RangeAccessDeniedException) {
                                    if (!supportsRange) {
                                        throw NonRetryableDownloadException(
                                            rangeDenied.message ?: localizedString(R.string.error_link_expired_reauth, 403)
                                        )
                                    }
                                    val discardedBytes = totalDownloadedAtomic.getAndSet(0L)
                                    AppLog.d(
                                        DEBUG_TAG,
                                        "Task #$taskId: Range request rejected with 403 (discarded=$discardedBytes B); " +
                                            "restarting as single-stream non-Range GET"
                                    )
                                    supportsRange = false
                                    targetThreads = 1
                                    useDirectPositional = false
                                    positionalWriter.truncate(0L)
                                    repository.updateTaskProgress(taskId, 0L)
                                    val singleChunkDefs = createChunkDefinitions(
                                        taskId = taskId,
                                        totalBytes = totalBytes,
                                        supportsRange = false,
                                        threadCount = 1
                                    )
                                    repository.updateTaskMetadata(
                                        taskId = taskId,
                                        fileName = fileName,
                                        mimeType = mimeType,
                                        tempFilePath = tempFile.absolutePath,
                                        totalBytes = totalBytes,
                                        supportsRange = false,
                                        threadCount = 1,
                                        etag = prepared.etag,
                                        lastModified = prepared.lastModified
                                    )
                                    val persistedSingle = repository.replaceChunks(taskId, singleChunkDefs)
                                    val singleStates = persistedSingle.map { entity ->
                                        TrackedChunkState(
                                            chunkId = entity.id,
                                            chunkIndex = entity.chunkIndex,
                                            startByte = entity.startByte,
                                            initialEndByte = entity.endByte,
                                            initialDownloadedBytes = entity.downloadedBytes,
                                            initialCompleted = entity.isCompleted
                                        )
                                    }
                                    trackedChunks.clear()
                                    trackedChunks.addAll(singleStates)
                                    runAdaptiveWorkerPool(
                                        sessionClient = sessionClient,
                                        taskId = taskId,
                                        url = activeTask.url,
                                        cookie = activeTask.cookie,
                                        referer = activeTask.referer,
                                        userAgent = activeTask.userAgent,
                                        customHeaders = customHeaders,
                                        writer = positionalWriter,
                                        totalBytes = totalBytes,
                                        trackedChunks = trackedChunks,
                                        incompleteStates = singleStates,
                                        targetThreads = 1,
                                        supportsRange = false,
                                        ifRangeValidator = null,
                                        totalDownloadedAtomic = totalDownloadedAtomic,
                                        activeThreadsAtomic = activeThreadsAtomic
                                    )
                                }
                            } finally {
                                tickerJob.cancel()
                            }
                        }
                    } finally {
                        // All workers inside coroutineScope have exited; flush data to disk (force(false)) and close cleanly
                        withContext(NonCancellable) {
                            positionalWriter.syncAndClose()
                        }
                    }
                }

                if (needsCleanRestart) {
                    restartCount++
                    totalDownloadedAtomic.set(0L)
                    repository.replaceChunks(taskId, emptyList())
                    repository.updateTaskProgress(taskId, 0L)
                    if (tempFile.exists()) {
                        runCatching { tempFile.delete() }
                    }
                    val freshTask = repository.getTask(taskId) ?: activeTask
                    activeTask = freshTask
                    prepared = prepareDownload(sessionClient, freshTask, emptyList(), null)
                    continue
                }

                // Zero-merge completion: all byte ranges are already in place in the single staging file (mergeMs = 0)
                val mergeMs = 0L
                val finalChunks = repository.getChunks(taskId)
                val finalDownloadedBytes = finalChunks.sumOf { it.downloadedBytes }
                val actualFileSize = tempFile.length()

                if (totalBytes > 0L) {
                    if (finalDownloadedBytes != totalBytes || actualFileSize != totalBytes) {
                        throw IOException(
                            localizedString(
                                R.string.error_file_size_verification_failed,
                                totalBytes,
                                finalDownloadedBytes,
                                actualFileSize
                            )
                        )
                    }
                }

                val resolvedFinalSize = if (totalBytes > 0L) totalBytes else actualFileSize
                repository.updateTaskProgress(taskId, resolvedFinalSize)

                // Export single staging file directly via 4 MB bulk copy (no "Merging..." stage for HTTP)
                val exportStartMs = SystemClock.elapsedRealtime()
                var exportSucceeded = false
                val exportInfo = try {
                    val info = fileExporter.exportToPublicDownloads(
                        context = context,
                        tempFile = tempFile,
                        fileName = fileName,
                        mimeType = mimeType,
                        targetSubdir = initialTask.targetSubdir,
                        groupTitle = initialTask.groupTitle
                    )
                    exportSucceeded = true
                    info
                } finally {
                    if (exportSucceeded && tempFile.exists()) {
                        runCatching { tempFile.delete() }
                    }
                }
                val exportMs = (SystemClock.elapsedRealtime() - exportStartMs).coerceAtLeast(0L)

                val engineLabel = if (useDirectPositional) {
                    HttpPerfTelemetry.ENGINE_DIRECT_POSITIONAL
                } else {
                    HttpPerfTelemetry.ENGINE_SEQUENTIAL_STREAM
                }
                lastCompletionTelemetry = HttpPerfTelemetry.logCompletion(
                    engine = engineLabel,
                    threads = targetThreads,
                    sizeBytes = resolvedFinalSize,
                    mergeMs = mergeMs,
                    exportMs = exportMs
                )

                AppLog.d(
                    DEBUG_TAG,
                    "downloadTask completed: taskId=$taskId, engine=$engineLabel, size=$resolvedFinalSize, " +
                        "mergeMs=$mergeMs, exportMs=$exportMs, actualName=${exportInfo.actualFileName}, " +
                        "relPath=${exportInfo.actualRelativePath}, exportedUri=${exportInfo.uriString}"
                )

                repository.markTaskCompleted(
                    taskId = taskId,
                    downloadedBytes = resolvedFinalSize,
                    totalBytes = resolvedFinalSize,
                    exportedUri = exportInfo.uriString,
                    fileName = exportInfo.actualFileName,
                    exportedRelativePath = exportInfo.actualRelativePath,
                    category = exportInfo.category,
                    targetSubdir = exportInfo.targetSubdir
                )
                break
            }
        } catch (e: CancellationException) {
            AppLog.d(DEBUG_TAG, "downloadTask cancelled: taskId=$taskId, downloaded=${totalDownloadedAtomic.get()}")
            withContext(NonCancellable) {
                repository.updateTaskProgress(taskId, totalDownloadedAtomic.get())
                repository.clearRuntimeMetrics(taskId)
            }
            throw e
        } catch (e: Throwable) {
            val fallback = if (!workerFirstAttempted &&
                totalDownloadedAtomic.get() == 0L &&
                isHttp401Or403Error(e) &&
                isEligibleForYtDlpStreamFallback(initialTask)
            ) {
                ytDlpStreamFallbackProvider?.invoke()
            } else {
                null
            }

            if (fallback != null) {
                YtDlpExtractor.logTikTokDebug(
                    "MultiThreadDownloadEngine: reactive 401/403 fallback entry for task#$taskId " +
                        "httpCode=${(e as? NonRetryableDownloadException)?.httpStatusCode}"
                )
                AppLog.w(
                    DEBUG_TAG,
                    "Task #$taskId hit initial HTTP 401/403 at 0 B on TikTok CDN; " +
                        "falling back once to warm yt-dlp worker stream"
                )
                try {
                    runYtDlpStreamFallback(
                        task = initialTask,
                        fallback = fallback,
                        originalError = e,
                        totalDownloadedAtomic = totalDownloadedAtomic,
                        onProgress = onProgress
                    )
                    return@withContext
                } catch (ce: CancellationException) {
                    AppLog.d(DEBUG_TAG, "downloadTask warm yt-dlp fallback cancelled: taskId=$taskId")
                    withContext(NonCancellable) {
                        repository.updateTaskProgress(taskId, 0L)
                        repository.clearRuntimeMetrics(taskId)
                    }
                    throw ce
                } catch (fallbackErr: Throwable) {
                    YtDlpExtractor.logTikTokDebug(
                        "MultiThreadDownloadEngine: reactive fallback failed for task#$taskId " +
                            "err=${fallbackErr.javaClass.simpleName}: ${fallbackErr.message}"
                    )
                    AppLog.w(
                        DEBUG_TAG,
                        "downloadTask warm yt-dlp fallback failed: taskId=$taskId, error=${fallbackErr.message}",
                        fallbackErr
                    )
                    withContext(NonCancellable) {
                        repository.updateTaskProgress(taskId, 0L)
                        repository.updateTaskStatus(
                            taskId = taskId,
                            status = DownloadStatus.FAILED,
                            errorMessage = e.message ?: fallbackErr.message ?: localizedString(R.string.error_download_generic)
                        )
                    }
                    throw fallbackErr
                }
            }

            if (isTikTokTask) {
                YtDlpExtractor.logTikTokDebug(
                    "MultiThreadDownloadEngine: OkHttp path failed for task#$taskId " +
                        "httpCode=${(e as? NonRetryableDownloadException)?.httpStatusCode} " +
                        "downloaded=${totalDownloadedAtomic.get()} resolvedViaSilentWebView=$resolvedViaSilentWebView " +
                        "err=${e.javaClass.simpleName}: ${e.message}"
                )
            }
            AppLog.d(DEBUG_TAG, "downloadTask failed: taskId=$taskId, error=${e.javaClass.simpleName}: ${e.message}")
            withContext(NonCancellable) {
                repository.updateTaskProgress(taskId, totalDownloadedAtomic.get())
                repository.updateTaskStatus(
                    taskId = taskId,
                    status = DownloadStatus.FAILED,
                    errorMessage = e.message ?: localizedString(R.string.error_download_generic)
                )
            }
            if (resolvedViaSilentWebView && isHttp401Or403Error(e) && e !is YtDlpStreamFallbackExhaustedException) {
                throw YtDlpStreamFallbackExhaustedException(
                    message = e.message ?: localizedString(R.string.error_download_generic),
                    httpStatusCode = (e as? NonRetryableDownloadException)?.httpStatusCode ?: 403,
                    cause = e
                )
            }
            throw e
        }
    }

    private suspend fun runYtDlpStreamFallback(
        task: DownloadTaskEntity,
        fallback: YtDlpStreamFallback,
        originalError: Throwable?,
        totalDownloadedAtomic: AtomicLong,
        onProgress: (DownloadProgressSnapshot) -> Unit
    ) {
        val taskId = task.id
        val sourcePageUrl = task.sourcePageUrl?.trim().orEmpty()
        val tempFile = fileExporter.createDirectStagingFile(context, taskId)
        if (tempFile.exists()) {
            runCatching { tempFile.delete() }
        }

        val fallbackFileName = resolveFinalFileName(task, suggestedFileName = null)
        val initialMime = task.mimeType.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: "video/mp4"

        repository.replaceChunks(taskId, emptyList())
        repository.updateTaskMetadata(
            taskId = taskId,
            fileName = fallbackFileName,
            mimeType = initialMime,
            tempFilePath = tempFile.absolutePath,
            totalBytes = -1L,
            supportsRange = false,
            threadCount = 1
        )
        repository.updateTaskProgress(taskId, 0L)
        totalDownloadedAtomic.set(0L)

        val latestTotalBytes = AtomicLong(-1L)
        val lastPersistedTotal = AtomicLong(-1L)
        val peakSpeedBps = AtomicLong(0L)

        val streamResult = try {
            coroutineScope {
                val dbSyncJob = launch {
                    while (isActive) {
                        delay(PROGRESS_FLUSH_INTERVAL_MS)
                        val bytes = totalDownloadedAtomic.get()
                        val total = latestTotalBytes.get()
                        if (total > 0L && lastPersistedTotal.compareAndSet(-1L, total)) {
                            repository.updateTaskMetadata(
                                taskId = taskId,
                                fileName = fallbackFileName,
                                mimeType = initialMime,
                                tempFilePath = tempFile.absolutePath,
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
                    val preferredFormatId = YtDlpDirectFormatDescriptor.decode(task.audioPlaylistUrl)
                    fallback.downloadStream(
                        sourcePageUrl = sourcePageUrl,
                        outputFile = tempFile,
                        referer = task.referer?.takeIf { it.isNotBlank() } ?: "https://www.tiktok.com/",
                        formatId = preferredFormatId,
                        audioOnly = isAudioOnlyTask(task)
                    ) { progress ->
                        val downloaded = progress.downloadedBytes.coerceAtLeast(0L)
                        val total = progress.totalBytes
                        val speed = progress.speedBytesPerSec.coerceAtLeast(0L)
                        totalDownloadedAtomic.set(downloaded)
                        if (total > 0L) {
                            latestTotalBytes.set(total)
                        }
                        val nextPeak = maxOf(peakSpeedBps.get(), speed)
                        peakSpeedBps.set(nextPeak)
                        val etaSeconds = if (total > 0L && speed > 0L) {
                            ((total - downloaded).coerceAtLeast(0L) / speed)
                        } else {
                            null
                        }
                        val progressFraction = if (total > 0L) {
                            (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        repository.updateRuntimeMetrics(
                            taskId = taskId,
                            metrics = DownloadRuntimeMetrics(
                                speedBytesPerSec = speed,
                                peakSpeedBytesPerSec = nextPeak,
                                etaSeconds = etaSeconds,
                                activeThreads = 1,
                                chunkProgresses = listOf(progressFraction),
                                threadBlocks = listOf(
                                    ThreadBlockProgress(
                                        index = 0,
                                        progress = progressFraction,
                                        isActive = true,
                                        isCompleted = total > 0L && downloaded >= total
                                    )
                                )
                            )
                        )
                        onProgress(
                            DownloadProgressSnapshot(
                                taskId = taskId,
                                fileName = fallbackFileName,
                                downloadedBytes = downloaded,
                                totalBytes = total,
                                speedBytesPerSec = speed,
                                etaSeconds = etaSeconds,
                                activeThreads = 1,
                                isMerging = false
                            )
                        )
                    }
                } finally {
                    dbSyncJob.cancel()
                }
            }
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                if (tempFile.exists()) {
                    runCatching { tempFile.delete() }
                }
            }
            throw ce
        }

        val outcome = streamResult.getOrElse { fallbackErr ->
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
            if (fallbackErr is YtDlpNotInstalledException && originalError == null) {
                throw fallbackErr
            }
            val statusCode = (originalError as? NonRetryableDownloadException)?.httpStatusCode
                ?: (fallbackErr as? NonRetryableDownloadException)?.httpStatusCode
                ?: (fallbackErr as? YtDlpExecutionException)?.httpStatusCode
            throw YtDlpStreamFallbackExhaustedException(
                message = originalError?.message
                    ?: fallbackErr.message
                    ?: localizedString(R.string.error_download_generic),
                httpStatusCode = statusCode,
                cause = fallbackErr
            )
        }

        val actualSize = tempFile.takeIf { it.exists() }?.length() ?: 0L
        if (actualSize <= 0L) {
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
            val statusCode = (originalError as? NonRetryableDownloadException)?.httpStatusCode
            throw YtDlpStreamFallbackExhaustedException(
                message = originalError?.message ?: localizedString(R.string.error_download_generic),
                httpStatusCode = statusCode,
                cause = IOException("Warm yt-dlp worker produced an empty file")
            )
        }

        val resolvedMime = outcome.mimeType?.takeIf { it.isNotBlank() } ?: initialMime
        val resolvedSize = actualSize
        totalDownloadedAtomic.set(resolvedSize)
        repository.updateTaskProgress(taskId, resolvedSize)

        var exportSucceeded = false
        val exportInfo = try {
            val info = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = tempFile,
                fileName = fallbackFileName,
                mimeType = resolvedMime,
                targetSubdir = task.targetSubdir,
                groupTitle = task.groupTitle
            )
            exportSucceeded = true
            info
        } finally {
            if (exportSucceeded && tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }

        YtDlpExtractor.logTikTokDebug(
            "MultiThreadDownloadEngine: worker download COMPLETED task#$taskId size=$resolvedSize " +
                "formatId=${outcome.formatId.orEmpty()} file=${exportInfo.actualFileName}"
        )
        AppLog.d(
            DEBUG_TAG,
            "downloadTask completed via warm yt-dlp worker stream: taskId=$taskId, size=$resolvedSize, " +
                "actualName=${exportInfo.actualFileName}, exportedUri=${exportInfo.uriString}"
        )

        repository.markTaskCompleted(
            taskId = taskId,
            downloadedBytes = resolvedSize,
            totalBytes = resolvedSize,
            exportedUri = exportInfo.uriString,
            fileName = exportInfo.actualFileName,
            exportedRelativePath = exportInfo.actualRelativePath,
            category = exportInfo.category,
            targetSubdir = exportInfo.targetSubdir
        )
    }

    private fun isAudioOnlyTask(task: DownloadTaskEntity): Boolean {
        if (task.category.equals(FileCategory.AUDIO.folderName, ignoreCase = true)) {
            val lowerName = task.fileName.lowercase()
            return lowerName.endsWith(".m4a") ||
                lowerName.endsWith(".mp3") ||
                lowerName.endsWith(".opus") ||
                lowerName.endsWith(".aac") ||
                lowerName.endsWith(".ogg")
        }
        return false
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

    private fun isEligibleForYtDlpStreamFallback(task: DownloadTaskEntity): Boolean {
        if (task.downloadType != DownloadType.DIRECT &&
            task.downloadType != DownloadType.PAIRED_STREAM
        ) {
            return false
        }
        // Photo gallery images and TikTok photo/slideshow assets are direct CDN files, not yt-dlp video streams.
        if (task.category.equals(FileCategory.IMAGES.folderName, ignoreCase = true)) {
            return false
        }
        val pageUrl = task.sourcePageUrl?.trim().orEmpty()
        if (pageUrl.isEmpty()) return false
        if (com.sdm.speeddownloadmanager.engine.extractor.TikTokPhotoModeDetector.isTikTokPhotoModeUrl(pageUrl)) {
            return false
        }
        val lower = pageUrl.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (YtDlpWorkerProtocol.isYouTubeUrl(pageUrl)) return false
        return YtDlpExtractor.isTikTokHost(pageUrl) || TikTokMediaCandidate.isTikTokHost(task.url)
    }

    private suspend fun runAdaptiveWorkerPool(
        sessionClient: OkHttpClient,
        taskId: Long,
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        writer: DirectPositionalWriter,
        totalBytes: Long,
        trackedChunks: CopyOnWriteArrayList<TrackedChunkState>,
        incompleteStates: List<TrackedChunkState>,
        targetThreads: Int,
        supportsRange: Boolean,
        ifRangeValidator: String?,
        totalDownloadedAtomic: AtomicLong,
        activeThreadsAtomic: AtomicInteger
    ) = coroutineScope {
        val maxWorkers = if (supportsRange) {
            targetThreads.coerceIn(1, AppSettings.MAX_THREADS)
        } else {
            1
        }
        val workerBufferSize = DirectPositionalWriter.resolveWorkerBufferSize(totalBytes, maxWorkers)
        val aliveWorkers = AtomicInteger(1) // Starts with Worker #0 only (slow-start)
        val stopRampUp = AtomicBoolean(false)
        val firstByteSignal = CompletableDeferred<Unit>()
        val queueMutex = Mutex()
        val chunkQueue = ArrayDeque<TrackedChunkState>(incompleteStates)
        val inFlightChunkIds = HashSet<Long>()
        var nextChunkIndex = (trackedChunks.maxOfOrNull { it.chunkIndex } ?: -1) + 1
        var allDone = false
        var queueChanged = CompletableDeferred<Unit>()
        var rampUpJob: Job? = null

        fun signalQueueChangedLocked() {
            queueChanged.complete(Unit)
            queueChanged = CompletableDeferred()
        }

        /**
         * Dynamic Segment Stealing (Work Stealing):
         * Must be called while holding [queueMutex]. Splits the largest remaining in-flight chunk
         * when it has >= 2 MB left so an idle worker can accelerate tail completion.
         */
        suspend fun tryStealChunkLocked(workerIndex: Int): TrackedChunkState? {
            if (!supportsRange || stopRampUp.get() || trackedChunks.size >= MAX_TOTAL_CHUNKS) {
                return null
            }

            var bestDonor: TrackedChunkState? = null
            var bestRemaining = 0L

            for (candidate in trackedChunks) {
                if (candidate.chunkId !in inFlightChunkIds || candidate.isCompleted.get()) continue
                if (candidate.dynamicEndByte.get() < candidate.startByte) continue
                val rem = candidate.remainingBytes()
                if (rem >= workStealMinRemainingBytes && rem > bestRemaining) {
                    bestRemaining = rem
                    bestDonor = candidate
                }
            }

            val donor = bestDonor ?: return null
            if (donor.isCompleted.get()) return null
            val oldEnd = donor.dynamicEndByte.get()
            val downloadedNow = donor.downloadedBytes.get()
            val currentPos = donor.startByte + downloadedNow
            val remaining = oldEnd - currentPos + 1L
            if (remaining < workStealMinRemainingBytes) return null

            val splitOffset = currentPos + (remaining / 2L)
            if (splitOffset <= currentPos || splitOffset >= oldEnd) return null

            val stolenChunkIndex = nextChunkIndex++
            val stolenStart = splitOffset + 1L
            val stolenEntity = DownloadChunkEntity(
                taskId = taskId,
                chunkIndex = stolenChunkIndex,
                startByte = stolenStart,
                endByte = oldEnd,
                downloadedBytes = 0L,
                isCompleted = false
            )

            // Shrink donor's upper bound in memory and persist donor update + new chunk in a single Room @Transaction
            donor.dynamicEndByte.set(splitOffset)
            val newChunkId = try {
                repository.splitChunkForWorkStealing(
                    donorChunkId = donor.chunkId,
                    donorNewEndByte = splitOffset,
                    donorDownloadedBytes = donor.downloadedBytes.get(),
                    stolenChunk = stolenEntity
                )
            } catch (e: Throwable) {
                donor.dynamicEndByte.set(oldEnd)
                throw e
            }
            val stolenState = TrackedChunkState(
                chunkId = newChunkId,
                chunkIndex = stolenChunkIndex,
                startByte = stolenStart,
                initialEndByte = oldEnd,
                initialDownloadedBytes = 0L,
                initialCompleted = false
            )
            trackedChunks.add(stolenState)
            inFlightChunkIds.add(stolenState.chunkId)

            AppLog.d(
                DEBUG_TAG,
                "Task #$taskId: Worker #$workerIndex STOLE range [$stolenStart..$oldEnd] " +
                    "(${(oldEnd - stolenStart + 1L) / 1024L} KB) from Chunk #${donor.chunkIndex} " +
                    "(new donor end=$splitOffset, totalChunks=${trackedChunks.size})"
            )
            return stolenState
        }

        fun launchWorker(workerIndex: Int): Job = launch(Dispatchers.IO) {
            val workerBuffer = WorkerWriteBuffer(workerBufferSize)
            while (true) {
                currentCoroutineContext().ensureActive()

                var waitDeferred: CompletableDeferred<Unit>? = null
                val nextChunk = queueMutex.withLock {
                    when {
                        chunkQueue.isNotEmpty() -> {
                            val popped = chunkQueue.removeFirst()
                            inFlightChunkIds.add(popped.chunkId)
                            popped
                        }
                        inFlightChunkIds.isEmpty() -> {
                            allDone = true
                            null
                        }
                        else -> {
                            val stolen = tryStealChunkLocked(workerIndex)
                            if (stolen != null) {
                                stolen
                            } else {
                                // Stay alive briefly in case another worker scales down & re-queues a chunk
                                waitDeferred = queueChanged
                                null
                            }
                        }
                    }
                }

                if (nextChunk == null) {
                    val deferred = waitDeferred
                    if (deferred != null) {
                        deferred.await()
                        continue
                    } else {
                        break
                    }
                }

                val outcome = downloadChunkForWorker(
                    sessionClient = sessionClient,
                    taskId = taskId,
                    workerIndex = workerIndex,
                    url = url,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = customHeaders,
                    writer = writer,
                    workerBuffer = workerBuffer,
                    chunkState = nextChunk,
                    stateLock = queueMutex,
                    supportsRange = supportsRange,
                    expectedTotalBytes = totalBytes,
                    ifRangeValidator = ifRangeValidator,
                    totalDownloadedAtomic = totalDownloadedAtomic,
                    activeThreadsAtomic = activeThreadsAtomic,
                    onFirstByteReceived = {
                        firstByteSignal.complete(Unit)
                    },
                    isLastWorker = { aliveWorkers.get() <= 1 },
                    onConnectionLimitHit = { error ->
                        if (workerIndex > 0 && stopRampUp.compareAndSet(false, true)) {
                            AppLog.d(
                                DEBUG_TAG,
                                "Task #$taskId: Worker #$workerIndex detected connection limit " +
                                    "(${error.javaClass.simpleName}: ${error.message}) — stopping ramp-up & work stealing"
                            )
                        }
                    },
                    tryScaleDown = { scaledState, error ->
                        queueMutex.withLock {
                            if (aliveWorkers.get() > 1) {
                                stopRampUp.set(true)
                                val remainingWorkers = aliveWorkers.decrementAndGet()
                                inFlightChunkIds.remove(scaledState.chunkId)
                                chunkQueue.addLast(scaledState)
                                signalQueueChangedLocked()
                                AppLog.d(
                                    DEBUG_TAG,
                                    "Task #$taskId: Scaled down active workers to $remainingWorkers " +
                                        "(Worker #$workerIndex hit connection limit: ${error.javaClass.simpleName}); " +
                                        "re-queued Chunk #${scaledState.chunkIndex} (${scaledState.downloadedBytes.get()} B)"
                                )
                                true
                            } else {
                                false
                            }
                        }
                    }
                )

                when (outcome) {
                    ChunkWorkerOutcome.COMPLETED -> {
                        firstByteSignal.complete(Unit)
                        queueMutex.withLock {
                            inFlightChunkIds.remove(nextChunk.chunkId)
                            if (chunkQueue.isEmpty() && inFlightChunkIds.isEmpty()) {
                                allDone = true
                                signalQueueChangedLocked()
                                rampUpJob?.cancel()
                            }
                        }
                    }
                    ChunkWorkerOutcome.SCALED_DOWN -> {
                        return@launch
                    }
                }
            }
        }

        AppLog.d(
            DEBUG_TAG,
            "Starting Slow-Start Adaptive Worker Pool (with Work Stealing) for taskId=$taskId: " +
                "maxWorkers=$maxWorkers, initialIncomplete=${incompleteStates.size}, targetThreads=$targetThreads, supportsRange=$supportsRange"
        )

        // Step 1: Launch Worker #0 alone first
        launchWorker(workerIndex = 0)

        // Step 2: Ramp up additional workers one by one ONLY after Worker #0 receives its first byte
        if (maxWorkers > 1) {
            rampUpJob = launch(Dispatchers.IO) {
                firstByteSignal.await()

                for (workerIndex in 1 until maxWorkers) {
                    if (rampUpIntervalMs > 0L) {
                        delay(rampUpIntervalMs)
                    }
                    currentCoroutineContext().ensureActive()

                    val spawnedCount = queueMutex.withLock {
                        val hasStealableWork = chunkQueue.isNotEmpty() ||
                            trackedChunks.any {
                                it.chunkId in inFlightChunkIds &&
                                    !it.isCompleted.get() &&
                                    it.remainingBytes() >= workStealMinRemainingBytes
                            }
                        if (stopRampUp.get() || allDone || !hasStealableWork) {
                            -1
                        } else {
                            aliveWorkers.incrementAndGet()
                        }
                    }

                    if (spawnedCount < 0) {
                        AppLog.d(
                            DEBUG_TAG,
                            "Task #$taskId: Ramp-up stopped before Worker #$workerIndex " +
                                "(stopRampUp=${stopRampUp.get()}, allDone=$allDone, aliveWorkers=${aliveWorkers.get()})"
                        )
                        break
                    }

                    AppLog.d(
                        DEBUG_TAG,
                        "Task #$taskId: Ramp-up launching Worker #$workerIndex (aliveWorkers=$spawnedCount)"
                    )
                    launchWorker(workerIndex = workerIndex)
                }
            }
        }
    }

    private fun computeThreadBlocks(
        chunks: List<TrackedChunkState>,
        totalBytes: Long,
        targetThreads: Int,
        supportsRange: Boolean
    ): List<ThreadBlockProgress> {
        val inputs = chunks.map { state ->
            HttpChunkProgressInput(
                startByte = state.startByte,
                endByte = state.dynamicEndByte.get(),
                downloadedBytes = state.downloadedBytes.get(),
                isCompleted = state.isCompleted.get(),
                isActive = state.isActive.get()
            )
        }
        return SegmentWorkStealingScheduler.computeHttpThreadBlocks(
            chunks = inputs,
            totalBytes = totalBytes,
            targetThreads = targetThreads,
            supportsRange = supportsRange
        )
    }

    private suspend fun prepareDownload(
        sessionClient: OkHttpClient,
        task: DownloadTaskEntity,
        existingChunks: List<DownloadChunkEntity>,
        existingTempFile: File?
    ): PreparedDownload {
        val stagingDir = fileExporter.getTempDownloadsDir(context)
        val chunksStructurallyValid = existingChunks.isNotEmpty() &&
            existingChunks.all { chunk ->
                val chunkLength = chunk.totalChunkBytes
                chunk.startByte >= 0L &&
                    chunkLength > 0L &&
                    chunk.downloadedBytes in 0L..chunkLength
            } &&
            existingChunks.sumOf { it.totalChunkBytes } == task.totalBytes

        // Backward compatibility: if resuming an older paused download that stored separate
        // .part_0 / .part_1 chunk files on disk, migrate them losslessly into the single staging file.
        var resolvedExistingTempFile = existingTempFile
        val existingTempMissingOrEmpty = resolvedExistingTempFile == null ||
            !resolvedExistingTempFile.exists() ||
            resolvedExistingTempFile.length() == 0L
        if (existingTempMissingOrEmpty && task.supportsRange && task.totalBytes > 0L && chunksStructurallyValid) {
            val migratedTarget = fileExporter.createDirectStagingFile(context, task.id)
            val migrated = DirectPositionalWriter.migrateLegacyChunkPartFilesIfPresent(
                context = context,
                stagingDir = stagingDir,
                taskId = task.id,
                legacyTempFilePath = task.tempFilePath,
                chunks = existingChunks,
                totalBytes = task.totalBytes,
                targetStagingFile = migratedTarget
            )
            if (migrated) {
                repository.updateTaskMetadata(
                    taskId = task.id,
                    fileName = task.fileName,
                    mimeType = task.mimeType,
                    tempFilePath = migratedTarget.absolutePath,
                    totalBytes = task.totalBytes,
                    supportsRange = task.supportsRange,
                    threadCount = task.threadCount
                )
                resolvedExistingTempFile = migratedTarget
            }
        }

        val tempFileLength = resolvedExistingTempFile?.takeIf { it.exists() }?.length() ?: -1L
        val allChunksCompleted = chunksStructurallyValid &&
            existingChunks.all { it.isCompleted && it.downloadedBytes == it.totalChunkBytes }

        // If all chunks are 100% completed and the staging file is intact on disk, skip directly to export
        val canExportDirectly = task.totalBytes > 0L &&
            allChunksCompleted &&
            resolvedExistingTempFile != null &&
            resolvedExistingTempFile.exists() &&
            tempFileLength == task.totalBytes

        if (canExportDirectly) {
            AppLog.d(
                DEBUG_TAG,
                "prepareDownload taskId=${task.id}: all chunks 100% completed and staging file intact " +
                    "($tempFileLength B), skipping directly to fast export"
            )
            return PreparedDownload(
                tempFile = resolvedExistingTempFile,
                chunks = existingChunks,
                totalBytes = task.totalBytes,
                supportsRange = task.supportsRange,
                fileName = task.fileName,
                mimeType = task.mimeType,
                targetThreads = task.threadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS),
                isResuming = true,
                etag = task.etag,
                lastModified = task.lastModified
            )
        }

        val hasIncompleteChunk = existingChunks.any { !it.isCompleted }
        val chunksConsistent = chunksStructurallyValid && hasIncompleteChunk

        val tempFileValid = resolvedExistingTempFile != null &&
            resolvedExistingTempFile.exists() &&
            tempFileLength > 0L &&
            tempFileLength <= task.totalBytes

        val canResumeExisting = task.supportsRange &&
            task.totalBytes > 0L &&
            chunksConsistent &&
            tempFileValid

        AppLog.d(
            DEBUG_TAG,
            "prepareDownload taskId=${task.id}: canResumeExisting=$canResumeExisting " +
                "(supportsRange=${task.supportsRange}, totalBytes=${task.totalBytes}, " +
                "chunks=${existingChunks.size}, hasIncomplete=$hasIncompleteChunk, " +
                "chunksConsistent=$chunksConsistent, tempFileLength=$tempFileLength)"
        )

        if (canResumeExisting) {
            return PreparedDownload(
                tempFile = resolvedExistingTempFile,
                chunks = existingChunks,
                totalBytes = task.totalBytes,
                supportsRange = true,
                fileName = task.fileName,
                mimeType = task.mimeType,
                targetThreads = task.threadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS),
                isResuming = true,
                etag = task.etag,
                lastModified = task.lastModified
            )
        }

        // Fresh start or inconsistent/corrupt state -> reset and probe cleanly
        val probe = probeMetadata(
            url = task.url,
            cookie = task.cookie,
            referer = task.referer,
            userAgent = task.userAgent,
            customHeaders = CustomHeadersParser.parseJson(task.customHeadersJson),
            client = sessionClient,
            sourcePageUrl = task.sourcePageUrl
        )
        val totalBytes = probe.totalBytes
        val supportsRange = probe.supportsRange

        val resolvedFileName = resolveFinalFileName(task, probe.suggestedFileName)
        val resolvedMimeType = probe.mimeType ?: task.mimeType

        if (isUnexpectedHtmlResponse(task.url, resolvedFileName, probe.mimeType)) {
            throw NonRetryableDownloadException(
                localizedString(R.string.error_unexpected_html_response)
            )
        }

        val tempFile = fileExporter.createDirectStagingFile(context, task.id)
        // Reclaimable space from previous temp / legacy part files of this task before StatFs check
        if (existingTempFile != null && existingTempFile.exists()) {
            existingTempFile.delete()
        }
        if (tempFile.exists()) {
            tempFile.delete()
        }
        DirectPositionalWriter.cleanupLegacyPartFiles(
            stagingDir = stagingDir,
            taskId = task.id,
            tempFilePath = task.tempFilePath
        )

        if (totalBytes > 0L) {
            StorageSpaceGuard.ensureSufficientSpace(
                context = context,
                targetDir = tempFile.parentFile ?: stagingDir,
                requiredBytes = totalBytes
            )
        }

        val effectiveThreads = if (supportsRange && totalBytes >= minMultithreadBytes) {
            task.threadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        } else {
            1
        }

        val chunkDefinitions = createChunkDefinitions(
            taskId = task.id,
            totalBytes = totalBytes,
            supportsRange = supportsRange,
            threadCount = effectiveThreads
        )

        repository.updateTaskMetadata(
            taskId = task.id,
            fileName = resolvedFileName,
            mimeType = resolvedMimeType,
            tempFilePath = tempFile.absolutePath,
            totalBytes = totalBytes,
            supportsRange = supportsRange,
            threadCount = effectiveThreads,
            etag = probe.etag,
            lastModified = probe.lastModified
        )
        repository.updateTaskProgress(task.id, 0L)
        val persistedChunks = repository.replaceChunks(task.id, chunkDefinitions)

        AppLog.d(
            DEBUG_TAG,
            "Fresh download prepared for taskId=${task.id}: fileName=$resolvedFileName, " +
                "staging=${tempFile.name}, totalBytes=$totalBytes, supportsRange=$supportsRange, threads=$effectiveThreads"
        )

        return PreparedDownload(
            tempFile = tempFile,
            chunks = persistedChunks,
            totalBytes = totalBytes,
            supportsRange = supportsRange,
            fileName = resolvedFileName,
            mimeType = resolvedMimeType,
            targetThreads = effectiveThreads,
            isResuming = false,
            etag = probe.etag,
            lastModified = probe.lastModified
        )
    }

    private fun resolveFinalFileName(task: DownloadTaskEntity, suggestedFileName: String?): String {
        val candidate = suggestedFileName?.trim()?.takeIf { it.isNotEmpty() } ?: return task.fileName
        val inferredFromUrl = DownloadRepository.sanitizeFileName(
            DownloadRepository.inferFileNameFromUrl(task.url)
        )
        val wasAutoGenerated = task.fileName == inferredFromUrl || task.fileName.startsWith("download_")
        return if (wasAutoGenerated) {
            DownloadRepository.sanitizeFileName(candidate)
        } else {
            task.fileName
        }
    }

    private fun createChunkDefinitions(
        taskId: Long,
        totalBytes: Long,
        supportsRange: Boolean,
        threadCount: Int
    ): List<DownloadChunkEntity> {
        if (!supportsRange || totalBytes <= 0L || threadCount <= 1) {
            return listOf(
                DownloadChunkEntity(
                    taskId = taskId,
                    chunkIndex = 0,
                    startByte = 0L,
                    endByte = if (totalBytes > 0L) totalBytes - 1L else -1L,
                    downloadedBytes = 0L,
                    isCompleted = false
                )
            )
        }

        val chunkSize = totalBytes / threadCount
        return (0 until threadCount).map { index ->
            val start = index * chunkSize
            val end = if (index == threadCount - 1) {
                totalBytes - 1L
            } else {
                ((index + 1) * chunkSize) - 1L
            }
            DownloadChunkEntity(
                taskId = taskId,
                chunkIndex = index,
                startByte = start,
                endByte = end,
                downloadedBytes = 0L,
                isCompleted = false
            )
        }
    }

    suspend fun probeMetadata(
        url: String,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeaders: Map<String, String> = emptyMap(),
        client: OkHttpClient = resolveSessionClient(),
        sourcePageUrl: String? = null
    ): ProbeResult {
        var totalBytes = -1L
        var supportsRange = false
        var suggestedFileName: String? = null
        var mimeType: String? = null
        var etag: String? = null
        var lastModified: String? = null
        var headSucceeded = false

        val isTikTok = isTikTokSourceOrUrl(url, sourcePageUrl)
        // TikTok signed CDN URLs frequently reject HEAD with HTTP 403 or poison edge cache.
        // Skip HEAD entirely on TikTok sources/CDN hosts and probe directly via GET (Range: bytes=0-0
        // with automatic fallback to plain single-stream GET).
        if (!isTikTok) {
            val headRequest = Request.Builder()
                .url(url)
                .head()
                .header("Accept-Encoding", "identity")
                .header("Cache-Control", "no-cache")
                .applySessionHeaders(
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = customHeaders
                )
                .build()

            val headCall = client.newCall(headRequest)
            val headHandle = currentCoroutineContext().job.invokeOnCompletion { headCall.cancel() }
            try {
                headCall.execute().use { response ->
                    if (response.isSuccessful) {
                        headSucceeded = true
                        totalBytes = response.header("Content-Length")?.toLongOrNull() ?: -1L
                        supportsRange = response.header("Accept-Ranges")
                            ?.contains("bytes", ignoreCase = true) == true
                        suggestedFileName = parseFileNameFromContentDisposition(
                            response.header("Content-Disposition")
                        )
                        mimeType = response.header("Content-Type")?.substringBefore(';')?.trim()
                        etag = sanitizeHeaderValue(response.header("ETag"))
                        lastModified = sanitizeHeaderValue(response.header("Last-Modified"))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                AppLog.d(DEBUG_TAG, "HEAD probe IOException (${e.message}), falling back to GET Range: bytes=0-0")
            } finally {
                headHandle.dispose()
            }
        } else {
            YtDlpExtractor.logTikTokDebug(
                "MultiThreadDownloadEngine.probeMetadata: skipping HEAD for urlHost=${YtDlpExtractor.hostOf(url)} " +
                    "sourceHost=${YtDlpExtractor.hostOf(sourcePageUrl.orEmpty())}"
            )
            AppLog.d(DEBUG_TAG, "Skipping HEAD probe for TikTok host: ${url.take(120)}")
        }

        if (totalBytes <= 0L || !supportsRange) {
            val rangeProbeRequest = Request.Builder()
                .url(url)
                .get()
                .header("Accept-Encoding", "identity")
                .header("Cache-Control", "no-cache")
                .applySessionHeaders(
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = customHeaders
                )
                .header("Range", "bytes=0-0")
                .build()

            var shouldTryPlainGetProbe = false
            val probeCall = client.newCall(rangeProbeRequest)
            val probeHandle = currentCoroutineContext().job.invokeOnCompletion { probeCall.cancel() }
            try {
                probeCall.execute().use { response ->
                    when (response.code) {
                        206 -> {
                            supportsRange = true
                            val parsedTotal = parseTotalFromContentRange(response.header("Content-Range"))
                            if (parsedTotal > 0L) {
                                totalBytes = parsedTotal
                            }
                            if (suggestedFileName == null) {
                                suggestedFileName = parseFileNameFromContentDisposition(
                                    response.header("Content-Disposition")
                                )
                            }
                            if (mimeType.isNullOrBlank()) {
                                mimeType = response.header("Content-Type")?.substringBefore(';')?.trim()
                            }
                            if (etag.isNullOrBlank()) {
                                etag = sanitizeHeaderValue(response.header("ETag"))
                            }
                            if (lastModified.isNullOrBlank()) {
                                lastModified = sanitizeHeaderValue(response.header("Last-Modified"))
                            }
                        }
                        in 200..299 -> {
                            supportsRange = false
                            val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                            if (contentLength > 0L) {
                                totalBytes = contentLength
                            }
                            if (suggestedFileName == null) {
                                suggestedFileName = parseFileNameFromContentDisposition(
                                    response.header("Content-Disposition")
                                )
                            }
                            if (mimeType.isNullOrBlank()) {
                                mimeType = response.header("Content-Type")?.substringBefore(';')?.trim()
                            }
                            if (etag.isNullOrBlank()) {
                                etag = sanitizeHeaderValue(response.header("ETag"))
                            }
                            if (lastModified.isNullOrBlank()) {
                                lastModified = sanitizeHeaderValue(response.header("Last-Modified"))
                            }
                            if (contentLength < 0L || contentLength > 65_536L) {
                                probeCall.cancel()
                            }
                        }
                        416 -> {
                            supportsRange = false
                            val parsedTotal = parseTotalFromContentRange(response.header("Content-Range"))
                            if (parsedTotal >= 0L) {
                                totalBytes = parsedTotal
                            }
                        }
                        403, 405, 501 -> {
                            if (headSucceeded && totalBytes > 0L) {
                                supportsRange = false
                            } else {
                                shouldTryPlainGetProbe = true
                            }
                        }
                        401, 404, 410 -> {
                            throw NonRetryableDownloadException(
                                message = buildHttpRejectionMessage(
                                    response.code,
                                    edgeDiagnosticSignature(response)
                                ),
                                httpStatusCode = response.code
                            )
                        }
                        else -> {
                            throw IOException(
                                localizedString(R.string.error_read_metadata_failed, response.code)
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                probeHandle.dispose()
            }

            if (shouldTryPlainGetProbe) {
                val plainGetRequest = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept-Encoding", "identity")
                    .header("Cache-Control", "no-cache")
                    .applySessionHeaders(
                        cookie = cookie,
                        referer = referer,
                        userAgent = userAgent,
                        customHeaders = customHeaders
                    )
                    .build()

                val plainGetCall = client.newCall(plainGetRequest)
                val plainGetHandle = currentCoroutineContext().job.invokeOnCompletion { plainGetCall.cancel() }
                try {
                    plainGetCall.execute().use { response ->
                        when (response.code) {
                            in 200..299 -> {
                                supportsRange = false
                                val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                                if (contentLength > 0L) {
                                    totalBytes = contentLength
                                }
                                if (suggestedFileName == null) {
                                    suggestedFileName = parseFileNameFromContentDisposition(
                                        response.header("Content-Disposition")
                                    )
                                }
                                if (mimeType.isNullOrBlank()) {
                                    mimeType = response.header("Content-Type")?.substringBefore(';')?.trim()
                                }
                                if (etag.isNullOrBlank()) {
                                    etag = sanitizeHeaderValue(response.header("ETag"))
                                }
                                if (lastModified.isNullOrBlank()) {
                                    lastModified = sanitizeHeaderValue(response.header("Last-Modified"))
                                }
                                if (contentLength < 0L || contentLength > 65_536L) {
                                    plainGetCall.cancel()
                                }
                            }
                            401, 403, 404, 410 -> {
                                // Diagnostics for CDN-side rejections: the response body is not logged
                                // (it can echo the signed URL), but the edge signature identifies the
                                // denial rule (e.g. Akamai `TCP_DENIED` + `cdn-cache=hit;type=static`).
                                val edgeSignature = edgeDiagnosticSignature(response)
                                if (isTikTok) {
                                    YtDlpExtractor.logTikTokDebug(
                                        "MultiThreadDownloadEngine.probeMetadata: plain GET HTTP ${response.code} " +
                                            "urlHost=${YtDlpExtractor.hostOf(url)} edge=[$edgeSignature]"
                                    )
                                }
                                AppLog.w(
                                    DEBUG_TAG,
                                    "Probe GET rejected HTTP ${response.code} for ${url.take(120)} | " +
                                        edgeSignature
                                )
                                throw NonRetryableDownloadException(
                                    message = buildHttpRejectionMessage(response.code, edgeSignature),
                                    httpStatusCode = response.code
                                )
                            }
                            else -> {
                                throw IOException(
                                    localizedString(R.string.error_read_metadata_failed, response.code)
                                )
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    plainGetHandle.dispose()
                }
            }
        }

        return ProbeResult(
            totalBytes = totalBytes,
            supportsRange = supportsRange,
            suggestedFileName = suggestedFileName,
            mimeType = mimeType,
            etag = etag,
            lastModified = lastModified
        )
    }

    private suspend fun downloadChunkForWorker(
        sessionClient: OkHttpClient,
        taskId: Long,
        workerIndex: Int,
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        writer: DirectPositionalWriter,
        workerBuffer: WorkerWriteBuffer,
        chunkState: TrackedChunkState,
        stateLock: Mutex,
        supportsRange: Boolean,
        expectedTotalBytes: Long,
        ifRangeValidator: String?,
        totalDownloadedAtomic: AtomicLong,
        activeThreadsAtomic: AtomicInteger,
        onFirstByteReceived: () -> Unit,
        isLastWorker: () -> Boolean,
        onConnectionLimitHit: (IOException) -> Unit,
        tryScaleDown: suspend (TrackedChunkState, IOException) -> Boolean
    ): ChunkWorkerOutcome {
        var attempt = 0
        val receivedBytesInChunk = AtomicBoolean(false)

        while (true) {
            currentCoroutineContext().ensureActive()
            val maxRetries = settingsRepository.currentSettings.maxRetries
                .coerceIn(AppSettings.MIN_RETRIES, AppSettings.MAX_RETRIES)
            try {
                downloadChunkOnce(
                    sessionClient = sessionClient,
                    taskId = taskId,
                    workerIndex = workerIndex,
                    url = url,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = customHeaders,
                    writer = writer,
                    workerBuffer = workerBuffer,
                    chunkState = chunkState,
                    stateLock = stateLock,
                    supportsRange = supportsRange,
                    expectedTotalBytes = expectedTotalBytes,
                    ifRangeValidator = ifRangeValidator,
                    isRetry = attempt > 0,
                    attempt = attempt,
                    totalDownloadedAtomic = totalDownloadedAtomic,
                    activeThreadsAtomic = activeThreadsAtomic,
                    onFirstByte = {
                        receivedBytesInChunk.set(true)
                        onFirstByteReceived()
                    }
                )
                return ChunkWorkerOutcome.COMPLETED
            } catch (e: CancellationException) {
                AppLog.d(DEBUG_TAG, "Task #$taskId Worker #$workerIndex Chunk #${chunkState.chunkIndex} cancelled")
                throw e
            } catch (e: RemoteFileChangedException) {
                throw e
            } catch (e: RangeAccessDeniedException) {
                if (workerIndex > 0) {
                    onConnectionLimitHit(e)
                    if (tryScaleDown(chunkState, e)) {
                        return ChunkWorkerOutcome.SCALED_DOWN
                    }
                }
                throw e
            } catch (e: NonRetryableDownloadException) {
                AppLog.d(
                    DEBUG_TAG,
                    "Task #$taskId Worker #$workerIndex Chunk #${chunkState.chunkIndex} non-retryable error: ${e.message}"
                )
                throw e
            } catch (e: IOException) {
                StorageSpaceGuard.rethrowIfNoSpace(context, e)
                attempt++
                val isConnLimit = isConnectionLimitError(e)
                AppLog.d(
                    DEBUG_TAG,
                    "Task #$taskId Worker #$workerIndex Chunk #${chunkState.chunkIndex} IOException " +
                        "(attempt $attempt/$maxRetries, connLimit=$isConnLimit): ${e.javaClass.simpleName}: ${e.message}"
                )

                if (isConnLimit) {
                    onConnectionLimitHit(e)

                    val shouldTryScaleDown = (workerIndex > 0 && !receivedBytesInChunk.get()) ||
                        attempt > SCALE_DOWN_SHORT_RETRIES
                    if (shouldTryScaleDown && tryScaleDown(chunkState, e)) {
                        return ChunkWorkerOutcome.SCALED_DOWN
                    }
                }

                if (attempt > maxRetries) {
                    throw IOException(
                        localizedString(
                            R.string.error_chunk_retries_exhausted,
                            chunkState.chunkIndex + 1,
                            maxRetries,
                            e.message ?: localizedString(R.string.error_download_generic)
                        ),
                        e
                    )
                }

                val lastWorker = isLastWorker()
                val serverRetryAfterMs = (e as? ConnectionLimitException)?.retryAfterMs
                    ?.coerceIn(MIN_RETRY_AFTER_MS, MAX_RETRY_AFTER_MS)
                val backoffMs = if (serverRetryAfterMs != null) {
                    if (isConnLimit) {
                        sessionClient.connectionPool.evictAll()
                    }
                    serverRetryAfterMs
                } else if (lastWorker) {
                    sessionClient.connectionPool.evictAll()
                    val delayIndex = (attempt - 1).coerceIn(0, LAST_WORKER_RETRY_DELAYS_MS.lastIndex)
                    LAST_WORKER_RETRY_DELAYS_MS[delayIndex]
                } else {
                    if (isConnLimit) {
                        sessionClient.connectionPool.evictAll()
                    }
                    RETRY_BASE_DELAY_MS * (1L shl (attempt - 1).coerceAtMost(4))
                }
                delay(backoffMs)
            }
        }
    }

    private suspend fun downloadChunkOnce(
        sessionClient: OkHttpClient,
        taskId: Long,
        workerIndex: Int,
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        writer: DirectPositionalWriter,
        workerBuffer: WorkerWriteBuffer,
        chunkState: TrackedChunkState,
        stateLock: Mutex,
        supportsRange: Boolean,
        expectedTotalBytes: Long,
        ifRangeValidator: String?,
        isRetry: Boolean,
        attempt: Int,
        totalDownloadedAtomic: AtomicLong,
        activeThreadsAtomic: AtomicInteger,
        onFirstByte: () -> Unit
    ) {
        val initialExpectedLength = chunkState.currentTotalBytes()
        var chunkDownloaded = chunkState.downloadedBytes.get()
        if (initialExpectedLength > 0L && chunkDownloaded >= initialExpectedLength) {
            stateLock.withLock {
                val lockedExpected = chunkState.currentTotalBytes()
                val lockedEnd = chunkState.dynamicEndByte.get()
                if (lockedExpected > 0L && chunkDownloaded >= lockedExpected) {
                    chunkState.downloadedBytes.set(lockedExpected)
                    chunkState.isCompleted.set(true)
                    repository.updateChunkBounds(
                        chunkId = chunkState.chunkId,
                        endByte = lockedEnd,
                        downloadedBytes = lockedExpected,
                        isCompleted = true
                    )
                    onFirstByte()
                    return
                }
            }
        }

        val requestedEndByte = chunkState.dynamicEndByte.get()
        val startPosition = chunkState.startByte + chunkDownloaded

        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .applySessionHeaders(
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeaders = customHeaders
            )

        if (isRetry) {
            requestBuilder.header("Connection", "close")
        }

        val requestingRange = supportsRange && requestedEndByte >= 0L
        val rangeHeader = if (requestingRange) "bytes=$startPosition-$requestedEndByte" else null
        val sentIfRange = requestingRange && !ifRangeValidator.isNullOrBlank()
        if (rangeHeader != null) {
            requestBuilder.header("Range", rangeHeader)
            if (sentIfRange) {
                requestBuilder.header("If-Range", ifRangeValidator!!)
            }
        }

        AppLog.d(
            DEBUG_TAG,
            "Task #$taskId Worker #$workerIndex Chunk #${chunkState.chunkIndex} request (attempt=$attempt, isRetry=$isRetry): " +
                "Range=${rangeHeader ?: "NONE"}, downloaded=$chunkDownloaded/$initialExpectedLength"
        )

        val call = sessionClient.newCall(requestBuilder.build())
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { call.cancel() }

        var lastFlushedBytes = chunkDownloaded
        var lastFlushTime = SystemClock.elapsedRealtime()
        var lastDiskSyncBytes = chunkDownloaded
        var lastDiskSyncTime = lastFlushTime
        var completed = false
        var markedActive = false
        var buffered = 0
        var writeFailed = false
        val readArray = workerBuffer.readArray
        val directBuffer = workerBuffer.directBuffer

        fun flushPendingBufferSync(): Boolean {
            if (buffered <= 0 || writeFailed || !writer.isOpen) return false
            val writeExpectedLength = chunkState.currentTotalBytes()
            val bytesToWrite = if (writeExpectedLength > 0L) {
                val remaining = writeExpectedLength - chunkDownloaded
                if (remaining <= 0L) {
                    buffered = 0
                    return true
                }
                minOf(buffered.toLong(), remaining).toInt()
            } else {
                buffered
            }

            val writeOffset = chunkState.startByte + chunkDownloaded
            directBuffer.clear()
            directBuffer.put(readArray, 0, bytesToWrite)
            directBuffer.flip()

            try {
                writer.writeAt(directBuffer, writeOffset)
            } catch (e: IOException) {
                writeFailed = true
                StorageSpaceGuard.rethrowIfNoSpace(context, e)
                throw e
            }

            buffered = 0
            chunkDownloaded += bytesToWrite
            chunkState.downloadedBytes.set(chunkDownloaded)
            totalDownloadedAtomic.addAndGet(bytesToWrite.toLong())

            val postExpectedLength = chunkState.currentTotalBytes()
            return postExpectedLength > 0L && chunkDownloaded >= postExpectedLength
        }

        try {
            call.execute().use { response ->
                validateChunkResponse(
                    response = response,
                    requestingRange = requestingRange,
                    chunkIndex = chunkState.chunkIndex,
                    expectedStartByte = startPosition,
                    expectedTotalBytes = expectedTotalBytes,
                    sentIfRange = sentIfRange,
                    fallbackNon206ToSingleStream = isTikTokCdnHost(url)
                )

                // If single-thread chunk received 200 OK (including non-Range retries), restart cleanly from offset 0
                var shouldTruncateFile = false
                if (response.code == 200 &&
                    chunkState.chunkIndex == 0 &&
                    chunkState.startByte == 0L &&
                    chunkDownloaded > 0L
                ) {
                    val rollback = chunkDownloaded
                    chunkDownloaded = 0L
                    totalDownloadedAtomic.addAndGet(-rollback)
                    chunkState.downloadedBytes.set(0L)
                    lastFlushedBytes = 0L
                    lastDiskSyncBytes = 0L
                    shouldTruncateFile = chunkState.currentTotalBytes() <= 0L
                }

                val body = response.body
                    ?: throw IOException(
                        localizedString(R.string.error_chunk_empty_body, chunkState.chunkIndex + 1)
                    )

                activeThreadsAtomic.incrementAndGet()
                chunkState.isActive.set(true)
                markedActive = true

                var shortenedAndReachedTarget = false

                if (shouldTruncateFile) {
                    writer.truncate(0L)
                }

                body.byteStream().use { inputStream ->
                    var firstBytesLogged = false
                    var lastBufferWriteNano = System.nanoTime()

                    suspend fun flushBufferedAndPersist(): Boolean {
                        val reachedEnd = flushPendingBufferSync()
                        lastBufferWriteNano = System.nanoTime()
                        val now = SystemClock.elapsedRealtime()
                        val unsavedDelta = chunkDownloaded - lastFlushedBytes
                        if (now - lastFlushTime >= PROGRESS_FLUSH_INTERVAL_MS ||
                            unsavedDelta >= PROGRESS_FLUSH_BYTE_THRESHOLD
                        ) {
                            // Periodically fdatasync staging file before persisting chunk progress to Room
                            // so abrupt power loss cannot leave SQLite ahead of durable filesystem blocks.
                            val unsyncedDiskDelta = chunkDownloaded - lastDiskSyncBytes
                            if (now - lastDiskSyncTime >= DISK_SYNC_INTERVAL_MS ||
                                unsyncedDiskDelta >= DISK_SYNC_BYTE_THRESHOLD
                            ) {
                                writer.syncData()
                                lastDiskSyncTime = now
                                lastDiskSyncBytes = chunkDownloaded
                            }
                            repository.updateChunkProgress(
                                chunkId = chunkState.chunkId,
                                downloadedBytes = chunkDownloaded,
                                isCompleted = false
                            )
                            lastFlushedBytes = chunkDownloaded
                            lastFlushTime = now
                        }
                        return reachedEnd
                    }

                    while (true) {
                        currentCoroutineContext().ensureActive()

                        // Re-check dynamic upper bound in case another worker stole the tail
                        val currentExpectedLength = chunkState.currentTotalBytes()
                        if (currentExpectedLength > 0L && chunkDownloaded + buffered >= currentExpectedLength) {
                            flushBufferedAndPersist()
                            shortenedAndReachedTarget = chunkState.dynamicEndByte.get() < requestedEndByte
                            break
                        }

                        val maxRead = if (currentExpectedLength > 0L) {
                            val remainingBeforeRead = currentExpectedLength - (chunkDownloaded + buffered)
                            minOf((readArray.size - buffered).toLong(), remainingBeforeRead).toInt()
                        } else {
                            readArray.size - buffered
                        }

                        val bytesRead = inputStream.read(readArray, buffered, maxRead)
                        if (bytesRead == -1) {
                            if (flushBufferedAndPersist()) {
                                shortenedAndReachedTarget = chunkState.dynamicEndByte.get() < requestedEndByte
                            }
                            break
                        }
                        if (bytesRead == 0) continue

                        if (!firstBytesLogged) {
                            firstBytesLogged = true
                            onFirstByte()
                        }

                        bandwidthLimiter.acquire(bytesRead)
                        currentCoroutineContext().ensureActive()

                        buffered += bytesRead

                        val postReadExpectedLength = chunkState.currentTotalBytes()
                        val reachedTarget = postReadExpectedLength > 0L &&
                            (chunkDownloaded + buffered) >= postReadExpectedLength
                        val bufferFull = buffered >= readArray.size
                        val flushWindowElapsed =
                            (System.nanoTime() - lastBufferWriteNano) >= WRITE_COALESCE_MAX_WAIT_NS

                        if (bufferFull || reachedTarget || flushWindowElapsed) {
                            val reachedEnd = flushBufferedAndPersist()
                            if (reachedEnd) {
                                shortenedAndReachedTarget = chunkState.dynamicEndByte.get() < requestedEndByte
                                break
                            }
                        }
                    }

                    if (shortenedAndReachedTarget) {
                        // Abort the remaining stolen tail on the socket so OkHttp doesn't drain it
                        call.cancel()
                    }
                }

                val finalExpectedLength = chunkState.currentTotalBytes()
                if (finalExpectedLength > 0L && chunkDownloaded < finalExpectedLength) {
                    throw IOException(
                        localizedString(
                            R.string.error_chunk_connection_closed,
                            chunkState.chunkIndex + 1,
                            chunkDownloaded,
                            finalExpectedLength
                        )
                    )
                }

                completed = true
                AppLog.d(
                    DEBUG_TAG,
                    "Task #$taskId Worker #$workerIndex Chunk #${chunkState.chunkIndex} completed " +
                        "($chunkDownloaded B, end=${chunkState.dynamicEndByte.get()})"
                )
            }
        } catch (e: IOException) {
            StorageSpaceGuard.rethrowIfNoSpace(context, e)
            // If we explicitly cancelled the call after completing a stolen/shortened range, swallow close IOException
            val finalExpectedLength = chunkState.currentTotalBytes()
            if (completed || (finalExpectedLength > 0L && chunkDownloaded >= finalExpectedLength)) {
                completed = true
            } else {
                throw e
            }
        } finally {
            cancelHandle.dispose()
            if (markedActive) {
                chunkState.isActive.set(false)
                activeThreadsAtomic.decrementAndGet()
            }
            withContext(NonCancellable) {
                // Flush any remaining buffered network bytes on pause/cancellation so zero progress is lost
                if (buffered > 0 && !writeFailed && writer.isOpen) {
                    runCatching { flushPendingBufferSync() }
                }
                // Serialize completion & bounds persistence with tryStealChunkLocked so a donor's isCompleted=true is never overwritten
                stateLock.withLock {
                    val lockedEnd = chunkState.dynamicEndByte.get()
                    val lockedExpected = chunkState.currentTotalBytes()
                    val finalCompleted = completed || (lockedExpected > 0L && chunkDownloaded >= lockedExpected)
                    if (finalCompleted) {
                        val finalBytes = if (lockedExpected > 0L) lockedExpected else chunkDownloaded
                        chunkState.downloadedBytes.set(finalBytes)
                        chunkState.isCompleted.set(true)
                        repository.updateChunkBounds(
                            chunkId = chunkState.chunkId,
                            endByte = lockedEnd,
                            downloadedBytes = finalBytes,
                            isCompleted = true
                        )
                    } else if (chunkDownloaded != lastFlushedBytes) {
                        repository.updateChunkBounds(
                            chunkId = chunkState.chunkId,
                            endByte = lockedEnd,
                            downloadedBytes = chunkDownloaded,
                            isCompleted = false
                        )
                    }
                }
            }
        }
    }

    private fun validateChunkResponse(
        response: Response,
        requestingRange: Boolean,
        chunkIndex: Int,
        expectedStartByte: Long = 0L,
        expectedTotalBytes: Long = -1L,
        sentIfRange: Boolean = false,
        fallbackNon206ToSingleStream: Boolean = false
    ) {
        val code = response.code
        when {
            code == 206 -> {
                if (requestingRange) {
                    val contentRange = response.header("Content-Range")
                    if (!contentRange.isNullOrBlank()) {
                        val bounds = parseContentRangeBounds(contentRange)
                        if (bounds == null || bounds.start != expectedStartByte) {
                            throw NonRetryableDownloadException(
                                localizedString(R.string.error_invalid_byte_range)
                            )
                        }
                        if (expectedTotalBytes > 0L && bounds.total > 0L && bounds.total != expectedTotalBytes) {
                            throw RemoteFileChangedException(
                                "Remote file size changed (${bounds.total} != $expectedTotalBytes)"
                            )
                        }
                    }
                }
                return
            }
            code == 200 -> {
                if (requestingRange && sentIfRange && (chunkIndex > 0 || expectedStartByte > 0L)) {
                    throw RemoteFileChangedException(
                        "Remote file modified while resuming (If-Range returned HTTP 200)"
                    )
                }
                if (requestingRange && fallbackNon206ToSingleStream) {
                    throw RangeAccessDeniedException(
                        "Server returned non-206 HTTP 200 for range request; falling back to single-stream GET"
                    )
                }
                if (requestingRange && chunkIndex > 0) {
                    throw NonRetryableDownloadException(
                        localizedString(R.string.error_chunk_unexpected_http_200)
                    )
                }
                return
            }
            code == 403 && requestingRange -> {
                throw RangeAccessDeniedException(
                    localizedString(R.string.error_link_expired_reauth, code)
                )
            }
            code == 401 || code == 403 || code == 404 || code == 410 -> {
                throw NonRetryableDownloadException(
                    message = localizedString(R.string.error_link_expired_reauth, code),
                    httpStatusCode = code
                )
            }
            code == 416 -> {
                throw NonRetryableDownloadException(
                    localizedString(R.string.error_invalid_byte_range)
                )
            }
            code == 429 || code == 503 -> {
                throw ConnectionLimitException(
                    message = localizedString(R.string.error_chunk_connection_limit, code, chunkIndex + 1),
                    retryAfterMs = HlsDownloadEngine.parseRetryAfterMs(response.header("Retry-After"))
                )
            }
            else -> {
                throw IOException(
                    localizedString(R.string.error_chunk_http, code, chunkIndex + 1)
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

    private fun parseTotalFromContentRange(contentRange: String?): Long {
        if (contentRange.isNullOrBlank()) return -1L
        val totalPart = contentRange.substringAfter('/', "").trim()
        if (totalPart.isEmpty() || totalPart == "*") return -1L
        return totalPart.toLongOrNull() ?: -1L
    }

    private fun parseFileNameFromContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null

        val utf8Match = Regex("filename\\*\\s*=\\s*UTF-8'[^']*'([^;\\r\\n]+)", RegexOption.IGNORE_CASE)
            .find(header)
        if (utf8Match != null) {
            val encoded = utf8Match.groupValues[1].trim().trim('"')
            return runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
        }

        val plainMatch = Regex("filename\\s*=\\s*\"?([^\";\\r\\n]+)\"?", RegexOption.IGNORE_CASE)
            .find(header)
        return plainMatch?.groupValues?.get(1)?.trim()
    }

    /**
     * Applies the session headers captured by the extractor (`Cookie`, `Referer`, `User-Agent`)
     * to every probe, redirect-follow and chunk request. One helper is used for all three so the
     * session is identical end to end: dropping it on a single hop is exactly what makes a
     * TikTok CDN answer HTTP 403 for `v16-webapp-prime.tiktok.com`.
     *
     * `User-Agent` is resolved from three sources, in order of trust:
     * 1. the dedicated `userAgent` column,
     * 2. a `User-Agent` entry inside `customHeaders` (legacy rows written before that column
     *    existed - the value yt-dlp actually sent),
     * 3. the generic browser UA as a last resort.
     */
    /**
     * Resolves the `User-Agent` that must be used for every request of a task, in order of
     * trust: the dedicated `userAgent` column, then a `User-Agent` entry inside [customHeaders]
     * (legacy rows written before that column existed - the value yt-dlp actually sent), then
     * the generic browser UA as a last resort.
     *
     * Falling back to the generic UA is what makes a TikTok CDN answer HTTP 403 for
     * `v16-webapp-prime.tiktok.com`: the signed URL is bound to the UA of the session that
     * produced it.
     */
    internal fun resolveSessionUserAgent(
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): String? {
        return sanitizeHeaderValue(userAgent)
            ?: customHeaders.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.let { sanitizeHeaderValue(it.value) }
    }

    private fun Request.Builder.applySessionHeaders(
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Request.Builder {
        val sanitizedUserAgent = resolveSessionUserAgent(userAgent, customHeaders)
            ?: BrowserUserAgentProvider.getMobileUserAgent(context)
        header("User-Agent", sanitizedUserAgent)
        sanitizeHeaderValue(cookie)?.let { header("Cookie", it) }
        sanitizeHeaderValue(referer)?.let { header("Referer", it) }
        CustomHeadersParser.applyToRequestBuilder(this, customHeaders, skipProtectedHeaders = true)
        return this
    }

    /**
     * Builds the user-facing rejection message for an HTTP 401/403/404/410 response.
     *
     * When the response carries a CDN edge denial signature (Akamai `TCP_DENIED`,
     * `cdn-cache=hit;type=static`, Cloudflare `cf-ray`, ...), that signature is appended to the
     * message so [com.sdm.speeddownloadmanager.ui.DownloadErrorFormatter] can surface the
     * accurate "CDN blocked this network" guidance instead of advising a useless link refresh.
     */
    /**
     * Collects the CDN edge-denial header signature of a rejected response
     * (Akamai `TCP_DENIED` / `x-tt-trace-tag`, Cloudflare `cf-ray`, ...).
     *
     * Only header *names and short values* are recorded - the response body is never read,
     * since it can echo the signed URL.
     */
    private fun edgeDiagnosticSignature(response: Response): String =
        response.headers
            .filter {
                it.first.equals("server", true) ||
                    it.first.equals("x-cache", true) ||
                    it.first.equals("x-tt-trace-tag", true) ||
                    it.first.equals("x-akamai-request-id", true) ||
                    it.first.equals("cf-mitigated", true) ||
                    it.first.equals("cf-ray", true)
            }
            .joinToString("; ") { "${it.first}=${it.second}" }

    private fun buildHttpRejectionMessage(code: Int, edgeSignature: String): String {
        val base = localizedString(R.string.error_server_rejected_link, code)
        if (edgeSignature.isBlank()) return base
        val lower = edgeSignature.lowercase()
        // Bare `cf-ray` is present on virtually every Cloudflare response (including normal 401/403
        // expired signed URLs and 404s); only treat `cf-mitigated` (challenge/block) as a CDN block.
        val isEdgeDenial = lower.contains("tcp_denied") ||
            lower.contains("akamaighost") ||
            lower.contains("akamai-request-id") ||
            lower.contains("cdn-cache=hit") ||
            lower.contains("cf-mitigated")
        return if (isEdgeDenial) "$base [$edgeSignature]" else base
    }

    private data class PreparedDownload(
        val tempFile: File,
        val chunks: List<DownloadChunkEntity>,
        val totalBytes: Long,
        val supportsRange: Boolean,
        val fileName: String,
        val mimeType: String,
        val targetThreads: Int,
        val isResuming: Boolean,
        val etag: String? = null,
        val lastModified: String? = null
    )

    companion object {
        const val MIN_MULTITHREAD_BYTES = 1_048_576L // 1 MB
        val USER_AGENT: String
            get() = BrowserUserAgentProvider.getMobileUserAgent()

        /**
         * Selects a valid RFC 9110 §13.1.5 `If-Range` validator: prefers a strong `ETag`
         * (excluding weak `W/` tags) and falls back to `Last-Modified`.
         */
        internal fun resolveIfRangeValidator(etag: String?, lastModified: String?): String? {
            val cleanEtag = sanitizeHeaderValue(etag)
            if (cleanEtag != null &&
                !cleanEtag.startsWith("W/", ignoreCase = true) &&
                cleanEtag.startsWith('"') &&
                cleanEtag.endsWith('"') &&
                cleanEtag.length >= 2
            ) {
                return cleanEtag
            }
            return sanitizeHeaderValue(lastModified)
        }

        /**
         * Parses `Content-Range: bytes <start>-<end>/<total|*>` into exact numeric bounds.
         * Returns `null` if the header does not contain a valid byte range.
         */
        internal fun parseContentRangeBounds(contentRange: String?): ContentRangeBounds? {
            if (contentRange.isNullOrBlank()) return null
            val trimmed = contentRange.trim()
            if (!trimmed.startsWith("bytes ", ignoreCase = true)) return null
            val afterUnit = trimmed.substring(6).trim()
            val slashIdx = afterUnit.indexOf('/')
            if (slashIdx <= 0) return null
            val rangePart = afterUnit.substring(0, slashIdx).trim()
            val totalPart = afterUnit.substring(slashIdx + 1).trim()
            val dashIdx = rangePart.indexOf('-')
            if (dashIdx <= 0) return null
            val start = rangePart.substring(0, dashIdx).trim().toLongOrNull() ?: return null
            val end = rangePart.substring(dashIdx + 1).trim().toLongOrNull() ?: return null
            if (start < 0L || end < start) return null
            val total = if (totalPart == "*") {
                -1L
            } else {
                totalPart.toLongOrNull()?.takeIf { it > end } ?: return null
            }
            return ContentRangeBounds(start = start, end = end, total = total)
        }

        fun sanitizeHeaderValue(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val cleaned = buildString(raw.length) {
                for (ch in raw.trim()) {
                    if (ch == '\t' || ch in '\u0020'..'\u007E') {
                        append(ch)
                    }
                }
            }.trim()
            return cleaned.takeIf { it.isNotEmpty() }
        }

        internal fun isUnexpectedHtmlResponse(
            url: String,
            fileName: String?,
            mimeType: String?
        ): Boolean {
            val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (normalizedMime != "text/html" && normalizedMime != "application/xhtml+xml") {
                return false
            }
            val candidateName = fileName?.trim().takeUnless { it.isNullOrEmpty() }
                ?: url.substringBefore('?').substringBefore('#').substringAfterLast('/')
            val extension = candidateName.substringAfterLast('.', missingDelimiterValue = "")
                .lowercase()
            return extension in NON_HTML_TARGET_EXTENSIONS
        }

        private val NON_HTML_TARGET_EXTENSIONS = setOf(
            "zip", "rar", "7z", "tar", "gz", "bz2", "xz",
            "mp4", "mkv", "webm", "avi", "mov", "m4v", "ts",
            "mp3", "m4a", "flac", "wav", "ogg", "opus", "aac",
            "apk", "aab", "apks", "xapk", "exe", "msi", "dmg", "deb", "rpm", "iso", "img", "bin",
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub",
            "srt", "vtt", "ass",
            "jpg", "jpeg", "png", "webp", "gif", "bmp"
        )
        internal fun isTikTokCdnHost(url: String): Boolean =
            TikTokMediaCandidate.isTikTokHost(url)

        internal fun isTikTokSourceOrUrl(url: String, sourcePageUrl: String?): Boolean =
            (!sourcePageUrl.isNullOrBlank() && YtDlpExtractor.isTikTokHost(sourcePageUrl)) ||
                TikTokMediaCandidate.isTikTokHost(url)

        private const val DEBUG_TAG = "SDM_DEBUG"
        private const val PROGRESS_FLUSH_INTERVAL_MS = 500L
        private const val PROGRESS_FLUSH_BYTE_THRESHOLD = 256L * 1024L // 256 KB
        private const val DISK_SYNC_INTERVAL_MS = 2_000L
        private const val DISK_SYNC_BYTE_THRESHOLD = 4L * 1024L * 1024L // 4 MB
        private const val WRITE_COALESCE_MAX_WAIT_NS = 100L * 1_000_000L // 100 ms
        private const val RAMP_UP_INTERVAL_MS = 600L
        private const val SCALE_DOWN_SHORT_RETRIES = 1
        private const val RETRY_BASE_DELAY_MS = 1000L
        private const val MIN_RETRY_AFTER_MS = 1_000L
        private const val MAX_RETRY_AFTER_MS = 30_000L
        private const val WORK_STEAL_MIN_REMAINING_BYTES = 2L * 1024L * 1024L // 2 MB
        private const val MAX_TOTAL_CHUNKS = 64
        private val LAST_WORKER_RETRY_DELAYS_MS = longArrayOf(3_000L, 6_000L, 12_000L)
    }
}
