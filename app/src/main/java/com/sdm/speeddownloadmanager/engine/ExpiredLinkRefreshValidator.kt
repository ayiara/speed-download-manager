package com.sdm.speeddownloadmanager.engine

import com.sdm.speeddownloadmanager.engine.extractor.SocialPlatformUrlHelper
import com.sdm.speeddownloadmanager.util.ShareIntentParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Centralized detector for expired signed download links (HTTP 401, 403, 410).
 */
object ExpiredLinkDetector {

    private val EXPIRED_STATUS_REGEX = Regex(
        pattern = """\b(?:http|status|code|error)\s*[:=#]?\s*(?:401|403|410)\b|\b401\s+unauthorized\b|\b403\s+forbidden\b|\b410\s+gone\b""",
        option = RegexOption.IGNORE_CASE
    )

    fun isExpiredHttpStatus(statusCode: Int?): Boolean =
        statusCode == 401 || statusCode == 403 || statusCode == 410

    fun isExpiredError(error: Throwable?): Boolean {
        var current = error
        var depth = 0
        while (current != null && depth < 5) {
            if (current is NonRetryableDownloadException && isExpiredHttpStatus(current.httpStatusCode)) {
                return true
            }
            if (isExpiredErrorMessage(current.message)) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    fun isExpiredErrorMessage(rawMessage: String?): Boolean {
        val text = rawMessage?.trim().orEmpty()
        if (text.isEmpty()) return false
        if (EXPIRED_STATUS_REGEX.containsMatchIn(text)) return true
        val lower = text.lowercase()
        return lower.contains("link expired") ||
            lower.contains("token expired") ||
            lower.contains("access denied") ||
            lower.contains("kedaluwarsa") ||
            lower.contains("http 410") ||
            lower.contains("410 gone")
    }
}

enum class RefreshIncompatibleReason {
    CONTENT_LENGTH_MISMATCH,
    RANGE_NOT_SUPPORTED
}

sealed interface RefreshUrlProbeOutcome {
    data class SafeToResume(
        val resolvedUrl: String,
        val contentLength: Long,
        val supportsRange: Boolean,
        val eTag: String? = null,
        val lastModified: String? = null
    ) : RefreshUrlProbeOutcome

    data class RequiresRestartConfirmation(
        val resolvedUrl: String,
        val reason: RefreshIncompatibleReason,
        val previousTotalBytes: Long,
        val probedContentLength: Long,
        val supportsRange: Boolean
    ) : RefreshUrlProbeOutcome

    data class SecurityBlocked(
        val url: String
    ) : RefreshUrlProbeOutcome

    data class ProbeFailed(
        val httpStatusCode: Int?,
        val message: String
    ) : RefreshUrlProbeOutcome
}

/**
 * Safely probes a replacement download URL (`HEAD` with `Range: bytes=0-0` fallback) before
 * swapping it onto a partially downloaded task, preventing file corruption when the new URL
 * points to a differently sized file or a server that does not support byte ranges.
 */
object ExpiredLinkRefreshValidator {

    /**
     * Enforces SDM's `http://`/`https://` + SSRF safety policy (blocking loopback, RFC1918
     * private ranges, link-local metadata endpoints, credentials-in-URL, etc.).
     */
    fun isSafeRefreshUrl(url: String, allowLocalTestUrls: Boolean = false): Boolean {
        val trimmed = url.trim()
        if (!ShareIntentParser.isValidHttpUrl(trimmed)) return false
        if (allowLocalTestUrls) return true
        return SocialPlatformUrlHelper.isSafeExternalHttpUrl(trimmed)
    }

    /**
     * Pure compatibility decision between an existing partially-downloaded task and the probed
     * metadata of a candidate replacement URL.
     */
    fun evaluateProbeCompatibility(
        previousTotalBytes: Long,
        downloadedBytes: Long,
        probedContentLength: Long,
        supportsRange: Boolean,
        resolvedUrl: String,
        eTag: String? = null,
        lastModified: String? = null
    ): RefreshUrlProbeOutcome {
        if (downloadedBytes <= 0L) {
            return RefreshUrlProbeOutcome.SafeToResume(
                resolvedUrl = resolvedUrl,
                contentLength = probedContentLength,
                supportsRange = supportsRange,
                eTag = eTag,
                lastModified = lastModified
            )
        }

        if (!supportsRange) {
            return RefreshUrlProbeOutcome.RequiresRestartConfirmation(
                resolvedUrl = resolvedUrl,
                reason = RefreshIncompatibleReason.RANGE_NOT_SUPPORTED,
                previousTotalBytes = previousTotalBytes,
                probedContentLength = probedContentLength,
                supportsRange = false
            )
        }

        if (previousTotalBytes > 0L && probedContentLength > 0L && previousTotalBytes != probedContentLength) {
            return RefreshUrlProbeOutcome.RequiresRestartConfirmation(
                resolvedUrl = resolvedUrl,
                reason = RefreshIncompatibleReason.CONTENT_LENGTH_MISMATCH,
                previousTotalBytes = previousTotalBytes,
                probedContentLength = probedContentLength,
                supportsRange = true
            )
        }

        return RefreshUrlProbeOutcome.SafeToResume(
            resolvedUrl = resolvedUrl,
            contentLength = probedContentLength,
            supportsRange = true,
            eTag = eTag,
            lastModified = lastModified
        )
    }

    /**
     * Probes [candidateUrl] via `HEAD` (and falls back to `GET` with `Range: bytes=0-0` if `HEAD`
     * is rejected or omits Range/Length metadata) to verify safe resume compatibility.
     */
    suspend fun probeCandidateUrl(
        client: OkHttpClient,
        candidateUrl: String,
        previousTotalBytes: Long,
        downloadedBytes: Long,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeaders: Map<String, String> = emptyMap(),
        allowLocalTestUrls: Boolean = false
    ): RefreshUrlProbeOutcome = withContext(Dispatchers.IO) {
        val trimmed = candidateUrl.trim()
        if (!isSafeRefreshUrl(trimmed, allowLocalTestUrls = allowLocalTestUrls)) {
            return@withContext RefreshUrlProbeOutcome.SecurityBlocked(trimmed)
        }

        val headResult = runProbeRequest(
            client = client,
            url = trimmed,
            useRangeGet = false,
            cookie = cookie,
            referer = referer,
            userAgent = userAgent,
            customHeaders = customHeaders,
            allowLocalTestUrls = allowLocalTestUrls
        )

        val headProbe = when (headResult) {
            is RawProbeResult.SecurityBlocked ->
                return@withContext RefreshUrlProbeOutcome.SecurityBlocked(headResult.url)
            is RawProbeResult.NetworkError ->
                return@withContext RefreshUrlProbeOutcome.ProbeFailed(null, headResult.message)
            is RawProbeResult.HttpResponse -> headResult
        }

        val needsRangeGetFallback = when (headProbe.statusCode) {
            403, 405, 501 -> true
            in 200..299 -> !headProbe.supportsRange || headProbe.contentLength <= 0L
            else -> false
        }

        val finalProbe = if (needsRangeGetFallback) {
            when (
                val rangeResult = runProbeRequest(
                    client = client,
                    url = headProbe.resolvedUrl,
                    useRangeGet = true,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = customHeaders,
                    allowLocalTestUrls = allowLocalTestUrls
                )
            ) {
                is RawProbeResult.SecurityBlocked ->
                    return@withContext RefreshUrlProbeOutcome.SecurityBlocked(rangeResult.url)
                is RawProbeResult.NetworkError -> {
                    if (headProbe.statusCode in 200..299) {
                        headProbe
                    } else {
                        return@withContext RefreshUrlProbeOutcome.ProbeFailed(null, rangeResult.message)
                    }
                }
                is RawProbeResult.HttpResponse -> {
                    if (rangeResult.statusCode in 200..299 || rangeResult.statusCode == 206) {
                        rangeResult
                    } else if (headProbe.statusCode in 200..299) {
                        headProbe
                    } else {
                        rangeResult
                    }
                }
            }
        } else {
            headProbe
        }

        if (finalProbe.statusCode !in 200..299 && finalProbe.statusCode != 206) {
            return@withContext RefreshUrlProbeOutcome.ProbeFailed(
                httpStatusCode = finalProbe.statusCode,
                message = "HTTP ${finalProbe.statusCode}"
            )
        }

        evaluateProbeCompatibility(
            previousTotalBytes = previousTotalBytes,
            downloadedBytes = downloadedBytes,
            probedContentLength = finalProbe.contentLength,
            supportsRange = finalProbe.supportsRange,
            resolvedUrl = finalProbe.resolvedUrl,
            eTag = finalProbe.eTag,
            lastModified = finalProbe.lastModified
        )
    }

    private sealed interface RawProbeResult {
        data class HttpResponse(
            val statusCode: Int,
            val resolvedUrl: String,
            val contentLength: Long,
            val supportsRange: Boolean,
            val eTag: String?,
            val lastModified: String?
        ) : RawProbeResult

        data class SecurityBlocked(val url: String) : RawProbeResult
        data class NetworkError(val message: String) : RawProbeResult
    }

    private fun runProbeRequest(
        client: OkHttpClient,
        url: String,
        useRangeGet: Boolean,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String>,
        allowLocalTestUrls: Boolean
    ): RawProbeResult {
        val builder = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")

        for ((key, value) in customHeaders) {
            val cleanKey = key.trim()
            val cleanValue = value.trim()
            if (cleanKey.isNotEmpty() && cleanValue.isNotEmpty() &&
                !cleanKey.equals("Range", ignoreCase = true)
            ) {
                builder.header(cleanKey, cleanValue)
            }
        }
        cookie?.trim()?.takeIf { it.isNotEmpty() }?.let { builder.header("Cookie", it) }
        referer?.trim()?.takeIf { it.isNotEmpty() }?.let { builder.header("Referer", it) }
        userAgent?.trim()?.takeIf { it.isNotEmpty() }?.let { builder.header("User-Agent", it) }

        if (useRangeGet) {
            builder.get().header("Range", "bytes=0-0")
        } else {
            builder.head()
        }

        return try {
            client.newCall(builder.build()).execute().use { response ->
                val finalUrl = response.request.url.toString()
                if (!isSafeRefreshUrl(finalUrl, allowLocalTestUrls = allowLocalTestUrls)) {
                    return RawProbeResult.SecurityBlocked(finalUrl)
                }
                val code = response.code
                val acceptRanges = response.header("Accept-Ranges").orEmpty()
                val contentRange = response.header("Content-Range")
                val supportsRange = code == 206 || acceptRanges.contains("bytes", ignoreCase = true)
                val totalLength = when {
                    code == 206 -> parseTotalFromContentRange(contentRange)
                    else -> response.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                }
                RawProbeResult.HttpResponse(
                    statusCode = code,
                    resolvedUrl = finalUrl,
                    contentLength = totalLength,
                    supportsRange = supportsRange,
                    eTag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() },
                    lastModified = response.header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
                )
            }
        } catch (e: IOException) {
            RawProbeResult.NetworkError(e.message ?: "Network error while probing URL")
        } catch (e: IllegalArgumentException) {
            RawProbeResult.SecurityBlocked(url)
        }
    }

    internal fun parseTotalFromContentRange(contentRange: String?): Long {
        if (contentRange.isNullOrBlank()) return -1L
        val totalPart = contentRange.substringAfter('/', "").trim()
        if (totalPart.isEmpty() || totalPart == "*") return -1L
        return totalPart.toLongOrNull() ?: -1L
    }
}
