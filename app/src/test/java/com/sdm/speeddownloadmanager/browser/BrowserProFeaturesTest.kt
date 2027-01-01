package com.sdm.speeddownloadmanager.browser

import com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BrowserProFeaturesTest {

    // =========================================================================
    // 1. Undo Close Tab Stack
    // =========================================================================

    @Test
    fun undoStack_pushAndPop_preservesUrlTitleDesktopAndIndexInLifoOrder() {
        val stack = UndoCloseTabStack(maxEntries = 10)

        assertTrue(
            stack.pushIfEligible(
                url = "https://example.com/article",
                title = "Example Article",
                isDesktopMode = false,
                isPrivate = false,
                isNewTabPage = false,
                previousIndex = 0
            )
        )
        assertTrue(
            stack.pushIfEligible(
                url = "https://docs.kotlinlang.org",
                title = "Kotlin Docs",
                isDesktopMode = true,
                isPrivate = false,
                isNewTabPage = false,
                previousIndex = 2
            )
        )

        assertEquals(2, stack.size())

        val second = stack.popLast()
        assertNotNull(second)
        assertEquals("https://docs.kotlinlang.org", second!!.url)
        assertEquals("Kotlin Docs", second.title)
        assertTrue(second.isDesktopMode)
        assertEquals(2, second.previousIndex)

        val first = stack.popLast()
        assertNotNull(first)
        assertEquals("https://example.com/article", first!!.url)
        assertEquals("Example Article", first.title)
        assertFalse(first.isDesktopMode)
        assertEquals(0, first.previousIndex)

        assertNull(stack.popLast())
        assertTrue(stack.isEmpty())
    }

    @Test
    fun undoStack_enforcesMaxLimitOfTenEntries() {
        val stack = UndoCloseTabStack()

        for (i in 1..12) {
            assertTrue(
                stack.pushIfEligible(
                    url = "https://site$i.example.com",
                    title = "Site $i",
                    isDesktopMode = i % 2 == 0,
                    isPrivate = false,
                    isNewTabPage = false,
                    previousIndex = i
                )
            )
        }

        assertEquals(10, stack.size())
        // Newest is #12, oldest remaining is #3 (#1 and #2 evicted)
        val poppedUrls = mutableListOf<String>()
        while (!stack.isEmpty()) {
            poppedUrls.add(stack.popLast()!!.url)
        }
        assertEquals(10, poppedUrls.size)
        assertEquals("https://site12.example.com", poppedUrls.first())
        assertEquals("https://site3.example.com", poppedUrls.last())
    }

    @Test
    fun undoStack_neverStoresPrivateNewTabOrNonHttpUrls() {
        val stack = UndoCloseTabStack()

        assertFalse(
            stack.pushIfEligible(
                url = "https://secret.example.com",
                title = "Secret",
                isDesktopMode = false,
                isPrivate = true,
                isNewTabPage = false,
                previousIndex = 0
            )
        )
        assertFalse(
            stack.pushIfEligible(
                url = "",
                title = "",
                isDesktopMode = false,
                isPrivate = false,
                isNewTabPage = true,
                previousIndex = 0
            )
        )
        assertFalse(
            stack.pushIfEligible(
                url = "about:blank",
                title = "Blank",
                isDesktopMode = false,
                isPrivate = false,
                isNewTabPage = false,
                previousIndex = 0
            )
        )
        assertFalse(
            stack.pushIfEligible(
                url = "javascript:alert(1)",
                title = "JS",
                isDesktopMode = false,
                isPrivate = false,
                isNewTabPage = false,
                previousIndex = 0
            )
        )
        assertFalse(
            stack.pushIfEligible(
                url = "file:///etc/hosts",
                title = "File",
                isDesktopMode = false,
                isPrivate = false,
                isNewTabPage = false,
                previousIndex = 0
            )
        )

        assertTrue(stack.isEmpty())
        assertNull(stack.popLast())
    }

    // =========================================================================
    // 2. Session Restore Codec
    // =========================================================================

    @Test
    fun sessionCodec_serializeAndParse_excludesPrivateNtpAndNonHttpAndPreservesActiveIndex() {
        val tabs = listOf(
            BrowserTabState(tabId = "t1", url = "https://private.example.com", title = "Private", isNewTabPage = false, isPrivate = true),
            BrowserTabState(tabId = "t2", url = "", title = "", isNewTabPage = true, isPrivate = false),
            BrowserTabState(tabId = "t3", url = "https://news.ycombinator.com", title = "HN", isDesktopMode = false, isNewTabPage = false, isPrivate = false),
            BrowserTabState(tabId = "t4", url = "about:blank", title = "Blank", isNewTabPage = false, isPrivate = false),
            BrowserTabState(tabId = "t5", url = "https://github.com/trending", title = "GitHub", isDesktopMode = true, isNewTabPage = false, isPrivate = false)
        )

        val json = BrowserSessionCodec.serialize(tabs, activeTabId = "t5")
        assertTrue(json.isNotBlank())
        assertFalse(json.contains("private.example.com"))
        assertFalse(json.contains("about:blank"))

        val parsed = BrowserSessionCodec.parse(json)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.tabs.size)
        assertEquals(1, parsed.activeIndex)

        assertEquals("https://news.ycombinator.com", parsed.tabs[0].url)
        assertEquals("HN", parsed.tabs[0].title)
        assertFalse(parsed.tabs[0].isDesktopMode)

        assertEquals("https://github.com/trending", parsed.tabs[1].url)
        assertEquals("GitHub", parsed.tabs[1].title)
        assertTrue(parsed.tabs[1].isDesktopMode)
    }

    @Test
    fun sessionCodec_capsAtTwentyTabsAndHandlesCorruptJsonSafely() {
        val manyTabs = (1..25).map { idx ->
            BrowserTabState(
                tabId = "t$idx",
                url = "https://tab$idx.example.com",
                title = "Tab $idx",
                isNewTabPage = false,
                isPrivate = false
            )
        }
        val json = BrowserSessionCodec.serialize(manyTabs, activeTabId = "t15")
        val parsed = BrowserSessionCodec.parse(json)
        assertNotNull(parsed)
        assertEquals(BrowserSessionCodec.MAX_SAVED_TABS, parsed!!.tabs.size)
        assertEquals(14, parsed.activeIndex)

        assertNull(BrowserSessionCodec.parse(null))
        assertNull(BrowserSessionCodec.parse(""))
        assertNull(BrowserSessionCodec.parse("{not valid json"))
        assertNull(BrowserSessionCodec.parse("""{"v":1,"tabs":[{"url":"javascript:void(0)"}]}"""))
    }

    // =========================================================================
    // 3. Custom Search Engine & resolveAddressInput
    // =========================================================================

    @Test
    fun searchEngine_presetsAndCustomValidationWorkCorrectly() {
        assertEquals(
            "https://www.google.com/search?q=android%20studio",
            BrowserSearchEngine.buildSearchUrl("android studio", BrowserSearchEngine.GOOGLE)
        )
        assertEquals(
            "https://duckduckgo.com/?q=android%20studio",
            BrowserSearchEngine.buildSearchUrl("android studio", BrowserSearchEngine.DUCKDUCKGO)
        )
        assertEquals(
            "https://www.bing.com/search?q=android%20studio",
            BrowserSearchEngine.buildSearchUrl("android studio", BrowserSearchEngine.BING)
        )
        assertEquals(
            "https://search.brave.com/search?q=android%20studio",
            BrowserSearchEngine.buildSearchUrl("android studio", BrowserSearchEngine.BRAVE)
        )
        assertEquals(
            "https://www.startpage.com/do/search?q=android%20studio",
            BrowserSearchEngine.buildSearchUrl("android studio", BrowserSearchEngine.STARTPAGE)
        )
        assertEquals(
            "https://www.ecosia.org/search?q=android%20studio",
            BrowserSearchEngine.buildSearchUrl("android studio", BrowserSearchEngine.ECOSIA)
        )

        // Valid custom URLs
        assertTrue(BrowserSearchEngine.isValidCustomUrl("https://kagi.com/search?q=%s"))
        assertTrue(BrowserSearchEngine.isValidCustomUrl("https://searx.example.org/search?q=%s&lang=en"))

        // Invalid custom URLs
        assertFalse(BrowserSearchEngine.isValidCustomUrl("http://kagi.com/search?q=%s")) // http rejected
        assertFalse(BrowserSearchEngine.isValidCustomUrl("https://kagi.com/search?q=hello")) // missing %s
        assertFalse(BrowserSearchEngine.isValidCustomUrl("https://localhost/search?q=%s")) // non-public host
        assertFalse(BrowserSearchEngine.isValidCustomUrl("https://127.0.0.1/search?q=%s")) // loopback IP
        assertFalse(BrowserSearchEngine.isValidCustomUrl("https://192.168.1.1/search?q=%s")) // private IP
        assertFalse(BrowserSearchEngine.isValidCustomUrl("https://user:pass@kagi.com/search?q=%s")) // userinfo
        assertFalse(BrowserSearchEngine.isValidCustomUrl("https://kagi.com/search?q=%s#frag")) // fragment
        assertFalse(BrowserSearchEngine.isValidCustomUrl("javascript:alert(%s)"))
        assertFalse(BrowserSearchEngine.isValidCustomUrl(""))
    }

    @Test
    fun resolveAddressInput_usesActiveSearchEngineAndFallsBackSafelyToGoogle() {
        assertEquals(
            "https://kagi.com/search?q=speed%20download",
            BrowserViewModel.resolveAddressInput(
                rawInput = "speed download",
                searchEngine = BrowserSearchEngine.CUSTOM,
                customSearchEngineUrl = "https://kagi.com/search?q=%s"
            )
        )

        // Invalid custom template falls back safely to Google
        assertEquals(
            "https://www.google.com/search?q=speed%20download",
            BrowserViewModel.resolveAddressInput(
                rawInput = "speed download",
                searchEngine = BrowserSearchEngine.CUSTOM,
                customSearchEngineUrl = "http://insecure.example.com/?q=%s"
            )
        )

        // Direct domains and explicit URLs bypass search engine
        assertEquals(
            "https://github.com/android",
            BrowserViewModel.resolveAddressInput(
                rawInput = "github.com/android",
                searchEngine = BrowserSearchEngine.DUCKDUCKGO
            )
        )
        assertEquals(
            "http://example.com/test",
            BrowserViewModel.resolveAddressInput(
                rawInput = "http://example.com/test",
                searchEngine = BrowserSearchEngine.BRAVE
            )
        )
    }

    // =========================================================================
    // 4. Per-Site Settings (Desktop Mode & JavaScript)
    // =========================================================================

    @Test
    fun perSitePolicy_normalizesDomainsAndEvaluatesDesktopAndJavaScriptRules() {
        assertEquals("example.com", PerSiteBrowserPolicy.normalizeDomain("https://WWW.Example.COM:443/path?a=1"))
        assertEquals("sub.example.com", PerSiteBrowserPolicy.normalizeDomain("sub.example.com/page"))
        assertEquals("example.org", PerSiteBrowserPolicy.normalizeDomain("  www.example.org. "))
        assertNull(PerSiteBrowserPolicy.normalizeDomain("   "))

        val desktopDomains = setOf("github.com", "docs.example.org")
        assertTrue(PerSiteBrowserPolicy.isDesktopModeEnabledForSite("https://www.github.com/user/repo", desktopDomains))
        assertTrue(PerSiteBrowserPolicy.isDesktopModeEnabledForSite("https://gist.github.com/abc", desktopDomains))
        assertTrue(PerSiteBrowserPolicy.isDesktopModeEnabledForSite("docs.example.org", desktopDomains))
        assertFalse(PerSiteBrowserPolicy.isDesktopModeEnabledForSite("https://example.org", desktopDomains))

        val jsDisabledDomains = setOf("noisy-ads.example", "tracker.net")
        assertFalse(PerSiteBrowserPolicy.isJavaScriptEnabledForSite("https://www.noisy-ads.example/page", jsDisabledDomains))
        assertFalse(PerSiteBrowserPolicy.isJavaScriptEnabledForSite("https://sub.tracker.net/ad", jsDisabledDomains))
        assertTrue(PerSiteBrowserPolicy.isJavaScriptEnabledForSite("https://trusted.example.com", jsDisabledDomains))
        assertTrue(PerSiteBrowserPolicy.isJavaScriptEnabledForSite("https://example.com", emptySet()))
    }
}
