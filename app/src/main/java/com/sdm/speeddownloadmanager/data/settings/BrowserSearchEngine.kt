package com.sdm.speeddownloadmanager.data.settings

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder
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
    }
}
