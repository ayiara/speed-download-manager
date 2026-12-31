package com.sdm.speeddownloadmanager.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.sdm.speeddownloadmanager.MainActivity
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.service.DownloadActionReceiver
import com.sdm.speeddownloadmanager.service.DownloadForegroundService
import com.sdm.speeddownloadmanager.ui.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Home screen widget displaying active download status, aggregate speed, progress bar,
 * and quick Pause All / Resume All / Open controls.
 */
class SpeedDownloadWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val app = context.applicationContext as? SpeedDownloadApp ?: return
        val pendingResult = goAsync()
        app.appScope.launch(Dispatchers.IO) {
            try {
                withTimeoutOrNull(4_000L) {
                    val tasks = app.repository.getAllTasks()
                    val snapshot = DownloadWidgetStateBuilder.buildSnapshot(
                        tasks = tasks,
                        runtimeMetrics = app.repository.runtimeMetrics.value
                    )
                    val views = buildRemoteViews(context, snapshot)
                    for (widgetId in appWidgetIds) {
                        appWidgetManager.updateAppWidget(widgetId, views)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_WIDGET_RESUME_ALL -> {
                val app = context.applicationContext as? SpeedDownloadApp ?: return
                val started = runCatching {
                    DownloadForegroundService.startAll(context)
                    true
                }.getOrDefault(false)
                if (!started) {
                    // Android 12+ background FGS restriction fallback: launch app to resume cleanly
                    val openIntent = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    runCatching { context.startActivity(openIntent) }
                }
                requestUpdate(app)
            }

            ACTION_WIDGET_REFRESH -> {
                requestUpdate(context)
            }
        }
    }

    companion object {
        const val ACTION_WIDGET_RESUME_ALL = "com.sdm.speeddownloadmanager.widget.ACTION_RESUME_ALL"
        const val ACTION_WIDGET_REFRESH = "com.sdm.speeddownloadmanager.widget.ACTION_REFRESH"

        fun requestUpdate(context: Context) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val component = ComponentName(appContext, SpeedDownloadWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return

            val app = appContext as? SpeedDownloadApp ?: return
            app.appScope.launch(Dispatchers.IO) {
                runCatching {
                    val tasks = app.repository.getAllTasks()
                    val snapshot = DownloadWidgetStateBuilder.buildSnapshot(
                        tasks = tasks,
                        runtimeMetrics = app.repository.runtimeMetrics.value
                    )
                    val views = buildRemoteViews(appContext, snapshot)
                    for (id in ids) {
                        manager.updateAppWidget(id, views)
                    }
                }
            }
        }

        internal fun buildRemoteViews(
            context: Context,
            snapshot: DownloadWidgetSnapshot
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_sdm_downloads)

            if (snapshot.hasActiveDownloads) {
                views.setTextViewText(
                    R.id.widget_status_header,
                    context.getString(
                        R.string.widget_active_header,
                        snapshot.activeCount,
                        FormatUtils.formatSpeed(snapshot.totalSpeedBytesPerSec)
                    )
                )
                views.setTextViewText(
                    R.id.widget_primary_title,
                    snapshot.primaryFileName ?: context.getString(R.string.app_name)
                )
                views.setViewVisibility(R.id.widget_progress_bar, View.VISIBLE)
                views.setProgressBar(R.id.widget_progress_bar, 100, snapshot.primaryProgressPercent, false)
                views.setTextViewText(
                    R.id.widget_action_primary,
                    context.getString(R.string.widget_action_pause_all)
                )
                val pauseIntent = Intent(context, DownloadActionReceiver::class.java).apply {
                    action = DownloadActionReceiver.ACTION_PAUSE_ALL_FROM_NOTIFICATION
                }
                val pausePending = PendingIntent.getBroadcast(
                    context,
                    4101,
                    pauseIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.widget_action_primary, pausePending)
            } else {
                views.setTextViewText(
                    R.id.widget_status_header,
                    context.getString(R.string.widget_idle_title)
                )
                val subtitle = if (snapshot.pausedCount > 0 || snapshot.completedCount > 0) {
                    context.getString(
                        R.string.widget_paused_summary,
                        snapshot.pausedCount,
                        snapshot.completedCount
                    )
                } else {
                    context.getString(R.string.widget_idle_subtitle)
                }
                views.setTextViewText(R.id.widget_primary_title, subtitle)
                views.setViewVisibility(R.id.widget_progress_bar, View.GONE)

                if (snapshot.hasPausedOrFailedDownloads) {
                    views.setTextViewText(
                        R.id.widget_action_primary,
                        context.getString(R.string.widget_action_resume_all)
                    )
                    val resumeIntent = Intent(context, SpeedDownloadWidgetProvider::class.java).apply {
                        action = ACTION_WIDGET_RESUME_ALL
                    }
                    val resumePending = PendingIntent.getBroadcast(
                        context,
                        4102,
                        resumeIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    views.setOnClickPendingIntent(R.id.widget_action_primary, resumePending)
                } else {
                    views.setTextViewText(
                        R.id.widget_action_primary,
                        context.getString(R.string.widget_action_open_app)
                    )
                    views.setOnClickPendingIntent(
                        R.id.widget_action_primary,
                        createOpenAppPendingIntent(context)
                    )
                }
            }

            val openAppPending = createOpenAppPendingIntent(context)
            views.setOnClickPendingIntent(R.id.widget_root, openAppPending)
            views.setOnClickPendingIntent(R.id.widget_action_open, openAppPending)
            return views
        }

        private fun createOpenAppPendingIntent(context: Context): PendingIntent {
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            return PendingIntent.getActivity(
                context,
                4100,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
