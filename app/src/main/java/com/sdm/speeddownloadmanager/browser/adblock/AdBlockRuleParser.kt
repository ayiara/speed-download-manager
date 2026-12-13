package com.sdm.speeddownloadmanager.browser.adblock

import java.util.Locale

data class ParsedFilterRules(
    val blockedDomains: Set<String> = emptySet(),
    val exceptionDomains: Set<String> = emptySet()
) {
    val totalRuleCount: Int
        get() = blockedDomains.size + exceptionDomains.size
}

sealed interface ParsedRuleLine {
    data class BlockDomains(val domains: List<String>) : ParsedRuleLine
    data class AllowDomain(val domain: String) : ParsedRuleLine
    data object Ignored : ParsedRuleLine
}

/**
 * Lightweight, zero-Android-dependency AdBlock filter & hosts-file parser.
 *
 * Supported syntax:
 * - Domain block rules: `||ads.example.com^` (with optional simple modifiers)
 * - Exception / allow rules: `@@||safe.example.com^`
 * - Hosts file entries: `0.0.0.0 tracker.example.com` and `127.0.0.1 tracker.example.com`
 *
 * Safely ignores comments (`!`, `#`, `[Adblock ...]`), cosmetic CSS rules (`##`, `#@#`, `#?#`),
 * empty lines, and malformed or unsupported complex path/regex rules.
 */
object AdBlockRuleParser {

