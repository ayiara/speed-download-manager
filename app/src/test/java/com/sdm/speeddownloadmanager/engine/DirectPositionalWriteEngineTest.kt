package com.sdm.speeddownloadmanager.engine

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.local.DownloadChunkEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DirectPositionalWriteEngineTest {

    private lateinit var exportedFilesDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        exportedFilesDir = File(context.cacheDir, "direct_pos_mediastore_exports").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeMediaStoreProvider.exportDir = exportedFilesDir
        Robolectric.setupContentProvider(FakeMediaStoreProvider::class.java, MediaStore.AUTHORITY)
    }

    @Test
    fun concurrentEightThreadDownload_withActiveWorkStealing_matchesSha256AndCreatesZeroChunkFiles() = runBlocking {
        // Odd prime byte length (~2.5 MB) to stress unaligned 8-thread partitioning & work-stealing splits
        val payload = generateDeterministicPayload(2_621_447)
        val expectedSha256 = sha256Hex(payload)
        val initialChunk0End = (payload.size / 8) - 1 // 327,679

        val rangeRequests = CopyOnWriteArrayList<Pair<Long, Long>>()
        val stoleFromChunk0 = CountDownLatch(1)
        val sawStagingFileSnapshot = AtomicBoolean(false)
        val sawLegacyChunkFile = AtomicBoolean(false)
        val sawAnyMergingSnapshot = AtomicBoolean(false)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            val tempDir = fileExporter.getTempDownloadsDir(context)
            tempDir.listFiles()?.forEach { it.deleteRecursively() }
            registerAmpleDiskSpace(context, fileExporter)

            val client = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val req = chain.request()
                    val rangeHeader = req.header("Range")

                    if (req.method.equals("HEAD", ignoreCase = true)) {
                        return@Interceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Length", payload.size.toString())
                            .header("Accept-Ranges", "bytes")
                            .header("Content-Type", "application/octet-stream")
                            .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                            .build()
                    }

                    val (start, end) = parseRangeHeader(rangeHeader, payload.size.toLong())
                    rangeRequests.add(start to end)

                    // Inspect staging dir mid-download: must have single .sdm.part and ZERO .part_N files
                    val entries = tempDir.listFiles().orEmpty()
                    if (entries.any { it.name.endsWith(".sdm.part") && it.length() == payload.size.toLong() }) {
                        sawStagingFileSnapshot.set(true)
                    }
                    if (entries.any { it.name.contains(".part_") }) {
                        sawLegacyChunkFile.set(true)
                    }

                    // Detect work-stealing: a worker requests a stolen sub-range inside chunk 0's original range
                    if (start > 0L && start <= initialChunk0End) {
                        stoleFromChunk0.countDown()
                    }

                    val body = if (start == 0L && end == initialChunk0End.toLong()) {
                        // Slow down Chunk #0 after first 16 KB so fast threads finish and steal its tail
                        gatedRangeResponseBody(
                            payload = payload,
                            start = start.toInt(),
                            endInclusive = end.toInt(),
                            pauseAfterBytes = 16_384,
                            releaseLatch = stoleFromChunk0
                        )
                    } else {
                        fastRangeResponseBody(payload, start.toInt(), end.toInt())
                    }

                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Accept-Ranges", "bytes")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .header("Content-Length", (end - start + 1L).toString())
                        .header("Content-Type", "application/octet-stream")
                        .body(body)
                        .build()
                })
                .build()

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            ).apply {
                minMultithreadBytes = 256L * 1024L
                workStealMinRemainingBytes = 64L * 1024L
                rampUpIntervalMs = 5L
            }

            val taskId = repository.createTask(
                url = "https://cdn.example.org/direct-8t-steal.bin",
                customFileName = "direct-8t-steal.bin",
                threadCount = 8
            )

            engine.downloadTask(taskId) { snapshot ->
                if (snapshot.isMerging) {
                    sawAnyMergingSnapshot.set(true)
                }
            }

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertEquals(payload.size.toLong(), completedTask.downloadedBytes)
            assertEquals(payload.size.toLong(), completedTask.totalBytes)
            assertTrue("Expected dynamic work-stealing to split slow Chunk #0 (requests=${rangeRequests.size})", rangeRequests.size > 8)
            assertEquals("Stolen range inside Chunk #0 should have released slow latch", 0L, stoleFromChunk0.count)
            assertTrue("Expected single pre-allocated .sdm.part staging file during download", sawStagingFileSnapshot.get())
            assertFalse("Zero legacy .part_N chunk files may be created", sawLegacyChunkFile.get())
            assertFalse("HTTP downloads must never enter Merging stage", sawAnyMergingSnapshot.get())

            val telemetry = engine.lastCompletionTelemetry
            assertNotNull("Expected completion telemetry", telemetry)
            assertEquals(HttpPerfTelemetry.ENGINE_DIRECT_POSITIONAL, telemetry!!.engine)
            assertEquals(8, telemetry.threads)
            assertEquals(0L, telemetry.mergeMs)
            assertEquals(payload.size.toLong(), telemetry.sizeBytes)

            val exportedFile = File(exportedFilesDir, completedTask.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            assertEquals("Exported file SHA-256 must match payload byte-for-byte", expectedSha256, sha256Hex(exportedFile.readBytes()))

            // Staging directory must have zero leftover .sdm.part or .part_N files after export
            val leftoverFiles = tempDir.listFiles().orEmpty().filter { it.isFile }
            assertTrue("Expected zero leftover staging files, found: ${leftoverFiles.map { it.name }}", leftoverFiles.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun pauseMidDownloadAndResume_preservesPositionalStagingAndMatchesSha256() = runBlocking {
        val payload = generateDeterministicPayload(1_572_871) // ~1.5 MB odd byte length
        val expectedSha256 = sha256Hex(payload)

        val bytesServedPhase1 = AtomicLong(0L)
        val pauseReached = CompletableDeferred<Unit>()
        val isPausedPhase = AtomicBoolean(true)
        val resumedRequestOffsets = CopyOnWriteArrayList<Long>()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            val tempDir = fileExporter.getTempDownloadsDir(context)
            tempDir.listFiles()?.forEach { it.deleteRecursively() }
            registerAmpleDiskSpace(context, fileExporter)

            val client = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val req = chain.request()
                    val rangeHeader = req.header("Range")

                    if (req.method.equals("HEAD", ignoreCase = true)) {
                        return@Interceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Length", payload.size.toString())
                            .header("Accept-Ranges", "bytes")
                            .header("Content-Type", "application/octet-stream")
                            .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                            .build()
                    }

                    val (start, end) = parseRangeHeader(rangeHeader, payload.size.toLong())
                    if (!isPausedPhase.get()) {
                        resumedRequestOffsets.add(start)
                    }

                    val body = if (isPausedPhase.get()) {
                        throttledRangeResponseBody(
                            payload = payload,
                            start = start.toInt(),
                            endInclusive = end.toInt(),
                            stepBytes = 16_384,
                            stepDelayMs = 8L,
                            onBytesRead = { count ->
                                val total = bytesServedPhase1.addAndGet(count.toLong())
                                if (total >= payload.size / 3) {
                                    pauseReached.complete(Unit)
                                }
                            }
                        )
                    } else {
                        fastRangeResponseBody(payload, start.toInt(), end.toInt())
                    }

                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Accept-Ranges", "bytes")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .header("Content-Length", (end - start + 1L).toString())
                        .header("Content-Type", "application/octet-stream")
                        .body(body)
                        .build()
                })
                .build()

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            ).apply {
                minMultithreadBytes = 256L * 1024L
                workStealMinRemainingBytes = 512L * 1024L
                rampUpIntervalMs = 5L
            }

            val taskId = repository.createTask(
                url = "https://cdn.example.org/pause-resume.bin",
                customFileName = "pause-resume.bin",
                threadCount = 4
            )

            // Phase 1: Start download and pause mid-flight
            val downloadJob = launch(Dispatchers.IO) {
                try {
                    engine.downloadTask(taskId)
                } catch (_: CancellationException) {
                    // Expected pause cancellation
                }
            }

            withTimeout(10_000L) {
                pauseReached.await()
            }
            downloadJob.cancelAndJoin()
            repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)

            val pausedTask = repository.getTask(taskId)!!
            val pausedChunks = repository.getChunks(taskId)
            val stagingFile = File(pausedTask.tempFilePath)
            assertTrue("Staging file must survive pause", stagingFile.exists())
            assertEquals("Staging file must stay pre-allocated at exact totalBytes", payload.size.toLong(), stagingFile.length())
            assertTrue("Paused task must have persisted partial progress", pausedChunks.sumOf { it.downloadedBytes } > 0L)
            assertTrue("Paused task must have remaining incomplete bytes", pausedChunks.any { !it.isCompleted })
            assertTrue("Zero .part_N chunk files allowed on disk", tempDir.listFiles().orEmpty().none { it.name.contains(".part_") })

            // Phase 2: Resume and complete
            isPausedPhase.set(false)
            engine.downloadTask(taskId)

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertEquals(payload.size.toLong(), completedTask.downloadedBytes)
            assertTrue(
                "Resume should continue from persisted non-zero chunk offsets instead of restarting from 0",
                resumedRequestOffsets.any { it > 0L }
            )
            assertEquals(0L, engine.lastCompletionTelemetry?.mergeMs)

            val exportedFile = File(exportedFilesDir, completedTask.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            assertEquals("Resumed file SHA-256 must match payload 100%", expectedSha256, sha256Hex(exportedFile.readBytes()))
            assertFalse("Staging file must be removed after export", stagingFile.exists())
        } finally {
            db.close()
        }
    }

    @Test
    fun smallFileUnderOneMb_andUnalignedOddByteLengths_matchSha256Exactly() = runBlocking {
        // Case A: Small file (< 1 MB) with prime length 13,337 bytes
        runRangedPayloadVerification(
            payloadSize = 13_337,
            requestedThreads = 8,
            expectedEffectiveThreads = 1,
            minMultithreadOverride = MultiThreadDownloadEngine.MIN_MULTITHREAD_BYTES,
            fileName = "small-prime.bin"
        )

        // Case B: Unaligned odd byte length (1 MB + 13 bytes = 1,048,589 B) across 8 threads
        runRangedPayloadVerification(
            payloadSize = 1_048_589,
            requestedThreads = 8,
            expectedEffectiveThreads = 8,
            minMultithreadOverride = MultiThreadDownloadEngine.MIN_MULTITHREAD_BYTES,
            fileName = "odd-aligned-8t.bin"
        )
    }

    @Test
    fun partialByteBufferWrites_loopsUntilEveryByteWrittenAtExactAdvancingOffset(): Unit = runBlocking {
        // 1. Direct unit test of partial-write loop with a channel that writes tiny prime slices per call
        val expected = generateDeterministicPayload(7_919)
        val backing = ByteArray(expected.size + 512)
        val startOffset = 257L
        val writeCalls = AtomicInteger(0)
        val chunkSteps = intArrayOf(17, 5, 31, 1, 64, 13, 29)

        val buf = ByteBuffer.wrap(expected)
        val totalWritten = DirectPositionalWriter.writeBufferFully(buf, startOffset) { src, pos ->
            val callIdx = writeCalls.getAndIncrement()
            val maxSlice = chunkSteps[callIdx % chunkSteps.size]
            val toCopy = minOf(src.remaining(), maxSlice)
            src.get(backing, pos.toInt(), toCopy)
            toCopy
        }

        assertEquals(expected.size, totalWritten)
        assertFalse("ByteBuffer must have 0 remaining bytes after writeBufferFully", buf.hasRemaining())
        assertTrue("Expected many partial writes (calls=${writeCalls.get()})", writeCalls.get() > 100)
        assertArrayEquals(
            "All bytes must land at exact advancing positional offsets",
            expected,
            backing.copyOfRange(startOffset.toInt(), startOffset.toInt() + expected.size)
        )

        // Verify zero-byte return throws IOException instead of spinning forever
        try {
            DirectPositionalWriter.writeBufferFully(ByteBuffer.wrap(byteArrayOf(1, 2, 3)), 0L) { _, _ -> 0 }
            fail("Expected IOException when channel.write returns 0")
        } catch (_: IOException) {
            // Expected
        }

        // 2. Concurrent multi-thread positional writes via real FileChannel into single file
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = File(context.cacheDir, "concurrent_raw_positional_test.sdm.part")
        val fullPayload = generateDeterministicPayload(524_309) // ~512 KB prime size
        val expectedSha = sha256Hex(fullPayload)

        DirectPositionalWriter.openRaw(
            file = tempFile,
            preallocateBytes = fullPayload.size.toLong(),
            truncateExisting = true
        ).use { writer ->
            val sliceCount = 8
            val sliceSize = fullPayload.size / sliceCount
            val jobs = (0 until sliceCount).map { idx ->
                launch(Dispatchers.IO) {
                    val start = idx * sliceSize
                    val endExclusive = if (idx == sliceCount - 1) fullPayload.size else (idx + 1) * sliceSize
                    // Write in unaligned 7,919-byte direct buffers concurrently across threads
                    val direct = ByteBuffer.allocateDirect(7_919)
                    var cursor = start
                    while (cursor < endExclusive) {
                        val len = minOf(direct.capacity(), endExclusive - cursor)
                        direct.clear()
                        direct.put(fullPayload, cursor, len)
                        direct.flip()
                        writer.writeAt(direct, cursor.toLong())
                        cursor += len
                    }
                }
            }
            jobs.joinAll()
            writer.syncData()
            assertEquals(fullPayload.size.toLong(), writer.currentLength())
        }

        assertEquals(expectedSha, sha256Hex(tempFile.readBytes()))
        tempFile.delete()
    }

    @Test
    fun insufficientStorageBeforeAllocation_failsGracefullyWithClearErrorAndNoStagingFile() = runBlocking {
        val declaredSize = 5L * 1024L * 1024L // 5 MB
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            val tempDir = fileExporter.getTempDownloadsDir(context)
            tempDir.listFiles()?.forEach { it.deleteRecursively() }

            // Simulate only ~1 KB free on staging volume (2 blocks * 512 bytes)
            ShadowStatFs.registerStats(tempDir.absolutePath, 1_000, 2, 2)
            context.getExternalFilesDir(null)?.let {
                ShadowStatFs.registerStats(it.absolutePath, 1_000, 2, 2)
            }
            ShadowStatFs.registerStats(context.filesDir.absolutePath, 1_000, 2, 2)

            val client = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val req = chain.request()
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Length", declaredSize.toString())
                        .header("Accept-Ranges", "bytes")
                        .header("Content-Type", "application/octet-stream")
                        .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                })
                .build()

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            )

            val taskId = repository.createTask(
                url = "https://cdn.example.org/too-large-5mb.iso",
                customFileName = "too-large-5mb.iso",
                threadCount = 4
            )

            var caught: Throwable? = null
            try {
                engine.downloadTask(taskId)
            } catch (t: Throwable) {
                caught = t
            }

            assertTrue(
                "Expected NonRetryableDownloadException for insufficient storage, got: $caught",
                caught is NonRetryableDownloadException
            )
            assertFalse("Error message must be non-blank and user-facing", caught?.message.isNullOrBlank())

            val failedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.FAILED, failedTask.status)
            assertEquals(caught?.message, failedTask.errorMessage)

            val stagingFile = fileExporter.createDirectStagingFile(context, taskId)
            assertFalse("Must NOT allocate staging file when free storage check fails", stagingFile.exists())
        } finally {
            db.close()
        }
    }

    @Test
    fun legacyMultiPartFilesOnResume_migratesLosslesslyIntoSingleStagingFileAndMatchesSha256() = runBlocking {
        val payload = generateDeterministicPayload(600_013) // 600 KB odd length
        val expectedSha256 = sha256Hex(payload)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            val tempDir = fileExporter.getTempDownloadsDir(context)
            tempDir.listFiles()?.forEach { it.deleteRecursively() }
            registerAmpleDiskSpace(context, fileExporter)

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )

            val taskId = repository.createTask(
                url = "https://cdn.example.org/legacy-v110-resume.bin",
                customFileName = "legacy-v110-resume.bin",
                threadCount = 4
            )

            // Simulate a paused download with legacy .part_0 / .part_1 files on disk
            val legacyBaseTemp = File(tempDir, "task_${taskId}_legacy-v110-resume.bin.part")
            val chunkSize = payload.size / 4
            val c0Start = 0L
            val c0End = (chunkSize - 1).toLong()
            val c1Start = chunkSize.toLong()
            val c1End = (2 * chunkSize - 1).toLong()
            val c2Start = (2 * chunkSize).toLong()
            val c2End = (3 * chunkSize - 1).toLong()
            val c3Start = (3 * chunkSize).toLong()
            val c3End = (payload.size - 1).toLong()

            val c1PartialBytes = chunkSize / 2
            val legacyPart0 = File("${legacyBaseTemp.absolutePath}_0").apply {
                writeBytes(payload.copyOfRange(c0Start.toInt(), (c0End + 1).toInt()))
            }
            val legacyPart1 = File("${legacyBaseTemp.absolutePath}_1").apply {
                writeBytes(payload.copyOfRange(c1Start.toInt(), c1Start.toInt() + c1PartialBytes))
            }

            repository.updateTaskMetadata(
                taskId = taskId,
                fileName = "legacy-v110-resume.bin",
                mimeType = "application/octet-stream",
                tempFilePath = legacyBaseTemp.absolutePath,
                totalBytes = payload.size.toLong(),
                supportsRange = true,
                threadCount = 4
            )
            repository.replaceChunks(
                taskId,
                listOf(
                    DownloadChunkEntity(taskId = taskId, chunkIndex = 0, startByte = c0Start, endByte = c0End, downloadedBytes = chunkSize.toLong(), isCompleted = true),
                    DownloadChunkEntity(taskId = taskId, chunkIndex = 1, startByte = c1Start, endByte = c1End, downloadedBytes = c1PartialBytes.toLong(), isCompleted = false),
                    DownloadChunkEntity(taskId = taskId, chunkIndex = 2, startByte = c2Start, endByte = c2End, downloadedBytes = 0L, isCompleted = false),
                    DownloadChunkEntity(taskId = taskId, chunkIndex = 3, startByte = c3Start, endByte = c3End, downloadedBytes = 0L, isCompleted = false)
                )
            )
            repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)

            val requestedRanges = CopyOnWriteArrayList<Pair<Long, Long>>()
            val client = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val req = chain.request()
                    val (start, end) = parseRangeHeader(req.header("Range"), payload.size.toLong())
                    requestedRanges.add(start to end)
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Accept-Ranges", "bytes")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .header("Content-Length", (end - start + 1L).toString())
                        .header("Content-Type", "application/octet-stream")
                        .body(fastRangeResponseBody(payload, start.toInt(), end.toInt()))
                        .build()
                })
                .build()

            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            ).apply {
                rampUpIntervalMs = 5L
            }

            engine.downloadTask(taskId)

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertFalse("Legacy .part_0 must be cleaned up after migration", legacyPart0.exists())
            assertFalse("Legacy .part_1 must be cleaned up after migration", legacyPart1.exists())
            assertTrue(
                "Completed chunk 0 should NOT be re-downloaded from byte 0",
                requestedRanges.none { (start, _) -> start == 0L }
            )

            val exportedFile = File(exportedFilesDir, completedTask.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            assertEquals("Migrated & resumed file SHA-256 must match 100%", expectedSha256, sha256Hex(exportedFile.readBytes()))
        } finally {
            db.close()
        }
    }

    private suspend fun runRangedPayloadVerification(
        payloadSize: Int,
        requestedThreads: Int,
        expectedEffectiveThreads: Int,
        minMultithreadOverride: Long,
        fileName: String
    ) {
        val payload = generateDeterministicPayload(payloadSize)
        val expectedSha256 = sha256Hex(payload)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            val tempDir = fileExporter.getTempDownloadsDir(context)
            tempDir.listFiles()?.forEach { it.deleteRecursively() }
            registerAmpleDiskSpace(context, fileExporter)

            val client = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val req = chain.request()
                    if (req.method.equals("HEAD", ignoreCase = true)) {
                        return@Interceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Length", payload.size.toString())
                            .header("Accept-Ranges", "bytes")
                            .header("Content-Type", "application/octet-stream")
                            .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                            .build()
                    }
                    val (start, end) = parseRangeHeader(req.header("Range"), payload.size.toLong())
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Accept-Ranges", "bytes")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .header("Content-Length", (end - start + 1L).toString())
                        .header("Content-Type", "application/octet-stream")
                        .body(fastRangeResponseBody(payload, start.toInt(), end.toInt()))
                        .build()
                })
                .build()

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            ).apply {
                minMultithreadBytes = minMultithreadOverride
                rampUpIntervalMs = 5L
            }

            val taskId = repository.createTask(
                url = "https://cdn.example.org/$fileName",
                customFileName = fileName,
                threadCount = requestedThreads
            )

            engine.downloadTask(taskId)

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertEquals(payload.size.toLong(), completedTask.downloadedBytes)
            assertEquals(expectedEffectiveThreads, completedTask.threadCount)
            assertEquals(HttpPerfTelemetry.ENGINE_DIRECT_POSITIONAL, engine.lastCompletionTelemetry?.engine)
            assertEquals(0L, engine.lastCompletionTelemetry?.mergeMs)

            val exportedFile = File(exportedFilesDir, completedTask.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            assertEquals("SHA-256 mismatch for $fileName", expectedSha256, sha256Hex(exportedFile.readBytes()))
        } finally {
            db.close()
        }
    }

    private fun registerAmpleDiskSpace(context: Context, fileExporter: FileExporter) {
        val tempDir = fileExporter.getTempDownloadsDir(context)
        ShadowStatFs.registerStats(tempDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        val extDir = context.getExternalFilesDir(null)
        if (extDir != null) {
            ShadowStatFs.registerStats(extDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        }
        ShadowStatFs.registerStats(context.filesDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        @Suppress("DEPRECATION")
        val publicDownloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        if (publicDownloads != null) {
            ShadowStatFs.registerStats(publicDownloads.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        }
    }

    private fun parseRangeHeader(rangeHeader: String?, totalLength: Long): Pair<Long, Long> {
        if (rangeHeader.isNullOrBlank()) return 0L to (totalLength - 1L)
        val raw = rangeHeader.removePrefix("bytes=").trim()
        val parts = raw.split('-')
        val start = parts[0].toLong()
        val end = parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.toLong() ?: (totalLength - 1L)
        return start to minOf(end, totalLength - 1L)
    }

    private fun fastRangeResponseBody(
        payload: ByteArray,
        start: Int,
        endInclusive: Int
    ): ResponseBody {
        val length = endInclusive - start + 1
        val source = object : Source {
            private var cursor = start
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (cursor > endInclusive) return -1L
                val toWrite = minOf(byteCount.toInt(), endInclusive - cursor + 1, 32_768)
                sink.write(payload, cursor, toWrite)
                cursor += toWrite
                return toWrite.toLong()
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        return object : ResponseBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = length.toLong()
            override fun source(): BufferedSource = source.buffer()
        }
    }

    private fun gatedRangeResponseBody(
        payload: ByteArray,
        start: Int,
        endInclusive: Int,
        pauseAfterBytes: Int,
        releaseLatch: CountDownLatch
    ): ResponseBody {
        val length = endInclusive - start + 1
        val source = object : Source {
            private var cursor = start
            private var waited = false
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (cursor > endInclusive) return -1L
                if (!waited && (cursor - start) >= pauseAfterBytes) {
                    waited = true
                    releaseLatch.await(5, TimeUnit.SECONDS)
                }
                val toWrite = minOf(byteCount.toInt(), endInclusive - cursor + 1, 16_384)
                sink.write(payload, cursor, toWrite)
                cursor += toWrite
                return toWrite.toLong()
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        return object : ResponseBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = length.toLong()
            override fun source(): BufferedSource = source.buffer()
        }
    }

    private fun throttledRangeResponseBody(
        payload: ByteArray,
        start: Int,
        endInclusive: Int,
        stepBytes: Int,
        stepDelayMs: Long,
        onBytesRead: (Int) -> Unit
    ): ResponseBody {
        val length = endInclusive - start + 1
        val source = object : Source {
            private var cursor = start
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (cursor > endInclusive) return -1L
                if (stepDelayMs > 0L) {
                    try {
                        Thread.sleep(stepDelayMs)
                    } catch (_: InterruptedException) {
                        throw IOException("Interrupted during simulated slow read")
                    }
                }
                val toWrite = minOf(byteCount.toInt(), endInclusive - cursor + 1, stepBytes)
                sink.write(payload, cursor, toWrite)
                cursor += toWrite
                onBytesRead(toWrite)
                return toWrite.toLong()
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        return object : ResponseBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = length.toLong()
            override fun source(): BufferedSource = source.buffer()
        }
    }

    private fun generateDeterministicPayload(size: Int): ByteArray {
        return ByteArray(size) { idx ->
            (((idx * 31) xor (idx ushr 7) xor 0xA5) and 0xFF).toByte()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    class FakeMediaStoreProvider : ContentProvider() {
        private val uriToFile = HashMap<Uri, File>()
        private val idCounter = AtomicInteger(0)

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = idCounter.incrementAndGet()
            val fileName = values?.getAsString(MediaStore.Downloads.DISPLAY_NAME) ?: "download_$id.bin"
            val outFile = File(exportDir, fileName)
            outFile.parentFile?.mkdirs()
            outFile.createNewFile()
            val itemUri = Uri.withAppendedPath(uri, id.toString())
            uriToFile[itemUri] = outFile
            return itemUri
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = uriToFile[uri] ?: throw IOException("Unknown fake MediaStore URI: $uri")
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            } else {
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null

        override fun getType(uri: Uri): String = "application/octet-stream"

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            val removed = uriToFile.remove(uri)
            return if (removed?.delete() == true) 1 else 0
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 1

        companion object {
            lateinit var exportDir: File
        }
    }
}
