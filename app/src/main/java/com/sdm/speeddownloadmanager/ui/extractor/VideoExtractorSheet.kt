package com.sdm.speeddownloadmanager.ui.extractor

import android.content.res.Resources
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.DownloadScheduleConfig
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPhotoItem
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPlaylistItem
import com.sdm.speeddownloadmanager.engine.extractor.MediaQualityPreset
import com.sdm.speeddownloadmanager.engine.extractor.SanitizedExtractorErrorKind
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpErrorSanitizer
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstallState
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.ui.ScheduleDownloadDialog
import com.sdm.speeddownloadmanager.ui.components.SdmMotionDefaults
import com.sdm.speeddownloadmanager.ui.components.SdmMorphActionButton
import com.sdm.speeddownloadmanager.ui.components.SdmMorphButtonStyle
import com.sdm.speeddownloadmanager.ui.components.SdmSkeletonBox
import com.sdm.speeddownloadmanager.ui.components.SdmSkeletonShimmer
import com.sdm.speeddownloadmanager.ui.components.rememberTransientMorphState
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

object VideoExtractorTestTags {
    const val SHEET_ROOT = "video_extractor_sheet_root"
    const val INSTALL_BUTTON = "extractor_install_button"
    const val INSTALL_PROGRESS = "extractor_install_progress"
    const val LOOKUP_SHIMMER = "extractor_lookup_shimmer"
    const val CANCEL_LOOKUP_BUTTON = "extractor_cancel_lookup"
    const val FILENAME_FIELD = "extractor_filename_field"
    const val QUALITY_SELECTOR_ROW = "extractor_quality_selector_row"
    const val QUALITY_DIALOG = "extractor_quality_dialog"
    const val DOWNLOAD_NOW_BUTTON = "extractor_download_now_button"
    const val DOWNLOAD_AUDIO_ONLY_BUTTON = "extractor_download_audio_only_button"
    const val SAVE_FOR_LATER_BUTTON = "extractor_save_for_later_button"
    const val PLAYLIST_SCOPE_SINGLE_BUTTON = "extractor_playlist_scope_single"
    const val PLAYLIST_SCOPE_FULL_BUTTON = "extractor_playlist_scope_full"
    const val PLAYLIST_SELECT_ALL = "extractor_playlist_select_all"
    const val PLAYLIST_LOAD_MORE = "extractor_playlist_load_more"
    const val PLAYLIST_DOWNLOAD_SELECTED = "extractor_playlist_download_selected"
    const val PHOTO_GALLERY_GRID = "extractor_photo_gallery_grid"
    const val PHOTO_DOWNLOAD_SELECTED = "extractor_photo_download_selected"
    const val PHOTO_DOWNLOAD_AUDIO = "extractor_photo_download_audio"
    const val SUBTITLE_STATUS_BANNER = "extractor_subtitle_status_banner"
    const val ERROR_OPEN_BROWSER_BUTTON = "extractor_error_open_browser"
    const val ERROR_RETRY_BUTTON = "extractor_error_retry"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoExtractorSheet(
    uiState: VideoExtractorUiState,
    thumbnailClient: OkHttpClient? = null,
    onDismiss: () -> Unit,
    onInstallClick: () -> Unit,
    onCancelLookup: () -> Unit,
    onRetryLookup: () -> Unit,
    onOpenInSpeedBrowser: () -> Unit,
    onFileNameChange: (String) -> Unit,
    onSelectQualityPreset: (MediaQualityPreset) -> Unit,
    onDownloadSingleNow: () -> Unit,
    onSaveSingleForLater: () -> Unit,
    onTogglePlaylistItem: (String) -> Unit,
    onSelectAllPlaylist: () -> Unit,
    onDeselectAllPlaylist: () -> Unit,
    onLoadMorePlaylist: () -> Unit,
    onDownloadSelectedPlaylist: () -> Unit,
    onSaveSelectedPlaylistForLater: () -> Unit,
    onTogglePhotoItem: (String) -> Unit = {},
    onSelectAllPhotos: () -> Unit = {},
    onClearPhotoSelection: () -> Unit = {},
    onDownloadSelectedPhotos: () -> Unit = {},
    onDownloadGalleryAudio: () -> Unit = {},
    onChooseSingleVideoFromPlaylist: () -> Unit = {},
    onChooseFullPlaylist: () -> Unit = {},
    onDownloadAudioOnlyNow: () -> Unit = {},
    onSelectSubtitleLanguage: (String?) -> Unit = {},
    onDownloadSubtitleOnly: () -> Unit = {},
    wifiOnlyDefault: Boolean = false,
    onScheduleSingleVideo: ((DownloadScheduleConfig) -> Unit)? = null,
    onScheduleSelectedPlaylist: ((DownloadScheduleConfig) -> Unit)? = null
) {
    if (!uiState.isVisible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        VideoExtractorSheetContent(
            uiState = uiState,
            thumbnailClient = thumbnailClient,
            onDismiss = onDismiss,
            onInstallClick = onInstallClick,
            onCancelLookup = onCancelLookup,
            onRetryLookup = onRetryLookup,
            onOpenInSpeedBrowser = onOpenInSpeedBrowser,
            onFileNameChange = onFileNameChange,
            onSelectQualityPreset = onSelectQualityPreset,
            onDownloadSingleNow = onDownloadSingleNow,
            onSaveSingleForLater = onSaveSingleForLater,
            onTogglePlaylistItem = onTogglePlaylistItem,
            onSelectAllPlaylist = onSelectAllPlaylist,
            onDeselectAllPlaylist = onDeselectAllPlaylist,
            onLoadMorePlaylist = onLoadMorePlaylist,
            onDownloadSelectedPlaylist = onDownloadSelectedPlaylist,
            onSaveSelectedPlaylistForLater = onSaveSelectedPlaylistForLater,
            onTogglePhotoItem = onTogglePhotoItem,
            onSelectAllPhotos = onSelectAllPhotos,
            onClearPhotoSelection = onClearPhotoSelection,
            onDownloadSelectedPhotos = onDownloadSelectedPhotos,
            onDownloadGalleryAudio = onDownloadGalleryAudio,
            onChooseSingleVideoFromPlaylist = onChooseSingleVideoFromPlaylist,
            onChooseFullPlaylist = onChooseFullPlaylist,
            onDownloadAudioOnlyNow = onDownloadAudioOnlyNow,
            onSelectSubtitleLanguage = onSelectSubtitleLanguage,
            onDownloadSubtitleOnly = onDownloadSubtitleOnly,
            wifiOnlyDefault = wifiOnlyDefault,
            onScheduleSingleVideo = onScheduleSingleVideo,
            onScheduleSelectedPlaylist = onScheduleSelectedPlaylist
        )
    }
}

/**
 * Pure stateless body of the Video Extractor sheet, exposed for both [VideoExtractorSheet]
 * and deterministic Compose UI tests in Light and Dark/AMOLED themes.
 */
@Composable
fun VideoExtractorSheetContent(
    uiState: VideoExtractorUiState,
    thumbnailClient: OkHttpClient? = null,
    onDismiss: () -> Unit,
    onInstallClick: () -> Unit,
    onCancelLookup: () -> Unit,
    onRetryLookup: () -> Unit,
    onOpenInSpeedBrowser: () -> Unit,
    onFileNameChange: (String) -> Unit,
    onSelectQualityPreset: (MediaQualityPreset) -> Unit,
    onDownloadSingleNow: () -> Unit,
    onSaveSingleForLater: () -> Unit,
    onTogglePlaylistItem: (String) -> Unit,
    onSelectAllPlaylist: () -> Unit,
    onDeselectAllPlaylist: () -> Unit,
    onLoadMorePlaylist: () -> Unit,
    onDownloadSelectedPlaylist: () -> Unit,
    onSaveSelectedPlaylistForLater: () -> Unit,
    modifier: Modifier = Modifier,
    onTogglePhotoItem: (String) -> Unit = {},
    onSelectAllPhotos: () -> Unit = {},
    onClearPhotoSelection: () -> Unit = {},
    onDownloadSelectedPhotos: () -> Unit = {},
    onDownloadGalleryAudio: () -> Unit = {},
    onChooseSingleVideoFromPlaylist: () -> Unit = {},
    onChooseFullPlaylist: () -> Unit = {},
    onDownloadAudioOnlyNow: () -> Unit = {},
    onSelectSubtitleLanguage: (String?) -> Unit = {},
    onDownloadSubtitleOnly: () -> Unit = {},
    wifiOnlyDefault: Boolean = false,
    onScheduleSingleVideo: ((DownloadScheduleConfig) -> Unit)? = null,
    onScheduleSelectedPlaylist: ((DownloadScheduleConfig) -> Unit)? = null
) {
    var showQualityDialog by remember { mutableStateOf(false) }
    var showScheduleDialog by remember { mutableStateOf(false) }
    val photoPhase = uiState.phase as? ExtractorPhase.PhotoGalleryReady
    val effectiveMediaHint = resolveEffectiveMediaHint(uiState)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp)
            .testTag(VideoExtractorTestTags.SHEET_ROOT),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Sheet Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                modifier = Modifier.size(36.dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = resolveExtractorHeaderIcon(effectiveMediaHint),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(resolveExtractorHeaderTitleRes(effectiveMediaHint)),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (photoPhase != null) {
                        val totalItems = photoPhase.gallery.items.size
                        val badgeRes = resolveGalleryCountBadgeRes(photoPhase)
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = if (totalItems == 1) {
                                    stringResource(badgeRes)
                                } else {
                                    stringResource(badgeRes, totalItems)
                                },
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                if (uiState.sourceUrl.isNotBlank()) {
                    Text(
                        text = uiState.sourceUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.action_cancel),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        AnimatedContent(
            targetState = uiState.phase,
            contentKey = { it::class },
            transitionSpec = {
                SdmMotionDefaults.skeletonHandoffTransform(animateSize = true)
            },
            label = "video_extractor_phase"
        ) { phase ->
            when (phase) {
                ExtractorPhase.Idle -> Unit

                ExtractorPhase.UnsupportedAbi -> {
                    UnsupportedAbiSection(
                        onOpenInSpeedBrowser = onOpenInSpeedBrowser,
                        onDismiss = onDismiss
                    )
                }

                ExtractorPhase.InstallRequired -> {
                    InstallYtDlpSection(
                        installState = uiState.installState,
                        onInstallClick = onInstallClick,
                        onDismiss = onDismiss
                    )
                }

                is ExtractorPhase.PlaylistScopeChoice -> {
                    PlaylistScopeChoiceSection(
                        phase = phase,
                        onChooseSingleVideo = onChooseSingleVideoFromPlaylist,
                        onChooseFullPlaylist = onChooseFullPlaylist
                    )
                }

                is ExtractorPhase.LookingUp -> {
                    LookingUpSection(
                        url = phase.url,
                        mediaHint = effectiveMediaHint,
                        onCancel = onCancelLookup
                    )
                }

                is ExtractorPhase.SingleVideoReady -> {
                    SingleVideoReadySection(
                        phase = phase,
                        thumbnailClient = thumbnailClient,
                        onFileNameChange = onFileNameChange,
                        onOpenQualityPicker = { showQualityDialog = true },
                        onDownloadNow = onDownloadSingleNow,
                        onSaveForLater = onSaveSingleForLater,
                        onDownloadAudioOnlyNow = onDownloadAudioOnlyNow,
                        onSelectSubtitleLanguage = onSelectSubtitleLanguage,
                        onDownloadSubtitleOnly = onDownloadSubtitleOnly,
                        onOpenFullPlaylist = onChooseFullPlaylist,
                        onScheduleClick = if (onScheduleSingleVideo != null) {
                            { showScheduleDialog = true }
                        } else {
                            null
                        }
                    )
                }

                is ExtractorPhase.PlaylistReady -> {
                    PlaylistReadySection(
                        phase = phase,
                        thumbnailClient = thumbnailClient,
                        onOpenQualityPicker = { showQualityDialog = true },
                        onToggleItem = onTogglePlaylistItem,
                        onSelectAll = onSelectAllPlaylist,
                        onDeselectAll = onDeselectAllPlaylist,
                        onLoadMore = onLoadMorePlaylist,
                        onDownloadSelected = onDownloadSelectedPlaylist,
                        onSaveSelectedForLater = onSaveSelectedPlaylistForLater,
                        onScheduleSelectedClick = if (onScheduleSelectedPlaylist != null) {
                            { showScheduleDialog = true }
                        } else {
                            null
                        }
                    )
                }

                is ExtractorPhase.PhotoGalleryReady -> {
                    PhotoGalleryReadySection(
                        phase = phase,
                        thumbnailClient = thumbnailClient,
                        onToggleItem = onTogglePhotoItem,
                        onSelectAll = onSelectAllPhotos,
                        onClearSelection = onClearPhotoSelection,
                        onDownloadSelected = onDownloadSelectedPhotos,
                        onDownloadAudio = onDownloadGalleryAudio
                    )
                }

                is ExtractorPhase.Error -> {
                    ExtractorErrorSection(
                        phase = phase,
                        mediaHint = effectiveMediaHint,
                        onOpenInSpeedBrowser = onOpenInSpeedBrowser,
                        onRetry = onRetryLookup
                    )
                }
            }
        }
    }

    // MDM-style Quality Selector Dialog
    if (showQualityDialog) {
        when (val phase = uiState.phase) {
            is ExtractorPhase.SingleVideoReady -> {
                SingleVideoQualityDialog(
                    options = phase.availableOptions,
                    selectedPreset = phase.selectedPreset,
                    onSelect = { preset ->
                        onSelectQualityPreset(preset)
                        showQualityDialog = false
                    },
                    onDismiss = { showQualityDialog = false }
                )
            }

            is ExtractorPhase.PlaylistReady -> {
                PlaylistQualityDialog(
                    selectedPreset = phase.selectedPreset,
                    onSelect = { preset ->
                        onSelectQualityPreset(preset)
                        showQualityDialog = false
                    },
                    onDismiss = { showQualityDialog = false }
                )
            }

            else -> showQualityDialog = false
        }
    }

    if (showScheduleDialog) {
        when (uiState.phase) {
            is ExtractorPhase.SingleVideoReady -> {
                ScheduleDownloadDialog(
                    activeScheduledTimeMs = null,
                    wifiOnly = wifiOnlyDefault,
                    onDismiss = { showScheduleDialog = false },
                    onConfirmSchedule = { _, _ -> },
                    onCancelSchedule = { showScheduleDialog = false },
                    showCancelButton = false,
                    onConfirmScheduleConfig = { config ->
                        showScheduleDialog = false
                        onScheduleSingleVideo?.invoke(config)
                    }
                )
            }

            is ExtractorPhase.PlaylistReady -> {
                ScheduleDownloadDialog(
                    activeScheduledTimeMs = null,
                    wifiOnly = wifiOnlyDefault,
                    onDismiss = { showScheduleDialog = false },
                    onConfirmSchedule = { _, _ -> },
                    onCancelSchedule = { showScheduleDialog = false },
                    showCancelButton = false,
                    onConfirmScheduleConfig = { config ->
                        showScheduleDialog = false
                        onScheduleSelectedPlaylist?.invoke(config)
                    }
                )
            }

            else -> showScheduleDialog = false
        }
    }
}

@Composable
private fun InstallYtDlpSection(
    installState: YtDlpInstallState,
    onInstallClick: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = SdmTheme.cardBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.CloudDownload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.extractor_install_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            tint = SdmTheme.colors.success,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = stringResource(R.string.extractor_install_badge),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.extractor_install_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            when (installState) {
                is YtDlpInstallState.Checking -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(VideoExtractorTestTags.INSTALL_PROGRESS),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.extractor_install_checking),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    }
                }

