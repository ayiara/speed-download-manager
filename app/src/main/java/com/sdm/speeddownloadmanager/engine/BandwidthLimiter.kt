package com.sdm.speeddownloadmanager.engine

import android.os.SystemClock
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.ceil

/**
 * Global non-blocking token-bucket bandwidth limiter shared across all download workers
 * (Direct multi-thread & HLS segments). Reads [SettingsRepository.currentSettings] dynamically
 * so changes to speedLimitKBps apply immediately to active downloads.
 */
class BandwidthLimiter(
    private val settingsRepository: SettingsRepository
) {
    private val mutex = Mutex()
    private var availableTokens: Double = 0.0
    private var lastRefillTimeNs: Long = SystemClock.elapsedRealtimeNanos()
    private var lastRateBytesPerSec: Long = 0L

    suspend fun acquire(bytes: Int) {
        if (bytes <= 0) return
        currentCoroutineContext().ensureActive()

        val initialLimitKBps = settingsRepository.currentSettings.speedLimitKBps
        if (initialLimitKBps <= 0) return

        val waitMs = mutex.withLock {
            val currentLimitKBps = settingsRepository.currentSettings.speedLimitKBps
            if (currentLimitKBps <= 0) {
                lastRateBytesPerSec = 0L
                availableTokens = 0.0
                return@withLock 0L
            }

            val rateBytesPerSec = currentLimitKBps.toLong() * BYTES_PER_KB
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val maxBurstBytes = (rateBytesPerSec * BURST_WINDOW_SECONDS).coerceAtLeast(MIN_BURST_BYTES)

            if (lastRateBytesPerSec != rateBytesPerSec) {
                // Speed limit changed dynamically: reset debt and seed bucket cleanly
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

        // Sleep in small slices outside the mutex so Pause/Cancel or dynamic limit increases react rapidly.
        // If cancelled mid-wait, refund the unwaited share of reserved tokens so sibling workers aren't starved.
        val waitStartMs = SystemClock.elapsedRealtime()
        var remainingMs = waitMs
        val startedLimitKBps = initialLimitKBps
        try {
            while (remainingMs > 0L) {
                currentCoroutineContext().ensureActive()
                val liveLimitKBps = settingsRepository.currentSettings.speedLimitKBps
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
                        val liveLimitKBps = settingsRepository.currentSettings.speedLimitKBps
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

    companion object {
        private const val BYTES_PER_KB = 1024L
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val BURST_WINDOW_SECONDS = 0.25
        private const val MIN_BURST_BYTES = 16_384.0
        private const val WAIT_SLICE_MS = 120L
    }
}
