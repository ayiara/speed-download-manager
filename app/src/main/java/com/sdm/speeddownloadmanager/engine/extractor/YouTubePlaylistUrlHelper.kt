package com.sdm.speeddownloadmanager.engine.extractor

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Classification of YouTube URLs for distinguishing single videos, pure playlists,
 * and single videos carrying an accompanying `&list=` playlist parameter.
 */
enum class YouTubeUrlKind {
    NONE,
    SINGLE_VIDEO,
    PURE_PLAYLIST,
    VIDEO_IN_PLAYLIST
}

/**
 * Structured YouTube URL detection result with canonical single-video and playlist URLs.
 */
data class YouTubePlaylistDetection(
    val kind: YouTubeUrlKind,
    val videoId: String? = null,
    val playlistId: String? = null,
    val canonicalVideoUrl: String? = null,
    val canonicalPlaylistUrl: String? = null,
    val isAutoMix: Boolean = false
) {
    val hasPlaylistOption: Boolean
        get() = kind == YouTubeUrlKind.PURE_PLAYLIST || kind == YouTubeUrlKind.VIDEO_IN_PLAYLIST
}

/**
 * Pure-Kotlin helper detecting YouTube Playlist links (`youtube.com/playlist?list=...`)
 * and single-video links with an embedded `&list=` parameter (`watch?v=...&list=...`,
 * `youtu.be/<id>?list=...`) without modifying non-YouTube URLs.
 */
object YouTubePlaylistUrlHelper {

