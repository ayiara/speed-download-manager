package com.sdm.speeddownloadmanager.engine.extractor

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Locale

/**
 * Structured options passed to the persistent `ytdlp_worker.py` process for a single extraction.
 */
data class YtDlpExtractOptions(
    val url: String,
    val noPlaylist: Boolean,
    val flatPlaylist: Boolean,
    val playlistStart: Int? = null,
    val playlistEnd: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val forceIpv4: Boolean = true,
    val socketTimeoutSec: Int = DEFAULT_SOCKET_TIMEOUT_SEC,
    val skipTranslatedSubs: Boolean = YtDlpWorkerProtocol.isYouTubeUrl(url),
    val writeSubtitles: Boolean = false,
    val allSubtitles: Boolean = false,
    /**
     * Optional Netscape-format cookie file (`--cookies`) used to seed lookups for sites that
     * serve stub formats to cookieless clients (notably TikTok).
     */
    val cookieFile: File? = null
) {
    companion object {
        const val DEFAULT_SOCKET_TIMEOUT_SEC = 10
    }
}

/**
 * Debug timing breakdown captured for each worker request.
 */
data class YtDlpWorkerTiming(
    val workerWarm: Boolean,
    val pythonReadyMs: Long,
    val extractMs: Long,
    val totalMs: Long
)

/**
 * Result returned from a worker `ping` request.
 */
data class YtDlpWorkerPingResult(
    val pid: Int,
    val ytdlpLoaded: Boolean,
    val ytdlpVersion: String?,
    val timing: YtDlpWorkerTiming
)

/**
 * Result returned from a worker `extract` request.
 */
data class YtDlpWorkerExtractResult(
    val infoJson: JSONObject,
    val pid: Int,
    val timing: YtDlpWorkerTiming
)

internal data class YtDlpWorkerReadyMessage(
    val pid: Int,
    val ytdlpLoaded: Boolean,
    val ytdlpVersion: String?,
    val importMs: Long,
    val importError: String?
)

internal data class YtDlpWorkerResponse(
    val id: String,
    val ok: Boolean,
    val pid: Int,
    val extractMs: Long,
    val data: JSONObject?,
    val version: String?,
    val ytdlpLoaded: Boolean,
    val ytdlpVersion: String?,
    val error: String?,
    val errorType: String?,
    val stderr: String?
)

/**
 * Pure JSON-lines request/response framing and YouTube lookup heuristics for `ytdlp_worker.py`.
 */
object YtDlpWorkerProtocol {

    const val ACTION_PING = "ping"
    const val ACTION_VERSION = "version"
    const val ACTION_EXTRACT = "extract"
    const val ACTION_SHUTDOWN = "shutdown"

    fun buildPingRequest(id: String): String =
        JSONObject().apply {
            put("id", id)
            put("action", ACTION_PING)
        }.toString()

    fun buildVersionRequest(id: String): String =
        JSONObject().apply {
            put("id", id)
            put("action", ACTION_VERSION)
        }.toString()

    fun buildShutdownRequest(id: String): String =
        JSONObject().apply {
            put("id", id)
            put("action", ACTION_SHUTDOWN)
        }.toString()

