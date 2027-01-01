package com.sdm.speeddownloadmanager.ui

import android.app.Activity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.core.os.ConfigurationCompat
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sdm.speeddownloadmanager.BuildConfig
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstallState
import com.sdm.speeddownloadmanager.ui.settings.AboutScreen
import com.sdm.speeddownloadmanager.ui.settings.AdBlockManagementScreen
import com.sdm.speeddownloadmanager.ui.settings.AppearanceLanguageSettingsScreen
import com.sdm.speeddownloadmanager.ui.settings.BrowserPrivacySettingsScreen
import com.sdm.speeddownloadmanager.ui.settings.ConnectionsSettingsScreen
import com.sdm.speeddownloadmanager.ui.settings.DomainRulesScreen
import com.sdm.speeddownloadmanager.ui.settings.MediaExtractorSettingsScreen
import com.sdm.speeddownloadmanager.ui.settings.NetworkPowerSettingsScreen
import com.sdm.speeddownloadmanager.ui.settings.SETTINGS_SEARCH_INDEX
import com.sdm.speeddownloadmanager.ui.settings.SettingsDestination
import com.sdm.speeddownloadmanager.ui.settings.SettingsGroupCard
import com.sdm.speeddownloadmanager.ui.settings.SettingsGroupDivider
import com.sdm.speeddownloadmanager.ui.settings.SettingsHubRow
import com.sdm.speeddownloadmanager.ui.settings.SettingsSearchEntry
import com.sdm.speeddownloadmanager.ui.settings.StorageDataSettingsScreen
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.settings.appLanguageLabel
import com.sdm.speeddownloadmanager.ui.settings.formatSpeedLimit
import com.sdm.speeddownloadmanager.ui.settings.openBatteryOptimizationSettings
import com.sdm.speeddownloadmanager.ui.settings.openExternalUrl
import com.sdm.speeddownloadmanager.ui.settings.themeModeLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private val SettingsEmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
private const val SETTINGS_FORWARD_DURATION_MS = 340
private const val SETTINGS_BACK_DURATION_MS = 300
private val SETTINGS_EDGE_SHADOW_WIDTH = 12.dp

