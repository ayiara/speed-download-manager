package com.sdm.speeddownloadmanager.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.browser.PerSiteBrowserPolicy
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockFilterListCatalog
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockRuleParser
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockSubscription
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockSubscriptionCodec
import com.sdm.speeddownloadmanager.browser.adblock.FilterListMetaCodec
import com.sdm.speeddownloadmanager.browser.adblock.FilterListMetadata
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.BackupSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.IOException

private const val SETTINGS_DATASTORE_NAME = "sdm_app_settings"

private object SettingsDataStoreHolder {
    private val lock = Any()

    @Volatile
    private var currentPath: String? = null

    @Volatile
    private var currentStore: DataStore<Preferences>? = null

    private var currentScope: CoroutineScope? = null

    fun getOrCreate(context: Context): DataStore<Preferences> {
        val appContext = context.applicationContext
        val targetFile = appContext.preferencesDataStoreFile(SETTINGS_DATASTORE_NAME)
        val targetPath = targetFile.absolutePath
        val existing = currentStore
        if (existing != null && currentPath == targetPath) {
            return existing
        }
        return synchronized(lock) {
            val again = currentStore
            if (again != null && currentPath == targetPath) {
                again
            } else {
                currentScope?.cancel()
                targetFile.parentFile?.mkdirs()
                val newScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
                PreferenceDataStoreFactory.create(
                    scope = newScope,
                    produceFile = { targetFile }
                ).also { created ->
                    currentScope = newScope
                    currentStore = created
                    currentPath = targetPath
                }
            }
        }
    }
}

enum class AppThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

enum class AppLanguage {
    SYSTEM,
    ENGLISH,
    INDONESIAN
}

data class AppSettings(
    val defaultThreadCount: Int = DEFAULT_THREAD_COUNT,
    val maxConcurrentDownloads: Int = DEFAULT_MAX_CONCURRENT,
    val speedLimitKBps: Int = DEFAULT_SPEED_LIMIT_KBPS,
    val maxRetries: Int = DEFAULT_MAX_RETRIES,
    val connectTimeoutSec: Int = DEFAULT_CONNECT_TIMEOUT_SEC,
    val wifiOnly: Boolean = false,
    val autoResumeOnNetworkRestore: Boolean = true,
    val pauseOnLowBattery: Boolean = false,
    val autoCategorizeFolders: Boolean = true,
    val autoOrganizeByFileType: Boolean = false,
    val autoOrganizeByGroup: Boolean = false,
    val clipboardMonitorEnabled: Boolean = true,
    val adBlockerDefaultEnabled: Boolean = true,
    val adBlockerWhitelistedDomains: Set<String> = emptySet(),
    val adBlockerManualRules: List<String> = emptyList(),
    val adBlockerSubscriptions: List<AdBlockSubscription> = emptyList(),
    val enabledFilterLists: Set<String> = AdBlockFilterListCatalog.DEFAULT_ENABLED_IDS,
    val filterListMetadata: Map<String, FilterListMetadata> = emptyMap(),
    val webDarkModeEnabled: Boolean = false,
    val soundOnComplete: Boolean = true,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val amoledBlack: Boolean = false,
    val useDynamicColor: Boolean = false,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val notifyUpdates: Boolean = true,
    val lastUpdateCheckMs: Long = 0L,
    val lastAutoUpdateCheckMs: Long = 0L,
    val lastNotifiedVersion: String? = null,
    val dismissedUpdateVersion: String? = null,
    val customDownloadTreeUri: String? = null,
    val customDownloadFolderLabel: String? = null,
    val proxyType: ProxyType = ProxyType.NONE,
    val proxyHost: String = "",
    val proxyPort: Int = 0,
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    val dohMode: DohMode = DohMode.OFF,
    val customDohUrl: String = "",
    val universalBrowserCookieSync: Boolean = false,
    val scheduledSpeedLimitEnabled: Boolean = false,
    val scheduledSpeedLimitKBps: Int = 0,
    val scheduledSpeedStartMinute: Int = DEFAULT_SCHEDULED_SPEED_START_MINUTE,
    val scheduledSpeedEndMinute: Int = DEFAULT_SCHEDULED_SPEED_END_MINUTE,
    val browserSearchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    val customSearchEngineUrl: String = "",
    val desktopModeDomains: Set<String> = emptySet(),
    val jsDisabledDomains: Set<String> = emptySet(),
    val searchSuggestionsEnabled: Boolean = true,
    val browserToolbarAtBottom: Boolean = false,
    val browserTextZoomPercent: Int = DEFAULT_BROWSER_TEXT_ZOOM,
    val statsTotalBytesDownloaded: Long = 0L,
    val statsWifiBytesDownloaded: Long = 0L,
    val statsCellularBytesDownloaded: Long = 0L,
    val statsCompletedCount: Int = 0
) {
    /** Alias for [autoCategorizeFolders] matching v1.1.0 preference naming. */
    val autoCategorizeEnabled: Boolean
        get() = autoCategorizeFolders

    val proxyConfig: ProxyConfig
        get() = ProxyConfig(
            type = proxyType,
            host = proxyHost,
            port = proxyPort,
            username = proxyUsername,
            password = proxyPassword
        )

    val dohConfig: DohConfig
        get() = DohConfig(
            mode = dohMode,
            customUrl = customDohUrl
        )

    companion object {
        const val MIN_THREADS = 1
        const val MAX_THREADS = 16
        const val DEFAULT_THREAD_COUNT = 4

        const val MIN_CONCURRENT = 1
        const val MAX_CONCURRENT = 5
        const val DEFAULT_MAX_CONCURRENT = 2

        const val DEFAULT_SPEED_LIMIT_KBPS = 0
        const val MAX_SPEED_LIMIT_KBPS = 102_400 // 100 MB/s

        const val MIN_RETRIES = 1
        const val MAX_RETRIES = 10
        const val DEFAULT_MAX_RETRIES = 3

        const val MIN_CONNECT_TIMEOUT_SEC = 10
        const val MAX_CONNECT_TIMEOUT_SEC = 60
        const val DEFAULT_CONNECT_TIMEOUT_SEC = 20

        const val DEFAULT_SCHEDULED_SPEED_START_MINUTE = 8 * 60   // 08:00
        const val DEFAULT_SCHEDULED_SPEED_END_MINUTE = 23 * 60    // 23:00

        const val MIN_BROWSER_TEXT_ZOOM = 75
        const val MAX_BROWSER_TEXT_ZOOM = 200
        const val DEFAULT_BROWSER_TEXT_ZOOM = 100
        const val BROWSER_TEXT_ZOOM_STEP = 5
    }
}

