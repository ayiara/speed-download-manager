package com.sdm.speeddownloadmanager.browser

import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.local.BrowserHistoryEntity
import com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

enum class OmniboxSuggestionType {
    BOOKMARK,
    HISTORY,
    SEARCH
}

data class OmniboxSuggestion(
    val title: String,
    val subtitle: String,
    val queryOrUrl: String,
    val type: OmniboxSuggestionType,
    val historyId: Long? = null
)

/**
 * Pure, testable Smart Omnibox engine:
 * - Instant local autocomplete matching Bookmarks + History with prefix/host ranking & URL deduplication.
 * - Optional asynchronous live search suggestions using the active [BrowserSearchEngine] and the
 *   app's OkHttpClient (inheriting proxy / DoH settings).
 * - Strict privacy guardrails: live network fetch is completely disabled in Private tabs, when
 *   search suggestions are disabled, for URL/domain/IP-like input, or for STARTPAGE/CUSTOM engines.
 */
object OmniboxSuggestionEngine {

    const val DEFAULT_MAX_LOCAL_RESULTS = 4
    const val DEFAULT_MAX_LIVE_RESULTS = 5
    const val LIVE_SUGGESTION_DEBOUNCE_MS = 250L
    private const val LIVE_CONNECT_TIMEOUT_MS = 2_500L
    private const val LIVE_READ_TIMEOUT_MS = 2_500L
    private const val LIVE_CALL_TIMEOUT_MS = 3_000L
    private const val MAX_RESPONSE_BYTES = 64 * 1024

    private val NON_SEARCH_SCHEMES = listOf(
        "http://",
        "https://",
        "about:",
        "javascript:",
        "file://",
        "content://",
        "data:",
        "mailto:",
        "tel:"
    )

