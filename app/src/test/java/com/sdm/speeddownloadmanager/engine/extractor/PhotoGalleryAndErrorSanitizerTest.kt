package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.ui.extractor.ExtractorPhase
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorEvent
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorViewModel
import com.sdm.speeddownloadmanager.util.FileCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhotoGalleryAndErrorSanitizerTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // -------------------------------------------------------------------------
    // 1. TikTok Photo Mode HTML/JSON parsing & worker subprocess redirect flow
    // -------------------------------------------------------------------------

    @Test
    fun parseTikTokPhotoGalleryFromHtml_extractsMultiSlideImagesAndBackgroundAudio() {
        val html = """
            <!doctype html><html><head></head><body>
            <script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">
            {
              "__DEFAULT_SCOPE__": {
                "webapp.video-detail": {
                  "itemInfo": {
                    "itemStruct": {
                      "id": "7412345678901234567",
                      "desc": "Tokyo Night Walk",
                      "author": {"uniqueId": "tokyo_vibes", "nickname": "Tokyo Vibes"},
                      "imagePost": {
                        "title": "Tokyo Night Walk",
                        "images": [
                          {
                            "imageWidth": 1080,
                            "imageHeight": 1440,
                            "imageURL": {
                              "urlList": [
                                "https://p16-sign-sg.tiktokcdn.com/tos-alisg/img1.heic?x=1",
                                "https://p16-sign-sg.tiktokcdn.com/tos-alisg/img1.jpeg?x=1"
                              ]
                            }
                          },
                          {
                            "imageWidth": 1080,
                            "imageHeight": 1440,
                            "imageURL": {
                              "urlList": [
                                "https://p16-sign-sg.tiktokcdn.com/tos-alisg/img2.webp?x=2"
                              ]
                            }
                          }
                        ]
                      },
                      "music": {
                        "title": "Lo-Fi Rain",
                        "playUrl": "https://sf16-ies-music-sg.tiktokcdn.com/obj/music/lofi_rain.mp3"
                      }
                    }
                  }
                }
              }
            }
            </script>
            </body></html>
        """.trimIndent()

        val gallery = PhotoGalleryHtmlParser.parseTikTokPhotoGalleryFromHtml(
            html = html,
            pageUrl = "https://www.tiktok.com/@tokyo_vibes/photo/7412345678901234567",
            headers = mapOf("Cookie" to "ttwid=abc", "User-Agent" to "TestUA/1.0")
        )

        assertNotNull("Expected TikTok photo gallery to be parsed", gallery)
        gallery!!
        assertEquals(PhotoGalleryHtmlParser.PLATFORM_TIKTOK, gallery.platform)
        assertEquals("7412345678901234567", gallery.id)
        assertEquals("tokyo_vibes", gallery.author)
        assertEquals("Tokyo Night Walk", gallery.title)
        assertEquals(2, gallery.items.size)
        assertEquals("https://p16-sign-sg.tiktokcdn.com/tos-alisg/img1.jpeg?x=1", gallery.items[0].imageUrl)
        assertEquals("jpg", gallery.items[0].extension)
        assertEquals(1080, gallery.items[0].width)
        assertEquals("https://p16-sign-sg.tiktokcdn.com/tos-alisg/img2.webp?x=2", gallery.items[1].imageUrl)
        assertEquals("webp", gallery.items[1].extension)
        assertNotNull("Expected optional background audio", gallery.backgroundAudio)
        assertEquals("Lo-Fi Rain", gallery.backgroundAudio!!.title)
        assertEquals("mp3", gallery.backgroundAudio!!.extension)
        assertEquals("https://www.tiktok.com/", gallery.httpHeaders["Referer"])
        assertEquals("webapp.video-detail", gallery.parsedScopeKey)
    }

    @Test
    fun parseTikTokPhotoGalleryFromHtml_supportsReflowVideoDetailAndSigiStateItemModule() {
        // 1. webapp.reflow.video.detail -> itemInfo.itemStruct
        val reflowHtml = """
            <html><body>
            <script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">
            {
              "__DEFAULT_SCOPE__": {
                "webapp.reflow.video.detail": {
                  "itemInfo": {
                    "itemStruct": {
                      "id": "7511223344556677889",
                      "desc": "Reflow Slideshow",
                      "author": {"uniqueId": "reflow_creator"},
                      "imagePost": {
                        "title": "Reflow Slideshow Title",
                        "images": [
                          {
                            "imageWidth": 1080,
                            "imageHeight": 1920,
                            "imageURL": {
                              "urlList": [
                                "https://p16-sign-sg.tiktokcdn.com/tos-alisg/reflow1.heic",
                                "https://p16-sign-sg.tiktokcdn.com/tos-alisg/reflow1.jpg"
                              ]
                            }
                          },
                          {
                            "imageWidth": 1080,
                            "imageHeight": 1920,
                            "imageURL": {
                              "urlList": [
                                "https://p16-sign-sg.tiktokcdn.com/tos-alisg/reflow2.jpeg"
                              ]
                            }
                          },
                          {
                            "imageWidth": 1080,
                            "imageHeight": 1920,
                            "imageURL": {
                              "urlList": [
                                "https://p16-sign-sg.tiktokcdn.com/tos-alisg/reflow3.jpg"
                              ]
                            }
                          }
                        ]
                      },
                      "music": {
                        "title": "Reflow Beat",
                        "playUrl": "https://sf16-ies-music-sg.tiktokcdn.com/obj/music/reflow_beat.mp3"
                      }
                    }
                  }
                }
              }
            }
            </script>
            </body></html>
        """.trimIndent()

        val reflowGallery = PhotoGalleryHtmlParser.parseTikTokPhotoGalleryFromHtml(
            html = reflowHtml,
            pageUrl = "https://www.tiktok.com/@reflow_creator/photo/7511223344556677889"
        )
        assertNotNull("Expected webapp.reflow.video.detail to parse", reflowGallery)
        reflowGallery!!
        assertEquals("webapp.reflow.video.detail", reflowGallery.parsedScopeKey)
        assertEquals("reflow_creator", reflowGallery.author)
        assertEquals("Reflow Slideshow Title", reflowGallery.title)
        assertEquals(3, reflowGallery.items.size)
        assertEquals("https://p16-sign-sg.tiktokcdn.com/tos-alisg/reflow1.jpg", reflowGallery.items[0].imageUrl)
        assertEquals("https://p16-sign-sg.tiktokcdn.com/tos-alisg/reflow2.jpeg", reflowGallery.items[1].imageUrl)
        assertEquals("https://p16-sign-sg.tiktokcdn.com/tos-alisg/reflow3.jpg", reflowGallery.items[2].imageUrl)
        assertNotNull(reflowGallery.backgroundAudio)
        assertEquals("Reflow Beat", reflowGallery.backgroundAudio!!.title)
        assertEquals("https://sf16-ies-music-sg.tiktokcdn.com/obj/music/reflow_beat.mp3", reflowGallery.backgroundAudio!!.url)

        // 2. SIGI_STATE -> ItemModule
        val sigiHtml = """
            <html><body>
            <script id="SIGI_STATE" type="application/json">
            {
              "ItemModule": {
                "7522334455667788990": {
                  "id": "7522334455667788990",
                  "desc": "SIGI Slide",
                  "author": "sigi_user_key",
                  "imagePost": {
                    "images": [
                      {"imageWidth": 1080, "imageHeight": 1440, "imageURL": {"urlList": ["https://p16-sign-va.tiktokcdn.com/s1.jpg"]}},
                      {"imageWidth": 1080, "imageHeight": 1440, "imageURL": {"urlList": ["https://p16-sign-va.tiktokcdn.com/s2.jpg"]}}
                    ]
                  },
                  "music": {
                    "title": "SIGI Sound",
                    "playUrl": "https://sf16-music.tiktokcdn.com/sigi_sound.m4a"
                  }
                }
              },
              "UserModule": {
                "users": {
                  "sigi_user_key": {"uniqueId": "sigi_creator"}
                }
              }
            }
            </script>
            </body></html>
        """.trimIndent()

        val sigiGallery = PhotoGalleryHtmlParser.parseTikTokPhotoGalleryFromHtml(
            html = sigiHtml,
            pageUrl = "https://www.tiktok.com/@sigi_creator/photo/7522334455667788990"
        )
        assertNotNull("Expected SIGI_STATE ItemModule to parse", sigiGallery)
        sigiGallery!!
        assertEquals("SIGI_STATE.ItemModule", sigiGallery.parsedScopeKey)
        assertEquals("sigi_creator", sigiGallery.author)
        assertEquals(2, sigiGallery.items.size)
        assertEquals("m4a", sigiGallery.backgroundAudio?.extension)
    }

    @Test
    fun shortLinkTikTok_resolvingToPhoto_bypassesYtDlpCompletelyAndExtractsGallery() = runBlocking {
        // 1. Verify defaultTikTokRedirectResolver handles HEAD 405 -> GET Range: bytes=0-0 -> 302 Location
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(405))
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", "https://www.tiktok.com/@photo_creator/photo/7599887766554433221")
        )
        server.start()
        try {
            val resolved = YtDlpExtractor.defaultTikTokRedirectResolver().resolveRedirect(
                url = server.url("/ZStFWnc7a/").toString(),
                timeoutMs = 3_000L
            )
            assertEquals("https://www.tiktok.com/@photo_creator/photo/7599887766554433221", resolved)
            val req1 = server.takeRequest(2, TimeUnit.SECONDS)
            val req2 = server.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("HEAD", req1?.method)
            assertEquals("GET", req2?.method)
            assertEquals("bytes=0-0", req2?.getHeader("Range"))
        } finally {
            server.shutdown()
        }

        // 2. Verify YtDlpExtractor bypasses yt-dlp (uninstalled runner would throw if called!)
        val uninstalledRunner = YtDlpProcessRunner(
            runtimeManager = PythonRuntimeManager(app),
            installer = YtDlpInstaller(app, clientProvider = { okhttp3.OkHttpClient() })
        )
        val capturedHeaders = AtomicReference<Map<String, String>>(emptyMap())
        val fetchedUrlRef = AtomicReference<String?>(null)
        val photoHtml = """
            <html><body>
            <script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">
            {
              "__DEFAULT_SCOPE__": {
                "webapp.reflow.video.detail": {
                  "itemInfo": {
                    "itemStruct": {
                      "id": "7599887766554433221",
                      "desc": "Shortlink Fast Path",
                      "author": {"uniqueId": "photo_creator"},
                      "imagePost": {
                        "images": [
                          {"imageWidth": 1080, "imageHeight": 1440, "imageURL": {"urlList": ["https://p16-sign-sg.tiktokcdn.com/fast_1.jpg"]}},
                          {"imageWidth": 1080, "imageHeight": 1440, "imageURL": {"urlList": ["https://p16-sign-sg.tiktokcdn.com/fast_2.jpg"]}}
                        ]
                      },
                      "music": {"title": "Fast Audio", "playUrl": "https://sf16-music.tiktokcdn.com/fast.mp3"}
                    }
                  }
                }
              }
            }
            </script>
            </body></html>
        """.trimIndent()

        val extractor = YtDlpExtractor(
            processRunner = uninstalledRunner,
            cookieReader = CookieReader { u ->
                if (u.contains("www.tiktok.com")) "ttwid=fast_session_token" else null
            },
            tikTokRedirectResolver = TikTokRedirectResolver { _, _ ->
                "https://www.tiktok.com/@photo_creator/photo/7599887766554433221"
            },
            tikTokPhotoHtmlFetcher = TikTokPhotoHtmlFetcher { targetUrl, hdrs, _ ->
                fetchedUrlRef.set(targetUrl)
                capturedHeaders.set(hdrs)
                targetUrl to photoHtml
            }
        )

        val result = extractor.extractSingleOrPlaylist("https://vt.tiktok.com/ZStFWnc7a/")
        assertTrue("Expected direct TikTok photo bypass to succeed: ${result.exceptionOrNull()}", result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page is ExtractedPage.PhotoGallery)
        val gallery = (page as ExtractedPage.PhotoGallery).gallery
        assertEquals("https://www.tiktok.com/@photo_creator/photo/7599887766554433221", fetchedUrlRef.get())
        assertEquals("photo_creator", gallery.author)
        assertEquals("webapp.reflow.video.detail", gallery.parsedScopeKey)
        assertEquals(2, gallery.items.size)
        assertEquals("Fast Audio", gallery.backgroundAudio?.title)

        // Verify Desktop Chrome UA, Accept-Language, and CookieManager cookies were sent
        val sentHeaders = capturedHeaders.get()
        assertTrue(
            "Expected Desktop Chrome UA, got: ${sentHeaders["User-Agent"]}",
            sentHeaders["User-Agent"].orEmpty().contains("Chrome/") &&
                !sentHeaders["User-Agent"].orEmpty().contains("Mobile")
        )
        assertTrue(sentHeaders["Accept-Language"].orEmpty().isNotBlank())
        assertEquals("ttwid=fast_session_token", sentHeaders["Cookie"])

        // 3. If direct HTTP returns gated HTML without JSON, immediately falls back to SilentWebViewPhotoGalleryResolver (still bypassing yt-dlp!)
        val wvCalledWithUrl = AtomicReference<String?>(null)
        val fallbackExtractor = YtDlpExtractor(
            processRunner = uninstalledRunner,
            cookieReader = CookieReader { null },
            silentPhotoGalleryResolverProvider = {
                SilentWebViewPhotoGalleryResolver { url, platform, _ ->
                    wvCalledWithUrl.set(url)
                    assertEquals(PhotoGalleryHtmlParser.PLATFORM_TIKTOK, platform)
                    Result.success(
                        PhotoGalleryResult(
                            id = "7599887766554433221",
                            platform = PhotoGalleryHtmlParser.PLATFORM_TIKTOK,
                            title = "WV Fallback",
                            author = "photo_creator",
                            webpageUrl = url,
                            items = listOf(
                                ExtractedPhotoItem(id = "s1", imageUrl = "https://p16-sign-sg.tiktokcdn.com/wv_1.jpg")
                            ),
                            extractionSource = PhotoGalleryHtmlParser.SOURCE_WEBVIEW_JSON,
                            parsedScopeKey = "webapp.video-detail"
                        )
                    )
                }
            },
            tikTokRedirectResolver = TikTokRedirectResolver { _, _ ->
                "https://www.tiktok.com/@photo_creator/photo/7599887766554433221"
            },
            tikTokPhotoHtmlFetcher = TikTokPhotoHtmlFetcher { targetUrl, _, _ ->
                targetUrl to "<html><body>JS challenge</body></html>"
            }
        )
        val wvRes = fallbackExtractor.extractSingleOrPlaylist("https://vt.tiktok.com/ZStFWnc7a/")
        assertTrue("Expected WebView fallback to succeed without touching yt-dlp", wvRes.isSuccess)
        assertEquals("https://www.tiktok.com/@photo_creator/photo/7599887766554433221", wvCalledWithUrl.get())
    }

    @Test
    fun silentPhotoWebViewResolver_blocksNonHttpSchemesAndHeavySubresourcesForTikTok() {
        // Non-HTTP app-launch schemes MUST be blocked
        assertTrue(
            AndroidSilentWebViewPhotoGalleryResolver.shouldBlockNavigationUrl(
                "intent://www.tiktok.com/@u/photo/123#Intent;scheme=https;package=com.zhiliaoapp.musically;end"
            )
        )
        assertTrue(AndroidSilentWebViewPhotoGalleryResolver.shouldBlockNavigationUrl("snssdk1233://aweme/detail/123"))
        assertTrue(AndroidSilentWebViewPhotoGalleryResolver.shouldBlockNavigationUrl("snssdk1180://detail/123"))
        assertTrue(AndroidSilentWebViewPhotoGalleryResolver.shouldBlockNavigationUrl("tiktok://photo/123"))
        assertTrue(AndroidSilentWebViewPhotoGalleryResolver.shouldBlockNavigationUrl("market://details?id=com.zhiliaoapp.musically"))

        // Standard HTTP(S) and teardown about:blank MUST remain allowed
        assertFalse(AndroidSilentWebViewPhotoGalleryResolver.shouldBlockNavigationUrl("https://www.tiktok.com/@u/photo/123"))
        assertFalse(AndroidSilentWebViewPhotoGalleryResolver.shouldBlockNavigationUrl("http://www.tiktok.com/@u/photo/123"))
        assertFalse(AndroidSilentWebViewPhotoGalleryResolver.shouldBlockNavigationUrl("about:blank"))

        // Heavy trackers, fonts, and video segments blocked on TikTok; slide images & JS bundles allowed
        assertTrue(
            AndroidSilentWebViewPhotoGalleryResolver.shouldBlockSubresource(
                "https://mon.tiktokv.com/monitor_browser/collect/batch/",
                PhotoGalleryHtmlParser.PLATFORM_TIKTOK
            )
        )
        assertTrue(
            AndroidSilentWebViewPhotoGalleryResolver.shouldBlockSubresource(
                "https://sf16-website-login.neutral.ttwstatic.com/obj/tiktok_web/font.woff2",
                PhotoGalleryHtmlParser.PLATFORM_TIKTOK
            )
        )
        assertTrue(
            AndroidSilentWebViewPhotoGalleryResolver.shouldBlockSubresource(
                "https://v16-webapp-prime.tiktok.com/video/tos/chunk.mp4",
                PhotoGalleryHtmlParser.PLATFORM_TIKTOK
            )
        )
        assertFalse(
            AndroidSilentWebViewPhotoGalleryResolver.shouldBlockSubresource(
                "https://p16-sign-sg.tiktokcdn.com/tos-alisg/photomode_slide1.jpeg",
                PhotoGalleryHtmlParser.PLATFORM_TIKTOK
            )
        )
        assertFalse(
            AndroidSilentWebViewPhotoGalleryResolver.shouldBlockSubresource(
                "https://lf16-tiktok-web.tiktokcdn-us.com/obj/tiktok-web-tx/app.js",
                PhotoGalleryHtmlParser.PLATFORM_TIKTOK
            )
        )

        // TikTok silent WebView MUST use Desktop Chrome UA (no Mobile/; wv token)
        val tikTokUa = AndroidSilentWebViewPhotoGalleryResolver.resolveWebViewUserAgent(
            appContext = app,
            platform = PhotoGalleryHtmlParser.PLATFORM_TIKTOK
        )
        assertTrue("Expected Chrome desktop UA for TikTok, got: $tikTokUa", tikTokUa.contains("Chrome/"))
        assertFalse("TikTok photo WebView UA must not be mobile: $tikTokUa", tikTokUa.contains("Mobile"))
    }

    // -------------------------------------------------------------------------
    // 2. Instagram Photo & Carousel parsing + Private/Login-Wall detection
    // -------------------------------------------------------------------------

    @Test
    fun parseInstagramPhotoGalleryFromHtml_extractsSinglePhotoAndMultiSlideCarousel() {
        val embedHtml = """
            <html><head>
              <meta property="og:title" content="Coffee Morning on Instagram" />
            </head><body>
              <span class="UsernameText">barista_daily</span>
              <img class="EmbeddedMediaImage" src="https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/single_full.jpg?stp=dst-jpg&amp;oh=123" />
            </body></html>
        """.trimIndent()

        val single = PhotoGalleryHtmlParser.parseInstagramPhotoGalleryFromHtml(
            html = embedHtml,
            pageUrl = "https://www.instagram.com/p/CxSingle123/"
        )
        assertNotNull(single)
        single!!
        assertEquals(PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM, single.platform)
        assertEquals("CxSingle123", single.id)
        assertEquals("barista_daily", single.author)
        assertEquals(1, single.items.size)
        assertEquals(
            "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/single_full.jpg?stp=dst-jpg&oh=123",
            single.items[0].imageUrl
        )

        val carouselJson = """
            {
              "shortcode_media": {
                "shortcode": "CxCaro999",
                "owner": {"username": "travel_lens"},
                "edge_media_to_caption": {"edges": [{"node": {"text": "Bali sunset carousel"}}]},
                "edge_sidecar_to_children": {
                  "edges": [
                    {
                      "node": {
                        "is_video": false,
                        "display_url": "https://scontent.cdninstagram.com/v/slide1_low.jpg",
                        "display_resources": [
                          {"src": "https://scontent.cdninstagram.com/v/slide1_640.jpg", "config_width": 640, "config_height": 800},
                          {"src": "https://scontent.cdninstagram.com/v/slide1_1080.jpg", "config_width": 1080, "config_height": 1350}
                        ]
                      }
                    },
                    {
                      "node": {
                        "is_video": false,
                        "display_url": "https://scontent.cdninstagram.com/v/slide2_1080.jpg",
                        "dimensions": {"width": 1080, "height": 1350}
                      }
                    },
                    {
                      "node": {
                        "is_video": true,
                        "display_url": "https://scontent.cdninstagram.com/v/slide3_thumb.jpg",
                        "video_url": "https://scontent.cdninstagram.com/v/slide3_clip.mp4"
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val carousel = PhotoGalleryHtmlParser.parseInstagramPhotoGalleryFromJson(
            jsonText = carouselJson,
            pageUrl = "https://www.instagram.com/p/CxCaro999/"
        )
        assertNotNull(carousel)
        carousel!!
        assertEquals("CxCaro999", carousel.id)
        assertEquals("travel_lens", carousel.author)
        assertEquals(3, carousel.items.size)
        assertEquals("https://scontent.cdninstagram.com/v/slide1_1080.jpg", carousel.items[0].imageUrl)
        assertEquals(1080, carousel.items[0].width)
        assertFalse(carousel.items[0].isVideo)
        assertEquals("https://scontent.cdninstagram.com/v/slide2_1080.jpg", carousel.items[1].imageUrl)
        assertTrue(carousel.items[2].isVideo)
        assertEquals("mp4", carousel.items[2].extension)
        assertEquals("https://scontent.cdninstagram.com/v/slide3_clip.mp4", carousel.items[2].imageUrl)
    }

    @Test
    fun parseInstagramPhotoGalleryFromHtml_parsesEscapedContextJsonGraphSidecarAllSlidesInOrder() {
        val innerContextJson = """
            {
              "context": {
                "media_id": "35900112233",
                "shortcode": "Dhcrs6xO2X9"
              },
              "gql_data": {
                "shortcode_media": {
                  "__typename": "GraphSidecar",
                  "id": "35900112233",
                  "shortcode": "Dhcrs6xO2X9",
                  "display_url": "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/cover_only_slide1.jpg?oh=cov",
                  "owner": {"username": "indo_psikologi"},
                  "edge_media_to_caption": {
                    "edges": [{"node": {"text": "4 kebiasaan sehat untuk pikiran tenang"}}]
                  },
                  "edge_sidecar_to_children": {
                    "edges": [
                      {
                        "node": {
                          "__typename": "GraphImage",
                          "id": "359001_1",
                          "is_video": false,
                          "display_url": "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/slide_one_640px.jpg?oh=a",
                          "display_resources": [
                            {"src": "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/slide_one_640px.jpg?oh=a", "config_width": 640, "config_height": 800},
                            {"src": "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/slide_one_1080px.jpg?oh=b", "config_width": 1080, "config_height": 1350}
                          ]
                        }
                      },
                      {
                        "node": {
                          "__typename": "GraphImage",
                          "id": "359001_1_dup",
                          "is_video": false,
                          "display_url": "https://scontent-cgk1-2.cdninstagram.com/v/t51.2885-15/slide_one_1080px.jpg?oh=diff_shard"
                        }
                      },
                      {
                        "node": {
                          "__typename": "GraphImage",
                          "id": "359001_2",
                          "is_video": false,
                          "display_resources": [
                            {"src": "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/slide_two_1080px.jpg?oh=c", "config_width": 1080, "config_height": 1350}
                          ]
                        }
                      },
                      {
                        "node": {
                          "__typename": "GraphImage",
                          "id": "359001_3",
                          "is_video": false,
                          "display_url": "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/slide_three_1080px.jpg?oh=d",
                          "dimensions": {"width": 1080, "height": 1350}
                        }
                      },
                      {
                        "node": {
                          "__typename": "GraphVideo",
                          "id": "359001_4",
                          "is_video": true,
                          "display_url": "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/slide_four_poster.jpg?oh=e",
                          "video_url": "https://scontent-sin6-1.cdninstagram.com/v/t50.2886-16/slide_four_video.mp4?oh=f"
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val escapedContextJsonLiteral = JSONObject.quote(innerContextJson).replace("/", "\\\\/")

        val embedCaptionedHtml = """
            <!DOCTYPE html>
            <html>
            <head>
              <meta property="og:image" content="https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/og_cover_only.jpg?oh=og" />
            </head>
            <body>
              <span class="UsernameText">indo_psikologi</span>
              <img class="EmbeddedMediaImage" src="https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/embed_cover_only.jpg?oh=emb" />
              <a class="coreSpriteRightChevron" aria-label="Next"></a>
              <script>
                window.__igEmbed = true;
                s.handle({"require":[["PolarisEmbedSimple","init",[],[{"contextJSON":$escapedContextJsonLiteral,"embedType":"captioned"}]]]});
              </script>
            </body>
            </html>
        """.trimIndent()

        val gallery = PhotoGalleryHtmlParser.parseInstagramPhotoGalleryFromHtml(
            html = embedCaptionedHtml,
            pageUrl = "https://www.instagram.com/p/Dhcrs6xO2X9/?igsh=abc"
        )
        assertNotNull("Expected escaped contextJSON GraphSidecar to parse", gallery)
        gallery!!
        assertEquals("Dhcrs6xO2X9", gallery.id)
        assertEquals("indo_psikologi", gallery.author)
        assertEquals(PhotoGalleryHtmlParser.SOURCE_EMBED_GQL, gallery.extractionSource)
        assertTrue(gallery.hasCarouselHint)
        assertEquals("Expected 4 unique slides (duplicate shard deduped), not 1 cover", 4, gallery.items.size)
        assertEquals(
            "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/slide_one_1080px.jpg?oh=b",
            gallery.items[0].imageUrl
        )
        assertEquals(
            "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/slide_two_1080px.jpg?oh=c",
            gallery.items[1].imageUrl
        )
        assertEquals(
            "https://scontent-sin6-1.cdninstagram.com/v/t51.2885-15/slide_three_1080px.jpg?oh=d",
            gallery.items[2].imageUrl
        )
        assertTrue(gallery.items[3].isVideo)
        assertEquals("mp4", gallery.items[3].extension)
        assertEquals(
            "https://scontent-sin6-1.cdninstagram.com/v/t50.2886-16/slide_four_video.mp4?oh=f",
            gallery.items[3].imageUrl
        )
    }

    @Test
    fun parseInstagramPhotoGalleryFromHtml_parsesDeepWebJsonCarouselMediaInOrder() {
        // Deeply nested (>14 levels) Relay __bbox payload matching Instagram web page JSON
        val webHtml = """
            <html><head>
              <meta property="og:image" content="https://scontent.cdninstagram.com/v/t51.2885-15/og_single_only.jpg" />
            </head><body>
              <script type="application/json">
                {"unrelated":{"shortcode":"OTHER111","display_url":"https://scontent.cdninstagram.com/v/t51.2885-15/other_single_pic.jpg"}}
              </script>
              <script type="application/json">
                {
                  "require": [[
                    "ScheduledServerJS", "handle", null, [{
                      "__bbox": {
                        "require": [[
                          "RelayPrefetchedStreamCache", "next", [], [
                            "adp_PolarisPostActionLoadPostQuery",
                            {
                              "__bbox": {
                                "result": {
                                  "data": {
                                    "xdt_api__v1__media__shortcode__web_info": {
                                      "items": [{
                                        "pk": "99887766",
                                        "code": "Dhcrs6xO2X9",
                                        "media_type": 8,
                                        "carousel_media_count": 3,
                                        "user": {"username": "indo_psikologi"},
                                        "caption": {"text": "Deep Relay Carousel"},
                                        "carousel_media": [
                                          {
                                            "pk": "slide_pk_1",
                                            "media_type": 1,
                                            "image_versions2": {
                                              "candidates": [
                                                {"url": "https://scontent.cdninstagram.com/v/t51.2885-15/relay_s1_480.jpg", "width": 480, "height": 600},
                                                {"url": "https://scontent.cdninstagram.com/v/t51.2885-15/relay_s1_1440.jpg", "width": 1440, "height": 1800}
                                              ]
                                            }
                                          },
                                          {
                                            "pk": "slide_pk_2",
                                            "media_type": 1,
                                            "image_versions2": {
                                              "candidates": [
                                                {"url": "https://scontent.cdninstagram.com/v/t51.2885-15/relay_s2_1440.jpg", "width": 1440, "height": 1800},
                                                {"url": "https://scontent.cdninstagram.com/v/t51.2885-15/relay_s2_320.jpg", "width": 320, "height": 400}
                                              ]
                                            }
                                          },
                                          {
                                            "pk": "slide_pk_3",
                                            "media_type": 1,
                                            "image_versions2": {
                                              "candidates": [
                                                {"url": "https://scontent.cdninstagram.com/v/t51.2885-15/relay_s3_1440.jpg", "width": 1440, "height": 1800}
                                              ]
                                            }
                                          }
                                        ]
                                      }]
                                    }
                                  }
                                }
                              }
                            }
                          ]
                        ]]
                      }
                    }]
                  ]]
                }
              </script>
            </body></html>
        """.trimIndent()

        val gallery = PhotoGalleryHtmlParser.parseInstagramPhotoGalleryFromHtml(
            html = webHtml,
            pageUrl = "https://www.instagram.com/p/Dhcrs6xO2X9/"
        )
        assertNotNull("Expected deeply nested Relay carousel_media JSON to parse", gallery)
        gallery!!
        assertEquals("Dhcrs6xO2X9", gallery.id)
        assertEquals("indo_psikologi", gallery.author)
        assertEquals(PhotoGalleryHtmlParser.SOURCE_WEB_JSON, gallery.extractionSource)
        assertTrue(gallery.hasCarouselHint)
        assertEquals(3, gallery.items.size)
        assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/relay_s1_1440.jpg", gallery.items[0].imageUrl)
        assertEquals(1440, gallery.items[0].width)
        assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/relay_s2_1440.jpg", gallery.items[1].imageUrl)
        assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/relay_s3_1440.jpg", gallery.items[2].imageUrl)
    }

    @Test
    fun parseDomSnapshot_detectsNextButtonForCarouselSteppingAndInterceptedGraphQlJson() {
        val cookieReader = CookieReader { null }

        // A. Single visible slide + Next button -> requests bounded carousel stepping
        val steppingSnapshot = JSONObject().apply {
            put("url", "https://www.instagram.com/p/Dhcrs6xO2X9/")
            put("title", "Instagram")
            put("author", "indo_psikologi")
            put("hasNextButton", true)
            put("images", org.json.JSONArray(listOf("https://scontent.cdninstagram.com/v/t51.2885-15/dom_slide_1.jpg")))
        }.toString()

        val steppingOutcome = SilentWebViewPhotoGalleryResolver.parseDomSnapshot(
            rawEvalResult = steppingSnapshot,
            platform = PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM,
            fallbackPageUrl = "https://www.instagram.com/p/Dhcrs6xO2X9/",
            userAgent = "Mozilla/5.0 Test",
            cookieReader = cookieReader
        )
        assertTrue(
            "Expected NeedsCarouselStepping when Next button is present, got $steppingOutcome",
            steppingOutcome is DomSnapshotOutcome.NeedsCarouselStepping
        )
        val stepState = steppingOutcome as DomSnapshotOutcome.NeedsCarouselStepping
        assertEquals(1, stepState.initialImages.size)
        assertEquals("indo_psikologi", stepState.author)

        // B. Intercepted GraphQL carousel JSON -> resolves immediately with webview_json source
        val graphqlBody = """
            {
              "data": {
                "xdt_api__v1__media__shortcode__web_info": {
                  "items": [{
                    "code": "Dhcrs6xO2X9",
                    "media_type": 8,
                    "user": {"username": "indo_psikologi"},
                    "carousel_media": [
                      {"pk": "1", "image_versions2": {"candidates": [{"url": "https://scontent.cdninstagram.com/v/t51.2885-15/gql_1.jpg", "width": 1080, "height": 1350}]}},
                      {"pk": "2", "image_versions2": {"candidates": [{"url": "https://scontent.cdninstagram.com/v/t51.2885-15/gql_2.jpg", "width": 1080, "height": 1350}]}},
                      {"pk": "3", "image_versions2": {"candidates": [{"url": "https://scontent.cdninstagram.com/v/t51.2885-15/gql_3.jpg", "width": 1080, "height": 1350}]}}
                    ]
                  }]
                }
              }
            }
        """.trimIndent()
        val interceptedSnapshot = JSONObject().apply {
            put("url", "https://www.instagram.com/p/Dhcrs6xO2X9/")
            put("hasNextButton", true)
            put("interceptedBlobs", org.json.JSONArray(listOf(graphqlBody)))
            put("images", org.json.JSONArray(listOf("https://scontent.cdninstagram.com/v/t51.2885-15/dom_slide_1.jpg")))
        }.toString()

        val resolvedOutcome = SilentWebViewPhotoGalleryResolver.parseDomSnapshot(
            rawEvalResult = interceptedSnapshot,
            platform = PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM,
            fallbackPageUrl = "https://www.instagram.com/p/Dhcrs6xO2X9/",
            userAgent = "Mozilla/5.0 Test",
            cookieReader = cookieReader
        )
        assertTrue(resolvedOutcome is DomSnapshotOutcome.Resolved)
        val wvGallery = (resolvedOutcome as DomSnapshotOutcome.Resolved).gallery
        assertEquals(PhotoGalleryHtmlParser.SOURCE_WEBVIEW_JSON, wvGallery.extractionSource)
        assertEquals(3, wvGallery.items.size)
        assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/gql_1.jpg", wvGallery.items[0].imageUrl)
        assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/gql_2.jpg", wvGallery.items[1].imageUrl)
        assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/gql_3.jpg", wvGallery.items[2].imageUrl)
    }

    @Test
    fun detectInstagramAccessWall_distinguishesPrivateAndLoginRequired() {
        assertEquals(
            ExtractorAccessErrorKind.PRIVATE_POST,
            PhotoGalleryHtmlParser.detectInstagramAccessWall(
                html = "<html><body><h2>This Account is Private</h2></body></html>",
                finalUrl = "https://www.instagram.com/p/CxPriv/"
            )
        )
        assertEquals(
            ExtractorAccessErrorKind.LOGIN_REQUIRED,
            PhotoGalleryHtmlParser.detectInstagramAccessWall(
                html = "<html><body><form><input name=\"username\"><input name=\"password\"></form></body></html>",
                finalUrl = "https://www.instagram.com/accounts/login/?next=/p/CxLogin/"
            )
        )
    }

    // -------------------------------------------------------------------------
    // 3. Real ytdlp_worker.py subprocess: TikTok short-link /photo/ + IG /p/ fallback
    // -------------------------------------------------------------------------

    @Test
    fun ytdlpWorkerScript_extractsTikTokShortLinkPhotoAndInstagramNoVideoFallback() {
        val workerScript = listOf(
            File("src/main/assets/python/ytdlp_worker.py"),
            File("app/src/main/assets/python/ytdlp_worker.py")
        ).firstOrNull { it.isFile }
        assertNotNull("Expected ytdlp_worker.py asset to exist", workerScript)

        val pythonCmd = listOf("python3", "python").firstOrNull { candidate ->
            runCatching {
                val p = ProcessBuilder(candidate, "--version").start()
                p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
        }
        assertNotNull("Expected python3 or python on PATH", pythonCmd)

        val tempPkgRoot = Files.createTempDirectory("fake_ytdlp_photo_pkg").toFile()
        try {
            val ytDlpPkg = File(tempPkgRoot, "yt_dlp").apply { mkdirs() }
            File(ytDlpPkg, "__init__.py").writeText(
                """
                import http.cookiejar
                import io
                import json

                class version:
                    __version__ = "2026.03.17-photo-test"

                class utils:
                    std_headers = {"User-Agent": "Mozilla/5.0 PhotoWorkerTest/1.0"}

                class _FakeResp:
                    def __init__(self, body_bytes, final_url):
                        self._buf = io.BytesIO(body_bytes)
                        self.url = final_url
                        self.headers = {"Content-Type": "text/html; charset=utf-8"}

                    def read(self, n=-1):
                        return self._buf.read(n)

                    def close(self):
                        self._buf.close()

                class YoutubeDL:
                    def __init__(self, opts):
                        self.opts = opts
                        self.params = dict(opts)
                        self.cookiejar = http.cookiejar.CookieJar()

                    def __enter__(self):
                        return self

                    def __exit__(self, exc_type, exc, tb):
                        return False

                    def extract_info(self, url, download=False):
                        if "vt.tiktok.com" in url:
                            raise RuntimeError("ERROR: Unsupported URL: https://www.tiktok.com/@slide_creator/photo/7499000111222333444")
                        if "instagram.com/p/CxCaro" in url:
                            raise RuntimeError(
                                "[Instagram] CxCaro: No video formats found!; please report this issue on "
                                "https://github.com/yt-dlp/yt-dlp/issues?q= , filling out the appropriate issue template. "
                                "Confirm you are on the latest version using yt-dlp -U"
                            )
                        raise RuntimeError("Unexpected URL: " + url)

                    def sanitize_info(self, info):
                        return info

                    def urlopen(self, req):
                        req_url = getattr(req, "full_url", None) or getattr(req, "url", "")
                        if "/photo/7499000111222333444" in req_url:
                            payload = {
                                "__DEFAULT_SCOPE__": {
                                    "webapp.video-detail": {
                                        "itemInfo": {
                                            "itemStruct": {
                                                "id": "7499000111222333444",
                                                "desc": "Slideshow Test",
                                                "author": {"uniqueId": "slide_creator"},
                                                "imagePost": {
                                                    "images": [
                                                        {"imageWidth": 1080, "imageHeight": 1920, "imageURL": {"urlList": ["https://p16-sign.tiktokcdn.com/s1.jpeg"]}},
                                                        {"imageWidth": 1080, "imageHeight": 1920, "imageURL": {"urlList": ["https://p16-sign.tiktokcdn.com/s2.jpeg"]}},
                                                    ]
                                                },
                                                "music": {"title": "Chill Beat", "playUrl": "https://sf16-music.tiktokcdn.com/beat.mp3"},
                                            }
                                        }
                                    }
                                }
                            }
                            html_body = '<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__">' + json.dumps(payload) + '</script>'
                            return _FakeResp(html_body.encode("utf-8"), req_url)

                        if "/p/CxCaro/embed/captioned/" in req_url:
                            ig_json = {
                                "shortcode_media": {
                                    "shortcode": "CxCaro",
                                    "owner": {"username": "ig_photographer"},
                                    "edge_sidecar_to_children": {
                                        "edges": [
                                            {"node": {"is_video": False, "display_url": "https://scontent.cdninstagram.com/v/ig_1.jpg"}},
                                            {"node": {"is_video": False, "display_url": "https://scontent.cdninstagram.com/v/ig_2.jpg"}},
                                        ]
                                    },
                                }
                            }
                            html_body = '<script type="application/json">' + json.dumps(ig_json) + '</script>'
                            return _FakeResp(html_body.encode("utf-8"), req_url)

                        raise RuntimeError("Unhandled urlopen: " + req_url)
                """.trimIndent()
            )

            val pb = ProcessBuilder(pythonCmd!!, workerScript!!.absolutePath)
            pb.environment()["PYTHONPATH"] = tempPkgRoot.absolutePath
            pb.redirectErrorStream(false)
            val proc = pb.start()
            try {
                val writer = proc.outputStream.bufferedWriter(StandardCharsets.UTF_8)
                val reader = proc.inputStream.bufferedReader(StandardCharsets.UTF_8)
                assertTrue(YtDlpWorkerProtocol.parseReadyLine(reader.readLine()!!).ytdlpLoaded)

                // A. TikTok short link -> /photo/ slideshow gallery
                val ttReq = JSONObject().apply {
                    put("id", "req-tt-photo")
                    put("action", "extract")
                    put("url", "https://vt.tiktok.com/ZSlPhoto1/")
                }.toString()
                writer.write(ttReq + "\n")
                writer.flush()
                val ttResp = YtDlpWorkerProtocol.parseResponseLine(reader.readLine()!!)
                assertTrue("TikTok photo extraction should succeed: ${ttResp.error}", ttResp.ok)
                val ttPage = YtDlpJsonParser.parsePage(ttResp.data!!)
                assertTrue(ttPage is ExtractedPage.PhotoGallery)
                val ttGallery = (ttPage as ExtractedPage.PhotoGallery).gallery
                assertEquals("tiktok", ttGallery.platform)
                assertEquals(2, ttGallery.items.size)
                assertNotNull(ttGallery.backgroundAudio)
                assertEquals("Chill Beat", ttGallery.backgroundAudio!!.title)

                // B. Instagram /p/ "No video formats found!" -> carousel gallery
                val igReq = JSONObject().apply {
                    put("id", "req-ig-photo")
                    put("action", "extract")
                    put("url", "https://www.instagram.com/p/CxCaro/")
                }.toString()
                writer.write(igReq + "\n")
                writer.flush()
                val igResp = YtDlpWorkerProtocol.parseResponseLine(reader.readLine()!!)
                assertTrue("Instagram photo extraction should succeed: ${igResp.error}", igResp.ok)
                val igPage = YtDlpJsonParser.parsePage(igResp.data!!)
                assertTrue(igPage is ExtractedPage.PhotoGallery)
                val igGallery = (igPage as ExtractedPage.PhotoGallery).gallery
                assertEquals("instagram", igGallery.platform)
                assertEquals("ig_photographer", igGallery.author)
                assertEquals(2, igGallery.items.size)

                writer.write(YtDlpWorkerProtocol.buildShutdownRequest("req-stop") + "\n")
                writer.flush()
                proc.waitFor(5, TimeUnit.SECONDS)
            } finally {
                proc.destroyForcibly()
            }
        } finally {
            tempPkgRoot.deleteRecursively()
        }
    }

    @Test
    fun ytdlpWorkerScript_extractsEscapedContextJsonAndWebCarouselMediaInOrder() {
        val workerScript = listOf(
            File("src/main/assets/python/ytdlp_worker.py"),
            File("app/src/main/assets/python/ytdlp_worker.py")
        ).firstOrNull { it.isFile }
        assertNotNull("Expected ytdlp_worker.py asset to exist", workerScript)

        val pythonCmd = listOf("python3", "python").firstOrNull { candidate ->
            runCatching {
                val p = ProcessBuilder(candidate, "--version").start()
                p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
        }
        assertNotNull("Expected python3 or python on PATH", pythonCmd)

        val tempPkgRoot = Files.createTempDirectory("fake_ytdlp_ig_carousel_pkg").toFile()
        try {
            val ytDlpPkg = File(tempPkgRoot, "yt_dlp").apply { mkdirs() }
            File(ytDlpPkg, "__init__.py").writeText(
                """
                import http.cookiejar
                import io
                import json

                class version:
                    __version__ = "2026.03.17-ig-carousel-test"

                class utils:
                    std_headers = {"User-Agent": "Mozilla/5.0 IgCarouselTest/1.0"}

                class _FakeResp:
                    def __init__(self, body_bytes, final_url):
                        self._buf = io.BytesIO(body_bytes)
                        self.url = final_url
                        self.headers = {"Content-Type": "text/html; charset=utf-8"}

                    def read(self, n=-1):
                        return self._buf.read(n)

                    def close(self):
                        self._buf.close()

                class YoutubeDL:
                    def __init__(self, opts):
                        self.opts = opts
                        self.params = dict(opts)
                        self.cookiejar = http.cookiejar.CookieJar()

                    def __enter__(self):
                        return self

                    def __exit__(self, exc_type, exc, tb):
                        return False

                    def extract_info(self, url, download=False):
                        raise RuntimeError("[Instagram] post: No video formats found!")

                    def sanitize_info(self, info):
                        return info

                    def urlopen(self, req):
                        req_url = getattr(req, "full_url", None) or getattr(req, "url", "")
                        if "/p/Dhcrs6xO2X9/embed/captioned/" in req_url:
                            inner = {
                                "context": {"shortcode": "Dhcrs6xO2X9"},
                                "gql_data": {
                                    "shortcode_media": {
                                        "__typename": "GraphSidecar",
                                        "id": "9001",
                                        "shortcode": "Dhcrs6xO2X9",
                                        "owner": {"username": "indo_psikologi"},
                                        "edge_sidecar_to_children": {
                                            "edges": [
                                                {"node": {"id": "c1", "is_video": False, "display_resources": [
                                                    {"src": "https://scontent.cdninstagram.com/v/t51.2885-15/ctx_s1_640.jpg", "config_width": 640, "config_height": 800},
                                                    {"src": "https://scontent.cdninstagram.com/v/t51.2885-15/ctx_s1_1080.jpg", "config_width": 1080, "config_height": 1350}
                                                ]}},
                                                {"node": {"id": "c2", "is_video": False, "display_url": "https://scontent.cdninstagram.com/v/t51.2885-15/ctx_s2_1080.jpg"}},
                                                {"node": {"id": "c3", "is_video": False, "display_url": "https://scontent.cdninstagram.com/v/t51.2885-15/ctx_s3_1080.jpg"}},
                                                {"node": {"id": "c4", "is_video": False, "display_url": "https://scontent.cdninstagram.com/v/t51.2885-15/ctx_s4_1080.jpg"}}
                                            ]
                                        }
                                    }
                                }
                            }
                            escaped_ctx = json.dumps(json.dumps(inner)).replace("/", "\\\\/")
                            html_body = (
                                '<html><body>'
                                '<span class="UsernameText">indo_psikologi</span>'
                                '<img class="EmbeddedMediaImage" src="https://scontent.cdninstagram.com/v/t51.2885-15/cover_only.jpg" />'
                                '<script>s.handle({"require":[["PolarisEmbedSimple","init",[],[{"contextJSON":' + escaped_ctx + '}]]]});</script>'
                                '</body></html>'
                            )
                            return _FakeResp(html_body.encode("utf-8"), req_url)

                        if "/p/CxWebCaro3/embed/captioned/" in req_url:
                            # Embed has only 1 cover image + carousel chevron -> worker must NOT stop here!
                            html_body = (
                                '<html><body>'
                                '<span class="UsernameText">indo_psikologi</span>'
                                '<img class="EmbeddedMediaImage" src="https://scontent.cdninstagram.com/v/t51.2885-15/cover_only.jpg" />'
                                '<a class="coreSpriteRightChevron" aria-label="Next"></a>'
                                '</body></html>'
                            )
                            return _FakeResp(html_body.encode("utf-8"), req_url)

                        if "/p/CxWebCaro3/" in req_url:
                            web_payload = {
                                "require": [[
                                    "ScheduledServerJS", "handle", None, [{
                                        "__bbox": {
                                            "require": [[
                                                "RelayPrefetchedStreamCache", "next", [], [
                                                    "adp",
                                                    {"__bbox": {"result": {"data": {
                                                        "xdt_api__v1__media__shortcode__web_info": {
                                                            "items": [{
                                                                "pk": "77001",
                                                                "code": "CxWebCaro3",
                                                                "media_type": 8,
                                                                "carousel_media_count": 3,
                                                                "user": {"username": "indo_psikologi"},
                                                                "carousel_media": [
                                                                    {"pk": "w1", "image_versions2": {"candidates": [
                                                                        {"url": "https://scontent.cdninstagram.com/v/t51.2885-15/web_s1_640.jpg", "width": 640, "height": 800},
                                                                        {"url": "https://scontent.cdninstagram.com/v/t51.2885-15/web_s1_1080.jpg", "width": 1080, "height": 1350}
                                                                    ]}},
                                                                    {"pk": "w2", "image_versions2": {"candidates": [
                                                                        {"url": "https://scontent.cdninstagram.com/v/t51.2885-15/web_s2_1080.jpg", "width": 1080, "height": 1350}
                                                                    ]}},
                                                                    {"pk": "w3", "image_versions2": {"candidates": [
                                                                        {"url": "https://scontent.cdninstagram.com/v/t51.2885-15/web_s3_1080.jpg", "width": 1080, "height": 1350}
                                                                    ]}}
                                                                ]
                                                            }]
                                                        }
                                                    }}}}
                                                ]
                                            ]]
                                        }
                                    }]
                                ]]
                            }
                            html_body = (
                                '<html><body>'
                                '<script type="application/json">' + json.dumps(web_payload) + '</script>'
                                '</body></html>'
                            )
                            return _FakeResp(html_body.encode("utf-8"), req_url)

                        raise RuntimeError("Unexpected urlopen: " + req_url)
                """.trimIndent()
            )

            val pb = ProcessBuilder(pythonCmd!!, workerScript!!.absolutePath)
            pb.environment()["PYTHONPATH"] = tempPkgRoot.absolutePath
            pb.redirectErrorStream(false)
            val proc = pb.start()
            try {
                val writer = proc.outputStream.bufferedWriter(StandardCharsets.UTF_8)
                val reader = proc.inputStream.bufferedReader(StandardCharsets.UTF_8)
                assertTrue(YtDlpWorkerProtocol.parseReadyLine(reader.readLine()!!).ytdlpLoaded)

                // A. Escaped contextJSON inside /embed/captioned/ -> 4 slides in order (not truncated to 1)
                writer.write(
                    JSONObject().apply {
                        put("id", "req-ctx-caro")
                        put("action", "extract")
                        put("url", "https://www.instagram.com/p/Dhcrs6xO2X9/")
                    }.toString() + "\n"
                )
                writer.flush()
                val ctxResp = YtDlpWorkerProtocol.parseResponseLine(reader.readLine()!!)
                assertTrue("Expected escaped contextJSON extraction to succeed: ${ctxResp.error}", ctxResp.ok)
                val ctxGallery = (YtDlpJsonParser.parsePage(ctxResp.data!!) as ExtractedPage.PhotoGallery).gallery
                assertEquals("Dhcrs6xO2X9", ctxGallery.id)
                assertEquals("indo_psikologi", ctxGallery.author)
                assertEquals(PhotoGalleryHtmlParser.SOURCE_EMBED_GQL, ctxGallery.extractionSource)
                assertTrue(ctxGallery.hasCarouselHint)
                assertEquals(4, ctxGallery.items.size)
                assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/ctx_s1_1080.jpg", ctxGallery.items[0].imageUrl)
                assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/ctx_s2_1080.jpg", ctxGallery.items[1].imageUrl)
                assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/ctx_s3_1080.jpg", ctxGallery.items[2].imageUrl)
                assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/ctx_s4_1080.jpg", ctxGallery.items[3].imageUrl)

                // B. Embed returns 1-photo og/embed fallback + chevron -> continues to web page JSON -> 3 slides in order
                writer.write(
                    JSONObject().apply {
                        put("id", "req-web-caro")
                        put("action", "extract")
                        put("url", "https://www.instagram.com/p/CxWebCaro3/")
                    }.toString() + "\n"
                )
                writer.flush()
                val webResp = YtDlpWorkerProtocol.parseResponseLine(reader.readLine()!!)
                assertTrue("Expected web JSON carousel extraction to succeed: ${webResp.error}", webResp.ok)
                val webGallery = (YtDlpJsonParser.parsePage(webResp.data!!) as ExtractedPage.PhotoGallery).gallery
                assertEquals("CxWebCaro3", webGallery.id)
                assertEquals(PhotoGalleryHtmlParser.SOURCE_WEB_JSON, webGallery.extractionSource)
                assertTrue(webGallery.hasCarouselHint)
                assertEquals(3, webGallery.items.size)
                assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/web_s1_1080.jpg", webGallery.items[0].imageUrl)
                assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/web_s2_1080.jpg", webGallery.items[1].imageUrl)
                assertEquals("https://scontent.cdninstagram.com/v/t51.2885-15/web_s3_1080.jpg", webGallery.items[2].imageUrl)

                writer.write(YtDlpWorkerProtocol.buildShutdownRequest("req-stop") + "\n")
                writer.flush()
                proc.waitFor(5, TimeUnit.SECONDS)
            } finally {
                proc.destroyForcibly()
            }
        } finally {
            tempPkgRoot.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Silent offscreen WebView Photo Gallery cleanup on timeout & cancellation
    // -------------------------------------------------------------------------

    @Test
    fun silentPhotoWebViewResolver_destroysWebViewOnTimeoutAndCancellation() = runBlocking {
        val timeoutDestroyCount = AtomicInteger(0)
        val timeoutResolver = AndroidSilentWebViewPhotoGalleryResolver(
            mainDispatcher = Dispatchers.Unconfined,
            sessionFactory = PhotoWebViewSessionFactory { _, _, callbacks ->
                object : PhotoWebViewSessionHandle {
                    override fun loadUrl(url: String) {
                        callbacks.onAccessWall(ExtractorAccessErrorKind.PRIVATE_POST)
                    }
                    override fun destroy() {
                        timeoutDestroyCount.incrementAndGet()
                    }
                }
            }
        )
        val timeoutRes = timeoutResolver.resolvePhotoGallery(
            url = "https://www.instagram.com/p/CxPriv/",
            platform = PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM,
            timeoutMs = 120L
        )
        assertTrue(timeoutRes.isFailure)
        val accessErr = timeoutRes.exceptionOrNull() as? ExtractorAccessException
        assertNotNull("Expected ExtractorAccessException on private wall", accessErr)
        assertEquals(ExtractorAccessErrorKind.PRIVATE_POST, accessErr!!.kind)
        assertEquals(1, timeoutDestroyCount.get())

        val cancelDestroyCount = AtomicInteger(0)
        val cancelResolver = AndroidSilentWebViewPhotoGalleryResolver(
            mainDispatcher = Dispatchers.Unconfined,
            sessionFactory = PhotoWebViewSessionFactory { _, _, _ ->
                object : PhotoWebViewSessionHandle {
                    override fun loadUrl(url: String) = Unit
                    override fun destroy() {
                        cancelDestroyCount.incrementAndGet()
                    }
                }
            }
        )
        var cancelled = false
        val job = launch(Dispatchers.Default) {
            try {
                cancelResolver.resolvePhotoGallery("https://vt.tiktok.com/ZSl1/", "tiktok", 15_000L)
            } catch (ce: CancellationException) {
                cancelled = true
                throw ce
            }
        }
        delay(50L)
        job.cancel()
        job.join()
        assertTrue(cancelled)
        assertEquals(1, cancelDestroyCount.get())
    }

    // -------------------------------------------------------------------------
    // 5. Global yt-dlp Error Sanitizer guarantees zero developer boilerplate in UI
    // -------------------------------------------------------------------------

    @Test
    fun errorSanitizer_stripsAllYtDlpBoilerplateAndClassifiesCorrectly() {
        val igBoilerplate =
            "[Instagram] CxYz123: No video formats found!; please report this issue on " +
                "https://github.com/yt-dlp/yt-dlp/issues?q= , filling out the appropriate issue template. " +
                "Confirm you are on the latest version using yt-dlp -U"

        val igSanitized = YtDlpErrorSanitizer.sanitizeRawMessage(igBoilerplate)
        assertEquals(SanitizedExtractorErrorKind.NO_MEDIA_FOUND, igSanitized.kind)
        assertFalse(igSanitized.showRetry)
        assertSanitizedCopyClean(igSanitized.message)

        val unsupportedRaw = "ERROR: Unsupported URL: https://www.tiktok.com/@user/photo/74123456"
        val unsupportedSanitized = YtDlpErrorSanitizer.sanitizeRawMessage(unsupportedRaw)
        assertEquals(SanitizedExtractorErrorKind.UNSUPPORTED_URL, unsupportedSanitized.kind)
        assertFalse(unsupportedSanitized.showRetry)
        assertSanitizedCopyClean(unsupportedSanitized.message)

        val privateSanitized = YtDlpErrorSanitizer.sanitize(
            ExtractorAccessException(
                kind = ExtractorAccessErrorKind.PRIVATE_POST,
                platform = "instagram",
                message = "Private post"
            )
        )
        assertEquals(SanitizedExtractorErrorKind.PRIVATE_POST, privateSanitized.kind)
        assertFalse(privateSanitized.showRetry)
        assertSanitizedCopyClean(privateSanitized.message)

        val loginSanitized = YtDlpErrorSanitizer.sanitizeRawMessage(
            "[Instagram] abc: Requested content is not available, rate-limit reached or login required. " +
                "Use --cookies-from-browser or --cookies for the authentication. See https://github.com/yt-dlp/yt-dlp/wiki/FAQ"
        )
        assertEquals(SanitizedExtractorErrorKind.LOGIN_REQUIRED, loginSanitized.kind)
        assertFalse(loginSanitized.showRetry)
        assertSanitizedCopyClean(loginSanitized.message)

        val genericBoilerplate = YtDlpErrorSanitizer.sanitizeRawMessage(
            "Process exited with code 1: ERROR: [SomeSite] xyz: unexpected parse error; " +
                "please report this issue on https://github.com/yt-dlp/yt-dlp/issues?q= using yt-dlp -U"
        )
        assertEquals(SanitizedExtractorErrorKind.GENERIC, genericBoilerplate.kind)
        assertTrue(genericBoilerplate.showRetry)
        assertSanitizedCopyClean(genericBoilerplate.message)
    }

    // -------------------------------------------------------------------------
    // 6. Batch enqueue of selected gallery items with numbered filenames + audio
    // -------------------------------------------------------------------------

    @Test
    fun gallerySelectionAndBatchEnqueue_persistsNumberedFilesHeadersAndOptionalAudio() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)

        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val settingsRepository = SettingsRepository(app)
            val fileExporter = FileExporter(settingsRepository)
            val repository = DownloadRepository(db.downloadDao(), app, fileExporter)
            val enqueuer = SdmExtractorDownloadEnqueuer(app, repository, settingsRepository)

            val gallery = PhotoGalleryResult(
                id = "741234567890",
                platform = PhotoGalleryHtmlParser.PLATFORM_TIKTOK,
                title = "Kyoto Autumn",
                author = "kyoto_snap",
                webpageUrl = "https://www.tiktok.com/@kyoto_snap/photo/741234567890",
                items = listOf(
                    ExtractedPhotoItem(id = "slide_1", imageUrl = "https://p16.tiktokcdn.com/1.jpg", extension = "jpg"),
                    ExtractedPhotoItem(id = "slide_2", imageUrl = "https://p16.tiktokcdn.com/2.webp", extension = "webp"),
                    ExtractedPhotoItem(id = "slide_3", imageUrl = "https://p16.tiktokcdn.com/3.jpg", extension = "jpg")
                ),
                backgroundAudio = ExtractedAudioItem(
                    url = "https://sf16.tiktokcdn.com/bgm.mp3",
                    title = "Autumn Breeze",
                    extension = "mp3"
                ),
                httpHeaders = mapOf(
                    "Referer" to "https://www.tiktok.com/",
                    "User-Agent" to "Mozilla/5.0 GalleryTest/1.0",
                    "Cookie" to "ttwid=gallery_cookie"
                )
            )

            val vm = VideoExtractorViewModel(
                installer = ReadyTestInstaller(),
                extractor = StaticGalleryExtractor(gallery),
                enqueuer = enqueuer,
                isAbiSupportedProvider = { true }
            )

            vm.openForUrl(gallery.webpageUrl)
            withTimeout(5_000L) {
                vm.uiState.first { it.phase is ExtractorPhase.PhotoGalleryReady }
            }

            // Deselect middle slide -> 2 selected
            vm.togglePhotoItem("slide_2")
            val afterToggle = vm.uiState.value.phase as ExtractorPhase.PhotoGalleryReady
            assertEquals(2, afterToggle.selectedCount)
            assertFalse(afterToggle.allSelected)

            // Download background audio first
            vm.downloadGalleryBackgroundAudio(startImmediately = false)
            withTimeout(5_000L) {
                vm.uiState.first { it.pendingEvent is VideoExtractorEvent.DownloadEnqueued }
            }
            vm.consumeEvent()

            // Download the 2 selected photos
            vm.downloadSelectedPhotos(startImmediately = false)
            val enqueuedEvent = withTimeout(5_000L) {
                vm.uiState.first { it.pendingEvent is VideoExtractorEvent.DownloadEnqueued }
                    .pendingEvent as VideoExtractorEvent.DownloadEnqueued
            }
            assertEquals(2, enqueuedEvent.count)
            assertTrue(enqueuedEvent.isPhotoGallery)

            val allTasks = db.downloadDao().observeAllTasks().first().sortedBy { it.id }
            assertEquals(3, allTasks.size)

            val imageTasks = allTasks.filter { it.category == FileCategory.IMAGES.folderName }
            assertEquals(2, imageTasks.size)
            assertEquals("kyoto_snap_741234567890_01.jpg", imageTasks[0].fileName)
            assertEquals("kyoto_snap_741234567890_02.jpg", imageTasks[1].fileName)
            assertEquals(DownloadType.DIRECT, imageTasks[0].downloadType)
            assertEquals("ttwid=gallery_cookie", imageTasks[0].cookie)
            assertEquals("https://www.tiktok.com/", imageTasks[0].referer)
            assertEquals("Mozilla/5.0 GalleryTest/1.0", imageTasks[0].userAgent)

            val audioTasks = allTasks.filter { it.category == FileCategory.AUDIO.folderName }
            assertEquals(1, audioTasks.size)
            assertTrue(audioTasks[0].fileName.endsWith(".mp3"))
            assertEquals("https://sf16.tiktokcdn.com/bgm.mp3", audioTasks[0].url)
        } finally {
            db.close()
        }
    }

    private fun assertSanitizedCopyClean(message: String) {
        assertTrue("Sanitized message must be non-blank", message.isNotBlank())
        assertFalse("Must never contain github.com/yt-dlp: $message", message.contains("github.com/yt-dlp", ignoreCase = true))
        assertFalse("Must never contain yt-dlp -U: $message", message.contains("yt-dlp -U", ignoreCase = true))
        assertFalse("Must never contain issue template boilerplate: $message", message.contains("issue template", ignoreCase = true))
        assertFalse("Must never contain raw Unsupported URL: $message", message.contains("Unsupported URL:", ignoreCase = true))
        assertFalse("Must never contain [Instagram] prefix: $message", message.contains("[Instagram]", ignoreCase = true))
    }

    private class ReadyTestInstaller : MediaExtractorInstaller {
        private val _state = MutableStateFlow<YtDlpInstallState>(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        override val state: StateFlow<YtDlpInstallState> = _state.asStateFlow()
        override fun getStatus(): YtDlpInstallState = _state.value
        override fun getInstalledVersion(): String = "2026.03.17"
        override suspend fun installOrUpdate(force: Boolean): Result<String> = Result.success("2026.03.17")
        override suspend fun uninstall() = Unit
    }

    private class StaticGalleryExtractor(
        private val gallery: PhotoGalleryResult
    ) : MediaPageExtractor {
        override suspend fun extractSingleOrPlaylist(
            url: String,
            playlistStart: Int,
            playlistEnd: Int,
            headers: Map<String, String>
        ): Result<ExtractedPage> = Result.success(ExtractedPage.PhotoGallery(gallery))

        override suspend fun extractVideoFormats(
            videoUrl: String,
            headers: Map<String, String>
        ): Result<ExtractedVideo> = Result.failure(UnsupportedOperationException("Gallery only"))
    }
}
