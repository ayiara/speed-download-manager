package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.browser.adblock.AdBlockFilterListCatalog
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockRuleParser
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockSubscriptionCodec
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.local.BrowserDao
import com.sdm.speeddownloadmanager.data.settings.AppLanguage
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.AppThemeMode
import com.sdm.speeddownloadmanager.data.settings.DohConfig
import com.sdm.speeddownloadmanager.data.settings.DohMode
import com.sdm.speeddownloadmanager.data.settings.ProxyConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyType
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class BackupAdBlockSubscription(
    val name: String,
    val url: String,
    val enabled: Boolean = true
)

/**
 * Snapshot of user-facing settings included in a portable JSON backup.
 * Deliberately excludes transient runtime state (last update check, dismissed update,
 * scheduled timestamp), device-local SAF tree URIs / internal paths, and sensitive secrets
 * such as `proxyPassword`.
 */
data class BackupSettings(
    val defaultThreadCount: Int = AppSettings.DEFAULT_THREAD_COUNT,
    val maxConcurrentDownloads: Int = AppSettings.DEFAULT_MAX_CONCURRENT,
    val speedLimitKBps: Int = AppSettings.DEFAULT_SPEED_LIMIT_KBPS,
    val maxRetries: Int = AppSettings.DEFAULT_MAX_RETRIES,
    val connectTimeoutSec: Int = AppSettings.DEFAULT_CONNECT_TIMEOUT_SEC,
    val wifiOnly: Boolean = false,
    val autoResumeOnNetworkRestore: Boolean = true,
    val pauseOnLowBattery: Boolean = false,
    val autoCategorizeFolders: Boolean = true,
    val clipboardMonitorEnabled: Boolean = true,
    val adBlockerDefaultEnabled: Boolean = true,
    val adBlockerWhitelistedDomains: Set<String> = emptySet(),
    val adBlockerManualRules: List<String> = emptyList(),
    val adBlockerSubscriptions: List<BackupAdBlockSubscription> = emptyList(),
    val enabledFilterLists: Set<String> = AdBlockFilterListCatalog.DEFAULT_ENABLED_IDS,
    val webDarkModeEnabled: Boolean = false,
    val soundOnComplete: Boolean = true,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val amoledBlack: Boolean = false,
    val useDynamicColor: Boolean = false,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val notifyUpdates: Boolean = true,
    val proxyType: ProxyType = ProxyType.NONE,
    val proxyHost: String = "",
    val proxyPort: Int = 0,
    val proxyUsername: String = "",
    val dohMode: DohMode = DohMode.OFF,
    val customDohUrl: String = ""
) {
    companion object {
        const val EXPORTED_SETTINGS_COUNT = 28

        fun fromAppSettings(settings: AppSettings): BackupSettings = BackupSettings(
            defaultThreadCount = settings.defaultThreadCount,
            maxConcurrentDownloads = settings.maxConcurrentDownloads,
            speedLimitKBps = settings.speedLimitKBps,
            maxRetries = settings.maxRetries,
            connectTimeoutSec = settings.connectTimeoutSec,
            wifiOnly = settings.wifiOnly,
            autoResumeOnNetworkRestore = settings.autoResumeOnNetworkRestore,
            pauseOnLowBattery = settings.pauseOnLowBattery,
            autoCategorizeFolders = settings.autoCategorizeFolders,
            clipboardMonitorEnabled = settings.clipboardMonitorEnabled,
            adBlockerDefaultEnabled = settings.adBlockerDefaultEnabled,
            adBlockerWhitelistedDomains = settings.adBlockerWhitelistedDomains
                .mapNotNull { it.trim().lowercase(Locale.US).takeIf { clean -> clean.isNotEmpty() } }
                .toSortedSet(),
            adBlockerManualRules = settings.adBlockerManualRules
                .mapNotNull { AdBlockRuleParser.normalizeManualRule(it) }
                .distinct(),
            adBlockerSubscriptions = settings.adBlockerSubscriptions
                .filter { AdBlockSubscriptionCodec.isValidSubscriptionUrl(it.url) }
                .distinctBy { it.url.trim().lowercase(Locale.US) }
                .map { sub ->
                    BackupAdBlockSubscription(
                        name = sub.name.trim().ifEmpty { sub.url.trim() },
                        url = sub.url.trim(),
                        enabled = sub.enabled
                    )
                },
            enabledFilterLists = settings.enabledFilterLists
                .filterTo(linkedSetOf()) { it in AdBlockFilterListCatalog.VALID_IDS },
            webDarkModeEnabled = settings.webDarkModeEnabled,
            soundOnComplete = settings.soundOnComplete,
            themeMode = settings.themeMode,
            amoledBlack = settings.amoledBlack,
            useDynamicColor = settings.useDynamicColor,
            appLanguage = settings.appLanguage,
            notifyUpdates = settings.notifyUpdates,
            proxyType = settings.proxyType,
            proxyHost = settings.proxyHost.trim(),
            proxyPort = settings.proxyPort.coerceIn(0, ProxyConfig.MAX_PORT),
            proxyUsername = settings.proxyUsername.trim(),
            dohMode = settings.dohMode,
            customDohUrl = settings.customDohUrl.trim()
        )
    }
}

