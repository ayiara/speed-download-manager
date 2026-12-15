package com.sdm.speeddownloadmanager.engine.media

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4OrientationData
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.muxer.AnnexBToAvccConverter
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.muxer.SeekableMuxerOutput
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs

/**
 * 100% in-process, zero-Binder-IPC streaming remux engine (`IN_PROCESS_CACHE_COPY`).
 *
 * Replaces `android.media.MediaExtractor` (which incurs ~1.5 million cross-process Binder IPC
 * round-trips on a 577 MB stream) with AndroidX Media3's pure-Java in-process extractors
 * ([TsExtractor], [AdtsExtractor], [FragmentedMp4Extractor], [Mp4Extractor]) reading directly from
 * [SegmentedDataReader] (256 KB read-ahead buffer, single active [FileChannel], zero segment
 * concatenation on disk) and writing straight to AndroidX Media3's pure-Java [Mp4Muxer] backed by
 * a 256 KB buffered [SeekableMuxerOutput] in local `cacheDir`.
 */
@OptIn(UnstableApi::class)
object InProcessStreamRemuxer {

    private const val TAG = "SDM_INPROC_REMUX"
    private const val WRITE_BUFFER_BYTES = 1024 * 1024
    private const val INITIAL_TRACK_ACCUM_BYTES = 64 * 1024
    private const val MAX_SINGLE_SAMPLE_BYTES = 16 * 1024 * 1024
    private const val MAX_PRIME_SAMPLES = 256
    private const val MAX_PRIME_BYTES = 4L * 1024L * 1024L
    private const val HOT_LOOP_SAMPLE_BITMASK = FastStreamRemuxer.HOT_LOOP_SAMPLE_BITMASK

    private class ExtractedSample(
        val trackKind: TrackKind,
        val data: ByteArray,
        val timeUs: Long,
        val flags: Int
    )

    private enum class TrackKind {
        VIDEO,
        AUDIO
    }

    /**
     * Remuxes one (muxed) or two (demuxed video + audio) [RemuxInputSource]s 100% in-process into
     * a local MP4/M4A file using Media3 extractors and Media3 [Mp4Muxer], followed by `<25 ms`
     * post-remux track verification.
     */
    suspend fun remuxSourcesToFile(
        videoSource: RemuxInputSource?,
        audioSource: RemuxInputSource?,
        outputFile: File,
        knownDurationHintUs: Long = 0L,
        clipStartUs: Long? = null,
        clipEndUs: Long? = null,
        onProgressFraction: ((Float) -> Unit)? = null,
        resolveOutputFile: ((hasVideo: Boolean, hasAudio: Boolean) -> File)? = null
    ): RemuxExecutionResult {
        require(videoSource != null || audioSource != null) {
            "At least one media source must be provided"
        }

        currentCoroutineContext().ensureActive()

        return when {
            videoSource != null && audioSource == null -> {
                remuxSingleSource(
                    source = videoSource,
                    wantVideo = true,
                    wantAudio = true,
                    defaultOutputFile = outputFile,
                    knownDurationHintUs = knownDurationHintUs,
                    clipStartUs = clipStartUs,
                    clipEndUs = clipEndUs,
                    onProgressFraction = onProgressFraction,
                    resolveOutputFile = resolveOutputFile
                )
            }

            videoSource == null && audioSource != null -> {
                remuxSingleSource(
                    source = audioSource,
                    wantVideo = false,
                    wantAudio = true,
                    defaultOutputFile = outputFile,
                    knownDurationHintUs = knownDurationHintUs,
                    clipStartUs = clipStartUs,
                    clipEndUs = clipEndUs,
                    onProgressFraction = onProgressFraction,
                    resolveOutputFile = resolveOutputFile
                )
            }

            else -> {
                remuxDualSources(
                    videoSource = videoSource!!,
                    audioSource = audioSource!!,
                    defaultOutputFile = outputFile,
                    knownDurationHintUs = knownDurationHintUs,
                    clipStartUs = clipStartUs,
                    clipEndUs = clipEndUs,
                    onProgressFraction = onProgressFraction,
                    resolveOutputFile = resolveOutputFile
                )
            }
        }
    }

