package com.sdm.speeddownloadmanager.ui.settings

import android.content.Context
import androidx.core.os.ConfigurationCompat
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockFilterListCatalog
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import java.text.NumberFormat
import java.util.Locale

/**
 * Aggregated AdBlocker summary counts for the "Manage filter lists & whitelist" entry row.
 */
data class AdBlockSummaryCounts(
    val activePresetListCount: Int,
    val activeCustomSubscriptionCount: Int,
    val activeDomainCount: Int,
    val customRuleCount: Int,
    val whitelistedSiteCount: Int
) {
    val activeFilterListCount: Int
        get() = activePresetListCount + activeCustomSubscriptionCount
}

object AdBlockSummaryFormatter {

    fun computeCounts(
        settings: AppSettings,
        subscribedBlockedDomainCount: Int = 0
    ): AdBlockSummaryCounts {
        val validEnabledPresetIds = settings.enabledFilterLists
            .filter { it in AdBlockFilterListCatalog.VALID_IDS }
        val activePresetCount = validEnabledPresetIds.size

        val enabledCustomSubscriptions = settings.adBlockerSubscriptions
            .filter { it.enabled }
        val activeCustomSubCount = enabledCustomSubscriptions.size

        val presetDomainCount = if (activePresetCount > 0) {
            if (subscribedBlockedDomainCount > 0) {
                subscribedBlockedDomainCount
            } else {
                validEnabledPresetIds.sumOf { id ->
                    settings.filterListMetadata[id]?.ruleCount?.coerceAtLeast(0) ?: 0
                }
            }
        } else {
            0
        }

        val customSubDomainCount = enabledCustomSubscriptions.sumOf { sub ->
            sub.ruleCount.coerceAtLeast(0)
        }

        return AdBlockSummaryCounts(
            activePresetListCount = activePresetCount,
            activeCustomSubscriptionCount = activeCustomSubCount,
            activeDomainCount = presetDomainCount + customSubDomainCount,
            customRuleCount = settings.adBlockerManualRules.size,
            whitelistedSiteCount = settings.adBlockerWhitelistedDomains.size
        )
    }

    fun formatSummary(
        context: Context,
        settings: AppSettings,
        subscribedBlockedDomainCount: Int = 0
    ): String {
        val counts = computeCounts(settings, subscribedBlockedDomainCount)
        return formatSummary(context, counts)
    }

    fun formatSummary(
        context: Context,
        counts: AdBlockSummaryCounts
    ): String {
        val locale = ConfigurationCompat.getLocales(context.resources.configuration)[0]
            ?: Locale.getDefault()
        val numberFormatter = NumberFormat.getIntegerInstance(locale)

        val baseListLabel = if (counts.activeFilterListCount == 1) {
            context.getString(R.string.settings_adblock_summary_list_singular, counts.activeFilterListCount)
        } else {
            context.getString(R.string.settings_adblock_summary_list_plural, counts.activeFilterListCount)
        }

        val listSegment = if (counts.activeFilterListCount > 0 && counts.activeDomainCount > 0) {
            context.getString(
                R.string.settings_adblock_summary_list_with_domains,
                baseListLabel,
                numberFormatter.format(counts.activeDomainCount)
            )
        } else {
            baseListLabel
        }

        val rulesSegment = if (counts.customRuleCount == 1) {
            context.getString(R.string.settings_adblock_summary_rule_singular, counts.customRuleCount)
        } else {
            context.getString(R.string.settings_adblock_summary_rule_plural, counts.customRuleCount)
        }

        val whitelistSegment = context.getString(
            R.string.settings_adblock_summary_whitelisted,
            counts.whitelistedSiteCount
        )

        return context.getString(
            R.string.settings_adblock_manage_desc,
            listSegment,
            rulesSegment,
            whitelistSegment
        )
    }
}
