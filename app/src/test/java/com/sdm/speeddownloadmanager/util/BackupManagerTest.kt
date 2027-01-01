package com.sdm.speeddownloadmanager.util

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockFilterListCatalog
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockSubscription
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.local.DomainRuleEntity
import com.sdm.speeddownloadmanager.data.settings.AppLanguage
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.AppThemeMode
import com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine
import com.sdm.speeddownloadmanager.data.settings.DohConfig
import com.sdm.speeddownloadmanager.data.settings.DohMode
import com.sdm.speeddownloadmanager.data.settings.ProxyConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyType
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupManagerTest {

    private lateinit var app: Application
    private lateinit var database: AppDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun roundTripSerializeAndParse_preservesAllSettingsAndBookmarks_andExcludesTransientFields() {
        val originalSettings = AppSettings(
            defaultThreadCount = 8,
            maxConcurrentDownloads = 4,
            speedLimitKBps = 2048,
            maxRetries = 5,
            connectTimeoutSec = 35,
            wifiOnly = true,
            autoResumeOnNetworkRestore = false,
            pauseOnLowBattery = true,
            autoCategorizeFolders = false,
            clipboardMonitorEnabled = false,
            adBlockerDefaultEnabled = false,
            adBlockerWhitelistedDomains = setOf("example.com", "docs.android.com"),
            adBlockerManualRules = listOf("||ads.custom.test^", "@@||safe.custom.test^"),
            adBlockerSubscriptions = listOf(
                AdBlockSubscription(
                    id = "sub_1",
                    name = "EasyList Sample",
                    url = "https://filters.example.com/easylist.txt",
                    enabled = true,
                    ruleCount = 42,
                    lastUpdatedEpochMs = 1_735_000_000_000L
                )
            ),
            enabledFilterLists = setOf(
                AdBlockFilterListCatalog.ID_ADGUARD_DNS,
                AdBlockFilterListCatalog.ID_OISD_SMALL
            ),
            webDarkModeEnabled = true,
            soundOnComplete = false,
            themeMode = AppThemeMode.DARK,
            amoledBlack = true,
            useDynamicColor = true,
            appLanguage = AppLanguage.INDONESIAN,
            notifyUpdates = false,
            proxyType = ProxyType.HTTP,
            proxyHost = "proxy.example.com",
            proxyPort = 8080,
            proxyUsername = "proxyuser",
            dohMode = DohMode.CLOUDFLARE,
            customDohUrl = "https://dns.nextdns.io/abc123",
            // Sensitive secret & transient/device-local fields that must NEVER be exported
            proxyPassword = "UltraSecretProxyPassword123!",
            lastUpdateCheckMs = 1_700_000_000_000L,
            dismissedUpdateVersion = "1.9.9",
            customDownloadTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FSecret",
            customDownloadFolderLabel = "Download/Secret"
        )
        val originalBookmarks = listOf(
            BookmarkEntity(id = 1L, title = "Kotlin Docs", url = "https://kotlinlang.org", createdAt = 1_700_000_001_000L),
            BookmarkEntity(id = 2L, title = "Android Developers", url = "https://developer.android.com", createdAt = 1_700_000_002_000L)
        )

        val json = BackupManager.serialize(
            settings = originalSettings,
            bookmarks = originalBookmarks,
            appVersion = "1.1.0",
            exportedAtEpochMs = 1_735_689_600_000L // 2025-01-01T00:00:00Z
        )

        // Ensure transient, device-local, and sensitive secret keys are never serialized
        assertFalse(json.contains("customDownloadTreeUri"))
        assertFalse(json.contains("customDownloadFolderLabel"))
        assertFalse(json.contains("lastUpdateCheckMs"))
        assertFalse(json.contains("dismissedUpdateVersion"))
        assertFalse(json.contains("Download/Secret"))
        assertFalse(json.contains("proxyPassword"))
        assertFalse(json.contains("UltraSecretProxyPassword123!"))

        val parsed = BackupManager.parse(json)
        assertTrue("Expected BackupParseResult.Success, got $parsed", parsed is BackupParseResult.Success)
        val payload = (parsed as BackupParseResult.Success).payload

        assertEquals(BackupManager.CURRENT_SCHEMA_VERSION, payload.schemaVersion)
        assertEquals("1.1.0", payload.appVersion)
        assertEquals("2025-01-01T00:00:00Z", payload.exportedAtUtc)
        assertEquals(BackupSettings.EXPORTED_SETTINGS_COUNT, payload.presentSettingsCount)

        val restored = payload.settings
        assertEquals(8, restored.defaultThreadCount)
        assertEquals(4, restored.maxConcurrentDownloads)
        assertEquals(2048, restored.speedLimitKBps)
        assertEquals(5, restored.maxRetries)
        assertEquals(35, restored.connectTimeoutSec)
        assertEquals(true, restored.wifiOnly)
        assertEquals(false, restored.autoResumeOnNetworkRestore)
        assertEquals(true, restored.pauseOnLowBattery)
        assertEquals(false, restored.autoCategorizeFolders)
        assertEquals(false, restored.clipboardMonitorEnabled)
        assertEquals(false, restored.adBlockerDefaultEnabled)
        assertEquals(setOf("example.com", "docs.android.com"), restored.adBlockerWhitelistedDomains)
        assertEquals(listOf("||ads.custom.test^", "@@||safe.custom.test^"), restored.adBlockerManualRules)
        assertEquals(1, restored.adBlockerSubscriptions.size)
        assertEquals("EasyList Sample", restored.adBlockerSubscriptions[0].name)
        assertEquals("https://filters.example.com/easylist.txt", restored.adBlockerSubscriptions[0].url)
        assertEquals(true, restored.adBlockerSubscriptions[0].enabled)
        assertEquals(
            setOf(
                AdBlockFilterListCatalog.ID_ADGUARD_DNS,
                AdBlockFilterListCatalog.ID_OISD_SMALL
            ),
            restored.enabledFilterLists
        )
        assertEquals(true, restored.webDarkModeEnabled)
        assertEquals(false, restored.soundOnComplete)
        assertEquals(AppThemeMode.DARK, restored.themeMode)
        assertEquals(true, restored.amoledBlack)
        assertEquals(true, restored.useDynamicColor)
        assertEquals(AppLanguage.INDONESIAN, restored.appLanguage)
        assertEquals(false, restored.notifyUpdates)
        assertEquals(ProxyType.HTTP, restored.proxyType)
        assertEquals("proxy.example.com", restored.proxyHost)
        assertEquals(8080, restored.proxyPort)
        assertEquals("proxyuser", restored.proxyUsername)
        assertEquals(DohMode.CLOUDFLARE, restored.dohMode)
        assertEquals("https://dns.nextdns.io/abc123", restored.customDohUrl)

        assertEquals(2, payload.bookmarks.size)
        assertEquals("Kotlin Docs", payload.bookmarks[0].title)
        assertEquals("https://kotlinlang.org", payload.bookmarks[0].url)
        assertEquals(1_700_000_001_000L, payload.bookmarks[0].createdAt)
        assertEquals("Android Developers", payload.bookmarks[1].title)
        assertEquals("https://developer.android.com", payload.bookmarks[1].url)
    }

    @Test
    fun bookmarkDeduplication_deduplicatesInBackupAndSkipsExistingUrlsOnRestore() = runTest {
        val browserDao = database.browserDao()
        val settingsRepository = SettingsRepository(app)

        // Pre-populate an existing bookmark that should not be duplicated or overwritten
        browserDao.upsertBookmark(
            BookmarkEntity(
                title = "Existing Kotlin",
                url = "https://kotlinlang.org",
                createdAt = 1_600_000_000_000L
            )
        )

        // Backup contains duplicates within the file AND a URL already in Room
        val incomingJson = """
            {
              "schemaVersion": 1,
              "appVersion": "1.1.0",
              "exportedAtUtc": "2026-01-10T12:00:00Z",
              "settings": {
                "defaultThreadCount": 6,
                "wifiOnly": true
              },
              "bookmarks": [
                { "title": "Duplicate Existing", "url": "https://kotlinlang.org", "createdAt": 1700000001000 },
                { "title": "GitHub", "url": "https://github.com", "createdAt": 1700000002000 },
                { "title": "GitHub Duplicate In File", "url": "https://github.com", "createdAt": 1700000003000 },
                { "title": "Android", "url": "https://android.com", "createdAt": 1700000004000 }
              ]
            }
        """.trimIndent()

        val parseResult = BackupManager.parse(incomingJson)
        assertTrue(parseResult is BackupParseResult.Success)
        val payload = (parseResult as BackupParseResult.Success).payload
        // Deduplicated within file: 3 unique URLs
        assertEquals(3, payload.bookmarks.size)

        val summary = BackupManager.restoreToStorage(
            payload = payload,
            settingsRepository = settingsRepository,
            browserDao = browserDao
        )

        assertEquals(2, summary.restoredSettingsCount)
        assertEquals(2, summary.insertedBookmarksCount)
        assertEquals(1, summary.skippedBookmarksCount)

        val allStored = browserDao.getAllBookmarks()
        assertEquals(3, allStored.size)
        val kotlinBookmark = allStored.first { it.url == "https://kotlinlang.org" }
        assertEquals("Existing Kotlin", kotlinBookmark.title)
        assertTrue(allStored.any { it.url == "https://github.com" && it.title == "GitHub" })
        assertTrue(allStored.any { it.url == "https://android.com" && it.title == "Android" })
    }

    @Test
    fun parse_rejectsMalformedEmptyAndStructurallyInvalidJson() {
        val invalidPayloads = listOf(
            "",
            "   ",
            "{not valid json",
            "[1, 2, 3]",
            """{"appVersion":"1.1.0","settings":{},"bookmarks":[]}""", // missing schemaVersion
            """{"schemaVersion":0,"settings":{},"bookmarks":[]}""", // invalid schemaVersion <= 0
            """{"schemaVersion":"1","settings":{},"bookmarks":[]}""", // non-numeric schemaVersion
            """{"schemaVersion":1,"bookmarks":[]}""", // missing settings object
            """{"schemaVersion":1,"settings":"oops","bookmarks":[]}""", // settings wrong type
            """{"schemaVersion":1,"settings":{},"bookmarks":"not-an-array"}""", // bookmarks wrong type
            """{"schemaVersion":1,"settings":{},"bookmarks":["not-an-object"]}""" // bookmark entry wrong type
        )

        for (raw in invalidPayloads) {
            val result = BackupManager.parse(raw)
            assertTrue(
                "Expected InvalidFormat for input '$raw', got $result",
                result is BackupParseResult.InvalidFormat
            )
        }
    }

    @Test
    fun parse_rejectsUnsupportedFutureSchemaVersion() {
        val futureJson = """
            {
              "schemaVersion": 99,
              "appVersion": "9.0.0",
              "exportedAtUtc": "2030-01-01T00:00:00Z",
              "settings": {},
              "bookmarks": []
            }
        """.trimIndent()

        val result = BackupManager.parse(futureJson)
        assertTrue(result is BackupParseResult.UnsupportedVersion)
        val unsupported = result as BackupParseResult.UnsupportedVersion
        assertEquals(99, unsupported.foundVersion)
        assertEquals(BackupManager.CURRENT_SCHEMA_VERSION, unsupported.maxSupportedVersion)
    }

    @Test
    fun parse_toleratesUnknownTopLevelSettingsAndBookmarkFields_andClampsOutOfRangeValues() {
        val jsonWithExtras = """
            {
              "schemaVersion": 1,
              "appVersion": "1.2.0",
              "exportedAtUtc": "2026-05-01T08:30:00Z",
              "futureTopLevelFlag": true,
              "futureNestedObject": { "a": 1, "b": "two" },
              "settings": {
                "defaultThreadCount": 999,
                "maxConcurrentDownloads": -5,
                "speedLimitKBps": 512,
                "themeMode": "FUTURE_NEON_THEME",
                "appLanguage": "ENGLISH",
                "unknownSettingKey": "ignored-safely",
                "anotherUnknownNumber": 42
              },
              "bookmarks": [
                {
                  "title": "Example",
                  "url": "https://example.org",
                  "createdAt": 1700000005000,
                  "faviconBase64": "ignored-future-field",
                  "folderId": 7
                }
              ]
            }
        """.trimIndent()

        val result = BackupManager.parse(jsonWithExtras)
        assertTrue("Expected Success with unknown fields, got $result", result is BackupParseResult.Success)
        val payload = (result as BackupParseResult.Success).payload

        assertEquals(AppSettings.MAX_THREADS, payload.settings.defaultThreadCount)
        assertEquals(AppSettings.MIN_CONCURRENT, payload.settings.maxConcurrentDownloads)
        assertEquals(512, payload.settings.speedLimitKBps)
        // Unknown future enum falls back safely to default SYSTEM
        assertEquals(AppThemeMode.SYSTEM, payload.settings.themeMode)
        assertEquals(AppLanguage.ENGLISH, payload.settings.appLanguage)
        assertEquals(5, payload.presentSettingsCount)

        assertEquals(1, payload.bookmarks.size)
        assertEquals("Example", payload.bookmarks[0].title)
        assertEquals("https://example.org", payload.bookmarks[0].url)
    }

    @Test
    fun defaultBackupFileName_formatsYyyyMmDdJsonPattern() {
        val fileName = BackupManager.defaultBackupFileName(1_735_689_600_000L)
        assertTrue(
            "Expected sdm-backup-YYYYMMDD.json pattern, got $fileName",
            Regex("^sdm-backup-\\d{8}\\.json$").matches(fileName)
        )
    }

    @Test
    fun fullStorageRoundTrip_exportsRestoresDataStoreBookmarksWhitelistAndFilterListsWithoutProxyPassword() = runBlocking {
        val settingsRepository = SettingsRepository(app)
        val browserDao = database.browserDao()

        try {
            // 1. Seed live DataStore settings (including AdBlock whitelist, manual rules, subscriptions, and proxyPassword)
            settingsRepository.setDefaultThreadCount(12)
            settingsRepository.setMaxConcurrentDownloads(4)
            settingsRepository.setWifiOnly(true)
            settingsRepository.addAdBlockerWhitelistDomain("trusted.example.com")
            settingsRepository.addAdBlockerWhitelistDomain("news.example.org")
            settingsRepository.setAdBlockerManualRules(listOf("||ads.local.test^", "@@||ok.local.test^"))
            settingsRepository.setAdBlockerSubscriptions(
                listOf(
                    AdBlockSubscription(
                        id = "sub_custom_1",
                        name = "Custom Hosts",
                        url = "https://filters.example.net/hosts.txt",
                        enabled = true,
                        ruleCount = 10,
                        lastUpdatedEpochMs = 1_735_000_000_000L
                    )
                )
            )
            settingsRepository.setProxyConfig(
                ProxyConfig(
                    type = ProxyType.HTTP,
                    host = "proxy.internal.test",
                    port = 8888,
                    username = "tester",
                    password = "DoNotExportThisSecretPassword!"
                )
            )
            settingsRepository.setDohConfig(
                DohConfig(
                    mode = DohMode.CUSTOM,
                    customUrl = "https://dns.quad9.net/dns-query"
                )
            )

            // Wait for DataStore StateFlow to reflect seeded values
            val seeded = withTimeout(5.seconds) {
                settingsRepository.settingsFlow.first {
                    it.defaultThreadCount == 12 &&
                        it.proxyPassword == "DoNotExportThisSecretPassword!" &&
                        it.adBlockerSubscriptions.size == 1
                }
            }

            browserDao.upsertBookmark(
                BookmarkEntity(title = "Docs", url = "https://docs.example.com", createdAt = 1_700_000_100_000L)
            )
            browserDao.upsertBookmark(
                BookmarkEntity(title = "Repo", url = "https://code.example.com", createdAt = 1_700_000_200_000L)
            )

            // 2. Export JSON from live storage and assert proxyPassword is NEVER written
            val exportedJson = BackupManager.serialize(
                settings = seeded,
                bookmarks = browserDao.getAllBookmarks(),
                appVersion = "1.1.0"
            )
            assertFalse("proxyPassword key must never appear in backup JSON", exportedJson.contains("proxyPassword"))
            assertFalse(
                "Plaintext proxy password value must never appear in backup JSON",
                exportedJson.contains("DoNotExportThisSecretPassword!")
            )

            // 3. Wipe/mutate live DataStore & Room bookmarks
            settingsRepository.resetToDefaults()
            withTimeout(5.seconds) {
                settingsRepository.settingsFlow.first {
                    it.defaultThreadCount == AppSettings.DEFAULT_THREAD_COUNT &&
                        it.adBlockerWhitelistedDomains.isEmpty() &&
                        it.adBlockerSubscriptions.isEmpty()
                }
            }
            browserDao.deleteBookmarkByUrl("https://docs.example.com")
            browserDao.deleteBookmarkByUrl("https://code.example.com")
            assertTrue(browserDao.getAllBookmarks().isEmpty())

            // 4. Parse and restore into live storage
            val parsed = BackupManager.parse(exportedJson)
            assertTrue(parsed is BackupParseResult.Success)
            val payload = (parsed as BackupParseResult.Success).payload

            val summary1 = BackupManager.restoreToStorage(
                payload = payload,
                settingsRepository = settingsRepository,
                browserDao = browserDao
            )
            assertEquals(2, summary1.insertedBookmarksCount)
            assertEquals(0, summary1.skippedBookmarksCount)

            val restored = withTimeout(5.seconds) {
                settingsRepository.settingsFlow.first {
                    it.defaultThreadCount == 12 &&
                        it.adBlockerWhitelistedDomains.contains("trusted.example.com") &&
                        it.adBlockerSubscriptions.size == 1
                }
            }

            assertEquals(12, restored.defaultThreadCount)
            assertEquals(4, restored.maxConcurrentDownloads)
            assertTrue(restored.wifiOnly)
            assertEquals(setOf("trusted.example.com", "news.example.org"), restored.adBlockerWhitelistedDomains)
            assertEquals(listOf("||ads.local.test^", "@@||ok.local.test^"), restored.adBlockerManualRules)
            assertEquals(1, restored.adBlockerSubscriptions.size)
            assertEquals("https://filters.example.net/hosts.txt", restored.adBlockerSubscriptions[0].url)
            assertEquals(ProxyType.HTTP, restored.proxyType)
            assertEquals("proxy.internal.test", restored.proxyHost)
            assertEquals(8888, restored.proxyPort)
            assertEquals("tester", restored.proxyUsername)
            assertEquals("", restored.proxyPassword)
            assertEquals(DohMode.CUSTOM, restored.dohMode)
            assertEquals("https://dns.quad9.net/dns-query", restored.customDohUrl)

            // 5. Re-importing the exact same backup must deduplicate bookmarks with zero duplicate rows
            val summary2 = BackupManager.restoreToStorage(
                payload = payload,
                settingsRepository = settingsRepository,
                browserDao = browserDao
            )
            assertEquals(0, summary2.insertedBookmarksCount)
            assertEquals(2, summary2.skippedBookmarksCount)
            assertEquals(2, browserDao.getAllBookmarks().size)
        } finally {
            settingsRepository.resetToDefaults()
        }
    }

    @Test
    fun corruptAndFutureSchemaPayloads_rejectWithoutPartialOverwriteOfExistingStorage() = runBlocking {
        val settingsRepository = SettingsRepository(app)
        val browserDao = database.browserDao()

        try {
            settingsRepository.setDefaultThreadCount(10)
            settingsRepository.addAdBlockerWhitelistDomain("keepme.example.com")
            withTimeout(5.seconds) {
                settingsRepository.settingsFlow.first {
                    it.defaultThreadCount == 10 &&
                        it.adBlockerWhitelistedDomains.contains("keepme.example.com")
                }
            }
            browserDao.upsertBookmark(
                BookmarkEntity(title = "Keep Me", url = "https://keepme.example.com", createdAt = 1_700_000_000_000L)
            )

            // Attempt parsing corrupt JSON and unsupported future schemaVersion
            val corruptResult = BackupManager.parse("""{"schemaVersion":1,"settings":{"defaultThreadCount":1},"bookmarks":[""")
            assertTrue(corruptResult is BackupParseResult.InvalidFormat)

            val futureResult = BackupManager.parse(
                """{"schemaVersion":42,"settings":{"defaultThreadCount":1},"bookmarks":[{"title":"X","url":"https://x.test","createdAt":1}]}"""
            )
            assertTrue(futureResult is BackupParseResult.UnsupportedVersion)

            // Verify existing DataStore & Room state is completely untouched
            val current = settingsRepository.currentSettings
            assertEquals(10, current.defaultThreadCount)
            assertTrue(current.adBlockerWhitelistedDomains.contains("keepme.example.com"))
            val storedBookmarks = browserDao.getAllBookmarks()
            assertEquals(1, storedBookmarks.size)
            assertEquals("https://keepme.example.com", storedBookmarks.single().url)
        } finally {
            settingsRepository.resetToDefaults()
        }
    }

    @Test
    fun legacyBackupWithoutAmoledBlackKey_defaultsToFalseAndPersistsCleanly() = runBlocking {
        val settingsRepository = SettingsRepository(app)
        val browserDao = database.browserDao()

        try {
            // Enable AMOLED black in live storage first
            settingsRepository.setThemeMode(AppThemeMode.DARK)
            settingsRepository.setAmoledBlack(true)
            val beforeRestore = settingsRepository.readCurrentSettings()
            assertEquals(AppThemeMode.DARK, beforeRestore.themeMode)
            assertTrue(beforeRestore.amoledBlack)

            // Parse an older schema v1 backup JSON that omits "amoledBlack"
            val legacyBackupJson = """
                {
                  "schemaVersion": 1,
                  "appVersion": "1.0.9",
                  "exportedAtUtc": "2025-12-01T00:00:00Z",
                  "settings": {
                    "themeMode": "DARK",
                    "useDynamicColor": true
                  },
                  "bookmarks": []
                }
            """.trimIndent()

            val parseResult = BackupManager.parse(legacyBackupJson)
            assertTrue(parseResult is BackupParseResult.Success)
            val payload = (parseResult as BackupParseResult.Success).payload
            assertEquals(AppThemeMode.DARK, payload.settings.themeMode)
            assertTrue(payload.settings.useDynamicColor)
            assertFalse(payload.settings.amoledBlack)
            assertEquals(2, payload.presentSettingsCount)

            // Restoring the legacy backup resets amoledBlack to its safe default (false)
            BackupManager.restoreToStorage(
                payload = payload,
                settingsRepository = settingsRepository,
                browserDao = browserDao
            )
            val afterRestore = settingsRepository.readCurrentSettings()
            assertEquals(AppThemeMode.DARK, afterRestore.themeMode)
            assertTrue(afterRestore.useDynamicColor)
            assertFalse(afterRestore.amoledBlack)
            assertEquals(DohMode.OFF, afterRestore.dohMode)
            assertEquals("", afterRestore.customDohUrl)
        } finally {
            settingsRepository.resetToDefaults()
        }
    }

    @Test
    fun legacyBackupWithoutDohKeys_defaultsToOffAndSanitizesInvalidCustomDoh() = runBlocking {
        val settingsRepository = SettingsRepository(app)
        val browserDao = database.browserDao()

        try {
            // Seed active DoH in live storage first
            settingsRepository.setDohConfig(
                DohConfig(mode = DohMode.CLOUDFLARE, customUrl = "https://dns.example.org/dns-query")
            )
            assertEquals(DohMode.CLOUDFLARE, settingsRepository.readCurrentSettings().dohMode)

            // Legacy v1.1.0 backup JSON omitting dohMode and customDohUrl
            val legacyJson = """
                {
                  "schemaVersion": 1,
                  "appVersion": "1.1.0",
                  "exportedAtUtc": "2026-01-01T00:00:00Z",
                  "settings": {
                    "defaultThreadCount": 6,
                    "proxyType": "NONE"
                  },
                  "bookmarks": []
                }
            """.trimIndent()

            val parsedLegacy = BackupManager.parse(legacyJson)
            assertTrue(parsedLegacy is BackupParseResult.Success)
            val legacyPayload = (parsedLegacy as BackupParseResult.Success).payload
            assertEquals(DohMode.OFF, legacyPayload.settings.dohMode)
            assertEquals("", legacyPayload.settings.customDohUrl)
            assertEquals(setOf(AdBlockFilterListCatalog.ID_ADGUARD_DNS), legacyPayload.settings.enabledFilterLists)
            assertEquals(2, legacyPayload.presentSettingsCount)

            BackupManager.restoreToStorage(legacyPayload, settingsRepository, browserDao)
            val restoredLegacy = settingsRepository.readCurrentSettings()
            assertEquals(DohMode.OFF, restoredLegacy.dohMode)
            assertEquals("", restoredLegacy.customDohUrl)
            assertEquals(setOf(AdBlockFilterListCatalog.ID_ADGUARD_DNS), restoredLegacy.enabledFilterLists)

            // Backup with CUSTOM mode + insecure HTTP customDohUrl must sanitize safely to OFF
            val invalidDohJson = """
                {
                  "schemaVersion": 1,
                  "appVersion": "1.2.0",
                  "exportedAtUtc": "2026-02-01T00:00:00Z",
                  "settings": {
                    "dohMode": "CUSTOM",
                    "customDohUrl": "http://insecure.example.com/dns-query"
                  },
                  "bookmarks": []
                }
            """.trimIndent()
            val parsedInvalid = BackupManager.parse(invalidDohJson)
            assertTrue(parsedInvalid is BackupParseResult.Success)
            val invalidPayload = (parsedInvalid as BackupParseResult.Success).payload
            assertEquals(DohMode.OFF, invalidPayload.settings.dohMode)
            assertEquals("", invalidPayload.settings.customDohUrl)
        } finally {
            settingsRepository.resetToDefaults()
        }
    }

    @Test
    fun schemaV2RoundTrip_preservesNewSettingsAndDomainRules_andNeverExportsProxyPassword() = runBlocking {
        val settingsRepository = SettingsRepository(app)
        val browserDao = database.browserDao()
        val domainRuleDao = database.domainRuleDao()

        try {
            val v2Settings = AppSettings(
                autoOrganizeByFileType = true,
                autoOrganizeByGroup = true,
                universalBrowserCookieSync = true,
                scheduledSpeedLimitEnabled = true,
                scheduledSpeedLimitKBps = 4096,
                scheduledSpeedStartMinute = 9 * 60 + 30,
                scheduledSpeedEndMinute = 22 * 60 + 15,
                proxyType = ProxyType.SOCKS5,
                proxyHost = "socks.example.net",
                proxyPort = 1080,
                proxyUsername = "user_v2",
                proxyPassword = "TopSecretPasswordV2!"
            )
            val originalRules = listOf(
                DomainRuleEntity(
                    hostPattern = "YOUTUBE.COM",
                    threadCount = 8,
                    speedLimitKbps = 5000,
                    targetSubdir = "Videos/YouTube",
                    customHeadersJson = """{"X-Test":"1"}""",
                    useBrowserCookies = true,
                    enabled = true
                ),
                DomainRuleEntity(
                    hostPattern = "*.pixeldrain.com",
                    threadCount = 4,
                    speedLimitKbps = 0,
                    targetSubdir = "Archives",
                    customHeadersJson = "",
                    useBrowserCookies = false,
                    enabled = false
                )
            )

            val json = BackupManager.serialize(
                settings = v2Settings,
                bookmarks = emptyList(),
                appVersion = "1.6.0",
                exportedAtEpochMs = 1_767_225_600_000L,
                domainRules = originalRules
            )

            assertFalse(json.contains("proxyPassword"))
            assertFalse(json.contains("TopSecretPasswordV2!"))

            val parsed = BackupManager.parse(json)
            assertTrue(parsed is BackupParseResult.Success)
            val payload = (parsed as BackupParseResult.Success).payload
            assertEquals(2, payload.schemaVersion)
            assertEquals(BackupSettings.EXPORTED_SETTINGS_COUNT, payload.presentSettingsCount)
            assertTrue(payload.settings.autoOrganizeByFileType)
            assertTrue(payload.settings.autoOrganizeByGroup)
            assertTrue(payload.settings.universalBrowserCookieSync)
            assertTrue(payload.settings.scheduledSpeedLimitEnabled)
            assertEquals(4096, payload.settings.scheduledSpeedLimitKBps)
            assertEquals(9 * 60 + 30, payload.settings.scheduledSpeedStartMinute)
            assertEquals(22 * 60 + 15, payload.settings.scheduledSpeedEndMinute)

            assertEquals(2, payload.domainRules.size)
            assertEquals("youtube.com", payload.domainRules[0].hostPattern)
            assertEquals(8, payload.domainRules[0].threadCount)
            assertEquals(5000, payload.domainRules[0].speedLimitKbps)
            assertEquals("Videos/YouTube", payload.domainRules[0].targetSubdir)
            assertTrue(payload.domainRules[0].useBrowserCookies)
            assertTrue(payload.domainRules[0].enabled)
            assertEquals("*.pixeldrain.com", payload.domainRules[1].hostPattern)
            assertFalse(payload.domainRules[1].enabled)

            // Seed an existing rule for youtube.com to verify upsert-by-hostPattern
            domainRuleDao.upsertRule(
                DomainRuleEntity(
                    hostPattern = "youtube.com",
                    threadCount = 2,
                    speedLimitKbps = 500,
                    targetSubdir = "OldFolder",
                    useBrowserCookies = false,
                    enabled = false
                )
            )

            val summary = BackupManager.restoreToStorage(
                payload = payload,
                settingsRepository = settingsRepository,
                browserDao = browserDao,
                domainRuleDao = domainRuleDao
            )
            assertEquals(2, summary.restoredDomainRulesCount)

            val storedSettings = settingsRepository.readCurrentSettings()
            assertTrue(storedSettings.autoOrganizeByFileType)
            assertTrue(storedSettings.autoOrganizeByGroup)
            assertTrue(storedSettings.universalBrowserCookieSync)
            assertTrue(storedSettings.scheduledSpeedLimitEnabled)
            assertEquals(4096, storedSettings.scheduledSpeedLimitKBps)
            assertEquals(9 * 60 + 30, storedSettings.scheduledSpeedStartMinute)
            assertEquals(22 * 60 + 15, storedSettings.scheduledSpeedEndMinute)
            assertEquals("", storedSettings.proxyPassword)

            val storedRules = domainRuleDao.getAllRules()
            assertEquals(2, storedRules.size)
            val ytRule = domainRuleDao.getRuleByPattern("youtube.com")!!
            assertEquals(8, ytRule.threadCount)
            assertEquals(5000, ytRule.speedLimitKbps)
            assertEquals("Videos/YouTube", ytRule.targetSubdir)
            assertTrue(ytRule.useBrowserCookies)
            assertTrue(ytRule.enabled)
        } finally {
            settingsRepository.resetToDefaults()
        }
    }

    @Test
    fun parse_schemaV1BackwardCompatibility_defaultsNewFieldsAndEmptyDomainRules() = runBlocking {
        val settingsRepository = SettingsRepository(app)
        val browserDao = database.browserDao()
        val domainRuleDao = database.domainRuleDao()

        try {
            val v1Json = """
                {
                  "schemaVersion": 1,
                  "appVersion": "1.5.0",
                  "exportedAtUtc": "2026-06-01T00:00:00Z",
                  "settings": {
                    "defaultThreadCount": 6,
                    "wifiOnly": true
                  },
                  "bookmarks": [
                    { "title": "Example", "url": "https://example.com", "createdAt": 1700000000000 }
                  ]
                }
            """.trimIndent()

            val result = BackupManager.parse(v1Json)
            assertTrue(result is BackupParseResult.Success)
            val payload = (result as BackupParseResult.Success).payload
            assertEquals(1, payload.schemaVersion)
            assertEquals(6, payload.settings.defaultThreadCount)
            assertTrue(payload.settings.wifiOnly)
            assertFalse(payload.settings.autoOrganizeByFileType)
            assertFalse(payload.settings.autoOrganizeByGroup)
            assertFalse(payload.settings.universalBrowserCookieSync)
            assertFalse(payload.settings.scheduledSpeedLimitEnabled)
            assertEquals(0, payload.settings.scheduledSpeedLimitKBps)
            assertEquals(AppSettings.DEFAULT_SCHEDULED_SPEED_START_MINUTE, payload.settings.scheduledSpeedStartMinute)
            assertEquals(AppSettings.DEFAULT_SCHEDULED_SPEED_END_MINUTE, payload.settings.scheduledSpeedEndMinute)
            assertTrue(payload.domainRules.isEmpty())

            val summary = BackupManager.restoreToStorage(
                payload = payload,
                settingsRepository = settingsRepository,
                browserDao = browserDao,
                domainRuleDao = domainRuleDao
            )
            assertEquals(2, summary.restoredSettingsCount)
            assertEquals(1, summary.insertedBookmarksCount)
            assertEquals(0, summary.restoredDomainRulesCount)
        } finally {
            settingsRepository.resetToDefaults()
        }
    }

    @Test
    fun parse_sanitizesInvalidDomainRulesAndClampsScheduledSpeedRanges() {
        val dirtyV2Json = """
            {
              "schemaVersion": 2,
              "appVersion": "1.6.0",
              "exportedAtUtc": "2027-01-01T00:00:00Z",
              "settings": {
                "scheduledSpeedLimitEnabled": true,
                "scheduledSpeedLimitKBps": 9999999,
                "scheduledSpeedStartMinute": -42,
                "scheduledSpeedEndMinute": 2000
              },
              "bookmarks": [],
              "domainRules": [
                {
                  "hostPattern": "   not a valid host!!  ",
                  "threadCount": 8
                },
                {
                  "hostPattern": "https://CDN.Example.COM/path?q=1",
                  "threadCount": 99,
                  "speedLimitKbps": -50,
                  "targetSubdir": "../../secret/MyFolder",
                  "customHeadersJson": "not-json-at-all",
                  "useBrowserCookies": true,
                  "enabled": true
                },
                {
                  "hostPattern": "cdn.example.com",
                  "threadCount": 2,
                  "speedLimitKbps": 100
                }
              ]
            }
        """.trimIndent()

        val result = BackupManager.parse(dirtyV2Json)
        assertTrue(result is BackupParseResult.Success)
        val payload = (result as BackupParseResult.Success).payload

        // Clamped scheduled speed ranges
        assertEquals(AppSettings.MAX_SPEED_LIMIT_KBPS, payload.settings.scheduledSpeedLimitKBps)
        assertEquals(0, payload.settings.scheduledSpeedStartMinute)
        assertEquals(1439, payload.settings.scheduledSpeedEndMinute)

        // Invalid host skipped, duplicate hostPattern deduplicated (first wins)
        assertEquals(1, payload.domainRules.size)
        val rule = payload.domainRules.single()
        assertEquals("cdn.example.com", rule.hostPattern)
        assertEquals(AppSettings.MAX_THREADS, rule.threadCount)
        assertEquals(0, rule.speedLimitKbps)
        assertFalse(rule.targetSubdir.contains(".."))
        assertEquals("", rule.customHeadersJson)
        assertTrue(rule.useBrowserCookies)
    }

    @Test
    fun serializeAndParse_roundTripsBrowserProSettingsAndSanitizesInvalidCustomSearch() {
        val settings = AppSettings(
            browserSearchEngine = BrowserSearchEngine.CUSTOM,
            customSearchEngineUrl = "https://kagi.com/search?q=%s",
            desktopModeDomains = setOf("WWW.GitHub.com", "docs.kotlinlang.org"),
            jsDisabledDomains = setOf("https://www.noisy.example/path", "ads.test")
        )

        val json = BackupManager.serialize(
            settings = settings,
            bookmarks = emptyList(),
            appVersion = "1.6.0",
            exportedAtEpochMs = 1_767_225_600_000L
        )
        val parsed = BackupManager.parse(json)
        assertTrue(parsed is BackupParseResult.Success)
        val payload = (parsed as BackupParseResult.Success).payload
        assertEquals(BackupManager.CURRENT_SCHEMA_VERSION, payload.schemaVersion)
        assertEquals(BackupSettings.EXPORTED_SETTINGS_COUNT, payload.presentSettingsCount)

        assertEquals(BrowserSearchEngine.CUSTOM, payload.settings.searchEngine)
        assertEquals("https://kagi.com/search?q=%s", payload.settings.customSearchEngineUrl)
        assertEquals(setOf("github.com", "docs.kotlinlang.org"), payload.settings.desktopModeDomains)
        assertEquals(setOf("noisy.example", "ads.test"), payload.settings.jsDisabledDomains)

        // Invalid custom search URL in backup safely falls back to GOOGLE
        val invalidCustomJson = """
            {
              "schemaVersion": 2,
              "appVersion": "1.6.0",
              "exportedAtUtc": "2027-01-01T00:00:00Z",
              "settings": {
                "searchEngine": "CUSTOM",
                "customSearchEngineUrl": "http://insecure.example.com/search?q=noplaceholder"
              },
              "bookmarks": []
            }
        """.trimIndent()
        val fallbackResult = BackupManager.parse(invalidCustomJson) as BackupParseResult.Success
        assertEquals(BrowserSearchEngine.GOOGLE, fallbackResult.payload.settings.searchEngine)
        assertEquals("", fallbackResult.payload.settings.customSearchEngineUrl)
    }

    @Test
    fun parse_v1AndLegacyV2WithoutBrowserProFields_usesSafeDefaults() {
        val legacyV1Json = """
            {
              "schemaVersion": 1,
              "appVersion": "1.5.0",
              "exportedAtUtc": "2026-01-01T00:00:00Z",
              "settings": {
                "defaultThreadCount": 6
              },
              "bookmarks": []
            }
        """.trimIndent()

        val result = BackupManager.parse(legacyV1Json) as BackupParseResult.Success
        assertEquals(1, result.payload.presentSettingsCount)
        assertEquals(BrowserSearchEngine.GOOGLE, result.payload.settings.searchEngine)
        assertEquals("", result.payload.settings.customSearchEngineUrl)
        assertTrue(result.payload.settings.desktopModeDomains.isEmpty())
        assertTrue(result.payload.settings.jsDisabledDomains.isEmpty())
        assertTrue(result.payload.settings.searchSuggestionsEnabled)
        assertFalse(result.payload.settings.browserToolbarAtBottom)
        assertEquals(AppSettings.DEFAULT_BROWSER_TEXT_ZOOM, result.payload.settings.browserTextZoomPercent)
    }

    @Test
    fun serializeAndParse_roundTripsPhase5BrowserExperienceSettingsAndClampsTextZoom() {
        val settings = AppSettings(
            searchSuggestionsEnabled = false,
            browserToolbarAtBottom = true,
            browserTextZoomPercent = 135
        )

        val json = BackupManager.serialize(
            settings = settings,
            bookmarks = emptyList(),
            appVersion = "1.6.0",
            exportedAtEpochMs = 1_767_225_600_000L
        )
        val parsed = BackupManager.parse(json) as BackupParseResult.Success
        assertEquals(BackupManager.CURRENT_SCHEMA_VERSION, parsed.payload.schemaVersion)
        assertEquals(BackupSettings.EXPORTED_SETTINGS_COUNT, parsed.payload.presentSettingsCount)
        assertEquals(42, BackupSettings.EXPORTED_SETTINGS_COUNT)
        assertFalse(parsed.payload.settings.searchSuggestionsEnabled)
        assertTrue(parsed.payload.settings.browserToolbarAtBottom)
        assertEquals(135, parsed.payload.settings.browserTextZoomPercent)

        // Out-of-range text zoom values in backup JSON are safely clamped to 75..200
        val outOfRangeZoomJson = """
            {
              "schemaVersion": 2,
              "appVersion": "1.6.0",
              "exportedAtUtc": "2027-01-01T00:00:00Z",
              "settings": {
                "browserTextZoomPercent": 999
              },
              "bookmarks": []
            }
        """.trimIndent()
        val clampedHigh = BackupManager.parse(outOfRangeZoomJson) as BackupParseResult.Success
        assertEquals(AppSettings.MAX_BROWSER_TEXT_ZOOM, clampedHigh.payload.settings.browserTextZoomPercent)

        val lowZoomJson = outOfRangeZoomJson.replace("999", "20")
        val clampedLow = BackupManager.parse(lowZoomJson) as BackupParseResult.Success
        assertEquals(AppSettings.MIN_BROWSER_TEXT_ZOOM, clampedLow.payload.settings.browserTextZoomPercent)
    }
}
