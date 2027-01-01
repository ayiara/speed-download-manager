package com.sdm.speeddownloadmanager.widget

import android.service.quicksettings.Tile
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.engine.DownloadRuntimeMetrics
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.service.QuickSettingsTileAction
import com.sdm.speeddownloadmanager.service.QuickSettingsTileStateResolver
import com.sdm.speeddownloadmanager.ui.InAppMediaPreviewSupport
import com.sdm.speeddownloadmanager.ui.MediaPreviewKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MediaPreviewWidgetTileTest {

    @Test
    fun inAppMediaPreviewSupport_classifiesAllSupportedPreviewTypesCorrectly() {
        assertEquals(MediaPreviewKind.VIDEO, InAppMediaPreviewSupport.classifyPreviewKind("clip.mp4", "video/mp4"))
        assertEquals(MediaPreviewKind.VIDEO, InAppMediaPreviewSupport.classifyPreviewKind("movie.mkv", "application/octet-stream"))
        assertEquals(MediaPreviewKind.AUDIO, InAppMediaPreviewSupport.classifyPreviewKind("track.opus", "audio/ogg"))
        assertEquals(MediaPreviewKind.AUDIO, InAppMediaPreviewSupport.classifyPreviewKind("podcast.m4a", null))
        assertEquals(MediaPreviewKind.IMAGE, InAppMediaPreviewSupport.classifyPreviewKind("photo.webp", "image/webp"))
        assertEquals(MediaPreviewKind.IMAGE, InAppMediaPreviewSupport.classifyPreviewKind("shot.PNG", null))
        assertEquals(MediaPreviewKind.PDF, InAppMediaPreviewSupport.classifyPreviewKind("manual.pdf", "application/pdf"))
        assertEquals(MediaPreviewKind.PDF, InAppMediaPreviewSupport.classifyPreviewKind("report.PDF", null))
        assertEquals(MediaPreviewKind.TEXT, InAppMediaPreviewSupport.classifyPreviewKind("notes.txt", "text/plain"))
        assertEquals(MediaPreviewKind.TEXT, InAppMediaPreviewSupport.classifyPreviewKind("config.json", "application/json"))
        assertEquals(MediaPreviewKind.TEXT, InAppMediaPreviewSupport.classifyPreviewKind("subs.srt", null))
        assertEquals(MediaPreviewKind.ZIP, InAppMediaPreviewSupport.classifyPreviewKind("archive.zip", "application/zip"))
        assertEquals(MediaPreviewKind.NONE, InAppMediaPreviewSupport.classifyPreviewKind("installer.apk", "application/vnd.android.package-archive"))
        assertEquals(MediaPreviewKind.NONE, InAppMediaPreviewSupport.classifyPreviewKind("firmware.bin", "application/octet-stream"))

        assertEquals(1.25f, InAppMediaPreviewSupport.nextPlaybackSpeed(1.0f), 0.001f)
        assertEquals(0.5f, InAppMediaPreviewSupport.nextPlaybackSpeed(2.0f), 0.001f)
    }

    @Test
    fun inAppMediaPreviewSupport_readsTruncatedTextAndLocalZipEntriesSafely() {
        val longText = "A".repeat(2_048)
        val truncated = InAppMediaPreviewSupport.readTruncatedUtf8Text(
            input = ByteArrayInputStream(longText.toByteArray()),
            maxBytes = 1024
        )
        assertTrue(truncated.isTruncated)
        assertEquals(1024, truncated.text.length)

        val shortText = InAppMediaPreviewSupport.readTruncatedUtf8Text(
            input = ByteArrayInputStream("hello world".toByteArray()),
            maxBytes = 1024
        )
        assertFalse(shortText.isTruncated)
        assertEquals("hello world", shortText.text)

        val zipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("docs/"))
                zos.closeEntry()
                val content = "Speed Download Manager".toByteArray()
                zos.putNextEntry(ZipEntry("docs/readme.txt").apply { size = content.size.toLong() })
                zos.write(content)
                zos.closeEntry()
            }
        }.toByteArray()

        val zipPayload = InAppMediaPreviewSupport.readLocalZipEntries(ByteArrayInputStream(zipBytes))
        assertFalse(zipPayload.isTruncated)
        assertEquals(2, zipPayload.entries.size)
        assertTrue(zipPayload.entries[0].isDirectory)
        assertEquals("docs/readme.txt", zipPayload.entries[1].name)
    }

    @Test
    fun downloadWidgetStateBuilder_andQuickSettingsResolver_handleActiveAndIdleStates() {
        val activeTasks = listOf(
            DownloadTaskEntity(
                id = 1L,
                url = "https://example.com/a.mp4",
                fileName = "a.mp4",
                status = DownloadStatus.DOWNLOADING,
                totalBytes = 1000L,
                downloadedBytes = 400L
            ),
            DownloadTaskEntity(
                id = 2L,
                url = "https://example.com/b.zip",
                fileName = "b.zip",
                status = DownloadStatus.QUEUED,
                totalBytes = 2000L,
                downloadedBytes = 0L
            ),
            DownloadTaskEntity(
                id = 3L,
                url = "https://example.com/c.pdf",
                fileName = "c.pdf",
                status = DownloadStatus.COMPLETED,
                totalBytes = 500L,
                downloadedBytes = 500L
            )
        )
        val metrics = mapOf(
            1L to DownloadRuntimeMetrics(speedBytesPerSec = 2_048_000L)
        )

        val activeSnapshot = DownloadWidgetStateBuilder.buildSnapshot(activeTasks, metrics)
        assertTrue(activeSnapshot.hasActiveDownloads)
        assertEquals(2, activeSnapshot.activeCount)
        assertEquals(1, activeSnapshot.completedCount)
        assertEquals(2_048_000L, activeSnapshot.totalSpeedBytesPerSec)
        assertEquals("a.mp4", activeSnapshot.primaryFileName)
        assertEquals(40, activeSnapshot.primaryProgressPercent)

        val activeTile = QuickSettingsTileStateResolver.resolve(activeSnapshot)
        assertEquals(Tile.STATE_ACTIVE, activeTile.tileState)
        assertEquals(QuickSettingsTileAction.PAUSE_ALL, activeTile.action)

        val pausedSnapshot = DownloadWidgetStateBuilder.buildSnapshot(
            listOf(activeTasks[2].copy(status = DownloadStatus.PAUSED))
        )
        assertFalse(pausedSnapshot.hasActiveDownloads)
        assertTrue(pausedSnapshot.hasPausedOrFailedDownloads)
        assertEquals(1, pausedSnapshot.pausedCount)
        assertNull(pausedSnapshot.primaryFileName)

        val pausedTile = QuickSettingsTileStateResolver.resolve(pausedSnapshot)
        assertEquals(Tile.STATE_INACTIVE, pausedTile.tileState)
        assertEquals(QuickSettingsTileAction.RESUME_ALL, pausedTile.action)

        val failedSnapshot = DownloadWidgetStateBuilder.buildSnapshot(
            listOf(activeTasks[2].copy(status = DownloadStatus.FAILED))
        )
        assertFalse(failedSnapshot.hasActiveDownloads)
        assertTrue(failedSnapshot.hasPausedOrFailedDownloads)

        val failedTile = QuickSettingsTileStateResolver.resolve(failedSnapshot)
        assertEquals(Tile.STATE_INACTIVE, failedTile.tileState)
        assertEquals(QuickSettingsTileAction.RESUME_ALL, failedTile.action)

        val idleSnapshot = DownloadWidgetStateBuilder.buildSnapshot(
            listOf(activeTasks[2]) // COMPLETED only
        )
        assertFalse(idleSnapshot.hasActiveDownloads)
        assertFalse(idleSnapshot.hasPausedOrFailedDownloads)
        assertNull(idleSnapshot.primaryFileName)

        val idleTile = QuickSettingsTileStateResolver.resolve(idleSnapshot)
        assertEquals(Tile.STATE_INACTIVE, idleTile.tileState)
        assertEquals(QuickSettingsTileAction.OPEN_APP, idleTile.action)
    }

    @Test
    fun computeSafeImageSampleSize_downsamplesExtremeDimensionsWithoutOverflow() {
        assertEquals(1, com.sdm.speeddownloadmanager.ui.computeSafeImageSampleSize(1024, 768, 2048))
        val extremeSample = com.sdm.speeddownloadmanager.ui.computeSafeImageSampleSize(65_536, 65_536, 2048)
        assertTrue("Expected power-of-two sample >= 32, got $extremeSample", extremeSample >= 32)
        assertTrue(65_536L / extremeSample <= 2048L)
    }
}
