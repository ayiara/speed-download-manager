package com.sdm.speeddownloadmanager.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import com.sdm.speeddownloadmanager.util.ChecksumParseResult
import com.sdm.speeddownloadmanager.util.ChecksumValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Locale

private data class ComputedChecksums(
    val sha256: String,
    val md5: String
)

private sealed interface ChecksumUiState {
    data object Idle : ChecksumUiState
    data object Computing : ChecksumUiState
    data class Success(val result: ComputedChecksums) : ChecksumUiState
    data object Error : ChecksumUiState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadDetailSheet(
    downloadId: Long,
    itemProvider: () -> DownloadItemUiModel?,
    onDismiss: () -> Unit,
    onOpenCompletedClick: (DownloadItemUiModel) -> Unit,
    onRetryClick: ((Long) -> Unit)? = null,
    onRefreshUrlClick: ((Long) -> Unit)? = null,
    onSmartReAuthClick: ((Long) -> Unit)? = null,
    onScheduleClick: ((Long) -> Unit)? = null,
    onCancelScheduleClick: ((Long) -> Unit)? = null,
    onStartScheduledNowClick: ((Long) -> Unit)? = null,
    onPriorityChange: ((Long, Int) -> Unit)? = null,
    onTaskSpeedLimitChange: ((Long, Int) -> Unit)? = null,
    onPreviewMediaClick: ((DownloadItemUiModel) -> Unit)? = null,
    scrollState: ScrollState = rememberScrollState()
) {
    // Keep sheetState and ModalBottomSheet isolated from high-frequency telemetry ticks:
    // only the inner DownloadDetailSheetContent reads itemProvider().
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 24.dp)
                .testTag(DETAIL_SHEET_SCROLL_COLUMN_TEST_TAG),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            DownloadDetailSheetContent(
                downloadId = downloadId,
                itemProvider = itemProvider,
                onDismiss = onDismiss,
                onOpenCompletedClick = onOpenCompletedClick,
                onRetryClick = onRetryClick,
                onRefreshUrlClick = onRefreshUrlClick,
                onSmartReAuthClick = onSmartReAuthClick,
                onScheduleClick = onScheduleClick,
                onCancelScheduleClick = onCancelScheduleClick,
                onStartScheduledNowClick = onStartScheduledNowClick,
                onPriorityChange = onPriorityChange,
                onTaskSpeedLimitChange = onTaskSpeedLimitChange,
                onPreviewMediaClick = onPreviewMediaClick
            )
        }
    }
}

