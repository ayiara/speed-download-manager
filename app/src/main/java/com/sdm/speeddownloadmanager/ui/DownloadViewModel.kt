package com.sdm.speeddownloadmanager.ui

import android.app.Application
import android.app.NotificationManager
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.browser.DetectedMediaItem
import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.DownloadRuntimeMetrics
import com.sdm.speeddownloadmanager.engine.DownloadScheduleConfig
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.ThreadBlockProgress
import com.sdm.speeddownloadmanager.engine.dash.DashManifestParser
import com.sdm.speeddownloadmanager.engine.dash.DashTrackSelection
import com.sdm.speeddownloadmanager.engine.extractor.ExtractorUrlRouter
import com.sdm.speeddownloadmanager.engine.extractor.MediaQualityPreset
import com.sdm.speeddownloadmanager.engine.extractor.PairedStreamTaskDescriptor
import com.sdm.speeddownloadmanager.engine.extractor.TikTokMediaCandidate
import com.sdm.speeddownloadmanager.engine.extractor.UrlRoute
import com.sdm.speeddownloadmanager.engine.hls.HlsEncryptionMethod
import com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.engine.zip.RemoteZipArchive
import com.sdm.speeddownloadmanager.engine.zip.RemoteZipEntry
import com.sdm.speeddownloadmanager.engine.zip.ZipPeekError
import com.sdm.speeddownloadmanager.engine.zip.ZipPeekException
import com.sdm.speeddownloadmanager.service.DownloadForegroundService
import com.sdm.speeddownloadmanager.service.ScheduledDownloadWorker
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.BatchUrlParser
import com.sdm.speeddownloadmanager.util.BatchUrlRouteKind
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.FileCategory
import com.sdm.speeddownloadmanager.util.FileCategoryMapper
import com.sdm.speeddownloadmanager.util.ShareIntentParser
import com.sdm.speeddownloadmanager.util.SubtitleConverter
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

enum class MainNavigationTab(@param:StringRes val labelRes: Int) {
    DOWNLOADS(R.string.nav_downloads),
    BROWSER(R.string.nav_browser),
    SETTINGS(R.string.nav_settings)
}

enum class DownloadFilterTab(@param:StringRes val labelRes: Int) {
    ALL(R.string.filter_all),
    ACTIVE(R.string.filter_active),
    COMPLETED(R.string.filter_completed),
    FAILED(R.string.filter_failed)
}

enum class DownloadCategoryFilter(@param:StringRes val labelRes: Int) {
    ALL(R.string.category_all),
    VIDEO(R.string.category_video),
    AUDIO(R.string.category_audio),
    ARCHIVE(R.string.category_archive),
    APP(R.string.category_app),
    DOCUMENT(R.string.category_document),
    IMAGES(R.string.category_images),
    OTHER(R.string.category_other);

    companion object {
        fun fromFileCategory(category: FileCategory): DownloadCategoryFilter = when (category) {
            FileCategory.VIDEO -> VIDEO
            FileCategory.AUDIO -> AUDIO
            FileCategory.DOCUMENTS -> DOCUMENT
            FileCategory.ARCHIVES -> ARCHIVE
            FileCategory.APKS -> APP
            FileCategory.IMAGES -> IMAGES
            FileCategory.OTHERS -> OTHER
        }

        fun classify(
            fileName: String,
            mimeType: String?,
            downloadType: DownloadType,
            storedCategory: String? = null
        ): DownloadCategoryFilter {
            FileCategory.fromFolderName(storedCategory)?.let { return fromFileCategory(it) }
            if (downloadType == DownloadType.HLS) return VIDEO
            if (downloadType == DownloadType.DASH || downloadType == DownloadType.PAIRED_STREAM) {
                return if (
                    fileName.endsWith(".m4a", ignoreCase = true) ||
                    fileName.endsWith(".opus", ignoreCase = true) ||
                    fileName.endsWith(".mp3", ignoreCase = true)
                ) AUDIO else VIDEO
            }
            return fromFileCategory(FileCategoryMapper.resolveCategory(fileName, mimeType))
        }
    }
}

enum class DownloadSortOrder(@param:StringRes val labelRes: Int) {
    NEWEST(R.string.sort_newest),
    NAME_ASC(R.string.sort_name_asc),
    SIZE_DESC(R.string.sort_size_desc)
}

/**
 * Fallback percentage used while a task already reports `MERGING` but its mux progress has
 * not been published yet. Keeps the card's progress bar determinate instead of collapsing
 * it back to an empty/indeterminate state when the phase transitions.
 */
internal const val MERGING_PROGRESS_DEFAULT_PERCENT = 100

@Immutable
data class SmartReAuthTarget(
    val taskId: Long,
    val fileName: String,
    val sourcePageUrl: String,
    val startedAtMs: Long = System.currentTimeMillis()
)

@Immutable
data class RefreshUrlWarning(
    val candidateUrl: String,
    val autoResume: Boolean,
    val reason: com.sdm.speeddownloadmanager.engine.RefreshIncompatibleReason,
    val previousTotalBytes: Long,
    val probedContentLength: Long
)

@Immutable
data class RefreshUrlDialogState(
    val isProbing: Boolean = false,
    val warning: RefreshUrlWarning? = null,
    val errorMessage: String? = null
)

