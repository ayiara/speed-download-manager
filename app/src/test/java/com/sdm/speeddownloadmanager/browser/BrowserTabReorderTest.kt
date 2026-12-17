package com.sdm.speeddownloadmanager.browser

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SpeedDownloadApp::class)
class BrowserTabReorderTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var app: SpeedDownloadApp
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: BrowserViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
        runBlocking {
            app.startupRecoveryJob.join()
        }
        viewModelStore = ViewModelStore()
        viewModel = ViewModelProvider(
            viewModelStore,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[BrowserViewModel::class.java]
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        AppDatabase.resetForTesting()
        Dispatchers.resetMain()
    }

    private fun sixNormalTabs(): List<BrowserTabState> = List(6) { index ->
        BrowserTabState(
            tabId = "tab_$index",
            title = "Tab $index",
            url = "https://tab$index.example",
            isNewTabPage = false,
            isPrivate = false
        )
    }

    @Test
    fun reorderTabsById_sixTabThreeRowGrid_movesAcrossRowsAndColumns() {
        val tabs = sixNormalTabs()

        // 0 -> 5 (row 0 col 0 -> row 2 col 1)
        val move0To5 = reorderTabsById(tabs, fromId = "tab_0", toId = "tab_5")
        assertEquals(
            listOf("tab_1", "tab_2", "tab_3", "tab_4", "tab_5", "tab_0"),
            move0To5.map { it.tabId }
        )

        // 5 -> 0 (row 2 col 1 -> row 0 col 0)
        val move5To0 = reorderTabsById(tabs, fromId = "tab_5", toId = "tab_0")
        assertEquals(
            listOf("tab_5", "tab_0", "tab_1", "tab_2", "tab_3", "tab_4"),
            move5To0.map { it.tabId }
        )

        // 1 -> 4 (row 0 col 1 -> row 2 col 0)
        val move1To4 = reorderTabsById(tabs, fromId = "tab_1", toId = "tab_4")
        assertEquals(
            listOf("tab_0", "tab_2", "tab_3", "tab_4", "tab_1", "tab_5"),
            move1To4.map { it.tabId }
        )

        // 4 -> 2 (row 2 col 0 -> row 1 col 0)
        val move4To2 = reorderTabsById(tabs, fromId = "tab_4", toId = "tab_2")
        assertEquals(
            listOf("tab_0", "tab_1", "tab_4", "tab_2", "tab_3", "tab_5"),
            move4To2.map { it.tabId }
        )

        // 3 -> 1 (row 1 col 1 -> row 0 col 1)
        val move3To1 = reorderTabsById(tabs, fromId = "tab_3", toId = "tab_1")
        assertEquals(
            listOf("tab_0", "tab_3", "tab_1", "tab_2", "tab_4", "tab_5"),
            move3To1.map { it.tabId }
        )
    }

    @Test
    fun viewModelReorderTab_sixTabsAcrossThreeRows_preservesActiveTabAndPrivacyIsolation() {
        val t0 = viewModel.uiState.value.activeTabId
        val t1 = viewModel.createNewTab(initialUrl = "https://one.example", switchToTab = false)
        val p0 = viewModel.createNewTab(initialUrl = "https://priv0.example", isPrivate = true, switchToTab = false)
        val t2 = viewModel.createNewTab(initialUrl = "https://two.example", switchToTab = false)
        val t3 = viewModel.createNewTab(initialUrl = "https://three.example", switchToTab = false)
        val p1 = viewModel.createNewTab(initialUrl = "https://priv1.example", isPrivate = true, switchToTab = false)
        val t4 = viewModel.createNewTab(initialUrl = "https://four.example", switchToTab = false)
        val t5 = viewModel.createNewTab(initialUrl = "https://five.example", switchToTab = false)

        // Make t2 the active tab and ensure it stays active across every reorder
        viewModel.selectTab(t2)
        assertEquals(t2, viewModel.uiState.value.activeTabId)

        // 0 -> 5 within Normal segment
        viewModel.reorderTab(fromTabId = t0, toTabId = t5)
        assertEquals(t2, viewModel.uiState.value.activeTabId)
        assertEquals(
            listOf(t1, t2, t3, t4, t5, t0),
            partitionTabsByPrivacy(viewModel.uiState.value.tabs).normalTabs.map { it.tabId }
        )
        assertEquals(
            listOf(p0, p1),
            partitionTabsByPrivacy(viewModel.uiState.value.tabs).privateTabs.map { it.tabId }
        )

        // 5 -> 0 (move t0 back to front)
        viewModel.reorderTab(fromTabId = t0, toTabId = t1)
        assertEquals(t2, viewModel.uiState.value.activeTabId)
        assertEquals(
            listOf(t0, t1, t2, t3, t4, t5),
            partitionTabsByPrivacy(viewModel.uiState.value.tabs).normalTabs.map { it.tabId }
        )

        // 1 -> 4 (t1 -> t4)
        viewModel.reorderTab(fromTabId = t1, toTabId = t4)
        assertEquals(t2, viewModel.uiState.value.activeTabId)
        assertEquals(
            listOf(t0, t2, t3, t4, t1, t5),
            partitionTabsByPrivacy(viewModel.uiState.value.tabs).normalTabs.map { it.tabId }
        )

        // 4 -> 2 (t1 at index 4 -> t3 at index 2)
        viewModel.reorderTab(fromTabId = t1, toTabId = t3)
        assertEquals(t2, viewModel.uiState.value.activeTabId)
        assertEquals(
            listOf(t0, t2, t1, t3, t4, t5),
            partitionTabsByPrivacy(viewModel.uiState.value.tabs).normalTabs.map { it.tabId }
        )

        // Cross-segment reorder (Normal <-> Private) must be a strict no-op
        val snapshotBeforeCrossSegment = viewModel.uiState.value.tabs
        viewModel.reorderTab(fromTabId = t0, toTabId = p0)
        viewModel.reorderTab(fromTabId = p1, toTabId = t5)
        assertEquals(snapshotBeforeCrossSegment, viewModel.uiState.value.tabs)
        assertEquals(t2, viewModel.uiState.value.activeTabId)

        // Private segment reorders independently without disturbing Normal segment
        viewModel.reorderTab(fromTabId = p1, toTabId = p0)
        assertEquals(
            listOf(p1, p0),
            partitionTabsByPrivacy(viewModel.uiState.value.tabs).privateTabs.map { it.tabId }
        )
        assertEquals(
            listOf(t0, t2, t1, t3, t4, t5),
            partitionTabsByPrivacy(viewModel.uiState.value.tabs).normalTabs.map { it.tabId }
        )
        assertEquals(t2, viewModel.uiState.value.activeTabId)
    }
}
