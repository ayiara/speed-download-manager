package com.sdm.speeddownloadmanager

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.browser.DetectedMediaItem
import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.browser.HlsMasterChildTracker
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockRuleParser
import com.sdm.speeddownloadmanager.browser.grabber.DisguisedMediaProber
import com.sdm.speeddownloadmanager.browser.sw.BrowserTabRegistry
import com.sdm.speeddownloadmanager.browser.sw.ServiceWorkerInterceptHandler
import com.sdm.speeddownloadmanager.browser.sw.ServiceWorkerRequestData
import com.sdm.speeddownloadmanager.browser.sw.SpeedBrowserServiceWorkerManager
import com.sdm.speeddownloadmanager.engine.dash.DashSegmentMuxer
import com.sdm.speeddownloadmanager.engine.hls.HlsLocalSegment
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.engine.hls.HlsSegmentMuxer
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
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class HlsMergeAndServiceWorkerInstrumentedTest {

    private lateinit var appContext: Context
    private lateinit var testRootDir: File
    private var localServer: LocalLoopbackServer? = null

    @Before
    fun setUp() {
        appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        testRootDir = File(appContext.cacheDir, "sdm_v110_inst_${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
        AdBlocker.updateWhitelistedDomains(emptySet())
        AdBlocker.clearCustomFilterRules()
    }

    @After
    fun tearDown() {
        runCatching { localServer?.close() }
        localServer = null
        AdBlocker.updateWhitelistedDomains(emptySet())
        AdBlocker.clearCustomFilterRules()
        runCatching { testRootDir.deleteRecursively() }
    }

    @Test
    fun realOnDeviceRemux_hlsAndDash_remuxesVideoAndAudioWithLiveProgressAndCleansTempFiles() = runBlocking {
        // 1. Test HlsSegmentMuxer on real device H.264 video + AAC audio tracks
        val hlsDir = File(testRootDir, "hls_remux").apply { mkdirs() }
        val hlsVideoSeg = File(hlsDir, "seg_000000.m4s")
        val hlsAudioSeg = File(hlsDir, "aud_000000.m4s")
        generateValidH264Mp4(hlsVideoSeg, frameCount = 18)
        generateValidAacMp4(hlsAudioSeg, durationMs = 1_000)

        val hlsProgress = CopyOnWriteArrayList<Int>()
        try {
            val hlsMuxer = HlsSegmentMuxer(appContext)
            val hlsResult = hlsMuxer.mergeAndRemux(
                taskDir = hlsDir,
                initSegmentFile = null,
                videoSegments = listOf(HlsLocalSegment(hlsVideoSeg, durationSeconds = 1.2)),
                audioInitSegmentFile = null,
                audioSegments = listOf(HlsLocalSegment(hlsAudioSeg, durationSeconds = 1.0)),
                onProgress = { pct -> hlsProgress.add(pct) }
            )

            assertFalse("Expected fast packet-copy remux without fallback", hlsResult.usedFallback)
            assertEquals("mp4", hlsResult.fileExtension)
            assertTrue("Output MP4 must exist and be non-empty", hlsResult.outputFile.exists() && hlsResult.outputFile.length() > 0L)
            assertTrue("Expected live merge progress above 0% (got $hlsProgress)", hlsProgress.any { it > 0 })
            assertEquals("Merge progress must complete at 100%", 100, hlsProgress.last())
            for (i in 1 until hlsProgress.size) {
                assertTrue("Merge progress must be monotonic: $hlsProgress", hlsProgress[i] >= hlsProgress[i - 1])
            }

            verifyOutputMp4HasVideoAndAudio(hlsResult.outputFile)

            // Verify all temp intermediate files & consumed segments were deleted
            assertFalse("concat_video.m4v must be deleted in finally", File(hlsDir, "concat_video.m4v").exists())
            assertFalse("concat_audio.m4a must be deleted in finally", File(hlsDir, "concat_audio.m4a").exists())
            assertFalse("Consumed raw video segment should be deleted", hlsVideoSeg.exists())
            assertFalse("Consumed raw audio segment should be deleted", hlsAudioSeg.exists())
        } finally {
            runCatching { hlsDir.deleteRecursively() }
        }

        // 2. Test DashSegmentMuxer on real device H.264 video + AAC audio tracks
        val dashDir = File(testRootDir, "dash_remux").apply { mkdirs() }
        val dashVideoSeg = File(dashDir, "v_seg_000000.m4s")
        val dashAudioSeg = File(dashDir, "a_seg_000000.m4s")
        generateValidH264Mp4(dashVideoSeg, frameCount = 18)
        generateValidAacMp4(dashAudioSeg, durationMs = 1_000)

        val dashProgress = CopyOnWriteArrayList<Int>()
        try {
            val dashMuxer = DashSegmentMuxer(appContext)
            val dashResult = dashMuxer.concatenateAndMux(
                taskDir = dashDir,
                videoInitFile = null,
                videoSegmentFiles = listOf(dashVideoSeg),
                audioInitFile = null,
                audioSegmentFiles = listOf(dashAudioSeg),
                onProgress = { pct -> dashProgress.add(pct) }
            )

            assertFalse("Expected fast DASH packet-copy remux without fallback", dashResult.usedFallback)
            assertTrue(dashResult.outputFile.exists() && dashResult.outputFile.length() > 0L)
            assertTrue("Expected DASH live merge progress > 0% (got $dashProgress)", dashProgress.any { it > 0 })
            assertEquals(100, dashProgress.last())

            verifyOutputMp4HasVideoAndAudio(dashResult.outputFile)

            assertFalse("concat_video.m4v must be deleted in finally", File(dashDir, "concat_video.m4v").exists())
            assertFalse("concat_audio.m4a must be deleted in finally", File(dashDir, "concat_audio.m4a").exists())
            assertFalse("Consumed DASH raw video segment should be deleted", dashVideoSeg.exists())
            assertFalse("Consumed DASH raw audio segment should be deleted", dashAudioSeg.exists())
        } finally {
            runCatching { dashDir.deleteRecursively() }
        }
    }

    @Test
    fun realOnDeviceServiceWorkerCompat_initializesIdempotentlyBlocksAdsFiltersVirtualSwHidesHlsChildrenAndIsolatesPrivateMode() = runBlocking {
        // 1. Verify SpeedBrowserServiceWorkerManager initializes idempotently on device
        var firstInit = false
        var secondInit = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            firstInit = SpeedBrowserServiceWorkerManager.ensureInitialized(appContext)
            secondInit = SpeedBrowserServiceWorkerManager.ensureInitialized(appContext)
        }
        assertTrue("ServiceWorkerControllerCompat should initialize on API 29+ device", firstInit)
        assertTrue("Second ensureInitialized call must be idempotent and return true", secondInit)
        assertTrue(SpeedBrowserServiceWorkerManager.isInitialized())

        // 2. Start local loopback server for real OkHttp verification
        val masterM3u8 = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Default",DEFAULT=YES,URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=3200000,RESOLUTION=1920x1080,AUDIO="aud"
            video.m3u8
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val mediaM3u8 = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val server = LocalLoopbackServer(
            routes = mapOf(
                "/virtual/1005903360.mp4" to LoopbackRoute(404, "text/plain", "Not Found".toByteArray()),
                "/hls/master.m3u8" to LoopbackRoute(200, "application/vnd.apple.mpegurl", masterM3u8),
                "/hls/video.m3u8" to LoopbackRoute(200, "application/vnd.apple.mpegurl", mediaM3u8),
                "/hls/audio.m3u8" to LoopbackRoute(200, "application/vnd.apple.mpegurl", mediaM3u8),
                "/private/stream.m3u8" to LoopbackRoute(200, "application/vnd.apple.mpegurl", mediaM3u8)
            )
        ).also { localServer = it }

        val customRules = AdBlockRuleParser.parse("||sw-ad-test.invalid^")
        AdBlocker.updateCustomFilterRules(customRules.blockedDomains, customRules.exceptionDomains)

        val registry = BrowserTabRegistry()
        registry.upsertTab("tab_normal", "https://stream-site.test/watch", isPrivate = false, isActive = true)
        registry.upsertTab("tab_whitelisted", "https://safe-site.test/page", isPrivate = false, isActive = false)
        registry.upsertTab("tab_private", "https://private-site.test/secret", isPrivate = true, isActive = false)

        val childTracker = HlsMasterChildTracker()
        val okHttp = OkHttpClient()
        val parser = HlsPlaylistParser(okHttp)
        val prober = DisguisedMediaProber(okHttp)
        val verifiedItems = CopyOnWriteArrayList<Triple<String, DetectedMediaItem, Boolean>>()
        val normalCookieReads = AtomicInteger(0)

        val handler = ServiceWorkerInterceptHandler(
            tabRegistry = registry,
            isGlobalAdBlockEnabled = { true },
            disguisedMediaProber = prober,
            cookieProvider = {
                normalCookieReads.incrementAndGet()
                "SESSION=normal_user_token"
            },
            isHlsChildSuppressed = { tabId, url -> childTracker.isSuppressedChild(tabId, url) },
            onMediaVerified = { tabId, item, isPrivate ->
                verifiedItems.add(Triple(tabId, item, isPrivate))
            }
        )

        // 2a. Custom ad domain blocked on normal site
        val blocked = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = "https://sw-ad-test.invalid/ad.js",
                requestHeaders = mapOf("Referer" to "https://stream-site.test/watch")
            )
        )
        assertNotNull("Custom ad domain must be blocked synchronously", blocked)

        // 2b. Whitelisted host bypasses AdBlock
        AdBlocker.updateWhitelistedDomains(setOf("safe-site.test"))
        val allowedWhitelisted = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = "https://sw-ad-test.invalid/ad.js",
                requestHeaders = mapOf("Referer" to "https://safe-site.test/page")
            )
        )
        assertNull("Whitelisted host must bypass AdBlock", allowedWhitelisted)

        // 2c. Virtual SW .mp4 returning HTTP 404 is rejected
        val normalHeaders = mapOf("Referer" to "https://stream-site.test/watch")
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(server.url("/virtual/1005903360.mp4"), requestHeaders = normalHeaders)))
        // 2d. Real SW-proxied master.m3u8 is detected
        val masterUrl = server.url("/hls/master.m3u8")
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(masterUrl, requestHeaders = normalHeaders)))
        handler.awaitPendingProbes()

        assertEquals(1, verifiedItems.size)
        assertEquals(masterUrl, verifiedItems[0].second.url)
        assertEquals(DetectedMediaType.HLS, verifiedItems[0].second.detectedType)

        // Parse master with real HlsPlaylistParser & register referenced child video/audio URLs
        val parsedMaster = parser.inspect(url = masterUrl, includeMetrics = false)
        assertTrue(parsedMaster is com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult.MasterPlaylist)
        childTracker.registerMasterPlaylist(
            "tab_normal",
            parsedMaster as com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult.MasterPlaylist
        )

        // Child video.m3u8 & audio.m3u8 arriving via SW must now be hidden/suppressed
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(server.url("/hls/video.m3u8"), requestHeaders = normalHeaders)))
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(server.url("/hls/audio.m3u8"), requestHeaders = normalHeaders)))
        handler.awaitPendingProbes()

        assertEquals("Suppressed child video/audio playlists must not be added", 1, verifiedItems.size)
        assertEquals(0, server.requestCount("/hls/video.m3u8"))
        assertEquals(0, server.requestCount("/hls/audio.m3u8"))

        // 2e. Private Mode leaks zero cookies from default CookieManager
        val readsBeforePrivate = normalCookieReads.get()
        val privateHeaders = mapOf("Referer" to "https://private-site.test/secret")
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(server.url("/private/stream.m3u8"), requestHeaders = privateHeaders)))
        handler.awaitPendingProbes()

        assertEquals("Private Mode must make ZERO cookieProvider reads", readsBeforePrivate, normalCookieReads.get())
        val privateEntry = verifiedItems.last()
        assertEquals("tab_private", privateEntry.first)
        assertTrue(privateEntry.third)
        assertNull("Private verified item must have null cookie", privateEntry.second.cookie)
        assertTrue(
            "Private probe must not send Cookie header to server",
            server.capturedCookies("/private/stream.m3u8").all { it.isNullOrBlank() }
        )
    }

    private fun verifyOutputMp4HasVideoAndAudio(mp4File: File) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(mp4File.absolutePath)
            var foundVideo = false
            var foundAudio = false
            var maxDurationUs = 0L

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) foundVideo = true
                if (mime.startsWith("audio/")) foundAudio = true
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    maxDurationUs = maxOf(maxDurationUs, format.getLong(MediaFormat.KEY_DURATION))
                }
            }

            assertTrue("Remuxed MP4 must contain a video track", foundVideo)
            assertTrue("Remuxed MP4 must contain an audio track", foundAudio)
            assertTrue("Remuxed MP4 must have non-zero duration (got $maxDurationUs us)", maxDurationUs > 0L)
        } finally {
            extractor.release()
        }
    }

    /**
     * Generates a tiny, valid H.264/AVC MP4 track on-device using [MediaCodec] + [MediaMuxer].
     */
    private fun generateValidH264Mp4(outputFile: File, frameCount: Int) {
        val width = 160
        val height = 128
        val fps = 15
        val frameDurationUs = 1_000_000L / fps

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 200_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerTrack = -1
        var muxerStarted = false

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val yuvSize = (width * height * 3) / 2
            val frameData = ByteArray(yuvSize) { 0x40 }
            var submitted = 0
            var eosSent = false
            var outputDone = false

            while (!outputDone) {
                if (!eosSent) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        if (submitted < frameCount) {
                            val toCopy = minOf(inBuf.capacity(), frameData.size)
                            inBuf.put(frameData, 0, toCopy)
                            codec.queueInputBuffer(inIdx, 0, toCopy, submitted * frameDurationUs, 0)
                            submitted++
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, submitted * frameDurationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosSent = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        muxerTrack = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            bufferInfo.size > 0 && muxerStarted
                        ) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(muxerTrack, outBuf, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    /**
     * Generates a tiny, valid AAC-LC MP4 audio track on-device using [MediaCodec] + [MediaMuxer].
     */
    private fun generateValidAacMp4(outputFile: File, durationMs: Int) {
        val sampleRate = 44_100
        val channelCount = 1
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerTrack = -1
        var muxerStarted = false

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val samplesPerChunk = 1024
            val bytesPerChunk = samplesPerChunk * channelCount * 2
            val pcmChunk = ByteArray(bytesPerChunk) // silent PCM
            val totalSamplesTarget = (sampleRate.toLong() * durationMs) / 1000L
            var totalSamplesSent = 0L
            var eosSent = false
            var outputDone = false

            while (!outputDone) {
                if (!eosSent) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf: ByteBuffer = codec.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        val ptsUs = (totalSamplesSent * 1_000_000L) / sampleRate
                        if (totalSamplesSent < totalSamplesTarget) {
                            val toCopy = minOf(inBuf.capacity(), pcmChunk.size)
                            inBuf.put(pcmChunk, 0, toCopy)
                            codec.queueInputBuffer(inIdx, 0, toCopy, ptsUs, 0)
                            totalSamplesSent += toCopy / (channelCount * 2)
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosSent = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        muxerTrack = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            bufferInfo.size > 0 && muxerStarted
                        ) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(muxerTrack, outBuf, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private class LoopbackRoute(
        val code: Int,
        val contentType: String,
        val body: ByteArray
    )

    private class LocalLoopbackServer(
        private val routes: Map<String, LoopbackRoute>
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newCachedThreadPool()
        private val running = AtomicBoolean(true)
        private val hitCounts = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
        private val cookiesByPath = java.util.concurrent.ConcurrentHashMap<String, CopyOnWriteArrayList<String?>>()

        val port: Int get() = socket.localPort

        init {
            executor.execute {
                while (running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    executor.execute { handleClient(client) }
                }
            }
        }

        fun url(path: String): String = "http://127.0.0.1:$port$path"

        fun requestCount(path: String): Int = hitCounts[path]?.get() ?: 0

        fun capturedCookies(path: String): List<String?> = cookiesByPath[path]?.toList().orEmpty()

        private fun handleClient(client: Socket) {
            client.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine() ?: return
                val path = requestLine.split(" ").getOrNull(1)?.substringBefore('?') ?: "/"
                var cookieHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Cookie:", ignoreCase = true)) {
                        cookieHeader = line.substringAfter(':').trim()
                    }
                }
                hitCounts.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
                cookiesByPath.computeIfAbsent(path) { CopyOnWriteArrayList() }.add(cookieHeader)

                val route = routes[path] ?: LoopbackRoute(404, "text/plain", "Not Found".toByteArray())
                val statusText = if (route.code == 200) "OK" else "Not Found"
                val header = buildString {
                    append("HTTP/1.1 ${route.code} $statusText\r\n")
                    append("Content-Type: ${route.contentType}\r\n")
                    append("Content-Length: ${route.body.size}\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)

                val out = ByteArrayOutputStream(header.size + route.body.size)
                out.write(header)
                out.write(route.body)
                s.getOutputStream().write(out.toByteArray())
                s.getOutputStream().flush()
            }
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            executor.shutdownNow()
        }
    }
}
