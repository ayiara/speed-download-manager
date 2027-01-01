package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YtDlpSubtitleParserTest {

    @Test
    fun parseVideo_prioritizesSrtOverVttOverTtml() {
        val json = """
            {
              "id": "abc123",
              "title": "Demo Lecture",
              "webpage_url": "https://example.com/watch?v=abc123",
              "formats": [
                {"format_id": "18", "url": "https://cdn.example.com/video.mp4", "ext": "mp4", "vcodec": "avc1", "acodec": "mp4a"}
              ],
              "subtitles": {
                "en": [
                  {"ext": "json3", "url": "https://cdn.example.com/en.json3", "name": "English"},
                  {"ext": "ttml", "url": "https://cdn.example.com/en.ttml", "name": "English"},
                  {"ext": "vtt", "url": "https://cdn.example.com/en.vtt", "name": "English"},
                  {"ext": "srt", "url": "https://cdn.example.com/en.srt", "name": "English"}
                ],
                "id": [
                  {"ext": "ttml", "url": "https://cdn.example.com/id.ttml", "name": "Indonesian"},
                  {"ext": "vtt", "url": "https://cdn.example.com/id.vtt", "name": "Indonesian"}
                ],
                "ja": [
                  {"ext": "ttml", "url": "https://cdn.example.com/ja.ttml"}
                ]
              }
            }
        """.trimIndent()

        val video = YtDlpJsonParser.parseVideo(json)
        assertEquals(3, video.subtitles.size)

        val en = video.subtitles[0]
        assertEquals("en", en.languageCode)
        assertEquals("English", en.languageName)
        assertEquals("srt", en.ext)
        assertEquals("https://cdn.example.com/en.srt", en.url)

        val id = video.subtitles[1]
        assertEquals("id", id.languageCode)
        assertEquals("Indonesian", id.languageName)
        assertEquals("vtt", id.ext)
        assertEquals("https://cdn.example.com/id.vtt", id.url)

        val ja = video.subtitles[2]
        assertEquals("ja", ja.languageCode)
        assertEquals("ttml", ja.ext)
        assertEquals("https://cdn.example.com/ja.ttml", ja.url)
    }

    @Test
    fun parseVideo_rejectsNonHttpUrlsAndLiveChat() {
        val json = """
            {
              "id": "sec1",
              "title": "Security Check",
              "formats": [
                {"format_id": "18", "url": "https://cdn.example.com/v.mp4", "ext": "mp4", "vcodec": "avc1", "acodec": "mp4a"}
              ],
              "subtitles": {
                "live_chat": [
                  {"ext": "srt", "url": "https://cdn.example.com/chat.srt"}
                ],
                "en": [
                  {"ext": "srt", "url": "file:///etc/passwd"},
                  {"ext": "vtt", "url": "javascript:alert(1)"},
                  {"ext": "vtt", "url": "data:text/vtt;base64,V0VCVlRU"},
                  {"ext": "vtt", "url": "blob:https://example.com/1234"}
                ],
                "fr": [
                  {"ext": "vtt", "url": "http://cdn.example.com/fr.vtt", "name": "French"}
                ]
              }
            }
        """.trimIndent()

        val video = YtDlpJsonParser.parseVideo(json)
        assertEquals(1, video.subtitles.size)
        assertEquals("fr", video.subtitles[0].languageCode)
        assertEquals("http://cdn.example.com/fr.vtt", video.subtitles[0].url)
    }

    @Test
    fun parseVideo_deduplicatesNormalizedLanguagesKeepingHigherPriorityFormat() {
        val json = """
            {
              "id": "dedup1",
              "title": "Dedup Check",
              "formats": [
                {"format_id": "18", "url": "https://cdn.example.com/v.mp4", "ext": "mp4", "vcodec": "avc1", "acodec": "mp4a"}
              ],
              "subtitles": {
                "en_US": [
                  {"ext": "vtt", "url": "https://cdn.example.com/en_us.vtt", "name": "English (US)"}
                ],
                "en-us": [
                  {"ext": "srt", "url": "https://cdn.example.com/en_us.srt", "name": "English (US)"}
                ]
              }
            }
        """.trimIndent()

        val video = YtDlpJsonParser.parseVideo(json)
        assertEquals(1, video.subtitles.size)
        assertEquals("srt", video.subtitles[0].ext)
        assertEquals("https://cdn.example.com/en_us.srt", video.subtitles[0].url)
    }

    @Test
    fun parseVideo_capsSubtitleTrackCount() {
        val subEntries = (1..25).joinToString(",") { idx ->
            val code = "l$idx"
            """"$code": [{"ext": "vtt", "url": "https://cdn.example.com/$code.vtt"}]"""
        }
        val json = """
            {
              "id": "cap1",
              "title": "Many Subs",
              "formats": [
                {"format_id": "18", "url": "https://cdn.example.com/v.mp4", "ext": "mp4", "vcodec": "avc1", "acodec": "mp4a"}
              ],
              "subtitles": { $subEntries }
            }
        """.trimIndent()

        val video = YtDlpJsonParser.parseVideo(json)
        assertEquals(YtDlpJsonParser.MAX_SUBTITLE_TRACKS, video.subtitles.size)
    }

    @Test
    fun buildSubtitleFileName_sanitizesTitleStripsVideoExtAndAppendsLangSrt() {
        assertEquals(
            "My_Awesome_Video.en.srt",
            YtDlpJsonParser.buildSubtitleFileName("My:Awesome/Video.mp4", "en")
        )
        assertEquals(
            "Lecture 01.id.srt",
            YtDlpJsonParser.buildSubtitleFileName("Lecture 01.mkv", "ID")
        )
        assertEquals(
            "Clip.en-us.srt",
            YtDlpJsonParser.buildSubtitleFileName("Clip.webm", "en_US")
        )
        assertEquals(
            "video.sub.srt",
            YtDlpJsonParser.buildSubtitleFileName("   ", "!!!")
        )
        val longTitle = "A".repeat(120) + ".mp4"
        val built = YtDlpJsonParser.buildSubtitleFileName(longTitle, "ja")
        assertTrue(built.endsWith(".ja.srt"))
        assertTrue(built.length <= 90)
    }
}
