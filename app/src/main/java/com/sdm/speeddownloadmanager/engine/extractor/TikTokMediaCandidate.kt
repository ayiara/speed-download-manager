package com.sdm.speeddownloadmanager.engine.extractor

import com.sdm.speeddownloadmanager.browser.DetectedMediaItem
import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.browser.MediaCategory
import java.util.Locale

/**
 * Decides whether a URL captured by Speed Browser's Media Grabber during Smart Re-Auth is a
 * *usable* media candidate for the task that is being refreshed.
 *
 * ## Why this exists
 * Smart Re-Auth opens the task's `sourcePageUrl` in Speed Browser and the grabber happily
 * reports everything it sniffs: thumbnails, poster frames, storyboards, HLS manifests,
 * `mime=video/mp4` cover images, tiny tracking pixels... Swapping the task's signed media URL
 * for any of those leaves the task broken in a new way - the download either fails again or
 * silently saves a JPEG named `.mp4`.
 *
 * The rules mirror what a human would eyeball:
 * - a TikTok media URL must live on a TikTok CDN edge host,
 * - it must look like a real stream (a video extension, or the signed `/video/tos/` route)
 *   rather than a cover / storyboard / thumbnail asset,
 * - and it must not be an image or a manifest (a manifest belongs to a different download type
 *   and cannot be downloaded by the multi-thread HTTP engine).
 */
object TikTokMediaCandidate {

    /** Video container extensions that a signed CDN URL may carry in its path. */
    private const val VIDEO_EXTENSIONS = "mp4|m4v|webm|mov|3gp|mkv"

    private val VIDEO_PATH_REGEX = Regex(
        pattern = """\.(?:$VIDEO_EXTENSIONS)(?:$|[?#])""",
        option = RegexOption.IGNORE_CASE
    )

    /** HLS / DASH manifests: different engine, never a drop-in replacement link. */
    private val MANIFEST_PATH_REGEX = Regex(
        pattern = """\.(?:m3u8|mpd|ism)(?:$|[?#])""",
        option = RegexOption.IGNORE_CASE
    )

    /** Image containers: the grabber reports these constantly (posters, covers, avatars). */
    private val IMAGE_PATH_REGEX = Regex(
        pattern = """\.(?:jpe?g|png|webp|gif|bmp|heic|avif)(?:$|[?#])""",
        option = RegexOption.IGNORE_CASE
    )

    /**
     * TikTok serves thumbnails and storyboards from the same CDN family as the video stream,
     * so the path - not the host - is what tells them apart. These markers only ever appear on
     * image / storyboard / music routes, never on a playable stream.
     */
    private val NON_STREAM_PATH_MARKERS = listOf(
        "/poster",
        "thumbnail",
        "cover",
        "storyboard",
        "sprite",
        "/image/",
        "/avt/",
        "music/"
    )

    /**
     * TikTok CDN hosts that serve playable media for a web session. `v16-webapp-prime` and its
     * siblings are the signed edges that answered HTTP 403 for the initial download.
     */
    private val TIKTOK_CDN_SUFFIXES = listOf(
        "tiktok.com",
        "tiktok.us",
        "tiktokv.com",
        "tiktokcdn.com",
        "tiktokcdn-us.com",
        "tiktokcdn-eu.com",
        "tiktokcdn-in.com",
        "tiktokv.us",
        "tiktokv.eu",
        "ttwstatic.com",
        "byteoversea.com",
        "byteoversea.net",
        "ibytedtos.com",
        "muscdn.com",
        "isnssdk.com",
        "snssdk.com",
        "pstatp.com",
        "ipstatp.com"
    )

    /**
     * `true` when [url] is a media stream the multi-thread HTTP engine can download and swap in
     * for a failed task's current URL.
     */
    fun isUsableVideoStream(url: String): Boolean {
        val trimmed = url.trim()
        val lowerUrl = trimmed.lowercase(Locale.ROOT)
        if (!lowerUrl.startsWith("https://") && !lowerUrl.startsWith("http://")) return false

        val host = hostOf(trimmed) ?: return false
        val pathAndQuery = pathAndQueryOf(trimmed)
        val lowerPath = pathAndQuery.lowercase(Locale.ROOT)

        // An image or a manifest is never a drop-in replacement for a media stream.
        if (IMAGE_PATH_REGEX.containsMatchIn(pathAndQuery)) return false
        if (MANIFEST_PATH_REGEX.containsMatchIn(pathAndQuery)) return false

        if (isTikTokHostName(host)) {
            if (NON_STREAM_PATH_MARKERS.any { lowerPath.contains(it) }) return false
            // On a TikTok CDN host a stream is identified by its container extension or by the
            // signed `/video/tos/` route shape, which is what yt-dlp hands out.
            return VIDEO_PATH_REGEX.containsMatchIn(pathAndQuery) ||
                lowerPath.contains("/video/tos/")
        }

        // Any other host: only accept it when the path unambiguously names a video container.
        return VIDEO_PATH_REGEX.containsMatchIn(pathAndQuery)
    }

    /**
     * `true` when [url] points at a TikTok CDN media host - the same family
     * [com.sdm.speeddownloadmanager.engine.CrossDomainCookieStripInterceptor] keeps `Cookie`
     * for across redirects.
     */
    fun isTikTokHost(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return isTikTokHostName(host)
    }

    /**
     * Picks the best freshly captured direct MP4/video candidate from Speed Browser's
     * [DetectedMediaItem] list during Smart Re-Auth (Link Refresh) mode so the task can
     * auto-apply the refreshed URL + WebView session headers and resume immediately without
     * requiring a second manual Download tap.
     */
    fun findAutoCaptureCandidate(
        sourcePageUrl: String,
        startedAtMs: Long,
        detectedLinks: List<DetectedMediaItem>
    ): DetectedMediaItem? {
        if (detectedLinks.isEmpty()) return null
        val isTikTokSource = isTikTokHost(sourcePageUrl)

        return detectedLinks
            .asSequence()
            .filter { item ->
                item.detectedAt >= startedAtMs &&
                    !item.isHls &&
                    !item.isDash &&
                    !item.isSubtitle &&
                    (item.detectedType == DetectedMediaType.DIRECT_VIDEO || item.category == MediaCategory.VIDEO) &&
                    isUsableVideoStream(item.url) &&
                    (!isTikTokSource || isTikTokHost(item.url))
            }
            .sortedWith(
                compareByDescending<DetectedMediaItem> {
                    it.extension.equals("mp4", ignoreCase = true) ||
                        it.url.contains("/video/tos/", ignoreCase = true)
                }
                    .thenByDescending { it.fileSizeBytes ?: -1L }
                    .thenByDescending { it.detectedAt }
            )
            .firstOrNull()
    }

    private fun isTikTokHostName(host: String): Boolean {
        val normalized = host.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        return TIKTOK_CDN_SUFFIXES.any { suffix ->
            normalized == suffix || normalized.endsWith(".$suffix")
        }
    }

    private fun hostOf(url: String): String? {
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

    private fun pathAndQueryOf(url: String): String {
        val trimmed = url.trim()
        val withoutScheme = trimmed.substringAfter("://", trimmed)
        val idx = withoutScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (idx < 0) return ""
        return withoutScheme.substring(idx).substringBefore('#')
    }
}
