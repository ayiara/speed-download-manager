package com.sdm.speeddownloadmanager.browser.adblock

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStream
import java.io.InputStreamReader
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.util.Locale

data class ParsedDomainFilterList(
    val blockedDomains: Set<String> = emptySet(),
    val exceptionDomains: Set<String> = emptySet()
) {
    val totalRuleCount: Int
        get() = blockedDomains.size + exceptionDomains.size
}

/**
 * Streaming, allocation-conscious, domain-only filter list parser designed for curated
 * DNS-style blocklists (AdGuard DNS Filter, OISD Small, hosts lists).
 *
 * Parses line-by-line via [BufferedReader] without loading raw filter text into memory,
 * strictly accepting pure domain rules to eliminate path/third-party false positives:
 * - Block rules: `||example.com^`, `||example.com^$important`, plain `example.com`,
 *   hosts lines `0.0.0.0 example.com` / `127.0.0.1 example.com`
 * - Exception rules: `@@||example.com^`, `@@||example.com^$important`
 * - Safely ignores comments (`!`, `#`), headers (`[Adblock ...]`), cosmetic rules
 *   (`##`, `#@#`, `#?#`, `$$`), regex rules, path rules (`||site.com/ads/banner.js`),
 *   unsupported `$` modifiers (`||site.com^$third-party`), and local/IP entries.
 */
object FilterListParser {

    const val DEFAULT_MAX_BLOCKED_DOMAINS = 150_000
    const val DEFAULT_MAX_EXCEPTION_DOMAINS = 20_000
    const val MAX_RESPONSE_BYTES = 12L * 1024L * 1024L // 12 MB safety cap

    private val IGNORED_LOCAL_HOSTS: Set<String> = setOf(
        "localhost",
        "localhost.localdomain",
        "local",
        "broadcasthost",
        "ip6-localhost",
        "ip6-loopback",
        "ip6-localnet",
        "ip6-mcastprefix",
        "ip6-allnodes",
        "ip6-allrouters",
        "ip6-allhosts",
        "0.0.0.0",
        "127.0.0.1",
        "::1"
    )

    fun parse(
        content: String,
        maxBlockedDomains: Int = DEFAULT_MAX_BLOCKED_DOMAINS,
        maxExceptionDomains: Int = DEFAULT_MAX_EXCEPTION_DOMAINS
    ): ParsedDomainFilterList {
        if (content.isBlank()) return ParsedDomainFilterList()
        return BufferedReader(StringReader(content)).use { reader ->
            parse(
                reader = reader,
                maxBlockedDomains = maxBlockedDomains,
                maxExceptionDomains = maxExceptionDomains
            )
        }
    }

