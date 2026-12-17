package com.sdm.speeddownloadmanager.engine.muxer

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale

/**
 * Output container supported by Android's native [MediaMuxer].
 *
 * Kept free of Android framework references in its enum constructor so pure JVM
 * unit tests can validate container compatibility without Robolectric.
 */
enum class MuxContainer(
    val fileExtension: String,
    val mimeType: String
) {
    MP4(fileExtension = "mp4", mimeType = "video/mp4"),
    WEBM(fileExtension = "webm", mimeType = "video/webm")
}

/**
 * Thrown when a track or video+audio track pair uses codecs that cannot be
 * muxed into a compatible MP4 or WebM container on the current Android API level.
 */
class UnsupportedCodecForMp4Exception(
    val videoMime: String?,
    val audioMime: String?,
    val apiLevel: Int,
    message: String = buildMessage(videoMime, audioMime, apiLevel)
) : IOException(message) {
    companion object {
        private fun buildMessage(videoMime: String?, audioMime: String?, apiLevel: Int): String =
            "Unsupported codec combination for native MediaMuxer on API $apiLevel: " +
                "video=${videoMime ?: "none"}, audio=${audioMime ?: "none"}"
    }
}

/**
 * Pure Android SDK ([MediaExtractor] + [MediaMuxer]) zero-re-encode remuxer for
 * combining separate adaptive video and audio streams or cleaning up fragmented
 * single-track DASH downloads without FFmpeg or native binary dependencies.
 */
object NativeMp4Muxer {

    private const val TAG = "SDM_NATIVE_MUXER"
    private const val MIN_BUFFER_SIZE_BYTES = 1024 * 1024 // 1 MiB safe minimum
    private const val MAX_BUFFER_SIZE_BYTES = 16 * 1024 * 1024 // 16 MiB ceiling for 4K/8K frames
    private const val PROGRESS_EMIT_DELTA = 0.01f

    /**
     * Pure Kotlin container compatibility selector for paired video + audio tracks.
     *
     * Returns [MuxContainer.MP4] when both tracks are natively supported by
     * `MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4` at [apiLevel], [MuxContainer.WEBM]
     * when both tracks are natively supported by `MUXER_OUTPUT_WEBM` at [apiLevel],
     * or `null` when the codec pair is incompatible.
     */
    fun selectContainerFormat(
        videoMime: String,
        audioMime: String,
        apiLevel: Int
    ): MuxContainer? {
        val normVideo = videoMime.trim().lowercase(Locale.ROOT)
        val normAudio = audioMime.trim().lowercase(Locale.ROOT)
        if (normVideo.isEmpty() || normAudio.isEmpty()) return null

        if (isMp4VideoCodecSupported(normVideo, apiLevel) &&
            isMp4AudioCodecSupported(normAudio, apiLevel)
        ) {
            return MuxContainer.MP4
        }

        if (isWebmVideoCodecSupported(normVideo, apiLevel) &&
            isWebmAudioCodecSupported(normAudio, apiLevel)
        ) {
            return MuxContainer.WEBM
        }

        return null
    }

    /**
     * Pure Kotlin container compatibility selector for a single audio or video track
     * (e.g., remuxing fragmented DASH `.m4a` audio into a standard seekable `.m4a`).
     */
    fun selectSingleTrackContainerFormat(
        trackMime: String,
        apiLevel: Int,
        preferWebm: Boolean = false
    ): MuxContainer? {
        val normMime = trackMime.trim().lowercase(Locale.ROOT)
        if (normMime.isEmpty()) return null

        val supportsMp4 = isMp4VideoCodecSupported(normMime, apiLevel) ||
            isMp4AudioCodecSupported(normMime, apiLevel)
        val supportsWebm = isWebmVideoCodecSupported(normMime, apiLevel) ||
            isWebmAudioCodecSupported(normMime, apiLevel)

        return when {
            preferWebm && supportsWebm -> MuxContainer.WEBM
            supportsMp4 -> MuxContainer.MP4
            supportsWebm -> MuxContainer.WEBM
            else -> null
        }
    }

    /**
     * Probes the primary video track in [videoFile] and primary audio track in [audioFile]
     * to determine the compatible [MuxContainer] prior to muxing, or `null` if incompatible
     * or unreadable.
     */
    suspend fun inspectContainerForFiles(
        videoFile: File,
        audioFile: File
    ): MuxContainer? = withContext(Dispatchers.IO) {
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        try {
            videoExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
            audioExtractor = MediaExtractor().apply { setDataSource(audioFile.absolutePath) }
            val videoTrack = findPrimaryTrack(videoExtractor, "video/") ?: return@withContext null
            val audioTrack = findPrimaryTrack(audioExtractor, "audio/") ?: return@withContext null
            selectContainerFormat(videoTrack.mime, audioTrack.mime, Build.VERSION.SDK_INT)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { videoExtractor?.release() }
            runCatching { audioExtractor?.release() }
        }
    }