@Composable
private fun DownloadDetailSheetContent(
    downloadId: Long,
    itemProvider: () -> DownloadItemUiModel?,
    onDismiss: () -> Unit,
    onOpenCompletedClick: (DownloadItemUiModel) -> Unit,
    onRetryClick: ((Long) -> Unit)?,
    onRefreshUrlClick: ((Long) -> Unit)?,
    onSmartReAuthClick: ((Long) -> Unit)?,
    onScheduleClick: ((Long) -> Unit)? = null,
    onCancelScheduleClick: ((Long) -> Unit)? = null,
    onStartScheduledNowClick: ((Long) -> Unit)? = null,
    onPriorityChange: ((Long, Int) -> Unit)? = null,
    onTaskSpeedLimitChange: ((Long, Int) -> Unit)? = null,
    onPreviewMediaClick: ((DownloadItemUiModel) -> Unit)? = null
) {
    val item = itemProvider()
    if (item == null) {
        LaunchedEffect(downloadId) {
            onDismiss()
        }
        return
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val urlCopiedToast = stringResource(R.string.detail_url_copied)
    val hashCopiedToast = stringResource(R.string.checksum_copied)
    val errorCopiedToast = stringResource(R.string.detail_error_copied)

    var checksumState by remember(item.id, item.exportedUri) {
        mutableStateOf<ChecksumUiState>(ChecksumUiState.Idle)
    }
    var expectedHashInput by remember(item.id, item.expectedChecksum) {
        mutableStateOf(item.expectedChecksum.orEmpty())
    }
    var technicalExpanded by remember(item.id) { mutableStateOf(false) }

    val formattedError = remember(item.errorMessage, item.status) {
        if (item.status == DownloadStatus.FAILED) {
            DownloadErrorFormatter.format(context, item.errorMessage)
        } else {
            null
        }
    }

    // Header: File name + Status (icon + label + semantic color) + Neutral Type badge
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.detail_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = item.fileName,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = statusContainerColor(item.status)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = statusDisplayIcon(item.status),
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = statusContentColor(item.status)
                    )
                    Text(
                        text = statusDisplayLabel(item.status),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = statusContentColor(item.status)
                    )
                }
            }

            val typeIcon = when (item.downloadType) {
                DownloadType.HLS -> Icons.Rounded.Movie
                DownloadType.DASH -> Icons.Rounded.Movie
                DownloadType.PAIRED_STREAM -> Icons.Rounded.Movie
                DownloadType.REMOTE_ZIP_ENTRY -> Icons.Rounded.FolderZip
                DownloadType.DIRECT -> Icons.Rounded.Bolt
            }
            val typeLabel = when (item.downloadType) {
                DownloadType.HLS -> stringResource(R.string.detail_type_hls)
                DownloadType.DASH -> stringResource(R.string.detail_type_dash)
                DownloadType.PAIRED_STREAM -> stringResource(R.string.detail_type_paired_stream)
                DownloadType.REMOTE_ZIP_ENTRY -> stringResource(R.string.detail_type_zip_entry)
                DownloadType.DIRECT -> stringResource(R.string.detail_type_direct)
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = typeIcon,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = typeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!item.expectedChecksum.isNullOrBlank()) {
                ChecksumStatusChip(
                    checksumStatus = item.checksumStatus,
                    downloadStatus = item.status
                )
            }
        }
    }

    if (item.status != DownloadStatus.COMPLETED && (onPriorityChange != null || onTaskSpeedLimitChange != null)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (onPriorityChange != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.priority_label),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val priorityOptions = listOf(
                                com.sdm.speeddownloadmanager.engine.DownloadPriority.HIGH to R.string.priority_high,
                                com.sdm.speeddownloadmanager.engine.DownloadPriority.NORMAL to R.string.priority_normal,
                                com.sdm.speeddownloadmanager.engine.DownloadPriority.LOW to R.string.priority_low
                            )
                            priorityOptions.forEach { (value, labelRes) ->
                                val selected = com.sdm.speeddownloadmanager.engine.DownloadPriority.normalize(item.priority) == value
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable { onPriorityChange(item.id, value) },
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHighest
                                    }
                                ) {
                                    Text(
                                        text = stringResource(labelRes),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                if (onPriorityChange != null && onTaskSpeedLimitChange != null) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    )
                }
                if (onTaskSpeedLimitChange != null) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.task_speed_limit_label),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val speedOptions = listOf(0, 512, 1024, 2048)
                            speedOptions.forEach { cap ->
                                val selected = item.speedLimitKbps == cap
                                val label = if (cap == 0) {
                                    stringResource(R.string.task_speed_limit_inherit)
                                } else {
                                    stringResource(R.string.task_speed_limit_value, cap)
                                }
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable { onTaskSpeedLimitChange(item.id, cap) },
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHighest
                                    }
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (item.status != DownloadStatus.COMPLETED && onScheduleClick != null) {
        val scheduledStart = item.scheduledAt
        val startClock = remember(scheduledStart) {
            scheduledStart?.let { formatScheduleClockShort(context, it) }
        }
        val endClock = remember(item.scheduleEndAt) {
            item.scheduleEndAt?.let { formatScheduleClockShort(context, it) }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = if (item.hasActiveSchedule) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            border = if (item.hasActiveSchedule) {
                BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
            } else {
                SdmTheme.cardBorder
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (item.hasActiveSchedule && startClock != null) {
                            if (endClock != null) {
                                stringResource(R.string.card_scheduled_window, startClock, endClock)
                            } else {
                                stringResource(R.string.card_scheduled_at, startClock)
                            }
                        } else {
                            stringResource(R.string.action_schedule_item)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (item.hasActiveSchedule) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                    Text(
                        text = stringResource(R.string.schedule_detail_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (item.hasActiveSchedule && onStartScheduledNowClick != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onStartScheduledNowClick(item.id)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.action_start_now))
                    }
                }
                FilledTonalButton(
                    onClick = {
                        onDismiss()
                        onScheduleClick(item.id)
                    },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (item.hasActiveSchedule) R.string.action_edit else R.string.action_schedule
                        ),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                if (item.hasActiveSchedule && onCancelScheduleClick != null) {
                    IconButton(
                        onClick = { onCancelScheduleClick(item.id) },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cancel,
                            contentDescription = stringResource(R.string.action_cancel_schedule),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }

    // Failed Recovery Card: Human-friendly error + Direct Retry / Refresh Link actions
    if (item.status == DownloadStatus.FAILED && formattedError != null) {
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
            colors = CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(18.dp),
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        text = formattedError.userMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (onRetryClick != null || onRefreshUrlClick != null) {
                    // Primary CTA spans the width; the secondary actions share one row with equal
                    // weight so `Smart Re-Auth` is never clipped by its neighbour's label length.
                    val showSmartReAuth = onSmartReAuthClick != null && SmartReAuthAffordance.isEligible(
                        sourcePageUrl = item.sourcePageUrl,
                        mediaUrl = item.url,
                        rawError = item.errorMessage
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (onRetryClick != null) {
                            Button(
                                onClick = {
                                    onDismiss()
                                    onRetryClick(item.id)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_retry_download),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (onRefreshUrlClick != null || showSmartReAuth) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (onRefreshUrlClick != null) {
                                    OutlinedButton(
                                        onClick = {
                                            onDismiss()
                                            onRefreshUrlClick(item.id)
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Link,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.action_refresh_link),
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (showSmartReAuth) {
                                    OutlinedButton(
                                        onClick = {
                                            onDismiss()
                                            onSmartReAuthClick(item.id)
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoFixHigh,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.action_smart_reauth),
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Live Transfer Telemetry (Speed Sparkline + 1DM+-style Per-Thread Progress Blocks)
    val displayBlocks = remember(
        item.threadBlocks,
        item.chunkProgresses,
        item.status,
        item.downloadType,
        item.configuredThreads,
        item.activeThreads,
        item.supportsRange,
        item.totalSegments,
        item.completedSegments,
        item.progressFraction
    ) {
        resolveDisplayThreadBlocks(item)
    }

    if (item.status == DownloadStatus.DOWNLOADING) {
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            ),
            colors = CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Speed,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.detail_live_telemetry_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Always-rendered download progress bar: determinate while the total byte count is
                // known, indeterminate until the server probe reports it. The sheet previously only
                // showed the sparkline + segment map, so a paired-stream download with no segment
                // counters had no visible progress bar at all.
                DownloadProgressBar(
                    fraction = item.progressFraction,
                    speedBytesPerSec = item.speedBytesPerSec,
                    etaSeconds = item.etaSeconds
                )

                DetailedSpeedSparkline(
                    samplesBps = item.speedHistoryBps,
                    currentSpeedBps = item.speedBytesPerSec,
                    etaSeconds = item.etaSeconds,
                    peakSpeedBps = item.peakSpeedBytesPerSec,
                    chartHeight = 88.dp
                )

                if (displayBlocks.isNotEmpty()) {
                    HorizontalDivider(color = SdmTheme.dividerColor)
                    DetailedSegmentMapCard(
                        threadBlocks = displayBlocks,
                        activeThreads = item.activeThreads,
                        isActive = true,
                        downloadType = item.downloadType,
                        status = item.status,
                        completedSegments = item.completedSegments,
                        totalSegments = item.totalSegments,
                        configuredThreads = item.configuredThreads,
                        supportsRange = item.supportsRange
                    )
                }
            }
        }
    } else if (item.status == DownloadStatus.PAUSED) {
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            border = SdmTheme.cardBorder,
            colors = CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                DownloadProgressBar(
                    fraction = item.progressFraction,
                    speedBytesPerSec = 0L,
                    etaSeconds = null
                )

                if (displayBlocks.isNotEmpty()) {
                    DetailedSegmentMapCard(
                        threadBlocks = displayBlocks,
                        activeThreads = 0,
                        isActive = false,
                        downloadType = item.downloadType,
                        status = item.status,
                        completedSegments = item.completedSegments,
                        totalSegments = item.totalSegments,
                        configuredThreads = item.configuredThreads,
                        supportsRange = item.supportsRange
                    )
                }
            }
        }
    } else if (displayBlocks.isNotEmpty()) {
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            border = SdmTheme.cardBorder,
            colors = CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            DetailedSegmentMapCard(
                threadBlocks = displayBlocks,
                activeThreads = item.activeThreads,
                isActive = false,
                downloadType = item.downloadType,
                status = item.status,
                completedSegments = item.completedSegments,
                totalSegments = item.totalSegments,
                configuredThreads = item.configuredThreads,
                supportsRange = item.supportsRange,
                modifier = Modifier.padding(16.dp)
            )
        }
    }

    // Source URL card (flat 2-level hierarchy: Sheet -> Card, zero nested inner box)
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = SdmTheme.cardBorder,
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.detail_source_url),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                TextButton(
                    onClick = {
                        copyTextToClipboard(context, "Download URL", item.url)
                        Toast.makeText(context, urlCopiedToast, Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.detail_copy_url),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            Text(
                text = item.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    // Metadata card: Consolidated scannable rows with neutral muted icons + collapsed Technical details
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = SdmTheme.cardBorder,
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val unknownLabel = stringResource(R.string.unknown)
            val isSegmentStream = item.downloadType == DownloadType.HLS ||
                item.downloadType == DownloadType.DASH
            val progressValue = if (isSegmentStream) {
                when {
                    item.status == DownloadStatus.COMPLETED && item.totalSegments > 0 ->
                        "${FormatUtils.formatBytes(item.downloadedBytes)} (${item.totalSegments}/${item.totalSegments} • 100%)"
                    item.totalSegments > 0 ->
                        "${item.completedSegments}/${item.totalSegments} (${item.percent}%) • ${FormatUtils.formatBytes(item.downloadedBytes)}"
                    else ->
                        FormatUtils.formatBytes(item.downloadedBytes)
                }
            } else {
                val totalText = if (item.totalBytes > 0L) {
                    FormatUtils.formatBytes(item.totalBytes)
                } else {
                    unknownLabel
                }
                val pctText = if (item.totalBytes > 0L || item.status == DownloadStatus.COMPLETED) {
                    " (${item.percent}%)"
                } else {
                    ""
                }
                "${FormatUtils.formatBytes(item.downloadedBytes)} / $totalText$pctText"
            }

            DetailInfoRow(
                icon = Icons.Rounded.Storage,
                label = stringResource(
                    if (isSegmentStream) {
                        R.string.detail_size_segments
                    } else {
                        R.string.detail_size_progress
                    }
                ),
                value = progressValue,
                tabularValue = true
            )

            // Consolidated Connections + Resume row
            val threadPart = when (item.status) {
                DownloadStatus.DOWNLOADING ->
                    stringResource(
                        R.string.detail_threads_active_value,
                        item.activeThreads,
                        item.configuredThreads
                    )
                else ->
                    stringResource(R.string.card_threads_count, item.configuredThreads)
            }
            val resumeShort = when {
                item.downloadType == DownloadType.HLS || item.downloadType == DownloadType.DASH ->
                    stringResource(R.string.detail_resume_segment_short)
                item.downloadType == DownloadType.PAIRED_STREAM ->
                    stringResource(R.string.detail_resume_paired_stream)
                item.supportsRange ->
                    stringResource(R.string.detail_resume_supported_short)
                item.totalBytes > 0L ->
                    stringResource(R.string.detail_resume_single_short)
                else ->
                    stringResource(R.string.detail_resume_unknown_short)
            }
            DetailInfoRow(
                icon = Icons.Rounded.Bolt,
                label = stringResource(R.string.detail_connections_and_resume),
                value = "$threadPart • $resumeShort",
                tabularValue = true
            )

            if (item.isTrimmedHls) {
                val trimRangeText = "${FormatUtils.formatTimestamp(item.trimStartSec ?: 0.0)} – ${FormatUtils.formatTimestamp(item.trimEndSec ?: 0.0)}"
                DetailInfoRow(
                    icon = Icons.Rounded.ContentCut,
                    label = stringResource(R.string.detail_trim_range),
                    value = trimRangeText,
                    tabularValue = true
                )
            }

            if (item.downloadType == DownloadType.REMOTE_ZIP_ENTRY && !item.remoteZipEntryName.isNullOrBlank()) {
                DetailInfoRow(
                    icon = Icons.Rounded.FolderZip,
                    label = stringResource(R.string.detail_zip_entry_path),
                    value = item.remoteZipEntryName
                )
            }

            if (item.status != DownloadStatus.COMPLETED && item.targetSubdir.isNotBlank()) {
                val plannedPath = FileExporter.formatDisplayRelativePath(
                    if (item.targetSubdir == ".") "Download" else "Download/${item.targetSubdir}"
                )
                DetailInfoRow(
                    icon = Icons.Rounded.FolderOpen,
                    label = stringResource(R.string.detail_destination_folder),
                    value = plannedPath
                )
            }

            val rawMime = item.mimeType.ifBlank { "application/octet-stream" }
            val friendlyFileType = remember(rawMime, item.fileName) {
                formatFriendlyFileType(context, rawMime, item.fileName)
            }
            DetailInfoRow(
                icon = Icons.Rounded.Info,
                label = stringResource(R.string.detail_file_type),
                value = friendlyFileType
            )

            // Quiet, collapsed-by-default Technical details toggle (raw MIME + raw error diagnostics)
            val rawErrorDetails = formattedError?.technicalDetails
            HorizontalDivider(color = SdmTheme.dividerColor)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(
                        role = Role.Button,
                        onClick = { technicalExpanded = !technicalExpanded }
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.detail_technical_details),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Icon(
                    imageVector = if (technicalExpanded) {
                        Icons.Rounded.ExpandLess
                    } else {
                        Icons.Rounded.ExpandMore
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            AnimatedVisibility(
                visible = technicalExpanded,
                enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(150))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.detail_raw_mime),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = rawMime,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    if (!rawErrorDetails.isNullOrBlank()) {
                        Text(
                            text = rawErrorDetails,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = {
                                    copyTextToClipboard(context, "Technical details", rawErrorDetails)
                                    Toast.makeText(context, errorCopiedToast, Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.detail_copy_error))
                            }
                        }
                    }
                }
            }
        }
    }

    // Exported URI / Location + File Checksum Verifier (if completed)
    if (item.status == DownloadStatus.COMPLETED && !item.exportedUri.isNullOrBlank()) {
        val initialExportPath = remember(item.exportedRelativePath, item.fileName) {
            val base = item.exportedRelativePath
                ?.takeIf { it.isNotBlank() }
                ?.let { FileExporter.formatDisplayRelativePath(it) }
                ?: "Downloads"
            "$base/${item.fileName}"
        }
        val resolvedExportPath by produceState(
            initialValue = initialExportPath,
            key1 = item.exportedUri,
            key2 = item.exportedRelativePath,
            key3 = item.fileName
        ) {
            value = FileExporter.resolveExportedDisplayPath(
                context = context,
                exportedUriString = item.exportedUri,
                storedRelativePath = item.exportedRelativePath,
                storedFileName = item.fileName
            )
        }

        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            border = SdmTheme.cardBorder,
            colors = CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.detail_export_location),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    text = resolvedExportPath,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = item.exportedUri,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                val previewKind = remember(item.fileName, item.mimeType) {
                    InAppMediaPreviewSupport.classifyPreviewKind(item.fileName, item.mimeType)
                }
                if (previewKind != MediaPreviewKind.NONE && onPreviewMediaClick != null) {
                    val previewIcon = when (previewKind) {
                        MediaPreviewKind.VIDEO -> Icons.Rounded.Movie
                        MediaPreviewKind.AUDIO -> Icons.Rounded.MusicNote
                        MediaPreviewKind.IMAGE -> Icons.Rounded.Image
                        MediaPreviewKind.PDF -> Icons.Rounded.PictureAsPdf
                        MediaPreviewKind.TEXT -> Icons.Rounded.Description
                        MediaPreviewKind.ZIP -> Icons.Rounded.FolderZip
                        MediaPreviewKind.NONE -> Icons.Rounded.Movie
                    }
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onPreviewMediaClick(item)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = previewIcon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.action_preview_in_app))
                    }
                }
                Button(
                    onClick = {
                        onDismiss()
                        onOpenCompletedClick(item)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.action_open_file))
                }
            }
        }

        // File Checksum Verifier (SHA-256 & MD5)
        ChecksumVerifierCard(
            checksumState = checksumState,
            expectedHashInput = expectedHashInput,
            storedExpectedChecksum = item.expectedChecksum,
            checksumStatus = item.checksumStatus,
            downloadStatus = item.status,
            onExpectedHashChange = { expectedHashInput = it },
            onPasteExpectedHash = {
                readClipboardTextForChecksum(context)?.let { pasted ->
                    expectedHashInput = pasted.trim()
                }
            },
            onComputeClick = {
                val exportedUriString = item.exportedUri
                checksumState = ChecksumUiState.Computing
                scope.launch {
                    checksumState = try {
                        val computed = computeFileChecksums(context, exportedUriString)
                        if (computed != null) {
                            ChecksumUiState.Success(computed)
                        } else {
                            ChecksumUiState.Error
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        ChecksumUiState.Error
                    }
                }
            },
            onCopyHash = { label, hashValue ->
                copyTextToClipboard(context, label, hashValue)
                Toast.makeText(context, hashCopiedToast, Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun ChecksumVerifierCard(
    checksumState: ChecksumUiState,
    expectedHashInput: String,
    storedExpectedChecksum: String?,
    checksumStatus: String?,
    downloadStatus: DownloadStatus,
    onExpectedHashChange: (String) -> Unit,
    onPasteExpectedHash: () -> Unit,
    onComputeClick: () -> Unit,
    onCopyHash: (label: String, value: String) -> Unit
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = SdmTheme.cardBorder,
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.checksum_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (!storedExpectedChecksum.isNullOrBlank()) {
                    ChecksumStatusChip(
                        checksumStatus = checksumStatus,
                        downloadStatus = downloadStatus
                    )
                }
            }

            if (!storedExpectedChecksum.isNullOrBlank() && checksumState !is ChecksumUiState.Success) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.checksum_expected_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = storedExpectedChecksum,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            when (checksumState) {
                ChecksumUiState.Idle -> {
                    FilledTonalButton(
                        onClick = onComputeClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.checksum_compute_button))
                    }
                }

                ChecksumUiState.Computing -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = stringResource(R.string.checksum_computing),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                ChecksumUiState.Error -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.checksum_error),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        OutlinedButton(
                            onClick = onComputeClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(stringResource(R.string.checksum_compute_button))
                        }
                    }
                }

                is ChecksumUiState.Success -> {
                    val result = checksumState.result
                    HashValueRow(
                        label = stringResource(R.string.checksum_sha256_label),
                        hashValue = result.sha256,
                        onCopy = { onCopyHash("SHA-256", result.sha256) }
                    )
                    HorizontalDivider(color = SdmTheme.dividerColor)
                    HashValueRow(
                        label = stringResource(R.string.checksum_md5_label),
                        hashValue = result.md5,
                        onCopy = { onCopyHash("MD5", result.md5) }
                    )

                    OutlinedTextField(
                        value = expectedHashInput,
                        onValueChange = onExpectedHashChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(stringResource(R.string.checksum_compare_label)) },
                        placeholder = { Text(stringResource(R.string.checksum_compare_placeholder)) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace
                        ),
                        colors = SdmTheme.outlinedTextFieldColors(),
                        trailingIcon = {
                            IconButton(onClick = onPasteExpectedHash) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentPaste,
                                    contentDescription = stringResource(R.string.cd_paste_clipboard)
                                )
                            }
                        }
                    )

                    val normalizedExpected = when (val parsed = ChecksumValidator.parse(expectedHashInput)) {
                        is ChecksumParseResult.Valid -> parsed.checksum.normalizedHex
                        else -> expectedHashInput
                            .filterNot { it.isWhitespace() }
                            .lowercase()
                    }

                    if (normalizedExpected.isNotEmpty()) {
                        val isMatch = normalizedExpected == result.sha256.lowercase() ||
                            normalizedExpected == result.md5.lowercase()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isMatch) {
                                    Icons.Rounded.CheckCircle
                                } else {
                                    Icons.Rounded.Cancel
                                },
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = if (isMatch) {
                                    SdmTheme.colors.success
                                } else {
                                    MaterialTheme.colorScheme.error
                                }
                            )
                            Text(
                                text = stringResource(
                                    if (isMatch) R.string.checksum_verified else R.string.checksum_mismatch
                                ),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isMatch) {
                                    SdmTheme.colors.success
                                } else {
                                    MaterialTheme.colorScheme.error
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HashValueRow(
    label: String,
    hashValue: String,
    onCopy: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = hashValue,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace
                ),
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        IconButton(onClick = onCopy) {
            Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.action_copy),
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Progress bar for the active / paused download in the detail sheet.
 *
 * Determinate (`0f..1f`) whenever the total byte count is known, indeterminate while the size is
 * still unknown (server probe pending). The fraction is clamped defensively so a stale snapshot
 * can never push the indicator out of range.
 */
@Composable
private fun DownloadProgressBar(
    fraction: Float?,
    speedBytesPerSec: Long,
    etaSeconds: Long?,
    modifier: Modifier = Modifier
) {
    val barModifier = modifier
        .fillMaxWidth()
        .height(8.dp)
        .clip(RoundedCornerShape(4.dp))
        .testTag(DETAIL_PROGRESS_BAR_TEST_TAG)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val accent = MaterialTheme.colorScheme.primary

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = barModifier,
                color = accent,
                trackColor = trackColor
            )
        } else {
            LinearProgressIndicator(
                modifier = barModifier,
                color = accent,
                trackColor = trackColor
            )
        }

        val percentText = fraction?.let { "${(it.coerceIn(0f, 1f) * 100f).toInt()}%" }
        val telemetryText = when {
            speedBytesPerSec > 0L -> {
                val etaPart = etaSeconds?.let { " • ${FormatUtils.formatEta(it, FormatUtils.currentLocale())}" }.orEmpty()
                "${FormatUtils.formatSpeed(speedBytesPerSec)}$etaPart"
            }
            else -> null
        }
        val summary = listOfNotNull(percentText, telemetryText).joinToString(" • ")
        if (summary.isNotEmpty()) {
            Text(
                text = summary,
                style = MaterialTheme.typography.labelSmall.tabular(),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DetailInfoRow(
    icon: ImageVector,
    label: String,
    value: String,
    tabularValue: Boolean = false,
    singleLineValue: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = if (tabularValue) {
                    MaterialTheme.typography.bodyMedium.tabular()
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (singleLineValue) 1 else Int.MAX_VALUE,
                softWrap = !singleLineValue,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

internal fun formatFriendlyFileType(
    context: Context,
    rawMimeType: String,
    fileName: String
): String {
    val mime = rawMimeType.trim().lowercase(Locale.US)
    val ext = fileName.substringAfterLast('.', "")
        .trim()
        .lowercase(Locale.US)
        .takeIf { it.isNotEmpty() && it.length <= 8 && it.all { ch -> ch.isLetterOrDigit() } }
    val extSuffix = ext?.let { " (.$it)" }.orEmpty()

    return when {
        ext == "apk" || mime == "application/vnd.android.package-archive" ->
            "${context.getString(R.string.file_type_apk)}$extSuffix"
        mime.startsWith("video/") || ext in setOf("mp4", "mkv", "webm", "avi", "mov", "ts", "m4v") -> {
            val prefix = ext?.uppercase(Locale.US)?.let { "$it " }.orEmpty()
            "$prefix${context.getString(R.string.file_type_video)}$extSuffix"
        }
        mime.startsWith("audio/") || ext in setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav") -> {
            val prefix = ext?.uppercase(Locale.US)?.let { "$it " }.orEmpty()
            "$prefix${context.getString(R.string.file_type_audio)}$extSuffix"
        }
        mime.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg") -> {
            val prefix = ext?.uppercase(Locale.US)?.let { "$it " }.orEmpty()
            "$prefix${context.getString(R.string.file_type_image)}$extSuffix"
        }
        ext in setOf("srt", "vtt", "ass", "ssa") || mime.contains("subrip") || mime.contains("vtt") ->
            "${context.getString(R.string.file_type_subtitle)}$extSuffix"
        ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz") || mime.contains("zip") || mime.contains("compressed") -> {
            val prefix = ext?.uppercase(Locale.US)?.let { "$it " }.orEmpty()
            "$prefix${context.getString(R.string.file_type_archive)}$extSuffix"
        }
        mime == "application/pdf" || ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "epub") -> {
            val prefix = ext?.uppercase(Locale.US)?.let { "$it " }.orEmpty()
            "$prefix${context.getString(R.string.file_type_document)}$extSuffix"
        }
        mime == "application/octet-stream" || mime.isEmpty() ->
            "${context.getString(R.string.file_type_binary)}$extSuffix"
        else ->
            "${context.getString(R.string.file_type_file)}$extSuffix"
    }
}

