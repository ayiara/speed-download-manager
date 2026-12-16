package com.sdm.speeddownloadmanager

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
import com.sdm.speeddownloadmanager.browser.BrowserTabState
import com.sdm.speeddownloadmanager.browser.BrowserTabSwitcherOverlay
import com.sdm.speeddownloadmanager.browser.BrowserViewModel
import com.sdm.speeddownloadmanager.browser.InAppBrowserScreen
import com.sdm.speeddownloadmanager.browser.TabPreviewCache
import com.sdm.speeddownloadmanager.browser.browserTabCardTestTag
import com.sdm.speeddownloadmanager.browser.browserTabCloseTestTag
import com.sdm.speeddownloadmanager.browser.reorderTabsById
import com.sdm.speeddownloadmanager.ui.SettingsUiState
import com.sdm.speeddownloadmanager.ui.settings.AboutScreen
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import com.sdm.speeddownloadmanager.util.AppLinks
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

    @Test
    fun visualTabSwitcher_longPressDragReordersTabsWithoutChangingActiveTabOrCrashing() {
        val previewCache = TabPreviewCache()
        val initialTabs = listOf(
            BrowserTabState(tabId = "tab_a", title = "Alpha", url = "https://alpha.example", isNewTabPage = false),
            BrowserTabState(tabId = "tab_b", title = "Beta", url = "https://beta.example", isNewTabPage = false),
            BrowserTabState(tabId = "tab_c", title = "Gamma", url = "https://gamma.example", isNewTabPage = false)
        )
        var latestOrder = initialTabs.map { it.tabId }
        val reorderCalls = mutableListOf<Pair<String, String>>()
        var selectedTabId = "tab_a"

        composeTestRule.setContent {
            var tabs by remember { mutableStateOf(initialTabs) }
            SpeedDownloadManagerTheme(darkTheme = true, amoledBlack = true) {
                BrowserTabSwitcherOverlay(
                    tabs = tabs,
                    activeTabId = selectedTabId,
                    previewCache = previewCache,
                    onSelectTab = { selectedTabId = it },
                    onCloseTab = { id -> tabs = tabs.filterNot { it.tabId == id } },
                    onCreateNewTab = {},
                    onCloseAllTabsInSegment = {},
                    onReorderTab = { fromId, toId ->
                        reorderCalls.add(fromId to toId)
                        tabs = reorderTabsById(tabs, fromId, toId)
                        latestOrder = tabs.map { it.tabId }
                    },
                    onDismiss = {}
                )
            }
        }

        val cardABounds = composeTestRule.onNodeWithTag(browserTabCardTestTag("tab_a"))
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val cardBBounds = composeTestRule.onNodeWithTag(browserTabCardTestTag("tab_b"))
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        val gridNode = composeTestRule.onNodeWithTag(BROWSER_TAB_SWITCHER_GRID_TEST_TAG)
        val gridBounds = gridNode.getUnclippedBoundsInRoot()
        val density = composeTestRule.density

        val startInGrid = with(density) {
            Offset(
                x = ((cardABounds.left + cardABounds.right) / 2f - gridBounds.left).toPx(),
                y = ((cardABounds.top + cardABounds.bottom) / 2f - gridBounds.top).toPx()
            )
        }
        val targetInGrid = with(density) {
            Offset(
                x = ((cardBBounds.left + cardBBounds.right) / 2f - gridBounds.left).toPx(),
                y = ((cardBBounds.top + cardBBounds.bottom) / 2f - gridBounds.top).toPx()
            )
        }

        // Perform Chrome-style long-press on tab_a, then drag smoothly onto tab_b and release
        gridNode.performTouchInput {
            down(startInGrid)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 120L)
            val steps = 8
            for (step in 1..steps) {
                val t = step.toFloat() / steps.toFloat()
                moveTo(
                    Offset(
                        x = startInGrid.x + (targetInGrid.x - startInGrid.x) * t,
                        y = startInGrid.y + (targetInGrid.y - startInGrid.y) * t
                    )
                )
                advanceEventTime(20L)
            }
            up()
        }

        composeTestRule.waitForIdle()

        assertTrue(
            "Expected onReorderTab to be invoked when dragging tab_a onto tab_b",
            reorderCalls.any { it == ("tab_a" to "tab_b") }
        )
        assertEquals(listOf("tab_b", "tab_a", "tab_c"), latestOrder)
        assertEquals("Active tab must stay preserved after drag reorder", "tab_a", selectedTabId)
    }

    @Test
    fun aboutScreen_rendersLightModeCoverAvatarAndDistinctProfileReleasesLinks() {
        val app = ApplicationProvider.getApplicationContext<SpeedDownloadApp>()
        val localizedContext: Context = LocaleHelper.localizedContext(app)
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

        val profileLabel = localizedContext.getString(R.string.settings_about_action_profile)
        val issuesLabel = localizedContext.getString(R.string.settings_about_action_issues)
        val releasesLabel = localizedContext.getString(R.string.settings_about_action_releases)

        composeTestRule.onNodeWithTag("about_creator_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("about_creator_cover").assertIsDisplayed()
        composeTestRule.onNodeWithTag("about_creator_avatar").assertIsDisplayed()
        composeTestRule.onNodeWithText(AppLinks.CREATOR_NAME).assertIsDisplayed()
        composeTestRule.onNodeWithText(profileLabel).assertIsDisplayed()
        composeTestRule.onNodeWithText(issuesLabel).assertIsDisplayed()
        composeTestRule.onNodeWithText(releasesLabel).assertIsDisplayed()

        // Ensure old duplicate "GitHub" quick-action label no longer appears
        assertTrue(
            composeTestRule.onAllNodesWithText("GitHub").fetchSemanticsNodes().isEmpty()
        )

        composeTestRule.onNodeWithTag("about_action_profile").performClick()
        composeTestRule.onNodeWithTag("about_action_releases").performClick()
        assertEquals(
            listOf(AppLinks.GITHUB_PROFILE_URL, AppLinks.GITHUB_RELEASES_URL),
            openedUrls
        )
    }
}