    private val HOSTS_LOCAL_IGNORE: Set<String> = setOf(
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

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val IPV4_REGEX = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")

    fun parse(content: String, allowBareDomains: Boolean = false): ParsedFilterRules {
        if (content.isBlank()) return ParsedFilterRules()
        val blocked = LinkedHashSet<String>()
        val allowed = LinkedHashSet<String>()

        content.lineSequence().forEach { rawLine ->
            when (val parsed = parseLine(rawLine, allowBareDomain = allowBareDomains)) {
                is ParsedRuleLine.BlockDomains -> blocked.addAll(parsed.domains)
                is ParsedRuleLine.AllowDomain -> allowed.add(parsed.domain)
                ParsedRuleLine.Ignored -> Unit
            }
        }
        return ParsedFilterRules(
            blockedDomains = blocked,
            exceptionDomains = allowed
        )
    }

    fun parseLines(lines: Iterable<String>, allowBareDomains: Boolean = false): ParsedFilterRules {
        val blocked = LinkedHashSet<String>()
        val allowed = LinkedHashSet<String>()

        for (rawLine in lines) {
            when (val parsed = parseLine(rawLine, allowBareDomain = allowBareDomains)) {
                is ParsedRuleLine.BlockDomains -> blocked.addAll(parsed.domains)
                is ParsedRuleLine.AllowDomain -> allowed.add(parsed.domain)
                ParsedRuleLine.Ignored -> Unit
            }
        }
        return ParsedFilterRules(
            blockedDomains = blocked,
            exceptionDomains = allowed
        )
    }

    fun parseLine(rawLine: String, allowBareDomain: Boolean = false): ParsedRuleLine {
        val line = rawLine.removePrefix("\uFEFF").trim()
        if (line.isEmpty()) return ParsedRuleLine.Ignored

        // Comments & AdBlock list headers
        if (line.startsWith('!') || line.startsWith('#') || line.startsWith("[Adblock", ignoreCase = true)) {
            return ParsedRuleLine.Ignored
        }

        // Cosmetic / element-hiding rules
        if (line.contains("##") || line.contains("#@#") || line.contains("#?#") || line.contains("#@$#")) {
            return ParsedRuleLine.Ignored
        }

        // Exception / allow rule: @@||safe.example.com^
        if (line.startsWith("@@||")) {
            val domain = extractAdblockDomain(line.removePrefix("@@||"))
                ?: return ParsedRuleLine.Ignored
            return ParsedRuleLine.AllowDomain(domain)
        }

        // Domain block rule: ||ads.example.com^
        if (line.startsWith("||")) {
            val domain = extractAdblockDomain(line.removePrefix("||"))
                ?: return ParsedRuleLine.Ignored
            return ParsedRuleLine.BlockDomains(listOf(domain))
        }

        // Hosts file format: 0.0.0.0 tracker.example.com [# comment]
        //                    127.0.0.1 tracker.example.com [# comment]
        if (line.startsWith("0.0.0.0") || line.startsWith("127.0.0.1")) {
            val withoutInlineComment = line.substringBefore('#').trim()
            val tokens = withoutInlineComment.split(WHITESPACE_REGEX)
            if (tokens.size >= 2 && (tokens[0] == "0.0.0.0" || tokens[0] == "127.0.0.1")) {
                val domains = tokens.drop(1).mapNotNull { token ->
                    val normalized = normalizeDomain(token)
                    if (normalized != null && normalized !in HOSTS_LOCAL_IGNORE) normalized else null
                }
                if (domains.isNotEmpty()) {
                    return ParsedRuleLine.BlockDomains(domains)
                }
            }
            return ParsedRuleLine.Ignored
        }

        if (allowBareDomain) {
            if (line.startsWith("@@")) {
                val domain = normalizeDomain(line.removePrefix("@@"))
                if (domain != null) return ParsedRuleLine.AllowDomain(domain)
            } else {
                val domain = normalizeDomain(line)
                if (domain != null) return ParsedRuleLine.BlockDomains(listOf(domain))
            }
        }

        return ParsedRuleLine.Ignored
    }

    /**
     * Normalizes user-entered manual rule text into canonical AdBlock syntax
     * (`||domain.com^` or `@@||domain.com^`), or returns `null` if invalid.
     */
    fun normalizeManualRule(rawInput: String): String? {
        return when (val parsed = parseLine(rawInput, allowBareDomain = true)) {
            is ParsedRuleLine.AllowDomain -> "@@||${parsed.domain}^"
            is ParsedRuleLine.BlockDomains -> parsed.domains.firstOrNull()?.let { "||$it^" }
            ParsedRuleLine.Ignored -> null
        }
    }

    /**
     * Checks whether [rawHost] matches any domain in [ruleDomains] via exact or parent-suffix match
     * in O(number of domain labels) time.
     */
    fun matchesHostSet(rawHost: String, ruleDomains: Set<String>): Boolean {
        if (ruleDomains.isEmpty()) return false
        val host = rawHost.lowercase(Locale.US).trim('.')
        if (host.isEmpty()) return false
        if (host in ruleDomains) return true

        var dotIndex = host.indexOf('.')
        while (dotIndex != -1 && dotIndex < host.length - 1) {
            val suffix = host.substring(dotIndex + 1)
            if (suffix in ruleDomains) return true
            dotIndex = host.indexOf('.', dotIndex + 1)
        }
        return false
    }

    fun normalizeDomain(raw: String): String? {
        val cleaned = raw.trim().lowercase(Locale.US).trim('.')
        if (cleaned.length < 3 || cleaned.length > 253) return null
        if (!cleaned.contains('.')) return null
        if (cleaned in HOSTS_LOCAL_IGNORE) return null
        if (IPV4_REGEX.matches(cleaned)) return null

        val labels = cleaned.split('.')
        if (labels.size < 2) return null
        for (label in labels) {
            if (label.isEmpty() || label.length > 63) return null
            if (label.startsWith('-') || label.endsWith('-')) return null
            for (ch in label) {
                val valid = ch in 'a'..'z' || ch in '0'..'9' || ch == '-'
                if (!valid) return null
            }
        }
        // TLD should contain at least one letter (avoid purely numeric suffixes)
        val tld = labels.last()
        if (tld.none { it in 'a'..'z' }) return null
        return cleaned
    }

    private fun extractAdblockDomain(remainder: String): String? {
        if (remainder.isEmpty()) return null
        // Must be a pure host rule ending at '^' (or end of string for manual bare ||domain)
        val caretIndex = remainder.indexOf('^')
        val hostPart: String
        val optionsPart: String?
        if (caretIndex != -1) {
            hostPart = remainder.substring(0, caretIndex)
            val afterCaret = remainder.substring(caretIndex + 1)
            if (afterCaret.isNotEmpty()) {
                if (!afterCaret.startsWith('$')) {
                    // Rule includes a path after '^' (e.g. ||example.com^/ads.js) - skip to avoid overblocking
                    return null
                }
                optionsPart = afterCaret.substring(1)
            } else {
                optionsPart = null
            }
        } else {
            // No caret: reject path/wildcard rules like ||example.com/ads*
            if (remainder.contains('/') || remainder.contains('*') || remainder.contains('$')) {
                return null
            }
            hostPart = remainder
            optionsPart = null
        }

        // Skip rules scoped to specific pages/modifiers we don't evaluate at host-only level
        if (!optionsPart.isNullOrEmpty()) {
            val lowerOpts = optionsPart.lowercase(Locale.US)
            if (lowerOpts.contains("domain=") ||
                lowerOpts.contains("badfilter") ||
                lowerOpts.contains("csp=") ||
                lowerOpts.contains("redirect=") ||
                lowerOpts.contains("rewrite=")
            ) {
                return null
            }
        }

        if (hostPart.contains('/') || hostPart.contains('*') || hostPart.contains(':')) {
            return null
        }
        return normalizeDomain(hostPart)
    }
}
