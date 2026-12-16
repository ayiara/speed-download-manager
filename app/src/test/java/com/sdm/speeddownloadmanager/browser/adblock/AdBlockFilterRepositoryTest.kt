package com.sdm.speeddownloadmanager.browser.adblock

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import java.io.File
import java.io.IOException
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AdBlockFilterRepositoryTest {

    private lateinit var app: Application
    private lateinit var tempListsDir: File
    private lateinit var settingsRepository: SettingsRepository

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        tempListsDir = File(app.filesDir, "test_curated_adblock_${System.nanoTime()}").apply {
            mkdirs()
        }
        settingsRepository = SettingsRepository(app)
        settingsRepository.resetToDefaults()
        AdBlocker.clearSubscribedSnapshot()
        AdBlocker.clearCustomFilterRules()
        AdBlocker.updateWhitelistedDomains(emptySet())
    }

    @After
    fun tearDown() = runBlocking {
        AdBlocker.clearSubscribedSnapshot()
        AdBlocker.clearCustomFilterRules()
        AdBlocker.updateWhitelistedDomains(emptySet())
        settingsRepository.resetToDefaults()
        tempListsDir.deleteRecursively()
        Unit
    }

    @Test
    fun downloadCacheReloadAndToggleHotSwap_workEndToEndOverLocalHttpServer() = runBlocking {
        val adGuardBody = """
            ! AdGuard DNS Sample
            ||pop-network.xyz^
            ||ad-tracker.example.org^${'$'}important
            @@||safe.pop-network.xyz^
            ||ignored-path.example.com/ads/*
        """.trimIndent()
        val oisdBody = """
            # OISD Small Sample
            0.0.0.0 oisd-only-ad.test
            ||oisd-banner.net^
        """.trimIndent()

        val server = LocalFilterHttpServer(
            routes = mapOf(
                "/adguard.txt" to adGuardBody,
                "/oisd.txt" to oisdBody
            )
        )
        server.start()

        try {
            val testCatalog = listOf(
                AdBlockFilterList(
                    id = AdBlockFilterListCatalog.ID_ADGUARD_DNS,
                    name = "AdGuard DNS Filter",
                    url = "http://127.0.0.1:${server.port}/adguard.txt",
                    defaultEnabled = true
                ),
                AdBlockFilterList(
                    id = AdBlockFilterListCatalog.ID_OISD_SMALL,
                    name = "OISD Small",
                    url = "http://127.0.0.1:${server.port}/oisd.txt",
                    defaultEnabled = false
                )
            )
            val nowMs = AtomicLong(1_750_000_000_000L)
            val repo = AdBlockFilterRepository(
                context = app,
                settingsRepository = settingsRepository,
                clientProvider = { OkHttpClient() },
                listsDir = tempListsDir,
                catalog = testCatalog,
                clock = { nowMs.get() }
            )

            // 1. Default enabled list is adguard_dns only; manual update downloads and compiles .domains
            val updateResult = repo.updateEnabledLists()
            assertTrue(updateResult.isSuccess)
            assertEquals(1, updateResult.updatedListsCount)
            assertEquals(0, updateResult.failedListsCount)
            assertEquals(2, updateResult.totalBlockedDomains)
            assertEquals(1, updateResult.totalAllowedDomains)

            val adGuardCache = File(tempListsDir, "${AdBlockFilterListCatalog.ID_ADGUARD_DNS}.domains")
            assertTrue("Compiled .domains file must exist", adGuardCache.isFile)
            assertFalse(File(tempListsDir, "${AdBlockFilterListCatalog.ID_ADGUARD_DNS}.domains.tmp").exists())

            // Active AdBlocker immediately blocks matched host + subdomains and honors @@|| exception
            assertTrue(AdBlocker.shouldBlockResource("https://sub.pop-network.xyz/bundle.js", "https://site.test/"))
            assertFalse(AdBlocker.shouldBlockResource("https://safe.pop-network.xyz/ok.js", "https://site.test/"))
            assertFalse(AdBlocker.shouldBlockResource("https://oisd-only-ad.test/bundle.js", "https://site.test/"))

            // 2. Simulate cold app restart: clear AdBlocker memory, reload from .domains cache
            AdBlocker.clearSubscribedSnapshot()
            assertFalse(AdBlocker.shouldBlockResource("https://sub.pop-network.xyz/bundle.js", "https://site.test/"))

            val reloaded = repo.loadCachedListsIntoAdBlocker()
            assertEquals(2, reloaded.blockedHosts.size)
            assertEquals(1, reloaded.allowedHosts.size)
            assertTrue(AdBlocker.shouldBlockResource("https://sub.pop-network.xyz/bundle.js", "https://site.test/"))

            // 3. Toggle OISD Small ON, fetch it, verify both lists are active simultaneously
            repo.setListEnabled(AdBlockFilterListCatalog.ID_OISD_SMALL, enabled = true)
            val oisdSync = repo.syncStaleListsIfNeeded(adBlockEnabled = true)
            assertNotNull(oisdSync)
            assertEquals(1, oisdSync!!.updatedListsCount)
            assertTrue(AdBlocker.shouldBlockResource("https://cdn.oisd-only-ad.test/bundle.js", "https://site.test/"))
            assertTrue(AdBlocker.shouldBlockResource("https://sub.pop-network.xyz/bundle.js", "https://site.test/"))

            // 4. Toggle OISD Small OFF -> immediately hot-swaps snapshot without OISD domains
            repo.setListEnabled(AdBlockFilterListCatalog.ID_OISD_SMALL, enabled = false)
            assertFalse(AdBlocker.shouldBlockResource("https://cdn.oisd-only-ad.test/bundle.js", "https://site.test/"))
            assertTrue(AdBlocker.shouldBlockResource("https://sub.pop-network.xyz/bundle.js", "https://site.test/"))

            // 5. Toggle OISD Small back ON -> loads existing cache immediately without needing network!
            repo.setListEnabled(AdBlockFilterListCatalog.ID_OISD_SMALL, enabled = true)
            assertTrue(AdBlocker.shouldBlockResource("https://cdn.oisd-only-ad.test/bundle.js", "https://site.test/"))

            // 6. Fresh lists (< 7 days) do NOT trigger redundant downloads
            val requestsBefore = server.requestCount.get()
            assertNull(repo.syncStaleListsIfNeeded(adBlockEnabled = true))
            assertEquals(requestsBefore, server.requestCount.get())

            // 7. Advancing clock by 7 days triggers automatic stale refresh
            nowMs.addAndGet(AdBlockFilterRepository.REFRESH_INTERVAL_MS)
            val weeklySync = repo.syncStaleListsIfNeeded(adBlockEnabled = true)
            assertNotNull(weeklySync)
            assertEquals(2, weeklySync!!.updatedListsCount)
            assertEquals(requestsBefore + 2, server.requestCount.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun offlineOrOversizedFailure_preservesExistingCacheAndActiveSnapshot() = runBlocking {
        val mode = AtomicReference("ok")
        val initialPayload = """
            ||cached-popunder.example.net^
            @@||good.cached-popunder.example.net^
        """.trimIndent()

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                when (mode.get()) {
                    "ok" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(initialPayload.toResponseBody("text/plain".toMediaType()))
                        .build()
                    "offline" -> throw IOException("Simulated offline network")
                    "oversized" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Length", (FilterListParser.MAX_RESPONSE_BYTES + 1024L).toString())
                        .body("ignored".toResponseBody("text/plain".toMediaType()))
                        .build()
                    else -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(503)
                        .message("Service Unavailable")
                        .body("error".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        val repo = AdBlockFilterRepository(
            context = app,
            settingsRepository = settingsRepository,
            clientProvider = { fakeClient },
            listsDir = tempListsDir
        )

        // Seed valid cached list first
        val firstUpdate = repo.updateEnabledLists()
        assertTrue(firstUpdate.isSuccess)
        assertTrue(AdBlocker.shouldBlockResource("https://a.cached-popunder.example.net/ad.js", "https://news.test/"))

        val cacheFile = repo.cacheFileFor(AdBlockFilterListCatalog.ID_ADGUARD_DNS)
        val originalCacheContent = cacheFile.readText()

        // 1. Offline failure preserves cache file & active in-memory blocking
        mode.set("offline")
        val offlineResult = repo.updateEnabledLists()
        assertFalse(offlineResult.isSuccess)
        assertEquals(0, offlineResult.updatedListsCount)
        assertEquals(1, offlineResult.failedListsCount)
        assertEquals(originalCacheContent, cacheFile.readText())
        assertTrue(AdBlocker.shouldBlockResource("https://a.cached-popunder.example.net/ad.js", "https://news.test/"))

        // 2. Oversized >12 MB response is rejected safely without corrupting cache
        mode.set("oversized")
        val oversizedResult = repo.updateEnabledLists()
        assertFalse(oversizedResult.isSuccess)
        assertEquals(1, oversizedResult.failedListsCount)
        assertEquals(originalCacheContent, cacheFile.readText())
        assertTrue(AdBlocker.shouldBlockResource("https://a.cached-popunder.example.net/ad.js", "https://news.test/"))
    }

    private class LocalFilterHttpServer(
        private val routes: Map<String, String>
    ) : AutoCloseable {
        private val running = AtomicBoolean(false)
        private val executor = Executors.newCachedThreadPool()
        private lateinit var serverSocket: ServerSocket
        val requestCount = AtomicInteger(0)

        val port: Int
            get() = serverSocket.localPort

        fun start() {
            serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            running.set(true)
            executor.execute {
                while (running.get() && !serverSocket.isClosed) {
                    val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    executor.execute {
                        socket.use { client ->
                            val reader = client.getInputStream().bufferedReader()
                            val requestLine = reader.readLine().orEmpty()
                            while (true) {
                                val headerLine = reader.readLine()
                                if (headerLine.isNullOrEmpty()) break
                            }
                            requestCount.incrementAndGet()
                            val path = requestLine.split(' ').getOrNull(1).orEmpty()
                            val body = routes[path]
                            val out = PrintWriter(client.getOutputStream(), false)
                            if (body != null) {
                                val bytes = body.toByteArray(Charsets.UTF_8)
                                out.print("HTTP/1.1 200 OK\r\n")
                                out.print("Content-Type: text/plain; charset=utf-8\r\n")
                                out.print("Content-Length: ${bytes.size}\r\n")
                                out.print("Connection: close\r\n\r\n")
                                out.flush()
                                client.getOutputStream().write(bytes)
                                client.getOutputStream().flush()
                            } else {
                                out.print("HTTP/1.1 404 Not Found\r\n")
                                out.print("Content-Length: 0\r\n")
                                out.print("Connection: close\r\n\r\n")
                                out.flush()
                            }
                        }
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
