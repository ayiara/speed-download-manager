package com.sdm.speeddownloadmanager.engine

import android.content.Context
import com.sdm.speeddownloadmanager.BuildConfig
import com.sdm.speeddownloadmanager.data.local.DownloadChunkEntity
import com.sdm.speeddownloadmanager.util.AppLog
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Snapshot of completion performance metrics for an HTTP download.
 */
data class HttpDownloadCompletionTelemetry(
    val engine: String,
    val threads: Int,
    val sizeBytes: Long,
    val mergeMs: Long,
    val exportMs: Long
)

/**
 * Debug-only telemetry emitter for HTTP multi-thread download performance.
 * Emits a concise `SDM_HTTP_PERF` Info-level line via [AppLog.i] in debug builds
 * and emits nothing in release builds.
 */
object HttpPerfTelemetry {
    const val TAG = "SDM_HTTP_PERF"
    const val ENGINE_DIRECT_POSITIONAL = "DIRECT_POSITIONAL"
    const val ENGINE_SEQUENTIAL_STREAM = "SEQUENTIAL_STREAM"

    fun logCompletion(
        engine: String,
        threads: Int,
        sizeBytes: Long,
        mergeMs: Long = 0L,
        exportMs: Long
    ): HttpDownloadCompletionTelemetry {
        val telemetry = HttpDownloadCompletionTelemetry(
            engine = engine,
            threads = threads,
            sizeBytes = sizeBytes,
            mergeMs = mergeMs,
            exportMs = exportMs
        )
        if (BuildConfig.DEBUG) {
            val sizeMb = String.format(Locale.US, "%.2f", sizeBytes.toDouble() / (1024.0 * 1024.0))
            val message = "engine=$engine threads=$threads sizeMb=$sizeMb " +
                "mergeMs=$mergeMs exportMs=$exportMs"
            AppLog.i(TAG, message)
        }
        return telemetry
    }
}

/**
 * Per-worker reusable staging buffers used to coalesce socket reads into large
 * 128 KB–256 KB positional `pwrite` calls with zero per-chunk allocation churn.
 */
internal class WorkerWriteBuffer(
    capacityBytes: Int = DirectPositionalWriter.DEFAULT_WORKER_BUFFER_BYTES
) {
    val capacity: Int = capacityBytes.coerceIn(
        DirectPositionalWriter.MIN_WORKER_BUFFER_BYTES,
        DirectPositionalWriter.DEFAULT_WORKER_BUFFER_BYTES
    )
    val readArray: ByteArray = ByteArray(capacity)
    val directBuffer: ByteBuffer = ByteBuffer.allocateDirect(capacity)
}

/**
 * Thread-safe, lock-free single-file positional writer backed by a shared [FileChannel].
 *
 * Each worker coroutine writes directly to its exact byte range `[startByte, endByte]` via
 * [FileChannel.write] (`pwrite` semantics), completely eliminating post-download chunk
 * concatenation (`mergeMs = 0`) and halving peak temporary storage requirements.
 */
