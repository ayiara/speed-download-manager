package com.sdm.speeddownloadmanager.browser.sw

import android.app.Application
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.browser.DetectedMediaItem
import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.browser.HlsMasterChildTracker
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockRuleParser
import com.sdm.speeddownloadmanager.browser.grabber.DisguisedMediaProber
import com.sdm.speeddownloadmanager.engine.hls.HlsAudioRendition
import com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult
import com.sdm.speeddownloadmanager.engine.hls.HlsVariant
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServiceWorkerInterceptHandlerTest {

    private var server: LocalSwTestServer? = null

    @Before
    fun setUp() {
        AdBlocker.updateWhitelistedDomains(emptySet())
        AdBlocker.clearCustomFilterRules()
    }

    @After
    fun tearDown() {
        runCatching { server?.close() }
        server = null
        AdBlocker.updateWhitelistedDomains(emptySet())
        AdBlocker.clearCustomFilterRules()
    }

    @Test
    fun tabRegistry_routesByRefererOriginActiveTieBreakerAndUnmatchedSafety() {
        val now = 1_000L
        val registry = BrowserTabRegistry(clockMs = { now })

        // Tab 1 (background) on site-a.com, Tab 2 (active) on site-b.com
        registry.upsertTab("tab_1", "https://site-a.com/watch/1", isPrivate = false, isActive = false, updatedAtMs = 1_000L)
        registry.upsertTab("tab_2", "https://site-b.com/home", isPrivate = false, isActive = true, updatedAtMs = 2_000L)

        // 1. Referer matches background tab_1 even though tab_2 is active
        val byReferer = registry.resolveTargetTab(
            requestUrl = "https://cdn.media.net/master.m3u8",
            referer = "https://site-a.com/watch/1",
            origin = null
        )
        assertTrue(byReferer is TabResolution.Matched)
        assertEquals("tab_1", (byReferer as TabResolution.Matched).tab.tabId)
        assertEquals(TabMatchReason.REFERER_HOST, byReferer.reason)

        // 2. Origin matches tab_1 when Referer absent
        val byOrigin = registry.resolveTargetTab(
            requestUrl = "https://cdn.media.net/master.m3u8",
            referer = null,
            origin = "https://site-a.com"
        )
        assertEquals("tab_1", (byOrigin as TabResolution.Matched).tab.tabId)
        assertEquals(TabMatchReason.ORIGIN_HOST, byOrigin.reason)

        // 3. Multiple tabs on same host: prefers active tab, else most recently updated
        registry.upsertTab("tab_3", "https://site-a.com/watch/2", isPrivate = false, isActive = false, updatedAtMs = 3_000L)
        val mostRecent = registry.resolveTargetTab(
            requestUrl = "https://cdn.media.net/v.m3u8",
            referer = "https://site-a.com/embed",
            origin = null
        ) as TabResolution.Matched
        assertEquals("tab_3", mostRecent.tab.tabId)

        registry.setActiveTab("tab_1", updatedAtMs = 4_000L)
        val activeTieBreaker = registry.resolveTargetTab(
            requestUrl = "https://cdn.media.net/v.m3u8",
            referer = "https://site-a.com/embed",
            origin = null
        ) as TabResolution.Matched
        assertEquals("tab_1", activeTieBreaker.tab.tabId)

        // 4. Cross-origin CDN with no matching Referer falls back to active tab if valid HTTP(S)
        val fallback = registry.resolveTargetTab(
            requestUrl = "https://cdn.other.net/video.mp4",
            referer = "https://embed.thirdparty.net/",
            origin = null
        ) as TabResolution.Matched
        assertEquals("tab_1", fallback.tab.tabId)
        assertEquals(TabMatchReason.ACTIVE_TAB_FALLBACK, fallback.reason)

        // 5. Active tab is New Tab (empty URL) -> Unmatched!
        registry.clear()
        registry.upsertTab("tab_ntp", "", isPrivate = false, isActive = true, updatedAtMs = 5_000L)
        val unmatched = registry.resolveTargetTab(
            requestUrl = "https://cdn.other.net/video.mp4",
            referer = null,
            origin = null
        )
        assertEquals(TabResolution.Unmatched, unmatched)
    }

    @Test
    fun adBlockCheck_blocksCustomRulesRespectsExceptionsWhitelistAndGlobalToggle() {
        val registry = BrowserTabRegistry()
        registry.upsertTab("tab_1", "https://news.example.com/article", isPrivate = false, isActive = true)

        val parsed = AdBlockRuleParser.parse(
            """
            ||ads-tracker.test^
            @@||allowed-ads.ads-tracker.test^
            """.trimIndent()
        )
        AdBlocker.updateCustomFilterRules(parsed.blockedDomains, parsed.exceptionDomains)

        val adBlockEnabled = AtomicBoolean(true)
        val blockedTabs = CopyOnWriteArrayList<String>()
        val prober = DisguisedMediaProber(OkHttpClient())

        val handler = ServiceWorkerInterceptHandler(
            tabRegistry = registry,
            isGlobalAdBlockEnabled = { adBlockEnabled.get() },
            disguisedMediaProber = prober,
            cookieProvider = { null },
            onAdBlocked = { tabId, _ -> blockedTabs.add(tabId) }
        )

        // 1. Blocked custom ad domain -> returns non-null empty blocked response synchronously
        val blockedResp = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = "https://ads-tracker.test/banner.js",
                requestHeaders = mapOf("Referer" to "https://news.example.com/article")
            )
        )
        assertNotNull("Ad request should be blocked synchronously", blockedResp)
        assertEquals(listOf("tab_1"), blockedTabs)

        // 2. @@|| exception rule -> allowed (returns null)
        val exceptionResp = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = "https://allowed-ads.ads-tracker.test/banner.js",
                requestHeaders = mapOf("Referer" to "https://news.example.com/article")
            )
        )
        assertNull("Exception rule @@|| must bypass AdBlock", exceptionResp)

        // 3. Per-site whitelist -> allowed even for blocked ad domain
        AdBlocker.updateWhitelistedDomains(setOf("news.example.com"))
        val whitelistedResp = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = "https://ads-tracker.test/banner.js",
                requestHeaders = mapOf("Referer" to "https://news.example.com/article")
            )
        )
        assertNull("Whitelisted site must bypass AdBlock", whitelistedResp)

        // 4. Remove whitelist, disable global AdBlock -> allowed
        AdBlocker.updateWhitelistedDomains(emptySet())
        adBlockEnabled.set(false)
        val disabledResp = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = "https://ads-tracker.test/banner.js",
                requestHeaders = mapOf("Referer" to "https://news.example.com/article")
            )
        )
        assertNull("Disabled global AdBlock must allow request", disabledResp)
    }

    @Test
    fun adBlockCheck_blocksPopunderNetworksAndThirdPartyRotatingScripts_allowsMediaStreams() {
        val registry = BrowserTabRegistry()
        registry.upsertTab("tab_stream", "https://oppadrama.io/series/drama-1", isPrivate = false, isActive = true)

        val blockedTabs = CopyOnWriteArrayList<String>()
        val prober = DisguisedMediaProber(OkHttpClient())

        val handler = ServiceWorkerInterceptHandler(
            tabRegistry = registry,
            isGlobalAdBlockEnabled = { true },
            disguisedMediaProber = prober,
            cookieProvider = { null },
            onAdBlocked = { tabId, _ -> blockedTabs.add(tabId) }
        )

        // Third-party invoke.js and expanded popunder domain blocked synchronously via shared AdBlocker
        val blockedInvoke = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = "https://rotating-pop-cdn.xyz/loader/invoke.js",
                requestHeaders = mapOf("Referer" to "https://oppadrama.io/series/drama-1")
            )
        )
        assertNotNull("ServiceWorker must block third-party invoke.js", blockedInvoke)

        val blockedPopunderDomain = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = "https://cdn.highrevenuegate.com/script.js",
                requestHeaders = mapOf("Referer" to "https://oppadrama.io/series/drama-1")
            )
        )
        assertNotNull("ServiceWorker must block expanded popunder domain", blockedPopunderDomain)
        assertEquals(2, blockedTabs.size)

        // Legitimate HLS playlist is NOT blocked
        val allowedHls = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = "https://cdn-video.dramacdn.net/hls/ep1/master.m3u8",
                requestHeaders = mapOf("Referer" to "https://oppadrama.io/series/drama-1")
            )
        )
        assertNull("ServiceWorker must allow legitimate HLS manifest", allowedHls)
    }

    @Test
    fun privateModeIsolation_neverReadsDefaultCookieManagerAndNeverLeaksToNormalTabs() = runBlocking {
        val hlsPayload = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val localServer = LocalSwTestServer(
            routes = mapOf(
                "/private/stream.m3u8" to MockRoute(200, "application/vnd.apple.mpegurl", hlsPayload)
            )
        ).also { server = it }

        val registry = BrowserTabRegistry()
        registry.upsertTab("tab_normal", "https://normal.example.com/", isPrivate = false, isActive = false)
        registry.upsertTab("tab_priv", "https://secret.example.com/video", isPrivate = true, isActive = true)

        val cookieReads = AtomicInteger(0)
        val capturedByTab = CopyOnWriteArrayList<Triple<String, DetectedMediaItem, Boolean>>()
        val prober = DisguisedMediaProber(OkHttpClient())

        val handler = ServiceWorkerInterceptHandler(
            tabRegistry = registry,
            isGlobalAdBlockEnabled = { true },
            disguisedMediaProber = prober,
            cookieProvider = {
                cookieReads.incrementAndGet()
                "SESSION=normal_secret_cookie"
            },
            onMediaVerified = { tabId, item, isPrivate ->
                capturedByTab.add(Triple(tabId, item, isPrivate))
            }
        )

        val resp = handler.handleIntercept(
            ServiceWorkerRequestData(
                url = localServer.url("/private/stream.m3u8"),
                requestHeaders = mapOf("Referer" to "https://secret.example.com/video")
            )
        )
        assertNull("Allowed media request must return null synchronously", resp)
        handler.awaitPendingProbes()

        assertEquals("Private Mode MUST NOT read default CookieManager", 0, cookieReads.get())
        assertEquals(1, capturedByTab.size)
        val (tabId, item, isPrivate) = capturedByTab.first()
        assertEquals("tab_priv", tabId)
        assertTrue(isPrivate)
        assertNull("Verified item in Private Mode must have null cookie", item.cookie)
        assertTrue(
            "Server must receive zero Cookie header in Private Mode",
            localServer.capturedCookies("/private/stream.m3u8").all { it.isNullOrBlank() }
        )
    }

    @Test
    fun localLoopbackVerification_rejectsVirtualSw404AndHtml_acceptsRealHlsAndMp4AndSuppressesChildren() = runBlocking {
        val masterBody = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Default",DEFAULT=YES,URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080,AUDIO="aud"
            video.m3u8
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val childVideoBody = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray(Charsets.UTF_8)

        // Minimal valid ISO-BMFF ftyp MP4 header
        val mp4HeaderBytes = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0x00, 0x00, 0x02, 0x00,
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '1'.code.toByte()
        )

        val localServer = LocalSwTestServer(
            routes = mapOf(
                "/virtual/1005903360.mp4" to MockRoute(404, "text/plain", "Not Found".toByteArray()),
                "/fake/html_disguised.mp4" to MockRoute(200, "text/html", "<html><body>Oops</body></html>".toByteArray()),
                "/real/master.m3u8" to MockRoute(200, "application/vnd.apple.mpegurl", masterBody),
                "/real/video.m3u8" to MockRoute(200, "application/vnd.apple.mpegurl", childVideoBody),
                "/real/movie.mp4" to MockRoute(206, "video/mp4", mp4HeaderBytes, contentRange = "bytes 0-${mp4HeaderBytes.size - 1}/10485760")
            )
        ).also { server = it }

        val registry = BrowserTabRegistry()
        registry.upsertTab("tab_video", "https://player.example.com/watch/42", isPrivate = false, isActive = false)
        registry.upsertTab("tab_other", "https://other.example.com/", isPrivate = false, isActive = true)

        val childTracker = HlsMasterChildTracker()
        val masterUrl = localServer.url("/real/master.m3u8")
        val childVideoUrl = localServer.url("/real/video.m3u8")
        val childAudioUrl = localServer.url("/real/audio.m3u8")

        val verifiedItems = CopyOnWriteArrayList<Pair<String, DetectedMediaItem>>()
        val prober = DisguisedMediaProber(OkHttpClient())

        val handler = ServiceWorkerInterceptHandler(
            tabRegistry = registry,
            isGlobalAdBlockEnabled = { true },
            disguisedMediaProber = prober,
            cookieProvider = { "uid=42" },
            isHlsChildSuppressed = { tabId, url -> childTracker.isSuppressedChild(tabId, url) },
            onMediaVerified = { tabId, item, _ ->
                verifiedItems.add(tabId to item)
                if (item.url == masterUrl) {
                    childTracker.registerMasterPlaylist(
                        tabId,
                        HlsInspectionResult.MasterPlaylist(
                            playlistUrl = masterUrl,
                            variants = listOf(
                                HlsVariant(
                                    url = childVideoUrl,
                                    resolution = "1920x1080",
                                    width = 1920,
                                    height = 1080,
                                    bandwidth = 3_000_000L,
                                    label = "1080p",
                                    audioPlaylistUrl = childAudioUrl
                                )
                            ),
                            audioRenditions = listOf(
                                HlsAudioRendition(groupId = "aud", name = "Default", uri = childAudioUrl)
                            )
                        )
                    )
                }
            }
        )

        val tabReferer = mapOf("Referer" to "https://player.example.com/watch/42")

        // 1. Virtual SW .mp4 returning 404 -> rejected
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(localServer.url("/virtual/1005903360.mp4"), requestHeaders = tabReferer)))
        // 2. Fake .mp4 returning HTML -> rejected
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(localServer.url("/fake/html_disguised.mp4"), requestHeaders = tabReferer)))
        // 3. Static assets & segments -> skipped without probing
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(localServer.url("/static/app.js"), requestHeaders = tabReferer)))
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(localServer.url("/real/seg0.ts"), requestHeaders = tabReferer)))
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(localServer.url("/real/chunk1.cmfv"), requestHeaders = tabReferer)))
        // 4. Real SW-proxied HLS master -> verified & routed to tab_video with Referer intact
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(masterUrl, requestHeaders = tabReferer)))
        // 5. Real SW-proxied MP4 (206 + ftyp) -> verified & routed to tab_video with Referer intact
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(localServer.url("/real/movie.mp4"), requestHeaders = tabReferer)))

        handler.awaitPendingProbes()

        // 6. Now that master.m3u8 is registered, child video.m3u8 arriving via SW is suppressed!
        assertNull(handler.handleIntercept(ServiceWorkerRequestData(childVideoUrl, requestHeaders = tabReferer)))
        handler.awaitPendingProbes()

        assertEquals(2, verifiedItems.size)
        val hlsEntry = verifiedItems.first { it.second.url == masterUrl }
        assertEquals("tab_video", hlsEntry.first)
        assertEquals(DetectedMediaType.HLS, hlsEntry.second.detectedType)
        assertEquals("https://player.example.com/watch/42", hlsEntry.second.referer)

        val mp4Entry = verifiedItems.first { it.second.url == localServer.url("/real/movie.mp4") }
        assertEquals("tab_video", mp4Entry.first)
        assertEquals(DetectedMediaType.DIRECT_VIDEO, mp4Entry.second.detectedType)
        assertEquals(10_485_760L, mp4Entry.second.fileSizeBytes)
        assertEquals("https://player.example.com/watch/42", mp4Entry.second.referer)

        assertEquals("Static JS must never be probed", 0, localServer.requestCount("/static/app.js"))
        assertEquals("TS segment must never be probed", 0, localServer.requestCount("/real/seg0.ts"))
        assertEquals("CMAF segment must never be probed", 0, localServer.requestCount("/real/chunk1.cmfv"))
        assertEquals("Suppressed child video.m3u8 must not be probed", 0, localServer.requestCount("/real/video.m3u8"))
    }

    private class MockRoute(
        val code: Int,
        val contentType: String,
        val body: ByteArray,
        val contentRange: String? = null
    )

    private class LocalSwTestServer(
        private val routes: Map<String, MockRoute>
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

                val route = routes[path] ?: MockRoute(404, "text/plain", "Not Found".toByteArray())
                val statusText = when (route.code) {
                    200 -> "OK"
                    206 -> "Partial Content"
                    404 -> "Not Found"
                    else -> "Status"
                }
                val header = buildString {
                    append("HTTP/1.1 ${route.code} $statusText\r\n")
                    append("Content-Type: ${route.contentType}\r\n")
                    append("Content-Length: ${route.body.size}\r\n")
                    if (route.contentRange != null) {
                        append("Content-Range: ${route.contentRange}\r\n")
                    }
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