data class BackupBookmark(
    val title: String,
    val url: String,
    val createdAt: Long,
    val folder: String = ""
)

data class BackupPayload(
    val schemaVersion: Int = BackupManager.CURRENT_SCHEMA_VERSION,
    val appVersion: String,
    val exportedAtUtc: String,
    val settings: BackupSettings,
    val presentSettingsCount: Int = BackupSettings.EXPORTED_SETTINGS_COUNT,
    val bookmarks: List<BackupBookmark>
)

sealed interface BackupParseResult {
    data class Success(val payload: BackupPayload) : BackupParseResult
    data class UnsupportedVersion(val foundVersion: Int, val maxSupportedVersion: Int) : BackupParseResult
    data class InvalidFormat(val reason: String) : BackupParseResult
}

data class BackupRestoreSummary(
    val restoredSettingsCount: Int,
    val insertedBookmarksCount: Int,
    val skippedBookmarksCount: Int
)

/**
 * Versioned JSON serializer/deserializer and restore coordinator for app settings and bookmarks.
 */
object BackupManager {

    const val CURRENT_SCHEMA_VERSION = 1

    private const val KEY_SCHEMA_VERSION = "schemaVersion"
    private const val KEY_APP_VERSION = "appVersion"
    private const val KEY_EXPORTED_AT_UTC = "exportedAtUtc"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_BOOKMARKS = "bookmarks"

    // Settings keys
    private const val KEY_DEFAULT_THREAD_COUNT = "defaultThreadCount"
    private const val KEY_MAX_CONCURRENT_DOWNLOADS = "maxConcurrentDownloads"
    private const val KEY_SPEED_LIMIT_KBPS = "speedLimitKBps"
    private const val KEY_MAX_RETRIES = "maxRetries"
    private const val KEY_CONNECT_TIMEOUT_SEC = "connectTimeoutSec"
    private const val KEY_WIFI_ONLY = "wifiOnly"
    private const val KEY_AUTO_RESUME_NETWORK = "autoResumeOnNetworkRestore"
    private const val KEY_PAUSE_LOW_BATTERY = "pauseOnLowBattery"
    private const val KEY_AUTO_CATEGORIZE = "autoCategorizeFolders"
    private const val KEY_CLIPBOARD_MONITOR = "clipboardMonitorEnabled"
    private const val KEY_ADBLOCK_DEFAULT = "adBlockerDefaultEnabled"
    private const val KEY_ADBLOCK_WHITELIST = "adBlockerWhitelistedDomains"
    private const val KEY_ADBLOCK_MANUAL_RULES = "adBlockerManualRules"
    private const val KEY_ADBLOCK_SUBSCRIPTIONS = "adBlockerSubscriptions"
    private const val KEY_ADBLOCK_SUB_NAME = "name"
    private const val KEY_ADBLOCK_SUB_URL = "url"
    private const val KEY_ADBLOCK_SUB_ENABLED = "enabled"
    private const val KEY_ADBLOCK_ENABLED_FILTER_LISTS = "enabledFilterLists"
    private const val KEY_WEB_DARK_MODE = "webDarkModeEnabled"
    private const val KEY_SOUND_ON_COMPLETE = "soundOnComplete"
    private const val KEY_THEME_MODE = "themeMode"
    private const val KEY_AMOLED_BLACK = "amoledBlack"
    private const val KEY_USE_DYNAMIC_COLOR = "useDynamicColor"
    private const val KEY_APP_LANGUAGE = "appLanguage"
    private const val KEY_NOTIFY_UPDATES = "notifyUpdates"
    private const val KEY_PROXY_TYPE = "proxyType"
    private const val KEY_PROXY_HOST = "proxyHost"
    private const val KEY_PROXY_PORT = "proxyPort"
    private const val KEY_PROXY_USERNAME = "proxyUsername"
    private const val KEY_DOH_MODE = "dohMode"
    private const val KEY_CUSTOM_DOH_URL = "customDohUrl"

