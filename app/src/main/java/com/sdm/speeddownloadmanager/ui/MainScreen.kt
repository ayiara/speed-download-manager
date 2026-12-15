package com.sdm.speeddownloadmanager.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.sdm.speeddownloadmanager.browser.BrowserViewModel
import com.sdm.speeddownloadmanager.browser.DetectedMediaItem
import com.sdm.speeddownloadmanager.browser.InAppBrowserScreen
import com.sdm.speeddownloadmanager.ui.downloads.BatchImportSheet
import com.sdm.speeddownloadmanager.ui.settings.SettingsDestination
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val MainBottomNavHeight = 84.dp
private val MainNavEmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)

private data class MainChromeState(
    val activeCount: Int = 0,
    val reAuthTarget: SmartReAuthTarget? = null,
    val snackbarEvent: SnackbarEvent? = null
)

private data class MainBrowserChromeState(
    val isNewTabPage: Boolean = true,
    val isFullscreenVideo: Boolean = false,
    val detectedLinksCount: Int = 0
)

private data class MainDialogsState(
    val isAddDialogVisible: Boolean = false,
    val prefilledAddRequest: PrefilledDownloadRequest? = null,
    val defaultThreadCount: Int = 4,
    val autoCategorizeEnabled: Boolean = true,
    val isBatchDialogVisible: Boolean = false,
    val isScheduleDialogVisible: Boolean = false,
    val scheduledStartTimeMs: Long? = null,
    val wifiOnly: Boolean = false,
    val hlsDialogState: HlsDialogState? = null,
    val dashDialogState: DashDialogState? = null,
    val zipPeekState: ZipPeekState? = null,
    val refreshUrlTarget: DownloadItemUiModel? = null
)

