package com.sdm.speeddownloadmanager.util

import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

enum class HeaderValidationError {
    BLANK_NAME,
    INVALID_NAME_CHARS,
    HEADER_INJECTION_DETECTED,
    INVALID_VALUE_CHARS
}

/**
 * Safely parses, validates, serializes, and applies per-download custom HTTP headers.
 * Rejects blank names, CR/LF header-injection characters, and control characters that
 * would cause OkHttp to reject requests or enable HTTP header smuggling.
 */
object CustomHeadersParser {

    const val MAX_HEADERS = 32
    const val MAX_NAME_LENGTH = 128
    const val MAX_VALUE_LENGTH = 8_192

    /**
     * Headers managed internally by the download engines that custom headers must never
     * override (e.g. `Range` for multi-thread chunk workers and HLS byte-range segments).
     */
    val PROTECTED_ENGINE_HEADERS: Set<String> = setOf(
        "range",
        "host",
        "content-length"
    )

    private const val ALLOWED_TOKEN_SPECIALS = "!#$%&'*+-.^_`|~"

    fun hasCrLfOrNul(text: String): Boolean {
        for (ch in text) {
            if (ch == '\r' || ch == '\n' || ch == '\u0000') return true
        }
        return false
    }

    fun isValidHeaderName(rawName: String): Boolean {
        if (hasCrLfOrNul(rawName)) return false
        val name = rawName.trim()
        if (name.isEmpty() || name.length > MAX_NAME_LENGTH) return false
        for (ch in name) {
            val isAsciiAlphaNum = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'
            if (!isAsciiAlphaNum && ch !in ALLOWED_TOKEN_SPECIALS) {
                return false
            }
        }
        return true
    }

    fun isValidHeaderValue(rawValue: String): Boolean {
        if (hasCrLfOrNul(rawValue)) return false
        if (rawValue.length > MAX_VALUE_LENGTH) return false
        for (ch in rawValue) {
            if (ch != '\t' && ch !in '\u0020'..'\u007E') {
                return false
            }
        }
        return true
    }

    fun validateEntry(rawName: String, rawValue: String): HeaderValidationError? {
        if (hasCrLfOrNul(rawName) || hasCrLfOrNul(rawValue)) {
            return HeaderValidationError.HEADER_INJECTION_DETECTED
        }
        val trimmedName = rawName.trim()
        if (trimmedName.isEmpty()) {
            return HeaderValidationError.BLANK_NAME
        }
        if (!isValidHeaderName(trimmedName)) {
            return HeaderValidationError.INVALID_NAME_CHARS
        }
        val trimmedValue = rawValue.trim()
        if (!isValidHeaderValue(trimmedValue)) {
            return HeaderValidationError.INVALID_VALUE_CHARS
        }
        return null
    }

    /**
     * Filters out invalid entries (blank names, CR/LF injection, invalid chars) and performs
     * case-insensitive deduplication preserving latest value and insertion order.
     */
    fun sanitizeMap(rawHeaders: Map<String, String>): Map<String, String> {
        if (rawHeaders.isEmpty()) return emptyMap()
        val canonicalKeys = LinkedHashMap<String, String>()
        val valuesByLowerKey = LinkedHashMap<String, String>()

        for ((rawName, rawValue) in rawHeaders) {
            if (validateEntry(rawName, rawValue) != null) continue
            val cleanName = rawName.trim()
            val cleanValue = rawValue.trim()
            val lowerKey = cleanName.lowercase(Locale.US)
            if (!canonicalKeys.containsKey(lowerKey) && canonicalKeys.size >= MAX_HEADERS) {
                continue
            }
            canonicalKeys[lowerKey] = cleanName
            valuesByLowerKey[lowerKey] = cleanValue
        }

        val result = LinkedHashMap<String, String>(canonicalKeys.size)
        for ((lowerKey, cleanName) in canonicalKeys) {
            result[cleanName] = valuesByLowerKey[lowerKey].orEmpty()
        }
        return result
    }

    fun sanitizePairs(pairs: List<Pair<String, String>>): Map<String, String> {
        if (pairs.isEmpty()) return emptyMap()
        val canonicalKeys = LinkedHashMap<String, String>()
        val valuesByLowerKey = LinkedHashMap<String, String>()

        for ((rawName, rawValue) in pairs) {
            if (validateEntry(rawName, rawValue) != null) continue
            val cleanName = rawName.trim()
            val cleanValue = rawValue.trim()
            val lowerKey = cleanName.lowercase(Locale.US)
            if (!canonicalKeys.containsKey(lowerKey) && canonicalKeys.size >= MAX_HEADERS) {
                continue
            }
            canonicalKeys[lowerKey] = cleanName
            valuesByLowerKey[lowerKey] = cleanValue
        }

        val result = LinkedHashMap<String, String>(canonicalKeys.size)
        for ((lowerKey, cleanName) in canonicalKeys) {
            result[cleanName] = valuesByLowerKey[lowerKey].orEmpty()
        }
        return result
    }

    /**
     * Serializes validated headers to a compact JSON object string, or `""` if no valid headers remain.
     */
    fun serializeToJson(headers: Map<String, String>): String {
        val sanitized = sanitizeMap(headers)
        if (sanitized.isEmpty()) return ""
        val json = JSONObject()
        for ((key, value) in sanitized) {
            json.put(key, value)
        }
        return json.toString()
    }

    /**
     * Parses a JSON object string into a validated ordered map of HTTP headers.
     * Malformed JSON, non-string values, blank keys, and CR/LF injection entries are safely dropped.
     */
    fun parseJson(rawJson: String?): Map<String, String> {
        val trimmed = rawJson?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyMap()
        val obj = try {
            JSONObject(trimmed)
        } catch (_: JSONException) {
            return emptyMap()
        }
        val collected = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val rawValue = obj.opt(key)
            if (rawValue is String) {
                if (validateEntry(key, rawValue) == null) {
                    collected[key.trim()] = rawValue.trim()
                }
            }
        }
        return sanitizeMap(collected)
    }

    /**
     * Parses raw `Key: Value` lines into a validated map of headers, skipping blank or invalid lines.
     */
    fun parseLines(rawText: String?): Map<String, String> {
        if (rawText.isNullOrBlank()) return emptyMap()
        val pairs = mutableListOf<Pair<String, String>>()
        for (line in rawText.split('\n', '\r')) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val colonIdx = trimmed.indexOf(':')
            if (colonIdx <= 0) continue
            val name = trimmed.substring(0, colonIdx)
            val value = trimmed.substring(colonIdx + 1)
            if (validateEntry(name, value) == null) {
                pairs.add(name.trim() to value.trim())
            }
        }
        return sanitizePairs(pairs)
    }

    fun normalizeJson(rawJson: String?): String {
        val parsed = parseJson(rawJson)
        return serializeToJson(parsed)
    }

    /**
     * Applies validated custom headers to an OkHttp [Request.Builder], skipping engine-managed
     * headers (such as `Range`) so multi-thread chunking and byte-range streams remain intact.
     */
    fun applyToRequestBuilder(
        builder: Request.Builder,
        customHeaders: Map<String, String>,
        skipProtectedHeaders: Boolean = true
    ): Request.Builder {
        if (customHeaders.isEmpty()) return builder
        for ((rawName, rawValue) in customHeaders) {
            if (validateEntry(rawName, rawValue) != null) continue
            val name = rawName.trim()
            val value = rawValue.trim()
            if (skipProtectedHeaders && name.lowercase(Locale.US) in PROTECTED_ENGINE_HEADERS) {
                continue
            }
            builder.header(name, value)
        }
        return builder
    }
}
