package com.sdm.speeddownloadmanager.browser.grabber

import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.browser.DetectedMediaItem
import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.browser.MediaCategory
import com.sdm.speeddownloadmanager.browser.MediaSniffer
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Per-request metadata captured from [android.webkit.WebViewClient.shouldInterceptRequest]
 * for cross-origin iframes and sub-resource media requests.
 */
data class ProbeRequestContext(
    val url: String,
    val mainPageUrl: String? = null,
    val pageTitle: String? = null,
    val referer: String? = null,
    val origin: String? = null,
    val userAgent: String? = null,
    val cookie: String? = null,
    val rangeHeader: String? = null,
    val secFetchDest: String? = null
) {
    fun buildCapturedHeaders(): Map<String, String> = DisguisedMediaProber.buildMediaHeadersMap(
        referer = referer,
        origin = origin,
        userAgent = userAgent,
        cookie = cookie
    )
}

enum class CandidateDecision {
    DIRECT_ACCEPT,
    PROBE,
    SKIP
}

/**
 * Lightweight, non-blocking content-type & magic-byte prober for disguised or extensionless
 * media streams (HLS `#EXTM3U`, MPEG-DASH `<MPD`, WebVTT/SRT subtitles, MP4/WebM/MKV/FLV/Ogg).
 *
 * - Runs bounded async probes (`Semaphore(3)`) on [Dispatchers.IO] with short 5s timeouts.
 * - Inherits the app's configured OkHttp proxy settings via [clientProvider].
 * - Reads at most 8 KB (`Range: bytes=0-8191`) per candidate and immediately closes the body.
 * - Uses a bounded per-tab LRU cache so rejected or already-probed URLs are never probed twice.
 */
