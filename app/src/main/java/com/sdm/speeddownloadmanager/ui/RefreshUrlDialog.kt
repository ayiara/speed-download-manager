package com.sdm.speeddownloadmanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular

@Composable
fun RefreshUrlDialog(
    target: DownloadItemUiModel,
    onDismiss: () -> Unit,
    onConfirm: (taskId: Long, newUrl: String, autoResume: Boolean) -> Unit,
    onSmartReAuth: ((DownloadItemUiModel) -> Unit)? = null
) {
    val context = LocalContext.current
    val invalidUrlError = stringResource(R.string.error_invalid_url)
    var newUrl by remember(target.id) { mutableStateOf(target.url) }
    var autoResume by remember(target.id) { mutableStateOf(true) }
    var urlError by remember(target.id) { mutableStateOf<String?>(null) }
    var clipboardSuggestion by remember(target.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(target.id) {
        val clipUrl = readHttpUrlFromClipboard(context)
        if (clipUrl != null && clipUrl != target.url) {
            clipboardSuggestion = clipUrl
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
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
                modifier = Modifier.fillMaxWidth(),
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
                }

                clipboardSuggestion?.let { suggested ->
                    AssistChip(
                        onClick = {
                            newUrl = suggested
                            urlError = null
                        },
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

                OutlinedTextField(
                    value = newUrl,
                    onValueChange = {
                        newUrl = it
                        urlError = null
                    },
                    label = { Text(stringResource(R.string.dialog_refresh_new_url_label)) },
                    placeholder = { Text(stringResource(R.string.dialog_add_url_placeholder)) },
                    singleLine = true,
                    isError = urlError != null,
                    supportingText = {
                        urlError?.let { Text(it) }
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val pasted = readTextFromClipboard(context)
                                if (!pasted.isNullOrBlank()) {
                                    newUrl = pasted.trim()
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

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(
                            role = Role.Checkbox,
                            onClick = { autoResume = !autoResume }
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = autoResume,
                        onCheckedChange = null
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
                onClick = {
                    val trimmed = newUrl.trim()
                    if (!FormatUtils.isValidHttpUrl(trimmed)) {
                        urlError = invalidUrlError
                    } else {
                        onConfirm(target.id, trimmed, autoResume)
                    }
                }
            ) {
                Text(
                    if (autoResume) {
                        stringResource(R.string.action_save_and_resume)
                    } else {
                        stringResource(R.string.action_save)
                    }
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
