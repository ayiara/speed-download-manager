package com.sdm.speeddownloadmanager.engine.extractor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PairedStreamTaskDescriptorTest {

    @Test
    fun pairedDescriptor_encodesAndDecodesCleanly() {
        val paired = PairedStreamTaskDescriptor.Paired(
            audioUrl = "https://cdn.example/audio.m4a?sig=abc&exp=123",
            videoMimeType = "video/avc",
            audioMimeType = "audio/mp4a-latm",
            videoExpectedBytes = 50_000_000L,
            audioExpectedBytes = 4_000_000L,
            audioHeaders = mapOf(
                "Referer" to "https://www.youtube.com/",
                "User-Agent" to "SDM-Test/1.0"
            )
        )
        val encoded = paired.encode()
        assertEquals(paired, PairedStreamTaskDescriptor.decode(encoded))
    }

    @Test
    fun lazyPlaylistExtractDescriptor_encodesAndDecodesCleanly() {
        val lazyItem = PairedStreamTaskDescriptor.LazyPlaylistExtract(
            pageUrl = "https://www.youtube.com/watch?v=v1",
            preset = MediaQualityPreset.UP_TO_1080P,
            headers = mapOf("User-Agent" to "SDM-Test", "Cookie" to "SID=1")
        )
        val encoded = lazyItem.encode()
        assertEquals(lazyItem, PairedStreamTaskDescriptor.decode(encoded))
    }

    @Test
    fun invalidOrUnrelatedPayloads_returnNull() {
        assertNull(PairedStreamTaskDescriptor.decode(null))
        assertNull(PairedStreamTaskDescriptor.decode(""))
        assertNull(PairedStreamTaskDescriptor.decode("dash:v=1&a=2"))
        assertNull(PairedStreamTaskDescriptor.decode("paired:{not-json"))
    }
}
