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
    fun sanitizeMobileUserAgent_stripsWvAndVersionTokenWhilePreservingDeviceAndChromeVersion() {
        val rawWebViewUa =
            "Mozilla/5.0 (Linux; Android 16; Infinix X6853 Build/BP2A; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/158.0.7000.1 Mobile Safari/537.36"

        val sanitized = BrowserUserAgentProvider.sanitizeMobileUserAgent(rawWebViewUa)

        assertEquals(
            "Mozilla/5.0 (Linux; Android 16; Infinix X6853 Build/BP2A) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.7000.1 Mobile Safari/537.36",
            sanitized
        )
        assertFalse(sanitized.contains("; wv"))
        assertFalse(sanitized.contains("Version/4.0"))
        assertTrue(sanitized.contains("Android 16"))
        assertTrue(sanitized.contains("Infinix X6853"))
        assertTrue(sanitized.contains("Chrome/158.0.7000.1"))
    }

    @Test
    fun sanitizeMobileUserAgent_stripsMidParenthesisWvAndMultiSegmentVersion() {
        val rawWebViewUa =
            "Mozilla/5.0 (Linux; Android 16; Infinix X6853; wv; Mobile) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0.1 Chrome/158.0.7000.1 Mobile Safari/537.36"

        val sanitized = BrowserUserAgentProvider.sanitizeMobileUserAgent(rawWebViewUa)

        assertEquals(
            "Mozilla/5.0 (Linux; Android 16; Infinix X6853; Mobile) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.7000.1 Mobile Safari/537.36",
            sanitized
        )
        assertFalse(sanitized.contains("; wv"))
        assertFalse(sanitized.contains("Version/4.0.1"))
    }

    @Test
    fun sanitizeMobileUserAgent_fallsBackSafelyWhenRawUaIsNullOrBlank() {
        val fromNull = BrowserUserAgentProvider.sanitizeMobileUserAgent(null)
        val fromBlank = BrowserUserAgentProvider.sanitizeMobileUserAgent("   ")

        assertTrue(fromNull.contains("Mozilla/5.0"))
        assertTrue(fromNull.contains("Chrome/"))
        assertFalse(fromNull.contains("; wv"))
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
}
