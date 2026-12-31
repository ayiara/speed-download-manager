package com.sdm.speeddownloadmanager.service

import android.content.Context
import androidx.annotation.Keep
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.sdm.speeddownloadmanager.BuildConfig
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.AutoUpdateCheckCoordinator
import com.sdm.speeddownloadmanager.util.UpdateChecker
import com.sdm.speeddownloadmanager.util.UpdateNotificationHelper
import com.sdm.speeddownloadmanager.util.WorkManagerUpdateScheduleController
import com.sdm.speeddownloadmanager.util.runSuspendCatching

/**
 * Backup 24-hour periodic WorkManager job for "Notify me of updates".
 * Complements the primary foreground passive check so devices that allow background work
 * receive timely alerts even when the user hasn't opened the app recently.
 */
@Keep
class UpdateCheckWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? SpeedDownloadApp ?: return Result.success()
        val settingsRepo = app.settingsRepository
        val settings = settingsRepo.readCurrentSettings()

        if (!settings.notifyUpdates) {
            WorkManagerUpdateScheduleController(applicationContext).cancelPeriodicCheck()
            return Result.success()
        }

        val coordinator = AutoUpdateCheckCoordinator(
            currentVersionProvider = { BuildConfig.VERSION_NAME },
            checkRelease = { UpdateChecker(app.okHttpClient).checkLatestRelease() },
            readNotifyUpdates = { settingsRepo.readCurrentSettings().notifyUpdates },
            readLastAutoUpdateCheckMs = { settingsRepo.readCurrentSettings().lastAutoUpdateCheckMs },
            readLastNotifiedVersion = { settingsRepo.readCurrentSettings().lastNotifiedVersion },
            canPostNotifications = {
                UpdateNotificationHelper.hasNotificationPermission(applicationContext)
            },
            persistCheckTimestamps = { ts ->
                settingsRepo.setLastAutoUpdateCheckMs(ts)
                settingsRepo.setLastUpdateCheckMs(ts)
            },
            persistLastNotifiedVersion = { version ->
                settingsRepo.setLastNotifiedVersion(version)
            },
            postNotification = { update ->
                UpdateNotificationHelper.showUpdateAvailableNotification(applicationContext, update)
            }
        )

        runSuspendCatching {
            val outcome = coordinator.runCheck(enforceCooldown = false)
            AppLog.d(TAG, "Periodic update check finished: $outcome")
        }.onFailure { err ->
            AppLog.w(TAG, "Periodic update check failed", err)
        }

        return Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "sdm_periodic_update_check"
        private const val TAG = "SDM_UPDATE_WORKER"
    }
}
