package com.sdm.speeddownloadmanager.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AlarmOff
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.DownloadScheduleCalculator
import com.sdm.speeddownloadmanager.engine.DownloadScheduleConfig
import com.sdm.speeddownloadmanager.engine.ScheduleConstraintsSpec
import com.sdm.speeddownloadmanager.engine.ScheduleQuickPreset
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ScheduleDownloadDialog(
    activeScheduledTimeMs: Long?,
    wifiOnly: Boolean,
    onDismiss: () -> Unit,
    onConfirmSchedule: (hourOfDay: Int, minute: Int) -> Unit = { _, _ -> },
    onCancelSchedule: () -> Unit = {},
    initialEndAtMs: Long? = null,
    initialConstraintsMask: Int = 0,
    @StringRes titleRes: Int = R.string.dialog_schedule_title,
    @StringRes descRes: Int = R.string.dialog_schedule_desc,
    showCancelButton: Boolean = true,
    onConfirmScheduleConfig: ((DownloadScheduleConfig) -> Unit)? = null
) {
    val context = LocalContext.current
    val nowAtOpen = remember { System.currentTimeMillis() }
    val initialConstraints = remember(initialConstraintsMask, wifiOnly) {
        if (initialConstraintsMask != 0) {
            ScheduleConstraintsSpec.fromBitmask(initialConstraintsMask)
        } else {
            ScheduleConstraintsSpec(wifiOnly = wifiOnly)
        }
    }

    val defaultStartCal = remember(activeScheduledTimeMs, nowAtOpen) {
        Calendar.getInstance().apply {
            if (activeScheduledTimeMs != null && activeScheduledTimeMs > nowAtOpen) {
                timeInMillis = activeScheduledTimeMs
            } else {
                timeInMillis = DownloadScheduleCalculator.computePresetStartMs(
                    preset = ScheduleQuickPreset.IN_ONE_HOUR,
                    nowMs = nowAtOpen
                )
            }
        }
    }

    val defaultEndCal = remember(initialEndAtMs) {
        Calendar.getInstance().apply {
            if (initialEndAtMs != null && initialEndAtMs > 0L) {
                timeInMillis = initialEndAtMs
            } else {
                set(Calendar.HOUR_OF_DAY, 6)
                set(Calendar.MINUTE, 0)
            }
        }
    }

    var selectedPreset by remember(activeScheduledTimeMs) {
        mutableStateOf(
            if (activeScheduledTimeMs != null && activeScheduledTimeMs > nowAtOpen) {
                ScheduleQuickPreset.CUSTOM
            } else {
                ScheduleQuickPreset.IN_ONE_HOUR
            }
        )
    }

    val startPickerState = rememberTimePickerState(
        initialHour = defaultStartCal.get(Calendar.HOUR_OF_DAY),
        initialMinute = defaultStartCal.get(Calendar.MINUTE),
        is24Hour = true
    )

    var enableStopWindow by remember(initialEndAtMs) {
        mutableStateOf(initialEndAtMs != null && initialEndAtMs > 0L)
    }
    val stopPickerState = rememberTimePickerState(
        initialHour = defaultEndCal.get(Calendar.HOUR_OF_DAY),
        initialMinute = defaultEndCal.get(Calendar.MINUTE),
        is24Hour = true
    )

    var ruleWifiOnly by remember(initialConstraints) { mutableStateOf(initialConstraints.wifiOnly) }
    var ruleChargingOnly by remember(initialConstraints) { mutableStateOf(initialConstraints.requiresCharging) }
    var ruleBatteryNotLow by remember(initialConstraints) { mutableStateOf(initialConstraints.requiresBatteryNotLow) }

    // Sync TimeInput when quick preset chips are tapped
    LaunchedEffect(selectedPreset) {
        if (selectedPreset == ScheduleQuickPreset.TONIGHT_MIDNIGHT ||
            selectedPreset == ScheduleQuickPreset.IN_ONE_HOUR
        ) {
            val targetMs = DownloadScheduleCalculator.computePresetStartMs(
                preset = selectedPreset,
                nowMs = System.currentTimeMillis()
            )
            val cal = Calendar.getInstance().apply { timeInMillis = targetMs }
            startPickerState.hour = cal.get(Calendar.HOUR_OF_DAY)
            startPickerState.minute = cal.get(Calendar.MINUTE)
        }
    }

    val previewStartMs = remember(selectedPreset, startPickerState.hour, startPickerState.minute) {
        val now = System.currentTimeMillis()
        when (selectedPreset) {
            ScheduleQuickPreset.TONIGHT_MIDNIGHT ->
                DownloadScheduleCalculator.computePresetStartMs(ScheduleQuickPreset.TONIGHT_MIDNIGHT, now)
            ScheduleQuickPreset.IN_ONE_HOUR ->
                DownloadScheduleCalculator.computePresetStartMs(ScheduleQuickPreset.IN_ONE_HOUR, now)
            ScheduleQuickPreset.CUSTOM ->
                DownloadScheduleCalculator.computeNextOccurrenceMs(
                    hourOfDay = startPickerState.hour,
                    minute = startPickerState.minute,
                    nowMs = now
                )
        }
    }
    val previewEndMs = remember(enableStopWindow, previewStartMs, stopPickerState.hour, stopPickerState.minute) {
        if (!enableStopWindow) {
            null
        } else {
            DownloadScheduleCalculator.computeEndWindowMs(
                startEpochMs = previewStartMs,
                endHourOfDay = stopPickerState.hour,
                endMinute = stopPickerState.minute
            )
        }
    }
    val isCrossMidnight = previewEndMs != null &&
        DownloadScheduleCalculator.isCrossMidnightWindow(previewStartMs, previewEndMs)

    val hasActiveSchedule = activeScheduledTimeMs != null &&
        activeScheduledTimeMs > System.currentTimeMillis()

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Schedule,
                contentDescription = null
            )
        },
        title = {
            Text(text = stringResource(titleRes))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(descRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )

                if (hasActiveSchedule && showCancelButton) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.dialog_schedule_active,
                                    formatScheduledTime(context, activeScheduledTimeMs)
                                ),
                                style = MaterialTheme.typography.labelLarge.tabular(),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            OutlinedButton(
                                onClick = onCancelSchedule,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AlarmOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.action_cancel_schedule))
                            }
                        }
                    }
                }

                // Quick start presets: Tonight 00:00 | In 1 hour | Custom
                Text(
                    text = stringResource(R.string.dialog_schedule_start_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = selectedPreset == ScheduleQuickPreset.TONIGHT_MIDNIGHT,
                        onClick = { selectedPreset = ScheduleQuickPreset.TONIGHT_MIDNIGHT },
                        label = { Text(stringResource(R.string.schedule_preset_tonight_midnight)) }
                    )
                    FilterChip(
                        selected = selectedPreset == ScheduleQuickPreset.IN_ONE_HOUR,
                        onClick = { selectedPreset = ScheduleQuickPreset.IN_ONE_HOUR },
                        label = { Text(stringResource(R.string.schedule_preset_in_one_hour)) }
                    )
                    FilterChip(
                        selected = selectedPreset == ScheduleQuickPreset.CUSTOM,
                        onClick = { selectedPreset = ScheduleQuickPreset.CUSTOM },
                        label = { Text(stringResource(R.string.schedule_preset_custom)) }
                    )
                }

                AnimatedVisibility(visible = selectedPreset == ScheduleQuickPreset.CUSTOM) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        TimeInput(state = startPickerState)
                    }
                }

                // Live resolved start preview
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = SdmTheme.cardBorder
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.schedule_preview_start,
                                formatScheduledTime(context, previewStartMs)
                            ),
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (previewEndMs != null) {
                            Text(
                                text = stringResource(
                                    if (isCrossMidnight) {
                                        R.string.schedule_preview_stop_next_day
                                    } else {
                                        R.string.schedule_preview_stop_same_day
                                    },
                                    formatScheduleClockShort(context, previewEndMs)
                                ),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                HorizontalDivider(color = SdmTheme.dividerColor)

                // Optional Stop Window (e.g. auto-pause at 06:00)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { enableStopWindow = !enableStopWindow },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.TimerOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.dialog_schedule_stop_window_title),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.dialog_schedule_stop_window_desc),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = enableStopWindow,
                        onCheckedChange = { enableStopWindow = it }
                    )
                }

                AnimatedVisibility(visible = enableStopWindow) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        TimeInput(state = stopPickerState)
                    }
                }

                HorizontalDivider(color = SdmTheme.dividerColor)

                // Smart Rules (WorkManager Constraints)
                Text(
                    text = stringResource(R.string.dialog_schedule_rules_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                ScheduleRuleCheckboxRow(
                    icon = Icons.Rounded.Wifi,
                    label = stringResource(R.string.schedule_rule_wifi_only),
                    checked = ruleWifiOnly,
                    onCheckedChange = { ruleWifiOnly = it }
                )
                ScheduleRuleCheckboxRow(
                    icon = Icons.Rounded.BatteryChargingFull,
                    label = stringResource(R.string.schedule_rule_charging_only),
                    checked = ruleChargingOnly,
                    onCheckedChange = { ruleChargingOnly = it }
                )
                ScheduleRuleCheckboxRow(
                    icon = Icons.Rounded.BatteryAlert,
                    label = stringResource(R.string.schedule_rule_battery_not_low),
                    checked = ruleBatteryNotLow,
                    onCheckedChange = { ruleBatteryNotLow = it }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val now = System.currentTimeMillis()
                    val resolvedStartMs = when (selectedPreset) {
                        ScheduleQuickPreset.TONIGHT_MIDNIGHT ->
                            DownloadScheduleCalculator.computePresetStartMs(
                                ScheduleQuickPreset.TONIGHT_MIDNIGHT,
                                now
                            )
                        ScheduleQuickPreset.IN_ONE_HOUR ->
                            DownloadScheduleCalculator.computePresetStartMs(
                                ScheduleQuickPreset.IN_ONE_HOUR,
                                now
                            )
                        ScheduleQuickPreset.CUSTOM ->
                            DownloadScheduleCalculator.computeNextOccurrenceMs(
                                hourOfDay = startPickerState.hour,
                                minute = startPickerState.minute,
                                nowMs = now
                            )
                    }
                    val resolvedEndMs = if (enableStopWindow) {
                        DownloadScheduleCalculator.computeEndWindowMs(
                            startEpochMs = resolvedStartMs,
                            endHourOfDay = stopPickerState.hour,
                            endMinute = stopPickerState.minute
                        )
                    } else {
                        null
                    }
                    val config = DownloadScheduleConfig(
                        scheduledAtMs = resolvedStartMs,
                        scheduleEndAtMs = resolvedEndMs,
                        constraints = ScheduleConstraintsSpec(
                            wifiOnly = ruleWifiOnly,
                            requiresCharging = ruleChargingOnly,
                            requiresBatteryNotLow = ruleBatteryNotLow
                        )
                    )
                    if (onConfirmScheduleConfig != null) {
                        onConfirmScheduleConfig(config)
                    } else {
                        val cal = Calendar.getInstance().apply { timeInMillis = resolvedStartMs }
                        onConfirmSchedule(
                            cal.get(Calendar.HOUR_OF_DAY),
                            cal.get(Calendar.MINUTE)
                        )
                    }
                }
            ) {
                Text(stringResource(R.string.action_set_schedule))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@Composable
private fun ScheduleRuleCheckboxRow(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

internal fun formatScheduleClockShort(context: Context, epochMs: Long): String {
    val activeLocale = FormatUtils.resolveLocale(context)
    return SimpleDateFormat("HH:mm", activeLocale).format(Date(epochMs))
}

internal fun formatScheduledTime(context: Context, epochMs: Long): String {
    val nowCal = Calendar.getInstance()
    val targetCal = Calendar.getInstance().apply { timeInMillis = epochMs }
    val sameDay = nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR) &&
        nowCal.get(Calendar.DAY_OF_YEAR) == targetCal.get(Calendar.DAY_OF_YEAR)

    val tomorrowCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }
    val isTomorrow = tomorrowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR) &&
        tomorrowCal.get(Calendar.DAY_OF_YEAR) == targetCal.get(Calendar.DAY_OF_YEAR)

    val activeLocale = FormatUtils.resolveLocale(context)
    val timeFormat = SimpleDateFormat("HH:mm", activeLocale)
    val timeStr = timeFormat.format(Date(epochMs))

    return when {
        sameDay -> context.getString(R.string.schedule_today, timeStr)
        isTomorrow -> context.getString(R.string.schedule_tomorrow, timeStr)
        else -> {
            val fullFormat = SimpleDateFormat("dd MMM, HH:mm", activeLocale)
            fullFormat.format(Date(epochMs))
        }
    }
}