class DirectPositionalWriter private constructor(
    val file: File,
    private val raf: RandomAccessFile,
    private val channel: FileChannel
) : Closeable {

    private val closed = AtomicBoolean(false)

    val isOpen: Boolean
        get() = !closed.get() && channel.isOpen

    /**
     * Writes all remaining bytes in [buffer] directly at [startOffset] using positional
     * `FileChannel.write(ByteBuffer, long)` (`pwrite`), looping until every byte is written.
     *
     * Thread-safe across concurrent worker threads writing to disjoint byte ranges.
     */
    @Throws(IOException::class)
    fun writeAt(buffer: ByteBuffer, startOffset: Long): Int {
        return writeBufferFully(buffer, startOffset) { buf, pos ->
            channel.write(buf, pos)
        }
    }

    /**
     * Convenience wrapper to write a byte array slice directly at [filePosition].
     */
    @Throws(IOException::class)
    fun writeBytesAt(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size - offset,
        filePosition: Long
    ): Int {
        if (length <= 0) return 0
        val wrapped = ByteBuffer.wrap(bytes, offset, length)
        return writeAt(wrapped, filePosition)
    }

    /**
     * Truncates the staging file (used when retrying a non-range unknown-length download from offset 0).
     */
    @Throws(IOException::class)
    fun truncate(newLength: Long) {
        require(newLength >= 0L) { "Truncate length must be non-negative: $newLength" }
        channel.truncate(newLength)
    }

    /**
     * Returns the current staging file size in bytes.
     */
    fun currentLength(): Long {
        return if (isOpen) {
            runCatching { channel.size() }.getOrElse { file.length() }
        } else {
            file.length()
        }
    }

    /**
     * Flushes dirty page-cache data for this file to storage (`fdatasync` / `force(false)`)
     * for pause/resume and crash durability without unnecessary metadata fsync overhead.
     */
    fun syncData() {
        if (!closed.get() && channel.isOpen) {
            try {
                channel.force(false)
            } catch (e: IOException) {
                AppLog.w(TAG, "FileChannel.force(false) warning for ${file.name}: ${e.message}")
            }
        }
    }

    /**
     * Flushes file data (`force(false)`) and closes both the [FileChannel] and [RandomAccessFile].
     * Idempotent and safe to call multiple times.
     */
    fun syncAndClose() {
        if (!closed.compareAndSet(false, true)) return
        var firstError: Throwable? = null
        try {
            if (channel.isOpen) {
                channel.force(false)
            }
        } catch (t: Throwable) {
            firstError = t
            AppLog.w(TAG, "syncAndClose force(false) failed for ${file.name}: ${t.message}")
        } finally {
            try {
                channel.close()
            } catch (t: Throwable) {
                if (firstError == null) firstError = t
            }
            try {
                raf.close()
            } catch (t: Throwable) {
                if (firstError == null) firstError = t
            }
        }
        if (firstError != null) {
            AppLog.d(TAG, "Closed DirectPositionalWriter(${file.name}) with warning: ${firstError.message}")
        }
    }

    override fun close() {
        syncAndClose()
    }

    companion object {
        private const val TAG = "SDM_POS_WRITER"
        const val DEFAULT_WORKER_BUFFER_BYTES = 256 * 1024 // 256 KB
        const val MIN_WORKER_BUFFER_BYTES = 16 * 1024 // 16 KB
        private const val LEGACY_MIGRATION_BUFFER_BYTES = 256 * 1024

        /**
         * Selects an optimal per-worker buffer size (up to 256 KB) without over-allocating
         * for tiny files.
         */
        fun resolveWorkerBufferSize(totalBytes: Long, threadCount: Int): Int {
            if (totalBytes <= 0L) return DEFAULT_WORKER_BUFFER_BYTES
            val safeThreads = threadCount.coerceAtLeast(1)
            val perThreadShare = (totalBytes / safeThreads).coerceAtLeast(MIN_WORKER_BUFFER_BYTES.toLong())
            return perThreadShare
                .coerceIn(MIN_WORKER_BUFFER_BYTES.toLong(), DEFAULT_WORKER_BUFFER_BYTES.toLong())
                .toInt()
        }

        /**
         * Opens a single staging file for direct positional writes.
         *
         * When [preallocateBytes] > 0, checks available free storage via [StorageSpaceGuard]
         * before calling `raf.setLength(preallocateBytes)` so the OS pre-allocates offsets upfront
         * and storage-full errors fail fast with a clear user-facing message.
         */
        @Throws(IOException::class)
        fun open(
            context: Context,
            file: File,
            preallocateBytes: Long,
            isResuming: Boolean
        ): DirectPositionalWriter {
            file.parentFile?.let { parent ->
                if (!parent.exists()) {
                    parent.mkdirs()
                }
            }

            if (preallocateBytes > 0L) {
                val existingLen = if (isResuming && file.exists()) file.length() else 0L
                val additionalNeeded = (preallocateBytes - existingLen).coerceAtLeast(0L)
                if (additionalNeeded > 0L) {
                    StorageSpaceGuard.ensureSufficientSpace(
                        context = context,
                        targetDir = file.parentFile ?: file,
                        requiredBytes = additionalNeeded
                    )
                }
            }

            if (!isResuming && file.exists()) {
                file.delete()
            }

            val raf = try {
                RandomAccessFile(file, "rw")
            } catch (e: IOException) {
                StorageSpaceGuard.rethrowIfNoSpace(context, e)
                throw e
            }

            try {
                if (preallocateBytes > 0L) {
                    if (!isResuming || raf.length() != preallocateBytes) {
                        raf.setLength(preallocateBytes)
                    }
                } else if (!isResuming && raf.length() != 0L) {
                    raf.setLength(0L)
                }
                return DirectPositionalWriter(file = file, raf = raf, channel = raf.channel)
            } catch (e: IOException) {
                runCatching { raf.close() }
                if (!isResuming) {
                    runCatching { if (file.exists()) file.delete() }
                }
                StorageSpaceGuard.rethrowIfNoSpace(context, e)
                throw e
            }
        }

        /**
         * Opens a [DirectPositionalWriter] directly on [file] without Android [Context]
         * (for pure JVM unit tests or internal tooling).
         */
        @Throws(IOException::class)
        internal fun openRaw(
            file: File,
            preallocateBytes: Long = -1L,
            truncateExisting: Boolean = false
        ): DirectPositionalWriter {
            file.parentFile?.let { parent ->
                if (!parent.exists()) {
                    parent.mkdirs()
                }
            }
            if (truncateExisting && file.exists()) {
                file.delete()
            }
            val raf = RandomAccessFile(file, "rw")
            try {
                if (preallocateBytes > 0L && (truncateExisting || raf.length() != preallocateBytes)) {
                    raf.setLength(preallocateBytes)
                }
                return DirectPositionalWriter(file = file, raf = raf, channel = raf.channel)
            } catch (e: IOException) {
                runCatching { raf.close() }
                throw e
            }
        }

        /**
         * Loops until every remaining byte of [buffer] is written via [channelWrite] at the
         * advancing positional offset. Guarantees zero silent short writes on partial `pwrite`
         * returns.
         */
        @Throws(IOException::class)
        fun writeBufferFully(
            buffer: ByteBuffer,
            startOffset: Long,
            channelWrite: (ByteBuffer, Long) -> Int
        ): Int {
            require(startOffset >= 0L) { "Write offset must be non-negative: $startOffset" }
            var writeOffset = startOffset
            var totalWritten = 0
            while (buffer.hasRemaining()) {
                val written = channelWrite(buffer, writeOffset)
                if (written <= 0) {
                    throw IOException(
                        "FileChannel.write returned $written bytes at offset $writeOffset " +
                            "(${buffer.remaining()} bytes remaining)"
                    )
                }
                writeOffset += written
                totalWritten += written
            }
            return totalWritten
        }

        /**
         * Backward-compatibility detector & migrator for legacy paused multi-part downloads
         * that stored individual `.part_0`, `.part_1`, ... chunk files on disk.
         *
         * If a complete set of legacy chunk files matching [chunks] is found on disk, their
         * downloaded byte ranges are copied directly into their exact offsets inside
         * [targetStagingFile], synced with `force(false)`, and the legacy `.part_N` files
         * are deleted so resumption continues seamlessly on the single staging file.
         *
         * Returns `true` if legacy `.part_N` files were detected and migrated into
         * [targetStagingFile], or `false` if no valid legacy multi-part set was found.
         */
        @Throws(IOException::class)
        fun migrateLegacyChunkPartFilesIfPresent(
            context: Context,
            stagingDir: File,
            taskId: Long,
            legacyTempFilePath: String?,
            chunks: List<DownloadChunkEntity>,
            totalBytes: Long,
            targetStagingFile: File
        ): Boolean {
            if (totalBytes <= 0L || chunks.isEmpty()) return false

            val chunksWithData = chunks.filter { it.downloadedBytes > 0L }
            val matchedFiles = LinkedHashMap<DownloadChunkEntity, File>()
            val allFoundLegacyFiles = LinkedHashSet<File>()

            for (chunk in chunks) {
                val candidate = findLegacyChunkFile(
                    stagingDir = stagingDir,
                    taskId = taskId,
                    legacyTempFilePath = legacyTempFilePath,
                    chunkIndex = chunk.chunkIndex
                )
                if (candidate != null) {
                    allFoundLegacyFiles.add(candidate)
                    if (chunk.downloadedBytes > 0L) {
                        if (candidate.length() < chunk.downloadedBytes) {
                            // Incomplete/corrupt legacy chunk file; do not risk partial migration
                            return false
                        }
                        matchedFiles[chunk] = candidate
                    }
                }
            }

            // Only migrate when at least one legacy chunk file is present and every downloaded chunk is backed by one
            if (allFoundLegacyFiles.isEmpty()) return false
            if (matchedFiles.size != chunksWithData.size) return false

            AppLog.i(
                TAG,
                "Detected ${allFoundLegacyFiles.size} legacy .part_N files for taskId=$taskId; " +
                    "migrating into single positional staging file ${targetStagingFile.name}"
            )

            val writer = open(
                context = context,
                file = targetStagingFile,
                preallocateBytes = totalBytes,
                isResuming = false
            )
            val copyBuffer = ByteArray(LEGACY_MIGRATION_BUFFER_BYTES)
            val directBuffer = ByteBuffer.allocateDirect(LEGACY_MIGRATION_BUFFER_BYTES)

            try {
                for ((chunk, legacyFile) in matchedFiles) {
                    var remaining = chunk.downloadedBytes
                    var writeOffset = chunk.startByte
                    FileInputStream(legacyFile).use { input ->
                        while (remaining > 0L) {
                            val toRead = minOf(copyBuffer.size.toLong(), remaining).toInt()
                            val bytesRead = input.read(copyBuffer, 0, toRead)
                            if (bytesRead == -1) {
                                throw IOException(
                                    "Unexpected EOF migrating legacy chunk ${legacyFile.name} " +
                                        "($remaining bytes short)"
                                )
                            }
                            directBuffer.clear()
                            directBuffer.put(copyBuffer, 0, bytesRead)
                            directBuffer.flip()
                            writer.writeAt(directBuffer, writeOffset)
                            writeOffset += bytesRead
                            remaining -= bytesRead
                        }
                    }
                }
                writer.syncAndClose()
            } catch (e: Throwable) {
                writer.close()
                runCatching { if (targetStagingFile.exists()) targetStagingFile.delete() }
                throw e
            }

            // Migration succeeded and synced -> clean up legacy .part_N files
            for (legacyFile in allFoundLegacyFiles) {
                runCatching { if (legacyFile.exists()) legacyFile.delete() }
            }
            return true
        }

        /**
         * Deletes any legacy `.part_N` chunk files associated with [taskId] so cancellations
         * and deletions leave zero orphan files behind.
         */
        fun cleanupLegacyPartFiles(
            stagingDir: File,
            taskId: Long,
            tempFilePath: String?
        ) {
            if (!tempFilePath.isNullOrBlank()) {
                val baseFile = File(tempFilePath)
                val parent = baseFile.parentFile
                val baseName = baseFile.name
                if (parent != null && parent.exists() && parent.isDirectory) {
                    parent.listFiles()?.forEach { candidate ->
                        if (candidate.isFile && candidate.name.startsWith("${baseName}_") &&
                            candidate.name.substringAfterLast('_').all { it.isDigit() }
                        ) {
                            runCatching { candidate.delete() }
                        }
                    }
                }
            }
            if (stagingDir.exists() && stagingDir.isDirectory) {
                val prefixTask = "task_${taskId}_"
                val prefixSimple = "${taskId}.part_"
                val prefixTaskSimple = "task_${taskId}.part_"
                val prefixSdm = "${taskId}.sdm.part_"
                stagingDir.listFiles()?.forEach { candidate ->
                    if (!candidate.isFile) return@forEach
                    val name = candidate.name
                    val matchesLegacy = name.startsWith(prefixSimple) ||
                        name.startsWith(prefixTaskSimple) ||
                        name.startsWith(prefixSdm) ||
                        (name.startsWith(prefixTask) && name.contains(".part_"))
                    if (matchesLegacy) {
                        runCatching { candidate.delete() }
                    }
                }
            }
        }

        private fun findLegacyChunkFile(
            stagingDir: File,
            taskId: Long,
            legacyTempFilePath: String?,
            chunkIndex: Int
        ): File? {
            val candidates = ArrayList<File>(4)
            if (!legacyTempFilePath.isNullOrBlank()) {
                candidates.add(File("${legacyTempFilePath}_$chunkIndex"))
            }
            candidates.add(File(stagingDir, "${taskId}.part_$chunkIndex"))
            candidates.add(File(stagingDir, "task_${taskId}.part_$chunkIndex"))
            candidates.add(File(stagingDir, "${taskId}.sdm.part_$chunkIndex"))
            return candidates.firstOrNull { it.exists() && it.isFile }
        }
    }
}
