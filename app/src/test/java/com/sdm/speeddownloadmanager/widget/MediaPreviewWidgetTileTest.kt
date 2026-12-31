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

class MediaPreviewWidgetTileTest {

    @Test
    fun inAppMediaPreviewSupport_classifiesVideoAudioImageAndOtherCorrectly() {
        assertEquals(MediaPreviewKind.VIDEO, InAppMediaPreviewSupport.classifyPreviewKind("clip.mp4", "video/mp4"))
        assertEquals(MediaPreviewKind.VIDEO, InAppMediaPreviewSupport.classifyPreviewKind("movie.mkv", "application/octet-stream"))
        assertEquals(MediaPreviewKind.AUDIO, InAppMediaPreviewSupport.classifyPreviewKind("track.opus", "audio/ogg"))
        assertEquals(MediaPreviewKind.AUDIO, InAppMediaPreviewSupport.classifyPreviewKind("podcast.m4a", null))
        assertEquals(MediaPreviewKind.IMAGE, InAppMediaPreviewSupport.classifyPreviewKind("photo.webp", "image/webp"))
        assertEquals(MediaPreviewKind.IMAGE, InAppMediaPreviewSupport.classifyPreviewKind("shot.PNG", null))
        assertEquals(MediaPreviewKind.NONE, InAppMediaPreviewSupport.classifyPreviewKind("archive.zip", "application/zip"))
        assertEquals(MediaPreviewKind.NONE, InAppMediaPreviewSupport.classifyPreviewKind("installer.apk", "application/vnd.android.package-archive"))

        assertEquals(1.25f, InAppMediaPreviewSupport.nextPlaybackSpeed(1.0f), 0.001f)
        assertEquals(0.5f, InAppMediaPreviewSupport.nextPlaybackSpeed(2.0f), 0.001f)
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

        val idleSnapshot = DownloadWidgetStateBuilder.buildSnapshot(
            listOf(activeTasks[2].copy(status = DownloadStatus.PAUSED))
        )
        assertFalse(idleSnapshot.hasActiveDownloads)
        assertTrue(idleSnapshot.hasPausedOrFailedDownloads)
        assertNull(idleSnapshot.primaryFileName)

        val idleTile = QuickSettingsTileStateResolver.resolve(idleSnapshot)
        assertEquals(Tile.STATE_INACTIVE, idleTile.tileState)
        assertEquals(QuickSettingsTileAction.OPEN_APP, idleTile.action)
    }
}
