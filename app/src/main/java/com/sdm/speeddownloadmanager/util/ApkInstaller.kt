package com.sdm.speeddownloadmanager.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest

/**
 * Result of attempting to launch the Android package installer for a downloaded APK.
 */
sealed interface ApkInstallResult {
    data object Launched : ApkInstallResult
    data object PermissionRequired : ApkInstallResult
    data object InvalidFile : ApkInstallResult
    data class LaunchFailed(val cause: Throwable? = null) : ApkInstallResult
}

/**
 * Handles stale APK cleanup, install-unknown-apps permission verification,
 * package/signature compatibility checks, and launching `Intent.ACTION_VIEW` via `FileProvider`
 * for in-app updates.
 */
object ApkInstaller {

    private const val TAG = "SDM_APK_INSTALLER"
    const val UPDATES_CACHE_SUBDIR = "updates"
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    fun getUpdatesDir(context: Context): File {
        val dir = File(context.cacheDir, UPDATES_CACHE_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * Deletes any stale `.apk` or partial `.part` files inside `cacheDir/updates/`
     * before starting a fresh update download.
     */
    fun cleanupStaleApks(context: Context): Int {
        val dir = File(context.cacheDir, UPDATES_CACHE_SUBDIR)
        if (!dir.exists() || !dir.isDirectory) return 0

        var removed = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".apk", ignoreCase = true) ||
                    file.name.endsWith(".part", ignoreCase = true))
            ) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    removed++
                }
            }
        }
        if (removed > 0) {
            AppLog.d(TAG, "Cleaned up $removed stale update file(s) from cacheDir/$UPDATES_CACHE_SUBDIR")
        }
        return removed
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return runCatching {
            context.packageManager.canRequestPackageInstalls()
        }.getOrDefault(false)
    }

    fun buildUnknownSourcesSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun openUnknownSourcesSettings(context: Context): Boolean {
        return runCatching {
            context.startActivity(buildUnknownSourcesSettingsIntent(context))
            true
        }.onFailure { e ->
            AppLog.w(TAG, "Failed to open unknown app sources settings", e)
        }.getOrDefault(false)
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val authority = "${context.packageName}.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun install(context: Context, apkFile: File): ApkInstallResult {
        if (!apkFile.exists() || !apkFile.isFile || apkFile.length() <= 0L) {
            AppLog.w(TAG, "APK file missing or empty: ${apkFile.absolutePath}")
            return ApkInstallResult.InvalidFile
        }

        if (!isArchiveCompatibleWithInstalledApp(context, apkFile)) {
            AppLog.w(TAG, "APK package or signing certificate mismatch: ${apkFile.absolutePath}")
            return ApkInstallResult.InvalidFile
        }

        if (!canRequestPackageInstalls(context)) {
            AppLog.d(TAG, "REQUEST_INSTALL_PACKAGES not yet granted; prompting user")
            return ApkInstallResult.PermissionRequired
        }

        return runCatching {
            val intent = buildInstallIntent(context, apkFile)
            context.startActivity(intent)
            ApkInstallResult.Launched
        }.getOrElse { error ->
            AppLog.w(TAG, "Failed to launch APK installer", error)
            ApkInstallResult.LaunchFailed(error)
        }
    }

    private fun isArchiveCompatibleWithInstalledApp(context: Context, apkFile: File): Boolean {
        return runCatching {
            val pm = context.packageManager
            val archiveInfo = getArchivePackageInfoWithSignatures(pm, apkFile.absolutePath)
                ?: return@runCatching true // Non-parsed archive (e.g., unit test stubs) handled by system installer
            val installedInfo = getInstalledPackageInfoWithSignatures(pm, context.packageName)
            verifyApkSignatureCompatibility(
                archivePackageName = archiveInfo.packageName,
                installedPackageName = context.packageName,
                archiveSignerDigests = extractSignerSha256Digests(archiveInfo),
                installedSignerDigests = installedInfo?.let(::extractSignerSha256Digests).orEmpty()
            )
        }.getOrDefault(true)
    }

    internal fun verifyApkSignatureCompatibility(
        archivePackageName: String?,
        installedPackageName: String,
        archiveSignerDigests: Set<String>,
        installedSignerDigests: Set<String>
    ): Boolean {
        if (!archivePackageName.isNullOrBlank() && archivePackageName != installedPackageName) {
            return false
        }
        if (archiveSignerDigests.isNotEmpty() && installedSignerDigests.isNotEmpty()) {
            return archiveSignerDigests.any { it in installedSignerDigests }
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfoWithSignatures(pm: PackageManager, apkPath: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkPath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfoWithSignatures(pm: PackageManager, packageName: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSignerSha256Digests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                null
            }
        } else {
            info.signatures
        } ?: return emptySet()

        val md = MessageDigest.getInstance("SHA-256")
        return signatures.mapTo(linkedSetOf()) { sig ->
            md.reset()
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
}
