package com.sdm.speeddownloadmanager.ui.extractor

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sdm.speeddownloadmanager.engine.DownloadScheduleConfig
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPage
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPlaylistItem
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedSubtitleTrack
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedVideo
import com.sdm.speeddownloadmanager.engine.extractor.ExtractorDownloadEnqueuer
import com.sdm.speeddownloadmanager.engine.extractor.MediaExtractorInstaller
import com.sdm.speeddownloadmanager.engine.extractor.MediaPageExtractor
import com.sdm.speeddownloadmanager.engine.extractor.MediaQualityPreset
import com.sdm.speeddownloadmanager.engine.extractor.MediaQualityPresetSelector
import com.sdm.speeddownloadmanager.engine.extractor.PhotoGalleryResult
import com.sdm.speeddownloadmanager.engine.extractor.ResolvedDownloadPlan
import com.sdm.speeddownloadmanager.engine.extractor.SanitizedExtractorErrorKind
import com.sdm.speeddownloadmanager.engine.extractor.UnsupportedDeviceAbiException
import com.sdm.speeddownloadmanager.engine.extractor.YouTubePlaylistUrlHelper
import com.sdm.speeddownloadmanager.engine.extractor.YouTubeUrlKind
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpErrorSanitizer
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstallState
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpJsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URI
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Lightweight URL-based media hint used to tailor [VideoExtractorSheet] header, icon,
 * loading copy, and error copy before extraction completes (or if extraction fails).
 */
enum class ExtractorMediaHint {
    PHOTO,
    VIDEO,
    MEDIA;

    companion object {
        private val VIDEO_ONLY_DOMAINS = setOf(
            "youtube.com",
            "youtu.be",
            "youtube-nocookie.com",
            "vimeo.com",
            "twitch.tv"
        )

        private val TIKTOK_DOMAINS = setOf(
            "tiktok.com",
            "tiktokv.com",
            "tiktok.us"
        )

        private val INSTAGRAM_DOMAINS = setOf(
            "instagram.com",
            "instagr.am"
        )

        private val FACEBOOK_DOMAINS = setOf(
            "facebook.com",
            "fb.com",
            "fb.watch"
        )

        private val X_DOMAINS = setOf(
            "x.com",
            "twitter.com",
            "fxtwitter.com",
            "vxtwitter.com",
            "t.co"
        )

        fun fromUrl(url: String): ExtractorMediaHint {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) return MEDIA

            val parsed = parseHostAndPath(trimmed) ?: return MEDIA
            val host = parsed.first
            val segments = parsed.second
                .split('/')
                .asSequence()
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
                .toList()

            if (hostMatchesAny(host, TIKTOK_DOMAINS)) {
                if (host == "vt.tiktok.com" || host == "vm.tiktok.com") {
                    return MEDIA
                }
                if (segments.any { it == "photo" || it == "slide" || it == "slides" }) {
                    return PHOTO
                }
                if (segments.any { it == "video" }) {
                    return VIDEO
                }
                return MEDIA
            }

            if (hostMatchesAny(host, INSTAGRAM_DOMAINS)) {
                if (segments.any { it == "p" }) {
                    return MEDIA
                }
                if (segments.any { it == "reel" || it == "reels" || it == "tv" }) {
                    return VIDEO
                }
                return MEDIA
            }

            if (com.sdm.speeddownloadmanager.engine.extractor.ExtractorUrlRouter.isPinterestHost(host)) {
                return MEDIA
            }

            if (hostMatchesAny(host, FACEBOOK_DOMAINS)) {
                if (host == "fb.watch" || host.endsWith(".fb.watch")) {
                    return VIDEO
                }
                val first = segments.getOrNull(0)
                val second = segments.getOrNull(1)
                if (first == "share") {
                    return when (second) {
                        "r", "v" -> VIDEO
                        "p" -> MEDIA
                        else -> MEDIA
                    }
                }
                if (segments.any { it == "reel" || it == "reels" || it == "videos" || it == "watch" }) {
                    return VIDEO
                }
                if (segments.any { it == "photo" || it == "photos" || it == "photo.php" }) {
                    return MEDIA
                }
                return MEDIA
            }

            if (hostMatchesAny(host, X_DOMAINS)) {
                return MEDIA
            }

            if (hostMatchesAny(host, VIDEO_ONLY_DOMAINS)) {
                return VIDEO
            }

            return MEDIA
        }

        private fun hostMatchesAny(host: String, domains: Set<String>): Boolean {
            if (host.isEmpty()) return false
            return domains.any { domain -> host == domain || host.endsWith(".$domain") }
        }

        private fun parseHostAndPath(rawUrl: String): Pair<String, String>? {
            val normalized = rawUrl.trim()
            val withScheme = if ("://" in normalized) normalized else "https://$normalized"
            val lower = withScheme.lowercase(Locale.ROOT)
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                return null
            }

            val uri = runCatching { URI(withScheme) }.getOrNull()
            val hostFromUri = uri?.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)
            if (!hostFromUri.isNullOrEmpty()) {
                return hostFromUri to uri.rawPath.orEmpty()
            }

            val withoutScheme = withScheme.substringAfter("://")
            val authorityAndPath = withoutScheme.substringBefore('#').substringBefore('?')
            val authority = authorityAndPath.substringBefore('/').substringAfterLast('@')
            val host = if (authority.startsWith("[")) {
                authority.substringAfter('[').substringBefore(']')
            } else {
                authority.substringBefore(':')
            }.trim().trimEnd('.').lowercase(Locale.ROOT)
            if (host.isEmpty()) return null
            val path = if ('/' in authorityAndPath) {
                "/" + authorityAndPath.substringAfter('/')
            } else {
                ""
            }
            return host to path
        }
    }
}

/**
 * UI descriptor for a resolved quality option inside the MDM-style quality picker.
 */
data class QualityOptionUiModel(
    val preset: MediaQualityPreset,
    val plan: ResolvedDownloadPlan,
    val resolutionTag: String?,
    val containerTag: String,
    val codecSummary: String?,
    val estimatedBytes: Long?,
    val isPairedMux: Boolean,
    val bitrateKbps: Int? = null,
    val isNativeAudioOnly: Boolean = false
) {
    /**
     * Formatted native audio badge such as `Audio · M4A · 128 kbps` or `Audio · Opus · 160 kbps`.
     */
    val audioFormatLabel: String
        get() = buildString {
            append("Audio · ")
            append(containerTag)
            bitrateKbps?.takeIf { it > 0 }?.let { kbps ->
                append(" · ")
                append(kbps)
                append(" kbps")
            }
        }

    /**
     * Concise badge text shown next to presets such as `1080p60 • MP4` or `Audio · M4A · 128 kbps`.
     */
    val summaryBadge: String
        get() = if (preset == MediaQualityPreset.AUDIO_ONLY) {
            audioFormatLabel
        } else {
            buildString {
                if (!resolutionTag.isNullOrBlank()) {
                    append(resolutionTag)
                    append(" • ")
                }
                append(containerTag)
            }
        }
}

sealed interface ExtractorPhase {
    data object Idle : ExtractorPhase

    data object UnsupportedAbi : ExtractorPhase

    data object InstallRequired : ExtractorPhase

    data class PlaylistScopeChoice(
        val originalUrl: String,
        val videoUrl: String,
        val playlistUrl: String,
        val playlistId: String,
        val isAutoMix: Boolean = false
    ) : ExtractorPhase

