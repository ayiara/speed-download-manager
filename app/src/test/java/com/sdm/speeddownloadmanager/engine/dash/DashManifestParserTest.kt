package com.sdm.speeddownloadmanager.engine.dash

import android.app.Application
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashManifestParserTest {

    private val parser = DashManifestParser(OkHttpClient())

    @Test
    fun parse_segmentTemplateWithDurationAndPrintfNumberPadding_extractsVideoAudioAndSubtitles() {
        val manifestUrl = "https://cdn.example.com/media/movie/manifest.mpd"
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT12S" xmlns="urn:mpeg:dash:schema:mpd:2011">
              <BaseURL>streams/</BaseURL>
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4" frameRate="30">
                  <SegmentTemplate initialization="init_${'$'}RepresentationID${'$'}.mp4"
                                   media="chunk_${'$'}RepresentationID${'$'}_${'$'}Number%04d${'$'}.m4s"
                                   timescale="1000"
                                   duration="4000"
                                   startNumber="1" />
                  <Representation id="v480" width="854" height="480" bandwidth="1200000" codecs="avc1.4d401f" />
                  <Representation id="v1080" width="1920" height="1080" bandwidth="5000000" codecs="avc1.640028" />
                </AdaptationSet>
                <AdaptationSet contentType="audio" mimeType="audio/mp4" lang="en">
                  <Label>English Stereo</Label>
                  <SegmentTemplate initialization="audio/${'$'}RepresentationID${'$'}_init.m4a"
                                   media="audio/${'$'}RepresentationID${'$'}_${'$'}Number%03d${'$'}.m4s"
                                   timescale="1000"
                                   duration="6000"
                                   startNumber="1" />
                  <Representation id="a128" bandwidth="128000" codecs="mp4a.40.2" />
                </AdaptationSet>
                <AdaptationSet contentType="text" mimeType="text/vtt" lang="id">
                  <Label>Bahasa Indonesia</Label>
                  <Representation id="sub_id" bandwidth="1000">
                    <BaseURL>../subs/indonesia.vtt</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val manifest = parser.parse(mpd, manifestUrl)

        assertFalse(manifest.isLiveStream)
        assertFalse(manifest.isDrmProtected)
        assertEquals(12.0, manifest.mediaPresentationDurationSeconds!!, 0.01)

        // Sorted descending by resolution (1080p first, then 480p)
        assertEquals(2, manifest.videoTracks.size)
        val v1080 = manifest.videoTracks[0]
        assertEquals("v1080", v1080.id)
        assertEquals(1920, v1080.width)
        assertEquals(1080, v1080.height)
        assertEquals("1080p", v1080.shortResolutionLabel)
        assertEquals("H.264", v1080.codecShortLabel)
        assertEquals("https://cdn.example.com/media/movie/streams/init_v1080.mp4", v1080.initSegmentUrl)
        assertEquals(3, v1080.segments.size)
        assertEquals("https://cdn.example.com/media/movie/streams/chunk_v1080_0001.m4s", v1080.segments[0].url)
        assertEquals("https://cdn.example.com/media/movie/streams/chunk_v1080_0002.m4s", v1080.segments[1].url)
        assertEquals("https://cdn.example.com/media/movie/streams/chunk_v1080_0003.m4s", v1080.segments[2].url)

        assertEquals(1, manifest.audioTracks.size)
        val audio = manifest.audioTracks[0]
        assertEquals("a128", audio.id)
        assertEquals("en", audio.language)
        assertEquals("English Stereo", audio.label)
        assertEquals("EN", audio.displayLanguageBadge)
        assertEquals("AAC", audio.codecShortLabel)
        assertEquals("https://cdn.example.com/media/movie/streams/audio/a128_init.m4a", audio.initSegmentUrl)
        assertEquals(2, audio.segments.size)
        assertEquals("https://cdn.example.com/media/movie/streams/audio/a128_001.m4s", audio.segments[0].url)
        assertEquals("https://cdn.example.com/media/movie/streams/audio/a128_002.m4s", audio.segments[1].url)

        assertEquals(1, manifest.subtitleTracks.size)
        val sub = manifest.subtitleTracks[0]
        assertEquals("id", sub.language)
        assertEquals("ID", sub.displayLanguageBadge)
        assertEquals("vtt", sub.formatExtension)
        assertEquals("https://cdn.example.com/media/movie/subs/indonesia.vtt", sub.url)
    }

    @Test
    fun parse_segmentTimelineWithRepeatCountsAndTimeExpansion() {
        val manifestUrl = "https://video.example.org/dash/clip.mpd"
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT20S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="720p" width="1280" height="720" bandwidth="2500000" codecs="vp09.00.31.08">
                    <SegmentTemplate initialization="init.mp4"
                                     media="seg_${'$'}RepresentationID${'$'}_t${'$'}Time${'$'}_n${'$'}Number${'$'}.m4s"
                                     timescale="1000"
                                     startNumber="10">
                      <SegmentTimeline>
                        <S t="0" d="4000" r="2" />
                        <S d="8000" />
                      </SegmentTimeline>
                    </SegmentTemplate>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val manifest = parser.parse(mpd, manifestUrl)
        assertEquals(1, manifest.videoTracks.size)
        val track = manifest.videoTracks[0]
        assertEquals("VP9", track.codecShortLabel)
        assertEquals("https://video.example.org/dash/init.mp4", track.initSegmentUrl)

        // r=2 => 3 segments at t=0, 4000, 8000; plus 1 segment at t=12000 => 4 total
        assertEquals(4, track.segments.size)
        assertEquals("https://video.example.org/dash/seg_720p_t0_n10.m4s", track.segments[0].url)
        assertEquals("https://video.example.org/dash/seg_720p_t4000_n11.m4s", track.segments[1].url)
        assertEquals("https://video.example.org/dash/seg_720p_t8000_n12.m4s", track.segments[2].url)
        assertEquals("https://video.example.org/dash/seg_720p_t12000_n13.m4s", track.segments[3].url)
        assertEquals(4.0, track.segments[0].durationSeconds, 0.001)
        assertEquals(8.0, track.segments[3].durationSeconds, 0.001)
        assertEquals(20.0, track.totalDurationSeconds!!, 0.01)
    }

    @Test
    fun parse_segmentListWithInitializationAndByteRanges() {
        val manifestUrl = "https://cdn.example.com/vod/index.mpd"
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT10S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="v1" width="640" height="360" bandwidth="800000">
                    <BaseURL>360p/</BaseURL>
                    <SegmentList timescale="1000" duration="5000">
                      <Initialization sourceURL="init.mp4" range="0-715" />
                      <SegmentURL media="part1.m4s" mediaRange="0-9999" />
                      <SegmentURL media="part2.m4s" mediaRange="10000-19999" />
                    </SegmentList>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val manifest = parser.parse(mpd, manifestUrl)
        val track = manifest.videoTracks.single()
        assertEquals("https://cdn.example.com/vod/360p/init.mp4", track.initSegmentUrl)
        assertEquals(0L, track.initByteRangeOffset)
        assertEquals(716L, track.initByteRangeLength)
        assertEquals(2, track.segments.size)
        assertEquals("https://cdn.example.com/vod/360p/part1.m4s", track.segments[0].url)
        assertEquals(0L, track.segments[0].byteRangeOffset)
        assertEquals(10000L, track.segments[0].byteRangeLength)
        assertEquals("https://cdn.example.com/vod/360p/part2.m4s", track.segments[1].url)
        assertEquals(10000L, track.segments[1].byteRangeOffset)
        assertEquals(10000L, track.segments[1].byteRangeLength)
    }

    @Test
    fun parse_hierarchicalBaseUrlAndSingleFileRepresentation() {
        val manifestUrl = "https://origin.example.com/a/b/stream.mpd"
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT30S">
              <BaseURL>cdn/</BaseURL>
              <Period>
                <BaseURL>p1/</BaseURL>
                <AdaptationSet mimeType="video/mp4">
                  <BaseURL>vid/</BaseURL>
                  <Representation id="full" width="1280" height="720" bandwidth="2000000">
                    <BaseURL>720p_complete.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="application/x-subrip" lang="en">
                  <Representation id="srt1" bandwidth="500">
                    <BaseURL>https://subs.other.org/caption.srt</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val manifest = parser.parse(mpd, manifestUrl)
        val video = manifest.videoTracks.single()
        assertNull(video.initSegmentUrl)
        assertEquals(1, video.segments.size)
        assertEquals("https://origin.example.com/a/b/cdn/p1/vid/720p_complete.mp4", video.segments[0].url)

        val sub = manifest.subtitleTracks.single()
        assertEquals("srt", sub.formatExtension)
        assertEquals("https://subs.other.org/caption.srt", sub.url)
    }

    @Test
    fun parse_contentProtectionDrmDetection_marksManifestAndTracksAsDrmProtected() {
        val manifestUrl = "https://drm.example.com/protected.mpd"
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT60S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc" />
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed" />
                  <ContentProtection schemeIdUri="urn:uuid:9a04f079-9840-4286-ab92-e65be0885f95" />
                  <Representation id="enc1" width="1920" height="1080" bandwidth="4000000">
                    <BaseURL>encrypted.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val manifest = parser.parse(mpd, manifestUrl)
        assertTrue(manifest.isDrmProtected)
        assertFalse(manifest.hasPlayableTracks)
        assertTrue("Expected Widevine in ${manifest.drmSchemes}", "Widevine" in manifest.drmSchemes)
        assertTrue("Expected PlayReady in ${manifest.drmSchemes}", "PlayReady" in manifest.drmSchemes)
        assertTrue("Expected CENC in ${manifest.drmSchemes}", "CENC" in manifest.drmSchemes)
        assertTrue(manifest.videoTracks.single().isDrmProtected)
    }

    @Test
    fun isDashUrlAndTrackSelectionRoundTrip() {
        assertTrue(DashManifestParser.isDashUrl("https://cdn.example.com/video/manifest.mpd"))
        assertTrue(DashManifestParser.isDashUrl("https://cdn.example.com/video/manifest.mpd?token=abc"))
        assertFalse(DashManifestParser.isDashUrl("https://cdn.example.com/video/master.m3u8"))
        assertFalse(DashManifestParser.isDashUrl("https://cdn.example.com/video/file.mp4"))

        val selection = DashTrackSelection(videoTrackId = "v1080", audioTrackId = "a_en")
        val decoded = DashTrackSelection.decode(selection.encode())
        assertNotNull(decoded)
        assertEquals("v1080", decoded?.videoTrackId)
        assertEquals("a_en", decoded?.audioTrackId)

        val audioOnly = DashTrackSelection(videoTrackId = null, audioTrackId = "a_id")
        val decodedAudioOnly = DashTrackSelection.decode(audioOnly.encode())
        assertNull(decodedAudioOnly?.videoTrackId)
        assertEquals("a_id", decodedAudioOnly?.audioTrackId)
    }

    @Test
    fun parse_segmentTemplateExpandsBandwidthUnpaddedNumberAndEscapedDollar() {
        val manifestUrl = "https://cdn.example.com/vod/manifest.mpd"
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT10S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <SegmentTemplate initialization="init_${'$'}RepresentationID${'$'}_${'$'}Bandwidth${'$'}.mp4"
                                   media="seg_${'$'}RepresentationID${'$'}_${'$'}Bandwidth${'$'}_${'$'}Number${'$'}_${'$'}${'$'}.m4s"
                                   timescale="1000"
                                   duration="5000"
                                   startNumber="3" />
                  <Representation id="hd" width="1280" height="720" bandwidth="3200000" codecs="avc1.64001f" />
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val manifest = parser.parse(mpd, manifestUrl)
        val track = manifest.videoTracks.single()
        assertEquals(3_200_000L, track.bandwidth)
        assertEquals("https://cdn.example.com/vod/init_hd_3200000.mp4", track.initSegmentUrl)
        assertEquals(2, track.segments.size)
        assertEquals("https://cdn.example.com/vod/seg_hd_3200000_3_$.m4s", track.segments[0].url)
        assertEquals("https://cdn.example.com/vod/seg_hd_3200000_4_$.m4s", track.segments[1].url)
    }
}