@Immutable
data class DownloadItemUiModel(
    val id: Long,
    val url: String,
    val fileName: String,
    val mimeType: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val configuredThreads: Int,
    val activeThreads: Int,
    val supportsRange: Boolean,
    val status: DownloadStatus,
    val downloadType: DownloadType,
    val totalSegments: Int,
    val completedSegments: Int,
    val speedBytesPerSec: Long,
    val peakSpeedBytesPerSec: Long = 0L,
    val etaSeconds: Long?,
    val errorMessage: String?,
    val exportedUri: String?,
    val exportedRelativePath: String? = null,
    val targetSubdir: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val sourcePageUrl: String? = null,
    val referer: String? = null,
    val trimStartSec: Double? = null,
    val trimEndSec: Double? = null,
    val remoteZipEntryName: String? = null,
    val chunkProgresses: List<Float> = emptyList(),
    val threadBlocks: List<ThreadBlockProgress> = emptyList(),
    val speedHistoryBps: List<Long> = emptyList(),
    val mergeProgressPercent: Int? = null,
    val statusMessage: String? = null,
    val groupId: String? = null,
    val groupTitle: String? = null,
    val queueOrder: Int = 0,
    val priority: Int = com.sdm.speeddownloadmanager.engine.DownloadPriority.NORMAL,
    val speedLimitKbps: Int = 0,
    val scheduledAt: Long? = null,
    val scheduleEndAt: Long? = null,
    val scheduleConstraints: Int = 0,
    val expectedChecksum: String? = null,
    val checksumStatus: String? = null,
    val category: DownloadCategoryFilter = DownloadCategoryFilter.classify(
        fileName = fileName,
        mimeType = mimeType,
        downloadType = downloadType
    )
) {
    val hasActiveSchedule: Boolean
        get() = status != DownloadStatus.COMPLETED && scheduledAt != null && scheduledAt > 0L

    val percent: Int
        get() = when {
            status == DownloadStatus.COMPLETED -> 100
            status == DownloadStatus.MERGING ->
                (mergeProgressPercent ?: MERGING_PROGRESS_DEFAULT_PERCENT).coerceIn(0, 100)
            downloadType == DownloadType.HLS || downloadType == DownloadType.DASH -> {
                if (totalSegments > 0) {
                    ((completedSegments * 100L) / totalSegments.toLong()).toInt().coerceIn(0, 100)
                } else {
                    0
                }
            }
            totalBytes > 0L -> FormatUtils.calculatePercent(downloadedBytes, totalBytes)
            else -> 0
        }

    val progressFraction: Float?
        get() = when {
            status == DownloadStatus.COMPLETED -> 1f
            status == DownloadStatus.MERGING -> {
                // A paired-stream task flips to MERGING the moment the last byte of video/audio lands.
                // Keep the determinate bar visible instead of collapsing to null while mux progress
                // is still unknown, so the card never drops its progress bar mid-task.
                (mergeProgressPercent ?: MERGING_PROGRESS_DEFAULT_PERCENT)
                    .let { (it / 100f).coerceIn(0f, 1f) }
            }
            downloadType == DownloadType.PAIRED_STREAM -> {
                // Paired-stream downloads know their total only once the server probe returns
                // Content-Length/Content-Range. Until then fall back to indeterminate (null);
                // after that the fraction must stay stable and never reset to null.
                if (totalBytes > 0L) {
                    (downloadedBytes.toDouble() / totalBytes.toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                } else {
                    null
                }
            }
            downloadType == DownloadType.HLS || downloadType == DownloadType.DASH -> {
                if (totalSegments > 0) {
                    (completedSegments.toFloat() / totalSegments.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
            }
            totalBytes > 0L -> (downloadedBytes.toDouble() / totalBytes.toDouble())
                .toFloat()
                .coerceIn(0f, 1f)
            else -> null
        }

    val isTrimmedHls: Boolean
        get() = downloadType == DownloadType.HLS &&
            trimStartSec != null &&
            trimEndSec != null &&
            trimEndSec > trimStartSec
}

@Immutable
sealed interface ScheduleDialogTarget {
    data object GlobalQueue : ScheduleDialogTarget

    data class SingleTask(
        val taskId: Long,
        val scheduledAt: Long? = null,
        val scheduleEndAt: Long? = null,
        val scheduleConstraints: Int = 0
    ) : ScheduleDialogTarget

    data class Group(
        val groupId: String,
        val groupTitle: String,
        val scheduledAt: Long? = null,
        val scheduleEndAt: Long? = null,
        val scheduleConstraints: Int = 0
    ) : ScheduleDialogTarget
}

@Immutable
data class DownloadListUiState(
    val activeMainTab: MainNavigationTab = MainNavigationTab.DOWNLOADS,
    val selectedTab: DownloadFilterTab = DownloadFilterTab.ALL,
    val selectedCategory: DownloadCategoryFilter = DownloadCategoryFilter.ALL,
    val availableCategories: List<DownloadCategoryFilter> = emptyList(),
    val tabItemCount: Int = 0,
    val selectedTaskIds: Set<Long> = emptySet(),
    val batchActions: BatchSelectionActions = BatchSelectionActions(),
    val selectedShareableItems: List<DownloadItemUiModel> = emptyList(),
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val sortOrder: DownloadSortOrder = DownloadSortOrder.NEWEST,
    val items: List<DownloadItemUiModel> = emptyList(),
    val displayEntries: List<DownloadListEntry> = emptyList(),
    val allCount: Int = 0,
    val activeCount: Int = 0,
    val downloadingCount: Int = 0,
    val queuedCount: Int = 0,
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val hasStartableTasks: Boolean = false,
    val totalSpeedBytesPerSec: Long = 0L,
    val globalSpeedHistoryBps: List<Long> = emptyList(),
    val speedLimitKBps: Int = 0,
    val autoCategorizeFolders: Boolean = true,
    val autoOrganizeByFileType: Boolean = false,
    val defaultThreadCount: Int = AppSettings.DEFAULT_THREAD_COUNT,
    val wifiOnly: Boolean = false,
    val scheduledStartTimeMs: Long? = null,
    val isAddDialogVisible: Boolean = false,
    val prefilledAddRequest: PrefilledDownloadRequest? = null,
    val isBatchDialogVisible: Boolean = false,
    val isScheduleDialogVisible: Boolean = false,
    val scheduleDialogTarget: ScheduleDialogTarget = ScheduleDialogTarget.GlobalQueue,
    val hlsDialogState: HlsDialogState? = null,
    val dashDialogState: DashDialogState? = null,
    val zipPeekState: ZipPeekState? = null,
    val reAuthTarget: SmartReAuthTarget? = null,
    val clipboardBannerUrl: String? = null,
    val refreshUrlTarget: DownloadItemUiModel? = null,
    val refreshUrlDialogState: RefreshUrlDialogState = RefreshUrlDialogState(),
    val duplicateConflict: DuplicateConflictState? = null,
    val snackbarEvent: SnackbarEvent? = null
) {
    val isMultiSelectMode: Boolean
        get() = selectedTaskIds.isNotEmpty()

    val hasLiveDownloads: Boolean
        get() = downloadingCount > 0 || queuedCount > 0
}

@Immutable
data class DuplicateConflictState(
    val existingTaskId: Long,
    val existingFileName: String,
    val existingStatus: DownloadStatus,
    val existingExportedUri: String?,
    val reason: com.sdm.speeddownloadmanager.util.DuplicateMatchReason,
    val url: String,
    val customFileName: String?,
    val threadCount: Int,
    val cookie: String?,
    val referer: String?,
    val userAgent: String?,
    val sourcePageUrl: String?,
    val category: String?,
    val targetSubdir: String?,
    val customHeadersJson: String,
    val expectedChecksum: String? = null
)

data class SnackbarEvent(
    val id: Long,
    val message: String
)

data class SharedUrlEvent(
    val id: Long,
    val url: String
)

private data class LocalUiFlags(
    val selectedTab: DownloadFilterTab = DownloadFilterTab.ALL,
    val selectedCategory: DownloadCategoryFilter = DownloadCategoryFilter.ALL,
    val selectedTaskIds: Set<Long> = emptySet(),
    val expandedGroupIds: Set<String> = emptySet(),
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val sortOrder: DownloadSortOrder = DownloadSortOrder.NEWEST,
    val isAddDialogVisible: Boolean = false,
    val prefilledAddRequest: PrefilledDownloadRequest? = null,
    val isBatchDialogVisible: Boolean = false,
    val isScheduleDialogVisible: Boolean = false,
    val scheduleDialogTarget: ScheduleDialogTarget = ScheduleDialogTarget.GlobalQueue,
    val hlsDialogState: HlsDialogState? = null,
    val dashDialogState: DashDialogState? = null,
    val zipPeekState: ZipPeekState? = null,
    val reAuthTarget: SmartReAuthTarget? = null,
    val clipboardBannerUrl: String? = null,
    val refreshUrlTargetId: Long? = null,
    val refreshUrlDialogState: RefreshUrlDialogState = RefreshUrlDialogState(),
    val duplicateConflict: DuplicateConflictState? = null,
    val snackbarEvent: SnackbarEvent? = null
)

class DownloadViewModel(application: Application) : AndroidViewModel(application) {

    private val app: SpeedDownloadApp = application as SpeedDownloadApp
    private val repository = app.repository
    private val settingsRepository = app.settingsRepository
    private val hlsPlaylistParser = app.hlsPlaylistParser
    private val dashManifestParser = app.dashManifestParser
    private val remoteZipInspector = app.remoteZipInspector

    private val _activeMainTab = MutableStateFlow(MainNavigationTab.DOWNLOADS)
    val activeMainTabFlow: StateFlow<MainNavigationTab> = _activeMainTab.asStateFlow()

    private val _pendingSharedUrlEvent = MutableStateFlow<SharedUrlEvent?>(null)
    val pendingSharedUrlEvent: StateFlow<SharedUrlEvent?> = _pendingSharedUrlEvent.asStateFlow()

    private val localFlags = MutableStateFlow(LocalUiFlags())
    private val nextSnackbarId = AtomicLong(0L)
    private val nextSharedUrlEventId = AtomicLong(0L)
    private val globalSpeedHistoryFlow = MutableStateFlow<List<Long>>(emptyList())
    private val dismissedClipboardUrls = mutableSetOf<String>()
    private val sessionAddedUrls = mutableSetOf<String>()
    private var hlsInspectJob: Job? = null
    private var dashInspectJob: Job? = null
    private var zipPeekJob: Job? = null
    private var lastGlobalSpeedSampleMs = 0L
    private var lastNonZeroSpeedLimitKBps: Int = DEFAULT_QUICK_SPEED_LIMIT_KBPS

    init {
        viewModelScope.launch {
            app.fileExporter.safFallbackWarnings.collect { warning ->
                showMessage(warning)
            }
        }

        viewModelScope.launch {
            settingsRepository.settingsFlow.collect { settings ->
                if (settings.speedLimitKBps > 0) {
                    lastNonZeroSpeedLimitKBps = settings.speedLimitKBps
                }
            }
        }

        viewModelScope.launch {
            repository.runtimeMetrics.collect { metricsMap ->
                if (metricsMap.isEmpty()) {
                    lastGlobalSpeedSampleMs = 0L
                    if (globalSpeedHistoryFlow.value.isNotEmpty()) {
                        globalSpeedHistoryFlow.value = emptyList()
                    }
                    return@collect
                }
                val now = SystemClock.elapsedRealtime()
                val shouldRecord = lastGlobalSpeedSampleMs == 0L ||
                    (now - lastGlobalSpeedSampleMs) >= GLOBAL_SPARKLINE_SAMPLE_INTERVAL_MS
                if (shouldRecord) {
                    lastGlobalSpeedSampleMs = now
                    val aggregateSpeed = metricsMap.values.sumOf { it.speedBytesPerSec.coerceAtLeast(0L) }
                    globalSpeedHistoryFlow.update { prev ->
                        val prevSize = prev.size
                        val targetSize = (prevSize + 1).coerceAtMost(DownloadRepository.MAX_SPEED_HISTORY_SAMPLES)
                        val startOffset = (prevSize + 1 - targetSize).coerceAtLeast(0)
                        ArrayList<Long>(targetSize).apply {
                            for (i in startOffset until prevSize) {
                                add(prev[i])
                            }
                            add(aggregateSpeed)
                        }
                    }
                }
            }
        }
    }

    private val runtimeTelemetryFlow = combine(
        repository.runtimeMetrics,
        globalSpeedHistoryFlow
    ) { metricsMap, globalHistory ->
        metricsMap to globalHistory
    }

    private val settingsAndScheduleFlow = combine(
        settingsRepository.settingsFlow,
        settingsRepository.scheduledStartTimeMs
    ) { settings, scheduledTimeMs ->
        settings to scheduledTimeMs
    }

    val uiState: StateFlow<DownloadListUiState> = combine(
        repository.observeAllTasks(),
        runtimeTelemetryFlow,
        localFlags,
        settingsAndScheduleFlow,
        _activeMainTab
    ) { tasks, telemetryPair, flags, settingsPair, activeMainTab ->
        val (metricsMap, globalSpeedHistory) = telemetryPair
        val (settings, scheduledTimeMs) = settingsPair
        val allModels = tasks.map { task ->
            task.toUiModel(metricsMap[task.id])
        }
        val activeModels = allModels.filter {
            it.status != DownloadStatus.COMPLETED && it.status != DownloadStatus.FAILED
        }
        val completedModels = allModels.filter { it.status == DownloadStatus.COMPLETED }
        val failedModels = allModels.filter { it.status == DownloadStatus.FAILED }

        val downloadingCount = allModels.count {
            it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.MERGING
        }
        val queuedCount = allModels.count { it.status == DownloadStatus.QUEUED }
        val hasStartableTasks = allModels.any {
            it.status == DownloadStatus.PAUSED ||
                it.status == DownloadStatus.QUEUED ||
                it.status == DownloadStatus.FAILED
        }

        val tabFiltered = when (flags.selectedTab) {
            DownloadFilterTab.ALL -> allModels
            DownloadFilterTab.ACTIVE -> activeModels
            DownloadFilterTab.COMPLETED -> completedModels
            DownloadFilterTab.FAILED -> failedModels
        }

        val populatedCategoriesSet = tabFiltered.mapTo(HashSet()) { it.category }
        val availableCategories = DownloadCategoryFilter.entries
            .filter { it != DownloadCategoryFilter.ALL && it in populatedCategoriesSet }

        val effectiveCategory = if (
            flags.selectedCategory == DownloadCategoryFilter.ALL ||
            flags.selectedCategory in populatedCategoriesSet
        ) {
            flags.selectedCategory
        } else {
            DownloadCategoryFilter.ALL
        }

        val categoryFiltered = if (effectiveCategory == DownloadCategoryFilter.ALL) {
            tabFiltered
        } else {
            tabFiltered.filter { it.category == effectiveCategory }
        }

        val query = flags.searchQuery.trim()
        val searchFiltered = if (query.isEmpty()) {
            categoryFiltered
        } else {
            categoryFiltered.filter { item ->
                item.fileName.contains(query, ignoreCase = true) ||
                    item.url.contains(query, ignoreCase = true) ||
                    item.groupTitle?.contains(query, ignoreCase = true) == true
            }
        }

        val sortedItems = when (flags.sortOrder) {
            DownloadSortOrder.NEWEST -> searchFiltered.sortedByDescending { it.createdAt }
            DownloadSortOrder.NAME_ASC -> searchFiltered.sortedBy { it.fileName.lowercase() }
            DownloadSortOrder.SIZE_DESC -> searchFiltered.sortedByDescending {
                maxOf(it.totalBytes, it.downloadedBytes)
            }
        }

        val displayEntries = DownloadGroupingPolicy.buildEntries(
            sortedItems = sortedItems,
            expandedGroupIds = flags.expandedGroupIds
        )

        val totalSpeed = allModels
            .filter { it.status == DownloadStatus.DOWNLOADING }
            .sumOf { it.speedBytesPerSec }

        val validIds = allModels.mapTo(HashSet(allModels.size)) { it.id }
        val sanitizedSelection = DownloadMultiSelectPolicy.sanitizeSelection(
            selectedIds = flags.selectedTaskIds,
            validIds = validIds
        )
        val visibleIds = sortedItems.mapTo(HashSet(sortedItems.size)) { it.id }
        val batchActions = DownloadMultiSelectPolicy.computeBatchActions(
            allItems = allModels,
            visibleItemIds = visibleIds,
            selectedIds = sanitizedSelection
        )
        val selectedShareableItems = if (batchActions.canShare) {
            val shareIdSet = batchActions.shareableIds.toHashSet()
            allModels.filter { it.id in shareIdSet }
        } else {
            emptyList()
        }

        val refreshTarget = flags.refreshUrlTargetId?.let { targetId ->
            allModels.firstOrNull { it.id == targetId }
        }

        val effectiveClipboardUrl = if (settings.clipboardMonitorEnabled) {
            flags.clipboardBannerUrl
        } else {
            null
        }

        val effectiveScheduleMs = scheduledTimeMs?.takeIf { it > System.currentTimeMillis() }

        DownloadListUiState(
            activeMainTab = activeMainTab,
            selectedTab = flags.selectedTab,
            selectedCategory = effectiveCategory,
            availableCategories = availableCategories,
            tabItemCount = tabFiltered.size,
            selectedTaskIds = sanitizedSelection,
            batchActions = batchActions,
            selectedShareableItems = selectedShareableItems,
            searchQuery = flags.searchQuery,
            isSearchActive = flags.isSearchActive,
            sortOrder = flags.sortOrder,
            items = sortedItems,
            displayEntries = displayEntries,
            allCount = allModels.size,
            activeCount = activeModels.size,
            downloadingCount = downloadingCount,
            queuedCount = queuedCount,
            completedCount = completedModels.size,
            failedCount = failedModels.size,
            hasStartableTasks = hasStartableTasks,
            totalSpeedBytesPerSec = totalSpeed,
            globalSpeedHistoryBps = if (downloadingCount > 0) globalSpeedHistory else emptyList(),
            speedLimitKBps = settings.speedLimitKBps,
            autoCategorizeFolders = settings.autoCategorizeFolders,
            autoOrganizeByFileType = settings.autoOrganizeByFileType,
            defaultThreadCount = settings.defaultThreadCount,
            wifiOnly = settings.wifiOnly,
            scheduledStartTimeMs = effectiveScheduleMs,
            isAddDialogVisible = flags.isAddDialogVisible,
            prefilledAddRequest = flags.prefilledAddRequest,
            isBatchDialogVisible = flags.isBatchDialogVisible,
            isScheduleDialogVisible = flags.isScheduleDialogVisible,
            scheduleDialogTarget = flags.scheduleDialogTarget,
            hlsDialogState = flags.hlsDialogState,
            dashDialogState = flags.dashDialogState,
            zipPeekState = flags.zipPeekState,
            reAuthTarget = flags.reAuthTarget,
            clipboardBannerUrl = effectiveClipboardUrl,
            refreshUrlTarget = refreshTarget,
            refreshUrlDialogState = flags.refreshUrlDialogState,
            duplicateConflict = flags.duplicateConflict,
            snackbarEvent = flags.snackbarEvent
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = DownloadListUiState()
        )

    fun selectMainTab(tab: MainNavigationTab) {
        if (_activeMainTab.value != tab) {
            _activeMainTab.value = tab
        }
    }

    fun selectTab(tab: DownloadFilterTab) {
        localFlags.update {
            it.copy(
                selectedTab = tab,
                selectedCategory = DownloadCategoryFilter.ALL,
                selectedTaskIds = emptySet()
            )
        }
    }

    fun selectCategory(category: DownloadCategoryFilter) {
        localFlags.update { it.copy(selectedCategory = category) }
    }

    fun toggleGroupExpanded(groupId: String) {
        if (groupId.isBlank()) return
        localFlags.update { current ->
            val next = if (groupId in current.expandedGroupIds) {
                current.expandedGroupIds - groupId
            } else {
                current.expandedGroupIds + groupId
            }
            current.copy(expandedGroupIds = next)
        }
    }

    fun toggleTaskSelection(taskId: Long) {
        localFlags.update { current ->
            current.copy(
                selectedTaskIds = DownloadMultiSelectPolicy.toggleSelection(
                    selectedIds = current.selectedTaskIds,
                    taskId = taskId
                )
            )
        }
    }

    fun toggleGroupSelection(groupItemIds: Collection<Long>) {
        if (groupItemIds.isEmpty()) return
        localFlags.update { current ->
            current.copy(
                selectedTaskIds = DownloadMultiSelectPolicy.toggleGroupSelection(
                    selectedIds = current.selectedTaskIds,
                    groupItemIds = groupItemIds
                )
            )
        }
    }

    fun selectAllVisible() {
        val visibleIds = uiState.value.items.map { it.id }
        if (visibleIds.isEmpty()) return
        localFlags.update { current ->
            current.copy(
                selectedTaskIds = DownloadMultiSelectPolicy.toggleSelectAllVisible(
                    selectedIds = current.selectedTaskIds,
                    visibleIds = visibleIds
                )
            )
        }
    }

    fun clearSelection() {
        localFlags.update { it.copy(selectedTaskIds = emptySet()) }
    }

    fun pauseSelected() {
        val selectedIds = localFlags.value.selectedTaskIds
        if (selectedIds.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            pauseTaskIds(selectedIds)
        }
    }

    fun pauseGroup(groupId: String) {
        if (groupId.isBlank()) return
        viewModelScope.launch {
            val taskIds = repository.getTasksByGroupId(groupId).map { it.id }
            if (taskIds.isNotEmpty()) {
                pauseTaskIds(taskIds)
            }
        }
    }

    fun resumeSelected() {
        val selectedIds = localFlags.value.selectedTaskIds
        if (selectedIds.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            resumeTaskIds(selectedIds)
        }
    }

    fun resumeGroup(groupId: String) {
        if (groupId.isBlank()) return
        viewModelScope.launch {
            val taskIds = repository.getTasksByGroupId(groupId).map { it.id }
            if (taskIds.isNotEmpty()) {
                resumeTaskIds(taskIds)
            }
        }
    }

    fun retrySelected() {
        val selectedIds = localFlags.value.selectedTaskIds
        if (selectedIds.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            retryTaskIds(selectedIds)
        }
    }

    fun retryGroup(groupId: String) {
        if (groupId.isBlank()) return
        viewModelScope.launch {
            val taskIds = repository.getTasksByGroupId(groupId).map { it.id }
            if (taskIds.isNotEmpty()) {
                retryTaskIds(taskIds)
            }
        }
    }

    fun deleteSelected(deleteFilesFromStorage: Boolean = false) {
        val selectedIds = localFlags.value.selectedTaskIds
        if (selectedIds.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            deleteTaskIds(selectedIds, deleteFilesFromStorage)
        }
    }

    fun deleteGroup(groupId: String, deleteFilesFromStorage: Boolean = false) {
        if (groupId.isBlank()) return
        viewModelScope.launch {
            val taskIds = repository.getTasksByGroupId(groupId).map { it.id }
            if (taskIds.isEmpty()) return@launch
            localFlags.update { current ->
                current.copy(
                    selectedTaskIds = current.selectedTaskIds - taskIds.toSet(),
                    expandedGroupIds = current.expandedGroupIds - groupId
                )
            }
            deleteTaskIds(taskIds, deleteFilesFromStorage)
        }
    }

    private suspend fun pauseTaskIds(taskIds: Collection<Long>) {
        val pausedCount = DownloadMultiSelectPolicy.pauseSelectedTasks(
            selectedIds = taskIds,
            loadTask = { taskId ->
                repository.getTask(taskId)?.let {
                    BatchTaskSnapshot(it.id, it.status, it.exportedUri)
                }
            },
            onPauseTask = { taskId ->
                DownloadForegroundService.pause(app, taskId)
            }
        )
        showSnackbar(
            if (pausedCount > 0) {
                app.resources.getQuantityString(
                    R.plurals.msg_selected_paused_plural,
                    pausedCount,
                    pausedCount
                )
            } else {
                app.getString(R.string.msg_selected_none_pausable)
            }
        )
    }

    private suspend fun resumeTaskIds(taskIds: Collection<Long>) {
        val resumedCount = DownloadMultiSelectPolicy.resumeSelectedTasks(
            selectedIds = taskIds,
            loadTask = { taskId ->
                repository.getTask(taskId)?.let {
                    BatchTaskSnapshot(it.id, it.status, it.exportedUri)
                }
            },
            onResumeTask = { taskId ->
                ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.taskScopeKey(taskId))
                repository.clearTaskSchedule(taskId)
                DownloadForegroundService.startOrResume(app, taskId)
            }
        )
        showSnackbar(
            if (resumedCount > 0) {
                app.resources.getQuantityString(
                    R.plurals.msg_selected_resumed_plural,
                    resumedCount,
                    resumedCount
                )
            } else {
                app.getString(R.string.msg_selected_none_resumable)
            }
        )
    }

    private suspend fun retryTaskIds(taskIds: Collection<Long>) {
        val retriedCount = DownloadMultiSelectPolicy.retrySelectedTasks(
            selectedIds = taskIds,
            loadTask = { taskId ->
                repository.getTask(taskId)?.let {
                    BatchTaskSnapshot(it.id, it.status, it.exportedUri)
                }
            },
            onRetryTask = { taskId ->
                ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.taskScopeKey(taskId))
                repository.clearTaskSchedule(taskId)
                DownloadForegroundService.startOrResume(app, taskId)
            }
        )
        showSnackbar(
            if (retriedCount > 0) {
                app.resources.getQuantityString(
                    R.plurals.msg_selected_retried_plural,
                    retriedCount,
                    retriedCount
                )
            } else {
                app.getString(R.string.msg_selected_none_retryable)
            }
        )
    }

    private suspend fun deleteTaskIds(
        taskIds: Collection<Long>,
        deleteFilesFromStorage: Boolean
    ) {
        val notificationManager = app.getSystemService(NotificationManager::class.java)
        val groupIdsToCancel = HashSet<String>()
        for (id in taskIds) {
            ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.taskScopeKey(id))
            repository.getTask(id)?.groupId?.takeIf { it.isNotBlank() }?.let { groupIdsToCancel.add(it) }
        }
        val result = DownloadMultiSelectPolicy.deleteSelectedTasks(
            selectedIds = taskIds,
            deleteFilesFromStorage = deleteFilesFromStorage,
            loadTask = { taskId ->
                repository.getTask(taskId)?.let {
                    BatchTaskSnapshot(it.id, it.status, it.exportedUri)
                }
            },
            onDeleteActiveTask = { taskId ->
                DownloadForegroundService.delete(app, taskId)
            },
            onDeleteInactiveTask = { taskId ->
                notificationManager.cancel(DownloadForegroundService.statusNotificationId(taskId))
                runCatching {
                    val hlsDir = app.fileExporter.getHlsTaskDir(app, taskId, createIfMissing = false)
                    if (hlsDir.exists()) hlsDir.deleteRecursively()
                }
                runCatching {
                    val dashDir = app.fileExporter.getDashTaskDir(app, taskId, createIfMissing = false)
                    if (dashDir.exists()) dashDir.deleteRecursively()
                }
                repository.deleteTask(taskId)
            },
            onDeleteExportedFile = { uriString ->
                withContext(Dispatchers.IO) {
                    FileExporter.deleteExportedFile(app, uriString)
                }
            }
        )
        for (gid in groupIdsToCancel) {
            if (repository.getTasksByGroupId(gid).isEmpty()) {
                ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.groupScopeKey(gid))
            }
        }
        if (result.deletedTaskCount > 0) {
            val message = if (deleteFilesFromStorage && result.deletedStorageFileCount > 0) {
                app.resources.getQuantityString(
                    R.plurals.msg_selected_deleted_with_files_plural,
                    result.deletedTaskCount,
                    result.deletedTaskCount,
                    result.deletedStorageFileCount
                )
            } else {
                app.resources.getQuantityString(
                    R.plurals.msg_selected_deleted_plural,
                    result.deletedTaskCount,
                    result.deletedTaskCount
                )
            }
            showSnackbar(message)
        }
    }

    fun toggleQuickSpeedLimit() {
        viewModelScope.launch {
            val currentLimit = settingsRepository.currentSettings.speedLimitKBps
            if (currentLimit > 0) {
                lastNonZeroSpeedLimitKBps = currentLimit
                settingsRepository.setSpeedLimitKBps(0)
                showSnackbar(app.getString(R.string.msg_speed_limit_disabled))
            } else {
                val targetLimit = lastNonZeroSpeedLimitKBps
                    .coerceIn(1, AppSettings.MAX_SPEED_LIMIT_KBPS)
                settingsRepository.setSpeedLimitKBps(targetLimit)
                showSnackbar(
                    app.getString(
                        R.string.msg_speed_limit_enabled,
                        FormatUtils.formatSpeedLimitKBps(targetLimit)
                    )
                )
            }
        }
    }

    fun openSearch() {
        localFlags.update { it.copy(isSearchActive = true) }
    }

    fun updateSearchQuery(query: String) {
        localFlags.update { it.copy(searchQuery = query) }
    }

    fun closeSearch() {
        localFlags.update { it.copy(isSearchActive = false, searchQuery = "") }
    }

    fun setSortOrder(order: DownloadSortOrder) {
        localFlags.update { it.copy(sortOrder = order) }
    }

    fun requestDownload(prefilledRequest: PrefilledDownloadRequest) {
        val cleanUrl = prefilledRequest.url.trim()
        val defaultThreads = settingsRepository.currentSettings.defaultThreadCount
        when {
            prefilledRequest.detectedType == DetectedMediaType.HLS ||
                HlsPlaylistParser.isHlsUrl(cleanUrl) -> {
                inspectHlsPlaylist(
                    url = cleanUrl,
                    suggestedFileName = prefilledRequest.suggestedFileName,
                    initialThreadCount = defaultThreads,
                    cookie = prefilledRequest.cookie,
                    referer = prefilledRequest.referer,
                    userAgent = prefilledRequest.userAgent,
                    customHeadersJson = prefilledRequest.customHeadersJson,
                    sourcePageUrl = prefilledRequest.sourcePageUrl
                )
            }
            prefilledRequest.detectedType == DetectedMediaType.DASH ||
                DashManifestParser.isDashUrl(cleanUrl) -> {
                inspectDashManifest(
                    url = cleanUrl,
                    suggestedFileName = prefilledRequest.suggestedFileName,
                    initialThreadCount = defaultThreads,
                    cookie = prefilledRequest.cookie,
                    referer = prefilledRequest.referer,
                    userAgent = prefilledRequest.userAgent,
                    customHeadersJson = prefilledRequest.customHeadersJson,
                    sourcePageUrl = prefilledRequest.sourcePageUrl
                )
            }
            else -> {
                openAddDialog(prefilledRequest)
            }
        }
    }

    fun openAddDialog(prefilledRequest: PrefilledDownloadRequest? = null) {
        localFlags.update {
            it.copy(
                isAddDialogVisible = true,
                prefilledAddRequest = prefilledRequest
            )
        }
    }

    fun closeAddDialog() {
        localFlags.update {
            it.copy(
                isAddDialogVisible = false,
                prefilledAddRequest = null
            )
        }
    }

    fun openBatchDialog() {
        localFlags.update { it.copy(isBatchDialogVisible = true) }
    }

    fun closeBatchDialog() {
        localFlags.update { it.copy(isBatchDialogVisible = false) }
    }

    fun openScheduleDialog() {
        localFlags.update {
            it.copy(
                isScheduleDialogVisible = true,
                scheduleDialogTarget = ScheduleDialogTarget.GlobalQueue
            )
        }
    }

    fun openScheduleDialogForTask(taskId: Long) {
        viewModelScope.launch {
            val task = repository.getTask(taskId) ?: return@launch
            localFlags.update {
                it.copy(
                    isScheduleDialogVisible = true,
                    scheduleDialogTarget = ScheduleDialogTarget.SingleTask(
                        taskId = taskId,
                        scheduledAt = task.scheduledAt,
                        scheduleEndAt = task.scheduleEndAt,
                        scheduleConstraints = task.scheduleConstraints
                    )
                )
            }
        }
    }

    fun openScheduleDialogForGroup(groupId: String) {
        if (groupId.isBlank()) return
        viewModelScope.launch {
            val tasks = repository.getTasksByGroupId(groupId)
            if (tasks.isEmpty()) return@launch
            val scheduled = tasks
                .filter { it.status != DownloadStatus.COMPLETED && it.scheduledAt != null }
                .minByOrNull { it.scheduledAt ?: Long.MAX_VALUE }
            val title = tasks.firstNotNullOfOrNull { it.groupTitle?.trim()?.takeIf(String::isNotEmpty) }
                ?: app.getString(R.string.batch_group_name_default)
            localFlags.update {
                it.copy(
                    isScheduleDialogVisible = true,
                    scheduleDialogTarget = ScheduleDialogTarget.Group(
                        groupId = groupId,
                        groupTitle = title,
                        scheduledAt = scheduled?.scheduledAt,
                        scheduleEndAt = scheduled?.scheduleEndAt,
                        scheduleConstraints = scheduled?.scheduleConstraints ?: 0
                    )
                )
            }
        }
    }

    fun closeScheduleDialog() {
        localFlags.update {
            it.copy(
                isScheduleDialogVisible = false,
                scheduleDialogTarget = ScheduleDialogTarget.GlobalQueue
            )
        }
    }

    fun dismissHlsDialog() {
        hlsInspectJob?.cancel()
        hlsInspectJob = null
        localFlags.update { it.copy(hlsDialogState = null) }
    }

    // =========================================================================
    // Remote ZIP Peek & Selective Download
    // =========================================================================

    fun peekZipArchive(
        url: String,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        sourcePageUrl: String? = null
    ) {
        val cleanUrl = url.trim()
        if (!FormatUtils.isValidHttpUrl(cleanUrl)) {
            showSnackbar(app.getString(R.string.error_invalid_url))
            return
        }

        zipPeekJob?.cancel()
        localFlags.update {
            it.copy(
                isAddDialogVisible = false,
                prefilledAddRequest = null,
                zipPeekState = ZipPeekState.Loading(url = cleanUrl)
            )
        }

        zipPeekJob = viewModelScope.launch {
            try {
                val archive = remoteZipInspector.inspect(
                    url = cleanUrl,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    sourcePageUrl = sourcePageUrl
                )
                localFlags.update {
                    it.copy(zipPeekState = ZipPeekState.Ready(archive))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ZipPeekException) {
                localFlags.update {
                    it.copy(
                        zipPeekState = ZipPeekState.Error(
                            url = cleanUrl,
                            error = e.error,
                            httpCode = e.httpCode
                        )
                    )
                }
            } catch (_: IOException) {
                localFlags.update {
                    it.copy(
                        zipPeekState = ZipPeekState.Error(
                            url = cleanUrl,
                            error = ZipPeekError.NETWORK_ERROR
                        )
                    )
                }
            } catch (_: Throwable) {
                localFlags.update {
                    it.copy(
                        zipPeekState = ZipPeekState.Error(
                            url = cleanUrl,
                            error = ZipPeekError.UNKNOWN
                        )
                    )
                }
            }
        }
    }

    fun dismissZipPeek() {
        zipPeekJob?.cancel()
        zipPeekJob = null
        localFlags.update { it.copy(zipPeekState = null) }
    }

    fun confirmZipEntriesDownload(
        archive: RemoteZipArchive,
        selectedEntries: List<RemoteZipEntry>
    ) {
        if (selectedEntries.isEmpty()) return

        viewModelScope.launch {
            selectedEntries.forEach { entry ->
                repository.createTask(
                    url = archive.url,
                    customFileName = entry.fileName,
                    threadCount = 1,
                    cookie = archive.cookie,
                    referer = archive.referer,
                    userAgent = archive.userAgent,
                    downloadType = DownloadType.REMOTE_ZIP_ENTRY,
                    sourcePageUrl = archive.sourcePageUrl,
                    remoteZipEntryName = entry.entryName,
                    remoteZipLocalHeaderOffset = entry.localHeaderOffset,
                    remoteZipCompressedSize = entry.compressedSize,
                    remoteZipUncompressedSize = entry.uncompressedSize,
                    remoteZipMethod = entry.compressionMethod,
                    remoteZipCrc32 = entry.crc32
                )
            }

            localFlags.update {
                it.copy(
                    zipPeekState = null,
                    snackbarEvent = createSnackbarEvent(
                        app.getString(R.string.zip_peek_added_snackbar, selectedEntries.size)
                    )
                )
            }

            DownloadForegroundService.startAll(app)
        }
    }

    // =========================================================================
    // One-Tap Smart Re-Auth
    // =========================================================================

    fun startSmartReAuth(taskId: Long) {
        viewModelScope.launch {
            val task = repository.getTask(taskId) ?: return@launch
            val pageUrl = task.sourcePageUrl?.trim()?.takeIf { FormatUtils.isValidHttpUrl(it) }
                ?: return@launch

            _activeMainTab.value = MainNavigationTab.BROWSER
            localFlags.update {
                it.copy(
                    refreshUrlTargetId = null,
                    reAuthTarget = SmartReAuthTarget(
                        taskId = task.id,
                        fileName = task.fileName,
                        sourcePageUrl = pageUrl
                    )
                )
            }
        }
    }

    fun cancelSmartReAuth() {
        localFlags.update {
            it.copy(
                reAuthTarget = null,
                snackbarEvent = createSnackbarEvent(app.getString(R.string.reauth_cancelled_snackbar))
            )
        }
    }

    /**
     * Completes Smart Re-Auth with a candidate captured by Speed Browser's Media Grabber.
     *
     * The candidate is the *fresh signed URL* produced by the browser session that just loaded
     * the source page, together with the `Cookie`, `Referer` and `User-Agent` of that very
     * session. Both must be written to the task **before** the resume is dispatched, otherwise
     * the engine restarts the download against the expired URL and the stale headers, which is
     * exactly the HTTP 403 loop (`v16-webapp-prime.tiktok.com`) this flow exists to break.
     *
     * A candidate is rejected - and the re-auth banner stays up - when it is not a playable
     * media stream, so a snagged thumbnail can never replace a real link.
     */
    fun completeSmartReAuth(
        newUrl: String,
        cookie: String?,
        referer: String?,
        userAgent: String?
    ) {
        val target = localFlags.value.reAuthTarget ?: return
        val cleanUrl = newUrl.trim()
        if (!FormatUtils.isValidHttpUrl(cleanUrl)) {
            showSnackbar(app.getString(R.string.error_invalid_url))
            return
        }
        if (!TikTokMediaCandidate.isUsableVideoStream(cleanUrl)) {
            AppLog.d(
                TAG,
                "Smart Re-Auth ignored non-stream candidate for task #${target.taskId}: ${cleanUrl.take(80)}"
            )
            showSnackbar(app.getString(R.string.reauth_candidate_rejected_snackbar))
            return
        }

        viewModelScope.launch {
            repository.refreshTaskUrlAndSession(
                taskId = target.taskId,
                newUrl = cleanUrl,
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeadersJson = ""
            )
            _activeMainTab.value = MainNavigationTab.DOWNLOADS
            localFlags.update {
                it.copy(
                    reAuthTarget = null,
                    snackbarEvent = createSnackbarEvent(
                        app.getString(R.string.reauth_success_snackbar, target.fileName)
                    )
                )
            }
            DownloadForegroundService.startOrResume(app, target.taskId)
        }
    }

    // =========================================================================
    // External Intents & Clipboard Detection
    // =========================================================================

    fun handleExternalUrl(url: String) {
        val cleanUrl = ShareIntentParser.extractFirstUrl(url) ?: return
        _pendingSharedUrlEvent.value = SharedUrlEvent(
            id = nextSharedUrlEventId.incrementAndGet(),
            url = cleanUrl
        )
    }

    fun consumeSharedUrlEvent(eventId: Long) {
        val current = _pendingSharedUrlEvent.value ?: return
        if (current.id != eventId) return
        _pendingSharedUrlEvent.value = null

        val cleanUrl = current.url
        dismissedClipboardUrls.add(cleanUrl)
        _activeMainTab.value = MainNavigationTab.DOWNLOADS
        localFlags.update { flags ->
            flags.copy(
                isAddDialogVisible = true,
                prefilledAddRequest = PrefilledDownloadRequest(
                    url = cleanUrl,
                    sourceLabel = app.getString(R.string.source_external_app)
                ),
                clipboardBannerUrl = if (flags.clipboardBannerUrl == cleanUrl) {
                    null
                } else {
                    flags.clipboardBannerUrl
                }
            )
        }
    }

    fun consumeSharedUrlEventForExtractor(eventId: Long): String? {
        val current = _pendingSharedUrlEvent.value ?: return null
        if (current.id != eventId) return null
        _pendingSharedUrlEvent.value = null

        val cleanUrl = current.url
        dismissedClipboardUrls.add(cleanUrl)
        _activeMainTab.value = MainNavigationTab.DOWNLOADS
        localFlags.update { flags ->
            flags.copy(
                isAddDialogVisible = false,
                prefilledAddRequest = null,
                clipboardBannerUrl = if (flags.clipboardBannerUrl == cleanUrl) {
                    null
                } else {
                    flags.clipboardBannerUrl
                }
            )
        }
        return cleanUrl
    }

    fun onClipboardUrlDetected(url: String?) {
        if (!settingsRepository.currentSettings.clipboardMonitorEnabled) {
            return
        }
        val cleanUrl = com.sdm.speeddownloadmanager.util.ClipboardLinkHelper.extractSupportedUrl(url) ?: return
        if (cleanUrl in dismissedClipboardUrls || cleanUrl in sessionAddedUrls) {
            return
        }

        localFlags.update { current ->
            if (current.isAddDialogVisible && current.prefilledAddRequest?.url == cleanUrl) {
                current
            } else {
                current.copy(clipboardBannerUrl = cleanUrl)
            }
        }
    }

    fun dismissClipboardBanner() {
        localFlags.update { current ->
            current.clipboardBannerUrl?.let { dismissedClipboardUrls.add(it) }
            current.copy(clipboardBannerUrl = null)
        }
    }

    fun downloadFromClipboardBanner(onOpenExtractor: ((String) -> Unit)? = null) {
        val bannerUrl = localFlags.value.clipboardBannerUrl ?: return
        dismissedClipboardUrls.add(bannerUrl)
        val isHls = HlsPlaylistParser.isHlsUrl(bannerUrl)
        val isDash = DashManifestParser.isDashUrl(bannerUrl)
        if (isHls) {
            localFlags.update { it.copy(clipboardBannerUrl = null) }
            inspectHlsPlaylist(
                url = bannerUrl,
                initialThreadCount = settingsRepository.currentSettings.defaultThreadCount
            )
        } else if (
            onOpenExtractor != null &&
            !isDash &&
            ExtractorUrlRouter.classifyUrl(bannerUrl) == UrlRoute.EXTRACTOR_PLATFORM
        ) {
            localFlags.update {
                it.copy(
                    clipboardBannerUrl = null,
                    isAddDialogVisible = false,
                    prefilledAddRequest = null
                )
            }
            onOpenExtractor(bannerUrl)
        } else {
            localFlags.update { current ->
                current.copy(
                    clipboardBannerUrl = null,
                    isAddDialogVisible = true,
                    prefilledAddRequest = PrefilledDownloadRequest(
                        url = bannerUrl,
                        sourceLabel = app.getString(R.string.source_clipboard)
                    )
                )
            }
        }
    }

    fun openRefreshUrlDialog(taskId: Long) {
        localFlags.update {
            it.copy(
                refreshUrlTargetId = taskId,
                refreshUrlDialogState = RefreshUrlDialogState()
            )
        }
    }

    fun closeRefreshUrlDialog() {
        localFlags.update {
            it.copy(
                refreshUrlTargetId = null,
                refreshUrlDialogState = RefreshUrlDialogState()
            )
        }
    }

    fun clearRefreshUrlFeedback() {
        localFlags.update {
            it.copy(refreshUrlDialogState = RefreshUrlDialogState())
        }
    }

    fun consumeSnackbar(eventId: Long) {
        localFlags.update { current ->
            if (current.snackbarEvent?.id == eventId) {
                current.copy(snackbarEvent = null)
            } else {
                current
            }
        }
    }

    // =========================================================================
    // Add, Batch, Queue, Schedule & HLS Inspection
    // =========================================================================

    fun addDownload(
        url: String,
        customFileName: String?,
        threadCount: Int,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        sourcePageUrl: String? = null,
        category: String? = null,
        targetSubdir: String? = null,
        customHeadersJson: String = "",
        expectedChecksum: String? = null,
        skipDuplicateCheck: Boolean = false
    ) {
        val cleanUrl = url.trim()
        val normalizedHeadersJson = CustomHeadersParser.normalizeJson(customHeadersJson)
        if (!FormatUtils.isValidHttpUrl(cleanUrl)) {
            showSnackbar(app.getString(R.string.error_invalid_url))
            return
        }

        if (HlsPlaylistParser.isHlsUrl(cleanUrl)) {
            localFlags.update { current ->
                current.copy(
                    isAddDialogVisible = false,
                    prefilledAddRequest = null,
                    clipboardBannerUrl = if (current.clipboardBannerUrl == cleanUrl) {
                        null
                    } else {
                        current.clipboardBannerUrl
                    }
                )
            }
            inspectHlsPlaylist(
                url = cleanUrl,
                suggestedFileName = customFileName,
                initialThreadCount = threadCount,
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeadersJson = normalizedHeadersJson,
                sourcePageUrl = sourcePageUrl
            )
            return
        }

        if (DashManifestParser.isDashUrl(cleanUrl)) {
            localFlags.update { current ->
                current.copy(
                    isAddDialogVisible = false,
                    prefilledAddRequest = null,
                    clipboardBannerUrl = if (current.clipboardBannerUrl == cleanUrl) {
                        null
                    } else {
                        current.clipboardBannerUrl
                    }
                )
            }
            inspectDashManifest(
                url = cleanUrl,
                suggestedFileName = customFileName,
                initialThreadCount = threadCount,
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeadersJson = normalizedHeadersJson,
                sourcePageUrl = sourcePageUrl
            )
            return
        }

        viewModelScope.launch {
            if (!skipDuplicateCheck) {
                val candidateName = customFileName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: DownloadRepository.inferFileNameFromUrl(cleanUrl)
                val candidates = repository.findPotentialDuplicates(cleanUrl, candidateName)
                val match = com.sdm.speeddownloadmanager.util.DuplicateDownloadDetector.findBestDuplicate(
                    candidateUrl = cleanUrl,
                    candidateFileName = candidateName,
                    existingTasks = candidates
                )
                if (match != null) {
                    localFlags.update { current ->
                        current.copy(
                            isAddDialogVisible = false,
                            prefilledAddRequest = null,
                            duplicateConflict = DuplicateConflictState(
                                existingTaskId = match.existingTask.id,
                                existingFileName = match.existingTask.fileName,
                                existingStatus = match.existingTask.status,
                                existingExportedUri = match.existingTask.exportedUri,
                                reason = match.reason,
                                url = cleanUrl,
                                customFileName = customFileName,
                                threadCount = threadCount,
                                cookie = cookie,
                                referer = referer,
                                userAgent = userAgent,
                                sourcePageUrl = sourcePageUrl,
                                category = category,
                                targetSubdir = targetSubdir,
                                customHeadersJson = normalizedHeadersJson,
                                expectedChecksum = expectedChecksum
                            )
                        )
                    }
                    return@launch
                }
            }

            sessionAddedUrls.add(cleanUrl)
            dismissedClipboardUrls.add(cleanUrl)

            val taskId = repository.createTask(
                url = cleanUrl,
                customFileName = customFileName,
                threadCount = threadCount,
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeadersJson = normalizedHeadersJson,
                downloadType = DownloadType.DIRECT,
                sourcePageUrl = sourcePageUrl,
                category = category,
                targetSubdir = targetSubdir,
                expectedChecksum = expectedChecksum
            )
            localFlags.update { current ->
                current.copy(
                    isAddDialogVisible = false,
                    prefilledAddRequest = null,
                    duplicateConflict = null,
                    clipboardBannerUrl = if (current.clipboardBannerUrl == cleanUrl) {
                        null
                    } else {
                        current.clipboardBannerUrl
                    },
                    snackbarEvent = if (_activeMainTab.value == MainNavigationTab.BROWSER) {
                        createSnackbarEvent(app.getString(R.string.msg_added_to_queue))
                    } else {
                        current.snackbarEvent
                    }
                )
            }
            DownloadForegroundService.startOrResume(app, taskId)
        }
    }

    fun dismissDuplicateConflict() {
        localFlags.update { it.copy(duplicateConflict = null) }
    }

    fun resolveDuplicateAsCopy() {
        val conflict = localFlags.value.duplicateConflict ?: return
        localFlags.update { it.copy(duplicateConflict = null) }
        viewModelScope.launch {
            val allNames = repository.getAllTasks().map { it.fileName }
            val baseName = conflict.customFileName?.trim()?.takeIf { it.isNotEmpty() }
                ?: conflict.existingFileName
            val copyName = com.sdm.speeddownloadmanager.util.DuplicateDownloadDetector
                .buildCopyFileName(baseName, allNames)
            addDownload(
                url = conflict.url,
                customFileName = copyName,
                threadCount = conflict.threadCount,
                cookie = conflict.cookie,
                referer = conflict.referer,
                userAgent = conflict.userAgent,
                sourcePageUrl = conflict.sourcePageUrl,
                category = conflict.category,
                targetSubdir = conflict.targetSubdir,
                customHeadersJson = conflict.customHeadersJson,
                expectedChecksum = conflict.expectedChecksum,
                skipDuplicateCheck = true
            )
        }
    }

    fun resolveDuplicateReplace() {
        val conflict = localFlags.value.duplicateConflict ?: return
        localFlags.update { it.copy(duplicateConflict = null) }
        viewModelScope.launch {
            repository.deleteTask(conflict.existingTaskId)
            addDownload(
                url = conflict.url,
                customFileName = conflict.customFileName,
                threadCount = conflict.threadCount,
                cookie = conflict.cookie,
                referer = conflict.referer,
                userAgent = conflict.userAgent,
                sourcePageUrl = conflict.sourcePageUrl,
                category = conflict.category,
                targetSubdir = conflict.targetSubdir,
                customHeadersJson = conflict.customHeadersJson,
                expectedChecksum = conflict.expectedChecksum,
                skipDuplicateCheck = true
            )
        }
    }

    fun resolveDuplicateResumeExisting() {
        val conflict = localFlags.value.duplicateConflict ?: return
        localFlags.update { it.copy(duplicateConflict = null) }
        if (conflict.existingStatus != DownloadStatus.COMPLETED) {
            DownloadForegroundService.startOrResume(app, conflict.existingTaskId)
        }
    }

    fun addScheduledDownload(
        url: String,
        customFileName: String?,
        threadCount: Int,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        sourcePageUrl: String? = null,
        category: String? = null,
        targetSubdir: String? = null,
        customHeadersJson: String = "",
        scheduleConfig: DownloadScheduleConfig,
        expectedChecksum: String? = null
    ) {
        val cleanUrl = url.trim()
        val normalizedHeadersJson = CustomHeadersParser.normalizeJson(customHeadersJson)
        if (!FormatUtils.isValidHttpUrl(cleanUrl)) {
            showSnackbar(app.getString(R.string.error_invalid_url))
            return
        }

        sessionAddedUrls.add(cleanUrl)
        dismissedClipboardUrls.add(cleanUrl)

        viewModelScope.launch {
            val type = when {
                HlsPlaylistParser.isHlsUrl(cleanUrl) -> DownloadType.HLS
                DashManifestParser.isDashUrl(cleanUrl) -> DownloadType.DASH
                else -> DownloadType.DIRECT
            }
            val taskId = repository.createTask(
                url = cleanUrl,
                customFileName = customFileName,
                threadCount = threadCount,
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeadersJson = normalizedHeadersJson,
                downloadType = type,
                sourcePageUrl = sourcePageUrl,
                category = category,
                targetSubdir = targetSubdir,
                scheduledAt = scheduleConfig.scheduledAtMs,
                scheduleEndAt = scheduleConfig.scheduleEndAtMs,
                scheduleConstraints = scheduleConfig.constraintsMask,
                expectedChecksum = expectedChecksum
            )
            repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)
            ScheduledDownloadWorker.scheduleForTasks(
                context = app,
                scopeKey = ScheduledDownloadWorker.taskScopeKey(taskId),
                taskIds = listOf(taskId),
                config = scheduleConfig
            )
            localFlags.update { current ->
                current.copy(
                    isAddDialogVisible = false,
                    prefilledAddRequest = null,
                    clipboardBannerUrl = if (current.clipboardBannerUrl == cleanUrl) {
                        null
                    } else {
                        current.clipboardBannerUrl
                    },
                    snackbarEvent = createSnackbarEvent(
                        app.getString(
                            R.string.msg_schedule_set,
                            formatScheduledTime(app, scheduleConfig.scheduledAtMs)
                        )
                    )
                )
            }
        }
    }

    fun addBatchDownloads(
        urls: List<String>,
        threadCount: Int,
        startImmediately: Boolean = true,
        groupTitle: String? = null,
        scheduleConfig: DownloadScheduleConfig? = null
    ) {
        val defaultGroupTitle = app.getString(R.string.batch_group_name_default)
        val plan = BatchUrlParser.planBatchQueue(
            urls = urls,
            requestedGroupTitle = groupTitle,
            defaultGroupTitle = defaultGroupTitle
        )

        if (plan.tasks.isEmpty()) {
            showSnackbar(app.getString(R.string.msg_batch_none_valid))
            return
        }

        val effectiveStartNow = startImmediately && scheduleConfig == null

        viewModelScope.launch {
            val clampedThreads = threadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
            val createdIds = mutableListOf<Long>()
            for (planned in plan.tasks) {
                val url = planned.url
                sessionAddedUrls.add(url)
                dismissedClipboardUrls.add(url)
                val id = when (planned.routeKind) {
                    BatchUrlRouteKind.EXTRACTOR_PLATFORM -> {
                        val descriptor = PairedStreamTaskDescriptor.LazyPlaylistExtract(
                            pageUrl = url,
                            preset = MediaQualityPreset.BEST_QUALITY,
                            headers = emptyMap()
                        )
                        repository.createTask(
                            url = url,
                            customFileName = null,
                            threadCount = clampedThreads,
                            downloadType = DownloadType.PAIRED_STREAM,
                            audioPlaylistUrl = descriptor.encode(),
                            sourcePageUrl = url,
                            category = FileCategory.VIDEO.folderName,
                            groupId = plan.groupId,
                            groupTitle = plan.groupTitle,
                            queueOrder = planned.queueOrder,
                            scheduledAt = scheduleConfig?.scheduledAtMs,
                            scheduleEndAt = scheduleConfig?.scheduleEndAtMs,
                            scheduleConstraints = scheduleConfig?.constraintsMask ?: 0
                        )
                    }

                    BatchUrlRouteKind.HLS,
                    BatchUrlRouteKind.DASH,
                    BatchUrlRouteKind.DIRECT -> {
                        val type = when (planned.routeKind) {
                            BatchUrlRouteKind.HLS -> DownloadType.HLS
                            BatchUrlRouteKind.DASH -> DownloadType.DASH
                            else -> DownloadType.DIRECT
                        }
                        repository.createTask(
                            url = url,
                            customFileName = null,
                            threadCount = clampedThreads,
                            downloadType = type,
                            groupId = plan.groupId,
                            groupTitle = plan.groupTitle,
                            queueOrder = planned.queueOrder,
                            scheduledAt = scheduleConfig?.scheduledAtMs,
                            scheduleEndAt = scheduleConfig?.scheduleEndAtMs,
                            scheduleConstraints = scheduleConfig?.constraintsMask ?: 0
                        )
                    }
                }
                if (!effectiveStartNow) {
                    repository.updateTaskStatus(id, DownloadStatus.PAUSED, errorMessage = null)
                }
                createdIds.add(id)
            }

            if (scheduleConfig != null && createdIds.isNotEmpty()) {
                val scopeKey = plan.groupId?.let { ScheduledDownloadWorker.groupScopeKey(it) }
                    ?: ScheduledDownloadWorker.taskScopeKey(createdIds.first())
                ScheduledDownloadWorker.scheduleForTasks(
                    context = app,
                    scopeKey = scopeKey,
                    taskIds = createdIds,
                    config = scheduleConfig
                )
            }

            localFlags.update {
                it.copy(
                    isBatchDialogVisible = false,
                    snackbarEvent = createSnackbarEvent(
                        when {
                            scheduleConfig != null -> app.getString(
                                R.string.msg_schedule_set,
                                formatScheduledTime(app, scheduleConfig.scheduledAtMs)
                            )
                            effectiveStartNow -> app.getString(R.string.msg_batch_started, createdIds.size)
                            else -> app.getString(R.string.msg_batch_paused, createdIds.size)
                        }
                    )
                )
            }

            if (effectiveStartNow && createdIds.isNotEmpty()) {
                DownloadForegroundService.dispatchQueue(app)
            }
        }
    }

    fun addBatchPrefilledDownloads(requests: List<PrefilledDownloadRequest>) {
        val valid = requests
            .mapNotNull { req ->
                val cleanUrl = req.url.trim()
                if (FormatUtils.isValidHttpUrl(cleanUrl)) req.copy(url = cleanUrl) else null
            }
            .distinctBy { it.url }

        if (valid.isEmpty()) {
            showSnackbar(app.getString(R.string.msg_batch_none_valid))
            return
        }

        if (valid.size == 1) {
            requestDownload(valid.first())
            return
        }

        viewModelScope.launch {
            val defaultThreads = settingsRepository.currentSettings.defaultThreadCount
                .coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
            valid.forEach { req ->
                sessionAddedUrls.add(req.url)
                dismissedClipboardUrls.add(req.url)
                val isHls = req.detectedType == DetectedMediaType.HLS ||
                    HlsPlaylistParser.isHlsUrl(req.url)
                val isDash = req.detectedType == DetectedMediaType.DASH ||
                    DashManifestParser.isDashUrl(req.url)
                val resolvedName = when {
                    isHls -> resolveInitialMp4Name(req.suggestedFileName, req.url)
                    isDash -> resolveInitialDashName(req.suggestedFileName, req.url)
                    else -> req.suggestedFileName
                }
                repository.createTask(
                    url = req.url,
                    customFileName = resolvedName,
                    threadCount = defaultThreads,
                    cookie = req.cookie,
                    referer = req.referer,
                    userAgent = req.userAgent,
                    customHeadersJson = req.customHeadersJson,
                    downloadType = when {
                        isHls -> DownloadType.HLS
                        isDash -> DownloadType.DASH
                        else -> DownloadType.DIRECT
                    },
                    sourcePageUrl = req.sourcePageUrl
                )
            }

            localFlags.update {
                it.copy(
                    snackbarEvent = createSnackbarEvent(
                        app.getString(R.string.msg_batch_started, valid.size)
                    )
                )
            }
            DownloadForegroundService.startAll(app)
        }
    }

    fun startAllDownloads() {
        viewModelScope.launch {
            val candidates = repository.getTasksByStatuses(
                listOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED, DownloadStatus.FAILED)
            )
            if (candidates.isEmpty()) {
                showSnackbar(app.getString(R.string.msg_no_pending_downloads))
            } else {
                DownloadForegroundService.startAll(app)
                showSnackbar(app.getString(R.string.msg_starting_downloads, candidates.size))
            }
        }
    }

    fun pauseAllDownloads() {
        viewModelScope.launch {
            val activeOrQueued = repository.getTasksByStatuses(
                listOf(DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED, DownloadStatus.MERGING)
            )
            DownloadForegroundService.pauseAll(app)
            if (activeOrQueued.isNotEmpty()) {
                showSnackbar(app.getString(R.string.msg_pausing_all))
            } else {
                showSnackbar(app.getString(R.string.msg_all_already_paused))
            }
        }
    }

    fun scheduleDownloads(hourOfDay: Int, minute: Int) {
        viewModelScope.launch {
            val wifiOnly = settingsRepository.currentSettings.wifiOnly
            val targetEpochMs = ScheduledDownloadWorker.schedule(
                context = app,
                hourOfDay = hourOfDay,
                minute = minute,
                wifiOnly = wifiOnly
            )
            settingsRepository.setScheduledStartTimeMs(targetEpochMs)
            localFlags.update {
                it.copy(
                    isScheduleDialogVisible = false,
                    scheduleDialogTarget = ScheduleDialogTarget.GlobalQueue,
                    snackbarEvent = createSnackbarEvent(
                        app.getString(
                            R.string.msg_schedule_set,
                            formatScheduledTime(app, targetEpochMs)
                        )
                    )
                )
            }
        }
    }

    fun confirmScheduleWithConfig(config: DownloadScheduleConfig) {
        val target = localFlags.value.scheduleDialogTarget
        viewModelScope.launch {
            when (target) {
                ScheduleDialogTarget.GlobalQueue -> {
                    val targetEpochMs = ScheduledDownloadWorker.schedule(
                        context = app,
                        config = config
                    )
                    settingsRepository.setScheduledStartTimeMs(targetEpochMs)
                }

                is ScheduleDialogTarget.SingleTask -> {
                    val task = repository.getTask(target.taskId)
                    if (task != null && task.status != DownloadStatus.COMPLETED) {
                        if (task.status.isActive || task.status == DownloadStatus.QUEUED) {
                            DownloadForegroundService.pause(app, task.id)
                            repository.updateTaskStatus(task.id, DownloadStatus.PAUSED, errorMessage = null)
                        }
                        repository.updateTaskSchedule(
                            taskId = task.id,
                            scheduledAt = config.scheduledAtMs,
                            scheduleEndAt = config.scheduleEndAtMs,
                            scheduleConstraints = config.constraintsMask
                        )
                        ScheduledDownloadWorker.scheduleForTasks(
                            context = app,
                            scopeKey = ScheduledDownloadWorker.taskScopeKey(task.id),
                            taskIds = listOf(task.id),
                            config = config
                        )
                    }
                }

                is ScheduleDialogTarget.Group -> {
                    val tasks = repository.getTasksByGroupId(target.groupId)
                        .filter { it.status != DownloadStatus.COMPLETED }
                    if (tasks.isNotEmpty()) {
                        tasks.forEach { task ->
                            if (task.status.isActive || task.status == DownloadStatus.QUEUED) {
                                DownloadForegroundService.pause(app, task.id)
                                repository.updateTaskStatus(task.id, DownloadStatus.PAUSED, errorMessage = null)
                            }
                            ScheduledDownloadWorker.cancelForScope(
                                app,
                                ScheduledDownloadWorker.taskScopeKey(task.id)
                            )
                        }
                        repository.updateGroupSchedule(
                            groupId = target.groupId,
                            scheduledAt = config.scheduledAtMs,
                            scheduleEndAt = config.scheduleEndAtMs,
                            scheduleConstraints = config.constraintsMask
                        )
                        ScheduledDownloadWorker.scheduleForTasks(
                            context = app,
                            scopeKey = ScheduledDownloadWorker.groupScopeKey(target.groupId),
                            taskIds = tasks.map { it.id },
                            config = config
                        )
                    }
                }
            }

            localFlags.update {
                it.copy(
                    isScheduleDialogVisible = false,
                    scheduleDialogTarget = ScheduleDialogTarget.GlobalQueue,
                    snackbarEvent = createSnackbarEvent(
                        app.getString(
                            R.string.msg_schedule_set,
                            formatScheduledTime(app, config.scheduledAtMs)
                        )
                    )
                )
            }
        }
    }

    fun cancelScheduledDownloads() {
        val target = localFlags.value.scheduleDialogTarget
        viewModelScope.launch {
            when (target) {
                ScheduleDialogTarget.GlobalQueue -> {
                    ScheduledDownloadWorker.cancel(app)
                    settingsRepository.setScheduledStartTimeMs(null)
                }

                is ScheduleDialogTarget.SingleTask -> {
                    ScheduledDownloadWorker.cancelForScope(
                        app,
                        ScheduledDownloadWorker.taskScopeKey(target.taskId)
                    )
                    repository.clearTaskSchedule(target.taskId)
                }

                is ScheduleDialogTarget.Group -> {
                    ScheduledDownloadWorker.cancelForScope(
                        app,
                        ScheduledDownloadWorker.groupScopeKey(target.groupId)
                    )
                    repository.clearGroupSchedule(target.groupId)
                }
            }
            localFlags.update {
                it.copy(
                    isScheduleDialogVisible = false,
                    scheduleDialogTarget = ScheduleDialogTarget.GlobalQueue,
                    snackbarEvent = createSnackbarEvent(app.getString(R.string.msg_schedule_cancelled))
                )
            }
        }
    }

    fun cancelTaskSchedule(taskId: Long) {
        viewModelScope.launch {
            ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.taskScopeKey(taskId))
            repository.clearTaskSchedule(taskId)
            showSnackbar(app.getString(R.string.msg_schedule_cancelled))
        }
    }

    fun cancelGroupSchedule(groupId: String) {
        if (groupId.isBlank()) return
        viewModelScope.launch {
            ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.groupScopeKey(groupId))
            val tasks = repository.getTasksByGroupId(groupId)
            tasks.forEach {
                ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.taskScopeKey(it.id))
            }
            repository.clearGroupSchedule(groupId)
            showSnackbar(app.getString(R.string.msg_schedule_cancelled))
        }
    }

    fun startScheduledTaskNow(taskId: Long) {
        viewModelScope.launch {
            ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.taskScopeKey(taskId))
            repository.clearTaskSchedule(taskId)
            DownloadForegroundService.startOrResume(app, taskId)
        }
    }

    fun startScheduledGroupNow(groupId: String) {
        if (groupId.isBlank()) return
        viewModelScope.launch {
            ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.groupScopeKey(groupId))
            val tasks = repository.getTasksByGroupId(groupId)
                .filter { it.status != DownloadStatus.COMPLETED }
            tasks.forEach {
                ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.taskScopeKey(it.id))
            }
            repository.clearGroupSchedule(groupId)
            if (tasks.isNotEmpty()) {
                resumeTaskIds(tasks.map { it.id })
            }
        }
    }

    fun clearCompletedDownloads() {
        viewModelScope.launch {
            val removed = repository.deleteCompletedTasks()
            if (removed > 0) {
                showSnackbar(app.getString(R.string.msg_cleared_completed, removed))
            } else {
                showSnackbar(app.getString(R.string.msg_no_completed_to_clear))
            }
        }
    }

    fun inspectHlsPlaylist(
        url: String,
        suggestedFileName: String? = null,
        initialThreadCount: Int = settingsRepository.currentSettings.defaultThreadCount,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeadersJson: String = "",
        sourcePageUrl: String? = null
    ) {
        val cleanUrl = url.trim()
        val normalizedHeadersJson = CustomHeadersParser.normalizeJson(customHeadersJson)
        val parsedCustomHeaders = CustomHeadersParser.parseJson(normalizedHeadersJson)
        if (!FormatUtils.isValidHttpUrl(cleanUrl)) {
            showSnackbar(app.getString(R.string.error_invalid_url))
            return
        }

        hlsInspectJob?.cancel()
        localFlags.update {
            it.copy(
                isAddDialogVisible = false,
                prefilledAddRequest = null,
                hlsDialogState = HlsDialogState.Loading(url = cleanUrl)
            )
        }

        val defaultMp4Name = resolveInitialMp4Name(suggestedFileName, cleanUrl)
        val clampedThreads = initialThreadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)

        hlsInspectJob = viewModelScope.launch {
            try {
                val result = hlsPlaylistParser.inspect(
                    url = cleanUrl,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = parsedCustomHeaders
                )

                when (result) {
                    is HlsInspectionResult.MasterPlaylist -> {
                        if (result.isLiveStream) {
                            localFlags.update {
                                it.copy(
                                    hlsDialogState = HlsDialogState.Error(
                                        url = cleanUrl,
                                        message = app.getString(R.string.hls_live_unsupported_title),
                                        isLiveStream = true
                                    )
                                )
                            }
                        } else {
                            localFlags.update {
                                it.copy(
                                    hlsDialogState = HlsDialogState.Ready(
                                        originalUrl = cleanUrl,
                                        inspection = result,
                                        initialFileName = defaultMp4Name,
                                        initialThreadCount = clampedThreads,
                                        cookie = cookie,
                                        referer = referer,
                                        userAgent = userAgent,
                                        customHeadersJson = normalizedHeadersJson,
                                        sourcePageUrl = sourcePageUrl
                                    )
                                )
                            }
                        }
                    }

                    is HlsInspectionResult.MediaPlaylist -> {
                        when {
                            result.isLiveStream -> {
                                localFlags.update {
                                    it.copy(
                                        hlsDialogState = HlsDialogState.Error(
                                            url = cleanUrl,
                                            message = app.getString(R.string.hls_live_unsupported_title),
                                            isLiveStream = true
                                        )
                                    )
                                }
                            }

                            result.segments.isEmpty() -> {
                                localFlags.update {
                                    it.copy(
                                        hlsDialogState = HlsDialogState.Error(
                                            url = cleanUrl,
                                            message = app.getString(R.string.error_hls_no_segments)
                                        )
                                    )
                                }
                            }

                            result.segments.any { it.encryptionMethod == HlsEncryptionMethod.UNSUPPORTED } -> {
                                localFlags.update {
                                    it.copy(
                                        hlsDialogState = HlsDialogState.Error(
                                            url = cleanUrl,
                                            message = app.getString(R.string.error_hls_drm_unsupported)
                                        )
                                    )
                                }
                            }

                            else -> {
                                localFlags.update {
                                    it.copy(
                                        hlsDialogState = HlsDialogState.Ready(
                                            originalUrl = cleanUrl,
                                            inspection = result,
                                            initialFileName = defaultMp4Name,
                                            initialThreadCount = clampedThreads,
                                            cookie = cookie,
                                            referer = referer,
                                            userAgent = userAgent,
                                            customHeadersJson = normalizedHeadersJson,
                                            sourcePageUrl = sourcePageUrl
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                localFlags.update {
                    it.copy(
                        hlsDialogState = HlsDialogState.Error(
                            url = cleanUrl,
                            message = e.message ?: app.getString(R.string.hls_error_title)
                        )
                    )
                }
            }
        }
    }

    fun confirmHlsDownload(
        selectedMediaUrl: String,
        selectedAudioUrl: String?,
        fileName: String,
        threadCount: Int,
        knownTotalSegments: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String? = null,
        trimStartSec: Double? = null,
        trimEndSec: Double? = null
    ) {
        val cleanUrl = selectedMediaUrl.trim()
        val cleanAudioUrl = selectedAudioUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (!FormatUtils.isValidHttpUrl(cleanUrl)) {
            showSnackbar(app.getString(R.string.error_invalid_url))
            return
        }

        val isTrimmed = trimStartSec != null && trimEndSec != null && trimEndSec > trimStartSec
        val customHeadersJson = (localFlags.value.hlsDialogState as? HlsDialogState.Ready)
            ?.customHeadersJson
            .orEmpty()
        val parsedCustomHeaders = CustomHeadersParser.parseJson(customHeadersJson)

        hlsInspectJob?.cancel()
        hlsInspectJob = viewModelScope.launch {
            try {
                var resolvedTotalSegments = if (isTrimmed) 0 else knownTotalSegments
                var targetPlaylistUrl = cleanUrl
                var resolvedAudioUrl = cleanAudioUrl

                if (resolvedTotalSegments <= 0 || cleanAudioUrl != null) {
                    localFlags.update { current ->
                        val ready = current.hlsDialogState as? HlsDialogState.Ready
                        if (ready != null) {
                            current.copy(hlsDialogState = ready.copy(isConfirming = true))
                        } else {
                            current
                        }
                    }

                    val resolved = hlsPlaylistParser.resolveMediaPlaylists(
                        url = cleanUrl,
                        explicitAudioPlaylistUrl = cleanAudioUrl,
                        cookie = cookie,
                        referer = referer,
                        userAgent = userAgent,
                        customHeaders = parsedCustomHeaders
                    )
                    val mediaPlaylist = resolved.videoPlaylist
                    val audioPlaylist = resolved.audioPlaylist

                    if (mediaPlaylist.isLiveStream) {
                        localFlags.update {
                            it.copy(
                                hlsDialogState = HlsDialogState.Error(
                                    url = cleanUrl,
                                    message = app.getString(R.string.hls_live_unsupported_title),
                                    isLiveStream = true
                                )
                            )
                        }
                        return@launch
                    }

                    if (mediaPlaylist.segments.isEmpty()) {
                        localFlags.update {
                            it.copy(
                                hlsDialogState = HlsDialogState.Error(
                                    url = cleanUrl,
                                    message = app.getString(R.string.error_hls_no_segments)
                                )
                            )
                        }
                        return@launch
                    }

                    val hasUnsupportedEncryption = mediaPlaylist.segments.any {
                        it.encryptionMethod == HlsEncryptionMethod.UNSUPPORTED
                    } || (audioPlaylist?.segments?.any {
                        it.encryptionMethod == HlsEncryptionMethod.UNSUPPORTED
                    } == true)
                    if (hasUnsupportedEncryption) {
                        localFlags.update {
                            it.copy(
                                hlsDialogState = HlsDialogState.Error(
                                    url = cleanUrl,
                                    message = app.getString(R.string.error_hls_drm_unsupported)
                                )
                            )
                        }
                        return@launch
                    }

                    resolvedTotalSegments = if (isTrimmed) {
                        0
                    } else {
                        mediaPlaylist.segments.size + (audioPlaylist?.segments?.size ?: 0)
                    }
                    targetPlaylistUrl = mediaPlaylist.playlistUrl
                    resolvedAudioUrl = resolved.audioPlaylistUrl
                }

                sessionAddedUrls.add(targetPlaylistUrl)
                dismissedClipboardUrls.add(targetPlaylistUrl)
                val originalUrl = (localFlags.value.hlsDialogState as? HlsDialogState.Ready)?.originalUrl
                if (originalUrl != null) {
                    sessionAddedUrls.add(originalUrl)
                    dismissedClipboardUrls.add(originalUrl)
                }

                val taskId = repository.createTask(
                    url = targetPlaylistUrl,
                    customFileName = fileName,
                    threadCount = threadCount,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeadersJson = customHeadersJson,
                    downloadType = DownloadType.HLS,
                    totalSegments = resolvedTotalSegments,
                    audioPlaylistUrl = resolvedAudioUrl,
                    sourcePageUrl = sourcePageUrl,
                    trimStartSec = trimStartSec,
                    trimEndSec = trimEndSec
                )

                localFlags.update { current ->
                    current.copy(
                        hlsDialogState = null,
                        snackbarEvent = if (_activeMainTab.value == MainNavigationTab.BROWSER) {
                            createSnackbarEvent(app.getString(R.string.msg_hls_added_to_queue))
                        } else {
                            current.snackbarEvent
                        }
                    )
                }

                DownloadForegroundService.startOrResume(app, taskId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                localFlags.update {
                    it.copy(
                        hlsDialogState = HlsDialogState.Error(
                            url = cleanUrl,
                            message = e.message ?: app.getString(R.string.hls_error_title)
                        )
                    )
                }
            }
        }
    }

    fun pauseDownload(taskId: Long) {
        DownloadForegroundService.pause(app, taskId)
    }

    fun resumeDownload(taskId: Long) {
        ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.taskScopeKey(taskId))
        viewModelScope.launch {
            repository.clearTaskSchedule(taskId)
        }
        DownloadForegroundService.startOrResume(app, taskId)
    }

    fun refreshUrl(taskId: Long, newUrl: String, autoResume: Boolean) {
        val cleanUrl = newUrl.trim()
        if (!com.sdm.speeddownloadmanager.engine.ExpiredLinkRefreshValidator.isSafeRefreshUrl(cleanUrl)) {
            localFlags.update {
                it.copy(
                    refreshUrlDialogState = RefreshUrlDialogState(
                        errorMessage = app.getString(R.string.error_refresh_url_unsafe)
                    )
                )
            }
            return
        }

        viewModelScope.launch {
            val task = repository.getTask(taskId)
            val isSegmentStream = task?.downloadType == DownloadType.HLS ||
                task?.downloadType == DownloadType.DASH

            if (task != null && isSegmentStream) {
                localFlags.update {
                    it.copy(refreshUrlDialogState = RefreshUrlDialogState(isProbing = true))
                }
                // For HLS/DASH the stored segment plan is what went stale, so a refresh must
                // re-resolve a fresh playlist before the task is resumed.
                val refreshFailedMessage = reResolveSegmentPlaylist(task, cleanUrl)
                repository.refreshTaskUrl(taskId, cleanUrl)
                localFlags.update {
                    it.copy(
                        refreshUrlTargetId = null,
                        refreshUrlDialogState = RefreshUrlDialogState(),
                        snackbarEvent = createSnackbarEvent(
                            when {
                                refreshFailedMessage != null -> refreshFailedMessage
                                autoResume -> app.getString(R.string.msg_link_updated_resuming)
                                else -> app.getString(R.string.msg_link_updated)
                            }
                        )
                    )
                }
                if (autoResume && refreshFailedMessage == null) {
                    DownloadForegroundService.startOrResume(app, taskId)
                }
                return@launch
            }

            if (task != null && task.downloadedBytes > 0L) {
                localFlags.update {
                    it.copy(refreshUrlDialogState = RefreshUrlDialogState(isProbing = true))
                }
                val cookieFromJar = readCookieForUrl(cleanUrl)
                val probe = com.sdm.speeddownloadmanager.engine.ExpiredLinkRefreshValidator.probeCandidateUrl(
                    client = app.okHttpClient,
                    candidateUrl = cleanUrl,
                    previousTotalBytes = task.totalBytes,
                    downloadedBytes = task.downloadedBytes,
                    cookie = cookieFromJar ?: task.cookie,
                    referer = task.referer,
                    userAgent = task.userAgent,
                    customHeaders = CustomHeadersParser.parseJson(task.customHeadersJson)
                )
                when (probe) {
                    is com.sdm.speeddownloadmanager.engine.RefreshUrlProbeOutcome.SafeToResume -> {
                        repository.refreshTaskUrl(taskId, probe.resolvedUrl)
                        localFlags.update {
                            it.copy(
                                refreshUrlTargetId = null,
                                refreshUrlDialogState = RefreshUrlDialogState(),
                                snackbarEvent = createSnackbarEvent(
                                    if (autoResume) {
                                        app.getString(R.string.msg_link_updated_resuming)
                                    } else {
                                        app.getString(R.string.msg_link_updated)
                                    }
                                )
                            )
                        }
                        if (autoResume) {
                            DownloadForegroundService.startOrResume(app, taskId)
                        }
                    }

                    is com.sdm.speeddownloadmanager.engine.RefreshUrlProbeOutcome.RequiresRestartConfirmation -> {
                        localFlags.update {
                            it.copy(
                                refreshUrlDialogState = RefreshUrlDialogState(
                                    isProbing = false,
                                    warning = RefreshUrlWarning(
                                        candidateUrl = probe.resolvedUrl,
                                        autoResume = autoResume,
                                        reason = probe.reason,
                                        previousTotalBytes = probe.previousTotalBytes,
                                        probedContentLength = probe.probedContentLength
                                    )
                                )
                            )
                        }
                    }

                    is com.sdm.speeddownloadmanager.engine.RefreshUrlProbeOutcome.SecurityBlocked -> {
                        localFlags.update {
                            it.copy(
                                refreshUrlDialogState = RefreshUrlDialogState(
                                    isProbing = false,
                                    errorMessage = app.getString(R.string.error_refresh_url_unsafe)
                                )
                            )
                        }
                    }

                    is com.sdm.speeddownloadmanager.engine.RefreshUrlProbeOutcome.ProbeFailed -> {
                        val detail = if (probe.httpStatusCode != null) {
                            app.getString(R.string.error_refresh_probe_http, probe.httpStatusCode)
                        } else {
                            app.getString(R.string.error_refresh_probe_failed)
                        }
                        localFlags.update {
                            it.copy(
                                refreshUrlDialogState = RefreshUrlDialogState(
                                    isProbing = false,
                                    errorMessage = detail
                                )
                            )
                        }
                    }
                }
                return@launch
            }

            repository.refreshTaskUrl(taskId, cleanUrl)
            localFlags.update {
                it.copy(
                    refreshUrlTargetId = null,
                    refreshUrlDialogState = RefreshUrlDialogState(),
                    snackbarEvent = createSnackbarEvent(
                        if (autoResume) {
                            app.getString(R.string.msg_link_updated_resuming)
                        } else {
                            app.getString(R.string.msg_link_updated)
                        }
                    )
                )
            }
            if (autoResume) {
                DownloadForegroundService.startOrResume(app, taskId)
            }
        }
    }

    /**
     * Called when the user explicitly confirms restarting from 0% after a Refresh Link probe
     * detected a Content-Length mismatch or a server that does not support Range requests.
     */
    fun confirmRestartWithNewUrl(taskId: Long, newUrl: String, autoResume: Boolean) {
        val cleanUrl = newUrl.trim()
        if (!com.sdm.speeddownloadmanager.engine.ExpiredLinkRefreshValidator.isSafeRefreshUrl(cleanUrl)) {
            localFlags.update {
                it.copy(
                    refreshUrlDialogState = RefreshUrlDialogState(
                        errorMessage = app.getString(R.string.error_refresh_url_unsafe)
                    )
                )
            }
            return
        }
        viewModelScope.launch {
            repository.restartTaskWithNewUrl(taskId, cleanUrl)
            localFlags.update {
                it.copy(
                    refreshUrlTargetId = null,
                    refreshUrlDialogState = RefreshUrlDialogState(),
                    snackbarEvent = createSnackbarEvent(
                        if (autoResume) {
                            app.getString(R.string.msg_link_restarted_resuming)
                        } else {
                            app.getString(R.string.msg_link_updated)
                        }
                    )
                )
            }
            if (autoResume) {
                DownloadForegroundService.startOrResume(app, taskId)
            }
        }
    }

    /**
     * Re-resolves an HLS/DASH playlist for a refreshed link and persists the fresh session
     * headers (`Cookie` / `Referer` / `User-Agent`) gathered from the live browser jar.
     *
     * @return an error message when the playlist could not be resolved, or null on success.
     */
    private suspend fun reResolveSegmentPlaylist(
        task: DownloadTaskEntity,
        candidateUrl: String
    ): String? {
        return try {
            val cookieFromJar = readCookieForUrl(candidateUrl)
            val effectiveCookie = cookieFromJar ?: task.cookie
            val resolved = app.hlsPlaylistParser.resolveMediaPlaylists(
                url = candidateUrl,
                explicitAudioPlaylistUrl = task.audioPlaylistUrl,
                cookie = effectiveCookie,
                referer = task.referer,
                userAgent = task.userAgent,
                customHeaders = CustomHeadersParser.parseJson(task.customHeadersJson)
            )
            val segmentCount = resolved.videoPlaylist.segments.size +
                (resolved.audioPlaylist?.segments?.size ?: 0)
            if (segmentCount <= 0) {
                return app.getString(R.string.hls_error_title)
            }
            AppLog.d(
                "SDM_DEBUG",
                "Refresh link task #${task.id}: playlist segar memuat $segmentCount segmen " +
                    "(video=${resolved.videoPlaylist.segments.size}, " +
                    "audio=${resolved.audioPlaylist?.segments?.size ?: 0})"
            )
            // Persist the refreshed session so the resume uses the same credentials.
            repository.refreshTaskUrlAndSession(
                taskId = task.id,
                newUrl = resolved.videoPlaylist.playlistUrl,
                cookie = effectiveCookie,
                referer = task.referer,
                userAgent = task.userAgent,
                customHeadersJson = task.customHeadersJson
            )
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.w(
                "SDM_DEBUG",
                "Refresh link task #${task.id}: gagal me-resolve playlist segar: ${e.message}"
            )
            e.message ?: app.getString(R.string.hls_error_title)
        }
    }

    private fun readCookieForUrl(url: String): String? {
        return runCatching {
            android.webkit.CookieManager.getInstance().getCookie(url)
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun deleteDownload(taskId: Long) {
        viewModelScope.launch {
            ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.taskScopeKey(taskId))
            val task = repository.getTask(taskId)
            val groupId = task?.groupId?.takeIf { it.isNotBlank() }
            if (task?.status?.isActive == true) {
                DownloadForegroundService.delete(app, taskId)
            } else {
                val notificationManager = app.getSystemService(NotificationManager::class.java)
                notificationManager.cancel(DownloadForegroundService.statusNotificationId(taskId))
                runCatching {
                    val hlsDir = app.fileExporter.getHlsTaskDir(app, taskId, createIfMissing = false)
                    if (hlsDir.exists()) hlsDir.deleteRecursively()
                }
                runCatching {
                    val dashDir = app.fileExporter.getDashTaskDir(app, taskId, createIfMissing = false)
                    if (dashDir.exists()) dashDir.deleteRecursively()
                }
                repository.deleteTask(taskId)
            }
            if (groupId != null && repository.getTasksByGroupId(groupId).isEmpty()) {
                ScheduledDownloadWorker.cancelForScope(app, ScheduledDownloadWorker.groupScopeKey(groupId))
            }
            showSnackbar(app.getString(R.string.msg_task_deleted))
        }
    }

    // =========================================================================
    // MPEG-DASH (.mpd) Inspection & Subtitle VTT -> SRT Conversion Download
    // =========================================================================

    fun dismissDashDialog() {
        dashInspectJob?.cancel()
        dashInspectJob = null
        localFlags.update { it.copy(dashDialogState = null) }
    }

    fun inspectDashManifest(
        url: String,
        suggestedFileName: String? = null,
        initialThreadCount: Int = settingsRepository.currentSettings.defaultThreadCount,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeadersJson: String = "",
        sourcePageUrl: String? = null
    ) {
        val cleanUrl = url.trim()
        val normalizedHeadersJson = CustomHeadersParser.normalizeJson(customHeadersJson)
        val parsedCustomHeaders = CustomHeadersParser.parseJson(normalizedHeadersJson)
        if (!FormatUtils.isValidHttpUrl(cleanUrl)) {
            showSnackbar(app.getString(R.string.error_invalid_url))
            return
        }

        dashInspectJob?.cancel()
        localFlags.update {
            it.copy(
                isAddDialogVisible = false,
                prefilledAddRequest = null,
                dashDialogState = DashDialogState.Loading(url = cleanUrl)
            )
        }

        val defaultMp4Name = resolveInitialDashName(suggestedFileName, cleanUrl)
        val clampedThreads = initialThreadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)

        dashInspectJob = viewModelScope.launch {
            try {
                val manifest = dashManifestParser.fetchAndParse(
                    url = cleanUrl,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = parsedCustomHeaders
                )

                when {
                    manifest.isLiveStream -> {
                        localFlags.update {
                            it.copy(
                                dashDialogState = DashDialogState.Error(
                                    url = cleanUrl,
                                    message = app.getString(R.string.dash_live_unsupported_title),
                                    isLiveStream = true
                                )
                            )
                        }
                    }

                    manifest.isDrmProtected || !manifest.hasPlayableTracks -> {
                        val schemes = manifest.drmSchemes.joinToString(", ")
                        val message = when {
                            manifest.isDrmProtected && schemes.isNotEmpty() ->
                                app.getString(R.string.error_dash_drm_unsupported_schemes, schemes)
                            manifest.isDrmProtected ->
                                app.getString(R.string.error_dash_drm_unsupported)
                            else ->
                                app.getString(R.string.error_dash_no_segments)
                        }
                        localFlags.update {
                            it.copy(
                                dashDialogState = DashDialogState.Error(
                                    url = cleanUrl,
                                    message = message,
                                    isDrmProtected = manifest.isDrmProtected
                                )
                            )
                        }
                    }

                    else -> {
                        localFlags.update {
                            it.copy(
                                dashDialogState = DashDialogState.Ready(
                                    originalUrl = cleanUrl,
                                    manifest = manifest,
                                    initialFileName = defaultMp4Name,
                                    initialThreadCount = clampedThreads,
                                    cookie = cookie,
                                    referer = referer,
                                    userAgent = userAgent,
                                    customHeadersJson = normalizedHeadersJson,
                                    sourcePageUrl = sourcePageUrl
                                )
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                localFlags.update {
                    it.copy(
                        dashDialogState = DashDialogState.Error(
                            url = cleanUrl,
                            message = e.message ?: app.getString(R.string.dash_error_title)
                        )
                    )
                }
            }
        }
    }

    fun confirmDashDownload(
        manifestUrl: String,
        selectedVideoTrackId: String?,
        selectedAudioTrackId: String?,
        fileName: String,
        threadCount: Int,
        knownTotalSegments: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String? = null
    ) {
        val cleanUrl = manifestUrl.trim()
        if (!FormatUtils.isValidHttpUrl(cleanUrl)) {
            showSnackbar(app.getString(R.string.error_invalid_url))
            return
        }

        val readyState = localFlags.value.dashDialogState as? DashDialogState.Ready
        val customHeadersJson = readyState?.customHeadersJson.orEmpty()
        val encodedTrackSelection = DashTrackSelection(
            videoTrackId = selectedVideoTrackId?.takeIf { it.isNotBlank() },
            audioTrackId = selectedAudioTrackId?.takeIf { it.isNotBlank() }
        ).encode()

        dashInspectJob?.cancel()
        dashInspectJob = viewModelScope.launch {
            localFlags.update { current ->
                val ready = current.dashDialogState as? DashDialogState.Ready
                if (ready != null) {
                    current.copy(dashDialogState = ready.copy(isConfirming = true))
                } else {
                    current
                }
            }
            try {
                sessionAddedUrls.add(cleanUrl)
                dismissedClipboardUrls.add(cleanUrl)
                readyState?.originalUrl?.let { orig ->
                    sessionAddedUrls.add(orig)
                    dismissedClipboardUrls.add(orig)
                }

                val isAudioOnly = selectedVideoTrackId.isNullOrBlank() && !selectedAudioTrackId.isNullOrBlank()
                val taskId = repository.createTask(
                    url = cleanUrl,
                    customFileName = fileName,
                    threadCount = threadCount,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeadersJson = customHeadersJson,
                    downloadType = DownloadType.DASH,
                    totalSegments = knownTotalSegments.coerceAtLeast(0),
                    audioPlaylistUrl = encodedTrackSelection,
                    sourcePageUrl = sourcePageUrl,
                    category = if (isAudioOnly) FileCategory.AUDIO.folderName else FileCategory.VIDEO.folderName
                )

                localFlags.update { current ->
                    current.copy(
                        dashDialogState = null,
                        snackbarEvent = if (_activeMainTab.value == MainNavigationTab.BROWSER) {
                            createSnackbarEvent(app.getString(R.string.msg_dash_added_to_queue))
                        } else {
                            current.snackbarEvent
                        }
                    )
                }
                DownloadForegroundService.startOrResume(app, taskId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                localFlags.update {
                    it.copy(
                        dashDialogState = DashDialogState.Error(
                            url = cleanUrl,
                            message = e.message ?: app.getString(R.string.dash_error_title)
                        )
                    )
                }
            }
        }
    }

    /**
     * Fetches a WebVTT (`.vtt`) subtitle using the app's configured OkHttp client (inheriting
     * proxy & session headers), converts it to strict `.srt` via [SubtitleConverter.convertVttToSrt],
     * exports via [FileExporter] (Documents / SAF folder), and logs it as a completed download task.
     */
    fun downloadSubtitleAsSrt(item: DetectedMediaItem) {
        val cleanUrl = item.url.trim()
        if (!FormatUtils.isValidHttpUrl(cleanUrl)) {
            showSnackbar(app.getString(R.string.error_invalid_url))
            return
        }

        viewModelScope.launch {
            var tempFile: File? = null
            try {
                val (srtBytes, srtFileName) = withContext(Dispatchers.IO) {
                    val client = app.okHttpClientProvider.resolveClient()
                    val effectiveUa = item.userAgent.trim().ifEmpty {
                        BrowserUserAgentProvider.getMobileUserAgent()
                    }
                    val reqBuilder = Request.Builder()
                        .url(cleanUrl)
                        .get()
                        .header("User-Agent", effectiveUa)
                    item.cookie?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        reqBuilder.header("Cookie", it)
                    }
                    item.referer?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        reqBuilder.header("Referer", it)
                    }
                    CustomHeadersParser.applyToRequestBuilder(
                        reqBuilder,
                        item.headers,
                        skipProtectedHeaders = true
                    )

                    val vttBody = client.newCall(reqBuilder.build()).execute().use { res ->
                        if (!res.isSuccessful) {
                            throw IOException("HTTP ${res.code}")
                        }
                        res.body?.string() ?: throw IOException("Empty subtitle response")
                    }

                    val srtText = SubtitleConverter.convertVttToSrt(vttBody)
                    if (srtText.isBlank()) {
                        throw IOException(app.getString(R.string.msg_subtitle_empty_cues))
                    }

                    val targetName = DownloadRepository.sanitizeFileName(
                        SubtitleConverter.toSrtFileName(item.downloadFileName)
                    )
                    val encoded = srtText.toByteArray(Charsets.UTF_8)
                    encoded to targetName
                }

                val taskId = repository.createTask(
                    url = cleanUrl,
                    customFileName = srtFileName,
                    threadCount = 1,
                    cookie = item.cookie,
                    referer = item.referer,
                    userAgent = item.userAgent,
                    customHeadersJson = item.toCustomHeadersJson(),
                    downloadType = DownloadType.DIRECT,
                    category = FileCategory.DOCUMENTS.folderName
                )

                val exportInfo = withContext(Dispatchers.IO) {
                    val tmp = app.fileExporter.createTempFile(app, taskId, srtFileName)
                    tempFile = tmp
                    tmp.writeBytes(srtBytes)
                    app.fileExporter.exportToPublicDownloads(
                        context = app,
                        tempFile = tmp,
                        fileName = srtFileName,
                        mimeType = "application/x-subrip"
                    )
                }

                repository.updateTaskFileNameAndMime(
                    taskId = taskId,
                    fileName = exportInfo.actualFileName,
                    mimeType = "application/x-subrip"
                )
                repository.markTaskCompleted(
                    taskId = taskId,
                    downloadedBytes = srtBytes.size.toLong(),
                    totalBytes = srtBytes.size.toLong(),
                    exportedUri = exportInfo.uriString,
                    fileName = exportInfo.actualFileName,
                    exportedRelativePath = exportInfo.actualRelativePath,
                    category = exportInfo.category,
                    targetSubdir = exportInfo.targetSubdir
                )
                showSnackbar(app.getString(R.string.msg_subtitle_srt_saved, exportInfo.actualFileName))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                showSnackbar(
                    app.getString(
                        R.string.msg_subtitle_srt_failed,
                        e.message ?: "Unknown error"
                    )
                )
            } finally {
                runCatching {
                    tempFile?.takeIf { it.exists() }?.delete()
                }
            }
        }
    }

    private fun resolveInitialDashName(suggestedFileName: String?, url: String): String {
        val cleaned = suggestedFileName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.replace(
                Regex("\\.(?:mpd|txt|jpg|jpeg|png|gif|webp|html|htm|json|bin|php)$", RegexOption.IGNORE_CASE),
                ""
            )
            ?.trim()
        val genericNames = setOf("index", "master", "playlist", "manifest", "stream", "video", "dash", "mpd", "dash_stream")
        if (!cleaned.isNullOrBlank() && cleaned.lowercase() !in genericNames) {
            val sanitized = DownloadRepository.sanitizeFileName(cleaned)
            return if (sanitized.endsWith(".mp4", ignoreCase = true) ||
                sanitized.endsWith(".m4a", ignoreCase = true)
            ) {
                sanitized
            } else {
                "$sanitized.mp4"
            }
        }
        return DownloadRepository.inferDashFileNameFromUrl(url)
    }

    fun showMessage(message: String) {
        showSnackbar(message)
    }

    private fun createSnackbarEvent(message: String): SnackbarEvent =
        SnackbarEvent(id = nextSnackbarId.incrementAndGet(), message = message)

    private fun showSnackbar(message: String) {
        localFlags.update { it.copy(snackbarEvent = createSnackbarEvent(message)) }
    }

    private fun resolveInitialMp4Name(suggestedFileName: String?, url: String): String {
        val cleaned = suggestedFileName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.replace(
                Regex("\\.(?:m3u8?|txt|jpg|jpeg|png|gif|webp|html|htm|json|bin|php)$", RegexOption.IGNORE_CASE),
                ""
            )
            ?.trim()
        val genericNames = setOf("index", "master", "playlist", "manifest", "chunklist", "stream", "video", "hls", "hls_stream")
        if (!cleaned.isNullOrBlank() && cleaned.lowercase() !in genericNames) {
            val sanitized = DownloadRepository.sanitizeFileName(cleaned)
            return if (sanitized.endsWith(".mp4", ignoreCase = true)) sanitized else "$sanitized.mp4"
        }
        return DownloadRepository.inferHlsFileNameFromUrl(url)
    }

    private fun DownloadTaskEntity.toUiModel(metrics: DownloadRuntimeMetrics?): DownloadItemUiModel {
        return DownloadItemUiModel(
            id = id,
            url = url,
            fileName = fileName,
            mimeType = mimeType,
            totalBytes = totalBytes,
            downloadedBytes = downloadedBytes,
            configuredThreads = threadCount,
            activeThreads = metrics?.activeThreads ?: 0,
            supportsRange = supportsRange,
            status = status,
            downloadType = downloadType,
            totalSegments = totalSegments,
            completedSegments = completedSegments,
            speedBytesPerSec = metrics?.speedBytesPerSec ?: 0L,
            peakSpeedBytesPerSec = metrics?.peakSpeedBytesPerSec ?: 0L,
            etaSeconds = metrics?.etaSeconds,
            errorMessage = errorMessage,
            exportedUri = exportedUri,
            exportedRelativePath = exportedRelativePath,
            targetSubdir = targetSubdir,
            createdAt = createdAt,
            updatedAt = updatedAt,
            sourcePageUrl = sourcePageUrl,
            referer = referer,
            trimStartSec = trimStartSec,
            trimEndSec = trimEndSec,
            remoteZipEntryName = remoteZipEntryName,
            chunkProgresses = metrics?.chunkProgresses.orEmpty(),
            threadBlocks = metrics?.threadBlocks.orEmpty(),
            speedHistoryBps = metrics?.speedHistoryBps.orEmpty(),
            mergeProgressPercent = metrics?.mergeProgressPercent,
            statusMessage = metrics?.statusMessage,
            groupId = groupId,
            groupTitle = groupTitle,
            queueOrder = queueOrder,
            priority = priority,
            speedLimitKbps = speedLimitKbps,
            scheduledAt = scheduledAt,
            scheduleEndAt = scheduleEndAt,
            scheduleConstraints = scheduleConstraints,
            expectedChecksum = expectedChecksum,
            checksumStatus = checksumStatus,
            category = DownloadCategoryFilter.classify(
                fileName = fileName,
                mimeType = mimeType,
                downloadType = downloadType,
                storedCategory = category
            )
        )
    }

    fun setTaskPriority(taskId: Long, priority: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateTaskPriority(taskId, priority)
        }
    }

    fun setTaskSpeedLimit(taskId: Long, speedLimitKbps: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateTaskSpeedLimit(taskId, speedLimitKbps)
            app.bandwidthLimiter.setTaskSpeedLimitKBps(taskId, speedLimitKbps)
        }
    }

    companion object {
        private const val TAG = "SDM_VIEW_MODEL"
        private const val GLOBAL_SPARKLINE_SAMPLE_INTERVAL_MS = 450L
        private const val DEFAULT_QUICK_SPEED_LIMIT_KBPS = 1024
    }
}