class SettingsRepository(context: Context) {

    private val dataStore: DataStore<Preferences> = SettingsDataStoreHolder.getOrCreate(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isLoaded = java.util.concurrent.atomic.AtomicBoolean(false)
    val isLoaded: Boolean
        get() = _isLoaded.get()

    private val safePreferencesFlow = dataStore.data.catch { exception ->
        if (exception is IOException) {
            AppLog.w(TAG, "Gagal membaca DataStore preferensi, menggunakan nilai default", exception)
            emit(emptyPreferences())
        } else {
            throw exception
        }
    }

    val settingsFlow: StateFlow<AppSettings> = safePreferencesFlow
        .map { prefs ->
            prefs.toAppSettings().also { _isLoaded.set(true) }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = AppSettings()
        )

    val scheduledStartTimeMs: StateFlow<Long?> = safePreferencesFlow
        .map { prefs -> prefs[KEY_SCHEDULED_START_TIME_MS]?.takeIf { it > 0L } }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = null
        )

    val currentSettings: AppSettings
        get() = settingsFlow.value

    /**
     * Reads the latest persisted [AppSettings] directly from DataStore, guaranteeing visibility of
     * all preceding `dataStore.edit` mutations without waiting for [settingsFlow] propagation.
     */
    suspend fun readCurrentSettings(): AppSettings =
        safePreferencesFlow.first().toAppSettings().also { _isLoaded.set(true) }

    suspend fun setDefaultThreadCount(value: Int) {
        val clamped = value.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        dataStore.edit { it[KEY_DEFAULT_THREAD_COUNT] = clamped }
    }

    suspend fun setMaxConcurrentDownloads(value: Int) {
        val clamped = value.coerceIn(AppSettings.MIN_CONCURRENT, AppSettings.MAX_CONCURRENT)
        dataStore.edit { it[KEY_MAX_CONCURRENT_DOWNLOADS] = clamped }
    }

    suspend fun setSpeedLimitKBps(value: Int) {
        val clamped = value.coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
        dataStore.edit { it[KEY_SPEED_LIMIT_KBPS] = clamped }
    }

    suspend fun setMaxRetries(value: Int) {
        val clamped = value.coerceIn(AppSettings.MIN_RETRIES, AppSettings.MAX_RETRIES)
        dataStore.edit { it[KEY_MAX_RETRIES] = clamped }
    }

    suspend fun setConnectTimeoutSec(value: Int) {
        val clamped = value.coerceIn(
            AppSettings.MIN_CONNECT_TIMEOUT_SEC,
            AppSettings.MAX_CONNECT_TIMEOUT_SEC
        )
        dataStore.edit { it[KEY_CONNECT_TIMEOUT_SEC] = clamped }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        dataStore.edit { it[KEY_WIFI_ONLY] = enabled }
    }

