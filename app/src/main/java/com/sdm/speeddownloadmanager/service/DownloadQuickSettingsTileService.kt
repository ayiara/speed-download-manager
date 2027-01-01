package com.sdm.speeddownloadmanager.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.sdm.speeddownloadmanager.MainActivity
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.widget.DownloadWidgetSnapshot
import com.sdm.speeddownloadmanager.widget.DownloadWidgetStateBuilder
import com.sdm.speeddownloadmanager.widget.SpeedDownloadWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class QuickSettingsTileAction {
    PAUSE_ALL,
    RESUME_ALL,
    OPEN_APP
}

data class QuickSettingsTilePresentation(
    val tileState: Int,
    val action: QuickSettingsTileAction
)

object QuickSettingsTileStateResolver {
    fun resolve(snapshot: DownloadWidgetSnapshot): QuickSettingsTilePresentation {
        return when {
            snapshot.hasActiveDownloads -> QuickSettingsTilePresentation(
                tileState = Tile.STATE_ACTIVE,
                action = QuickSettingsTileAction.PAUSE_ALL
            )
            snapshot.hasPausedOrFailedDownloads -> QuickSettingsTilePresentation(
                tileState = Tile.STATE_INACTIVE,
                action = QuickSettingsTileAction.RESUME_ALL
            )
            else -> QuickSettingsTilePresentation(
                tileState = Tile.STATE_INACTIVE,
                action = QuickSettingsTileAction.OPEN_APP
            )
        }
    }
}

/**
 * Android Quick Settings Tile allowing instant status visibility (active count & speed)
 * and 1-tap Pause All / Resume All / Open Speed Download Manager from the system Quick Settings panel.
 */
class DownloadQuickSettingsTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val app = applicationContext as? SpeedDownloadApp ?: return
        app.appScope.launch(Dispatchers.IO) {
            val tasks = app.repository.getAllTasks()
            val snapshot = DownloadWidgetStateBuilder.buildSnapshot(
                tasks = tasks,
                runtimeMetrics = app.repository.runtimeMetrics.value
            )
            val presentation = QuickSettingsTileStateResolver.resolve(snapshot)
            when (presentation.action) {
                QuickSettingsTileAction.PAUSE_ALL -> {
                    val sent = DownloadForegroundService.trySendControlIntent(
                        applicationContext,
                        DownloadForegroundService.ACTION_PAUSE_ALL,
                        -1L
                    )
                    if (!sent) {
                        DownloadForegroundService.performOfflinePauseAll(app)
                    }
                    SpeedDownloadWidgetProvider.requestUpdate(applicationContext)
                    refreshTileState()
                }

                QuickSettingsTileAction.RESUME_ALL -> {
                    val started = runCatching {
                        DownloadForegroundService.startAll(applicationContext)
                    }.isSuccess
                    if (started) {
                        SpeedDownloadWidgetProvider.requestUpdate(applicationContext)
                        refreshTileState()
                    } else {
                        withContext(Dispatchers.Main) {
                            openMainAppAndCollapse()
                        }
                    }
                }

                QuickSettingsTileAction.OPEN_APP -> {
                    withContext(Dispatchers.Main) {
                        openMainAppAndCollapse()
                    }
                }
            }
        }
    }

    private fun refreshTileState() {
        val app = applicationContext as? SpeedDownloadApp ?: return
        app.appScope.launch(Dispatchers.IO) {
            val tasks = runCatching { app.repository.getAllTasks() }.getOrDefault(emptyList())
            val snapshot = DownloadWidgetStateBuilder.buildSnapshot(
                tasks = tasks,
                runtimeMetrics = app.repository.runtimeMetrics.value
            )
            val presentation = QuickSettingsTileStateResolver.resolve(snapshot)
            val subtitle = when {
                snapshot.hasActiveDownloads -> getString(
                    R.string.qs_tile_subtitle_active,
                    snapshot.activeCount,
                    FormatUtils.formatSpeed(snapshot.totalSpeedBytesPerSec)
                )
                snapshot.pausedCount > 0 -> getString(
                    R.string.qs_tile_subtitle_paused,
                    snapshot.pausedCount
                )
                else -> getString(R.string.qs_tile_subtitle_idle)
            }
            withContext(Dispatchers.Main) {
                val tile = qsTile ?: return@withContext
                tile.state = presentation.tileState
                tile.label = getString(R.string.qs_tile_label)
                tile.subtitle = subtitle
                tile.updateTile()
            }
        }
    }

    private fun openMainAppAndCollapse() {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val wrapper = androidx.core.service.quicksettings.PendingIntentActivityWrapper(
            this,
            4200,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            false
        )
        androidx.core.service.quicksettings.TileServiceCompat.startActivityAndCollapse(this, wrapper)
    }
}
