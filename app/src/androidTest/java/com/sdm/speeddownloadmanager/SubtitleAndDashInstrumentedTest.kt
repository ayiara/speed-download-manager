package com.sdm.speeddownloadmanager

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.ProxyConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyType
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.dash.DashDownloadEngine
import com.sdm.speeddownloadmanager.engine.dash.DashManifestParser
import com.sdm.speeddownloadmanager.engine.dash.DashMuxResult
import com.sdm.speeddownloadmanager.engine.dash.DashMuxer
import com.sdm.speeddownloadmanager.engine.dash.DashTrackSelection
import com.sdm.speeddownloadmanager.util.SubtitleConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class SubtitleAndDashInstrumentedTest {

    private lateinit var context: Context
    private lateinit var app: SpeedDownloadApp
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var originalSettings: AppSettings

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        app = context.applicationContext as SpeedDownloadApp
        settingsRepo = app.settingsRepository
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
        runBlocking {
            originalSettings = settingsRepo.settingsFlow.first()
            settingsRepo.setProxyConfig(ProxyConfig(type = ProxyType.NONE))
            settingsRepo.clearCustomDownloadFolder()
            withTimeout(5.seconds) {
                settingsRepo.settingsFlow.first {
                    it.proxyType == ProxyType.NONE && it.customDownloadTreeUri == null
                }
            }
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching {
                settingsRepo.setProxyConfig(originalSettings.proxyConfig)
                settingsRepo.setCustomDownloadFolder(
                    originalSettings.customDownloadTreeUri,
                    originalSettings.customDownloadFolderLabel
                )
                withTimeout(5.seconds) {
                    settingsRepo.settingsFlow.first {
                        it.proxyType == originalSettings.proxyType &&
                            it.customDownloadTreeUri == originalSettings.customDownloadTreeUri
                    }
                }
            }
        }
    }

    @Test
    fun subtitleFetchConvertToSrtAndExportToMediaStore_producesStrictSrtAndCleansUp() = runBlocking {
        val stamp = System.nanoTime()
        val sampleVtt = "\uFEFF" + """
            WEBVTT

            NOTE Sample subtitle served from local device loopback

            00:01.250 --> 00:03.750 align:start position:0%
            <b>Hello</b> from <i>WebVTT</i>!

            01:02:03.500 --> 01:02:06.000
            Line one
            Line two
        """.trimIndent()

        val expectedSrt = """
            1
            00:00:01,250 --> 00:00:03,750
            Hello from WebVTT!

            2
            01:02:03,500 --> 01:02:06,000
            Line one
            Line two
        """.trimIndent()

        val server = SimpleLoopbackServer(
            routes = mapOf("/subs/movie_$stamp.vtt" to ("text/vtt" to sampleVtt.toByteArray(Charsets.UTF_8)))
        )
        val fileExporter = FileExporter(settingsRepo)
        val tempSrtFile = File(fileExporter.getTempDownloadsDir(context), "sdm_sub_$stamp.srt")
        var exportedUri: Uri? = null

        try {
            server.start()
            val vttUrl = "http://127.0.0.1:${server.port}/subs/movie_$stamp.vtt"

            val downloadedVtt = withContext(Dispatchers.IO) {
                app.okHttpClient.newCall(Request.Builder().url(vttUrl).get().build()).execute().use { resp ->
                    assertTrue("Expected HTTP 200 for VTT fetch, got ${resp.code}", resp.isSuccessful)
                    resp.body!!.string()
                }
            }

            val convertedSrt = SubtitleConverter.convertVttToSrt(downloadedVtt)
            assertEquals(expectedSrt, convertedSrt)

            val srtFileName = SubtitleConverter.toSrtFileName("sdm_test_sub_$stamp.vtt")
            assertEquals("sdm_test_sub_$stamp.srt", srtFileName)

            tempSrtFile.writeText(convertedSrt, Charsets.UTF_8)
            val exported = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = tempSrtFile,
                fileName = srtFileName,
                mimeType = "application/x-subrip",
                targetSubdir = null
            )
            exportedUri = exported.uriString.toUri()

            val readBackText = context.contentResolver.openInputStream(exportedUri)?.use {
                it.readBytes().toString(Charsets.UTF_8)
            }
            assertNotNull("Expected readable exported SRT from MediaStore", readBackText)
            assertEquals(expectedSrt, readBackText)
            assertFalse("Temp .srt file should be deleted after export", tempSrtFile.exists())
        } finally {
            server.close()
            if (tempSrtFile.exists()) tempSrtFile.delete()
            exportedUri?.let { uri ->
                val deleted = context.contentResolver.delete(uri, null, null)
                assertTrue("Failed to delete exported SRT MediaStore URI $uri", deleted > 0)
                val remaining = context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns._ID),
                    null,
                    null,
                    null
                )?.use { it.count } ?: 0
                assertEquals(0, remaining)
            }
        }
    }

    @Test
    fun dashManifests_rejectsDrmGracefullyAndDownloadsClearSegmentsWithFullCleanup() = runBlocking {
        val stamp = System.nanoTime()
        val vInit = "DASH_VINIT_$stamp".toByteArray()
        val vSeg1 = "DASH_VSEG1_$stamp".toByteArray()
        val vSeg2 = "DASH_VSEG2_$stamp".toByteArray()
        val aInit = "DASH_AINIT_$stamp".toByteArray()
        val aSeg1 = "DASH_ASEG1_$stamp".toByteArray()
        val aSeg2 = "DASH_ASEG2_$stamp".toByteArray()

        val drmMpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT12S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc" />
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed" />
                  <Representation id="enc1080" width="1920" height="1080" bandwidth="4500000">
                    <BaseURL>encrypted.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val clearMpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <SegmentTemplate initialization="v_init.m4v"
                                   media="v_seg_${'$'}Number%02d${'$'}.m4s"
                                   timescale="1000"
                                   duration="4000"
                                   startNumber="1" />
                  <Representation id="v720" width="1280" height="720" bandwidth="2200000" codecs="avc1.4d401f" />
                </AdaptationSet>
                <AdaptationSet contentType="audio" mimeType="audio/mp4" lang="en">
                  <SegmentTemplate initialization="a_init.m4a"
                                   media="a_seg_${'$'}Number%02d${'$'}.m4s"
                                   timescale="1000"
                                   duration="4000"
                                   startNumber="1" />
                  <Representation id="a128" bandwidth="128000" codecs="mp4a.40.2" />
                </AdaptationSet>
                <AdaptationSet contentType="text" mimeType="text/vtt" lang="id">
                  <Representation id="sub_id" bandwidth="1000">
                    <BaseURL>sub_id.vtt</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val server = SimpleLoopbackServer(
            routes = mapOf(
                "/drm/protected.mpd" to ("application/dash+xml" to drmMpd.toByteArray(Charsets.UTF_8)),
                "/clear/manifest.mpd" to ("application/dash+xml" to clearMpd.toByteArray(Charsets.UTF_8)),
                "/clear/v_init.m4v" to ("video/mp4" to vInit),
                "/clear/v_seg_01.m4s" to ("video/mp4" to vSeg1),
                "/clear/v_seg_02.m4s" to ("video/mp4" to vSeg2),
                "/clear/a_init.m4a" to ("audio/mp4" to aInit),
                "/clear/a_seg_01.m4s" to ("audio/mp4" to aSeg1),
                "/clear/a_seg_02.m4s" to ("audio/mp4" to aSeg2),
                "/clear/sub_id.vtt" to ("text/vtt" to "WEBVTT\n\n00:00.000 --> 00:02.000\nHalo".toByteArray(Charsets.UTF_8))
            )
        )

        val tempDbName = "sdm_dash_test_$stamp.db"
        context.deleteDatabase(tempDbName)
        var tempDb: AppDatabase? = null
        var exportedClearUri: Uri? = null
        val fileExporter = FileExporter(settingsRepo)
        var drmTaskId = -1L
        var clearTaskId = -1L

        try {
            server.start()
            val baseUrl = "http://127.0.0.1:${server.port}"
            val parser = DashManifestParser(app.okHttpClient)

            // 1. Parse DRM manifest and verify DRM detection flags
            val parsedDrm = parser.fetchAndParse("$baseUrl/drm/protected.mpd")
            assertTrue("Expected DRM manifest to be flagged isDrmProtected", parsedDrm.isDrmProtected)
            assertFalse("DRM manifest must report hasPlayableTracks == false", parsedDrm.hasPlayableTracks)
            assertTrue("Widevine" in parsedDrm.drmSchemes)
            assertTrue("CENC" in parsedDrm.drmSchemes)

            // 2. Parse clear manifest and verify video, audio, and subtitle tracks
            val parsedClear = parser.fetchAndParse("$baseUrl/clear/manifest.mpd")
            assertFalse(parsedClear.isDrmProtected)
            assertTrue(parsedClear.hasPlayableTracks)
            assertEquals(1, parsedClear.videoTracks.size)
            assertEquals(2, parsedClear.videoTracks[0].segments.size)
            assertEquals(1, parsedClear.audioTracks.size)
            assertEquals(2, parsedClear.audioTracks[0].segments.size)
            assertEquals(1, parsedClear.subtitleTracks.size)
            assertEquals("$baseUrl/clear/sub_id.vtt", parsedClear.subtitleTracks[0].url)

            tempDb = Room.databaseBuilder(context, AppDatabase::class.java, tempDbName).build()
            val repository = DownloadRepository(tempDb.downloadDao(), context, fileExporter)

            var verifiedVideoBytes: ByteArray? = null
            var verifiedAudioBytes: ByteArray? = null
            val capturingMuxer = object : DashMuxer {
                override suspend fun concatenateAndMux(
                    taskDir: File,
                    videoInitFile: File?,
                    videoSegmentFiles: List<File>,
                    audioInitFile: File?,
                    audioSegmentFiles: List<File>
                ): DashMuxResult {
                    val vBuf = ByteArrayOutputStream()
                    videoInitFile?.let { vBuf.write(it.readBytes()) }
                    videoSegmentFiles.forEach { vBuf.write(it.readBytes()) }
                    verifiedVideoBytes = vBuf.toByteArray()

                    val aBuf = ByteArrayOutputStream()
                    audioInitFile?.let { aBuf.write(it.readBytes()) }
                    audioSegmentFiles.forEach { aBuf.write(it.readBytes()) }
                    verifiedAudioBytes = aBuf.toByteArray()

                    val outFile = File(taskDir, "dash_output_$stamp.mp4")
                    outFile.writeBytes(verifiedVideoBytes!! + "|".toByteArray() + verifiedAudioBytes!!)
                    return DashMuxResult(
                        outputFile = outFile,
                        mimeType = "video/mp4",
                        fileExtension = "mp4"
                    )
                }
            }

            val engine = DashDownloadEngine(
                context = context,
                okHttpClient = app.okHttpClient,
                repository = repository,
                fileExporter = fileExporter,
                manifestParser = parser,
                settingsRepository = settingsRepo,
                bandwidthLimiter = app.bandwidthLimiter,
                segmentMuxer = capturingMuxer,
                clientProvider = { app.okHttpClient }
            )

            // 3. Running engine on DRM manifest throws NonRetryableDownloadException cleanly
            drmTaskId = repository.createTask(
                url = "$baseUrl/drm/protected.mpd",
                customFileName = "sdm_drm_$stamp.mp4",
                threadCount = 2,
                downloadType = DownloadType.DASH
            )
            var drmError: Throwable? = null
            try {
                engine.downloadTask(drmTaskId)
            } catch (t: Throwable) {
                drmError = t
            }
            assertTrue("Expected NonRetryableDownloadException for DRM, got $drmError", drmError is NonRetryableDownloadException)
            assertTrue(drmError?.message?.contains("DRM", ignoreCase = true) == true)
            assertEquals(DownloadStatus.FAILED, repository.getTask(drmTaskId)?.status)

            // 4. Running engine on clear manifest downloads all segments, exports, and cleans temp cache
            clearTaskId = repository.createTask(
                url = "$baseUrl/clear/manifest.mpd",
                customFileName = "sdm_clear_dash_$stamp.mp4",
                threadCount = 2,
                downloadType = DownloadType.DASH,
                totalSegments = 4,
                audioPlaylistUrl = DashTrackSelection("v720", "a128").encode()
            )
            val snapshots = CopyOnWriteArrayList<DownloadProgressSnapshot>()
            engine.downloadTask(clearTaskId) { snapshots.add(it) }

            assertTrue("Expected progress snapshots", snapshots.isNotEmpty())
            assertArrayEquals(vInit + vSeg1 + vSeg2, verifiedVideoBytes)
            assertArrayEquals(aInit + aSeg1 + aSeg2, verifiedAudioBytes)

            val finishedTask = repository.getTask(clearTaskId)
            assertNotNull(finishedTask)
            assertEquals(DownloadStatus.COMPLETED, finishedTask!!.status)
            assertNotNull(finishedTask.exportedUri)
            exportedClearUri = finishedTask.exportedUri!!.toUri()

            val exportedBytes = context.contentResolver.openInputStream(exportedClearUri)?.use { it.readBytes() }
            assertArrayEquals(
                (vInit + vSeg1 + vSeg2) + "|".toByteArray() + (aInit + aSeg1 + aSeg2),
                exportedBytes
            )

            // Temp DASH cache directory must be completely cleaned up
            assertFalse(
                "Temp DASH dir for clear task must be deleted after completion",
                fileExporter.getDashTaskDir(context, clearTaskId, createIfMissing = false).exists()
            )
        } finally {
            server.close()
            if (drmTaskId > 0L) {
                fileExporter.getDashTaskDir(context, drmTaskId, createIfMissing = false).deleteRecursively()
            }
            if (clearTaskId > 0L) {
                fileExporter.getDashTaskDir(context, clearTaskId, createIfMissing = false).deleteRecursively()
            }
            tempDb?.close()
            context.deleteDatabase(tempDbName)
            exportedClearUri?.let { uri ->
                val deleted = context.contentResolver.delete(uri, null, null)
                assertTrue("Failed to delete exported DASH MediaStore URI $uri", deleted > 0)
                val remaining = context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns._ID),
                    null,
                    null,
                    null
                )?.use { it.count } ?: 0
                assertEquals(0, remaining)
            }
        }
    }

    private class SimpleLoopbackServer(
        private val routes: Map<String, Pair<String, ByteArray>>
    ) : AutoCloseable {
        private val running = AtomicBoolean(false)
        private lateinit var serverSocket: ServerSocket
        private val pool: ExecutorService = Executors.newCachedThreadPool()

        val port: Int
            get() = serverSocket.localPort

        fun start() {
            serverSocket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
            running.set(true)
            pool.execute {
                while (running.get() && !serverSocket.isClosed) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    pool.execute { handle(client) }
                }
            }
        }

        private fun handle(socket: Socket) {
            socket.use { s ->
                runCatching {
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                    val requestLine = reader.readLine() ?: return
                    val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?').orEmpty()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val entry = routes[path]
                    val out = s.getOutputStream()
                    if (entry == null) {
                        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    } else {
                        val (mime, body) = entry
                        val resp = "HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        out.write(resp.toByteArray(Charsets.ISO_8859_1))
                        out.write(body)
                    }
                    out.flush()
                }
            }
        }

        override fun close() {
            running.set(false)
            if (::serverSocket.isInitialized) {
                runCatching { serverSocket.close() }
            }
            pool.shutdownNow()
        }
    }
}
