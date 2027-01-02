package com.sdm.speeddownloadmanager.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.UiThread
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.grabber.ProbeRequestContext
import com.sdm.speeddownloadmanager.browser.sw.SpeedBrowserServiceWorkerManager
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.engine.extractor.ExtractorUrlRouter
import com.sdm.speeddownloadmanager.engine.extractor.TikTokMediaCandidate
import com.sdm.speeddownloadmanager.engine.extractor.UrlRoute
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor
import com.sdm.speeddownloadmanager.ui.PrefilledDownloadRequest
import com.sdm.speeddownloadmanager.ui.SmartReAuthTarget
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.AutoOrganizeFolderHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InAppBrowserScreen(
    viewModel: BrowserViewModel,
    isVisible: Boolean,
    activeDownloadsCount: Int,
    onOpenDownloadsTab: () -> Unit,
    onOpenSettingsTab: () -> Unit,
    onOpenSearchSettings: () -> Unit = {},
    onRequestDownload: (PrefilledDownloadRequest) -> Unit,
    onRequestBatchDownload: (List<PrefilledDownloadRequest>) -> Unit,
    onDownloadSubtitleAsSrt: (DetectedMediaItem) -> Unit = {},
    modifier: Modifier = Modifier,
    keepWebViewVisible: Boolean = isVisible,
    bottomNavOverlayPadding: Dp = 0.dp,
    reAuthTarget: SmartReAuthTarget? = null,
    onCancelReAuth: () -> Unit = {},
    onReAuthCaptured: (
        newUrl: String,
        cookie: String?,
        referer: String?,
        userAgent: String?
    ) -> Unit = { _, _, _, _ -> },
    onPeekZip: (
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?
    ) -> Unit = { _, _, _, _, _ -> },
    onOpenVideoExtractor: (
        url: String,
        headers: Map<String, String>
    ) -> Unit = { _, _ -> }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val activeTab = uiState.activeTab
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isMultiProfileSupported = remember {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }

    val currentOnRequestDownload by rememberUpdatedState(onRequestDownload)
    val currentReAuthTarget by rememberUpdatedState(reAuthTarget)
    val currentOnReAuthCaptured by rememberUpdatedState(onReAuthCaptured)
    val currentWebDarkMode by rememberUpdatedState(uiState.isWebDarkModeEnabled)
    val currentIsVisible by rememberUpdatedState(isVisible)
    val currentActiveTabId by rememberUpdatedState(activeTab.tabId)
    val currentIsNewTabPage by rememberUpdatedState(activeTab.isNewTabPage)
    val currentIsRendererCrashed by rememberUpdatedState(activeTab.isRendererCrashed)
    val browserSnackbarHostState = remember { SnackbarHostState() }

    val webViewsByTabId = remember { LinkedHashMap<String, WebView>() }
    val savedWebViewStateByTab = remember { HashMap<String, android.os.Bundle>() }
    val webViewLastUsedByTab = remember { HashMap<String, Long>() }
    val activeTempPopups = remember {
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap<WebView, Boolean>())
    }
    val webViewIsPrivateByTab = remember { HashMap<String, Boolean>() }
    val appliedDesktopModeByTab = remember { HashMap<String, Boolean>() }
    val appliedJsEnabledByTab = remember { HashMap<String, Boolean>() }
    val appliedWebDarkModeByTab = remember { HashMap<String, Boolean>() }
    val appliedTextZoomByTab = remember { HashMap<String, Int>() }
    var pullRefreshProgress by remember { mutableFloatStateOf(0f) }
    var pullRefreshReady by remember { mutableStateOf(false) }
    val tabUserAgentByTab = remember { ConcurrentHashMap<String, String>() }
    val temporarilyAllowedUrlByTab = remember { ConcurrentHashMap<String, String>() }

    // Auto-apply freshly sniffed MP4 candidates in Link Refresh (Smart Re-Auth) mode so
    // the download resumes immediately without requiring a second manual tap in the sheet.
    var lastAutoCapturedReAuthKey by remember(reAuthTarget?.taskId, reAuthTarget?.startedAtMs) {
        mutableStateOf<String?>(null)
    }
    LaunchedEffect(
        reAuthTarget?.taskId,
        reAuthTarget?.startedAtMs,
        activeTab.detectedLinks
    ) {
        val target = reAuthTarget ?: return@LaunchedEffect
        val candidate = TikTokMediaCandidate.findAutoCaptureCandidate(
            sourcePageUrl = target.sourcePageUrl,
            startedAtMs = target.startedAtMs,
            detectedLinks = activeTab.detectedLinks
        ) ?: return@LaunchedEffect

        val captureKey = "${target.taskId}:${target.startedAtMs}:${candidate.url}"
        if (lastAutoCapturedReAuthKey == captureKey) return@LaunchedEffect
        lastAutoCapturedReAuthKey = captureKey

        val activeCookieManager = runCatching {
            if (activeTab.isPrivate &&
                WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
            ) {
                ProfileStore.getInstance()
                    .getProfile(BrowserViewModel.PRIVATE_PROFILE_NAME)
                    ?.cookieManager
            } else {
                CookieManager.getInstance()
            }
        }.getOrNull()

        val effectiveCookie = if (TikTokMediaCandidate.isTikTokHost(target.sourcePageUrl) ||
            TikTokMediaCandidate.isTikTokHost(candidate.url)
        ) {
            val fromTikTokOrigins = activeCookieManager?.let { cm ->
                YtDlpExtractor.collectTikTokCookies(
                    reader = { url -> runCatching { cm.getCookie(url) }.getOrNull() },
                    extraUrl = candidate.url
                )
            }.orEmpty()
            val candidateCookie = candidate.cookie?.trim().orEmpty()
            when {
                candidateCookie.isNotEmpty() && fromTikTokOrigins.isNotEmpty() -> {
                    val merged = LinkedHashMap<String, String>()
                    for (raw in listOf(candidateCookie, fromTikTokOrigins)) {
                        for (part in raw.split(';')) {
                            val trimmed = part.trim()
                            val eq = trimmed.indexOf('=')
                            if (eq <= 0) continue
                            val name = trimmed.substring(0, eq).trim()
                            val value = trimmed.substring(eq + 1).trim()
                            if (name.isNotEmpty() && value.isNotEmpty()) {
                                merged.putIfAbsent(name, value)
                            }
                        }
                    }
                    merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
                }
                fromTikTokOrigins.isNotEmpty() -> fromTikTokOrigins
                else -> candidateCookie.takeIf { it.isNotEmpty() }
            }
        } else {
            candidate.cookie?.trim()?.takeIf { it.isNotEmpty() }
                ?: activeCookieManager?.let { cm ->
                    runCatching { cm.getCookie(candidate.url) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                }
        }

        val effectiveReferer = candidate.referer?.trim()?.takeIf { it.isNotEmpty() }
            ?: activeTab.url.trim().takeIf { !activeTab.isNewTabPage && it.isNotEmpty() }
            ?: target.sourcePageUrl
        val effectiveUserAgent = candidate.userAgent.trim().takeIf { it.isNotEmpty() }
            ?: tabUserAgentByTab[activeTab.tabId]
            ?: BrowserUserAgentProvider.getUserAgent(context, activeTab.isDesktopMode)

        viewModel.closeDetectedSheet()
        currentOnReAuthCaptured(
            candidate.url,
            effectiveCookie,
            effectiveReferer,
            effectiveUserAgent
        )
    }
    val documentStartAntiPopunderController = remember {
        AntiPopunderScript.createWebViewDocumentStartController()
    }
    val lastExecutedLoadCommandId = remember { mutableLongStateOf(-1L) }
    val thumbnailCaptureScope = rememberCoroutineScope()
    val pendingThumbnailJobs = remember { HashMap<String, Job>() }

    fun cancelPendingThumbnailCapture(tabId: String) {
        pendingThumbnailJobs.remove(tabId)?.cancel()
    }

    fun captureTabThumbnail(tab: BrowserTabState) {
        if (tab.isNewTabPage || tab.isRendererCrashed || tab.pageError != null) return
        val webView = webViewsByTabId[tab.tabId] ?: return
        val snapshot = TabPreviewCache.captureWebViewThumbnail(webView) ?: return
        viewModel.tabPreviewCache.putThumbnail(
            tabId = tab.tabId,
            bitmap = snapshot,
            isPrivate = tab.isPrivate
        )
    }

    fun scheduleDebouncedThumbnailCapture(tabId: String, webView: WebView) {
        cancelPendingThumbnailCapture(tabId)
        val job = thumbnailCaptureScope.launch {
            delay(TAB_THUMBNAIL_CAPTURE_DEBOUNCE_MS)
            pendingThumbnailJobs.remove(tabId)
            val tab = viewModel.uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return@launch
            if (tab.isNewTabPage || tab.isRendererCrashed || tab.pageError != null) return@launch
            if (webViewsByTabId[tabId] !== webView) return@launch
            val snapshot = TabPreviewCache.captureWebViewThumbnail(webView) ?: return@launch
            viewModel.tabPreviewCache.putThumbnail(
                tabId = tabId,
                bitmap = snapshot,
                isPrivate = tab.isPrivate
            )
        }
        pendingThumbnailJobs[tabId] = job
    }

    fun openTabSwitcherWithCapture() {
        captureTabThumbnail(activeTab)
        viewModel.openTabSwitcher()
    }

    fun syncDocumentStartAntiPopunder(tabId: String, webView: WebView?, targetUrl: String?) {
        if (webView == null) return
        val effectiveUrl = targetUrl?.takeIf { it.isNotBlank() }
            ?: webView.url?.takeIf { it.isNotBlank() }
            ?: viewModel.pageUrlSnapshot(tabId)
        val shouldAttach = viewModel.isAdBlockerEffectiveForTab(tabId, effectiveUrl) &&
            !AntiPopunderScript.isTrustedSearchOrCaptchaUrl(effectiveUrl)
        documentStartAntiPopunderController.syncTab(
            tabId = tabId,
            target = webView,
            shouldAttach = shouldAttach
        )
    }

    fun syncAllDocumentStartAntiPopunder() {
        for (tab in uiState.tabs) {
            val wv = webViewsByTabId[tab.tabId] ?: continue
            syncDocumentStartAntiPopunder(tab.tabId, wv, tab.url)
        }
    }

    // Focused Address Overlay state
    var isAddressOverlayOpen by remember { mutableStateOf(false) }

    // Find in Page state
    var isFindInPageVisible by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var findActiveMatchIndex by remember { mutableIntStateOf(0) }
    var findTotalMatches by remember { mutableIntStateOf(0) }

    // Long-Press HitTest Context BottomSheet state
    var hitTestTarget by remember { mutableStateOf<BrowserHitTestTarget?>(null) }

    // HTML5 Fullscreen Video state
    var fullscreenCustomView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    var fullscreenTabId by remember { mutableStateOf<String?>(null) }
    var savedOrientation by remember { mutableIntStateOf(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) }

    fun restoreNormalSystemUi() {
        activity?.let { act ->
            val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
            controller.show(WindowInsetsCompat.Type.systemBars())
            act.requestedOrientation = savedOrientation
        }
    }

    fun exitFullscreenVideo(notifyCallback: Boolean = true) {
        val viewToDetach = fullscreenCustomView
        val cb = fullscreenCallback
        fullscreenCustomView = null
        fullscreenCallback = null
        fullscreenTabId = null
        viewModel.setFullscreenVideo(false)

        if (viewToDetach != null) {
            (viewToDetach.parent as? ViewGroup)?.removeView(viewToDetach)
        }
        if (notifyCallback) {
            runCatching { cb?.onCustomViewHidden() }
        }
        restoreNormalSystemUi()
    }

    fun enterFullscreenVideo(tabId: String, view: View, callback: WebChromeClient.CustomViewCallback?) {
        if (fullscreenCustomView != null) {
            runCatching { callback?.onCustomViewHidden() }
            return
        }
        (view.parent as? ViewGroup)?.removeView(view)
        activity?.let { act ->
            savedOrientation = act.requestedOrientation
            val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        fullscreenTabId = tabId
        fullscreenCustomView = view
        fullscreenCallback = callback
        viewModel.setFullscreenVideo(true)
    }

    fun syncWebViewPauseResume(forcePauseAll: Boolean = false) {
        val isActivityResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val shouldResumeActive = !forcePauseAll &&
            isActivityResumed &&
            currentIsVisible &&
            !currentIsNewTabPage &&
            !currentIsRendererCrashed
        val activeId = currentActiveTabId
        var pausedNormalWebView = false
        for ((id, wv) in webViewsByTabId) {
            if (shouldResumeActive && id == activeId) {
                runCatching { wv.onResume() }
            } else {
                runCatching { wv.onPause() }
                if (webViewIsPrivateByTab[id] == false) {
                    pausedNormalWebView = true
                }
            }
        }
        if (pausedNormalWebView) {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    fun cleanupPrivateProfileSession() {
        // 1. Detach & destroy all private WebViews before deleting their Multi-Profile
        val privateTabIds = webViewIsPrivateByTab.filterValues { it }.keys.toList()
        for (pid in privateTabIds) {
            cancelPendingThumbnailCapture(pid)
            webViewIsPrivateByTab.remove(pid)
            appliedDesktopModeByTab.remove(pid)
            appliedJsEnabledByTab.remove(pid)
            appliedWebDarkModeByTab.remove(pid)
            appliedTextZoomByTab.remove(pid)
            tabUserAgentByTab.remove(pid)
            temporarilyAllowedUrlByTab.remove(pid)
            documentStartAntiPopunderController.detachTab(pid)
            webViewsByTabId.remove(pid)?.let { wv ->
                destroyWebViewSafely(wv)
            }
        }
        viewModel.tabPreviewCache.clearPrivateTabs(privateTabIds)

        // 2. Wipe only the isolated private profile (NEVER touch default CookieManager/normal tabs)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching {
                val store = ProfileStore.getInstance()
                store.getProfile(BrowserViewModel.PRIVATE_PROFILE_NAME)?.let { profile ->
                    runCatching {
                        profile.cookieManager.removeAllCookies(null)
                        profile.cookieManager.flush()
                    }
                    runCatching {
                        profile.webStorage.deleteAllData()
                    }
                }
                store.deleteProfile(BrowserViewModel.PRIVATE_PROFILE_NAME)
            }.onFailure { e ->
                AppLog.w(DEBUG_TAG, "Private profile cleanup warning: ${e.message}")
            }
            AppLog.d(DEBUG_TAG, "Private Multi-Profile cleared without affecting normal tabs")
        }
    }

    fun closeFindInPage() {
        val activeWv = webViewsByTabId[activeTab.tabId]
        activeWv?.clearMatches()
        activeWv?.setFindListener(null)
        isFindInPageVisible = false
        findQuery = ""
        findActiveMatchIndex = 0
        findTotalMatches = 0
    }

    // Lifecycle observer: pause all WebViews on ON_PAUSE; resume only active visible WebView on ON_RESUME
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> syncWebViewPauseResume(forcePauseAll = true)
                Lifecycle.Event.ON_RESUME -> syncWebViewPauseResume(forcePauseAll = false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Initialize feature-guarded ServiceWorkerControllerCompat and WebView DoH proxy once for Speed Browser
    LaunchedEffect(Unit) {
        SpeedBrowserServiceWorkerManager.ensureInitialized(context)
        val appInstance = context.applicationContext as? com.sdm.speeddownloadmanager.SpeedDownloadApp
        appInstance?.webViewDohProxyCoordinator?.syncNow()
    }

    // Sync document_start AntiPopunder ScriptHandlers whenever global AdBlock or site whitelist changes
    LaunchedEffect(uiState.isAdBlockerEnabled, uiState.whitelistedDomains) {
        syncAllDocumentStartAntiPopunder()
    }

    // Pause inactive WebViews when switching main tabs (Downloads/Settings) or switching browser tabs
    LaunchedEffect(isVisible, activeTab.tabId, activeTab.isNewTabPage, activeTab.isRendererCrashed) {
        syncWebViewPauseResume(forcePauseAll = !isVisible)
    }

    // Reset Find in Page when switching tabs or returning to New Tab page
    LaunchedEffect(activeTab.tabId, activeTab.isNewTabPage) {
        if (isFindInPageVisible) {
            closeFindInPage()
        }
    }

    // Clean up isolated Private Multi-Profile when all Private tabs close
    LaunchedEffect(uiState.privateSessionCleanupVersion) {
        if (uiState.privateSessionCleanupVersion > 0L) {
            cleanupPrivateProfileSession()
        }
    }

    // Handle snackbar events from BrowserViewModel (anti-queue + short auto-dismiss)
    LaunchedEffect(uiState.snackbarEvent?.id) {
        val event = uiState.snackbarEvent ?: return@LaunchedEffect
        browserSnackbarHostState.currentSnackbarData?.dismiss()

        val autoDismissMs = if (event.isAdBlockNotice) {
            AD_BLOCK_SNACKBAR_DURATION_MS
        } else {
            DEFAULT_SNACKBAR_DURATION_MS
        }
        val dismissJob = launch {
            delay(autoDismissMs)
            browserSnackbarHostState.currentSnackbarData?.dismiss()
        }
        val result = try {
            browserSnackbarHostState.showSnackbar(
                message = event.message,
                actionLabel = event.actionLabel,
                duration = SnackbarDuration.Indefinite
            )
        } finally {
            dismissJob.cancel()
        }
        viewModel.consumeSnackbar(event.id)
        if (result == SnackbarResult.ActionPerformed) {
            if (event.isUndoCloseTabAction) {
                viewModel.reopenLastClosedTab()
            } else if (!event.actionUrl.isNullOrBlank()) {
                viewModel.navigateActiveTab(event.actionUrl, bypassAdBlockOnce = true)
            }
        }
    }

    // Stop WebView immediately whenever the per-tab ISP blackhole watchdog expires
    LaunchedEffect(viewModel) {
        viewModel.stopLoadingTabEvents.collect { timedOutTabId ->
            webViewsByTabId[timedOutTabId]?.stopLoading()
        }
    }

    // Exit fullscreen automatically if user switches browser tabs or leaves Browser tab
    LaunchedEffect(activeTab.tabId, isVisible) {
        if (fullscreenCustomView != null && (!isVisible || fullscreenTabId != activeTab.tabId)) {
            exitFullscreenVideo(notifyCallback = true)
        }
    }

    fun returnActiveTabToNewTab() {
        if (fullscreenCustomView != null) {
            exitFullscreenVideo(notifyCallback = true)
        }
        webViewsByTabId[activeTab.tabId]?.stopLoading()
        viewModel.returnToNewTab()
    }

    // Back button precedence:
    // 1. Exit Fullscreen Video
    // 2. Dismiss Focused Address Overlay or Find in Page
    // 3. Navigate back in WebView if possible
    // 4. Return to New Tab page so Main NavigationBar reappears (never exit app directly from web page)
    val shouldHandleBrowserBack = isVisible && (
        fullscreenCustomView != null ||
            isAddressOverlayOpen ||
            isFindInPageVisible ||
            !activeTab.isNewTabPage
        )
    BackHandler(enabled = shouldHandleBrowserBack) {
        when {
            fullscreenCustomView != null -> exitFullscreenVideo(notifyCallback = true)
            isAddressOverlayOpen -> isAddressOverlayOpen = false
            isFindInPageVisible -> closeFindInPage()
            !activeTab.isNewTabPage && !activeTab.isRendererCrashed && activeTab.canGoBack -> {
                if (activeTab.pageError != null) {
                    viewModel.clearTabErrorForBackNavigation(activeTab.tabId)
                }
                webViewsByTabId[activeTab.tabId]?.goBack()
            }
            !activeTab.isNewTabPage -> {
                returnActiveTabToNewTab()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (fullscreenCustomView != null) {
                exitFullscreenVideo(notifyCallback = true)
            }
            val hadNormalWebView = webViewIsPrivateByTab.values.any { !it }
            val hadPrivateWebView = webViewIsPrivateByTab.values.any { it }
            val allWebViews = webViewsByTabId.values.toList()
            val allTempPopups = activeTempPopups.toList()
            pendingThumbnailJobs.values.forEach { it.cancel() }
            pendingThumbnailJobs.clear()
            webViewsByTabId.clear()
            savedWebViewStateByTab.clear()
            webViewLastUsedByTab.clear()
            activeTempPopups.clear()
            webViewIsPrivateByTab.clear()
            appliedDesktopModeByTab.clear()
            appliedJsEnabledByTab.clear()
            appliedWebDarkModeByTab.clear()
            appliedTextZoomByTab.clear()
            tabUserAgentByTab.clear()
            temporarilyAllowedUrlByTab.clear()
            documentStartAntiPopunderController.detachAll()
            allTempPopups.forEach { destroyWebViewSafely(it) }
            allWebViews.forEach { destroyWebViewSafely(it) }
            if (hadNormalWebView) {
                runCatching { CookieManager.getInstance().flush() }
            }
            if (hadPrivateWebView && isMultiProfileSupported) {
                cleanupPrivateProfileSession()
            }
        }
    }

    fun buildDownloadRequestForUrl(
        targetUrl: String,
        suggestedName: String? = null,
        sourceLabel: String
    ): PrefilledDownloadRequest {
        val activeWv = webViewsByTabId[activeTab.tabId]
        val cookie = getCookieForTabUi(targetUrl, activeTab.isPrivate)
        val referer = activeWv?.url ?: activeTab.url.takeIf { it.isNotBlank() }
        val userAgent = activeWv?.settings?.userAgentString?.trim()?.takeIf { it.isNotEmpty() }
            ?: tabUserAgentByTab[activeTab.tabId]
            ?: BrowserUserAgentProvider.getUserAgent(context, activeTab.isDesktopMode)
        val pageUrl = activeTab.url.takeIf { !activeTab.isNewTabPage && it.isNotBlank() }
        return PrefilledDownloadRequest(
            url = targetUrl,
            suggestedFileName = suggestedName,
            cookie = cookie,
            referer = referer,
            userAgent = userAgent,
            sourceLabel = sourceLabel,
            sourcePageUrl = pageUrl
        )
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 1. Clean Top Address Bar (hidden during fullscreen video)
                val isActiveTabExtractorPlatform = remember(
                    activeTab.url,
                    activeTab.isNewTabPage,
                    reAuthTarget
                ) {
                    !activeTab.isNewTabPage &&
                        reAuthTarget == null &&
                        ExtractorUrlRouter.classifyUrl(activeTab.url) == UrlRoute.EXTRACTOR_PLATFORM
                }

                fun openExtractorForActiveTab() {
                    val pageUrl = activeTab.url.trim()
                    if (pageUrl.isEmpty()) return
                    val headers = LinkedHashMap<String, String>()
                    val ua = tabUserAgentByTab[activeTab.tabId]
                        ?: BrowserUserAgentProvider.getMobileUserAgent(context)
                    if (ua.isNotBlank()) {
                        headers["User-Agent"] = ua
                    }
                    headers["Referer"] = pageUrl
                    val cookieString = runCatching {
                        if (activeTab.isPrivate &&
                            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
                        ) {
                            ProfileStore.getInstance()
                                .getProfile(BrowserViewModel.PRIVATE_PROFILE_NAME)
                                ?.cookieManager
                                ?.getCookie(pageUrl)
                        } else {
                            CookieManager.getInstance().getCookie(pageUrl)
                        }
                    }.getOrNull()
                    if (!cookieString.isNullOrBlank()) {
                        headers["Cookie"] = cookieString
                    }
                    onOpenVideoExtractor(pageUrl, headers)
                }

                val toolbarAtBottom = uiState.browserToolbarAtBottom

                @Composable
                fun RenderAddressBar(atBottom: Boolean) {
                    BrowserTopAddressBar(
                        url = activeTab.url,
                        isNewTabPage = activeTab.isNewTabPage,
                        isPrivate = activeTab.isPrivate,
                        isLoading = activeTab.isLoading,
                        progress = activeTab.progress,
                        isAdBlockerEnabled = uiState.isAdBlockerEnabled,
                        isCurrentSiteWhitelisted = uiState.isCurrentSiteWhitelisted,
                        blockedAdsCount = activeTab.blockedAdsCount,
                        detectedMediaCount = activeTab.detectedLinks.size,
                        tabCount = uiState.tabs.size,
                        searchEngine = uiState.browserSearchEngine,
                        customSearchEngineUrl = uiState.customSearchEngineUrl,
                        isExtractorPlatform = isActiveTabExtractorPlatform,
                        isAtBottom = atBottom,
                        bottomInsetPadding = bottomNavOverlayPadding,
                        onSelectSearchEngine = viewModel::selectSearchEngine,
                        onOpenSearchSettings = onOpenSearchSettings,
                        onSwipeTab = { direction ->
                            captureTabThumbnail(activeTab)
                            viewModel.switchToNeighborTab(direction)
                        },
                        onAddressBarClick = { isAddressOverlayOpen = true },
                        onShieldClick = viewModel::openSiteShield,
                        onReloadOrStopClick = {
                            val activeWv = webViewsByTabId[activeTab.tabId]
                            when {
                                activeTab.isRendererCrashed -> {
                                    viewModel.recoverCrashedTab(activeTab.tabId)
                                }
                                activeTab.isLoading -> {
                                    activeWv?.stopLoading()
                                    viewModel.onStopLoading(activeTab.tabId)
                                }
                                activeTab.pageError != null -> {
                                    viewModel.retryTabError(activeTab.tabId)
                                }
                                !activeTab.isNewTabPage -> {
                                    viewModel.onReloadStarted(activeTab.tabId)
                                    activeWv?.reload()
                                }
                            }
                        },
                        onMediaGrabberClick = {
                            if (isActiveTabExtractorPlatform) {
                                openExtractorForActiveTab()
                            } else {
                                viewModel.openDetectedSheet()
                            }
                        },
                        onOpenTabSwitcher = ::openTabSwitcherWithCapture,
                        onOpenGridMenu = viewModel::openGridMenu
                    )
                }

                @Composable
                fun RenderFindInPageBar() {
                    AnimatedVisibility(
                        visible = isFindInPageVisible && !activeTab.isNewTabPage && fullscreenCustomView == null,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        FindInPageBar(
                            query = findQuery,
                            activeMatchIndex = findActiveMatchIndex,
                            totalMatches = findTotalMatches,
                            onQueryChange = { newQuery ->
                                findQuery = newQuery
                                val activeWv = webViewsByTabId[activeTab.tabId]
                                if (activeWv != null) {
                                    if (newQuery.isEmpty()) {
                                        activeWv.clearMatches()
                                        findActiveMatchIndex = 0
                                        findTotalMatches = 0
                                    } else {
                                        activeWv.setFindListener { activeOrdinal, numberOfMatches, _ ->
                                            findActiveMatchIndex = activeOrdinal
                                            findTotalMatches = numberOfMatches
                                        }
                                        activeWv.findAllAsync(newQuery)
                                    }
                                }
                            },
                            onFindPrev = { webViewsByTabId[activeTab.tabId]?.findNext(false) },
                            onFindNext = { webViewsByTabId[activeTab.tabId]?.findNext(true) },
                            onClose = { closeFindInPage() }
                        )
                    }
                }

                if (fullscreenCustomView == null) {
                    if (!toolbarAtBottom) {
                        RenderAddressBar(atBottom = false)
                    } else {
                        Spacer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .statusBarsPadding()
                        )
                    }
                }

                // 2. Smart Re-Auth Mode Banner
                AnimatedVisibility(
                    visible = reAuthTarget != null && fullscreenCustomView == null,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    reAuthTarget?.let { target ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = SdmTheme.colors.warningContainer
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoFixHigh,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = SdmTheme.colors.onWarningContainer
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.reauth_banner_title, target.fileName),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SdmTheme.colors.onWarningContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = stringResource(R.string.reauth_banner_subtitle),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SdmTheme.colors.onWarningContainer.copy(alpha = 0.9f)
                                    )
                                }
                                TextButton(
                                    onClick = onCancelReAuth,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_cancel),
                                        color = SdmTheme.colors.onWarningContainer
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Find in Page Bar (above WebView when toolbar is at top)
                if (!toolbarAtBottom) {
                    RenderFindInPageBar()
                }

                // 4. Main WebView / Speed Dial Viewport
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .imePadding()
                ) {
                    val canPullToRefresh = !activeTab.isNewTabPage &&
                        !activeTab.isRendererCrashed &&
                        activeTab.pageError == null &&
                        fullscreenCustomView == null &&
                        !activeTab.isLoading
                    val latestCanPullToRefresh by rememberUpdatedState(canPullToRefresh)
                    val latestActiveTabIdForPull by rememberUpdatedState(activeTab.tabId)

                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { viewContext ->
                            PullToRefreshWebViewContainer(
                                context = viewContext,
                                isPullEnabled = { latestCanPullToRefresh },
                                activeWebViewProvider = { webViewsByTabId[latestActiveTabIdForPull] },
                                onPullProgress = { progress, ready ->
                                    pullRefreshProgress = progress
                                    pullRefreshReady = ready
                                },
                                onRefreshTriggered = {
                                    val tabId = latestActiveTabIdForPull
                                    val wv = webViewsByTabId[tabId]
                                    if (wv != null) {
                                        viewModel.onReloadStarted(tabId)
                                        wv.reload()
                                    }
                                }
                            ).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            }
                        },
                        update = { container ->
                            val pendingCommandTabId = uiState.pendingLoadCommand?.tabId
                            val activeTabIds = HashSet<String>(uiState.tabs.size)
                            val newTabPageIds = HashSet<String>()
                            val crashedTabIds = HashSet<String>()
                            for (tab in uiState.tabs) {
                                activeTabIds.add(tab.tabId)
                                if (tab.tabId != pendingCommandTabId) {
                                    if (tab.isNewTabPage) newTabPageIds.add(tab.tabId)
                                    if (tab.isRendererCrashed) crashedTabIds.add(tab.tabId)
                                }
                            }

                            val removedIds = webViewsByTabId.keys.filter {
                                it !in activeTabIds || it in newTabPageIds || it in crashedTabIds
                            }
                            if (fullscreenCustomView != null && fullscreenTabId in removedIds) {
                                container.post { exitFullscreenVideo(notifyCallback = true) }
                            }
                            for (removedId in removedIds) {
                                cancelPendingThumbnailCapture(removedId)
                                val removedWebView = webViewsByTabId.remove(removedId)
                                savedWebViewStateByTab.remove(removedId)
                                webViewLastUsedByTab.remove(removedId)
                                webViewIsPrivateByTab.remove(removedId)
                                appliedDesktopModeByTab.remove(removedId)
                                appliedJsEnabledByTab.remove(removedId)
                                appliedWebDarkModeByTab.remove(removedId)
                                appliedTextZoomByTab.remove(removedId)
                                tabUserAgentByTab.remove(removedId)
                                temporarilyAllowedUrlByTab.remove(removedId)
                                documentStartAntiPopunderController.detachTab(removedId)
                                if (removedWebView != null) {
                                    container.removeView(removedWebView)
                                    destroyWebViewSafely(removedWebView)
                                }
                            }
                            // Drop saved bundles for closed tabs that had already been evicted
                            savedWebViewStateByTab.keys.retainAll(activeTabIds)
                            webViewLastUsedByTab.keys.retainAll(activeTabIds)

                            fun evictLeastRecentlyUsedWebViews(protectedTabId: String) {
                                while (webViewsByTabId.size > MAX_LIVE_WEBVIEWS) {
                                    val victimId = webViewsByTabId.keys
                                        .filter { it != protectedTabId && it != activeTab.tabId && it != fullscreenTabId }
                                        .minByOrNull { webViewLastUsedByTab[it] ?: 0L }
                                        ?: break
                                    cancelPendingThumbnailCapture(victimId)
                                    val victimWv = webViewsByTabId.remove(victimId) ?: break
                                    val victimIsPrivate = webViewIsPrivateByTab.remove(victimId) ?: false
                                    if (!victimIsPrivate) {
                                        val saved = android.os.Bundle()
                                        if (runCatching { victimWv.saveState(saved) != null }.getOrDefault(false)) {
                                            savedWebViewStateByTab[victimId] = saved
                                        }
                                    }
                                    appliedDesktopModeByTab.remove(victimId)
                                    appliedJsEnabledByTab.remove(victimId)
                                    appliedWebDarkModeByTab.remove(victimId)
                                    appliedTextZoomByTab.remove(victimId)
                                    tabUserAgentByTab.remove(victimId)
                                    temporarilyAllowedUrlByTab.remove(victimId)
                                    documentStartAntiPopunderController.detachTab(victimId)
                                    container.removeView(victimWv)
                                    destroyWebViewSafely(victimWv)
                                }
                            }

                            fun getOrCreateWebView(tab: BrowserTabState): WebView {
                                webViewLastUsedByTab[tab.tabId] = android.os.SystemClock.elapsedRealtime()
                                val existing = webViewsByTabId[tab.tabId]
                                if (existing != null) return existing

                                val created = createConfiguredWebView(
                                    context = container.context,
                                    tabId = tab.tabId,
                                    isDesktopMode = tab.isDesktopMode,
                                    isPrivate = tab.isPrivate,
                                    isWebDarkModeProvider = { currentWebDarkMode },
                                    viewModel = viewModel,
                                    tabUserAgentByTab = tabUserAgentByTab,
                                    temporarilyAllowedUrlByTab = temporarilyAllowedUrlByTab,
                                    documentStartAntiPopunderController = documentStartAntiPopunderController,
                                    activeTempPopups = activeTempPopups,
                                    onDownloadIntercepted = { req ->
                                        if (currentReAuthTarget != null) {
                                            currentOnReAuthCaptured(
                                                req.url,
                                                req.cookie,
                                                req.referer,
                                                req.userAgent
                                            )
                                        } else {
                                            currentOnRequestDownload(req)
                                        }
                                    },
                                    onLongPressHitTest = { target ->
                                        hitTestTarget = target
                                    },
                                    onShowFullscreen = { customView, callback ->
                                        enterFullscreenVideo(tab.tabId, customView, callback)
                                    },
                                    onHideFullscreen = {
                                        exitFullscreenVideo(notifyCallback = false)
                                    },
                                    onPageFinishedForThumbnail = { finishedTabId, finishedWebView ->
                                        scheduleDebouncedThumbnailCapture(finishedTabId, finishedWebView)
                                    },
                                    onFaviconReceived = { favTabId, icon ->
                                        val scaled = TabPreviewCache.downscaleFavicon(icon)
                                        if (scaled != null) {
                                            viewModel.tabPreviewCache.putFavicon(
                                                tabId = favTabId,
                                                bitmap = scaled,
                                                isPrivate = tab.isPrivate
                                            )
                                        }
                                    },
                                    onRenderProcessCrashed = { crashedTabId, crashedView ->
                                        cancelPendingThumbnailCapture(crashedTabId)
                                        if (fullscreenCustomView != null &&
                                            (fullscreenTabId == null || fullscreenTabId == crashedTabId)
                                        ) {
                                            exitFullscreenVideo(notifyCallback = false)
                                        }
                                        webViewsByTabId.remove(crashedTabId)
                                        savedWebViewStateByTab.remove(crashedTabId)
                                        webViewLastUsedByTab.remove(crashedTabId)
                                        webViewIsPrivateByTab.remove(crashedTabId)
                                        appliedDesktopModeByTab.remove(crashedTabId)
                                        appliedJsEnabledByTab.remove(crashedTabId)
                                        appliedWebDarkModeByTab.remove(crashedTabId)
                                        appliedTextZoomByTab.remove(crashedTabId)
                                        tabUserAgentByTab.remove(crashedTabId)
                                        temporarilyAllowedUrlByTab.remove(crashedTabId)
                                        documentStartAntiPopunderController.detachTab(crashedTabId)
                                        crashedView?.let { destroyWebViewSafely(it) }
                                        viewModel.onTabRenderProcessGone(crashedTabId)
                                    }
                                )
                                webViewsByTabId[tab.tabId] = created
                                webViewIsPrivateByTab[tab.tabId] = tab.isPrivate
                                appliedDesktopModeByTab[tab.tabId] = tab.isDesktopMode
                                val initialJsEnabled = viewModel.isJavaScriptEnabledForUrl(tab.url)
                                created.settings.javaScriptEnabled = initialJsEnabled
                                appliedJsEnabledByTab[tab.tabId] = initialJsEnabled
                                appliedWebDarkModeByTab[tab.tabId] = uiState.isWebDarkModeEnabled
                                created.settings.textZoom = uiState.browserTextZoomPercent
                                appliedTextZoomByTab[tab.tabId] = uiState.browserTextZoomPercent
                                syncDocumentStartAntiPopunder(tab.tabId, created, tab.url)
                                applyWebDarkModeSettings(created, uiState.isWebDarkModeEnabled, injectCssNow = false)
                                container.addView(
                                    created,
                                    FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                )
                                if (!tab.isPrivate) {
                                    savedWebViewStateByTab.remove(tab.tabId)?.let { savedBundle ->
                                        runCatching { created.restoreState(savedBundle) }
                                    }
                                }
                                if (!isVisible || tab.tabId != activeTab.tabId || activeTab.isNewTabPage) {
                                    runCatching { created.onPause() }
                                }
                                evictLeastRecentlyUsedWebViews(protectedTabId = tab.tabId)
                                return created
                            }

                            if (!activeTab.isNewTabPage && !activeTab.isRendererCrashed) {
                                val activeWebView = getOrCreateWebView(activeTab)
                                val hasMatchingPendingCommand =
                                    uiState.pendingLoadCommand?.tabId == activeTab.tabId
                                if (activeWebView.url.isNullOrBlank() &&
                                    activeTab.url.isNotBlank() &&
                                    !hasMatchingPendingCommand
                                ) {
                                    val desiredJs = viewModel.isJavaScriptEnabledForUrl(activeTab.url)
                                    activeWebView.settings.javaScriptEnabled = desiredJs
                                    appliedJsEnabledByTab[activeTab.tabId] = desiredJs
                                    syncDocumentStartAntiPopunder(activeTab.tabId, activeWebView, activeTab.url)
                                    activeWebView.loadUrl(activeTab.url)
                                }
                            }

                            val pendingCommand = uiState.pendingLoadCommand
                            if (pendingCommand != null &&
                                lastExecutedLoadCommandId.longValue != pendingCommand.commandId
                            ) {
                                lastExecutedLoadCommandId.longValue = pendingCommand.commandId
                                val targetTab = uiState.tabs.firstOrNull { it.tabId == pendingCommand.tabId }
                                if (targetTab != null) {
                                    val targetWebView = getOrCreateWebView(targetTab)
                                    if (pendingCommand.bypassAdBlockOnce) {
                                        temporarilyAllowedUrlByTab[pendingCommand.tabId] = pendingCommand.url
                                    }
                                    val desiredJs = viewModel.isJavaScriptEnabledForUrl(pendingCommand.url)
                                    targetWebView.settings.javaScriptEnabled = desiredJs
                                    appliedJsEnabledByTab[pendingCommand.tabId] = desiredJs
                                    syncDocumentStartAntiPopunder(
                                        pendingCommand.tabId,
                                        targetWebView,
                                        pendingCommand.url
                                    )
                                    targetWebView.loadUrl(pendingCommand.url)
                                }
                                val cmdId = pendingCommand.commandId
                                container.post {
                                    viewModel.consumePendingLoadCommand(cmdId)
                                }
                            }

                            for (tab in uiState.tabs) {
                                val wv = webViewsByTabId[tab.tabId] ?: continue

                                val prevDesktop = appliedDesktopModeByTab[tab.tabId]
                                if (prevDesktop != null && prevDesktop != tab.isDesktopMode) {
                                    appliedDesktopModeByTab[tab.tabId] = tab.isDesktopMode
                                    tabUserAgentByTab[tab.tabId] = applyDesktopModeSettings(wv, tab.isDesktopMode)
                                    if (!tab.isNewTabPage && tab.url.isNotBlank()) {
                                        viewModel.onReloadStarted(tab.tabId)
                                        wv.reload()
                                    }
                                }

                                val desiredJs = viewModel.isJavaScriptEnabledForUrl(tab.url)
                                val prevJs = appliedJsEnabledByTab[tab.tabId]
                                if (prevJs != desiredJs) {
                                    appliedJsEnabledByTab[tab.tabId] = desiredJs
                                    wv.settings.javaScriptEnabled = desiredJs
                                }

                                val prevDarkWeb = appliedWebDarkModeByTab[tab.tabId]
                                if (prevDarkWeb != uiState.isWebDarkModeEnabled) {
                                    appliedWebDarkModeByTab[tab.tabId] = uiState.isWebDarkModeEnabled
                                    applyWebDarkModeSettings(
                                        webView = wv,
                                        enabled = uiState.isWebDarkModeEnabled,
                                        injectCssNow = !tab.isNewTabPage
                                    )
                                }

                                val desiredTextZoom = uiState.browserTextZoomPercent
                                val prevTextZoom = appliedTextZoomByTab[tab.tabId]
                                if (prevTextZoom != desiredTextZoom) {
                                    appliedTextZoomByTab[tab.tabId] = desiredTextZoom
                                    wv.settings.textZoom = desiredTextZoom
                                }
                            }

                            for ((id, wv) in webViewsByTabId) {
                                val shouldShow = keepWebViewVisible &&
                                    fullscreenCustomView == null &&
                                    id == activeTab.tabId &&
                                    !activeTab.isNewTabPage &&
                                    !activeTab.isRendererCrashed &&
                                    activeTab.pageError == null
                                val desiredVisibility = if (shouldShow) View.VISIBLE else View.GONE
                                if (wv.visibility != desiredVisibility) {
                                    wv.visibility = desiredVisibility
                                }
                            }
                        }
                    )

                    // Renderer Crash Recovery Overlay
                    if (!activeTab.isNewTabPage && activeTab.isRendererCrashed) {
                        RendererCrashedOverlay(
                            url = activeTab.url,
                            onReload = { viewModel.recoverCrashedTab(activeTab.tabId) },
                            onGoHome = { returnActiveTabToNewTab() }
                        )
                    }

                    // Per-Tab Network / SSL / Timeout / AdBlock Error Overlay
                    val activePageError = activeTab.pageError
                    if (!activeTab.isNewTabPage && !activeTab.isRendererCrashed && activePageError != null) {
                        BrowserPageErrorOverlay(
                            error = activePageError,
                            canGoBack = activeTab.canGoBack,
                            onRetry = { viewModel.retryTabError(activeTab.tabId) },
                            onGoBack = {
                                viewModel.clearTabErrorForBackNavigation(activeTab.tabId)
                                webViewsByTabId[activeTab.tabId]?.goBack()
                            }
                        )
                    }

                    // New Tab Speed Dial Page
                    if (activeTab.isNewTabPage) {
                        NewTabSpeedDialPage(
                            bookmarks = uiState.bookmarks,
                            isPrivate = activeTab.isPrivate,
                            isMultiProfileSupported = isMultiProfileSupported,
                            bottomNavOverlayPadding = bottomNavOverlayPadding,
                            onOpenUrl = { url -> viewModel.navigateActiveTab(url) },
                            onOpenBookmarks = { viewModel.openBookmarkHistorySheet(BookmarkHistoryTab.BOOKMARKS) },
                            onOpenHistory = { viewModel.openBookmarkHistorySheet(BookmarkHistoryTab.HISTORY) }
                        )
                    }

                    // Pull-to-Refresh visual indicator pill (only appears while dragging at scrollY == 0)
                    if (pullRefreshProgress > 0.05f && fullscreenCustomView == null && !activeTab.isNewTabPage) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 12.dp)
                                .graphicsLayer {
                                    alpha = pullRefreshProgress.coerceIn(0f, 1f)
                                    translationY = (pullRefreshProgress - 1f) * 24f
                                },
                            shape = RoundedCornerShape(24.dp),
                            color = if (pullRefreshReady) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            shadowElevation = 4.dp,
                            border = BorderStroke(
                                1.dp,
                                if (pullRefreshReady) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                } else {
                                    SdmTheme.dividerColor
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .graphicsLayer {
                                            rotationZ = pullRefreshProgress * 220f
                                        },
                                    tint = if (pullRefreshReady) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                Text(
                                    text = if (pullRefreshReady) {
                                        stringResource(R.string.browser_pull_to_refresh_release)
                                    } else {
                                        stringResource(R.string.browser_pull_to_refresh_pull)
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = if (pullRefreshReady) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }

                    // Snackbar host inside Browser viewport (sleek dark-friendly pill, non-glaring)
                    SnackbarHost(
                        hostState = browserSnackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .then(
                                if (activeTab.isNewTabPage && !toolbarAtBottom) {
                                    Modifier
                                        .navigationBarsPadding()
                                        .padding(bottom = bottomNavOverlayPadding)
                                } else {
                                    Modifier
                                }
                            )
                            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
                    ) { snackbarData ->
                        BrowserCompactSnackbar(
                            message = snackbarData.visuals.message,
                            actionLabel = snackbarData.visuals.actionLabel,
                            onActionClick = { snackbarData.performAction() }
                        )
                    }
                }

                // Bottom-positioned Find in Page + Address Bar (Firefox-style one-handed mode)
                if (toolbarAtBottom && fullscreenCustomView == null) {
                    RenderFindInPageBar()
                    RenderAddressBar(atBottom = true)
                }

                // 5. Thumb-Friendly Bottom Browser Toolbar (48.dp, 5 proportional 1DM+-style buttons)
                AnimatedVisibility(
                    visible = !activeTab.isNewTabPage && fullscreenCustomView == null,
                    enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut()
                ) {
                    BrowserBottomToolbar(
                        canGoBack = activeTab.canGoBack,
                        canGoForward = activeTab.canGoForward,
                        activeDownloadsCount = activeDownloadsCount,
                        tabCount = uiState.tabs.size,
                        isPrivateTab = activeTab.isPrivate,
                        onBackClick = {
                            if (activeTab.pageError != null) {
                                viewModel.clearTabErrorForBackNavigation(activeTab.tabId)
                            }
                            webViewsByTabId[activeTab.tabId]?.goBack()
                        },
                        onBackLongClick = { returnActiveTabToNewTab() },
                        onForwardClick = { webViewsByTabId[activeTab.tabId]?.goForward() },
                        onDownloadsClick = onOpenDownloadsTab,
                        onTabsClick = ::openTabSwitcherWithCapture,
                        onMenuClick = viewModel::openGridMenu
                    )
                }
            }

            // Focused Address Overlay (Auto-Select All, Paste & Go, Copy, Share, Smart Omnibox)
            if (isVisible && isAddressOverlayOpen && fullscreenCustomView == null) {
                FocusedAddressOverlay(
                    initialUrl = if (activeTab.isNewTabPage) "" else activeTab.url,
                    isPrivate = activeTab.isPrivate,
                    bookmarks = uiState.bookmarks,
                    history = uiState.history,
                    liveSearchSuggestions = uiState.liveSearchSuggestions,
                    searchEngine = uiState.browserSearchEngine,
                    customSearchEngineUrl = uiState.customSearchEngineUrl,
                    onSelectSearchEngine = viewModel::selectSearchEngine,
                    onOpenSearchSettings = {
                        viewModel.clearLiveSuggestions()
                        isAddressOverlayOpen = false
                        onOpenSearchSettings()
                    },
                    onQueryChanged = { queryText ->
                        viewModel.updateOmniboxQuery(queryText, activeTab.isPrivate)
                    },
                    onSubmit = { rawInput ->
                        viewModel.clearLiveSuggestions()
                        isAddressOverlayOpen = false
                        viewModel.navigateActiveTab(rawInput)
                    },
                    onCopyUrl = { urlToCopy ->
                        copyTextToClipboard(context, "URL", urlToCopy)
                        viewModel.showSnackbar(resources.getString(R.string.browser_url_copied))
                    },
                    onShareUrl = { urlToShare ->
                        sharePageUrl(context, urlToShare, activeTab.title)
                    },
                    onDeleteHistoryItem = viewModel::deleteHistoryItem,
                    onDismiss = {
                        viewModel.clearLiveSuggestions()
                        isAddressOverlayOpen = false
                    }
                )
            }

            // HTML5 Fullscreen Video Overlay + Semi-Transparent Media Grabber Pill
            fullscreenCustomView?.let { customView ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            FrameLayout(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                (customView.parent as? ViewGroup)?.removeView(customView)
                                addView(
                                    customView,
                                    FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                )
                            }
                        },
                        onRelease = { container ->
                            container.removeAllViews()
                        }
                    )

                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val detectedCount = activeTab.detectedLinks.size
                        if (detectedCount > 0) {
                            Surface(
                                onClick = viewModel::openDetectedSheet,
                                shape = RoundedCornerShape(999.dp),
                                color = Color.Black.copy(alpha = 0.62f),
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.browser_fullscreen_media_pill,
                                            detectedCount
                                        ),
                                        style = MaterialTheme.typography.labelMedium.tabular(),
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = { exitFullscreenVideo(notifyCallback = true) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color.Black.copy(alpha = 0.55f),
                                modifier = Modifier.size(34.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.cd_browser_exit_fullscreen),
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Full-Screen 2-Column Visual Tab Switcher Overlay
            AnimatedVisibility(
                visible = isVisible && uiState.isTabSwitcherVisible,
                enter = fadeIn(animationSpec = tween(durationMillis = 200)) +
                    scaleIn(initialScale = 0.96f, animationSpec = tween(durationMillis = 200)),
                exit = fadeOut(animationSpec = tween(durationMillis = 180)) +
                    scaleOut(targetScale = 0.96f, animationSpec = tween(durationMillis = 180))
            ) {
                BrowserTabSwitcherOverlay(
                    tabs = uiState.tabs,
                    activeTabId = uiState.activeTabId,
                    previewCache = viewModel.tabPreviewCache,
                    initialShowPrivate = activeTab.isPrivate,
                    onSelectTab = { targetTabId ->
                        if (targetTabId != activeTab.tabId) {
                            captureTabThumbnail(activeTab)
                        }
                        viewModel.selectTab(targetTabId)
                    },
                    onCloseTab = { tabIdToClose ->
                        if (fullscreenCustomView != null) {
                            exitFullscreenVideo(notifyCallback = true)
                        }
                        viewModel.closeTab(tabIdToClose)
                    },
                    onCreateNewTab = { isPrivate ->
                        captureTabThumbnail(activeTab)
                        viewModel.createNewTab(isPrivate = isPrivate)
                    },
                    onCloseAllTabsInSegment = { onlyPrivate ->
                        if (fullscreenCustomView != null) {
                            exitFullscreenVideo(notifyCallback = true)
                        }
                        viewModel.closeAllTabs(onlyPrivate = onlyPrivate)
                    },
                    onReorderTab = viewModel::reorderTab,
                    canUndoCloseTab = uiState.canUndoCloseTab,
                    onReopenLastClosedTab = viewModel::reopenLastClosedTab,
                    onDismiss = viewModel::closeTabSwitcher
                )
            }
        }
    }

    // Detected Media Grabber BottomSheet
    if (isVisible && uiState.isDetectedSheetVisible) {
        val isSheetPlatformUrl = !activeTab.isNewTabPage &&
            reAuthTarget == null &&
            ExtractorUrlRouter.classifyUrl(activeTab.url) == UrlRoute.EXTRACTOR_PLATFORM
        val canTryExtractCurrentPage = !activeTab.isNewTabPage &&
            reAuthTarget == null &&
            isValidHttpUrl(activeTab.url)
        val launchExtractorForCurrentPage: () -> Unit = {
            viewModel.closeDetectedSheet()
            val pageUrl = activeTab.url.trim()
            val headers = LinkedHashMap<String, String>()
            val ua = tabUserAgentByTab[activeTab.tabId]
                ?: BrowserUserAgentProvider.getMobileUserAgent(context)
            if (ua.isNotBlank()) headers["User-Agent"] = ua
            headers["Referer"] = pageUrl
            val cookieString = runCatching {
                if (activeTab.isPrivate &&
                    WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
                ) {
                    ProfileStore.getInstance()
                        .getProfile(BrowserViewModel.PRIVATE_PROFILE_NAME)
                        ?.cookieManager
                        ?.getCookie(pageUrl)
                } else {
                    CookieManager.getInstance().getCookie(pageUrl)
                }
            }.getOrNull()
            if (!cookieString.isNullOrBlank()) headers["Cookie"] = cookieString
            onOpenVideoExtractor(pageUrl, headers)
        }
        DetectedMediaBottomSheet(
            items = activeTab.detectedLinks,
            isReAuthMode = reAuthTarget != null,
            extractorPlatformUrl = if (isSheetPlatformUrl) activeTab.url else null,
            onExtractPageVideo = if (isSheetPlatformUrl) launchExtractorForCurrentPage else null,
            onTryExtractPage = if (canTryExtractCurrentPage) launchExtractorForCurrentPage else null,
            onDismiss = viewModel::closeDetectedSheet,
            onDownloadItem = { mediaItem ->
                viewModel.closeDetectedSheet()
                if (reAuthTarget != null) {
                    onReAuthCaptured(
                        mediaItem.url,
                        mediaItem.cookie,
                        mediaItem.referer,
                        mediaItem.userAgent
                    )
                } else {
                    val pageUrl = activeTab.url.takeIf { !activeTab.isNewTabPage && it.isNotBlank() }
                    onRequestDownload(
                        PrefilledDownloadRequest(
                            url = mediaItem.url,
                            suggestedFileName = mediaItem.downloadFileName,
                            cookie = mediaItem.cookie,
                            referer = mediaItem.referer,
                            userAgent = mediaItem.userAgent,
                            customHeadersJson = mediaItem.toCustomHeadersJson(),
                            sourceLabel = resources.getString(
                                R.string.source_browser_sniffer,
                                mediaItem.extension.uppercase(Locale.US)
                            ),
                            sourcePageUrl = pageUrl,
                            detectedType = mediaItem.detectedType
                        )
                    )
                }
            },
            onDownloadSubtitleAsSrt = { subtitleItem ->
                viewModel.closeDetectedSheet()
                onDownloadSubtitleAsSrt(subtitleItem)
            },
            onDownloadBatch = { selectedItems ->
                viewModel.closeDetectedSheet()
                val pageUrl = activeTab.url.takeIf { !activeTab.isNewTabPage && it.isNotBlank() }
                val requests = selectedItems.map { mediaItem ->
                    PrefilledDownloadRequest(
                        url = mediaItem.url,
                        suggestedFileName = mediaItem.downloadFileName,
                        cookie = mediaItem.cookie,
                        referer = mediaItem.referer,
                        userAgent = mediaItem.userAgent,
                        customHeadersJson = mediaItem.toCustomHeadersJson(),
                        sourceLabel = resources.getString(
                            R.string.source_browser_sniffer,
                            mediaItem.extension.uppercase(Locale.US)
                        ),
                        sourcePageUrl = pageUrl,
                        detectedType = mediaItem.detectedType
                    )
                }
                onRequestBatchDownload(requests)
            },
            onPeekZipItem = { mediaItem ->
                viewModel.closeDetectedSheet()
                val pageUrl = activeTab.url.takeIf { !activeTab.isNewTabPage && it.isNotBlank() }
                onPeekZip(
                    mediaItem.url,
                    mediaItem.cookie,
                    mediaItem.referer,
                    mediaItem.userAgent,
                    pageUrl
                )
            },
            onCopyUrl = { urlToCopy ->
                copyTextToClipboard(context, "Media URL", urlToCopy)
                viewModel.showSnackbar(resources.getString(R.string.browser_url_copied))
            },
            onOpenInNewTab = { mediaUrl ->
                viewModel.closeDetectedSheet()
                captureTabThumbnail(activeTab)
                viewModel.createNewTab(
                    initialUrl = mediaUrl,
                    switchToTab = true,
                    isPrivate = activeTab.isPrivate
                )
            },
            onClearAll = viewModel::clearDetectedLinks,
            onSheetOpened = {
                val activeWebView = webViewsByTabId[activeTab.tabId]
                val currentPageUrl = activeTab.url.takeIf { !activeTab.isNewTabPage && it.isNotBlank() }
                if (activeWebView != null &&
                    !currentPageUrl.isNullOrBlank() &&
                    !AntiPopunderScript.isTrustedSearchOrCaptchaUrl(currentPageUrl)
                ) {
                    val cookie = getCookieForTabUi(currentPageUrl, activeTab.isPrivate)
                    val ua = tabUserAgentByTab[activeTab.tabId]
                        ?: BrowserUserAgentProvider.getUserAgent(context, activeTab.isDesktopMode)
                    activeWebView.evaluateJavascript(MediaSniffer.SUBTITLE_TRACK_EXTRACTION_JS) { rawJson ->
                        viewModel.onDomSubtitleTracksExtracted(
                            tabId = activeTab.tabId,
                            rawJsResult = rawJson,
                            referer = currentPageUrl,
                            cookie = cookie,
                            userAgent = ua
                        )
                    }
                }
                viewModel.probeDetectedMediaMetadata()
            }
        )
    }

    // Site Shield & Security Quick Sheet
    if (isVisible && uiState.isSiteShieldVisible) {
        SiteShieldBottomSheet(
            url = activeTab.url,
            hostDomain = uiState.currentHostDomain,
            isAdBlockerEnabled = uiState.isAdBlockerEnabled,
            isCurrentSiteWhitelisted = uiState.isCurrentSiteWhitelisted,
            isCurrentSiteDesktopModePinned = uiState.isCurrentSiteDesktopModePinned,
            isCurrentSiteJsEnabled = uiState.isCurrentSiteJsEnabled,
            blockedAdsCount = activeTab.blockedAdsCount,
            onToggleAdBlocker = {
                viewModel.toggleAdBlocker()
                syncAllDocumentStartAntiPopunder()
                if (activeTab.pageError != null) {
                    viewModel.retryTabError(activeTab.tabId)
                } else {
                    viewModel.onReloadStarted(activeTab.tabId)
                    webViewsByTabId[activeTab.tabId]?.reload()
                }
            },
            onToggleWhitelist = {
                viewModel.closeSiteShield()
                viewModel.toggleCurrentSiteWhitelist {
                    syncDocumentStartAntiPopunder(
                        activeTab.tabId,
                        webViewsByTabId[activeTab.tabId],
                        activeTab.url
                    )
                    if (activeTab.pageError != null) {
                        viewModel.retryTabError(activeTab.tabId)
                    } else {
                        viewModel.onReloadStarted(activeTab.tabId)
                        webViewsByTabId[activeTab.tabId]?.reload()
                    }
                }
            },
            onToggleSiteDesktopMode = { enabled ->
                val wasAlreadyMatching = appliedDesktopModeByTab[activeTab.tabId] == enabled
                viewModel.closeSiteShield()
                viewModel.setCurrentSiteDesktopMode(enabled) {
                    if (wasAlreadyMatching && !activeTab.isNewTabPage && activeTab.url.isNotBlank()) {
                        viewModel.onReloadStarted(activeTab.tabId)
                        webViewsByTabId[activeTab.tabId]?.reload()
                    }
                }
            },
            onToggleSiteJavaScript = { enabled ->
                viewModel.closeSiteShield()
                viewModel.setCurrentSiteJavaScriptEnabled(enabled) {
                    val wv = webViewsByTabId[activeTab.tabId]
                    if (wv != null) {
                        wv.settings.javaScriptEnabled = enabled
                        appliedJsEnabledByTab[activeTab.tabId] = enabled
                        if (activeTab.pageError != null) {
                            viewModel.retryTabError(activeTab.tabId)
                        } else if (!activeTab.isNewTabPage && activeTab.url.isNotBlank()) {
                            viewModel.onReloadStarted(activeTab.tabId)
                            wv.reload()
                        }
                    }
                }
            },
            onDismiss = viewModel::closeSiteShield
        )
    }

    // Long-Press Link / Image Context Sheet
    hitTestTarget?.let { target ->
        if (isVisible) {
            BrowserLongPressContextSheet(
                target = target,
                onDownloadWithSdm = { url ->
                    val guessed = runCatching { URLUtil.guessFileName(url, null, null) }.getOrNull()
                    onRequestDownload(
                        buildDownloadRequestForUrl(
                            targetUrl = url,
                            suggestedName = guessed,
                            sourceLabel = resources.getString(R.string.source_browser_direct)
                        )
                    )
                },
                onPeekZip = { zipUrl ->
                    val req = buildDownloadRequestForUrl(
                        targetUrl = zipUrl,
                        sourceLabel = resources.getString(R.string.source_browser_direct)
                    )
                    onPeekZip(req.url, req.cookie, req.referer, req.userAgent, req.sourcePageUrl)
                },
                onOpenInNewTab = { url ->
                    captureTabThumbnail(activeTab)
                    viewModel.createNewTab(
                        initialUrl = url,
                        switchToTab = true,
                        isPrivate = activeTab.isPrivate
                    )
                },
                onOpenInBackgroundTab = { url ->
                    viewModel.createNewTab(
                        initialUrl = url,
                        switchToTab = false,
                        isPrivate = activeTab.isPrivate
                    )
                },
                onSaveImage = { imageUrl ->
                    val guessed = runCatching { URLUtil.guessFileName(imageUrl, null, "image/*") }.getOrNull()
                    onRequestDownload(
                        buildDownloadRequestForUrl(
                            targetUrl = imageUrl,
                            suggestedName = guessed,
                            sourceLabel = resources.getString(R.string.browser_image_saved_prompt)
                        )
                    )
                },
                onCopyLink = { url ->
                    copyTextToClipboard(context, "Link", url)
                    viewModel.showSnackbar(resources.getString(R.string.browser_url_copied))
                },
                onDismiss = { hitTestTarget = null }
            )
        }
    }

    // Browser Power-User Grid Menu BottomSheet
    if (isVisible && uiState.isGridMenuVisible) {
        BrowserGridMenuBottomSheet(
            isNewTabPage = activeTab.isNewTabPage,
            isBookmarked = uiState.isCurrentPageBookmarked,
            isAdBlockerEnabled = uiState.isAdBlockerEnabled,
            blockedAdsCount = activeTab.blockedAdsCount,
            currentHostDomain = uiState.currentHostDomain,
            isCurrentSiteWhitelisted = uiState.isCurrentSiteWhitelisted,
            isDesktopMode = activeTab.isDesktopMode,
            isWebDarkModeEnabled = uiState.isWebDarkModeEnabled,
            textZoomPercent = uiState.browserTextZoomPercent,
            onNewTab = {
                captureTabThumbnail(activeTab)
                viewModel.createNewTab(isPrivate = false)
            },
            onGoHome = { returnActiveTabToNewTab() },
            onNewPrivateTab = {
                captureTabThumbnail(activeTab)
                viewModel.createNewTab(isPrivate = true)
            },
            onToggleBookmark = viewModel::toggleCurrentPageBookmark,
            onSharePage = {
                if (!activeTab.isNewTabPage && activeTab.url.isNotBlank()) {
                    sharePageUrl(context, activeTab.url, activeTab.title)
                }
            },
            onToggleAdBlocker = {
                viewModel.toggleAdBlocker()
                syncAllDocumentStartAntiPopunder()
                if (!activeTab.isNewTabPage) {
                    if (activeTab.pageError != null) {
                        viewModel.retryTabError(activeTab.tabId)
                    } else {
                        viewModel.onReloadStarted(activeTab.tabId)
                        webViewsByTabId[activeTab.tabId]?.reload()
                    }
                }
            },
            onToggleWhitelist = {
                viewModel.toggleCurrentSiteWhitelist {
                    syncDocumentStartAntiPopunder(
                        activeTab.tabId,
                        webViewsByTabId[activeTab.tabId],
                        activeTab.url
                    )
                    if (activeTab.pageError != null) {
                        viewModel.retryTabError(activeTab.tabId)
                    } else {
                        viewModel.onReloadStarted(activeTab.tabId)
                        webViewsByTabId[activeTab.tabId]?.reload()
                    }
                }
            },
            onToggleDesktopMode = viewModel::toggleDesktopModeForActiveTab,
            onToggleWebDarkMode = viewModel::toggleWebDarkMode,
            onDecreaseTextZoom = viewModel::decreaseTextZoom,
            onResetTextZoom = viewModel::resetTextZoom,
            onIncreaseTextZoom = viewModel::increaseTextZoom,
            onOpenFindInPage = {
                if (!activeTab.isNewTabPage) {
                    isFindInPageVisible = true
                }
            },
            onOpenBookmarks = { viewModel.openBookmarkHistorySheet(BookmarkHistoryTab.BOOKMARKS) },
            onOpenHistory = { viewModel.openBookmarkHistorySheet(BookmarkHistoryTab.HISTORY) },
            onOpenSettings = onOpenSettingsTab,
            onSavePageAsPdf = {
                val activeWebView = webViewsByTabId[activeTab.tabId]
                val started = printWebPageAsPdf(
                    context = context,
                    webView = activeWebView,
                    pageTitle = activeTab.title,
                    pageUrl = activeTab.url
                )
                if (!started) {
                    viewModel.showSnackbar(resources.getString(R.string.browser_print_pdf_unavailable))
                }
            },
            onDismiss = viewModel::closeGridMenu
        )
    }

    // Bookmark & History BottomSheet
    val bookmarkHistoryTab = uiState.bookmarkHistorySheetTab
    if (isVisible && bookmarkHistoryTab != null) {
        BrowserBookmarkHistorySheet(
            activeTab = bookmarkHistoryTab,
            bookmarks = uiState.bookmarks,
            history = uiState.history,
            historySearchQuery = uiState.historySearchQuery,
            onSelectTab = viewModel::openBookmarkHistorySheet,
            onHistorySearchQueryChange = viewModel::updateHistorySearchQuery,
            onOpenUrl = { url -> viewModel.navigateActiveTab(url) },
            onDeleteBookmark = viewModel::deleteBookmark,
            onDeleteHistoryEntry = viewModel::deleteHistoryEntry,
            onClearHistory = viewModel::clearAllHistory,
            onDismiss = viewModel::closeBookmarkHistorySheet,
            onUpdateBookmarkFolder = viewModel::updateBookmarkFolder,
            onClearBrowsingData = { options ->
                viewModel.clearBrowsingData(options, webViewsByTabId.values.toList())
            }
        )
    }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
