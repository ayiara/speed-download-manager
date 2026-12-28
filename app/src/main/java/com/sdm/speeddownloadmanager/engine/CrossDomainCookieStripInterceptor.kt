package com.sdm.speeddownloadmanager.engine

import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.util.AppLog
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * NetworkInterceptor that strips manually attached `Cookie` and `Authorization` headers
 * when an HTTP redirect (301/302/303/307/308) crosses to a different registrable domain.
 *
 * Subdomain redirects within the same registrable domain (e.g. `example.com` -> `cdn.example.com`)
 * retain their cookies so authenticated download mirrors continue working seamlessly.
 */
class CrossDomainCookieStripInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val currentRequest = chain.request()
        val hasSensitiveHeader =
            currentRequest.header(HEADER_COOKIE) != null ||
                currentRequest.header(HEADER_AUTHORIZATION) != null
        if (!hasSensitiveHeader) {
            return chain.proceed(currentRequest)
        }

        val originalUrl = chain.call().request().url
        val currentUrl = currentRequest.url

        val stripCookie = shouldStripCookie(originalUrl, currentUrl)
        val stripAuthorization = shouldStripSensitiveHeaders(originalUrl, currentUrl)

        if (!stripCookie && !stripAuthorization) {
            return chain.proceed(currentRequest)
        }

        val sanitizedBuilder = currentRequest.newBuilder()
        val stripped = mutableListOf<String>()
        if (stripCookie && currentRequest.header(HEADER_COOKIE) != null) {
            sanitizedBuilder.removeHeader(HEADER_COOKIE)
            stripped.add(HEADER_COOKIE)
        }
        if (stripAuthorization && currentRequest.header(HEADER_AUTHORIZATION) != null) {
            sanitizedBuilder.removeHeader(HEADER_AUTHORIZATION)
            stripped.add(HEADER_AUTHORIZATION)
        }
        if (stripped.isEmpty()) {
            return chain.proceed(currentRequest)
        }

        AppLog.d(
            TAG,
            "Stripping ${stripped.joinToString("/")} on cross-domain redirect: " +
                "${originalUrl.host} -> ${currentUrl.host}"
        )

        return chain.proceed(sanitizedBuilder.build())
    }

    companion object {
        private const val TAG = "CookieRedirectGuard"
        private const val HEADER_COOKIE = "Cookie"
        private const val HEADER_AUTHORIZATION = "Authorization"

        private val TIKTOK_CDN_FAMILY = setOf(
            "tiktok.com",
            "tiktok.us",
            "tiktokv.com",
            "tiktokcdn.com",
            "tiktokcdn-us.com",
            "tiktokcdn-eu.com",
            "tiktokcdn-in.com",
            "tiktokv.us",
            "tiktokv.eu",
            "ttwstatic.com",
            "byteoversea.com",
            "byteoversea.net",
            "ibytedtos.com",
            "muscdn.com",
            "isnssdk.com",
            "snssdk.com",
            "pstatp.com",
            "ipstatp.com"
        )

        internal fun shouldStripSensitiveHeaders(
            originalUrl: HttpUrl,
            currentUrl: HttpUrl
        ): Boolean {
            if (originalUrl.host.equals(currentUrl.host, ignoreCase = true)) {
                return false
            }
            val originalDomain = AdBlocker.extractRegistrableDomain(originalUrl.toString())
            val currentDomain = AdBlocker.extractRegistrableDomain(currentUrl.toString())
            if (originalDomain == null || currentDomain == null) {
                return true
            }
            return !originalDomain.equals(currentDomain, ignoreCase = true)
        }

        internal fun shouldStripCookie(
            originalUrl: HttpUrl,
            currentUrl: HttpUrl
        ): Boolean {
            if (!shouldStripSensitiveHeaders(originalUrl, currentUrl)) {
                return false
            }
            val originalDomain = AdBlocker.extractRegistrableDomain(originalUrl.toString())
                ?.lowercase()
                ?: return true
            val currentDomain = AdBlocker.extractRegistrableDomain(currentUrl.toString())
                ?.lowercase()
                ?: return true
            if (originalDomain in TIKTOK_CDN_FAMILY && currentDomain in TIKTOK_CDN_FAMILY) {
                return false
            }
            return true
        }
    }
}
