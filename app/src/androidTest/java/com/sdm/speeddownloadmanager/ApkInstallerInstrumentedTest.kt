package com.sdm.speeddownloadmanager

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.util.ApkInstaller
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ApkInstallerInstrumentedTest {

    @Test
    fun cleanupStaleApks_removesDummyApkAndPartFilesOnRealDevice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val updatesDir = ApkInstaller.getUpdatesDir(context)
        val stamp = System.currentTimeMillis()
        val staleApk = File(updatesDir, "sdm_test_stale_$stamp.apk")
        val stalePart = File(updatesDir, "sdm_test_stale_$stamp.apk.part")
        val keepFile = File(updatesDir, "sdm_test_keep_$stamp.txt")

        try {
            staleApk.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
            stalePart.writeBytes(byteArrayOf(0x01, 0x02, 0x03))
            keepFile.writeText("do-not-delete")

            val removed = ApkInstaller.cleanupStaleApks(context)

            assertTrue("Expected at least 2 stale files cleaned up, got $removed", removed >= 2)
            assertFalse("Stale .apk file must be deleted", staleApk.exists())
            assertFalse("Stale .part file must be deleted", stalePart.exists())
            assertTrue("Non-APK/part file must remain untouched", keepFile.exists())
        } finally {
            staleApk.delete()
            stalePart.delete()
            keepFile.delete()
        }
    }

    @Test
    fun realFileProviderAndApkInstallerIntents_resolveAndReadCleanlyOnDevice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val updatesDir = ApkInstaller.getUpdatesDir(context)
        val stamp = System.currentTimeMillis()
        val dummyApk = File(updatesDir, "sdm_android_test_update_$stamp.apk")
        val payload = ByteArray(1024) { idx -> ((idx * 13 + 5) and 0xFF).toByte() }

        try {
            dummyApk.writeBytes(payload)

            // 1. Verify real Android FileProvider produces a valid, readable content:// URI
            val authority = "${context.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(context, authority, dummyApk)
            assertEquals("content", contentUri.scheme)
            assertEquals(authority, contentUri.authority)

            context.contentResolver.openAssetFileDescriptor(contentUri, "r").use { afd ->
                assertNotNull("ContentResolver must open AssetFileDescriptor for FileProvider URI", afd)
                assertEquals(payload.size.toLong(), afd!!.length)
                val readBack = afd.createInputStream().use { it.readBytes() }
                assertArrayEquals(payload, readBack)
            }

            // 2. Verify ApkInstaller.buildInstallIntent constructs valid ACTION_VIEW intent resolvable on device
            val installIntent = ApkInstaller.buildInstallIntent(context, dummyApk)
            assertEquals(Intent.ACTION_VIEW, installIntent.action)
            assertEquals(ApkInstaller.APK_MIME_TYPE, installIntent.type)
            assertEquals(contentUri, installIntent.data)
            assertTrue(
                "Install intent must set FLAG_GRANT_READ_URI_PERMISSION",
                (installIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
            )
            assertTrue(
                "Install intent must set FLAG_ACTIVITY_NEW_TASK",
                (installIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0
            )
            assertNotNull(
                "Android Package Installer must resolve ACTION_VIEW for APK MIME on device",
                context.packageManager.resolveActivity(installIntent, 0)
            )

            // 3. Verify ApkInstaller.buildUnknownSourcesSettingsIntent resolves on device
            val settingsIntent = ApkInstaller.buildUnknownSourcesSettingsIntent(context)
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settingsIntent.action)
            assertEquals(Uri.parse("package:${context.packageName}"), settingsIntent.data)
            assertTrue(
                "Unknown sources settings intent must set FLAG_ACTIVITY_NEW_TASK",
                (settingsIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0
            )
            assertNotNull(
                "Settings app must resolve ACTION_MANAGE_UNKNOWN_APP_SOURCES on device",
                context.packageManager.resolveActivity(settingsIntent, 0)
            )
        } finally {
            dummyApk.delete()
            assertFalse("Temporary dummy APK must be deleted", dummyApk.exists())
        }
    }
}
