package com.sdm.speeddownloadmanager.util

import android.app.Application
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.DownloadPriority
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StorageDuplicateAndQueueIoTest {

    @Test
    fun duplicateDownloadDetector_detectsExactUrlAndFilenameAndBuildsUniqueCopyNames() {
        val existing = listOf(
            DownloadTaskEntity(
                id = 1L,
                url = "https://cdn.example.com/files/movie.mp4",
                fileName = "movie.mp4",
                status = DownloadStatus.COMPLETED
            ),
            DownloadTaskEntity(
                id = 2L,
                url = "https://cdn.example.com/files/cancelled.zip",
                fileName = "cancelled.zip",
                status = DownloadStatus.CANCELLED
            )
        )

        val urlMatch = DuplicateDownloadDetector.findBestDuplicate(
            candidateUrl = "https://cdn.example.com/files/movie.mp4",
            candidateFileName = "renamed.mp4",
            existingTasks = existing
        )
        assertNotNull(urlMatch)
        assertEquals(DuplicateMatchReason.EXACT_URL, urlMatch!!.reason)
        assertEquals(1L, urlMatch.existingTask.id)

        val fileMatch = DuplicateDownloadDetector.findBestDuplicate(
            candidateUrl = "https://mirror.example.com/other/movie.mp4",
            candidateFileName = "MOVIE.MP4",
            existingTasks = existing
        )
        assertNotNull(fileMatch)
        assertEquals(DuplicateMatchReason.SAME_FILENAME, fileMatch!!.reason)

        // Cancelled tasks do not block new downloads
        val ignoredCancelled = DuplicateDownloadDetector.findBestDuplicate(
            candidateUrl = "https://cdn.example.com/files/cancelled.zip",
            candidateFileName = "cancelled.zip",
            existingTasks = existing
        )
        assertNull(ignoredCancelled)

        assertEquals(
            "movie (1).mp4",
            DuplicateDownloadDetector.buildCopyFileName("movie.mp4", listOf("movie.mp4"))
        )
        assertEquals(
            "movie (2).mp4",
            DuplicateDownloadDetector.buildCopyFileName("movie.mp4", listOf("movie.mp4", "movie (1).mp4"))
        )
        assertEquals(
            "movie (3).mp4",
            DuplicateDownloadDetector.buildCopyFileName("movie (1).mp4", listOf("movie.mp4", "movie (1).mp4", "movie (2).mp4"))
        )
    }

    @Test
    fun queueExportImportManager_roundTripsJsonAndImportsPlainText() {
        val tasks = listOf(
            DownloadTaskEntity(
                id = 10L,
                url = "https://cdn.example.com/video.mp4",
                fileName = "video.mp4",
                priority = DownloadPriority.HIGH,
                speedLimitKbps = 2048,
                targetSubdir = "Videos/HD",
                groupTitle = "Watch Later"
            ),
            DownloadTaskEntity(
                id = 11L,
                url = "https://cdn.example.com/doc.pdf",
                fileName = "doc.pdf",
                priority = DownloadPriority.LOW
            )
        )

        val json = QueueExportImportManager.exportToJson(tasks, appVersion = "1.5.0")
        val importedJson = QueueExportImportManager.importFromTextOrJson(json)
        assertEquals(0, importedJson.skippedInvalidCount)
        assertEquals(2, importedJson.entries.size)
        assertEquals(DownloadPriority.HIGH, importedJson.entries[0].priority)
        assertEquals(2048, importedJson.entries[0].speedLimitKbps)
        assertEquals("Videos/HD", importedJson.entries[0].targetSubdir)
        assertEquals("Watch Later", importedJson.entries[0].groupTitle)
        assertEquals(DownloadPriority.LOW, importedJson.entries[1].priority)

        val plainText = """
            # Comment line
            https://example.com/one.zip
            https://example.com/one.zip
            not-a-valid-url
            https://example.com/two.mp4
        """.trimIndent()
        val importedTxt = QueueExportImportManager.importFromTextOrJson(plainText)
        assertEquals(2, importedTxt.entries.size)
        assertEquals(1, importedTxt.skippedInvalidCount)
        assertEquals("https://example.com/one.zip", importedTxt.entries[0].url)
        assertEquals("https://example.com/two.mp4", importedTxt.entries[1].url)
    }

    @Test
    fun downloadStatsCalculator_computesTotalsWifiRatioAndCategories() {
        val settings = AppSettings(
            statsTotalBytesDownloaded = 5_000_000L,
            statsWifiBytesDownloaded = 4_000_000L,
            statsCellularBytesDownloaded = 1_000_000L,
            statsCompletedCount = 3
        )
        val tasks = listOf(
            DownloadTaskEntity(
                id = 1L,
                url = "https://example.com/a.mp4",
                fileName = "a.mp4",
                mimeType = "video/mp4",
                category = "Videos",
                totalBytes = 2_000_000L,
                downloadedBytes = 2_000_000L,
                status = DownloadStatus.COMPLETED
            ),
            DownloadTaskEntity(
                id = 2L,
                url = "https://example.com/b.jpg",
                fileName = "b.jpg",
                mimeType = "image/jpeg",
                category = "Photos",
                totalBytes = 500_000L,
                downloadedBytes = 500_000L,
                status = DownloadStatus.COMPLETED
            )
        )
        val stats = DownloadStatsCalculator.computeAnalytics(settings, tasks)
        assertEquals(5_000_000L, stats.totalBytesDownloaded)
        assertEquals(3, stats.completedCount)
        assertEquals(0.8f, stats.wifiFraction, 0.001f)
        assertEquals(1, stats.categoryDistribution["Videos"])
        assertEquals(1, stats.categoryDistribution["Photos"])
        assertTrue(StorageBreakdown(orphanTempBytes = 100L, browserCacheBytes = 200L).safeCleanableBytes == 300L)
    }
}
