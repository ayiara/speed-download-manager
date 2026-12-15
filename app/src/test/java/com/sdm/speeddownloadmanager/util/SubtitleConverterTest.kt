package com.sdm.speeddownloadmanager.util

import android.app.Application
import com.sdm.speeddownloadmanager.browser.MediaCategory
import com.sdm.speeddownloadmanager.browser.MediaSniffer
import com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import okhttp3.HttpUrl.Companion.toHttpUrl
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
class SubtitleConverterTest {

    @Test
    fun convertVttToSrt_mmSsAndHhMmSsTimestamps_normalizesToStrictSrtFormat() {
        val vtt = """
            WEBVTT

            00:01.500 --> 00:04.250
            Hello from MM:SS format.

            01:02:03.456 --> 01:02:07.890
            Hello from HH:MM:SS format.

            05:10.5 --> 05:12.05
            Short fractional milliseconds.
        """.trimIndent()

        val expected = """
            1
            00:00:01,500 --> 00:00:04,250
            Hello from MM:SS format.

            2
            01:02:03,456 --> 01:02:07,890
            Hello from HH:MM:SS format.

            3
            00:05:10,500 --> 00:05:12,050
            Short fractional milliseconds.
        """.trimIndent()

        assertEquals(expected, SubtitleConverter.convertVttToSrt(vtt))
    }

    @Test
    fun convertVttToSrt_stripsBomHeaderNoteStyleRegionCueSettingsAndInlineTags() {
        val vtt = "\uFEFF" + """
            WEBVTT - Sample Movie
            Kind: captions
            Language: en

            STYLE
            ::cue {
              color: yellow;
              background-color: black;
            }

            REGION
            id:top
            width:50%

            NOTE This is a single-line comment

            NOTE
            Multi-line comment block
            that should be completely removed.

            intro-cue
            00:00:01.000 --> 00:00:03.500 align:start position:0% line:90%
            <v Alice><c.yellow><b>Welcome</b></c> &amp; enjoy &lt;3!</v>

            cue-2
            00:00:04.000 --> 00:00:06.200 vertical:rl
            <i>Testing</i> <00:00:05.000>inline&nbsp;tags.
        """.trimIndent()

        val expected = """
            1
            00:00:01,000 --> 00:00:03,500
            Welcome & enjoy <3!

            2
            00:00:04,000 --> 00:00:06,200
            Testing inline tags.
        """.trimIndent()

        assertEquals(expected, SubtitleConverter.convertVttToSrt(vtt))
    }

    @Test
    fun convertVttToSrt_preservesMultilineCuesAndSequentialNumbering() {
        val vtt = "WEBVTT\r\n\r\n" +
            "10\r\n" +
            "00:10.000 --> 00:13.000\r\n" +
            "First line of dialogue.\r\n" +
            "Second line of dialogue.\r\n\r\n" +
            "20\r\n" +
            "00:14.000 --> 00:15.000\r\n" +
            "<c></c>\r\n\r\n" +
            "30\r\n" +
            "00:16.000 --> 00:18.500\r\n" +
            "- Speaker A\r\n" +
            "- Speaker B\r\n"

        val expected = """
            1
            00:00:10,000 --> 00:00:13,000
            First line of dialogue.
            Second line of dialogue.

            2
            00:00:16,000 --> 00:00:18,500
            - Speaker A
            - Speaker B
        """.trimIndent()

        assertEquals(expected, SubtitleConverter.convertVttToSrt(vtt))
    }

    @Test
    fun convertVttToSrt_handlesEmptyHeaderOnlyAndMalformedInputGracefully() {
        assertEquals("", SubtitleConverter.convertVttToSrt(""))
        assertEquals("", SubtitleConverter.convertVttToSrt("   \n\r\n\t  "))
        assertEquals("", SubtitleConverter.convertVttToSrt("WEBVTT\n\nNOTE only comments"))
        assertEquals(
            "",
            SubtitleConverter.convertVttToSrt("WEBVTT\n\nnot-a-timestamp --> also-bad\nText")
        )
        assertEquals(
            "",
            SubtitleConverter.convertVttToSrt("random garbage without any cues")
        )
    }