    private suspend fun remuxSingleSource(
        source: RemuxInputSource,
        wantVideo: Boolean,
        wantAudio: Boolean,
        defaultOutputFile: File,
        knownDurationHintUs: Long,
        clipStartUs: Long?,
        clipEndUs: Long?,
        onProgressFraction: ((Float) -> Unit)?,
        resolveOutputFile: ((hasVideo: Boolean, hasAudio: Boolean) -> File)?
    ): RemuxExecutionResult {
        val coroutineCtx = currentCoroutineContext()
        val session = InProcessDemuxSession.open(
            source = source,
            wantVideo = wantVideo,
            wantAudio = wantAudio
        )
        var targetFile = defaultOutputFile
        var muxerOutput: BufferedSeekableMuxerOutput? = null
        var completedCleanly = false

        try {
            session.primeTracks()
            coroutineCtx.ensureActive()

            val rawVideoFmt = if (wantVideo) session.videoFormat else null
            val rawAudioFmt = if (wantAudio) session.audioFormat else null
            if (rawVideoFmt == null && rawAudioFmt == null) {
                throw IOException("No supported video or audio tracks found in ${source.displayLabel}")
            }

            val firstQueuedVideo = session.peekFirstSample(TrackKind.VIDEO)
            val firstQueuedAudio = session.peekFirstSample(TrackKind.AUDIO)

            val preparedVideoFmt = rawVideoFmt?.let {
                prepareVideoFormatForMp4Muxer(it, firstQueuedVideo?.data)
            }
            val preparedAudioFmt = rawAudioFmt?.let {
                prepareAudioFormatForMp4Muxer(it)
            }

            val hasVideo = preparedVideoFmt != null
            val hasAudio = preparedAudioFmt != null
            targetFile = resolveOutputFile?.invoke(hasVideo, hasAudio) ?: defaultOutputFile
            prepareCleanOutputFile(targetFile)

            val out = BufferedSeekableMuxerOutput(targetFile)
            muxerOutput = out
            val muxer = buildInProcessMp4Muxer(out)

            var muxerVideoTrackId = -1
            var muxerAudioTrackId = -1
            if (preparedVideoFmt != null) {
                muxerVideoTrackId = muxer.addTrack(/* sortKey= */ 0, preparedVideoFmt)
                if (preparedVideoFmt.rotationDegrees != 0) {
                    muxer.addMetadataEntry(Mp4OrientationData(preparedVideoFmt.rotationDegrees))
                }
            }
            if (preparedAudioFmt != null) {
                muxerAudioTrackId = muxer.addTrack(/* sortKey= */ 1, preparedAudioFmt)
            }

            val hasClipping = (clipStartUs != null && clipStartUs > 0L) || (clipEndUs != null && clipEndUs > 0L)
            val effectiveStartUs = (clipStartUs ?: 0L).coerceAtLeast(0L)
            val effectiveEndUs = clipEndUs?.takeIf { it > effectiveStartUs }

            // Compute shared A/V anchor base PTS when both tracks start close together
            val firstVideoPts = firstQueuedVideo?.timeUs
            val firstAudioPts = firstQueuedAudio?.timeUs
            val sharedAnchorPts: Long? = when {
                firstVideoPts != null && firstAudioPts != null &&
                    abs(firstVideoPts - firstAudioPts) <= MonotonicTimestampNormalizer.MAX_AV_INITIAL_OFFSET_US ->
                    minOf(firstVideoPts, firstAudioPts)
                firstVideoPts != null -> firstVideoPts
                firstAudioPts != null -> firstAudioPts
                else -> null
            }

            var videoNormalizer: MonotonicTimestampNormalizer? = null
            var audioNormalizer: MonotonicTimestampNormalizer? = null
            var anchorRawPtsUs: Long? = sharedAnchorPts
            var clipStarted = !hasClipping || effectiveStartUs <= 0L
            var clipBaseOffsetUs: Long? = null

            val totalInputBytes = session.totalBytes.coerceAtLeast(1L)
            var packetsWritten = 0L
            var videoSamplesWritten = 0L
            var audioSamplesWritten = 0L
            var firstWrittenVideoPtsUs = -1L
            var firstWrittenAudioPtsUs = -1L
            var bytesWritten = 0L
            var sampleCounter = 0

            while (true) {
                if ((sampleCounter++ and HOT_LOOP_SAMPLE_BITMASK) == 0) {
                    coroutineCtx.ensureActive()
                    val currentPts = maxOf(
                        videoNormalizer?.highestNormalizedPtsUs ?: 0L,
                        audioNormalizer?.highestNormalizedPtsUs ?: 0L
                    )
                    onProgressFraction?.invoke(
                        computeProgressFraction(
                            bytesRead = session.bytesReadPosition,
                            bytesWritten = bytesWritten,
                            totalInputBytes = totalInputBytes,
                            currentPtsUs = currentPts,
                            estimatedDurationUs = knownDurationHintUs
                        )
                    )
                }

                val sample = session.pollNextSample() ?: break
                val isVideo = sample.trackKind == TrackKind.VIDEO
                if (isVideo && muxerVideoTrackId < 0) continue
                if (!isVideo && muxerAudioTrackId < 0) continue

                val normPtsUs = if (isVideo) {
                    val normalizer = videoNormalizer ?: run {
                        val base = resolveTrackBase(anchorRawPtsUs, sample.timeUs)
                        if (anchorRawPtsUs == null) anchorRawPtsUs = base
                        MonotonicTimestampNormalizer(strictMonotonic = false, initialBasePtsUs = base).also {
                            videoNormalizer = it
                        }
                    }
                    normalizer.normalize(sample.timeUs)
                } else {
                    val normalizer = audioNormalizer ?: run {
                        val base = resolveTrackBase(anchorRawPtsUs, sample.timeUs)
                        if (anchorRawPtsUs == null) anchorRawPtsUs = base
                        MonotonicTimestampNormalizer(strictMonotonic = true, initialBasePtsUs = base).also {
                            audioNormalizer = it
                        }
                    }
                    normalizer.normalize(sample.timeUs)
                }

                val isKeyFrame = (sample.flags and C.BUFFER_FLAG_KEY_FRAME) != 0
                if (hasClipping) {
                    if (!clipStarted) {
                        if (normPtsUs < effectiveStartUs) continue
                        if (muxerVideoTrackId >= 0) {
                            if (!isVideo || !isKeyFrame) continue
                        }
                        clipStarted = true
                        clipBaseOffsetUs = normPtsUs
                    }
                    if (effectiveEndUs != null && normPtsUs > effectiveEndUs) {
                        if (isVideo || muxerVideoTrackId < 0) break
                        continue
                    }
                }

                val outPtsUs = (normPtsUs - (clipBaseOffsetUs ?: 0L)).coerceAtLeast(0L)
                val outFlags = sanitizeSampleFlags(sample.flags, isAudio = !isVideo)
                val bufferInfo = BufferInfo(outPtsUs, sample.data.size, outFlags)

                if (isVideo) {
                    muxer.writeSampleData(muxerVideoTrackId, ByteBuffer.wrap(sample.data), bufferInfo)
                    videoSamplesWritten++
                    if (firstWrittenVideoPtsUs < 0L) firstWrittenVideoPtsUs = outPtsUs
                } else {
                    muxer.writeSampleData(muxerAudioTrackId, ByteBuffer.wrap(sample.data), bufferInfo)
                    audioSamplesWritten++
                    if (firstWrittenAudioPtsUs < 0L) firstWrittenAudioPtsUs = outPtsUs
                }
                packetsWritten++
                bytesWritten += sample.data.size.toLong()
            }

            if (packetsWritten <= 0L) {
                throw IOException("InProcessStreamRemuxer wrote 0 samples from ${source.displayLabel}")
            }
            if (hasVideo && videoSamplesWritten <= 0L) {
                throw IOException("InProcessStreamRemuxer wrote 0 video samples from ${source.displayLabel}")
            }
            if (hasAudio && audioSamplesWritten <= 0L) {
                throw IOException("InProcessStreamRemuxer wrote 0 audio samples from ${source.displayLabel}")
            }

            coroutineCtx.ensureActive()
            muxer.close()
            muxerOutput = null

            val verified = FastStreamRemuxer.verifyRemuxedOutput(
                outputFile = targetFile,
                expectVideo = hasVideo,
                expectAudio = hasAudio
            )
            completedCleanly = true
            onProgressFraction?.invoke(1f)

            val finalDurationUs = maxOf(
                videoNormalizer?.highestNormalizedPtsUs ?: 0L,
                audioNormalizer?.highestNormalizedPtsUs ?: 0L,
                verified.durationUs
            )
            val summary = RemuxTrackSummary(
                hasVideo = verified.hasVideo,
                hasAudio = verified.hasAudio,
                sampleCount = maxOf(packetsWritten, verified.sampleCount),
                durationUs = finalDurationUs,
                videoSampleCount = maxOf(videoSamplesWritten, verified.videoSampleCount),
                audioSampleCount = maxOf(audioSamplesWritten, verified.audioSampleCount),
                firstVideoPtsUs = verified.firstVideoPtsUs,
                firstAudioPtsUs = verified.firstAudioPtsUs
            )
            AppLog.d(
                TAG,
                "InProcessStreamRemuxer single-source done: video=$videoSamplesWritten, " +
                    "audio=$audioSamplesWritten, bytes=$bytesWritten, outBytes=${targetFile.length()}"
            )
            return RemuxExecutionResult(
                summary = summary,
                engineTag = RemuxPerfTelemetry.ENGINE_IN_PROCESS_CACHE_COPY,
                outputFile = targetFile,
                outputBytes = targetFile.length()
            )
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (!completedCleanly) {
                runCatching { muxerOutput?.closeWithoutFlush() }
                runCatching { if (targetFile.exists()) targetFile.delete() }
            }
            runCatching { session.close() }
        }
    }

