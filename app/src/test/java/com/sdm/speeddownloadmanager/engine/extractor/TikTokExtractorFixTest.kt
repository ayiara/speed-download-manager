package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Regression coverage for the four TikTok fixes:
 *
 * 1. Share-intent cookie seeding ([CookieReader] seam + `--cookies` file).
 * 2. Cookie/header propagation with non-destructive merging.
 * 3. Progressive vs adaptive classification when `acodec` is absent.
 * 4. `/photo/` + `/slide/` routing out of the yt-dlp pipeline.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TikTokExtractorFixTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val cookieCacheDir: File get() = temporaryFolder.root

    // ---------------------------------------------------------------------------------------
    // 1. Cookie seeding on the share-intent path
    // ---------------------------------------------------------------------------------------

    @Test
    fun isTikTokHost_matchesShareIntentShortLinksAndBareDomain() {
        assertTrue(YtDlpExtractor.isTikTokHost("https://vt.tiktok.com/ZSGHNKEUk/"))
        assertTrue(YtDlpExtractor.isTikTokHost("https://vm.tiktok.com/ZSGQa5mpS/"))
        assertTrue(YtDlpExtractor.isTikTokHost("https://www.tiktok.com/@creator/video/7400112233445566778"))
        assertTrue(YtDlpExtractor.isTikTokHost("https://m.tiktok.com/@creator/video/7400112233445566778"))

        assertFalse(YtDlpExtractor.isTikTokHost("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        // Suffix collision guard: a lookalike host must not be treated as TikTok.
        assertFalse(YtDlpExtractor.isTikTokHost("https://nottiktok.com/video/1"))
        assertFalse(YtDlpExtractor.isTikTokHost(""))
    }

    @Test
    fun hostOf_extractsHostWithoutSchemeQueryOrPort() {
        assertEquals("vt.tiktok.com", YtDlpExtractor.hostOf("https://vt.tiktok.com/ZSGHNKEUk/"))
        assertEquals("www.tiktok.com", YtDlpExtractor.hostOf("https://www.tiktok.com/t/ZT8/?k=1"))
        assertEquals("example.com", YtDlpExtractor.hostOf("http://example.com:8080/a/b"))
    }

    @Test
    fun cookieReader_seam_isInvocableWithoutWebView() {
        // Pure JVM: the interface exists so production can delegate to CookieManager while
        // unit tests inject canned values.
        val reader = CookieReader { url -> if (url.contains("tiktok.com")) "ttwid=abc" else null }

        assertEquals("ttwid=abc", reader.get("https://vt.tiktok.com/ZSGHNKEUk/"))
        assertEquals(null, reader.get("https://www.youtube.com/watch?v=x"))
    }

    @Test
    fun collectTikTokCookies_readsSiblingHostsAndMergesWithoutClearing() {
        // A share-intent short link only carries cookies for `vt.tiktok.com`, while the real
        // session lives on `www.tiktok.com`. Every TikTok origin must be consulted and merged.
        val askedHosts = mutableListOf<String>()
        val merged = YtDlpExtractor.collectTikTokCookies { url ->
            askedHosts += url
            when {
                url.contains("www.tiktok.com") -> "ttwid=session; tt_chain_token=chain"
                url.contains("vt.tiktok.com") -> "msToken=short"
                else -> null
            }
        }

        assertTrue(
            "Sibling TikTok hosts must be consulted, not just the shared short link",
            askedHosts.any { it.contains("www.tiktok.com") }
        )
        assertTrue(askedHosts.any { it.contains("vt.tiktok.com") })
        assertTrue(merged.contains("ttwid=session"))
        assertTrue(merged.contains("tt_chain_token=chain"))
        assertTrue(merged.contains("msToken=short"))
    }

    @Test
    fun collectTikTokCookies_noCapturedSession_returnsEmpty() {
        // Must not invent cookies: the lookup degrades gracefully instead of auto-opening a
        // WebView behind the user's back.
        assertEquals("", YtDlpExtractor.collectTikTokCookies { null })
        assertEquals("", YtDlpExtractor.collectTikTokCookies { "   " })
    }

    @Test
    fun collectTikTokCookies_stripsSetCookieAttributes() {
        val merged = YtDlpExtractor.collectTikTokCookies {
            if (it.contains("www.tiktok.com")) {
                "ttwid=abc; Domain=.tiktok.com; Path=/; Expires=1828681836; tt_csrf_token=J8H"
            } else {
                null
            }
        }

        assertTrue(merged.contains("ttwid=abc"))
        assertTrue(merged.contains("tt_csrf_token=J8H"))
        assertFalse("Set-Cookie attributes make TikTok answer 403", merged.contains("Domain="))
        assertFalse(merged.contains("Expires="))
        assertFalse(merged.contains("Path="))
    }

    @Test
    fun writeNetscapeCookieFile_producesWorkerReadableFormat() {
        val cookieFile = YtDlpExtractor.writeNetscapeCookieFile(
            baseDir = cookieCacheDir,
            url = "https://vt.tiktok.com/ZSGHNKEUk/",
            rawCookie = "ttwid=session; tt_chain_token=chain"
        )

        assertTrue("cookies.txt must be written for the worker", cookieFile!!.isFile)
        assertEquals("cookies.txt", cookieFile.name)
        val content = cookieFile.readText()
        assertTrue(content.startsWith("# Netscape HTTP Cookie File"))
        assertTrue(content.contains("ttwid\tsession"))
        assertTrue(content.contains("tt_chain_token\tchain"))
        // Domain/include-subdomains/path/secure/expiry must be tab-separated.
        assertTrue(content.lines().any { line ->
            val cols = line.split('\t')
            cols.size == 7 && cols[0] == ".vt.tiktok.com" && cols[1] == "TRUE"
        })
    }

    @Test
    fun writeNetscapeCookieFile_blankCookie_writesNothing() {
        assertEquals(
            null,
            YtDlpExtractor.writeNetscapeCookieFile(cookieCacheDir, "https://www.tiktok.com/", "  ")
        )
        assertFalse(File(cookieCacheDir, "ytdlp_cache/cookies.txt").exists())
    }

    @Test
    fun canonicalTikTokCookieOrigin_mapsShortLinksAndSubdomainsToApexOrigin() {
        assertEquals(
            "https://tiktok.com/",
            YtDlpExtractor.canonicalTikTokCookieOrigin("https://vt.tiktok.com/ZSGHNKEUk/")
        )
        assertEquals(
            "https://tiktok.com/",
            YtDlpExtractor.canonicalTikTokCookieOrigin("https://vm.tiktok.com/ZSGQa5mpS/")
        )
        assertEquals(
            "https://tiktok.com/",
            YtDlpExtractor.canonicalTikTokCookieOrigin("https://www.tiktok.com/@creator/video/123")
        )
        assertEquals(
            "https://tiktokv.com/",
            YtDlpExtractor.canonicalTikTokCookieOrigin("https://api.tiktokv.com/aweme/v1/")
        )
    }

    @Test
    fun withTikTokCookies_shortLinkSeedsFromWwwTikTokAndScopesNetscapeFileToApexDomain() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val runtimeManager = PythonRuntimeManager(context)
        val installer = YtDlpInstaller(context, clientProvider = { okhttp3.OkHttpClient() })
        val runner = YtDlpProcessRunner(runtimeManager, installer)

        val queriedUrls = mutableListOf<String>()
        val extractor = YtDlpExtractor(
            processRunner = runner,
            cookieReader = { url ->
                queriedUrls += url
                if (url == "https://www.tiktok.com/") {
                    "tt_chain_token=chain_abc; ttwid=ttwid_xyz"
                } else {
                    null
                }
            },
            cookieCacheDir = cookieCacheDir
        )

        val baseOptions = YtDlpExtractor.buildSingleOrPlaylistOptions("https://vt.tiktok.com/ZSGHNKEUk/")
        val seeded = with(extractor) {
            baseOptions.withTikTokCookies("https://vt.tiktok.com/ZSGHNKEUk/")
        }

        val cookieFile = seeded.cookieFile
        try {
            assertTrue("Must consult https://www.tiktok.com/ for short links", "https://www.tiktok.com/" in queriedUrls)
            assertTrue("Expected seeded Netscape cookie file", cookieFile != null && cookieFile.isFile)
            val content = cookieFile!!.readText()
            assertTrue("Must contain tt_chain_token", content.contains("tt_chain_token\tchain_abc"))
            assertTrue("Must contain ttwid", content.contains("ttwid\tttwid_xyz"))
            assertTrue(
                "Cookie file must scope cookies to .tiktok.com so redirects to www.tiktok.com and CDN receive them",
                content.lines().any { line ->
                    val cols = line.split('\t')
                    cols.size == 7 && cols[0] == ".tiktok.com" && cols[1] == "TRUE"
                }
            )
            assertFalse(
                "Must NOT scope short-link cookies exclusively to .vt.tiktok.com",
                content.contains(".vt.tiktok.com")
            )
        } finally {
            cookieFile?.delete()
        }
    }

    // ---------------------------------------------------------------------------------------
    // 2. Header/cookie propagation — merge must never clear an existing session
    // ---------------------------------------------------------------------------------------

    @Test
    fun mergeHttpHeaders_emptyFormatCookie_doesNotClearCapturedSession() {
        val session = mapOf(
            "Cookie" to "ttwid=session; tt_chain_token=chain",
            "Referer" to "https://www.tiktok.com/",
            "User-Agent" to "Mozilla/5.0 TikTok"
        )
        val emptyFormat: Map<String, String> = mapOf("Cookie" to "   ")

        val merged = YtDlpJsonParser.mergeHttpHeaders(session, emptyFormat)

        assertEquals("ttwid=session; tt_chain_token=chain", merged["Cookie"])
        assertEquals("https://www.tiktok.com/", merged["Referer"])
        assertEquals("Mozilla/5.0 TikTok", merged["User-Agent"])
    }

    @Test
    fun mergeHttpHeaders_absentFormatCookie_keepsSessionIntact() {
        val session = mapOf("Cookie" to "ttwid=session")
        val merged = YtDlpJsonParser.mergeHttpHeaders(session, mapOf("User-Agent" to "UA-2"))

        assertEquals("ttwid=session", merged["Cookie"])
        assertEquals("UA-2", merged["User-Agent"])
    }

    @Test
    fun mergeHttpHeaders_additionalFormatCookie_isUnionedWithSession() {
        val merged = YtDlpJsonParser.mergeHttpHeaders(
            mapOf("Cookie" to "ttwid=session"),
            mapOf("Cookie" to "msToken=extra")
        )

        assertEquals("ttwid=session; msToken=extra", merged["Cookie"])
    }

    // ---------------------------------------------------------------------------------------
    // 3. Progressive vs adaptive classification when acodec is missing/empty
    // ---------------------------------------------------------------------------------------

    @Test
    fun parseVideo_missingAcodecWithAudioExtEvidence_isProgressiveNotVideoOnly() {
        val video = YtDlpJsonParser.parseVideo(
            """
            {
              "id": "7400112233445566778",
              "title": "TikTok Stub Clip",
              "webpage_url": "https://www.tiktok.com/@creator/video/7400112233445566778",
              "http_headers": { "User-Agent": "Mozilla/5.0 TikTok" },
              "formats": [
                {
                  "format_id": "h264_720p_0",
                  "url": "https://v16-webapp-prime.tiktok.com/video/tos/1.mp4",
                  "ext": "mp4",
                  "container": "mp4",
                  "vcodec": "h264",
                  "acodec": null,
                  "audio_ext": "mp4",
                  "width": 720,
                  "height": 1280,
                  "protocol": "https"
                }
              ]
            }
            """.trimIndent()
        )

        val fmt = video.formats.single()
        assertTrue("audio_ext evidence must classify the stream as progressive", fmt.isProgressive)
        assertFalse("Missing acodec is not evidence of a video-only stream", fmt.isVideoOnly)

        val plan = MediaQualityPresetSelector.select(video, MediaQualityPreset.BEST_QUALITY, apiLevel = 36)
        assertTrue(
            "TikTok stub MP4 must resolve to SingleStream, not paired MUX",
            plan is ResolvedDownloadPlan.SingleStream
        )
        plan as ResolvedDownloadPlan.SingleStream
        assertEquals("h264_720p_0", plan.format.formatId)
    }

    @Test
    fun parseVideo_dashSegmentWithoutAudioEvidence_remainsVideoOnly() {
        // The evidence check must not flip genuine DASH video-only segments into progressive.
        val video = YtDlpJsonParser.parseVideo(
            """
            {
              "id": "dash_clip",
              "title": "DASH clip",
              "formats": [
                {
                  "format_id": "137",
                  "url": "https://rr1.googlevideo.com/videoplayback",
                  "ext": "mp4",
                  "container": "m4s",
                  "vcodec": "avc1.640028",
                  "acodec": "none",
                  "width": 1920,
                  "height": 1080,
                  "protocol": "http_dash_segments"
                }
              ]
            }
            """.trimIndent()
        )

        val fmt = video.formats.single()
        assertTrue(fmt.isVideoOnly)
        assertFalse(fmt.isProgressive)
    }

    @Test
    fun describeOption_neverRendersMuxInUserFacingBadge() {
        val video = YtDlpJsonParser.parseVideo(
            """
            {
              "id": "paired_clip",
              "title": "Paired Clip",
              "formats": [
                {
                  "format_id": "137",
                  "url": "https://example.com/video.mp4",
                  "ext": "mp4",
                  "vcodec": "avc1.640028",
                  "acodec": "none",
                  "width": 1920,
                  "height": 1080,
                  "protocol": "https"
                },
                {
                  "format_id": "140",
                  "url": "https://example.com/audio.m4a",
                  "ext": "m4a",
                  "vcodec": "none",
                  "acodec": "mp4a.40.2",
                  "protocol": "https"
                }
              ]
            }
            """.trimIndent()
        )

        val plan = MediaQualityPresetSelector.select(video, MediaQualityPreset.BEST_QUALITY, apiLevel = 36)
        assertTrue("Expected an internal paired plan", plan is ResolvedDownloadPlan.PairedStreams)

        val option = VideoExtractorViewModel.describeOption(MediaQualityPreset.BEST_QUALITY, plan!!)
        assertFalse(
            "MUX is an internal strategy and must never leak into the badge: ${option.summaryBadge}",
            option.summaryBadge.contains("MUX", ignoreCase = true)
        )
        assertTrue(
            "Badge must use the real container: ${option.summaryBadge}",
            option.summaryBadge.endsWith("MP4")
        )
    }

    @Test
    fun sanitizeContainerTag_replacesMuxStyleLabelsWithNeutralFallback() {
        assertEquals("VIDEO", VideoExtractorViewModel.sanitizeContainerTag("MUX"))
        assertEquals("VIDEO", VideoExtractorViewModel.sanitizeContainerTag("hd mux"))
        assertEquals("VIDEO", VideoExtractorViewModel.sanitizeContainerTag("PAIRED"))
        assertEquals("MP4", VideoExtractorViewModel.sanitizeContainerTag("mp4"))
        assertEquals("WEBM", VideoExtractorViewModel.sanitizeContainerTag("webm"))
        assertEquals("VIDEO", VideoExtractorViewModel.sanitizeContainerTag(""))
    }

    // ---------------------------------------------------------------------------------------
    // 4. TikTok photo mode routing
    // ---------------------------------------------------------------------------------------

    @Test
    fun classifyUrl_tiktokPhotoAndSlideRouteToExtractorPlatformForPhotoGallery() {
        val photoUrls = listOf(
            "https://www.tiktok.com/@creator/photo/7400112233445566778",
            "https://www.tiktok.com/@creator/slide/7400112233445566778",
            "https://m.tiktok.com/@creator/photo/7400112233445566778",
            "https://www.tiktok.com/@creator/slides/7400112233445566778"
        )

        for (url in photoUrls) {
            assertEquals(
                "TikTok photo post must route to extractor for Photo Gallery extraction: $url",
                UrlRoute.EXTRACTOR_PLATFORM,
                ExtractorUrlRouter.classifyUrl(url)
            )
            assertTrue(ExtractorUrlRouter.isTikTokPhotoModeUrl(url))
        }
    }

    @Test
    fun classifyUrl_tiktokVideoUrlsKeepExtractorPlatformRouting() {
        // Non-photo TikTok URL types must be routed exactly as before.
        val videoUrls = listOf(
            "https://www.tiktok.com/@creator/video/7400112233445566778",
            "https://vt.tiktok.com/ZSGHNKEUk/",
            "https://vm.tiktok.com/ZSGQa5mpS/",
            "https://www.tiktok.com/t/ZT8abcd/",
            "https://www.tiktok.com/@creator"
        )

        for (url in videoUrls) {
            assertEquals(
                "TikTok video URL must keep using the extractor: $url",
                UrlRoute.EXTRACTOR_PLATFORM,
                ExtractorUrlRouter.classifyUrl(url)
            )
            assertFalse(ExtractorUrlRouter.isTikTokPhotoModeUrl(url))
        }
    }

    @Test
    fun classifyUrl_photoPathOnNonTikTokHostIsUnaffected() {
        // The photo/slide branch is strictly scoped to TikTok hosts.
        assertEquals(
            UrlRoute.BROWSER_GRABBER_PAGE,
            ExtractorUrlRouter.classifyUrl("https://example.com/photo/123")
        )
        assertEquals(
            UrlRoute.EXTRACTOR_PLATFORM,
            ExtractorUrlRouter.classifyUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
    }
}
