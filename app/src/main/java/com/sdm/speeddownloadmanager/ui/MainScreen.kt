package com.sdm.speeddownloadmanager.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.browser.BrowserViewModel
import com.sdm.speeddownloadmanager.browser.DetectedMediaItem
import com.sdm.speeddownloadmanager.browser.InAppBrowserScreen
import com.sdm.speeddownloadmanager.engine.extractor.ExtractorUrlRouter
import com.sdm.speeddownloadmanager.engine.extractor.UrlRoute
import com.sdm.speeddownloadmanager.ui.components.SdmGlidingPillTrack
import com.sdm.speeddownloadmanager.ui.components.SdmMotionDefaults
import com.sdm.speeddownloadmanager.ui.downloads.BatchImportSheet
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorEvent
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorSheet
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorViewModel
import com.sdm.speeddownloadmanager.ui.extractor.formatExtractorEnqueuedMessage
import com.sdm.speeddownloadmanager.ui.settings.SettingsDestination
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val FloatingDockHeight = 60.dp
private val FloatingDockHorizontalPadding = 16.dp
private val FloatingDockBottomPadding = 12.dp
private val FloatingDockGap = 12.dp
private val FloatingDockCapsuleMaxWidth = 336.dp
private val FloatingDockMaxRowWidth =
    FloatingDockCapsuleMaxWidth + FloatingDockGap + FloatingDockHeight
private val MainBottomNavHeight = 84.dp
private const val FLOATING_NAV_HIGHLIGHT_ALPHA = 0.16f
private val FloatingNavBadgeHeight = 16.dp
private val FloatingNavBadgeCutoutWidth = 1.5.dp
private val MainNavEmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)

private data class MainChromeState(
    val activeCount: Int = 0,
    val isMultiSelectMode: Boolean = false,
    val reAuthTarget: SmartReAuthTarget? = null,
    val snackbarEvent: SnackbarEvent? = null
)

private data class MainBrowserChromeState(
    val isNewTabPage: Boolean = true,
    val isFullscreenVideo: Boolean = false,
    val isTabSwitcherVisible: Boolean = false,
    val detectedLinksCount: Int = 0
)

private data class MainDialogsState(
    val isAddDialogVisible: Boolean = false,
    val prefilledAddRequest: PrefilledDownloadRequest? = null,
    val defaultThreadCount: Int = 4,
    val autoCategorizeEnabled: Boolean = true,
    val autoOrganizeByFileType: Boolean = false,
    val isBatchDialogVisible: Boolean = false,
    val isScheduleDialogVisible: Boolean = false,
    val scheduleDialogTarget: ScheduleDialogTarget = ScheduleDialogTarget.GlobalQueue,
    val scheduledStartTimeMs: Long? = null,
    val wifiOnly: Boolean = false,
    val hlsDialogState: HlsDialogState? = null,
    val dashDialogState: DashDialogState? = null,
    val zipPeekState: ZipPeekState? = null,
    val refreshUrlTarget: DownloadItemUiModel? = null,
    val refreshUrlDialogState: RefreshUrlDialogState = RefreshUrlDialogState()
)

