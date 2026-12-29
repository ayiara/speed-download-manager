package com.sdm.speeddownloadmanager.engine

import androidx.work.Constraints
import androidx.work.NetworkType
import java.util.Calendar
import java.util.TimeZone

/**
 * Quick time presets offered in the Download Scheduler UI.
 */
enum class ScheduleQuickPreset {
    TONIGHT_MIDNIGHT,
    IN_ONE_HOUR,
    CUSTOM
}

/**
 * Smart execution rules encoded into Room v11's `DownloadTaskEntity.scheduleConstraints` bitmask
 * and mapped cleanly onto Android WorkManager [Constraints].
 */
data class ScheduleConstraintsSpec(
    val wifiOnly: Boolean = false,
    val requiresCharging: Boolean = false,
    val requiresBatteryNotLow: Boolean = false
) {
    val hasAnyRule: Boolean
        get() = wifiOnly || requiresCharging || requiresBatteryNotLow

    fun toBitmask(): Int {
        var mask = CONSTRAINT_NONE
        if (wifiOnly) mask = mask or CONSTRAINT_WIFI_ONLY
        if (requiresCharging) mask = mask or CONSTRAINT_CHARGING_ONLY
        if (requiresBatteryNotLow) mask = mask or CONSTRAINT_BATTERY_NOT_LOW
        return mask
    }

    fun toWorkManagerConstraints(): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(
                if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .setRequiresCharging(requiresCharging)
            .setRequiresBatteryNotLow(requiresBatteryNotLow)
            .build()
    }

    companion object {
        const val CONSTRAINT_NONE: Int = 0
        const val CONSTRAINT_WIFI_ONLY: Int = 1 shl 0
        const val CONSTRAINT_CHARGING_ONLY: Int = 1 shl 1
        const val CONSTRAINT_BATTERY_NOT_LOW: Int = 1 shl 2

        fun fromBitmask(mask: Int): ScheduleConstraintsSpec = ScheduleConstraintsSpec(
            wifiOnly = (mask and CONSTRAINT_WIFI_ONLY) != 0,
            requiresCharging = (mask and CONSTRAINT_CHARGING_ONLY) != 0,
            requiresBatteryNotLow = (mask and CONSTRAINT_BATTERY_NOT_LOW) != 0
        )
    }
}

/**
 * Complete user-selected schedule specification for a single download, group, or queue.
 */
data class DownloadScheduleConfig(
    val scheduledAtMs: Long,
    val scheduleEndAtMs: Long? = null,
    val constraints: ScheduleConstraintsSpec = ScheduleConstraintsSpec()
) {
    val constraintsMask: Int
        get() = constraints.toBitmask()
}

/**
 * Pure-Kotlin calendar & window math for [DownloadScheduleConfig], accurately supporting
 * presets (Tonight 00:00, In 1 hour, Custom) and cross-midnight stop windows (e.g. `23:00 -> 06:00`).
 */
object DownloadScheduleCalculator {

    private const val ONE_HOUR_MS = 60L * 60L * 1000L
    private const val MIN_WORK_DELAY_MS = 1_000L

    /**
     * Computes the next epoch timestamp matching `hourOfDay:minute:00.000` strictly after [nowMs].
     * If that time today has already passed (or equals [nowMs]), advances to tomorrow.
     */
    fun computeNextOccurrenceMs(
        hourOfDay: Int,
        minute: Int,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, hourOfDay.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= nowMs) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        return cal.timeInMillis
    }

    /**
     * Resolves a quick start preset relative to [nowMs].
     * - [ScheduleQuickPreset.TONIGHT_MIDNIGHT]: next `00:00` (upcoming midnight).
     * - [ScheduleQuickPreset.IN_ONE_HOUR]: [nowMs] + 1 hour (seconds/millis normalized to 0 when
     *   in the future, otherwise exact +1h).
     * - [ScheduleQuickPreset.CUSTOM]: next occurrence of the supplied custom hour/minute.
     */
    fun computePresetStartMs(
        preset: ScheduleQuickPreset,
        nowMs: Long,
        customHourOfDay: Int = 0,
        customMinute: Int = 0,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long = when (preset) {
        ScheduleQuickPreset.TONIGHT_MIDNIGHT -> computeNextOccurrenceMs(
            hourOfDay = 0,
            minute = 0,
            nowMs = nowMs,
            timeZone = timeZone
        )

        ScheduleQuickPreset.IN_ONE_HOUR -> {
            val cal = Calendar.getInstance(timeZone).apply {
                timeInMillis = nowMs + ONE_HOUR_MS
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (cal.timeInMillis <= nowMs) nowMs + ONE_HOUR_MS else cal.timeInMillis
        }

        ScheduleQuickPreset.CUSTOM -> computeNextOccurrenceMs(
            hourOfDay = customHourOfDay,
            minute = customMinute,
            nowMs = nowMs,
            timeZone = timeZone
        )
    }

    /**
     * Computes the optional auto-pause stop timestamp relative to [startEpochMs].
     *
     * Handles cross-midnight windows cleanly: e.g. start `23:00` with stop `06:00` produces
     * `06:00` on the following calendar day (+7 hours), whereas start `01:00` with stop `06:00`
     * produces `06:00` on the same calendar day (+5 hours).
     */
    fun computeEndWindowMs(
        startEpochMs: Long,
        endHourOfDay: Int,
        endMinute: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = startEpochMs
            set(Calendar.HOUR_OF_DAY, endHourOfDay.coerceIn(0, 23))
            set(Calendar.MINUTE, endMinute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= startEpochMs) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        return cal.timeInMillis
    }

    /**
     * Returns `true` when [endEpochMs] lands on a later calendar day than [startEpochMs]
     * (e.g. cross-midnight `23:00 -> 06:00`).
     */
    fun isCrossMidnightWindow(
        startEpochMs: Long,
        endEpochMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        val startCal = Calendar.getInstance(timeZone).apply { timeInMillis = startEpochMs }
        val endCal = Calendar.getInstance(timeZone).apply { timeInMillis = endEpochMs }
        return endCal.get(Calendar.YEAR) > startCal.get(Calendar.YEAR) ||
            (endCal.get(Calendar.YEAR) == startCal.get(Calendar.YEAR) &&
                endCal.get(Calendar.DAY_OF_YEAR) > startCal.get(Calendar.DAY_OF_YEAR))
    }

    /**
     * Returns `true` when [nowMs] has reached or passed [endEpochMs].
     */
    fun isWindowExpired(nowMs: Long, endEpochMs: Long?): Boolean =
        endEpochMs != null && endEpochMs > 0L && nowMs >= endEpochMs

    /**
     * Computes a safe positive WorkManager `initialDelay` in milliseconds.
     */
    fun computeInitialDelayMs(targetEpochMs: Long, nowMs: Long): Long =
        (targetEpochMs - nowMs).coerceAtLeast(MIN_WORK_DELAY_MS)
}
