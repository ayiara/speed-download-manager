package com.sdm.speeddownloadmanager.ui

import android.app.Application
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Guards the progress-bar contract for `DownloadType.PAIRED_STREAM` cards:
 *
 * - `ACTIVE` (DOWNLOADING/MERGING) must always render a bar: determinate while the total
 *   byte count is known, indeterminate only as the transitional fallback for unknown sizes.
 * - Progress must never collapse back to `null` once a total is known, across the
 *   video -> audio -> muxing phase transitions.
 * - The Segment Map must render real blocks (Completed / Active / Remaining) for paired
 *   streams too, instead of the previous all-empty row of inactive pills.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PairedStreamProgressTest {

    private fun pairedItem(
        status: DownloadStatus,
        totalBytes: Long = -1L,
        downloadedBytes: Long = 0L,
        mergeProgressPercent: Int? = null,
        statusMessage: String? = null,
        activeThreads: Int = 2,
        threadBlocks: List<com.sdm.speeddownloadmanager.engine.ThreadBlockProgress> = emptyList(),
        chunkProgresses: List<Float> = emptyList()
    ) = DownloadItemUiModel(
        id = 1L,
        url = "https://cdn.example/video.mp4",
        fileName = "clip.mp4",
        mimeType = "video/mp4",
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        configuredThreads = 4,
        activeThreads = activeThreads,
        supportsRange = true,
        status = status,
        downloadType = DownloadType.PAIRED_STREAM,
        totalSegments = 0,
        completedSegments = 0,
        speedBytesPerSec = 1_000_000L,
        etaSeconds = 30L,
        errorMessage = null,
        exportedUri = null,
        mergeProgressPercent = mergeProgressPercent,
        statusMessage = statusMessage,
        threadBlocks = threadBlocks,
        chunkProgresses = chunkProgresses
    )

    @Test
    fun downloading_withKnownTotal_hasDeterminateProgress() {
        val item = pairedItem(
            status = DownloadStatus.DOWNLOADING,
            totalBytes = 10_000_000L,
            downloadedBytes = 2_500_000L
        )
        val fraction = item.progressFraction
        assertNotNull("Paired stream with a known total must be determinate", fraction)
        assertEquals(0.25f, fraction!!, 0.0001f)
        assertEquals(25, item.percent)
    }

    @Test
    fun downloading_withUnknownTotal_fallsBackToIndeterminateWithoutCrashing() {
        val item = pairedItem(
            status = DownloadStatus.DOWNLOADING,
            totalBytes = -1L,
            downloadedBytes = 4_000_000L
        )
        assertNull("Unknown size must fall back to indeterminate", item.progressFraction)
        assertEquals(0, item.percent)
    }

    @Test
    fun downloading_progressNeverResetsToNullOnceTotalIsKnown() {
        // Simulate the video -> audio -> mux sequence: total is published by the probe first,
        // then bytes keep accumulating. Every snapshot must stay determinate.
        val snapshots = listOf(
            pairedItem(DownloadStatus.DOWNLOADING, 10_000_000L, 0L),
            pairedItem(DownloadStatus.DOWNLOADING, 10_000_000L, 3_000_000L),
            pairedItem(DownloadStatus.DOWNLOADING, 10_000_000L, 7_500_000L),
            pairedItem(DownloadStatus.DOWNLOADING, 10_000_000L, 10_000_000L)
        )
        for (item in snapshots) {
            assertNotNull(
                "Determinate progress must never reset to null mid-download",
                item.progressFraction
            )
            assertTrue(item.progressFraction!! in 0f..1f)
        }
        assertEquals(0f, snapshots[0].progressFraction!!, 0.0001f)
        assertEquals(1f, snapshots[3].progressFraction!!, 0.0001f)
    }

    @Test
    fun merging_withoutMergePercentYet_stillShowsDeterminateBar() {
        val item = pairedItem(
            status = DownloadStatus.MERGING,
            totalBytes = 10_000_000L,
            downloadedBytes = 10_000_000L,
            mergeProgressPercent = null
        )
        // A paired stream flips to MERGING the instant the last byte lands; the mux percentage
        // can be published a beat later. The card must keep its progress bar in that window.
        val fraction = item.progressFraction
        assertNotNull("MERGING must not collapse to an indeterminate bar", fraction)
        assertEquals(1f, fraction!!, 0.0001f)
        assertEquals(MERGING_PROGRESS_DEFAULT_PERCENT, item.percent)
    }

    @Test
    fun merging_withExplicitPercent_reportsThatPercentDeterminately() {
        val item = pairedItem(
            status = DownloadStatus.MERGING,
            totalBytes = 10_000_000L,
            downloadedBytes = 10_000_000L,
            mergeProgressPercent = 40
        )
        assertEquals(0.4f, item.progressFraction!!, 0.0001f)
        assertEquals(40, item.percent)
    }

    @Test
    fun paused_pairedStream_keepsDeterminateProgressForTheResumeBar() {
        val item = pairedItem(
            status = DownloadStatus.PAUSED,
            totalBytes = 10_000_000L,
            downloadedBytes = 4_000_000L
        )
        assertEquals(0.4f, item.progressFraction!!, 0.0001f)
        assertEquals(40, item.percent)
    }

    // --- Segment Map contract for paired streams ---------------------------------------------

    @Test
    fun downloadingPairedStream_withNoEngineBlocks_derivesBlocksFromByteProgress() {
        // Paired streams publish only bytes (no threadBlocks/chunkProgresses/segments). The
        // Segment Map must still render N blocks whose fills reflect the byte fraction, otherwise
        // the sheet shows an empty row of pills (or no bar at all).
        val item = pairedItem(
            status = DownloadStatus.DOWNLOADING,
            totalBytes = 10_000_000L,
            downloadedBytes = 2_500_000L,
            activeThreads = 2
        )
        val blocks = resolveDisplayThreadBlocks(item)
        assertEquals(4, blocks.size)
        assertEquals(1f, blocks[0].progress, 0.0001f) // 25% of 4 blocks = first block full
        assertTrue(blocks[0].isCompleted)
        assertFalse(blocks[0].isActive)
        assertEquals(0f, blocks[1].progress, 0.0001f)
        assertFalse(blocks[1].isCompleted)
        assertTrue("Unfinished blocks within the active budget must pulse", blocks[1].isActive)
        assertTrue(blocks[2].isActive)
        assertFalse("Only activeThreads=2 blocks may pulse", blocks[3].isActive)
        assertEquals(0f, blocks[3].progress, 0.0001f)
        assertTrue(blocks.any { it.progress > 0f })
    }

    @Test
    fun downloadingPairedStream_halfway_updatesActiveAndCompletedBlocks() {
        val item = pairedItem(
            status = DownloadStatus.DOWNLOADING,
            totalBytes = 10_000_000L,
            downloadedBytes = 5_000_000L,
            activeThreads = 4
        )
        val blocks = resolveDisplayThreadBlocks(item)
        assertEquals(4, blocks.size)
        assertTrue(blocks[0].isCompleted && blocks[1].isCompleted)
        assertFalse(blocks[2].isCompleted)
        assertTrue(blocks[2].isActive)
        assertTrue(blocks[3].isActive)
        assertTrue(blocks.any { it.progress in 0f..0.999f })
    }

    @Test
    fun mergingAndPausedPairedStream_fillSegmentMapToCompleted() {
        val merging = pairedItem(DownloadStatus.MERGING, 10_000_000L, 10_000_000L, null)
        val mergingBlocks = resolveDisplayThreadBlocks(merging)
        assertEquals(4, mergingBlocks.size)
        assertTrue(mergingBlocks.all { it.isCompleted && it.progress == 1f && !it.isActive })

        val paused = pairedItem(DownloadStatus.PAUSED, 10_000_000L, 4_000_000L, activeThreads = 0)
        val pausedBlocks = resolveDisplayThreadBlocks(paused)
        assertEquals(4, pausedBlocks.size)
        assertTrue("Paused blocks must never pulse", pausedBlocks.none { it.isActive })
        assertTrue("Paused paired stream must still show filled blocks", pausedBlocks.any { it.progress > 0f })
    }

    @Test
    fun unknownTotalPairedStream_keepsBlocksVisibleAsActive() {
        val item = pairedItem(
            status = DownloadStatus.DOWNLOADING,
            totalBytes = -1L,
            downloadedBytes = 4_000_000L,
            activeThreads = 2
        )
        val blocks = resolveDisplayThreadBlocks(item)
        assertEquals(4, blocks.size)
        assertTrue("Unknown total must not collapse the map to nothing", blocks.isNotEmpty())
        assertTrue(blocks.all { it.progress == 0f && !it.isCompleted })
        assertEquals("Only activeThreads blocks may pulse", 2, blocks.count { it.isActive })
    }

    @Test
    fun hlsDerivedBlocks_reflectCompletedAndPendingSegments() {
        val hls = DownloadItemUiModel(
            id = 9L,
            url = "https://cdn.example/master.m3u8",
            fileName = "movie.mp4",
            mimeType = "video/mp4",
            totalBytes = 50_000_000L,
            downloadedBytes = 12_500_000L,
            configuredThreads = 4,
            activeThreads = 4,
            supportsRange = true,
            status = DownloadStatus.DOWNLOADING,
            downloadType = DownloadType.HLS,
            totalSegments = 200,
            completedSegments = 100,
            speedBytesPerSec = 2_000_000L,
            etaSeconds = 20L,
            errorMessage = null,
            exportedUri = null
        )
        assertEquals(0.5f, hls.progressFraction!!, 0.0001f)
        val blocks = resolveDisplayThreadBlocks(hls)
        assertEquals(4, blocks.size)
        assertTrue(blocks[0].isCompleted && blocks[1].isCompleted)
        assertTrue(blocks[2].isActive && !blocks[2].isCompleted)
        assertFalse(blocks[3].isCompleted)
    }
}
