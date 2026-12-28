package com.sdm.speeddownloadmanager.engine.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds

/**
 * Bounded silent offscreen WebView photo gallery fallback used when Python HTML extraction is
 * blocked by a JS challenge, anti-bot gate, or session requirement on TikTok Photo Mode or
 * Instagram Photo/Carousel posts. Always destroys its WebView on completion, timeout, or cancel.
 */
fun interface SilentWebViewPhotoGalleryResolver {
    suspend fun resolvePhotoGallery(
        url: String,
        platform: String,
        timeoutMs: Long
    ): Result<PhotoGalleryResult>

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 15_000L

        /**
         * Pure parser turning the JSON snapshot evaluated inside the offscreen WebView into
         * either a [PhotoGalleryResult], a structured [ExtractorAccessException], or `null` if
         * hydration is still in progress.
         */
        fun parseDomSnapshot(
            rawEvalResult: String?,
            platform: String,
            fallbackPageUrl: String,
            userAgent: String,
            cookieReader: CookieReader,
            allowOgFallback: Boolean = true,
            allowDomFallback: Boolean = true
        ): DomSnapshotOutcome {
            val unquoted = unquoteJsEvalResult(rawEvalResult) ?: return DomSnapshotOutcome.Pending
            val snapshot = runCatching { JSONObject(unquoted) }.getOrNull()
                ?: return DomSnapshotOutcome.Pending

            val finalUrl = snapshot.optString("url", "").trim().ifEmpty { fallbackPageUrl }
            val pageTitle = snapshot.optString("title", "").trim().takeIf { it.isNotEmpty() }
            val author = snapshot.optString("author", "").trim().takeIf { it.isNotEmpty() }
            val audioUrl = snapshot.optString("audioUrl", "").trim().takeIf { it.isNotEmpty() }
            val wallKind = snapshot.optString("wall", "").trim().uppercase(Locale.ROOT)
            val hasNextButton = snapshot.optBoolean("hasNextButton", false)
            val ogFallbackOnly = snapshot.optBoolean("ogFallbackOnly", false)
            val readyState = snapshot.optString("readyState", "").trim().lowercase(Locale.ROOT)

            val headers = buildSessionHeaders(
                platform = platform,
                pageUrl = finalUrl,
                userAgent = userAgent,
                cookieReader = cookieReader
            )

            // 1. Try structured JSON blobs first (intercepted GraphQL/API, application/json, and inline contextJSON).
            var bestJsonGallery: PhotoGalleryResult? = null
            fun considerJsonGallery(candidate: PhotoGalleryResult?) {
                if (candidate == null || candidate.items.isEmpty()) return
                val tagged = candidate.copy(extractionSource = PhotoGalleryHtmlParser.SOURCE_WEBVIEW_JSON)
                val current = bestJsonGallery
                if (current == null || tagged.items.size > current.items.size) {
                    bestJsonGallery = tagged
                }
            }

            fun inspectJsonArray(arr: org.json.JSONArray?, isRawHtmlScript: Boolean = false) {
                if (arr == null) return
                for (i in 0 until arr.length()) {
                    val blob = arr.optString(i, "").trim()
                    if (blob.length < 20) continue
                    val parsed = when (platform) {
                        PhotoGalleryHtmlParser.PLATFORM_TIKTOK ->
                            PhotoGalleryHtmlParser.parseTikTokPhotoGalleryFromJson(blob, finalUrl, headers)
                        PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM -> if (isRawHtmlScript) {
                            PhotoGalleryHtmlParser.parseInstagramPhotoGalleryFromHtml(
                                html = blob,
                                pageUrl = finalUrl,
                                headers = headers,
                                structuredSourceOverride = PhotoGalleryHtmlParser.SOURCE_WEBVIEW_JSON
                            )?.takeIf { it.extractionSource == PhotoGalleryHtmlParser.SOURCE_WEBVIEW_JSON }
                        } else {
                            PhotoGalleryHtmlParser.parseInstagramPhotoGalleryFromJson(
                                jsonText = blob,
                                pageUrl = finalUrl,
                                headers = headers,
                                extractionSource = PhotoGalleryHtmlParser.SOURCE_WEBVIEW_JSON
                            )
                        }
                        else -> null
                    }
                    considerJsonGallery(parsed)
                }
            }

            inspectJsonArray(snapshot.optJSONArray("interceptedBlobs"), isRawHtmlScript = false)
            inspectJsonArray(snapshot.optJSONArray("jsonBlobs"), isRawHtmlScript = false)
            inspectJsonArray(snapshot.optJSONArray("rawScriptBlobs"), isRawHtmlScript = true)

            val resolvedJson = bestJsonGallery
            if (resolvedJson != null &&
                (resolvedJson.items.size > 1 || platform != PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM || !hasNextButton)
            ) {
                return DomSnapshotOutcome.Resolved(resolvedJson)
            }

            // 2. Collect scraped DOM slide images (e.g. hydrated carousel `<img>` elements or `og:image`).
            val domImages = mutableListOf<String>()
            val imgArr = snapshot.optJSONArray("images")
            if (imgArr != null) {
                for (i in 0 until imgArr.length()) {
                    val u = imgArr.optString(i, "").trim()
                    if (u.isNotEmpty()) domImages.add(u)
                }
            }

            // 2a. On Instagram, if a visible carousel Next button is present and structured JSON did not
            //     already give us all slides, step through the carousel in a bounded loop to collect all slides.
            if (platform == PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM && hasNextButton) {
                return DomSnapshotOutcome.NeedsCarouselStepping(
                    initialImages = domImages,
                    pageTitle = pageTitle,
                    author = author,
                    finalUrl = finalUrl,
                    headers = headers,
                    fallbackGallery = resolvedJson
                )
            }

            if (domImages.isNotEmpty()) {
                if (ogFallbackOnly && !allowOgFallback) {
                    return DomSnapshotOutcome.Pending
                }
                if (platform == PhotoGalleryHtmlParser.PLATFORM_TIKTOK &&
                    !allowDomFallback &&
                    readyState != "complete"
                ) {
                    return DomSnapshotOutcome.Pending
                }
                val source = if (ogFallbackOnly) {
                    PhotoGalleryHtmlParser.SOURCE_OG_IMAGE_FALLBACK
                } else {
                    PhotoGalleryHtmlParser.SOURCE_WEBVIEW_DOM
                }
                val built = PhotoGalleryHtmlParser.buildFromScrapedDomImages(
                    platform = platform,
                    pageUrl = finalUrl,
                    pageTitle = pageTitle,
                    author = author,
                    imageUrls = domImages,
                    audioUrl = audioUrl,
                    headers = headers,
                    extractionSource = source
                )
                if (built != null) {
                    return DomSnapshotOutcome.Resolved(built)
                }
            }

            if (resolvedJson != null) {
                return DomSnapshotOutcome.Resolved(resolvedJson)
            }

            // 3. Report explicit login or private wall if observed and no slides were found.
            val accessWall = when (wallKind) {
                "PRIVATE" -> ExtractorAccessErrorKind.PRIVATE_POST
                "LOGIN" -> ExtractorAccessErrorKind.LOGIN_REQUIRED
                else -> if (platform == PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM) {
                    PhotoGalleryHtmlParser.detectInstagramAccessWall(
                        html = snapshot.optString("bodySnippet", ""),
                        finalUrl = finalUrl
                    )
                } else {
                    null
                }
            }
            if (accessWall != null) {
                return DomSnapshotOutcome.AccessWall(accessWall)
            }

            return DomSnapshotOutcome.Pending
        }

        private fun buildSessionHeaders(
            platform: String,
            pageUrl: String,
            userAgent: String,
            cookieReader: CookieReader
        ): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            if (userAgent.isNotBlank()) map["User-Agent"] = userAgent.trim()
            map["Referer"] = if (platform == PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM) {
                "https://www.instagram.com/"
            } else {
                "https://www.tiktok.com/"
            }
            val cookie = when (platform) {
                PhotoGalleryHtmlParser.PLATFORM_TIKTOK ->
                    YtDlpExtractor.collectTikTokCookies(cookieReader, extraUrl = pageUrl)
                PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM ->
                    YtDlpExtractor.collectInstagramCookies(cookieReader, extraUrl = pageUrl)
                else -> runCatching { cookieReader.get(pageUrl) }.getOrNull().orEmpty()
            }.trim()
            if (cookie.isNotEmpty()) {
                map["Cookie"] = cookie
            }
            return map
        }

        internal fun unquoteJsEvalResult(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return null
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
            if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
                return runCatching {
                    JSONObject("{\"v\":$trimmed}").optString("v", "").takeIf { it.isNotEmpty() }
                }.getOrNull()
            }
            return trimmed
        }
    }
}