    fun buildExtractRequest(
        id: String,
        options: YtDlpExtractOptions,
        cacheDir: File,
        quickJsExecutable: File
    ): String {
        val payload = JSONObject().apply {
            put("id", id)
            put("action", ACTION_EXTRACT)
            put("url", options.url.trim())
            put("no_playlist", options.noPlaylist)
            put("flat_playlist", options.flatPlaylist)
            if (!options.noPlaylist && options.flatPlaylist && options.playlistStart != null) {
                val safeStart = options.playlistStart.coerceAtLeast(1)
                put("playlist_start", safeStart)
                if (options.playlistEnd != null) {
                    put("playlist_end", options.playlistEnd.coerceAtLeast(safeStart))
                }
            }
            put("force_ipv4", options.forceIpv4)
            put("socket_timeout", options.socketTimeoutSec.coerceAtLeast(1))
            put("cache_dir", cacheDir.absolutePath)
            put("quickjs_path", quickJsExecutable.absolutePath)
            put("write_subtitles", options.writeSubtitles)
            put("all_subtitles", options.allSubtitles)

            options.cookieFile?.let { cookieFile ->
                if (cookieFile.isFile && cookieFile.length() > 0L) {
                    put("cookie_file", cookieFile.absolutePath)
                }
            }

            if (options.headers.isNotEmpty()) {
                val headersObj = JSONObject()
                for ((rawKey, rawValue) in options.headers) {
                    val key = sanitizeSingleLine(rawKey)
                    val value = sanitizeSingleLine(rawValue)
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        headersObj.put(key, value)
                    }
                }
                if (headersObj.length() > 0) {
                    put("headers", headersObj)
                }
            }

            if (options.skipTranslatedSubs) {
                val skipArray = JSONArray().apply { put("translated_subs") }
                val youtubeArgs = JSONObject().apply { put("skip", skipArray) }
                val extractorArgs = JSONObject().apply { put("youtube", youtubeArgs) }
                put("extractor_args", extractorArgs)
            }
        }
        return payload.toString()
    }

    internal fun parseReadyLine(line: String): YtDlpWorkerReadyMessage {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            throw IOException("Empty ready handshake line from yt-dlp worker")
        }
        val obj = runCatching { JSONObject(trimmed) }.getOrElse { err ->
            throw IOException("Malformed ready handshake from yt-dlp worker: ${trimmed.take(200)}", err)
        }
        val type = obj.optString("type", "")
        if (type != "ready") {
            throw IOException("Unexpected worker handshake type '$type': ${trimmed.take(200)}")
        }
        return YtDlpWorkerReadyMessage(
            pid = obj.optInt("pid", -1),
            ytdlpLoaded = obj.optBoolean("ytdlp_loaded", false),
            ytdlpVersion = obj.optNullableString("ytdlp_version"),
            importMs = obj.optLong("import_ms", 0L).coerceAtLeast(0L),
            importError = obj.optNullableString("import_error")
        )
    }

    internal fun parseResponseLine(line: String): YtDlpWorkerResponse {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            throw IOException("Empty response line from yt-dlp worker")
        }
        val obj = runCatching { JSONObject(trimmed) }.getOrElse { err ->
            throw IOException("Malformed JSON response from yt-dlp worker: ${trimmed.take(200)}", err)
        }
        return YtDlpWorkerResponse(
            id = obj.optString("id", ""),
            ok = obj.optBoolean("ok", false),
            pid = obj.optInt("pid", -1),
            extractMs = obj.optLong("extract_ms", 0L).coerceAtLeast(0L),
            data = obj.optJSONObject("data"),
            version = obj.optNullableString("version"),
            ytdlpLoaded = obj.optBoolean("ytdlp_loaded", false),
            ytdlpVersion = obj.optNullableString("ytdlp_version"),
            error = obj.optNullableString("error"),
            errorType = obj.optNullableString("error_type"),
            stderr = obj.optNullableString("stderr")
        )
    }

    /**
     * Returns `true` for YouTube domains (`youtube.com`, `m.youtube.com`, `music.youtube.com`,
     * `youtu.be`, `youtube-nocookie.com`).
     */
    fun isYouTubeUrl(url: String): Boolean {
        val parsed = parseNormalizedUri(url) ?: return false
        return isYouTubeHost(parsed.host)
    }

    /**
     * Returns `true` when [url] targets a single YouTube video (`/watch?v=...`, `youtu.be/<id>`,
     * `/shorts/<id>`, `/live/<id>`, `/embed/<id>`) so `noplaylist = true` avoids wasting seconds
     * expanding auto-mix playlists (`&list=RD...`), while explicit `/playlist?list=...` URLs still
     * run in playlist mode (`noplaylist = false`).
     */
    fun shouldUseNoPlaylistForLookup(url: String): Boolean {
        val parsed = parseNormalizedUri(url) ?: return false
        val host = parsed.host
        val path = parsed.path.lowercase(Locale.ROOT)

        if (host == "youtu.be" || host.endsWith(".youtu.be")) {
            val videoSegment = path.trim('/').substringBefore('/')
            return videoSegment.isNotEmpty()
        }

        val isMainYouTube = host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" ||
            host.endsWith(".youtube-nocookie.com")
        if (!isMainYouTube) return false

        // Explicit playlist page must remain in playlist mode
        if (path == "/playlist" || path.startsWith("/playlist/")) {
            return false
        }

        if (path == "/watch" || path.startsWith("/watch/")) {
            return hasNonEmptyQueryParam(parsed.query, "v")
        }

        return path.startsWith("/shorts/") ||
            path.startsWith("/live/") ||
            path.startsWith("/embed/") ||
            path.startsWith("/v/")
    }

    private data class ParsedUriParts(
        val host: String,
        val path: String,
        val query: String
    )

    private fun parseNormalizedUri(rawUrl: String): ParsedUriParts? {
        val trimmed = rawUrl.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return null
        }

        val uri = runCatching { URI(trimmed) }.getOrNull()
        val uriHost = uri?.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)
        if (!uriHost.isNullOrEmpty()) {
            return ParsedUriParts(
                host = uriHost,
                path = uri.rawPath.orEmpty(),
                query = uri.rawQuery.orEmpty()
            )
        }

        // Manual fallback for URLs with unescaped query characters
        val withoutScheme = trimmed.substringAfter("://")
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
        return ParsedUriParts(host = host, path = path, query = query)
    }

    private fun isYouTubeHost(host: String): Boolean =
        host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtu.be" ||
            host.endsWith(".youtu.be") ||
            host == "youtube-nocookie.com" ||
            host.endsWith(".youtube-nocookie.com")

    private fun hasNonEmptyQueryParam(query: String, key: String): Boolean {
        if (query.isEmpty()) return false
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val paramKey = if (eq >= 0) pair.substring(0, eq) else pair
            if (paramKey.equals(key, ignoreCase = true)) {
                val paramVal = if (eq >= 0) pair.substring(eq + 1).trim() else ""
                if (paramVal.isNotEmpty()) return true
            }
        }
        return false
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun sanitizeSingleLine(value: String): String =
        value.replace("\r", "").replace("\n", "").trim()
}