    data class LookingUp(
        val url: String
    ) : ExtractorPhase

    data class SingleVideoReady(
        val video: ExtractedVideo,
        val availableOptions: List<QualityOptionUiModel>,
        val selectedPreset: MediaQualityPreset,
        val resolvedPlan: ResolvedDownloadPlan,
        val editableFileName: String,
        val isEnqueuing: Boolean = false,
        val enqueueError: String? = null,
        val associatedPlaylistUrl: String? = null,
        val selectedSubtitleLanguageCode: String? = null,
        val isDownloadingSubtitle: Boolean = false,
        val subtitleError: String? = null,
        val savedSubtitleFileName: String? = null
    ) : ExtractorPhase {
        val selectedOption: QualityOptionUiModel?
            get() = availableOptions.firstOrNull { it.preset == selectedPreset }

        val nativeAudioOption: QualityOptionUiModel?
            get() = availableOptions.firstOrNull {
                it.preset == MediaQualityPreset.AUDIO_ONLY && it.isNativeAudioOnly
            }

        val selectedSubtitleTrack: ExtractedSubtitleTrack?
            get() = selectedSubtitleLanguageCode?.let { code ->
                video.subtitles.firstOrNull { it.languageCode == code }
            }
    }

    data class PlaylistReady(
        val playlistId: String?,
        val title: String,
        val uploader: String?,
        val webpageUrl: String?,
        val totalCount: Int?,
        val items: List<ExtractedPlaylistItem>,
        val selectedIds: Set<String>,
        val selectedPreset: MediaQualityPreset,
        val nextStartIndex: Int,
        val hasMore: Boolean,
        val isLoadingMore: Boolean = false,
        val loadMoreError: String? = null,
        val isEnqueuing: Boolean = false,
        val enqueueError: String? = null,
        val reachedItemCap: Boolean = false
    ) : ExtractorPhase {
        val selectedCount: Int
            get() = items.count { it.id in selectedIds }

        val allSelected: Boolean
            get() = items.isNotEmpty() && selectedCount == items.size
    }

    data class PhotoGalleryReady(
        val gallery: PhotoGalleryResult,
        val selectedIds: Set<String>,
        val isEnqueuing: Boolean = false,
        val isEnqueuingAudio: Boolean = false,
        val enqueueError: String? = null
    ) : ExtractorPhase {
        val selectedCount: Int
            get() = gallery.items.count { it.id in selectedIds }

        val allSelected: Boolean
            get() = gallery.items.isNotEmpty() && selectedCount == gallery.items.size

        val includesVideoSlides: Boolean
            get() = gallery.items.any { it.isVideo }
    }

    data class Error(
        val url: String,
        val message: String,
        val canOpenInBrowser: Boolean = true,
        val isTikTokPhotoMode: Boolean = false,
        val errorKind: SanitizedExtractorErrorKind = SanitizedExtractorErrorKind.GENERIC,
        val showRetry: Boolean = true,
        val errorPlatform: String? = null
    ) : ExtractorPhase
}

sealed interface VideoExtractorEvent {
    data class DownloadEnqueued(
        val count: Int,
        val startImmediately: Boolean,
        val firstFileName: String? = null,
        val isPhotoGallery: Boolean = false,
        val includesVideoSlides: Boolean = false,
        val isScheduled: Boolean = false
    ) : VideoExtractorEvent

    data class OpenInBrowserRequested(
        val url: String
    ) : VideoExtractorEvent

    data class SubtitleDownloaded(
        val fileName: String,
        val displayPath: String
    ) : VideoExtractorEvent

    data class SubtitleDownloadFailed(
        val message: String
    ) : VideoExtractorEvent
}

data class VideoExtractorUiState(
    val isVisible: Boolean = false,
    val sourceUrl: String = "",
    val requestHeaders: Map<String, String> = emptyMap(),
    val installState: YtDlpInstallState = YtDlpInstallState.NotInstalled,
    val phase: ExtractorPhase = ExtractorPhase.Idle,
    val pendingEvent: VideoExtractorEvent? = null,
    val mediaHint: ExtractorMediaHint = ExtractorMediaHint.fromUrl(sourceUrl)
)

/**
 * State machine driving SDM's "Download Video from a Page" modal flow:
 * `NotInstalled -> Install yt-dlp -> Downloading -> Verifying -> Auto-Lookup -> SingleVideoReady / PlaylistReady`.
 */