@Composable
fun MainScreen(
    downloadViewModel: DownloadViewModel,
    browserViewModel: BrowserViewModel,
    settingsViewModel: SettingsViewModel,
    modifier: Modifier = Modifier
) {
    // Direct 0ms active tab flow bypassing the heavy uiState combine() pipeline
    val activeTab by downloadViewModel.activeMainTabFlow.collectAsState()
    val pendingSharedUrlEvent by downloadViewModel.pendingSharedUrlEvent.collectAsState()

    LaunchedEffect(pendingSharedUrlEvent?.id) {
        val event = pendingSharedUrlEvent ?: return@LaunchedEffect
        downloadViewModel.consumeSharedUrlEvent(event.id)
    }

    // Isolate lightweight navigation/chrome state slices so 500ms download progress ticks
    // do not recompose MainScreen, InAppBrowserScreen, or SettingsRoute.
    val chromeStateFlow = remember(downloadViewModel) {
        downloadViewModel.uiState
            .map { state ->
                MainChromeState(
                    activeCount = state.activeCount,
                    reAuthTarget = state.reAuthTarget,
                    snackbarEvent = state.snackbarEvent
                )
            }
            .distinctUntilChanged()
    }
    val chromeState by chromeStateFlow.collectAsState(initial = MainChromeState())

    val browserChromeStateFlow = remember(browserViewModel) {
        browserViewModel.uiState
            .map { state ->
                MainBrowserChromeState(
                    isNewTabPage = state.activeTab.isNewTabPage,
                    isFullscreenVideo = state.isFullscreenVideo,
                    detectedLinksCount = state.detectedLinks.size
                )
            }
            .distinctUntilChanged()
    }
    val browserChromeState by browserChromeStateFlow.collectAsState(
        initial = MainBrowserChromeState()
    )

    val snackbarHostState = remember { SnackbarHostState() }
    val downloadListState = rememberLazyListState()

    // Stable remembered callbacks for child screens & floating navigation bar
    val onOpenDownloadsTab = remember(downloadViewModel) {
        { downloadViewModel.selectMainTab(MainNavigationTab.DOWNLOADS) }
    }
    val onOpenBrowserTab = remember(downloadViewModel) {
        { downloadViewModel.selectMainTab(MainNavigationTab.BROWSER) }
    }
    val onOpenSettingsTab = remember(downloadViewModel) {
        { downloadViewModel.selectMainTab(MainNavigationTab.SETTINGS) }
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

    val isDownloadsTab = activeTab == MainNavigationTab.DOWNLOADS
    val isBrowserTab = activeTab == MainNavigationTab.BROWSER
    val isSettingsTab = activeTab == MainNavigationTab.SETTINGS
    val isSettingsSubPage = isSettingsTab && settingsDestination != SettingsDestination.HUB

    // Hide main NavigationBar on loaded web pages, fullscreen HTML5 video, or Settings sub-pages
    val showMainBottomNav = when (activeTab) {
        MainNavigationTab.BROWSER ->
            browserChromeState.isNewTabPage && !browserChromeState.isFullscreenVideo
        MainNavigationTab.SETTINGS -> !isSettingsSubPage
        MainNavigationTab.DOWNLOADS -> true
    }

    LaunchedEffect(activeTab) {
        when (activeTab) {
            MainNavigationTab.DOWNLOADS -> if (!hasVisitedDownloads) hasVisitedDownloads = true
            MainNavigationTab.BROWSER -> if (!hasVisitedBrowser) hasVisitedBrowser = true
            MainNavigationTab.SETTINGS -> if (!hasVisitedSettings) hasVisitedSettings = true
        }
        if (!isSettingsTab && settingsDestination != SettingsDestination.HUB) {
            settingsDestination = SettingsDestination.HUB
            settingsHighlightKey = null
        }
    }

    // Automatically open the source page in Speed Browser when Smart Re-Auth is triggered
    val reAuthTarget = chromeState.reAuthTarget
    LaunchedEffect(reAuthTarget?.taskId, reAuthTarget?.sourcePageUrl) {
        if (reAuthTarget != null) {
            hasVisitedBrowser = true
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

    val snackbarBottomOffsetState = animateDpAsState(
        targetValue = if (showMainBottomNav) MainBottomNavHeight else 0.dp,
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
                reAuthTarget = reAuthTarget,
                onCancelReAuth = onCancelReAuth,
                onReAuthCaptured = onReAuthCaptured,
                onRequestDownload = onRequestDownload,
                onRequestBatchDownload = onRequestBatchDownload,
                onDownloadSubtitleAsSrt = onDownloadSubtitleAsSrt,
                onPeekZip = onPeekZip,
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

        // 5. Floating Rounded Pill Navigation Bar on its own overlay layer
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
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .zIndex(3f)
        ) {
            FloatingSdmNavigationBar(
                activeTab = activeTab,
                activeDownloadCount = chromeState.activeCount,
                detectedLinksCount = browserChromeState.detectedLinksCount,
                downloadsLabel = downloadsLabel,
                browserLabel = browserLabel,
                settingsLabel = settingsLabel,
                onSelectDownloads = onOpenDownloadsTab,
                onSelectBrowser = onOpenBrowserTab,
                onSelectSettings = onOpenSettingsTab
            )
        }
    }

    MainDialogsHost(downloadViewModel = downloadViewModel)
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
private fun FloatingSdmNavigationBar(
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
    val pillAnimationSpec = remember {
        spring<Float>(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        )
    }
    val downloadsProgress by animateFloatAsState(
        targetValue = if (activeTab == MainNavigationTab.DOWNLOADS) 1f else 0f,
        animationSpec = pillAnimationSpec,
        label = "floating_nav_progress_downloads"
    )
    val browserProgress by animateFloatAsState(
        targetValue = if (activeTab == MainNavigationTab.BROWSER) 1f else 0f,
        animationSpec = pillAnimationSpec,
        label = "floating_nav_progress_browser"
    )
    val settingsProgress by animateFloatAsState(
        targetValue = if (activeTab == MainNavigationTab.SETTINGS) 1f else 0f,
        animationSpec = pillAnimationSpec,
        label = "floating_nav_progress_settings"
    )

    Surface(
        modifier = modifier
            .widthIn(min = 264.dp, max = 312.dp)
            .fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        ),
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FloatingNavTabItem(
                icon = Icons.Rounded.Download,
                label = downloadsLabel,
                isSelected = activeTab == MainNavigationTab.DOWNLOADS,
                progress = downloadsProgress,
                badgeCount = activeDownloadCount,
                onClick = onSelectDownloads,
                modifier = Modifier.weight(lerp(1f, 2.3f, downloadsProgress))
            )
            FloatingNavTabItem(
                icon = Icons.Rounded.Public,
                label = browserLabel,
                isSelected = activeTab == MainNavigationTab.BROWSER,
                progress = browserProgress,
                badgeCount = detectedLinksCount,
                onClick = onSelectBrowser,
                modifier = Modifier.weight(lerp(1f, 2.3f, browserProgress))
            )
            FloatingNavTabItem(
                icon = Icons.Rounded.Settings,
                label = settingsLabel,
                isSelected = activeTab == MainNavigationTab.SETTINGS,
                progress = settingsProgress,
                badgeCount = 0,
                onClick = onSelectSettings,
                modifier = Modifier.weight(lerp(1f, 2.3f, settingsProgress))
            )
        }
    }
}

@Composable
private fun FloatingNavTabItem(
    icon: ImageVector,
    label: String,
    isSelected: Boolean,
    progress: Float,
    badgeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clampedProgress = progress.coerceIn(0f, 1f)
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant
    val contentColor = lerpColor(onSurfaceVariantColor, onPrimaryColor, clampedProgress)
    val interactionSource = remember { MutableInteractionSource() }

    val labelAlpha = ((clampedProgress - 0.55f) / 0.45f).coerceIn(0f, 1f)

    Layout(
        modifier = modifier
            .height(48.dp)
            .clip(CircleShape)
            .drawBehind {
                if (clampedProgress > 0.001f) {
                    drawRect(color = primaryColor.copy(alpha = clampedProgress))
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                selected = isSelected
                contentDescription = label
            },
        content = {
            BadgedBox(
                badge = {
                    if (badgeCount > 0) {
                        Badge(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            contentColor = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onError
                            }
                        ) {
                            Text(
                                text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                                maxLines = 1
                            )
                        }
                    }
                }
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(22.dp)
                )
            }

            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 13.sp,
                    lineHeight = 16.sp
                ),
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    ) { measurables, constraints ->
        val slotWidth = constraints.maxWidth
        val slotHeight = constraints.maxHeight
        val gapPx = 6.dp.roundToPx()
        val minStartPaddingPx = 10.dp.toPx()
        val labelMaxWidthPx = 124.dp.roundToPx()

        val iconPlaceable = measurables[0].measure(
            constraints.copy(minWidth = 0, minHeight = 0)
        )
        val labelPlaceable = measurables[1].measure(
            Constraints(
                minWidth = 0,
                maxWidth = labelMaxWidthPx,
                minHeight = 0,
                maxHeight = slotHeight
            )
        )

        val combinedWidth = iconPlaceable.width + gapPx + labelPlaceable.width
        val inactiveIconX = (slotWidth - iconPlaceable.width) / 2f
        val activeIconX = ((slotWidth - combinedWidth) / 2f).coerceAtLeast(minStartPaddingPx)
        val iconX = lerp(inactiveIconX, activeIconX, clampedProgress).roundToInt()
        val iconY = (slotHeight - iconPlaceable.height) / 2
        val labelX = iconX + iconPlaceable.width + gapPx
        val labelY = (slotHeight - labelPlaceable.height) / 2

        layout(slotWidth, slotHeight) {
            iconPlaceable.placeRelative(iconX, iconY)
            if (labelAlpha > 0.001f) {
                labelPlaceable.placeRelativeWithLayer(labelX, labelY) {
                    alpha = labelAlpha
                }
            }
        }
    }
}

