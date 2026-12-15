package com.sdm.speeddownloadmanager.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareIntentParserTest {

    @Test
    fun extractFirstUrl_handlesCleanHttpAndHttpsUrlsWithQueriesFragmentsPortsAndEncoding() {
        assertEquals(
            "https://example.com/file.zip",
            ShareIntentParser.extractFirstUrl("https://example.com/file.zip")
        )
        assertEquals(
            "http://cdn.example.org:8080/video.mp4?token=abc123&dl=1#start",
            ShareIntentParser.extractFirstUrl("  http://cdn.example.org:8080/video.mp4?token=abc123&dl=1#start  ")
        )
        assertEquals(
            "https://downloads.example.net:8443/files/My%20Release%20v1.1%20%28Final%29.apk?sig=a%2Fb%3Dc&exp=999#sha256",
            ShareIntentParser.extractFirstUrl(
                "https://downloads.example.net:8443/files/My%20Release%20v1.1%20%28Final%29.apk?sig=a%2Fb%3Dc&exp=999#sha256"
            )
        )
        assertEquals(
            "http://localhost:3000/test.bin",
            ShareIntentParser.extractFirstUrl("http://localhost:3000/test.bin")
        )
    }

    @Test
    fun extractFirstUrl_extractsFromMixedBrowserAndChatTextIncludingMultilinePayloads() {
        assertEquals(
            "https://example.com/archive.zip",
            ShareIntentParser.extractFirstUrl("Check this file: https://example.com/archive.zip!")
        )

        val multilineShare = """
            Speed Download Manager v1.1.0 Release Notes
            Download the latest build from GitHub:
            https://github.com/imecon/SpeedDownloadManager/releases/download/v1.1.0/app-release.apk?source=share
            Shared via Chrome
        """.trimIndent()
        assertEquals(
            "https://github.com/imecon/SpeedDownloadManager/releases/download/v1.1.0/app-release.apk?source=share",
            ShareIntentParser.extractFirstUrl(multilineShare)
        )
    }

    @Test
    fun extractFirstUrl_stripsTrailingPunctuationWithoutCorruptingValidQueriesOrPaths() {
        assertEquals(
            "https://example.com/file.zip",
            ShareIntentParser.extractFirstUrl("Check this file https://example.com/file.zip.")
        )
        assertEquals(
            "https://example.com/archive.7z",
            ShareIntentParser.extractFirstUrl("Download (https://example.com/archive.7z), thanks!")
        )
        assertEquals(
            "https://example.com/doc.pdf",
            ShareIntentParser.extractFirstUrl("See [https://example.com/doc.pdf]; mirror available")
        )
        assertEquals(
            "https://example.com/app.apk",
            ShareIntentParser.extractFirstUrl("Link: <https://example.com/app.apk> and \"https://other.com/b.apk\"")
        )
        assertEquals(
            "https://example.com/quoted.mp4",
            ShareIntentParser.extractFirstUrl("'https://example.com/quoted.mp4'")
        )
        assertEquals(
            "https://example.com/double.mp4",
            ShareIntentParser.extractFirstUrl("\"https://example.com/double.mp4.\"")
        )
        assertEquals(
            "https://example.com/download?file=report.v1.2.pdf&sort=desc&tag=final",
            ShareIntentParser.extractFirstUrl(
                "Here is the link: https://example.com/download?file=report.v1.2.pdf&sort=desc&tag=final),"
            )
        )
        assertEquals(
            "https://example.com/api/v1.0/item.json?ids=[1,2,3]",
            ShareIntentParser.extractFirstUrl("API endpoint [https://example.com/api/v1.0/item.json?ids=[1,2,3]].")
        )
    }

    @Test
    fun extractFirstUrl_preservesBalancedParenthesesInsideUrl() {
        assertEquals(
            "https://en.wikipedia.org/wiki/Speed_(film)",
            ShareIntentParser.extractFirstUrl("Read https://en.wikipedia.org/wiki/Speed_(film).")
        )
        assertEquals(
            "https://en.wikipedia.org/wiki/Speed_(film)",
            ShareIntentParser.extractFirstUrl("(See https://en.wikipedia.org/wiki/Speed_(film))")
        )
    }

    @Test
    fun extractFirstUrl_returnsFirstValidUrlWhenMultipleExist() {
        val text = "Primary: https://first.example.com/a.zip Mirror: https://second.example.com/b.zip"
        assertEquals("https://first.example.com/a.zip", ShareIntentParser.extractFirstUrl(text))

        val withBrokenFirst = "Broken http:// then valid https://valid.example.com/file.bin and https://third.example.com/c.bin"
        assertEquals("https://valid.example.com/file.bin", ShareIntentParser.extractFirstUrl(withBrokenFirst))
    }

    @Test
    fun extractFirstUrl_rejectsUnsupportedSchemesPlainTextEmptyWhitespaceAndNull() {
        assertNull(ShareIntentParser.extractFirstUrl(null))
        assertNull(ShareIntentParser.extractFirstUrl(""))
        assertNull(ShareIntentParser.extractFirstUrl("    \n\t\r  "))
        assertNull(ShareIntentParser.extractFirstUrl("Just some shared notes without a link"))
        assertNull(ShareIntentParser.extractFirstUrl("ftp://files.example.com/archive.zip"))
        assertNull(ShareIntentParser.extractFirstUrl("file:///storage/emulated/0/Download/test.apk"))
        assertNull(ShareIntentParser.extractFirstUrl("javascript:alert(1)"))
        assertNull(ShareIntentParser.extractFirstUrl("mailto:support@example.com"))
        assertNull(ShareIntentParser.extractFirstUrl("http://"))
        assertNull(ShareIntentParser.extractFirstUrl("https://"))
        assertNull(ShareIntentParser.extractFirstUrl("https://invalidhost"))
    }
}
