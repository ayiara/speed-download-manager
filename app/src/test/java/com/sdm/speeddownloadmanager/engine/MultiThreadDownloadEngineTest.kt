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
import com.sdm.speeddownloadmanager.engine.muxer.MuxContainer
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamRequest
import com.sdm.speeddownloadmanager.engine.muxer.StreamSourceSpec
import kotlinx.coroutines.runBlocking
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
