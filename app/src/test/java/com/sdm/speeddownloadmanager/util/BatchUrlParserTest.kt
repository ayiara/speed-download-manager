package com.sdm.speeddownloadmanager.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchUrlParserTest {

    @Test
    fun parse_handlesNullAndBlankInput() {
        val nullResult = BatchUrlParser.parse(null)
        assertTrue(nullResult.validUrls.isEmpty())
        assertEquals(0, nullResult.duplicateCount)
        assertEquals(0, nullResult.invalidCount)

        val blankResult = BatchUrlParser.parse("   \n\n\t  \r\n ")
        assertTrue(blankResult.validUrls.isEmpty())
        assertEquals(0, blankResult.duplicateCount)
        assertEquals(0, blankResult.invalidCount)
    }

    @Test
    fun parse_preservesOrderDeduplicatesAndCountsInvalidAndCommentLines() {
        val input = """
            # Mirror list for release v1.1.0
              https://example.com/third.zip  
            // Plain comment line without URL
            not-a-valid-line
            http://cdn.example.com/first.mp4
            https://example.com/third.zip
            ftp://files.example.com/unsupported.tar
               
            https://example.com/second.apk
            http://cdn.example.com/first.mp4
            https://bad url with spaces.com/a.zip
            http://
            https://example.com/third.zip
        """.trimIndent()

        val result = BatchUrlParser.parse(input)

        assertEquals(
            listOf(
                "https://example.com/third.zip",
                "http://cdn.example.com/first.mp4",
                "https://example.com/second.apk"
            ),
            result.validUrls
        )
        assertEquals(3, result.duplicateCount)
        assertEquals(6, result.invalidCount)
    }

    @Test
    fun parse_trimsWhitespaceAndExtractsUrlsFromAnnotatedLines() {
        val input = """
            1. https://example.com/alpha.pdf.
            2. https://example.com/beta.png
            https://example.com/alpha.pdf
        """.trimIndent()

        val result = BatchUrlParser.parse(input)

        assertEquals(
            listOf(
                "https://example.com/alpha.pdf",
                "https://example.com/beta.png"
            ),
            result.validUrls
        )
        assertEquals(1, result.duplicateCount)
        assertEquals(0, result.invalidCount)
    }

    @Test
    fun parse_handlesLfAndWindowsCrlfLineEndingsIdentically() {
        val lines = listOf(
            "  https://cdn.example.com/file1.zip  ",
            "",
            "# Notes for Windows export",
            "https://cdn.example.com/file2.mp4",
            "https://cdn.example.com/file1.zip",
            "invalid-entry",
            "http://mirror.example.org:8080/file3.apk?v=2"
        )
        val lfResult = BatchUrlParser.parse(lines.joinToString("\n"))
        val crlfResult = BatchUrlParser.parse(lines.joinToString("\r\n"))

        val expectedValid = listOf(
            "https://cdn.example.com/file1.zip",
            "https://cdn.example.com/file2.mp4",
            "http://mirror.example.org:8080/file3.apk?v=2"
        )
        assertEquals(expectedValid, lfResult.validUrls)
        assertEquals(1, lfResult.duplicateCount)
        assertEquals(2, lfResult.invalidCount)

        assertEquals(lfResult, crlfResult)
    }

    @Test
    fun parse_handlesStressInputWith150PlusLinesPreservingStrictOrderAndCounts() {
        val uniqueCount = 110
        val duplicateEntries = 25
        val invalidEntries = 15
        val blankEntries = 12

        val rawLines = mutableListOf<String>()
        val expectedUnique = mutableListOf<String>()

        for (i in 1..uniqueCount) {
            val url = "https://cdn.example.com/batch/item_$i.bin?part=$i"
            expectedUnique.add(url)
            rawLines.add("  $url  ")
            if (i <= blankEntries) {
                rawLines.add("   ")
            }
            if (i <= invalidEntries) {
                rawLines.add("# comment or malformed entry #$i")
            }
        }
        // Append duplicates of the first 25 URLs in reverse order to verify original first-appearance order holds
        for (i in duplicateEntries downTo 1) {
            rawLines.add("https://cdn.example.com/batch/item_$i.bin?part=$i")
        }

        assertTrue("Expected >150 lines in stress payload", rawLines.size > 150)

        val result = BatchUrlParser.parse(rawLines.joinToString("\r\n"))

        assertEquals(expectedUnique, result.validUrls)
        assertEquals(duplicateEntries, result.duplicateCount)
        assertEquals(invalidEntries, result.invalidCount)
    }
}
