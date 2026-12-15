package com.sdm.speeddownloadmanager.engine.media

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ts.AdtsExtractor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Random

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InProcessStreamRemuxerTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("sdm_inproc_remux_test_").toFile()
    }

    @After
    fun tearDown() {
        runCatching { tempDir.deleteRecursively() }
    }

    @Test
    fun segmentedDataReader_256kbBufferedReadsAcross32Segments_matchesBytesAndLimitsToSingleChannel() {
        val rng = Random(2026L)
        val expected = ByteArrayOutputStream()
        val segments = (0 until 32).map { idx ->
            val len = 188 * (80 + (idx % 17)) // ~15 KB to 18 KB each (~540 KB total > 2x 256 KB window)
            val bytes = ByteArray(len).also { rng.nextBytes(it) }
            expected.write(bytes)
            File(tempDir, String.format("seg_%04d.ts", idx)).apply { writeBytes(bytes) }
        }
        val expectedBytes = expected.toByteArray()

        SegmentedDataReader(segments).use { reader ->
            assertEquals(expectedBytes.size.toLong(), reader.totalSizeBytes)
            assertEquals(32, reader.segmentCount)
            assertFalse(reader.isReadAheadBufferAllocated)

            val actual = ByteArrayOutputStream(expectedBytes.size)
            val packet = ByteArray(188) // Simulate 188-byte MPEG-TS reads
            var readCalls = 0
            while (true) {
                val n = reader.read(packet, 0, packet.size)
                if (n == C.RESULT_END_OF_INPUT) break
                assertTrue(n > 0)
                assertTrue(
                    "At most 1 FileChannel may be open (got ${reader.openChannelCount})",
                    reader.openChannelCount <= 1
                )
                actual.write(packet, 0, n)
                readCalls++
            }

            assertArrayEquals(expectedBytes, actual.toByteArray())
            assertTrue("Read-ahead buffer must be allocated during sequential reads", reader.isReadAheadBufferAllocated)
            assertTrue("Expected > 2500 tiny 188-byte reads (got $readCalls)", readCalls > 2500)
            // 256 KB window turns ~3000 tiny reads into ~35 underlying FileChannel reads (~1 per segment)
            assertTrue(
                "256 KB buffer must coalesce 188B reads (underlyingCalls=${reader.underlyingReadCallCount}, logicalReads=$readCalls)",
                reader.underlyingReadCallCount < readCalls / 30
            )
        }
    }

    @Test
    fun segmentedDataReader_handlesInitDedupMissingFilesId3StrippingAndSeekableExtractorInput() {
        val initBytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        val initFile = File(tempDir, "init.mp4").apply { writeBytes(initBytes) }

        val id3Tag = buildFakeId3v2Tag(payloadLen = 18) // 10 + 18 = 28 bytes
        val payload0 = ByteArray(1024) { (it and 0xFF).toByte() }
        val payload1 = ByteArray(777) { ((it * 3) and 0xFF).toByte() }

        val seg0 = File(tempDir, "seg_0.aac").apply { writeBytes(id3Tag + payload0) }
        val emptySeg = File(tempDir, "seg_empty.aac").apply { writeBytes(ByteArray(0)) }
        val missingSeg = File(tempDir, "seg_missing.aac")
        val seg1 = File(tempDir, "seg_1.aac").apply { writeBytes(id3Tag + payload1) }

        val expected = initBytes + payload0 + payload1

        SegmentedDataReader(
            segments = listOf(initFile, seg0, emptySeg, missingSeg, seg1),
            initSegment = initFile,
            stripLeadingId3v2 = true
        ).use { reader ->
            assertEquals(3, reader.segmentCount)
            assertEquals(expected.size.toLong(), reader.totalSizeBytes)

            // Forward read via Media3 DefaultExtractorInput
            val input = reader.openExtractorInput(0L)
            val head = ByteArray(initBytes.size + 64)
            input.readFully(head, 0, head.size)
            assertArrayEquals(expected.copyOfRange(0, head.size), head)

            // Seek to tail and read via new ExtractorInput
            val tailOffset = expected.size - 128L
            val tailInput = reader.openExtractorInput(tailOffset)
            val tail = ByteArray(128)
            tailInput.readFully(tail, 0, tail.size)
            assertArrayEquals(expected.copyOfRange(tailOffset.toInt(), expected.size), tail)

            // Seek back to middle (inside/outside window) and read full remainder
            val midOffset = 500L
            val midInput = reader.openExtractorInput(midOffset)
            val midBuf = ByteArray(expected.size - midOffset.toInt())
            midInput.readFully(midBuf, 0, midBuf.size)
            assertArrayEquals(expected.copyOfRange(midOffset.toInt(), expected.size), midBuf)
        }
    }

    @Test
    fun segmentedDataReader_largeReadBypassAcrossSegmentsAndCloseCleansResources() {
        val rng = Random(77L)
        val segA = ByteArray(200_000).also { rng.nextBytes(it) }
        val segB = ByteArray(200_000).also { rng.nextBytes(it) }
        val fileA = File(tempDir, "a.bin").apply { writeBytes(segA) }
        val fileB = File(tempDir, "b.bin").apply { writeBytes(segB) }
        val expected = segA + segB

        val reader = SegmentedDataReader(listOf(fileA, fileB))
        val bigOut = ByteArray(350_000) // > 256 KB window -> direct read bypass
        val n = reader.read(bigOut, 0, bigOut.size)
        assertEquals(350_000, n)
        assertArrayEquals(expected.copyOfRange(0, 350_000), bigOut)
        assertFalse("Direct large read should not allocate the 256 KB window", reader.isReadAheadBufferAllocated)

        reader.close()
        assertEquals(0, reader.openChannelCount)
        assertFalse(reader.isReadAheadBufferAllocated)

        var threwOnClosed = false
        try {
            reader.read(ByteArray(16), 0, 16)
        } catch (_: IOException) {
            threwOnClosed = true
        }
        assertTrue("Reading from closed SegmentedDataReader must throw IOException", threwOnClosed)
    }

    @Test
    fun segmentedDataReader_sniffsMultiSegmentId3AdtsStreamWithMedia3AdtsExtractor() {
        val rawFrame = ByteArray(64) { 0x21 }
        val adtsFrame = wrapSingleAdtsFrame(rawFrame, sampleRateIdx = 4, channels = 1)
        val id3 = buildFakeId3v2Tag(payloadLen = 20)

        val seg0 = File(tempDir, "a0.aac").apply { writeBytes(id3 + adtsFrame + adtsFrame + adtsFrame) }
        val seg1 = File(tempDir, "a1.aac").apply { writeBytes(id3 + adtsFrame + adtsFrame + adtsFrame) }

        SegmentedDataReader(
            segments = listOf(seg0, seg1),
            stripLeadingId3v2 = true
        ).use { reader ->
            val input = reader.openExtractorInput(0L)
            val adtsExtractor = AdtsExtractor()
            assertTrue(
                "Media3 AdtsExtractor must sniff multi-segment ID3-stripped ADTS stream in-process",
                adtsExtractor.sniff(input)
            )
            adtsExtractor.release()
        }
    }

    @Test
    fun ptsAnchorResolutionAndNormalization_keepsAvAlignedAndHandlesDiscontinuity() {
        // Within 5s window -> shared anchor preserves exact relative offset
        val anchor = 10_000_000L
        assertEquals(anchor, InProcessStreamRemuxer.resolveTrackBase(anchor, 10_040_000L))
        // Beyond 5s window (independent track clock) -> re-anchor track to itself
        assertEquals(70_000_000L, InProcessStreamRemuxer.resolveTrackBase(anchor, 70_000_000L))
        // First track sets anchor
        assertEquals(1_400_000L, InProcessStreamRemuxer.resolveTrackBase(null, 1_400_000L))

        // Verify audio normalizer shifts non-zero base to 0 and heals backward wrap discontinuity
        val audioNorm = MonotonicTimestampNormalizer(strictMonotonic = true)
        assertEquals(0L, audioNorm.normalize(1_400_000L))
        assertEquals(21_333L, audioNorm.normalize(1_421_333L))
        assertEquals(42_666L, audioNorm.normalize(1_442_666L))
        // Simulate MPEG-TS wrap/discontinuity reset back to 0
        val afterReset = audioNorm.normalize(0L)
        assertTrue("Discontinuity reset must continue monotonically > 42666 (got $afterReset)", afterReset > 42_666L)
    }

    @Test
    fun formatPreparation_synthesizesMissingCsdAndRejectsUnsupportedCodecsForTier2Fallback() {
        // 1. H.264 missing initializationData -> synthesized from Annex-B SPS + PPS in first sample
        val annexBSample = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0x00, 0x1E,
            0x00, 0x00, 0x00, 0x01, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte(),
            0x00, 0x00, 0x00, 0x01, 0x65, 0x88.toByte(), 0x84.toByte()
        )
        val rawAvc = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1280)
            .setHeight(720)
            .build()
        val preparedAvc = InProcessStreamRemuxer.prepareVideoFormatForMp4Muxer(rawAvc, annexBSample)
        assertEquals(2, preparedAvc.initializationData.size)
        assertEquals(0x67, preparedAvc.initializationData[0][4].toInt() and 0xFF)
        assertEquals(0x68, preparedAvc.initializationData[1][4].toInt() and 0xFF)

        // 2. AAC missing initializationData -> synthesized 2-byte AudioSpecificConfig
        val rawAac = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setSampleRate(44_100)
            .setChannelCount(2)
            .build()
        val preparedAac = InProcessStreamRemuxer.prepareAudioFormatForMp4Muxer(rawAac)
        assertEquals(1, preparedAac.initializationData.size)
        assertEquals(2, preparedAac.initializationData[0].size)

        // 3. Unsupported audio MIME (e.g. MP3) throws IOException so Tier-2/3 fallback engages cleanly
        val mp3Fmt = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEG)
            .setSampleRate(44_100)
            .setChannelCount(2)
            .build()
        var rejectedMp3 = false
        try {
            InProcessStreamRemuxer.prepareAudioFormatForMp4Muxer(mp3Fmt)
        } catch (_: IOException) {
            rejectedMp3 = true
        }
        assertTrue("Unsupported MP3 MIME must throw IOException to trigger fallback", rejectedMp3)
    }

    private fun buildFakeId3v2Tag(payloadLen: Int): ByteArray {
        val out = ByteArray(10 + payloadLen)
        out[0] = 'I'.code.toByte()
        out[1] = 'D'.code.toByte()
        out[2] = '3'.code.toByte()
        out[3] = 4
        out[4] = 0
        out[5] = 0
        out[6] = ((payloadLen shr 21) and 0x7F).toByte()
        out[7] = ((payloadLen shr 14) and 0x7F).toByte()
        out[8] = ((payloadLen shr 7) and 0x7F).toByte()
        out[9] = (payloadLen and 0x7F).toByte()
        return out
    }

    private fun wrapSingleAdtsFrame(rawFrame: ByteArray, sampleRateIdx: Int, channels: Int): ByteArray {
        val frameLen = rawFrame.size + 7
        val header = ByteArray(7)
        header[0] = 0xFF.toByte()
        header[1] = 0xF1.toByte()
        header[2] = ((1 shl 6) or (sampleRateIdx shl 2) or (channels shr 2)).toByte()
        header[3] = (((channels and 3) shl 6) or (frameLen shr 11)).toByte()
        header[4] = ((frameLen and 0x7FF) shr 3).toByte()
        header[5] = (((frameLen and 7) shl 5) or 0x1F).toByte()
        header[6] = 0xFC.toByte()
        return header + rawFrame
    }
}
