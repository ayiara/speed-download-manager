package com.sdm.speeddownloadmanager.browser

import android.webkit.WebView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AntiPopunderScriptTest {

    @Before
    fun setUp() {
        AdBlocker.updateWhitelistedDomains(emptySet())
    }

    @After
    fun tearDown() {
        AdBlocker.updateWhitelistedDomains(emptySet())
    }

    @Test
    fun scriptContainsDocumentStartIdempotencyAndPrototypeLocks() {
        val js = AntiPopunderScript.SCRIPT
        assertEquals(js, AntiPopunderScript.getInjectionJs())
        assertEquals(setOf("*"), AntiPopunderScript.ALL_ORIGIN_RULES)

        // Must NOT bail out when document.documentElement is still null at document_start
        assertTrue(js.contains("if (!window || !document) return;"))
        assertFalse(js.contains("if (!window || !document || !document.documentElement) return;"))

        // Idempotent per-window guard
        assertTrue(js.contains("window.__sdmAntiPopunderInstalled"))

        // Early prototype locks for popups, anchors, forms, and dispatchEvent
        assertTrue(js.contains("lockFunctionProperty(window, 'open'"))
        assertTrue(js.contains("lockFunctionProperty(Window.prototype, 'open'"))
        assertTrue(js.contains("lockFunctionProperty(HTMLAnchorElement.prototype, 'click'"))
        assertTrue(js.contains("lockFunctionProperty(HTMLFormElement.prototype, 'submit'"))
        assertTrue(js.contains("lockFunctionProperty(HTMLFormElement.prototype, 'requestSubmit'"))
        assertTrue(js.contains("lockFunctionProperty(EventTarget.prototype, 'dispatchEvent'"))
        assertTrue(js.contains("shouldBlockSyntheticFormSubmit"))
        assertTrue(js.contains("window.parent"))
        assertTrue(js.contains("window.top"))
    }

    @Test
    fun scriptContainsPointerdownSameOriginSnapshotAndRecoveryHooks() {
        val js = AntiPopunderScript.SCRIPT

        // Capture-phase listeners registered directly on window ahead of page scripts
        assertTrue(js.contains("window.addEventListener('pointerdown', onPreTapCapture, true)"))
        assertTrue(js.contains("window.addEventListener('touchstart', onPreTapCapture, true)"))
        assertTrue(js.contains("window.addEventListener('click', onCaptureClick, true)"))

        // Original href/target snapshot & restoration + 1st-tap navigation recovery
        assertTrue(js.contains("originalHref: anchor.href"))
        assertTrue(js.contains("restoreAnchorIfMutated"))
        assertTrue(js.contains("window.location.assign(targetHref)"))
        assertTrue(js.contains("window.__sdmNotifyNativeRedirectBlocked"))
    }

    @Test
    fun scriptContainsIframeOverlayHeuristicsPlayForwardingAndSafetyGuards() {
        val js = AntiPopunderScript.SCRIPT

        // Iframe detection, >=50% coverage / video overlap heuristics, scheduled sweeps
        assertTrue(js.contains("window.self !== window.top"))
        assertTrue(js.contains("rect.width >= (vw * 0.50) && rect.height >= (vh * 0.50)"))
        assertTrue(js.contains("overlapsAnyVideo(rect)"))
        assertTrue(js.contains("var delays = [300, 1000]"))

        // Play control forwarding with recursion guard
        assertTrue(js.contains(".vjs-big-play-button"))
        assertTrue(js.contains(".jw-icon-display"))
        assertTrue(js.contains(".plyr__control--overlaid"))
        assertTrue(js.contains("isForwardingTap"))
        assertTrue(js.contains("forwardTapToPlayTarget"))

        // Strict safety guards protecting video/audio/icons/buttons/forms/menus/modals
        assertTrue(js.contains("'VIDEO': 1, 'AUDIO': 1"))
        assertTrue(js.contains("'SVG': 1, 'IMG': 1, 'PICTURE': 1"))
        assertTrue(js.contains("'FORM': 1"))
        assertTrue(js.contains("aria-modal"))
        assertTrue(js.contains("isProtectedFromOverlayDefusal"))
    }

    @Test
    fun documentStartController_attachesDetachesAndReattachesOnPauseAdBlockToggle() {
        val attachCalls = mutableListOf<Triple<Any, String, Set<String>>>()
        var removeCount = 0

        val controller = DocumentStartAntiPopunderController<Any>(
            isDocumentStartSupported = { true },
            attachScript = { target, script, origins ->
                attachCalls.add(Triple(target, script, origins))
                AntiPopunderScriptHandle { removeCount++ }
            }
        )

        val tabId = "tab-1"
        val webView = Any()

        // 1. Initial load on non-paused host with AdBlock enabled -> attaches once with setOf("*")
        assertTrue(controller.syncTab(tabId, webView, shouldAttach = true))
        assertEquals(1, attachCalls.size)
        assertEquals(AntiPopunderScript.SCRIPT, attachCalls[0].second)
        assertEquals(setOf("*"), attachCalls[0].third)
        assertEquals(0, removeCount)
        assertTrue(controller.isAttached(tabId, webView))

        // 2. Idempotent re-sync does not attach duplicate handlers
        assertTrue(controller.syncTab(tabId, webView, shouldAttach = true))
        assertEquals(1, attachCalls.size)
        assertEquals(0, removeCount)

        // 3. Pause AdBlock on this site -> detaches via ScriptHandler.remove()
        assertFalse(controller.syncTab(tabId, webView, shouldAttach = false))
        assertEquals(1, removeCount)
        assertFalse(controller.isAttached(tabId, webView))

        // 4. Redundant detach while paused is a no-op
        assertFalse(controller.syncTab(tabId, webView, shouldAttach = false))
        assertEquals(1, removeCount)

        // 5. Resume AdBlock or navigate to non-paused host -> re-attaches cleanly
        assertTrue(controller.syncTab(tabId, webView, shouldAttach = true))
        assertEquals(2, attachCalls.size)
        assertTrue(controller.isAttached(tabId, webView))

        // 6. Recreated WebView for same tab (e.g. renderer crash recovery) replaces old handler
        val recreatedWebView = Any()
        assertTrue(controller.syncTab(tabId, recreatedWebView, shouldAttach = true))
        assertEquals(2, removeCount)
        assertEquals(3, attachCalls.size)
        assertFalse(controller.isAttached(tabId, webView))
        assertTrue(controller.isAttached(tabId, recreatedWebView))

        // 7. Global cleanup detaches remaining handlers
        controller.detachAll()
        assertEquals(3, removeCount)
        assertEquals(0, controller.attachedTabCount())
    }

    @Test
    fun documentStartController_integratesWithSiteWhitelistTransitions() {
        var attachCount = 0
        var detachCount = 0
        val controller = DocumentStartAntiPopunderController<Any>(
            isDocumentStartSupported = { true },
            attachScript = { _, _, _ ->
                attachCount++
                AntiPopunderScriptHandle { detachCount++ }
            }
        )

        val tabId = "tab-oppa"
        val fakeWebView = Any()
        val oppaUrl = "https://oppadrama.io/series"
        val otherUrl = "https://otherdrama.example/watch"

        fun isEffective(globalEnabled: Boolean, url: String): Boolean {
            return globalEnabled && !AdBlocker.isDomainWhitelisted(url)
        }

        // Attached initially on oppadrama.io
        assertTrue(controller.syncTab(tabId, fakeWebView, isEffective(true, oppaUrl)))
        assertEquals(1, attachCount)
        assertEquals(0, detachCount)

        // Pause AdBlock on oppadrama.io -> detached
        AdBlocker.updateWhitelistedDomains(setOf("oppadrama.io"))
        assertFalse(controller.syncTab(tabId, fakeWebView, isEffective(true, oppaUrl)))
        assertEquals(1, detachCount)

        // Navigate same tab to a non-paused host -> re-attached
        assertTrue(controller.syncTab(tabId, fakeWebView, isEffective(true, otherUrl)))
        assertEquals(2, attachCount)

        // Disable AdBlock globally -> detached
        assertFalse(controller.syncTab(tabId, fakeWebView, isEffective(false, otherUrl)))
        assertEquals(2, detachCount)

        // Re-enable AdBlock globally on non-paused host -> re-attached
        assertTrue(controller.syncTab(tabId, fakeWebView, isEffective(true, otherUrl)))
        assertEquals(3, attachCount)
    }

    @Test
    fun documentStartController_returnsFalseForFallbackWhenUnsupported() {
        var attachCount = 0
        val controller = DocumentStartAntiPopunderController<Any>(
            isDocumentStartSupported = { false },
            attachScript = { _, _, _ ->
                attachCount++
                AntiPopunderScriptHandle {}
            }
        )

        val fakeWebView = Any()
        assertFalse(controller.isSupported)
        assertFalse(controller.syncTab("tab-legacy", fakeWebView, shouldAttach = true))
        assertFalse(controller.isAttached("tab-legacy", fakeWebView))
        assertEquals(0, attachCount)
    }

    @Test
    fun hijackedGestureCrossDomainRedirect_blocksHijacksAndAllowsVisibleExternalLinks() {
        val currentPage = "https://oppadrama.io/drama-list"

        // 1. User tapped a same-site link, yet JS redirected main frame cross-origin -> BLOCK
        assertTrue(
            AdBlocker.isHijackedGestureCrossDomainRedirect(
                currentPageUrl = currentPage,
                targetUrl = "https://rotating-popunder-987.xyz/offer",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitTestExtra = "https://oppadrama.io/episode-27",
                tabBlockedAdsCount = 0
            )
        )

        // 2. User intentionally tapped a visible external link -> ALLOW
        assertFalse(
            AdBlocker.isHijackedGestureCrossDomainRedirect(
                currentPageUrl = currentPage,
                targetUrl = "https://mydramalist.com/12345-show",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitTestExtra = "https://mydramalist.com/12345-show",
                tabBlockedAdsCount = 5
            )
        )

        // 3. Tapping Play inside video iframe (UNKNOWN_TYPE) on streaming site triggers cross-origin jump -> BLOCK
        assertTrue(
            AdBlocker.isHijackedGestureCrossDomainRedirect(
                currentPageUrl = "https://oppadrama.io/watch/episode-27",
                targetUrl = "https://unknown-offer-redirect.xyz/go",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                tabBlockedAdsCount = 1
            )
        )

        // 4. Clean non-streaming site button navigation (UNKNOWN_TYPE, 0 blocked ads) -> ALLOW
        assertFalse(
            AdBlocker.isHijackedGestureCrossDomainRedirect(
                currentPageUrl = "https://example.org/docs",
                targetUrl = "https://kotlinlang.org/docs/home.html",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                tabBlockedAdsCount = 0
            )
        )

        // 5. Protected media & trusted OAuth flows -> ALWAYS ALLOW
        assertFalse(
            AdBlocker.isHijackedGestureCrossDomainRedirect(
                currentPageUrl = currentPage,
                targetUrl = "https://cdn-media.example/video/master.m3u8",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                tabBlockedAdsCount = 4
            )
        )
        assertFalse(
            AdBlocker.isHijackedGestureCrossDomainRedirect(
                currentPageUrl = currentPage,
                targetUrl = "https://accounts.google.com/o/oauth2/v2/auth",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                tabBlockedAdsCount = 4
            )
        )
    }

    @Test
    fun earlyExitAllowlist_skipsTrustedSearchAndCaptchaHostsWithoutSkippingAdsOrStreamingSites() {
        val skippedHosts = listOf(
            "www.google.com",
            "google.com",
            "www.google.co.id",
            "google.co.uk",
            "www.google.co.jp",
            "www.google.com.sg",
            "www.google.com.my",
            "www.google.com.au",
            "www.google.de",
            "www.google.fr",
            "accounts.google.com",
            "https://www.google.com/search?q=android",
            "https://www.google.com/sorry/index",
            "recaptcha.net",
            "www.recaptcha.net",
            "gstatic.com",
            "www.gstatic.com",
            "challenges.cloudflare.com",
            "hcaptcha.com",
            "js.hcaptcha.com",
            "newassets.hcaptcha.com",
            "arkoselabs.com",
            "client-api.arkoselabs.com",
            "funcaptcha.com",
            "bing.com",
            "www.bing.com",
            "duckduckgo.com",
            "search.brave.com",
            "startpage.com",
            "ecosia.org",
            "search.yahoo.com"
        )
        skippedHosts.forEach { hostOrUrl ->
            assertTrue(
                "Expected AntiPopunderScript to skip trusted search/CAPTCHA host: $hostOrUrl",
                AntiPopunderScript.shouldSkipForHost(hostOrUrl)
            )
        }

        val activeHosts = listOf(
            "oppadrama.io",
            "https://oppadrama.io/watch/episode-1",
            "abyssplayer.example",
            "embed.abyssplayer.net",
            "pagead2.googlesyndication.com",
            "pagead2.google.com",
            "googleads.g.doubleclick.net",
            "googleads.google.com",
            "tpc.googlesyndication.com",
            "tpc.google.com",
            "adservice.google.com",
            "adservice.google.co.id",
            "partner.googleadservices.com",
            "evil-google.com",
            "www.evil-google.com",
            "google.com.evil.example"
        )
        activeHosts.forEach { hostOrUrl ->
            assertFalse(
                "Expected AntiPopunderScript to stay active on non-trusted or ad host: $hostOrUrl",
                AntiPopunderScript.shouldSkipForHost(hostOrUrl)
            )
        }
    }

    @Test
    fun scriptEarlyExitAppearsBeforeAnyPrototypeWrappingOrEventListeners() {
        val js = AntiPopunderScript.SCRIPT

        val earlyExitIndex = js.indexOf("if (host && isTrustedSearchOrCaptchaHost(host))")
        val installedFlagIndex = js.indexOf("window.__sdmAntiPopunderInstalled = true;")
        val windowOpenLockIndex = js.indexOf("lockFunctionProperty(window, 'open'")
        val anchorClickLockIndex = js.indexOf("lockFunctionProperty(HTMLAnchorElement.prototype, 'click'")
        val formSubmitLockIndex = js.indexOf("lockFunctionProperty(HTMLFormElement.prototype, 'submit'")
        val dispatchEventLockIndex = js.indexOf("lockFunctionProperty(EventTarget.prototype, 'dispatchEvent'")
        val pointerDownListenerIndex = js.indexOf("window.addEventListener('pointerdown'")

        assertTrue("Early exit check must exist in SCRIPT", earlyExitIndex > 0)
        assertTrue(earlyExitIndex < installedFlagIndex)
        assertTrue(earlyExitIndex < windowOpenLockIndex)
        assertTrue(earlyExitIndex < anchorClickLockIndex)
        assertTrue(earlyExitIndex < formSubmitLockIndex)
        assertTrue(earlyExitIndex < dispatchEventLockIndex)
        assertTrue(earlyExitIndex < pointerDownListenerIndex)

        // Verify CAPTCHA, search engines, and Google ad subdomain exclusions exist in JS script
        assertTrue(js.contains("isExcludedGoogleAdHost"))
        assertTrue(js.contains("partner.googleadservices.com"))
        assertTrue(js.contains("challenges.cloudflare.com"))
        assertTrue(js.contains("hcaptcha.com"))
        assertTrue(js.contains("arkoselabs.com"))
        assertTrue(js.contains("funcaptcha.com"))
        assertTrue(js.contains("search.brave.com"))
        assertTrue(js.contains("startpage.com"))
        assertTrue(js.contains("ecosia.org"))
        assertTrue(js.contains("search.yahoo.com"))
    }

    @Test
    fun isTrustedSearchOrCaptchaUrl_matchesSearchAndCaptchaPagesAndRejectsStreamingOrAdSubdomains() {
        val trustedUrls = listOf(
            "https://www.google.com/search?q=speed+download+manager",
            "https://www.google.co.id/search?q=android",
            "https://www.google.co.uk/",
            "https://www.google.de/search?q=test",
            "https://www.google.com/sorry/index",
            "https://accounts.google.com/ServiceLogin",
            "https://www.gstatic.com/recaptcha/releases/v1/recaptcha__en.js",
            "https://www.recaptcha.net/recaptcha/api2/anchor",
            "https://challenges.cloudflare.com/turnstile/v0/api.js",
            "https://hcaptcha.com/1/api.js",
            "https://js.hcaptcha.com/1/api.js",
            "https://newassets.hcaptcha.com/captcha/v1/static/hcaptcha.html",
            "https://client-api.arkoselabs.com/v2/api.js",
            "https://cdn.funcaptcha.com/fc/api/",
            "https://www.bing.com/search?q=kotlin",
            "https://duckduckgo.com/?q=kotlin",
            "https://search.brave.com/search?q=kotlin",
            "https://www.startpage.com/do/search",
            "https://www.ecosia.org/search?q=kotlin",
            "https://search.yahoo.com/search?p=kotlin"
        )
        trustedUrls.forEach { url ->
            assertTrue(
                "Expected isTrustedSearchOrCaptchaUrl=true for $url",
                AntiPopunderScript.isTrustedSearchOrCaptchaUrl(url)
            )
            assertTrue(
                "Expected isTrustedSearchOrCaptchaHost=true for $url",
                AntiPopunderScript.isTrustedSearchOrCaptchaHost(url)
            )
        }

        val nonTrustedUrls = listOf(
            null,
            "",
            "   ",
            "https://oppadrama.io/nonton/episode-1/",
            "https://embed.abyssplayer.net/e/abc123",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://pagead2.google.com/pagead/viewthroughconversion/",
            "https://googleads.g.doubleclick.net/pagead/ads",
            "https://googleads.google.com/ads",
            "https://tpc.googlesyndication.com/simgad/123",
            "https://tpc.google.com/frame",
            "https://adservice.google.com/adsid/integrator.js",
            "https://partner.googleadservices.com/gampad/ads",
            "https://evil-google.com/search?q=test",
            "https://google.com.evil.example/search?q=test"
        )
        nonTrustedUrls.forEach { url ->
            assertFalse(
                "Expected isTrustedSearchOrCaptchaUrl=false for $url",
                AntiPopunderScript.isTrustedSearchOrCaptchaUrl(url)
            )
        }
    }
}
