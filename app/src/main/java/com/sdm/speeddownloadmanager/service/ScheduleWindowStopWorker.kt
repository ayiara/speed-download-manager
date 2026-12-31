package com.sdm.speeddownloadmanager.service

import android.content.Context
import androidx.annotation.Keep
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Companion WorkManager worker fired at `DownloadTaskEntity.scheduleEndAt` to cleanly pause
 * any scheduled download(s) still running past their configured stop window (e.g. `23:00 -> 06:00`).
 *
 * Enqueued without network or charging constraints so the auto-pause deadline always triggers
 * reliably even if network state or charger state changed mid-download.
 */
@Keep
class ScheduleWindowStopWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as? SpeedDownloadApp ?: return@withContext Result.failure()
        app.startupRecoveryJob.join()

        val explicitIds = inputData.getLongArray(ScheduledDownloadWorker.KEY_TASK_IDS)
            ?.toSet()
            .orEmpty()
        val nowMs = System.currentTimeMillis()

        val expiredDbTasks = app.repository.getActiveTasksWithExpiredWindow(nowMs)
        val candidateIds = buildSet {
            addAll(explicitIds)
            expiredDbTasks.forEach { add(it.id) }
        }

        if (candidateIds.isEmpty()) {
            AppLog.d(TAG, "ScheduleWindowStopWorker: tidak ada tugas aktif melewati batas waktu")
            return@withContext Result.success()
        }

        var pausedCount = 0
        for (taskId in candidateIds) {
            val task = app.repository.getTask(taskId) ?: continue
            // Skip tasks that already completed or were rescheduled to a future window
            if (task.status == DownloadStatus.COMPLETED) {
                app.repository.clearTaskSchedule(taskId)
                continue
            }
            val endAt = task.scheduleEndAt
            if (endAt != null && endAt > nowMs + WINDOW_GRACE_MS) {
                continue
            }

            if (task.status.isActive || task.status == DownloadStatus.QUEUED) {
                ScheduledDownloadWorker.cancelTaskIfRunning(taskId)
                DownloadForegroundService.pause(applicationContext, taskId)
                app.repository.updateTaskStatus(
                    taskId = taskId,
                    status = DownloadStatus.PAUSED,
                    errorMessage = null
                )
                pausedCount++
            }
            app.repository.clearTaskSchedule(taskId)
        }

        AppLog.d(
            TAG,
            "ScheduleWindowStopWorker selesai: paused=$pausedCount, checked=${candidateIds.size}"
        )
        Result.success()
    }

    companion object {
        private const val TAG = "SDM_SCHED_STOP"
        private const val WINDOW_GRACE_MS = 5_000L
    }
}
