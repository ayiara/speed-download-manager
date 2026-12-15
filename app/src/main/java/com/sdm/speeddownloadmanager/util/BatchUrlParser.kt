package com.sdm.speeddownloadmanager.util

/**
 * Result of parsing multiline batch URL input.
 */
data class BatchParseResult(
    val validUrls: List<String>,
    val duplicateCount: Int,
    val invalidCount: Int
)

/**
 * Pure Kotlin parser for multiline batch URL lists (clipboard text or `.txt` files).
 *
 * Trims whitespace, ignores blank lines, extracts valid `http://`/`https://` URLs per line,
 * and deduplicates while preserving the original order.
 */
object BatchUrlParser {

    fun parse(rawText: String?): BatchParseResult {
        if (rawText.isNullOrBlank()) {
            return BatchParseResult(
                validUrls = emptyList(),
                duplicateCount = 0,
                invalidCount = 0
            )
        }

        val seen = LinkedHashSet<String>()
        var duplicateCount = 0
        var invalidCount = 0

        for (rawLine in rawText.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            val extracted = extractUrlFromLine(trimmed)
            if (extracted == null) {
                invalidCount++
            } else if (!seen.add(extracted)) {
                duplicateCount++
            }
        }

        return BatchParseResult(
            validUrls = seen.toList(),
            duplicateCount = duplicateCount,
            invalidCount = invalidCount
        )
    }

    private fun extractUrlFromLine(trimmedLine: String): String? {
        val startsWithHttp = trimmedLine.startsWith("http://", ignoreCase = true) ||
            trimmedLine.startsWith("https://", ignoreCase = true)

        if (startsWithHttp) {
            // A line starting directly with a URL containing spaces is malformed (e.g. unencoded space).
            if (trimmedLine.any { it.isWhitespace() }) return null
            val cleaned = ShareIntentParser.stripTrailingPunctuation(trimmedLine)
            return cleaned.takeIf { ShareIntentParser.isValidHttpUrl(it) }
        }

        return ShareIntentParser.extractFirstUrl(trimmedLine)
    }
}
