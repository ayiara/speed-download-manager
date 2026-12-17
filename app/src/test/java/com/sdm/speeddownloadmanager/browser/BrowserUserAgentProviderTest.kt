package com.sdm.speeddownloadmanager.browser

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserUserAgentProviderTest {

    @After
    fun tearDown() {
        BrowserUserAgentProvider.resetForTesting()
    }

    @Test
    fun sanitizeMobileUserAgent_preservesAuthenticWebViewUaUnmodifiedForClientHintsConsistency() {
        val rawWebViewUa =
            "Mozilla/5.0 (Linux; Android 16; Infinix X6853 Build/BP2A; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/158.0.7000.1 Mobile Safari/537.36"

        val resolved = BrowserUserAgentProvider.sanitizeMobileUserAgent(rawWebViewUa)

        assertEquals(rawWebViewUa, resolved)
        assertTrue(resolved.contains("; wv"))
        assertTrue(resolved.contains("Version/4.0"))
        assertTrue(resolved.contains("Android 16"))
        assertTrue(resolved.contains("Infinix X6853"))
        assertTrue(resolved.contains("Chrome/158.0.7000.1"))
    }

    @Test
    fun sanitizeMobileUserAgent_preservesAndroid15WebViewUaAndTrimsOuterWhitespace() {
        val rawWebViewUa =
            "  Mozilla/5.0 (Linux; Android 15; X6853; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/135.0.7049.111 Mobile Safari/537.36  "

        val expected = rawWebViewUa.trim()
        val resolved = BrowserUserAgentProvider.sanitizeMobileUserAgent(rawWebViewUa)

        assertEquals(expected, resolved)
        assertTrue(resolved.contains("; wv"))
        assertTrue(resolved.contains("Version/4.0"))
        assertTrue(resolved.contains("X6853"))
    }

    @Test
    fun sanitizeMobileUserAgent_fallsBackSafelyWhenRawUaIsNullOrBlank() {
        val fromNull = BrowserUserAgentProvider.sanitizeMobileUserAgent(null)
        val fromBlank = BrowserUserAgentProvider.sanitizeMobileUserAgent("   ")

        assertTrue(fromNull.contains("Mozilla/5.0"))
        assertTrue(fromNull.contains("Chrome/"))
        assertFalse(fromNull.contains("Chrome/131"))
        assertEquals(fromNull, fromBlank)
    }

    @Test
    fun buildDesktopUserAgent_inheritsExactChromeVersionFromRawWebViewUa() {
        val rawWebViewUa =
            "Mozilla/5.0 (Linux; Android 16; Infinix X6853 Build/BP2A; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/158.0.7000.1 Mobile Safari/537.36"

        val desktopUa = BrowserUserAgentProvider.buildDesktopUserAgent(rawWebViewUa)

        assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/158.0.7000.1 Safari/537.36",
            desktopUa
        )
        assertTrue(desktopUa.contains("Chrome/158.0.7000.1"))
        assertFalse(desktopUa.contains("Mobile"))
        assertFalse(desktopUa.contains("; wv"))
        assertFalse(desktopUa.contains("Version/4.0"))
    }

    @Test
    fun buildDesktopUserAgent_usesFallbackChromeVersionOnlyWhenChromeTokenMissing() {
        val expectedFallback =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/135.0.0.0 Safari/537.36"

        assertEquals(expectedFallback, BrowserUserAgentProvider.buildDesktopUserAgent(null))
        assertEquals(
            expectedFallback,
            BrowserUserAgentProvider.buildDesktopUserAgent("Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36")
        )
    }

    @Test
    fun getUserAgent_switchesCleanlyBetweenMobileAndDesktopModes() {
        val mobile = BrowserUserAgentProvider.getUserAgent(context = null, isDesktopMode = false)
        val desktop = BrowserUserAgentProvider.getUserAgent(context = null, isDesktopMode = true)

        assertTrue(mobile.contains("Mobile"))
        assertFalse(desktop.contains("Mobile"))
        assertTrue(desktop.contains("X11; Linux x86_64"))
    }
}
