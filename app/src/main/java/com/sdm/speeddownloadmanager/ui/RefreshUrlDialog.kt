package com.sdm.speeddownloadmanager.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUrlInputSanitizer
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.RefreshIncompatibleReason
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular

@Composable
fun RefreshUrlDialog(
    target: DownloadItemUiModel,
    onDismiss: () -> Unit,
    onConfirm: (taskId: Long, newUrl: String, autoResume: Boolean) -> Unit,
    onSmartReAuth: ((DownloadItemUiModel) -> Unit)? = null,
    dialogState: RefreshUrlDialogState = RefreshUrlDialogState(),
    onConfirmRestartFromZero: ((taskId: Long, newUrl: String, autoResume: Boolean) -> Unit)? = null,
    onClearFeedback: () -> Unit = {},
    onOpenInSpeedBrowser: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val invalidUrlError = stringResource(R.string.error_invalid_url)
    var newUrl by remember(target.id) { mutableStateOf(target.url) }
    var autoResume by remember(target.id) { mutableStateOf(true) }
    var urlError by remember(target.id) { mutableStateOf<String?>(null) }
    var clipboardSuggestion by remember(target.id) { mutableStateOf<String?>(null) }

    val browseSourceUrl = remember(target.sourcePageUrl, target.referer) {
        listOfNotNull(
            target.sourcePageUrl?.trim()?.takeIf { FormatUtils.isValidHttpUrl(it) },
            target.referer?.trim()?.takeIf { FormatUtils.isValidHttpUrl(it) }
        ).firstOrNull()
    }

    LaunchedEffect(target.id) {
        val clipUrl = readHttpUrlFromClipboard(context)
        if (clipUrl != null && clipUrl != target.url) {
            clipboardSuggestion = clipUrl
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!dialogState.isProbing) onDismiss()
        },
        icon = {
            Icon(
                imageVector = Icons.Rounded.Link,
                contentDescription = null
            )
        },
        title = {
            Text(text = stringResource(R.string.dialog_refresh_title))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = target.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                val isSegmentStream = target.downloadType == DownloadType.HLS ||
                    target.downloadType == DownloadType.DASH
                val progressSummary = when {
                    isSegmentStream && target.totalSegments > 0 ->
                        stringResource(
                            R.string.card_segments_progress,
                            target.completedSegments,
                            target.totalSegments,
                            FormatUtils.formatBytes(target.downloadedBytes)
                        )
                    target.totalBytes > 0L ->
                        "${FormatUtils.formatBytes(target.downloadedBytes)} / ${FormatUtils.formatBytes(target.totalBytes)} (${target.percent}%)"
                    else ->
                        FormatUtils.formatBytes(target.downloadedBytes)
                }

                Text(
                    text = if (isSegmentStream) {
                        stringResource(R.string.dialog_refresh_hls_hint, progressSummary)
                    } else {
                        stringResource(R.string.dialog_refresh_chunk_hint, progressSummary)
                    },
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!target.sourcePageUrl.isNullOrBlank() && onSmartReAuth != null) {
                    FilledTonalButton(
                        onClick = { onSmartReAuth(target) },
                        enabled = !dialogState.isProbing,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.action_smart_reauth))
                    }
                    Text(
                        text = stringResource(R.string.dialog_refresh_smart_reauth_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider()
                } else if (browseSourceUrl != null && onOpenInSpeedBrowser != null) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onOpenInSpeedBrowser(browseSourceUrl)
                        },
                        enabled = !dialogState.isProbing,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.dialog_refresh_open_source_browser))
                    }
                    HorizontalDivider()
                }

                clipboardSuggestion?.let { suggested ->
                    AssistChip(
                        onClick = {
                            newUrl = suggested
                            urlError = null
                            onClearFeedback()
                        },
                        enabled = !dialogState.isProbing,
                        label = {
                            Text(
                                text = stringResource(R.string.action_use_clipboard_url),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = null
                            )
                        }
                    )
                }

                val activeErrorText = urlError ?: dialogState.errorMessage
                OutlinedTextField(
                    value = newUrl,
                    onValueChange = {
                        newUrl = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
                        urlError = null
                        if (dialogState.warning != null || dialogState.errorMessage != null) {
                            onClearFeedback()
                        }
                    },
                    enabled = !dialogState.isProbing,
                    label = { Text(stringResource(R.string.dialog_refresh_new_url_label)) },
                    placeholder = { Text(stringResource(R.string.dialog_add_url_placeholder)) },
                    singleLine = true,
                    isError = activeErrorText != null,
                    supportingText = {
                        activeErrorText?.let { Text(it) }
                    },
                    trailingIcon = {
                        IconButton(
                            enabled = !dialogState.isProbing,
                            onClick = {
                                val pasted = readTextFromClipboard(context)
                                if (!pasted.isNullOrBlank()) {
                                    newUrl = BrowserUrlInputSanitizer.stripStrayDotSpaces(pasted.trim())
                                    urlError = null
                                    onClearFeedback()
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
                        imeAction = ImeAction.Done
                    ),
                    colors = SdmTheme.outlinedTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                // Probe mismatch warning banner (prevents partial-file corruption)
                dialogState.warning?.let { warning ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = SdmTheme.colors.warningContainer.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, SdmTheme.colors.warning.copy(alpha = 0.55f))
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = SdmTheme.colors.onWarningContainer,
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(18.dp)
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.dialog_refresh_incompatible_title),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SdmTheme.colors.onWarningContainer
                                    )
                                    val bodyText = when (warning.reason) {
                                        RefreshIncompatibleReason.CONTENT_LENGTH_MISMATCH ->
                                            stringResource(
                                                R.string.dialog_refresh_size_mismatch_body,
                                                FormatUtils.formatBytes(warning.previousTotalBytes),
                                                FormatUtils.formatBytes(warning.probedContentLength)
                                            )
                                        RefreshIncompatibleReason.RANGE_NOT_SUPPORTED ->
                                            stringResource(R.string.dialog_refresh_range_unsupported_body)
                                    }
                                    Text(
                                        text = bodyText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SdmTheme.colors.onWarningContainer
                                    )
                                }
                            }

                            if (onConfirmRestartFromZero != null) {
                                Button(
                                    onClick = {
                                        onConfirmRestartFromZero(
                                            target.id,
                                            warning.candidateUrl,
                                            warning.autoResume
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = SdmTheme.colors.warning,
                                        contentColor = MaterialTheme.colorScheme.surface
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.action_restart_from_zero),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(
                            enabled = !dialogState.isProbing,
                            role = Role.Checkbox,
                            onClick = { autoResume = !autoResume }
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = autoResume,
                        onCheckedChange = null,
                        enabled = !dialogState.isProbing
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.dialog_refresh_auto_resume),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !dialogState.isProbing,
                onClick = {
                    val trimmed = BrowserUrlInputSanitizer.stripStrayDotSpaces(newUrl).trim()
                    if (!FormatUtils.isValidHttpUrl(trimmed)) {
                        urlError = invalidUrlError
                    } else {
                        onConfirm(target.id, trimmed, autoResume)
                    }
                }
            ) {
                if (dialogState.isProbing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.dialog_refresh_verifying))
                } else {
                    Text(
                        if (autoResume) {
                            stringResource(R.string.action_save_and_resume)
                        } else {
                            stringResource(R.string.action_save)
                        }
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !dialogState.isProbing,
                onClick = onDismiss
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
