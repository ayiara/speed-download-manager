package com.sdm.speeddownloadmanager.util

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.local.DomainRuleEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.engine.extractor.CookieReader
import com.sdm.speeddownloadmanager.engine.extractor.ExtractorCookieManager
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractOptions
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstaller
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpProcessRunner
import com.sdm.speeddownloadmanager.engine.extractor.PythonRuntimeManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import okhttp3.OkHttpClient

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DomainRuleAndCookieSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun domainRuleMatcher_normalizesMatchesAndPrefersMostSpecificRule() {
        assertEquals("youtube.com", DomainRuleMatcher.normalizePattern("  https://YouTube.COM/watch?v=123  "))
        assertEquals("*.pixeldrain.com", DomainRuleMatcher.normalizePattern("*.PIXELDRAIN.com"))
        assertNull(DomainRuleMatcher.normalizePattern("not a domain!"))
        assertNull(DomainRuleMatcher.normalizePattern(""))

        val rules = listOf(
            DomainRuleEntity(id = 1, hostPattern = "*.example.com", threadCount = 2),
            DomainRuleEntity(id = 2, hostPattern = "cdn.example.com", threadCount = 8),
            DomainRuleEntity(id = 3, hostPattern = "disabled.example.com", threadCount = 12, enabled = false)
        )

        assertEquals(2L, DomainRuleMatcher.findBestMatch("https://cdn.example.com/file.bin", rules)?.id)
        assertEquals(1L, DomainRuleMatcher.findBestMatch("https://files.example.com/file.bin", rules)?.id)
        assertEquals(1L, DomainRuleMatcher.findBestMatch("https://disabled.example.com/file.bin", rules)?.id)
        assertNull(DomainRuleMatcher.findBestMatch("https://other.org/file.bin", rules))

        val merged = CustomHeadersParser.parseJson(
            DomainRuleMatcher.mergeCustomHeadersJson(
                ruleHeadersJson = """{"Authorization":"Bearer rule","X-Site":"1"}""",
                taskHeadersJson = """{"authorization":"Bearer task","X-Task":"2"}"""
            )
        )
        assertEquals("Bearer task", merged["authorization"])
        assertEquals("1", merged["X-Site"])
        assertEquals("2", merged["X-Task"])
    }

    @Test
    fun extractorCookieManager_validatesImportsAndClearsNetscapeCookies() {
        val manager = ExtractorCookieManager(tempFolder.newFolder("cookies_store"))
        val validNetscape = """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	1893456000	SID	abc123
            #HttpOnly_.x.com	TRUE	/	TRUE	1893456000	auth_token	xyz789
        """.trimIndent()

        val result = manager.importNetscapeCookies(validNetscape)
        assertTrue(result.isValid)
        assertEquals(2, result.cookieCount)
        assertEquals(2, result.domainCount)

        val status = manager.getImportedStatus()
        assertTrue(status.hasImportedFile)
        assertEquals(2, status.cookieCount)
        assertEquals(2, status.domainCount)
        assertNotNull(manager.getImportedCookieFileIfPresent())

        val invalidResult = manager.importNetscapeCookies("not a cookie file")
        assertFalse(invalidResult.isValid)

        assertTrue(manager.clearImportedCookies())
        assertNull(manager.getImportedCookieFileIfPresent())
        assertFalse(manager.getImportedStatus().hasImportedFile)
    }

    @Test
    fun ytDlpExtractor_supportsUniversalCookieSyncAndEphemeralImportedCookieCopy() {
        val cacheDir = tempFolder.newFolder("ytdlp_cache_root")
        val cookieStore = ExtractorCookieManager(tempFolder.newFolder("imported_store"))
        val runtimeManager = PythonRuntimeManager(context)
        val installer = YtDlpInstaller(context, clientProvider = { OkHttpClient() })
        val runner = YtDlpProcessRunner(runtimeManager, installer)

        val reader = CookieReader { origin ->
            when {
                origin.contains("youtube.com") -> "SID=yt_session_token; PREF=tz=UTC"
                origin.contains("private.example.com") -> "session_id=custom_host_token"
                else -> null
            }
        }

        // 1. Universal browser cookie sync enabled for YouTube
        val extractorUniversal = YtDlpExtractor(
            processRunner = runner,
            cookieReader = reader,
            cookieCacheDir = cacheDir,
            enableUniversalBrowserCookies = { true },
            customCookieSyncHostPredicate = { it.contains("private.example.com") }
        )
        val ytOptions = with(extractorUniversal) {
            YtDlpExtractOptions(
                url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                flatPlaylist = false,
                noPlaylist = true
            ).withPlatformCookies("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        }
        assertNotNull("YouTube should receive ephemeral browser cookie file", ytOptions.cookieFile)
        val ytText = ytOptions.cookieFile!!.readText()
        assertTrue(ytText.contains(".youtube.com"))
        assertTrue(ytText.contains("SID\tyt_session_token"))

        // 2. Per-domain rule custom host cookie sync
        val customOptions = with(extractorUniversal) {
            YtDlpExtractOptions(
                url = "https://private.example.com/video/1",
                flatPlaylist = false,
                noPlaylist = true
            ).withPlatformCookies("https://private.example.com/video/1")
        }
        assertNotNull(customOptions.cookieFile)
        assertTrue(customOptions.cookieFile!!.readText().contains("session_id\tcustom_host_token"))

        // 3. User-imported cookies.txt is copied to ephemeral file so original stays intact
        cookieStore.importNetscapeCookies(
            ".youtube.com\tTRUE\t/\tTRUE\t1893456000\tLOGIN_INFO\timported_secret"
        )
        val originalFile = cookieStore.getImportedCookieFileIfPresent()!!
        val extractorImported = YtDlpExtractor(
            processRunner = runner,
            cookieReader = reader,
            cookieCacheDir = cacheDir,
            importedCookieFileProvider = { cookieStore.getImportedCookieFileIfPresent() }
        )
        val importedOptions = with(extractorImported) {
            YtDlpExtractOptions(
                url = "https://www.youtube.com/watch?v=abc",
                flatPlaylist = false,
                noPlaylist = true
            ).withPlatformCookies("https://www.youtube.com/watch?v=abc")
        }
        val ephemeralFile = importedOptions.cookieFile
        assertNotNull(ephemeralFile)
        assertNotEquals(originalFile.absolutePath, ephemeralFile!!.absolutePath)
        assertTrue(ephemeralFile.readText().contains("imported_secret"))
        ephemeralFile.delete()
        assertTrue("Original imported cookies.txt must never be deleted", originalFile.exists())
    }

    @Test
    fun downloadRepository_appliesMatchingDomainRuleAutomaticallyOnCreateTask() = runBlocking {
        val repo = DownloadRepository(
            downloadDao = db.downloadDao(),
            domainRuleDao = db.domainRuleDao()
        )
        repo.upsertDomainRule(
            DomainRuleEntity(
                hostPattern = "*.pixeldrain.com",
                threadCount = 2,
                speedLimitKbps = 1500,
                targetSubdir = "PixelDrain",
                customHeadersJson = """{"X-Api-Tier":"free"}""",
                useBrowserCookies = false
            )
        )

        val taskId = repo.createTask(
            url = "https://cdn.pixeldrain.com/api/file/demo.zip",
            customFileName = "demo.zip",
            threadCount = 8,
            customHeadersJson = """{"X-Client":"sdm"}"""
        )
        val saved = repo.getTask(taskId)!!
        assertEquals(2, saved.threadCount)
        assertEquals(1500, saved.speedLimitKbps)
        assertEquals("PixelDrain", saved.targetSubdir)
        val headers = CustomHeadersParser.parseJson(saved.customHeadersJson)
        assertEquals("free", headers["X-Api-Tier"])
        assertEquals("sdm", headers["X-Client"])
    }
}
