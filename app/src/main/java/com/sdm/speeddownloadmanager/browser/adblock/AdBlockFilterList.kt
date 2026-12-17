package com.sdm.speeddownloadmanager.browser.adblock

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Curated, lightweight domain-based AdBlock filter list preset downloaded on demand
 * into app-internal storage (never bundled in APK assets).
 */
data class AdBlockFilterList(
    val id: String,
    val name: String,
    val url: String,
    val defaultEnabled: Boolean
)

data class FilterListMetadata(
    val lastUpdatedEpochMs: Long = 0L,
    val ruleCount: Int = 0
)

/**
 * Curated catalog of 2 low-false-positive, domain-only AdBlock filter lists for Speed Browser.
 */
object AdBlockFilterListCatalog {

    const val ID_ADGUARD_DNS = "adguard_dns"
    const val ID_OISD_SMALL = "oisd_small"

    val ADGUARD_DNS = AdBlockFilterList(
        id = ID_ADGUARD_DNS,
        name = "AdGuard DNS Filter",
        url = "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt",
        defaultEnabled = true
    )

    val OISD_SMALL = AdBlockFilterList(
        id = ID_OISD_SMALL,
        name = "OISD Small",
        url = "https://small.oisd.nl/",
        defaultEnabled = false
    )

    val ALL: List<AdBlockFilterList> = listOf(
        ADGUARD_DNS,
        OISD_SMALL
    )

    val VALID_IDS: Set<String> = ALL.mapTo(linkedSetOf()) { it.id }

    val DEFAULT_ENABLED_IDS: Set<String> = ALL
        .filter { it.defaultEnabled }
        .mapTo(linkedSetOf()) { it.id }

    fun findById(id: String): AdBlockFilterList? = ALL.firstOrNull { it.id == id }
}

/**
 * Compact JSON codecs for persisting curated filter list enabled IDs and per-list metadata
 * inside DataStore without ambiguity between "unset (use defaults)" and "all disabled (empty set)".
 */
object FilterListMetaCodec {

    private const val KEY_LAST_UPDATED_MS = "lastUpdatedEpochMs"
    private const val KEY_RULE_COUNT = "ruleCount"

    fun serializeEnabledIds(enabledIds: Set<String>): String {
        val array = JSONArray()
        for (id in AdBlockFilterListCatalog.ALL.map { it.id }) {
            if (id in enabledIds) {
                array.put(id)
            }
        }
        return array.toString()
    }

    fun parseEnabledIds(rawJson: String?): Set<String> {
        if (rawJson == null) return AdBlockFilterListCatalog.DEFAULT_ENABLED_IDS
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptySet()
        val array = try {
            JSONArray(trimmed)
        } catch (_: JSONException) {
            return AdBlockFilterListCatalog.DEFAULT_ENABLED_IDS
        }
        val result = linkedSetOf<String>()
        for (i in 0 until array.length()) {
            val id = (array.opt(i) as? String)?.trim().orEmpty()
            if (id in AdBlockFilterListCatalog.VALID_IDS) {
                result.add(id)
            }
        }
        return result
    }

    fun serializeMetadataMap(metadataById: Map<String, FilterListMetadata>): String {
        if (metadataById.isEmpty()) return ""
        val root = JSONObject()
        for ((id, meta) in metadataById) {
            if (id !in AdBlockFilterListCatalog.VALID_IDS) continue
            root.put(
                id,
                JSONObject().apply {
                    put(KEY_LAST_UPDATED_MS, meta.lastUpdatedEpochMs.coerceAtLeast(0L))
                    put(KEY_RULE_COUNT, meta.ruleCount.coerceAtLeast(0))
                }
            )
        }
        return root.toString()
    }

    fun parseMetadataMap(rawJson: String?): Map<String, FilterListMetadata> {
        val trimmed = rawJson?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyMap()
        val root = try {
            JSONObject(trimmed)
        } catch (_: JSONException) {
            return emptyMap()
        }
        val result = linkedMapOf<String, FilterListMetadata>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            if (id !in AdBlockFilterListCatalog.VALID_IDS) continue
            val obj = root.optJSONObject(id) ?: continue
            val lastUpdated = (obj.opt(KEY_LAST_UPDATED_MS) as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
            val ruleCount = (obj.opt(KEY_RULE_COUNT) as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
            result[id] = FilterListMetadata(
                lastUpdatedEpochMs = lastUpdated,
                ruleCount = ruleCount
            )
        }
        return result
    }
}
