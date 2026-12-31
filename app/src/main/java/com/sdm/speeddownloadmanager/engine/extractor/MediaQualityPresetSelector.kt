package com.sdm.speeddownloadmanager.engine.extractor

import com.sdm.speeddownloadmanager.engine.muxer.MuxContainer
import com.sdm.speeddownloadmanager.engine.muxer.NativeMp4Muxer
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamRequest
import com.sdm.speeddownloadmanager.engine.muxer.StreamSourceSpec
import java.util.Locale

/**
 * MDM-style user-facing quality presets mapped directly onto SDM's zero-FFmpeg
 * [NativeMp4Muxer]-compatible stream combinations.
 */
enum class MediaQualityPreset(val maxHeight: Int?) {
    BEST_QUALITY(null),
    MOST_COMPATIBLE(null),
    UP_TO_2160P(2160),
    UP_TO_1440P(1440),
    UP_TO_1080P(1080),
    UP_TO_720P(720),
    UP_TO_480P(480),
    UP_TO_360P(360),
    AUDIO_ONLY(null)
}

/**
 * Resolved download plan ready to hand off either to SDM's single-stream download engine /
 * [NativeMp4Muxer.remuxSingleTrack] or directly to Phase 1's
 * [com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator].
 */
sealed interface ResolvedDownloadPlan {
    val filename: String
    val headers: Map<String, String>
    val estimatedBytes: Long?

    data class SingleStream(
        val url: String,
        override val filename: String,
        override val headers: Map<String, String>,
        val ext: String,
        val mimeType: String? = null,
        val needsSingleTrackRemux: Boolean = false,
        val format: ExtractedFormat,
        override val estimatedBytes: Long? = format.filesizeBytes
    ) : ResolvedDownloadPlan

    data class PairedStreams(
        val videoUrl: String,
        val audioUrl: String,
        val targetContainer: MuxContainer,
        override val filename: String,
        override val headers: Map<String, String>,
        val videoMimeType: String,
        val audioMimeType: String,
        val videoFormat: ExtractedFormat,
        val audioFormat: ExtractedFormat,
        override val estimatedBytes: Long? = combineSizes(videoFormat.filesizeBytes, audioFormat.filesizeBytes)
    ) : ResolvedDownloadPlan {

        /**
         * Builds a [PairedStreamRequest] ready for [com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator].
         */
        fun toPairedStreamRequest(
            targetSubdir: String? = null,
            threadCount: Int = 4
        ): PairedStreamRequest {
            val videoHeaders = YtDlpJsonParser.mergeHttpHeaders(headers, videoFormat.httpHeaders)
            val audioHeaders = YtDlpJsonParser.mergeHttpHeaders(headers, audioFormat.httpHeaders)
            return PairedStreamRequest(
                videoSpec = buildStreamSpec(
                    url = videoUrl,
                    mimeType = videoMimeType,
                    expectedBytes = videoFormat.filesizeBytes ?: -1L,
                    headers = videoHeaders
                ),
                audioSpec = buildStreamSpec(
                    url = audioUrl,
                    mimeType = audioMimeType,
                    expectedBytes = audioFormat.filesizeBytes ?: -1L,
                    headers = audioHeaders
                ),
                outputBaseFileName = filename.substringBeforeLast('.'),
                targetSubdir = targetSubdir,
                threadCount = threadCount
            )
        }
    }

    companion object {
        internal fun combineSizes(a: Long?, b: Long?): Long? = when {
            a != null && b != null -> a + b
            a != null -> a
            b != null -> b
            else -> null
        }

        private fun buildStreamSpec(
            url: String,
            mimeType: String?,
            expectedBytes: Long,
            headers: Map<String, String>
        ): StreamSourceSpec {
            var cookie: String? = null
            var referer: String? = null
            var userAgent: String? = null
            val custom = LinkedHashMap<String, String>()
            for ((k, v) in headers) {
                when (k.trim().lowercase(Locale.ROOT)) {
                    "cookie" -> cookie = v
                    "referer" -> referer = v
                    "user-agent" -> userAgent = v
                    else -> custom[k] = v
                }
            }
            return StreamSourceSpec(
                url = url,
                mimeType = mimeType,
                expectedBytes = expectedBytes,
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeaders = custom
            )
        }
    }
}

