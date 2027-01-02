package com.sdm.speeddownloadmanager.browser

import androidx.annotation.DrawableRes
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Snapshot of a recently closed normal browser tab for Undo Close Tab.
 * Private tabs and empty New Tab Pages are never eligible.
 */
data class ClosedTabSnapshot(
    val url: String,
    val title: String,
    val isDesktopMode: Boolean,
    val previousIndex: Int
)

/**
 * Bounded in-memory LIFO stack (max [maxEntries]) storing closed normal tabs.
 * Enforces the privacy guardrail that Private tabs and empty/non-HTTP tabs never enter the stack.
 */
class UndoCloseTabStack(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private val entries = ArrayDeque<ClosedTabSnapshot>()

    @Synchronized
    fun pushIfEligible(
        url: String,
        title: String,
        isDesktopMode: Boolean,
        isPrivate: Boolean,
        isNewTabPage: Boolean,
        previousIndex: Int
    ): Boolean {
        if (isPrivate || isNewTabPage) return false
        val cleanUrl = url.trim()
        if (!BrowserSessionCodec.isRestorableHttpUrl(cleanUrl)) return false

        val cleanTitle = title.trim().ifEmpty {
            PerSiteBrowserPolicy.normalizeDomain(cleanUrl) ?: cleanUrl
        }
        val snapshot = ClosedTabSnapshot(
            url = cleanUrl,
            title = cleanTitle,
            isDesktopMode = isDesktopMode,
            previousIndex = previousIndex.coerceAtLeast(0)
        )
        entries.addLast(snapshot)
        while (entries.size > maxEntries) {
            entries.removeFirst()
        }
        return true
    }

    @Synchronized
    fun popLast(): ClosedTabSnapshot? = entries.removeLastOrNull()

    @Synchronized
    fun peekLast(): ClosedTabSnapshot? = entries.lastOrNull()

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun isEmpty(): Boolean = entries.isEmpty()

    @Synchronized
    fun clear() {
        entries.clear()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 10
    }
}

/**
 * Serializable normal tab entry persisted to DataStore for Session Restore.
 */
data class SavedBrowserTab(
    val url: String,
    val title: String,
    val isDesktopMode: Boolean
)

/**
 * Deserialized normal-tab browser session ready to restore on cold start.
 */
data class SavedBrowserSession(
    val tabs: List<SavedBrowserTab>,
    val activeIndex: Int
)

/**
 * Compact JSON codec for persisting normal Speed Browser tabs in DataStore.
 * Strictly excludes Private tabs, New Tab Pages, and non-HTTP(S) URLs.
 */
object BrowserSessionCodec {
    const val MAX_SAVED_TABS = 20
    private const val SCHEMA_VERSION = 1
    private const val KEY_VERSION = "v"
    private const val KEY_ACTIVE_INDEX = "activeIndex"
    private const val KEY_TABS = "tabs"
    private const val KEY_URL = "url"
    private const val KEY_TITLE = "title"
    private const val KEY_DESKTOP = "desktop"

    fun isRestorableHttpUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        return parsed.host.isNotBlank()
    }

    fun serialize(
        tabs: List<BrowserTabState>,
        activeTabId: String
    ): String {
        val eligible = tabs.filter { tab ->
            !tab.isPrivate && !tab.isNewTabPage && isRestorableHttpUrl(tab.url)
        }.take(MAX_SAVED_TABS)

        if (eligible.isEmpty()) return ""

        val activeIndex = eligible.indexOfFirst { it.tabId == activeTabId }
            .takeIf { it >= 0 }
            ?: 0

        val tabsArray = JSONArray()
        for (tab in eligible) {
            val cleanUrl = tab.url.trim()
            val cleanTitle = tab.title.trim().take(200)
            tabsArray.put(
                JSONObject().apply {
                    put(KEY_URL, cleanUrl)
                    put(KEY_TITLE, cleanTitle)
                    put(KEY_DESKTOP, tab.isDesktopMode)
                }
            )
        }

        return JSONObject().apply {
            put(KEY_VERSION, SCHEMA_VERSION)
            put(KEY_ACTIVE_INDEX, activeIndex)
            put(KEY_TABS, tabsArray)
        }.toString()
    }

    fun parse(rawJson: String?): SavedBrowserSession? {
        val trimmed = rawJson?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        return runCatching {
            val root = JSONObject(trimmed)
            val tabsArray = root.optJSONArray(KEY_TABS) ?: return null
            val parsedTabs = mutableListOf<SavedBrowserTab>()
            for (i in 0 until tabsArray.length()) {
                if (parsedTabs.size >= MAX_SAVED_TABS) break
                val obj = tabsArray.optJSONObject(i) ?: continue
                val url = (obj.opt(KEY_URL) as? String)?.trim().orEmpty()
                if (!isRestorableHttpUrl(url)) continue
                val rawTitle = (obj.opt(KEY_TITLE) as? String)?.trim().orEmpty()
                val title = rawTitle.ifEmpty { PerSiteBrowserPolicy.normalizeDomain(url) ?: url }
                val desktop = (obj.opt(KEY_DESKTOP) as? Boolean) ?: false
                parsedTabs.add(
                    SavedBrowserTab(
                        url = url,
                        title = title,
                        isDesktopMode = desktop
                    )
                )
            }
            if (parsedTabs.isEmpty()) return null
            val rawActive = root.optInt(KEY_ACTIVE_INDEX, 0)
            val safeActive = rawActive.coerceIn(0, parsedTabs.lastIndex)
            SavedBrowserSession(tabs = parsedTabs, activeIndex = safeActive)
        }.getOrNull()
    }
}

