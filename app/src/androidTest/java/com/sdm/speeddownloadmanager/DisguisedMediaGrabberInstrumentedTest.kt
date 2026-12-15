package com.sdm.speeddownloadmanager

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.browser.MediaCategory
import com.sdm.speeddownloadmanager.browser.grabber.CandidateDecision
import com.sdm.speeddownloadmanager.browser.grabber.DisguisedMediaProber
import com.sdm.speeddownloadmanager.browser.grabber.ProbeRequestContext
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.ProxyConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyType
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class DisguisedMediaGrabberInstrumentedTest {

    private lateinit var context: Context
    private lateinit var app: SpeedDownloadApp
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var originalSettings: AppSettings

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        app = context.applicationContext as SpeedDownloadApp
        settingsRepo = app.settingsRepository
        runBlocking {
            originalSettings = settingsRepo.settingsFlow.first()
            settingsRepo.setProxyConfig(ProxyConfig(type = ProxyType.NONE))
            withTimeout(5.seconds) {
                settingsRepo.settingsFlow.first { it.proxyType == ProxyType.NONE }
            }
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching {
                settingsRepo.setProxyConfig(originalSettings.proxyConfig)
                withTimeout(5.seconds) {
                    settingsRepo.settingsFlow.first { it.proxyType == originalSettings.proxyType }
                }
            }
        }
    }

    @Test
    fun disguisedHlsAndMp4_detectedWithReferer_rejectsTsSpam_andInspectsHlsWithout403() = runBlocking {
        val requiredReferer = "https://embed.example.test/"
        val requiredOrigin = "https://embed.example.test"
        val tsHits = AtomicInteger(0)

        val server = LoopbackDisguisedMediaServer(
            requiredReferer = requiredReferer,
            tsHits = tsHits
        )
        try {
            val prober = DisguisedMediaProber(
                okHttpClient = app.okHttpClient,
                clientProvider = app.okHttpClientProvider::resolveClient
            )

            // 1. Disguised HLS playlist at /player/stream?tok=xyz enforcing Referer
            val hlsUrl = "${server.baseUrl}/player/stream?tok=xyz"
            val hlsContext = ProbeRequestContext(
                url = hlsUrl,
                mainPageUrl = "https://main-portal.example.test/watch",
                pageTitle = "Sample Embedded Video",
                referer = requiredReferer,
                origin = requiredOrigin,
                userAgent = "SDM-Instrumented-UA/1.0"
            )
            assertEquals(CandidateDecision.PROBE, prober.evaluateCandidate("tab_inst", hlsContext))

            val detectedHls = prober.probe("tab_inst", hlsContext)
            assertNotNull("Disguised HLS stream must be detected on-device", detectedHls)
            assertEquals(DetectedMediaType.HLS, detectedHls!!.detectedType)
            assertEquals(MediaCategory.HLS, detectedHls.category)
            assertTrue(detectedHls.isHls)
            assertEquals(requiredReferer, detectedHls.referer)
            assertEquals(requiredReferer, detectedHls.headers["Referer"])
            assertEquals(requiredOrigin, detectedHls.headers["Origin"])

            // 2. Disguised MP4 at /cdn/blob?v=1 with ftyp magic bytes and Content-Range
            val mp4Url = "${server.baseUrl}/cdn/blob?v=1"
            val mp4Context = ProbeRequestContext(
                url = mp4Url,
                mainPageUrl = "https://main-portal.example.test/watch",
                pageTitle = "Sample Embedded Video",
                referer = requiredReferer,
                origin = requiredOrigin,
                userAgent = "SDM-Instrumented-UA/1.0",
                rangeHeader = "bytes=0-"
            )
            assertEquals(CandidateDecision.PROBE, prober.evaluateCandidate("tab_inst", mp4Context))

            val detectedMp4 = prober.probe("tab_inst", mp4Context)
            assertNotNull("Disguised MP4 blob must be detected on-device", detectedMp4)
            assertEquals(DetectedMediaType.DIRECT_VIDEO, detectedMp4!!.detectedType)
            assertEquals(MediaCategory.VIDEO, detectedMp4.category)
            assertEquals("mp4", detectedMp4.extension)
            assertEquals(4_500_000L, detectedMp4.fileSizeBytes)
            assertEquals(requiredReferer, detectedMp4.referer)
            assertTrue(detectedMp4.downloadFileName.endsWith(".mp4"))

            // 3. Reject .ts segment spam without issuing network probes
            val tsUrl = "${server.baseUrl}/player/seg-001.ts"
            val tsContext = ProbeRequestContext(
                url = tsUrl,
                mainPageUrl = "https://main-portal.example.test/watch",
                referer = requiredReferer,
                rangeHeader = "bytes=0-"
            )
            assertEquals(CandidateDecision.SKIP, prober.evaluateCandidate("tab_inst", tsContext))
            assertNull(prober.probe("tab_inst", tsContext))
            assertEquals("TS segment spam must never be probed", 0, tsHits.get())

            // 4. Feed the detected disguised HLS stream + captured headers into HlsPlaylistParser
            //    and confirm inspection succeeds without HTTP 403!
            val forwardedHeaders = CustomHeadersParser.parseJson(detectedHls.toCustomHeadersJson())
            val inspectionResult = app.hlsPlaylistParser.inspect(
                url = detectedHls.url,
                cookie = detectedHls.cookie,
                referer = detectedHls.referer,
                userAgent = detectedHls.userAgent,
                customHeaders = forwardedHeaders,
                includeMetrics = false
            )
            assertTrue(
                "Expected valid MediaPlaylist from disguised HLS endpoint, got $inspectionResult",
                inspectionResult is HlsInspectionResult.MediaPlaylist
            )
            val mediaPlaylist = inspectionResult as HlsInspectionResult.MediaPlaylist
            assertEquals(2, mediaPlaylist.segments.size)
            assertEquals(12.0, mediaPlaylist.totalDurationSeconds, 0.01)
        } finally {
            server.close()
        }
    }

    private class LoopbackDisguisedMediaServer(
        private val requiredReferer: String,
        private val tsHits: AtomicInteger
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val executor: ExecutorService = Executors.newCachedThreadPool()

        val baseUrl: String
            get() = "http://127.0.0.1:${serverSocket.localPort}"

        init {
            executor.submit {
                while (running.get() && !serverSocket.isClosed) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    executor.submit { handleClient(client) }
                }
            }
        }

        private fun handleClient(socket: Socket) {
            socket.use { s ->
                runCatching {
                    s.soTimeout = 5000
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                    val requestLine = reader.readLine() ?: return
                    val parts = requestLine.split(' ')
                    if (parts.size < 2) return
                    val pathAndQuery = parts[1]

                    val headers = LinkedHashMap<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val idx = line.indexOf(':')
                        if (idx > 0) {
                            headers[line.substring(0, idx).trim().lowercase(Locale.US)] =
                                line.substring(idx + 1).trim()
                        }
                    }

                    val out = s.getOutputStream()
                    when (pathAndQuery) {
                        "/player/stream?tok=xyz" -> {
                            if (headers["referer"] != requiredReferer) {
                                writeResponse(out, 403, "Forbidden", "text/plain", "Forbidden".toByteArray())
                            } else {
                                val playlist = """
                                    #EXTM3U
                                    #EXT-X-VERSION:3
                                    #EXT-X-TARGETDURATION:6
                                    #EXTINF:6.0,
                                    /player/seg-001.ts
                                    #EXTINF:6.0,
                                    /player/seg-002.ts
                                    #EXT-X-ENDLIST
                                """.trimIndent().toByteArray(Charsets.UTF_8)
                                writeResponse(out, 200, "OK", "text/plain", playlist)
                            }
                        }

                        "/cdn/blob?v=1" -> {
                            val mp4Bytes = ByteArray(8192) { 0x00 }.apply {
                                this[3] = 0x18
                                this[4] = 'f'.code.toByte()
                                this[5] = 't'.code.toByte()
                                this[6] = 'y'.code.toByte()
                                this[7] = 'p'.code.toByte()
                                this[8] = 'i'.code.toByte()
                                this[9] = 's'.code.toByte()
                                this[10] = 'o'.code.toByte()
                                this[11] = 'm'.code.toByte()
                            }
                            writeResponse(
                                out = out,
                                status = 206,
                                statusText = "Partial Content",
                                contentType = "application/octet-stream",
                                body = mp4Bytes,
                                contentRange = "bytes 0-8191/4500000"
                            )
                        }

                        "/player/seg-001.ts", "/player/seg-002.ts" -> {
                            tsHits.incrementAndGet()
                            writeResponse(out, 200, "OK", "video/mp2t", ByteArray(512))
                        }

                        else -> {
                            writeResponse(out, 404, "Not Found", "text/plain", "Not Found".toByteArray())
                        }
                    }
                }
            }
        }

        private fun writeResponse(
            out: java.io.OutputStream,
            status: Int,
            statusText: String,
            contentType: String,
            body: ByteArray,
            contentRange: String? = null
        ) {
            val headerBlock = buildString {
                append("HTTP/1.1 $status $statusText\r\n")
                append("Content-Type: $contentType\r\n")
                if (contentRange != null) {
                    append("Content-Range: $contentRange\r\n")
                }
                append("Content-Length: ${body.size}\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(headerBlock.toByteArray(Charsets.ISO_8859_1))
            out.write(body)
            out.flush()
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            executor.shutdownNow()
        }
    }
}
