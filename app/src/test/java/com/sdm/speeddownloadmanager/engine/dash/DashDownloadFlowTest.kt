package com.sdm.speeddownloadmanager.engine.dash

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.ExportedFileInfo
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashDownloadFlowTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var bandwidthLimiter: BandwidthLimiter
    private lateinit var exportedDir: File
    private var mockServer: LocalHttpMockServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsRepository = SettingsRepository(context)
        bandwidthLimiter = BandwidthLimiter(settingsRepository)
        exportedDir = File(context.cacheDir, "dash_test_exports").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        runCatching { mockServer?.close() }
        mockServer = null
        runCatching { database.close() }
        runCatching { exportedDir.deleteRecursively() }
    }

    @Test
    fun downloadTask_multiSegmentVideoAndAudio_downloadsReportsProgressMuxesExportsAndCleansTemp() = runBlocking {
        val vInit = "VINIT".toByteArray()
        val vSeg1 = "VSEG1_DATA".toByteArray()
        val vSeg2 = "VSEG2_DATA".toByteArray()
        val aInit = "AINIT".toByteArray()
        val aSeg1 = "ASEG1_DATA".toByteArray()
        val aSeg2 = "ASEG2_DATA".toByteArray()

        val observedCustomHeaders = Collections.synchronizedList(mutableListOf<String?>())

        val mpdXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <SegmentTemplate initialization="v_init.m4v"
                                   media="v_seg_${'$'}Number%02d${'$'}.m4s"
                                   timescale="1000"
                                   duration="4000"
                                   startNumber="1" />
                  <Representation id="v720" width="1280" height="720" bandwidth="2000000" codecs="avc1.4d401f" />
                </AdaptationSet>
                <AdaptationSet contentType="audio" mimeType="audio/mp4" lang="en">
                  <SegmentTemplate initialization="a_init.m4a"
                                   media="a_seg_${'$'}Number%02d${'$'}.m4s"
                                   timescale="1000"
                                   duration="4000"
                                   startNumber="1" />
                  <Representation id="a128" bandwidth="128000" codecs="mp4a.40.2" />
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val routePayloads = mapOf(
            "/stream/manifest.mpd" to mpdXml.toByteArray(Charsets.UTF_8),
            "/stream/v_init.m4v" to vInit,
            "/stream/v_seg_01.m4s" to vSeg1,
            "/stream/v_seg_02.m4s" to vSeg2,
            "/stream/a_init.m4a" to aInit,
            "/stream/a_seg_01.m4s" to aSeg1,
            "/stream/a_seg_02.m4s" to aSeg2
        )

        val server = LocalHttpMockServer { path, headers ->
            observedCustomHeaders.add(headers["x-test-token"])
            val payload = routePayloads[path]
            if (payload == null) {
                MockHttpResponse(404, ByteArray(0))
            } else {
                MockHttpResponse(200, payload)
            }
        }.also { mockServer = it }

        val exportedFileRef = arrayOfNulls<File>(1)
        val fileExporter = FileExporter(
            settingsRepository = settingsRepository,
            mediaStoreExporterOverride = { _, tempFile, fileName, _, relativePath, category, targetSubdir ->
                val target = File(exportedDir, fileName)
                tempFile.copyTo(target, overwrite = true)
                tempFile.delete()
                exportedFileRef[0] = target
                ExportedFileInfo(
                    uriString = target.toURI().toString(),
                    actualFileName = fileName,
                    actualRelativePath = relativePath,
                    category = category,
                    targetSubdir = targetSubdir
                )
            }
        )
        val repository = DownloadRepository(database.downloadDao(), context, fileExporter)
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val parser = DashManifestParser(okHttp)

        // Deterministic fake muxer that verifies concatenated video + audio payloads
        var muxedVideoBytes: ByteArray? = null
        var muxedAudioBytes: ByteArray? = null
        val fakeMuxer = object : DashMuxer {
            override suspend fun concatenateAndMux(
                taskDir: File,
                videoInitFile: File?,
                videoSegmentFiles: List<File>,
                audioInitFile: File?,
                audioSegmentFiles: List<File>
            ): DashMuxResult {
                val vOut = ByteArrayOutputStream()
                videoInitFile?.let { vOut.write(it.readBytes()) }
                videoSegmentFiles.forEach { vOut.write(it.readBytes()) }
                muxedVideoBytes = vOut.toByteArray()

                val aOut = ByteArrayOutputStream()
                audioInitFile?.let { aOut.write(it.readBytes()) }
                audioSegmentFiles.forEach { aOut.write(it.readBytes()) }
                muxedAudioBytes = aOut.toByteArray()

                val outFile = File(taskDir, "output_final.mp4")
                outFile.writeBytes(muxedVideoBytes!! + "|".toByteArray() + muxedAudioBytes!!)
                return DashMuxResult(
                    outputFile = outFile,
                    mimeType = "video/mp4",
                    fileExtension = "mp4"
                )
            }
        }

        val engine = DashDownloadEngine(
            context = context,
            okHttpClient = okHttp,
            repository = repository,
            fileExporter = fileExporter,
            manifestParser = parser,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            segmentMuxer = fakeMuxer,
            clientProvider = { okHttp }
        )

        val customHeadersJson = CustomHeadersParser.serializeToJson(mapOf("X-Test-Token" to "secret-123"))
        val taskId = repository.createTask(
            url = "${server.baseUrl}/stream/manifest.mpd",
            customFileName = "sample_dash.mp4",
            threadCount = 2,
            customHeadersJson = customHeadersJson,
            downloadType = DownloadType.DASH,
            totalSegments = 4,
            audioPlaylistUrl = DashTrackSelection("v720", "a128").encode()
        )
        registerAmpleDiskSpace(context, fileExporter, taskId)

        val snapshots = CopyOnWriteArrayList<DownloadProgressSnapshot>()
        engine.downloadTask(taskId) { snapshots.add(it) }

        // Verify progress snapshots include DASH type, monotonic progress, and merging phase
        assertTrue("Expected progress snapshots", snapshots.isNotEmpty())
        assertTrue(snapshots.all { it.downloadType == DownloadType.DASH })
        for (i in 1 until snapshots.size) {
            assertTrue(
                "completedSegments must be monotonic: ${snapshots[i - 1].completedSegments} -> ${snapshots[i].completedSegments}",
                snapshots[i].completedSegments >= snapshots[i - 1].completedSegments
            )
            assertTrue(
                "downloadedBytes must be monotonic: ${snapshots[i - 1].downloadedBytes} -> ${snapshots[i].downloadedBytes}",
                snapshots[i].downloadedBytes >= snapshots[i - 1].downloadedBytes
            )
        }
        assertTrue("Expected merging snapshot", snapshots.any { it.isMerging && it.completedSegments == 4 })

        // Verify custom header propagated to manifest + init + segment requests
        assertTrue(observedCustomHeaders.isNotEmpty())
        assertTrue(observedCustomHeaders.all { it == "secret-123" })

        // Verify muxed payloads match downloaded segments in exact order
        assertArrayEquals(vInit + vSeg1 + vSeg2, muxedVideoBytes)
        assertArrayEquals(aInit + aSeg1 + aSeg2, muxedAudioBytes)

        // Verify exported file and Room task completion
        val exported = exportedFileRef[0]
        assertNotNull(exported)
        assertTrue(exported!!.exists())
        assertEquals("sample_dash.mp4", exported.name)

        val completedTask = repository.getTask(taskId)
        assertEquals(DownloadStatus.COMPLETED, completedTask?.status)
        assertEquals(4, completedTask?.completedSegments)
        assertEquals(4, completedTask?.totalSegments)

        // Verify temporary DASH segment directory cleaned up in finally
        val dashTempDir = fileExporter.getDashTaskDir(context, taskId, createIfMissing = false)
        assertFalse("Temp DASH directory should be deleted after export", dashTempDir.exists())
    }

    @Test
    fun downloadTask_cancelledMidDownload_cleansUpTempSegmentDirectory() = runBlocking {
        val seg2Started = CompletableDeferred<Unit>()
        val releaseSeg2 = CompletableDeferred<Unit>()

        val mpdXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <SegmentTemplate media="seg_${'$'}Number${'$'}.m4s"
                                   timescale="1000"
                                   duration="4000"
                                   startNumber="1" />
                  <Representation id="v1" width="640" height="360" bandwidth="800000" />
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val server = LocalHttpMockServer { path, _ ->
            when (path) {
                "/cancel/manifest.mpd" -> MockHttpResponse(200, mpdXml.toByteArray())
                "/cancel/seg_1.m4s" -> MockHttpResponse(200, "SEGMENT_ONE".toByteArray())
                "/cancel/seg_2.m4s" -> {
                    seg2Started.complete(Unit)
                    runBlocking { releaseSeg2.await() }
                    MockHttpResponse(200, "LATE".toByteArray())
                }
                else -> MockHttpResponse(404, ByteArray(0))
            }
        }.also { mockServer = it }

        val fileExporter = FileExporter(settingsRepository)
        val repository = DownloadRepository(database.downloadDao(), context, fileExporter)
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val engine = DashDownloadEngine(
            context = context,
            okHttpClient = okHttp,
            repository = repository,
            fileExporter = fileExporter,
            manifestParser = DashManifestParser(okHttp),
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            clientProvider = { okHttp }
        )

        val taskId = repository.createTask(
            url = "${server.baseUrl}/cancel/manifest.mpd",
            customFileName = "cancel_me.mp4",
            threadCount = 1,
            downloadType = DownloadType.DASH
        )
        registerAmpleDiskSpace(context, fileExporter, taskId)

        var caughtCancellation = false
        val job = launch(Dispatchers.IO) {
            try {
                engine.downloadTask(taskId)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }

        // Wait until segment 2 request hits server, then mark CANCELLED and cancel coroutine
        seg2Started.await()
        repository.updateTaskStatus(taskId, DownloadStatus.CANCELLED, errorMessage = null)
        job.cancel()
        releaseSeg2.complete(Unit)
        job.join()

        assertTrue("Expected CancellationException during cancelled download", caughtCancellation)
        val dashTempDir = fileExporter.getDashTaskDir(context, taskId, createIfMissing = false)
        assertFalse("Temp DASH directory should be cleaned up on cancellation", dashTempDir.exists())
        val leftoverTempFiles = fileExporter.getTempDownloadsDir(context)
            .walkTopDown()
            .filter { file ->
                file.isFile && (
                    file.name.endsWith(".m4v") ||
                        file.name.endsWith(".m4a") ||
                        file.name.endsWith(".part")
                    )
            }
            .toList()
        assertTrue(
            "Expected zero leftover .m4v/.m4a/.part temp files after cancellation, found: $leftoverTempFiles",
            leftoverTempFiles.isEmpty()
        )
    }

    @Test
    fun downloadTask_drmProtectedManifest_throwsNonRetryableErrorWithoutCorruptOutput() = runBlocking {
        val drmMpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT10S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed" />
                  <Representation id="drm1" width="1920" height="1080" bandwidth="4000000">
                    <BaseURL>enc.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val server = LocalHttpMockServer { _, _ ->
            MockHttpResponse(200, drmMpd.toByteArray())
        }.also { mockServer = it }

        val fileExporter = FileExporter(settingsRepository)
        val repository = DownloadRepository(database.downloadDao(), context, fileExporter)
        val okHttp = OkHttpClient()
        val engine = DashDownloadEngine(
            context = context,
            okHttpClient = okHttp,
            repository = repository,
            fileExporter = fileExporter,
            manifestParser = DashManifestParser(okHttp),
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            clientProvider = { okHttp }
        )

        val taskId = repository.createTask(
            url = "${server.baseUrl}/drm/protected.mpd",
            customFileName = "drm_video.mp4",
            threadCount = 2,
            downloadType = DownloadType.DASH
        )

        var thrown: Throwable? = null
        try {
            engine.downloadTask(taskId)
        } catch (t: Throwable) {
            thrown = t
        }

        assertTrue("Expected NonRetryableDownloadException, got $thrown", thrown is NonRetryableDownloadException)
        assertTrue(
            "Expected DRM message, got ${thrown?.message}",
            thrown?.message?.contains("DRM", ignoreCase = true) == true
        )
        assertEquals(DownloadStatus.FAILED, repository.getTask(taskId)?.status)
        assertEquals(0, exportedDir.listFiles()?.size ?: 0)
    }

    private fun registerAmpleDiskSpace(context: Context, fileExporter: FileExporter, taskId: Long) {
        val tempDir = fileExporter.getTempDownloadsDir(context)
        val dashDir = fileExporter.getDashTaskDir(context, taskId, createIfMissing = true)
        ShadowStatFs.registerStats(tempDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        ShadowStatFs.registerStats(dashDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        ShadowStatFs.registerStats(context.filesDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        context.getExternalFilesDir(null)?.let { extDir ->
            ShadowStatFs.registerStats(extDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        }
    }

    private class MockHttpResponse(
        val statusCode: Int,
        val body: ByteArray
    )

    private class LocalHttpMockServer(
        private val handler: (path: String, headers: Map<String, String>) -> MockHttpResponse
    ) : AutoCloseable {

        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val pool: ExecutorService = Executors.newCachedThreadPool()

        val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}"

        init {
            pool.execute {
                while (running.get() && !serverSocket.isClosed) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    pool.execute { handleClient(client) }
                }
            }
        }

        private fun handleClient(socket: Socket) {
            socket.use { s ->
                runCatching {
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                    val requestLine = reader.readLine() ?: return
                    val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
                    val headers = linkedMapOf<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                                line.substring(colon + 1).trim()
                        }
                    }

                    val response = handler(path, headers)
                    val reason = if (response.statusCode == 200) "OK" else "Not Found"
                    val headerText = buildString {
                        append("HTTP/1.1 ${response.statusCode} $reason\r\n")
                        append("Content-Length: ${response.body.size}\r\n")
                        append("Connection: close\r\n")
                        append("\r\n")
                    }
                    val out = s.getOutputStream()
                    out.write(headerText.toByteArray(Charsets.ISO_8859_1))
                    if (response.body.isNotEmpty()) {
                        out.write(response.body)
                    }
                    out.flush()
                }
            }
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            runCatching { pool.shutdownNow() }
        }
    }
}
