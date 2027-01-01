package com.sdm.speeddownloadmanager.engine.zip

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalZipExtractorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractToDirectory_extractsAllFilesAndPreservesNestedStructure() = runTest {
        val zipBytes = buildZipBytes(
            mapOf(
                "readme.txt" to "Hello SDM".toByteArray(StandardCharsets.UTF_8),
                "docs/notes/guide.md" to "# Guide\nLine 2".toByteArray(StandardCharsets.UTF_8),
                "bin/data.bin" to ByteArray(256) { it.toByte() }
            )
        )
        val destDir = tempFolder.newFolder("full_extract")
        val progressUpdates = mutableListOf<LocalZipExtractProgress>()

        val result = LocalZipExtractor.extractToDirectory(
            inputStream = ByteArrayInputStream(zipBytes),
            destDir = destDir,
            estimatedTotalFiles = 3,
            onProgress = { progressUpdates.add(it) }
        )

        assertTrue("Expected Success, got $result", result is LocalZipExtractionResult.Success)
        val success = result as LocalZipExtractionResult.Success
        assertEquals(3, success.extractedCount)
        assertEquals(0, success.skippedUnsafeCount)
        assertEquals(3, progressUpdates.size)
        assertEquals(3, progressUpdates.last().completedFiles)
        assertEquals(3, progressUpdates.last().totalFiles)

        assertEquals("Hello SDM", File(destDir, "readme.txt").readText())
        assertEquals("# Guide\nLine 2", File(destDir, "docs/notes/guide.md").readText())
        assertEquals(256L, File(destDir, "bin/data.bin").length())
    }

    @Test
    fun extractToDirectory_selectiveExtraction_extractsOnlyChosenEntries() = runTest {
        val zipBytes = buildZipBytes(
            mapOf(
                "a.txt" to "Alpha".toByteArray(),
                "folder/b.txt" to "Beta".toByteArray(),
                "folder/c.txt" to "Gamma".toByteArray()
            )
        )
        val destDir = tempFolder.newFolder("selective_extract")

        val result = LocalZipExtractor.extractToDirectory(
            inputStream = ByteArrayInputStream(zipBytes),
            destDir = destDir,
            selectedEntries = setOf("folder/b.txt")
        )

        assertTrue("Expected Success, got $result", result is LocalZipExtractionResult.Success)
        val success = result as LocalZipExtractionResult.Success
        assertEquals(1, success.extractedCount)
        assertEquals(0, success.skippedUnsafeCount)

        assertFalse(File(destDir, "a.txt").exists())
        assertTrue(File(destDir, "folder/b.txt").exists())
        assertEquals("Beta", File(destDir, "folder/b.txt").readText())
        assertFalse(File(destDir, "folder/c.txt").exists())
    }

    @Test
    fun extractToDirectory_blocksZipSlipAndUnsafePathsWhileExtractingSafeSiblings() = runTest {
        val zipBytes = buildZipBytes(
            mapOf(
                "../evil.txt" to "pwned".toByteArray(),
                "nested/../../escape.txt" to "pwned2".toByteArray(),
                "/abs/path.txt" to "abs".toByteArray(),
                "\\win\\abs.txt" to "winabs".toByteArray(),
                "C:\\drive.txt" to "drive".toByteArray(),
                "safe/ok.txt" to "safe content".toByteArray()
            )
        )
        val parentDir = tempFolder.newFolder("zip_slip_parent")
        val destDir = File(parentDir, "extracted").apply { mkdirs() }

        val result = LocalZipExtractor.extractToDirectory(
            inputStream = ByteArrayInputStream(zipBytes),
            destDir = destDir
        )

        assertTrue("Expected Success, got $result", result is LocalZipExtractionResult.Success)
        val success = result as LocalZipExtractionResult.Success
        assertEquals(1, success.extractedCount)
        assertEquals(5, success.skippedUnsafeCount)

        assertFalse("Zip Slip file must not exist outside destDir", File(parentDir, "evil.txt").exists())
        assertFalse(File(parentDir, "escape.txt").exists())
        assertEquals("safe content", File(destDir, "safe/ok.txt").readText())
    }

    @Test
    fun sanitizeEntryPath_rejectsTraversalAbsoluteNullAndIllegalChars() {
        assertNull(LocalZipExtractor.sanitizeEntryPath("../evil.txt"))
        assertNull(LocalZipExtractor.sanitizeEntryPath("a/../../b.txt"))
        assertNull(LocalZipExtractor.sanitizeEntryPath("/etc/passwd"))
        assertNull(LocalZipExtractor.sanitizeEntryPath("\\Windows\\System32\\cmd.exe"))
        assertNull(LocalZipExtractor.sanitizeEntryPath("C:\\evil.txt"))
        assertNull(LocalZipExtractor.sanitizeEntryPath("bad\u0000name.txt"))
        assertNull(LocalZipExtractor.sanitizeEntryPath("bad:name?.txt"))
        assertNull(LocalZipExtractor.sanitizeEntryPath("   "))

        val safe = LocalZipExtractor.sanitizeEntryPath("docs/sub/report.pdf")
        assertNotNull(safe)
        assertEquals(listOf("docs", "sub", "report.pdf"), safe)
    }

    @Test
    fun extractToDirectory_corruptOrNonZipPayload_returnsCorruptError() = runTest {
        val destDir = tempFolder.newFolder("corrupt_extract")
        val garbage = "NOT_A_ZIP_FILE_CONTENT_12345".toByteArray()

        val result = LocalZipExtractor.extractToDirectory(
            inputStream = ByteArrayInputStream(garbage),
            destDir = destDir
        )

        assertTrue("Expected Error, got $result", result is LocalZipExtractionResult.Error)
        val error = result as LocalZipExtractionResult.Error
        assertEquals(LocalZipErrorReason.CORRUPT_OR_INVALID, error.reason)
    }

    @Test
    fun extractToDirectory_exceedingMaxEntries_returnsZipBombError() = runTest {
        val entries = (1..6).associate { idx -> "file_$idx.txt" to "content $idx".toByteArray() }
        val zipBytes = buildZipBytes(entries)
        val destDir = tempFolder.newFolder("bomb_entries")

        val result = LocalZipExtractor.extractToDirectory(
            inputStream = ByteArrayInputStream(zipBytes),
            destDir = destDir,
            maxEntries = 3
        )

        assertTrue("Expected Error, got $result", result is LocalZipExtractionResult.Error)
        val error = result as LocalZipExtractionResult.Error
        assertEquals(LocalZipErrorReason.ZIP_BOMB_LIMIT_EXCEEDED, error.reason)
    }

    @Test
    fun extractToDirectory_exceedingMaxTotalBytes_returnsZipBombError() = runTest {
        val zipBytes = buildZipBytes(
            mapOf("big.bin" to ByteArray(512) { 0x41 })
        )
        val destDir = tempFolder.newFolder("bomb_bytes")

        val result = LocalZipExtractor.extractToDirectory(
            inputStream = ByteArrayInputStream(zipBytes),
            destDir = destDir,
            maxTotalBytes = 128L
        )

        assertTrue("Expected Error, got $result", result is LocalZipExtractionResult.Error)
        val error = result as LocalZipExtractionResult.Error
        assertEquals(LocalZipErrorReason.ZIP_BOMB_LIMIT_EXCEEDED, error.reason)
        // Partial file must be cleaned up on limit violation
        assertFalse(File(destDir, "big.bin").exists())
    }

    @Test
    fun sanitizeArchiveFolderName_stripsZipExtensionAndUnsafeChars() {
        assertEquals("release-v1.6", LocalZipExtractor.sanitizeArchiveFolderName("release-v1.6.zip"))
        assertEquals("Archive", LocalZipExtractor.sanitizeArchiveFolderName("../../*.zip"))
        assertEquals("Archive", LocalZipExtractor.sanitizeArchiveFolderName("   "))
    }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, data) ->
                val entry = ZipEntry(name)
                zos.putNextEntry(entry)
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
