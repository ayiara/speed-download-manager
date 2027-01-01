package com.sdm.speeddownloadmanager.browser

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BrowserVideoHitTestParserTest {

    @Test
    fun parseJsVideoUrl_extractsValidHttpsMp4AndM3u8() {
        val mp4Raw = "\"https://cdn.example.com/media/sample_1080p.mp4?token=abc\\u0026exp=123\""
        assertEquals(
            "https://cdn.example.com/media/sample_1080p.mp4?token=abc&exp=123",
            BrowserVideoHitTestParser.parseJsVideoUrl(mp4Raw)
        )

        val m3u8Raw = "\"https:\\/\\/stream.example.org\\/live\\/master.m3u8\""
        assertEquals(
            "https://stream.example.org/live/master.m3u8",
            BrowserVideoHitTestParser.parseJsVideoUrl(m3u8Raw)
        )

        val httpRaw = "\"http://media.example.net/clip.webm\""
        assertEquals(
            "http://media.example.net/clip.webm",
            BrowserVideoHitTestParser.parseJsVideoUrl(httpRaw)
        )
    }

    @Test
    fun parseJsVideoUrl_rejectsBlobDataNullEmptyAndNonHttp() {
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl(null))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl(""))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("   "))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("null"))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("undefined"))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("\"\""))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("\"blob:https://example.com/550e8400-e29b\""))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("\"data:video/mp4;base64,AAAA\""))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("\"javascript:alert(1)\""))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("\"file:///sdcard/video.mp4\""))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("\"/relative/path/video.mp4\""))
        assertNull(BrowserVideoHitTestParser.parseJsVideoUrl("\"https:///missing-host.mp4\""))
    }

    @Test
    fun toCssPixels_andBuildHitTestScript_handleDensityAndEdgeValues() {
        assertEquals(120f, BrowserVideoHitTestParser.toCssPixels(360f, 3f), 0.01f)
        assertEquals(0f, BrowserVideoHitTestParser.toCssPixels(-10f, 2f), 0.01f)
        assertEquals(50f, BrowserVideoHitTestParser.toCssPixels(50f, 0f), 0.01f)
        assertEquals(0f, BrowserVideoHitTestParser.toCssPixels(Float.NaN, 2f), 0.01f)

        val script = BrowserVideoHitTestParser.buildHitTestScript(120.5f, 240.25f)
        assertTrue(script.contains("document.elementFromPoint(120.50,240.25)"))
        assertTrue(script.contains("closest('video')"))
        assertTrue(script.contains("currentSrc"))
        assertTrue(script.contains("querySelector('source')"))
    }
}
