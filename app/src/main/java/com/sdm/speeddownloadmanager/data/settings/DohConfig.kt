package com.sdm.speeddownloadmanager.data.settings

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Built-in DNS-over-HTTPS (RFC 8484) provider presets.
 */
enum class DohMode(
    val endpointUrl: String?,
    val bootstrapIps: List<String>
) {
    OFF(
        endpointUrl = null,
        bootstrapIps = emptyList()
    ),
    CLOUDFLARE(
        endpointUrl = "https://cloudflare-dns.com/dns-query",
        bootstrapIps = listOf("1.1.1.1", "1.0.0.1")
    ),
    GOOGLE(
        endpointUrl = "https://dns.google/dns-query",
        bootstrapIps = listOf("8.8.8.8", "8.8.4.4")
    ),
    ADGUARD(
        endpointUrl = "https://dns.adguard-dns.com/dns-query",
        bootstrapIps = listOf("94.140.14.14", "94.140.15.15")
    ),
    QUAD9(
        endpointUrl = "https://dns.quad9.net/dns-query",
        bootstrapIps = listOf("9.9.9.9", "149.112.112.112")
    ),
    CUSTOM(
        endpointUrl = null,
        bootstrapIps = emptyList()
    );

    val endpointHost: String?
        get() = endpointUrl?.toHttpUrlOrNull()?.host
}

data class DohConfig(
    val mode: DohMode = DohMode.OFF,
    val customUrl: String = ""
) {
    val isEnabled: Boolean
        get() = mode != DohMode.OFF

    val normalizedCustomUrl: String
        get() = customUrl.trim()

    val effectiveEndpointUrl: String?
        get() = when (mode) {
            DohMode.OFF -> null
            DohMode.CUSTOM -> normalizedCustomUrl.takeIf { isValidCustomDohUrl(it) }
            else -> mode.endpointUrl
        }

    val isValid: Boolean
        get() = mode != DohMode.CUSTOM || isValidCustomDohUrl(customUrl)

    val bootstrapIps: List<String>
        get() = mode.bootstrapIps

    fun sanitizedForStorage(): DohConfig {
        return DohConfig(
            mode = mode,
            customUrl = normalizedCustomUrl
        )
    }

    companion object {
        const val MAX_URL_LENGTH = 512

        /**
         * Strictly validates a user-entered Custom DoH endpoint URL:
         * - Must be a valid `https://` URL (no `http://` or other schemes)
         * - Must contain no whitespace, control characters, userinfo, or fragments
         * - Must have a valid FQDN or IP literal host
         */
        fun isValidCustomDohUrl(rawUrl: String): Boolean {
            if (rawUrl.any { it == '\r' || it == '\n' || it == '\u0000' || it.code < 0x20 || it == '\u007F' }) {
                return false
            }
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH) return false
            if (trimmed.any { it.isWhitespace() }) return false
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false

            val parsed = trimmed.toHttpUrlOrNull() ?: return false
            if (!parsed.isHttps || parsed.scheme != "https") return false
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
            if (parsed.fragment != null) return false

            val host = parsed.host
            if (host.isBlank() || host.length > 253) return false
            if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return false
            // Require either a dotted domain/IPv4 or colon-delimited IPv6 literal
            if (!host.contains('.') && !host.contains(':')) return false

            return true
        }
    }
}
