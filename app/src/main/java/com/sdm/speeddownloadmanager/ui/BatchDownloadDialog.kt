package com.sdm.speeddownloadmanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUrlInputSanitizer
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.ui.theme.tabular

@Composable
fun BatchDownloadDialog(
    defaultThreadCount: Int = AppSettings.DEFAULT_THREAD_COUNT,
    onDismiss: () -> Unit,
    onConfirm: (urls: List<String>, threadCount: Int, startImmediately: Boolean) -> Unit
) {
    val context = LocalContext.current
    var rawUrlsText by remember { mutableStateOf("") }
    var threadCount by remember(defaultThreadCount) {
        mutableIntStateOf(
            defaultThreadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        )
    }
    var startImmediately by remember { mutableStateOf(true) }

    val parsedLines = remember(rawUrlsText) {
        rawUrlsText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }
    val validUrls = remember(parsedLines) {
        parsedLines.filter { FormatUtils.isValidHttpUrl(it) }.distinct()
    }
    val invalidCount = remember(parsedLines) {
        parsedLines.count { !FormatUtils.isValidHttpUrl(it) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                contentDescription = null
            )
        },
        title = {
            Text(text = stringResource(R.string.dialog_batch_title))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.dialog_batch_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = {
                            val pasted = readTextFromClipboard(context)
                            if (!pasted.isNullOrBlank()) {
                                rawUrlsText = if (rawUrlsText.isBlank()) {
                                    pasted
                                } else {
                                    "${rawUrlsText.trimEnd()}\n$pasted"
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentPaste,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_paste_clipboard))
                    }

                    if (rawUrlsText.isNotEmpty()) {
                        TextButton(onClick = { rawUrlsText = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.ClearAll,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.action_clear))
                        }
                    }
                }

                OutlinedTextField(
                    value = rawUrlsText,
                    onValueChange = {
                        rawUrlsText = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
                    },
                    label = { Text(stringResource(R.string.dialog_batch_urls_label)) },
                    placeholder = {
                        Text("https://example.com/file1.zip\nhttps://example.com/file2.mp4")
                    },
                    minLines = 5,
                    maxLines = 8,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        capitalization = KeyboardCapitalization.None
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = if (validUrls.isNotEmpty()) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.dialog_batch_valid_count, validUrls.size),
                            style = MaterialTheme.typography.labelLarge.tabular(),
                            fontWeight = FontWeight.SemiBold,
                            color = if (validUrls.isNotEmpty()) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        if (invalidCount > 0) {
                            Text(
                                text = stringResource(R.string.dialog_batch_ignored_count, invalidCount),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                ThreadSelectorControl(
                    threadCount = threadCount,
                    onThreadCountChange = { threadCount = it },
                    title = stringResource(R.string.dialog_batch_threads_label),
                    helperText = null
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { startImmediately = !startImmediately }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = startImmediately,
                        onCheckedChange = { startImmediately = it }
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.dialog_batch_start_now),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))
            }
        },
        confirmButton = {
            Button(
                enabled = validUrls.isNotEmpty(),
                onClick = { onConfirm(validUrls, threadCount, startImmediately) }
            ) {
                Text(stringResource(R.string.action_add_count, validUrls.size))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
