package com.sdm.speeddownloadmanager.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sdm.speeddownloadmanager.BuildConfig
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.ui.SettingsUiState
import com.sdm.speeddownloadmanager.ui.UpdateDownloadState
import com.sdm.speeddownloadmanager.ui.components.ReleaseNotesText
import com.sdm.speeddownloadmanager.ui.components.SdmMorphActionButton
import com.sdm.speeddownloadmanager.ui.components.SdmMorphButtonStyle
import com.sdm.speeddownloadmanager.ui.components.rememberTransientMorphState
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import com.sdm.speeddownloadmanager.util.ApkInstaller
import com.sdm.speeddownloadmanager.util.AppLinks
import com.sdm.speeddownloadmanager.util.UpdateCheckResult
import com.sdm.speeddownloadmanager.util.UpdateNotificationHelper
import kotlinx.coroutines.delay

internal data class OpenSourceLibrary(
    val name: String,
    val author: String,
    @param:StringRes val licenseRes: Int
)

internal val OPEN_SOURCE_LIBRARIES = listOf(
    OpenSourceLibrary("Kotlin & Kotlinx Coroutines", "JetBrains s.r.o.", R.string.license_apache_2),
    OpenSourceLibrary("Jetpack Compose & Material 3", "Google / Android Open Source Project", R.string.license_apache_2),
    OpenSourceLibrary("AndroidX Core, Activity, Lifecycle & Splashscreen", "Google / Android Open Source Project", R.string.license_apache_2),
    OpenSourceLibrary("AndroidX Room", "Google / Android Open Source Project", R.string.license_apache_2),
    OpenSourceLibrary("AndroidX DataStore & DocumentFile", "Google / Android Open Source Project", R.string.license_apache_2),
    OpenSourceLibrary("AndroidX WorkManager", "Google / Android Open Source Project", R.string.license_apache_2),
    OpenSourceLibrary("AndroidX WebKit", "Google / Android Open Source Project", R.string.license_apache_2),
    OpenSourceLibrary("Jetpack Media3 (Transformer & ExoPlayer HLS)", "Google / Android Open Source Project", R.string.license_apache_2),
    OpenSourceLibrary("OkHttp & Okio", "Square, Inc.", R.string.license_apache_2),
    OpenSourceLibrary("yt-dlp", "yt-dlp contributors", R.string.license_unlicense),
    OpenSourceLibrary("CPython (Python 3.14 Runtime & Stdlib)", "Python Software Foundation", R.string.license_psf_2),
    OpenSourceLibrary("QuickJS-NG", "QuickJS-NG Contributors / Fabrice Bellard & Charlie Gordon", R.string.license_mit),
    OpenSourceLibrary("OpenSSL (3.5)", "The OpenSSL Project", R.string.license_apache_2),
    OpenSourceLibrary("SQLite", "SQLite Contributors", R.string.license_public_domain),
    OpenSourceLibrary("Speed Download Manager", AppLinks.CREATOR_NAME, R.string.license_mit)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    uiState: SettingsUiState,
    highlightKey: String?,
    onClearHighlight: () -> Unit,
    onNavigateBack: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onNotifyUpdatesChange: (Boolean) -> Unit,
    onDismissUpdateDialog: () -> Unit,
    onDownloadAndInstallUpdate: (UpdateCheckResult.UpdateAvailable) -> Unit,
    onCancelUpdateDownload: () -> Unit,
    onRetryInstallUpdate: () -> Unit,
    onResumeCheckInstallPermission: () -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    onNotificationPermissionGranted: () -> Unit = {}
) {
    val context = LocalContext.current
    val settings = uiState.settings
    val listState = rememberLazyListState()
    var activeHighlight by remember { mutableStateOf(highlightKey) }
    var showLicensesSheet by remember { mutableStateOf(false) }
    val notifyPermissionHint = stringResource(R.string.settings_about_notify_permission_hint)
    val notifyPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onNotificationPermissionGranted()
        } else {
            onShowMessage(notifyPermissionHint)
        }
    }

    LaunchedEffect(highlightKey) {
        if (highlightKey != null) {
            activeHighlight = highlightKey
            val targetIndex = when (highlightKey) {
                SettingsHighlightKeys.CHECK_UPDATES,
                SettingsHighlightKeys.NOTIFY_UPDATES -> 2
                SettingsHighlightKeys.LICENSES,
                SettingsHighlightKeys.GITHUB_REPO -> 3
                else -> -1
            }
            if (targetIndex >= 0) {
                listState.animateScrollToItem(targetIndex)
            }
            delay(1_600L)
            activeHighlight = null
            onClearHighlight()
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_about_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. App Identity Card
            item(key = "about_identity") {
                SettingsGroupCard(contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_brand_logo),
                            contentDescription = stringResource(R.string.app_name),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(14.dp))
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(
                                    R.string.settings_about_version_open_source,
                                    BuildConfig.VERSION_NAME
                                ),
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // 2. Project & Quick Links Card (Creator Profile Card)
            item(key = "about_creator_card") {
                ProjectCreatorCard(
                    onOpenGithub = { onOpenExternalUrl(AppLinks.GITHUB_PROFILE_URL) },
                    onOpenIssues = { onOpenExternalUrl(AppLinks.GITHUB_ISSUES_URL) },
                    onOpenReleases = { onOpenExternalUrl(AppLinks.GITHUB_RELEASES_URL) }
                )
            }

            // 3. Group "Updates"
            item(key = "about_updates_group") {
                val updatesHighlighted = activeHighlight == SettingsHighlightKeys.CHECK_UPDATES ||
                    activeHighlight == SettingsHighlightKeys.NOTIFY_UPDATES
                val checkSubtitle = when {
                    uiState.isCheckingUpdate -> stringResource(R.string.settings_about_checking_updates)
                    settings.lastUpdateCheckMs > 0L -> {
                        val relTime = DateUtils.getRelativeTimeSpanString(
                            settings.lastUpdateCheckMs,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                            DateUtils.FORMAT_ABBREV_RELATIVE
                        ).toString()
                        stringResource(R.string.settings_about_last_checked, relTime)
                    }
                    else -> stringResource(
                        R.string.settings_about_check_updates_subtitle,
                        BuildConfig.VERSION_NAME
                    )
                }

                var checkBaselineMs by remember { mutableStateOf(settings.lastUpdateCheckMs) }
                if (uiState.isCheckingUpdate && checkBaselineMs != settings.lastUpdateCheckMs) {
                    checkBaselineMs = settings.lastUpdateCheckMs
                }
                val checkUpdateSucceeded =
                    settings.lastUpdateCheckMs > checkBaselineMs || uiState.availableUpdate != null
                val checkUpdateMorphState = rememberTransientMorphState(
                    isLoading = uiState.isCheckingUpdate,
                    hasSucceeded = checkUpdateSucceeded,
                    hasError = !checkUpdateSucceeded
                )

                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsSectionLabel(text = stringResource(R.string.settings_about_group_updates))
                    SettingsGroupCard(isHighlighted = updatesHighlighted) {
                        SettingsHubRow(
                            title = stringResource(R.string.settings_about_check_updates),
                            subtitle = checkSubtitle,
                            icon = Icons.Rounded.CloudDownload,
                            enabled = !uiState.isCheckingUpdate,
                            onClick = onCheckForUpdates,
                            trailingContent = {
                                SdmMorphActionButton(
                                    state = checkUpdateMorphState,
                                    onClick = onCheckForUpdates,
                                    idleLabel = null,
                                    idleIcon = Icons.Rounded.Refresh,
                                    enabled = !uiState.isCheckingUpdate,
                                    style = SdmMorphButtonStyle.FilledTonal,
                                    shape = CircleShape,
                                    minHeight = 34.dp,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    iconSize = 17.dp
                                )
                            }
                        )

                        SettingsGroupDivider(insetStart = true)

                        SettingSwitchRow(
                            title = stringResource(R.string.settings_about_notify_updates),
                            subtitle = stringResource(R.string.settings_about_notify_updates_desc),
                            leadingIcon = Icons.Rounded.NotificationsActive,
                            checked = settings.notifyUpdates,
                            onCheckedChange = { enabled ->
                                onNotifyUpdatesChange(enabled)
                                if (enabled) {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        val postGranted = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (!postGranted) {
                                            notifyPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        } else if (!UpdateNotificationHelper.hasNotificationPermission(context)) {
                                            onShowMessage(notifyPermissionHint)
                                        }
                                    } else if (!UpdateNotificationHelper.hasNotificationPermission(context)) {
                                        onShowMessage(notifyPermissionHint)
                                    }
                                }
                            },
                            isHighlighted = activeHighlight == SettingsHighlightKeys.NOTIFY_UPDATES
                        )
                    }
                }
            }

            // 4. Group "Legal & Links"
            item(key = "about_legal_group") {
                val legalHighlighted = activeHighlight == SettingsHighlightKeys.LICENSES ||
                    activeHighlight == SettingsHighlightKeys.GITHUB_REPO
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsSectionLabel(text = stringResource(R.string.settings_about_group_legal))
                    SettingsGroupCard(isHighlighted = legalHighlighted) {
                        SettingsHubRow(
                            title = stringResource(R.string.settings_about_licenses),
                            subtitle = stringResource(R.string.settings_about_licenses_subtitle),
                            icon = Icons.Rounded.Description,
                            onClick = { showLicensesSheet = true }
                        )

                        SettingsGroupDivider(insetStart = true)

                        SettingsHubRow(
                            title = stringResource(R.string.settings_about_github),
                            icon = Icons.Rounded.Code,
                            trailingText = stringResource(R.string.settings_about_github_host),
                            onClick = { onOpenExternalUrl(AppLinks.GITHUB_REPO_URL) }
                        )
                    }
                }
            }

            // 5. FOSS Anti-Scam Footer
            item(key = "about_foss_footer") {
                Text(
                    text = stringResource(R.string.settings_about_foss_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Update Available Dialog
    uiState.availableUpdate?.let { update ->
        UpdateAvailableDialog(
            update = update,
            downloadState = uiState.updateDownloadState,
            onDismiss = onDismissUpdateDialog,
            onOpenRelease = {
                onOpenExternalUrl(update.releasePageUrl)
            },
            onDownloadAndInstall = update.apkDownloadUrl?.let {
                { onDownloadAndInstallUpdate(update) }
            },
            onCancelDownload = onCancelUpdateDownload,
            onRetryInstall = onRetryInstallUpdate,
            onResumeCheckInstallPermission = onResumeCheckInstallPermission,
            onShowMessage = onShowMessage
        )
    }

    // Open-Source Licenses ModalBottomSheet
    if (showLicensesSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showLicensesSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.licenses_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.licenses_sheet_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SettingsGroupCard {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                    ) {
                        itemsIndexed(OPEN_SOURCE_LIBRARIES) { index, lib ->
                            if (index > 0) {
                                SettingsGroupDivider()
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = lib.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = lib.author,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = stringResource(lib.licenseRes),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectCreatorCard(
    onOpenGithub: () -> Unit,
    onOpenIssues: () -> Unit,
    onOpenReleases: () -> Unit
) {
    val surfaceBg = MaterialTheme.colorScheme.surfaceContainerLow
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val coverResId = if (isDarkTheme) {
        R.drawable.cover_ayiara_dark
    } else {
        R.drawable.cover_ayiara_light
    }

    SettingsGroupCard(modifier = Modifier.testTag("about_creator_card")) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Creator cover banner: selects distinct unqualified resources based on SDM's active
            // theme so in-app Light/Dark/AMOLED overrides never collide in Compose's resource cache.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .testTag("about_creator_cover")
            ) {
                Image(
                    painter = painterResource(coverResId),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(
                            if (isDarkTheme) "about_creator_cover_dark" else "about_creator_cover_light"
                        )
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            if (isDarkTheme) {
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Transparent,
                                        0.55f to Color.Black.copy(alpha = 0.14f),
                                        0.85f to Color.Black.copy(alpha = 0.32f),
                                        1.0f to surfaceBg.copy(alpha = 0.92f)
                                    )
                                )
                            } else {
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Transparent,
                                        0.62f to Color.Transparent,
                                        0.88f to surfaceBg.copy(alpha = 0.45f),
                                        1.0f to surfaceBg.copy(alpha = 0.92f)
                                    )
                                )
                            }
                        )
                )
            }

            // Creator avatar anchored at bottom-left overlapping cover with crisp 1.dp contrast border
            Box(
                modifier = Modifier
                    .padding(start = 16.dp, top = 74.dp)
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(surfaceBg)
                    .border(
                        width = 3.dp,
                        color = surfaceBg,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(3.dp)
                    .testTag("about_creator_avatar"),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(R.drawable.avatar_ayiara),
                    contentDescription = AppLinks.CREATOR_NAME,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(13.dp))
                        .border(
                            border = SdmTheme.cardBorder,
                            shape = RoundedCornerShape(13.dp)
                        )
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = AppLinks.CREATOR_NAME,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.settings_about_creator_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 3 Circular Quick Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CreatorQuickActionButton(
                    icon = Icons.Rounded.Person,
                    label = stringResource(R.string.settings_about_action_profile),
                    onClick = onOpenGithub,
                    modifier = Modifier.testTag("about_action_profile")
                )
                CreatorQuickActionButton(
                    icon = Icons.Rounded.BugReport,
                    label = stringResource(R.string.settings_about_action_issues),
                    onClick = onOpenIssues,
                    modifier = Modifier.testTag("about_action_issues")
                )
                CreatorQuickActionButton(
                    icon = Icons.AutoMirrored.Outlined.Label,
                    label = stringResource(R.string.settings_about_action_releases),
                    onClick = onOpenReleases,
                    modifier = Modifier.testTag("about_action_releases")
                )
            }
        }
    }
}

