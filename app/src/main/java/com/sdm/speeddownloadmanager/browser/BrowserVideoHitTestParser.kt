package com.sdm.speeddownloadmanager.browser

import org.json.JSONArray
import java.net.URI
import java.util.Locale

/**
 * Pure helper for Speed Browser's long-press `<video>` fallback hit-test.
 *
 * Chromium's `WebView.HitTestResult` reports `UNKNOWN_TYPE` on HTML5 `<video>` elements, so
 * we query `document.elementFromPoint(x, y)?.closest('video')` via `evaluateJavascript` at the
 * last touch point (converted to CSS pixels) and validate the returned URL strictly here.
 */
object BrowserVideoHitTestParser {

    /**
     * Converts raw view pixel coordinates into CSS viewport pixels using display [density].
     */
    fun toCssPixels(rawPx: Float, density: Float): Float {
        if (!rawPx.isFinite()) return 0f
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        return (rawPx / safeDensity).coerceAtLeast(0f)
    }

    /**
     * Builds a short, exception-safe JavaScript snippet that inspects the `<video>` element at
     * CSS viewport coordinates `(cssX, cssY)` and returns its active media source URL or `null`.
     */
    fun buildHitTestScript(cssX: Float, cssY: Float): String {
        val safeX = if (cssX.isFinite() && cssX >= 0f) cssX else 0f
        val safeY = if (cssY.isFinite() && cssY >= 0f) cssY else 0f
        val formattedX = String.format(Locale.US, "%.2f", safeX)
        val formattedY = String.format(Locale.US, "%.2f", safeY)
        return "(function(){try{" +
            "var el=document.elementFromPoint($formattedX,$formattedY);" +
            "if(!el)return null;" +
            "var v=el.closest?el.closest('video'):null;" +
            "if(!v&&el.tagName&&el.tagName.toLowerCase()==='video')v=el;" +
            "if(!v)return null;" +
            "var src=v.currentSrc||v.src||(v.querySelector('source')&&v.querySelector('source').src)||'';" +
            "return src||null;" +
            "}catch(e){return null;}})();"
    }

    /**
     * Parses and validates the raw string delivered to `WebView.evaluateJavascript` callback.
     *
     * Accepts ONLY valid public `http://` or `https://` URLs with a non-blank host; rejects
     * `blob:`, `data:`, `javascript:`, `file:`, empty, `"null"`, `"undefined"`, or malformed strings.
     */
    fun parseJsVideoUrl(rawJsResult: String?): String? {
        if (rawJsResult.isNullOrBlank()) return null
        val trimmed = rawJsResult.trim()
        if (trimmed.equals("null", ignoreCase = true) ||
            trimmed.equals("undefined", ignoreCase = true)
        ) {
            return null
        }

        val unquoted = if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            runCatching { JSONArray("[$trimmed]").optString(0, "") }.getOrNull()
        } else {
            trimmed
        }?.trim() ?: return null

        if (unquoted.isEmpty()) return null
        if (unquoted.any { it.isWhitespace() || it.isISOControl() }) return null

        val lower = unquoted.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return null
        }

        val parsed = runCatching { URI(unquoted) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        val host = parsed.host?.trim()
        if (host.isNullOrEmpty()) return null

        return unquoted
    }
}