/**
 * Selects the optimal [ResolvedDownloadPlan] for a given [MediaQualityPreset] while
 * strictly enforcing compatibility with Android's native zero-FFmpeg [NativeMp4Muxer].
 */
object MediaQualityPresetSelector {

    private const val DEFAULT_MIN_SUPPORTED_API = 29

    /**
     * Resolves [preset] against [video]'s extracted formats for [apiLevel].
     * Returns `null` if no usable stream exists.
     */
    fun select(
        video: ExtractedVideo,
        preset: MediaQualityPreset,
        apiLevel: Int = DEFAULT_MIN_SUPPORTED_API
    ): ResolvedDownloadPlan? {
        if (video.formats.isEmpty()) return null

        val directFormats = video.formats.filter { it.isDirectHttpProtocol }
        val pool = if (directFormats.isNotEmpty()) directFormats else video.formats

        return when (preset) {
            MediaQualityPreset.AUDIO_ONLY -> selectAudioOnly(video, pool, apiLevel)
            MediaQualityPreset.MOST_COMPATIBLE -> selectMostCompatible(video, pool, apiLevel)
            MediaQualityPreset.BEST_QUALITY -> selectVideoForCap(
                video = video,
                pool = pool,
                maxHeight = null,
                apiLevel = apiLevel
            )

            MediaQualityPreset.UP_TO_2160P,
            MediaQualityPreset.UP_TO_1440P,
            MediaQualityPreset.UP_TO_1080P,
            MediaQualityPreset.UP_TO_720P,
            MediaQualityPreset.UP_TO_480P,
            MediaQualityPreset.UP_TO_360P -> selectVideoForCap(
                video = video,
                pool = pool,
                maxHeight = preset.maxHeight,
                apiLevel = apiLevel
            )
        }
    }

    /**
     * Returns the ordered list of presets that resolve cleanly for [video].
     */
    fun availablePresets(
        video: ExtractedVideo,
        apiLevel: Int = DEFAULT_MIN_SUPPORTED_API
    ): List<MediaQualityPreset> {
        val maxVideoHeight = video.formats
            .filter { it.hasVideo && it.isDirectHttpProtocol }
            .mapNotNull { it.height }
            .maxOrNull()
            ?: video.formats.filter { it.hasVideo }.mapNotNull { it.height }.maxOrNull()
            ?: 0

        val result = mutableListOf<MediaQualityPreset>()
        for (preset in MediaQualityPreset.entries) {
            val cap = preset.maxHeight
            if (cap != null && maxVideoHeight > 0 && cap > maxVideoHeight) {
                continue
            }
            if (select(video, preset, apiLevel) != null) {
                result.add(preset)
            }
        }
        return result
    }

    /**
     * Returns `true` when [video] exposes at least one dedicated native audio-only stream
     * (e.g. M4A/AAC, Opus/WebM, MP3) that can be downloaded directly without FFmpeg.
     */
    fun hasNativeAudioOnlyStream(video: ExtractedVideo): Boolean =
        video.formats.any { it.isAudioOnly }

    private fun selectAudioOnly(
        video: ExtractedVideo,
        pool: List<ExtractedFormat>,
        apiLevel: Int
    ): ResolvedDownloadPlan? {
        val audioCandidates = pool.filter { it.isAudioOnly }
        val chosen = audioCandidates
            .sortedWith(
                compareByDescending<ExtractedFormat> { audioOnlyPreferenceScore(it, apiLevel) }
                    .thenByDescending { it.tbrKbps ?: 0.0 }
                    .thenByDescending { it.filesizeBytes ?: 0L }
            )
            .firstOrNull()
            ?: pool.filter { it.isProgressive }
                .maxByOrNull { it.tbrKbps ?: 0.0 }
            ?: return null

        val mime = mapAudioCodecToMime(chosen.acodec, chosen.ext)
        val outputExt = resolveAudioExtension(chosen, mime)
        val singleTrackContainer = mime?.let {
            NativeMp4Muxer.selectSingleTrackContainerFormat(
                trackMime = it,
                apiLevel = apiLevel,
                preferWebm = outputExt == "webm"
            )
        }
        val needsRemux = chosen.isAudioOnly && singleTrackContainer != null && (outputExt == "m4a" || outputExt == "webm")

        return ResolvedDownloadPlan.SingleStream(
            url = chosen.url,
            filename = buildSafeFilename(video.title, outputExt),
            headers = YtDlpJsonParser.mergeHttpHeaders(video.httpHeaders, chosen.httpHeaders),
            ext = outputExt,
            mimeType = mime,
            needsSingleTrackRemux = needsRemux,
            format = chosen
        )
    }

