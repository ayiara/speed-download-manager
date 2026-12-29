package com.sdm.speeddownloadmanager.engine.extractor

import androidx.annotation.StringRes
import com.sdm.speeddownloadmanager.R
import java.util.Locale

enum class SanitizedExtractorErrorKind {
    LOGIN_REQUIRED,
    PRIVATE_POST,
    SENSITIVE_CONTENT,
    UNSUPPORTED_URL,
    NO_MEDIA_FOUND,
    RATE_LIMITED,
    NETWORK_OR_TIMEOUT,
    GENERIC
}

data class SanitizedExtractorError(
    val kind: SanitizedExtractorErrorKind,
    val message: String,
    val showRetry: Boolean,
    val canOpenInBrowser: Boolean = true,
    val platform: String? = null
)

/**
 * Global sanitizer ensuring raw `yt-dlp` technical/developer boilerplate (`github.com/yt-dlp`,
 * `yt-dlp -U`, issue-template instructions, `[Instagram] <id>:`, `Unsupported URL: ...`,
 * exit codes) never reaches user-facing UI state.
 */
object YtDlpErrorSanitizer {

    private val PROCESS_EXIT_PREFIX_REGEX = Regex(
        pattern = """^Process exited with code \d+\s*:\s*""",
        option = RegexOption.IGNORE_CASE
    )
    private val ERROR_PREFIX_REGEX = Regex(
        pattern = """^(?:ERROR|WARNING)\s*:\s*""",
        option = RegexOption.IGNORE_CASE
    )
    private val EXTRACTOR_BRACKET_PREFIX_REGEX = Regex(
        pattern = """^\[[A-Za-z0-9_.:-]+\]\s*[^:\n]{0,80}:\s*""",
        option = RegexOption.IGNORE_CASE
    )
    private val REPORT_ISSUE_TAIL_REGEX = Regex(
        pattern = """[;.\s]*please\s+report\s+this\s+issue\b.*$""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val ISSUE_TEMPLATE_TAIL_REGEX = Regex(
        pattern = """[;.\s]*filling\s+out\s+the\s+appropriate\s+issue\s+template\b.*$""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val UPDATE_YTDLP_TAIL_REGEX = Regex(
        pattern = """[;.\s]*confirm\s+you\s+are\s+on\s+the\s+latest\s+version\b.*$""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val GITHUB_YTDLP_URL_REGEX = Regex(
        pattern = """https?://github\.com/yt-dlp/[^\s,;]+""",
        option = RegexOption.IGNORE_CASE
    )
    private val YTDLP_UPDATE_CMD_REGEX = Regex(
        pattern = """\byt-dlp\s+-U\b""",
        option = RegexOption.IGNORE_CASE
    )
    private val UNSUPPORTED_URL_REGEX = Regex(
        pattern = """unsupported\s+url\s*:\s*\S+""",
        option = RegexOption.IGNORE_CASE
    )

    /**
     * Strips `yt-dlp` developer/bug-report boilerplate from [raw] so no internal tracker links,
     * CLI update prompts, extractor bracket prefixes, or raw `Unsupported URL:` text survive.
     */
    fun stripBoilerplate(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""

        val chosenLine = text
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .lastOrNull()
            .orEmpty()

        var cleaned = chosenLine
        cleaned = PROCESS_EXIT_PREFIX_REGEX.replace(cleaned, "")
        cleaned = ERROR_PREFIX_REGEX.replace(cleaned, "")
        cleaned = EXTRACTOR_BRACKET_PREFIX_REGEX.replace(cleaned, "")
        cleaned = REPORT_ISSUE_TAIL_REGEX.replace(cleaned, "")
        cleaned = ISSUE_TEMPLATE_TAIL_REGEX.replace(cleaned, "")
        cleaned = UPDATE_YTDLP_TAIL_REGEX.replace(cleaned, "")
        cleaned = GITHUB_YTDLP_URL_REGEX.replace(cleaned, "")
        cleaned = YTDLP_UPDATE_CMD_REGEX.replace(cleaned, "")
        cleaned = UNSUPPORTED_URL_REGEX.replace(cleaned, "")
        return cleaned.trim().trimEnd(';', ':', '.', ',')
    }

    fun sanitize(error: Throwable, sourceUrl: String? = null): SanitizedExtractorError {
        if (error is ExtractorAccessException) {
            val resolvedPlatform = SocialPlatformUrlHelper.detectSanitizerPlatform(
                sourceUrl = sourceUrl,
                rawError = error.platform ?: error.message
            )
            return when (error.kind) {
                ExtractorAccessErrorKind.PRIVATE_POST -> SanitizedExtractorError(
                    kind = SanitizedExtractorErrorKind.PRIVATE_POST,
                    message = "This post is private. Open it in Speed Browser to sign in.",
                    showRetry = false,
                    platform = resolvedPlatform
                )
                ExtractorAccessErrorKind.LOGIN_REQUIRED -> SanitizedExtractorError(
                    kind = SanitizedExtractorErrorKind.LOGIN_REQUIRED,
                    message = "Sign-in is required to view this post. Open it in Speed Browser to sign in.",
                    showRetry = false,
                    platform = resolvedPlatform
                )
                ExtractorAccessErrorKind.UNSUPPORTED_URL -> SanitizedExtractorError(
                    kind = SanitizedExtractorErrorKind.UNSUPPORTED_URL,
                    message = "This link isn't supported for direct extraction. Open it in Speed Browser instead.",
                    showRetry = false,
                    platform = resolvedPlatform
                )
            }
        }

        val rawJoined = when (error) {
            is YtDlpExecutionException -> buildString {
                if (error.stderr.isNotBlank()) {
                    append(error.stderr)
                    append('\n')
                }
                append(error.message.orEmpty())
            }
            else -> error.message.orEmpty()
        }
        return sanitizeRawMessage(rawJoined, sourceUrl = sourceUrl)
    }

    fun sanitizeRawMessage(raw: String?, sourceUrl: String? = null): SanitizedExtractorError {
        val text = raw?.trim().orEmpty()
        val lower = text.lowercase(Locale.ROOT)
        val platform = SocialPlatformUrlHelper.detectSanitizerPlatform(sourceUrl, text)

        // 1. Sensitive / NSFW / age-restricted content (e.g. X sensitive media requiring sign-in)
        if (lower.contains("nsfw") ||
            lower.contains("potentially sensitive") ||
            lower.contains("sensitive content") ||
            lower.contains("age-restricted") ||
            lower.contains("age restricted") ||
            lower.contains("adult content")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.SENSITIVE_CONTENT,
                message = "This post contains sensitive content that requires signing in. Open it in Speed Browser to sign in.",
                showRetry = false,
                platform = platform
            )
        }

        // 2. Private / protected / friends-only post or secret board
        if (lower.contains("this account is private") ||
            lower.contains("private video") ||
            lower.contains("private post") ||
            lower.contains("followers only") ||
            lower.contains("friends only") ||
            lower.contains("only visible to friends") ||
            lower.contains("secret board") ||
            lower.contains("protected account") ||
            lower.contains("status is protected") ||
            lower.contains("tweets are protected") ||
            lower.contains("posts are protected") ||
            lower.contains("not authorized to see") ||
            lower.contains("you're unable to view") ||
            lower.contains("is private")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.PRIVATE_POST,
                message = when (platform) {
                    SocialPlatformUrlHelper.PLATFORM_X ->
                        "This post is from a protected X account. Open it in Speed Browser to sign in if you follow them."
                    SocialPlatformUrlHelper.PLATFORM_FACEBOOK ->
                        "This Facebook post or Reel is private or friends-only. Open it in Speed Browser to sign in."
                    SocialPlatformUrlHelper.PLATFORM_PINTEREST ->
                        "This Pin is private or on a secret board. Open it in Speed Browser to sign in."
                    else ->
                        "This post is private. Open it in Speed Browser to sign in."
                },
                showRetry = false,
                platform = platform
            )
        }

