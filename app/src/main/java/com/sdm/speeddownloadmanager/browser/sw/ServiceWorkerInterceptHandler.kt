package com.sdm.speeddownloadmanager.browser.sw

import android.webkit.WebResourceResponse
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.browser.DetectedMediaItem
import com.sdm.speeddownloadmanager.browser.MediaSniffer
import com.sdm.speeddownloadmanager.browser.grabber.CandidateDecision
import com.sdm.speeddownloadmanager.browser.grabber.DisguisedMediaProber
import com.sdm.speeddownloadmanager.browser.grabber.ProbeRequestContext
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure, framework-agnostic representation of a Service Worker `WebResourceRequest`
 * so [ServiceWorkerInterceptHandler] can be unit-tested cleanly on the JVM.
 */
data class ServiceWorkerRequestData(
    val url: String,
    val method: String? = "GET",
    val requestHeaders: Map<String, String> = emptyMap(),
    val isForMainFrame: Boolean = false
)

/**
 * Pure, testable coordinator for `ServiceWorkerClientCompat.shouldInterceptRequest`.
 *
 * Guarantees:
 * 1. **Fast Synchronous AdBlock Check:** Evaluates built-in lists, custom filter subscriptions,
 *    manual rules, and `@@||` exceptions while respecting global toggle and Per-Site Whitelist.
 * 2. **Non-Blocking Media Sniffing + Virtual-SW Protection:** Always returns `null` synchronously
 *    for allowed requests; skips static assets, analytics, and individual media segments; and
 *    ALWAYS verifies Service Worker media candidates asynchronously via [DisguisedMediaProber] on
 *    [Dispatchers.IO] so virtual SW-only URLs (returning 404/HTML over OkHttp) are cleanly rejected.
 * 3. **Strict Private Mode Isolation:** When the matched tab is Private (or all open tabs are
 *    private), NEVER invokes [cookieProvider] (zero reads from default `CookieManager`), NEVER
 *    persists history/stats, and scopes verified media strictly to that private tab's in-memory list.
 * 4. **HLS Child Suppression:** Respects manifest-driven child HLS suppression both pre-probe and
 *    post-probe so child `video.m3u8` / `audio.m3u8` playlists never leak back in via Service Workers.
 */
