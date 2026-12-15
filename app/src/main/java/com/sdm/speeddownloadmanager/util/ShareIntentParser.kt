package com.sdm.speeddownloadmanager.util

import java.util.Locale

/**
 * Pure Kotlin parser for extracting clean HTTP/HTTPS URLs from Android share-sheet text.
 */
object ShareIntentParser {

    private val HTTP_URL_REGEX = Regex(
        pattern = """https?://[^\s<>"'\u0000-\u001F]+""",
        option = RegexOption.IGNORE_CASE
    )

    private val HOST_CHARS_REGEX = Regex("^[A-Za-z0-9.-]+$")

    /**
     * Extracts the first valid `http://` or `https://` URL from mixed shared text
     * (e.g., `"Check this file https://example.com/file.zip."`), stripping trailing
     * punctuation (`.,);]>"'`). Returns `null` if no valid HTTP/HTTPS URL is present.
     */
    fun extractFirstUrl(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null

        for (match in HTTP_URL_REGEX.findAll(rawText)) {
            val cleaned = stripTrailingPunctuation(match.value.trim())
            if (isValidHttpUrl(cleaned)) {
                return cleaned
            }
        }
        return null
    }

    /**
     * Pure Kotlin validation for HTTP/HTTPS URLs with a syntactically valid host.
     */
    fun isValidHttpUrl(rawUrl: String?): Boolean {
        val url = rawUrl?.trim() ?: return false
        if (url.isEmpty()) return false
        if (url.any { it.isWhitespace() || it.code < 0x20 }) return false

        val lower = url.lowercase(Locale.US)
        val schemeLength = when {
            lower.startsWith("https://") -> 8
            lower.startsWith("http://") -> 7
            else -> return false
        }

        val afterScheme = url.substring(schemeLength)
        if (afterScheme.isEmpty()) return false

        val authority = afterScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        if (authority.isEmpty()) return false

        val hostPort = authority.substringAfterLast('@')
        if (hostPort.isEmpty()) return false

        // Bracketed IPv6 literal, e.g., [::1] or [2001:db8::1]:8080
        if (hostPort.startsWith("[")) {
            val closingIdx = hostPort.indexOf(']')
            if (closingIdx <= 1) return false
            val remainder = hostPort.substring(closingIdx + 1)
            if (remainder.isNotEmpty()) {
                if (!remainder.startsWith(":")) return false
                val port = remainder.substring(1).toIntOrNull() ?: return false
                if (port !in 1..65535) return false
            }
            return true
        }

        val colonCount = hostPort.count { it == ':' }
        if (colonCount > 1) return false

        val host: String
        if (colonCount == 1) {
            host = hostPort.substringBefore(':')
            val portStr = hostPort.substringAfter(':')
            val port = portStr.toIntOrNull() ?: return false
            if (port !in 1..65535) return false
        } else {
            host = hostPort
        }

        if (host.isEmpty()) return false
        if (host.equals("localhost", ignoreCase = true)) return true
        if (!HOST_CHARS_REGEX.matches(host)) return false
        if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return false

        val labels = host.split('.')
        if (labels.size < 2) return false
        if (labels.any { it.isEmpty() || it.startsWith('-') || it.endsWith('-') }) return false

        return true
    }

    internal fun stripTrailingPunctuation(url: String): String {
        var result = url
        while (result.isNotEmpty()) {
            val last = result.last()
            val shouldDrop = when (last) {
                '.', ',', ';', ':', '!', '?', '>', '"', '\'' -> true
                ')' -> result.count { it == ')' } > result.count { it == '(' }
                ']' -> result.count { it == ']' } > result.count { it == '[' }
                '}' -> result.count { it == '}' } > result.count { it == '{' }
                else -> false
            }
            if (shouldDrop) {
                result = result.dropLast(1)
            } else {
                break
            }
        }
        return result
    }
}
