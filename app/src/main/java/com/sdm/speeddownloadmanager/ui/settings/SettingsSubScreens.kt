package com.sdm.speeddownloadmanager.ui.settings

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUrlInputSanitizer
import com.sdm.speeddownloadmanager.browser.ClearBrowsingDataDialog
import com.sdm.speeddownloadmanager.browser.ClearBrowsingDataOptions
import com.sdm.speeddownloadmanager.browser.SearchEngineIcon
import com.sdm.speeddownloadmanager.data.settings.AppLanguage
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.AppThemeMode
import com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine
import com.sdm.speeddownloadmanager.data.settings.DohConfig
import com.sdm.speeddownloadmanager.data.settings.DohMode
import com.sdm.speeddownloadmanager.data.settings.ProxyConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyType
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.ui.NumericStepperRow
import com.sdm.speeddownloadmanager.ui.ProxyTestUiState
import com.sdm.speeddownloadmanager.ui.SettingsUiState
import com.sdm.speeddownloadmanager.ui.ThreadSelectorControl
import com.sdm.speeddownloadmanager.ui.components.SdmMorphActionButton
import com.sdm.speeddownloadmanager.ui.components.SdmMorphButtonStyle
import com.sdm.speeddownloadmanager.ui.components.rememberTransientMorphState
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import com.sdm.speeddownloadmanager.util.BackupManager
import kotlinx.coroutines.delay

private data class SpeedPreset(val label: String, val kbps: Int)

private val SPEED_LIMIT_PRESETS = listOf(
    SpeedPreset("256 KB/s", 256),
    SpeedPreset("512 KB/s", 512),
    SpeedPreset("1 MB/s", 1024),
    SpeedPreset("2 MB/s", 2048),
    SpeedPreset("5 MB/s", 5120),
    SpeedPreset("10 MB/s", 10240)
)