    private suspend fun remuxDualSources(
        videoSource: RemuxInputSource,
        audioSource: RemuxInputSource,
        defaultOutputFile: File,
        knownDurationHintUs: Long,
        clipStartUs: Long?,
        clipEndUs: Long?,
        onProgressFraction: ((Float) -> Unit)?,
        resolveOutputFile: ((hasVideo: Boolean, hasAudio: Boolean) -> File)?
    ): RemuxExecutionResult {
        val coroutineCtx = currentCoroutineContext()
        val videoSession = InProcessDemuxSession.open(
            source = videoSource,
            wantVideo = true,
            wantAudio = false
        )
        var audioSession: InProcessDemuxSession? = null
        var targetFile = defaultOutputFile
        var muxerOutput: BufferedSeekableMuxerOutput? = null
        var completedCleanly = false

        try {
            audioSession = InProcessDemuxSession.open(
                source = audioSource,
                wantVideo = false,
                wantAudio = true
            )

            videoSession.primeTracks()
            coroutineCtx.ensureActive()
            audioSession.primeTracks()
            coroutineCtx.ensureActive()

            val rawVideoFmt = videoSession.videoFormat
                ?: throw IOException("No video track found in ${videoSource.displayLabel}")
            val rawAudioFmt = audioSession.audioFormat
                ?: throw IOException("No audio track found in ${audioSource.displayLabel}")

            val firstQueuedVideo = videoSession.peekFirstSample(TrackKind.VIDEO)
            val preparedVideoFmt = prepareVideoFormatForMp4Muxer(rawVideoFmt, firstQueuedVideo?.data)
            val preparedAudioFmt = prepareAudioFormatForMp4Muxer(rawAudioFmt)

            targetFile = resolveOutputFile?.invoke(true, true) ?: defaultOutputFile
            prepareCleanOutputFile(targetFile)

            val out = BufferedSeekableMuxerOutput(targetFile)
            muxerOutput = out
            val muxer = buildInProcessMp4Muxer(out)

            val muxerVideoTrackId = muxer.addTrack(/* sortKey= */ 0, preparedVideoFmt)
            val muxerAudioTrackId = muxer.addTrack(/* sortKey= */ 1, preparedAudioFmt)
            if (preparedVideoFmt.rotationDegrees != 0) {
                muxer.addMetadataEntry(Mp4OrientationData(preparedVideoFmt.rotationDegrees))
            }

            val hasClipping = (clipStartUs != null && clipStartUs > 0L) || (clipEndUs != null && clipEndUs > 0L)
            val effectiveStartUs = (clipStartUs ?: 0L).coerceAtLeast(0L)
            val effectiveEndUs = clipEndUs?.takeIf { it > effectiveStartUs }

            val videoNormalizer = MonotonicTimestampNormalizer(strictMonotonic = false)
            val audioNormalizer = MonotonicTimestampNormalizer(strictMonotonic = true)

            var nextVideo: ExtractedSample? = videoSession.pollNextSample()
            var nextVideoNormPtsUs: Long = nextVideo?.let { videoNormalizer.normalize(it.timeUs) } ?: Long.MAX_VALUE

            var nextAudio: ExtractedSample? = audioSession.pollNextSample()
            var nextAudioNormPtsUs: Long = nextAudio?.let { audioNormalizer.normalize(it.timeUs) } ?: Long.MAX_VALUE

            var clipStarted = !hasClipping || effectiveStartUs <= 0L
            var clipBaseOffsetUs: Long? = null

            val totalInputBytes = (videoSession.totalBytes + audioSession.totalBytes).coerceAtLeast(1L)
            var packetsWritten = 0L
            var videoSamplesWritten = 0L
            var audioSamplesWritten = 0L
            var firstWrittenVideoPtsUs = -1L
            var firstWrittenAudioPtsUs = -1L
            var bytesWritten = 0L
            var sampleCounter = 0

            while (nextVideo != null || nextAudio != null) {
                if ((sampleCounter++ and HOT_LOOP_SAMPLE_BITMASK) == 0) {
                    coroutineCtx.ensureActive()
                    val currentPts = maxOf(
                        videoNormalizer.highestNormalizedPtsUs.coerceAtLeast(0L),
                        audioNormalizer.highestNormalizedPtsUs.coerceAtLeast(0L)
                    )
                    val totalReadBytes = videoSession.bytesReadPosition + audioSession.bytesReadPosition
                    onProgressFraction?.invoke(
                        computeProgressFraction(
                            bytesRead = totalReadBytes,
                            bytesWritten = bytesWritten,
                            totalInputBytes = totalInputBytes,
                            currentPtsUs = currentPts,
                            estimatedDurationUs = knownDurationHintUs
                        )
                    )
                }

                val writeVideo = when {
                    nextVideo == null -> false
                    nextAudio == null -> true
                    else -> nextVideoNormPtsUs <= nextAudioNormPtsUs
                }

                if (writeVideo) {
                    val sample = nextVideo!!
                    val normPtsUs = nextVideoNormPtsUs
                    val isKeyFrame = (sample.flags and C.BUFFER_FLAG_KEY_FRAME) != 0

                    var shouldWrite = true
                    if (hasClipping) {
                        if (!clipStarted) {
                            if (normPtsUs >= effectiveStartUs && isKeyFrame) {
                                clipStarted = true
                                clipBaseOffsetUs = normPtsUs
                            } else {
                                shouldWrite = false
                            }
                        }
                        if (shouldWrite && effectiveEndUs != null && normPtsUs > effectiveEndUs) {
                            nextVideo = null
                            nextVideoNormPtsUs = Long.MAX_VALUE
                            continue
                        }
                    }

                    if (shouldWrite) {
                        val outPtsUs = (normPtsUs - (clipBaseOffsetUs ?: 0L)).coerceAtLeast(0L)
                        val outFlags = sanitizeSampleFlags(sample.flags, isAudio = false)
                        val bufferInfo = BufferInfo(outPtsUs, sample.data.size, outFlags)
                        muxer.writeSampleData(muxerVideoTrackId, ByteBuffer.wrap(sample.data), bufferInfo)
                        videoSamplesWritten++
                        packetsWritten++
                        bytesWritten += sample.data.size.toLong()
                        if (firstWrittenVideoPtsUs < 0L) firstWrittenVideoPtsUs = outPtsUs
                    }

                    nextVideo = videoSession.pollNextSample()
                    nextVideoNormPtsUs = nextVideo?.let { videoNormalizer.normalize(it.timeUs) } ?: Long.MAX_VALUE
                } else {
                    val sample = nextAudio!!
                    val normPtsUs = nextAudioNormPtsUs

                    var shouldWrite = true
                    if (hasClipping) {
                        if (!clipStarted) {
                            shouldWrite = false
                        } else if (effectiveEndUs != null && normPtsUs > effectiveEndUs) {
                            nextAudio = null
                            nextAudioNormPtsUs = Long.MAX_VALUE
                            continue
                        }
                    }

                    if (shouldWrite) {
                        val outPtsUs = (normPtsUs - (clipBaseOffsetUs ?: 0L)).coerceAtLeast(0L)
                        val outFlags = sanitizeSampleFlags(sample.flags, isAudio = true)
                        val bufferInfo = BufferInfo(outPtsUs, sample.data.size, outFlags)
                        muxer.writeSampleData(muxerAudioTrackId, ByteBuffer.wrap(sample.data), bufferInfo)
                        audioSamplesWritten++
                        packetsWritten++
                        bytesWritten += sample.data.size.toLong()
                        if (firstWrittenAudioPtsUs < 0L) firstWrittenAudioPtsUs = outPtsUs
                    }

                    nextAudio = audioSession.pollNextSample()
                    nextAudioNormPtsUs = nextAudio?.let { audioNormalizer.normalize(it.timeUs) } ?: Long.MAX_VALUE
                }
            }

            if (videoSamplesWritten <= 0L || audioSamplesWritten <= 0L) {
                throw IOException(
                    "InProcessStreamRemuxer dual-track incomplete " +
                        "(videoSamples=$videoSamplesWritten, audioSamples=$audioSamplesWritten)"
                )
            }

            coroutineCtx.ensureActive()
            muxer.close()
            muxerOutput = null

            val verified = FastStreamRemuxer.verifyRemuxedOutput(
                outputFile = targetFile,
                expectVideo = true,
                expectAudio = true
            )
            completedCleanly = true
            onProgressFraction?.invoke(1f)

            val finalDurationUs = maxOf(
                videoNormalizer.highestNormalizedPtsUs,
                audioNormalizer.highestNormalizedPtsUs,
                verified.durationUs
            )
            val summary = RemuxTrackSummary(
                hasVideo = verified.hasVideo,
                hasAudio = verified.hasAudio,
                sampleCount = maxOf(packetsWritten, verified.sampleCount),
                durationUs = finalDurationUs,
                videoSampleCount = maxOf(videoSamplesWritten, verified.videoSampleCount),
                audioSampleCount = maxOf(audioSamplesWritten, verified.audioSampleCount),
                firstVideoPtsUs = verified.firstVideoPtsUs,
                firstAudioPtsUs = verified.firstAudioPtsUs
            )
            AppLog.d(
                TAG,
                "InProcessStreamRemuxer dual-source done: video=$videoSamplesWritten, " +
                    "audio=$audioSamplesWritten, bytes=$bytesWritten, outBytes=${targetFile.length()}"
            )
            return RemuxExecutionResult(
                summary = summary,
                engineTag = RemuxPerfTelemetry.ENGINE_IN_PROCESS_CACHE_COPY,
                outputFile = targetFile,
                outputBytes = targetFile.length()
            )
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (!completedCleanly) {
                runCatching { muxerOutput?.closeWithoutFlush() }
                runCatching { if (targetFile.exists()) targetFile.delete() }
            }
            runCatching { videoSession.close() }
            runCatching { audioSession?.close() }
        }
    }

