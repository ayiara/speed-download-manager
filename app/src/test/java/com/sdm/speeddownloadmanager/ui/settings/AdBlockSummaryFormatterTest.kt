package com.sdm.speeddownloadmanager.ui.settings

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockFilterListCatalog
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockSubscription
import com.sdm.speeddownloadmanager.browser.adblock.FilterListMetadata
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en")
class AdBlockSummaryFormatterTest {

    private lateinit var enContext: Context
    private lateinit var idContext: Context

    @Before
    fun setUp() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        enContext = base.createConfigurationContext(
            Configuration(base.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        idContext = base.createConfigurationContext(
            Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag("id-ID")) }
        )
    }

    @Test
    fun defaultEnabledAdGuardPreset_countsActivePresetListAndDomains() {
        val settings = AppSettings(
            enabledFilterLists = setOf(AdBlockFilterListCatalog.ID_ADGUARD_DNS),
            adBlockerSubscriptions = emptyList(),
            adBlockerManualRules = emptyList(),
            adBlockerWhitelistedDomains = emptySet()
        )

        val counts = AdBlockSummaryFormatter.computeCounts(
            settings = settings,
            subscribedBlockedDomainCount = 150_000
        )

        assertEquals(1, counts.activePresetListCount)
        assertEquals(0, counts.activeCustomSubscriptionCount)
        assertEquals(1, counts.activeFilterListCount)
        assertEquals(150_000, counts.activeDomainCount)
        assertEquals(0, counts.customRuleCount)
        assertEquals(0, counts.whitelistedSiteCount)

        val enSummary = AdBlockSummaryFormatter.formatSummary(enContext, settings, 150_000)
        assertEquals("1 filter list (150,000 domains) · 0 custom rules · 0 whitelisted", enSummary)
        assertFalse(enSummary.startsWith("0 filter lists"))

        val idSummary = AdBlockSummaryFormatter.formatSummary(idContext, settings, 150_000)
        assertEquals("1 daftar filter (150.000 domain) · 0 aturan kustom · 0 di-whitelist", idSummary)
    }

    @Test
    fun enabledPresetListBeforeMemoryLoad_fallsBackToCachedMetadataDomainCount() {
        val settings = AppSettings(
            enabledFilterLists = setOf(AdBlockFilterListCatalog.ID_ADGUARD_DNS),
            filterListMetadata = mapOf(
                AdBlockFilterListCatalog.ID_ADGUARD_DNS to FilterListMetadata(
                    lastUpdatedEpochMs = 1_700_000_000_000L,
                    ruleCount = 148_500
                ),
                AdBlockFilterListCatalog.ID_OISD_SMALL to FilterListMetadata(
                    lastUpdatedEpochMs = 1_700_000_000_000L,
                    ruleCount = 45_000
                )
            )
        )

        val counts = AdBlockSummaryFormatter.computeCounts(
            settings = settings,
            subscribedBlockedDomainCount = 0
        )

        assertEquals(1, counts.activeFilterListCount)
        assertEquals(148_500, counts.activeDomainCount)
    }

    @Test
    fun enabledPresetListNotYetDownloaded_omitsZeroDomainParenthetical() {
        val settings = AppSettings(
            enabledFilterLists = setOf(AdBlockFilterListCatalog.ID_ADGUARD_DNS),
            filterListMetadata = emptyMap()
        )

        val enSummary = AdBlockSummaryFormatter.formatSummary(enContext, settings, 0)
        assertEquals("1 filter list · 0 custom rules · 0 whitelisted", enSummary)

        val idSummary = AdBlockSummaryFormatter.formatSummary(idContext, settings, 0)
        assertEquals("1 daftar filter · 0 aturan kustom · 0 di-whitelist", idSummary)
    }

    @Test
    fun presetListsAndEnabledCustomSubscriptionsAndRulesAndWhitelist_aggregatedAccurately() {
        val enabledSub = AdBlockSubscription(
            id = "sub_custom_1",
            name = "Custom EasyList",
            url = "https://example.com/custom.txt",
            enabled = true,
            ruleCount = 2_500,
            lastUpdatedEpochMs = 1_700_000_000_000L
        )
        val disabledSub = AdBlockSubscription(
            id = "sub_custom_2",
            name = "Disabled List",
            url = "https://example.com/disabled.txt",
            enabled = false,
            ruleCount = 9_000,
            lastUpdatedEpochMs = 1_700_000_000_000L
        )
        val settings = AppSettings(
            enabledFilterLists = setOf(
                AdBlockFilterListCatalog.ID_ADGUARD_DNS,
                AdBlockFilterListCatalog.ID_OISD_SMALL
            ),
            adBlockerSubscriptions = listOf(enabledSub, disabledSub),
            adBlockerManualRules = listOf("||ads.example.com^"),
            adBlockerWhitelistedDomains = setOf("example.com", "news.example.org")
        )

        val counts = AdBlockSummaryFormatter.computeCounts(
            settings = settings,
            subscribedBlockedDomainCount = 180_000
        )

        assertEquals(2, counts.activePresetListCount)
        assertEquals(1, counts.activeCustomSubscriptionCount)
        assertEquals(3, counts.activeFilterListCount)
        assertEquals(182_500, counts.activeDomainCount)
        assertEquals(1, counts.customRuleCount)
        assertEquals(2, counts.whitelistedSiteCount)

        val enSummary = AdBlockSummaryFormatter.formatSummary(enContext, counts)
        assertEquals("3 filter lists (182,500 domains) · 1 custom rule · 2 whitelisted", enSummary)

        val idSummary = AdBlockSummaryFormatter.formatSummary(idContext, counts)
        assertEquals("3 daftar filter (182.500 domain) · 1 aturan kustom · 2 di-whitelist", idSummary)
    }

    @Test
    fun allListsDisabled_reportsZeroListsAndIgnoresStaleDomainCount() {
        val disabledSub = AdBlockSubscription(
            id = "sub_disabled",
            name = "Disabled Sub",
            url = "https://example.com/list.txt",
            enabled = false,
            ruleCount = 4_000
        )
        val settings = AppSettings(
            enabledFilterLists = emptySet(),
            adBlockerSubscriptions = listOf(disabledSub),
            adBlockerManualRules = listOf("||a.test^", "@@||b.test^"),
            adBlockerWhitelistedDomains = setOf("trusted.test")
        )

        val counts = AdBlockSummaryFormatter.computeCounts(
            settings = settings,
            subscribedBlockedDomainCount = 50_000
        )

        assertEquals(0, counts.activePresetListCount)
        assertEquals(0, counts.activeCustomSubscriptionCount)
        assertEquals(0, counts.activeFilterListCount)
        assertEquals(0, counts.activeDomainCount)

        val enSummary = AdBlockSummaryFormatter.formatSummary(enContext, counts)
        assertEquals("0 filter lists · 2 custom rules · 1 whitelisted", enSummary)

        val idSummary = AdBlockSummaryFormatter.formatSummary(idContext, counts)
        assertEquals("0 daftar filter · 2 aturan kustom · 1 di-whitelist", idSummary)
    }

    @Test
    fun unknownPresetIdsAreIgnoredInActiveCount() {
        val settings = AppSettings(
            enabledFilterLists = setOf(
                AdBlockFilterListCatalog.ID_ADGUARD_DNS,
                "removed_legacy_preset"
            )
        )

        val counts = AdBlockSummaryFormatter.computeCounts(settings, subscribedBlockedDomainCount = 0)
        assertEquals(1, counts.activePresetListCount)
        assertEquals(1, counts.activeFilterListCount)
    }

    @Test
    fun settingsSearchQueries_routeFilterAdGuardOisdAndWhitelistToAdBlockManagementScreen() {
        val expectedQueries = listOf("filter", "AdGuard", "OISD", "whitelist")
        for (query in expectedQueries) {
            val matchedEntries = SETTINGS_SEARCH_INDEX.filter { entry ->
                val title = enContext.getString(entry.titleRes)
                title.contains(query, ignoreCase = true) ||
                    entry.keywords.any { kw -> kw.contains(query, ignoreCase = true) }
            }
            assertTrue(
                "Expected search query '$query' to match an entry targeting ADBLOCK_FILTERS",
                matchedEntries.any { it.destination == SettingsDestination.ADBLOCK_FILTERS }
            )
        }

        val whitelistEntry = SETTINGS_SEARCH_INDEX.first { it.key == SettingsHighlightKeys.ADBLOCK_WHITELIST }
        assertEquals(SettingsDestination.ADBLOCK_FILTERS, whitelistEntry.destination)

        val filtersEntry = SETTINGS_SEARCH_INDEX.first { it.key == SettingsHighlightKeys.ADBLOCK_FILTERS }
        assertEquals(SettingsDestination.ADBLOCK_FILTERS, filtersEntry.destination)
    }
}
