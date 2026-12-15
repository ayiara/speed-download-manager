package com.sdm.speeddownloadmanager

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.ThreadBlockProgress
import com.sdm.speeddownloadmanager.ui.DETAIL_SHEET_SCROLL_COLUMN_TEST_TAG
import com.sdm.speeddownloadmanager.ui.DownloadDetailSheet
import com.sdm.speeddownloadmanager.ui.DownloadItemUiModel
import com.sdm.speeddownloadmanager.ui.SEGMENT_MAP_BAR_TEST_TAG
import com.sdm.speeddownloadmanager.ui.THREAD_BLOCK_TEST_TAG_PREFIX
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailSheetStabilityAndThreadBlocksInstrumentedTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun activeDownloadDetailSheet_retainsScrollPositionAcrossRapidTelemetryUpdatesAndRenders8ThreadBlocks() {
        val downloadId = 101L
        val threadCount = 8
        val scrollState = ScrollState(initial = 0)
        val peakSpikeBps = 5_530_000L

        var liveItem by mutableStateOf(
            buildSimulatedHlsItem(
                id = downloadId,
                completedSegments = 140,
                downloadedBytes = 92_000_000L,
                speedBps = peakSpikeBps,
                peakSpeedBps = peakSpikeBps,
                etaSeconds = 187L, // 3m 7s
                speedHistory = listOf(1_400_000L, 3_200_000L, peakSpikeBps),
                blockBaseProgress = 0.10f,
                threadCount = threadCount
            )
        )

        composeTestRule.setContent {
            SpeedDownloadManagerTheme {
                val itemProvider = remember(downloadId) { { liveItem } }
                DownloadDetailSheet(
                    downloadId = downloadId,
                    itemProvider = itemProvider,
                    onDismiss = {},
                    onOpenCompletedClick = {},
                    scrollState = scrollState
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            composeTestRule.onAllNodesWithTagCompat(DETAIL_SHEET_SCROLL_COLUMN_TEST_TAG) &&
                scrollState.maxValue > 0
        }
        composeTestRule.waitForIdle()

        // 1. Assert exactly 8 per-thread progress blocks are rendered
        composeTestRule.onNodeWithTag(SEGMENT_MAP_BAR_TEST_TAG).assertIsDisplayed()
        for (i in 0 until threadCount) {
            composeTestRule.onNodeWithTag("$THREAD_BLOCK_TEST_TAG_PREFIX$i").assertIsDisplayed()
        }
        composeTestRule.onNodeWithTag("${THREAD_BLOCK_TEST_TAG_PREFIX}8").assertDoesNotExist()

        // 2. Programmatically scroll the sheet down to a non-zero offset
        val targetScroll = minOf(260, scrollState.maxValue).coerceAtLeast(1)
        assertTrue(
            "Expected scrollable DownloadDetailSheet content (maxValue=${scrollState.maxValue})",
            scrollState.maxValue > 0
        )
        composeTestRule.runOnIdle {
            runBlocking {
                scrollState.scrollTo(targetScroll)
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(
            "Sheet should be scrolled to targetScroll before telemetry ticks",
            targetScroll,
            scrollState.value
        )

        // 3. Emit 15 rapid live telemetry/progress updates (changing speed, ETA digit widths,
        //    segment counts, and all 8 thread block progresses)
        val etaVariations = longArrayOf(
            206L, // 3m 26s
            187L, // 3m 7s
            765L, // 12m 45s
            59L,  // 59s
            125L, // 2m 5s
            4_120L, // 1h 8m
            95L,
            245L,
            182L,
            304L,
            412L,
            78L,
            155L,
            62L,
            45L
        )
        val history = mutableListOf(1_400_000L, 3_200_000L, peakSpikeBps)

        for (tick in 0 until 15) {
            val tickSpeed = 2_100_000L + ((tick % 5) * 420_000L)
            history.add(tickSpeed)
            val rollingWindow = history.takeLast(30)
            val nextCompleted = 140 + (tick + 1) * 65
            val nextDownloaded = 92_000_000L + (tick + 1) * 14_500_000L
            val nextProgress = (0.12f + (tick + 1) * 0.05f).coerceAtMost(0.95f)

            composeTestRule.runOnUiThread {
                liveItem = buildSimulatedHlsItem(
                    id = downloadId,
                    completedSegments = nextCompleted,
                    downloadedBytes = nextDownloaded,
                    speedBps = tickSpeed,
                    peakSpeedBps = peakSpikeBps,
                    etaSeconds = etaVariations[tick],
                    speedHistory = rollingWindow,
                    blockBaseProgress = nextProgress,
                    threadCount = threadCount
                )
            }
            composeTestRule.waitForIdle()

            assertTrue(
                "Scroll position snapped back toward 0 on telemetry tick #$tick " +
                    "(expected near $targetScroll, actual=${scrollState.value})",
                scrollState.value >= (targetScroll - 4).coerceAtLeast(1)
            )
            assertEquals(
                "Scroll position must stay exact across telemetry tick #$tick",
                targetScroll,
                scrollState.value
            )
        }

        // 4. Verify all 8 thread progress blocks remain intact (scroll back to top to check display)
        composeTestRule.runOnIdle {
            runBlocking {
                scrollState.scrollTo(0)
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag(SEGMENT_MAP_BAR_TEST_TAG).assertIsDisplayed()
        for (i in 0 until threadCount) {
            composeTestRule.onNodeWithTag("$THREAD_BLOCK_TEST_TAG_PREFIX$i").assertIsDisplayed()
        }
        composeTestRule.onNodeWithTag("${THREAD_BLOCK_TEST_TAG_PREFIX}8").assertDoesNotExist()
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithTagCompat(tag: String): Boolean {
        return runCatching {
            onNodeWithTag(tag).fetchSemanticsNode()
            true
        }.getOrDefault(false)
    }

    private fun buildSimulatedHlsItem(
        id: Long,
        completedSegments: Int,
        downloadedBytes: Long,
        speedBps: Long,
        peakSpeedBps: Long,
        etaSeconds: Long,
        speedHistory: List<Long>,
        blockBaseProgress: Float,
        threadCount: Int
    ): DownloadItemUiModel {
        val blocks = List(threadCount) { idx ->
            val p = (blockBaseProgress + (idx % 3) * 0.04f).coerceIn(0.02f, 0.98f)
            ThreadBlockProgress(
                index = idx,
                progress = p,
                isActive = true,
                isCompleted = false
            )
        }
        return DownloadItemUiModel(
            id = id,
            url = "https://cdn-media.example.org/streams/2026/ultra-hd/documentary_extended_edition_1080p_60fps/master_playlist_with_long_signed_token_query_parameter_abcdef0123456789abcdef0123456789.m3u8",
            fileName = "Ultra_HD_Nature_Documentary_Extended_Cut_2026_1080p_60fps_MultiTrack.mp4",
            mimeType = "video/mp4",
            totalBytes = -1L,
            downloadedBytes = downloadedBytes,
            configuredThreads = threadCount,
            activeThreads = threadCount,
            supportsRange = true,
            status = DownloadStatus.DOWNLOADING,
            downloadType = DownloadType.HLS,
            totalSegments = 1449,
            completedSegments = completedSegments,
            speedBytesPerSec = speedBps,
            peakSpeedBytesPerSec = peakSpeedBps,
            etaSeconds = etaSeconds,
            errorMessage = null,
            exportedUri = null,
            targetSubdir = "Videos/Documentary_Collection_2026",
            trimStartSec = 15.0,
            trimEndSec = 3615.0,
            chunkProgresses = blocks.map { it.progress },
            threadBlocks = blocks,
            speedHistoryBps = speedHistory
        )
    }
}