sealed interface DomSnapshotOutcome {
    data object Pending : DomSnapshotOutcome
    data class Resolved(val gallery: PhotoGalleryResult) : DomSnapshotOutcome
    data class NeedsCarouselStepping(
        val initialImages: List<String>,
        val pageTitle: String?,
        val author: String?,
        val finalUrl: String,
        val headers: Map<String, String>,
        val fallbackGallery: PhotoGalleryResult? = null
    ) : DomSnapshotOutcome
    data class AccessWall(val kind: ExtractorAccessErrorKind) : DomSnapshotOutcome
}

internal interface PhotoWebViewSessionHandle {
    fun loadUrl(url: String)
    fun destroy()
}

internal interface PhotoWebViewSessionCallbacks {
    fun onResolved(gallery: PhotoGalleryResult)
    fun onAccessWall(kind: ExtractorAccessErrorKind)
    fun onFatalError(message: String)
}

internal fun interface PhotoWebViewSessionFactory {
    fun create(
        targetUrl: String,
        platform: String,
        callbacks: PhotoWebViewSessionCallbacks
    ): PhotoWebViewSessionHandle
}

/**
 * Production offscreen Android [WebView] photo gallery resolver.
 *
 * Strictly lazy (never initialized in `SpeedDownloadApp.onCreate()`), shares Speed Browser's
 * `CookieManager` session cookies, runs within a bounded timeout, and guarantees `WebView.destroy()`
 * on completion, timeout, error, or coroutine cancellation.
 */
