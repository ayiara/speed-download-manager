package com.sdm.speeddownloadmanager.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en")
class DownloadErrorFormatterTest {

    private lateinit var enContext: Context
    private lateinit var idContext: Context

    private val ipOrPortPattern = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b|port\s+\d+""", RegexOption.IGNORE_CASE)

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
    fun connectAndSocketTimeout_formatsFriendlyMessageWithoutLeakingIpOrPorts() {
        val rawOkHttp = "Chunk #4 failed after 3 retries: failed to connect to " +
            "proof.ovh.net/141.95.207.211 (port 443) from /130.9.66.136 (port 53942) after 20000ms"

        val formattedEn = DownloadErrorFormatter.format(enContext, rawOkHttp)
        assertEquals(DownloadErrorCategory.TIMEOUT, formattedEn.category)
        assertTrue(formattedEn.userMessage.contains("timed out", ignoreCase = true))
        assertFalse(ipOrPortPattern.containsMatchIn(formattedEn.userMessage))
        assertFalse(formattedEn.userMessage.contains("Chunk #4"))
        assertEquals(rawOkHttp, formattedEn.technicalDetails)

        val formattedId = DownloadErrorFormatter.format(idContext, "java.net.SocketTimeoutException: timed out")
        assertEquals(DownloadErrorCategory.TIMEOUT, formattedId.category)
        assertTrue(formattedId.userMessage.contains("habis waktu", ignoreCase = true))
        assertFalse(ipOrPortPattern.containsMatchIn(formattedId.userMessage))
    }

    @Test
    fun dnsAndUnreachableNetwork_formatsFriendlyMessage() {
        val samples = listOf(
            "java.net.UnknownHostException: Unable to resolve host \"cdn.example.net\": No address associated with hostname",
            "java.net.NoRouteToHostException: Host unreachable",
            "java.net.SocketException: Network is unreachable"
        )
        for (raw in samples) {
            val formatted = DownloadErrorFormatter.format(enContext, raw)
            assertEquals("Expected DNS_OR_NETWORK for: $raw", DownloadErrorCategory.DNS_OR_NETWORK, formatted.category)
            assertTrue(formatted.userMessage.contains("DNS", ignoreCase = true))
            assertFalse(ipOrPortPattern.containsMatchIn(formatted.userMessage))
        }
    }

    @Test
    fun http401And403AndExpiredLink_mapsToAuthOrExpired() {
        val samples = listOf(
            "Server returned HTTP 403 Forbidden",
            "Playlist HLS tidak dapat diakses (HTTP 401). Tautan mungkin kedaluwarsa.",
            "Download link expired for signed asset"
        )
        for (raw in samples) {
            val formatted = DownloadErrorFormatter.format(enContext, raw)
            assertEquals(DownloadErrorCategory.AUTH_OR_EXPIRED, formatted.category)
            assertTrue(formatted.userMessage.contains("Refresh link", ignoreCase = true))
        }

        val idMsg = DownloadErrorFormatter.formatUserMessage(idContext, "HTTP 403")
        assertTrue(idMsg.contains("Perbarui tautan", ignoreCase = true))
    }

    @Test
    fun http404And410_mapsToNotFound() {
        assertEquals(DownloadErrorCategory.NOT_FOUND, DownloadErrorFormatter.classify("HTTP 404 Not Found"))
        assertEquals(DownloadErrorCategory.NOT_FOUND, DownloadErrorFormatter.classify("Segment #3 failed (HTTP 410)"))

        val msg = DownloadErrorFormatter.formatUserMessage(enContext, "HTTP 404")
        assertTrue(msg.contains("not found", ignoreCase = true))
    }

    @Test
    fun http416_mapsToRangeRejected() {
        val formatted = DownloadErrorFormatter.format(enContext, "Chunk #2 received HTTP 416 Range Not Satisfiable")
        assertEquals(DownloadErrorCategory.RANGE_REJECTED, formatted.category)
        assertTrue(formatted.userMessage.contains("resume range", ignoreCase = true))
    }

    @Test
    fun http429_mapsToRateLimited() {
        val formatted = DownloadErrorFormatter.format(enContext, "HTTP 429 Too Many Requests from /104.16.1.2 (port 443)")
        assertEquals(DownloadErrorCategory.RATE_LIMITED, formatted.category)
        assertTrue(formatted.userMessage.contains("rate-limited", ignoreCase = true))
        assertFalse(ipOrPortPattern.containsMatchIn(formatted.userMessage))
    }

    @Test
    fun http5xx_mapsToServerError() {
        val samples = listOf("HTTP 500 Internal Server Error", "HTTP 502 Bad Gateway", "HTTP 503", "HTTP 504")
        for (raw in samples) {
            val formatted = DownloadErrorFormatter.format(enContext, raw)
            assertEquals("Expected SERVER_ERROR for: $raw", DownloadErrorCategory.SERVER_ERROR, formatted.category)
            assertTrue(formatted.userMessage.contains("Server error", ignoreCase = true))
        }
    }

    @Test
    fun insufficientStorage_mapsToStorageMessage() {
        val samples = listOf(
            "java.io.IOException: write failed: ENOSPC (No space left on device)",
            "Storage is full (no space left). Free up space and retry."
        )
        for (raw in samples) {
            val formatted = DownloadErrorFormatter.format(enContext, raw)
            assertEquals(DownloadErrorCategory.INSUFFICIENT_STORAGE, formatted.category)
            assertTrue(formatted.userMessage.contains("storage", ignoreCase = true))
        }
    }

    @Test
    fun unknownFallback_neverLeaksLocalIpOrPortsAndHandlesNullBlank() {
        val rawWithLocalSocket = "Unexpected stream abort from /192.168.1.42 (port 54321) to 10.0.0.5 (port 8080)"
        val formattedEn = DownloadErrorFormatter.format(enContext, rawWithLocalSocket)
        assertEquals(DownloadErrorCategory.UNKNOWN, formattedEn.category)
        assertFalse("Fallback must never leak IP/port", ipOrPortPattern.containsMatchIn(formattedEn.userMessage))
        assertFalse(formattedEn.userMessage.contains("192.168.1.42"))
        assertFalse(formattedEn.userMessage.contains("54321"))
        assertNotNull(formattedEn.technicalDetails)

        val formattedId = DownloadErrorFormatter.format(idContext, rawWithLocalSocket)
        assertEquals(DownloadErrorCategory.UNKNOWN, formattedId.category)
        assertFalse("Indonesian fallback must never leak IP/port", ipOrPortPattern.containsMatchIn(formattedId.userMessage))

        val blankFormatted = DownloadErrorFormatter.format(enContext, "   ")
        assertEquals(DownloadErrorCategory.UNKNOWN, blankFormatted.category)
        assertTrue(blankFormatted.userMessage.isNotBlank())
        assertNull(blankFormatted.technicalDetails)
    }

    @Test
    fun cdnEdgeDenial_mapsToCdnBlockedAndDoesNotAdviseRefreshingTheLink() {
        // Shape emitted by MultiThreadDownloadEngine.buildHttpRejectionMessage(): the localized
        // 403 message plus the Akamai edge signature captured in edgeDiagnosticSignature().
        val akamaiDenial = "Server rejected link (HTTP 403). Refresh download link. " +
            "[Server=AkamaiGHost; x-cache=TCP_DENIED from a23-38-195-245.deploy.akamaitechnologies.com; " +
            "x-tt-trace-tag=id=16;cdn-cache=hit;type=static; x-akamai-request-id=3bb0d32e]"

        val samples = listOf(
            akamaiDenial,
            "HTTP 403 with x-cache: TCP_DENIED",
            "403 Forbidden (server: AkamaiGHost)",
            "Access Denied. Reference #18.f5c32617.1797579118.3bb0d32e",
            "403 cf-mitigated: challenge",
            "cdn-blocked: HTTP 403"
        )

        for (raw in samples) {
            val formatted = DownloadErrorFormatter.format(enContext, raw)
            assertEquals(
                "Expected CDN_BLOCKED for: $raw",
                DownloadErrorCategory.CDN_BLOCKED,
                formatted.category
            )
            assertTrue(
                "CDN-blocked message must explain the network block",
                formatted.userMessage.contains("CDN", ignoreCase = true)
            )
            assertFalse(
                "CDN-blocked message must not advise a link refresh: ${formatted.userMessage}",
                formatted.userMessage.contains("Refresh link", ignoreCase = true)
            )
            assertFalse(ipOrPortPattern.containsMatchIn(formatted.userMessage))
        }
    }

    @Test
    fun cdnEdgeDenial_keepsIndonesianCopyFreeOfRefreshAdvice() {
        val msg = DownloadErrorFormatter.formatUserMessage(
            idContext,
            "Server rejected link (HTTP 403) [X-Cache=TCP_DENIED from a1.2.3.4.deploy.akamaitechnologies.com]"
        )
        assertTrue("Indonesian copy must mention CDN", msg.contains("CDN", ignoreCase = true))
        assertFalse(
            "Indonesian copy must not advise Perbarui tautan: $msg",
            msg.contains("Perbarui tautan", ignoreCase = true)
        )
    }

    @Test
    fun plainHttp403And404WithCloudflareCfRay_doNotMisclassifyAsCdnBlocked() {
        val cf403 = DownloadErrorFormatter.format(
            enContext,
            "Server rejected link (HTTP 403) [cf-ray=8a1b2c3d4e5f-LAX]"
        )
        assertEquals(DownloadErrorCategory.AUTH_OR_EXPIRED, cf403.category)

        val cf404 = DownloadErrorFormatter.format(
            enContext,
            "Server returned HTTP 404 [cf-ray=8a1b2c3d4e5f-LAX]"
        )
        assertEquals(DownloadErrorCategory.NOT_FOUND, cf404.category)
    }

    @Test
    fun unexpectedHtmlResponse_mapsToHtmlResponseInBothLocales() {
        val en = DownloadErrorFormatter.format(
            enContext,
            "Server returned a web page (text/html) instead of the file. Open the link in Speed Browser or refresh it."
        )
        assertEquals(DownloadErrorCategory.HTML_RESPONSE, en.category)
        assertTrue(en.userMessage.contains("Speed Browser", ignoreCase = true))

        val id = DownloadErrorFormatter.format(
            idContext,
            "Server mengembalikan halaman web (text/html), bukan file yang diminta."
        )
        assertEquals(DownloadErrorCategory.HTML_RESPONSE, id.category)
        assertTrue(id.userMessage.contains("Speed Browser", ignoreCase = true))
    }

    @Test
    fun plainHttp403WithoutCdnSignal_stillMapsToAuthOrExpired() {
        // Regression guard: a normal 403 (e.g. signed URL expiry) must keep the refresh advice.
        val formatted = DownloadErrorFormatter.format(
            enContext,
            "Server rejected link (HTTP 403). Refresh download link."
        )
        assertEquals(DownloadErrorCategory.AUTH_OR_EXPIRED, formatted.category)
        assertTrue(formatted.userMessage.contains("Refresh link", ignoreCase = true))
    }
}