    private fun buildInProcessMp4Muxer(output: BufferedSeekableMuxerOutput): Mp4Muxer {
        return Mp4Muxer.Builder(output)
            .setAttemptStreamableOutputEnabled(false)
            .setSampleBatchingEnabled(true)
            .setSampleCopyingEnabled(false)
            .setAnnexBToAvccConverter(FastAnnexBToAvccConverter())
            .build()
    }

    private fun prepareCleanOutputFile(outputFile: File) {
        if (outputFile.exists()) {
            outputFile.delete()
        }
        outputFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
    }

    internal fun prepareVideoFormatForMp4Muxer(format: Format, firstSampleBytes: ByteArray?): Format {
        val mime = format.sampleMimeType
            ?: throw IOException("Video track has missing MIME type")
        if (!Mp4Muxer.SUPPORTED_VIDEO_SAMPLE_MIME_TYPES.contains(mime)) {
            throw IOException("Unsupported video MIME for in-process Mp4Muxer: $mime")
        }
        if (mime == MimeTypes.VIDEO_H264 && format.initializationData.size < 2) {
            val spsPps = firstSampleBytes?.let { extractAnnexBAvcSpsPps(it) }
                ?: throw IOException("H.264 video track missing SPS/PPS initializationData")
            return format.buildUpon()
                .setInitializationData(listOf(spsPps.first, spsPps.second))
                .build()
        }
        if (mime == MimeTypes.VIDEO_H265 && format.initializationData.isEmpty()) {
            throw IOException("H.265 video track missing VPS/SPS/PPS initializationData")
        }
        return format
    }

