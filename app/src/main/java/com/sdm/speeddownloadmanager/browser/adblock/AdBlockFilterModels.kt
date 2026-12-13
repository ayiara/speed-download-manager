package com.sdm.speeddownloadmanager.browser.adblock

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class AdBlockSubscription(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val ruleCount: Int = 0,
    val lastUpdatedEpochMs: Long = 0L
)

object AdBlockSubscriptionCodec {

    private const val KEY_ID = "id"
    private const val KEY_NAME = "name"
    private const val KEY_URL = "url"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_RULE_COUNT = "ruleCount"
    private const val KEY_LAST_UPDATED_MS = "lastUpdatedEpochMs"

    fun serializeList(subscriptions: List<AdBlockSubscription>): String {
        if (subscriptions.isEmpty()) return ""
        val array = JSONArray()
        for (sub in subscriptions) {
            val cleanUrl = sub.url.trim()
            if (cleanUrl.isEmpty()) continue
            array.put(
                JSONObject().apply {
                    put(KEY_ID, sub.id.trim().ifEmpty { generateStableId(cleanUrl) })
                    put(KEY_NAME, sub.name.trim().ifEmpty { cleanUrl })
                    put(KEY_URL, cleanUrl)
                    put(KEY_ENABLED, sub.enabled)
                    put(KEY_RULE_COUNT, sub.ruleCount.coerceAtLeast(0))
                    put(KEY_LAST_UPDATED_MS, sub.lastUpdatedEpochMs.coerceAtLeast(0L))
                }
            )
        }
        return array.toString()
    }

    fun parseList(rawJson: String?): List<AdBlockSubscription> {
        val trimmed = rawJson?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyList()
        val array = try {
            JSONArray(trimmed)
        } catch (_: JSONException) {
            return emptyList()
        }
        val result = mutableListOf<AdBlockSubscription>()
        val seenIds = HashSet<String>()
        val seenUrls = HashSet<String>()
        for (i in 0 until array.length()) {
            val obj = array.opt(i) as? JSONObject ?: continue
            val url = (obj.opt(KEY_URL) as? String)?.trim().orEmpty()
            if (url.isEmpty() || !isValidSubscriptionUrl(url)) continue
            if (!seenUrls.add(url.lowercase())) continue
            val id = (obj.opt(KEY_ID) as? String)?.trim()?.takeIf { it.isNotEmpty() && isSafeFileId(it) }
                ?: generateStableId(url)
            if (!seenIds.add(id)) continue
            val name = (obj.opt(KEY_NAME) as? String)?.trim()?.ifEmpty { url } ?: url
            val enabled = (obj.opt(KEY_ENABLED) as? Boolean) ?: true
            val ruleCount = (obj.opt(KEY_RULE_COUNT) as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
            val lastUpdated = (obj.opt(KEY_LAST_UPDATED_MS) as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
            result.add(
                AdBlockSubscription(
                    id = id,
                    name = name,
                    url = url,
                    enabled = enabled,
                    ruleCount = ruleCount,
                    lastUpdatedEpochMs = lastUpdated
                )
            )
        }
        return result
    }

    fun isValidSubscriptionUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        return (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)) &&
            trimmed.length > 10 &&
            !trimmed.any { it.isWhitespace() }
    }

    fun generateStableId(url: String): String {
        val hash = url.trim().lowercase().hashCode().toUInt().toString(16)
        return "list_$hash"
    }

    private fun isSafeFileId(id: String): Boolean {
        return id.length in 1..64 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }
    }
}