private fun createConfiguredWebView(
    context: Context,
    tabId: String,
    isDesktopMode: Boolean,
    isPrivate: Boolean,
    isWebDarkModeProvider: () -> Boolean,
    viewModel: BrowserViewModel,
    tabUserAgentByTab: ConcurrentHashMap<String, String>,
    temporarilyAllowedUrlByTab: ConcurrentHashMap<String, String>,
    documentStartAntiPopunderController: DocumentStartAntiPopunderController<WebView>,
    activeTempPopups: MutableSet<WebView>,
    onDownloadIntercepted: (PrefilledDownloadRequest) -> Unit,
    onLongPressHitTest: (BrowserHitTestTarget) -> Unit,
    onShowFullscreen: (View, WebChromeClient.CustomViewCallback?) -> Unit,
    onHideFullscreen: () -> Unit,
    onPageFinishedForThumbnail: (String, WebView) -> Unit,
    onFaviconReceived: (String, Bitmap?) -> Unit,
    onRenderProcessCrashed: (String, WebView?) -> Unit
): WebView {
    return WebView(context).apply {
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        val isMultiProfileSupported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

        // MUST apply isolated Multi-Profile BEFORE loading any URL or accessing CookieManager
        val privateCookieManager: CookieManager? =
            if (isPrivate && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                runCatching {
                    WebViewCompat.setProfile(this, BrowserViewModel.PRIVATE_PROFILE_NAME)
                    ProfileStore.getInstance()
                        .getProfile(BrowserViewModel.PRIVATE_PROFILE_NAME)
                        ?.cookieManager
                }.onFailure { e ->
                    AppLog.w(DEBUG_TAG, "Gagal menerapkan Multi-Profile privat pada tab $tabId: ${e.message}")
                }.getOrNull()
            } else {
                null
            }

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = !isPrivate || isMultiProfileSupported
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            if (isPrivate) {
                cacheMode = WebSettings.LOAD_NO_CACHE
                @Suppress("DEPRECATION")
                saveFormData = false
                if (!isMultiProfileSupported) {
                    @Suppress("DEPRECATION")
                    databaseEnabled = false
                }
            }
            BrowserUserAgentProvider.stripRequestedWithHeader(this)
        }
        tabUserAgentByTab[tabId] = applyDesktopModeSettings(this, isDesktopMode)

        if (isPrivate) {
            if (privateCookieManager != null) {
                privateCookieManager.setAcceptCookie(true)
                privateCookieManager.setAcceptThirdPartyCookies(this, false)
            } else {
                // Fallback when MULTI_PROFILE is unavailable: minimize storage/third-party cookies
                // on this private WebView without wiping global cookies of normal tabs.
                runCatching {
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                }
            }
        } else {
            val defaultCookieManager = CookieManager.getInstance()
            defaultCookieManager.setAcceptCookie(true)
            defaultCookieManager.setAcceptThirdPartyCookies(this, true)
        }

        // Counter-only JS bridge for in-page Anti-Popunder & Overlay Defuser shield badge updates
        addJavascriptInterface(
            AdBlockJsBridge(tabId = tabId, viewModel = viewModel),
            AntiPopunderScript.JS_BRIDGE_NAME
        )

        // Lightweight touch coordinate tracker for HTML5 <video> long-press fallback hit-testing
        // Always returns false so scrolling, tapping, and text selection gestures are unaffected.
        var lastTouchX = -1f
        var lastTouchY = -1f
        setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN ||
                event.actionMasked == android.view.MotionEvent.ACTION_MOVE
            ) {
                lastTouchX = event.x
                lastTouchY = event.y
            }
            false
        }

        // Long-Press HitTestResult listener for 1DM+-style Link/Image/Video Context BottomSheet
        setOnLongClickListener { view ->
            val wv = view as? WebView ?: return@setOnLongClickListener false
            val result = wv.hitTestResult
            when (result.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                    val link = result.extra?.trim()
                    if (isValidHttpUrl(link)) {
                        onLongPressHitTest(
                            BrowserHitTestTarget(linkUrl = link, imageUrl = null, isImage = false)
                        )
                        true
                    } else {
                        false
                    }
                }

                WebView.HitTestResult.IMAGE_TYPE -> {
                    val img = result.extra?.trim()
                    if (isValidHttpUrl(img)) {
                        onLongPressHitTest(
                            BrowserHitTestTarget(linkUrl = null, imageUrl = img, isImage = true)
                        )
                        true
                    } else {
                        false
                    }
                }

                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    val img = result.extra?.trim()?.takeIf { isValidHttpUrl(it) }
                    val handler = Handler(Looper.getMainLooper()) { msg ->
                        val href = msg.data?.getString("url")?.trim()?.takeIf { isValidHttpUrl(it) }
                        val src = msg.data?.getString("src")?.trim()?.takeIf { isValidHttpUrl(it) } ?: img
                        if (href != null || src != null) {
                            onLongPressHitTest(
                                BrowserHitTestTarget(
                                    linkUrl = href,
                                    imageUrl = src,
                                    isImage = src != null
                                )
                            )
                        }
                        true
                    }
                    wv.requestFocusNodeHref(handler.obtainMessage())
                    true
                }

                WebView.HitTestResult.UNKNOWN_TYPE -> {
                    if (lastTouchX >= 0f && lastTouchY >= 0f) {
                        val density = wv.resources.displayMetrics.density
                        val cssX = BrowserVideoHitTestParser.toCssPixels(lastTouchX, density)
                        val cssY = BrowserVideoHitTestParser.toCssPixels(lastTouchY, density)
                        val script = BrowserVideoHitTestParser.buildHitTestScript(cssX, cssY)
                        wv.evaluateJavascript(script) { rawResult ->
                            val videoUrl = BrowserVideoHitTestParser.parseJsVideoUrl(rawResult)
                            if (videoUrl != null) {
                                onLongPressHitTest(
                                    BrowserHitTestTarget(
                                        linkUrl = null,
                                        imageUrl = null,
                                        isImage = false,
                                        videoUrl = videoUrl,
                                        isVideo = true
                                    )
                                )
                            }
                        }
                    }
                    false
                }

                else -> false
            }
        }

        val lastPopupRequestAtMs = AtomicLong(0L)

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                viewModel.onProgressChanged(tabId, newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                viewModel.onTitleReceived(tabId, title)
            }

            override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                super.onReceivedIcon(view, icon)
                onFaviconReceived(tabId, icon)
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view != null) {
                    onShowFullscreen(view, callback)
                } else {
                    super.onShowCustomView(view, callback)
                }
            }

            override fun onHideCustomView() {
                onHideFullscreen()
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val currentPageUrl = view?.url?.takeIf { it.isNotBlank() }
                    ?: viewModel.pageUrlSnapshot(tabId)
                val isAdBlockerEffective = viewModel.isAdBlockerEffectiveForTab(tabId, currentPageUrl)

                val nowMs = SystemClock.elapsedRealtime()
                val prevPopupAtMs = lastPopupRequestAtMs.getAndSet(nowMs)
                val millisSinceLastPopup = if (prevPopupAtMs == 0L) {
                    Long.MAX_VALUE
                } else {
                    (nowMs - prevPopupAtMs).coerceAtLeast(0L)
                }

                val hitResult = view?.hitTestResult
                val hitType = hitResult?.type ?: WebView.HitTestResult.UNKNOWN_TYPE
                val hitExtra = hitResult?.extra
                val tabBlockedAdsCount = viewModel.blockedAdsCountSnapshot(tabId)

                if (AdBlocker.shouldBlockPopupWindow(
                        isAdBlockEnabled = isAdBlockerEffective,
                        isUserGesture = isUserGesture,
                        hitTestType = hitType,
                        hitTestExtra = hitExtra,
                        currentPageUrl = currentPageUrl,
                        millisSinceLastPopup = millisSinceLastPopup,
                        tabBlockedAdsCount = tabBlockedAdsCount
                    )
                ) {
                    if (isAdBlockerEffective) {
                        viewModel.onAdBlocked(tabId)
                        val initiatorHost = AdBlocker.extractHost(currentPageUrl) ?: currentPageUrl.ifBlank { "<unknown>" }
                        AppLog.d(
                            ADBLOCK_DEBUG_TAG,
                            "Blocked popup window [tab=$tabId, initiator=$initiatorHost, gesture=$isUserGesture, hitType=$hitType, hitExtra=${hitExtra ?: "<none>"}, blockedAds=$tabBlockedAdsCount, burstDelta=${millisSinceLastPopup}ms]"
                        )
                        viewModel.showSnackbar(
                            message = context.getString(R.string.browser_popup_blocked),
                            isAdBlockNotice = true,
                            tabId = tabId,
                            hostOrUrl = currentPageUrl
                        )
                    }
                    return false
                }

                val isHeadlessUnknownGesture = isAdBlockerEffective &&
                    hitType == WebView.HitTestResult.UNKNOWN_TYPE

                val parentContext = view?.context ?: return false
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false

                val handled = AtomicBoolean(false)
                val headlessRedirectHops = AtomicInteger(0)
                val tempWebView = WebView(parentContext).apply {
                    if (isPrivate && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                        runCatching {
                            WebViewCompat.setProfile(this, BrowserViewModel.PRIVATE_PROFILE_NAME)
                        }
                    }
                    settings.apply {
                        userAgentString = tabUserAgentByTab[tabId]
                            ?: BrowserUserAgentProvider.getUserAgent(parentContext, isDesktopMode)
                        allowFileAccess = false
                        allowContentAccess = false
                        @Suppress("DEPRECATION")
                        allowFileAccessFromFileURLs = false
                        @Suppress("DEPRECATION")
                        allowUniversalAccessFromFileURLs = false
                        javaScriptCanOpenWindowsAutomatically = false
                        BrowserUserAgentProvider.stripRequestedWithHeader(this)
                    }
                }
                activeTempPopups.add(tempWebView)
                val mainHandler = Handler(Looper.getMainLooper())

                fun disposeTempWebView() {
                    mainHandler.post {
                        if (activeTempPopups.remove(tempWebView)) {
                            destroyWebViewSafely(tempWebView)
                        }
                    }
                }

                mainHandler.postDelayed({
                    if (handled.compareAndSet(false, true)) {
                        disposeTempWebView()
                    }
                }, TEMP_POPUP_WEBVIEW_TIMEOUT_MS)

                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        popupView: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val targetUri = request?.url ?: return true
                        val targetUrl = targetUri.toString().trim()
                        if (targetUrl.isEmpty() || targetUrl.equals("about:blank", ignoreCase = true)) {
                            return false
                        }

                        val parentPageUrl = viewModel.pageUrlSnapshot(tabId).ifBlank { currentPageUrl }
                        val effectiveAdBlock = viewModel.isAdBlockerEffectiveForTab(tabId, parentPageUrl)
                        val lowerScheme = targetUri.scheme?.lowercase(Locale.US)
                        val isBlockedNow = AdBlocker.isBlockedExternalScheme(lowerScheme) ||
                            (effectiveAdBlock &&
                                (AdBlocker.isAdUrl(targetUrl) ||
                                    AdBlocker.isSpamRedirectUrl(targetUrl) ||
                                    AdBlocker.isSuspiciousPopunderUrl(targetUrl, parentPageUrl)))

                        if (isBlockedNow) {
                            if (handled.compareAndSet(false, true)) {
                                handleCapturedPopupUrl(
                                    context = parentContext,
                                    parentTabId = tabId,
                                    parentIsPrivate = isPrivate,
                                    parentPageUrl = parentPageUrl,
                                    targetUrl = targetUrl,
                                    scheme = targetUri.scheme,
                                    viewModel = viewModel,
                                    silentBlock = isHeadlessUnknownGesture
                                )
                                disposeTempWebView()
                            }
                            return true
                        }

                        val parentBlockedAds = viewModel.blockedAdsCountSnapshot(tabId)
                        if (effectiveAdBlock &&
                            AdBlocker.shouldInspectPopupRedirectHeadlessly(
                                currentPageUrl = parentPageUrl,
                                targetUrl = targetUrl,
                                tabBlockedAdsCount = parentBlockedAds,
                                isRedirect = request.isRedirect
                            ) &&
                            headlessRedirectHops.getAndIncrement() < MAX_HEADLESS_POPUP_REDIRECT_HOPS
                        ) {
                            // Ikuti redirect secara senyap di WebView headless tanpa membuat tab baru dulu
                            return false
                        }

                        if (!handled.compareAndSet(false, true)) {
                            return true
                        }
                        handleCapturedPopupUrl(
                            context = parentContext,
                            parentTabId = tabId,
                            parentIsPrivate = isPrivate,
                            parentPageUrl = parentPageUrl,
                            targetUrl = targetUrl,
                            scheme = targetUri.scheme,
                            viewModel = viewModel,
                            silentBlock = isHeadlessUnknownGesture
                        )
                        disposeTempWebView()
                        return true
                    }

                    override fun onPageStarted(popupView: WebView?, url: String?, favicon: Bitmap?) {
                        if (url.isNullOrBlank() || url.equals("about:blank", ignoreCase = true)) return
                        if (!handled.compareAndSet(false, true)) return
                        popupView?.stopLoading()
                        val parentPageUrl = viewModel.pageUrlSnapshot(tabId).ifBlank { currentPageUrl }
                        val scheme = runCatching { url.toUri().scheme }.getOrNull()
                        handleCapturedPopupUrl(
                            context = parentContext,
                            parentTabId = tabId,
                            parentIsPrivate = isPrivate,
                            parentPageUrl = parentPageUrl,
                            targetUrl = url.trim(),
                            scheme = scheme,
                            viewModel = viewModel,
                            silentBlock = isHeadlessUnknownGesture
                        )
                        disposeTempWebView()
                    }

                    override fun onRenderProcessGone(
                        popupView: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        AppLog.w(
                            DEBUG_TAG,
                            "Popup tempWebView renderer gone on tab $tabId (didCrash=${detail?.didCrash()})"
                        )
                        handled.set(true)
                        popupView?.let { v ->
                            (v.parent as? ViewGroup)?.removeView(v)
                            runCatching { v.destroy() }
                        }
                        return true
                    }
                }

                transport.webView = tempWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return true
                val targetUrl = uri.toString().trim()
                val scheme = uri.scheme?.lowercase(Locale.US)
                val hasGesture = request.hasGesture()
                val isMainFrame = request.isForMainFrame
                val isRedirect = request.isRedirect

                if (targetUrl.equals("about:blank", ignoreCase = true)) {
                    return false
                }

                fun handleBlockedMainFrameNavigation() {
                    if (!isMainFrame) return
                    val wasLoading = viewModel.isTabLoadingSnapshot(tabId)
                    val showedBlockedOverlay = viewModel.onMainFrameNavigationBlocked(
                        tabId = tabId,
                        blockedUrl = targetUrl,
                        canGoBack = view?.canGoBack() == true,
                        canGoForward = view?.canGoForward() == true
                    )
                    if (showedBlockedOverlay || wasLoading) {
                        view?.stopLoading()
                    }
                }

                val currentPageUrl = viewModel.pageUrlSnapshot(tabId)
                val initiatorHost = AdBlocker.extractHost(currentPageUrl) ?: currentPageUrl.ifBlank { "<unknown>" }
                val isAdBlockerEffective = viewModel.isAdBlockerEffectiveForTab(tabId, currentPageUrl)

                fun notifyPageNativeRedirectBlocked() {
                    if (isMainFrame && !AntiPopunderScript.isTrustedSearchOrCaptchaUrl(currentPageUrl)) {
                        view?.evaluateJavascript(AntiPopunderScript.NATIVE_REDIRECT_BLOCKED_CALLBACK_JS, null)
                    }
                }

                if (scheme == "intent") {
                    val safeFallback = AdBlocker.extractSafeIntentFallbackUrl(targetUrl)
                    if (!isAdBlockerEffective) {
                        if (safeFallback != null) {
                            view?.loadUrl(safeFallback)
                            return true
                        }
                        if (hasGesture) {
                            runCatching {
                                val parsed = Intent.parseUri(targetUrl, Intent.URI_INTENT_SCHEME).apply {
                                    addCategory(Intent.CATEGORY_BROWSABLE)
                                    component = null
                                    selector = null
                                    clipData = null
                                    removeFlags(
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
                                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                                    )
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                val parsedScheme = parsed.data?.scheme?.lowercase(Locale.US)
                                val targetsSelf = parsed.`package` == context.packageName
                                val unsafeDataScheme = parsedScheme == "file" ||
                                    parsedScheme == "content" ||
                                    parsedScheme == "android-app" ||
                                    parsedScheme == "javascript"
                                if (!targetsSelf && !unsafeDataScheme) {
                                    context.startActivity(parsed)
                                }
                            }
                        }
                        return true
                    }
                    if (hasGesture) {
                        if (safeFallback != null &&
                            !AdBlocker.isAdUrl(safeFallback) &&
                            !AdBlocker.isSpamRedirectUrl(safeFallback)
                        ) {
                            AppLog.d(DEBUG_TAG, "Memuat browser_fallback_url di dalam WebView: $safeFallback")
                            view?.loadUrl(safeFallback)
                            return true
                        }
                    }
                    viewModel.onAdBlocked(tabId)
                    handleBlockedMainFrameNavigation()
                    notifyPageNativeRedirectBlocked()
                    AppLog.d(
                        ADBLOCK_DEBUG_TAG,
                        "Blocked external intent redirect [tab=$tabId, initiator=$initiatorHost, target=$targetUrl, gesture=$hasGesture, mainFrame=$isMainFrame]"
                    )
                    viewModel.showSnackbar(
                        message = context.getString(R.string.browser_external_redirect_blocked),
                        isAdBlockNotice = true,
                        tabId = tabId,
                        hostOrUrl = currentPageUrl
                    )
                    return true
                }

                if (scheme != "http" && scheme != "https") {
                    if (!isAdBlockerEffective) {
                        val isUnsafeLocalScheme = scheme == "javascript" ||
                            scheme == "file" ||
                            scheme == "content" ||
                            scheme == "data" ||
                            scheme == "blob" ||
                            scheme == "android-app"
                        if (hasGesture && !isUnsafeLocalScheme) {
                            runCatching {
                                val externalIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                                    addCategory(Intent.CATEGORY_BROWSABLE)
                                    clipData = null
                                    removeFlags(
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
                                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                                    )
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(externalIntent)
                            }
                        }
                        return true
                    }
                    viewModel.onAdBlocked(tabId)
                    handleBlockedMainFrameNavigation()
                    notifyPageNativeRedirectBlocked()
                    AppLog.d(
                        ADBLOCK_DEBUG_TAG,
                        "Blocked non-http(s) scheme redirect [tab=$tabId, scheme=$scheme, initiator=$initiatorHost, target=$targetUrl, gesture=$hasGesture, mainFrame=$isMainFrame]"
                    )
                    if (isMainFrame) {
                        viewModel.showSnackbar(
                            message = context.getString(R.string.browser_external_redirect_blocked),
                            isAdBlockNotice = true,
                            tabId = tabId,
                            hostOrUrl = currentPageUrl
                        )
                    }
                    return true
                }

                val allowedOnce = temporarilyAllowedUrlByTab[tabId]
                if (allowedOnce != null && allowedOnce == targetUrl) {
                    temporarilyAllowedUrlByTab.remove(tabId)
                    if (isMainFrame && view != null) {
                        documentStartAntiPopunderController.syncTab(
                            tabId = tabId,
                            target = view,
                            shouldAttach = viewModel.isAdBlockerEffectiveForTab(tabId, targetUrl) &&
                                !AntiPopunderScript.isTrustedSearchOrCaptchaUrl(targetUrl)
                        )
                    }
                    return false
                }

                val isProtectedMedia = AdBlocker.isProtectedMediaUrl(targetUrl)
                val isSameSiteMainFrameNav = isMainFrame &&
                    (currentPageUrl.isBlank() || !AdBlocker.isCrossDomainRedirect(currentPageUrl, targetUrl))
                val isKnownAd = !isProtectedMedia && AdBlocker.isAdUrl(
                    url = targetUrl,
                    includeSubscribedLists = !isSameSiteMainFrameNav
                )
                val isSpamRedirect = !isProtectedMedia && AdBlocker.isSpamRedirectUrl(targetUrl)
                val isSuspiciousPopunderRedirect = !isProtectedMedia &&
                    isRedirect &&
                    AdBlocker.isSuspiciousPopunderUrl(targetUrl, currentPageUrl)

                // 1. Blokir URL iklan/spam/popunder SEBELUM memeriksa hasGesture (termasuk 302 redirect
                //    ber-gestur maupun tautan iklan yang menyamar di balik google.*/url).
                if (isKnownAd || isSpamRedirect || isSuspiciousPopunderRedirect) {
                    if (isMainFrame) {
                        viewModel.markGesturelessRedirect(tabId, targetUrl)
                    }
                    if (isAdBlockerEffective) {
                        viewModel.onAdBlocked(tabId)
                        handleBlockedMainFrameNavigation()
                        notifyPageNativeRedirectBlocked()
                        AppLog.d(
                            ADBLOCK_DEBUG_TAG,
                            "Blocked ad/popunder redirect [tab=$tabId, initiator=$initiatorHost, target=$targetUrl, ad=$isKnownAd, spam=$isSpamRedirect, popunder=$isSuspiciousPopunderRedirect, redirect=$isRedirect, gesture=$hasGesture, mainFrame=$isMainFrame]"
                        )
                        viewModel.showSnackbar(
                            message = context.getString(R.string.browser_ad_redirect_blocked),
                            isAdBlockNotice = true,
                            tabId = tabId,
                            hostOrUrl = currentPageUrl
                        )
                        return true
                    }
                    if (isMainFrame && view != null) {
                        documentStartAntiPopunderController.syncTab(
                            tabId = tabId,
                            target = view,
                            shouldAttach = viewModel.isAdBlockerEffectiveForTab(tabId, targetUrl) &&
                                !AntiPopunderScript.isTrustedSearchOrCaptchaUrl(targetUrl)
                        )
                    }
                    return false
                }

                // 2. Evaluasi redirect lintas domain otomatis + hijacked gesture cross-origin redirect
                //    (tetap meloloskan klik tautan eksternal yang terlihat, mesin pencari tepercaya,
                //    pasangan domain sah, OAuth, media terproteksi, serta HTTP redirect eksplisit).
                val isUserInitiatedPendingRedirect = isMainFrame &&
                    isRedirect &&
                    viewModel.isUserInitiatedNavigationPending(tabId)
                val effectiveHasGesture = hasGesture || isUserInitiatedPendingRedirect

                val shouldBlock = AdBlocker.shouldBlockNavigation(
                    currentPageUrl = currentPageUrl,
                    targetUrl = targetUrl,
                    hasGesture = effectiveHasGesture,
                    isForMainFrame = isMainFrame,
                    isRedirect = isRedirect
                )
                val hitResult = if (isMainFrame && hasGesture && !isRedirect) view?.hitTestResult else null
                val isHijackedGestureRedirect = !isProtectedMedia &&
                    AdBlocker.isHijackedGestureCrossDomainRedirect(
                        currentPageUrl = currentPageUrl,
                        targetUrl = targetUrl,
                        isForMainFrame = isMainFrame,
                        hasGesture = hasGesture,
                        isRedirect = isRedirect,
                        hitTestType = hitResult?.type ?: WebView.HitTestResult.UNKNOWN_TYPE,
                        hitTestExtra = hitResult?.extra,
                        tabBlockedAdsCount = viewModel.blockedAdsCountSnapshot(tabId)
                    )

                if (isMainFrame) {
                    val shouldSuppressHistory = isHijackedGestureRedirect ||
                        AdBlocker.shouldMarkGesturelessRedirect(
                            currentPageUrl = currentPageUrl,
                            targetUrl = targetUrl,
                            hasGesture = effectiveHasGesture,
                            isForMainFrame = true,
                            isRedirect = isRedirect
                        )
                    if (shouldSuppressHistory) {
                        viewModel.markGesturelessRedirect(tabId, targetUrl)
                    } else if (
                        effectiveHasGesture ||
                        AdBlocker.isTrustedRedirectorUrl(currentPageUrl) ||
                        AdBlocker.isTrustedDomainPair(currentPageUrl, targetUrl) ||
                        AdBlocker.isGoogleSearchRedirectUrl(targetUrl)
                    ) {
                        viewModel.onExplicitUserNavigation(tabId)
                    }
                }

                if (isAdBlockerEffective && (shouldBlock || isHijackedGestureRedirect)) {
                    viewModel.onAdBlocked(tabId)
                    handleBlockedMainFrameNavigation()
                    notifyPageNativeRedirectBlocked()
                    val reason = if (isHijackedGestureRedirect) "hijacked_gesture" else "auto_cross_origin"
                    AppLog.d(
                        ADBLOCK_DEBUG_TAG,
                        "Blocked cross-origin redirect [tab=$tabId, reason=$reason, initiator=$initiatorHost, target=$targetUrl, redirect=$isRedirect, gesture=$hasGesture, hitType=${hitResult?.type ?: -1}]"
                    )
                    viewModel.showSnackbar(
                        message = context.getString(R.string.browser_ad_redirect_blocked),
                        actionLabel = context.getString(R.string.action_open),
                        actionUrl = targetUrl,
                        isAdBlockNotice = true,
                        tabId = tabId,
                        hostOrUrl = currentPageUrl
                    )
                    return true
                }

                if (isMainFrame && view != null) {
                    documentStartAntiPopunderController.syncTab(
                        tabId = tabId,
                        target = view,
                        shouldAttach = viewModel.isAdBlockerEffectiveForTab(tabId, targetUrl) &&
                            !AntiPopunderScript.isTrustedSearchOrCaptchaUrl(targetUrl)
                    )
                }

                return false
            }

            private fun injectCosmeticProtectionIfEffective(
                view: WebView?,
                url: String?,
                includeHeuristicCleaner: Boolean
            ) {
                if (url.isNullOrBlank() || url.equals("about:blank", ignoreCase = true)) return
                if (!viewModel.isAdBlockerEffectiveForTab(tabId, url)) return
                if (AntiPopunderScript.isTrustedSearchOrCaptchaUrl(url)) return
                if (AdBlocker.isCosmeticCleanerExcludedUrl(url)) return

                // Fallback only when WebViewFeature.DOCUMENT_START_SCRIPT is unsupported or not attached.
                if (!documentStartAntiPopunderController.isAttached(tabId, view) &&
                    !AntiPopunderScript.shouldSkipForHost(url)
                ) {
                    view?.evaluateJavascript(AntiPopunderScript.getInjectionJs(), null)
                }
                view?.evaluateJavascript(AdBlocker.getCosmeticCssInjectionJs(), null)
                if (includeHeuristicCleaner) {
                    view?.evaluateJavascript(AdBlocker.getCosmeticCleanerJs(), null)
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (view != null && !url.isNullOrBlank() && !url.equals("about:blank", ignoreCase = true)) {
                    val desiredJs = viewModel.isJavaScriptEnabledForUrl(url)
                    if (view.settings.javaScriptEnabled != desiredJs) {
                        view.settings.javaScriptEnabled = desiredJs
                    }
                    documentStartAntiPopunderController.syncTab(
                        tabId = tabId,
                        target = view,
                        shouldAttach = viewModel.isAdBlockerEffectiveForTab(tabId, url) &&
                            !AntiPopunderScript.isTrustedSearchOrCaptchaUrl(url)
                    )
                }
                viewModel.onPageStarted(
                    tabId = tabId,
                    url = url,
                    canGoBack = view?.canGoBack() == true,
                    canGoForward = view?.canGoForward() == true
                )
                injectCosmeticProtectionIfEffective(
                    view = view,
                    url = url,
                    includeHeuristicCleaner = false
                )
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                viewModel.onPageCommitVisible(tabId = tabId, url = url)
                injectCosmeticProtectionIfEffective(
                    view = view,
                    url = url,
                    includeHeuristicCleaner = true
                )
                if (!url.isNullOrBlank() &&
                    !url.equals("about:blank", ignoreCase = true) &&
                    !AntiPopunderScript.isTrustedSearchOrCaptchaUrl(url)
                ) {
                    val pageCookie = getCookieForTabUi(url, isPrivate)
                    val pageUa = tabUserAgentByTab[tabId]
                        ?: BrowserUserAgentProvider.getUserAgent(context, isDesktopMode)
                    view?.evaluateJavascript(MediaSniffer.SUBTITLE_TRACK_EXTRACTION_JS) { rawJson ->
                        viewModel.onDomSubtitleTracksExtracted(
                            tabId = tabId,
                            rawJsResult = rawJson,
                            referer = url,
                            cookie = pageCookie,
                            userAgent = pageUa
                        )
                    }
                }
                if (!url.isNullOrBlank() &&
                    !url.equals("about:blank", ignoreCase = true)
                ) {
                    val darkScript = if (isWebDarkModeProvider()) {
                        WebDarkModeScriptHelper.buildEnableScript(
                            WebDarkModeScriptHelper.resolveActiveNativeDarkeningMode()
                        )
                    } else {
                        WebDarkModeScriptHelper.buildDisableScript()
                    }
                    view?.evaluateJavascript(darkScript, null)
                }
                if (view != null &&
                    !url.isNullOrBlank() &&
                    !url.equals("about:blank", ignoreCase = true)
                ) {
                    onPageFinishedForThumbnail(tabId, view)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                viewModel.onPageFinished(
                    tabId = tabId,
                    url = url,
                    title = view?.title,
                    canGoBack = view?.canGoBack() == true,
                    canGoForward = view?.canGoForward() == true
                )
                injectCosmeticProtectionIfEffective(
                    view = view,
                    url = url,
                    includeHeuristicCleaner = true
                )
                if (!isPrivate && !url.isNullOrBlank() && !url.equals("about:blank", ignoreCase = true)) {
                    runCatching { CookieManager.getInstance().flush() }
                }
                if (!url.isNullOrBlank() &&
                    !url.equals("about:blank", ignoreCase = true) &&
                    !AntiPopunderScript.isTrustedSearchOrCaptchaUrl(url)
                ) {
                    val pageCookie = getCookieForTabUi(url, isPrivate)
                    val pageUa = tabUserAgentByTab[tabId]
                        ?: BrowserUserAgentProvider.getUserAgent(context, isDesktopMode)
                    view?.evaluateJavascript(MediaSniffer.SUBTITLE_TRACK_EXTRACTION_JS) { rawJson ->
                        viewModel.onDomSubtitleTracksExtracted(
                            tabId = tabId,
                            rawJsResult = rawJson,
                            referer = url,
                            cookie = pageCookie,
                            userAgent = pageUa
                        )
                    }
                }
                if (!url.isNullOrBlank() &&
                    !url.equals("about:blank", ignoreCase = true)
                ) {
                    val darkScript = if (isWebDarkModeProvider()) {
                        WebDarkModeScriptHelper.buildEnableScript(
                            WebDarkModeScriptHelper.resolveActiveNativeDarkeningMode()
                        )
                    } else {
                        WebDarkModeScriptHelper.buildDisableScript()
                    }
                    view?.evaluateJavascript(darkScript, null)
                }
                if (view != null &&
                    !url.isNullOrBlank() &&
                    !url.equals("about:blank", ignoreCase = true)
                ) {
                    onPageFinishedForThumbnail(tabId, view)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame != true) return
                val failingUrl = request.url?.toString()
                val errorCode = error?.errorCode ?: ERROR_UNKNOWN
                val description = error?.description?.toString()
                AppLog.w(
                    DEBUG_TAG,
                    "WebView main-frame error [$tabId] code=$errorCode desc=$description url=$failingUrl"
                )
                viewModel.onReceivedError(
                    tabId = tabId,
                    requestUrl = failingUrl,
                    isForMainFrame = true,
                    errorCode = errorCode,
                    description = description,
                    canGoBack = view?.canGoBack() == true,
                    canGoForward = view?.canGoForward() == true
                )
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                // Always cancel untrusted certificates; never call handler.proceed().
                handler?.cancel()
                val errorUrl = error?.url
                val primaryError = error?.primaryError
                val isMainFrame = viewModel.onReceivedSslError(
                    tabId = tabId,
                    errorUrl = errorUrl,
                    primaryError = primaryError,
                    webViewUrl = view?.url,
                    canGoBack = view?.canGoBack() == true,
                    canGoForward = view?.canGoForward() == true
                )
                if (isMainFrame) {
                    AppLog.w(
                        DEBUG_TAG,
                        "WebView main-frame SSL error [$tabId] primaryError=$primaryError url=$errorUrl"
                    )
                    view?.stopLoading()
                }
            }

            override fun doUpdateVisitedHistory(
                view: WebView?,
                url: String?,
                isReload: Boolean
            ) {
                super.doUpdateVisitedHistory(view, url, isReload)
                val targetUrl = url?.trim()
                val mainFrameUrl = view?.url?.trim()
                // Only update top-level history when the callback matches the main frame document,
                // never wiping captured media when an embedded <iframe> finishes navigating.
                val isTopLevelUpdate = targetUrl.isNullOrBlank() ||
                    mainFrameUrl.isNullOrBlank() ||
                    targetUrl.substringBefore('#').trimEnd('/') == mainFrameUrl.substringBefore('#').trimEnd('/')
                if (isTopLevelUpdate) {
                    viewModel.onVisitedHistoryUpdated(
                        tabId = tabId,
                        url = targetUrl,
                        canGoBack = view?.canGoBack() == true,
                        canGoForward = view?.canGoForward() == true
                    )
                }
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString()?.trim()
                if (reqUrl.isNullOrBlank()) return null

                val isMainFrame = request.isForMainFrame
                val currentPageUrl = viewModel.pageUrlSnapshot(tabId)

                // 1. Run AdBlock check FIRST: if blocked, skip sniffing completely.
                val isTemporarilyAllowedMainFrame =
                    isMainFrame && temporarilyAllowedUrlByTab[tabId] == reqUrl
                if (!isTemporarilyAllowedMainFrame &&
                    viewModel.isAdBlockerEffectiveForTab(tabId, currentPageUrl) &&
                    AdBlocker.shouldBlockResource(
                        url = reqUrl,
                        pageUrl = currentPageUrl,
                        isMainFrame = isMainFrame
                    )
                ) {
                    viewModel.onAdBlocked(tabId)
                    AppLog.d(DEBUG_TAG, "AdBlocker blokir resource [$tabId] (mainFrame=$isMainFrame): $reqUrl")
                    if (isMainFrame) {
                        viewModel.onMainFrameBlocked(
                            tabId = tabId,
                            blockedUrl = reqUrl
                        )
                        view?.post { view.stopLoading() }
                    }
                    return AdBlocker.emptyWebResourceResponse()
                }

                // 2. For allowed GET/HEAD requests (including cross-origin <iframe> sub-resources),
                //    capture exact per-request headers and sniff asynchronously without blocking.
                val method = request.method?.uppercase(Locale.US)
                val isInspectableMethod = method == null || method == "GET" || method == "HEAD"

                if (isInspectableMethod && isValidHttpUrl(reqUrl)) {
                    val headers = request.requestHeaders
                    var reqReferer: String? = null
                    var reqOrigin: String? = null
                    var reqUserAgent: String? = null
                    var reqRange: String? = null
                    var reqSecFetchDest: String? = null

                    if (headers != null && headers.isNotEmpty()) {
                        for ((key, value) in headers) {
                            when {
                                key.equals("Referer", ignoreCase = true) -> reqReferer = value
                                key.equals("Origin", ignoreCase = true) -> reqOrigin = value
                                key.equals("User-Agent", ignoreCase = true) -> reqUserAgent = value
                                key.equals("Range", ignoreCase = true) -> reqRange = value
                                key.equals("Sec-Fetch-Dest", ignoreCase = true) -> reqSecFetchDest = value
                            }
                        }
                    }

                    val effectiveReferer = reqReferer?.trim()?.takeIf { it.isNotEmpty() }
                        ?: currentPageUrl.takeIf { it.isNotBlank() }
                    val effectiveOrigin = reqOrigin?.trim()?.takeIf { it.isNotEmpty() }
                    val effectiveUserAgent = reqUserAgent?.trim()?.takeIf { it.isNotEmpty() }
                        ?: tabUserAgentByTab[tabId]
                        ?: BrowserUserAgentProvider.getUserAgent(context, isDesktopMode)
                    val cookie = if (isPrivate) {
                        runCatching { privateCookieManager?.getCookie(reqUrl) }
                            .getOrNull()
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    } else {
                        runCatching { CookieManager.getInstance().getCookie(reqUrl) }
                            .getOrNull()
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    }

                    val detectedItem = MediaSniffer.inspect(
                        url = reqUrl,
                        cookie = cookie,
                        referer = effectiveReferer,
                        userAgent = effectiveUserAgent,
                        origin = effectiveOrigin
                    )
                    if (detectedItem != null) {
                        viewModel.onMediaDetected(tabId, detectedItem)
                        if (detectedItem.extension.equals("bin", ignoreCase = true)) {
                            viewModel.enqueueDisguisedMediaProbe(
                                tabId = tabId,
                                requestContext = ProbeRequestContext(
                                    url = reqUrl,
                                    mainPageUrl = currentPageUrl.takeIf { it.isNotBlank() },
                                    referer = effectiveReferer,
                                    origin = effectiveOrigin,
                                    userAgent = effectiveUserAgent,
                                    cookie = cookie,
                                    rangeHeader = reqRange,
                                    secFetchDest = reqSecFetchDest
                                ),
                                allowUpgradeForBinaryExtension = true
                            )
                        }
                    } else {
                        viewModel.enqueueDisguisedMediaProbe(
                            tabId = tabId,
                            requestContext = ProbeRequestContext(
                                url = reqUrl,
                                mainPageUrl = currentPageUrl.takeIf { it.isNotBlank() },
                                referer = effectiveReferer,
                                origin = effectiveOrigin,
                                userAgent = effectiveUserAgent,
                                cookie = cookie,
                                rangeHeader = reqRange,
                                secFetchDest = reqSecFetchDest
                            )
                        )
                    }
                }

                // Never block shouldInterceptRequest synchronously; WebView loads natively at 60-120 FPS.
                return null
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                AppLog.w(
                    DEBUG_TAG,
                    "WebView renderer gone on tab $tabId (didCrash=${detail?.didCrash()})"
                )
                onRenderProcessCrashed(tabId, view)
                return true
            }
        }

        setDownloadListener { downloadUrl, userAgent, contentDisposition, mimeType, _ ->
            val cleanUrl = downloadUrl?.trim() ?: return@setDownloadListener
            if (!isValidHttpUrl(cleanUrl)) {
                return@setDownloadListener
            }
            val cookie = getCookieForTabUi(cleanUrl, isPrivate)
            val referer = this.url ?: viewModel.pageUrlSnapshot(tabId)
            val sourcePage = viewModel.pageUrlSnapshot(tabId).takeIf { it.isNotBlank() } ?: this.url
            val resolvedUserAgent = userAgent?.trim()?.takeIf { it.isNotEmpty() }
                ?: settings.userAgentString?.trim()?.takeIf { it.isNotEmpty() }
                ?: tabUserAgentByTab[tabId]
                ?: BrowserUserAgentProvider.getUserAgent(context, isDesktopMode)
            val guessedName = runCatching {
                URLUtil.guessFileName(cleanUrl, contentDisposition, mimeType)
            }.getOrNull()?.takeIf { it.isNotBlank() }

            onDownloadIntercepted(
                PrefilledDownloadRequest(
                    url = cleanUrl,
                    suggestedFileName = guessedName,
                    cookie = cookie,
                    referer = referer,
                    userAgent = resolvedUserAgent,
                    sourceLabel = context.getString(R.string.source_browser_direct),
                    sourcePageUrl = sourcePage
                )
            )
        }
    }
}

