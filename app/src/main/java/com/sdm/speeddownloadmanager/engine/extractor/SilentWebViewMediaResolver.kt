package com.sdm.speeddownloadmanager.engine.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.browser.MediaCategory
import com.sdm.speeddownloadmanager.browser.MediaSniffer
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds

/**
 * Fresh media URL + live WebView session package captured silently by [SilentWebViewMediaResolver]
 * for immediate handoff to [com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine] (OkHttp).
 */
data class SilentWebViewResolvedMedia(
    val mediaUrl: String,
    val cookie: String?,
    val referer: String?,
    val userAgent: String,
    val origin: String? = null,
    val mimeType: String? = "video/mp4"
) {
    /**
     * Serializes non-dedicated headers (such as `Origin`) into Room's `customHeadersJson` format
     * without duplicating `Cookie`, `Referer`, or `User-Agent`.
     */
    fun toExtraCustomHeadersJson(): String {
        val cleanOrigin = origin?.trim()?.takeIf { it.isNotEmpty() } ?: return ""
        return CustomHeadersParser.serializeToJson(mapOf("Origin" to cleanOrigin))
    }
}

enum class SilentWebViewFailureReason {
    TIMEOUT,
    LOGIN_WALL,
    CAPTCHA_WALL,
    WEBVIEW_ERROR
}

