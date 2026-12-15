package com.sdm.speeddownloadmanager

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockSubscription
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.ProxyConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyType
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.util.BackupManager
import com.sdm.speeddownloadmanager.util.BackupParseResult
import com.sdm.speeddownloadmanager.util.BackupSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class BackupRestoreAndSafInstrumentedTest {

    private lateinit var context: Context
    private lateinit var app: SpeedDownloadApp
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var originalSettings: AppSettings
    private lateinit var originalBookmarks: List<BookmarkEntity>

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        app = context.applicationContext as SpeedDownloadApp
        settingsRepo = app.settingsRepository
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
        runBlocking {
            // Wait for DataStore to settle and capture exact original state
            originalSettings = settingsRepo.settingsFlow.first()
            originalBookmarks = app.database.browserDao().getAllBookmarks()
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            // Restore original DataStore settings including SAF & proxy password
            runCatching {
                settingsRepo.applyBackupSettings(BackupSettings.fromAppSettings(originalSettings))
                settingsRepo.setCustomDownloadFolder(
                    treeUri = originalSettings.customDownloadTreeUri,
                    folderLabel = originalSettings.customDownloadFolderLabel
                )
                settingsRepo.setProxyConfig(originalSettings.proxyConfig)
                settingsRepo.setAdBlockerSubscriptions(originalSettings.adBlockerSubscriptions)
                withTimeout(5.seconds) {
                    settingsRepo.settingsFlow.first {
                        it.defaultThreadCount == originalSettings.defaultThreadCount &&
                            it.customDownloadTreeUri == originalSettings.customDownloadTreeUri &&
                            it.proxyType == originalSettings.proxyType
                    }
                }
            }
            // Restore exact original bookmarks
            runCatching {
                val browserDao = app.database.browserDao()
                val originalUrls = originalBookmarks.map { it.url }.toSet()
                val current = browserDao.getAllBookmarks()
                for (bm in current) {
                    if (bm.url !in originalUrls) {
                        browserDao.deleteBookmarkByUrl(bm.url)
                    }
                }
                for (bm in originalBookmarks) {
                    if (browserDao.getBookmarkByUrl(bm.url) == null) {
                        browserDao.upsertBookmark(bm.copy(id = 0L))
                    }
                }
            }
            runCatching { app.adBlockFilterManager.reloadFromStorage() }
        }
    }

    @Test
    fun backupExportAndRestore_onLiveDataStoreAndRoom_recoversSettingsAndBookmarksWithoutProxyPassword() =
        runBlocking {
            val browserDao = app.database.browserDao()
            val stamp = System.nanoTime()
            val testBookmarkUrl = "https://sdm-backup-test-$stamp.example.org/docs"
            val testWhitelistDomain = "sdm-whitelist-$stamp.example.com"
            val testSubUrl = "https://filters.example.com/sdm-test-$stamp.txt"
            val secretPassword = "LiveDeviceSecretProxyPass_$stamp!"
            val tempBackupFile = File(context.cacheDir, "sdm_backup_test_$stamp.json")

            try {
                // 1. Mutate live DataStore & Room Bookmarks with distinctive test values
                val targetThreads = if (originalSettings.defaultThreadCount == 12) 10 else 12
                settingsRepo.setDefaultThreadCount(targetThreads)
                settingsRepo.addAdBlockerWhitelistDomain(testWhitelistDomain)
                settingsRepo.setAdBlockerSubscriptions(
                    originalSettings.adBlockerSubscriptions + AdBlockSubscription(
                        id = "sub_test_$stamp",
                        name = "Test List $stamp",
                        url = testSubUrl,
                        enabled = true
                    )
                )
                settingsRepo.setProxyConfig(
                    ProxyConfig(
                        type = ProxyType.HTTP,
                        host = "proxy.device-test.local",
                        port = 8123,
                        username = "device_user",
                        password = secretPassword
                    )
                )
                val seededSettings = withTimeout(5.seconds) {
                    settingsRepo.settingsFlow.first {
                        it.defaultThreadCount == targetThreads &&
                            it.adBlockerWhitelistedDomains.contains(testWhitelistDomain) &&
                            it.proxyPassword == secretPassword &&
                            it.adBlockerSubscriptions.any { sub -> sub.url == testSubUrl }
                    }
                }
                browserDao.upsertBookmark(
                    BookmarkEntity(
                        title = "SDM Backup Test Bookmark",
                        url = testBookmarkUrl,
                        createdAt = 1_735_000_000_000L
                    )
                )

                // 2. Export real JSON backup into a temp file on device
                val exportedJson = BackupManager.serialize(
                    settings = seededSettings,
                    bookmarks = browserDao.getAllBookmarks(),
                    appVersion = "1.1.0"
                )
                tempBackupFile.writeText(exportedJson, Charsets.UTF_8)
                assertTrue(tempBackupFile.exists() && tempBackupFile.length() > 0L)

                val diskJson = tempBackupFile.readText(Charsets.UTF_8)
                assertFalse("Exported JSON must NEVER include proxyPassword key", diskJson.contains("proxyPassword"))
                assertFalse("Exported JSON must NEVER include plaintext proxy password", diskJson.contains(secretPassword))

                // 3. Mutate/clear live settings and delete test bookmark
                val mutatedThreads = if (targetThreads == 12) 2 else 3
                settingsRepo.setDefaultThreadCount(mutatedThreads)
                settingsRepo.clearAdBlockerWhitelist()
                settingsRepo.setAdBlockerSubscriptions(emptyList())
                settingsRepo.setProxyConfig(ProxyConfig())
                withTimeout(5.seconds) {
                    settingsRepo.settingsFlow.first {
                        it.defaultThreadCount == mutatedThreads &&
                            it.adBlockerWhitelistedDomains.isEmpty() &&
                            it.adBlockerSubscriptions.isEmpty() &&
                            it.proxyType == ProxyType.NONE
                    }
                }
                browserDao.deleteBookmarkByUrl(testBookmarkUrl)
                assertEquals(null, browserDao.getBookmarkByUrl(testBookmarkUrl))

                // 4. Parse from temp file and restore via BackupManager
                val parseResult = BackupManager.parse(diskJson)
                assertTrue("Expected BackupParseResult.Success, got $parseResult", parseResult is BackupParseResult.Success)
                val payload = (parseResult as BackupParseResult.Success).payload

                val restoreSummary = BackupManager.restoreToStorage(
                    payload = payload,
                    settingsRepository = settingsRepo,
                    browserDao = browserDao
                )
                assertTrue("Expected at least 1 bookmark inserted", restoreSummary.insertedBookmarksCount >= 1)

                val restoredSettings = withTimeout(5.seconds) {
                    settingsRepo.settingsFlow.first {
                        it.defaultThreadCount == targetThreads &&
                            it.adBlockerWhitelistedDomains.contains(testWhitelistDomain) &&
                            it.proxyHost == "proxy.device-test.local"
                    }
                }
                assertEquals(targetThreads, restoredSettings.defaultThreadCount)
                assertTrue(restoredSettings.adBlockerWhitelistedDomains.contains(testWhitelistDomain))
                assertTrue(restoredSettings.adBlockerSubscriptions.any { it.url == testSubUrl })
                assertEquals(ProxyType.HTTP, restoredSettings.proxyType)
                assertEquals("proxy.device-test.local", restoredSettings.proxyHost)
                assertEquals(8123, restoredSettings.proxyPort)
                assertEquals("device_user", restoredSettings.proxyUsername)
                assertEquals("", restoredSettings.proxyPassword)

                val restoredBookmark = browserDao.getBookmarkByUrl(testBookmarkUrl)
                assertNotNull("Expected test bookmark to be restored", restoredBookmark)
                assertEquals("SDM Backup Test Bookmark", restoredBookmark!!.title)

                // 5. Re-importing must skip all existing bookmarks with 0 duplicates
                val duplicateSummary = BackupManager.restoreToStorage(
                    payload = payload,
                    settingsRepository = settingsRepo,
                    browserDao = browserDao
                )
                assertEquals(0, duplicateSummary.insertedBookmarksCount)
            } finally {
                if (tempBackupFile.exists()) {
                    tempBackupFile.delete()
                }
                runCatching { browserDao.deleteBookmarkByUrl(testBookmarkUrl) }
            }
        }

    @Test
    fun fileExporter_fallsBackGracefullyToMediaStoreWhenGivenUnpermittedSafTreeUri() = runBlocking {
        val fileExporter = FileExporter(settingsRepo)
        val stamp = System.nanoTime()
        val payloadBytes = "sdm-saf-fallback-payload-$stamp".toByteArray(Charsets.UTF_8)
        val tempFile = File(fileExporter.getTempDownloadsDir(context), "sdm_saf_fallback_$stamp.part").apply {
            writeBytes(payloadBytes)
        }
        var createdUri: Uri? = null

        try {
            // Configure an unpermitted / non-existent SAF tree URI that cannot be written
            val invalidSafUri =
                "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FUnpermittedSdmTest_$stamp"
            settingsRepo.setAutoCategorizeFolders(true)
            settingsRepo.setCustomDownloadFolder(
                treeUri = invalidSafUri,
                folderLabel = "Download/UnpermittedSdmTest_$stamp"
            )
            withTimeout(5.seconds) {
                settingsRepo.settingsFlow.first {
                    it.autoCategorizeFolders && it.customDownloadTreeUri == invalidSafUri
                }
            }

            val exported = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = tempFile,
                fileName = "sdm_saf_fallback_$stamp.txt",
                mimeType = "text/plain",
                targetSubdir = null
            )

            assertTrue("Expected SAF fallback flag to be true", exported.usedSafFallback)
            assertFalse("Expected non-blank SAF fallback reason", exported.safFallbackReason.isNullOrBlank())

            val uri = exported.uriString.toUri()
            createdUri = uri

            // Verify exported bytes are readable via MediaStore ContentResolver
            val readBack = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            assertNotNull("Expected readable InputStream from fallback MediaStore URI", readBack)
            assertArrayEquals(payloadBytes, readBack)
            assertFalse("Temp file should be deleted after fallback export", tempFile.exists())
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            createdUri?.let { uri ->
                val deleted = context.contentResolver.delete(uri, null, null)
                assertTrue("Failed to delete fallback MediaStore test URI $uri", deleted > 0)
                val remaining = context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns._ID),
                    null,
                    null,
                    null
                )?.use { it.count } ?: 0
                assertEquals("Fallback MediaStore test URI must be fully removed", 0, remaining)
            }
        }
    }
}
