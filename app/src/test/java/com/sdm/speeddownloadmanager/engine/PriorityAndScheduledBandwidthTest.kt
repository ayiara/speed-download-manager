package com.sdm.speeddownloadmanager.engine

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PriorityAndScheduledBandwidthTest {

    @Test
    fun priorityQueueCoordinator_promotesHighThenNormalThenLowWithFifoTieBreak() = runBlocking {
        val promotedOrder = mutableListOf<Long>()
        val controller = DownloadQueueController(
            initialMaxConcurrent = 1,
            onPromote = { promotedOrder.add(it) }
        )

        // Task 10 starts immediately as only active slot
        controller.enqueue(10L, priority = DownloadPriority.NORMAL)
        // Queue Low (11), Normal (12), High (13), High (14), Normal (15)
        controller.enqueue(11L, priority = DownloadPriority.LOW)
        controller.enqueue(12L, priority = DownloadPriority.NORMAL)
        controller.enqueue(13L, priority = DownloadPriority.HIGH)
        controller.enqueue(14L, priority = DownloadPriority.HIGH)
        controller.enqueue(15L, priority = DownloadPriority.NORMAL)

        assertEquals(listOf(10L), promotedOrder)

        // Releasing slots should drain 13 -> 14 (HIGH FIFO) -> 12 -> 15 (NORMAL FIFO) -> 11 (LOW)
        controller.onTaskFinished(10L)
        controller.onTaskFinished(13L)
        controller.onTaskFinished(14L)
        controller.onTaskFinished(12L)
        controller.onTaskFinished(15L)
        controller.onTaskFinished(11L)

        assertEquals(listOf(10L, 13L, 14L, 12L, 15L, 11L), promotedOrder)
    }

    @Test
    fun scheduledBandwidthProfile_handlesDaytimeAndCrossMidnightWindows() {
        val daytimeCap = AppSettings(
            speedLimitKBps = 0, // unlimited outside window
            scheduledSpeedLimitEnabled = true,
            scheduledSpeedLimitKBps = 1024,
            scheduledSpeedStartMinute = 8 * 60,
            scheduledSpeedEndMinute = 23 * 60
        )
        assertEquals(1024, ScheduledBandwidthProfile.resolveEffectiveGlobalLimitKBps(daytimeCap, 8 * 60))
        assertEquals(1024, ScheduledBandwidthProfile.resolveEffectiveGlobalLimitKBps(daytimeCap, 14 * 60 + 30))
        assertEquals(0, ScheduledBandwidthProfile.resolveEffectiveGlobalLimitKBps(daytimeCap, 23 * 60))
        assertEquals(0, ScheduledBandwidthProfile.resolveEffectiveGlobalLimitKBps(daytimeCap, 3 * 60))
        assertTrue(ScheduledBandwidthProfile.isScheduledWindowActiveNow(daytimeCap, 12 * 60))
        assertFalse(ScheduledBandwidthProfile.isScheduledWindowActiveNow(daytimeCap, 2 * 60))

        val crossMidnight = AppSettings(
            speedLimitKBps = 2048,
            scheduledSpeedLimitEnabled = true,
            scheduledSpeedLimitKBps = 0, // full speed overnight 22:00..06:00
            scheduledSpeedStartMinute = 22 * 60,
            scheduledSpeedEndMinute = 6 * 60
        )
        assertEquals(0, ScheduledBandwidthProfile.resolveEffectiveGlobalLimitKBps(crossMidnight, 23 * 60 + 15))
        assertEquals(0, ScheduledBandwidthProfile.resolveEffectiveGlobalLimitKBps(crossMidnight, 2 * 60))
        assertEquals(2048, ScheduledBandwidthProfile.resolveEffectiveGlobalLimitKBps(crossMidnight, 6 * 60))
        assertEquals(2048, ScheduledBandwidthProfile.resolveEffectiveGlobalLimitKBps(crossMidnight, 15 * 60))

        assertEquals("08:05", ScheduledBandwidthProfile.formatMinuteOfDay(8 * 60 + 5))
    }

    @Test
    fun bandwidthLimiter_evaluatesDynamicScheduleAndPerTaskLimit() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val settingsRepo = SettingsRepository(context)
        settingsRepo.setSpeedLimitKBps(0)
        settingsRepo.setScheduledSpeedProfile(
            enabled = true,
            limitKBps = 512,
            startMinute = 9 * 60,
            endMinute = 17 * 60
        )
        var simulatedMinute = 10 * 60
        val limiter = BandwidthLimiter(
            settingsRepository = settingsRepo,
            minuteOfDayProvider = { simulatedMinute }
        )

        assertEquals(512, limiter.effectiveGlobalLimitKBps())
        simulatedMinute = 21 * 60
        assertEquals(0, limiter.effectiveGlobalLimitKBps())

        // Per-task cap acquires cleanly and releases without leaking
        limiter.setTaskSpeedLimitKBps(taskId = 77L, limitKBps = 4096)
        limiter.acquire(bytes = 4096, taskId = 77L)
        limiter.releaseTaskBucket(77L)
    }
}
