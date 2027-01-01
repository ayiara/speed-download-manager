package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.ui.FormatUtils

/**
 * Extracts a clean HTTP/HTTPS URL from raw clipboard text (including multi-word social share
 * snippets such as `"Watch this video https://youtu.be/abc123"`).
 */
object ClipboardLinkHelper {

    private val EMBEDDED_URL_REGEX = Regex("""https?://[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)
    private val TRAILING_PUNCTUATION = charArrayOf('.', ',', '!', '?', ';', ':', ')', ']', '}', '\'', '"')

    fun extractSupportedUrl(rawClipboardText: String?): String? {
        val raw = rawClipboardText?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > 4_096) return null

        // Fast path: clipboard text is already a direct URL
        if (FormatUtils.isValidHttpUrl(raw)) {
            return raw
        }

        // Smart extraction from share text / captions
        val match = EMBEDDED_URL_REGEX.find(raw)?.value ?: return null
        val cleaned = match.trimEnd(*TRAILING_PUNCTUATION)
        return cleaned.takeIf { FormatUtils.isValidHttpUrl(it) }
    }
}