class AndroidSilentWebViewPhotoGalleryResolver internal constructor(
    private val mainDispatcher: CoroutineDispatcher,
    private val sessionFactory: PhotoWebViewSessionFactory
) : SilentWebViewPhotoGalleryResolver {

    constructor(
        appContext: Context,
        cookieReader: CookieReader = defaultCookieReader(),
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
    ) : this(
        mainDispatcher = mainDispatcher,
        sessionFactory = createDefaultFactory(
            appContext = appContext.applicationContext ?: appContext,
            cookieReader = cookieReader
        )
    )

    override suspend fun resolvePhotoGallery(
        url: String,
        platform: String,
        timeoutMs: Long
    ): Result<PhotoGalleryResult> {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            return Result.failure(IOException("Invalid URL for silent photo resolver"))
        }

        val boundedTimeoutMs = timeoutMs.coerceAtLeast(MIN_TIMEOUT_MS)
        val startNanos = System.nanoTime()
        val deferred = CompletableDeferred<Result<PhotoGalleryResult>>()
        val observedWall = AtomicReference<ExtractorAccessErrorKind?>(null)
        val handleRef = AtomicReference<PhotoWebViewSessionHandle?>(null)
        val destroyed = AtomicBoolean(false)

        val callbacks = object : PhotoWebViewSessionCallbacks {
            override fun onResolved(gallery: PhotoGalleryResult) {
                deferred.complete(Result.success(gallery))
            }

            override fun onAccessWall(kind: ExtractorAccessErrorKind) {
                observedWall.compareAndSet(null, kind)
            }

            override fun onFatalError(message: String) {
                val wall = observedWall.get()
                val err: Throwable = if (wall != null) {
                    ExtractorAccessException(kind = wall, platform = platform, message = message)
                } else {
                    IOException(message)
                }
                deferred.complete(Result.failure(err))
            }
        }

        fun destroyHandleOnce() {
            if (destroyed.compareAndSet(false, true)) {
                handleRef.getAndSet(null)?.let { handle ->
                    runCatching { handle.destroy() }
                        .onFailure { AppLog.w(TAG, "Failed to destroy silent photo WebView", it) }
                }
            }
        }

        return try {
            withContext(mainDispatcher) {
                val handle = sessionFactory.create(cleanUrl, platform, callbacks)
                handleRef.set(handle)
                handle.loadUrl(cleanUrl)
            }

            withTimeout(boundedTimeoutMs.milliseconds) {
                deferred.await()
            }
        } catch (tce: TimeoutCancellationException) {
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            val wall = observedWall.get()
            if (wall != null) {
                logPhotoDebug(
                    "Silent WebView hit access wall before timeout: platform=$platform " +
                        "resolvedUrl=$cleanUrl webviewMs=$elapsedMs wall=$wall"
                )
                Result.failure(
                    ExtractorAccessException(
                        kind = wall,
                        platform = platform,
                        message = "Login or private post gate detected on $platform",
                        cause = tce
                    )
                )
            } else {
                logPhotoDebug(
                    "Silent WebView timed out: platform=$platform resolvedUrl=$cleanUrl " +
                        "webviewMs=$elapsedMs reason=timeout_after_${boundedTimeoutMs}ms"
                )
                Result.failure(IOException("Silent photo gallery extraction timed out", tce))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            logPhotoDebug(
                "Silent WebView error: platform=$platform resolvedUrl=$cleanUrl " +
                    "webviewMs=$elapsedMs reason=${t.javaClass.simpleName}:${t.message.orEmpty()}"
            )
            Result.failure(t)
        } finally {
            withContext(NonCancellable + mainDispatcher) {
                destroyHandleOnce()
            }
        }
    }

    companion object {
        private const val TAG = "SDM_SILENT_PHOTO_WV"
        private const val PHOTO_LOG_TAG = "PhotoExtractor"
        private const val MIN_TIMEOUT_MS = 100L
        private const val OFFSCREEN_WIDTH_DP = 360
        private const val OFFSCREEN_HEIGHT_DP = 640
        private const val TIKTOK_OFFSCREEN_WIDTH_DP = 1024
        private const val TIKTOK_OFFSCREEN_HEIGHT_DP = 768
        private const val MAX_HYDRATION_POLLS = 5
        private const val POLL_DELAY_MS = 1_500L
        private const val TIKTOK_MAX_HYDRATION_POLLS = 35
        private const val TIKTOK_POLL_DELAY_MS = 350L
        private const val TIKTOK_SAFETY_POLL_START_MS = 400L
        private const val MAX_CAROUSEL_STEPS = 20
        private const val CAROUSEL_STEP_DELAY_MS = 300L

        private val BLOCKED_TRACKER_HOST_SUBSTRINGS = listOf(
            "mon.tiktokv.com",
            "mon-va.tiktokv.com",
            "mcs-sg.tiktokv.com",
            "mcs-va.tiktokv.com",
            "log.tiktokv.com",
            "log-va.tiktokv.com",
            "analytics.tiktok.com",
            "mssdk",
            "google-analytics.com",
            "googletagmanager.com",
            "doubleclick.net",
            "facebook.net",
            "sentry.io"
        )

        private val BLOCKED_SUBRESOURCE_EXTENSIONS = listOf(
            ".woff2",
            ".woff",
            ".ttf",
            ".otf",
            ".eot",
            ".mp4",
            ".m4s",
            ".ts",
            ".m3u8",
            ".mpd",
            ".webm",
            ".mov",
            ".aac",
            ".mp3",
            ".m4a"
        )

        /**
         * Explicitly blocks non-HTTP(S) navigation schemes (`intent://`, `snssdk*://`, `tiktok://`,
         * `market://`, etc.) so silent offscreen WebViews never stall attempting to launch external
         * apps. Allows `http://`, `https://`, and `about:blank` (for teardown).
         */
        internal fun shouldBlockNavigationUrl(url: String?): Boolean {
            val raw = url?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (raw.isEmpty() || raw == "about:blank") return false
            if (raw.startsWith("http://") || raw.startsWith("https://")) return false
            return true
        }

        /**
         * Blocks heavy non-essential sub-resources (analytics/trackers, web fonts, and video/audio
         * media segments) during TikTok photo extraction so the DOM and
         * `__UNIVERSAL_DATA_FOR_REHYDRATION__` hydrate rapidly.
         */
        internal fun shouldBlockSubresource(url: String?, platform: String): Boolean {
            if (platform != PhotoGalleryHtmlParser.PLATFORM_TIKTOK) return false
            val raw = url?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (!raw.startsWith("http://") && !raw.startsWith("https://")) return false
            val uri = runCatching { URI(raw) }.getOrNull()
            val host = uri?.host?.lowercase(Locale.ROOT).orEmpty()
            val path = uri?.rawPath?.lowercase(Locale.ROOT)
                ?: raw.substringBefore('?').substringBefore('#')
            if (BLOCKED_TRACKER_HOST_SUBSTRINGS.any { host.contains(it) }) {
                return true
            }
            if (path.contains("/monitor_browser/") || path.contains("/service/2/app_log")) {
                return true
            }
            return BLOCKED_SUBRESOURCE_EXTENSIONS.any { path.endsWith(it) }
        }

        internal fun resolveWebViewUserAgent(appContext: Context, platform: String): String {
            return if (platform == PhotoGalleryHtmlParser.PLATFORM_TIKTOK) {
                BrowserUserAgentProvider.getDesktopUserAgent(appContext)
            } else {
                BrowserUserAgentProvider.getMobileUserAgent(appContext)
            }
        }

        private const val INSTALL_NETWORK_INTERCEPTOR_JS = """
            (function() {
                try {
                    if (window.__sdmIgHookInstalled) return;
                    window.__sdmIgHookInstalled = true;
                    window.__sdmInterceptedJsonBlobs = window.__sdmInterceptedJsonBlobs || [];
                    function recordBlob(text) {
                        if (!text || typeof text !== 'string' || text.length < 40 || text.length > 1500000) return;
                        if (text.indexOf('carousel_media') >= 0 ||
                            text.indexOf('edge_sidecar_to_children') >= 0 ||
                            text.indexOf('xdt_api__v1__media__shortcode__web_info') >= 0 ||
                            text.indexOf('xdt_shortcode_media') >= 0 ||
                            text.indexOf('shortcode_media') >= 0) {
                            if (window.__sdmInterceptedJsonBlobs.length < 12) {
                                window.__sdmInterceptedJsonBlobs.push(text);
                            }
                        }
                    }
                    if (typeof window.fetch === 'function') {
                        var origFetch = window.fetch;
                        window.fetch = function() {
                            var p = origFetch.apply(this, arguments);
                            try {
                                p.then(function(resp) {
                                    try {
                                        var u = (resp && resp.url) ? String(resp.url) : '';
                                        if (u.indexOf('graphql') >= 0 || u.indexOf('/api/v1/media') >= 0 || u.indexOf('web_info') >= 0 || u.indexOf('instagram.com') >= 0) {
                                            resp.clone().text().then(recordBlob).catch(function(){});
                                        }
                                    } catch (e) {}
                                }).catch(function(){});
                            } catch (e) {}
                            return p;
                        };
                    }
                    if (window.XMLHttpRequest && window.XMLHttpRequest.prototype) {
                        var origOpen = window.XMLHttpRequest.prototype.open;
                        var origSend = window.XMLHttpRequest.prototype.send;
                        window.XMLHttpRequest.prototype.open = function(method, url) {
                            this.__sdmUrl = url ? String(url) : '';
                            return origOpen.apply(this, arguments);
                        };
                        window.XMLHttpRequest.prototype.send = function() {
                            this.addEventListener('load', function() {
                                try {
                                    var u = this.__sdmUrl || '';
                                    if (u.indexOf('graphql') >= 0 || u.indexOf('/api/v1/media') >= 0 || u.indexOf('web_info') >= 0) {
                                        recordBlob(this.responseText);
                                    }
                                } catch (e) {}
                            });
                            return origSend.apply(this, arguments);
                        };
                    }
                } catch (e) {}
            })();
        """

        private const val FIND_IG_NEXT_BUTTON_FN_JS = """
            function __sdmFindIgNextButton() {
                var selectors = [
                    'button[aria-label="Next"]',
                    'button[aria-label="Berikutnya"]',
                    'button[aria-label="Next slide"]',
                    'button[aria-label="Siguiente"]',
                    'button[aria-label="Suivant"]',
                    'button[aria-label="Weiter"]',
                    'button[aria-label="Próximo"]',
                    'a.coreSpriteRightChevron',
                    'button.coreSpriteRightChevron',
                    '[aria-label="Next"][role="button"]',
                    '[aria-label="Berikutnya"][role="button"]'
                ];
                for (var i = 0; i < selectors.length; i++) {
                    var btn = document.querySelector(selectors[i]);
                    if (btn && !btn.disabled && btn.offsetParent !== null) {
                        return btn;
                    }
                }
                var btns = document.querySelectorAll('article button[aria-label], main button[aria-label], div[role="presentation"] button[aria-label]');
                for (var j = 0; j < btns.length; j++) {
                    var lbl = (btns[j].getAttribute('aria-label') || '').trim().toLowerCase();
                    if ((lbl === 'next' || lbl === 'berikutnya' || lbl.indexOf('next') === 0) && !btns[j].disabled && btns[j].offsetParent !== null) {
                        return btns[j];
                    }
                }
                return null;
            }
        """

        private const val CLICK_IG_CAROUSEL_NEXT_JS = """
            (function() {
                try {
                    $FIND_IG_NEXT_BUTTON_FN_JS
                    var btn = __sdmFindIgNextButton();
                    if (!btn) return false;
                    btn.click();
                    return true;
                } catch (e) {
                    return false;
                }
            })();
        """

        private const val EXTRACT_PHOTO_DOM_JS = """
            (function() {
                try {
                    $FIND_IG_NEXT_BUTTON_FN_JS
                    var res = {
                        url: window.location.href || '',
                        title: document.title || '',
                        readyState: document.readyState || '',
                        author: '',
                        audioUrl: '',
                        wall: '',
                        bodySnippet: '',
                        hasNextButton: false,
                        ogFallbackOnly: false,
                        interceptedBlobs: [],
                        jsonBlobs: [],
                        rawScriptBlobs: [],
                        images: []
                    };
                    var hrefLower = res.url.toLowerCase();
                    if (hrefLower.indexOf('/accounts/login') >= 0 || hrefLower.indexOf('/login') >= 0) {
                        res.wall = 'LOGIN';
                    }
                    var bodyText = (document.body && document.body.innerText) ? document.body.innerText.slice(0, 1500) : '';
                    res.bodySnippet = bodyText;
                    var lowerBody = bodyText.toLowerCase();
                    if (lowerBody.indexOf('this account is private') >= 0 || lowerBody.indexOf('akun ini bersifat pribadi') >= 0) {
                        res.wall = 'PRIVATE';
                    } else if (document.querySelector('input[name="username"]') && document.querySelector('input[name="password"]')) {
                        res.wall = 'LOGIN';
                    } else if (document.querySelector('#captcha-verify-container, .captcha_verify_container')) {
                        res.wall = 'LOGIN';
                    }

                    res.hasNextButton = !!__sdmFindIgNextButton();

                    var userEl = document.querySelector('.UsernameText, article header a[href^="/"], main header a[href^="/"]');
                    if (userEl && userEl.textContent) {
                        var uTxt = userEl.textContent.trim();
                        if (uTxt && uTxt.length <= 64 && uTxt.indexOf(' ') < 0) {
                            res.author = uTxt.replace(/^@/, '');
                        }
                    }

                    if (Array.isArray(window.__sdmInterceptedJsonBlobs)) {
                        for (var k = 0; k < window.__sdmInterceptedJsonBlobs.length; k++) {
                            res.interceptedBlobs.push(window.__sdmInterceptedJsonBlobs[k]);
                        }
                    }

                    var universal = document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__');
                    if (universal && universal.textContent) { res.jsonBlobs.push(universal.textContent); }
                    var sigi = document.getElementById('SIGI_STATE');
                    if (sigi && sigi.textContent) { res.jsonBlobs.push(sigi.textContent); }

                    var appScripts = document.querySelectorAll('script[type="application/json"]');
                    for (var s = 0; s < appScripts.length; s++) {
                        var txt = appScripts[s].textContent || '';
                        if (txt.indexOf('carousel_media') >= 0 ||
                            txt.indexOf('edge_sidecar_to_children') >= 0 ||
                            txt.indexOf('xdt_api__v1__media__shortcode__web_info') >= 0 ||
                            txt.indexOf('xdt_shortcode_media') >= 0 ||
                            txt.indexOf('image_versions2') >= 0 ||
                            txt.indexOf('display_url') >= 0) {
                            res.jsonBlobs.push(txt);
                        }
                    }

                    var allScripts = document.querySelectorAll('script:not([type]), script[type="text/javascript"]');
                    for (var rs = 0; rs < allScripts.length; rs++) {
                        var rtxt = allScripts[rs].textContent || '';
                        if (rtxt.length > 40 && rtxt.length < 1500000 &&
                            (rtxt.indexOf('contextJSON') >= 0 ||
                             rtxt.indexOf('gql_data') >= 0 ||
                             rtxt.indexOf('edge_sidecar_to_children') >= 0 ||
                             rtxt.indexOf('carousel_media') >= 0)) {
                            res.rawScriptBlobs.push(rtxt);
                        }
                    }

                    var seen = {};
                    function pushImg(u) {
                        if (!u || typeof u !== 'string') return;
                        u = u.trim();
                        if (u.indexOf('http') !== 0 || seen[u]) return;
                        seen[u] = true;
                        res.images.push(u);
                    }
                    var imgs = document.querySelectorAll('img[src*="photomode"], img[src*="tiktokcdn"], article ul li img, article [role="presentation"] img, article img, [class*="Swiper"] img, [class*="Photo"] img, img.EmbeddedMediaImage, img');
                    for (var i = 0; i < imgs.length; i++) {
                        var el = imgs[i];
                        if (el.closest && el.closest('header')) continue;
                        var w = el.naturalWidth || el.width || 0;
                        var h = el.naturalHeight || el.height || 0;
                        if ((w > 0 && w < 220) || (h > 0 && h < 220)) continue;
                        var bestSrc = el.currentSrc || el.src || '';
                        if (el.srcset) {
                            var parts = el.srcset.split(',');
                            var bestW = -1;
                            for (var p = 0; p < parts.length; p++) {
                                var seg = parts[p].trim().split(/\s+/);
                                if (seg.length >= 1) {
                                    var pw = seg.length >= 2 ? parseInt(seg[1], 10) || 0 : 0;
                                    if (pw >= bestW) { bestW = pw; bestSrc = seg[0]; }
                                }
                            }
                        }
                        pushImg(bestSrc);
                    }
                    var ogImg = document.querySelector('meta[property="og:image"]');
                    if (ogImg && ogImg.content && res.images.length === 0) {
                        pushImg(ogImg.content);
                        res.ogFallbackOnly = true;
                    }
                    var audioEl = document.querySelector('audio');
                    if (audioEl && (audioEl.currentSrc || audioEl.src)) {
                        res.audioUrl = audioEl.currentSrc || audioEl.src;
                    }
                    return JSON.stringify(res);
                } catch (e) {
                    return null;
                }
            })();
        """

        private fun logPhotoDebug(message: String) {
            runCatching { Log.d(PHOTO_LOG_TAG, message) }
        }

        @SuppressLint("SetJavaScriptEnabled")
        private fun createDefaultFactory(
            appContext: Context,
            cookieReader: CookieReader
        ): PhotoWebViewSessionFactory = PhotoWebViewSessionFactory { targetUrl, platform, callbacks ->
            val effectiveUa = resolveWebViewUserAgent(appContext, platform)
            val isTikTok = platform == PhotoGalleryHtmlParser.PLATFORM_TIKTOK
            val maxPolls = if (isTikTok) TIKTOK_MAX_HYDRATION_POLLS else MAX_HYDRATION_POLLS
            val pollDelayMs = if (isTikTok) TIKTOK_POLL_DELAY_MS else POLL_DELAY_MS
            val completed = AtomicBoolean(false)
            val steppingStarted = AtomicBoolean(false)
            val pollingStarted = AtomicBoolean(false)
            val mainHandler = Handler(Looper.getMainLooper())
            val pendingPollCallbacks = mutableListOf<Runnable>()

            val webView = WebView(appContext).apply {
                val density = appContext.resources?.displayMetrics?.density?.takeIf { it > 0f } ?: 2f
                val targetWidthDp = if (isTikTok) TIKTOK_OFFSCREEN_WIDTH_DP else OFFSCREEN_WIDTH_DP
                val targetHeightDp = if (isTikTok) TIKTOK_OFFSCREEN_HEIGHT_DP else OFFSCREEN_HEIGHT_DP
                val widthPx = (targetWidthDp * density).toInt().coerceAtLeast(360)
                val heightPx = (targetHeightDp * density).toInt().coerceAtLeast(640)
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
                settings.userAgentString = effectiveUa
                BrowserUserAgentProvider.stripRequestedWithHeader(settings)

                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                }

                fun finishStepping(
                    state: DomSnapshotOutcome.NeedsCarouselStepping,
                    collectedUrls: List<String>
                ) {
                    val built = PhotoGalleryHtmlParser.buildFromScrapedDomImages(
                        platform = PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM,
                        pageUrl = state.finalUrl,
                        pageTitle = state.pageTitle,
                        author = state.author,
                        imageUrls = collectedUrls,
                        audioUrl = null,
                        headers = state.headers,
                        extractionSource = PhotoGalleryHtmlParser.SOURCE_WEBVIEW_DOM
                    )
                    val chosen = when {
                        built != null && state.fallbackGallery != null ->
                            if (built.items.size >= state.fallbackGallery.items.size) built else state.fallbackGallery
                        built != null -> built
                        else -> state.fallbackGallery
                    }
                    if (chosen != null && completed.compareAndSet(false, true)) {
                        logPhotoDebug(
                            "Silent WebView carousel stepping finished: source=${chosen.extractionSource} slideCount=${chosen.items.size}"
                        )
                        callbacks.onResolved(chosen)
                    }
                }

                fun stepInstagramCarousel(
                    view: WebView,
                    state: DomSnapshotOutcome.NeedsCarouselStepping,
                    stepIndex: Int,
                    collectedUrls: MutableList<String>,
                    seenCanonical: MutableSet<String>,
                    staleSteps: Int
                ) {
                    if (completed.get()) return
                    if (stepIndex >= MAX_CAROUSEL_STEPS) {
                        finishStepping(state, collectedUrls)
                        return
                    }
                    view.evaluateJavascript(CLICK_IG_CAROUSEL_NEXT_JS) { clickRes ->
                        if (completed.get()) return@evaluateJavascript
                        val clicked = clickRes?.trim().equals("true", ignoreCase = true)
                        if (!clicked) {
                            finishStepping(state, collectedUrls)
                            return@evaluateJavascript
                        }
                        val scrapeAfterSettle = Runnable {
                            if (completed.get()) return@Runnable
                            view.evaluateJavascript(EXTRACT_PHOTO_DOM_JS) { rawResult ->
                                if (completed.get()) return@evaluateJavascript
                                val outcome = SilentWebViewPhotoGalleryResolver.parseDomSnapshot(
                                    rawEvalResult = rawResult,
                                    platform = platform,
                                    fallbackPageUrl = targetUrl,
                                    userAgent = effectiveUa,
                                    cookieReader = cookieReader,
                                    allowOgFallback = true
                                )
                                if (outcome is DomSnapshotOutcome.Resolved &&
                                    outcome.gallery.extractionSource == PhotoGalleryHtmlParser.SOURCE_WEBVIEW_JSON &&
                                    outcome.gallery.items.size > 1
                                ) {
                                    if (completed.compareAndSet(false, true)) {
                                        logPhotoDebug(
                                            "Silent WebView intercepted carousel JSON mid-step: source=${outcome.gallery.extractionSource} slideCount=${outcome.gallery.items.size}"
                                        )
                                        callbacks.onResolved(outcome.gallery)
                                    }
                                    return@evaluateJavascript
                                }

                                val unquoted = SilentWebViewPhotoGalleryResolver.unquoteJsEvalResult(rawResult)
                                val snap = unquoted?.let { runCatching { JSONObject(it) }.getOrNull() }
                                var addedNew = false
                                val imgArr = snap?.optJSONArray("images")
                                if (imgArr != null) {
                                    for (i in 0 until imgArr.length()) {
                                        val u = imgArr.optString(i, "").trim()
                                        if (u.isEmpty()) continue
                                        val canon = PhotoGalleryHtmlParser.canonicalInstagramMediaUrl(u)
                                        if (canon.isNotEmpty() && seenCanonical.add(canon)) {
                                            collectedUrls.add(u)
                                            addedNew = true
                                        }
                                    }
                                }
                                val stillHasNext = snap?.optBoolean("hasNextButton", false) ?: false
                                val nextStale = if (addedNew) 0 else staleSteps + 1
                                if (!stillHasNext || nextStale >= 2) {
                                    finishStepping(state, collectedUrls)
                                } else {
                                    stepInstagramCarousel(
                                        view = view,
                                        state = state,
                                        stepIndex = stepIndex + 1,
                                        collectedUrls = collectedUrls,
                                        seenCanonical = seenCanonical,
                                        staleSteps = nextStale
                                    )
                                }
                            }
                        }
                        pendingPollCallbacks.add(scrapeAfterSettle)
                        mainHandler.postDelayed(scrapeAfterSettle, CAROUSEL_STEP_DELAY_MS)
                    }
                }

                fun scheduleProbe(view: WebView, attempt: Int) {
                    if (completed.get() || steppingStarted.get() || attempt > maxPolls) return
                    view.evaluateJavascript(EXTRACT_PHOTO_DOM_JS) { rawResult ->
                        if (completed.get() || steppingStarted.get()) return@evaluateJavascript
                        when (
                            val outcome = SilentWebViewPhotoGalleryResolver.parseDomSnapshot(
                                rawEvalResult = rawResult,
                                platform = platform,
                                fallbackPageUrl = targetUrl,
                                userAgent = effectiveUa,
                                cookieReader = cookieReader,
                                allowOgFallback = attempt >= 2,
                                allowDomFallback = !isTikTok || attempt >= 4
                            )
                        ) {
                            is DomSnapshotOutcome.Resolved -> {
                                if (completed.compareAndSet(false, true)) {
                                    logPhotoDebug(
                                        "Silent WebView resolved photo gallery: platform=$platform " +
                                            "source=${outcome.gallery.extractionSource} " +
                                            "scopeKey=${outcome.gallery.parsedScopeKey ?: "dom"} " +
                                            "slideCount=${outcome.gallery.items.size} attempt=$attempt"
                                    )
                                    callbacks.onResolved(outcome.gallery)
                                }
                            }
                            is DomSnapshotOutcome.NeedsCarouselStepping -> {
                                if (steppingStarted.compareAndSet(false, true)) {
                                    val collected = mutableListOf<String>()
                                    val seenCanonical = LinkedHashSet<String>()
                                    for (u in outcome.initialImages) {
                                        val canon = PhotoGalleryHtmlParser.canonicalInstagramMediaUrl(u)
                                        if (canon.isNotEmpty() && seenCanonical.add(canon)) {
                                            collected.add(u)
                                        }
                                    }
                                    stepInstagramCarousel(
                                        view = view,
                                        state = outcome,
                                        stepIndex = 0,
                                        collectedUrls = collected,
                                        seenCanonical = seenCanonical,
                                        staleSteps = 0
                                    )
                                }
                            }
                            is DomSnapshotOutcome.AccessWall -> {
                                callbacks.onAccessWall(outcome.kind)
                                val minWallAttempts = if (isTikTok) 4 else 2
                                if (attempt >= minWallAttempts && completed.compareAndSet(false, true)) {
                                    callbacks.onFatalError("Post requires sign-in or is private")
                                } else {
                                    val next = Runnable { scheduleProbe(view, attempt + 1) }
                                    pendingPollCallbacks.add(next)
                                    mainHandler.postDelayed(next, pollDelayMs)
                                }
                            }
                            DomSnapshotOutcome.Pending -> {
                                if (attempt < maxPolls) {
                                    val next = Runnable { scheduleProbe(view, attempt + 1) }
                                    pendingPollCallbacks.add(next)
                                    mainHandler.postDelayed(next, pollDelayMs)
                                }
                            }
                        }
                    }
                }

                fun startPollingOnce(view: WebView) {
                    if (completed.get() || steppingStarted.get()) return
                    if (pollingStarted.compareAndSet(false, true)) {
                        scheduleProbe(view, attempt = 1)
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val navUrl = request?.url?.toString()
                        if (shouldBlockNavigationUrl(navUrl)) {
                            val scheme = navUrl?.substringBefore(':').orEmpty()
                            logPhotoDebug("Blocked non-HTTP redirect in silent WebView: platform=$platform scheme=$scheme")
                            return true
                        }
                        return false
                    }

                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                        if (shouldBlockNavigationUrl(url)) {
                            val scheme = url?.substringBefore(':').orEmpty()
                            logPhotoDebug("Blocked non-HTTP redirect in silent WebView: platform=$platform scheme=$scheme")
                            return true
                        }
                        return false
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        if (request != null &&
                            !request.isForMainFrame &&
                            shouldBlockSubresource(request.url?.toString(), platform)
                        ) {
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                204,
                                "No Content",
                                emptyMap(),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        if (platform == PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM) {
                            view?.evaluateJavascript(INSTALL_NETWORK_INTERCEPTOR_JS, null)
                            if (!url.isNullOrBlank()) {
                                PhotoGalleryHtmlParser.detectInstagramAccessWall("", url)?.let { wall ->
                                    callbacks.onAccessWall(wall)
                                }
                            }
                        } else if (isTikTok && view != null) {
                            val safetyStart = Runnable { startPollingOnce(view) }
                            pendingPollCallbacks.add(safetyStart)
                            mainHandler.postDelayed(safetyStart, TIKTOK_SAFETY_POLL_START_MS)
                        }
                    }

                    override fun onPageCommitVisible(view: WebView?, url: String?) {
                        super.onPageCommitVisible(view, url)
                        if (completed.get() || view == null) return
                        if (isTikTok) {
                            startPollingOnce(view)
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (completed.get() || view == null) return
                        if (platform == PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM) {
                            view.evaluateJavascript(INSTALL_NETWORK_INTERCEPTOR_JS, null)
                        }
                        startPollingOnce(view)
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        if (completed.compareAndSet(false, true)) {
                            callbacks.onFatalError("Silent photo WebView renderer terminated")
                        }
                        return true
                    }
                }
                onResume()
            }

            object : PhotoWebViewSessionHandle {
                override fun loadUrl(url: String) {
                    webView.loadUrl(url)
                }

                override fun destroy() {
                    completed.set(true)
                    for (r in pendingPollCallbacks) {
                        mainHandler.removeCallbacks(r)
                    }
                    pendingPollCallbacks.clear()
                    runCatching { webView.stopLoading() }
                    runCatching { webView.webViewClient = NoOpPhotoWebViewClient }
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

        private object NoOpPhotoWebViewClient : WebViewClient() {
            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean = true
        }
    }
}
