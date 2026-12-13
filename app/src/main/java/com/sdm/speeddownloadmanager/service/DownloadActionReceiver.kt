package com.sdm.speeddownloadmanager.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DownloadActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val taskId = intent.getLongExtra(DownloadForegroundService.EXTRA_TASK_ID, -1L)
        val app = context.applicationContext as? SpeedDownloadApp ?: return

        when (action) {
            ACTION_PAUSE_FROM_NOTIFICATION -> {
                if (taskId == -1L) return
                if (DownloadForegroundService.trySendControlIntent(context, DownloadForegroundService.ACTION_PAUSE, taskId)) {
                    return
                }
                val pendingResult = goAsync()
                receiverScope.launch {
                    try {
                        DownloadForegroundService.performOfflinePause(app, taskId)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_CANCEL_FROM_NOTIFICATION -> {
                if (taskId == -1L) return
                if (DownloadForegroundService.trySendControlIntent(context, DownloadForegroundService.ACTION_CANCEL, taskId)) {
                    return
                }
                val pendingResult = goAsync()
                receiverScope.launch {
                    try {
                        DownloadForegroundService.performOfflineCancel(app, taskId)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_PAUSE_ALL_FROM_NOTIFICATION -> {
                if (DownloadForegroundService.trySendControlIntent(context, DownloadForegroundService.ACTION_PAUSE_ALL, -1L)) {
                    return
                }
                val pendingResult = goAsync()
                receiverScope.launch {
                    try {
                        DownloadForegroundService.performOfflinePauseAll(app)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_CANCEL_FROM_NOTIFICATION =
            "com.sdm.speeddownloadmanager.action.CANCEL_FROM_NOTIFICATION"
        const val ACTION_PAUSE_FROM_NOTIFICATION =
            "com.sdm.speeddownloadmanager.action.PAUSE_FROM_NOTIFICATION"
        const val ACTION_PAUSE_ALL_FROM_NOTIFICATION =
            "com.sdm.speeddownloadmanager.action.PAUSE_ALL_FROM_NOTIFICATION"

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
