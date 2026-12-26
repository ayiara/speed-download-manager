package com.sdm.speeddownloadmanager.engine.hls

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.ExportedFileInfo
import com.sdm.speeddownloadmanager.engine.FileExporter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reproduces the mid-stream HLS failure reported on `dev/v1.3.0`:
 *
 * A long playlist (here 24 segments) is fetched once and its signed segment URLs are then
 * issued in bulk. After the first few segments the CDN rotates the signature, so every remaining
 * segment answers **HTTP 403**. Previously `validateHttpResponse()` threw
 * `NonRetryableDownloadException` and the whole task died at the first rejected segment with
 * *"Download link expired or access denied"*.
 *
 * The test asserts that the engine instead:
 *  1. re-resolves the media playlist from the source URL,
 *  2. rebinds the still-pending segments to the fresh signed URLs, and
 *  3. finishes the download byte-intact — while never restarting the already-completed portion.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HlsMidStreamExpiryRecoveryTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var bandwidthLimiter: BandwidthLimiter
    private lateinit var exportedDir: File
    private lateinit var fileExporter: FileExporter
    private lateinit var repository: DownloadRepository
    private lateinit var okHttpClient: OkHttpClient
    private var server: SigRotatingHlsServer? = null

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
        exportedDir = File(context.cacheDir, "hls_midstream_exports_${System.nanoTime()}").apply {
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
    fun midStreamHttp403_triggersPlaylistRefetchAndRebind_completingByteIntact() = runBlocking {
        val segmentCount = 24
        // The CDN starts refusing the original signature after this many served segments.
        val rotateAfterSegments = 5

        val segmentPayloads = List(segmentCount) { idx ->
            ByteArray(2048) { offset -> ((idx * 17 + offset) and 0xFF).toByte() }
        }
        val expectedMergedBytes = ByteArrayOutputStream().apply {
            for (payload in segmentPayloads) write(payload)
        }.toByteArray()

        val srv = SigRotatingHlsServer(
            segmentPayloads = segmentPayloads,
            rotateSignatureAfterSegments = rotateAfterSegments
        ).also { server = it }

        val taskId = repository.createTask(
            url = srv.playlistUrl,
            customFileName = "midstream_expiry.mp4",
            threadCount = 4,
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

        engine.downloadTask(taskId)

        val finished = repository.getTask(taskId)!!
        assertEquals(
            "Download must complete after recovering from a mid-stream HTTP 403",
            DownloadStatus.COMPLETED,
            finished.status
        )

        // 1. The CDN actually refused some segments (otherwise the test proves nothing).
        assertTrue(
            "Expected the CDN to answer HTTP 403 for stale signed segment URLs, " +
                "got ${srv.staleRefusalCount.get()} refusals",
            srv.staleRefusalCount.get() > 0
        )

        // 2. The engine re-fetched the media playlist instead of failing the task.
        assertTrue(
            "Expected at least one playlist re-resolve (fetches=${srv.playlistFetchCount.get()})",
            srv.playlistFetchCount.get() >= 2
        )

        // 3. The refreshed playlist carried a rotated signature.
        assertTrue(
            "Expected the server to hand out a rotated signature",
            srv.signatureRotations.get() > 0
        )

        // 4. Completed segments were never re-downloaded (no restart from zero).
        val servedSegmentPaths = srv.servedSegmentPaths.toList()
        val duplicates = servedSegmentPaths
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
        assertTrue(
            "Already-completed segments must not be re-downloaded after a rebind, got $duplicates",
            duplicates.isEmpty()
        )

        // 5. Output is byte-identical across the whole playlist.
        val exportedFile = File(exportedDir, finished.fileName)
        assertTrue("Exported file must exist at ${exportedFile.absolutePath}", exportedFile.exists())
        assertArrayEquals(
            "Exported HLS bytes must be 100% intact across all $segmentCount segments",
            expectedMergedBytes,
            exportedFile.readBytes()
        )
    }

    @Test
    fun midStreamHttp403_thatPersistsBeyondRecoveryBudget_failsWithLinkExpiredMessage() = runBlocking {
        val segmentPayloads = List(6) { idx ->
            ByteArray(1024) { offset -> ((idx * 13 + offset) and 0xFF).toByte() }
        }

        // The server refuses every segment forever: no amount of playlist re-resolution helps.
        val srv = SigRotatingHlsServer(
            segmentPayloads = segmentPayloads,
            rotateSignatureAfterSegments = 0,
            permanentlyRefuseSegments = true
        ).also { server = it }

        val taskId = repository.createTask(
            url = srv.playlistUrl,
            customFileName = "permanently_expired.mp4",
            threadCount = 2,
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
            segmentMuxer = object : HlsMuxer {
                override suspend fun mergeAndRemux(
                    taskDir: File,
                    initSegmentFile: File?,
                    videoSegments: List<HlsLocalSegment>,
                    audioInitSegmentFile: File?,
                    audioSegments: List<HlsLocalSegment>,
                    clipStartMs: Long?,
                    clipEndMs: Long?,
                    onProgress: ((Int) -> Unit)?
                ): HlsMuxResult = throw AssertionError("Must not merge a failed download")
            },
            clientProvider = { okHttpClient }
        )

        var failureMessage: String? = null
        try {
            engine.downloadTask(taskId)
        } catch (e: Throwable) {
            failureMessage = e.message
        }

        assertTrue(
            "A permanently refused link must still fail the task, not hang or succeed",
            failureMessage != null
        )
        val failedTask = repository.getTask(taskId)!!
        assertEquals(DownloadStatus.FAILED, failedTask.status)

        // Bounded recovery: the re-resolve must be capped, never an infinite loop.
        assertTrue(
            "Playlist re-resolve must be bounded, got ${srv.playlistFetchCount.get()} fetches",
            srv.playlistFetchCount.get() <= HlsDownloadEngine.MAX_SEGMENT_EXPIRY_RECOVERIES + 2
        )
    }

    private fun registerAmpleDisk(dir: File) {
        dir.mkdirs()
        ShadowStatFs.registerStats(dir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        ShadowStatFs.registerStats(context.cacheDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        ShadowStatFs.registerStats(context.filesDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
    }

    /**
     * Loopback HLS CDN that rotates its segment URL signature mid-stream.
     *
     * - `/hls/index.m3u8` serves the current signature generation's segment paths.
     * - `/hls/seg_<n>.ts?sig=<gen>` only answers 200 when `<gen>` is the *current* generation.
     *   Any stale generation answers **HTTP 403**, exactly like a real expiring CDN.
     * - Each playlist fetch bumps the generation, so re-resolving the playlist recovers the task.
     */
    private class SigRotatingHlsServer(
        private val segmentPayloads: List<ByteArray>,
        private val rotateSignatureAfterSegments: Int,
        private val permanentlyRefuseSegments: Boolean = false
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val executor: ExecutorService = Executors.newCachedThreadPool()

        private val generation = AtomicInteger(1)
        private val servedCount = AtomicInteger(0)
        @Volatile
        private var cdnRotatedAway = false

        val playlistFetchCount = AtomicInteger(0)
        val staleRefusalCount = AtomicInteger(0)
        val signatureRotations = AtomicInteger(0)
        val servedSegmentPaths = CopyOnWriteArrayList<String>()

        val playlistUrl: String
            get() = "http://127.0.0.1:${socket.localPort}/hls/index.m3u8"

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

        private fun handleClient(client: Socket) {
            client.use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return
                while (true) {
                    val line = reader.readLine()
                    if (line.isNullOrEmpty()) break
                }

                val target = requestLine.split(' ').getOrElse(1) { "/" }
                val path = target.substringBefore('?')
                val query = target.substringAfter('?', "")
                val out = sock.getOutputStream()

                if (path == "/hls/index.m3u8") {
                    servePlaylist(out)
                    return
                }

                val segMatch = Regex("^/hls/seg_(\\d+)\\.ts$").matchEntire(path)
                val segIndex = segMatch?.groupValues?.get(1)?.toIntOrNull()
                if (segIndex == null || segIndex !in segmentPayloads.indices) {
                    writeResponse(out, 404, "Not Found", "text/plain", "Not Found".toByteArray())
                    return
                }

                val requestedGeneration = Regex("(?:^|&)sig=(\\d+)")
                    .find(query)
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull()
                    ?: -1

                // Permanently-refusing mode: every segment is refused regardless of signature.
                if (permanentlyRefuseSegments) {
                    staleRefusalCount.incrementAndGet()
                    writeResponse(out, 403, "Forbidden", "text/plain", ByteArray(0))
                    return
                }

                // The signature is only valid if it matches the live generation. A real CDN
                // rotates the signature *once* (the playlist's previously issued URLs stop being
                // accepted) and then accepts the freshly issued ones. `cdnRotatedAway` models
                // that single rotation: after it fires, only the new generation is accepted.
                val served = servedCount.incrementAndGet()
                if (!cdnRotatedAway && served > rotateSignatureAfterSegments) {
                    cdnRotatedAway = true
                    // Invalidate every signature issued so far, forcing a playlist re-fetch.
                    generation.incrementAndGet()
                    signatureRotations.incrementAndGet()
                }
                val signatureIsStale = requestedGeneration != generation.get()
                if (signatureIsStale) {
                    staleRefusalCount.incrementAndGet()
                    writeResponse(out, 403, "Forbidden", "text/plain", ByteArray(0))
                    return
                }

                servedSegmentPaths.add(path)
                writeResponse(out, 200, "OK", "video/mp2t", segmentPayloads[segIndex])
            }
        }

        private fun servePlaylist(out: OutputStream) {
            // The playlist always advertises the *current* generation's signature, so a
            // re-fetch after the CDN rotated returns usable URLs again.
            playlistFetchCount.incrementAndGet()
            val gen = generation.get()

            val body = buildString {
                appendLine("#EXTM3U")
                appendLine("#EXT-X-VERSION:3")
                appendLine("#EXT-X-TARGETDURATION:4")
                for (i in segmentPayloads.indices) {
                    appendLine("#EXTINF:4.0,")
                    appendLine("seg_$i.ts?sig=$gen")
                }
                appendLine("#EXT-X-ENDLIST")
            }.toByteArray(Charsets.UTF_8)

            writeResponse(out, 200, "OK", "application/vnd.apple.mpegurl", body)
        }

        private fun writeResponse(
            out: OutputStream,
            statusCode: Int,
            reason: String,
            contentType: String,
            body: ByteArray
        ) {
            val header = buildString {
                append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
                append("Content-Type: ").append(contentType).append("\r\n")
                append("Content-Length: ").append(body.size).append("\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(header.toByteArray(Charsets.ISO_8859_1))
            if (body.isNotEmpty()) out.write(body)
            out.flush()
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            executor.shutdownNow()
        }
    }
}
