package com.sdm.speeddownloadmanager.engine.hls

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.ConnectionLimitException
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.ExportedFileInfo
import com.sdm.speeddownloadmanager.engine.FileExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HlsAdaptiveRateLimitTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var bandwidthLimiter: BandwidthLimiter
    private lateinit var exportedDir: File
    private lateinit var fileExporter: FileExporter
    private lateinit var repository: DownloadRepository
    private lateinit var okHttpClient: OkHttpClient
    private var server: RateLimitedHlsLoopbackServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsRepository = SettingsRepository(context)
        runBlocking {
            settingsRepository.setSpeedLimitKBps(0)
            withTimeout(5_000L) {
                settingsRepository.settingsFlow.first { it.speedLimitKBps == 0 }
            }
        }
        bandwidthLimiter = BandwidthLimiter(settingsRepository)
        exportedDir = File(context.cacheDir, "hls_rate_limit_exports_${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
        fileExporter = FileExporter(
            settingsRepository = settingsRepository,
            mediaStoreExporterOverride = { _, tempFile, fileName, _, relativePath, category, targetSubdir ->
                val dest = File(exportedDir, fileName)
                tempFile.copyTo(dest, overwrite = true)
                ExportedFileInfo(
                    uriString = dest.toURI().toString(),
                    actualFileName = dest.name,
                    actualRelativePath = relativePath,
                    category = category,
                    targetSubdir = targetSubdir
                )
            }
        )
        repository = DownloadRepository(
            downloadDao = database.downloadDao(),
            appContext = context,
            fileExporter = fileExporter
        )
        okHttpClient = OkHttpClient.Builder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 32
                }
            )
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        runCatching { server?.close() }
        server = null
        runCatching { okHttpClient.dispatcher.executorService.shutdownNow() }
        runCatching { okHttpClient.connectionPool.evictAll() }
        runCatching { database.close() }
        runCatching { exportedDir.deleteRecursively() }
        runCatching { fileExporter.getTempDownloadsDir(context).deleteRecursively() }
    }

    @Test
    fun eightThreadHlsDownload_againstTwoSlotRateLimitedCdn_throttlesCooldownsAndProducesByteIntactOutput() = runBlocking {
        val segmentCount = 16
        val segmentPayloads = List(segmentCount) { idx ->
            ByteArray(4096) { offset -> ((idx * 31 + offset) and 0xFF).toByte() }
        }
        val expectedMergedBytes = ByteArrayOutputStream().apply {
            for (payload in segmentPayloads) write(payload)
        }.toByteArray()

        val playlistContent = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:3")
            appendLine("#EXT-X-TARGETDURATION:4")
            for (i in 0 until segmentCount) {
                appendLine("#EXTINF:4.0,")
                appendLine("seg_$i.ts")
            }
            appendLine("#EXT-X-ENDLIST")
        }.toByteArray(Charsets.UTF_8)

        val srv = RateLimitedHlsLoopbackServer(
            playlistBytes = playlistContent,
            segmentPayloads = segmentPayloads,
            maxConcurrentSegments = 2,
            retryAfterSeconds = 1,
            segmentServeDelayMs = 200L
        ).also { server = it }

        val taskId = repository.createTask(
            url = srv.url("/hls/index.m3u8"),
            customFileName = "strict_cdn_video.mp4",
            threadCount = 8,
            downloadType = DownloadType.HLS
        )
        registerAmpleDisk(fileExporter.getHlsTaskDir(context, taskId, createIfMissing = true))

        val concatenatingMuxer = object : HlsMuxer {
            override suspend fun mergeAndRemux(
                taskDir: File,
                initSegmentFile: File?,
                videoSegments: List<HlsLocalSegment>,
                audioInitSegmentFile: File?,
                audioSegments: List<HlsLocalSegment>,
                clipStartMs: Long?,
                clipEndMs: Long?,
                onProgress: ((Int) -> Unit)?
            ): HlsMuxResult {
                val out = File(taskDir, "merged_output.mp4")
                out.outputStream().use { fos ->
                    for (seg in videoSegments) {
                        fos.write(seg.file.readBytes())
                    }
                }
                onProgress?.invoke(100)
                return HlsMuxResult(
                    outputFile = out,
                    mimeType = "video/mp4",
                    fileExtension = "mp4",
                    usedFallback = false
                )
            }
        }

        val engine = HlsDownloadEngine(
            context = context,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            playlistParser = HlsPlaylistParser(okHttpClient),
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            segmentMuxer = concatenatingMuxer,
            clientProvider = { okHttpClient }
        )

        val startNs = System.nanoTime()
        engine.downloadTask(taskId)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

        val finished = repository.getTask(taskId)!!
        assertEquals("Download must complete cleanly after adaptive throttling", DownloadStatus.COMPLETED, finished.status)
        assertTrue(
            "Expected initial 8-thread burst to trigger at least one HTTP 429, got ${srv.rateLimitedCount.get()}",
            srv.rateLimitedCount.get() > 0
        )
        assertTrue(
            "Expected at least one Retry-After: 1s cooldown wait (elapsed=${elapsedMs}ms)",
            elapsedMs >= 900L
        )

        // Verify the steady-state tail settled to <= 2 concurrent requests with zero late 429s
        val events = srv.segmentEvents.toList()
        val tailEvents = events.takeLast(6)
        assertTrue(
            "Expected tail requests to settle cleanly with HTTP 200 after adaptive step-down, got $tailEvents",
            tailEvents.all { it.statusCode == 200 && it.inFlightAtArrival <= 2 }
        )

        // Verify 100% byte-intact exported output
        val exportedFile = File(exportedDir, finished.fileName)
        assertTrue("Exported file must exist at ${exportedFile.absolutePath}", exportedFile.exists())
        assertArrayEquals(
            "Exported HLS bytes must be 100% intact across all $segmentCount segments",
            expectedMergedBytes,
            exportedFile.readBytes()
        )
    }

    @Test
    fun adaptiveRateLimitController_retryAfterParsingStepDownRecoveryAndCancellation() = runBlocking {
        // 1. Retry-After parsing & clamping (1s..30s)
        assertEquals(1_000L, HlsDownloadEngine.parseRetryAfterMs("0"))
        assertEquals(1_000L, HlsDownloadEngine.parseRetryAfterMs("1"))
        assertEquals(5_000L, HlsDownloadEngine.parseRetryAfterMs(" 5 "))
        assertEquals(30_000L, HlsDownloadEngine.parseRetryAfterMs("120"))
        assertNull(HlsDownloadEngine.parseRetryAfterMs(null))
        assertNull(HlsDownloadEngine.parseRetryAfterMs("Wed, 21 Oct 2026 07:28:00 GMT"))

        // 2. Bounded exponential backoff progression (1.5s -> 3s -> 6s -> 10s, capped at 15s)
        assertEquals(1_500L, HlsDownloadEngine.computeRateLimitBackoffMs(1) { 0L })
        assertEquals(3_000L, HlsDownloadEngine.computeRateLimitBackoffMs(2) { 0L })
        assertEquals(6_000L, HlsDownloadEngine.computeRateLimitBackoffMs(3) { 0L })
        assertEquals(10_000L, HlsDownloadEngine.computeRateLimitBackoffMs(4) { 0L })
        assertEquals(15_000L, HlsDownloadEngine.computeRateLimitBackoffMs(5) { 0L })
        assertEquals(15_000L, HlsDownloadEngine.computeRateLimitBackoffMs(10) { it - 1L })

        // 3. Step-down 8 -> 4 -> 2 -> 1 with burst coalescing + conservative +1 recovery after 40 clean segments
        val fakeClockMs = AtomicLong(1_000L)
        val controller = HlsDownloadEngine.AdaptiveRateLimitController(
            maxThreads = 8,
            clockMs = { fakeClockMs.get() },
            jitterProvider = { 0L }
        )
        assertEquals(8, controller.currentLimit)

        // Episode 1: 8 -> 4, backoff 1500ms
        val backoff1 = controller.onRateLimited(retryAfterMs = null)
        assertEquals(1_500L, backoff1)
        assertEquals(4, controller.currentLimit)
        assertEquals(2_500L, controller.cooldownUntilMs.get())

        // Second 429 during the SAME cooldown window does NOT double-halve, but honors longer Retry-After
        fakeClockMs.set(1_050L)
        val backoffSameWave = controller.onRateLimited(retryAfterMs = 2_000L)
        assertEquals(2_000L, backoffSameWave)
        assertEquals(4, controller.currentLimit)
        assertEquals(3_050L, controller.cooldownUntilMs.get())

        // Episode 2 (after cooldown expires): 4 -> 2, backoff 3000ms
        fakeClockMs.set(3_100L)
        val backoff2 = controller.onRateLimited(retryAfterMs = null)
        assertEquals(3_000L, backoff2)
        assertEquals(2, controller.currentLimit)

        // Episode 3: 2 -> 1, backoff 6000ms
        fakeClockMs.set(6_200L)
        val backoff3 = controller.onRateLimited(retryAfterMs = null)
        assertEquals(6_000L, backoff3)
        assertEquals(1, controller.currentLimit)

        // Episode 4: floors at 1, backoff 10000ms
        fakeClockMs.set(12_300L)
        val backoff4 = controller.onRateLimited(retryAfterMs = null)
        assertEquals(10_000L, backoff4)
        assertEquals(1, controller.currentLimit)

        // Conservative +1 recovery only after 40 consecutive clean 2xx segments
        repeat(HlsDownloadEngine.RECOVERY_CLEAN_STREAK - 1) {
            controller.onSegmentSuccess()
        }
        assertEquals(1, controller.currentLimit)
        controller.onSegmentSuccess()
        assertEquals(2, controller.currentLimit)

        // 4. Cancellation immediately interrupts awaitCooldown() (responsive pause/cancel)
        val liveController = HlsDownloadEngine.AdaptiveRateLimitController(maxThreads = 4)
        liveController.onRateLimited(retryAfterMs = 10_000L)

        val cancelStartNs = System.nanoTime()
        val waitingJob = launch(Dispatchers.Default) {
            liveController.awaitCooldown()
        }
        delay(50L)
        waitingJob.cancel()
        waitingJob.join()
        val cancelElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStartNs)
        assertTrue(
            "Expected cooldown delay cancellation to return immediately (< 1000ms), took ${cancelElapsedMs}ms",
            cancelElapsedMs < 1_000L
        )

        // 5. Cancellation while queued for a concurrency permit does not leak permits
        val gateController = HlsDownloadEngine.AdaptiveRateLimitController(maxThreads = 1)
        gateController.acquirePermit()
        val waiterDeferred = async(Dispatchers.Default) {
            try {
                gateController.acquirePermit()
                false
            } catch (_: CancellationException) {
                true
            }
        }
        delay(40L)
        waiterDeferred.cancel()
        gateController.releasePermit()
        // Must still be able to acquire the single permit immediately after waiter cancellation
        gateController.acquirePermit()
        gateController.releasePermit()
    }

    @Test
    fun permanentHttp429_exhaustsDedicatedRetryBudgetAndFailsWithRateLimitError() = runBlocking {
        val segmentPayloads = listOf("ONLY_SEGMENT".toByteArray())
        val playlistContent = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.0,
            seg_0.ts
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val srv = RateLimitedHlsLoopbackServer(
            playlistBytes = playlistContent,
            segmentPayloads = segmentPayloads,
            maxConcurrentSegments = 0, // Always return HTTP 429
            retryAfterSeconds = 1,
            segmentServeDelayMs = 0L
        ).also { server = it }

        val taskId = repository.createTask(
            url = srv.url("/hls/index.m3u8"),
            customFileName = "permanently_blocked.mp4",
            threadCount = 1,
            downloadType = DownloadType.HLS
        )
        registerAmpleDisk(fileExporter.getHlsTaskDir(context, taskId, createIfMissing = true))

        val engine = HlsDownloadEngine(
            context = context,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            playlistParser = HlsPlaylistParser(okHttpClient),
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            clientProvider = { okHttpClient }
        )

        try {
            engine.downloadTask(taskId)
            fail("Expected permanent HTTP 429 to fail with ConnectionLimitException")
        } catch (e: ConnectionLimitException) {
            assertTrue(
                "Expected user-facing HTTP 429 message, got: ${e.message}",
                e.message.orEmpty().contains("429")
            )
        }

        // 1 initial attempt + MAX_RATE_LIMIT_RETRIES (8) retries = 9 total 429 responses
        assertEquals(
            HlsDownloadEngine.MAX_RATE_LIMIT_RETRIES + 1,
            srv.rateLimitedCount.get()
        )
        val failedTask = repository.getTask(taskId)!!
        assertEquals(DownloadStatus.FAILED, failedTask.status)
        assertTrue(failedTask.errorMessage.orEmpty().contains("429"))
    }

    private fun registerAmpleDisk(dir: File) {
        dir.mkdirs()
        ShadowStatFs.registerStats(dir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        ShadowStatFs.registerStats(context.cacheDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        ShadowStatFs.registerStats(context.filesDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
    }

    private data class SegmentRequestEvent(
        val path: String,
        val statusCode: Int,
        val inFlightAtArrival: Int,
        val timestampMs: Long
    )

    private class RateLimitedHlsLoopbackServer(
        private val playlistBytes: ByteArray,
        private val segmentPayloads: List<ByteArray>,
        private val maxConcurrentSegments: Int,
        private val retryAfterSeconds: Int,
        private val segmentServeDelayMs: Long
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val executor: ExecutorService = Executors.newCachedThreadPool()
        private val inFlightSegments = AtomicInteger(0)

        val rateLimitedCount = AtomicInteger(0)
        val segmentEvents = CopyOnWriteArrayList<SegmentRequestEvent>()

        init {
            executor.submit {
                while (running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    executor.submit { handleClient(client) }
                }
            }
        }

        fun url(path: String): String = "http://127.0.0.1:${socket.localPort}$path"

        private fun handleClient(client: Socket) {
            client.use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return
                while (true) {
                    val line = reader.readLine()
                    if (line.isNullOrEmpty()) break
                }

                val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?').orEmpty()
                val out = sock.getOutputStream()

                if (path == "/hls/index.m3u8") {
                    writeResponse(out, 200, "OK", "application/vnd.apple.mpegurl", playlistBytes)
                    return
                }

                val segMatch = Regex("^/hls/seg_(\\d+)\\.ts$").matchEntire(path)
                val segIndex = segMatch?.groupValues?.get(1)?.toIntOrNull()
                if (segIndex == null || segIndex !in segmentPayloads.indices) {
                    writeResponse(out, 404, "Not Found", "text/plain", "Not Found".toByteArray())
                    return
                }

                val currentInFlight = inFlightSegments.incrementAndGet()
                try {
                    val nowMs = System.nanoTime() / 1_000_000L
                    if (currentInFlight > maxConcurrentSegments) {
                        rateLimitedCount.incrementAndGet()
                        segmentEvents.add(SegmentRequestEvent(path, 429, currentInFlight, nowMs))
                        writeResponse(
                            out = out,
                            statusCode = 429,
                            reason = "Too Many Requests",
                            contentType = "text/plain",
                            body = ByteArray(0),
                            extraHeaders = mapOf("Retry-After" to retryAfterSeconds.toString())
                        )
                        return
                    }

                    if (segmentServeDelayMs > 0L) {
                        Thread.sleep(segmentServeDelayMs)
                    }
                    segmentEvents.add(SegmentRequestEvent(path, 200, currentInFlight, nowMs))
                    writeResponse(out, 200, "OK", "video/mp2t", segmentPayloads[segIndex])
                } finally {
                    inFlightSegments.decrementAndGet()
                }
            }
        }

        private fun writeResponse(
            out: java.io.OutputStream,
            statusCode: Int,
            reason: String,
            contentType: String,
            body: ByteArray,
            extraHeaders: Map<String, String> = emptyMap()
        ) {
            val header = buildString {
                append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
                append("Content-Type: ").append(contentType).append("\r\n")
                append("Content-Length: ").append(body.size).append("\r\n")
                for ((k, v) in extraHeaders) {
                    append(k).append(": ").append(v).append("\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            out.write(header.toByteArray(Charsets.ISO_8859_1))
            if (body.isNotEmpty()) {
                out.write(body)
            }
            out.flush()
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            executor.shutdownNow()
        }
    }
}