    /**
     * Normalizes a URL for deduplication (trim, strip trailing slash, lowercase scheme & host).
     */
    fun normalizeUrlForDedup(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx > 0) {
            val scheme = trimmed.substring(0, schemeIdx).lowercase(Locale.US)
            val rest = trimmed.substring(schemeIdx + 3)
            val pathIdx = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            val host = (if (pathIdx >= 0) rest.substring(0, pathIdx) else rest)
                .lowercase(Locale.US)
                .removePrefix("www.")
            val tail = if (pathIdx >= 0) rest.substring(pathIdx) else ""
            return "$scheme://$host$tail"
        }
        return trimmed.lowercase(Locale.US)
    }

    /**
     * Detects whether [rawInput] looks like a URL, domain, IP address, or special scheme.
     * Used as a privacy guardrail so URLs/domains are never leaked to a search suggestion endpoint.
     */
    fun looksLikeUrlOrDomain(rawInput: String): Boolean {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(Locale.US)
        if (trimmed.contains("://")) return true
        if (NON_SEARCH_SCHEMES.any { lower.startsWith(it) }) return true
        if (lower == "localhost" || lower.startsWith("localhost:") || lower.startsWith("localhost/")) {
            return true
        }
        if (trimmed.startsWith("[") && trimmed.contains("]")) return true
        if (!trimmed.any { it.isWhitespace() } && trimmed.contains('.')) {
            // Avoid blocking trailing dot alone like "a."? Even "a.b" or "192.168.1.1" or "site.com"
            // should be treated as domain/IP-like.
            val dotIdx = trimmed.indexOf('.')
            if (dotIdx > 0 && dotIdx < trimmed.length - 1) return true
        }
        return false
    }

    /**
     * Enforces all privacy guardrails before allowing any network call for live search suggestions.
     */
    fun shouldFetchLiveSuggestions(
        query: String,
        engine: BrowserSearchEngine,
        isPrivate: Boolean,
        searchSuggestionsEnabled: Boolean
    ): Boolean {
        if (isPrivate) return false
        if (!searchSuggestionsEnabled) return false
        val trimmed = query.trim()
        if (trimmed.length < 2) return false
        if (looksLikeUrlOrDomain(trimmed)) return false
        return buildSuggestionRequestUrl(trimmed, engine) != null
    }

    /**
     * Builds the autocomplete endpoint URL for supported search engines.
     * Returns null for [BrowserSearchEngine.STARTPAGE] and [BrowserSearchEngine.CUSTOM] so live
     * fetching is safely skipped.
     */
    fun buildSuggestionRequestUrl(
        query: String,
        engine: BrowserSearchEngine
    ): String? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        val encoded = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        return when (engine) {
            BrowserSearchEngine.GOOGLE ->
                "https://suggestqueries.google.com/complete/search?client=firefox&q=$encoded"
            BrowserSearchEngine.DUCKDUCKGO ->
                "https://duckduckgo.com/ac/?q=$encoded&type=list"
            BrowserSearchEngine.BING ->
                "https://api.bing.com/osjson.aspx?query=$encoded"
            BrowserSearchEngine.BRAVE ->
                "https://search.brave.com/api/suggest?q=$encoded"
            BrowserSearchEngine.ECOSIA ->
                "https://ac.ecosia.org/autocomplete?q=$encoded&type=list"
            BrowserSearchEngine.STARTPAGE,
            BrowserSearchEngine.CUSTOM -> null
        }
    }

    /**
     * Ranks and deduplicates instant local suggestions from [bookmarks] and [history].
     *
     * When [query] is blank, returns recent bookmarks + history for quick access.
     * When [query] is non-blank, prioritizes prefix matches on host/URL and title, deduplicates
     * by normalized URL, and limits to [maxLocalResults] (default 4).
     */
    fun buildLocalSuggestions(
        query: String,
        bookmarks: List<BookmarkEntity>,
        history: List<BrowserHistoryEntity>,
        maxLocalResults: Int = DEFAULT_MAX_LOCAL_RESULTS,
        emptyQueryBookmarkLimit: Int = 6,
        emptyQueryHistoryLimit: Int = 12
    ): List<OmniboxSuggestion> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            val results = ArrayList<OmniboxSuggestion>(emptyQueryBookmarkLimit + emptyQueryHistoryLimit)
            val seen = HashSet<String>()
            bookmarks.take(emptyQueryBookmarkLimit).forEach { bm ->
                val key = normalizeUrlForDedup(bm.url)
                if (key.isNotEmpty() && seen.add(key)) {
                    results.add(
                        OmniboxSuggestion(
                            title = bm.title.ifBlank { bm.url },
                            subtitle = bm.url,
                            queryOrUrl = bm.url,
                            type = OmniboxSuggestionType.BOOKMARK
                        )
                    )
                }
            }
            history.take(emptyQueryHistoryLimit).forEach { h ->
                val key = normalizeUrlForDedup(h.url)
                if (key.isNotEmpty() && seen.add(key)) {
                    results.add(
                        OmniboxSuggestion(
                            title = h.title.ifBlank { h.url },
                            subtitle = h.url,
                            queryOrUrl = h.url,
                            type = OmniboxSuggestionType.HISTORY,
                            historyId = h.id
                        )
                    )
                }
            }
            return results
        }

        val lowerQuery = trimmed.lowercase(Locale.US)
        val normalizedQuery = lowerQuery.trimEnd('/')

        data class ScoredCandidate(
            val suggestion: OmniboxSuggestion,
            val dedupKey: String,
            val score: Int,
            val orderIndex: Int
        )

        val candidates = ArrayList<ScoredCandidate>()
        var idx = 0

        bookmarks.forEach { bm ->
            val score = computeLocalMatchScore(
                queryLower = lowerQuery,
                normalizedQuery = normalizedQuery,
                title = bm.title,
                url = bm.url,
                isBookmark = true
            )
            if (score > 0) {
                val key = normalizeUrlForDedup(bm.url)
                if (key.isNotEmpty()) {
                    candidates.add(
                        ScoredCandidate(
                            suggestion = OmniboxSuggestion(
                                title = bm.title.ifBlank { bm.url },
                                subtitle = bm.url,
                                queryOrUrl = bm.url,
                                type = OmniboxSuggestionType.BOOKMARK
                            ),
                            dedupKey = key,
                            score = score,
                            orderIndex = idx++
                        )
                    )
                }
            }
        }

        history.forEach { entry ->
            val score = computeLocalMatchScore(
                queryLower = lowerQuery,
                normalizedQuery = normalizedQuery,
                title = entry.title,
                url = entry.url,
                isBookmark = false
            )
            if (score > 0) {
                val key = normalizeUrlForDedup(entry.url)
                if (key.isNotEmpty()) {
                    candidates.add(
                        ScoredCandidate(
                            suggestion = OmniboxSuggestion(
                                title = entry.title.ifBlank { entry.url },
                                subtitle = entry.url,
                                queryOrUrl = entry.url,
                                type = OmniboxSuggestionType.HISTORY,
                                historyId = entry.id
                            ),
                            dedupKey = key,
                            score = score,
                            orderIndex = idx++
                        )
                    )
                }
            }
        }

        val sorted = candidates.sortedWith(
            compareByDescending<ScoredCandidate> { it.score }
                .thenBy { it.orderIndex }
        )

        val seen = HashSet<String>()
        val results = ArrayList<OmniboxSuggestion>(maxLocalResults.coerceAtLeast(0))
        for (candidate in sorted) {
            if (results.size >= maxLocalResults) break
            if (seen.add(candidate.dedupKey)) {
                results.add(candidate.suggestion)
            }
        }
        return results
    }

    private fun computeLocalMatchScore(
        queryLower: String,
        normalizedQuery: String,
        title: String,
        url: String,
        isBookmark: Boolean
    ): Int {
        val host = PerSiteBrowserPolicy.normalizeDomain(url).orEmpty()
        val urlLower = url.trim().lowercase(Locale.US)
        val urlNoScheme = urlLower
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
        val titleLower = title.trim().lowercase(Locale.US)

        var score = when {
            host.startsWith(normalizedQuery) && normalizedQuery.isNotEmpty() -> 100
            urlNoScheme.startsWith(normalizedQuery) && normalizedQuery.isNotEmpty() -> 92
            urlLower.startsWith(normalizedQuery) && normalizedQuery.isNotEmpty() -> 88
            titleLower.startsWith(queryLower) -> 85
            titleLower.contains(" $queryLower") -> 70
            host.contains(normalizedQuery) && normalizedQuery.isNotEmpty() -> 62
            titleLower.contains(queryLower) -> 55
            urlLower.contains(queryLower) -> 45
            normalizedQuery.isNotEmpty() && urlLower.trimEnd('/').contains(normalizedQuery) -> 42
            else -> 0
        }

        if (score > 0 && isBookmark) {
            score += 6
        }
        return score
    }

    /**
     * Parses OpenSearch / autocomplete JSON responses from Google, DuckDuckGo, Bing, Brave, Ecosia.
     * Supports:
     * - OpenSearch array: `["query", ["suggestion 1", "suggestion 2", ...]]`
     * - DuckDuckGo object array: `[{"phrase": "suggestion 1"}, ...]`
     * - Object with array: `{"suggestions": ["suggestion 1", ...]}`
     */
    fun parseSuggestionsResponse(
        rawBody: String?,
        originalQuery: String = "",
        maxResults: Int = DEFAULT_MAX_LIVE_RESULTS
    ): List<String> {
        val body = rawBody?.trim().orEmpty()
        if (body.isEmpty() || maxResults <= 0) return emptyList()

        val extracted = mutableListOf<String>()
        runCatching {
            when {
                body.startsWith("[") -> {
                    val root = JSONArray(body)
                    if (root.length() >= 2 && root.optJSONArray(1) != null) {
                        val suggestionsArray = root.getJSONArray(1)
                        for (i in 0 until suggestionsArray.length()) {
                            val item = suggestionsArray.optString(i).trim()
                            if (item.isNotEmpty()) extracted.add(item)
                        }
                    } else {
                        // DuckDuckGo legacy format: [{"phrase": "..."}]
                        for (i in 0 until root.length()) {
                            val obj = root.optJSONObject(i) ?: continue
                            val phrase = obj.optString("phrase").trim()
                            if (phrase.isNotEmpty()) extracted.add(phrase)
                        }
                    }
                }
                body.startsWith("{") -> {
                    val root = JSONObject(body)
                    val arr = root.optJSONArray("suggestions")
                        ?: root.optJSONArray("results")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val item = arr.optString(i).trim()
                            if (item.isNotEmpty()) extracted.add(item)
                        }
                    }
                }
            }
        }

        val normalizedQuery = originalQuery.trim().lowercase(Locale.US)
        val seen = HashSet<String>()
        val results = ArrayList<String>(maxResults)
        for (item in extracted) {
            if (results.size >= maxResults) break
            val key = item.lowercase(Locale.US)
            if (key == normalizedQuery) continue
            if (seen.add(key)) {
                results.add(item)
            }
        }
        return results
    }

    /**
     * Fetches live search suggestions asynchronously using [clientProvider] (inheriting proxy & DoH).
     * Automatically cancels the underlying OkHttp [Call] if the coroutine is cancelled, and fails
     * silently (returns empty list) on any network error or timeout.
     */
    suspend fun fetchLiveSuggestions(
        query: String,
        engine: BrowserSearchEngine,
        isPrivate: Boolean,
        searchSuggestionsEnabled: Boolean,
        clientProvider: () -> OkHttpClient,
        maxResults: Int = DEFAULT_MAX_LIVE_RESULTS
    ): List<OmniboxSuggestion> {
        if (!shouldFetchLiveSuggestions(query, engine, isPrivate, searchSuggestionsEnabled)) {
            return emptyList()
        }
        val requestUrl = buildSuggestionRequestUrl(query, engine) ?: return emptyList()

        return withContext(Dispatchers.IO) {
            runCatching {
                val client = clientProvider()
                    .newBuilder()
                    .connectTimeout(LIVE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .readTimeout(LIVE_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .callTimeout(LIVE_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .build()

                val request = Request.Builder()
                    .url(requestUrl)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("User-Agent", "Mozilla/5.0 (Android) SpeedDownloadManager")
                    .get()
                    .build()

                val bodyString = executeCancellable(client.newCall(request)) ?: return@withContext emptyList()
                parseSuggestionsResponse(
                    rawBody = bodyString,
                    originalQuery = query,
                    maxResults = maxResults
                ).map { suggestion ->
                    OmniboxSuggestion(
                        title = suggestion,
                        subtitle = "",
                        queryOrUrl = suggestion,
                        type = OmniboxSuggestionType.SEARCH
                    )
                }
            }.getOrDefault(emptyList())
        }
    }

    private suspend fun executeCancellable(call: Call): String? = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            runCatching { call.cancel() }
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    cont.resume(null)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        if (cont.isActive) cont.resume(null)
                        return
                    }
                    val body = runCatching {
                        val source = resp.body?.source() ?: return@runCatching null
                        source.request(MAX_RESPONSE_BYTES.toLong())
                        val buffer = source.buffer
                        val length = minOf(buffer.size, MAX_RESPONSE_BYTES.toLong())
                        buffer.clone().readUtf8(length)
                    }.getOrNull()
                    if (cont.isActive) {
                        cont.resume(body)
                    }
                }
            }
        })
    }
}
