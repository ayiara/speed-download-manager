package com.sdm.speeddownloadmanager.engine.extractor

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import kotlin.math.PI

/**
 * Isolated URL classification, ID extraction, and SSRF-safe redirect validation helpers for
 * **Pinterest**, **Facebook Reels/Share**, and **X (Twitter)**.
 *
 * Strictly scoped to these three platforms so TikTok, Instagram, and YouTube routing, cookies,
 * headers, and fallbacks remain completely untouched.
 */
object SocialPlatformUrlHelper {

    const val PLATFORM_FACEBOOK = "facebook"
    const val PLATFORM_X = "x"
    const val PLATFORM_PINTEREST = "pinterest"

    private val FACEBOOK_DOMAINS = setOf(
        "facebook.com",
        "fb.com",
        "fb.watch"
    )

    private val X_DOMAINS = setOf(
        "x.com",
        "twitter.com",
        "fxtwitter.com",
        "vxtwitter.com"
    )

    private val PINTEREST_PIN_ID_REGEX = Regex(
        pattern = """/pin/(?:[^/?#]*--)?(\d{6,25})(?:/|$|\?|#)""",
        option = RegexOption.IGNORE_CASE
    )

    private val X_STATUS_REGEX = Regex(
        pattern = """/(?:([^/?#]+)/status(?:es)?|i/web/status)/(\d{5,25})(?:/|$|\?|#)""",
        option = RegexOption.IGNORE_CASE
    )

    private val BLOCKED_HOST_SUFFIXES = listOf(
        ".local",
        ".internal",
        ".localhost",
        ".home.arpa",
        ".lan"
    )

    fun isPinterestUrl(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return ExtractorUrlRouter.isPinterestHost(host)
    }

    fun isPinterestShortLink(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return host == "pin.it" || host == "www.pin.it"
    }

    fun isPinterestPinUrl(url: String): Boolean {
        if (!isPinterestUrl(url)) return false
        if (isPinterestShortLink(url)) return true
        return extractPinterestPinId(url) != null ||
            pathSegments(url).any { it == "pin" }
    }