    suspend fun setAutoResumeOnNetworkRestore(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_RESUME_NETWORK] = enabled }
    }

    suspend fun setPauseOnLowBattery(enabled: Boolean) {
        dataStore.edit { it[KEY_PAUSE_LOW_BATTERY] = enabled }
    }

    suspend fun setAutoCategorizeFolders(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_CATEGORIZE_FOLDERS] = enabled }
    }

    suspend fun setAutoCategorizeEnabled(enabled: Boolean) {
        setAutoCategorizeFolders(enabled)
    }

    suspend fun setAutoOrganizeByFileType(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_ORGANIZE_BY_FILE_TYPE] = enabled }
    }

    suspend fun setAutoOrganizeByGroup(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_ORGANIZE_BY_GROUP] = enabled }
    }

    suspend fun setClipboardMonitorEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_CLIPBOARD_MONITOR] = enabled }
    }

    suspend fun setAdBlockerDefaultEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_AD_BLOCKER_DEFAULT] = enabled }
    }

    suspend fun toggleAdBlockerWhitelistDomain(normalizedDomain: String): Boolean {
        val clean = normalizedDomain.trim().lowercase()
        if (clean.isEmpty()) return false
        var nowWhitelisted = false
        dataStore.edit { prefs ->
            val current = prefs[KEY_AD_BLOCKER_WHITELIST].orEmpty()
            val updated = if (clean in current) {
                nowWhitelisted = false
                current - clean
            } else {
                nowWhitelisted = true
                current + clean
            }
            prefs[KEY_AD_BLOCKER_WHITELIST] = updated
        }
        return nowWhitelisted
    }

    suspend fun clearAdBlockerWhitelist() {
        dataStore.edit { it.remove(KEY_AD_BLOCKER_WHITELIST) }
    }

    suspend fun addAdBlockerWhitelistDomain(rawDomainOrUrl: String): String? {
        val normalized = AdBlocker.normalizeWhitelistDomain(rawDomainOrUrl) ?: return null
        dataStore.edit { prefs ->
            val current = prefs[KEY_AD_BLOCKER_WHITELIST].orEmpty()
            prefs[KEY_AD_BLOCKER_WHITELIST] = current + normalized
        }
        return normalized
    }

    suspend fun setAdBlockerManualRules(rules: List<String>) {
        val clean = rules.mapNotNull { AdBlockRuleParser.normalizeManualRule(it) }.distinct()
        dataStore.edit { prefs ->
            if (clean.isEmpty()) {
                prefs.remove(KEY_AD_BLOCKER_MANUAL_RULES)
            } else {
                prefs[KEY_AD_BLOCKER_MANUAL_RULES] = clean.joinToString("\n")
            }
        }
    }

    suspend fun setAdBlockerSubscriptions(subscriptions: List<AdBlockSubscription>) {
        val serialized = AdBlockSubscriptionCodec.serializeList(subscriptions)
        dataStore.edit { prefs ->
            if (serialized.isEmpty()) {
                prefs.remove(KEY_AD_BLOCKER_SUBSCRIPTIONS)
            } else {
                prefs[KEY_AD_BLOCKER_SUBSCRIPTIONS] = serialized
            }
        }
    }

    suspend fun setEnabledFilterLists(listIds: Set<String>) {
        val clean = listIds.filterTo(linkedSetOf()) { it in AdBlockFilterListCatalog.VALID_IDS }
        dataStore.edit { prefs ->
            prefs[KEY_AD_BLOCKER_ENABLED_FILTER_LISTS] = FilterListMetaCodec.serializeEnabledIds(clean)
        }
    }

    suspend fun setFilterListMetadata(metadataById: Map<String, FilterListMetadata>) {
        val serialized = FilterListMetaCodec.serializeMetadataMap(metadataById)
        dataStore.edit { prefs ->
            if (serialized.isEmpty()) {
                prefs.remove(KEY_AD_BLOCKER_FILTER_LIST_META)
            } else {
                prefs[KEY_AD_BLOCKER_FILTER_LIST_META] = serialized
            }
        }
    }

    suspend fun setWebDarkModeEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_WEB_DARK_MODE] = enabled }
    }

    suspend fun setSoundOnComplete(enabled: Boolean) {
        dataStore.edit { it[KEY_SOUND_ON_COMPLETE] = enabled }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        dataStore.edit { it[KEY_THEME_MODE] = mode.name }
    }

    suspend fun setAmoledBlack(enabled: Boolean) {
        dataStore.edit { it[KEY_AMOLED_BLACK] = enabled }
    }

    suspend fun setUseDynamicColor(enabled: Boolean) {
        dataStore.edit { it[KEY_USE_DYNAMIC_COLOR] = enabled }
    }

    suspend fun setAppLanguage(language: AppLanguage) {
        dataStore.edit { it[KEY_APP_LANGUAGE] = language.name }
    }

    suspend fun setNotifyUpdates(enabled: Boolean) {
        dataStore.edit { it[KEY_NOTIFY_UPDATES] = enabled }
    }

    suspend fun setLastUpdateCheckMs(epochMs: Long) {
        dataStore.edit { it[KEY_LAST_UPDATE_CHECK_MS] = epochMs.coerceAtLeast(0L) }
    }

    suspend fun setLastAutoUpdateCheckMs(epochMs: Long) {
        dataStore.edit { it[KEY_LAST_AUTO_UPDATE_CHECK_MS] = epochMs.coerceAtLeast(0L) }
    }

    suspend fun setLastNotifiedVersion(version: String?) {
        dataStore.edit { prefs ->
            val clean = version?.trim()
            if (clean.isNullOrEmpty()) {
                prefs.remove(KEY_LAST_NOTIFIED_VERSION)
            } else {
                prefs[KEY_LAST_NOTIFIED_VERSION] = clean
            }
        }
    }

    suspend fun setDismissedUpdateVersion(version: String?) {
        dataStore.edit { prefs ->
            val clean = version?.trim()
            if (clean.isNullOrEmpty()) {
                prefs.remove(KEY_DISMISSED_UPDATE_VERSION)
            } else {
                prefs[KEY_DISMISSED_UPDATE_VERSION] = clean
            }
        }
    }

    suspend fun setScheduledStartTimeMs(epochMs: Long?) {
        dataStore.edit { prefs ->
            if (epochMs == null || epochMs <= 0L) {
                prefs.remove(KEY_SCHEDULED_START_TIME_MS)
            } else {
                prefs[KEY_SCHEDULED_START_TIME_MS] = epochMs
            }
        }
    }

    suspend fun setCustomDownloadFolder(treeUri: String?, folderLabel: String?) {
        dataStore.edit { prefs ->
            val cleanUri = treeUri?.trim()?.takeIf { it.isNotEmpty() }
            val cleanLabel = folderLabel?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanUri == null) {
                prefs.remove(KEY_CUSTOM_DOWNLOAD_TREE_URI)
                prefs.remove(KEY_CUSTOM_DOWNLOAD_FOLDER_LABEL)
            } else {
                prefs[KEY_CUSTOM_DOWNLOAD_TREE_URI] = cleanUri
                if (cleanLabel != null) {
                    prefs[KEY_CUSTOM_DOWNLOAD_FOLDER_LABEL] = cleanLabel
                } else {
                    prefs.remove(KEY_CUSTOM_DOWNLOAD_FOLDER_LABEL)
                }
            }
        }
    }

    suspend fun clearCustomDownloadFolder() {
        setCustomDownloadFolder(treeUri = null, folderLabel = null)
    }

    suspend fun setProxyConfig(config: ProxyConfig) {
        val clean = config.sanitizedForStorage()
        dataStore.edit { prefs ->
            prefs[KEY_PROXY_TYPE] = clean.type.name
            if (clean.host.isEmpty()) {
                prefs.remove(KEY_PROXY_HOST)
            } else {
                prefs[KEY_PROXY_HOST] = clean.host
            }
            if (clean.port <= 0) {
                prefs.remove(KEY_PROXY_PORT)
            } else {
                prefs[KEY_PROXY_PORT] = clean.port
            }
            if (clean.username.isEmpty()) {
                prefs.remove(KEY_PROXY_USERNAME)
            } else {
                prefs[KEY_PROXY_USERNAME] = clean.username
            }
            if (clean.password.isEmpty()) {
                prefs.remove(KEY_PROXY_PASSWORD)
            } else {
                prefs[KEY_PROXY_PASSWORD] = SecretCipher.encrypt(clean.password)
            }
        }
    }

    suspend fun setDohConfig(config: DohConfig) {
        val clean = config.sanitizedForStorage()
        dataStore.edit { prefs ->
            prefs[KEY_DOH_MODE] = clean.mode.name
            if (clean.customUrl.isEmpty()) {
                prefs.remove(KEY_CUSTOM_DOH_URL)
            } else {
                prefs[KEY_CUSTOM_DOH_URL] = clean.customUrl
            }
        }
    }

    suspend fun applyBackupSettings(backup: BackupSettings) {
        dataStore.edit { prefs ->
            prefs[KEY_DEFAULT_THREAD_COUNT] = backup.defaultThreadCount
                .coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
            prefs[KEY_MAX_CONCURRENT_DOWNLOADS] = backup.maxConcurrentDownloads
                .coerceIn(AppSettings.MIN_CONCURRENT, AppSettings.MAX_CONCURRENT)
            prefs[KEY_SPEED_LIMIT_KBPS] = backup.speedLimitKBps
                .coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
            prefs[KEY_MAX_RETRIES] = backup.maxRetries
                .coerceIn(AppSettings.MIN_RETRIES, AppSettings.MAX_RETRIES)
            prefs[KEY_CONNECT_TIMEOUT_SEC] = backup.connectTimeoutSec
                .coerceIn(AppSettings.MIN_CONNECT_TIMEOUT_SEC, AppSettings.MAX_CONNECT_TIMEOUT_SEC)
            prefs[KEY_WIFI_ONLY] = backup.wifiOnly
            prefs[KEY_AUTO_RESUME_NETWORK] = backup.autoResumeOnNetworkRestore
            prefs[KEY_PAUSE_LOW_BATTERY] = backup.pauseOnLowBattery
            prefs[KEY_AUTO_CATEGORIZE_FOLDERS] = backup.autoCategorizeFolders
            prefs[KEY_AUTO_ORGANIZE_BY_FILE_TYPE] = backup.autoOrganizeByFileType
            prefs[KEY_AUTO_ORGANIZE_BY_GROUP] = backup.autoOrganizeByGroup
            prefs[KEY_CLIPBOARD_MONITOR] = backup.clipboardMonitorEnabled
            prefs[KEY_AD_BLOCKER_DEFAULT] = backup.adBlockerDefaultEnabled
            val cleanWhitelist = backup.adBlockerWhitelistedDomains
                .mapNotNull { it.trim().lowercase().takeIf { domain -> domain.isNotEmpty() } }
                .toSet()
            if (cleanWhitelist.isEmpty()) {
                prefs.remove(KEY_AD_BLOCKER_WHITELIST)
            } else {
                prefs[KEY_AD_BLOCKER_WHITELIST] = cleanWhitelist
            }
            val cleanManualRules = backup.adBlockerManualRules
                .mapNotNull { AdBlockRuleParser.normalizeManualRule(it) }
                .distinct()
            if (cleanManualRules.isEmpty()) {
                prefs.remove(KEY_AD_BLOCKER_MANUAL_RULES)
            } else {
                prefs[KEY_AD_BLOCKER_MANUAL_RULES] = cleanManualRules.joinToString("\n")
            }
            val existingSubsByUrl = AdBlockSubscriptionCodec.parseList(prefs[KEY_AD_BLOCKER_SUBSCRIPTIONS])
                .associateBy { it.url.trim().lowercase() }
            val restoredSubs = backup.adBlockerSubscriptions
                .filter { AdBlockSubscriptionCodec.isValidSubscriptionUrl(it.url) }
                .distinctBy { it.url.trim().lowercase() }
                .map { sub ->
                    val existing = existingSubsByUrl[sub.url.trim().lowercase()]
                    AdBlockSubscription(
                        id = existing?.id ?: AdBlockSubscriptionCodec.generateStableId(sub.url),
                        name = sub.name.trim().ifEmpty { sub.url.trim() },
                        url = sub.url.trim(),
                        enabled = sub.enabled,
                        ruleCount = existing?.ruleCount ?: 0,
                        lastUpdatedEpochMs = existing?.lastUpdatedEpochMs ?: 0L
                    )
                }
            val serializedSubs = AdBlockSubscriptionCodec.serializeList(restoredSubs)
            if (serializedSubs.isEmpty()) {
                prefs.remove(KEY_AD_BLOCKER_SUBSCRIPTIONS)
            } else {
                prefs[KEY_AD_BLOCKER_SUBSCRIPTIONS] = serializedSubs
            }
            val cleanEnabledLists = backup.enabledFilterLists
                .filterTo(linkedSetOf()) { it in AdBlockFilterListCatalog.VALID_IDS }
            prefs[KEY_AD_BLOCKER_ENABLED_FILTER_LISTS] =
                FilterListMetaCodec.serializeEnabledIds(cleanEnabledLists)
            prefs[KEY_WEB_DARK_MODE] = backup.webDarkModeEnabled
            prefs[KEY_SOUND_ON_COMPLETE] = backup.soundOnComplete
            prefs[KEY_THEME_MODE] = backup.themeMode.name
            prefs[KEY_AMOLED_BLACK] = backup.amoledBlack
            prefs[KEY_USE_DYNAMIC_COLOR] = backup.useDynamicColor
            prefs[KEY_APP_LANGUAGE] = backup.appLanguage.name
            prefs[KEY_NOTIFY_UPDATES] = backup.notifyUpdates
            prefs[KEY_PROXY_TYPE] = backup.proxyType.name
            val cleanProxyHost = backup.proxyHost.trim()
            if (cleanProxyHost.isEmpty()) {
                prefs.remove(KEY_PROXY_HOST)
            } else {
                prefs[KEY_PROXY_HOST] = cleanProxyHost
            }
            val cleanProxyPort = backup.proxyPort.coerceIn(0, ProxyConfig.MAX_PORT)
            if (cleanProxyPort <= 0) {
                prefs.remove(KEY_PROXY_PORT)
            } else {
                prefs[KEY_PROXY_PORT] = cleanProxyPort
            }
            val cleanProxyUser = backup.proxyUsername.trim()
            if (cleanProxyUser.isEmpty()) {
                prefs.remove(KEY_PROXY_USERNAME)
            } else {
                prefs[KEY_PROXY_USERNAME] = cleanProxyUser
            }
            // Never restore plaintext proxy password from JSON backup
            prefs.remove(KEY_PROXY_PASSWORD)
            val cleanCustomDohUrl = backup.customDohUrl.trim()
            val safeDohMode = if (backup.dohMode == DohMode.CUSTOM && !DohConfig.isValidCustomDohUrl(cleanCustomDohUrl)) {
                DohMode.OFF
            } else {
                backup.dohMode
            }
            prefs[KEY_DOH_MODE] = safeDohMode.name
            if (cleanCustomDohUrl.isEmpty() || !DohConfig.isValidCustomDohUrl(cleanCustomDohUrl)) {
                prefs.remove(KEY_CUSTOM_DOH_URL)
            } else {
                prefs[KEY_CUSTOM_DOH_URL] = cleanCustomDohUrl
            }
            prefs[KEY_UNIVERSAL_BROWSER_COOKIE_SYNC] = backup.universalBrowserCookieSync
            prefs[KEY_SCHEDULED_SPEED_LIMIT_ENABLED] = backup.scheduledSpeedLimitEnabled
            prefs[KEY_SCHEDULED_SPEED_LIMIT_KBPS] = backup.scheduledSpeedLimitKBps
                .coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
            prefs[KEY_SCHEDULED_SPEED_START_MINUTE] = backup.scheduledSpeedStartMinute
                .coerceIn(0, 1439)
            prefs[KEY_SCHEDULED_SPEED_END_MINUTE] = backup.scheduledSpeedEndMinute
                .coerceIn(0, 1439)
            val cleanCustomSearchUrl = backup.customSearchEngineUrl.trim()
            val safeSearchEngine = if (
                backup.searchEngine == BrowserSearchEngine.CUSTOM &&
                !BrowserSearchEngine.isValidCustomUrl(cleanCustomSearchUrl)
            ) {
                BrowserSearchEngine.GOOGLE
            } else {
                backup.searchEngine
            }
            prefs[KEY_BROWSER_SEARCH_ENGINE] = safeSearchEngine.name
            if (cleanCustomSearchUrl.isEmpty() || !BrowserSearchEngine.isValidCustomUrl(cleanCustomSearchUrl)) {
                prefs.remove(KEY_CUSTOM_SEARCH_ENGINE_URL)
            } else {
                prefs[KEY_CUSTOM_SEARCH_ENGINE_URL] = cleanCustomSearchUrl
            }
            val cleanDesktopDomains = backup.desktopModeDomains
                .mapNotNull { PerSiteBrowserPolicy.normalizeDomain(it) }
                .toSet()
            if (cleanDesktopDomains.isEmpty()) {
                prefs.remove(KEY_DESKTOP_MODE_DOMAINS)
            } else {
                prefs[KEY_DESKTOP_MODE_DOMAINS] = cleanDesktopDomains
            }
            val cleanJsDisabledDomains = backup.jsDisabledDomains
                .mapNotNull { PerSiteBrowserPolicy.normalizeDomain(it) }
                .toSet()
            if (cleanJsDisabledDomains.isEmpty()) {
                prefs.remove(KEY_JS_DISABLED_DOMAINS)
            } else {
                prefs[KEY_JS_DISABLED_DOMAINS] = cleanJsDisabledDomains
            }
            prefs[KEY_SEARCH_SUGGESTIONS_ENABLED] = backup.searchSuggestionsEnabled
            prefs[KEY_BROWSER_TOOLBAR_AT_BOTTOM] = backup.browserToolbarAtBottom
            prefs[KEY_BROWSER_TEXT_ZOOM_PERCENT] = backup.browserTextZoomPercent.coerceIn(
                AppSettings.MIN_BROWSER_TEXT_ZOOM,
                AppSettings.MAX_BROWSER_TEXT_ZOOM
            )
        }
    }

    suspend fun setBrowserSearchEngine(engine: BrowserSearchEngine, customUrl: String) {
        val cleanCustom = customUrl.trim()
        val safeEngine = if (
            engine == BrowserSearchEngine.CUSTOM &&
            !BrowserSearchEngine.isValidCustomUrl(cleanCustom)
        ) {
            BrowserSearchEngine.GOOGLE
        } else {
            engine
        }
        dataStore.edit { prefs ->
            prefs[KEY_BROWSER_SEARCH_ENGINE] = safeEngine.name
            if (cleanCustom.isEmpty()) {
                prefs.remove(KEY_CUSTOM_SEARCH_ENGINE_URL)
            } else {
                prefs[KEY_CUSTOM_SEARCH_ENGINE_URL] = cleanCustom
            }
        }
    }

    suspend fun setDesktopModeDomain(rawDomainOrUrl: String, enabled: Boolean): Boolean {
        val clean = PerSiteBrowserPolicy.normalizeDomain(rawDomainOrUrl) ?: return false
        dataStore.edit { prefs ->
            val current = prefs[KEY_DESKTOP_MODE_DOMAINS].orEmpty()
            val updated = if (enabled) current + clean else current - clean
            if (updated.isEmpty()) {
                prefs.remove(KEY_DESKTOP_MODE_DOMAINS)
            } else {
                prefs[KEY_DESKTOP_MODE_DOMAINS] = updated
            }
        }
        return enabled
    }

    suspend fun setJsDisabledDomain(rawDomainOrUrl: String, disabled: Boolean): Boolean {
        val clean = PerSiteBrowserPolicy.normalizeDomain(rawDomainOrUrl) ?: return false
        dataStore.edit { prefs ->
            val current = prefs[KEY_JS_DISABLED_DOMAINS].orEmpty()
            val updated = if (disabled) current + clean else current - clean
            if (updated.isEmpty()) {
                prefs.remove(KEY_JS_DISABLED_DOMAINS)
            } else {
                prefs[KEY_JS_DISABLED_DOMAINS] = updated
            }
        }
        return disabled
    }

    suspend fun readSavedBrowserSessionJson(): String? {
        return try {
            dataStore.data.first()[KEY_BROWSER_SESSION_JSON]?.takeIf { it.isNotBlank() }
        } catch (e: IOException) {
            AppLog.w(TAG, "Failed to read saved browser session: ${e.message}")
            null
        }
    }

    suspend fun saveBrowserSessionJson(json: String) {
        val clean = json.trim()
        dataStore.edit { prefs ->
            if (clean.isEmpty()) {
                prefs.remove(KEY_BROWSER_SESSION_JSON)
            } else {
                prefs[KEY_BROWSER_SESSION_JSON] = clean
            }
        }
    }

    suspend fun clearSavedBrowserSession() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_BROWSER_SESSION_JSON)
        }
    }

    suspend fun clearPerSiteBrowserSettings() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_DESKTOP_MODE_DOMAINS)
            prefs.remove(KEY_JS_DISABLED_DOMAINS)
        }
    }

    suspend fun setSearchSuggestionsEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_SEARCH_SUGGESTIONS_ENABLED] = enabled
        }
    }

    suspend fun setBrowserToolbarAtBottom(atBottom: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_BROWSER_TOOLBAR_AT_BOTTOM] = atBottom
        }
    }

    suspend fun setBrowserTextZoomPercent(percent: Int) {
        val clamped = percent.coerceIn(
            AppSettings.MIN_BROWSER_TEXT_ZOOM,
            AppSettings.MAX_BROWSER_TEXT_ZOOM
        )
        dataStore.edit { prefs ->
            prefs[KEY_BROWSER_TEXT_ZOOM_PERCENT] = clamped
        }
    }

    suspend fun setUniversalBrowserCookieSync(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_UNIVERSAL_BROWSER_COOKIE_SYNC] = enabled
        }
    }

    suspend fun setScheduledSpeedProfile(
        enabled: Boolean,
        limitKBps: Int,
        startMinute: Int,
        endMinute: Int
    ) {
        val clampedLimit = limitKBps.coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
        val clampedStart = startMinute.coerceIn(0, 1439)
        val clampedEnd = endMinute.coerceIn(0, 1439)
        dataStore.edit { prefs ->
            prefs[KEY_SCHEDULED_SPEED_LIMIT_ENABLED] = enabled
            prefs[KEY_SCHEDULED_SPEED_LIMIT_KBPS] = clampedLimit
            prefs[KEY_SCHEDULED_SPEED_START_MINUTE] = clampedStart
            prefs[KEY_SCHEDULED_SPEED_END_MINUTE] = clampedEnd
        }
    }

    suspend fun recordDownloadCompletedStats(bytesDownloaded: Long, isWifi: Boolean) {
        val safeBytes = bytesDownloaded.coerceAtLeast(0L)
        dataStore.edit { prefs ->
            prefs[KEY_STATS_TOTAL_BYTES] = (prefs[KEY_STATS_TOTAL_BYTES] ?: 0L) + safeBytes
            if (isWifi) {
                prefs[KEY_STATS_WIFI_BYTES] = (prefs[KEY_STATS_WIFI_BYTES] ?: 0L) + safeBytes
            } else {
                prefs[KEY_STATS_CELLULAR_BYTES] = (prefs[KEY_STATS_CELLULAR_BYTES] ?: 0L) + safeBytes
            }
            prefs[KEY_STATS_COMPLETED_COUNT] = (prefs[KEY_STATS_COMPLETED_COUNT] ?: 0) + 1
        }
    }

    suspend fun resetDownloadStats() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_STATS_TOTAL_BYTES)
            prefs.remove(KEY_STATS_WIFI_BYTES)
            prefs.remove(KEY_STATS_CELLULAR_BYTES)
            prefs.remove(KEY_STATS_COMPLETED_COUNT)
        }
    }

    suspend fun resetToDefaults() {
        dataStore.edit { prefs ->
            val preservedSchedule = prefs[KEY_SCHEDULED_START_TIME_MS]
            prefs.clear()
            if (preservedSchedule != null) {
                prefs[KEY_SCHEDULED_START_TIME_MS] = preservedSchedule
            }
        }
    }

    private fun Preferences.toAppSettings(): AppSettings {
        val themeName = this[KEY_THEME_MODE]
        val parsedTheme = themeName?.let { name ->
            AppThemeMode.entries.firstOrNull { it.name == name }
        } ?: AppThemeMode.SYSTEM

        val langName = this[KEY_APP_LANGUAGE]
        val parsedLanguage = langName?.let { name ->
            AppLanguage.entries.firstOrNull { it.name == name }
        } ?: AppLanguage.SYSTEM

        val proxyTypeName = this[KEY_PROXY_TYPE]
        val parsedProxyType = proxyTypeName?.let { name ->
            ProxyType.entries.firstOrNull { it.name == name }
        } ?: ProxyType.NONE

        val dohModeName = this[KEY_DOH_MODE]
        val parsedDohMode = dohModeName?.let { name ->
            DohMode.entries.firstOrNull { it.name == name }
        } ?: DohMode.OFF

        val searchEngineName = this[KEY_BROWSER_SEARCH_ENGINE]
        val parsedSearchEngine = searchEngineName?.let { name ->
            BrowserSearchEngine.entries.firstOrNull { it.name == name }
        } ?: BrowserSearchEngine.GOOGLE

        return AppSettings(
            defaultThreadCount = (this[KEY_DEFAULT_THREAD_COUNT] ?: AppSettings.DEFAULT_THREAD_COUNT)
                .coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS),
            maxConcurrentDownloads = (this[KEY_MAX_CONCURRENT_DOWNLOADS] ?: AppSettings.DEFAULT_MAX_CONCURRENT)
                .coerceIn(AppSettings.MIN_CONCURRENT, AppSettings.MAX_CONCURRENT),
            speedLimitKBps = (this[KEY_SPEED_LIMIT_KBPS] ?: AppSettings.DEFAULT_SPEED_LIMIT_KBPS)
                .coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS),
            maxRetries = (this[KEY_MAX_RETRIES] ?: AppSettings.DEFAULT_MAX_RETRIES)
                .coerceIn(AppSettings.MIN_RETRIES, AppSettings.MAX_RETRIES),
            connectTimeoutSec = (this[KEY_CONNECT_TIMEOUT_SEC] ?: AppSettings.DEFAULT_CONNECT_TIMEOUT_SEC)
                .coerceIn(AppSettings.MIN_CONNECT_TIMEOUT_SEC, AppSettings.MAX_CONNECT_TIMEOUT_SEC),
            wifiOnly = this[KEY_WIFI_ONLY] ?: false,
            autoResumeOnNetworkRestore = this[KEY_AUTO_RESUME_NETWORK] ?: true,
            pauseOnLowBattery = this[KEY_PAUSE_LOW_BATTERY] ?: false,
            autoCategorizeFolders = this[KEY_AUTO_CATEGORIZE_FOLDERS] ?: true,
            autoOrganizeByFileType = this[KEY_AUTO_ORGANIZE_BY_FILE_TYPE] ?: false,
            autoOrganizeByGroup = this[KEY_AUTO_ORGANIZE_BY_GROUP] ?: false,
            clipboardMonitorEnabled = this[KEY_CLIPBOARD_MONITOR] ?: true,
            adBlockerDefaultEnabled = this[KEY_AD_BLOCKER_DEFAULT] ?: true,
            adBlockerWhitelistedDomains = this[KEY_AD_BLOCKER_WHITELIST].orEmpty(),
            adBlockerManualRules = this[KEY_AD_BLOCKER_MANUAL_RULES]
                ?.lineSequence()
                ?.mapNotNull { AdBlockRuleParser.normalizeManualRule(it) }
                ?.distinct()
                ?.toList()
                .orEmpty(),
            adBlockerSubscriptions = AdBlockSubscriptionCodec.parseList(
                this[KEY_AD_BLOCKER_SUBSCRIPTIONS]
            ),
            enabledFilterLists = FilterListMetaCodec.parseEnabledIds(
                this[KEY_AD_BLOCKER_ENABLED_FILTER_LISTS]
            ),
            filterListMetadata = FilterListMetaCodec.parseMetadataMap(
                this[KEY_AD_BLOCKER_FILTER_LIST_META]
            ),
            webDarkModeEnabled = this[KEY_WEB_DARK_MODE] ?: false,
            soundOnComplete = this[KEY_SOUND_ON_COMPLETE] ?: true,
            themeMode = parsedTheme,
            amoledBlack = this[KEY_AMOLED_BLACK] ?: false,
            useDynamicColor = this[KEY_USE_DYNAMIC_COLOR] ?: false,
            appLanguage = parsedLanguage,
            notifyUpdates = this[KEY_NOTIFY_UPDATES] ?: true,
            lastUpdateCheckMs = (this[KEY_LAST_UPDATE_CHECK_MS] ?: 0L).coerceAtLeast(0L),
            lastAutoUpdateCheckMs = (this[KEY_LAST_AUTO_UPDATE_CHECK_MS] ?: 0L).coerceAtLeast(0L),
            lastNotifiedVersion = this[KEY_LAST_NOTIFIED_VERSION]?.takeIf { it.isNotBlank() },
            dismissedUpdateVersion = this[KEY_DISMISSED_UPDATE_VERSION],
            customDownloadTreeUri = this[KEY_CUSTOM_DOWNLOAD_TREE_URI]?.takeIf { it.isNotBlank() },
            customDownloadFolderLabel = this[KEY_CUSTOM_DOWNLOAD_FOLDER_LABEL]?.takeIf { it.isNotBlank() },
            proxyType = parsedProxyType,
            proxyHost = this[KEY_PROXY_HOST].orEmpty().trim(),
            proxyPort = (this[KEY_PROXY_PORT] ?: 0).coerceIn(0, ProxyConfig.MAX_PORT),
            proxyUsername = this[KEY_PROXY_USERNAME].orEmpty().trim(),
            proxyPassword = SecretCipher.decrypt(this[KEY_PROXY_PASSWORD].orEmpty()),
            dohMode = parsedDohMode,
            customDohUrl = this[KEY_CUSTOM_DOH_URL].orEmpty().trim(),
            universalBrowserCookieSync = this[KEY_UNIVERSAL_BROWSER_COOKIE_SYNC] ?: false,
            scheduledSpeedLimitEnabled = this[KEY_SCHEDULED_SPEED_LIMIT_ENABLED] ?: false,
            scheduledSpeedLimitKBps = (this[KEY_SCHEDULED_SPEED_LIMIT_KBPS] ?: 0)
                .coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS),
            scheduledSpeedStartMinute = (this[KEY_SCHEDULED_SPEED_START_MINUTE]
                ?: AppSettings.DEFAULT_SCHEDULED_SPEED_START_MINUTE).coerceIn(0, 1439),
            scheduledSpeedEndMinute = (this[KEY_SCHEDULED_SPEED_END_MINUTE]
                ?: AppSettings.DEFAULT_SCHEDULED_SPEED_END_MINUTE).coerceIn(0, 1439),
            browserSearchEngine = parsedSearchEngine,
            customSearchEngineUrl = this[KEY_CUSTOM_SEARCH_ENGINE_URL].orEmpty().trim(),
            desktopModeDomains = this[KEY_DESKTOP_MODE_DOMAINS].orEmpty(),
            jsDisabledDomains = this[KEY_JS_DISABLED_DOMAINS].orEmpty(),
            searchSuggestionsEnabled = this[KEY_SEARCH_SUGGESTIONS_ENABLED] ?: true,
            browserToolbarAtBottom = this[KEY_BROWSER_TOOLBAR_AT_BOTTOM] ?: false,
            browserTextZoomPercent = (this[KEY_BROWSER_TEXT_ZOOM_PERCENT]
                ?: AppSettings.DEFAULT_BROWSER_TEXT_ZOOM).coerceIn(
                AppSettings.MIN_BROWSER_TEXT_ZOOM,
                AppSettings.MAX_BROWSER_TEXT_ZOOM
            ),
            statsTotalBytesDownloaded = (this[KEY_STATS_TOTAL_BYTES] ?: 0L).coerceAtLeast(0L),
            statsWifiBytesDownloaded = (this[KEY_STATS_WIFI_BYTES] ?: 0L).coerceAtLeast(0L),
            statsCellularBytesDownloaded = (this[KEY_STATS_CELLULAR_BYTES] ?: 0L).coerceAtLeast(0L),
            statsCompletedCount = (this[KEY_STATS_COMPLETED_COUNT] ?: 0).coerceAtLeast(0)
        )
    }

    companion object {
        private const val TAG = "SDM_SETTINGS"

        private val KEY_DEFAULT_THREAD_COUNT = intPreferencesKey("default_thread_count")
        private val KEY_MAX_CONCURRENT_DOWNLOADS = intPreferencesKey("max_concurrent_downloads")
        private val KEY_SPEED_LIMIT_KBPS = intPreferencesKey("speed_limit_kbps")
        private val KEY_MAX_RETRIES = intPreferencesKey("max_retries")
        private val KEY_CONNECT_TIMEOUT_SEC = intPreferencesKey("connect_timeout_sec")
        private val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only")
        private val KEY_AUTO_RESUME_NETWORK = booleanPreferencesKey("auto_resume_network")
        private val KEY_PAUSE_LOW_BATTERY = booleanPreferencesKey("pause_low_battery")
        private val KEY_AUTO_CATEGORIZE_FOLDERS = booleanPreferencesKey("auto_categorize_folders")
        private val KEY_AUTO_ORGANIZE_BY_FILE_TYPE = booleanPreferencesKey("auto_organize_by_file_type")
        private val KEY_AUTO_ORGANIZE_BY_GROUP = booleanPreferencesKey("auto_organize_by_group")
        private val KEY_CLIPBOARD_MONITOR = booleanPreferencesKey("clipboard_monitor")
        private val KEY_AD_BLOCKER_DEFAULT = booleanPreferencesKey("ad_blocker_default")
        private val KEY_AD_BLOCKER_WHITELIST = stringSetPreferencesKey("ad_blocker_whitelist_domains")
        private val KEY_AD_BLOCKER_MANUAL_RULES = stringPreferencesKey("ad_blocker_manual_rules")
        private val KEY_AD_BLOCKER_SUBSCRIPTIONS = stringPreferencesKey("ad_blocker_subscriptions_json")
        private val KEY_AD_BLOCKER_ENABLED_FILTER_LISTS = stringPreferencesKey("ad_blocker_enabled_filter_lists_json")
        private val KEY_AD_BLOCKER_FILTER_LIST_META = stringPreferencesKey("ad_blocker_filter_list_meta_json")
        private val KEY_WEB_DARK_MODE = booleanPreferencesKey("web_dark_mode_enabled")
        private val KEY_SOUND_ON_COMPLETE = booleanPreferencesKey("sound_on_complete")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_AMOLED_BLACK = booleanPreferencesKey("amoled_black")
        private val KEY_USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")
        private val KEY_APP_LANGUAGE = stringPreferencesKey("app_language")
        private val KEY_NOTIFY_UPDATES = booleanPreferencesKey("notify_updates")
        private val KEY_LAST_UPDATE_CHECK_MS = longPreferencesKey("last_update_check_ms")
        private val KEY_LAST_AUTO_UPDATE_CHECK_MS = longPreferencesKey("last_auto_update_check_ms")
        private val KEY_LAST_NOTIFIED_VERSION = stringPreferencesKey("last_notified_version")
        private val KEY_DISMISSED_UPDATE_VERSION = stringPreferencesKey("dismissed_update_version")
        private val KEY_SCHEDULED_START_TIME_MS = longPreferencesKey("scheduled_start_time_ms")
        private val KEY_CUSTOM_DOWNLOAD_TREE_URI = stringPreferencesKey("custom_download_tree_uri")
        private val KEY_CUSTOM_DOWNLOAD_FOLDER_LABEL = stringPreferencesKey("custom_download_folder_label")
        private val KEY_PROXY_TYPE = stringPreferencesKey("proxy_type")
        private val KEY_PROXY_HOST = stringPreferencesKey("proxy_host")
        private val KEY_PROXY_PORT = intPreferencesKey("proxy_port")
        private val KEY_PROXY_USERNAME = stringPreferencesKey("proxy_username")
        private val KEY_PROXY_PASSWORD = stringPreferencesKey("proxy_password")
        private val KEY_DOH_MODE = stringPreferencesKey("doh_mode")
        private val KEY_CUSTOM_DOH_URL = stringPreferencesKey("custom_doh_url")
        private val KEY_UNIVERSAL_BROWSER_COOKIE_SYNC = booleanPreferencesKey("universal_browser_cookie_sync")
        private val KEY_SCHEDULED_SPEED_LIMIT_ENABLED = booleanPreferencesKey("scheduled_speed_limit_enabled")
        private val KEY_SCHEDULED_SPEED_LIMIT_KBPS = intPreferencesKey("scheduled_speed_limit_kbps")
        private val KEY_SCHEDULED_SPEED_START_MINUTE = intPreferencesKey("scheduled_speed_start_minute")
        private val KEY_SCHEDULED_SPEED_END_MINUTE = intPreferencesKey("scheduled_speed_end_minute")
        private val KEY_BROWSER_SEARCH_ENGINE = stringPreferencesKey("browser_search_engine")
        private val KEY_CUSTOM_SEARCH_ENGINE_URL = stringPreferencesKey("custom_search_engine_url")
        private val KEY_DESKTOP_MODE_DOMAINS = stringSetPreferencesKey("browser_desktop_mode_domains")
        private val KEY_JS_DISABLED_DOMAINS = stringSetPreferencesKey("browser_js_disabled_domains")
        private val KEY_BROWSER_SESSION_JSON = stringPreferencesKey("browser_saved_session_json")
        private val KEY_SEARCH_SUGGESTIONS_ENABLED = booleanPreferencesKey("browser_search_suggestions_enabled")
        private val KEY_BROWSER_TOOLBAR_AT_BOTTOM = booleanPreferencesKey("browser_toolbar_at_bottom")
        private val KEY_BROWSER_TEXT_ZOOM_PERCENT = intPreferencesKey("browser_text_zoom_percent")
        private val KEY_STATS_TOTAL_BYTES = longPreferencesKey("stats_total_bytes_downloaded")
        private val KEY_STATS_WIFI_BYTES = longPreferencesKey("stats_wifi_bytes_downloaded")
        private val KEY_STATS_CELLULAR_BYTES = longPreferencesKey("stats_cellular_bytes_downloaded")
        private val KEY_STATS_COMPLETED_COUNT = intPreferencesKey("stats_completed_count")
    }
}
