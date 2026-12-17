package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YtDlpInstallerTest {

    private lateinit var app: Application
    private lateinit var tempFilesDir: File
    private lateinit var tempCacheDir: File
    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        tempFilesDir = Files.createTempDirectory("sdm_ytdlp_installer_test").toFile()
        tempCacheDir = Files.createTempDirectory("sdm_ytdlp_cache_test").toFile()
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient.Builder().build()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        runCatching { tempFilesDir.deleteRecursively() }
        runCatching { tempCacheDir.deleteRecursively() }
    }

    @Test
    fun installOrUpdate_downloadsStreamsProgressVerifiesSha256AndPersistsVersion() = runBlocking {
        val payload = buildFakeYtDlpZipImport(version = "2026.03.17", paddingBytes = 256 * 1024)
        val expectedSha = sha256Hex(payload)
        val checksumsText = """
            aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  yt-dlp.exe
            $expectedSha  yt-dlp
            bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb  yt-dlp_linux
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(checksumsText))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload))
                .setHeader("Content-Length", payload.size.toString())
        )

        val fakeNow = 1_770_000_000_000L
        val installer = YtDlpInstaller(
            context = app,
            clientProvider = { httpClient },
            baseDownloadUrl = server.url("/releases/latest/download/").toString(),
            filesDirProvider = { tempFilesDir },
            clockProvider = { fakeNow }
        )

        assertEquals(YtDlpInstallState.NotInstalled, installer.getStatus())
        assertNull(installer.getInstalledVersion())

        val observedStates = CopyOnWriteArrayList<YtDlpInstallState>()
        val collectorJob = launch(Dispatchers.Unconfined) {
            installer.state.collect { observedStates.add(it) }
        }

        val result = installer.installOrUpdate()
        collectorJob.cancel()

        assertTrue("Expected installOrUpdate to succeed, got $result", result.isSuccess)
        assertEquals("2026.03.17", result.getOrNull())
        assertTrue(
            "Expected Checking state to be emitted, got $observedStates",
            observedStates.any { it is YtDlpInstallState.Checking }
        )
        val downloadingStates = observedStates.filterIsInstance<YtDlpInstallState.Downloading>()
        assertTrue(
            "Expected Downloading progress states to be emitted, got $observedStates",
            downloadingStates.isNotEmpty()
        )
        assertTrue(
            "Expected final Downloading state to reach total bytes",
            downloadingStates.last().downloadedBytes == payload.size.toLong()
        )
        assertTrue(
            "Expected Verifying state to be emitted, got $observedStates",
            observedStates.any { it is YtDlpInstallState.Verifying }
        )

        val finalState = installer.state.value
        assertTrue("Expected Ready state, got $finalState", finalState is YtDlpInstallState.Ready)
        finalState as YtDlpInstallState.Ready
        assertEquals("2026.03.17", finalState.version)
        assertEquals(fakeNow, finalState.installedAtEpochMs)

        // Verify installed file content and read-only status
        val scriptFile = installer.getInstalledScriptFile()
        assertTrue("Expected script file to exist", scriptFile != null && scriptFile.isFile)
        assertArrayEquals(payload, scriptFile!!.readBytes())
        assertFalse("Installed yt-dlp should be read-only", scriptFile.canWrite())

        // Verify a fresh installer instance restores Ready state instantly from disk metadata
        val freshInstaller = YtDlpInstaller(
            context = app,
            clientProvider = { httpClient },
            baseDownloadUrl = server.url("/releases/latest/download/").toString(),
            filesDirProvider = { tempFilesDir }
        )
        assertEquals("2026.03.17", freshInstaller.getInstalledVersion())
        val restored = freshInstaller.getStatus()
        assertTrue(restored is YtDlpInstallState.Ready)
        assertEquals(fakeNow, (restored as YtDlpInstallState.Ready).installedAtEpochMs)
    }

    @Test
    fun installOrUpdate_rejectsCorruptedSha256AndPreservesPreviousInstallation() = runBlocking {
        val validV1 = buildFakeYtDlpZipImport(version = "2026.03.10", paddingBytes = 64 * 1024)
        val validV1Sha = sha256Hex(validV1)

        server.enqueue(MockResponse().setResponseCode(200).setBody("$validV1Sha  yt-dlp\n"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(validV1)))

        val installer = YtDlpInstaller(
            context = app,
            clientProvider = { httpClient },
            baseDownloadUrl = server.url("/releases/latest/download/").toString(),
            filesDirProvider = { tempFilesDir },
            clockProvider = { 1_770_000_111_000L }
        )

        assertTrue(installer.installOrUpdate().isSuccess)
        assertEquals("2026.03.10", installer.getInstalledVersion())

        // Now serve a mismatched SHA-256 for v2 (corrupted download)
        val expectedV2Sha = "f".repeat(64)
        val corruptedBytes = buildFakeYtDlpZipImport(version = "2026.04.01", paddingBytes = 32 * 1024)
        server.enqueue(MockResponse().setResponseCode(200).setBody("$expectedV2Sha  yt-dlp\n"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(corruptedBytes)))

        val updateResult = installer.installOrUpdate(force = true)
        assertTrue("Expected corrupted download to fail", updateResult.isFailure)
        assertTrue(
            "Expected SecurityException on SHA-256 mismatch, got ${updateResult.exceptionOrNull()}",
            updateResult.exceptionOrNull() is SecurityException
        )

        val errorState = installer.state.value
        assertTrue("Expected Error state, got $errorState", errorState is YtDlpInstallState.Error)
        assertTrue((errorState as YtDlpInstallState.Error).retryable)

        // Verify atomic rollback: previous valid v1 binary & metadata are completely untouched
        val scriptFile = installer.getInstalledScriptFile()!!
        assertArrayEquals(validV1, scriptFile.readBytes())
        assertEquals("2026.03.10", installer.getInstalledVersion())

        // Verify no leftover temp files remain
        val ytdlpDir = File(tempFilesDir, "ytdlp")
        val tmpLeftovers = ytdlpDir.listFiles()?.filter { it.name.contains(".tmp.") }.orEmpty()
        assertTrue("Expected zero temp file leftovers, found $tmpLeftovers", tmpLeftovers.isEmpty())
    }

    @Test
    fun installOrUpdate_skipsRedownloadWhenUpToDateAndRedownloadsWhenForced() = runBlocking {
        val payload = buildFakeYtDlpZipImport(version = "2026.03.17", paddingBytes = 32 * 1024)
        val sha = sha256Hex(payload)

        // First install: 2 requests (SHA2-256SUMS + yt-dlp)
        server.enqueue(MockResponse().setResponseCode(200).setBody("$sha  yt-dlp\n"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))

        val installer = YtDlpInstaller(
            context = app,
            clientProvider = { httpClient },
            baseDownloadUrl = server.url("/releases/latest/download/").toString(),
            filesDirProvider = { tempFilesDir }
        )

        assertTrue(installer.installOrUpdate(force = false).isSuccess)
        assertEquals(2, server.requestCount)

        // Second check (force = false): only SHA2-256SUMS should be fetched
        server.enqueue(MockResponse().setResponseCode(200).setBody("$sha  yt-dlp\n"))
        val skipResult = installer.installOrUpdate(force = false)
        assertTrue(skipResult.isSuccess)
        assertEquals("2026.03.17", skipResult.getOrNull())
        assertEquals(3, server.requestCount)

        // Forced reinstall (force = true): both SHA2-256SUMS and yt-dlp should be fetched
        server.enqueue(MockResponse().setResponseCode(200).setBody("$sha  yt-dlp\n"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))
        val forcedResult = installer.installOrUpdate(force = true)
        assertTrue(forcedResult.isSuccess)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun uninstall_deletesBinaryAndResetsStateToNotInstalled() = runBlocking {
        val payload = buildFakeYtDlpZipImport(version = "2026.03.17", paddingBytes = 16 * 1024)
        val sha = sha256Hex(payload)
        server.enqueue(MockResponse().setResponseCode(200).setBody("$sha  yt-dlp\n"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))

        val installer = YtDlpInstaller(
            context = app,
            clientProvider = { httpClient },
            baseDownloadUrl = server.url("/releases/latest/download/").toString(),
            filesDirProvider = { tempFilesDir }
        )

        assertTrue(installer.installOrUpdate().isSuccess)
        assertTrue(installer.getInstalledScriptFile()?.isFile == true)

        installer.uninstall()
        assertEquals(YtDlpInstallState.NotInstalled, installer.state.value)
        assertNull(installer.getInstalledScriptFile())
        assertNull(installer.getInstalledVersion())
    }

    @Test
    fun installUpdateAndUninstall_unpacksPkgAtomicallyClearsCachesAndNotifiesListeners() = runBlocking {
        val payloadV1 = buildFakeYtDlpZipImport(version = "2026.03.10", paddingBytes = 8 * 1024)
        val shaV1 = sha256Hex(payloadV1)
        val payloadV2 = buildFakeYtDlpZipImport(version = "2026.03.20", paddingBytes = 12 * 1024)
        val shaV2 = sha256Hex(payloadV2)

        val installer = YtDlpInstaller(
            context = app,
            clientProvider = { httpClient },
            baseDownloadUrl = server.url("/releases/latest/download/").toString(),
            filesDirProvider = { tempFilesDir },
            cacheDirProvider = { tempCacheDir }
        )

        var changeNotifications = 0
        installer.addChangeListener { changeNotifications++ }

        // 1. Install v1 -> unpacks filesDir/ytdlp/pkg/yt_dlp/version.py
        server.enqueue(MockResponse().setResponseCode(200).setBody("$shaV1  yt-dlp\n"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payloadV1)))
        assertTrue(installer.installOrUpdate().isSuccess)
        assertEquals(1, changeNotifications)

        val pkgDir = installer.getUnpackedPackageDir()
        assertTrue("Expected unpacked pkg dir to exist", pkgDir != null && pkgDir.isDirectory)
        val versionPy = File(pkgDir, "yt_dlp/version.py")
        assertTrue("Expected unpacked yt_dlp/version.py", versionPy.isFile)
        assertTrue(versionPy.readText().contains("2026.03.10"))

        // Populate yt-dlp disk cache & pycache to verify update clears them cleanly
        val ytdlpCacheFile = File(installer.getYtDlpCacheDir(), "youtube-nsig/player.json").apply {
            parentFile?.mkdirs()
            writeText("""{"cached":true}""")
        }
        val pycacheFile = File(installer.getPycacheDir(), "yt_dlp.cpython-314.pyc").apply {
            parentFile?.mkdirs()
            writeText("pyc-v1")
        }
        assertTrue(ytdlpCacheFile.isFile)
        assertTrue(pycacheFile.isFile)

        // 2. Update to v2 -> atomically swaps pkg/, clears caches, notifies listeners
        server.enqueue(MockResponse().setResponseCode(200).setBody("$shaV2  yt-dlp\n"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payloadV2)))
        assertTrue(installer.installOrUpdate(force = false).isSuccess)
        assertEquals(2, changeNotifications)
        assertTrue(File(installer.getUnpackedPackageDir(), "yt_dlp/version.py").readText().contains("2026.03.20"))
        assertFalse("Update must clear ytdlp_cache", ytdlpCacheFile.exists())
        assertFalse("Update must clear pycache", pycacheFile.exists())

        // 3. Delete pkg/ manually -> ensurePackageUnpacked() lazily restores it
        installer.getUnpackedPackageDir()!!.deleteRecursively()
        assertNull(installer.getUnpackedPackageDir())
        val lazilyRestored = installer.ensurePackageUnpacked()
        assertTrue("Expected lazy unpack to restore pkg/", lazilyRestored != null && File(lazilyRestored, "yt_dlp/version.py").isFile)

        // Repopulate caches and verify uninstall wipes pkg/ + ytdlp_cache + pycache + notifies listeners
        ytdlpCacheFile.parentFile?.mkdirs()
        ytdlpCacheFile.writeText("""{"cached":true}""")
        pycacheFile.parentFile?.mkdirs()
        pycacheFile.writeText("pyc-v2")

        installer.uninstall()
        assertEquals(3, changeNotifications)
        assertNull(installer.getUnpackedPackageDir())
        assertFalse("Uninstall must clear ytdlp_cache", ytdlpCacheFile.exists())
        assertFalse("Uninstall must clear pycache", pycacheFile.exists())
    }

    private fun buildFakeYtDlpZipImport(version: String, paddingBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        // Real yt-dlp standalone zipimport begins with a Python shebang line before ZIP magic bytes
        out.write("#!/usr/bin/env python3\n".toByteArray(Charsets.UTF_8))
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("yt_dlp/version.py"))
            zos.write("__version__ = '$version'\n".toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("yt_dlp/__main__.py"))
            zos.write(ByteArray(paddingBytes) { (it % 251).toByte() })
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