@UiThread
private fun getCookieForTabUi(url: String, isPrivate: Boolean): String? {
    if (!isPrivate) {
        return runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    }
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
        return null
    }
    return runCatching {
        ProfileStore.getInstance()
            .getProfile(BrowserViewModel.PRIVATE_PROFILE_NAME)
            ?.cookieManager
            ?.getCookie(url)
    }.getOrNull()
}

private fun handleCapturedPopupUrl(
    context: Context,
    parentTabId: String,
    parentIsPrivate: Boolean,
    parentPageUrl: String,
    targetUrl: String,
    scheme: String?,
    viewModel: BrowserViewModel,
    silentBlock: Boolean = false
) {
    val lowerScheme = scheme?.lowercase(Locale.US)
    val isAdBlockEffective = viewModel.isAdBlockerEffectiveForTab(parentTabId, parentPageUrl)
    if (AdBlocker.isBlockedExternalScheme(lowerScheme)) {
        if (lowerScheme == "intent") {
            val safeFallback = AdBlocker.extractSafeIntentFallbackUrl(targetUrl)
            if (safeFallback != null &&
                (!isAdBlockEffective ||
                    (!AdBlocker.isAdUrl(safeFallback) &&
                        !AdBlocker.isSpamRedirectUrl(safeFallback) &&
                        !AdBlocker.isSuspiciousPopunderUrl(safeFallback, parentPageUrl)))
            ) {
                viewModel.createNewTab(
                    initialUrl = safeFallback,
                    switchToTab = true,
                    isPrivate = parentIsPrivate
                )
                return
            }
        }
        if (isAdBlockEffective) {
            viewModel.onAdBlocked(parentTabId)
            val initiatorHost = AdBlocker.extractHost(parentPageUrl) ?: parentPageUrl.ifBlank { "<unknown>" }
            AppLog.d(
                ADBLOCK_DEBUG_TAG,
                "Blocked popup external scheme [tab=$parentTabId, scheme=$lowerScheme, initiator=$initiatorHost, target=$targetUrl]"
            )
            if (!silentBlock) {
                viewModel.showSnackbar(
                    message = context.getString(R.string.browser_popup_blocked),
                    isAdBlockNotice = true,
                    tabId = parentTabId,
                    hostOrUrl = parentPageUrl
                )
            }
        }
        return
    }

    if (isAdBlockEffective &&
        (AdBlocker.isAdUrl(targetUrl) ||
            AdBlocker.isSpamRedirectUrl(targetUrl) ||
            AdBlocker.isSuspiciousPopunderUrl(targetUrl, parentPageUrl))
    ) {
        viewModel.onAdBlocked(parentTabId)
        val initiatorHost = AdBlocker.extractHost(parentPageUrl) ?: parentPageUrl.ifBlank { "<unknown>" }
        AppLog.d(
            ADBLOCK_DEBUG_TAG,
            "Blocked popup ad/popunder URL [tab=$parentTabId, initiator=$initiatorHost, target=$targetUrl]"
        )
        if (!silentBlock) {
            viewModel.showSnackbar(
                message = context.getString(R.string.browser_popup_blocked),
                isAdBlockNotice = true,
                tabId = parentTabId,
                hostOrUrl = parentPageUrl
            )
        }
        return
    }

    if (isValidHttpUrl(targetUrl)) {
        viewModel.createNewTab(
            initialUrl = targetUrl,
            switchToTab = true,
            isPrivate = parentIsPrivate
        )
    }
}

