package com.sdm.speeddownloadmanager.ui

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.util.IntentUrlExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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
class ShareIntentEventConsumptionTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var app: SpeedDownloadApp

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun intentUrlExtractor_extractsFromActionSendTextClipDataAndActionView() {
        val sendTextIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Check this file: https://example.com/archive.zip!")
        }
        assertEquals(
            "https://example.com/archive.zip",
            IntentUrlExtractor.extractUrl(sendTextIntent)
        )

        val clipDataIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            clipData = ClipData.newPlainText("url", "Shared link: https://cdn.example.org/movie.mp4.")
        }
        assertEquals(
            "https://cdn.example.org/movie.mp4",
            IntentUrlExtractor.extractUrl(clipDataIntent)
        )

        val viewIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://files.example.com/app-v1.1.apk?token=42")
        )
        assertEquals(
            "https://files.example.com/app-v1.1.apk?token=42",
            IntentUrlExtractor.extractUrl(viewIntent)
        )

        val unsupportedIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("ftp://files.example.com/file.zip")
        )
        assertNull(IntentUrlExtractor.extractUrl(unsupportedIntent))
        assertNull(IntentUrlExtractor.extractUrl(null))
    }

    @Test
    fun sharedUrlEvent_isConsumedOnceAndDoesNotRetriggerAcrossConfigChange() = runTest(testDispatcher) {
        val viewModel = DownloadViewModel(app)
        viewModel.selectMainTab(MainNavigationTab.SETTINGS)

        val collectorJob = backgroundScope.launch(testDispatcher) {
            viewModel.uiState.collect {}
        }

        // Emit shared URL from external app
        viewModel.handleExternalUrl("Check this file: https://example.com/archive.zip!")

        val pendingEvent = viewModel.pendingSharedUrlEvent.value
        assertNotNull("Expected pending shared URL event to be emitted", pendingEvent)
        assertEquals("https://example.com/archive.zip", pendingEvent!!.url)

        // Consume event (as MainScreen LaunchedEffect does)
        viewModel.consumeSharedUrlEvent(pendingEvent.id)

        // One-shot event must be cleared immediately after consumption
        assertNull("Shared URL event must be cleared after consumption", viewModel.pendingSharedUrlEvent.value)
        assertEquals(MainNavigationTab.DOWNLOADS, viewModel.activeMainTabFlow.value)

        val openedState = viewModel.uiState.first { it.isAddDialogVisible }
        assertTrue(openedState.isAddDialogVisible)
        assertEquals("https://example.com/archive.zip", openedState.prefilledAddRequest?.url)

        // User closes Add Download dialog
        viewModel.closeAddDialog()
        val closedState = viewModel.uiState.first { !it.isAddDialogVisible }
        assertFalse(closedState.isAddDialogVisible)
        assertNull(closedState.prefilledAddRequest)

        // Simulate configuration change / screen rotation where UI re-subscribes and checks pendingSharedUrlEvent
        assertNull(viewModel.pendingSharedUrlEvent.value)
        // Re-attempting consumption with stale event ID must be a no-op and must not reopen dialog
        viewModel.consumeSharedUrlEvent(pendingEvent.id)
        assertFalse(viewModel.uiState.value.isAddDialogVisible)
        assertNull(viewModel.uiState.value.prefilledAddRequest)

        collectorJob.cancel()
    }

    @Test
    fun handleExternalUrl_ignoresInvalidOrUnsupportedUrls() = runTest(testDispatcher) {
        val viewModel = DownloadViewModel(app)

        viewModel.handleExternalUrl("ftp://files.example.com/archive.zip")
        assertNull(viewModel.pendingSharedUrlEvent.value)

        viewModel.handleExternalUrl("javascript:alert(1)")
        assertNull(viewModel.pendingSharedUrlEvent.value)

        viewModel.handleExternalUrl("mailto:test@example.com")
        assertNull(viewModel.pendingSharedUrlEvent.value)

        viewModel.handleExternalUrl("   ")
        assertNull(viewModel.pendingSharedUrlEvent.value)
    }

    @Test
    fun downloadFromClipboardBanner_routesExtractorPlatformUrlsDirectlyToExtractor() = runTest(testDispatcher) {
        val viewModel = DownloadViewModel(app)
        val collectorJob = backgroundScope.launch(testDispatcher) {
            viewModel.uiState.collect {}
        }

        val routedExtractorUrls = mutableListOf<String>()
        val tiktokUrl = "https://vt.tiktok.com/ZSGHNKEUk/"
        viewModel.onClipboardUrlDetected(tiktokUrl)
        assertEquals(tiktokUrl, viewModel.uiState.first { it.clipboardBannerUrl == tiktokUrl }.clipboardBannerUrl)

        viewModel.downloadFromClipboardBanner { url -> routedExtractorUrls.add(url) }
        assertEquals(listOf(tiktokUrl), routedExtractorUrls)
        val afterExtractorRoute = viewModel.uiState.first { it.clipboardBannerUrl == null }
        assertNull(afterExtractorRoute.clipboardBannerUrl)
        assertFalse(
            "Clipboard TikTok link must not open AddDownloadDialog when extractor callback is wired",
            afterExtractorRoute.isAddDialogVisible
        )

        val directZipUrl = "https://files.example.com/archive.zip"
        viewModel.onClipboardUrlDetected(directZipUrl)
        viewModel.downloadFromClipboardBanner { url -> routedExtractorUrls.add(url) }
        assertEquals(listOf(tiktokUrl), routedExtractorUrls)
        val addDialogState = viewModel.uiState.first { it.isAddDialogVisible }
        assertTrue(addDialogState.isAddDialogVisible)
        assertEquals(directZipUrl, addDialogState.prefilledAddRequest?.url)

        collectorJob.cancel()
    }
}
