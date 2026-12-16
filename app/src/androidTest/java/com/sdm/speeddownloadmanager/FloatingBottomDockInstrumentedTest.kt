package com.sdm.speeddownloadmanager

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FloatingBottomDockInstrumentedTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var targetContext: Context
    private lateinit var localizedContext: Context

    @Before
    fun setUp() {
        targetContext = ApplicationProvider.getApplicationContext()
        localizedContext = LocaleHelper.localizedContext(targetContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                targetContext.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
    }

    private fun navTabMatcher(label: String): SemanticsMatcher =
        hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    @Test
    fun floating3Plus1Dock_displaysAllLabelsSwitchesTabsAndOpensAddDialogFromDetachedButton() {
        val downloadsLabel = localizedContext.getString(R.string.nav_downloads)
        val browserLabel = localizedContext.getString(R.string.nav_browser)
        val settingsLabel = localizedContext.getString(R.string.nav_settings)
        val addDownloadCd = localizedContext.getString(R.string.cd_add_download)
        val addDialogTitle = localizedContext.getString(R.string.dialog_add_title)
        val cancelLabel = localizedContext.getString(R.string.action_cancel)

        ActivityScenario.launch(MainActivity::class.java).use {
            // Wait until the 3+1 floating dock is rendered on Downloads
            composeTestRule.waitUntil(timeoutMillis = 10_000L) {
                composeTestRule.onAllNodes(navTabMatcher(downloadsLabel))
                    .fetchSemanticsNodes().isNotEmpty()
            }

            val downloadsTab = composeTestRule.onNode(navTabMatcher(downloadsLabel))
            val browserTab = composeTestRule.onNode(navTabMatcher(browserLabel))
            val settingsTab = composeTestRule.onNode(navTabMatcher(settingsLabel))

            // 1. All 3 labeled tabs are simultaneously visible with proper Role.Tab + selection state
            downloadsTab.assertIsDisplayed().assertIsSelected()
            browserTab.assertIsDisplayed().assertIsNotSelected()
            settingsTab.assertIsDisplayed().assertIsNotSelected()

            // 2. Verify equal-width tab slots and >= 48dp touch targets
            val downloadsBounds = downloadsTab.getUnclippedBoundsInRoot()
            val browserBounds = browserTab.getUnclippedBoundsInRoot()
            val settingsBounds = settingsTab.getUnclippedBoundsInRoot()

            assertTrue(
                "Downloads tab touch target width (${downloadsBounds.width}) must be >= 48dp",
                downloadsBounds.width.value >= 48f
            )
            assertTrue(
                "Downloads tab touch target height (${downloadsBounds.height}) must be >= 48dp",
                downloadsBounds.height.value >= 48f
            )
            assertTrue(
                "Browser tab touch target width (${browserBounds.width}) must be >= 48dp",
                browserBounds.width.value >= 48f
            )
            assertTrue(
                "Settings tab touch target width (${settingsBounds.width}) must be >= 48dp",
                settingsBounds.width.value >= 48f
            )
            assertTrue(
                "Tabs should have equal width (downloads=${downloadsBounds.width}, browser=${browserBounds.width}, settings=${settingsBounds.width})",
                abs(downloadsBounds.width.value - browserBounds.width.value) <= 2f &&
                    abs(browserBounds.width.value - settingsBounds.width.value) <= 2f
            )

            // 3. Exactly ONE detached '+' button exists on Downloads (no duplicate stacked FAB)
            val addNodesOnDownloads = composeTestRule
                .onAllNodesWithContentDescription(addDownloadCd)
                .fetchSemanticsNodes()
            assertEquals(
                "Expected exactly 1 detached Add download button on Downloads tab",
                1,
                addNodesOnDownloads.size
            )
            val addButton = composeTestRule.onNodeWithContentDescription(addDownloadCd)
            addButton.assertIsDisplayed()
            val addBounds = addButton.getUnclippedBoundsInRoot()
            assertTrue(
                "Detached '+' button size (${addBounds.width}x${addBounds.height}) must be >= 58dp",
                addBounds.width.value >= 57.5f && addBounds.height.value >= 57.5f
            )
            // Horizontally aligned to the right of the 3-tab capsule
            assertTrue(
                "Detached '+' button (${addBounds.left}) must sit to the right of Settings tab (${settingsBounds.right})",
                addBounds.left.value > settingsBounds.right.value
            )

            // 4. Tapping the detached '+' button opens the Add Download dialog
            addButton.performClick()
            composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                composeTestRule.onAllNodesWithText(addDialogTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText(addDialogTitle).assertIsDisplayed()
            composeTestRule.onNodeWithText(cancelLabel).performClick()
            composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                composeTestRule.onAllNodesWithText(addDialogTitle).fetchSemanticsNodes().isEmpty()
            }

            // 5. Switching to Settings hides the detached '+' button while keeping all 3 tabs visible
            settingsTab.performClick()
            composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                composeTestRule.onAllNodesWithContentDescription(addDownloadCd)
                    .fetchSemanticsNodes().isEmpty()
            }
            settingsTab.assertIsDisplayed().assertIsSelected()
            downloadsTab.assertIsDisplayed().assertIsNotSelected()
            browserTab.assertIsDisplayed().assertIsNotSelected()

            // 6. Switching to Browser (New Tab Page) keeps dock visible and '+' hidden
            browserTab.performClick()
            composeTestRule.waitForIdle()
            browserTab.assertIsDisplayed().assertIsSelected()
            downloadsTab.assertIsDisplayed().assertIsNotSelected()
            settingsTab.assertIsDisplayed().assertIsNotSelected()
            assertEquals(
                "Detached '+' button must remain hidden on Browser tab",
                0,
                composeTestRule.onAllNodesWithContentDescription(addDownloadCd)
                    .fetchSemanticsNodes().size
            )

            // 7. Switching back to Downloads restores the detached '+' button
            downloadsTab.performClick()
            composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                composeTestRule.onAllNodesWithContentDescription(addDownloadCd)
                    .fetchSemanticsNodes().size == 1
            }
            downloadsTab.assertIsDisplayed().assertIsSelected()
            composeTestRule.onNodeWithContentDescription(addDownloadCd).assertIsDisplayed()
        }
    }
}
