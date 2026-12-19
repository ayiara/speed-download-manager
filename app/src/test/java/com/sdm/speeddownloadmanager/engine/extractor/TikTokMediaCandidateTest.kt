package com.sdm.speeddownloadmanager.engine.extractor

import org.junit.Assert.assertFalse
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
}
