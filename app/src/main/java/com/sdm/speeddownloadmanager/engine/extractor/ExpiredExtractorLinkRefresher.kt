package com.sdm.speeddownloadmanager.engine.extractor

import android.os.Build
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.util.AppLog

/**
 * Re-resolves an expired signed CDN URL for tasks that were enqueued from the yt-dlp
 * extractor pipeline (TikTok, YouTube, Instagram, ...).
 *
 * ## Why this exists
 * `yt-dlp` returns **signed, short-lived CDN URLs** for TikTok
 * (`https://v16-webapp-prime.tiktok.com/video/tos/...?expire=...&sig=...`). SDM stores that
 * resolved URL verbatim in `DownloadTaskEntity.url`, so a task that is queued, paused, retried
 * or delayed by the scheduler later downloads from a URL whose signature has already expired.
 * TikTok's CDN then answers **HTTP 403**, and the user sees
 * *"Download link expired or access denied. Tap Refresh link."*
 *
 * The page URL (`sourcePageUrl`) is long-lived (`https://www.tiktok.com/@creator/video/...`),
 * so the right fix is to run the extractor again and swap in a freshly signed URL instead of
 * asking the user to paste a new link manually.
 *
 * This refresher is deliberately conservative:
 * - Only tasks carrying a `sourcePageUrl` that [ExtractorUrlRouter] classifies as a supported
 *   platform are eligible (manual direct links are never touched).
 * - All failures are returned as `Result.failure` and never throw, so a refresh attempt can
 *   never mask the original download error.
 */
