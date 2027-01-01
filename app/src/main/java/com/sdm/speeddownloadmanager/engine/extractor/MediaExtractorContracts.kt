package com.sdm.speeddownloadmanager.engine.extractor

import com.sdm.speeddownloadmanager.engine.DownloadScheduleConfig
import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction over [YtDlpInstaller] enabling deterministic unit and Compose UI tests
 * without touching the network or filesystem.
 */
interface MediaExtractorInstaller {
    val state: StateFlow<YtDlpInstallState>

    fun getStatus(): YtDlpInstallState

    fun getInstalledVersion(): String?

    suspend fun installOrUpdate(force: Boolean = false): Result<String>

    suspend fun uninstall()
}

/**
 * Abstraction over [YtDlpExtractor] enabling deterministic unit and Compose UI tests
 * without spawning native Python subprocesses.
 */
interface MediaPageExtractor {
    /**
     * Optional lazy pre-warm hook (e.g., called when the extractor sheet opens) to spin up
     * the persistent worker before the user submits a lookup.
     */
    fun prewarm() {}

    suspend fun extractSingleOrPlaylist(
        url: String,
        playlistStart: Int = 1,
        playlistEnd: Int = 20,
        headers: Map<String, String> = emptyMap()
    ): Result<ExtractedPage>

    suspend fun extractVideoFormats(
        videoUrl: String,
        headers: Map<String, String> = emptyMap()
    ): Result<ExtractedVideo>
}

/**
 * Contract bridging [com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorViewModel]
 * to SDM's download enqueueing pipeline (single-stream, paired-stream, and lazy playlist batch).
 */
interface ExtractorDownloadEnqueuer {
    suspend fun enqueueSingleVideo(
        plan: ResolvedDownloadPlan,
        sourcePageUrl: String,
        startImmediately: Boolean = true
    ): Result<Long>

    suspend fun enqueueSingleVideoScheduled(
        plan: ResolvedDownloadPlan,
        sourcePageUrl: String,
        scheduleConfig: DownloadScheduleConfig
    ): Result<Long> = enqueueSingleVideo(
        plan = plan,
        sourcePageUrl = sourcePageUrl,
        startImmediately = false
    )

    suspend fun enqueuePlaylistItems(
        items: List<ExtractedPlaylistItem>,
        preset: MediaQualityPreset,
        headers: Map<String, String>,
        startImmediately: Boolean = true
    ): Result<Int>

    suspend fun enqueuePlaylistItems(
        items: List<ExtractedPlaylistItem>,
        preset: MediaQualityPreset,
        headers: Map<String, String>,
        startImmediately: Boolean = true,
        playlistTitle: String? = null
    ): Result<Int> = enqueuePlaylistItems(
        items = items,
        preset = preset,
        headers = headers,
        startImmediately = startImmediately
    )

    suspend fun enqueuePlaylistItemsScheduled(
        items: List<ExtractedPlaylistItem>,
        preset: MediaQualityPreset,
        headers: Map<String, String>,
        playlistTitle: String? = null,
        scheduleConfig: DownloadScheduleConfig
    ): Result<Int> = enqueuePlaylistItems(
        items = items,
        preset = preset,
        headers = headers,
        startImmediately = false,
        playlistTitle = playlistTitle
    )

    suspend fun enqueuePhotoGalleryItems(
        gallery: PhotoGalleryResult,
        selectedItems: List<ExtractedPhotoItem>,
        startImmediately: Boolean = true
    ): Result<Int> = Result.success(selectedItems.size)

    suspend fun enqueueGalleryBackgroundAudio(
        gallery: PhotoGalleryResult,
        audio: ExtractedAudioItem,
        startImmediately: Boolean = true
    ): Result<Long> = Result.success(1L)

    suspend fun downloadSubtitleTrack(
        track: ExtractedSubtitleTrack,
        videoNameOrTitle: String,
        headers: Map<String, String>,
        sourcePageUrl: String
    ): Result<ExportedSubtitleResult> =
        Result.failure(UnsupportedOperationException("Subtitle download is not configured"))
}

data class ExportedSubtitleResult(
    val fileName: String,
    val displayPath: String
)
