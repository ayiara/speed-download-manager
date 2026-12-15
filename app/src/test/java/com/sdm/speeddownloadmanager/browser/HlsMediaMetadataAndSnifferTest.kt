package com.sdm.speeddownloadmanager.browser

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.engine.hls.HlsAudioRendition
import com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult
import com.sdm.speeddownloadmanager.engine.hls.HlsVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HlsMediaMetadataAndSnifferTest {

    private fun localizedContext(languageTag: String): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale.forLanguageTag(languageTag))
        return base.createConfigurationContext(config)
    }

    @Test
    fun formatMasterResolutionChip_singleVariantWithResolution_showsExactResolutionNotQualityCount() {
        val enCtx = localizedContext("en")
        val idCtx = localizedContext("in")
        val master = HlsInspectionResult.MasterPlaylist(
            playlistUrl = "https://cdn.example.com/stream/master.m3u8",
            variants = listOf(
                HlsVariant(
                    url = "https://cdn.example.com/stream/video.m3u8",
                    resolution = "1280x720",
                    width = 1280,
                    height = 720,
                    bandwidth = 2_400_000L,
                    label = "720p • 2.4 Mbps"
                )
            )
        )

        assertEquals("720p", BrowserViewModel.formatMasterResolutionChip(enCtx, master))
        assertEquals("720p", BrowserViewModel.formatMasterResolutionChip(idCtx, master))
    }

    @Test
    fun formatMasterResolutionChip_singleVariantWithoutResolution_fallsBackToBitrateThenSingleQuality() {
        val enCtx = localizedContext("en")
        val idCtx = localizedContext("in")

        val withBitrate = HlsInspectionResult.MasterPlaylist(
            playlistUrl = "https://cdn.example.com/stream/master.m3u8",
            variants = listOf(
                HlsVariant(
                    url = "https://cdn.example.com/stream/video.m3u8",
                    resolution = null,
                    width = null,
                    height = null,
                    bandwidth = 1_600_000L,
                    label = "1.6 Mbps"
                )
            )
        )
        assertEquals("1.6 Mbps", BrowserViewModel.formatMasterResolutionChip(enCtx, withBitrate))
        assertEquals("1.6 Mbps", BrowserViewModel.formatMasterResolutionChip(idCtx, withBitrate))

        val withoutAnyMetadata = HlsInspectionResult.MasterPlaylist(
            playlistUrl = "https://cdn.example.com/stream/master.m3u8",
            variants = listOf(
                HlsVariant(
                    url = "https://cdn.example.com/stream/video.m3u8",
                    resolution = null,
                    width = null,
                    height = null,
                    bandwidth = 0L,
                    label = ""
                )
            )
        )
        assertEquals("1 quality", BrowserViewModel.formatMasterResolutionChip(enCtx, withoutAnyMetadata))
        assertEquals("1 kualitas", BrowserViewModel.formatMasterResolutionChip(idCtx, withoutAnyMetadata))
    }

    @Test
    fun formatMasterResolutionChip_multiVariant_showsRangeOrSingleResWithCount() {
        val enCtx = localizedContext("en")
        val idCtx = localizedContext("in")

        val multiRange = HlsInspectionResult.MasterPlaylist(
            playlistUrl = "https://cdn.example.com/stream/master.m3u8",
            variants = listOf(
                HlsVariant(
                    url = "https://cdn.example.com/stream/1080p.m3u8",
                    resolution = "1920x1080",
                    width = 1920,
                    height = 1080,
                    bandwidth = 5_000_000L,
                    label = "1080p"
                ),
                HlsVariant(
                    url = "https://cdn.example.com/stream/720p.m3u8",
                    resolution = "1280x720",
                    width = 1280,
                    height = 720,
                    bandwidth = 2_500_000L,
                    label = "720p"
                ),
                HlsVariant(
                    url = "https://cdn.example.com/stream/360p.m3u8",
                    resolution = "640x360",
                    width = 640,
                    height = 360,
                    bandwidth = 800_000L,
                    label = "360p"
                )
            )
        )
        assertEquals("360p\u20131080p", BrowserViewModel.formatMasterResolutionChip(enCtx, multiRange))
        assertEquals("360p\u20131080p", BrowserViewModel.formatMasterResolutionChip(idCtx, multiRange))

        val sameResMulti = HlsInspectionResult.MasterPlaylist(
            playlistUrl = "https://cdn.example.com/stream/master.m3u8",
            variants = listOf(
                HlsVariant(
                    url = "https://cdn.example.com/stream/v1.m3u8",
                    resolution = "1920x1080",
                    width = 1920,
                    height = 1080,
                    bandwidth = 5_000_000L,
                    label = "1080p"
                ),
                HlsVariant(
                    url = "https://cdn.example.com/stream/v2.m3u8",
                    resolution = "1920x1080",
                    width = 1920,
                    height = 1080,
                    bandwidth = 3_000_000L,
                    label = "1080p"
                )
            )
        )
        assertEquals("1080p · 2 qualities", BrowserViewModel.formatMasterResolutionChip(enCtx, sameResMulti))
        assertEquals("1080p · 2 kualitas", BrowserViewModel.formatMasterResolutionChip(idCtx, sameResMulti))

        val bitrateOnlyMulti = HlsInspectionResult.MasterPlaylist(
            playlistUrl = "https://cdn.example.com/stream/master.m3u8",
            variants = listOf(
                HlsVariant(
                    url = "https://cdn.example.com/stream/v1.m3u8",
                    resolution = null,
                    width = null,
                    height = null,
                    bandwidth = 2_400_000L,
                    label = "2.4 Mbps"
                ),
                HlsVariant(
                    url = "https://cdn.example.com/stream/v2.m3u8",
                    resolution = null,
                    width = null,
                    height = null,
                    bandwidth = 1_200_000L,
                    label = "1.2 Mbps"
                )
            )
        )
        assertEquals("2.4 Mbps · 2 qualities", BrowserViewModel.formatMasterResolutionChip(enCtx, bitrateOnlyMulti))
        assertEquals("2.4 Mbps · 2 kualitas", BrowserViewModel.formatMasterResolutionChip(idCtx, bitrateOnlyMulti))
    }

    @Test
    fun buildMasterVariantHints_mapsVideoResolutionAndSeparateAudioRenditions() {
        val master = HlsInspectionResult.MasterPlaylist(
            playlistUrl = "https://cdn.example.com/hls/master.m3u8",
            variants = listOf(
                HlsVariant(
                    url = "https://cdn.example.com/hls/video.m3u8?token=abc",
                    resolution = "1280x720",
                    width = 1280,
                    height = 720,
                    bandwidth = 2_200_000L,
                    averageBandwidth = 1_800_000L,
                    label = "720p • 1.8 Mbps",
                    audioGroupId = "aud",
                    audioPlaylistUrl = "https://cdn.example.com/hls/audio.m3u8?token=abc"
                )
            ),
            audioRenditions = listOf(
                HlsAudioRendition(
                    groupId = "aud",
                    name = "English",
                    language = "en",
                    isDefault = true,
                    autoSelect = true,
                    uri = "https://cdn.example.com/hls/audio.m3u8?token=abc"
                )
            ),
            totalDurationSeconds = 120.0
        )

        val hints = BrowserViewModel.buildMasterVariantHints(master)

        val videoHint = hints["https://cdn.example.com/hls/video.m3u8?token=abc"]
        assertNotNull(videoHint)
        assertEquals("720p", videoHint?.resolutionLabel)
        assertEquals(1_800_000L, videoHint?.averageBandwidthBps)
        assertFalse(videoHint!!.isAudioOnly)

        // Path-key lookup also works when token differs
        val pathKey = BrowserViewModel.normalizedPathKey("https://cdn.example.com/hls/video.m3u8?token=xyz")
        assertEquals("720p", hints[pathKey]?.resolutionLabel)

        val audioHint = hints["https://cdn.example.com/hls/audio.m3u8?token=abc"]
        assertNotNull(audioHint)
        assertTrue(audioHint!!.isAudioOnly)
        assertNull(audioHint.resolutionLabel)

        // Actual resolution upgrades bitrate fallback and never downgrades
        assertEquals("720p", BrowserViewModel.mergeResolutionLabels("720p", "1.6 Mbps"))
        assertEquals("720p", BrowserViewModel.mergeResolutionLabels("1.6 Mbps", "720p"))
    }

    @Test
    fun mediaSniffer_classifiesAudioOnlyHlsSeparateFromVideoHls() {
        val audioUrls = listOf(
            "https://cdn.example.com/hls/audio.m3u8",
            "https://cdn.example.com/hls/audio_en.m3u8",
            "https://cdn.example.com/hls/audio-aac-128k.m3u8",
            "https://cdn.example.com/hls/movie/audio/en.m3u8",
            "https://cdn.example.com/hls/audio_main/index.m3u8",
            "https://cdn.example.com/hls/track.m3u8?type=audio"
        )
        for (url in audioUrls) {
            val detected = MediaSniffer.inspect(url, null, null, "Mozilla/5.0")
            assertNotNull("Expected HLS detection for $url", detected)
            assertEquals("Expected HLS_AUDIO for $url", MediaCategory.HLS_AUDIO, detected!!.category)
            assertTrue("Expected isHls=true for $url", detected.isHls)
            assertTrue("Expected isAudioHls=true for $url", detected.isAudioHls)
        }

        val videoUrls = listOf(
            "https://cdn.example.com/hls/master.m3u8",
            "https://cdn.example.com/hls/video.m3u8",
            "https://cdn.example.com/hls/video_720p.m3u8",
            "https://cdn.example.com/hls/video_audio.m3u8",
            "https://cdn.example.com/audio/master.m3u8"
        )
        for (url in videoUrls) {
            val detected = MediaSniffer.inspect(url, null, null, "Mozilla/5.0")
            assertNotNull("Expected HLS detection for $url", detected)
            assertEquals("Expected HLS for $url", MediaCategory.HLS, detected!!.category)
            assertTrue(detected.isHls)
            assertFalse("Expected isAudioHls=false for $url", detected.isAudioHls)
        }
    }

    @Test
    fun sortDetectedMediaItems_placesMasterAboveVideoAndAudioHls() {
        val audio = MediaSniffer.inspect("https://cdn.example.com/hls/audio.m3u8", null, null, "UA")!!
            .copy(detectedAt = 3_000L)
        val video = MediaSniffer.inspect("https://cdn.example.com/hls/video.m3u8", null, null, "UA")!!
            .copy(detectedAt = 2_000L)
        val master = MediaSniffer.inspect("https://cdn.example.com/hls/master.m3u8", null, null, "UA")!!
            .copy(detectedAt = 1_000L, isMasterPlaylist = true, hasSeparateAudio = true)

        // Incoming order when newest-first: audio -> video -> master
        val sorted = MediaSniffer.sortDetectedMediaItems(listOf(audio, video, master))

        assertEquals(master.url, sorted[0].url)
        assertEquals(video.url, sorted[1].url)
        assertEquals(audio.url, sorted[2].url)
    }

    @Test
    fun segmentHeaderProbeResult_distinguishesAudioOnlyAndVideoResolution() {
        val audioOnly = BrowserViewModel.SegmentHeaderProbeResult(
            width = null,
            height = null,
            hasVideoTrack = false,
            hasAudioTrack = true,
            bitrateBps = 128_000L
        )
        assertTrue(audioOnly.isAudioOnly)
        assertNull(audioOnly.resolutionLabel)

        val video720 = BrowserViewModel.SegmentHeaderProbeResult(
            width = 1280,
            height = 720,
            hasVideoTrack = true,
            hasAudioTrack = false
        )
        assertFalse(video720.isAudioOnly)
        assertEquals("720p", video720.resolutionLabel)

        val portrait720 = BrowserViewModel.SegmentHeaderProbeResult(
            width = 720,
            height = 1280,
            hasVideoTrack = true,
            hasAudioTrack = true
        )
        assertFalse(portrait720.isAudioOnly)
        assertEquals("720p", portrait720.resolutionLabel)
    }

    @Test
    fun mediaSniffer_detectsDashMpdAndSubtitleExtensionsAndMimeTypes() {
        val dash = MediaSniffer.inspect(
            url = "https://cdn.example.com/vod/stream.mpd?token=xyz",
            cookie = null,
            referer = null,
            userAgent = "UA"
        )
        assertNotNull(dash)
        assertEquals(MediaCategory.DASH, dash!!.category)
        assertEquals("mpd", dash.extension)
        assertTrue(dash.isDash)

        val vtt = MediaSniffer.inspect(
            url = "https://cdn.example.com/subs/movie.en.vtt",
            cookie = null,
            referer = null,
            userAgent = "UA"
        )
        assertNotNull(vtt)
        assertEquals(MediaCategory.SUBTITLE, vtt!!.category)
        assertEquals("vtt", vtt.extension)
        assertEquals("EN", vtt.languageLabel)
        assertTrue(vtt.isSubtitle)

        val srt = MediaSniffer.inspect(
            url = "https://cdn.example.com/subs/caption_id.srt",
            cookie = null,
            referer = null,
            userAgent = "UA"
        )
        assertNotNull(srt)
        assertEquals(MediaCategory.SUBTITLE, srt!!.category)
        assertEquals("srt", srt.extension)
        assertEquals("ID", srt.languageLabel)

        val mimeVtt = MediaSniffer.inspect(
            url = "https://cdn.example.com/track/12345",
            cookie = null,
            referer = null,
            userAgent = "UA",
            mimeType = "text/vtt; charset=utf-8",
            languageLabel = "JA"
        )
        assertNotNull(mimeVtt)
        assertEquals(MediaCategory.SUBTITLE, mimeVtt!!.category)
        assertEquals("vtt", mimeVtt.extension)
        assertEquals("JA", mimeVtt.languageLabel)

        val mimeSrt = MediaSniffer.inspect(
            url = "https://cdn.example.com/track/999",
            cookie = null,
            referer = null,
            userAgent = "UA",
            mimeType = "application/x-subrip"
        )
        assertNotNull(mimeSrt)
        assertEquals(MediaCategory.SUBTITLE, mimeSrt!!.category)
        assertEquals("srt", mimeSrt.extension)
    }
}
