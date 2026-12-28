package com.sdm.speeddownloadmanager.engine.extractor

import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import java.io.File

/**
 * Progress event emitted by [YtDlpStreamFallback] while the warm `ytdlp_worker.py` streams a
 * media file directly to disk.
 */
data class YtDlpStreamFallbackProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long
)

/**
 * Completion metadata returned by [YtDlpStreamFallback].
 */
data class YtDlpStreamFallbackResult(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val mimeType: String?,
    val audioFilePath: String? = null,
    val audioBytes: Long = 0L,
    val formatId: String? = null
)

/**
 * Marker exception thrown when the single-attempt warm `yt-dlp` worker stream download also
 * failed, telling [com.sdm.speeddownloadmanager.service.DownloadForegroundService] not to run a
 * redundant second extractor refresh loop before offering Smart Re-Auth.
 */
class YtDlpStreamFallbackExhaustedException(
    message: String,
    httpStatusCode: Int? = null,
    cause: Throwable? = null
) : NonRetryableDownloadException(message, httpStatusCode, cause)

/**
 * Seam used by [com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine] and
 * [PairedStreamTaskEngine] to stream TikTok downloads directly inside the warm `ytdlp_worker.py`
 * process (reusing Python's TLS stack and live `ydl.cookiejar`).
 */
fun interface YtDlpStreamFallback {
    suspend fun downloadToFile(
        sourcePageUrl: String,
        outputFile: File,
        referer: String?,
        onProgress: (YtDlpStreamFallbackProgress) -> Unit
    ): Result<YtDlpStreamFallbackResult>

    /**
     * Extended worker-first download supporting optional format pinning, audio-only selection,
     * and secondary [audioOutputFile] when the platform only provides separate video-only +
     * audio-only streams. Defaults to [downloadToFile] for SAM/lambda test fakes.
     */
    suspend fun downloadStream(
        sourcePageUrl: String,
        outputFile: File,
        referer: String?,
        formatId: String? = null,
        audioOutputFile: File? = null,
        audioFormatId: String? = null,
        audioOnly: Boolean = false,
        onProgress: (YtDlpStreamFallbackProgress) -> Unit
    ): Result<YtDlpStreamFallbackResult> =
        downloadToFile(sourcePageUrl, outputFile, referer, onProgress)
}

/**
 * Production [YtDlpStreamFallback] backed by the strictly lazy [YtDlpExtractor] / warm worker.
 */
class YtDlpWorkerStreamFallback(
    private val extractorProvider: () -> YtDlpExtractor,
    private val isExtractorInstalled: () -> Boolean
) : YtDlpStreamFallback {

    override suspend fun downloadToFile(
        sourcePageUrl: String,
        outputFile: File,
        referer: String?,
        onProgress: (YtDlpStreamFallbackProgress) -> Unit
    ): Result<YtDlpStreamFallbackResult> = downloadStream(
        sourcePageUrl = sourcePageUrl,
        outputFile = outputFile,
        referer = referer,
        onProgress = onProgress
    )

    override suspend fun downloadStream(
        sourcePageUrl: String,
        outputFile: File,
        referer: String?,
        formatId: String?,
        audioOutputFile: File?,
        audioFormatId: String?,
        audioOnly: Boolean,
        onProgress: (YtDlpStreamFallbackProgress) -> Unit
    ): Result<YtDlpStreamFallbackResult> {
        if (!isExtractorInstalled()) {
            return Result.failure(YtDlpNotInstalledException())
        }
        val headers = LinkedHashMap<String, String>()
        if (!YtDlpExtractor.isTikTokHost(sourcePageUrl)) {
            referer?.trim()?.takeIf { it.isNotEmpty() }?.let { headers["Referer"] = it }
        }

        return extractorProvider()
            .downloadVideoStream(
                sourcePageUrl = sourcePageUrl,
                outputFile = outputFile,
                formatId = formatId,
                audioOutputFile = audioOutputFile,
                audioFormatId = audioFormatId,
                audioOnly = audioOnly,
                headers = headers,
                onProgress = { progress ->
                    onProgress(
                        YtDlpStreamFallbackProgress(
                            downloadedBytes = progress.downloadedBytes,
                            totalBytes = progress.totalBytes,
                            speedBytesPerSec = progress.speedBytesPerSec
                        )
                    )
                }
            )
            .map { result ->
                YtDlpStreamFallbackResult(
                    downloadedBytes = result.downloadedBytes,
                    totalBytes = result.totalBytes,
                    mimeType = result.mimeType,
                    audioFilePath = result.audioFilePath,
                    audioBytes = result.audioBytes,
                    formatId = result.formatId
                )
            }
    }
}
