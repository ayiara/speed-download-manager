package com.sdm.speeddownloadmanager.engine.dash

import com.sdm.speeddownloadmanager.engine.hls.HlsVariant
import com.sdm.speeddownloadmanager.util.SubtitleConverter
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

data class DashSegment(
    val index: Int,
    val url: String,
    val durationSeconds: Double = 0.0,
    val byteRangeOffset: Long? = null,
    val byteRangeLength: Long? = null
)

data class DashVideoTrack(
    val id: String,
    val width: Int? = null,
    val height: Int? = null,
    val bandwidth: Long = 0L,
    val codecs: String? = null,
    val frameRate: String? = null,
    val mimeType: String? = null,
    val initSegmentUrl: String? = null,
    val initByteRangeOffset: Long? = null,
    val initByteRangeLength: Long? = null,
    val segments: List<DashSegment> = emptyList(),
    val totalDurationSeconds: Double? = null,
    val isDrmProtected: Boolean = false,
    val drmSchemes: List<String> = emptyList()
) {
    val shortResolutionLabel: String?
        get() = HlsVariant.formatStandardResolutionLabel(width, height)

    val formattedResolutionWithDimensions: String?
        get() = when {
            width != null && width > 0 && height != null && height > 0 -> {
                val standard = HlsVariant.formatStandardResolutionLabel(width, height) ?: "${height}p"
                "$standard ($width\u00D7$height)"
            }
            height != null && height > 0 ->
                HlsVariant.formatStandardResolutionLabel(null, height) ?: "${height}p"
            else -> null
        }

    val bitrateLabel: String?
        get() = HlsVariant.formatBitrate(bandwidth)

    val codecShortLabel: String?
        get() = formatShortCodecLabel(codecs)

    val label: String
        get() {
            val res = if (width != null && height != null && width > 0 && height > 0) {
                "${width}x${height}"
            } else {
                null
            }
            val built = HlsVariant.buildLabel(
                resolution = res,
                height = height,
                bandwidth = bandwidth
            )
            return built.ifBlank { id.ifBlank { "Video" } }
        }

    val estimatedSizeBytes: Long?
        get() {
            val dur = totalDurationSeconds?.takeIf { it > 0.0 } ?: return null
            if (bandwidth <= 0L) return null
            return ((bandwidth.toDouble() * dur) / 8.0).toLong().takeIf { it > 0L }
        }
}

data class DashAudioTrack(
    val id: String,
    val language: String? = null,
    val label: String? = null,
    val bandwidth: Long = 0L,
    val codecs: String? = null,
    val mimeType: String? = null,
    val initSegmentUrl: String? = null,
    val initByteRangeOffset: Long? = null,
    val initByteRangeLength: Long? = null,
    val segments: List<DashSegment> = emptyList(),
    val totalDurationSeconds: Double? = null,
    val isDrmProtected: Boolean = false,
    val drmSchemes: List<String> = emptyList()
) {
    val displayLanguageBadge: String?
        get() = SubtitleConverter.extractLanguageBadge(
            language = language,
            label = label
        )

    val bitrateLabel: String?
        get() = HlsVariant.formatBitrate(bandwidth)

    val codecShortLabel: String?
        get() = formatShortCodecLabel(codecs)

    val displayTitle: String
        get() {
            val parts = buildList {
                val primary = label?.takeIf { it.isNotBlank() }
                    ?: displayLanguageBadge
                    ?: id.takeIf { it.isNotBlank() }
                    ?: "Audio"
                add(primary)
                codecShortLabel?.let { add(it) }
                bitrateLabel?.let { add(it) }
            }
            return parts.joinToString(" • ")
        }

    val estimatedSizeBytes: Long?
        get() {
            val dur = totalDurationSeconds?.takeIf { it > 0.0 } ?: return null
            if (bandwidth <= 0L) return null
            return ((bandwidth.toDouble() * dur) / 8.0).toLong().takeIf { it > 0L }
        }
}

data class DashSubtitleTrack(
    val id: String,
    val language: String? = null,
    val label: String? = null,
    val mimeType: String? = null,
    val url: String,
    val formatExtension: String
) {
    val displayLanguageBadge: String?
        get() = SubtitleConverter.extractLanguageBadge(
            language = language,
            label = label,
            url = url
        )
}

data class DashManifest(
    val manifestUrl: String,
    val mediaPresentationDurationSeconds: Double? = null,
    val isLiveStream: Boolean = false,
    val isDrmProtected: Boolean = false,
    val drmSchemes: List<String> = emptyList(),
    val videoTracks: List<DashVideoTrack> = emptyList(),
    val audioTracks: List<DashAudioTrack> = emptyList(),
    val subtitleTracks: List<DashSubtitleTrack> = emptyList()
) {
    val playableVideoTracks: List<DashVideoTrack>
        get() = videoTracks.filter { !it.isDrmProtected && it.segments.isNotEmpty() }

    val playableAudioTracks: List<DashAudioTrack>
        get() = audioTracks.filter { !it.isDrmProtected && it.segments.isNotEmpty() }

    val hasPlayableTracks: Boolean
        get() = playableVideoTracks.isNotEmpty() || playableAudioTracks.isNotEmpty()
}

/**
 * Compact persisted track selection descriptor stored inside `DownloadTaskEntity.audioPlaylistUrl`
 * for `DownloadType.DASH` tasks without requiring any Room schema change.
 */
data class DashTrackSelection(
    val videoTrackId: String?,
    val audioTrackId: String?
) {
    fun encode(): String {
        val v = videoTrackId?.let { URLEncoder.encode(it, "UTF-8") }.orEmpty()
        val a = audioTrackId?.let { URLEncoder.encode(it, "UTF-8") }.orEmpty()
        return "${PREFIX}v=$v&a=$a"
    }

    companion object {
        private const val PREFIX = "dash:"

        fun decode(raw: String?): DashTrackSelection? {
            val trimmed = raw?.trim() ?: return null
            if (!trimmed.startsWith(PREFIX)) return null
            val body = trimmed.removePrefix(PREFIX)
            var videoId: String? = null
            var audioId: String? = null
            for (pair in body.split('&')) {
                val key = pair.substringBefore('=')
                val value = pair.substringAfter('=', "")
                val decoded = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
                    .takeIf { it.isNotEmpty() }
                when (key) {
                    "v" -> videoId = decoded
                    "a" -> audioId = decoded
                }
            }
            return DashTrackSelection(videoTrackId = videoId, audioTrackId = audioId)
        }
    }
}

internal fun formatShortCodecLabel(rawCodecs: String?): String? {
    val codec = rawCodecs?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
    val primary = codec.substringBefore(',').trim()
    return when {
        primary.startsWith("avc1") || primary.startsWith("avc3") || primary == "h264" -> "H.264"
        primary.startsWith("hvc1") || primary.startsWith("hev1") || primary == "hevc" -> "HEVC"
        primary.startsWith("vp09") || primary.startsWith("vp9") -> "VP9"
        primary.startsWith("vp08") || primary == "vp8" -> "VP8"
        primary.startsWith("av01") -> "AV1"
        primary.startsWith("mp4a") -> "AAC"
        primary == "opus" -> "Opus"
        primary == "vorbis" -> "Vorbis"
        primary == "ac-3" -> "AC-3"
        primary == "ec-3" -> "E-AC-3"
        primary == "flac" -> "FLAC"
        primary == "wvtt" -> "WebVTT"
        else -> primary.uppercase(Locale.US).take(10)
    }
}
