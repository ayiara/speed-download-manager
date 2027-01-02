package com.sdm.speeddownloadmanager.ui

import com.sdm.speeddownloadmanager.ui.components.sdmSwipeTilt
import com.sdm.speeddownloadmanager.ui.components.SdmHoldToConfirmButton
import com.sdm.speeddownloadmanager.ui.components.SdmOriginMenuContent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.DownloadScheduleConfig
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.ScheduleConstraintsSpec
import com.sdm.speeddownloadmanager.ui.components.SdmGlidingTabIndicator
import com.sdm.speeddownloadmanager.ui.components.SdmMotionDefaults
import com.sdm.speeddownloadmanager.ui.downloads.BatchImportSheet
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import com.sdm.speeddownloadmanager.util.ChecksumStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun DownloadListRoute(
    viewModel: DownloadViewModel,
    modifier: Modifier = Modifier,
    onOpenBrowser: () -> Unit = {},
    onOpenVideoExtractor: ((String) -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    showDialogsAndSnackbar: Boolean = true,
    isTabActive: Boolean = true,
    bottomBarPadding: Dp = 0.dp,
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    DownloadListScreen(
        uiState = uiState,
        onSelectTab = viewModel::selectTab,
        onSelectCategory = viewModel::selectCategory,
        onToggleGroupExpanded = viewModel::toggleGroupExpanded,
        onToggleTaskSelection = viewModel::toggleTaskSelection,
        onToggleGroupSelection = viewModel::toggleGroupSelection,
        onSelectAllVisible = viewModel::selectAllVisible,
        onClearSelection = viewModel::clearSelection,
        onPauseSelected = viewModel::pauseSelected,
        onResumeSelected = viewModel::resumeSelected,
        onRetrySelected = viewModel::retrySelected,
        onShareSelected = {
            scope.launch {
                shareSelectedDownloads(
                    context = context,
                    items = uiState.selectedShareableItems,
                    onShareLaunched = viewModel::clearSelection,
                    onError = viewModel::showMessage
                )
            }
        },
        onDeleteSelected = viewModel::deleteSelected,
        onPauseGroup = viewModel::pauseGroup,
        onResumeGroup = viewModel::resumeGroup,
        onRetryGroup = viewModel::retryGroup,
        onDeleteGroup = viewModel::deleteGroup,
        onScheduleTaskClick = viewModel::openScheduleDialogForTask,
        onCancelTaskScheduleClick = viewModel::cancelTaskSchedule,
        onStartScheduledTaskNowClick = viewModel::startScheduledTaskNow,
        onTaskPriorityChange = viewModel::setTaskPriority,
        onTaskSpeedLimitChange = viewModel::setTaskSpeedLimit,
        onDuplicateDownloadCopy = viewModel::resolveDuplicateAsCopy,
        onDuplicateReplace = viewModel::resolveDuplicateReplace,
        onDuplicateResumeExisting = viewModel::resolveDuplicateResumeExisting,
        onDuplicateDismiss = viewModel::dismissDuplicateConflict,
        onScheduleGroupClick = viewModel::openScheduleDialogForGroup,
        onCancelGroupScheduleClick = viewModel::cancelGroupSchedule,
        onStartScheduledGroupNowClick = viewModel::startScheduledGroupNow,
        onToggleQuickSpeedLimit = viewModel::toggleQuickSpeedLimit,
        onOpenSearch = viewModel::openSearch,
        onUpdateSearchQuery = viewModel::updateSearchQuery,
        onCloseSearch = viewModel::closeSearch,
        onSelectSortOrder = viewModel::setSortOrder,
        onStartAllClick = viewModel::startAllDownloads,
        onPauseAllClick = viewModel::pauseAllDownloads,
        onOpenBatchDialog = viewModel::openBatchDialog,
        onDismissBatchDialog = viewModel::closeBatchDialog,
        onConfirmBatchDownload = { urls, threads, startImmediately, groupTitle ->
            viewModel.addBatchDownloads(
                urls = urls,
                threadCount = threads,
                startImmediately = startImmediately,
                groupTitle = groupTitle
            )
        },
        onConfirmScheduledBatchDownload = { urls, threads, groupTitle, scheduleConfig ->
            viewModel.addBatchDownloads(
                urls = urls,
                threadCount = threads,
                startImmediately = false,
                groupTitle = groupTitle,
                scheduleConfig = scheduleConfig
            )
        },
        onOpenScheduleDialog = viewModel::openScheduleDialog,
        onDismissScheduleDialog = viewModel::closeScheduleDialog,
        onConfirmSchedule = viewModel::scheduleDownloads,
        onConfirmScheduleConfig = viewModel::confirmScheduleWithConfig,
        onCancelSchedule = viewModel::cancelScheduledDownloads,
        onClearCompletedClick = viewModel::clearCompletedDownloads,
        onOpenAddDialog = { viewModel.openAddDialog() },
        onDismissAddDialog = viewModel::closeAddDialog,
        onConfirmAddDownload = { url, customFileName, threadCount, cookie, referer, userAgent, sourcePageUrl, category, targetSubdir, customHeadersJson, expectedChecksum ->
            viewModel.addDownload(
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
        onConfirmAddScheduledDownload = { url, customFileName, threadCount, cookie, referer, userAgent, sourcePageUrl, category, targetSubdir, customHeadersJson, scheduleConfig, expectedChecksum ->
            viewModel.addScheduledDownload(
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
        },
        onPeekZip = viewModel::peekZipArchive,
        onOpenBrowser = onOpenBrowser,
        onClipboardDownloadClick = { viewModel.downloadFromClipboardBanner(onOpenVideoExtractor) },
        onClipboardDismissClick = viewModel::dismissClipboardBanner,
        onPauseClick = viewModel::pauseDownload,
        onResumeClick = viewModel::resumeDownload,
        onOpenRefreshUrl = viewModel::openRefreshUrlDialog,
        onDismissRefreshUrl = viewModel::closeRefreshUrlDialog,
        onConfirmRefreshUrl = viewModel::refreshUrl,
        onConfirmRestartWithNewUrl = viewModel::confirmRestartWithNewUrl,
        onClearRefreshUrlFeedback = viewModel::clearRefreshUrlFeedback,
        onSmartReAuthClick = viewModel::startSmartReAuth,
        onOpenCompletedClick = { item ->
            openDownloadedFile(
                context = context,
                item = item,
                onError = viewModel::showMessage
            )
        },
        onDeleteClick = viewModel::deleteDownload,
        onDismissHlsDialog = viewModel::dismissHlsDialog,
        onConfirmHlsDownload = viewModel::confirmHlsDownload,
        onDismissDashDialog = viewModel::dismissDashDialog,
        onConfirmDashDownload = viewModel::confirmDashDownload,
        onSnackbarShown = viewModel::consumeSnackbar,
        listState = listState,
        showDialogsAndSnackbar = showDialogsAndSnackbar,
        isTabActive = isTabActive,
        bottomBarPadding = bottomBarPadding,
        contentWindowInsets = contentWindowInsets,
        modifier = modifier
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadListScreen(
    uiState: DownloadListUiState,
    onSelectTab: (DownloadFilterTab) -> Unit,
    onOpenAddDialog: () -> Unit,
    onDismissAddDialog: () -> Unit,
    onConfirmAddDownload: (
        url: String,
        customFileName: String?,
        threadCount: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?,
        category: String?,
        targetSubdir: String?,
        customHeadersJson: String,
        expectedChecksum: String?
    ) -> Unit,
    onClipboardDownloadClick: () -> Unit,
    onClipboardDismissClick: () -> Unit,
    onPauseClick: (Long) -> Unit,
    onResumeClick: (Long) -> Unit,
    onOpenRefreshUrl: (Long) -> Unit,
    onDismissRefreshUrl: () -> Unit,
    onConfirmRefreshUrl: (taskId: Long, newUrl: String, autoResume: Boolean) -> Unit,
    onOpenCompletedClick: (DownloadItemUiModel) -> Unit,
    onDeleteClick: (Long) -> Unit,
    onSnackbarShown: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onSelectCategory: (DownloadCategoryFilter) -> Unit = {},
    onToggleGroupExpanded: (String) -> Unit = {},
    onToggleTaskSelection: (Long) -> Unit = {},
    onToggleGroupSelection: (Collection<Long>) -> Unit = {},
    onSelectAllVisible: () -> Unit = {},
    onClearSelection: () -> Unit = {},
    onPauseSelected: () -> Unit = {},
    onResumeSelected: () -> Unit = {},
    onRetrySelected: () -> Unit = {},
    onShareSelected: () -> Unit = {},
    onDeleteSelected: (deleteFilesFromStorage: Boolean) -> Unit = {},
    onPauseGroup: (String) -> Unit = {},
    onResumeGroup: (String) -> Unit = {},
    onRetryGroup: (String) -> Unit = {},
    onDeleteGroup: (groupId: String, deleteFilesFromStorage: Boolean) -> Unit = { _, _ -> },
    onScheduleTaskClick: (Long) -> Unit = {},
    onCancelTaskScheduleClick: (Long) -> Unit = {},
    onStartScheduledTaskNowClick: (Long) -> Unit = {},
    onTaskPriorityChange: (Long, Int) -> Unit = { _, _ -> },
    onTaskSpeedLimitChange: (Long, Int) -> Unit = { _, _ -> },
    onDuplicateDownloadCopy: () -> Unit = {},
    onDuplicateReplace: () -> Unit = {},
    onDuplicateResumeExisting: () -> Unit = {},
    onDuplicateDismiss: () -> Unit = {},
    onScheduleGroupClick: (String) -> Unit = {},
    onCancelGroupScheduleClick: (String) -> Unit = {},
    onStartScheduledGroupNowClick: (String) -> Unit = {},
    onToggleQuickSpeedLimit: () -> Unit = {},
    onPeekZip: (
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?
    ) -> Unit = { _, _, _, _, _ -> },
    onOpenBrowser: () -> Unit = {},
    onSmartReAuthClick: (Long) -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onUpdateSearchQuery: (String) -> Unit = {},
    onCloseSearch: () -> Unit = {},
    onSelectSortOrder: (DownloadSortOrder) -> Unit = {},
    onStartAllClick: () -> Unit = {},
    onPauseAllClick: () -> Unit = {},
    onOpenBatchDialog: () -> Unit = {},
    onDismissBatchDialog: () -> Unit = {},
    onConfirmBatchDownload: (
        urls: List<String>,
        threadCount: Int,
        startImmediately: Boolean,
        groupTitle: String?
    ) -> Unit = { _, _, _, _ -> },
    onConfirmScheduledBatchDownload: (
        urls: List<String>,
        threadCount: Int,
        groupTitle: String?,
        scheduleConfig: DownloadScheduleConfig
    ) -> Unit = { _, _, _, _ -> },
    onConfirmAddScheduledDownload: (
        url: String,
        customFileName: String?,
        threadCount: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?,
        category: String?,
        targetSubdir: String?,
        customHeadersJson: String,
        scheduleConfig: DownloadScheduleConfig,
        expectedChecksum: String?
    ) -> Unit = { _, _, _, _, _, _, _, _, _, _, _, _ -> },
    onOpenScheduleDialog: () -> Unit = {},
    onDismissScheduleDialog: () -> Unit = {},
    onConfirmSchedule: (hourOfDay: Int, minute: Int) -> Unit = { _, _ -> },
    onConfirmScheduleConfig: (DownloadScheduleConfig) -> Unit = {},
    onCancelSchedule: () -> Unit = {},
    onConfirmRestartWithNewUrl: (taskId: Long, newUrl: String, autoResume: Boolean) -> Unit = { _, _, _ -> },
    onClearRefreshUrlFeedback: () -> Unit = {},
    onClearCompletedClick: () -> Unit = {},
    onDismissHlsDialog: () -> Unit = {},
    onConfirmHlsDownload: (
        selectedMediaUrl: String,
        selectedAudioUrl: String?,
        fileName: String,
        threadCount: Int,
        knownTotalSegments: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?,
        trimStartSec: Double?,
        trimEndSec: Double?
    ) -> Unit = { _, _, _, _, _, _, _, _, _, _, _ -> },
    onDismissDashDialog: () -> Unit = {},
    onConfirmDashDownload: (
        manifestUrl: String,
        selectedVideoTrackId: String?,
        selectedAudioTrackId: String?,
        fileName: String,
        threadCount: Int,
        knownTotalSegments: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?
    ) -> Unit = { _, _, _, _, _, _, _, _, _, _ -> },
    listState: LazyListState = rememberLazyListState(),
    showDialogsAndSnackbar: Boolean = true,
    isTabActive: Boolean = true,
    bottomBarPadding: Dp = 0.dp,
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val navBarsBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var selectedDetailItemId by remember { mutableStateOf<Long?>(null) }
    var pendingDeleteItem by remember { mutableStateOf<DownloadItemUiModel?>(null) }
    var pendingDeleteGroup by remember { mutableStateOf<DownloadListEntry.Group?>(null) }
    var showDeleteSelectedDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showClearCompletedDialog by remember { mutableStateOf(false) }
    val latestItemsState = rememberUpdatedState(uiState.items)

    // Intercept system back button to cleanly exit multi-select or search mode when Downloads tab is active
    BackHandler(enabled = isTabActive && uiState.isMultiSelectMode) {
        onClearSelection()
    }
    BackHandler(enabled = isTabActive && uiState.isSearchActive && !uiState.isMultiSelectMode) {
        onCloseSearch()
    }

    if (showDialogsAndSnackbar) {
        LaunchedEffect(uiState.snackbarEvent?.id) {
            val event = uiState.snackbarEvent ?: return@LaunchedEffect
            snackbarHostState.currentSnackbarData?.dismiss()
            try {
                snackbarHostState.showSnackbar(event.message)
            } finally {
                onSnackbarShown(event.id)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = contentWindowInsets,
        topBar = {
            AnimatedContent(
                targetState = uiState.isMultiSelectMode,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                label = "downloads_topbar_mode"
            ) { multiSelectActive ->
                if (multiSelectActive) {
                    val selectedCount = uiState.selectedTaskIds.size
                    val allVisibleSelected = uiState.batchActions.allVisibleSelected
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = onClearSelection) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_clear_selection)
                                )
                            }
                        },
                        title = {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.selection_count_plural,
                                    selectedCount,
                                    selectedCount
                                ),
                                style = MaterialTheme.typography.titleMedium.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        actions = {
                            TextButton(
                                onClick = onSelectAllVisible,
                                enabled = uiState.items.isNotEmpty()
                            ) {
                                Icon(
                                    imageVector = if (allVisibleSelected) {
                                        Icons.Rounded.Deselect
                                    } else {
                                        Icons.Rounded.SelectAll
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(
                                        if (allVisibleSelected) {
                                            R.string.action_deselect_all
                                        } else {
                                            R.string.action_select_all
                                        }
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                    )
                } else {
                    TopAppBar(
                        title = {
                            AnimatedContent(
                                targetState = uiState.isSearchActive,
                                transitionSpec = {
                                    if (targetState) {
                                        (fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                                            expandHorizontally(
                                                expandFrom = Alignment.End,
                                                clip = false,
                                                animationSpec = SdmMotionDefaults.crispSpring()
                                            ) +
                                            scaleIn(
                                                initialScale = 0.92f,
                                                transformOrigin = TransformOrigin(1f, 0.5f),
                                                animationSpec = SdmMotionDefaults.crispSpring()
                                            )) togetherWith
                                            fadeOut(tween(120))
                                    } else {
                                        fadeIn(tween(180, easing = FastOutSlowInEasing)) togetherWith
                                            (fadeOut(tween(130)) +
                                                shrinkHorizontally(
                                                    shrinkTowards = Alignment.End,
                                                    clip = false,
                                                    animationSpec = SdmMotionDefaults.smoothSpring()
                                                ) +
                                                scaleOut(
                                                    targetScale = 0.92f,
                                                    transformOrigin = TransformOrigin(1f, 0.5f),
                                                    animationSpec = tween(140)
                                                ))
                                    }
                                },
                                label = "downloads_topbar_search_expand"
                            ) { searchOpen ->
                                if (searchOpen) {
                                    DownloadsExpandableSearchCapsule(
                                        query = uiState.searchQuery,
                                        onQueryChange = onUpdateSearchQuery,
                                        onCloseSearch = onCloseSearch,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(end = 4.dp)
                                    )
                                } else {
                                    Text(
                                        text = stringResource(R.string.downloads_title),
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        },
                        actions = {
                            AnimatedVisibility(
                                visible = !uiState.isSearchActive,
                                enter = fadeIn(tween(160)) +
                                    scaleIn(initialScale = 0.85f, animationSpec = SdmMotionDefaults.crispSpring()) +
                                    expandHorizontally(animationSpec = SdmMotionDefaults.crispSpring()),
                                exit = fadeOut(tween(120)) +
                                    scaleOut(targetScale = 0.85f, animationSpec = tween(120)) +
                                    shrinkHorizontally(animationSpec = SdmMotionDefaults.smoothSpring())
                            ) {
                                IconButton(onClick = onOpenSearch) {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = stringResource(R.string.cd_search_downloads)
                                    )
                                }
                            }

                            Box {
                                IconButton(onClick = { showSortMenu = true }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Sort,
                                        contentDescription = stringResource(R.string.cd_sort_downloads)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showSortMenu,
                                    onDismissRequest = { showSortMenu = false }
                                ) {
                                    SdmOriginMenuContent(transformOrigin = TransformOrigin(1f, 0f)) {
                                        DownloadSortOrder.entries.forEach { order ->
                                            DropdownMenuItem(
                                                text = { Text(stringResource(order.labelRes)) },
                                                trailingIcon = if (uiState.sortOrder == order) {
                                                    {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Check,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.primary
                                                        )
                                                    }
                                                } else {
                                                    null
                                                },
                                                onClick = {
                                                    showSortMenu = false
                                                    onSelectSortOrder(order)
                                                }
                                            )
                                        }
                                    }
                                }
                            }

                            Box {
                                IconButton(onClick = { showOverflowMenu = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = stringResource(R.string.cd_more_actions)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showOverflowMenu,
                                    onDismissRequest = { showOverflowMenu = false }
                                ) {
                                    SdmOriginMenuContent(transformOrigin = TransformOrigin(1f, 0f)) {
                                        val hasStartableTasks = uiState.hasStartableTasks ||
                                            uiState.items.any {
                                                it.status == DownloadStatus.PAUSED ||
                                                    it.status == DownloadStatus.QUEUED ||
                                                    it.status == DownloadStatus.FAILED
                                            }
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.menu_start_all)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.PlayArrow,
                                                    contentDescription = null
                                                )
                                            },
                                            enabled = hasStartableTasks,
                                            onClick = {
                                                showOverflowMenu = false
                                                onStartAllClick()
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.menu_pause_all)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.Pause,
                                                    contentDescription = null
                                                )
                                            },
                                            enabled = uiState.activeCount > 0,
                                            onClick = {
                                                showOverflowMenu = false
                                                onPauseAllClick()
                                            }
                                        )
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.batch_sheet_title)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showOverflowMenu = false
                                                onOpenBatchDialog()
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.menu_schedule_downloads)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.Schedule,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showOverflowMenu = false
                                                onOpenScheduleDialog()
                                            }
                                        )
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.menu_clear_completed)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.DeleteSweep,
                                                    contentDescription = null
                                                )
                                            },
                                            enabled = uiState.completedCount > 0,
                                            onClick = {
                                                showOverflowMenu = false
                                                showClearCompletedDialog = true
                                            }
                                        )
                                    }
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    )
                }
            }
        },
        snackbarHost = {
            if (showDialogsAndSnackbar) {
                SnackbarHost(hostState = snackbarHostState)
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
            val scheduledTimeMs = uiState.scheduledStartTimeMs
            AnimatedVisibility(
                visible = scheduledTimeMs != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                if (scheduledTimeMs != null) {
                    ActiveScheduleBanner(
                        scheduledTimeMs = scheduledTimeMs,
                        onEditClick = onOpenScheduleDialog,
                        onCancelClick = onCancelSchedule,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }
            }

            val clipboardUrl = uiState.clipboardBannerUrl
            AnimatedVisibility(
                visible = !clipboardUrl.isNullOrBlank(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                if (!clipboardUrl.isNullOrBlank()) {
                    ClipboardDetectedBanner(
                        url = clipboardUrl,
                        onDownloadClick = onClipboardDownloadClick,
                        onDismissClick = onClipboardDismissClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }
            }

            // Smart Filter Tabs: All, Active, Completed, Failed (with red indicator when failedCount > 0)
            val tabs = DownloadFilterTab.entries
            val selectedIndex = tabs.indexOf(uiState.selectedTab).coerceAtLeast(0)
            val selectedTabIsFailedWithErrors =
                uiState.selectedTab == DownloadFilterTab.FAILED && uiState.failedCount > 0

            PrimaryTabRow(
                selectedTabIndex = selectedIndex,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary,
                indicator = {
                    SdmGlidingTabIndicator(
                        selectedTabIndex = selectedIndex,
                        color = if (selectedTabIsFailedWithErrors) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
            ) {
                tabs.forEach { tab ->
                    val isSelected = uiState.selectedTab == tab
                    val count = when (tab) {
                        DownloadFilterTab.ALL -> uiState.allCount
                        DownloadFilterTab.ACTIVE -> uiState.activeCount
                        DownloadFilterTab.COMPLETED -> uiState.completedCount
                        DownloadFilterTab.FAILED -> uiState.failedCount
                    }
                    val tabLabel = stringResource(tab.labelRes)
                    val isFailedWithErrors = tab == DownloadFilterTab.FAILED && count > 0

                    Tab(
                        selected = isSelected,
                        onClick = { onSelectTab(tab) },
                        selectedContentColor = if (isFailedWithErrors) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = tabLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (count > 0) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = when {
                                            isFailedWithErrors -> MaterialTheme.colorScheme.errorContainer
                                            isSelected -> MaterialTheme.colorScheme.primaryContainer
                                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                                        }
                                    ) {
                                        Text(
                                            text = if (count > 99) "99+" else count.toString(),
                                            style = MaterialTheme.typography.labelSmall.tabular(),
                                            fontWeight = FontWeight.SemiBold,
                                            color = when {
                                                isFailedWithErrors -> MaterialTheme.colorScheme.onErrorContainer
                                                isSelected -> MaterialTheme.colorScheme.onPrimaryContainer
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                        }
                    )
                }
            }

            // Live Speed Telemetry Strip (visible ONLY when downloads are actively transferring or queued)
            AnimatedVisibility(
                visible = uiState.hasLiveDownloads,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                LiveTelemetryStrip(
                    totalSpeedBps = uiState.totalSpeedBytesPerSec,
                    downloadingCount = uiState.downloadingCount,
                    queuedCount = uiState.queuedCount,
                    globalSpeedHistoryBps = uiState.globalSpeedHistoryBps,
                    speedLimitKBps = uiState.speedLimitKBps,
                    onToggleSpeedLimit = onToggleQuickSpeedLimit,
                    onPauseAllClick = onPauseAllClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            // Smart Category Filter Chips (only shown when current tab has > 3 items and populated categories exist)
            val showCategoryChips = uiState.tabItemCount > 3 && uiState.availableCategories.isNotEmpty()
            AnimatedVisibility(
                visible = showCategoryChips,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                CategoryFilterRow(
                    selectedCategory = uiState.selectedCategory,
                    availableCategories = uiState.availableCategories,
                    onSelectCategory = onSelectCategory,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (uiState.hasLiveDownloads) 0.dp else 6.dp, bottom = 2.dp)
                )
            }

            val resolvedBottomInset = bottomBarPadding + maxOf(
                navBarsBottom,
                innerPadding.calculateBottomPadding()
            )
            if (uiState.items.isEmpty()) {
                EmptyDownloadsState(
                    tab = uiState.selectedTab,
                    hasSearchQuery = uiState.searchQuery.isNotBlank() ||
                        uiState.selectedCategory != DownloadCategoryFilter.ALL,
                    onAddLinkClick = onOpenAddDialog,
                    onOpenBrowserClick = onOpenBrowser,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = resolvedBottomInset)
                )
            } else {
                val entries = remember(uiState.displayEntries, uiState.items) {
                    if (uiState.displayEntries.isNotEmpty() || uiState.items.isEmpty()) {
                        uiState.displayEntries
                    } else {
                        DownloadGroupingPolicy.buildEntries(uiState.items, emptySet())
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 10.dp,
                        bottom = 16.dp + resolvedBottomInset
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(
                        items = entries,
                        key = { it.listKey },
                        contentType = { entry ->
                            when (entry) {
                                is DownloadListEntry.SingleItem -> entry.item.status
                                is DownloadListEntry.Group -> "download_group"
                            }
                        }
                    ) { entry ->
                        when (entry) {
                            is DownloadListEntry.SingleItem -> {
                                val item = entry.item
                                val isSelected = item.id in uiState.selectedTaskIds
                                SwipeableDownloadCard(
                                    item = item,
                                    autoCategorizeFolders = uiState.autoCategorizeFolders,
                                    isMultiSelectMode = uiState.isMultiSelectMode,
                                    isSelected = isSelected,
                                    isTabActive = isTabActive,
                                    onCardClick = {
                                        if (uiState.isMultiSelectMode) {
                                            onToggleTaskSelection(item.id)
                                        } else {
                                            selectedDetailItemId = item.id
                                        }
                                    },
                                    onCardLongClick = { onToggleTaskSelection(item.id) },
                                    onPauseClick = { onPauseClick(item.id) },
                                    onResumeClick = { onResumeClick(item.id) },
                                    onRefreshUrlClick = { onOpenRefreshUrl(item.id) },
                                    onSmartReAuthClick = { onSmartReAuthClick(item.id) },
                                    onOpenClick = { onOpenCompletedClick(item) },
                                    onDeleteClick = { pendingDeleteItem = item },
                                    onScheduleClick = { onScheduleTaskClick(item.id) },
                                    onCancelScheduleClick = { onCancelTaskScheduleClick(item.id) },
                                    onStartScheduledNowClick = { onStartScheduledTaskNowClick(item.id) }
                                )
                            }

                            is DownloadListEntry.Group -> {
                                val groupSelectionState = DownloadMultiSelectPolicy.resolveGroupSelectionState(
                                    selectedIds = uiState.selectedTaskIds,
                                    groupItemIds = entry.itemIds
                                )
                                CollapsibleDownloadGroupCard(
                                    group = entry,
                                    selectedTaskIds = uiState.selectedTaskIds,
                                    groupSelectionState = groupSelectionState,
                                    autoCategorizeFolders = uiState.autoCategorizeFolders,
                                    isMultiSelectMode = uiState.isMultiSelectMode,
                                    isTabActive = isTabActive,
                                    onToggleExpand = { onToggleGroupExpanded(entry.groupId) },
                                    onToggleGroupSelection = { onToggleGroupSelection(entry.itemIds) },
                                    onPauseGroupClick = { onPauseGroup(entry.groupId) },
                                    onResumeGroupClick = { onResumeGroup(entry.groupId) },
                                    onRetryGroupClick = { onRetryGroup(entry.groupId) },
                                    onDeleteGroupClick = { pendingDeleteGroup = entry },
                                    onScheduleGroupClick = { onScheduleGroupClick(entry.groupId) },
                                    onCancelGroupScheduleClick = { onCancelGroupScheduleClick(entry.groupId) },
                                    onStartScheduledGroupNowClick = { onStartScheduledGroupNowClick(entry.groupId) },
                                    onChildClick = { child ->
                                        if (uiState.isMultiSelectMode) {
                                            onToggleTaskSelection(child.id)
                                        } else {
                                            selectedDetailItemId = child.id
                                        }
                                    },
                                    onChildLongClick = { child -> onToggleTaskSelection(child.id) },
                                    onChildPauseClick = { child -> onPauseClick(child.id) },
                                    onChildResumeClick = { child -> onResumeClick(child.id) },
                                    onChildRefreshUrlClick = { child -> onOpenRefreshUrl(child.id) },
                                    onChildSmartReAuthClick = { child -> onSmartReAuthClick(child.id) },
                                    onChildOpenClick = onOpenCompletedClick,
                                    onChildDeleteClick = { child -> pendingDeleteItem = child },
                                    onChildScheduleClick = { child -> onScheduleTaskClick(child.id) },
                                    onChildCancelScheduleClick = { child -> onCancelTaskScheduleClick(child.id) },
                                    onChildStartScheduledNowClick = { child -> onStartScheduledTaskNowClick(child.id) }
                                )
                            }
                        }
                    }
                }
            }
            }

            // Adaptive Contextual Bottom Action Bar (replaces floating navigation dock during multi-select)
            AnimatedVisibility(
                visible = uiState.isMultiSelectMode,
                enter = slideInVertically(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                    initialOffsetY = { it }
                ) + fadeIn(animationSpec = tween(durationMillis = 160)),
                exit = slideOutVertically(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                    targetOffsetY = { it }
                ) + fadeOut(animationSpec = tween(durationMillis = 120)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                MultiSelectBottomActionBar(
                    actions = uiState.batchActions,
                    onPauseClick = onPauseSelected,
                    onResumeClick = onResumeSelected,
                    onRetryClick = onRetrySelected,
                    onShareClick = onShareSelected,
                    onDeleteClick = { showDeleteSelectedDialog = true }
                )
            }
        }
    }

    var previewMediaItem by remember { mutableStateOf<DownloadItemUiModel?>(null) }

    selectedDetailItemId?.let { activeDetailId ->
        key(activeDetailId) {
            val itemProvider = remember(activeDetailId, latestItemsState) {
                { latestItemsState.value.firstOrNull { it.id == activeDetailId } }
            }
            DownloadDetailSheet(
                downloadId = activeDetailId,
                itemProvider = itemProvider,
                onDismiss = { selectedDetailItemId = null },
                onOpenCompletedClick = onOpenCompletedClick,
                onRetryClick = onResumeClick,
                onRefreshUrlClick = onOpenRefreshUrl,
                onSmartReAuthClick = onSmartReAuthClick,
                onScheduleClick = onScheduleTaskClick,
                onCancelScheduleClick = onCancelTaskScheduleClick,
                onStartScheduledNowClick = onStartScheduledTaskNowClick,
                onPriorityChange = onTaskPriorityChange,
                onTaskSpeedLimitChange = onTaskSpeedLimitChange,
                onPreviewMediaClick = { previewItem -> previewMediaItem = previewItem }
            )
        }
    }

    previewMediaItem?.let { activePreview ->
        InAppMediaPreviewDialog(
            item = activePreview,
            onDismiss = { previewMediaItem = null },
            onOpenExternally = onOpenCompletedClick
        )
    }

    uiState.duplicateConflict?.let { conflict ->
        val existingItem = uiState.items.firstOrNull { it.id == conflict.existingTaskId }
        val statusText = conflict.existingStatus.name.lowercase().replaceFirstChar { it.uppercase() }
        val bodyRes = if (conflict.reason == com.sdm.speeddownloadmanager.util.DuplicateMatchReason.EXACT_URL) {
            R.string.dialog_duplicate_body_url
        } else {
            R.string.dialog_duplicate_body_filename
        }
        AlertDialog(
            onDismissRequest = onDuplicateDismiss,
            title = { Text(stringResource(R.string.dialog_duplicate_title)) },
            text = {
                Text(
                    text = stringResource(bodyRes, conflict.existingFileName, statusText),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onDuplicateReplace) {
                        Text(stringResource(R.string.action_duplicate_replace))
                    }
                    TextButton(onClick = onDuplicateDownloadCopy) {
                        Text(stringResource(R.string.action_duplicate_download_copy))
                    }
                }
            },
            dismissButton = {
                if (conflict.existingStatus == DownloadStatus.COMPLETED && existingItem != null) {
                    TextButton(
                        onClick = {
                            onDuplicateDismiss()
                            onOpenCompletedClick(existingItem)
                        }
                    ) {
                        Text(stringResource(R.string.action_duplicate_open_existing))
                    }
                } else if (conflict.existingStatus != DownloadStatus.COMPLETED) {
                    TextButton(onClick = onDuplicateResumeExisting) {
                        Text(stringResource(R.string.action_duplicate_resume_existing))
                    }
                } else {
                    TextButton(onClick = onDuplicateDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }
        )
    }

    pendingDeleteItem?.let { targetItem ->
        DeleteDownloadConfirmDialog(
            item = targetItem,
            onDismiss = { pendingDeleteItem = null },
            onConfirmDelete = {
                if (selectedDetailItemId == targetItem.id) {
                    selectedDetailItemId = null
                }
                pendingDeleteItem = null
                onDeleteClick(targetItem.id)
            }
        )
    }

    pendingDeleteGroup?.let { targetGroup ->
        DeleteGroupConfirmDialog(
            group = targetGroup,
            onDismiss = { pendingDeleteGroup = null },
            onConfirmDelete = { deleteFilesFromStorage ->
                if (selectedDetailItemId != null && targetGroup.itemIds.any { it == selectedDetailItemId }) {
                    selectedDetailItemId = null
                }
                pendingDeleteGroup = null
                onDeleteGroup(targetGroup.groupId, deleteFilesFromStorage)
            }
        )
    }

    if (showDeleteSelectedDialog && uiState.selectedTaskIds.isNotEmpty()) {
        val count = uiState.selectedTaskIds.size
        val hasDeletableStorageFiles = uiState.batchActions.hasDeletableStorageFiles
        var deleteFilesFromStorage by remember(showDeleteSelectedDialog) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showDeleteSelectedDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(
                    text = pluralStringResource(
                        R.plurals.dialog_delete_selected_title_plural,
                        count,
                        count
                    ),
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(
                            if (deleteFilesFromStorage && hasDeletableStorageFiles) {
                                R.string.dialog_delete_selected_body_with_files
                            } else {
                                R.string.dialog_delete_selected_body
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (hasDeletableStorageFiles) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (deleteFilesFromStorage) {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (deleteFilesFromStorage) {
                                    MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .toggleable(
                                        value = deleteFilesFromStorage,
                                        role = Role.Checkbox,
                                        onValueChange = { deleteFilesFromStorage = it }
                                    )
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Checkbox(
                                    checked = deleteFilesFromStorage,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = MaterialTheme.colorScheme.error,
                                        checkmarkColor = MaterialTheme.colorScheme.onError
                                    )
                                )
                                Text(
                                    text = stringResource(R.string.dialog_delete_selected_also_files),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                val removeStorageFiles = deleteFilesFromStorage && hasDeletableStorageFiles
                val confirmDelete = {
                    showDeleteSelectedDialog = false
                    onDeleteSelected(removeStorageFiles)
                }
                if (removeStorageFiles) {
                    SdmHoldToConfirmButton(
                        text = stringResource(R.string.hold_to_delete),
                        onConfirmed = confirmDelete
                    )
                } else {
                    Button(
                        onClick = confirmDelete,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Text(stringResource(R.string.action_delete))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteSelectedDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showClearCompletedDialog) {
        AlertDialog(
            onDismissRequest = { showClearCompletedDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.DeleteSweep,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.dialog_clear_completed_title),
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.dialog_clear_completed_body, uiState.completedCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearCompletedDialog = false
                        onClearCompletedClick()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(stringResource(R.string.action_clear_list))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCompletedDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showDialogsAndSnackbar) {
        if (uiState.isAddDialogVisible) {
            AddDownloadDialog(
                prefilledRequest = uiState.prefilledAddRequest,
                defaultThreadCount = uiState.defaultThreadCount,
                autoCategorizeEnabled = uiState.autoCategorizeFolders,
                autoOrganizeByFileType = uiState.autoOrganizeByFileType,
                defaultWifiOnly = uiState.wifiOnly,
                onDismiss = onDismissAddDialog,
                onConfirm = onConfirmAddDownload,
                onScheduleConfirm = onConfirmAddScheduledDownload,
                onPeekZip = onPeekZip,
                onOpenBatchQueue = {
                    onDismissAddDialog()
                    onOpenBatchDialog()
                }
            )
        }

        if (uiState.isBatchDialogVisible) {
            BatchImportSheet(
                defaultThreadCount = uiState.defaultThreadCount,
                defaultWifiOnly = uiState.wifiOnly,
                onDismiss = onDismissBatchDialog,
                onQueueDownloads = { urls, threads, groupTitle ->
                    onConfirmBatchDownload(urls, threads, true, groupTitle)
                },
                onScheduleDownloads = { urls, threads, groupTitle, scheduleConfig ->
                    onConfirmScheduledBatchDownload(urls, threads, groupTitle, scheduleConfig)
                }
            )
        }

        if (uiState.isScheduleDialogVisible) {
            val target = uiState.scheduleDialogTarget
            val activeScheduledStart = when (target) {
                is ScheduleDialogTarget.GlobalQueue -> uiState.scheduledStartTimeMs
                is ScheduleDialogTarget.SingleTask -> target.scheduledAt
                is ScheduleDialogTarget.Group -> target.scheduledAt
            }
            val activeScheduledEnd = when (target) {
                is ScheduleDialogTarget.GlobalQueue -> null
                is ScheduleDialogTarget.SingleTask -> target.scheduleEndAt
                is ScheduleDialogTarget.Group -> target.scheduleEndAt
            }
            val activeConstraintsMask = when (target) {
                is ScheduleDialogTarget.GlobalQueue -> 0
                is ScheduleDialogTarget.SingleTask -> target.scheduleConstraints
                is ScheduleDialogTarget.Group -> target.scheduleConstraints
            }
            ScheduleDownloadDialog(
                activeScheduledTimeMs = activeScheduledStart,
                wifiOnly = uiState.wifiOnly,
                onDismiss = onDismissScheduleDialog,
                onConfirmSchedule = onConfirmSchedule,
                onCancelSchedule = onCancelSchedule,
                initialEndAtMs = activeScheduledEnd,
                initialConstraintsMask = activeConstraintsMask,
                onConfirmScheduleConfig = onConfirmScheduleConfig
            )
        }

        uiState.hlsDialogState?.let { hlsState ->
            HlsQualityDialog(
                state = hlsState,
                onDismiss = onDismissHlsDialog,
                onConfirmDownload = onConfirmHlsDownload
            )
        }

        uiState.dashDialogState?.let { dashState ->
            DashQualityDialog(
                state = dashState,
                onDismiss = onDismissDashDialog,
                onConfirmDownload = onConfirmDashDownload
            )
        }

        uiState.refreshUrlTarget?.let { target ->
            RefreshUrlDialog(
                target = target,
                onDismiss = onDismissRefreshUrl,
                onConfirm = onConfirmRefreshUrl,
                onSmartReAuth = { item -> onSmartReAuthClick(item.id) },
                dialogState = uiState.refreshUrlDialogState,
                onConfirmRestartFromZero = onConfirmRestartWithNewUrl,
                onClearFeedback = onClearRefreshUrlFeedback
            )
        }
    }
}

@Composable
private fun LiveTelemetryStrip(
    totalSpeedBps: Long,
    downloadingCount: Int,
    queuedCount: Int,
    globalSpeedHistoryBps: List<Long>,
    speedLimitKBps: Int,
    onToggleSpeedLimit: () -> Unit,
    onPauseAllClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLimited = speedLimitKBps > 0
    val subtitle = when {
        downloadingCount > 0 && queuedCount > 0 ->
            stringResource(R.string.telemetry_active_and_queued, downloadingCount, queuedCount)
        downloadingCount > 0 ->
            stringResource(R.string.telemetry_active_only, downloadingCount)
        else ->
            stringResource(R.string.telemetry_queued_only, queuedCount)
    }

    OutlinedCard(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = FormatUtils.formatSpeed(totalSpeedBps),
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            CompactSpeedSparkline(
                samplesBps = globalSpeedHistoryBps,
                height = 24.dp,
                modifier = Modifier.width(60.dp)
            )

            // Quick Speed Limit Toggle Chip (>= 48dp interactive target)
            Surface(
                onClick = onToggleSpeedLimit,
                modifier = Modifier.minimumInteractiveComponentSize(),
                shape = RoundedCornerShape(999.dp),
                color = if (isLimited) {
                    SdmTheme.colors.warningContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = if (isLimited) {
                    SdmTheme.colors.onWarningContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Speed,
                        contentDescription = stringResource(R.string.cd_toggle_speed_limit),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (isLimited) {
                            stringResource(
                                R.string.telemetry_limit_active,
                                FormatUtils.formatSpeedLimitKBps(speedLimitKBps)
                            )
                        } else {
                            stringResource(R.string.telemetry_limit_off)
                        },
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            IconButton(
                onClick = onPauseAllClick,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Pause,
                    contentDescription = stringResource(R.string.cd_pause_all_active),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun CategoryFilterRow(
    selectedCategory: DownloadCategoryFilter,
    availableCategories: List<DownloadCategoryFilter>,
    onSelectCategory: (DownloadCategoryFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    val chips = remember(availableCategories) {
        buildList {
            add(DownloadCategoryFilter.ALL)
            addAll(availableCategories)
        }
    }

    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        chips.forEach { category ->
            val selected = selectedCategory == category
            FilterChip(
                selected = selected,
                onClick = { onSelectCategory(category) },
                label = {
                    Text(
                        text = stringResource(category.labelRes),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    }
}

@Composable
private fun SwipeableDownloadCard(
    item: DownloadItemUiModel,
    autoCategorizeFolders: Boolean,
    isMultiSelectMode: Boolean,
    isSelected: Boolean,
    isTabActive: Boolean,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onRefreshUrlClick: () -> Unit,
    onSmartReAuthClick: () -> Unit,
    onOpenClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onScheduleClick: () -> Unit = {},
    onCancelScheduleClick: () -> Unit = {},
    onStartScheduledNowClick: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val swipeState = rememberSwipeToDismissBoxState()

    val canSwipeStartToEnd = !isMultiSelectMode && (
        item.status.isActive ||
            item.status.isResumable ||
            (item.status == DownloadStatus.COMPLETED && !item.exportedUri.isNullOrBlank())
        )

    SwipeToDismissBox(
        state = swipeState,
        gesturesEnabled = !isMultiSelectMode,
        enableDismissFromStartToEnd = canSwipeStartToEnd,
        enableDismissFromEndToStart = !isMultiSelectMode,
        onDismiss = { direction ->
            when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    when {
                        item.status.isActive -> onPauseClick()
                        item.status.isResumable -> onResumeClick()
                        item.status == DownloadStatus.COMPLETED && !item.exportedUri.isNullOrBlank() ->
                            onOpenClick()
                    }
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    onDeleteClick()
                }
                SwipeToDismissBoxValue.Settled -> Unit
            }
            scope.launch {
                swipeState.reset()
            }
        },
        backgroundContent = {
            val direction = swipeState.dismissDirection
            val backgroundColor by animateColorAsState(
                targetValue = when (direction) {
                    SwipeToDismissBoxValue.StartToEnd -> MaterialTheme.colorScheme.primaryContainer
                    SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.errorContainer
                    SwipeToDismissBoxValue.Settled -> Color.Transparent
                },
                label = "swipe_bg_color"
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(backgroundColor)
                    .padding(horizontal = 20.dp),
                contentAlignment = when (direction) {
                    SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
                    SwipeToDismissBoxValue.EndToStart -> Alignment.CenterEnd
                    SwipeToDismissBoxValue.Settled -> Alignment.Center
                }
            ) {
                when (direction) {
                    SwipeToDismissBoxValue.StartToEnd -> {
                        val (icon, labelRes) = when {
                            item.status.isActive -> Icons.Rounded.Pause to R.string.swipe_action_pause
                            item.status == DownloadStatus.COMPLETED ->
                                Icons.AutoMirrored.Rounded.OpenInNew to R.string.swipe_action_open
                            else -> Icons.Rounded.PlayArrow to R.string.swipe_action_resume
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = stringResource(labelRes),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }

                    SwipeToDismissBoxValue.EndToStart -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.swipe_action_delete),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }

                    SwipeToDismissBoxValue.Settled -> Unit
                }
            }
        }
    ) {
        Box(modifier = Modifier.sdmSwipeTilt(swipeState)) {
            DownloadTaskCard(
                item = item,
                autoCategorizeFolders = autoCategorizeFolders,
                isMultiSelectMode = isMultiSelectMode,
                isSelected = isSelected,
                isTabActive = isTabActive,
                onCardClick = onCardClick,
                onCardLongClick = onCardLongClick,
                onPauseClick = onPauseClick,
                onResumeClick = onResumeClick,
                onRefreshUrlClick = onRefreshUrlClick,
                onSmartReAuthClick = onSmartReAuthClick,
                onOpenClick = onOpenClick,
                onDeleteClick = onDeleteClick,
                onScheduleClick = onScheduleClick,
                onCancelScheduleClick = onCancelScheduleClick,
                onStartScheduledNowClick = onStartScheduledNowClick
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadTaskCard(
    item: DownloadItemUiModel,
    autoCategorizeFolders: Boolean,
    isMultiSelectMode: Boolean,
    isSelected: Boolean,
    isTabActive: Boolean,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onRefreshUrlClick: () -> Unit,
    onSmartReAuthClick: () -> Unit,
    onOpenClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onScheduleClick: () -> Unit = {},
    onCancelScheduleClick: () -> Unit = {},
    onStartScheduledNowClick: () -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current

    val cardShape = RoundedCornerShape(16.dp)
    val cardBorder = if (isSelected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else {
        SdmTheme.cardBorder
    }
    val cardContainerColor = if (isSelected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .semantics {
                if (isMultiSelectMode) {
                    selected = isSelected
                }
            }
            .combinedClickable(
                onClick = onCardClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onCardLongClick()
                }
            )
            .animateContentSize(),
        shape = cardShape,
        border = cardBorder,
        colors = CardDefaults.outlinedCardColors(containerColor = cardContainerColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top Row: File Category Icon (44dp) + Title/Metadata + Contextual 1-Tap Action (48dp touch target)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FileCategoryIconBadge(
                    category = item.category,
                    status = item.status,
                    isSelected = false,
                    isTabActive = isTabActive
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    // Compact 1-line metadata row: essential badges + percent / short status
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (item.downloadType == DownloadType.REMOTE_ZIP_ENTRY) {
                            MicroMetaChip(
                                text = stringResource(R.string.card_zip_entry_badge),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (item.downloadType == DownloadType.PAIRED_STREAM) {
                            MicroMetaChip(
                                text = stringResource(
                                    R.string.card_paired_badge,
                                    pairedStreamContainerLabel(item.fileName, item.mimeType)
                                ),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (item.isTrimmedHls) {
                            MicroMetaChip(
                                text = stringResource(R.string.card_trim_short),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                icon = Icons.Rounded.ContentCut
                            )
                        }

                        when (item.status) {
                            DownloadStatus.DOWNLOADING -> {
                                if (item.totalBytes > 0L || item.totalSegments > 0) {
                                    Text(
                                        text = "${item.percent}%",
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            DownloadStatus.MERGING -> {
                                Text(
                                    text = item.statusMessage?.takeIf { it.isNotBlank() }
                                        ?: stringResource(R.string.status_merging),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            DownloadStatus.QUEUED -> {
                                Text(
                                    text = stringResource(R.string.status_queued),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            DownloadStatus.PAUSED -> {
                                val pausedText = if (item.totalBytes > 0L || item.totalSegments > 0) {
                                    "${stringResource(R.string.status_paused)} Ã¢â‚¬Â¢ ${item.percent}%"
                                } else {
                                    stringResource(R.string.status_paused)
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(12.dp),
                                        tint = SdmTheme.colors.warning
                                    )
                                    Text(
                                        text = pausedText,
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        fontWeight = FontWeight.Medium,
                                        color = SdmTheme.colors.onWarningContainer
                                    )
                                }
                            }
                            DownloadStatus.FAILED -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ErrorOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(12.dp),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = stringResource(R.string.status_failed),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            DownloadStatus.CANCELLED -> {
                                Text(
                                    text = stringResource(R.string.status_cancelled),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            DownloadStatus.COMPLETED -> {
                                // Compact completed summary sits cleanly on this line when no progress bar is shown
                                val categoryName = stringResource(item.category.labelRes)
                                val folderText = item.exportedRelativePath
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { FileExporter.formatDisplayRelativePath(it) }
                                    ?: if (autoCategorizeFolders) {
                                        stringResource(R.string.card_folder_categorized, categoryName)
                                    } else {
                                        stringResource(R.string.card_folder_downloads)
                                    }
                                val finalSize = FormatUtils.formatBytes(
                                    if (item.totalBytes > 0L) item.totalBytes else item.downloadedBytes
                                )
                                val timeText = remember(item.updatedAt, item.createdAt) {
                                    formatShortTimestamp(
                                        context,
                                        item.updatedAt.takeIf { it > 0L } ?: item.createdAt
                                    )
                                }
                                val summaryText = buildString {
                                    append(finalSize)
                                    append(" Ã¢â‚¬Â¢ ")
                                    append(folderText)
                                    if (timeText.isNotEmpty()) {
                                        append(" Ã¢â‚¬Â¢ ")
                                        append(timeText)
                                    }
                                }
                                Text(
                                    text = summaryText,
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Right Contextual 1-Tap Quick Action Button + Overflow Menu (non-completed items)
                if (isMultiSelectMode) {
                    Box(
                        modifier = Modifier.size(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(
                                checkedColor = MaterialTheme.colorScheme.primary,
                                checkmarkColor = MaterialTheme.colorScheme.onPrimary,
                                uncheckedColor = MaterialTheme.colorScheme.outline
                            )
                        )
                    }
                } else if (item.status == DownloadStatus.FAILED) {
                    // Subtle overflow menu instead of a duplicate circular Play/Retry button
                    var showFailedOverflow by remember(item.id) { mutableStateOf(false) }
                    Box {
                        IconButton(
                            onClick = { showFailedOverflow = true },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = stringResource(R.string.cd_task_more_actions),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showFailedOverflow,
                            onDismissRequest = { showFailedOverflow = false }
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (item.hasActiveSchedule) {
                                                R.string.action_edit_schedule
                                            } else {
                                                R.string.action_schedule_item
                                            }
                                        )
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Schedule,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    showFailedOverflow = false
                                    onScheduleClick()
                                }
                            )
                            if (item.hasActiveSchedule) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_cancel_schedule)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        showFailedOverflow = false
                                        onCancelScheduleClick()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_view_details)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Info,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    showFailedOverflow = false
                                    onCardClick()
                                }
                            )
                            if (!item.sourcePageUrl.isNullOrBlank()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_smart_reauth)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoFixHigh,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        showFailedOverflow = false
                                        onSmartReAuthClick()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_delete)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    showFailedOverflow = false
                                    onDeleteClick()
                                }
                            )
                        }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        CardQuickActionButton(
                            item = item,
                            onPauseClick = onPauseClick,
                            onResumeClick = onResumeClick,
                            onOpenClick = onOpenClick
                        )
                        if (item.status != DownloadStatus.COMPLETED) {
                            var showTaskMenu by remember(item.id) { mutableStateOf(false) }
                            Box {
                                IconButton(
                                    onClick = { showTaskMenu = true },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = stringResource(R.string.cd_task_more_actions),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showTaskMenu,
                                    onDismissRequest = { showTaskMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (item.hasActiveSchedule) {
                                                        R.string.action_edit_schedule
                                                    } else {
                                                        R.string.action_schedule_item
                                                    }
                                                )
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Schedule,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = {
                                            showTaskMenu = false
                                            onScheduleClick()
                                        }
                                    )
                                    if (item.hasActiveSchedule) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.action_start_now)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.PlayArrow,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showTaskMenu = false
                                                onStartScheduledNowClick()
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.action_cancel_schedule)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.Close,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showTaskMenu = false
                                                onCancelScheduleClick()
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_refresh_link)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Link,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = {
                                            showTaskMenu = false
                                            onRefreshUrlClick()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_view_details)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Info,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = {
                                            showTaskMenu = false
                                            onCardClick()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = stringResource(R.string.action_delete),
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        onClick = {
                                            showTaskMenu = false
                                            onDeleteClick()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Progress / Segment Map + Telemetry (hidden for COMPLETED to keep completed cards crisp & compact)
            when (item.status) {
                DownloadStatus.DOWNLOADING -> {
                    val progressFraction = item.progressFraction
                    val displayBlocks = remember(
                        item.threadBlocks,
                        item.chunkProgresses,
                        item.status,
                        item.downloadType,
                        item.configuredThreads,
                        item.activeThreads,
                        item.supportsRange,
                        item.totalSegments,
                        item.completedSegments,
                        progressFraction
                    ) {
                        resolveDisplayThreadBlocks(item)
                    }
                    if (displayBlocks.isNotEmpty()) {
                        SegmentMapBar(
                            threadBlocks = displayBlocks,
                            barHeight = 7.dp,
                            cornerRadius = 3.5.dp,
                            gapWidth = 3.dp,
                            isActive = isTabActive
                        )
                    } else if (progressFraction == null) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { progressFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                    }

                    // Bottom telemetry row: downloaded/total left + speed/ETA + mini sparkline right
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = buildProgressSummaryText(item),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val activeLocale = FormatUtils.currentLocale()
                            val isConnecting = item.activeThreads == 0 || item.speedBytesPerSec == 0L
                            val speedAndEta = if (isConnecting) {
                                stringResource(R.string.card_connecting)
                            } else {
                                val etaPart = item.etaSeconds?.let { " Ã¢â‚¬Â¢ ${FormatUtils.formatEta(it, activeLocale)}" }.orEmpty()
                                "${FormatUtils.formatSpeed(item.speedBytesPerSec)}$etaPart"
                            }
                            Text(
                                text = speedAndEta,
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )

                            CompactSpeedSparkline(
                                samplesBps = item.speedHistoryBps,
                                height = 16.dp,
                                strokeWidth = 1.5.dp,
                                showLiveDot = false,
                                modifier = Modifier.width(52.dp)
                            )
                        }
                    }
                }

                DownloadStatus.MERGING -> {
                    val mergeFraction = item.progressFraction
                    val mergeBlocks = remember(
                        item.threadBlocks,
                        item.chunkProgresses,
                        item.status,
                        item.downloadType,
                        item.configuredThreads,
                        item.activeThreads,
                        item.supportsRange,
                        item.totalSegments,
                        item.completedSegments,
                        mergeFraction
                    ) {
                        resolveDisplayThreadBlocks(item)
                    }
                    if (mergeBlocks.isNotEmpty()) {
                        SegmentMapBar(
                            threadBlocks = mergeBlocks,
                            barHeight = 7.dp,
                            cornerRadius = 3.5.dp,
                            gapWidth = 3.dp,
                            isActive = false
                        )
                    } else if (mergeFraction != null) {
                        LinearProgressIndicator(
                            progress = { mergeFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = buildProgressSummaryText(item),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val mergingLabel = item.mergeProgressPercent?.let { pct ->
                            stringResource(R.string.card_merging_video_progress, pct)
                        } ?: stringResource(R.string.card_merging_video)
                        Text(
                            text = mergingLabel,
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                DownloadStatus.QUEUED, DownloadStatus.PAUSED, DownloadStatus.CANCELLED -> {
                    val pausedBlocks = remember(
                        item.threadBlocks,
                        item.chunkProgresses,
                        item.status,
                        item.downloadType,
                        item.configuredThreads,
                        item.activeThreads,
                        item.supportsRange,
                        item.totalSegments,
                        item.completedSegments,
                        item.progressFraction
                    ) {
                        resolveDisplayThreadBlocks(item)
                    }
                    if (pausedBlocks.isNotEmpty()) {
                        SegmentMapBar(
                            threadBlocks = pausedBlocks,
                            barHeight = 5.dp,
                            cornerRadius = 2.5.dp,
                            gapWidth = 3.dp,
                            isActive = false
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { item.progressFraction ?: 0f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = if (item.status == DownloadStatus.PAUSED) {
                                SdmTheme.colors.warning
                            } else {
                                MaterialTheme.colorScheme.secondary
                            },
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = buildProgressSummaryText(item),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (item.status == DownloadStatus.PAUSED && !item.errorMessage.isNullOrBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Info,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = SdmTheme.colors.warning
                                )
                                Text(
                                    text = item.errorMessage,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SdmTheme.colors.onWarningContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                DownloadStatus.FAILED -> {
                    val userErrorMessage = remember(item.errorMessage) {
                        DownloadErrorFormatter.formatUserMessage(context, item.errorMessage)
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(16.dp),
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = userErrorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }

                    // Primary CTA (Retry download) spans the full width; the secondary actions share
                    // a row with equal weight so neither label can be squeezed or overflow. Smart
                    // Re-Auth only appears when the failure is an access refusal on a TikTok CDN host,
                    // matching what the error copy tells the user to do.
                    if (!isMultiSelectMode) {
                        val showSmartReAuth = SmartReAuthAffordance.isEligible(
                            sourcePageUrl = item.sourcePageUrl,
                            mediaUrl = item.url,
                            rawError = item.errorMessage
                        )
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onResumeClick,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_retry_download),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = onRefreshUrlClick,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Link,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.action_refresh_link),
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (showSmartReAuth) {
                                    OutlinedButton(
                                        onClick = onSmartReAuthClick,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoFixHigh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.action_smart_reauth),
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                DownloadStatus.COMPLETED -> Unit
            }

            if (!item.expectedChecksum.isNullOrBlank()) {
                ChecksumStatusChip(
                    checksumStatus = item.checksumStatus,
                    downloadStatus = item.status
                )
            }

            if (item.hasActiveSchedule && !isMultiSelectMode && item.status != DownloadStatus.COMPLETED) {
                val scheduledStart = item.scheduledAt
                if (scheduledStart != null) {
                    ScheduleStatusStrip(
                        scheduledAt = scheduledStart,
                        scheduleEndAt = item.scheduleEndAt,
                        scheduleConstraints = item.scheduleConstraints,
                        onEditClick = onScheduleClick,
                        onStartNowClick = onStartScheduledNowClick,
                        onCancelScheduleClick = onCancelScheduleClick
                    )
                }
            }
        }
    }
}

@Composable
internal fun ChecksumStatusChip(
    checksumStatus: String?,
    downloadStatus: DownloadStatus,
    modifier: Modifier = Modifier
) {
    val style = when (checksumStatus) {
        ChecksumStatus.VERIFIED -> ChecksumBadgeStyle(
            bgColor = SdmTheme.colors.success.copy(alpha = 0.14f),
            fgColor = SdmTheme.colors.success,
            icon = Icons.Rounded.VerifiedUser,
            labelRes = R.string.checksum_badge_verified
        )
        ChecksumStatus.MISMATCH -> ChecksumBadgeStyle(
            bgColor = MaterialTheme.colorScheme.errorContainer,
            fgColor = MaterialTheme.colorScheme.error,
            icon = Icons.Rounded.ErrorOutline,
            labelRes = R.string.checksum_badge_mismatch
        )
        ChecksumStatus.ERROR -> ChecksumBadgeStyle(
            bgColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
            fgColor = MaterialTheme.colorScheme.error,
            icon = Icons.Rounded.ErrorOutline,
            labelRes = R.string.checksum_badge_error
        )
        else -> {
            if (downloadStatus == DownloadStatus.COMPLETED) {
                ChecksumBadgeStyle(
                    bgColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    fgColor = MaterialTheme.colorScheme.primary,
                    icon = Icons.Rounded.VerifiedUser,
                    labelRes = R.string.checksum_badge_verifying
                )
            } else {
                ChecksumBadgeStyle(
                    bgColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    fgColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    icon = Icons.Rounded.VerifiedUser,
                    labelRes = R.string.checksum_badge_pending
                )
            }
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = style.bgColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = style.icon,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = style.fgColor
            )
            Text(
                text = stringResource(style.labelRes),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = style.fgColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private data class ChecksumBadgeStyle(
    val bgColor: Color,
    val fgColor: Color,
    val icon: ImageVector,
    val labelRes: Int
)

@Composable
private fun FileCategoryIconBadge(
    category: DownloadCategoryFilter,
    status: DownloadStatus,
    isSelected: Boolean,
    isTabActive: Boolean = true
) {
    val icon: ImageVector = when (category) {
        DownloadCategoryFilter.VIDEO -> Icons.Rounded.Movie
        DownloadCategoryFilter.AUDIO -> Icons.Rounded.MusicNote
        DownloadCategoryFilter.ARCHIVE -> Icons.Rounded.FolderZip
        DownloadCategoryFilter.APP -> Icons.Rounded.Android
        DownloadCategoryFilter.DOCUMENT -> Icons.Rounded.Description
        DownloadCategoryFilter.IMAGES -> Icons.Rounded.Image
        DownloadCategoryFilter.OTHER, DownloadCategoryFilter.ALL -> Icons.AutoMirrored.Rounded.InsertDriveFile
    }

    // Reserve saturated primary accent for active transfers; keep idle category badges crisp neutral
    val isActiveTransfer = status == DownloadStatus.DOWNLOADING || status == DownloadStatus.MERGING
    val tint = if (isActiveTransfer) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val containerColor = if (isActiveTransfer) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }

    // Only run infinite transition for actively DOWNLOADING tasks while tab is visible; defer read to Draw phase
    val isPulsing = isTabActive && status == DownloadStatus.DOWNLOADING
    val dotAlphaState: State<Float>? = if (isPulsing) {
        val transition = rememberInfiniteTransition(label = "status_dot_pulse")
        transition.animateFloat(
            initialValue = 0.4f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "status_dot_alpha"
        )
    } else {
        null
    }

    val dotColor = when (status) {
        DownloadStatus.COMPLETED -> SdmTheme.colors.success
        DownloadStatus.DOWNLOADING, DownloadStatus.MERGING -> MaterialTheme.colorScheme.primary
        DownloadStatus.QUEUED -> MaterialTheme.colorScheme.secondary
        DownloadStatus.PAUSED -> SdmTheme.colors.warning
        DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
        DownloadStatus.CANCELLED -> MaterialTheme.colorScheme.outline
    }

    Box(modifier = Modifier.size(44.dp)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(12.dp))
                .background(
                    if (isSelected) MaterialTheme.colorScheme.primary else containerColor
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isSelected) Icons.Rounded.Check else icon,
                contentDescription = null,
                tint = if (isSelected) MaterialTheme.colorScheme.onPrimary else tint,
                modifier = Modifier.size(22.dp)
            )
        }

        if (!isSelected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = dotAlphaState?.value ?: 1f }
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
        }
    }
}

@Composable
private fun CardQuickActionButton(
    item: DownloadItemUiModel,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onOpenClick: () -> Unit
) {
    val (icon, contentDescRes, containerColor, contentColor, onClick) = when {
        item.status.isActive -> QuickActionSpec(
            icon = Icons.Rounded.Pause,
            contentDescRes = R.string.cd_quick_pause,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            onClick = onPauseClick
        )
        item.status.isResumable && item.status != DownloadStatus.FAILED -> QuickActionSpec(
            icon = Icons.Rounded.PlayArrow,
            contentDescRes = R.string.cd_quick_resume,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            onClick = onResumeClick
        )
        item.status == DownloadStatus.COMPLETED && !item.exportedUri.isNullOrBlank() -> QuickActionSpec(
            icon = Icons.AutoMirrored.Rounded.OpenInNew,
            contentDescRes = R.string.cd_quick_open,
            containerColor = SdmTheme.colors.successContainer,
            contentColor = SdmTheme.colors.onSuccessContainer,
            onClick = onOpenClick
        )
        else -> return
    }

    IconButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp)
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = CircleShape,
            color = containerColor,
            contentColor = contentColor
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = stringResource(contentDescRes),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

private data class QuickActionSpec(
    val icon: ImageVector,
    val contentDescRes: Int,
    val containerColor: Color,
    val contentColor: Color,
    val onClick: () -> Unit
)

/**
 * Resolves the human-friendly media container label (e.g. `MP4`, `WebM`) for a paired
 * adaptive-stream task, based on the task's target output file extension / MIME type.
 *
 * Purely presentational: the underlying muxing and paired-stream pipeline is untouched.
 */
internal fun pairedStreamContainerLabel(fileName: String, mimeType: String): String {
    val ext = fileName
        .substringAfterLast('.', "")
        .trim()
        .lowercase(Locale.ROOT)
        .takeIf { it.isNotEmpty() && it.length <= 5 && it.all { ch -> ch.isLetterOrDigit() } }

    return when (ext) {
        "mp4", "m4v" -> "MP4"
        "webm" -> "WebM"
        "mkv" -> "MKV"
        "mov" -> "MOV"
        "ts" -> "TS"
        "m4a" -> "M4A"
        "opus" -> "OPUS"
        else -> when (mimeType.trim().lowercase(Locale.ROOT)) {
            "video/mp4" -> "MP4"
            "video/webm" -> "WebM"
            "video/x-matroska" -> "MKV"
            "video/quicktime" -> "MOV"
            else -> "VIDEO"
        }
    }
}

@Composable
private fun MicroMetaChip(
    text: String,
    containerColor: Color,
    contentColor: Color,
    icon: ImageVector? = null
) {
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = containerColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(11.dp),
                    tint = contentColor
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.tabular(),
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun buildProgressSummaryText(item: DownloadItemUiModel): String {
    return if (item.downloadType == DownloadType.HLS || item.downloadType == DownloadType.DASH) {
        when {
            item.totalSegments > 0 ->
                stringResource(
                    R.string.card_segments_progress,
                    item.completedSegments,
                    item.totalSegments,
                    FormatUtils.formatBytes(item.downloadedBytes)
                )
            else ->
                stringResource(
                    R.string.card_loading_segments,
                    FormatUtils.formatBytes(item.downloadedBytes)
                )
        }
    } else if (item.downloadType == DownloadType.PAIRED_STREAM) {
        val bytesText = when {
            item.totalBytes > 0L ->
                "${FormatUtils.formatBytes(item.downloadedBytes)} / ${FormatUtils.formatBytes(item.totalBytes)}"
            item.downloadedBytes > 0L ->
                FormatUtils.formatBytes(item.downloadedBytes)
            else -> null
        }
        val isPaused = item.status == DownloadStatus.PAUSED
        // A paused task keeps the last streaming stage label (",Downloading video & audioÃ¢â‚¬Â¦") in
        // runtime metrics, so fall back to an explicit paused subtitle instead of showing it.
        val stageText = if (isPaused) {
            stringResource(R.string.paired_stream_paused_tap_to_resume)
        } else {
            item.statusMessage?.takeIf { it.isNotBlank() }
        }
        when {
            stageText != null && bytesText != null -> "$stageText Ã¢â‚¬Â¢ $bytesText"
            stageText != null -> stageText
            bytesText != null -> bytesText
            else -> stringResource(R.string.paired_stream_downloading_streams)
        }
    } else {
        if (item.totalBytes > 0L) {
            "${FormatUtils.formatBytes(item.downloadedBytes)} / ${FormatUtils.formatBytes(item.totalBytes)}"
        } else {
            FormatUtils.formatBytes(item.downloadedBytes)
        }
    }
}

private fun formatShortTimestamp(context: Context, timestampMs: Long): String {
    if (timestampMs <= 0L) return ""
    val now = System.currentTimeMillis()
    val diff = now - timestampMs
    if (diff in 0L..60_000L) {
        return context.getString(R.string.time_just_now)
    }

    val targetCal = Calendar.getInstance().apply { timeInMillis = timestampMs }
    val todayCal = Calendar.getInstance()
    val isSameDay = targetCal.get(Calendar.YEAR) == todayCal.get(Calendar.YEAR) &&
        targetCal.get(Calendar.DAY_OF_YEAR) == todayCal.get(Calendar.DAY_OF_YEAR)
    if (isSameDay) {
        return DateFormat.getTimeFormat(context).format(Date(timestampMs))
    }

    todayCal.add(Calendar.DAY_OF_YEAR, -1)
    val isYesterday = targetCal.get(Calendar.YEAR) == todayCal.get(Calendar.YEAR) &&
        targetCal.get(Calendar.DAY_OF_YEAR) == todayCal.get(Calendar.DAY_OF_YEAR)
    if (isYesterday) {
        return context.getString(R.string.time_yesterday)
    }

    return DateUtils.formatDateTime(
        context,
        timestampMs,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    )
}

@Composable
private fun ActiveScheduleBanner(
    scheduledTimeMs: Long,
    onEditClick: () -> Unit,
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val formattedSchedule = remember(scheduledTimeMs) { formatScheduledTime(context, scheduledTimeMs) }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Schedule,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.banner_schedule_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = stringResource(R.string.banner_schedule_subtitle, formattedSchedule),
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                )
            }
            TextButton(
                onClick = onEditClick,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(stringResource(R.string.action_edit))
            }
            TextButton(
                onClick = onCancelClick,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    }
}

@Composable
private fun ClipboardDetectedBanner(
    url: String,
    onDownloadClick: () -> Unit,
    onDismissClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentPaste,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.banner_clipboard_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onDismissClick,
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(stringResource(R.string.action_close))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onDownloadClick,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(stringResource(R.string.action_download))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyDownloadsState(
    tab: DownloadFilterTab,
    modifier: Modifier = Modifier,
    hasSearchQuery: Boolean = false,
    onAddLinkClick: () -> Unit = {},
    onOpenBrowserClick: () -> Unit = {}
) {
    val icon = when {
        hasSearchQuery -> Icons.Rounded.Search
        tab == DownloadFilterTab.COMPLETED -> Icons.Rounded.DownloadDone
        tab == DownloadFilterTab.FAILED -> Icons.Rounded.CheckCircle
        else -> Icons.Rounded.CloudDownload
    }
    val (titleRes, subtitleRes) = when {
        hasSearchQuery -> R.string.empty_search_title to R.string.empty_search_subtitle
        tab == DownloadFilterTab.ALL -> R.string.empty_all_title to R.string.empty_all_subtitle
        tab == DownloadFilterTab.ACTIVE -> R.string.empty_active_title to R.string.empty_active_subtitle
        tab == DownloadFilterTab.FAILED -> R.string.empty_failed_title to R.string.empty_failed_subtitle
        else -> R.string.empty_completed_title to R.string.empty_completed_subtitle
    }

    Box(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 400.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(subtitleRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            if (!hasSearchQuery && tab != DownloadFilterTab.FAILED) {
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onAddLinkClick,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_add_link))
                    }
                    OutlinedButton(
                        onClick = onOpenBrowserClick,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_open_browser))
                    }
                }
            }

            if (tab == DownloadFilterTab.ALL && !hasSearchQuery) {
                Spacer(modifier = Modifier.height(10.dp))
                EmptyQuickGuideCard()
            }
        }
    }
}

@Composable
private fun EmptyQuickGuideCard(
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = SdmTheme.cardBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.empty_guide_title),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            EmptyQuickGuideRow(
                icon = Icons.Rounded.Share,
                text = stringResource(R.string.empty_guide_step_share)
            )
            EmptyQuickGuideRow(
                icon = Icons.Rounded.ContentPaste,
                text = stringResource(R.string.empty_guide_step_paste)
            )
            EmptyQuickGuideRow(
                icon = Icons.Rounded.Public,
                text = stringResource(R.string.empty_guide_step_browser)
            )
        }
    }
}

@Composable
private fun EmptyQuickGuideRow(
    icon: ImageVector,
    text: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            modifier = Modifier.size(32.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun DeleteDownloadConfirmDialog(
    item: DownloadItemUiModel,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit
) {
    val bodyMessage = when {
        item.status.isActive ->
            stringResource(R.string.dialog_delete_active_body, item.fileName)
        item.status == DownloadStatus.COMPLETED ->
            stringResource(R.string.dialog_delete_completed_body, item.fileName)
        else ->
            stringResource(R.string.dialog_delete_other_body, item.fileName)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(
                text = stringResource(R.string.dialog_delete_title),
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Text(
                text = bodyMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirmDelete,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Text(stringResource(R.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

private fun openDownloadedFile(
    context: Context,
    item: DownloadItemUiModel,
    onError: (String) -> Unit
) {
    val exportedUri = item.exportedUri?.takeIf { it.isNotBlank() }
    if (exportedUri == null) {
        onError(context.getString(R.string.msg_file_location_missing))
        return
    }

    val uri = runCatching { exportedUri.toUri() }.getOrNull()
    if (uri == null) {
        onError(context.getString(R.string.msg_file_uri_invalid))
        return
    }

    val resolvedMime = item.mimeType
        .takeIf { it.isNotBlank() && it != "application/octet-stream" }
        ?: runCatching { context.contentResolver.getType(uri) }.getOrNull()
        ?: "*/*"

    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, resolvedMime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    try {
        context.startActivity(viewIntent)
    } catch (_: ActivityNotFoundException) {
        onError(context.getString(R.string.msg_no_app_to_open, item.fileName))
    } catch (_: SecurityException) {
        onError(context.getString(R.string.msg_open_permission_denied))
    } catch (_: Exception) {
        onError(context.getString(R.string.msg_open_file_failed))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollapsibleDownloadGroupCard(
    group: DownloadListEntry.Group,
    selectedTaskIds: Set<Long>,
    groupSelectionState: GroupSelectionState,
    autoCategorizeFolders: Boolean,
    isMultiSelectMode: Boolean,
    isTabActive: Boolean,
    onToggleExpand: () -> Unit,
    onToggleGroupSelection: () -> Unit,
    onPauseGroupClick: () -> Unit,
    onResumeGroupClick: () -> Unit,
    onRetryGroupClick: () -> Unit,
    onDeleteGroupClick: () -> Unit,
    onScheduleGroupClick: () -> Unit = {},
    onCancelGroupScheduleClick: () -> Unit = {},
    onStartScheduledGroupNowClick: () -> Unit = {},
    onChildClick: (DownloadItemUiModel) -> Unit,
    onChildLongClick: (DownloadItemUiModel) -> Unit,
    onChildPauseClick: (DownloadItemUiModel) -> Unit,
    onChildResumeClick: (DownloadItemUiModel) -> Unit,
    onChildRefreshUrlClick: (DownloadItemUiModel) -> Unit,
    onChildSmartReAuthClick: (DownloadItemUiModel) -> Unit,
    onChildOpenClick: (DownloadItemUiModel) -> Unit,
    onChildDeleteClick: (DownloadItemUiModel) -> Unit,
    onChildScheduleClick: (DownloadItemUiModel) -> Unit = {},
    onChildCancelScheduleClick: (DownloadItemUiModel) -> Unit = {},
    onChildStartScheduledNowClick: (DownloadItemUiModel) -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    var showGroupMenu by remember(group.groupId) { mutableStateOf(false) }

    val isGroupSelected = groupSelectionState != GroupSelectionState.NONE
    val chevronRotation by animateFloatAsState(
        targetValue = if (group.isExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "group_chevron_rotation"
    )

    val cardShape = RoundedCornerShape(18.dp)
    val cardBorder = if (isGroupSelected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else if (group.isExpanded) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    } else {
        SdmTheme.cardBorder
    }
    val cardContainerColor = if (isGroupSelected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .semantics {
                if (isMultiSelectMode) {
                    selected = groupSelectionState == GroupSelectionState.ALL
                }
            },
        shape = cardShape,
        border = cardBorder,
        colors = CardDefaults.outlinedCardColors(containerColor = cardContainerColor)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Group Header (tap toggles expand in normal mode or toggles group selection in multi-select;
            // long-press always selects/deselects all items in the group)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = {
                            if (isMultiSelectMode) {
                                onToggleGroupSelection()
                            } else {
                                onToggleExpand()
                            }
                        },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleGroupSelection()
                        }
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Left group badge icon
                    Surface(
                        modifier = Modifier.size(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = when {
                            group.isAllCompleted -> SdmTheme.colors.successContainer
                            group.failedCount > 0 && !group.isActiveTransfer ->
                                MaterialTheme.colorScheme.errorContainer
                            else -> MaterialTheme.colorScheme.primaryContainer
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Collections,
                                contentDescription = null,
                                tint = when {
                                    group.isAllCompleted -> SdmTheme.colors.onSuccessContainer
                                    group.failedCount > 0 && !group.isActiveTransfer ->
                                        MaterialTheme.colorScheme.onErrorContainer
                                    else -> MaterialTheme.colorScheme.onPrimaryContainer
                                },
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    // Middle: Group title + item count badge + status summary
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = group.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                            ) {
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.group_item_count_plural,
                                        group.totalCount,
                                        group.totalCount
                                    ),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    maxLines = 1
                                )
                            }
                        }

                        // Status summary line (e.g. "2/4 completed Ã¢â‚¬Â¢ 3.2 MB/s")
                        val completedLabel = stringResource(
                            R.string.group_status_completed_ratio,
                            group.completedCount,
                            group.totalCount
                        )
                        val extraSummary = when {
                            group.isAllCompleted && group.totalKnownBytes > 0L ->
                                FormatUtils.formatBytes(group.totalKnownBytes)
                            group.aggregateSpeedBytesPerSec > 0L ->
                                FormatUtils.formatSpeed(group.aggregateSpeedBytesPerSec)
                            group.isActiveTransfer ->
                                stringResource(R.string.group_status_active_count, group.activeCount)
                            group.failedCount > 0 ->
                                stringResource(R.string.group_status_failed_count, group.failedCount)
                            group.pausedCount > 0 ->
                                stringResource(R.string.group_status_paused_count, group.pausedCount)
                            else -> null
                        }
                        val statusColor = when {
                            group.isAllCompleted -> SdmTheme.colors.success
                            group.isActiveTransfer -> MaterialTheme.colorScheme.primary
                            group.failedCount > 0 -> MaterialTheme.colorScheme.error
                            group.pausedCount > 0 -> SdmTheme.colors.onWarningContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (group.isAllCompleted) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = SdmTheme.colors.success,
                                    modifier = Modifier.size(13.dp)
                                )
                            } else if (group.failedCount > 0 && !group.isActiveTransfer) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Text(
                                text = if (extraSummary != null) {
                                    "$completedLabel Ã¢â‚¬Â¢ $extraSummary"
                                } else {
                                    completedLabel
                                },
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                fontWeight = if (group.isActiveTransfer || group.isAllCompleted) {
                                    FontWeight.SemiBold
                                } else {
                                    FontWeight.Medium
                                },
                                color = statusColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Right controls: TriStateCheckbox + expand in multi-select, or expand + overflow menu in normal mode
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        IconButton(
                            onClick = onToggleExpand,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = stringResource(
                                    if (group.isExpanded) {
                                        R.string.cd_collapse_group
                                    } else {
                                        R.string.cd_expand_group
                                    }
                                ),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(22.dp)
                                    .graphicsLayer { rotationZ = chevronRotation }
                            )
                        }

                        if (isMultiSelectMode) {
                            val toggleState = when (groupSelectionState) {
                                GroupSelectionState.ALL -> ToggleableState.On
                                GroupSelectionState.PARTIAL -> ToggleableState.Indeterminate
                                GroupSelectionState.NONE -> ToggleableState.Off
                            }
                            TriStateCheckbox(
                                state = toggleState,
                                onClick = onToggleGroupSelection,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = MaterialTheme.colorScheme.primary,
                                    checkmarkColor = MaterialTheme.colorScheme.onPrimary,
                                    uncheckedColor = MaterialTheme.colorScheme.outline
                                )
                            )
                        } else {
                            Box {
                                IconButton(
                                    onClick = { showGroupMenu = true },
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = stringResource(R.string.cd_group_more_actions),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showGroupMenu,
                                    onDismissRequest = { showGroupMenu = false }
                                ) {
                                    if (group.canPauseAll) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.action_group_pause_all)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.Pause,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showGroupMenu = false
                                                onPauseGroupClick()
                                            }
                                        )
                                    }
                                    if (group.canResumeAll) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.action_group_resume_all)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.PlayArrow,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showGroupMenu = false
                                                onResumeGroupClick()
                                            }
                                        )
                                    }
                                    if (group.canRetryFailed) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.action_group_retry_failed)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.Refresh,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showGroupMenu = false
                                                onRetryGroupClick()
                                            }
                                        )
                                    }
                                    if (!group.isAllCompleted) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(
                                                        if (group.hasActiveSchedule) {
                                                            R.string.action_edit_schedule
                                                        } else {
                                                            R.string.action_group_schedule
                                                        }
                                                    )
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.Schedule,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showGroupMenu = false
                                                onScheduleGroupClick()
                                            }
                                        )
                                    }
                                    if (group.hasActiveSchedule) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.action_start_now)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.PlayArrow,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showGroupMenu = false
                                                onStartScheduledGroupNowClick()
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.action_cancel_schedule)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.Close,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                showGroupMenu = false
                                                onCancelGroupScheduleClick()
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_group_select_all)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.SelectAll,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = {
                                            showGroupMenu = false
                                            onToggleGroupSelection()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = stringResource(R.string.action_group_delete),
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        onClick = {
                                            showGroupMenu = false
                                            onDeleteGroupClick()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // Aggregate progress bar when active or partially complete
                if (group.isActiveTransfer || (!group.isAllCompleted && group.aggregateProgressFraction != null)) {
                    val progressColor = when {
                        group.isActiveTransfer -> MaterialTheme.colorScheme.primary
                        group.failedCount > 0 -> MaterialTheme.colorScheme.error
                        else -> SdmTheme.colors.warning
                    }
                    val progressValue = group.aggregateProgressFraction
                    if (progressValue != null && (progressValue > 0f || !group.isActiveTransfer)) {
                        LinearProgressIndicator(
                            progress = { progressValue },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = progressColor,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = progressColor,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                    }
                }

                if (group.hasActiveSchedule && !isMultiSelectMode && !group.isAllCompleted) {
                    val groupStartMs = group.scheduledAt
                    if (groupStartMs != null) {
                        ScheduleStatusStrip(
                            scheduledAt = groupStartMs,
                            scheduleEndAt = group.scheduleEndAt,
                            scheduleConstraints = group.scheduleConstraints,
                            onEditClick = onScheduleGroupClick,
                            onStartNowClick = onStartScheduledGroupNowClick,
                            onCancelScheduleClick = onCancelGroupScheduleClick
                        )
                    }
                }
            }

            // Smoothly expandable child download cards
            AnimatedVisibility(
                visible = group.isExpanded,
                enter = expandVertically(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                ) + fadeIn(animationSpec = tween(durationMillis = 180)),
                exit = shrinkVertically(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                ) + fadeOut(animationSpec = tween(durationMillis = 140))
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.55f))
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        group.items.forEach { child ->
                            key(child.id) {
                                DownloadTaskCard(
                                    item = child,
                                    autoCategorizeFolders = autoCategorizeFolders,
                                    isMultiSelectMode = isMultiSelectMode,
                                    isSelected = child.id in selectedTaskIds,
                                    isTabActive = isTabActive,
                                    onCardClick = { onChildClick(child) },
                                    onCardLongClick = { onChildLongClick(child) },
                                    onPauseClick = { onChildPauseClick(child) },
                                    onResumeClick = { onChildResumeClick(child) },
                                    onRefreshUrlClick = { onChildRefreshUrlClick(child) },
                                    onSmartReAuthClick = { onChildSmartReAuthClick(child) },
                                    onOpenClick = { onChildOpenClick(child) },
                                    onDeleteClick = { onChildDeleteClick(child) },
                                    onScheduleClick = { onChildScheduleClick(child) },
                                    onCancelScheduleClick = { onChildCancelScheduleClick(child) },
                                    onStartScheduledNowClick = { onChildStartScheduledNowClick(child) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduleStatusStrip(
    scheduledAt: Long,
    scheduleEndAt: Long?,
    scheduleConstraints: Int,
    onEditClick: () -> Unit,
    onStartNowClick: () -> Unit,
    onCancelScheduleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val constraints = remember(scheduleConstraints) {
        ScheduleConstraintsSpec.fromBitmask(scheduleConstraints)
    }
    val startClock = remember(scheduledAt) { formatScheduleClockShort(context, scheduledAt) }
    val endClock = remember(scheduleEndAt) {
        scheduleEndAt?.let { formatScheduleClockShort(context, it) }
    }
    val labelText = if (endClock != null) {
        stringResource(R.string.card_scheduled_window, startClock, endClock)
    } else {
        stringResource(R.string.card_scheduled_at, startClock)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onEditClick)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = labelText,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (constraints.wifiOnly) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = stringResource(R.string.schedule_rule_wifi_only),
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (constraints.requiresCharging) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = stringResource(R.string.schedule_rule_charging_only),
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (constraints.requiresBatteryNotLow) {
                    Icon(
                        imageVector = Icons.Rounded.BatteryStd,
                        contentDescription = stringResource(R.string.schedule_rule_battery_not_low),
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Surface(
                onClick = onStartNowClick,
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ) {
                Text(
                    text = stringResource(R.string.action_start_now),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    maxLines = 1
                )
            }

            Surface(
                onClick = onCancelScheduleClick,
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.action_cancel_schedule),
                    modifier = Modifier
                        .padding(4.dp)
                        .size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun DeleteGroupConfirmDialog(
    group: DownloadListEntry.Group,
    onDismiss: () -> Unit,
    onConfirmDelete: (deleteFilesFromStorage: Boolean) -> Unit
) {
    var deleteFilesFromStorage by remember(group.groupId) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(
                text = pluralStringResource(
                    R.plurals.dialog_delete_group_title_plural,
                    group.totalCount,
                    group.totalCount
                ),
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(
                        if (deleteFilesFromStorage && group.hasDeletableStorageFiles) {
                            R.string.dialog_delete_group_body_with_files
                        } else {
                            R.string.dialog_delete_group_body
                        },
                        group.title
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (group.hasDeletableStorageFiles) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (deleteFilesFromStorage) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (deleteFilesFromStorage) {
                                MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .toggleable(
                                    value = deleteFilesFromStorage,
                                    role = Role.Checkbox,
                                    onValueChange = { deleteFilesFromStorage = it }
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Checkbox(
                                checked = deleteFilesFromStorage,
                                onCheckedChange = null,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = MaterialTheme.colorScheme.error,
                                    checkmarkColor = MaterialTheme.colorScheme.onError
                                )
                            )
                            Text(
                                text = stringResource(R.string.dialog_delete_selected_also_files),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val removeStorageFiles = deleteFilesFromStorage && group.hasDeletableStorageFiles
            if (removeStorageFiles) {
                SdmHoldToConfirmButton(
                    text = stringResource(R.string.hold_to_delete),
                    onConfirmed = { onConfirmDelete(true) }
                )
            } else {
                Button(
                    onClick = { onConfirmDelete(false) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun MultiSelectBottomActionBar(
    actions: BatchSelectionActions,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onRetryClick: () -> Unit,
    onShareClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
        tonalElevation = 3.dp,
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (actions.canPause) {
                BatchBarActionButton(
                    icon = Icons.Rounded.Pause,
                    label = stringResource(R.string.action_pause),
                    contentColor = MaterialTheme.colorScheme.primary,
                    onClick = onPauseClick,
                    modifier = Modifier.weight(1f)
                )
            }
            if (actions.canResume) {
                BatchBarActionButton(
                    icon = Icons.Rounded.PlayArrow,
                    label = stringResource(R.string.action_resume),
                    contentColor = MaterialTheme.colorScheme.primary,
                    onClick = onResumeClick,
                    modifier = Modifier.weight(1f)
                )
            }
            if (actions.canRetry) {
                BatchBarActionButton(
                    icon = Icons.Rounded.Refresh,
                    label = stringResource(R.string.action_retry),
                    contentColor = MaterialTheme.colorScheme.primary,
                    onClick = onRetryClick,
                    modifier = Modifier.weight(1f)
                )
            }
            if (actions.canShare) {
                BatchBarActionButton(
                    icon = Icons.Rounded.Share,
                    label = stringResource(R.string.action_share),
                    contentColor = MaterialTheme.colorScheme.primary,
                    onClick = onShareClick,
                    modifier = Modifier.weight(1f)
                )
            }
            if (actions.canDelete) {
                BatchBarActionButton(
                    icon = Icons.Rounded.DeleteOutline,
                    label = stringResource(R.string.action_delete),
                    contentColor = MaterialTheme.colorScheme.error,
                    onClick = onDeleteClick,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun BatchBarActionButton(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private suspend fun shareSelectedDownloads(
    context: Context,
    items: List<DownloadItemUiModel>,
    onShareLaunched: () -> Unit,
    onError: (String) -> Unit
) {
    val resolvedPairs = withContext(Dispatchers.IO) {
        val authority = "${context.packageName}.fileprovider"
        items.mapNotNull { item ->
            val rawUri = item.exportedUri?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val parsed = runCatching { rawUri.toUri() }.getOrNull() ?: return@mapNotNull null
            val shareUri: Uri = when {
                parsed.scheme.equals("file", ignoreCase = true) -> {
                    val target = parsed.path?.let(::File)
                        ?.takeIf { it.exists() && it.isFile && it.canRead() }
                        ?: return@mapNotNull null
                    runCatching { FileProvider.getUriForFile(context, authority, target) }
                        .getOrNull() ?: return@mapNotNull null
                }
                parsed.scheme.equals("content", ignoreCase = true) -> {
                    if (!FileExporter.isExportedFileReadable(context, rawUri)) {
                        return@mapNotNull null
                    }
                    parsed
                }
                else -> return@mapNotNull null
            }
            val mime = item.mimeType
                .takeIf { it.isNotBlank() && it != "application/octet-stream" }
                ?: runCatching { context.contentResolver.getType(shareUri) }.getOrNull()
            shareUri to mime
        }
    }

    if (resolvedPairs.isEmpty()) {
        onError(context.getString(R.string.msg_share_files_missing))
        return
    }

    val uris = resolvedPairs.map { it.first }
    val commonMime = DownloadMultiSelectPolicy.resolveCommonShareMimeType(
        resolvedPairs.map { it.second }
    )

    val shareIntent = if (uris.size == 1) {
        val singleUri = uris.first()
        Intent(Intent.ACTION_SEND).apply {
            type = commonMime
            putExtra(Intent.EXTRA_STREAM, singleUri)
            clipData = ClipData.newRawUri(null, singleUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        val multiClip = ClipData.newRawUri(null, uris.first()).apply {
            for (index in 1 until uris.size) {
                addItem(ClipData.Item(uris[index]))
            }
        }
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = commonMime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = multiClip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    val chooser = Intent.createChooser(
        shareIntent,
        context.getString(R.string.share_downloads_chooser_title)
    ).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    try {
        context.startActivity(chooser)
        onShareLaunched()
    } catch (_: ActivityNotFoundException) {
        onError(context.getString(R.string.msg_no_app_to_share))
    } catch (_: SecurityException) {
        onError(context.getString(R.string.msg_share_permission_denied))
    } catch (_: Exception) {
        onError(context.getString(R.string.msg_share_files_failed))
    }
}

@Preview(showBackground = true)
@Composable
private fun DownloadListScreenPreview() {
    SpeedDownloadManagerTheme {
        DownloadListScreen(
            uiState = DownloadListUiState(
                selectedTab = DownloadFilterTab.ALL,
                allCount = 2,
                activeCount = 1,
                downloadingCount = 1,
                queuedCount = 0,
                completedCount = 1,
                failedCount = 0,
                totalSpeedBytesPerSec = 4_250_000L,
                globalSpeedHistoryBps = listOf(1_200_000L, 2_800_000L, 3_600_000L, 4_250_000L, 3_950_000L, 4_400_000L),
                items = listOf(
                    DownloadItemUiModel(
                        id = 1L,
                        url = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8",
                        fileName = "big_buck_bunny_1080p.mp4",
                        mimeType = "video/mp4",
                        totalBytes = -1L,
                        downloadedBytes = 29_779_558L,
                        configuredThreads = 6,
                        activeThreads = 6,
                        supportsRange = true,
                        status = DownloadStatus.DOWNLOADING,
                        downloadType = DownloadType.HLS,
                        totalSegments = 120,
                        completedSegments = 45,
                        speedBytesPerSec = 4_250_000L,
                        etaSeconds = 13L,
                        errorMessage = null,
                        exportedUri = null,
                        chunkProgresses = listOf(1f, 1f, 0.8f, 0.5f, 0.2f, 0f),
                        speedHistoryBps = listOf(1_200_000L, 2_800_000L, 3_600_000L, 4_250_000L, 3_950_000L)
                    ),
                    DownloadItemUiModel(
                        id = 2L,
                        url = "https://example.com/sample-video.mp4",
                        fileName = "sample-video.mp4",
                        mimeType = "video/mp4",
                        totalBytes = 15_728_640L,
                        downloadedBytes = 15_728_640L,
                        configuredThreads = 4,
                        activeThreads = 0,
                        supportsRange = true,
                        status = DownloadStatus.COMPLETED,
                        downloadType = DownloadType.DIRECT,
                        totalSegments = 0,
                        completedSegments = 0,
                        speedBytesPerSec = 0L,
                        etaSeconds = null,
                        errorMessage = null,
                        exportedUri = "content://media/external/downloads/1",
                        updatedAt = System.currentTimeMillis() - 120_000L
                    )
                )
            ),
            onSelectTab = {},
            onOpenAddDialog = {},
            onDismissAddDialog = {},
            onConfirmAddDownload = { _, _, _, _, _, _, _, _, _, _, _ -> },
            onClipboardDownloadClick = {},
            onClipboardDismissClick = {},
            onPauseClick = {},
            onResumeClick = {},
            onOpenRefreshUrl = {},
            onDismissRefreshUrl = {},
            onConfirmRefreshUrl = { _, _, _ -> },
            onOpenCompletedClick = {},
            onDeleteClick = {},
            onSnackbarShown = {}
        )
    }
}

@Composable
private fun DownloadsExpandableSearchCapsule(
    query: String,
    onQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val borderColor by animateColorAsState(
        targetValue = if (query.isNotEmpty()) {
            primaryColor.copy(alpha = 0.55f)
        } else {
            primaryColor.copy(alpha = 0.28f)
        },
        animationSpec = SdmMotionDefaults.smoothSpring(),
        label = "downloads_search_capsule_border"
    )

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Surface(
        modifier = modifier.height(44.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = primaryColor
            )

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.downloads_search_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(primaryColor),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = { focusManager.clearFocus() }
                    )
                )
            }

            AnimatedVisibility(
                visible = query.isNotEmpty(),
                enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.8f, animationSpec = SdmMotionDefaults.crispSpring()),
                exit = fadeOut(tween(110)) + scaleOut(targetScale = 0.8f, animationSpec = tween(110))
            ) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cancel,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            IconButton(
                onClick = onCloseSearch,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cd_close_search),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