@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    currentDestination: SettingsDestination,
    highlightKey: String?,
    onNavigateTo: (SettingsDestination, String?) -> Unit,
    onNavigateBack: () -> Unit,
    onClearHighlight: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    isTabActive: Boolean = true,
    bottomBarPadding: Dp = 0.dp,
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(viewModel, activity) {
        viewModel.languageChangeEvents.collect { language ->
            com.sdm.speeddownloadmanager.util.LocaleHelper.applyLanguage(context, language, activity)
        }
    }

    val predictiveBackProgress = remember { Animatable(0f) }
    var backProgressAtCommit by remember { mutableFloatStateOf(0f) }
    var hubSearchQuery by rememberSaveable { mutableStateOf("") }
    val hubListState = rememberLazyListState()
    var savedHubScrollIndex by remember { mutableIntStateOf(0) }
    var savedHubScrollOffset by remember { mutableIntStateOf(0) }

    val isSubPage = currentDestination != SettingsDestination.HUB
    val isPredictiveBackPeeking by remember(isSubPage) {
        derivedStateOf { isSubPage && predictiveBackProgress.value > 0.001f }
    }

    LaunchedEffect(currentDestination) {
        if (currentDestination == SettingsDestination.HUB) {
            delay(SETTINGS_BACK_DURATION_MS.toLong() + 32L)
            backProgressAtCommit = 0f
            predictiveBackProgress.snapTo(0f)
        } else {
            backProgressAtCommit = 0f
            if (predictiveBackProgress.value != 0f) {
                predictiveBackProgress.snapTo(0f)
            }
        }
    }

    val handleNavigateTo: (SettingsDestination, String?) -> Unit = { dest, key ->
        savedHubScrollIndex = hubListState.firstVisibleItemIndex
        savedHubScrollOffset = hubListState.firstVisibleItemScrollOffset
        backProgressAtCommit = 0f
        coroutineScope.launch { predictiveBackProgress.snapTo(0f) }
        onNavigateTo(dest, key)
    }

    val handleNavigateBack: () -> Unit = {
        backProgressAtCommit = 0f
        coroutineScope.launch { predictiveBackProgress.snapTo(0f) }
        onNavigateBack()
    }

    PredictiveBackHandler(enabled = isTabActive && isSubPage) { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                predictiveBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
            }
            backProgressAtCommit = predictiveBackProgress.value
            onNavigateBack()
        } catch (e: CancellationException) {
            coroutineScope.launch {
                predictiveBackProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = 220,
                        easing = SettingsEmphasizedDecelerate
                    )
                )
            }
            throw e
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemInfo()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim)
            .clipToBounds()
    ) {
        // Real-time Hub parallax backdrop revealed during Predictive Back drag
        if (isPredictiveBackPeeking) {
            val peekingListState = rememberLazyListState(
                initialFirstVisibleItemIndex = savedHubScrollIndex,
                initialFirstVisibleItemScrollOffset = savedHubScrollOffset
            )
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = predictiveBackProgress.value
                        translationX = -size.width * 0.25f * (1f - p)
                        alpha = 0.65f + 0.35f * p
                    },
                color = MaterialTheme.colorScheme.background
            ) {
                SettingsHubScreen(
                    uiState = uiState,
                    onNavigateTo = { _, _ -> },
                    searchQuery = hubSearchQuery,
                    onSearchQueryChange = {},
                    listState = peekingListState,
                    bottomBarPadding = bottomBarPadding,
                    contentWindowInsets = contentWindowInsets
                )
            }
        }

        AnimatedContent(
            targetState = currentDestination,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (targetState != SettingsDestination.HUB) {
                    // Forward: Sub-page pushes cleanly from right (zIndex = 1f) over parallax Hub (zIndex = 0f)
                    ContentTransform(
                        targetContentEnter = slideInHorizontally(
                            animationSpec = tween(
                                durationMillis = SETTINGS_FORWARD_DURATION_MS,
                                easing = SettingsEmphasizedDecelerate
                            )
                        ) { fullWidth -> fullWidth },
                        initialContentExit = slideOutHorizontally(
                            animationSpec = tween(
                                durationMillis = SETTINGS_FORWARD_DURATION_MS,
                                easing = SettingsEmphasizedDecelerate
                            )
                        ) { fullWidth -> -(fullWidth * 0.25f).toInt() } + fadeOut(
                            animationSpec = tween(
                                durationMillis = SETTINGS_FORWARD_DURATION_MS,
                                easing = SettingsEmphasizedDecelerate
                            ),
                            targetAlpha = 0.65f
                        ),
                        targetContentZIndex = 1f,
                        sizeTransform = SizeTransform(clip = false)
                    )
                } else {
                    // Back: Exiting sub-page stays on top (zIndex = 1f) sliding out right, revealing Hub (zIndex = 0f)
                    val remainingFactor = (1f - backProgressAtCommit).coerceIn(0f, 1f)
                    val startAlpha = (0.65f + 0.35f * backProgressAtCommit).coerceIn(0.65f, 1f)
                    ContentTransform(
                        targetContentEnter = slideInHorizontally(
                            animationSpec = tween(
                                durationMillis = SETTINGS_BACK_DURATION_MS,
                                easing = SettingsEmphasizedDecelerate
                            )
                        ) { fullWidth -> -(fullWidth * 0.25f * remainingFactor).toInt() } + fadeIn(
                            animationSpec = tween(
                                durationMillis = SETTINGS_BACK_DURATION_MS,
                                easing = SettingsEmphasizedDecelerate
                            ),
                            initialAlpha = startAlpha
                        ),
                        initialContentExit = slideOutHorizontally(
                            animationSpec = tween(
                                durationMillis = SETTINGS_BACK_DURATION_MS,
                                easing = SettingsEmphasizedDecelerate
                            )
                        ) { fullWidth -> fullWidth },
                        targetContentZIndex = 0f,
                        sizeTransform = SizeTransform(clip = false)
                    )
                }
            },
            label = "settings_hub_spoke_transition"
        ) { destination ->
            if (destination == SettingsDestination.HUB) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    SettingsHubScreen(
                        uiState = uiState,
                        onNavigateTo = handleNavigateTo,
                        searchQuery = hubSearchQuery,
                        onSearchQueryChange = { hubSearchQuery = it },
                        listState = hubListState,
                        bottomBarPadding = bottomBarPadding,
                        contentWindowInsets = contentWindowInsets
                    )
                }
            } else {
                val isTransitionRunning = transition.currentState != transition.targetState
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val shadowWidthPx = SETTINGS_EDGE_SHADOW_WIDTH.toPx()
                            val edgeShadowBrush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.18f)
                                ),
                                startX = -shadowWidthPx,
                                endX = 0f
                            )
                            onDrawWithContent {
                                val p = predictiveBackProgress.value
                                if (isTransitionRunning && p <= 0.001f) {
                                    drawRect(
                                        brush = edgeShadowBrush,
                                        topLeft = Offset(-shadowWidthPx, 0f),
                                        size = Size(shadowWidthPx, size.height)
                                    )
                                }
                                drawContent()
                            }
                        }
                        .graphicsLayer {
                            val p = predictiveBackProgress.value
                            translationX = size.width * p * 0.35f
                            scaleX = 1f - p * 0.04f
                            scaleY = 1f - p * 0.04f
                            if (p > 0f) {
                                shape = RoundedCornerShape((p * 24f).dp)
                                clip = true
                                shadowElevation = (p * 16f).dp.toPx()
                            } else {
                                clip = false
                                shadowElevation = 0f
                            }
                        }
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        when (destination) {
                            SettingsDestination.CONNECTIONS -> {
                                ConnectionsSettingsScreen(
                                    settings = uiState.settings,
                                    proxyTestState = uiState.proxyTestState,
                                    highlightKey = highlightKey,
                                    onClearHighlight = onClearHighlight,
                                    onNavigateBack = handleNavigateBack,
                                    onDefaultThreadCountChange = viewModel::setDefaultThreadCount,
                                    onMaxConcurrentChange = viewModel::setMaxConcurrentDownloads,
                                    onSpeedLimitChange = viewModel::setSpeedLimitKBps,
                                    onScheduledSpeedProfileChange = viewModel::setScheduledSpeedProfile,
                                    onSaveProxyConfig = { config ->
                                        viewModel.saveProxyConfig(config, onShowMessage)
                                    },
                                    onTestProxyConnection = viewModel::testProxyConnection,
                                    onClearProxyTestState = viewModel::clearProxyTestState,
                                    onMaxRetriesChange = viewModel::setMaxRetries,
                                    onConnectTimeoutChange = viewModel::setConnectTimeoutSec
                                )
                            }

                            SettingsDestination.NETWORK_POWER -> {
                                NetworkPowerSettingsScreen(
                                    uiState = uiState,
                                    highlightKey = highlightKey,
                                    onClearHighlight = onClearHighlight,
                                    onNavigateBack = handleNavigateBack,
                                    onWifiOnlyChange = viewModel::setWifiOnly,
                                    onAutoResumeNetworkChange = viewModel::setAutoResumeOnNetworkRestore,
                                    onPauseLowBatteryChange = viewModel::setPauseOnLowBattery,
                                    onSaveDohConfig = { config ->
                                        viewModel.saveDohConfig(config, onShowMessage)
                                    },
                                    onOpenBatteryOptimizationSettings = {
                                        openBatteryOptimizationSettings(context, onShowMessage)
                                    }
                                )
                            }

                            SettingsDestination.MEDIA_EXTRACTOR -> {
                                LaunchedEffect(Unit) {
                                    viewModel.refreshImportedCookieStatus()
                                }
                                MediaExtractorSettingsScreen(
                                    uiState = uiState,
                                    highlightKey = highlightKey,
                                    onClearHighlight = onClearHighlight,
                                    onNavigateBack = handleNavigateBack,
                                    onInstallOrUpdateClick = {
                                        viewModel.installOrUpdateYtDlp(onShowMessage)
                                    },
                                    onUninstallClick = {
                                        viewModel.uninstallYtDlp(onShowMessage)
                                    },
                                    onUniversalCookieSyncChange = viewModel::setUniversalBrowserCookieSync,
                                    onImportCookiesTxt = { uri ->
                                        viewModel.importCookiesTxt(uri, onShowMessage)
                                    },
                                    onClearCookiesTxt = {
                                        viewModel.clearImportedCookies(onShowMessage)
                                    }
                                )
                            }

                            SettingsDestination.DOMAIN_RULES -> {
                                DomainRulesScreen(
                                    rules = uiState.domainRules,
                                    onNavigateBack = handleNavigateBack,
                                    onSaveRule = { rule ->
                                        viewModel.saveDomainRule(rule, onShowMessage)
                                    },
                                    onToggleRule = viewModel::setDomainRuleEnabled,
                                    onDeleteRule = { id ->
                                        viewModel.deleteDomainRule(id, onShowMessage)
                                    }
                                )
                            }

                            SettingsDestination.APPEARANCE_LANGUAGE -> {
                                AppearanceLanguageSettingsScreen(
                                    settings = uiState.settings,
                                    highlightKey = highlightKey,
                                    onClearHighlight = onClearHighlight,
                                    onNavigateBack = handleNavigateBack,
                                    onThemeModeChange = viewModel::setThemeMode,
                                    onAmoledBlackChange = viewModel::setAmoledBlack,
                                    onUseDynamicColorChange = viewModel::setUseDynamicColor,
                                    onAppLanguageChange = { lang ->
                                        viewModel.setAppLanguage(lang)
                                    }
                                )
                            }

                            SettingsDestination.BROWSER_PRIVACY -> {
                                BrowserPrivacySettingsScreen(
                                    settings = uiState.settings,
                                    subscribedBlockedDomainCount = uiState.subscribedBlockedDomainCount,
                                    highlightKey = highlightKey,
                                    onClearHighlight = onClearHighlight,
                                    onNavigateBack = handleNavigateBack,
                                    onAdBlockerDefaultChange = viewModel::setAdBlockerDefaultEnabled,
                                    onOpenAdBlockManagement = {
                                        handleNavigateTo(SettingsDestination.ADBLOCK_FILTERS, null)
                                    },
                                    onSaveSearchEngine = viewModel::setBrowserSearchEngine,
                                    onSearchSuggestionsChange = viewModel::setSearchSuggestionsEnabled,
                                    onBrowserToolbarAtBottomChange = viewModel::setBrowserToolbarAtBottom,
                                    onClearBrowsingData = { options ->
                                        viewModel.clearBrowsingData(options, onShowMessage)
                                    },
                                    onClipboardMonitorChange = viewModel::setClipboardMonitorEnabled,
                                    onSoundOnCompleteChange = viewModel::setSoundOnComplete
                                )
                            }

                            SettingsDestination.ADBLOCK_FILTERS -> {
                                AdBlockManagementScreen(
                                    uiState = uiState,
                                    highlightKey = highlightKey,
                                    onClearHighlight = onClearHighlight,
                                    onNavigateBack = handleNavigateBack,
                                    onAddSubscription = { name, url ->
                                        viewModel.addAdBlockSubscription(name, url, onShowMessage)
                                    },
                                    onToggleSubscription = viewModel::toggleAdBlockSubscription,
                                    onRefreshSubscription = { id ->
                                        viewModel.refreshAdBlockSubscription(id, onShowMessage)
                                    },
                                    onRefreshAllSubscriptions = {
                                        viewModel.refreshAllAdBlockSubscriptions(onShowMessage)
                                    },
                                    onDeleteSubscription = { id ->
                                        viewModel.deleteAdBlockSubscription(id, onShowMessage)
                                    },
                                    onToggleFilterList = viewModel::setFilterListEnabled,
                                    onUpdateFilterLists = {
                                        viewModel.updateEnabledFilterLists(onShowMessage)
                                    },
                                    onAddManualRule = { input ->
                                        viewModel.addAdBlockManualRule(input, onShowMessage)
                                    },
                                    onRemoveManualRule = { rule ->
                                        viewModel.removeAdBlockManualRule(rule, onShowMessage)
                                    },
                                    onAddWhitelistDomain = { input ->
                                        viewModel.addAdBlockerWhitelistDomain(input, onShowMessage)
                                    },
                                    onRemoveWhitelistDomain = { domain ->
                                        viewModel.removeAdBlockerWhitelistDomain(domain, onShowMessage)
                                    },
                                    onClearWhitelist = {
                                        viewModel.clearAdBlockerWhitelist(onShowMessage)
                                    }
                                )
                            }

                            SettingsDestination.STORAGE_DATA -> {
                                StorageDataSettingsScreen(
                                    uiState = uiState,
                                    highlightKey = highlightKey,
                                    onClearHighlight = onClearHighlight,
                                    onNavigateBack = handleNavigateBack,
                                    onCustomDownloadFolderSelected = { treeUri ->
                                        viewModel.setCustomDownloadFolder(treeUri, onShowMessage)
                                    },
                                    onResetCustomDownloadFolder = {
                                        viewModel.resetCustomDownloadFolder(onShowMessage)
                                    },
                                    onAutoCategorizeChange = viewModel::setAutoCategorizeFolders,
                                    onAutoOrganizeByFileTypeChange = viewModel::setAutoOrganizeByFileType,
                                    onAutoOrganizeByGroupChange = viewModel::setAutoOrganizeByGroup,
                                    onExportBackupToUri = { uri ->
                                        viewModel.exportBackupToUri(uri, onShowMessage)
                                    },
                                    onInspectBackupFromUri = { uri ->
                                        viewModel.inspectBackupFromUri(uri, onShowMessage)
                                    },
                                    onConfirmPendingRestore = {
                                        viewModel.confirmPendingRestore(onShowMessage)
                                    },
                                    onDismissPendingRestore = viewModel::dismissPendingRestore,
                                    onCleanCacheClick = {
                                        viewModel.cleanOrphanTempAndBrowserCache(onShowMessage)
                                    },
                                    onResetDefaults = {
                                        viewModel.resetToDefaults(onShowMessage)
                                    },
                                    onShowMessage = onShowMessage,
                                    onResetStatsClick = {
                                        viewModel.resetDownloadStats(onShowMessage)
                                    },
                                    onExportQueueToUri = { uri ->
                                        viewModel.exportDownloadQueueToUri(uri, onShowMessage)
                                    },
                                    onImportQueueFromUri = { uri ->
                                        viewModel.importDownloadQueueFromUri(uri, onShowMessage)
                                    }
                                )
                            }

                            SettingsDestination.ABOUT -> {
                                AboutScreen(
                                    uiState = uiState,
                                    highlightKey = highlightKey,
                                    onClearHighlight = onClearHighlight,
                                    onNavigateBack = handleNavigateBack,
                                    onCheckForUpdates = {
                                        viewModel.checkForUpdates(onShowMessage)
                                    },
                                    onNotifyUpdatesChange = viewModel::setNotifyUpdates,
                                    onNotificationPermissionGranted = viewModel::onNotificationPermissionGranted,
                                    onDismissUpdateDialog = { viewModel.dismissUpdateDialog() },
                                    onDownloadAndInstallUpdate = viewModel::startUpdateDownloadAndInstall,
                                    onCancelUpdateDownload = {
                                        viewModel.cancelUpdateDownload(onShowMessage)
                                    },
                                    onRetryInstallUpdate = viewModel::retryInstallDownloadedUpdate,
                                    onResumeCheckInstallPermission = viewModel::onResumeCheckInstallPermission,
                                    onOpenExternalUrl = { url ->
                                        openExternalUrl(context, url, onShowMessage)
                                    },
                                    onShowMessage = onShowMessage
                                )
                            }

                            SettingsDestination.HUB -> Unit
                        }
                    }
                }
            }
        }
    }
}

