package com.sdm.speeddownloadmanager

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.browser.BROWSER_TAB_SWITCHER_GRID_TEST_TAG
import com.sdm.speeddownloadmanager.browser.BROWSER_TAB_SWITCHER_NEW_TAB_BUTTON_TEST_TAG
import com.sdm.speeddownloadmanager.browser.BROWSER_TAB_SWITCHER_OVERLAY_TEST_TAG
import com.sdm.speeddownloadmanager.browser.BROWSER_TAB_SWITCHER_SEARCH_BAR_TEST_TAG
import com.sdm.speeddownloadmanager.browser.BROWSER_TAB_SWITCHER_SEARCH_BUTTON_TEST_TAG
import com.sdm.speeddownloadmanager.browser.BROWSER_TAB_SWITCHER_SEGMENT_NORMAL_TEST_TAG
import com.sdm.speeddownloadmanager.browser.BROWSER_TAB_SWITCHER_SEGMENT_PRIVATE_TEST_TAG
import com.sdm.speeddownloadmanager.browser.BrowserViewModel
import com.sdm.speeddownloadmanager.browser.InAppBrowserScreen
import com.sdm.speeddownloadmanager.browser.browserTabCardTestTag
import com.sdm.speeddownloadmanager.browser.browserTabCloseTestTag
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import com.sdm.speeddownloadmanager.util.LocaleHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserTabSwitcherInstrumentedTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var viewModelStore: ViewModelStore? = null
    private var viewModel: BrowserViewModel? = null

    @After
    fun tearDown() {
        viewModel?.closeAllTabs()
        viewModelStore?.clear()
        viewModelStore = null
        viewModel = null
    }

    @Test
    fun visualTabSwitcher_opens2ColumnGrid_createsAndClosesTabs_andSwitchesNormalPrivateSegments() {
        val app = ApplicationProvider.getApplicationContext<SpeedDownloadApp>()
        val localizedContext: Context = LocaleHelper.localizedContext(app)
        val store = ViewModelStore().also { viewModelStore = it }
        val browserVm = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[BrowserViewModel::class.java].also { viewModel = it }

        composeTestRule.setContent {
            SpeedDownloadManagerTheme(darkTheme = true, amoledBlack = true) {
                InAppBrowserScreen(
                    viewModel = browserVm,
                    isVisible = true,
                    activeDownloadsCount = 0,
                    onOpenDownloadsTab = {},
                    onOpenSettingsTab = {},
                    onRequestDownload = {},
                    onRequestBatchDownload = {},
                    onDownloadSubtitleAsSrt = {}
                )
            }
        }

        val tabsBadge1Cd = localizedContext.getString(R.string.cd_browser_tabs, 1)
        val tabsBadge2Cd = localizedContext.getString(R.string.cd_browser_tabs, 2)
        val closeSwitcherCd = localizedContext.getString(R.string.cd_browser_tabs_back)
        val noPrivateTabsTitle = localizedContext.getString(R.string.browser_no_private_tabs)

        // 1. Open visual tab switcher from the [1] tab counter badge
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithContentDescription(tabsBadge1Cd)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val firstTabId = browserVm.uiState.value.activeTabId
        composeTestRule.onNodeWithContentDescription(tabsBadge1Cd).performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag(BROWSER_TAB_SWITCHER_OVERLAY_TEST_TAG)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_OVERLAY_TEST_TAG).assertIsDisplayed()
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_GRID_TEST_TAG).assertIsDisplayed()
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEGMENT_NORMAL_TEST_TAG).assertIsSelected()
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEGMENT_PRIVATE_TEST_TAG).assertIsNotSelected()
        composeTestRule.onNodeWithTag(browserTabCardTestTag(firstTabId)).assertIsDisplayed()

        // 2. Tap detached '+' button to create a second Normal tab -> switcher closes & count updates to 2
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_NEW_TAB_BUTTON_TEST_TAG).performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag(BROWSER_TAB_SWITCHER_OVERLAY_TEST_TAG)
                .fetchSemanticsNodes().isEmpty()
        }
        assertEquals(2, browserVm.uiState.value.tabs.size)
        val secondTabId = browserVm.uiState.value.activeTabId
        assertFalse(browserVm.uiState.value.activeTab.isPrivate)

        // 3. Re-open switcher via [2] badge and verify 2-column side-by-side grid layout
        composeTestRule.onNodeWithContentDescription(tabsBadge2Cd).assertIsDisplayed().performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag(browserTabCardTestTag(secondTabId))
                .fetchSemanticsNodes().isNotEmpty()
        }
        val firstBounds = composeTestRule.onNodeWithTag(browserTabCardTestTag(firstTabId))
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val secondBounds = composeTestRule.onNodeWithTag(browserTabCardTestTag(secondTabId))
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected 2-column grid with second card to the right of first card " +
                "(first=${firstBounds.left}..${firstBounds.right}, second=${secondBounds.left}..${secondBounds.right})",
            secondBounds.left.value >= firstBounds.right.value
        )

        // 4. Toggle search bar via bottom-left Search icon
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEARCH_BUTTON_TEST_TAG).performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag(BROWSER_TAB_SWITCHER_SEARCH_BAR_TEST_TAG)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEARCH_BAR_TEST_TAG).assertIsDisplayed()
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEARCH_BUTTON_TEST_TAG).performClick()

        // 5. Close second tab via its '×' button -> tab count drops back to 1
        composeTestRule.onNodeWithTag(browserTabCloseTestTag(secondTabId)).performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            browserVm.uiState.value.tabs.size == 1 &&
                composeTestRule.onAllNodesWithTag(browserTabCardTestTag(secondTabId))
                    .fetchSemanticsNodes().isEmpty()
        }
        assertEquals(1, browserVm.uiState.value.tabs.size)

        // 6. Switch to Private tabs segment -> shows clean Private empty state
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEGMENT_PRIVATE_TEST_TAG).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEGMENT_PRIVATE_TEST_TAG).assertIsSelected()
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEGMENT_NORMAL_TEST_TAG).assertIsNotSelected()
        composeTestRule.onNodeWithText(noPrivateTabsTitle).assertIsDisplayed()

        // 7. Create a Private tab via the detached '+' button -> closes switcher & activates Private tab
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_NEW_TAB_BUTTON_TEST_TAG).performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag(BROWSER_TAB_SWITCHER_OVERLAY_TEST_TAG)
                .fetchSemanticsNodes().isEmpty()
        }
        assertEquals(2, browserVm.uiState.value.tabs.size)
        assertTrue(browserVm.uiState.value.activeTab.isPrivate)
        val privateTabId = browserVm.uiState.value.activeTabId

        // 8. Re-open switcher -> starts on Private segment, switch back to Normal, then dismiss cleanly
        composeTestRule.onNodeWithContentDescription(tabsBadge2Cd).assertIsDisplayed().performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag(BROWSER_TAB_SWITCHER_OVERLAY_TEST_TAG)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEGMENT_PRIVATE_TEST_TAG).assertIsSelected()
        composeTestRule.onNodeWithTag(browserTabCardTestTag(privateTabId)).assertIsDisplayed()

        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEGMENT_NORMAL_TEST_TAG).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_SEGMENT_NORMAL_TEST_TAG).assertIsSelected()
        composeTestRule.onNodeWithTag(browserTabCardTestTag(firstTabId)).assertIsDisplayed()

        composeTestRule.onNodeWithContentDescription(closeSwitcherCd).performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag(BROWSER_TAB_SWITCHER_OVERLAY_TEST_TAG)
                .fetchSemanticsNodes().isEmpty()
        }
    }
}
