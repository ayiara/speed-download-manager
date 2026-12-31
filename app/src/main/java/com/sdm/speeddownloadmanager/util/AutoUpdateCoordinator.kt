package com.sdm.speeddownloadmanager.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.sdm.speeddownloadmanager.MainActivity
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.service.UpdateCheckWorker
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure policy helpers for dual-trigger automatic update checks:
 * 1. Foreground passive check gated by a 12-hour cooldown (resilient on aggressive OEM battery
 *    savers such as Infinix XOS where periodic background workers are often deferred/frozen).
 * 2. 24-hour periodic WorkManager backup.
 * 3. Deduplication via persisted [lastNotifiedVersion] so users are alerted at most once per release.
 */
object AutoUpdatePolicy {

    const val FOREGROUND_COOLDOWN_MS: Long = 12L * 60L * 60L * 1000L
    const val PERIODIC_WORK_INTERVAL_HOURS: Long = 24L

    fun normalizeVersionKey(rawVersion: String?): String? {
        val cleaned = rawVersion?.trim()
            ?.removePrefix("v")
            ?.removePrefix("V")
            ?.trim()
            ?.lowercase(Locale.US)
        return cleaned?.takeIf { it.isNotEmpty() }
    }

    fun shouldRunPassiveCheck(
        notifyUpdates: Boolean,
        lastAutoUpdateCheckMs: Long,
        nowMs: Long,
        cooldownMs: Long = FOREGROUND_COOLDOWN_MS
    ): Boolean {
        if (!notifyUpdates) return false
        if (lastAutoUpdateCheckMs <= 0L) return true
        if (nowMs < lastAutoUpdateCheckMs) return true
        return (nowMs - lastAutoUpdateCheckMs) >= cooldownMs
    }

    fun shouldNotifyVersion(
        remoteVersion: String,
        currentVersion: String,
        lastNotifiedVersion: String?
    ): Boolean {
        if (!UpdateChecker.isNewerVersion(remoteVersion = remoteVersion, currentVersion = currentVersion)) {
            return false
        }
        val normalizedRemote = normalizeVersionKey(remoteVersion) ?: return false
        val normalizedLastNotified = normalizeVersionKey(lastNotifiedVersion)
        return normalizedRemote != normalizedLastNotified
    }
}

/**
 * Abstraction around periodic WorkManager update scheduling so toggle behavior is
 * cleanly unit-testable without requiring a live Android WorkManager process.
 */
interface UpdateScheduleController {
    fun schedulePeriodicCheck()
    fun cancelPeriodicCheck()

    fun syncSchedule(enabled: Boolean) {
        if (enabled) schedulePeriodicCheck() else cancelPeriodicCheck()
    }
}

class WorkManagerUpdateScheduleController(
    private val appContext: Context
) : UpdateScheduleController {

    override fun schedulePeriodicCheck() {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(
                AutoUpdatePolicy.PERIODIC_WORK_INTERVAL_HOURS,
                TimeUnit.HOURS
            )
                .setInitialDelay(
                    AutoUpdatePolicy.PERIODIC_WORK_INTERVAL_HOURS,
                    TimeUnit.HOURS
                )
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
                UpdateCheckWorker.UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }.onFailure { err ->
            AppLog.w(TAG, "Failed to schedule periodic update check", err)
        }
    }

    override fun cancelPeriodicCheck() {
        runCatching {
            WorkManager.getInstance(appContext)
                .cancelUniqueWork(UpdateCheckWorker.UNIQUE_WORK_NAME)
        }.onFailure { err ->
            AppLog.w(TAG, "Failed to cancel periodic update check", err)
        }
    }

    companion object {
        private const val TAG = "SDM_AUTO_UPDATE"
    }
}

/**
 * Dedicated notification channel and safe system notification publisher for app updates.
 */
object UpdateNotificationHelper {

    const val CHANNEL_ID_APP_UPDATES = "sdm_app_updates"
    const val NOTIFICATION_ID_APP_UPDATE = 2001
    const val ACTION_OPEN_APP_UPDATE = "com.sdm.speeddownloadmanager.action.OPEN_APP_UPDATE"
    const val EXTRA_UPDATE_VERSION = "com.sdm.speeddownloadmanager.extra.UPDATE_VERSION"

    private const val TAG = "SDM_UPDATE_NOTIF"

    fun hasNotificationPermission(context: Context): Boolean {
        val postGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        if (!postGranted) return false
        return runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(true)
    }