class ServiceWorkerInterceptHandler(
    private val tabRegistry: BrowserTabRegistry,
    private val isGlobalAdBlockEnabled: () -> Boolean,
    private val isSiteWhitelisted: (String?) -> Boolean = { AdBlocker.isDomainWhitelisted(it) },
    private val shouldBlockAdRequest: (requestUrl: String, siteUrlOrHost: String?) -> Boolean = { req, site ->
        AdBlocker.shouldBlockResource(req, site)
    },
    private val createBlockedResponse: () -> WebResourceResponse = { AdBlocker.emptyWebResourceResponse() },
    private val disguisedMediaProber: DisguisedMediaProber,
    private val cookieProvider: (url: String) -> String?,
    private val defaultUserAgentProvider: () -> String = { BrowserUserAgentProvider.getMobileUserAgent() },
    private val isHlsChildSuppressed: (tabId: String, url: String) -> Boolean = { _, _ -> false },
    private val onAdBlocked: (tabId: String, isPrivate: Boolean) -> Unit = { _, _ -> },
    private val onMediaVerified: (tabId: String, item: DetectedMediaItem, isPrivate: Boolean) -> Unit = { _, _, _ -> },
    private val probeScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    private val inFlightProbeJobs = ConcurrentHashMap<String, Job>()

    /**
     * Synchronously intercepts a Service Worker request.
     * Returns an empty blocked [WebResourceResponse] for blocked ad/tracker URLs, or `null` for
     * all allowed requests (triggering async verification on [Dispatchers.IO] for media candidates).
     */
    fun handleIntercept(request: ServiceWorkerRequestData): WebResourceResponse? {
        val reqUrl = request.url.trim()
        if (!TabSnapshot.isValidHttpUrl(reqUrl)) return null

        var reqReferer: String? = null
        var reqOrigin: String? = null
        var reqUserAgent: String? = null
        var reqRange: String? = null
        var reqSecFetchDest: String? = null

        for ((key, value) in request.requestHeaders) {
            when {
                key.equals("Referer", ignoreCase = true) -> reqReferer = value
                key.equals("Origin", ignoreCase = true) -> reqOrigin = value
                key.equals("User-Agent", ignoreCase = true) -> reqUserAgent = value
                key.equals("Range", ignoreCase = true) -> reqRange = value
                key.equals("Sec-Fetch-Dest", ignoreCase = true) -> reqSecFetchDest = value
            }
        }

        val cleanReferer = reqReferer?.trim()?.takeIf { it.isNotEmpty() }
        val cleanOrigin = reqOrigin?.trim()?.takeIf { it.isNotEmpty() }
        val resolution = tabRegistry.resolveTargetTab(
            requestUrl = reqUrl,
            referer = cleanReferer,
            origin = cleanOrigin
        )
        val matchedTab = (resolution as? TabResolution.Matched)?.tab
        val isPrivateContext = (matchedTab?.isPrivate == true) || tabRegistry.hasOnlyPrivateTabs()

        // 1. Fast Synchronous AdBlock Check (respects Global Toggle + Per-Site Whitelist + @@|| exceptions)
        val siteHost = matchedTab?.currentHost
            ?: TabSnapshot.normalizeHost(cleanReferer)
            ?: TabSnapshot.normalizeHost(cleanOrigin)
        val siteContextUrl = matchedTab?.currentUrl?.takeIf { it.isNotBlank() }
            ?: cleanReferer
            ?: cleanOrigin
            ?: siteHost

        if (isGlobalAdBlockEnabled()) {
            val whitelisted = !siteHost.isNullOrBlank() && isSiteWhitelisted(siteHost)
            if (!whitelisted && shouldBlockAdRequest(reqUrl, siteContextUrl)) {
                if (matchedTab != null) {
                    onAdBlocked(matchedTab.tabId, isPrivateContext)
                }
                return createBlockedResponse()
            }
        }

        // 2. Non-Blocking Media Sniffing (always return null synchronously for allowed requests)
        val method = request.method?.uppercase(Locale.US)
        val isInspectableMethod = method == null || method == "GET" || method == "HEAD"
        if (!isInspectableMethod || matchedTab == null) {
            return null
        }

        // Fast skip for static assets, analytics, and individual stream segments (.ts, .m4s, .cmfv, .cmfa)
        if (DisguisedMediaProber.isNonMediaOrSegmentUrl(reqUrl)) {
            return null
        }

        // Respect manifest-driven HLS child suppression before probing
        if (isHlsChildSuppressed(matchedTab.tabId, reqUrl)) {
            return null
        }

        val effectiveReferer = cleanReferer ?: matchedTab.currentUrl.takeIf { it.isNotBlank() }
        val effectiveUserAgent = reqUserAgent?.trim()?.takeIf { it.isNotEmpty() }
            ?: defaultUserAgentProvider()

        // STRICT PRIVATE MODE ISOLATION: Never touch default CookieManager in Private Mode!
        val effectiveCookie = if (isPrivateContext) {
            null
        } else {
            runCatching { cookieProvider(reqUrl) }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }

        val probeContext = ProbeRequestContext(
            url = reqUrl,
            mainPageUrl = matchedTab.currentUrl.takeIf { it.isNotBlank() },
            referer = effectiveReferer,
            origin = cleanOrigin,
            userAgent = effectiveUserAgent,
            cookie = effectiveCookie,
            rangeHeader = reqRange?.trim()?.takeIf { it.isNotEmpty() },
            secFetchDest = reqSecFetchDest?.trim()?.takeIf { it.isNotEmpty() }
        )

        val candidateDecision = DisguisedMediaProber.evaluateCandidateStateless(probeContext)
        val isSniffableMedia = candidateDecision != CandidateDecision.SKIP ||
            MediaSniffer.inspect(
                url = reqUrl,
                cookie = null,
                referer = effectiveReferer,
                userAgent = effectiveUserAgent,
                origin = cleanOrigin
            ) != null

        if (!isSniffableMedia) {
            return null
        }

        // VIRTUAL-SW PROTECTION: Always verify EVERY SW media candidate (even .mp4/.m3u8/.mpd/.vtt)
        // asynchronously via DisguisedMediaProber on Dispatchers.IO before surfacing in Media Grabber.
        val tabId = matchedTab.tabId
        val tabIsPrivate = isPrivateContext
        val flightKey = "$tabId|${reqUrl.substringBefore('#')}"
        if (inFlightProbeJobs[flightKey]?.isActive == true) {
            return null
        }

        val job = probeScope.launch(Dispatchers.IO) {
            try {
                val verified = disguisedMediaProber.probe(
                    tabId = tabId,
                    context = probeContext,
                    bypassCandidateFilter = true
                ) ?: return@launch

                // Re-check HLS child suppression (master may have parsed while probe was in flight)
                if (verified.isHls && !verified.isSubtitle && isHlsChildSuppressed(tabId, verified.url)) {
                    return@launch
                }

                // Re-verify tab still exists and did not cross Private <-> Normal boundary
                val latestTab = tabRegistry.getTab(tabId) ?: return@launch
                if (latestTab.isPrivate != tabIsPrivate) {
                    return@launch
                }

                // Ensure Private Mode item carries zero default cookies
                val safeItem = if (tabIsPrivate) {
                    verified.copy(
                        cookie = null,
                        headers = verified.headers.filterKeys { !it.equals("Cookie", ignoreCase = true) }
                    )
                } else {
                    verified
                }

                onMediaVerified(tabId, safeItem, tabIsPrivate)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                AppLog.d(TAG, "SW async media verification skipped for $reqUrl: ${t.message}")
            } finally {
                inFlightProbeJobs.remove(flightKey)
            }
        }
        inFlightProbeJobs[flightKey] = job

        return null
    }

    /**
     * Suspends until all currently scheduled async verification probes finish (useful for tests).
     */
    suspend fun awaitPendingProbes() {
        val snapshot = inFlightProbeJobs.values.toList()
        for (job in snapshot) {
            com.sdm.speeddownloadmanager.util.runSuspendCatching { job.join() }
        }
    }

    fun cancelTabProbes(tabId: String) {
        val prefix = "$tabId|"
        inFlightProbeJobs.keys.filter { it.startsWith(prefix) }.forEach { key ->
            inFlightProbeJobs.remove(key)?.cancel()
        }
    }

    fun cancelAllProbes() {
        val jobs = inFlightProbeJobs.values.toList()
        inFlightProbeJobs.clear()
        jobs.forEach { it.cancel() }
    }

    companion object {
        private const val TAG = "SDM_SW"
    }
}
