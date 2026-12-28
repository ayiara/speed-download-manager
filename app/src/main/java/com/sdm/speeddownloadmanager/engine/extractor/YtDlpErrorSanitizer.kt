package com.sdm.speeddownloadmanager.engine.extractor

import androidx.annotation.StringRes
import com.sdm.speeddownloadmanager.R
import java.util.Locale

enum class SanitizedExtractorErrorKind {
    LOGIN_REQUIRED,
    PRIVATE_POST,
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
    val canOpenInBrowser: Boolean = true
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

    fun sanitize(error: Throwable): SanitizedExtractorError {
        if (error is ExtractorAccessException) {
            return when (error.kind) {
                ExtractorAccessErrorKind.PRIVATE_POST -> SanitizedExtractorError(
                    kind = SanitizedExtractorErrorKind.PRIVATE_POST,
                    message = "This post is private. Open it in Speed Browser to sign in.",
                    showRetry = false
                )
                ExtractorAccessErrorKind.LOGIN_REQUIRED -> SanitizedExtractorError(
                    kind = SanitizedExtractorErrorKind.LOGIN_REQUIRED,
                    message = "Sign-in is required to view this post. Open it in Speed Browser to sign in.",
                    showRetry = false
                )
                ExtractorAccessErrorKind.UNSUPPORTED_URL -> SanitizedExtractorError(
                    kind = SanitizedExtractorErrorKind.UNSUPPORTED_URL,
                    message = "This link isn't supported for direct extraction. Open it in Speed Browser instead.",
                    showRetry = false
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
        return sanitizeRawMessage(rawJoined)
    }

    fun sanitizeRawMessage(raw: String?): SanitizedExtractorError {
        val text = raw?.trim().orEmpty()
        val lower = text.lowercase(Locale.ROOT)

        // 1. Private post / account
        if (lower.contains("this account is private") ||
            lower.contains("private video") ||
            lower.contains("private post") ||
            lower.contains("followers only") ||
            lower.contains("is private")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.PRIVATE_POST,
                message = "This post is private. Open it in Speed Browser to sign in.",
                showRetry = false
            )
        }

        // 2. Login / sign-in / authentication required
        if (lower.contains("login required") ||
            lower.contains("login_required") ||
            lower.contains("sign in to") ||
            lower.contains("log in to") ||
            lower.contains("use --cookies") ||
            lower.contains("cookies from browser") ||
            lower.contains("authentication") ||
            lower.contains("requested content is not available, rate-limit reached or login required")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.LOGIN_REQUIRED,
                message = "Sign-in is required to access this post. Open it in Speed Browser to sign in.",
                showRetry = false
            )
        }

        // 3. Unsupported URL / no suitable extractor
        if (lower.contains("unsupported url") ||
            lower.contains("no suitable extractor") ||
            lower.contains("is not a valid url")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.UNSUPPORTED_URL,
                message = "This page isn't supported for direct extraction. Open it in Speed Browser instead.",
                showRetry = false
            )
        }

        // 4. No video / media formats found
        if (lower.contains("no video formats found") ||
            lower.contains("there is no video in this post") ||
            lower.contains("no downloadable") ||
            lower.contains("no compatible downloadable")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.NO_MEDIA_FOUND,
                message = "No downloadable media could be extracted automatically. Open the page in Speed Browser instead.",
                showRetry = false
            )
        }

        // 5. Rate limited / HTTP 429
        if (lower.contains("429") ||
            lower.contains("too many requests") ||
            lower.contains("rate-limit") ||
            lower.contains("rate limit")
        ) {
            return SanitizedExtractorError(
                kind = SanitizedExtractorErrorKind.RATE_LIMITED,
                message = "The site temporarily limited requests. Try again in a moment or open in Speed Browser.",
                showRetry = true
            )
        }

        // 6. Network / timeout / DNS / SSL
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
                showRetry = true
            )
        }

        // 7. Generic fallback — never leak raw yt-dlp boilerplate
        return SanitizedExtractorError(
            kind = SanitizedExtractorErrorKind.GENERIC,
            message = "Couldn't load media from this page. Try again or open it in Speed Browser.",
            showRetry = true
        )
    }

    @StringRes
    fun titleResFor(kind: SanitizedExtractorErrorKind): Int = when (kind) {
        SanitizedExtractorErrorKind.LOGIN_REQUIRED -> R.string.extractor_error_login_title
        SanitizedExtractorErrorKind.PRIVATE_POST -> R.string.extractor_error_private_title
        SanitizedExtractorErrorKind.UNSUPPORTED_URL -> R.string.extractor_error_unsupported_title
        SanitizedExtractorErrorKind.NO_MEDIA_FOUND -> R.string.extractor_error_no_media_title
        SanitizedExtractorErrorKind.RATE_LIMITED -> R.string.extractor_error_rate_limited_title
        SanitizedExtractorErrorKind.NETWORK_OR_TIMEOUT -> R.string.extractor_error_network_title
        SanitizedExtractorErrorKind.GENERIC -> R.string.extractor_error_generic_title
    }

    @StringRes
    fun descriptionResFor(kind: SanitizedExtractorErrorKind): Int = when (kind) {
        SanitizedExtractorErrorKind.LOGIN_REQUIRED -> R.string.extractor_error_login_desc
        SanitizedExtractorErrorKind.PRIVATE_POST -> R.string.extractor_error_private_desc
        SanitizedExtractorErrorKind.UNSUPPORTED_URL -> R.string.extractor_error_unsupported_desc
        SanitizedExtractorErrorKind.NO_MEDIA_FOUND -> R.string.extractor_error_no_media_desc
        SanitizedExtractorErrorKind.RATE_LIMITED -> R.string.extractor_error_rate_limited_desc
        SanitizedExtractorErrorKind.NETWORK_OR_TIMEOUT -> R.string.extractor_error_network_desc
        SanitizedExtractorErrorKind.GENERIC -> R.string.extractor_error_generic_desc
    }
}
