package com.sdm.speeddownloadmanager.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en")
class SegmentMapLabelTest {

    private lateinit var enContext: Context
    private lateinit var idContext: Context

    @Before
    fun setUp() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        enContext = base.createConfigurationContext(
            Configuration(base.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        idContext = base.createConfigurationContext(
            Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag("id-ID")) }
        )
    }

    @Test
    fun hlsAndDash_activeDownload_showsActualSegmentCountAndActiveConnectionsNever32Blocks() {
        val hlsLabel = SegmentMapLabelFormatter.formatSummary(
            context = enContext,
            downloadType = DownloadType.HLS,
            status = DownloadStatus.DOWNLOADING,
            completedSegments = 79,
            totalSegments = 122,
            configuredThreads = 8,
            activeThreads = 5,
            supportsRange = true,
            chunkCount = 32 // downsampled visual bar size must NEVER leak into text
        )
        assertEquals("79/122 segments • 5 active", hlsLabel)
        assertFalse(hlsLabel.contains("32 blocks", ignoreCase = true))

        val dashLabel = SegmentMapLabelFormatter.formatSummary(
            context = enContext,
            downloadType = DownloadType.DASH,
            status = DownloadStatus.DOWNLOADING,
            completedSegments = 412,
            totalSegments = 1511,
            configuredThreads = 8,
            activeThreads = 8,
            supportsRange = true,
            chunkCount = 32
        )
        assertEquals("412/1511 segments • 8 active", dashLabel)
        assertFalse(dashLabel.contains("32", ignoreCase = true))
    }

    @Test
    fun hlsAndDash_mergingAndPaused_showsActualTotalSegmentsAndMergingState() {
        val mergingEn = SegmentMapLabelFormatter.formatSummary(
            context = enContext,
            downloadType = DownloadType.HLS,
            status = DownloadStatus.MERGING,
            completedSegments = 1511,
            totalSegments = 1511,
            configuredThreads = 8,
            activeThreads = 0,
            supportsRange = true,
            chunkCount = 32
        )
        assertEquals("1511/1511 segments • Merging", mergingEn)

        val mergingId = SegmentMapLabelFormatter.formatSummary(
            context = idContext,
            downloadType = DownloadType.HLS,
            status = DownloadStatus.MERGING,
            completedSegments = 1511,
            totalSegments = 1511,
            configuredThreads = 8,
            activeThreads = 0,
            supportsRange = true,
            chunkCount = 32
        )
        assertEquals("1511/1511 segmen • Menggabungkan", mergingId)

        val pausedHls = SegmentMapLabelFormatter.formatSummary(
            context = enContext,
            downloadType = DownloadType.HLS,
            status = DownloadStatus.PAUSED,
            completedSegments = 79,
            totalSegments = 122,
            configuredThreads = 8,
            activeThreads = 0,
            supportsRange = true,
            chunkCount = 32
        )
        assertEquals("79/122 segments", pausedHls)
    }

    @Test
    fun directHttp_multiThreadAndSingleStream_showsActualConfiguredPartsNever32Blocks() {
        val multiActive = SegmentMapLabelFormatter.formatSummary(
            context = enContext,
            downloadType = DownloadType.DIRECT,
            status = DownloadStatus.DOWNLOADING,
            completedSegments = 0,
            totalSegments = 0,
            configuredThreads = 8,
            activeThreads = 5,
            supportsRange = true,
            chunkCount = 32 // even after dynamic work-stealing spawns 32 visual blocks
        )
        assertEquals("8 parts • 5 active", multiActive)
        assertFalse(multiActive.contains("32"))

        val multiPausedId = SegmentMapLabelFormatter.formatSummary(
            context = idContext,
            downloadType = DownloadType.DIRECT,
            status = DownloadStatus.PAUSED,
            completedSegments = 0,
            totalSegments = 0,
            configuredThreads = 8,
            activeThreads = 0,
            supportsRange = true,
            chunkCount = 32
        )
        assertEquals("8 bagian", multiPausedId)

        val singleStream = SegmentMapLabelFormatter.formatSummary(
            context = enContext,
            downloadType = DownloadType.DIRECT,
            status = DownloadStatus.DOWNLOADING,
            completedSegments = 0,
            totalSegments = 0,
            configuredThreads = 8,
            activeThreads = 1,
            supportsRange = false,
            chunkCount = 1
        )
        assertEquals("1 part", singleStream)
    }

    @Test
    fun computeVisibleBlockFillWidthPx_appliesMinimumFillForTinyNonZeroProgress() {
        val totalWidth = 100f
        val minFill = 10.5f // e.g. 3.5dp at 3x density

        // Zero progress must stay completely empty
        assertEquals(0f, computeVisibleBlockFillWidthPx(totalWidth, 0f, minFill), 0.001f)
        // Tiny 1%..3% progress gets boosted to subtle minimum visible width
        assertEquals(minFill, computeVisibleBlockFillWidthPx(totalWidth, 0.01f, minFill), 0.001f)
        assertEquals(minFill, computeVisibleBlockFillWidthPx(totalWidth, 0.03f, minFill), 0.001f)
        // Normal progress scales proportionally
        assertEquals(50f, computeVisibleBlockFillWidthPx(totalWidth, 0.50f, minFill), 0.001f)
        // Completed progress fills capsule without overflowing
        assertEquals(totalWidth, computeVisibleBlockFillWidthPx(totalWidth, 1.0f, minFill), 0.001f)
        assertEquals(totalWidth, computeVisibleBlockFillWidthPx(totalWidth, 1.25f, minFill), 0.001f)
        // Very narrow capsule never overflows totalWidth
        assertEquals(6f, computeVisibleBlockFillWidthPx(6f, 0.02f, minFill), 0.001f)
    }
}
