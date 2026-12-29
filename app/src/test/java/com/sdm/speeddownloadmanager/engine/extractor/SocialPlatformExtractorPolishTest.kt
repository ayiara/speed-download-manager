package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.ui.extractor.ExtractorMediaHint
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SocialPlatformExtractorPolishTest {

    private fun localizedResources(languageTag: String): Resources {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(baseContext.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(languageTag))
        }
        return baseContext.createConfigurationContext(config).resources
    }

    // -------------------------------------------------------------------------
    // 1. ExtractorMediaHint & ExtractorUrlRouter classification
    // -------------------------------------------------------------------------

    @Test
    fun extractorMediaHint_classifiesPinterestFacebookReelsAndXAccurately() {
        // Pinterest -> MEDIA
        val pinterestUrls = listOf(
            "https://www.pinterest.com/pin/123456789012345678/",
            "https://id.pinterest.com/pin/987654321098765432/",
            "https://www.pinterest.co.uk/pin/456789012345/",
            "https://www.pinterest.de/pin/cozy-room--777888999/",
            "https://pin.it/3AbCdEf"
        )
        for (url in pinterestUrls) {
            assertEquals("Expected MEDIA hint for $url", ExtractorMediaHint.MEDIA, ExtractorMediaHint.fromUrl(url))
            assertEquals("Expected EXTRACTOR_PLATFORM route for $url", UrlRoute.EXTRACTOR_PLATFORM, ExtractorUrlRouter.classifyUrl(url))
        }

        // Spoofed Pinterest domains must NOT route to extractor
        assertEquals(
            UrlRoute.BROWSER_GRABBER_PAGE,
            ExtractorUrlRouter.classifyUrl("https://pinterest.evil.com/pin/123456789/")
        )
        assertEquals(
            UrlRoute.BROWSER_GRABBER_PAGE,
            ExtractorUrlRouter.classifyUrl("https://not-pinterest.com/pin/123456789/")
        )

        // Facebook Reels / video share -> VIDEO
        val fbVideoUrls = listOf(
            "https://www.facebook.com/reel/123456789012345",
            "https://www.facebook.com/reels/123456789012345/",
            "https://m.facebook.com/reel/123456789012345",
            "https://www.facebook.com/share/r/1AbCdEfGh/",
            "https://www.facebook.com/share/v/1XyZaBcDe/",
            "https://fb.watch/r9s8t7u6v5/"
        )
        for (url in fbVideoUrls) {
            assertEquals("Expected VIDEO hint for $url", ExtractorMediaHint.VIDEO, ExtractorMediaHint.fromUrl(url))
            assertEquals("Expected EXTRACTOR_PLATFORM route for $url", UrlRoute.EXTRACTOR_PLATFORM, ExtractorUrlRouter.classifyUrl(url))
        }

        // Facebook photo / share/p -> MEDIA
        val fbMediaUrls = listOf(
            "https://www.facebook.com/share/p/1PqRsTuVw/",
            "https://www.facebook.com/photo/?fbid=123456789",
            "https://www.facebook.com/photo.php?fbid=123456789",
            "https://www.facebook.com/examplepage/photos/a.111/222/"
        )
        for (url in fbMediaUrls) {
            assertEquals("Expected MEDIA hint for $url", ExtractorMediaHint.MEDIA, ExtractorMediaHint.fromUrl(url))
        }

        // X (Twitter) -> MEDIA (video, GIF, or 1-4 photos)
        val xUrls = listOf(
            "https://x.com/androiddev/status/1890000000000000001",
            "https://twitter.com/androiddev/status/1890000000000000001",
            "https://mobile.twitter.com/androiddev/status/1890000000000000001",
            "https://t.co/AbCdEf1234"
        )
        for (url in xUrls) {
            assertEquals("Expected MEDIA hint for $url", ExtractorMediaHint.MEDIA, ExtractorMediaHint.fromUrl(url))
        }
    }

    @Test
    fun extractorMediaHint_preservesExistingTikTokInstagramAndYouTubeBehavior() {
        assertEquals(ExtractorMediaHint.VIDEO, ExtractorMediaHint.fromUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(ExtractorMediaHint.VIDEO, ExtractorMediaHint.fromUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(ExtractorMediaHint.VIDEO, ExtractorMediaHint.fromUrl("https://www.tiktok.com/@creator/video/7412345678901234567"))
        assertEquals(ExtractorMediaHint.PHOTO, ExtractorMediaHint.fromUrl("https://www.tiktok.com/@creator/photo/7412345678901234567"))
        assertEquals(ExtractorMediaHint.MEDIA, ExtractorMediaHint.fromUrl("https://vt.tiktok.com/ZSFxyz789/"))
        assertEquals(ExtractorMediaHint.VIDEO, ExtractorMediaHint.fromUrl("https://www.instagram.com/reel/C5AbCdEfGhI/"))
        assertEquals(ExtractorMediaHint.MEDIA, ExtractorMediaHint.fromUrl("https://www.instagram.com/p/C5AbCdEfGhI/"))
    }

    // -------------------------------------------------------------------------
    // 2. SSRF & Domain-Pinned Redirect Validation
    // -------------------------------------------------------------------------

    @Test
    fun socialRedirectValidation_allowsSamePlatformPublicTargetsAndBlocksSsrf() {
        assertTrue(
            SocialPlatformUrlHelper.isAllowedRedirectTarget(
                "https://pin.it/3AbCdEf",
                "https://www.pinterest.com/pin/123456789012345678/"
            )
        )
        assertTrue(
            SocialPlatformUrlHelper.isAllowedRedirectTarget(
                "https://fb.watch/abc123/",
                "https://www.facebook.com/reel/987654321012345/"
            )
        )
        assertTrue(
            SocialPlatformUrlHelper.isAllowedRedirectTarget(
                "https://www.facebook.com/share/r/1AbCdEf/",
                "https://m.facebook.com/reel/987654321012345/"
            )
        )

        val blockedTargets = listOf(
            "http://127.0.0.1/pin/123456789",
            "http://localhost:8080/pin/123456789",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.0.0.1/internal",
            "http://192.168.1.1/router",
            "http://[::1]/secret",
            "file:///etc/passwd",
            "https://evil.example.com/pin/123456789/"
        )
        for (target in blockedTargets) {
            assertFalse(
                "Must block Pinterest redirect target: $target",
                SocialPlatformUrlHelper.isAllowedRedirectTarget("https://pin.it/3AbCdEf", target)
            )
            assertFalse(
                "Must block Facebook redirect target: $target",
                SocialPlatformUrlHelper.isAllowedRedirectTarget("https://fb.watch/abc123/", target)
            )
        }
    }

    // -------------------------------------------------------------------------
    // 3. Pinterest Photo Pin Parser
    // -------------------------------------------------------------------------

    @Test
    fun parsePinterestPinPhotoFromHtml_prefersOriginalsAndFiltersAvatarsAndSmallThumbnails() {
        val html = """
            <!doctype html><html><head>
            <meta property="og:title" content="Minimalist Desk Setup" />
            <meta property="og:image" content="https://i.pinimg.com/736x/aa/bb/cc/mainpinhash123.jpg" />
            </head><body>
            <img src="https://i.pinimg.com/75x75_RS/11/22/33/avatar_user.jpg" />
            <img src="https://i.pinimg.com/236x/44/55/66/small_board_thumb.jpg" />
            <img src="https://s.pinimg.com/webapp/favicon_48x48.png" />
            <script id="__PWS_INITIAL_PROPS__" type="application/json">
            {
              "initialReduxState": {
                "pins": {
                  "999999999999": {
                    "id": "999999999999",
                    "grid_title": "Unrelated Board Pin",
                    "images": {
                      "orig": { "url": "https://i.pinimg.com/originals/ff/ee/dd/otherpin.jpg", "width": 800, "height": 1000 }
                    }
                  },
                  "123456789012": {
                    "id": "123456789012",
                    "grid_title": "Minimalist AMOLED Desk",
                    "pinner": { "username": "desk_creator" },
                    "images": {
                      "236x": { "url": "https://i.pinimg.com/236x/aa/bb/cc/mainpinhash123.jpg", "width": 236, "height": 354 },
                      "736x": { "url": "https://i.pinimg.com/736x/aa/bb/cc/mainpinhash123.jpg", "width": 736, "height": 1104 },
                      "orig": { "url": "https://i.pinimg.com/originals/aa/bb/cc/mainpinhash123.jpg", "width": 2160, "height": 3240 }
                    }
                  }
                }
              }
            }
            </script>
            </body></html>
        """.trimIndent()

        val gallery = PhotoGalleryHtmlParser.parsePinterestPinPhotoFromHtml(
            html = html,
            pageUrl = "https://www.pinterest.com/pin/123456789012/"
        )

        assertNotNull("Expected Pinterest pin image to be parsed", gallery)
        gallery!!
        assertEquals(PhotoGalleryHtmlParser.PLATFORM_PINTEREST, gallery.platform)
        assertEquals("123456789012", gallery.id)
        assertEquals("desk_creator", gallery.author)
        assertEquals("Minimalist AMOLED Desk", gallery.title)
        assertEquals(1, gallery.items.size)
        assertEquals(
            "https://i.pinimg.com/originals/aa/bb/cc/mainpinhash123.jpg",
            gallery.items[0].imageUrl
        )
        assertEquals(2160, gallery.items[0].width)
        assertEquals(3240, gallery.items[0].height)
        assertEquals("jpg", gallery.items[0].extension)
        assertFalse(gallery.items[0].isVideo)
        assertEquals(
            "desk_creator_123456789012_01.jpg",
            PhotoGalleryHtmlParser.buildGalleryItemFileName(gallery, gallery.items[0], 1)
        )
    }

    @Test
    fun parsePinterestPinPhotoFromHtml_rejectsAvatarsIconsAndBoardThumbsWhenNoMainPinImageExists() {
        val junkOnlyHtml = """
            <html><head>
            <meta property="og:image" content="https://s.pinimg.com/webapp/logo_trans_144x144.png" />
            </head><body>
            <img src="https://i.pinimg.com/avatars/user123_140.jpg" />
            <img src="https://i.pinimg.com/75x75_RS/11/22/33/avatar.jpg" />
            <img src="https://i.pinimg.com/236x/11/22/33/tiny.jpg" />
            </body></html>
        """.trimIndent()

        val gallery = PhotoGalleryHtmlParser.parsePinterestPinPhotoFromHtml(
            html = junkOnlyHtml,
            pageUrl = "https://www.pinterest.com/pin/555666777888/"
        )
        assertNull("Avatars, icons, and 236x board thumbs must not be extracted as Pin photos", gallery)
    }

    // -------------------------------------------------------------------------
    // 4. X (Twitter) 1-4 Photo Tweet Parser & Quality Upgrade
    // -------------------------------------------------------------------------

    @Test
    fun parseXPhotoTweetFromJson_extractsUpToFourPhotosUpgradedToOrigAndGeneratesNumberedNames() {
        val syndicationJson = """
            {
              "id_str": "1890000000000000001",
              "text": "AMOLED wallpaper pack",
              "user": { "screen_name": "pixel_artist" },
              "mediaDetails": [
                {
                  "type": "photo",
                  "media_url_https": "https://pbs.twimg.com/media/GWphoto001?format=jpg&name=small",
                  "original_info": { "width": 2048, "height": 1536 }
                },
                {
                  "type": "photo",
                  "media_url_https": "https://pbs.twimg.com/media/GWphoto001.jpg:large"
                },
                {
                  "type": "photo",
                  "media_url_https": "https://pbs.twimg.com/media/GWphoto002?format=png&name=medium",
                  "original_info": { "width": 1920, "height": 1080 }
                },
                {
                  "type": "photo",
                  "media_url_https": "https://pbs.twimg.com/media/GWphoto003.jpg"
                },
                {
                  "type": "photo",
                  "media_url_https": "https://pbs.twimg.com/media/GWphoto004?format=webp&name=360x360"
                },
                {
                  "type": "photo",
                  "media_url_https": "https://pbs.twimg.com/media/GWphoto005?format=jpg&name=small"
                }
              ]
            }
        """.trimIndent()

        val gallery = PhotoGalleryHtmlParser.parseXPhotoTweetFromJson(
            jsonText = syndicationJson,
            pageUrl = "https://x.com/pixel_artist/status/1890000000000000001"
        )

        assertNotNull("Expected X photo tweet to be parsed", gallery)
        gallery!!
        assertEquals(PhotoGalleryHtmlParser.PLATFORM_X, gallery.platform)
        assertEquals("1890000000000000001", gallery.id)
        assertEquals("pixel_artist", gallery.author)
        assertEquals("AMOLED wallpaper pack", gallery.title)
        // Duplicate GWphoto001 collapsed while preserving all 5 distinct tweet photos
        assertEquals(5, gallery.items.size)
        assertEquals("https://pbs.twimg.com/media/GWphoto001?format=jpg&name=orig", gallery.items[0].imageUrl)
        assertEquals("jpg", gallery.items[0].extension)
        assertEquals("https://pbs.twimg.com/media/GWphoto002?format=png&name=orig", gallery.items[1].imageUrl)
        assertEquals("png", gallery.items[1].extension)
        assertEquals("https://pbs.twimg.com/media/GWphoto003.jpg?name=orig", gallery.items[2].imageUrl)
        assertEquals("jpg", gallery.items[2].extension)
        assertEquals("https://pbs.twimg.com/media/GWphoto004?format=webp&name=orig", gallery.items[3].imageUrl)
        assertEquals("webp", gallery.items[3].extension)
        assertEquals("https://pbs.twimg.com/media/GWphoto005?format=jpg&name=orig", gallery.items[4].imageUrl)
        assertEquals("jpg", gallery.items[4].extension)

        assertEquals(
            "pixel_artist_1890000000000000001_01.jpg",
            PhotoGalleryHtmlParser.buildGalleryItemFileName(gallery, gallery.items[0], 1)
        )
        assertEquals(
            "pixel_artist_1890000000000000001_02.png",
            PhotoGalleryHtmlParser.buildGalleryItemFileName(gallery, gallery.items[1], 2)
        )
    }

    @Test
    fun parseXPhotoTweetFromJson_skipsVideoAndAnimatedGifEntries() {
        val videoTweetJson = """
            {
              "id_str": "1890000000000000099",
              "text": "Clip",
              "user": { "screen_name": "video_creator" },
              "mediaDetails": [
                {
                  "type": "video",
                  "media_url_https": "https://pbs.twimg.com/ext_tw_video_thumb/189/pu/img/thumb.jpg"
                },
                {
                  "type": "animated_gif",
                  "media_url_https": "https://pbs.twimg.com/tweet_video_thumb/abc123.jpg"
                }
              ]
            }
        """.trimIndent()

        val gallery = PhotoGalleryHtmlParser.parseXPhotoTweetFromJson(
            jsonText = videoTweetJson,
            pageUrl = "https://x.com/video_creator/status/1890000000000000099"
        )
        assertNull("Video and GIF entries must not be returned by photo fallback", gallery)
    }

    @Test
    fun parseXPhotoTweetFromHtml_filtersProfileImagesEmojiVideoThumbsAndCards() {
        val html = """
            <html><head>
            <meta property="og:title" content="Travel Shots" />
            <meta property="og:image" content="https://pbs.twimg.com/profile_images/12345/avatar_normal.jpg" />
            <meta name="twitter:image" content="https://pbs.twimg.com/media/GXhiking01?format=jpg&amp;name=large" />
            </head><body>
            <img src="https://pbs.twimg.com/profile_banners/12345/banner.jpg" />
            <img src="https://pbs.twimg.com/ext_tw_video_thumb/12345/pu/img/vid.jpg" />
            <img src="https://pbs.twimg.com/card_img/99999/promo.jpg" />
            <img src="https://abs-0.twimg.com/emoji/v2/svg/1f525.svg" />
            <img src="https://pbs.twimg.com/media/GXhiking02.png:medium" />
            </body></html>
        """.trimIndent()

        val gallery = PhotoGalleryHtmlParser.parseXPhotoTweetFromHtml(
            html = html,
            pageUrl = "https://twitter.com/hiker/status/1891112223334445556"
        )

        assertNotNull(gallery)
        gallery!!
        assertEquals(2, gallery.items.size)
        assertEquals("https://pbs.twimg.com/media/GXhiking01?format=jpg&name=orig", gallery.items[0].imageUrl)
        assertEquals("https://pbs.twimg.com/media/GXhiking02.png?name=orig", gallery.items[1].imageUrl)
        assertEquals("hiker", gallery.author)
    }

    @Test
    fun parseXPhotoTweetFromJson_parsesFxTwitterSevenPhotosAndVxTwitterMediaExtended() {
        val fxPhotos = (1..7).joinToString(",") { idx ->
            """{ "type": "photo", "url": "https://pbs.twimg.com/media/HY9roman00$idx.jpg?name=large", "width": 1080, "height": 1350 }"""
        }
        val fxJson = """
            {
              "code": 200,
              "tweet": {
                "id": "2130037478379663637",
                "text": "Seven images. Take it all in.",
                "author": { "screen_name": "NASA" },
                "media": { "photos": [ $fxPhotos ] }
              }
            }
        """.trimIndent()
        val fxGallery = PhotoGalleryHtmlParser.parseXPhotoTweetFromJson(
            jsonText = fxJson,
            pageUrl = "https://x.com/NASA/status/2130037478379663637",
            extractionSource = PhotoGalleryHtmlParser.SOURCE_X_FXTWITTER_JSON
        )
        assertNotNull("Expected FxTwitter 7-photo tweet to parse", fxGallery)
        fxGallery!!
        assertEquals("NASA", fxGallery.author)
        assertEquals(7, fxGallery.items.size)
        assertEquals("https://pbs.twimg.com/media/HY9roman007.jpg?name=orig", fxGallery.items[6].imageUrl)

        val vxJson = """
            {
              "tweetID": "2119846862286930036",
              "text": "VxTwitter multi-photo",
              "user_screen_name": "NASA",
              "media_extended": [
                { "type": "image", "url": "https://pbs.twimg.com/media/HWvx0001.jpg", "size": { "width": 2048, "height": 1366 } },
                { "type": "video", "url": "https://video.twimg.com/ext_tw_video/123/pu/vid/clip.mp4" },
                { "type": "image", "url": "https://pbs.twimg.com/media/HWvx0002.png", "size": { "width": 1920, "height": 1080 } }
              ]
            }
        """.trimIndent()
        val vxGallery = PhotoGalleryHtmlParser.parseXPhotoTweetFromJson(
            jsonText = vxJson,
            pageUrl = "https://x.com/NASA/status/2119846862286930036",
            extractionSource = PhotoGalleryHtmlParser.SOURCE_X_VXTWITTER_JSON
        )
        assertNotNull("Expected VxTwitter media_extended photos to parse", vxGallery)
        vxGallery!!
        assertEquals("NASA", vxGallery.author)
        assertEquals(2, vxGallery.items.size)
        assertEquals("https://pbs.twimg.com/media/HWvx0001.jpg?name=orig", vxGallery.items[0].imageUrl)
        assertEquals("https://pbs.twimg.com/media/HWvx0002.png?name=orig", vxGallery.items[1].imageUrl)
    }

    // -------------------------------------------------------------------------
    // 5. End-to-End YtDlpExtractor Redirect & Fallback Wiring
    // -------------------------------------------------------------------------

    @Test
    fun ytDlpExtractor_resolvesPinItShortLinkAndFallsBackToPinterestPhotoGallery() = runBlocking {
        val seenYtDlpUrl = AtomicReference<String?>(null)
        val extractor = YtDlpExtractor(
            processRunner = dummyProcessRunner(),
            socialShortLinkResolver = SocialShortLinkResolver { url, _ ->
                if (url == "https://pin.it/3AbCdEf") {
                    "https://www.pinterest.com/pin/123456789012/"
                } else null
            },
            socialPhotoPageFetcher = SocialPhotoPageFetcher { url, _, _ ->
                url to """
                    <html><head>
                    <meta property="og:title" content="Nordic Architecture" />
                    <meta property="og:image" content="https://i.pinimg.com/originals/12/34/56/nordic.jpg" />
                    </head><body></body></html>
                """.trimIndent()
            },
            extractInfoJsonOverride = { options ->
                seenYtDlpUrl.set(options.url)
                Result.failure(
                    YtDlpExecutionException(
                        exitCode = 1,
                        stdout = "",
                        stderr = "ERROR: [Pinterest] 123456789012: No video formats found!",
                        message = "No video formats found!"
                    )
                )
            }
        )

        val result = extractor.extractSingleOrPlaylist("https://pin.it/3AbCdEf")
        assertTrue("Expected Pinterest photo fallback success", result.isSuccess)
        assertEquals("https://www.pinterest.com/pin/123456789012/", seenYtDlpUrl.get())
        val page = result.getOrThrow() as ExtractedPage.PhotoGallery
        assertEquals(PhotoGalleryHtmlParser.PLATFORM_PINTEREST, page.gallery.platform)
        assertEquals(
            "https://i.pinimg.com/originals/12/34/56/nordic.jpg",
            page.gallery.items.single().imageUrl
        )
    }

    @Test
    fun ytDlpExtractor_resolvesFacebookShareLinkCleanlyForYtDlp() = runBlocking {
        val seenYtDlpUrl = AtomicReference<String?>(null)
        val extractor = YtDlpExtractor(
            processRunner = dummyProcessRunner(),
            socialShortLinkResolver = SocialShortLinkResolver { _, _ ->
                "https://www.facebook.com/reel/987654321/"
            },
            extractInfoJsonOverride = { options ->
                seenYtDlpUrl.set(options.url)
                successVideoWorkerResult(options.url, "987654321", "Street Food Reel")
            }
        )

        val result = extractor.extractSingleOrPlaylist("https://www.facebook.com/share/r/1AbCdEfGh/")
        assertTrue(result.isSuccess)
        assertEquals("https://www.facebook.com/reel/987654321/", seenYtDlpUrl.get())
        assertTrue(result.getOrThrow() is ExtractedPage.Single)
    }

    @Test
    fun ytDlpExtractor_xPhotoTweetFallsBackToGalleryWhileVideoTweetStaysOnYtDlp() = runBlocking {
        // Case A: Photo-only tweet -> yt-dlp fails with no video -> syndication JSON photo fallback returns 2 photos
        val photoFetcherCalls = AtomicInteger(0)
        val photoExtractor = YtDlpExtractor(
            processRunner = dummyProcessRunner(),
            socialPhotoPageFetcher = SocialPhotoPageFetcher { url, _, _ ->
                photoFetcherCalls.incrementAndGet()
                url to """
                    {
                      "id_str": "1890000000000000001",
                      "text": "Dual Photo",
                      "user": { "screen_name": "photographer" },
                      "photos": [
                        { "url": "https://pbs.twimg.com/media/GWdual001?format=jpg&name=large", "width": 1600, "height": 1200 },
                        { "url": "https://pbs.twimg.com/media/GWdual002?format=jpg&name=large", "width": 1600, "height": 1200 }
                      ]
                    }
                """.trimIndent()
            },
            extractInfoJsonOverride = {
                Result.failure(
                    YtDlpExecutionException(
                        exitCode = 1,
                        stdout = "",
                        stderr = "ERROR: [twitter] 1890000000000000001: No video could be found in this tweet",
                        message = "No video could be found in this tweet"
                    )
                )
            }
        )
        val photoResult = photoExtractor.extractSingleOrPlaylist("https://x.com/photographer/status/1890000000000000001")
        assertTrue("Expected photo tweet fallback success", photoResult.isSuccess)
        val galleryPage = photoResult.getOrThrow() as ExtractedPage.PhotoGallery
        assertEquals(2, galleryPage.gallery.items.size)
        assertEquals(1, photoFetcherCalls.get())

        // Case B: Video/GIF tweet -> yt-dlp succeeds -> photo fallback is NEVER called
        val videoFetcherCalls = AtomicInteger(0)
        val videoExtractor = YtDlpExtractor(
            processRunner = dummyProcessRunner(),
            socialPhotoPageFetcher = SocialPhotoPageFetcher { _, _, _ ->
                videoFetcherCalls.incrementAndGet()
                null
            },
            extractInfoJsonOverride = { options ->
                successVideoWorkerResult(options.url, "1890000000000000002", "X Video")
            }
        )
        val videoResult = videoExtractor.extractSingleOrPlaylist("https://x.com/creator/status/1890000000000000002")
        assertTrue(videoResult.isSuccess)
        assertTrue(videoResult.getOrThrow() is ExtractedPage.Single)
        assertEquals("Video tweet must stay on yt-dlp without invoking photo fallback", 0, videoFetcherCalls.get())
    }

    @Test
    fun ytDlpExtractor_xPhotoFallsBackToFxTwitterAndVxTwitterWhenSyndicationFails() = runBlocking {
        // Case A: Syndication returns null (HTTP 403) -> FxTwitter succeeds
        val requestedUrlsA = mutableListOf<String>()
        val fxExtractor = YtDlpExtractor(
            processRunner = dummyProcessRunner(),
            socialPhotoPageFetcher = SocialPhotoPageFetcher { url, _, _ ->
                requestedUrlsA.add(url)
                if (url.startsWith("https://api.fxtwitter.com/")) {
                    url to """
                        {
                          "tweet": {
                            "id": "2119846862286930036",
                            "text": "Four NASA photos",
                            "author": { "screen_name": "NASA" },
                            "media": {
                              "photos": [
                                { "url": "https://pbs.twimg.com/media/HWs1ch3WUAAyaeo.jpg", "width": 6720, "height": 4480 },
                                { "url": "https://pbs.twimg.com/media/HWs1dCeWsAAl3Fo.jpg", "width": 2048, "height": 1366 }
                              ]
                            }
                          }
                        }
                    """.trimIndent()
                } else {
                    null
                }
            },
            extractInfoJsonOverride = {
                Result.failure(
                    YtDlpExecutionException(
                        exitCode = 1,
                        stdout = "",
                        stderr = "ERROR: [twitter] 2119846862286930036: No video could be found in this tweet",
                        message = "No video could be found in this tweet"
                    )
                )
            }
        )
        val fxResult = fxExtractor.extractSingleOrPlaylist("https://x.com/NASA/status/2119846862286930036")
        assertTrue("Expected FxTwitter fallback success", fxResult.isSuccess)
        val fxGallery = (fxResult.getOrThrow() as ExtractedPage.PhotoGallery).gallery
        assertEquals(2, fxGallery.items.size)
        assertEquals(PhotoGalleryHtmlParser.SOURCE_X_FXTWITTER_JSON, fxGallery.extractionSource)
        assertTrue(requestedUrlsA[0].startsWith("https://cdn.syndication.twimg.com/"))
        assertEquals("https://api.fxtwitter.com/NASA/status/2119846862286930036", requestedUrlsA[1])

        // Case B: Syndication + FxTwitter fail -> VxTwitter succeeds
        val requestedUrlsB = mutableListOf<String>()
        val vxExtractor = YtDlpExtractor(
            processRunner = dummyProcessRunner(),
            socialPhotoPageFetcher = SocialPhotoPageFetcher { url, _, _ ->
                requestedUrlsB.add(url)
                if (url.startsWith("https://api.vxtwitter.com/")) {
                    url to """
                        {
                          "tweetID": "2119846862286930036",
                          "text": "Vx fallback",
                          "user_screen_name": "NASA",
                          "media_extended": [
                            { "type": "image", "url": "https://pbs.twimg.com/media/HWs1ch3WUAAyaeo.jpg" }
                          ]
                        }
                    """.trimIndent()
                } else {
                    null
                }
            },
            extractInfoJsonOverride = {
                Result.failure(
                    YtDlpExecutionException(
                        exitCode = 1,
                        stdout = "",
                        stderr = "ERROR: [twitter] 2119846862286930036: No video could be found in this tweet",
                        message = "No video could be found in this tweet"
                    )
                )
            }
        )
        val vxResult = vxExtractor.extractSingleOrPlaylist("https://x.com/NASA/status/2119846862286930036")
        assertTrue("Expected VxTwitter fallback success", vxResult.isSuccess)
        val vxGallery = (vxResult.getOrThrow() as ExtractedPage.PhotoGallery).gallery
        assertEquals(1, vxGallery.items.size)
        assertEquals(PhotoGalleryHtmlParser.SOURCE_X_VXTWITTER_JSON, vxGallery.extractionSource)
        assertEquals("https://api.vxtwitter.com/NASA/status/2119846862286930036", requestedUrlsB[2])
    }

    @Test
    fun ytDlpExtractor_xPhotoTweetWithExternalLinkedVideoPrefersNativePhotos() = runBlocking {
        // yt-dlp followed https://www.nasa.gov/RomanFirstImages/ from the tweet text and returned a Generic video
        val externalVideoJson = JSONObject(
            """
            {
              "id": "roman-video-1",
              "title": "Roman's First Images - NASA Science (1)",
              "extractor": "generic",
              "extractor_key": "Generic",
              "webpage_url": "https://www.nasa.gov/RomanFirstImages/",
              "formats": [
                {
                  "format_id": "mp4",
                  "ext": "mp4",
                  "url": "https://www.nasa.gov/video/roman.mp4"
                }
              ]
            }
            """.trimIndent()
        )
        val externalWorkerResult = Result.success(
            YtDlpWorkerExtractResult(
                infoJson = externalVideoJson,
                pid = 1,
                timing = YtDlpWorkerTiming(true, 0L, 1L, 1L)
            )
        )

        // Tweet HAS native photos -> must return PhotoGallery instead of unrelated external webpage video
        val photoTweetExtractor = YtDlpExtractor(
            processRunner = dummyProcessRunner(),
            socialPhotoPageFetcher = SocialPhotoPageFetcher { url, _, _ ->
                if (url.startsWith("https://api.fxtwitter.com/")) {
                    url to """
                        {
                          "tweet": {
                            "id": "2130037478379663637",
                            "text": "Seven images. Dive in: https://www.nasa.gov/RomanFirstImages/",
                            "author": { "screen_name": "NASA" },
                            "media": {
                              "photos": [
                                { "url": "https://pbs.twimg.com/media/HY9oPZjW8AA6ZJJ.jpg" },
                                { "url": "https://pbs.twimg.com/media/HY9m9ZOXMAAfqak.jpg" }
                              ]
                            }
                          }
                        }
                    """.trimIndent()
                } else {
                    null
                }
            },
            extractInfoJsonOverride = { externalWorkerResult }
        )
        val photoOutcome = photoTweetExtractor.extractSingleOrPlaylist("https://x.com/NASA/status/2130037478379663637")
        assertTrue("Expected native photo gallery to take precedence", photoOutcome.isSuccess)
        val gallery = (photoOutcome.getOrThrow() as ExtractedPage.PhotoGallery).gallery
        assertEquals(2, gallery.items.size)

        // Text-only tweet with NO native photos -> must still preserve the external linked video
        val textOnlyExtractor = YtDlpExtractor(
            processRunner = dummyProcessRunner(),
            socialPhotoPageFetcher = SocialPhotoPageFetcher { _, _, _ -> null },
            extractInfoJsonOverride = { externalWorkerResult }
        )
        val linkedVideoOutcome = textOnlyExtractor.extractSingleOrPlaylist("https://x.com/NASA/status/2130037478379663637")
        assertTrue("Expected external linked video to be preserved when tweet has no photos", linkedVideoOutcome.isSuccess)
        assertTrue(linkedVideoOutcome.getOrThrow() is ExtractedPage.Single)
    }

    @Test
    fun ytDlpExtractor_ignoresUnsafeSsrfRedirectFromPinIt() = runBlocking {
        val seenYtDlpUrl = AtomicReference<String?>(null)
        val extractor = YtDlpExtractor(
            processRunner = dummyProcessRunner(),
            socialShortLinkResolver = SocialShortLinkResolver { _, _ ->
                "http://127.0.0.1:8080/internal-admin"
            },
            extractInfoJsonOverride = { options ->
                seenYtDlpUrl.set(options.url)
                Result.failure(
                    YtDlpExecutionException(
                        exitCode = 1,
                        stdout = "",
                        stderr = "ERROR: [Pinterest] pin.it: login required",
                        message = "login required"
                    )
                )
            }
        )

        extractor.extractSingleOrPlaylist("https://pin.it/3BadRedirect")
        assertEquals(
            "Unsafe SSRF redirect target must be ignored",
            "https://pin.it/3BadRedirect",
            seenYtDlpUrl.get()
        )
    }

    // -------------------------------------------------------------------------
    // 6. YtDlpErrorSanitizer Bilingual (EN & ID) Platform Mapping
    // -------------------------------------------------------------------------

    @Test
    fun errorSanitizer_mapsFacebookXAndPinterestErrorsCleanlyInEnglishAndIndonesian() {
        val en = localizedResources("en")
        val id = localizedResources("in")

        // 1. Facebook login wall
        val fbLogin = YtDlpErrorSanitizer.sanitizeRawMessage(
            raw = "ERROR: [facebook] 123456: This video is only visible to logged in users. Use --cookies-from-browser; please report this issue on https://github.com/yt-dlp/yt-dlp/issues",
            sourceUrl = "https://www.facebook.com/reel/123456/"
        )
        assertEquals(SanitizedExtractorErrorKind.LOGIN_REQUIRED, fbLogin.kind)
        assertEquals(SocialPlatformUrlHelper.PLATFORM_FACEBOOK, fbLogin.platform)
        assertTrue(fbLogin.canOpenInBrowser)
        assertFalse(fbLogin.message.contains("github.com/yt-dlp", ignoreCase = true))
        assertTrue(en.getString(YtDlpErrorSanitizer.titleResFor(fbLogin.kind, fbLogin.platform)).contains("Facebook"))
        assertTrue(en.getString(YtDlpErrorSanitizer.descriptionResFor(fbLogin.kind, fbLogin.platform)).contains("Speed Browser"))
        assertTrue(id.getString(YtDlpErrorSanitizer.titleResFor(fbLogin.kind, fbLogin.platform)).contains("Facebook"))
        assertTrue(id.getString(YtDlpErrorSanitizer.descriptionResFor(fbLogin.kind, fbLogin.platform)).contains("Speed Browser"))

        // 2. Facebook private / friends-only
        val fbPrivate = YtDlpErrorSanitizer.sanitizeRawMessage(
            raw = "ERROR: [facebook] 999: This video is private or only visible to friends",
            sourceUrl = "https://fb.watch/abc123/"
        )
        assertEquals(SanitizedExtractorErrorKind.PRIVATE_POST, fbPrivate.kind)
        assertEquals(SocialPlatformUrlHelper.PLATFORM_FACEBOOK, fbPrivate.platform)
        assertTrue(en.getString(YtDlpErrorSanitizer.descriptionResFor(fbPrivate.kind, fbPrivate.platform)).contains("friends"))
        assertTrue(id.getString(YtDlpErrorSanitizer.descriptionResFor(fbPrivate.kind, fbPrivate.platform)).contains("teman"))

        // 3. Facebook removed/invalid share link
        val fbUnavailable = YtDlpErrorSanitizer.sanitizeRawMessage(
            raw = "ERROR: [facebook] share: This content isn't available right now",
            sourceUrl = "https://www.facebook.com/share/r/invalid123/"
        )
        assertEquals(SanitizedExtractorErrorKind.NO_MEDIA_FOUND, fbUnavailable.kind)
        assertEquals(SocialPlatformUrlHelper.PLATFORM_FACEBOOK, fbUnavailable.platform)
        assertTrue(en.getString(YtDlpErrorSanitizer.titleResFor(fbUnavailable.kind, fbUnavailable.platform)).contains("Facebook"))
        assertTrue(id.getString(YtDlpErrorSanitizer.titleResFor(fbUnavailable.kind, fbUnavailable.platform)).contains("Facebook"))

        // 4. X protected tweet
        val xProtected = YtDlpErrorSanitizer.sanitizeRawMessage(
            raw = "ERROR: [twitter] 18900001: Error(s) while querying API: You're unable to view this post because this account's posts are protected.",
            sourceUrl = "https://x.com/locked_user/status/18900001"
        )
        assertEquals(SanitizedExtractorErrorKind.PRIVATE_POST, xProtected.kind)
        assertEquals(SocialPlatformUrlHelper.PLATFORM_X, xProtected.platform)
        assertTrue(en.getString(YtDlpErrorSanitizer.titleResFor(xProtected.kind, xProtected.platform)).contains("Protected"))
        assertTrue(id.getString(YtDlpErrorSanitizer.titleResFor(xProtected.kind, xProtected.platform)).contains("terkunci"))

        // 5. X sensitive / NSFW content
        val xNsfw = YtDlpErrorSanitizer.sanitizeRawMessage(
            raw = "ERROR: [twitter] 18900002: NSFW tweet requires authentication",
            sourceUrl = "https://x.com/artist/status/18900002"
        )
        assertEquals(SanitizedExtractorErrorKind.SENSITIVE_CONTENT, xNsfw.kind)
        assertEquals(SocialPlatformUrlHelper.PLATFORM_X, xNsfw.platform)
        assertTrue(en.getString(YtDlpErrorSanitizer.titleResFor(xNsfw.kind, xNsfw.platform)).contains("Sensitive"))
        assertTrue(id.getString(YtDlpErrorSanitizer.titleResFor(xNsfw.kind, xNsfw.platform)).contains("sensitif"))

        // 6. X rate limit / guest token
        val xRateLimit = YtDlpErrorSanitizer.sanitizeRawMessage(
            raw = "ERROR: [twitter] 18900003: Unable to get guest token; HTTP Error 429: Too Many Requests",
            sourceUrl = "https://twitter.com/news/status/18900003"
        )
        assertEquals(SanitizedExtractorErrorKind.RATE_LIMITED, xRateLimit.kind)
        assertEquals(SocialPlatformUrlHelper.PLATFORM_X, xRateLimit.platform)
        assertTrue(xRateLimit.showRetry)
        assertTrue(en.getString(YtDlpErrorSanitizer.titleResFor(xRateLimit.kind, xRateLimit.platform)).contains("X"))
        assertTrue(id.getString(YtDlpErrorSanitizer.titleResFor(xRateLimit.kind, xRateLimit.platform)).contains("X"))

        // 7. X tweet without media
        val xNoMedia = YtDlpErrorSanitizer.sanitizeRawMessage(
            raw = "ERROR: [twitter] 18900004: No video could be found in this tweet",
            sourceUrl = "https://x.com/writer/status/18900004"
        )
        assertEquals(SanitizedExtractorErrorKind.NO_MEDIA_FOUND, xNoMedia.kind)
        assertEquals(SocialPlatformUrlHelper.PLATFORM_X, xNoMedia.platform)
        assertTrue(en.getString(YtDlpErrorSanitizer.titleResFor(xNoMedia.kind, xNoMedia.platform)).contains("No media"))
        assertTrue(id.getString(YtDlpErrorSanitizer.titleResFor(xNoMedia.kind, xNoMedia.platform)).contains("Tidak ada media"))

        // 8. Pinterest private / secret board & deleted/no-media pin
        val pinPrivate = YtDlpErrorSanitizer.sanitizeRawMessage(
            raw = "ERROR: [Pinterest] 123: This Pin is on a secret board (private)",
            sourceUrl = "https://www.pinterest.com/pin/123/"
        )
        assertEquals(SanitizedExtractorErrorKind.PRIVATE_POST, pinPrivate.kind)
        assertEquals(SocialPlatformUrlHelper.PLATFORM_PINTEREST, pinPrivate.platform)
        assertTrue(en.getString(YtDlpErrorSanitizer.titleResFor(pinPrivate.kind, pinPrivate.platform)).contains("Pin"))
        assertTrue(id.getString(YtDlpErrorSanitizer.titleResFor(pinPrivate.kind, pinPrivate.platform)).contains("Pin"))

        val pinMissing = YtDlpErrorSanitizer.sanitizeRawMessage(
            raw = "ERROR: [Pinterest] 404: Pin not found; please report this issue on https://github.com/yt-dlp/yt-dlp",
            sourceUrl = "https://pin.it/missing99"
        )
        assertEquals(SanitizedExtractorErrorKind.NO_MEDIA_FOUND, pinMissing.kind)
        assertEquals(SocialPlatformUrlHelper.PLATFORM_PINTEREST, pinMissing.platform)
        assertFalse(pinMissing.message.contains("github.com/yt-dlp", ignoreCase = true))
        assertTrue(en.getString(YtDlpErrorSanitizer.descriptionResFor(pinMissing.kind, pinMissing.platform)).contains("Pin"))
        assertTrue(id.getString(YtDlpErrorSanitizer.descriptionResFor(pinMissing.kind, pinMissing.platform)).contains("Pin"))
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun dummyProcessRunner(): YtDlpProcessRunner {
        val app = ApplicationProvider.getApplicationContext<Application>()
        return YtDlpProcessRunner(
            runtimeManager = PythonRuntimeManager(app),
            installer = YtDlpInstaller(app, clientProvider = { okhttp3.OkHttpClient() })
        )
    }

    private fun successVideoWorkerResult(
        url: String,
        videoId: String,
        title: String
    ): Result<YtDlpWorkerExtractResult> {
        val json = JSONObject(
            """
            {
              "id": "$videoId",
              "title": "$title",
              "webpage_url": "$url",
              "formats": [
                {
                  "format_id": "mp4-720",
                  "ext": "mp4",
                  "height": 720,
                  "vcodec": "avc1",
                  "acodec": "mp4a",
                  "url": "https://video.example.com/$videoId.mp4"
                }
              ]
            }
            """.trimIndent()
        )
        return Result.success(
            YtDlpWorkerExtractResult(
                infoJson = json,
                pid = 1,
                timing = YtDlpWorkerTiming(
                    workerWarm = true,
                    pythonReadyMs = 0L,
                    extractMs = 1L,
                    totalMs = 1L
                )
            )
        )
    }
}
