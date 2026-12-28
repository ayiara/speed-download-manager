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

/**
 * Structured options passed to the persistent `ytdlp_worker.py` process for a warm
 * stream-download fallback (e.g. TikTok CDN 401/403 bypass using Python's TLS + live cookiejar).
 */
data class YtDlpDownloadOptions(
    val url: String,
    val outputFile: File,
    val formatId: String? = null,
    val audioOutputFile: File? = null,
    val audioFormatId: String? = null,
    val audioOnly: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val forceIpv4: Boolean = true,
    val socketTimeoutSec: Int = DEFAULT_STREAM_SOCKET_TIMEOUT_SEC,
    val cookieFile: File? = null
) {
    companion object {
        const val DEFAULT_STREAM_SOCKET_TIMEOUT_SEC = 20
    }
}

/**
 * Live progress event emitted by `ytdlp_worker.py` while streaming a media file to disk.
 */
data class YtDlpStreamProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long
)

/**
 * Result returned from a worker `download` request.
 */
data class YtDlpWorkerDownloadResult(
    val filePath: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val mimeType: String?,
    val formatId: String?,
    val pid: Int,
    val timing: YtDlpWorkerTiming,
    val audioFilePath: String? = null,
    val audioBytes: Long = 0L,
    val hasTtChainToken: Boolean? = null,
    val targetMode: String? = null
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
    val stderr: String?,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val filePath: String? = null,
    val mimeType: String? = null,
    val formatId: String? = null,
    val audioFilePath: String? = null,
    val audioBytes: Long = 0L,
    val httpStatus: Int? = null,
    val failedHost: String? = null,
    val hasTtChainToken: Boolean? = null,
    val targetMode: String? = null,
    val fallbackPlatform: String? = null,
    val resolvedUrl: String? = null,
    val loginWallHint: Boolean = false
)

internal sealed interface YtDlpWorkerFrame {
    val id: String

    data class Progress(
        override val id: String,
        val progress: YtDlpStreamProgress
    ) : YtDlpWorkerFrame

    data class Response(
        val response: YtDlpWorkerResponse
    ) : YtDlpWorkerFrame {
        override val id: String get() = response.id
    }
}

/**
 * Pure JSON-lines request/response framing and YouTube lookup heuristics for `ytdlp_worker.py`.
 */
object YtDlpWorkerProtocol {

    const val ACTION_PING = "ping"
    const val ACTION_VERSION = "version"
    const val ACTION_EXTRACT = "extract"
    const val ACTION_DOWNLOAD = "download"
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

    fun buildDownloadRequest(
        id: String,
        options: YtDlpDownloadOptions,
        cacheDir: File,
        quickJsExecutable: File
    ): String {
        val payload = JSONObject().apply {
            put("id", id)
            put("action", ACTION_DOWNLOAD)
            put("url", options.url.trim())
            put("output_path", options.outputFile.absolutePath)
            options.formatId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("format_id", it) }
            options.audioOutputFile?.let { put("audio_output_path", it.absolutePath) }
            options.audioFormatId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("audio_format_id", it) }
            if (options.audioOnly) {
                put("audio_only", true)
            }
            put("force_ipv4", options.forceIpv4)
            put("socket_timeout", options.socketTimeoutSec.coerceAtLeast(1))
            put("cache_dir", cacheDir.absolutePath)
            put("quickjs_path", quickJsExecutable.absolutePath)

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

    internal fun parseFrameLine(line: String): YtDlpWorkerFrame {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            throw IOException("Empty response line from yt-dlp worker")
        }
        val obj = runCatching { JSONObject(trimmed) }.getOrElse { err ->
            throw IOException("Malformed JSON response from yt-dlp worker: ${trimmed.take(200)}", err)
        }
        if (obj.optString("type", "").equals("progress", ignoreCase = true)) {
            return YtDlpWorkerFrame.Progress(
                id = obj.optString("id", ""),
                progress = YtDlpStreamProgress(
                    downloadedBytes = obj.optLong("downloaded_bytes", 0L).coerceAtLeast(0L),
                    totalBytes = obj.optLong("total_bytes", -1L),
                    speedBytesPerSec = obj.optLong("speed_bps", 0L).coerceAtLeast(0L)
                )
            )
        }
        return YtDlpWorkerFrame.Response(parseResponseObject(obj))
    }

    internal fun parseResponseLine(line: String): YtDlpWorkerResponse {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            throw IOException("Empty response line from yt-dlp worker")
        }
        val obj = runCatching { JSONObject(trimmed) }.getOrElse { err ->
            throw IOException("Malformed JSON response from yt-dlp worker: ${trimmed.take(200)}", err)
        }
        return parseResponseObject(obj)
    }

    private fun parseResponseObject(obj: JSONObject): YtDlpWorkerResponse =
        YtDlpWorkerResponse(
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
            stderr = obj.optNullableString("stderr"),
            downloadedBytes = obj.optLong("downloaded_bytes", 0L).coerceAtLeast(0L),
            totalBytes = obj.optLong("total_bytes", -1L),
            filePath = obj.optNullableString("file_path"),
            mimeType = obj.optNullableString("mime_type"),
            formatId = obj.optNullableString("format_id"),
            audioFilePath = obj.optNullableString("audio_file_path"),
            audioBytes = obj.optLong("audio_bytes", 0L).coerceAtLeast(0L),
            httpStatus = if (obj.has("http_status") && !obj.isNull("http_status")) {
                obj.optInt("http_status", -1).takeIf { it in 100..599 }
            } else {
                null
            },
            failedHost = obj.optNullableString("failed_host"),
            hasTtChainToken = if (obj.has("has_tt_chain_token") && !obj.isNull("has_tt_chain_token")) {
                obj.optBoolean("has_tt_chain_token")
            } else {
                null
            },
            targetMode = obj.optNullableString("target_mode"),
            fallbackPlatform = obj.optNullableString("fallback_platform"),
            resolvedUrl = obj.optNullableString("resolved_url"),
            loginWallHint = obj.optBoolean("login_wall_hint", false)
        )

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

/**
 * Compact Room-v10-compatible descriptor stored in `DownloadTaskEntity.audioPlaylistUrl` on
 * `DownloadType.DIRECT` extractor tasks to preserve the chosen `yt-dlp` `format_id` without
 * changing the Room database schema or polluting `customHeadersJson`.
 */
object YtDlpDirectFormatDescriptor {
    private const val PREFIX = "ytdlp-fmt:"

    fun encode(formatId: String?): String? {
        val clean = formatId?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return "$PREFIX$clean"
    }

    fun decode(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (!trimmed.startsWith(PREFIX)) return null
        return trimmed.removePrefix(PREFIX).trim().takeIf { it.isNotEmpty() }
    }
}
