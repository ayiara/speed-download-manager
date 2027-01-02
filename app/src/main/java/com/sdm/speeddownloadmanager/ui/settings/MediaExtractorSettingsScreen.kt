package com.sdm.speeddownloadmanager.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.VerifiedUser
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstallState
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.ui.SettingsUiState
import com.sdm.speeddownloadmanager.ui.components.SdmMorphActionButton
import com.sdm.speeddownloadmanager.ui.components.SdmMorphButtonStyle
import com.sdm.speeddownloadmanager.ui.components.rememberTransientMorphState
import com.sdm.speeddownloadmanager.ui.components.SdmSquashSwitch
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import kotlinx.coroutines.delay

object MediaExtractorSettingsTestTags {
    const val MANAGEMENT_CARD = "settings_ytdlp_management_card"
    const val STATUS_BADGE = "settings_ytdlp_status_badge"
    const val INSTALL_OR_UPDATE_BUTTON = "settings_ytdlp_install_update_button"
    const val UNINSTALL_BUTTON = "settings_ytdlp_uninstall_button"
}

@Composable
fun MediaExtractorSettingsScreen(
    uiState: SettingsUiState,
    highlightKey: String?,
    onClearHighlight: () -> Unit,
    onNavigateBack: () -> Unit,
    onInstallOrUpdateClick: () -> Unit,
    onUninstallClick: () -> Unit,
    modifier: Modifier = Modifier,
    onUniversalCookieSyncChange: (Boolean) -> Unit = {},
    onImportCookiesTxt: (Uri) -> Unit = {},
    onClearCookiesTxt: () -> Unit = {}
) {
    var activeHighlight by remember { mutableStateOf(highlightKey) }
    val cookieFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportCookiesTxt(uri)
        }
    }

    LaunchedEffect(highlightKey) {
        if (highlightKey != null) {
            activeHighlight = highlightKey
            delay(1_600L)
            activeHighlight = null
            onClearHighlight()
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_hub_extractor_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = SettingsHighlightKeys.MEDIA_EXTRACTOR) {
                YtDlpManagementCard(
                    installState = uiState.ytDlpInstallState,
                    isAbiSupported = uiState.isExtractorAbiSupported,
                    isHighlighted = activeHighlight == SettingsHighlightKeys.MEDIA_EXTRACTOR,
                    onInstallOrUpdateClick = onInstallOrUpdateClick,
                    onUninstallClick = onUninstallClick
                )
            }

            item(key = SettingsHighlightKeys.BROWSER_COOKIE_SYNC) {
                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.BROWSER_COOKIE_SYNC,
                    contentPadding = PaddingValues(16.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Cookie,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = stringResource(R.string.settings_extractor_cookie_sync_card_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_extractor_cookie_sync_title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.settings_extractor_cookie_sync_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SdmSquashSwitch(
                                checked = uiState.settings.universalBrowserCookieSync,
                                onCheckedChange = onUniversalCookieSyncChange
                            )
                        }

                        SettingsGroupDivider()

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_extractor_cookies_txt_title),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (uiState.importedCookieStatus.hasImportedFile) {
                                    stringResource(
                                        R.string.settings_extractor_cookies_txt_active,
                                        uiState.importedCookieStatus.cookieCount,
                                        uiState.importedCookieStatus.domainCount
                                    )
                                } else {
                                    stringResource(R.string.settings_extractor_cookies_txt_none)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { cookieFilePicker.launch(arrayOf("text/plain", "*/*")) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.UploadFile,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(text = stringResource(R.string.settings_extractor_cookies_txt_import))
                                }
                                if (uiState.importedCookieStatus.hasImportedFile) {
                                    OutlinedButton(onClick = onClearCookiesTxt) {
                                        Text(text = stringResource(R.string.settings_extractor_cookies_txt_clear))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Reusable card managing standalone `yt-dlp` installation, SHA-256 verified updates,
 * and clean uninstallation. Reads status purely from [installState] without spawning Python.
 */
@Composable
fun YtDlpManagementCard(
    installState: YtDlpInstallState,
    isAbiSupported: Boolean,
    onInstallOrUpdateClick: () -> Unit,
    onUninstallClick: () -> Unit,
    modifier: Modifier = Modifier,
    isHighlighted: Boolean = false
) {
    val isBusy = installState is YtDlpInstallState.Checking ||
        installState is YtDlpInstallState.Downloading ||
        installState is YtDlpInstallState.Verifying
    val isInstalled = installState is YtDlpInstallState.Ready

    val statusText = when (installState) {
        is YtDlpInstallState.Ready ->
            stringResource(R.string.settings_extractor_status_active, installState.version)
        is YtDlpInstallState.Checking,
        is YtDlpInstallState.Downloading,
        is YtDlpInstallState.Verifying ->
            stringResource(R.string.settings_extractor_status_updating)
        is YtDlpInstallState.NotInstalled,
        is YtDlpInstallState.Error ->
            stringResource(R.string.settings_extractor_status_not_installed)
    }

    SettingsGroupCard(
        modifier = modifier.testTag(MediaExtractorSettingsTestTags.MANAGEMENT_CARD),
        isHighlighted = isHighlighted,
        contentPadding = PaddingValues(16.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.SmartDisplay,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_extractor_card_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    // Status badge pill
                    Surface(
                        modifier = Modifier
                            .semantics(mergeDescendants = true) {}
                            .testTag(MediaExtractorSettingsTestTags.STATUS_BADGE),
                        shape = RoundedCornerShape(999.dp),
                        color = if (isInstalled) {
                            SdmTheme.colors.successContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (isInstalled) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = SdmTheme.colors.success,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                fontWeight = FontWeight.SemiBold,
                                color = if (isInstalled) {
                                    SdmTheme.colors.onSuccessContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Text(
                text = stringResource(R.string.settings_extractor_card_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = SdmTheme.colors.success,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "SHA-256 verified • ~3 MB",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!isAbiSupported) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = SdmTheme.colors.warningContainer
                ) {
                    Text(
                        text = stringResource(R.string.settings_extractor_abi_unsupported),
                        style = MaterialTheme.typography.bodySmall,
                        color = SdmTheme.colors.onWarningContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            // Live install / update progress bar
            when (installState) {
                is YtDlpInstallState.Checking -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.extractor_install_checking),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    }
                }

                is YtDlpInstallState.Downloading -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val label = if (installState.totalBytes > 0L) {
                            stringResource(
                                R.string.extractor_install_downloading_bytes,
                                FormatUtils.formatBytes(installState.downloadedBytes),
                                FormatUtils.formatBytes(installState.totalBytes)
                            )
                        } else {
                            stringResource(
                                R.string.extractor_install_downloading_generic,
                                FormatUtils.formatBytes(installState.downloadedBytes)
                            )
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (installState.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { installState.progress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                            )
                        }
                    }
                }

                is YtDlpInstallState.Verifying -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.extractor_install_verifying),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    }
                }

                is YtDlpInstallState.Error -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = installState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }

                is YtDlpInstallState.NotInstalled,
                is YtDlpInstallState.Ready -> Unit
            }

            // Action Buttons - deliberately terse single-word labels so both fit
            // side-by-side on narrow (~360dp) screens in English and Indonesian.
            val installOrUpdateLabel = if (isInstalled) {
                stringResource(R.string.settings_extractor_update_button)
            } else {
                stringResource(R.string.settings_extractor_install_button)
            }
            val extractorMorphState = rememberTransientMorphState(
                isLoading = isBusy,
                hasSucceeded = installState is YtDlpInstallState.Ready,
                hasError = installState is YtDlpInstallState.Error,
                loadingLabel = stringResource(R.string.settings_extractor_status_updating),
                successLabel = installOrUpdateLabel,
                errorLabel = installOrUpdateLabel
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SdmMorphActionButton(
                    state = extractorMorphState,
                    onClick = onInstallOrUpdateClick,
                    idleLabel = installOrUpdateLabel,
                    idleIcon = if (isInstalled) Icons.Rounded.Refresh else Icons.Rounded.Download,
                    enabled = isAbiSupported && !isBusy,
                    style = SdmMorphButtonStyle.Filled,
                    shape = RoundedCornerShape(12.dp),
                    minHeight = 48.dp,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag(MediaExtractorSettingsTestTags.INSTALL_OR_UPDATE_BUTTON)
                )

                if (isInstalled) {
                    OutlinedButton(
                        onClick = onUninstallClick,
                        enabled = !isBusy,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(MediaExtractorSettingsTestTags.UNINSTALL_BUTTON),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.settings_extractor_uninstall_button),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