private fun applyDesktopModeSettings(webView: WebView, isDesktopMode: Boolean): String {
    val resolvedUserAgent = BrowserUserAgentProvider.getUserAgent(
        context = webView.context,
        isDesktopMode = isDesktopMode
    )
    webView.settings.apply {
        userAgentString = resolvedUserAgent
        useWideViewPort = true
        loadWithOverviewMode = true
    }
    return resolvedUserAgent
}

private fun applyWebDarkModeSettings(
    webView: WebView,
    enabled: Boolean,
    injectCssNow: Boolean
) {
    val nativeMode = WebDarkModeScriptHelper.applyNativeDarkening(webView.settings, enabled)
    if (injectCssNow) {
        val script = if (enabled) {
            WebDarkModeScriptHelper.buildEnableScript(nativeMode)
        } else {
            WebDarkModeScriptHelper.buildDisableScript()
        }
        webView.evaluateJavascript(script, null)
    }
}

private object DetachedWebViewClient : WebViewClient() {
    override fun onRenderProcessGone(
        view: WebView?,
        detail: RenderProcessGoneDetail?
    ): Boolean {
        AppLog.w(
            DEBUG_TAG,
            "Detached WebView renderer gone (didCrash=${detail?.didCrash()})"
        )
        view?.let { v ->
            (v.parent as? ViewGroup)?.removeView(v)
            runCatching { v.destroy() }
        }
        return true
    }
}

