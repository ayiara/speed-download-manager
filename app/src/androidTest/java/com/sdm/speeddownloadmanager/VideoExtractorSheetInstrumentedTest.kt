package com.sdm.speeddownloadmanager

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedFormat
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPlaylistItem
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedVideo
import com.sdm.speeddownloadmanager.engine.extractor.MediaQualityPreset
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstallState
import com.sdm.speeddownloadmanager.ui.extractor.ExtractorPhase
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorSheetContent
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorTestTags
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorUiState
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorViewModel
import com.sdm.speeddownloadmanager.ui.settings.MediaExtractorSettingsTestTags
import com.sdm.speeddownloadmanager.ui.settings.YtDlpManagementCard
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoExtractorSheetInstrumentedTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun installPrompt_toProgress_toSingleVideoQualityDialog_lightAndAmoledModes() {
        val sampleVideo = buildSampleVideo()
        val options = VideoExtractorViewModel.buildQualityOptions(sampleVideo, apiLevel = 34)
        val bestOption = options.first { it.preset == MediaQualityPreset.BEST_QUALITY }

        var darkTheme by mutableStateOf(false)
        var amoledBlack by mutableStateOf(false)
        var uiState by mutableStateOf(
            VideoExtractorUiState(
                isVisible = true,
                sourceUrl = sampleVideo.webpageUrl,
                installState = YtDlpInstallState.NotInstalled,
                phase = ExtractorPhase.InstallRequired
            )
        )
        var selectedPresetCallback: MediaQualityPreset? = null

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = darkTheme, amoledBlack = amoledBlack) {
                VideoExtractorSheetContent(
                    uiState = uiState,
                    onDismiss = {},
                    onInstallClick = {
                        uiState = uiState.copy(
                            installState = YtDlpInstallState.Downloading(
                                progress = 0.5f,
                                downloadedBytes = 1_500_000L,
                                totalBytes = 3_000_000L
                            )
                        )
                    },
                    onCancelLookup = {},
                    onRetryLookup = {},
                    onOpenInSpeedBrowser = {},
                    onFileNameChange = {},
                    onSelectQualityPreset = { preset ->
                        selectedPresetCallback = preset
                        val picked = options.first { it.preset == preset }
                        val single = uiState.phase as ExtractorPhase.SingleVideoReady
                        uiState = uiState.copy(
                            phase = single.copy(
                                selectedPreset = preset,
                                resolvedPlan = picked.plan,
                                editableFileName = picked.plan.filename
                            )
                        )
                    },
                    onDownloadSingleNow = {},
                    onSaveSingleForLater = {},
                    onTogglePlaylistItem = {},
                    onSelectAllPlaylist = {},
                    onDeselectAllPlaylist = {},
                    onLoadMorePlaylist = {},
                    onDownloadSelectedPlaylist = {},
                    onSaveSelectedPlaylistForLater = {}
                )
            }
        }

        // 1. Light Mode: Install yt-dlp prompt is visible
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.INSTALL_BUTTON).assertIsDisplayed()
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.INSTALL_BUTTON).performClick()
        composeTestRule.waitForIdle()

        // 2. Progress bar appears while downloading yt-dlp
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.INSTALL_PROGRESS).assertIsDisplayed()

        // 3. Transition to SingleVideoReady and open Quality Selector dialog in Light Mode
        composeTestRule.runOnIdle {
            uiState = uiState.copy(
                installState = YtDlpInstallState.Ready("2026.03.17", 1_000L),
                phase = ExtractorPhase.SingleVideoReady(
                    video = sampleVideo,
                    availableOptions = options,
                    selectedPreset = bestOption.preset,
                    resolvedPlan = bestOption.plan,
                    editableFileName = bestOption.plan.filename
                )
            )
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag(VideoExtractorTestTags.QUALITY_SELECTOR_ROW).assertIsDisplayed()
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.DOWNLOAD_NOW_BUTTON).assertIsDisplayed()
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.QUALITY_SELECTOR_ROW).performClick()
        composeTestRule.waitForIdle()

        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val bestLabel = targetContext.getString(R.string.extractor_quality_best)
        val compatibleLabel = targetContext.getString(R.string.extractor_quality_compatible)
        val audioOnlyLabel = targetContext.getString(R.string.extractor_quality_audio_only)

        // Verify Best quality, Most compatible, and Audio only options appear inside the quality dialog
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.QUALITY_DIALOG).assertIsDisplayed()
        composeTestRule.onNode(hasText(bestLabel, substring = true) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeTestRule.onNode(hasText(compatibleLabel, substring = true) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeTestRule.onNode(hasText(audioOnlyLabel, substring = true) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        // Select Audio only
        composeTestRule.onNode(hasText(audioOnlyLabel, substring = true) and hasAnyAncestor(isDialog()))
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(MediaQualityPreset.AUDIO_ONLY, selectedPresetCallback)

        // 4. Switch to Dark / AMOLED Mode and re-verify sheet & quality dialog render cleanly
        composeTestRule.runOnIdle {
            darkTheme = true
            amoledBlack = true
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag(VideoExtractorTestTags.SHEET_ROOT).assertIsDisplayed()
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.QUALITY_SELECTOR_ROW).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.QUALITY_DIALOG).assertIsDisplayed()
        composeTestRule.onNode(hasText(compatibleLabel, substring = true) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
    }

    @Test
    fun playlistChecklist_selectAllAndLoadMore_renderAndTriggerCallbacks() {
        var selectAllCount = 0
        var deselectAllCount = 0
        var loadMoreCount = 0

        var uiState by mutableStateOf(
            VideoExtractorUiState(
                isVisible = true,
                sourceUrl = "https://www.youtube.com/playlist?list=PL_TEST",
                installState = YtDlpInstallState.Ready("2026.03.17", 1_000L),
                phase = ExtractorPhase.PlaylistReady(
                    playlistId = "PL_TEST",
                    title = "Android Deep Dive",
                    uploader = "SDM Channel",
                    webpageUrl = "https://www.youtube.com/playlist?list=PL_TEST",
                    totalCount = 10,
                    items = listOf(
                        ExtractedPlaylistItem("v1", "Part 1: Compose", "https://youtu.be/v1", "SDM", 180L, null, 1),
                        ExtractedPlaylistItem("v2", "Part 2: Coroutines", "https://youtu.be/v2", "SDM", 240L, null, 2)
                    ),
                    selectedIds = setOf("v1"),
                    selectedPreset = MediaQualityPreset.BEST_QUALITY,
                    nextStartIndex = 3,
                    hasMore = true
                )
            )
        )

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = true, amoledBlack = true) {
                VideoExtractorSheetContent(
                    uiState = uiState,
                    onDismiss = {},
                    onInstallClick = {},
                    onCancelLookup = {},
                    onRetryLookup = {},
                    onOpenInSpeedBrowser = {},
                    onFileNameChange = {},
                    onSelectQualityPreset = {},
                    onDownloadSingleNow = {},
                    onSaveSingleForLater = {},
                    onTogglePlaylistItem = {},
                    onSelectAllPlaylist = {
                        selectAllCount++
                        val p = uiState.phase as ExtractorPhase.PlaylistReady
                        uiState = uiState.copy(
                            phase = p.copy(selectedIds = p.items.map { it.id }.toSet())
                        )
                    },
                    onDeselectAllPlaylist = {
                        deselectAllCount++
                        val p = uiState.phase as ExtractorPhase.PlaylistReady
                        uiState = uiState.copy(phase = p.copy(selectedIds = emptySet()))
                    },
                    onLoadMorePlaylist = { loadMoreCount++ },
                    onDownloadSelectedPlaylist = {},
                    onSaveSelectedPlaylistForLater = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Android Deep Dive").assertIsDisplayed()
        composeTestRule.onNodeWithText("Part 1: Compose").assertIsDisplayed()
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.PLAYLIST_SELECT_ALL).performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, selectAllCount)

        composeTestRule.onNodeWithTag(VideoExtractorTestTags.PLAYLIST_SELECT_ALL).performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, deselectAllCount)

        composeTestRule.onNodeWithTag(VideoExtractorTestTags.PLAYLIST_LOAD_MORE).assertIsDisplayed()
        composeTestRule.onNodeWithTag(VideoExtractorTestTags.PLAYLIST_LOAD_MORE).performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, loadMoreCount)
    }

    @Test
    fun errorFallback_showsOpenInSpeedBrowserButtonAndInvokesCallback() {
        var openedInBrowser = false

        val errorState = VideoExtractorUiState(
            isVisible = true,
            sourceUrl = "https://oppadrama.io/episode-1",
            installState = YtDlpInstallState.Ready("2026.03.17", 1_000L),
            phase = ExtractorPhase.Error(
                url = "https://oppadrama.io/episode-1",
                message = "Unsupported URL",
                canOpenInBrowser = true
            )
        )

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = true, amoledBlack = true) {
                VideoExtractorSheetContent(
                    uiState = errorState,
                    onDismiss = {},
                    onInstallClick = {},
                    onCancelLookup = {},
                    onRetryLookup = {},
                    onOpenInSpeedBrowser = { openedInBrowser = true },
                    onFileNameChange = {},
                    onSelectQualityPreset = {},
                    onDownloadSingleNow = {},
                    onSaveSingleForLater = {},
                    onTogglePlaylistItem = {},
                    onSelectAllPlaylist = {},
                    onDeselectAllPlaylist = {},
                    onLoadMorePlaylist = {},
                    onDownloadSelectedPlaylist = {},
                    onSaveSelectedPlaylistForLater = {}
                )
            }
        }

        composeTestRule.onNodeWithTag(VideoExtractorTestTags.ERROR_OPEN_BROWSER_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(openedInBrowser)
    }

    @Test
    fun settingsYtDlpManagementCard_rendersPersistedStatusWithoutSpawningPython() {
        var installState by mutableStateOf<YtDlpInstallState>(YtDlpInstallState.NotInstalled)
        var installClicks = 0
        var uninstallClicks = 0

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = true, amoledBlack = true) {
                YtDlpManagementCard(
                    installState = installState,
                    isAbiSupported = true,
                    onInstallOrUpdateClick = { installClicks++ },
                    onUninstallClick = { uninstallClicks++ }
                )
            }
        }

        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val notInstalledLabel = targetContext.getString(R.string.settings_extractor_status_not_installed)

        // Not installed state
        composeTestRule.onNodeWithTag(MediaExtractorSettingsTestTags.MANAGEMENT_CARD).assertIsDisplayed()
        composeTestRule.onNodeWithTag(MediaExtractorSettingsTestTags.STATUS_BADGE)
            .assertIsDisplayed()
            .assertTextContains(notInstalledLabel, substring = true)
        composeTestRule.onNodeWithTag(MediaExtractorSettingsTestTags.INSTALL_OR_UPDATE_BUTTON)
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, installClicks)

        // Installed / Ready state
        composeTestRule.runOnIdle {
            installState = YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag(MediaExtractorSettingsTestTags.STATUS_BADGE)
            .assertIsDisplayed()
            .assertTextContains("2026.03.17", substring = true)
        composeTestRule.onNodeWithTag(MediaExtractorSettingsTestTags.UNINSTALL_BUTTON)
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, uninstallClicks)
    }

    private fun buildSampleVideo(): ExtractedVideo {
        return ExtractedVideo(
            id = "test123",
            title = "Demo Video 1080p60",
            uploader = "Demo Channel",
            durationSec = 195L,
            thumbnailUrl = null,
            webpageUrl = "https://www.youtube.com/watch?v=test123",
            formats = listOf(
                ExtractedFormat(
                    formatId = "137",
                    url = "https://cdn.example/video_1080p60.mp4",
                    ext = "mp4",
                    vcodec = "avc1.64002a",
                    acodec = "none",
                    width = 1920,
                    height = 1080,
                    fps = 60.0,
                    tbrKbps = 4500.0,
                    filesizeBytes = 42_000_000L,
                    protocol = "https"
                ),
                ExtractedFormat(
                    formatId = "136",
                    url = "https://cdn.example/video_720p.mp4",
                    ext = "mp4",
                    vcodec = "avc1.4d401f",
                    acodec = "none",
                    width = 1280,
                    height = 720,
                    fps = 30.0,
                    tbrKbps = 2100.0,
                    filesizeBytes = 18_000_000L,
                    protocol = "https"
                ),
                ExtractedFormat(
                    formatId = "140",
                    url = "https://cdn.example/audio.m4a",
                    ext = "m4a",
                    vcodec = "none",
                    acodec = "mp4a.40.2",
                    width = null,
                    height = null,
                    fps = null,
                    tbrKbps = 128.0,
                    filesizeBytes = 4_000_000L,
                    protocol = "https"
                )
            ),
            httpHeaders = emptyMap()
        )
    }
}
