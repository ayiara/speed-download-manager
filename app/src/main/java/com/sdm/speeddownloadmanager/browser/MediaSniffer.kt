package com.sdm.speeddownloadmanager.browser

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.grabber.DisguisedMediaProber
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.engine.dash.DashManifestParser
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.SubtitleConverter
import java.net.URLDecoder
import java.util.Locale

enum class DetectedMediaType {
    HLS,
    DASH,
    DIRECT_VIDEO,
    DIRECT_AUDIO,
    SUBTITLE,
    OTHER
}

enum class MediaCategory(@param:StringRes val labelRes: Int) {
    HLS(R.string.media_category_hls),
    HLS_AUDIO(R.string.media_category_hls_audio),
    DASH(R.string.media_category_dash),
    VIDEO(R.string.media_category_video),
    AUDIO(R.string.media_category_audio),
    SUBTITLE(R.string.media_category_subtitle),
    ARCHIVE(R.string.media_category_archive),
    APK(R.string.media_category_app),
    DOCUMENT(R.string.media_category_document),
    IMAGE(R.string.media_category_image),
    BINARY(R.string.media_category_file)
}

@Immutable
data class DetectedMediaItem(
    val url: String,
    val fileName: String,
    val extension: String,
    val category: MediaCategory,
    val domain: String,
    val cookie: String?,
    val referer: String?,
    val userAgent: String,
    val detectedAt: Long = System.currentTimeMillis(),
    val suggestedTitle: String? = null,
    val resolutionLabel: String? = null,
    val fileSizeBytes: Long? = null,
    val isEstimatedSize: Boolean = false,
    val sizeRangeLabel: String? = null,
    val durationSeconds: Double? = null,
    val isMetadataLoading: Boolean = false,
    val metadataLoaded: Boolean = false,
    val isMasterPlaylist: Boolean = false,
    val hasSeparateAudio: Boolean = false,
    val languageLabel: String? = null,
    val isDrmProtected: Boolean = false,
    val detectedType: DetectedMediaType = inferDetectedType(category, extension),
    val headers: Map<String, String> = DisguisedMediaProber.buildMediaHeadersMap(
        referer = referer,
        origin = null,
        userAgent = userAgent,
        cookie = cookie
    )
) {
    val isHls: Boolean
        get() = detectedType == DetectedMediaType.HLS ||
            category == MediaCategory.HLS ||
            category == MediaCategory.HLS_AUDIO ||
            extension.equals("m3u8", ignoreCase = true)

    val isDash: Boolean
        get() = detectedType == DetectedMediaType.DASH ||
            category == MediaCategory.DASH ||
            extension.equals("mpd", ignoreCase = true)

    val isSubtitle: Boolean
        get() = detectedType == DetectedMediaType.SUBTITLE ||
            category == MediaCategory.SUBTITLE ||
            extension.equals("vtt", ignoreCase = true) ||
            extension.equals("srt", ignoreCase = true)

    val isAudioHls: Boolean
        get() = category == MediaCategory.HLS_AUDIO ||
            (isHls && category == MediaCategory.AUDIO)

    val origin: String?
        get() = headers.entries
            .firstOrNull { it.key.equals("Origin", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }

    val displayTitle: String
        get() = suggestedTitle?.takeIf { it.isNotBlank() } ?: fileName

    val downloadFileName: String
        get() = suggestedTitle?.takeIf { it.isNotBlank() } ?: fileName

    /**
     * Serializes captured request headers (`Referer`, `Origin`, `User-Agent`, `Cookie`, etc.)
     * to Room v9 `customHeadersJson` format so download engines automatically forward them.
     */
    fun toCustomHeadersJson(): String {
        val merged = LinkedHashMap<String, String>()
        for ((k, v) in headers) {
            if (v.isNotBlank()) merged[k] = v
        }
        if (merged.keys.none { it.equals("Referer", ignoreCase = true) } && !referer.isNullOrBlank()) {
            merged["Referer"] = referer.trim()
        }
        if (merged.keys.none { it.equals("User-Agent", ignoreCase = true) } && userAgent.isNotBlank()) {
            merged["User-Agent"] = userAgent.trim()
        }
        if (merged.keys.none { it.equals("Cookie", ignoreCase = true) } && !cookie.isNullOrBlank()) {
            merged["Cookie"] = cookie.trim()
        }
        return CustomHeadersParser.serializeToJson(merged)
    }

    companion object {
        fun inferDetectedType(category: MediaCategory, extension: String): DetectedMediaType = when {
            category == MediaCategory.HLS ||
                category == MediaCategory.HLS_AUDIO ||
                extension.equals("m3u8", ignoreCase = true) -> DetectedMediaType.HLS

            category == MediaCategory.DASH ||
                extension.equals("mpd", ignoreCase = true) -> DetectedMediaType.DASH

            category == MediaCategory.SUBTITLE ||
                extension.equals("vtt", ignoreCase = true) ||
                extension.equals("srt", ignoreCase = true) -> DetectedMediaType.SUBTITLE

            category == MediaCategory.VIDEO -> DetectedMediaType.DIRECT_VIDEO
            category == MediaCategory.AUDIO -> DetectedMediaType.DIRECT_AUDIO
            else -> DetectedMediaType.OTHER
        }
    }
}

object MediaSniffer {

    private val HLS_EXTENSIONS = setOf("m3u8")
    private val DASH_EXTENSIONS = setOf("mpd")
    private val SUBTITLE_EXTENSIONS = setOf("vtt", "srt")
    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "m4v")
    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac")
    private val ARCHIVE_EXTENSIONS = setOf("zip", "rar", "7z")
    private val APK_EXTENSIONS = setOf("apk")
    private val DOCUMENT_EXTENSIONS = setOf("pdf")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
    private val BINARY_EXTENSIONS = setOf("iso", "bin", "dat", "exe")

    val DOWNLOADABLE_EXTENSIONS: Set<String> =
        HLS_EXTENSIONS + DASH_EXTENSIONS + SUBTITLE_EXTENSIONS + VIDEO_EXTENSIONS +
            AUDIO_EXTENSIONS + ARCHIVE_EXTENSIONS + APK_EXTENSIONS +
            DOCUMENT_EXTENSIONS + BINARY_EXTENSIONS

    private val QUERY_DOWNLOADABLE_EXTENSIONS: Set<String> =
        DOWNLOADABLE_EXTENSIONS + IMAGE_EXTENSIONS

    private val IGNORED_STATIC_EXTENSIONS: Set<String> = setOf(
        "js", "mjs", "cjs", "css", "scss", "less",
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "svg", "ico",
        "woff", "woff2", "ttf", "otf", "eot",
        "map", "html", "htm", "xhtml", "php", "asp", "aspx", "jsp",
        "json", "xml", "txt", "webmanifest"
    )

    private val STRICT_WEB_ASSET_EXTENSIONS: Set<String> = setOf(
        "js", "mjs", "cjs", "css", "scss", "less",
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "svg", "ico",
        "woff", "woff2", "ttf", "otf", "eot",
        "map", "html", "htm", "xhtml", "webmanifest"
    )

    /**
     * Lightweight JS snippet evaluated on web pages to discover `<track kind="subtitles|captions" src="...">`
     * elements (including dynamically injected HTML5 video player tracks).
     */
    const val SUBTITLE_TRACK_EXTRACTION_JS: String = """
        (function() {
            try {
                var tracks = document.querySelectorAll('track[src]');
                var seen = {};
                var out = [];
                for (var i = 0; i < tracks.length; i++) {
                    var t = tracks[i];
                    var kind = (t.getAttribute('kind') || '').toLowerCase().trim();
                    if (kind && kind !== 'subtitles' && kind !== 'captions') continue;
                    var src = t.src || t.getAttribute('src') || '';
                    if (!src || (!src.startsWith('http://') && !src.startsWith('https://'))) continue;
                    if (seen[src]) continue;
                    seen[src] = true;
                    out.push({
                        url: src,
                        srclang: (t.srclang || t.getAttribute('srclang') || '').trim(),
                        label: (t.label || t.getAttribute('label') || '').trim(),
                        kind: kind || 'subtitles'
                    });
                }
                return JSON.stringify(out);
            } catch (e) {
                return '[]';
            }
        })();
    """

    private val FILENAME_QUERY_KEYS = listOf(
        "filename",
        "file",
        "name",
        "download",
        "response-content-disposition"
    )

    private val GENERIC_MEDIA_STEMS: Set<String> = setOf(
        "master", "index", "playlist", "manifest", "chunklist", "stream",
        "video", "audio", "media", "videoplayback", "hls", "dash",
        "prog_index", "file", "download", "playback", "clip", "source",
        "main", "default", "out", "output", "watch", "play", "player",
        "hd", "sd", "hq", "lq", "low", "high", "auto", "best",
        "144p", "240p", "360p", "480p", "540p", "720p", "1080p", "1440p", "2160p", "4k"
    )

    private val CODEC_OR_STREAM_TOKEN_REGEX = Regex(
        pattern = "(?:^|[_-])(mp4|h264|h265|hevc|avc1?|aac|opus|vp9|av1|hq|lq|hd|sd|seg|chunk|frag|hls|stream|index|master|playlist|video)(?:$|[_-])",
        option = RegexOption.IGNORE_CASE
    )
    private val HEX_OR_UUID_REGEX = Regex("^[0-9a-fA-F_-]{8,}$")
    private val MOSTLY_DIGITS_PREFIX_REGEX = Regex("^\\d{5,}[_\\-a-zA-Z0-9]*$")
    private val RESOLUTION_ONLY_REGEX = Regex("^(?:\\d{3,4}p|\\d{3,4}x\\d{3,4}|v\\d+|a\\d+|track_?\\d+|stream_?\\d+)$", RegexOption.IGNORE_CASE)
    private val AUDIO_HLS_TOKEN_REGEX = Regex("(?:^|[_.-])audio(?:$|[_.-]|\\d)", RegexOption.IGNORE_CASE)
    private val VIDEO_HLS_TOKEN_REGEX = Regex("(?:^|[_.-])video(?:$|[_.-]|\\d)", RegexOption.IGNORE_CASE)
    private val MASTER_HLS_TOKEN_REGEX = Regex("(?:^|[_.-])(?:master|manifest)(?:$|[_.-]|\\d)", RegexOption.IGNORE_CASE)
    private val AUDIO_HLS_PATH_SEGMENT_REGEX = Regex("^audio(?:$|[_.-]|\\d)", RegexOption.IGNORE_CASE)

    fun inspect(
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String,
        mimeType: String? = null,
        languageLabel: String? = null,
        origin: String? = null
    ): DetectedMediaItem? {
        val trimmedUrl = url.trim()
        if (!trimmedUrl.startsWith("http://", ignoreCase = true) &&
            !trimmedUrl.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }

        // Skip individual stream segments (.ts, .m4s, /seg-, /chunk-, etc.) so the grabber isn't flooded.
        if (mimeType == null && DisguisedMediaProber.isSegmentUrl(trimmedUrl)) {
            return null
        }

        val parsedUri = runCatching { trimmedUrl.toUri() }.getOrNull() ?: return null
        val host = parsedUri.host?.takeIf { it.isNotBlank() } ?: return null

        val cleanCookie = cookie?.trim()?.takeIf { it.isNotEmpty() }
        val cleanReferer = referer?.trim()?.takeIf { it.isNotEmpty() }
        val cleanUserAgent = userAgent.trim()
        val capturedHeaders = DisguisedMediaProber.buildMediaHeadersMap(
            referer = cleanReferer,
            origin = origin,
            userAgent = cleanUserAgent,
            cookie = cleanCookie
        )

        val rawPath = parsedUri.encodedPath
            ?.substringBefore('?')
            ?.substringBefore('#')
            .orEmpty()

        val lastPathSegment = rawPath
            .substringAfterLast('/', "")
            .let { safeUrlDecode(it) }
            .trim()

        val pathExtension = extractExtension(lastPathSegment)
        val normalizedMime = mimeType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.US)

        // Detect MPEG-DASH (.mpd) manifests by URL or MIME type
        if (pathExtension == "mpd" ||
            normalizedMime == "application/dash+xml" ||
            (DashManifestParser.isDashUrl(trimmedUrl) && (pathExtension == null || pathExtension !in STRICT_WEB_ASSET_EXTENSIONS))
        ) {
            val dashDisplayName = inferDashDisplayName(lastPathSegment, rawPath)
            return DetectedMediaItem(
                url = trimmedUrl,
                fileName = DownloadRepository.sanitizeFileName(dashDisplayName),
                extension = "mpd",
                category = MediaCategory.DASH,
                domain = host.lowercase(Locale.US),
                cookie = cleanCookie,
                referer = cleanReferer,
                userAgent = cleanUserAgent,
                detectedType = DetectedMediaType.DASH,
                headers = capturedHeaders
            )
        }

        // Detect Subtitles (.vtt / .srt) by extension or MIME type
        if (pathExtension in SUBTITLE_EXTENSIONS || SubtitleConverter.isSubtitleMimeType(normalizedMime)) {
            val subExt = when {
                pathExtension in SUBTITLE_EXTENSIONS -> pathExtension!!
                normalizedMime == "application/x-subrip" ||
                    normalizedMime == "text/x-subrip" ||
                    normalizedMime == "text/srt" -> "srt"
                else -> "vtt"
            }
            val rawName = when {
                lastPathSegment.isNotBlank() && extractExtension(lastPathSegment) in SUBTITLE_EXTENSIONS -> lastPathSegment
                lastPathSegment.isNotBlank() -> "$lastPathSegment.$subExt"
                else -> "subtitle_${System.currentTimeMillis()}.$subExt"
            }
            val sanitizedName = DownloadRepository.sanitizeFileName(rawName)
            val resolvedLang = languageLabel?.trim()?.takeIf { it.isNotEmpty() }
                ?: SubtitleConverter.extractLanguageBadge(fileName = sanitizedName, url = trimmedUrl)
            return DetectedMediaItem(
                url = trimmedUrl,
                fileName = sanitizedName,
                extension = subExt,
                category = MediaCategory.SUBTITLE,
                domain = host.lowercase(Locale.US),
                cookie = cleanCookie,
                referer = cleanReferer,
                userAgent = cleanUserAgent,
                languageLabel = resolvedLang,
                detectedType = DetectedMediaType.SUBTITLE,
                headers = capturedHeaders
            )
        }

        // Detect HLS (.m3u8) accurately: exact extension (including query strings) or URL containing .m3u8
        val urlWithoutFragment = trimmedUrl.substringBefore('#')
        val containsM3u8 = urlWithoutFragment.contains(".m3u8", ignoreCase = true)
        if (pathExtension == "m3u8" || (containsM3u8 && (pathExtension == null || pathExtension !in STRICT_WEB_ASSET_EXTENSIONS))) {
            val hlsDisplayName = inferHlsDisplayName(lastPathSegment, rawPath)
            val isAudioOnly = isAudioOnlyHlsUrl(trimmedUrl, hlsDisplayName)
            val initialResolution = if (!isAudioOnly) {
                HlsPlaylistParser.extractResolutionHintFromUrl(trimmedUrl)
            } else {
                null
            }
            return DetectedMediaItem(
                url = trimmedUrl,
                fileName = DownloadRepository.sanitizeFileName(hlsDisplayName),
                extension = "m3u8",
                category = if (isAudioOnly) MediaCategory.HLS_AUDIO else MediaCategory.HLS,
                domain = host.lowercase(Locale.US),
                cookie = cleanCookie,
                referer = cleanReferer,
                userAgent = cleanUserAgent,
                resolutionLabel = initialResolution,
                isMasterPlaylist = isLikelyMasterHlsUrl(trimmedUrl, hlsDisplayName),
                detectedType = DetectedMediaType.HLS,
                headers = capturedHeaders
            )
        }

        // Explicitly reject static web assets such as .js, .css, .png, .jpg, .svg, .woff, etc.
        if (pathExtension != null && pathExtension in IGNORED_STATIC_EXTENSIONS) {
            return null
        }

        var matchedExtension: String? = null
        var candidateFileName: String? = null

        if (pathExtension != null && pathExtension in DOWNLOADABLE_EXTENSIONS) {
            matchedExtension = pathExtension
            candidateFileName = lastPathSegment
        } else {
            // Check filename / content-disposition hints inside query params (e.g., signed CDN links)
            val queryMatch = inspectQueryParameters(parsedUri)
            if (queryMatch != null) {
                matchedExtension = queryMatch.second
                candidateFileName = queryMatch.first
            }
        }

        val resolvedExtension = matchedExtension ?: return null
        val sanitizedFileName = DownloadRepository.sanitizeFileName(
            candidateFileName?.takeIf { it.isNotBlank() }
                ?: "media_${System.currentTimeMillis()}.$resolvedExtension"
        )
        val resolvedCategory = categorize(resolvedExtension)

        return DetectedMediaItem(
            url = trimmedUrl,
            fileName = sanitizedFileName,
            extension = resolvedExtension,
            category = resolvedCategory,
            domain = host.lowercase(Locale.US),
            cookie = cleanCookie,
            referer = cleanReferer,
            userAgent = cleanUserAgent,
            detectedType = DetectedMediaItem.inferDetectedType(resolvedCategory, resolvedExtension),
            headers = capturedHeaders
        )
    }

    /**
     * Mendeteksi apakah nama file media bersifat generik/acak/hash (mis. master.m3u8,
     * index.m3u8, playlist.m3u8, videoplayback, atau 193039199_mp4_h264_aac_hq_7.m3u8)
     * sehingga lebih baik dinamai otomatis dari judul halaman web.
     */
    fun isGenericOrRandomMediaName(fileName: String): Boolean {
        val trimmed = fileName.trim()
        if (trimmed.isEmpty()) return true
        val stem = trimmed.substringBeforeLast('.', trimmed).trim()
        if (stem.length <= 3) return true

        val lower = stem.lowercase(Locale.US)
        if (lower in GENERIC_MEDIA_STEMS) return true
        if (lower.startsWith("hls_stream_") || lower.startsWith("media_")) return true
        if (RESOLUTION_ONLY_REGEX.matches(lower)) return true
        if (HEX_OR_UUID_REGEX.matches(stem)) return true
        if (MOSTLY_DIGITS_PREFIX_REGEX.matches(stem)) return true

        // Check filenames packed with technical codec/stream tokens and numbers (e.g. 193039199_mp4_h264_aac_hq_7)
        if (!stem.contains(' ') && CODEC_OR_STREAM_TOKEN_REGEX.findAll(lower).count() >= 2) {
            return true
        }

        // High digit ratio without spaces usually means CDN hash/ID
        if (!stem.contains(' ') && stem.length >= 8) {
            val digitCount = stem.count { it.isDigit() }
            if (digitCount.toFloat() / stem.length.toFloat() >= 0.45f) {
                return true
            }
        }
        return false
    }

    /**
     * Menghasilkan nama file rapi berbasis judul halaman web untuk item media yang
     * memiliki nama file mentah generik atau acak.
     */
    fun buildSmartTitleFromPage(pageTitle: String?, item: DetectedMediaItem): String? {
        if (!isGenericOrRandomMediaName(item.fileName)) return null
        val rawTitle = pageTitle?.trim() ?: return null
        if (rawTitle.isEmpty()) return null
        if (rawTitle.equals("Tab Baru", ignoreCase = true) ||
            rawTitle.equals("Tab baru", ignoreCase = true) ||
            rawTitle.equals("New tab", ignoreCase = true) ||
            rawTitle.equals("about:blank", ignoreCase = true) ||
            rawTitle.startsWith("http://", ignoreCase = true) ||
            rawTitle.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }

        // Strip excessive whitespace & clamp length so filename stays tidy on Android storage
        val normalizedTitle = rawTitle
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
            .trim()
        if (normalizedTitle.length < 2) return null

        val sanitizedBase = DownloadRepository.sanitizeFileName(normalizedTitle)
            .trim('.')
            .trim()
        if (sanitizedBase.length < 2) return null

        val targetExt = if (item.isHls || item.isDash) "mp4" else item.extension.lowercase(Locale.US)
        val alreadyHasExt = sanitizedBase.endsWith(".$targetExt", ignoreCase = true)
        return if (alreadyHasExt) sanitizedBase else "$sanitizedBase.$targetExt"
    }

    /**
     * Mendeteksi secara heuristik apakah playlist HLS (.m3u8) merupakan track audio-only
     * berdasarkan nama file (mis. audio.m3u8, audio_en.m3u8, aac_audio.m3u8), segmen path
     * (mis. /audio/index.m3u8, /audio/en.m3u8), atau parameter query.
     */
    fun isAudioOnlyHlsUrl(url: String, fileName: String? = null): Boolean {
        val cleanWithoutFragment = url.substringBefore('#')
        val cleanPath = cleanWithoutFragment.substringBefore('?')
        val decodedPath = safeUrlDecode(cleanPath)
        val segments = decodedPath
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val candidateName = fileName?.takeIf { it.isNotBlank() }
            ?: segments.lastOrNull().orEmpty()
        val stem = candidateName.substringBeforeLast('.', candidateName).trim()
        val lowerStem = stem.lowercase(Locale.US)

        if (lowerStem.isNotEmpty()) {
            if (MASTER_HLS_TOKEN_REGEX.containsMatchIn(lowerStem)) return false
            if (VIDEO_HLS_TOKEN_REGEX.containsMatchIn(lowerStem)) return false
            if (lowerStem == "audio" || AUDIO_HLS_TOKEN_REGEX.containsMatchIn(lowerStem)) {
                return true
            }
        }

        // Check parent path directories (e.g. /hls/movie/audio/en.m3u8 or /audio_aac/index.m3u8)
        if (segments.size >= 2) {
            val parentSegments = segments.dropLast(1)
            val audioDirIndex = parentSegments.indexOfLast { seg ->
                val lowerSeg = seg.lowercase(Locale.US)
                !VIDEO_HLS_TOKEN_REGEX.containsMatchIn(lowerSeg) &&
                    AUDIO_HLS_PATH_SEGMENT_REGEX.containsMatchIn(lowerSeg)
            }
            if (audioDirIndex >= 0) {
                val trailingSegments = segments.drop(audioDirIndex + 1).map { it.lowercase(Locale.US) }
                val hasVideoOrMasterAfter = trailingSegments.any { seg ->
                    VIDEO_HLS_TOKEN_REGEX.containsMatchIn(seg) || MASTER_HLS_TOKEN_REGEX.containsMatchIn(seg)
                }
                if (!hasVideoOrMasterAfter) {
                    return true
                }
            }
        }

        val parsedUri = runCatching { url.toUri() }.getOrNull()
        if (parsedUri != null) {
            val typeParam = runCatching { parsedUri.getQueryParameter("type") }.getOrNull()
                ?: runCatching { parsedUri.getQueryParameter("track") }.getOrNull()
                ?: runCatching { parsedUri.getQueryParameter("media") }.getOrNull()
            if (typeParam?.equals("audio", ignoreCase = true) == true) {
                return true
            }
        }
        return false
    }

    /**
     * Heuristik ringan untuk mengenali playlist HLS yang kemungkinan besar adalah master playlist
     * (mis. master.m3u8, manifest.m3u8) sebelum probing selesai.
     */
    fun isLikelyMasterHlsUrl(url: String, fileName: String? = null): Boolean {
        if (isAudioOnlyHlsUrl(url, fileName)) return false
        val cleanPath = safeUrlDecode(url.substringBefore('#').substringBefore('?'))
        val candidateName = fileName?.takeIf { it.isNotBlank() }
            ?: cleanPath.substringAfterLast('/', "")
        val stem = candidateName.substringBeforeLast('.', candidateName).trim().lowercase(Locale.US)
        return stem.isNotEmpty() && MASTER_HLS_TOKEN_REGEX.containsMatchIn(stem)
    }

    /**
     * Mengurutkan daftar media terdeteksi sehingga master.m3u8 (terutama yang sudah memiliki
     * track audio terpisah atau lengkap video+audio) selalu tampil di paling atas, diikuti
     * video.m3u8 / media lain, dan audio-only HLS di bawahnya.
     */
    fun sortDetectedMediaItems(items: List<DetectedMediaItem>): List<DetectedMediaItem> {
        if (items.size <= 1) return items
        return items.sortedByDescending { item ->
            when {
                item.isMasterPlaylist && item.hasSeparateAudio -> 5
                item.isMasterPlaylist -> 4
                item.category == MediaCategory.DASH -> 4
                item.category == MediaCategory.HLS && isLikelyMasterHlsUrl(item.url, item.fileName) -> 4
                item.category == MediaCategory.SUBTITLE -> 1
                item.isAudioHls -> 1
                else -> 2
            }
        }
    }

    private fun inferDashDisplayName(lastPathSegment: String, rawPath: String): String {
        if (lastPathSegment.endsWith(".mpd", ignoreCase = true)) {
            return lastPathSegment
        }
        val mpdSegment = rawPath
            .split('/')
            .map { safeUrlDecode(it).trim() }
            .lastOrNull { it.contains(".mpd", ignoreCase = true) }
        if (!mpdSegment.isNullOrBlank()) {
            return mpdSegment
        }
        return if (lastPathSegment.isNotBlank()) {
            "$lastPathSegment.mpd"
        } else {
            "dash_stream_${System.currentTimeMillis()}.mpd"
        }
    }

    private fun inferHlsDisplayName(lastPathSegment: String, rawPath: String): String {
        if (lastPathSegment.endsWith(".m3u8", ignoreCase = true)) {
            return lastPathSegment
        }
        val m3u8Segment = rawPath
            .split('/')
            .map { safeUrlDecode(it).trim() }
            .lastOrNull { it.contains(".m3u8", ignoreCase = true) }
        if (!m3u8Segment.isNullOrBlank()) {
            return m3u8Segment
        }
        return if (lastPathSegment.isNotBlank()) {
            "$lastPathSegment.m3u8"
        } else {
            "hls_stream_${System.currentTimeMillis()}.m3u8"
        }
    }

    private fun inspectQueryParameters(uri: Uri): Pair<String, String>? {
        val queryNames = runCatching { uri.queryParameterNames }.getOrNull() ?: return null
        for (key in queryNames) {
            val lowerKey = key.lowercase(Locale.US)
            if (lowerKey !in FILENAME_QUERY_KEYS) continue
            val rawValue = runCatching { uri.getQueryParameter(key) }.getOrNull()?.trim() ?: continue
            val candidate = if (lowerKey == "response-content-disposition") {
                extractFileNameFromDisposition(rawValue) ?: continue
            } else {
                rawValue.substringAfterLast('/')
            }
            val ext = extractExtension(candidate)
            if (ext != null && ext in QUERY_DOWNLOADABLE_EXTENSIONS) {
                return candidate to ext
            }
        }
        return null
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

    private fun extractExtension(name: String): String? {
        if (name.isBlank()) return null
        val clean = name.substringBefore('?').substringBefore('#').trim().trimEnd('.')
        val dotIndex = clean.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex >= clean.lastIndex) return null
        val ext = clean.substring(dotIndex + 1).lowercase(Locale.US)
        if (ext.length > 8 || !ext.all { it.isLetterOrDigit() }) return null
        return ext
    }

    private fun categorize(extension: String): MediaCategory = when (extension) {
        in HLS_EXTENSIONS -> MediaCategory.HLS
        in DASH_EXTENSIONS -> MediaCategory.DASH
        in SUBTITLE_EXTENSIONS -> MediaCategory.SUBTITLE
        in VIDEO_EXTENSIONS -> MediaCategory.VIDEO
        in AUDIO_EXTENSIONS -> MediaCategory.AUDIO
        in ARCHIVE_EXTENSIONS -> MediaCategory.ARCHIVE
        in APK_EXTENSIONS -> MediaCategory.APK
        in DOCUMENT_EXTENSIONS -> MediaCategory.DOCUMENT
        in IMAGE_EXTENSIONS -> MediaCategory.IMAGE
        else -> MediaCategory.BINARY
    }

    private fun safeUrlDecode(raw: String): String {
        return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }
}
