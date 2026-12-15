package com.sdm.speeddownloadmanager.browser

import com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Manifest-driven per-tab tracker that suppresses child HLS video variant playlists
 * (`#EXT-X-STREAM-INF`) and audio rendition playlists (`#EXT-X-MEDIA:TYPE=AUDIO`) once their
 * parent `master.m3u8` has been parsed.
 *
 * - Never blocks by naive filename matching: standalone `video.m3u8` or `audio.m3u8` streams with
 *   no referencing master remain untouched.
 * - Never suppresses `#EXT-X-MEDIA:TYPE=SUBTITLES` renditions or the master playlist itself.
 * - Thread-safe and lock-free for concurrent WebView, Service Worker, and background probe threads.
 */
class HlsMasterChildTracker {

    private val suppressedByTab = ConcurrentHashMap<String, MutableSet<String>>()

    /**
     * Registers all video variant and audio rendition URLs referenced by [master] for [tabId].
     * Returns the set of normalized suppressed child URLs extracted from [master].
     */
    fun registerMasterPlaylist(
        tabId: String,
        master: HlsInspectionResult.MasterPlaylist
    ): Set<String> {
        val children = extractSuppressedChildUrls(master)
        registerSuppressedUrls(tabId, children)
        return children
    }

    /**
     * Registers already-normalized child URL keys (e.g., restored from a cached master probe).
     */
    fun registerSuppressedUrls(tabId: String, normalizedUrls: Set<String>) {
        if (normalizedUrls.isEmpty()) return
        val tabSet = suppressedByTab.computeIfAbsent(tabId) { ConcurrentHashMap.newKeySet() }
        tabSet.addAll(normalizedUrls)
    }

    /**
     * Returns `true` if [url] matches a child video/audio playlist already claimed by a parsed
     * master playlist in [tabId].
     */
    fun isSuppressedChild(tabId: String, url: String): Boolean {
        val tabSet = suppressedByTab[tabId] ?: return false
        if (tabSet.isEmpty()) return false
        val normalized = normalizePlaylistUrl(url) ?: return false
        return normalized in tabSet
    }

    /**
     * Retroactively filters out any already-captured child HLS video/audio items in [items]
     * whose normalized URL is now suppressed for [tabId]. Subtitles and non-HLS items are never removed.
     */
    fun filterVisibleItems(
        tabId: String,
        items: List<DetectedMediaItem>
    ): List<DetectedMediaItem> {
        val tabSet = suppressedByTab[tabId]
        if (tabSet.isNullOrEmpty() || items.isEmpty()) return items
        return items.filterNot { item ->
            shouldSuppressItem(tabId, item)
        }
    }

    fun shouldSuppressItem(tabId: String, item: DetectedMediaItem): Boolean {
        if (!item.isHls || item.isSubtitle) return false
        return isSuppressedChild(tabId, item.url)
    }

    fun clearTab(tabId: String) {
        suppressedByTab.remove(tabId)
    }

    fun clearAll() {
        suppressedByTab.clear()
    }

    companion object {

        /**
         * Extracts normalized child video (`#EXT-X-STREAM-INF`) and audio (`#EXT-X-MEDIA:TYPE=AUDIO`)
         * URLs from [master], intentionally excluding subtitles and the master URL itself.
         */
        fun extractSuppressedChildUrls(master: HlsInspectionResult.MasterPlaylist): Set<String> {
            val masterKey = normalizePlaylistUrl(master.playlistUrl)
            val result = LinkedHashSet<String>()

            for (variant in master.variants) {
                normalizePlaylistUrl(variant.url)?.let { key ->
                    if (key != masterKey) result.add(key)
                }
                variant.audioPlaylistUrl?.let { audioUrl ->
                    normalizePlaylistUrl(audioUrl)?.let { key ->
                        if (key != masterKey) result.add(key)
                    }
                }
            }

            for (audio in master.audioRenditions) {
                audio.uri?.let { audioUri ->
                    normalizePlaylistUrl(audioUri)?.let { key ->
                        if (key != masterKey) result.add(key)
                    }
                }
            }

            // Subtitle renditions (#EXT-X-MEDIA:TYPE=SUBTITLES) are intentionally NOT suppressed.
            return result
        }

        /**
         * Canonicalizes a playlist URL for exact manifest-child matching:
         * - Trims whitespace and removes `#fragment`.
         * - Lowercases scheme and host, removes default ports (`:80` / `:443`).
         * - Preserves query parameters (sorted deterministically) so query-distinguished playlists
         *   (e.g. `?type=master` vs `?type=video`) never collide.
         */
        fun normalizePlaylistUrl(rawUrl: String?): String? {
            val trimmed = rawUrl?.trim()?.substringBefore('#')?.trim().orEmpty()
            if (trimmed.isEmpty()) return null

            val httpUrl = trimmed.toHttpUrlOrNull()
                ?: return trimmed

            val scheme = httpUrl.scheme.lowercase(Locale.US)
            val host = httpUrl.host.lowercase(Locale.US)
            val isDefaultPort = (scheme == "http" && httpUrl.port == 80) ||
                (scheme == "https" && httpUrl.port == 443)
            val portPart = if (isDefaultPort) "" else ":${httpUrl.port}"

            val base = "$scheme://$host$portPart${httpUrl.encodedPath}"
            val queryCount = httpUrl.querySize
            if (queryCount == 0) {
                return base
            }

            val queryPairs = ArrayList<Pair<String, String?>>(queryCount)
            for (i in 0 until queryCount) {
                queryPairs.add(httpUrl.queryParameterName(i) to httpUrl.queryParameterValue(i))
            }
            queryPairs.sortWith(compareBy<Pair<String, String?>>({ it.first }, { it.second.orEmpty() }))

            return buildString(base.length + 32) {
                append(base)
                append('?')
                queryPairs.forEachIndexed { idx, (k, v) ->
                    if (idx > 0) append('&')
                    append(k)
                    if (v != null) {
                        append('=')
                        append(v)
                    }
                }
            }
        }
    }
}