/**
 * Pure domain-normalization and per-site preference evaluation for Speed Browser
 * (Desktop Mode & JavaScript per domain).
 */
object PerSiteBrowserPolicy {

    /**
     * Normalizes a URL or host into a lowercase domain without leading `www.` or trailing dots.
     * Pure JVM-safe (no `android.net.Uri` dependency).
     */
    fun normalizeDomain(rawHostOrUrl: String?): String? {
        if (rawHostOrUrl.isNullOrBlank()) return null
        val trimmed = rawHostOrUrl.trim()
        val host = if (trimmed.contains("://")) {
            trimmed.toHttpUrlOrNull()?.host?.lowercase(Locale.US)?.trim('.')
        } else {
            val candidate = trimmed
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore(':')
                .lowercase(Locale.US)
                .trim('.')
            candidate.takeIf { it.isNotEmpty() && !it.any { ch -> ch.isWhitespace() } }
        } ?: return null

        if (host.isEmpty()) return null
        return host.removePrefix("www.").takeIf { it.isNotEmpty() }
    }

    /**
     * Checks whether [hostOrUrl] matches any entry in [domains] (exact match or parent domain).
     */
    fun matchesDomainSet(hostOrUrl: String?, domains: Set<String>): Boolean {
        if (domains.isEmpty()) return false
        val normalized = normalizeDomain(hostOrUrl) ?: return false
        if (normalized in domains) return true
        var dotIndex = normalized.indexOf('.')
        while (dotIndex != -1 && dotIndex < normalized.length - 1) {
            if (normalized.substring(dotIndex + 1) in domains) return true
            dotIndex = normalized.indexOf('.', dotIndex + 1)
        }
        return false
    }

    fun isDesktopModeEnabledForSite(hostOrUrl: String?, desktopModeDomains: Set<String>): Boolean {
        return matchesDomainSet(hostOrUrl, desktopModeDomains)
    }

    /**
     * JavaScript is enabled by default for all sites unless the site's normalized domain
     * (or parent domain) is present in [jsDisabledDomains].
     */
    fun isJavaScriptEnabledForSite(hostOrUrl: String?, jsDisabledDomains: Set<String>): Boolean {
        return !matchesDomainSet(hostOrUrl, jsDisabledDomains)
    }
}

/**
 * Pure helper for calculating neighbor tab navigation when swiping the address bar horizontally.
 * Strictly keeps navigation within the same privacy segment (Normal <-> Normal, Private <-> Private).
 */
object BrowserTabSwipeHelper {

    /**
     * Computes the target neighbor tab ID when moving by [direction] within the active tab's
     * privacy segment:
     * - [direction] < 0 -> previous tab in the same segment
     * - [direction] > 0 -> next tab in the same segment
     * - Returns null if [direction] == 0, the active tab is not found, or already at the boundary.
     */
    fun findNeighborTabId(
        tabs: List<BrowserTabState>,
        activeTabId: String,
        direction: Int
    ): String? {
        if (direction == 0 || tabs.size < 2) return null
        val activeTab = tabs.firstOrNull { it.tabId == activeTabId } ?: return null
        val segmentTabs = tabs.filter { it.isPrivate == activeTab.isPrivate }
        if (segmentTabs.size < 2) return null
        val currentIndex = segmentTabs.indexOfFirst { it.tabId == activeTabId }
        if (currentIndex < 0) return null
        val targetIndex = if (direction > 0) currentIndex + 1 else currentIndex - 1
        return segmentTabs.getOrNull(targetIndex)?.tabId
    }
}

