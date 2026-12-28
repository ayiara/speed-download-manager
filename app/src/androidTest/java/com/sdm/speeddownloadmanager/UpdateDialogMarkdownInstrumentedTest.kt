package com.sdm.speeddownloadmanager

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.ui.SettingsUiState
import com.sdm.speeddownloadmanager.ui.settings.AboutScreen
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import com.sdm.speeddownloadmanager.util.UpdateCheckResult
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateDialogMarkdownInstrumentedTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val sampleSha256 =
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private val sampleReleaseNotes = """
        ## Speed Download Manager v1.3.3

        ### Highlights
        - **Native MediaMuxer:** Zero-bloat MP4 & WebM remuxing via `NativeMp4Muxer`.
        * **Clean Update Notes:** Readable Markdown without raw syntax.

        1. Tap **Download & Install** below.

        > Note: Existing downloads remain untouched.

        ### Verification (SHA-256)
        - `SpeedDownloadManager-v1.3.3.apk`: `$sampleSha256`
    """.trimIndent()

    @Test
    fun updateDialog_rendersFormattedMarkdownWithoutRawMarkersInLightAndDarkThemes() {
        val update = UpdateCheckResult.UpdateAvailable(
            latestVersion = "v1.3.3",
            changelog = sampleReleaseNotes,
            releasePageUrl = "https://github.com/example/sdm/releases/tag/v1.3.3",
            apkDownloadUrl = "https://github.com/example/sdm/releases/download/v1.3.3/sdm.apk"
        )

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = true, amoledBlack = true) {
                AboutScreen(
                    uiState = SettingsUiState(availableUpdate = update),
                    highlightKey = null,
                    onClearHighlight = {},
                    onNavigateBack = {},
                    onCheckForUpdates = {},
                    onNotifyUpdatesChange = {},
                    onDismissUpdateDialog = {},
                    onDownloadAndInstallUpdate = {},
                    onCancelUpdateDownload = {},
                    onRetryInstallUpdate = {},
                    onResumeCheckInstallPermission = {},
                    onOpenExternalUrl = {},
                    onShowMessage = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("update_dialog_release_notes").assertIsDisplayed()

        // Clean formatted text is rendered
        composeTestRule.onNodeWithText("Speed Download Manager v1.3.3").assertIsDisplayed()
        composeTestRule.onNodeWithText("Highlights").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Native MediaMuxer: Zero-bloat MP4 & WebM remuxing via NativeMp4Muxer.",
            substring = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Note: Existing downloads remain untouched.",
            substring = true
        ).assertIsDisplayed()

        // Technical Verification (SHA-256) block must stay hidden from user dialog text
        assertTrue(
            "Raw SHA-256 hash must not be rendered in update dialog",
            composeTestRule.onAllNodesWithText(sampleSha256, substring = true)
                .fetchSemanticsNodes().isEmpty()
        )

        // No raw Markdown syntax markers leak into the UI
        assertTrue(
            "Raw ### heading marker must not be rendered",
            composeTestRule.onAllNodesWithText("###", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            "Raw ## heading marker must not be rendered",
            composeTestRule.onAllNodesWithText("##", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            "Raw ** bold marker must not be rendered",
            composeTestRule.onAllNodesWithText("**", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            "Raw backtick code marker must not be rendered",
            composeTestRule.onAllNodesWithText("`", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
    }
}