private class AdBlockJsBridge(
    private val tabId: String,
    private val viewModel: BrowserViewModel
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lastNotifyMs = java.util.concurrent.atomic.AtomicLong(0L)

    @Suppress("unused")
    @JavascriptInterface
    fun notifyBlocked(kind: String?) {
        val now = android.os.SystemClock.elapsedRealtime()
        val prev = lastNotifyMs.get()
        if (now - prev < MIN_NOTIFY_INTERVAL_MS || !lastNotifyMs.compareAndSet(prev, now)) {
            return
        }
        val currentPageUrl = viewModel.pageUrlSnapshot(tabId)
        if (viewModel.isAdBlockerEffectiveForTab(tabId, currentPageUrl)) {
            mainHandler.post {
                val latestPageUrl = viewModel.pageUrlSnapshot(tabId)
                if (viewModel.isAdBlockerEffectiveForTab(tabId, latestPageUrl)) {
                    viewModel.onAdBlocked(tabId)
                    val initiatorHost = AdBlocker.extractHost(latestPageUrl) ?: latestPageUrl.ifBlank { "<unknown>" }
                    AppLog.d(
                        ADBLOCK_DEBUG_TAG,
                        "AntiPopunder JS blocked [tab=$tabId, kind=${kind ?: "popunder"}, initiator=$initiatorHost]"
                    )
                }
            }
        }
    }

    companion object {
        private const val MIN_NOTIFY_INTERVAL_MS = 200L
    }
}

