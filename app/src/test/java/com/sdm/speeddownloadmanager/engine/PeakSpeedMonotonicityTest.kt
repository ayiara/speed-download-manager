package com.sdm.speeddownloadmanager.engine

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PeakSpeedMonotonicityTest {

    private lateinit var database: AppDatabase
    private lateinit var repository: DownloadRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = DownloadRepository(downloadDao = database.downloadDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun peakSpeed_neverDecreasesWhenHighSpikeScrollsOffRollingSparklineWindow() {
        val taskId = 42L
        val spikeSpeedBps = 5_530_000L // 5.53 MB/s

        // Ramp up and hit high peak of 5.53 MB/s
        val initialSamples = listOf(1_200_000L, 3_400_000L, spikeSpeedBps, 4_100_000L)
        for (speed in initialSamples) {
            repository.updateRuntimeMetrics(
                taskId,
                DownloadRuntimeMetrics(speedBytesPerSec = speed, activeThreads = 8)
            )
        }
        assertEquals(spikeSpeedBps, repository.runtimeMetrics.value[taskId]?.peakSpeedBytesPerSec)

        // Feed 60 lower samples around 2.5 MB/s (twice the 30-sample sparkline window)
        var previousPeak = repository.runtimeMetrics.value[taskId]!!.peakSpeedBytesPerSec
        for (i in 0 until 60) {
            val lowerSpeed = 2_300_000L + ((i % 5) * 100_000L) // 2.3..2.7 MB/s
            repository.updateRuntimeMetrics(
                taskId,
                DownloadRuntimeMetrics(speedBytesPerSec = lowerSpeed, activeThreads = 8)
            )
            val currentMetrics = repository.runtimeMetrics.value[taskId]!!
            assertTrue(
                "Peak speed must never decrease at sample #$i (prev=$previousPeak, now=${currentMetrics.peakSpeedBytesPerSec})",
                currentMetrics.peakSpeedBytesPerSec >= previousPeak
            )
            assertEquals(
                "Session peak must remain at 5.53 MB/s after spike scrolls off window",
                spikeSpeedBps,
                currentMetrics.peakSpeedBytesPerSec
            )
            previousPeak = currentMetrics.peakSpeedBytesPerSec
        }

        // Confirm the rolling sparkline window no longer contains the 5.53 MB/s spike
        val finalMetrics = repository.runtimeMetrics.value[taskId]!!
        assertEquals(DownloadRepository.MAX_SPEED_HISTORY_SAMPLES, finalMetrics.speedHistoryBps.size)
        assertTrue(
            "Rolling sparkline window should only retain recent ~2.5 MB/s samples",
            (finalMetrics.speedHistoryBps.maxOrNull() ?: 0L) < spikeSpeedBps
        )
        assertEquals(spikeSpeedBps, finalMetrics.peakSpeedBytesPerSec)

        // A new higher spike updates peak monotonically and stays pinned afterward
        val higherSpikeBps = 7_850_000L
        repository.updateRuntimeMetrics(
            taskId,
            DownloadRuntimeMetrics(speedBytesPerSec = higherSpikeBps, activeThreads = 8)
        )
        repository.updateRuntimeMetrics(
            taskId,
            DownloadRuntimeMetrics(speedBytesPerSec = 1_900_000L, activeThreads = 8)
        )
        assertEquals(higherSpikeBps, repository.runtimeMetrics.value[taskId]?.peakSpeedBytesPerSec)

        // Clearing runtime metrics (fresh start / retry) resets peak cleanly
        repository.clearRuntimeMetrics(taskId)
        repository.updateRuntimeMetrics(
            taskId,
            DownloadRuntimeMetrics(speedBytesPerSec = 1_800_000L, activeThreads = 8)
        )
        assertEquals(1_800_000L, repository.runtimeMetrics.value[taskId]?.peakSpeedBytesPerSec)
    }
}
