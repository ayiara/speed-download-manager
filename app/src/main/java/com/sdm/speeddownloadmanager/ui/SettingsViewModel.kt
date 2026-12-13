package com.sdm.speeddownloadmanager.ui

import android.app.Activity
import android.app.Application
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.webkit.WebView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.data.settings.AppLanguage
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.AppThemeMode
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.LocaleHelper
import com.sdm.speeddownloadmanager.util.UpdateCheckResult
import com.sdm.speeddownloadmanager.util.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val storageInfo: StorageInfo = StorageInfo(),
    val estimatedCacheBytes: Long = 0L,
    val isIgnoringBatteryOptimizations: Boolean = false,
    val isCleaningCache: Boolean = false,
    val lastCleanupSummary: String? = null,
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: UpdateCheckResult.UpdateAvailable? = null
)

private data class SettingsDeviceState(
    val storageInfo: StorageInfo = StorageInfo(),
    val estimatedCacheBytes: Long = 0L,
    val isIgnoringBatteryOptimizations: Boolean = false,
    val isCleaningCache: Boolean = false,
    val lastCleanupSummary: String? = null,
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: UpdateCheckResult.UpdateAvailable? = null
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val app: SpeedDownloadApp = application as SpeedDownloadApp
    private val settingsRepository = app.settingsRepository
    private val updateChecker = UpdateChecker(app.okHttpClient)
    private val deviceState = MutableStateFlow(SettingsDeviceState())

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settingsFlow,
        deviceState
    ) { settings, device ->
        SettingsUiState(
            settings = settings,
            storageInfo = device.storageInfo,
            estimatedCacheBytes = device.estimatedCacheBytes,
            isIgnoringBatteryOptimizations = device.isIgnoringBatteryOptimizations,
            isCleaningCache = device.isCleaningCache,
            lastCleanupSummary = device.lastCleanupSummary,
            isCheckingUpdate = device.isCheckingUpdate,
            availableUpdate = device.availableUpdate
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsUiState(settings = settingsRepository.currentSettings)
    )

    init {
        refreshSystemInfo()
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
            deviceState.update {
                it.copy(
                    storageInfo = storage,
                    estimatedCacheBytes = cacheBytes,
                    isIgnoringBatteryOptimizations = ignoringBattery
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

    fun setClipboardMonitorEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setClipboardMonitorEnabled(enabled) }
    }

    fun setAdBlockerDefaultEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAdBlockerDefaultEnabled(enabled) }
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

    fun setSoundOnComplete(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSoundOnComplete(enabled) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setUseDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setUseDynamicColor(enabled) }
    }

    fun setAppLanguage(language: AppLanguage, activity: Activity?) {
        viewModelScope.launch {
            settingsRepository.setAppLanguage(language)
            withContext(Dispatchers.Main) {
                LocaleHelper.applyLanguage(app, language, activity)
            }
        }
    }

    fun setNotifyUpdates(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotifyUpdates(enabled) }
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
                            availableUpdate = result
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
        val dismissedVersion = deviceState.value.availableUpdate?.latestVersion
        deviceState.update { it.copy(availableUpdate = null) }
        if (rememberDismissed && dismissedVersion != null) {
            viewModelScope.launch {
                settingsRepository.setDismissedUpdateVersion(dismissedVersion)
            }
        }
    }

    fun formatUpdateQueuedMessage(versionTag: String): String {
        return app.getString(R.string.update_apk_queued, versionTag)
    }

    fun resetToDefaults(activity: Activity?, onComplete: (String) -> Unit) {
        viewModelScope.launch {
            val prevLanguage = settingsRepository.currentSettings.appLanguage
            settingsRepository.resetToDefaults()
            if (prevLanguage != AppLanguage.SYSTEM) {
                withContext(Dispatchers.Main) {
                    LocaleHelper.applyLanguage(app, AppLanguage.SYSTEM, activity)
                }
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
                val webCacheBeforeBytes = estimateWebViewCacheSize()
                val clearedWebCache = withContext(Dispatchers.Main) {
                    runCatching {
                        val tempWebView = WebView(app).apply {
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            @Suppress("DEPRECATION")
                            settings.allowFileAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            settings.allowUniversalAccessFromFileURLs = false
                        }
                        tempWebView.clearCache(true)
                        tempWebView.destroy()
                        true
                    }.getOrDefault(false)
                }
                val cacheDirExtraFreed = cleanAppTempCacheDir()
                val totalFreed = orphanFreedBytes + cacheDirExtraFreed +
                    if (clearedWebCache) webCacheBeforeBytes else 0L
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

            val partMatch = PART_FILE_REGEX.matchEntire(entry.name)
            if (partMatch != null) {
                val id = partMatch.groupValues[1].toLongOrNull()
                if (id != null && id in knownTaskIds) continue
            }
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

            val partMatch = PART_FILE_REGEX.matchEntire(entry.name)
            if (partMatch != null) {
                val id = partMatch.groupValues[1].toLongOrNull()
                if (id != null && id in knownTaskIds) continue
            }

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

    companion object {
        private const val TAG = "SDM_SETTINGS"
        private val HLS_DIR_REGEX = Regex("^hls_task_(\\d+)$")
        private val PART_FILE_REGEX = Regex("^task_(\\d+)_.*\\.part$")
    }
}