                is YtDlpInstallState.Downloading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(VideoExtractorTestTags.INSTALL_PROGRESS),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val label = if (installState.totalBytes > 0L) {
                            stringResource(
                                R.string.extractor_install_downloading_bytes,
                                FormatUtils.formatBytes(installState.downloadedBytes),
                                FormatUtils.formatBytes(installState.totalBytes)
                            )
                        } else {
                            stringResource(
                                R.string.extractor_install_downloading_generic,
                                FormatUtils.formatBytes(installState.downloadedBytes)
                            )
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (installState.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { installState.progress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                            )
                        }
                    }
                }

                is YtDlpInstallState.Verifying -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(VideoExtractorTestTags.INSTALL_PROGRESS),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.extractor_install_verifying),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    }
                }

                is YtDlpInstallState.Error -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.extractor_install_error_title),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = installState.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(stringResource(R.string.action_cancel))
                        }
                        Button(
                            onClick = onInstallClick,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(VideoExtractorTestTags.INSTALL_BUTTON),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.browser_error_retry))
                        }
                    }
                }

                is YtDlpInstallState.NotInstalled,
                is YtDlpInstallState.Ready -> {
                    Button(
                        onClick = onInstallClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(VideoExtractorTestTags.INSTALL_BUTTON),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.extractor_install_button),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistScopeChoiceSection(
    phase: ExtractorPhase.PlaylistScopeChoice,
    onChooseSingleVideo: () -> Unit,
    onChooseFullPlaylist: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = SdmTheme.cardBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.extractor_playlist_scope_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(
                            if (phase.isAutoMix) {
                                R.string.extractor_playlist_scope_desc_mix
                            } else {
                                R.string.extractor_playlist_scope_desc
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Button(
                onClick = onChooseSingleVideo,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(VideoExtractorTestTags.PLAYLIST_SCOPE_SINGLE_BUTTON),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.SmartDisplay,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.extractor_playlist_scope_single_video),
                    fontWeight = FontWeight.SemiBold
                )
            }

            FilledTonalButton(
                onClick = onChooseFullPlaylist,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(VideoExtractorTestTags.PLAYLIST_SCOPE_FULL_BUTTON),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.extractor_playlist_scope_full_playlist),
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun LookingUpSection(
    url: String,
    mediaHint: ExtractorMediaHint,
    onCancel: () -> Unit
) {
    val (titleRes, subtitleRes) = resolveLookingUpCopyRes(mediaHint)

    SdmSkeletonShimmer {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(VideoExtractorTestTags.LOOKUP_SHIMMER),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Compact lookup status banner + URL chip
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = SdmTheme.cardBorder
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.2.dp
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(titleRes),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(subtitleRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = SdmTheme.cardBorder
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Link,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = url,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Shape-matched 16:9 Media Card + 2-line title + quality badge (matches SingleVideoReadySection)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = SdmTheme.cardBorder
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SdmSkeletonBox(
                        modifier = Modifier
                            .width(124.dp)
                            .aspectRatio(16f / 9f),
                        shape = RoundedCornerShape(10.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        SdmSkeletonBox(
                            modifier = Modifier
                                .fillMaxWidth(0.94f)
                                .height(14.dp),
                            shape = RoundedCornerShape(6.dp)
                        )
                        SdmSkeletonBox(
                            modifier = Modifier
                                .fillMaxWidth(0.72f)
                                .height(14.dp),
                            shape = RoundedCornerShape(6.dp)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SdmSkeletonBox(
                                modifier = Modifier
                                    .width(56.dp)
                                    .height(18.dp),
                                shape = RoundedCornerShape(6.dp)
                            )
                            SdmSkeletonBox(
                                modifier = Modifier
                                    .width(64.dp)
                                    .height(12.dp),
                                shape = RoundedCornerShape(6.dp)
                            )
                        }
                    }
                }
            }

            // Shape-matched Filename field + Quality selector card & chips
            SdmSkeletonBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(12.dp)
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = SdmTheme.cardBorder
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SdmSkeletonBox(
                            modifier = Modifier.size(22.dp),
                            shape = RoundedCornerShape(6.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SdmSkeletonBox(
                                modifier = Modifier
                                    .fillMaxWidth(0.36f)
                                    .height(10.dp),
                                shape = RoundedCornerShape(5.dp)
                            )
                            SdmSkeletonBox(
                                modifier = Modifier
                                    .fillMaxWidth(0.68f)
                                    .height(14.dp),
                                shape = RoundedCornerShape(6.dp)
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SdmSkeletonBox(
                            modifier = Modifier
                                .width(72.dp)
                                .height(26.dp),
                            shape = CircleShape
                        )
                        SdmSkeletonBox(
                            modifier = Modifier
                                .width(64.dp)
                                .height(26.dp),
                            shape = CircleShape
                        )
                        SdmSkeletonBox(
                            modifier = Modifier
                                .width(80.dp)
                                .height(26.dp),
                            shape = CircleShape
                        )
                    }
                }
            }

            // Shape-matched CTA action row placeholder + live Cancel action
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SdmSkeletonBox(
                    modifier = Modifier
                        .width(52.dp)
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                )
                SdmSkeletonBox(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                )
            }

            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(VideoExtractorTestTags.CANCEL_LOOKUP_BUTTON),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    }
}

@Composable
private fun SingleVideoReadySection(
    phase: ExtractorPhase.SingleVideoReady,
    thumbnailClient: OkHttpClient?,
    onFileNameChange: (String) -> Unit,
    onOpenQualityPicker: () -> Unit,
    onDownloadNow: () -> Unit,
    onSaveForLater: () -> Unit,
    onDownloadAudioOnlyNow: () -> Unit,
    onSelectSubtitleLanguage: (String?) -> Unit,
    onDownloadSubtitleOnly: () -> Unit,
    onOpenFullPlaylist: () -> Unit,
    onScheduleClick: (() -> Unit)? = null
) {
    val scrollState = rememberScrollState()
    val selectedOption = phase.selectedOption
    val nativeAudioOption = phase.nativeAudioOption

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Video Preview Card (Thumbnail + Title + Uploader + Duration Badge)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = SdmTheme.cardBorder
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(124.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                ) {
                    AsyncThumbnailImage(
                        url = phase.video.thumbnailUrl,
                        client = thumbnailClient,
                        modifier = Modifier.fillMaxSize()
                    )
                    phase.video.durationSec?.takeIf { it > 0L }?.let { seconds ->
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(5.dp),
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Black.copy(alpha = 0.78f)
                        ) {
                            Text(
                                text = formatDurationSec(seconds),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = phase.video.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    phase.video.uploader?.takeIf { it.isNotBlank() }?.let { channel ->
                        Text(
                            text = channel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    selectedOption?.let { opt ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = opt.summaryBadge,
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            opt.estimatedBytes?.takeIf { it > 0L }?.let { bytes ->
                                Text(
                                    text = stringResource(
                                        R.string.extractor_estimated_size,
                                        FormatUtils.formatBytes(bytes)
                                    ),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        if (!phase.associatedPlaylistUrl.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = !phase.isEnqueuing, onClick = onOpenFullPlaylist),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                border = SdmTheme.cardBorder
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.extractor_playlist_scope_switch_full),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Editable Filename Field
        OutlinedTextField(
            value = phase.editableFileName,
            onValueChange = onFileNameChange,
            label = { Text(stringResource(R.string.extractor_filename_label)) },
            singleLine = true,
            colors = SdmTheme.outlinedTextFieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(VideoExtractorTestTags.FILENAME_FIELD)
        )

        // Quality Selector Row (MDM-style)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onOpenQualityPicker)
                .testTag(VideoExtractorTestTags.QUALITY_SELECTOR_ROW),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = SdmTheme.cardBorder
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = if (phase.selectedPreset == MediaQualityPreset.AUDIO_ONLY) {
                        Icons.Rounded.AudioFile
                    } else {
                        Icons.Rounded.HighQuality
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.extractor_quality_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = presetDisplayName(phase.selectedPreset),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    selectedOption?.let { opt ->
                        val detailParts = buildList {
                            add(opt.summaryBadge)
                            if (opt.preset != MediaQualityPreset.AUDIO_ONLY) {
                                opt.codecSummary?.let { add(it) }
                            }
                            opt.estimatedBytes?.takeIf { it > 0L }?.let {
                                add(FormatUtils.formatBytes(it))
                            }
                        }
                        Text(
                            text = detailParts.joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 1-Click Native Audio Only Quick Action (M4A / Opus — zero FFmpeg)
        if (nativeAudioOption != null && phase.selectedPreset != MediaQualityPreset.AUDIO_ONLY) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = SdmTheme.cardBorder
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        modifier = Modifier.size(34.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.AudioFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.extractor_quick_audio_only_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val audioMeta = buildList {
                            add(nativeAudioOption.audioFormatLabel)
                            nativeAudioOption.estimatedBytes?.takeIf { it > 0L }?.let {
                                add(FormatUtils.formatBytes(it))
                            }
                        }.joinToString(" • ")
                        Text(
                            text = audioMeta,
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FilledTonalButton(
                        onClick = onDownloadAudioOnlyNow,
                        enabled = !phase.isEnqueuing,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag(VideoExtractorTestTags.DOWNLOAD_AUDIO_ONLY_BUTTON)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.extractor_quick_audio_only_cta),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        if (selectedOption?.isPairedMux == true) {
            Text(
                text = stringResource(R.string.extractor_quality_mux_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        if (phase.video.subtitles.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = SdmTheme.cardBorder
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Subtitles,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.extractor_subtitles_optional),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (phase.selectedSubtitleTrack != null) {
                            val saveSrtLabel = stringResource(R.string.extractor_subtitle_download_srt)
                            val srtMorphState = rememberTransientMorphState(
                                isLoading = phase.isDownloadingSubtitle,
                                hasSucceeded = phase.savedSubtitleFileName != null && phase.subtitleError == null,
                                hasError = phase.subtitleError != null,
                                loadingLabel = null,
                                successLabel = saveSrtLabel,
                                errorLabel = saveSrtLabel,
                                resetKey = phase.selectedSubtitleLanguageCode
                            )
                            SdmMorphActionButton(
                                state = srtMorphState,
                                onClick = onDownloadSubtitleOnly,
                                idleLabel = saveSrtLabel,
                                idleIcon = Icons.Rounded.Download,
                                enabled = !phase.isDownloadingSubtitle && !phase.isEnqueuing,
                                style = SdmMorphButtonStyle.Outlined,
                                shape = RoundedCornerShape(10.dp),
                                minHeight = 32.dp,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                iconSize = 14.dp,
                                textStyle = MaterialTheme.typography.labelSmall
                            )
                        }
                    }

                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(
                            items = phase.video.subtitles,
                            key = { it.languageCode }
                        ) { track ->
                            val isSelected = phase.selectedSubtitleLanguageCode == track.languageCode
                            val chipLabel = if (track.languageName.equals(track.languageCode, ignoreCase = true)) {
                                track.languageCode.uppercase(Locale.US)
                            } else {
                                "${track.languageName} (${track.languageCode})"
                            }
                            FilterChip(
                                selected = isSelected,
                                onClick = { onSelectSubtitleLanguage(track.languageCode) },
                                enabled = !phase.isEnqueuing && !phase.isDownloadingSubtitle,
                                label = {
                                    Text(
                                        text = chipLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }

                    if (phase.selectedSubtitleTrack != null) {
                        Text(
                            text = stringResource(R.string.extractor_subtitle_auto_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    val subError = phase.subtitleError
                    val savedFileName = phase.savedSubtitleFileName
                    if (subError != null) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(VideoExtractorTestTags.SUBTITLE_STATUS_BANNER),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            border = BorderStroke(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = stringResource(
                                        R.string.extractor_subtitle_failed_inline,
                                        subError
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else if (savedFileName != null && !phase.isDownloadingSubtitle) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(VideoExtractorTestTags.SUBTITLE_STATUS_BANNER),
                            shape = RoundedCornerShape(10.dp),
                            color = SdmTheme.colors.successContainer,
                            border = BorderStroke(
                                width = 1.dp,
                                color = SdmTheme.colors.success.copy(alpha = 0.45f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = SdmTheme.colors.success,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = stringResource(
                                        R.string.extractor_subtitle_saved_inline,
                                        savedFileName
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = SdmTheme.colors.onSuccessContainer,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        phase.enqueueError?.let { errorMsg ->
            Text(
                text = errorMsg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        // Primary Download Now + Schedule + Save for Later Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onSaveForLater,
                enabled = !phase.isEnqueuing,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(VideoExtractorTestTags.SAVE_FOR_LATER_BUTTON),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.BookmarkAdd,
                    contentDescription = stringResource(R.string.extractor_save_for_later),
                    modifier = Modifier.size(18.dp)
                )
                if (onScheduleClick == null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.extractor_save_for_later),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (onScheduleClick != null) {
                OutlinedButton(
                    onClick = onScheduleClick,
                    enabled = !phase.isEnqueuing,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = stringResource(R.string.action_schedule),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Button(
                onClick = onDownloadNow,
                enabled = !phase.isEnqueuing,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag(VideoExtractorTestTags.DOWNLOAD_NOW_BUTTON),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (phase.isEnqueuing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.extractor_download_now),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistReadySection(
    phase: ExtractorPhase.PlaylistReady,
    thumbnailClient: OkHttpClient?,
    onOpenQualityPicker: () -> Unit,
    onToggleItem: (String) -> Unit,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    onLoadMore: () -> Unit,
    onDownloadSelected: () -> Unit,
    onSaveSelectedForLater: () -> Unit,
    onScheduleSelectedClick: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Playlist Header Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = SdmTheme.cardBorder
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = phase.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val countSubtitle = if (phase.totalCount != null && phase.totalCount > phase.items.size) {
                            stringResource(
                                R.string.extractor_playlist_items_loaded,
                                phase.items.size,
                                phase.totalCount
                            )
                        } else {
                            stringResource(R.string.extractor_playlist_items_count, phase.items.size)
                        }
                        Text(
                            text = listOfNotNull(phase.uploader, countSubtitle).joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Shared Quality Selector + Select All / Deselect All row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onOpenQualityPicker)
                            .testTag(VideoExtractorTestTags.QUALITY_SELECTOR_ROW),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = SdmTheme.cardBorder
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = presetDisplayName(phase.selectedPreset),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    TextButton(
                        onClick = {
                            if (phase.allSelected) onDeselectAll() else onSelectAll()
                        },
                        modifier = Modifier.testTag(VideoExtractorTestTags.PLAYLIST_SELECT_ALL)
                    ) {
                        Text(
                            text = if (phase.allSelected) {
                                stringResource(R.string.extractor_playlist_deselect_all)
                            } else {
                                stringResource(R.string.extractor_playlist_select_all)
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Scrollable Playlist Items Checklist
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(
                items = phase.items,
                key = { "${it.index}_${it.id}" },
                contentType = { "playlist_item" }
            ) { item ->
                val isSelected = item.id in phase.selectedIds
                PlaylistItemRow(
                    item = item,
                    isSelected = isSelected,
                    thumbnailClient = thumbnailClient,
                    onClick = { onToggleItem(item.id) }
                )
            }

            if (phase.hasMore) {
                item(
                    key = "playlist_load_more",
                    contentType = "playlist_load_more"
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        phase.loadMoreError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                        FilledTonalButton(
                            onClick = onLoadMore,
                            enabled = !phase.isLoadingMore,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .testTag(VideoExtractorTestTags.PLAYLIST_LOAD_MORE),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            if (phase.isLoadingMore) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.extractor_playlist_loading_more))
                            } else {
                                Text(
                                    text = stringResource(R.string.extractor_playlist_load_more),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            } else if (phase.reachedItemCap) {
                item(
                    key = "playlist_cap_notice",
                    contentType = "playlist_cap_notice"
                ) {
                    Text(
                        text = stringResource(
                            R.string.extractor_playlist_cap_reached,
                            VideoExtractorViewModel.MAX_PLAYLIST_ITEMS_LOADED
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                }
            }
        }

        phase.enqueueError?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        // Bottom CTA row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onSaveSelectedForLater,
                enabled = phase.selectedCount > 0 && !phase.isEnqueuing,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.BookmarkAdd,
                    contentDescription = stringResource(R.string.extractor_save_for_later),
                    modifier = Modifier.size(18.dp)
                )
            }

            if (onScheduleSelectedClick != null) {
                OutlinedButton(
                    onClick = onScheduleSelectedClick,
                    enabled = phase.selectedCount > 0 && !phase.isEnqueuing,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = stringResource(R.string.action_schedule),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Button(
                onClick = onDownloadSelected,
                enabled = phase.selectedCount > 0 && !phase.isEnqueuing,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag(VideoExtractorTestTags.PLAYLIST_DOWNLOAD_SELECTED),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (phase.isEnqueuing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            R.string.extractor_playlist_download_selected,
                            phase.selectedCount
                        ),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistItemRow(
    item: ExtractedPlaylistItem,
    isSelected: Boolean,
    thumbnailClient: OkHttpClient?,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = if (isSelected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
        } else {
            SdmTheme.cardBorder
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(76.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            ) {
                AsyncThumbnailImage(
                    url = item.thumbnailUrl,
                    client = thumbnailClient,
                    modifier = Modifier.fillMaxSize()
                )
                item.durationSec?.takeIf { it > 0L }?.let { seconds ->
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp),
                        shape = RoundedCornerShape(4.dp),
                        color = Color.Black.copy(alpha = 0.78f)
                    ) {
                        Text(
                            text = formatDurationSec(seconds),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                item.uploader?.takeIf { it.isNotBlank() }?.let { channel ->
                    Text(
                        text = channel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Checkbox(
                checked = isSelected,
                onCheckedChange = { onClick() }
            )
        }
    }
}

@Composable
private fun PhotoGalleryReadySection(
    phase: ExtractorPhase.PhotoGalleryReady,
    thumbnailClient: OkHttpClient?,
    onToggleItem: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onDownloadSelected: () -> Unit,
    onDownloadAudio: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Post title / author + Select all / Clear controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val trimmedTitle = phase.gallery.title.trim()
                Text(
                    text = trimmedTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val formattedAuthor = phase.gallery.author
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { if (it.startsWith("@")) it else "@$it" }
                val showAuthorSubtitle = formattedAuthor != null &&
                    !formattedAuthor.equals(trimmedTitle, ignoreCase = true) &&
                    !formattedAuthor.removePrefix("@").equals(trimmedTitle.removePrefix("@"), ignoreCase = true)
                if (showAuthorSubtitle) {
                    Text(
                        text = formattedAuthor,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = if (phase.allSelected) onClearSelection else onSelectAll,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (phase.allSelected) {
                                R.string.extractor_photo_clear_selection
                            } else {
                                R.string.extractor_playlist_select_all
                            }
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Scrollable 2-column thumbnail grid with selection checkboxes
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
                .testTag(VideoExtractorTestTags.PHOTO_GALLERY_GRID),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(
                items = phase.gallery.items,
                key = { _, item -> item.id }
            ) { index, item ->
                PhotoGalleryGridCard(
                    index = index + 1,
                    item = item,
                    isSelected = item.id in phase.selectedIds,
                    headers = phase.gallery.httpHeaders,
                    thumbnailClient = thumbnailClient,
                    onClick = { onToggleItem(item.id) }
                )
            }
        }

        phase.enqueueError?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        // Optional background audio CTA for TikTok Photo Mode slideshows
        if (phase.gallery.backgroundAudio != null) {
            OutlinedButton(
                onClick = onDownloadAudio,
                enabled = !phase.isEnqueuingAudio && !phase.isEnqueuing,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .testTag(VideoExtractorTestTags.PHOTO_DOWNLOAD_AUDIO),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (phase.isEnqueuingAudio) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.AudioFile,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.extractor_photo_download_audio),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Primary CTA: Download selected (N)
        Button(
            onClick = onDownloadSelected,
            enabled = phase.selectedCount > 0 && !phase.isEnqueuing,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(VideoExtractorTestTags.PHOTO_DOWNLOAD_SELECTED),
            shape = RoundedCornerShape(12.dp)
        ) {
            if (phase.isEnqueuing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.extractor_photo_download_selected, phase.selectedCount),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PhotoGalleryGridCard(
    index: Int,
    item: ExtractedPhotoItem,
    isSelected: Boolean,
    headers: Map<String, String>,
    thumbnailClient: OkHttpClient?,
    onClick: () -> Unit
) {
    val borderStroke = if (isSelected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else {
        SdmTheme.cardBorder
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.85f)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = borderStroke
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AsyncThumbnailImage(
                url = item.thumbnailUrl ?: item.imageUrl,
                client = thumbnailClient,
                headers = headers,
                isPhotoPlaceholder = !item.isVideo,
                modifier = Modifier.fillMaxSize()
            )

            // Slide number badge (top-start)
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.6f)
            ) {
                Text(
                    text = index.toString(),
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            if (item.isVideo) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.65f)
                ) {
                    Text(
                        text = stringResource(R.string.extractor_photo_slide_video_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            // Selection checkbox badge (top-end)
            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp),
                shape = CircleShape,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    Color.Black.copy(alpha = 0.45f)
                },
                border = if (!isSelected) BorderStroke(1.5.dp, Color.White.copy(alpha = 0.85f)) else null
            ) {
                if (isSelected) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtractorErrorSection(
    phase: ExtractorPhase.Error,
    mediaHint: ExtractorMediaHint,
    onOpenInSpeedBrowser: () -> Unit,
    onRetry: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = SdmTheme.cardBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    val titleRes = resolveExtractorErrorTitleRes(phase, mediaHint)
                    val messageText = if (phase.isTikTokPhotoMode) {
                        stringResource(R.string.extractor_tiktok_photo_desc)
                    } else {
                        stringResource(
                            YtDlpErrorSanitizer.descriptionResFor(
                                kind = phase.errorKind,
                                platform = phase.errorPlatform
                            )
                        )
                    }
                    Text(
                        text = stringResource(titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = messageText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (phase.canOpenInBrowser) {
                Button(
                    onClick = onOpenInSpeedBrowser,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(VideoExtractorTestTags.ERROR_OPEN_BROWSER_BUTTON),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.extractor_error_open_browser),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (phase.showRetry && !phase.isTikTokPhotoMode) {
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(VideoExtractorTestTags.ERROR_RETRY_BUTTON),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.browser_error_retry))
                }
            }
        }
    }
}

@Composable
private fun UnsupportedAbiSection(
    onOpenInSpeedBrowser: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = SdmTheme.cardBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.extractor_unsupported_abi_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.extractor_unsupported_abi_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onOpenInSpeedBrowser,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(VideoExtractorTestTags.ERROR_OPEN_BROWSER_BUTTON),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Public,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.extractor_error_open_browser))
            }
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    }
}

@Composable
private fun SingleVideoQualityDialog(
    options: List<QualityOptionUiModel>,
    selectedPreset: MediaQualityPreset,
    onSelect: (MediaQualityPreset) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(VideoExtractorTestTags.QUALITY_DIALOG),
        title = {
            Text(
                text = stringResource(R.string.extractor_quality_dialog_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                options.forEachIndexed { index, option ->
                    if (index > 0) {
                        HorizontalDivider(color = SdmTheme.dividerColor)
                    }
                    val isSelected = option.preset == selectedPreset
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelect(option.preset) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { onSelect(option.preset) }
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = presetDisplayName(option.preset),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                            )
                            val metaParts = buildList {
                                add(option.summaryBadge)
                                if (option.preset != MediaQualityPreset.AUDIO_ONLY) {
                                    option.codecSummary?.let { add(it) }
                                }
                                option.estimatedBytes?.takeIf { it > 0L }?.let {
                                    add(FormatUtils.formatBytes(it))
                                }
                            }
                            Text(
                                text = metaParts.joinToString(" • "),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun PlaylistQualityDialog(
    selectedPreset: MediaQualityPreset,
    onSelect: (MediaQualityPreset) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(VideoExtractorTestTags.QUALITY_DIALOG),
        title = {
            Text(
                text = stringResource(R.string.extractor_quality_dialog_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                VideoExtractorViewModel.PLAYLIST_PRESETS.forEachIndexed { index, preset ->
                    if (index > 0) {
                        HorizontalDivider(color = SdmTheme.dividerColor)
                    }
                    val isSelected = preset == selectedPreset
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelect(preset) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { onSelect(preset) }
                        )
                        Text(
                            text = if (preset == MediaQualityPreset.AUDIO_ONLY) {
                                stringResource(R.string.extractor_quality_audio_only_native)
                            } else {
                                presetDisplayName(preset)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
fun presetDisplayName(preset: MediaQualityPreset): String = when (preset) {
    MediaQualityPreset.BEST_QUALITY -> stringResource(R.string.extractor_quality_best)
    MediaQualityPreset.MOST_COMPATIBLE -> stringResource(R.string.extractor_quality_compatible)
    MediaQualityPreset.UP_TO_2160P -> stringResource(R.string.extractor_quality_up_to, 2160)
    MediaQualityPreset.UP_TO_1440P -> stringResource(R.string.extractor_quality_up_to, 1440)
    MediaQualityPreset.UP_TO_1080P -> stringResource(R.string.extractor_quality_up_to, 1080)
    MediaQualityPreset.UP_TO_720P -> stringResource(R.string.extractor_quality_up_to, 720)
    MediaQualityPreset.UP_TO_480P -> stringResource(R.string.extractor_quality_up_to, 480)
    MediaQualityPreset.UP_TO_360P -> stringResource(R.string.extractor_quality_up_to, 360)
    MediaQualityPreset.AUDIO_ONLY -> stringResource(R.string.extractor_quality_audio_only)
}

internal fun resolveEffectiveMediaHint(uiState: VideoExtractorUiState): ExtractorMediaHint {
    val fallbackHint = when {
        uiState.sourceUrl.isNotBlank() -> uiState.mediaHint
        uiState.phase is ExtractorPhase.LookingUp -> ExtractorMediaHint.fromUrl(uiState.phase.url)
        uiState.phase is ExtractorPhase.Error -> ExtractorMediaHint.fromUrl(uiState.phase.url)
        else -> uiState.mediaHint
    }
    return when (val phase = uiState.phase) {
        is ExtractorPhase.PhotoGalleryReady ->
            if (phase.includesVideoSlides) ExtractorMediaHint.MEDIA else ExtractorMediaHint.PHOTO
        is ExtractorPhase.PlaylistScopeChoice,
        is ExtractorPhase.SingleVideoReady,
        is ExtractorPhase.PlaylistReady -> ExtractorMediaHint.VIDEO
        is ExtractorPhase.Error ->
            if (phase.isTikTokPhotoMode) ExtractorMediaHint.PHOTO else fallbackHint
        ExtractorPhase.Idle,
        ExtractorPhase.UnsupportedAbi,
        ExtractorPhase.InstallRequired,
        is ExtractorPhase.LookingUp -> fallbackHint
    }
}

@StringRes
internal fun resolveExtractorHeaderTitleRes(mediaHint: ExtractorMediaHint): Int = when (mediaHint) {
    ExtractorMediaHint.PHOTO -> R.string.extractor_photo_sheet_title
    ExtractorMediaHint.MEDIA -> R.string.extractor_media_sheet_title
    ExtractorMediaHint.VIDEO -> R.string.extractor_sheet_title
}

internal fun resolveExtractorHeaderIcon(mediaHint: ExtractorMediaHint): ImageVector = when (mediaHint) {
    ExtractorMediaHint.PHOTO -> Icons.Rounded.PhotoLibrary
    ExtractorMediaHint.MEDIA -> Icons.Rounded.Download
    ExtractorMediaHint.VIDEO -> Icons.Rounded.SmartDisplay
}

internal fun resolveLookingUpCopyRes(mediaHint: ExtractorMediaHint): Pair<Int, Int> = when (mediaHint) {
    ExtractorMediaHint.PHOTO ->
        R.string.extractor_lookup_photos_title to R.string.extractor_lookup_photos_subtitle
    ExtractorMediaHint.MEDIA ->
        R.string.extractor_lookup_media_title to R.string.extractor_lookup_media_subtitle
    ExtractorMediaHint.VIDEO ->
        R.string.extractor_lookup_title to R.string.extractor_lookup_subtitle
}

@StringRes
internal fun resolveGalleryCountBadgeRes(phase: ExtractorPhase.PhotoGalleryReady): Int {
    val count = phase.gallery.items.size
    return if (phase.includesVideoSlides) {
        if (count == 1) R.string.extractor_media_count_single else R.string.extractor_media_count_plural
    } else {
        if (count == 1) R.string.extractor_photo_count_single else R.string.extractor_photo_count_plural
    }
}

@StringRes
internal fun resolveExtractorErrorTitleRes(
    phase: ExtractorPhase.Error,
    mediaHint: ExtractorMediaHint
): Int {
    if (phase.isTikTokPhotoMode) {
        return R.string.extractor_tiktok_photo_title
    }
    if (phase.errorKind == SanitizedExtractorErrorKind.GENERIC) {
        return when (mediaHint) {
            ExtractorMediaHint.PHOTO -> R.string.extractor_error_photos_title
            ExtractorMediaHint.MEDIA -> R.string.extractor_error_generic_title
            ExtractorMediaHint.VIDEO -> R.string.extractor_error_video_title
        }
    }
    return YtDlpErrorSanitizer.titleResFor(
        kind = phase.errorKind,
        platform = phase.errorPlatform
    )
}

fun formatExtractorEnqueuedMessage(
    resources: Resources,
    event: VideoExtractorEvent.DownloadEnqueued
): String = when {
    event.isPhotoGallery && event.includesVideoSlides && event.startImmediately ->
        resources.getString(R.string.extractor_snackbar_media_started, event.count)
    event.isPhotoGallery && event.includesVideoSlides ->
        resources.getString(R.string.extractor_snackbar_media_saved, event.count)
    event.isPhotoGallery && event.startImmediately ->
        resources.getString(R.string.extractor_snackbar_photos_started, event.count)
    event.isPhotoGallery ->
        resources.getString(R.string.extractor_snackbar_photos_saved, event.count)
    event.count > 1 && event.startImmediately ->
        resources.getString(R.string.extractor_snackbar_batch_started, event.count)
    event.count > 1 ->
        resources.getString(R.string.extractor_snackbar_batch_saved, event.count)
    event.startImmediately ->
        resources.getString(
            R.string.extractor_snackbar_started,
            event.firstFileName.orEmpty()
        )
    else ->
        resources.getString(
            R.string.extractor_snackbar_saved,
            event.firstFileName.orEmpty()
        )
}

internal fun formatDurationSec(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val hours = safe / 3600L
    val minutes = (safe % 3600L) / 60L
    val seconds = safe % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

internal object ExtractorThumbnailCache {
    private const val MAX_CACHE_BYTES = 6 * 1024 * 1024 // 6 MiB budget

    private val cache = object : LruCache<String, ImageBitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return (value.width * value.height * 4).coerceAtLeast(1)
        }
    }

    fun get(url: String): ImageBitmap? = synchronized(cache) { cache.get(url) }

    fun put(url: String, bitmap: ImageBitmap) {
        synchronized(cache) { cache.put(url, bitmap) }
    }

    fun clear() {
        synchronized(cache) { cache.evictAll() }
    }
}

private fun decodeSampledThumbnail(
    bytes: ByteArray,
    maxWidthPx: Int = 512,
    maxHeightPx: Int = 288
): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val srcWidth = bounds.outWidth
    val srcHeight = bounds.outHeight
    if (srcWidth <= 0 || srcHeight <= 0) return null

    var sampleSize = 1
    val halfWidth = srcWidth / 2
    val halfHeight = srcHeight / 2
    while ((halfWidth / sampleSize) >= maxWidthPx && (halfHeight / sampleSize) >= maxHeightPx) {
        sampleSize *= 2
    }

    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize.coerceAtLeast(1)
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)?.asImageBitmap()
}

@Composable
private fun AsyncThumbnailImage(
    url: String?,
    client: OkHttpClient?,
    modifier: Modifier = Modifier,
    headers: Map<String, String> = emptyMap(),
    isPhotoPlaceholder: Boolean = false
) {
    var bitmap by remember(url) {
        mutableStateOf(url?.let { ExtractorThumbnailCache.get(it) })
    }

    LaunchedEffect(url, client, headers) {
        val cleanUrl = url?.trim()?.takeIf {
            it.startsWith("http://", ignoreCase = true) ||
                it.startsWith("https://", ignoreCase = true)
        } ?: return@LaunchedEffect
        if (bitmap != null || client == null) return@LaunchedEffect

        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val reqBuilder = Request.Builder().url(cleanUrl).get()
                for ((k, v) in headers) {
                    val key = k.trim()
                    val value = v.trim()
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        runCatching { reqBuilder.header(key, value) }
                    }
                }
                client.newCall(reqBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val bytes = response.body?.bytes() ?: return@use null
                    if (bytes.isEmpty() || bytes.size > 6 * 1024 * 1024) return@use null
                    decodeSampledThumbnail(bytes)
                }
            }.getOrNull()
        }
        if (loaded != null) {
            ExtractorThumbnailCache.put(cleanUrl, loaded)
            bitmap = loaded
        }
    }

    val currentBitmap = bitmap
    if (currentBitmap != null) {
        Image(
            bitmap = currentBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.background(
                Brush.linearGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                )
            ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isPhotoPlaceholder) Icons.Rounded.Image else Icons.Rounded.PlayCircleOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(28.dp)
            )
        }
    }
}
