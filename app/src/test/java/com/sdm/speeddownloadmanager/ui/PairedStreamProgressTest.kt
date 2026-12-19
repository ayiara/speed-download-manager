package com.sdm.speeddownloadmanager.ui

import android.app.Application
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import org.junit.Assert.assertEquals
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
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PairedStreamProgressTest {

    private fun pairedItem(
        status: DownloadStatus,
        totalBytes: Long = -1L,
        downloadedBytes: Long = 0L,
        mergeProgressPercent: Int? = null,
        statusMessage: String? = null
    ) = DownloadItemUiModel(
        id = 1L,
        url = "https://cdn.example/video.mp4",
        fileName = "clip.mp4",
        mimeType = "video/mp4",
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        configuredThreads = 4,
        activeThreads = 2,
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
        statusMessage = statusMessage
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
}
