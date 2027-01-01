package com.sdm.speeddownloadmanager.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sdm.speeddownloadmanager.BuildConfig
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.browser.adblock.SubscriptionOperationResult
import com.sdm.speeddownloadmanager.data.local.DomainRuleEntity
import com.sdm.speeddownloadmanager.data.settings.AppLanguage
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.AppThemeMode
import com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine
import com.sdm.speeddownloadmanager.data.settings.DohConfig
import com.sdm.speeddownloadmanager.data.settings.DohMode
import com.sdm.speeddownloadmanager.data.settings.ProxyConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.ProxyOkHttpFactory
import com.sdm.speeddownloadmanager.engine.ProxyTestResult
import com.sdm.speeddownloadmanager.engine.extractor.ImportedCookieStatus
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstallState
import com.sdm.speeddownloadmanager.util.ApkInstallResult
import com.sdm.speeddownloadmanager.util.ApkInstaller
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.AutoUpdateCheckCoordinator
import com.sdm.speeddownloadmanager.util.AutoUpdatePolicy
import com.sdm.speeddownloadmanager.util.AutoUpdateRunOutcome
import com.sdm.speeddownloadmanager.util.BackupManager
import com.sdm.speeddownloadmanager.util.BackupParseResult
import com.sdm.speeddownloadmanager.util.BackupPayload
import com.sdm.speeddownloadmanager.util.BackupSettings
import com.sdm.speeddownloadmanager.util.DownloadAnalyticsSnapshot
import com.sdm.speeddownloadmanager.util.DownloadStatsCalculator
import com.sdm.speeddownloadmanager.util.LocaleHelper
import com.sdm.speeddownloadmanager.util.QueueExportImportManager
import com.sdm.speeddownloadmanager.util.StorageBreakdown
import com.sdm.speeddownloadmanager.util.UpdateCheckResult
import com.sdm.speeddownloadmanager.util.UpdateChecker
import com.sdm.speeddownloadmanager.util.UpdateNotificationHelper
import com.sdm.speeddownloadmanager.util.UpdateScheduleController
import com.sdm.speeddownloadmanager.util.WorkManagerUpdateScheduleController
import com.sdm.speeddownloadmanager.util.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.NumberFormat

data class StorageInfo(
    val availableBytes: Long = 0L,
    val totalBytes: Long = 0L
) {
    val usedBytes: Long
        get() = (totalBytes - availableBytes).coerceAtLeast(0L)

    val usedFraction: Float
        get() = if (totalBytes > 0L) {
            (usedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
}

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = -1L
    ) : UpdateDownloadState {
        val progressFraction: Float?
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                null
            }

        val progressPercent: Int?
            get() = if (totalBytes > 0L) {
                FormatUtils.calculatePercent(downloadedBytes, totalBytes)
            } else {
                null
            }
    }

    data class PermissionRequired(val apkFile: File) : UpdateDownloadState
    data class ReadyToInstall(val apkFile: File) : UpdateDownloadState
    data class Failed(val errorMessage: String) : UpdateDownloadState
}

sealed interface ProxyTestUiState {
    data object Idle : ProxyTestUiState
    data object Testing : ProxyTestUiState
    data class Success(val latencyMs: Long, val statusCode: Int) : ProxyTestUiState
    data class Failure(val errorMessage: String) : ProxyTestUiState
}

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val storageInfo: StorageInfo = StorageInfo(),
    val estimatedCacheBytes: Long = 0L,
    val isIgnoringBatteryOptimizations: Boolean = false,
    val isCleaningCache: Boolean = false,
    val lastCleanupSummary: String? = null,
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: UpdateCheckResult.UpdateAvailable? = null,
    val updateDownloadState: UpdateDownloadState = UpdateDownloadState.Idle,
    val isBackupBusy: Boolean = false,
    val pendingRestorePayload: BackupPayload? = null,
    val proxyTestState: ProxyTestUiState = ProxyTestUiState.Idle,
    val isAdBlockBusy: Boolean = false,
    val adBlockBusyListIds: Set<String> = emptySet(),
    val adBlockCustomBlockedCount: Int = 0,
    val adBlockCustomAllowedCount: Int = 0,
    val isFilterListsSyncing: Boolean = false,
    val subscribedBlockedDomainCount: Int = 0,
    val subscribedAllowedDomainCount: Int = 0,
    val ytDlpInstallState: YtDlpInstallState = YtDlpInstallState.NotInstalled,
    val isExtractorAbiSupported: Boolean = true,
    val importedCookieStatus: ImportedCookieStatus = ImportedCookieStatus(),
    val domainRules: List<DomainRuleEntity> = emptyList(),
    val storageBreakdown: StorageBreakdown = StorageBreakdown(),
    val downloadAnalytics: DownloadAnalyticsSnapshot = DownloadAnalyticsSnapshot()
)

