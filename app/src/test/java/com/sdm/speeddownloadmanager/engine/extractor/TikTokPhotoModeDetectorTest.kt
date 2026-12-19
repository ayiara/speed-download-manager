package com.sdm.speeddownloadmanager.engine.extractor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TikTokPhotoModeDetectorTest {

    @Test
    fun tiktokPhotoAndSlideUrls_areDetected() {
        val photoUrls = listOf(
            "https://www.tiktok.com/@creator/photo/7345678901234567890",
            "https://www.tiktok.com/@creator/photo/7345678901234567890?is_from_webapp=1",
            "https://m.tiktok.com/@creator/photo/7345678901234567890",
            "https://www.tiktok.com/@creator/slide/7345678901234567890",
            "https://www.tiktok.com/@creator/slides/7345678901234567890",
            "https://tiktok.com/photo/7345678901234567890"
        )
        for (url in photoUrls) {
            assertTrue("Expected photo mode for $url", TikTokPhotoModeDetector.isTikTokPhotoModeUrl(url))
        }
    }

    @Test
    fun tiktokVideoUrls_areNotPhotoMode() {
        val videoUrls = listOf(
            "https://www.tiktok.com/@creator/video/7345678901234567890",
            "https://www.tiktok.com/@creator",
            "https://vt.tiktok.com/ZSGHNKEUk/",
            "https://vm.tiktok.com/ZM6abc123/",
            "https://www.tiktok.com/t/ZT9abc123/"
        )
        for (url in videoUrls) {
            assertFalse("Expected video (not photo) for $url", TikTokPhotoModeDetector.isTikTokPhotoModeUrl(url))
        }
    }

    @Test
    fun nonTiktokHosts_withPhotoSegments_areNotFlagged() {
        val otherHosts = listOf(
            "https://www.instagram.com/p/photo/abc123/",
            "https://example.com/photo/123",
            "https://youtube.com/photo/abc",
            "not a url",
            ""
        )
        for (url in otherHosts) {
            assertFalse("Expected no photo-mode match for $url", TikTokPhotoModeDetector.isTikTokPhotoModeUrl(url))
        }
    }

    @Test
    fun photoPostId_extractsTheTrailingIdentifier() {
        assertEquals(
            "7345678901234567890",
            TikTokPhotoModeDetector.photoPostId("https://www.tiktok.com/@creator/photo/7345678901234567890")
        )
        assertEquals(
            "7345678901234567890",
            TikTokPhotoModeDetector.photoPostId(
                "https://www.tiktok.com/@creator/slide/7345678901234567890?lang=en"
            )
        )
        assertNull(TikTokPhotoModeDetector.photoPostId("https://www.tiktok.com/@creator/video/123"))
        assertNull(TikTokPhotoModeDetector.photoPostId("https://www.tiktok.com/@creator/photo/"))
    }
}
