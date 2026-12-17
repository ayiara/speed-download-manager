package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import com.sdm.speeddownloadmanager.engine.muxer.MuxContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YtDlpJsonParserAndPresetTest {

    @Test
    fun parseAdaptiveYouTubeJson_andVerifyAllQualityPresets() {
        val page = YtDlpJsonParser.parsePage(YOUTUBE_ADAPTIVE_SINGLE_JSON)
        assertTrue(page is ExtractedPage.Single)
        val video = (page as ExtractedPage.Single).video

        assertEquals("dQw4w9WgXcQ", video.id)
        assertEquals("Sample 4K HDR Showcase: Rain / Night", video.title)
        assertEquals("Demo Creator", video.uploader)
        assertEquals(212L, video.durationSec)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", video.thumbnailUrl)
        // Storyboard mhtml entry must be filtered out
        assertTrue(video.formats.none { it.ext == "mhtml" || it.protocol == "mhtml" })
        assertEquals(9, video.formats.size)

        // BEST_QUALITY on API 29+: prefers 2160p AV1 (MP4) + M4A/AAC -> MuxContainer.MP4
        val bestPlan = MediaQualityPresetSelector.select(video, MediaQualityPreset.BEST_QUALITY, apiLevel = 36)
        assertTrue(bestPlan is ResolvedDownloadPlan.PairedStreams)
        bestPlan as ResolvedDownloadPlan.PairedStreams
        assertEquals(MuxContainer.MP4, bestPlan.targetContainer)
        assertEquals("401", bestPlan.videoFormat.formatId)
        assertEquals("140", bestPlan.audioFormat.formatId)
        assertEquals("video/av01", bestPlan.videoMimeType)
        assertEquals("audio/mp4a-latm", bestPlan.audioMimeType)
        assertTrue(bestPlan.filename.endsWith(".mp4"))
        assertFalse(bestPlan.filename.contains(':'))
        assertFalse(bestPlan.filename.contains('/'))

        // Verify conversion to Phase 1 PairedStreamDownloadCoordinator request
        val pairedRequest = bestPlan.toPairedStreamRequest(targetSubdir = "YouTube", threadCount = 6)
        assertEquals(bestPlan.videoUrl, pairedRequest.videoSpec.url)
        assertEquals(bestPlan.audioUrl, pairedRequest.audioSpec.url)
        assertEquals("Mozilla/5.0 SDM-Test", pairedRequest.videoSpec.userAgent)
        assertEquals("YouTube", pairedRequest.targetSubdir)
        assertEquals(6, pairedRequest.threadCount)

        // MOST_COMPATIBLE: strictly picks H.264 (avc1) + AAC (mp4a) -> MP4 (1080p here)
        val compatPlan = MediaQualityPresetSelector.select(video, MediaQualityPreset.MOST_COMPATIBLE, apiLevel = 36)
        assertTrue(compatPlan is ResolvedDownloadPlan.PairedStreams)
        compatPlan as ResolvedDownloadPlan.PairedStreams
        assertEquals(MuxContainer.MP4, compatPlan.targetContainer)
        assertEquals("137", compatPlan.videoFormat.formatId) // 1080p avc1
        assertEquals("140", compatPlan.audioFormat.formatId) // 128k mp4a
        assertEquals("video/avc", compatPlan.videoMimeType)
        assertEquals("audio/mp4a-latm", compatPlan.audioMimeType)

        // Resolution caps
        val cap2160 = MediaQualityPresetSelector.select(video, MediaQualityPreset.UP_TO_2160P, apiLevel = 36)
        assertEquals(2160, (cap2160 as ResolvedDownloadPlan.PairedStreams).videoFormat.height)

        val cap1440 = MediaQualityPresetSelector.select(video, MediaQualityPreset.UP_TO_1440P, apiLevel = 36)
        assertTrue(cap1440 is ResolvedDownloadPlan.PairedStreams)
        cap1440 as ResolvedDownloadPlan.PairedStreams
        assertEquals(1440, cap1440.videoFormat.height)
        assertEquals(MuxContainer.MP4, cap1440.targetContainer) // HEVC + AAC -> MP4
        assertEquals("video/hevc", cap1440.videoMimeType)

        val cap1080 = MediaQualityPresetSelector.select(video, MediaQualityPreset.UP_TO_1080P, apiLevel = 36)
        assertEquals(1080, (cap1080 as ResolvedDownloadPlan.PairedStreams).videoFormat.height)
        assertEquals(MuxContainer.MP4, cap1080.targetContainer)
        assertEquals("137", cap1080.videoFormat.formatId)

        val cap720 = MediaQualityPresetSelector.select(video, MediaQualityPreset.UP_TO_720P, apiLevel = 36)
        assertTrue(cap720 is ResolvedDownloadPlan.PairedStreams)
        assertEquals(720, (cap720 as ResolvedDownloadPlan.PairedStreams).videoFormat.height)

        val cap480 = MediaQualityPresetSelector.select(video, MediaQualityPreset.UP_TO_480P, apiLevel = 36)
        assertTrue(cap480 is ResolvedDownloadPlan.SingleStream)
        assertEquals(360, (cap480 as ResolvedDownloadPlan.SingleStream).format.height)

        val cap360 = MediaQualityPresetSelector.select(video, MediaQualityPreset.UP_TO_360P, apiLevel = 36)
        assertTrue(cap360 is ResolvedDownloadPlan.SingleStream)
        assertEquals("18", (cap360 as ResolvedDownloadPlan.SingleStream).format.formatId)

        // AUDIO_ONLY: picks M4A/AAC marked for NativeMp4Muxer.remuxSingleTrack
        val audioPlan = MediaQualityPresetSelector.select(video, MediaQualityPreset.AUDIO_ONLY, apiLevel = 36)
        assertTrue(audioPlan is ResolvedDownloadPlan.SingleStream)
        audioPlan as ResolvedDownloadPlan.SingleStream
        assertEquals("140", audioPlan.format.formatId)
        assertEquals("m4a", audioPlan.ext)
        assertTrue(audioPlan.needsSingleTrackRemux)
        assertTrue(audioPlan.filename.endsWith(".m4a"))
    }

    @Test
    fun bestQuality_fallsBackToWebmVp9OpusWhenHighestResolutionIsVp9Only() {
        val video = YtDlpJsonParser.parseVideo(YOUTUBE_VP9_ONLY_4K_JSON)

        val best = MediaQualityPresetSelector.select(video, MediaQualityPreset.BEST_QUALITY, apiLevel = 36)
        assertTrue(best is ResolvedDownloadPlan.PairedStreams)
        best as ResolvedDownloadPlan.PairedStreams
        assertEquals(MuxContainer.WEBM, best.targetContainer)
        assertEquals("313", best.videoFormat.formatId) // 2160p VP9
        assertEquals("251", best.audioFormat.formatId) // Opus
        assertTrue(best.filename.endsWith(".webm"))

        // MOST_COMPATIBLE still chooses 1080p H.264 + AAC MP4
        val compat = MediaQualityPresetSelector.select(video, MediaQualityPreset.MOST_COMPATIBLE, apiLevel = 36)
        assertTrue(compat is ResolvedDownloadPlan.PairedStreams)
        compat as ResolvedDownloadPlan.PairedStreams
        assertEquals(MuxContainer.MP4, compat.targetContainer)
        assertEquals("137", compat.videoFormat.formatId)
        assertEquals("140", compat.audioFormat.formatId)
    }

    @Test
    fun parseFlatPlaylistJson_supportsPaginationMetadataAndYoutubeIdResolution() {
        val page = YtDlpJsonParser.parsePage(
            jsonText = FLAT_PLAYLIST_JSON,
            requestedStart = 1,
            requestedEnd = 2
        )
        assertTrue(page is ExtractedPage.Playlist)
        page as ExtractedPage.Playlist

        assertEquals("PL1234567890", page.id)
        assertEquals("Kotlin & Android Talks", page.title)
        assertEquals("Android Developers", page.uploader)
        assertEquals(5, page.totalCount)
        assertEquals(2, page.items.size)
        assertEquals(3, page.nextStartIndex)
        assertTrue(page.hasMore)

        val first = page.items[0]
        assertEquals("vidA1", first.id)
        assertEquals("https://www.youtube.com/watch?v=vidA1", first.url)
        assertEquals("Talk 1", first.title)
        assertEquals(1, first.index)
        assertEquals(900L, first.durationSec)
        assertNotNull(first.thumbnailUrl)

        // Final page check: hasMore becomes false when end >= totalCount
        val lastPage = YtDlpJsonParser.parsePage(
            jsonText = FLAT_PLAYLIST_JSON,
            requestedStart = 4,
            requestedEnd = 5
        ) as ExtractedPage.Playlist
        assertFalse(lastPage.hasMore)
        assertEquals(6, lastPage.nextStartIndex)
    }

    companion object {
        private val YOUTUBE_ADAPTIVE_SINGLE_JSON = """
            {
              "id": "dQw4w9WgXcQ",
              "title": "Sample 4K HDR Showcase: Rain / Night",
              "uploader": "Demo Creator",
              "duration": 212,
              "thumbnail": "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
              "webpage_url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
              "http_headers": {
                "User-Agent": "Mozilla/5.0 SDM-Test",
                "Accept-Language": "en-US,en;q=0.9"
              },
              "formats": [
                {
                  "format_id": "sb0",
                  "url": "https://i.ytimg.com/sb/dQw4w9WgXcQ/storyboard.mhtml",
                  "ext": "mhtml",
                  "vcodec": "none",
                  "acodec": "none",
                  "protocol": "mhtml"
                },
                {
                  "format_id": "18",
                  "url": "https://rr1.googlevideo.com/videoplayback?itag=18",
                  "ext": "mp4",
                  "vcodec": "avc1.42001E",
                  "acodec": "mp4a.40.2",
                  "width": 640,
                  "height": 360,
                  "fps": 30,
                  "tbr": 550.0,
                  "filesize": 14000000,
                  "protocol": "https"
                },
                {
                  "format_id": "136",
                  "url": "https://rr1.googlevideo.com/videoplayback?itag=136",
                  "ext": "mp4",
                  "vcodec": "avc1.4d401f",
                  "acodec": "none",
                  "width": 1280,
                  "height": 720,
                  "fps": 30,
                  "tbr": 1800.0,
                  "filesize": 45000000,
                  "protocol": "https"
                },
                {
                  "format_id": "137",
                  "url": "https://rr1.googlevideo.com/videoplayback?itag=137",
                  "ext": "mp4",
                  "vcodec": "avc1.640028",
                  "acodec": "none",
                  "width": 1920,
                  "height": 1080,
                  "fps": 60,
                  "tbr": 4200.0,
                  "filesize": 98000000,
                  "protocol": "https"
                },
                {
                  "format_id": "248",
                  "url": "https://rr1.googlevideo.com/videoplayback?itag=248",
                  "ext": "webm",
                  "vcodec": "vp9",
                  "acodec": "none",
                  "width": 1920,
                  "height": 1080,
                  "fps": 60,
                  "tbr": 3900.0,
                  "filesize": 91000000,
                  "protocol": "https"
                },
                {
                  "format_id": "308_hevc",
                  "url": "https://rr1.googlevideo.com/videoplayback?itag=308hevc",
                  "ext": "mp4",
                  "vcodec": "hvc1.1.6.L150.90",
                  "acodec": "none",
                  "width": 2560,
                  "height": 1440,
                  "fps": 60,
                  "tbr": 8500.0,
                  "filesize": 180000000,
                  "protocol": "https"
                },
                {
                  "format_id": "313",
                  "url": "https://rr1.googlevideo.com/videoplayback?itag=313",
                  "ext": "webm",
                  "vcodec": "vp09.00.51.08",
                  "acodec": "none",
                  "width": 3840,
                  "height": 2160,
                  "fps": 60,
                  "tbr": 16500.0,
                  "filesize": 350000000,
                  "protocol": "https"
                },
                {
                  "format_id": "401",
                  "url": "https://rr1.googlevideo.com/videoplayback?itag=401",
                  "ext": "mp4",
                  "vcodec": "av01.0.12M.08",
                  "acodec": "none",
                  "width": 3840,
                  "height": 2160,
                  "fps": 60,
                  "tbr": 14200.0,
                  "filesize": 310000000,
                  "protocol": "https"
                },
                {
                  "format_id": "140",
                  "url": "https://rr1.googlevideo.com/videoplayback?itag=140",
                  "ext": "m4a",
                  "vcodec": "none",
                  "acodec": "mp4a.40.2",
                  "tbr": 129.5,
                  "filesize": 3400000,
                  "protocol": "https"
                },
                {
                  "format_id": "251",
                  "url": "https://rr1.googlevideo.com/videoplayback?itag=251",
                  "ext": "webm",
                  "vcodec": "none",
                  "acodec": "opus",
                  "tbr": 152.0,
                  "filesize": 3900000,
                  "protocol": "https"
                }
              ]
            }
        """.trimIndent()

        private val YOUTUBE_VP9_ONLY_4K_JSON = """
            {
              "id": "vp94k",
              "title": "VP9 Only 4K Clip",
              "webpage_url": "https://www.youtube.com/watch?v=vp94k",
              "formats": [
                {
                  "format_id": "137",
                  "url": "https://rr1.googlevideo.com/v1080",
                  "ext": "mp4",
                  "vcodec": "avc1.640028",
                  "acodec": "none",
                  "width": 1920,
                  "height": 1080,
                  "tbr": 3500.0,
                  "protocol": "https"
                },
                {
                  "format_id": "313",
                  "url": "https://rr1.googlevideo.com/v2160vp9",
                  "ext": "webm",
                  "vcodec": "vp9",
                  "acodec": "none",
                  "width": 3840,
                  "height": 2160,
                  "tbr": 15000.0,
                  "protocol": "https"
                },
                {
                  "format_id": "140",
                  "url": "https://rr1.googlevideo.com/a140",
                  "ext": "m4a",
                  "vcodec": "none",
                  "acodec": "mp4a.40.2",
                  "tbr": 128.0,
                  "protocol": "https"
                },
                {
                  "format_id": "251",
                  "url": "https://rr1.googlevideo.com/a251",
                  "ext": "webm",
                  "vcodec": "none",
                  "acodec": "opus",
                  "tbr": 160.0,
                  "protocol": "https"
                }
              ]
            }
        """.trimIndent()

        private val FLAT_PLAYLIST_JSON = """
            {
              "_type": "playlist",
              "id": "PL1234567890",
              "title": "Kotlin & Android Talks",
              "uploader": "Android Developers",
              "webpage_url": "https://www.youtube.com/playlist?list=PL1234567890",
              "playlist_count": 5,
              "entries": [
                {
                  "id": "vidA1",
                  "ie_key": "Youtube",
                  "title": "Talk 1",
                  "duration": 900,
                  "playlist_index": 1,
                  "thumbnails": [
                    { "url": "https://i.ytimg.com/vi/vidA1/default.jpg", "width": 120, "height": 90 },
                    { "url": "https://i.ytimg.com/vi/vidA1/hqdefault.jpg", "width": 480, "height": 360 }
                  ]
                },
                {
                  "id": "vidB2",
                  "ie_key": "Youtube",
                  "url": "https://www.youtube.com/watch?v=vidB2",
                  "title": "Talk 2",
                  "duration": 1200,
                  "playlist_index": 2,
                  "thumbnail": "https://i.ytimg.com/vi/vidB2/hqdefault.jpg"
                }
              ]
            }
        """.trimIndent()
    }
}
