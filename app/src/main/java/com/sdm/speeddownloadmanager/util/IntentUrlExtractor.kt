package com.sdm.speeddownloadmanager.util

import android.content.Intent

object IntentUrlExtractor {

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

    fun extractFirstHttpUrl(rawText: String?): String? =
        ShareIntentParser.extractFirstUrl(rawText)
}