    fun parse(
        inputStream: InputStream,
        maxBlockedDomains: Int = DEFAULT_MAX_BLOCKED_DOMAINS,
        maxExceptionDomains: Int = DEFAULT_MAX_EXCEPTION_DOMAINS
    ): ParsedDomainFilterList {
        return BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8)).use { reader ->
            parse(
                reader = reader,
                maxBlockedDomains = maxBlockedDomains,
                maxExceptionDomains = maxExceptionDomains
            )
        }
    }

    fun parse(
        reader: BufferedReader,
        maxBlockedDomains: Int = DEFAULT_MAX_BLOCKED_DOMAINS,
        maxExceptionDomains: Int = DEFAULT_MAX_EXCEPTION_DOMAINS
    ): ParsedDomainFilterList {
        val safeMaxBlocked = maxBlockedDomains.coerceAtLeast(0)
        val safeMaxAllowed = maxExceptionDomains.coerceAtLeast(0)
        val blocked = HashSet<String>()
        val allowed = HashSet<String>()

        while (true) {
            val rawLine = reader.readLine() ?: break
            if (blocked.size >= safeMaxBlocked && allowed.size >= safeMaxAllowed) {
                break
            }
            parseLineInto(
                rawLine = rawLine,
                blockedOut = blocked,
                allowedOut = allowed,
                maxBlockedDomains = safeMaxBlocked,
                maxExceptionDomains = safeMaxAllowed
            )
        }

        return ParsedDomainFilterList(
            blockedDomains = blocked,
            exceptionDomains = allowed
        )
    }

    /**
     * Writes parsed domains in compact compiled `.domains` format:
     * plain lines for blocked domains and `@domain` lines for exception domains.
     */
    fun writeCompiledFile(
        writer: BufferedWriter,
        blockedDomains: Set<String>,
        exceptionDomains: Set<String>
    ) {
        for (domain in blockedDomains) {
            writer.write(domain)
            writer.newLine()
        }
        for (domain in exceptionDomains) {
            writer.write('@'.code)
            writer.write(domain)
            writer.newLine()
        }
        writer.flush()
    }

    /**
     * Streams a compiled `.domains` cache file directly into [blockedOut] and [allowedOut].
     */
    fun readCompiledFile(
        reader: BufferedReader,
        blockedOut: MutableSet<String>,
        allowedOut: MutableSet<String>,
        maxBlockedDomains: Int = DEFAULT_MAX_BLOCKED_DOMAINS,
        maxExceptionDomains: Int = DEFAULT_MAX_EXCEPTION_DOMAINS
    ) {
        val safeMaxBlocked = maxBlockedDomains.coerceAtLeast(0)
        val safeMaxAllowed = maxExceptionDomains.coerceAtLeast(0)

        while (true) {
            val rawLine = reader.readLine() ?: break
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line[0] == '@') {
                if (allowedOut.size < safeMaxAllowed) {
                    val domain = normalizeDomain(line.substring(1))
                    if (domain != null) {
                        allowedOut.add(domain)
                    }
                }
            } else {
                if (blockedOut.size < safeMaxBlocked) {
                    val domain = normalizeDomain(line)
                    if (domain != null) {
                        blockedOut.add(domain)
                    }
                }
            }
        }
    }

    private fun parseLineInto(
        rawLine: String,
        blockedOut: MutableSet<String>,
        allowedOut: MutableSet<String>,
        maxBlockedDomains: Int,
        maxExceptionDomains: Int
    ) {
        val line = rawLine.removePrefix("\uFEFF").trim()
        if (line.isEmpty()) return

        val firstChar = line[0]
        // Comments, Adblock list headers, and regex rules (/.../)
        if (firstChar == '!' || firstChar == '#' || firstChar == '/') return
        if (firstChar == '[' && line.startsWith("[Adblock", ignoreCase = true)) return

        // Cosmetic / element-hiding / HTML filtering rules
        if (line.contains("##") ||
            line.contains("#@#") ||
            line.contains("#?#") ||
            line.contains("#@$#") ||
            line.contains("$$")
        ) {
            return
        }

        // Exception rule: @@||example.com^ or @@||example.com^$important
        if (line.startsWith("@@||")) {
            if (allowedOut.size < maxExceptionDomains) {
                val domain = extractStrictAdblockDomain(line.substring(4))
                if (domain != null) {
                    allowedOut.add(domain)
                }
            }
            return
        }

        // Domain block rule: ||example.com^ or ||example.com^$important
        if (line.startsWith("||")) {
            if (blockedOut.size < maxBlockedDomains) {
                val domain = extractStrictAdblockDomain(line.substring(2))
                if (domain != null) {
                    blockedOut.add(domain)
                }
            }
            return
        }

        // Hosts file format: 0.0.0.0 example.com [# comment] or 127.0.0.1 example.com [# comment]
        if (line.startsWith("0.0.0.0") || line.startsWith("127.0.0.1")) {
            val prefixLen = if (line.startsWith("0.0.0.0")) 7 else 9
            if (line.length > prefixLen && line[prefixLen].isWhitespace()) {
                val withoutComment = line.substringBefore('#').trim()
                parseHostsLineTargets(
                    line = withoutComment,
                    startIndex = prefixLen,
                    blockedOut = blockedOut,
                    maxBlockedDomains = maxBlockedDomains
                )
            }
            return
        }

        // Reject other Adblock rule forms (e.g., @@..., |http..., *$..., etc.)
        if (firstChar == '@' || firstChar == '|' || firstChar == '*' || firstChar == '.') {
            return
        }

        // Plain domain line: example.com
        if (blockedOut.size < maxBlockedDomains) {
            val domain = normalizeDomain(line)
            if (domain != null) {
                blockedOut.add(domain)
            }
        }
    }

    private fun parseHostsLineTargets(
        line: String,
        startIndex: Int,
        blockedOut: MutableSet<String>,
        maxBlockedDomains: Int
    ) {
        val len = line.length
        var i = startIndex
        while (i < len && blockedOut.size < maxBlockedDomains) {
            while (i < len && line[i].isWhitespace()) i++
            if (i >= len) break
            val tokenStart = i
            while (i < len && !line[i].isWhitespace()) i++
            val token = line.substring(tokenStart, i)
            val domain = normalizeDomain(token)
            if (domain != null) {
                blockedOut.add(domain)
            }
        }
    }

    /**
     * Strictly accepts pure domain rules of the form `example.com^` or `example.com^$important`.
     * Rejects path rules, wildcards (`*`), ports (`:`), and any `$`
     * modifiers other than `$important` (e.g. `$third-party`, `$script`, `$domain=...`, `$badfilter`).
     */
    private fun extractStrictAdblockDomain(remainder: String): String? {
        if (remainder.isEmpty()) return null
        val caretIndex = remainder.indexOf('^')
        if (caretIndex <= 0) return null

        val afterCaret = remainder.substring(caretIndex + 1)
        if (afterCaret.isNotEmpty()) {
            // Only exact `$important` modifier is allowed on pure domain rules
            if (!afterCaret.equals("\$important", ignoreCase = true)) {
                return null
            }
        }

        val hostPart = remainder.substring(0, caretIndex)
        return normalizeDomain(hostPart)
    }

    /**
     * Normalizes a domain to lowercase without trailing/leading dots (matching [com.sdm.speeddownloadmanager.browser.AdBlocker]
     * host-matching conventions) and validates hostname syntax without regex overhead.
     */
    fun normalizeDomain(raw: String): String? {
        val cleaned = raw.trim().lowercase(Locale.ROOT).trim('.')
        val length = cleaned.length
        if (length < 3 || length > 253) return null
        if (cleaned in IGNORED_LOCAL_HOSTS) return null

        var labelStart = 0
        var dotCount = 0
        var lastLabelHasLetter = false
        var allNumericOrDot = true

        for (i in 0 until length) {
            val ch = cleaned[i]
            if (ch == '.') {
                val labelLen = i - labelStart
                if (labelLen == 0 || labelLen > 63) return null
                if (cleaned[labelStart] == '-' || cleaned[i - 1] == '-') return null
                dotCount++
                labelStart = i + 1
                lastLabelHasLetter = false
            } else if (ch in 'a'..'z') {
                lastLabelHasLetter = true
                allNumericOrDot = false
            } else if (ch in '0'..'9') {
                // valid digit
            } else if (ch == '-') {
                allNumericOrDot = false
            } else {
                // Reject slashes, wildcards, spaces, colons, $, etc.
                return null
            }
        }

        if (dotCount == 0) return null
        val lastLabelLen = length - labelStart
        if (lastLabelLen == 0 || lastLabelLen > 63) return null
        if (cleaned[labelStart] == '-' || cleaned[length - 1] == '-') return null
        // Reject IPv4 literals and purely numeric TLDs
        if (allNumericOrDot || !lastLabelHasLetter) return null

        return cleaned
    }
}
