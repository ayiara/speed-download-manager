package com.sdm.speeddownloadmanager

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.ui.SettingsUiState
import com.sdm.speeddownloadmanager.ui.settings.AboutScreen
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import com.sdm.speeddownloadmanager.util.AppLinks
import com.sdm.speeddownloadmanager.util.LocaleHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutScreenThemeInstrumentedTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun localizedContext(): Context {
        val app = ApplicationProvider.getApplicationContext<SpeedDownloadApp>()
        return LocaleHelper.localizedContext(app)
    }

    private fun assertAboutScreenCoreContent(
        context: Context,
        expectedCoverTag: String,
        unexpectedCoverTag: String
    ) {
        val aboutTitle = context.getString(R.string.settings_about_title)
        val profileLabel = context.getString(R.string.settings_about_action_profile)
        val issuesLabel = context.getString(R.string.settings_about_action_issues)
        val releasesLabel = context.getString(R.string.settings_about_action_releases)

        composeTestRule.onNodeWithText(aboutTitle).assertIsDisplayed()
        composeTestRule.onNodeWithTag("about_creator_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("about_creator_cover").assertIsDisplayed()
        composeTestRule.onNodeWithTag(expectedCoverTag, useUnmergedTree = true).assertIsDisplayed()
        assertTrue(
            "Expected $unexpectedCoverTag not to be composed",
            composeTestRule.onAllNodesWithTag(unexpectedCoverTag, useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        )
        composeTestRule.onNodeWithTag("about_creator_avatar").assertIsDisplayed()
        composeTestRule.onNodeWithText(AppLinks.CREATOR_NAME).assertIsDisplayed()
        composeTestRule.onNodeWithText(profileLabel).assertIsDisplayed()
        composeTestRule.onNodeWithText(issuesLabel).assertIsDisplayed()
        composeTestRule.onNodeWithText(releasesLabel).assertIsDisplayed()
    }

    @Test
    fun aboutScreen_lightTheme_rendersTitleCreatorCardLightCoverAndActionsWithoutCrash() {
        val context = localizedContext()
        val openedUrls = mutableListOf<String>()

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = false, amoledBlack = false) {
                AboutScreen(
                    uiState = SettingsUiState(),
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
                    onOpenExternalUrl = { openedUrls.add(it) },
                    onShowMessage = {}
                )
            }
        }

        assertAboutScreenCoreContent(
            context = context,
            expectedCoverTag = "about_creator_cover_light",
            unexpectedCoverTag = "about_creator_cover_dark"
        )

        composeTestRule.onNodeWithTag("about_action_profile").performClick()
        composeTestRule.onNodeWithTag("about_action_issues").performClick()
        composeTestRule.onNodeWithTag("about_action_releases").performClick()
        assertEquals(
            listOf(
                AppLinks.GITHUB_PROFILE_URL,
                AppLinks.GITHUB_ISSUES_URL,
                AppLinks.GITHUB_RELEASES_URL
            ),
            openedUrls
        )
    }

    @Test
    fun aboutScreen_darkTheme_rendersTitleCreatorCardDarkCoverAndActionsWithoutCrash() {
        val context = localizedContext()
        val openedUrls = mutableListOf<String>()

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = true, amoledBlack = false) {
                AboutScreen(
                    uiState = SettingsUiState(),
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
                    onOpenExternalUrl = { openedUrls.add(it) },
                    onShowMessage = {}
                )
            }
        }

        assertAboutScreenCoreContent(
            context = context,
            expectedCoverTag = "about_creator_cover_dark",
            unexpectedCoverTag = "about_creator_cover_light"
        )

        composeTestRule.onNodeWithTag("about_action_profile").performClick()
        composeTestRule.onNodeWithTag("about_action_issues").performClick()
        composeTestRule.onNodeWithTag("about_action_releases").performClick()
        assertEquals(
            listOf(
                AppLinks.GITHUB_PROFILE_URL,
                AppLinks.GITHUB_ISSUES_URL,
                AppLinks.GITHUB_RELEASES_URL
            ),
            openedUrls
        )
    }

    @Test
    fun aboutScreen_amoledTheme_rendersTitleCreatorCardDarkCoverAndActionsWithoutCrash() {
        val context = localizedContext()

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = true, amoledBlack = true) {
                AboutScreen(
                    uiState = SettingsUiState(),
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

        assertAboutScreenCoreContent(
            context = context,
            expectedCoverTag = "about_creator_cover_dark",
            unexpectedCoverTag = "about_creator_cover_light"
        )
    }

    @Test
    fun aboutScreen_liveThemeSwitching_betweenLightDarkAndAmoled_doesNotCrash() {
        val context = localizedContext()
        var darkTheme by mutableStateOf(false)
        var amoledBlack by mutableStateOf(false)

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = darkTheme, amoledBlack = amoledBlack) {
                AboutScreen(
                    uiState = SettingsUiState(),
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

        // 1. Start in Light Mode
        assertAboutScreenCoreContent(
            context = context,
            expectedCoverTag = "about_creator_cover_light",
            unexpectedCoverTag = "about_creator_cover_dark"
        )

        // 2. Switch live to Dark Mode
        composeTestRule.runOnUiThread {
            darkTheme = true
            amoledBlack = false
        }
        composeTestRule.waitForIdle()
        assertAboutScreenCoreContent(
            context = context,
            expectedCoverTag = "about_creator_cover_dark",
            unexpectedCoverTag = "about_creator_cover_light"
        )

        // 3. Switch live to AMOLED Black Mode
        composeTestRule.runOnUiThread {
            darkTheme = true
            amoledBlack = true
        }
        composeTestRule.waitForIdle()
        assertAboutScreenCoreContent(
            context = context,
            expectedCoverTag = "about_creator_cover_dark",
            unexpectedCoverTag = "about_creator_cover_light"
        )

        // 4. Switch live back to Light Mode
        composeTestRule.runOnUiThread {
            darkTheme = false
            amoledBlack = false
        }
        composeTestRule.waitForIdle()
        assertAboutScreenCoreContent(
            context = context,
            expectedCoverTag = "about_creator_cover_light",
            unexpectedCoverTag = "about_creator_cover_dark"
        )

        // 5. Switch live back to Dark/AMOLED Mode
        composeTestRule.runOnUiThread {
            darkTheme = true
            amoledBlack = true
        }
        composeTestRule.waitForIdle()
        assertAboutScreenCoreContent(
            context = context,
            expectedCoverTag = "about_creator_cover_dark",
            unexpectedCoverTag = "about_creator_cover_light"
        )
    }
}
