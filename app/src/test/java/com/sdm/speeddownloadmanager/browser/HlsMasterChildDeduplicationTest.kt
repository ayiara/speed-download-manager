package com.sdm.speeddownloadmanager.browser

import com.sdm.speeddownloadmanager.engine.hls.HlsAudioRendition
import com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult
import com.sdm.speeddownloadmanager.engine.hls.HlsSubtitleRendition
import com.sdm.speeddownloadmanager.engine.hls.HlsVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsMasterChildDeduplicationTest {

    private fun buildMasterPlaylist(
        masterUrl: String = "https://cdn.example.com/hls/movie/master.m3u8?token=abc&v=1",
        videoUrl: String = "https://cdn.example.com/hls/movie/video.m3u8?token=abc&v=1",
        video720Url: String = "https://cdn.example.com/hls/movie/video_720p.m3u8?token=abc&v=1",
        audioUrl: String = "https://cdn.example.com/hls/movie/audio.m3u8?token=abc&v=1",
        subtitleUrl: String = "https://cdn.example.com/hls/movie/sub_en.m3u8?token=abc&v=1"
    ): HlsInspectionResult.MasterPlaylist {
        return HlsInspectionResult.MasterPlaylist(
            playlistUrl = masterUrl,
            variants = listOf(
                HlsVariant(
                    url = videoUrl,
                    resolution = "1920x1080",
                    width = 1920,
                    height = 1080,
                    bandwidth = 4_500_000L,
                    label = "1080p",
                    audioGroupId = "aud",
                    audioPlaylistUrl = audioUrl
                ),
                HlsVariant(
                    url = video720Url,
                    resolution = "1280x720",
                    width = 1280,
                    height = 720,
                    bandwidth = 2_200_000L,
                    label = "720p",
                    audioGroupId = "aud",
                    audioPlaylistUrl = audioUrl
                )
            ),
            audioRenditions = listOf(
                HlsAudioRendition(
                    groupId = "aud",
                    name = "English",
                    language = "en",
                    isDefault = true,
                    autoSelect = true,
                    uri = audioUrl
                )
            ),
            subtitleRenditions = listOf(
                HlsSubtitleRendition(
                    groupId = "subs",
                    name = "English CC",
                    language = "en",
                    isDefault = false,
                    autoSelect = true,
                    uri = subtitleUrl
                )
            ),
            totalDurationSeconds = 3600.0,
            isLiveStream = false
        )
    }

    private fun detectedItem(
        url: String,
        category: MediaCategory = MediaCategory.HLS,
        detectedType: DetectedMediaType = DetectedMediaType.HLS,
        isMaster: Boolean = false
    ): DetectedMediaItem = DetectedMediaItem(
        url = url,
        fileName = url.substringAfterLast('/').substringBefore('?'),
        extension = if (detectedType == DetectedMediaType.SUBTITLE) "vtt" else "m3u8",
        category = category,
        domain = "cdn.example.com",
        cookie = null,
        referer = "https://example.com/watch",
        userAgent = "Mozilla/5.0",
        isMasterPlaylist = isMaster,
        detectedType = detectedType
    )

    @Test
    fun proactiveSuppression_masterCapturedFirst_hidesSubsequentVideoAndAudioChildren() {
        val tracker = HlsMasterChildTracker()
        val master = buildMasterPlaylist()

        tracker.registerMasterPlaylist("tab_1", master)

        // Exact child URLs and query-reordered / default-port / fragment equivalents are suppressed
        assertTrue(tracker.isSuppressedChild("tab_1", "https://cdn.example.com/hls/movie/video.m3u8?token=abc&v=1"))
        assertTrue(tracker.isSuppressedChild("tab_1", "https://cdn.example.com:443/hls/movie/video.m3u8?v=1&token=abc#frag"))
        assertTrue(tracker.isSuppressedChild("tab_1", "https://cdn.example.com/hls/movie/video_720p.m3u8?token=abc&v=1"))
        assertTrue(tracker.isSuppressedChild("tab_1", "https://cdn.example.com/hls/movie/audio.m3u8?token=abc&v=1"))

        // Master itself is NEVER suppressed
        assertFalse(tracker.isSuppressedChild("tab_1", master.playlistUrl))

        // Subtitles (#EXT-X-MEDIA:TYPE=SUBTITLES) are NEVER suppressed
        assertFalse(tracker.isSuppressedChild("tab_1", "https://cdn.example.com/hls/movie/sub_en.m3u8?token=abc&v=1"))
    }

    @Test
    fun retroactiveCleanup_childrenCapturedBeforeMaster_dropsBadgeFromThreeToOneAndKeepsSubtitles() {
        val tracker = HlsMasterChildTracker()
        val master = buildMasterPlaylist()

        val initialItems = listOf(
            detectedItem("https://cdn.example.com/hls/movie/video.m3u8?token=abc&v=1", MediaCategory.HLS),
            detectedItem("https://cdn.example.com/hls/movie/audio.m3u8?token=abc&v=1", MediaCategory.HLS_AUDIO),
            detectedItem(master.playlistUrl, MediaCategory.HLS, isMaster = true),
            detectedItem(
                "https://cdn.example.com/hls/movie/sub_en.m3u8?token=abc&v=1",
                category = MediaCategory.SUBTITLE,
                detectedType = DetectedMediaType.SUBTITLE
            )
        )

        tracker.registerMasterPlaylist("tab_1", master)
        val remaining = tracker.filterVisibleItems("tab_1", initialItems)

        assertEquals(2, remaining.size)
        assertTrue(remaining.any { it.url == master.playlistUrl })
        assertTrue(remaining.any { it.detectedType == DetectedMediaType.SUBTITLE })
        assertFalse(remaining.any { it.url.contains("video.m3u8") })
        assertFalse(remaining.any { it.url.contains("audio.m3u8") })
    }

    @Test
    fun standaloneVideoOrAudioM3u8WithoutReferencingMaster_remainsVisible() {
        val tracker = HlsMasterChildTracker()

        // No master registered in tab_1
        val standaloneVideo = detectedItem("https://standalone.example.com/video.m3u8", MediaCategory.HLS)
        val standaloneAudio = detectedItem("https://standalone.example.com/audio.m3u8", MediaCategory.HLS_AUDIO)

        assertFalse(tracker.shouldSuppressItem("tab_1", standaloneVideo))
        assertFalse(tracker.shouldSuppressItem("tab_1", standaloneAudio))

        // Even after a DIFFERENT master is parsed in tab_1, unrelated video.m3u8/audio.m3u8 stay visible!
        tracker.registerMasterPlaylist("tab_1", buildMasterPlaylist())
        assertFalse(tracker.shouldSuppressItem("tab_1", standaloneVideo))
        assertFalse(tracker.shouldSuppressItem("tab_1", standaloneAudio))
    }

    @Test
    fun queryDistinguishedMasterAndChild_neverSuppressesMasterAndIsScopedPerTab() {
        val tracker = HlsMasterChildTracker()
        val master = buildMasterPlaylist(
            masterUrl = "https://cdn.example.com/hls/index.m3u8?type=master",
            videoUrl = "https://cdn.example.com/hls/index.m3u8?type=video",
            video720Url = "https://cdn.example.com/hls/index.m3u8?type=video720",
            audioUrl = "https://cdn.example.com/hls/index.m3u8?type=audio"
        )

        tracker.registerMasterPlaylist("tab_1", master)

        assertFalse(tracker.isSuppressedChild("tab_1", "https://cdn.example.com/hls/index.m3u8?type=master"))
        assertTrue(tracker.isSuppressedChild("tab_1", "https://cdn.example.com/hls/index.m3u8?type=video"))
        assertTrue(tracker.isSuppressedChild("tab_1", "https://cdn.example.com/hls/index.m3u8?type=audio"))

        // Scoped per tab: tab_2 is unaffected
        assertFalse(tracker.isSuppressedChild("tab_2", "https://cdn.example.com/hls/index.m3u8?type=video"))

        // Clearing tab_1 (on top-level navigation or tab close) resets suppression
        tracker.clearTab("tab_1")
        assertFalse(tracker.isSuppressedChild("tab_1", "https://cdn.example.com/hls/index.m3u8?type=video"))
    }
}