class VideoExtractorViewModel(
    private val installer: MediaExtractorInstaller,
    private val extractor: MediaPageExtractor,
    private val enqueuer: ExtractorDownloadEnqueuer,
    private val isAbiSupportedProvider: () -> Boolean,
    private val apiLevelProvider: () -> Int = { Build.VERSION.SDK_INT }
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        VideoExtractorUiState(installState = installer.getStatus())
    )
    val uiState: StateFlow<VideoExtractorUiState> = _uiState.asStateFlow()

    private var installJob: Job? = null
    private var lookupJob: Job? = null
    private var loadMoreJob: Job? = null
    private var enqueueJob: Job? = null
    private var subtitleDownloadJob: Job? = null
    private var pendingAssociatedPlaylistUrl: String? = null

    init {
        viewModelScope.launch {
            installer.state.collect { installState ->
                val shouldAutoProceed = _uiState.value.let { current ->
                    current.isVisible &&
                        current.phase is ExtractorPhase.InstallRequired &&
                        installState is YtDlpInstallState.Ready
                }
                _uiState.update { it.copy(installState = installState) }
                if (shouldAutoProceed) {
                    proceedAfterInstallReady()
                }
            }
        }
    }

    /**
     * Lazily pre-warms the persistent Python worker when `VideoExtractorSheet` opens and `yt-dlp`
     * is already installed. Never invoked during app startup and never spawns Python when `yt-dlp`
     * is not installed or the device ABI is unsupported.
     */
    fun prewarmWorker() {
        if (!isAbiSupportedProvider()) return
        if (installer.getStatus() is YtDlpInstallState.Ready) {
            extractor.prewarm()
        }
    }

    /**
     * Opens the extractor modal for [url] and immediately determines whether to prompt
     * for `yt-dlp` installation, show unsupported ABI notice, ask single-video vs full-playlist
     * scope for YouTube `&list=` links, or start page lookup.
     */
    fun openForUrl(
        url: String,
        headers: Map<String, String> = emptyMap()
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return

        cancelActiveWork()
        pendingAssociatedPlaylistUrl = null
        val mediaHint = ExtractorMediaHint.fromUrl(cleanUrl)

        if (!isAbiSupportedProvider()) {
            _uiState.update {
                it.copy(
                    isVisible = true,
                    sourceUrl = cleanUrl,
                    requestHeaders = headers,
                    installState = installer.getStatus(),
                    phase = ExtractorPhase.UnsupportedAbi,
                    mediaHint = mediaHint
                )
            }
            return
        }

        val currentInstall = installer.getStatus()
        when (currentInstall) {
            is YtDlpInstallState.Ready -> {
                _uiState.update {
                    it.copy(
                        isVisible = true,
                        sourceUrl = cleanUrl,
                        requestHeaders = headers,
                        installState = currentInstall,
                        phase = ExtractorPhase.LookingUp(cleanUrl),
                        mediaHint = mediaHint
                    )
                }
                proceedAfterInstallReady()
            }

            is YtDlpInstallState.NotInstalled,
            is YtDlpInstallState.Checking,
            is YtDlpInstallState.Downloading,
            is YtDlpInstallState.Verifying,
            is YtDlpInstallState.Error -> {
                _uiState.update {
                    it.copy(
                        isVisible = true,
                        sourceUrl = cleanUrl,
                        requestHeaders = headers,
                        installState = currentInstall,
                        phase = ExtractorPhase.InstallRequired,
                        mediaHint = mediaHint
                    )
                }
            }
        }
    }

    /**
     * Proceeds after `yt-dlp` is ready: if [VideoExtractorUiState.sourceUrl] is a YouTube
     * single-video link with `&list=...`, presents a quick scope choice (**This video only** vs
     * **Open full playlist**); otherwise starts lookup immediately.
     */
    private fun proceedAfterInstallReady() {
        val cleanUrl = _uiState.value.sourceUrl.trim()
        if (cleanUrl.isEmpty()) return
        val detection = YouTubePlaylistUrlHelper.detect(cleanUrl)
        if (detection.kind == YouTubeUrlKind.VIDEO_IN_PLAYLIST &&
            !detection.canonicalVideoUrl.isNullOrBlank() &&
            !detection.canonicalPlaylistUrl.isNullOrBlank()
        ) {
            _uiState.update {
                it.copy(
                    phase = ExtractorPhase.PlaylistScopeChoice(
                        originalUrl = cleanUrl,
                        videoUrl = detection.canonicalVideoUrl,
                        playlistUrl = detection.canonicalPlaylistUrl,
                        playlistId = detection.playlistId.orEmpty(),
                        isAutoMix = detection.isAutoMix
                    )
                )
            }
            return
        }
        startLookup()
    }

    /**
     * User chose **This video only** from [ExtractorPhase.PlaylistScopeChoice].
     * Extracts the single video while preserving [ExtractorPhase.SingleVideoReady.associatedPlaylistUrl]
     * so they can still open the full playlist later if desired.
     */
    fun chooseSingleVideoFromPlaylistUrl() {
        val choice = _uiState.value.phase as? ExtractorPhase.PlaylistScopeChoice ?: return
        pendingAssociatedPlaylistUrl = choice.playlistUrl
        _uiState.update {
            it.copy(
                sourceUrl = choice.videoUrl,
                phase = ExtractorPhase.LookingUp(choice.videoUrl)
            )
        }
        startLookup()
    }

    /**
     * User chose **Open full playlist** from either [ExtractorPhase.PlaylistScopeChoice]
     * or an active [ExtractorPhase.SingleVideoReady] with an associated playlist URL.
     */
    fun chooseFullPlaylistFromUrl() {
        val playlistUrl = when (val phase = _uiState.value.phase) {
            is ExtractorPhase.PlaylistScopeChoice -> phase.playlistUrl
            is ExtractorPhase.SingleVideoReady -> phase.associatedPlaylistUrl
            else -> null
        }?.takeIf { it.isNotBlank() } ?: return

        pendingAssociatedPlaylistUrl = null
        _uiState.update {
            it.copy(
                sourceUrl = playlistUrl,
                phase = ExtractorPhase.LookingUp(playlistUrl)
            )
        }
        startLookup()
    }

    /**
     * Triggers on-demand `yt-dlp` download and SHA-256 verification.
     * Upon transitioning to [YtDlpInstallState.Ready], automatically proceeds to page lookup.
     */
    fun installYtDlp() {
        if (installJob?.isActive == true) return
        if (!isAbiSupportedProvider()) {
            _uiState.update { it.copy(phase = ExtractorPhase.UnsupportedAbi) }
            return
        }

        installJob = viewModelScope.launch {
            val result = installer.installOrUpdate(force = false)
            if (result.isSuccess) {
                val latestState = installer.getStatus()
                _uiState.update { it.copy(installState = latestState) }
                if (_uiState.value.isVisible && _uiState.value.phase is ExtractorPhase.InstallRequired) {
                    proceedAfterInstallReady()
                }
            } else {
                val error = result.exceptionOrNull()
                val latest = installer.getStatus()
                val errorState = if (latest is YtDlpInstallState.Error) {
                    latest
                } else {
                    YtDlpInstallState.Error(
                        message = error?.message?.takeIf { it.isNotBlank() } ?: "Installation failed",
                        retryable = true
                    )
                }
                _uiState.update { it.copy(installState = errorState) }
            }
        }
    }

    /**
     * Retries page lookup after a lookup error.
     */
    fun retryLookup() {
        val current = _uiState.value
        if (!current.isVisible || current.sourceUrl.isBlank()) return
        if (!isAbiSupportedProvider()) {
            _uiState.update { it.copy(phase = ExtractorPhase.UnsupportedAbi) }
            return
        }
        val install = installer.getStatus()
        if (install !is YtDlpInstallState.Ready) {
            _uiState.update {
                it.copy(
                    installState = install,
                    phase = ExtractorPhase.InstallRequired
                )
            }
            return
        }
        startLookup()
    }

    /**
     * Cancels an in-flight lookup (immediately killing any active Python subprocess via
     * coroutine cancellation) and dismisses the sheet cleanly.
     */
    fun cancelLookup() {
        lookupJob?.cancel()
        lookupJob = null
        loadMoreJob?.cancel()
        loadMoreJob = null
        _uiState.update {
            it.copy(
                isVisible = false,
                phase = ExtractorPhase.Idle
            )
        }
    }

    /**
     * Closes the sheet and cancels all active lookup or pagination jobs.
     */
    fun dismiss() {
        cancelActiveWork()
        _uiState.update {
            it.copy(
                isVisible = false,
                phase = ExtractorPhase.Idle
            )
        }
    }

    /**
     * Updates the editable filename in [ExtractorPhase.SingleVideoReady].
     */
    fun updateFileName(newName: String) {
        _uiState.update { state ->
            val single = state.phase as? ExtractorPhase.SingleVideoReady ?: return@update state
            state.copy(
                phase = single.copy(
                    editableFileName = newName,
                    enqueueError = null
                )
            )
        }
    }

    /**
     * Switches the selected quality preset.
     * In single-video mode, updates both [ExtractorPhase.SingleVideoReady.resolvedPlan]
     * and the extension of [ExtractorPhase.SingleVideoReady.editableFileName] while preserving
     * any custom base name edited by the user.
     */
    fun selectQualityPreset(preset: MediaQualityPreset) {
        _uiState.update { state ->
            when (val phase = state.phase) {
                is ExtractorPhase.SingleVideoReady -> {
                    val option = phase.availableOptions.firstOrNull { it.preset == preset }
                    val newPlan = option?.plan
                        ?: MediaQualityPresetSelector.select(
                            video = phase.video,
                            preset = preset,
                            apiLevel = apiLevelProvider()
                        )
                        ?: return@update state

                    val updatedName = swapFileExtensionPreservingBase(
                        currentFileName = phase.editableFileName,
                        targetPlanFileName = newPlan.filename
                    )
                    state.copy(
                        phase = phase.copy(
                            selectedPreset = preset,
                            resolvedPlan = newPlan,
                            editableFileName = updatedName,
                            enqueueError = null
                        )
                    )
                }

                is ExtractorPhase.PlaylistReady -> {
                    state.copy(
                        phase = phase.copy(
                            selectedPreset = preset,
                            enqueueError = null
                        )
                    )
                }

                else -> state
            }
        }
    }

    fun togglePlaylistItem(itemId: String) {
        _uiState.update { state ->
            val playlist = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
            val nextSelection = if (itemId in playlist.selectedIds) {
                playlist.selectedIds - itemId
            } else {
                playlist.selectedIds + itemId
            }
            state.copy(phase = playlist.copy(selectedIds = nextSelection, enqueueError = null))
        }
    }

    fun selectAllPlaylistItems() {
        _uiState.update { state ->
            val playlist = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
            val allIds = playlist.items.mapTo(LinkedHashSet()) { it.id }
            state.copy(phase = playlist.copy(selectedIds = allIds, enqueueError = null))
        }
    }

    fun deselectAllPlaylistItems() {
        _uiState.update { state ->
            val playlist = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
            state.copy(phase = playlist.copy(selectedIds = emptySet(), enqueueError = null))
        }
    }

    /**
     * Fetches the next paginated playlist slice (`nextStartIndex..nextStartIndex + pageSize - 1`)
     * when `hasMore == true`.
     */
    fun loadMorePlaylistItems() {
        val current = _uiState.value
        val playlist = current.phase as? ExtractorPhase.PlaylistReady ?: return
        if (!playlist.hasMore || playlist.isLoadingMore) return
        if (playlist.items.size >= MAX_PLAYLIST_ITEMS_LOADED) {
            _uiState.update { state ->
                val p = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
                state.copy(phase = p.copy(hasMore = false, reachedItemCap = true))
            }
            return
        }

        loadMoreJob?.cancel()
        _uiState.update { state ->
            val p = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
            state.copy(phase = p.copy(isLoadingMore = true, loadMoreError = null))
        }

        val remainingBudget = (MAX_PLAYLIST_ITEMS_LOADED - playlist.items.size).coerceAtLeast(1)
        val pageSize = PLAYLIST_PAGE_SIZE.coerceAtMost(remainingBudget)
        val start = playlist.nextStartIndex.coerceAtLeast(1)
        val end = start + pageSize - 1
        val targetUrl = playlist.webpageUrl?.takeIf { it.isNotBlank() } ?: current.sourceUrl

        loadMoreJob = viewModelScope.launch {
            try {
                val result = extractor.extractSingleOrPlaylist(
                    url = targetUrl,
                    playlistStart = start,
                    playlistEnd = end,
                    headers = current.requestHeaders
                )
                result.fold(
                    onSuccess = { page ->
                        when (page) {
                            is ExtractedPage.Playlist -> {
                                _uiState.update { state ->
                                    val p = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
                                    val existingIds = p.items.mapTo(HashSet()) { it.id }
                                    val newItems = page.items
                                        .filter { it.id !in existingIds }
                                        .take((MAX_PLAYLIST_ITEMS_LOADED - p.items.size).coerceAtLeast(0))
                                    val mergedItems = p.items + newItems
                                    val nextSelected = if (p.allSelected) {
                                        p.selectedIds + newItems.map { it.id }
                                    } else {
                                        p.selectedIds
                                    }
                                    val resolvedTotal = page.totalCount ?: p.totalCount
                                    val hitCap = mergedItems.size >= MAX_PLAYLIST_ITEMS_LOADED &&
                                        (page.hasMore || (resolvedTotal ?: 0) > MAX_PLAYLIST_ITEMS_LOADED)
                                    state.copy(
                                        phase = p.copy(
                                            totalCount = resolvedTotal,
                                            items = mergedItems,
                                            selectedIds = nextSelected,
                                            nextStartIndex = page.nextStartIndex,
                                            hasMore = !hitCap && page.hasMore && newItems.isNotEmpty(),
                                            isLoadingMore = false,
                                            loadMoreError = null,
                                            reachedItemCap = hitCap
                                        )
                                    )
                                }
                            }

                            is ExtractedPage.Single,
                            is ExtractedPage.PhotoGallery -> {
                                _uiState.update { state ->
                                    val p = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
                                    state.copy(phase = p.copy(hasMore = false, isLoadingMore = false))
                                }
                            }
                        }
                    },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        _uiState.update { state ->
                            val p = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
                            state.copy(
                                phase = p.copy(
                                    isLoadingMore = false,
                                    loadMoreError = formatUserFacingError(error)
                                )
                            )
                        }
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    /**
     * Enqueues the resolved single-video plan into SDM's download engine.
     */
    fun downloadSingleVideo(startImmediately: Boolean = true) {
        val current = _uiState.value
        val single = current.phase as? ExtractorPhase.SingleVideoReady ?: return
        enqueueSinglePlan(
            current = current,
            single = single,
            rawPlan = single.resolvedPlan,
            editableFileName = single.editableFileName,
            preset = single.selectedPreset,
            startImmediately = startImmediately,
            scheduleConfig = null
        )
    }

    fun scheduleSingleVideo(scheduleConfig: DownloadScheduleConfig) {
        val current = _uiState.value
        val single = current.phase as? ExtractorPhase.SingleVideoReady ?: return
        enqueueSinglePlan(
            current = current,
            single = single,
            rawPlan = single.resolvedPlan,
            editableFileName = single.editableFileName,
            preset = single.selectedPreset,
            startImmediately = false,
            scheduleConfig = scheduleConfig
        )
    }

    /**
     * 1-click native **Audio Only** download (M4A/AAC prioritized, Opus/WebM fallback, zero FFmpeg).
     * Preserves any custom base filename edited by the user while enforcing the native audio extension.
     */
    fun downloadAudioOnlyNow(startImmediately: Boolean = true) {
        val current = _uiState.value
        val single = current.phase as? ExtractorPhase.SingleVideoReady ?: return
        val audioOption = single.nativeAudioOption
            ?: single.availableOptions.firstOrNull { it.preset == MediaQualityPreset.AUDIO_ONLY }
            ?: return
        val audioFileName = swapFileExtensionPreservingBase(
            currentFileName = single.editableFileName,
            targetPlanFileName = audioOption.plan.filename
        )
        enqueueSinglePlan(
            current = current,
            single = single,
            rawPlan = audioOption.plan,
            editableFileName = audioFileName,
            preset = MediaQualityPreset.AUDIO_ONLY,
            startImmediately = startImmediately,
            scheduleConfig = null
        )
    }

    /**
     * Toggles or clears the optional subtitle track selected in [ExtractorPhase.SingleVideoReady].
     * Selecting the already-selected language deselects it.
     */
    fun selectSubtitleTrack(languageCode: String?) {
        _uiState.update { state ->
            val single = state.phase as? ExtractorPhase.SingleVideoReady ?: return@update state
            val nextCode = if (languageCode == null || single.selectedSubtitleLanguageCode == languageCode) {
                null
            } else if (single.video.subtitles.any { it.languageCode == languageCode }) {
                languageCode
            } else {
                single.selectedSubtitleLanguageCode
            }
            state.copy(
                phase = single.copy(
                    selectedSubtitleLanguageCode = nextCode,
                    subtitleError = null,
                    savedSubtitleFileName = null
                )
            )
        }
    }

    /**
     * 1-tap standalone download of the selected subtitle track as `.srt`, keeping the sheet open.
     */
    fun downloadSelectedSubtitleOnly() {
        val current = _uiState.value
        val single = current.phase as? ExtractorPhase.SingleVideoReady ?: return
        if (single.isDownloadingSubtitle) return
        val track = single.selectedSubtitleTrack ?: return
        val sourcePage = single.video.webpageUrl.ifBlank { current.sourceUrl }
        val mergedHeaders = YtDlpJsonParser.mergeHttpHeaders(current.requestHeaders, single.video.httpHeaders)
        val videoNameOrTitle = single.editableFileName.ifBlank { single.video.title }

        _uiState.update { state ->
            val p = state.phase as? ExtractorPhase.SingleVideoReady ?: return@update state
            state.copy(
                phase = p.copy(
                    isDownloadingSubtitle = true,
                    subtitleError = null,
                    savedSubtitleFileName = null
                )
            )
        }

        subtitleDownloadJob?.cancel()
        subtitleDownloadJob = viewModelScope.launch {
            val result = enqueuer.downloadSubtitleTrack(
                track = track,
                videoNameOrTitle = videoNameOrTitle,
                headers = mergedHeaders,
                sourcePageUrl = sourcePage
            )
            result.fold(
                onSuccess = { exported ->
                    _uiState.update { state ->
                        val updatedPhase = (state.phase as? ExtractorPhase.SingleVideoReady)?.copy(
                            isDownloadingSubtitle = false,
                            subtitleError = null,
                            savedSubtitleFileName = exported.fileName
                        ) ?: state.phase
                        state.copy(
                            phase = updatedPhase,
                            pendingEvent = VideoExtractorEvent.SubtitleDownloaded(
                                fileName = exported.fileName,
                                displayPath = exported.displayPath
                            )
                        )
                    }
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    val message = error.message?.takeIf { it.isNotBlank() } ?: "Subtitle download failed"
                    _uiState.update { state ->
                        val updatedPhase = (state.phase as? ExtractorPhase.SingleVideoReady)?.copy(
                            isDownloadingSubtitle = false,
                            subtitleError = message,
                            savedSubtitleFileName = null
                        ) ?: state.phase
                        state.copy(
                            phase = updatedPhase,
                            pendingEvent = VideoExtractorEvent.SubtitleDownloadFailed(message)
                        )
                    }
                }
            )
        }
    }

    private fun enqueueSinglePlan(
        current: VideoExtractorUiState,
        single: ExtractorPhase.SingleVideoReady,
        rawPlan: ResolvedDownloadPlan,
        editableFileName: String,
        preset: MediaQualityPreset,
        startImmediately: Boolean,
        scheduleConfig: DownloadScheduleConfig? = null
    ) {
        if (single.isEnqueuing) return

        val finalPlan = applyEditableFileName(rawPlan, editableFileName)
        val sourcePage = when {
            single.video.webpageUrl.isNotBlank() &&
                (!YtDlpExtractor.isTikTokHost(current.sourceUrl) || YtDlpExtractor.isTikTokHost(single.video.webpageUrl)) ->
                single.video.webpageUrl
            current.sourceUrl.isNotBlank() -> current.sourceUrl
            else -> single.video.webpageUrl
        }
        if (YtDlpExtractor.isTikTokHost(sourcePage) || YtDlpExtractor.isTikTokHost(current.sourceUrl)) {
            val planDesc = when (finalPlan) {
                is ResolvedDownloadPlan.SingleStream ->
                    "SingleStream(fmt=${finalPlan.format.formatId}, ext=${finalPlan.ext}, prog=${finalPlan.format.isProgressive}, v=${finalPlan.format.vcodec}, a=${finalPlan.format.acodec})"
                is ResolvedDownloadPlan.PairedStreams ->
                    "PairedStreams(vFmt=${finalPlan.videoFormat.formatId}, aFmt=${finalPlan.audioFormat.formatId}, container=${finalPlan.targetContainer})"
            }
            YtDlpExtractor.logTikTokDebug(
                "ViewModel dispatch: preset=$preset plan=$planDesc " +
                    "sourceHost=${YtDlpExtractor.hostOf(sourcePage)} origHost=${YtDlpExtractor.hostOf(current.sourceUrl)} " +
                    "startImmediately=$startImmediately"
            )
        }

        _uiState.update { state ->
            val p = state.phase as? ExtractorPhase.SingleVideoReady ?: return@update state
            state.copy(phase = p.copy(isEnqueuing = true, enqueueError = null))
        }

        enqueueJob?.cancel()
        enqueueJob = viewModelScope.launch {
            val result = if (scheduleConfig != null) {
                enqueuer.enqueueSingleVideoScheduled(
                    plan = finalPlan,
                    sourcePageUrl = sourcePage,
                    scheduleConfig = scheduleConfig
                )
            } else {
                enqueuer.enqueueSingleVideo(
                    plan = finalPlan,
                    sourcePageUrl = sourcePage,
                    startImmediately = startImmediately
                )
            }
            result.fold(
                onSuccess = {
                    val selectedSubtitle = if (startImmediately && scheduleConfig == null) {
                        single.selectedSubtitleTrack
                    } else {
                        null
                    }
                    val subtitleHeaders = if (selectedSubtitle != null) {
                        YtDlpJsonParser.mergeHttpHeaders(current.requestHeaders, single.video.httpHeaders)
                    } else {
                        emptyMap()
                    }
                    _uiState.update {
                        it.copy(
                            isVisible = false,
                            phase = ExtractorPhase.Idle,
                            pendingEvent = VideoExtractorEvent.DownloadEnqueued(
                                count = 1,
                                startImmediately = startImmediately && scheduleConfig == null,
                                firstFileName = finalPlan.filename,
                                isScheduled = scheduleConfig != null
                            )
                        )
                    }
                    if (selectedSubtitle != null) {
                        viewModelScope.launch {
                            val subResult = enqueuer.downloadSubtitleTrack(
                                track = selectedSubtitle,
                                videoNameOrTitle = finalPlan.filename,
                                headers = subtitleHeaders,
                                sourcePageUrl = sourcePage
                            )
                            subResult.fold(
                                onSuccess = { exported ->
                                    _uiState.update { state ->
                                        state.copy(
                                            pendingEvent = VideoExtractorEvent.SubtitleDownloaded(
                                                fileName = exported.fileName,
                                                displayPath = exported.displayPath
                                            )
                                        )
                                    }
                                },
                                onFailure = { error ->
                                    if (error is CancellationException) throw error
                                    val msg = error.message?.takeIf { it.isNotBlank() }
                                        ?: "Subtitle download failed"
                                    _uiState.update { state ->
                                        state.copy(
                                            pendingEvent = VideoExtractorEvent.SubtitleDownloadFailed(msg)
                                        )
                                    }
                                }
                            )
                        }
                    }
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    _uiState.update { state ->
                        val p = state.phase as? ExtractorPhase.SingleVideoReady ?: return@update state
                        state.copy(
                            phase = p.copy(
                                isEnqueuing = false,
                                enqueueError = formatUserFacingError(error)
                            )
                        )
                    }
                }
            )
        }
    }

    /**
     * Enqueues the user-selected playlist items for lazy resolution + download inside
     * 1 Collapsible Group Card (when 2+ items are selected).
     */
    fun downloadSelectedPlaylistItems(startImmediately: Boolean = true) {
        enqueueSelectedPlaylistItemsInternal(
            startImmediately = startImmediately,
            scheduleConfig = null
        )
    }

    fun scheduleSelectedPlaylistItems(scheduleConfig: DownloadScheduleConfig) {
        enqueueSelectedPlaylistItemsInternal(
            startImmediately = false,
            scheduleConfig = scheduleConfig
        )
    }

    private fun enqueueSelectedPlaylistItemsInternal(
        startImmediately: Boolean,
        scheduleConfig: DownloadScheduleConfig?
    ) {
        val current = _uiState.value
        val playlist = current.phase as? ExtractorPhase.PlaylistReady ?: return
        if (playlist.isEnqueuing) return

        val selectedItems = playlist.items.filter { it.id in playlist.selectedIds }
        if (selectedItems.isEmpty()) return

        _uiState.update { state ->
            val p = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
            state.copy(phase = p.copy(isEnqueuing = true, enqueueError = null))
        }

        enqueueJob?.cancel()
        enqueueJob = viewModelScope.launch {
            val result = if (scheduleConfig != null) {
                enqueuer.enqueuePlaylistItemsScheduled(
                    items = selectedItems,
                    preset = playlist.selectedPreset,
                    headers = current.requestHeaders,
                    playlistTitle = playlist.title,
                    scheduleConfig = scheduleConfig
                )
            } else {
                enqueuer.enqueuePlaylistItems(
                    items = selectedItems,
                    preset = playlist.selectedPreset,
                    headers = current.requestHeaders,
                    startImmediately = startImmediately,
                    playlistTitle = playlist.title
                )
            }
            result.fold(
                onSuccess = { count ->
                    _uiState.update {
                        it.copy(
                            isVisible = false,
                            phase = ExtractorPhase.Idle,
                            pendingEvent = VideoExtractorEvent.DownloadEnqueued(
                                count = count,
                                startImmediately = startImmediately && scheduleConfig == null,
                                firstFileName = selectedItems.firstOrNull()?.title,
                                isScheduled = scheduleConfig != null
                            )
                        )
                    }
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    _uiState.update { state ->
                        val p = state.phase as? ExtractorPhase.PlaylistReady ?: return@update state
                        state.copy(
                            phase = p.copy(
                                isEnqueuing = false,
                                enqueueError = formatUserFacingError(error)
                            )
                        )
                    }
                }
            )
        }
    }

    fun togglePhotoItem(itemId: String) {
        _uiState.update { state ->
            val galleryPhase = state.phase as? ExtractorPhase.PhotoGalleryReady ?: return@update state
            val nextSelection = if (itemId in galleryPhase.selectedIds) {
                galleryPhase.selectedIds - itemId
            } else {
                galleryPhase.selectedIds + itemId
            }
            state.copy(phase = galleryPhase.copy(selectedIds = nextSelection, enqueueError = null))
        }
    }

    fun selectAllPhotoItems() {
        _uiState.update { state ->
            val galleryPhase = state.phase as? ExtractorPhase.PhotoGalleryReady ?: return@update state
            val allIds = galleryPhase.gallery.items.mapTo(LinkedHashSet()) { it.id }
            state.copy(phase = galleryPhase.copy(selectedIds = allIds, enqueueError = null))
        }
    }

    fun clearPhotoSelection() {
        _uiState.update { state ->
            val galleryPhase = state.phase as? ExtractorPhase.PhotoGalleryReady ?: return@update state
            state.copy(phase = galleryPhase.copy(selectedIds = emptySet(), enqueueError = null))
        }
    }

    fun downloadSelectedPhotos(startImmediately: Boolean = true) {
        val current = _uiState.value
        val galleryPhase = current.phase as? ExtractorPhase.PhotoGalleryReady ?: return
        if (galleryPhase.isEnqueuing) return

        val selectedItems = galleryPhase.gallery.items.filter { it.id in galleryPhase.selectedIds }
        if (selectedItems.isEmpty()) return

        _uiState.update { state ->
            val p = state.phase as? ExtractorPhase.PhotoGalleryReady ?: return@update state
            state.copy(phase = p.copy(isEnqueuing = true, enqueueError = null))
        }

        enqueueJob?.cancel()
        enqueueJob = viewModelScope.launch {
            val result = enqueuer.enqueuePhotoGalleryItems(
                gallery = galleryPhase.gallery,
                selectedItems = selectedItems,
                startImmediately = startImmediately
            )
            result.fold(
                onSuccess = { count ->
                    _uiState.update {
                        it.copy(
                            isVisible = false,
                            phase = ExtractorPhase.Idle,
                            pendingEvent = VideoExtractorEvent.DownloadEnqueued(
                                count = count,
                                startImmediately = startImmediately,
                                firstFileName = galleryPhase.gallery.title,
                                isPhotoGallery = true,
                                includesVideoSlides = selectedItems.any { item -> item.isVideo }
                            )
                        )
                    }
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    _uiState.update { state ->
                        val p = state.phase as? ExtractorPhase.PhotoGalleryReady ?: return@update state
                        state.copy(
                            phase = p.copy(
                                isEnqueuing = false,
                                enqueueError = formatUserFacingError(error)
                            )
                        )
                    }
                }
            )
        }
    }

    fun downloadGalleryBackgroundAudio(startImmediately: Boolean = true) {
        val current = _uiState.value
        val galleryPhase = current.phase as? ExtractorPhase.PhotoGalleryReady ?: return
        val audio = galleryPhase.gallery.backgroundAudio ?: return
        if (galleryPhase.isEnqueuingAudio) return

        _uiState.update { state ->
            val p = state.phase as? ExtractorPhase.PhotoGalleryReady ?: return@update state
            state.copy(phase = p.copy(isEnqueuingAudio = true, enqueueError = null))
        }

        enqueueJob?.cancel()
        enqueueJob = viewModelScope.launch {
            val result = enqueuer.enqueueGalleryBackgroundAudio(
                gallery = galleryPhase.gallery,
                audio = audio,
                startImmediately = startImmediately
            )
            result.fold(
                onSuccess = {
                    val audioFileName = com.sdm.speeddownloadmanager.engine.extractor.PhotoGalleryHtmlParser
                        .buildGalleryAudioFileName(galleryPhase.gallery, audio)
                    _uiState.update { state ->
                        val p = state.phase as? ExtractorPhase.PhotoGalleryReady
                        state.copy(
                            phase = p?.copy(isEnqueuingAudio = false) ?: state.phase,
                            pendingEvent = VideoExtractorEvent.DownloadEnqueued(
                                count = 1,
                                startImmediately = startImmediately,
                                firstFileName = audioFileName,
                                isPhotoGallery = false
                            )
                        )
                    }
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    _uiState.update { state ->
                        val p = state.phase as? ExtractorPhase.PhotoGalleryReady ?: return@update state
                        state.copy(
                            phase = p.copy(
                                isEnqueuingAudio = false,
                                enqueueError = formatUserFacingError(error)
                            )
                        )
                    }
                }
            )
        }
    }

    /**
     * Fallback action from the Error screen to switch directly to Speed Browser
     * so SDM's Media Grabber can capture iframe/streaming video links.
     */
    fun requestOpenInSpeedBrowser() {
        val targetUrl = _uiState.value.sourceUrl.trim()
        cancelActiveWork()
        _uiState.update {
            it.copy(
                isVisible = false,
                phase = ExtractorPhase.Idle,
                pendingEvent = if (targetUrl.isNotEmpty()) {
                    VideoExtractorEvent.OpenInBrowserRequested(targetUrl)
                } else {
                    null
                }
            )
        }
    }

    fun consumeEvent() {
        _uiState.update { it.copy(pendingEvent = null) }
    }

    private fun startLookup() {
        val current = _uiState.value
        val targetUrl = current.sourceUrl.trim()
        if (targetUrl.isEmpty()) return

        lookupJob?.cancel()
        _uiState.update { it.copy(phase = ExtractorPhase.LookingUp(targetUrl)) }

        lookupJob = viewModelScope.launch {
            try {
                val result = extractor.extractSingleOrPlaylist(
                    url = targetUrl,
                    playlistStart = 1,
                    playlistEnd = PLAYLIST_PAGE_SIZE,
                    headers = current.requestHeaders
                )
                result.fold(
                    onSuccess = { page ->
                        handleExtractedPage(targetUrl, page)
                    },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        if (error is UnsupportedDeviceAbiException) {
                            _uiState.update { it.copy(phase = ExtractorPhase.UnsupportedAbi) }
                        } else {
                            val sanitized = YtDlpErrorSanitizer.sanitize(error, sourceUrl = targetUrl)
                            _uiState.update {
                                it.copy(
                                    phase = ExtractorPhase.Error(
                                        url = targetUrl,
                                        message = sanitized.message,
                                        canOpenInBrowser = sanitized.canOpenInBrowser,
                                        isTikTokPhotoMode = false,
                                        errorKind = sanitized.kind,
                                        showRetry = sanitized.showRetry,
                                        errorPlatform = sanitized.platform
                                    )
                                )
                            }
                        }
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    private fun handleExtractedPage(targetUrl: String, page: ExtractedPage) {
        when (page) {
            is ExtractedPage.Single -> {
                val apiLevel = apiLevelProvider()
                val options = buildQualityOptions(page.video, apiLevel)
                val initialOption = options.firstOrNull { it.preset == MediaQualityPreset.BEST_QUALITY }
                    ?: options.firstOrNull()

                if (initialOption == null) {
                    val sanitized = YtDlpErrorSanitizer.sanitizeRawMessage("No compatible downloadable streams found")
                    _uiState.update {
                        it.copy(
                            phase = ExtractorPhase.Error(
                                url = targetUrl,
                                message = sanitized.message,
                                canOpenInBrowser = true,
                                errorKind = sanitized.kind,
                                showRetry = sanitized.showRetry
                            )
                        )
                    }
                    return
                }

                val associatedPlaylist = pendingAssociatedPlaylistUrl
                pendingAssociatedPlaylistUrl = null
                _uiState.update {
                    it.copy(
                        phase = ExtractorPhase.SingleVideoReady(
                            video = page.video,
                            availableOptions = options,
                            selectedPreset = initialOption.preset,
                            resolvedPlan = initialOption.plan,
                            editableFileName = initialOption.plan.filename,
                            associatedPlaylistUrl = associatedPlaylist
                        )
                    )
                }
            }

            is ExtractedPage.PhotoGallery -> {
                if (page.gallery.items.isEmpty()) {
                    val sanitized = YtDlpErrorSanitizer.sanitizeRawMessage("No media found")
                    _uiState.update {
                        it.copy(
                            phase = ExtractorPhase.Error(
                                url = targetUrl,
                                message = sanitized.message,
                                canOpenInBrowser = true,
                                errorKind = sanitized.kind,
                                showRetry = sanitized.showRetry
                            )
                        )
                    }
                    return
                }

                val initialSelection = page.gallery.items.mapTo(LinkedHashSet()) { it.id }
                _uiState.update {
                    it.copy(
                        phase = ExtractorPhase.PhotoGalleryReady(
                            gallery = page.gallery,
                            selectedIds = initialSelection
                        )
                    )
                }
            }

            is ExtractedPage.Playlist -> {
                if (page.items.isEmpty()) {
                    val sanitized = YtDlpErrorSanitizer.sanitizeRawMessage("No media found")
                    _uiState.update {
                        it.copy(
                            phase = ExtractorPhase.Error(
                                url = targetUrl,
                                message = sanitized.message,
                                canOpenInBrowser = true,
                                errorKind = sanitized.kind,
                                showRetry = sanitized.showRetry
                            )
                        )
                    }
                    return
                }

                val cappedItems = page.items.take(MAX_PLAYLIST_ITEMS_LOADED)
                val hitCap = cappedItems.size >= MAX_PLAYLIST_ITEMS_LOADED &&
                    (page.hasMore || (page.totalCount ?: 0) > MAX_PLAYLIST_ITEMS_LOADED)
                val initialSelection = cappedItems.mapTo(LinkedHashSet()) { it.id }
                _uiState.update {
                    it.copy(
                        phase = ExtractorPhase.PlaylistReady(
                            playlistId = page.id,
                            title = page.title,
                            uploader = page.uploader,
                            webpageUrl = page.webpageUrl ?: targetUrl,
                            totalCount = page.totalCount,
                            items = cappedItems,
                            selectedIds = initialSelection,
                            selectedPreset = MediaQualityPreset.BEST_QUALITY,
                            nextStartIndex = page.nextStartIndex,
                            hasMore = !hitCap && page.hasMore,
                            reachedItemCap = hitCap
                        )
                    )
                }
            }
        }
    }

    private fun cancelActiveWork() {
        lookupJob?.cancel()
        lookupJob = null
        loadMoreJob?.cancel()
        loadMoreJob = null
        enqueueJob?.cancel()
        enqueueJob = null
    }

    override fun onCleared() {
        cancelActiveWork()
        super.onCleared()
    }

    companion object {
        const val PLAYLIST_PAGE_SIZE = 20
        const val MAX_PLAYLIST_ITEMS_LOADED = 200

        val PLAYLIST_PRESETS: List<MediaQualityPreset> = listOf(
            MediaQualityPreset.BEST_QUALITY,
            MediaQualityPreset.MOST_COMPATIBLE,
            MediaQualityPreset.UP_TO_1080P,
            MediaQualityPreset.UP_TO_720P,
            MediaQualityPreset.UP_TO_480P,
            MediaQualityPreset.UP_TO_360P,
            MediaQualityPreset.AUDIO_ONLY
        )

        fun buildQualityOptions(
            video: ExtractedVideo,
            apiLevel: Int = Build.VERSION.SDK_INT
        ): List<QualityOptionUiModel> {
            val presets = MediaQualityPresetSelector.availablePresets(video, apiLevel)
            return presets.mapNotNull { preset ->
                val plan = MediaQualityPresetSelector.select(video, preset, apiLevel) ?: return@mapNotNull null
                describeOption(preset, plan)
            }
        }

        internal fun describeOption(
            preset: MediaQualityPreset,
            plan: ResolvedDownloadPlan
        ): QualityOptionUiModel {
            return when (plan) {
                is ResolvedDownloadPlan.SingleStream -> {
                    val isAudioOnly = preset == MediaQualityPreset.AUDIO_ONLY || plan.format.isAudioOnly
                    val resTag = if (isAudioOnly) {
                        null
                    } else {
                        formatResolutionTag(plan.format.height, plan.format.fps)
                    }
                    val container = if (isAudioOnly) {
                        formatNativeAudioContainerTag(plan.ext, plan.format.acodec)
                    } else {
                        plan.ext.uppercase(Locale.US).ifBlank { "MP4" }
                            .let(::sanitizeContainerTag)
                    }
                    val codec = if (isAudioOnly) {
                        formatShortAudioCodec(plan.format.acodec, plan.ext)
                    } else {
                        val v = formatShortVideoCodec(plan.format.vcodec)
                        val a = if (plan.format.acodec.equals("unknown", ignoreCase = true)) {
                            null
                        } else {
                            formatShortAudioCodec(plan.format.acodec, plan.ext)
                        }
                        listOfNotNull(v, a).joinToString(" + ").takeIf { it.isNotEmpty() }
                    }
                    val bitrateKbps = plan.format.tbrKbps?.roundToInt()?.takeIf { it > 0 }
                    QualityOptionUiModel(
                        preset = preset,
                        plan = plan,
                        resolutionTag = resTag,
                        containerTag = container,
                        codecSummary = codec,
                        estimatedBytes = plan.estimatedBytes,
                        isPairedMux = false,
                        bitrateKbps = bitrateKbps,
                        isNativeAudioOnly = plan.format.isAudioOnly
                    )
                }

                is ResolvedDownloadPlan.PairedStreams -> {
                    val resTag = formatResolutionTag(plan.videoFormat.height, plan.videoFormat.fps)
                    val container = plan.targetContainer.fileExtension.uppercase(Locale.US)
                        .let(::sanitizeContainerTag)
                    val v = formatShortVideoCodec(plan.videoFormat.vcodec)
                    val a = formatShortAudioCodec(plan.audioFormat.acodec, plan.audioFormat.ext)
                    val codec = listOfNotNull(v, a).joinToString(" + ").takeIf { it.isNotEmpty() }
                    QualityOptionUiModel(
                        preset = preset,
                        plan = plan,
                        resolutionTag = resTag,
                        containerTag = container,
                        codecSummary = codec,
                        estimatedBytes = plan.estimatedBytes,
                        isPairedMux = true
                    )
                }
            }
        }

        internal fun formatNativeAudioContainerTag(ext: String, acodec: String): String {
            val cleanExt = ext.trim().lowercase(Locale.ROOT)
            val cleanCodec = acodec.trim().lowercase(Locale.ROOT)
            return when {
                cleanExt == "m4a" || cleanCodec.startsWith("mp4a") || cleanCodec.contains("aac") -> "M4A"
                cleanExt == "opus" || cleanCodec.startsWith("opus") -> "Opus"
                cleanExt == "mp3" || cleanCodec.startsWith("mp3") -> "MP3"
                cleanExt == "webm" -> "WebM"
                cleanExt == "ogg" -> "OGG"
                cleanExt.isNotEmpty() -> cleanExt.uppercase(Locale.US)
                else -> "M4A"
            }
        }

        /**
         * The adaptive video+audio pipeline is an *internal* strategy: paired streams are
         * downloaded separately and remuxed locally into a single container. That detail must
         * never leak into a user-facing badge, so anything that resolves to a mux-style label
         * falls back to the real container (`MP4` / `WebM`) or a neutral `VIDEO`.
         */
        internal fun sanitizeContainerTag(raw: String): String {
            val tag = raw.trim().uppercase(Locale.US)
            if (tag.isEmpty()) return "VIDEO"
            return when {
                tag.contains("MUX") || tag.contains("PAIR") || tag.contains("MERGE") -> "VIDEO"
                else -> tag
            }
        }

        internal fun swapFileExtensionPreservingBase(
            currentFileName: String,
            targetPlanFileName: String
        ): String {
            val targetExt = targetPlanFileName.substringAfterLast('.', "").trim()
            val cleanedCurrent = currentFileName.trim()
            if (cleanedCurrent.isEmpty()) return targetPlanFileName
            if (targetExt.isEmpty()) return cleanedCurrent
            val base = cleanedCurrent.substringBeforeLast('.', cleanedCurrent).trim()
            if (base.isEmpty()) return targetPlanFileName
            return "$base.$targetExt"
        }

        internal fun applyEditableFileName(
            plan: ResolvedDownloadPlan,
            editableFileName: String
        ): ResolvedDownloadPlan {
            val targetExt = plan.filename.substringAfterLast('.', "mp4")
            val trimmed = editableFileName.trim()
            val finalName = if (trimmed.isEmpty()) {
                plan.filename
            } else {
                val base = trimmed.substringBeforeLast('.', trimmed)
                    .ifBlank { plan.filename.substringBeforeLast('.', "video") }
                MediaQualityPresetSelector.buildSafeFilename(base, targetExt)
            }
            return when (plan) {
                is ResolvedDownloadPlan.SingleStream -> plan.copy(filename = finalName)
                is ResolvedDownloadPlan.PairedStreams -> plan.copy(filename = finalName)
            }
        }

        internal fun formatResolutionTag(height: Int?, fps: Double?): String? {
            if (height == null || height <= 0) return null
            val roundedFps = fps?.roundToInt()
            return if (roundedFps != null && roundedFps >= 48) {
                "${height}p$roundedFps"
            } else {
                "${height}p"
            }
        }

        private fun formatShortVideoCodec(vcodec: String): String? {
            val c = vcodec.trim().lowercase(Locale.ROOT)
            return when {
                c.isEmpty() || c == "none" || c == "unknown" -> null
                c.startsWith("avc") || c.contains("h264") -> "H.264"
                c.startsWith("hev") || c.startsWith("hvc") || c.contains("hevc") || c.contains("bytevc") -> "HEVC"
                c.startsWith("av01") || c == "av1" -> "AV1"
                c.startsWith("vp9") || c.startsWith("vp09") -> "VP9"
                c.startsWith("vp8") || c.startsWith("vp08") -> "VP8"
                else -> c.substringBefore('.').uppercase(Locale.US).take(8)
            }
        }

        private fun formatShortAudioCodec(acodec: String, ext: String): String? {
            val c = acodec.trim().lowercase(Locale.ROOT)
            return when {
                c.isEmpty() || c == "none" -> null
                c.startsWith("mp4a") || c.contains("aac") -> "AAC"
                c.startsWith("opus") -> "Opus"
                c.startsWith("vorbis") -> "Vorbis"
                c.startsWith("mp3") -> "MP3"
                c == "unknown" -> ext.uppercase(Locale.US).takeIf { it.isNotEmpty() }
                else -> c.substringBefore('.').uppercase(Locale.US).take(8)
            }
        }

        private fun formatUserFacingError(error: Throwable): String {
            return YtDlpErrorSanitizer.sanitize(error).message
        }

        /**
         * Recognises the raw "Unsupported URL"/"No suitable extractor" wording yt-dlp emits for
         * slideshow pages so it can be replaced with a human-friendly explanation.
         */
        internal fun looksLikeUnsupportedUrlMessage(message: String): Boolean {
            val lower = message.lowercase(Locale.ROOT)
            return "unsupported url" in lower ||
                "no suitable extractor" in lower ||
                "is not a valid url" in lower
        }

        fun classifyMediaHint(url: String): ExtractorMediaHint = ExtractorMediaHint.fromUrl(url)

        fun factory(
            installer: MediaExtractorInstaller,
            extractor: MediaPageExtractor,
            enqueuer: ExtractorDownloadEnqueuer,
            isAbiSupportedProvider: () -> Boolean,
            apiLevelProvider: () -> Int = { Build.VERSION.SDK_INT }
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(VideoExtractorViewModel::class.java)) {
                    return VideoExtractorViewModel(
                        installer = installer,
                        extractor = extractor,
                        enqueuer = enqueuer,
                        isAbiSupportedProvider = isAbiSupportedProvider,
                        apiLevelProvider = apiLevelProvider
                    ) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
