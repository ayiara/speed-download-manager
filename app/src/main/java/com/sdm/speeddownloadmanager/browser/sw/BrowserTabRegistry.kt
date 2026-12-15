package com.sdm.speeddownloadmanager.browser.sw

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Immutable snapshot of an open Speed Browser tab used by the Service Worker interception layer
 * without touching UI/Compose state or holding locks on the WebView IO thread.
 */
data class TabSnapshot(
    val tabId: String,
    val currentUrl: String,
    val currentHost: String?,
    val isPrivate: Boolean,
    val isActive: Boolean,
    val updatedAtMs: Long
) {
    val hasValidHttpPage: Boolean
        get() = isValidHttpUrl(currentUrl)

    companion object {
        fun isValidHttpUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val trimmed = url.trim()
            return trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
        }

        fun normalizeHost(rawUrlOrHost: String?): String? {
            if (rawUrlOrHost.isNullOrBlank()) return null
            val trimmed = rawUrlOrHost.trim()
            val parsed = trimmed.toHttpUrlOrNull()
                ?: if (!trimmed.contains("://")) "https://$trimmed".toHttpUrlOrNull() else null
            val host = parsed?.host?.trim()?.lowercase(Locale.US)?.trimEnd('.')
                ?: return null
            return host.takeIf { it.isNotEmpty() }
        }
    }
}

enum class TabMatchReason {
    REFERER_HOST,
    ORIGIN_HOST,
    ACTIVE_TAB_FALLBACK
}

sealed interface TabResolution {
    data class Matched(
        val tab: TabSnapshot,
        val reason: TabMatchReason
    ) : TabResolution

    data object Unmatched : TabResolution
}

/**
 * Lock-free readable, thread-safe snapshot registry of open Speed Browser tabs.
 *
 * Writes synchronize on a tiny internal copy-on-write list (at most 8 tabs), while reads from
 * `ServiceWorkerClientCompat.shouldInterceptRequest` perform a single volatile reference load.
 */
