package com.sdm.speeddownloadmanager.ui

import android.content.Context
import androidx.annotation.StringRes
import com.sdm.speeddownloadmanager.R

enum class DownloadErrorCategory {
    TIMEOUT,
    DNS_OR_NETWORK,
    AUTH_OR_EXPIRED,
    /** The CDN edge itself refuses this device/network (e.g. Akamai `TCP_DENIED`).
     *  Refreshing the link will not help - the block is per network. */
    CDN_BLOCKED,
    NOT_FOUND,
    RANGE_REJECTED,
    RATE_LIMITED,
    SERVER_ERROR,
    INSUFFICIENT_STORAGE,
    HTML_RESPONSE,
    SSL_OR_SECURITY,
    UNKNOWN
}

data class FormattedDownloadError(
    val category: DownloadErrorCategory,
    val userMessage: String,
    val technicalDetails: String?
)

/**
 * Translates raw download engine, OkHttp, and socket exception messages into concise,
 * localized `[What happened] + [How to fix]` copy without exposing raw IP addresses,
 * ephemeral ports, or internal chunk retry traces in default UI surfaces.
 */
object DownloadErrorFormatter {

    private val HTTP_416_REGEX = Regex(
        pattern = """\b(?:http|status|code|error)\s*[:=#]?\s*416\b|range\s+not\s+satisfiable""",
        option = RegexOption.IGNORE_CASE
    )
    private val HTTP_401_403_410_REGEX = Regex(
        pattern = """\b(?:http|status|code|error)\s*[:=#]?\s*(?:401|403|410)\b|\b401\s+unauthorized\b|\b403\s+forbidden\b|\b410\s+gone\b""",
        option = RegexOption.IGNORE_CASE
    )
    private val HTTP_404_REGEX = Regex(
        pattern = """\b(?:http|status|code|error)\s*[:=#]?\s*404\b|\b404\s+not\s+found\b""",
        option = RegexOption.IGNORE_CASE
    )
    private val HTTP_429_REGEX = Regex(
        pattern = """\b(?:http|status|code|error)\s*[:=#]?\s*429\b|too\s+many\s+requests|rate[- ]?limit""",
        option = RegexOption.IGNORE_CASE
    )
    private val HTTP_5XX_REGEX = Regex(
        pattern = """\b(?:http|status|code|error)\s*[:=#]?\s*5\d\d\b|\b50[0234]\s+(?:internal\s+server|bad\s+gateway|service\s+unavailable|gateway\s+timeout)\b""",
        option = RegexOption.IGNORE_CASE
    )
    private val TIMEOUT_DURATION_REGEX = Regex(
        pattern = """after\s+\d+\s*ms\b""",
        option = RegexOption.IGNORE_CASE
    )