@Composable
private fun MainDialogsHost(
    downloadViewModel: DownloadViewModel
) {
    val dialogsStateFlow = remember(downloadViewModel) {
        downloadViewModel.uiState
            .map { state ->
                MainDialogsState(
                    isAddDialogVisible = state.isAddDialogVisible,
                    prefilledAddRequest = state.prefilledAddRequest,
                    defaultThreadCount = state.defaultThreadCount,
                    autoCategorizeEnabled = state.autoCategorizeFolders,
                    isBatchDialogVisible = state.isBatchDialogVisible,
                    isScheduleDialogVisible = state.isScheduleDialogVisible,
                    scheduledStartTimeMs = state.scheduledStartTimeMs,
                    wifiOnly = state.wifiOnly,
                    hlsDialogState = state.hlsDialogState,
                    dashDialogState = state.dashDialogState,
                    zipPeekState = state.zipPeekState,
                    refreshUrlTarget = state.refreshUrlTarget
                )
            }
            .distinctUntilChanged()
    }
    val dialogsState by dialogsStateFlow.collectAsState(initial = MainDialogsState())

    if (dialogsState.isAddDialogVisible) {
        AddDownloadDialog(
            prefilledRequest = dialogsState.prefilledAddRequest,
            defaultThreadCount = dialogsState.defaultThreadCount,
            autoCategorizeEnabled = dialogsState.autoCategorizeEnabled,
            onDismiss = downloadViewModel::closeAddDialog,
            onConfirm = downloadViewModel::addDownload,
            onPeekZip = downloadViewModel::peekZipArchive
        )
    }

    if (dialogsState.isBatchDialogVisible) {
        BatchImportSheet(
            defaultThreadCount = dialogsState.defaultThreadCount,
            onDismiss = downloadViewModel::closeBatchDialog,
            onQueueDownloads = { urls, threads ->
                downloadViewModel.addBatchDownloads(
                    urls = urls,
                    threadCount = threads,
                    startImmediately = true
                )
            }
        )
    }

    if (dialogsState.isScheduleDialogVisible) {
        ScheduleDownloadDialog(
            activeScheduledTimeMs = dialogsState.scheduledStartTimeMs,
            wifiOnly = dialogsState.wifiOnly,
            onDismiss = downloadViewModel::closeScheduleDialog,
            onConfirmSchedule = downloadViewModel::scheduleDownloads,
            onCancelSchedule = downloadViewModel::cancelScheduledDownloads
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
            onSmartReAuth = { item -> downloadViewModel.startSmartReAuth(item.id) }
        )
    }
}