/**
 * Pure helper for Speed Browser Page Text Zoom (75%..200%, 5% step, default 100%).
 */
object BrowserTextZoomHelper {
    const val MIN_PERCENT = 75
    const val MAX_PERCENT = 200
    const val DEFAULT_PERCENT = 100
    const val STEP_PERCENT = 5

    fun clamp(percent: Int): Int = percent.coerceIn(MIN_PERCENT, MAX_PERCENT)

    fun stepUp(currentPercent: Int): Int = clamp(clamp(currentPercent) + STEP_PERCENT)

    fun stepDown(currentPercent: Int): Int = clamp(clamp(currentPercent) - STEP_PERCENT)

    fun reset(): Int = DEFAULT_PERCENT
}

/**
 * Pure helper for Speed Browser Quick Search Engine Switcher chip and dynamic Omnibox labels.
 * Maps built-in presets to crisp local colored VectorDrawables and [BrowserSearchEngine.CUSTOM] to null
 * (rendered with a Material globe icon).
 */
object BrowserSearchEngineQuickSwitcher {

    private val builtInPresets: List<BrowserSearchEngine> = listOf(
        BrowserSearchEngine.GOOGLE,
        BrowserSearchEngine.DUCKDUCKGO,
        BrowserSearchEngine.BING,
        BrowserSearchEngine.BRAVE,
        BrowserSearchEngine.STARTPAGE,
        BrowserSearchEngine.ECOSIA
    )

    /**
     * Returns the ordered list of presets shown in the quick switcher dropdown.
     * Excludes [BrowserSearchEngine.CUSTOM] unless [customSearchEngineUrl] is valid.
     */
    fun availableOptions(customSearchEngineUrl: String): List<BrowserSearchEngine> {
        return if (BrowserSearchEngine.isValidCustomUrl(customSearchEngineUrl)) {
            builtInPresets + BrowserSearchEngine.CUSTOM
        } else {
            builtInPresets
        }
    }

    /**
     * Returns the colored VectorDrawable resource ID for the 6 built-in search engines,
     * or `null` for [BrowserSearchEngine.CUSTOM] (which renders `Icons.Rounded.Language`).
     */
    @DrawableRes
    fun iconRes(engine: BrowserSearchEngine): Int? = when (engine) {
        BrowserSearchEngine.GOOGLE -> R.drawable.ic_search_engine_google
        BrowserSearchEngine.DUCKDUCKGO -> R.drawable.ic_search_engine_duckduckgo
        BrowserSearchEngine.BING -> R.drawable.ic_search_engine_bing
        BrowserSearchEngine.BRAVE -> R.drawable.ic_search_engine_brave
        BrowserSearchEngine.STARTPAGE -> R.drawable.ic_search_engine_startpage
        BrowserSearchEngine.ECOSIA -> R.drawable.ic_search_engine_ecosia
        BrowserSearchEngine.CUSTOM -> null
    }

    /**
     * Returns a compact monogram for built-in presets (`G`, `D`, `B`, `Br`, `S`, `E`),
     * or `null` for [BrowserSearchEngine.CUSTOM] (which renders a Material `Language` globe icon).
     */
    fun badgeMonogram(engine: BrowserSearchEngine): String? = when (engine) {
        BrowserSearchEngine.GOOGLE -> "G"
        BrowserSearchEngine.DUCKDUCKGO -> "D"
        BrowserSearchEngine.BING -> "B"
        BrowserSearchEngine.BRAVE -> "Br"
        BrowserSearchEngine.STARTPAGE -> "S"
        BrowserSearchEngine.ECOSIA -> "E"
        BrowserSearchEngine.CUSTOM -> null
    }

    /**
     * Returns the human-readable engine name for built-in presets, or `null` for
     * [BrowserSearchEngine.CUSTOM] so Omnibox fallback uses a neutral search label.
     */
    fun presetDisplayName(engine: BrowserSearchEngine): String? = when (engine) {
        BrowserSearchEngine.GOOGLE -> "Google"
        BrowserSearchEngine.DUCKDUCKGO -> "DuckDuckGo"
        BrowserSearchEngine.BING -> "Bing"
        BrowserSearchEngine.BRAVE -> "Brave Search"
        BrowserSearchEngine.STARTPAGE -> "Startpage"
        BrowserSearchEngine.ECOSIA -> "Ecosia"
        BrowserSearchEngine.CUSTOM -> null
    }

