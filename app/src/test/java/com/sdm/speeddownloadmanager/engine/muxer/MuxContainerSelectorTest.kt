package com.sdm.speeddownloadmanager.engine.muxer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MuxContainerSelectorTest {

    @Test
    fun selectContainerFormat_h264AndAac_returnsMp4AcrossApiLevels() {
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/mp4a-latm", apiLevel = 21)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/mp4a-latm", apiLevel = 26)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/mp4a-latm", apiLevel = 29)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/mp4a-latm", apiLevel = 35)
        )
    }

    @Test
    fun selectContainerFormat_hevcAndAac_requiresApi24ForMp4() {
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/hevc", "audio/mp4a-latm", apiLevel = 23)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/hevc", "audio/mp4a-latm", apiLevel = 24)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/hevc", "audio/mp4a-latm", apiLevel = 29)
        )
    }

    @Test
    fun selectContainerFormat_av1WithAacOrOpus_requiresApi29ForMp4() {
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/av01", "audio/mp4a-latm", apiLevel = 28)
        )
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/av01", "audio/opus", apiLevel = 28)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/av01", "audio/mp4a-latm", apiLevel = 29)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/av01", "audio/opus", apiLevel = 29)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/av01", "audio/opus", apiLevel = 35)
        )
    }

    @Test
    fun selectContainerFormat_h264WithOpusOrMpegAudio_respectsApiLevelBounds() {
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/opus", apiLevel = 28)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/opus", apiLevel = 29)
        )
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/mpeg", apiLevel = 25)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/mpeg", apiLevel = 26)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/mpeg", apiLevel = 29)
        )
    }

    @Test
    fun selectContainerFormat_vp8AndVp9WithOpusOrVorbis_returnsWebm() {
        assertEquals(
            MuxContainer.WEBM,
            NativeMp4Muxer.selectContainerFormat("video/x-vnd.on2.vp9", "audio/opus", apiLevel = 21)
        )
        assertEquals(
            MuxContainer.WEBM,
            NativeMp4Muxer.selectContainerFormat("video/x-vnd.on2.vp9", "audio/opus", apiLevel = 29)
        )
        assertEquals(
            MuxContainer.WEBM,
            NativeMp4Muxer.selectContainerFormat("video/x-vnd.on2.vp9", "audio/vorbis", apiLevel = 29)
        )
        assertEquals(
            MuxContainer.WEBM,
            NativeMp4Muxer.selectContainerFormat("video/x-vnd.on2.vp8", "audio/opus", apiLevel = 29)
        )
        assertEquals(
            MuxContainer.WEBM,
            NativeMp4Muxer.selectContainerFormat("video/x-vnd.on2.vp8", "audio/vorbis", apiLevel = 21)
        )
    }

    @Test
    fun selectContainerFormat_incompatiblePairs_returnsNull() {
        // VP9/VP8 video paired with MP4-only audio
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/x-vnd.on2.vp9", "audio/mp4a-latm", apiLevel = 34)
        )
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/x-vnd.on2.vp8", "audio/mp4a-latm", apiLevel = 34)
        )
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/x-vnd.on2.vp9", "audio/mpeg", apiLevel = 34)
        )

        // MP4 video paired with WebM-only audio
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/avc", "audio/vorbis", apiLevel = 34)
        )
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/hevc", "audio/vorbis", apiLevel = 34)
        )
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/av01", "audio/vorbis", apiLevel = 34)
        )

        // Empty or unknown MIME types
        assertNull(
            NativeMp4Muxer.selectContainerFormat("", "audio/mp4a-latm", apiLevel = 34)
        )
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/avc", "   ", apiLevel = 34)
        )
        assertNull(
            NativeMp4Muxer.selectContainerFormat("video/unknown", "audio/mp4a-latm", apiLevel = 34)
        )
    }

    @Test
    fun selectContainerFormat_normalizesWhitespaceAndCase() {
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectContainerFormat("  VIDEO/AVC ", " Audio/MP4A-LATM ", apiLevel = 29)
        )
        assertEquals(
            MuxContainer.WEBM,
            NativeMp4Muxer.selectContainerFormat("VIDEO/X-VND.ON2.VP9", "AUDIO/OPUS", apiLevel = 29)
        )
    }

    @Test
    fun selectSingleTrackContainerFormat_handlesDashAudioAndWebmTracks() {
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectSingleTrackContainerFormat("audio/mp4a-latm", apiLevel = 29)
        )
        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.selectSingleTrackContainerFormat("audio/opus", apiLevel = 29, preferWebm = false)
        )
        assertEquals(
            MuxContainer.WEBM,
            NativeMp4Muxer.selectSingleTrackContainerFormat("audio/opus", apiLevel = 29, preferWebm = true)
        )
        assertEquals(
            MuxContainer.WEBM,
            NativeMp4Muxer.selectSingleTrackContainerFormat("audio/opus", apiLevel = 28)
        )
        assertEquals(
            MuxContainer.WEBM,
            NativeMp4Muxer.selectSingleTrackContainerFormat("audio/vorbis", apiLevel = 29)
        )
        assertNull(
            NativeMp4Muxer.selectSingleTrackContainerFormat("audio/flac", apiLevel = 29)
        )
    }

    @Test
    fun resolveOutputFileName_sanitizesAndAppliesContainerExtension() {
        assertEquals(
            "My_Video_1080p.mp4",
            PairedStreamDownloadCoordinator.resolveOutputFileName("My:Video/1080p.mp4", "mp4")
        )
        assertEquals(
            "Sample_Clip.webm",
            PairedStreamDownloadCoordinator.resolveOutputFileName("Sample_Clip.mp4", "webm")
        )
        assertEquals(
            "video.mp4",
            PairedStreamDownloadCoordinator.resolveOutputFileName("   ", "mp4")
        )
    }
}
