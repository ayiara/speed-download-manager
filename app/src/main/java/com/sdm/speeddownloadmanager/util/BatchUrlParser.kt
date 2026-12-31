package com.sdm.speeddownloadmanager.util

import androidx.annotation.VisibleForTesting
import com.sdm.speeddownloadmanager.BuildConfig
import com.sdm.speeddownloadmanager.engine.dash.DashManifestParser
import com.sdm.speeddownloadmanager.engine.extractor.ExtractorUrlRouter
import com.sdm.speeddownloadmanager.engine.extractor.SocialPlatformUrlHelper
import com.sdm.speeddownloadmanager.engine.extractor.UrlRoute
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import java.util.Locale
import java.util.UUID

/**
 * Result of parsing multiline batch URL input.
 */
data class BatchParseResult(
    val validUrls: List<String>,
    val duplicateCount: Int,
    val invalidCount: Int,
    val commentCount: Int = 0,
    val extractorUrlCount: Int = 0
) {
    /** Total skipped non-comment entries (duplicates + invalid/unsafe lines). */
    val skippedCount: Int
        get() = duplicateCount + invalidCount
}

/**
 * Target download pipeline for a single URL inside a Batch Queue.
 */
enum class BatchUrlRouteKind {
    DIRECT,
    HLS,
    DASH,
    EXTRACTOR_PLATFORM
}

/**
 * Ordered entry in a planned batch queue.
 */
data class PlannedBatchTask(
    val url: String,
    val routeKind: BatchUrlRouteKind,
    val queueOrder: Int
)

/**
 * Pure, testable execution plan for enqueuing a batch of URLs into Room v11.
 * Batches with 2+ valid URLs receive a shared [groupId], uniform [groupTitle],
 * and sequential [PlannedBatchTask.queueOrder] starting at `0`.
 */
data class BatchQueuePlan(
    val groupId: String?,
    val groupTitle: String?,
    val tasks: List<PlannedBatchTask>
)

/**
 * Pure Kotlin parser and planner for multiline batch URL lists (clipboard text or `.txt` files).
 *
 * Trims whitespace, ignores blank lines and `#` comment lines, validates SSRF-safe
 * `http://`/`https://` URLs per line, and deduplicates while preserving original order.
 */
object BatchUrlParser {

    const val DEFAULT_GROUP_TITLE = "Batch Queue"

    fun parse(rawText: String?): BatchParseResult {
        if (rawText.isNullOrBlank()) {
            return BatchParseResult(
                validUrls = emptyList(),
                duplicateCount = 0,
                invalidCount = 0,
                commentCount = 0,
                extractorUrlCount = 0
            )
        }

        val seen = LinkedHashSet<String>()
        var duplicateCount = 0
        var invalidCount = 0
        var commentCount = 0

        for (rawLine in rawText.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#")) {
                commentCount++
                continue
            }

            val extracted = extractUrlFromLine(trimmed)
            if (extracted == null) {
                invalidCount++
            } else if (!seen.add(extracted)) {
                duplicateCount++
            }
        }

        val validList = seen.toList()
        val extractorCount = validList.count { classifyRouteKind(it) == BatchUrlRouteKind.EXTRACTOR_PLATFORM }

        return BatchParseResult(
            validUrls = validList,
            duplicateCount = duplicateCount,
            invalidCount = invalidCount,
            commentCount = commentCount,
            extractorUrlCount = extractorCount
        )
    }

    @VisibleForTesting
    @Volatile
    internal var allowLoopbackForTests: Boolean = false

    /**
     * Validates that [url] is a well-formed, SSRF-safe external `http://` or `https://` URL.
     */
    fun isSafeBatchUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        if (!ShareIntentParser.isValidHttpUrl(trimmed)) return false
        if (BuildConfig.DEBUG && allowLoopbackForTests && trimmed.startsWith("http://127.0.0.1:", ignoreCase = true)) {
            return true
        }
        return SocialPlatformUrlHelper.isSafeExternalHttpUrl(trimmed)
    }

    /**
     * Classifies how a batch URL should be enqueued (direct HTTP, HLS, DASH, or media extractor).
     */
    fun classifyRouteKind(url: String): BatchUrlRouteKind {
        val trimmed = url.trim()
        return when {
            HlsPlaylistParser.isHlsUrl(trimmed) -> BatchUrlRouteKind.HLS
            DashManifestParser.isDashUrl(trimmed) -> BatchUrlRouteKind.DASH
            ExtractorUrlRouter.classifyUrl(trimmed) == UrlRoute.EXTRACTOR_PLATFORM ->
                BatchUrlRouteKind.EXTRACTOR_PLATFORM
            else -> BatchUrlRouteKind.DIRECT
        }
    }

    /**
     * Derives a clean default group title from an imported `.txt` filename (e.g. `links_2026.txt` -> `links_2026`).
     */
    fun deriveGroupTitleFromFileName(fileName: String?): String? {
        val raw = fileName?.trim()?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.trim()
            .orEmpty()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT)
        val stripped = when {
            lower.endsWith(".txt") -> raw.dropLast(4)
            lower.endsWith(".urls") -> raw.dropLast(5)
            lower.endsWith(".lst") -> raw.dropLast(4)
            else -> raw
        }.trim()
        return stripped.takeIf { it.isNotEmpty() }?.take(80)
    }

    /**
     * Builds a deterministic [BatchQueuePlan] assigning a shared [BatchQueuePlan.groupId],
     * [BatchQueuePlan.groupTitle], and sequential [PlannedBatchTask.queueOrder] whenever
     * 2 or more safe, unique URLs are present.
     */
    fun planBatchQueue(
        urls: List<String>,
        requestedGroupTitle: String? = null,
        defaultGroupTitle: String = DEFAULT_GROUP_TITLE,
        groupIdProvider: () -> String = { UUID.randomUUID().toString() }
    ): BatchQueuePlan {
        val uniqueSafeUrls = LinkedHashSet<String>()
        for (raw in urls) {
            val trimmed = raw.trim()
            if (isSafeBatchUrl(trimmed)) {
                uniqueSafeUrls.add(trimmed)
            }
        }
        val cleanList = uniqueSafeUrls.toList()
        val shouldGroup = cleanList.size >= 2
        val resolvedGroupId = if (shouldGroup) groupIdProvider() else null
        val resolvedGroupTitle = if (shouldGroup) {
            requestedGroupTitle?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
                ?: defaultGroupTitle.trim().ifEmpty { DEFAULT_GROUP_TITLE }
        } else {
            null
        }
        val plannedTasks = cleanList.mapIndexed { idx, url ->
            PlannedBatchTask(
                url = url,
                routeKind = classifyRouteKind(url),
                queueOrder = idx
            )
        }
        return BatchQueuePlan(
            groupId = resolvedGroupId,
            groupTitle = resolvedGroupTitle,
            tasks = plannedTasks
        )
    }

    private fun extractUrlFromLine(trimmedLine: String): String? {
        val startsWithHttp = trimmedLine.startsWith("http://", ignoreCase = true) ||
            trimmedLine.startsWith("https://", ignoreCase = true)

        if (startsWithHttp) {
            // A line starting directly with a URL containing spaces is malformed (e.g. unencoded space).
            if (trimmedLine.any { it.isWhitespace() }) return null
            val cleaned = ShareIntentParser.stripTrailingPunctuation(trimmedLine)
            return cleaned.takeIf { isSafeBatchUrl(it) }
        }

        val extracted = ShareIntentParser.extractFirstUrl(trimmedLine) ?: return null
        return extracted.takeIf { isSafeBatchUrl(it) }
    }
}
