package com.sdm.speeddownloadmanager.engine

import android.os.SystemClock
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * Pure helper computing effective global speed limits when a Scheduled Bandwidth Profile
 * (e.g., daytime cap 08:00–23:00, unlimited at night) is enabled.
 */
object ScheduledBandwidthProfile {

    /**
     * Returns `true` when [minuteOfDay] (`0..1439`) falls inside `[startMinute, endMinute)`.
     * Supports both same-day windows (e.g., `08:00..23:00`) and cross-midnight windows
     * (e.g., `22:00..06:00`). When `startMinute == endMinute`, treats the full 24h day as active.
     */
    fun isWithinWindow(
        minuteOfDay: Int,
        startMinute: Int,
        endMinute: Int
    ): Boolean {
        val m = minuteOfDay.coerceIn(0, 1439)
        val start = startMinute.coerceIn(0, 1439)
        val end = endMinute.coerceIn(0, 1439)
        return when {
            start == end -> true
            start < end -> m in start until end
            else -> m >= start || m < end
        }
    }

    /**
     * Resolves the effective global speed limit in KB/s for [settings] at [minuteOfDay].
     * Returns `0` for unlimited.
     */
    fun resolveEffectiveGlobalLimitKBps(
        settings: AppSettings,
        minuteOfDay: Int = currentLocalMinuteOfDay()
    ): Int {
        if (!settings.scheduledSpeedLimitEnabled) {
            return settings.speedLimitKBps.coerceAtLeast(0)
        }
        return if (isWithinWindow(minuteOfDay, settings.scheduledSpeedStartMinute, settings.scheduledSpeedEndMinute)) {
            settings.scheduledSpeedLimitKBps.coerceAtLeast(0)
        } else {
            settings.speedLimitKBps.coerceAtLeast(0)
        }
    }

    fun isScheduledWindowActiveNow(
        settings: AppSettings,
        minuteOfDay: Int = currentLocalMinuteOfDay()
    ): Boolean {
        return settings.scheduledSpeedLimitEnabled &&
            isWithinWindow(minuteOfDay, settings.scheduledSpeedStartMinute, settings.scheduledSpeedEndMinute)
    }

    fun formatMinuteOfDay(minuteOfDay: Int): String {
        val clamped = minuteOfDay.coerceIn(0, 1439)
        val hour = clamped / 60
        val minute = clamped % 60
        return String.format(Locale.US, "%02d:%02d", hour, minute)
    }

    fun currentLocalMinuteOfDay(): Int {
        val cal = Calendar.getInstance()
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }
}

/**
 * Non-blocking token-bucket bandwidth limiter shared across all download workers
 * (Direct multi-thread, HLS, DASH, Remote ZIP). Dynamically evaluates both:
 * 1. Global / Scheduled Bandwidth Profile ([ScheduledBandwidthProfile])
 * 2. Optional per-task speed cap (`taskLimitKBps`)
 */