    @Test
    fun helperUtilities_resolveSrtFileNameMimeAndLanguageBadges() {
        assertEquals("movie.en.srt", SubtitleConverter.toSrtFileName("movie.en.vtt"))
        assertEquals("movie.srt", SubtitleConverter.toSrtFileName("movie.webvtt"))
        assertEquals("already.srt", SubtitleConverter.toSrtFileName("already.srt"))
        assertEquals("subs.srt", SubtitleConverter.toSrtFileName("subs"))

        assertTrue(SubtitleConverter.isSubtitleMimeType("text/vtt"))
        assertTrue(SubtitleConverter.isSubtitleMimeType("text/vtt; charset=utf-8"))
        assertTrue(SubtitleConverter.isSubtitleMimeType("application/x-subrip"))
        assertTrue(SubtitleConverter.isSubtitleMimeType("text/srt"))
        assertFalse(SubtitleConverter.isSubtitleMimeType("video/mp4"))

        assertTrue(SubtitleConverter.isVttSubtitle("https://cdn.example.com/captions.vtt?token=1"))
        assertTrue(SubtitleConverter.isVttSubtitle("https://cdn.example.com/sub", "text/vtt; charset=utf-8"))
        assertFalse(SubtitleConverter.isVttSubtitle("https://cdn.example.com/captions.srt", "application/x-subrip"))

        assertEquals("EN", SubtitleConverter.extractLanguageBadge(language = "eng"))
        assertEquals("ID", SubtitleConverter.extractLanguageBadge(language = "id"))
        assertEquals("ZH-CN", SubtitleConverter.extractLanguageBadge(language = "zh-cn"))
        assertEquals("EN", SubtitleConverter.extractLanguageBadge(fileName = "episode01.en.vtt"))
        assertEquals("JA", SubtitleConverter.extractLanguageBadge(url = "https://cdn.example.com/sub?lang=ja"))
        assertNull(SubtitleConverter.extractLanguageBadge(fileName = "subtitles.vtt"))
    }

    @Test
    fun mediaSnifferAndHlsParser_detectSubtitleUrlsMimeTypesAndHlsSubtitleRenditions() {
        val vttByUrl = MediaSniffer.inspect(
            url = "https://cdn.example.com/subs/movie.en.vtt?sig=abc",
            cookie = null,
            referer = "https://example.com/watch",
            userAgent = "SDM/1.1"
        )
        assertNotNull(vttByUrl)
        assertEquals(MediaCategory.SUBTITLE, vttByUrl!!.category)
        assertEquals("vtt", vttByUrl.extension)
        assertEquals("EN", vttByUrl.languageLabel)
        assertTrue(vttByUrl.isSubtitle)

        val srtByUrl = MediaSniffer.inspect(
            url = "https://cdn.example.com/subs/movie.id.srt",
            cookie = null,
            referer = null,
            userAgent = "SDM/1.1"
        )
        assertNotNull(srtByUrl)
        assertEquals(MediaCategory.SUBTITLE, srtByUrl!!.category)
        assertEquals("srt", srtByUrl.extension)
        assertEquals("ID", srtByUrl.languageLabel)

        val vttByMime = MediaSniffer.inspect(
            url = "https://cdn.example.com/api/captions?id=42",
            cookie = null,
            referer = null,
            userAgent = "SDM/1.1",
            mimeType = "text/vtt; charset=utf-8"
        )
        assertNotNull(vttByMime)
        assertEquals(MediaCategory.SUBTITLE, vttByMime!!.category)
        assertEquals("vtt", vttByMime.extension)

        val srtByMime = MediaSniffer.inspect(
            url = "https://cdn.example.com/api/captions?id=43",
            cookie = null,
            referer = null,
            userAgent = "SDM/1.1",
            mimeType = "application/x-subrip"
        )
        assertNotNull(srtByMime)
        assertEquals(MediaCategory.SUBTITLE, srtByMime!!.category)
        assertEquals("srt", srtByMime.extension)

        val hlsParser = HlsPlaylistParser(OkHttpClient())
        val masterUrl = "https://stream.example.com/vod/master.m3u8".toHttpUrl()
        val masterM3u8 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="sub/en.vtt"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Bahasa Indonesia",LANGUAGE="id",DEFAULT=NO,URI="sub/id.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,SUBTITLES="subs"
            video/720p.m3u8
        """.trimIndent()
        val parsed = hlsParser.parsePlaylist(masterUrl, masterM3u8)
        assertTrue(parsed is HlsInspectionResult.MasterPlaylist)
        val subs = (parsed as HlsInspectionResult.MasterPlaylist).subtitleRenditions
        assertEquals(2, subs.size)
        assertEquals("https://stream.example.com/vod/sub/en.vtt", subs[0].uri)
        assertEquals("en", subs[0].language)
        assertEquals("https://stream.example.com/vod/sub/id.m3u8", subs[1].uri)
        assertEquals("id", subs[1].language)
    }
}
