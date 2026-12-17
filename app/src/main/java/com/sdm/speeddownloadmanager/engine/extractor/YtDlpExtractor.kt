package com.sdm.speeddownloadmanager.engine.extractor

/**
 * High-level headless media extractor facade powered by [YtDlpProcessRunner] (persistent warm
 * worker) and [YtDlpJsonParser].
 */
class YtDlpExtractor(
    private val processRunner: YtDlpProcessRunner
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
        )

        val workerResult = processRunner.extractInfoJson(
            options = options
        ).getOrElse { return Result.failure(it) }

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
        )

        val workerResult = processRunner.extractInfoJson(
            options = options
        ).getOrElse { return Result.failure(it) }

        return runCatching {
            YtDlpJsonParser.parseVideo(workerResult.infoJson)
        }
    }

    companion object {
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
