package com.sdm.speeddownloadmanager.engine.extractor

import org.junit.Assert.assertEquals
import org.junit.Test

class ExtractorUrlRouterTest {

    @Test
    fun supportedVideoAndSocialPlatforms_routeToExtractorPlatform() {
        val extractorUrls = listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://m.youtube.com/shorts/abc123XYZ",
            "https://youtu.be/dQw4w9WgXcQ?si=token",
            "https://music.youtube.com/watch?v=abc123",
            "https://www.tiktok.com/@creator/video/7345678901234567890",
            "https://vm.tiktok.com/ZM6abc123/",
            "https://vt.tiktok.com/ZSFxyz789/",
            "https://www.instagram.com/reel/C5AbCdEfGhI/",
            "https://x.com/androiddev/status/1800000000000000000",
            "https://twitter.com/androiddev/status/1800000000000000000",
            "https://www.facebook.com/watch/?v=123456789",
            "https://fb.watch/abcDEF123/",
            "https://vimeo.com/76979871",
            "https://www.dailymotion.com/video/x8abcde",
            "https://www.reddit.com/r/androiddev/comments/abc123/demo/",
            "https://v.redd.it/xyz987654",
            "https://www.bilibili.com/video/BV1xx411c7mD/",
            "https://www.twitch.tv/videos/2000000000",
            "https://soundcloud.com/artist/track-name"
        )

        for (url in extractorUrls) {
            assertEquals(
                "Expected EXTRACTOR_PLATFORM for $url",
                UrlRoute.EXTRACTOR_PLATFORM,
                ExtractorUrlRouter.classifyUrl(url)
            )
        }
    }

    @Test
    fun directDownloadableFilesAndStreamManifests_routeToDirectMediaOrFile() {
        val directUrls = listOf(
            "https://cdn.example.com/releases/archive.zip",
            "https://cdn.example.com/videos/trailer.mp4?token=abc&expires=999",
            "https://cdn.example.com/media/movie.mkv",
            "https://cdn.example.com/hls/master.m3u8?auth=1",
            "https://cdn.example.com/dash/manifest.mpd",
            "https://files.example.org/app-release.apk",
            "https://docs.example.org/manual.pdf",
            "https://audio.example.org/track.m4a"
        )

        for (url in directUrls) {
            assertEquals(
                "Expected DIRECT_MEDIA_OR_FILE for $url",
                UrlRoute.DIRECT_MEDIA_OR_FILE,
                ExtractorUrlRouter.classifyUrl(url)
            )
        }
    }

    @Test
    fun generalWebAndIframeStreamingPages_routeToBrowserGrabberPage() {
        val browserPages = listOf(
            "https://oppadrama.io/nonton-drama-episode-1/",
            "https://abyssplayer.example.com/embed/abcdef123",
            "https://anime-stream.example.net/watch/ep-12",
            "https://example.com/blog/how-to-download",
            "https://not-youtube.com/watch?v=123",
            "",
            "magnet:?xt=urn:btih:123456"
        )

        for (url in browserPages) {
            assertEquals(
                "Expected BROWSER_GRABBER_PAGE for $url",
                UrlRoute.BROWSER_GRABBER_PAGE,
                ExtractorUrlRouter.classifyUrl(url)
            )
        }
    }
}
