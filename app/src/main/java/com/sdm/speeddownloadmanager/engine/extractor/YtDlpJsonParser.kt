package com.sdm.speeddownloadmanager.engine.extractor

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Immutable representation of a single media stream format returned by `yt-dlp --dump-single-json`.
 */
data class ExtractedFormat(
    val formatId: String,
    val url: String,
    val ext: String,
    val vcodec: String,
    val acodec: String,
    val width: Int?,
    val height: Int?,
    val fps: Double?,
    val tbrKbps: Double?,
    val filesizeBytes: Long?,
    val protocol: String,
    val httpHeaders: Map<String, String> = emptyMap(),
    val isVideoOnly: Boolean = hasCodec(vcodec) && isExplicitNone(acodec),
    val isAudioOnly: Boolean = hasCodec(acodec) && !hasCodec(vcodec),
    val isProgressive: Boolean = hasCodec(vcodec) &&
        !isExplicitNone(acodec) &&
        (hasCodec(acodec) || isProgressiveHttpContainer(ext, protocol))
) {
    val hasVideo: Boolean
        get() = hasCodec(vcodec)

    val hasAudio: Boolean
        get() = hasCodec(acodec)

    val isDirectHttpProtocol: Boolean
        get() {
            val normalized = protocol.trim().lowercase(Locale.ROOT)
            return normalized.isEmpty() || normalized == "http" || normalized == "https"
        }

    companion object {
        private val PROGRESSIVE_CONTAINER_EXTENSIONS = setOf(
            "mp4", "m4v", "webm", "mov", "3gp", "mkv", "flv", "avi"
        )

        internal fun hasCodec(codec: String): Boolean {
            val normalized = codec.trim().lowercase(Locale.ROOT)
            return normalized.isNotEmpty() && normalized != "none" && normalized != "null"
        }

        internal fun isExplicitNone(codec: String): Boolean =
            codec.trim().lowercase(Locale.ROOT) == "none"

        internal fun isProgressiveHttpContainer(ext: String, protocol: String): Boolean {
            val normProtocol = protocol.trim().lowercase(Locale.ROOT)
            if (normProtocol == "http_dash_segments" || normProtocol == "dash") return false
            val normExt = ext.trim().lowercase(Locale.ROOT)
            val isDirectHttp = normProtocol.isEmpty() || normProtocol == "http" || normProtocol == "https"
            return isDirectHttp && (normExt.isEmpty() || normExt in PROGRESSIVE_CONTAINER_EXTENSIONS)
        }
    }
}

/**
 * Immutable representation of a manual creator subtitle track extracted by `yt-dlp`.
 */
data class ExtractedSubtitleTrack(
    val languageCode: String,
    val languageName: String,
    val url: String,
    val ext: String
)

/**
 * Immutable representation of a single extracted video with its available formats and headers.
 */
data class ExtractedVideo(
    val id: String,
    val title: String,
    val uploader: String?,
    val durationSec: Long?,
    val thumbnailUrl: String?,
    val webpageUrl: String,
    val formats: List<ExtractedFormat>,
    val httpHeaders: Map<String, String>,
    val subtitles: List<ExtractedSubtitleTrack> = emptyList()
)

/**
 * Lightweight item returned from `yt-dlp --flat-playlist --dump-single-json`.
 */
data class ExtractedPlaylistItem(
    val id: String,
    val title: String,
    val url: String,
    val uploader: String?,
    val durationSec: Long?,
    val thumbnailUrl: String?,
    val index: Int
)

/**
 * Top-level result parsed from `yt-dlp --dump-single-json`.
 */
sealed interface ExtractedPage {
    data class Single(val video: ExtractedVideo) : ExtractedPage

    data class Playlist(
        val id: String?,
        val title: String,
        val uploader: String?,
        val webpageUrl: String?,
        val totalCount: Int?,
        val items: List<ExtractedPlaylistItem>,
        val nextStartIndex: Int,
        val hasMore: Boolean
    ) : ExtractedPage

    data class PhotoGallery(val gallery: PhotoGalleryResult) : ExtractedPage
}