@Composable
fun MainScreen(
    downloadViewModel: DownloadViewModel,
    browserViewModel: BrowserViewModel,
    settingsViewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
    videoExtractorViewModel: VideoExtractorViewModel? = null
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    // Direct 0ms active tab flow bypassing the heavy uiState combine() pipeline
    val activeTab by downloadViewModel.activeMainTabFlow.collectAsStateWithLifecycle()
    val pendingSharedUrlEvent by downloadViewModel.pendingSharedUrlEvent.collectAsStateWithLifecycle()

    LaunchedEffect(pendingSharedUrlEvent?.id) {
        val event = pendingSharedUrlEvent ?: return@LaunchedEffect
        if (videoExtractorViewModel != null &&
            ExtractorUrlRouter.classifyUrl(event.url) == UrlRoute.EXTRACTOR_PLATFORM
        ) {
            val extractedUrl = downloadViewModel.consumeSharedUrlEventForExtractor(event.id)
            if (extractedUrl != null) {
                videoExtractorViewModel.openForUrl(extractedUrl)
            }
        } else {
            downloadViewModel.consumeSharedUrlEvent(event.id)
        }
    }

    // Isolate lightweight navigation/chrome state slices so 500ms download progress ticks
    // do not recompose MainScreen, InAppBrowserScreen, or SettingsRoute.
    val chromeStateFlow = remember(downloadViewModel) {
        downloadViewModel.uiState
            .map { state ->
                MainChromeState(
                    activeCount = state.activeCount,
                    isMultiSelectMode = state.isMultiSelectMode,
                    reAuthTarget = state.reAuthTarget,
                    snackbarEvent = state.snackbarEvent
                )
            }
            .distinctUntilChanged()
    }
    val chromeState by chromeStateFlow.collectAsStateWithLifecycle(initialValue = MainChromeState())

    val browserChromeStateFlow = remember(browserViewModel) {
        browserViewModel.uiState
            .map { state ->
                MainBrowserChromeState(
                    isNewTabPage = state.activeTab.isNewTabPage,
                    isFullscreenVideo = state.isFullscreenVideo,
                    isTabSwitcherVisible = state.isTabSwitcherVisible,
                    detectedLinksCount = state.detectedLinks.size
                )
            }
            .distinctUntilChanged()
    }
    val browserChromeState by browserChromeStateFlow.collectAsStateWithLifecycle(
        initialValue = MainBrowserChromeState()
    )

    val snackbarHostState = remember { SnackbarHostState() }
    val downloadListState = rememberLazyListState()

    // Stable remembered callbacks for child screens & floating navigation dock
    val onOpenDownloadsTab = remember(downloadViewModel) {
        { downloadViewModel.selectMainTab(MainNavigationTab.DOWNLOADS) }
    }
    val onOpenBrowserTab = remember(downloadViewModel) {
        { downloadViewModel.selectMainTab(MainNavigationTab.BROWSER) }
    }
    val onOpenSettingsTab = remember(downloadViewModel) {
        { downloadViewModel.selectMainTab(MainNavigationTab.SETTINGS) }
    }
    val onOpenAddDownloadDialog = remember(downloadViewModel) {
        { downloadViewModel.openAddDialog() }
    }
    val onCancelReAuth = remember(downloadViewModel) {
        downloadViewModel::cancelSmartReAuth
    }
    val onReAuthCaptured = remember(downloadViewModel) {
        { newUrl: String, cookie: String?, referer: String?, userAgent: String? ->
            downloadViewModel.completeSmartReAuth(newUrl, cookie, referer, userAgent)
        }
    }
    val onRequestDownload = remember(downloadViewModel) {
        { prefilled: PrefilledDownloadRequest ->
            downloadViewModel.requestDownload(prefilled)
        }
    }
    val onRequestBatchDownload = remember(downloadViewModel) {
        { prefilledList: List<PrefilledDownloadRequest> ->
            downloadViewModel.addBatchPrefilledDownloads(prefilledList)
        }
    }
    val onDownloadSubtitleAsSrt = remember(downloadViewModel) {
        { subtitleItem: DetectedMediaItem ->
            downloadViewModel.downloadSubtitleAsSrt(subtitleItem)
        }
    }
    val onPeekZip = remember(downloadViewModel) {
        { url: String, cookie: String?, referer: String?, userAgent: String?, sourcePageUrl: String? ->
            downloadViewModel.peekZipArchive(url, cookie, referer, userAgent, sourcePageUrl)
        }
    }
    val onOpenVideoExtractor = remember(downloadViewModel, videoExtractorViewModel) {
        { url: String, headers: Map<String, String> ->
            downloadViewModel.closeAddDialog()
            videoExtractorViewModel?.openForUrl(url, headers)
            Unit
        }
    }
    val onOpenUrlInSpeedBrowser = remember(downloadViewModel, browserViewModel) {
        { url: String ->
            downloadViewModel.closeAddDialog()
            downloadViewModel.selectMainTab(MainNavigationTab.BROWSER)
            browserViewModel.navigateActiveTab(url)
        }
    }

    // Lazy-mount + keep-alive flags for all 3 top-level tabs so switching never recomposes from scratch
    var hasVisitedDownloads by rememberSaveable {
        mutableStateOf(activeTab == MainNavigationTab.DOWNLOADS)
    }
    var hasVisitedBrowser by rememberSaveable {
        mutableStateOf(activeTab == MainNavigationTab.BROWSER)
    }
    var hasVisitedSettings by rememberSaveable {
        mutableStateOf(activeTab == MainNavigationTab.SETTINGS)
    }
    var settingsDestination by rememberSaveable { mutableStateOf(SettingsDestination.HUB) }
    var settingsReturnDestination by rememberSaveable { mutableStateOf(SettingsDestination.HUB) }
    var settingsHighlightKey by rememberSaveable { mutableStateOf<String?>(null) }

    val pendingOpenAboutEvent by settingsViewModel.pendingOpenAboutEvent.collectAsStateWithLifecycle()
    LaunchedEffect(pendingOpenAboutEvent) {
        if (pendingOpenAboutEvent != null) {
            hasVisitedSettings = true
            settingsReturnDestination = SettingsDestination.HUB
            settingsDestination = SettingsDestination.ABOUT
            settingsHighlightKey = com.sdm.speeddownloadmanager.ui.settings.SettingsHighlightKeys.CHECK_UPDATES
            downloadViewModel.selectMainTab(MainNavigationTab.SETTINGS)
            settingsViewModel.consumePendingOpenAboutEvent(downloadViewModel::showMessage)
        }
    }

    val isDownloadsTab = activeTab == MainNavigationTab.DOWNLOADS
    val isBrowserTab = activeTab == MainNavigationTab.BROWSER
    val isSettingsTab = activeTab == MainNavigationTab.SETTINGS
    val isSettingsSubPage = isSettingsTab && settingsDestination != SettingsDestination.HUB

    // Hide main NavigationBar on loaded web pages, fullscreen HTML5 video, tab switcher, Settings sub-pages, or Downloads multi-select
    val showMainBottomNav = when (activeTab) {
        MainNavigationTab.BROWSER ->
            browserChromeState.isNewTabPage &&
                !browserChromeState.isFullscreenVideo &&
                !browserChromeState.isTabSwitcherVisible
        MainNavigationTab.SETTINGS -> !isSettingsSubPage
        MainNavigationTab.DOWNLOADS -> !chromeState.isMultiSelectMode
    }

    LaunchedEffect(activeTab) {
        when (activeTab) {
            MainNavigationTab.DOWNLOADS -> if (!hasVisitedDownloads) hasVisitedDownloads = true
            MainNavigationTab.BROWSER -> if (!hasVisitedBrowser) hasVisitedBrowser = true
            MainNavigationTab.SETTINGS -> if (!hasVisitedSettings) hasVisitedSettings = true
        }
    }

    // Automatically open the source page in Speed Browser when Smart Re-Auth is triggered
    val reAuthTarget = chromeState.reAuthTarget
    LaunchedEffect(reAuthTarget?.taskId, reAuthTarget?.sourcePageUrl, reAuthTarget?.startedAtMs) {
        if (reAuthTarget != null) {
            hasVisitedBrowser = true
            browserViewModel.clearDetectedLinks()
            browserViewModel.navigateActiveTab(reAuthTarget.sourcePageUrl)
        }
    }

    LaunchedEffect(chromeState.snackbarEvent?.id) {
        val event = chromeState.snackbarEvent ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        try {
            snackbarHostState.showSnackbar(event.message)
        } finally {
            downloadViewModel.consumeSnackbar(event.id)
        }
    }

    val downloadsLabel = stringResource(MainNavigationTab.DOWNLOADS.labelRes)
    val browserLabel = stringResource(MainNavigationTab.BROWSER.labelRes)
    val settingsLabel = stringResource(MainNavigationTab.SETTINGS.labelRes)

    // Parallel GPU-layer crossfades for all 3 persistent tabs (alpha read in graphicsLayer only)
    val tabCrossfadeSpec = remember {
        tween<Float>(durationMillis = 160, easing = FastOutSlowInEasing)
    }
    val downloadsAlphaState = animateFloatAsState(
        targetValue = if (isDownloadsTab) 1f else 0f,
        animationSpec = tabCrossfadeSpec,
        label = "downloads_tab_alpha"
    )
    val browserAlphaState = animateFloatAsState(
        targetValue = if (isBrowserTab) 1f else 0f,
        animationSpec = tabCrossfadeSpec,
        label = "browser_tab_alpha"
    )
    val settingsAlphaState = animateFloatAsState(
        targetValue = if (isSettingsTab) 1f else 0f,
        animationSpec = tabCrossfadeSpec,
        label = "settings_tab_alpha"
    )
    val isBrowserLayerVisible by remember(isBrowserTab) {
        derivedStateOf { isBrowserTab || browserAlphaState.value > 0.001f }
    }

    val hasBottomBarOverlay = showMainBottomNav || (isDownloadsTab && chromeState.isMultiSelectMode)
    val snackbarBottomOffsetState = animateDpAsState(
        targetValue = if (hasBottomBarOverlay) MainBottomNavHeight else 0.dp,
        animationSpec = tween(durationMillis = 260, easing = MainNavEmphasizedDecelerate),
        label = "main_snackbar_bottom_offset"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // 1. Persistent Downloads layer
        if (hasVisitedDownloads || isDownloadsTab) {
            Surface(
                modifier = Modifier.tabLayer(
                    isActive = isDownloadsTab,
                    alphaState = downloadsAlphaState
                ),
                color = MaterialTheme.colorScheme.background
            ) {
                DownloadListRoute(
                    viewModel = downloadViewModel,
                    onOpenBrowser = onOpenBrowserTab,
                    onOpenVideoExtractor = videoExtractorViewModel?.let { vm ->
                        { url: String -> vm.openForUrl(url) }
                    },
                    listState = downloadListState,
                    showDialogsAndSnackbar = false,
                    isTabActive = isDownloadsTab,
                    bottomBarPadding = MainBottomNavHeight,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // 2. Persistent Browser layer (WebView remains attached across tab switches)
        if (hasVisitedBrowser || isBrowserTab) {
            InAppBrowserScreen(
                viewModel = browserViewModel,
                isVisible = isBrowserTab,
                keepWebViewVisible = isBrowserLayerVisible,
                bottomNavOverlayPadding = MainBottomNavHeight,
                activeDownloadsCount = chromeState.activeCount,
                onOpenDownloadsTab = onOpenDownloadsTab,
                onOpenSettingsTab = onOpenSettingsTab,
                onOpenSearchSettings = {
                    hasVisitedSettings = true
                    settingsReturnDestination = SettingsDestination.HUB
                    settingsDestination = SettingsDestination.BROWSER_PRIVACY
                    settingsHighlightKey = com.sdm.speeddownloadmanager.ui.settings.SettingsHighlightKeys.SEARCH_ENGINE
                    downloadViewModel.selectMainTab(MainNavigationTab.SETTINGS)
                },
                reAuthTarget = reAuthTarget,
                onCancelReAuth = onCancelReAuth,
                onReAuthCaptured = onReAuthCaptured,
                onRequestDownload = onRequestDownload,
                onRequestBatchDownload = onRequestBatchDownload,
                onDownloadSubtitleAsSrt = onDownloadSubtitleAsSrt,
                onPeekZip = onPeekZip,
                onOpenVideoExtractor = onOpenVideoExtractor,
                modifier = Modifier.tabLayer(
                    isActive = isBrowserTab,
                    alphaState = browserAlphaState
                )
            )
        }

        // 3. Persistent Settings layer
        if (hasVisitedSettings || isSettingsTab) {
            SettingsRoute(
                viewModel = settingsViewModel,
                currentDestination = settingsDestination,
                highlightKey = settingsHighlightKey,
                onNavigateTo = { destination, highlightKey ->
                    settingsReturnDestination = if (
                        destination == SettingsDestination.ADBLOCK_FILTERS &&
                        settingsDestination == SettingsDestination.BROWSER_PRIVACY
                    ) {
                        SettingsDestination.BROWSER_PRIVACY
                    } else {
                        SettingsDestination.HUB
                    }
                    settingsDestination = destination
                    settingsHighlightKey = highlightKey
                },
                onNavigateBack = {
                    val backTarget = if (settingsDestination == SettingsDestination.ADBLOCK_FILTERS) {
                        settingsReturnDestination
                    } else {
                        SettingsDestination.HUB
                    }
                    settingsDestination = backTarget
                    settingsReturnDestination = SettingsDestination.HUB
                    settingsHighlightKey = null
                },
                onClearHighlight = { settingsHighlightKey = null },
                onShowMessage = downloadViewModel::showMessage,
                isTabActive = isSettingsTab,
                bottomBarPadding = MainBottomNavHeight,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                modifier = Modifier.tabLayer(
                    isActive = isSettingsTab,
                    alphaState = settingsAlphaState
                )
            )
        }

        // 4. Global SnackbarHost above NavigationBar overlay
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .graphicsLayer {
                    translationY = -snackbarBottomOffsetState.value.toPx()
                }
                .zIndex(2f)
        )

        // 5. Floating 3+1 Dock (3-Tab Capsule + Detached '+' Action Button) on its own overlay layer
        AnimatedVisibility(
            visible = showMainBottomNav,
            enter = slideInVertically(
                animationSpec = tween(durationMillis = 280, easing = MainNavEmphasizedDecelerate),
                initialOffsetY = { fullHeight -> fullHeight }
            ) + fadeIn(animationSpec = tween(durationMillis = 180)),
            exit = slideOutVertically(
                animationSpec = tween(durationMillis = 240, easing = MainNavEmphasizedDecelerate),
                targetOffsetY = { fullHeight -> fullHeight }
            ) + fadeOut(animationSpec = tween(durationMillis = 140)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(
                    start = FloatingDockHorizontalPadding,
                    end = FloatingDockHorizontalPadding,
                    bottom = FloatingDockBottomPadding
                )
                .zIndex(3f)
        ) {
            FloatingSdmNavigationDock(
                activeTab = activeTab,
                activeDownloadCount = chromeState.activeCount,
                detectedLinksCount = browserChromeState.detectedLinksCount,
                showAddAction = isDownloadsTab && !chromeState.isMultiSelectMode,
                downloadsLabel = downloadsLabel,
                browserLabel = browserLabel,
                settingsLabel = settingsLabel,
                onSelectDownloads = onOpenDownloadsTab,
                onSelectBrowser = onOpenBrowserTab,
                onSelectSettings = onOpenSettingsTab,
                onAddDownloadClick = onOpenAddDownloadDialog
            )
        }
    }

    MainDialogsHost(
        downloadViewModel = downloadViewModel,
        onOpenVideoExtractor = onOpenVideoExtractor,
        onOpenInSpeedBrowser = onOpenUrlInSpeedBrowser
    )

    if (videoExtractorViewModel != null) {
        val extractorUiState by videoExtractorViewModel.uiState.collectAsStateWithLifecycle()
        val thumbnailClient = remember(context) {
            (context.applicationContext as? SpeedDownloadApp)?.okHttpClientProvider?.resolveClient()
        }

        LaunchedEffect(extractorUiState.isVisible) {
            if (extractorUiState.isVisible) {
                videoExtractorViewModel.prewarmWorker()
            }
        }

        LaunchedEffect(extractorUiState.pendingEvent) {
            when (val event = extractorUiState.pendingEvent) {
                is VideoExtractorEvent.DownloadEnqueued -> {
                    val message = formatExtractorEnqueuedMessage(resources, event)
                    downloadViewModel.showMessage(message)
                    videoExtractorViewModel.consumeEvent()
                }

                is VideoExtractorEvent.OpenInBrowserRequested -> {
                    hasVisitedBrowser = true
                    downloadViewModel.selectMainTab(MainNavigationTab.BROWSER)
                    browserViewModel.navigateActiveTab(event.url)
                    videoExtractorViewModel.consumeEvent()
                }

                is VideoExtractorEvent.SubtitleDownloaded -> {
                    downloadViewModel.showMessage(
                        resources.getString(
                            R.string.extractor_subtitle_saved_snackbar,
                            event.fileName,
                            event.displayPath
                        )
                    )
                    videoExtractorViewModel.consumeEvent()
                }

                is VideoExtractorEvent.SubtitleDownloadFailed -> {
                    downloadViewModel.showMessage(
                        resources.getString(
                            R.string.extractor_subtitle_failed_snackbar,
                            event.message
                        )
                    )
                    videoExtractorViewModel.consumeEvent()
                }

                null -> Unit
            }
        }

        val extractorWifiOnly by remember(downloadViewModel) {
            downloadViewModel.uiState
                .map { it.wifiOnly }
                .distinctUntilChanged()
        }.collectAsStateWithLifecycle(initialValue = false)

        VideoExtractorSheet(
            uiState = extractorUiState,
            thumbnailClient = thumbnailClient,
            onDismiss = videoExtractorViewModel::dismiss,
            onInstallClick = videoExtractorViewModel::installYtDlp,
            onCancelLookup = videoExtractorViewModel::cancelLookup,
            onRetryLookup = videoExtractorViewModel::retryLookup,
            onOpenInSpeedBrowser = videoExtractorViewModel::requestOpenInSpeedBrowser,
            onFileNameChange = videoExtractorViewModel::updateFileName,
            onSelectQualityPreset = videoExtractorViewModel::selectQualityPreset,
            onDownloadSingleNow = { videoExtractorViewModel.downloadSingleVideo(startImmediately = true) },
            onSaveSingleForLater = { videoExtractorViewModel.downloadSingleVideo(startImmediately = false) },
            onTogglePlaylistItem = videoExtractorViewModel::togglePlaylistItem,
            onSelectAllPlaylist = videoExtractorViewModel::selectAllPlaylistItems,
            onDeselectAllPlaylist = videoExtractorViewModel::deselectAllPlaylistItems,
            onLoadMorePlaylist = videoExtractorViewModel::loadMorePlaylistItems,
            onDownloadSelectedPlaylist = {
                videoExtractorViewModel.downloadSelectedPlaylistItems(startImmediately = true)
            },
            onSaveSelectedPlaylistForLater = {
                videoExtractorViewModel.downloadSelectedPlaylistItems(startImmediately = false)
            },
            onTogglePhotoItem = videoExtractorViewModel::togglePhotoItem,
            onSelectAllPhotos = videoExtractorViewModel::selectAllPhotoItems,
            onClearPhotoSelection = videoExtractorViewModel::clearPhotoSelection,
            onDownloadSelectedPhotos = {
                videoExtractorViewModel.downloadSelectedPhotos(startImmediately = true)
            },
            onDownloadGalleryAudio = {
                videoExtractorViewModel.downloadGalleryBackgroundAudio(startImmediately = true)
            },
            onChooseSingleVideoFromPlaylist = videoExtractorViewModel::chooseSingleVideoFromPlaylistUrl,
            onChooseFullPlaylist = videoExtractorViewModel::chooseFullPlaylistFromUrl,
            onDownloadAudioOnlyNow = {
                videoExtractorViewModel.downloadAudioOnlyNow(startImmediately = true)
            },
            onSelectSubtitleLanguage = videoExtractorViewModel::selectSubtitleTrack,
            onDownloadSubtitleOnly = videoExtractorViewModel::downloadSelectedSubtitleOnly,
            wifiOnlyDefault = extractorWifiOnly,
            onScheduleSingleVideo = videoExtractorViewModel::scheduleSingleVideo,
            onScheduleSelectedPlaylist = videoExtractorViewModel::scheduleSelectedPlaylistItems
        )
    }
}

private fun Modifier.tabLayer(
    isActive: Boolean,
    alphaState: State<Float>
): Modifier = this
    .fillMaxSize()
    .zIndex(if (isActive) 1f else 0f)
    .graphicsLayer {
        alpha = alphaState.value
    }
    .then(
        if (isActive) {
            Modifier
        } else {
            Modifier
                .clearAndSetSemantics { hideFromAccessibility() }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
        }
    )

@Composable
internal fun FloatingSdmNavigationDock(
    activeTab: MainNavigationTab,
    activeDownloadCount: Int,
    detectedLinksCount: Int,
    showAddAction: Boolean,
    downloadsLabel: String,
    browserLabel: String,
    settingsLabel: String,
    onSelectDownloads: () -> Unit,
    onSelectBrowser: () -> Unit,
    onSelectSettings: () -> Unit,
    onAddDownloadClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier.widthIn(max = FloatingDockMaxRowWidth),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FloatingNavCapsule(
                activeTab = activeTab,
                activeDownloadCount = activeDownloadCount,
                detectedLinksCount = detectedLinksCount,
                downloadsLabel = downloadsLabel,
                browserLabel = browserLabel,
                settingsLabel = settingsLabel,
                onSelectDownloads = onSelectDownloads,
                onSelectBrowser = onSelectBrowser,
                onSelectSettings = onSelectSettings,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .widthIn(max = FloatingDockCapsuleMaxWidth)
                    .fillMaxWidth()
                    .height(FloatingDockHeight)
            )

            AnimatedVisibility(
                visible = showAddAction,
                enter = fadeIn(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                ) + scaleIn(
                    initialScale = 0.82f,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                ) + expandHorizontally(
                    expandFrom = Alignment.Start,
                    clip = false,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                ),
                exit = fadeOut(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                ) + scaleOut(
                    targetScale = 0.82f,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                ) + shrinkHorizontally(
                    shrinkTowards = Alignment.Start,
                    clip = false,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                )
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(modifier = Modifier.width(FloatingDockGap))
                    DetachedAddDownloadButton(onClick = onAddDownloadClick)
                }
            }
        }
    }
}

