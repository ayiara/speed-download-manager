package com.sdm.speeddownloadmanager

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.browser.BrowserViewModel
import com.sdm.speeddownloadmanager.browser.InAppBrowserScreen
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class AntiPopunderFirstTapInstrumentedTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: SpeedDownloadApp
    private lateinit var originalSettings: AppSettings
    private var localServer: PopunderScenarioServer? = null
    private var viewModelStore: ViewModelStore? = null
    private var viewModel: BrowserViewModel? = null
    private val visitedTestUrls = mutableListOf<String>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<SpeedDownloadApp>()
        runBlocking {
            originalSettings = app.settingsRepository.settingsFlow.first()
            app.settingsRepository.setAdBlockerDefaultEnabled(true)
            withTimeout(5.seconds) {
                app.settingsRepository.settingsFlow.first { it.adBlockerDefaultEnabled }
            }
        }
        AdBlocker.updateWhitelistedDomains(emptySet())
    }

    @After
    fun tearDown() {
        localServer?.stop()
        localServer = null
        viewModel?.closeAllTabs()
        viewModelStore?.clear()
        viewModelStore = null
        viewModel = null

        runBlocking {
            runCatching {
                app.settingsRepository.setAdBlockerDefaultEnabled(originalSettings.adBlockerDefaultEnabled)
                AdBlocker.updateWhitelistedDomains(originalSettings.adBlockerWhitelistedDomains)
            }
            val dao = app.database.browserDao()
            for (url in visitedTestUrls) {
                runCatching { dao.deleteHistoryByUrl(url) }
            }
        }
        visitedTestUrls.clear()
    }

    @Test
    fun singleTapOnEpisodeLink_navigatesOnFirstAttempt_andPreservesVideoAndModal() {
        val server = PopunderScenarioServer().also {
            it.start()
            localServer = it
        }
        val seriesUrl = "http://127.0.0.1:${server.port}/series"
        val expectedEpisodeUrl = "http://127.0.0.1:${server.port}/episode-27"
        visitedTestUrls.add(seriesUrl)
        visitedTestUrls.add(expectedEpisodeUrl)

        val store = ViewModelStore().also { viewModelStore = it }
        val browserVm = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[BrowserViewModel::class.java].also { viewModel = it }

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

        // 1. Load local test HTML reproducing invisible full-screen overlay + capture-phase popunder hijack
        composeTestRule.runOnIdle {
            browserVm.navigateActiveTab(seriesUrl)
        }

        composeTestRule.waitUntil(timeoutMillis = 15_000L) {
            val tab = browserVm.uiState.value.activeTab
            !tab.isLoading && tab.title == "Series Page"
        }
        composeTestRule.waitForIdle()

        val webView = findWebView(composeTestRule.activity.window.decorView)
        assertNotNull("Expected active Speed Browser WebView in view hierarchy", webView)
        val wv = webView!!

        // Wait until AntiPopunderScript has installed and defused the invisible full-screen overlay
        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            val raw = evalJsSync(
                wv,
                """
                (function() {
                    var installed = !!window.__sdmAntiPopunderInstalled;
                    var shield = document.getElementById('invisible-click-shield');
                    var cs = shield ? window.getComputedStyle(shield) : null;
                    var shieldDefused = !shield || !cs || cs.display === 'none' || cs.pointerEvents === 'none';
                    return installed && shieldDefused ? 'READY' : 'WAIT';
                })();
                """.trimIndent()
            )
            raw == "\"READY\""
        }

        // 2. Verify safety guard: visible <video> and visible modal + button are NOT removed/hidden
        val safetyCheck = evalJsSync(
            wv,
            """
            (function() {
                var video = document.getElementById('test-video');
                var modal = document.getElementById('visible-modal');
                var btn = document.getElementById('modal-btn');
                if (!video || !modal || !btn) return 'MISSING';
                var vcs = window.getComputedStyle(video);
                var mcs = window.getComputedStyle(modal);
                var bcs = window.getComputedStyle(btn);
                var videoOk = video.isConnected && vcs.display !== 'none' && vcs.visibility !== 'hidden';
                var modalOk = modal.isConnected && mcs.display !== 'none' && mcs.visibility !== 'hidden' && mcs.pointerEvents !== 'none';
                var btnOk = btn.isConnected && bcs.display !== 'none' && bcs.pointerEvents !== 'none';
                btn.click();
                var btnClicked = window.__modalBtnClicked === true;
                return (videoOk && modalOk && btnOk && btnClicked) ? 'SAFE_OK' : ('FAIL:' + videoOk + ',' + modalOk + ',' + btnOk + ',' + btnClicked);
            })();
            """.trimIndent()
        )
        assertEquals(
            "Visible <video> and modal button must NOT be removed or broken by overlay defuser",
            "\"SAFE_OK\"",
            safetyCheck
        )

        // 3. Re-inject a fresh invisible click-shield right before tapping to ALSO exercise
        //    immediate capture-phase pre-click sweep + 1st-tap link recovery simultaneously!
        val linkCoordsJson = evalJsSync(
            wv,
            """
            (function() {
                var freshOverlay = document.createElement('div');
                freshOverlay.id = 'late-click-shield';
                freshOverlay.style.cssText = 'position:fixed;inset:0;width:100vw;height:100vh;z-index:2147483647;opacity:0;';
                document.body.appendChild(freshOverlay);

                var link = document.getElementById('episode-link');
                var r = link.getBoundingClientRect();
                var vw = window.innerWidth || document.documentElement.clientWidth || 1;
                var vh = window.innerHeight || document.documentElement.clientHeight || 1;
                return (r.left + r.width / 2) + ',' + (r.top + r.height / 2) + ',' + vw + ',' + vh;
            })();
            """.trimIndent()
        )?.trim('"')
        assertNotNull("Expected #episode-link coordinates", linkCoordsJson)
        val parts = linkCoordsJson!!.split(',')
        assertEquals("Expected 4 coordinate parts, got $linkCoordsJson", 4, parts.size)
        val cssX = parts[0].toFloat()
        val cssY = parts[1].toFloat()
        val cssVw = parts[2].toFloat().coerceAtLeast(1f)
        val cssVh = parts[3].toFloat().coerceAtLeast(1f)

        // 4. Perform ONE single real tap on #episode-link inside the WebView
        composeTestRule.runOnUiThread {
            val tapX = (cssX / cssVw) * wv.width.toFloat()
            val tapY = (cssY / cssVh) * wv.height.toFloat()
            val downTime = SystemClock.uptimeMillis()
            val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, tapX, tapY, 0)
            val upEvent = MotionEvent.obtain(downTime, downTime + 40L, MotionEvent.ACTION_UP, tapX, tapY, 0)
            wv.dispatchTouchEvent(downEvent)
            wv.dispatchTouchEvent(upEvent)
            downEvent.recycle()
            upEvent.recycle()
        }

        // 5. Verify 1st-tap navigation straight to /episode-27 with ZERO external ad navigation
        composeTestRule.waitUntil(timeoutMillis = 12_000L) {
            val tab = browserVm.uiState.value.activeTab
            tab.url == expectedEpisodeUrl && tab.title == "Episode 27" && !tab.isLoading
        }
        composeTestRule.waitForIdle()

        val state = browserVm.uiState.value
        val activeTab = state.activeTab
        assertEquals("Single tap must navigate directly to /episode-27 on the 1st attempt", expectedEpisodeUrl, activeTab.url)
        assertEquals("Episode 27", activeTab.title)
        assertEquals("No extra popup tab should have been opened", 1, state.tabs.size)
        assertFalse(
            "Must never navigate to external evil ad domain",
            activeTab.url.contains("evil-ad-popunder.example", ignoreCase = true)
        )
        assertTrue(
            "Per-tab AdBlock shield counter must increment when overlay/popunder is blocked",
            activeTab.blockedAdsCount > 0
        )
        assertTrue(
            "Local server must have served /episode-27",
            server.episode27Requests.get() > 0
        )
    }

    private fun findWebView(root: View): WebView? {
        if (root is WebView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findWebView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun evalJsSync(webView: WebView, script: String): String? {
        val resultRef = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        composeTestRule.runOnUiThread {
            webView.evaluateJavascript(script) { value ->
                resultRef.set(value)
                latch.countDown()
            }
        }
        latch.await(5, TimeUnit.SECONDS)
        return resultRef.get()
    }

    private class PopunderScenarioServer {
        private lateinit var serverSocket: ServerSocket
        private val running = AtomicBoolean(false)
        val episode27Requests = AtomicInteger(0)

        val port: Int
            get() = serverSocket.localPort

        fun start() {
            serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            running.set(true)

            val seriesHtml = """
                <!DOCTYPE html>
                <html>
                <head>
                    <meta charset="utf-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>Series Page</title>
                    <style>
                        body { margin: 0; padding: 16px; font-family: sans-serif; background: #121212; color: #fff; }
                        #episode-link {
                            display: block;
                            width: 260px;
                            height: 72px;
                            line-height: 72px;
                            text-align: center;
                            background: #2563eb;
                            color: #ffffff;
                            font-size: 20px;
                            text-decoration: none;
                            border-radius: 8px;
                            margin-top: 16px;
                        }
                        #invisible-click-shield {
                            position: fixed;
                            inset: 0;
                            width: 100vw;
                            height: 100vh;
                            z-index: 2147483647;
                            opacity: 0;
                        }
                        #visible-modal {
                            position: fixed;
                            left: 16px;
                            right: 16px;
                            bottom: 16px;
                            z-index: 9999;
                            background: rgba(30, 30, 40, 0.94);
                            color: #fff;
                            padding: 12px;
                            border-radius: 10px;
                        }
                    </style>
                </head>
                <body>
                    <h1>Drama Series</h1>
                    <a id="episode-link" href="/episode-27">Episode 27</a>
                    <div style="margin-top: 16px;">
                        <video id="test-video" width="240" height="120" controls></video>
                    </div>
                    <div id="visible-modal" role="dialog" aria-modal="true">
                        <span>Cookie Notice</span>
                        <button id="modal-btn" type="button" onclick="window.__modalBtnClicked = true;">OK</button>
                    </div>
                    <div id="invisible-click-shield"></div>
                    <script>
                        window.__hijackCount = 0;
                        document.addEventListener('click', function(e) {
                            var target = e.target;
                            if (target && target.id === 'modal-btn') return;
                            if (window.__hijackCount < 3) {
                                window.__hijackCount++;
                                e.preventDefault();
                                window.open('https://evil-ad-popunder.example/click', '_blank');
                                var detached = document.createElement('a');
                                detached.target = '_blank';
                                detached.href = 'https://evil-ad-popunder.example/pop';
                                detached.click();
                            }
                        }, true);
                    </script>
                </body>
                </html>
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)

            val episode27Html = """
                <!DOCTYPE html>
                <html>
                <head>
                    <meta charset="utf-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>Episode 27</title>
                </head>
                <body>
                    <h1>Episode 27 Playing</h1>
                </body>
                </html>
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)

            thread(name = "PopunderTestServer", isDaemon = true) {
                while (running.get() && !serverSocket.isClosed) {
                    val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    runCatching {
                        client.soTimeout = 3_000
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = requestLine.split(' ').getOrNull(1).orEmpty()
                        val body = if (path.startsWith("/episode-27")) {
                            episode27Requests.incrementAndGet()
                            episode27Html
                        } else {
                            seriesHtml
                        }
                        val headers = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: text/html; charset=utf-8\r\n")
                            append("Content-Length: ${body.size}\r\n")
                            append("Cache-Control: no-store\r\n")
                            append("Connection: close\r\n\r\n")
                        }.toByteArray(StandardCharsets.US_ASCII)
                        client.getOutputStream().apply {
                            write(headers)
                            write(body)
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
