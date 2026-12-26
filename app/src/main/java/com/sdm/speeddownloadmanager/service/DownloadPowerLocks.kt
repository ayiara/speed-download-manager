package com.sdm.speeddownloadmanager.service

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import com.sdm.speeddownloadmanager.util.AppLog

/**
 * Safe, timeout-bounded holder for `PARTIAL_WAKE_LOCK` and `WifiLock` scoped strictly to
 * active background transfers so CPU Doze / Wi-Fi power-save does not stall active downloads.
 */
internal class DownloadPowerLocks(
    context: Context,
    private val tagPrefix: String
) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun acquireOrRefresh() {
        synchronized(lock) {
            runCatching {
                val wl = wakeLock ?: (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$tagPrefix:DownloadWakeLock")
                    ?.apply { setReferenceCounted(false) }
                    ?.also { wakeLock = it }
                // Acquire with a bounded safety timeout so a crash/bug can never leak a wake lock forever.
                wl?.acquire(WAKE_LOCK_TIMEOUT_MS)
            }.onFailure { e ->
                AppLog.w(TAG, "Unable to acquire PARTIAL_WAKE_LOCK ($tagPrefix): ${e.message}")
            }

            runCatching {
                val wfl = wifiLock ?: (appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                    ?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "$tagPrefix:DownloadWifiLock")
                    ?.apply { setReferenceCounted(false) }
                    ?.also { wifiLock = it }
                if (wfl != null && !wfl.isHeld) {
                    wfl.acquire()
                }
            }.onFailure { e ->
                AppLog.w(TAG, "Unable to acquire WifiLock ($tagPrefix): ${e.message}")
            }
        }
    }

    fun release() {
        synchronized(lock) {
            runCatching {
                wakeLock?.let { wl ->
                    if (wl.isHeld) {
                        wl.release()
                    }
                }
            }.onFailure { e ->
                AppLog.w(TAG, "Unable to release PARTIAL_WAKE_LOCK ($tagPrefix): ${e.message}")
            }
            runCatching {
                wifiLock?.let { wfl ->
                    if (wfl.isHeld) {
                        wfl.release()
                    }
                }
            }.onFailure { e ->
                AppLog.w(TAG, "Unable to release WifiLock ($tagPrefix): ${e.message}")
            }
        }
    }

    companion object {
        private const val TAG = "SDM_POWER_LOCKS"
        private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1000L // 30 minutes safety ceiling
    }
}
