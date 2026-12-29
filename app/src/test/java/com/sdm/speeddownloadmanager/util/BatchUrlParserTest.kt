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
        assertEquals(5, result.invalidCount)
        assertEquals(1, result.commentCount)
        assertEquals(8, result.skippedCount)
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
        assertEquals(1, lfResult.invalidCount)
        assertEquals(1, lfResult.commentCount)

        assertEquals(lfResult, crlfResult)
    }

    @Test
    fun parse_ignoresHashCommentsEvenWhenContainingUrlsAndBlocksSsrfTargets() {
        val input = """
            # Release mirrors
               # https://commented-out.example.com/ignored.zip
            https://cdn.example.com/ok1.zip
            http://localhost:8080/admin.zip
            http://127.0.0.1/secret.bin
            http://192.168.1.50/nas/movie.mp4
            http://169.254.169.254/latest/meta-data
            http://user:pass@example.com/private.bin
            file:///etc/passwd
            javascript:alert(1)
            https://www.youtube.com/watch?v=dQw4w9WgXcQ
            https://cdn.example.com/ok1.zip
        """.trimIndent()

        val result = BatchUrlParser.parse(input)

        assertEquals(
            listOf(
                "https://cdn.example.com/ok1.zip",
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
            ),
            result.validUrls
        )
        assertEquals(2, result.commentCount)
        assertEquals(1, result.duplicateCount)
        assertEquals(7, result.invalidCount)
        assertEquals(8, result.skippedCount)
        assertEquals(1, result.extractorUrlCount)
    }

    @Test
    fun deriveGroupTitleFromFileName_stripsExtensionAndPathSafely() {
        assertEquals("linux_isos", BatchUrlParser.deriveGroupTitleFromFileName("linux_isos.txt"))
        assertEquals("Summer Mix", BatchUrlParser.deriveGroupTitleFromFileName("/downloads/Summer Mix.TXT"))
        assertEquals("mirror_list", BatchUrlParser.deriveGroupTitleFromFileName("mirror_list.urls"))
        assertEquals(null, BatchUrlParser.deriveGroupTitleFromFileName(".txt"))
        assertEquals(null, BatchUrlParser.deriveGroupTitleFromFileName("   "))
        assertEquals(null, BatchUrlParser.deriveGroupTitleFromFileName(null))
    }

    @Test
    fun planBatchQueue_assignsSharedGroupIdTitleSequentialQueueOrderAndRoutes() {
        val plan = BatchUrlParser.planBatchQueue(
            urls = listOf(
                "https://cdn.example.com/archive.zip",
                "https://www.youtube.com/watch?v=abc123",
                "https://stream.example.com/live/master.m3u8",
                "https://cdn.example.com/manifest.mpd",
                "https://cdn.example.com/archive.zip",
                "http://127.0.0.1/blocked.bin"
            ),
            requestedGroupTitle = "Nightly Pack",
            groupIdProvider = { "fixed-group-uuid" }
        )

        assertEquals("fixed-group-uuid", plan.groupId)
        assertEquals("Nightly Pack", plan.groupTitle)
        assertEquals(4, plan.tasks.size)
        assertEquals(listOf(0, 1, 2, 3), plan.tasks.map { it.queueOrder })
        assertEquals(
            listOf(
                BatchUrlRouteKind.DIRECT,
                BatchUrlRouteKind.EXTRACTOR_PLATFORM,
                BatchUrlRouteKind.HLS,
                BatchUrlRouteKind.DASH
            ),
            plan.tasks.map { it.routeKind }
        )

        // Single-URL batch stays ungrouped (groupId = null, queueOrder = 0)
        val singlePlan = BatchUrlParser.planBatchQueue(
            urls = listOf("https://cdn.example.com/only.zip"),
            requestedGroupTitle = "Should Not Group"
        )
        assertEquals(null, singlePlan.groupId)
        assertEquals(null, singlePlan.groupTitle)
        assertEquals(1, singlePlan.tasks.size)
        assertEquals(0, singlePlan.tasks.first().queueOrder)

        // Default group title fallback when custom name is blank
        val defaultTitlePlan = BatchUrlParser.planBatchQueue(
            urls = listOf(
                "https://cdn.example.com/a.zip",
                "https://cdn.example.com/b.zip"
            ),
            requestedGroupTitle = "   ",
            defaultGroupTitle = "Batch Queue",
            groupIdProvider = { "grp-default" }
        )
        assertEquals("grp-default", defaultTitlePlan.groupId)
        assertEquals("Batch Queue", defaultTitlePlan.groupTitle)
    }

    @Test
    fun parse_handlesStressInputWith150PlusLinesPreservingStrictOrderAndCounts() {
        val uniqueCount = 110
        val duplicateEntries = 25
        val invalidEntries = 10
        val commentEntries = 5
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
            if (i <= commentEntries) {
                rawLines.add("# comment header #$i")
            }
            if (i <= invalidEntries) {
                rawLines.add("malformed-entry-$i")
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
        assertEquals(commentEntries, result.commentCount)
    }
}