private data class SettingsDeviceState(
    val storageInfo: StorageInfo = StorageInfo(),
    val estimatedCacheBytes: Long = 0L,
    val isIgnoringBatteryOptimizations: Boolean = false,
    val isCleaningCache: Boolean = false,
    val lastCleanupSummary: String? = null,
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: UpdateCheckResult.UpdateAvailable? = null,
    val updateDownloadState: UpdateDownloadState = UpdateDownloadState.Idle,
    val isBackupBusy: Boolean = false,
    val pendingRestorePayload: BackupPayload? = null,
    val proxyTestState: ProxyTestUiState = ProxyTestUiState.Idle,
    val isAdBlockBusy: Boolean = false,
    val adBlockBusyListIds: Set<String> = emptySet(),
    val adBlockCustomBlockedCount: Int = 0,
    val adBlockCustomAllowedCount: Int = 0,
    val isFilterListsSyncing: Boolean = false,
    val subscribedBlockedDomainCount: Int = 0,
    val subscribedAllowedDomainCount: Int = 0,
    val importedCookieStatus: ImportedCookieStatus = ImportedCookieStatus(),
    val storageBreakdown: StorageBreakdown = StorageBreakdown(),
    val downloadAnalytics: DownloadAnalyticsSnapshot = DownloadAnalyticsSnapshot()
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val app: SpeedDownloadApp = application as SpeedDownloadApp
    private val settingsRepository = app.settingsRepository
    @androidx.annotation.VisibleForTesting
    internal var updateChecker = UpdateChecker(app.okHttpClient)
    @androidx.annotation.VisibleForTesting
    internal var updateScheduleController: UpdateScheduleController =
        WorkManagerUpdateScheduleController(app.applicationContext)
    @androidx.annotation.VisibleForTesting
    internal var canPostUpdateNotification: () -> Boolean = {
        UpdateNotificationHelper.hasNotificationPermission(app.applicationContext)
    }
    @androidx.annotation.VisibleForTesting
    internal var ensureUpdateNotificationChannel: () -> Unit = {
        UpdateNotificationHelper.ensureAppUpdatesChannel(app.applicationContext)
    }
    @androidx.annotation.VisibleForTesting
    internal var postUpdateNotification: (UpdateCheckResult.UpdateAvailable) -> Boolean = { update ->
        UpdateNotificationHelper.showUpdateAvailableNotification(app.applicationContext, update)
    }
    private val deviceState = MutableStateFlow(SettingsDeviceState())
    private val _languageChangeEvents = MutableSharedFlow<AppLanguage>(extraBufferCapacity = 4)
    val languageChangeEvents: SharedFlow<AppLanguage> = _languageChangeEvents.asSharedFlow()
    private val _pendingOpenAboutEvent = MutableStateFlow<Long?>(null)
    val pendingOpenAboutEvent: StateFlow<Long?> = _pendingOpenAboutEvent.asStateFlow()
    @Volatile
    private var lastAutoDiscoveredUpdate: UpdateCheckResult.UpdateAvailable? = null
    private val autoUpdateSyncMutex = Mutex()
    private var updateDownloadJob: Job? = null
    private var proxyTestJob: Job? = null

    private val autoUpdateCoordinator: AutoUpdateCheckCoordinator by lazy {
        AutoUpdateCheckCoordinator(
            currentVersionProvider = { BuildConfig.VERSION_NAME },
            checkRelease = { updateChecker.checkLatestRelease() },
            readNotifyUpdates = { settingsRepository.readCurrentSettings().notifyUpdates },
            readLastAutoUpdateCheckMs = { settingsRepository.readCurrentSettings().lastAutoUpdateCheckMs },
            readLastNotifiedVersion = { settingsRepository.readCurrentSettings().lastNotifiedVersion },
            canPostNotifications = { canPostUpdateNotification() },
            persistCheckTimestamps = { ts ->
                settingsRepository.setLastAutoUpdateCheckMs(ts)
                settingsRepository.setLastUpdateCheckMs(ts)
            },
            persistLastNotifiedVersion = { version ->
                settingsRepository.setLastNotifiedVersion(version)
            },
            postNotification = { update -> postUpdateNotification(update) }
        )
    }

    private val isExtractorAbiSupported: Boolean by lazy {
        app.pythonRuntimeManager.isDeviceAbiSupported()
    }
    private var ytDlpOpJob: Job? = null

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settingsFlow,
        deviceState,
        app.ytDlpInstaller.state,
        app.repository.observeDomainRules()
    ) { settings, device, ytDlpState, rules ->
        SettingsUiState(
            settings = settings,
            storageInfo = device.storageInfo,
            estimatedCacheBytes = device.estimatedCacheBytes,
            isIgnoringBatteryOptimizations = device.isIgnoringBatteryOptimizations,
            isCleaningCache = device.isCleaningCache,
            lastCleanupSummary = device.lastCleanupSummary,
            isCheckingUpdate = device.isCheckingUpdate,
            availableUpdate = device.availableUpdate,
            updateDownloadState = device.updateDownloadState,
            isBackupBusy = device.isBackupBusy,
            pendingRestorePayload = device.pendingRestorePayload,
            proxyTestState = device.proxyTestState,
            isAdBlockBusy = device.isAdBlockBusy,
            adBlockBusyListIds = device.adBlockBusyListIds,
            adBlockCustomBlockedCount = device.adBlockCustomBlockedCount,
            adBlockCustomAllowedCount = device.adBlockCustomAllowedCount,
            isFilterListsSyncing = device.isFilterListsSyncing,
            subscribedBlockedDomainCount = device.subscribedBlockedDomainCount,
            subscribedAllowedDomainCount = device.subscribedAllowedDomainCount,
            ytDlpInstallState = ytDlpState,
            isExtractorAbiSupported = isExtractorAbiSupported,
            importedCookieStatus = device.importedCookieStatus,
            domainRules = rules,
            storageBreakdown = device.storageBreakdown,
            downloadAnalytics = device.downloadAnalytics
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsUiState(
            settings = settingsRepository.currentSettings,
            ytDlpInstallState = app.ytDlpInstaller.getStatus(),
            isExtractorAbiSupported = isExtractorAbiSupported
        )
    )

    init {
        refreshSystemInfo()
        viewModelScope.launch {
            app.adBlockFilterRepository.syncState.collect { sync ->
                deviceState.update {
                    it.copy(
                        isFilterListsSyncing = sync.isSyncing,
                        subscribedBlockedDomainCount = sync.activeBlockedDomains,
                        subscribedAllowedDomainCount = sync.activeAllowedDomains
                    )
                }
            }
        }
    }

    fun refreshSystemInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            val effectiveLanguage = LocaleHelper.readCurrentEffectiveLanguage(app)
            if (effectiveLanguage != settingsRepository.currentSettings.appLanguage) {
                settingsRepository.setAppLanguage(effectiveLanguage)
            }
            val storage = readInternalStorageInfo()
            val ignoringBattery = checkIgnoringBatteryOptimizations()
            val cacheBytes = estimateCleanableCacheBytes()
            val breakdown = computeStorageBreakdown()
            val allTasks = runCatching { app.repository.getAllTasks() }.getOrDefault(emptyList())
            val analytics = DownloadStatsCalculator.computeAnalytics(
                settings = settingsRepository.readCurrentSettings(),
                tasks = allTasks
            )
            val customBlocked = AdBlocker.customBlockedDomainCount()
            val customAllowed = AdBlocker.customExceptionDomainCount()
            val subscribedBlocked = AdBlocker.subscribedBlockedDomainCount()
            val subscribedAllowed = AdBlocker.subscribedAllowedDomainCount()
            deviceState.update {
                it.copy(
                    storageInfo = storage,
                    estimatedCacheBytes = cacheBytes,
                    storageBreakdown = breakdown,
                    downloadAnalytics = analytics,
                    isIgnoringBatteryOptimizations = ignoringBattery,
                    adBlockCustomBlockedCount = customBlocked,
                    adBlockCustomAllowedCount = customAllowed,
                    subscribedBlockedDomainCount = subscribedBlocked,
                    subscribedAllowedDomainCount = subscribedAllowed
                )
            }
        }
    }

    fun setDefaultThreadCount(value: Int) {
        viewModelScope.launch { settingsRepository.setDefaultThreadCount(value) }
    }

    fun setMaxConcurrentDownloads(value: Int) {
        viewModelScope.launch { settingsRepository.setMaxConcurrentDownloads(value) }
    }

    fun setSpeedLimitKBps(value: Int) {
        viewModelScope.launch { settingsRepository.setSpeedLimitKBps(value) }
    }

    fun setMaxRetries(value: Int) {
        viewModelScope.launch { settingsRepository.setMaxRetries(value) }
    }

    fun setConnectTimeoutSec(value: Int) {
        viewModelScope.launch { settingsRepository.setConnectTimeoutSec(value) }
    }

    // =========================================================================
    // Media Extractor (yt-dlp) Management — zero Python spawning
    // =========================================================================

    fun installOrUpdateYtDlp(onMessage: (String) -> Unit) {
        if (ytDlpOpJob?.isActive == true) return
        ytDlpOpJob = viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val result = app.ytDlpInstaller.installOrUpdate(force = false)
            result.fold(
                onSuccess = { version ->
                    onMessage(localizedCtx.getString(R.string.settings_extractor_installed_snackbar, version))
                },
                onFailure = { error ->
                    if (error !is CancellationException) {
                        val reason = error.message?.takeIf { it.isNotBlank() } ?: "Unknown error"
                        onMessage(localizedCtx.getString(R.string.settings_extractor_error_snackbar, reason))
                    }
                }
            )
        }
    }

    fun uninstallYtDlp(onMessage: (String) -> Unit) {
        if (ytDlpOpJob?.isActive == true) return
        ytDlpOpJob = viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            withContext(Dispatchers.IO) {
                app.ytDlpInstaller.uninstall()
                // Clean only yt-dlp temp cache, leaving embedded runtime & everything else intact
                val ytdlpTempDir = File(app.cacheDir, "ytdlp_tmp")
                if (ytdlpTempDir.exists()) {
                    runCatching { ytdlpTempDir.deleteRecursively() }
                }
            }
            onMessage(localizedCtx.getString(R.string.settings_extractor_uninstalled_snackbar))
        }
    }

    fun saveProxyConfig(config: ProxyConfig, onMessage: (String) -> Unit) {
        val localizedCtx = LocaleHelper.localizedContext(app)
        if (config.isEnabled && !config.isValid) {
            val errRes = if (!config.isHostValid) {
                R.string.settings_proxy_error_host
            } else {
                R.string.settings_proxy_error_port
            }
            onMessage(localizedCtx.getString(errRes))
            return
        }
        viewModelScope.launch {
            settingsRepository.setProxyConfig(config)
            deviceState.update { it.copy(proxyTestState = ProxyTestUiState.Idle) }
            val msgRes = if (config.type == ProxyType.NONE) {
                R.string.settings_proxy_disabled
            } else {
                R.string.settings_proxy_saved
            }
            onMessage(localizedCtx.getString(msgRes))
        }
    }

    fun testProxyConnection(config: ProxyConfig) {
        if (config.isEnabled && !config.isValid) {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val errRes = if (!config.isHostValid) {
                R.string.settings_proxy_error_host
            } else {
                R.string.settings_proxy_error_port
            }
            deviceState.update {
                it.copy(proxyTestState = ProxyTestUiState.Failure(localizedCtx.getString(errRes)))
            }
            return
        }

        proxyTestJob?.cancel()
        deviceState.update { it.copy(proxyTestState = ProxyTestUiState.Testing) }
        proxyTestJob = viewModelScope.launch {
            val result = ProxyOkHttpFactory.testProxyConnection(
                baseClient = app.okHttpClient,
                config = config
            )
            deviceState.update {
                it.copy(
                    proxyTestState = when (result) {
                        is ProxyTestResult.Success -> ProxyTestUiState.Success(
                            latencyMs = result.latencyMs,
                            statusCode = result.statusCode
                        )
                        is ProxyTestResult.Failure -> ProxyTestUiState.Failure(result.errorMessage)
                    }
                )
            }
        }
    }

    fun clearProxyTestState() {
        proxyTestJob?.cancel()
        deviceState.update { it.copy(proxyTestState = ProxyTestUiState.Idle) }
    }

    fun saveDohConfig(config: DohConfig, onMessage: (String) -> Unit) {
        val localizedCtx = LocaleHelper.localizedContext(app)
        if (!config.isValid) {
            onMessage(localizedCtx.getString(R.string.settings_doh_error_url))
            return
        }
        viewModelScope.launch {
            settingsRepository.setDohConfig(config)
            app.dohDnsResolver.clearCache()
            val msgRes = if (config.mode == DohMode.OFF) {
                R.string.settings_doh_disabled
            } else {
                R.string.settings_doh_saved
            }
            onMessage(localizedCtx.getString(msgRes))
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setWifiOnly(enabled) }
    }

    fun setAutoResumeOnNetworkRestore(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoResumeOnNetworkRestore(enabled) }
    }

    fun setPauseOnLowBattery(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setPauseOnLowBattery(enabled) }
    }

    fun setAutoCategorizeFolders(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoCategorizeFolders(enabled) }
    }

    fun setAutoOrganizeByFileType(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoOrganizeByFileType(enabled) }
    }

    fun setAutoOrganizeByGroup(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoOrganizeByGroup(enabled) }
    }

    fun setClipboardMonitorEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setClipboardMonitorEnabled(enabled) }
    }

    fun setAdBlockerDefaultEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAdBlockerDefaultEnabled(enabled) }
    }

    fun setBrowserSearchEngine(engine: BrowserSearchEngine, customUrl: String) {
        viewModelScope.launch {
            settingsRepository.setBrowserSearchEngine(engine, customUrl)
        }
    }

    fun setSearchSuggestionsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setSearchSuggestionsEnabled(enabled)
        }
    }

    fun setBrowserToolbarAtBottom(atBottom: Boolean) {
        viewModelScope.launch {
            settingsRepository.setBrowserToolbarAtBottom(atBottom)
        }
    }

    fun clearBrowsingData(
        options: com.sdm.speeddownloadmanager.browser.ClearBrowsingDataOptions,
        onMessage: (String) -> Unit
    ) {
        if (!options.hasAnySelection) return
        viewModelScope.launch {
            com.sdm.speeddownloadmanager.browser.BrowserDataCleaner.clear(
                context = app,
                browserDao = app.database.browserDao(),
                settingsRepository = settingsRepository,
                options = options
            )
            val localizedCtx = LocaleHelper.wrapContext(app)
            onMessage(localizedCtx.getString(R.string.clear_browsing_data_done))
        }
    }

    fun removeAdBlockerWhitelistDomain(domain: String, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            settingsRepository.toggleAdBlockerWhitelistDomain(domain)
            val remaining = settingsRepository.currentSettings.adBlockerWhitelistedDomains - domain
            AdBlocker.updateWhitelistedDomains(remaining)
            onMessage(app.getString(R.string.settings_whitelist_removed, domain))
        }
    }

    fun clearAdBlockerWhitelist(onMessage: (String) -> Unit) {
        viewModelScope.launch {
            settingsRepository.clearAdBlockerWhitelist()
            AdBlocker.updateWhitelistedDomains(emptySet())
            onMessage(app.getString(R.string.settings_whitelist_cleared))
        }
    }

    fun addAdBlockerWhitelistDomain(rawInput: String, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val normalized = settingsRepository.addAdBlockerWhitelistDomain(rawInput)
            if (normalized == null) {
                onMessage(localizedCtx.getString(R.string.settings_adblock_whitelist_invalid))
            } else {
                AdBlocker.updateWhitelistedDomains(
                    settingsRepository.currentSettings.adBlockerWhitelistedDomains + normalized
                )
                onMessage(localizedCtx.getString(R.string.settings_adblock_whitelist_added, normalized))
            }
        }
    }

    fun addAdBlockSubscription(name: String, url: String, onMessage: (String) -> Unit) {
        if (deviceState.value.isAdBlockBusy) return
        deviceState.update { it.copy(isAdBlockBusy = true) }
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val result = app.adBlockFilterManager.addSubscription(name = name, url = url)
            syncAdBlockRuleCounts()
            deviceState.update { it.copy(isAdBlockBusy = false) }
            when (result) {
                is SubscriptionOperationResult.Success -> {
                    onMessage(
                        localizedCtx.getString(
                            R.string.settings_adblock_sub_added,
                            result.subscription.name,
                            result.subscription.ruleCount
                        )
                    )
                }
                is SubscriptionOperationResult.Failure -> {
                    onMessage(
                        localizedCtx.getString(
                            R.string.settings_adblock_sub_failed,
                            result.reason
                        )
                    )
                }
            }
        }
    }

    fun toggleAdBlockSubscription(id: String, enabled: Boolean) {
        viewModelScope.launch {
            app.adBlockFilterManager.setSubscriptionEnabled(id, enabled)
            syncAdBlockRuleCounts()
        }
    }

    fun refreshAdBlockSubscription(id: String, onMessage: (String) -> Unit) {
        if (id in deviceState.value.adBlockBusyListIds || deviceState.value.isAdBlockBusy) return
        deviceState.update { it.copy(adBlockBusyListIds = it.adBlockBusyListIds + id) }
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val result = app.adBlockFilterManager.refreshSubscription(id)
            syncAdBlockRuleCounts()
            deviceState.update { it.copy(adBlockBusyListIds = it.adBlockBusyListIds - id) }
            when (result) {
                is SubscriptionOperationResult.Success -> {
                    onMessage(
                        localizedCtx.getString(
                            R.string.settings_adblock_sub_updated,
                            result.subscription.name,
                            result.subscription.ruleCount
                        )
                    )
                }
                is SubscriptionOperationResult.Failure -> {
                    onMessage(
                        localizedCtx.getString(
                            R.string.settings_adblock_sub_failed,
                            result.reason
                        )
                    )
                }
            }
        }
    }

    fun refreshAllAdBlockSubscriptions(onMessage: (String) -> Unit) {
        if (deviceState.value.isAdBlockBusy) return
        deviceState.update { it.copy(isAdBlockBusy = true) }
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val result = app.adBlockFilterManager.refreshAllSubscriptions()
            syncAdBlockRuleCounts()
            deviceState.update { it.copy(isAdBlockBusy = false) }
            val msg = if (result.failedCount > 0) {
                localizedCtx.getString(
                    R.string.settings_adblock_refresh_all_partial,
                    result.updatedCount,
                    result.failedCount
                )
            } else {
                localizedCtx.getString(
                    R.string.settings_adblock_refresh_all_done,
                    result.updatedCount,
                    result.totalRuleCount
                )
            }
            onMessage(msg)
        }
    }

    fun deleteAdBlockSubscription(id: String, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            app.adBlockFilterManager.deleteSubscription(id)
            syncAdBlockRuleCounts()
            onMessage(localizedCtx.getString(R.string.settings_adblock_sub_deleted))
        }
    }

    fun addAdBlockManualRule(rawInput: String, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val normalized = app.adBlockFilterManager.addManualRule(rawInput)
            syncAdBlockRuleCounts()
            if (normalized == null) {
                onMessage(localizedCtx.getString(R.string.settings_adblock_manual_invalid))
            } else {
                onMessage(localizedCtx.getString(R.string.settings_adblock_manual_added, normalized))
            }
        }
    }

    fun removeAdBlockManualRule(rule: String, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            app.adBlockFilterManager.removeManualRule(rule)
            syncAdBlockRuleCounts()
            onMessage(localizedCtx.getString(R.string.settings_adblock_manual_removed, rule))
        }
    }

    fun setFilterListEnabled(listId: String, enabled: Boolean) {
        viewModelScope.launch {
            app.adBlockFilterRepository.setListEnabled(
                listId = listId,
                enabled = enabled,
                backgroundScope = app.appScope
            )
            syncAdBlockRuleCounts()
        }
    }

    fun updateEnabledFilterLists(onMessage: (String) -> Unit) {
        if (deviceState.value.isFilterListsSyncing) return
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val enabled = settingsRepository.readCurrentSettings().enabledFilterLists
            if (enabled.isEmpty()) {
                onMessage(localizedCtx.getString(R.string.settings_adblock_filter_lists_none_enabled))
                return@launch
            }
            val result = app.adBlockFilterRepository.updateEnabledLists()
            syncAdBlockRuleCounts()
            val formattedDomains = NumberFormat.getIntegerInstance().format(result.totalBlockedDomains)
            val msg = when {
                result.failedListsCount == 0 && result.updatedListsCount > 0 -> {
                    localizedCtx.getString(
                        R.string.settings_adblock_filter_lists_update_success,
                        formattedDomains
                    )
                }
                result.updatedListsCount > 0 && result.failedListsCount > 0 -> {
                    localizedCtx.getString(
                        R.string.settings_adblock_filter_lists_update_partial,
                        result.updatedListsCount,
                        result.failedListsCount
                    )
                }
                else -> {
                    localizedCtx.getString(
                        R.string.settings_adblock_filter_lists_update_failed,
                        result.errorMessage ?: "Network error"
                    )
                }
            }
            onMessage(msg)
        }
    }

    private fun syncAdBlockRuleCounts() {
        deviceState.update {
            it.copy(
                adBlockCustomBlockedCount = AdBlocker.customBlockedDomainCount(),
                adBlockCustomAllowedCount = AdBlocker.customExceptionDomainCount(),
                subscribedBlockedDomainCount = AdBlocker.subscribedBlockedDomainCount(),
                subscribedAllowedDomainCount = AdBlocker.subscribedAllowedDomainCount()
            )
        }
    }

    fun setSoundOnComplete(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSoundOnComplete(enabled) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setAmoledBlack(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAmoledBlack(enabled) }
    }

    fun setUseDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setUseDynamicColor(enabled) }
    }

    fun setAppLanguage(language: AppLanguage) {
        viewModelScope.launch {
            settingsRepository.setAppLanguage(language)
            _languageChangeEvents.tryEmit(language)
        }
    }

    fun setNotifyUpdates(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setNotifyUpdates(enabled)
            if (enabled) {
                runCatching { ensureUpdateNotificationChannel() }
            }
            updateScheduleController.syncSchedule(enabled)
        }
    }

    /**
     * Dual-trigger entry point invoked from MainActivity when the main UI is mounted/resumed:
     * 1. Reads persisted [AppSettings.notifyUpdates] from DataStore so cold start never briefly
     *    schedules work against an unloaded default.
     * 2. Ensures the App Updates notification channel exists and syncs the 24h WorkManager backup.
     * 3. If notification permission is granted and the 12h cooldown has elapsed, performs one
     *    lightweight passive GitHub Releases check on Dispatchers.IO (or flushes an already
     *    discovered update whose notification was previously suppressed).
     */
    fun onMainScreenVisibleSyncAutoUpdates(notifyUpdates: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!autoUpdateSyncMutex.tryLock()) return@launch
            try {
                runSuspendCatching {
                    val settings = settingsRepository.readCurrentSettings()
                    val effectiveNotify = notifyUpdates && settings.notifyUpdates
                    updateScheduleController.syncSchedule(effectiveNotify)
                    if (!effectiveNotify) return@runSuspendCatching

                    runCatching { ensureUpdateNotificationChannel() }

                    val pending = lastAutoDiscoveredUpdate
                    if (pending != null && canPostUpdateNotification()) {
                        if (AutoUpdatePolicy.shouldNotifyVersion(
                                remoteVersion = pending.latestVersion,
                                currentVersion = BuildConfig.VERSION_NAME,
                                lastNotifiedVersion = settings.lastNotifiedVersion
                            ) && postUpdateNotification(pending)
                        ) {
                            val nowMs = System.currentTimeMillis()
                            settingsRepository.setLastAutoUpdateCheckMs(nowMs)
                            settingsRepository.setLastUpdateCheckMs(nowMs)
                            settingsRepository.setLastNotifiedVersion(pending.latestVersion)
                            return@runSuspendCatching
                        }
                    }

                    when (val outcome = autoUpdateCoordinator.runCheck(enforceCooldown = true)) {
                        is AutoUpdateRunOutcome.Notified -> {
                            lastAutoDiscoveredUpdate = outcome.update
                        }
                        is AutoUpdateRunOutcome.NotificationSuppressed -> {
                            lastAutoDiscoveredUpdate = outcome.update
                        }
                        else -> Unit
                    }
                }.onFailure { err ->
                    AppLog.w(TAG, "Passive foreground update check failed", err)
                }
            } finally {
                autoUpdateSyncMutex.unlock()
            }
        }
    }

    /**
     * Invoked immediately when POST_NOTIFICATIONS is newly granted by the user so any pending
     * auto-update check or previously suppressed notification is delivered without waiting 12h.
     */
    fun onNotificationPermissionGranted() {
        onMainScreenVisibleSyncAutoUpdates(notifyUpdates = true)
    }

    fun openAboutFromUpdateNotification() {
        _pendingOpenAboutEvent.value = System.currentTimeMillis()
    }

    fun consumePendingOpenAboutEvent(onMessage: (String) -> Unit) {
        _pendingOpenAboutEvent.value = null
        val cached = lastAutoDiscoveredUpdate
        if (cached != null) {
            deviceState.update {
                it.copy(
                    availableUpdate = cached,
                    updateDownloadState = UpdateDownloadState.Idle
                )
            }
        } else if (deviceState.value.availableUpdate == null) {
            checkForUpdates(onMessage)
        }
    }

    fun checkForUpdates(onMessage: (String) -> Unit) {
        if (deviceState.value.isCheckingUpdate) return
        deviceState.update { it.copy(isCheckingUpdate = true) }

        viewModelScope.launch {
            when (val result = updateChecker.checkLatestRelease()) {
                is UpdateCheckResult.UpToDate -> {
                    settingsRepository.setLastUpdateCheckMs(System.currentTimeMillis())
                    deviceState.update { it.copy(isCheckingUpdate = false, availableUpdate = null) }
                    onMessage(app.getString(R.string.update_up_to_date, result.currentVersion))
                }

                is UpdateCheckResult.UpdateAvailable -> {
                    settingsRepository.setLastUpdateCheckMs(System.currentTimeMillis())
                    deviceState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            availableUpdate = result,
                            updateDownloadState = UpdateDownloadState.Idle
                        )
                    }
                }

                UpdateCheckResult.NotConfigured -> {
                    deviceState.update { it.copy(isCheckingUpdate = false, availableUpdate = null) }
                    onMessage(app.getString(R.string.update_not_configured))
                }

                is UpdateCheckResult.Error -> {
                    deviceState.update { it.copy(isCheckingUpdate = false) }
                    onMessage(app.getString(R.string.update_check_failed))
                }
            }
        }
    }

    fun dismissUpdateDialog(rememberDismissed: Boolean = false) {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        val dismissedVersion = deviceState.value.availableUpdate?.latestVersion
        deviceState.update {
            it.copy(
                availableUpdate = null,
                updateDownloadState = UpdateDownloadState.Idle
            )
        }
        if (rememberDismissed && dismissedVersion != null) {
            viewModelScope.launch {
                settingsRepository.setDismissedUpdateVersion(dismissedVersion)
            }
        }
    }

    fun startUpdateDownloadAndInstall(update: UpdateCheckResult.UpdateAvailable) {
        val apkUrl = update.apkDownloadUrl ?: return
        if (deviceState.value.updateDownloadState is UpdateDownloadState.Downloading) return

        updateDownloadJob?.cancel()
        deviceState.update {
            it.copy(updateDownloadState = UpdateDownloadState.Downloading(0L, -1L))
        }

        val sanitizedVersion = update.latestVersion
            .removePrefix("v")
            .removePrefix("V")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "latest" }

        updateDownloadJob = viewModelScope.launch {
            try {
                val apkFile = withContext(Dispatchers.IO) {
                    ApkInstaller.cleanupStaleApks(app)
                    val targetFile = File(
                        ApkInstaller.getUpdatesDir(app),
                        "SpeedDownloadManager-$sanitizedVersion.apk"
                    )
                    updateChecker.downloadUpdateApk(
                        apkUrl = apkUrl,
                        destinationFile = targetFile,
                        expectedSha256 = update.expectedSha256
                    ) { downloaded, total ->
                        deviceState.update { state ->
                            if (state.updateDownloadState is UpdateDownloadState.Downloading) {
                                state.copy(
                                    updateDownloadState = UpdateDownloadState.Downloading(
                                        downloadedBytes = downloaded,
                                        totalBytes = total
                                    )
                                )
                            } else {
                                state
                            }
                        }
                    }
                }

                if (!apkFile.exists() || apkFile.length() <= 0L) {
                    deviceState.update {
                        it.copy(
                            updateDownloadState = UpdateDownloadState.Failed(
                                app.getString(R.string.update_apk_invalid)
                            )
                        )
                    }
                    return@launch
                }

                triggerApkInstall(apkFile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                AppLog.w(TAG, "Update APK download failed", e)
                val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                deviceState.update {
                    it.copy(
                        updateDownloadState = UpdateDownloadState.Failed(
                            app.getString(R.string.update_download_failed, detail)
                        )
                    )
                }
            }
        }
    }

    fun cancelUpdateDownload(onMessage: (String) -> Unit) {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        deviceState.update { it.copy(updateDownloadState = UpdateDownloadState.Idle) }
        viewModelScope.launch(Dispatchers.IO) {
            ApkInstaller.cleanupStaleApks(app)
        }
        onMessage(app.getString(R.string.update_download_cancelled))
    }

    fun retryInstallDownloadedUpdate() {
        val apkFile = when (val state = deviceState.value.updateDownloadState) {
            is UpdateDownloadState.PermissionRequired -> state.apkFile
            is UpdateDownloadState.ReadyToInstall -> state.apkFile
            else -> return
        }
        triggerApkInstall(apkFile)
    }

    fun onResumeCheckInstallPermission() {
        val state = deviceState.value.updateDownloadState
        if (state is UpdateDownloadState.PermissionRequired &&
            ApkInstaller.canRequestPackageInstalls(app)
        ) {
            triggerApkInstall(state.apkFile)
        }
    }

    private fun triggerApkInstall(apkFile: File) {
        when (ApkInstaller.install(app, apkFile)) {
            ApkInstallResult.Launched -> {
                deviceState.update {
                    it.copy(updateDownloadState = UpdateDownloadState.ReadyToInstall(apkFile))
                }
            }

            ApkInstallResult.PermissionRequired -> {
                deviceState.update {
                    it.copy(updateDownloadState = UpdateDownloadState.PermissionRequired(apkFile))
                }
            }

            ApkInstallResult.InvalidFile -> {
                deviceState.update {
                    it.copy(
                        updateDownloadState = UpdateDownloadState.Failed(
                            app.getString(R.string.update_apk_invalid)
                        )
                    )
                }
            }

            is ApkInstallResult.LaunchFailed -> {
                deviceState.update {
                    it.copy(
                        updateDownloadState = UpdateDownloadState.Failed(
                            app.getString(R.string.update_install_launch_failed)
                        )
                    )
                }
            }
        }
    }

    override fun onCleared() {
        updateDownloadJob?.cancel()
    }

    fun setCustomDownloadFolder(treeUri: Uri, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val result = withContext(Dispatchers.IO) {
                val previousUriString = settingsRepository.currentSettings.customDownloadTreeUri
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                try {
                    app.contentResolver.takePersistableUriPermission(treeUri, flags)
                } catch (e: SecurityException) {
                    AppLog.w(TAG, "Failed to persist SAF tree URI permission: $treeUri", e)
                    return@withContext null
                }

                if (!previousUriString.isNullOrBlank() && previousUriString != treeUri.toString()) {
                    releaseSafPermissionSafely(previousUriString)
                }

                val docName = runCatching { DocumentFile.fromTreeUri(app, treeUri)?.name }.getOrNull()
                val label = FileExporter.extractSafFolderLabel(treeUri.toString(), docName)
                settingsRepository.setCustomDownloadFolder(
                    treeUri = treeUri.toString(),
                    folderLabel = label
                )
                label
            }

            if (result != null) {
                onMessage(localizedCtx.getString(R.string.settings_download_folder_saved, result))
            } else {
                onMessage(localizedCtx.getString(R.string.settings_download_folder_permission_failed))
            }
        }
    }

    fun resetCustomDownloadFolder(onMessage: (String) -> Unit) {
        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            withContext(Dispatchers.IO) {
                val previousUriString = settingsRepository.currentSettings.customDownloadTreeUri
                if (!previousUriString.isNullOrBlank()) {
                    releaseSafPermissionSafely(previousUriString)
                }
                settingsRepository.clearCustomDownloadFolder()
            }
            onMessage(localizedCtx.getString(R.string.settings_download_folder_reset_done))
        }
    }

    fun exportBackupToUri(uri: Uri, onMessage: (String) -> Unit) {
        if (deviceState.value.isBackupBusy) return
        deviceState.update { it.copy(isBackupBusy = true) }

        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val exportResult = withContext(Dispatchers.IO) {
                runCatching {
                    val settings = settingsRepository.currentSettings
                    val bookmarks = app.database.browserDao().getAllBookmarks()
                    val domainRules = app.database.domainRuleDao().getAllRules()
                    val json = BackupManager.serialize(
                        settings = settings,
                        bookmarks = bookmarks,
                        appVersion = BuildConfig.VERSION_NAME,
                        domainRules = domainRules
                    )
                    val outStream = try {
                        app.contentResolver.openOutputStream(uri, "wt")
                    } catch (_: IllegalArgumentException) {
                        app.contentResolver.openOutputStream(uri, "w")
                    } ?: throw IllegalStateException("ContentResolver returned null OutputStream")

                    outStream.use { stream ->
                        stream.write(json.toByteArray(StandardCharsets.UTF_8))
                        stream.flush()
                    }
                    Triple(
                        BackupSettings.EXPORTED_SETTINGS_COUNT,
                        bookmarks.distinctBy { it.url.trim() }.size,
                        domainRules.mapNotNull { com.sdm.speeddownloadmanager.util.DomainRuleMatcher.normalizePattern(it.hostPattern) }.distinct().size
                    )
                }
            }

            deviceState.update { it.copy(isBackupBusy = false) }
            exportResult.fold(
                onSuccess = { (settingsCount, bookmarksCount, rulesCount) ->
                    val message = if (rulesCount > 0) {
                        localizedCtx.getString(
                            R.string.settings_backup_export_success_with_rules,
                            settingsCount,
                            bookmarksCount,
                            rulesCount
                        )
                    } else {
                        localizedCtx.getString(
                            R.string.settings_backup_export_success,
                            settingsCount,
                            bookmarksCount
                        )
                    }
                    onMessage(message)
                },
                onFailure = { error ->
                    AppLog.w(TAG, "Backup export failed", error)
                    onMessage(localizedCtx.getString(R.string.settings_backup_export_failed))
                }
            )
        }
    }

    fun inspectBackupFromUri(uri: Uri, onMessage: (String) -> Unit) {
        if (deviceState.value.isBackupBusy) return
        deviceState.update { it.copy(isBackupBusy = true) }

        viewModelScope.launch {
            val localizedCtx = LocaleHelper.localizedContext(app)
            val rawJsonResult = withContext(Dispatchers.IO) {
                runCatching { readUtf8TextWithLimit(uri) }
            }

            val rawJson = rawJsonResult.getOrNull()
            if (rawJson == null) {
                AppLog.w(TAG, "Backup read failed", rawJsonResult.exceptionOrNull())
                deviceState.update { it.copy(isBackupBusy = false) }
                onMessage(localizedCtx.getString(R.string.settings_backup_read_failed))
                return@launch
            }

            val parseResult = withContext(Dispatchers.IO) {
                BackupManager.parse(rawJson)
            }

            deviceState.update { it.copy(isBackupBusy = false) }
            when (parseResult) {
                is BackupParseResult.Success -> {
                    deviceState.update { it.copy(pendingRestorePayload = parseResult.payload) }
                }

                is BackupParseResult.UnsupportedVersion -> {
                    onMessage(
                        localizedCtx.getString(
                            R.string.settings_backup_unsupported_version,
                            parseResult.foundVersion,
                            parseResult.maxSupportedVersion
                        )
                    )
                }

                is BackupParseResult.InvalidFormat -> {
                    AppLog.w(TAG, "Rejected invalid backup file: ${parseResult.reason}")
                    onMessage(localizedCtx.getString(R.string.settings_backup_invalid_format))
                }
            }
        }
    }

    fun dismissPendingRestore() {
        deviceState.update { it.copy(pendingRestorePayload = null) }
    }

    fun confirmPendingRestore(onMessage: (String) -> Unit) {
        val payload = deviceState.value.pendingRestorePayload ?: return
        if (deviceState.value.isBackupBusy) return
        deviceState.update {
            it.copy(
                pendingRestorePayload = null,
                isBackupBusy = true
            )
        }

        viewModelScope.launch {
            val prevLanguage = settingsRepository.readCurrentSettings().appLanguage
            val restoreResult = withContext(Dispatchers.IO) {
                runSuspendCatching {
                    BackupManager.restoreToStorage(
                        payload = payload,
                        settingsRepository = settingsRepository,
                        browserDao = app.database.browserDao(),
                        domainRuleDao = app.database.domainRuleDao()
                    ).also {
                        runSuspendCatching { app.adBlockFilterManager.reloadFromStorage() }
                        runSuspendCatching { app.adBlockFilterRepository.loadCachedListsIntoAdBlocker() }
                    }
                }
            }
            syncAdBlockRuleCounts()

            if (restoreResult.isSuccess && payload.settings.appLanguage != prevLanguage) {
                _languageChangeEvents.tryEmit(payload.settings.appLanguage)
            }

            deviceState.update { it.copy(isBackupBusy = false) }
            val localizedCtx = LocaleHelper.localizedContext(app)
            restoreResult.fold(
                onSuccess = { summary ->
                    val message = when {
                        summary.restoredDomainRulesCount > 0 && summary.skippedBookmarksCount > 0 ->
                            localizedCtx.getString(
                                R.string.settings_backup_restore_success_with_rules,
                                summary.restoredSettingsCount,
                                summary.insertedBookmarksCount,
                                summary.skippedBookmarksCount,
                                summary.restoredDomainRulesCount
                            )
                        summary.restoredDomainRulesCount > 0 ->
                            localizedCtx.getString(
                                R.string.settings_backup_restore_success_no_dups_with_rules,
                                summary.restoredSettingsCount,
                                summary.insertedBookmarksCount,
                                summary.restoredDomainRulesCount
                            )
                        summary.skippedBookmarksCount > 0 ->
                            localizedCtx.getString(
                                R.string.settings_backup_restore_success,
                                summary.restoredSettingsCount,
                                summary.insertedBookmarksCount,
                                summary.skippedBookmarksCount
                            )
                        else ->
                            localizedCtx.getString(
                                R.string.settings_backup_restore_success_no_dups,
                                summary.restoredSettingsCount,
                                summary.insertedBookmarksCount
                            )
                    }
                    onMessage(message)
                },
                onFailure = { error ->
                    AppLog.w(TAG, "Backup restore failed", error)
                    onMessage(localizedCtx.getString(R.string.settings_backup_restore_failed))
                }
            )
        }
    }

    private fun releaseSafPermissionSafely(uriString: String) {
        val uri = runCatching { uriString.toUri() }.getOrNull() ?: return
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            val hasPersisted = app.contentResolver.persistedUriPermissions.any { it.uri == uri }
            if (hasPersisted) {
                app.contentResolver.releasePersistableUriPermission(uri, flags)
            }
        }.onFailure { error ->
            AppLog.w(TAG, "Unable to release SAF URI permission for $uri", error)
        }
    }

    private fun readUtf8TextWithLimit(uri: Uri): String {
        val inputStream = app.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("ContentResolver returned null InputStream")
        inputStream.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var totalRead = 0
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                totalRead += read
                if (totalRead > MAX_BACKUP_FILE_BYTES) {
                    throw IllegalArgumentException("Backup file exceeds maximum supported size")
                }
                output.write(buffer, 0, read)
            }
            return output.toString(StandardCharsets.UTF_8.name())
        }
    }

    fun resetToDefaults(onComplete: (String) -> Unit) {
        viewModelScope.launch {
            val current = settingsRepository.readCurrentSettings()
            val prevLanguage = current.appLanguage
            val prevTreeUri = current.customDownloadTreeUri
            if (!prevTreeUri.isNullOrBlank()) {
                withContext(Dispatchers.IO) {
                    releaseSafPermissionSafely(prevTreeUri)
                }
            }
            settingsRepository.resetToDefaults()
            runSuspendCatching { app.adBlockFilterManager.clearCachedLists() }
            runSuspendCatching { app.adBlockFilterRepository.clearCachedLists() }
            AdBlocker.updateWhitelistedDomains(emptySet())
            syncAdBlockRuleCounts()
            if (prevLanguage != AppLanguage.SYSTEM) {
                _languageChangeEvents.tryEmit(AppLanguage.SYSTEM)
            }
            onComplete(app.getString(R.string.settings_reset_done))
        }
    }

    fun cleanOrphanTempAndBrowserCache(onComplete: (String) -> Unit) {
        if (deviceState.value.isCleaningCache) return
        deviceState.update { it.copy(isCleaningCache = true) }

        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                app.startupRecoveryJob.join()
                val orphanFreedBytes = cleanOrphanTempFiles()
                val webCacheFreedBytes = cleanWebViewCacheDirs()
                val cacheDirExtraFreed = cleanAppTempCacheDir()
                val totalFreed = orphanFreedBytes + cacheDirExtraFreed + webCacheFreedBytes
                val updatedStorage = readInternalStorageInfo()
                val remainingCache = estimateCleanableCacheBytes()
                Triple(totalFreed, updatedStorage, remainingCache)
            }

            val (totalFreed, updatedStorage, remainingCache) = result
            val summary = if (totalFreed > 0L) {
                app.getString(R.string.settings_clean_result_freed, FormatUtils.formatBytes(totalFreed))
            } else {
                app.getString(R.string.settings_clean_result_empty)
            }

            deviceState.update {
                it.copy(
                    isCleaningCache = false,
                    storageInfo = updatedStorage,
                    estimatedCacheBytes = remainingCache,
                    lastCleanupSummary = summary
                )
            }
            onComplete(summary)
        }
    }

    private fun cleanWebViewCacheDirs(): Long {
        val cacheRoot = app.cacheDir ?: return 0L
        val webViewDirs = listOf(
            File(cacheRoot, "WebView"),
            File(cacheRoot, "org.chromium.android_webview"),
            File(cacheRoot, "http_cache")
        )
        var freed = 0L
        for (dir in webViewDirs) {
            if (!dir.exists()) continue
            val before = calculateRecursiveSize(dir)
            val entries = dir.listFiles().orEmpty()
            for (entry in entries) {
                runCatching {
                    if (entry.isDirectory) entry.deleteRecursively() else entry.delete()
                }
            }
            val after = calculateRecursiveSize(dir)
            freed += (before - after).coerceAtLeast(0L)
        }
        return freed
    }

    private suspend fun estimateCleanableCacheBytes(): Long {
        val orphanBytes = estimateOrphanTempBytes()
        val webCacheBytes = estimateWebViewCacheSize()
        val externalCacheBytes = app.externalCacheDir?.let { calculateRecursiveSize(it) } ?: 0L
        return orphanBytes + webCacheBytes + externalCacheBytes
    }

    private suspend fun estimateOrphanTempBytes(): Long {
        val tasks = app.repository.getAllTasks()
        val knownTaskIds = tasks.map { it.id }.toSet()
        val knownCanonicalPaths = tasks
            .mapNotNull { task ->
                task.tempFilePath.takeIf { it.isNotBlank() }?.let { path ->
                    runCatching { File(path).canonicalPath }.getOrNull()
                }
            }
            .toSet()

        val tempDir = app.fileExporter.getTempDownloadsDir(app)
        val entries = tempDir.listFiles() ?: return 0L

        var total = 0L
        for (entry in entries) {
            val canonical = runCatching { entry.canonicalPath }.getOrNull()
            if (canonical != null && canonical in knownCanonicalPaths) continue

            val hlsMatch = HLS_DIR_REGEX.matchEntire(entry.name)
            if (hlsMatch != null) {
                val id = hlsMatch.groupValues[1].toLongOrNull()
                if (id != null && id in knownTaskIds) continue
            }

            val partTaskId = extractTaskIdFromStagingEntry(entry.name)
            if (partTaskId != null && partTaskId in knownTaskIds) continue
            total += calculateRecursiveSize(entry)
        }
        return total
    }

    private suspend fun cleanOrphanTempFiles(): Long {
        val tasks = app.repository.getAllTasks()
        val knownTaskIds = tasks.map { it.id }.toSet()
        val knownCanonicalPaths = tasks
            .mapNotNull { task ->
                task.tempFilePath.takeIf { it.isNotBlank() }?.let { path ->
                    runCatching { File(path).canonicalPath }.getOrNull()
                }
            }
            .toSet()

        val tempDir = app.fileExporter.getTempDownloadsDir(app)
        val entries = tempDir.listFiles() ?: return 0L

        var freedBytes = 0L
        for (entry in entries) {
            val canonical = runCatching { entry.canonicalPath }.getOrNull()
            if (canonical != null && canonical in knownCanonicalPaths) {
                continue
            }

            val hlsMatch = HLS_DIR_REGEX.matchEntire(entry.name)
            if (hlsMatch != null) {
                val id = hlsMatch.groupValues[1].toLongOrNull()
                if (id != null && id in knownTaskIds) continue
            }

            val partTaskId = extractTaskIdFromStagingEntry(entry.name)
            if (partTaskId != null && partTaskId in knownTaskIds) continue

            val size = calculateRecursiveSize(entry)
            val deleted = runCatching {
                if (entry.isDirectory) entry.deleteRecursively() else entry.delete()
            }.getOrDefault(false)

            if (deleted) {
                freedBytes += size
                AppLog.d(TAG, "Removed orphan temp artifact: ${entry.name} ($size B)")
            }
        }
        return freedBytes
    }

    private fun estimateWebViewCacheSize(): Long {
        var total = 0L
        val cacheRoot = app.cacheDir ?: return 0L
        val webViewDirs = listOf(
            File(cacheRoot, "WebView"),
            File(cacheRoot, "org.chromium.android_webview"),
            File(cacheRoot, "http_cache")
        )
        for (dir in webViewDirs) {
            if (dir.exists()) {
                total += calculateRecursiveSize(dir)
            }
        }
        return total
    }

    private fun cleanAppTempCacheDir(): Long {
        val externalCache = app.externalCacheDir ?: return 0L
        val entries = externalCache.listFiles() ?: return 0L
        var freed = 0L
        for (entry in entries) {
            val size = calculateRecursiveSize(entry)
            val deleted = runCatching {
                if (entry.isDirectory) entry.deleteRecursively() else entry.delete()
            }.getOrDefault(false)
            if (deleted) {
                freed += size
            }
        }
        return freed
    }

    private fun calculateRecursiveSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { calculateRecursiveSize(it) } ?: 0L
    }

    private fun readInternalStorageInfo(): StorageInfo {
        return runCatching {
            val targetDir = app.getExternalFilesDir(null) ?: Environment.getDataDirectory()
            val statFs = StatFs(targetDir.path)
            StorageInfo(
                availableBytes = statFs.availableBytes,
                totalBytes = statFs.totalBytes
            )
        }.getOrElse { StorageInfo() }
    }

    private fun checkIgnoringBatteryOptimizations(): Boolean {
        return runCatching {
            val pm = app.getSystemService(PowerManager::class.java)
            pm?.isIgnoringBatteryOptimizations(app.packageName) ?: false
        }.getOrDefault(false)
    }

    fun setUniversalBrowserCookieSync(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setUniversalBrowserCookieSync(enabled)
        }
    }

    fun setScheduledSpeedProfile(
        enabled: Boolean,
        limitKBps: Int,
        startMinute: Int,
        endMinute: Int
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setScheduledSpeedProfile(
                enabled = enabled,
                limitKBps = limitKBps,
                startMinute = startMinute,
                endMinute = endMinute
            )
        }
    }

    fun refreshImportedCookieStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val status = app.extractorCookieManager.getImportedStatus()
            deviceState.update { it.copy(importedCookieStatus = status) }
        }
    }

    fun importCookiesTxt(uri: Uri, onMessage: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val raw = runCatching {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = input.read(chunk)
                        if (read <= 0) break
                        total += read
                        if (total > com.sdm.speeddownloadmanager.engine.extractor.ExtractorCookieManager.MAX_IMPORT_BYTES) {
                            throw IllegalArgumentException("File exceeds 2 MB limit")
                        }
                        buffer.write(chunk, 0, read)
                    }
                    buffer.toString(StandardCharsets.UTF_8.name())
                }.orEmpty()
            }.getOrElse { err ->
                withContext(Dispatchers.Main) {
                    onMessage(app.getString(R.string.msg_cookies_txt_invalid, err.message ?: "Read failed"))
                }
                return@launch
            }
            val result = app.extractorCookieManager.importNetscapeCookies(raw)
            val updatedStatus = app.extractorCookieManager.getImportedStatus()
            deviceState.update { it.copy(importedCookieStatus = updatedStatus) }
            withContext(Dispatchers.Main) {
                if (result.isValid) {
                    onMessage(
                        app.getString(
                            R.string.msg_cookies_txt_imported,
                            result.cookieCount,
                            result.domainCount
                        )
                    )
                } else {
                    onMessage(
                        app.getString(
                            R.string.msg_cookies_txt_invalid,
                            result.errorReason ?: "Invalid format"
                        )
                    )
                }
            }
        }
    }

    fun clearImportedCookies(onMessage: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            app.extractorCookieManager.clearImportedCookies()
            deviceState.update { it.copy(importedCookieStatus = ImportedCookieStatus()) }
            withContext(Dispatchers.Main) {
                onMessage(app.getString(R.string.msg_cookies_txt_cleared))
            }
        }
    }

    fun saveDomainRule(rule: DomainRuleEntity, onMessage: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val normalized = com.sdm.speeddownloadmanager.util.DomainRuleMatcher.normalizePattern(rule.hostPattern)
            if (normalized == null) {
                withContext(Dispatchers.Main) {
                    onMessage(app.getString(R.string.msg_domain_rule_invalid_host))
                }
                return@launch
            }
            runSuspendCatching {
                app.repository.upsertDomainRule(rule.copy(hostPattern = normalized))
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    onMessage(app.getString(R.string.msg_domain_rule_saved, normalized))
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    onMessage(err.message ?: app.getString(R.string.msg_domain_rule_invalid_host))
                }
            }
        }
    }

    fun setDomainRuleEnabled(ruleId: Long, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.setDomainRuleEnabled(ruleId, enabled)
        }
    }

    fun deleteDomainRule(ruleId: Long, onMessage: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.deleteDomainRule(ruleId)
            withContext(Dispatchers.Main) {
                onMessage(app.getString(R.string.msg_domain_rule_deleted))
            }
        }
    }

    fun resetDownloadStats(onMessage: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.resetDownloadStats()
            refreshSystemInfo()
            withContext(Dispatchers.Main) {
                onMessage(app.getString(R.string.msg_stats_reset))
            }
        }
    }

    fun exportDownloadQueueToUri(uri: Uri, onMessage: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val tasks = runCatching { app.repository.getAllTasks() }.getOrDefault(emptyList())
            val exportable = tasks.filter { com.sdm.speeddownloadmanager.ui.FormatUtils.isValidHttpUrl(it.url) }
            if (exportable.isEmpty()) {
                withContext(Dispatchers.Main) {
                    onMessage(app.getString(R.string.msg_queue_export_empty))
                }
                return@launch
            }
            val payload = QueueExportImportManager.exportToJson(
                tasks = exportable,
                appVersion = BuildConfig.VERSION_NAME
            )
            val result = runSuspendCatching {
                app.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(payload.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                } ?: throw IllegalStateException("Cannot open output stream")
            }
            withContext(Dispatchers.Main) {
                result.fold(
                    onSuccess = {
                        onMessage(app.getString(R.string.msg_queue_exported, exportable.size))
                    },
                    onFailure = { err ->
                        onMessage(err.message ?: app.getString(R.string.settings_backup_picker_error))
                    }
                )
            }
        }
    }

    fun importDownloadQueueFromUri(uri: Uri, onMessage: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val raw = runCatching {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = input.read(chunk)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_BACKUP_FILE_BYTES) {
                            throw IllegalArgumentException("Queue file too large")
                        }
                        buffer.write(chunk, 0, read)
                    }
                    buffer.toString(StandardCharsets.UTF_8.name())
                }.orEmpty()
            }.getOrDefault("")
            val parsed = QueueExportImportManager.importFromTextOrJson(raw)
            if (parsed.entries.isEmpty()) {
                withContext(Dispatchers.Main) {
                    onMessage(app.getString(R.string.msg_queue_import_empty))
                }
                return@launch
            }
            val defaultThreads = settingsRepository.readCurrentSettings().defaultThreadCount
            var inserted = 0
            for (entry in parsed.entries) {
                runCatching {
                    app.repository.createTask(
                        url = entry.url,
                        customFileName = entry.fileName.takeIf { it.isNotBlank() },
                        threadCount = defaultThreads,
                        targetSubdir = entry.targetSubdir.takeIf { it.isNotBlank() },
                        groupTitle = entry.groupTitle.takeIf { it.isNotBlank() },
                        priority = entry.priority,
                        speedLimitKbps = entry.speedLimitKbps
                    )
                    inserted++
                }
            }
            if (inserted > 0) {
                com.sdm.speeddownloadmanager.service.DownloadForegroundService.dispatchQueue(app)
            }
            refreshSystemInfo()
            withContext(Dispatchers.Main) {
                onMessage(app.getString(R.string.msg_queue_imported, inserted))
            }
        }
    }

    private suspend fun computeStorageBreakdown(): StorageBreakdown {
        val allTasks = runCatching { app.repository.getAllTasks() }.getOrDefault(emptyList())
        val completedBytes = allTasks
            .filter { it.status == com.sdm.speeddownloadmanager.engine.DownloadStatus.COMPLETED }
            .sumOf { maxOf(it.totalBytes.coerceAtLeast(0L), it.downloadedBytes.coerceAtLeast(0L)) }

        val activeTaskIds = allTasks
            .filter { it.status != com.sdm.speeddownloadmanager.engine.DownloadStatus.COMPLETED }
            .mapTo(HashSet()) { it.id }

        var activeTempBytes = 0L
        var orphanTempBytes = 0L
        val tempDir = app.fileExporter.getTempDownloadsDir(app)
        if (tempDir.exists() && tempDir.isDirectory) {
            tempDir.listFiles()?.forEach { entry ->
                val size = calculateRecursiveSize(entry)
                val ownerId = extractTaskIdFromStagingEntry(entry.name)
                    ?: HLS_DIR_REGEX.matchEntire(entry.name)?.groupValues?.getOrNull(1)?.toLongOrNull()
                if (ownerId != null && ownerId in activeTaskIds) {
                    activeTempBytes += size
                } else {
                    orphanTempBytes += size
                }
            }
        }

        val browserCacheBytes = run {
            val cacheRoot = app.cacheDir
            if (cacheRoot == null) {
                0L
            } else {
                listOf(
                    File(cacheRoot, "WebView"),
                    File(cacheRoot, "org.chromium.android_webview"),
                    File(cacheRoot, "http_cache")
                ).sumOf { dir -> if (dir.exists()) calculateRecursiveSize(dir) else 0L }
            }
        }
        val extractorCacheDir = File(app.cacheDir, com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor.COOKIE_CACHE_SUBDIR)
        val extractorCacheBytes = if (extractorCacheDir.exists()) calculateRecursiveSize(extractorCacheDir) else 0L

        return StorageBreakdown(
            completedDownloadsBytes = completedBytes,
            activePartialTempBytes = activeTempBytes,
            orphanTempBytes = orphanTempBytes,
            browserCacheBytes = browserCacheBytes,
            extractorCacheBytes = extractorCacheBytes
        )
    }

    companion object {
        private const val TAG = "SDM_SETTINGS"
        private const val MAX_BACKUP_FILE_BYTES = 5 * 1024 * 1024
        private val HLS_DIR_REGEX = Regex("^(?:hls|dash)_task_(\\d+)$")
        private val PART_FILE_REGEX = Regex("^task_(\\d+)_.*\\.part$")
        private val SDM_STAGING_REGEX = Regex("^(\\d+)\\.sdm\\.part$")
        private val LEGACY_CHUNK_PART_REGEX = Regex("^(?:task_)?(\\d+)(?:_.*)?\\.part_\\d+$")

        private fun extractTaskIdFromStagingEntry(name: String): Long? {
            PART_FILE_REGEX.matchEntire(name)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            SDM_STAGING_REGEX.matchEntire(name)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            LEGACY_CHUNK_PART_REGEX.matchEntire(name)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            return null
        }
    }
}
