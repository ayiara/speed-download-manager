package com.sdm.speeddownloadmanager.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.util.FileCategory
import com.sdm.speeddownloadmanager.util.FileCategoryMapper

data class PrefilledDownloadRequest(
    val url: String,
    val suggestedFileName: String? = null,
    val cookie: String? = null,
    val referer: String? = null,
    val userAgent: String? = null,
    val sourceLabel: String? = null,
    val sourcePageUrl: String? = null
) {
    val hasSessionHeaders: Boolean
        get() = !cookie.isNullOrBlank() || !referer.isNullOrBlank()
}

private sealed interface DestinationFolderChoice {
    data object Auto : DestinationFolderChoice
    data object RootDownloads : DestinationFolderChoice
    data class Category(val category: FileCategory) : DestinationFolderChoice
}

@Composable
fun AddDownloadDialog(
    prefilledRequest: PrefilledDownloadRequest? = null,
    defaultThreadCount: Int = AppSettings.DEFAULT_THREAD_COUNT,
    autoCategorizeEnabled: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (
        url: String,
        customFileName: String?,
        threadCount: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?,
        category: String?,
        targetSubdir: String?
    ) -> Unit,
    onPeekZip: (
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?
    ) -> Unit = { _, _, _, _, _ -> }
) {
    val context = LocalContext.current
    var url by remember(prefilledRequest) {
        mutableStateOf(prefilledRequest?.url.orEmpty())
    }
    var customFileName by remember(prefilledRequest) {
        mutableStateOf(prefilledRequest?.suggestedFileName.orEmpty())
    }
    var threadCount by remember(prefilledRequest, defaultThreadCount) {
        mutableIntStateOf(
            defaultThreadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        )
    }
    var destinationChoice by remember(prefilledRequest) {
        mutableStateOf<DestinationFolderChoice>(DestinationFolderChoice.Auto)
    }
    var showDestinationMenu by remember { mutableStateOf(false) }
    var urlError by remember { mutableStateOf<String?>(null) }
    var detectedFromClipboard by remember(prefilledRequest) { mutableStateOf(false) }

    LaunchedEffect(prefilledRequest) {
        if (prefilledRequest == null && url.isBlank()) {
            val clipboardUrl = readHttpUrlFromClipboard(context)
            if (clipboardUrl != null) {
                url = clipboardUrl
                detectedFromClipboard = true
            }
        }
    }

    val isHlsLink = remember(url) { HlsPlaylistParser.isHlsUrl(url) }
    val isZipLink = remember(url) { FormatUtils.isValidHttpUrl(url) && FormatUtils.isZipUrl(url) }
    val autoDetectedCategory = remember(url, customFileName, isHlsLink) {
        if (isHlsLink) {
            FileCategory.VIDEO
        } else {
            FileCategoryMapper.resolveCategoryFromUrl(
                url = url,
                customFileName = customFileName.trim().takeIf { it.isNotEmpty() }
            )
        }
    }
    val resolvedDisplayPath = remember(destinationChoice, autoDetectedCategory, autoCategorizeEnabled) {
        val rawRelativePath = when (val choice = destinationChoice) {
            DestinationFolderChoice.Auto -> FileCategoryMapper.buildRelativePath(
                category = autoDetectedCategory,
                autoCategorizeEnabled = autoCategorizeEnabled
            )
            DestinationFolderChoice.RootDownloads -> FileCategoryMapper.ROOT_DOWNLOADS_DIR
            is DestinationFolderChoice.Category -> FileCategoryMapper.buildRelativePath(
                category = choice.category,
                autoCategorizeEnabled = true
            )
        }
        FileExporter.formatDisplayRelativePath(rawRelativePath)
    }
    val autoNamePlaceholder = stringResource(R.string.dialog_add_filename_auto)
    val invalidUrlError = stringResource(R.string.error_invalid_url)
    val inferredName = remember(url, isHlsLink, autoNamePlaceholder) {
        if (FormatUtils.isValidHttpUrl(url)) {
            if (isHlsLink) {
                DownloadRepository.inferHlsFileNameFromUrl(url)
            } else {
                DownloadRepository.inferFileNameFromUrl(url)
            }
        } else {
            autoNamePlaceholder
        }
    }
    val preserveSessionHeaders = prefilledRequest != null && url.trim() == prefilledRequest.url.trim()
    val effectiveCookie = if (preserveSessionHeaders) prefilledRequest.cookie else null
    val effectiveReferer = if (preserveSessionHeaders) prefilledRequest.referer else null
    val effectiveUserAgent = if (preserveSessionHeaders) prefilledRequest.userAgent else null
    val effectiveSourcePageUrl = if (preserveSessionHeaders) prefilledRequest.sourcePageUrl else null

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null
            )
        },
        title = {
            Text(text = stringResource(R.string.dialog_add_title))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (preserveSessionHeaders && prefilledRequest.hasSessionHeaders) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VerifiedUser,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = stringResource(R.string.dialog_add_session_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = it
                        urlError = null
                        detectedFromClipboard = false
                    },
                    label = { Text(stringResource(R.string.dialog_add_url_label)) },
                    placeholder = { Text(stringResource(R.string.dialog_add_url_placeholder)) },
                    singleLine = true,
                    isError = urlError != null,
                    supportingText = {
                        when {
                            urlError != null -> Text(urlError!!)
                            isHlsLink -> Text(stringResource(R.string.dialog_add_hls_detected))
                            detectedFromClipboard -> Text(stringResource(R.string.dialog_add_clipboard_detected))
                            preserveSessionHeaders && !prefilledRequest.sourceLabel.isNullOrBlank() ->
                                Text(prefilledRequest.sourceLabel)
                        }
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val pasted = readTextFromClipboard(context)
                                if (!pasted.isNullOrBlank()) {
                                    url = pasted.trim()
                                    urlError = null
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = stringResource(R.string.cd_paste_clipboard)
                            )
                        }
                    },
                    colors = SdmTheme.outlinedTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                if (isZipLink) {
                    OutlinedButton(
                        onClick = {
                            onPeekZip(
                                url.trim(),
                                effectiveCookie,
                                effectiveReferer,
                                effectiveUserAgent,
                                effectiveSourcePageUrl
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderZip,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.action_peek_zip))
                    }
                }

                OutlinedTextField(
                    value = customFileName,
                    onValueChange = { customFileName = it },
                    label = { Text(stringResource(R.string.dialog_add_filename_label)) },
                    placeholder = { Text(inferredName) },
                    singleLine = true,
                    colors = SdmTheme.outlinedTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                // Compact Destination Folder / Category Selector
                Box(modifier = Modifier.fillMaxWidth()) {
                    val isAutoMode = destinationChoice == DestinationFolderChoice.Auto
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showDestinationMenu = true },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.dialog_add_destination_label),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (isAutoMode) {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.primaryContainer
                                        }
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (isAutoMode) {
                                                    R.string.dialog_add_destination_auto_badge
                                                } else {
                                                    R.string.dialog_add_destination_custom_badge
                                                }
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isAutoMode) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            },
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = resolvedDisplayPath,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.ArrowDropDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showDestinationMenu,
                        onDismissRequest = { showDestinationMenu = false }
                    ) {
                        val autoSummaryTarget = if (autoCategorizeEnabled) {
                            stringResource(autoDetectedCategory.labelRes())
                        } else {
                            stringResource(R.string.card_folder_downloads)
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(
                                        R.string.dialog_add_destination_auto,
                                        autoSummaryTarget
                                    )
                                )
                            },
                            trailingIcon = if (destinationChoice == DestinationFolderChoice.Auto) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                destinationChoice = DestinationFolderChoice.Auto
                                showDestinationMenu = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.dialog_add_destination_root)) },
                            trailingIcon = if (destinationChoice == DestinationFolderChoice.RootDownloads) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                destinationChoice = DestinationFolderChoice.RootDownloads
                                showDestinationMenu = false
                            }
                        )
                        HorizontalDivider()
                        FileCategory.entries.forEach { category ->
                            val isSelected = destinationChoice == DestinationFolderChoice.Category(category)
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = stringResource(category.labelRes()),
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Text(
                                            text = "Downloads/${FileCategoryMapper.buildTargetSubdir(category)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                trailingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    destinationChoice = DestinationFolderChoice.Category(category)
                                    showDestinationMenu = false
                                }
                            )
                        }
                    }
                }

                ThreadSelectorControl(
                    threadCount = threadCount,
                    onThreadCountChange = { threadCount = it },
                    title = stringResource(R.string.dialog_add_threads_label),
                    helperText = stringResource(R.string.dialog_add_threads_helper)
                )

                Spacer(modifier = Modifier.height(2.dp))
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = url.trim()
                    if (!FormatUtils.isValidHttpUrl(trimmed)) {
                        urlError = invalidUrlError
                    } else {
                        val trimmedName = customFileName.trim().takeIf { it.isNotEmpty() }
                        val resolvedCategory = when (val choice = destinationChoice) {
                            DestinationFolderChoice.Auto -> autoDetectedCategory.folderName
                            DestinationFolderChoice.RootDownloads -> autoDetectedCategory.folderName
                            is DestinationFolderChoice.Category -> choice.category.folderName
                        }
                        val resolvedTargetSubdir = when (val choice = destinationChoice) {
                            DestinationFolderChoice.Auto -> {
                                if (!autoCategorizeEnabled) {
                                    ""
                                } else if (isHlsLink || FileCategoryMapper.hasKnownExtension(trimmedName ?: trimmed)) {
                                    FileCategoryMapper.buildTargetSubdir(autoDetectedCategory)
                                } else {
                                    ""
                                }
                            }
                            DestinationFolderChoice.RootDownloads -> FileCategoryMapper.EXPLICIT_ROOT_MARKER
                            is DestinationFolderChoice.Category -> FileCategoryMapper.buildTargetSubdir(choice.category)
                        }
                        onConfirm(
                            trimmed,
                            trimmedName,
                            threadCount,
                            effectiveCookie,
                            effectiveReferer,
                            effectiveUserAgent,
                            effectiveSourcePageUrl,
                            resolvedCategory,
                            resolvedTargetSubdir
                        )
                    }
                }
            ) {
                Text(stringResource(R.string.action_download))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

internal fun readTextFromClipboard(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return null
    if (!clipboard.hasPrimaryClip()) return null
    val clipItem = clipboard.primaryClip?.getItemAt(0) ?: return null
    return clipItem.coerceToText(context)?.toString()?.trim()
}

internal fun readHttpUrlFromClipboard(context: Context): String? {
    val text = readTextFromClipboard(context) ?: return null
    return text.takeIf { FormatUtils.isValidHttpUrl(it) }
}

private fun FileCategory.labelRes(): Int = when (this) {
    FileCategory.VIDEO -> R.string.folder_category_video
    FileCategory.AUDIO -> R.string.folder_category_audio
    FileCategory.DOCUMENTS -> R.string.folder_category_documents
    FileCategory.ARCHIVES -> R.string.folder_category_archives
    FileCategory.APKS -> R.string.folder_category_apks
    FileCategory.IMAGES -> R.string.folder_category_images
    FileCategory.OTHERS -> R.string.folder_category_others
}