class ExpiredExtractorLinkRefresher(
    private val repository: DownloadRepository,
    private val extractorProvider: () -> MediaPageExtractor,
    private val isExtractorInstalled: () -> Boolean,
    private val apiLevelProvider: () -> Int = { Build.VERSION.SDK_INT }
) {

    /**
     * Attempts to refresh [task]'s expired CDN URL.
     *
     * @return [Result.success] when the task's `url` (and its session headers) were updated with
     * a freshly signed URL that differs from the expired one, or [Result.failure] when the task
     * is not eligible, `yt-dlp` is unavailable, the re-extraction failed, or the CDN handed back
     * the very same URL (meaning it was not actually a signature problem).
     */
    suspend fun refresh(task: DownloadTaskEntity): Result<Unit> = runCatching {
        if (!isEligible(task)) {
            throw IllegalStateException("Task #${task.id} is not an extractor-resolved task")
        }
        if (!isExtractorInstalled()) {
            throw IllegalStateException("yt-dlp is not installed; cannot re-resolve expired link")
        }

        val pageUrl = resolveEligiblePageUrl(task)
            ?: throw IllegalStateException("Task #${task.id} is not an extractor-resolved task")
        val descriptor = task.audioPlaylistUrl.orEmpty()

        val reResolved = if (descriptor.startsWith(PairedStreamTaskDescriptor.PREFIX_EXTRACT)) {
            refreshLazyPlaylistTask(task, pageUrl)
        } else {
            refreshResolvedTask(task, pageUrl)
        }

        if (reResolved.url == task.url) {
            throw IllegalStateException(
                "Re-resolved URL is identical to the expired URL for task #${task.id}"
            )
        }

        AppLog.w(
            TAG,
            "Refreshed expired link for task #${task.id}: " +
                "${task.url.take(URL_LOG_LIMIT)} -> ${reResolved.url.take(URL_LOG_LIMIT)}"
        )

        repository.refreshTaskUrlAndSession(
            taskId = task.id,
            newUrl = reResolved.url,
            cookie = reResolved.cookie ?: task.cookie,
            referer = reResolved.referer ?: task.referer,
            userAgent = reResolved.userAgent ?: task.userAgent,
            customHeadersJson = reResolved.customHeadersJson
        )
    }

    /**
     * Re-resolves a task whose URL is already a concrete CDN stream (single-stream or paired).
     *
     * The task's stored `Cookie` is deliberately **not** forwarded: it holds the session that
     * produced the expired URL, and replaying it makes TikTok answer the re-extraction with
     * `Invalid syntax in Cookie Header`. Letting the extractor
     * establish a fresh session is what makes the new signed URL valid.
     */
    private suspend fun refreshResolvedTask(
        task: DownloadTaskEntity,
        pageUrl: String
    ): RefreshedLink {
        val video = extractorProvider()
            .extractVideoFormats(pageUrl, buildSessionHintHeaders(task))
            .getOrElse { error ->
                throw IllegalStateException(
                    "Failed to re-resolve $pageUrl: ${error.message}",
                    error
                )
            }

        // Preserve exact previously chosen single-stream format ID when still offered by the platform
        val savedDirectFormatId = YtDlpDirectFormatDescriptor.decode(task.audioPlaylistUrl)
        if (task.downloadType == DownloadType.DIRECT && !savedDirectFormatId.isNullOrBlank()) {
            val matchedFormat = video.formats.firstOrNull { fmt ->
                fmt.formatId == savedDirectFormatId && fmt.url.isNotBlank()
            }
            if (matchedFormat != null) {
                val mergedHeaders = YtDlpJsonParser.mergeHttpHeaders(
                    video.httpHeaders,
                    matchedFormat.httpHeaders
                )
                return RefreshedLink(
                    url = matchedFormat.url,
                    cookie = mergedHeaders.headerIgnoreCase("Cookie"),
                    referer = mergedHeaders.headerIgnoreCase("Referer"),
                    userAgent = mergedHeaders.headerIgnoreCase("User-Agent"),
                    customHeadersJson = buildCustomHeadersJson(mergedHeaders)
                )
            }
        }

        val plan = MediaQualityPresetSelector.select(
            video = video,
            preset = MediaQualityPreset.BEST_QUALITY,
            apiLevel = apiLevelProvider()
        ) ?: throw IllegalStateException(
            "No compatible format found while refreshing task #${task.id}"
        )

        return when (plan) {
            is ResolvedDownloadPlan.SingleStream -> RefreshedLink(
                url = plan.url,
                cookie = plan.headers.headerIgnoreCase("Cookie"),
                referer = plan.headers.headerIgnoreCase("Referer"),
                userAgent = plan.headers.headerIgnoreCase("User-Agent"),
                customHeadersJson = buildCustomHeadersJson(plan.headers)
            )

            is ResolvedDownloadPlan.PairedStreams -> {
                if (task.downloadType != DownloadType.PAIRED_STREAM) {
                    // The freshly resolved plan needs muxing, but the task is stored as DIRECT.
                    // Fail rather than silently changing the task's download strategy.
                    throw IllegalStateException(
                        "Refreshed plan needs paired streams but task #${task.id} is DIRECT"
                    )
                }
                RefreshedLink(
                    url = plan.videoUrl,
                    cookie = plan.headers.headerIgnoreCase("Cookie"),
                    referer = plan.headers.headerIgnoreCase("Referer"),
                    userAgent = plan.headers.headerIgnoreCase("User-Agent"),
                    customHeadersJson = buildCustomHeadersJson(plan.headers)
                )
            }
        }
    }

    /**
     * Re-resolves a lazy playlist item (`extract:` descriptor), keeping the user's chosen preset.
     */
    private suspend fun refreshLazyPlaylistTask(
        task: DownloadTaskEntity,
        pageUrl: String
    ): RefreshedLink {
        val descriptor = PairedStreamTaskDescriptor.decode(task.audioPlaylistUrl)
            as? PairedStreamTaskDescriptor.LazyPlaylistExtract
            ?: throw IllegalStateException(
                "Malformed lazy playlist descriptor for task #${task.id}"
            )

        val video = extractorProvider()
            .extractVideoFormats(pageUrl, buildSessionHintHeaders(task) + descriptor.headers.filterKeys {
                !it.equals("Cookie", ignoreCase = true)
            })
            .getOrElse { error ->
                throw IllegalStateException(
                    "Failed to re-resolve playlist item $pageUrl: ${error.message}",
                    error
                )
            }

        val plan = MediaQualityPresetSelector.select(
            video = video,
            preset = descriptor.preset,
            apiLevel = apiLevelProvider()
        ) ?: throw IllegalStateException(
            "No compatible format for playlist item #${task.id}"
        )

        val url = when (plan) {
            is ResolvedDownloadPlan.SingleStream -> plan.url
            is ResolvedDownloadPlan.PairedStreams -> plan.videoUrl
        }
        return RefreshedLink(
            url = url,
            cookie = plan.headers.headerIgnoreCase("Cookie"),
            referer = plan.headers.headerIgnoreCase("Referer"),
            userAgent = plan.headers.headerIgnoreCase("User-Agent"),
            customHeadersJson = buildCustomHeadersJson(plan.headers)
        )
    }

    /**
     * Serializes the freshly resolved plan's non-session headers into the compact JSON that
     * `DownloadTaskEntity.customHeadersJson` stores. This replaces any stale headers left over
     * from the previous extraction (in particular yt-dlp's page-navigation hints such as
     * `Accept: text/html` / `Sec-Fetch-Mode: navigate`, which make TikTok's CDN answer 403).
     */
    private fun buildCustomHeadersJson(headers: Map<String, String>): String {
        val sessionNames = setOf("cookie", "referer", "user-agent")
        val custom = LinkedHashMap<String, String>()
        for ((rawKey, rawValue) in headers) {
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isEmpty() || value.isEmpty()) continue
            if (key.lowercase(java.util.Locale.ROOT) in sessionNames) continue
            custom[key] = value
        }
        return com.sdm.speeddownloadmanager.util.CustomHeadersParser.serializeToJson(custom)
    }

    /**
     * Builds the *hint* headers used for re-extraction.
     *
     * Only `Referer` and `User-Agent` are forwarded. The stored `Cookie` is intentionally
     * excluded: replaying the expired session makes `yt-dlp` fail with
     * `Invalid syntax in Cookie Header`, which blocks the re-resolution entirely.
     */
    private fun buildSessionHintHeaders(task: DownloadTaskEntity): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        task.referer?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }
        task.userAgent?.takeIf { it.isNotBlank() }?.let { headers["User-Agent"] = it }
        return headers
    }

    private fun resolveEligiblePageUrl(task: DownloadTaskEntity): String? {
        if (task.downloadType == DownloadType.HLS ||
            task.downloadType == DownloadType.DASH ||
            task.downloadType == DownloadType.REMOTE_ZIP_ENTRY
        ) {
            return null
        }
        val candidates = listOfNotNull(
            task.sourcePageUrl?.trim()?.takeIf { it.isNotEmpty() },
            task.referer?.trim()?.takeIf { it.isNotEmpty() }
        )
        return candidates.firstOrNull { candidate ->
            ExtractorUrlRouter.classifyUrl(candidate) == UrlRoute.EXTRACTOR_PLATFORM
        }
    }

    private fun isEligible(task: DownloadTaskEntity): Boolean =
        resolveEligiblePageUrl(task) != null

    private data class RefreshedLink(
        val url: String,
        val cookie: String?,
        val referer: String?,
        val userAgent: String?,
        val customHeadersJson: String
    )

    private fun Map<String, String>.headerIgnoreCase(name: String): String? =
        entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    companion object {
        private const val TAG = "SDM_LINK_REFRESHER"
        private const val URL_LOG_LIMIT = 80
    }
}