    fun ensureAppUpdatesChannel(context: Context) {
        val localized = LocaleHelper.wrapContext(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID_APP_UPDATES,
            localized.getString(R.string.notif_channel_updates_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = localized.getString(R.string.notif_channel_updates_desc)
        }
        manager.createNotificationChannel(channel)
    }

    fun showUpdateAvailableNotification(
        context: Context,
        update: UpdateCheckResult.UpdateAvailable
    ): Boolean {
        if (!hasNotificationPermission(context)) {
            AppLog.d(TAG, "Skipping update notification: POST_NOTIFICATIONS denied or disabled")
            return false
        }

        return runCatching {
            val localized = LocaleHelper.wrapContext(context)
            ensureAppUpdatesChannel(context)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_APP_UPDATE
                putExtra(EXTRA_UPDATE_VERSION, update.latestVersion)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID_APP_UPDATE,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID_APP_UPDATES)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(
                    localized.getString(R.string.notif_app_update_title, update.latestVersion)
                )
                .setContentText(
                    localized.getString(R.string.notif_app_update_body, update.latestVersion)
                )
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pendingIntent)
                .build()

            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            manager.notify(NOTIFICATION_ID_APP_UPDATE, notification)
            true
        }.onFailure { err ->
            AppLog.w(TAG, "Failed to post update notification", err)
        }.getOrDefault(false)
    }
}

sealed interface AutoUpdateRunOutcome {
    data object SkippedDisabled : AutoUpdateRunOutcome
    data object SkippedNoPermission : AutoUpdateRunOutcome
    data object SkippedCooldown : AutoUpdateRunOutcome
    data object SkippedInFlight : AutoUpdateRunOutcome
    data object UpToDate : AutoUpdateRunOutcome
    data class AlreadyNotified(val version: String) : AutoUpdateRunOutcome
    data class Notified(val update: UpdateCheckResult.UpdateAvailable) : AutoUpdateRunOutcome
    data class NotificationSuppressed(val update: UpdateCheckResult.UpdateAvailable) : AutoUpdateRunOutcome
    data object FailedOrNotConfigured : AutoUpdateRunOutcome
}

/**
 * Coordinates cooldown gating, single-flight execution, version deduplication, and
 * notification dispatch for both the foreground passive check and [UpdateCheckWorker].
 */
class AutoUpdateCheckCoordinator(
    private val currentVersionProvider: () -> String,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val cooldownMs: Long = AutoUpdatePolicy.FOREGROUND_COOLDOWN_MS,
    private val checkRelease: suspend () -> UpdateCheckResult,
    private val readNotifyUpdates: suspend () -> Boolean,
    private val readLastAutoUpdateCheckMs: suspend () -> Long,
    private val readLastNotifiedVersion: suspend () -> String?,
    private val canPostNotifications: () -> Boolean = { true },
    private val persistCheckTimestamps: suspend (Long) -> Unit,
    private val persistLastNotifiedVersion: suspend (String) -> Unit,
    private val postNotification: (UpdateCheckResult.UpdateAvailable) -> Boolean
) {
    private val inFlight = AtomicBoolean(false)

    suspend fun runCheck(enforceCooldown: Boolean): AutoUpdateRunOutcome {
        if (!readNotifyUpdates()) return AutoUpdateRunOutcome.SkippedDisabled
        if (!canPostNotifications()) return AutoUpdateRunOutcome.SkippedNoPermission

        val nowMs = clockMs()
        if (enforceCooldown) {
            val lastCheckMs = readLastAutoUpdateCheckMs()
            if (!AutoUpdatePolicy.shouldRunPassiveCheck(
                    notifyUpdates = true,
                    lastAutoUpdateCheckMs = lastCheckMs,
                    nowMs = nowMs,
                    cooldownMs = cooldownMs
                )
            ) {
                return AutoUpdateRunOutcome.SkippedCooldown
            }
        }

        if (!inFlight.compareAndSet(false, true)) {
            return AutoUpdateRunOutcome.SkippedInFlight
        }

        return try {
            when (val result = checkRelease()) {
                is UpdateCheckResult.UpToDate -> {
                    persistCheckTimestamps(nowMs)
                    AutoUpdateRunOutcome.UpToDate
                }

                is UpdateCheckResult.UpdateAvailable -> {
                    val lastNotified = readLastNotifiedVersion()
                    if (!AutoUpdatePolicy.shouldNotifyVersion(
                            remoteVersion = result.latestVersion,
                            currentVersion = currentVersionProvider(),
                            lastNotifiedVersion = lastNotified
                        )
                    ) {
                        persistCheckTimestamps(nowMs)
                        AutoUpdateRunOutcome.AlreadyNotified(result.latestVersion)
                    } else if (postNotification(result)) {
                        persistCheckTimestamps(nowMs)
                        persistLastNotifiedVersion(result.latestVersion)
                        AutoUpdateRunOutcome.Notified(result)
                    } else {
                        // Notification could not be posted (e.g., permission denied/revoked
                        // mid-flight). Do NOT lock cooldown or lastNotifiedVersion so the next
                        // foreground resume or permission grant retries cleanly.
                        AutoUpdateRunOutcome.NotificationSuppressed(result)
                    }
                }

                UpdateCheckResult.NotConfigured,
                is UpdateCheckResult.Error -> AutoUpdateRunOutcome.FailedOrNotConfigured
            }
        } finally {
            inFlight.set(false)
        }
    }
}