/**
 * Pure-Kotlin (`org.json`) parser converting `yt-dlp --dump-single-json` output into
 * immutable [ExtractedPage] and [ExtractedVideo] models.
 */
object YtDlpJsonParser {

    fun parsePage(
        jsonText: String,
        requestedStart: Int = 1,
        requestedEnd: Int = 20
    ): ExtractedPage = parsePage(
        root = parseRootObject(jsonText),
        requestedStart = requestedStart,
        requestedEnd = requestedEnd
    )

    fun parsePage(
        root: JSONObject,
        requestedStart: Int = 1,
        requestedEnd: Int = 20
    ): ExtractedPage {
        val type = root.optCleanString("_type")?.lowercase(Locale.ROOT)
        if (type == "photo_gallery") {
            return ExtractedPage.PhotoGallery(parsePhotoGalleryObject(root))
        }
        val entries = root.optJSONArray("entries")

        val isPlaylist = type == "playlist" ||
            type == "multi_video" ||
            (entries != null && root.optJSONArray("formats") == null && root.optCleanString("url") == null)

        if (isPlaylist) {
            return parsePlaylistObject(root, entries, requestedStart, requestedEnd)
        }
        return ExtractedPage.Single(parseVideoObject(root))
    }

    fun parsePhotoGalleryObject(root: JSONObject): PhotoGalleryResult {
        val platform = root.optCleanString("platform")?.lowercase(Locale.ROOT) ?: "photo"
        val id = root.optCleanString("id") ?: "post"
        val title = root.optCleanString("title") ?: "Photos"
        val author = root.optCleanString("author") ?: root.optCleanString("uploader")
        val webpageUrl = root.optCleanString("webpage_url") ?: ""
        val httpHeaders = parseHeaders(root.optJSONObject("http_headers"))

        val items = mutableListOf<ExtractedPhotoItem>()
        val rawItems = root.optJSONArray("items")
        if (rawItems != null) {
            for (i in 0 until rawItems.length()) {
                val obj = rawItems.optJSONObject(i) ?: continue
                val imageUrl = obj.optCleanString("image_url") ?: obj.optCleanString("url") ?: continue
                if (!isHttpUrl(imageUrl)) continue
                val itemId = obj.optCleanString("id") ?: "${id}_slide_${items.size + 1}"
                val thumbUrl = obj.optCleanString("thumbnail_url") ?: imageUrl
                val width = obj.optCleanInt("width")
                val height = obj.optCleanInt("height")
                val isVideo = obj.optBoolean("is_video", false)
                val ext = obj.optCleanString("extension")
                    ?: if (isVideo) "mp4" else PhotoGalleryHtmlParser.inferImageExtension(imageUrl)
                items.add(
                    ExtractedPhotoItem(
                        id = itemId,
                        imageUrl = imageUrl,
                        thumbnailUrl = thumbUrl,
                        width = width,
                        height = height,
                        extension = ext,
                        isVideo = isVideo
                    )
                )
            }
        }
        if (items.isEmpty()) {
            throw IllegalArgumentException("Photo gallery payload contains no downloadable items")
        }

        val audioObj = root.optJSONObject("background_audio")
        val backgroundAudio = audioObj?.optCleanString("url")?.takeIf { isHttpUrl(it) }?.let { audioUrl ->
            val audioHeaders = mergeHttpHeaders(
                httpHeaders,
                parseHeaders(audioObj.optJSONObject("http_headers"))
            )
            ExtractedAudioItem(
                url = audioUrl,
                title = audioObj.optCleanString("title"),
                extension = audioObj.optCleanString("extension")
                    ?: PhotoGalleryHtmlParser.inferAudioExtension(audioUrl),
                httpHeaders = audioHeaders
            )
        }

        val extractionSource = root.optCleanString("extraction_source")
        val hasCarouselHint = root.optBoolean("carousel_hint", false)
        val parsedScopeKey = root.optCleanString("scope_key")

        return PhotoGalleryResult(
            id = id,
            platform = platform,
            title = title,
            author = author,
            webpageUrl = webpageUrl,
            items = items,
            backgroundAudio = backgroundAudio,
            httpHeaders = httpHeaders,
            extractionSource = extractionSource,
            hasCarouselHint = hasCarouselHint,
            parsedScopeKey = parsedScopeKey
        )
    }