// =============================================================================
// 1. Connections & Speed Sub-Page
// =============================================================================
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectionsSettingsScreen(
    settings: AppSettings,
    proxyTestState: ProxyTestUiState,
    highlightKey: String?,
    onClearHighlight: () -> Unit,
    onNavigateBack: () -> Unit,
    onDefaultThreadCountChange: (Int) -> Unit,
    onMaxConcurrentChange: (Int) -> Unit,
    onSpeedLimitChange: (Int) -> Unit,
    onScheduledSpeedProfileChange: (Boolean, Int, Int, Int) -> Unit = { _, _, _, _ -> },
    onSaveProxyConfig: (ProxyConfig) -> Unit,
    onTestProxyConnection: (ProxyConfig) -> Unit,
    onClearProxyTestState: () -> Unit,
    onMaxRetriesChange: (Int) -> Unit,
    onConnectTimeoutChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    var activeHighlight by remember { mutableStateOf(highlightKey) }

    LaunchedEffect(highlightKey) {
        if (highlightKey != null) {
            activeHighlight = highlightKey
            val targetIndex = when (highlightKey) {
                SettingsHighlightKeys.THREADS -> 0
                SettingsHighlightKeys.CONCURRENT -> 1
                SettingsHighlightKeys.SPEED_LIMIT -> 2
                SettingsHighlightKeys.PROXY -> 3
                SettingsHighlightKeys.ADVANCED_CONNECTION -> 4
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

    var lastNonZeroSpeedKBps by remember {
        mutableIntStateOf(if (settings.speedLimitKBps > 0) settings.speedLimitKBps else 1024)
    }
    LaunchedEffect(settings.speedLimitKBps) {
        if (settings.speedLimitKBps > 0) {
            lastNonZeroSpeedKBps = settings.speedLimitKBps
        }
    }

    var customSpeedInput by remember(settings.speedLimitKBps) {
        mutableStateOf(
            if (settings.speedLimitKBps > 0) settings.speedLimitKBps.toString() else ""
        )
    }
    var customSpeedError by remember { mutableStateOf<String?>(null) }
    val minSpeedErrorMsg = stringResource(R.string.settings_speed_custom_error)

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_hub_connections_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card 1: Default Threads (Preset Chips 1, 4, 8, 16 + Stepper -/+)
            item(key = SettingsHighlightKeys.THREADS) {
                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.THREADS,
                    contentPadding = PaddingValues(16.dp)
                ) {
                    ThreadSelectorControl(
                        threadCount = settings.defaultThreadCount,
                        onThreadCountChange = onDefaultThreadCountChange,
                        title = stringResource(R.string.settings_default_threads),
                        helperText = stringResource(R.string.settings_default_threads_desc)
                    )
                }
            }

            // Card 2: Max Concurrent Downloads (Segmented Button 1..5)
            item(key = SettingsHighlightKeys.CONCURRENT) {
                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.CONCURRENT,
                    contentPadding = PaddingValues(16.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.settings_max_concurrent),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = settings.maxConcurrentDownloads.toString(),
                                style = MaterialTheme.typography.labelLarge.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        val options = (AppSettings.MIN_CONCURRENT..AppSettings.MAX_CONCURRENT).toList()
                        val segmentedColors = SdmTheme.segmentedButtonColors()
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            options.forEachIndexed { index, count ->
                                val isSelected = settings.maxConcurrentDownloads == count
                                SegmentedButton(
                                    selected = isSelected,
                                    onClick = { onMaxConcurrentChange(count) },
                                    colors = segmentedColors,
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = options.size
                                    ),
                                    label = {
                                        Text(
                                            text = count.toString(),
                                            style = MaterialTheme.typography.labelLarge.tabular(),
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    }
                                )
                            }
                        }

                        Text(
                            text = stringResource(R.string.settings_max_concurrent_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Card 3: Global Speed Limit (Switch + Preset Chips + Custom Input)
            item(key = SettingsHighlightKeys.SPEED_LIMIT) {
                val isSpeedLimitEnabled = settings.speedLimitKBps > 0
                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.SPEED_LIMIT
                ) {
                    SettingSwitchRow(
                        title = stringResource(R.string.settings_speed_limit),
                        subtitle = if (isSpeedLimitEnabled) {
                            stringResource(
                                R.string.settings_speed_limit_active,
                                formatSpeedLimit(settings.speedLimitKBps)
                            )
                        } else {
                            stringResource(R.string.settings_speed_limit_unlimited)
                        },
                        checked = isSpeedLimitEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                onSpeedLimitChange(lastNonZeroSpeedKBps.coerceAtLeast(64))
                            } else {
                                onSpeedLimitChange(0)
                            }
                        }
                    )

                    AnimatedVisibility(visible = isSpeedLimitEnabled) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            HorizontalDivider(
                                color = SdmTheme.dividerColor
                            )

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                SPEED_LIMIT_PRESETS.forEach { preset ->
                                    val isSelected = settings.speedLimitKBps == preset.kbps
                                    FilterChip(
                                        selected = isSelected,
                                        onClick = {
                                            customSpeedError = null
                                            onSpeedLimitChange(preset.kbps)
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = true,
                                            selected = isSelected,
                                            borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
                                            selectedBorderColor = MaterialTheme.colorScheme.primary,
                                            borderWidth = 1.dp,
                                            selectedBorderWidth = 1.dp
                                        ),
                                        label = {
                                            Text(
                                                text = preset.label,
                                                style = MaterialTheme.typography.labelMedium.tabular(),
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                            )
                                        }
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = customSpeedInput,
                                    onValueChange = { input ->
                                        val digitsOnly = input.filter { it.isDigit() }.take(6)
                                        customSpeedInput = digitsOnly
                                        customSpeedError = null
                                    },
                                    label = { Text(stringResource(R.string.settings_speed_custom_label)) },
                                    placeholder = { Text(stringResource(R.string.settings_speed_custom_placeholder)) },
                                    singleLine = true,
                                    isError = customSpeedError != null,
                                    supportingText = customSpeedError?.let { err -> { Text(err) } },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    colors = SdmTheme.outlinedTextFieldColors(),
                                    modifier = Modifier.weight(1f)
                                )
                                FilledTonalButton(
                                    onClick = {
                                        val parsed = customSpeedInput.toIntOrNull()
                                        if (parsed == null || parsed < 16) {
                                            customSpeedError = minSpeedErrorMsg
                                        } else {
                                            customSpeedError = null
                                            onSpeedLimitChange(
                                                parsed.coerceAtMost(AppSettings.MAX_SPEED_LIMIT_KBPS)
                                            )
                                        }
                                    }
                                ) {
                                    Text(stringResource(R.string.action_apply))
                                }
                            }
                        }
                    }
                }
            }

            // Card 3b: Scheduled Bandwidth Profile (Daytime cap / Night full speed)
            item(key = "scheduled_bandwidth_profile") {
                ScheduledBandwidthProfileCard(
                    settings = settings,
                    onSaveProfile = onScheduledSpeedProfileChange
                )
            }

            // Card 4: Proxy Server Configuration
            item(key = SettingsHighlightKeys.PROXY) {
                ProxySettingsCard(
                    savedConfig = settings.proxyConfig,
                    proxyTestState = proxyTestState,
                    isHighlighted = activeHighlight == SettingsHighlightKeys.PROXY,
                    onSaveProxyConfig = onSaveProxyConfig,
                    onTestProxyConnection = onTestProxyConnection,
                    onClearProxyTestState = onClearProxyTestState
                )
            }

            // Card 5: Advanced Connection Settings (Retry limit & Timeout)
            item(key = SettingsHighlightKeys.ADVANCED_CONNECTION) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsSectionLabel(text = stringResource(R.string.settings_advanced_toggle))
                    SettingsGroupCard(
                        isHighlighted = activeHighlight == SettingsHighlightKeys.ADVANCED_CONNECTION,
                        contentPadding = PaddingValues(16.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            NumericStepperRow(
                                title = stringResource(R.string.settings_max_retries),
                                valueLabel = stringResource(
                                    R.string.settings_max_retries_value,
                                    settings.maxRetries
                                ),
                                subtitle = stringResource(R.string.settings_max_retries_desc),
                                value = settings.maxRetries,
                                minValue = AppSettings.MIN_RETRIES,
                                maxValue = AppSettings.MAX_RETRIES,
                                step = 1,
                                onValueChange = onMaxRetriesChange
                            )

                            HorizontalDivider(
                                color = SdmTheme.dividerColor
                            )

                            NumericStepperRow(
                                title = stringResource(R.string.settings_connect_timeout),
                                valueLabel = stringResource(
                                    R.string.settings_connect_timeout_value,
                                    settings.connectTimeoutSec
                                ),
                                subtitle = stringResource(R.string.settings_connect_timeout_desc),
                                value = settings.connectTimeoutSec,
                                minValue = AppSettings.MIN_CONNECT_TIMEOUT_SEC,
                                maxValue = AppSettings.MAX_CONNECT_TIMEOUT_SEC,
                                step = 5,
                                onValueChange = onConnectTimeoutChange
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun ScheduledBandwidthProfileCard(
    settings: AppSettings,
    onSaveProfile: (Boolean, Int, Int, Int) -> Unit
) {
    val activeNow = com.sdm.speeddownloadmanager.engine.ScheduledBandwidthProfile
        .isScheduledWindowActiveNow(settings)
    val startText = com.sdm.speeddownloadmanager.engine.ScheduledBandwidthProfile
        .formatMinuteOfDay(settings.scheduledSpeedStartMinute)
    val endText = com.sdm.speeddownloadmanager.engine.ScheduledBandwidthProfile
        .formatMinuteOfDay(settings.scheduledSpeedEndMinute)

    SettingsGroupCard(contentPadding = PaddingValues(16.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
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
                        text = stringResource(R.string.settings_scheduled_speed_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.settings_scheduled_speed_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.material3.Switch(
                    checked = settings.scheduledSpeedLimitEnabled,
                    onCheckedChange = { enabled ->
                        val defaultLimit = if (settings.scheduledSpeedLimitKBps > 0) {
                            settings.scheduledSpeedLimitKBps
                        } else {
                            1024
                        }
                        onSaveProfile(
                            enabled,
                            defaultLimit,
                            settings.scheduledSpeedStartMinute,
                            settings.scheduledSpeedEndMinute
                        )
                    }
                )
            }

            AnimatedVisibility(visible = settings.scheduledSpeedLimitEnabled) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(color = SdmTheme.dividerColor)
                    Text(
                        text = stringResource(R.string.settings_scheduled_speed_window, startText, endText),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = if (activeNow) {
                            val capText = if (settings.scheduledSpeedLimitKBps <= 0) {
                                stringResource(R.string.settings_speed_limit_unlimited)
                            } else {
                                "${settings.scheduledSpeedLimitKBps} KB/s"
                            }
                            stringResource(R.string.settings_scheduled_speed_status_active, capText)
                        } else {
                            stringResource(R.string.settings_scheduled_speed_status_inactive)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val windowPresets = listOf(
                            Triple(R.string.settings_scheduled_speed_preset_daytime, 8 * 60, 23 * 60),
                            Triple(R.string.settings_scheduled_speed_preset_work, 9 * 60, 18 * 60),
                            Triple(R.string.settings_scheduled_speed_preset_night, 22 * 60, 6 * 60)
                        )
                        windowPresets.forEach { (labelRes, startMin, endMin) ->
                            val selected = settings.scheduledSpeedStartMinute == startMin &&
                                settings.scheduledSpeedEndMinute == endMin
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    onSaveProfile(true, settings.scheduledSpeedLimitKBps, startMin, endMin)
                                },
                                label = { Text(stringResource(labelRes)) }
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.settings_scheduled_speed_cap_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val capPresets = listOf(
                            0 to stringResource(R.string.settings_speed_limit_unlimited),
                            512 to "512 KB/s",
                            1024 to "1 MB/s",
                            2048 to "2 MB/s",
                            5120 to "5 MB/s"
                        )
                        capPresets.forEach { (kbps, label) ->
                            FilterChip(
                                selected = settings.scheduledSpeedLimitKBps == kbps,
                                onClick = {
                                    onSaveProfile(
                                        true,
                                        kbps,
                                        settings.scheduledSpeedStartMinute,
                                        settings.scheduledSpeedEndMinute
                                    )
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProxySettingsCard(
    savedConfig: ProxyConfig,
    proxyTestState: ProxyTestUiState,
    isHighlighted: Boolean,
    onSaveProxyConfig: (ProxyConfig) -> Unit,
    onTestProxyConnection: (ProxyConfig) -> Unit,
    onClearProxyTestState: () -> Unit
) {
    var selectedType by remember(savedConfig.type) { mutableStateOf(savedConfig.type) }
    var hostInput by remember(savedConfig.host) { mutableStateOf(savedConfig.host) }
    var portInput by remember(savedConfig.port) {
        mutableStateOf(if (savedConfig.port > 0) savedConfig.port.toString() else "")
    }
    var usernameInput by remember(savedConfig.username) { mutableStateOf(savedConfig.username) }
    var passwordInput by remember(savedConfig.password) { mutableStateOf(savedConfig.password) }
    var passwordVisible by remember { mutableStateOf(false) }
    var hostError by remember { mutableStateOf<String?>(null) }
    var portError by remember { mutableStateOf<String?>(null) }

    val hostErrorMsg = stringResource(R.string.settings_proxy_error_host)
    val portErrorMsg = stringResource(R.string.settings_proxy_error_port)

    fun buildCurrentConfig(): ProxyConfig {
        val parsedPort = portInput.trim().toIntOrNull() ?: 0
        return ProxyConfig(
            type = selectedType,
            host = hostInput.trim(),
            port = parsedPort,
            username = usernameInput.trim(),
            password = passwordInput
        )
    }

    fun validateFields(): ProxyConfig? {
        val cfg = buildCurrentConfig()
        if (!cfg.isEnabled) {
            hostError = null
            portError = null
            return cfg
        }
        hostError = if (!cfg.isHostValid) hostErrorMsg else null
        portError = if (!cfg.isPortValid) portErrorMsg else null
        return if (cfg.isValid) cfg else null
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsSectionLabel(text = stringResource(R.string.settings_proxy_section))
        SettingsGroupCard(
            isHighlighted = isHighlighted,
            contentPadding = PaddingValues(16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VpnLock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_proxy_title),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.settings_proxy_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                val proxyTypes = listOf(ProxyType.NONE, ProxyType.HTTP, ProxyType.SOCKS5)
                val segmentedColors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )

                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    proxyTypes.forEachIndexed { index, type ->
                        val label = when (type) {
                            ProxyType.NONE -> stringResource(R.string.settings_proxy_type_none)
                            ProxyType.HTTP -> stringResource(R.string.settings_proxy_type_http)
                            ProxyType.SOCKS5 -> stringResource(R.string.settings_proxy_type_socks5)
                        }
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = proxyTypes.size
                            ),
                            onClick = {
                                selectedType = type
                                hostError = null
                                portError = null
                                onClearProxyTestState()
                                if (type == ProxyType.NONE && savedConfig.isEnabled) {
                                    onSaveProxyConfig(buildCurrentConfig().copy(type = ProxyType.NONE))
                                } else if (type != ProxyType.NONE && portInput.isBlank()) {
                                    portInput = if (type == ProxyType.SOCKS5) {
                                        ProxyConfig.DEFAULT_SOCKS_PORT.toString()
                                    } else {
                                        ProxyConfig.DEFAULT_HTTP_PORT.toString()
                                    }
                                }
                            },
                            selected = selectedType == type,
                            colors = segmentedColors
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = selectedType != ProxyType.NONE) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            OutlinedTextField(
                                value = hostInput,
                                onValueChange = {
                                    hostInput = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
                                    hostError = null
                                    onClearProxyTestState()
                                },
                                label = { Text(stringResource(R.string.settings_proxy_host_label)) },
                                placeholder = { Text(stringResource(R.string.settings_proxy_host_placeholder)) },
                                singleLine = true,
                                isError = hostError != null,
                                supportingText = hostError?.let { err -> { Text(err) } },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    autoCorrectEnabled = false,
                                    capitalization = KeyboardCapitalization.None,
                                    imeAction = ImeAction.Next
                                ),
                                colors = SdmTheme.outlinedTextFieldColors(),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = portInput,
                                onValueChange = { input ->
                                    portInput = input.filter { it.isDigit() }.take(5)
                                    portError = null
                                    onClearProxyTestState()
                                },
                                label = { Text(stringResource(R.string.settings_proxy_port_label)) },
                                singleLine = true,
                                isError = portError != null,
                                supportingText = portError?.let { err -> { Text(err) } },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                colors = SdmTheme.outlinedTextFieldColors(),
                                modifier = Modifier.width(116.dp)
                            )
                        }

                        OutlinedTextField(
                            value = usernameInput,
                            onValueChange = {
                                usernameInput = it
                                onClearProxyTestState()
                            },
                            label = { Text(stringResource(R.string.settings_proxy_username_label)) },
                            singleLine = true,
                            colors = SdmTheme.outlinedTextFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = passwordInput,
                            onValueChange = {
                                passwordInput = it
                                onClearProxyTestState()
                            },
                            label = { Text(stringResource(R.string.settings_proxy_password_label)) },
                            singleLine = true,
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                    Icon(
                                        imageVector = if (passwordVisible) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = stringResource(R.string.cd_toggle_password_visibility)
                                    )
                                }
                            },
                            colors = SdmTheme.outlinedTextFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val testProxyLabel = stringResource(R.string.settings_proxy_test_button)
                            val proxyMorphState = rememberTransientMorphState(
                                isLoading = proxyTestState is ProxyTestUiState.Testing,
                                hasSucceeded = proxyTestState is ProxyTestUiState.Success,
                                hasError = proxyTestState is ProxyTestUiState.Failure,
                                loadingLabel = stringResource(R.string.settings_proxy_testing),
                                successLabel = testProxyLabel,
                                errorLabel = testProxyLabel
                            )
                            SdmMorphActionButton(
                                state = proxyMorphState,
                                onClick = {
                                    val valid = validateFields() ?: return@SdmMorphActionButton
                                    onTestProxyConnection(valid)
                                },
                                idleLabel = testProxyLabel,
                                enabled = proxyTestState !is ProxyTestUiState.Testing,
                                style = SdmMorphButtonStyle.Outlined,
                                shape = ButtonDefaults.outlinedShape,
                                minHeight = 40.dp,
                                modifier = Modifier.weight(1f)
                            )

                            Button(
                                onClick = {
                                    val valid = validateFields() ?: return@Button
                                    onSaveProxyConfig(valid)
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.settings_proxy_save_button))
                            }
                        }

                        when (proxyTestState) {
                            is ProxyTestUiState.Success -> {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    color = SdmTheme.colors.successContainer
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.settings_proxy_test_success,
                                            proxyTestState.latencyMs,
                                            proxyTestState.statusCode
                                        ),
                                        style = MaterialTheme.typography.bodySmall.tabular(),
                                        color = SdmTheme.colors.onSuccessContainer,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }

                            is ProxyTestUiState.Failure -> {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.errorContainer
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.settings_proxy_test_failed,
                                            proxyTestState.errorMessage
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }

                            ProxyTestUiState.Idle,
                            ProxyTestUiState.Testing -> Unit
                        }
                    }
                }
            }
        }
    }
}

