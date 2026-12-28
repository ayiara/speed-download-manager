package com.sdm.speeddownloadmanager.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.sdm.speeddownloadmanager.MainActivity
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.DirectPositionalWriter
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
import com.sdm.speeddownloadmanager.engine.DownloadQueueCoordinator
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.extractor.TikTokMediaCandidate
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpStreamFallbackExhaustedException
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Strict lock hierarchy: dispatchMutex -> taskMutex(id) -> queueMutex
    private val dispatchMutex = Mutex()
    private val queueMutex = Mutex()
    private val latestSnapshots = ConcurrentHashMap<Long, DownloadProgressSnapshot>()
    private val waitingForWifiTaskIds = ConcurrentHashMap.newKeySet<Long>()
    private val waitingForNetworkTaskIds = ConcurrentHashMap.newKeySet<Long>()
    private val pausedForLowBatteryTaskIds = ConcurrentHashMap.newKeySet<Long>()

    /**
     * Tasks whose signed extractor CDN URL (TikTok, YouTube, ...) was just re-resolved and that
     * should be re-run right away, so an expired link never surfaces as a user-facing error.
     */
    private val refreshRetryTaskIds = ConcurrentHashMap.newKeySet<Long>()

    /**
     * Guards against re-resolving the same task more than once per service lifetime, so a
     * genuinely forbidden link can never bounce between FAILED and QUEUED forever.
     */
    private val refreshAttemptedTaskIds = ConcurrentHashMap.newKeySet<Long>()
    private val pendingControlOps = AtomicInteger(0)

    private lateinit var networkBatteryMonitor: NetworkBatteryMonitor
    private lateinit var powerLocks: DownloadPowerLocks

    @Volatile
    private var isInForeground = false

    @Volatile
    private var isTimedOut = false

    @Volatile
    private var lastNotificationUpdateMs = 0L

    @Volatile
    private var lastSettingsSnapshot: AppSettings = AppSettings()

    private val app: SpeedDownloadApp
        get() = application as SpeedDownloadApp

    private val notificationManager: NotificationManager by lazy {
        getSystemService(NotificationManager::class.java)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        isTimedOut = false
        createNotificationChannels()
        powerLocks = DownloadPowerLocks(applicationContext, "SDM_FGS")
        lastSettingsSnapshot = app.settingsRepository.currentSettings

        networkBatteryMonitor = NetworkBatteryMonitor(applicationContext) { snapshot ->
            serviceScope.launch {
                handleEnvironmentStateChange(snapshot)
            }
        }
        networkBatteryMonitor.start()

        serviceScope.launch {
            val loaded = app.settingsRepository.readCurrentSettings()
            lastSettingsSnapshot = loaded
            app.settingsRepository.settingsFlow
                .drop(1)
                .collect { newSettings ->
                    val previous = lastSettingsSnapshot
                    lastSettingsSnapshot = newSettings
                    handleSettingsChanged(previous, newSettings)
                }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        val taskId = intent.getLongExtra(EXTRA_TASK_ID, INVALID_TASK_ID)

        when (action) {
            ACTION_START_OR_RESUME -> {
                // Always satisfy Android's startForegroundService() contract even if isTimedOut or invalid ID
                val startedForeground = ensureForegroundStarted(getString(R.string.notif_preparing))
                if (isTimedOut || taskId == INVALID_TASK_ID) {
                    if (isTimedOut && taskId != INVALID_TASK_ID) {
                        handleForegroundStartDenied(
                            fallbackTaskIds = setOf(taskId),
                            includeAllResumable = false
                        )
                    } else if (activeJobs.isEmpty() && pendingControlOps.get() == 0) {
                        stopForegroundAndSelf()
                    }
                } else if (startedForeground) {
                    enqueueOrStartTask(taskId)
                } else {
                    handleForegroundStartDenied(
                        fallbackTaskIds = setOf(taskId),
                        includeAllResumable = false
                    )
                }
            }
            ACTION_START_ALL -> {
                val startedForeground = ensureForegroundStarted(getString(R.string.notif_starting_queue))
                if (isTimedOut || !startedForeground) {
                    handleForegroundStartDenied(
                        fallbackTaskIds = emptySet(),
                        includeAllResumable = true
                    )
                } else {
                    startAllTasks()
                }
            }
            ACTION_DISPATCH_QUEUE -> {
                val startedForeground = ensureForegroundStarted(getString(R.string.notif_starting_queue))
                if (isTimedOut || !startedForeground) {
                    handleForegroundStartDenied(
                        fallbackTaskIds = emptySet(),
                        includeAllResumable = true
                    )
                } else {
                    dispatchQueuedTasksFromCommand()
                }
            }
            ACTION_PAUSE -> {
                if (taskId != INVALID_TASK_ID) {
                    pauseTask(taskId)
                }
            }
            ACTION_CANCEL -> {
                if (taskId != INVALID_TASK_ID) {
                    cancelTask(taskId)
                }
            }
            ACTION_DELETE -> {
                if (taskId != INVALID_TASK_ID) {
                    deleteTask(taskId)
                }
            }
            ACTION_PAUSE_ALL -> {
                pauseAllTasks()
            }
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        AppLog.w(
            DEBUG_TAG,
            "DownloadForegroundService onTimeout dipicu oleh sistem (startId=$startId, fgsType=$fgsType); " +
                "menjeda semua job aktif dan mendelegasikan resume ke WorkManager"
        )
        isTimedOut = true
        if (::powerLocks.isInitialized) {
            powerLocks.release()
        }

        val waitingSnapshot = (waitingForWifiTaskIds + waitingForNetworkTaskIds + pausedForLowBatteryTaskIds).toSet()
        waitingForWifiTaskIds.clear()
        waitingForNetworkTaskIds.clear()
        pausedForLowBatteryTaskIds.clear()

        val activeEntries = activeJobs.keys.toList().mapNotNull { id ->
            val job = activeJobs.remove(id)
            latestSnapshots.remove(id)
            job?.cancel()
            if (job != null) id to job else null
        }

        val appRef = app
        val appContext = applicationContext
        val timeoutNotice = getString(R.string.notif_timeout_paused)

        // Persist PAUSED status and enqueue lightweight WorkManager resume on appScope so onDestroy() never cuts it short
        appRef.appScope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                val settings = appRef.settingsRepository.readCurrentSettings()
                withTimeoutOrNull(TIMEOUT_JOIN_BUDGET_MS) {
                    activeEntries.forEach { (_, job) ->
                        runCatching { job.join() }
                    }
                }
                evictIdleSockets("onTimeout")

                val queuedTasks = appRef.repository.getTasksByStatuses(
                    listOf(DownloadStatus.DOWNLOADING, DownloadStatus.MERGING, DownloadStatus.QUEUED)
                )
                val idsToPause = (activeEntries.map { it.first } + queuedTasks.map { it.id } + waitingSnapshot).toSet()

                val resumableIds = mutableListOf<Long>()
                for (id in idsToPause) {
                    taskMutex(id).withLock {
                        val task = appRef.repository.getTask(id)
                        if (task != null && task.status != DownloadStatus.COMPLETED && task.status != DownloadStatus.CANCELLED) {
                            appRef.repository.updateTaskStatus(
                                taskId = id,
                                status = DownloadStatus.PAUSED,
                                errorMessage = timeoutNotice
                            )
                            resumableIds.add(id)
                        }
                    }
                }

                if (resumableIds.isNotEmpty()) {
                    ScheduledDownloadWorker.scheduleDeferredResume(
                        context = appContext,
                        requireWifi = settings.wifiOnly,
                        requireBatteryNotLow = settings.pauseOnLowBattery,
                        taskIds = resumableIds,
                        initialDelayMs = TIMEOUT_RESUME_DELAY_MS
                    )
                }
            }
        }

        // Release FGS promptly as required by Android 15+ onTimeout contract
        stopForegroundAndSelf()
    }

    private fun enqueueOrStartTask(taskId: Long) {
        pendingControlOps.incrementAndGet()
        serviceScope.launch {
            try {
                app.startupRecoveryJob.join()
                if (isTimedOut) return@launch

                taskMutex(taskId).withLock {
                    if (isTimedOut) return@withLock
                    val task = app.repository.getTask(taskId)
                    if (task == null || task.status == DownloadStatus.COMPLETED) {
                        return@withLock
                    }

                    // If WorkManager is already executing this task, skip duplicate launch
                    if (ScheduledDownloadWorker.isTaskActiveInWorker(taskId)) {
                        return@withLock
                    }

                    // Manual user request clears any previous guard state for this task
                    removeTaskFromWaitSets(taskId)
                    notificationManager.cancel(statusNotificationId(taskId))

                    val settings = app.settingsRepository.readCurrentSettings()
                    val env = networkBatteryMonitor.currentSnapshot()

                    if (settings.pauseOnLowBattery && env.isLowBatteryUnplugged) {
                        app.repository.updateTaskStatus(
                            taskId = taskId,
                            status = DownloadStatus.PAUSED,
                            errorMessage = getString(R.string.notif_low_battery)
                        )
                        pausedForLowBatteryTaskIds.add(taskId)
                        postLowBatteryNotification()
                        return@withLock
                    }

                    if (settings.wifiOnly && !env.isWifi) {
                        app.repository.updateTaskStatus(
                            taskId = taskId,
                            status = DownloadStatus.PAUSED,
                            errorMessage = getString(R.string.notif_waiting_wifi)
                        )
                        waitingForWifiTaskIds.add(taskId)
                        return@withLock
                    }

                    if (!env.isConnected && settings.autoResumeOnNetworkRestore) {
                        app.repository.updateTaskStatus(
                            taskId = taskId,
                            status = DownloadStatus.PAUSED,
                            errorMessage = getString(R.string.notif_waiting_network)
                        )
                        waitingForNetworkTaskIds.add(taskId)
                        return@withLock
                    }

                    queueMutex.withLock {
                        if (activeJobs[taskId]?.isActive == true) return@withLock

                        val maxConcurrent = settings.maxConcurrentDownloads
                            .coerceIn(AppSettings.MIN_CONCURRENT, AppSettings.MAX_CONCURRENT)

                        if (activeJobs.size < maxConcurrent) {
                            launchTaskLocked(task)
                        } else {
                            app.repository.updateTaskStatus(
                                taskId = taskId,
                                status = DownloadStatus.QUEUED,
                                errorMessage = null
                            )
                            AppLog.d(
                                DEBUG_TAG,
                                "Slot penuh (${activeJobs.size}/$maxConcurrent), task #$taskId tetap QUEUED"
                            )
                        }
                    }
                }

                if (activeJobs.isNotEmpty()) {
                    updateForegroundNotification(force = true)
                }
            } finally {
                val remainingOps = pendingControlOps.decrementAndGet()
                if (remainingOps == 0) {
                    maybeStopServiceIfIdle()
                }
            }
        }
    }

    private fun startAllTasks() {
        pendingControlOps.incrementAndGet()
        serviceScope.launch {
            try {
                app.startupRecoveryJob.join()
                if (isTimedOut) return@launch

                val candidateTasks = app.repository.getTasksByStatuses(
                    listOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED, DownloadStatus.FAILED)
                )
                if (candidateTasks.isEmpty()) {
                    if (activeJobs.isEmpty()) {
                        AppLog.d(DEBUG_TAG, "ACTION_START_ALL: tidak ada tugas QUEUED/PAUSED/FAILED")
                    }
                    return@launch
                }

                val settings = app.settingsRepository.readCurrentSettings()
                val env = networkBatteryMonitor.currentSnapshot()

                if (settings.pauseOnLowBattery && env.isLowBatteryUnplugged) {
                    candidateTasks.forEach { task ->
                        taskMutex(task.id).withLock {
                            if (activeJobs[task.id]?.isActive != true) {
                                removeTaskFromWaitSets(task.id)
                                pausedForLowBatteryTaskIds.add(task.id)
                                app.repository.updateTaskStatus(
                                    taskId = task.id,
                                    status = DownloadStatus.PAUSED,
                                    errorMessage = getString(R.string.notif_low_battery)
                                )
                            }
                        }
                    }
                    postLowBatteryNotification()
                    return@launch
                }

                if (settings.wifiOnly && !env.isWifi) {
                    candidateTasks.forEach { task ->
                        taskMutex(task.id).withLock {
                            if (activeJobs[task.id]?.isActive != true) {
                                removeTaskFromWaitSets(task.id)
                                waitingForWifiTaskIds.add(task.id)
                                app.repository.updateTaskStatus(
                                    taskId = task.id,
                                    status = DownloadStatus.PAUSED,
                                    errorMessage = getString(R.string.notif_waiting_wifi)
                                )
                            }
                        }
                    }
                    return@launch
                }

                if (!env.isConnected && settings.autoResumeOnNetworkRestore) {
                    candidateTasks.forEach { task ->
                        taskMutex(task.id).withLock {
                            if (activeJobs[task.id]?.isActive != true) {
                                removeTaskFromWaitSets(task.id)
                                waitingForNetworkTaskIds.add(task.id)
                                app.repository.updateTaskStatus(
                                    taskId = task.id,
                                    status = DownloadStatus.PAUSED,
                                    errorMessage = getString(R.string.notif_waiting_network)
                                )
                            }
                        }
                    }
                    return@launch
                }

                candidateTasks.forEach { task ->
                    taskMutex(task.id).withLock {
                        if (activeJobs[task.id]?.isActive != true &&
                            !ScheduledDownloadWorker.isTaskActiveInWorker(task.id)
                        ) {
                            removeTaskFromWaitSets(task.id)
                            notificationManager.cancel(statusNotificationId(task.id))
                            if (task.status != DownloadStatus.QUEUED || task.errorMessage != null) {
                                app.repository.updateTaskStatus(
                                    taskId = task.id,
                                    status = DownloadStatus.QUEUED,
                                    errorMessage = null
                                )
                            }
                        }
                    }
                }

                dispatchNextQueuedTasks()
            } finally {
                val remainingOps = pendingControlOps.decrementAndGet()
                if (remainingOps == 0) {
                    maybeStopServiceIfIdle()
                }
            }
        }
    }

    private fun dispatchQueuedTasksFromCommand() {
        pendingControlOps.incrementAndGet()
        serviceScope.launch {
            try {
                app.startupRecoveryJob.join()
                if (isTimedOut) return@launch
                dispatchNextQueuedTasks()
            } finally {
                val remainingOps = pendingControlOps.decrementAndGet()
                if (remainingOps == 0) {
                    maybeStopServiceIfIdle()
                }
            }
        }
    }

    private suspend fun dispatchNextQueuedTasks() = dispatchMutex.withLock {
        if (isTimedOut) return@withLock
        val settings = app.settingsRepository.readCurrentSettings()
        val env = networkBatteryMonitor.currentSnapshot()

        if (settings.pauseOnLowBattery && env.isLowBatteryUnplugged) {
            val queued = app.repository.getTasksByStatuses(listOf(DownloadStatus.QUEUED))
            queued.forEach { task ->
                taskMutex(task.id).withLock {
                    if (activeJobs[task.id]?.isActive != true) {
                        pausedForLowBatteryTaskIds.add(task.id)
                        app.repository.updateTaskStatus(
                            taskId = task.id,
                            status = DownloadStatus.PAUSED,
                            errorMessage = getString(R.string.notif_low_battery)
                        )
                    }
                }
            }
            return@withLock
        }
        if (settings.wifiOnly && !env.isWifi) {
            val queued = app.repository.getTasksByStatuses(listOf(DownloadStatus.QUEUED))
            queued.forEach { task ->
                taskMutex(task.id).withLock {
                    if (activeJobs[task.id]?.isActive != true) {
                        waitingForWifiTaskIds.add(task.id)
                        app.repository.updateTaskStatus(
                            taskId = task.id,
                            status = DownloadStatus.PAUSED,
                            errorMessage = getString(R.string.notif_waiting_wifi)
                        )
                    }
                }
            }
            return@withLock
        }
        if (!env.isConnected && settings.autoResumeOnNetworkRestore) {
            val queued = app.repository.getTasksByStatuses(listOf(DownloadStatus.QUEUED))
            queued.forEach { task ->
                taskMutex(task.id).withLock {
                    if (activeJobs[task.id]?.isActive != true) {
                        waitingForNetworkTaskIds.add(task.id)
                        app.repository.updateTaskStatus(
                            taskId = task.id,
                            status = DownloadStatus.PAUSED,
                            errorMessage = getString(R.string.notif_waiting_network)
                        )
                    }
                }
            }
            return@withLock
        }

        val maxConcurrent = settings.maxConcurrentDownloads
            .coerceIn(AppSettings.MIN_CONCURRENT, AppSettings.MAX_CONCURRENT)
        val queuedInFifo = app.repository.getTasksByStatuses(listOf(DownloadStatus.QUEUED))
            .filter { !ScheduledDownloadWorker.isTaskActiveInWorker(it.id) }
        val activeSnapshot = activeJobs.entries
            .filter { it.value.isActive }
            .map { it.key }
            .toSet()
        val candidateIdsToPromote = DownloadQueueCoordinator.selectTasksToPromote(
            activeTaskIds = activeSnapshot,
            queuedTaskIdsInFifoOrder = queuedInFifo.map { it.id },
            maxConcurrentDownloads = maxConcurrent
        )

        for (candidateId in candidateIdsToPromote) {
            if (isTimedOut) break
            var reachedLimit = false
            // Strict lock hierarchy: dispatchMutex -> taskMutex(id) -> queueMutex
            taskMutex(candidateId).withLock {
                if (isTimedOut) return@withLock
                val fresh = app.repository.getTask(candidateId)
                if (fresh == null || fresh.status != DownloadStatus.QUEUED) return@withLock
                if (ScheduledDownloadWorker.isTaskActiveInWorker(fresh.id)) return@withLock

                queueMutex.withLock {
                    if (activeJobs.size >= maxConcurrent) {
                        reachedLimit = true
                        return@withLock
                    }
                    if (activeJobs[fresh.id]?.isActive == true) return@withLock
                    if (!ensureForegroundStarted(getString(R.string.notif_starting_next))) {
                        reachedLimit = true
                        handleForegroundStartDenied(
                            fallbackTaskIds = setOf(fresh.id),
                            includeAllResumable = false
                        )
                        return@withLock
                    }
                    removeTaskFromWaitSets(fresh.id)
                    notificationManager.cancel(statusNotificationId(fresh.id))
                    launchTaskLocked(fresh)
                }
            }
            if (reachedLimit) break
        }

        if (activeJobs.isNotEmpty()) {
            updateForegroundNotification(force = true)
        }
    }

    /**
     * Caller MUST hold both [taskMutex] for [task.id] and [queueMutex].
     */
    private fun launchTaskLocked(task: DownloadTaskEntity) {
        val taskId = task.id
        if (activeJobs[taskId]?.isActive == true || isTimedOut) return

        var jobRef: Job? = null
        val job = serviceScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = jobRef!!
            var shouldDispatchNext = true
            var keepAliveForRefreshRetry = false
            try {
                app.startupRecoveryJob.join()
                val freshTask = app.repository.getTask(taskId)
                if (freshTask == null || freshTask.status == DownloadStatus.COMPLETED) {
                    return@launch
                }

                if (::powerLocks.isInitialized) {
                    powerLocks.acquireOrRefresh()
                }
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
                updateForegroundNotification(force = true)

                if ((!freshTask.sourcePageUrl.isNullOrBlank() && YtDlpExtractor.isTikTokHost(freshTask.sourcePageUrl)) ||
                    TikTokMediaCandidate.isTikTokHost(freshTask.url)
                ) {
                    val engineName = when (freshTask.downloadType) {
                        DownloadType.PAIRED_STREAM -> "PairedStreamTaskEngine"
                        DownloadType.DIRECT -> "MultiThreadDownloadEngine"
                        else -> freshTask.downloadType.name
                    }
                    YtDlpExtractor.logTikTokDebug(
                        "DownloadForegroundService.launchTaskLocked: task#$taskId type=${freshTask.downloadType} " +
                            "engine=$engineName sourceHost=${YtDlpExtractor.hostOf(freshTask.sourcePageUrl.orEmpty())} " +
                            "urlHost=${YtDlpExtractor.hostOf(freshTask.url)} hasCookie=${!freshTask.cookie.isNullOrBlank()}"
                    )
                }

                when (freshTask.downloadType) {
                    DownloadType.HLS -> {
                        app.hlsDownloadEngine.downloadTask(taskId) { snapshot ->
                            val prev = latestSnapshots[taskId]
                            latestSnapshots[taskId] = snapshot
                            val forceUpdate = snapshot.isMerging &&
                                (prev?.isMerging != true || snapshot.mergeProgressPercent == 100)
                            updateForegroundNotification(force = forceUpdate)
                        }
                    }
                    DownloadType.DASH -> {
                        app.dashDownloadEngine.downloadTask(taskId) { snapshot ->
                            val prev = latestSnapshots[taskId]
                            latestSnapshots[taskId] = snapshot
                            val forceUpdate = snapshot.isMerging &&
                                (prev?.isMerging != true || snapshot.mergeProgressPercent == 100)
                            updateForegroundNotification(force = forceUpdate)
                        }
                    }
                    DownloadType.REMOTE_ZIP_ENTRY -> {
                        app.remoteZipDownloadEngine.downloadTask(taskId) { snapshot ->
                            latestSnapshots[taskId] = snapshot
                            updateForegroundNotification(force = false)
                        }
                    }
                    DownloadType.PAIRED_STREAM -> {
                        app.pairedStreamTaskEngine.downloadTask(taskId) { snapshot ->
                            val prev = latestSnapshots[taskId]
                            latestSnapshots[taskId] = snapshot
                            val forceUpdate = snapshot.isMerging &&
                                (prev?.isMerging != true || snapshot.mergeProgressPercent == 100)
                            updateForegroundNotification(force = forceUpdate)
                        }
                    }
                    DownloadType.DIRECT -> {
                        app.downloadEngine.downloadTask(taskId) { snapshot ->
                            latestSnapshots[taskId] = snapshot
                            updateForegroundNotification(force = false)
                        }
                    }
                }

                val finishedTask = app.repository.getTask(taskId)
                if (finishedTask != null && finishedTask.status == DownloadStatus.COMPLETED) {
                    postCompletedNotification(
                        finishedTask.id,
                        finishedTask.fileName,
                        finishedTask.totalBytes
                    )
                }
            } catch (e: CancellationException) {
                // Status updated cleanly by pauseTask / cancelTask / deleteTask / guard pause / onTimeout
                shouldDispatchNext = false
                throw e
            } catch (e: Throwable) {
                val settings = app.settingsRepository.readCurrentSettings()
                val env = networkBatteryMonitor.currentSnapshot()
                val isNetworkDisconnectFailure =
                    e !is NonRetryableDownloadException &&
                        e is IOException &&
                        !env.isConnected &&
                        settings.autoResumeOnNetworkRestore

                if (isNetworkDisconnectFailure) {
                    withContext(NonCancellable) {
                        waitingForNetworkTaskIds.add(taskId)
                        app.repository.updateTaskStatus(
                            taskId = taskId,
                            status = DownloadStatus.PAUSED,
                            errorMessage = getString(R.string.notif_waiting_network)
                        )
                    }
                    shouldDispatchNext = false
                } else if (tryAutoRefreshExpiredExtractorLink(taskId, e)) {
                    // The signed CDN URL from yt-dlp had expired (e.g. TikTok HTTP 403).
                    // A fresh URL was swapped in, so re-run this task right away instead of
                    // surfacing "Download link expired" and asking the user to refresh manually.
                    shouldDispatchNext = false
                    refreshRetryTaskIds.add(taskId)
                } else {
                    val failedTask = app.repository.getTask(taskId)
                    if (failedTask != null && failedTask.status == DownloadStatus.FAILED) {
                        postFailedNotification(
                            taskId,
                            failedTask.fileName,
                            e.message ?: getString(R.string.notif_failed_generic)
                        )
                    }
                }
            } finally {
                // Atomic key+value removal prevents a finishing old job from wiping out a newly resumed job
                val removedSelf = activeJobs.remove(taskId, currentJob)
                if (removedSelf) {
                    latestSnapshots.remove(taskId)
                }
                withContext(NonCancellable) {
                    val needsRefreshRetry = refreshRetryTaskIds.remove(taskId)
                    if (needsRefreshRetry && !isTimedOut) {
                        // The expired link was re-resolved by tryAutoRefreshExpiredExtractorLink;
                        // re-run the task with the freshly signed URL. This is done in-process
                        // (not via startOrResume) so the service cannot finish shutting itself
                        // down as "idle" in the gap between the two dispatches.
                        val refreshed = app.repository.getTask(taskId)
                        if (refreshed != null && refreshed.status != DownloadStatus.COMPLETED) {
                            app.repository.updateTaskStatus(
                                taskId = taskId,
                                status = DownloadStatus.QUEUED,
                                errorMessage = null
                            )
                            keepAliveForRefreshRetry = true
                            dispatchNextQueuedTasks()
                        }
                    }
                    if (shouldDispatchNext && !isTimedOut) {
                        dispatchNextQueuedTasks()
                    }
                    if (activeJobs.isNotEmpty()) {
                        updateForegroundNotification(force = true)
                    } else if (!isTimedOut && !keepAliveForRefreshRetry) {
                        maybeStopServiceIfIdle()
                    }
                }
            }
        }

        jobRef = job
        activeJobs[taskId] = job
        job.start()
    }

    private fun pauseTask(taskId: Long) {
        pendingControlOps.incrementAndGet()
        serviceScope.launch {
            try {
                withContext(NonCancellable) {
                    taskMutex(taskId).withLock {
                        removeTaskFromWaitSets(taskId)
                        val removedJob = activeJobs.remove(taskId)
                        latestSnapshots.remove(taskId)
                        removedJob?.cancel()
                        removedJob?.join()
                        ScheduledDownloadWorker.cancelTaskIfRunning(taskId)

                        if (activeJobs.isEmpty()) {
                            evictIdleSockets("pauseTask(#$taskId)")
                        }
                        app.startupRecoveryJob.join()
                        val task = app.repository.getTask(taskId)
                        if (task != null && task.status != DownloadStatus.COMPLETED) {
                            app.repository.updateTaskStatus(
                                taskId = taskId,
                                status = DownloadStatus.PAUSED,
                                errorMessage = null
                            )
                            val percent = calculateTaskPercent(
                                downloadType = task.downloadType,
                                downloadedBytes = task.downloadedBytes,
                                totalBytes = task.totalBytes,
                                completedSegments = task.completedSegments,
                                totalSegments = task.totalSegments
                            )
                            postPausedNotification(taskId, task.fileName, percent)
                        }
                    }
                    if (!isTimedOut) {
                        dispatchNextQueuedTasks()
                    }
                }
            } finally {
                val remainingOps = pendingControlOps.decrementAndGet()
                if (activeJobs.isNotEmpty()) {
                    updateForegroundNotification(force = true)
                } else if (remainingOps == 0) {
                    maybeStopServiceIfIdle()
                }
            }
        }
    }

    private fun cancelTask(taskId: Long) {
        pendingControlOps.incrementAndGet()
        serviceScope.launch {
            try {
                withContext(NonCancellable) {
                    taskMutex(taskId).withLock {
                        removeTaskFromWaitSets(taskId)
                        val removedJob = activeJobs.remove(taskId)
                        latestSnapshots.remove(taskId)
                        removedJob?.cancel()
                        notificationManager.cancel(statusNotificationId(taskId))
                        removedJob?.join()
                        ScheduledDownloadWorker.cancelTaskIfRunning(taskId)

                        if (activeJobs.isEmpty()) {
                            evictIdleSockets("cancelTask(#$taskId)")
                        }
                        app.startupRecoveryJob.join()
                        val task = app.repository.getTask(taskId)
                        if (task != null && task.status != DownloadStatus.COMPLETED) {
                            cleanupTempArtifacts(app, taskId, task.tempFilePath)
                            if (task.downloadType == DownloadType.HLS || task.downloadType == DownloadType.DASH) {
                                app.repository.replaceHlsSegments(taskId, emptyList())
                                app.repository.updateTaskHlsProgress(taskId, 0, 0, 0L)
                            } else {
                                app.repository.replaceChunks(taskId, emptyList())
                                app.repository.updateTaskProgress(taskId, 0L)
                            }
                            app.repository.updateTaskStatus(
                                taskId = taskId,
                                status = DownloadStatus.CANCELLED,
                                errorMessage = null
                            )
                        }
                    }
                    if (!isTimedOut) {
                        dispatchNextQueuedTasks()
                    }
                }
            } finally {
                val remainingOps = pendingControlOps.decrementAndGet()
                if (activeJobs.isNotEmpty()) {
                    updateForegroundNotification(force = true)
                } else if (remainingOps == 0) {
                    maybeStopServiceIfIdle()
                }
            }
        }
    }

    private fun deleteTask(taskId: Long) {
        pendingControlOps.incrementAndGet()
        serviceScope.launch {
            try {
                withContext(NonCancellable) {
                    taskMutex(taskId).withLock {
                        removeTaskFromWaitSets(taskId)
                        val removedJob = activeJobs.remove(taskId)
                        latestSnapshots.remove(taskId)
                        removedJob?.cancel()
                        notificationManager.cancel(statusNotificationId(taskId))
                        removedJob?.join()
                        ScheduledDownloadWorker.cancelTaskIfRunning(taskId)

                        if (activeJobs.isEmpty()) {
                            evictIdleSockets("deleteTask(#$taskId)")
                        }
                        app.startupRecoveryJob.join()
                        val task = app.repository.getTask(taskId)
                        cleanupTempArtifacts(app, taskId, task?.tempFilePath)
                        app.repository.deleteTask(taskId)
                        notificationManager.cancel(statusNotificationId(taskId))
                    }
                    if (!isTimedOut) {
                        dispatchNextQueuedTasks()
                    }
                }
            } finally {
                val remainingOps = pendingControlOps.decrementAndGet()
                if (activeJobs.isNotEmpty()) {
                    updateForegroundNotification(force = true)
                } else if (remainingOps == 0) {
                    maybeStopServiceIfIdle()
                }
            }
        }
    }

    private fun pauseAllTasks() {
        pendingControlOps.incrementAndGet()
        serviceScope.launch {
            try {
                withContext(NonCancellable) {
                    ScheduledDownloadWorker.cancelDeferredResume(applicationContext)
                    val workerIds = ScheduledDownloadWorker.cancelAllRunningTasks()

                    val waitingIds = (waitingForWifiTaskIds + waitingForNetworkTaskIds + pausedForLowBatteryTaskIds).toSet()
                    waitingForWifiTaskIds.clear()
                    waitingForNetworkTaskIds.clear()
                    pausedForLowBatteryTaskIds.clear()

                    app.startupRecoveryJob.join()
                    val queuedTasks = app.repository.getTasksByStatuses(listOf(DownloadStatus.QUEUED))
                    val activeIds = activeJobs.keys.toSet()
                    val allIdsToPause = (activeIds + workerIds + queuedTasks.map { it.id } + waitingIds).sorted()

                    for (id in allIdsToPause) {
                        taskMutex(id).withLock {
                            val job = activeJobs.remove(id)
                            latestSnapshots.remove(id)
                            job?.cancel()
                            job?.join()

                            val task = app.repository.getTask(id)
                            if (task != null && task.status != DownloadStatus.COMPLETED) {
                                app.repository.updateTaskStatus(
                                    taskId = id,
                                    status = DownloadStatus.PAUSED,
                                    errorMessage = null
                                )
                                if (job != null || id in workerIds) {
                                    val percent = calculateTaskPercent(
                                        downloadType = task.downloadType,
                                        downloadedBytes = task.downloadedBytes,
                                        totalBytes = task.totalBytes,
                                        completedSegments = task.completedSegments,
                                        totalSegments = task.totalSegments
                                    )
                                    postPausedNotification(id, task.fileName, percent)
                                }
                            }
                        }
                    }

                    if (activeJobs.isEmpty()) {
                        evictIdleSockets("pauseAllTasks")
                    }
                }
            } finally {
                val remainingOps = pendingControlOps.decrementAndGet()
                if (activeJobs.isNotEmpty()) {
                    updateForegroundNotification(force = true)
                } else if (remainingOps == 0) {
                    maybeStopServiceIfIdle()
                }
            }
        }
    }

    // =========================================================================
    // Environment Guards (Wi-Fi Only, Auto-Resume on Network Restore, Low Battery)
    // =========================================================================

    private suspend fun handleEnvironmentStateChange(snapshot: NetworkBatterySnapshot) {
        if (isTimedOut) return
        val settings = app.settingsRepository.currentSettings

        // 1. Low battery guard
        if (settings.pauseOnLowBattery && snapshot.isLowBatteryUnplugged) {
            if (activeJobs.isNotEmpty()) {
                suspendActiveAndQueuedTasks(
                    reasonMessage = getString(R.string.notif_low_battery),
                    targetWaitSet = pausedForLowBatteryTaskIds,
                    postBatteryNotice = true
                )
            }
            return
        } else if (pausedForLowBatteryTaskIds.isNotEmpty() && !snapshot.isLowBatteryUnplugged) {
            val toResume = pausedForLowBatteryTaskIds.toList()
            pausedForLowBatteryTaskIds.clear()
            resumeTaskIdsWithGuards(toResume)
        }

        // 2. Wi-Fi only guard
        if (settings.wifiOnly && !snapshot.isWifi) {
            if (activeJobs.isNotEmpty()) {
                suspendActiveAndQueuedTasks(
                    reasonMessage = getString(R.string.notif_waiting_wifi),
                    targetWaitSet = waitingForWifiTaskIds,
                    postBatteryNotice = false
                )
            }
            return
        } else if (snapshot.isWifi && waitingForWifiTaskIds.isNotEmpty()) {
            val toResume = waitingForWifiTaskIds.toList()
            waitingForWifiTaskIds.clear()
            resumeTaskIdsWithGuards(toResume)
        }

        // 3. Auto-resume on network restore
        if (!snapshot.isConnected) {
            if (settings.autoResumeOnNetworkRestore && activeJobs.isNotEmpty()) {
                suspendActiveAndQueuedTasks(
                    reasonMessage = getString(R.string.notif_waiting_network),
                    targetWaitSet = waitingForNetworkTaskIds,
                    postBatteryNotice = false
                )
            }
        } else if (settings.autoResumeOnNetworkRestore && waitingForNetworkTaskIds.isNotEmpty()) {
            val toResume = waitingForNetworkTaskIds.toList()
            waitingForNetworkTaskIds.clear()
            resumeTaskIdsWithGuards(toResume)
        }
    }

    private suspend fun handleSettingsChanged(previous: AppSettings, current: AppSettings) {
        if (isTimedOut) return
        val env = networkBatteryMonitor.currentSnapshot()

        // Wi-Fi Only turned ON while on non-Wi-Fi
        if (!previous.wifiOnly && current.wifiOnly && !env.isWifi && activeJobs.isNotEmpty()) {
            suspendActiveAndQueuedTasks(
                reasonMessage = getString(R.string.notif_waiting_wifi),
                targetWaitSet = waitingForWifiTaskIds,
                postBatteryNotice = false
            )
        }

        // Wi-Fi Only turned OFF while tasks were waiting for Wi-Fi
        if (previous.wifiOnly && !current.wifiOnly && waitingForWifiTaskIds.isNotEmpty()) {
            val toResume = waitingForWifiTaskIds.toList()
            waitingForWifiTaskIds.clear()
            resumeTaskIdsWithGuards(toResume)
        }

        // Pause on Low Battery turned ON while battery <= 15% and unplugged
        if (!previous.pauseOnLowBattery && current.pauseOnLowBattery && env.isLowBatteryUnplugged && activeJobs.isNotEmpty()) {
            suspendActiveAndQueuedTasks(
                reasonMessage = getString(R.string.notif_low_battery),
                targetWaitSet = pausedForLowBatteryTaskIds,
                postBatteryNotice = true
            )
        }

        // Pause on Low Battery turned OFF while tasks were paused for low battery
        if (previous.pauseOnLowBattery && !current.pauseOnLowBattery && pausedForLowBatteryTaskIds.isNotEmpty()) {
            val toResume = pausedForLowBatteryTaskIds.toList()
            pausedForLowBatteryTaskIds.clear()
            resumeTaskIdsWithGuards(toResume)
        }

        // Max concurrent downloads increased -> fill newly available slots immediately
        if (current.maxConcurrentDownloads > previous.maxConcurrentDownloads) {
            dispatchNextQueuedTasks()
        }
    }

    private suspend fun suspendActiveAndQueuedTasks(
        reasonMessage: String,
        targetWaitSet: MutableSet<Long>,
        postBatteryNotice: Boolean
    ) {
        pendingControlOps.incrementAndGet()
        try {
            withContext(NonCancellable) {
                val queuedTasks = app.repository.getTasksByStatuses(listOf(DownloadStatus.QUEUED))
                val affectedIds = (activeJobs.keys.toSet() + queuedTasks.map { it.id }).sorted()

                for (id in affectedIds) {
                    taskMutex(id).withLock {
                        val job = activeJobs.remove(id)
                        latestSnapshots.remove(id)
                        job?.cancel()
                        job?.join()

                        val task = app.repository.getTask(id)
                        if (task != null && task.status != DownloadStatus.COMPLETED) {
                            targetWaitSet.add(id)
                            app.repository.updateTaskStatus(
                                taskId = id,
                                status = DownloadStatus.PAUSED,
                                errorMessage = reasonMessage
                            )
                        }
                    }
                }

                if (activeJobs.isEmpty()) {
                    evictIdleSockets("guardPause($reasonMessage)")
                }

                if (postBatteryNotice && affectedIds.isNotEmpty()) {
                    postLowBatteryNotification()
                }
            }
        } finally {
            val remainingOps = pendingControlOps.decrementAndGet()
            if (remainingOps == 0) {
                maybeStopServiceIfIdle()
            }
        }
    }

    private suspend fun resumeTaskIdsWithGuards(taskIds: List<Long>) {
        if (taskIds.isEmpty() || isTimedOut) return
        val settings = app.settingsRepository.currentSettings
        val env = networkBatteryMonitor.currentSnapshot()

        if (settings.pauseOnLowBattery && env.isLowBatteryUnplugged) {
            val msg = getString(R.string.notif_low_battery)
            taskIds.forEach { id ->
                pausedForLowBatteryTaskIds.add(id)
                app.repository.updateTaskStatus(id, DownloadStatus.PAUSED, msg)
            }
            maybeStopServiceIfIdle()
            return
        }

        if (settings.wifiOnly && !env.isWifi) {
            val msg = getString(R.string.notif_waiting_wifi)
            taskIds.forEach { id ->
                waitingForWifiTaskIds.add(id)
                app.repository.updateTaskStatus(id, DownloadStatus.PAUSED, msg)
            }
            maybeStopServiceIfIdle()
            return
        }

        if (!env.isConnected) {
            if (settings.autoResumeOnNetworkRestore) {
                val msg = getString(R.string.notif_waiting_network)
                taskIds.forEach { id ->
                    waitingForNetworkTaskIds.add(id)
                    app.repository.updateTaskStatus(id, DownloadStatus.PAUSED, msg)
                }
                maybeStopServiceIfIdle()
            }
            return
        }

        taskIds.forEach { id ->
            taskMutex(id).withLock {
                val task = app.repository.getTask(id)
                if (task != null && task.status == DownloadStatus.PAUSED) {
                    app.repository.updateTaskStatus(id, DownloadStatus.QUEUED, errorMessage = null)
                }
            }
        }
        dispatchNextQueuedTasks()
    }

    private fun removeTaskFromWaitSets(taskId: Long) {
        waitingForWifiTaskIds.remove(taskId)
        waitingForNetworkTaskIds.remove(taskId)
        pausedForLowBatteryTaskIds.remove(taskId)
    }

    /**
     * Detects the classic "signed CDN URL expired" failure (HTTP 401/403/410 on a task that was
     * resolved by the yt-dlp extractor, e.g. TikTok) and re-resolves a fresh URL from the task's
     * long-lived `sourcePageUrl`.
     *
     * On success the task's URL and session headers are updated in place and the task is retried
     * once. Returns `true` only when the URL was actually replaced with a different one, so a
     * genuine permission failure can never turn into an infinite retry loop.
     */
    private suspend fun tryAutoRefreshExpiredExtractorLink(taskId: Long, error: Throwable): Boolean {
        if (error is YtDlpStreamFallbackExhaustedException) {
            YtDlpExtractor.logTikTokDebug(
                "DownloadForegroundService: skipping auto-refresh for task#$taskId " +
                    "(ytdlp_worker.py already failed; deferring to Smart Re-Auth)"
            )
            AppLog.d(
                DEBUG_TAG,
                "Auto-refresh skipped for task #$taskId: warm yt-dlp stream fallback already exhausted"
            )
            return false
        }
        if (taskId in refreshAttemptedTaskIds) {
            AppLog.d(DEBUG_TAG, "Auto-refresh skipped for task #$taskId: already attempted")
            return false
        }
        val rawMessage = error.message.orEmpty()
        if (!isExpiredLinkError(rawMessage)) {
            AppLog.d(DEBUG_TAG, "Auto-refresh skipped for task #$taskId: not an expired-link error")
            return false
        }

        val task = app.repository.getTask(taskId) ?: return false
        val refresher = app.expiredExtractorLinkRefresher

        refreshAttemptedTaskIds.add(taskId)
        val refreshed = refresher.refresh(task)
        if (refreshed.isFailure) {
            AppLog.w(
                DEBUG_TAG,
                "Auto-refresh failed for task #$taskId: ${refreshed.exceptionOrNull()?.message}",
                refreshed.exceptionOrNull()
            )
        } else {
            AppLog.d(DEBUG_TAG, "Auto-refresh succeeded for task #$taskId")
        }
        return refreshed.isSuccess
    }

    private fun isExpiredLinkError(message: String): Boolean {
        if (message.isBlank()) return false
        val lower = message.lowercase()
        return lower.contains("401") ||
            lower.contains("403") ||
            lower.contains("410") ||
            lower.contains("link expired") ||
            lower.contains("access denied") ||
            lower.contains("kedaluwarsa")
    }

    private fun hasWaitingTasks(): Boolean =
        waitingForWifiTaskIds.isNotEmpty() ||
            waitingForNetworkTaskIds.isNotEmpty() ||
            pausedForLowBatteryTaskIds.isNotEmpty()

    private fun evictIdleSockets(reason: String) {
        runCatching {
            app.okHttpClient.connectionPool.evictAll()
            AppLog.d(DEBUG_TAG, "ConnectionPool evicted ($reason)")
        }
    }

    /**
     * Never hold the dataSync Foreground Service alive while idle waiting for Wi-Fi, network, or battery.
     * When no tasks are actively DOWNLOADING or MERGING, delegate waiting tasks to WorkManager with
     * appropriate Constraints and release the FGS immediately.
     */
    private fun maybeStopServiceIfIdle() {
        if (activeJobs.isNotEmpty() || pendingControlOps.get() > 0) return

        if (hasWaitingTasks()) {
            val settings = app.settingsRepository.currentSettings
            val requireWifi = waitingForWifiTaskIds.isNotEmpty() || settings.wifiOnly
            val requireBatteryNotLow = pausedForLowBatteryTaskIds.isNotEmpty() || settings.pauseOnLowBattery
            val waitingIds = (waitingForWifiTaskIds + waitingForNetworkTaskIds + pausedForLowBatteryTaskIds).toSet()

            val (title, text) = when {
                waitingForWifiTaskIds.isNotEmpty() ->
                    getString(R.string.notif_waiting_wifi) to
                        getString(R.string.notif_waiting_wifi_desc, waitingForWifiTaskIds.size)
                waitingForNetworkTaskIds.isNotEmpty() ->
                    getString(R.string.notif_waiting_network) to
                        getString(R.string.notif_waiting_network_desc, waitingForNetworkTaskIds.size)
                else ->
                    getString(R.string.notif_low_battery) to
                        getString(R.string.notif_low_battery_desc, pausedForLowBatteryTaskIds.size)
            }

            waitingForWifiTaskIds.clear()
            waitingForNetworkTaskIds.clear()
            pausedForLowBatteryTaskIds.clear()

            ScheduledDownloadWorker.scheduleDeferredResume(
                context = applicationContext,
                requireWifi = requireWifi,
                requireBatteryNotLow = requireBatteryNotLow,
                taskIds = waitingIds
            )
            postWaitingStatusNotification(title, text)
            AppLog.d(
                DEBUG_TAG,
                "Tidak ada unduhan aktif; melepas FGS dan mendelegasikan ${waitingIds.size} tugas tunggu ke WorkManager"
            )
        }

        stopForegroundAndSelf()
    }

    private fun ensureForegroundStarted(initialText: String): Boolean {
        if (isInForeground) return true
        val notification = buildSimpleForegroundNotification(initialText)
        return tryStartForegroundSafely(notification)
    }

    private fun tryStartForegroundSafely(notification: Notification): Boolean {
        return try {
            ServiceCompat.startForeground(
                this,
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
            isInForeground = true
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isForegroundStartRestriction(e)) throw e
            AppLog.w(
                DEBUG_TAG,
                "ServiceCompat.startForeground ditolak sistem (${e.javaClass.simpleName}: ${e.message}); " +
                    "beralih ke fallback WorkManager"
            )
            isInForeground = false
            false
        }
    }

    private fun handleForegroundStartDenied(
        fallbackTaskIds: Set<Long>,
        includeAllResumable: Boolean
    ) {
        isTimedOut = true
        val waitingSnapshot = (waitingForWifiTaskIds + waitingForNetworkTaskIds + pausedForLowBatteryTaskIds).toSet()
        waitingForWifiTaskIds.clear()
        waitingForNetworkTaskIds.clear()
        pausedForLowBatteryTaskIds.clear()

        val activeEntries = activeJobs.keys.toList().mapNotNull { id ->
            val job = activeJobs.remove(id)
            latestSnapshots.remove(id)
            job?.cancel()
            if (job != null) id to job else null
        }

        val allFallbackIds = (fallbackTaskIds + waitingSnapshot + activeEntries.map { it.first }).toSet()
        val appContext = applicationContext
        val appRef = app
        appRef.appScope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                withTimeoutOrNull(TIMEOUT_JOIN_BUDGET_MS) {
                    activeEntries.forEach { (_, job) ->
                        runCatching { job.join() }
                    }
                }
                scheduleWorkManagerFallback(
                    appContext = appContext,
                    fallbackTaskIds = allFallbackIds,
                    includeAllResumable = includeAllResumable
                )
            }
        }
        stopForegroundAndSelf()
    }

    private fun updateForegroundNotification(force: Boolean) {
        if (activeJobs.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotificationUpdateMs < NOTIFICATION_THROTTLE_MS) return
        lastNotificationUpdateMs = now

        val snapshot = latestSnapshots.values.minByOrNull { it.taskId } ?: return
        if (::powerLocks.isInitialized) {
            powerLocks.acquireOrRefresh()
        }
        val notification = buildProgressNotification(snapshot, latestSnapshots.size)

        if (!isInForeground) {
            if (!tryStartForegroundSafely(notification)) {
                handleForegroundStartDenied(
                    fallbackTaskIds = activeJobs.keys.toSet(),
                    includeAllResumable = false
                )
            }
        } else {
            notifySafely(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    private fun postWaitingStatusNotification(title: String, text: String) {
        val stopAllPendingIntent = createBroadcastActionPendingIntent(
            action = DownloadActionReceiver.ACTION_PAUSE_ALL_FROM_NOTIFICATION,
            taskId = INVALID_TASK_ID,
            requestCode = 9001
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_STATUS_SILENT_ID)
            .setSmallIcon(android.R.drawable.ic_media_pause)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(false)
            .setAutoCancel(true)
            .setSilent(true)
            .setContentIntent(createOpenAppPendingIntent())
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notif_action_stop),
                stopAllPendingIntent
            )
            .build()
        notifySafely(WAITING_STATUS_NOTIFICATION_ID, notification)
    }

    private fun notifySafely(notificationId: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        notificationManager.notify(notificationId, notification)
    }

    private fun stopForegroundAndSelf() {
        isInForeground = false
        if (::powerLocks.isInitialized) {
            powerLocks.release()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildSimpleForegroundNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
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
        val etaText = FormatUtils.formatEta(snapshot.etaSeconds, FormatUtils.resolveLocale(this))

        val title = if (activeCount > 1) {
            getString(R.string.notif_more_active, snapshot.fileName, activeCount - 1)
        } else {
            snapshot.fileName
        }

        val contentText = when {
            isMerging && mergePct != null -> getString(R.string.card_merging_video_progress, mergePct)
            isMerging -> getString(R.string.card_merging_video)
            isHls && snapshot.totalSegments > 0 ->
                getString(R.string.card_segments_progress, snapshot.completedSegments, snapshot.totalSegments, speedText)
            isIndeterminate ->
                "${FormatUtils.formatBytes(snapshot.downloadedBytes)} • $speedText"
            else ->
                getString(R.string.notif_eta_remaining, percent, speedText, etaText)
        }

        val subText = if (isMerging) {
            val streamTag = if (snapshot.downloadType == DownloadType.DASH) "DASH" else "HLS"
            "$streamTag • ${getString(R.string.card_remux_mp4)}"
        } else {
            getString(R.string.card_threads_count, snapshot.activeThreads.coerceAtLeast(1))
        }

        val pausePendingIntent = createBroadcastActionPendingIntent(
            action = DownloadActionReceiver.ACTION_PAUSE_FROM_NOTIFICATION,
            taskId = snapshot.taskId,
            requestCode = (snapshot.taskId * 10L + 1L).toInt()
        )
        val cancelPendingIntent = createBroadcastActionPendingIntent(
            action = DownloadActionReceiver.ACTION_CANCEL_FROM_NOTIFICATION,
            taskId = snapshot.taskId,
            requestCode = (snapshot.taskId * 10L + 2L).toInt()
        )

        return NotificationCompat.Builder(this, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(contentText)
            .setSubText(subText)
            .setProgress(100, percent, isIndeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(createOpenAppPendingIntent())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.action_pause), pausePendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.action_cancel), cancelPendingIntent)
            .build()
    }

    private fun postPausedNotification(taskId: Long, fileName: String, percent: Int) {
        val resumePendingIntent = createServicePendingIntent(
            action = ACTION_START_OR_RESUME,
            taskId = taskId,
            requestCode = (taskId * 10L + 3L).toInt(),
            useForegroundService = true
        )
        val cancelPendingIntent = createBroadcastActionPendingIntent(
            action = DownloadActionReceiver.ACTION_CANCEL_FROM_NOTIFICATION,
            taskId = taskId,
            requestCode = (taskId * 10L + 4L).toInt()
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.ic_media_pause)
            .setContentTitle(fileName)
            .setContentText(getString(R.string.notif_paused_percent, percent))
            .setProgress(100, percent, false)
            .setOngoing(false)
            .setAutoCancel(true)
            .setContentIntent(createOpenAppPendingIntent())
            .addAction(android.R.drawable.ic_media_play, getString(R.string.action_resume), resumePendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.action_cancel), cancelPendingIntent)
            .build()

        notifySafely(statusNotificationId(taskId), notification)
    }

    private fun postCompletedNotification(taskId: Long, fileName: String, totalBytes: Long) {
        val soundEnabled = app.settingsRepository.currentSettings.soundOnComplete
        val channelId = if (soundEnabled) CHANNEL_STATUS_ID else CHANNEL_STATUS_SILENT_ID
        val sizeText = FormatUtils.formatBytes(totalBytes)
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.notif_completed_title))
            .setContentText(getString(R.string.notif_completed_body, fileName, sizeText))
            .setSilent(!soundEnabled)
            .setAutoCancel(true)
            .setContentIntent(createOpenAppPendingIntent())
            .build()

        notifySafely(statusNotificationId(taskId), notification)
    }

    private fun postFailedNotification(taskId: Long, fileName: String, reason: String) {
        val soundEnabled = app.settingsRepository.currentSettings.soundOnComplete
        val channelId = if (soundEnabled) CHANNEL_STATUS_ID else CHANNEL_STATUS_SILENT_ID
        val resumePendingIntent = createServicePendingIntent(
            action = ACTION_START_OR_RESUME,
            taskId = taskId,
            requestCode = (taskId * 10L + 5L).toInt(),
            useForegroundService = true
        )

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(getString(R.string.notif_failed_title, fileName))
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setSilent(!soundEnabled)
            .setAutoCancel(true)
            .setContentIntent(createOpenAppPendingIntent())
            .addAction(android.R.drawable.ic_menu_rotate, getString(R.string.action_retry), resumePendingIntent)
            .build()

        notifySafely(statusNotificationId(taskId), notification)
    }

    private fun postLowBatteryNotification() {
        val notification = NotificationCompat.Builder(this, CHANNEL_STATUS_SILENT_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_low_battery)
            .setContentTitle(getString(R.string.notif_low_battery))
            .setContentText(getString(R.string.notif_low_battery_alert))
            .setAutoCancel(true)
            .setContentIntent(createOpenAppPendingIntent())
            .build()

        notifySafely(LOW_BATTERY_NOTIFICATION_ID, notification)
    }

    private fun createOpenAppPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createServicePendingIntent(
        action: String,
        taskId: Long,
        requestCode: Int,
        useForegroundService: Boolean
    ): PendingIntent {
        val intent = Intent(this, DownloadForegroundService::class.java).apply {
            this.action = action
            if (taskId != INVALID_TASK_ID) {
                putExtra(EXTRA_TASK_ID, taskId)
            }
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (useForegroundService) {
            PendingIntent.getForegroundService(this, requestCode, intent, flags)
        } else {
            PendingIntent.getService(this, requestCode, intent, flags)
        }
    }

    private fun createBroadcastActionPendingIntent(
        action: String,
        taskId: Long,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(this, DownloadActionReceiver::class.java).apply {
            this.action = action
            if (taskId != INVALID_TASK_ID) {
                putExtra(EXTRA_TASK_ID, taskId)
            }
        }
        return PendingIntent.getBroadcast(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannels() {
        val progressChannel = NotificationChannel(
            CHANNEL_PROGRESS_ID,
            getString(R.string.notif_channel_progress_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_progress_desc)
            setShowBadge(false)
        }

        val statusChannel = NotificationChannel(
            CHANNEL_STATUS_ID,
            getString(R.string.notif_channel_status_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = getString(R.string.notif_channel_status_desc)
        }

        val statusSilentChannel = NotificationChannel(
            CHANNEL_STATUS_SILENT_ID,
            getString(R.string.notif_channel_status_silent_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_status_silent_desc)
            setSound(null, null)
            enableVibration(false)
        }

        notificationManager.createNotificationChannel(progressChannel)
        notificationManager.createNotificationChannel(statusChannel)
        notificationManager.createNotificationChannel(statusSilentChannel)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val hasRunningDownload = activeJobs.values.any { it.isActive }
        if (!hasRunningDownload) {
            evictIdleSockets("onTaskRemoved")
            if (pendingControlOps.get() == 0) {
                maybeStopServiceIfIdle()
            }
        }
    }

    override fun onDestroy() {
        isServiceRunning = false
        if (::powerLocks.isInitialized) {
            powerLocks.release()
        }
        if (::networkBatteryMonitor.isInitialized) {
            networkBatteryMonitor.stop()
        }
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        latestSnapshots.clear()
        waitingForWifiTaskIds.clear()
        waitingForNetworkTaskIds.clear()
        pausedForLowBatteryTaskIds.clear()
        taskMutexes.entries.removeIf { (taskId, mutex) ->
            !mutex.isLocked &&
                !activeJobs.containsKey(taskId) &&
                !ScheduledDownloadWorker.isTaskActiveInWorker(taskId)
        }
        evictIdleSockets("onDestroy")
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val DEBUG_TAG = "SDM_DEBUG"
        const val ACTION_START_OR_RESUME = "com.sdm.speeddownloadmanager.action.START_OR_RESUME"
        const val ACTION_START_ALL = "com.sdm.speeddownloadmanager.action.START_ALL"
        const val ACTION_DISPATCH_QUEUE = "com.sdm.speeddownloadmanager.action.DISPATCH_QUEUE"
        const val ACTION_PAUSE = "com.sdm.speeddownloadmanager.action.PAUSE"
        const val ACTION_CANCEL = "com.sdm.speeddownloadmanager.action.CANCEL"
        const val ACTION_DELETE = "com.sdm.speeddownloadmanager.action.DELETE"
        const val ACTION_PAUSE_ALL = "com.sdm.speeddownloadmanager.action.PAUSE_ALL"
        const val EXTRA_TASK_ID = "extra_task_id"

        private const val INVALID_TASK_ID = -1L
        private const val CHANNEL_PROGRESS_ID = "download_progress_channel"
        private const val CHANNEL_STATUS_ID = "download_status_channel"
        private const val CHANNEL_STATUS_SILENT_ID = "download_status_silent_channel"
        private const val FOREGROUND_NOTIFICATION_ID = 1001
        private const val LOW_BATTERY_NOTIFICATION_ID = 1002
        private const val WAITING_STATUS_NOTIFICATION_ID = 1004
        private const val STATUS_NOTIFICATION_BASE_ID = 2000
        private const val NOTIFICATION_THROTTLE_MS = 450L
        private const val TIMEOUT_JOIN_BUDGET_MS = 1_500L
        private const val TIMEOUT_RESUME_DELAY_MS = 15_000L

        @Volatile
        private var isServiceRunning = false

        private val activeJobs = ConcurrentHashMap<Long, Job>()
        private val taskMutexes = ConcurrentHashMap<Long, Mutex>()

        internal fun taskMutex(taskId: Long): Mutex =
            taskMutexes.computeIfAbsent(taskId) { Mutex() }

        internal fun isTaskActive(taskId: Long): Boolean =
            activeJobs[taskId]?.isActive == true

        internal fun statusNotificationId(taskId: Long): Int =
            STATUS_NOTIFICATION_BASE_ID + (taskId % 10000L).toInt()

        internal fun trySendControlIntent(context: Context, action: String, taskId: Long): Boolean {
            if (!isServiceRunning) return false
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                this.action = action
                if (taskId != INVALID_TASK_ID) {
                    putExtra(EXTRA_TASK_ID, taskId)
                }
            }
            return try {
                context.startService(intent)
                true
            } catch (e: IllegalStateException) {
                AppLog.w(DEBUG_TAG, "startService($action) ditolak sistem; beralih ke fallback langsung", e)
                false
            }
        }

        private fun calculateTaskPercent(
            downloadType: DownloadType,
            downloadedBytes: Long,
            totalBytes: Long,
            completedSegments: Int,
            totalSegments: Int
        ): Int {
            return if ((downloadType == DownloadType.HLS || downloadType == DownloadType.DASH) && totalSegments > 0) {
                ((completedSegments * 100L) / totalSegments.toLong()).toInt().coerceIn(0, 100)
            } else {
                FormatUtils.calculatePercent(downloadedBytes, totalBytes)
            }
        }

        private fun cleanupTempArtifacts(app: SpeedDownloadApp, taskId: Long, tempFilePath: String?) {
            if (!tempFilePath.isNullOrBlank()) {
                runCatching {
                    val target = File(tempFilePath)
                    if (target.exists()) {
                        if (target.isDirectory) target.deleteRecursively() else target.delete()
                    }
                }
            }
            runCatching {
                val staging = app.fileExporter.createDirectStagingFile(app, taskId)
                if (staging.exists()) {
                    staging.delete()
                }
            }
            DirectPositionalWriter.cleanupLegacyPartFiles(
                stagingDir = app.fileExporter.getTempDownloadsDir(app),
                taskId = taskId,
                tempFilePath = tempFilePath
            )
            runCatching {
                val hlsDir = app.fileExporter.getHlsTaskDir(app, taskId, createIfMissing = false)
                if (hlsDir.exists()) {
                    hlsDir.deleteRecursively()
                }
            }
            runCatching {
                val dashDir = app.fileExporter.getDashTaskDir(app, taskId, createIfMissing = false)
                if (dashDir.exists()) {
                    dashDir.deleteRecursively()
                }
            }
        }

        internal suspend fun performOfflinePause(app: SpeedDownloadApp, taskId: Long) {
            withContext(NonCancellable) {
                taskMutex(taskId).withLock {
                    ScheduledDownloadWorker.cancelTaskIfRunning(taskId)
                    app.startupRecoveryJob.join()
                    val task = app.repository.getTask(taskId)
                    if (task != null && task.status != DownloadStatus.COMPLETED) {
                        app.repository.updateTaskStatus(
                            taskId = taskId,
                            status = DownloadStatus.PAUSED,
                            errorMessage = null
                        )
                    }
                }
            }
        }

        internal suspend fun performOfflineCancel(app: SpeedDownloadApp, taskId: Long) {
            val notificationManager = app.getSystemService(NotificationManager::class.java)
            withContext(NonCancellable) {
                taskMutex(taskId).withLock {
                    notificationManager.cancel(statusNotificationId(taskId))
                    ScheduledDownloadWorker.cancelTaskIfRunning(taskId)
                    app.startupRecoveryJob.join()
                    val task = app.repository.getTask(taskId)
                    if (task != null && task.status != DownloadStatus.COMPLETED) {
                        cleanupTempArtifacts(app, taskId, task.tempFilePath)
                        if (task.downloadType == DownloadType.HLS || task.downloadType == DownloadType.DASH) {
                            app.repository.replaceHlsSegments(taskId, emptyList())
                            app.repository.updateTaskHlsProgress(taskId, 0, 0, 0L)
                        } else {
                            app.repository.replaceChunks(taskId, emptyList())
                            app.repository.updateTaskProgress(taskId, 0L)
                        }
                        app.repository.updateTaskStatus(
                            taskId = taskId,
                            status = DownloadStatus.CANCELLED,
                            errorMessage = null
                        )
                    }
                }
            }
        }

        internal suspend fun performOfflineDelete(app: SpeedDownloadApp, taskId: Long) {
            val notificationManager = app.getSystemService(NotificationManager::class.java)
            withContext(NonCancellable) {
                taskMutex(taskId).withLock {
                    notificationManager.cancel(statusNotificationId(taskId))
                    ScheduledDownloadWorker.cancelTaskIfRunning(taskId)
                    app.startupRecoveryJob.join()
                    val task = app.repository.getTask(taskId)
                    cleanupTempArtifacts(app, taskId, task?.tempFilePath)
                    app.repository.deleteTask(taskId)
                    notificationManager.cancel(statusNotificationId(taskId))
                }
            }
        }

        internal suspend fun performOfflinePauseAll(app: SpeedDownloadApp) {
            val notificationManager = app.getSystemService(NotificationManager::class.java)
            withContext(NonCancellable) {
                ScheduledDownloadWorker.cancelDeferredResume(app)
                notificationManager.cancel(WAITING_STATUS_NOTIFICATION_ID)
                val workerIds = ScheduledDownloadWorker.cancelAllRunningTasks()
                app.startupRecoveryJob.join()
                val activeAndQueued = app.repository.getTasksByStatuses(
                    listOf(
                        DownloadStatus.DOWNLOADING,
                        DownloadStatus.MERGING,
                        DownloadStatus.QUEUED,
                        DownloadStatus.PAUSED
                    )
                )
                val allIds = (activeAndQueued.map { it.id } + workerIds).toSet().sorted()
                for (id in allIds) {
                    taskMutex(id).withLock {
                        val task = app.repository.getTask(id)
                        if (task != null && task.status != DownloadStatus.COMPLETED && task.status != DownloadStatus.CANCELLED) {
                            if (task.status != DownloadStatus.PAUSED || task.errorMessage != null) {
                                app.repository.updateTaskStatus(
                                    taskId = id,
                                    status = DownloadStatus.PAUSED,
                                    errorMessage = null
                                )
                            }
                        }
                    }
                }
            }
        }

        private fun isForegroundStartRestriction(error: Throwable): Boolean {
            val isApi31NotAllowed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                error is ForegroundServiceStartNotAllowedException
            return isApi31NotAllowed || error is IllegalStateException
        }

        private fun tryStartForegroundServiceOrFallback(
            context: Context,
            intent: Intent,
            fallbackTaskIds: Set<Long>,
            includeAllResumable: Boolean
        ) {
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isForegroundStartRestriction(e)) throw e
                AppLog.w(
                    DEBUG_TAG,
                    "ContextCompat.startForegroundService ditolak sistem (${e.javaClass.simpleName}: ${e.message}); " +
                        "menjadwalkan fallback via ScheduledDownloadWorker"
                )
                val appContext = context.applicationContext
                val app = appContext as? SpeedDownloadApp
                if (app != null) {
                    app.appScope.launch(Dispatchers.IO) {
                        withContext(NonCancellable) {
                            scheduleWorkManagerFallback(
                                appContext = appContext,
                                fallbackTaskIds = fallbackTaskIds,
                                includeAllResumable = includeAllResumable
                            )
                        }
                    }
                } else {
                    ScheduledDownloadWorker.scheduleDeferredResume(
                        context = appContext,
                        requireWifi = false,
                        requireBatteryNotLow = false,
                        taskIds = fallbackTaskIds,
                        initialDelayMs = TIMEOUT_RESUME_DELAY_MS
                    )
                }
            }
        }

        private suspend fun scheduleWorkManagerFallback(
            appContext: Context,
            fallbackTaskIds: Set<Long>,
            includeAllResumable: Boolean
        ) {
            val app = appContext as? SpeedDownloadApp
            if (app == null) {
                ScheduledDownloadWorker.scheduleDeferredResume(
                    context = appContext,
                    requireWifi = false,
                    requireBatteryNotLow = false,
                    taskIds = fallbackTaskIds,
                    initialDelayMs = TIMEOUT_RESUME_DELAY_MS
                )
                return
            }

            app.startupRecoveryJob.join()
            val statusesToInspect = if (includeAllResumable) {
                listOf(
                    DownloadStatus.DOWNLOADING,
                    DownloadStatus.MERGING,
                    DownloadStatus.QUEUED,
                    DownloadStatus.PAUSED,
                    DownloadStatus.FAILED
                )
            } else {
                listOf(
                    DownloadStatus.DOWNLOADING,
                    DownloadStatus.MERGING,
                    DownloadStatus.QUEUED
                )
            }
            val dbTaskIds = app.repository.getTasksByStatuses(statusesToInspect).map { it.id }
            val candidateIds = (dbTaskIds + fallbackTaskIds).toSet().sorted()
            val resumableIds = mutableListOf<Long>()
            val localizedCtx = LocaleHelper.wrapContext(appContext)
            val fallbackNotice = localizedCtx.getString(R.string.notif_timeout_paused)

            for (id in candidateIds) {
                taskMutex(id).withLock {
                    val task = app.repository.getTask(id)
                    if (task != null &&
                        task.status != DownloadStatus.COMPLETED &&
                        task.status != DownloadStatus.CANCELLED
                    ) {
                        if (task.status == DownloadStatus.DOWNLOADING ||
                            task.status == DownloadStatus.MERGING ||
                            task.status == DownloadStatus.FAILED
                        ) {
                            app.repository.updateTaskStatus(
                                taskId = id,
                                status = DownloadStatus.PAUSED,
                                errorMessage = fallbackNotice
                            )
                        }
                        resumableIds.add(id)
                    }
                }
            }

            val settings = app.settingsRepository.readCurrentSettings()
            if (resumableIds.isNotEmpty() || includeAllResumable) {
                ScheduledDownloadWorker.scheduleDeferredResume(
                    context = appContext,
                    requireWifi = settings.wifiOnly,
                    requireBatteryNotLow = settings.pauseOnLowBattery,
                    taskIds = resumableIds,
                    initialDelayMs = TIMEOUT_RESUME_DELAY_MS
                )
            }
        }

        fun startOrResume(context: Context, taskId: Long) {
            ScheduledDownloadWorker.clearManualCancel(taskId)
            val notificationManager = context.getSystemService(NotificationManager::class.java)
            notificationManager.cancel(WAITING_STATUS_NOTIFICATION_ID)
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_START_OR_RESUME
                putExtra(EXTRA_TASK_ID, taskId)
            }
            tryStartForegroundServiceOrFallback(
                context = context,
                intent = intent,
                fallbackTaskIds = setOf(taskId),
                includeAllResumable = false
            )
        }

        fun startAll(context: Context) {
            ScheduledDownloadWorker.clearManualCancelAll()
            val notificationManager = context.getSystemService(NotificationManager::class.java)
            notificationManager.cancel(WAITING_STATUS_NOTIFICATION_ID)
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_START_ALL
            }
            tryStartForegroundServiceOrFallback(
                context = context,
                intent = intent,
                fallbackTaskIds = emptySet(),
                includeAllResumable = true
            )
        }

        /**
         * Promotes only `QUEUED` downloads in FIFO order up to `maxConcurrentDownloads`,
         * leaving manually `PAUSED` or `FAILED` tasks untouched.
         */
        fun dispatchQueue(context: Context) {
            val notificationManager = context.getSystemService(NotificationManager::class.java)
            notificationManager.cancel(WAITING_STATUS_NOTIFICATION_ID)
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_DISPATCH_QUEUE
            }
            tryStartForegroundServiceOrFallback(
                context = context,
                intent = intent,
                fallbackTaskIds = emptySet(),
                includeAllResumable = true
            )
        }

        fun pause(context: Context, taskId: Long) {
            if (trySendControlIntent(context, ACTION_PAUSE, taskId)) return
            val app = context.applicationContext as? SpeedDownloadApp ?: return
            app.appScope.launch(Dispatchers.IO) {
                performOfflinePause(app, taskId)
            }
        }

        fun pauseAll(context: Context) {
            if (trySendControlIntent(context, ACTION_PAUSE_ALL, INVALID_TASK_ID)) return
            val app = context.applicationContext as? SpeedDownloadApp ?: return
            app.appScope.launch(Dispatchers.IO) {
                performOfflinePauseAll(app)
            }
        }

        fun cancel(context: Context, taskId: Long) {
            if (trySendControlIntent(context, ACTION_CANCEL, taskId)) return
            val app = context.applicationContext as? SpeedDownloadApp ?: return
            app.appScope.launch(Dispatchers.IO) {
                performOfflineCancel(app, taskId)
            }
        }

        fun delete(context: Context, taskId: Long) {
            if (trySendControlIntent(context, ACTION_DELETE, taskId)) return
            val app = context.applicationContext as? SpeedDownloadApp ?: return
            app.appScope.launch(Dispatchers.IO) {
                performOfflineDelete(app, taskId)
            }
        }
    }
}