    internal fun prepareAudioFormatForMp4Muxer(format: Format): Format {
        val mime = format.sampleMimeType
            ?: throw IOException("Audio track has missing MIME type")
        if (!Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES.contains(mime)) {
            throw IOException("Unsupported audio MIME for in-process Mp4Muxer: $mime")
        }
        if (mime == MimeTypes.AUDIO_AAC) {
            if (format.sampleRate <= 0 || format.channelCount <= 0) {
                throw IOException(
                    "AAC track missing valid sampleRate=${format.sampleRate} or channels=${format.channelCount}"
                )
            }
            val existingCsd = format.initializationData.firstOrNull()
            if (existingCsd == null || existingCsd.size < 2) {
                val freqIdx = samplingFreqIndexForRate(format.sampleRate)
                if (freqIdx < 0 || format.channelCount !in 1..7) {
                    throw IOException("AAC track missing csd-0 and unable to synthesize AudioSpecificConfig")
                }
                val synthesized = FastStreamRemuxer.buildAacAudioSpecificConfig(
                    audioObjectType = 2,
                    samplingFreqIndex = freqIdx,
                    channelConfig = format.channelCount
                )
                return format.buildUpon()
                    .setInitializationData(listOf(synthesized))
                    .build()
            }
        }
        return format
    }

    internal fun resolveTrackBase(anchorRawPtsUs: Long?, trackFirstRawPtsUs: Long): Long {
        if (anchorRawPtsUs == null) return trackFirstRawPtsUs
        return if (abs(trackFirstRawPtsUs - anchorRawPtsUs) <= MonotonicTimestampNormalizer.MAX_AV_INITIAL_OFFSET_US) {
            anchorRawPtsUs
        } else {
            trackFirstRawPtsUs
        }
    }

    private fun sanitizeSampleFlags(rawFlags: Int, isAudio: Boolean): Int {
        var out = 0
        if (isAudio || (rawFlags and C.BUFFER_FLAG_KEY_FRAME) != 0) {
            out = out or C.BUFFER_FLAG_KEY_FRAME
        }
        return out
    }

    private fun computeProgressFraction(
        bytesRead: Long,
        bytesWritten: Long,
        totalInputBytes: Long,
        currentPtsUs: Long,
        estimatedDurationUs: Long
    ): Float {
        val denom = totalInputBytes.coerceAtLeast(1L).toDouble()
        val byRead = (bytesRead.toDouble() / denom).toFloat().coerceIn(0f, 0.98f)
        val byWritten = (bytesWritten.toDouble() / denom).toFloat().coerceIn(0f, 0.98f)
        val byDuration = if (estimatedDurationUs > 0L && currentPtsUs > 0L) {
            (currentPtsUs.toDouble() / estimatedDurationUs.toDouble()).toFloat().coerceIn(0f, 0.98f)
        } else {
            0f
        }
        return maxOf(byRead, byWritten, byDuration).coerceIn(0f, 0.98f)
    }

    private fun extractAnnexBAvcSpsPps(data: ByteArray): Pair<ByteArray, ByteArray>? {
        val startCode4 = byteArrayOf(0, 0, 0, 1)
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        val len = data.size

        fun findNextStartCode(from: Int): Pair<Int, Int>? {
            var k = from
            while (k + 3 <= len) {
                if (data[k].toInt() == 0 && data[k + 1].toInt() == 0) {
                    if (data[k + 2].toInt() == 1) return k to 3
                    if (k + 4 <= len && data[k + 2].toInt() == 0 && data[k + 3].toInt() == 1) return k to 4
                }
                k++
            }
            return null
        }

        var current = findNextStartCode(0)
        var nalCount = 0
        while (current != null && (sps == null || pps == null) && nalCount < 64) {
            val nalStart = current.first + current.second
            val next = findNextStartCode(nalStart)
            val nalEnd = next?.first ?: len
            if (nalStart < nalEnd) {
                val nalType = data[nalStart].toInt() and 0x1F
                if (nalType == 7 && sps == null) {
                    val out = ByteArrayOutputStream(4 + (nalEnd - nalStart))
                    out.write(startCode4)
                    out.write(data, nalStart, nalEnd - nalStart)
                    sps = out.toByteArray()
                } else if (nalType == 8 && pps == null) {
                    val out = ByteArrayOutputStream(4 + (nalEnd - nalStart))
                    out.write(startCode4)
                    out.write(data, nalStart, nalEnd - nalStart)
                    pps = out.toByteArray()
                }
            }
            current = next
            nalCount++
        }
        return if (sps != null && pps != null) sps to pps else null
    }

    private fun samplingFreqIndexForRate(sampleRate: Int): Int {
        for (i in ADTS_SAMPLE_RATES.indices) {
            if (ADTS_SAMPLE_RATES[i] == sampleRate) return i
        }
        return -1
    }

    private val ADTS_SAMPLE_RATES = intArrayOf(
        96_000, 88_200, 64_000, 48_000, 44_100, 32_000,
        24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350
    )

    // =========================================================================
    // In-Process Demux Session (Media3 Extractor + SegmentedDataReader)
    // =========================================================================

    private class InProcessDemuxSession private constructor(
        private val dataReader: SegmentedDataReader,
        private val extractor: Extractor,
        private var extractorInput: ExtractorInput,
        private val wantVideo: Boolean,
        private val wantAudio: Boolean
    ) : Closeable {

        private val positionHolder = PositionHolder()
        private val sampleQueue = ArrayDeque<ExtractedSample>(32)
        private var queuedBytes: Long = 0L
        private var eof: Boolean = false

        var videoFormat: Format? = null
            private set
        var audioFormat: Format? = null
            private set

        private var selectedVideoTrackId: Int = Int.MIN_VALUE
        private var selectedAudioTrackId: Int = Int.MIN_VALUE

        val totalBytes: Long
            get() = dataReader.totalSizeBytes

        val bytesReadPosition: Long
            get() = dataReader.currentPosition

        private val extractorOutput = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                return when (type) {
                    C.TRACK_TYPE_VIDEO -> {
                        if (!wantVideo) DiscardingTrackOutput()
                        else CollectingTrackOutput(trackId = id, hintedKind = TrackKind.VIDEO)
                    }
                    C.TRACK_TYPE_AUDIO -> {
                        if (!wantAudio) DiscardingTrackOutput()
                        else CollectingTrackOutput(trackId = id, hintedKind = TrackKind.AUDIO)
                    }
                    C.TRACK_TYPE_UNKNOWN -> {
                        CollectingTrackOutput(trackId = id, hintedKind = null)
                    }
                    else -> DiscardingTrackOutput()
                }
            }