@SuppressLint("ClickableViewAccessibility")
private fun destroyWebViewSafely(webView: WebView) {
    runCatching {
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.removeJavascriptInterface(AntiPopunderScript.JS_BRIDGE_NAME)
        webView.setOnTouchListener(null)
        webView.setOnLongClickListener(null)
        webView.setFindListener(null)
        webView.setDownloadListener(null)
        webView.webChromeClient = null
        webView.webViewClient = DetachedWebViewClient
        webView.clearHistory()
        webView.removeAllViews()
        webView.destroy()
    }
}

private fun isValidHttpUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    return url.startsWith("http://", ignoreCase = true) ||
        url.startsWith("https://", ignoreCase = true)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun RendererCrashedOverlay(
    url: String,
    onReload: () -> Unit,
    onGoHome: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                border = SdmTheme.cardBorder
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        modifier = Modifier.size(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = SdmTheme.colors.warningContainer
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = SdmTheme.colors.warning,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.browser_renderer_crashed_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )

                    Text(
                        text = stringResource(R.string.browser_renderer_crashed_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    if (url.isNotBlank()) {
                        Text(
                            text = AdBlocker.extractHost(url) ?: url,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onGoHome,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(text = stringResource(R.string.browser_grid_home))
                        }
                        Button(
                            onClick = onReload,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(text = stringResource(R.string.browser_renderer_crashed_reload))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrowserPageErrorOverlay(
    error: BrowserPageError,
    canGoBack: Boolean,
    onRetry: () -> Unit,
    onGoBack: () -> Unit
) {
    val icon: ImageVector
    val iconContainerColor: Color
    val iconTint: Color
    val titleRes: Int
    val descRes: Int

    when (error.kind) {
        BrowserErrorKind.NETWORK -> {
            icon = Icons.Rounded.WifiOff
            iconContainerColor = MaterialTheme.colorScheme.errorContainer
            iconTint = MaterialTheme.colorScheme.onErrorContainer
            titleRes = R.string.browser_error_network_title
            descRes = R.string.browser_error_network_desc
        }
        BrowserErrorKind.SSL_INTERCEPTED -> {
            icon = Icons.Rounded.GppBad
            iconContainerColor = SdmTheme.colors.warningContainer
            iconTint = SdmTheme.colors.onWarningContainer
            titleRes = R.string.browser_error_ssl_title
            descRes = R.string.browser_error_ssl_desc
        }
        BrowserErrorKind.TIMEOUT -> {
            icon = Icons.Rounded.TimerOff
            iconContainerColor = SdmTheme.colors.warningContainer
            iconTint = SdmTheme.colors.onWarningContainer
            titleRes = R.string.browser_error_timeout_title
            descRes = R.string.browser_error_timeout_desc
        }
        BrowserErrorKind.BLOCKED -> {
            icon = Icons.Rounded.Block
            iconContainerColor = MaterialTheme.colorScheme.secondaryContainer
            iconTint = MaterialTheme.colorScheme.onSecondaryContainer
            titleRes = R.string.browser_error_blocked_title
            descRes = R.string.browser_error_blocked_desc
        }
    }

    val hostDisplay = remember(error.url) {
        AdBlocker.extractHost(error.url) ?: error.url.trim()
    }
    val diagnosticCode = remember(error.detail, error.errorCode) {
        error.detail?.trim()?.takeIf { it.isNotEmpty() }
            ?: error.errorCode?.toString()
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag(BROWSER_ERROR_OVERLAY_TEST_TAG),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            OutlinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 440.dp),
                shape = RoundedCornerShape(20.dp),
                border = SdmTheme.cardBorder
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        modifier = Modifier.size(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = iconContainerColor
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    Text(
                        text = stringResource(titleRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )

                    Text(
                        text = stringResource(descRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    if (hostDisplay.isNotBlank()) {
                        Text(
                            text = hostDisplay,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }

                    if (!diagnosticCode.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.browser_error_code_label, diagnosticCode),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onGoBack,
                            enabled = canGoBack,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(BROWSER_ERROR_BACK_BUTTON_TEST_TAG),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(text = stringResource(R.string.browser_error_go_back))
                        }
                        Button(
                            onClick = onRetry,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(BROWSER_ERROR_RETRY_BUTTON_TEST_TAG),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(text = stringResource(R.string.browser_error_retry))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewTabSpeedDialPage(
    bookmarks: List<BookmarkEntity>,
    isPrivate: Boolean,
    isMultiProfileSupported: Boolean,
    bottomNavOverlayPadding: Dp,
    onOpenUrl: (String) -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (isPrivate) {
                Spacer(modifier = Modifier.height(8.dp))

                // Private Mode Notice Card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = SdmTheme.colors.privateContainer,
                    border = BorderStroke(1.dp, SdmTheme.colors.privateAccent.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VisibilityOff,
                            contentDescription = null,
                            tint = SdmTheme.colors.privateAccent,
                            modifier = Modifier.size(26.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.browser_private_new_tab_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = SdmTheme.colors.onPrivateContainer
                            )
                            Text(
                                text = if (isMultiProfileSupported) {
                                    stringResource(R.string.browser_private_new_tab_desc)
                                } else {
                                    stringResource(R.string.browser_private_new_tab_desc_limited)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = SdmTheme.colors.onPrivateContainer.copy(alpha = 0.78f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
            } else {
                Spacer(modifier = Modifier.height(24.dp))
            }

            Image(
                painter = painterResource(R.drawable.ic_brand_logo),
                contentDescription = stringResource(R.string.app_name),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(12.dp))
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = stringResource(R.string.browser_brand_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = stringResource(R.string.browser_brand_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(22.dp))

            // Quick Shortcut Chips
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuickShortcutPill(
                    icon = Icons.Rounded.Public,
                    label = stringResource(R.string.browser_shortcut_google),
                    onClick = { onOpenUrl(BrowserViewModel.DEFAULT_HOME_URL) }
                )
                QuickShortcutPill(
                    icon = Icons.Rounded.Bookmarks,
                    label = stringResource(R.string.browser_shortcut_bookmarks, bookmarks.size),
                    onClick = onOpenBookmarks
                )
                QuickShortcutPill(
                    icon = Icons.Rounded.History,
                    label = stringResource(R.string.browser_shortcut_history),
                    onClick = onOpenHistory
                )
            }

            Spacer(modifier = Modifier.height(28.dp))

            // Saved Bookmarks Section
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.browser_bookmarks_section),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (bookmarks.isNotEmpty()) {
                    TextButton(onClick = onOpenBookmarks) {
                        Text(stringResource(R.string.action_manage))
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (bookmarks.isEmpty()) {
                OutlinedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    border = SdmTheme.cardBorder
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bookmark,
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                        Text(
                            text = stringResource(R.string.browser_bookmarks_empty_title),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = stringResource(R.string.browser_bookmarks_empty_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    bookmarks.take(8).chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            pair.forEach { bookmark ->
                                SpeedDialBookmarkCard(
                                    bookmark = bookmark,
                                    onClick = { onOpenUrl(bookmark.url) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            Spacer(
                modifier = Modifier
                    .navigationBarsPadding()
                    .height(32.dp + bottomNavOverlayPadding)
            )
        }
    }
}

@Composable
private fun QuickShortcutPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.heightIn(min = 48.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.tabular(),
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

@Composable
private fun SpeedDialBookmarkCard(
    bookmark: BookmarkEntity,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val domain = AdBlocker.extractHost(bookmark.url) ?: bookmark.url
    val initialChar = (bookmark.title.trim().firstOrNull() ?: domain.firstOrNull() ?: 'W')
        .uppercaseChar()

    OutlinedCard(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        border = SdmTheme.cardBorder
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                modifier = Modifier.size(34.dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = initialChar.toString(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = bookmark.title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = domain,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BrowserCompactSnackbar(
    message: String,
    actionLabel: String?,
    onActionClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = SdmTheme.cardBorder,
        shadowElevation = 0.dp,
        modifier = Modifier.widthIn(max = 360.dp)
    ) {
        Row(
            modifier = Modifier.padding(
                start = 16.dp,
                end = if (actionLabel != null) 8.dp else 16.dp,
                top = if (actionLabel != null) 4.dp else 12.dp,
                bottom = if (actionLabel != null) 4.dp else 12.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (actionLabel != null) {
                TextButton(
                    onClick = onActionClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

private fun printWebPageAsPdf(
    context: Context,
    webView: WebView?,
    pageTitle: String,
    pageUrl: String
): Boolean {
    if (webView == null || pageUrl.isBlank()) return false
    val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        ?: return false
    val rawTitle = pageTitle.trim().ifEmpty {
        AdBlocker.extractHost(pageUrl) ?: "WebPage"
    }
    val safeJobName = AutoOrganizeFolderHelper.sanitizeFolderName(
        rawName = rawTitle,
        fallback = "SpeedBrowser_Page"
    )
    return runCatching {
        val adapter = webView.createPrintDocumentAdapter(safeJobName)
        printManager.print(safeJobName, adapter, PrintAttributes.Builder().build())
        true
    }.onFailure { e ->
        AppLog.w(DEBUG_TAG, "Gagal memulai PrintManager untuk $pageUrl: ${e.message}")
    }.getOrDefault(false)
}

internal const val BROWSER_ERROR_OVERLAY_TEST_TAG = "browser_page_error_overlay"
internal const val BROWSER_ERROR_RETRY_BUTTON_TEST_TAG = "browser_page_error_retry"
internal const val BROWSER_ERROR_BACK_BUTTON_TEST_TAG = "browser_page_error_go_back"

private const val DEBUG_TAG = "SDM_BROWSER"
private const val ADBLOCK_DEBUG_TAG = "SDM_ADBLOCK"
private const val MAX_LIVE_WEBVIEWS = 4
private const val TEMP_POPUP_WEBVIEW_TIMEOUT_MS = 4_000L
private const val MAX_HEADLESS_POPUP_REDIRECT_HOPS = 3
private const val AD_BLOCK_SNACKBAR_DURATION_MS = 1_800L
private const val DEFAULT_SNACKBAR_DURATION_MS = 2_400L
private const val TAB_THUMBNAIL_CAPTURE_DEBOUNCE_MS = 250L

/**
 * Lightweight FrameLayout container for WebViews that implements safe Pull-to-Refresh:
 * - Only intercepts single-finger downward drags when the active WebView is strictly at `scrollY == 0`
 *   and pull-to-refresh is enabled (not on New Tab Page, error overlay, or fullscreen video).
 * - Never intercepts horizontal swipes, pinch-zoom, or vertical scrolling when `scrollY > 0`.
 */
@SuppressLint("ViewConstructor")
private class PullToRefreshWebViewContainer(
    context: Context,
    private val isPullEnabled: () -> Boolean,
    private val activeWebViewProvider: () -> WebView?,
    private val onPullProgress: (progress: Float, isReady: Boolean) -> Unit,
    private val onRefreshTriggered: () -> Unit
) : FrameLayout(context) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val triggerThresholdPx = 80f * context.resources.displayMetrics.density
    private val maxPullPx = triggerThresholdPx * 1.45f

    private var downX = 0f
    private var downY = 0f
    private var isDragging = false
    private var currentPullPx = 0f

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isPullEnabled()) {
            resetPullIfNeeded()
            return false
        }
        val activeWebView = activeWebViewProvider()
        if (activeWebView == null || activeWebView.scrollY != 0) {
            resetPullIfNeeded()
            return false
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                isDragging = false
                currentPullPx = 0f
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                resetPullIfNeeded()
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (ev.pointerCount > 1) {
                    resetPullIfNeeded()
                    return false
                }
                val dy = ev.y - downY
                val dx = ev.x - downX
                if (dy > touchSlop && dy > kotlin.math.abs(dx) * 1.5f && activeWebView.scrollY == 0) {
                    isDragging = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                resetPullIfNeeded()
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isDragging) return super.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1) {
                    resetPullIfNeeded()
                    return false
                }
                val dy = (event.y - downY).coerceAtLeast(0f)
                currentPullPx = (dy * 0.5f).coerceAtMost(maxPullPx)
                val progress = (currentPullPx / triggerThresholdPx).coerceIn(0f, 1.25f)
                onPullProgress(progress, currentPullPx >= triggerThresholdPx)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val shouldTrigger = currentPullPx >= triggerThresholdPx
                resetPullIfNeeded()
                if (shouldTrigger) {
                    onRefreshTriggered()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                resetPullIfNeeded()
                return true
            }
        }
        return true
    }

    private fun resetPullIfNeeded() {
        val hadProgress = isDragging || currentPullPx > 0f
        isDragging = false
        currentPullPx = 0f
        if (hadProgress) {
            onPullProgress(0f, false)
        }
    }
}
