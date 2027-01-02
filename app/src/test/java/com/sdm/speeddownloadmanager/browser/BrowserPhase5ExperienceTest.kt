package com.sdm.speeddownloadmanager.browser

import android.app.Application
import androidx.compose.ui.graphics.Color
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.local.BrowserHistoryEntity
import com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine
import com.sdm.speeddownloadmanager.ui.theme.AmoledExtendedColors
import com.sdm.speeddownloadmanager.ui.theme.AmoledPrivateContainer
import com.sdm.speeddownloadmanager.ui.theme.DarkExtendedColors
import com.sdm.speeddownloadmanager.ui.theme.DarkOnPrivateContainer
import com.sdm.speeddownloadmanager.ui.theme.DarkPrivateAccent
import com.sdm.speeddownloadmanager.ui.theme.DarkPrivateContainer
import com.sdm.speeddownloadmanager.ui.theme.LightExtendedColors
import com.sdm.speeddownloadmanager.ui.theme.LightOnPrivateContainer
import com.sdm.speeddownloadmanager.ui.theme.LightPrivateAccent
import com.sdm.speeddownloadmanager.ui.theme.LightPrivateContainer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BrowserPhase5ExperienceTest {

    // =========================================================================
    // 1. Smart Omnibox: Local Ranking & Deduplication
    // =========================================================================

    @Test
    fun buildLocalSuggestions_ranksPrefixHostFirst_deduplicatesAndCapsAtFour() {
        val bookmarks = listOf(
            BookmarkEntity(id = 1, title = "Kotlin Docs", url = "https://kotlinlang.org/docs", createdAt = 100L),
            BookmarkEntity(id = 2, title = "GitHub Home", url = "https://github.com/", createdAt = 200L),
            BookmarkEntity(id = 3, title = "Git Guide", url = "https://example.org/git-tutorial", createdAt = 300L)
        )
        val history = listOf(
            // Duplicate of bookmark #2 with www + no trailing slash -> must be deduplicated
            BrowserHistoryEntity(id = 10, title = "GitHub", url = "https://www.github.com", visitedAt = 500L),
            BrowserHistoryEntity(id = 11, title = "GitLab", url = "https://gitlab.com/explore", visitedAt = 490L),
            BrowserHistoryEntity(id = 12, title = "Gitea", url = "https://gitea.io/", visitedAt = 480L),
            BrowserHistoryEntity(id = 13, title = "GitHub Issues", url = "https://github.com/issues", visitedAt = 470L),
            BrowserHistoryEntity(id = 14, title = "Learning Git", url = "https://news.ycombinator.com/git", visitedAt = 460L)
        )

        val results = OmniboxSuggestionEngine.buildLocalSuggestions(
            query = "git",
            bookmarks = bookmarks,
            history = history
        )

        assertEquals(OmniboxSuggestionEngine.DEFAULT_MAX_LOCAL_RESULTS, results.size)
        // Host prefix match + bookmark boost puts GitHub first, and www.github.com duplicate is removed
        assertEquals("https://github.com/", results[0].queryOrUrl)
        assertEquals(OmniboxSuggestionType.BOOKMARK, results[0].type)
        assertEquals(
            results.map { OmniboxSuggestionEngine.normalizeUrlForDedup(it.queryOrUrl) }.distinct().size,
            results.size
        )
    }

    // =========================================================================
    // 2. Smart Omnibox: Live Suggestion Parsers (Google, DuckDuckGo, Bing, Brave, Ecosia)
    // =========================================================================

    @Test
    fun parseSuggestionsResponse_parsesGoogleAndBingOpenSearchFormat() {
        val googleJson = """["kotlin", ["kotlin", "kotlin coroutines", "kotlin flow", "Kotlin Flow", "kotlin multiplatform"]]"""
        val parsed = OmniboxSuggestionEngine.parseSuggestionsResponse(
            rawBody = googleJson,
            originalQuery = "kotlin"
        )

        assertEquals(
            listOf("kotlin coroutines", "kotlin flow", "kotlin multiplatform"),
            parsed
        )
    }

    @Test
    fun parseSuggestionsResponse_parsesDuckDuckGoLegacyAndObjectFormats() {
        val ddgLegacyJson = """[{"phrase":"android studio"},{"phrase":"android jetpack compose"},{"phrase":"android"}]"""
        val parsedDdg = OmniboxSuggestionEngine.parseSuggestionsResponse(
            rawBody = ddgLegacyJson,
            originalQuery = "android"
        )
        assertEquals(listOf("android studio", "android jetpack compose"), parsedDdg)

        val objectJson = """{"query":"speed","suggestions":["speed test","speed download manager"]}"""
        val parsedObj = OmniboxSuggestionEngine.parseSuggestionsResponse(
            rawBody = objectJson,
            originalQuery = "speed"
        )
        assertEquals(listOf("speed test", "speed download manager"), parsedObj)
    }

    @Test
    fun parseSuggestionsResponse_malformedOrEmptyBody_failsSilently() {
        assertTrue(OmniboxSuggestionEngine.parseSuggestionsResponse("").isEmpty())
        assertTrue(OmniboxSuggestionEngine.parseSuggestionsResponse("{broken json").isEmpty())
        assertTrue(OmniboxSuggestionEngine.parseSuggestionsResponse(null).isEmpty())
    }

    // =========================================================================
    // 3. Smart Omnibox: Strict Privacy Guardrails
    // =========================================================================

    @Test
    fun shouldFetchLiveSuggestions_blocksPrivateTabsDisabledSettingUrlsAndUnsupportedEngines() {
        // Allowed in normal tab for search keywords on supported engines
        assertTrue(
            OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = "android compose",
                engine = BrowserSearchEngine.GOOGLE,
                isPrivate = false,
                searchSuggestionsEnabled = true
            )
        )
        assertTrue(
            OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = "privacy browser",
                engine = BrowserSearchEngine.DUCKDUCKGO,
                isPrivate = false,
                searchSuggestionsEnabled = true
            )
        )
        assertTrue(
            OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = "kotlin flow",
                engine = BrowserSearchEngine.BING,
                isPrivate = false,
                searchSuggestionsEnabled = true
            )
        )
        assertTrue(
            OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = "kotlin flow",
                engine = BrowserSearchEngine.BRAVE,
                isPrivate = false,
                searchSuggestionsEnabled = true
            )
        )
        assertTrue(
            OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = "plant trees",
                engine = BrowserSearchEngine.ECOSIA,
                isPrivate = false,
                searchSuggestionsEnabled = true
            )
        )

        // Blocked in Private tabs
        assertFalse(
            OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = "android compose",
                engine = BrowserSearchEngine.GOOGLE,
                isPrivate = true,
                searchSuggestionsEnabled = true
            )
        )

        // Blocked when user disables search suggestions
        assertFalse(
            OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = "android compose",
                engine = BrowserSearchEngine.GOOGLE,
                isPrivate = false,
                searchSuggestionsEnabled = false
            )
        )

        // Blocked for URLs, domains, IPs, localhost
        val urlLikeInputs = listOf(
            "https://example.com",
            "http://internal.corp/secret",
            "github.com",
            "192.168.1.1",
            "localhost:8080",
            "about:blank"
        )
        urlLikeInputs.forEach { input ->
            assertFalse(
                "Expected URL-like input '$input' to block live suggestions",
                OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                    query = input,
                    engine = BrowserSearchEngine.GOOGLE,
                    isPrivate = false,
                    searchSuggestionsEnabled = true
                )
            )
        }

        // Safely skipped for STARTPAGE and CUSTOM
        assertFalse(
            OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = "android compose",
                engine = BrowserSearchEngine.STARTPAGE,
                isPrivate = false,
                searchSuggestionsEnabled = true
            )
        )
        assertFalse(
            OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = "android compose",
                engine = BrowserSearchEngine.CUSTOM,
                isPrivate = false,
                searchSuggestionsEnabled = true
            )
        )
    }

    @Test
    fun fetchLiveSuggestions_inPrivateTab_neverInvokesHttpClient() = runTest {
        var clientCalled = false
        val results = OmniboxSuggestionEngine.fetchLiveSuggestions(
            query = "secret query",
            engine = BrowserSearchEngine.GOOGLE,
            isPrivate = true,
            searchSuggestionsEnabled = true,
            clientProvider = {
                clientCalled = true
                OkHttpClient()
            }
        )
        assertTrue(results.isEmpty())
        assertFalse(clientCalled)
    }

    // =========================================================================
    // 4. Swipe Address Bar Neighbor Tab Calculation
    // =========================================================================

    @Test
    fun findNeighborTabId_staysWithinSamePrivacySegmentAndRespectsBoundaries() {
        val tabs = listOf(
            BrowserTabState(tabId = "n1", isPrivate = false),
            BrowserTabState(tabId = "p1", isPrivate = true),
            BrowserTabState(tabId = "n2", isPrivate = false),
            BrowserTabState(tabId = "p2", isPrivate = true),
            BrowserTabState(tabId = "n3", isPrivate = false)
        )

        // Normal segment: n1 <-> n2 <-> n3 (never jumps to p1 or p2)
        assertNull(BrowserTabSwipeHelper.findNeighborTabId(tabs, "n1", direction = -1))
        assertEquals("n2", BrowserTabSwipeHelper.findNeighborTabId(tabs, "n1", direction = +1))
        assertEquals("n1", BrowserTabSwipeHelper.findNeighborTabId(tabs, "n2", direction = -1))
        assertEquals("n3", BrowserTabSwipeHelper.findNeighborTabId(tabs, "n2", direction = +1))
        assertNull(BrowserTabSwipeHelper.findNeighborTabId(tabs, "n3", direction = +1))

        // Private segment: p1 <-> p2 (never jumps to n1, n2, or n3)
        assertNull(BrowserTabSwipeHelper.findNeighborTabId(tabs, "p1", direction = -1))
        assertEquals("p2", BrowserTabSwipeHelper.findNeighborTabId(tabs, "p1", direction = +1))
        assertEquals("p1", BrowserTabSwipeHelper.findNeighborTabId(tabs, "p2", direction = -1))
        assertNull(BrowserTabSwipeHelper.findNeighborTabId(tabs, "p2", direction = +1))

        // Direction 0 is a no-op
        assertNull(BrowserTabSwipeHelper.findNeighborTabId(tabs, "n2", direction = 0))
    }

    // =========================================================================
    // 5. Page Text Zoom Helper (75%..200%, 5% step, reset 100%)
    // =========================================================================

    @Test
    fun textZoomHelper_clampsStepsAndResetsAccurately() {
        assertEquals(75, BrowserTextZoomHelper.clamp(10))
        assertEquals(200, BrowserTextZoomHelper.clamp(500))
        assertEquals(125, BrowserTextZoomHelper.clamp(125))

        assertEquals(105, BrowserTextZoomHelper.stepUp(100))
        assertEquals(200, BrowserTextZoomHelper.stepUp(200))
        assertEquals(200, BrowserTextZoomHelper.stepUp(198))

        assertEquals(95, BrowserTextZoomHelper.stepDown(100))
        assertEquals(75, BrowserTextZoomHelper.stepDown(75))
        assertEquals(75, BrowserTextZoomHelper.stepDown(77))

        assertEquals(100, BrowserTextZoomHelper.reset())
    }

    // =========================================================================
    // 6. Clear Browsing Data Granular Defaults & Validation
    // =========================================================================

    @Test
    fun clearBrowsingDataOptions_defaultsAndEmptySelectionGuard() {
        val defaults = ClearBrowsingDataOptions()
        assertTrue(defaults.clearHistory)
        assertTrue(defaults.clearCache)
        assertTrue(defaults.clearCookiesAndSiteData)
        assertFalse(defaults.clearSavedSession)
        assertFalse(defaults.clearPerSiteSettings)
        assertTrue(defaults.hasAnySelection)

        val noneSelected = ClearBrowsingDataOptions(
            clearHistory = false,
            clearCache = false,
            clearCookiesAndSiteData = false,
            clearSavedSession = false,
            clearPerSiteSettings = false
        )
        assertFalse(noneSelected.hasAnySelection)
    }

    // =========================================================================
    // 7. Quick Search Engine Switcher: Monograms, Dynamic Labels & Options List
    // =========================================================================

    @Test
    fun searchEngineQuickSwitcher_monogramsAndPresetLabelsMatchAllEngines() {
        assertEquals("G", BrowserSearchEngineQuickSwitcher.badgeMonogram(BrowserSearchEngine.GOOGLE))
        assertEquals("D", BrowserSearchEngineQuickSwitcher.badgeMonogram(BrowserSearchEngine.DUCKDUCKGO))
        assertEquals("B", BrowserSearchEngineQuickSwitcher.badgeMonogram(BrowserSearchEngine.BING))
        assertEquals("Br", BrowserSearchEngineQuickSwitcher.badgeMonogram(BrowserSearchEngine.BRAVE))
        assertEquals("S", BrowserSearchEngineQuickSwitcher.badgeMonogram(BrowserSearchEngine.STARTPAGE))
        assertEquals("E", BrowserSearchEngineQuickSwitcher.badgeMonogram(BrowserSearchEngine.ECOSIA))
        assertNull(BrowserSearchEngineQuickSwitcher.badgeMonogram(BrowserSearchEngine.CUSTOM))

        assertEquals("Google", BrowserSearchEngineQuickSwitcher.presetDisplayName(BrowserSearchEngine.GOOGLE))
        assertEquals("DuckDuckGo", BrowserSearchEngineQuickSwitcher.presetDisplayName(BrowserSearchEngine.DUCKDUCKGO))
        assertEquals("Bing", BrowserSearchEngineQuickSwitcher.presetDisplayName(BrowserSearchEngine.BING))
        assertEquals("Brave Search", BrowserSearchEngineQuickSwitcher.presetDisplayName(BrowserSearchEngine.BRAVE))
        assertEquals("Startpage", BrowserSearchEngineQuickSwitcher.presetDisplayName(BrowserSearchEngine.STARTPAGE))
        assertEquals("Ecosia", BrowserSearchEngineQuickSwitcher.presetDisplayName(BrowserSearchEngine.ECOSIA))
        assertNull(BrowserSearchEngineQuickSwitcher.presetDisplayName(BrowserSearchEngine.CUSTOM))
    }

    @Test
    fun searchEngineQuickSwitcher_hidesCustomWhenUrlMissingOrInvalid_andIncludesWhenValid() {
        val builtInOnly = listOf(
            BrowserSearchEngine.GOOGLE,
            BrowserSearchEngine.DUCKDUCKGO,
            BrowserSearchEngine.BING,
            BrowserSearchEngine.BRAVE,
            BrowserSearchEngine.STARTPAGE,
            BrowserSearchEngine.ECOSIA
        )

        // Blank, http-only, missing %s, or private/localhost URLs must hide CUSTOM
        assertEquals(builtInOnly, BrowserSearchEngineQuickSwitcher.availableOptions(""))
        assertEquals(builtInOnly, BrowserSearchEngineQuickSwitcher.availableOptions("   "))
        assertEquals(builtInOnly, BrowserSearchEngineQuickSwitcher.availableOptions("http://kagi.com/search?q=%s"))
        assertEquals(builtInOnly, BrowserSearchEngineQuickSwitcher.availableOptions("https://kagi.com/search?q=test"))
        assertEquals(builtInOnly, BrowserSearchEngineQuickSwitcher.availableOptions("https://localhost/search?q=%s"))

        // Valid public https:// URL with %s includes CUSTOM at the end
        val validCustomUrl = "https://kagi.com/search?q=%s"
        assertEquals(
            builtInOnly + BrowserSearchEngine.CUSTOM,
            BrowserSearchEngineQuickSwitcher.availableOptions(validCustomUrl)
        )

        // Effective engine safely falls back to GOOGLE if CUSTOM has no valid URL
        assertEquals(
            BrowserSearchEngine.GOOGLE,
            BrowserSearchEngineQuickSwitcher.resolveEffectiveEngine(BrowserSearchEngine.CUSTOM, "")
        )
        assertEquals(
            BrowserSearchEngine.GOOGLE,
            BrowserSearchEngineQuickSwitcher.resolveEffectiveEngine(
                BrowserSearchEngine.CUSTOM,
                "http://insecure.example.com/?q=%s"
            )
        )
        assertEquals(
            BrowserSearchEngine.CUSTOM,
            BrowserSearchEngineQuickSwitcher.resolveEffectiveEngine(
                BrowserSearchEngine.CUSTOM,
                validCustomUrl
            )
        )
        assertEquals(
            BrowserSearchEngine.DUCKDUCKGO,
            BrowserSearchEngineQuickSwitcher.resolveEffectiveEngine(
                BrowserSearchEngine.DUCKDUCKGO,
                ""
            )
        )
    }

    @Test
    fun searchEngineQuickSwitcher_mapsAllSixPresetsToDistinctColoredVectorDrawables_andNullForCustom() {
        val expectedIcons = mapOf(
            BrowserSearchEngine.GOOGLE to R.drawable.ic_search_engine_google,
            BrowserSearchEngine.BING to R.drawable.ic_search_engine_bing,
            BrowserSearchEngine.DUCKDUCKGO to R.drawable.ic_search_engine_duckduckgo,
            BrowserSearchEngine.BRAVE to R.drawable.ic_search_engine_brave,
            BrowserSearchEngine.STARTPAGE to R.drawable.ic_search_engine_startpage,
            BrowserSearchEngine.ECOSIA to R.drawable.ic_search_engine_ecosia
        )

        expectedIcons.forEach { (engine, expectedResId) ->
            assertEquals(expectedResId, BrowserSearchEngineQuickSwitcher.iconRes(engine))
        }
        assertEquals(6, expectedIcons.values.distinct().size)
        assertNull(BrowserSearchEngineQuickSwitcher.iconRes(BrowserSearchEngine.CUSTOM))
    }

    // =========================================================================
    // 8. URL & Domain Input Sanitizer (IME Auto-Space After Dot Fix)
    // =========================================================================

    @Test
    fun sanitizeLiveOmniboxInput_trimsAutoInsertedSpaceAfterDotOnSpacelessUrls_andKeepsSearchSpaces() {
        // IME inserts ". " at end of spaceless domain/URL prefix
        assertEquals(
            "example.",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("example", "example. ")
        )
        assertEquals(
            "https://github.",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("https://github", "https://github. ")
        )
        assertEquals(
            "www.",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("www", "www. ")
        )

        // Mid-string ". " insertion inside spaceless URL
        assertEquals(
            "https://github.com",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("https://githubcom", "https://github. com")
        )

        // Two-step IME "." then " " on an explicit URL or multi-label host prefix
        assertEquals(
            "https://github.",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("https://github.", "https://github. ")
        )
        assertEquals(
            "www.google.",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("www.google.", "www.google. ")
        )
        assertEquals(
            "sub.example.",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("sub.example.", "sub.example. ")
        )

        // Normal search queries with spaces remain untouched
        assertEquals(
            "kotlin ",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("kotlin", "kotlin ")
        )
        assertEquals(
            "kotlin compose",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("kotlin ", "kotlin compose")
        )
        assertEquals(
            "versi 1. ",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("versi 1", "versi 1. ")
        )
        // Explicit second space tap after single-word abbreviation ("dr." -> "dr. ") is allowed
        assertEquals(
            "dr. ",
            BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput("dr.", "dr. ")
        )
    }

    @Test
    fun normalizeBeforeNavigation_repairsDotSpacesInUrlsAndDomains_withoutAlteringSearchQueries() {
        // Clearly URLs / domains / IPs -> stray dot-spaces repaired
        assertEquals(
            "https://example.com/path",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("https://example. com/path")
        )
        assertEquals(
            "http://sub.example.org:8080/login?next=1",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("http://sub. example. org:8080/login?next=1")
        )
        assertEquals(
            "www.google.com",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("www.google. com")
        )
        assertEquals(
            "www.google.co.id",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("www. google. co. id")
        )
        assertEquals(
            "example.com",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("example. com")
        )
        assertEquals(
            "github.com/sdm/app",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("github. com/sdm/app")
        )
        assertEquals(
            "192.168.1.1:8080",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("192. 168. 1. 1:8080")
        )

        // End-to-end integration with BrowserViewModel.resolveAddressInput
        assertEquals(
            "https://example.com/path",
            BrowserViewModel.resolveAddressInput("https://example. com/path", BrowserSearchEngine.GOOGLE)
        )
        assertEquals(
            "https://www.google.com",
            BrowserViewModel.resolveAddressInput("www.google. com", BrowserSearchEngine.GOOGLE)
        )
        assertEquals(
            "https://example.com",
            BrowserViewModel.resolveAddressInput("example. com", BrowserSearchEngine.GOOGLE)
        )

        // Ordinary search queries must NEVER be turned into domains
        assertEquals(
            "versi 1. 5 terbaru",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("versi 1. 5 terbaru")
        )
        assertEquals(
            "berita hari ini",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("berita hari ini")
        )
        assertEquals(
            "1. 5",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("1. 5")
        )
        assertEquals(
            "dr. strange",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("dr. strange")
        )
        assertEquals(
            "mr. bean",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("mr. bean")
        )
        assertEquals(
            "node. js",
            BrowserUrlInputSanitizer.normalizeBeforeNavigation("node. js")
        )
        assertTrue(
            BrowserViewModel.resolveAddressInput(
                "versi 1. 5 terbaru",
                BrowserSearchEngine.DUCKDUCKGO
            ).startsWith("https://duckduckgo.com/?q=")
        )
    }

    @Test
    fun stripStrayDotSpaces_cleansPureUrlAndDomainInputs_preservingMultilineBreaks() {
        assertEquals(
            "https://cdn.example.com/files/archive.zip",
            BrowserUrlInputSanitizer.stripStrayDotSpaces("https://cdn. example. com/files/archive. zip")
        )
        assertEquals(
            "*.media.example.co.id",
            BrowserUrlInputSanitizer.stripStrayDotSpaces("*. media. example. co. id")
        )
        assertEquals(
            "https://one.example.com/a.zip\nhttps://two.example.org/b.mp4",
            BrowserUrlInputSanitizer.stripStrayDotSpaces(
                "https://one. example. com/a. zip\nhttps://two. example. org/b. mp4"
            )
        )
    }

    // =========================================================================
    // 9. Firefox-Style Search Query Extraction in Address Bar & Omnibox
    // =========================================================================

    @Test
    fun extractSearchQuery_recognizesAllSixBuiltInPresets_andDecodesEncodedQueries() {
        // 1. Google (google.* / www.google.* with /search)
        assertEquals(
            "kotlin coroutines",
            BrowserSearchEngine.extractSearchQuery("https://www.google.com/search?q=kotlin%20coroutines")
        )
        assertEquals(
            "tes speed",
            BrowserSearchEngine.extractSearchQuery("https://google.co.id/search?hl=id&q=tes+speed&oq=tes")
        )
        assertEquals(
            "C++ guide",
            BrowserSearchEngine.extractSearchQuery("https://www.google.com.au/search?q=%20C%2B%2B+guide%20")
        )

        // 2. DuckDuckGo (duckduckgo.com / www / html / lite)
        assertEquals(
            "tes speed",
            BrowserSearchEngine.extractSearchQuery("https://duckduckgo.com/?q=tes+speed")
        )
        assertEquals(
            "kotlin coroutines",
            BrowserSearchEngine.extractSearchQuery("https://www.duckduckgo.com/?t=h_&q=kotlin%20coroutines&ia=web")
        )
        assertEquals(
            "speed browser",
            BrowserSearchEngine.extractSearchQuery("https://html.duckduckgo.com/html/?q=speed+browser")
        )
        assertEquals(
            "privacy first",
            BrowserSearchEngine.extractSearchQuery("https://lite.duckduckgo.com/lite/?q=privacy%20first")
        )

        // 3. Bing (bing.com / www.bing.com with /search)
        assertEquals(
            "kotlin coroutines",
            BrowserSearchEngine.extractSearchQuery("https://www.bing.com/search?q=kotlin%20coroutines&form=QBLH")
        )
        assertEquals(
            "tes speed",
            BrowserSearchEngine.extractSearchQuery("https://bing.com/search?q=tes+speed")
        )

        // 4. Brave Search (search.brave.com with /search, /images, /news, /videos)
        assertEquals(
            "kotlin coroutines",
            BrowserSearchEngine.extractSearchQuery("https://search.brave.com/search?q=kotlin%20coroutines")
        )
        assertEquals(
            "tes speed",
            BrowserSearchEngine.extractSearchQuery("https://search.brave.com/images?q=tes+speed")
        )
        assertEquals(
            "android 16",
            BrowserSearchEngine.extractSearchQuery("https://search.brave.com/news?q=android+16")
        )
        assertEquals(
            "jetpack compose",
            BrowserSearchEngine.extractSearchQuery("https://search.brave.com/videos?q=jetpack%20compose")
        )

        // 5. Startpage (startpage.com / www.startpage.com with /do/search or /sp/search, q or query)
        assertEquals(
            "tes",
            BrowserSearchEngine.extractSearchQuery("https://www.startpage.com/do/search?q=tes")
        )
        assertEquals(
            "tes speed",
            BrowserSearchEngine.extractSearchQuery("https://startpage.com/do/search?q=tes+speed")
        )
        assertEquals(
            "kotlin coroutines",
            BrowserSearchEngine.extractSearchQuery("https://www.startpage.com/sp/search?query=kotlin%20coroutines")
        )
        assertEquals(
            "tes speed",
            BrowserSearchEngine.extractSearchQuery("https://startpage.com/sp/search?q=&query=tes+speed")
        )

        // 6. Ecosia (ecosia.org / www.ecosia.org with /search)
        assertEquals(
            "kotlin coroutines",
            BrowserSearchEngine.extractSearchQuery("https://www.ecosia.org/search?q=kotlin%20coroutines")
        )
        assertEquals(
            "tes speed",
            BrowserSearchEngine.extractSearchQuery("https://ecosia.org/search?method=index&q=tes+speed")
        )
    }

    @Test
    fun extractSearchQuery_recognizesValidCustomSearchEngineTemplates() {
        val kagiTemplate = "https://kagi.com/search?q=%s"
        assertEquals(
            "kotlin coroutines",
            BrowserSearchEngine.extractSearchQuery(
                url = "https://kagi.com/search?q=kotlin%20coroutines",
                customSearchEngineUrl = kagiTemplate
            )
        )
        assertEquals(
            "tes speed",
            BrowserSearchEngine.extractSearchQuery(
                url = "https://www.kagi.com/search?q=tes+speed",
                customSearchEngineUrl = kagiTemplate
            )
        )

        val wikiTemplate = "https://id.wikipedia.org/w/index.php?search=%s"
        assertEquals(
            "Indonesia Raya",
            BrowserSearchEngine.extractSearchQuery(
                url = "https://id.wikipedia.org/w/index.php?search=Indonesia+Raya&title=Istimewa%3APencarian",
                customSearchEngineUrl = wikiTemplate
            )
        )
        // Different subdomain (en.wikipedia.org vs id.wikipedia.org) must not match
        assertNull(
            BrowserSearchEngine.extractSearchQuery(
                url = "https://en.wikipedia.org/w/index.php?search=Indonesia+Raya",
                customSearchEngineUrl = wikiTemplate
            )
        )
        // Different path on same host must not match
        assertNull(
            BrowserSearchEngine.extractSearchQuery(
                url = "https://kagi.com/settings?q=appearance",
                customSearchEngineUrl = kagiTemplate
            )
        )
    }

    @Test
    fun extractSearchQuery_returnsNullForOrdinaryPagesNonSearchServicesAndEmptyQueries() {
        assertNull(BrowserSearchEngine.extractSearchQuery(null))
        assertNull(BrowserSearchEngine.extractSearchQuery(""))
        assertNull(BrowserSearchEngine.extractSearchQuery("   "))
        assertNull(BrowserSearchEngine.extractSearchQuery("tes"))
        assertNull(BrowserSearchEngine.extractSearchQuery("https://example.com"))
        assertNull(BrowserSearchEngine.extractSearchQuery("https://github.com/search?q=sdm"))
        assertNull(BrowserSearchEngine.extractSearchQuery("https://mail.google.com/mail/u/0/#inbox"))
        assertNull(BrowserSearchEngine.extractSearchQuery("https://maps.google.com/maps?q=jakarta"))
        assertNull(BrowserSearchEngine.extractSearchQuery("https://www.google.com/maps/search/cafe"))
        assertNull(BrowserSearchEngine.extractSearchQuery("https://drive.google.com/drive/search?q=report"))
        assertNull(BrowserSearchEngine.extractSearchQuery("https://google.evil.com/search?q=phishing"))
        assertNull(BrowserSearchEngine.extractSearchQuery("https://www.google.com/search?q="))
        assertNull(BrowserSearchEngine.extractSearchQuery("https://www.startpage.com/do/search?q=%20+%20"))
    }

    // =========================================================================
    // 10. Web Dark Mode Double-Inversion Guard & Stealth Indigo-Violet Private Palette
    // =========================================================================

    @Test
    fun webDarkModeEnableScript_removesOldStyleBeforeMeasuring_andContainsSmartLuminanceAndColorSchemeGuards() {
        val script = WebDarkModeScriptHelper.buildEnableScript(
            WebDarkModeScriptHelper.NativeDarkeningMode.ALGORITHMIC
        )

        // Uses standardized style ID and strips any existing dark style BEFORE measuring computed colors
        assertTrue(script.contains(WebDarkModeScriptHelper.STYLE_ELEMENT_ID))
        val evaluateStart = script.indexOf("function evaluateAndApply")
        assertTrue("evaluateAndApply function must exist", evaluateStart >= 0)
        val removeCallIdx = script.indexOf("removeExistingDarkStyle();", evaluateStart)
        val measureCallIdx = script.indexOf("resolveEffectiveBackground(", evaluateStart)
        assertTrue("Old style must be removed inside evaluateAndApply", removeCallIdx > evaluateStart)
        assertTrue(
            "Old dark style must be removed BEFORE measuring page computed colors",
            removeCallIdx < measureCallIdx
        )

        // Checks documentElement, body, fallback containers, and elementFromPoint with opaque alpha > 0.2
        assertTrue(script.contains("getComputedStyle(docEl).backgroundColor"))
        assertTrue(script.contains("getComputedStyle(body).backgroundColor"))
        assertTrue(script.contains("main, #main, #app"))
        assertTrue(script.contains("document.elementFromPoint"))
        assertTrue(script.contains("0.299 * c.r + 0.587 * c.g + 0.114 * c.b"))
        assertTrue(script.contains("bgL < 0.45"))

        // Checks <meta name="color-scheme">, computedStyle colorScheme, and light text luminance > 0.6
        assertTrue(script.contains("meta[name=\"color-scheme\"]"))
        assertTrue(script.contains(".colorScheme"))
        assertTrue(script.contains("hasDarkColorScheme && textL > 0.6"))

        // Preserves media elements when fallback CSS filter is injected on genuinely light pages
        assertTrue(script.contains("img, video, picture, canvas, svg, iframe"))
    }

    @Test
    fun webDarkModeLuminanceAndDisableHelpers_preventDoubleInversionOnNativeDarkPagesAndCleanlyRemoveStyle() {
        // Google dark background (#202124 -> RGB 32, 33, 36) has L ~ 0.129 < 0.45 -> must skip CSS invert
        val googleDarkL = WebDarkModeScriptHelper.computeRelativeLuminance(32, 33, 36)
        assertTrue(googleDarkL < WebDarkModeScriptHelper.DARK_BG_LUMINANCE_THRESHOLD)
        assertTrue(
            WebDarkModeScriptHelper.shouldSkipCssInvert(
                effectiveBgLuminance = googleDarkL,
                hasDarkColorScheme = false,
                textLuminance = null
            )
        )

        // Transparent background with color-scheme: dark and light text (#E8EAED -> RGB 232, 234, 237) -> skip CSS invert
        val lightTextL = WebDarkModeScriptHelper.computeRelativeLuminance(232, 234, 237)
        assertTrue(lightTextL > WebDarkModeScriptHelper.LIGHT_TEXT_LUMINANCE_THRESHOLD)
        assertTrue(
            WebDarkModeScriptHelper.shouldSkipCssInvert(
                effectiveBgLuminance = null,
                hasDarkColorScheme = true,
                textLuminance = lightTextL
            )
        )

        // Legacy bright white blog (#FFFFFF) with dark text (#111111) -> must NOT skip fallback dark CSS
        val whiteBgL = WebDarkModeScriptHelper.computeRelativeLuminance(255, 255, 255)
        val darkTextL = WebDarkModeScriptHelper.computeRelativeLuminance(17, 17, 17)
        assertFalse(
            WebDarkModeScriptHelper.shouldSkipCssInvert(
                effectiveBgLuminance = whiteBgL,
                hasDarkColorScheme = false,
                textLuminance = darkTextL
            )
        )

        // Disable script cleanly removes style element without injecting any new filter or <style>
        val disableScript = WebDarkModeScriptHelper.buildDisableScript()
        assertTrue(disableScript.contains(WebDarkModeScriptHelper.STYLE_ELEMENT_ID))
        assertTrue(disableScript.contains("removeChild"))
        assertFalse(disableScript.contains("createElement('style')"))
        assertFalse(disableScript.contains("appendChild"))
        assertFalse(disableScript.contains("invert("))
    }

    @Test
    fun privateTabPalette_usesStealthIndigoVioletTokens_andRemainsDistinctFromWarningInDarkAndAmoledThemes() {
        // Dark theme stealth indigo-violet tokens
        assertEquals(Color(0xFFA78BFA), DarkPrivateAccent)
        assertEquals(Color(0xFF1D172B), DarkPrivateContainer)
        assertEquals(Color(0xFFE9E2FF), DarkOnPrivateContainer)
        assertEquals(Color(0xFFA78BFA), DarkExtendedColors.privateAccent)
        assertEquals(Color(0xFF1D172B), DarkExtendedColors.privateContainer)
        assertEquals(Color(0xFFE9E2FF), DarkExtendedColors.onPrivateContainer)

        // AMOLED Black theme midnight stealth container override
        assertEquals(Color(0xFF14101F), AmoledPrivateContainer)
        assertEquals(Color(0xFFA78BFA), AmoledExtendedColors.privateAccent)
        assertEquals(Color(0xFF14101F), AmoledExtendedColors.privateContainer)
        assertEquals(Color(0xFFE9E2FF), AmoledExtendedColors.onPrivateContainer)
        assertNotEquals(DarkExtendedColors.privateContainer, AmoledExtendedColors.privateContainer)

        // Light theme refined indigo-violet tokens
        assertEquals(Color(0xFF6D28D9), LightPrivateAccent)
        assertEquals(Color(0xFFF3F0FF), LightPrivateContainer)
        assertEquals(Color(0xFF3B1A78), LightOnPrivateContainer)
        assertEquals(Color(0xFF6D28D9), LightExtendedColors.privateAccent)
        assertEquals(Color(0xFFF3F0FF), LightExtendedColors.privateContainer)
        assertEquals(Color(0xFF3B1A78), LightExtendedColors.onPrivateContainer)

        // Private Tab tokens must never collide with warning tokens
        assertNotEquals(DarkExtendedColors.warning, DarkExtendedColors.privateAccent)
        assertNotEquals(DarkExtendedColors.warningContainer, DarkExtendedColors.privateContainer)
        assertNotEquals(DarkExtendedColors.onWarningContainer, DarkExtendedColors.onPrivateContainer)
        assertNotEquals(AmoledExtendedColors.warning, AmoledExtendedColors.privateAccent)
        assertNotEquals(AmoledExtendedColors.warningContainer, AmoledExtendedColors.privateContainer)
        assertNotEquals(AmoledExtendedColors.onWarningContainer, AmoledExtendedColors.onPrivateContainer)
    }
}
