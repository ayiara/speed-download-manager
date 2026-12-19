package com.sdm.speeddownloadmanager.engine.extractor

import java.net.URI
import java.util.Locale

/**
 * Detects TikTok *photo mode* posts, i.e. slideshow posts served from `/photo/` or `/slide/`
 * paths. Those pages contain a still image carousel instead of a video stream, so `yt-dlp`
 * raises a raw "Unsupported URL" error.
 *
 * Instead of surfacing that cryptic message, SDM explains the situation and offers the
 * "Open in Speed Browser to capture video" fallback.
 */
object TikTokPhotoModeDetector {

    private val TIKTOK_HOSTS = listOf(
        "tiktok.com",
        "tiktokv.com",
        "tiktokcdn.com",
        "tiktok.us"
    )

    private val PHOTO_PATH_SEGMENTS = setOf(
        "photo",
        "slides",
        "slide"
    )

    /**
     * Returns `true` when [url] points at a TikTok photo/slideshow post.
     *
     * Pure string/URI parsing so it is fully unit-testable and never performs network I/O.
     */
    fun isTikTokPhotoModeUrl(url: String): Boolean {
        val parts = parse(url.trim()) ?: return false
        if (!isTikTokHost(parts.host)) return false
        return parts.path
            .split('/')
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .any { it.isNotEmpty() && it in PHOTO_PATH_SEGMENTS }
    }

    /** Extracts the identifier segment that follows `/photo/` or `/slide/`, if any. */
    fun photoPostId(url: String): String? {
        val parts = parse(url.trim()) ?: return null
        val segments = parts.path.split('/').filter { it.isNotEmpty() }
        val markerIndex = segments.indexOfFirst { it.lowercase(Locale.ROOT) in PHOTO_PATH_SEGMENTS }
        if (markerIndex < 0) return null
        return segments.getOrNull(markerIndex + 1)?.takeIf { it.isNotBlank() }
    }

    private data class ParsedUrl(val host: String, val path: String)

    private fun parse(rawUrl: String): ParsedUrl? {
        val lower = rawUrl.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null

        runCatching { URI(rawUrl) }.getOrNull()?.let { uri ->
            val host = uri.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)
            if (!host.isNullOrEmpty()) {
                return ParsedUrl(host = host, path = uri.rawPath.orEmpty())
            }
        }

        // Manual fallback for URLs carrying unescaped query characters.
        val withoutScheme = rawUrl.substringAfter("://")
        val beforeQuery = withoutScheme.substringBefore('#').substringBefore('?')
        val authority = beforeQuery.substringBefore('/').substringAfterLast('@')
        val host = authority.substringBefore(':').trim().trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty()) return null
        val path = if ('/' in beforeQuery) "/" + beforeQuery.substringAfter('/') else ""
        return ParsedUrl(host = host, path = path)
    }

    private fun isTikTokHost(host: String): Boolean =
        TIKTOK_HOSTS.any { domain -> host == domain || host.endsWith(".$domain") }
}
