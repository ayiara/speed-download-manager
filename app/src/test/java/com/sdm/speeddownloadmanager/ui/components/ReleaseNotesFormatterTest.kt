package com.sdm.speeddownloadmanager.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesFormatterTest {

    @Test
    fun parseReleaseNotesBlocks_headingsStripRawHashesAndPreserveLevel() {
        val md = """
            ## What's New in v1.3.0
            ### Native MediaMuxer Pipeline
        """.trimIndent()

        val blocks = parseReleaseNotesBlocks(md)
        assertEquals(2, blocks.size)

        val h2 = blocks[0] as ReleaseNotesBlock.Heading
        assertEquals(2, h2.level)
        assertEquals("What's New in v1.3.0", h2.spans.toPlainText())

        val h3 = blocks[1] as ReleaseNotesBlock.Heading
        assertEquals(3, h3.level)
        assertEquals("Native MediaMuxer Pipeline", h3.spans.toPlainText())
    }

    @Test
    fun parseReleaseNotesBlocks_inlineBoldAndCodePreserveExactContentIncludingSha256() {
        val sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        val md = "Verify **Release APK** (`SpeedDownloadManager-v1.3.0.apk`) SHA-256: `$sha256`"

        val blocks = parseReleaseNotesBlocks(md)
        assertEquals(1, blocks.size)
        val paragraph = blocks[0] as ReleaseNotesBlock.Paragraph

        assertEquals(
            "Verify Release APK (SpeedDownloadManager-v1.3.0.apk) SHA-256: $sha256",
            paragraph.spans.toPlainText()
        )
        assertTrue(paragraph.spans.any { it is ReleaseNotesInlineSpan.Bold && it.text == "Release APK" })
        assertTrue(
            paragraph.spans.any {
                it is ReleaseNotesInlineSpan.Code && it.text == "SpeedDownloadManager-v1.3.0.apk"
            }
        )
        assertTrue(paragraph.spans.any { it is ReleaseNotesInlineSpan.Code && it.text == sha256 })

        val annotated = buildReleaseNotesAnnotatedString(
            spans = paragraph.spans,
            boldColor = Color.White,
            codeColor = Color.White,
            codeBackground = Color.DarkGray
        )
        assertEquals(paragraph.spans.toPlainText(), annotated.text)
        assertFalse("Must not leak raw ** markers", annotated.text.contains("**"))
        assertFalse("Must not leak raw backticks", annotated.text.contains('`'))
        assertTrue(
            "Expected FontWeight.SemiBold span for bold text",
            annotated.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold }
        )
        assertTrue(
            "Expected FontFamily.Monospace span for inline code",
            annotated.spanStyles.any { it.item.fontFamily == FontFamily.Monospace }
        )
    }

    @Test
    fun parseReleaseNotesBlocks_bulletAndNumberedListsStripMarkersCleanly() {
        val md = """
            - First **dash** bullet with `NativeMp4Muxer`
            * Second asterisk bullet
            1. Step one with **bold**
            2. Step two with `code`
        """.trimIndent()

        val blocks = parseReleaseNotesBlocks(md)
        assertEquals(4, blocks.size)

        val b1 = blocks[0] as ReleaseNotesBlock.BulletItem
        assertEquals("First dash bullet with NativeMp4Muxer", b1.spans.toPlainText())
        assertTrue(b1.spans.any { it is ReleaseNotesInlineSpan.Bold && it.text == "dash" })
        assertTrue(b1.spans.any { it is ReleaseNotesInlineSpan.Code && it.text == "NativeMp4Muxer" })

        val b2 = blocks[1] as ReleaseNotesBlock.BulletItem
        assertEquals("Second asterisk bullet", b2.spans.toPlainText())

        val n1 = blocks[2] as ReleaseNotesBlock.NumberedItem
        assertEquals("1", n1.number)
        assertEquals("Step one with bold", n1.spans.toPlainText())

        val n2 = blocks[3] as ReleaseNotesBlock.NumberedItem
        assertEquals("2", n2.number)
        assertEquals("Step two with code", n2.spans.toPlainText())
    }

    @Test
    fun parseReleaseNotesBlocks_blockquotesStripAngleBracketAndGroupConsecutiveLines() {
        val md = """
            > **Note:** Zero FFmpeg binaries bundled.
            > Uses Android native `MediaMuxer`.
        """.trimIndent()

        val blocks = parseReleaseNotesBlocks(md)
        assertEquals(1, blocks.size)
        val quote = blocks[0] as ReleaseNotesBlock.Blockquote
        val plain = quote.spans.toPlainText()
        assertEquals("Note: Zero FFmpeg binaries bundled.\nUses Android native MediaMuxer.", plain)
        assertFalse(plain.contains(">"))
        assertFalse(plain.contains("**"))
        assertFalse(plain.contains("`"))
    }

    @Test
    fun parseReleaseNotesBlocks_fullGitHubReleaseBody_containsNoRawMarkdownSyntax() {
        val sha = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
        val md = """
            ## Speed Download Manager v1.3.0

            ### Highlights
            - **Zero-Bloat Muxing:** Native `MediaMuxer` remuxes H.264/HEVC/AV1 + AAC cleanly.
            - **Clean Release Notes:** Formatted Markdown inside the Update dialog.

            ### Upgrade Steps
            1. Tap **Download & Install**.
            2. Verify checksum `$sha`.

            > Tip: Existing downloads and Room data remain 100% untouched.

            ---
            Thank you for using SDM!
        """.trimIndent()

        val blocks = parseReleaseNotesBlocks(md)
        assertTrue(blocks.any { it is ReleaseNotesBlock.Heading && it.level == 2 })
        assertTrue(blocks.any { it is ReleaseNotesBlock.Heading && it.level == 3 })
        assertEquals(2, blocks.count { it is ReleaseNotesBlock.BulletItem })
        assertEquals(2, blocks.count { it is ReleaseNotesBlock.NumberedItem })
        assertEquals(1, blocks.count { it is ReleaseNotesBlock.Blockquote })
        assertEquals(1, blocks.count { it is ReleaseNotesBlock.Divider })
        assertEquals(1, blocks.count { it is ReleaseNotesBlock.Paragraph })

        val allRenderedText = blocks.mapNotNull { block ->
            when (block) {
                is ReleaseNotesBlock.Heading -> block.spans.toPlainText()
                is ReleaseNotesBlock.BulletItem -> block.spans.toPlainText()
                is ReleaseNotesBlock.NumberedItem -> "${block.number}. ${block.spans.toPlainText()}"
                is ReleaseNotesBlock.Blockquote -> block.spans.toPlainText()
                is ReleaseNotesBlock.Paragraph -> block.spans.toPlainText()
                ReleaseNotesBlock.Divider -> null
            }
        }.joinToString("\n")

        assertTrue("Expected SHA-256 hash preserved verbatim", allRenderedText.contains(sha))
        assertFalse("No raw ## markers allowed", allRenderedText.contains("##"))
        assertFalse("No raw ** markers allowed", allRenderedText.contains("**"))
        assertFalse("No raw backticks allowed", allRenderedText.contains('`'))
        assertFalse("No raw > markers allowed", allRenderedText.lines().any { it.startsWith(">") })
    }

    @Test
    fun parseReleaseNotesInlineSpans_unclosedDelimitersDoNotDropText() {
        val text = "Literal **unclosed bold and `unclosed code"
        val spans = parseReleaseNotesInlineSpans(text)
        assertEquals(text, spans.toPlainText())
    }
}
