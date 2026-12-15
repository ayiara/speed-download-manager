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
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.ProxyConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyType
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.engine.ProxyOkHttpFactory
import com.sdm.speeddownloadmanager.engine.ProxyTestResult
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Credentials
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
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class CustomHeadersProxyAndAdBlockInstrumentedTest {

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
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching {
                settingsRepo.setProxyConfig(originalSettings.proxyConfig)
                settingsRepo.setAdBlockerManualRules(originalSettings.adBlockerManualRules)
                settingsRepo.clearAdBlockerWhitelist()
                for (domain in originalSettings.adBlockerWhitelistedDomains) {
                    settingsRepo.addAdBlockerWhitelistDomain(domain)
                }
                settingsRepo.setCustomDownloadFolder(
                    originalSettings.customDownloadTreeUri,
                    originalSettings.customDownloadFolderLabel
                )
                withTimeout(5.seconds) {
                    settingsRepo.settingsFlow.first {
                        it.proxyType == originalSettings.proxyType &&
                            it.adBlockerWhitelistedDomains == originalSettings.adBlockerWhitelistedDomains &&
                            it.adBlockerManualRules == originalSettings.adBlockerManualRules
                    }
                }
            }
            runCatching { app.adBlockFilterManager.reloadFromStorage() }
        }
    }

    @Test
    fun customHeadersAndRange_deliveredIntactByDownloadEngineToLoopbackServer() = runBlocking {
        // Ensure proxy is NONE and SAF is cleared so test goes directly to 127.0.0.1 and MediaStore
        settingsRepo.setProxyConfig(ProxyConfig(type = ProxyType.NONE))
        settingsRepo.clearCustomDownloadFolder()
        withTimeout(5.seconds) {
            settingsRepo.settingsFlow.first {
                it.proxyType == ProxyType.NONE && it.customDownloadTreeUri == null
            }
        }

        val stamp = System.nanoTime()
        val payload = ByteArray(128 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val recordedRequests = CopyOnWriteArrayList<RecordedRequest>()
        val server = LoopbackRangeHeaderServer(payload, recordedRequests)

        val tempDbName = "sdm_headers_test_$stamp.db"
        context.deleteDatabase(tempDbName)
        var tempDb: AppDatabase? = null
        var exportedUri: Uri? = null

        try {
            server.start()

            tempDb = Room.databaseBuilder(context, AppDatabase::class.java, tempDbName).build()
            val fileExporter = FileExporter(settingsRepo)
            val repository = DownloadRepository(tempDb.downloadDao(), context, fileExporter)
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = app.okHttpClient,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepo,
                bandwidthLimiter = app.bandwidthLimiter,
                clientProvider = app.okHttpClientProvider::resolveClient
            )

            val customHeadersJson = CustomHeadersParser.serializeToJson(
                linkedMapOf(
                    "Referer" to "https://origin.local.test/page/$stamp",
                    "Cookie" to "sid=android_test_$stamp; mode=strict",
                    "X-Custom-Auth" to "Bearer token_$stamp",
                    // Must NOT clobber engine-managed Range header
                    "Range" to "bytes=0-1"
                )
            )

            val taskId = repository.createTask(
                url = "http://127.0.0.1:${server.port}/payload_$stamp.bin",
                customFileName = "sdm_headers_test_$stamp.bin",
                threadCount = 2,
                customHeadersJson = customHeadersJson
            )

            engine.downloadTask(taskId)

            val completed = repository.getTask(taskId)
            assertNotNull(completed)
            assertEquals(DownloadStatus.COMPLETED, completed!!.status)
            assertNotNull(completed.exportedUri)
            exportedUri = completed.exportedUri!!.toUri()

            // Verify every single request received all custom headers intact
            assertTrue("Expected at least probe + chunk requests, got ${recordedRequests.size}", recordedRequests.size >= 2)
            for (req in recordedRequests) {
                assertEquals(
                    "Missing/altered Referer on ${req.method} ${req.path}",
                    "https://origin.local.test/page/$stamp",
                    req.headers["referer"]
                )
                assertEquals(
                    "Missing/altered Cookie on ${req.method} ${req.path}",
                    "sid=android_test_$stamp; mode=strict",
                    req.headers["cookie"]
                )
                assertEquals(
                    "Missing/altered X-Custom-Auth on ${req.method} ${req.path}",
                    "Bearer token_$stamp",
                    req.headers["x-custom-auth"]
                )
            }

            // Verify multi-thread GET chunk requests sent real Range headers (not overwritten by custom Range: bytes=0-1)
            val rangedGets = recordedRequests.filter {
                it.method == "GET" && it.headers["range"]?.startsWith("bytes=") == true
            }
            assertTrue("Expected ranged GET requests for multi-thread chunks", rangedGets.isNotEmpty())
            assertTrue(
                "Engine Range header must not be overwritten by custom Range: bytes=0-1",
                rangedGets.any { it.headers["range"] != "bytes=0-1" }
            )

            // Verify exported MediaStore bytes match server payload byte-for-byte
            val downloadedBytes = context.contentResolver.openInputStream(exportedUri)?.use { it.readBytes() }
            assertNotNull(downloadedBytes)
            assertArrayEquals(payload, downloadedBytes)
        } finally {
            server.close()
            tempDb?.close()
            context.deleteDatabase(tempDbName)
            exportedUri?.let { uri ->
                val deleted = context.contentResolver.delete(uri, null, null)
                assertTrue("Failed to clean up MediaStore test URI $uri", deleted > 0)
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
    fun localHttpProxyStub_passesTestProxyConnectionProbeAndRestoresNone() = runBlocking {
        val observedProxyAuth = AtomicReference<String?>(null)
        val expectedAuth = Credentials.basic("sdm_proxy_user", "sdm_proxy_pass")
        val proxyStub = LoopbackHttpProxyStub(observedProxyAuth)

        try {
            proxyStub.start()
            val testConfig = ProxyConfig(
                type = ProxyType.HTTP,
                host = "127.0.0.1",
                port = proxyStub.port,
                username = "sdm_proxy_user",
                password = "sdm_proxy_pass"
            )
            settingsRepo.setProxyConfig(testConfig)
            val activeSettings = withTimeout(5.seconds) {
                settingsRepo.settingsFlow.first {
                    it.proxyType == ProxyType.HTTP &&
                        it.proxyHost == "127.0.0.1" &&
                        it.proxyPort == proxyStub.port
                }
            }

            // Verify dynamic OkHttp client reflects active proxy configuration
            val resolvedProxy = app.okHttpClientProvider.resolveClient().proxy
            assertNotNull(resolvedProxy)
            assertEquals(Proxy.Type.HTTP, resolvedProxy!!.type())
            val addr = resolvedProxy.address() as InetSocketAddress
            assertEquals("127.0.0.1", addr.hostString)
            assertEquals(proxyStub.port, addr.port)

            // Execute real Test Proxy Connection probe against local loopback proxy stub
            val probeResult = ProxyOkHttpFactory.testProxyConnection(
                baseClient = app.okHttpClient,
                config = activeSettings.proxyConfig,
                probeUrl = "http://connectivitycheck.local.test/generate_204"
            )
            assertTrue("Expected ProxyTestResult.Success, got $probeResult", probeResult is ProxyTestResult.Success)
            val success = probeResult as ProxyTestResult.Success
            assertEquals(204, success.statusCode)
            assertTrue("Expected positive latencyMs, got ${success.latencyMs}", success.latencyMs >= 1L)
            assertEquals(expectedAuth, observedProxyAuth.get())
        } finally {
            proxyStub.close()
            settingsRepo.setProxyConfig(ProxyConfig(type = ProxyType.NONE))
            withTimeout(5.seconds) {
                settingsRepo.settingsFlow.first { it.proxyType == ProxyType.NONE }
            }
        }
    }

    @Test
    fun onDeviceAdBlockEngine_blocksCustomDomainHonorsExceptionAndPerSiteWhitelist() = runBlocking {
        val stamp = System.nanoTime()
        val blockedDomain = "ads-device-$stamp.example.test"
        val exceptionDomain = "safe.$blockedDomain"
        val whitelistedSite = "trusted-portal-$stamp.example.org"
        val blockRule = "||$blockedDomain^"
        val allowRule = "@@||$exceptionDomain^"

        try {
            val addedBlock = app.adBlockFilterManager.addManualRule(blockRule)
            val addedAllow = app.adBlockFilterManager.addManualRule(allowRule)
            assertEquals(blockRule, addedBlock)
            assertEquals(allowRule, addedAllow)

            val adResource = "https://cdn.$blockedDomain/tracker.js"
            val allowedResource = "https://$exceptionDomain/player.js"
            val normalPage = "https://untrusted-site.example.net/article"
            val whitelistedPage = "https://www.$whitelistedSite/watch"

            // 1. Custom domain + subdomain is blocked
            assertTrue(
                "Custom domain rule must block subdomain resource",
                AdBlocker.shouldBlockResource(adResource, pageUrl = normalPage)
            )
            // 2. @@|| exception rule overrides custom block rule
            assertFalse(
                "@@|| exception rule must allow matching resource",
                AdBlocker.shouldBlockResource(allowedResource, pageUrl = normalPage)
            )

            // 3. Adding page host to per-site whitelist bypasses blocking on that site only
            settingsRepo.addAdBlockerWhitelistDomain(whitelistedSite)
            withTimeout(5.seconds) {
                settingsRepo.settingsFlow.first { whitelistedSite in it.adBlockerWhitelistedDomains }
            }
            app.adBlockFilterManager.reloadFromStorage()

            assertFalse(
                "Per-site whitelist must bypass AdBlock on whitelisted host",
                AdBlocker.shouldBlockResource(adResource, pageUrl = whitelistedPage)
            )
            assertTrue(
                "Non-whitelisted sites must still block the custom ad domain",
                AdBlocker.shouldBlockResource(adResource, pageUrl = normalPage)
            )
        } finally {
            runCatching { app.adBlockFilterManager.removeManualRule(blockRule) }
            runCatching { app.adBlockFilterManager.removeManualRule(allowRule) }
            runCatching {
                if (whitelistedSite !in originalSettings.adBlockerWhitelistedDomains) {
                    settingsRepo.toggleAdBlockerWhitelistDomain(whitelistedSite)
                }
            }
            runCatching { app.adBlockFilterManager.reloadFromStorage() }
        }
    }

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>
    )

    private class LoopbackRangeHeaderServer(
        private val payload: ByteArray,
        private val recorded: MutableList<RecordedRequest>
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
                    val parts = requestLine.split(' ')
                    val method = parts.getOrNull(0).orEmpty()
                    val path = parts.getOrNull(1).orEmpty()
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
                    recorded.add(RecordedRequest(method, path, headers))

                    val out = s.getOutputStream()
                    val rangeHeader = headers["range"]
                    if (method.equals("HEAD", ignoreCase = true)) {
                        val resp = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: application/octet-stream\r\n")
                            append("Accept-Ranges: bytes\r\n")
                            append("Content-Length: ${payload.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(resp.toByteArray(Charsets.ISO_8859_1))
                        out.flush()
                        return
                    }

                    if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                        val spec = rangeHeader.removePrefix("bytes=").substringBefore(',')
                        val start = spec.substringBefore('-').toIntOrNull() ?: 0
                        val endRaw = spec.substringAfter('-', "").toIntOrNull() ?: (payload.size - 1)
                        val end = endRaw.coerceAtMost(payload.size - 1)
                        val slice = payload.copyOfRange(start, end + 1)
                        val resp = buildString {
                            append("HTTP/1.1 206 Partial Content\r\n")
                            append("Content-Type: application/octet-stream\r\n")
                            append("Accept-Ranges: bytes\r\n")
                            append("Content-Range: bytes $start-$end/${payload.size}\r\n")
                            append("Content-Length: ${slice.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(resp.toByteArray(Charsets.ISO_8859_1))
                        out.write(slice)
                        out.flush()
                    } else {
                        val resp = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: application/octet-stream\r\n")
                            append("Accept-Ranges: bytes\r\n")
                            append("Content-Length: ${payload.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(resp.toByteArray(Charsets.ISO_8859_1))
                        out.write(payload)
                        out.flush()
                    }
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

    private class LoopbackHttpProxyStub(
        private val observedAuth: AtomicReference<String?>
    ) : AutoCloseable {
        private val running = AtomicBoolean(false)
        private lateinit var serverSocket: ServerSocket
        private val pool: ExecutorService = Executors.newCachedThreadPool()

        val port: Int
            get() = serverSocket.localPort

        fun start() {
            serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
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
                    if (requestLine.isBlank()) return
                    var proxyAuth: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Proxy-Authorization:", ignoreCase = true)) {
                            proxyAuth = line.substringAfter(':').trim()
                        }
                    }
                    val out = s.getOutputStream()
                    if (proxyAuth == null) {
                        val resp = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                            "Proxy-Authenticate: Basic realm=\"SDMDeviceStub\"\r\n" +
                            "Content-Length: 0\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(resp.toByteArray(Charsets.ISO_8859_1))
                    } else {
                        observedAuth.set(proxyAuth)
                        val resp = "HTTP/1.1 204 No Content\r\n" +
                            "Content-Length: 0\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(resp.toByteArray(Charsets.ISO_8859_1))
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
