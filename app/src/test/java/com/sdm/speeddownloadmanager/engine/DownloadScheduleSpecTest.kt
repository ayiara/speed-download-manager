package com.sdm.speeddownloadmanager.engine

import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DownloadScheduleSpecTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun utcTime(year: Int, monthZeroBased: Int, day: Int, hour: Int, minute: Int): Long {
        return Calendar.getInstance(utc).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    @Test
    fun `next occurrence stays on same day when target clock is still ahead`() {
        val now = utcTime(2026, Calendar.DECEMBER, 29, 14, 15)
        val expected = utcTime(2026, Calendar.DECEMBER, 29, 23, 0)

        val actual = DownloadScheduleCalculator.computeNextOccurrenceMs(
            hourOfDay = 23,
            minute = 0,
            nowMs = now,
            timeZone = utc
        )

        assertEquals(expected, actual)
    }

    @Test
    fun `next occurrence rolls over to tomorrow when target clock already passed`() {
        val now = utcTime(2026, Calendar.DECEMBER, 29, 14, 15)
        val expected = utcTime(2026, Calendar.DECEMBER, 30, 6, 0)

        val actual = DownloadScheduleCalculator.computeNextOccurrenceMs(
            hourOfDay = 6,
            minute = 0,
            nowMs = now,
            timeZone = utc
        )

        assertEquals(expected, actual)
    }

    @Test
    fun `preset tonight midnight resolves to next 00-00`() {
        val now = utcTime(2026, Calendar.DECEMBER, 29, 21, 30)
        val expected = utcTime(2026, Calendar.DECEMBER, 30, 0, 0)

        val actual = DownloadScheduleCalculator.computePresetStartMs(
            preset = ScheduleQuickPreset.TONIGHT_MIDNIGHT,
            nowMs = now,
            timeZone = utc
        )

        assertEquals(expected, actual)
    }

    @Test
    fun `preset in one hour advances exactly 60 minutes`() {
        val now = utcTime(2026, Calendar.DECEMBER, 29, 23, 30)
        val expected = utcTime(2026, Calendar.DECEMBER, 30, 0, 30)

        val actual = DownloadScheduleCalculator.computePresetStartMs(
            preset = ScheduleQuickPreset.IN_ONE_HOUR,
            nowMs = now,
            timeZone = utc
        )

        assertEquals(expected, actual)
    }

    @Test
    fun `stop window handles cross-midnight 23-00 to 06-00 accurately`() {
        val startMs = utcTime(2026, Calendar.DECEMBER, 29, 23, 0)
        val expectedEndMs = utcTime(2026, Calendar.DECEMBER, 30, 6, 0)

        val actualEndMs = DownloadScheduleCalculator.computeEndWindowMs(
            startEpochMs = startMs,
            endHourOfDay = 6,
            endMinute = 0,
            timeZone = utc
        )

        assertEquals(expectedEndMs, actualEndMs)
        assertTrue(DownloadScheduleCalculator.isCrossMidnightWindow(startMs, actualEndMs, utc))
        assertEquals(7L * 60L * 60L * 1000L, actualEndMs - startMs)
    }

    @Test
    fun `stop window keeps same day for 01-00 to 06-00`() {
        val startMs = utcTime(2026, Calendar.DECEMBER, 30, 1, 0)
        val expectedEndMs = utcTime(2026, Calendar.DECEMBER, 30, 6, 0)

        val actualEndMs = DownloadScheduleCalculator.computeEndWindowMs(
            startEpochMs = startMs,
            endHourOfDay = 6,
            endMinute = 0,
            timeZone = utc
        )

        assertEquals(expectedEndMs, actualEndMs)
        assertFalse(DownloadScheduleCalculator.isCrossMidnightWindow(startMs, actualEndMs, utc))
        assertEquals(5L * 60L * 60L * 1000L, actualEndMs - startMs)
    }

    @Test
    fun `stop window equal to start clock rolls to +24h`() {
        val startMs = utcTime(2026, Calendar.DECEMBER, 29, 6, 0)
        val expectedEndMs = utcTime(2026, Calendar.DECEMBER, 30, 6, 0)

        val actualEndMs = DownloadScheduleCalculator.computeEndWindowMs(
            startEpochMs = startMs,
            endHourOfDay = 6,
            endMinute = 0,
            timeZone = utc
        )

        assertEquals(expectedEndMs, actualEndMs)
        assertTrue(DownloadScheduleCalculator.isCrossMidnightWindow(startMs, actualEndMs, utc))
    }

    @Test
    fun `constraints bitmask round-trips all 8 flag combinations`() {
        for (wifi in listOf(false, true)) {
            for (charging in listOf(false, true)) {
                for (battery in listOf(false, true)) {
                    val spec = ScheduleConstraintsSpec(
                        wifiOnly = wifi,
                        requiresCharging = charging,
                        requiresBatteryNotLow = battery
                    )
                    val decoded = ScheduleConstraintsSpec.fromBitmask(spec.toBitmask())
                    assertEquals(spec, decoded)
                    assertEquals(wifi || charging || battery, spec.hasAnyRule)
                }
            }
        }
    }

    @Test
    fun `constraints map accurately to WorkManager Constraints`() {
        val strict = ScheduleConstraintsSpec(
            wifiOnly = true,
            requiresCharging = true,
            requiresBatteryNotLow = true
        ).toWorkManagerConstraints()

        assertEquals(NetworkType.UNMETERED, strict.requiredNetworkType)
        assertTrue(strict.requiresCharging())
        assertTrue(strict.requiresBatteryNotLow())

        val relaxed = ScheduleConstraintsSpec(
            wifiOnly = false,
            requiresCharging = false,
            requiresBatteryNotLow = false
        ).toWorkManagerConstraints()

        assertEquals(NetworkType.CONNECTED, relaxed.requiredNetworkType)
        assertFalse(relaxed.requiresCharging())
        assertFalse(relaxed.requiresBatteryNotLow())

        val chargingOnly = ScheduleConstraintsSpec(
            wifiOnly = false,
            requiresCharging = true,
            requiresBatteryNotLow = false
        ).toWorkManagerConstraints()

        assertEquals(NetworkType.CONNECTED, chargingOnly.requiredNetworkType)
        assertTrue(chargingOnly.requiresCharging())
        assertFalse(chargingOnly.requiresBatteryNotLow())
    }

    @Test
    fun `window expiration and initial delay clamp cleanly`() {
        val start = 1_000_000L
        val end = 2_000_000L

        assertFalse(DownloadScheduleCalculator.isWindowExpired(nowMs = start, endEpochMs = end))
        assertTrue(DownloadScheduleCalculator.isWindowExpired(nowMs = end, endEpochMs = end))
        assertTrue(DownloadScheduleCalculator.isWindowExpired(nowMs = end + 100L, endEpochMs = end))
        assertFalse(DownloadScheduleCalculator.isWindowExpired(nowMs = end + 100L, endEpochMs = null))

        assertEquals(500_000L, DownloadScheduleCalculator.computeInitialDelayMs(1_500_000L, nowMs = start))
        assertEquals(1_000L, DownloadScheduleCalculator.computeInitialDelayMs(500_000L, nowMs = start))
    }
}