    private fun selectMostCompatible(
        video: ExtractedVideo,
        pool: List<ExtractedFormat>,
        apiLevel: Int
    ): ResolvedDownloadPlan? {
        val progressiveH264 = pool.filter { fmt ->
            fmt.isProgressive &&
                mapVideoCodecToMime(fmt.vcodec, fmt.ext) == MIME_AVC &&
                mapAudioCodecToMime(fmt.acodec, fmt.ext) == MIME_AAC
        }

        val videoOnlyH264 = pool.filter { fmt ->
            fmt.isVideoOnly &&
                fmt.isDirectHttpProtocol &&
                mapVideoCodecToMime(fmt.vcodec, fmt.ext) == MIME_AVC
        }
        val audioOnlyAac = pool.filter { fmt ->
            fmt.isAudioOnly &&
                fmt.isDirectHttpProtocol &&
                mapAudioCodecToMime(fmt.acodec, fmt.ext) == MIME_AAC
        }

        val bestProgressive = progressiveH264
            .sortedWith(
                compareByDescending<ExtractedFormat> { it.height ?: 0 }
                    .thenByDescending { it.fps ?: 0.0 }
                    .thenByDescending { it.tbrKbps ?: 0.0 }
            )
            .firstOrNull()

        val bestPaired = if (videoOnlyH264.isNotEmpty() && audioOnlyAac.isNotEmpty()) {
            val bestVideo = videoOnlyH264.sortedWith(
                compareByDescending<ExtractedFormat> { it.height ?: 0 }
                    .thenByDescending { it.fps ?: 0.0 }
                    .thenByDescending { it.tbrKbps ?: 0.0 }
            ).first()
            val bestAudio = audioOnlyAac.sortedWith(
                compareByDescending<ExtractedFormat> { it.tbrKbps ?: 0.0 }
                    .thenByDescending { it.filesizeBytes ?: 0L }
            ).first()
            val container = NativeMp4Muxer.selectContainerFormat(MIME_AVC, MIME_AAC, apiLevel)
            if (container == MuxContainer.MP4) {
                Pair(bestVideo, bestAudio)
            } else {
                null
            }
        } else {
            null
        }

        val progHeight = bestProgressive?.height ?: -1
        val pairedHeight = bestPaired?.first?.height ?: -1
        val isTikTok = isTikTokVideo(video, pool)

        // TikTok serves combined/muxed MP4 files alongside a standalone background music track.
        // Never misroute a TikTok video into PairedStreams when a combined progressive MP4 exists.
        if (isTikTok && bestProgressive != null) {
            return buildSingleVideoPlan(video, bestProgressive)
        }
        if (bestPaired != null && pairedHeight > progHeight) {
            return buildPairedPlan(
                video = video,
                videoFmt = bestPaired.first,
                audioFmt = bestPaired.second,
                videoMime = MIME_AVC,
                audioMime = MIME_AAC,
                container = MuxContainer.MP4
            )
        }
        if (bestProgressive != null) {
            return buildSingleVideoPlan(video, bestProgressive)
        }
        if (bestPaired != null) {
            return buildPairedPlan(
                video = video,
                videoFmt = bestPaired.first,
                audioFmt = bestPaired.second,
                videoMime = MIME_AVC,
                audioMime = MIME_AAC,
                container = MuxContainer.MP4
            )
        }

        // Fallback if the source has no H.264 + AAC streams at all
        return selectVideoForCap(video, pool, maxHeight = null, apiLevel = apiLevel)
    }