@Composable
private fun CreatorQuickActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Surface(
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
            )
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun UpdateAvailableDialog(
    update: UpdateCheckResult.UpdateAvailable,
    downloadState: UpdateDownloadState,
    onDismiss: () -> Unit,
    onOpenRelease: () -> Unit,
    onDownloadAndInstall: (() -> Unit)?,
    onCancelDownload: () -> Unit,
    onRetryInstall: () -> Unit,
    onResumeCheckInstallPermission: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isDownloading = downloadState is UpdateDownloadState.Downloading
    val settingsOpenFailedMsg = stringResource(R.string.update_settings_open_failed)

    // Automatically re-check permission and invoke ApkInstaller when returning from Settings
    DisposableEffect(lifecycleOwner, downloadState) {
        if (downloadState !is UpdateDownloadState.PermissionRequired) {
            return@DisposableEffect onDispose {}
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onResumeCheckInstallPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!isDownloading) onDismiss()
        },
        properties = DialogProperties(
            dismissOnBackPress = !isDownloading,
            dismissOnClickOutside = !isDownloading
        ),
        icon = {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = stringResource(R.string.update_dialog_title, update.latestVersion),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = stringResource(
                            R.string.update_dialog_current_to_latest,
                            BuildConfig.VERSION_NAME,
                            update.latestVersion
                        ),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                if (update.changelog.isBlank()) {
                    Text(
                        text = stringResource(R.string.update_dialog_no_changelog),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("update_dialog_release_notes")
                    )
                } else {
                    val releaseNotesScrollState = rememberScrollState()
                    val showBottomFade by remember {
                        derivedStateOf { releaseNotesScrollState.canScrollForward }
                    }
                    val dialogSurfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                    ) {
                        ReleaseNotesText(
                            markdown = update.changelog,
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(releaseNotesScrollState)
                                .padding(bottom = 24.dp)
                                .testTag("update_dialog_release_notes")
                        )
                        if (showBottomFade) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(24.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color.Transparent,
                                                dialogSurfaceColor
                                            )
                                        )
                                    )
                            )
                        }
                    }
                }

                when (downloadState) {
                    UpdateDownloadState.Idle -> Unit

                    is UpdateDownloadState.Downloading -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.update_dialog_downloading),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                val fraction = downloadState.progressFraction
                                if (fraction != null) {
                                    LinearProgressIndicator(
                                        progress = { fraction },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                val percent = downloadState.progressPercent
                                val progressText = if (percent != null && downloadState.totalBytes > 0L) {
                                    stringResource(
                                        R.string.update_dialog_progress_known,
                                        percent,
                                        FormatUtils.formatBytes(downloadState.downloadedBytes),
                                        FormatUtils.formatBytes(downloadState.totalBytes)
                                    )
                                } else {
                                    stringResource(
                                        R.string.update_dialog_progress_unknown,
                                        FormatUtils.formatBytes(downloadState.downloadedBytes)
                                    )
                                }
                                Text(
                                    text = progressText,
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    is UpdateDownloadState.PermissionRequired -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = SdmTheme.colors.warningContainer
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    tint = SdmTheme.colors.onWarningContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.update_dialog_permission_title),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SdmTheme.colors.onWarningContainer
                                    )
                                    Text(
                                        text = stringResource(R.string.update_dialog_permission_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SdmTheme.colors.onWarningContainer
                                    )
                                }
                            }
                        }
                    }

                    is UpdateDownloadState.ReadyToInstall -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = SdmTheme.colors.successContainer
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = SdmTheme.colors.onSuccessContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.update_dialog_install_ready),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SdmTheme.colors.onSuccessContainer
                                )
                            }
                        }
                    }

                    is UpdateDownloadState.Failed -> {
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
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = downloadState.errorMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (downloadState) {
                is UpdateDownloadState.Downloading -> {
                    Button(onClick = onCancelDownload) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }

                is UpdateDownloadState.PermissionRequired -> {
                    Button(
                        onClick = {
                            if (!ApkInstaller.openUnknownSourcesSettings(context)) {
                                onShowMessage(settingsOpenFailedMsg)
                            }
                        }
                    ) {
                        Text(stringResource(R.string.update_dialog_open_settings))
                    }
                }

                is UpdateDownloadState.ReadyToInstall -> {
                    Button(onClick = onRetryInstall) {
                        Text(stringResource(R.string.update_dialog_install_now))
                    }
                }

                is UpdateDownloadState.Failed -> {
                    if (onDownloadAndInstall != null) {
                        Button(onClick = onDownloadAndInstall) {
                            Text(stringResource(R.string.update_dialog_retry))
                        }
                    } else {
                        Button(onClick = onOpenRelease) {
                            Text(stringResource(R.string.update_dialog_open_release))
                        }
                    }
                }

                UpdateDownloadState.Idle -> {
                    if (onDownloadAndInstall != null) {
                        Button(onClick = onDownloadAndInstall) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(stringResource(R.string.update_dialog_download_install))
                        }
                    } else {
                        Button(onClick = onOpenRelease) {
                            Text(stringResource(R.string.update_dialog_open_release))
                        }
                    }
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (downloadState is UpdateDownloadState.PermissionRequired) {
                    TextButton(onClick = onRetryInstall) {
                        Text(stringResource(R.string.update_dialog_install_now))
                    }
                } else if (onDownloadAndInstall != null) {
                    TextButton(onClick = onOpenRelease) {
                        Text(stringResource(R.string.update_dialog_open_release))
                    }
                }
                if (!isDownloading) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_close))
                    }
                }
            }
        }
    )
}
