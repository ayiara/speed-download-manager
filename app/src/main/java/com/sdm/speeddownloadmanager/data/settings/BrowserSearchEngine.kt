package com.sdm.speeddownloadmanager.data.settings

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Built-in and custom search engine presets for Speed Browser address bar queries.
 */
enum class BrowserSearchEngine(val queryTemplate: String?) {
    GOOGLE("https://www.google.com/search?q=%s"),
    DUCKDUCKGO("https://duckduckgo.com/?q=%s"),
    BING("https://www.bing.com/search?q=%s"),
    BRAVE("https://search.brave.com/search?q=%s"),
    STARTPAGE("https://www.startpage.com/do/search?q=%s"),
    ECOSIA("https://www.ecosia.org/search?q=%s"),
    CUSTOM(null);

    companion object {
        const val PLACEHOLDER = "%s"
        const val MAX_CUSTOM_URL_LENGTH = 512

        /**
         * Validates a user-entered custom search engine URL template:
         * - Must use `https://` scheme (no `http://` or other schemes)
         * - Must contain the `%s` query placeholder
         * - Must have no whitespace, control characters, userinfo, or fragments
         * - Must resolve to a valid public hostname (rejects localhost and private/loopback IPv4/IPv6)
         */
        fun isValidCustomUrl(rawUrl: String?): Boolean {
            if (rawUrl.isNullOrBlank()) return false
            if (rawUrl.any { it == '\r' || it == '\n' || it == '\u0000' || it.code < 0x20 || it == '\u007F' }) {
                return false
            }
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty() || trimmed.length > MAX_CUSTOM_URL_LENGTH) return false
            if (trimmed.any { it.isWhitespace() }) return false
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            if (!trimmed.contains(PLACEHOLDER)) return false

            val sampleUrl = trimmed.replace(PLACEHOLDER, "test")
            val parsed = sampleUrl.toHttpUrlOrNull() ?: return false
            if (!parsed.isHttps || parsed.scheme != "https") return false
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
            if (parsed.fragment != null) return false

            val host = parsed.host.lowercase(Locale.US)
            if (host.isBlank() || host.length > 253) return false
            if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return false
            if (!isPublicHost(host)) return false

            return true
        }