    private fun selectVideoForCap(
        video: ExtractedVideo,
        pool: List<ExtractedFormat>,
        maxHeight: Int?,
        apiLevel: Int
    ): ResolvedDownloadPlan? {
        val candidates = buildVideoCandidates(video, pool, apiLevel)
        if (candidates.isEmpty()) {
            // Last resort: audio-only if video has no video tracks
            return selectAudioOnly(video, pool, apiLevel)
        }

        val filtered = if (maxHeight != null) {
            val withinCap = candidates.filter { it.height in 1..maxHeight }
            when {
                withinCap.isNotEmpty() -> withinCap
                else -> {
                    // All streams exceed the cap (or lack height metadata) — pick the smallest available
                    val minAvailableHeight = candidates.mapNotNull { it.height.takeIf { h -> h > 0 } }.minOrNull()
                    if (minAvailableHeight != null) {
                        candidates.filter { it.height == minAvailableHeight }
                    } else {
                        candidates
                    }
                }
            }
        } else {
            candidates
        }

        val best = filtered.sortedWith(
            compareByDescending<VideoCandidate> { it.height }
                .thenByDescending { if (it.container == MuxContainer.MP4) 1 else 0 }
                .thenByDescending { it.isProgressiveTieBreak }
                .thenByDescending { it.audioCompatRank }
                .thenByDescending { it.videoCodecRank }
                .thenByDescending { it.fps }
                .thenByDescending { it.totalBitrateKbps }
        ).first()

        return best.plan
    }

    private data class VideoCandidate(
        val plan: ResolvedDownloadPlan,
        val height: Int,
        val container: MuxContainer,
        val audioCompatRank: Int,
        val videoCodecRank: Int,
        val fps: Double,
        val isProgressiveTieBreak: Int,
        val totalBitrateKbps: Double
    )

    internal fun isTikTokVideo(
        video: ExtractedVideo,
        pool: List<ExtractedFormat> = video.formats
    ): Boolean {
        if (YtDlpExtractor.isTikTokHost(video.webpageUrl)) return true
        return pool.any { TikTokMediaCandidate.isTikTokHost(it.url) }
    }

    private fun buildVideoCandidates(
        video: ExtractedVideo,
        pool: List<ExtractedFormat>,
        apiLevel: Int
    ): List<VideoCandidate> {
        val results = mutableListOf<VideoCandidate>()

        // 1. Progressive streams (video + audio already combined)
        for (fmt in pool) {
            if (!fmt.isProgressive) continue
            val vMime = mapVideoCodecToMime(fmt.vcodec, fmt.ext)
            val aMime = mapAudioCodecToMime(fmt.acodec, fmt.ext)
            val container = when {
                vMime != null && aMime != null -> NativeMp4Muxer.selectContainerFormat(vMime, aMime, apiLevel)
                fmt.ext == "webm" -> MuxContainer.WEBM
                else -> MuxContainer.MP4
            } ?: if (fmt.ext == "webm") MuxContainer.WEBM else MuxContainer.MP4

            results.add(
                VideoCandidate(
                    plan = buildSingleVideoPlan(video, fmt),
                    height = fmt.height ?: 0,
                    container = container,
                    audioCompatRank = audioRankForContainer(aMime, container),
                    videoCodecRank = videoCodecRank(vMime),
                    fps = fmt.fps ?: 0.0,
                    isProgressiveTieBreak = 1,
                    totalBitrateKbps = fmt.tbrKbps ?: 0.0
                )
            )
        }

        // For TikTok, if yt-dlp returned any combined/progressive MP4 format, do NOT synthesize
        // a paired video+audio plan by combining a video-only variant with TikTok's standalone
        // music MP3 track (which misroutes the task into PairedStreamTaskEngine).
        if (results.isNotEmpty() && isTikTokVideo(video, pool)) {
            return results
        }

        // 2. Adaptive paired streams (video-only + audio-only, strictly NativeMp4Muxer-compatible)
        val videoOnlyList = pool.filter { it.isVideoOnly && it.isDirectHttpProtocol }
        val audioOnlyList = pool.filter { it.isAudioOnly && it.isDirectHttpProtocol }

        if (videoOnlyList.isNotEmpty() && audioOnlyList.isNotEmpty()) {
            // Group audio streams by MIME and keep the highest bitrate per MIME
            val bestAudioByMime = LinkedHashMap<String, ExtractedFormat>()
            for (audio in audioOnlyList) {
                val aMime = mapAudioCodecToMime(audio.acodec, audio.ext) ?: continue
                val existing = bestAudioByMime[aMime]
                if (existing == null || (audio.tbrKbps ?: 0.0) > (existing.tbrKbps ?: 0.0)) {
                    bestAudioByMime[aMime] = audio
                }
            }

            for (vFmt in videoOnlyList) {
                val vMime = mapVideoCodecToMime(vFmt.vcodec, vFmt.ext) ?: continue
                for ((aMime, aFmt) in bestAudioByMime) {
                    val container = NativeMp4Muxer.selectContainerFormat(vMime, aMime, apiLevel) ?: continue
                    val plan = buildPairedPlan(
                        video = video,
                        videoFmt = vFmt,
                        audioFmt = aFmt,
                        videoMime = vMime,
                        audioMime = aMime,
                        container = container
                    )
                    results.add(
                        VideoCandidate(
                            plan = plan,
                            height = vFmt.height ?: 0,
                            container = container,
                            audioCompatRank = audioRankForContainer(aMime, container),
                            videoCodecRank = videoCodecRank(vMime),
                            fps = vFmt.fps ?: 0.0,
                            isProgressiveTieBreak = 0,
                            totalBitrateKbps = (vFmt.tbrKbps ?: 0.0) + (aFmt.tbrKbps ?: 0.0)
                        )
                    )
                }
            }
        }

        return results
    }

