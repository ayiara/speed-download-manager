package com.sdm.speeddownloadmanager.engine

import android.content.Context
import android.os.StatFs
import android.system.ErrnoException
import android.system.OsConstants
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.util.LocaleHelper
import java.io.File

object StorageSpaceGuard {

    fun isNoSpaceLeftError(throwable: Throwable?): Boolean {
        var current = throwable
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is ErrnoException && current.errno == OsConstants.ENOSPC) {
                return true
            }
            val msg = current.message
            if (!msg.isNullOrBlank()) {
                if (msg.contains("No space left", ignoreCase = true) ||
                    msg.contains("ENOSPC", ignoreCase = true) ||
                    msg.contains("not enough space", ignoreCase = true)
                ) {
                    return true
                }
            }
            current = current.cause
            depth++
        }
        return false
    }

    fun buildStorageFullException(context: Context): NonRetryableDownloadException {
        val localized = LocaleHelper.wrapContext(context.applicationContext)
        return NonRetryableDownloadException(localized.getString(R.string.error_storage_full))
    }

    fun rethrowIfNoSpace(context: Context, throwable: Throwable) {
        if (isNoSpaceLeftError(throwable)) {
            throw buildStorageFullException(context)
        }
    }

    fun ensureSufficientSpace(
        context: Context,
        targetDir: File,
        requiredBytes: Long
    ) {
        if (requiredBytes <= 0L) return

        val existingDir = resolveExistingAncestor(targetDir) ?: return
        val availableBytes = runCatching {
            StatFs(existingDir.absolutePath).availableBytes
        }.getOrNull() ?: return

        if (availableBytes < requiredBytes) {
            val localized = LocaleHelper.wrapContext(context.applicationContext)
            throw NonRetryableDownloadException(
                localized.getString(
                    R.string.error_insufficient_storage,
                    FormatUtils.formatBytes(requiredBytes),
                    FormatUtils.formatBytes(availableBytes)
                )
            )
        }
    }

    private fun resolveExistingAncestor(dir: File): File? {
        var cursor: File? = dir
        while (cursor != null) {
            if (cursor.exists() && cursor.isDirectory) {
                return cursor
            }
            cursor = cursor.parentFile
        }
        return null
    }

    private const val MAX_CAUSE_DEPTH = 10
}