    /**
     * Remuxes the primary video track from [videoFile] and the primary audio track from
     * [audioFile] directly into [outputFile] without re-encoding.
     *
     * - Honors coroutine cancellation inside the sample copy loop (`ensureActive()`).
     * - Emits monotonic progress in `0f..1f` based on presentation timestamp / max duration.
     * - Always releases both [MediaExtractor]s and [MediaMuxer] in `finally` blocks and
     *   deletes any partial [outputFile] on error or cancellation.
     */
    suspend fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var succeeded = false

        try {
            currentCoroutineContext().ensureActive()

            if (!videoFile.exists() || videoFile.length() <= 0L) {
                return@withContext Result.failure(
                    IOException("Video input file does not exist or is empty: ${videoFile.absolutePath}")
                )
            }
            if (!audioFile.exists() || audioFile.length() <= 0L) {
                return@withContext Result.failure(
                    IOException("Audio input file does not exist or is empty: ${audioFile.absolutePath}")
                )
            }

            outputFile.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) {
                    throw IOException("Failed to create output directory: ${parent.absolutePath}")
                }
            }
            if (outputFile.exists() && !outputFile.delete()) {
                throw IOException("Failed to clear existing output file: ${outputFile.absolutePath}")
            }

            videoExtractor = MediaExtractor().apply {
                setDataSource(videoFile.absolutePath)
            }
            audioExtractor = MediaExtractor().apply {
                setDataSource(audioFile.absolutePath)
            }

            val videoSelection = findPrimaryTrack(videoExtractor, prefix = "video/")
                ?: throw IOException("No video track found in ${videoFile.name}")
            val audioSelection = findPrimaryTrack(audioExtractor, prefix = "audio/")
                ?: throw IOException("No audio track found in ${audioFile.name}")

            val apiLevel = Build.VERSION.SDK_INT
            val container = selectContainerFormat(
                videoMime = videoSelection.mime,
                audioMime = audioSelection.mime,
                apiLevel = apiLevel
            ) ?: throw UnsupportedCodecForMp4Exception(
                videoMime = videoSelection.mime,
                audioMime = audioSelection.mime,
                apiLevel = apiLevel
            )

            videoExtractor.selectTrack(videoSelection.trackIndex)
            audioExtractor.selectTrack(audioSelection.trackIndex)

            val outputFormat = container.toMediaMuxerOutputFormat()
            muxer = MediaMuxer(outputFile.absolutePath, outputFormat)

            if (container == MuxContainer.MP4 && videoSelection.format.containsKey(MediaFormat.KEY_ROTATION)) {
                val rotation = runCatching {
                    videoSelection.format.getInteger(MediaFormat.KEY_ROTATION)
                }.getOrNull()
                if (rotation != null && (rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270)) {
                    muxer.setOrientationHint(rotation)
                }
            }

            val muxerVideoTrackIndex = muxer.addTrack(videoSelection.format)
            val muxerAudioTrackIndex = muxer.addTrack(audioSelection.format)

            val videoDurationUs = readDurationUs(videoSelection.format)
            val audioDurationUs = readDurationUs(audioSelection.format)
            val maxDurationUs = maxOf(videoDurationUs, audioDurationUs)

            val initialBufferSize = maxOf(
                MIN_BUFFER_SIZE_BYTES,
                readMaxInputSize(videoSelection.format),
                readMaxInputSize(audioSelection.format)
            ).coerceAtMost(MAX_BUFFER_SIZE_BYTES)
            var sampleBuffer = ByteBuffer.allocateDirect(initialBufferSize)
            val bufferInfo = MediaCodec.BufferInfo()

            muxer.start()
            muxerStarted = true

            var videoHasSample = videoExtractor.sampleTrackIndex >= 0
            var audioHasSample = audioExtractor.sampleTrackIndex >= 0
            var lastAudioPtsUs = -1L
            var videoSamplesWritten = 0L
            var audioSamplesWritten = 0L
            var lastReportedProgress = 0f

            while (videoHasSample || audioHasSample) {
                currentCoroutineContext().ensureActive()

                val writeVideo = when {
                    videoHasSample && !audioHasSample -> true
                    !videoHasSample -> false
                    else -> {
                        val vPts = videoExtractor.sampleTime.coerceAtLeast(0L)
                        val aPts = audioExtractor.sampleTime.coerceAtLeast(0L)
                        vPts <= aPts
                    }
                }

                if (writeVideo) {
                    val readResult = readSampleWithDynamicBuffer(videoExtractor, sampleBuffer)
                    sampleBuffer = readResult.buffer
                    val sampleSize = readResult.sampleSize
                    if (sampleSize < 0) {
                        videoHasSample = false
                        continue
                    }

                    val ptsUs = videoExtractor.sampleTime.coerceAtLeast(0L)
                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = ptsUs
                    bufferInfo.flags = mapExtractorFlagsToCodecFlags(videoExtractor.sampleFlags)

                    muxer.writeSampleData(muxerVideoTrackIndex, sampleBuffer, bufferInfo)
                    videoSamplesWritten++
                    lastReportedProgress = reportMonotonicProgress(
                        currentPtsUs = ptsUs,
                        maxDurationUs = maxDurationUs,
                        lastReported = lastReportedProgress,
                        onProgress = onProgress
                    )

                    videoHasSample = videoExtractor.advance() && videoExtractor.sampleTrackIndex >= 0
                } else {
                    val readResult = readSampleWithDynamicBuffer(audioExtractor, sampleBuffer)
                    sampleBuffer = readResult.buffer
                    val sampleSize = readResult.sampleSize
                    if (sampleSize < 0) {
                        audioHasSample = false
                        continue
                    }

                    val rawPtsUs = audioExtractor.sampleTime.coerceAtLeast(0L)
                    val ptsUs = if (lastAudioPtsUs >= 0L && rawPtsUs < lastAudioPtsUs) {
                        lastAudioPtsUs
                    } else {
                        rawPtsUs
                    }
                    lastAudioPtsUs = ptsUs

                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = ptsUs
                    bufferInfo.flags = mapExtractorFlagsToCodecFlags(audioExtractor.sampleFlags)

                    muxer.writeSampleData(muxerAudioTrackIndex, sampleBuffer, bufferInfo)
                    audioSamplesWritten++
                    lastReportedProgress = reportMonotonicProgress(
                        currentPtsUs = ptsUs,
                        maxDurationUs = maxDurationUs,
                        lastReported = lastReportedProgress,
                        onProgress = onProgress
                    )

                    audioHasSample = audioExtractor.advance() && audioExtractor.sampleTrackIndex >= 0
                }
            }

            if (videoSamplesWritten == 0L || audioSamplesWritten == 0L) {
                throw IOException(
                    "Muxing produced incomplete output (videoSamples=$videoSamplesWritten, " +
                        "audioSamples=$audioSamplesWritten)"
                )
            }

            currentCoroutineContext().ensureActive()
            muxer.stop()
            muxerStarted = false

            if (!outputFile.exists() || outputFile.length() <= 0L) {
                throw IOException("MediaMuxer completed but output file is missing or empty")
            }

            if (lastReportedProgress < 1f) {
                onProgress(1f)
            }

            AppLog.d(
                TAG,
                "muxVideoAndAudio complete: container=$container video=${videoSelection.mime} " +
                    "($videoSamplesWritten samples) + audio=${audioSelection.mime} " +
                    "($audioSamplesWritten samples) -> ${outputFile.name} (${outputFile.length()} B)"
            )

            succeeded = true
            Result.success(outputFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            AppLog.w(TAG, "muxVideoAndAudio failed: ${e.javaClass.simpleName}: ${e.message}", e)
            Result.failure(e)
        } finally {
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            runCatching { videoExtractor?.release() }
            runCatching { audioExtractor?.release() }
            if (!succeeded) {
                runCatching {
                    if (outputFile.exists()) {
                        outputFile.delete()
                    }
                }
            }
        }
    }

    /**
     * Remuxes a single audio (or video) track from [inputFile] into a clean, standard
     * seekable [outputFile] (e.g., turning a fragmented DASH `.m4a` audio download into
     * a standard seekable `.m4a`).
     */
    suspend fun remuxSingleTrack(
        inputFile: File,
        outputFile: File,
        preferAudioTrack: Boolean = true,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        var extractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var succeeded = false

        try {
            currentCoroutineContext().ensureActive()

            if (!inputFile.exists() || inputFile.length() <= 0L) {
                return@withContext Result.failure(
                    IOException("Input file does not exist or is empty: ${inputFile.absolutePath}")
                )
            }

            outputFile.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) {
                    throw IOException("Failed to create output directory: ${parent.absolutePath}")
                }
            }
            if (outputFile.exists() && !outputFile.delete()) {
                throw IOException("Failed to clear existing output file: ${outputFile.absolutePath}")
            }

            extractor = MediaExtractor().apply {
                setDataSource(inputFile.absolutePath)
            }

            val primaryPrefix = if (preferAudioTrack) "audio/" else "video/"
            val fallbackPrefix = if (preferAudioTrack) "video/" else "audio/"
            val selected = findPrimaryTrack(extractor, primaryPrefix)
                ?: findPrimaryTrack(extractor, fallbackPrefix)
                ?: throw IOException("No audio or video track found in ${inputFile.name}")

            val apiLevel = Build.VERSION.SDK_INT
            val preferWebm = outputFile.extension.equals("webm", ignoreCase = true)
            val container = selectSingleTrackContainerFormat(
                trackMime = selected.mime,
                apiLevel = apiLevel,
                preferWebm = preferWebm
            ) ?: throw UnsupportedCodecForMp4Exception(
                videoMime = if (selected.mime.startsWith("video/")) selected.mime else null,
                audioMime = if (selected.mime.startsWith("audio/")) selected.mime else null,
                apiLevel = apiLevel
            )

            extractor.selectTrack(selected.trackIndex)
            muxer = MediaMuxer(outputFile.absolutePath, container.toMediaMuxerOutputFormat())

            if (container == MuxContainer.MP4 &&
                selected.mime.startsWith("video/") &&
                selected.format.containsKey(MediaFormat.KEY_ROTATION)
            ) {
                val rotation = runCatching {
                    selected.format.getInteger(MediaFormat.KEY_ROTATION)
                }.getOrNull()
                if (rotation != null && (rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270)) {
                    muxer.setOrientationHint(rotation)
                }
            }

            val muxerTrackIndex = muxer.addTrack(selected.format)
            val durationUs = readDurationUs(selected.format)
            val isAudioTrack = selected.mime.startsWith("audio/")

            val initialBufferSize = maxOf(
                MIN_BUFFER_SIZE_BYTES,
                readMaxInputSize(selected.format)
            ).coerceAtMost(MAX_BUFFER_SIZE_BYTES)
            var sampleBuffer = ByteBuffer.allocateDirect(initialBufferSize)
            val bufferInfo = MediaCodec.BufferInfo()

            muxer.start()
            muxerStarted = true

            var samplesWritten = 0L
            var lastAudioPtsUs = -1L
            var lastReportedProgress = 0f

            while (extractor.sampleTrackIndex >= 0) {
                currentCoroutineContext().ensureActive()

                val readResult = readSampleWithDynamicBuffer(extractor, sampleBuffer)
                sampleBuffer = readResult.buffer
                val sampleSize = readResult.sampleSize
                if (sampleSize < 0) break

                val rawPtsUs = extractor.sampleTime.coerceAtLeast(0L)
                val ptsUs = if (isAudioTrack && lastAudioPtsUs >= 0L && rawPtsUs < lastAudioPtsUs) {
                    lastAudioPtsUs
                } else {
                    rawPtsUs
                }
                if (isAudioTrack) {
                    lastAudioPtsUs = ptsUs
                }

                bufferInfo.offset = 0
                bufferInfo.size = sampleSize
                bufferInfo.presentationTimeUs = ptsUs
                bufferInfo.flags = mapExtractorFlagsToCodecFlags(extractor.sampleFlags)

                muxer.writeSampleData(muxerTrackIndex, sampleBuffer, bufferInfo)
                samplesWritten++
                lastReportedProgress = reportMonotonicProgress(
                    currentPtsUs = ptsUs,
                    maxDurationUs = durationUs,
                    lastReported = lastReportedProgress,
                    onProgress = onProgress
                )

                if (!extractor.advance()) break
            }

            if (samplesWritten == 0L) {
                throw IOException("Single-track remux wrote 0 samples from ${inputFile.name}")
            }

            currentCoroutineContext().ensureActive()
            muxer.stop()
            muxerStarted = false

            if (!outputFile.exists() || outputFile.length() <= 0L) {
                throw IOException("MediaMuxer completed but output file is missing or empty")
            }

            if (lastReportedProgress < 1f) {
                onProgress(1f)
            }

            AppLog.d(
                TAG,
                "remuxSingleTrack complete: container=$container track=${selected.mime} " +
                    "($samplesWritten samples) -> ${outputFile.name} (${outputFile.length()} B)"
            )

            succeeded = true
            Result.success(outputFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            AppLog.w(TAG, "remuxSingleTrack failed: ${e.javaClass.simpleName}: ${e.message}", e)
            Result.failure(e)
        } finally {
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            runCatching { extractor?.release() }
            if (!succeeded) {
                runCatching {
                    if (outputFile.exists()) {
                        outputFile.delete()
                    }
                }
            }
        }
    }

    private fun isMp4VideoCodecSupported(mime: String, apiLevel: Int): Boolean = when (mime) {
        "video/avc",
        "video/mp4v-es",
        "video/3gpp" -> apiLevel >= 18
        "video/hevc" -> apiLevel >= 24
        "video/av01" -> apiLevel >= 29
        else -> false
    }

    private fun isMp4AudioCodecSupported(mime: String, apiLevel: Int): Boolean = when (mime) {
        "audio/mp4a-latm",
        "audio/3gpp",
        "audio/amr-wb" -> apiLevel >= 18
        "audio/mpeg" -> apiLevel >= 26
        "audio/opus" -> apiLevel >= 29
        else -> false
    }

    private fun isWebmVideoCodecSupported(mime: String, apiLevel: Int): Boolean = when (mime) {
        "video/x-vnd.on2.vp8",
        "video/x-vnd.on2.vp9" -> apiLevel >= 21
        else -> false
    }

    private fun isWebmAudioCodecSupported(mime: String, apiLevel: Int): Boolean = when (mime) {
        "audio/opus",
        "audio/vorbis" -> apiLevel >= 21
        else -> false
    }

    private fun MuxContainer.toMediaMuxerOutputFormat(): Int = when (this) {
        MuxContainer.MP4 -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        MuxContainer.WEBM -> MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
    }

    private data class SelectedTrack(
        val trackIndex: Int,
        val format: MediaFormat,
        val mime: String
    )

    private fun findPrimaryTrack(extractor: MediaExtractor, prefix: String): SelectedTrack? {
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME)?.trim().orEmpty()
            if (mime.lowercase(Locale.ROOT).startsWith(prefix)) {
                return SelectedTrack(
                    trackIndex = index,
                    format = format,
                    mime = mime
                )
            }
        }
        return null
    }

    private fun readDurationUs(format: MediaFormat): Long {
        if (!format.containsKey(MediaFormat.KEY_DURATION)) return 0L
        return runCatching { format.getLong(MediaFormat.KEY_DURATION) }
            .getOrDefault(0L)
            .coerceAtLeast(0L)
    }

    private fun readMaxInputSize(format: MediaFormat): Int {
        if (!format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) return 0
        return runCatching { format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }
            .getOrDefault(0)
            .coerceAtLeast(0)
    }

    private data class SampleReadResult(
        val buffer: ByteBuffer,
        val sampleSize: Int
    )

    private fun readSampleWithDynamicBuffer(
        extractor: MediaExtractor,
        initialBuffer: ByteBuffer
    ): SampleReadResult {
        var buffer = initialBuffer
        while (true) {
            buffer.clear()
            try {
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize >= 0) {
                    buffer.position(0)
                    buffer.limit(sampleSize)
                }
                return SampleReadResult(buffer = buffer, sampleSize = sampleSize)
            } catch (iae: IllegalArgumentException) {
                val nextCapacity = (buffer.capacity() * 2).coerceAtMost(MAX_BUFFER_SIZE_BYTES)
                if (nextCapacity <= buffer.capacity()) {
                    throw IOException(
                        "Encoded media sample exceeded max muxer buffer size (${buffer.capacity()} bytes)",
                        iae
                    )
                }
                buffer = ByteBuffer.allocateDirect(nextCapacity)
            }
        }
    }

    private fun mapExtractorFlagsToCodecFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    private fun reportMonotonicProgress(
        currentPtsUs: Long,
        maxDurationUs: Long,
        lastReported: Float,
        onProgress: (Float) -> Unit
    ): Float {
        if (maxDurationUs <= 0L) return lastReported
        val fraction = (currentPtsUs.toDouble() / maxDurationUs.toDouble())
            .toFloat()
            .coerceIn(0f, 0.99f)
        if (fraction > lastReported && (fraction - lastReported >= PROGRESS_EMIT_DELTA || lastReported == 0f)) {
            onProgress(fraction)
            return fraction
        }
        return lastReported
    }
}
