package com.sdm.speeddownloadmanager.browser

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Sd
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import java.util.Locale

private enum class DetectedMediaFilter {
    ALL,
    VIDEO,
    AUDIO,
    SUBTITLES,
    FILES,
    IMAGES;

    fun matches(item: DetectedMediaItem): Boolean = when (this) {
        ALL -> true
        VIDEO -> (!item.isAudioHls && (item.isHls || item.isDash)) ||
            item.detectedType == DetectedMediaType.DIRECT_VIDEO ||
            item.category == MediaCategory.VIDEO
        AUDIO -> item.isAudioHls ||
            item.detectedType == DetectedMediaType.DIRECT_AUDIO ||
            item.category == MediaCategory.AUDIO
        SUBTITLES -> item.isSubtitle
        FILES -> !item.isHls && !item.isDash && !item.isSubtitle && (
            item.category == MediaCategory.ARCHIVE ||
                item.category == MediaCategory.APK ||
                item.category == MediaCategory.DOCUMENT ||
                item.category == MediaCategory.BINARY
            )
        IMAGES -> item.category == MediaCategory.IMAGE
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetectedMediaBottomSheet(
    items: List<DetectedMediaItem>,
    onDismiss: () -> Unit,
    onDownloadItem: (DetectedMediaItem) -> Unit,
    onDownloadSubtitleAsSrt: ((DetectedMediaItem) -> Unit)? = null,
    onDownloadBatch: (List<DetectedMediaItem>) -> Unit = {},
    onClearAll: () -> Unit,
    onSheetOpened: () -> Unit = {},
    onPeekZipItem: ((DetectedMediaItem) -> Unit)? = null,
    onCopyUrl: (String) -> Unit = {},
    onOpenInNewTab: (String) -> Unit = {},
    isReAuthMode: Boolean = false,
    extractorPlatformUrl: String? = null,
    onExtractPageVideo: (() -> Unit)? = null,
    onTryExtractPage: (() -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedFilter by remember { mutableStateOf(DetectedMediaFilter.ALL) }
    var isMultiSelectMode by remember { mutableStateOf(false) }
    var selectedUrls by remember { mutableStateOf(emptySet<String>()) }

    // Prune stale selections if items change or get cleared
    LaunchedEffect(items) {
        val currentUrls = items.map { it.url }.toSet()
        selectedUrls = selectedUrls.intersect(currentUrls)
        if (items.isEmpty()) {
            isMultiSelectMode = false
        }
    }

    LaunchedEffect(Unit) {
        onSheetOpened()
    }

    val filteredItems = remember(items, selectedFilter) {
        MediaSniffer.sortDetectedMediaItems(items.filter { selectedFilter.matches(it) })
    }

    val countsByFilter = remember(items) {
        DetectedMediaFilter.entries.associateWith { filter ->
            items.count { filter.matches(it) }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
        ) {
            // Sheet Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.detected_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (items.isEmpty()) {
                            stringResource(R.string.detected_empty_subtitle)
                        } else {
                            stringResource(R.string.detected_count_subtitle, items.size)
                        },
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (items.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!isReAuthMode && (items.size > 1 || isMultiSelectMode)) {
                            TextButton(
                                onClick = {
                                    isMultiSelectMode = !isMultiSelectMode
                                    if (!isMultiSelectMode) {
                                        selectedUrls = emptySet()
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Checklist,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (isMultiSelectMode) {
                                        stringResource(R.string.detected_multi_done)
                                    } else {
                                        stringResource(R.string.detected_multi_select)
                                    }
                                )
                            }
                        }

                        TextButton(
                            onClick = {
                                isMultiSelectMode = false
                                selectedUrls = emptySet()
                                onClearAll()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(stringResource(R.string.action_clear))
                        }
                    }
                }
            }

            // Optional top action for supported video platforms (never shown on iframe/streaming sites)
            if (!isReAuthMode && !extractorPlatformUrl.isNullOrBlank() && onExtractPageVideo != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    onClick = onExtractPageVideo,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SmartDisplay,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.browser_detected_extract_page_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = stringResource(R.string.browser_detected_extract_page_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Category Filter Chips (All, Video, Audio, Files/Archives, Images)
            if (items.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DetectedMediaFilter.entries.forEach { filter ->
                        val count = countsByFilter[filter] ?: 0
                        val baseLabel = when (filter) {
                            DetectedMediaFilter.ALL -> stringResource(R.string.detected_filter_all)
                            DetectedMediaFilter.VIDEO -> stringResource(R.string.detected_filter_video)
                            DetectedMediaFilter.AUDIO -> stringResource(R.string.detected_filter_audio)
                            DetectedMediaFilter.SUBTITLES -> stringResource(R.string.detected_filter_subtitles)
                            DetectedMediaFilter.FILES -> stringResource(R.string.detected_filter_files)
                            DetectedMediaFilter.IMAGES -> stringResource(R.string.detected_filter_images)
                        }
                        val chipLabel = if (count > 0) "$baseLabel ($count)" else baseLabel

                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = {
                                Text(
                                    text = chipLabel,
                                    style = MaterialTheme.typography.labelMedium.tabular(),
                                    maxLines = 1
                                )
                            }
                        )
                    }
                }

                // Multi-Select Quick Select All / Deselect All Row
                AnimatedVisibility(
                    visible = isMultiSelectMode && filteredItems.isNotEmpty(),
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    val visibleUrls = remember(filteredItems) {
                        filteredItems.map { it.url }.toSet()
                    }
                    val allVisibleSelected = visibleUrls.isNotEmpty() && visibleUrls.all { it in selectedUrls }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = {
                                selectedUrls = if (allVisibleSelected) {
                                    selectedUrls - visibleUrls
                                } else {
                                    selectedUrls + visibleUrls
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = if (allVisibleSelected) {
                                    stringResource(R.string.detected_deselect_all)
                                } else {
                                    stringResource(R.string.detected_select_all)
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(10.dp))

            if (items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.TravelExplore,
                            contentDescription = null,
                            modifier = Modifier.size(44.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                        Text(
                            text = stringResource(R.string.detected_empty_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = stringResource(R.string.detected_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        if (!isReAuthMode) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                )
                            ) {
                                Text(
                                    text = stringResource(R.string.detected_empty_encrypted_tip),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                            if (onTryExtractPage != null) {
                                OutlinedButton(
                                    onClick = onTryExtractPage,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SmartDisplay,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.detected_empty_try_extract))
                                }
                            }
                        }
                    }
                }
            } else if (filteredItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.detected_filter_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 8.dp)
                ) {
                    items(
                        items = filteredItems,
                        key = { it.url },
                        contentType = {
                            when {
                                it.isHls || it.isDash -> "stream"
                                it.isSubtitle -> "subtitle"
                                else -> "file"
                            }
                        }
                    ) { media ->
                        val isZipItem = !isReAuthMode &&
                            onPeekZipItem != null &&
                            (media.extension.equals("zip", ignoreCase = true) || FormatUtils.isZipUrl(media.url))
                        val isSelected = media.url in selectedUrls

                        val canConvertToSrt = !isReAuthMode &&
                            onDownloadSubtitleAsSrt != null &&
                            media.isSubtitle &&
                            !media.extension.equals("srt", ignoreCase = true)

                        DetectedMediaRow(
                            item = media,
                            isMultiSelectMode = isMultiSelectMode,
                            isSelected = isSelected,
                            onToggleSelect = {
                                selectedUrls = if (isSelected) {
                                    selectedUrls - media.url
                                } else {
                                    selectedUrls + media.url
                                }
                            },
                            onDownloadClick = { onDownloadItem(media) },
                            onDownloadSubtitleAsSrtClick = if (canConvertToSrt) {
                                { onDownloadSubtitleAsSrt(media) }
                            } else {
                                null
                            },
                            onPeekZipClick = if (isZipItem) {
                                { onPeekZipItem(media) }
                            } else {
                                null
                            },
                            onCopyUrlClick = { onCopyUrl(media.url) },
                            onOpenInNewTabClick = if (!media.isHls && !media.isDash) {
                                { onOpenInNewTab(media.url) }
                            } else {
                                null
                            }
                        )
                    }
                }
            }

            // Sticky Batch Download CTA when items are selected
            AnimatedVisibility(
                visible = isMultiSelectMode && selectedUrls.isNotEmpty(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            val chosen = items.filter { it.url in selectedUrls }
                            if (chosen.isNotEmpty()) {
                                isMultiSelectMode = false
                                selectedUrls = emptySet()
                                onDownloadBatch(chosen)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.detected_download_selected, selectedUrls.size),
                            style = MaterialTheme.typography.labelLarge.tabular(),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetectedMediaRow(
    item: DetectedMediaItem,
    isMultiSelectMode: Boolean,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onDownloadClick: () -> Unit,
    onDownloadSubtitleAsSrtClick: (() -> Unit)? = null,
    onPeekZipClick: (() -> Unit)? = null,
    onCopyUrlClick: () -> Unit,
    onOpenInNewTabClick: (() -> Unit)? = null
) {
    val isHls = item.isHls
    val isDash = item.isDash
    val isSubtitle = item.isSubtitle
    val subtitleText = remember(item.suggestedTitle, item.fileName, item.domain) {
        if (!item.suggestedTitle.isNullOrBlank()) {
            "${item.fileName} • ${item.domain}"
        } else {
            item.domain
        }
    }

    OutlinedCard(
        onClick = {
            if (isMultiSelectMode) {
                onToggleSelect()
            } else {
                onDownloadClick()
            }
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        border = if (isMultiSelectMode && isSelected) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            SdmTheme.cardBorder
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isMultiSelectMode) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onToggleSelect() }
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) {
                        Icon(
                            imageVector = categoryIcon(item.category),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(10.dp)
                                .size(20.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = item.displayTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (!isMultiSelectMode) {
                    FilledTonalButton(
                        onClick = onDownloadClick,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.action_download),
                            maxLines = 1
                        )
                    }
                }
            }

            // Metadata Badges Row + Per-Item Quick Actions (Copy URL & Open in New Tab)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    when {
                        item.isAudioHls -> {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest
                            ) {
                                Text(
                                    text = stringResource(R.string.detected_hls_audio_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }

                        isHls -> {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = stringResource(R.string.detected_hls_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                            if (item.isMasterPlaylist) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = stringResource(R.string.detected_master_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }

                        isDash -> {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = stringResource(R.string.media_category_dash),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }

                        isSubtitle -> {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest
                            ) {
                                Text(
                                    text = item.extension.uppercase(Locale.US),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                            val langBadge = item.languageLabel?.takeIf { it.isNotBlank() }
                            if (langBadge != null) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = langBadge,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }

                        else -> {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = item.extension.uppercase(Locale.US),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }

                    if (item.isDrmProtected) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = stringResource(R.string.detected_drm_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    val resolutionText = item.resolutionLabel?.takeIf { it.isNotBlank() }
                    if (resolutionText != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primary
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = resolutionChipIcon(resolutionText),
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = MaterialTheme.colorScheme.onPrimary
                                )
                                Text(
                                    text = resolutionText,
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    val sizeDisplay = when {
                        !item.sizeRangeLabel.isNullOrBlank() -> item.sizeRangeLabel
                        item.fileSizeBytes != null && item.fileSizeBytes > 0L -> {
                            val prefix = if (item.isEstimatedSize) "~" else ""
                            "$prefix${FormatUtils.formatBytes(item.fileSizeBytes)}"
                        }
                        else -> null
                    }
                    if (sizeDisplay != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Storage,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = sizeDisplay,
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    val duration = item.durationSeconds
                    if (duration != null && duration > 0.0) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Schedule,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = FormatUtils.formatDuration(duration, FormatUtils.currentLocale()),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    if (item.isMetadataLoading) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 2.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(11.dp),
                                strokeWidth = 1.5.dp
                            )
                            Text(
                                text = stringResource(R.string.detected_checking_size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (!isMultiSelectMode) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        IconButton(
                            onClick = onCopyUrlClick,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(R.string.cd_detected_copy_url),
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (onOpenInNewTabClick != null) {
                            IconButton(
                                onClick = onOpenInNewTabClick,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = stringResource(R.string.cd_detected_open_tab),
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (!isMultiSelectMode && onDownloadSubtitleAsSrtClick != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDownloadClick,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.detected_subtitle_download_original),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FilledTonalButton(
                        onClick = onDownloadSubtitleAsSrtClick,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Subtitles,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.detected_subtitle_download_srt),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (!isMultiSelectMode && onPeekZipClick != null) {
                OutlinedButton(
                    onClick = onPeekZipClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderZip,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_peek_zip))
                }
            }
        }
    }
}

private val RESOLUTION_P_REGEX = Regex("(\\d+)p", RegexOption.IGNORE_CASE)
private val RESOLUTION_DIM_REGEX = Regex("\\d+\\s*[x\u00D7]\\s*(\\d+)", RegexOption.IGNORE_CASE)

private fun resolutionChipIcon(resolutionLabel: String): ImageVector {
    val lower = resolutionLabel.lowercase(Locale.US)
    if (lower.contains("kualitas") ||
        lower.contains("qualit") ||
        lower.contains("master") ||
        lower.contains("live") ||
        lower.contains("mbps") ||
        lower.contains("kbps") ||
        lower.contains('\u2013') ||
        lower.contains('-')
    ) {
        return Icons.Rounded.Tune
    }
    val height = RESOLUTION_P_REGEX.findAll(resolutionLabel)
        .mapNotNull { it.groupValues.getOrNull(1)?.toIntOrNull() }
        .maxOrNull()
        ?: RESOLUTION_DIM_REGEX.find(resolutionLabel)?.groupValues?.getOrNull(1)?.toIntOrNull()
    return when {
        height != null && height >= 720 -> Icons.Rounded.Hd
        height != null -> Icons.Rounded.Sd
        else -> Icons.Rounded.Tune
    }
}

private fun categoryIcon(category: MediaCategory): ImageVector = when (category) {
    MediaCategory.HLS -> Icons.Rounded.Movie
    MediaCategory.HLS_AUDIO -> Icons.Rounded.AudioFile
    MediaCategory.DASH -> Icons.Rounded.Movie
    MediaCategory.VIDEO -> Icons.Rounded.Movie
    MediaCategory.AUDIO -> Icons.Rounded.AudioFile
    MediaCategory.SUBTITLE -> Icons.Rounded.Subtitles
    MediaCategory.ARCHIVE -> Icons.Rounded.FolderZip
    MediaCategory.APK -> Icons.Rounded.Android
    MediaCategory.DOCUMENT -> Icons.Rounded.Description
    MediaCategory.IMAGE -> Icons.Rounded.Image
    MediaCategory.BINARY -> Icons.AutoMirrored.Rounded.InsertDriveFile
}
