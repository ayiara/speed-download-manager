package com.sdm.speeddownloadmanager

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.util.BatchUrlParser
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class BatchImportAndQueueInstrumentedTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var targetContext: Context
    private lateinit var localizedContext: Context
    private lateinit var app: SpeedDownloadApp

    @Before
    fun setUp() {
        targetContext = ApplicationProvider.getApplicationContext()
        localizedContext = LocaleHelper.localizedContext(targetContext)
        app = targetContext.applicationContext as SpeedDownloadApp
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                targetContext.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
    }

    @Test
    fun batchImportSheet_parsesLiveCountsAndExecutesQueueWithConcurrencyLimitTwoInFifoOrder() {
        val settingsRepo = app.settingsRepository
        val originalSettings = settingsRepo.currentSettings
        val preExistingIds = runBlocking { app.repository.getAllTasks().map { it.id }.toSet() }

        val stamp = System.currentTimeMillis()
        val fileNames = listOf(
            "sdm_android_test_${stamp}_1.bin",
            "sdm_android_test_${stamp}_2.bin",
            "sdm_android_test_${stamp}_3.bin",
            "sdm_android_test_${stamp}_4.bin"
        )
        val server = LocalLoopbackStubServer(chunkDelayMs = 140L)

        try {
            BatchUrlParser.allowLoopbackForTests = true
            server.start()
            val port = server.port

            // Configure deterministic concurrency limit = 2 and disable network/battery gates for test
            runBlocking {
                settingsRepo.setMaxConcurrentDownloads(2)
                settingsRepo.setWifiOnly(false)
                settingsRepo.setPauseOnLowBattery(false)
                withTimeout(5.seconds) {
                    settingsRepo.settingsFlow.first {
                        it.maxConcurrentDownloads == 2 && !it.wifiOnly && !it.pauseOnLowBattery
                    }
                }
            }

            val urls = fileNames.map { "http://127.0.0.1:$port/$it" }
            val multilinePayload = listOf(
                urls[0],
                urls[1],
                urls[0], // 1 duplicate
                "not-a-url", // 1 invalid
                urls[2],
                urls[3]
            ).joinToString("\n")

            val moreActionsDesc = localizedContext.getString(R.string.cd_more_actions)
            val batchSheetTitle = localizedContext.getString(R.string.batch_sheet_title)
            val batchInputLabel = localizedContext.getString(R.string.dialog_batch_urls_label)
            val validSummaryText = localizedContext.getString(R.string.batch_summary_valid_with_skipped, 4, 2)
            val dupSummaryText = localizedContext.getString(R.string.batch_summary_duplicates, 1)
            val invalidSummaryText = localizedContext.getString(R.string.batch_summary_invalid, 1)
            val queueButtonText = localizedContext.getString(R.string.batch_action_queue_downloads, 4)

            ActivityScenario.launch(MainActivity::class.java).use {
                // 1. Navigate to Batch Import sheet via Downloads top bar overflow menu
                composeTestRule.waitUntil(timeoutMillis = 10_000L) {
                    composeTestRule.onAllNodesWithText(localizedContext.getString(R.string.nav_downloads))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                composeTestRule.onNodeWithContentDescription(moreActionsDesc).performClick()
                composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                    composeTestRule.onAllNodesWithText(batchSheetTitle).fetchSemanticsNodes().isNotEmpty()
                }
                composeTestRule.onNodeWithText(batchSheetTitle).performClick()

                // 2. Enter multiline batch payload (4 valid + 1 duplicate + 1 invalid)
                composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                    composeTestRule.onAllNodesWithText(batchInputLabel).fetchSemanticsNodes().isNotEmpty()
                }
                composeTestRule.onNodeWithText(batchInputLabel).performTextReplacement(multilinePayload)

                // 3. Assert live summary counter displays exact valid, duplicate, and invalid counts
                composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                    composeTestRule.onAllNodesWithText(validSummaryText).fetchSemanticsNodes().isNotEmpty()
                }
                Espresso.closeSoftKeyboard()
                composeTestRule.onNodeWithText(validSummaryText).performScrollTo().assertIsDisplayed()
                composeTestRule.onNodeWithText(dupSummaryText).performScrollTo().assertIsDisplayed()
                composeTestRule.onNodeWithText(invalidSummaryText).performScrollTo().assertIsDisplayed()
                composeTestRule.onNodeWithText(queueButtonText).performScrollTo().assertIsDisplayed()

                // 4. Enqueue all 4 downloads and verify live queue execution respects maxConcurrentDownloads = 2
                composeTestRule.onNodeWithText(queueButtonText).performClick()

                runBlocking {
                    var peakDownloadingInRoom = 0
                    var sawQueuedWhileActive = false

                    withTimeout(30.seconds) {
                        while (true) {
                            val testTasks = app.repository.getAllTasks()
                                .filter { it.id !in preExistingIds && it.url.contains("127.0.0.1:$port") }

                            if (testTasks.size == 4) {
                                val downloadingCount = testTasks.count {
                                    it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.MERGING
                                }
                                val queuedCount = testTasks.count { it.status == DownloadStatus.QUEUED }
                                if (downloadingCount > peakDownloadingInRoom) {
                                    peakDownloadingInRoom = downloadingCount
                                }
                                if (downloadingCount > 0 && queuedCount > 0) {
                                    sawQueuedWhileActive = true
                                }

                                val failed = testTasks.firstOrNull { it.status == DownloadStatus.FAILED }
                                if (failed != null) {
                                    throw AssertionError(
                                        "Test download ${failed.fileName} failed unexpectedly: ${failed.errorMessage}"
                                    )
                                }

                                if (testTasks.all { it.status == DownloadStatus.COMPLETED }) {
                                    break
                                }
                            }
                            delay(40.milliseconds)
                        }
                    }

                    // Verify concurrency limit was strictly enforced on the real device
                    val peakServerConcurrent = server.peakConcurrentActivePaths.get()
                    assertTrue(
                        "Peak concurrent HTTP GETs ($peakServerConcurrent) exceeded maxConcurrentDownloads (2)",
                        peakServerConcurrent in 1..2
                    )
                    assertTrue(
                        "Peak active Room downloads ($peakDownloadingInRoom) exceeded maxConcurrentDownloads (2)",
                        peakDownloadingInRoom <= 2
                    )
                    assertTrue(
                        "Expected remaining items to stay QUEUED while initial slots were active " +
                            "(peakServer=$peakServerConcurrent, startOrder=${server.getStartOrder()})",
                        sawQueuedWhileActive || server.sawSecondWaveAfterFirstCompleted.get()
                    )

                    // Verify FIFO start order across the 4 queued items
                    val observedOrder = server.getStartOrder()
                    assertEquals(
                        "All 4 unique batch URLs must have been downloaded",
                        fileNames.map { "/$it" }.toSet(),
                        observedOrder.toSet()
                    )
                    val firstTwo = observedOrder.take(2).toSet()
                    assertEquals(
                        "First two started tasks must be the first two enqueued URLs in FIFO order: $observedOrder",
                        setOf("/${fileNames[0]}", "/${fileNames[1]}"),
                        firstTwo
                    )
                    assertTrue(
                        "Third queued task must start before fourth queued task (FIFO): $observedOrder",
                        observedOrder.indexOf("/${fileNames[2]}") < observedOrder.indexOf("/${fileNames[3]}")
                    )
                }
            }
        } finally {
            BatchUrlParser.allowLoopbackForTests = false
            server.stop()
            runBlocking {
                // Clean up all test Room rows and exported MediaStore files
                val createdTasks = app.repository.getAllTasks()
                    .filter { it.id !in preExistingIds }
                for (task in createdTasks) {
                    task.exportedUri?.takeIf { it.isNotBlank() }?.let { uriStr ->
                        runCatching {
                            targetContext.contentResolver.delete(uriStr.toUri(), null, null)
                        }
                    }
                    runCatching { app.repository.deleteTask(task.id) }
                }
                // Restore original settings
                runCatching {
                    settingsRepo.setMaxConcurrentDownloads(originalSettings.maxConcurrentDownloads)
                    settingsRepo.setWifiOnly(originalSettings.wifiOnly)
                    settingsRepo.setPauseOnLowBattery(originalSettings.pauseOnLowBattery)
                    withTimeout(5.seconds) {
                        settingsRepo.settingsFlow.first {
                            it.maxConcurrentDownloads == originalSettings.maxConcurrentDownloads &&
                                it.wifiOnly == originalSettings.wifiOnly &&
                                it.pauseOnLowBattery == originalSettings.pauseOnLowBattery
                        }
                    }
                }
            }
        }
    }

    private class LocalLoopbackStubServer(
        private val chunkDelayMs: Long
    ) {
        private val running = AtomicBoolean(false)
        private val executor = Executors.newCachedThreadPool()
        private lateinit var serverSocket: ServerSocket

        private val lock = Any()
        private val activePaths = HashSet<String>()
        private val completedCount = AtomicInteger(0)
        private val firstSeenOrder = mutableListOf<String>()

        val peakConcurrentActivePaths = AtomicInteger(0)
        val sawSecondWaveAfterFirstCompleted = AtomicBoolean(false)

        val port: Int
            get() = serverSocket.localPort

        fun start() {
            serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
            running.set(true)
            executor.submit {
                while (running.get()) {
                    val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    executor.submit { handleClient(socket) }
                }
            }
        }

        fun getStartOrder(): List<String> = synchronized(lock) { firstSeenOrder.toList() }

        fun stop() {
            running.set(false)
            runCatching { serverSocket.close() }
            executor.shutdownNow()
        }

        private fun handleClient(socket: Socket) {
            socket.use { client ->
                client.soTimeout = 10_000
                val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                val requestLine = reader.readLine() ?: return
                // Drain request headers
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }

                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore('?')

                val payload = ByteArray(16_384) { idx -> ((idx + path.hashCode()) and 0xFF).toByte() }
                val out = client.getOutputStream()

                if (method == "HEAD") {
                    val headers = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: application/octet-stream\r\n")
                        append("Content-Length: ${payload.size}\r\n")
                        append("Accept-Ranges: none\r\n")
                        append("Connection: close\r\n")
                        append("\r\n")
                    }
                    out.write(headers.toByteArray(Charsets.US_ASCII))
                    out.flush()
                    return
                }

                // Track active GET concurrency and FIFO start order
                synchronized(lock) {
                    if (path !in firstSeenOrder) {
                        firstSeenOrder.add(path)
                        if (completedCount.get() > 0) {
                            sawSecondWaveAfterFirstCompleted.set(true)
                        }
                    }
                    activePaths.add(path)
                    val activeNow = activePaths.size
                    peakConcurrentActivePaths.accumulateAndGet(activeNow) { prev, next ->
                        maxOf(prev, next)
                    }
                }

                try {
                    val headers = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: application/octet-stream\r\n")
                        append("Content-Length: ${payload.size}\r\n")
                        append("Accept-Ranges: none\r\n")
                        append("Connection: close\r\n")
                        append("\r\n")
                    }
                    out.write(headers.toByteArray(Charsets.US_ASCII))
                    out.flush()

                    val chunkSize = 4_096
                    val perChunkDelay = when {
                        path.endsWith("_1.bin") -> 40L
                        path.endsWith("_2.bin") -> 240L
                        else -> chunkDelayMs
                    }
                    var offset = 0
                    while (offset < payload.size) {
                        val len = minOf(chunkSize, payload.size - offset)
                        out.write(payload, offset, len)
                        out.flush()
                        offset += len
                        if (offset < payload.size && perChunkDelay > 0L) {
                            Thread.sleep(perChunkDelay)
                        }
                    }
                } finally {
                    synchronized(lock) {
                        activePaths.remove(path)
                        completedCount.incrementAndGet()
                    }
                }
            }
        }
    }
}
