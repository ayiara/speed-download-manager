package com.sdm.speeddownloadmanager.util

import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.ui.SettingsViewModel
import com.sdm.speeddownloadmanager.ui.UpdateDownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SpeedDownloadApp::class, shadows = [CrossPlatformFileProviderShadow::class])
class UpdateDownloadFlowTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var app: SpeedDownloadApp
    private lateinit var updatesDir: File

    private val trustedApkUrl =
        "https://objects.githubusercontent.com/github-production-release-asset/SpeedDownloadManager-v1.1.0.apk"

    private val sampleUpdate = UpdateCheckResult.UpdateAvailable(
        latestVersion = "v1.1.0",
        changelog = "New features in v1.1.0",
        releasePageUrl = "https://github.com/imecon/SpeedDownloadManager/releases/tag/v1.1.0",
        apkDownloadUrl = trustedApkUrl
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        app = ApplicationProvider.getApplicationContext()
        updatesDir = ApkInstaller.getUpdatesDir(app)
        updatesDir.listFiles()?.forEach { it.deleteRecursively() }
        // Drain any leftover started activities
        while (Shadows.shadowOf(app).nextStartedActivity != null) {
            // no-op
        }
    }

    @After
    fun tearDown() {
        updatesDir.listFiles()?.forEach { it.deleteRecursively() }
        Dispatchers.resetMain()
    }

    @Test
    fun updateDownload_cleansStaleApksReportsMonotonicProgressAndLaunchesInstaller() = runBlocking {
        Shadows.shadowOf(app.packageManager).setCanRequestPackageInstalls(true)

        val staleOldApk = File(updatesDir, "SpeedDownloadManager-1.0.0.apk").apply {
            writeBytes(ByteArray(64) { 0x7F })
        }
        val stalePart = File(updatesDir, "SpeedDownloadManager-1.0.1.apk.part").apply {
            writeBytes(ByteArray(32) { 0x3F })
        }

        val apkPayload = ByteArray(160_000) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
        val staleCleanedBeforeRequest = arrayOf(false)

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                // Assert stale files were deleted BEFORE the HTTP download started
                staleCleanedBeforeRequest[0] = !staleOldApk.exists() && !stalePart.exists()

                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", apkPayload.size.toString())
                    .header("Content-Type", ApkInstaller.APK_MIME_TYPE)
                    .body(throttledResponseBody(apkPayload))
                    .build()
            })
            .build()

        val viewModel = SettingsViewModel(app).apply {
            updateChecker = UpdateChecker(fakeClient)
        }

        val observedDownloadingStates = CopyOnWriteArrayList<UpdateDownloadState.Downloading>()
        val collectJob = launch(mainDispatcher) {
            viewModel.uiState.collect { ui ->
                val dl = ui.updateDownloadState
                if (dl is UpdateDownloadState.Downloading) {
                    observedDownloadingStates.add(dl)
                }
            }
        }

        viewModel.startUpdateDownloadAndInstall(sampleUpdate)

        val finalState = withTimeout(10.seconds) {
            viewModel.uiState.first {
                it.updateDownloadState is UpdateDownloadState.ReadyToInstall ||
                    it.updateDownloadState is UpdateDownloadState.Failed
            }.updateDownloadState
        }
        collectJob.cancelAndJoin()

        assertTrue("Stale APK/part files must be deleted before request begins", staleCleanedBeforeRequest[0])
        assertTrue(
            "Expected ReadyToInstall state, got $finalState",
            finalState is UpdateDownloadState.ReadyToInstall
        )

        val downloadedFile = (finalState as UpdateDownloadState.ReadyToInstall).apkFile
        assertTrue(downloadedFile.exists())
        assertArrayEquals(apkPayload, downloadedFile.readBytes())

        // Verify progress updates reported valid monotonically increasing bytes and percentages
        val withKnownTotal = observedDownloadingStates.filter { it.totalBytes == apkPayload.size.toLong() }
        assertTrue("Expected at least 2 progress callbacks with known total size", withKnownTotal.size >= 2)
        for (i in 1 until withKnownTotal.size) {
            assertTrue(
                "Downloaded bytes must not decrease",
                withKnownTotal[i].downloadedBytes >= withKnownTotal[i - 1].downloadedBytes
            )
            val prevPct = withKnownTotal[i - 1].progressPercent!!
            val currPct = withKnownTotal[i].progressPercent!!
            assertTrue("Percentage must remain in 0..100", currPct in 0..100)
            assertTrue("Percentage must be monotonically non-decreasing", currPct >= prevPct)
        }
        assertEquals(100, withKnownTotal.last().progressPercent)

        // Verify ApkInstaller launched ACTION_VIEW
        val installIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected ApkInstaller to launch ACTION_VIEW", installIntent)
        assertEquals(ApkInstaller.APK_MIME_TYPE, installIntent.type)
    }

    @Test
    fun cancelUpdateDownload_whileBlockedInRead_stopsTransferCleansPartialFileAndStaysIdle() = runBlocking {
        Shadows.shadowOf(app.packageManager).setCanRequestPackageInstalls(true)

        val blockedInSecondReadLatch = CountDownLatch(1)
        val allowFinishOrCancelLatch = CountDownLatch(1)

        val blockingClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val body = object : ResponseBody() {
                    override fun contentType(): MediaType = ApkInstaller.APK_MIME_TYPE.toMediaType()
                    override fun contentLength(): Long = 512_000L
                    override fun source(): BufferedSource {
                        return object : Source {
                            private var sentFirst = false
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                if (!sentFirst) {
                                    sentFirst = true
                                    sink.write(ByteArray(32_768) { 0x42 })
                                    return 32_768L
                                }
                                // Signal that the first chunk was already written to disk and we are
                                // now blocked in-flight inside input.read(buffer), just like a real socket
                                blockedInSecondReadLatch.countDown()
                                try {
                                    allowFinishOrCancelLatch.await(5, TimeUnit.SECONDS)
                                } catch (ie: InterruptedException) {
                                    throw IOException("Canceled", ie)
                                }
                                // Simulate OkHttp Call.cancel() interrupting the blocking stream read
                                throw IOException("Canceled")
                            }

                            override fun timeout(): Timeout = Timeout.NONE
                            override fun close() {
                                allowFinishOrCancelLatch.countDown()
                            }
                        }.buffer()
                    }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", "512000")
                    .header("Content-Type", ApkInstaller.APK_MIME_TYPE)
                    .body(body)
                    .build()
            })
            .build()

        val viewModel = SettingsViewModel(app).apply {
            updateChecker = UpdateChecker(blockingClient)
        }

        val collectorJob = launch(Dispatchers.Default) {
            viewModel.uiState.collect {}
        }

        viewModel.startUpdateDownloadAndInstall(sampleUpdate)

        assertTrue(
            "Download did not reach blocked read state in time",
            blockedInSecondReadLatch.await(3, TimeUnit.SECONDS)
        )

        var cancelToast: String? = null
        viewModel.cancelUpdateDownload { msg -> cancelToast = msg }
        allowFinishOrCancelLatch.countDown()

        // Wait for IO cancellation and cleanup coroutines to settle
        withTimeout(3.seconds) {
            while (updatesDir.listFiles()?.any {
                    it.name.endsWith(".part") || it.name.endsWith(".apk")
                } == true
            ) {
                delay(25L)
            }
        }
        // Allow any late exception handler to settle if a race exists
        delay(200L)

        assertNotNull("Expected cancel confirmation message", cancelToast)
        assertEquals(
            "UI state must remain Idle after user cancellation (never transition to Failed)",
            UpdateDownloadState.Idle,
            viewModel.uiState.value.updateDownloadState
        )
        assertTrue(
            "Partial .part / .apk files must be cleaned up on cancel",
            updatesDir.listFiles()?.none { it.name.endsWith(".part") || it.name.endsWith(".apk") } == true
        )
        assertNull("Installer must NEVER be triggered on cancel", Shadows.shadowOf(app).nextStartedActivity)

        collectorJob.cancel()
    }

    @Test
    fun updateDownload_emptyZeroByteBody_emitsFailedAndNeverTriggersInstaller() = runBlocking {
        Shadows.shadowOf(app.packageManager).setCanRequestPackageInstalls(true)

        val emptyBodyClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", "0")
                    .header("Content-Type", ApkInstaller.APK_MIME_TYPE)
                    .body(ByteArray(0).toResponseBody(ApkInstaller.APK_MIME_TYPE.toMediaType()))
                    .build()
            })
            .build()

        val viewModel = SettingsViewModel(app).apply {
            updateChecker = UpdateChecker(emptyBodyClient)
        }

        viewModel.startUpdateDownloadAndInstall(sampleUpdate)

        val finalState = withTimeout(3.seconds) {
            viewModel.uiState.first { it.updateDownloadState is UpdateDownloadState.Failed }.updateDownloadState
        }

        assertTrue(finalState is UpdateDownloadState.Failed)
        assertNull("Installer must NEVER be triggered on 0-byte APK", Shadows.shadowOf(app).nextStartedActivity)
        assertTrue(
            "No empty APK or .part file should remain",
            updatesDir.listFiles()?.none { it.name.endsWith(".apk") || it.name.endsWith(".part") } == true
        )
    }

    @Test
    fun updateDownload_http404And500_emitFailedAndNeverTriggerInstaller() = runBlocking {
        Shadows.shadowOf(app.packageManager).setCanRequestPackageInstalls(true)

        for (statusCode in listOf(404, 500)) {
            val errorClient = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(statusCode)
                        .message(if (statusCode == 404) "Not Found" else "Internal Server Error")
                        .body("error".toResponseBody("text/plain".toMediaType()))
                        .build()
                })
                .build()

            val viewModel = SettingsViewModel(app).apply {
                updateChecker = UpdateChecker(errorClient)
            }

            viewModel.startUpdateDownloadAndInstall(sampleUpdate)

            val finalState = withTimeout(3.seconds) {
                viewModel.uiState.first { it.updateDownloadState is UpdateDownloadState.Failed }.updateDownloadState
            }

            assertTrue("HTTP $statusCode must emit Failed", finalState is UpdateDownloadState.Failed)
            assertTrue(
                "Error message should reference HTTP $statusCode",
                (finalState as UpdateDownloadState.Failed).errorMessage.contains(statusCode.toString())
            )
            assertNull(
                "Installer must NEVER be triggered on HTTP $statusCode",
                Shadows.shadowOf(app).nextStartedActivity
            )
        }
    }

    @Test
    fun downloadUpdateApk_cancelledMidReadOnIoDispatcher_throwsCancellationExceptionAndCleansPartFile() = runBlocking {
        val blockedInRead = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)

        val blockingClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val body = object : ResponseBody() {
                    override fun contentType(): MediaType = ApkInstaller.APK_MIME_TYPE.toMediaType()
                    override fun contentLength(): Long = 100_000L
                    override fun source(): BufferedSource {
                        return object : Source {
                            private var chunkSent = false
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                if (!chunkSent) {
                                    chunkSent = true
                                    sink.write(ByteArray(16_384) { 0x1A })
                                    return 16_384L
                                }
                                blockedInRead.countDown()
                                releaseRead.await(5, TimeUnit.SECONDS)
                                throw IOException("Canceled")
                            }

                            override fun timeout(): Timeout = Timeout.NONE
                            override fun close() {
                                releaseRead.countDown()
                            }
                        }.buffer()
                    }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", "100000")
                    .body(body)
                    .build()
            })
            .build()

        val checker = UpdateChecker(blockingClient)
        val destFile = File(updatesDir, "direct-cancel-test.apk")
        val partFile = File(updatesDir, "direct-cancel-test.apk.part")
        var caughtThrowable: Throwable? = null

        val job = launch(Dispatchers.IO) {
            try {
                checker.downloadUpdateApk(trustedApkUrl, destFile) { _, _ -> }
            } catch (t: Throwable) {
                caughtThrowable = t
                throw t
            }
        }

        assertTrue("Expected download to block in read()", blockedInRead.await(3, TimeUnit.SECONDS))
        job.cancel()
        releaseRead.countDown()
        job.join()

        assertTrue(
            "Expected CancellationException on IO cancellation, got $caughtThrowable",
            caughtThrowable is kotlinx.coroutines.CancellationException
        )
        assertTrue("Partial file must be deleted on cancel", !partFile.exists())
        assertTrue("Destination APK must not exist on cancel", !destFile.exists())
    }

    @Test
    fun autoUpdateForegroundSync_retriesImmediatelyAfterNotificationPermissionGranted() = runBlocking {
        app.settingsRepository.setNotifyUpdates(true)
        app.settingsRepository.setLastAutoUpdateCheckMs(0L)
        app.settingsRepository.setLastNotifiedVersion(null)

        val releaseJson = """
            {
              "tag_name": "v99.0.0",
              "html_url": "https://github.com/ayiara/speed-download-manager/releases/tag/v99.0.0",
              "body": "Hotfix release notes",
              "assets": [
                {
                  "name": "SpeedDownloadManager-v99.0.0.apk",
                  "browser_download_url": "https://github.com/ayiara/speed-download-manager/releases/download/v99.0.0/SpeedDownloadManager-v99.0.0.apk"
                }
              ]
            }
        """.trimIndent()

        var networkHits = 0
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                networkHits++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(releaseJson.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        var permissionGranted = false
        var channelEnsuredCount = 0
        var scheduledCount = 0
        val postedVersions = CopyOnWriteArrayList<String>()

        val viewModel = SettingsViewModel(app).apply {
            updateChecker = UpdateChecker(fakeClient)
            updateScheduleController = object : UpdateScheduleController {
                override fun schedulePeriodicCheck() {
                    scheduledCount++
                }

                override fun cancelPeriodicCheck() = Unit
            }
            canPostUpdateNotification = { permissionGranted }
            ensureUpdateNotificationChannel = { channelEnsuredCount++ }
            postUpdateNotification = { update ->
                if (permissionGranted) {
                    postedVersions.add(update.latestVersion)
                    true
                } else {
                    false
                }
            }
        }

        // 1. Initial sync while POST_NOTIFICATIONS is not yet granted:
        //    channel is prepared, WorkManager is synced, ZERO network calls, cooldown NOT locked.
        viewModel.onMainScreenVisibleSyncAutoUpdates(notifyUpdates = true)
        withTimeout(3.seconds) {
            while (channelEnsuredCount == 0 || scheduledCount == 0) {
                delay(15)
            }
        }
        delay(100)
        assertEquals(0, networkHits)
        assertTrue(postedVersions.isEmpty())
        assertEquals(0L, app.settingsRepository.readCurrentSettings().lastAutoUpdateCheckMs)
        assertNull(app.settingsRepository.readCurrentSettings().lastNotifiedVersion)

        // 2. Manual check does not lock auto-update cooldown or lastNotifiedVersion.
        viewModel.checkForUpdates {}
        val manualState = withTimeout(3.seconds) {
            viewModel.uiState.first { it.availableUpdate != null }
        }
        assertEquals("v99.0.0", manualState.availableUpdate?.latestVersion)
        assertEquals(1, networkHits)
        assertEquals(0L, app.settingsRepository.readCurrentSettings().lastAutoUpdateCheckMs)
        assertNull(app.settingsRepository.readCurrentSettings().lastNotifiedVersion)

        // 3. User grants POST_NOTIFICATIONS -> immediate retry succeeds without 12h lockout.
        permissionGranted = true
        viewModel.onNotificationPermissionGranted()
        val finalSettings = withTimeout(3.seconds) {
            while (true) {
                val current = app.settingsRepository.readCurrentSettings()
                if (postedVersions.isNotEmpty() && current.lastNotifiedVersion != null) {
                    return@withTimeout current
                }
                delay(15)
            }
            @Suppress("UNREACHABLE_CODE")
            app.settingsRepository.readCurrentSettings()
        }
        assertEquals(listOf("v99.0.0"), postedVersions)
        assertEquals(2, networkHits)
        assertTrue(finalSettings.lastAutoUpdateCheckMs > 0L)
        assertEquals("v99.0.0", finalSettings.lastNotifiedVersion)
    }

    @Test
    fun autoUpdateForegroundSync_flushesSuppressedCachedUpdateWithoutExtraNetworkHit() = runBlocking {
        app.settingsRepository.setNotifyUpdates(true)
        app.settingsRepository.setLastAutoUpdateCheckMs(0L)
        app.settingsRepository.setLastNotifiedVersion(null)

        val releaseJson = """
            {
              "tag_name": "v99.1.0",
              "html_url": "https://github.com/ayiara/speed-download-manager/releases/tag/v99.1.0",
              "body": "Suppressed retry test",
              "assets": []
            }
        """.trimIndent()

        var networkHits = 0
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                networkHits++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(releaseJson.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        var allowPost = false
        val postedVersions = CopyOnWriteArrayList<String>()
        val firstAttemptDone = CountDownLatch(1)

        val viewModel = SettingsViewModel(app).apply {
            updateChecker = UpdateChecker(fakeClient)
            updateScheduleController = object : UpdateScheduleController {
                override fun schedulePeriodicCheck() = Unit
                override fun cancelPeriodicCheck() = Unit
            }
            canPostUpdateNotification = { true }
            ensureUpdateNotificationChannel = {}
            postUpdateNotification = { update ->
                if (allowPost) {
                    postedVersions.add(update.latestVersion)
                    true
                } else {
                    firstAttemptDone.countDown()
                    false
                }
            }
        }

        // 1. Mid-flight post failure -> suppresses notification, caches update, leaves cooldown unlocked
        viewModel.onMainScreenVisibleSyncAutoUpdates(notifyUpdates = true)
        assertTrue(firstAttemptDone.await(3, TimeUnit.SECONDS))
        delay(100)
        assertEquals(1, networkHits)
        assertTrue(postedVersions.isEmpty())
        assertEquals(0L, app.settingsRepository.readCurrentSettings().lastAutoUpdateCheckMs)
        assertNull(app.settingsRepository.readCurrentSettings().lastNotifiedVersion)

        // 2. Subsequent resume/permission grant -> flushes cached update immediately with 0 extra network hits
        allowPost = true
        viewModel.onNotificationPermissionGranted()
        val persisted = withTimeout(3.seconds) {
            while (true) {
                val current = app.settingsRepository.readCurrentSettings()
                if (postedVersions.isNotEmpty() && current.lastNotifiedVersion != null) {
                    return@withTimeout current
                }
                delay(15)
            }
            @Suppress("UNREACHABLE_CODE")
            app.settingsRepository.readCurrentSettings()
        }
        assertEquals(listOf("v99.1.0"), postedVersions)
        assertEquals(1, networkHits)
        assertTrue(persisted.lastAutoUpdateCheckMs > 0L)
        assertEquals("v99.1.0", persisted.lastNotifiedVersion)
    }

    private fun throttledResponseBody(bytes: ByteArray): ResponseBody {
        val chunkSize = 32_768
        val delayMsPerChunk = 110L
        return object : ResponseBody() {
            override fun contentType(): MediaType = ApkInstaller.APK_MIME_TYPE.toMediaType()
            override fun contentLength(): Long = bytes.size.toLong()
            override fun source(): BufferedSource {
                return object : Source {
                    private var offset = 0
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (offset >= bytes.size) return -1L
                        if (offset > 0) {
                            Thread.sleep(delayMsPerChunk)
                        }
                        val toWrite = minOf(chunkSize, bytes.size - offset, byteCount.toInt())
                        sink.write(bytes, offset, toWrite)
                        offset += toWrite
                        return toWrite.toLong()
                    }

                    override fun timeout(): Timeout = Timeout.NONE
                    override fun close() = Unit
                }.buffer()
            }
        }
    }
}
