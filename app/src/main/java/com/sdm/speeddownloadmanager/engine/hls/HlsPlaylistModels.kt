package com.sdm.speeddownloadmanager.engine.hls

import java.util.Locale

enum class HlsEncryptionMethod {
    NONE,
    AES_128,
    UNSUPPORTED
}

data class HlsMediaMetrics(
    val totalDurationSeconds: Double,
    val estimatedSizeBytes: Long?,
    val resolutionHint: String?,
    val isEstimatedSize: Boolean = true,
)

data class HlsAudioRendition(
    val groupId: String,
    val name: String,
    val language: String? = null,
    val isDefault: Boolean = false,
    val autoSelect: Boolean = false,
    val uri: String? = null,
)

data class HlsSubtitleRendition(
    val groupId: String,
    val name: String,
    val language: String? = null,
    val isDefault: Boolean = false,
    val autoSelect: Boolean = false,
    val uri: String? = null,
)

data class HlsVariant(
    val url: String,
    val resolution: String?,
    val width: Int?,
    val height: Int?,
    val bandwidth: Long,
    val averageBandwidth: Long? = null,
    val codecs: String? = null,
    val frameRate: Double? = null,
    val label: String,
    val audioGroupId: String? = null,
    val audioPlaylistUrl: String? = null,
    val estimatedSizeBytes: Long? = null,
    val isEstimatedSize: Boolean = true,
    val durationSeconds: Double? = null,
    val probeSegment: HlsSegmentInfo? = null,
) {
    val shortResolutionLabel: String?
        get() = formatStandardResolutionLabel(width, height)
            ?: resolution?.takeIf { it.isNotBlank() }

    val formattedResolutionWithDimensions: String?
        get() = when {
            (width != null) && (width > 0) && (height != null) && (height > 0) -> {
                val standard = formatStandardResolutionLabel(width, height) ?: "${height}p"
                "$standard ($width\u00D7$height)"
            }
            (height != null) && (height > 0) -> formatStandardResolutionLabel(null, height) ?: "${height}p"
            !resolution.isNullOrBlank() -> resolution.replace("x", "\u00D7", ignoreCase = true)
            else -> null
        }

    companion object {
        fun formatStandardResolutionLabel(width: Int?, height: Int?): String? {
            val w = width?.takeIf { it > 0 }
            val h = height?.takeIf { it > 0 }
            if (w == null && h == null) return null

            val shortSide = if (w != null && h != null) minOf(w, h) else (h ?: w)!!
            val longSide = if (w != null && h != null) maxOf(w, h) else shortSide

            return when {
                shortSide >= 2000 || (longSide >= 3800 && shortSide >= 1600) -> "2160p"
                shortSide >= 1360 || (longSide >= 2500 && shortSide >= 1000) -> "1440p"
                shortSide >= 1000 || (longSide >= 1900 && shortSide >= 760) -> "1080p"
                shortSide >= 680 || (longSide >= 1260 && shortSide >= 500) -> "720p"
                shortSide >= 520 -> "540p"
                shortSide >= 440 -> "480p"
                shortSide >= 330 -> "360p"
                shortSide >= 210 -> "240p"
                shortSide >= 120 -> "144p"
                else -> "${shortSide}p"
            }
        }

        fun buildLabel(
            resolution: String?,
            height: Int?,
            bandwidth: Long,
            averageBandwidth: Long? = null
        ): String {
            val qualityPart = when {
                height != null && height > 0 -> formatStandardResolutionLabel(null, height) ?: "${height}p"
                !resolution.isNullOrBlank() -> resolution
                else -> null
            }
            val displayBitrate = averageBandwidth?.takeIf { it > 0L } ?: bandwidth
            val bitratePart = formatBitrate(displayBitrate)
            return when {
                qualityPart != null && bitratePart != null -> "$qualityPart • $bitratePart"
                qualityPart != null -> qualityPart
                bitratePart != null -> bitratePart
                else -> ""
            }
        }

        fun formatBitrate(bandwidthBps: Long): String? {
            if (bandwidthBps <= 0L) return null
            return if (bandwidthBps >= 1_000_000L) {
                String.format(Locale.US, "%.1f Mbps", bandwidthBps / 1_000_000.0)
            } else {
                String.format(Locale.US, "%d Kbps", (bandwidthBps / 1_000L).coerceAtLeast(1L))
            }
        }
    }
}

data class HlsSegmentInfo(
    val index: Int,
    val mediaSequence: Long,
    val url: String,
    val durationSeconds: Double,
    val keyUri: String? = null,
    val ivHex: String? = null,
    val initSegmentUrl: String? = null,
    val initSegmentByteRangeOffset: Long? = null,
    val initSegmentByteRangeLength: Long? = null,
    val byteRangeLength: Long? = null,
    val byteRangeOffset: Long? = null,
    val encryptionMethod: HlsEncryptionMethod = HlsEncryptionMethod.NONE,
)

data class HlsResolvedPlaylists(
    val videoPlaylist: HlsInspectionResult.MediaPlaylist,
    val audioPlaylist: HlsInspectionResult.MediaPlaylist? = null,
    val audioPlaylistUrl: String? = null,
)

sealed class HlsInspectionResult {
    abstract val playlistUrl: String

    data class MasterPlaylist(
        override val playlistUrl: String,
        val variants: List<HlsVariant>,
        val audioRenditions: List<HlsAudioRendition> = emptyList(),
        val subtitleRenditions: List<HlsSubtitleRendition> = emptyList(),
        val totalDurationSeconds: Double? = null,
        val isLiveStream: Boolean = false,
    ) : HlsInspectionResult()

    data class MediaPlaylist(
        override val playlistUrl: String,
        val mediaSequence: Long,
        val segments: List<HlsSegmentInfo>,
        val totalDurationSeconds: Double,
        val isLiveStream: Boolean,
        val hasInitSegment: Boolean,
        val isEncrypted: Boolean,
        val estimatedSizeBytes: Long? = null,
        val isEstimatedSize: Boolean = true,
        val resolutionHint: String? = null,
    ) : HlsInspectionResult()
}
