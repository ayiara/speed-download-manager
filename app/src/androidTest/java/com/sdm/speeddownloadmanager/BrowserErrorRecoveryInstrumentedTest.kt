package com.sdm.speeddownloadmanager

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.browser.BROWSER_ERROR_OVERLAY_TEST_TAG
import com.sdm.speeddownloadmanager.browser.BROWSER_ERROR_RETRY_BUTTON_TEST_TAG
import com.sdm.speeddownloadmanager.browser.BrowserErrorKind
import com.sdm.speeddownloadmanager.browser.BrowserViewModel
import com.sdm.speeddownloadmanager.browser.InAppBrowserScreen
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class BrowserErrorRecoveryInstrumentedTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var localServer: SimpleLoopbackHtmlServer? = null
    private var viewModelStore: ViewModelStore? = null
    private var viewModel: BrowserViewModel? = null
    private val visitedTestUrls = mutableListOf<String>()

    @After
    fun tearDown() {
        localServer?.stop()
        localServer = null
        viewModel?.closeAllTabs()
        viewModelStore?.clear()
        viewModelStore = null
        viewModel = null

        val app = ApplicationProvider.getApplicationContext<SpeedDownloadApp>()
        runBlocking {
            val dao = app.database.browserDao()
            for (url in visitedTestUrls) {
                dao.deleteHistoryByUrl(url)
            }
        }
        visitedTestUrls.clear()
    }

    @Test
    fun unreachableEndpointExitsLoadingWithErrorOverlay_thenRecoversCleanlyOnHealthyLocalServer() {
        val app = ApplicationProvider.getApplicationContext<SpeedDownloadApp>()
        val store = ViewModelStore().also { viewModelStore = it }
        val browserVm = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[BrowserViewModel::class.java].also { viewModel = it }

        // Reserve and immediately release a loopback port so connection fails deterministically
        val probeSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val unreachablePort = probeSocket.localPort
        probeSocket.close()

        val failingUrl = "http://127.0.0.1:$unreachablePort/isp-blocked-sim"
        visitedTestUrls.add(failingUrl)

        composeTestRule.setContent {
            SpeedDownloadManagerTheme {
                InAppBrowserScreen(
                    viewModel = browserVm,
                    isVisible = true,
                    activeDownloadsCount = 0,
                    onOpenDownloadsTab = {},
                    onOpenSettingsTab = {},
                    onRequestDownload = {},
                    onRequestBatchDownload = {},
                    onDownloadSubtitleAsSrt = {}
                )
            }
        }

        // 1. Navigate to unreachable local endpoint -> must NOT stay stuck in isLoading == true
        composeTestRule.runOnIdle {
            browserVm.navigateActiveTab(failingUrl)
        }

        composeTestRule.waitUntil(timeoutMillis = 15_000L) {
            val tab = browserVm.uiState.value.activeTab
            tab.pageError != null && !tab.isLoading
        }
        composeTestRule.waitForIdle()

        val erroredTab = browserVm.uiState.value.activeTab
        assertFalse("Speed Browser must exit isLoading on connection error", erroredTab.isLoading)
        assertNotNull("Speed Browser must expose a recoverable pageError", erroredTab.pageError)
        assertEquals(BrowserErrorKind.NETWORK, erroredTab.pageError?.kind)

        composeTestRule.onNodeWithTag(BROWSER_ERROR_OVERLAY_TEST_TAG).assertIsDisplayed()
        composeTestRule.onNodeWithTag(BROWSER_ERROR_RETRY_BUTTON_TEST_TAG).assertIsDisplayed()

        // 2. Start a healthy local 127.0.0.1 HTTP server (reusing the same port when available so
        //    tapping Retry exercises the exact same URL; falling back to an ephemeral port if taken)
        val server = SimpleLoopbackHtmlServer(
            preferredPort = unreachablePort,
            pageTitle = "Speed Browser Recovery OK"
        ).also {
            it.start()
            localServer = it
        }

        if (server.port == unreachablePort) {
            // Exercise the real Retry button in the Material 3 error overlay
            composeTestRule.onNodeWithTag(BROWSER_ERROR_RETRY_BUTTON_TEST_TAG).performClick()
        } else {
            val healthyUrl = "http://127.0.0.1:${server.port}/healthy-recovery"
            visitedTestUrls.add(healthyUrl)
            composeTestRule.runOnIdle {
                browserVm.navigateActiveTab(healthyUrl)
            }
        }

        // 3. Verify pageError clears, isLoading returns to false, and healthy page finishes loading
        composeTestRule.waitUntil(timeoutMillis = 15_000L) {
            val tab = browserVm.uiState.value.activeTab
            tab.pageError == null &&
                !tab.isLoading &&
                tab.progress >= 0.99f &&
                tab.title == "Speed Browser Recovery OK"
        }
        composeTestRule.waitForIdle()

        val recoveredTab = browserVm.uiState.value.activeTab
        assertNull("pageError must clear after successful recovery", recoveredTab.pageError)
        assertFalse("isLoading must be false once healthy page finishes", recoveredTab.isLoading)
        assertEquals("Speed Browser Recovery OK", recoveredTab.title)
        assertTrue("Healthy page should have been requested from local server", server.servedRequests > 0)
        composeTestRule.onNodeWithTag(BROWSER_ERROR_OVERLAY_TEST_TAG).assertDoesNotExist()
    }

    private class SimpleLoopbackHtmlServer(
        private val preferredPort: Int,
        private val pageTitle: String
    ) {
        private lateinit var serverSocket: ServerSocket
        private val running = AtomicBoolean(false)

        @Volatile
        var servedRequests: Int = 0
            private set

        val port: Int
            get() = serverSocket.localPort

        fun start() {
            serverSocket = runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), preferredPort), 16)
                }
            }.getOrElse {
                ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            }

            running.set(true)
            thread(name = "BrowserRecoveryTestServer", isDaemon = true) {
                val htmlBody = """
                    <!DOCTYPE html>
                    <html>
                    <head><meta charset="utf-8"><title>$pageTitle</title></head>
                    <body><h1>$pageTitle</h1><p>Recovered cleanly.</p></body>
                    </html>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)

                while (running.get() && !serverSocket.isClosed) {
                    val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    runCatching {
                        client.soTimeout = 3_000
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        servedRequests++
                        val headers = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: text/html; charset=utf-8\r\n")
                            append("Content-Length: ${htmlBody.size}\r\n")
                            append("Cache-Control: no-store\r\n")
                            append("Connection: close\r\n\r\n")
                        }.toByteArray(StandardCharsets.US_ASCII)
                        client.getOutputStream().apply {
                            write(headers)
                            write(htmlBody)
                            flush()
                        }
                    }
                    runCatching { client.close() }
                }
            }
        }

        fun stop() {
            running.set(false)
            if (::serverSocket.isInitialized) {
                runCatching { serverSocket.close() }
            }
        }
    }
}
