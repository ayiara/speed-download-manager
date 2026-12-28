package com.sdm.speeddownloadmanager.engine.extractor

import com.sdm.speeddownloadmanager.ui.SmartReAuthAffordance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SilentWebViewMediaResolverTest {

    @Test
    fun inspectInterceptedRequest_capturesExtensionlessTikTokVideoTosAndMergesCookies() {
        val cookieReader = CookieReader { url ->
            when {
                url.contains("v16-webapp-prime.tiktok.com") -> "tt_chain_token=live_token_1; Path=/"
                url.contains("www.tiktok.com") -> "ttwid=web_ttwid_2; msToken=abc123; Domain=.tiktok.com"
                else -> null
            }
        }

        val captured = SilentWebViewMediaResolver.inspectInterceptedRequest(
            requestUrl = "https://v16-webapp-prime.tiktok.com/video/tos/alisg/tos-alisg-pve-0037/oQ123/?a=1988&mime_type=video_mp4",
            requestMethod = "GET",
            requestHeaders = mapOf(
                "Referer" to "https://www.tiktok.com/",
                "Origin" to "https://www.tiktok.com",
                "User-Agent" to "Mozilla/5.0 WebViewTest/1.0"
            ),
            sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/",
            currentPageUrl = "https://www.tiktok.com/@creator/video/7499988877766655544",
            fallbackUserAgent = "Mozilla/5.0 Fallback/1.0",
            cookieReader = cookieReader
        )

        assertNotNull("Expected extensionless TikTok /video/tos/ stream to be captured", captured)
        assertEquals("https://www.tiktok.com/", captured!!.referer)
        assertEquals("https://www.tiktok.com", captured.origin)
        assertEquals("Mozilla/5.0 WebViewTest/1.0", captured.userAgent)
        assertEquals("video/mp4", captured.mimeType)
        val cookie = captured.cookie.orEmpty()
        assertTrue("Expected tt_chain_token in merged cookie", cookie.contains("tt_chain_token=live_token_1"))
        assertTrue("Expected ttwid in merged cookie", cookie.contains("ttwid=web_ttwid_2"))
        assertFalse("Must strip Set-Cookie attributes", cookie.contains("Path="))
        assertFalse("Must strip Set-Cookie attributes", cookie.contains("Domain="))
    }

    @Test
    fun inspectInterceptedRequest_ignoresThumbnailsHlsAndPostRequests() {
        val emptyReader = CookieReader { null }

        val poster = SilentWebViewMediaResolver.inspectInterceptedRequest(
            requestUrl = "https://v16-webapp-prime.tiktok.com/video/tos/cover_poster.jpeg",
            requestMethod = "GET",
            requestHeaders = emptyMap(),
            sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/",
            currentPageUrl = "https://www.tiktok.com/@creator/video/1",
            fallbackUserAgent = "UA",
            cookieReader = emptyReader
        )
        assertNull("Poster images must be ignored", poster)

        val hls = SilentWebViewMediaResolver.inspectInterceptedRequest(
            requestUrl = "https://v16-webapp-prime.tiktok.com/video/tos/master.m3u8",
            requestMethod = "GET",
            requestHeaders = emptyMap(),
            sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/",
            currentPageUrl = "https://www.tiktok.com/@creator/video/1",
            fallbackUserAgent = "UA",
            cookieReader = emptyReader
        )
        assertNull("HLS manifests must be ignored", hls)

        val post = SilentWebViewMediaResolver.inspectInterceptedRequest(
            requestUrl = "https://v16-webapp-prime.tiktok.com/video/tos/stream.mp4",
            requestMethod = "POST",
            requestHeaders = emptyMap(),
            sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/",
            currentPageUrl = "https://www.tiktok.com/@creator/video/1",
            fallbackUserAgent = "UA",
            cookieReader = emptyReader
        )
        assertNull("Non-GET requests must be ignored", post)
    }

    @Test
    fun resolve_destroysWebViewImmediatelyOnSuccess() = runBlocking {
        val destroyCount = AtomicInteger(0)
        val loadedUrls = mutableListOf<String>()

        val resolver = AndroidSilentWebViewMediaResolver(
            mainDispatcher = Dispatchers.Unconfined,
            sessionFactory = SilentWebViewSessionFactory { _, callbacks ->
                object : SilentWebViewSessionHandle {
                    override fun loadUrl(url: String) {
                        loadedUrls.add(url)
                        callbacks.onInterceptedMedia(
                            SilentWebViewResolvedMedia(
                                mediaUrl = "https://v16-webapp-prime.tiktok.com/video/tos/real.mp4",
                                cookie = "tt_chain_token=fresh_ok",
                                referer = "https://www.tiktok.com/",
                                userAgent = "Mozilla/5.0 WebView/1.0"
                            )
                        )
                    }

                    override fun destroy() {
                        destroyCount.incrementAndGet()
                    }
                }
            }
        )

        val result = resolver.resolve("https://vt.tiktok.com/ZSlLg5DFL/", timeoutMs = 5_000L)
        assertTrue(result.isSuccess)
        assertEquals(listOf("https://vt.tiktok.com/ZSlLg5DFL/"), loadedUrls)
        assertEquals("https://v16-webapp-prime.tiktok.com/video/tos/real.mp4", result.getOrThrow().mediaUrl)
        assertEquals("WebView handle must be destroyed exactly once on success", 1, destroyCount.get())
    }

    @Test
    fun resolve_timeoutDestroysWebViewAndReturnsSmartReAuthEligibleError() = runBlocking {
        val destroyCount = AtomicInteger(0)

        val resolver = AndroidSilentWebViewMediaResolver(
            mainDispatcher = Dispatchers.Unconfined,
            sessionFactory = SilentWebViewSessionFactory { _, _ ->
                object : SilentWebViewSessionHandle {
                    override fun loadUrl(url: String) {
                        // Never emits media -> triggers bounded timeout
                    }

                    override fun destroy() {
                        destroyCount.incrementAndGet()
                    }
                }
            }
        )

        val result = resolver.resolve("https://vt.tiktok.com/ZSlLg5DFL/", timeoutMs = 120L)
        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as? SilentWebViewResolveException
        assertNotNull("Expected SilentWebViewResolveException", err)
        assertEquals(SilentWebViewFailureReason.TIMEOUT, err!!.reason)
        assertEquals("WebView handle must be destroyed exactly once on timeout", 1, destroyCount.get())
        assertTrue(
            "Timeout fallback message must keep Smart Re-Auth eligible",
            SmartReAuthAffordance.isEligible(
                sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/",
                mediaUrl = "https://v16-webapp-prime.tiktok.com/video/tos/x.mp4",
                rawError = err.message
            )
        )
    }

    @Test
    fun resolve_cancellationDestroysWebViewImmediatelyAndRethrows() = runBlocking {
        val destroyCount = AtomicInteger(0)

        val resolver = AndroidSilentWebViewMediaResolver(
            mainDispatcher = Dispatchers.Unconfined,
            sessionFactory = SilentWebViewSessionFactory { _, _ ->
                object : SilentWebViewSessionHandle {
                    override fun loadUrl(url: String) = Unit
                    override fun destroy() {
                        destroyCount.incrementAndGet()
                    }
                }
            }
        )

        var caughtCancel = false
        val job = launch(Dispatchers.Default) {
            try {
                resolver.resolve("https://vt.tiktok.com/ZSlLg5DFL/", timeoutMs = 15_000L)
            } catch (ce: CancellationException) {
                caughtCancel = true
                throw ce
            }
        }
        delay(50L)
        job.cancel()
        job.join()

        assertTrue("CancellationException must propagate", caughtCancel)
        assertEquals("WebView handle must be destroyed exactly once on cancellation", 1, destroyCount.get())
    }

    @Test
    fun resolve_captchaWallObservedBeforeTimeout_reportsCaptchaReasonAndDestroysWebView() = runBlocking {
        val destroyCount = AtomicInteger(0)

        val resolver = AndroidSilentWebViewMediaResolver(
            mainDispatcher = Dispatchers.Unconfined,
            sessionFactory = SilentWebViewSessionFactory { _, callbacks ->
                object : SilentWebViewSessionHandle {
                    override fun loadUrl(url: String) {
                        callbacks.onAuthWallObserved(SilentWebViewFailureReason.CAPTCHA_WALL)
                    }

                    override fun destroy() {
                        destroyCount.incrementAndGet()
                    }
                }
            }
        )

        val result = resolver.resolve("https://vt.tiktok.com/ZSlLg5DFL/", timeoutMs = 120L)
        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as? SilentWebViewResolveException
        assertNotNull(err)
        assertEquals(SilentWebViewFailureReason.CAPTCHA_WALL, err!!.reason)
        assertEquals(1, destroyCount.get())
        assertTrue(
            SmartReAuthAffordance.isEligible(
                sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/",
                mediaUrl = "https://v16-webapp-prime.tiktok.com/video/tos/x.mp4",
                rawError = err.message
            )
        )
    }
}
