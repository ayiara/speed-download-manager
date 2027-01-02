package com.sdm.speeddownloadmanager.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.zip.RemoteZipArchive
import com.sdm.speeddownloadmanager.engine.zip.RemoteZipEntry
import com.sdm.speeddownloadmanager.engine.zip.ZipPeekError
import com.sdm.speeddownloadmanager.ui.components.SdmMotionDefaults
import com.sdm.speeddownloadmanager.ui.components.SdmSkeletonBox
import com.sdm.speeddownloadmanager.ui.components.SdmSkeletonShimmer
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular

sealed class ZipPeekState {
    data class Loading(val url: String) : ZipPeekState()
    data class Ready(val archive: RemoteZipArchive) : ZipPeekState()
    data class Error(
        val url: String,
        val error: ZipPeekError,
        val httpCode: Int? = null
    ) : ZipPeekState()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZipPeekBottomSheet(
    state: ZipPeekState,
    onDismiss: () -> Unit,
    onDownloadSelected: (archive: RemoteZipArchive, selectedEntries: List<RemoteZipEntry>) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        AnimatedContent(
            targetState = state,
            contentKey = { it::class },
            transitionSpec = { SdmMotionDefaults.skeletonHandoffTransform(animateSize = true) },
            label = "zip_peek_sheet_handoff"
        ) { targetState ->
            when (targetState) {
                is ZipPeekState.Loading -> {
                    ZipPeekLoadingSkeleton(url = targetState.url)
                }

                is ZipPeekState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 24.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = stringResource(R.string.zip_peek_error_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = resolveZipPeekErrorMessage(targetState.error, targetState.httpCode),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Button(onClick = onDismiss) {
                            Text(stringResource(R.string.action_got_it))
                        }
                    }
                }

                is ZipPeekState.Ready -> {
                    ZipPeekReadyContent(
                        archive = targetState.archive,
                        onDownloadSelected = { selected ->
                            onDownloadSelected(targetState.archive, selected)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ZipPeekLoadingSkeleton(
    url: String
) {
    val rowNameFractions = listOf(0.76f, 0.62f, 0.84f, 0.58f, 0.70f)
    val rowPathFractions = listOf(0.48f, 0.36f, 0.54f, 0.42f, 0.45f)

    SdmSkeletonShimmer {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderZip,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .padding(9.dp)
                            .size(22.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.zip_peek_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.zip_peek_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (url.isNotBlank()) {
                        Text(
                            text = url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.2.dp
                )
            }

            // Search bar skeleton
            SdmSkeletonBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(12.dp)
            )

            // 5 archive entry rows matching OutlinedCard list layout
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = SdmTheme.cardBorder
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    rowNameFractions.forEachIndexed { index, nameFraction ->
                        if (index > 0) {
                            HorizontalDivider(color = SdmTheme.dividerColor)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SdmSkeletonBox(
                                modifier = Modifier.size(20.dp),
                                shape = RoundedCornerShape(5.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                SdmSkeletonBox(
                                    modifier = Modifier
                                        .fillMaxWidth(nameFraction)
                                        .height(14.dp),
                                    shape = RoundedCornerShape(5.dp)
                                )
                                SdmSkeletonBox(
                                    modifier = Modifier
                                        .fillMaxWidth(rowPathFractions[index])
                                        .height(10.dp),
                                    shape = RoundedCornerShape(4.dp)
                                )
                            }
                            SdmSkeletonBox(
                                modifier = Modifier
                                    .width(48.dp)
                                    .height(13.dp),
                                shape = RoundedCornerShape(5.dp)
                            )
                        }
                    }
                }
            }

            HorizontalDivider()

            SdmSkeletonBox(
                modifier = Modifier
                    .fillMaxWidth(0.56f)
                    .height(14.dp),
                shape = RoundedCornerShape(5.dp)
            )

            SdmSkeletonBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                shape = CircleShape
            )
        }
    }
}

@Composable
private fun ZipPeekReadyContent(
    archive: RemoteZipArchive,
    onDownloadSelected: (List<RemoteZipEntry>) -> Unit
) {
    val fileEntries = remember(archive) { archive.fileEntries }
    val selectableEntries = remember(fileEntries) { fileEntries.filter { it.isSupportedMethod } }
    var searchQuery by remember(archive.url) { mutableStateOf("") }
    var selectedNames by remember(archive.url) { mutableStateOf(emptySet<String>()) }

    val filteredEntries = remember(fileEntries, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) fileEntries
        else fileEntries.filter { it.entryName.contains(q, ignoreCase = true) }
    }

    val selectedEntries = remember(fileEntries, selectedNames) {
        fileEntries.filter { it.entryName in selectedNames && it.isSupportedMethod }
    }
    val selectedCompressedBytes = remember(selectedEntries) {
        selectedEntries.sumOf { it.compressedSize }
    }
    val allSelectableChecked = selectableEntries.isNotEmpty() &&
        selectableEntries.all { it.entryName in selectedNames }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderZip,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .padding(9.dp)
                        .size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.zip_peek_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(
                        R.string.zip_peek_summary,
                        fileEntries.size,
                        FormatUtils.formatBytes(archive.totalArchiveBytes)
                    ),
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(
                onClick = {
                    selectedNames = if (allSelectableChecked) {
                        emptySet()
                    } else {
                        selectableEntries.mapTo(LinkedHashSet()) { it.entryName }
                    }
                },
                enabled = selectableEntries.isNotEmpty()
            ) {
                Text(
                    if (allSelectableChecked) {
                        stringResource(R.string.zip_peek_deselect_all)
                    } else {
                        stringResource(R.string.zip_peek_select_all)
                    }
                )
            }
        }

        // Search filter
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text(stringResource(R.string.zip_peek_search_placeholder)) },
            leadingIcon = {
                Icon(imageVector = Icons.Rounded.Search, contentDescription = null)
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_clear)
                        )
                    }
                }
            },
            singleLine = true,
            colors = SdmTheme.outlinedTextFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        if (filteredEntries.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 28.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.zip_peek_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 340.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(items = filteredEntries, key = { it.entryName }) { entry ->
                    val checked = entry.entryName in selectedNames
                    val enabled = entry.isSupportedMethod
                    OutlinedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = enabled) {
                                selectedNames = if (checked) {
                                    selectedNames - entry.entryName
                                } else {
                                    selectedNames + entry.entryName
                                }
                            },
                        shape = RoundedCornerShape(12.dp),
                        border = SdmTheme.cardBorder
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(
                                checked = checked,
                                enabled = enabled,
                                onCheckedChange = { isChecked ->
                                    selectedNames = if (isChecked) {
                                        selectedNames + entry.entryName
                                    } else {
                                        selectedNames - entry.entryName
                                    }
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.fileName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (enabled) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                if (entry.entryName != entry.fileName) {
                                    Text(
                                        text = entry.entryName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (!enabled) {
                                    Text(
                                        text = stringResource(
                                            if (entry.isEncrypted) {
                                                R.string.zip_peek_encrypted_entry
                                            } else {
                                                R.string.zip_peek_unsupported_method
                                            }
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            Text(
                                text = FormatUtils.formatBytes(entry.uncompressedSize),
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        // Savings comparison + Download selected CTA
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(
                    R.string.zip_peek_selected_comparison,
                    FormatUtils.formatBytes(selectedCompressedBytes),
                    FormatUtils.formatBytes(archive.totalArchiveBytes)
                ),
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
        }

        Button(
            onClick = { onDownloadSelected(selectedEntries) },
            enabled = selectedEntries.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.zip_peek_download_selected, selectedEntries.size),
                style = MaterialTheme.typography.labelLarge.tabular()
            )
        }
    }
}

@Composable
private fun resolveZipPeekErrorMessage(
    error: ZipPeekError,
    httpCode: Int?
): String = when (error) {
    ZipPeekError.HTML_RESPONSE -> stringResource(R.string.zip_peek_error_html)
    ZipPeekError.NOT_A_ZIP_ARCHIVE -> stringResource(R.string.zip_peek_error_not_zip)
    ZipPeekError.RANGE_NOT_SUPPORTED -> stringResource(R.string.zip_peek_error_range_unsupported)
    ZipPeekError.FILE_TOO_SMALL -> stringResource(R.string.zip_peek_error_too_small)
    ZipPeekError.EOCD_NOT_FOUND -> stringResource(R.string.zip_peek_error_eocd_not_found)
    ZipPeekError.INVALID_CENTRAL_DIRECTORY -> stringResource(R.string.zip_peek_error_invalid_cd)
    ZipPeekError.CENTRAL_DIRECTORY_TOO_LARGE -> stringResource(R.string.zip_peek_error_cd_too_large)
    ZipPeekError.HTTP_ERROR -> if (httpCode != null) {
        stringResource(R.string.zip_peek_error_http, httpCode)
    } else {
        stringResource(R.string.zip_peek_error_unknown)
    }
    ZipPeekError.NETWORK_ERROR -> stringResource(R.string.zip_peek_error_network)
    ZipPeekError.UNKNOWN -> stringResource(R.string.zip_peek_error_unknown)
}
