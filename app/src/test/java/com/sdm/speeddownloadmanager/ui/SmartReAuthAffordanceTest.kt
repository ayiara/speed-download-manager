package com.sdm.speeddownloadmanager.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Failed card must offer `Smart Re-Auth` exactly when that action can actually help:
 * an access refusal (403 / CDN edge denial / expired link) on a TikTok CDN host for a task
 * that has a source page to reopen. Everything else keeps only Retry + Refresh link.
 */
class SmartReAuthAffordanceTest {

    private val tiktokPageUrl = "https://www.tiktok.com/@creator/video/7400112233445566778"
    private val tiktokCdnUrl =
        "https://v16-webapp-prime.tiktok.com/video/tos/useast2a/old.mp4?expire=1&sig=expired"

    private val cdnBlockedError =
        "Server rejected link (HTTP 403). Refresh download link. " +
            "[Server=AkamaiGHost; x-cache=TCP_DENIED from a23.deploy.akamaitechnologies.com; " +
            "x-tt-trace-tag=id=16;cdn-cache=hit;type=static; x-akamai-request-id=3bb0d32e]"

    @Test
    fun cdnBlockedOnTikTokHost_withSourcePage_isEligible() {
        assertTrue(
            SmartReAuthAffordance.isEligible(
                sourcePageUrl = tiktokPageUrl,
                mediaUrl = tiktokCdnUrl,
                rawError = cdnBlockedError
            )
        )
    }

    @Test
    fun plain403OnTikTokHost_isEligible() {
        assertTrue(
            SmartReAuthAffordance.isEligible(
                sourcePageUrl = tiktokPageUrl,
                mediaUrl = tiktokCdnUrl,
                rawError = "Server rejected link (HTTP 403). Refresh download link."
            )
        )
    }

    @Test
    fun expiredLinkMessage_isEligible() {
        assertTrue(
            SmartReAuthAffordance.isEligible(
                sourcePageUrl = tiktokPageUrl,
                mediaUrl = tiktokCdnUrl,
                rawError = "Download link expired or access denied. Tap Refresh link."
            )
        )
    }

    @Test
    fun missingSourcePageUrl_isNotEligible() {
        assertFalse(
            SmartReAuthAffordance.isEligible(
                sourcePageUrl = null,
                mediaUrl = tiktokCdnUrl,
                rawError = cdnBlockedError
            )
        )
        assertFalse(
            SmartReAuthAffordance.isEligible(
                sourcePageUrl = "   ",
                mediaUrl = tiktokCdnUrl,
                rawError = cdnBlockedError
            )
        )
    }

    @Test
    fun nonTikTokHost_isNotEligible() {
        assertFalse(
            SmartReAuthAffordance.isEligible(
                sourcePageUrl = "https://example.com/page",
                mediaUrl = "https://cdn.example.com/files/clip.mp4",
                rawError = cdnBlockedError
            )
        )
    }

    @Test
    fun nonAccessRefusalErrors_areNotEligible() {
        val notFixableByReAuth = listOf(
            "java.net.SocketTimeoutException: timeout",
            "File not found on server. Check or refresh the source link. (HTTP 404)",
            "Not enough storage space available on device.",
            "Server rate-limited requests. Wait a moment or lower thread count. (HTTP 429)"
        )
        for (raw in notFixableByReAuth) {
            assertFalse(
                "Must not offer Smart Re-Auth for: $raw",
                SmartReAuthAffordance.isEligible(
                    sourcePageUrl = tiktokPageUrl,
                    mediaUrl = tiktokCdnUrl,
                    rawError = raw
                )
            )
        }
    }

    @Test
    fun blankOrNullError_isNotEligible() {
        assertFalse(SmartReAuthAffordance.isEligible(tiktokPageUrl, tiktokCdnUrl, null))
        assertFalse(SmartReAuthAffordance.isEligible(tiktokPageUrl, tiktokCdnUrl, "  "))
    }
}
