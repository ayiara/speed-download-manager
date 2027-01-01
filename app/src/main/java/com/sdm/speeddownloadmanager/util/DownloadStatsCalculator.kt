package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.DownloadStatus

data class StorageBreakdown(
    val completedDownloadsBytes: Long = 0L,
    val activePartialTempBytes: Long = 0L,
    val orphanTempBytes: Long = 0L,
    val browserCacheBytes: Long = 0L,
    val extractorCacheBytes: Long = 0L
) {
    val safeCleanableBytes: Long
        get() = (orphanTempBytes + browserCacheBytes + extractorCacheBytes).coerceAtLeast(0L)
}

data class DownloadAnalyticsSnapshot(
    val totalBytesDownloaded: Long = 0L,
    val wifiBytesDownloaded: Long = 0L,
    val cellularBytesDownloaded: Long = 0L,
    val completedCount: Int = 0,
    val categoryDistribution: Map<String, Int> = emptyMap()
) {
    val wifiFraction: Float
        get() {
            val tracked = wifiBytesDownloaded + cellularBytesDownloaded
            return if (tracked > 0L) {
                (wifiBytesDownloaded.toDouble() / tracked.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                0f
            }
        }
}

object DownloadStatsCalculator {

    fun computeAnalytics(
        settings: AppSettings,
        tasks: List<DownloadTaskEntity>
    ): DownloadAnalyticsSnapshot {
        val completedTasks = tasks.filter { it.status == DownloadStatus.COMPLETED }
        val roomCompletedBytes = completedTasks.sumOf {
            maxOf(it.totalBytes.coerceAtLeast(0L), it.downloadedBytes.coerceAtLeast(0L))
        }
        val totalBytes = maxOf(settings.statsTotalBytesDownloaded, roomCompletedBytes)
        val completedCount = maxOf(settings.statsCompletedCount, completedTasks.size)

        val distribution = LinkedHashMap<String, Int>()
        for (task in completedTasks) {
            val cat = task.category.trim().ifEmpty {
                FileCategoryMapper.resolveCategory(task.fileName, task.mimeType).folderName
            }
            distribution[cat] = (distribution[cat] ?: 0) + 1
        }

        return DownloadAnalyticsSnapshot(
            totalBytesDownloaded = totalBytes,
            wifiBytesDownloaded = settings.statsWifiBytesDownloaded,
            cellularBytesDownloaded = settings.statsCellularBytesDownloaded,
            completedCount = completedCount,
            categoryDistribution = distribution
        )
    }
}