@Composable
private fun FloatingNavCapsule(
    activeTab: MainNavigationTab,
    activeDownloadCount: Int,
    detectedLinksCount: Int,
    downloadsLabel: String,
    browserLabel: String,
    settingsLabel: String,
    onSelectDownloads: () -> Unit,
    onSelectBrowser: () -> Unit,
    onSelectSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedIndex = when (activeTab) {
        MainNavigationTab.DOWNLOADS -> 0
        MainNavigationTab.BROWSER -> 1
        MainNavigationTab.SETTINGS -> 2
    }

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = SdmTheme.cardBorder,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        SdmGlidingPillTrack(
            itemCount = 3,
            selectedIndex = selectedIndex,
            pillColor = MaterialTheme.colorScheme.primary.copy(alpha = FLOATING_NAV_HIGHLIGHT_ALPHA),
            modifier = Modifier.fillMaxSize(),
            contentPadding = 4.dp,
            itemSpacing = 2.dp,
            pillShape = CircleShape
        ) {
            FloatingNavTabItem(
                icon = Icons.Rounded.Download,
                label = downloadsLabel,
                isSelected = activeTab == MainNavigationTab.DOWNLOADS,
                badgeCount = activeDownloadCount,
                onClick = onSelectDownloads,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            FloatingNavTabItem(
                icon = Icons.Rounded.Public,
                label = browserLabel,
                isSelected = activeTab == MainNavigationTab.BROWSER,
                badgeCount = detectedLinksCount,
                onClick = onSelectBrowser,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            FloatingNavTabItem(
                icon = Icons.Rounded.Settings,
                label = settingsLabel,
                isSelected = activeTab == MainNavigationTab.SETTINGS,
                badgeCount = 0,
                onClick = onSelectSettings,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }
    }
}

@Composable
private fun FloatingNavTabItem(
    icon: ImageVector,
    label: String,
    isSelected: Boolean,
    badgeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val selectionProgress by animateFloatAsState(
        targetValue = if (isSelected) 1f else 0f,
        animationSpec = SdmMotionDefaults.crispSpring(),
        label = "floating_nav_tab_selection"
    )
    val clampedProgress = selectionProgress.coerceIn(0f, 1f)
    val primaryColor = MaterialTheme.colorScheme.primary
    val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant
    val contentColor = lerpColor(onSurfaceVariantColor, primaryColor, clampedProgress)
    val dockSurfaceColor = MaterialTheme.colorScheme.surfaceContainer
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .clip(CircleShape)
            .selectable(
                selected = isSelected,
                interactionSource = interactionSource,
                indication = ripple(bounded = true, color = primaryColor),
                role = Role.Tab,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
        ) {
            Box(modifier = Modifier.wrapContentSize(Alignment.Center)) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp)
                )

                if (badgeCount > 0) {
                    FloatingNavCountBadge(
                        count = badgeCount,
                        backdropColor = floatingNavBackdropColor(
                            primaryColor = primaryColor,
                            selectionProgress = clampedProgress,
                            dockSurfaceColor = dockSurfaceColor
                        ),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 6.dp, y = (-4).dp)
                    )
                }
            }

            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    letterSpacing = 0.1.sp
                ),
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Resolves the exact color painted behind a tab icon so the badge can cut a crisp halo
 * out of it: the dock surface, blended with the translucent pill highlight as the tab
 * selection animates in.
 */
