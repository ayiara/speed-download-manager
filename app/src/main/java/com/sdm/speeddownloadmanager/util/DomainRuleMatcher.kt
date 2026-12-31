package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.data.local.DomainRuleEntity
import java.net.URI
import java.util.Locale

/**
 * Pure host-matching, normalization, and header-merging utility for per-domain download rules.
 */
object DomainRuleMatcher {

    private val HOST_PATTERN_REGEX = Regex("""^(\*\.)?[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$""")

    /**
     * Normalizes user input (bare host, wildcard `*.example.com`, or full URL) into a canonical
     * lowercase domain pattern, or returns `null` if invalid.
     */
    fun normalizePattern(raw: String): String? {
        val trimmed = raw.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return null

        val candidate = if (trimmed.contains("://")) {
            runCatching { URI(trimmed).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        } else {
            trimmed
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore(':')
        }.trim().trimEnd('.')

        if (candidate.isEmpty() || candidate.length > 253) return null
        if (!HOST_PATTERN_REGEX.matches(candidate)) return null
        return candidate
    }

    /**
     * Extracts normalized lowercase host from a URL, or `null` if unparseable.
     */
    fun extractHost(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val host = runCatching {
            val uri = URI(trimmed)
            uri.host ?: if (!trimmed.contains("://")) URI("https://$trimmed").host else null
        }.getOrNull()?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')
        return host?.takeIf { it.isNotEmpty() }
    }

    /**
     * Returns `true` if [host] matches [pattern].
     * - `*.example.com` matches `example.com`, `www.example.com`, `cdn.sub.example.com`.
     * - `example.com` matches `example.com` and subdomains (`www.example.com`, `cdn.example.com`).
     */
    fun matches(host: String, pattern: String): Boolean {
        val cleanHost = host.trim().lowercase(Locale.ROOT).trimEnd('.')
        val cleanPattern = pattern.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (cleanHost.isEmpty() || cleanPattern.isEmpty()) return false

        val base = cleanPattern.removePrefix("*.")
        return cleanHost == base || cleanHost.endsWith(".$base")
    }

    /**
     * Finds the most specific enabled [DomainRuleEntity] matching [url].
     * Specificity order: exact host match > non-wildcard longer suffix > wildcard longer suffix.
     */
    fun findBestMatch(url: String, rules: List<DomainRuleEntity>): DomainRuleEntity? {
        val host = extractHost(url) ?: return null
        return rules
            .asSequence()
            .filter { it.enabled && matches(host, it.hostPattern) }
            .maxWithOrNull(
                compareBy<DomainRuleEntity>(
                    { it.hostPattern.equals(host, ignoreCase = true) },
                    { !it.hostPattern.startsWith("*.") },
                    { it.hostPattern.removePrefix("*.").length },
                    { it.updatedAt }
                )
            )
    }

    /**
     * Merges domain-rule custom headers with explicit task custom headers.
     * Explicit task headers win on case-insensitive key conflict.
     */
    fun mergeCustomHeadersJson(ruleHeadersJson: String, taskHeadersJson: String): String {
        val ruleMap = CustomHeadersParser.parseJson(ruleHeadersJson)
        val taskMap = CustomHeadersParser.parseJson(taskHeadersJson)
        if (ruleMap.isEmpty()) return CustomHeadersParser.normalizeJson(taskHeadersJson)
        if (taskMap.isEmpty()) return CustomHeadersParser.normalizeJson(ruleHeadersJson)

        val merged = LinkedHashMap<String, String>()
        val lowerToKey = HashMap<String, String>()
        for ((k, v) in ruleMap) {
            merged[k] = v
            lowerToKey[k.lowercase(Locale.ROOT)] = k
        }
        for ((k, v) in taskMap) {
            val existingKey = lowerToKey[k.lowercase(Locale.ROOT)]
            if (existingKey != null && existingKey != k) {
                merged.remove(existingKey)
            }
            merged[k] = v
            lowerToKey[k.lowercase(Locale.ROOT)] = k
        }
        return CustomHeadersParser.serializeToJson(merged)
    }
}
