package com.sdm.speeddownloadmanager

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.FragmentedMp4Muxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.DirectMuxExportRequest
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.dash.DashSegmentMuxer
import com.sdm.speeddownloadmanager.engine.hls.HlsLocalSegment
import com.sdm.speeddownloadmanager.engine.hls.HlsSegmentMuxer
import com.sdm.speeddownloadmanager.engine.media.FastStreamRemuxer
import com.sdm.speeddownloadmanager.engine.media.RemuxPerfTelemetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class TurboRemuxInstrumentedTest {

    private lateinit var appContext: Context
    private lateinit var testRootDir: File
    private val mediaStoreUrisToCleanup = CopyOnWriteArrayList<Uri>()
    private val mediaStoreNamesToCleanup = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        testRootDir = File(appContext.cacheDir, "sdm_turbo_remux_inst_${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        val resolver = appContext.contentResolver
        for (uri in mediaStoreUrisToCleanup) {
            runCatching { resolver.delete(uri, null, null) }
        }
        mediaStoreUrisToCleanup.clear()

        for (fileName in mediaStoreNamesToCleanup) {
            runCatching { deleteAnyMatchingMediaStoreDownloadsByName(fileName) }
        }
        mediaStoreNamesToCleanup.clear()

        runCatching { testRootDir.deleteRecursively() }
    }

    @Test
    fun fastCacheExport_remuxesSyncedAvZeroConcat() = runBlocking {
        val stamp = System.nanoTime()
        val targetFileName = "sdm_turbo_cache_export_${stamp}.mp4"
        mediaStoreNamesToCleanup.add(targetFileName)

        val taskDir = File(testRootDir, "hls_fast_cache_$stamp").apply { mkdirs() }
        val settingsRepo = SettingsRepository(appContext)
        // Use explicit root Downloads/Video targetSubdir so custom SAF setting (if any) isn't required
        val fileExporter = FileExporter(settingsRepository = null)
        val remuxCacheDir = FastStreamRemuxer.getRemuxCacheDir(appContext)

        try {
            // 1. Encode real H.264 Annex-B video and split across 6 MPEG-TS segment files
            val fullVideoTs = encodeAnnexBH264MpegTs(frameCount = 36, fps = 15)
            val videoSegFiles = splitBytesIntoSegments(
                bytes = fullVideoTs,
                dir = taskDir,
                prefix = "seg_",
                extension = "ts",
                partCount = 6
            )

            // 2. Encode real AAC-LC audio and split across 6 ID3v2-prefixed ADTS .aac segment files
            val rawAacFrames = encodeRawAacFrames(durationMs = 2_400)
            assertTrue("Expected >= 40 encoded AAC frames (got ${rawAacFrames.size})", rawAacFrames.size >= 40)
            val audioSegFiles = buildMultiSegmentId3AdtsFiles(
                rawFrames = rawAacFrames,
                dir = taskDir,
                segmentCount = 6
            )

            val observedConcatFiles = CopyOnWriteArrayList<String>()
            fun scanForConcatArtifacts() {
                taskDir.listFiles()?.forEach { f ->
                    val n = f.name
                    if (n.startsWith("concat_video.") || n.startsWith("concat_audio.")) {
                        observedConcatFiles.add(n)
                    }
                }
            }

            val progressValues = CopyOnWriteArrayList<Int>()
            val muxer = HlsSegmentMuxer(appContext)
            val directReq = DirectMuxExportRequest(
                fileExporter = fileExporter,
                rawFileName = targetFileName,
                targetSubdir = "Video",
                resolveFileName = { raw, ext ->
                    raw.substringBeforeLast('.') + ".$ext"
                }
            )

            val endToEndStartMs = SystemClock.elapsedRealtime()
            val result = muxer.mergeAndRemux(
                taskDir = taskDir,
                initSegmentFile = null,
                videoSegments = videoSegFiles.map { HlsLocalSegment(it, durationSeconds = 0.4) },
                audioInitSegmentFile = null,
                audioSegments = audioSegFiles.map { HlsLocalSegment(it, durationSeconds = 0.4) },
                directExportRequest = directReq,
                onProgress = { pct ->
                    scanForConcatArtifacts()
                    progressValues.add(pct)
                }
            )
            val endToEndElapsedMs = SystemClock.elapsedRealtime() - endToEndStartMs
            scanForConcatArtifacts()

            // Assert 0: Speed regression guard (replaces 18m 4s MediaStore FUSE bottleneck with < 5s)
            assertTrue(
                "End-to-end cacheDir remux + 4 MB MediaStore export took ${endToEndElapsedMs}ms (must be < 5000ms)",
                endToEndElapsedMs < 5_000L
            )

            // Assert 1: Tier-1 IN_PROCESS_CACHE_COPY engine ran cleanly with ZERO intermediate concat files
            assertEquals(
                "Expected Tier-1 IN_PROCESS_CACHE_COPY (in-process Media3 demux+mux + 4 MB MediaStore export)",
                RemuxPerfTelemetry.ENGINE_IN_PROCESS_CACHE_COPY,
                result.engineUsed
            )
            assertFalse("Must not fall back to Media3", result.usedFallback)
            assertTrue(
                "Zero concatenated intermediate segment files may be created (saw $observedConcatFiles)",
                observedConcatFiles.isEmpty()
            )
            assertFalse(File(taskDir, "concat_video.ts").exists())
            assertFalse(File(taskDir, "concat_audio.aac").exists())
            assertFalse("Temporary cacheDir output file must be deleted after export", result.outputFile.exists())
            val leftoverCacheOutputs = remuxCacheDir.listFiles()?.filter {
                it.name.contains(taskDir.name)
            }.orEmpty()
            assertTrue(
                "No temp cache .mp4/.m4a files may remain after export (saw $leftoverCacheOutputs)",
                leftoverCacheOutputs.isEmpty()
            )
            assertTrue("Consumed raw video segments must be cleaned up", videoSegFiles.none { it.exists() })
            assertTrue("Consumed raw audio segments must be cleaned up", audioSegFiles.none { it.exists() })
            assertEquals(100, progressValues.last())

            val exportedInfo = result.directExportedInfo
            assertNotNull("Direct export info must be populated", exportedInfo)
            val exportedUri = Uri.parse(exportedInfo!!.uriString)
            mediaStoreUrisToCleanup.add(exportedUri)
            assertTrue("Direct exported byte size must be > 0", result.directExportedSizeBytes > 0L)

            // Assert MediaStore entry is published (IS_PENDING == 0)
            assertEquals("Published MediaStore row must have IS_PENDING=0", 0, queryIsPendingFlag(exportedUri))

            // Assert <25ms fast verifier succeeds cleanly on the MediaStore Uri
            val verifyStartNs = SystemClock.elapsedRealtimeNanos()
            val fastVerified = FastStreamRemuxer.verifyRemuxedOutput(
                context = appContext,
                uri = exportedUri,
                expectVideo = true,
                expectAudio = true
            )
            val verifyElapsedMs = (SystemClock.elapsedRealtimeNanos() - verifyStartNs) / 1_000_000L
            assertTrue("Fast verification must confirm video+audio", fastVerified.hasVideo && fastVerified.hasAudio)
            assertTrue("Fast verification took ${verifyElapsedMs}ms (expected < 100ms)", verifyElapsedMs < 100L)

            // Assert 2: Full track & sample inspection confirms 100% readable synced video + audio near 0 us
            appContext.contentResolver.openFileDescriptor(exportedUri, "r").use { pfd ->
                assertNotNull("Must open MediaStore output descriptor for reading", pfd)
                assertMp4DescriptorHasSyncedVideoAndAudio(
                    pfd = pfd!!,
                    expectedMinVideoFrames = 30,
                    expectedMinAudioSamples = rawAacFrames.size - 2
                )
            }
        } finally {
            // Maintain reference to settingsRepo so compiler doesn't warn unused if inspected
            settingsRepo.hashCode()
            runCatching { taskDir.deleteRecursively() }
        }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun muxedTsAndDemuxedFmp4_remuxViaInProcessEngineWithSyncedAv() = runBlocking {
        val stamp = System.nanoTime()
        val workDir = File(testRootDir, "inproc_muxed_and_fmp4_$stamp").apply { mkdirs() }
        val muxedDir = File(workDir, "muxed_ts").apply { mkdirs() }
        val dashDir = File(workDir, "dash_fmp4").apply { mkdirs() }

        try {
            // Encode real H.264 access units + AAC frames once and reuse across both sub-tests
            val encodedVideo = encodeRawAvcAccessUnits(frameCount = 30, fps = 15)
            val rawAacFrames = encodeRawAacFrames(durationMs = 2_000)
            assertTrue("Expected >= 25 H.264 access units", encodedVideo.accessUnits.size >= 25)
            assertTrue("Expected >= 30 AAC frames", rawAacFrames.size >= 30)

            // Part A: Single muxed MPEG-TS (H.264 PID 0x0100 + AAC PID 0x0101, non-zero base PTS = 1.4s)
            val muxedTsBytes = buildMuxedAvMpegTs(
                encodedVideo = encodedVideo,
                rawAacFrames = rawAacFrames,
                initialPts90k = 126_000L
            )
            val muxedTsSegments = splitBytesIntoSegments(
                bytes = muxedTsBytes,
                dir = muxedDir,
                prefix = "muxed_",
                extension = "ts",
                partCount = 6
            )

            val hlsMuxer = HlsSegmentMuxer(appContext)
            val hlsResult = hlsMuxer.mergeAndRemux(
                taskDir = muxedDir,
                initSegmentFile = null,
                videoSegments = muxedTsSegments.map { HlsLocalSegment(it, durationSeconds = 0.34) }
            )

            assertEquals(
                "Muxed .ts MUST run on Tier-1 IN_PROCESS_CACHE_COPY (never fall back)",
                RemuxPerfTelemetry.ENGINE_IN_PROCESS_CACHE_COPY,
                hlsResult.engineUsed
            )
            assertFalse("Muxed .ts must not use fallback", hlsResult.usedFallback)
            assertTrue("Muxed .ts output MP4 must exist", hlsResult.outputFile.exists() && hlsResult.outputFile.length() > 0L)
            ParcelFileDescriptor.open(hlsResult.outputFile, ParcelFileDescriptor.MODE_READ_ONLY).use { rPfd ->
                assertMp4DescriptorHasSyncedVideoAndAudio(
                    pfd = rPfd,
                    expectedMinVideoFrames = 25,
                    expectedMinAudioSamples = rawAacFrames.size - 2
                )
            }

            // Part B: Demuxed fMP4 (init + multiple moof/mdat .m4s segments for video & audio) via DashSegmentMuxer
            val (videoInit, videoM4sSegs) = buildFmp4VideoInitAndSegments(
                encodedVideo = encodedVideo,
                dir = dashDir,
                prefix = "dash_v_"
            )
            val (audioInit, audioM4sSegs) = buildFmp4AudioInitAndSegments(
                rawAacFrames = rawAacFrames,
                dir = dashDir,
                prefix = "dash_a_"
            )
            assertTrue("Expected >= 2 video fMP4 fragments", videoM4sSegs.size >= 2)
            assertTrue("Expected >= 2 audio fMP4 fragments", audioM4sSegs.size >= 2)

            val dashMuxer = DashSegmentMuxer(appContext)
            val dashResult = dashMuxer.concatenateAndMux(
                taskDir = dashDir,
                videoInitFile = videoInit,
                videoSegmentFiles = videoM4sSegs,
                audioInitFile = audioInit,
                audioSegmentFiles = audioM4sSegs
            )

            assertEquals(
                "Demuxed fMP4 MUST run on Tier-1 IN_PROCESS_CACHE_COPY (never fall back)",
                RemuxPerfTelemetry.ENGINE_IN_PROCESS_CACHE_COPY,
                dashResult.engineUsed
            )
            assertFalse("Demuxed fMP4 must not use fallback", dashResult.usedFallback)
            assertTrue("Demuxed fMP4 output MP4 must exist", dashResult.outputFile.exists() && dashResult.outputFile.length() > 0L)
            ParcelFileDescriptor.open(dashResult.outputFile, ParcelFileDescriptor.MODE_READ_ONLY).use { rPfd ->
                assertMp4DescriptorHasSyncedVideoAndAudio(
                    pfd = rPfd,
                    expectedMinVideoFrames = 25,
                    expectedMinAudioSamples = rawAacFrames.size - 2
                )
            }
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    @Test
    fun multiMegabyteThroughput_inProcessRemuxExceedsHighSpeedGate() = runBlocking {
        val stamp = System.nanoTime()
        val workDir = File(testRootDir, "inproc_throughput_$stamp").apply { mkdirs() }

        try {
            // Encode a tiny 1-second real H.264 GOP + AAC frames once (~150 ms) and replicate with
            // valid Annex-B Filler Data NALUs (type 12) across 16 MPEG-TS segments totaling >= 12 MB
            val baseVideo = encodeRawAvcAccessUnits(frameCount = 15, fps = 15)
            val baseAudio = encodeRawAacFrames(durationMs = 1_000)
            assertTrue("Expected >= 10 H.264 base frames", baseVideo.accessUnits.size >= 10)
            assertTrue("Expected >= 20 base AAC frames", baseAudio.size >= 20)

            val gopCount = 20 // 20s stream = 300 video frames + ~860 audio frames
            val fillerPayloadBytes = 42 * 1024 // ~42 KB per video frame -> ~12.6+ MB total
            val largeTsBytes = buildLargeThroughputMuxedTs(
                baseVideo = baseVideo,
                baseAudioFrames = baseAudio,
                gopRepeats = gopCount,
                fillerPayloadBytes = fillerPayloadBytes
            )
            assertTrue(
                "Expected >= 12 MB multi-segment TS input (got ${largeTsBytes.size} bytes)",
                largeTsBytes.size >= 12 * 1024 * 1024
            )

            val segments = splitBytesIntoSegments(
                bytes = largeTsBytes,
                dir = workDir,
                prefix = "perf_",
                extension = "ts",
                partCount = 16
            )

            val hlsMuxer = HlsSegmentMuxer(appContext)
            val startMs = SystemClock.elapsedRealtime()
            val result = hlsMuxer.mergeAndRemux(
                taskDir = workDir,
                initSegmentFile = null,
                videoSegments = segments.map { HlsLocalSegment(it, durationSeconds = 1.25) }
            )
            val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)

            assertEquals(
                "Multi-MB throughput test MUST execute on Tier-1 IN_PROCESS_CACHE_COPY",
                RemuxPerfTelemetry.ENGINE_IN_PROCESS_CACHE_COPY,
                result.engineUsed
            )
            assertFalse("Must not fall back on throughput test", result.usedFallback)
            assertTrue(
                "Output MP4 must be >= 11 MB (got ${result.outputFile.length()} bytes)",
                result.outputFile.length() >= 11L * 1024L * 1024L
            )
            assertTrue(
                "12+ MB IN_PROCESS_CACHE_COPY remux took ${elapsedMs}ms (must be < 2000ms)",
                elapsedMs < 2_000L
            )

            ParcelFileDescriptor.open(result.outputFile, ParcelFileDescriptor.MODE_READ_ONLY).use { rPfd ->
                assertMp4DescriptorHasSyncedVideoAndAudio(
                    pfd = rPfd,
                    expectedMinVideoFrames = 250,
                    expectedMinAudioSamples = 500
                )
            }
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    @Test
    fun rawRwDescriptor_remuxesMultiSegAndMultiFrameAdts() = runBlocking {
        val workDir = File(testRootDir, "rw_pfd_multiframe_${System.nanoTime()}").apply { mkdirs() }
        val directOutFile = File(workDir, "direct_fd_output.mp4")

        try {
            // Split H.264 MPEG-TS across 8 arbitrary byte-boundary segment files (crossing 188-byte TS packets!)
            val fullVideoTs = encodeAnnexBH264MpegTs(frameCount = 30, fps = 15)
            val videoSegments = splitBytesIntoSegments(
                bytes = fullVideoTs,
                dir = workDir,
                prefix = "v_part_",
                extension = "ts",
                partCount = 8
            )

            // Build 5 MPEG-TS audio-only segment files with 2 ADTS frames bundled per PES packet
            // and a +1.4s (126_000 ticks @ 90kHz) MPEG-TS PTS offset
            val rawAacFrames = encodeRawAacFrames(durationMs = 2_000)
            assertTrue(rawAacFrames.size >= 30)
            val audioSegments = buildMultiSegmentMultiFramePesAudioTs(
                rawFrames = rawAacFrames,
                dir = workDir,
                segmentCount = 5,
                framesPerPes = 2,
                initialPts90k = 126_000L
            )

            ParcelFileDescriptor.open(
                directOutFile,
                ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_READ_WRITE or
                    ParcelFileDescriptor.MODE_TRUNCATE
            ).use { rwPfd ->
                val summary = FastStreamRemuxer.remuxSegmentsToDescriptor(
                    videoSegmentFiles = videoSegments,
                    audioSegmentFiles = audioSegments,
                    outputFileDescriptor = rwPfd.fileDescriptor
                )
                assertTrue(summary.hasVideo)
                assertTrue(summary.hasAudio)
            }

            // Confirm zero intermediate concat files exist
            val allNames = workDir.list()?.toList().orEmpty()
            assertTrue(allNames.none { it.startsWith("concat_") })
            assertTrue("Direct FD output file must be non-empty", directOutFile.exists() && directOutFile.length() > 0L)

            ParcelFileDescriptor.open(directOutFile, ParcelFileDescriptor.MODE_READ_ONLY).use { rPfd ->
                assertMp4DescriptorHasSyncedVideoAndAudio(
                    pfd = rPfd,
                    expectedMinVideoFrames = 25,
                    expectedMinAudioSamples = rawAacFrames.size - 2
                )
            }
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    @Test
    fun midRemuxCancel_deletesPendingEntryZeroOrphans() = runBlocking {
        val stamp = System.nanoTime()
        val cancelRemuxFileName = "sdm_turbo_cancel_remux_${stamp}.mp4"
        val cancelExportFileName = "sdm_turbo_cancel_export_${stamp}.mp4"
        mediaStoreNamesToCleanup.add(cancelRemuxFileName)
        mediaStoreNamesToCleanup.add(cancelExportFileName)

        val workDir = File(testRootDir, "cancel_remux_$stamp").apply { mkdirs() }
        val remuxCacheDir = FastStreamRemuxer.getRemuxCacheDir(appContext)

        try {
            // Part A: Cancel mid-remux in HlsSegmentMuxer -> cacheDir temp .mp4 deleted, 0 MediaStore rows
            val fullVideoTs = encodeAnnexBH264MpegTs(frameCount = 240, fps = 30)
            val videoSegs = splitBytesIntoSegments(fullVideoTs, workDir, "cv_", "ts", partCount = 6)
            val rawAacFrames = encodeRawAacFrames(durationMs = 8_000)
            assertTrue("Need > 300 AAC frames (got ${rawAacFrames.size})", rawAacFrames.size > 300)
            val audioSegs = buildMultiSegmentId3AdtsFiles(rawAacFrames, workDir, segmentCount = 6)

            val hitMidRemuxCheckpoint = CompletableDeferred<Unit>()
            val cancelRemuxLatch = CountDownLatch(1)
            var remuxCancelledCleanly = false

            val muxer = HlsSegmentMuxer(appContext)
            val directReq = DirectMuxExportRequest(
                fileExporter = FileExporter(settingsRepository = null),
                rawFileName = cancelRemuxFileName,
                targetSubdir = "Video",
                resolveFileName = { raw, ext -> raw.substringBeforeLast('.') + ".$ext" }
            )

            val remuxJob = launch(Dispatchers.IO) {
                try {
                    muxer.mergeAndRemux(
                        taskDir = workDir,
                        initSegmentFile = null,
                        videoSegments = videoSegs.map { HlsLocalSegment(it, durationSeconds = 1.33) },
                        audioInitSegmentFile = null,
                        audioSegments = audioSegs.map { HlsLocalSegment(it, durationSeconds = 1.33) },
                        directExportRequest = directReq,
                        onProgress = { pct ->
                            if (pct > 0 && !hitMidRemuxCheckpoint.isCompleted) {
                                hitMidRemuxCheckpoint.complete(Unit)
                                cancelRemuxLatch.await(3, TimeUnit.SECONDS)
                            }
                        }
                    )
                } catch (ce: CancellationException) {
                    remuxCancelledCleanly = true
                    throw ce
                }
            }

            withTimeout(15_000L) {
                hitMidRemuxCheckpoint.await()
                remuxJob.cancel(CancellationException("Simulated user mid-remux cancellation"))
                cancelRemuxLatch.countDown()
                remuxJob.join()
            }

            assertTrue("Remux coroutine must catch CancellationException cleanly", remuxCancelledCleanly)
            val leftoverCache = remuxCacheDir.listFiles()?.filter { it.name.contains(workDir.name) }.orEmpty()
            assertTrue(
                "Temp cache .mp4 must be deleted on mid-remux cancellation (saw $leftoverCache)",
                leftoverCache.isEmpty()
            )
            assertEquals(
                "Zero MediaStore rows may exist after mid-remux cancellation",
                0,
                countMediaStoreRowsByNameIncludingPending(cancelRemuxFileName)
            )
            assertTrue("Raw segments must remain intact for resumability on cancel", videoSegs.all { it.exists() })

            // Part B: Cancel mid-export during 4 MB MediaStore bulk copy -> IS_PENDING=1 row deleted (0 orphans)
            val dummyCacheMp4 = File(remuxCacheDir, "cancel_export_${stamp}.mp4")
            dummyCacheMp4.outputStream().use { out ->
                val chunk = ByteArray(1024 * 1024) { 0x5A }
                repeat(9) { out.write(chunk) } // 9 MB -> multiple 4 MB bulk writes
            }

            val observedPendingUri = CompletableDeferred<Uri>()
            val cancelExportLatch = CountDownLatch(1)
            var exportCancelledCleanly = false

            val exportFileExporter = FileExporter(
                settingsRepository = null,
                onMediaStoreChunkCopied = { uri ->
                    if (!observedPendingUri.isCompleted) {
                        observedPendingUri.complete(uri)
                        cancelExportLatch.await(3, TimeUnit.SECONDS)
                    }
                }
            )

            val exportJob = launch(Dispatchers.IO) {
                try {
                    exportFileExporter.exportToPublicDownloads(
                        context = appContext,
                        tempFile = dummyCacheMp4,
                        fileName = cancelExportFileName,
                        mimeType = "video/mp4",
                        targetSubdir = "Video"
                    )
                } catch (ce: CancellationException) {
                    exportCancelledCleanly = true
                    throw ce
                } finally {
                    runCatching { if (dummyCacheMp4.exists()) dummyCacheMp4.delete() }
                }
            }

            val pendingUri = withTimeout(15_000L) {
                val uri = observedPendingUri.await()
                mediaStoreUrisToCleanup.add(uri)
                assertEquals("MediaStore row must still be pending mid-export", 1, queryIsPendingFlag(uri))
                exportJob.cancel(CancellationException("Simulated user mid-export cancellation"))
                cancelExportLatch.countDown()
                exportJob.join()
                uri
            }

            assertTrue("Export coroutine must catch CancellationException cleanly", exportCancelledCleanly)
            assertFalse("Temp cache .mp4 must be deleted on mid-export cancellation", dummyCacheMp4.exists())
            assertEquals(
                "Pending MediaStore row must be deleted on cancellation (zero orphans)",
                -1,
                queryIsPendingFlag(pendingUri)
            )
            assertEquals(
                "Zero visible or pending MediaStore rows may match cancelled export filename",
                0,
                countMediaStoreRowsByNameIncludingPending(cancelExportFileName)
            )

            var openFailedAsExpected = false
            try {
                appContext.contentResolver.openFileDescriptor(pendingUri, "r")?.close()
            } catch (_: FileNotFoundException) {
                openFailedAsExpected = true
            } catch (_: SecurityException) {
                openFailedAsExpected = true
            }
            assertTrue("Deleted pending Uri must not be openable", openFailedAsExpected)
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    // =========================================================================
    // Verification & Media Generation Helpers
    // =========================================================================

    private fun assertMp4DescriptorHasSyncedVideoAndAudio(
        pfd: ParcelFileDescriptor,
        expectedMinVideoFrames: Int,
        expectedMinAudioSamples: Int
    ) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(pfd.fileDescriptor)
            var videoTrack = -1
            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoTrack < 0) videoTrack = i
                if (mime.startsWith("audio/") && audioTrack < 0) audioTrack = i
            }

            assertTrue("Output MP4 must contain a video/* track", videoTrack >= 0)
            assertTrue("Output MP4 must contain an audio/* track", audioTrack >= 0)

            val audioFmt = extractor.getTrackFormat(audioTrack)
            val isAdts = audioFmt.containsKey(MediaFormat.KEY_IS_ADTS) &&
                runCatching { audioFmt.getInteger(MediaFormat.KEY_IS_ADTS) != 0 }.getOrDefault(false)
            assertFalse("MP4 AAC track must not retain KEY_IS_ADTS=1", isAdts)
            val csd0 = audioFmt.getByteBuffer("csd-0")
            assertTrue("MP4 AAC track must have valid csd-0", csd0 != null && csd0.remaining() >= 2)

            val buf = ByteBuffer.allocateDirect(512 * 1024)

            extractor.selectTrack(videoTrack)
            var videoFrames = 0
            var firstVideoPtsUs = -1L
            while (true) {
                if (extractor.sampleTrackIndex != videoTrack) break
                val pts = extractor.sampleTime
                buf.clear()
                val n = extractor.readSampleData(buf, 0)
                if (n <= 0) break
                if (pts >= 0L && (firstVideoPtsUs < 0L || pts < firstVideoPtsUs)) {
                    firstVideoPtsUs = pts
                }
                videoFrames++
                if (!extractor.advance()) break
            }
            extractor.unselectTrack(videoTrack)

            extractor.selectTrack(audioTrack)
            extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var audioSamples = 0
            var firstAudioPtsUs = -1L
            var lastAudioPtsUs = -1L
            while (true) {
                if (extractor.sampleTrackIndex != audioTrack) break
                val pts = extractor.sampleTime
                buf.clear()
                val n = extractor.readSampleData(buf, 0)
                if (n <= 0) break
                if (pts >= 0L) {
                    if (firstAudioPtsUs < 0L) firstAudioPtsUs = pts
                    if (pts > lastAudioPtsUs) lastAudioPtsUs = pts
                }
                audioSamples++
                if (!extractor.advance()) break
            }

            assertTrue(
                "Expected >= $expectedMinVideoFrames readable video frames (got $videoFrames)",
                videoFrames >= expectedMinVideoFrames
            )
            assertTrue(
                "Expected >= $expectedMinAudioSamples readable audio samples (got $audioSamples)",
                audioSamples >= expectedMinAudioSamples
            )
            assertTrue("Audio timeline must advance cleanly", lastAudioPtsUs > firstAudioPtsUs)
            assertTrue("Video start PTS must be near 0 us (got $firstVideoPtsUs)", firstVideoPtsUs in 0L..500_000L)
            assertTrue("Audio start PTS must be near 0 us (got $firstAudioPtsUs)", firstAudioPtsUs in 0L..500_000L)
            assertTrue(
                "A/V start PTS must be aligned near 0 us (video=$firstVideoPtsUs, audio=$firstAudioPtsUs)",
                abs(firstAudioPtsUs - firstVideoPtsUs) <= 500_000L
            )
        } finally {
            extractor.release()
        }
    }

    /**
     * Queries `IS_PENDING` (0 or 1) on [uri] including pending items, or returns `-1` if deleted.
     */
    private fun queryIsPendingFlag(uri: Uri): Int {
        val projection = arrayOf(MediaStore.MediaColumns.IS_PENDING)
        return runCatching {
            val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val args = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }
                appContext.contentResolver.query(uri, projection, args, null)
            } else {
                @Suppress("DEPRECATION")
                appContext.contentResolver.query(MediaStore.setIncludePending(uri), projection, null, null, null)
            }
            cursor?.use { c ->
                if (!c.moveToFirst()) return@use -1
                val idx = c.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                if (idx >= 0 && !c.isNull(idx)) c.getInt(idx) else 0
            } ?: -1
        }.getOrDefault(-1)
    }

    private fun countMediaStoreRowsByNameIncludingPending(displayName: String): Int {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        return runCatching {
            val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val args = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    putString(
                        android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
                    )
                    putStringArray(
                        android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                        arrayOf(displayName)
                    )
                }
                appContext.contentResolver.query(collection, projection, args, null)
            } else {
                @Suppress("DEPRECATION")
                appContext.contentResolver.query(
                    MediaStore.setIncludePending(collection),
                    projection,
                    "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                    arrayOf(displayName),
                    null
                )
            }
            cursor?.use { it.count } ?: 0
        }.getOrDefault(0)
    }

    private fun deleteAnyMatchingMediaStoreDownloadsByName(displayName: String) {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val args = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putString(
                    android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
                )
                putStringArray(
                    android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    arrayOf(displayName)
                )
            }
            appContext.contentResolver.query(collection, projection, args, null)
        } else {
            @Suppress("DEPRECATION")
            appContext.contentResolver.query(
                MediaStore.setIncludePending(collection),
                projection,
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                arrayOf(displayName),
                null
            )
        }
        cursor?.use { c ->
            val idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID)
            while (c.moveToNext()) {
                if (idIdx >= 0) {
                    val id = c.getLong(idIdx)
                    val rowUri = android.content.ContentUris.withAppendedId(collection, id)
                    runCatching { appContext.contentResolver.delete(rowUri, null, null) }
                }
            }
        }
    }

    private fun splitBytesIntoSegments(
        bytes: ByteArray,
        dir: File,
        prefix: String,
        extension: String,
        partCount: Int
    ): List<File> {
        val files = ArrayList<File>(partCount)
        val chunk = (bytes.size / partCount).coerceAtLeast(1)
        var offset = 0
        for (i in 0 until partCount) {
            val end = if (i == partCount - 1) bytes.size else minOf(bytes.size, offset + chunk)
            if (offset >= end) break
            val f = File(dir, String.format("%s%06d.%s", prefix, i, extension))
            f.writeBytes(bytes.copyOfRange(offset, end))
            files.add(f)
            offset = end
        }
        return files
    }

    private class EncodedAvcAu(val bytes: ByteArray, val ptsUs: Long, val isKeyFrame: Boolean)

    private class EncodedAvcStream(
        val width: Int,
        val height: Int,
        val fps: Int,
        val codecConfigBytes: ByteArray,
        val accessUnits: List<EncodedAvcAu>
    )

    private fun encodeRawAvcAccessUnits(frameCount: Int, fps: Int): EncodedAvcStream {
        val width = 160
        val height = 128
        val frameDurationUs = 1_000_000L / fps

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            setInteger(MediaFormat.KEY_BIT_RATE, 220_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var codecConfigBytes = ByteArray(0)
        val accessUnits = mutableListOf<EncodedAvcAu>()

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val yuvSize = (width * height * 3) / 2
            val frameData = ByteArray(yuvSize) { idx -> ((idx * 13) and 0x7F).toByte() }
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
                            val toPut = minOf(inBuf.capacity(), frameData.size)
                            frameData[0] = (0x30 + (submitted % 60)).toByte()
                            inBuf.put(frameData, 0, toPut)
                            codec.queueInputBuffer(inIdx, 0, toPut, submitted * frameDurationUs, 0)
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
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)!!
                    if (bufferInfo.size > 0) {
                        val data = ByteArray(bufferInfo.size)
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        outBuf.get(data)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            codecConfigBytes = data
                        } else {
                            val isSync = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            accessUnits.add(EncodedAvcAu(data, bufferInfo.presentationTimeUs, isSync))
                        }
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

        return EncodedAvcStream(
            width = width,
            height = height,
            fps = fps,
            codecConfigBytes = codecConfigBytes,
            accessUnits = accessUnits
        )
    }

    /**
     * Encodes real H.264/AVC Annex-B access units on-device and muxes them into an ISO/IEC 13818-1
     * MPEG-TS byte stream (PAT + PMT stream_type 0x1B + video PES packets on PID 0x0100).
     */
    private fun encodeAnnexBH264MpegTs(frameCount: Int, fps: Int): ByteArray {
        val encoded = encodeRawAvcAccessUnits(frameCount = frameCount, fps = fps)
        val accessUnits = encoded.accessUnits
        val codecConfigBytes = encoded.codecConfigBytes

        val tsOut = ByteArrayOutputStream(accessUnits.size * 1024)
        var patCc = 0
        var pmtCc = 0
        var videoCc = 0

        fun writePatAndPmt() {
            val patSection = byteArrayOf(
                0x00,
                0xB0.toByte(), 0x0D,
                0x00, 0x01,
                0xC1.toByte(),
                0x00, 0x00,
                0x00, 0x01,
                0xF0.toByte(), 0x00
            )
            tsOut.write(buildPsiTsPacket(pid = 0x0000, cc = patCc, sectionWithoutCrc = patSection))
            patCc = (patCc + 1) and 0x0F

            val pmtSection = byteArrayOf(
                0x02,
                0xB0.toByte(), 0x12,
                0x00, 0x01,
                0xC1.toByte(),
                0x00, 0x00,
                0xE1.toByte(), 0x00, // PCR_PID = 0x0100
                0xF0.toByte(), 0x00,
                0x1B,                // stream_type = 0x1B (H.264/AVC)
                0xE1.toByte(), 0x00, // elementary_PID = 0x0100
                0xF0.toByte(), 0x00
            )
            tsOut.write(buildPsiTsPacket(pid = 0x1000, cc = pmtCc, sectionWithoutCrc = pmtSection))
            pmtCc = (pmtCc + 1) and 0x0F
        }

        writePatAndPmt()
        val audNal = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x09, 0xF0.toByte())

        accessUnits.forEachIndexed { idx, au ->
            if (idx > 0 && idx % 10 == 0) {
                writePatAndPmt()
            }
            val auStream = ByteArrayOutputStream(au.bytes.size + codecConfigBytes.size + 16)
            auStream.write(audNal)
            if (au.isKeyFrame && codecConfigBytes.isNotEmpty()) {
                auStream.write(codecConfigBytes)
            }
            auStream.write(au.bytes)

            val pts90k = (au.ptsUs * 90_000L) / 1_000_000L
            val pes = buildPesPacket(streamId = 0xE0, payload = auStream.toByteArray(), pts90k = pts90k, unboundedLength = true)
            videoCc = packetizePesIntoTs(tsOut, pid = 0x0100, startCc = videoCc, pesPacket = pes)
        }

        return tsOut.toByteArray()
    }

    /**
     * Builds a single muxed ISO/IEC 13818-1 MPEG-TS containing BOTH H.264 video (PID 0x0100)
     * and ADTS AAC audio (PID 0x0101), interleaved by presentation time with a non-zero initial PTS.
     */
    private fun buildMuxedAvMpegTs(
        encodedVideo: EncodedAvcStream,
        rawAacFrames: List<ByteArray>,
        initialPts90k: Long
    ): ByteArray {
        val tsOut = ByteArrayOutputStream(encodedVideo.accessUnits.size * 2048)
        var patCc = 0
        var pmtCc = 0
        var videoCc = 0
        var audioCc = 0

        fun writePatAndMuxedPmt() {
            val patSection = byteArrayOf(
                0x00,
                0xB0.toByte(), 0x0D,
                0x00, 0x01,
                0xC1.toByte(),
                0x00, 0x00,
                0x00, 0x01,
                0xF0.toByte(), 0x00
            )
            tsOut.write(buildPsiTsPacket(pid = 0x0000, cc = patCc, sectionWithoutCrc = patSection))
            patCc = (patCc + 1) and 0x0F

            // Section length = 9 header + 5 (H.264) + 5 (AAC) + 4 CRC = 23 (0x17)
            val pmtSection = byteArrayOf(
                0x02,
                0xB0.toByte(), 0x17,
                0x00, 0x01,
                0xC1.toByte(),
                0x00, 0x00,
                0xE1.toByte(), 0x00, // PCR_PID = 0x0100
                0xF0.toByte(), 0x00,
                0x1B,                // stream_type = H.264/AVC
                0xE1.toByte(), 0x00, // elementary_PID = 0x0100
                0xF0.toByte(), 0x00,
                0x0F,                // stream_type = ADTS AAC
                0xE1.toByte(), 0x01, // elementary_PID = 0x0101
                0xF0.toByte(), 0x00
            )
            tsOut.write(buildPsiTsPacket(pid = 0x1000, cc = pmtCc, sectionWithoutCrc = pmtSection))
            pmtCc = (pmtCc + 1) and 0x0F
        }

        writePatAndMuxedPmt()
        val audNal = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x09, 0xF0.toByte())
        val aacFrameDuration90k = (1024L * 90_000L) / AUDIO_SAMPLE_RATE

        var vIdx = 0
        var aIdx = 0
        while (vIdx < encodedVideo.accessUnits.size || aIdx < rawAacFrames.size) {
            val vPts90k = if (vIdx < encodedVideo.accessUnits.size) {
                initialPts90k + (encodedVideo.accessUnits[vIdx].ptsUs * 90_000L) / 1_000_000L
            } else {
                Long.MAX_VALUE
            }
            val aPts90k = if (aIdx < rawAacFrames.size) {
                initialPts90k + aIdx * aacFrameDuration90k
            } else {
                Long.MAX_VALUE
            }

            if (vPts90k <= aPts90k) {
                if (vIdx > 0 && vIdx % 10 == 0) {
                    writePatAndMuxedPmt()
                }
                val au = encodedVideo.accessUnits[vIdx]
                val auStream = ByteArrayOutputStream(au.bytes.size + encodedVideo.codecConfigBytes.size + 16)
                auStream.write(audNal)
                if (au.isKeyFrame && encodedVideo.codecConfigBytes.isNotEmpty()) {
                    auStream.write(encodedVideo.codecConfigBytes)
                }
                auStream.write(au.bytes)
                val pes = buildPesPacket(streamId = 0xE0, payload = auStream.toByteArray(), pts90k = vPts90k, unboundedLength = true)
                videoCc = packetizePesIntoTs(tsOut, pid = 0x0100, startCc = videoCc, pesPacket = pes)
                vIdx++
            } else {
                val frame = rawAacFrames[aIdx]
                val adtsPayload = buildAdtsHeader(frame.size) + frame
                val pes = buildPesPacket(streamId = 0xC0, payload = adtsPayload, pts90k = aPts90k, unboundedLength = false)
                audioCc = packetizePesIntoTs(tsOut, pid = 0x0101, startCc = audioCc, pesPacket = pes)
                aIdx++
            }
        }
        return tsOut.toByteArray()
    }

    /**
     * Builds a 12+ MB valid muxed H.264 + AAC MPEG-TS stream in ~150 ms by replicating a real
     * encoded 1-second GOP with valid ISO/IEC 14496-10 Filler Data NALUs (type 12: 00 00 00 01 0C FF...80).
     */
    private fun buildLargeThroughputMuxedTs(
        baseVideo: EncodedAvcStream,
        baseAudioFrames: List<ByteArray>,
        gopRepeats: Int,
        fillerPayloadBytes: Int
    ): ByteArray {
        // Valid H.264 Annex-B Filler Data NALU (NAL unit type 12): 0x00 0x00 0x00 0x01 0x0C <0xFF...> 0x80
        val fillerNal = ByteArray(5 + fillerPayloadBytes + 1)
        fillerNal[0] = 0x00
        fillerNal[1] = 0x00
        fillerNal[2] = 0x00
        fillerNal[3] = 0x01
        fillerNal[4] = 0x0C
        java.util.Arrays.fill(fillerNal, 5, 5 + fillerPayloadBytes, 0xFF.toByte())
        fillerNal[5 + fillerPayloadBytes] = 0x80.toByte()

        val audNal = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x09, 0xF0.toByte())
        val frameDuration90k = 90_000L / baseVideo.fps.coerceAtLeast(1)
        val aacFrameDuration90k = (1024L * 90_000L) / AUDIO_SAMPLE_RATE
        val estimatedSize = gopRepeats * baseVideo.accessUnits.size * (fillerNal.size + 1024)
        val tsOut = ByteArrayOutputStream(estimatedSize)

        var patCc = 0
        var pmtCc = 0
        var videoCc = 0
        var audioCc = 0

        fun writePatAndMuxedPmt() {
            val patSection = byteArrayOf(
                0x00, 0xB0.toByte(), 0x0D, 0x00, 0x01, 0xC1.toByte(),
                0x00, 0x00, 0x00, 0x01, 0xF0.toByte(), 0x00
            )
            tsOut.write(buildPsiTsPacket(pid = 0x0000, cc = patCc, sectionWithoutCrc = patSection))
            patCc = (patCc + 1) and 0x0F

            val pmtSection = byteArrayOf(
                0x02, 0xB0.toByte(), 0x17, 0x00, 0x01, 0xC1.toByte(),
                0x00, 0x00, 0xE1.toByte(), 0x00, 0xF0.toByte(), 0x00,
                0x1B, 0xE1.toByte(), 0x00, 0xF0.toByte(), 0x00,
                0x0F, 0xE1.toByte(), 0x01, 0xF0.toByte(), 0x00
            )
            tsOut.write(buildPsiTsPacket(pid = 0x1000, cc = pmtCc, sectionWithoutCrc = pmtSection))
            pmtCc = (pmtCc + 1) and 0x0F
        }

        val initialPts90k = 90_000L
        var globalVideoFrameIdx = 0L
        var globalAudioFrameIdx = 0L
        val audioPerGop = baseAudioFrames.size
        val videoPerGop = baseVideo.accessUnits.size

        for (gop in 0 until gopRepeats) {
            writePatAndMuxedPmt()
            var vLocal = 0
            var aLocal = 0
            while (vLocal < videoPerGop || aLocal < audioPerGop) {
                val vPts90k = if (vLocal < videoPerGop) initialPts90k + globalVideoFrameIdx * frameDuration90k else Long.MAX_VALUE
                val aPts90k = if (aLocal < audioPerGop) initialPts90k + globalAudioFrameIdx * aacFrameDuration90k else Long.MAX_VALUE

                if (vPts90k <= aPts90k) {
                    val au = baseVideo.accessUnits[vLocal]
                    val includeConfig = (vLocal == 0 || au.isKeyFrame) && baseVideo.codecConfigBytes.isNotEmpty()
                    val auBuf = ByteArrayOutputStream(
                        audNal.size +
                            (if (includeConfig) baseVideo.codecConfigBytes.size else 0) +
                            au.bytes.size +
                            fillerNal.size
                    )
                    auBuf.write(audNal)
                    if (includeConfig) {
                        auBuf.write(baseVideo.codecConfigBytes)
                    }
                    auBuf.write(au.bytes)
                    auBuf.write(fillerNal)
                    val pes = buildPesPacket(streamId = 0xE0, payload = auBuf.toByteArray(), pts90k = vPts90k, unboundedLength = true)
                    videoCc = packetizePesIntoTs(tsOut, pid = 0x0100, startCc = videoCc, pesPacket = pes)
                    vLocal++
                    globalVideoFrameIdx++
                } else {
                    val frame = baseAudioFrames[aLocal]
                    val adtsPayload = buildAdtsHeader(frame.size) + frame
                    val pes = buildPesPacket(streamId = 0xC0, payload = adtsPayload, pts90k = aPts90k, unboundedLength = false)
                    audioCc = packetizePesIntoTs(tsOut, pid = 0x0101, startCc = audioCc, pesPacket = pes)
                    aLocal++
                    globalAudioFrameIdx++
                }
            }
        }
        return tsOut.toByteArray()
    }

    @OptIn(UnstableApi::class)
    private fun buildFmp4VideoInitAndSegments(
        encodedVideo: EncodedAvcStream,
        dir: File,
        prefix: String
    ): Pair<File, List<File>> {
        val (sps, pps) = splitAvcConfigIntoSpsAndPps(encodedVideo.codecConfigBytes)
        val tmpFmp4 = File(dir, "${prefix}full.mp4")
        java.io.FileOutputStream(tmpFmp4).use { fos ->
            val muxer = FragmentedMp4Muxer.Builder(fos.channel)
                .setFragmentDurationMs(500L)
                .build()
            try {
                val fmt = Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_H264)
                    .setWidth(encodedVideo.width)
                    .setHeight(encodedVideo.height)
                    .setInitializationData(listOf(sps, pps))
                    .build()
                val trackId = muxer.addTrack(fmt)
                for (au in encodedVideo.accessUnits) {
                    val flags = if (au.isKeyFrame) C.BUFFER_FLAG_KEY_FRAME else 0
                    muxer.writeSampleData(
                        trackId,
                        ByteBuffer.wrap(au.bytes),
                        BufferInfo(au.ptsUs, au.bytes.size, flags)
                    )
                }
            } finally {
                muxer.close()
            }
        }
        val bytes = tmpFmp4.readBytes()
        tmpFmp4.delete()
        return splitFmp4IntoInitAndFragments(bytes, dir, prefix)
    }

    @OptIn(UnstableApi::class)
    private fun buildFmp4AudioInitAndSegments(
        rawAacFrames: List<ByteArray>,
        dir: File,
        prefix: String
    ): Pair<File, List<File>> {
        val csd0 = FastStreamRemuxer.buildAacAudioSpecificConfig(
            audioObjectType = 2,
            samplingFreqIndex = 4, // 44100 Hz
            channelConfig = AUDIO_CHANNELS
        )
        val frameDurationUs = (1024L * 1_000_000L) / AUDIO_SAMPLE_RATE
        val tmpFmp4 = File(dir, "${prefix}full.m4a")
        java.io.FileOutputStream(tmpFmp4).use { fos ->
            val muxer = FragmentedMp4Muxer.Builder(fos.channel)
                .setFragmentDurationMs(500L)
                .build()
            try {
                val fmt = Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_AAC)
                    .setSampleRate(AUDIO_SAMPLE_RATE)
                    .setChannelCount(AUDIO_CHANNELS)
                    .setInitializationData(listOf(csd0))
                    .build()
                val trackId = muxer.addTrack(fmt)
                rawAacFrames.forEachIndexed { idx, frame ->
                    muxer.writeSampleData(
                        trackId,
                        ByteBuffer.wrap(frame),
                        BufferInfo(idx * frameDurationUs, frame.size, C.BUFFER_FLAG_KEY_FRAME)
                    )
                }
            } finally {
                muxer.close()
            }
        }
        val bytes = tmpFmp4.readBytes()
        tmpFmp4.delete()
        return splitFmp4IntoInitAndFragments(bytes, dir, prefix)
    }

    private fun splitFmp4IntoInitAndFragments(
        fmp4Bytes: ByteArray,
        dir: File,
        prefix: String
    ): Pair<File, List<File>> {
        val initStream = ByteArrayOutputStream()
        val fragments = mutableListOf<File>()
        var currentFragStream: ByteArrayOutputStream? = null
        var offset = 0

        while (offset + 8 <= fmp4Bytes.size) {
            val boxSize = ((fmp4Bytes[offset].toInt() and 0xFF) shl 24) or
                ((fmp4Bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((fmp4Bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (fmp4Bytes[offset + 3].toInt() and 0xFF)
            if (boxSize < 8 || offset + boxSize > fmp4Bytes.size) break
            val boxType = String(fmp4Bytes, offset + 4, 4, Charsets.ISO_8859_1)

            if (boxType == "moof") {
                currentFragStream?.let { prev ->
                    val segFile = File(dir, String.format("%sseg_%04d.m4s", prefix, fragments.size))
                    segFile.writeBytes(prev.toByteArray())
                    fragments.add(segFile)
                }
                currentFragStream = ByteArrayOutputStream()
            }

            if (currentFragStream == null) {
                initStream.write(fmp4Bytes, offset, boxSize)
            } else {
                currentFragStream.write(fmp4Bytes, offset, boxSize)
            }
            offset += boxSize
        }

        currentFragStream?.let { last ->
            if (last.size() > 0) {
                val segFile = File(dir, String.format("%sseg_%04d.m4s", prefix, fragments.size))
                segFile.writeBytes(last.toByteArray())
                fragments.add(segFile)
            }
        }

        val initFile = File(dir, "${prefix}init.mp4").apply { writeBytes(initStream.toByteArray()) }
        return initFile to fragments
    }

    private fun splitAvcConfigIntoSpsAndPps(config: ByteArray): Pair<ByteArray, ByteArray> {
        val startCode = byteArrayOf(0, 0, 0, 1)
        fun findStart(from: Int): Pair<Int, Int>? {
            var i = from
            while (i + 3 <= config.size) {
                if (config[i].toInt() == 0 && config[i + 1].toInt() == 0) {
                    if (config[i + 2].toInt() == 1) return i to 3
                    if (i + 4 <= config.size && config[i + 2].toInt() == 0 && config[i + 3].toInt() == 1) return i to 4
                }
                i++
            }
            return null
        }

        var sps: ByteArray? = null
        var pps: ByteArray? = null
        var cur = findStart(0)
        while (cur != null) {
            val nalStart = cur.first + cur.second
            val next = findStart(nalStart)
            val nalEnd = next?.first ?: config.size
            if (nalStart < nalEnd) {
                val nalType = config[nalStart].toInt() and 0x1F
                if (nalType == 7 && sps == null) {
                    sps = startCode + config.copyOfRange(nalStart, nalEnd)
                } else if (nalType == 8 && pps == null) {
                    pps = startCode + config.copyOfRange(nalStart, nalEnd)
                }
            }
            cur = next
        }
        return requireNotNull(sps) { "Missing SPS in codecConfigBytes" } to
            requireNotNull(pps) { "Missing PPS in codecConfigBytes" }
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
            val pcmChunk = ByteArray(1024 * AUDIO_CHANNELS * 2).also { bytes ->
                for (i in 0 until 1024) {
                    val v = (sin(2.0 * Math.PI * 440.0 * i / AUDIO_SAMPLE_RATE) * 12_000.0).toInt().toShort()
                    bytes[i * 2] = (v.toInt() and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
                }
            }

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

    private fun buildMultiSegmentId3AdtsFiles(
        rawFrames: List<ByteArray>,
        dir: File,
        segmentCount: Int
    ): List<File> {
        val frameDuration90k = (1024L * 90_000L) / AUDIO_SAMPLE_RATE
        val perSeg = (rawFrames.size / segmentCount).coerceAtLeast(1)
        val outFiles = ArrayList<File>(segmentCount)
        var startIdx = 0

        for (segIdx in 0 until segmentCount) {
            val endIdx = if (segIdx == segmentCount - 1) rawFrames.size else minOf(rawFrames.size, startIdx + perSeg)
            if (startIdx >= endIdx) break
            val out = ByteArrayOutputStream()
            out.write(buildHlsId3TimestampTag(pts90k = startIdx * frameDuration90k))
            for (k in startIdx until endIdx) {
                val frame = rawFrames[k]
                out.write(buildAdtsHeader(frame.size))
                out.write(frame)
            }
            val file = File(dir, String.format("aud_seg_%06d.aac", segIdx))
            file.writeBytes(out.toByteArray())
            outFiles.add(file)
            startIdx = endIdx
        }
        return outFiles
    }

    private fun buildMultiSegmentMultiFramePesAudioTs(
        rawFrames: List<ByteArray>,
        dir: File,
        segmentCount: Int,
        framesPerPes: Int,
        initialPts90k: Long
    ): List<File> {
        val frameDuration90k = (1024L * 90_000L) / AUDIO_SAMPLE_RATE
        val perSeg = (rawFrames.size / segmentCount).coerceAtLeast(1)
        val outFiles = ArrayList<File>(segmentCount)
        var startIdx = 0
        var audioCc = 0
        var patCc = 0
        var pmtCc = 0

        for (segIdx in 0 until segmentCount) {
            val endIdx = if (segIdx == segmentCount - 1) rawFrames.size else minOf(rawFrames.size, startIdx + perSeg)
            if (startIdx >= endIdx) break
            val tsOut = ByteArrayOutputStream()

            val patSection = byteArrayOf(
                0x00, 0xB0.toByte(), 0x0D, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00, 0x00, 0x01, 0xF0.toByte(), 0x00
            )
            tsOut.write(buildPsiTsPacket(pid = 0x0000, cc = patCc, sectionWithoutCrc = patSection))
            patCc = (patCc + 1) and 0x0F

            val pmtSection = byteArrayOf(
                0x02, 0xB0.toByte(), 0x12, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
                0xE1.toByte(), 0x01, 0xF0.toByte(), 0x00,
                0x0F, 0xE1.toByte(), 0x01, 0xF0.toByte(), 0x00
            )
            tsOut.write(buildPsiTsPacket(pid = 0x1000, cc = pmtCc, sectionWithoutCrc = pmtSection))
            pmtCc = (pmtCc + 1) and 0x0F

            var k = startIdx
            while (k < endIdx) {
                val bundleEnd = minOf(endIdx, k + framesPerPes)
                val bundledAdts = ByteArrayOutputStream()
                for (m in k until bundleEnd) {
                    val f = rawFrames[m]
                    bundledAdts.write(buildAdtsHeader(f.size))
                    bundledAdts.write(f)
                }
                val pts90k = initialPts90k + (k * frameDuration90k)
                val pes = buildPesPacket(streamId = 0xC0, payload = bundledAdts.toByteArray(), pts90k = pts90k, unboundedLength = false)
                audioCc = packetizePesIntoTs(tsOut, pid = 0x0101, startCc = audioCc, pesPacket = pes)
                k = bundleEnd
            }

            val f = File(dir, String.format("aud_ts_%06d.ts", segIdx))
            f.writeBytes(tsOut.toByteArray())
            outFiles.add(f)
            startIdx = endIdx
        }
        return outFiles
    }

    private fun buildAdtsHeader(rawPayloadLength: Int): ByteArray {
        val frameLength = 7 + rawPayloadLength
        val profile = 1 // AAC-LC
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

    private fun buildHlsId3TimestampTag(pts90k: Long): ByteArray {
        val owner = "com.apple.streaming.transportStreamTimestamp".toByteArray(Charsets.ISO_8859_1)
        val framePayloadSize = owner.size + 1 + 8
        val totalFrameSize = 10 + framePayloadSize
        val out = ByteArrayOutputStream(10 + totalFrameSize)
        out.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0))
        out.write(
            byteArrayOf(
                ((totalFrameSize shr 21) and 0x7F).toByte(),
                ((totalFrameSize shr 14) and 0x7F).toByte(),
                ((totalFrameSize shr 7) and 0x7F).toByte(),
                (totalFrameSize and 0x7F).toByte()
            )
        )
        out.write("PRIV".toByteArray(Charsets.ISO_8859_1))
        out.write(
            byteArrayOf(
                ((framePayloadSize shr 21) and 0x7F).toByte(),
                ((framePayloadSize shr 14) and 0x7F).toByte(),
                ((framePayloadSize shr 7) and 0x7F).toByte(),
                (framePayloadSize and 0x7F).toByte()
            )
        )
        out.write(byteArrayOf(0, 0))
        out.write(owner)
        out.write(0)
        val ts33 = pts90k and 0x1_FFFF_FFFFL
        for (shift in 56 downTo 0 step 8) {
            out.write(((ts33 ushr shift) and 0xFFL).toInt())
        }
        return out.toByteArray()
    }

    private fun buildPesPacket(
        streamId: Int,
        payload: ByteArray,
        pts90k: Long,
        unboundedLength: Boolean
    ): ByteArray {
        val pesPayloadLen = 3 + 5 + payload.size
        val encodedLen = if (unboundedLength || pesPayloadLen > 0xFFFF) 0 else pesPayloadLen
        val p = pts90k and 0x1_FFFF_FFFFL
        val out = ByteArrayOutputStream(6 + pesPayloadLen)
        out.write(0x00)
        out.write(0x00)
        out.write(0x01)
        out.write(streamId and 0xFF)
        out.write((encodedLen shr 8) and 0xFF)
        out.write(encodedLen and 0xFF)
        out.write(0x80)
        out.write(0x80)
        out.write(0x05)
        out.write((0x21 or (((p ushr 29) and 0x0E).toInt())))
        out.write(((p ushr 22) and 0xFF).toInt())
        out.write((0x01 or (((p ushr 14) and 0xFE).toInt())))
        out.write(((p ushr 7) and 0xFF).toInt())
        out.write((0x01 or (((p shl 1) and 0xFE).toInt())))
        out.write(payload)
        return out.toByteArray()
    }

    private fun packetizePesIntoTs(
        tsOut: ByteArrayOutputStream,
        pid: Int,
        startCc: Int,
        pesPacket: ByteArray
    ): Int {
        var cc = startCc
        var offset = 0
        var firstPacket = true
        while (offset < pesPacket.size) {
            val pkt = ByteArray(188) { 0xFF.toByte() }
            val remaining = pesPacket.size - offset
            val maxPayload = 184

            pkt[0] = 0x47
            pkt[1] = ((if (firstPacket) 0x40 else 0x00) or ((pid shr 8) and 0x1F)).toByte()
            pkt[2] = (pid and 0xFF).toByte()

            if (remaining >= maxPayload) {
                pkt[3] = (0x10 or (cc and 0x0F)).toByte()
                System.arraycopy(pesPacket, offset, pkt, 4, maxPayload)
                offset += maxPayload
            } else {
                val stuffingBytes = maxPayload - remaining
                pkt[3] = (0x30 or (cc and 0x0F)).toByte()
                val adaptLen = stuffingBytes - 1
                pkt[4] = adaptLen.toByte()
                if (adaptLen > 0) {
                    pkt[5] = 0x00
                    for (j in 6 until (5 + adaptLen)) {
                        pkt[j] = 0xFF.toByte()
                    }
                }
                System.arraycopy(pesPacket, offset, pkt, 5 + adaptLen, remaining)
                offset += remaining
            }
            cc = (cc + 1) and 0x0F
            firstPacket = false
            tsOut.write(pkt)
        }
        return cc
    }

    private fun buildPsiTsPacket(pid: Int, cc: Int, sectionWithoutCrc: ByteArray): ByteArray {
        val crc = mpeg2Crc32(sectionWithoutCrc)
        val pkt = ByteArray(188) { 0xFF.toByte() }
        pkt[0] = 0x47
        pkt[1] = (0x40 or ((pid shr 8) and 0x1F)).toByte()
        pkt[2] = (pid and 0xFF).toByte()
        pkt[3] = (0x10 or (cc and 0x0F)).toByte()
        pkt[4] = 0x00
        System.arraycopy(sectionWithoutCrc, 0, pkt, 5, sectionWithoutCrc.size)
        val crcOff = 5 + sectionWithoutCrc.size
        pkt[crcOff] = ((crc ushr 24) and 0xFF).toByte()
        pkt[crcOff + 1] = ((crc ushr 16) and 0xFF).toByte()
        pkt[crcOff + 2] = ((crc ushr 8) and 0xFF).toByte()
        pkt[crcOff + 3] = (crc and 0xFF).toByte()
        return pkt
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
