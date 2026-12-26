package com.sdm.speeddownloadmanager.browser.grabber

import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.browser.MediaCategory
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DisguisedMediaProberTest {

    private lateinit var server: LocalProbeTestServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var prober: DisguisedMediaProber

    @Before
    fun setUp() {
        server = LocalProbeTestServer()
        okHttpClient = OkHttpClient.Builder().build()
        prober = DisguisedMediaProber(okHttpClient = okHttpClient)
    }

    @After
    fun tearDown() {
        server.close()
        okHttpClient.dispatcher.executorService.shutdown()
        okHttpClient.connectionPool.evictAll()
    }

    @Test
    fun disguisedHls_extensionlessWithRefererRequirement_detectedAsHlsWithRefererPreserved() = runBlocking {
        val requiredReferer = "https://embed.iframe-host.test/player/123"
        val requiredOrigin = "https://embed.iframe-host.test"
        val hlsBody = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg_001.ts
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray(Charsets.UTF_8)

        server.register("/watch?token=abc") { req ->
            if (req.headers["referer"] != requiredReferer) {
                HttpResponseSpec(status = 403, contentType = "text/plain", body = "Forbidden".toByteArray())
            } else {
                HttpResponseSpec(status = 200, contentType = "text/plain", body = hlsBody)
            }
        }

        val url = "${server.baseUrl}/watch?token=abc"
        val ctx = ProbeRequestContext(
            url = url,
            mainPageUrl = "https://main-site.test/movie",
            pageTitle = "Epic Action Movie",
            referer = requiredReferer,
            origin = requiredOrigin,
            userAgent = "SDM-Test-UA/1.0",
            cookie = "session=secret123"
        )

        assertEquals(CandidateDecision.PROBE, prober.evaluateCandidate("tab_1", ctx))

        val item = prober.probe("tab_1", ctx)
        assertNotNull("Expected disguised HLS playlist to be detected", item)
        assertEquals(DetectedMediaType.HLS, item!!.detectedType)
        assertEquals(MediaCategory.HLS, item.category)
        assertTrue(item.isHls)
        assertEquals("m3u8", item.extension)
        assertEquals(requiredReferer, item.referer)
        assertEquals(requiredReferer, item.headers["Referer"])
        assertEquals(requiredOrigin, item.headers["Origin"])
        assertEquals("session=secret123", item.headers["Cookie"])
        assertEquals("SDM-Test-UA/1.0", item.headers["User-Agent"])

        val serializedHeaders = CustomHeadersParser.parseJson(item.toCustomHeadersJson())
        assertEquals(requiredReferer, serializedHeaders["Referer"])
        assertEquals(requiredOrigin, serializedHeaders["Origin"])
    }

    @Test
    fun disguisedHls_jpgExtensionServingExtM3uMaster_detectedAsHlsMaster() = runBlocking {
        val masterBody = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720
            /v/720p.txt
            #EXT-X-STREAM-INF:BANDWIDTH=5500000,RESOLUTION=1920x1080
            /v/1080p.txt
        """.trimIndent().toByteArray(Charsets.UTF_8)

        server.register("/img/thumb.jpg") {
            HttpResponseSpec(status = 200, contentType = "image/jpeg", body = masterBody)
        }

        val url = "${server.baseUrl}/img/thumb.jpg"
        val ctx = ProbeRequestContext(
            url = url,
            mainPageUrl = "https://main-site.test/watch",
            referer = "https://embed-cdn.test/frame"
        )

        assertEquals(CandidateDecision.PROBE, prober.evaluateCandidate("tab_1", ctx))

        val item = prober.probe("tab_1", ctx)
        assertNotNull("Expected .jpg serving #EXTM3U to be detected as HLS", item)
        assertEquals(DetectedMediaType.HLS, item!!.detectedType)
        assertEquals(MediaCategory.HLS, item.category)
        assertTrue(item.isMasterPlaylist)
        assertEquals("m3u8", item.extension)
        assertFalse(item.fileName.endsWith(".jpg", ignoreCase = true))
    }

    @Test
    fun realJpegImage_rejectedAndCachedWithoutSecondProbe() = runBlocking {
        // Real JPEG header FF D8 FF E0 ...
        val jpegBytes = ByteArray(1024) { 0x00 }.apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xD8.toByte()
            this[2] = 0xFF.toByte()
            this[3] = 0xE0.toByte()
        }
        val hits = AtomicInteger(0)
        server.register("/img/poster.jpg") {
            hits.incrementAndGet()
            HttpResponseSpec(status = 200, contentType = "image/jpeg", body = jpegBytes)
        }

        val url = "${server.baseUrl}/img/poster.jpg"
        val ctx = ProbeRequestContext(
            url = url,
            mainPageUrl = "https://main-site.test/watch",
            referer = "https://embed-cdn.test/frame"
        )

        val first = prober.probe("tab_1", ctx)
        assertNull("Real JPEG must be rejected", first)
        assertTrue(prober.isAlreadyProbed("tab_1", url))
        assertEquals(1, hits.get())

        // Second probe must hit negative LRU cache without issuing a network request
        assertEquals(CandidateDecision.SKIP, prober.evaluateCandidate("tab_1", ctx))
        val second = prober.probe("tab_1", ctx)
        assertNull(second)
        assertEquals("Negative cache must prevent duplicate HTTP probes", 1, hits.get())
    }

    @Test
    fun disguisedDash_txtExtensionServingMpd_detectedAsDash() = runBlocking {
        val mpdBody = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT60S">
              <Period><AdaptationSet mimeType="video/mp4"><Representation id="1" bandwidth="1500000" width="1280" height="720"><BaseURL>v.mp4</BaseURL></Representation></AdaptationSet></Period>
            </MPD>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        server.register("/manifest.txt") {
            HttpResponseSpec(status = 200, contentType = "text/plain", body = mpdBody)
        }

        val url = "${server.baseUrl}/manifest.txt"
        val ctx = ProbeRequestContext(
            url = url,
            mainPageUrl = "https://example.test/page",
            referer = "https://example.test/page"
        )

        assertEquals(CandidateDecision.PROBE, prober.evaluateCandidate("tab_1", ctx))

        val item = prober.probe("tab_1", ctx)
        assertNotNull("Expected disguised DASH manifest.txt to be detected", item)
        assertEquals(DetectedMediaType.DASH, item!!.detectedType)
        assertEquals(MediaCategory.DASH, item.category)
        assertTrue(item.isDash)
        assertEquals("mpd", item.extension)
        assertTrue(item.fileName.endsWith(".mpd"))
    }

    @Test
    fun extensionlessMp4_withRangeHeaderAndFtypMagicBytes_detectedAsDirectVideoMp4() = runBlocking {
        val mp4Prefix = createMp4FtypBytes(8192)
        server.register("/videoplayback?id=1") {
            HttpResponseSpec(
                status = 206,
                contentType = "application/octet-stream",
                contentRange = "bytes 0-8191/5000000",
                body = mp4Prefix
            )
        }

        val url = "${server.baseUrl}/videoplayback?id=1"
        val ctx = ProbeRequestContext(
            url = url,
            mainPageUrl = "https://video-site.test/watch/1",
            pageTitle = "Big Buck Bunny 1080p",
            referer = "https://video-site.test/watch/1",
            rangeHeader = "bytes=0-"
        )

        assertEquals(CandidateDecision.PROBE, prober.evaluateCandidate("tab_1", ctx))

        val item = prober.probe("tab_1", ctx)
        assertNotNull("Expected extensionless MP4 to be detected", item)
        assertEquals(DetectedMediaType.DIRECT_VIDEO, item!!.detectedType)
        assertEquals(MediaCategory.VIDEO, item.category)
        assertEquals("mp4", item.extension)
        assertEquals(5_000_000L, item.fileSizeBytes)
        assertEquals("Big Buck Bunny 1080p.mp4", item.downloadFileName)
    }

    @Test
    fun disguisedWebVttSubtitle_detectedAsSubtitleWithLanguageBadge() = runBlocking {
        val vttBody = """
            WEBVTT

            00:00:01.000 --> 00:00:04.000
            Halo dunia!
        """.trimIndent().toByteArray(Charsets.UTF_8)

        server.register("/subs?lang=id") {
            HttpResponseSpec(status = 200, contentType = "text/plain; charset=utf-8", body = vttBody)
        }

        val url = "${server.baseUrl}/subs?lang=id"
        val ctx = ProbeRequestContext(
            url = url,
            mainPageUrl = "https://example.test/watch",
            referer = "https://embed.example.test/player"
        )

        assertEquals(CandidateDecision.PROBE, prober.evaluateCandidate("tab_1", ctx))

        val item = prober.probe("tab_1", ctx)
        assertNotNull("Expected disguised WebVTT to be detected", item)
        assertEquals(DetectedMediaType.SUBTITLE, item!!.detectedType)
        assertEquals(MediaCategory.SUBTITLE, item.category)
        assertTrue(item.isSubtitle)
        assertEquals("vtt", item.extension)
        assertEquals("ID", item.languageLabel)
    }

    @Test
    fun streamSegmentsAndTinySub150KbClips_filteredOutCleanly() = runBlocking {
        val segmentHits = AtomicInteger(0)
        server.register("/hls/seg-001.ts") {
            segmentHits.incrementAndGet()
            HttpResponseSpec(status = 200, contentType = "video/mp2t", body = ByteArray(1024))
        }
        server.register("/dash/chunk-12.m4s") {
            segmentHits.incrementAndGet()
            HttpResponseSpec(status = 200, contentType = "video/mp4", body = createMp4FtypBytes(1024))
        }
        server.register("/stream/segment/42") {
            segmentHits.incrementAndGet()
            HttpResponseSpec(status = 200, contentType = "video/mp4", body = createMp4FtypBytes(1024))
        }

        val tsCtx = ProbeRequestContext(url = "${server.baseUrl}/hls/seg-001.ts", rangeHeader = "bytes=0-")
        val m4sCtx = ProbeRequestContext(url = "${server.baseUrl}/dash/chunk-12.m4s", secFetchDest = "video")
        val segPathCtx = ProbeRequestContext(url = "${server.baseUrl}/stream/segment/42", rangeHeader = "bytes=0-")

        assertEquals(CandidateDecision.SKIP, prober.evaluateCandidate("tab_1", tsCtx))
        assertEquals(CandidateDecision.SKIP, prober.evaluateCandidate("tab_1", m4sCtx))
        assertEquals(CandidateDecision.SKIP, prober.evaluateCandidate("tab_1", segPathCtx))
        assertNull(prober.probe("tab_1", tsCtx))
        assertNull(prober.probe("tab_1", m4sCtx))
        assertNull(prober.probe("tab_1", segPathCtx))
        assertEquals("Segment URLs must be rejected before making HTTP calls", 0, segmentHits.get())

        // Tiny sub-150KB MP4 clip (e.g. 40 KB UI sound / tracking clip) must be rejected
        server.register("/stream?token=tiny") {
            HttpResponseSpec(
                status = 206,
                contentType = "video/mp4",
                contentRange = "bytes 0-8191/40960",
                body = createMp4FtypBytes(8192)
            )
        }
        val tinyCtx = ProbeRequestContext(
            url = "${server.baseUrl}/stream?token=tiny",
            rangeHeader = "bytes=0-"
        )
        assertNull("Clips under 150 KB must be rejected", prober.probe("tab_1", tinyCtx))
    }

    @Test
    fun boundedProbeReadsAtMost8Kb_andPositiveLruCacheDeduplicatesRequests() = runBlocking {
        // Server ignores Range and attempts to send 256 KB
        val hugeMp4 = createMp4FtypBytes(256 * 1024)
        val probeHits = AtomicInteger(0)
        val observedRangeHeaders = CopyOnWriteArrayList<String>()

        server.register("/stream/large?token=999") { req ->
            probeHits.incrementAndGet()
            req.headers["range"]?.let { observedRangeHeaders.add(it) }
            HttpResponseSpec(
                status = 200,
                contentType = "application/octet-stream",
                body = hugeMp4
            )
        }

        val url = "${server.baseUrl}/stream/large?token=999"
        val ctx = ProbeRequestContext(
            url = url,
            rangeHeader = "bytes=0-",
            referer = "https://embed.example.test/"
        )

        val first = prober.probe("tab_1", ctx)
        assertNotNull("Expected 200 OK large MP4 stream to be detected", first)
        assertEquals(DetectedMediaType.DIRECT_VIDEO, first!!.detectedType)
        assertEquals("mp4", first.extension)
        assertEquals(1, probeHits.get())
        assertEquals(listOf("bytes=0-8191"), observedRangeHeaders)

        // Verify the prober requested only 8 KB and did not wait to drain 256 KB
        // Second call for the same URL returns cached item without a second HTTP request
        val second = prober.probe("tab_1", ctx)
        assertNotNull(second)
        assertEquals(first.url, second!!.url)
        assertEquals("Positive LRU cache must prevent duplicate HTTP probes", 1, probeHits.get())
    }

    @Test
    fun probe_retriesWithoutRangeWhenServerRejectsRangeWith416() = runBlocking {
        val hlsBody = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg_001.ts
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val observedRanges = java.util.Collections.synchronizedList(mutableListOf<String?>())
        server.register("/stream/no-range.txt") { req ->
            val range = req.headers["range"]
            observedRanges.add(range)
            if (range != null) {
                HttpResponseSpec(status = 416, contentType = "text/plain", body = "Range Not Satisfiable".toByteArray())
            } else {
                HttpResponseSpec(status = 200, contentType = "text/plain", body = hlsBody)
            }
        }

        val ctx = ProbeRequestContext(
            url = "${server.baseUrl}/stream/no-range.txt",
            mainPageUrl = "https://other-host.test/watch",
            referer = "https://embed-host.test/player"
        )

        val detected = prober.probe("tab_range_fallback", ctx)
        assertNotNull("Expected HLS playlist to be detected via non-Range fallback", detected)
        assertEquals(DetectedMediaType.HLS, detected!!.detectedType)
        assertEquals(listOf("bytes=0-8191", null), observedRanges)
    }

    private fun createMp4FtypBytes(size: Int): ByteArray {
        val bytes = ByteArray(size.coerceAtLeast(16)) { 0x00 }
        // Box size = 24 bytes (0x00000018), type = 'ftyp', brand = 'isom'
        bytes[3] = 0x18
        bytes[4] = 'f'.code.toByte()
        bytes[5] = 't'.code.toByte()
        bytes[6] = 'y'.code.toByte()
        bytes[7] = 'p'.code.toByte()
        bytes[8] = 'i'.code.toByte()
        bytes[9] = 's'.code.toByte()
        bytes[10] = 'o'.code.toByte()
        bytes[11] = 'm'.code.toByte()
        return bytes
    }

    private data class RecordedHttpRequest(
        val method: String,
        val pathAndQuery: String,
        val headers: Map<String, String>
    )

    private class HttpResponseSpec(
        val status: Int,
        val contentType: String,
        val body: ByteArray,
        val contentRange: String? = null
    )

    private class LocalProbeTestServer : AutoCloseable {
        private val serverSocket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val executor: ExecutorService = Executors.newCachedThreadPool()
        private val handlers = LinkedHashMap<String, (RecordedHttpRequest) -> HttpResponseSpec>()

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

        @Synchronized
        fun register(pathAndQuery: String, handler: (RecordedHttpRequest) -> HttpResponseSpec) {
            handlers[pathAndQuery] = handler
        }

        @Synchronized
        private fun findHandler(pathAndQuery: String): ((RecordedHttpRequest) -> HttpResponseSpec)? {
            return handlers[pathAndQuery]
        }

        private fun handleClient(socket: Socket) {
            socket.use { s ->
                runCatching {
                    s.soTimeout = 5000
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                    val requestLine = reader.readLine() ?: return
                    val parts = requestLine.split(' ')
                    if (parts.size < 2) return
                    val method = parts[0]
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

                    val handler = findHandler(pathAndQuery)
                    val spec = handler?.invoke(RecordedHttpRequest(method, pathAndQuery, headers))
                        ?: HttpResponseSpec(404, "text/plain", "Not Found".toByteArray())

                    val statusText = when (spec.status) {
                        200 -> "OK"
                        206 -> "Partial Content"
                        403 -> "Forbidden"
                        416 -> "Range Not Satisfiable"
                        else -> "Not Found"
                    }

                    val out = s.getOutputStream()
                    val headerBlock = buildString {
                        append("HTTP/1.1 ${spec.status} $statusText\r\n")
                        append("Content-Type: ${spec.contentType}\r\n")
                        if (spec.contentRange != null) {
                            append("Content-Range: ${spec.contentRange}\r\n")
                        }
                        append("Content-Length: ${spec.body.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(headerBlock.toByteArray(Charsets.ISO_8859_1))
                    // Write in small chunks so an early client cancel stops transfer cleanly
                    var offset = 0
                    val chunkSize = 4096
                    while (offset < spec.body.size) {
                        val len = minOf(chunkSize, spec.body.size - offset)
                        out.write(spec.body, offset, len)
                        out.flush()
                        offset += len
                    }
                }
            }
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            executor.shutdownNow()
        }
    }
}
