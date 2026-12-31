package com.sdm.speeddownloadmanager.engine.zip

import android.content.Context
import android.os.SystemClock
import androidx.annotation.StringRes
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
import com.sdm.speeddownloadmanager.engine.DownloadRuntimeMetrics
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.DynamicOkHttpClientProvider
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.StorageSpaceGuard
import com.sdm.speeddownloadmanager.engine.ThreadBlockProgress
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
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Downloads and decompresses a single selected entry directly from a remote .zip archive
 * via HTTP Range requests, without downloading the rest of the archive.
 */
class RemoteZipDownloadEngine(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val repository: DownloadRepository,
    private val fileExporter: FileExporter,
    private val settingsRepository: SettingsRepository,
    private val bandwidthLimiter: BandwidthLimiter,
    private val clientProvider: (() -> OkHttpClient)? = null
) {

    private val fallbackClientProvider: DynamicOkHttpClientProvider by lazy {
        DynamicOkHttpClientProvider(okHttpClient, settingsRepository)
    }

    suspend fun downloadTask(
        taskId: Long,
        onProgressSnapshot: (DownloadProgressSnapshot) -> Unit
    ) = withContext(Dispatchers.IO) {
        val task = repository.getTask(taskId)
            ?: throw NonRetryableDownloadException(localizedString(R.string.error_zip_task_not_found))

        val localHeaderOffset = task.remoteZipLocalHeaderOffset
            ?: throw NonRetryableDownloadException(
                localizedString(R.string.error_zip_missing_local_header_offset)
            )
        val compressedSize = task.remoteZipCompressedSize
            ?: throw NonRetryableDownloadException(
                localizedString(R.string.error_zip_missing_compressed_size)
            )
        val uncompressedSize = task.remoteZipUncompressedSize ?: compressedSize
        val method = task.remoteZipMethod ?: RemoteZipEntry.METHOD_STORED
        val expectedCrc = task.remoteZipCrc32

        if (method != RemoteZipEntry.METHOD_STORED && method != RemoteZipEntry.METHOD_DEFLATED) {
            throw NonRetryableDownloadException(
                localizedString(R.string.error_zip_unsupported_method, method)
            )
        }

        val settings = settingsRepository.currentSettings
        val maxRetries = settings.maxRetries.coerceIn(1, 10)
        val client = clientProvider?.invoke() ?: fallbackClientProvider.resolveClient()

        val tempFile = task.tempFilePath
            .takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?: fileExporter.createTempFile(context, taskId, task.fileName)

        if (uncompressedSize > 0L) {
            StorageSpaceGuard.ensureSufficientSpace(
                context = context,
                targetDir = tempFile.parentFile ?: fileExporter.getTempDownloadsDir(context),
                requiredBytes = uncompressedSize
            )
        }

        repository.updateTaskMetadata(
            taskId = taskId,
            fileName = task.fileName,
            mimeType = task.mimeType,
            totalBytes = uncompressedSize,
            supportsRange = true,
            tempFilePath = tempFile.absolutePath,
            threadCount = 1
        )
        repository.clearRuntimeMetrics(taskId)
        repository.updateTaskStatus(taskId, DownloadStatus.DOWNLOADING, errorMessage = null)

        val writtenUncompressed = AtomicLong(0L)
        val downloadedCompressed = AtomicLong(0L)

        try {
            coroutineScope {
                val tickerJob = launch {
                    var lastSampleBytes = 0L
                    var lastSampleTimeMs = SystemClock.elapsedRealtime()
                    var smoothedSpeed = 0.0
                    var sessionPeakSpeedBps = 0L

                    while (isActive) {
                        delay(PROGRESS_TICK_MS)
                        val now = SystemClock.elapsedRealtime()
                        val elapsedMs = (now - lastSampleTimeMs).coerceAtLeast(1L)
                        val currentBytes = writtenUncompressed.get()
                        val deltaBytes = (currentBytes - lastSampleBytes).coerceAtLeast(0L)
                        val instantSpeed = (deltaBytes * 1000.0) / elapsedMs.toDouble()
                        smoothedSpeed = if (smoothedSpeed == 0.0) {
                            instantSpeed
                        } else {
                            smoothedSpeed * 0.65 + instantSpeed * 0.35
                        }
                        lastSampleBytes = currentBytes
                        lastSampleTimeMs = now

                        val speedLong = smoothedSpeed.toLong().coerceAtLeast(0L)
                        sessionPeakSpeedBps = maxOf(sessionPeakSpeedBps, speedLong)
                        val remaining = (uncompressedSize - currentBytes).coerceAtLeast(0L)
                        val eta = if (speedLong > 0L && uncompressedSize > 0L) remaining / speedLong else null
                        val fraction = when {
                            uncompressedSize > 0L -> (currentBytes.toDouble() / uncompressedSize.toDouble()).toFloat().coerceIn(0f, 1f)
                            compressedSize > 0L -> (downloadedCompressed.get().toDouble() / compressedSize.toDouble()).toFloat().coerceIn(0f, 1f)
                            else -> 0f
                        }
                        val block = ThreadBlockProgress(
                            index = 0,
                            progress = fraction,
                            isActive = fraction < 0.999f,
                            isCompleted = fraction >= 0.999f
                        )

                        repository.updateTaskProgress(taskId, currentBytes)
                        repository.updateRuntimeMetrics(
                            taskId = taskId,
                            metrics = DownloadRuntimeMetrics(
                                speedBytesPerSec = speedLong,
                                peakSpeedBytesPerSec = sessionPeakSpeedBps,
                                etaSeconds = eta,
                                activeThreads = 1,
                                chunkProgresses = listOf(fraction),
                                threadBlocks = listOf(block)
                            )
                        )
                        onProgressSnapshot(
                            DownloadProgressSnapshot(
                                taskId = taskId,
                                fileName = task.fileName,
                                downloadedBytes = currentBytes,
                                totalBytes = uncompressedSize,
                                speedBytesPerSec = speedLong,
                                etaSeconds = eta,
                                activeThreads = 1,
                                downloadType = DownloadType.REMOTE_ZIP_ENTRY
                            )
                        )
                    }
                }

                try {
                    var attempt = 0
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        try {
                            writtenUncompressed.set(0L)
                            downloadedCompressed.set(0L)
                            executeExtraction(
                                client = client,
                                task = task,
                                tempFile = tempFile,
                                localHeaderOffset = localHeaderOffset,
                                compressedSize = compressedSize,
                                expectedUncompressedSize = task.remoteZipUncompressedSize ?: -1L,
                                method = method,
                                expectedCrc = expectedCrc,
                                writtenUncompressed = writtenUncompressed,
                                downloadedCompressed = downloadedCompressed
                            )
                            break
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: NonRetryableDownloadException) {
                            throw e
                        } catch (e: IOException) {
                            StorageSpaceGuard.rethrowIfNoSpace(context, e)
                            attempt++
                            if (attempt > maxRetries) throw e
                            AppLog.w(TAG, "Retry $attempt/$maxRetries for ZIP entry ${task.remoteZipEntryName}: ${e.message}")
                            delay((attempt * 1_000L).coerceAtMost(5_000L))
                        }
                    }
                } finally {
                    tickerJob.cancel()
                }
            }

            currentCoroutineContext().ensureActive()
            val finalSize = tempFile.length()
            val exportInfo = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = tempFile,
                fileName = task.fileName,
                mimeType = task.mimeType,
                targetSubdir = task.targetSubdir,
                groupTitle = task.groupTitle
            )
            repository.markTaskCompleted(
                taskId = taskId,
                downloadedBytes = finalSize,
                totalBytes = finalSize,
                exportedUri = exportInfo.uriString,
                fileName = exportInfo.actualFileName,
                exportedRelativePath = exportInfo.actualRelativePath,
                category = exportInfo.category,
                targetSubdir = exportInfo.targetSubdir
            )
            runCatching { tempFile.delete() }
            AppLog.d(TAG, "Remote ZIP entry completed: ${exportInfo.actualFileName} (${finalSize}B)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                repository.updateTaskStatus(
                    taskId = taskId,
                    status = DownloadStatus.FAILED,
                    errorMessage = e.message ?: localizedString(R.string.error_zip_extract_failed)
                )
            }
            throw e
        } finally {
            withContext(NonCancellable) {
                repository.clearRuntimeMetrics(taskId)
            }
        }
    }

    private suspend fun executeExtraction(
        client: OkHttpClient,
        task: DownloadTaskEntity,
        tempFile: File,
        localHeaderOffset: Long,
        compressedSize: Long,
        expectedUncompressedSize: Long,
        method: Int,
        expectedCrc: Long?,
        writtenUncompressed: AtomicLong,
        downloadedCompressed: AtomicLong
    ) {
        // 1. Read 30-byte Local File Header to calculate exact compressed payload offset
        val lfh = fetchBytes(
            client = client,
            task = task,
            start = localHeaderOffset,
            endInclusive = localHeaderOffset + LOCAL_HEADER_FIXED_SIZE - 1L
        )
        if (lfh.size < LOCAL_HEADER_FIXED_SIZE || RemoteZipInspector.readIntLE(lfh, 0) != SIG_LOCAL_FILE_HEADER) {
            throw NonRetryableDownloadException(
                localizedString(R.string.error_zip_invalid_local_header, localHeaderOffset)
            )
        }
        val nameLen = RemoteZipInspector.readUShortLE(lfh, 26)
        val extraLen = RemoteZipInspector.readUShortLE(lfh, 28)
        val dataOffset = localHeaderOffset + LOCAL_HEADER_FIXED_SIZE.toLong() + nameLen + extraLen

        // Empty file entry (0 bytes)
        if (compressedSize == 0L) {
            FileOutputStream(tempFile, false).use { /* creates 0-byte file */ }
            return
        }

        // Guard against ZIP bombs: never allow uncompressed output beyond declared size or 4 GB safety cap
        val maxAllowedUncompressed = if (expectedUncompressedSize >= 0L) {
            expectedUncompressedSize
        } else {
            MAX_UNKNOWN_UNCOMPRESSED_BYTES
        }

        // 2. Stream exact compressed range and decompress on-the-fly
        val dataEnd = dataOffset + compressedSize - 1L
        val request = Request.Builder()
            .url(task.url.trim())
            .get()
            .header("Range", "bytes=$dataOffset-$dataEnd")
            .applySessionHeaders(task)
            .build()

        val call = client.newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        val crc = CRC32()
        val inflater = if (method == RemoteZipEntry.METHOD_DEFLATED) Inflater(true) else null

        try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                if (response.code == 200) {
                    call.cancel()
                    throw NonRetryableDownloadException(
                        localizedString(R.string.error_zip_range_not_supported)
                    )
                }
                if (response.code != 206) {
                    call.cancel()
                    if (response.code == 403 || response.code == 404 || response.code == 410) {
                        throw NonRetryableDownloadException(
                            localizedString(R.string.error_zip_http_unavailable, response.code)
                        )
                    }
                    throw IOException(
                        localizedString(R.string.error_zip_unexpected_http_status, response.code)
                    )
                }

                val input = response.body?.byteStream()
                    ?: throw IOException(localizedString(R.string.error_zip_empty_stream))

                FileOutputStream(tempFile, false).use { output ->
                    val inBuf = ByteArray(IO_BUFFER_SIZE)
                    val outBuf = ByteArray(IO_BUFFER_SIZE)
                    var remainingCompressed = compressedSize

                    while (remainingCompressed > 0L) {
                        currentCoroutineContext().ensureActive()
                        val toRead = minOf(inBuf.size.toLong(), remainingCompressed).toInt()
                        val read = input.read(inBuf, 0, toRead)
                        if (read == -1) break

                        bandwidthLimiter.acquire(read)
                        remainingCompressed -= read
                        downloadedCompressed.addAndGet(read.toLong())

                        if (method == RemoteZipEntry.METHOD_STORED) {
                            val nextWritten = writtenUncompressed.get() + read.toLong()
                            if (nextWritten > maxAllowedUncompressed) {
                                call.cancel()
                                throw NonRetryableDownloadException(
                                    localizedString(R.string.error_zip_bomb_detected)
                                )
                            }
                            output.write(inBuf, 0, read)
                            crc.update(inBuf, 0, read)
                            writtenUncompressed.addAndGet(read.toLong())
                        } else {
                            val inf = inflater!!
                            inf.setInput(inBuf, 0, read)
                            while (!inf.needsInput() && !inf.finished()) {
                                currentCoroutineContext().ensureActive()
                                val inflated = try {
                                    inf.inflate(outBuf)
                                } catch (e: DataFormatException) {
                                    throw IOException(
                                        localizedString(
                                            R.string.error_zip_corrupted_deflate,
                                            e.message ?: ""
                                        ),
                                        e
                                    )
                                }
                                if (inflated > 0) {
                                    val nextWritten = writtenUncompressed.get() + inflated.toLong()
                                    if (nextWritten > maxAllowedUncompressed) {
                                        call.cancel()
                                        throw NonRetryableDownloadException(
                                            localizedString(R.string.error_zip_bomb_detected)
                                        )
                                    }
                                    output.write(outBuf, 0, inflated)
                                    crc.update(outBuf, 0, inflated)
                                    writtenUncompressed.addAndGet(inflated.toLong())
                                } else if (inf.needsDictionary()) {
                                    throw NonRetryableDownloadException(
                                        localizedString(R.string.error_zip_unsupported_dictionary)
                                    )
                                } else {
                                    break
                                }
                            }
                        }
                    }

                    if (remainingCompressed > 0L) {
                        throw IOException(
                            localizedString(R.string.error_zip_incomplete_stream, remainingCompressed)
                        )
                    }
                    output.flush()
                }
            }

            if (expectedCrc != null && expectedCrc != 0L && crc.value != expectedCrc) {
                throw IOException(
                    localizedString(
                        R.string.error_zip_crc_mismatch,
                        expectedCrc.toString(16),
                        crc.value.toString(16)
                    )
                )
            }
        } catch (e: CancellationException) {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            throw e
        } catch (e: Throwable) {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            StorageSpaceGuard.rethrowIfNoSpace(context, e)
            throw e
        } finally {
            cancelHandle.dispose()
            inflater?.end()
        }
    }

    private suspend fun fetchBytes(
        client: OkHttpClient,
        task: DownloadTaskEntity,
        start: Long,
        endInclusive: Long
    ): ByteArray {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder()
            .url(task.url.trim())
            .get()
            .header("Range", "bytes=$start-$endInclusive")
            .applySessionHeaders(task)
            .build()

        val call = client.newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                if (response.code != 206) {
                    call.cancel()
                    if (response.code == 403 || response.code == 404 || response.code == 410) {
                        throw NonRetryableDownloadException(
                            localizedString(R.string.error_zip_http_unavailable, response.code)
                        )
                    }
                    if (response.code == 200) {
                        throw NonRetryableDownloadException(
                            localizedString(R.string.error_zip_range_not_supported)
                        )
                    }
                    throw IOException(
                        localizedString(R.string.error_zip_header_fetch_failed, response.code)
                    )
                }
                response.body?.bytes()
                    ?: throw IOException(localizedString(R.string.error_zip_empty_header_body))
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            cancelHandle.dispose()
        }
    }

    private fun localizedString(@StringRes resId: Int, vararg args: Any): String {
        val localized = LocaleHelper.localizedContext(context.applicationContext)
        return if (args.isEmpty()) localized.getString(resId) else localized.getString(resId, *args)
    }

    private fun Request.Builder.applySessionHeaders(task: DownloadTaskEntity): Request.Builder {
        val sanitizedUserAgent = MultiThreadDownloadEngine.sanitizeHeaderValue(task.userAgent)
            ?: BrowserUserAgentProvider.getMobileUserAgent(context)
        header("User-Agent", sanitizedUserAgent)
        header("Accept-Encoding", "identity")
        header("Cache-Control", "no-cache")
        MultiThreadDownloadEngine.sanitizeHeaderValue(task.cookie)?.let { header("Cookie", it) }
        MultiThreadDownloadEngine.sanitizeHeaderValue(task.referer)?.let { header("Referer", it) }
        CustomHeadersParser.applyToRequestBuilder(
            this,
            CustomHeadersParser.parseJson(task.customHeadersJson),
            skipProtectedHeaders = true
        )
        return this
    }

    companion object {
        private const val TAG = "RemoteZipDownloadEngine"
        private const val LOCAL_HEADER_FIXED_SIZE = 30
        private const val SIG_LOCAL_FILE_HEADER = 0x04034b50
        private const val IO_BUFFER_SIZE = 32 * 1024
        private const val PROGRESS_TICK_MS = 500L
        private const val MAX_UNKNOWN_UNCOMPRESSED_BYTES = 4L * 1024L * 1024L * 1024L
    }
}