private fun statusDisplayIcon(status: DownloadStatus): ImageVector = when (status) {
    DownloadStatus.DOWNLOADING -> Icons.Rounded.Download
    DownloadStatus.MERGING -> Icons.Rounded.Sync
    DownloadStatus.QUEUED -> Icons.Rounded.Schedule
    DownloadStatus.PAUSED -> Icons.Rounded.Pause
    DownloadStatus.COMPLETED -> Icons.Rounded.CheckCircle
    DownloadStatus.FAILED -> Icons.Rounded.ErrorOutline
    DownloadStatus.CANCELLED -> Icons.Rounded.Cancel
}

@Composable
private fun statusDisplayLabel(status: DownloadStatus): String = when (status) {
    DownloadStatus.DOWNLOADING -> stringResource(R.string.status_downloading)
    DownloadStatus.MERGING -> stringResource(R.string.status_merging_mp4)
    DownloadStatus.QUEUED -> stringResource(R.string.status_queued)
    DownloadStatus.PAUSED -> stringResource(R.string.status_paused)
    DownloadStatus.COMPLETED -> stringResource(R.string.status_completed)
    DownloadStatus.FAILED -> stringResource(R.string.status_failed)
    DownloadStatus.CANCELLED -> stringResource(R.string.status_cancelled)
}

