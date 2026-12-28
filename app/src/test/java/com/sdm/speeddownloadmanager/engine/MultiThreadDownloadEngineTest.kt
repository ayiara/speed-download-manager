package com.sdm.speeddownloadmanager.engine

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpStreamFallback
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpStreamFallbackExhaustedException
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpStreamFallbackProgress
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpStreamFallbackResult
import com.sdm.speeddownloadmanager.engine.muxer.MuxContainer
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamRequest
import com.sdm.speeddownloadmanager.engine.muxer.StreamSourceSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import java.net.InetAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MultiThreadDownloadEngineTest {

    private lateinit var exportedFilesDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        exportedFilesDir = File(context.cacheDir, "fake_mediastore_exports").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeMediaStoreProvider.exportDir = exportedFilesDir
        Robolectric.setupContentProvider(FakeMediaStoreProvider::class.java, MediaStore.AUTHORITY)
    }

    @Test
    fun nonRangeRetry_knownSize_resetsOffsetToZeroAndProducesIntactBytes() = runBlocking {
        val payload = ByteArray(100_000) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val partialDropBytes = 42_000
        val downloadAttempt = AtomicInteger(0)
        val sawRangeOnDownload = mutableListOf<String?>()

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val rangeHeader = req.header("Range")
                if (req.method.equals("HEAD", ignoreCase = true) || rangeHeader == "bytes=0-0") {
                    // Server reports Content-Length but does NOT support HTTP Range (returns 200)
                    return@Interceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Length", payload.size.toString())
                        .header("Content-Type", "application/octet-stream")
                        .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }

                sawRangeOnDownload.add(rangeHeader)
                val currentAttempt = downloadAttempt.incrementAndGet()
                val body = if (currentAttempt == 1) {
                    failingResponseBody(
                        prefixBytes = payload.copyOfRange(0, partialDropBytes),
                        declaredLength = payload.size.toLong()
                    )
                } else {
                    payload.toResponseBody("application/octet-stream".toMediaType())
                }

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", payload.size.toString())
                    .header("Content-Type", "application/octet-stream")
                    .body(body)
                    .build()
            })
            .build()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)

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
                url = "https://files.example.org/non-range-known.bin",
                customFileName = "non-range-known.bin",
                threadCount = 4
            )

            engine.downloadTask(taskId)

            assertEquals("Expected exactly 2 download GET attempts (1 fail + 1 retry)", 2, downloadAttempt.get())
            assertTrue("Non-Range download must never send Range header on retry", sawRangeOnDownload.all { it == null })

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertFalse(completedTask.supportsRange)
            assertEquals(payload.size.toLong(), completedTask.downloadedBytes)
            assertEquals(payload.size.toLong(), completedTask.totalBytes)

            val exportedFile = File(exportedFilesDir, completedTask.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            val actualBytes = exportedFile.readBytes()
            assertEquals("Exported size must match payload exactly", payload.size, actualBytes.size)
            assertArrayEquals("Exported content must be 100% intact without offset corruption", payload, actualBytes)
        } finally {
            db.close()
        }
    }

    @Test
    fun nonRangeRetry_unknownSize_truncatesStaleBytesAndProducesIntactContent() = runBlocking {
        // Attempt 1 writes 64 KB then drops; attempt 2 returns the true 48 KB stream without Content-Length.
        // Without raf.setLength(0L), the file would remain 64 KB with 16 KB of stale garbage at the tail!
        val staleAttemptBytes = ByteArray(64_000) { 0x5A.toByte() }
        val finalPayload = ByteArray(48_000) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
        val downloadAttempt = AtomicInteger(0)

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val rangeHeader = req.header("Range")
                if (req.method.equals("HEAD", ignoreCase = true) || rangeHeader == "bytes=0-0") {
                    // Server omits Content-Length and does not support Range
                    return@Interceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "application/octet-stream")
                        .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }

                assertNull("Unknown-size non-Range download should not send Range header", rangeHeader)
                val currentAttempt = downloadAttempt.incrementAndGet()
                val body = if (currentAttempt == 1) {
                    failingResponseBody(
                        prefixBytes = staleAttemptBytes,
                        declaredLength = -1L
                    )
                } else {
                    streamingResponseBody(finalPayload)
                }

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/octet-stream")
                    .body(body)
                    .build()
            })
            .build()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)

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
                url = "https://files.example.org/non-range-unknown.bin",
                customFileName = "non-range-unknown.bin",
                threadCount = 4
            )

            engine.downloadTask(taskId)

            assertEquals("Expected 2 download attempts", 2, downloadAttempt.get())

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertEquals(finalPayload.size.toLong(), completedTask.downloadedBytes)
            assertEquals(finalPayload.size.toLong(), completedTask.totalBytes)

            val exportedFile = File(exportedFilesDir, completedTask.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            val actualBytes = exportedFile.readBytes()
            assertEquals("Unknown-size retry must truncate stale tail bytes", finalPayload.size, actualBytes.size)
            assertArrayEquals("Exported unknown-size content must match 100%", finalPayload, actualBytes)
        } finally {
            db.close()
        }
    }

    @Test
    fun mockWebServer_strictTikTokHeaders_forwardsCookieUserAgentRefererAndFallsBackFrom403ProbeAndRange() = runBlocking {
        val payload = ByteArray(128_000) { idx -> ((idx * 29 + 11) and 0xFF).toByte() }
        val expectedCookie = "tt_chain_token=tok_xyz; ttwid=tw_123"
        val expectedReferer = "https://www.tiktok.com/"
        val expectedUserAgent = "Mozilla/5.0 TikTokStrict/1.0"
        val recordedMethods = CopyOnWriteArrayList<String>()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cookie = request.getHeader("Cookie")
                val referer = request.getHeader("Referer")
                val ua = request.getHeader("User-Agent")
                if (cookie != expectedCookie || referer != expectedReferer || ua != expectedUserAgent) {
                    return MockResponse().setResponseCode(403).setBody("Missing TikTok session headers")
                }

                val range = request.getHeader("Range")
                recordedMethods.add("${request.method}:${range ?: "NO_RANGE"}")

                // Simulate CDN that rejects HEAD and rejects Range requests with 403,
                // while plain GET with full headers succeeds with 200 OK.
                if (request.method.equals("HEAD", ignoreCase = true)) {
                    // A real HEAD response never carries a body; sending one would desync
                    // the keep-alive connection for the following request.
                    return MockResponse().setResponseCode(403)
                }
                if (range != null) {
                    return MockResponse().setResponseCode(403).setBody("Range forbidden")
                }

                val bodyBuffer = Buffer().write(payload)
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", payload.size.toString())
                    .setHeader("Content-Type", "video/mp4")
                    .setBody(bodyBuffer)
            }
        }
        server.start()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val client = OkHttpClient.Builder().build()
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            )

            val taskId = repository.createTask(
                url = server.url("/video/tiktok.mp4").toString(),
                customFileName = "tiktok_clip.mp4",
                threadCount = 4,
                cookie = expectedCookie,
                referer = expectedReferer,
                userAgent = expectedUserAgent
            )

            engine.downloadTask(taskId)

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertEquals(payload.size.toLong(), completedTask.downloadedBytes)
            assertTrue("Should have attempted HEAD then Range probe then plain GET", recordedMethods.any { it == "GET:NO_RANGE" })

            val exportedFile = File(exportedFilesDir, completedTask.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            assertArrayEquals(payload, exportedFile.readBytes())
        } finally {
            server.shutdown()
            db.close()
        }
    }

    @Test
    fun mockWebServer_multiThreadRange403Fallback_andPairedStreamCoordinatorStrictHeaders() = runBlocking {
        // > MIN_MULTITHREAD_BYTES so the paired-stream coordinator really enters its
        // multi-thread Range path and has to fall back to a single non-Range GET.
        val videoPayload = ByteArray(1_200_000) { idx -> ((idx * 7 + 1) and 0xFF).toByte() }
        val audioPayload = ByteArray(40_000) { idx -> ((idx * 13 + 5) and 0xFF).toByte() }
        val expectedCookie = "tt_chain_token=pair_tok"
        val expectedReferer = "https://www.tiktok.com/"
        val expectedUserAgent = "Mozilla/5.0 PairedStrict/1.0"
        val rejectedHeaders = CopyOnWriteArrayList<String>()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cookie = request.getHeader("Cookie")
                val referer = request.getHeader("Referer")
                val ua = request.getHeader("User-Agent")
                if (cookie != expectedCookie || referer != expectedReferer || ua != expectedUserAgent) {
                    rejectedHeaders.add("${request.path} cookie=$cookie referer=$referer ua=$ua")
                    return MockResponse().setResponseCode(403).setBody("Forbidden")
                }

                val path = request.path ?: "/"
                val payload = when {
                    path.startsWith("/video") -> videoPayload
                    path.startsWith("/audio") -> audioPayload
                    else -> return MockResponse().setResponseCode(404)
                }

                if (request.method.equals("HEAD", ignoreCase = true)) {
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Length", payload.size.toString())
                        .setHeader("Accept-Ranges", "bytes")
                }

                // Reject Range splits with 403 to exercise multi-thread Range 403 -> single-stream GET fallback
                if (request.getHeader("Range") != null) {
                    return MockResponse().setResponseCode(403).setBody("Range blocked")
                }

                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", payload.size.toString())
                    .setBody(Buffer().write(payload))
            }
        }
        server.start()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)
            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val client = OkHttpClient.Builder().build()

            // 1. MultiThreadDownloadEngine with HEAD advertising Accept-Ranges: bytes, then GET Range returning 403
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            ).apply {
                minMultithreadBytes = 1_024L
                rampUpIntervalMs = 5L
            }

            val directTaskId = repository.createTask(
                url = server.url("/video.mp4").toString(),
                customFileName = "range_fallback.mp4",
                threadCount = 4,
                cookie = expectedCookie,
                referer = expectedReferer,
                userAgent = expectedUserAgent
            )
            engine.downloadTask(directTaskId)
            val completedDirect = repository.getTask(directTaskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedDirect.status)
            assertArrayEquals(videoPayload, File(exportedFilesDir, completedDirect.fileName).readBytes())

            // 2. PairedStreamDownloadCoordinator sends exact headers on both video & audio and falls back cleanly
            val coordinator = PairedStreamDownloadCoordinator(
                context = context,
                okHttpClient = client,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                muxer = { videoFile, audioFile, outputFile, _ ->
                    outputFile.writeBytes(videoFile.readBytes() + audioFile.readBytes())
                    Result.success(outputFile)
                },
                containerInspector = { _, _ -> MuxContainer.MP4 }
            )

            val pairedResult = coordinator.downloadAndMux(
                PairedStreamRequest(
                    videoSpec = StreamSourceSpec(
                        url = server.url("/video.mp4").toString(),
                        mimeType = "video/avc",
                        expectedBytes = videoPayload.size.toLong(),
                        cookie = expectedCookie,
                        referer = expectedReferer,
                        userAgent = expectedUserAgent
                    ),
                    audioSpec = StreamSourceSpec(
                        url = server.url("/audio.m4a").toString(),
                        mimeType = "audio/mp4a-latm",
                        expectedBytes = audioPayload.size.toLong(),
                        cookie = expectedCookie,
                        referer = expectedReferer,
                        userAgent = expectedUserAgent
                    ),
                    outputBaseFileName = "paired_strict_test",
                    threadCount = 4
                )
            )
            assertTrue("Paired coordinator should succeed: ${pairedResult.exceptionOrNull()}", pairedResult.isSuccess)
            assertTrue("No request should ever lack exact headers: $rejectedHeaders", rejectedHeaders.isEmpty())
            assertEquals(
                (videoPayload.size + audioPayload.size).toLong(),
                pairedResult.getOrThrow().outputBytes
            )
        } finally {
            server.shutdown()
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
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        if (publicDownloads != null) {
            ShadowStatFs.registerStats(publicDownloads.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        }
    }

    private fun failingResponseBody(
        prefixBytes: ByteArray,
        declaredLength: Long
    ): ResponseBody {
        val source = object : Source {
            private var offset = 0
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (offset < prefixBytes.size) {
                    val toWrite = minOf(byteCount.toInt(), prefixBytes.size - offset, 8_192)
                    sink.write(prefixBytes, offset, toWrite)
                    offset += toWrite
                    return toWrite.toLong()
                }
                throw IOException("Simulated mid-stream network drop after $offset bytes")
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        return object : ResponseBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = declaredLength
            override fun source(): BufferedSource = source.buffer()
        }
    }

    @Test
    fun tiktokCdnDownload_skipsHeadProbe_preservesSessionHeadersAcrossRedirects_andFallsBackToSingleStreamGetOnRange403() = runBlocking {
        val payload = ByteArray(96_000) { idx -> ((idx * 19 + 5) and 0xFF).toByte() }
        val recordedMethods = CopyOnWriteArrayList<String>()
        val redirectedHeaders = CopyOnWriteArrayList<Map<String, String>>()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recordedMethods.add(request.method ?: "")
                val path = request.path.orEmpty()
                val hostHeader = request.getHeader("Host").orEmpty()
                if (path == "/video/tos/entry.mp4") {
                    // Simulate TikTok CDN redirecting from v16-webapp-prime.tiktok.com -> v16m-default.tiktokcdn-us.com
                    return MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "http://v16m-default.tiktokcdn-us.com:${server.port}/video/tos/final.mp4")
                }
                if (path == "/video/tos/final.mp4") {
                    val hdrMap = LinkedHashMap<String, String>()
                    request.getHeader("Cookie")?.let { hdrMap["cookie"] = it }
                    request.getHeader("Referer")?.let { hdrMap["referer"] = it }
                    request.getHeader("User-Agent")?.let { hdrMap["user-agent"] = it }
                    hdrMap["host"] = hostHeader
                    redirectedHeaders.add(hdrMap)

                    // Simulate TikTok edge denying Range requests with 403 while allowing plain single-stream GET
                    if (request.getHeader("Range") != null) {
                        return MockResponse().setResponseCode(403)
                    }
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "video/mp4")
                        .addHeader("Content-Length", payload.size.toString())
                        .setBody(Buffer().write(payload))
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start(InetAddress.getLoopbackAddress(), 0)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val loopbackDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getLoopbackAddress())
            }
            val client = OkHttpClient.Builder()
                .dns(loopbackDns)
                .followRedirects(true)
                .followSslRedirects(true)
                .addNetworkInterceptor(CrossDomainCookieStripInterceptor())
                .build()

            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)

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
                url = "http://v16-webapp-prime.tiktok.com:${server.port}/video/tos/entry.mp4",
                customFileName = "tiktok_redirect_clip.mp4",
                threadCount = 4,
                cookie = "tt_chain_token=chain_1; ttwid=ttwid_2",
                referer = "https://www.tiktok.com/",
                userAgent = "Mozilla/5.0 TikTokUnit/1.0",
                sourcePageUrl = "https://vt.tiktok.com/ZSGHNKEUk/"
            )

            engine.downloadTask(taskId)

            assertFalse(
                "TikTok CDN probe MUST skip HEAD requests (saw: $recordedMethods)",
                recordedMethods.any { it.equals("HEAD", ignoreCase = true) }
            )
            assertTrue("Expected redirected requests on tiktokcdn-us.com", redirectedHeaders.isNotEmpty())
            for (hdrs in redirectedHeaders) {
                assertEquals(
                    "Cookie must be preserved across TikTok CDN redirect",
                    "tt_chain_token=chain_1; ttwid=ttwid_2",
                    hdrs["cookie"]
                )
                assertEquals("https://www.tiktok.com/", hdrs["referer"])
                assertEquals("Mozilla/5.0 TikTokUnit/1.0", hdrs["user-agent"])
            }

            val completed = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completed.status)
            assertFalse("Single-stream fallback must mark supportsRange=false", completed.supportsRange)
            assertEquals(payload.size.toLong(), completed.downloadedBytes)

            val exportedFile = File(exportedFilesDir, completed.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            assertArrayEquals(payload, exportedFile.readBytes())
        } finally {
            server.shutdown()
            db.close()
        }
    }

    @Test
    fun tiktokInitial403AtZeroBytes_fallsBackOnceToWarmYtDlpWorkerStream_withProgressUpdates() = runBlocking {
        val payload = ByteArray(80_000) { idx -> ((idx * 13 + 11) and 0xFF).toByte() }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(403)
        }
        server.start(InetAddress.getLoopbackAddress(), 0)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val loopbackDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getLoopbackAddress())
            }
            val client = OkHttpClient.Builder()
                .dns(loopbackDns)
                .build()

            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )

            val fallbackCalls = AtomicInteger(0)
            val capturedSourceUrls = CopyOnWriteArrayList<String>()
            val fallback = YtDlpStreamFallback { sourcePageUrl, outputFile, _, onProgress ->
                fallbackCalls.incrementAndGet()
                capturedSourceUrls.add(sourcePageUrl)
                val half = payload.size / 2
                outputFile.outputStream().use { out ->
                    out.write(payload, 0, half)
                    onProgress(
                        YtDlpStreamFallbackProgress(
                            downloadedBytes = half.toLong(),
                            totalBytes = payload.size.toLong(),
                            speedBytesPerSec = 500_000L
                        )
                    )
                    out.write(payload, half, payload.size - half)
                    onProgress(
                        YtDlpStreamFallbackProgress(
                            downloadedBytes = payload.size.toLong(),
                            totalBytes = payload.size.toLong(),
                            speedBytesPerSec = 800_000L
                        )
                    )
                }
                Result.success(
                    YtDlpStreamFallbackResult(
                        downloadedBytes = payload.size.toLong(),
                        totalBytes = payload.size.toLong(),
                        mimeType = "video/mp4"
                    )
                )
            }

            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { fallback }
            )

            val taskId = repository.createTask(
                url = "http://v16-webapp-prime.tiktok.com:${server.port}/video/tos/blocked.mp4",
                customFileName = "tiktok_fallback_clip.mp4",
                threadCount = 4,
                referer = "https://www.tiktok.com/",
                sourcePageUrl = "https://vt.tiktok.com/ZSGHNKEUk/"
            )

            val snapshots = CopyOnWriteArrayList<DownloadProgressSnapshot>()
            engine.downloadTask(taskId) { snapshots.add(it) }

            assertEquals("Warm yt-dlp fallback must run exactly once", 1, fallbackCalls.get())
            assertEquals(listOf("https://vt.tiktok.com/ZSGHNKEUk/"), capturedSourceUrls)
            assertTrue("Expected progress snapshots from warm worker", snapshots.size >= 2)
            assertEquals(payload.size.toLong(), snapshots.last().downloadedBytes)
            assertEquals(payload.size.toLong(), snapshots.last().totalBytes)

            val completed = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completed.status)
            assertEquals(payload.size.toLong(), completed.downloadedBytes)
            val exported = File(exportedFilesDir, completed.fileName)
            assertTrue("Exported file must exist", exported.exists())
            assertArrayEquals(payload, exported.readBytes())
        } finally {
            server.shutdown()
            db.close()
        }
    }

    @Test
    fun tiktokInitial403AtZeroBytes_fallbackFailure_isSingleAttemptAndThrowsExhausted() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(403)
        }
        server.start(InetAddress.getLoopbackAddress(), 0)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val loopbackDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getLoopbackAddress())
            }
            val client = OkHttpClient.Builder().dns(loopbackDns).build()
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), context, fileExporter)

            val fallbackCalls = AtomicInteger(0)
            var capturedTempFile: File? = null
            val fallback = YtDlpStreamFallback { _, outputFile, _, _ ->
                fallbackCalls.incrementAndGet()
                capturedTempFile = outputFile
                outputFile.writeBytes(ByteArray(128))
                Result.failure(IOException("Private TikTok video"))
            }

            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { fallback }
            )

            val taskId = repository.createTask(
                url = "http://v16-webapp-prime.tiktok.com:${server.port}/video/tos/private.mp4",
                customFileName = "private_clip.mp4",
                threadCount = 4,
                sourcePageUrl = "https://www.tiktok.com/@creator/video/999"
            )

            var thrown: Throwable? = null
            try {
                engine.downloadTask(taskId)
            } catch (t: Throwable) {
                thrown = t
            }

            assertTrue(
                "Expected YtDlpStreamFallbackExhaustedException but got ${thrown?.javaClass?.simpleName}",
                thrown is YtDlpStreamFallbackExhaustedException
            )
            assertEquals("Fallback must only be attempted once", 1, fallbackCalls.get())
            assertFalse("Partial temp file must be cleaned up on failure", capturedTempFile!!.exists())
            assertEquals(DownloadStatus.FAILED, repository.getTask(taskId)!!.status)
        } finally {
            server.shutdown()
            db.close()
        }
    }

    @Test
    fun tiktokWarmYtDlpFallback_cancellation_abortsAndCleansUpTempFile() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(403)
        }
        server.start(InetAddress.getLoopbackAddress(), 0)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val loopbackDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getLoopbackAddress())
            }
            val client = OkHttpClient.Builder().dns(loopbackDns).build()
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), context, fileExporter)

            val startedSignal = CompletableDeferred<File>()
            val cancelledSignal = CompletableDeferred<Boolean>()
            val fallback = YtDlpStreamFallback { _, outputFile, _, onProgress ->
                outputFile.writeBytes(ByteArray(4096))
                onProgress(YtDlpStreamFallbackProgress(4096L, 100_000L, 10_000L))
                startedSignal.complete(outputFile)
                try {
                    delay(30_000L)
                    Result.success(YtDlpStreamFallbackResult(100_000L, 100_000L, "video/mp4"))
                } catch (ce: CancellationException) {
                    cancelledSignal.complete(true)
                    throw ce
                }
            }

            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { fallback }
            )

            val taskId = repository.createTask(
                url = "http://v16-webapp-prime.tiktok.com:${server.port}/video/tos/cancel.mp4",
                customFileName = "cancel_clip.mp4",
                threadCount = 4,
                sourcePageUrl = "https://vt.tiktok.com/ZSGcancel/"
            )

            val job = launch {
                engine.downloadTask(taskId)
            }

            val tempFile = startedSignal.await()
            assertTrue("Temp file should exist while streaming", tempFile.exists())
            job.cancel()
            job.join()

            assertTrue("Fallback must observe coroutine cancellation", cancelledSignal.await())
            assertFalse("Temp file MUST be deleted on cancellation without leaking", tempFile.exists())
            assertNull("Runtime metrics must be cleared on cancellation", repository.runtimeMetrics.value[taskId])
        } finally {
            server.shutdown()
            db.close()
        }
    }

    @Test
    fun nonTikTokUrlInitial403_doesNotInvokeYtDlpStreamFallback() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(403)
        }
        server.start(InetAddress.getLoopbackAddress(), 0)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val client = OkHttpClient.Builder().build()
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), context, fileExporter)

            val fallbackCalls = AtomicInteger(0)
            val fallback = YtDlpStreamFallback { _, _, _, _ ->
                fallbackCalls.incrementAndGet()
                Result.failure(IOException("Should never be called"))
            }

            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { fallback }
            )

            val ytTaskId = repository.createTask(
                url = server.url("/videoplayback").toString(),
                customFileName = "yt_clip.mp4",
                threadCount = 4,
                sourcePageUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
            )
            val directTaskId = repository.createTask(
                url = server.url("/secret.zip").toString(),
                customFileName = "secret.zip",
                threadCount = 4,
                sourcePageUrl = "https://example.com/downloads"
            )

            runCatching { engine.downloadTask(ytTaskId) }
            runCatching { engine.downloadTask(directTaskId) }

            assertEquals("YouTube and generic direct HTTP 403 must NOT trigger warm yt-dlp fallback", 0, fallbackCalls.get())
        } finally {
            server.shutdown()
            db.close()
        }
    }

    private fun streamingResponseBody(data: ByteArray): ResponseBody {
        val source = object : Source {
            private var offset = 0
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (offset >= data.size) return -1L
                val toWrite = minOf(byteCount.toInt(), data.size - offset, 8_192)
                sink.write(data, offset, toWrite)
                offset += toWrite
                return toWrite.toLong()
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        return object : ResponseBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = -1L
            override fun source(): BufferedSource = source.buffer()
        }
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
