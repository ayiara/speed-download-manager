package com.sdm.speeddownloadmanager.engine.extractor

/**
 * High-level headless media extractor facade powered by [YtDlpProcessRunner] and
 * [YtDlpJsonParser].
 */
class YtDlpExtractor(
    private val processRunner: YtDlpProcessRunner
) : MediaPageExtractor {

    /**
     * Returns the installed `yt-dlp` version reported by `yt-dlp --version`.
     */
    suspend fun getYtDlpVersion(): Result<String> =
        processRunner.getYtDlpVersion()

    /**
     * Extracts either a single video (with full format metadata) or a paginated playlist
     * slice (`playlistStart..playlistEnd`) using `--flat-playlist --dump-single-json`.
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

        val args = listOf(
            "--dump-single-json",
            "--flat-playlist",
            "--playlist-start",
            safeStart.toString(),
            "--playlist-end",
            safeEnd.toString(),
            "--",
            trimmedUrl
        )

        val execResult = processRunner.runYtDlp(
            ytDlpArgs = args,
            headers = headers
        ).getOrElse { return Result.failure(it) }

        if (execResult.exitCode != 0) {
            return Result.failure(
                YtDlpExecutionException(
                    exitCode = execResult.exitCode,
                    stdout = execResult.stdout,
                    stderr = execResult.stderr
                )
            )
        }

        return runCatching {
            YtDlpJsonParser.parsePage(
                jsonText = execResult.stdout,
                requestedStart = safeStart,
                requestedEnd = safeEnd
            )
        }
    }

    /**
     * Extracts full stream format metadata for a single video URL (`--no-playlist --dump-single-json`).
     */
    override suspend fun extractVideoFormats(
        videoUrl: String,
        headers: Map<String, String>
    ): Result<ExtractedVideo> {
        val trimmedUrl = videoUrl.trim()
        if (trimmedUrl.isEmpty()) {
            return Result.failure(IllegalArgumentException("Video URL must not be blank"))
        }

        val args = listOf(
            "--dump-single-json",
            "--no-playlist",
            "--",
            trimmedUrl
        )

        val execResult = processRunner.runYtDlp(
            ytDlpArgs = args,
            headers = headers
        ).getOrElse { return Result.failure(it) }

        if (execResult.exitCode != 0) {
            return Result.failure(
                YtDlpExecutionException(
                    exitCode = execResult.exitCode,
                    stdout = execResult.stdout,
                    stderr = execResult.stderr
                )
            )
        }

        return runCatching {
            YtDlpJsonParser.parseVideo(execResult.stdout)
        }
    }
}
