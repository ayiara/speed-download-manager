package com.sdm.speeddownloadmanager.engine.extractor

import android.webkit.CookieManager
import com.sdm.speeddownloadmanager.util.AppLog
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Reads the web session cookie string for a URL. Wrapped behind a functional interface so pure
 * JVM unit tests can inject canned cookie values instead of touching the Android [CookieManager].
 */
fun interface CookieReader {
    fun get(url: String): String?
}

/**
 * High-level headless media extractor facade powered by [YtDlpProcessRunner] (persistent warm
 * worker) and [YtDlpJsonParser].
 */
class YtDlpExtractor(
    private val processRunner: YtDlpProcessRunner,
    private val cookieReader: CookieReader = CookieReader { url ->
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    },
    private val cookieCacheDir: File? = null
) : MediaPageExtractor {

    /**
     * Lazily pre-warms the persistent Python worker in the background if `yt-dlp` is installed.
     */
    override fun prewarm() {
        processRunner.prewarmWorkerInBackground()
    }

    /**
     * Returns the installed `yt-dlp` version reported by the warm worker.
     */
    suspend fun getYtDlpVersion(): Result<String> =
        processRunner.getYtDlpVersion()

    /**
     * Extracts either a single video (with full format metadata) or a paginated playlist
     * slice (`playlistStart..playlistEnd`).
     *
     * For single YouTube video URLs (`/watch?v=...`, `youtu.be/...`, `/shorts/...`), sets
     * `noplaylist = true` so `&list=RD...` auto-mix parameters never stall lookup, while explicit
     * `/playlist?list=...` URLs run in flat paginated playlist mode.
     */
    override suspend fun extractSingleOrPlaylist(
        url: String,
        playlistStart: Int,
        playlistEnd: Int,
        headers: Map<String, String>
    ): Result<ExtractedPage> {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isEmpty()) {
            return Result.failure(IllegalArgumentException("URL must not be blank"))
        }
        val safeStart = playlistStart.coerceAtLeast(1)
        val safeEnd = playlistEnd.coerceAtLeast(safeStart)

        val options = buildSingleOrPlaylistOptions(
            url = trimmedUrl,
            playlistStart = safeStart,
            playlistEnd = safeEnd,
            headers = headers
        ).withTikTokCookies(url = trimmedUrl)

        val workerResult = try {
            processRunner.extractInfoJson(
                options = options
            ).getOrElse { return Result.failure(it) }
        } finally {
            options.cookieFile?.let { file ->
                runCatching { file.delete() }
            }
        }

        return runCatching {
            YtDlpJsonParser.parsePage(
                root = workerResult.infoJson,
                requestedStart = safeStart,
                requestedEnd = safeEnd
            )
        }
    }

    /**
     * Extracts full stream format metadata for a single video URL (`noplaylist = true`).
     */
    override suspend fun extractVideoFormats(
        videoUrl: String,
        headers: Map<String, String>
    ): Result<ExtractedVideo> {
        val trimmedUrl = videoUrl.trim()
        if (trimmedUrl.isEmpty()) {
            return Result.failure(IllegalArgumentException("Video URL must not be blank"))
        }

        val options = buildVideoFormatsOptions(
            videoUrl = trimmedUrl,
            headers = headers
        ).withTikTokCookies(url = trimmedUrl)

        val workerResult = try {
            processRunner.extractInfoJson(
                options = options
            ).getOrElse { return Result.failure(it) }
        } finally {
            options.cookieFile?.let { file ->
                runCatching { file.delete() }
            }
        }

        return runCatching {
            YtDlpJsonParser.parseVideo(workerResult.infoJson)
        }
    }

    /**
     * TikTok serves a *stub* format list to cookieless clients: no `acodec`, no progressive
     * MP4, and CDN URLs that answer HTTP 403 on download. The paste flow captures a session via
     * the Smart Re-Auth WebView, but the share-intent flow has no cookies at all.
     *
     * This seeds a Netscape cookie file from the already-established WebView session (if any) and
     * passes `--cookies` to the worker. When no session exists the URL is left untouched: SDM
     * never auto-opens a WebView behind the user's back — the lookup simply degrades gracefully.
     */
    private fun YtDlpExtractOptions.withTikTokCookies(url: String): YtDlpExtractOptions {
        if (!isTikTokHost(url)) return this
        val rawCookie = collectTikTokCookies(cookieReader)
        if (rawCookie.isEmpty()) {
            AppLog.d(TAG, "TikTok lookup has no captured cookies; falling through without --cookies")
            return this
        }
        val uniqueFileName = "cookies_${UUID.randomUUID()}.txt"
        val cookieFile = writeNetscapeCookieFile(
            baseDir = cookieCacheDir,
            url = url,
            rawCookie = rawCookie,
            fileName = uniqueFileName
        ) ?: return this
        AppLog.d(TAG, "Seeding TikTok lookup with ephemeral session cookies (file=${cookieFile.name})")
        return copy(cookieFile = cookieFile)
    }

    companion object {
        private const val TAG = "SDM_YTDLP_EXTRACTOR"
        internal const val COOKIE_CACHE_SUBDIR = "ytdlp_cache"
        internal const val COOKIE_FILE_NAME = "cookies.txt"
        private const val NETSCAPE_COOKIE_TTL_SEC = 86_400L

        private val COOKIE_ATTRIBUTE_NAMES = setOf(
            "domain", "path", "expires", "max-age", "samesite", "secure",
            "httponly", "priority", "partitioned", "version", "comment"
        )

        private val TIKTOK_HOSTS = listOf(
            "tiktok.com",
            "tiktokv.com",
            "tiktok.us"
        )

        /**
         * Origins whose captured session can legitimately sign a TikTok lookup. Short links
         * (`vt.` / `vm.` / `m.`) redirect to the post page, so the cookie that actually carries
         * the session usually lives on the apex or `www` host instead.
         */
        private val TIKTOK_COOKIE_HOSTS = listOf(
            "https://www.tiktok.com/",
            "https://m.tiktok.com/",
            "https://tiktok.com/",
            "https://vt.tiktok.com/",
            "https://vm.tiktok.com/"
        )

        /** `true` for TikTok page hosts that require a web session to expose real formats. */
        internal fun isTikTokHost(url: String): Boolean {
            val host = hostOf(url) ?: return false
            return TIKTOK_HOSTS.any { domain -> host == domain || host.endsWith(".$domain") }
        }

        internal fun hostOf(url: String): String? {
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

        /**
         * Reads cookies from every TikTok origin and merges them.
         *
         * A share-intent short link (`vt.tiktok.com/ZSG...`) only resolves to the real post page
         * after a redirect, so the session cookie is scoped to a *sibling* TikTok host. Non-empty
         * entries are merged and never cleared by a host that answers with nothing.
         */
        internal fun collectTikTokCookies(reader: CookieReader): String {
            val merged = LinkedHashMap<String, String>()
            for (candidate in TIKTOK_COOKIE_HOSTS) {
                val raw = runCatching { reader.get(candidate) }.getOrNull()?.trim().orEmpty()
                if (raw.isEmpty()) continue
                for (part in raw.split(';')) {
                    val trimmed = part.trim()
                    val eq = trimmed.indexOf('=')
                    if (eq <= 0) continue
                    val name = trimmed.substring(0, eq).trim()
                    val value = trimmed.substring(eq + 1).trim()
                    if (name.isEmpty() || value.isEmpty()) continue
                    if (name.lowercase(Locale.ROOT) in COOKIE_ATTRIBUTE_NAMES) continue
                    merged.putIfAbsent(name, value)
                }
            }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        /**
         * Serializes [rawCookie] into Netscape `cookies.txt` format, which is the only shape
         * `yt-dlp --cookies` accepts. Returns `null` when there is nothing to write.
         */
        internal fun writeNetscapeCookieFile(
            baseDir: File?,
            url: String,
            rawCookie: String,
            fileName: String = COOKIE_FILE_NAME
        ): File? {
            if (baseDir == null || rawCookie.isBlank()) return null
            val dir = File(baseDir, COOKIE_CACHE_SUBDIR)
            if (!dir.exists() && !dir.mkdirs()) return null
            val expiry = (System.currentTimeMillis() / 1000L) + NETSCAPE_COOKIE_TTL_SEC
            val host = hostOf(url) ?: return null
            val secureFlag = if (url.trim().startsWith("https://", ignoreCase = true)) "TRUE" else "FALSE"
            val content = buildString {
                append("# Netscape HTTP Cookie File\n")
                append("# Generated by Speed Download Manager\n")
                for (pair in rawCookie.split(';')) {
                    val trimmed = pair.trim()
                    val eq = trimmed.indexOf('=')
                    if (eq <= 0) continue
                    val name = trimmed.substring(0, eq).trim()
                    val value = trimmed.substring(eq + 1).trim()
                    if (name.isEmpty() || value.isEmpty()) continue
                    if (name.lowercase(Locale.ROOT) in COOKIE_ATTRIBUTE_NAMES) continue
                    // domain  includeSubdomains  path  secure  expiry  name  value
                    append(".$host\tTRUE\t/\t$secureFlag\t$expiry\t$name\t$value\n")
                }
            }
            if (content.lineSequence().none { it.isNotBlank() && !it.startsWith("#") }) return null
            return runCatching {
                File(dir, fileName).apply {
                    writeText(content)
                    setReadable(false, false)
                    setReadable(true, true)
                    setWritable(false, false)
                    setWritable(true, true)
                }
            }.onFailure {
                AppLog.w(TAG, "Failed to write yt-dlp cookie file", it)
            }.getOrNull()
        }

        internal fun buildSingleOrPlaylistOptions(
            url: String,
            playlistStart: Int = 1,
            playlistEnd: Int = 20,
            headers: Map<String, String> = emptyMap()
        ): YtDlpExtractOptions {
            val trimmedUrl = url.trim()
            val safeStart = playlistStart.coerceAtLeast(1)
            val safeEnd = playlistEnd.coerceAtLeast(safeStart)
            val noPlaylist = YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup(trimmedUrl)
            return YtDlpExtractOptions(
                url = trimmedUrl,
                noPlaylist = noPlaylist,
                flatPlaylist = !noPlaylist,
                playlistStart = if (noPlaylist) null else safeStart,
                playlistEnd = if (noPlaylist) null else safeEnd,
                headers = headers,
                forceIpv4 = true,
                socketTimeoutSec = YtDlpProcessRunner.DEFAULT_SOCKET_TIMEOUT_SEC,
                skipTranslatedSubs = YtDlpWorkerProtocol.isYouTubeUrl(trimmedUrl),
                writeSubtitles = false,
                allSubtitles = false
            )
        }

        internal fun buildVideoFormatsOptions(
            videoUrl: String,
            headers: Map<String, String> = emptyMap()
        ): YtDlpExtractOptions {
            val trimmedUrl = videoUrl.trim()
            return YtDlpExtractOptions(
                url = trimmedUrl,
                noPlaylist = true,
                flatPlaylist = false,
                playlistStart = null,
                playlistEnd = null,
                headers = headers,
                forceIpv4 = true,
                socketTimeoutSec = YtDlpProcessRunner.DEFAULT_SOCKET_TIMEOUT_SEC,
                skipTranslatedSubs = YtDlpWorkerProtocol.isYouTubeUrl(trimmedUrl),
                writeSubtitles = false,
                allSubtitles = false
            )
        }
    }
}

