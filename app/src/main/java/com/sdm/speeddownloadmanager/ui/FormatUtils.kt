package com.sdm.speeddownloadmanager.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.os.ConfigurationCompat
import com.sdm.speeddownloadmanager.util.LocaleHelper
import java.util.Locale

object FormatUtils {

    private fun isIndonesianLocale(locale: Locale): Boolean {
        val lang = locale.language.lowercase(Locale.US)
        return lang == "id" || lang == "in"
    }

    @Composable
    fun currentLocale(): Locale =
        ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.US

    fun resolveLocale(context: Context): Locale = LocaleHelper.resolveActiveLocale(context)

    fun formatBytes(bytes: Long, locale: Locale = Locale.US): String {
        if (bytes < 0L) return if (isIndonesianLocale(locale)) "Tidak diketahui" else "Unknown"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        val kbPerSec = bytesPerSec / 1024.0
        if (kbPerSec < 1024.0) {
            return String.format(Locale.US, "%.1f KB/s", kbPerSec)
        }
        val mbPerSec = kbPerSec / 1024.0
        return String.format(Locale.US, "%.2f MB/s", mbPerSec)
    }

    fun formatSpeedLimitKBps(kbPerSec: Int): String {
        if (kbPerSec <= 0) return "0 KB/s"
        return if (kbPerSec >= 1024) {
            val mbPerSec = kbPerSec / 1024.0
            if (kbPerSec % 1024 == 0) {
                "${kbPerSec / 1024} MB/s"
            } else {
                String.format(Locale.US, "%.1f MB/s", mbPerSec)
            }
        } else {
            "$kbPerSec KB/s"
        }
    }

    fun formatEta(etaSeconds: Long?, locale: Locale = Locale.US): String {
        if (etaSeconds == null || etaSeconds < 0L) return "--"
        val secUnit = if (isIndonesianLocale(locale)) "d" else "s"
        val hourUnit = if (isIndonesianLocale(locale)) "j" else "h"
        if (etaSeconds < 60L) return "$etaSeconds$secUnit"
        val minutes = etaSeconds / 60L
        val seconds = etaSeconds % 60L
        if (minutes < 60L) return "${minutes}m $seconds$secUnit"
        val hours = minutes / 60L
        val remMinutes = minutes % 60L
        return "$hours$hourUnit ${remMinutes}m"
    }

    fun formatDuration(totalSeconds: Double, locale: Locale = Locale.US): String {
        val secs = totalSeconds.toLong().coerceAtLeast(0L)
        if (secs <= 0L) return if (isIndonesianLocale(locale)) "Tidak diketahui" else "Unknown"
        val secUnit = if (isIndonesianLocale(locale)) "d" else "s"
        val hourUnit = if (isIndonesianLocale(locale)) "j" else "h"
        val hours = secs / 3600L
        val minutes = (secs % 3600L) / 60L
        val remSeconds = secs % 60L
        return when {
            hours > 0L -> String.format(Locale.US, "%d%s %02dm %02d%s", hours, hourUnit, minutes, remSeconds, secUnit)
            minutes > 0L -> String.format(Locale.US, "%dm %02d%s", minutes, remSeconds, secUnit)
            else -> "$remSeconds$secUnit"
        }
    }

    /**
     * Formats seconds as MM:SS (or HH:MM:SS when >= 1 hour) for Smart Trim timestamps.
     */
    fun formatTimestamp(seconds: Double): String {
        val totalSecs = seconds.toLong().coerceAtLeast(0L)
        val hours = totalSecs / 3600L
        val minutes = (totalSecs % 3600L) / 60L
        val remSeconds = totalSecs % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, remSeconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, remSeconds)
        }
    }

    fun calculatePercent(downloadedBytes: Long, totalBytes: Long): Int {
        if (totalBytes <= 0L) return 0
        return ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
    }

    fun isValidHttpUrl(input: String): Boolean {
        val trimmed = input.trim()
        return (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)) &&
            trimmed.length > 10 &&
            !trimmed.contains(" ")
    }

    fun isZipUrl(url: String): Boolean {
        val cleanPath = url.trim()
            .substringBefore('#')
            .substringBefore('?')
            .lowercase(Locale.US)
        return cleanPath.endsWith(".zip")
    }
}