private fun floatingNavBackdropColor(
    primaryColor: Color,
    selectionProgress: Float,
    dockSurfaceColor: Color
): Color {
    val highlightOpacity = FLOATING_NAV_HIGHLIGHT_ALPHA * selectionProgress.coerceIn(0f, 1f)
    // Source-over composite of the translucent pill highlight on top of the dock surface.
    return blendOver(
        overlay = primaryColor.copy(alpha = highlightOpacity),
        backdrop = dockSurfaceColor
    )
}

private fun blendOver(overlay: Color, backdrop: Color): Color {
    val overlayAlpha = overlay.alpha
    if (overlayAlpha <= 0f) return backdrop
    if (overlayAlpha >= 1f) return overlay.copy(alpha = 1f)
    val backdropWeight = 1f - overlayAlpha
    return Color(
        red = overlay.red * overlayAlpha + backdrop.red * backdropWeight,
        green = overlay.green * overlayAlpha + backdrop.green * backdropWeight,
        blue = overlay.blue * overlayAlpha + backdrop.blue * backdropWeight,
        alpha = 1f
    )
}

/**
 * Compact count pill pinned to the top-right corner of a dock icon. It is oversized relative
 * to the 20dp glyph and pushed outward so the trailing corner of the icon stays readable, and
 * it paints a 1.5dp cutout border matching the surface directly behind it.
 */
