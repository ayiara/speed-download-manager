package com.sdm.speeddownloadmanager.browser

import android.net.http.SslError
import android.webkit.WebViewClient
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SpeedDownloadApp::class)
class BrowserLoadingAndErrorStateTest {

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
        viewModel.loadWatchdogTimeoutMs = 5_000L
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        runBlocking {
            runCatching { app.database.browserDao().getAllBookmarks() }
        }
        AppDatabase.resetForTesting()
        Dispatchers.resetMain()
    }

    private fun tabOf(tabId: String): BrowserTabState =
        viewModel.uiState.value.tabs.first { it.tabId == tabId }

    @Test
    fun mainFrameReceivedError_clearsLoadingSetsPerTabErrorAndIsolatesOtherTabs() = runTest(testDispatcher) {
        val tabA = viewModel.uiState.value.activeTabId
        val tabB = viewModel.createNewTab(
            initialUrl = "https://healthy.example.com/article",
            switchToTab = false
        )
        viewModel.onPageStarted(tabB, "https://healthy.example.com/article", canGoBack = false, canGoForward = false)
        viewModel.onPageCommitVisible(tabB, "https://healthy.example.com/article")
        viewModel.onPageFinished(
            tabId = tabB,
            url = "https://healthy.example.com/article",
            title = "Healthy Page",
            canGoBack = false,
            canGoForward = false
        )

        viewModel.navigateTab(tabA, "https://blocked-by-isp.example.org/")
        viewModel.onPageStarted(tabA, "https://blocked-by-isp.example.org/", canGoBack = true, canGoForward = false)
        assertTrue(tabOf(tabA).isLoading)

        viewModel.onReceivedError(
            tabId = tabA,
            requestUrl = "https://blocked-by-isp.example.org/",
            isForMainFrame = true,
            errorCode = WebViewClient.ERROR_CONNECT,
            description = "net::ERR_CONNECTION_RESET",
            canGoBack = true,
            canGoForward = false
        )

        // Simulate Chromium immediately emitting progress=100, commit, and onPageFinished for its error page
        viewModel.onProgressChanged(tabA, 30)
        viewModel.onPageCommitVisible(tabA, "https://blocked-by-isp.example.org/")
        viewModel.onPageFinished(
            tabId = tabA,
            url = "https://blocked-by-isp.example.org/",
            title = "",
            canGoBack = true,
            canGoForward = false
        )

        // Advance past watchdog timeout to verify watchdog was canceled and does not overwrite error with TIMEOUT
        advanceTimeBy(10_000L)
        runCurrent()

        val stateA = tabOf(tabA)
        assertFalse("Tab A must exit isLoading after main-frame error", stateA.isLoading)
        assertEquals(0f, stateA.progress, 0.001f)
        val errorA = stateA.pageError
        assertNotNull("Tab A must expose pageError", errorA)
        assertEquals(BrowserErrorKind.NETWORK, errorA?.kind)
        assertEquals(WebViewClient.ERROR_CONNECT, errorA?.errorCode)
        assertEquals("net::ERR_CONNECTION_RESET", errorA?.detail)
        assertTrue(stateA.canGoBack)

        // Tab B must remain completely unaffected
        val stateB = tabOf(tabB)
        assertNull("Tab B must not inherit Tab A's pageError", stateB.pageError)
        assertFalse(stateB.isLoading)
        assertEquals("Healthy Page", stateB.title)
    }

    @Test
    fun subResourceReceivedError_doesNotSetPageErrorOrDisruptActiveTab() = runTest(testDispatcher) {
        val tabId = viewModel.uiState.value.activeTabId
        viewModel.navigateTab(tabId, "https://news.example.com/story")
        viewModel.onPageStarted(tabId, "https://news.example.com/story", canGoBack = false, canGoForward = false)
        viewModel.onPageCommitVisible(tabId, "https://news.example.com/story")
        viewModel.onPageFinished(
            tabId = tabId,
            url = "https://news.example.com/story",
            title = "Top Story",
            canGoBack = false,
            canGoForward = false
        )

        // Broken tracker/image sub-resource failure
        viewModel.onReceivedError(
            tabId = tabId,
            requestUrl = "https://broken-cdn.thirdparty.net/banner.png",
            isForMainFrame = false,
            errorCode = WebViewClient.ERROR_HOST_LOOKUP,
            description = "net::ERR_NAME_NOT_RESOLVED",
            canGoBack = false,
            canGoForward = false
        )

        val tab = tabOf(tabId)
        assertNull("Sub-resource error must never set pageError", tab.pageError)
        assertFalse(tab.isLoading)
        assertEquals("https://news.example.com/story", tab.url)
        assertEquals("Top Story", tab.title)
    }

    @Test
    fun mainFrameSslError_clearsLoadingAndSurfacesSslIntercepted_whileSubResourceSslIsIgnored() = runTest(testDispatcher) {
        val tabA = viewModel.uiState.value.activeTabId
        val tabB = viewModel.createNewTab(
            initialUrl = "https://working.example.com/",
            switchToTab = false
        )
        viewModel.onPageStarted(tabB, "https://working.example.com/", canGoBack = false, canGoForward = false)
        viewModel.onPageCommitVisible(tabB, "https://working.example.com/")
        viewModel.onPageFinished(tabB, "https://working.example.com/", "Working", canGoBack = false, canGoForward = false)

        // Third-party sub-resource SSL error on an already-loaded Tab B must be ignored
        val tabBHandled = viewModel.onReceivedSslError(
            tabId = tabB,
            errorUrl = "https://bad-ad-cert.tracker.net/pixel.js",
            primaryError = SslError.SSL_UNTRUSTED,
            webViewUrl = "https://working.example.com/",
            canGoBack = false,
            canGoForward = false
        )
        assertFalse("Sub-resource SSL error on committed page should be ignored", tabBHandled)
        assertNull(tabOf(tabB).pageError)

        // Main-frame SSL interception on Tab A (ISP DPI MITM / self-signed cert)
        viewModel.navigateTab(tabA, "https://intercepted.example.org/watch")
        viewModel.onPageStarted(tabA, "https://intercepted.example.org/watch", canGoBack = false, canGoForward = false)
        assertTrue(tabOf(tabA).isLoading)

        val tabAHandled = viewModel.onReceivedSslError(
            tabId = tabA,
            errorUrl = "https://intercepted.example.org/watch",
            primaryError = SslError.SSL_IDMISMATCH,
            webViewUrl = "https://intercepted.example.org/watch",
            canGoBack = false,
            canGoForward = false
        )
        assertTrue("Main-frame SSL error must be handled", tabAHandled)

        val stateA = tabOf(tabA)
        assertFalse("Main-frame SSL error must clear isLoading", stateA.isLoading)
        assertEquals(0f, stateA.progress, 0.001f)
        assertNotNull(stateA.pageError)
        assertEquals(BrowserErrorKind.SSL_INTERCEPTED, stateA.pageError!!.kind)
        assertEquals(SslError.SSL_IDMISMATCH, stateA.pageError!!.errorCode)
        assertEquals("SSL_IDMISMATCH", stateA.pageError!!.detail)

        // Tab B still untouched
        assertNull(tabOf(tabB).pageError)
    }

    @Test
    fun mainFrameRedirectBlockedByFilter_clearsLoadingNeverSticks() = runTest(testDispatcher) {
        val tabId = viewModel.uiState.value.activeTabId

        // Case 1: User navigates directly to an ad/blocked URL (no committed page yet)
        viewModel.navigateTab(tabId, "https://doubleclick.net/promo")
        assertTrue(tabOf(tabId).isLoading)
        assertTrue(viewModel.isUserInitiatedNavigationPending(tabId))

        val showedOverlay = viewModel.onMainFrameNavigationBlocked(
            tabId = tabId,
            blockedUrl = "https://doubleclick.net/promo",
            canGoBack = false,
            canGoForward = false
        )
        assertTrue("Blocking initial navigation should show BLOCKED overlay", showedOverlay)
        assertFalse("Blocking main-frame navigation must clear isLoading", tabOf(tabId).isLoading)
        assertEquals(BrowserErrorKind.BLOCKED, tabOf(tabId).pageError?.kind)

        // Case 2: User loads a healthy page, then a background ad redirect is blocked
        viewModel.navigateTab(tabId, "https://movies.example.com/home")
        viewModel.onPageStarted(tabId, "https://movies.example.com/home", canGoBack = false, canGoForward = false)
        viewModel.onPageCommitVisible(tabId, "https://movies.example.com/home")
        viewModel.onPageFinished(tabId, "https://movies.example.com/home", "Movies", canGoBack = false, canGoForward = false)
        assertFalse(viewModel.isUserInitiatedNavigationPending(tabId))

        // Simulate transient loading start from unwanted ad redirect
        viewModel.onProgressChanged(tabId, 20)
        assertTrue(tabOf(tabId).isLoading)

        val showedOverlayOnWorkingPage = viewModel.onMainFrameNavigationBlocked(
            tabId = tabId,
            blockedUrl = "https://popunder-spam.example.net/offer",
            canGoBack = false,
            canGoForward = false
        )
        assertFalse("Blocking ad redirect on working page should preserve working page", showedOverlayOnWorkingPage)
        assertFalse("Toolbar progress must never remain stuck loading", tabOf(tabId).isLoading)
        assertNull("Working page should not be wiped by a blocked redirect", tabOf(tabId).pageError)
    }

    @Test
    fun stalledMainFrameLoad_triggersWatchdogTimeout_whileHealthyProgressCancelsWatchdog() = runTest(testDispatcher) {
        val tabId = viewModel.uiState.value.activeTabId
        val stopEvents = mutableListOf<String>()
        val collectJob = backgroundScope.launch {
            viewModel.stopLoadingTabEvents.take(1).toList(stopEvents)
        }
        runCurrent()

        // 1. Stalled load (ISP DPI blackhole — no commit, stuck at 10%)
        viewModel.navigateTab(tabId, "https://blackhole.isp-blocked.example/")
        viewModel.onPageStarted(tabId, "https://blackhole.isp-blocked.example/", canGoBack = false, canGoForward = false)
        viewModel.onProgressChanged(tabId, 10)
        assertTrue(tabOf(tabId).isLoading)
        assertNull(tabOf(tabId).pageError)

        // Just before timeout: still loading
        advanceTimeBy(4_500L)
        runCurrent()
        assertTrue(tabOf(tabId).isLoading)
        assertNull(tabOf(tabId).pageError)

        // Watchdog expires at 5,000ms
        advanceTimeBy(600L)
        runCurrent()
        assertFalse("Watchdog timeout must clear isLoading", tabOf(tabId).isLoading)
        assertEquals(0f, tabOf(tabId).progress, 0.001f)
        assertEquals(BrowserErrorKind.TIMEOUT, tabOf(tabId).pageError?.kind)
        assertEquals(WebViewClient.ERROR_TIMEOUT, tabOf(tabId).pageError?.errorCode)
        assertEquals(listOf(tabId), stopEvents)
        collectJob.cancel()

        // 2. Healthy page that commits before timeout must cancel watchdog and never false-trigger
        viewModel.navigateTab(tabId, "https://fast-healthy.example.com/")
        viewModel.onPageStarted(tabId, "https://fast-healthy.example.com/", canGoBack = true, canGoForward = false)
        assertNull("New navigation must clear previous TIMEOUT error", tabOf(tabId).pageError)
        advanceTimeBy(1_000L)
        runCurrent()
        viewModel.onPageCommitVisible(tabId, "https://fast-healthy.example.com/")
        advanceTimeBy(10_000L)
        runCurrent()
        assertNull("Committed page must never false-trigger TIMEOUT watchdog", tabOf(tabId).pageError)

        // 3. Page reaching >= 80% progress also cancels watchdog even if sub-resources are slow
        viewModel.navigateTab(tabId, "https://heavy-assets.example.com/")
        viewModel.onPageStarted(tabId, "https://heavy-assets.example.com/", canGoBack = true, canGoForward = false)
        viewModel.onProgressChanged(tabId, 85)
        advanceTimeBy(10_000L)
        runCurrent()
        assertNull("High progress (>=80%) must cancel watchdog", tabOf(tabId).pageError)

        // 4. User tapping Stop clears loading and cancels watchdog without setting error
        viewModel.navigateTab(tabId, "https://manual-stop.example.com/")
        viewModel.onPageStarted(tabId, "https://manual-stop.example.com/", canGoBack = true, canGoForward = false)
        viewModel.onStopLoading(tabId)
        assertFalse(tabOf(tabId).isLoading)
        advanceTimeBy(10_000L)
        runCurrent()
        assertNull("User Stop must not trigger TIMEOUT error", tabOf(tabId).pageError)
    }

    @Test
    fun retryAndNewNavigation_clearPageErrorAndRecoverCleanly() = runTest(testDispatcher) {
        val tabId = viewModel.uiState.value.activeTabId
        val failingUrl = "https://flaky-site.example.com/page"

        viewModel.navigateTab(tabId, failingUrl)
        viewModel.onPageStarted(tabId, failingUrl, canGoBack = false, canGoForward = false)
        viewModel.onReceivedError(
            tabId = tabId,
            requestUrl = failingUrl,
            isForMainFrame = true,
            errorCode = WebViewClient.ERROR_HOST_LOOKUP,
            description = "net::ERR_NAME_NOT_RESOLVED",
            canGoBack = false,
            canGoForward = false
        )
        assertNotNull(tabOf(tabId).pageError)
        assertFalse(tabOf(tabId).isLoading)

        // Trigger Retry
        viewModel.retryTabError(tabId)
        assertNull("Retry must immediately clear pageError", tabOf(tabId).pageError)
        assertTrue("Retry must set isLoading = true", tabOf(tabId).isLoading)
        assertEquals(failingUrl, viewModel.uiState.value.pendingLoadCommand?.url)

        // Page now succeeds
        viewModel.onPageStarted(tabId, failingUrl, canGoBack = false, canGoForward = false)
        viewModel.onPageCommitVisible(tabId, failingUrl)
        viewModel.onPageFinished(
            tabId = tabId,
            url = failingUrl,
            title = "Recovered Page",
            canGoBack = false,
            canGoForward = false
        )

        val recovered = tabOf(tabId)
        assertNull(recovered.pageError)
        assertFalse(recovered.isLoading)
        assertEquals(1f, recovered.progress, 0.001f)
        assertEquals("Recovered Page", recovered.title)

        // Also test main-frame AdBlock block -> navigate to healthy page clears BLOCKED error
        viewModel.onMainFrameBlocked(tabId, "https://ads.example.com/landing")
        assertEquals(BrowserErrorKind.BLOCKED, tabOf(tabId).pageError?.kind)
        assertFalse(tabOf(tabId).isLoading)

        viewModel.navigateTab(tabId, "https://clean.example.org/")
        assertNull("New navigation must clear BLOCKED error", tabOf(tabId).pageError)
        assertTrue(tabOf(tabId).isLoading)
    }
}
