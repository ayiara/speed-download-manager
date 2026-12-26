package com.sdm.speeddownloadmanager.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sdm.speeddownloadmanager.MainActivity
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ScheduledDownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private val localizedContext: Context by lazy {
        LocaleHelper.wrapContext(applicationContext)
    }

    private val notificationManager: NotificationManager by lazy {
        applicationContext.getSystemService(NotificationManager::class.java)
    }

    private val latestSnapshots = ConcurrentHashMap<Long, DownloadProgressSnapshot>()
    private val powerLocks: DownloadPowerLocks by lazy {
        DownloadPowerLocks(applicationContext, "SDM_WORKER")
    }

    @Volatile
    private var lastNotificationUpdateMs = 0L

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureNotificationChannels()
        return buildForegroundInfo(
            buildSimpleNotification(localizedContext.getString(R.string.notif_starting_queue))
        )
    }

    override suspend fun doWork(): Result {
        val app = applicationContext as? SpeedDownloadApp ?: return Result.failure()
        val mode = inputData.getString(KEY_MODE) ?: MODE_SCHEDULED_START
        val explicitTaskIds = inputData.getLongArray(KEY_TASK_IDS)?.toSet().orEmpty()

        AppLog.d(TAG, "ScheduledDownloadWorker dipicu (mode=$mode, explicitIds=${explicitTaskIds.size})")

        if (mode == MODE_SCHEDULED_START) {
            app.settingsRepository.setScheduledStartTimeMs(null)
        }

        var dispatchedTaskIds: Set<Long> = emptySet()

        return try {
            app.startupRecoveryJob.join()
            ensureNotificationChannels()

            val settings = app.settingsRepository.readCurrentSettings()
            val monitor = NetworkBatteryMonitor(applicationContext) {}
            val env = monitor.currentSnapshot()

            // Verify runtime environment guards before running downloads
            if (settings.pauseOnLowBattery && env.isLowBatteryUnplugged) {
                AppLog.d(TAG, "ScheduledDownloadWorker ditunda: baterai lemah & tidak mengisi daya")
                scheduleDeferredResume(
                    context = applicationContext,
                    requireWifi = settings.wifiOnly,
                    requireBatteryNotLow = true,
                    taskIds = explicitTaskIds,
                    initialDelayMs = GUARD_RETRY_DELAY_MS
                )
                return Result.success()
            }
            if (settings.wifiOnly && !env.isWifi) {
                AppLog.d(TAG, "ScheduledDownloadWorker ditunda: menunggu Wi-Fi")
                scheduleDeferredResume(
                    context = applicationContext,
                    requireWifi = true,
                    requireBatteryNotLow = settings.pauseOnLowBattery,
                    taskIds = explicitTaskIds,
                    initialDelayMs = GUARD_RETRY_DELAY_MS
                )
                return Result.success()
            }
            if (!env.isConnected) {
                AppLog.d(TAG, "ScheduledDownloadWorker ditunda: menunggu jaringan")
                scheduleDeferredResume(
                    context = applicationContext,
                    requireWifi = settings.wifiOnly,
                    requireBatteryNotLow = settings.pauseOnLowBattery,
                    taskIds = explicitTaskIds,
                    initialDelayMs = GUARD_RETRY_DELAY_MS
                )
                return Result.success()
            }

            val eligibleTasks = resolveEligibleTasks(app, mode, explicitTaskIds)
            if (eligibleTasks.isEmpty()) {
                AppLog.d(TAG, "ScheduledDownloadWorker: tidak ada tugas yang perlu dijalankan")
                return Result.success()
            }
            dispatchedTaskIds = eligibleTasks.map { it.id }.toSet()
            manualCancelAllActive = false
            dispatchedTaskIds.forEach { manuallyCancelledTaskIds.remove(it) }

            // Promote worker to ForegroundInfo(DATA_SYNC) safely instead of calling startForegroundService() illegally
            val promotedToForeground = tryPromoteToForeground(
                buildSimpleNotification(localizedContext.getString(R.string.notif_starting_queue))
            )
            AppLog.d(TAG, "ScheduledDownloadWorker foreground promoted=$promotedToForeground, tasks=${eligibleTasks.size}")

            powerLocks.acquireOrRefresh()

            // Mark eligible tasks QUEUED so UI reflects active queue
            eligibleTasks.forEach { task ->
                if (!DownloadForegroundService.isTaskActive(task.id) &&
                    !activeWorkerJobs.containsKey(task.id) &&
                    task.status != DownloadStatus.COMPLETED
                ) {
                    app.repository.updateTaskStatus(
                        taskId = task.id,
                        status = DownloadStatus.QUEUED,
                        errorMessage = null
                    )
                }
            }

            val maxConcurrent = settings.maxConcurrentDownloads
                .coerceIn(AppSettings.MIN_CONCURRENT, AppSettings.MAX_CONCURRENT)
            val semaphore = Semaphore(maxConcurrent)
            val needsDeferredRetry = ConcurrentHashMap.newKeySet<Long>()

            coroutineScope {
                eligibleTasks.forEach { initialTask ->
                    val taskId = initialTask.id
                    launch(Dispatchers.IO) {
                        semaphore.withPermit {
                            runSingleTaskInWorker(
                                app = app,
                                taskId = taskId,
                                needsDeferredRetry = needsDeferredRetry,
                                powerLocks = powerLocks
                            )
                        }
                    }
                }
            }

            if (needsDeferredRetry.isNotEmpty()) {
                val liveSettings = app.settingsRepository.readCurrentSettings()
                scheduleDeferredResume(
                    context = applicationContext,
                    requireWifi = liveSettings.wifiOnly,
                    requireBatteryNotLow = liveSettings.pauseOnLowBattery,
                    taskIds = needsDeferredRetry,
                    initialDelayMs = GUARD_RETRY_DELAY_MS
                )
            }

            Result.success()
        } catch (e: CancellationException) {
            val cancelledByApp = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP) ||
                manualCancelAllActive
            AppLog.d(
                TAG,
                "ScheduledDownloadWorker dibatalkan oleh WorkManager " +
                    "(cancelledByApp=$cancelledByApp, dispatched=${dispatchedTaskIds.size})"
            )
            withContext(NonCancellable) {
                val candidateIds = (activeWorkerJobs.keys + dispatchedTaskIds).toSet()
                val jobsToJoin = candidateIds.mapNotNull { id -> activeWorkerJobs[id] }
                jobsToJoin.forEach { it.cancel() }
                kotlinx.coroutines.withTimeoutOrNull(CANCEL_JOIN_BUDGET_MS) {
                    jobsToJoin.forEach { job -> runCatching { job.join() } }
                }

                val tasksToReschedule = mutableListOf<Long>()
                candidateIds.forEach { taskId ->
                    val task = app.repository.getTask(taskId)
                    if (task != null && (task.status.isActive || task.status == DownloadStatus.QUEUED)) {
                        val userPausedThis = cancelledByApp || manuallyCancelledTaskIds.contains(taskId)
                        if (!userPausedThis) {
                            tasksToReschedule.add(taskId)
                        }
                        if (task.status.isActive) {
                            app.repository.updateTaskStatus(
                                taskId = taskId,
                                status = DownloadStatus.PAUSED,
                                errorMessage = if (userPausedThis) {
                                    null
                                } else {
                                    localizedContext.getString(R.string.notif_timeout_paused)
                                }
                            )
                        }
                    }
                }
                if (!cancelledByApp && tasksToReschedule.isNotEmpty()) {
                    val liveSettings = app.settingsRepository.readCurrentSettings()
                    scheduleDeferredResume(
                        context = applicationContext,
                        requireWifi = liveSettings.wifiOnly,
                        requireBatteryNotLow = liveSettings.pauseOnLowBattery,
                        taskIds = tasksToReschedule,
                        initialDelayMs = GUARD_RETRY_DELAY_MS
                    )
                    AppLog.d(
                        TAG,
                        "ScheduledDownloadWorker menjadwalkan ulang ${tasksToReschedule.size} tugas setelah batas eksekusi sistem"
                    )
                }
            }
            throw e
        } catch (e: Throwable) {
            AppLog.w(TAG, "ScheduledDownloadWorker gagal menjalankan antrean unduhan", e)
            Result.failure()
        } finally {
            powerLocks.release()
            latestSnapshots.clear()
        }
    }

    private suspend fun resolveEligibleTasks(
        app: SpeedDownloadApp,
        mode: String,
        explicitTaskIds: Set<Long>
    ): List<DownloadTaskEntity> {
        return if (mode == MODE_SCHEDULED_START) {
            app.repository.getTasksByStatuses(
                listOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED, DownloadStatus.FAILED)
            )
        } else {
            val waitingReasons = setOf(
                localizedContext.getString(R.string.notif_waiting_wifi),
                localizedContext.getString(R.string.notif_waiting_network),
                localizedContext.getString(R.string.notif_low_battery),
                localizedContext.getString(R.string.notif_timeout_paused)
            )
            val candidates = app.repository.getTasksByStatuses(
                listOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED)
            )
            candidates.filter { task ->
                task.status == DownloadStatus.QUEUED ||
                    task.id in explicitTaskIds ||
                    (!task.errorMessage.isNullOrBlank() && task.errorMessage in waitingReasons)
            }
        }
    }

    private suspend fun runSingleTaskInWorker(
        app: SpeedDownloadApp,
        taskId: Long,
        needsDeferredRetry: MutableSet<Long>,
        powerLocks: DownloadPowerLocks
    ) {
        val mutex = DownloadForegroundService.taskMutex(taskId)
        val startedJob = mutex.withLock {
            if (DownloadForegroundService.isTaskActive(taskId) || activeWorkerJobs[taskId]?.isActive == true) {
                return@withLock null
            }
            val freshTask = app.repository.getTask(taskId)
            if (freshTask == null ||
                freshTask.status == DownloadStatus.COMPLETED ||
                freshTask.status == DownloadStatus.CANCELLED
            ) {
                return@withLock null
            }

            powerLocks.acquireOrRefresh()
            var jobRef: Job? = null
            val job = app.appScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                val self = jobRef!!
                try {
                    notificationManager.cancel(DownloadForegroundService.statusNotificationId(taskId))
                    latestSnapshots[taskId] = DownloadProgressSnapshot(
                        taskId = taskId,
                        fileName = freshTask.fileName,
                        downloadedBytes = freshTask.downloadedBytes,
                        totalBytes = freshTask.totalBytes,
                        speedBytesPerSec = 0L,
                        etaSeconds = null,
                        activeThreads = freshTask.threadCount,
                        downloadType = freshTask.downloadType,
                        completedSegments = freshTask.completedSegments,
                        totalSegments = freshTask.totalSegments,
                        isMerging = freshTask.status == DownloadStatus.MERGING
                    )
                    updateWorkerNotification(force = true)

                    when (freshTask.downloadType) {
                        DownloadType.HLS -> {
                            app.hlsDownloadEngine.downloadTask(taskId) { snapshot ->
                                val prev = latestSnapshots[taskId]
                                latestSnapshots[taskId] = snapshot
                                val forceUpdate = snapshot.isMerging &&
                                    (prev?.isMerging != true || snapshot.mergeProgressPercent == 100)
                                updateWorkerNotification(force = forceUpdate)
                            }
                        }
                        DownloadType.DASH -> {
                            app.dashDownloadEngine.downloadTask(taskId) { snapshot ->
                                val prev = latestSnapshots[taskId]
                                latestSnapshots[taskId] = snapshot
                                val forceUpdate = snapshot.isMerging &&
                                    (prev?.isMerging != true || snapshot.mergeProgressPercent == 100)
                                updateWorkerNotification(force = forceUpdate)
                            }
                        }
                        DownloadType.REMOTE_ZIP_ENTRY -> {
                            app.remoteZipDownloadEngine.downloadTask(taskId) { snapshot ->
                                latestSnapshots[taskId] = snapshot
                                updateWorkerNotification(force = false)
                            }
                        }
                        DownloadType.PAIRED_STREAM -> {
                            app.pairedStreamTaskEngine.downloadTask(taskId) { snapshot ->
                                val prev = latestSnapshots[taskId]
                                latestSnapshots[taskId] = snapshot
                                val forceUpdate = snapshot.isMerging &&
                                    (prev?.isMerging != true || snapshot.mergeProgressPercent == 100)
                                updateWorkerNotification(force = forceUpdate)
                            }
                        }
                        DownloadType.DIRECT -> {
                            app.downloadEngine.downloadTask(taskId) { snapshot ->
                                latestSnapshots[taskId] = snapshot
                                updateWorkerNotification(force = false)
                            }
                        }
                    }

                    val finishedTask = app.repository.getTask(taskId)
                    if (finishedTask != null && finishedTask.status == DownloadStatus.COMPLETED) {
                        postCompletedNotification(
                            app = app,
                            taskId = finishedTask.id,
                            fileName = finishedTask.fileName,
                            totalBytes = finishedTask.totalBytes
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val liveSettings = app.settingsRepository.readCurrentSettings()
                    val env = NetworkBatteryMonitor(applicationContext) {}.currentSnapshot()
                    val isNetworkDisconnect =
                        e !is NonRetryableDownloadException &&
                            e is IOException &&
                            !env.isConnected &&
                            liveSettings.autoResumeOnNetworkRestore

                    if (isNetworkDisconnect) {
                        withContext(NonCancellable) {
                            needsDeferredRetry.add(taskId)
                            app.repository.updateTaskStatus(
                                taskId = taskId,
                                status = DownloadStatus.PAUSED,
                                errorMessage = localizedContext.getString(R.string.notif_waiting_network)
                            )
                        }
                    } else {
                        val failedTask = app.repository.getTask(taskId)
                        if (failedTask != null && failedTask.status == DownloadStatus.FAILED) {
                            postFailedNotification(
                                app = app,
                                taskId = taskId,
                                fileName = failedTask.fileName,
                                reason = e.message ?: localizedContext.getString(R.string.notif_failed_generic)
                            )
                        }
                    }
                } finally {
                    val removedSelf = activeWorkerJobs.remove(taskId, self)
                    if (removedSelf) {
                        latestSnapshots.remove(taskId)
                    }
                }
            }
            jobRef = job
            activeWorkerJobs[taskId] = job
            job.start()
            job
        }

        if (startedJob != null) {
            try {
                startedJob.join()
            } catch (e: CancellationException) {
                startedJob.cancel()
                withContext(NonCancellable) {
                    kotlinx.coroutines.withTimeoutOrNull(CANCEL_JOIN_BUDGET_MS) {
                        runCatching { startedJob.join() }
                    }
                }
                throw e
            }
        }
    }

    private suspend fun tryPromoteToForeground(notification: Notification): Boolean {
        return try {
            setForeground(buildForegroundInfo(notification))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.w(
                TAG,
                "Tidak dapat mempromosikan ScheduledDownloadWorker ke ForegroundInfo " +
                    "(${e.javaClass.simpleName}: ${e.message}); lanjutkan dengan fallback aman"
            )
            false
        }
    }

    private fun buildForegroundInfo(notification: Notification): ForegroundInfo {
        return ForegroundInfo(
            WORKER_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    private fun updateWorkerNotification(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotificationUpdateMs < NOTIFICATION_THROTTLE_MS) return
        lastNotificationUpdateMs = now

        val snapshot = latestSnapshots.values.minByOrNull { it.taskId } ?: return
        powerLocks.acquireOrRefresh()
        val notification = buildProgressNotification(snapshot, latestSnapshots.size)
        notifySafely(WORKER_NOTIFICATION_ID, notification)
    }

    private fun buildSimpleNotification(text: String): Notification {
        return NotificationCompat.Builder(localizedContext, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(localizedContext.getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(createOpenAppPendingIntent())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun buildProgressNotification(
        snapshot: DownloadProgressSnapshot,
        activeCount: Int
    ): Notification {
        val isHls = snapshot.downloadType == DownloadType.HLS || snapshot.downloadType == DownloadType.DASH
        val isMerging = snapshot.isMerging
        val mergePct = snapshot.mergeProgressPercent?.coerceIn(0, 100)
        val isIndeterminate = when {
            isMerging -> mergePct == null
            isHls -> snapshot.totalSegments <= 0
            else -> snapshot.totalBytes <= 0L
        }
        val percent = when {
            isMerging -> mergePct ?: 0
            isHls && snapshot.totalSegments > 0 ->
                ((snapshot.completedSegments * 100L) / snapshot.totalSegments.toLong())
                    .toInt()
                    .coerceIn(0, 100)
            else -> FormatUtils.calculatePercent(snapshot.downloadedBytes, snapshot.totalBytes)
        }

        val speedText = FormatUtils.formatSpeed(snapshot.speedBytesPerSec)
        val etaText = FormatUtils.formatEta(snapshot.etaSeconds, FormatUtils.resolveLocale(localizedContext))
        val title = if (activeCount > 1) {
            localizedContext.getString(R.string.notif_more_active, snapshot.fileName, activeCount - 1)
        } else {
            snapshot.fileName
        }
        val contentText = when {
            isMerging && mergePct != null -> localizedContext.getString(R.string.card_merging_video_progress, mergePct)
            isMerging -> localizedContext.getString(R.string.card_merging_video)
            isHls && snapshot.totalSegments > 0 ->
                localizedContext.getString(
                    R.string.card_segments_progress,
                    snapshot.completedSegments,
                    snapshot.totalSegments,
                    speedText
                )
            isIndeterminate -> "${FormatUtils.formatBytes(snapshot.downloadedBytes)} • $speedText"
            else -> localizedContext.getString(R.string.notif_eta_remaining, percent, speedText, etaText)
        }

        val pausePendingIntent = createBroadcastActionPendingIntent(
            action = DownloadActionReceiver.ACTION_PAUSE_FROM_NOTIFICATION,
            taskId = snapshot.taskId,
            requestCode = (snapshot.taskId * 10L + 11L).toInt()
        )
        val cancelPendingIntent = createBroadcastActionPendingIntent(
            action = DownloadActionReceiver.ACTION_CANCEL_FROM_NOTIFICATION,
            taskId = snapshot.taskId,
            requestCode = (snapshot.taskId * 10L + 12L).toInt()
        )

        return NotificationCompat.Builder(localizedContext, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(contentText)
            .setProgress(100, percent, isIndeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(createOpenAppPendingIntent())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                android.R.drawable.ic_media_pause,
                localizedContext.getString(R.string.action_pause),
                pausePendingIntent
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                localizedContext.getString(R.string.action_cancel),
                cancelPendingIntent
            )
            .build()
    }

    private fun postCompletedNotification(
        app: SpeedDownloadApp,
        taskId: Long,
        fileName: String,
        totalBytes: Long
    ) {
        val soundEnabled = app.settingsRepository.currentSettings.soundOnComplete
        val channelId = if (soundEnabled) CHANNEL_STATUS_ID else CHANNEL_STATUS_SILENT_ID
        val sizeText = FormatUtils.formatBytes(totalBytes)
        val notification = NotificationCompat.Builder(localizedContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(localizedContext.getString(R.string.notif_completed_title))
            .setContentText(localizedContext.getString(R.string.notif_completed_body, fileName, sizeText))
            .setSilent(!soundEnabled)
            .setAutoCancel(true)
            .setContentIntent(createOpenAppPendingIntent())
            .build()
        notifySafely(DownloadForegroundService.statusNotificationId(taskId), notification)
    }

    private fun postFailedNotification(
        app: SpeedDownloadApp,
        taskId: Long,
        fileName: String,
        reason: String
    ) {
        val soundEnabled = app.settingsRepository.currentSettings.soundOnComplete
        val channelId = if (soundEnabled) CHANNEL_STATUS_ID else CHANNEL_STATUS_SILENT_ID
        val notification = NotificationCompat.Builder(localizedContext, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(localizedContext.getString(R.string.notif_failed_title, fileName))
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setSilent(!soundEnabled)
            .setAutoCancel(true)
            .setContentIntent(createOpenAppPendingIntent())
            .build()
        notifySafely(DownloadForegroundService.statusNotificationId(taskId), notification)
    }

    private fun createOpenAppPendingIntent(): PendingIntent {
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createBroadcastActionPendingIntent(
        action: String,
        taskId: Long,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(applicationContext, DownloadActionReceiver::class.java).apply {
            this.action = action
            putExtra(DownloadForegroundService.EXTRA_TASK_ID, taskId)
        }
        return PendingIntent.getBroadcast(
            applicationContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureNotificationChannels() {
        val progressChannel = NotificationChannel(
            CHANNEL_PROGRESS_ID,
            localizedContext.getString(R.string.notif_channel_progress_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = localizedContext.getString(R.string.notif_channel_progress_desc)
            setShowBadge(false)
        }
        val statusChannel = NotificationChannel(
            CHANNEL_STATUS_ID,
            localizedContext.getString(R.string.notif_channel_status_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = localizedContext.getString(R.string.notif_channel_status_desc)
        }
        val statusSilentChannel = NotificationChannel(
            CHANNEL_STATUS_SILENT_ID,
            localizedContext.getString(R.string.notif_channel_status_silent_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = localizedContext.getString(R.string.notif_channel_status_silent_desc)
            setSound(null, null)
            enableVibration(false)
        }
        notificationManager.createNotificationChannel(progressChannel)
        notificationManager.createNotificationChannel(statusChannel)
        notificationManager.createNotificationChannel(statusSilentChannel)
    }

    private fun notifySafely(notificationId: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        notificationManager.notify(notificationId, notification)
    }

    companion object {
        private const val TAG = "SDM_SCHEDULER"
        const val UNIQUE_WORK_NAME = "sdm_scheduled_download_queue"
        const val DEFERRED_RESUME_WORK_NAME = "sdm_deferred_resume_queue"

        private const val KEY_MODE = "key_mode"
        private const val KEY_TASK_IDS = "key_task_ids"
        private const val MODE_SCHEDULED_START = "SCHEDULED_START"
        private const val MODE_DEFERRED_RESUME = "DEFERRED_RESUME"

        private const val CHANNEL_PROGRESS_ID = "download_progress_channel"
        private const val CHANNEL_STATUS_ID = "download_status_channel"
        private const val CHANNEL_STATUS_SILENT_ID = "download_status_silent_channel"
        private const val WORKER_NOTIFICATION_ID = 1003
        private const val NOTIFICATION_THROTTLE_MS = 500L
        private const val GUARD_RETRY_DELAY_MS = 15_000L
        private const val CANCEL_JOIN_BUDGET_MS = 4_000L

        private val activeWorkerJobs = ConcurrentHashMap<Long, Job>()
        private val manuallyCancelledTaskIds = ConcurrentHashMap.newKeySet<Long>()

        @Volatile
        private var manualCancelAllActive = false

        internal fun clearManualCancel(taskId: Long) {
            manualCancelAllActive = false
            manuallyCancelledTaskIds.remove(taskId)
        }

        internal fun clearManualCancelAll() {
            manualCancelAllActive = false
            manuallyCancelledTaskIds.clear()
        }

        internal fun isTaskActiveInWorker(taskId: Long): Boolean =
            activeWorkerJobs[taskId]?.isActive == true

        internal suspend fun cancelTaskIfRunning(taskId: Long) {
            manuallyCancelledTaskIds.add(taskId)
            val job = activeWorkerJobs.remove(taskId)
            job?.cancel()
            job?.join()
        }

        internal suspend fun cancelAllRunningTasks(): Set<Long> {
            manualCancelAllActive = true
            val entries = activeWorkerJobs.keys.toList().mapNotNull { id ->
                activeWorkerJobs.remove(id)?.let { job ->
                    job.cancel()
                    id to job
                }
            }
            entries.forEach { (_, job) -> job.join() }
            return entries.map { it.first }.toSet()
        }

        fun schedule(
            context: Context,
            hourOfDay: Int,
            minute: Int,
            wifiOnly: Boolean
        ): Long {
            val nowMs = System.currentTimeMillis()
            val targetCal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, hourOfDay.coerceIn(0, 23))
                set(Calendar.MINUTE, minute.coerceIn(0, 59))
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= nowMs) {
                    add(Calendar.DAY_OF_MONTH, 1)
                }
            }

            val targetEpochMs = targetCal.timeInMillis
            val initialDelayMs = (targetEpochMs - nowMs).coerceAtLeast(1_000L)

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(
                    if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .build()

            val inputData = Data.Builder()
                .putString(KEY_MODE, MODE_SCHEDULED_START)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<ScheduledDownloadWorker>()
                .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
                .setConstraints(constraints)
                .setInputData(inputData)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                workRequest
            )

            AppLog.d(
                TAG,
                "Jadwal unduhan dipasang pada $hourOfDay:${minute.toString().padStart(2, '0')} " +
                    "(delay=${initialDelayMs / 1000}d, wifiOnly=$wifiOnly)"
            )
            return targetEpochMs
        }

        fun scheduleDeferredResume(
            context: Context,
            requireWifi: Boolean,
            requireBatteryNotLow: Boolean,
            taskIds: Collection<Long> = emptyList(),
            initialDelayMs: Long = 0L
        ) {
            manualCancelAllActive = false
            taskIds.forEach { manuallyCancelledTaskIds.remove(it) }
            val constraintsBuilder = Constraints.Builder()
                .setRequiredNetworkType(
                    if (requireWifi) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
            if (requireBatteryNotLow) {
                constraintsBuilder.setRequiresBatteryNotLow(true)
            }

            val inputData = Data.Builder()
                .putString(KEY_MODE, MODE_DEFERRED_RESUME)
                .apply {
                    if (taskIds.isNotEmpty()) {
                        putLongArray(KEY_TASK_IDS, taskIds.distinct().toLongArray())
                    }
                }
                .build()

            val requestBuilder = OneTimeWorkRequestBuilder<ScheduledDownloadWorker>()
                .setConstraints(constraintsBuilder.build())
                .setInputData(inputData)
            if (initialDelayMs > 0L) {
                requestBuilder.setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
            }

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                DEFERRED_RESUME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                requestBuilder.build()
            )

            AppLog.d(
                TAG,
                "Deferred resume dijadwalkan via WorkManager " +
                    "(wifi=$requireWifi, batteryNotLow=$requireBatteryNotLow, delayMs=$initialDelayMs, tasks=${taskIds.size})"
            )
        }

        fun cancelDeferredResume(context: Context) {
            manualCancelAllActive = true
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(DEFERRED_RESUME_WORK_NAME)
            AppLog.d(TAG, "Deferred resume WorkManager dibatalkan")
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_WORK_NAME)
            AppLog.d(TAG, "Jadwal unduhan dibatalkan")
        }
    }
}