        private fun isPublicHost(host: String): Boolean {
            if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
                return false
            }
            // Reject IPv6 literals (loopback ::1, link-local fe80::, unique local fc00::/fd00::, etc.)
            if (host.contains(':')) {
                return false
            }
            // Must contain at least one dot for a public domain
            if (!host.contains('.')) {
                return false
            }
            // Check IPv4 private/loopback/link-local ranges
            val octets = host.split('.')
            if (octets.size == 4 && octets.all { part -> part.isNotEmpty() && part.all { it.isDigit() } }) {
                val nums = octets.mapNotNull { it.toIntOrNull() }
                if (nums.size != 4 || nums.any { it !in 0..255 }) return false
                val a = nums[0]
                val b = nums[1]
                if (a == 0 || a == 10 || a == 127) return false
                if (a == 169 && b == 254) return false
                if (a == 172 && b in 16..31) return false
                if (a == 192 && b == 168) return false
                if (a == 100 && b in 64..127) return false
            }
            return true
        }

        /**
         * Resolves the effective query template, falling back safely to [GOOGLE] if [engine]
         * is [CUSTOM] with an invalid or blank [customUrl].
         */
        fun resolveTemplate(
            engine: BrowserSearchEngine,
            customUrl: String = ""
        ): String {
            return when (engine) {
                CUSTOM -> customUrl.trim().takeIf { isValidCustomUrl(it) } ?: GOOGLE.queryTemplate!!
                else -> engine.queryTemplate ?: GOOGLE.queryTemplate!!
            }
        }

        /**
         * Builds the final search URL by URL-encoding [query] into the active search engine template.
         */
        fun buildSearchUrl(
            query: String,
            engine: BrowserSearchEngine = GOOGLE,
            customUrl: String = ""
        ): String {
            val encodedQuery = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
            val template = resolveTemplate(engine, customUrl)
            return template.replace(PLACEHOLDER, encodedQuery)
        }

        private const val CUSTOM_QUERY_MARKER = "__SDM_QUERY_PLACEHOLDER__"

        private val DUCKDUCKGO_HOSTS = setOf(
            "duckduckgo.com",
            "www.duckduckgo.com",
            "html.duckduckgo.com",
            "lite.duckduckgo.com"
        )

        private val BING_HOSTS = setOf(
            "bing.com",
            "www.bing.com"
        )

        private val BRAVE_SEARCH_PATHS = setOf(
            "/search",
            "/images",
            "/news",
            "/videos"
        )

        private val STARTPAGE_HOSTS = setOf(
            "startpage.com",
            "www.startpage.com"
        )

        private val STARTPAGE_SEARCH_PATHS = setOf(
            "/do/search",
            "/sp/search"
        )

        private val ECOSIA_HOSTS = setOf(
            "ecosia.org",
            "www.ecosia.org"
        )

        private val GOOGLE_SECOND_LEVEL_TLDS = setOf(
            "co", "com", "org", "net", "ne", "or", "ac", "gov", "edu", "off"
        )

        /**
         * Pure Firefox-style search query extractor for Speed Browser address bar & omnibox.
         *
         * Recognizes search result pages from all 6 built-in presets (Google, DuckDuckGo, Bing,
         * Brave Search, Startpage, Ecosia) as well as a valid [customSearchEngineUrl] template,
         * returning the decoded, trimmed search query or `null` for ordinary web pages / empty queries.
         */
        fun extractSearchQuery(
            url: String?,
            customSearchEngineUrl: String = ""
        ): String? {
            if (url.isNullOrBlank()) return null
            val parsed = url.trim().toHttpUrlOrNull() ?: return null
            val host = parsed.host.lowercase(Locale.US)
            val path = normalizeSearchPath(parsed.encodedPath)

            // 1. Built-in presets
            val builtInQuery: String? = when {
                isGoogleSearchHost(host) && path == "/search" ->
                    extractDecodedQueryParam(parsed, "q")

                host in DUCKDUCKGO_HOSTS ->
                    extractDecodedQueryParam(parsed, "q")

                host in BING_HOSTS && path == "/search" ->
                    extractDecodedQueryParam(parsed, "q")

                host == "search.brave.com" && path in BRAVE_SEARCH_PATHS ->
                    extractDecodedQueryParam(parsed, "q")

                host in STARTPAGE_HOSTS && path in STARTPAGE_SEARCH_PATHS ->
                    extractDecodedQueryParam(parsed, "q")
                        ?: extractDecodedQueryParam(parsed, "query")

                host in ECOSIA_HOSTS && path == "/search" ->
                    extractDecodedQueryParam(parsed, "q")

                else -> null
            }
            if (builtInQuery != null) {
                return builtInQuery
            }

            // 2. Custom search engine URL template (if valid)
            if (isValidCustomUrl(customSearchEngineUrl)) {
                extractCustomSearchQuery(parsed, host, path, customSearchEngineUrl.trim())
                    ?.let { return it }
            }

            return null
        }

        private fun extractCustomSearchQuery(
            parsedUrl: HttpUrl,
            host: String,
            path: String,
            trimmedTemplate: String
        ): String? {
            val templateUrl = trimmedTemplate
                .replace(PLACEHOLDER, CUSTOM_QUERY_MARKER)
                .toHttpUrlOrNull() ?: return null

            val templateHost = templateUrl.host.lowercase(Locale.US)
            if (host != templateHost && host.removePrefix("www.") != templateHost.removePrefix("www.")) {
                return null
            }

            val templatePath = normalizeSearchPath(templateUrl.encodedPath)
            if (path != templatePath) {
                return null
            }

            val rawTemplateQuery = templateUrl.encodedQuery ?: return null
            for (pair in rawTemplateQuery.split('&')) {
                if (pair.isEmpty()) continue
                val eqIndex = pair.indexOf('=')
                if (eqIndex <= 0) continue
                val paramName = decodeFormUrlComponent(pair.substring(0, eqIndex))
                val templateVal = decodeFormUrlComponent(pair.substring(eqIndex + 1))
                val markerIndex = templateVal.indexOf(CUSTOM_QUERY_MARKER)
                if (markerIndex >= 0) {
                    val prefix = templateVal.substring(0, markerIndex)
                    val suffix = templateVal.substring(markerIndex + CUSTOM_QUERY_MARKER.length)
                    val actualValue = extractRawDecodedQueryParam(parsedUrl, paramName) ?: return null
                    if (!actualValue.startsWith(prefix) || !actualValue.endsWith(suffix)) {
                        return null
                    }
                    if (actualValue.length < prefix.length + suffix.length) {
                        return null
                    }
                    val extracted = actualValue
                        .substring(prefix.length, actualValue.length - suffix.length)
                        .trim()
                    return extracted.takeIf { it.isNotEmpty() }
                }
            }
            return null
        }

        private fun isGoogleSearchHost(host: String): Boolean {
            val cleanHost = host.removePrefix("www.")
            if (!cleanHost.startsWith("google.")) return false
            val tldPart = cleanHost.removePrefix("google.")
            if (tldPart.isEmpty()) return false
            val labels = tldPart.split('.')
            if (labels.any { it.isEmpty() || !it.all(Char::isLetter) }) return false
            return when (labels.size) {
                1 -> labels[0].length in 2..6
                2 -> labels[0] in GOOGLE_SECOND_LEVEL_TLDS && labels[1].length in 2..3
                else -> false
            }
        }

        private fun normalizeSearchPath(encodedPath: String): String {
            val trimmed = encodedPath.trimEnd('/')
            return if (trimmed.isEmpty()) "/" else trimmed
        }

        private fun extractDecodedQueryParam(url: HttpUrl, targetName: String): String? {
            return extractRawDecodedQueryParam(url, targetName)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }

        private fun extractRawDecodedQueryParam(url: HttpUrl, targetName: String): String? {
            val encodedQuery = url.encodedQuery ?: return null
            for (pair in encodedQuery.split('&')) {
                if (pair.isEmpty()) continue
                val eqIndex = pair.indexOf('=')
                if (eqIndex <= 0) continue
                val rawName = pair.substring(0, eqIndex)
                if (decodeFormUrlComponent(rawName) == targetName) {
                    val decodedValue = decodeFormUrlComponent(pair.substring(eqIndex + 1))
                    if (decodedValue.isNotBlank()) {
                        return decodedValue
                    }
                }
            }
            return null
        }

        private fun decodeFormUrlComponent(raw: String): String {
            if (raw.isEmpty()) return ""
            return try {
                URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
            } catch (_: IllegalArgumentException) {
                val safeRaw = escapeMalformedPercentSequences(raw)
                runCatching {
                    URLDecoder.decode(safeRaw, StandardCharsets.UTF_8.name())
                }.getOrElse {
                    raw.replace('+', ' ')
                }
            }
        }

        private fun escapeMalformedPercentSequences(input: String): String {
            val sb = StringBuilder(input.length + 8)
            var i = 0
            while (i < input.length) {
                val c = input[i]
                if (c == '%') {
                    val hasTwoHex = i + 2 < input.length &&
                        isAsciiHexDigit(input[i + 1]) &&
                        isAsciiHexDigit(input[i + 2])
                    if (hasTwoHex) {
                        sb.append('%')
                    } else {
                        sb.append("%25")
                    }
                } else {
                    sb.append(c)
                }
                i++
            }
            return sb.toString()
        }

        private fun isAsciiHexDigit(c: Char): Boolean {
            return c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
        }
    }
}