    private fun buildSingleVideoPlan(
        video: ExtractedVideo,
        fmt: ExtractedFormat
    ): ResolvedDownloadPlan.SingleStream {
        val ext = fmt.ext.ifBlank { "mp4" }
        val mime = mapVideoCodecToMime(fmt.vcodec, ext)
        return ResolvedDownloadPlan.SingleStream(
            url = fmt.url,
            filename = buildSafeFilename(video.title, ext),
            headers = YtDlpJsonParser.mergeHttpHeaders(video.httpHeaders, fmt.httpHeaders),
            ext = ext,
            mimeType = mime,
            needsSingleTrackRemux = false,
            format = fmt
        )
    }

    private fun buildPairedPlan(
        video: ExtractedVideo,
        videoFmt: ExtractedFormat,
        audioFmt: ExtractedFormat,
        videoMime: String,
        audioMime: String,
        container: MuxContainer
    ): ResolvedDownloadPlan.PairedStreams {
        val mergedHeaders = YtDlpJsonParser.mergeHttpHeaders(
            YtDlpJsonParser.mergeHttpHeaders(video.httpHeaders, audioFmt.httpHeaders),
            videoFmt.httpHeaders
        )
        return ResolvedDownloadPlan.PairedStreams(
            videoUrl = videoFmt.url,
            audioUrl = audioFmt.url,
            targetContainer = container,
            filename = buildSafeFilename(video.title, container.fileExtension),
            headers = mergedHeaders,
            videoMimeType = videoMime,
            audioMimeType = audioMime,
            videoFormat = videoFmt,
            audioFormat = audioFmt
        )
    }

    private fun audioOnlyPreferenceScore(fmt: ExtractedFormat, apiLevel: Int): Int {
        val mime = mapAudioCodecToMime(fmt.acodec, fmt.ext) ?: return 0
        val extLower = fmt.ext.trim().lowercase(Locale.ROOT)
        val remuxBonus = if (NativeMp4Muxer.selectSingleTrackContainerFormat(mime, apiLevel) != null) 10 else 0
        return when (mime) {
            // M4A / AAC prioritized for universal Android media player compatibility
            MIME_AAC -> 450 + (if (extLower == "m4a") 20 else 0) + remuxBonus
            // Native Opus / WebM fallback when M4A is unavailable
            MIME_OPUS -> 350 + (if (extLower == "opus") 20 else if (extLower == "webm") 10 else 0) + remuxBonus
            MIME_MP3 -> 250 + remuxBonus
            MIME_VORBIS -> 200 + remuxBonus
            else -> 100 + remuxBonus
        }
    }

