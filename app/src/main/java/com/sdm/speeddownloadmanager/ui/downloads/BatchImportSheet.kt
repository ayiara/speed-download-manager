package com.sdm.speeddownloadmanager.ui.downloads

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUrlInputSanitizer
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.DownloadScheduleConfig
import com.sdm.speeddownloadmanager.ui.ScheduleDownloadDialog
import com.sdm.speeddownloadmanager.ui.ThreadSelectorControl
import com.sdm.speeddownloadmanager.ui.readTextFromClipboard
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import com.sdm.speeddownloadmanager.util.BatchUrlParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BatchImportSheet(
    defaultThreadCount: Int = AppSettings.DEFAULT_THREAD_COUNT,
    defaultWifiOnly: Boolean = false,
    onDismiss: () -> Unit,
    onQueueDownloads: (urls: List<String>, threadCount: Int, groupTitle: String?) -> Unit,
    onScheduleDownloads: ((urls: List<String>, threadCount: Int, groupTitle: String?, scheduleConfig: DownloadScheduleConfig) -> Unit)? = null
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var rawUrlsText by remember { mutableStateOf("") }
    var groupName by remember { mutableStateOf("") }
    var userEditedGroupName by remember { mutableStateOf(false) }
    var showSchedulePicker by remember { mutableStateOf(false) }
    var threadCount by remember(defaultThreadCount) {
        mutableIntStateOf(
            defaultThreadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        )
    }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    val parseResult = remember(rawUrlsText) { BatchUrlParser.parse(rawUrlsText) }
    val validCount = parseResult.validUrls.size

    val importFailedMsg = stringResource(R.string.batch_import_txt_failed)
    val clipboardEmptyMsg = stringResource(R.string.batch_clipboard_empty)

    val openTxtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                readTextDocumentSafely(context, uri)
            }
            if (loaded == null) {
                statusIsError = true
                statusNotice = importFailedMsg
            } else {
                val (fileName, textContent) = loaded
                val importedCount = BatchUrlParser.parse(textContent).validUrls.size
                rawUrlsText = if (rawUrlsText.isBlank()) {
                    textContent
                } else {
                    "${rawUrlsText.trimEnd()}\n$textContent"
                }
                if (!userEditedGroupName && groupName.isBlank()) {
                    BatchUrlParser.deriveGroupTitleFromFileName(fileName)?.let { derived ->
                        groupName = derived
                    }
                }
                statusIsError = false
                statusNotice = resources.getString(
                    R.string.batch_import_txt_loaded,
                    importedCount,
                    fileName
                )
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(10.dp).size(22.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.batch_sheet_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.batch_sheet_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Action chips: Paste from Clipboard + Import .txt + Clear
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        val pasted = readTextFromClipboard(context)
                        if (pasted.isNullOrBlank()) {
                            statusIsError = true
                            statusNotice = clipboardEmptyMsg
                        } else {
                            rawUrlsText = if (rawUrlsText.isBlank()) {
                                pasted
                            } else {
                                "${rawUrlsText.trimEnd()}\n$pasted"
                            }
                            statusIsError = false
                            statusNotice = null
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

                FilledTonalButton(
                    onClick = {
                        openTxtLauncher.launch(arrayOf("text/plain"))
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.UploadFile,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.batch_action_import_txt))
                }

                if (rawUrlsText.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            rawUrlsText = ""
                            if (!userEditedGroupName) {
                                groupName = ""
                            }
                            statusNotice = null
                            statusIsError = false
                        }
                    ) {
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

            statusNotice?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (statusIsError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            }

            OutlinedTextField(
                value = rawUrlsText,
                onValueChange = {
                    rawUrlsText = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
                    statusNotice = null
                },
                label = { Text(stringResource(R.string.dialog_batch_urls_label)) },
                placeholder = {
                    Text("# Comments start with #\nhttps://example.com/file1.zip\nhttps://example.com/file2.mp4")
                },
                minLines = 5,
                maxLines = 9,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None
                ),
                colors = SdmTheme.outlinedTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = groupName,
                onValueChange = {
                    groupName = it
                    userEditedGroupName = it.isNotBlank()
                },
                label = { Text(stringResource(R.string.batch_group_name_label)) },
                placeholder = { Text(stringResource(R.string.batch_group_name_default)) },
                singleLine = true,
                colors = SdmTheme.outlinedTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            // Live parse summary
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = if (validCount > 0) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                border = SdmTheme.cardBorder
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = when {
                            validCount > 0 && parseResult.skippedCount > 0 -> stringResource(
                                R.string.batch_summary_valid_with_skipped,
                                validCount,
                                parseResult.skippedCount
                            )
                            validCount > 0 -> stringResource(R.string.batch_summary_valid, validCount)
                            else -> stringResource(R.string.batch_summary_empty)
                        },
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        fontWeight = FontWeight.SemiBold,
                        color = if (validCount > 0) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )

                    if (parseResult.duplicateCount > 0 ||
                        parseResult.invalidCount > 0 ||
                        parseResult.extractorUrlCount > 0
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (parseResult.extractorUrlCount > 0) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.batch_summary_extractor_links,
                                            parseResult.extractorUrlCount
                                        ),
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            if (parseResult.duplicateCount > 0) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = SdmTheme.colors.warningContainer
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.batch_summary_duplicates,
                                            parseResult.duplicateCount
                                        ),
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = SdmTheme.colors.onWarningContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            if (parseResult.invalidCount > 0) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.errorContainer
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.batch_summary_invalid,
                                            parseResult.invalidCount
                                        ),
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            ThreadSelectorControl(
                threadCount = threadCount,
                onThreadCountChange = { threadCount = it },
                title = stringResource(R.string.dialog_batch_threads_label),
                helperText = null
            )

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onDismiss
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                if (onScheduleDownloads != null) {
                    OutlinedButton(
                        enabled = validCount > 0,
                        onClick = { showSchedulePicker = true }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Schedule,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_schedule))
                    }
                }
                Button(
                    enabled = validCount > 0,
                    onClick = {
                        val trimmedGroup = groupName.trim().takeIf { it.isNotEmpty() }
                        onQueueDownloads(parseResult.validUrls, threadCount, trimmedGroup)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (validCount > 0) {
                            stringResource(R.string.batch_action_queue_downloads, validCount)
                        } else {
                            stringResource(R.string.batch_action_queue_downloads_empty)
                        }
                    )
                }
            }
        }
    }

    if (showSchedulePicker && onScheduleDownloads != null) {
        ScheduleDownloadDialog(
            activeScheduledTimeMs = null,
            wifiOnly = defaultWifiOnly,
            onDismiss = { showSchedulePicker = false },
            showCancelButton = false,
            onConfirmScheduleConfig = { config ->
                showSchedulePicker = false
                val trimmedGroup = groupName.trim().takeIf { it.isNotEmpty() }
                onScheduleDownloads(parseResult.validUrls, threadCount, trimmedGroup, config)
            }
        )
    }
}

private fun readTextDocumentSafely(context: Context, uri: Uri): Pair<String, String>? {
    return runCatching {
        val displayName = resolveDocumentDisplayName(context, uri) ?: "urls.txt"
        val content = context.contentResolver.openInputStream(uri)?.use { stream ->
            stream.bufferedReader(Charsets.UTF_8).use { reader ->
                reader.readText()
            }
        } ?: return null
        displayName to content
    }.getOrNull()
}

private fun resolveDocumentDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx) else null
        }
    }.getOrNull()
}
