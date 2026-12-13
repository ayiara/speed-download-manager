package com.sdm.speeddownloadmanager.util

import android.content.Intent
import com.sdm.speeddownloadmanager.ui.FormatUtils

object IntentUrlExtractor {

    private val HTTP_URL_REGEX = Regex(
        pattern = """https?://[^\s<>"'\u0000-\u001F]+""",
        option = RegexOption.IGNORE_CASE
    )

    fun extractUrl(intent: Intent?): String? {
        if (intent == null) return null

        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                    ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                extractFirstHttpUrl(sharedText)
            }

            Intent.ACTION_VIEW -> {
                extractFirstHttpUrl(intent.dataString)
            }

            else -> {
                extractFirstHttpUrl(intent.dataString)
                    ?: extractFirstHttpUrl(intent.getStringExtra(Intent.EXTRA_TEXT))
            }
        }
    }

    fun extractFirstHttpUrl(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null

        val match = HTTP_URL_REGEX.find(rawText) ?: return null
        val cleaned = trimTrailingPunctuation(match.value.trim())
        return cleaned.takeIf { FormatUtils.isValidHttpUrl(it) }
    }

    private fun trimTrailingPunctuation(url: String): String {
        var result = url
        while (result.isNotEmpty()) {
            val last = result.last()
            val shouldDrop = when (last) {
                '.', ',', ';', ':', '!', '?' -> true
                ')' -> result.count { it == ')' } > result.count { it == '(' }
                ']' -> result.count { it == ']' } > result.count { it == '[' }
                '}' -> result.count { it == '}' } > result.count { it == '{' }
                else -> false
            }
            if (shouldDrop) {
                result = result.dropLast(1)
            } else {
                break
            }
        }
        return result
    }
}
