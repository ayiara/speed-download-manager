package com.sdm.speeddownloadmanager.engine.media

import android.app.Application
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
import java.util.concurrent.Callable
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SegmentedMediaDataSourceTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("sdm_seg_ds_test_").toFile()
    }

    @After
    fun tearDown() {
        runCatching { tempDir.deleteRecursively() }
    }

    @Test
    fun sequentialReads_across28Segments_matchesConcatenatedBytesExactlyAndBoundsOpenChannels() {
        val rng = Random(42L)
        val expectedStream = ByteArrayOutputStream()
        val segmentFiles = (0 until 28).map { idx ->
            // Mix odd, prime, TS-packet (188B), tiny (1B), and multi-KB segment sizes
            val segLen = when (idx % 5) {
                0 -> 1
                1 -> 37
                2 -> 188
                3 -> 521
                else -> 1307
            }
            val bytes = ByteArray(segLen).also { rng.nextBytes(it) }
            expectedStream.write(bytes)
            File(tempDir, String.format("seg_%04d.ts", idx)).apply { writeBytes(bytes) }
        }
        val expectedBytes = expectedStream.toByteArray()

        SegmentedMediaDataSource(segmentFiles).use { ds ->
            assertEquals(expectedBytes.size.toLong(), ds.size)
            assertEquals(28, ds.segmentCount)

            val actualStream = ByteArrayOutputStream(expectedBytes.size)
            val scratch = ByteArray(1024)
            var pos = 0L
            var step = 0

            while (pos < ds.size) {
                // Vary chunk sizes and non-zero destination buffer offsets
                val destOffset = (step * 7) % 97
                val readLen = when (step % 4) {
                    0 -> 13
                    1 -> 64
                    2 -> 257
                    else -> 600
                }
                val read = ds.readAt(pos, scratch, destOffset, readLen)
                assertTrue("Expected positive read at pos=$pos", read > 0)
                assertTrue(
                    "Open FileChannel count must stay bounded <= 2 (got ${ds.openChannelCount})",
                    ds.openChannelCount <= 2
                )
                actualStream.write(scratch, destOffset, read)
                pos += read
                step++
            }

            assertEquals(-1, ds.readAt(pos, scratch, 0, 16))
            assertArrayEquals(expectedBytes, actualStream.toByteArray())
        }
    }

    @Test
    fun singleReadAt_spanningMultipleSegmentBoundaries_readsSeamlesslyAndHandlesPartialEof() {
        val rng = Random(101L)
        val expectedStream = ByteArrayOutputStream()
        val segmentLengths = listOf(19, 1, 64, 3, 188, 42, 7, 256, 91, 15, 128, 33)
        val segmentFiles = segmentLengths.mapIndexed { idx, len ->
            val bytes = ByteArray(len).also { rng.nextBytes(it) }
            expectedStream.write(bytes)
            File(tempDir, "multi_seg_$idx.m4s").apply { writeBytes(bytes) }
        }
        val expected = expectedStream.toByteArray()

        SegmentedMediaDataSource(segmentFiles).use { ds ->
            assertEquals(expected.size.toLong(), ds.size)

            // 1. Read spanning across 8 segment boundaries in a single readAt call
            val startPos = 10L // mid-segment 0
            val spanSize = 420 // crosses segments 0..8
            val outBuf = ByteArray(spanSize + 20)
            val n = ds.readAt(startPos, outBuf, 10, spanSize)
            assertEquals(spanSize, n)
            assertArrayEquals(
                expected.copyOfRange(startPos.toInt(), startPos.toInt() + spanSize),
                outBuf.copyOfRange(10, 10 + spanSize)
            )

            // 2. Single readAt covering entire virtual stream + overshooting EOF
            val fullPlusExtra = ByteArray(expected.size + 500)
            val totalRead = ds.readAt(0L, fullPlusExtra, 0, fullPlusExtra.size)
            assertEquals(expected.size, totalRead)
            assertArrayEquals(expected, fullPlusExtra.copyOfRange(0, totalRead))

            // 3. Tail read starting 11 bytes before EOF requesting 200 bytes
            val tailPos = (expected.size - 11).toLong()
            val tailBuf = ByteArray(200)
            val tailRead = ds.readAt(tailPos, tailBuf, 0, tailBuf.size)
            assertEquals(11, tailRead)
            assertArrayEquals(
                expected.copyOfRange(expected.size - 11, expected.size),
                tailBuf.copyOfRange(0, 11)
            )
        }
    }

    @Test
    fun randomBackwardAndForwardSeeks_simulatingMoovAndTsSyncProbes_matchReferenceBytes() {
        val rng = Random(2026L)
        val expectedStream = ByteArrayOutputStream()
        val segmentFiles = (0 until 24).map { idx ->
            val len = 50 + rng.nextInt(450)
            val bytes = ByteArray(len).also { rng.nextBytes(it) }
            expectedStream.write(bytes)
            File(tempDir, "seek_seg_$idx.m4s").apply { writeBytes(bytes) }
        }
        val expected = expectedStream.toByteArray()

        SegmentedMediaDataSource(segmentFiles).use { ds ->
            val total = expected.size
            val buf = ByteArray(2048)

            // Simulate MediaExtractor seeking to tail (MP4 moov probe), back to 0 (ftyp), then 250 random jumps
            val probePositions = mutableListOf(
                (total - 64).coerceAtLeast(0),
                0,
                total - 1,
                total / 2,
                0
            )
            repeat(250) {
                probePositions.add(rng.nextInt(total))
            }

            for (pos in probePositions) {
                val reqSize = 1 + rng.nextInt(900)
                val expectedLen = minOf(reqSize, total - pos)
                val read = ds.readAt(pos.toLong(), buf, 0, reqSize)
                assertEquals("Mismatch length at seek pos=$pos, req=$reqSize", expectedLen, read)
                assertArrayEquals(
                    "Mismatch payload at seek pos=$pos",
                    expected.copyOfRange(pos, pos + read),
                    buf.copyOfRange(0, read)
                )
                assertTrue(ds.openChannelCount <= 2)
            }
        }
    }

    @Test
    fun initSegmentZeroByteFilteringEofAndClose_releasesChannelsCleanly() {
        val initBytes = "FTYP_MOOV_EXT_X_MAP_INIT_HEADER".toByteArray()
        val seg0Bytes = "FRAGMENT_ZERO_PAYLOAD".toByteArray()
        val seg1Bytes = "FRAGMENT_ONE_PAYLOAD_END".toByteArray()

        val initFile = File(tempDir, "init_map.mp4").apply { writeBytes(initBytes) }
        val emptyBefore = File(tempDir, "empty_0.m4s").apply { writeBytes(ByteArray(0)) }
        val seg0File = File(tempDir, "seg_0.m4s").apply { writeBytes(seg0Bytes) }
        val emptyMiddle = File(tempDir, "empty_1.m4s").apply { writeBytes(ByteArray(0)) }
        val missingFile = File(tempDir, "does_not_exist.m4s")
        val seg1File = File(tempDir, "seg_1.m4s").apply { writeBytes(seg1Bytes) }
        val emptyAfter = File(tempDir, "empty_2.m4s").apply { writeBytes(ByteArray(0)) }

        val expected = initBytes + seg0Bytes + seg1Bytes

        val ds = SegmentedMediaDataSource(
            segments = listOf(emptyBefore, seg0File, emptyMiddle, missingFile, seg1File, emptyAfter),
            initSegment = initFile
        )

        assertEquals("Only init + 2 non-empty segments should be active", 3, ds.segmentCount)
        assertEquals(expected.size.toLong(), ds.size)

        val buf = ByteArray(expected.size + 32)
        // Negative & EOF bounds
        assertEquals(-1, ds.readAt(-1L, buf, 0, 16))
        assertEquals(-1, ds.readAt(-999L, buf, 0, 16))
        assertEquals(-1, ds.readAt(expected.size.toLong(), buf, 0, 16))
        assertEquals(-1, ds.readAt(expected.size.toLong() + 100L, buf, 0, 16))
        assertEquals(0, ds.readAt(0L, buf, 0, 0))

        // Full read spanning init + non-empty segments while skipping 0-byte & missing segments
        val n = ds.readAt(0L, buf, 0, buf.size)
        assertEquals(expected.size, n)
        assertArrayEquals(expected, buf.copyOfRange(0, n))
        assertTrue("Channel should be open after read", ds.openChannelCount in 1..2)

        // Close must release all open FileChannels cleanly (on Windows NTFS, deleting open files fails!)
        ds.close()
        assertEquals("All FileChannels must be closed after close()", 0, ds.openChannelCount)
        assertTrue("initFile must be deletable after close()", initFile.delete())
        assertTrue("seg0File must be deletable after close()", seg0File.delete())
        assertTrue("seg1File must be deletable after close()", seg1File.delete())

        // Subsequent readAt after close() must throw IOException
        var threwAfterClose = false
        try {
            ds.readAt(0L, buf, 0, 8)
        } catch (_: IOException) {
            threwAfterClose = true
        }
        assertTrue("readAt after close() must throw IOException", threwAfterClose)
    }

    @Test
    fun stripLeadingId3v2_skipsPerSegmentHlsTimestampTagsVirtuallyWithoutDiskCopy() {
        val id3TagA = buildId3v2Tag(payloadBytes = 25)
        val id3TagB = buildId3v2Tag(payloadBytes = 41)
        val adtsPayload0 = ByteArray(64) { (0x10 + it).toByte() }
        val adtsPayload1 = ByteArray(79) { (0x50 + it).toByte() }
        val id3OnlyCorrupt = buildId3v2Tag(payloadBytes = 12)

        val seg0 = File(tempDir, "aud_0.aac").apply { writeBytes(id3TagA + adtsPayload0) }
        val segEmptyPayload = File(tempDir, "aud_id3_only.aac").apply { writeBytes(id3OnlyCorrupt) }
        val seg1 = File(tempDir, "aud_1.aac").apply { writeBytes(id3TagB + adtsPayload1) }

        val expected = adtsPayload0 + adtsPayload1

        SegmentedMediaDataSource(
            segments = listOf(seg0, segEmptyPayload, seg1),
            initSegment = null,
            stripLeadingId3v2 = true
        ).use { ds ->
            assertEquals(2, ds.segmentCount)
            assertEquals(expected.size.toLong(), ds.size)

            val actual = ByteArray(expected.size)
            val read = ds.readAt(0L, actual, 0, actual.size)
            assertEquals(expected.size, read)
            assertArrayEquals(expected, actual)
        }
    }

    @Test
    fun concurrentMultiThreadedReads_areThreadSafeAndCorruptionFree() {
        val rng = Random(777L)
        val expectedOut = ByteArrayOutputStream()
        val segments = (0 until 22).map { idx ->
            val data = ByteArray(120 + (idx * 19)).also { rng.nextBytes(it) }
            expectedOut.write(data)
            File(tempDir, "mt_seg_$idx.ts").apply { writeBytes(data) }
        }
        val expected = expectedOut.toByteArray()

        val pool = Executors.newFixedThreadPool(6)
        try {
            SegmentedMediaDataSource(segments).use { ds ->
                val tasks = (0 until 12).map { workerIdx ->
                    Callable {
                        val localRng = Random(9000L + workerIdx)
                        val buf = ByteArray(512)
                        repeat(80) {
                            val pos = localRng.nextInt(expected.size)
                            val len = 1 + localRng.nextInt(buf.size)
                            val n = ds.readAt(pos.toLong(), buf, 0, len)
                            val want = minOf(len, expected.size - pos)
                            assertEquals(want, n)
                            assertArrayEquals(
                                expected.copyOfRange(pos, pos + n),
                                buf.copyOfRange(0, n)
                            )
                        }
                    }
                }
                pool.invokeAll(tasks).forEach { it.get() }
                assertTrue(ds.openChannelCount <= 2)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun readAheadWindow_servesTiny188ByteMpegTsReadsFromRamAcrossSegmentsAndClearsOnClose() {
        val rng = Random(2026L)
        val expectedOut = ByteArrayOutputStream()
        // 7 segments totaling ~640 KB (> 2.5x the 256 KB read-ahead window) with non-188-aligned sizes
        val segSizes = listOf(91_003, 120_117, 73_519, 140_009, 64_101, 95_021, 57_313)
        val segments = segSizes.mapIndexed { idx, len ->
            val data = ByteArray(len).also { rng.nextBytes(it) }
            expectedOut.write(data)
            File(tempDir, String.format("ts_window_%02d.ts", idx)).apply { writeBytes(data) }
        }
        val expected = expectedOut.toByteArray()
        assertTrue(
            "Test stream must exceed 2x read-ahead window",
            expected.size > SegmentedMediaDataSource.READ_AHEAD_WINDOW_BYTES * 2
        )

        val ds = SegmentedMediaDataSource(segments)
        val actualOut = ByteArrayOutputStream(expected.size)
        val pktBuf = ByteArray(188)
        var pos = 0L
        var tsReads = 0

        while (pos < ds.size) {
            val n = ds.readAt(pos, pktBuf, 0, 188)
            assertTrue("Expected positive 188-byte TS read at pos=$pos", n > 0)
            actualOut.write(pktBuf, 0, n)
            pos += n
            tsReads++
        }

        assertEquals(-1, ds.readAt(pos, pktBuf, 0, 188))
        assertArrayEquals(expected, actualOut.toByteArray())
        assertTrue("Expected > 3000 188-byte readAt calls (got $tsReads)", tsReads > 3000)
        assertTrue("256 KB read-ahead buffer must be active during small reads", ds.isReadAheadBufferAllocated)
        assertTrue(
            "256 KB window must collapse $tsReads tiny reads into <= 24 FileChannel syscalls " +
                "(got ${ds.underlyingReadCallCount})",
            ds.underlyingReadCallCount <= 24L
        )
        assertTrue("Open channels must stay bounded <= 2", ds.openChannelCount <= 2)

        ds.close()
        assertTrue("close() must release 256 KB read-ahead buffer", !ds.isReadAheadBufferAllocated)
        assertEquals("close() must close all FileChannels", 0, ds.openChannelCount)
    }

    @Test
    fun readAheadWindow_handlesBackwardSeeksInsideWindowAcrossBoundaryAndNearEof() {
        val rng = Random(4096L)
        val expectedOut = ByteArrayOutputStream()
        val segSizes = listOf(110_000, 130_000, 95_000, 125_000, 100_000, 80_000) // 640 KB total
        val segments = segSizes.mapIndexed { idx, len ->
            val data = ByteArray(len).also { rng.nextBytes(it) }
            expectedOut.write(data)
            File(tempDir, "seek_seg_$idx.ts").apply { writeBytes(data) }
        }
        val expected = expectedOut.toByteArray()

        SegmentedMediaDataSource(segments).use { ds ->
            val buf = ByteArray(188)

            // 1. Advance sequentially past the first 256 KB boundary (to 300_000)
            var pos = 0L
            while (pos < 300_000L) {
                val n = ds.readAt(pos, buf, 0, 188)
                assertEquals(188, n)
                assertArrayEquals(expected.copyOfRange(pos.toInt(), pos.toInt() + 188), buf)
                pos += 188
            }

            // 2. Small backward seeks INSIDE the active [262_144, 524_288) window must hit RAM (0 syscalls)
            val syscallsBeforeInWindowSeeks = ds.underlyingReadCallCount
            for (backPos in listOf(299_812L, 290_000L, 270_000L, 262_144L, 285_432L)) {
                val n = ds.readAt(backPos, buf, 0, 188)
                assertEquals(188, n)
                assertArrayEquals(expected.copyOfRange(backPos.toInt(), backPos.toInt() + 188), buf)
            }
            assertEquals(
                "Backward seeks inside active 256 KB window must trigger 0 FileChannel reads",
                syscallsBeforeInWindowSeeks,
                ds.underlyingReadCallCount
            )

            // 3. Backward seek just BEFORE windowStart, then repeated 188-byte backward steps
            //    should be absorbed by the backward seek cushion with minimal syscalls
            val syscallsBeforeCrossBoundary = ds.underlyingReadCallCount
            var backCursor = 261_800L
            repeat(40) {
                val n = ds.readAt(backCursor, buf, 0, 188)
                assertEquals(188, n)
                assertArrayEquals(expected.copyOfRange(backCursor.toInt(), backCursor.toInt() + 188), buf)
                backCursor -= 188L
            }
            val crossBoundarySyscalls = ds.underlyingReadCallCount - syscallsBeforeCrossBoundary
            assertTrue(
                "Backward seek across window boundary + 40 steps should only refill once (syscalls=$crossBoundarySyscalls)",
                crossBoundarySyscalls <= 6L
            )

            // 4. Tail scan near EOF (e.g. MP4 moov discovery) aligns window to EOF so subsequent
            //    backward reads near tail hit RAM with 0 additional syscalls
            val tailProbe = ByteArray(64)
            val tailPos1 = (expected.size - 16).toLong()
            assertEquals(16, ds.readAt(tailPos1, tailProbe, 0, 64))
            assertArrayEquals(expected.copyOfRange(tailPos1.toInt(), expected.size), tailProbe.copyOfRange(0, 16))

            val syscallsAfterTailFill = ds.underlyingReadCallCount
            for (tailBack in listOf(expected.size - 1024, expected.size - 16_384, expected.size - 128_000)) {
                assertEquals(64, ds.readAt(tailBack.toLong(), tailProbe, 0, 64))
                assertArrayEquals(expected.copyOfRange(tailBack, tailBack + 64), tailProbe)
            }
            assertEquals(
                "Tail-aligned 256 KB window must serve backward tail reads with 0 extra syscalls",
                syscallsAfterTailFill,
                ds.underlyingReadCallCount
            )
        }
    }

    private fun buildId3v2Tag(payloadBytes: Int): ByteArray {
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            4, 0,
            0,
            ((payloadBytes shr 21) and 0x7F).toByte(),
            ((payloadBytes shr 14) and 0x7F).toByte(),
            ((payloadBytes shr 7) and 0x7F).toByte(),
            (payloadBytes and 0x7F).toByte()
        )
        return header + ByteArray(payloadBytes) { 0x33 }
    }
}