    private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_-]{2,128}$")

    fun detect(rawUrl: String): YouTubePlaylistDetection {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return YouTubePlaylistDetection(YouTubeUrlKind.NONE)

        val parts = parseParts(trimmed) ?: return YouTubePlaylistDetection(YouTubeUrlKind.NONE)
        val host = parts.host
        if (!isYouTubeHost(host)) return YouTubePlaylistDetection(YouTubeUrlKind.NONE)

        val path = parts.path.trim()
        val lowerPath = path.lowercase(Locale.ROOT)
        val queryParams = parseQueryParams(parts.query)
        val playlistId = queryParams["list"]?.takeIf { isValidId(it) }
        val isAutoMix = playlistId != null && isAutoMixListId(playlistId)
        val playlistHost = if (host == "music.youtube.com") "music.youtube.com" else "www.youtube.com"
        val canonicalPlaylist = playlistId?.let { "https://$playlistHost/playlist?list=$it" }

        // Shortlink: https://youtu.be/<videoId>?list=<playlistId>
        if (host == "youtu.be" || host.endsWith(".youtu.be")) {
            val videoId = path.trim('/').substringBefore('/').takeIf { isValidId(it) }
            if (videoId != null) {
                val canonicalVideo = "https://youtu.be/$videoId"
                return if (playlistId != null) {
                    YouTubePlaylistDetection(
                        kind = YouTubeUrlKind.VIDEO_IN_PLAYLIST,
                        videoId = videoId,
                        playlistId = playlistId,
                        canonicalVideoUrl = canonicalVideo,
                        canonicalPlaylistUrl = canonicalPlaylist,
                        isAutoMix = isAutoMix
                    )
                } else {
                    YouTubePlaylistDetection(
                        kind = YouTubeUrlKind.SINGLE_VIDEO,
                        videoId = videoId,
                        canonicalVideoUrl = canonicalVideo
                    )
                }
            }
            return YouTubePlaylistDetection(YouTubeUrlKind.NONE)
        }

        // Pure playlist page: /playlist?list=...
        if (lowerPath == "/playlist" || lowerPath.startsWith("/playlist/")) {
            if (playlistId != null) {
                return YouTubePlaylistDetection(
                    kind = YouTubeUrlKind.PURE_PLAYLIST,
                    playlistId = playlistId,
                    canonicalPlaylistUrl = canonicalPlaylist,
                    isAutoMix = isAutoMix
                )
            }
            return YouTubePlaylistDetection(YouTubeUrlKind.NONE)
        }

        // Watch page: /watch?v=... or /watch?v=...&list=... or /watch?list=...
        if (lowerPath == "/watch" || lowerPath.startsWith("/watch/")) {
            val videoId = queryParams["v"]?.takeIf { isValidId(it) }
            if (videoId != null && playlistId != null) {
                val videoHost = if (host == "music.youtube.com") "music.youtube.com" else "www.youtube.com"
                return YouTubePlaylistDetection(
                    kind = YouTubeUrlKind.VIDEO_IN_PLAYLIST,
                    videoId = videoId,
                    playlistId = playlistId,
                    canonicalVideoUrl = "https://$videoHost/watch?v=$videoId",
                    canonicalPlaylistUrl = canonicalPlaylist,
                    isAutoMix = isAutoMix
                )
            }
            if (videoId != null) {
                val videoHost = if (host == "music.youtube.com") "music.youtube.com" else "www.youtube.com"
                return YouTubePlaylistDetection(
                    kind = YouTubeUrlKind.SINGLE_VIDEO,
                    videoId = videoId,
                    canonicalVideoUrl = "https://$videoHost/watch?v=$videoId"
                )
            }
            if (playlistId != null) {
                return YouTubePlaylistDetection(
                    kind = YouTubeUrlKind.PURE_PLAYLIST,
                    playlistId = playlistId,
                    canonicalPlaylistUrl = canonicalPlaylist,
                    isAutoMix = isAutoMix
                )
            }
            return YouTubePlaylistDetection(YouTubeUrlKind.NONE)
        }

        // Shorts / Live / Embed single-video paths (may occasionally carry ?list=...)
        val singleVideoSegment = when {
            lowerPath.startsWith("/shorts/") -> path.substringAfter("/shorts/").substringBefore('/')
            lowerPath.startsWith("/live/") -> path.substringAfter("/live/").substringBefore('/')
            lowerPath.startsWith("/embed/") -> path.substringAfter("/embed/").substringBefore('/')
            lowerPath.startsWith("/v/") -> path.substringAfter("/v/").substringBefore('/')
            else -> null
        }?.takeIf { isValidId(it) }

        if (singleVideoSegment != null) {
            return if (playlistId != null) {
                YouTubePlaylistDetection(
                    kind = YouTubeUrlKind.VIDEO_IN_PLAYLIST,
                    videoId = singleVideoSegment,
                    playlistId = playlistId,
                    canonicalVideoUrl = "https://www.youtube.com/watch?v=$singleVideoSegment",
                    canonicalPlaylistUrl = canonicalPlaylist,
                    isAutoMix = isAutoMix
                )
            } else {
                YouTubePlaylistDetection(
                    kind = YouTubeUrlKind.SINGLE_VIDEO,
                    videoId = singleVideoSegment,
                    canonicalVideoUrl = trimmed
                )
            }
        }

        return YouTubePlaylistDetection(YouTubeUrlKind.NONE)
    }

    private fun isAutoMixListId(playlistId: String): Boolean {
        val upper = playlistId.uppercase(Locale.ROOT)
        return upper.startsWith("RD")
    }

    private fun isValidId(value: String): Boolean = SAFE_ID_REGEX.matches(value.trim())

    private fun isYouTubeHost(host: String): Boolean =
        host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtu.be" ||
            host.endsWith(".youtu.be") ||
            host == "youtube-nocookie.com" ||
            host.endsWith(".youtube-nocookie.com")

    private data class UrlParts(
        val host: String,
        val path: String,
        val query: String
    )

    private fun parseParts(rawUrl: String): UrlParts? {
        val lower = rawUrl.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null

        val uri = runCatching { URI(rawUrl) }.getOrNull()
        val uriHost = uri?.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)
        if (!uriHost.isNullOrEmpty()) {
            return UrlParts(
                host = uriHost,
                path = uri.rawPath.orEmpty(),
                query = uri.rawQuery.orEmpty()
            )
        }

        val withoutScheme = rawUrl.substringAfter("://")
        val withoutFragment = withoutScheme.substringBefore('#')
        val beforeQuery = withoutFragment.substringBefore('?')
        val query = if ('?' in withoutFragment) withoutFragment.substringAfter('?') else ""
        val authority = beforeQuery.substringBefore('/').substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            authority.substringAfter('[').substringBefore(']')
        } else {
            authority.substringBefore(':')
        }.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty()) return null
        val path = if ('/' in beforeQuery) "/" + beforeQuery.substringAfter('/') else ""
        return UrlParts(host = host, path = path, query = query)
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            val key = decodeComponent(rawKey).lowercase(Locale.ROOT)
            val value = decodeComponent(rawVal).trim()
            if (key.isNotEmpty() && value.isNotEmpty() && key !in map) {
                map[key] = value
            }
        }
        return map
    }

    private fun decodeComponent(raw: String): String =
        runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)
}
