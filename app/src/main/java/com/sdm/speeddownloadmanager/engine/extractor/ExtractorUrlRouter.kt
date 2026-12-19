package com.sdm.speeddownloadmanager.engine.extractor

import java.net.URI
import java.util.Locale

/**
 * Routing destination for a URL pasted by the user or shared into SDM.
 */
enum class UrlRoute {
    /** Supported video/social platform handled by the embedded `yt-dlp` extractor. */
    EXTRACTOR_PLATFORM,

    /** Direct downloadable file or streaming manifest handled by SDM's core engines. */
    DIRECT_MEDIA_OR_FILE,

    /** General webpage or iframe streaming site handled by Speed Browser's Media Grabber. */
    BROWSER_GRABBER_PAGE
}

/**
 * Pure-Kotlin URL classifier distinguishing supported video/social platforms from direct
 * downloadable files and general iframe/streaming webpages (e.g., `oppadrama.io`, `abyssplayer`).
 */
object ExtractorUrlRouter {

    private val SUPPORTED_PLATFORM_DOMAINS = setOf(
        "youtube.com",
        "youtu.be",
        "youtube-nocookie.com",
        "tiktok.com",
        "instagram.com",
        "instagr.am",
        "x.com",
        "twitter.com",
        "fxtwitter.com",
        "vxtwitter.com",
        "facebook.com",
        "fb.watch",
        "fb.com",
        "vimeo.com",
        "dailymotion.com",
        "dai.ly",
        "reddit.com",
        "redd.it",
        "bilibili.com",
        "b23.tv",
        "twitch.tv",
        "soundcloud.com"
    )

    private val DIRECT_FILE_EXTENSIONS = setOf(
        // Video & streaming manifests
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "flv", "ts", "m4s", "3gp", "m3u8", "mpd",
        // Audio
        "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav",
        // Archives & packages
        "zip", "rar", "7z", "tar", "gz", "tgz", "xz", "bz2",
        "apk", "xapk", "apkm", "obb", "iso", "dmg", "exe", "msi", "deb", "rpm",
        // Documents & binary payloads
        "pdf", "epub", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "bin", "torrent"
    )

    fun classifyUrl(url: String): UrlRoute {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return UrlRoute.BROWSER_GRABBER_PAGE

        val parsed = parseHttpUri(trimmed) ?: return UrlRoute.BROWSER_GRABBER_PAGE
        val host = parsed.host
        val path = parsed.path

        if (hasDirectFileExtension(path)) {
            return UrlRoute.DIRECT_MEDIA_OR_FILE
        }

        // TikTok photo/slideshow posts (`/photo/`, `/slide/`) carry an image carousel, not a
        // video stream: yt-dlp only ever answers `Unsupported URL` for them. Keep them out of
        // the extractor pipeline entirely and hand them to Speed Browser's Media Grabber.
        if (isTikTokPhotoModePath(host, path)) {
            return UrlRoute.BROWSER_GRABBER_PAGE
        }

        if (isSupportedPlatformHost(host)) {
            return UrlRoute.EXTRACTOR_PLATFORM
        }

        return UrlRoute.BROWSER_GRABBER_PAGE
    }

    private data class ParsedHttpUrl(
        val host: String,
        val path: String
    )

    private fun parseHttpUri(rawUrl: String): ParsedHttpUrl? {
        val normalized = rawUrl.trim()
        val lower = normalized.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return null
        }

        val uri = runCatching { URI(normalized) }.getOrNull()
        val hostFromUri = uri?.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)
        if (!hostFromUri.isNullOrEmpty()) {
            return ParsedHttpUrl(
                host = hostFromUri,
                path = uri.rawPath.orEmpty()
            )
        }

        // Fallback manual parse for URLs containing unescaped query characters
        val withoutScheme = normalized.substringAfter("://")
        val authorityAndPath = withoutScheme.substringBefore('#').substringBefore('?')
        val authority = authorityAndPath.substringBefore('/').substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            authority.substringAfter('[').substringBefore(']')
        } else {
            authority.substringBefore(':')
        }.trim().trimEnd('.').lowercase(Locale.ROOT)

        if (host.isEmpty()) return null
        val path = if ('/' in authorityAndPath) {
            "/" + authorityAndPath.substringAfter('/')
        } else {
            ""
        }
        return ParsedHttpUrl(host = host, path = path)
    }

    private fun hasDirectFileExtension(path: String): Boolean {
        if (path.isEmpty() || path.endsWith('/')) return false
        val lastSegment = path.substringAfterLast('/')
        if (lastSegment.isEmpty() || !lastSegment.contains('.')) return false
        val ext = lastSegment.substringAfterLast('.').lowercase(Locale.ROOT)
        return ext in DIRECT_FILE_EXTENSIONS
    }

    private fun isSupportedPlatformHost(host: String): Boolean {
        if (host.isEmpty()) return false
        for (domain in SUPPORTED_PLATFORM_DOMAINS) {
            if (host == domain || host.endsWith(".$domain")) {
                return true
            }
        }
        return false
    }

    /**
     * `true` when [host] is a TikTok host and [path] contains a photo/slideshow marker.
     */
    private fun isTikTokPhotoModePath(host: String, path: String): Boolean {
        if (!isTikTokHost(host)) return false
        return path
            .split('/')
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .any { it == "photo" || it == "slide" || it == "slides" }
    }

    private fun isTikTokHost(host: String): Boolean {
        if (host.isEmpty()) return false
        return TIKTOK_HOSTS.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    private val TIKTOK_HOSTS = listOf(
        "tiktok.com",
        "tiktokv.com",
        "tiktok.us"
    )

    /**
     * `true` when [url] is a TikTok photo/slideshow post.
     *
     * Scoped strictly to TikTok: the host list only contains TikTok domains and the path check
     * only looks for the `/photo/` and `/slide/` markers, so video URLs (`/@user/video/<id>`) and
     * every other host keep their existing routing untouched.
     */
    internal fun isTikTokPhotoModeUrl(url: String): Boolean {
        val parsed = parseHttpUri(url) ?: return false
        return isTikTokPhotoModePath(parsed.host, parsed.path)
    }

    internal const val TIKTOK_PHOTO_ROUTE_HINT =
        "This is a TikTok photo post. Open in Speed Browser to view or save images."
}
