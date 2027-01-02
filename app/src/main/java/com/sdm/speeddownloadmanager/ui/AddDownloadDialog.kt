package com.sdm.speeddownloadmanager.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUrlInputSanitizer
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.DownloadScheduleConfig
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.dash.DashManifestParser
import com.sdm.speeddownloadmanager.engine.extractor.ExtractorUrlRouter
import com.sdm.speeddownloadmanager.engine.extractor.UrlRoute
import com.sdm.speeddownloadmanager.browser.DetectedMediaType
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.util.AutoOrganizeFolderHelper
import com.sdm.speeddownloadmanager.util.ChecksumParseResult
import com.sdm.speeddownloadmanager.util.ChecksumValidator
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.FileCategory
import com.sdm.speeddownloadmanager.util.FileCategoryMapper
import com.sdm.speeddownloadmanager.util.HeaderValidationError

data class PrefilledDownloadRequest(
    val url: String,
    val suggestedFileName: String? = null,
    val cookie: String? = null,
    val referer: String? = null,
    val userAgent: String? = null,
    val customHeadersJson: String = "",
    val sourceLabel: String? = null,
    val sourcePageUrl: String? = null,
    val detectedType: DetectedMediaType? = null
) {
    val hasSessionHeaders: Boolean
        get() = !cookie.isNullOrBlank() || !referer.isNullOrBlank() || customHeadersJson.isNotBlank()
}

private data class EditableHeaderRow(
    val id: Long,
    val name: String = "",
    val value: String = ""
)

private val QUICK_HEADER_PRESETS = listOf("Referer", "Cookie", "User-Agent", "Authorization")

