package com.sdm.speeddownloadmanager.engine.muxer

import android.content.Context
import android.os.SystemClock
import androidx.annotation.StringRes
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.DirectPositionalWriter
import com.sdm.speeddownloadmanager.engine.DynamicOkHttpClientProvider
import com.sdm.speeddownloadmanager.engine.ExportedFileInfo
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.StorageSpaceGuard
import com.sdm.speeddownloadmanager.engine.extractor.TikTokMediaCandidate
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private class RangeRequestForbiddenException(message: String) : IOException(message)

/**
 * Specification for a single adaptive media stream (video or audio) to download
 * prior to local remuxing.
 */
data class StreamSourceSpec(
    val url: String,
    val mimeType: String? = null,
    val expectedBytes: Long = -1L,
    val cookie: String? = null,
    val referer: String? = null,
    val userAgent: String? = null,
    val customHeaders: Map<String, String> = emptyMap(),
    val sourcePageUrl: String? = null
)

/**
 * Request describing a paired adaptive video + audio download (e.g., extracted by
 * an upcoming media extractor / `yt-dlp` integration) to be downloaded in parallel,
 * remuxed with [NativeMp4Muxer], and exported via [FileExporter].
 */
data class PairedStreamRequest(
    val videoSpec: StreamSourceSpec,
    val audioSpec: StreamSourceSpec,
    val outputBaseFileName: String,
    val targetSubdir: String? = null,
    val threadCount: Int = 4,
    val sourcePageUrl: String? = null,
    val groupTitle: String? = null
)

enum class PairedStreamStage {
    DOWNLOADING,
    MERGING,
    EXPORTING,
    COMPLETED
}

data class PairedStreamProgress(
    val stage: PairedStreamStage,
    val statusLabel: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val downloadProgress: Float,
    val muxProgress: Float,
    val overallProgress: Float,
    val speedBytesPerSec: Long
)

data class PairedStreamResult(
    val exportedFile: ExportedFileInfo,
    val container: MuxContainer,
    val videoBytes: Long,
    val audioBytes: Long,
    val outputBytes: Long
)

/**
 * Pluggable stream downloader contract allowing [PairedStreamDownloadCoordinator]
 * to default to SDM's multi-thread [DirectPositionalWriter] HTTP engine while remaining
 * cleanly testable with custom fakes.
 */
fun interface PairedStreamDownloader {
    suspend fun downloadStream(
        spec: StreamSourceSpec,
        destinationFile: File,
        threadCount: Int,
        onTotalBytesKnown: (Long) -> Unit,
        onBytesDownloaded: (Long) -> Unit
    ): Long
}

/**
 * Coordinates downloading a paired adaptive `(videoSpec, audioSpec)` stream set into
 * scoped temporary files without altering the Room database schema, remuxing them
 * natively via [NativeMp4Muxer], exporting the final media file via [FileExporter],
 * and reliably cleaning up all temporary part files on success, failure, or cancellation.
 */
