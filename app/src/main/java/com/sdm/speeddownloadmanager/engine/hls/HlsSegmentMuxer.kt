package com.sdm.speeddownloadmanager.engine.hls

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.StorageSpaceGuard
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil

data class HlsLocalSegment(
    val file: File,
    val durationSeconds: Double
)

data class HlsMuxResult(
    val outputFile: File,
    val mimeType: String,
    val fileExtension: String,
    val usedFallback: Boolean,
    val fallbackReason: String? = null
)

class HlsSegmentMuxer(
    private val context: Context
) {

    @OptIn(UnstableApi::class)
    suspend fun mergeAndRemux(
        taskDir: File,
        initSegmentFile: File?,
        videoSegments: List<HlsLocalSegment>,
        audioInitSegmentFile: File? = null,
        audioSegments: List<HlsLocalSegment> = emptyList(),
        clipStartMs: Long? = null,
        clipEndMs: Long? = null
    ): HlsMuxResult = withContext(Dispatchers.IO) {
        if (videoSegments.isEmpty()) {
            throw IOException(localizedString(R.string.error_hls_mux_no_segments))
        }

        val validVideoInit = initSegmentFile?.takeIf { it.exists() && it.length() > 0L }
        val validAudioInit = audioInitSegmentFile?.takeIf { it.exists() && it.length() > 0L }
        val outputMp4File = File(taskDir, "output_final.mp4")

        val generatedPlaylists = mutableListOf<File>()

        try {
            val entryPlaylistFile = buildLocalPlaylists(
                taskDir = taskDir,
                videoInitSegmentFile = validVideoInit,
                videoSegments = videoSegments,
                audioInitSegmentFile = validAudioInit,
                audioSegments = audioSegments,
                createdFiles = generatedPlaylists
            )

            if (outputMp4File.exists()) {
                outputMp4File.delete()
            }

            transmuxWithMedia3(
                playlistFile = entryPlaylistFile,
                outputMp4File = outputMp4File,
                clipStartMs = clipStartMs,
                clipEndMs = clipEndMs
            )

            if (!outputMp4File.exists() || outputMp4File.length() <= 0L) {
                throw IOException(localizedString(R.string.error_hls_mux_empty_output))
            }

            deleteFilesQuietly(generatedPlaylists)

            HlsMuxResult(
                outputFile = outputMp4File,
                mimeType = "video/mp4",
                fileExtension = "mp4",
                usedFallback = false
            )
        } catch (e: CancellationException) {
            runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
            deleteFilesQuietly(generatedPlaylists)
            throw e
        } catch (e: Throwable) {
            runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
            deleteFilesQuietly(generatedPlaylists)
            StorageSpaceGuard.rethrowIfNoSpace(context, e)

            val reason = "${e.javaClass.simpleName}: ${e.message}"

            // Never silently fall back to video-only concatenation when separate audio tracks exist (would produce mute video)
            if (audioSegments.isNotEmpty()) {
                AppLog.e(
                    DEBUG_TAG,
                    "Media3 Transformer remux gagal pada stream dual-track video+audio ($reason). Menolak fallback bisu.",
                    e
                )
                throw NonRetryableDownloadException(
                    localizedString(R.string.error_hls_dual_track_mux_failed, reason)
                )
            }

            AppLog.e(
                DEBUG_TAG,
                "Media3 Transformer remux gagal ($reason). Menggunakan fallback penggabungan stream mentah.",
                e
            )

            val isVideoFmp4 = validVideoInit != null
            val fallbackFile = File(taskDir, if (isVideoFmp4) "merged_stream.m4s" else "merged_stream.ts")
            concatenateSegmentsForFallback(
                initSegmentFile = validVideoInit,
                segmentFiles = videoSegments.map { it.file },
                destinationFile = fallbackFile
            )

            if (isVideoFmp4) {
                HlsMuxResult(
                    outputFile = fallbackFile,
                    mimeType = "video/mp4",
                    fileExtension = "mp4",
                    usedFallback = true,
                    fallbackReason = reason
                )
            } else {
                HlsMuxResult(
                    outputFile = fallbackFile,
                    mimeType = "video/mp2t",
                    fileExtension = "ts",
                    usedFallback = true,
                    fallbackReason = reason
                )
            }
        }
    }

    private suspend fun buildLocalPlaylists(
        taskDir: File,
        videoInitSegmentFile: File?,
        videoSegments: List<HlsLocalSegment>,
        audioInitSegmentFile: File?,
        audioSegments: List<HlsLocalSegment>,
        createdFiles: MutableList<File>
    ): File {
        if (audioSegments.isEmpty()) {
            // Single-source HLS: audio is already muxed inside the video .ts/.m4s segments
            val localMediaPlaylist = File(taskDir, LOCAL_MEDIA_PLAYLIST_NAME)
            writeMediaPlaylist(
                playlistFile = localMediaPlaylist,
                initSegmentFile = videoInitSegmentFile,
                segments = videoSegments
            )
            createdFiles.add(localMediaPlaylist)
            AppLog.d(
                DEBUG_TAG,
                "HlsSegmentMuxer: membuat ${localMediaPlaylist.name} (${videoSegments.size} segmen, fMP4=${videoInitSegmentFile != null})"
            )
            return localMediaPlaylist
        }

        // Dual-source HLS: separate video + audio playlists joined via local_master.m3u8
        val localVideoPlaylist = File(taskDir, LOCAL_VIDEO_PLAYLIST_NAME)
        val localAudioPlaylist = File(taskDir, LOCAL_AUDIO_PLAYLIST_NAME)
        val localMasterPlaylist = File(taskDir, LOCAL_MASTER_PLAYLIST_NAME)

        writeMediaPlaylist(
            playlistFile = localVideoPlaylist,
            initSegmentFile = videoInitSegmentFile,
            segments = videoSegments
        )
        createdFiles.add(localVideoPlaylist)

        writeMediaPlaylist(
            playlistFile = localAudioPlaylist,
            initSegmentFile = audioInitSegmentFile,
            segments = audioSegments
        )
        createdFiles.add(localAudioPlaylist)

        val masterVersion = if (videoInitSegmentFile != null || audioInitSegmentFile != null) 7 else 3
        val masterContent = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:$masterVersion")
            appendLine(
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Default\",DEFAULT=YES,AUTOSELECT=YES,URI=\"${localAudioPlaylist.name}\""
            )
            appendLine("#EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO=\"aud\"")
            appendLine(localVideoPlaylist.name)
        }
        localMasterPlaylist.writeText(masterContent, Charsets.UTF_8)
        createdFiles.add(localMasterPlaylist)

        AppLog.d(
            DEBUG_TAG,
            "HlsSegmentMuxer: membuat ${localMasterPlaylist.name} " +
                "(video=${videoSegments.size} segmen, audio=${audioSegments.size} segmen)"
        )
        return localMasterPlaylist
    }

    private suspend fun writeMediaPlaylist(
        playlistFile: File,
        initSegmentFile: File?,
        segments: List<HlsLocalSegment>
    ) {
        var maxDuration = 0.0
        for (segment in segments) {
            currentCoroutineContext().ensureActive()
            if (!segment.file.exists() || segment.file.length() <= 0L) {
                throw IOException(
                    localizedString(R.string.error_hls_mux_segment_missing, segment.file.name)
                )
            }
            val effectiveDuration = segment.durationSeconds.takeIf { it > 0.0 } ?: DEFAULT_SEGMENT_DURATION_SEC
            if (effectiveDuration > maxDuration) {
                maxDuration = effectiveDuration
            }
        }

        val targetDuration = ceil(maxDuration).toInt().coerceAtLeast(1)
        val hlsVersion = if (initSegmentFile != null) 7 else 3

        val content = buildString(segments.size * 48) {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:$hlsVersion")
            appendLine("#EXT-X-TARGETDURATION:$targetDuration")
            appendLine("#EXT-X-MEDIA-SEQUENCE:0")
            appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
            if (initSegmentFile != null) {
                appendLine("#EXT-X-MAP:URI=\"${initSegmentFile.name}\"")
            }
            for (segment in segments) {
                val dur = segment.durationSeconds.takeIf { it > 0.0 } ?: DEFAULT_SEGMENT_DURATION_SEC
                appendLine(String.format(Locale.US, "#EXTINF:%.6f,", dur))
                appendLine(segment.file.name)
            }
            appendLine("#EXT-X-ENDLIST")
        }

        playlistFile.writeText(content, Charsets.UTF_8)
    }

    @OptIn(UnstableApi::class)
    private suspend fun transmuxWithMedia3(
        playlistFile: File,
        outputMp4File: File,
        clipStartMs: Long?,
        clipEndMs: Long?
    ): ExportResult = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            val settled = AtomicBoolean(false)
            lateinit var transformer: Transformer

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (!settled.compareAndSet(false, true)) return
                    AppLog.d(
                        DEBUG_TAG,
                        "Media3 Transformer selesai transmux ke ${outputMp4File.name}: " +
                            "videoEncoderName=${exportResult.videoEncoderName}, " +
                            "audioEncoderName=${exportResult.audioEncoderName}, " +
                            "durationMs=${exportResult.approximateDurationMs}, " +
                            "fileSizeBytes=${exportResult.fileSizeBytes}, " +
                            "videoMimeType=${exportResult.videoMimeType}, " +
                            "audioMimeType=${exportResult.audioMimeType}, " +
                            "sampleRate=${exportResult.sampleRate}, " +
                            "channelCount=${exportResult.channelCount}"
                    )
                    if (continuation.isActive) {
                        continuation.resume(exportResult)
                    }
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    if (!settled.compareAndSet(false, true)) return
                    AppLog.e(
                        DEBUG_TAG,
                        "Media3 Transformer error saat transmux ${playlistFile.name} " +
                            "(code=${exportException.errorCodeName}): ${exportException.message}",
                        exportException
                    )
                    if (continuation.isActive) {
                        continuation.resumeWithException(exportException)
                    }
                }
            }

            transformer = Transformer.Builder(context.applicationContext)
                .addListener(listener)
                .build()

            val mediaItemBuilder = MediaItem.Builder()
                .setUri(Uri.fromFile(playlistFile))
                .setMimeType(MimeTypes.APPLICATION_M3U8)

            val hasClipping = (clipStartMs != null && clipStartMs > 0L) || (clipEndMs != null && clipEndMs > 0L)
            if (hasClipping) {
                val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                if (clipStartMs != null && clipStartMs > 0L) {
                    clipBuilder.setStartPositionMs(clipStartMs)
                }
                if (clipEndMs != null && clipEndMs > 0L) {
                    clipBuilder.setEndPositionMs(clipEndMs)
                }
                mediaItemBuilder.setClippingConfiguration(clipBuilder.build())
            }

            val editedMediaItem = EditedMediaItem.Builder(mediaItemBuilder.build()).build()

            continuation.invokeOnCancellation {
                if (settled.compareAndSet(false, true)) {
                    val cancelOnMain = Runnable {
                        runCatching { transformer.cancel() }
                        runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        cancelOnMain.run()
                    } else {
                        Handler(Looper.getMainLooper()).post(cancelOnMain)
                    }
                }
            }

            try {
                AppLog.d(
                    DEBUG_TAG,
                    "Media3 Transformer mulai transmux ${playlistFile.name} -> ${outputMp4File.absolutePath} " +
                        "(clipStartMs=$clipStartMs, clipEndMs=$clipEndMs)"
                )
                transformer.start(editedMediaItem, outputMp4File.absolutePath)
            } catch (e: Throwable) {
                if (settled.compareAndSet(false, true)) {
                    AppLog.e(
                        DEBUG_TAG,
                        "Media3 Transformer gagal memulai transmux: ${e.message}",
                        e
                    )
                    runCatching { if (outputMp4File.exists()) outputMp4File.delete() }
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }
            }
        }
    }

    private suspend fun concatenateSegmentsForFallback(
        initSegmentFile: File?,
        segmentFiles: List<File>,
        destinationFile: File
    ) {
        if (destinationFile.exists()) {
            destinationFile.delete()
        }

        val buffer = ByteArray(COPY_BUFFER_SIZE)
        try {
            BufferedOutputStream(FileOutputStream(destinationFile), COPY_BUFFER_SIZE).use { output ->
                if (initSegmentFile != null) {
                    copyFileToStream(initSegmentFile, output, buffer)
                }
                for (segmentFile in segmentFiles) {
                    currentCoroutineContext().ensureActive()
                    if (!segmentFile.exists() || segmentFile.length() <= 0L) {
                        throw IOException(
                            localizedString(R.string.error_hls_mux_segment_missing, segmentFile.name)
                        )
                    }
                    copyFileToStream(segmentFile, output, buffer)
                }
                output.flush()
            }
        } catch (e: CancellationException) {
            runCatching { if (destinationFile.exists()) destinationFile.delete() }
            throw e
        } catch (e: Throwable) {
            runCatching { if (destinationFile.exists()) destinationFile.delete() }
            StorageSpaceGuard.rethrowIfNoSpace(context, e)
            throw e
        }
    }

    private suspend fun copyFileToStream(
        source: File,
        output: BufferedOutputStream,
        buffer: ByteArray
    ) {
        BufferedInputStream(FileInputStream(source), COPY_BUFFER_SIZE).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val bytesRead = input.read(buffer)
                if (bytesRead == -1) break
                output.write(buffer, 0, bytesRead)
            }
        }
    }

    private fun deleteFilesQuietly(files: List<File>) {
        for (file in files) {
            runCatching {
                if (file.exists()) {
                    file.delete()
                }
            }
        }
    }

    private fun localizedString(@StringRes resId: Int, vararg args: Any): String {
        val localized = LocaleHelper.localizedContext(context.applicationContext)
        return if (args.isEmpty()) localized.getString(resId) else localized.getString(resId, *args)
    }

    companion object {
        private const val DEBUG_TAG = "SDM_DEBUG"
        private const val COPY_BUFFER_SIZE = 64 * 1024
        private const val DEFAULT_SEGMENT_DURATION_SEC = 4.0

        private const val LOCAL_MEDIA_PLAYLIST_NAME = "local_media.m3u8"
        private const val LOCAL_VIDEO_PLAYLIST_NAME = "local_video.m3u8"
        private const val LOCAL_AUDIO_PLAYLIST_NAME = "local_audio.m3u8"
        private const val LOCAL_MASTER_PLAYLIST_NAME = "local_master.m3u8"
    }
}