    fun parseVideo(jsonText: String): ExtractedVideo =
        parseVideo(parseRootObject(jsonText))

    fun parseVideo(root: JSONObject): ExtractedVideo {
        val entries = root.optJSONArray("entries")
        if (entries != null && root.optJSONArray("formats") == null && root.optCleanString("url") == null) {
            if (entries.length() == 1) {
                val first = entries.optJSONObject(0)
                if (first != null && (first.optJSONArray("formats") != null || first.optCleanString("url") != null)) {
                    return parseVideoObject(first)
                }
            }
            throw IllegalArgumentException("Expected single video JSON but received playlist payload")
        }
        return parseVideoObject(root)
    }

    private fun parsePlaylistObject(
        root: JSONObject,
        entries: JSONArray?,
        requestedStart: Int,
        requestedEnd: Int
    ): ExtractedPage.Playlist {
        val safeStart = requestedStart.coerceAtLeast(1)
        val safeEnd = requestedEnd.coerceAtLeast(safeStart)
        val requestedPageSize = (safeEnd - safeStart + 1).coerceAtLeast(1)

        val playlistTitle = root.optCleanString("title") ?: "Playlist"
        val playlistUploader = root.optCleanString("uploader")
            ?: root.optCleanString("channel")
        val playlistId = root.optCleanString("id")
        val webpageUrl = root.optCleanString("webpage_url")
            ?: root.optCleanString("original_url")
        val totalCount = root.optCleanInt("playlist_count")
            ?: root.optCleanInt("n_entries")

        val items = mutableListOf<ExtractedPlaylistItem>()
        if (entries != null) {
            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i) ?: continue
                val item = parsePlaylistEntry(entry, fallbackIndex = safeStart + items.size) ?: continue
                items.add(item)
            }
        }

        val nextStartIndex = safeStart + items.size
        val hasMore = when {
            items.isEmpty() -> false
            totalCount != null -> (safeStart + items.size - 1) < totalCount
            else -> items.size >= requestedPageSize
        }

        return ExtractedPage.Playlist(
            id = playlistId,
            title = playlistTitle,
            uploader = playlistUploader,
            webpageUrl = webpageUrl,
            totalCount = totalCount,
            items = items,
            nextStartIndex = nextStartIndex,
            hasMore = hasMore
        )
    }

    private fun parsePlaylistEntry(entry: JSONObject, fallbackIndex: Int): ExtractedPlaylistItem? {
        val id = entry.optCleanString("id").orEmpty()
        val resolvedUrl = resolvePlaylistEntryUrl(entry, id) ?: return null
        val title = entry.optCleanString("title") ?: id.ifEmpty { resolvedUrl }
        val uploader = entry.optCleanString("uploader") ?: entry.optCleanString("channel")
        val durationSec = entry.optCleanLong("duration")
        val thumbnailUrl = extractBestThumbnailUrl(entry)
        val index = entry.optCleanInt("playlist_index") ?: fallbackIndex

        return ExtractedPlaylistItem(
            id = id.ifEmpty { resolvedUrl },
            title = title,
            url = resolvedUrl,
            uploader = uploader,
            durationSec = durationSec,
            thumbnailUrl = thumbnailUrl,
            index = index
        )
    }

    private fun resolvePlaylistEntryUrl(entry: JSONObject, id: String): String? {
        val webpageUrl = entry.optCleanString("webpage_url")
        if (webpageUrl != null && isHttpUrl(webpageUrl)) return webpageUrl

        val directUrl = entry.optCleanString("url")
        if (directUrl != null && isHttpUrl(directUrl)) return directUrl

        val ieKey = entry.optCleanString("ie_key")?.lowercase(Locale.ROOT)
        if (id.isNotEmpty() && (ieKey == "youtube" || ieKey == "youtubetab")) {
            return "https://www.youtube.com/watch?v=$id"
        }
        return directUrl
    }

    private fun parseVideoObject(obj: JSONObject): ExtractedVideo {
        val id = obj.optCleanString("id").orEmpty()
        val title = obj.optCleanString("title") ?: id.ifEmpty { "video" }
        val uploader = obj.optCleanString("uploader") ?: obj.optCleanString("channel")
        val durationSec = obj.optCleanLong("duration")
        val thumbnailUrl = extractBestThumbnailUrl(obj)
        val webpageUrl = obj.optCleanString("webpage_url")
            ?: obj.optCleanString("original_url")
            ?: obj.optCleanString("url")
            ?: ""
        val rawRootHeaders = parseHeaders(obj.optJSONObject("http_headers"))
        val rootCookiesField = obj.optCleanString("cookies")
        val rootHeaders = if (rootCookiesField != null) {
            // The explicit `http_headers.Cookie` is already the enriched header from the
            // worker; treat the top-level `cookies` field as a fallback for missing names.
            mergeHttpHeaders(mapOf("Cookie" to rootCookiesField), rawRootHeaders)
        } else {
            rawRootHeaders
        }

        val parsedFormats = mutableListOf<ExtractedFormat>()
        val formatsArray = obj.optJSONArray("formats")
        if (formatsArray != null) {
            for (i in 0 until formatsArray.length()) {
                val fmtObj = formatsArray.optJSONObject(i) ?: continue
                parseFormatObject(fmtObj, rootHeaders)?.let { parsedFormats.add(it) }
            }
        }

        if (parsedFormats.isEmpty()) {
            val topUrl = obj.optCleanString("url")
            if (topUrl != null && isHttpUrl(topUrl)) {
                parseFormatObject(obj, rootHeaders)?.let { parsedFormats.add(it) }
            }
        }

        val effectiveHeaders = if (rootHeaders.isNotEmpty()) {
            rootHeaders
        } else {
            parsedFormats.firstOrNull { it.httpHeaders.isNotEmpty() }?.httpHeaders.orEmpty()
        }

        val parsedSubtitles = parseSubtitles(obj.optJSONObject("subtitles"))

        return ExtractedVideo(
            id = id,
            title = title,
            uploader = uploader,
            durationSec = durationSec,
            thumbnailUrl = thumbnailUrl,
            webpageUrl = webpageUrl,
            formats = parsedFormats,
            httpHeaders = effectiveHeaders,
            subtitles = parsedSubtitles
        )
    }

    /**
     * Parses `yt-dlp`'s manual creator `subtitles` map into a deduplicated, bounded list of
     * [ExtractedSubtitleTrack]s, preferring `srt` -> `vtt` -> `ttml` and accepting only valid
     * public `http://`/`https://` URLs.
     */
    internal fun parseSubtitles(subtitlesObj: JSONObject?): List<ExtractedSubtitleTrack> {
        if (subtitlesObj == null || subtitlesObj.length() == 0) return emptyList()

        val tracksByNormalizedLang = LinkedHashMap<String, Pair<Int, ExtractedSubtitleTrack>>()
        val keys = subtitlesObj.keys()
        while (keys.hasNext()) {
            val rawLangKey = keys.next()?.trim().orEmpty()
            if (rawLangKey.isEmpty() || rawLangKey.equals("live_chat", ignoreCase = true)) continue

            val normalizedLang = normalizeSubtitleLangKey(rawLangKey)
            if (normalizedLang.isEmpty()) continue

            val entries = subtitlesObj.optJSONArray(rawLangKey) ?: continue
            var bestPriority = Int.MAX_VALUE
            var bestTrack: ExtractedSubtitleTrack? = null

            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i) ?: continue
                val url = entry.optCleanString("url") ?: continue
                if (!isHttpUrl(url)) continue

                val ext = resolveSubtitleExt(entry.optCleanString("ext"), url) ?: continue
                val priority = SUBTITLE_EXT_PRIORITY[ext] ?: continue
                if (priority < bestPriority) {
                    val rawName = entry.optCleanString("name")
                    val displayName = resolveSubtitleLanguageName(rawLangKey, rawName)
                    bestPriority = priority
                    bestTrack = ExtractedSubtitleTrack(
                        languageCode = rawLangKey,
                        languageName = displayName,
                        url = url,
                        ext = ext
                    )
                    if (priority == 0) break // srt is highest priority
                }
            }

            if (bestTrack != null) {
                val existing = tracksByNormalizedLang[normalizedLang]
                if (existing == null) {
                    if (tracksByNormalizedLang.size < MAX_SUBTITLE_TRACKS) {
                        tracksByNormalizedLang[normalizedLang] = bestPriority to bestTrack
                    }
                } else if (bestPriority < existing.first) {
                    tracksByNormalizedLang[normalizedLang] = bestPriority to bestTrack
                }
            }
        }

        return tracksByNormalizedLang.values.map { it.second }
    }

    /**
     * Builds a sanitized `<video_name>.<lang>.srt` filename for an extracted subtitle track.
     */
    fun buildSubtitleFileName(videoNameOrTitle: String, languageCode: String): String {
        val trimmedTitle = videoNameOrTitle.trim()
        val withoutKnownExt = stripKnownMediaExtension(trimmedTitle)
        val safeBase = sanitizeFilenameComponent(withoutKnownExt)
            .ifEmpty { "video" }
            .take(80)
            .trimEnd('.', ' ', '-', '_')
            .ifEmpty { "video" }
        val safeLang = languageCode
            .trim()
            .replace('_', '-')
            .replace(Regex("[^a-zA-Z0-9-]"), "")
            .lowercase(Locale.ROOT)
            .take(16)
            .ifEmpty { "sub" }
        return "$safeBase.$safeLang.srt"
    }

    private fun stripKnownMediaExtension(name: String): String {
        val dotIdx = name.lastIndexOf('.')
        if (dotIdx <= 0 || dotIdx >= name.lastIndex) return name
        val ext = name.substring(dotIdx + 1).lowercase(Locale.ROOT)
        return if (ext in STRIPPABLE_MEDIA_EXTENSIONS) {
            name.substring(0, dotIdx)
        } else {
            name
        }
    }

    private fun sanitizeFilenameComponent(raw: String): String {
        val cleaned = raw
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("_+"), "_")
            .trim()
            .trim('.')
        return cleaned
    }

    private fun normalizeSubtitleLangKey(rawLang: String): String =
        rawLang.trim().replace('_', '-').lowercase(Locale.ROOT)

    private fun resolveSubtitleExt(rawExt: String?, url: String): String? {
        val normalizedExt = rawExt?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalizedExt in SUBTITLE_EXT_PRIORITY) return normalizedExt

        val pathPart = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            pathPart.endsWith(".srt") -> "srt"
            pathPart.endsWith(".vtt") || pathPart.endsWith(".webvtt") -> "vtt"
            pathPart.endsWith(".ttml") -> "ttml"
            else -> null
        }
    }

    private fun resolveSubtitleLanguageName(langCode: String, rawName: String?): String {
        if (!rawName.isNullOrBlank()) return rawName.trim()
        val normalizedTag = langCode.trim().replace('_', '-')
        val locale = Locale.forLanguageTag(normalizedTag)
        val display = locale.getDisplayName(Locale.ENGLISH).trim()
        return if (display.isNotEmpty() && !display.equals(normalizedTag, ignoreCase = true)) {
            display
        } else {
            normalizedTag.uppercase(Locale.US)
        }
    }

    private fun parseFormatObject(
        obj: JSONObject,
        fallbackHeaders: Map<String, String>
    ): ExtractedFormat? {
        val url = obj.optCleanString("url") ?: return null
        if (!isHttpUrl(url)) return null

        val ext = obj.optCleanString("ext")?.lowercase(Locale.ROOT).orEmpty()
        val protocol = obj.optCleanString("protocol")?.lowercase(Locale.ROOT).orEmpty()
        if (ext == "mhtml" || protocol == "mhtml") return null

        val rawVcodec = obj.optCleanString("vcodec")
        val rawAcodec = obj.optCleanString("acodec")
        val container = obj.optCleanString("container")?.lowercase(Locale.ROOT).orEmpty()
        // `audio_ext` / `audio_channels` are the only audio evidence TikTok leaves in a
        // cookieless stub payload, where `acodec` is absent entirely.
        val rawAudioExt = obj.optCleanString("audio_ext")?.lowercase(Locale.ROOT).orEmpty()
        val hasAudioChannels = obj.optCleanInt("audio_channels")?.let { it > 0 } == true
        val isDashManifest = protocol == "http_dash_segments" ||
            protocol == "dash" ||
            container.endsWith("_dash")

        val hasV = rawVcodec != null && ExtractedFormat.hasCodec(rawVcodec)
        val hasA = rawAcodec != null && ExtractedFormat.hasCodec(rawAcodec)
        val explicitNoVideo = rawVcodec != null && ExtractedFormat.isExplicitNone(rawVcodec)
        val explicitNoAudio = rawAcodec != null && ExtractedFormat.isExplicitNone(rawAcodec)

        if (!hasV && !hasA) {
            // Skip storyboard / metadata-only entries unless a real media extension is present
            if (ext !in FALLBACK_MEDIA_EXTENSIONS) return null
            if (explicitNoVideo && explicitNoAudio) return null
        }

        val formatId = obj.optCleanString("format_id") ?: "default"
        val width = obj.optCleanInt("width")?.takeIf { it > 0 }
        val height = obj.optCleanInt("height")?.takeIf { it > 0 }
        val fps = obj.optCleanDouble("fps")?.takeIf { it > 0.0 }
        val tbr = obj.optCleanDouble("tbr")?.takeIf { it > 0.0 }
            ?: obj.optCleanDouble("vbr")?.takeIf { it > 0.0 }
            ?: obj.optCleanDouble("abr")?.takeIf { it > 0.0 }
        val filesize = obj.optCleanLong("filesize")?.takeIf { it > 0L }
            ?: obj.optCleanLong("filesize_approx")?.takeIf { it > 0L }
        val ownHeadersRaw = parseHeaders(obj.optJSONObject("http_headers"))
        val ownCookiesField = obj.optCleanString("cookies")
        val ownHeaders = if (ownCookiesField != null) {
            mergeHttpHeaders(mapOf("Cookie" to ownCookiesField), ownHeadersRaw)
        } else {
            ownHeadersRaw
        }
        val mergedHeaders = mergeHttpHeaders(fallbackHeaders, ownHeaders)

        val effectiveVcodec = when {
            rawVcodec != null -> rawVcodec
            !hasA && ext in VIDEO_FALLBACK_EXTENSIONS -> "unknown"
            else -> "none"
        }
        // A missing/empty `acodec` is NOT evidence of "no audio". Many extractors (TikTok's
        // stub responses in particular) simply omit the field for a muxed MP4. Decide from the
        // remaining evidence instead of blindly assuming video-only, which used to push every
        // such format down the adaptive MUX path and surface a `HD • MUX` badge + HTTP 403.
        val audioEvidencePresent = rawAudioExt.isNotEmpty() &&
            rawAudioExt != "none" &&
            rawAudioExt != "null"
        val effectiveAcodec = when {
            rawAcodec != null -> rawAcodec
            ExtractedFormat.hasCodec(effectiveVcodec) &&
                !isDashManifest &&
                (audioEvidencePresent ||
                    hasAudioChannels ||
                    ExtractedFormat.isProgressiveHttpContainer(ext, protocol)) -> "unknown"
            !hasV && ext in AUDIO_FALLBACK_EXTENSIONS -> "unknown"
            else -> "none"
        }
        val isVideoOnly = ExtractedFormat.hasCodec(effectiveVcodec) &&
            ExtractedFormat.isExplicitNone(effectiveAcodec)
        val isAudioOnly = ExtractedFormat.hasCodec(effectiveAcodec) &&
            !ExtractedFormat.hasCodec(effectiveVcodec)
        val isProgressive = ExtractedFormat.hasCodec(effectiveVcodec) &&
            !ExtractedFormat.isExplicitNone(effectiveAcodec) &&
            (ExtractedFormat.hasCodec(effectiveAcodec) ||
                (!isDashManifest && ExtractedFormat.isProgressiveHttpContainer(ext, protocol)))

        return ExtractedFormat(
            formatId = formatId,
            url = url,
            ext = ext,
            vcodec = effectiveVcodec,
            acodec = effectiveAcodec,
            width = width,
            height = height,
            fps = fps,
            tbrKbps = tbr,
            filesizeBytes = filesize,
            protocol = protocol,
            httpHeaders = mergedHeaders,
            isVideoOnly = isVideoOnly,
            isAudioOnly = isAudioOnly,
            isProgressive = isProgressive
        )
    }

    private fun extractBestThumbnailUrl(obj: JSONObject): String? {
        obj.optCleanString("thumbnail")?.takeIf { isHttpUrl(it) }?.let { return it }
        val thumbs = obj.optJSONArray("thumbnails") ?: return null
        var bestUrl: String? = null
        var bestScore = -1
        for (i in 0 until thumbs.length()) {
            val item = thumbs.optJSONObject(i) ?: continue
            val url = item.optCleanString("url")?.takeIf { isHttpUrl(it) } ?: continue
            val w = item.optCleanInt("width") ?: 0
            val h = item.optCleanInt("height") ?: 0
            val pref = item.optCleanInt("preference") ?: 0
            val score = (w * h) + (pref * 1_000_000)
            if (bestUrl == null || score >= bestScore) {
                bestScore = score
                bestUrl = url
            }
        }
        return bestUrl
    }

    private fun parseHeaders(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val result = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.optCleanString(key) ?: continue
            result[key] = if (key.equals("Cookie", ignoreCase = true)) {
                sanitizeCookieHeader(value)
            } else {
                value
            }
        }
        return result
    }

    private fun parseRootObject(jsonText: String): JSONObject {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Empty JSON payload from yt-dlp")
        }
        val startIdx = trimmed.indexOf('{')
        val candidate = if (startIdx > 0) trimmed.substring(startIdx) else trimmed
        return JSONObject(candidate)
    }

    private fun isHttpUrl(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun JSONObject.optCleanString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val raw = opt(key) ?: return null
        if (raw == JSONObject.NULL) return null
        return raw.toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.optCleanInt(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        return when (val raw = opt(key)) {
            is Number -> raw.toInt()
            is String -> raw.trim().toDoubleOrNull()?.toInt()
            else -> null
        }
    }

    private fun JSONObject.optCleanLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        return when (val raw = opt(key)) {
            is Number -> raw.toLong()
            is String -> raw.trim().toDoubleOrNull()?.toLong()
            else -> null
        }
    }

    private fun JSONObject.optCleanDouble(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        return when (val raw = opt(key)) {
            is Number -> raw.toDouble().takeIf { it.isFinite() }
            is String -> raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
            else -> null
        }
    }

    internal fun mergeHttpHeaders(
        base: Map<String, String>,
        override: Map<String, String>
    ): Map<String, String> {
        if (base.isEmpty() && override.isEmpty()) return emptyMap()
        val canonicalKeys = LinkedHashMap<String, String>()
        val valuesByLowerKey = LinkedHashMap<String, String>()

        fun putHeader(rawKey: String, rawValue: String) {
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isEmpty() || value.isEmpty()) return
            val lower = key.lowercase(Locale.ROOT)
            // yt-dlp's top-level `http_headers` carry browser *page navigation* hints
            // (`Accept: text/html`, `Sec-Fetch-Mode: navigate`, ...) that belong to the
            // HTML page request, not to the media stream. TikTok's CDN rejects a media
            // request carrying them with HTTP 403, so they must not leak into the download.
            if (isNavigationOnlyHeader(lower)) return
            if (lower == "cookie") {
                val existing = valuesByLowerKey[lower]
                canonicalKeys.putIfAbsent(lower, "Cookie")
                valuesByLowerKey[lower] = if (existing.isNullOrEmpty()) {
                    sanitizeCookieHeader(value)
                } else {
                    mergeCookieHeaders(existing, value)
                }
            } else {
                canonicalKeys[lower] = key
                valuesByLowerKey[lower] = value
            }
        }

        for ((k, v) in base) putHeader(k, v)
        for ((k, v) in override) putHeader(k, v)

        // A format that reports empty cookies must never *clear* the session headers already
        // captured for the page: dropping the Cookie mid-stream is what makes TikTok's CDN
        // answer HTTP 403. Empty values are skipped above, so only non-empty entries survive.
        val result = LinkedHashMap<String, String>(canonicalKeys.size)
        for ((lower, canonical) in canonicalKeys) {
            val value = valuesByLowerKey[lower].orEmpty()
            if (value.isBlank()) continue
            result[canonical] = value
        }
        return result
    }

    /**
     * Headers that describe an HTML *page navigation* and must never be sent when fetching
     * a media stream. yt-dlp copies these from the webpage response into the info dict's
     * top-level `http_headers`, and TikTok's CDN answers HTTP 403 when they appear on a
     * `/video/tos/...` media request.
     */
    private fun isNavigationOnlyHeader(lowerKey: String): Boolean = when (lowerKey) {
        "accept",
        "accept-language",
        "accept-encoding",
        "sec-fetch-mode",
        "sec-fetch-dest",
        "sec-fetch-site",
        "sec-fetch-user",
        "upgrade-insecure-requests",
        "cache-control" -> true
        else -> false
    }

    /**
     * Removes Set-Cookie attributes that leak into a Cookie header when a raw
     * `Set-Cookie`-formatted string is echoed back as a cookie source, e.g.
     * `ttwid=abc; Domain=.tiktok.com; Path=/; Expires=...`. TikTok's CDN answers HTTP 403
     * for such a malformed `Cookie` header, so they must never reach the download engine.
     */
    internal fun sanitizeCookieHeader(raw: String): String {
        if (raw.isBlank()) return raw
        val pairs = LinkedHashMap<String, String>()
        for (part in raw.split(';')) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val name = trimmed.substring(0, eq).trim()
            val value = trimmed.substring(eq + 1).trim()
            if (name.isEmpty()) continue
            if (name.lowercase(Locale.ROOT) in COOKIE_ATTRIBUTE_NAMES) continue
            pairs.putIfAbsent(name, value)
        }
        return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun mergeCookieHeaders(first: String, second: String): String {
        val pairs = LinkedHashMap<String, String>()
        fun collect(raw: String, overwrite: Boolean) {
            for (part in raw.split(';')) {
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq <= 0) continue
                val name = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (name.isEmpty()) continue
                // Set-Cookie attributes leaked into a Cookie header (e.g.
                // `ttwid=abc; Domain=.tiktok.com; Path=/; Expires=...`) make the header
                // malformed and TikTok's CDN answers 403. Drop them.
                if (name.lowercase(Locale.ROOT) in COOKIE_ATTRIBUTE_NAMES) continue
                if (overwrite || !pairs.containsKey(name)) {
                    pairs[name] = value
                }
            }
        }
        collect(first, overwrite = false)
        collect(second, overwrite = true)
        return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private val COOKIE_ATTRIBUTE_NAMES = setOf(
        "domain",
        "path",
        "expires",
        "max-age",
        "samesite",
        "secure",
        "httponly",
        "priority",
        "partitioned",
        "version",
        "comment"
    )

    private val VIDEO_FALLBACK_EXTENSIONS = setOf("mp4", "m4v", "webm", "mov", "3gp")
    private val AUDIO_FALLBACK_EXTENSIONS = setOf("m4a", "mp3", "opus", "ogg", "aac", "wav")
    private val FALLBACK_MEDIA_EXTENSIONS = VIDEO_FALLBACK_EXTENSIONS + AUDIO_FALLBACK_EXTENSIONS
    private val STRIPPABLE_MEDIA_EXTENSIONS = FALLBACK_MEDIA_EXTENSIONS + setOf("mkv", "flv", "avi", "ts", "srt", "vtt", "ttml")
    private val SUBTITLE_EXT_PRIORITY = mapOf(
        "srt" to 0,
        "vtt" to 1,
        "ttml" to 2
    )
    internal const val MAX_SUBTITLE_TRACKS = 16
}
