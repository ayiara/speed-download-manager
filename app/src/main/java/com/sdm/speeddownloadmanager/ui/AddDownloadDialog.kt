package com.sdm.speeddownloadmanager.ui

import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme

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

@Composable
fun AddDownloadDialog(
    prefilledRequest: PrefilledDownloadRequest? = null,
    defaultThreadCount: Int = AppSettings.DEFAULT_THREAD_COUNT,
    onDismiss: () -> Unit,
    onConfirm: (
        url: String,
        customFileName: String?,
        threadCount: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?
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
                        onConfirm(
                            trimmed,
                            customFileName.trim().takeIf { it.isNotEmpty() },
                            threadCount,
                            effectiveCookie,
                            effectiveReferer,
                            effectiveUserAgent,
                            effectiveSourcePageUrl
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