class BandwidthLimiter(
    private val settingsRepository: SettingsRepository,
    private val minuteOfDayProvider: () -> Int = ScheduledBandwidthProfile::currentLocalMinuteOfDay
) {
    private val globalBucket = TokenBucket()
    private val taskBuckets = ConcurrentHashMap<Long, TokenBucket>()
    private val taskSpeedLimits = ConcurrentHashMap<Long, Int>()

    fun effectiveGlobalLimitKBps(): Int =
        ScheduledBandwidthProfile.resolveEffectiveGlobalLimitKBps(
            settings = settingsRepository.currentSettings,
            minuteOfDay = minuteOfDayProvider()
        )

    fun setTaskSpeedLimitKBps(taskId: Long, limitKBps: Int) {
        if (taskId <= 0L) return
        val clamped = limitKBps.coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
        if (clamped <= 0) {
            taskSpeedLimits.remove(taskId)
        } else {
            taskSpeedLimits[taskId] = clamped
        }
    }

    fun releaseTaskBucket(taskId: Long) {
        if (taskId > 0L) {
            taskBuckets.remove(taskId)
            taskSpeedLimits.remove(taskId)
        }
    }

    suspend fun acquire(
        bytes: Int,
        taskId: Long = 0L,
        taskLimitKBps: Int = 0
    ) {
        if (bytes <= 0) return
        currentCoroutineContext().ensureActive()

        // 1. Enforce global / scheduled bandwidth limit
        globalBucket.acquire(bytes) { effectiveGlobalLimitKBps() }

        // 2. Enforce optional per-task speed cap (explicit override or live map entry)
        if (taskId > 0L) {
            val effectiveTaskLimit = if (taskLimitKBps > 0) taskLimitKBps else (taskSpeedLimits[taskId] ?: 0)
            if (effectiveTaskLimit > 0) {
                val bucket = taskBuckets.computeIfAbsent(taskId) { TokenBucket() }
                bucket.acquire(bytes) {
                    val live = if (taskLimitKBps > 0) taskLimitKBps else (taskSpeedLimits[taskId] ?: 0)
                    live.coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
                }
            }
        }
    }

    private class TokenBucket {
        private val mutex = Mutex()
        private var availableTokens: Double = 0.0
        private var lastRefillTimeNs: Long = SystemClock.elapsedRealtimeNanos()
        private var lastRateBytesPerSec: Long = 0L

        suspend fun acquire(bytes: Int, limitKBpsProvider: () -> Int) {
            val initialLimitKBps = limitKBpsProvider()
            if (initialLimitKBps <= 0) return

            val waitMs = mutex.withLock {
                val currentLimitKBps = limitKBpsProvider()
                if (currentLimitKBps <= 0) {
                    lastRateBytesPerSec = 0L
                    availableTokens = 0.0
                    return@withLock 0L
                }

                val rateBytesPerSec = currentLimitKBps.toLong() * BYTES_PER_KB
                val nowNs = SystemClock.elapsedRealtimeNanos()
                val maxBurstBytes = (rateBytesPerSec * BURST_WINDOW_SECONDS).coerceAtLeast(MIN_BURST_BYTES)

                if (lastRateBytesPerSec != rateBytesPerSec) {
                    lastRateBytesPerSec = rateBytesPerSec
                    lastRefillTimeNs = nowNs
                    availableTokens = maxBurstBytes.coerceAtMost(bytes.toDouble())
                } else {
                    val elapsedNs = (nowNs - lastRefillTimeNs).coerceAtLeast(0L)
                    lastRefillTimeNs = nowNs
                    val refilled = (elapsedNs.toDouble() / NANOS_PER_SECOND) * rateBytesPerSec.toDouble()
                    availableTokens = (availableTokens + refilled).coerceAtMost(maxBurstBytes)
                }

                availableTokens -= bytes.toDouble()
                if (availableTokens >= 0.0) {
                    0L
                } else {
                    val deficitBytes = -availableTokens
                    ceil((deficitBytes / rateBytesPerSec.toDouble()) * 1000.0).toLong().coerceAtLeast(1L)
                }
            }

            if (waitMs <= 0L) return

            val waitStartMs = SystemClock.elapsedRealtime()
            var remainingMs = waitMs
            val startedLimitKBps = initialLimitKBps
            try {
                while (remainingMs > 0L) {
                    currentCoroutineContext().ensureActive()
                    val liveLimitKBps = limitKBpsProvider()
                    if (liveLimitKBps <= 0 || liveLimitKBps > startedLimitKBps) {
                        break
                    }
                    val slice = remainingMs.coerceAtMost(WAIT_SLICE_MS)
                    delay(slice)
                    remainingMs -= slice
                }
                currentCoroutineContext().ensureActive()
            } catch (e: CancellationException) {
                val elapsedWaitMs = (SystemClock.elapsedRealtime() - waitStartMs).coerceAtLeast(0L)
                val unwaitedMs = (waitMs - elapsedWaitMs).coerceIn(0L, waitMs)
                val refundTokens = (bytes.toDouble() * (unwaitedMs.toDouble() / waitMs.toDouble()))
                    .coerceIn(0.0, bytes.toDouble())
                if (refundTokens > 0.0) {
                    withContext(NonCancellable) {
                        mutex.withLock {
                            val liveLimitKBps = limitKBpsProvider()
                            if (liveLimitKBps > 0) {
                                val rateBytesPerSec = liveLimitKBps.toLong() * BYTES_PER_KB
                                val maxBurstBytes = (rateBytesPerSec * BURST_WINDOW_SECONDS)
                                    .coerceAtLeast(MIN_BURST_BYTES)
                                availableTokens = (availableTokens + refundTokens).coerceAtMost(maxBurstBytes)
                            }
                        }
                    }
                }
                throw e
            }
        }
    }

    companion object {
        private const val BYTES_PER_KB = 1024L
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val BURST_WINDOW_SECONDS = 0.25
        private const val MIN_BURST_BYTES = 16_384.0
        private const val WAIT_SLICE_MS = 120L
    }
}
