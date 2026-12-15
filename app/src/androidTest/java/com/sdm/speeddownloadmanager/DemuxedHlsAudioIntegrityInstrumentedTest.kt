package com.sdm.speeddownloadmanager

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.engine.hls.HlsLocalSegment
import com.sdm.speeddownloadmanager.engine.hls.HlsSegmentMuxer
import com.sdm.speeddownloadmanager.engine.media.FastStreamRemuxer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class DemuxedHlsAudioIntegrityInstrumentedTest {

    private lateinit var appContext: Context
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        testRootDir = File(appContext.cacheDir, "sdm_demux_audio_inst_${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        runCatching { testRootDir.deleteRecursively() }
    }

    @Test
    fun demuxedHls_videoMp4WithMultiSegmentId3PrefixedAdtsAacAudio_producesSyncedPlayableMp4WithSound() = runBlocking {
        val taskDir = File(testRootDir, "hls_adts_aac").apply { mkdirs() }
        val videoSeg = File(taskDir, "seg_000000.m4s")
        val audioSeg0 = File(taskDir, "aud_seg_000000.aac")
        val audioSeg1 = File(taskDir, "aud_seg_000001.aac")

        generateValidH264Mp4(videoSeg, frameCount = 24)
        val rawAacFrames = encodeRawAacFrames(durationMs = 1_200)
        assertTrue("Encoder must produce real AAC frames", rawAacFrames.size >= 8)

        val split = rawAacFrames.size / 2
        val id3Tag0 = buildHlsId3TimestampTag(pts90k = 0L)
        val id3Tag1 = buildHlsId3TimestampTag(pts90k = 54_000L) // ~600ms

        audioSeg0.writeBytes(id3Tag0 + wrapAacFramesAsAdts(rawAacFrames.subList(0, split)))
        audioSeg1.writeBytes(id3Tag1 + wrapAacFramesAsAdts(rawAacFrames.subList(split, rawAacFrames.size)))

        val muxer = HlsSegmentMuxer(appContext)
        val result = muxer.mergeAndRemux(
            taskDir = taskDir,
            initSegmentFile = null,
            videoSegments = listOf(HlsLocalSegment(videoSeg, durationSeconds = 1.6)),
            audioInitSegmentFile = null,
            audioSegments = listOf(
                HlsLocalSegment(audioSeg0, durationSeconds = 0.6),
                HlsLocalSegment(audioSeg1, durationSeconds = 0.6)
            )
        )

        assertEquals("mp4", result.fileExtension)
        assertTrue("Output MP4 must exist", result.outputFile.exists() && result.outputFile.length() > 0L)
        assertMp4HasSyncedVideoAndAudio(result.outputFile, minAudioSamples = split)
    }

    @Test
    fun demuxedHls_videoMp4WithAudioOnlyMpegTsSegments_producesSyncedPlayableMp4WithSound() = runBlocking {
        val taskDir = File(testRootDir, "hls_ts_audio").apply { mkdirs() }
        val videoSeg = File(taskDir, "seg_000000.m4s")
        val audioTs0 = File(taskDir, "aud_seg_000000.ts")
        val audioTs1 = File(taskDir, "aud_seg_000001.ts")

        generateValidH264Mp4(videoSeg, frameCount = 24)
        val rawAacFrames = encodeRawAacFrames(durationMs = 1_200)
        assertTrue("Encoder must produce real AAC frames", rawAacFrames.size >= 8)

        val split = rawAacFrames.size / 2
        // Start MPEG-TS audio PTS at 126_000 (1.4 seconds, standard FFmpeg MPEG-TS offset)
        // to verify timeline normalization aligns audio back near 0 us with video!
        val frameDuration90k = (1024L * 90_000L) / AUDIO_SAMPLE_RATE
        audioTs0.writeBytes(
            buildAudioOnlyMpegTs(
                rawAacFrames = rawAacFrames.subList(0, split),
                initialPts90k = 126_000L,
                frameDuration90k = frameDuration90k
            )
        )
        audioTs1.writeBytes(
            buildAudioOnlyMpegTs(
                rawAacFrames = rawAacFrames.subList(split, rawAacFrames.size),
                initialPts90k = 126_000L + (split * frameDuration90k),
                frameDuration90k = frameDuration90k
            )
        )

        val muxer = HlsSegmentMuxer(appContext)
        val result = muxer.mergeAndRemux(
            taskDir = taskDir,
            initSegmentFile = null,
            videoSegments = listOf(HlsLocalSegment(videoSeg, durationSeconds = 1.6)),
            audioInitSegmentFile = null,
            audioSegments = listOf(
                HlsLocalSegment(audioTs0, durationSeconds = 0.6),
                HlsLocalSegment(audioTs1, durationSeconds = 0.6)
            )
        )

        assertEquals("mp4", result.fileExtension)
        assertTrue("Output MP4 must exist", result.outputFile.exists() && result.outputFile.length() > 0L)
        assertMp4HasSyncedVideoAndAudio(result.outputFile, minAudioSamples = split)
    }

    @Test
    fun demuxedHls_shiftedAudioPtsRealignsToZeroAndVerifierRejectsMutedMp4() = runBlocking {
        val taskDir = File(testRootDir, "hls_shifted_pts").apply { mkdirs() }
        val videoSeg = File(taskDir, "seg_000000.m4s")
        val audioSeg = File(taskDir, "aud_seg_000000.m4s")

        generateValidH264Mp4(videoSeg, frameCount = 20)
        // Generate valid AAC MP4 whose timestamps start at +60 seconds to test cross-track re-anchoring
        generateValidAacMp4(audioSeg, durationMs = 1_000, initialPtsOffsetUs = 60_000_000L)

        // 1. Verify FastStreamRemuxer.verifyRemuxedOutput rejects a video-only MP4 when audio is expected
        var rejectedMuted = false
        try {
            FastStreamRemuxer.verifyRemuxedOutput(
                outputFile = videoSeg,
                expectVideo = true,
                expectAudio = true
            )
        } catch (_: IOException) {
            rejectedMuted = true
        }
        assertTrue("verifyRemuxedOutput MUST reject muted video-only MP4 when expectAudio=true", rejectedMuted)

        // 2. Verify HlsSegmentMuxer remuxes video + 60s-shifted audio and realigns both near 0 us
        val muxer = HlsSegmentMuxer(appContext)
        val result = muxer.mergeAndRemux(
            taskDir = taskDir,
            initSegmentFile = null,
            videoSegments = listOf(HlsLocalSegment(videoSeg, durationSeconds = 1.3)),
            audioInitSegmentFile = null,
            audioSegments = listOf(HlsLocalSegment(audioSeg, durationSeconds = 1.0))
        )

        assertMp4HasSyncedVideoAndAudio(result.outputFile, minAudioSamples = 10)
    }

    private fun assertMp4HasSyncedVideoAndAudio(mp4File: File, minAudioSamples: Int) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(mp4File.absolutePath)
            var videoTrack = -1
            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoTrack < 0) videoTrack = i
                if (mime.startsWith("audio/") && audioTrack < 0) audioTrack = i
            }

            assertTrue("Final MP4 must contain a video/* track", videoTrack >= 0)
            assertTrue("Final MP4 must contain an audio/* track", audioTrack >= 0)

            val audioFmt = extractor.getTrackFormat(audioTrack)
            val audioMime = audioFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            if (audioMime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true)) {
                val isAdts = audioFmt.containsKey(MediaFormat.KEY_IS_ADTS) &&
                    runCatching { audioFmt.getInteger(MediaFormat.KEY_IS_ADTS) != 0 }.getOrDefault(false)
                assertFalse("MP4 AAC track must NOT have KEY_IS_ADTS=1", isAdts)
                val csd0 = audioFmt.getByteBuffer("csd-0")
                assertTrue("MP4 AAC track must contain valid >=2-byte csd-0", csd0 != null && csd0.remaining() >= 2)
            }

            // Read video frames
            extractor.selectTrack(videoTrack)
            val buf = ByteBuffer.allocateDirect(256 * 1024)
            var videoCount = 0
            var firstVideoPtsUs = -1L
            while (true) {
                if (extractor.sampleTrackIndex != videoTrack) break
                val pts = extractor.sampleTime
                buf.clear()
                val size = extractor.readSampleData(buf, 0)
                if (size <= 0) break
                if (firstVideoPtsUs < 0L && pts >= 0L) firstVideoPtsUs = pts
                videoCount++
                if (!extractor.advance()) break
            }
            extractor.unselectTrack(videoTrack)

            // Read audio samples
            extractor.selectTrack(audioTrack)
            extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var audioCount = 0
            var firstAudioPtsUs = -1L
            var lastAudioPtsUs = -1L
            while (true) {
                if (extractor.sampleTrackIndex != audioTrack) break
                val pts = extractor.sampleTime
                buf.clear()
                val size = extractor.readSampleData(buf, 0)
                if (size <= 0) break
                if (pts >= 0L) {
                    if (firstAudioPtsUs < 0L) firstAudioPtsUs = pts
                    lastAudioPtsUs = pts
                }
                audioCount++
                if (!extractor.advance()) break
            }

            assertTrue("Expected readable video frames (got $videoCount)", videoCount > 0)
            assertTrue(
                "Expected at least $minAudioSamples readable audio samples (got $audioCount)",
                audioCount >= minAudioSamples
            )
            assertTrue("Expected non-zero audio timeline span (first=$firstAudioPtsUs, last=$lastAudioPtsUs)", lastAudioPtsUs > firstAudioPtsUs)
            assertTrue(
                "Video start PTS must be near 0 us (got $firstVideoPtsUs)",
                firstVideoPtsUs in 0L..500_000L
            )
            assertTrue(
                "Audio start PTS must be near 0 us (got $firstAudioPtsUs)",
                firstAudioPtsUs in 0L..500_000L
            )
            assertTrue(
                "Audio and video start PTS must be aligned (video=$firstVideoPtsUs, audio=$firstAudioPtsUs)",
                abs(firstAudioPtsUs - firstVideoPtsUs) <= 500_000L
            )
        } finally {
            extractor.release()
        }
    }

    private fun generateValidH264Mp4(outputFile: File, frameCount: Int) {
        val width = 160
        val height = 128
        val fps = 15
        val frameDurationUs = 1_000_000L / fps

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 200_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerTrack = -1
        var muxerStarted = false

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val frameData = ByteArray((width * height * 3) / 2) { 0x40 }
            var submitted = 0
            var eosSent = false
            var outputDone = false

            while (!outputDone) {
                if (!eosSent) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        if (submitted < frameCount) {
                            inBuf.put(frameData)
                            codec.queueInputBuffer(inIdx, 0, frameData.size, submitted * frameDurationUs, 0)
                            submitted++
                        } else {
                            codec.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                submitted * frameDurationUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            eosSent = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        muxerTrack = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            bufferInfo.size > 0 && muxerStarted
                        ) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(muxerTrack, outBuf, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun generateValidAacMp4(
        outputFile: File,
        durationMs: Int,
        initialPtsOffsetUs: Long = 0L
    ) {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            AUDIO_SAMPLE_RATE,
            AUDIO_CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerTrack = -1
        var muxerStarted = false

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val totalSamplesTarget = (AUDIO_SAMPLE_RATE * durationMs) / 1_000
            var totalSamplesSent = 0
            var eosSent = false
            var outputDone = false
            val pcmChunk = buildSinePcmChunk(sampleCount = 1024)

            while (!outputDone) {
                if (!eosSent) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        val ptsUs = initialPtsOffsetUs + ((totalSamplesSent * 1_000_000L) / AUDIO_SAMPLE_RATE)
                        if (totalSamplesSent < totalSamplesTarget) {
                            val toCopy = minOf(inBuf.capacity(), pcmChunk.size)
                            inBuf.put(pcmChunk, 0, toCopy)
                            codec.queueInputBuffer(inIdx, 0, toCopy, ptsUs, 0)
                            totalSamplesSent += toCopy / (AUDIO_CHANNELS * 2)
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosSent = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        muxerTrack = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            bufferInfo.size > 0 && muxerStarted
                        ) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(muxerTrack, outBuf, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun encodeRawAacFrames(durationMs: Int): List<ByteArray> {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            AUDIO_SAMPLE_RATE,
            AUDIO_CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val frames = mutableListOf<ByteArray>()
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val totalSamplesTarget = (AUDIO_SAMPLE_RATE * durationMs) / 1_000
            var totalSamplesSent = 0
            var eosSent = false
            var outputDone = false
            val pcmChunk = buildSinePcmChunk(sampleCount = 1024)

            while (!outputDone) {
                if (!eosSent) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        val ptsUs = (totalSamplesSent * 1_000_000L) / AUDIO_SAMPLE_RATE
                        if (totalSamplesSent < totalSamplesTarget) {
                            val toCopy = minOf(inBuf.capacity(), pcmChunk.size)
                            inBuf.put(pcmChunk, 0, toCopy)
                            codec.queueInputBuffer(inIdx, 0, toCopy, ptsUs, 0)
                            totalSamplesSent += toCopy / (AUDIO_CHANNELS * 2)
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosSent = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)!!
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0) {
                        val frame = ByteArray(bufferInfo.size)
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        outBuf.get(frame)
                        frames.add(frame)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
        return frames
    }

    private fun buildSinePcmChunk(sampleCount: Int): ByteArray {
        val bytes = ByteArray(sampleCount * AUDIO_CHANNELS * 2)
        for (i in 0 until sampleCount) {
            val v = (sin(2.0 * Math.PI * 440.0 * i / AUDIO_SAMPLE_RATE) * 12_000.0).toInt().toShort()
            val idx = i * 2
            bytes[idx] = (v.toInt() and 0xFF).toByte()
            bytes[idx + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    private fun wrapAacFramesAsAdts(rawFrames: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for (frame in rawFrames) {
            out.write(buildAdtsHeader(frame.size))
            out.write(frame)
        }
        return out.toByteArray()
    }

    private fun buildAdtsHeader(rawPayloadLength: Int): ByteArray {
        val frameLength = 7 + rawPayloadLength
        val profile = 1 // AAC-LC (AOT=2 -> profile=1)
        val freqIdx = 4 // 44100 Hz
        val chanCfg = AUDIO_CHANNELS
        return byteArrayOf(
            0xFF.toByte(),
            0xF1.toByte(),
            ((profile shl 6) or (freqIdx shl 2) or (chanCfg shr 2)).toByte(),
            (((chanCfg and 0x03) shl 6) or ((frameLength shr 11) and 0x03)).toByte(),
            ((frameLength shr 3) and 0xFF).toByte(),
            (((frameLength and 0x07) shl 5) or 0x1F).toByte(),
            0xFC.toByte()
        )
    }

    /**
     * Builds an RFC 8216 Section 3.4 HLS ID3v2 PRIV tag carrying `com.apple.streaming.transportStreamTimestamp`.
     */
    private fun buildHlsId3TimestampTag(pts90k: Long): ByteArray {
        val owner = "com.apple.streaming.transportStreamTimestamp".toByteArray(Charsets.US_ASCII)
        val tsBytes = ByteBuffer.allocate(8).putLong(pts90k and 0x1_FFFF_FFFFL).array()
        val privPayload = owner + byteArrayOf(0) + tsBytes
        val frameSize = privPayload.size
        val privFrame = ByteArrayOutputStream().apply {
            write("PRIV".toByteArray(Charsets.US_ASCII))
            write((frameSize shr 21) and 0x7F)
            write((frameSize shr 14) and 0x7F)
            write((frameSize shr 7) and 0x7F)
            write(frameSize and 0x7F)
            write(0)
            write(0)
            write(privPayload)
        }.toByteArray()

        val tagSize = privFrame.size
        val id3Header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            4, 0, // ID3v2.4
            0,    // flags
            ((tagSize shr 21) and 0x7F).toByte(),
            ((tagSize shr 14) and 0x7F).toByte(),
            ((tagSize shr 7) and 0x7F).toByte(),
            (tagSize and 0x7F).toByte()
        )
        return id3Header + privFrame
    }

    /**
     * Builds a standards-compliant 188-byte-packet audio-only MPEG-TS segment containing PAT, PMT
     * (declaring stream_type 0x0F ADTS AAC on PID 0x0101), and PES packets carrying ADTS AAC frames.
     */
    private fun buildAudioOnlyMpegTs(
        rawAacFrames: List<ByteArray>,
        initialPts90k: Long,
        frameDuration90k: Long
    ): ByteArray {
        val tsOut = ByteArrayOutputStream()
        var audioCc = 0

        // 1. PAT (PID 0x0000): Program 1 -> PMT PID 0x1000
        val patSection = byteArrayOf(
            0x00,             // table_id = PAT
            0xB0.toByte(), 0x0D, // section_syntax_indicator=1, length=13
            0x00, 0x01,       // transport_stream_id = 1
            0xC1.toByte(),    // version=0, current_next=1
            0x00, 0x00,       // section_number=0, last_section_number=0
            0x00, 0x01,       // program_number=1
            0xF0.toByte(), 0x00 // reserved + PMT PID = 0x1000
        )
        tsOut.write(buildPsiTsPacket(pid = 0x0000, cc = 0, sectionWithoutCrc = patSection))

        // 2. PMT (PID 0x1000): PCR PID 0x0101, Audio ES stream_type=0x0F (ADTS AAC) on PID 0x0101
        val pmtSection = byteArrayOf(
            0x02,             // table_id = PMT
            0xB0.toByte(), 0x12, // section_syntax_indicator=1, length=18
            0x00, 0x01,       // program_number=1
            0xC1.toByte(),    // version=0, current_next=1
            0x00, 0x00,       // section_number=0, last_section_number=0
            0xE1.toByte(), 0x01, // PCR_PID = 0x0101
            0xF0.toByte(), 0x00, // program_info_length = 0
            0x0F,             // stream_type = 0x0F (ISO/IEC 13818-7 ADTS AAC)
            0xE1.toByte(), 0x01, // elementary_PID = 0x0101
            0xF0.toByte(), 0x00  // ES_info_length = 0
        )
        tsOut.write(buildPsiTsPacket(pid = 0x1000, cc = 0, sectionWithoutCrc = pmtSection))

        // 3. PES packets for each ADTS AAC frame on PID 0x0101
        rawAacFrames.forEachIndexed { idx, rawFrame ->
            val pts90k = initialPts90k + (idx * frameDuration90k)
            val adtsFrame = buildAdtsHeader(rawFrame.size) + rawFrame
            val pesPacket = buildAudioPesPacket(adtsFrame, pts90k)

            var offset = 0
            var firstPacket = true
            while (offset < pesPacket.size) {
                val pkt = ByteArray(188) { 0xFF.toByte() }
                val remaining = pesPacket.size - offset
                val maxPayload = 184

                pkt[0] = 0x47
                pkt[1] = ((if (firstPacket) 0x40 else 0x00) or ((0x0101 shr 8) and 0x1F)).toByte()
                pkt[2] = (0x0101 and 0xFF).toByte()

                if (remaining >= maxPayload) {
                    pkt[3] = (0x10 or (audioCc and 0x0F)).toByte()
                    System.arraycopy(pesPacket, offset, pkt, 4, maxPayload)
                    offset += maxPayload
                } else {
                    val stuffingBytes = maxPayload - remaining
                    pkt[3] = (0x30 or (audioCc and 0x0F)).toByte() // adaptation + payload
                    val adaptLen = stuffingBytes - 1
                    pkt[4] = adaptLen.toByte()
                    if (adaptLen > 0) {
                        pkt[5] = 0x00 // flags
                        for (j in 6 until (5 + adaptLen)) {
                            pkt[j] = 0xFF.toByte()
                        }
                    }
                    System.arraycopy(pesPacket, offset, pkt, 5 + adaptLen, remaining)
                    offset += remaining
                }
                audioCc = (audioCc + 1) and 0x0F
                firstPacket = false
                tsOut.write(pkt)
            }
        }

        return tsOut.toByteArray()
    }

    private fun buildPsiTsPacket(pid: Int, cc: Int, sectionWithoutCrc: ByteArray): ByteArray {
        val crc = mpeg2Crc32(sectionWithoutCrc)
        val pkt = ByteArray(188) { 0xFF.toByte() }
        pkt[0] = 0x47
        pkt[1] = (0x40 or ((pid shr 8) and 0x1F)).toByte()
        pkt[2] = (pid and 0xFF).toByte()
        pkt[3] = (0x10 or (cc and 0x0F)).toByte()
        pkt[4] = 0x00 // pointer_field
        System.arraycopy(sectionWithoutCrc, 0, pkt, 5, sectionWithoutCrc.size)
        val crcOff = 5 + sectionWithoutCrc.size
        pkt[crcOff] = ((crc ushr 24) and 0xFF).toByte()
        pkt[crcOff + 1] = ((crc ushr 16) and 0xFF).toByte()
        pkt[crcOff + 2] = ((crc ushr 8) and 0xFF).toByte()
        pkt[crcOff + 3] = (crc and 0xFF).toByte()
        return pkt
    }

    private fun buildAudioPesPacket(payload: ByteArray, pts90k: Long): ByteArray {
        val pesPayloadLen = 3 + 5 + payload.size // flags(2) + hdrLen(1) + PTS(5) + payload
        val p = pts90k and 0x1_FFFF_FFFFL
        val out = ByteArrayOutputStream(6 + pesPayloadLen)
        out.write(0x00)
        out.write(0x00)
        out.write(0x01)
        out.write(0xC0) // stream_id = MPEG audio stream 0
        out.write((pesPayloadLen shr 8) and 0xFF)
        out.write(pesPayloadLen and 0xFF)
        out.write(0x80) // '10' marker
        out.write(0x80) // PTS_DTS_flags = '10' (PTS only)
        out.write(0x05) // PES_header_data_length = 5
        out.write((0x21 or (((p ushr 29) and 0x0E).toInt())))
        out.write(((p ushr 22) and 0xFF).toInt())
        out.write((0x01 or (((p ushr 14) and 0xFE).toInt())))
        out.write(((p ushr 7) and 0xFF).toInt())
        out.write((0x01 or (((p shl 1) and 0xFE).toInt())))
        out.write(payload)
        return out.toByteArray()
    }

    private fun mpeg2Crc32(data: ByteArray): Int {
        var crc = 0xFFFFFFFF.toInt()
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 24)
            repeat(8) {
                crc = if ((crc and 0x80000000.toInt()) != 0) {
                    (crc shl 1) xor 0x04C11DB7
                } else {
                    crc shl 1
                }
            }
        }
        return crc
    }

    companion object {
        private const val AUDIO_SAMPLE_RATE = 44_100
        private const val AUDIO_CHANNELS = 1
    }
}
