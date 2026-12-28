package com.sdm.speeddownloadmanager.engine.extractor

import com.sdm.speeddownloadmanager.browser.DetectedMediaItem
import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.browser.MediaCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the Smart Re-Auth candidate filter: only a real, playable stream may replace the
 * task's signed URL. Thumbnails, posters and manifests captured by the Media Grabber must be
 * rejected, otherwise the re-auth "succeeds" while saving a JPEG named `.mp4`.
 */
class TikTokMediaCandidateTest {

    @Test
    fun signedTikTokVideoUrl_isUsable() {
        val candidate = "https://v16-webapp-prime.tiktok.com/video/tos/useast2a/tos-useast2a-pve-0068/" +
            "oQEFgB8AkAA4mMhBBBBBBBBBBB.mp4?a=1988&expire=1799999999&sig=abc123"

        assertTrue(TikTokMediaCandidate.isUsableVideoStream(candidate))
    }

    @Test
    fun signedTikTokVideoUrl_withoutExtension_stillUsableViaTosRoute() {
        val candidate = "https://v19-webapp-prime.us.tiktok.com/video/tos/useast2a/oQEFgB8AkA?expire=1&sig=x"

        assertTrue(TikTokMediaCandidate.isUsableVideoStream(candidate))
    }

    @Test
    fun thumbnailAndPosterUrls_areRejected() {
        val rejected = listOf(
            "https://p16-sign-va.tiktokcdn.com/tos-maliva-p-0068/cover.jpg?x-expires=1",
            "https://p16-sign-va.tiktokcdn.com/obj/tos-maliva-p-0068/poster.webp",
            "https://v16-webapp-prime.tiktok.com/video/media/thumbnail/storyboard.jpg",
            "https://p16-common-sign.tiktokcdn.com/music/12345/origin.mp3"
        )

        for (url in rejected) {
            assertFalse("Must reject non-stream asset: $url", TikTokMediaCandidate.isUsableVideoStream(url))
        }
    }

    @Test
    fun hlsAndDashManifests_areRejected() {
        val rejected = listOf(
            "https://v16-webapp-prime.tiktok.com/video/tos/useast2a/index.m3u8?expire=1",
            "https://v16-webapp-prime.tiktok.com/video/tos/useast2a/manifest.mpd"
        )

        for (url in rejected) {
            assertFalse("Must reject manifest: $url", TikTokMediaCandidate.isUsableVideoStream(url))
        }
    }

    @Test
    fun nonHttpAndBlank_areRejected() {
        assertFalse(TikTokMediaCandidate.isUsableVideoStream(""))
        assertFalse(TikTokMediaCandidate.isUsableVideoStream("blob:https://www.tiktok.com/uuid"))
        assertFalse(TikTokMediaCandidate.isUsableVideoStream("preview:video.mp4"))
    }

    @Test
    fun thirdPartyHost_isAcceptedOnlyWithVideoExtension() {
        assertTrue(
            TikTokMediaCandidate.isUsableVideoStream("https://cdn.example.com/files/clip.mp4?sig=1")
        )
        assertFalse(
            TikTokMediaCandidate.isUsableVideoStream("https://cdn.example.com/files/logo.png")
        )
    }

    @Test
    fun tiktokHost_recognisesCdnFamily() {
        assertTrue(TikTokMediaCandidate.isTikTokHost("https://v16-webapp-prime.tiktok.com/video/tos/x.mp4"))
        assertTrue(TikTokMediaCandidate.isTikTokHost("https://v16m-default.tiktokcdn.com/x.mp4"))
        assertTrue(TikTokMediaCandidate.isTikTokHost("https://www.tiktok.com/@creator/video/1"))
        assertFalse(TikTokMediaCandidate.isTikTokHost("https://not-tiktok.example.com/x.mp4"))
    }

    @Test
    fun findAutoCaptureCandidate_selectsFreshTikTokMp4AndIgnoresStaleOrUnrelatedItems() {
        val startedAt = 10_000L
        val staleVideo = DetectedMediaItem(
            url = "https://v16-webapp-prime.tiktok.com/video/tos/stale.mp4",
            fileName = "stale.mp4",
            extension = "mp4",
            category = MediaCategory.VIDEO,
            domain = "v16-webapp-prime.tiktok.com",
            cookie = "ttwid=old",
            referer = "https://www.tiktok.com/",
            userAgent = "UA",
            detectedAt = startedAt - 500L,
            detectedType = DetectedMediaType.DIRECT_VIDEO
        )
        val unrelatedAdVideo = DetectedMediaItem(
            url = "https://ads.thirdparty.net/promo.mp4",
            fileName = "promo.mp4",
            extension = "mp4",
            category = MediaCategory.VIDEO,
            domain = "ads.thirdparty.net",
            cookie = null,
            referer = "https://www.tiktok.com/",
            userAgent = "UA",
            detectedAt = startedAt + 100L,
            detectedType = DetectedMediaType.DIRECT_VIDEO
        )
        val hlsManifest = DetectedMediaItem(
            url = "https://v16-webapp-prime.tiktok.com/video/tos/master.m3u8",
            fileName = "master.m3u8",
            extension = "m3u8",
            category = MediaCategory.HLS,
            domain = "v16-webapp-prime.tiktok.com",
            cookie = "ttwid=fresh",
            referer = "https://www.tiktok.com/",
            userAgent = "UA",
            detectedAt = startedAt + 150L,
            detectedType = DetectedMediaType.HLS
        )
        val freshTikTokVideo = DetectedMediaItem(
            url = "https://v16m-default.tiktokcdn-us.com/video/tos/fresh_clip.mp4?expire=999",
            fileName = "fresh_clip.mp4",
            extension = "mp4",
            category = MediaCategory.VIDEO,
            domain = "v16m-default.tiktokcdn-us.com",
            cookie = "tt_chain_token=fresh; ttwid=fresh",
            referer = "https://www.tiktok.com/",
            userAgent = "UA",
            detectedAt = startedAt + 200L,
            fileSizeBytes = 2_500_000L,
            detectedType = DetectedMediaType.DIRECT_VIDEO
        )

        val picked = TikTokMediaCandidate.findAutoCaptureCandidate(
            sourcePageUrl = "https://vt.tiktok.com/ZSGHNKEUk/",
            startedAtMs = startedAt,
            detectedLinks = listOf(staleVideo, unrelatedAdVideo, hlsManifest, freshTikTokVideo)
        )
        assertEquals(freshTikTokVideo.url, picked?.url)

        val noneWhenOnlyStaleOrUnrelated = TikTokMediaCandidate.findAutoCaptureCandidate(
            sourcePageUrl = "https://vt.tiktok.com/ZSGHNKEUk/",
            startedAtMs = startedAt,
            detectedLinks = listOf(staleVideo, unrelatedAdVideo, hlsManifest)
        )
        assertNull(noneWhenOnlyStaleOrUnrelated)
    }
}
