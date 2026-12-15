package com.sdm.speeddownloadmanager.engine.hls

import android.app.Application
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HlsPlaylistParserTest {

    private val parser = HlsPlaylistParser(OkHttpClient())

    @Test
    fun parsePlaylist_masterPlaylistWithMultiResolutionAndSeparateAudio() {
        val baseUrl = "https://cdn.example.com/hls/movie/master.m3u8".toHttpUrl()
        val masterContent = """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-aac",NAME="Indonesian",LANGUAGE="id",AUTOSELECT=YES,DEFAULT=NO,URI="audio/id.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-aac",NAME="English",LANGUAGE="en",AUTOSELECT=YES,DEFAULT=YES,URI="audio/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,AVERAGE-BANDWIDTH=1000000,RESOLUTION=854x480,CODECS="avc1.4d401f,mp4a.40.2",FRAME-RATE=30.000,AUDIO="audio-aac"
            video/480p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5500000,AVERAGE-BANDWIDTH=4800000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2",FRAME-RATE=60.000,AUDIO="audio-aac"
            video/1080p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="audio-aac"
            video/720p/index.m3u8
        """.trimIndent()

        val result = parser.parsePlaylist(baseUrl, masterContent)
        assertTrue(result is HlsInspectionResult.MasterPlaylist)
        val master = result as HlsInspectionResult.MasterPlaylist

        // Sorted descending by resolution (1080p -> 720p -> 480p)
        assertEquals(3, master.variants.size)
        assertEquals(1080, master.variants[0].height)
        assertEquals(1920, master.variants[0].width)
        assertEquals("https://cdn.example.com/hls/movie/video/1080p/index.m3u8", master.variants[0].url)
        assertEquals("avc1.640028,mp4a.40.2", master.variants[0].codecs)
        assertEquals(60.0, master.variants[0].frameRate!!, 0.001)
        assertEquals(4_800_000L, master.variants[0].averageBandwidth)

        assertEquals(720, master.variants[1].height)
        assertEquals(480, master.variants[2].height)

        // Separate audio renditions linked to DEFAULT=YES track
        assertEquals(2, master.audioRenditions.size)
        for (variant in master.variants) {
            assertEquals("audio-aac", variant.audioGroupId)
            assertEquals("https://cdn.example.com/hls/movie/audio/en.m3u8", variant.audioPlaylistUrl)
        }
    }

    @Test
    fun parsePlaylist_mediaPlaylistWithByteRangeAndInitMap_computesExactSize() = runBlocking {
        val baseUrl = "https://cdn.example.com/hls/fmp4/720p.m3u8".toHttpUrl()
        val mediaContent = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:10
            #EXT-X-MAP:URI="stream.mp4",BYTERANGE="720@0"
            #EXTINF:6.000,
            #EXT-X-BYTERANGE:102400@720
            stream.mp4
            #EXTINF:6.000,
            #EXT-X-BYTERANGE:204800
            stream.mp4
            #EXTINF:4.500,
            #EXT-X-BYTERANGE:51200@500000
            stream.mp4
            #EXT-X-ENDLIST
        """.trimIndent()

        val result = parser.parsePlaylist(baseUrl, mediaContent)
        assertTrue(result is HlsInspectionResult.MediaPlaylist)
        val media = result as HlsInspectionResult.MediaPlaylist

        assertFalse(media.isLiveStream)
        assertTrue(media.hasInitSegment)
        assertFalse(media.isEncrypted)
        assertEquals(10L, media.mediaSequence)
        assertEquals("720p", media.resolutionHint)
        assertEquals(16.5, media.totalDurationSeconds, 0.001)
        assertEquals(3, media.segments.size)

        // Segment 0: explicit offset 720, length 102400
        val seg0 = media.segments[0]
        assertEquals(10L, seg0.mediaSequence)
        assertEquals("https://cdn.example.com/hls/fmp4/stream.mp4", seg0.url)
        assertEquals(720L, seg0.byteRangeOffset)
        assertEquals(102_400L, seg0.byteRangeLength)
        assertEquals("https://cdn.example.com/hls/fmp4/stream.mp4", seg0.initSegmentUrl)
        assertEquals(0L, seg0.initSegmentByteRangeOffset)
        assertEquals(720L, seg0.initSegmentByteRangeLength)

        // Segment 1: implicit offset continues from 720 + 102400 = 103120
        val seg1 = media.segments[1]
        assertEquals(11L, seg1.mediaSequence)
        assertEquals(103_120L, seg1.byteRangeOffset)
        assertEquals(204_800L, seg1.byteRangeLength)

        // Segment 2: explicit offset 500000, length 51200
        val seg2 = media.segments[2]
        assertEquals(12L, seg2.mediaSequence)
        assertEquals(500_000L, seg2.byteRangeOffset)
        assertEquals(51_200L, seg2.byteRangeLength)

        // Exact byte size calculation from BYTERANGE + MAP (no network calls needed)
        val metrics = parser.estimateMediaPlaylistMetrics(media)
        assertFalse(metrics.isEstimatedSize)
        assertEquals(720L + 102_400L + 204_800L + 51_200L, metrics.estimatedSizeBytes)
    }

    @Test
    fun parsePlaylist_mediaPlaylistWithAes128KeyAndMethodTransitions() {
        val baseUrl = "https://cdn.example.com/hls/enc/playlist.m3u8".toHttpUrl()
        val mediaContent = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA-SEQUENCE:5
            #EXT-X-KEY:METHOD=AES-128,URI="keys/aes.key",IV=0x00000000000000000000000000000005
            #EXTINF:5.0,
            seg_0.ts
            #EXTINF:5.0,
            seg_1.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:5.0,
            seg_2.ts
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="keys/drm.key"
            #EXTINF:5.0,
            seg_3.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val result = parser.parsePlaylist(baseUrl, mediaContent)
        assertTrue(result is HlsInspectionResult.MediaPlaylist)
        val media = result as HlsInspectionResult.MediaPlaylist

        assertTrue(media.isEncrypted)
        assertEquals(4, media.segments.size)

        val seg0 = media.segments[0]
        assertEquals(HlsEncryptionMethod.AES_128, seg0.encryptionMethod)
        assertEquals("https://cdn.example.com/hls/enc/keys/aes.key", seg0.keyUri)
        assertEquals("0x00000000000000000000000000000005", seg0.ivHex)
        assertEquals(5L, seg0.mediaSequence)

        val seg1 = media.segments[1]
        assertEquals(HlsEncryptionMethod.AES_128, seg1.encryptionMethod)
        assertEquals("https://cdn.example.com/hls/enc/keys/aes.key", seg1.keyUri)
        assertEquals(6L, seg1.mediaSequence)

        val seg2 = media.segments[2]
        assertEquals(HlsEncryptionMethod.NONE, seg2.encryptionMethod)
        assertNull(seg2.keyUri)
        assertNull(seg2.ivHex)

        val seg3 = media.segments[3]
        assertEquals(HlsEncryptionMethod.UNSUPPORTED, seg3.encryptionMethod)
        assertEquals("https://cdn.example.com/hls/enc/keys/drm.key", seg3.keyUri)
    }

    @Test
    fun extractResolutionHintFromUrl_supportsStandardP_dimensions_hdTags_andQueryParams() {
        assertEquals("2160p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/video_2160p.m3u8"))
        assertEquals("1440p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/1440p/index.m3u8"))
        assertEquals("1080p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/stream_1080p.m3u8"))
        assertEquals("720p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/720p/video.m3u8"))
        assertEquals("480p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/video-480p.m3u8"))
        assertEquals("360p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/360p.m3u8"))
        assertEquals("1080p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/1920x1080/video.m3u8"))
        assertEquals("720p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/stream_1280x720.m3u8"))
        assertEquals("720p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/720x1280/vertical.m3u8"))
        assertEquals("1080p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/video_hd1080.m3u8"))
        assertEquals("720p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/hd720/playlist.m3u8"))
        assertEquals("720p", HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/video.m3u8?quality=hd720"))

        assertNull(HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/video.m3u8"))
        assertNull(HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/audio.m3u8"))
        assertNull(HlsPlaylistParser.extractResolutionHintFromUrl("https://cdn.example.com/hls/video.m3u8?token=a720b999"))
    }

    @Test
    fun parsePlaylist_masterWithoutResolutionAttribute_infersResolutionFromVariantUrls() {
        val baseUrl = "https://cdn.example.com/hls/master.m3u8".toHttpUrl()
        val masterContent = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1200000
            video_hd720.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3500000
            1920x1080/video.m3u8
        """.trimIndent()

        val result = parser.parsePlaylist(baseUrl, masterContent)
        assertTrue(result is HlsInspectionResult.MasterPlaylist)
        val master = result as HlsInspectionResult.MasterPlaylist

        assertEquals(2, master.variants.size)
        assertEquals("1080p", master.variants[0].shortResolutionLabel)
        assertEquals("720p", master.variants[1].shortResolutionLabel)
    }

    @Test
    fun formatStandardResolutionLabel_normalizesLandscapePortraitAndAlignedDimensions() {
        assertEquals("2160p", HlsVariant.formatStandardResolutionLabel(3840, 2160))
        assertEquals("1440p", HlsVariant.formatStandardResolutionLabel(2560, 1440))
        assertEquals("1080p", HlsVariant.formatStandardResolutionLabel(1920, 1080))
        assertEquals("1080p", HlsVariant.formatStandardResolutionLabel(1080, 1920))
        assertEquals("1080p", HlsVariant.formatStandardResolutionLabel(1920, 1088))
        assertEquals("1080p", HlsVariant.formatStandardResolutionLabel(1920, 800))
        assertEquals("720p", HlsVariant.formatStandardResolutionLabel(1280, 720))
        assertEquals("720p", HlsVariant.formatStandardResolutionLabel(720, 1280))
        assertEquals("480p", HlsVariant.formatStandardResolutionLabel(854, 480))
        assertEquals("360p", HlsVariant.formatStandardResolutionLabel(640, 360))
        assertEquals("240p", HlsVariant.formatStandardResolutionLabel(426, 240))
        assertNull(HlsVariant.formatStandardResolutionLabel(null, null))
    }

    @Test
    fun parsePlaylist_masterWithSubtitleRenditions_extractsSubtitles() {
        val baseUrl = "https://cdn.example.com/hls/movie/master.m3u8".toHttpUrl()
        val masterContent = """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="subs/en.vtt"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Indonesian",LANGUAGE="id",DEFAULT=NO,AUTOSELECT=YES,URI="subs/id.vtt"
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720,SUBTITLES="subs"
            video/720p.m3u8
        """.trimIndent()

        val result = parser.parsePlaylist(baseUrl, masterContent)
        assertTrue(result is HlsInspectionResult.MasterPlaylist)
        val master = result as HlsInspectionResult.MasterPlaylist

        assertEquals(2, master.subtitleRenditions.size)
        assertEquals("en", master.subtitleRenditions[0].language)
        assertEquals("English", master.subtitleRenditions[0].name)
        assertEquals("https://cdn.example.com/hls/movie/subs/en.vtt", master.subtitleRenditions[0].uri)
        assertEquals("id", master.subtitleRenditions[1].language)
        assertEquals("https://cdn.example.com/hls/movie/subs/id.vtt", master.subtitleRenditions[1].uri)
    }
}
