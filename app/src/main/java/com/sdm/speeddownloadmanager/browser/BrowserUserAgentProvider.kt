package com.sdm.speeddownloadmanager.browser

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import androidx.annotation.VisibleForTesting
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * Penyedia User-Agent dinamis berbasis WebView sistem perangkat.
 *
 * - Mode Mobile: mempertahankan UA asli perangkat dari [WebSettings.getDefaultUserAgent] secara
 *   utuh (termasuk `; wv` dan `Version/4.0`) agar 100% konsisten dengan `Sec-CH-UA: "Android WebView"`
 *   Client Hints dan fingerprint mesin WebView sistem (mencegah false-positive CAPTCHA Google).
 * - Mode Desktop: mengekstrak token `Chrome/<versi>` identik dari WebView sistem dan menyusun
 *   UA desktop Linux dengan versi Chrome yang sama persis.
 */
object BrowserUserAgentProvider {

    private const val FALLBACK_CHROME_TOKEN = "Chrome/135.0.0.0"
    private val CHROME_TOKEN_REGEX = Regex("Chrome/[\\d.]+")

    private val lock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedRawUserAgent: String? = null

    @Volatile
    private var cachedMobileUserAgent: String? = null

    @Volatile
    private var cachedDesktopUserAgent: String? = null

    /**
     * Menyimpan [Context.getApplicationContext] tanpa memicu inisialisasi WebView di thread pemanggil.
     */
    fun attachContext(context: Context) {
        val applicationContext = context.applicationContext ?: context
        appContext = applicationContext
    }

    /**
     * Menyimpan [Context.getApplicationContext] dan memanaskan cache UA dinamis perangkat
     * (aman dipanggil dari background thread seperti `Dispatchers.IO`).
     */
    fun initialize(context: Context) {
        val applicationContext = context.applicationContext ?: context
        appContext = applicationContext
        ensureLoaded(applicationContext)
    }

    /**
     * Mengembalikan UA Mode Mobile asli dari mesin Android System WebView perangkat
     * agar tetap 100% sinkron dengan header `Sec-CH-UA` Chromium.
     */
    fun getMobileUserAgent(context: Context? = null): String {
        val resolvedContext = resolveContext(context)
        cachedMobileUserAgent?.let { return it }
        if (resolvedContext != null) {
            ensureLoaded(resolvedContext)
            cachedMobileUserAgent?.let { return it }
        }
        return sanitizeMobileUserAgent(null)
    }

    /**
     * Mengembalikan UA Mode Desktop dengan versi Chrome yang identik dengan WebView perangkat.
     */
    fun getDesktopUserAgent(context: Context? = null): String {
        val resolvedContext = resolveContext(context)
        cachedDesktopUserAgent?.let { return it }
        if (resolvedContext != null) {
            ensureLoaded(resolvedContext)
            cachedDesktopUserAgent?.let { return it }
        }
        return buildDesktopUserAgent(null)
    }

    /**
     * Mengembalikan UA sesuai mode tab (Mobile atau Desktop).
     */
    fun getUserAgent(context: Context? = null, isDesktopMode: Boolean): String {
        return if (isDesktopMode) {
            getDesktopUserAgent(context)
        } else {
            getMobileUserAgent(context)
        }
    }

    /**
     * Mempertahankan UA asli WebView secara utuh (tanpa menghapus `; wv` atau `Version/4.0`)
     * agar konsisten dengan `Sec-CH-UA: "Android WebView"` dan menghindari deteksi spoofing.
     */
    fun sanitizeMobileUserAgent(rawWebViewUserAgent: String?): String {
        val trimmed = rawWebViewUserAgent?.trim()
        if (trimmed.isNullOrEmpty()) {
            return buildFallbackMobileUserAgent()
        }
        return trimmed
    }

    /**
     * Prevents WebView from broadcasting the host app package name via the `X-Requested-With`
     * HTTP header when the WebView runtime supports [WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST].
     */
    @SuppressLint("RestrictedApi")
    @Suppress("DEPRECATION", "REMOVAL")
    fun stripRequestedWithHeader(webSettings: WebSettings) {
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webSettings, emptySet())
            }
        }
    }

    /**
     * Mengekstrak token `Chrome/<versi>` dari UA mentah WebView (fallback `Chrome/135.0.0.0`
     * hanya jika tidak ditemukan).
     */
    fun extractChromeToken(rawWebViewUserAgent: String?): String {
        if (rawWebViewUserAgent.isNullOrBlank()) return FALLBACK_CHROME_TOKEN
        return CHROME_TOKEN_REGEX.find(rawWebViewUserAgent)?.value ?: FALLBACK_CHROME_TOKEN
    }

    /**
     * Menyusun UA Mode Desktop dengan versi Chrome yang identik dengan UA mentah WebView.
     */
    fun buildDesktopUserAgent(rawWebViewUserAgent: String?): String {
        val chromeToken = extractChromeToken(rawWebViewUserAgent)
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chromeToken Safari/537.36"
    }

    private fun resolveContext(context: Context?): Context? {
        if (context != null) {
            val applicationContext = context.applicationContext ?: context
            appContext = applicationContext
            return applicationContext
        }
        return appContext
    }

    private fun ensureLoaded(context: Context) {
        if (cachedRawUserAgent != null && cachedMobileUserAgent != null && cachedDesktopUserAgent != null) {
            return
        }
        synchronized(lock) {
            if (cachedRawUserAgent != null && cachedMobileUserAgent != null && cachedDesktopUserAgent != null) {
                return
            }
            val raw = runCatching { WebSettings.getDefaultUserAgent(context) }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (raw != null) {
                cachedRawUserAgent = raw
                cachedMobileUserAgent = sanitizeMobileUserAgent(raw)
                cachedDesktopUserAgent = buildDesktopUserAgent(raw)
            }
        }
    }

    private fun buildFallbackMobileUserAgent(): String {
        val androidRelease = runCatching { Build.VERSION.RELEASE?.trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: "10"
        return "Mozilla/5.0 (Linux; Android $androidRelease; K) AppleWebKit/537.36 (KHTML, like Gecko) $FALLBACK_CHROME_TOKEN Mobile Safari/537.36"
    }

    @VisibleForTesting
    internal fun resetForTesting() {
        synchronized(lock) {
            appContext = null
            cachedRawUserAgent = null
            cachedMobileUserAgent = null
            cachedDesktopUserAgent = null
        }
    }
}
