package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies that an expired TikTok CDN URL is re-resolved from the task's long-lived page URL,
 * and that ineligible tasks are never touched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExpiredExtractorLinkRefresherTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var repository: DownloadRepository

    private val oldSignedUrl =
        "https://v16-webapp-prime.tiktok.com/video/tos/useast2a/old.mp4?expire=1&sig=expired"
    private val newSignedUrl =
        "https://v16-webapp-prime.tiktok.com/video/tos/useast2a/new.mp4?expire=9&sig=fresh"
    private val tiktokPageUrl = "https://www.tiktok.com/@creator/video/7400112233445566778"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = DownloadRepository(downloadDao = database.downloadDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun refresh_withExpiredSignedUrl_replacesUrlAndSessionHeaders() = runBlocking {
        val taskId = repository.createTask(
            url = oldSignedUrl,
            customFileName = "Hermes Agent 1.0.mp4",
            threadCount = 4,
            cookie = "ttwid=stale",
            referer = "https://www.tiktok.com/",
            userAgent = "Mozilla/5.0 TikTok",
            downloadType = DownloadType.DIRECT,
            sourcePageUrl = tiktokPageUrl
        )
        repository.updateTaskStatus(taskId, DownloadStatus.FAILED, "HTTP 403")

        val extractor = FakeExtractor(newSignedUrl)

        val refreshed = ExpiredExtractorLinkRefresher(
            repository = repository,
            extractorProvider = { extractor },
            isExtractorInstalled = { true },
            apiLevelProvider = { 34 }
        )

        val task = repository.getTask(taskId)!!
        val result = refreshed.refresh(task)

        assertTrue("Expected refresh to succeed", result.isSuccess)
        val updated = repository.getTask(taskId)!!
        assertEquals(newSignedUrl, updated.url)
        assertEquals("ttwid=fresh", updated.cookie)
        assertEquals("https://www.tiktok.com/", updated.referer)

        // The stale stored Cookie must never be forwarded to the extractor: TikTok answers
        // "Invalid syntax in Cookie Header" and the re-resolution would fail.
        val passedHeaders = extractor.refreshHeaders.single()
        assertTrue(
            "Stale Cookie must not be forwarded during re-resolution",
            passedHeaders.keys.none { it.equals("Cookie", ignoreCase = true) }
        )
        assertEquals("https://www.tiktok.com/", passedHeaders["Referer"])
    }

    @Test
    fun refresh_replacesStaleNavigationHeadersWithFreshPlanHeaders() = runBlocking {
        val taskId = repository.createTask(
            url = oldSignedUrl,
            customFileName = "Hermes Agent 1.0.mp4",
            threadCount = 4,
            cookie = "ttwid=stale",
            referer = "https://www.tiktok.com/",
            userAgent = "Mozilla/5.0 TikTok",
            customHeadersJson = """{"Accept":"text/html","Sec-Fetch-Mode":"navigate"}""",
            downloadType = DownloadType.DIRECT,
            sourcePageUrl = tiktokPageUrl
        )
        repository.updateTaskStatus(taskId, DownloadStatus.FAILED, "HTTP 403")

        val refreshed = ExpiredExtractorLinkRefresher(
            repository = repository,
            extractorProvider = { FakeExtractor(newSignedUrl) },
            isExtractorInstalled = { true },
            apiLevelProvider = { 34 }
        )

        val result = refreshed.refresh(repository.getTask(taskId)!!)

        assertTrue(result.isSuccess)
        val updated = repository.getTask(taskId)!!
        assertFalse(
            "Stale navigation headers must not survive a link refresh",
            updated.customHeadersJson.contains("Sec-Fetch-Mode", ignoreCase = true)
        )
        assertFalse(
            "Stale Accept: text/html must not survive a link refresh",
            updated.customHeadersJson.contains("text/html", ignoreCase = true)
        )
    }

    @Test
    fun refresh_whenSourcePageUrlIsNotAPlatform_FailsWithoutTouchingTask() = runBlocking {
        val taskId = repository.createTask(
            url = oldSignedUrl,
            customFileName = "Video.mp4",
            threadCount = 4,
            downloadType = DownloadType.DIRECT,
            sourcePageUrl = "https://cdn.example.com/files/video.mp4"
        )

        val refreshed = ExpiredExtractorLinkRefresher(
            repository = repository,
            extractorProvider = { FakeExtractor(newSignedUrl) },
            isExtractorInstalled = { true },
            apiLevelProvider = { 34 }
        )

        val result = refreshed.refresh(repository.getTask(taskId)!!)

        assertTrue(result.isFailure)
        assertEquals(oldSignedUrl, repository.getTask(taskId)!!.url)
    }

    @Test
    fun refresh_whenYtDlpNotInstalled_FailsWithoutTouchingTask() = runBlocking {
        val taskId = repository.createTask(
            url = oldSignedUrl,
            customFileName = "Video.mp4",
            threadCount = 4,
            downloadType = DownloadType.DIRECT,
            sourcePageUrl = tiktokPageUrl
        )

        val refreshed = ExpiredExtractorLinkRefresher(
            repository = repository,
            extractorProvider = { FakeExtractor(newSignedUrl) },
            isExtractorInstalled = { false },
            apiLevelProvider = { 34 }
        )

        val result = refreshed.refresh(repository.getTask(taskId)!!)

        assertTrue(result.isFailure)
        assertEquals(oldSignedUrl, repository.getTask(taskId)!!.url)
    }

    @Test
    fun refresh_whenResolvedUrlIsIdentical_failsToPreventRetryLoop() = runBlocking {
        val taskId = repository.createTask(
            url = oldSignedUrl,
            customFileName = "Video.mp4",
            threadCount = 4,
            downloadType = DownloadType.DIRECT,
            sourcePageUrl = tiktokPageUrl
        )

        val refreshed = ExpiredExtractorLinkRefresher(
            repository = repository,
            extractorProvider = { FakeExtractor(oldSignedUrl) },
            isExtractorInstalled = { true },
            apiLevelProvider = { 34 }
        )

        val result = refreshed.refresh(repository.getTask(taskId)!!)

        assertTrue("Identical URL must fail so the service never loops", result.isFailure)
        assertEquals(oldSignedUrl, repository.getTask(taskId)!!.url)
    }

    @Test
    fun refresh_whenSourcePageUrlIsBlank_fails() = runBlocking {
        val taskId = repository.createTask(
            url = oldSignedUrl,
            customFileName = "Video.mp4",
            threadCount = 4,
            downloadType = DownloadType.DIRECT,
            sourcePageUrl = null
        )

        val refreshed = ExpiredExtractorLinkRefresher(
            repository = repository,
            extractorProvider = { FakeExtractor(newSignedUrl) },
            isExtractorInstalled = { true },
            apiLevelProvider = { 34 }
        )

        val result = refreshed.refresh(repository.getTask(taskId)!!)

        assertTrue(result.isFailure)
        assertNotNull(repository.getTask(taskId))
        assertNull(repository.getTask(taskId)!!.sourcePageUrl)
    }

    private class FakeExtractor(private val resolvedUrl: String) : MediaPageExtractor {
        val refreshHeaders = mutableListOf<Map<String, String>>()

        override suspend fun extractSingleOrPlaylist(
            url: String,
            playlistStart: Int,
            playlistEnd: Int,
            headers: Map<String, String>
        ): Result<ExtractedPage> = Result.failure(UnsupportedOperationException())

        override suspend fun extractVideoFormats(
            videoUrl: String,
            headers: Map<String, String>
        ): Result<ExtractedVideo> {
            refreshHeaders.add(headers)
            return Result.success(
                ExtractedVideo(
                    id = "7400112233445566778",
                    title = "Hermes Agent 1.0",
                    uploader = "creator",
                    durationSec = 18L,
                    thumbnailUrl = null,
                    webpageUrl = videoUrl,
                    formats = listOf(
                        ExtractedFormat(
                            formatId = "h264_1080p",
                            url = resolvedUrl,
                            ext = "mp4",
                            vcodec = "h264",
                            acodec = "aac",
                            width = 1080,
                            height = 1920,
                            fps = 30.0,
                            tbrKbps = 2500.0,
                            filesizeBytes = 18_000_000L,
                            protocol = "https",
                            httpHeaders = freshTikTokHeaders()
                        )
                    ),
                    httpHeaders = freshTikTokHeaders()
                )
            )
        }

        private fun freshTikTokHeaders(): Map<String, String> = mapOf(
            "User-Agent" to "Mozilla/5.0 TikTok",
            "Referer" to "https://www.tiktok.com/",
            "Cookie" to "ttwid=fresh"
        )
    }
}
