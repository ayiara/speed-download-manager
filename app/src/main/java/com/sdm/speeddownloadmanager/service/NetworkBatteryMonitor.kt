package com.sdm.speeddownloadmanager.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import com.sdm.speeddownloadmanager.util.AppLog
import java.util.concurrent.atomic.AtomicBoolean

data class NetworkBatterySnapshot(
    val isConnected: Boolean,
    val isWifi: Boolean,
    val batteryPercent: Int,
    val isCharging: Boolean
) {
    val isLowBatteryUnplugged: Boolean
        get() = batteryPercent in 0..LOW_BATTERY_THRESHOLD && !isCharging

    companion object {
        const val LOW_BATTERY_THRESHOLD = 15
    }
}

class NetworkBatteryMonitor(
    private val context: Context,
    private val onStateChanged: (NetworkBatterySnapshot) -> Unit
) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val isRegistered = AtomicBoolean(false)
    private val snapshotLock = Any()

    @Volatile
    private var lastSnapshot: NetworkBatterySnapshot = queryCurrentSnapshot()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshNetworkAndNotify()
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities
        ) {
            refreshNetworkAndNotify()
        }

        override fun onLost(network: Network) {
            refreshNetworkAndNotify()
        }

        override fun onUnavailable() {
            refreshNetworkAndNotify()
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val batteryState = parseBatteryIntent(intent)
            updateSnapshotLocked { current ->
                current.copy(
                    batteryPercent = batteryState.first,
                    isCharging = batteryState.second
                )
            }
        }
    }

    fun start() {
        if (!isRegistered.compareAndSet(false, true)) return

        synchronized(snapshotLock) {
            lastSnapshot = queryCurrentSnapshot()
        }

        runCatching {
            connectivityManager.registerDefaultNetworkCallback(networkCallback)
        }.onFailure { e ->
            AppLog.w(TAG, "Gagal mendaftarkan NetworkCallback", e)
        }

        runCatching {
            ContextCompat.registerReceiver(
                context,
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.onFailure { e ->
            AppLog.w(TAG, "Gagal mendaftarkan batteryReceiver", e)
        }
    }

    fun stop() {
        if (!isRegistered.compareAndSet(true, false)) return

        runCatching {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        }.onFailure { e ->
            AppLog.w(TAG, "Gagal melepas NetworkCallback", e)
        }

        runCatching {
            context.unregisterReceiver(batteryReceiver)
        }.onFailure { e ->
            AppLog.w(TAG, "Gagal melepas batteryReceiver", e)
        }
    }

    fun currentSnapshot(): NetworkBatterySnapshot {
        val fresh = queryCurrentSnapshot()
        synchronized(snapshotLock) {
            lastSnapshot = fresh
        }
        return fresh
    }

    private fun refreshNetworkAndNotify() {
        val (isConnected, isWifi) = queryNetworkState()
        updateSnapshotLocked { current ->
            current.copy(
                isConnected = isConnected,
                isWifi = isWifi
            )
        }
    }

    private fun updateSnapshotLocked(
        transform: (NetworkBatterySnapshot) -> NetworkBatterySnapshot
    ) {
        val changedSnapshot: NetworkBatterySnapshot? = synchronized(snapshotLock) {
            val previous = lastSnapshot
            val updated = transform(previous)
            if (updated != previous) {
                lastSnapshot = updated
                updated
            } else {
                null
            }
        }
        if (changedSnapshot != null) {
            AppLog.d(
                TAG,
                "State berubah: connected=${changedSnapshot.isConnected}, wifi=${changedSnapshot.isWifi}, " +
                    "battery=${changedSnapshot.batteryPercent}%, charging=${changedSnapshot.isCharging}"
            )
            onStateChanged(changedSnapshot)
        }
    }

    private fun queryCurrentSnapshot(): NetworkBatterySnapshot {
        val (isConnected, isWifi) = queryNetworkState()
        val (batteryPercent, isCharging) = queryBatteryState()
        return NetworkBatterySnapshot(
            isConnected = isConnected,
            isWifi = isWifi,
            batteryPercent = batteryPercent,
            isCharging = isCharging
        )
    }

    private fun queryNetworkState(): Pair<Boolean, Boolean> {
        return runCatching {
            val activeNetwork = connectivityManager.activeNetwork ?: return false to false
            val caps = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false to false
            val connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val wifi = connected && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            connected to wifi
        }.getOrElse { false to false }
    }

    private fun queryBatteryState(): Pair<Int, Boolean> {
        val stickyIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        return parseBatteryIntent(stickyIntent)
    }

    private fun parseBatteryIntent(intent: Intent?): Pair<Int, Boolean> {
        if (intent == null) return 100 to false
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) {
            ((level * 100) / scale).coerceIn(0, 100)
        } else {
            100
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0
        return percent to isCharging
    }

    companion object {
        private const val TAG = "SDM_MONITOR"
    }
}