    private fun audioRankForContainer(audioMime: String?, container: MuxContainer): Int = when (container) {
        MuxContainer.MP4 -> when (audioMime) {
            MIME_AAC -> 3
            MIME_OPUS -> 2
            MIME_MP3 -> 1
            else -> 0
        }

        MuxContainer.WEBM -> when (audioMime) {
            MIME_OPUS -> 3
            MIME_VORBIS -> 2
            else -> 0
        }
    }

    private fun videoCodecRank(videoMime: String?): Int = when (videoMime) {
        MIME_AVC -> 4
        MIME_HEVC -> 3
        MIME_AV1 -> 2
        MIME_VP9 -> 2
        MIME_VP8 -> 1
        else -> 0
    }

    private fun resolveAudioExtension(fmt: ExtractedFormat, mime: String?): String {
        val extLower = fmt.ext.trim().lowercase(Locale.ROOT)
        return when {
            mime == MIME_AAC -> "m4a"
            mime == MIME_OPUS -> if (extLower == "opus") "opus" else "webm"
            mime == MIME_MP3 -> "mp3"
            mime == MIME_VORBIS -> if (extLower == "ogg") "ogg" else "webm"
            extLower.isNotBlank() -> extLower
            else -> "m4a"
        }
    }

    internal fun mapVideoCodecToMime(vcodec: String, ext: String): String? {
        val c = vcodec.trim().lowercase(Locale.ROOT)
        return when {
            c.isEmpty() || c == "none" -> null
            c.startsWith("avc") || c.contains("h264") || c.contains("x264") -> MIME_AVC
            c.startsWith("hev") || c.startsWith("hvc") || c.contains("hevc") || c.contains("h265") || c.contains("bytevc") -> MIME_HEVC
            c.startsWith("av01") || c == "av1" -> MIME_AV1
            c.startsWith("vp9") || c.startsWith("vp09") -> MIME_VP9
            c.startsWith("vp8") || c.startsWith("vp08") -> MIME_VP8
            c.startsWith("mp4v") -> MIME_MP4V
            c == "unknown" -> when (ext.lowercase(Locale.ROOT)) {
                "mp4", "m4v", "mov" -> MIME_AVC
                "webm" -> MIME_VP9
                else -> null
            }

            else -> null
        }
    }

    internal fun mapAudioCodecToMime(acodec: String, ext: String): String? {
        val c = acodec.trim().lowercase(Locale.ROOT)
        return when {
            c.isEmpty() || c == "none" -> null
            c.startsWith("mp4a") || c.contains("aac") -> MIME_AAC
            c.startsWith("opus") -> MIME_OPUS
            c.startsWith("vorbis") -> MIME_VORBIS
            c.startsWith("mp3") || c.startsWith("mp4a.69") || c.startsWith("mp4a.6b") -> MIME_MP3
            c == "unknown" -> when (ext.lowercase(Locale.ROOT)) {
                "m4a", "mp4", "aac", "mov", "m4v", "3gp" -> MIME_AAC
                "webm", "opus" -> MIME_OPUS
                "mp3" -> MIME_MP3
                else -> null
            }

            else -> null
        }
    }

    internal fun buildSafeFilename(title: String, ext: String): String {
        val sanitized = title
            .trim()
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim('.', ' ')
            .take(MAX_FILENAME_BASE_LENGTH)
            .ifEmpty { "video" }
        val cleanExt = ext.trim().trimStart('.').lowercase(Locale.ROOT).ifEmpty { "mp4" }
        return "$sanitized.$cleanExt"
    }

    private const val MAX_FILENAME_BASE_LENGTH = 120
    private const val MIME_AVC = "video/avc"
    private const val MIME_HEVC = "video/hevc"
    private const val MIME_AV1 = "video/av01"
    private const val MIME_VP9 = "video/x-vnd.on2.vp9"
    private const val MIME_VP8 = "video/x-vnd.on2.vp8"
    private const val MIME_MP4V = "video/mp4v-es"
    private const val MIME_AAC = "audio/mp4a-latm"
    private const val MIME_OPUS = "audio/opus"
    private const val MIME_VORBIS = "audio/vorbis"
    private const val MIME_MP3 = "audio/mpeg"
}
