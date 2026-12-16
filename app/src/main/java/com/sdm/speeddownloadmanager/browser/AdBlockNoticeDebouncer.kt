package com.sdm.speeddownloadmanager.browser

import java.net.URI
import java.util.Locale

/**
 * Pure, thread-safe rate-limiter and per-host/per-page-load deduplicator for AdBlock notices
 * (e.g., `"Redirect eksternal diblokir"`, `"Pengalihan iklan diblokir"`, popup-blocked notices).
 *
 * Guarantees:
 * - No AdBlock notice can flash more than once within [cooldownMs] (default 5 seconds).
 * - Identical non-action notices (such as `"Redirect eksternal diblokir"`) are shown at most once
 *   per host per page load on a given tab, instead of flashing repeatedly on every tap.
 * - Navigating to a new page load resets the per-page-load dedup state for that tab while still
 *   honoring [cooldownMs].
 */
class AdBlockNoticeDebouncer(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class PageNoticeKey(
        val tabId: String,
        val host: String,
        val pageGeneration: Long,
        val message: String
    )

    private val lock = Any()
    private var lastShownAtMs: Long = Long.MIN_VALUE
    private val pageGenerationByTab = HashMap<String, Long>()
    private val shownKeys = HashSet<PageNoticeKey>()

    fun onPageLoadStarted(tabId: String) {
        synchronized(lock) {
            val nextGen = (pageGenerationByTab[tabId] ?: 0L) + 1L
            pageGenerationByTab[tabId] = nextGen
            shownKeys.removeAll { it.tabId == tabId }
        }
    }

    fun clearTab(tabId: String) {
        synchronized(lock) {
            pageGenerationByTab.remove(tabId)
            shownKeys.removeAll { it.tabId == tabId }
        }
    }

    fun reset() {
        synchronized(lock) {
            lastShownAtMs = Long.MIN_VALUE
            pageGenerationByTab.clear()
            shownKeys.clear()
        }
    }

    /**
     * Returns `true` if the AdBlock notice should be presented to the user now, or `false` if it
     * should be suppressed by the cooldown or per-host/per-page-load deduplicator.
     */
    fun shouldShowNotice(
        tabId: String? = null,
        hostOrUrl: String? = null,
        message: String,
        hasAction: Boolean = false
    ): Boolean {
        synchronized(lock) {
            val now = clockMs()
            if (lastShownAtMs != Long.MIN_VALUE && (now - lastShownAtMs) in 0L until cooldownMs) {
                return false
            }

            if (!hasAction) {
                val resolvedTabId = tabId.orEmpty()
                val normalizedHost = normalizeHost(hostOrUrl)
                val generation = pageGenerationByTab[resolvedTabId] ?: 0L
                val key = PageNoticeKey(
                    tabId = resolvedTabId,
                    host = normalizedHost,
                    pageGeneration = generation,
                    message = message
                )
                if (!shownKeys.add(key)) {
                    return false
                }
            }

            lastShownAtMs = now
            return true
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 5_000L

        internal fun normalizeHost(rawUrlOrHost: String?): String {
            val trimmed = rawUrlOrHost?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            val host = if (trimmed.contains("://")) {
                runCatching { URI(trimmed).host }.getOrNull().orEmpty()
            } else {
                trimmed.substringBefore('/').substringBefore(':')
            }
            return host.lowercase(Locale.US).trim('.').removePrefix("www.")
        }
    }
}