class SilentWebViewResolveException(
    val reason: SilentWebViewFailureReason,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

/**
 * Layer B automatic fallback seam: resolves a real playable MP4 URL + matching WebView cookies,
 * `User-Agent`, and `Referer` silently in the background when Layer A (`ytdlp_worker.py`) still
 * receives HTTP 401/403 (e.g. Python TLS fingerprint blocked by TikTok CDN).
 */
fun interface SilentWebViewMediaResolver {
    suspend fun resolve(
        sourcePageUrl: String,
        timeoutMs: Long
    ): Result<SilentWebViewResolvedMedia>

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 15_000L

        private val COOKIE_ATTRIBUTE_NAMES = setOf(
            "domain", "path", "expires", "max-age", "samesite", "secure",
            "httponly", "priority", "partitioned", "version", "comment"
        )

        /**
         * Pure, thread-safe request classifier mirroring Speed Browser's `MediaSniffer` +
         * `TikTokMediaCandidate` + `CookieManager` merge logic. Returns a ready-to-download
         * [SilentWebViewResolvedMedia] as soon as a real direct MP4 stream request is observed.
         */
        fun inspectInterceptedRequest(
            requestUrl: String,
            requestMethod: String?,
            requestHeaders: Map<String, String>?,
            sourcePageUrl: String,
            currentPageUrl: String?,
            fallbackUserAgent: String,
            cookieReader: CookieReader
        ): SilentWebViewResolvedMedia? {
            val trimmedUrl = requestUrl.trim()
            if (!trimmedUrl.startsWith("http://", ignoreCase = true) &&
                !trimmedUrl.startsWith("https://", ignoreCase = true)
            ) {
                return null
            }
            val method = requestMethod?.trim()?.uppercase(Locale.US)
            if (method != null && method != "GET") {
                return null
            }

            val isTikTokContext = YtDlpExtractor.isTikTokHost(sourcePageUrl) ||
                TikTokMediaCandidate.isTikTokHost(trimmedUrl)

            var reqReferer: String? = null
            var reqOrigin: String? = null
            var reqUserAgent: String? = null
            if (!requestHeaders.isNullOrEmpty()) {
                for ((key, value) in requestHeaders) {
                    when {
                        key.equals("Referer", ignoreCase = true) -> reqReferer = value
                        key.equals("Origin", ignoreCase = true) -> reqOrigin = value
                        key.equals("User-Agent", ignoreCase = true) -> reqUserAgent = value
                    }
                }
            }

            val effectiveReferer = reqReferer?.trim()?.takeIf { it.isNotEmpty() }
                ?: currentPageUrl?.trim()?.takeIf { it.isNotEmpty() && !it.equals("about:blank", ignoreCase = true) }
                ?: if (isTikTokContext) "https://www.tiktok.com/" else sourcePageUrl.trim().takeIf { it.isNotEmpty() }
            val effectiveOrigin = reqOrigin?.trim()?.takeIf { it.isNotEmpty() }
            val effectiveUserAgent = reqUserAgent?.trim()?.takeIf { it.isNotEmpty() }
                ?: fallbackUserAgent.trim()

            // Reuse Speed Browser's proven MediaSniffer first, plus TikTokMediaCandidate for
            // extensionless signed `/video/tos/` MP4 streams that TikTok's web player requests.
            val sniffed = MediaSniffer.inspect(
                url = trimmedUrl,
                cookie = null,
                referer = effectiveReferer,
                userAgent = effectiveUserAgent,
                origin = effectiveOrigin
            )

            val matchedViaSniffer = sniffed != null &&
                !sniffed.isHls &&
                !sniffed.isDash &&
                !sniffed.isSubtitle &&
                (sniffed.detectedType == DetectedMediaType.DIRECT_VIDEO || sniffed.category == MediaCategory.VIDEO) &&
                TikTokMediaCandidate.isUsableVideoStream(sniffed.url) &&
                (!isTikTokContext || TikTokMediaCandidate.isTikTokHost(sniffed.url))

            val matchedViaTikTokStream = isTikTokContext &&
                TikTokMediaCandidate.isTikTokHost(trimmedUrl) &&
                TikTokMediaCandidate.isUsableVideoStream(trimmedUrl)

            if (!matchedViaSniffer && !matchedViaTikTokStream) {
                return null
            }

            val effectiveCookie = collectMergedSessionCookie(
                mediaUrl = trimmedUrl,
                isTikTokContext = isTikTokContext,
                cookieReader = cookieReader
            )

            val mimeType = when (sniffed?.extension?.lowercase(Locale.US)) {
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                else -> "video/mp4"
            }

            return SilentWebViewResolvedMedia(
                mediaUrl = trimmedUrl,
                cookie = effectiveCookie,
                referer = effectiveReferer,
                userAgent = effectiveUserAgent,
                origin = effectiveOrigin,
                mimeType = mimeType
            )
        }

        internal fun collectMergedSessionCookie(
            mediaUrl: String,
            isTikTokContext: Boolean,
            cookieReader: CookieReader
        ): String? {
            if (!isTikTokContext) {
                return runCatching { cookieReader.get(mediaUrl) }
                    .getOrNull()
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
            val directCookie = runCatching { cookieReader.get(mediaUrl) }.getOrNull()?.trim().orEmpty()
            val tikTokOriginsCookie = YtDlpExtractor.collectTikTokCookies(
                reader = cookieReader,
                extraUrl = mediaUrl
            )
            val merged = LinkedHashMap<String, String>()
            for (raw in listOf(directCookie, tikTokOriginsCookie)) {
                if (raw.isEmpty()) continue
                for (part in raw.split(';')) {
                    val trimmed = part.trim()
                    val eq = trimmed.indexOf('=')
                    if (eq <= 0) continue
                    val name = trimmed.substring(0, eq).trim()
                    val value = trimmed.substring(eq + 1).trim()
                    if (name.isEmpty() || value.isEmpty()) continue
                    if (name.lowercase(Locale.ROOT) in COOKIE_ATTRIBUTE_NAMES) continue
                    merged.putIfAbsent(name, value)
                }
            }
            return merged.entries
                .joinToString("; ") { "${it.key}=${it.value}" }
                .takeIf { it.isNotEmpty() }
        }

        /**
         * Classifies navigation URLs that indicate an explicit login wall or captcha challenge.
         */
        fun detectAuthWallUrl(url: String?): SilentWebViewFailureReason? {
            val lower = url?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (lower.isEmpty()) return null
            if (lower.contains("/captcha") ||
                lower.contains("verifycenter") ||
                lower.contains("secsdk") ||
                lower.contains("verify_captcha")
            ) {
                return SilentWebViewFailureReason.CAPTCHA_WALL
            }
            if (YtDlpExtractor.isTikTokHost(lower) &&
                (lower.contains("/login") || lower.contains("/passport/"))
            ) {
                return SilentWebViewFailureReason.LOGIN_WALL
            }
            return null
        }

        /**
         * Produces a Smart Re-Auth-compatible error message when even Layer B cannot resolve
         * the video (login wall, captcha, timeout, or WebView renderer error).
         */
        fun buildSmartReAuthFallbackMessage(
            reason: SilentWebViewFailureReason,
            originalErrorMessage: String?
        ): String = when (reason) {
            SilentWebViewFailureReason.LOGIN_WALL ->
                "TikTok login required (HTTP 403). Open Smart Re-Auth to sign in and resume."
            SilentWebViewFailureReason.CAPTCHA_WALL ->
                "TikTok captcha verification required (HTTP 403). Open Smart Re-Auth to verify and resume."
            SilentWebViewFailureReason.TIMEOUT ->
                "HTTP 403 Forbidden: silent TikTok resolver timed out. Open Smart Re-Auth to refresh."
            SilentWebViewFailureReason.WEBVIEW_ERROR ->
                originalErrorMessage?.takeIf { it.isNotBlank() }
                    ?: "HTTP 403 Forbidden: silent TikTok resolver failed."
        }
    }
}

/**
 * Abstraction over an offscreen WebView session so timeout/cancellation cleanup can be verified
 * deterministically in pure JVM and Robolectric unit tests.
 */
internal interface SilentWebViewSessionHandle {
    fun loadUrl(url: String)
    fun destroy()
}

internal interface SilentWebViewSessionCallbacks {
    fun onInterceptedMedia(media: SilentWebViewResolvedMedia)
    fun onAuthWallObserved(reason: SilentWebViewFailureReason)
    fun onFatalError(message: String)
}

internal fun interface SilentWebViewSessionFactory {
    fun create(
        sourcePageUrl: String,
        callbacks: SilentWebViewSessionCallbacks
    ): SilentWebViewSessionHandle
}

/**
 * Production Layer B resolver backed by a strictly lazy, ephemeral, offscreen Android [WebView].
 *
 * - Zero initialization at app startup (instantiated `by lazy` only after Layer A fails with 401/403).
 * - Uses `applicationContext` (never holds an Activity reference).
 * - Lays out offscreen at a realistic mobile viewport (`360x640dp`) with autoplay enabled so
 *   TikTok's `<video>` player fires the real signed MP4 request immediately.
 * - Always calls `WebView.destroy()` in a `NonCancellable` Main-thread `finally` block on
 *   completion, timeout, error, or coroutine cancellation.
 */
class AndroidSilentWebViewMediaResolver internal constructor(
    private val mainDispatcher: CoroutineDispatcher,
    private val sessionFactory: SilentWebViewSessionFactory
) : SilentWebViewMediaResolver {

    constructor(
        appContext: Context,
        cookieReader: CookieReader = defaultCookieReader(),
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
    ) : this(
        mainDispatcher = mainDispatcher,
        sessionFactory = createDefaultWebViewFactory(
            appContext = appContext.applicationContext ?: appContext,
            cookieReader = cookieReader
        )
    )

    override suspend fun resolve(
        sourcePageUrl: String,
        timeoutMs: Long
    ): Result<SilentWebViewResolvedMedia> {
        val cleanUrl = sourcePageUrl.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            return Result.failure(
                SilentWebViewResolveException(
                    reason = SilentWebViewFailureReason.WEBVIEW_ERROR,
                    message = "Invalid source page URL for silent WebView resolver"
                )
            )
        }

        val boundedTimeoutMs = timeoutMs.coerceAtLeast(MIN_TIMEOUT_MS)
        val startMs = SystemClock.elapsedRealtime()
        val deferred = CompletableDeferred<Result<SilentWebViewResolvedMedia>>()
        val observedAuthWall = AtomicReference<SilentWebViewFailureReason?>(null)
        val handleRef = AtomicReference<SilentWebViewSessionHandle?>(null)
        val destroyed = AtomicBoolean(false)

        val callbacks = object : SilentWebViewSessionCallbacks {
            override fun onInterceptedMedia(media: SilentWebViewResolvedMedia) {
                deferred.complete(Result.success(media))
            }

            override fun onAuthWallObserved(reason: SilentWebViewFailureReason) {
                observedAuthWall.compareAndSet(null, reason)
            }

            override fun onFatalError(message: String) {
                deferred.complete(
                    Result.failure(
                        SilentWebViewResolveException(
                            reason = observedAuthWall.get() ?: SilentWebViewFailureReason.WEBVIEW_ERROR,
                            message = message
                        )
                    )
                )
            }
        }

        fun destroyHandleOnce() {
            if (destroyed.compareAndSet(false, true)) {
                handleRef.getAndSet(null)?.let { handle ->
                    runCatching { handle.destroy() }
                        .onFailure { AppLog.w(TAG, "Failed to destroy silent WebView handle", it) }
                }
            }
        }

        YtDlpExtractor.logTikTokDebug(
            "SilentWebViewMediaResolver: starting offscreen resolve host=${YtDlpExtractor.hostOf(cleanUrl)} " +
                "timeoutMs=$boundedTimeoutMs"
        )

        return try {
            withContext(mainDispatcher) {
                val handle = sessionFactory.create(cleanUrl, callbacks)
                handleRef.set(handle)
                handle.loadUrl(cleanUrl)
            }

            val result = withTimeout(boundedTimeoutMs.milliseconds) {
                deferred.await()
            }

            val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
            result.onSuccess { media ->
                YtDlpExtractor.logTikTokDebug(
                    "SilentWebViewMediaResolver: RESOLVED mediaHost=${YtDlpExtractor.hostOf(media.mediaUrl)} " +
                        "hasCookie=${!media.cookie.isNullOrBlank()} hasReferer=${!media.referer.isNullOrBlank()} " +
                        "elapsedMs=$elapsedMs"
                )
            }.onFailure { err ->
                YtDlpExtractor.logTikTokDebug(
                    "SilentWebViewMediaResolver: FAILED elapsedMs=$elapsedMs err=${err.message}"
                )
            }
            result
        } catch (tce: TimeoutCancellationException) {
            val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
            val wallReason = observedAuthWall.get() ?: SilentWebViewFailureReason.TIMEOUT
            YtDlpExtractor.logTikTokDebug(
                "SilentWebViewMediaResolver: TIMED OUT reason=$wallReason elapsedMs=$elapsedMs " +
                    "sourceHost=${YtDlpExtractor.hostOf(cleanUrl)}"
            )
            Result.failure(
                SilentWebViewResolveException(
                    reason = wallReason,
                    message = SilentWebViewMediaResolver.buildSmartReAuthFallbackMessage(
                        reason = wallReason,
                        originalErrorMessage = null
                    ),
                    cause = tce
                )
            )
        } catch (ce: CancellationException) {
            YtDlpExtractor.logTikTokDebug(
                "SilentWebViewMediaResolver: CANCELLED sourceHost=${YtDlpExtractor.hostOf(cleanUrl)}"
            )
            throw ce
        } catch (t: Throwable) {
            val wallReason = observedAuthWall.get() ?: SilentWebViewFailureReason.WEBVIEW_ERROR
            YtDlpExtractor.logTikTokDebug(
                "SilentWebViewMediaResolver: ERROR reason=$wallReason err=${t.javaClass.simpleName}: ${t.message}"
            )
            Result.failure(
                SilentWebViewResolveException(
                    reason = wallReason,
                    message = t.message ?: "Silent WebView resolver failed",
                    cause = t
                )
            )
        } finally {
            withContext(NonCancellable + mainDispatcher) {
                destroyHandleOnce()
            }
        }
    }

    companion object {
        private const val TAG = "SDM_SILENT_WV_RESOLVER"
        private const val MIN_TIMEOUT_MS = 100L
        private const val OFFSCREEN_WIDTH_DP = 360
        private const val OFFSCREEN_HEIGHT_DP = 640

        private const val AUTOPLAY_AND_WALL_CHECK_JS = """
            (function() {
                try {
                    var videos = document.querySelectorAll('video');
                    for (var i = 0; i < videos.length; i++) {
                        try {
                            videos[i].muted = true;
                            videos[i].playsInline = true;
                            var p = videos[i].play();
                            if (p && typeof p.catch === 'function') { p.catch(function(){}); }
                        } catch (e) {}
                    }
                    if (document.querySelector('#captcha-verify-container, .captcha_verify_container, [id*="captcha-verify"]')) {
                        return 'CAPTCHA';
                    }
                } catch (e) {}
                return 'OK';
            })();
        """

        @SuppressLint("SetJavaScriptEnabled")
        private fun createDefaultWebViewFactory(
            appContext: Context,
            cookieReader: CookieReader
        ): SilentWebViewSessionFactory = SilentWebViewSessionFactory { sourcePageUrl, callbacks ->
            val mobileUa = BrowserUserAgentProvider.getMobileUserAgent(appContext)
            val currentPageUrl = AtomicReference(sourcePageUrl)
            val completed = AtomicBoolean(false)

            val webView = WebView(appContext).apply {
                val density = appContext.resources?.displayMetrics?.density?.takeIf { it > 0f } ?: 2f
                val widthPx = (OFFSCREEN_WIDTH_DP * density).toInt().coerceAtLeast(360)
                val heightPx = (OFFSCREEN_HEIGHT_DP * density).toInt().coerceAtLeast(640)
                measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
                )
                layout(0, 0, widthPx, heightPx)

                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.userAgentString = mobileUa
                BrowserUserAgentProvider.stripRequestedWithHeader(settings)

                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        if (completed.get()) return null
                        val reqUrl = request?.url?.toString()?.trim() ?: return null
                        val media = SilentWebViewMediaResolver.inspectInterceptedRequest(
                            requestUrl = reqUrl,
                            requestMethod = request.method,
                            requestHeaders = request.requestHeaders,
                            sourcePageUrl = sourcePageUrl,
                            currentPageUrl = currentPageUrl.get(),
                            fallbackUserAgent = mobileUa,
                            cookieReader = cookieReader
                        )
                        if (media != null && completed.compareAndSet(false, true)) {
                            callbacks.onInterceptedMedia(media)
                        }
                        return null
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        if (!url.isNullOrBlank()) {
                            currentPageUrl.set(url)
                            SilentWebViewMediaResolver.detectAuthWallUrl(url)?.let { reason ->
                                callbacks.onAuthWallObserved(reason)
                            }
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (completed.get()) return
                        if (!url.isNullOrBlank()) {
                            currentPageUrl.set(url)
                            SilentWebViewMediaResolver.detectAuthWallUrl(url)?.let { reason ->
                                callbacks.onAuthWallObserved(reason)
                            }
                        }
                        view?.evaluateJavascript(AUTOPLAY_AND_WALL_CHECK_JS) { rawResult ->
                            if (rawResult?.contains("CAPTCHA", ignoreCase = true) == true) {
                                callbacks.onAuthWallObserved(SilentWebViewFailureReason.CAPTCHA_WALL)
                            }
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        if (completed.compareAndSet(false, true)) {
                            callbacks.onFatalError(
                                "Silent WebView renderer terminated (didCrash=${detail?.didCrash()})"
                            )
                        }
                        return true
                    }
                }
                onResume()
            }

            object : SilentWebViewSessionHandle {
                override fun loadUrl(url: String) {
                    webView.loadUrl(url)
                }

                override fun destroy() {
                    completed.set(true)
                    runCatching { webView.stopLoading() }
                    runCatching { webView.webViewClient = NoOpWebViewClient }
                    runCatching { webView.loadUrl("about:blank") }
                    runCatching { webView.onPause() }
                    runCatching { webView.removeAllViews() }
                    runCatching { webView.destroy() }
                }
            }
        }

        private fun defaultCookieReader(): CookieReader = CookieReader { url ->
            runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        }

        private object NoOpWebViewClient : WebViewClient() {
            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean = true
        }
    }
}