// =============================================================================
// 2. Network & Power Sub-Page
// =============================================================================
@Composable
fun NetworkPowerSettingsScreen(
    uiState: SettingsUiState,
    highlightKey: String?,
    onClearHighlight: () -> Unit,
    onNavigateBack: () -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onAutoResumeNetworkChange: (Boolean) -> Unit,
    onPauseLowBatteryChange: (Boolean) -> Unit,
    onSaveDohConfig: (DohConfig) -> Unit,
    onOpenBatteryOptimizationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings = uiState.settings
    val listState = rememberLazyListState()
    var activeHighlight by remember { mutableStateOf(highlightKey) }

    LaunchedEffect(highlightKey) {
        if (highlightKey != null) {
            activeHighlight = highlightKey
            val targetIndex = when (highlightKey) {
                SettingsHighlightKeys.WIFI_ONLY,
                SettingsHighlightKeys.AUTO_RESUME,
                SettingsHighlightKeys.LOW_BATTERY -> 0
                SettingsHighlightKeys.DOH -> 1
                SettingsHighlightKeys.BATTERY_OPTIMIZATION -> 2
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
        title = stringResource(R.string.settings_hub_network_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "network_toggles") {
                SettingsGroupCard {
                    SettingSwitchRow(
                        title = stringResource(R.string.settings_wifi_only),
                        subtitle = stringResource(R.string.settings_wifi_only_desc),
                        checked = settings.wifiOnly,
                        onCheckedChange = onWifiOnlyChange,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.WIFI_ONLY
                    )

                    SettingsGroupDivider()

                    SettingSwitchRow(
                        title = stringResource(R.string.settings_auto_resume),
                        subtitle = stringResource(R.string.settings_auto_resume_desc),
                        checked = settings.autoResumeOnNetworkRestore,
                        onCheckedChange = onAutoResumeNetworkChange,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.AUTO_RESUME
                    )

                    SettingsGroupDivider()

                    SettingSwitchRow(
                        title = stringResource(R.string.settings_low_battery),
                        subtitle = stringResource(R.string.settings_low_battery_desc),
                        checked = settings.pauseOnLowBattery,
                        onCheckedChange = onPauseLowBatteryChange,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.LOW_BATTERY
                    )
                }
            }

            item(key = SettingsHighlightKeys.DOH) {
                DohSettingsCard(
                    savedConfig = settings.dohConfig,
                    isCustomProxyActive = settings.proxyConfig.isEnabled,
                    isHighlighted = activeHighlight == SettingsHighlightKeys.DOH,
                    onSaveDohConfig = onSaveDohConfig
                )
            }

            item(key = SettingsHighlightKeys.BATTERY_OPTIMIZATION) {
                val isUnrestricted = uiState.isIgnoringBatteryOptimizations
                val batteryBg = if (isUnrestricted) {
                    SdmTheme.colors.successContainer
                } else {
                    SdmTheme.colors.warningContainer
                }
                val batteryFg = if (isUnrestricted) {
                    SdmTheme.colors.onSuccessContainer
                } else {
                    SdmTheme.colors.onWarningContainer
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = batteryBg,
                    border = BorderStroke(
                        width = if (activeHighlight == SettingsHighlightKeys.BATTERY_OPTIMIZATION) 1.5.dp else 1.dp,
                        color = if (activeHighlight == SettingsHighlightKeys.BATTERY_OPTIMIZATION) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            batteryFg.copy(alpha = 0.25f)
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = if (isUnrestricted) {
                                    Icons.Rounded.BatteryChargingFull
                                } else {
                                    Icons.Rounded.BatteryAlert
                                },
                                contentDescription = null,
                                tint = batteryFg,
                                modifier = Modifier.size(24.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_battery_opt_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = batteryFg
                                )
                                Text(
                                    text = if (isUnrestricted) {
                                        stringResource(R.string.settings_battery_opt_unrestricted)
                                    } else {
                                        stringResource(R.string.settings_battery_opt_restricted)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = batteryFg.copy(alpha = 0.92f)
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = onOpenBatteryOptimizationSettings,
                            border = BorderStroke(1.dp, batteryFg.copy(alpha = 0.65f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = batteryFg.copy(alpha = 0.12f),
                                contentColor = batteryFg
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.settings_battery_opt_action),
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DohSettingsCard(
    savedConfig: DohConfig,
    isCustomProxyActive: Boolean,
    isHighlighted: Boolean,
    onSaveDohConfig: (DohConfig) -> Unit
) {
    var selectedMode by remember(savedConfig.mode) { mutableStateOf(savedConfig.mode) }
    var menuExpanded by remember { mutableStateOf(false) }
    var customUrlInput by remember(savedConfig.customUrl) { mutableStateOf(savedConfig.customUrl) }
    var customUrlError by remember { mutableStateOf<String?>(null) }
    val invalidUrlMsg = stringResource(R.string.settings_doh_error_url)

    @Composable
    fun dohModeLabel(mode: DohMode): String = when (mode) {
        DohMode.OFF -> stringResource(R.string.settings_doh_mode_off)
        DohMode.CLOUDFLARE -> stringResource(R.string.settings_doh_mode_cloudflare)
        DohMode.GOOGLE -> stringResource(R.string.settings_doh_mode_google)
        DohMode.ADGUARD -> stringResource(R.string.settings_doh_mode_adguard)
        DohMode.QUAD9 -> stringResource(R.string.settings_doh_mode_quad9)
        DohMode.CUSTOM -> stringResource(R.string.settings_doh_mode_custom)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsSectionLabel(text = stringResource(R.string.settings_doh_section))
        SettingsGroupCard(
            isHighlighted = isHighlighted,
            contentPadding = PaddingValues(16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_doh_title),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.settings_doh_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                ExposedDropdownMenuBox(
                    expanded = menuExpanded,
                    onExpandedChange = { menuExpanded = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = dohModeLabel(selectedMode),
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuExpanded)
                        },
                        colors = SdmTheme.outlinedTextFieldColors(),
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )

                    ExposedDropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = SdmTheme.cardBorder
                    ) {
                        DohMode.entries.forEach { mode ->
                            val isSelected = selectedMode == mode
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = dohModeLabel(mode),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                trailingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else {
                                    null
                                },
                                contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                                modifier = if (isSelected) {
                                    Modifier.background(
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                                    )
                                } else {
                                    Modifier
                                },
                                onClick = {
                                    selectedMode = mode
                                    customUrlError = null
                                    menuExpanded = false
                                    if (mode != DohMode.CUSTOM) {
                                        onSaveDohConfig(
                                            DohConfig(
                                                mode = mode,
                                                customUrl = customUrlInput.trim()
                                            )
                                        )
                                    }
                                }
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = selectedMode == DohMode.CUSTOM) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = customUrlInput,
                            onValueChange = {
                                customUrlInput = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
                                customUrlError = null
                            },
                            label = { Text(stringResource(R.string.settings_doh_custom_url_label)) },
                            placeholder = { Text(stringResource(R.string.settings_doh_custom_url_placeholder)) },
                            singleLine = true,
                            isError = customUrlError != null,
                            supportingText = customUrlError?.let { err -> { Text(err) } },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                autoCorrectEnabled = false,
                                capitalization = KeyboardCapitalization.None,
                                imeAction = ImeAction.Done
                            ),
                            colors = SdmTheme.outlinedTextFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                val candidate = DohConfig(
                                    mode = DohMode.CUSTOM,
                                    customUrl = BrowserUrlInputSanitizer.stripStrayDotSpaces(customUrlInput).trim()
                                )
                                if (!candidate.isValid) {
                                    customUrlError = invalidUrlMsg
                                } else {
                                    customUrlError = null
                                    onSaveDohConfig(candidate)
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(stringResource(R.string.settings_doh_save_button))
                        }
                    }
                }

                AnimatedVisibility(visible = isCustomProxyActive) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HorizontalDivider(color = SdmTheme.dividerColor)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.settings_doh_proxy_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

// =============================================================================
// 3. Appearance & Language Sub-Page
// =============================================================================
@Composable
fun AppearanceLanguageSettingsScreen(
    settings: AppSettings,
    highlightKey: String?,
    onClearHighlight: () -> Unit,
    onNavigateBack: () -> Unit,
    onThemeModeChange: (AppThemeMode) -> Unit,
    onAmoledBlackChange: (Boolean) -> Unit,
    onUseDynamicColorChange: (Boolean) -> Unit,
    onAppLanguageChange: (AppLanguage) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    var activeHighlight by remember { mutableStateOf(highlightKey) }

    LaunchedEffect(highlightKey) {
        if (highlightKey != null) {
            activeHighlight = highlightKey
            val targetIndex = when (highlightKey) {
                SettingsHighlightKeys.THEME,
                SettingsHighlightKeys.AMOLED_BLACK,
                SettingsHighlightKeys.DYNAMIC_COLOR -> 0
                SettingsHighlightKeys.LANGUAGE -> 1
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
        title = stringResource(R.string.settings_hub_appearance_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card 1: Theme & Material You
            item(key = SettingsHighlightKeys.THEME) {
                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.THEME
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_theme_label),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold
                        )

                        val modes = AppThemeMode.entries
                        val segmentedColors = SdmTheme.segmentedButtonColors()
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            modes.forEachIndexed { index, mode ->
                                val isSelected = settings.themeMode == mode
                                SegmentedButton(
                                    selected = isSelected,
                                    onClick = { onThemeModeChange(mode) },
                                    colors = segmentedColors,
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = modes.size
                                    ),
                                    label = {
                                        Text(
                                            text = themeModeLabel(mode),
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                )
                            }
                        }
                    }

                    SettingsGroupDivider()
                    SettingSwitchRow(
                        title = stringResource(R.string.settings_amoled_black),
                        subtitle = stringResource(R.string.settings_amoled_black_desc),
                        checked = settings.amoledBlack,
                        onCheckedChange = onAmoledBlackChange,
                        enabled = settings.themeMode != AppThemeMode.LIGHT,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.AMOLED_BLACK
                    )

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        SettingsGroupDivider()
                        SettingSwitchRow(
                            title = stringResource(R.string.settings_dynamic_color),
                            subtitle = stringResource(R.string.settings_dynamic_color_desc),
                            checked = settings.useDynamicColor,
                            onCheckedChange = onUseDynamicColorChange,
                            isHighlighted = activeHighlight == SettingsHighlightKeys.DYNAMIC_COLOR
                        )
                    }
                }
            }

            // Card 2: App Language
            item(key = SettingsHighlightKeys.LANGUAGE) {
                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.LANGUAGE,
                    contentPadding = PaddingValues(16.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_language_label),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold
                        )

                        val languages = AppLanguage.entries
                        val langSegmentedColors = SdmTheme.segmentedButtonColors()
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            languages.forEachIndexed { index, lang ->
                                val isSelected = settings.appLanguage == lang
                                SegmentedButton(
                                    selected = isSelected,
                                    onClick = { onAppLanguageChange(lang) },
                                    colors = langSegmentedColors,
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = languages.size
                                    ),
                                    label = {
                                        Text(
                                            text = appLanguageLabel(lang),
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

// =============================================================================
// 4. Browser & Privacy Sub-Page
// =============================================================================
@Composable
fun BrowserPrivacySettingsScreen(
    settings: AppSettings,
    subscribedBlockedDomainCount: Int,
    highlightKey: String?,
    onClearHighlight: () -> Unit,
    onNavigateBack: () -> Unit,
    onAdBlockerDefaultChange: (Boolean) -> Unit,
    onOpenAdBlockManagement: () -> Unit,
    onClipboardMonitorChange: (Boolean) -> Unit,
    onSoundOnCompleteChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onSaveSearchEngine: (BrowserSearchEngine, String) -> Unit = { _, _ -> },
    onSearchSuggestionsChange: (Boolean) -> Unit = {},
    onBrowserToolbarAtBottomChange: (Boolean) -> Unit = {},
    onClearBrowsingData: (ClearBrowsingDataOptions) -> Unit = {}
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val listState = rememberLazyListState()
    var activeHighlight by remember { mutableStateOf(highlightKey) }
    var showClearBrowsingDataDialog by remember { mutableStateOf(false) }

    LaunchedEffect(highlightKey) {
        if (highlightKey != null) {
            activeHighlight = highlightKey
            val targetIndex = when (highlightKey) {
                SettingsHighlightKeys.ADBLOCK_DEFAULT,
                SettingsHighlightKeys.SEARCH_SUGGESTIONS,
                SettingsHighlightKeys.BROWSER_TOOLBAR_BOTTOM,
                SettingsHighlightKeys.CLEAR_BROWSING_DATA,
                SettingsHighlightKeys.CLIPBOARD,
                SettingsHighlightKeys.NOTIFICATION_SOUND -> 0
                SettingsHighlightKeys.SEARCH_ENGINE -> 1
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

    val adBlockSummary = remember(
        configuration,
        settings.enabledFilterLists,
        settings.filterListMetadata,
        settings.adBlockerSubscriptions,
        settings.adBlockerManualRules,
        settings.adBlockerWhitelistedDomains,
        subscribedBlockedDomainCount
    ) {
        AdBlockSummaryFormatter.formatSummary(
            context = context,
            settings = settings,
            subscribedBlockedDomainCount = subscribedBlockedDomainCount
        )
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_hub_browser_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "browser_privacy_toggles") {
                SettingsGroupCard {
                    SettingSwitchRow(
                        title = stringResource(R.string.settings_adblock_default),
                        subtitle = stringResource(R.string.settings_adblock_default_desc),
                        checked = settings.adBlockerDefaultEnabled,
                        onCheckedChange = onAdBlockerDefaultChange,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.ADBLOCK_DEFAULT
                    )

                    SettingsGroupDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable(onClick = onOpenAdBlockManagement)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_adblock_manage_title),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = adBlockSummary,
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    SettingsGroupDivider()

                    SettingSwitchRow(
                        title = stringResource(R.string.settings_search_suggestions_title),
                        subtitle = stringResource(R.string.settings_search_suggestions_desc),
                        checked = settings.searchSuggestionsEnabled,
                        onCheckedChange = onSearchSuggestionsChange,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.SEARCH_SUGGESTIONS
                    )

                    SettingsGroupDivider()

                    SettingSwitchRow(
                        title = stringResource(R.string.settings_browser_toolbar_bottom_title),
                        subtitle = stringResource(R.string.settings_browser_toolbar_bottom_desc),
                        checked = settings.browserToolbarAtBottom,
                        onCheckedChange = onBrowserToolbarAtBottomChange,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.BROWSER_TOOLBAR_BOTTOM
                    )

                    SettingsGroupDivider()

                    val isClearDataHighlighted = activeHighlight == SettingsHighlightKeys.CLEAR_BROWSING_DATA
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .then(
                                if (isClearDataHighlighted) {
                                    Modifier.background(
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { showClearBrowsingDataDialog = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_clear_browsing_data_title),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = stringResource(R.string.settings_clear_browsing_data_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    SettingsGroupDivider()

                    SettingSwitchRow(
                        title = stringResource(R.string.settings_clipboard_monitor),
                        subtitle = stringResource(R.string.settings_clipboard_monitor_desc),
                        checked = settings.clipboardMonitorEnabled,
                        onCheckedChange = onClipboardMonitorChange,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.CLIPBOARD
                    )

                    SettingsGroupDivider()

                    SettingSwitchRow(
                        title = stringResource(R.string.settings_sound_complete),
                        subtitle = stringResource(R.string.settings_sound_complete_desc),
                        checked = settings.soundOnComplete,
                        onCheckedChange = onSoundOnCompleteChange,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.NOTIFICATION_SOUND
                    )
                }
            }

            item(key = "browser_search_engine") {
                BrowserSearchEngineSettingsCard(
                    currentEngine = settings.browserSearchEngine,
                    currentCustomUrl = settings.customSearchEngineUrl,
                    isHighlighted = activeHighlight == SettingsHighlightKeys.SEARCH_ENGINE,
                    onSaveSearchEngine = onSaveSearchEngine
                )
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    if (showClearBrowsingDataDialog) {
        ClearBrowsingDataDialog(
            onConfirm = { options ->
                showClearBrowsingDataDialog = false
                onClearBrowsingData(options)
            },
            onDismiss = { showClearBrowsingDataDialog = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserSearchEngineSettingsCard(
    currentEngine: BrowserSearchEngine,
    currentCustomUrl: String,
    isHighlighted: Boolean,
    onSaveSearchEngine: (BrowserSearchEngine, String) -> Unit
) {
    var selectedEngine by remember(currentEngine) { mutableStateOf(currentEngine) }
    var customUrlInput by remember(currentCustomUrl) { mutableStateOf(currentCustomUrl) }
    var customUrlError by remember { mutableStateOf<String?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }

    val invalidUrlMsg = stringResource(R.string.settings_search_engine_custom_invalid)

    @Composable
    fun engineLabel(engine: BrowserSearchEngine): String = when (engine) {
        BrowserSearchEngine.GOOGLE -> stringResource(R.string.settings_search_engine_google)
        BrowserSearchEngine.DUCKDUCKGO -> stringResource(R.string.settings_search_engine_duckduckgo)
        BrowserSearchEngine.BING -> stringResource(R.string.settings_search_engine_bing)
        BrowserSearchEngine.BRAVE -> stringResource(R.string.settings_search_engine_brave)
        BrowserSearchEngine.STARTPAGE -> stringResource(R.string.settings_search_engine_startpage)
        BrowserSearchEngine.ECOSIA -> stringResource(R.string.settings_search_engine_ecosia)
        BrowserSearchEngine.CUSTOM -> stringResource(R.string.settings_search_engine_custom)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsSectionLabel(text = stringResource(R.string.settings_search_engine_section))
        SettingsGroupCard(
            isHighlighted = isHighlighted,
            contentPadding = PaddingValues(16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_search_engine_title),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.settings_search_engine_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                ExposedDropdownMenuBox(
                    expanded = menuExpanded,
                    onExpandedChange = { menuExpanded = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = engineLabel(selectedEngine),
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        leadingIcon = {
                            SearchEngineIcon(
                                engine = selectedEngine,
                                iconSize = 20.dp,
                                customTint = MaterialTheme.colorScheme.primary
                            )
                        },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuExpanded)
                        },
                        colors = SdmTheme.outlinedTextFieldColors(),
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )

                    ExposedDropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = SdmTheme.cardBorder
                    ) {
                        BrowserSearchEngine.entries.forEach { engine ->
                            val isSelected = selectedEngine == engine
                            DropdownMenuItem(
                                leadingIcon = {
                                    SearchEngineIcon(
                                        engine = engine,
                                        iconSize = 20.dp,
                                        customTint = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                },
                                text = {
                                    Text(
                                        text = engineLabel(engine),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                trailingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else {
                                    null
                                },
                                contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                                modifier = if (isSelected) {
                                    Modifier.background(
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                                    )
                                } else {
                                    Modifier
                                },
                                onClick = {
                                    selectedEngine = engine
                                    customUrlError = null
                                    menuExpanded = false
                                    if (engine != BrowserSearchEngine.CUSTOM) {
                                        onSaveSearchEngine(engine, customUrlInput.trim())
                                    }
                                }
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = selectedEngine == BrowserSearchEngine.CUSTOM) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = customUrlInput,
                            onValueChange = {
                                customUrlInput = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
                                customUrlError = null
                            },
                            label = { Text(stringResource(R.string.settings_search_engine_custom_url_label)) },
                            placeholder = { Text(stringResource(R.string.settings_search_engine_custom_url_placeholder)) },
                            singleLine = true,
                            isError = customUrlError != null,
                            supportingText = customUrlError?.let { err -> { Text(err) } },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                autoCorrectEnabled = false,
                                capitalization = KeyboardCapitalization.None,
                                imeAction = ImeAction.Done
                            ),
                            colors = SdmTheme.outlinedTextFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                val trimmed = BrowserUrlInputSanitizer.stripStrayDotSpaces(customUrlInput).trim()
                                if (!BrowserSearchEngine.isValidCustomUrl(trimmed)) {
                                    customUrlError = invalidUrlMsg
                                } else {
                                    customUrlError = null
                                    onSaveSearchEngine(BrowserSearchEngine.CUSTOM, trimmed)
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(stringResource(R.string.settings_search_engine_save_button))
                        }
                    }
                }
            }
        }
    }
}

// =============================================================================
// 5. Storage & Cleanup Sub-Page
// =============================================================================
@Composable
fun StorageDataSettingsScreen(
    uiState: SettingsUiState,
    highlightKey: String?,
    onClearHighlight: () -> Unit,
    onNavigateBack: () -> Unit,
    onCustomDownloadFolderSelected: (Uri) -> Unit,
    onResetCustomDownloadFolder: () -> Unit,
    onAutoCategorizeChange: (Boolean) -> Unit,
    onExportBackupToUri: (Uri) -> Unit,
    onInspectBackupFromUri: (Uri) -> Unit,
    onConfirmPendingRestore: () -> Unit,
    onDismissPendingRestore: () -> Unit,
    onCleanCacheClick: () -> Unit,
    onResetDefaults: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    onAutoOrganizeByFileTypeChange: (Boolean) -> Unit = {},
    onAutoOrganizeByGroupChange: (Boolean) -> Unit = {},
    onResetStatsClick: () -> Unit = {},
    onExportQueueToUri: (Uri) -> Unit = {},
    onImportQueueFromUri: (Uri) -> Unit = {}
) {
    val settings = uiState.settings
    val storage = uiState.storageInfo
    val listState = rememberLazyListState()
    var activeHighlight by remember { mutableStateOf(highlightKey) }
    var showResetDialog by remember { mutableStateOf(false) }
    val folderPickerErrorMsg = stringResource(R.string.settings_download_folder_picker_error)
    val backupPickerErrorMsg = stringResource(R.string.settings_backup_picker_error)

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            onCustomDownloadFolderSelected(treeUri)
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            onExportBackupToUri(uri)
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onInspectBackupFromUri(uri)
        }
    }

    val exportQueueLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            onExportQueueToUri(uri)
        }
    }

    val importQueueLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportQueueFromUri(uri)
        }
    }

    val isCustomFolderActive = !settings.customDownloadTreeUri.isNullOrBlank()
    val activeFolderLabel = settings.customDownloadFolderLabel
        ?.takeIf { isCustomFolderActive && it.isNotBlank() }
        ?: stringResource(R.string.settings_download_folder_default_path)

    LaunchedEffect(highlightKey) {
        if (highlightKey != null) {
            activeHighlight = highlightKey
            val targetIndex = when (highlightKey) {
                SettingsHighlightKeys.INTERNAL_STORAGE -> 0
                SettingsHighlightKeys.DOWNLOAD_FOLDER,
                SettingsHighlightKeys.AUTO_FOLDERS -> 1
                SettingsHighlightKeys.BACKUP_RESTORE -> 3
                SettingsHighlightKeys.CLEAR_CACHE -> 4
                SettingsHighlightKeys.RESET_DEFAULTS -> 5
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
        title = stringResource(R.string.settings_hub_storage_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card 1: Internal Storage
            item(key = SettingsHighlightKeys.INTERNAL_STORAGE) {
                val isStorageHigh = storage.usedFraction >= 0.85f
                val accentColor = if (isStorageHigh) {
                    SdmTheme.colors.warning
                } else {
                    MaterialTheme.colorScheme.primary
                }

                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.INTERNAL_STORAGE,
                    contentPadding = PaddingValues(16.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.settings_storage_free),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(
                                    R.string.settings_storage_free_value,
                                    FormatUtils.formatBytes(storage.availableBytes)
                                ),
                                style = MaterialTheme.typography.labelLarge.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = accentColor
                            )
                        }

                        LinearProgressIndicator(
                            progress = { storage.usedFraction },
                            color = accentColor,
                            trackColor = SdmTheme.colors.segmentTrack,
                            drawStopIndicator = {},
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )

                        Text(
                            text = stringResource(
                                R.string.settings_storage_used,
                                FormatUtils.formatBytes(storage.usedBytes),
                                FormatUtils.formatBytes(storage.totalBytes)
                            ),
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Card 2: Download Folder (SAF) + Auto-categorize folders
            item(key = SettingsHighlightKeys.DOWNLOAD_FOLDER) {
                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.DOWNLOAD_FOLDER
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderOpen,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_download_folder_title),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (isCustomFolderActive) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHighest
                                        }
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (isCustomFolderActive) {
                                                    R.string.settings_download_folder_custom_badge
                                                } else {
                                                    R.string.settings_download_folder_default_badge
                                                }
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isCustomFolderActive) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = activeFolderLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    runCatching { folderPickerLauncher.launch(null) }
                                        .onFailure {
                                            onShowMessage(folderPickerErrorMsg)
                                        }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.settings_download_folder_choose),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (isCustomFolderActive) {
                                OutlinedButton(
                                    onClick = onResetCustomDownloadFolder,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_download_folder_reset),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    SettingsGroupDivider()

                    SettingSwitchRow(
                        title = stringResource(R.string.settings_auto_categorize),
                        subtitle = when {
                            isCustomFolderActive && settings.autoCategorizeFolders ->
                                stringResource(
                                    R.string.settings_auto_categorize_custom_on,
                                    activeFolderLabel
                                )
                            isCustomFolderActive && !settings.autoCategorizeFolders ->
                                stringResource(
                                    R.string.settings_auto_categorize_custom_off,
                                    activeFolderLabel
                                )
                            settings.autoCategorizeFolders ->
                                stringResource(R.string.settings_auto_categorize_on)
                            else ->
                                stringResource(R.string.settings_auto_categorize_off)
                        },
                        checked = settings.autoCategorizeFolders,
                        onCheckedChange = onAutoCategorizeChange,
                        isHighlighted = activeHighlight == SettingsHighlightKeys.AUTO_FOLDERS
                    )
                }
            }

            // Card 2b: Auto-Organize Files (Subfolders by File Type & Group Title, default OFF)
            item(key = "auto_organize_files") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsSectionLabel(text = stringResource(R.string.settings_auto_organize_section_title))
                    SettingsGroupCard {
                        SettingSwitchRow(
                            title = stringResource(R.string.settings_auto_organize_by_type_title),
                            subtitle = stringResource(R.string.settings_auto_organize_by_type_desc),
                            checked = settings.autoOrganizeByFileType,
                            onCheckedChange = onAutoOrganizeByFileTypeChange
                        )
                        SettingsGroupDivider()
                        SettingSwitchRow(
                            title = stringResource(R.string.settings_auto_organize_by_group_title),
                            subtitle = stringResource(R.string.settings_auto_organize_by_group_desc),
                            checked = settings.autoOrganizeByGroup,
                            onCheckedChange = onAutoOrganizeByGroupChange
                        )
                        if (settings.autoOrganizeByFileType || settings.autoOrganizeByGroup) {
                            val previewBase = if (isCustomFolderActive) {
                                activeFolderLabel
                            } else {
                                "Downloads/SpeedDownloadManager"
                            }
                            val previewPath = buildString {
                                append(previewBase)
                                if (settings.autoOrganizeByFileType) append("/Videos")
                                if (settings.autoOrganizeByGroup) append("/My Playlist")
                            }
                            SettingsGroupDivider()
                            Text(
                                text = stringResource(R.string.settings_auto_organize_preview, previewPath),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Card 3: JSON Backup & Restore (Settings & Bookmarks)
            item(key = SettingsHighlightKeys.BACKUP_RESTORE) {
                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.BACKUP_RESTORE,
                    contentPadding = PaddingValues(16.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SettingsBackupRestore,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_backup_restore_title),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.settings_backup_restore_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    runCatching {
                                        exportBackupLauncher.launch(BackupManager.defaultBackupFileName())
                                    }.onFailure {
                                        onShowMessage(backupPickerErrorMsg)
                                    }
                                },
                                enabled = !uiState.isBackupBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (uiState.isBackupBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.settings_backup_busy),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.FileUpload,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.settings_backup_export_button),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        restoreBackupLauncher.launch(
                                            arrayOf("application/json", "text/plain", "*/*")
                                        )
                                    }.onFailure {
                                        onShowMessage(backupPickerErrorMsg)
                                    }
                                },
                                enabled = !uiState.isBackupBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FileDownload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.settings_backup_restore_button),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Card 4: Clear cache & temp files
            item(key = SettingsHighlightKeys.CLEAR_CACHE) {
                SettingsGroupCard(
                    isHighlighted = activeHighlight == SettingsHighlightKeys.CLEAR_CACHE,
                    contentPadding = PaddingValues(16.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onCleanCacheClick,
                            enabled = !uiState.isCleaningCache,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (uiState.isCleaningCache) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.settings_cleaning_cache),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.CleaningServices,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.settings_clean_cache_button),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Text(
                            text = uiState.lastCleanupSummary ?: stringResource(
                                R.string.settings_clean_cache_subtitle,
                                FormatUtils.formatBytes(uiState.estimatedCacheBytes)
                            ),
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = if (uiState.lastCleanupSummary != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }

            // Card 4b: Storage Breakdown Dashboard
            item(key = "storage_breakdown_card") {
                val breakdown = uiState.storageBreakdown
                SettingsGroupCard(contentPadding = PaddingValues(16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_storage_breakdown_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        StorageMetricRow(
                            label = stringResource(R.string.settings_storage_completed_files),
                            value = FormatUtils.formatBytes(breakdown.completedDownloadsBytes)
                        )
                        StorageMetricRow(
                            label = stringResource(R.string.settings_storage_active_temp),
                            value = FormatUtils.formatBytes(breakdown.activePartialTempBytes)
                        )
                        StorageMetricRow(
                            label = stringResource(R.string.settings_storage_orphan_temp),
                            value = FormatUtils.formatBytes(breakdown.orphanTempBytes)
                        )
                        StorageMetricRow(
                            label = stringResource(R.string.settings_storage_browser_cache),
                            value = FormatUtils.formatBytes(breakdown.browserCacheBytes)
                        )
                        StorageMetricRow(
                            label = stringResource(R.string.settings_storage_extractor_cache),
                            value = FormatUtils.formatBytes(breakdown.extractorCacheBytes)
                        )
                    }
                }
            }

            // Card 4c: Download Statistics & Wi-Fi vs Mobile Breakdown
            item(key = "download_analytics_card") {
                val stats = uiState.downloadAnalytics
                SettingsGroupCard(contentPadding = PaddingValues(16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.settings_stats_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            TextButton(onClick = onResetStatsClick) {
                                Text(stringResource(R.string.settings_stats_reset))
                            }
                        }
                        StorageMetricRow(
                            label = stringResource(R.string.settings_stats_total_data),
                            value = FormatUtils.formatBytes(stats.totalBytesDownloaded)
                        )
                        StorageMetricRow(
                            label = stringResource(R.string.settings_stats_completed_count),
                            value = stats.completedCount.toString()
                        )
                        if (stats.wifiBytesDownloaded > 0L || stats.cellularBytesDownloaded > 0L) {
                            LinearProgressIndicator(
                                progress = { stats.wifiFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                drawStopIndicator = {}
                            )
                            Text(
                                text = stringResource(
                                    R.string.settings_stats_wifi_vs_mobile,
                                    FormatUtils.formatBytes(stats.wifiBytesDownloaded),
                                    FormatUtils.formatBytes(stats.cellularBytesDownloaded)
                                ),
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (stats.categoryDistribution.isNotEmpty()) {
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                stats.categoryDistribution.forEach { (cat, count) ->
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                                    ) {
                                        Text(
                                            text = "$cat: $count",
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Card 4d: Queue Export / Import (.json / .txt)
            item(key = "queue_export_import_card") {
                SettingsGroupCard(contentPadding = PaddingValues(16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_queue_io_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.settings_queue_io_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        exportQueueLauncher.launch(
                                            com.sdm.speeddownloadmanager.util.QueueExportImportManager.defaultExportFileName()
                                        )
                                    }.onFailure { onShowMessage(backupPickerErrorMsg) }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.settings_queue_export_button))
                            }
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        importQueueLauncher.launch(
                                            arrayOf("application/json", "text/plain", "*/*")
                                        )
                                    }.onFailure { onShowMessage(backupPickerErrorMsg) }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.settings_queue_import_button))
                            }
                        }
                    }
                }
            }

            // Card 3: Separated Reset to defaults section at bottom
            item(key = SettingsHighlightKeys.RESET_DEFAULTS) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    SettingsSectionLabel(text = stringResource(R.string.settings_danger_zone))
                    SettingsGroupCard(
                        isHighlighted = activeHighlight == SettingsHighlightKeys.RESET_DEFAULTS,
                        contentPadding = PaddingValues(16.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_reset_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { showResetDialog = true },
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.RestartAlt,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.settings_reset_button),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    val pendingRestore = uiState.pendingRestorePayload
    if (pendingRestore != null) {
        AlertDialog(
            onDismissRequest = onDismissPendingRestore,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.SettingsBackupRestore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text(stringResource(R.string.settings_backup_restore_dialog_title))
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (pendingRestore.domainRules.isNotEmpty()) {
                            stringResource(
                                R.string.settings_backup_restore_dialog_body_with_rules,
                                pendingRestore.presentSettingsCount,
                                pendingRestore.bookmarks.size,
                                pendingRestore.domainRules.size
                            )
                        } else {
                            stringResource(
                                R.string.settings_backup_restore_dialog_body,
                                pendingRestore.presentSettingsCount,
                                pendingRestore.bookmarks.size
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (pendingRestore.exportedAtUtc.isNotBlank()) {
                        Text(
                            text = stringResource(
                                R.string.settings_backup_restore_dialog_meta,
                                pendingRestore.exportedAtUtc
                            ),
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = onConfirmPendingRestore) {
                    Text(stringResource(R.string.settings_backup_restore_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissPendingRestore) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.RestartAlt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(stringResource(R.string.settings_reset_dialog_title))
            },
            text = {
                Text(
                    text = stringResource(R.string.settings_reset_dialog_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetDialog = false
                        onResetDefaults()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(stringResource(R.string.action_reset))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun StorageMetricRow(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium.tabular(),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