            override fun endTracks() {
                // Tracks may still emit formats lazily (e.g., H264Reader/AdtsReader in TsExtractor)
            }

            override fun seekMap(seekMap: SeekMap) {
                // Sequential remuxing does not require seek maps
            }
        }

        private inner class CollectingTrackOutput(
            private val trackId: Int,
            hintedKind: TrackKind?
        ) : TrackOutput {
            private var resolvedKind: TrackKind? = hintedKind
            private var activeTrack: Boolean = false
            private var ignoredTrack: Boolean = false
            private var accBuf = ByteArray(INITIAL_TRACK_ACCUM_BYTES)
            private var accLen = 0
            private val discardScratch = ByteArray(4096)

            override fun format(format: Format) {
                val mime = format.sampleMimeType
                val kind = when {
                    MimeTypes.isVideo(mime) -> TrackKind.VIDEO
                    MimeTypes.isAudio(mime) -> TrackKind.AUDIO
                    else -> null
                }
                if (kind == null) {
                    activeTrack = false
                    ignoredTrack = true
                    accLen = 0
                    return
                }

                resolvedKind = kind
                when (kind) {
                    TrackKind.VIDEO -> {
                        if (!wantVideo) {
                            activeTrack = false
                            ignoredTrack = true
                            accLen = 0
                            return
                        }
                        if (selectedVideoTrackId == Int.MIN_VALUE || selectedVideoTrackId == trackId) {
                            selectedVideoTrackId = trackId
                            videoFormat = format
                            activeTrack = true
                            ignoredTrack = false
                        } else {
                            activeTrack = false
                            ignoredTrack = true
                            accLen = 0
                        }
                    }
                    TrackKind.AUDIO -> {
                        if (!wantAudio) {
                            activeTrack = false
                            ignoredTrack = true
                            accLen = 0
                            return
                        }
                        if (selectedAudioTrackId == Int.MIN_VALUE || selectedAudioTrackId == trackId) {
                            selectedAudioTrackId = trackId
                            audioFormat = format
                            activeTrack = true
                            ignoredTrack = false
                        } else {
                            activeTrack = false
                            ignoredTrack = true
                            accLen = 0
                        }
                    }
                }
            }

            @Throws(IOException::class)
            override fun sampleData(
                input: DataReader,
                length: Int,
                allowEndOfInput: Boolean,
                sampleDataPart: Int
            ): Int {
                if (sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN || ignoredTrack) {
                    val toRead = minOf(length, discardScratch.size)
                    val n = input.read(discardScratch, 0, toRead)
                    if (n == C.RESULT_END_OF_INPUT) {
                        if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                        throw EOFException()
                    }
                    return n
                }

                ensureCapacity(accLen + length)
                val n = input.read(accBuf, accLen, length)
                if (n == C.RESULT_END_OF_INPUT) {
                    if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                    throw EOFException()
                }
                accLen += n
                return n
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                if (sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN || ignoredTrack) {
                    data.skipBytes(length)
                    return
                }
                ensureCapacity(accLen + length)
                data.readBytes(accBuf, accLen, length)
                accLen += length
            }

            override fun sampleMetadata(
                timeUs: Long,
                flags: Int,
                size: Int,
                offset: Int,
                cryptoData: TrackOutput.CryptoData?
            ) {
                if (!activeTrack) {
                    accLen = 0
                    return
                }
                if (cryptoData != null) {
                    throw IllegalStateException("Encrypted media samples are not supported in-process")
                }

                val sampleEnd = accLen - offset
                val sampleStart = sampleEnd - size
                if (size > 0 && timeUs != C.TIME_UNSET && sampleStart >= 0 && sampleEnd <= accLen) {
                    val kind = resolvedKind
                    if (kind != null) {
                        val copy = accBuf.copyOfRange(sampleStart, sampleEnd)
                        sampleQueue.addLast(
                            ExtractedSample(
                                trackKind = kind,
                                data = copy,
                                timeUs = timeUs,
                                flags = flags
                            )
                        )
                        queuedBytes += copy.size.toLong()
                    }
                }

                // Preserve trailing `offset` bytes that already belong to the next sample
                if (offset > 0 && sampleEnd >= 0 && sampleEnd < accLen) {
                    val tailLen = accLen - sampleEnd
                    System.arraycopy(accBuf, sampleEnd, accBuf, 0, tailLen)
                    accLen = tailLen
                } else {
                    accLen = 0
                }
            }

            private fun ensureCapacity(required: Int) {
                if (required <= accBuf.size) return
                if (required > MAX_SINGLE_SAMPLE_BYTES) {
                    throw IllegalStateException(
                        "Sample accumulator exceeded max capacity ($required > $MAX_SINGLE_SAMPLE_BYTES)"
                    )
                }
                var nextSize = accBuf.size.coerceAtLeast(INITIAL_TRACK_ACCUM_BYTES)
                while (nextSize < required) {
                    nextSize = (nextSize * 2).coerceAtMost(MAX_SINGLE_SAMPLE_BYTES)
                }
                accBuf = accBuf.copyOf(nextSize)
            }
        }

        init {
            extractor.init(extractorOutput)
        }

        @Throws(IOException::class)
        fun primeTracks() {
            while (!eof) {
                val hasWantedVideo = !wantVideo || videoFormat != null
                val hasWantedAudio = !wantAudio || audioFormat != null
                val hasAllWanted = hasWantedVideo && hasWantedAudio

                val hasAtLeastOneSampleForFoundTracks =
                    (!wantVideo || videoFormat == null || peekFirstSample(TrackKind.VIDEO) != null) &&
                        (!wantAudio || audioFormat == null || peekFirstSample(TrackKind.AUDIO) != null)

                if (hasAllWanted && hasAtLeastOneSampleForFoundTracks) {
                    return
                }

                val hasAnyTrack = videoFormat != null || audioFormat != null
                if (hasAnyTrack && (sampleQueue.size >= MAX_PRIME_SAMPLES || queuedBytes >= MAX_PRIME_BYTES)) {
                    return
                }

                readStep()
            }
        }

        fun peekFirstSample(kind: TrackKind): ExtractedSample? {
            for (s in sampleQueue) {
                if (s.trackKind == kind) return s
            }
            return null
        }

        @Throws(IOException::class)
        fun pollNextSample(): ExtractedSample? {
            while (sampleQueue.isEmpty() && !eof) {
                readStep()
            }
            val next = sampleQueue.removeFirstOrNull() ?: return null
            queuedBytes = (queuedBytes - next.data.size.toLong()).coerceAtLeast(0L)
            return next
        }

        @Throws(IOException::class)
        private fun readStep() {
            positionHolder.position = 0L
            val result = try {
                extractor.read(extractorInput, positionHolder)
            } catch (_: EOFException) {
                Extractor.RESULT_END_OF_INPUT
            }
            when (result) {
                Extractor.RESULT_CONTINUE -> Unit
                Extractor.RESULT_SEEK -> {
                    extractorInput = dataReader.openExtractorInput(positionHolder.position)
                }
                Extractor.RESULT_END_OF_INPUT -> {
                    eof = true
                }
                else -> {
                    throw IOException("Unexpected Media3 extractor read result: $result")
                }
            }
        }

        override fun close() {
            sampleQueue.clear()
            runCatching { extractor.release() }
            runCatching { dataReader.close() }
        }

        companion object {
            @Throws(IOException::class)
            fun open(
                source: RemuxInputSource,
                wantVideo: Boolean,
                wantAudio: Boolean
            ): InProcessDemuxSession {
                val dataReader = when (source) {
                    is RemuxInputSource.FileSource -> SegmentedDataReader(listOf(source.file))
                    is RemuxInputSource.SegmentedSource -> SegmentedDataReader(
                        segments = source.segmentFiles,
                        initSegment = source.initFile,
                        stripLeadingId3v2 = source.stripLeadingId3v2
                    )
                }

                if (dataReader.totalSizeBytes <= 0L) {
                    dataReader.close()
                    throw IOException("Empty media source: ${source.displayLabel}")
                }

                var extractorInput = dataReader.openExtractorInput(0L)
                val candidates: List<Extractor> = listOf(
                    FragmentedMp4Extractor(
                        SubtitleParser.Factory.UNSUPPORTED,
                        FragmentedMp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA
                    ),
                    Mp4Extractor(
                        SubtitleParser.Factory.UNSUPPORTED,
                        Mp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA
                    ),
                    TsExtractor(
                        TsExtractor.MODE_HLS,
                        TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
                        SubtitleParser.Factory.UNSUPPORTED,
                        TimestampAdjuster(0),
                        DefaultTsPayloadReaderFactory(
                            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                                DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM,
                            emptyList()
                        ),
                        TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES
                    ),
                    AdtsExtractor()
                )

                var chosen: Extractor? = null
                try {
                    for (candidate in candidates) {
                        val sniffed = try {
                            candidate.sniff(extractorInput)
                        } catch (_: EOFException) {
                            false
                        } finally {
                            extractorInput.resetPeekPosition()
                        }

                        if (sniffed) {
                            chosen = candidate
                            break
                        }

                        // If a failed sniffer advanced the stream position, reset back to byte 0
                        if (extractorInput.position != 0L) {
                            extractorInput = dataReader.openExtractorInput(0L)
                        }
                    }

                    // Fallback for tiny (<4-frame) raw ADTS AAC files where AdtsExtractor.sniff returns false
                    if (chosen == null) {
                        val firstFile = when (source) {
                            is RemuxInputSource.FileSource -> source.file
                            is RemuxInputSource.SegmentedSource -> source.segmentFiles.firstOrNull { it.exists() && it.length() > 0L }
                        }
                        if (firstFile != null && FastStreamRemuxer.isRawAdtsAacFile(firstFile)) {
                            extractorInput = dataReader.openExtractorInput(0L)
                            chosen = AdtsExtractor()
                        }
                    }

                    if (chosen == null) {
                        throw IOException("No Media3 extractor sniffed ${source.displayLabel}")
                    }

                    // Release unused candidate extractors
                    for (candidate in candidates) {
                        if (candidate !== chosen) {
                            runCatching { candidate.release() }
                        }
                    }

                    return InProcessDemuxSession(
                        dataReader = dataReader,
                        extractor = chosen,
                        extractorInput = extractorInput,
                        wantVideo = wantVideo,
                        wantAudio = wantAudio
                    )
                } catch (t: Throwable) {
                    for (candidate in candidates) {
                        runCatching { candidate.release() }
                    }
                    runCatching { dataReader.close() }
                    throw t
                }
            }
        }
    }

    // =========================================================================
    // Fast Zero-Allocation Annex-B -> AVCC Converter (3-Byte Stride ByteArray Scan)
    // =========================================================================

    private class FastAnnexBToAvccConverter : AnnexBToAvccConverter {
        private var nalStarts = IntArray(16)
        private var nalLengths = IntArray(16)
        private var outBytes = ByteArray(128 * 1024)
        private var scratchIn = ByteArray(0)

        override fun process(inputBuffer: ByteBuffer): ByteBuffer {
            val remaining = inputBuffer.remaining()
            if (remaining <= 0) return inputBuffer

            val bytes: ByteArray
            val start: Int
            val end: Int
            if (inputBuffer.hasArray()) {
                bytes = inputBuffer.array()
                start = inputBuffer.arrayOffset() + inputBuffer.position()
                end = start + remaining
            } else {
                if (scratchIn.size < remaining) {
                    scratchIn = ByteArray(remaining)
                }
                val dup = inputBuffer.duplicate()
                dup.get(scratchIn, 0, remaining)
                bytes = scratchIn
                start = 0
                end = remaining
            }

            var nalCount = 0
            var totalOutBytes = 0
            var pos = skipZerosToStartCode(bytes, start, end)

            while (pos < end) {
                val nalStart = pos + 3 // after 0x00 0x00 0x01
                if (nalStart >= end) break
                val nalEnd = findNextZeroRunOrStartCode(bytes, nalStart, end)
                val nalLen = nalEnd - nalStart
                if (nalCount == nalStarts.size) {
                    nalStarts = nalStarts.copyOf(nalStarts.size * 2)
                    nalLengths = nalLengths.copyOf(nalLengths.size * 2)
                }
                nalStarts[nalCount] = nalStart
                nalLengths[nalCount] = nalLen
                nalCount++
                totalOutBytes += 4 + nalLen
                pos = skipZerosToStartCode(bytes, nalEnd, end)
            }

            if (nalCount == 0) {
                // Fallback to Media3 default converter if input was unexpected
                return AnnexBToAvccConverter.DEFAULT.process(inputBuffer)
            }

            if (outBytes.size < totalOutBytes) {
                var nextCap = outBytes.size.coerceAtLeast(128 * 1024)
                while (nextCap < totalOutBytes) {
                    nextCap *= 2
                }
                outBytes = ByteArray(nextCap)
            }

            var outPos = 0
            for (k in 0 until nalCount) {
                val len = nalLengths[k]
                outBytes[outPos] = ((len ushr 24) and 0xFF).toByte()
                outBytes[outPos + 1] = ((len ushr 16) and 0xFF).toByte()
                outBytes[outPos + 2] = ((len ushr 8) and 0xFF).toByte()
                outBytes[outPos + 3] = (len and 0xFF).toByte()
                outPos += 4
                System.arraycopy(bytes, nalStarts[k], outBytes, outPos, len)
                outPos += len
            }

            inputBuffer.position(inputBuffer.limit())
            return ByteBuffer.wrap(outBytes, 0, totalOutBytes)
        }

        private fun skipZerosToStartCode(bytes: ByteArray, from: Int, end: Int): Int {
            var i = from
            while (i + 2 < end) {
                val b0 = bytes[i].toInt()
                val b1 = bytes[i + 1].toInt()
                val b2 = bytes[i + 2].toInt()
                if (b0 == 0 && b1 == 0) {
                    if (b2 == 1) return i
                    if (b2 == 0) {
                        i++
                        continue
                    }
                }
                return end
            }
            return end
        }

        private fun findNextZeroRunOrStartCode(bytes: ByteArray, from: Int, end: Int): Int {
            var i = from
            val limit = end - 2
            while (i < limit) {
                val b2 = bytes[i + 2].toInt()
                if (b2 != 0 && b2 != 1) {
                    i += 3
                } else if (b2 == 1) {
                    if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0) {
                        return i
                    }
                    i += 3
                } else { // b2 == 0
                    val b1 = bytes[i + 1].toInt()
                    if (b1 == 0) {
                        if (bytes[i].toInt() == 0) {
                            return i
                        }
                        i += 1
                    } else {
                        i += 2
                    }
                }
            }
            return end
        }
    }

    // =========================================================================
    // 1 MB Write-Buffered SeekableMuxerOutput for Media3 Mp4Muxer
    // =========================================================================

    private class BufferedSeekableMuxerOutput(file: File) : SeekableMuxerOutput {
        private val raf = RandomAccessFile(file, "rw")
        private val channel: FileChannel = raf.channel
        private val writeBytes = ByteArray(WRITE_BUFFER_BYTES)
        private val writeBuf: ByteBuffer = ByteBuffer.wrap(writeBytes)
        private var writePos: Int = 0

        private var logicalPosition: Long = 0L
        private var logicalSize: Long = 0L
        private var bufferStartOffset: Long = 0L
        private var open: Boolean = true

        init {
            channel.truncate(0L)
        }

        override fun getPosition(): Long = logicalPosition

        @Throws(IOException::class)
        override fun setPosition(position: Long) {
            if (position == logicalPosition) return
            flushBuffer()
            logicalPosition = position
            bufferStartOffset = position
        }

        @Throws(IOException::class)
        override fun getSize(): Long = logicalSize

        @Throws(IOException::class)
        override fun truncate(size: Long) {
            flushBuffer()
            channel.truncate(size)
            if (logicalSize > size) logicalSize = size
            if (logicalPosition > size) logicalPosition = size
            bufferStartOffset = logicalPosition
        }

        @Throws(IOException::class)
        override fun write(src: ByteBuffer): Int {
            if (!open) throw IOException("BufferedSeekableMuxerOutput is closed")
            val totalToWrite = src.remaining()
            if (totalToWrite == 0) return 0

            if (writePos == 0) {
                bufferStartOffset = logicalPosition
            }

            if (totalToWrite <= WRITE_BUFFER_BYTES - writePos) {
                copyIntoWriteBuffer(src, totalToWrite)
                logicalPosition += totalToWrite
                if (logicalPosition > logicalSize) logicalSize = logicalPosition
                return totalToWrite
            }

            flushBuffer()

            if (totalToWrite >= WRITE_BUFFER_BYTES) {
                var pos = logicalPosition
                while (src.hasRemaining()) {
                    val n = channel.write(src, pos)
                    if (n <= 0) throw IOException("Short write to FileChannel at offset $pos")
                    pos += n
                }
                logicalPosition = pos
                bufferStartOffset = pos
                if (logicalPosition > logicalSize) logicalSize = logicalPosition
                return totalToWrite
            }

            bufferStartOffset = logicalPosition
            copyIntoWriteBuffer(src, totalToWrite)
            logicalPosition += totalToWrite
            if (logicalPosition > logicalSize) logicalSize = logicalPosition
            return totalToWrite
        }

        private fun copyIntoWriteBuffer(src: ByteBuffer, count: Int) {
            if (src.hasArray()) {
                System.arraycopy(
                    src.array(),
                    src.arrayOffset() + src.position(),
                    writeBytes,
                    writePos,
                    count
                )
                src.position(src.position() + count)
            } else {
                src.get(writeBytes, writePos, count)
            }
            writePos += count
        }

        override fun isOpen(): Boolean = open

        @Throws(IOException::class)
        override fun close() {
            if (!open) return
            open = false
            try {
                flushBuffer()
            } finally {
                runCatching { channel.close() }
                runCatching { raf.close() }
            }
        }

        fun closeWithoutFlush() {
            if (!open) return
            open = false
            writePos = 0
            runCatching { channel.close() }
            runCatching { raf.close() }
        }

        @Throws(IOException::class)
        private fun flushBuffer() {
            if (writePos <= 0) return
            writeBuf.position(0)
            writeBuf.limit(writePos)
            var pos = bufferStartOffset
            while (writeBuf.hasRemaining()) {
                val n = channel.write(writeBuf, pos)
                if (n <= 0) throw IOException("Failed to flush muxer write buffer at offset $pos")
                pos += n
            }
            writePos = 0
            bufferStartOffset = logicalPosition
        }
    }
}
