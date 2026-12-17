package com.sdm.speeddownloadmanager

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.engine.ExportedFileInfo
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.muxer.MuxContainer
import com.sdm.speeddownloadmanager.engine.muxer.NativeMp4Muxer
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloader
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamRequest
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamStage
import com.sdm.speeddownloadmanager.engine.muxer.StreamSourceSpec
import okhttp3.OkHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class NativeMp4MuxerInstrumentedTest {

    private lateinit var appContext: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        tempDir = File(appContext.cacheDir, "sdm_native_muxer_test_${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        runCatching { tempDir.deleteRecursively() }
    }

    @Test
    fun muxVideoAndAudio_producesValidMp4WithPlayableVideoAndAudioTracks() = runBlocking {
        val videoOnlyFile = File(tempDir, "synthetic_video.mp4")
        val audioOnlyFile = File(tempDir, "synthetic_audio.mp4")
        val muxedOutputFile = File(tempDir, "muxed_output.mp4")

        synthesizeH264VideoMp4(outputFile = videoOnlyFile, frameCount = 24)
        synthesizeAacAudioMp4(outputFile = audioOnlyFile, durationMs = 1_600)

        assertTrue("Synthetic video input must exist and be non-empty", videoOnlyFile.length() > 0L)
        assertTrue("Synthetic audio input must exist and be non-empty", audioOnlyFile.length() > 0L)

        assertEquals(
            MuxContainer.MP4,
            NativeMp4Muxer.inspectContainerForFiles(videoOnlyFile, audioOnlyFile)
        )

        val progressEvents = mutableListOf<Float>()
        val result = NativeMp4Muxer.muxVideoAndAudio(
            videoFile = videoOnlyFile,
            audioFile = audioOnlyFile,
            outputFile = muxedOutputFile,
            onProgress = { progressEvents.add(it) }
        )

        assertTrue("Muxing should succeed: ${result.exceptionOrNull()}", result.isSuccess)
        assertTrue("Output MP4 must exist", muxedOutputFile.exists())
        assertTrue("Output MP4 must be non-empty", muxedOutputFile.length() > 0L)

        // Verify monotonic progress ending at 1f
        assertTrue("Expected at least one progress emission", progressEvents.isNotEmpty())
        assertEquals(1f, progressEvents.last(), 0.001f)
        for (i in 1 until progressEvents.size) {
            assertTrue(
                "Progress must be monotonic: ${progressEvents[i - 1]} -> ${progressEvents[i]}",
                progressEvents[i] >= progressEvents[i - 1]
            )
        }

        // Verify output MP4 contains both readable video and audio tracks via MediaExtractor
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(muxedOutputFile.absolutePath)
            assertEquals("Output MP4 must contain 2 tracks (video + audio)", 2, extractor.trackCount)

            var videoTrackIndex = -1
            var audioTrackIndex = -1
            var videoFormat: MediaFormat? = null
            var audioFormat: MediaFormat? = null

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    videoFormat = fmt
                } else if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                }
            }

            assertTrue("Expected a valid video track", videoTrackIndex >= 0)
            assertTrue("Expected a valid audio track", audioTrackIndex >= 0)
            assertNotNull(videoFormat)
            assertNotNull(audioFormat)
            assertEquals(VIDEO_WIDTH, videoFormat!!.getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(VIDEO_HEIGHT, videoFormat.getInteger(MediaFormat.KEY_HEIGHT))
            assertEquals(AUDIO_SAMPLE_RATE, audioFormat!!.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            assertEquals(AUDIO_CHANNELS, audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT))

            val videoSamples = countTrackSamples(muxedOutputFile, videoTrackIndex)
            val audioSamples = countTrackSamples(muxedOutputFile, audioTrackIndex)
            assertTrue("Expected readable video samples (got $videoSamples)", videoSamples >= 10)
            assertTrue("Expected readable audio samples (got $audioSamples)", audioSamples >= 20)
        } finally {
            runCatching { extractor.release() }
        }
    }

    @Test
    fun remuxSingleTrack_producesCleanSeekableM4aAudio() = runBlocking {
        val audioInput = File(tempDir, "dash_audio.mp4")
        val m4aOutput = File(tempDir, "clean_audio.m4a")

        synthesizeAacAudioMp4(outputFile = audioInput, durationMs = 1_200)

        val result = NativeMp4Muxer.remuxSingleTrack(
            inputFile = audioInput,
            outputFile = m4aOutput,
            preferAudioTrack = true
        )

        assertTrue("Single-track audio remux should succeed: ${result.exceptionOrNull()}", result.isSuccess)
        assertTrue("Remuxed M4A must exist and be non-empty", m4aOutput.exists() && m4aOutput.length() > 0L)

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(m4aOutput.absolutePath)
            assertEquals("Expected single audio track in remuxed M4A", 1, extractor.trackCount)
            val mime = extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME).orEmpty()
            assertTrue("Expected audio MIME type (got $mime)", mime.startsWith("audio/"))
            val samples = countTrackSamples(m4aOutput, 0)
            assertTrue("Expected readable audio samples in M4A (got $samples)", samples >= 15)
        } finally {
            runCatching { extractor.release() }
        }
    }

    @Test
    fun muxVideoAndAudio_withMissingVideoTrack_failsAndCleansPartialOutput() = runBlocking {
        val audioOnlyA = File(tempDir, "audio_only_a.mp4")
        val audioOnlyB = File(tempDir, "audio_only_b.mp4")
        val badOutput = File(tempDir, "should_not_exist.mp4")

        synthesizeAacAudioMp4(outputFile = audioOnlyA, durationMs = 600)
        synthesizeAacAudioMp4(outputFile = audioOnlyB, durationMs = 600)

        val result = NativeMp4Muxer.muxVideoAndAudio(
            videoFile = audioOnlyA,
            audioFile = audioOnlyB,
            outputFile = badOutput
        )

        assertTrue("Expected failure when video file has no video track", result.isFailure)
        assertFalse("Partial output file must not remain after failure", badOutput.exists())
    }

    @Test
    fun muxVideoAndAudio_whenCancelledMidMux_rethrowsCancellationAndDeletesPartialOutput() = runBlocking {
        val videoFile = File(tempDir, "cancel_video.mp4")
        val audioFile = File(tempDir, "cancel_audio.mp4")
        val cancelledOutput = File(tempDir, "cancelled_output.mp4")

        synthesizeH264VideoMp4(outputFile = videoFile, frameCount = 30)
        synthesizeAacAudioMp4(outputFile = audioFile, durationMs = 2_000)

        var caughtCancellation = false
        var muxJob: Job? = null
        muxJob = launch {
            try {
                NativeMp4Muxer.muxVideoAndAudio(
                    videoFile = videoFile,
                    audioFile = audioFile,
                    outputFile = cancelledOutput,
                    onProgress = { progress ->
                        if (progress > 0f) {
                            muxJob?.cancel()
                        }
                    }
                )
            } catch (ce: CancellationException) {
                caughtCancellation = true
                throw ce
            }
        }
        muxJob.join()

        assertTrue("Expected CancellationException when job is cancelled mid-mux", caughtCancellation)
        assertFalse("Partial output file must be deleted on cancellation", cancelledOutput.exists())
    }

    @Test
    fun pairedStreamCoordinator_downloadsMuxesExportsAndCleansTempFiles() = runBlocking {
        val sourceVideo = File(tempDir, "source_video.mp4")
        val sourceAudio = File(tempDir, "source_audio.mp4")
        val exportedCopy = File(tempDir, "exported_final.mp4")

        synthesizeH264VideoMp4(outputFile = sourceVideo, frameCount = 20)
        synthesizeAacAudioMp4(outputFile = sourceAudio, durationMs = 1_200)

        val tempRoot = FileExporter().getTempDownloadsDir(appContext)
        val beforeDirs = tempRoot.listFiles()?.map { it.name }?.toSet().orEmpty()

        val fakeExporter = FileExporter(
            mediaStoreExporterOverride = { _, tempFile, fileName, _, relPath, category, targetSubdir ->
                tempFile.copyTo(exportedCopy, overwrite = true)
                ExportedFileInfo(
                    uriString = exportedCopy.toURI().toString(),
                    actualFileName = fileName,
                    actualRelativePath = relPath,
                    category = category,
                    targetSubdir = targetSubdir
                )
            }
        )

        val fakeDownloader = PairedStreamDownloader { spec, dest, _, onTotal, onDelta ->
            val src = if (spec.url.contains("video")) sourceVideo else sourceAudio
            onTotal(src.length())
            src.copyTo(dest, overwrite = true)
            onDelta(dest.length())
            dest.length()
        }

        val coordinator = PairedStreamDownloadCoordinator(
            context = appContext,
            okHttpClient = OkHttpClient(),
            fileExporter = fakeExporter,
            streamDownloader = fakeDownloader
        )

        val observedStages = mutableListOf<PairedStreamStage>()
        val result = coordinator.downloadAndMux(
            request = PairedStreamRequest(
                videoSpec = StreamSourceSpec(url = "https://example.invalid/adaptive_video.mp4"),
                audioSpec = StreamSourceSpec(url = "https://example.invalid/adaptive_audio.m4a"),
                outputBaseFileName = "Paired Demo Clip",
                threadCount = 4
            ),
            onProgress = { progress ->
                if (observedStages.lastOrNull() != progress.stage) {
                    observedStages.add(progress.stage)
                }
            }
        )

        assertTrue("Paired coordinator should succeed: ${result.exceptionOrNull()}", result.isSuccess)
        val value = result.getOrThrow()
        assertEquals(MuxContainer.MP4, value.container)
        assertEquals("Paired Demo Clip.mp4", value.exportedFile.actualFileName)
        assertTrue("Exported MP4 must exist and be non-empty", exportedCopy.exists() && exportedCopy.length() > 0L)
        assertEquals(
            listOf(
                PairedStreamStage.DOWNLOADING,
                PairedStreamStage.MERGING,
                PairedStreamStage.EXPORTING,
                PairedStreamStage.COMPLETED
            ),
            observedStages
        )

        // Verify exported file has both video & audio tracks
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(exportedCopy.absolutePath)
            assertEquals(2, extractor.trackCount)
        } finally {
            runCatching { extractor.release() }
        }

        // Verify zero leftover paired_stream_* temp directories
        val afterDirs = tempRoot.listFiles()?.map { it.name }?.toSet().orEmpty()
        val leaked = (afterDirs - beforeDirs).filter { it.startsWith("paired_stream_") }
        assertTrue("Expected zero leftover paired stream temp dirs (found $leaked)", leaked.isEmpty())
    }

    private fun countTrackSamples(file: File, trackIndex: Int): Int {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            extractor.selectTrack(trackIndex)
            val buffer = ByteBuffer.allocateDirect(256 * 1024)
            var count = 0
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                count++
                if (!extractor.advance()) break
            }
            return count
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun synthesizeH264VideoMp4(
        outputFile: File,
        frameCount: Int
    ) {
        val width = VIDEO_WIDTH
        val height = VIDEO_HEIGHT
        val fps = VIDEO_FPS
        val frameDurationUs = 1_000_000L / fps
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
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
            val yuvSize = (width * height * 3) / 2
            val frameBytes = ByteArray(yuvSize) { idx -> ((idx * 17) and 0x7F).toByte() }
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
                            val toCopy = minOf(inBuf.capacity(), frameBytes.size)
                            frameBytes[0] = (0x20 + (submitted % 80)).toByte()
                            inBuf.put(frameBytes, 0, toCopy)
                            codec.queueInputBuffer(inIdx, 0, toCopy, submitted * frameDurationUs, 0)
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
                        if (!muxerStarted) {
                            muxerTrack = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            bufferInfo.size > 0 &&
                            muxerStarted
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
            if (muxerStarted) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    private fun synthesizeAacAudioMp4(outputFile: File, durationMs: Int) {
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
            val pcmChunk = ByteArray(1024 * AUDIO_CHANNELS * 2).also { bytes ->
                for (i in 0 until 1024) {
                    val sample = (sin(2.0 * Math.PI * 440.0 * i / AUDIO_SAMPLE_RATE) * 12_000.0)
                        .toInt()
                        .toShort()
                    bytes[i * 2] = (sample.toInt() and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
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
                            codec.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                ptsUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            eosSent = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            muxerTrack = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            bufferInfo.size > 0 &&
                            muxerStarted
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
            if (muxerStarted) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    companion object {
        private const val VIDEO_WIDTH = 160
        private const val VIDEO_HEIGHT = 128
        private const val VIDEO_FPS = 15
        private const val AUDIO_SAMPLE_RATE = 44_100
        private const val AUDIO_CHANNELS = 1
    }
}