    fun classify(rawError: String?): DownloadErrorCategory {
        val text = rawError?.trim().orEmpty()
        if (text.isEmpty()) return DownloadErrorCategory.UNKNOWN

        val lower = text.lowercase()

        // 1. Device storage exhaustion
        if (
            lower.contains("enospc") ||
            lower.contains("no space") ||
            lower.contains("storage is full") ||
            lower.contains("insufficient storage") ||
            lower.contains("disk full") ||
            lower.contains("penyimpanan penuh") ||
            lower.contains("ruang penyimpanan tidak cukup")
        ) {
            return DownloadErrorCategory.INSUFFICIENT_STORAGE
        }

        // 1b. Unexpected HTML web page returned instead of a binary/media file
        if (
            lower.contains("text/html") ||
            lower.contains("returned a web page") ||
            lower.contains("mengembalikan halaman web")
        ) {
            return DownloadErrorCategory.HTML_RESPONSE
        }

        // 2. Specific HTTP status codes (checked before generic network/timeout matchers)
        if (HTTP_416_REGEX.containsMatchIn(text)) {
            return DownloadErrorCategory.RANGE_REJECTED
        }
        // A CDN edge block (e.g. Akamai `TCP_DENIED`) also arrives as HTTP 403, but refreshing
        // the link cannot fix it, so it must be classified before the generic 401/403/410 rule.
        if (isCdnEdgeBlock(lower)) {
            return DownloadErrorCategory.CDN_BLOCKED
        }
        if (
            HTTP_401_403_410_REGEX.containsMatchIn(text) ||
            lower.contains("access denied") ||
            lower.contains("link expired") ||
            lower.contains("token expired") ||
            lower.contains("kedaluwarsa")
        ) {
            return DownloadErrorCategory.AUTH_OR_EXPIRED
        }
        if (HTTP_404_REGEX.containsMatchIn(text)) {
            return DownloadErrorCategory.NOT_FOUND
        }
        if (HTTP_429_REGEX.containsMatchIn(text)) {
            return DownloadErrorCategory.RATE_LIMITED
        }
        if (HTTP_5XX_REGEX.containsMatchIn(text)) {
            return DownloadErrorCategory.SERVER_ERROR
        }

        // 3. Connect / Socket timeout
        if (
            lower.contains("sockettimeoutexception") ||
            lower.contains("timed out") ||
            lower.contains("timeout") ||
            lower.contains("failed to connect") ||
            lower.contains("connectexception") ||
            TIMEOUT_DURATION_REGEX.containsMatchIn(text)
        ) {
            return DownloadErrorCategory.TIMEOUT
        }

        // 4. DNS / unreachable network / dropped socket
        if (
            lower.contains("unknownhostexception") ||
            lower.contains("noroutetohostexception") ||
            lower.contains("network is unreachable") ||
            lower.contains("host is unreachable") ||
            lower.contains("unable to resolve host") ||
            lower.contains("no address associated with hostname") ||
            lower.contains("enetunreach") ||
            lower.contains("ehostunreach") ||
            lower.contains("econnrefused") ||
            lower.contains("econnreset") ||
            lower.contains("connection reset") ||
            lower.contains("connection refused") ||
            lower.contains("software caused connection abort") ||
            lower.contains("broken pipe") ||
            lower.contains("unexpected end of stream")
        ) {
            return DownloadErrorCategory.DNS_OR_NETWORK
        }

        // 5. TLS / certificate errors
        if (
            lower.contains("sslhandshakeexception") ||
            lower.contains("sslpeerunverifiedexception") ||
            lower.contains("certpathvalidatorexception") ||
            lower.contains("certificateexception") ||
            lower.contains("trust anchor")
        ) {
            return DownloadErrorCategory.SSL_OR_SECURITY
        }

        return DownloadErrorCategory.UNKNOWN
    }

    @StringRes
    fun messageResFor(category: DownloadErrorCategory): Int = when (category) {
        DownloadErrorCategory.TIMEOUT -> R.string.download_error_timeout
        DownloadErrorCategory.DNS_OR_NETWORK -> R.string.download_error_network
        DownloadErrorCategory.AUTH_OR_EXPIRED -> R.string.download_error_auth_expired
        DownloadErrorCategory.CDN_BLOCKED -> R.string.download_error_cdn_blocked
        DownloadErrorCategory.NOT_FOUND -> R.string.download_error_not_found
        DownloadErrorCategory.RANGE_REJECTED -> R.string.download_error_range_rejected
        DownloadErrorCategory.RATE_LIMITED -> R.string.download_error_rate_limited
        DownloadErrorCategory.SERVER_ERROR -> R.string.download_error_server
        DownloadErrorCategory.INSUFFICIENT_STORAGE -> R.string.download_error_storage
        DownloadErrorCategory.HTML_RESPONSE -> R.string.download_error_html
        DownloadErrorCategory.SSL_OR_SECURITY -> R.string.download_error_ssl
        DownloadErrorCategory.UNKNOWN -> R.string.download_error_generic
    }

    fun format(context: Context, rawError: String?): FormattedDownloadError {
        val category = classify(rawError)
        return FormattedDownloadError(
            category = category,
            userMessage = context.getString(messageResFor(category)),
            technicalDetails = rawError?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    fun formatUserMessage(context: Context, rawError: String?): String {
        return context.getString(messageResFor(classify(rawError)))
    }

    /**
     * Detects an edge/CDN access-control denial (Akamai `TCP_DENIED`, Cloudflare bot wall, ...):
     * the server answered, but the CDN refuses this device/network regardless of the signed URL.
     *
     * Distinct from [DownloadErrorCategory.AUTH_OR_EXPIRED], which is fixable by refreshing the
     * link. A CDN block is not - retrying or pasting a new link changes nothing, hence a
     * dedicated category with different guidance.
     */
    private fun isCdnEdgeBlock(lower: String): Boolean {
        return lower.contains("tcp_denied") ||
            lower.contains("akamaighost") ||
            lower.contains("akamai-request-id") ||
            lower.contains("cdn-blocked") ||
            lower.contains("errors.edgesuite.net") ||
            (lower.contains("access denied") && lower.contains("reference #")) ||
            lower.contains("cf-mitigated") ||
            (lower.contains("cdn-cache=hit") && lower.contains("type=static"))
    }
}