@Composable
private fun FloatingNavCountBadge(
    count: Int,
    backdropColor: Color,
    modifier: Modifier = Modifier
) {
    // The selected pill paints a 16% primary highlight and tints the icon primary, so a
    // primary-filled badge would blend into both. The error colour stays high-contrast in
    // both selected and unselected states, keeping the count legible at a glance.
    val containerColor = MaterialTheme.colorScheme.error
    val contentColor = MaterialTheme.colorScheme.onError
    val pillShape = RoundedCornerShape(percent = 50)

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = FloatingNavBadgeHeight)
            .height(FloatingNavBadgeHeight)
            .border(FloatingNavBadgeCutoutWidth, backdropColor, pillShape)
            .background(containerColor, pillShape)
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = if (count > 99) "99+" else count.toString(),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                lineHeight = 12.sp,
                letterSpacing = 0.sp
            ),
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun DetachedAddDownloadButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .size(FloatingDockHeight)
            .semantics { role = Role.Button },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = stringResource(R.string.cd_add_download),
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
private fun MainDialogsHost(
    downloadViewModel: DownloadViewModel,
    onOpenVideoExtractor: (url: String, headers: Map<String, String>) -> Unit = { _, _ -> },
    onOpenInSpeedBrowser: (url: String) -> Unit = {}
) {
    val dialogsStateFlow = remember(downloadViewModel) {
        downloadViewModel.uiState
            .map { state ->
                MainDialogsState(
                    isAddDialogVisible = state.isAddDialogVisible,
                    prefilledAddRequest = state.prefilledAddRequest,
                    defaultThreadCount = state.defaultThreadCount,
                    autoCategorizeEnabled = state.autoCategorizeFolders,
                    autoOrganizeByFileType = state.autoOrganizeByFileType,
                    isBatchDialogVisible = state.isBatchDialogVisible,
                    isScheduleDialogVisible = state.isScheduleDialogVisible,
                    scheduleDialogTarget = state.scheduleDialogTarget,
                    scheduledStartTimeMs = state.scheduledStartTimeMs,
                    wifiOnly = state.wifiOnly,
                    hlsDialogState = state.hlsDialogState,
                    dashDialogState = state.dashDialogState,
                    zipPeekState = state.zipPeekState,
                    refreshUrlTarget = state.refreshUrlTarget,
                    refreshUrlDialogState = state.refreshUrlDialogState
                )
            }
            .distinctUntilChanged()
    }
    val dialogsState by dialogsStateFlow.collectAsStateWithLifecycle(initialValue = MainDialogsState())

    if (dialogsState.isAddDialogVisible) {
        AddDownloadDialog(
            prefilledRequest = dialogsState.prefilledAddRequest,
            defaultThreadCount = dialogsState.defaultThreadCount,
            autoCategorizeEnabled = dialogsState.autoCategorizeEnabled,
            autoOrganizeByFileType = dialogsState.autoOrganizeByFileType,
            onDismiss = downloadViewModel::closeAddDialog,
            onConfirm = { url, customFileName, threadCount, cookie, referer, userAgent, sourcePageUrl, category, targetSubdir, customHeadersJson, expectedChecksum ->
                downloadViewModel.addDownload(
                    url = url,
                    customFileName = customFileName,
                    threadCount = threadCount,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    sourcePageUrl = sourcePageUrl,
                    category = category,
                    targetSubdir = targetSubdir,
                    customHeadersJson = customHeadersJson,
                    expectedChecksum = expectedChecksum
                )
            },
            onPeekZip = downloadViewModel::peekZipArchive,
            onOpenVideoExtractor = onOpenVideoExtractor,
            onOpenInSpeedBrowser = onOpenInSpeedBrowser,
            onOpenBatchQueue = {
                downloadViewModel.closeAddDialog()
                downloadViewModel.openBatchDialog()
            },
            defaultWifiOnly = dialogsState.wifiOnly,
            onScheduleConfirm = { url, customFileName, threadCount, cookie, referer, userAgent, sourcePageUrl, category, targetSubdir, customHeadersJson, scheduleConfig, expectedChecksum ->
                downloadViewModel.addScheduledDownload(
                    url = url,
                    customFileName = customFileName,
                    threadCount = threadCount,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    sourcePageUrl = sourcePageUrl,
                    category = category,
                    targetSubdir = targetSubdir,
                    customHeadersJson = customHeadersJson,
                    scheduleConfig = scheduleConfig,
                    expectedChecksum = expectedChecksum
                )
            }
        )
    }

    if (dialogsState.isBatchDialogVisible) {
        BatchImportSheet(
            defaultThreadCount = dialogsState.defaultThreadCount,
            defaultWifiOnly = dialogsState.wifiOnly,
            onDismiss = downloadViewModel::closeBatchDialog,
            onQueueDownloads = { urls, threads, groupTitle ->
                downloadViewModel.addBatchDownloads(
                    urls = urls,
                    threadCount = threads,
                    startImmediately = true,
                    groupTitle = groupTitle
                )
            },
            onScheduleDownloads = { urls, threads, groupTitle, scheduleConfig ->
                downloadViewModel.addBatchDownloads(
                    urls = urls,
                    threadCount = threads,
                    startImmediately = false,
                    groupTitle = groupTitle,
                    scheduleConfig = scheduleConfig
                )
            }
        )
    }

    if (dialogsState.isScheduleDialogVisible) {
        val target = dialogsState.scheduleDialogTarget
        val activeStartMs = when (target) {
            ScheduleDialogTarget.GlobalQueue -> dialogsState.scheduledStartTimeMs
            is ScheduleDialogTarget.SingleTask -> target.scheduledAt
            is ScheduleDialogTarget.Group -> target.scheduledAt
        }
        val activeEndMs = when (target) {
            ScheduleDialogTarget.GlobalQueue -> null
            is ScheduleDialogTarget.SingleTask -> target.scheduleEndAt
            is ScheduleDialogTarget.Group -> target.scheduleEndAt
        }
        val activeConstraints = when (target) {
            ScheduleDialogTarget.GlobalQueue -> 0
            is ScheduleDialogTarget.SingleTask -> target.scheduleConstraints
            is ScheduleDialogTarget.Group -> target.scheduleConstraints
        }
        ScheduleDownloadDialog(
            activeScheduledTimeMs = activeStartMs,
            wifiOnly = dialogsState.wifiOnly,
            initialEndAtMs = activeEndMs,
            initialConstraintsMask = activeConstraints,
            onDismiss = downloadViewModel::closeScheduleDialog,
            onConfirmSchedule = downloadViewModel::scheduleDownloads,
            onCancelSchedule = downloadViewModel::cancelScheduledDownloads,
            onConfirmScheduleConfig = downloadViewModel::confirmScheduleWithConfig
        )
    }

    dialogsState.hlsDialogState?.let { hlsState ->
        HlsQualityDialog(
            state = hlsState,
            onDismiss = downloadViewModel::dismissHlsDialog,
            onConfirmDownload = downloadViewModel::confirmHlsDownload
        )
    }

    dialogsState.dashDialogState?.let { dashState ->
        DashQualityDialog(
            state = dashState,
            onDismiss = downloadViewModel::dismissDashDialog,
            onConfirmDownload = downloadViewModel::confirmDashDownload
        )
    }

    dialogsState.zipPeekState?.let { zipState ->
        ZipPeekBottomSheet(
            state = zipState,
            onDismiss = downloadViewModel::dismissZipPeek,
            onDownloadSelected = downloadViewModel::confirmZipEntriesDownload
        )
    }

    dialogsState.refreshUrlTarget?.let { target ->
        RefreshUrlDialog(
            target = target,
            onDismiss = downloadViewModel::closeRefreshUrlDialog,
            onConfirm = downloadViewModel::refreshUrl,
            onSmartReAuth = { item -> downloadViewModel.startSmartReAuth(item.id) },
            dialogState = dialogsState.refreshUrlDialogState,
            onConfirmRestartFromZero = downloadViewModel::confirmRestartWithNewUrl,
            onClearFeedback = downloadViewModel::clearRefreshUrlFeedback,
            onOpenInSpeedBrowser = onOpenInSpeedBrowser
        )
    }
}