    fun extractPinterestPinId(url: String): String? {
        val path = pathOf(url)
        return PINTEREST_PIN_ID_REGEX.find(path)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    fun isFacebookUrl(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return hostMatchesAny(host, FACEBOOK_DOMAINS)
    }

    /**
     * Returns `true` for Facebook short/share links (`fb.watch/...`, `facebook.com/share/r/...`,
     * `facebook.com/share/v/...`, `facebook.com/share/p/...`) that redirect to canonical Reel,
     * Watch, or Post URLs.
     */
    fun isFacebookShareLink(url: String): Boolean {
        val host = hostOf(url) ?: return false
        if (host == "fb.watch" || host.endsWith(".fb.watch")) return true
        if (!hostMatchesAny(host, FACEBOOK_DOMAINS)) return false
        val segments = pathSegments(url)
        return segments.size >= 2 &&
            segments[0] == "share" &&
            segments[1] in setOf("r", "v", "p")
    }

    fun isXUrl(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return hostMatchesAny(host, X_DOMAINS)
    }

    fun isXStatusUrl(url: String): Boolean {
        if (!isXUrl(url)) return false
        return extractXTweetId(url) != null
    }

    fun extractXTweetId(url: String): String? {
        val path = pathOf(url)
        return X_STATUS_REGEX.find(path)?.groupValues?.getOrNull(2)?.takeIf { it.isNotBlank() }
    }

    fun extractXHandle(url: String): String? {
        val path = pathOf(url)
        val handle = X_STATUS_REGEX.find(path)?.groupValues?.getOrNull(1)?.trim()
        return handle?.takeIf {
            it.isNotEmpty() && !it.equals("i", ignoreCase = true) && !it.equals("intent", ignoreCase = true)
        }
    }

    /**
     * Identifies whether a failure context belongs to Facebook, X (Twitter), or Pinterest
     * using either [sourceUrl] or raw extractor stderr markers. Returns `null` for TikTok,
     * Instagram, YouTube, or unknown platforms so existing generic/TikTok/IG/YT error flows
     * stay completely untouched.
     */
    fun detectSanitizerPlatform(sourceUrl: String?, rawError: String? = null): String? {
        val cleanUrl = sourceUrl?.trim().orEmpty()
        if (cleanUrl.isNotEmpty()) {
            when {
                isFacebookUrl(cleanUrl) -> return PLATFORM_FACEBOOK
                isXUrl(cleanUrl) || hostOf(cleanUrl) == "t.co" -> return PLATFORM_X
                isPinterestUrl(cleanUrl) -> return PLATFORM_PINTEREST
            }
        }
        val lower = rawError?.lowercase(Locale.ROOT).orEmpty()
        if (lower.isEmpty()) return null
        return when {
            lower.contains("[facebook") || lower.contains("facebook.com") || lower.contains("fb.watch") ->
                PLATFORM_FACEBOOK
            lower.contains("[twitter") || lower.contains("twitter.com") || lower.contains("x.com/") ->
                PLATFORM_X
            lower.contains("[pinterest") || lower.contains("pinterest.") || lower.contains("pin.it/") ->
                PLATFORM_PINTEREST
            else -> null
        }
    }

    /**
     * Pure-Kotlin SSRF safety check for external HTTP/HTTPS URLs: rejects non-HTTP schemes,
     * localhost/internal hostnames, and literal loopback/private/link-local/CGNAT/ULA IPs.
     */
    fun isSafeExternalHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val host = uri.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT) ?: return false
        if (host.isEmpty()) return false
        if (host == "localhost" || BLOCKED_HOST_SUFFIXES.any { host.endsWith(it) }) {
            return false
        }
        val bareHost = host.removePrefix("[").removeSuffix("]")
        if (isLiteralIpAddress(bareHost)) {
            val addr = runCatching { InetAddress.getByName(bareHost) }.getOrNull() ?: return false
            return isPublicAddress(addr)
        }
        if ('.' !in bareHost) return false
        return true
    }

    /**
     * Validates that a resolved redirect target stays both SSRF-safe AND pinned to the same
     * platform family as [sourceUrl] (preventing open-redirect SSRF to arbitrary hosts).
     */
    fun isAllowedRedirectTarget(sourceUrl: String, targetUrl: String): Boolean {
        if (!isSafeExternalHttpUrl(targetUrl)) return false
        return when {
            isPinterestShortLink(sourceUrl) -> isPinterestUrl(targetUrl)
            isFacebookShareLink(sourceUrl) -> isFacebookUrl(targetUrl)
            else -> false
        }
    }

    /**
     * Resolves DNS for [url] and ensures every returned IP address is a public routable address
     * (blocks DNS rebinding to loopback, RFC1918, link-local, or IPv6 ULA/loopback).
     */
    fun resolveAndValidatePublicUrl(url: String): Boolean {
        if (!isSafeExternalHttpUrl(url)) return false
        val host = hostOf(url) ?: return false
        val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return false
        if (addresses.isEmpty()) return false
        return addresses.all(::isPublicAddress)
    }

    internal fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        if (address is Inet4Address) {
            val bytes = address.address
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 127.0.0.0/8, 169.254.0.0/16, 192.0.0.0/24, 198.18.0.0/15
            if (b0 == 0 || b0 == 127) return false
            if (b0 == 100 && b1 in 64..127) return false
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false
        } else if (address is Inet6Address) {
            val bytes = address.address
            val firstByte = bytes[0].toInt() and 0xFF
            // Unique Local Address fc00::/7
            if ((firstByte and 0xFE) == 0xFC) return false
        }
        return true
    }

    /**
     * Builds the public X syndication tweet-result JSON endpoint URL for a public tweet ID.
     */
    fun buildXSyndicationTweetUrl(tweetId: String): String {
        val cleanId = tweetId.trim()
        val token = computeXSyndicationToken(cleanId)
        return "https://cdn.syndication.twimg.com/tweet-result?id=$cleanId&lang=en&token=$token"
    }

    /**
     * Builds the public FxTwitter JSON API URL for a public tweet ID (with optional handle).
     * Used as fallback when X's unauthenticated syndication endpoint returns HTTP 403/404.
     */
    fun buildXFxTwitterApiUrl(tweetId: String, handle: String? = null): String {
        val cleanId = tweetId.trim().filter(Char::isDigit)
        val cleanHandle = sanitizeXHandle(handle)
        return if (cleanHandle != null) {
            "https://api.fxtwitter.com/$cleanHandle/status/$cleanId"
        } else {
            "https://api.fxtwitter.com/status/$cleanId"
        }
    }

    /**
     * Builds the public VxTwitter JSON API URL for a public tweet ID (with optional handle).
     * Used as secondary JSON fallback when both syndication and FxTwitter fail.
     */
    fun buildXVxTwitterApiUrl(tweetId: String, handle: String? = null): String {
        val cleanId = tweetId.trim().filter(Char::isDigit)
        val cleanHandle = sanitizeXHandle(handle) ?: "Twitter"
        return "https://api.vxtwitter.com/$cleanHandle/status/$cleanId"
    }

    private fun sanitizeXHandle(handle: String?): String? {
        val trimmed = handle?.trim()?.removePrefix("@").orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 30) return null
        return trimmed.takeIf { s -> s.all { it.isLetterOrDigit() || it == '_' } }
    }

    /**
     * Deterministic token matching X's public embed syndication widget:
     * `((Number(id) / 1e15) * Math.PI).toString(36).replace(/(0+|\.)/g, '')`.
     */
    internal fun computeXSyndicationToken(tweetId: String): String {
        val numeric = tweetId.trim().toDoubleOrNull() ?: return "1"
        val value = (numeric / 1e15) * PI
        if (!value.isFinite() || value <= 0.0) return "1"
        val base36 = positiveDoubleToBase36(value)
        return base36.replace(".", "").replace("0", "").ifEmpty { "1" }
    }

    private fun positiveDoubleToBase36(value: Double): String {
        val alphabet = "0123456789abcdefghijklmnopqrstuvwxyz"
        val intPart = value.toLong()
        var frac = value - intPart.toDouble()
        val sb = StringBuilder()
        sb.append(intPart.toString(36))
        if (frac > 0.0) {
            sb.append('.')
            repeat(12) {
                frac *= 36.0
                val digit = frac.toInt().coerceIn(0, 35)
                sb.append(alphabet[digit])
                frac -= digit.toDouble()
                if (frac <= 1e-12) return sb.toString()
            }
        }
        return sb.toString()
    }

    private fun isLiteralIpAddress(bareHost: String): Boolean {
        if (':' in bareHost) return true
        val parts = bareHost.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit)
        }
    }

    private fun hostMatchesAny(host: String, domains: Set<String>): Boolean {
        if (host.isEmpty()) return false
        return domains.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    internal fun hostOf(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val uriHost = runCatching { URI(trimmed).host }.getOrNull()
        if (!uriHost.isNullOrBlank()) {
            return uriHost.trim().trimEnd('.').lowercase(Locale.ROOT)
        }
        val withoutScheme = trimmed.substringAfter("://", trimmed)
        val authority = withoutScheme.substringBefore('#')
            .substringBefore('?')
            .substringBefore('/')
            .substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            authority.substringAfter('[').substringBefore(']')
        } else {
            authority.substringBefore(':')
        }.trim().trimEnd('.').lowercase(Locale.ROOT)
        return host.takeIf { it.isNotEmpty() }
    }

    private fun pathOf(url: String): String {
        val trimmed = url.trim()
        val uriPath = runCatching { URI(trimmed).rawPath }.getOrNull()
        if (!uriPath.isNullOrEmpty()) return uriPath
        val withoutScheme = trimmed.substringAfter("://", trimmed)
        val beforeQuery = withoutScheme.substringBefore('#').substringBefore('?')
        return if ('/' in beforeQuery) "/" + beforeQuery.substringAfter('/') else ""
    }

    private fun pathSegments(url: String): List<String> =
        pathOf(url)
            .split('/')
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toList()
}
