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
    val isVideoOnly: Boolean = hasCodec(vcodec) && !hasCodec(acodec),
    val isAudioOnly: Boolean = hasCodec(acodec) && !hasCodec(vcodec),
    val isProgressive: Boolean = hasCodec(vcodec) && hasCodec(acodec)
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
        internal fun hasCodec(codec: String): Boolean {
            val normalized = codec.trim().lowercase(Locale.ROOT)
            return normalized.isNotEmpty() && normalized != "none" && normalized != "null"
        }
    }
}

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
    val httpHeaders: Map<String, String>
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
        val entries = root.optJSONArray("entries")

        val isPlaylist = type == "playlist" ||
            type == "multi_video" ||
            (entries != null && root.optJSONArray("formats") == null && root.optCleanString("url") == null)

        if (isPlaylist) {
            return parsePlaylistObject(root, entries, requestedStart, requestedEnd)
        }
        return ExtractedPage.Single(parseVideoObject(root))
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
        val rootHeaders = parseHeaders(obj.optJSONObject("http_headers"))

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

        return ExtractedVideo(
            id = id,
            title = title,
            uploader = uploader,
            durationSec = durationSec,
            thumbnailUrl = thumbnailUrl,
            webpageUrl = webpageUrl,
            formats = parsedFormats,
            httpHeaders = effectiveHeaders
        )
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

        val vcodec = obj.optCleanString("vcodec") ?: "none"
        val acodec = obj.optCleanString("acodec") ?: "none"

        val hasV = ExtractedFormat.hasCodec(vcodec)
        val hasA = ExtractedFormat.hasCodec(acodec)
        if (!hasV && !hasA) {
            // Skip storyboard / metadata-only entries unless a real media extension is present
            if (ext !in FALLBACK_MEDIA_EXTENSIONS) return null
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
        val ownHeaders = parseHeaders(obj.optJSONObject("http_headers"))
        val mergedHeaders = if (ownHeaders.isNotEmpty()) {
            fallbackHeaders + ownHeaders
        } else {
            fallbackHeaders
        }

        val effectiveVcodec = if (!hasV && !hasA && ext in VIDEO_FALLBACK_EXTENSIONS) "unknown" else vcodec
        val effectiveAcodec = if (!hasV && !hasA && ext in AUDIO_FALLBACK_EXTENSIONS) "unknown" else acodec
        val isVideoOnly = ExtractedFormat.hasCodec(effectiveVcodec) && !ExtractedFormat.hasCodec(effectiveAcodec)
        val isAudioOnly = ExtractedFormat.hasCodec(effectiveAcodec) && !ExtractedFormat.hasCodec(effectiveVcodec)
        val isProgressive = ExtractedFormat.hasCodec(effectiveVcodec) && ExtractedFormat.hasCodec(effectiveAcodec)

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
            result[key] = value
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

    private val VIDEO_FALLBACK_EXTENSIONS = setOf("mp4", "m4v", "webm", "mov", "3gp")
    private val AUDIO_FALLBACK_EXTENSIONS = setOf("m4a", "mp3", "opus", "ogg", "aac", "wav")
    private val FALLBACK_MEDIA_EXTENSIONS = VIDEO_FALLBACK_EXTENSIONS + AUDIO_FALLBACK_EXTENSIONS
}
