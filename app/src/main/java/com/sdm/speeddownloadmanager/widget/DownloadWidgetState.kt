package com.sdm.speeddownloadmanager.widget

import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.engine.DownloadRuntimeMetrics
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.ui.FormatUtils

data class DownloadWidgetSnapshot(
    val activeCount: Int = 0,
    val pausedCount: Int = 0,
    val completedCount: Int = 0,
    val totalSpeedBytesPerSec: Long = 0L,
    val primaryFileName: String? = null,
    val primaryProgressPercent: Int = 0,
    val hasActiveDownloads: Boolean = false,
    val hasPausedOrFailedDownloads: Boolean = false
)

object DownloadWidgetStateBuilder {

    fun buildSnapshot(
        tasks: List<DownloadTaskEntity>,
        runtimeMetrics: Map<Long, DownloadRuntimeMetrics> = emptyMap()
    ): DownloadWidgetSnapshot {
        val activeTasks = tasks.filter { it.status.isActive }
        val pausedTasks = tasks.filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }
        val completedCount = tasks.count { it.status == DownloadStatus.COMPLETED }
        val totalSpeed = activeTasks.sumOf { task ->
            runtimeMetrics[task.id]?.speedBytesPerSec ?: 0L
        }
        val primary = activeTasks.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
            ?: activeTasks.firstOrNull()

        val primaryPercent = when {
            primary == null -> 0
            primary.status == DownloadStatus.MERGING ->
                (runtimeMetrics[primary.id]?.mergeProgressPercent ?: 100).coerceIn(0, 100)
            primary.totalSegments > 0 ->
                ((primary.completedSegments * 100L) / primary.totalSegments.toLong()).toInt().coerceIn(0, 100)
            primary.totalBytes > 0L ->
                FormatUtils.calculatePercent(primary.downloadedBytes, primary.totalBytes)
            else -> 0
        }

        return DownloadWidgetSnapshot(
            activeCount = activeTasks.size,
            pausedCount = pausedTasks.size,
            completedCount = completedCount,
            totalSpeedBytesPerSec = totalSpeed,
            primaryFileName = primary?.fileName,
            primaryProgressPercent = primaryPercent,
            hasActiveDownloads = activeTasks.isNotEmpty(),
            hasPausedOrFailedDownloads = pausedTasks.isNotEmpty()
        )
    }
}
