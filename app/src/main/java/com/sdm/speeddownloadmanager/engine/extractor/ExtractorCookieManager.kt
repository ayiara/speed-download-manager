package com.sdm.speeddownloadmanager.engine.extractor

import android.content.Context
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.DomainRuleMatcher
import java.io.File
import java.util.Locale

data class ImportedCookieStatus(
    val hasImportedFile: Boolean = false,
    val cookieCount: Int = 0,
    val domainCount: Int = 0,
    val updatedAtMs: Long = 0L
)

data class NetscapeCookieValidation(
    val isValid: Boolean,
    val cookieCount: Int = 0,
    val domainCount: Int = 0,
    val sanitizedContent: String = "",
    val errorReason: String? = null
)

/**
 * Manages:
 * 1. Universal Speed Browser → `yt-dlp` cookie collection for supported platforms and custom domain rules.
 * 2. App-private storage & validation for user-imported Netscape `cookies.txt` files.
 */
class ExtractorCookieManager(
    private val storageDir: File
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, STORAGE_SUBDIR))

    private val importedCookieFile: File
        get() = File(storageDir, IMPORTED_COOKIE_FILE_NAME)

    fun getImportedCookieFileIfPresent(): File? {
        val file = importedCookieFile
        return if (file.exists() && file.isFile && file.length() > 0L) file else null
    }

    fun getImportedStatus(): ImportedCookieStatus {
        val file = getImportedCookieFileIfPresent() ?: return ImportedCookieStatus()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        val parsed = parseAndValidateNetscapeCookies(raw)
        if (!parsed.isValid) return ImportedCookieStatus()
        return ImportedCookieStatus(
            hasImportedFile = true,
            cookieCount = parsed.cookieCount,
            domainCount = parsed.domainCount,
            updatedAtMs = file.lastModified().coerceAtLeast(0L)
        )
    }

    fun importNetscapeCookies(rawContent: String): NetscapeCookieValidation {
        val validation = parseAndValidateNetscapeCookies(rawContent)
        if (!validation.isValid) return validation

        val tmp = File(storageDir, "$IMPORTED_COOKIE_FILE_NAME.tmp")
        return runCatching {
            if (!storageDir.exists()) {
                storageDir.mkdirs()
            }
            tmp.writeText(validation.sanitizedContent, Charsets.UTF_8)
            restrictToOwner(tmp)
            val target = importedCookieFile
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeText(validation.sanitizedContent, Charsets.UTF_8)
                tmp.delete()
            }
            restrictToOwner(target)
            AppLog.d(
                TAG,
                "Imported Netscape cookies.txt (cookies=${validation.cookieCount}, domains=${validation.domainCount})"
            )
            validation
        }.getOrElse { err ->
            runCatching { if (tmp.exists()) tmp.delete() }
            AppLog.w(TAG, "Failed saving imported cookies.txt", err)
            NetscapeCookieValidation(
                isValid = false,
                errorReason = err.message ?: "Failed to save cookie file"
            )
        }
    }

    private fun restrictToOwner(file: File) {
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
    }

    fun clearImportedCookies(): Boolean {
        val file = importedCookieFile
        val deleted = !file.exists() || runCatching { file.delete() }.getOrDefault(false)
        AppLog.d(TAG, "Cleared imported cookies.txt (deleted=$deleted)")
        return deleted
    }

    companion object {
        private const val TAG = "SDM_EXTRACTOR_COOKIES"
        internal const val STORAGE_SUBDIR = "ytdlp_cookies"
        internal const val IMPORTED_COOKIE_FILE_NAME = "user_cookies.txt"
        internal const val MAX_IMPORT_BYTES = 2 * 1024 * 1024 // 2 MB cap

        private val BUILTIN_UNIVERSAL_COOKIE_APEX_DOMAINS = setOf(
            "youtube.com",
            "youtu.be",
            "x.com",
            "twitter.com",
            "facebook.com",
            "fb.watch",
            "reddit.com",
            "redd.it",
            "twitch.tv",
            "vimeo.com",
            "pinterest.com",
            "dailymotion.com",
            "bilibili.com",
            "soundcloud.com"
        )

        /**
         * Returns `true` when [url] belongs to a built-in platform supported by universal
         * Speed Browser → `yt-dlp` cookie sync.
         */
        fun isUniversalSyncPlatform(url: String): Boolean {
            val host = DomainRuleMatcher.extractHost(url) ?: return false
            return BUILTIN_UNIVERSAL_COOKIE_APEX_DOMAINS.any { apex ->
                host == apex || host.endsWith(".$apex")
            }
        }

        /**
         * Canonical HTTPS origin used as the Netscape cookie domain scope for a URL.
         */
        fun canonicalCookieOrigin(url: String): String {
            val host = DomainRuleMatcher.extractHost(url) ?: return url.trim()
            val normalizedApex = when {
                host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com") -> "youtube.com"
                host == "x.com" || host.endsWith(".x.com") -> "x.com"
                host == "twitter.com" || host.endsWith(".twitter.com") -> "twitter.com"
                host == "fb.watch" || host == "facebook.com" || host.endsWith(".facebook.com") -> "facebook.com"
                host == "redd.it" || host == "reddit.com" || host.endsWith(".reddit.com") -> "reddit.com"
                host == "twitch.tv" || host.endsWith(".twitch.tv") -> "twitch.tv"
                host == "vimeo.com" || host.endsWith(".vimeo.com") -> "vimeo.com"
                host == "pinterest.com" || host.endsWith(".pinterest.com") -> "pinterest.com"
                else -> host.removePrefix("www.").removePrefix("m.")
            }
            return "https://$normalizedApex/"
        }

        /**
         * Collects and deduplicates Speed Browser cookies across the target URL, its canonical
         * apex origin, and `www.` / `m.` variants (never crossing into unrelated domains).
         */
        fun collectBrowserCookiesForUrl(
            url: String,
            reader: CookieReader
        ): String {
            val host = DomainRuleMatcher.extractHost(url) ?: return ""
            val originUrl = canonicalCookieOrigin(url)
            val apex = DomainRuleMatcher.extractHost(originUrl) ?: host

            val probeOrigins = linkedSetOf(
                url.trim(),
                "https://$apex/",
                "https://www.$apex/",
                "https://m.$apex/"
            )
            if (apex == "x.com") {
                probeOrigins.add("https://twitter.com/")
            } else if (apex == "twitter.com") {
                probeOrigins.add("https://x.com/")
            }

            val merged = LinkedHashMap<String, String>()
            for (probe in probeOrigins) {
                val raw = runCatching { reader.get(probe) }.getOrNull()?.trim().orEmpty()
                if (raw.isEmpty()) continue
                for (pair in raw.split(';')) {
                    val trimmed = pair.trim()
                    val eqIdx = trimmed.indexOf('=')
                    if (eqIdx <= 0) continue
                    val name = trimmed.substring(0, eqIdx).trim()
                    val value = trimmed.substring(eqIdx + 1).trim()
                    if (name.isEmpty() || name.any { it == '\r' || it == '\n' || it == '\t' }) continue
                    if (value.any { it == '\r' || it == '\n' || it == '\t' }) continue
                    val lowerName = name.lowercase(Locale.ROOT)
                    if (lowerName in IGNORED_COOKIE_ATTRS) continue
                    merged[name] = value
                }
            }
            return merged.entries.joinToString("; ") { (k, v) -> "$k=$v" }
        }

        /**
         * Validates and sanitizes a Netscape HTTP Cookie File (`cookies.txt`).
         * Accepts standard `# Netscape HTTP Cookie File` / `# HTTP Cookie File` exports as well
         * as headerless 7-column tab-separated Netscape cookie files, enforcing a strict size cap.
         */
        fun parseAndValidateNetscapeCookies(rawContent: String): NetscapeCookieValidation {
            if (rawContent.isBlank()) {
                return NetscapeCookieValidation(
                    isValid = false,
                    errorReason = "Cookie file is empty"
                )
            }
            if (rawContent.toByteArray(Charsets.UTF_8).size > MAX_IMPORT_BYTES) {
                return NetscapeCookieValidation(
                    isValid = false,
                    errorReason = "Cookie file exceeds 2 MB limit"
                )
            }
            if (rawContent.indexOf('\u0000') >= 0) {
                return NetscapeCookieValidation(
                    isValid = false,
                    errorReason = "Binary file is not a valid cookies.txt"
                )
            }

            val validLines = ArrayList<String>()
            val domains = HashSet<String>()
            for (rawLine in rawContent.lineSequence()) {
                val line = rawLine.trimEnd('\r')
                if (line.isBlank()) continue
                val isHttpOnlyComment = line.startsWith("#HttpOnly_", ignoreCase = true)
                if (line.startsWith("#") && !isHttpOnlyComment) continue

                val normalizedLine = if (isHttpOnlyComment) {
                    line.substring("#HttpOnly_".length)
                } else {
                    line
                }
                val fields = normalizedLine.split('\t')
                if (fields.size < 7) continue

                val domain = fields[0].trim()
                val includeSubdomains = fields[1].trim().uppercase(Locale.ROOT)
                val path = fields[2].trim()
                val secure = fields[3].trim().uppercase(Locale.ROOT)
                val expiry = fields[4].trim().toLongOrNull() ?: continue
                val name = fields[5].trim()
                val value = fields.subList(6, fields.size).joinToString("\t")

                if (domain.isEmpty() || !path.startsWith("/") || name.isEmpty()) continue
                if (includeSubdomains != "TRUE" && includeSubdomains != "FALSE") continue
                if (secure != "TRUE" && secure != "FALSE") continue

                domains.add(domain.trimStart('.').lowercase(Locale.ROOT))
                val prefix = if (isHttpOnlyComment) "#HttpOnly_" else ""
                validLines.add("$prefix$domain\t$includeSubdomains\t$path\t$secure\t$expiry\t$name\t$value")
            }

            if (validLines.isEmpty()) {
                return NetscapeCookieValidation(
                    isValid = false,
                    errorReason = "No valid Netscape cookie entries found"
                )
            }

            val sanitized = buildString {
                appendLine("# Netscape HTTP Cookie File")
                appendLine("# Imported by Speed Download Manager")
                validLines.forEach { appendLine(it) }
            }
            return NetscapeCookieValidation(
                isValid = true,
                cookieCount = validLines.size,
                domainCount = domains.size,
                sanitizedContent = sanitized
            )
        }

        private val IGNORED_COOKIE_ATTRS = setOf(
            "path", "domain", "expires", "max-age", "secure", "httponly", "samesite", "priority"
        )
    }
}