    // Bookmark keys
    private const val KEY_BOOKMARK_TITLE = "title"
    private const val KEY_BOOKMARK_URL = "url"
    private const val KEY_BOOKMARK_CREATED_AT = "createdAt"
    private const val KEY_BOOKMARK_FOLDER = "folder"

    fun defaultBackupFileName(epochMs: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("yyyyMMdd", Locale.US)
        return "sdm-backup-${formatter.format(Date(epochMs))}.json"
    }

    fun formatUtcTimestamp(epochMs: Long): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return formatter.format(Date(epochMs))
    }

    fun serialize(
        settings: AppSettings,
        bookmarks: List<BookmarkEntity>,
        appVersion: String,
        exportedAtEpochMs: Long = System.currentTimeMillis()
    ): String {
        val backupSettings = BackupSettings.fromAppSettings(settings)
        val deduplicatedBookmarks = deduplicateBookmarks(
            bookmarks.map { entity ->
                BackupBookmark(
                    title = entity.title.trim().ifEmpty { entity.url.trim() },
                    url = entity.url.trim(),
                    createdAt = entity.createdAt.coerceAtLeast(0L),
                    folder = entity.folder.trim()
                )
            }
        )

        val settingsJson = JSONObject().apply {
            put(KEY_DEFAULT_THREAD_COUNT, backupSettings.defaultThreadCount)
            put(KEY_MAX_CONCURRENT_DOWNLOADS, backupSettings.maxConcurrentDownloads)
            put(KEY_SPEED_LIMIT_KBPS, backupSettings.speedLimitKBps)
            put(KEY_MAX_RETRIES, backupSettings.maxRetries)
            put(KEY_CONNECT_TIMEOUT_SEC, backupSettings.connectTimeoutSec)
            put(KEY_WIFI_ONLY, backupSettings.wifiOnly)
            put(KEY_AUTO_RESUME_NETWORK, backupSettings.autoResumeOnNetworkRestore)
            put(KEY_PAUSE_LOW_BATTERY, backupSettings.pauseOnLowBattery)
            put(KEY_AUTO_CATEGORIZE, backupSettings.autoCategorizeFolders)
            put(KEY_CLIPBOARD_MONITOR, backupSettings.clipboardMonitorEnabled)
            put(KEY_ADBLOCK_DEFAULT, backupSettings.adBlockerDefaultEnabled)
            put(
                KEY_ADBLOCK_WHITELIST,
                JSONArray().apply {
                    backupSettings.adBlockerWhitelistedDomains.sorted().forEach { put(it) }
                }
            )
            put(
                KEY_ADBLOCK_MANUAL_RULES,
                JSONArray().apply {
                    backupSettings.adBlockerManualRules.forEach { put(it) }
                }
            )
            put(
                KEY_ADBLOCK_SUBSCRIPTIONS,
                JSONArray().apply {
                    backupSettings.adBlockerSubscriptions.forEach { sub ->
                        put(
                            JSONObject().apply {
                                put(KEY_ADBLOCK_SUB_NAME, sub.name)
                                put(KEY_ADBLOCK_SUB_URL, sub.url)
                                put(KEY_ADBLOCK_SUB_ENABLED, sub.enabled)
                            }
                        )
                    }
                }
            )
            put(
                KEY_ADBLOCK_ENABLED_FILTER_LISTS,
                JSONArray().apply {
                    AdBlockFilterListCatalog.ALL
                        .map { it.id }
                        .filter { it in backupSettings.enabledFilterLists }
                        .forEach { put(it) }
                }
            )
            put(KEY_WEB_DARK_MODE, backupSettings.webDarkModeEnabled)
            put(KEY_SOUND_ON_COMPLETE, backupSettings.soundOnComplete)
            put(KEY_THEME_MODE, backupSettings.themeMode.name)
            put(KEY_AMOLED_BLACK, backupSettings.amoledBlack)
            put(KEY_USE_DYNAMIC_COLOR, backupSettings.useDynamicColor)
            put(KEY_APP_LANGUAGE, backupSettings.appLanguage.name)
            put(KEY_NOTIFY_UPDATES, backupSettings.notifyUpdates)
            // Proxy configuration (proxyPassword is intentionally excluded from plaintext backups)
            put(KEY_PROXY_TYPE, backupSettings.proxyType.name)
            put(KEY_PROXY_HOST, backupSettings.proxyHost)
            put(KEY_PROXY_PORT, backupSettings.proxyPort)
            put(KEY_PROXY_USERNAME, backupSettings.proxyUsername)
            // DNS-over-HTTPS (DoH) configuration
            put(KEY_DOH_MODE, backupSettings.dohMode.name)
            put(KEY_CUSTOM_DOH_URL, backupSettings.customDohUrl)
        }

        val bookmarksJson = JSONArray().apply {
            deduplicatedBookmarks.forEach { bookmark ->
                put(
                    JSONObject().apply {
                        put(KEY_BOOKMARK_TITLE, bookmark.title)
                        put(KEY_BOOKMARK_URL, bookmark.url)
                        put(KEY_BOOKMARK_CREATED_AT, bookmark.createdAt)
                        if (bookmark.folder.isNotBlank()) {
                            put(KEY_BOOKMARK_FOLDER, bookmark.folder)
                        }
                    }
                )
            }
        }

        val root = JSONObject().apply {
            put(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
            put(KEY_APP_VERSION, appVersion)
            put(KEY_EXPORTED_AT_UTC, formatUtcTimestamp(exportedAtEpochMs))
            put(KEY_SETTINGS, settingsJson)
            put(KEY_BOOKMARKS, bookmarksJson)
        }

        return root.toString(2)
    }

    fun parse(rawJson: String): BackupParseResult {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return BackupParseResult.InvalidFormat("Backup file is empty.")
        }

        val root = try {
            JSONObject(trimmed)
        } catch (e: JSONException) {
            return BackupParseResult.InvalidFormat("Malformed JSON: ${e.message ?: "parse error"}")
        }

        val rawSchemaVersion = root.opt(KEY_SCHEMA_VERSION)
        val schemaVersion = when (rawSchemaVersion) {
            is Int -> rawSchemaVersion
            is Long -> rawSchemaVersion.toInt()
            is Number -> {
                val asDouble = rawSchemaVersion.toDouble()
                if (asDouble == asDouble.toInt().toDouble()) asDouble.toInt() else -1
            }
            else -> -1
        }
        if (schemaVersion < 1) {
            return BackupParseResult.InvalidFormat("Missing or invalid schemaVersion.")
        }
        if (schemaVersion > CURRENT_SCHEMA_VERSION) {
            return BackupParseResult.UnsupportedVersion(
                foundVersion = schemaVersion,
                maxSupportedVersion = CURRENT_SCHEMA_VERSION
            )
        }

        val settingsObj = root.opt(KEY_SETTINGS) as? JSONObject
            ?: return BackupParseResult.InvalidFormat("Missing or invalid 'settings' object.")

        val bookmarksRaw = root.opt(KEY_BOOKMARKS)
        val bookmarksArray = when (bookmarksRaw) {
            null, JSONObject.NULL -> JSONArray()
            is JSONArray -> bookmarksRaw
            else -> return BackupParseResult.InvalidFormat("Invalid 'bookmarks' array.")
        }

        val (parsedSettings, presentCount) = parseSettings(settingsObj)
        val parsedBookmarks = try {
            parseBookmarks(bookmarksArray)
        } catch (e: IllegalArgumentException) {
            return BackupParseResult.InvalidFormat(e.message ?: "Invalid bookmarks entry.")
        }

        val appVersion = root.optString(KEY_APP_VERSION, "").trim()
        val exportedAtUtc = root.optString(KEY_EXPORTED_AT_UTC, "").trim()

        return BackupParseResult.Success(
            BackupPayload(
                schemaVersion = schemaVersion,
                appVersion = appVersion,
                exportedAtUtc = exportedAtUtc,
                settings = parsedSettings,
                presentSettingsCount = presentCount,
                bookmarks = parsedBookmarks
            )
        )
    }

    suspend fun restoreToStorage(
        payload: BackupPayload,
        settingsRepository: SettingsRepository,
        browserDao: BrowserDao
    ): BackupRestoreSummary {
        settingsRepository.applyBackupSettings(payload.settings)

        var inserted = 0
        var skipped = 0
        for (bookmark in deduplicateBookmarks(payload.bookmarks)) {
            val existing = browserDao.getBookmarkByUrl(bookmark.url)
            if (existing != null) {
                skipped++
            } else {
                browserDao.upsertBookmark(
                    BookmarkEntity(
                        title = bookmark.title.ifBlank { bookmark.url },
                        url = bookmark.url,
                        folder = bookmark.folder.trim(),
                        createdAt = bookmark.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                    )
                )
                inserted++
            }
        }

        return BackupRestoreSummary(
            restoredSettingsCount = payload.presentSettingsCount,
            insertedBookmarksCount = inserted,
            skippedBookmarksCount = skipped
        )
    }

    /**
     * Pure helper for deduplicating a list of bookmarks by trimmed URL while preserving order.
     */
    fun deduplicateBookmarks(bookmarks: List<BackupBookmark>): List<BackupBookmark> {
        val seen = LinkedHashMap<String, BackupBookmark>()
        for (bookmark in bookmarks) {
            val cleanUrl = bookmark.url.trim()
            if (cleanUrl.isEmpty()) continue
            if (!seen.containsKey(cleanUrl)) {
                seen[cleanUrl] = bookmark.copy(
                    title = bookmark.title.trim().ifEmpty { cleanUrl },
                    url = cleanUrl
                )
            }
        }
        return seen.values.toList()
    }

    /**
     * Pure helper computing which incoming bookmarks should be inserted vs skipped against existing URLs.
     */
    fun partitionBookmarksForMerge(
        existingUrls: Set<String>,
        incoming: List<BackupBookmark>
    ): Pair<List<BackupBookmark>, Int> {
        val normalizedExisting = existingUrls.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val toInsert = mutableListOf<BackupBookmark>()
        var skipped = 0
        for (bookmark in deduplicateBookmarks(incoming)) {
            if (bookmark.url in normalizedExisting) {
                skipped++
            } else {
                toInsert.add(bookmark)
            }
        }
        return toInsert to skipped
    }

    private fun parseSettings(obj: JSONObject): Pair<BackupSettings, Int> {
        val defaults = BackupSettings()
        var presentCount = 0

        fun optIntSafe(key: String, defaultValue: Int): Int {
            val raw = obj.opt(key)
            if (raw is Number) {
                presentCount++
                return raw.toInt()
            }
            return defaultValue
        }

        fun optBooleanSafe(key: String, defaultValue: Boolean): Boolean {
            val raw = obj.opt(key)
            if (raw is Boolean) {
                presentCount++
                return raw
            }
            return defaultValue
        }

        val defaultThreadCount = optIntSafe(KEY_DEFAULT_THREAD_COUNT, defaults.defaultThreadCount)
            .coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        val maxConcurrent = optIntSafe(KEY_MAX_CONCURRENT_DOWNLOADS, defaults.maxConcurrentDownloads)
            .coerceIn(AppSettings.MIN_CONCURRENT, AppSettings.MAX_CONCURRENT)
        val speedLimit = optIntSafe(KEY_SPEED_LIMIT_KBPS, defaults.speedLimitKBps)
            .coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
        val maxRetries = optIntSafe(KEY_MAX_RETRIES, defaults.maxRetries)
            .coerceIn(AppSettings.MIN_RETRIES, AppSettings.MAX_RETRIES)
        val connectTimeout = optIntSafe(KEY_CONNECT_TIMEOUT_SEC, defaults.connectTimeoutSec)
            .coerceIn(AppSettings.MIN_CONNECT_TIMEOUT_SEC, AppSettings.MAX_CONNECT_TIMEOUT_SEC)

        val wifiOnly = optBooleanSafe(KEY_WIFI_ONLY, defaults.wifiOnly)
        val autoResume = optBooleanSafe(KEY_AUTO_RESUME_NETWORK, defaults.autoResumeOnNetworkRestore)
        val pauseLowBattery = optBooleanSafe(KEY_PAUSE_LOW_BATTERY, defaults.pauseOnLowBattery)
        val autoCategorize = optBooleanSafe(KEY_AUTO_CATEGORIZE, defaults.autoCategorizeFolders)
        val clipboardMonitor = optBooleanSafe(KEY_CLIPBOARD_MONITOR, defaults.clipboardMonitorEnabled)
        val adBlockDefault = optBooleanSafe(KEY_ADBLOCK_DEFAULT, defaults.adBlockerDefaultEnabled)
        val webDarkMode = optBooleanSafe(KEY_WEB_DARK_MODE, defaults.webDarkModeEnabled)
        val soundOnComplete = optBooleanSafe(KEY_SOUND_ON_COMPLETE, defaults.soundOnComplete)
        val amoledBlack = optBooleanSafe(KEY_AMOLED_BLACK, defaults.amoledBlack)
        val useDynamicColor = optBooleanSafe(KEY_USE_DYNAMIC_COLOR, defaults.useDynamicColor)
        val notifyUpdates = optBooleanSafe(KEY_NOTIFY_UPDATES, defaults.notifyUpdates)

        val whitelistRaw = obj.opt(KEY_ADBLOCK_WHITELIST)
        val whitelist = if (whitelistRaw is JSONArray) {
            presentCount++
            buildSet {
                for (i in 0 until whitelistRaw.length()) {
                    val domain = (whitelistRaw.opt(i) as? String)?.trim()?.lowercase(Locale.US)
                    if (!domain.isNullOrEmpty()) {
                        add(domain)
                    }
                }
            }
        } else {
            defaults.adBlockerWhitelistedDomains
        }

        val manualRulesRaw = obj.opt(KEY_ADBLOCK_MANUAL_RULES)
        val manualRules = if (manualRulesRaw is JSONArray) {
            presentCount++
            buildList {
                for (i in 0 until manualRulesRaw.length()) {
                    val rule = (manualRulesRaw.opt(i) as? String)
                        ?.let { AdBlockRuleParser.normalizeManualRule(it) }
                    if (rule != null && rule !in this) {
                        add(rule)
                    }
                }
            }
        } else {
            defaults.adBlockerManualRules
        }

        val subscriptionsRaw = obj.opt(KEY_ADBLOCK_SUBSCRIPTIONS)
        val subscriptions = if (subscriptionsRaw is JSONArray) {
            presentCount++
            val seenUrls = HashSet<String>()
            buildList {
                for (i in 0 until subscriptionsRaw.length()) {
                    val item = subscriptionsRaw.opt(i) as? JSONObject ?: continue
                    val url = (item.opt(KEY_ADBLOCK_SUB_URL) as? String)?.trim().orEmpty()
                    if (!AdBlockSubscriptionCodec.isValidSubscriptionUrl(url)) continue
                    if (!seenUrls.add(url.lowercase(Locale.US))) continue
                    val name = (item.opt(KEY_ADBLOCK_SUB_NAME) as? String)?.trim()?.ifEmpty { url } ?: url
                    val enabled = (item.opt(KEY_ADBLOCK_SUB_ENABLED) as? Boolean) ?: true
                    add(BackupAdBlockSubscription(name = name, url = url, enabled = enabled))
                }
            }
        } else {
            defaults.adBlockerSubscriptions
        }

        val enabledFilterListsRaw = obj.opt(KEY_ADBLOCK_ENABLED_FILTER_LISTS)
        val enabledFilterLists = if (enabledFilterListsRaw is JSONArray) {
            presentCount++
            linkedSetOf<String>().apply {
                for (i in 0 until enabledFilterListsRaw.length()) {
                    val id = (enabledFilterListsRaw.opt(i) as? String)?.trim().orEmpty()
                    if (id in AdBlockFilterListCatalog.VALID_IDS) {
                        add(id)
                    }
                }
            }
        } else {
            defaults.enabledFilterLists
        }

        val themeModeRaw = obj.opt(KEY_THEME_MODE) as? String
        val themeMode = if (themeModeRaw != null) {
            presentCount++
            AppThemeMode.entries.firstOrNull { it.name.equals(themeModeRaw.trim(), ignoreCase = true) }
                ?: defaults.themeMode
        } else {
            defaults.themeMode
        }

        val appLangRaw = obj.opt(KEY_APP_LANGUAGE) as? String
        val appLanguage = if (appLangRaw != null) {
            presentCount++
            AppLanguage.entries.firstOrNull { it.name.equals(appLangRaw.trim(), ignoreCase = true) }
                ?: defaults.appLanguage
        } else {
            defaults.appLanguage
        }

        val proxyTypeRaw = obj.opt(KEY_PROXY_TYPE) as? String
        val proxyType = if (proxyTypeRaw != null) {
            presentCount++
            ProxyType.entries.firstOrNull { it.name.equals(proxyTypeRaw.trim(), ignoreCase = true) }
                ?: defaults.proxyType
        } else {
            defaults.proxyType
        }

        val proxyHostRaw = obj.opt(KEY_PROXY_HOST) as? String
        val proxyHost = if (proxyHostRaw != null) {
            presentCount++
            proxyHostRaw.trim()
        } else {
            defaults.proxyHost
        }

        val proxyPort = optIntSafe(KEY_PROXY_PORT, defaults.proxyPort)
            .coerceIn(0, ProxyConfig.MAX_PORT)

        val proxyUsernameRaw = obj.opt(KEY_PROXY_USERNAME) as? String
        val proxyUsername = if (proxyUsernameRaw != null) {
            presentCount++
            proxyUsernameRaw.trim()
        } else {
            defaults.proxyUsername
        }

        val dohModeRaw = obj.opt(KEY_DOH_MODE) as? String
        val parsedDohMode = if (dohModeRaw != null) {
            presentCount++
            DohMode.entries.firstOrNull { it.name.equals(dohModeRaw.trim(), ignoreCase = true) }
                ?: defaults.dohMode
        } else {
            defaults.dohMode
        }

        val customDohUrlRaw = obj.opt(KEY_CUSTOM_DOH_URL) as? String
        val customDohUrl = if (customDohUrlRaw != null) {
            presentCount++
            val trimmed = customDohUrlRaw.trim()
            if (trimmed.isEmpty() || DohConfig.isValidCustomDohUrl(trimmed)) trimmed else ""
        } else {
            defaults.customDohUrl
        }

        val dohMode = if (parsedDohMode == DohMode.CUSTOM && !DohConfig.isValidCustomDohUrl(customDohUrl)) {
            DohMode.OFF
        } else {
            parsedDohMode
        }

        return BackupSettings(
            defaultThreadCount = defaultThreadCount,
            maxConcurrentDownloads = maxConcurrent,
            speedLimitKBps = speedLimit,
            maxRetries = maxRetries,
            connectTimeoutSec = connectTimeout,
            wifiOnly = wifiOnly,
            autoResumeOnNetworkRestore = autoResume,
            pauseOnLowBattery = pauseLowBattery,
            autoCategorizeFolders = autoCategorize,
            clipboardMonitorEnabled = clipboardMonitor,
            adBlockerDefaultEnabled = adBlockDefault,
            adBlockerWhitelistedDomains = whitelist,
            adBlockerManualRules = manualRules,
            adBlockerSubscriptions = subscriptions,
            enabledFilterLists = enabledFilterLists,
            webDarkModeEnabled = webDarkMode,
            soundOnComplete = soundOnComplete,
            themeMode = themeMode,
            amoledBlack = amoledBlack,
            useDynamicColor = useDynamicColor,
            appLanguage = appLanguage,
            notifyUpdates = notifyUpdates,
            proxyType = proxyType,
            proxyHost = proxyHost,
            proxyPort = proxyPort,
            proxyUsername = proxyUsername,
            dohMode = dohMode,
            customDohUrl = customDohUrl
        ) to presentCount
    }

    private fun parseBookmarks(array: JSONArray): List<BackupBookmark> {
        val parsed = mutableListOf<BackupBookmark>()
        for (i in 0 until array.length()) {
            val item = array.opt(i) as? JSONObject
                ?: throw IllegalArgumentException("Bookmark at index $i is not a JSON object.")
            val url = (item.opt(KEY_BOOKMARK_URL) as? String)?.trim().orEmpty()
            if (url.isEmpty()) continue
            val title = (item.opt(KEY_BOOKMARK_TITLE) as? String)?.trim()?.ifEmpty { url } ?: url
            val createdAt = when (val rawTs = item.opt(KEY_BOOKMARK_CREATED_AT)) {
                is Number -> rawTs.toLong().coerceAtLeast(0L)
                else -> 0L
            }
            val folder = (item.opt(KEY_BOOKMARK_FOLDER) as? String)?.trim().orEmpty().take(48)
            parsed.add(BackupBookmark(title = title, url = url, createdAt = createdAt, folder = folder))
        }
        return deduplicateBookmarks(parsed)
    }
}
