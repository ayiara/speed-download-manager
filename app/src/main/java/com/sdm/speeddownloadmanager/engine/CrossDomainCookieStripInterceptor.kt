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

        if (!shouldStripSensitiveHeaders(originalUrl, currentUrl)) {
            return chain.proceed(currentRequest)
        }

        AppLog.d(
            TAG,
            "Stripping Cookie/Authorization on cross-domain redirect: " +
                "${originalUrl.host} -> ${currentUrl.host}"
        )

        val sanitizedRequest = currentRequest.newBuilder()
            .removeHeader(HEADER_COOKIE)
            .removeHeader(HEADER_AUTHORIZATION)
            .build()

        return chain.proceed(sanitizedRequest)
    }

    companion object {
        private const val TAG = "CookieRedirectGuard"
        private const val HEADER_COOKIE = "Cookie"
        private const val HEADER_AUTHORIZATION = "Authorization"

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
    }
}