class PairedStreamDownloadCoordinator(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val fileExporter: FileExporter,
    private val settingsRepository: SettingsRepository? = null,
    private val bandwidthLimiter: BandwidthLimiter? = null,
    private val clientProvider: (() -> OkHttpClient)? = null,
    private val streamDownloader: PairedStreamDownloader? = null,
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

    private val fallbackClientProvider: DynamicOkHttpClientProvider? by lazy {
        settingsRepository?.let { DynamicOkHttpClientProvider(okHttpClient, it) }
    }

    private fun resolveSessionClient(): OkHttpClient {
        return clientProvider?.invoke()
            ?: fallbackClientProvider?.resolveClient()
            ?: okHttpClient
    }

    /**
     * Downloads [PairedStreamRequest.videoSpec] and [PairedStreamRequest.audioSpec]
     * in parallel into an isolated temp directory, remuxes them using [NativeMp4Muxer],
     * exports the final file via [FileExporter], and deletes all temporary files in `finally`.
     */
    suspend fun downloadAndMux(
        request: PairedStreamRequest,
        onProgress: (PairedStreamProgress) -> Unit = {}
    ): Result<PairedStreamResult> = withContext(Dispatchers.IO) {
        val sessionDir = createScopedSessionDir()
        val videoTempFile = File(sessionDir, "video.part")
        val audioTempFile = File(sessionDir, "audio.part")

        val videoDownloaded = AtomicLong(0L)
        val audioDownloaded = AtomicLong(0L)
        val videoTotal = AtomicLong(request.videoSpec.expectedBytes.coerceAtLeast(0L))
        val audioTotal = AtomicLong(request.audioSpec.expectedBytes.coerceAtLeast(0L))
        // Sticky aggregate total: once either stream reports a real size we never fall back to
        // "unknown" (-1), so the UI progress bar stays determinate across video/audio/mux phases.
        val stickyTotalBytes = AtomicLong(0L)
        val publishTotal: (Long) -> Long = { rawTotal ->
            val resolved = if (rawTotal > 0L) {
                stickyTotalBytes.accumulateAndGet(rawTotal, ::maxOf)
            } else {
                stickyTotalBytes.get()
            }
            if (resolved > 0L) resolved else -1L
        }

        val totalThreads = request.threadCount.coerceIn(1, AppSettings.MAX_THREADS)
        val audioThreads = if (totalThreads >= 4) 2 else 1
        val videoThreads = (totalThreads - audioThreads).coerceAtLeast(1)

        val activeDownloader = streamDownloader ?: PairedStreamDownloader { spec, dest, threads, onTotal, onDelta ->
            downloadViaDirectPositionalHttp(
                sessionClient = resolveSessionClient(),
                spec = spec,
                destinationFile = dest,
                targetThreads = threads,
                onTotalBytesKnown = onTotal,
                onBytesDownloaded = onDelta
            )
        }

        try {
            currentCoroutineContext().ensureActive()

            val downloadingLabel = localizedString(R.string.paired_stream_downloading)
            val mergingLabel = localizedString(R.string.paired_stream_merging)
            val exportingLabel = localizedString(R.string.paired_stream_exporting)

            onProgress(
                PairedStreamProgress(
                    stage = PairedStreamStage.DOWNLOADING,
                    statusLabel = downloadingLabel,
                    downloadedBytes = 0L,
                    totalBytes = publishTotal(videoTotal.get() + audioTotal.get()),
                    downloadProgress = 0f,
                    muxProgress = 0f,
                    overallProgress = 0f,
                    speedBytesPerSec = 0L
                )
            )

            // 1. Download video and audio streams in parallel
            val (videoBytes, audioBytes) = coroutineScope {
                val tickerJob = launch {
                    var lastTimeMs = SystemClock.elapsedRealtime()
                    var lastBytes = 0L
                    while (isActive) {
                        delay(PROGRESS_INTERVAL_MS)
                        val nowMs = SystemClock.elapsedRealtime()
                        val dl = videoDownloaded.get() + audioDownloaded.get()
                        val tot = publishTotal(videoTotal.get() + audioTotal.get())
                        val elapsedMs = (nowMs - lastTimeMs).coerceAtLeast(1L)
                        val deltaBytes = (dl - lastBytes).coerceAtLeast(0L)
                        val speedBps = (deltaBytes * 1000L) / elapsedMs
                        lastTimeMs = nowMs
                        lastBytes = dl

                        val dlFraction = if (tot > 0L) {
                            (dl.toDouble() / tot.toDouble()).toFloat().coerceIn(0f, 1f)
                        } else {
                            0f
                        }

                        onProgress(
                            PairedStreamProgress(
                                stage = PairedStreamStage.DOWNLOADING,
                                statusLabel = downloadingLabel,
                                downloadedBytes = dl,
                                totalBytes = tot,
                                downloadProgress = dlFraction,
                                muxProgress = 0f,
                                overallProgress = dlFraction * DOWNLOAD_WEIGHT,
                                speedBytesPerSec = speedBps
                            )
                        )
                    }
                }

                try {
                    val videoDeferred = async(Dispatchers.IO) {
                        activeDownloader.downloadStream(
                            spec = request.videoSpec,
                            destinationFile = videoTempFile,
                            threadCount = videoThreads,
                            onTotalBytesKnown = { total ->
                                if (total > 0L) videoTotal.set(total)
                            },
                            onBytesDownloaded = { delta ->
                                if (delta > 0L) videoDownloaded.addAndGet(delta)
                            }
                        )
                    }
                    val audioDeferred = async(Dispatchers.IO) {
                        activeDownloader.downloadStream(
                            spec = request.audioSpec,
                            destinationFile = audioTempFile,
                            threadCount = audioThreads,
                            onTotalBytesKnown = { total ->
                                if (total > 0L) audioTotal.set(total)
                            },
                            onBytesDownloaded = { delta ->
                                if (delta > 0L) audioDownloaded.addAndGet(delta)
                            }
                        )
                    }

                    videoDeferred.await() to audioDeferred.await()
                } finally {
                    tickerJob.cancel()
                }
            }

            currentCoroutineContext().ensureActive()

            val combinedBytes = videoBytes + audioBytes
            val finalCombinedTotal = publishTotal(combinedBytes).let { if (it > 0L) it else combinedBytes }
            onProgress(
                PairedStreamProgress(
                    stage = PairedStreamStage.MERGING,
                    statusLabel = mergingLabel,
                    downloadedBytes = combinedBytes,
                    totalBytes = finalCombinedTotal,
                    downloadProgress = 1f,
                    muxProgress = 0f,
                    overallProgress = DOWNLOAD_WEIGHT,
                    speedBytesPerSec = 0L
                )
            )

            // 2. Resolve output container (.mp4 or .webm) and remux natively
            val resolvedContainer = containerInspector(videoTempFile, audioTempFile) ?: MuxContainer.MP4
            val muxedTempFile = File(sessionDir, "muxed.${resolvedContainer.fileExtension}")

            val muxResult = muxer(videoTempFile, audioTempFile, muxedTempFile) { muxFrac ->
                val clamped = muxFrac.coerceIn(0f, 1f)
                onProgress(
                    PairedStreamProgress(
                        stage = PairedStreamStage.MERGING,
                        statusLabel = mergingLabel,
                        downloadedBytes = combinedBytes,
                        totalBytes = finalCombinedTotal,
                        downloadProgress = 1f,
                        muxProgress = clamped,
                        overallProgress = DOWNLOAD_WEIGHT + (clamped * MUX_WEIGHT),
                        speedBytesPerSec = 0L
                    )
                )
            }

            val finalMuxedFile = muxResult.getOrElse { error ->
                return@withContext Result.failure(error)
            }
            val outputBytes = finalMuxedFile.length()

            // Remove raw part files early to minimize peak storage before MediaStore/SAF export
            runCatching { if (videoTempFile.exists()) videoTempFile.delete() }
            runCatching { if (audioTempFile.exists()) audioTempFile.delete() }

            currentCoroutineContext().ensureActive()

            // 3. Export finished file via FileExporter
            onProgress(
                PairedStreamProgress(
                    stage = PairedStreamStage.EXPORTING,
                    statusLabel = exportingLabel,
                    downloadedBytes = combinedBytes,
                    totalBytes = finalCombinedTotal,
                    downloadProgress = 1f,
                    muxProgress = 1f,
                    overallProgress = DOWNLOAD_WEIGHT + MUX_WEIGHT,
                    speedBytesPerSec = 0L
                )
            )

            val finalFileName = resolveOutputFileName(
                baseName = request.outputBaseFileName,
                extension = resolvedContainer.fileExtension
            )
            val exportedInfo = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = finalMuxedFile,
                fileName = finalFileName,
                mimeType = resolvedContainer.mimeType,
                targetSubdir = request.targetSubdir,
                groupTitle = request.groupTitle
            )

            onProgress(
                PairedStreamProgress(
                    stage = PairedStreamStage.COMPLETED,
                    statusLabel = localizedString(R.string.status_completed),
                    downloadedBytes = combinedBytes,
                    totalBytes = finalCombinedTotal,
                    downloadProgress = 1f,
                    muxProgress = 1f,
                    overallProgress = 1f,
                    speedBytesPerSec = 0L
                )
            )

            AppLog.d(
                TAG,
                "Paired stream completed: video=${videoBytes}B audio=${audioBytes}B " +
                    "out=${outputBytes}B container=$resolvedContainer exported=${exportedInfo.actualFileName}"
            )

            Result.success(
                PairedStreamResult(
                    exportedFile = exportedInfo,
                    container = resolvedContainer,
                    videoBytes = videoBytes,
                    audioBytes = audioBytes,
                    outputBytes = outputBytes
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            AppLog.w(TAG, "Paired stream failed: ${e.javaClass.simpleName}: ${e.message}", e)
            Result.failure(e)
        } finally {
            withContext(NonCancellable) {
                runCatching { sessionDir.deleteRecursively() }
            }
        }
    }

    /**
     * Downloads a single HTTP stream directly into [destinationFile] using SDM's
     * lock-free [DirectPositionalWriter] and multi-thread HTTP Range requests when
     * the server supports byte ranges and content length is >= [MultiThreadDownloadEngine.MIN_MULTITHREAD_BYTES].
     */
    private suspend fun downloadViaDirectPositionalHttp(
        sessionClient: OkHttpClient,
        spec: StreamSourceSpec,
        destinationFile: File,
        targetThreads: Int,
        onTotalBytesKnown: (Long) -> Unit,
        onBytesDownloaded: (Long) -> Unit
    ): Long {
        val probe = probeStream(sessionClient, spec)
        val totalBytes = probe.totalBytes.takeIf { it > 0L } ?: spec.expectedBytes
        if (totalBytes > 0L) {
            onTotalBytesKnown(totalBytes)
        }

        val useMultiThread = probe.supportsRange &&
            totalBytes >= MultiThreadDownloadEngine.MIN_MULTITHREAD_BYTES &&
            targetThreads > 1

        val effectiveThreads = if (useMultiThread) {
            targetThreads.coerceIn(1, AppSettings.MAX_THREADS)
        } else {
            1
        }

        val writer = DirectPositionalWriter.open(
            context = context,
            file = destinationFile,
            preallocateBytes = if (useMultiThread) totalBytes else -1L,
            isResuming = false
        )

        val downloadedAtomic = AtomicLong(0L)
        try {
            if (useMultiThread) {
                try {
                    val chunkSize = totalBytes / effectiveThreads
                    val ranges = (0 until effectiveThreads).map { idx ->
                        val start = idx * chunkSize
                        val end = if (idx == effectiveThreads - 1) totalBytes - 1L else ((idx + 1) * chunkSize) - 1L
                        start to end
                    }

                    coroutineScope {
                        ranges.map { (startByte, endByte) ->
                            launch(Dispatchers.IO) {
                                downloadRangeWithRetry(
                                    sessionClient = sessionClient,
                                    spec = spec,
                                    writer = writer,
                                    startByte = startByte,
                                    endByte = endByte,
                                    requestingRange = true,
                                    downloadedAtomic = downloadedAtomic,
                                    onBytesDownloaded = onBytesDownloaded
                                )
                            }
                        }.joinAll()
                    }
                } catch (e: RangeRequestForbiddenException) {
                    val discardedBytes = downloadedAtomic.getAndSet(0L)
                    AppLog.d(
                        TAG,
                        "Multi-thread Range returned 403 for ${spec.url} (discarded=$discardedBytes B); " +
                            "restarting as single-stream GET"
                    )
                    downloadRangeWithRetry(
                        sessionClient = sessionClient,
                        spec = spec,
                        writer = writer,
                        startByte = 0L,
                        endByte = totalBytes - 1L,
                        requestingRange = false,
                        downloadedAtomic = downloadedAtomic,
                        onBytesDownloaded = onBytesDownloaded
                    )
                }
            } else {
                downloadRangeWithRetry(
                    sessionClient = sessionClient,
                    spec = spec,
                    writer = writer,
                    startByte = 0L,
                    endByte = if (totalBytes > 0L) totalBytes - 1L else -1L,
                    requestingRange = false,
                    downloadedAtomic = downloadedAtomic,
                    onBytesDownloaded = onBytesDownloaded
                )
            }
        } finally {
            withContext(NonCancellable) {
                writer.syncAndClose()
            }
        }

        val finalSize = destinationFile.length()
        if (totalBytes > 0L && finalSize != totalBytes) {
            throw IOException(
                "Stream size mismatch for ${spec.url}: expected=$totalBytes, actual=$finalSize"
            )
        }
        return finalSize
    }

    private data class StreamProbe(
        val totalBytes: Long,
        val supportsRange: Boolean
    )

    private suspend fun probeStream(
        sessionClient: OkHttpClient,
        spec: StreamSourceSpec
    ): StreamProbe {
        currentCoroutineContext().ensureActive()

        val isTikTok = (!spec.sourcePageUrl.isNullOrBlank() && YtDlpExtractor.isTikTokHost(spec.sourcePageUrl)) ||
            TikTokMediaCandidate.isTikTokHost(spec.url)

        if (!isTikTok) {
            val headReq = Request.Builder()
                .url(spec.url)
                .applyStreamHeaders(spec)
                .head()
                .build()

            runCatching {
                executeCancellable(sessionClient, headReq) { response ->
                    if (response.isSuccessful) {
                        val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                        val acceptRanges = response.header("Accept-Ranges")
                        val supportsRange = acceptRanges.equals("bytes", ignoreCase = true)
                        if (contentLength > 0L) {
                            return@executeCancellable StreamProbe(contentLength, supportsRange)
                        }
                    }
                    null
                }
            }.getOrNull()?.let { return it }
        } else {
            YtDlpExtractor.logTikTokDebug(
                "PairedStreamDownloadCoordinator.probeStream: skipping HEAD for urlHost=${YtDlpExtractor.hostOf(spec.url)} " +
                    "sourceHost=${YtDlpExtractor.hostOf(spec.sourcePageUrl.orEmpty())}"
            )
        }

        val rangeReq = Request.Builder()
            .url(spec.url)
            .applyStreamHeaders(spec)
            .header("Range", "bytes=0-0")
            .get()
            .build()

        return runCatching {
            executeCancellable(sessionClient, rangeReq) { response ->
                when (response.code) {
                    206 -> {
                        val total = parseTotalFromContentRange(response.header("Content-Range"))
                        StreamProbe(totalBytes = total, supportsRange = total > 0L)
                    }
                    200 -> {
                        val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                        StreamProbe(totalBytes = contentLength, supportsRange = false)
                    }
                    else -> {
                        if (isTikTok) {
                            YtDlpExtractor.logTikTokDebug(
                                "PairedStreamDownloadCoordinator.probeStream: Range GET HTTP ${response.code} " +
                                    "urlHost=${YtDlpExtractor.hostOf(spec.url)}"
                            )
                        }
                        StreamProbe(totalBytes = -1L, supportsRange = false)
                    }
                }
            }
        }.getOrDefault(StreamProbe(totalBytes = -1L, supportsRange = false))
    }

    private suspend fun downloadRangeWithRetry(
        sessionClient: OkHttpClient,
        spec: StreamSourceSpec,
        writer: DirectPositionalWriter,
        startByte: Long,
        endByte: Long,
        requestingRange: Boolean,
        downloadedAtomic: AtomicLong,
        onBytesDownloaded: (Long) -> Unit
    ) {
        var currentOffset = startByte
        var attempt = 0
        val buffer = ByteArray(IO_BUFFER_BYTES)

        while (true) {
            currentCoroutineContext().ensureActive()
            if (endByte >= 0L && currentOffset > endByte) return

            val reqBuilder = Request.Builder()
                .url(spec.url)
                .applyStreamHeaders(spec)
                .get()

            val sendRange = requestingRange || currentOffset > startByte
            if (sendRange) {
                val rangeValue = if (endByte >= 0L) {
                    "bytes=$currentOffset-$endByte"
                } else {
                    "bytes=$currentOffset-"
                }
                reqBuilder.header("Range", rangeValue)
            }

            try {
                executeCancellable(sessionClient, reqBuilder.build()) { response ->
                    val code = response.code
                    val isTikTok = (!spec.sourcePageUrl.isNullOrBlank() && YtDlpExtractor.isTikTokHost(spec.sourcePageUrl)) ||
                        TikTokMediaCandidate.isTikTokHost(spec.url)
                    when {
                        code == 206 -> Unit
                        code == 200 -> {
                            if (sendRange && currentOffset > 0L) {
                                throw NonRetryableDownloadException(
                                    "Server ignored Range header and returned HTTP 200"
                                )
                            }
                        }
                        code == 403 && sendRange -> {
                            if (isTikTok) {
                                YtDlpExtractor.logTikTokDebug(
                                    "PairedStreamDownloadCoordinator: Range GET HTTP 403 urlHost=${YtDlpExtractor.hostOf(spec.url)}"
                                )
                            }
                            throw RangeRequestForbiddenException("HTTP 403 for ranged stream ${spec.url}")
                        }
                        code == 401 || code == 403 || code == 404 || code == 410 -> {
                            if (isTikTok) {
                                YtDlpExtractor.logTikTokDebug(
                                    "PairedStreamDownloadCoordinator: stream GET HTTP $code urlHost=${YtDlpExtractor.hostOf(spec.url)}"
                                )
                            }
                            throw NonRetryableDownloadException(
                                message = "HTTP $code for stream ${spec.url}",
                                httpStatusCode = code
                            )
                        }
                        else -> throw IOException("Unexpected HTTP $code for stream ${spec.url}")
                    }

                    val body = response.body ?: throw IOException("Empty response body")
                    body.byteStream().use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val bytesRead = input.read(buffer)
                            if (bytesRead == -1) break
                            if (bytesRead == 0) continue

                            val allowedBytes = if (endByte >= 0L) {
                                minOf(bytesRead.toLong(), (endByte - currentOffset + 1L)).toInt()
                            } else {
                                bytesRead
                            }
                            if (allowedBytes <= 0) break

                            bandwidthLimiter?.acquire(allowedBytes)
                            try {
                                writer.writeAt(ByteBuffer.wrap(buffer, 0, allowedBytes), currentOffset)
                            } catch (ioe: IOException) {
                                StorageSpaceGuard.rethrowIfNoSpace(context, ioe)
                                throw ioe
                            }

                            currentOffset += allowedBytes
                            downloadedAtomic.addAndGet(allowedBytes.toLong())
                            onBytesDownloaded(allowedBytes.toLong())

                            if (endByte >= 0L && currentOffset > endByte) break
                        }
                    }
                }
                return
            } catch (ce: CancellationException) {
                throw ce
            } catch (rf: RangeRequestForbiddenException) {
                throw rf
            } catch (nr: NonRetryableDownloadException) {
                throw nr
            } catch (e: IOException) {
                attempt++
                if (attempt > MAX_STREAM_RETRIES) throw e
                delay(RETRY_BASE_DELAY_MS * attempt)
            }
        }
    }

    private suspend fun <T> executeCancellable(
        client: OkHttpClient,
        request: Request,
        block: suspend (okhttp3.Response) -> T
    ): T {
        val call = client.newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            currentCoroutineContext().ensureActive()
            return call.execute().use { response ->
                block(response)
            }
        } finally {
            cancelHandle.dispose()
        }
    }

    /**
     * Applies the extracted session to a probe or range request. Mirrors
     * [MultiThreadDownloadEngine]'s `applySessionHeaders` so the paired-stream path and the
     * direct path send exactly the same `Cookie`, `Referer` and `User-Agent`: a signed TikTok
     * URL is bound to the UA of the session that produced it, so falling back to the generic
     * browser UA here also yields HTTP 403.
     */
    private fun Request.Builder.applyStreamHeaders(spec: StreamSourceSpec): Request.Builder {
        val ua = MultiThreadDownloadEngine.sanitizeHeaderValue(spec.userAgent)
            ?: spec.customHeaders.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.let { MultiThreadDownloadEngine.sanitizeHeaderValue(it.value) }
            ?: BrowserUserAgentProvider.getMobileUserAgent(context)
        header("User-Agent", ua)
        MultiThreadDownloadEngine.sanitizeHeaderValue(spec.cookie)?.let { header("Cookie", it) }
        MultiThreadDownloadEngine.sanitizeHeaderValue(spec.referer)?.let { header("Referer", it) }
        CustomHeadersParser.applyToRequestBuilder(this, spec.customHeaders, skipProtectedHeaders = true)
        return this
    }

    private fun parseTotalFromContentRange(contentRange: String?): Long {
        if (contentRange.isNullOrBlank()) return -1L
        val totalPart = contentRange.substringAfter('/', "").trim()
        if (totalPart.isEmpty() || totalPart == "*") return -1L
        return totalPart.toLongOrNull() ?: -1L
    }

    private fun createScopedSessionDir(): File {
        val root = fileExporter.getTempDownloadsDir(context)
        val dir = File(root, "paired_stream_${UUID.randomUUID().toString().take(12)}")
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Could not create paired stream temp directory: ${dir.absolutePath}")
        }
        return dir
    }

    private fun localizedString(@StringRes resId: Int, vararg args: Any): String =
        LocaleHelper.localizedContext(context).getString(resId, *args)

    companion object {
        private const val TAG = "SDM_PAIRED_STREAM"
        private const val PROGRESS_INTERVAL_MS = 250L
        private const val IO_BUFFER_BYTES = 128 * 1024
        private const val MAX_STREAM_RETRIES = 3
        private const val RETRY_BASE_DELAY_MS = 800L
        private const val DOWNLOAD_WEIGHT = 0.85f
        private const val MUX_WEIGHT = 0.12f

        internal fun resolveOutputFileName(baseName: String, extension: String): String {
            val cleaned = baseName
                .trim()
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
                .trim('.')
                .ifEmpty { "video" }
            val stripped = cleaned
                .removeSuffix(".mp4")
                .removeSuffix(".MP4")
                .removeSuffix(".webm")
                .removeSuffix(".WEBM")
                .removeSuffix(".m4a")
                .removeSuffix(".M4A")
                .ifEmpty { "video" }
            return "$stripped.$extension"
        }
    }
}
