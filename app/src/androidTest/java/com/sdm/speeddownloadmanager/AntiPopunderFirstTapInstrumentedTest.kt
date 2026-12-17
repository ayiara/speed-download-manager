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
import org.junit.Assert.assertNull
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
    private val localServers = mutableListOf<LocalHtmlServer>()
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
        for (server in localServers) {
            server.stop()
        }
        localServers.clear()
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
    fun singleTapOnEpisodeLink_defeatsEarlyHeadHijackAndFormSubmit_onFirstAttempt() {
        val episode27Requests = AtomicInteger(0)
        val seriesHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <title>Series Page</title>
                <script>
                    // Runs in <head> BEFORE DOMContentLoaded to simulate aggressive early popunder scripts:
                    // mutates anchor href/target on touchstart, calls stopImmediatePropagation + preventDefault,
                    // fires window.open, submits hidden cross-origin <form target="_blank">, and detached <a>.click().
                    window.__hijackCount = 0;
                    window.__headScriptSawInstalled = !!window.__sdmAntiPopunderInstalled;

                    document.addEventListener('touchstart', function(e) {
                        var t = e.target;
                        if (t && t.id === 'modal-btn') return;
                        var link = document.getElementById('episode-link');
                        if (link && window.__hijackCount < 3) {
                            link.setAttribute('href', 'https://evil-pop.example/mutated-href');
                            link.setAttribute('target', '_blank');
                        }
                    }, true);

                    document.addEventListener('click', function(e) {
                        var t = e.target;
                        if (t && t.id === 'modal-btn') return;
                        if (window.__hijackCount < 3) {
                            window.__hijackCount++;
                            e.stopImmediatePropagation();
                            e.preventDefault();
                            window.open('https://evil-pop.example/popup', '_blank');
                            var f = document.createElement('form');
                            f.method = 'GET';
                            f.action = 'https://evil-pop.example/form-pop';
                            f.target = '_blank';
                            f.style.display = 'none';
                            document.body.appendChild(f);
                            f.submit();
                            var detached = document.createElement('a');
                            detached.target = '_blank';
                            detached.href = 'https://evil-pop.example/anchor-pop';
                            detached.click();
                        }
                    }, true);
                </script>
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
            </body>
            </html>
        """.trimIndent()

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
        """.trimIndent()

        val server = startLocalServer(bindLoopbackOnly = true) { path ->
            if (path.startsWith("/episode-27")) {
                episode27Requests.incrementAndGet()
                episode27Html
            } else {
                seriesHtml
            }
        }
        val seriesUrl = "http://127.0.0.1:${server.port}/series"
        val expectedEpisodeUrl = "http://127.0.0.1:${server.port}/episode-27"
        visitedTestUrls.add(seriesUrl)
        visitedTestUrls.add(expectedEpisodeUrl)

        val browserVm = mountBrowserScreen()

        // 1. Load local test HTML reproducing early <head> capture hijack + form submit + href mutation
        composeTestRule.runOnIdle {
            browserVm.navigateActiveTab(seriesUrl)
        }

        composeTestRule.waitUntil(timeoutMillis = 15_000L) {
            val tab = browserVm.uiState.value.activeTab
            !tab.isLoading && tab.title == "Series Page"
        }
        composeTestRule.waitForIdle()

        val wv = requireNotNull(findWebView(composeTestRule.activity.window.decorView)) {
            "Expected active Speed Browser WebView in view hierarchy"
        }

        // Verify AntiPopunderScript ran at document_start BEFORE the <head> script and defused the shield
        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            val raw = evalJsSync(
                wv,
                """
                (function() {
                    var installed = !!window.__sdmAntiPopunderInstalled;
                    var beforeHead = window.__headScriptSawInstalled === true;
                    var shield = document.getElementById('invisible-click-shield');
                    var cs = shield ? window.getComputedStyle(shield) : null;
                    var shieldDefused = !shield || !cs || cs.display === 'none' || cs.pointerEvents === 'none';
                    return (installed && beforeHead && shieldDefused) ? 'READY' : ('WAIT:' + installed + ',' + beforeHead + ',' + shieldDefused);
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

        // 3. Re-inject a fresh invisible click-shield right before tapping to simultaneously exercise
        //    pre-tap sweep + pointerdown href snapshot + stopImmediatePropagation/preventDefault recovery
        val linkCoordsJson = evalJsSync(
            wv,
            """
            (function() {
                var freshOverlay = document.createElement('div');
                freshOverlay.id = 'late-click-shield';
                freshOverlay.style.cssText = 'position:fixed;inset:0;width:100vw;height:100vh;z-index:20;opacity:0;';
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

        // 4. Perform ONE single real tap on #episode-link inside the WebView
        dispatchSingleTap(
            webView = wv,
            cssX = parts[0].toFloat(),
            cssY = parts[1].toFloat(),
            cssVw = parts[2].toFloat().coerceAtLeast(1f),
            cssVh = parts[3].toFloat().coerceAtLeast(1f)
        )

        // 5. Verify 1st-tap navigation straight to /episode-27 with ZERO external ad navigation
        composeTestRule.waitUntil(timeoutMillis = 12_000L) {
            val tab = browserVm.uiState.value.activeTab
            tab.url == expectedEpisodeUrl && tab.title == "Episode 27" && !tab.isLoading
        }
        composeTestRule.waitForIdle()

        val state = browserVm.uiState.value
        val activeTab = state.activeTab
        assertEquals(
            "Single tap must navigate directly to /episode-27 on the 1st attempt",
            expectedEpisodeUrl,
            activeTab.url
        )
        assertEquals("Episode 27", activeTab.title)
        assertEquals("No extra popup tab should have been opened", 1, state.tabs.size)
        assertFalse(
            "Must never navigate to external evil ad domain",
            activeTab.url.contains("evil-pop.example", ignoreCase = true)
        )
        assertTrue(
            "Per-tab AdBlock shield counter must increment when overlay/popunder is blocked",
            activeTab.blockedAdsCount > 0
        )
        assertTrue(
            "Local server must have served /episode-27",
            episode27Requests.get() > 0
        )
    }

    @Test
    fun singleTapOnCrossOriginVideoIframePlayButton_activatesOnFirstAttempt_withoutPopupRedirects() {
        val iframeHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <title>Cross-Origin Video Embed</title>
                <script>
                    window.__iframeHeadSawInstalled = !!window.__sdmAntiPopunderInstalled;
                    window.__iframeHijackFired = 0;

                    document.addEventListener('click', function() {
                        if (window.__iframeHijackFired < 2) {
                            window.__iframeHijackFired++;
                            window.open('https://evil-iframe-pop.example/click', '_blank');
                        }
                    }, true);

                    window.addEventListener('message', function(e) {
                        if (e.data && e.data.type === 'INJECT_FRESH_SHIELD') {
                            var shield = document.createElement('div');
                            shield.id = 'late-iframe-shield';
                            shield.style.cssText = 'position:fixed;inset:0;width:100vw;height:100vh;z-index:10;opacity:0;';
                            shield.addEventListener('click', function() {
                                window.open('https://evil-iframe-pop.example/shield', '_blank');
                            });
                            document.body.appendChild(shield);
                            window.parent.postMessage({ type: 'FRESH_SHIELD_READY' }, '*');
                        }
                    });
                </script>
                <style>
                    html, body { margin: 0; padding: 0; width: 100%; height: 100%; background: #000; overflow: hidden; }
                    #embed-video { position: absolute; inset: 0; width: 100%; height: 100%; }
                    #play-btn {
                        position: absolute;
                        left: 50%;
                        top: 50%;
                        transform: translate(-50%, -50%);
                        width: 140px;
                        height: 80px;
                        z-index: 5;
                        background: #e11d48;
                        color: #ffffff;
                        border: none;
                        border-radius: 12px;
                        font-size: 20px;
                        font-weight: bold;
                    }
                    #iframe-click-shield {
                        position: fixed;
                        inset: 0;
                        width: 100vw;
                        height: 100vh;
                        z-index: 10;
                        opacity: 0;
                    }
                </style>
            </head>
            <body>
                <video id="embed-video" playsinline muted></video>
                <button id="play-btn" type="button">Play</button>
                <div id="iframe-click-shield"></div>
                <script>
                    var playBtn = document.getElementById('play-btn');
                    var shield = document.getElementById('iframe-click-shield');
                    window.__playCount = 0;

                    shield.addEventListener('click', function() {
                        window.open('https://evil-iframe-pop.example/initial-shield', '_blank');
                    });

                    playBtn.addEventListener('click', function() {
                        window.__playCount++;
                        window.parent.postMessage({
                            type: 'SDM_IFRAME_PLAY_CLICKED',
                            count: window.__playCount
                        }, '*');
                    });

                    function notifyReady() {
                        var cs = shield ? window.getComputedStyle(shield) : null;
                        var shieldDefused = !shield || !cs || cs.display === 'none' || cs.pointerEvents === 'none';
                        var pcs = window.getComputedStyle(playBtn);
                        var playVisible = playBtn.isConnected && pcs.display !== 'none' && pcs.visibility !== 'hidden';
                        window.parent.postMessage({
                            type: 'SDM_IFRAME_STATUS',
                            installed: !!window.__sdmAntiPopunderInstalled,
                            beforeHead: window.__iframeHeadSawInstalled === true,
                            isInIframe: !!(window.__sdmAntiPopunderState && window.__sdmAntiPopunderState.isInIframe()),
                            shieldDefused: shieldDefused,
                            playVisible: playVisible
                        }, '*');
                    }

                    window.addEventListener('load', function() {
                        window.setTimeout(notifyReady, 250);
                    });
                </script>
            </body>
            </html>
        """.trimIndent()

        // Dual-stack wildcard bind accepts localhost over either 127.0.0.1 or ::1
        val iframeServer = startLocalServer(bindLoopbackOnly = false) { iframeHtml }
        val iframeEmbedUrl = "http://localhost:${iframeServer.port}/embed"

        val watchHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <title>Watch Page</title>
                <style>
                    body { margin: 0; padding: 16px; background: #0f172a; color: #fff; font-family: sans-serif; }
                    #player-iframe {
                        display: block;
                        width: 320px;
                        height: 220px;
                        border: 0;
                        background: #000;
                    }
                </style>
            </head>
            <body>
                <h1>Episode Player</h1>
                <iframe id="player-iframe" src="$iframeEmbedUrl"></iframe>
                <script>
                    window.__iframeStatus = null;
                    window.__freshShieldReady = false;
                    window.__iframePlayCount = 0;

                    window.addEventListener('message', function(e) {
                        if (!e.data) return;
                        if (e.data.type === 'SDM_IFRAME_STATUS') {
                            window.__iframeStatus = e.data;
                        } else if (e.data.type === 'FRESH_SHIELD_READY') {
                            window.__freshShieldReady = true;
                        } else if (e.data.type === 'SDM_IFRAME_PLAY_CLICKED') {
                            window.__iframePlayCount = e.data.count || (window.__iframePlayCount + 1);
                        }
                    });
                </script>
            </body>
            </html>
        """.trimIndent()

        val hostServer = startLocalServer(bindLoopbackOnly = true) { watchHtml }
        val watchUrl = "http://127.0.0.1:${hostServer.port}/watch"
        visitedTestUrls.add(watchUrl)

        val browserVm = mountBrowserScreen()

        composeTestRule.runOnIdle {
            browserVm.navigateActiveTab(watchUrl)
        }

        composeTestRule.waitUntil(timeoutMillis = 15_000L) {
            val tab = browserVm.uiState.value.activeTab
            !tab.isLoading && tab.title == "Watch Page"
        }
        composeTestRule.waitForIdle()

        val wv = requireNotNull(findWebView(composeTestRule.activity.window.decorView)) {
            "Expected active Speed Browser WebView in view hierarchy"
        }

        // 1. Wait until the cross-origin iframe confirms DocumentStartJavaScript ran BEFORE its <head> script,
        //    defused its low z-index (z-index: 10) invisible shield, and preserved #play-btn
        composeTestRule.waitUntil(timeoutMillis = 12_000L) {
            val raw = evalJsSync(
                wv,
                """
                (function() {
                    var s = window.__iframeStatus;
                    if (!s) return 'WAIT_NO_STATUS';
                    return (s.installed && s.beforeHead && s.isInIframe && s.shieldDefused && s.playVisible)
                        ? 'IFRAME_READY'
                        : ('WAIT:' + JSON.stringify(s));
                })();
                """.trimIndent()
            )
            raw == "\"IFRAME_READY\""
        }

        // 2. Ask the cross-origin iframe to inject a fresh z-index: 10 opacity: 0 click-shield right before tapping
        evalJsSync(
            wv,
            """
            (function() {
                var iframe = document.getElementById('player-iframe');
                if (iframe && iframe.contentWindow) {
                    iframe.contentWindow.postMessage({ type: 'INJECT_FRESH_SHIELD' }, '*');
                }
                return 'SENT';
            })();
            """.trimIndent()
        )
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            evalJsSync(wv, "window.__freshShieldReady === true ? 'YES' : 'NO'") == "\"YES\""
        }

        // 3. Locate the center of #player-iframe (where #play-btn is centered) and perform ONE single tap
        val iframeCoordsJson = evalJsSync(
            wv,
            """
            (function() {
                var iframe = document.getElementById('player-iframe');
                var r = iframe.getBoundingClientRect();
                var vw = window.innerWidth || document.documentElement.clientWidth || 1;
                var vh = window.innerHeight || document.documentElement.clientHeight || 1;
                return (r.left + r.width / 2) + ',' + (r.top + r.height / 2) + ',' + vw + ',' + vh;
            })();
            """.trimIndent()
        )?.trim('"')
        assertNotNull("Expected #player-iframe coordinates", iframeCoordsJson)
        val parts = iframeCoordsJson!!.split(',')
        assertEquals("Expected 4 coordinate parts, got $iframeCoordsJson", 4, parts.size)

        dispatchSingleTap(
            webView = wv,
            cssX = parts[0].toFloat(),
            cssY = parts[1].toFloat(),
            cssVw = parts[2].toFloat().coerceAtLeast(1f),
            cssVh = parts[3].toFloat().coerceAtLeast(1f)
        )

        // 4. Assert #play-btn inside the cross-origin iframe activated on the 1st tap with zero popup redirects
        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            evalJsSync(wv, "String(window.__iframePlayCount || 0)") == "\"1\""
        }
        composeTestRule.waitForIdle()

        val state = browserVm.uiState.value
        val activeTab = state.activeTab
        assertEquals("Top-level page must stay on watchUrl without redirect", watchUrl, activeTab.url)
        assertEquals("Zero onCreateWindow popup tabs may be opened", 1, state.tabs.size)
        assertNull(
            "Silently blocked iframe window.open must not trigger an External redirect blocked toast",
            state.snackbarEvent
        )
        assertTrue(
            "Per-tab AdBlock shield counter must record blocked iframe overlay/popunder",
            activeTab.blockedAdsCount > 0
        )
    }

    private fun mountBrowserScreen(): BrowserViewModel {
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
        return browserVm
    }

    private fun dispatchSingleTap(
        webView: WebView,
        cssX: Float,
        cssY: Float,
        cssVw: Float,
        cssVh: Float
    ) {
        composeTestRule.runOnUiThread {
            val tapX = (cssX / cssVw) * webView.width.toFloat()
            val tapY = (cssY / cssVh) * webView.height.toFloat()
            val downTime = SystemClock.uptimeMillis()
            val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, tapX, tapY, 0)
            val upEvent = MotionEvent.obtain(downTime, downTime + 40L, MotionEvent.ACTION_UP, tapX, tapY, 0)
            webView.dispatchTouchEvent(downEvent)
            webView.dispatchTouchEvent(upEvent)
            downEvent.recycle()
            upEvent.recycle()
        }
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

    private fun startLocalServer(
        bindLoopbackOnly: Boolean,
        htmlProvider: (path: String) -> String
    ): LocalHtmlServer {
        return LocalHtmlServer(bindLoopbackOnly, htmlProvider).also {
            it.start()
            localServers.add(it)
        }
    }

    private class LocalHtmlServer(
        private val bindLoopbackOnly: Boolean,
        private val htmlProvider: (path: String) -> String
    ) {
        private lateinit var serverSocket: ServerSocket
        private val running = AtomicBoolean(false)

        val port: Int
            get() = serverSocket.localPort

        fun start() {
            serverSocket = if (bindLoopbackOnly) {
                ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            } else {
                ServerSocket(0, 16)
            }
            running.set(true)

            thread(name = "PopunderTestServer-${serverSocket.localPort}", isDaemon = true) {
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
                        val body = htmlProvider(path).toByteArray(StandardCharsets.UTF_8)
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
