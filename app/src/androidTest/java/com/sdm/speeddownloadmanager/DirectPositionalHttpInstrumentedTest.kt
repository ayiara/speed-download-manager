package com.sdm.speeddownloadmanager

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.HttpPerfTelemetry
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class DirectPositionalHttpInstrumentedTest {

    @Test
    fun directPositionalMultiThreadHttpDownload_withWorkStealingAndPauseResume_verifiesSha256ZeroMergeAndNoOrphans() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stamp = System.currentTimeMillis()
        // ~3 MB odd prime byte length to validate unaligned positional offsets & work-stealing
        val payload = generateDeterministicPayload(3_145_739)
        val expectedSha256 = sha256Hex(payload)

        val server = LocalRangeHttpTestServer(payload = payload)
        server.start()

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val createdUris = mutableListOf<Uri>()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            val tempDir = fileExporter.getTempDownloadsDir(context)
            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val okHttpClient = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = okHttpClient,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            ).apply {
                minMultithreadBytes = 256L * 1024L
                workStealMinRemainingBytes = 128L * 1024L
                rampUpIntervalMs = 25L
            }

            val fileName = "sdm_direct_pos_test_$stamp.bin"
            val taskId = repository.createTask(
                url = "http://127.0.0.1:${server.port}/$fileName",
                customFileName = fileName,
                threadCount = 6
            )

            val sawAnyMergingSnapshot = AtomicBoolean(false)

            // Phase 1: Stream with mild throttling and pause mid-download after >= 25% served
            server.configurePausePhase(targetBytesBeforeSignal = payload.size / 4L)
            val phase1Job = launch(Dispatchers.IO) {
                try {
                    engine.downloadTask(taskId) { snapshot ->
                        if (snapshot.isMerging) sawAnyMergingSnapshot.set(true)
                    }
                } catch (_: CancellationException) {
                    // Expected pause cancellation
                }
            }

            withTimeout(20.seconds) {
                server.pauseSignal.await()
            }
            phase1Job.cancelAndJoin()
            repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)

            val pausedTask = repository.getTask(taskId)!!
            val pausedChunks = repository.getChunks(taskId)
            val stagingFile = File(pausedTask.tempFilePath)
            assertTrue("Single .sdm.part staging file must exist after pause", stagingFile.exists())
            assertTrue("Staging file must use .sdm.part naming", stagingFile.name.endsWith(".sdm.part"))
            assertEquals("Pre-allocated staging file length must equal payload length", payload.size.toLong(), stagingFile.length())
            assertTrue("Paused task must have saved chunk progress", pausedChunks.sumOf { it.downloadedBytes } > 0L)
            assertTrue("Paused task must have remaining incomplete chunks", pausedChunks.any { !it.isCompleted })
            assertTrue(
                "Zero legacy .part_N chunk files allowed on disk",
                tempDir.listFiles().orEmpty().none { it.name.contains(".part_") }
            )

            // Identify the largest remaining chunk so the server slows it on resume to force work-stealing
            val slowDonorChunk = pausedChunks
                .filter { !it.isCompleted }
                .maxByOrNull { it.totalChunkBytes - it.downloadedBytes }!!
            val slowDonorResumeStart = slowDonorChunk.startByte + slowDonorChunk.downloadedBytes
            val slowDonorEnd = slowDonorChunk.endByte

            // Phase 2: Resume and complete with active work-stealing on slowDonorChunk
            server.configureResumeWorkStealingPhase(
                slowChunkStart = slowDonorResumeStart,
                slowChunkEnd = slowDonorEnd
            )

            engine.downloadTask(taskId) { snapshot ->
                if (snapshot.isMerging) sawAnyMergingSnapshot.set(true)
            }

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertEquals(payload.size.toLong(), completedTask.downloadedBytes)
            assertEquals(payload.size.toLong(), completedTask.totalBytes)
            assertNotNull("Expected exported MediaStore URI", completedTask.exportedUri)
            val exportedUri = completedTask.exportedUri!!.toUri()
            createdUris.add(exportedUri)

            // Assert work-stealing fired against the slow resumed range
            assertTrue(
                "Expected fast worker to steal tail of slow chunk [$slowDonorResumeStart..$slowDonorEnd] " +
                    "(resumeRequests=${server.resumeRanges})",
                server.sawWorkStealing.get()
            )
            assertFalse("HTTP direct download must NEVER transition to Merging stage", sawAnyMergingSnapshot.get())

            // Assert zero-merge telemetry (mergeMs = 0, DIRECT_POSITIONAL)
            val telemetry = engine.lastCompletionTelemetry
            assertNotNull("Expected completion performance telemetry", telemetry)
            assertEquals(HttpPerfTelemetry.ENGINE_DIRECT_POSITIONAL, telemetry!!.engine)
            assertEquals(0L, telemetry.mergeMs)
            assertEquals(payload.size.toLong(), telemetry.sizeBytes)

            // Verify byte-for-byte SHA-256 integrity of exported file in real MediaStore
            val actualSha256 = sha256Uri(context, exportedUri)
            assertEquals("Exported MediaStore file SHA-256 must match original payload 100%", expectedSha256, actualSha256)

            // Verify zero staging or legacy .part_N files remain for this task
            assertFalse("Staging file must be deleted after fast 4 MB export", stagingFile.exists())
            val remainingForTask = tempDir.listFiles().orEmpty().filter {
                it.name == "${taskId}.sdm.part" || it.name.contains(".part_")
            }
            assertTrue(
                "Zero staging/chunk files should remain for taskId=$taskId, found: ${remainingForTask.map { it.name }}",
                remainingForTask.isEmpty()
            )
        } finally {
            for (uri in createdUris) {
                runCatching { context.contentResolver.delete(uri, null, null) }
            }
            db.close()
            server.stop()
        }
    }

    @Test
    fun cancelActiveDirectPositionalDownload_leavesZeroOrphanStagingFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stamp = System.currentTimeMillis()
        val payload = generateDeterministicPayload(2_097_157) // ~2 MB

        val server = LocalRangeHttpTestServer(payload = payload)
        server.start()

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            val tempDir = fileExporter.getTempDownloadsDir(context)
            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build(),
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            ).apply {
                minMultithreadBytes = 256L * 1024L
                rampUpIntervalMs = 20L
            }

            val taskId = repository.createTask(
                url = "http://127.0.0.1:${server.port}/cancel_test_$stamp.bin",
                customFileName = "cancel_test_$stamp.bin",
                threadCount = 4
            )

            server.configurePausePhase(targetBytesBeforeSignal = 128L * 1024L)
            val job = launch(Dispatchers.IO) {
                try {
                    engine.downloadTask(taskId)
                } catch (_: CancellationException) {
                    // Expected cancellation
                }
            }

            withTimeout(15.seconds) {
                server.pauseSignal.await()
            }
            job.cancelAndJoin()

            val expectedStaging = fileExporter.createDirectStagingFile(context, taskId)
            assertTrue("Staging file should exist right before task cancellation/delete", expectedStaging.exists())

            // Delete/cancel task and verify zero orphan staging or chunk files remain
            repository.deleteTask(taskId)
            repository.cleanupOrphanedTempFiles(tempDir)

            assertFalse("Staging file <taskId>.sdm.part must be deleted on cancel", expectedStaging.exists())
            val orphans = tempDir.listFiles().orEmpty().filter {
                it.name.startsWith("${taskId}.") || it.name.startsWith("task_${taskId}_")
            }
            assertTrue("Expected zero orphan files after cancellation, found: ${orphans.map { it.name }}", orphans.isEmpty())
        } finally {
            db.close()
            server.stop()
        }
    }

    private fun generateDeterministicPayload(size: Int): ByteArray {
        return ByteArray(size) { idx ->
            (((idx * 37) xor (idx ushr 9) xor 0x5C) and 0xFF).toByte()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun sha256Uri(context: Context, uri: Uri): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        val input = context.contentResolver.openInputStream(uri)
            ?: error("Unable to open exported MediaStore URI: $uri")
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                md.update(buffer, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private class LocalRangeHttpTestServer(
        private val payload: ByteArray
    ) {
        private val running = AtomicBoolean(false)
        private val executor = Executors.newCachedThreadPool()
        private lateinit var serverSocket: ServerSocket

        @Volatile
        private var inPausePhase: Boolean = true

        @Volatile
        private var pauseTargetBytes: Long = Long.MAX_VALUE
        private val phase1ServedBytes = AtomicLong(0L)
        val pauseSignal = CompletableDeferred<Unit>()

        @Volatile
        private var slowStart: Long = -1L

        @Volatile
        private var slowEnd: Long = -1L

        @Volatile
        private var stealReleaseLatch: CountDownLatch = CountDownLatch(0)
        val sawWorkStealing = AtomicBoolean(false)
        val resumeRanges = CopyOnWriteArrayList<Pair<Long, Long>>()

        val port: Int
            get() = serverSocket.localPort

        fun configurePausePhase(targetBytesBeforeSignal: Long) {
            inPausePhase = true
            pauseTargetBytes = targetBytesBeforeSignal
            phase1ServedBytes.set(0L)
        }

        fun configureResumeWorkStealingPhase(slowChunkStart: Long, slowChunkEnd: Long) {
            inPausePhase = false
            slowStart = slowChunkStart
            slowEnd = slowChunkEnd
            stealReleaseLatch = CountDownLatch(1)
            sawWorkStealing.set(false)
            resumeRanges.clear()
        }

        fun start() {
            serverSocket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            running.set(true)
            executor.submit {
                while (running.get()) {
                    val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    executor.submit { handleClient(socket) }
                }
            }
        }

        fun stop() {
            running.set(false)
            stealReleaseLatch.countDown()
            runCatching { serverSocket.close() }
            executor.shutdownNow()
        }

        private fun handleClient(socket: Socket) {
            socket.use { client ->
                client.soTimeout = 15_000
                val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                val requestLine = reader.readLine() ?: return
                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(':').trim()
                    }
                }

                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val out = client.getOutputStream()

                if (method == "HEAD") {
                    val headers = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: application/octet-stream\r\n")
                        append("Content-Length: ${payload.size}\r\n")
                        append("Accept-Ranges: bytes\r\n")
                        append("Connection: close\r\n")
                        append("\r\n")
                    }
                    out.write(headers.toByteArray(Charsets.US_ASCII))
                    out.flush()
                    return
                }

                val (start, end) = parseRange(rangeHeader, payload.size.toLong())
                val length = (end - start + 1L).toInt()
                val isPartial = !rangeHeader.isNullOrBlank()

                if (!inPausePhase) {
                    resumeRanges.add(start to end)
                    // Detect when another worker steals a sub-range strictly inside [slowStart..slowEnd]
                    if (slowStart >= 0L && start > slowStart && start <= slowEnd) {
                        sawWorkStealing.set(true)
                        stealReleaseLatch.countDown()
                    }
                }

                val headers = buildString {
                    if (isPartial) {
                        append("HTTP/1.1 206 Partial Content\r\n")
                        append("Content-Range: bytes $start-$end/${payload.size}\r\n")
                    } else {
                        append("HTTP/1.1 200 OK\r\n")
                    }
                    append("Content-Type: application/octet-stream\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("Content-Length: $length\r\n")
                    append("Connection: close\r\n")
                    append("\r\n")
                }
                out.write(headers.toByteArray(Charsets.US_ASCII))
                out.flush()

                val isSlowTarget = !inPausePhase && slowStart >= 0L && start == slowStart && end == slowEnd
                val step = if (inPausePhase) 16_384 else 32_768
                var offset = start.toInt()
                val endExclusive = (end + 1L).toInt()
                var heldOnce = false

                while (offset < endExclusive && running.get()) {
                    val toWrite = minOf(step, endExclusive - offset)
                    try {
                        out.write(payload, offset, toWrite)
                        out.flush()
                    } catch (_: Throwable) {
                        // Client cancelled connection (e.g., pause or work-steal donor cutoff)
                        return
                    }
                    offset += toWrite

                    if (inPausePhase) {
                        val served = phase1ServedBytes.addAndGet(toWrite.toLong())
                        if (served >= pauseTargetBytes) {
                            pauseSignal.complete(Unit)
                        }
                        try {
                            Thread.sleep(6L)
                        } catch (_: InterruptedException) {
                            return
                        }
                    } else if (isSlowTarget && !heldOnce && (offset - start.toInt()) >= 16_384) {
                        heldOnce = true
                        // Hold the slow worker briefly so fast workers finish and steal its tail
                        runCatching { stealReleaseLatch.await(5, TimeUnit.SECONDS) }
                    }
                }
            }
        }

        private fun parseRange(rangeHeader: String?, totalLength: Long): Pair<Long, Long> {
            if (rangeHeader.isNullOrBlank()) return 0L to (totalLength - 1L)
            val raw = rangeHeader.removePrefix("bytes=").trim()
            val parts = raw.split('-')
            val start = parts[0].toLong()
            val end = parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.toLong() ?: (totalLength - 1L)
            return start to minOf(end, totalLength - 1L)
        }
    }
}