class BrowserTabRegistry(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val writeLock = Any()
    private val snapshotsRef = AtomicReference<List<TabSnapshot>>(emptyList())

    fun snapshot(): List<TabSnapshot> = snapshotsRef.get()

    fun getTab(tabId: String): TabSnapshot? =
        snapshotsRef.get().firstOrNull { it.tabId == tabId }

    fun hasOnlyPrivateTabs(): Boolean {
        val current = snapshotsRef.get()
        return current.isNotEmpty() && current.all { it.isPrivate }
    }

    /**
     * Atomically replaces the registry snapshot from the full tab list, preserving `updatedAtMs`
     * for tabs whose URL/active state did not change.
     */
    fun syncTabs(tabs: List<TabSnapshot>) {
        synchronized(writeLock) {
            val prevById = snapshotsRef.get().associateBy { it.tabId }
            val now = clockMs()
            val normalized = tabs.map { incoming ->
                val prev = prevById[incoming.tabId]
                val effectiveUpdatedAt = if (incoming.updatedAtMs > 0L) {
                    incoming.updatedAtMs
                } else if (prev != null &&
                    prev.currentUrl == incoming.currentUrl &&
                    prev.isActive == incoming.isActive &&
                    prev.isPrivate == incoming.isPrivate
                ) {
                    prev.updatedAtMs
                } else {
                    now
                }
                incoming.copy(
                    currentHost = incoming.currentHost ?: TabSnapshot.normalizeHost(incoming.currentUrl),
                    updatedAtMs = effectiveUpdatedAt
                )
            }
            snapshotsRef.set(normalized)
        }
    }

    fun upsertTab(
        tabId: String,
        currentUrl: String,
        isPrivate: Boolean,
        isActive: Boolean,
        updatedAtMs: Long = clockMs()
    ) {
        synchronized(writeLock) {
            val current = snapshotsRef.get()
            val updated = ArrayList<TabSnapshot>(current.size + 1)
            var found = false
            for (existing in current) {
                if (existing.tabId == tabId) {
                    found = true
                    updated.add(
                        TabSnapshot(
                            tabId = tabId,
                            currentUrl = currentUrl.trim(),
                            currentHost = TabSnapshot.normalizeHost(currentUrl),
                            isPrivate = isPrivate,
                            isActive = isActive,
                            updatedAtMs = updatedAtMs
                        )
                    )
                } else {
                    updated.add(
                        if (isActive && existing.isActive) {
                            existing.copy(isActive = false)
                        } else {
                            existing
                        }
                    )
                }
            }
            if (!found) {
                updated.add(
                    TabSnapshot(
                        tabId = tabId,
                        currentUrl = currentUrl.trim(),
                        currentHost = TabSnapshot.normalizeHost(currentUrl),
                        isPrivate = isPrivate,
                        isActive = isActive,
                        updatedAtMs = updatedAtMs
                    )
                )
            }
            snapshotsRef.set(updated)
        }
    }

    fun setActiveTab(tabId: String, updatedAtMs: Long = clockMs()) {
        synchronized(writeLock) {
            val current = snapshotsRef.get()
            if (current.none { it.tabId == tabId }) return
            val updated = current.map { tab ->
                when {
                    tab.tabId == tabId -> tab.copy(isActive = true, updatedAtMs = updatedAtMs)
                    tab.isActive -> tab.copy(isActive = false)
                    else -> tab
                }
            }
            snapshotsRef.set(updated)
        }
    }

    fun updateTabNavigation(tabId: String, newUrl: String, updatedAtMs: Long = clockMs()) {
        synchronized(writeLock) {
            val current = snapshotsRef.get()
            val trimmed = newUrl.trim()
            val host = TabSnapshot.normalizeHost(trimmed)
            val updated = current.map { tab ->
                if (tab.tabId == tabId) {
                    tab.copy(
                        currentUrl = trimmed,
                        currentHost = host,
                        updatedAtMs = updatedAtMs
                    )
                } else {
                    tab
                }
            }
            snapshotsRef.set(updated)
        }
    }

    fun removeTab(tabId: String) {
        synchronized(writeLock) {
            val current = snapshotsRef.get()
            val filtered = current.filterNot { it.tabId == tabId }
            snapshotsRef.set(filtered)
        }
    }

    fun clear() {
        synchronized(writeLock) {
            snapshotsRef.set(emptyList())
        }
    }

    /**
     * Resolves which Speed Browser tab owns a Service Worker request:
     * 1. Match normalized host from [referer] (preferred) or [origin] against open tabs
     *    (if multiple match, prefer active tab, else most recently updated).
     * 2. If no host matches (e.g., cross-origin CDN), fall back to the currently active tab ONLY
     *    if it holds a valid `http://` or `https://` page; otherwise return [TabResolution.Unmatched].
     * 3. Never cross the Private Mode <-> Normal Mode boundary when [expectedPrivateMode] is set,
     *    and never fall back to a normal tab when the request clearly belongs to an isolated mode.
     */
    fun resolveTargetTab(
        requestUrl: String,
        referer: String?,
        origin: String?,
        expectedPrivateMode: Boolean? = null
    ): TabResolution {
        if (!TabSnapshot.isValidHttpUrl(requestUrl)) {
            return TabResolution.Unmatched
        }
        val tabs = snapshotsRef.get()
        if (tabs.isEmpty()) return TabResolution.Unmatched

        val eligibleTabs = if (expectedPrivateMode != null) {
            tabs.filter { it.isPrivate == expectedPrivateMode }
        } else {
            tabs
        }
        if (eligibleTabs.isEmpty()) return TabResolution.Unmatched

        // 1a. Match normalized host from Referer (preferred)
        val refererHost = TabSnapshot.normalizeHost(referer)
        if (refererHost != null) {
            val refererMatches = eligibleTabs.filter { tab ->
                tab.hasValidHttpPage && hostsMatch(tab.currentHost, refererHost)
            }
            selectBestMatch(refererMatches)?.let { best ->
                return TabResolution.Matched(best, TabMatchReason.REFERER_HOST)
            }
        }

        // 1b. Match normalized host from Origin
        val originHost = TabSnapshot.normalizeHost(origin)
        if (originHost != null) {
            val originMatches = eligibleTabs.filter { tab ->
                tab.hasValidHttpPage && hostsMatch(tab.currentHost, originHost)
            }
            selectBestMatch(originMatches)?.let { best ->
                return TabResolution.Matched(best, TabMatchReason.ORIGIN_HOST)
            }
        }

        // 2. Fallback to active tab ONLY if it holds a valid http:// or https:// page
        val activeTab = eligibleTabs.firstOrNull { it.isActive && it.hasValidHttpPage }
            ?: return TabResolution.Unmatched

        return TabResolution.Matched(activeTab, TabMatchReason.ACTIVE_TAB_FALLBACK)
    }

    private fun selectBestMatch(candidates: List<TabSnapshot>): TabSnapshot? {
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates[0]
        return candidates.firstOrNull { it.isActive }
            ?: candidates.maxByOrNull { it.updatedAtMs }
    }

    private fun hostsMatch(tabHost: String?, candidateHost: String): Boolean {
        if (tabHost.isNullOrBlank()) return false
        return tabHost.equals(candidateHost, ignoreCase = true)
    }
}