private sealed interface DestinationFolderChoice {
    data object Auto : DestinationFolderChoice
    data object RootDownloads : DestinationFolderChoice
    data class Category(val category: FileCategory) : DestinationFolderChoice
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddDownloadDialog(
    prefilledRequest: PrefilledDownloadRequest? = null,
    defaultThreadCount: Int = AppSettings.DEFAULT_THREAD_COUNT,
    autoCategorizeEnabled: Boolean = true,
    autoOrganizeByFileType: Boolean = false,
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
        targetSubdir: String?,
        customHeadersJson: String,
        expectedChecksum: String?
    ) -> Unit,
    onPeekZip: (
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?
    ) -> Unit = { _, _, _, _, _ -> },
    onOpenVideoExtractor: (
        url: String,
        headers: Map<String, String>
    ) -> Unit = { _, _ -> },
    onOpenInSpeedBrowser: (url: String) -> Unit = {},
    onOpenBatchQueue: (() -> Unit)? = null,
    defaultWifiOnly: Boolean = false,
    onScheduleConfirm: ((
        url: String,
        customFileName: String?,
        threadCount: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?,
        category: String?,
        targetSubdir: String?,
        customHeadersJson: String,
        scheduleConfig: DownloadScheduleConfig,
        expectedChecksum: String?
    ) -> Unit)? = null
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
    var selectedScheduleConfig by remember(prefilledRequest) {
        mutableStateOf<DownloadScheduleConfig?>(null)
    }
    var showSchedulePicker by remember { mutableStateOf(false) }
    var expectedChecksumInput by remember(prefilledRequest) { mutableStateOf("") }
    val parsedExpectedChecksum = remember(expectedChecksumInput) {
        ChecksumValidator.parse(expectedChecksumInput)
    }
    val isChecksumInvalid = parsedExpectedChecksum is ChecksumParseResult.Invalid
    var destinationChoice by remember(prefilledRequest) {
        mutableStateOf<DestinationFolderChoice>(DestinationFolderChoice.Auto)
    }
    var showDestinationMenu by remember { mutableStateOf(false) }
    var urlError by remember { mutableStateOf<String?>(null) }
    var headersError by remember { mutableStateOf<String?>(null) }
    var detectedFromClipboard by remember(prefilledRequest) { mutableStateOf(false) }
    var nextHeaderRowId by remember(prefilledRequest) { mutableStateOf(100L) }
    var headerRows by remember(prefilledRequest) {
        val parsed = CustomHeadersParser.parseJson(prefilledRequest?.customHeadersJson)
        val initial = parsed.entries.mapIndexed { idx, (k, v) ->
            EditableHeaderRow(id = idx.toLong() + 1L, name = k, value = v)
        }
        mutableStateOf(initial)
    }
    var showAdvancedHeaders by remember(prefilledRequest) {
        mutableStateOf(headerRows.isNotEmpty())
    }
    val blankHeaderNameError = stringResource(R.string.dialog_add_header_error_blank_name)
    val invalidHeaderError = stringResource(R.string.dialog_add_header_error_invalid)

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
    val isDashLink = remember(url) { DashManifestParser.isDashUrl(url) }
    val isZipLink = remember(url) { FormatUtils.isValidHttpUrl(url) && FormatUtils.isZipUrl(url) }
    val urlRoute = remember(url) {
        val trimmed = url.trim()
        if (FormatUtils.isValidHttpUrl(trimmed)) ExtractorUrlRouter.classifyUrl(trimmed) else null
    }
    val isExtractorPlatformLink = urlRoute == UrlRoute.EXTRACTOR_PLATFORM && !isHlsLink && !isDashLink
    val isBrowserGrabberPageLink = urlRoute == UrlRoute.BROWSER_GRABBER_PAGE && !isHlsLink && !isDashLink && !isZipLink
    val autoDetectedCategory = remember(url, customFileName, isHlsLink, isDashLink) {
        if (isHlsLink || isDashLink) {
            FileCategory.VIDEO
        } else {
            FileCategoryMapper.resolveCategoryFromUrl(
                url = url,
                customFileName = customFileName.trim().takeIf { it.isNotEmpty() }
            )
        }
    }
    val autoOrganizeCategory = remember(autoDetectedCategory) {
        AutoOrganizeFolderHelper.resolveCategory(autoDetectedCategory)
    }
    val resolvedDisplayPath = remember(
        destinationChoice,
        autoDetectedCategory,
        autoOrganizeCategory,
        autoCategorizeEnabled,
        autoOrganizeByFileType
    ) {
        val rawRelativePath = when (val choice = destinationChoice) {
            DestinationFolderChoice.Auto -> {
                if (autoOrganizeByFileType) {
                    "${FileCategoryMapper.ROOT_DOWNLOADS_DIR}/${FileExporter.APP_FOLDER_NAME}/${autoOrganizeCategory.folderName}"
                } else {
                    FileCategoryMapper.buildRelativePath(
                        category = autoDetectedCategory,
                        autoCategorizeEnabled = autoCategorizeEnabled
                    )
                }
            }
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
    val inferredName = remember(url, isHlsLink, isDashLink, autoNamePlaceholder) {
        if (FormatUtils.isValidHttpUrl(url)) {
            when {
                isHlsLink -> DownloadRepository.inferHlsFileNameFromUrl(url)
                isDashLink -> DownloadRepository.inferDashFileNameFromUrl(url)
                else -> DownloadRepository.inferFileNameFromUrl(url)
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
                if (prefilledRequest == null && onOpenBatchQueue != null) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenBatchQueue),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.dialog_add_batch_queue_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = stringResource(R.string.dialog_add_batch_queue_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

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
                        url = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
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
                            isDashLink -> Text(stringResource(R.string.dialog_add_dash_detected))
                            isExtractorPlatformLink -> Text(stringResource(R.string.dialog_add_platform_detected))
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
                                    url = BrowserUrlInputSanitizer.stripStrayDotSpaces(pasted.trim())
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
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        capitalization = KeyboardCapitalization.None,
                        imeAction = ImeAction.Next
                    ),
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

                if (isBrowserGrabberPageLink) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        AssistChip(
                            onClick = {
                                val trimmed = url.trim()
                                val nonEmptyRows = headerRows.filter { it.name.isNotBlank() || it.value.isNotBlank() }
                                val headers = buildExtractorHeadersMap(
                                    cookie = effectiveCookie,
                                    referer = effectiveReferer,
                                    userAgent = effectiveUserAgent,
                                    customRows = nonEmptyRows
                                )
                                onOpenVideoExtractor(trimmed, headers)
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.SmartDisplay,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.dialog_add_extract_video_chip),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        )
                        AssistChip(
                            onClick = {
                                onOpenInSpeedBrowser(url.trim())
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Public,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.dialog_add_open_browser_chip),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        )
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
                        val autoSummaryTarget = when {
                            autoOrganizeByFileType -> autoOrganizeCategory.folderName
                            autoCategorizeEnabled -> stringResource(autoDetectedCategory.labelRes())
                            else -> stringResource(R.string.card_folder_downloads)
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

                // Collapsible Advanced Options (Connections & Custom Headers)
                val configuredHeaderCount = headerRows.count { it.name.isNotBlank() }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (headersError != null || isChecksumInvalid) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                        }
                    )
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAdvancedHeaders = !showAdvancedHeaders }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.dialog_add_advanced_headers),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                val summaryText = if (configuredHeaderCount > 0) {
                                    "${stringResource(R.string.dialog_add_threads_value, threadCount)} • ${
                                        stringResource(R.string.dialog_add_headers_count, configuredHeaderCount)
                                    }"
                                } else {
                                    stringResource(R.string.dialog_add_threads_value, threadCount)
                                }
                                Text(
                                    text = summaryText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (configuredHeaderCount > 0) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            Icon(
                                imageVector = if (showAdvancedHeaders) {
                                    Icons.Rounded.ExpandLess
                                } else {
                                    Icons.Rounded.ExpandMore
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = showAdvancedHeaders) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ThreadSelectorControl(
                                    threadCount = threadCount,
                                    onThreadCountChange = { threadCount = it },
                                    title = stringResource(R.string.dialog_add_threads_label),
                                    helperText = stringResource(R.string.dialog_add_threads_helper)
                                )

                                HorizontalDivider()

                                OutlinedTextField(
                                    value = expectedChecksumInput,
                                    onValueChange = { expectedChecksumInput = it },
                                    label = { Text(stringResource(R.string.dialog_add_checksum_label)) },
                                    placeholder = { Text(stringResource(R.string.dialog_add_checksum_placeholder)) },
                                    singleLine = true,
                                    isError = isChecksumInvalid,
                                    supportingText = {
                                        when (val parsed = parsedExpectedChecksum) {
                                            ChecksumParseResult.Invalid -> Text(
                                                text = stringResource(R.string.dialog_add_checksum_invalid),
                                                color = MaterialTheme.colorScheme.error
                                            )
                                            is ChecksumParseResult.Valid -> Text(
                                                text = stringResource(
                                                    R.string.dialog_add_checksum_detected,
                                                    parsed.checksum.algorithm.displayName
                                                ),
                                                color = SdmTheme.colors.success
                                            )
                                            ChecksumParseResult.Empty -> Text(
                                                text = stringResource(R.string.dialog_add_checksum_helper)
                                            )
                                        }
                                    },
                                    trailingIcon = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (expectedChecksumInput.isNotEmpty()) {
                                                IconButton(onClick = { expectedChecksumInput = "" }) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Close,
                                                        contentDescription = stringResource(R.string.action_clear),
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                            IconButton(
                                                onClick = {
                                                    readTextFromClipboard(context)?.let { pasted ->
                                                        expectedChecksumInput = pasted
                                                    }
                                                }
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.ContentPaste,
                                                    contentDescription = stringResource(R.string.cd_paste_clipboard),
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    },
                                    colors = SdmTheme.outlinedTextFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                HorizontalDivider()

                                Text(
                                    text = stringResource(R.string.dialog_add_headers_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    QUICK_HEADER_PRESETS.forEach { presetName ->
                                        AssistChip(
                                            onClick = {
                                                headersError = null
                                                val alreadyExists = headerRows.any {
                                                    it.name.equals(presetName, ignoreCase = true)
                                                }
                                                if (!alreadyExists) {
                                                    val prefillVal = when (presetName) {
                                                        "Referer" -> effectiveReferer.orEmpty()
                                                        "Cookie" -> effectiveCookie.orEmpty()
                                                        "User-Agent" -> effectiveUserAgent.orEmpty()
                                                        else -> ""
                                                    }
                                                    val rowId = nextHeaderRowId++
                                                    headerRows = headerRows + EditableHeaderRow(
                                                        id = rowId,
                                                        name = presetName,
                                                        value = prefillVal
                                                    )
                                                }
                                            },
                                            label = {
                                                Text(
                                                    text = "+ $presetName",
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                        )
                                    }
                                }

                                headerRows.forEach { row ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = row.name,
                                            onValueChange = { updatedName ->
                                                headersError = null
                                                headerRows = headerRows.map { item ->
                                                    if (item.id == row.id) item.copy(name = updatedName) else item
                                                }
                                            },
                                            label = { Text(stringResource(R.string.dialog_add_header_name_label)) },
                                            singleLine = true,
                                            colors = SdmTheme.outlinedTextFieldColors(),
                                            modifier = Modifier.weight(0.42f)
                                        )
                                        OutlinedTextField(
                                            value = row.value,
                                            onValueChange = { updatedVal ->
                                                headersError = null
                                                headerRows = headerRows.map { item ->
                                                    if (item.id == row.id) item.copy(value = updatedVal) else item
                                                }
                                            },
                                            label = { Text(stringResource(R.string.dialog_add_header_value_label)) },
                                            singleLine = true,
                                            colors = SdmTheme.outlinedTextFieldColors(),
                                            modifier = Modifier.weight(0.58f)
                                        )
                                        IconButton(
                                            onClick = {
                                                headersError = null
                                                headerRows = headerRows.filterNot { it.id == row.id }
                                            },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = stringResource(R.string.cd_remove_header_row),
                                                modifier = Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }

                                if (headersError != null) {
                                    Text(
                                        text = headersError!!,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }

                                TextButton(
                                    onClick = {
                                        headersError = null
                                        if (headerRows.size < CustomHeadersParser.MAX_HEADERS) {
                                            val rowId = nextHeaderRowId++
                                            headerRows = headerRows + EditableHeaderRow(id = rowId)
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.dialog_add_header_add))
                                }
                            }
                        }
                    }
                }

                if (onScheduleConfirm != null && !isExtractorPlatformLink) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showSchedulePicker = true },
                        shape = RoundedCornerShape(12.dp),
                        color = if (selectedScheduleConfig != null) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (selectedScheduleConfig != null) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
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
                                    text = stringResource(
                                        if (selectedScheduleConfig != null) {
                                            R.string.dialog_add_schedule_selected_title
                                        } else {
                                            R.string.dialog_add_schedule_title
                                        }
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = selectedScheduleConfig?.let { cfg ->
                                        formatScheduledTime(context, cfg.scheduledAtMs)
                                    } ?: stringResource(R.string.dialog_add_schedule_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (selectedScheduleConfig != null) {
                                IconButton(
                                    onClick = { selectedScheduleConfig = null },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.action_cancel_schedule),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = BrowserUrlInputSanitizer.stripStrayDotSpaces(url).trim()
                    if (!FormatUtils.isValidHttpUrl(trimmed)) {
                        urlError = invalidUrlError
                        return@Button
                    }

                    // Validate non-empty custom header rows
                    val nonEmptyRows = headerRows.filter { it.name.isNotBlank() || it.value.isNotBlank() }
                    for (row in nonEmptyRows) {
                        val validationError = CustomHeadersParser.validateEntry(row.name, row.value)
                        if (validationError != null) {
                            showAdvancedHeaders = true
                            headersError = when (validationError) {
                                HeaderValidationError.BLANK_NAME -> blankHeaderNameError
                                HeaderValidationError.INVALID_NAME_CHARS,
                                HeaderValidationError.HEADER_INJECTION_DETECTED,
                                HeaderValidationError.INVALID_VALUE_CHARS -> invalidHeaderError
                            }
                            return@Button
                        }
                    }

                    val serializedCustomHeaders = CustomHeadersParser.serializeToJson(
                        CustomHeadersParser.sanitizePairs(nonEmptyRows.map { it.name to it.value })
                    )

                    if (ExtractorUrlRouter.classifyUrl(trimmed) == UrlRoute.EXTRACTOR_PLATFORM &&
                        !isHlsLink &&
                        !isDashLink
                    ) {
                        val extractorHeaders = buildExtractorHeadersMap(
                            cookie = effectiveCookie,
                            referer = effectiveReferer,
                            userAgent = effectiveUserAgent,
                            customRows = nonEmptyRows
                        )
                        onOpenVideoExtractor(trimmed, extractorHeaders)
                        return@Button
                    }

                    val trimmedName = customFileName.trim().takeIf { it.isNotEmpty() }
                    val resolvedCategory = when (val choice = destinationChoice) {
                        DestinationFolderChoice.Auto -> autoDetectedCategory.folderName
                        DestinationFolderChoice.RootDownloads -> autoDetectedCategory.folderName
                        is DestinationFolderChoice.Category -> choice.category.folderName
                    }
                    val resolvedTargetSubdir = when (val choice = destinationChoice) {
                        DestinationFolderChoice.Auto -> {
                            if (autoOrganizeByFileType || !autoCategorizeEnabled) {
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
                    if (isChecksumInvalid) {
                        showAdvancedHeaders = true
                        return@Button
                    }
                    val normalizedExpectedChecksum =
                        (parsedExpectedChecksum as? ChecksumParseResult.Valid)?.checksum?.normalizedHex
                    val activeSchedule = selectedScheduleConfig
                    if (activeSchedule != null && onScheduleConfirm != null) {
                        onScheduleConfirm(
                            trimmed,
                            trimmedName,
                            threadCount,
                            effectiveCookie,
                            effectiveReferer,
                            effectiveUserAgent,
                            effectiveSourcePageUrl,
                            resolvedCategory,
                            resolvedTargetSubdir,
                            serializedCustomHeaders,
                            activeSchedule,
                            normalizedExpectedChecksum
                        )
                    } else {
                        onConfirm(
                            trimmed,
                            trimmedName,
                            threadCount,
                            effectiveCookie,
                            effectiveReferer,
                            effectiveUserAgent,
                            effectiveSourcePageUrl,
                            resolvedCategory,
                            resolvedTargetSubdir,
                            serializedCustomHeaders,
                            normalizedExpectedChecksum
                        )
                    }
                }
            ) {
                Text(
                    stringResource(
                        if (selectedScheduleConfig != null && onScheduleConfirm != null && !isExtractorPlatformLink) {
                            R.string.action_schedule
                        } else {
                            R.string.action_download
                        }
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )

    if (showSchedulePicker) {
        ScheduleDownloadDialog(
            activeScheduledTimeMs = selectedScheduleConfig?.scheduledAtMs,
            wifiOnly = defaultWifiOnly,
            initialEndAtMs = selectedScheduleConfig?.scheduleEndAtMs,
            initialConstraintsMask = selectedScheduleConfig?.constraintsMask ?: 0,
            onDismiss = { showSchedulePicker = false },
            onCancelSchedule = {
                selectedScheduleConfig = null
                showSchedulePicker = false
            },
            onConfirmScheduleConfig = { config ->
                selectedScheduleConfig = config
                showSchedulePicker = false
            }
        )
    }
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

private fun buildExtractorHeadersMap(
    cookie: String?,
    referer: String?,
    userAgent: String?,
    customRows: List<EditableHeaderRow>
): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    userAgent?.trim()?.takeIf { it.isNotEmpty() }?.let { map["User-Agent"] = it }
    referer?.trim()?.takeIf { it.isNotEmpty() }?.let { map["Referer"] = it }
    cookie?.trim()?.takeIf { it.isNotEmpty() }?.let { map["Cookie"] = it }
    val sanitizedCustom = CustomHeadersParser.sanitizePairs(customRows.map { it.name to it.value })
    map.putAll(sanitizedCustom)
    return map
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
