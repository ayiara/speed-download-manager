package com.sdm.speeddownloadmanager.browser

import android.app.Application
import android.webkit.WebView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AdBlockerTest {

    @After
    fun tearDown() {
        AdBlocker.updateWhitelistedDomains(emptySet())
        AdBlocker.clearCustomFilterRules()
        AdBlocker.clearSubscribedSnapshot()
    }

    @Test
    fun isAdUrl_blocksKnownAdDomainsAndSubdomains() {
        assertTrue(AdBlocker.isAdUrl("https://doubleclick.net/pixel"))
        assertTrue(AdBlocker.isAdUrl("https://googleads.g.doubleclick.net/pagead/ads"))
        assertTrue(AdBlocker.isAdUrl("https://cdn.popads.net/pop.js"))
        assertTrue(AdBlocker.isAdUrl("https://sub.adsterra.com/banner"))
        assertTrue(AdBlocker.isAdUrl("https://effectivegatecpm.com/go"))
        assertFalse(AdBlocker.isAdUrl("https://example.com/articles/tech"))
    }

    @Test
    fun isAdUrl_and_isSpamRedirectUrl_blockSpamRedirectPatterns() {
        val apiTokenRedirect = "https://tracker.example.org/api/users?token=abc123def"
        val apiV2TokenRedirect = "https://tracker.example.org/api/v2/users?token=xyz987"
        val referralCodeRedirect = "https://promo.example.org/landing?referral_code=spam42"
        val afuRedirect = "https://randomhost.net/afu.php?zoneid=999"
        val redirectHop = "https://randomhost.net/redirect?dest=https%3A%2F%2Fevil.test"

        assertTrue(AdBlocker.isAdUrl(apiTokenRedirect))
        assertTrue(AdBlocker.isSpamRedirectUrl(apiTokenRedirect))
        assertTrue(AdBlocker.isSpamRedirectUrl(apiV2TokenRedirect))

        assertTrue(AdBlocker.isAdUrl(referralCodeRedirect))
        assertTrue(AdBlocker.isSpamRedirectUrl(referralCodeRedirect))

        assertTrue(AdBlocker.isAdUrl(afuRedirect))
        assertTrue(AdBlocker.isSpamRedirectUrl(afuRedirect))
        assertTrue(AdBlocker.isSpamRedirectUrl(redirectHop))

        assertTrue(AdBlocker.shouldExcludeFromHistory(apiTokenRedirect))
        assertTrue(AdBlocker.shouldExcludeFromHistory(referralCodeRedirect))
        assertFalse(AdBlocker.shouldExcludeFromHistory("https://example.com/watch?v=123"))
    }

    @Test
    fun isAdUrl_doesNotBlockProtectedMediaUrls() {
        assertFalse(AdBlocker.isAdUrl("https://cdn.doubleclick.net/media/stream.m3u8"))
        assertFalse(AdBlocker.isAdUrl("https://cdn.popads.net/video/clip.mp4"))
        assertFalse(AdBlocker.isAdUrl("https://cdn.adsterra.com/seg001.ts"))
    }

    @Test
    fun googleSearchClicksAndOrganic302Redirects_areAllowedOnFirstClick() {
        val googleSearch = "https://www.google.com/search?q=android"
        val wikipediaTarget = "https://www.wikipedia.org/wiki/Android"
        val googleOrganicUrlWrapper =
            "https://www.google.com/url?sa=t&url=https%3A%2F%2Fexample.com%2Farticle"
        val googleIdOrganicWrapper =
            "https://www.google.co.id/url?q=https%3A%2F%2Fexample.com%2Fnews&sa=U"

        // 1. 302 redirect dari Google Search ke hasil organik dengan gesture -> LOLOS
        assertFalse(
            AdBlocker.isAutoCrossDomainRedirect(
                currentPageUrl = googleSearch,
                targetUrl = wikipediaTarget,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = true
            )
        )
        assertFalse(
            AdBlocker.shouldBlockNavigation(
                currentPageUrl = googleSearch,
                targetUrl = wikipediaTarget,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = true
            )
        )
        assertFalse(
            AdBlocker.shouldMarkGesturelessRedirect(
                currentPageUrl = googleSearch,
                targetUrl = wikipediaTarget,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = true
            )
        )

        // 2. Bahkan jika WebView menjatuhkan flag gesture saat 302 dari Google Search -> LOLOS
        assertFalse(
            AdBlocker.shouldBlockNavigation(
                currentPageUrl = googleSearch,
                targetUrl = wikipediaTarget,
                hasGesture = false,
                isForMainFrame = true,
                isRedirect = true
            )
        )
        assertFalse(
            AdBlocker.shouldMarkGesturelessRedirect(
                currentPageUrl = googleSearch,
                targetUrl = wikipediaTarget,
                hasGesture = false,
                isForMainFrame = true,
                isRedirect = true
            )
        )

        // 3. Tautan perantara google.*/url?... menuju situs organik bersih -> LOLOS
        assertFalse(AdBlocker.isAdUrl(googleOrganicUrlWrapper))
        assertFalse(AdBlocker.isSpamRedirectUrl(googleOrganicUrlWrapper))
        assertFalse(
            AdBlocker.shouldBlockNavigation(
                currentPageUrl = googleSearch,
                targetUrl = googleOrganicUrlWrapper,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = false
            )
        )
        assertFalse(
            AdBlocker.shouldMarkGesturelessRedirect(
                currentPageUrl = googleSearch,
                targetUrl = googleOrganicUrlWrapper,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = false
            )
        )
        assertFalse(
            AdBlocker.shouldBlockNavigation(
                currentPageUrl = "https://www.google.co.id/search?q=berita",
                targetUrl = googleIdOrganicWrapper,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = false
            )
        )

        // 4. Tautan iklan/spam yang menyamar di dalam google.*/url?... -> TETAP DIBLOKIR
        val disguisedAdGoogleUrl =
            "https://www.google.com/url?sa=t&url=https%3A%2F%2Fdoubleclick.net%2Fclick"
        val disguisedSpamGoogleUrl =
            "https://www.google.com/url?q=https%3A%2F%2Ftracker.example.org%2Fapi%2Fusers%3Ftoken%3Dabc123"
        assertTrue(AdBlocker.isAdUrl(disguisedAdGoogleUrl))
        assertTrue(
            AdBlocker.shouldBlockNavigation(
                currentPageUrl = googleSearch,
                targetUrl = disguisedAdGoogleUrl,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = false
            )
        )
        assertTrue(
            AdBlocker.shouldMarkGesturelessRedirect(
                currentPageUrl = googleSearch,
                targetUrl = disguisedAdGoogleUrl,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = false
            )
        )
        assertTrue(AdBlocker.isSpamRedirectUrl(disguisedSpamGoogleUrl))
        assertTrue(
            AdBlocker.shouldBlockNavigation(
                currentPageUrl = googleSearch,
                targetUrl = disguisedSpamGoogleUrl,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = false
            )
        )
    }

    @Test
    fun legitimateCrossDomain302DownloadAndTrustedSearchEngines_areAllowed() {
        val githubRelease = "https://github.com/ayiara/speed-download-manager/releases/download/v1.0/app-release.apk"
        val githubAssetCdn = "https://objects.githubusercontent.com/github-production-release-asset-2e65be/app-release.apk"

        // Redirect 302 download lintas domain sah dengan gesture -> LOLOS
        assertFalse(
            AdBlocker.isAutoCrossDomainRedirect(
                currentPageUrl = githubRelease,
                targetUrl = githubAssetCdn,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = true
            )
        )
        assertFalse(
            AdBlocker.shouldBlockNavigation(
                currentPageUrl = githubRelease,
                targetUrl = githubAssetCdn,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = true
            )
        )

        // Pasangan domain sah github.com <-> githubusercontent.com tetap lolos meski tanpa gesture
        assertFalse(
            AdBlocker.isAutoCrossDomainRedirect(
                currentPageUrl = "https://github.com/ayiara/speed-download-manager/releases",
                targetUrl = "https://objects.githubusercontent.com/assets/release-notes",
                hasGesture = false,
                isForMainFrame = true,
                isRedirect = true
            )
        )

        // Mesin pencari tepercaya lainnya tetap lolos redirect lintas domain
        val trustedSearchPages = listOf(
            "https://www.bing.com/search?q=kotlin",
            "https://duckduckgo.com/?q=kotlin",
            "https://search.yahoo.com/search?p=kotlin",
            "https://search.brave.com/search?q=kotlin",
            "https://yandex.ru/search/?text=kotlin"
        )
        trustedSearchPages.forEach { searchUrl ->
            assertTrue(AdBlocker.isTrustedRedirectorUrl(searchUrl))
            assertFalse(
                AdBlocker.shouldBlockNavigation(
                    currentPageUrl = searchUrl,
                    targetUrl = "https://kotlinlang.org/docs/home.html",
                    hasGesture = false,
                    isForMainFrame = true,
                    isRedirect = true
                )
            )
        }

        // Subdomain iklan milik Google/Yandex TIDAK boleh dianggap trusted redirector
        assertFalse(AdBlocker.isTrustedRedirectorUrl("https://adservice.google.com/adsid/integrator.js"))
        assertFalse(AdBlocker.isTrustedRedirectorUrl("https://mc.yandex.ru/watch/12345"))
    }

    @Test
    fun adAndSpam302Redirects_remainBlockedEvenWithUserGesture() {
        val currentPage = "https://videosite.example.com/watch/123"
        val blockedTargets = listOf(
            "https://popads.net/pop?id=123",
            "https://doubleclick.net/pixel?a=1",
            "https://tracker.example.org/api/users?token=abc123def",
            "https://randomhost.net/afu.php?zoneid=999",
            "https://promo.example.org/landing?referral_code=spam42"
        )

        blockedTargets.forEach { target ->
            assertTrue(
                "Expected blocked for $target",
                AdBlocker.shouldBlockNavigation(
                    currentPageUrl = currentPage,
                    targetUrl = target,
                    hasGesture = true,
                    isForMainFrame = true,
                    isRedirect = true
                )
            )
            assertTrue(
                "Expected history suppression for $target",
                AdBlocker.shouldMarkGesturelessRedirect(
                    currentPageUrl = currentPage,
                    targetUrl = target,
                    hasGesture = true,
                    isForMainFrame = true,
                    isRedirect = true
                )
            )
        }
    }

    @Test
    fun isAutoCrossDomainRedirect_blocksGesturelessRedirectsOnNormalSitesAndAllowsUserGesture() {
        val currentPage = "https://videosite.example.com/watch/123"
        val externalTarget = "https://spam-offer.otherdomain.net/landing"

        // Automatic navigation without gesture (JS redirect) MUST be blocked
        assertTrue(
            AdBlocker.isAutoCrossDomainRedirect(
                currentPageUrl = currentPage,
                targetUrl = externalTarget,
                hasGesture = false,
                isForMainFrame = true,
                isRedirect = false
            )
        )

        // Automatic 302 cross-domain redirect without user click MUST be blocked
        assertTrue(
            AdBlocker.isAutoCrossDomainRedirect(
                currentPageUrl = currentPage,
                targetUrl = externalTarget,
                hasGesture = false,
                isForMainFrame = true,
                isRedirect = true
            )
        )
        assertTrue(
            AdBlocker.shouldBlockNavigation(
                currentPageUrl = currentPage,
                targetUrl = externalTarget,
                hasGesture = false,
                isForMainFrame = true,
                isRedirect = true
            )
        )

        // Explicit user click (direct or legitimate 302 to non-ad/non-spam URL) SHOULD be allowed
        assertFalse(
            AdBlocker.isAutoCrossDomainRedirect(
                currentPageUrl = currentPage,
                targetUrl = externalTarget,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = false
            )
        )
        assertFalse(
            AdBlocker.isAutoCrossDomainRedirect(
                currentPageUrl = currentPage,
                targetUrl = externalTarget,
                hasGesture = true,
                isForMainFrame = true,
                isRedirect = true
            )
        )

        // Same registrable domain redirect (including multi-part TLD like co.id) SHOULD be allowed
        assertFalse(
            AdBlocker.isAutoCrossDomainRedirect(
                currentPageUrl = "https://www.portal.co.id/home",
                targetUrl = "https://m.portal.co.id/article",
                hasGesture = false,
                isForMainFrame = true,
                isRedirect = true
            )
        )

        // Subframe redirect should not be blocked by main-frame cross-domain rule
        assertFalse(
            AdBlocker.isAutoCrossDomainRedirect(
                currentPageUrl = currentPage,
                targetUrl = externalTarget,
                hasGesture = false,
                isForMainFrame = false,
                isRedirect = true
            )
        )
    }

    @Test
    fun extractSafeIntentFallbackUrl_rejectsAdsSpamAndUnsafeSchemes_acceptsSafeHttps() {
        val adFallbackIntent =
            "intent://open#Intent;scheme=https;package=com.evil.app;" +
                "S.browser_fallback_url=https%3A%2F%2Fdoubleclick.net%2Fclick;end"
        assertNull(AdBlocker.extractSafeIntentFallbackUrl(adFallbackIntent))

        val spamTokenFallbackIntent =
            "intent://open#Intent;scheme=https;package=com.evil.app;" +
                "S.browser_fallback_url=https%3A%2F%2Fredirect.example.org%2Fapi%2Fusers%3Ftoken%3Dsecret;end"
        assertNull(AdBlocker.extractSafeIntentFallbackUrl(spamTokenFallbackIntent))

        val referralSpamFallbackIntent =
            "intent://open#Intent;scheme=https;package=com.evil.app;" +
                "S.browser_fallback_url=https%3A%2F%2Fshop.example.org%2Fdeal%3Freferral_code%3Dabc;end"
        assertNull(AdBlocker.extractSafeIntentFallbackUrl(referralSpamFallbackIntent))

        val jsFallbackIntent =
            "intent://open#Intent;scheme=https;" +
                "S.browser_fallback_url=javascript%3Aalert(1);end"
        assertNull(AdBlocker.extractSafeIntentFallbackUrl(jsFallbackIntent))

        val safeFallbackIntent =
            "intent://open#Intent;scheme=https;package=com.example.app;" +
                "S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fdownloads%2Farchive.zip;end"
        assertEquals(
            "https://example.com/downloads/archive.zip",
            AdBlocker.extractSafeIntentFallbackUrl(safeFallbackIntent)
        )
    }

    @Test
    fun isBlockedExternalScheme_rejectsDangerousSchemesAndAllowsHttpHttpsAbout() {
        assertTrue(AdBlocker.isBlockedExternalScheme("data"))
        assertTrue(AdBlocker.isBlockedExternalScheme("DATA"))
        assertTrue(AdBlocker.isBlockedExternalScheme("javascript"))
        assertTrue(AdBlocker.isBlockedExternalScheme("file"))
        assertTrue(AdBlocker.isBlockedExternalScheme("content"))
        assertTrue(AdBlocker.isBlockedExternalScheme("intent"))
        assertTrue(AdBlocker.isBlockedExternalScheme("market"))

        assertFalse(AdBlocker.isBlockedExternalScheme("http"))
        assertFalse(AdBlocker.isBlockedExternalScheme("https"))
        assertFalse(AdBlocker.isBlockedExternalScheme("HTTPS"))
        assertFalse(AdBlocker.isBlockedExternalScheme("about"))
    }

    @Test
    fun isAdUrl_blocksExpandedStreamingAdNetworksAndGamblingBannerPaths() {
        val expandedAdNetworkUrls = listOf(
            "https://poweredby.jads.co.juicyads.com/ad.js",
            "https://cdn.popcash.net/show.js",
            "https://s1.popads.net/pop.js",
            "https://pl123.adsterra.com/invoke.js",
            "https://www.highperformanceformat.com/abc/invoke.js",
            "https://www.topcreativeformat.com/xyz/invoke.js",
            "https://pl99.effectivegatecpm.com/script.js",
            "https://pl88.profitablegatecpm.com/script.js",
            "https://cdn.hilltopads.net/tag.js",
            "https://d.clickadu.com/banner.js",
            "https://ad.a-ads.com/12345",
            "https://jsc.mgid.com/m/g/mgid.js",
            "https://jsc.adskeeper.com/a/d/adskeeper.js",
            "https://a.tsyndicate.com/sdk/v1/p.js",
            "https://a.realsrv.com/ad-provider.js",
            "https://a.magsrv.com/ad-provider.js",
            "https://platform.bidgear.com/ads.js",
            "https://cdn.galaksion.com/tag.js",
            "https://js.monetag.com/tag.min.js",
            "https://alwingulla.com/88/tag.min.js",
            "https://propu.sh/pfe/current/tag.min.js",
            "https://cdn.pushub.net/sw.js",
            "https://cdn.notifpush.com/push.js",
            "https://cdn.acscdn.com/script/aclib.js",
            "https://t.dtscout.com/pv/?a=1",
            "https://cdn.onclkds.com/pop.js",
            "https://ads.betweendigital.com/sections",
            "https://ib.adnxs.com/ut/v3/prebid",
            "https://cdn.taboola.com/libtrc/loader.js",
            "https://widgets.outbrain.com/outbrain.js"
        )

        expandedAdNetworkUrls.forEach { url ->
            assertTrue("Expected ad network blocked: $url", AdBlocker.isAdUrl(url))
            assertTrue("Expected resource blocked: $url", AdBlocker.shouldBlockResource(url))
        }

        val firstPartyBannerUrls = listOf(
            "https://oppadrama.io/iklan/slot-top.gif",
            "https://oppadrama.io/banners/promo-728x90.gif",
            "https://oppadrama.io/assets/ad-banner-top.webp",
            "https://oppadrama.io/img/banner-iklan-bawah.png",
            "https://oppadrama.io/images/kln-header.gif",
            "https://oppadrama.io/wp-content/uploads/2025/08/slot-gacor-maxwin.gif",
            "https://oppadrama.io/wp-content/uploads/2025/08/togel-online-judi.webp",
            "https://oppadrama.io/wp-content/uploads/2025/08/casino-vip-728x90.gif",
            "https://oppadrama.io/wp-content/uploads/2025/08/banner-iklan-player.png",
            "https://oppadrama.io/wp-content/uploads/2025/08/ads-banner-mobile.jpg"
        )

        firstPartyBannerUrls.forEach { url ->
            assertTrue("Expected first-party ad banner blocked: $url", AdBlocker.isAdUrl(url))
            assertTrue("Expected resource blocked: $url", AdBlocker.shouldBlockResource(url))
        }

        // Konten & poster drama normal di situs first-party HARUS tetap lolos
        val legitimateSiteUrls = listOf(
            "https://oppadrama.io/nonton/queen-of-tears-episode-1/",
            "https://oppadrama.io/wp-content/uploads/2025/08/queen-of-tears-poster.jpg",
            "https://oppadrama.io/wp-content/themes/drama/assets/header-logo.png",
            "https://oppadrama.io/wp-content/uploads/2025/08/hero-banner-drama.webp"
        )

        legitimateSiteUrls.forEach { url ->
            assertFalse("Expected normal site URL allowed: $url", AdBlocker.isAdUrl(url))
            assertFalse("Expected normal resource allowed: $url", AdBlocker.shouldBlockResource(url))
        }
    }

    @Test
    fun isAdUrl_allowsAllStreamingMediaFormatsAndPlayerEmbeds() {
        val protectedMediaUrls = listOf(
            "https://cdn.oppadrama.io/hls/ep1/master.m3u8",
            "https://cdn.doubleclick.net/media/stream.m3u8?token=abc",
            "https://video.example.com/drama/episode-1.mp4",
            "https://dash.example.com/stream/manifest.mpd",
            "https://edge.cdn.net/hls/segment_0042.ts",
            "https://sub.oppadrama.io/subtitles/ep1-id.vtt",
            "https://sub.oppadrama.io/subtitles/ep1-id.srt",
            "https://player.oppadrama.io/embed/drama-ep-1",
            "https://embed.streamcdn.net/player/12345",
            "https://vidhide.example.com/e/abc123xyz"
        )

        protectedMediaUrls.forEach { url ->
            assertTrue("Expected protected media URL: $url", AdBlocker.isProtectedMediaUrl(url))
            assertFalse("Expected media URL NOT blocked by isAdUrl: $url", AdBlocker.isAdUrl(url))
            assertFalse("Expected media URL NOT blocked by shouldBlockResource: $url", AdBlocker.shouldBlockResource(url))
        }
    }

    @Test
    fun cosmeticFilterCssAndCleanerJs_areValidAndExcludeSearchEnginesAndSafeSites() {
        val css = AdBlocker.getCosmeticFilterCss()
        assertTrue(css.isNotBlank())
        assertTrue(css.contains("#iklan"))
        assertTrue(css.contains(".iklan"))
        assertTrue(css.contains("[id^=\"iklan\"]"))
        assertTrue(css.contains("[class*=\"iklan\"]"))
        assertTrue(css.contains(".kln"))
        assertTrue(css.contains(".ads-above-player"))
        assertTrue(css.contains(".ads-below-player"))
        assertTrue(css.contains(".floating-ads"))
        assertTrue(css.contains("ins.adsbygoogle"))
        assertTrue(css.contains("[id^=\"div-gpt-ad\"]"))
        assertTrue(css.contains("a[rel*=\"sponsored\"]"))
        assertTrue(css.contains("display: none !important"))

        // Guardrail anti-false-positive: jangan ada selektor mentah [class*="ad"] atau [class*="banner"]
        assertFalse(css.contains("[class*=\"ad\"]"))
        assertFalse(css.contains("[class*=\"banner\"]"))

        val cssInjectJs = AdBlocker.getCosmeticCssInjectionJs()
        assertTrue(cssInjectJs.isNotBlank())
        assertTrue(cssInjectJs.contains("sdm-adblock-css"))
        assertTrue(cssInjectJs.contains("google"))
        assertTrue(cssInjectJs.contains("github.com"))

        val cleanerJs = AdBlocker.getCosmeticCleanerJs()
        assertTrue(cleanerJs.isNotBlank())
        assertTrue(cleanerJs.contains("MutationObserver"))
        assertTrue(cleanerJs.contains("120"))
        assertTrue(cleanerJs.contains("3.2"))
        assertTrue(cleanerJs.contains("google"))
        assertTrue(cleanerJs.contains("bing.com"))
        assertTrue(cleanerJs.contains("duckduckgo.com"))
        assertTrue(cleanerJs.contains("github.com"))
        assertTrue(cleanerJs.contains("wikipedia.org"))
        assertTrue(cleanerJs.contains("youtube.com"))

        // Verifikasi pengecualian situs besar & mesin pencari di lapisan Kotlin
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://www.google.com/search?q=oppadrama"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://www.google.co.id/search?q=drama"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://www.bing.com/search?q=drama"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://duckduckgo.com/?q=drama"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://github.com/ayiara/speed-download-manager"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://en.wikipedia.org/wiki/Android"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://m.youtube.com/watch?v=dQw4w9WgXcQ"))

        // Situs streaming lokal tetap mendapatkan pembersih heuristik
        assertFalse(AdBlocker.isCosmeticCleanerExcludedUrl("https://oppadrama.io/nonton/drama-ep-1/"))
    }

    @Test
    fun isSpamRedirectUrl_blocksStreamingPopunderPathsWithoutAffectingNormalSites() {
        val popunderUrls = listOf(
            "https://decafeligiblyhad.com/skink/2020443",
            "https://randompop.example/in/multitag?z=1234",
            "https://randompop.example/p/pop?id=88",
            "https://randompop.example/v2/pop/9911",
            "https://randompop.example/clickunder/launch",
            "https://randompop.example/pop/2020443",
            "https://randompop.example/popunder/go"
        )
        popunderUrls.forEach { url ->
            assertTrue("Expected popunder blocked: $url", AdBlocker.isSpamRedirectUrl(url))
            assertTrue("Expected popunder suspicious: $url", AdBlocker.isSuspiciousPopunderUrl(url, "https://oppadrama.io/nonton/ep-1"))
        }

        // Domain acak lintas situs dengan path numerik pendek ditangkap oleh isSuspiciousPopunderUrl
        assertTrue(
            AdBlocker.isSuspiciousPopunderUrl(
                targetUrl = "https://decafeligiblyhad.com/2020443",
                currentPageUrl = "https://oppadrama.io/nonton/queen-of-tears-ep-1/"
            )
        )

        // Situs normal, Google Search, dan Vimeo tetap lolos
        val safeUrls = listOf(
            "https://www.google.com/search?q=skink+lizard",
            "https://www.google.com/search?q=pop+music",
            "https://en.wikipedia.org/wiki/Pop_music",
            "https://oppadrama.io/nonton/queen-of-tears-episode-1/",
            "https://vimeo.com/12345678"
        )
        safeUrls.forEach { url ->
            assertFalse("Expected safe URL allowed by isSpamRedirectUrl: $url", AdBlocker.isSpamRedirectUrl(url))
            assertFalse(
                "Expected safe URL allowed by isSuspiciousPopunderUrl: $url",
                AdBlocker.isSuspiciousPopunderUrl(url, "https://www.google.com/search?q=test")
            )
        }
    }

    @Test
    fun shouldBlockPopupWindow_blocksIframeUnknownTypeEvenWithUserGesture() {
        val streamingPage = "https://oppadrama.io/nonton/queen-of-tears-episode-1/"

        // 1. Klik tombol Play di dalam iframe player Hydrax (UNKNOWN_TYPE) meski isUserGesture = true -> BLOKIR
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                currentPageUrl = streamingPage,
                millisSinceLastPopup = Long.MAX_VALUE
            )
        )

        // Non-anchor lainnya (mis. IMAGE_TYPE tanpa tautan) juga diblokir saat AdBlocker aktif
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.IMAGE_TYPE,
                hitTestExtra = "https://oppadrama.io/poster.jpg",
                currentPageUrl = streamingPage,
                millisSinceLastPopup = Long.MAX_VALUE
            )
        )

        // Popup tanpa gestur selalu diblokir
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = false,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitTestExtra = "https://example.com/clean-page",
                currentPageUrl = streamingPage,
                millisSinceLastPopup = Long.MAX_VALUE
            )
        )
    }

    @Test
    fun shouldBlockPopupWindow_blocksPopupBurstWithin1500ms() {
        val currentPage = "https://example.com/articles"
        val cleanTarget = "https://kotlinlang.org/docs/home.html"

        // Tembakan pertama (> 1500ms) dari klik anchor sah -> LOLOS
        assertFalse(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitTestExtra = cleanTarget,
                currentPageUrl = currentPage,
                millisSinceLastPopup = 2_000L
            )
        )

        // Burst kedua dalam < 1500ms -> DIBLOKIR
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitTestExtra = cleanTarget,
                currentPageUrl = currentPage,
                millisSinceLastPopup = 350L
            )
        )
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitTestExtra = cleanTarget,
                currentPageUrl = currentPage,
                millisSinceLastPopup = 1_499L
            )
        )

        // Tepat 1500ms atau lebih -> LOLOS kembali
        assertFalse(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitTestExtra = cleanTarget,
                currentPageUrl = currentPage,
                millisSinceLastPopup = 1_500L
            )
        )
    }

    @Test
    fun shouldBlockPopupWindow_blocksSkinkAndNumericPopunderAndBlankOrJsAnchors() {
        val streamingPage = "https://oppadrama.io/nonton/queen-of-tears-episode-1/"

        val blockedAnchorTargets = listOf(
            null,
            "",
            "about:blank",
            "javascript:void(0)",
            "https://decafeligiblyhad.com/skink/2020443",
            "https://decafeligiblyhad.com/2020443",
            "https://popads.net/pop?id=123",
            "https://randomhost.net/afu.php?zoneid=999"
        )

        blockedAnchorTargets.forEach { extra ->
            assertTrue(
                "Expected popup anchor blocked for extra=$extra",
                AdBlocker.shouldBlockPopupWindow(
                    isAdBlockEnabled = true,
                    isUserGesture = true,
                    hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                    hitTestExtra = extra,
                    currentPageUrl = streamingPage,
                    millisSinceLastPopup = Long.MAX_VALUE
                )
            )
        }
    }

    @Test
    fun shouldBlockPopupWindow_allowsLegitimateAnchorClicksAndGoogleSearch() {
        val googleSearch = "https://www.google.com/search?q=android"
        val googleWrapper =
            "https://www.google.com/url?sa=t&url=https%3A%2F%2Fwww.wikipedia.org%2Fwiki%2FAndroid"

        // Klik tautan sah pada Google Search (baik langsung maupun wrapper google.*/url) -> LOLOS
        assertFalse(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitTestExtra = "https://www.wikipedia.org/wiki/Android",
                currentPageUrl = googleSearch,
                millisSinceLastPopup = Long.MAX_VALUE
            )
        )
        assertFalse(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitTestExtra = googleWrapper,
                currentPageUrl = googleSearch,
                millisSinceLastPopup = Long.MAX_VALUE
            )
        )

        // Klik tautan gambar sah (SRC_IMAGE_ANCHOR_TYPE) dengan gambar bersih -> LOLOS
        assertFalse(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
                hitTestExtra = "https://oppadrama.io/wp-content/uploads/2025/08/queen-of-tears-poster.jpg",
                currentPageUrl = "https://oppadrama.io/",
                millisSinceLastPopup = Long.MAX_VALUE
            )
        )

        // Saat AdBlocker dimatikan (atau situs di-whitelist), popup ber-gestur diizinkan
        assertFalse(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = false,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                currentPageUrl = "https://oppadrama.io/nonton/ep-1",
                millisSinceLastPopup = 100L
            )
        )
    }

    @Test
    fun shouldInspectPopupRedirectHeadlessly_targetsSuspiciousCrossDomainStreamingLinksOnly() {
        // Tab streaming / tab dengan riwayat blokir iklan yang menuju lintas domain -> periksa headless
        assertTrue(
            AdBlocker.shouldInspectPopupRedirectHeadlessly(
                currentPageUrl = "https://oppadrama.io/nonton/drama-ep-1/",
                targetUrl = "https://external-hop.example.org/landing",
                tabBlockedAdsCount = 5,
                isRedirect = false
            )
        )

        // Google Search -> tidak perlu headless inspection tambahan
        assertFalse(
            AdBlocker.shouldInspectPopupRedirectHeadlessly(
                currentPageUrl = "https://www.google.com/search?q=android",
                targetUrl = "https://www.wikipedia.org/wiki/Android",
                tabBlockedAdsCount = 0,
                isRedirect = true
            )
        )

        // Domain sama -> tidak perlu headless inspection
        assertFalse(
            AdBlocker.shouldInspectPopupRedirectHeadlessly(
                currentPageUrl = "https://oppadrama.io/nonton/drama-ep-1/",
                targetUrl = "https://oppadrama.io/nonton/drama-ep-2/",
                tabBlockedAdsCount = 5,
                isRedirect = false
            )
        )

        // Pasangan domain sah & URL media terproteksi -> langsung lolos
        assertFalse(
            AdBlocker.shouldInspectPopupRedirectHeadlessly(
                currentPageUrl = "https://github.com/ayiara/speed-download-manager",
                targetUrl = "https://objects.githubusercontent.com/assets/release.apk",
                tabBlockedAdsCount = 1,
                isRedirect = true
            )
        )
        assertFalse(
            AdBlocker.shouldInspectPopupRedirectHeadlessly(
                currentPageUrl = "https://oppadrama.io/nonton/drama-ep-1/",
                targetUrl = "https://cdn.streamhost.net/hls/master.m3u8",
                tabBlockedAdsCount = 5,
                isRedirect = false
            )
        )
    }

    @Test
    fun googleSearchAndVerificationResources_areAllowedWhilePureGoogleAdHostsRemainBlocked() {
        val essentialGoogleUrls = listOf(
            "https://www.gstatic.com/og/_/js/k=og.qtm.en_US.js",
            "https://fonts.gstatic.com/s/roboto/v30/KFOmCnqEu92Fr1Mu4mxK.woff2",
            "https://www.google.com/recaptcha/api.js",
            "https://www.google.com/recaptcha/api2/anchor?k=test_key",
            "https://www.google.com/gen_204?atyp=i&ct=slh",
            "https://www.google.co.id/gen_204?atyp=csi&q=doubleclick",
            "https://www.google.com/client_204?ct=search",
            "https://www.google.co.id/client_204?atyp=i&ct=pagead",
            "https://apis.google.com/js/api.js",
            "https://www.google.com/search?q=doubleclick+pagead"
        )

        essentialGoogleUrls.forEach { url ->
            assertFalse("Expected Google essential resource allowed by isAdUrl: $url", AdBlocker.isAdUrl(url))
            assertFalse(
                "Expected Google essential resource allowed by shouldBlockResource: $url",
                AdBlocker.shouldBlockResource(url)
            )
            assertFalse(
                "Expected Google essential resource allowed by isSpamRedirectUrl: $url",
                AdBlocker.isSpamRedirectUrl(url)
            )
        }

        val pureGoogleAdUrls = listOf(
            "https://adservice.google.com/adsid/integrator.js",
            "https://adservice.google.co.id/adsid/integrator.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://www.googleadservices.com/pagead/conversion.js",
            "https://googleads.g.doubleclick.net/pagead/ads"
        )

        pureGoogleAdUrls.forEach { url ->
            assertTrue("Expected pure Google ad host blocked by isAdUrl: $url", AdBlocker.isAdUrl(url))
            assertTrue(
                "Expected pure Google ad host blocked by shouldBlockResource: $url",
                AdBlocker.shouldBlockResource(url)
            )
        }

        // Skrip pembersih kosmetik DOM tetap dilewati sepenuhnya di domain google.*
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://www.google.com/"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://www.google.co.id/search?q=speed+browser"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://www.google.com/sorry/index?continue=https://www.google.com"))
    }

    @Test
    fun shouldBlockPopupWindow_allowsCleanSiteAndOAuthWindowOpen_whileBlockingHydraxStreamingPopups() {
        // 1. Hydrax / streaming page (oppadrama.io) with UNKNOWN_TYPE -> MUST stay strictly blocked
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                currentPageUrl = "https://oppadrama.io/nonton/queen-of-tears-episode-1/",
                millisSinceLastPopup = Long.MAX_VALUE,
                tabBlockedAdsCount = 0
            )
        )
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                currentPageUrl = "https://short.icu/hydrax-embed",
                millisSinceLastPopup = Long.MAX_VALUE,
                tabBlockedAdsCount = 0
            )
        )

        // 2. Any page that has already blocked ads (tabBlockedAdsCount > 0) with UNKNOWN_TYPE -> MUST stay blocked
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                currentPageUrl = "https://some-blog.example.org/article",
                millisSinceLastPopup = Long.MAX_VALUE,
                tabBlockedAdsCount = 2
            )
        )

        // 3. Clean ordinary SPA site (tabBlockedAdsCount == 0, non-streaming) with user gesture UNKNOWN_TYPE
        //    (e.g. <button onclick="window.open(...)"> OAuth/download button) -> passes to Headless Inspector
        assertFalse(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = null,
                currentPageUrl = "https://app.example.org/settings/account",
                millisSinceLastPopup = Long.MAX_VALUE,
                tabBlockedAdsCount = 0
            )
        )

        // 4. Trusted OAuth/Auth URLs are recognized and allowed on user gesture (not blocked or stalled)
        val trustedOAuthUrls = listOf(
            "https://accounts.google.com/o/oauth2/v2/auth?client_id=123",
            "https://github.com/login/oauth/authorize?client_id=abc",
            "https://appleid.apple.com/auth/authorize?client_id=xyz",
            "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
            "https://discord.com/oauth2/authorize?client_id=999"
        )
        trustedOAuthUrls.forEach { oauthUrl ->
            assertTrue("Expected trusted OAuth URL: $oauthUrl", AdBlocker.isTrustedOAuthOrAuthUrl(oauthUrl))
            assertFalse(
                "Expected OAuth popup allowed: $oauthUrl",
                AdBlocker.shouldBlockPopupWindow(
                    isAdBlockEnabled = true,
                    isUserGesture = true,
                    hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                    hitTestExtra = oauthUrl,
                    currentPageUrl = "https://app.example.org/login",
                    millisSinceLastPopup = Long.MAX_VALUE,
                    tabBlockedAdsCount = 1
                )
            )
            assertFalse(
                "Expected OAuth target to bypass extra headless redirect loop: $oauthUrl",
                AdBlocker.shouldInspectPopupRedirectHeadlessly(
                    currentPageUrl = "https://app.example.org/login",
                    targetUrl = oauthUrl,
                    tabBlockedAdsCount = 1,
                    isRedirect = false
                )
            )
        }

        // 5. Burst guard (< 1500ms) and non-gesture still block even on clean sites / OAuth
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = "https://accounts.google.com/o/oauth2/v2/auth",
                currentPageUrl = "https://app.example.org/login",
                millisSinceLastPopup = 500L,
                tabBlockedAdsCount = 0
            )
        )
        assertTrue(
            AdBlocker.shouldBlockPopupWindow(
                isAdBlockEnabled = true,
                isUserGesture = false,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitTestExtra = "https://accounts.google.com/o/oauth2/v2/auth",
                currentPageUrl = "https://app.example.org/login",
                millisSinceLastPopup = Long.MAX_VALUE,
                tabBlockedAdsCount = 0
            )
        )
    }

    @Test
    fun cosmeticCleanerJs_protectsInteractiveDialogsAndControls_removesGenericDaftar_andDisconnectsObserver() {
        val cleanerJs = AdBlocker.getCosmeticCleanerJs()

        // F-04: Interactive dialog & video control guardrails in cleanFloatingAndClickjackOverlays
        assertTrue(cleanerJs.contains("isInteractiveOverlayOrDialog"))
        assertTrue(cleanerJs.contains("[role=\"button\"]"))
        assertTrue(cleanerJs.contains("[role=\"dialog\"]"))
        assertTrue(cleanerJs.contains("[aria-modal=\"true\"]"))

        // F-04: Generic Indonesian word "daftar" removed from AD_KEYWORD_RE while gambling keywords stay active
        val keywordLine = cleanerJs.lineSequence().firstOrNull { it.contains("var AD_KEYWORD_RE =") }
        assertTrue("AD_KEYWORD_RE definition must exist", keywordLine != null)
        assertFalse("Generic word 'daftar' must be removed from AD_KEYWORD_RE", keywordLine!!.contains("daftar"))
        assertTrue(keywordLine.contains("slot"))
        assertTrue(keywordLine.contains("gacor"))
        assertTrue(keywordLine.contains("togel"))
        assertTrue(keywordLine.contains("judi"))
        assertTrue(keywordLine.contains("casino"))
        assertTrue(keywordLine.contains("maxwin"))
        assertTrue(keywordLine.contains("scatter"))
        assertTrue(keywordLine.contains("iklan"))
        assertTrue(keywordLine.contains("sponsor"))

        // F-10: MutationObserver lifecycle cleanup & adaptive throttle backoff to 500ms
        assertTrue(cleanerJs.contains("observer.disconnect()"))
        assertTrue(cleanerJs.contains("pagehide"))
        assertTrue(cleanerJs.contains("beforeunload"))
        assertTrue(cleanerJs.contains("IDLE_SCAN_DELAY_MS = 500"))
    }

    @Test
    fun expandedPopunderNetworksAndRotatingScripts_blockedWithoutFalsePositivesAndRespectPause() {
        val pageUrl = "https://oppadrama.io/series/drama-terbaru"

        // 1. Newly expanded popunder / clickunder ad-network domains
        val popunderDomainUrls = listOf(
            "https://c1.popadscdn.net/pop.js",
            "https://cdn.popcashjs.com/show.js",
            "https://pl12345.highrevenuegate.com/script.js",
            "https://cdn.profitablecpmrate.com/banner.js",
            "https://go.propellerclick.com/click",
            "https://s.alwingulla.com/tag.js",
            "https://cdn.hilltopads.org/v1/loader.js",
            "https://r.clksite.com/adServe/banners",
            "https://syndication.exosrv.com/ads.php",
            "https://poweredby.jads.co/js/jads.js",
            "https://s.gksn.net/tag.js",
            "https://cdn.richads.com/push.js",
            "https://cdn.ts-srv.com/pop.js",
            "https://media.tjstatic.com/ad.js",
            "https://js.onclicka.com/loader.js",
            "https://d123.admaven.net/script.js",
            "https://bdv.bidvertiser.com/BidVertiser.dbm",
            "https://jsc.mgid.io/site/123.js",
            "https://cdn.taboolasyndication.com/libtrc/loader.js",
            "https://widgets.outbrainimg.com/outbrain.js",
            "https://cdn.aclib.com/lib.js"
        )
        for (url in popunderDomainUrls) {
            assertTrue("Expected popunder domain URL to be blocked: $url", AdBlocker.shouldBlockResource(url, pageUrl))
        }

        // 2. Rotating popunder script signatures on arbitrary third-party hosts
        val rotatingScriptUrls = listOf(
            "https://random-rotating-cdn.xyz/a1b2c3d4e5f60123456789abcdef0123/invoke.js",
            "https://pl9911.unknown-cdn.top/ab/cd/ef/abcdef0123456789abcdef0123456789.js",
            "https://unknown-monetag-mirror.net/pfe/current/tag.min.js",
            "https://unknown-monetag-mirror.net/pfe/current/micro.tag.min.js",
            "https://unknown-mirror.click/assets/aclib.min.js",
            "https://unknown-mirror.click/js/popunder.js",
            "https://unknown-mirror.click/js/clickunder.js",
            "https://third-party-ad-host.biz/loader/invoke.js",
            "https://third-party-ad-host.biz/400/7654321"
        )
        for (url in rotatingScriptUrls) {
            assertTrue("Expected rotating popunder script to be blocked: $url", AdBlocker.shouldBlockResource(url, pageUrl))
        }

        // 3. First-party same-site navigation & first-party scripts are NOT false-positived
        assertFalse(AdBlocker.shouldBlockResource("https://oppadrama.io/episode-27", pageUrl))
        assertFalse(AdBlocker.shouldBlockResource("https://oppadrama.io/assets/invoke.js", pageUrl))
        assertFalse(AdBlocker.shouldBlockResource("https://oppadrama.io/wp-content/themes/drama/app.js", pageUrl))

        // 4. Legitimate video CDNs, HLS/DASH manifests, segments, MP4, and subtitles are NEVER blocked
        val legitimateMediaUrls = listOf(
            "https://cdn-video-01.dramacdn.net/hls/ep27/master.m3u8",
            "https://cdn-video-01.dramacdn.net/dash/ep27/manifest.mpd",
            "https://cdn-video-01.dramacdn.net/hls/ep27/seg_001.ts",
            "https://cdn-video-01.dramacdn.net/dash/ep27/chunk_001.m4s",
            "https://cdn-video-01.dramacdn.net/files/episode-27-1080p.mp4",
            "https://cdn-video-01.dramacdn.net/subs/episode-27-id.vtt",
            "https://cdn-video-01.dramacdn.net/subs/episode-27-en.srt",
            // Even if a media path contains words like "popunder" on a video file extension, protected media wins
            "https://cdn-video-01.dramacdn.net/stream/popunder_documentary.m3u8"
        )
        for (mediaUrl in legitimateMediaUrls) {
            assertFalse("Protected media URL must NOT be blocked: $mediaUrl", AdBlocker.shouldBlockResource(mediaUrl, pageUrl))
        }

        // 5. Pausing AdBlock on oppadrama.io bypasses network blocking for that host only
        AdBlocker.updateWhitelistedDomains(setOf("oppadrama.io"))
        assertFalse(
            "Paused site must bypass popunder domain blocking",
            AdBlocker.shouldBlockResource("https://c1.popadscdn.net/pop.js", pageUrl)
        )
        assertFalse(
            "Paused site must bypass third-party invoke.js blocking",
            AdBlocker.shouldBlockResource("https://third-party-ad-host.biz/loader/invoke.js", pageUrl)
        )
        assertTrue(
            "Non-paused site must still block popunder domains",
            AdBlocker.shouldBlockResource("https://c1.popadscdn.net/pop.js", "https://other-streaming.example/watch")
        )
    }

    @Test
    fun antiPopunderScript_containsRequiredGuardsAndSafetyProtections() {
        val js = AntiPopunderScript.getInjectionJs()
        assertTrue(js.contains("__sdmAntiPopunderInstalled"))
        assertTrue(js.contains("window.open"))
        assertTrue(js.contains("HTMLAnchorElement.prototype.click"))
        assertTrue(js.contains("EventTarget.prototype.dispatchEvent"))
        assertTrue(js.contains("isInvisibleClickOverlay"))
        assertTrue(js.contains("pointerdown"))
        assertTrue(js.contains("touchstart"))
        assertTrue(js.contains("defaultPrevented"))
        assertTrue(js.contains("window.location.assign"))
        assertTrue(js.contains("observer.disconnect()"))
        assertTrue(js.contains("video, audio, iframe, input"))
    }

    @Test
    fun subscribedFilterSnapshot_blocksSubdomainsHonorsAllowlistWhitelistAndProtectedMedia() {
        AdBlocker.updateSubscribedSnapshot(
            SubscribedFilterSnapshot(
                blockedHosts = setOf("pop-network.xyz", "tracker-suite.example.net"),
                allowedHosts = setOf("safe.pop-network.xyz")
            )
        )

        val browsingPage = "https://news-site.example.org/article/42"

        // 1. Subscribed blocklist blocks exact host and subdomains
        assertTrue(AdBlocker.shouldBlockResource("https://pop-network.xyz/loader.js", browsingPage))
        assertTrue(AdBlocker.shouldBlockResource("https://sub.pop-network.xyz/pixel.gif", browsingPage))
        assertTrue(AdBlocker.shouldBlockResource("https://a.b.tracker-suite.example.net/collect", browsingPage))

        // 2. Subscribed allowedHosts (@@||) overrides subscribed blockedHosts (including subdomains)
        assertFalse(AdBlocker.shouldBlockResource("https://safe.pop-network.xyz/widget.js", browsingPage))
        assertFalse(AdBlocker.shouldBlockResource("https://cdn.safe.pop-network.xyz/widget.js", browsingPage))

        // 3. Protected media streams (.m3u8, .mpd, .ts, .m4s, .mp4, subtitles) are NEVER blocked
        assertFalse(AdBlocker.shouldBlockResource("https://cdn.pop-network.xyz/video/master.m3u8", browsingPage))
        assertFalse(AdBlocker.shouldBlockResource("https://cdn.pop-network.xyz/video/manifest.mpd", browsingPage))
        assertFalse(AdBlocker.shouldBlockResource("https://cdn.pop-network.xyz/video/seg01.ts", browsingPage))
        assertFalse(AdBlocker.shouldBlockResource("https://cdn.pop-network.xyz/video/chunk01.m4s", browsingPage))
        assertFalse(AdBlocker.shouldBlockResource("https://cdn.pop-network.xyz/video/clip.mp4", browsingPage))
        assertFalse(AdBlocker.shouldBlockResource("https://cdn.pop-network.xyz/subs/en.vtt", browsingPage))

        // 4. Intentional top-level main-frame navigation to a domain in subscribedSnapshot is NOT blocked,
        //    whereas a cross-domain main-frame redirect from another site IS blocked
        assertFalse(
            AdBlocker.shouldBlockResource(
                url = "https://pop-network.xyz/dashboard",
                pageUrl = "",
                isMainFrame = true
            )
        )
        assertFalse(
            AdBlocker.shouldBlockResource(
                url = "https://pop-network.xyz/settings",
                pageUrl = "https://pop-network.xyz/dashboard",
                isMainFrame = true
            )
        )
        assertTrue(
            AdBlocker.shouldBlockResource(
                url = "https://pop-network.xyz/offer",
                pageUrl = browsingPage,
                isMainFrame = true
            )
        )

        // 5. User manual @@|| exception overrides subscribed blocklist
        AdBlocker.updateCustomFilterRules(
            blockedDomains = emptySet(),
            exceptionDomains = setOf("tracker-suite.example.net")
        )
        assertFalse(AdBlocker.shouldBlockResource("https://api.tracker-suite.example.net/v1", browsingPage))
        assertTrue(AdBlocker.shouldBlockResource("https://sub.pop-network.xyz/pixel.gif", browsingPage))

        // 6. "Pause AdBlock on this site" (per-site whitelist) overrides subscribed blocklists completely
        AdBlocker.updateWhitelistedDomains(setOf("news-site.example.org"))
        assertFalse(AdBlocker.shouldBlockResource("https://sub.pop-network.xyz/pixel.gif", browsingPage))
        assertTrue(
            AdBlocker.shouldBlockResource(
                "https://sub.pop-network.xyz/pixel.gif",
                "https://other-site.example.com/"
            )
        )
    }

    @Test
    fun captchaVerificationResources_areProtectedEvenWithSubscribedFilterLists_whileGoogleAdsStayBlocked() {
        // Simulate overly aggressive subscribed filter lists (AdGuard DNS / OISD Small)
        AdBlocker.updateSubscribedSnapshot(
            SubscribedFilterSnapshot(
                blockedHosts = setOf(
                    "recaptcha.net",
                    "www.gstatic.com",
                    "gstatic.com",
                    "challenges.cloudflare.com",
                    "hcaptcha.com",
                    "js.hcaptcha.com",
                    "newassets.hcaptcha.com",
                    "arkoselabs.com",
                    "funcaptcha.com",
                    "www.google.com",
                    "ad-tracker-subscribed.example"
                )
            )
        )

        val browsingPage = "https://www.google.com/sorry/index"
        val captchaUrls = listOf(
            "https://www.recaptcha.net/recaptcha/api.js",
            "https://recaptcha.net/recaptcha/api2/anchor?k=abc",
            "https://www.gstatic.com/recaptcha/releases/v1/recaptcha__en.js",
            "https://challenges.cloudflare.com/turnstile/v0/api.js",
            "https://challenges.cloudflare.com/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1",
            "https://hcaptcha.com/1/api.js",
            "https://js.hcaptcha.com/1/api.js",
            "https://newassets.hcaptcha.com/captcha/v1/abc/static/hcaptcha.html",
            "https://www.google.com/recaptcha/api.js",
            "https://www.google.com/recaptcha/api2/bframe?hl=en&v=123",
            "https://client-api.arkoselabs.com/v2/api.js",
            "https://cdn.funcaptcha.com/fc/api/"
        )
        captchaUrls.forEach { url ->
            assertFalse("Expected CAPTCHA resource allowed by isAdUrl: $url", AdBlocker.isAdUrl(url))
            assertFalse(
                "Expected CAPTCHA resource allowed by shouldBlockResource: $url",
                AdBlocker.shouldBlockResource(url, browsingPage)
            )
            assertFalse(
                "Expected CAPTCHA resource allowed by isSpamRedirectUrl: $url",
                AdBlocker.isSpamRedirectUrl(url)
            )
        }

        // Direct isAdHost check also protects CAPTCHA infrastructure against subscribed lists
        assertFalse(AdBlocker.isAdHost("www.recaptcha.net"))
        assertFalse(AdBlocker.isAdHost("www.gstatic.com"))
        assertFalse(AdBlocker.isAdHost("challenges.cloudflare.com"))
        assertFalse(AdBlocker.isAdHost("js.hcaptcha.com"))
        assertFalse(AdBlocker.isAdHost("newassets.hcaptcha.com"))

        // Cosmetic cleaner must not touch CAPTCHA challenge frames
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://challenges.cloudflare.com/turnstile/v0/api.js"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://newassets.hcaptcha.com/captcha/v1/test"))
        assertTrue(AdBlocker.isCosmeticCleanerExcludedUrl("https://www.recaptcha.net/recaptcha/api2/anchor"))

        // Google ad networks and subscribed ad domains remain strictly blocked
        val blockedAdUrls = listOf(
            "https://doubleclick.net/pixel.gif",
            "https://googleads.g.doubleclick.net/pagead/ads",
            "https://googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://www.googleadservices.com/pagead/conversion.js",
            "https://adservice.google.com/adsid/integrator.js",
            "https://sub.ad-tracker-subscribed.example/banner.js"
        )
        blockedAdUrls.forEach { url ->
            assertTrue("Expected ad URL strictly blocked by isAdUrl: $url", AdBlocker.isAdUrl(url))
            assertTrue(
                "Expected ad URL strictly blocked by shouldBlockResource: $url",
                AdBlocker.shouldBlockResource(url, browsingPage)
            )
        }
        assertFalse(AdBlocker.isCosmeticCleanerExcludedUrl("https://adservice.google.com/adsid/integrator.js"))
    }

    @Test
    fun googleSearchVerificationSubresources_areAllowedOnGoogleSearchWithSubscribedDnsLists_whileAdNetworksStayBlocked() {
        // Simulate aggressive subscribed DNS lists (AdGuard DNS / OISD Small) blocking Google telemetry/widget hosts
        AdBlocker.updateSubscribedSnapshot(
            SubscribedFilterSnapshot(
                blockedHosts = setOf(
                    "ogs.google.com",
                    "apis.google.com",
                    "gstatic.com",
                    "www.gstatic.com",
                    "googleusercontent.com",
                    "lh3.googleusercontent.com",
                    "www.google.com",
                    "www.google.co.id"
                )
            )
        )

        val googleSearchPages = listOf(
            "https://www.google.com/search?q=speed+download+manager",
            "https://www.google.co.id/search?q=android+studio"
        )

        val allowedVerificationSubresources = listOf(
            "https://www.google.com/gen_204?atyp=i&ct=slh",
            "https://www.google.co.id/client_204?atyp=i&ct=search",
            "https://www.google.com/async/bgasy?yv=3",
            "https://www.google.co.id/complete/search?q=speed&cp=5",
            "https://www.google.com/recaptcha/api2/anchor?k=abc",
            "https://ogs.google.com/u/0/widget/app?origin=https://www.google.com",
            "https://apis.google.com/js/api.js",
            "https://www.gstatic.com/og/_/js/k=og.qtm.en_US.js",
            "https://encrypted-tbn0.gstatic.com/images?q=tbn:ANd9GcTest",
            "https://lh3.googleusercontent.com/ogw/ADea4I5TestAvatar=s64-c-mo"
        )

        val strictlyBlockedAdNetworks = listOf(
            "https://doubleclick.net/pixel.gif",
            "https://googleads.g.doubleclick.net/pagead/ads",
            "https://googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://www.googleadservices.com/pagead/conversion.js",
            "https://adservice.google.com/adsid/integrator.js",
            "https://adservice.google.co.id/adsid/integrator.js"
        )

        for (pageUrl in googleSearchPages) {
            for (subresource in allowedVerificationSubresources) {
                assertFalse(
                    "Expected non-ad Google Search subresource allowed on $pageUrl: $subresource",
                    AdBlocker.shouldBlockResource(url = subresource, pageUrl = pageUrl)
                )
            }
            for (adUrl in strictlyBlockedAdNetworks) {
                assertTrue(
                    "Expected ad network strictly blocked on $pageUrl: $adUrl",
                    AdBlocker.shouldBlockResource(url = adUrl, pageUrl = pageUrl)
                )
            }
        }

        // Google ad subdomains must never be treated as trusted Google Search hosts
        assertTrue(AdBlocker.isTrustedGoogleSearchHost("www.google.com"))
        assertTrue(AdBlocker.isTrustedGoogleSearchHost("www.google.co.id"))
        assertFalse(AdBlocker.isTrustedGoogleSearchHost("adservice.google.com"))
        assertFalse(AdBlocker.isTrustedGoogleSearchHost("pagead2.google.com"))
        assertFalse(AdBlocker.isTrustedGoogleSearchHost("googleads.google.com"))
        assertFalse(AdBlocker.isTrustedGoogleSearchHost("tpc.google.com"))
    }

    @Test
    fun cosmeticCleanerJs_protectsFloatingApkDownloadBarsAndSmallIcons() {
        val cleanerJs = AdBlocker.getCosmeticCleanerJs()

        // Must explicitly guard download/install CTAs (.apk / Install APK / Download) and banner-sized media
        assertTrue(cleanerJs.contains("DOWNLOAD_FILE_EXT_RE"))
        assertTrue(cleanerJs.contains("DOWNLOAD_ACTION_TEXT_RE"))
        assertTrue(cleanerJs.contains("isDownloadOrInstallAnchor"))
        assertTrue(cleanerJs.contains("hasBannerSizedMedia"))
        assertTrue(cleanerJs.contains("hasLegitimateDownloadAction"))

        // Must NOT blindly treat any tiny SVG/IMG inside a fixed bar as a floating ad banner
        assertFalse(
            "Overly broad querySelector('img, picture, svg') in hasFloatingBannerSignals causes false positives on APK download bars",
            cleanerJs.contains("var hasMedia = el.querySelector && !!el.querySelector('img, picture, svg');")
        )
    }
}
