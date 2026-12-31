package com.sdm.speeddownloadmanager.engine

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ExpiredLinkRefreshValidatorTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder().build()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `ExpiredLinkDetector accurately identifies HTTP 401 403 410 and ignores 404 or timeouts`() {
        assertTrue(ExpiredLinkDetector.isExpiredHttpStatus(401))
        assertTrue(ExpiredLinkDetector.isExpiredHttpStatus(403))
        assertTrue(ExpiredLinkDetector.isExpiredHttpStatus(410))
        assertFalse(ExpiredLinkDetector.isExpiredHttpStatus(404))
        assertFalse(ExpiredLinkDetector.isExpiredHttpStatus(500))
        assertFalse(ExpiredLinkDetector.isExpiredHttpStatus(null))

        assertTrue(
            ExpiredLinkDetector.isExpiredError(
                NonRetryableDownloadException("Forbidden", httpStatusCode = 403)
            )
        )
        assertTrue(
            ExpiredLinkDetector.isExpiredError(
                NonRetryableDownloadException("Gone", httpStatusCode = 410)
            )
        )
        assertTrue(
            ExpiredLinkDetector.isExpiredError(
                IllegalStateException("Server returned HTTP 401 Unauthorized")
            )
        )
        assertTrue(
            ExpiredLinkDetector.isExpiredErrorMessage("Tautan unduhan kedaluwarsa")
        )
        assertFalse(
            ExpiredLinkDetector.isExpiredError(
                NonRetryableDownloadException("Not found", httpStatusCode = 404)
            )
        )
        assertFalse(
            ExpiredLinkDetector.isExpiredErrorMessage("SocketTimeoutException: timed out after 20000ms")
        )
    }

    @Test
    fun `isSafeRefreshUrl enforces SSRF and scheme guardrails`() {
        assertTrue(ExpiredLinkRefreshValidator.isSafeRefreshUrl("https://cdn.example.com/files/archive.zip"))
        assertTrue(ExpiredLinkRefreshValidator.isSafeRefreshUrl("http://downloads.example.org/video.mp4"))

        assertFalse(ExpiredLinkRefreshValidator.isSafeRefreshUrl("file:///etc/passwd"))
        assertFalse(ExpiredLinkRefreshValidator.isSafeRefreshUrl("javascript:alert(1)"))
        assertFalse(ExpiredLinkRefreshValidator.isSafeRefreshUrl("http://127.0.0.1/secret"))
        assertFalse(ExpiredLinkRefreshValidator.isSafeRefreshUrl("http://localhost:8080/internal"))
        assertFalse(ExpiredLinkRefreshValidator.isSafeRefreshUrl("http://192.168.1.10/router.bin"))
        assertFalse(ExpiredLinkRefreshValidator.isSafeRefreshUrl("http://169.254.169.254/latest/meta-data"))
    }

    @Test
    fun `probeCandidateUrl returns SafeToResume when Range supported and Content-Length matches`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Accept-Ranges", "bytes")
                .setHeader("Content-Length", "10485760")
                .setHeader("ETag", "\"v2-etag\"")
        )

        val outcome = ExpiredLinkRefreshValidator.probeCandidateUrl(
            client = client,
            candidateUrl = server.url("/fresh-signed-video.mp4").toString(),
            previousTotalBytes = 10_485_760L,
            downloadedBytes = 4_194_304L,
            allowLocalTestUrls = true
        )

        assertTrue("Expected SafeToResume but got $outcome", outcome is RefreshUrlProbeOutcome.SafeToResume)
        val safe = outcome as RefreshUrlProbeOutcome.SafeToResume
        assertEquals(10_485_760L, safe.contentLength)
        assertTrue(safe.supportsRange)
        assertEquals("\"v2-etag\"", safe.eTag)
    }

    @Test
    fun `probeCandidateUrl falls back to Range GET when HEAD returns 405 and validates Content-Range total`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.method) {
                    "HEAD" -> MockResponse().setResponseCode(405)
                    "GET" -> {
                        assertEquals("bytes=0-0", request.getHeader("Range"))
                        MockResponse()
                            .setResponseCode(206)
                            .setHeader("Content-Range", "bytes 0-0/20971520")
                            .setHeader("Content-Length", "1")
                            .setBody("A")
                    }
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }

        val outcome = ExpiredLinkRefreshValidator.probeCandidateUrl(
            client = client,
            candidateUrl = server.url("/cdn/asset.bin").toString(),
            previousTotalBytes = 20_971_520L,
            downloadedBytes = 5_000_000L,
            allowLocalTestUrls = true
        )

        assertTrue("Expected SafeToResume via Range GET fallback, got $outcome", outcome is RefreshUrlProbeOutcome.SafeToResume)
        val safe = outcome as RefreshUrlProbeOutcome.SafeToResume
        assertEquals(20_971_520L, safe.contentLength)
        assertTrue(safe.supportsRange)
    }

    @Test
    fun `probeCandidateUrl warns with CONTENT_LENGTH_MISMATCH when replacement file size differs`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Accept-Ranges", "bytes")
                .setHeader("Content-Length", "99999999")
        )

        val outcome = ExpiredLinkRefreshValidator.probeCandidateUrl(
            client = client,
            candidateUrl = server.url("/different-file.mp4").toString(),
            previousTotalBytes = 10_485_760L,
            downloadedBytes = 3_000_000L,
            allowLocalTestUrls = true
        )

        assertTrue(
            "Expected RequiresRestartConfirmation but got $outcome",
            outcome is RefreshUrlProbeOutcome.RequiresRestartConfirmation
        )
        val warn = outcome as RefreshUrlProbeOutcome.RequiresRestartConfirmation
        assertEquals(RefreshIncompatibleReason.CONTENT_LENGTH_MISMATCH, warn.reason)
        assertEquals(10_485_760L, warn.previousTotalBytes)
        assertEquals(99_999_999L, warn.probedContentLength)
    }

    @Test
    fun `probeCandidateUrl warns with RANGE_NOT_SUPPORTED when replacement server ignores byte ranges`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", "10485760")
            }
        }

        val outcome = ExpiredLinkRefreshValidator.probeCandidateUrl(
            client = client,
            candidateUrl = server.url("/no-range.zip").toString(),
            previousTotalBytes = 10_485_760L,
            downloadedBytes = 2_000_000L,
            allowLocalTestUrls = true
        )

        assertTrue(
            "Expected RequiresRestartConfirmation but got $outcome",
            outcome is RefreshUrlProbeOutcome.RequiresRestartConfirmation
        )
        val warn = outcome as RefreshUrlProbeOutcome.RequiresRestartConfirmation
        assertEquals(RefreshIncompatibleReason.RANGE_NOT_SUPPORTED, warn.reason)
        assertFalse(warn.supportsRange)
    }

    @Test
    fun `probeCandidateUrl returns ProbeFailed when replacement link itself returns HTTP 410`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(410))

        val outcome = ExpiredLinkRefreshValidator.probeCandidateUrl(
            client = client,
            candidateUrl = server.url("/still-expired.mp4").toString(),
            previousTotalBytes = 10_485_760L,
            downloadedBytes = 1_000_000L,
            allowLocalTestUrls = true
        )

        assertTrue("Expected ProbeFailed but got $outcome", outcome is RefreshUrlProbeOutcome.ProbeFailed)
        val failed = outcome as RefreshUrlProbeOutcome.ProbeFailed
        assertEquals(410, failed.httpStatusCode)
    }

    @Test
    fun `evaluateProbeCompatibility allows SafeToResume when downloadedBytes is 0 even without Range`() {
        val outcome = ExpiredLinkRefreshValidator.evaluateProbeCompatibility(
            previousTotalBytes = 10_000L,
            downloadedBytes = 0L,
            probedContentLength = 20_000L,
            supportsRange = false,
            resolvedUrl = "https://cdn.example.com/fresh.bin"
        )
        assertTrue(outcome is RefreshUrlProbeOutcome.SafeToResume)
    }
}
