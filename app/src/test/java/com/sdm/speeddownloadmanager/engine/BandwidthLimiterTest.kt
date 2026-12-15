package com.sdm.speeddownloadmanager.engine

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BandwidthLimiterTest {

    @After
    fun tearDown() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val settingsRepository = SettingsRepository(context)
            settingsRepository.setSpeedLimitKBps(0)
            withTimeout(5_000L) {
                settingsRepository.settingsFlow.first { it.speedLimitKBps == 0 }
            }
        }
    }

    @Test
    fun acquire_returnsImmediatelyWhenSpeedLimitIsUnlimited() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepository = SettingsRepository(context)
        settingsRepository.setSpeedLimitKBps(0)
        withTimeout(5_000L) {
            settingsRepository.settingsFlow.first { it.speedLimitKBps == 0 }
        }

        val limiter = BandwidthLimiter(settingsRepository)
        val startNs = System.nanoTime()
        limiter.acquire(256 * 1024)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertTrue("Unlimited acquire should complete immediately, took ${elapsedMs}ms", elapsedMs < 150L)
    }

    @Test
    fun acquire_enforcesRateLimitDelayWhenBucketIsDepleted() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepository = SettingsRepository(context)
        // 64 KB/s => maxBurst = 16 KB (0.25s window)
        settingsRepository.setSpeedLimitKBps(64)
        withTimeout(5_000L) {
            settingsRepository.settingsFlow.first { it.speedLimitKBps == 64 }
        }

        val limiter = BandwidthLimiter(settingsRepository)

        // First 16 KB consumes the initial burst (0ms wait)
        limiter.acquire(16 * 1024)

        // Second 16 KB with no clock refill creates a 16 KB deficit => 250ms wait at 64 KB/s
        val startNs = System.nanoTime()
        limiter.acquire(16 * 1024)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("Expected throttling wait >= 200ms, got ${elapsedMs}ms", elapsedMs >= 200L)

        // Advancing clock by 500ms refills the bucket to full 16 KB burst => immediate next acquire
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        val afterRefillStartNs = System.nanoTime()
        limiter.acquire(16 * 1024)
        val afterRefillElapsedMs = (System.nanoTime() - afterRefillStartNs) / 1_000_000L
        assertTrue(
            "Expected immediate acquire after refill, took ${afterRefillElapsedMs}ms",
            afterRefillElapsedMs < 150L
        )
    }

    @Test
    fun acquire_cancellationRefundsUnwaitedTokensSoSiblingWorkersAreNotStarved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepository = SettingsRepository(context)
        // 32 KB/s => maxBurst = 16 KB
        settingsRepository.setSpeedLimitKBps(32)
        withTimeout(5_000L) {
            settingsRepository.settingsFlow.first { it.speedLimitKBps == 32 }
        }

        val limiter = BandwidthLimiter(settingsRepository)
        // Drain initial burst to 0 tokens
        limiter.acquire(16 * 1024)

        var workerACaughtCancellation = false
        // Worker A requests 64 KB => 2000ms wait at 32 KB/s
        val workerA = launch(Dispatchers.Default) {
            try {
                limiter.acquire(64 * 1024)
            } catch (ce: CancellationException) {
                workerACaughtCancellation = true
                throw ce
            }
        }

        // Let Worker A reserve tokens and enter its sleep loop
        delay(60L)
        workerA.cancelAndJoin()
        assertTrue("Cancelled worker must observe CancellationException", workerACaughtCancellation)

        // Worker B requests only 8 KB (250ms at 32 KB/s).
        // If Worker A's 64 KB reservation had leaked without refund, Worker B would wait ~2250ms.
        val workerBStartNs = System.nanoTime()
        limiter.acquire(8 * 1024)
        val workerBElapsedMs = (System.nanoTime() - workerBStartNs) / 1_000_000L

        assertTrue(
            "Sibling worker should only wait ~250ms after token refund, but waited ${workerBElapsedMs}ms",
            workerBElapsedMs < 1_000L
        )
    }
}