private data class ResolvedSearchResult(
    val entry: SettingsSearchEntry,
    val title: String,
    val categoryTitle: String
)

@Composable
fun SettingsHubScreen(
    uiState: SettingsUiState,
    onNavigateTo: (SettingsDestination, String?) -> Unit,
    modifier: Modifier = Modifier,
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    bottomBarPadding: Dp = 0.dp,
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets
) {
    val settings = uiState.settings
    val focusManager = LocalFocusManager.current
    val currentLocale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.ENGLISH

    // Resolve all search entries against current locale for instant real-time matching
    val resolvedEntries = SETTINGS_SEARCH_INDEX.map { entry ->
        ResolvedSearchResult(
            entry = entry,
            title = stringResource(entry.titleRes),
            categoryTitle = stringResource(entry.categoryTitleRes)
        )
    }

    val trimmedQuery = searchQuery.trim()
    val filteredResults = if (trimmedQuery.isEmpty()) {
        emptyList()
    } else {
        val tokens = trimmedQuery
            .lowercase(currentLocale)
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }

        resolvedEntries.filter { resolved ->
            val titleLower = resolved.title.lowercase(currentLocale)
            val categoryLower = resolved.categoryTitle.lowercase(currentLocale)
            tokens.all { token ->
                titleLower.contains(token) ||
                    categoryLower.contains(token) ||
                    resolved.entry.keywords.any { kw -> kw.contains(token, ignoreCase = true) }
            }
        }
    }

    // Dynamic active-value summaries for Hub rows
    val speedLabel = if (settings.speedLimitKBps > 0) {
        formatSpeedLimit(settings.speedLimitKBps)
    } else {
        stringResource(R.string.settings_hub_speed_unlimited)
    }
    val connectionsSubtitle = stringResource(
        R.string.settings_hub_connections_summary,
        settings.defaultThreadCount,
        settings.maxConcurrentDownloads,
        speedLabel
    )

    val wifiStatus = if (settings.wifiOnly) {
        stringResource(R.string.settings_hub_wifi_on)
    } else {
        stringResource(R.string.settings_hub_wifi_off)
    }
    val batteryStatus = if (uiState.isIgnoringBatteryOptimizations) {
        stringResource(R.string.settings_hub_battery_unrestricted)
    } else {
        stringResource(R.string.settings_hub_battery_restricted)
    }
    val networkSubtitle = stringResource(
        R.string.settings_hub_network_summary,
        wifiStatus,
        batteryStatus
    )

    val extractorSubtitle = when (val ytState = uiState.ytDlpInstallState) {
        is YtDlpInstallState.Ready ->
            stringResource(R.string.settings_extractor_status_active, ytState.version)
        is YtDlpInstallState.Checking,
        is YtDlpInstallState.Downloading,
        is YtDlpInstallState.Verifying ->
            stringResource(R.string.settings_extractor_status_updating)
        is YtDlpInstallState.NotInstalled,
        is YtDlpInstallState.Error ->
            stringResource(R.string.settings_extractor_status_not_installed)
    }

    val appearanceSubtitle = stringResource(
        R.string.settings_hub_appearance_summary,
        themeModeLabel(settings.themeMode),
        appLanguageLabel(settings.appLanguage)
    )

    val adBlockStatus = if (settings.adBlockerDefaultEnabled) {
        stringResource(R.string.settings_hub_adblock_on)
    } else {
        stringResource(R.string.settings_hub_adblock_off)
    }
    val clipboardStatus = if (settings.clipboardMonitorEnabled) {
        stringResource(R.string.settings_hub_clipboard_on)
    } else {
        stringResource(R.string.settings_hub_clipboard_off)
    }
    val browserSubtitle = stringResource(
        R.string.settings_hub_browser_summary,
        adBlockStatus,
        clipboardStatus
    )

    val autoFoldersStatus = if (settings.autoCategorizeFolders) {
        stringResource(R.string.settings_hub_autofolders_on)
    } else {
        stringResource(R.string.settings_hub_autofolders_off)
    }
    val storageSubtitle = stringResource(
        R.string.settings_hub_storage_summary,
        FormatUtils.formatBytes(uiState.storageInfo.availableBytes),
        autoFoldersStatus
    )

    val navBarsBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = contentWindowInsets
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .statusBarsPadding(),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 12.dp,
                end = 16.dp,
                bottom = 12.dp + bottomBarPadding + maxOf(navBarsBottom, innerPadding.calculateBottomPadding())
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header Title + Soft Pill Search Bar
            item(key = "hub_header_search") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(start = 4.dp, top = 6.dp)
                    )

                    SettingsSearchBar(
                        query = searchQuery,
                        onQueryChange = onSearchQueryChange,
                        onClear = {
                            onSearchQueryChange("")
                            focusManager.clearFocus()
                        },
                        onSearchDone = { focusManager.clearFocus() }
                    )
                }
            }

            if (trimmedQuery.isNotEmpty()) {
                // Real-time search results
                item(key = "hub_search_results") {
                    if (filteredResults.isEmpty()) {
                        SettingsGroupCard(contentPadding = PaddingValues(24.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SearchOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(32.dp)
                                )
                                Text(
                                    text = stringResource(R.string.settings_search_no_results_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.settings_search_no_results_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        SettingsGroupCard {
                            filteredResults.forEachIndexed { index, result ->
                                if (index > 0) {
                                    SettingsGroupDivider()
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            focusManager.clearFocus()
                                            onNavigateTo(result.entry.destination, result.entry.key)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = result.title,
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = result.categoryTitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // Group 1: Engine (no top label)
                item(key = "hub_group_engine") {
                    SettingsGroupCard {
                        SettingsHubRow(
                            title = stringResource(R.string.settings_hub_connections_title),
                            subtitle = connectionsSubtitle,
                            icon = Icons.Rounded.Speed,
                            onClick = { onNavigateTo(SettingsDestination.CONNECTIONS, null) }
                        )

                        SettingsGroupDivider(insetStart = true)

                        SettingsHubRow(
                            title = stringResource(R.string.settings_hub_network_title),
                            subtitle = networkSubtitle,
                            icon = Icons.Rounded.Wifi,
                            showWarningDot = !uiState.isIgnoringBatteryOptimizations,
                            onClick = { onNavigateTo(SettingsDestination.NETWORK_POWER, null) }
                        )

                        SettingsGroupDivider(insetStart = true)

                        SettingsHubRow(
                            title = stringResource(R.string.settings_hub_extractor_title),
                            subtitle = extractorSubtitle,
                            icon = Icons.Rounded.SmartDisplay,
                            onClick = { onNavigateTo(SettingsDestination.MEDIA_EXTRACTOR, null) }
                        )

                        SettingsGroupDivider(insetStart = true)

                        val enabledRuleCount = uiState.domainRules.count { it.enabled }
                        SettingsHubRow(
                            title = stringResource(R.string.settings_hub_domain_rules_title),
                            subtitle = if (enabledRuleCount == 0) {
                                stringResource(R.string.settings_hub_domain_rules_empty)
                            } else {
                                stringResource(R.string.settings_hub_domain_rules_count, enabledRuleCount)
                            },
                            icon = Icons.Rounded.Language,
                            onClick = { onNavigateTo(SettingsDestination.DOMAIN_RULES, null) }
                        )
                    }
                }

                // Group 2: Experience (no top label for symmetric spacing between hub cards)
                item(key = "hub_group_experience") {
                    SettingsGroupCard {
                        SettingsHubRow(
                            title = stringResource(R.string.settings_hub_appearance_title),
                            subtitle = appearanceSubtitle,
                            icon = Icons.Rounded.Palette,
                            onClick = {
                                onNavigateTo(SettingsDestination.APPEARANCE_LANGUAGE, null)
                            }
                        )

                        SettingsGroupDivider(insetStart = true)

                        SettingsHubRow(
                            title = stringResource(R.string.settings_hub_browser_title),
                            subtitle = browserSubtitle,
                            icon = Icons.Rounded.Shield,
                            onClick = {
                                onNavigateTo(SettingsDestination.BROWSER_PRIVACY, null)
                            }
                        )

                        SettingsGroupDivider(insetStart = true)

                        SettingsHubRow(
                            title = stringResource(R.string.settings_hub_storage_title),
                            subtitle = storageSubtitle,
                            icon = Icons.Rounded.Storage,
                            onClick = {
                                onNavigateTo(SettingsDestination.STORAGE_DATA, null)
                            }
                        )
                    }
                }

                // Group 3: Info (single sleek row at bottom)
                item(key = "hub_group_about") {
                    SettingsGroupCard {
                        SettingsHubRow(
                            title = stringResource(R.string.settings_hub_about_title),
                            icon = Icons.Rounded.Info,
                            trailingText = "v${BuildConfig.VERSION_NAME}",
                            onClick = { onNavigateTo(SettingsDestination.ABOUT, null) }
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun SettingsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    onSearchDone: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = SdmTheme.cardBorder
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 16.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_search_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearchDone() }),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (query.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_settings_clear_search),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
