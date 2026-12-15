package com.sdm.speeddownloadmanager.util

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [CrossPlatformFileProviderShadow::class])
class ApkInstallerTest {

    private lateinit var app: Application
    private lateinit var updatesDir: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        updatesDir = ApkInstaller.getUpdatesDir(app)
        updatesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    @After
    fun tearDown() {
        updatesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    @Test
    fun manifest_declaresRequestInstallPackagesAndFileProviderWithMatchingAuthority() {
        val packageInfo = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS or PackageManager.GET_META_DATA
        )

        val permissions = packageInfo.requestedPermissions?.toList().orEmpty()
        assertTrue(
            "AndroidManifest.xml must declare REQUEST_INSTALL_PACKAGES",
            Manifest.permission.REQUEST_INSTALL_PACKAGES in permissions
        )

        val providers = packageInfo.providers?.toList().orEmpty()
        val fileProvider = providers.firstOrNull { it.name == FileProvider::class.java.name }
        assertNotNull("AndroidManifest.xml must declare androidx.core.content.FileProvider", fileProvider)
        assertEquals(
            "${app.packageName}.fileprovider",
            fileProvider!!.authority
        )
        assertFalse("FileProvider must not be exported", fileProvider.exported)
        assertTrue("FileProvider must grantUriPermissions", fileProvider.grantUriPermissions)
        assertEquals(
            R.xml.file_paths,
            fileProvider.metaData?.getInt("android.support.FILE_PROVIDER_PATHS")
        )
    }

    @Test
    fun filePathsXml_exposesUpdatesCacheSubdirMatchingApkInstaller() {
        val filePathsFile = resolveFilePathsXml()
        assertTrue("Expected res/xml/file_paths.xml to exist", filePathsFile.exists())

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(filePathsFile)
        val cachePaths = doc.getElementsByTagName("cache-path")
        var matchesUpdatesDir = false
        for (i in 0 until cachePaths.length) {
            val node = cachePaths.item(i)
            val pathAttr = node.attributes?.getNamedItem("path")?.nodeValue?.trim('/')
            if (pathAttr == ApkInstaller.UPDATES_CACHE_SUBDIR) {
                matchesUpdatesDir = true
                break
            }
        }
        assertTrue(
            "res/xml/file_paths.xml must expose cache-path for '${ApkInstaller.UPDATES_CACHE_SUBDIR}/'",
            matchesUpdatesDir
        )

        assertTrue(
            "CrossPlatformFileProviderShadow must be able to evict FileProvider.sCache between tests",
            CrossPlatformFileProviderShadow.clearFileProviderCache("${app.packageName}.fileprovider")
        )

        // Verify FileProvider.getUriForFile resolves a real file inside ApkInstaller.getUpdatesDir(app)
        val apkFile = File(updatesDir, "SpeedDownloadManager-1.1.0.apk").apply {
            writeBytes(ByteArray(128) { 0x5A })
        }
        val installIntent = ApkInstaller.buildInstallIntent(app, apkFile)
        val uri = installIntent.data
        assertNotNull("FileProvider must produce a content URI", uri)
        assertEquals("content", uri!!.scheme)
        assertEquals("${app.packageName}.fileprovider", uri.authority)
        assertTrue(
            "URI path must reference the downloaded APK file: ${uri.path}",
            uri.path.orEmpty().endsWith("SpeedDownloadManager-1.1.0.apk")
        )
    }

    @Test
    fun permissionBranching_whenUnknownSourcesNotGranted_returnsPermissionRequiredAndBuildsSettingsIntent() {
        Shadows.shadowOf(app.packageManager).setCanRequestPackageInstalls(false)

        val apkFile = File(updatesDir, "update.apk").apply {
            writeBytes(ByteArray(256) { 0x11 })
        }

        assertFalse(ApkInstaller.canRequestPackageInstalls(app))
        val result = ApkInstaller.install(app, apkFile)
        assertEquals(ApkInstallResult.PermissionRequired, result)
        assertNull(
            "Must NOT launch ACTION_VIEW when install permission is missing",
            Shadows.shadowOf(app).nextStartedActivity
        )

        val settingsIntent = ApkInstaller.buildUnknownSourcesSettingsIntent(app)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settingsIntent.action)
        assertEquals(Uri.parse("package:${app.packageName}"), settingsIntent.data)
        assertTrue(
            "Settings intent must include FLAG_ACTIVITY_NEW_TASK",
            (settingsIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0
        )
    }

    @Test
    fun permissionBranching_whenUnknownSourcesGranted_launchesActionViewWithApkMimeAndFlags() {
        Shadows.shadowOf(app.packageManager).setCanRequestPackageInstalls(true)

        val apkFile = File(updatesDir, "SpeedDownloadManager-1.1.0.apk").apply {
            writeBytes(ByteArray(512) { 0x22 })
        }

        assertTrue(ApkInstaller.canRequestPackageInstalls(app))
        val result = ApkInstaller.install(app, apkFile)
        assertEquals(ApkInstallResult.Launched, result)

        val launched = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected ACTION_VIEW install intent to be launched", launched)
        assertEquals(Intent.ACTION_VIEW, launched.action)
        assertEquals(ApkInstaller.APK_MIME_TYPE, launched.type)
        assertEquals("content", launched.data?.scheme)
        assertEquals("${app.packageName}.fileprovider", launched.data?.authority)
        assertTrue(
            "Install intent must include FLAG_GRANT_READ_URI_PERMISSION",
            (launched.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
        )
        assertTrue(
            "Install intent must include FLAG_ACTIVITY_NEW_TASK",
            (launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0
        )
    }

    @Test
    fun install_rejectsMissingOrZeroByteApkWithoutLaunchingIntent() {
        Shadows.shadowOf(app.packageManager).setCanRequestPackageInstalls(true)

        val missingFile = File(updatesDir, "nonexistent.apk")
        assertEquals(ApkInstallResult.InvalidFile, ApkInstaller.install(app, missingFile))

        val emptyFile = File(updatesDir, "empty.apk").apply { createNewFile() }
        assertEquals(ApkInstallResult.InvalidFile, ApkInstaller.install(app, emptyFile))
        assertNull(Shadows.shadowOf(app).nextStartedActivity)
    }

    @Test
    fun cleanupStaleApks_deletesOnlyApkAndPartFilesInUpdatesCacheDir() {
        val oldApk = File(updatesDir, "old-1.0.0.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val partialApk = File(updatesDir, "partial.apk.part").apply { writeBytes(byteArrayOf(4, 5)) }
        val unrelated = File(updatesDir, "notes.txt").apply { writeText("keep") }

        val removed = ApkInstaller.cleanupStaleApks(app)

        assertEquals(2, removed)
        assertFalse(oldApk.exists())
        assertFalse(partialApk.exists())
        assertTrue(unrelated.exists())
    }

    private fun resolveFilePathsXml(): File {
        val candidates = listOf(
            File("src/main/res/xml/file_paths.xml"),
            File("app/src/main/res/xml/file_paths.xml")
        )
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
    }
}