@Composable
private fun statusContainerColor(status: DownloadStatus) = when (status) {
    DownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.primaryContainer
    DownloadStatus.MERGING -> MaterialTheme.colorScheme.secondaryContainer
    DownloadStatus.QUEUED -> MaterialTheme.colorScheme.secondaryContainer
    DownloadStatus.PAUSED -> SdmTheme.colors.warningContainer
    DownloadStatus.COMPLETED -> SdmTheme.colors.successContainer
    DownloadStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
    DownloadStatus.CANCELLED -> MaterialTheme.colorScheme.surfaceVariant
}

@Composable
private fun statusContentColor(status: DownloadStatus) = when (status) {
    DownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.onPrimaryContainer
    DownloadStatus.MERGING -> MaterialTheme.colorScheme.onSecondaryContainer
    DownloadStatus.QUEUED -> MaterialTheme.colorScheme.onSecondaryContainer
    DownloadStatus.PAUSED -> SdmTheme.colors.onWarningContainer
    DownloadStatus.COMPLETED -> SdmTheme.colors.onSuccessContainer
    DownloadStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
    DownloadStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
}

private suspend fun computeFileChecksums(
    context: Context,
    exportedUriString: String
): ComputedChecksums? = withContext(Dispatchers.IO) {
    val uri = exportedUriString.toUri()
    val sha256Digest = MessageDigest.getInstance("SHA-256")
    val md5Digest = MessageDigest.getInstance("MD5")
    val buffer = ByteArray(CHECKSUM_BUFFER_SIZE)

    val stream = context.contentResolver.openInputStream(uri) ?: return@withContext null
    stream.use { input ->
        while (true) {
            currentCoroutineContext().ensureActive()
            val bytesRead = input.read(buffer)
            if (bytesRead == -1) break
            sha256Digest.update(buffer, 0, bytesRead)
            md5Digest.update(buffer, 0, bytesRead)
        }
    }

    ComputedChecksums(
        sha256 = sha256Digest.digest().toHexStringLower(),
        md5 = md5Digest.digest().toHexStringLower()
    )
}

private fun ByteArray.toHexStringLower(): String {
    val hexChars = CharArray(size * 2)
    val digits = "0123456789abcdef"
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        hexChars[i * 2] = digits[v ushr 4]
        hexChars[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(hexChars)
}

private fun copyTextToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun readClipboardTextForChecksum(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return null
    val clip = clipboard.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

private const val CHECKSUM_BUFFER_SIZE = 64 * 1024
const val DETAIL_SHEET_SCROLL_COLUMN_TEST_TAG = "download_detail_sheet_scroll_column"
const val DETAIL_PROGRESS_BAR_TEST_TAG = "download_detail_progress_bar"
