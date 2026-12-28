package com.sdm.speeddownloadmanager.engine.extractor

import android.util.Log
import android.webkit.CookieManager
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * Reads the web session cookie string for a URL. Wrapped behind a functional interface so pure
 * JVM unit tests can inject canned cookie values instead of touching the Android [CookieManager].
 */
fun interface CookieReader {
    fun get(url: String): String?
}

/**
 * Lightweight HTTP redirect resolver for TikTok short links (`vt.tiktok.com`, `vm.tiktok.com`,
 * `m.tiktok.com`, `/t/...`) so `/photo/` posts bypass `yt-dlp` completely.
 */
fun interface TikTokRedirectResolver {
    suspend fun resolveRedirect(url: String, timeoutMs: Long): String?
}

/**
 * Lightweight direct HTTP HTML fetcher for TikTok `/photo/` pages (Desktop Chrome UA + cookies).
 */
fun interface TikTokPhotoHtmlFetcher {
    suspend fun fetchHtml(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long
    ): Pair<String, String>?
}

/**
 * High-level headless media extractor facade powered by [YtDlpProcessRunner] (persistent warm
 * worker) and [YtDlpJsonParser].
 */
class YtDlpExtractor(
    private val processRunner: YtDlpProcessRunner,
    private val cookieReader: CookieReader = CookieReader { url ->
        kotlin.runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    },
    private val cookieCacheDir: File? = null,
    private val silentPhotoGalleryResolverProvider: (() -> SilentWebViewPhotoGalleryResolver?)? = null,
    private val tikTokRedirectResolver: TikTokRedirectResolver = defaultTikTokRedirectResolver(),
    private val tikTokPhotoHtmlFetcher: TikTokPhotoHtmlFetcher = defaultTikTokPhotoHtmlFetcher()
) : MediaPageExtractor {

    /**
     * Lazily pre-warms the persistent Python worker in the background if `yt-dlp` is installed.
     */
    override fun prewarm() {
        processRunner.prewarmWorkerInBackground()
    }

    /**
     * Returns the installed `yt-dlp` version reported by the warm worker.
     */
    suspend fun getYtDlpVersion(): Result<String> =
        processRunner.getYtDlpVersion()

    /**
     * Extracts either a single video (with full format metadata) or a paginated playlist
     * slice (`playlistStart..playlistEnd`).
     *
     * For single YouTube video URLs (`/watch?v=...`, `youtu.be/...`, `/shorts/...`), sets
     * `noplaylist = true` so `&list=RD...` auto-mix parameters never stall lookup, while explicit
     * `/playlist?list=...` URLs run in flat paginated playlist mode.
     */
    override suspend fun extractSingleOrPlaylist(
        url: String,
        playlistStart: Int,
        playlistEnd: Int,
        headers: Map<String, String>
    ): Result<ExtractedPage> {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isEmpty()) {
            return Result.failure(IllegalArgumentException("URL must not be blank"))
        }
        val safeStart = playlistStart.coerceAtLeast(1)
        val safeEnd = playlistEnd.coerceAtLeast(safeStart)

        // Fast-path: resolve TikTok short links (vt./vm./m.tiktok.com, /t/...) via lightweight HTTP
        // redirect check so /photo/ and /slide/ posts bypass yt-dlp completely without waiting for it to fail.
        var redirectMs = 0L
        var effectiveUrl = trimmedUrl
        if (isTikTokShortLink(trimmedUrl)) {
            val tRedirectStart = System.nanoTime()
            val resolved = try {
                tikTokRedirectResolver.resolveRedirect(trimmedUrl, TIKTOK_REDIRECT_TIMEOUT_MS)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logPhotoExtractor(
                    "TikTok short-link redirect failed: url=$trimmedUrl " +
                        "reason=${t.javaClass.simpleName}:${t.message.orEmpty()}"
                )
                null
            }
            redirectMs = elapsedMillisSince(tRedirectStart)
            if (!resolved.isNullOrBlank()) {
                effectiveUrl = resolved.trim()
            }
            logPhotoExtractor(
                "TikTok short-link redirect: resolvedUrl=$effectiveUrl " +
                    "redirectMs=$redirectMs isPhoto=${TikTokPhotoModeDetector.isTikTokPhotoModeUrl(effectiveUrl)}"
            )
        }

        if (TikTokPhotoModeDetector.isTikTokPhotoModeUrl(effectiveUrl)) {
            return extractTikTokPhotoDirect(
                photoUrl = effectiveUrl,
                redirectMs = redirectMs
            )
        }

        val options = buildSingleOrPlaylistOptions(
            url = trimmedUrl,
            playlistStart = safeStart,
            playlistEnd = safeEnd,
            headers = headers
        ).withPlatformCookies(url = trimmedUrl)

        val tPythonStart = System.nanoTime()
        val extractResult = try {
            processRunner.extractInfoJson(options = options)
        } finally {
            options.cookieFile?.let { file ->
                runCatching { file.delete() }
            }
        }
        val pythonMs = elapsedMillisSince(tPythonStart)

        val workerResult = extractResult.getOrElse { workerError ->
            val fallbackOutcome = trySilentPhotoGalleryFallback(
                originalUrl = trimmedUrl,
                workerError = workerError,
                redirectMs = redirectMs,
                pythonMs = pythonMs
            )
            if (fallbackOutcome != null) {
                return fallbackOutcome
            }
            return Result.failure(workerError)
        }

        val parsedPage = runCatching {
            YtDlpJsonParser.parsePage(
                root = workerResult.infoJson,
                requestedStart = safeStart,
                requestedEnd = safeEnd
            )
        }.getOrElse { return Result.failure(it) }

        if (parsedPage is ExtractedPage.PhotoGallery) {
            val initialGallery = parsedPage.gallery
            logPhotoExtractor(
                "Python photo extraction: platform=${initialGallery.platform} " +
                    "resolvedUrl=${initialGallery.webpageUrl} " +
                    "redirectMs=$redirectMs pythonMs=$pythonMs webviewMs=0 " +
                    "source=${initialGallery.extractionSource ?: "unknown"} " +
                    "scopeKey=${initialGallery.parsedScopeKey ?: "n/a"} " +
                    "slideCount=${initialGallery.items.size} " +
                    "carouselHint=${initialGallery.hasCarouselHint} id=${initialGallery.id}"
            )
            val upgraded = maybeUpgradeInstagramCarouselViaWebView(
                originalUrl = trimmedUrl,
                gallery = initialGallery
            )
            if (upgraded !== initialGallery) {
                logPhotoExtractor(
                    "Upgraded Instagram gallery via silent WebView: " +
                        "source=${upgraded.extractionSource ?: "unknown"} " +
                        "slideCount=${upgraded.items.size} id=${upgraded.id}"
                )
            }
            return Result.success(ExtractedPage.PhotoGallery(upgraded))
        }

        return Result.success(parsedPage)
    }

    /**
     * Direct TikTok `/photo/` extractor bypassing `yt-dlp`:
     * 1. Fetches canonical `/photo/` HTML with Desktop Chrome UA, `Accept-Language`, and cookies.
     * 2. Parses `__UNIVERSAL_DATA_FOR_REHYDRATION__` (`webapp.video-detail`,
     *    `webapp.reflow.video.detail`) or `SIGI_STATE` (`ItemModule`).
     * 3. Falls back immediately to the hardened offscreen WebView resolver when SSR HTML is gated.
     */
    private suspend fun extractTikTokPhotoDirect(
        photoUrl: String,
        redirectMs: Long
    ): Result<ExtractedPage> {
        val desktopUa = BrowserUserAgentProvider.getDesktopUserAgent()
        val cookie = collectTikTokCookies(cookieReader, extraUrl = photoUrl)
        val reqHeaders = LinkedHashMap<String, String>().apply {
            put("User-Agent", desktopUa)
            put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            put("Accept-Language", "en-US,en;q=0.9")
            put("Referer", "https://www.tiktok.com/")
            if (cookie.isNotEmpty()) {
                put("Cookie", cookie)
            }
        }
        val mediaHeaders = LinkedHashMap<String, String>().apply {
            put("User-Agent", desktopUa)
            put("Referer", "https://www.tiktok.com/")
            if (cookie.isNotEmpty()) {
                put("Cookie", cookie)
            }
        }

        val tHttpStart = System.nanoTime()
        var httpFailureReason: String? = null
        val fetched = try {
            tikTokPhotoHtmlFetcher.fetchHtml(photoUrl, reqHeaders, TIKTOK_HTTP_TIMEOUT_MS)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            httpFailureReason = "${t.javaClass.simpleName}:${t.message.orEmpty()}"
            null
        }
        val httpMs = elapsedMillisSince(tHttpStart)

        if (fetched != null) {
            val (finalUrl, html) = fetched
            val gallery = PhotoGalleryHtmlParser.parseTikTokPhotoGalleryFromHtml(
                html = html,
                pageUrl = finalUrl.ifBlank { photoUrl },
                headers = mediaHeaders,
                extractionSource = PhotoGalleryHtmlParser.SOURCE_TIKTOK_HTTP_JSON
            )
            if (gallery != null && gallery.items.isNotEmpty()) {
                logPhotoExtractor(
                    "TikTok photo direct HTTP succeeded: resolvedUrl=$finalUrl " +
                        "redirectMs=$redirectMs pythonMs=0 httpMs=$httpMs webviewMs=0 " +
                        "scopeKey=${gallery.parsedScopeKey ?: "unknown"} " +
                        "slideCount=${gallery.items.size} source=${gallery.extractionSource}"
                )
                return Result.success(ExtractedPage.PhotoGallery(gallery))
            }
            httpFailureReason = httpFailureReason ?: "no_tiktok_photo_json_in_html(len=${html.length})"
        } else {
            httpFailureReason = httpFailureReason ?: "empty_http_response"
        }

        val resolver = silentPhotoGalleryResolverProvider?.invoke()
        if (resolver != null) {
            val tWvStart = System.nanoTime()
            val resolved = resolver.resolvePhotoGallery(
                url = photoUrl,
                platform = PhotoGalleryHtmlParser.PLATFORM_TIKTOK,
                timeoutMs = SilentWebViewPhotoGalleryResolver.DEFAULT_TIMEOUT_MS
            )
            val webviewMs = elapsedMillisSince(tWvStart)
            resolved.onSuccess { gallery ->
                logPhotoExtractor(
                    "TikTok photo silent WebView succeeded: resolvedUrl=${gallery.webpageUrl} " +
                        "redirectMs=$redirectMs pythonMs=0 httpMs=$httpMs webviewMs=$webviewMs " +
                        "scopeKey=${gallery.parsedScopeKey ?: "dom"} " +
                        "slideCount=${gallery.items.size} source=${gallery.extractionSource ?: "unknown"}"
                )
                return Result.success(ExtractedPage.PhotoGallery(gallery))
            }
            val err = resolved.exceptionOrNull()
                ?: IOException("TikTok photo extraction failed after $httpFailureReason")
            logPhotoExtractor(
                "TikTok photo extraction failed: resolvedUrl=$photoUrl " +
                    "redirectMs=$redirectMs pythonMs=0 httpMs=$httpMs webviewMs=$webviewMs " +
                    "scopeKey=none slideCount=0 httpReason=$httpFailureReason " +
                    "reason=${err.javaClass.simpleName}:${err.message.orEmpty()}"
            )
            return Result.failure(err)
        }

        logPhotoExtractor(
            "TikTok photo extraction failed (no WebView resolver): resolvedUrl=$photoUrl " +
                "redirectMs=$redirectMs pythonMs=0 httpMs=$httpMs webviewMs=0 " +
                "scopeKey=none slideCount=0 reason=$httpFailureReason"
        )
        return Result.failure(IOException("Could not extract TikTok photo slideshow ($httpFailureReason)"))
    }

    private suspend fun maybeUpgradeInstagramCarouselViaWebView(
        originalUrl: String,
        gallery: PhotoGalleryResult
    ): PhotoGalleryResult {
        val shouldTryWebView = gallery.platform == PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM &&
            gallery.items.size <= 1 &&
            (gallery.hasCarouselHint ||
                gallery.extractionSource == PhotoGalleryHtmlParser.SOURCE_OG_IMAGE_FALLBACK)
        if (!shouldTryWebView) return gallery

        val resolver = silentPhotoGalleryResolverProvider?.invoke() ?: return gallery
        logPhotoExtractor(
            "Triggering silent WebView carousel upgrade: " +
                "source=${gallery.extractionSource ?: "unknown"} " +
                "carouselHint=${gallery.hasCarouselHint} slideCount=${gallery.items.size}"
        )
        val resolved = resolver.resolvePhotoGallery(
            url = originalUrl,
            platform = PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM,
            timeoutMs = SilentWebViewPhotoGalleryResolver.DEFAULT_TIMEOUT_MS
        ).getOrNull() ?: return gallery

        return if (resolved.items.size > gallery.items.size ||
            (resolved.items.size == gallery.items.size &&
                gallery.extractionSource == PhotoGalleryHtmlParser.SOURCE_OG_IMAGE_FALLBACK &&
                resolved.extractionSource == PhotoGalleryHtmlParser.SOURCE_WEBVIEW_JSON)
        ) {
            resolved
        } else {
            gallery
        }
    }

    private suspend fun trySilentPhotoGalleryFallback(
        originalUrl: String,
        workerError: Throwable,
        redirectMs: Long = 0L,
        pythonMs: Long = 0L
    ): Result<ExtractedPage>? {
        val execErr = workerError as? YtDlpExecutionException
        val explicitPlatform = execErr?.fallbackPlatform?.lowercase(Locale.ROOT)
        val rawMsg = buildString {
            append(execErr?.stderr.orEmpty())
            append('\n')
            append(workerError.message.orEmpty())
        }

        val fallbackPlatform = when {
            explicitPlatform == PhotoGalleryHtmlParser.PLATFORM_TIKTOK ||
                explicitPlatform == PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM -> explicitPlatform

            isTikTokHost(originalUrl) &&
                (TikTokPhotoModeDetector.isTikTokPhotoModeUrl(originalUrl) ||
                    rawMsg.contains("/photo/", ignoreCase = true) ||
                    rawMsg.contains("unsupported url", ignoreCase = true)) ->
                PhotoGalleryHtmlParser.PLATFORM_TIKTOK

            isInstagramHost(originalUrl) &&
                PhotoGalleryHtmlParser.extractInstagramShortcode(originalUrl) != null &&
                (rawMsg.contains("no video formats found", ignoreCase = true) ||
                    rawMsg.contains("there is no video", ignoreCase = true) ||
                    rawMsg.contains("login", ignoreCase = true) ||
                    rawMsg.contains("private", ignoreCase = true)) ->
                PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM

            else -> null
        } ?: return null

        val targetUrl = execErr?.resolvedUrl?.takeIf { it.isNotBlank() } ?: originalUrl
        val resolver = silentPhotoGalleryResolverProvider?.invoke()
        if (resolver != null) {
            val tWvStart = System.nanoTime()
            val resolved = resolver.resolvePhotoGallery(
                url = targetUrl,
                platform = fallbackPlatform,
                timeoutMs = SilentWebViewPhotoGalleryResolver.DEFAULT_TIMEOUT_MS
            )
            val webviewMs = elapsedMillisSince(tWvStart)
            resolved.onSuccess { gallery ->
                logPhotoExtractor(
                    "Silent WebView fallback succeeded: platform=${gallery.platform} " +
                        "resolvedUrl=${gallery.webpageUrl} " +
                        "redirectMs=$redirectMs pythonMs=$pythonMs webviewMs=$webviewMs " +
                        "scopeKey=${gallery.parsedScopeKey ?: "n/a"} " +
                        "source=${gallery.extractionSource ?: "unknown"} " +
                        "slideCount=${gallery.items.size} id=${gallery.id}"
                )
                return Result.success(ExtractedPage.PhotoGallery(gallery))
            }
            val resolverErr = resolved.exceptionOrNull()
            logPhotoExtractor(
                "Silent WebView fallback failed: platform=$fallbackPlatform " +
                    "resolvedUrl=$targetUrl redirectMs=$redirectMs pythonMs=$pythonMs webviewMs=$webviewMs " +
                    "reason=${resolverErr?.javaClass?.simpleName ?: "Unknown"}:${resolverErr?.message.orEmpty()}"
            )
            if (resolverErr is ExtractorAccessException) {
                return Result.failure(resolverErr)
            }
            if (execErr?.loginWallHint == true) {
                return Result.failure(
                    ExtractorAccessException(
                        kind = ExtractorAccessErrorKind.LOGIN_REQUIRED,
                        platform = fallbackPlatform,
                        message = "This post requires signing in to view.",
                        cause = resolverErr ?: workerError
                    )
                )
            }
            return Result.failure(resolverErr ?: workerError)
        }

        if (execErr?.loginWallHint == true) {
            return Result.failure(
                ExtractorAccessException(
                    kind = ExtractorAccessErrorKind.LOGIN_REQUIRED,
                    platform = fallbackPlatform,
                    message = "This post requires signing in to view.",
                    cause = workerError
                )
            )
        }
        return null
    }

    /**
     * Extracts full stream format metadata for a single video URL (`noplaylist = true`).
     */
    override suspend fun extractVideoFormats(
        videoUrl: String,
        headers: Map<String, String>
    ): Result<ExtractedVideo> {
        val trimmedUrl = videoUrl.trim()
        if (trimmedUrl.isEmpty()) {
            return Result.failure(IllegalArgumentException("Video URL must not be blank"))
        }

        val options = buildVideoFormatsOptions(
            videoUrl = trimmedUrl,
            headers = headers
        ).withPlatformCookies(url = trimmedUrl)

        val workerResult = try {
            processRunner.extractInfoJson(
                options = options
            ).getOrElse { return Result.failure(it) }
        } finally {
            options.cookieFile?.let { file ->
                runCatching { file.delete() }
            }
        }

        return runCatching {
            YtDlpJsonParser.parseVideo(workerResult.infoJson)
        }
    }

    /**
     * Streams a video directly to [outputFile] inside the existing warm `ytdlp_worker.py`
     * process (same Python TLS stack + live `ydl.cookiejar`). Seeds any existing TikTok WebView
     * cookies into an ephemeral `.tiktok.com` Netscape cookie file and deletes it in `finally`.
     */
    suspend fun downloadVideoStream(
        sourcePageUrl: String,
        outputFile: File,
        formatId: String? = null,
        audioOutputFile: File? = null,
        audioFormatId: String? = null,
        audioOnly: Boolean = false,
        headers: Map<String, String> = emptyMap(),
        onProgress: (YtDlpStreamProgress) -> Unit = {}
    ): Result<YtDlpWorkerDownloadResult> {
        val trimmedUrl = sourcePageUrl.trim()
        if (trimmedUrl.isEmpty()) {
            return Result.failure(IllegalArgumentException("Source page URL must not be blank"))
        }

        val isTikTok = isTikTokHost(trimmedUrl)
        val cookieFile = if (isTikTok) {
            val rawCookie = collectTikTokCookies(cookieReader, trimmedUrl)
            if (rawCookie.isNotEmpty()) {
                writeNetscapeCookieFile(
                    baseDir = cookieCacheDir,
                    url = canonicalTikTokCookieOrigin(trimmedUrl),
                    rawCookie = rawCookie,
                    fileName = "cookies_${UUID.randomUUID()}.txt"
                )
            } else {
                null
            }
        } else {
            null
        }

        // Do not overwrite yt-dlp's internal TikTok headers/cookies with caller/WebView headers;
        // seed session cookies cleanly via cookiefile so ydl.cookiejar stays intact.
        val effectiveHeaders = if (isTikTok) emptyMap() else headers

        val options = YtDlpDownloadOptions(
            url = trimmedUrl,
            outputFile = outputFile,
            formatId = formatId,
            audioOutputFile = audioOutputFile,
            audioFormatId = audioFormatId,
            audioOnly = audioOnly,
            headers = effectiveHeaders,
            forceIpv4 = true,
            socketTimeoutSec = YtDlpDownloadOptions.DEFAULT_STREAM_SOCKET_TIMEOUT_SEC,
            cookieFile = cookieFile
        )

        if (isTikTok) {
            logTikTokDebug(
                "YtDlpExtractor.downloadVideoStream: host=${hostOf(trimmedUrl)} " +
                    "formatId=${formatId.orEmpty()} audioFormatId=${audioFormatId.orEmpty()} " +
                    "paired=${audioOutputFile != null} audioOnly=$audioOnly " +
                    "seededCookieFile=${cookieFile != null}"
            )
        }

        return try {
            processRunner.downloadToFile(
                options = options,
                onProgress = onProgress
            )
        } finally {
            cookieFile?.let { file ->
                runCatching { file.delete() }
            }
        }
    }

    /**
     * TikTok serves a *stub* format list to cookieless clients: no `acodec`, no progressive
     * MP4, and CDN URLs that answer HTTP 403 on download. The paste flow captures a session via
     * the Smart Re-Auth WebView, but the share-intent flow has no cookies at all.
     *
     * This seeds a Netscape cookie file from the already-established WebView session (if any) and
     * passes `--cookies` to the worker. When no session exists the URL is left untouched: SDM
     * never auto-opens a WebView behind the user's back — the lookup simply degrades gracefully.
     */
    internal fun YtDlpExtractOptions.withPlatformCookies(url: String): YtDlpExtractOptions {
        if (isTikTokHost(url)) return withTikTokCookies(url)
        if (isInstagramHost(url)) return withInstagramCookies(url)
        return this
    }

    internal fun YtDlpExtractOptions.withInstagramCookies(url: String): YtDlpExtractOptions {
        if (!isInstagramHost(url)) return this
        val rawCookie = collectInstagramCookies(cookieReader, url)
        if (rawCookie.isEmpty()) return this
        val uniqueFileName = "ig_cookies_${UUID.randomUUID()}.txt"
        val cookieFile = writeNetscapeCookieFile(
            baseDir = cookieCacheDir,
            url = "https://instagram.com/",
            rawCookie = rawCookie,
            fileName = uniqueFileName
        ) ?: return this
        AppLog.d(TAG, "Seeding Instagram lookup with ephemeral session cookies (file=${cookieFile.name})")
        return copy(cookieFile = cookieFile)
    }

    internal fun YtDlpExtractOptions.withTikTokCookies(url: String): YtDlpExtractOptions {
        if (!isTikTokHost(url)) return this
        val rawCookie = collectTikTokCookies(cookieReader, url)
        if (rawCookie.isEmpty()) {
            AppLog.d(TAG, "TikTok lookup has no captured cookies; falling through without --cookies")
            return this
        }
        val uniqueFileName = "cookies_${UUID.randomUUID()}.txt"
        // Scope Netscape cookies to the registrable TikTok apex domain (e.g. `.tiktok.com`)
        // instead of a short-link host like `.vt.tiktok.com` so `yt-dlp` sends them after
        // following the redirect to `www.tiktok.com` and `v16-webapp-prime.tiktok.com`.
        val cookieOriginUrl = canonicalTikTokCookieOrigin(url)
        val cookieFile = writeNetscapeCookieFile(
            baseDir = cookieCacheDir,
            url = cookieOriginUrl,
            rawCookie = rawCookie,
            fileName = uniqueFileName
        ) ?: return this
        AppLog.d(TAG, "Seeding TikTok lookup with ephemeral session cookies (file=${cookieFile.name})")
        return copy(cookieFile = cookieFile)
    }

    companion object {
        private const val TAG = "SDM_YTDLP_EXTRACTOR"
        internal const val TIKTOK_LOG_TAG = "TikTokDownload"
        internal const val PHOTO_EXTRACTOR_LOG_TAG = "PhotoExtractor"
        internal const val COOKIE_CACHE_SUBDIR = "ytdlp_cache"
        internal const val COOKIE_FILE_NAME = "cookies.txt"
        internal const val TIKTOK_REDIRECT_TIMEOUT_MS = 4_000L
        internal const val TIKTOK_HTTP_TIMEOUT_MS = 6_000L
        private const val TIKTOK_HTML_MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_REDIRECT_HOPS = 5
        private const val NETSCAPE_COOKIE_TTL_SEC = 86_400L

        private val TIKTOK_SHORT_LINK_HOSTS = setOf(
            "vt.tiktok.com",
            "vm.tiktok.com",
            "m.tiktok.com"
        )

        private fun elapsedMillisSince(startNanos: Long): Long =
            ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)

        /**
         * Returns `true` for TikTok short links (`vt.tiktok.com`, `vm.tiktok.com`, `m.tiktok.com`,
         * or `tiktok.com/t/...`) whose target may redirect to a `/photo/` or `/slide/` post.
         */
        internal fun isTikTokShortLink(url: String): Boolean {
            val host = hostOf(url) ?: return false
            if (host in TIKTOK_SHORT_LINK_HOSTS) return true
            if (host == "tiktok.com" || host == "www.tiktok.com") {
                val path = runCatching { URI(url.trim()).rawPath.orEmpty() }.getOrDefault("")
                if (path.startsWith("/t/", ignoreCase = true)) return true
            }
            return false
        }

        internal fun defaultTikTokRedirectResolver(): TikTokRedirectResolver =
            TikTokRedirectResolver { startUrl, timeoutMs ->
                withContext(Dispatchers.IO) {
                    val perHopTimeout = timeoutMs.coerceIn(1_000L, 6_000L).toInt()
                    val desktopUa = BrowserUserAgentProvider.getDesktopUserAgent()
                    var currentUrl = startUrl.trim()
                    repeat(MAX_REDIRECT_HOPS) {
                        val nextUrl = probeSingleRedirectHop(
                            url = currentUrl,
                            userAgent = desktopUa,
                            timeoutMs = perHopTimeout
                        ) ?: return@withContext currentUrl
                        currentUrl = nextUrl
                        if (TikTokPhotoModeDetector.isTikTokPhotoModeUrl(currentUrl)) {
                            return@withContext currentUrl
                        }
                    }
                    currentUrl
                }
            }

        private fun probeSingleRedirectHop(
            url: String,
            userAgent: String,
            timeoutMs: Int
        ): String? {
            fun tryMethod(method: String, withRangeZero: Boolean): Pair<Int, String?> {
                val conn = (URL(url).openConnection() as? HttpURLConnection) ?: return -1 to null
                return try {
                    conn.instanceFollowRedirects = false
                    conn.requestMethod = method
                    conn.connectTimeout = timeoutMs
                    conn.readTimeout = timeoutMs
                    conn.setRequestProperty("User-Agent", userAgent)
                    conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                    conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                    if (withRangeZero) {
                        conn.setRequestProperty("Range", "bytes=0-0")
                    }
                    conn.connect()
                    val code = conn.responseCode
                    val loc = conn.getHeaderField("Location")?.trim()?.takeIf { it.isNotEmpty() }
                    code to loc
                } finally {
                    runCatching { conn.disconnect() }
                }
            }

            var (code, location) = runCatching { tryMethod("HEAD", withRangeZero = false) }
                .getOrDefault(-1 to null)
            if (location == null && (code !in 300..399)) {
                val getAttempt = runCatching { tryMethod("GET", withRangeZero = true) }
                    .getOrDefault(-1 to null)
                code = getAttempt.first
                location = getAttempt.second
            }
            if (code !in 300..399 || location.isNullOrBlank()) return null

            val resolved = runCatching { URI(url).resolve(location).toString() }.getOrNull()
                ?: location
            val lower = resolved.lowercase(Locale.ROOT)
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                return null
            }
            return resolved
        }

        internal fun defaultTikTokPhotoHtmlFetcher(): TikTokPhotoHtmlFetcher =
            TikTokPhotoHtmlFetcher { targetUrl, headers, timeoutMs ->
                withContext(Dispatchers.IO) {
                    val timeout = timeoutMs.coerceIn(1_500L, 12_000L).toInt()
                    val conn = (URL(targetUrl).openConnection() as? HttpURLConnection)
                        ?: return@withContext null
                    try {
                        conn.instanceFollowRedirects = true
                        conn.requestMethod = "GET"
                        conn.connectTimeout = timeout
                        conn.readTimeout = timeout
                        for ((k, v) in headers) {
                            conn.setRequestProperty(k, v)
                        }
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            throw IOException("HTTP $code")
                        }
                        val finalUrl = conn.url?.toString()?.takeIf { it.isNotBlank() } ?: targetUrl
                        val html = conn.inputStream.use { input ->
                            val out = ByteArrayOutputStream()
                            val buf = ByteArray(16 * 1024)
                            var total = 0
                            while (total < TIKTOK_HTML_MAX_BYTES) {
                                val read = input.read(buf, 0, minOf(buf.size, TIKTOK_HTML_MAX_BYTES - total))
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                total += read
                            }
                            out.toString(StandardCharsets.UTF_8.name())
                        }
                        finalUrl to html
                    } finally {
                        runCatching { conn.disconnect() }
                    }
                }
            }

        /**
         * Diagnostic Logcat logger for the TikTok download pipeline (never logs raw cookie values).
         * Wrapped in `runCatching` so pure JVM unit tests without Robolectric never throw.
         */
        internal fun logTikTokDebug(message: String) {
            runCatching { Log.d(TIKTOK_LOG_TAG, message) }
        }

        /**
         * Diagnostic Logcat logger for photo/carousel extraction source and slide counts.
         * Wrapped in `runCatching` so pure JVM unit tests without Robolectric never throw.
         */
        internal fun logPhotoExtractor(message: String) {
            runCatching { Log.d(PHOTO_EXTRACTOR_LOG_TAG, message) }
        }

        private val COOKIE_ATTRIBUTE_NAMES = setOf(
            "domain", "path", "expires", "max-age", "samesite", "secure",
            "httponly", "priority", "partitioned", "version", "comment"
        )

        private val TIKTOK_HOSTS = listOf(
            "tiktok.com",
            "tiktokv.com",
            "tiktok.us"
        )

        private val INSTAGRAM_HOSTS = listOf(
            "instagram.com",
            "instagr.am"
        )

        private val INSTAGRAM_COOKIE_HOSTS = listOf(
            "https://www.instagram.com/",
            "https://instagram.com/",
            "https://i.instagram.com/"
        )

        /**
         * Origins whose captured session can legitimately sign a TikTok lookup. Short links
         * (`vt.` / `vm.` / `m.`) redirect to the post page, so the cookie that actually carries
         * the session usually lives on the apex or `www` host instead.
         */
        private val TIKTOK_COOKIE_HOSTS = listOf(
            "https://www.tiktok.com/",
            "https://m.tiktok.com/",
            "https://tiktok.com/",
            "https://vt.tiktok.com/",
            "https://vm.tiktok.com/"
        )

        /** `true` for TikTok page hosts that require a web session to expose real formats. */
        internal fun isTikTokHost(url: String): Boolean {
            val host = hostOf(url) ?: return false
            return TIKTOK_HOSTS.any { domain -> host == domain || host.endsWith(".$domain") }
        }

        internal fun isInstagramHost(url: String): Boolean {
            val host = hostOf(url) ?: return false
            return INSTAGRAM_HOSTS.any { domain -> host == domain || host.endsWith(".$domain") }
        }

        internal fun collectInstagramCookies(
            reader: CookieReader,
            extraUrl: String? = null
        ): String {
            val merged = LinkedHashMap<String, String>()
            val candidates = LinkedHashSet<String>(INSTAGRAM_COOKIE_HOSTS)
            extraUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
            for (candidate in candidates) {
                val raw = runCatching { reader.get(candidate) }.getOrNull()?.trim().orEmpty()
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
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        /**
         * Maps any TikTok short-link or subdomain URL (`vt.tiktok.com`, `vm.tiktok.com`,
         * `www.tiktok.com`, etc.) to its apex origin (`https://tiktok.com/`) so Netscape
         * `cookies.txt` writes `.tiktok.com` with `includeSubdomains=TRUE`.
         */
        internal fun canonicalTikTokCookieOrigin(url: String): String {
            val host = hostOf(url) ?: return url
            val matchedApex = TIKTOK_HOSTS.firstOrNull { domain ->
                host == domain || host.endsWith(".$domain")
            } ?: return url
            return "https://$matchedApex/"
        }

        internal fun hostOf(url: String): String? {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) return null
            val withoutScheme = trimmed.substringAfter("://", trimmed)
            val authority = withoutScheme.substringBefore('#')
                .substringBefore('?')
                .substringBefore('/')
                .substringAfterLast('@')
            val host = if (authority.startsWith("[")) {
                authority.substringAfter('[').substringBefore(']')
            } else {
                authority.substringBefore(':')
            }.trim().trimEnd('.').lowercase(Locale.ROOT)
            return host.takeIf { it.isNotEmpty() }
        }

        /**
         * Reads cookies from every TikTok origin and merges them.
         *
         * A share-intent short link (`vt.tiktok.com/ZSG...`) only resolves to the real post page
         * after a redirect, so the session cookie is scoped to a *sibling* TikTok host. Non-empty
         * entries are merged and never cleared by a host that answers with nothing.
         */
        internal fun collectTikTokCookies(reader: CookieReader): String =
            collectTikTokCookies(reader = reader, extraUrl = null)

        internal fun collectTikTokCookies(
            reader: CookieReader,
            extraUrl: String?
        ): String {
            val merged = LinkedHashMap<String, String>()
            val candidates = LinkedHashSet<String>(TIKTOK_COOKIE_HOSTS)
            extraUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
            for (candidate in candidates) {
                val raw = runCatching { reader.get(candidate) }.getOrNull()?.trim().orEmpty()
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
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        /**
         * Serializes [rawCookie] into Netscape `cookies.txt` format, which is the only shape
         * `yt-dlp --cookies` accepts. Returns `null` when there is nothing to write.
         */
        internal fun writeNetscapeCookieFile(
            baseDir: File?,
            url: String,
            rawCookie: String,
            fileName: String = COOKIE_FILE_NAME
        ): File? {
            if (baseDir == null || rawCookie.isBlank()) return null
            val dir = File(baseDir, COOKIE_CACHE_SUBDIR)
            if (!dir.exists() && !dir.mkdirs()) return null
            val expiry = (System.currentTimeMillis() / 1000L) + NETSCAPE_COOKIE_TTL_SEC
            val host = hostOf(url) ?: return null
            val secureFlag = if (url.trim().startsWith("https://", ignoreCase = true)) "TRUE" else "FALSE"
            val content = buildString {
                append("# Netscape HTTP Cookie File\n")
                append("# Generated by Speed Download Manager\n")
                for (pair in rawCookie.split(';')) {
                    val trimmed = pair.trim()
                    val eq = trimmed.indexOf('=')
                    if (eq <= 0) continue
                    val name = trimmed.substring(0, eq).trim()
                    val value = trimmed.substring(eq + 1).trim()
                    if (name.isEmpty() || value.isEmpty()) continue
                    if (name.lowercase(Locale.ROOT) in COOKIE_ATTRIBUTE_NAMES) continue
                    // domain  includeSubdomains  path  secure  expiry  name  value
                    append(".$host\tTRUE\t/\t$secureFlag\t$expiry\t$name\t$value\n")
                }
            }
            if (content.lineSequence().none { it.isNotBlank() && !it.startsWith("#") }) return null
            return runCatching {
                File(dir, fileName).apply {
                    writeText(content)
                    setReadable(false, false)
                    setReadable(true, true)
                    setWritable(false, false)
                    setWritable(true, true)
                }
            }.onFailure {
                AppLog.w(TAG, "Failed to write yt-dlp cookie file", it)
            }.getOrNull()
        }

        internal fun buildSingleOrPlaylistOptions(
            url: String,
            playlistStart: Int = 1,
            playlistEnd: Int = 20,
            headers: Map<String, String> = emptyMap()
        ): YtDlpExtractOptions {
            val trimmedUrl = url.trim()
            val safeStart = playlistStart.coerceAtLeast(1)
            val safeEnd = playlistEnd.coerceAtLeast(safeStart)
            val noPlaylist = YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup(trimmedUrl)
            return YtDlpExtractOptions(
                url = trimmedUrl,
                noPlaylist = noPlaylist,
                flatPlaylist = !noPlaylist,
                playlistStart = if (noPlaylist) null else safeStart,
                playlistEnd = if (noPlaylist) null else safeEnd,
                headers = headers,
                forceIpv4 = true,
                socketTimeoutSec = YtDlpProcessRunner.DEFAULT_SOCKET_TIMEOUT_SEC,
                skipTranslatedSubs = YtDlpWorkerProtocol.isYouTubeUrl(trimmedUrl),
                writeSubtitles = false,
                allSubtitles = false
            )
        }

        internal fun buildVideoFormatsOptions(
            videoUrl: String,
            headers: Map<String, String> = emptyMap()
        ): YtDlpExtractOptions {
            val trimmedUrl = videoUrl.trim()
            return YtDlpExtractOptions(
                url = trimmedUrl,
                noPlaylist = true,
                flatPlaylist = false,
                playlistStart = null,
                playlistEnd = null,
                headers = headers,
                forceIpv4 = true,
                socketTimeoutSec = YtDlpProcessRunner.DEFAULT_SOCKET_TIMEOUT_SEC,
                skipTranslatedSubs = YtDlpWorkerProtocol.isYouTubeUrl(trimmedUrl),
                writeSubtitles = false,
                allSubtitles = false
            )
        }
    }
}

