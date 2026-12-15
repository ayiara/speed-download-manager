package com.sdm.speeddownloadmanager.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest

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
                .padding(horizontal = 20.dp)
                .padding(top = 4.dp, bottom = 24.dp)
                .testTag(DETAIL_SHEET_SCROLL_COLUMN_TEST_TAG),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            DownloadDetailSheetContent(
                downloadId = downloadId,
                itemProvider = itemProvider,
                onDismiss = onDismiss,
                onOpenCompletedClick = onOpenCompletedClick
            )
        }
    }
}

@Composable
private fun DownloadDetailSheetContent(
    downloadId: Long,
    itemProvider: () -> DownloadItemUiModel?,
    onDismiss: () -> Unit,
    onOpenCompletedClick: (DownloadItemUiModel) -> Unit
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

    var checksumState by remember(item.id, item.exportedUri) {
        mutableStateOf<ChecksumUiState>(ChecksumUiState.Idle)
    }
    var expectedHashInput by remember(item.id) { mutableStateOf("") }
            // Header: File name + Status + Type badges
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.detail_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = item.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = statusContainerColor(item.status)
                    ) {
                        Text(
                            text = statusDisplayLabel(item.status),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = statusContentColor(item.status),
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }

                    val typeContainer = when (item.downloadType) {
                        DownloadType.HLS -> MaterialTheme.colorScheme.tertiaryContainer
                        DownloadType.DASH -> MaterialTheme.colorScheme.tertiaryContainer
                        DownloadType.REMOTE_ZIP_ENTRY -> SdmTheme.colors.warningContainer
                        DownloadType.DIRECT -> MaterialTheme.colorScheme.secondaryContainer
                    }
                    val typeContent = when (item.downloadType) {
                        DownloadType.HLS -> MaterialTheme.colorScheme.onTertiaryContainer
                        DownloadType.DASH -> MaterialTheme.colorScheme.onTertiaryContainer
                        DownloadType.REMOTE_ZIP_ENTRY -> SdmTheme.colors.onWarningContainer
                        DownloadType.DIRECT -> MaterialTheme.colorScheme.onSecondaryContainer
                    }
                    val typeIcon = when (item.downloadType) {
                        DownloadType.HLS -> Icons.Rounded.Movie
                        DownloadType.DASH -> Icons.Rounded.Movie
                        DownloadType.REMOTE_ZIP_ENTRY -> Icons.Rounded.FolderZip
                        DownloadType.DIRECT -> Icons.Rounded.Bolt
                    }
                    val typeLabel = when (item.downloadType) {
                        DownloadType.HLS -> stringResource(R.string.detail_type_hls)
                        DownloadType.DASH -> stringResource(R.string.detail_type_dash)
                        DownloadType.REMOTE_ZIP_ENTRY -> stringResource(R.string.detail_type_zip_entry)
                        DownloadType.DIRECT -> stringResource(R.string.detail_type_direct)
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = typeContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = typeIcon,
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                                tint = typeContent
                            )
                            Text(
                                text = typeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = typeContent
                            )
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
                item.progressFraction
            ) {
                resolveDisplayThreadBlocks(item)
            }

            if (item.status == DownloadStatus.DOWNLOADING) {
                OutlinedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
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
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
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

                        DetailedSpeedSparkline(
                            samplesBps = item.speedHistoryBps,
                            currentSpeedBps = item.speedBytesPerSec,
                            etaSeconds = item.etaSeconds,
                            peakSpeedBps = item.peakSpeedBytesPerSec,
                            chartHeight = 88.dp
                        )

                        if (displayBlocks.isNotEmpty()) {
                            HorizontalDivider()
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
            } else if (displayBlocks.isNotEmpty()) {
                OutlinedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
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
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            HorizontalDivider()

            // Source URL card with Copy button
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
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
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            copyTextToClipboard(context, "Download URL", item.url)
                            Toast.makeText(context, urlCopiedToast, Toast.LENGTH_SHORT).show()
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = stringResource(R.string.detail_copy_url),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
                ) {
                    Text(
                        text = item.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Technical details card
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                border = SdmTheme.cardBorder,
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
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

                    val threadValue = when (item.status) {
                        DownloadStatus.DOWNLOADING ->
                            stringResource(
                                R.string.detail_threads_active_value,
                                item.activeThreads,
                                item.configuredThreads
                            )
                        else ->
                            stringResource(R.string.card_threads_count, item.configuredThreads)
                    }
                    DetailInfoRow(
                        icon = Icons.Rounded.Bolt,
                        label = stringResource(R.string.detail_threads),
                        value = threadValue,
                        tabularValue = true
                    )

                    val resumeValue = when {
                        item.downloadType == DownloadType.HLS ->
                            stringResource(R.string.detail_resume_hls)
                        item.downloadType == DownloadType.DASH ->
                            stringResource(R.string.detail_resume_dash)
                        item.supportsRange ->
                            stringResource(R.string.detail_resume_range)
                        item.totalBytes > 0L ->
                            stringResource(R.string.detail_resume_single)
                        else ->
                            stringResource(R.string.detail_resume_unknown)
                    }
                    DetailInfoRow(
                        icon = Icons.Rounded.Sync,
                        label = stringResource(R.string.detail_resume_support),
                        value = resumeValue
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

                    DetailInfoRow(
                        icon = Icons.Rounded.Info,
                        label = stringResource(R.string.detail_mime_type),
                        value = item.mimeType.ifBlank { "application/octet-stream" }
                    )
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
                    shape = RoundedCornerShape(12.dp),
                    border = SdmTheme.cardBorder,
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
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
                        Spacer(modifier = Modifier.height(2.dp))
                        FilledTonalButton(
                            onClick = {
                                onDismiss()
                                onOpenCompletedClick(item)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_open_file))
                        }
                    }
                }

                // File Checksum Verifier (SHA-256 & MD5)
                ChecksumVerifierCard(
                    checksumState = checksumState,
                    expectedHashInput = expectedHashInput,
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

            // Error details if failed
            if (item.status == DownloadStatus.FAILED && !item.errorMessage.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = item.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
}

@Composable
private fun ChecksumVerifierCard(
    checksumState: ChecksumUiState,
    expectedHashInput: String,
    onExpectedHashChange: (String) -> Unit,
    onPasteExpectedHash: () -> Unit,
    onComputeClick: () -> Unit,
    onCopyHash: (label: String, value: String) -> Unit
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        border = SdmTheme.cardBorder,
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.checksum_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            when (checksumState) {
                ChecksumUiState.Idle -> {
                    FilledTonalButton(
                        onClick = onComputeClick,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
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
                            modifier = Modifier.fillMaxWidth()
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
                        trailingIcon = {
                            IconButton(onClick = onPasteExpectedHash) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentPaste,
                                    contentDescription = stringResource(R.string.cd_paste_clipboard)
                                )
                            }
                        }
                    )

                    val normalizedExpected = expectedHashInput
                        .filterNot { it.isWhitespace() }
                        .lowercase()

                    if (normalizedExpected.isNotEmpty()) {
                        val isMatch = normalizedExpected == result.sha256.lowercase() ||
                            normalizedExpected == result.md5.lowercase()

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = if (isMatch) {
                                SdmTheme.colors.successContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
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
                                        SdmTheme.colors.onSuccessContainer
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    }
                                )
                                Text(
                                    text = stringResource(
                                        if (isMatch) R.string.checksum_verified else R.string.checksum_mismatch
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isMatch) {
                                        SdmTheme.colors.onSuccessContainer
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    }
                                )
                            }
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
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 2.dp),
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
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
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
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun DetailInfoRow(
    icon: ImageVector,
    label: String,
    value: String,
    tabularValue: Boolean = false,
    singleLineValue: Boolean = tabularValue
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Column(modifier = Modifier.weight(1f)) {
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