    /**
     * Resolves the effective active search engine for UI display, falling back safely to
     * [BrowserSearchEngine.GOOGLE] when [engine] is [BrowserSearchEngine.CUSTOM] without a valid URL.
     */
    fun resolveEffectiveEngine(
        engine: BrowserSearchEngine,
        customSearchEngineUrl: String
    ): BrowserSearchEngine {
        return if (
            engine == BrowserSearchEngine.CUSTOM &&
            !BrowserSearchEngine.isValidCustomUrl(customSearchEngineUrl)
        ) {
            BrowserSearchEngine.GOOGLE
        } else {
            engine
        }
    }
}

/**
 * Pure URL & domain input sanitizer fixing Android IME auto-space-after-period (`". "`) glitches
 * while preserving natural multi-word search queries in the Omnibox.
 */
object BrowserUrlInputSanitizer {

    private val DOT_HORIZONTAL_SPACE_REGEX = Regex("\\.[ \\t]+")
    private val DOT_ANY_WHITESPACE_REGEX = Regex("\\.\\s+")
    private val DOMAIN_LABEL_REGEX = Regex("^[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?$")

    private val HONORIFIC_OR_ABBREV_PREFIXES = setOf(
        "mr", "mrs", "ms", "dr", "prof", "st", "jr", "sr", "vs", "no", "vol", "hlm"
    )

    private val NON_CCTLDS_TWO_LETTER = setOf(
        "js", "ts"
    )

    private val UNAMBIGUOUS_TOP_TLDS = setOf(
        "com", "org", "net", "edu", "gov", "mil", "int", "io", "co", "ai", "app",
        "dev", "page", "xyz", "info", "biz", "me", "tv", "gg", "id"
    )

    private val RECOGNIZED_GTLDS = UNAMBIGUOUS_TOP_TLDS + setOf(
        "pro", "mobi", "asia", "aero", "coop", "museum", "tel", "jobs", "travel", "name",
        "web", "site", "online", "store", "shop", "tech", "cloud", "space", "website",
        "blog", "news", "media", "video", "audio", "stream", "watch", "download", "link",
        "click", "live", "life", "world", "today", "work", "tools", "wiki", "design",
        "studio", "agency", "digital", "network", "systems", "solutions", "services",
        "host", "domains", "email", "chat", "social", "community", "forum", "club",
        "team", "group", "company", "center", "zone", "place", "city", "land", "earth",
        "global", "international", "top", "vip", "icu", "fun", "one", "lol", "wtf",
        "moe", "win", "art", "music", "games", "game", "play", "photos", "pics",
        "gallery", "photo", "run", "fit", "health", "care", "legal", "law", "finance",
        "money", "bank", "market", "deals", "sale", "free", "plus", "express", "direct",
        "guide", "help", "support", "tips", "codes", "software", "security", "data",
        "local", "test", "example", "invalid", "internal", "onion", "localhost"
    )

    /**
     * For pure URL, host, or domain-only input fields (Add Download, Domain Rules, Proxy Host,
     * DoH URL, Custom Search URL, AdBlock Whitelist/Subscription): strips stray horizontal spaces
     * inserted right after a period (`". "` -> `"."`), preserving newlines for multiline inputs.
     */
    fun stripStrayDotSpaces(input: String): String {
        if (!input.contains('.')) return input
        return DOT_HORIZONTAL_SPACE_REGEX.replace(input, ".")
    }

    /**
     * Live Omnibox sanitizer:
     * When the user is typing an address token with no spaces in [previous] (e.g. `"example"` or
     * `"https://github"`) and the IME auto-inserts `". "` in a single commit (or appends `" "`
     * right after a URL/domain dot), trims the stray space to `"."`.
     * Normal word spaces in search queries (e.g. `"kotlin"` -> `"kotlin "` -> `"kotlin compose"`,
     * or `"versi 1"` -> `"versi 1. "`) remain completely untouched.
     */
    fun sanitizeLiveOmniboxInput(previous: String, current: String): String {
        if (previous.isEmpty() || current.isEmpty()) return current
        if (previous.any { it.isWhitespace() }) return current

        // Pattern 1: IME inserted ". " in one commit inside or at the end of a spaceless token
        if (current.length == previous.length + 2) {
            var diffIdx = 0
            while (diffIdx < previous.length && previous[diffIdx] == current[diffIdx]) {
                diffIdx++
            }
            if (diffIdx > 0 &&
                current[diffIdx] == '.' &&
                current[diffIdx + 1] == ' ' &&
                previous.substring(diffIdx) == current.substring(diffIdx + 2)
            ) {
                return previous.substring(0, diffIdx) + "." + previous.substring(diffIdx)
            }
        }

        // Pattern 2: IME committed "." then auto-committed " " on an explicit URL/multi-part host
        if (current.length == previous.length + 1 &&
            previous.endsWith('.') &&
            current == "$previous " &&
            isExplicitUrlOrMultiLabelPrefix(previous)
        ) {
            return previous
        }

        return current
    }