class DisguisedMediaProber(
    private val okHttpClient: OkHttpClient,
    private val clientProvider: (() -> OkHttpClient)? = null,
    maxConcurrentProbes: Int = DEFAULT_MAX_CONCURRENT_PROBES,
    private val maxCacheEntriesPerTab: Int = DEFAULT_MAX_CACHE_ENTRIES_PER_TAB,
    private val timeoutSeconds: Long = DEFAULT_PROBE_TIMEOUT_SECONDS
) {

    private sealed interface CacheEntry {
        data object Rejected : CacheEntry
        data class Detected(val item: DetectedMediaItem) : CacheEntry
    }

    private class BoundedLruCache<K, V>(private val maxEntries: Int) {
        private val map = object : LinkedHashMap<K, V>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean {
                return size > maxEntries
            }
        }

        @Synchronized
        fun get(key: K): V? = map[key]

        @Synchronized
        fun contains(key: K): Boolean = map.containsKey(key)

        @Synchronized
        fun put(key: K, value: V) {
            map[key] = value
        }

        @Synchronized
        fun clear() {
            map.clear()
        }
    }

    private val probeSemaphore = Semaphore(permits = maxConcurrentProbes.coerceAtLeast(1))
    private val cacheByTab = ConcurrentHashMap<String, BoundedLruCache<String, CacheEntry>>()
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()

    private val clientLock = Any()

    @Volatile
    private var lastBaseClient: OkHttpClient? = null

    @Volatile
    private var cachedProbeClient: OkHttpClient? = null

    private fun resolveProbeClient(): OkHttpClient {
        val base = clientProvider?.invoke() ?: okHttpClient
        val existing = cachedProbeClient
        if (existing != null && lastBaseClient === base) {
            return existing
        }
        synchronized(clientLock) {
            val recheck = cachedProbeClient
            if (recheck != null && lastBaseClient === base) {
                return recheck
            }
            val built = base.newBuilder()
                .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .build()
            lastBaseClient = base
            cachedProbeClient = built
            return built
        }
    }

    private fun cacheForTab(tabId: String): BoundedLruCache<String, CacheEntry> {
        return cacheByTab.computeIfAbsent(tabId) { BoundedLruCache(maxCacheEntriesPerTab) }
    }

    fun clearTabCache(tabId: String) {
        cacheByTab.remove(tabId)?.clear()
        val prefix = "$tabId|"
        inFlightKeys.removeIf { it.startsWith(prefix) }
    }

    fun clearAllCaches() {
        cacheByTab.values.forEach { it.clear() }
        cacheByTab.clear()
        inFlightKeys.clear()
    }

    fun isAlreadyProbed(tabId: String, url: String): Boolean {
        val key = normalizeCacheKey(url)
        return cacheByTab[tabId]?.contains(key) == true
    }

    /**
     * Marks a URL as already known/detected for [tabId] so background probing skips it.
     */
    fun markKnown(tabId: String, item: DetectedMediaItem) {
        cacheForTab(tabId).put(normalizeCacheKey(item.url), CacheEntry.Detected(item))
    }

    /**
     * Evaluates whether [context] should be skipped, directly accepted as clear media,
     * or queued for lightweight background probing. Fast, lock-free, safe for `shouldInterceptRequest`.
     */
    fun evaluateCandidate(tabId: String, context: ProbeRequestContext): CandidateDecision {
        val trimmedUrl = context.url.trim()
        if (trimmedUrl.isEmpty()) return CandidateDecision.SKIP
        val cacheKey = normalizeCacheKey(trimmedUrl)
        if (cacheByTab[tabId]?.contains(cacheKey) == true) {
            return CandidateDecision.SKIP
        }
        return evaluateCandidateStateless(context)
    }

    /**
     * Executes a single bounded GET probe (`Range: bytes=0-8191`, max 8 KB read) on [Dispatchers.IO]
     * and classifies the response into a [DetectedMediaItem] (or `null` if rejected).
     *
     * Caches both positive and negative results in the tab's bounded LRU cache so the same URL
     * is never probed twice within the same tab navigation.
     */
    suspend fun probe(
        tabId: String,
        context: ProbeRequestContext,
        bypassCandidateFilter: Boolean = false
    ): DetectedMediaItem? {
        val trimmedUrl = context.url.trim()
        if (!isValidHttpUrl(trimmedUrl)) return null
        if (isNonMediaOrSegmentUrl(trimmedUrl)) {
            cacheForTab(tabId).put(normalizeCacheKey(trimmedUrl), CacheEntry.Rejected)
            return null
        }

        val cacheKey = normalizeCacheKey(trimmedUrl)
        val tabCache = cacheForTab(tabId)
        when (val existing = tabCache.get(cacheKey)) {
            is CacheEntry.Detected -> return existing.item
            is CacheEntry.Rejected -> return null
            null -> Unit
        }

        if (!bypassCandidateFilter && evaluateCandidateStateless(context) == CandidateDecision.SKIP) {
            return null
        }

        val flightKey = "$tabId|$cacheKey"
        if (!inFlightKeys.add(flightKey)) {
            return null
        }

        return try {
            withContext(Dispatchers.IO) {
                probeSemaphore.withPermit {
                    currentCoroutineContext().ensureActive()
                    val recheck = tabCache.get(cacheKey)
                    when (recheck) {
                        is CacheEntry.Detected -> return@withPermit recheck.item
                        is CacheEntry.Rejected -> return@withPermit null
                        null -> Unit
                    }

                    val outcome = executeBoundedGetProbe(context.copy(url = trimmedUrl))
                    if (outcome.cacheable) {
                        val entry = if (outcome.item != null) {
                            CacheEntry.Detected(outcome.item)
                        } else {
                            CacheEntry.Rejected
                        }
                        tabCache.put(cacheKey, entry)
                    }
                    outcome.item
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } finally {
            inFlightKeys.remove(flightKey)
        }
    }

    private data class ProbeOutcome(
        val item: DetectedMediaItem?,
        val cacheable: Boolean,
        val httpStatus: Int? = null
    )

    private suspend fun executeBoundedGetProbe(context: ProbeRequestContext): ProbeOutcome {
        val rangedOutcome = executeSingleGetProbe(context, includeRangeHeader = true)
        if (rangedOutcome.item != null || !rangedOutcome.cacheable) {
            return rangedOutcome
        }
        val status = rangedOutcome.httpStatus
        if (status == 400 || status == 403 || status == 416) {
            AppLog.d(
                TAG,
                "Retrying probe without Range after HTTP $status: ${context.url.substringBefore('?').take(120)}"
            )
            return executeSingleGetProbe(context, includeRangeHeader = false)
        }
        return rangedOutcome
    }

    private suspend fun executeSingleGetProbe(
        context: ProbeRequestContext,
        includeRangeHeader: Boolean
    ): ProbeOutcome {
        currentCoroutineContext().ensureActive()
        val parsedUrl = context.url.toHttpUrlOrNull() ?: return ProbeOutcome(null, cacheable = true)

        val effectiveUa = sanitizeHeaderValue(context.userAgent)
            ?: BrowserUserAgentProvider.getMobileUserAgent()
        val capturedHeaders = buildMediaHeadersMap(
            referer = context.referer,
            origin = context.origin,
            userAgent = effectiveUa,
            cookie = context.cookie
        )

        val reqBuilder = Request.Builder()
            .url(parsedUrl)
            .get()
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .header("User-Agent", effectiveUa)

        if (includeRangeHeader) {
            reqBuilder.header("Range", "bytes=0-${MAX_PROBE_BYTES - 1}")
        }

        sanitizeHeaderValue(context.referer)?.let { reqBuilder.header("Referer", it) }
        sanitizeHeaderValue(context.origin)?.let { reqBuilder.header("Origin", it) }
        sanitizeHeaderValue(context.cookie)?.let { reqBuilder.header("Cookie", it) }

        val call = resolveProbeClient().newCall(reqBuilder.build())
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            val response = call.execute()
            val statusCode: Int
            val contentType: String
            val contentDisposition: String?
            val contentRange: String?
            val contentLengthHeader: Long?
            val prefixBytes: ByteArray
            val reachedEof: Boolean
            try {
                currentCoroutineContext().ensureActive()
                statusCode = response.code
                if (statusCode !in 200..299) {
                    AppLog.d(
                        TAG,
                        "Probe rejected (HTTP $statusCode, range=$includeRangeHeader): " +
                            context.url.substringBefore('?').take(120)
                    )
                    return ProbeOutcome(null, cacheable = true, httpStatus = statusCode)
                }

                contentType = response.header("Content-Type")
                    ?.substringBefore(';')
                    ?.trim()
                    ?.lowercase(Locale.US)
                    .orEmpty()
                contentDisposition = response.header("Content-Disposition")
                contentRange = response.header("Content-Range")
                contentLengthHeader = response.header("Content-Length")
                    ?.trim()
                    ?.toLongOrNull()
                    ?.takeIf { it >= 0L }

                val body = response.body ?: return ProbeOutcome(null, cacheable = true, httpStatus = statusCode)
                val readResult = readUpToMaxBytes(body.byteStream())
                prefixBytes = readResult.first
                reachedEof = readResult.second

                // If server ignored Range (or we retried without Range) and started streaming a
                // large body, cancel immediately so OkHttp does not drain trailing bytes on close.
                if (!reachedEof && prefixBytes.size >= MAX_PROBE_BYTES) {
                    val headerKnownTotal = if (statusCode == 206) {
                        parseTotalFromContentRange(contentRange)
                    } else {
                        contentLengthHeader
                    }
                    if (headerKnownTotal == null || headerKnownTotal > MAX_PROBE_BYTES) {
                        runCatching { call.cancel() }
                    }
                }
            } finally {
                runCatching { response.close() }
            }

            val totalSizeBytes: Long? = when (statusCode) {
                206 -> parseTotalFromContentRange(contentRange)
                200 -> contentLengthHeader ?: if (reachedEof) prefixBytes.size.toLong() else null
                else -> null
            }

            val classification = classifyPayload(
                url = context.url,
                contentType = contentType,
                contentDisposition = contentDisposition,
                totalSizeBytes = totalSizeBytes,
                bytes = prefixBytes,
                pageTitle = context.pageTitle
            ) ?: run {
                AppLog.d(
                    TAG,
                    "Probe skipped (unrecognized payload, HTTP $statusCode, mime='$contentType', " +
                        "bytes=${prefixBytes.size}, total=$totalSizeBytes): " +
                        context.url.substringBefore('?').take(120)
                )
                return ProbeOutcome(null, cacheable = true, httpStatus = statusCode)
            }

            val item = DetectedMediaItem(
                url = context.url,
                fileName = classification.fileName,
                extension = classification.extension,
                category = classification.category,
                domain = parsedUrl.host.lowercase(Locale.US),
                cookie = sanitizeHeaderValue(context.cookie),
                referer = sanitizeHeaderValue(context.referer),
                userAgent = effectiveUa,
                suggestedTitle = classification.suggestedTitle,
                fileSizeBytes = classification.fileSizeBytes,
                isMasterPlaylist = classification.isMasterPlaylist,
                languageLabel = classification.languageLabel,
                detectedType = classification.detectedType,
                headers = capturedHeaders
            )
            ProbeOutcome(item = item, cacheable = true, httpStatus = statusCode)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLog.d(
                TAG,
                "Probe failed transiently (${t.javaClass.simpleName}, range=$includeRangeHeader): " +
                    context.url.substringBefore('?').take(120)
            )
            // Transient I/O / timeout failure: do not permanently poison negative cache.
            ProbeOutcome(null, cacheable = false)
        } finally {
            cancelHandle.dispose()
        }
    }

    private fun readUpToMaxBytes(input: java.io.InputStream): Pair<ByteArray, Boolean> {
        val out = ByteArrayOutputStream(minOf(MAX_PROBE_BYTES, 4096))
        val buffer = ByteArray(2048)
        var remaining = MAX_PROBE_BYTES
        var reachedEof = false
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read == -1) {
                reachedEof = true
                break
            }
            if (read > 0) {
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
        return out.toByteArray() to reachedEof
    }

    internal data class PayloadClassification(
        val detectedType: DetectedMediaType,
        val category: MediaCategory,
        val extension: String,
        val fileName: String,
        val suggestedTitle: String? = null,
        val fileSizeBytes: Long? = null,
        val isMasterPlaylist: Boolean = false,
        val languageLabel: String? = null
    )

    companion object {
        private const val TAG = "SDM_PROBER"
        const val MAX_PROBE_BYTES: Int = 8192
        const val MIN_DIRECT_MEDIA_BYTES: Long = 150L * 1024L
        const val DEFAULT_MAX_CONCURRENT_PROBES: Int = 3
        const val DEFAULT_MAX_CACHE_ENTRIES_PER_TAB: Int = 256
        const val DEFAULT_PROBE_TIMEOUT_SECONDS: Long = 5L

        private val CLEAR_MEDIA_EXTENSIONS: Set<String> = setOf(
            "m3u8", "mpd",
            "mp4", "mkv", "webm", "mov", "m4v",
            "mp3", "m4a", "aac",
            "vtt", "srt"
        )

        private val OBVIOUS_NON_MEDIA_EXTENSIONS: Set<String> = setOf(
            "css", "scss", "less",
            "js", "mjs", "cjs",
            "woff", "woff2", "ttf", "otf", "eot",
            "svg", "ico", "map", "webmanifest", "wasm"
        )

        private val SEGMENT_EXTENSIONS: Set<String> = setOf(
            "ts", "m4s", "cmfv", "cmfa", "m4f", "f4f"
        )

        private val DISGUISED_PROBE_EXTENSIONS: Set<String> = setOf(
            "txt", "json", "jpg", "jpeg", "png", "gif", "webp", "html", "htm", "bin",
            "php", "dat", "ashx", "cgi", "do"
        )

        private val ANALYTICS_HOST_SUBSTRINGS: List<String> = listOf(
            "google-analytics.com",
            "googletagmanager.com",
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "clarity.ms",
            "sentry.io",
            "hotjar.com",
            "mixpanel.com",
            "amplitude.com",
            "datadoghq.com",
            "segment.io",
            "segment.com",
            "newrelic.com",
            "scorecardresearch.com",
            "quantserve.com",
            "facebook.net"
        )

        private val ANALYTICS_PATH_REGEX = Regex(
            pattern = "(?:^|/)(?:analytics|telemetry|collect|beacon|metrics|pixel|ping|events|tracking|reporting)(?:$|/|\\.|\\?)",
            option = RegexOption.IGNORE_CASE
        )

        private val SEGMENT_PATH_REGEX = Regex(
            pattern = "/(?:seg|segment|chunk|frag|part)[-_./]?\\d+|/(?:seg-|segment|chunk-)|^(?:seg|segment|chunk|frag)[-_]\\d+",
            option = RegexOption.IGNORE_CASE
        )

        private val STANDALONE_VIDEO_SEGMENT_EXCEPTION_REGEX = Regex(
            pattern = "(?:^|/)(?:seg|segment|chunk|frag|part)[-_]?\\d+\\.(?:mp4|m4v|mkv|webm|mov)$",
            option = RegexOption.IGNORE_CASE
        )

        private val STREAMING_PATH_OR_QUERY_CUES: List<String> = listOf(
            "master", "playlist", "index", "manifest", "stream", "hls", "dash",
            "video", "play", "watch", "subs", "subtitle", "caption", "vtt",
            "blob", "media", "token=", "expires=", "sig=", "signature=", "lang="
        )

        private val MISREPORTED_OR_GENERIC_MIMES: Set<String> = setOf(
            "",
            "application/octet-stream",
            "binary/octet-stream",
            "application/binary",
            "text/plain",
            "text/html",
            "application/xhtml+xml",
            "application/json",
            "text/json"
        )

        fun buildMediaHeadersMap(
            referer: String? = null,
            origin: String? = null,
            userAgent: String? = null,
            cookie: String? = null
        ): Map<String, String> {
            val map = LinkedHashMap<String, String>(4)
            sanitizeHeaderValue(referer)?.let { map["Referer"] = it }
            sanitizeHeaderValue(origin)?.let { map["Origin"] = it }
            sanitizeHeaderValue(userAgent)?.let { map["User-Agent"] = it }
            sanitizeHeaderValue(cookie)?.let { map["Cookie"] = it }
            return map
        }

        fun evaluateCandidateStateless(context: ProbeRequestContext): CandidateDecision {
            val trimmedUrl = context.url.trim()
            if (!isValidHttpUrl(trimmedUrl)) return CandidateDecision.SKIP
            val httpUrl = trimmedUrl.toHttpUrlOrNull() ?: return CandidateDecision.SKIP

            val host = httpUrl.host.lowercase(Locale.US)
            val rawPath = httpUrl.encodedPath
            val decodedPath = safeUrlDecode(rawPath)
            val lastSegment = decodedPath.substringAfterLast('/', "").trim()
            val ext = extractExtension(lastSegment)

            // 1. Always skip obvious static assets, analytics/telemetry, and stream segments.
            if (isNonMediaOrSegmentUrl(httpUrl, host, decodedPath, lastSegment, ext)) {
                return CandidateDecision.SKIP
            }

            // 2. Immediately accept clear media URLs (including URLs with long query strings).
            if (ext != null && ext in CLEAR_MEDIA_EXTENSIONS) {
                return CandidateDecision.DIRECT_ACCEPT
            }

            // 3. Check lightweight probe triggers:
            //    a) Explicit Range header (e.g. Range: bytes=0-...)
            if (!context.rangeHeader.isNullOrBlank()) {
                return CandidateDecision.PROBE
            }

            //    b) Explicit Sec-Fetch-Dest: video or audio
            val dest = context.secFetchDest?.trim()?.lowercase(Locale.US)
            if (dest == "video" || dest == "audio") {
                return CandidateDecision.PROBE
            }

            //    c) Extensionless or commonly abused disguised extension + (cross-origin embed OR streaming cue)
            val hasProbeableExtension = ext == null || ext in DISGUISED_PROBE_EXTENSIONS
            if (!hasProbeableExtension) {
                return CandidateDecision.SKIP
            }

            val isCrossOriginEmbed = isDifferentHost(context.referer, context.mainPageUrl)
            if (isCrossOriginEmbed) {
                return CandidateDecision.PROBE
            }

            val pathAndQueryLower = buildString {
                append(decodedPath.lowercase(Locale.US))
                val query = httpUrl.encodedQuery
                if (!query.isNullOrEmpty()) {
                    append('?')
                    append(query.lowercase(Locale.US))
                }
            }
            if (STREAMING_PATH_OR_QUERY_CUES.any { cue -> pathAndQueryLower.contains(cue) }) {
                return CandidateDecision.PROBE
            }

            return CandidateDecision.SKIP
        }

        fun isSegmentUrl(url: String): Boolean {
            val httpUrl = url.trim().toHttpUrlOrNull() ?: return false
            val decodedPath = safeUrlDecode(httpUrl.encodedPath)
            val lastSegment = decodedPath.substringAfterLast('/', "").trim()
            val ext = extractExtension(lastSegment)
            return isSegmentUrl(httpUrl, decodedPath, lastSegment, ext)
        }

        fun isNonMediaOrSegmentUrl(url: String): Boolean {
            val httpUrl = url.trim().toHttpUrlOrNull() ?: return true
            val host = httpUrl.host.lowercase(Locale.US)
            val decodedPath = safeUrlDecode(httpUrl.encodedPath)
            val lastSegment = decodedPath.substringAfterLast('/', "").trim()
            val ext = extractExtension(lastSegment)
            return isNonMediaOrSegmentUrl(httpUrl, host, decodedPath, lastSegment, ext)
        }

        private fun isSegmentUrl(
            httpUrl: HttpUrl,
            decodedPath: String,
            lastSegment: String,
            ext: String?
        ): Boolean {
            if (ext != null && ext in SEGMENT_EXTENSIONS) {
                return true
            }

            val lowerPath = decodedPath.lowercase(Locale.US)
            val lowerLast = lastSegment.lowercase(Locale.US)

            // Skip individual stream segments (/seg-, /segment, /chunk-) unless clearly a standalone file.
            if (SEGMENT_PATH_REGEX.containsMatchIn(lowerPath) || SEGMENT_PATH_REGEX.containsMatchIn(lowerLast)) {
                val isClearlyStandalone = ext != null &&
                    ext in CLEAR_MEDIA_EXTENSIONS &&
                    !STANDALONE_VIDEO_SEGMENT_EXCEPTION_REGEX.containsMatchIn(lowerPath) &&
                    !lowerLast.startsWith("seg") &&
                    !lowerLast.startsWith("chunk") &&
                    !lowerLast.startsWith("frag") &&
                    !lowerLast.startsWith("init")
                if (!isClearlyStandalone) {
                    return true
                }
            }

            // Skip DASH/CMAF init segments (e.g. init.m4s, init-v1.mp4)
            if (lowerLast == "init.mp4" || lowerLast.startsWith("init-") || lowerLast.startsWith("init_")) {
                if (ext == null || ext == "mp4" || ext == "m4s" || ext == "cmfv" || ext == "cmfa") {
                    return true
                }
            }

            // Also reject query-embedded segment cues like ?file=seg-12.ts
            val rawQuery = httpUrl.encodedQuery?.lowercase(Locale.US).orEmpty()
            if (rawQuery.endsWith(".ts") || rawQuery.contains(".ts&") ||
                rawQuery.endsWith(".m4s") || rawQuery.contains(".m4s&")
            ) {
                return true
            }

            return false
        }

        private fun isNonMediaOrSegmentUrl(
            httpUrl: HttpUrl,
            host: String,
            decodedPath: String,
            lastSegment: String,
            ext: String?
        ): Boolean {
            if (ext != null && ext in OBVIOUS_NON_MEDIA_EXTENSIONS) {
                return true
            }
            if (isSegmentUrl(httpUrl, decodedPath, lastSegment, ext)) {
                return true
            }
            val hasClearMediaExtension = ext != null && ext in CLEAR_MEDIA_EXTENSIONS
            if (!hasClearMediaExtension) {
                if (ANALYTICS_HOST_SUBSTRINGS.any { host == it || host.endsWith(".$it") }) {
                    return true
                }
                if (ANALYTICS_PATH_REGEX.containsMatchIn(decodedPath)) {
                    return true
                }
            }
            return false
        }

        internal fun classifyPayload(
            url: String,
            contentType: String,
            contentDisposition: String?,
            totalSizeBytes: Long?,
            bytes: ByteArray,
            pageTitle: String? = null
        ): PayloadClassification? {
            val normalizedMime = contentType.substringBefore(';').trim().lowercase(Locale.US)

            // Exclude individual MPEG-TS segments by MIME type
            if (normalizedMime == "video/mp2t" || normalizedMime == "video/mp2p") {
                return null
            }

            val textSampleLen = minOf(bytes.size, 4096)
            val textPrefix = if (textSampleLen > 0) {
                String(bytes, 0, textSampleLen, Charsets.UTF_8)
                    .removePrefix("\uFEFF")
            } else {
                ""
            }
            val trimmedText = textPrefix.trimStart()

            // 1. HLS (#EXTM3U or mpegurl MIME)
            val isMpegUrlMime = normalizedMime.contains("mpegurl")
            val startsWithExtM3u = trimmedText.startsWith("#EXTM3U")
            if (isMpegUrlMime || startsWithExtM3u) {
                val hasMasterTag = trimmedText.contains("#EXT-X-STREAM-INF")
                val hasMediaTag = trimmedText.contains("#EXTINF") ||
                    trimmedText.contains("#EXT-X-TARGETDURATION") ||
                    trimmedText.contains("#EXT-X-MEDIA") ||
                    trimmedText.contains("#EXT-X-VERSION")
                if (isMpegUrlMime || hasMasterTag || hasMediaTag || trimmedText.lineSequence().firstOrNull()?.trim() == "#EXTM3U") {
                    val isAudioOnly = !hasMasterTag && MediaSniffer.isAudioOnlyHlsUrl(url)
                    val (fileName, suggestedTitle) = resolveCleanFileName(
                        url = url,
                        contentDisposition = contentDisposition,
                        targetExtension = "m3u8",
                        pageTitle = pageTitle,
                        fallbackStem = if (hasMasterTag) "master" else "hls_stream",
                        isAdaptiveStream = true
                    )
                    return PayloadClassification(
                        detectedType = DetectedMediaType.HLS,
                        category = if (isAudioOnly) MediaCategory.HLS_AUDIO else MediaCategory.HLS,
                        extension = "m3u8",
                        fileName = fileName,
                        suggestedTitle = suggestedTitle,
                        isMasterPlaylist = hasMasterTag
                    )
                }
            }

            // 2. MPEG-DASH (dash+xml MIME or <MPD within first 4 KB)
            if (normalizedMime.contains("dash+xml") ||
                textPrefix.contains("<mpd", ignoreCase = true)
            ) {
                val (fileName, suggestedTitle) = resolveCleanFileName(
                    url = url,
                    contentDisposition = contentDisposition,
                    targetExtension = "mpd",
                    pageTitle = pageTitle,
                    fallbackStem = "dash_stream",
                    isAdaptiveStream = true
                )
                return PayloadClassification(
                    detectedType = DetectedMediaType.DASH,
                    category = MediaCategory.DASH,
                    extension = "mpd",
                    fileName = fileName,
                    suggestedTitle = suggestedTitle
                )
            }

            // 3. Subtitles (text/vtt, subrip, or WEBVTT prefix)
            val isVttMime = normalizedMime.contains("text/vtt")
            val isSrtMime = normalizedMime.contains("subrip") || normalizedMime == "text/srt"
            val startsWithWebVtt = trimmedText.startsWith("WEBVTT")
            if (isVttMime || isSrtMime || startsWithWebVtt) {
                val subExt = if (isSrtMime && !startsWithWebVtt) "srt" else "vtt"
                val (fileName, suggestedTitle) = resolveCleanFileName(
                    url = url,
                    contentDisposition = contentDisposition,
                    targetExtension = subExt,
                    pageTitle = pageTitle,
                    fallbackStem = "subtitle",
                    isAdaptiveStream = false
                )
                val langBadge = extractLanguageFromUrl(url)
                return PayloadClassification(
                    detectedType = DetectedMediaType.SUBTITLE,
                    category = MediaCategory.SUBTITLE,
                    extension = subExt,
                    fileName = fileName,
                    suggestedTitle = suggestedTitle,
                    fileSizeBytes = totalSizeBytes,
                    languageLabel = langBadge
                )
            }

            // Reject known image formats, HTML, and JSON explicitly
            if (isKnownImageMagic(bytes)) {
                return null
            }

            // 4. Direct Video / Audio by MIME or Magic Bytes
            val magicMatch = detectBinaryMediaMagic(bytes)

            if (normalizedMime.startsWith("video/") || normalizedMime.startsWith("audio/")) {
                if (totalSizeBytes != null && totalSizeBytes < MIN_DIRECT_MEDIA_BYTES) {
                    return null
                }
                val isAudio = normalizedMime.startsWith("audio/") ||
                    (magicMatch?.detectedType == DetectedMediaType.DIRECT_AUDIO)
                val ext = extensionFromMime(normalizedMime)
                    ?: magicMatch?.extension
                    ?: if (isAudio) "m4a" else "mp4"
                val (fileName, suggestedTitle) = resolveCleanFileName(
                    url = url,
                    contentDisposition = contentDisposition,
                    targetExtension = ext,
                    pageTitle = pageTitle,
                    fallbackStem = if (isAudio) "audio_stream" else "video_stream",
                    isAdaptiveStream = false
                )
                return PayloadClassification(
                    detectedType = if (isAudio) DetectedMediaType.DIRECT_AUDIO else DetectedMediaType.DIRECT_VIDEO,
                    category = if (isAudio) MediaCategory.AUDIO else MediaCategory.VIDEO,
                    extension = ext,
                    fileName = fileName,
                    suggestedTitle = suggestedTitle,
                    fileSizeBytes = totalSizeBytes
                )
            }

            // Misreported MIME (application/octet-stream, text/plain, image/*, empty, etc.) with video/audio magic bytes
            val isMisreportedMime = normalizedMime in MISREPORTED_OR_GENERIC_MIMES ||
                normalizedMime.startsWith("image/")
            if (isMisreportedMime && magicMatch != null) {
                if (totalSizeBytes != null && totalSizeBytes < MIN_DIRECT_MEDIA_BYTES) {
                    return null
                }
                val isAudio = magicMatch.detectedType == DetectedMediaType.DIRECT_AUDIO
                val (fileName, suggestedTitle) = resolveCleanFileName(
                    url = url,
                    contentDisposition = contentDisposition,
                    targetExtension = magicMatch.extension,
                    pageTitle = pageTitle,
                    fallbackStem = if (isAudio) "audio_stream" else "video_stream",
                    isAdaptiveStream = false
                )
                return PayloadClassification(
                    detectedType = magicMatch.detectedType,
                    category = if (isAudio) MediaCategory.AUDIO else MediaCategory.VIDEO,
                    extension = magicMatch.extension,
                    fileName = fileName,
                    suggestedTitle = suggestedTitle,
                    fileSizeBytes = totalSizeBytes
                )
            }

            return null
        }

        private data class MagicMatch(
            val detectedType: DetectedMediaType,
            val extension: String
        )

        private fun isKnownImageMagic(bytes: ByteArray): Boolean {
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return true // JPEG
            }
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte() &&
                bytes[4] == 0x0D.toByte() &&
                bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() &&
                bytes[7] == 0x0A.toByte()
            ) {
                return true // PNG
            }
            if (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
            ) {
                return true // WebP
            }
            if (bytes.size >= 6 &&
                bytes[0] == 'G'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == '8'.code.toByte() &&
                (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
                bytes[5] == 'a'.code.toByte()
            ) {
                return true // GIF
            }
            return false
        }

        private fun detectBinaryMediaMagic(bytes: ByteArray): MagicMatch? {
            // MP4 / ISO-BMFF: 'ftyp' at bytes 4..7
            if (bytes.size >= 8 &&
                bytes[4] == 'f'.code.toByte() &&
                bytes[5] == 't'.code.toByte() &&
                bytes[6] == 'y'.code.toByte() &&
                bytes[7] == 'p'.code.toByte()
            ) {
                if (bytes.size >= 12) {
                    val brand = String(bytes, 8, 4, Charsets.US_ASCII)
                    if (brand == "M4A " || brand == "M4B ") {
                        return MagicMatch(DetectedMediaType.DIRECT_AUDIO, "m4a")
                    }
                    if (brand == "qt  ") {
                        return MagicMatch(DetectedMediaType.DIRECT_VIDEO, "mov")
                    }
                }
                return MagicMatch(DetectedMediaType.DIRECT_VIDEO, "mp4")
            }

            // WebM / MKV (EBML): 1A 45 DF A3
            if (bytes.size >= 4 &&
                bytes[0] == 0x1A.toByte() &&
                bytes[1] == 0x45.toByte() &&
                bytes[2] == 0xDF.toByte() &&
                bytes[3] == 0xA3.toByte()
            ) {
                val headerAscii = String(bytes, 0, minOf(bytes.size, 64), Charsets.ISO_8859_1)
                    .lowercase(Locale.US)
                val ext = if (headerAscii.contains("webm")) "webm" else "mkv"
                return MagicMatch(DetectedMediaType.DIRECT_VIDEO, ext)
            }

            // FLV: 46 4C 56 01
            if (bytes.size >= 4 &&
                bytes[0] == 0x46.toByte() &&
                bytes[1] == 0x4C.toByte() &&
                bytes[2] == 0x56.toByte() &&
                bytes[3] == 0x01.toByte()
            ) {
                return MagicMatch(DetectedMediaType.DIRECT_VIDEO, "flv")
            }

            // Ogg: 4F 67 67 53 ("OggS")
            if (bytes.size >= 4 &&
                bytes[0] == 0x4F.toByte() &&
                bytes[1] == 0x67.toByte() &&
                bytes[2] == 0x67.toByte() &&
                bytes[3] == 0x53.toByte()
            ) {
                val headerAscii = String(bytes, 0, minOf(bytes.size, 96), Charsets.ISO_8859_1)
                    .lowercase(Locale.US)
                return if (headerAscii.contains("theora") || headerAscii.contains("vp8")) {
                    MagicMatch(DetectedMediaType.DIRECT_VIDEO, "ogv")
                } else {
                    MagicMatch(DetectedMediaType.DIRECT_AUDIO, "ogg")
                }
            }

            return null
        }

        private fun extensionFromMime(normalizedMime: String): String? = when (normalizedMime) {
            "video/mp4", "video/m4v", "video/x-m4v" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska", "video/matroska" -> "mkv"
            "video/quicktime" -> "mov"
            "video/x-flv" -> "flv"
            "video/ogg" -> "ogv"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/x-m4a", "audio/m4a" -> "m4a"
            "audio/aac", "audio/x-aac" -> "aac"
            "audio/webm" -> "weba"
            "audio/ogg" -> "ogg"
            "audio/flac" -> "flac"
            "audio/wav", "audio/x-wav" -> "wav"
            else -> null
        }

        private fun resolveCleanFileName(
            url: String,
            contentDisposition: String?,
            targetExtension: String,
            pageTitle: String?,
            fallbackStem: String,
            isAdaptiveStream: Boolean
        ): Pair<String, String?> {
            val cleanExt = targetExtension.lowercase(Locale.US)
            val dispositionName = contentDisposition?.let { extractFileNameFromDisposition(it) }
                ?.takeIf { it.isNotBlank() }

            if (dispositionName != null) {
                val sanitized = sanitizeWithTargetExtension(dispositionName, cleanExt)
                return sanitized to sanitized
            }

            val parsedPath = url.toHttpUrlOrNull()?.encodedPath.orEmpty()
            val rawLastSegment = safeUrlDecode(parsedPath.substringAfterLast('/', "")).trim()
            val strippedStem = stripDisguisedOrAnyExtension(rawLastSegment)

            val rawFileName = if (strippedStem.isNotBlank()) {
                DownloadRepository.sanitizeFileName("$strippedStem.$cleanExt")
            } else {
                DownloadRepository.sanitizeFileName("$fallbackStem.$cleanExt")
            }

            val titleOutputExt = if (isAdaptiveStream) "mp4" else cleanExt
            val sanitizedTitle = sanitizePageTitleForFileName(pageTitle, titleOutputExt)
            val useTitle = sanitizedTitle != null && (
                strippedStem.isBlank() ||
                    MediaSniffer.isGenericOrRandomMediaName("$strippedStem.$cleanExt") ||
                    extractExtension(rawLastSegment) in DISGUISED_PROBE_EXTENSIONS
                )

            return if (useTitle && !isAdaptiveStream) {
                sanitizedTitle to sanitizedTitle
            } else {
                rawFileName to sanitizedTitle
            }
        }

        private fun sanitizeWithTargetExtension(rawName: String, targetExt: String): String {
            val sanitized = DownloadRepository.sanitizeFileName(rawName).trim('.')
            val currentExt = extractExtension(sanitized)
            if (currentExt != null && currentExt.equals(targetExt, ignoreCase = true)) {
                return sanitized
            }
            val stem = if (currentExt != null && (currentExt in DISGUISED_PROBE_EXTENSIONS || currentExt != targetExt)) {
                sanitized.substringBeforeLast('.', sanitized)
            } else {
                sanitized
            }.ifBlank { "media" }
            return DownloadRepository.sanitizeFileName("$stem.$targetExt")
        }

        private fun stripDisguisedOrAnyExtension(segment: String): String {
            if (segment.isBlank()) return ""
            val clean = segment.substringBefore('?').substringBefore('#').trim().trimEnd('.')
            val ext = extractExtension(clean)
            return if (ext != null) {
                clean.substringBeforeLast('.', clean).trim()
            } else {
                clean
            }
        }

        private fun sanitizePageTitleForFileName(pageTitle: String?, targetExt: String): String? {
            val raw = pageTitle?.trim() ?: return null
            if (raw.length < 2) return null
            if (raw.equals("Tab Baru", ignoreCase = true) ||
                raw.equals("New tab", ignoreCase = true) ||
                raw.equals("about:blank", ignoreCase = true) ||
                raw.startsWith("http://", ignoreCase = true) ||
                raw.startsWith("https://", ignoreCase = true)
            ) {
                return null
            }
            val normalized = raw.replace(Regex("\\s+"), " ").trim().take(80).trim()
            val sanitizedBase = DownloadRepository.sanitizeFileName(normalized).trim('.').trim()
            if (sanitizedBase.length < 2) return null
            return if (sanitizedBase.endsWith(".$targetExt", ignoreCase = true)) {
                sanitizedBase
            } else {
                "$sanitizedBase.$targetExt"
            }
        }

        private fun extractLanguageFromUrl(url: String): String? {
            val httpUrl = url.toHttpUrlOrNull() ?: return null
            val lang = httpUrl.queryParameter("lang")
                ?: httpUrl.queryParameter("srclang")
                ?: httpUrl.queryParameter("language")
                ?: httpUrl.queryParameter("locale")
            return lang?.trim()?.takeIf { it.isNotEmpty() && it.length <= 16 }?.uppercase(Locale.US)
        }

        internal fun parseTotalFromContentRange(contentRange: String?): Long? {
            if (contentRange.isNullOrBlank()) return null
            val totalPart = contentRange.substringAfter('/', "").trim()
            if (totalPart.isEmpty() || totalPart == "*") return null
            return totalPart.toLongOrNull()?.takeIf { it >= 0L }
        }

        private fun extractFileNameFromDisposition(value: String): String? {
            val utf8Match = Regex("filename\\*\\s*=\\s*UTF-8''([^;\\r\\n]+)", RegexOption.IGNORE_CASE)
                .find(value)
            if (utf8Match != null) {
                return safeUrlDecode(utf8Match.groupValues[1].trim().trim('"'))
            }
            val plainMatch = Regex("filename\\s*=\\s*\"?([^\";\\r\\n]+)\"?", RegexOption.IGNORE_CASE)
                .find(value)
            return plainMatch?.groupValues?.get(1)?.trim()
        }

        private fun isDifferentHost(refererUrl: String?, mainPageUrl: String?): Boolean {
            val refHost = refererUrl?.trim()?.toHttpUrlOrNull()?.host?.lowercase(Locale.US) ?: return false
            val pageHost = mainPageUrl?.trim()?.toHttpUrlOrNull()?.host?.lowercase(Locale.US) ?: return false
            return refHost != pageHost
        }

        private fun isValidHttpUrl(url: String): Boolean {
            return url.startsWith("http://", ignoreCase = true) ||
                url.startsWith("https://", ignoreCase = true)
        }

        private fun normalizeCacheKey(url: String): String = url.trim().substringBefore('#')

        private fun extractExtension(name: String): String? {
            if (name.isBlank()) return null
            val clean = name.substringBefore('?').substringBefore('#').trim().trimEnd('.')
            val dotIndex = clean.lastIndexOf('.')
            if (dotIndex <= 0 || dotIndex >= clean.lastIndex) return null
            val ext = clean.substring(dotIndex + 1).lowercase(Locale.US)
            if (ext.length > 8 || !ext.all { it.isLetterOrDigit() }) return null
            return ext
        }

        private fun safeUrlDecode(raw: String): String {
            return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        }

        private fun sanitizeHeaderValue(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (!CustomHeadersParser.isValidHeaderValue(trimmed)) {
                val cleaned = buildString(trimmed.length) {
                    for (ch in trimmed) {
                        if (ch == '\t' || ch in '\u0020'..'\u007E') append(ch)
                    }
                }.trim()
                return cleaned.takeIf { it.isNotEmpty() }
            }
            return trimmed.takeIf { it.isNotEmpty() }
        }
    }
}