        // 3. Login / sign-in / authentication required
        if (lower.contains("login required") ||
            lower.contains("login_required") ||
            lower.contains("must log in") ||
            lower.contains("logged in") ||
            lower.contains("registered users only") ||
            lower.contains("sign in to") ||
            lower.contains("log in to") ||
            lower.contains("use --cookies") ||
            lower.contains("cookies from browser") ||
            lower.contains("authentication") ||
            lower.contains("requested content is not available, rate-limit reached or login required")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.LOGIN_REQUIRED,
                message = when (platform) {
                    SocialPlatformUrlHelper.PLATFORM_FACEBOOK ->
                        "Facebook requires signing in to view this Reel or post. Open it in Speed Browser to sign in."
                    SocialPlatformUrlHelper.PLATFORM_X ->
                        "Sign-in on X is required to view this post. Open it in Speed Browser to sign in."
                    SocialPlatformUrlHelper.PLATFORM_PINTEREST ->
                        "Sign-in on Pinterest is required to access this Pin. Open it in Speed Browser to sign in."
                    else ->
                        "Sign-in is required to access this post. Open it in Speed Browser to sign in."
                },
                showRetry = false,
                platform = platform
            )
        }

        // 4. Rate limited / HTTP 429 / X guest token exhaustion
        if (lower.contains("429") ||
            lower.contains("too many requests") ||
            lower.contains("rate-limit") ||
            lower.contains("rate limit") ||
            lower.contains("guest token") ||
            lower.contains("error(s) while querying api")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.RATE_LIMITED,
                message = if (platform == SocialPlatformUrlHelper.PLATFORM_X) {
                    "X temporarily limited guest requests. Try again shortly or open it in Speed Browser."
                } else {
                    "The site temporarily limited requests. Try again in a moment or open in Speed Browser."
                },
                showRetry = true,
                platform = platform
            )
        }

        // 5. No video / media formats found, or removed/deleted post/pin
        if (lower.contains("no video formats found") ||
            lower.contains("no video could be found") ||
            lower.contains("there is no video in this post") ||
            lower.contains("no downloadable") ||
            lower.contains("no compatible downloadable") ||
            lower.contains("pin not found") ||
            lower.contains("this content isn't available") ||
            lower.contains("content isn't available") ||
            lower.contains("video unavailable") ||
            lower.contains("may have been removed") ||
            lower.contains("broken link") ||
            (platform == SocialPlatformUrlHelper.PLATFORM_PINTEREST &&
                (lower.contains("404") || lower.contains("not found")))
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.NO_MEDIA_FOUND,
                message = when (platform) {
                    SocialPlatformUrlHelper.PLATFORM_X ->
                        "This X post doesn't contain a downloadable photo or video. Open it in Speed Browser to inspect."
                    SocialPlatformUrlHelper.PLATFORM_PINTEREST ->
                        "This Pin was removed or has no downloadable photo or video. Open it in Speed Browser to check."
                    SocialPlatformUrlHelper.PLATFORM_FACEBOOK ->
                        "This Facebook link is unavailable or may have been removed. Try opening it in Speed Browser."
                    else ->
                        "No downloadable media could be extracted automatically. Open the page in Speed Browser instead."
                },
                showRetry = false,
                platform = platform
            )
        }

        // 6. Unsupported URL / no suitable extractor
        if (lower.contains("unsupported url") ||
            lower.contains("no suitable extractor") ||
            lower.contains("is not a valid url")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.UNSUPPORTED_URL,
                message = when (platform) {
                    SocialPlatformUrlHelper.PLATFORM_FACEBOOK ->
                        "This Facebook share link couldn't be read directly. Open it in Speed Browser instead."
                    SocialPlatformUrlHelper.PLATFORM_PINTEREST ->
                        "This Pinterest link doesn't contain a downloadable Pin. Open it in Speed Browser instead."
                    else ->
                        "This page isn't supported for direct extraction. Open it in Speed Browser instead."
                },
                showRetry = false,
                platform = platform
            )
        }

        // 7. Network / timeout / DNS / SSL
        if (lower.contains("timed out") ||
            lower.contains("timeout") ||
            lower.contains("unable to resolve") ||
            lower.contains("unknownhost") ||
            lower.contains("connection reset") ||
            lower.contains("connection refused") ||
            lower.contains("network is unreachable") ||
            lower.contains("ssl")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.NETWORK_OR_TIMEOUT,
                message = "Connection timed out while checking this page. Check your connection and try again.",
                showRetry = true,
                platform = platform
            )
        }

        // 8. Generic fallback — never leak raw yt-dlp boilerplate
        return SanitizedExtractorError(
            kind = SanitizedExtractorErrorKind.GENERIC,
            message = "Couldn't load media from this page. Try again or open it in Speed Browser.",
            showRetry = true,
            platform = platform
        )
    }

    @StringRes
    fun titleResFor(
        kind: SanitizedExtractorErrorKind,
        platform: String? = null
    ): Int {
        when (platform) {
            SocialPlatformUrlHelper.PLATFORM_FACEBOOK -> when (kind) {
                SanitizedExtractorErrorKind.LOGIN_REQUIRED -> return R.string.extractor_error_facebook_login_title
                SanitizedExtractorErrorKind.PRIVATE_POST -> return R.string.extractor_error_facebook_private_title
                SanitizedExtractorErrorKind.NO_MEDIA_FOUND,
                SanitizedExtractorErrorKind.UNSUPPORTED_URL -> return R.string.extractor_error_facebook_unavailable_title
                else -> Unit
            }

            SocialPlatformUrlHelper.PLATFORM_X -> when (kind) {
                SanitizedExtractorErrorKind.PRIVATE_POST -> return R.string.extractor_error_x_protected_title
                SanitizedExtractorErrorKind.SENSITIVE_CONTENT -> return R.string.extractor_error_x_sensitive_title
                SanitizedExtractorErrorKind.LOGIN_REQUIRED -> return R.string.extractor_error_x_login_title
                SanitizedExtractorErrorKind.RATE_LIMITED -> return R.string.extractor_error_x_rate_limited_title
                SanitizedExtractorErrorKind.NO_MEDIA_FOUND -> return R.string.extractor_error_x_no_media_title
                else -> Unit
            }

            SocialPlatformUrlHelper.PLATFORM_PINTEREST -> when (kind) {
                SanitizedExtractorErrorKind.PRIVATE_POST,
                SanitizedExtractorErrorKind.LOGIN_REQUIRED -> return R.string.extractor_error_pinterest_private_title
                SanitizedExtractorErrorKind.NO_MEDIA_FOUND,
                SanitizedExtractorErrorKind.UNSUPPORTED_URL -> return R.string.extractor_error_pinterest_no_media_title
                else -> Unit
            }
        }

        return when (kind) {
            SanitizedExtractorErrorKind.LOGIN_REQUIRED -> R.string.extractor_error_login_title
            SanitizedExtractorErrorKind.PRIVATE_POST -> R.string.extractor_error_private_title
            SanitizedExtractorErrorKind.SENSITIVE_CONTENT -> R.string.extractor_error_x_sensitive_title
            SanitizedExtractorErrorKind.UNSUPPORTED_URL -> R.string.extractor_error_unsupported_title
            SanitizedExtractorErrorKind.NO_MEDIA_FOUND -> R.string.extractor_error_no_media_title
            SanitizedExtractorErrorKind.RATE_LIMITED -> R.string.extractor_error_rate_limited_title
            SanitizedExtractorErrorKind.NETWORK_OR_TIMEOUT -> R.string.extractor_error_network_title
            SanitizedExtractorErrorKind.GENERIC -> R.string.extractor_error_generic_title
        }
    }

    @StringRes
    fun descriptionResFor(
        kind: SanitizedExtractorErrorKind,
        platform: String? = null
    ): Int {
        when (platform) {
            SocialPlatformUrlHelper.PLATFORM_FACEBOOK -> when (kind) {
                SanitizedExtractorErrorKind.LOGIN_REQUIRED -> return R.string.extractor_error_facebook_login_desc
                SanitizedExtractorErrorKind.PRIVATE_POST -> return R.string.extractor_error_facebook_private_desc
                SanitizedExtractorErrorKind.NO_MEDIA_FOUND,
                SanitizedExtractorErrorKind.UNSUPPORTED_URL -> return R.string.extractor_error_facebook_unavailable_desc
                else -> Unit
            }

            SocialPlatformUrlHelper.PLATFORM_X -> when (kind) {
                SanitizedExtractorErrorKind.PRIVATE_POST -> return R.string.extractor_error_x_protected_desc
                SanitizedExtractorErrorKind.SENSITIVE_CONTENT -> return R.string.extractor_error_x_sensitive_desc
                SanitizedExtractorErrorKind.LOGIN_REQUIRED -> return R.string.extractor_error_x_login_desc
                SanitizedExtractorErrorKind.RATE_LIMITED -> return R.string.extractor_error_x_rate_limited_desc
                SanitizedExtractorErrorKind.NO_MEDIA_FOUND -> return R.string.extractor_error_x_no_media_desc
                else -> Unit
            }

            SocialPlatformUrlHelper.PLATFORM_PINTEREST -> when (kind) {
                SanitizedExtractorErrorKind.PRIVATE_POST,
                SanitizedExtractorErrorKind.LOGIN_REQUIRED -> return R.string.extractor_error_pinterest_private_desc
                SanitizedExtractorErrorKind.NO_MEDIA_FOUND,
                SanitizedExtractorErrorKind.UNSUPPORTED_URL -> return R.string.extractor_error_pinterest_no_media_desc
                else -> Unit
            }
        }

        return when (kind) {
            SanitizedExtractorErrorKind.LOGIN_REQUIRED -> R.string.extractor_error_login_desc
            SanitizedExtractorErrorKind.PRIVATE_POST -> R.string.extractor_error_private_desc
            SanitizedExtractorErrorKind.SENSITIVE_CONTENT -> R.string.extractor_error_x_sensitive_desc
            SanitizedExtractorErrorKind.UNSUPPORTED_URL -> R.string.extractor_error_unsupported_desc
            SanitizedExtractorErrorKind.NO_MEDIA_FOUND -> R.string.extractor_error_no_media_desc
            SanitizedExtractorErrorKind.RATE_LIMITED -> R.string.extractor_error_rate_limited_desc
            SanitizedExtractorErrorKind.NETWORK_OR_TIMEOUT -> R.string.extractor_error_network_desc
            SanitizedExtractorErrorKind.GENERIC -> R.string.extractor_error_generic_desc
        }
    }
}