    /**
     * Pre-navigation normalizer called before `navigateActiveTab` / `resolveAddressInput`:
     * Repairs stray spaces after dots when [rawInput] is clearly a URL, domain, or IPv4 address
     * (e.g. `"https://example. com/path"` -> `"https://example.com/path"`,
     * `"www.google. com"` -> `"www.google.com"`, `"example. com"` -> `"example.com"`),
     * while leaving ordinary search queries like `"versi 1. 5 terbaru"`, `"berita hari ini"`,
     * `"dr. strange"`, or `"1. 5"` completely untouched.
     */
    fun normalizeBeforeNavigation(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        if (!DOT_ANY_WHITESPACE_REGEX.containsMatchIn(trimmed)) return trimmed

        val collapsed = DOT_ANY_WHITESPACE_REGEX.replace(trimmed, ".")
        // If any whitespace remains outside ". ", it is a multi-word search query
        if (collapsed.any { it.isWhitespace() }) return trimmed

        return if (isClearlyUrlOrDomain(collapsed)) collapsed else trimmed
    }

    private fun isExplicitUrlOrMultiLabelPrefix(tokenEndingWithDot: String): Boolean {
        val withoutTrailingDot = tokenEndingWithDot.dropLast(1)
        if (withoutTrailingDot.isEmpty()) return false
        return withoutTrailingDot.contains("://") ||
            withoutTrailingDot.startsWith("www.", ignoreCase = true) ||
            withoutTrailingDot.contains('.') ||
            withoutTrailingDot.contains('/')
    }

    private fun isClearlyUrlOrDomain(candidate: String): Boolean {
        if (candidate.startsWith("http://", ignoreCase = true) ||
            candidate.startsWith("https://", ignoreCase = true)
        ) {
            val parsed = candidate.toHttpUrlOrNull() ?: return false
            val host = parsed.host
            return host.equals("localhost", ignoreCase = true) || host.contains('.')
        }

        val authorityEnd = candidate.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val hasUrlTail = authorityEnd >= 0
        val authority = if (hasUrlTail) candidate.substring(0, authorityEnd) else candidate
        if (authority.isEmpty()) return false

        val colonIdx = authority.lastIndexOf(':')
        val hasPort = colonIdx > 0
        val host = if (hasPort) {
            val portStr = authority.substring(colonIdx + 1)
            val portNum = portStr.toIntOrNull() ?: return false
            if (portNum !in 1..65535) return false
            authority.substring(0, colonIdx)
        } else {
            authority
        }

        if (isValidIpv4Host(host)) {
            return "http://$candidate".toHttpUrlOrNull() != null
        }

        val labels = host.split('.')
        if (labels.size < 2 || labels.any { !DOMAIN_LABEL_REGEX.matches(it) }) {
            return false
        }

        val tld = labels.last().lowercase(Locale.US)
        if (tld.length < 2 || !tld.all { it in 'a'..'z' }) {
            return false
        }

        if ("https://$candidate".toHttpUrlOrNull() == null) {
            return false
        }

        // Explicit www., port, path/query/hash, or 3+ domain labels (e.g. sub.example.com / example.co.id)
        if (host.startsWith("www.", ignoreCase = true) ||
            hasPort ||
            hasUrlTail ||
            labels.size >= 3
        ) {
            return true
        }

        // Two-label bare candidate ("stem.tld"): verify TLD is recognized and guard honorifics ("dr. strange", "mr. bean")
        val stem = labels.first().lowercase(Locale.US)
        if (stem in HONORIFIC_OR_ABBREV_PREFIXES) {
            return tld in UNAMBIGUOUS_TOP_TLDS
        }

        return tld in RECOGNIZED_GTLDS || (tld.length == 2 && tld !in NON_CCTLDS_TWO_LETTER)
    }

    private fun isValidIpv4Host(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.length in 1..3 &&
                part.all(Char::isDigit) &&
                (part.length == 1 || !part.startsWith('0')) &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }
}
