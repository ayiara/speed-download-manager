package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.DownloadProgressSnapshot
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.engine.muxer.MuxContainer
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator
import com.sdm.speeddownloadmanager.service.DownloadForegroundService
import com.sdm.speeddownloadmanager.ui.SmartReAuthAffordance
import com.sdm.speeddownloadmanager.ui.extractor.ExtractorPhase
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorEvent
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end regression suite covering the exact `vt.tiktok.com` dispatch path:
 * `VideoExtractorViewModel` -> `SdmExtractorDownloadEnqueuer` -> `DownloadRepository` ->
 * `DownloadForegroundService` intent -> `MultiThreadDownloadEngine` / `PairedStreamTaskEngine`
 * worker-first `ytdlp_worker.py` execution.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TikTokWorkerFirstDispatchRegressionTest {

    private lateinit var app: Application
    private lateinit var exportedFilesDir: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        exportedFilesDir = File(app.cacheDir, "tiktok_dispatch_exports").apply {
            deleteRecursively()
            mkdirs()
        }
        TikTokRegressionMediaStoreProvider.exportDir = exportedFilesDir
        Robolectric.setupContentProvider(
            TikTokRegressionMediaStoreProvider::class.java,
            MediaStore.AUTHORITY
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * Exact regression for the Infinix X6853 bug:
     * Sharing `https://vt.tiktok.com/ZSlLg5DFL/` where `yt-dlp` returns BOTH a combined MP4
     * format AND a higher-height `h265` (`acodec="none"`) + standalone `mp3` music track MUST:
     * 1. Resolve to `SingleStream` (`isPairedMux == false`), NOT `PairedStreams`.
     * 2. Persist `DownloadType.DIRECT` and non-null TikTok `sourcePageUrl` in `DownloadRepository`.
     * 3. Fire `DownloadForegroundService.ACTION_START_OR_RESUME` with the exact `taskId`.
     * 4. Execute worker-first via `ytdlp_worker.py` with **0 OkHttp requests** even when the
     *    stream URL lives on an un-whitelisted CDN edge host.
     */
    @Test
    fun vtTikTokCombinedMp4_routesDirect_persistsSourcePageUrl_andDownloadsWorkerFirstWithZeroOkHttpHits() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)

        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val server = MockWebServer()
        val okHttpHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                okHttpHits.incrementAndGet()
                return MockResponse().setResponseCode(403)
            }
        }
        server.start(InetAddress.getLoopbackAddress(), 0)

        try {
            val settingsRepository = SettingsRepository(app)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(app, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), app, fileExporter)
            val enqueuer = SdmExtractorDownloadEnqueuer(app, repository, settingsRepository)

            val parsedVideo = YtDlpJsonParser.parseVideo(
                """
                {
                  "id": "7499988877766655544",
                  "title": "TikTok Short Link Clip",
                  "webpage_url": "https://www.tiktok.com/@creator/video/7499988877766655544",
                  "original_url": "https://vt.tiktok.com/ZSlLg5DFL/",
                  "http_headers": {
                    "User-Agent": "Mozilla/5.0 TikTokTest/1.0",
                    "Referer": "https://www.tiktok.com/"
                  },
                  "formats": [
                    {
                      "format_id": "h264_540p_0",
                      "url": "http://edge-unknown.cdn-provider.net:${server.port}/video/tos/540p.mp4",
                      "ext": "mp4",
                      "vcodec": "h264",
                      "acodec": "aac",
                      "width": 576,
                      "height": 1024,
                      "filesize": 4500000,
                      "protocol": "https"
                    },
                    {
                      "format_id": "bytevc1_720p_0",
                      "url": "http://edge-unknown.cdn-provider.net:${server.port}/video/tos/720p_h265.mp4",
                      "ext": "mp4",
                      "vcodec": "h265",
                      "acodec": "none",
                      "width": 720,
                      "height": 1280,
                      "filesize": 7500000,
                      "protocol": "https"
                    },
                    {
                      "format_id": "music_mp3",
                      "url": "http://edge-unknown.cdn-provider.net:${server.port}/obj/music.mp3",
                      "ext": "mp3",
                      "vcodec": "none",
                      "acodec": "mp3",
                      "filesize": 360000,
                      "protocol": "https"
                    }
                  ]
                }
                """.trimIndent()
            )

            val installer = ReadyExtractorInstaller()
            val extractor = SingleVideoFakeExtractor(parsedVideo)
            val vm = VideoExtractorViewModel(
                installer = installer,
                extractor = extractor,
                enqueuer = enqueuer,
                isAbiSupportedProvider = { true },
                apiLevelProvider = { 34 }
            )

            vm.openForUrl("https://vt.tiktok.com/ZSlLg5DFL/")
            val ready = withTimeout(5_000L) {
                vm.uiState.first { it.phase is ExtractorPhase.SingleVideoReady }.phase as ExtractorPhase.SingleVideoReady
            }
            assertTrue(
                "TikTok with progressive MP4 must resolve to SingleStream, got ${ready.resolvedPlan}",
                ready.resolvedPlan is ResolvedDownloadPlan.SingleStream
            )
            assertFalse(
                "TikTok progressive MP4 must NOT show paired mux footer",
                ready.selectedOption?.isPairedMux == true
            )

            vm.downloadSingleVideo(startImmediately = true)
            withTimeout(5_000L) {
                vm.uiState.first { it.pendingEvent is VideoExtractorEvent.DownloadEnqueued }
            }

            // Verify DownloadForegroundService start intent was dispatched with persisted taskId
            val startedIntent = Shadows.shadowOf(app).nextStartedService
            assertNotNull("Expected DownloadForegroundService start intent", startedIntent)
            assertEquals(DownloadForegroundService.ACTION_START_OR_RESUME, startedIntent.action)
            val taskId = startedIntent.getLongExtra(DownloadForegroundService.EXTRA_TASK_ID, -1L)
            assertTrue("Expected valid taskId in service intent, got $taskId", taskId > 0L)

            val task = repository.getTask(taskId)
            assertNotNull(task)
            assertEquals(DownloadType.DIRECT, task!!.downloadType)
            assertEquals("https://www.tiktok.com/@creator/video/7499988877766655544", task.sourcePageUrl)

            // Execute via MultiThreadDownloadEngine with worker-first fake
            val payload = ByteArray(64_000) { idx -> ((idx * 17 + 5) and 0xFF).toByte() }
            val workerCalls = AtomicInteger(0)
            val capturedUrls = CopyOnWriteArrayList<String>()
            val worker = YtDlpStreamFallback { sourcePageUrl, outputFile, _, onProgress ->
                workerCalls.incrementAndGet()
                capturedUrls.add(sourcePageUrl)
                outputFile.writeBytes(payload)
                onProgress(YtDlpStreamFallbackProgress(payload.size / 2L, payload.size.toLong(), 400_000L))
                onProgress(YtDlpStreamFallbackProgress(payload.size.toLong(), payload.size.toLong(), 500_000L))
                Result.success(
                    YtDlpStreamFallbackResult(
                        downloadedBytes = payload.size.toLong(),
                        totalBytes = payload.size.toLong(),
                        mimeType = "video/mp4"
                    )
                )
            }

            val engine = MultiThreadDownloadEngine(
                context = app,
                okHttpClient = OkHttpClient.Builder().build(),
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { worker }
            )

            val snapshots = CopyOnWriteArrayList<DownloadProgressSnapshot>()
            engine.downloadTask(taskId) { snapshots.add(it) }

            assertEquals("Worker-first TikTok download must NOT hit OkHttp", 0, okHttpHits.get())
            assertEquals("Worker must run exactly once", 1, workerCalls.get())
            assertEquals(listOf("https://www.tiktok.com/@creator/video/7499988877766655544"), capturedUrls)
            assertTrue("Expected real-time progress snapshots", snapshots.size >= 2)

            val completed = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completed.status)
            assertEquals(payload.size.toLong(), completed.downloadedBytes)
            val exported = File(exportedFilesDir, completed.fileName)
            assertTrue("Exported MP4 must exist", exported.exists())
            assertArrayEquals(payload, exported.readBytes())
        } finally {
            server.shutdown()
            db.close()
        }
    }

    /**
     * If `yt-dlp` ever returns ONLY `acodec="none"` video + `mp3` audio for `vt.tiktok.com`
     * (so `PairedStreamTaskEngine` IS invoked), `PairedStreamTaskEngine` MUST STILL run
     * worker-first via `ytdlp_worker.py` (0 OkHttp hits), mux video+audio cleanly, report
     * progress, and delete all temporary files.
     */
    @Test
    fun vtTikTokPairedOnly_routesToPairedStreamTaskEngine_andDownloadsWorkerFirstWithMuxing() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)

        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val server = MockWebServer()
        val okHttpHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                okHttpHits.incrementAndGet()
                return MockResponse().setResponseCode(403)
            }
        }
        server.start(InetAddress.getLoopbackAddress(), 0)

        try {
            val settingsRepository = SettingsRepository(app)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(app, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), app, fileExporter)
            val enqueuer = SdmExtractorDownloadEnqueuer(app, repository, settingsRepository)

            // No progressive format at all; only video-only H265 + audio-only MP3
            val pairedOnlyVideo = YtDlpJsonParser.parseVideo(
                """
                {
                  "id": "7499988877766655599",
                  "title": "TikTok Paired H265 Clip",
                  "webpage_url": "",
                  "formats": [
                    {
                      "format_id": "h265_1280p",
                      "url": "http://edge-alt.example.net:${server.port}/video/tos/1280p.mp4",
                      "ext": "mp4",
                      "vcodec": "h265",
                      "acodec": "none",
                      "width": 720,
                      "height": 1280,
                      "filesize": 7500000,
                      "protocol": "https"
                    },
                    {
                      "format_id": "sound_mp3",
                      "url": "http://edge-alt.example.net:${server.port}/obj/sound.mp3",
                      "ext": "mp3",
                      "vcodec": "none",
                      "acodec": "mp3",
                      "filesize": 360000,
                      "protocol": "https"
                    }
                  ]
                }
                """.trimIndent()
            )

            val vm = VideoExtractorViewModel(
                installer = ReadyExtractorInstaller(),
                extractor = SingleVideoFakeExtractor(pairedOnlyVideo),
                enqueuer = enqueuer,
                isAbiSupportedProvider = { true },
                apiLevelProvider = { 34 }
            )

            vm.openForUrl("https://vt.tiktok.com/ZSlLg5DFL/")
            withTimeout(5_000L) {
                vm.uiState.first { it.phase is ExtractorPhase.SingleVideoReady }
            }
            vm.downloadSingleVideo(startImmediately = true)
            withTimeout(5_000L) {
                vm.uiState.first { it.pendingEvent is VideoExtractorEvent.DownloadEnqueued }
            }

            val startedIntent = Shadows.shadowOf(app).nextStartedService
            assertNotNull(startedIntent)
            val taskId = startedIntent.getLongExtra(DownloadForegroundService.EXTRA_TASK_ID, -1L)
            val task = repository.getTask(taskId)!!
            assertEquals(DownloadType.PAIRED_STREAM, task.downloadType)
            // When webpage_url is blank, VideoExtractorViewModel must preserve vt.tiktok.com sourceUrl
            assertEquals("https://vt.tiktok.com/ZSlLg5DFL/", task.sourcePageUrl)

            val descriptor = PairedStreamTaskDescriptor.decode(task.audioPlaylistUrl) as PairedStreamTaskDescriptor.Paired
            assertEquals("h265_1280p", descriptor.videoFormatId)
            assertEquals("sound_mp3", descriptor.audioFormatId)

            val videoPayload = ByteArray(32_000) { idx -> ((idx * 3 + 1) and 0xFF).toByte() }
            val audioPayload = ByteArray(8_000) { idx -> ((idx * 7 + 2) and 0xFF).toByte() }
            val muxedPayload = videoPayload + audioPayload
            val workerCalls = AtomicInteger(0)
            val capturedFmtIds = CopyOnWriteArrayList<String?>()
            var capturedSessionDir: File? = null

            val worker = object : YtDlpStreamFallback {
                override suspend fun downloadToFile(
                    sourcePageUrl: String,
                    outputFile: File,
                    referer: String?,
                    onProgress: (YtDlpStreamFallbackProgress) -> Unit
                ): Result<YtDlpStreamFallbackResult> = error("downloadStream should be invoked")

                override suspend fun downloadStream(
                    sourcePageUrl: String,
                    outputFile: File,
                    referer: String?,
                    formatId: String?,
                    audioOutputFile: File?,
                    audioFormatId: String?,
                    audioOnly: Boolean,
                    onProgress: (YtDlpStreamFallbackProgress) -> Unit
                ): Result<YtDlpStreamFallbackResult> {
                    workerCalls.incrementAndGet()
                    capturedFmtIds.add(formatId)
                    capturedFmtIds.add(audioFormatId)
                    capturedSessionDir = outputFile.parentFile
                    outputFile.writeBytes(videoPayload)
                    onProgress(
                        YtDlpStreamFallbackProgress(
                            downloadedBytes = videoPayload.size.toLong(),
                            totalBytes = muxedPayload.size.toLong(),
                            speedBytesPerSec = 300_000L
                        )
                    )
                    audioOutputFile!!.writeBytes(audioPayload)
                    onProgress(
                        YtDlpStreamFallbackProgress(
                            downloadedBytes = muxedPayload.size.toLong(),
                            totalBytes = muxedPayload.size.toLong(),
                            speedBytesPerSec = 350_000L
                        )
                    )
                    return Result.success(
                        YtDlpStreamFallbackResult(
                            downloadedBytes = muxedPayload.size.toLong(),
                            totalBytes = muxedPayload.size.toLong(),
                            mimeType = "video/mp4",
                            audioFilePath = audioOutputFile.absolutePath,
                            audioBytes = audioPayload.size.toLong(),
                            formatId = formatId
                        )
                    )
                }
            }

            val client = OkHttpClient.Builder().build()
            val coordinator = PairedStreamDownloadCoordinator(
                context = app,
                okHttpClient = client,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            )
            val directEngine = MultiThreadDownloadEngine(
                context = app,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { worker }
            )
            val pairedEngine = PairedStreamTaskEngine(
                context = app,
                repository = repository,
                settingsRepository = settingsRepository,
                coordinator = coordinator,
                directDownloadEngine = directEngine,
                extractorProvider = { SingleVideoFakeExtractor(pairedOnlyVideo) },
                fileExporter = fileExporter,
                ytDlpStreamFallbackProvider = { worker },
                muxer = { vFile, aFile, outFile, onMuxProgress ->
                    onMuxProgress(0.5f)
                    outFile.writeBytes(vFile.readBytes() + aFile.readBytes())
                    onMuxProgress(1.0f)
                    Result.success(outFile)
                },
                containerInspector = { _, _ -> MuxContainer.MP4 }
            )

            val snapshots = CopyOnWriteArrayList<DownloadProgressSnapshot>()
            pairedEngine.downloadTask(taskId) { snapshots.add(it) }

            assertEquals("Paired worker-first TikTok must NOT hit OkHttp", 0, okHttpHits.get())
            assertEquals(1, workerCalls.get())
            assertEquals(listOf("h265_1280p", "sound_mp3"), capturedFmtIds)
            assertTrue("Expected merging progress snapshot", snapshots.any { it.isMerging })
            assertFalse("Scoped temp dir must be deleted after completion", capturedSessionDir!!.exists())

            val completed = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completed.status)
            val exported = File(exportedFilesDir, completed.fileName)
            assertTrue(exported.exists())
            assertArrayEquals(muxedPayload, exported.readBytes())
        } finally {
            server.shutdown()
            db.close()
        }
    }

    @Test
    fun pairedStreamTaskEngine_tiktokWorkerCancellation_cleansUpTempDirAndRuntimeMetrics() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val settingsRepository = SettingsRepository(app)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(app, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), app, fileExporter)

            val descriptor = PairedStreamTaskDescriptor.Paired(
                audioUrl = "https://cdn.example.net/audio.mp3",
                videoMimeType = "video/hevc",
                audioMimeType = "audio/mpeg",
                videoFormatId = "h265_1280p",
                audioFormatId = "sound_mp3"
            )
            val taskId = repository.createTask(
                url = "https://cdn.example.net/video.mp4",
                customFileName = "cancel_paired.mp4",
                threadCount = 4,
                downloadType = DownloadType.PAIRED_STREAM,
                audioPlaylistUrl = descriptor.encode(),
                sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/"
            )

            val startedSignal = CompletableDeferred<File>()
            val cancelledSignal = CompletableDeferred<Boolean>()
            val worker = YtDlpStreamFallback { _, outputFile, _, onProgress ->
                outputFile.writeBytes(ByteArray(4096))
                onProgress(YtDlpStreamFallbackProgress(4096L, 100_000L, 20_000L))
                startedSignal.complete(outputFile.parentFile!!)
                try {
                    delay(30_000L)
                    Result.success(YtDlpStreamFallbackResult(100_000L, 100_000L, "video/mp4"))
                } catch (ce: CancellationException) {
                    cancelledSignal.complete(true)
                    throw ce
                }
            }

            val client = OkHttpClient.Builder().build()
            val pairedEngine = PairedStreamTaskEngine(
                context = app,
                repository = repository,
                settingsRepository = settingsRepository,
                coordinator = PairedStreamDownloadCoordinator(app, client, fileExporter),
                directDownloadEngine = MultiThreadDownloadEngine(
                    context = app,
                    okHttpClient = client,
                    repository = repository,
                    fileExporter = fileExporter,
                    settingsRepository = settingsRepository,
                    bandwidthLimiter = BandwidthLimiter(settingsRepository)
                ),
                extractorProvider = { error("Unused") },
                fileExporter = fileExporter,
                ytDlpStreamFallbackProvider = { worker }
            )

            val job = launch { pairedEngine.downloadTask(taskId) }
            val sessionDir = startedSignal.await()
            assertTrue("Session dir should exist while streaming", sessionDir.exists())

            job.cancel()
            job.join()

            assertTrue("Worker must observe cancellation", cancelledSignal.await())
            assertFalse("Temp session dir MUST be deleted on cancellation", sessionDir.exists())
            assertNull("Runtime metrics must be cleared on cancellation", repository.runtimeMetrics.value[taskId])
        } finally {
            db.close()
        }
    }

    @Test
    fun workerFailureOnLoginWalledTikTok_throwsExhaustedAndKeepsSmartReAuthEligible() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val settingsRepository = SettingsRepository(app)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(app, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), app, fileExporter)

            val taskId = repository.createTask(
                url = "https://unlisted-edge.cdn-host.example/video/1.mp4",
                customFileName = "login_walled.mp4",
                threadCount = 4,
                downloadType = DownloadType.DIRECT,
                sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/"
            )

            val worker = YtDlpStreamFallback { _, outputFile, _, _ ->
                outputFile.writeBytes(ByteArray(64))
                Result.failure(IOException("Login required to access this private TikTok video"))
            }

            val engine = MultiThreadDownloadEngine(
                context = app,
                okHttpClient = OkHttpClient.Builder().build(),
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { worker }
            )

            var thrown: Throwable? = null
            try {
                engine.downloadTask(taskId)
            } catch (t: Throwable) {
                thrown = t
            }

            assertTrue(
                "Expected YtDlpStreamFallbackExhaustedException, got ${thrown?.javaClass?.simpleName}",
                thrown is YtDlpStreamFallbackExhaustedException
            )
            val failed = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.FAILED, failed.status)
            assertTrue(
                "Smart Re-Auth must remain eligible when ytdlp_worker.py hits a TikTok login wall",
                SmartReAuthAffordance.isEligible(
                    sourcePageUrl = failed.sourcePageUrl,
                    mediaUrl = failed.url,
                    rawError = failed.errorMessage
                )
            )
        } finally {
            db.close()
        }
    }

    /**
     * Layer A -> Layer B 1-click recovery for DIRECT TikTok tasks:
     * When Layer A (`ytdlp_worker.py`) still fails with HTTP 403 (e.g. Python TLS blocked),
     * `MultiThreadDownloadEngine` MUST automatically trigger Layer B (`SilentWebViewMediaResolver`),
     * hand the fresh WebView MP4 + Cookie/UA/Referer directly to OkHttp (skipping `HEAD` probe),
     * and complete the download to 100% with zero extra user clicks.
     */
    @Test
    fun layerA403OnDirectTikTok_autoTriggersLayerBSilentWebView_skipsHeadProbe_andCompletesViaOkHttp() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val payload = ByteArray(48_000) { idx -> ((idx * 13 + 5) and 0xFF).toByte() }
        val recordedRequests = CopyOnWriteArrayList<RecordedRequest>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recordedRequests.add(request)
                if (request.method == "HEAD") {
                    return MockResponse().setResponseCode(403)
                }
                val cookie = request.getHeader("Cookie").orEmpty()
                val ua = request.getHeader("User-Agent").orEmpty()
                if (!cookie.contains("tt_chain_token=wv_live_token") || !ua.contains("WebViewLiveUA")) {
                    return MockResponse().setResponseCode(403)
                }
                val range = request.getHeader("Range")
                if (range == "bytes=0-0") {
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Type", "video/mp4")
                        .setHeader("Content-Range", "bytes 0-0/${payload.size}")
                        .setHeader("Content-Length", "1")
                        .setBody(okio.Buffer().write(payload, 0, 1))
                }
                if (range != null && range.startsWith("bytes=")) {
                    val parts = range.removePrefix("bytes=").split("-")
                    val start = parts[0].toInt()
                    val end = parts.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toInt() ?: (payload.size - 1)
                    val len = (end - start + 1).coerceAtLeast(0)
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Type", "video/mp4")
                        .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                        .setHeader("Content-Length", len.toString())
                        .setBody(okio.Buffer().write(payload, start, len))
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Length", payload.size.toString())
                    .setBody(okio.Buffer().write(payload))
            }
        }
        server.start(InetAddress.getLoopbackAddress(), 0)

        try {
            val settingsRepository = SettingsRepository(app)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(app, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), app, fileExporter)

            val taskId = repository.createTask(
                url = "https://v16-webapp-prime.tiktok.com/video/tos/stale_cdn.mp4",
                customFileName = "TikTok_LayerB_Direct.mp4",
                threadCount = 2,
                downloadType = DownloadType.DIRECT,
                audioPlaylistUrl = YtDlpDirectFormatDescriptor.encode("h264_540p_0"),
                sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/"
            )

            val capturedLayerAFormatIds = CopyOnWriteArrayList<String?>()
            val layerACalls = AtomicInteger(0)
            val layerBCalls = AtomicInteger(0)
            val capturedLayerBSourceUrls = CopyOnWriteArrayList<String>()

            val layerAWorker = object : YtDlpStreamFallback {
                override suspend fun downloadToFile(
                    sourcePageUrl: String,
                    outputFile: File,
                    referer: String?,
                    onProgress: (YtDlpStreamFallbackProgress) -> Unit
                ): Result<YtDlpStreamFallbackResult> = error("downloadStream expected")

                override suspend fun downloadStream(
                    sourcePageUrl: String,
                    outputFile: File,
                    referer: String?,
                    formatId: String?,
                    audioOutputFile: File?,
                    audioFormatId: String?,
                    audioOnly: Boolean,
                    onProgress: (YtDlpStreamFallbackProgress) -> Unit
                ): Result<YtDlpStreamFallbackResult> {
                    layerACalls.incrementAndGet()
                    capturedLayerAFormatIds.add(formatId)
                    return Result.failure(
                        YtDlpExecutionException(
                            exitCode = 1,
                            stdout = "",
                            stderr = "HTTP Error 403: Forbidden",
                            httpStatusCode = 403
                        )
                    )
                }
            }

            val freshMediaUrl = server.url("/video/tos/fresh_webview_stream.mp4").toString()
            val layerBResolver = SilentWebViewMediaResolver { sourcePageUrl, _ ->
                layerBCalls.incrementAndGet()
                capturedLayerBSourceUrls.add(sourcePageUrl)
                Result.success(
                    SilentWebViewResolvedMedia(
                        mediaUrl = freshMediaUrl,
                        cookie = "tt_chain_token=wv_live_token; ttwid=wv_ttwid",
                        referer = "https://www.tiktok.com/",
                        userAgent = "Mozilla/5.0 WebViewLiveUA/1.0"
                    )
                )
            }

            val engine = MultiThreadDownloadEngine(
                context = app,
                okHttpClient = OkHttpClient.Builder().build(),
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { layerAWorker },
                silentWebViewResolverProvider = { layerBResolver }
            )

            engine.downloadTask(taskId)

            assertEquals("Layer A should run once", 1, layerACalls.get())
            assertEquals(listOf("h264_540p_0"), capturedLayerAFormatIds)
            assertEquals("Layer B should trigger automatically once on 403", 1, layerBCalls.get())
            assertEquals(listOf("https://vt.tiktok.com/ZSlLg5DFL/"), capturedLayerBSourceUrls)
            assertTrue(
                "OkHttp must skip HEAD probe on TikTok tasks",
                recordedRequests.none { it.method == "HEAD" }
            )
            assertTrue("Expected OkHttp GET requests to complete download", recordedRequests.isNotEmpty())

            val completed = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completed.status)
            assertEquals(payload.size.toLong(), completed.downloadedBytes)
            val exported = File(exportedFilesDir, completed.fileName)
            assertTrue("Exported MP4 must exist", exported.exists())
            assertArrayEquals(payload, exported.readBytes())
        } finally {
            server.shutdown()
            db.close()
        }
    }

    /**
     * Layer A 403 -> Layer B captcha/login wall -> falls back cleanly to manual Smart Re-Auth
     * without looping or crashing.
     */
    @Test
    fun layerA403AndLayerBCaptchaWall_failsWithExhaustedAndKeepsSmartReAuthEligible() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val settingsRepository = SettingsRepository(app)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(app, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), app, fileExporter)

            val taskId = repository.createTask(
                url = "https://v16-webapp-prime.tiktok.com/video/tos/blocked.mp4",
                customFileName = "TikTok_LayerB_Captcha.mp4",
                threadCount = 2,
                downloadType = DownloadType.DIRECT,
                sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/"
            )

            val layerAWorker = YtDlpStreamFallback { _, _, _, _ ->
                Result.failure(
                    YtDlpExecutionException(
                        exitCode = 1,
                        stdout = "",
                        stderr = "HTTP Error 403: Forbidden",
                        httpStatusCode = 403
                    )
                )
            }
            val layerBCalls = AtomicInteger(0)
            val layerBResolver = SilentWebViewMediaResolver { _, _ ->
                layerBCalls.incrementAndGet()
                Result.failure(
                    SilentWebViewResolveException(
                        reason = SilentWebViewFailureReason.CAPTCHA_WALL,
                        message = "TikTok captcha verification required"
                    )
                )
            }

            val engine = MultiThreadDownloadEngine(
                context = app,
                okHttpClient = OkHttpClient.Builder().build(),
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { layerAWorker },
                silentWebViewResolverProvider = { layerBResolver }
            )

            var thrown: Throwable? = null
            try {
                engine.downloadTask(taskId)
            } catch (t: Throwable) {
                thrown = t
            }

            assertEquals(1, layerBCalls.get())
            assertTrue(
                "Expected YtDlpStreamFallbackExhaustedException, got ${thrown?.javaClass?.simpleName}",
                thrown is YtDlpStreamFallbackExhaustedException
            )
            val failed = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.FAILED, failed.status)
            assertTrue(
                "Manual Smart Re-Auth must remain eligible when Layer B hits captcha/login wall",
                SmartReAuthAffordance.isEligible(
                    sourcePageUrl = failed.sourcePageUrl,
                    mediaUrl = failed.url,
                    rawError = failed.errorMessage
                )
            )
        } finally {
            db.close()
        }
    }

    /**
     * Layer A -> Layer B 1-click recovery for PAIRED_STREAM TikTok tasks:
     * If Layer A fails with HTTP 403 inside PairedStreamTaskEngine, Layer B resolves the real
     * combined MP4 from WebView and hands off directly to MultiThreadDownloadEngine (skipping
     * worker-first loop & HEAD probe) so the video completes to 100% cleanly.
     */
    @Test
    fun layerA403OnPairedTikTok_autoTriggersLayerBSilentWebView_andCompletesViaDirectEngine() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val payload = ByteArray(36_000) { idx -> ((idx * 11 + 3) and 0xFF).toByte() }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") return MockResponse().setResponseCode(403)
                val range = request.getHeader("Range")
                if (range == "bytes=0-0") {
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Type", "video/mp4")
                        .setHeader("Content-Range", "bytes 0-0/${payload.size}")
                        .setHeader("Content-Length", "1")
                        .setBody(okio.Buffer().write(payload, 0, 1))
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Length", payload.size.toString())
                    .setBody(okio.Buffer().write(payload))
            }
        }
        server.start(InetAddress.getLoopbackAddress(), 0)

        try {
            val settingsRepository = SettingsRepository(app)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(app, fileExporter)
            val repository = DownloadRepository(db.downloadDao(), app, fileExporter)

            val descriptor = PairedStreamTaskDescriptor.Paired(
                audioUrl = "https://v16-webapp-prime.tiktok.com/obj/sound.mp3",
                videoMimeType = "video/mp4",
                audioMimeType = "audio/mpeg",
                videoFormatId = "h265_1080p",
                audioFormatId = "sound_mp3"
            )
            val taskId = repository.createTask(
                url = "https://v16-webapp-prime.tiktok.com/video/tos/paired_blocked.mp4",
                customFileName = "TikTok_Paired_LayerB.mp4",
                threadCount = 2,
                downloadType = DownloadType.PAIRED_STREAM,
                audioPlaylistUrl = descriptor.encode(),
                sourcePageUrl = "https://vt.tiktok.com/ZSlLg5DFL/"
            )

            val layerACalls = AtomicInteger(0)
            val layerBCalls = AtomicInteger(0)
            val failingLayerA = YtDlpStreamFallback { _, _, _, _ ->
                layerACalls.incrementAndGet()
                Result.failure(
                    YtDlpExecutionException(
                        exitCode = 1,
                        stdout = "",
                        stderr = "HTTP Error 403: Forbidden",
                        httpStatusCode = 403
                    )
                )
            }
            val freshMediaUrl = server.url("/video/tos/paired_webview_ok.mp4").toString()
            val layerBResolver = SilentWebViewMediaResolver { _, _ ->
                layerBCalls.incrementAndGet()
                Result.success(
                    SilentWebViewResolvedMedia(
                        mediaUrl = freshMediaUrl,
                        cookie = "tt_chain_token=paired_wv_tok",
                        referer = "https://www.tiktok.com/",
                        userAgent = "Mozilla/5.0 WebViewPairedUA/1.0"
                    )
                )
            }

            val client = OkHttpClient.Builder().build()
            val coordinator = PairedStreamDownloadCoordinator(
                context = app,
                okHttpClient = client,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            )
            val directEngine = MultiThreadDownloadEngine(
                context = app,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository),
                ytDlpStreamFallbackProvider = { failingLayerA },
                silentWebViewResolverProvider = { layerBResolver }
            )
            val pairedEngine = PairedStreamTaskEngine(
                context = app,
                repository = repository,
                settingsRepository = settingsRepository,
                coordinator = coordinator,
                directDownloadEngine = directEngine,
                extractorProvider = { error("extractor should not be called") },
                fileExporter = fileExporter,
                ytDlpStreamFallbackProvider = { failingLayerA },
                silentWebViewResolverProvider = { layerBResolver }
            )

            pairedEngine.downloadTask(taskId)

            assertEquals("Layer A must run exactly once (not re-entered by directEngine)", 1, layerACalls.get())
            assertEquals("Layer B must resolve once", 1, layerBCalls.get())
            val completed = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completed.status)
            assertEquals(payload.size.toLong(), completed.downloadedBytes)
            val exported = File(exportedFilesDir, completed.fileName)
            assertTrue(exported.exists())
            assertArrayEquals(payload, exported.readBytes())
        } finally {
            server.shutdown()
            db.close()
        }
    }

    private fun registerAmpleDiskSpace(context: Context, fileExporter: FileExporter) {
        val tempDir = fileExporter.getTempDownloadsDir(context)
        @Suppress("DEPRECATION")
        val publicDownloads = runCatching {
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        @Suppress("DEPRECATION")
        val extRoot = runCatching { android.os.Environment.getExternalStorageDirectory() }.getOrNull()
        val dirs = listOfNotNull(
            tempDir,
            tempDir.parentFile,
            context.cacheDir,
            context.filesDir,
            context.getExternalFilesDir(null),
            publicDownloads,
            extRoot
        )
        for (dir in dirs) {
            dir.mkdirs()
            ShadowStatFs.registerStats(dir.absolutePath, 10_000_000, 5_000_000, 5_000_000)
        }
    }

    private class ReadyExtractorInstaller : MediaExtractorInstaller {
        private val _state = MutableStateFlow<YtDlpInstallState>(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        override val state: StateFlow<YtDlpInstallState> = _state.asStateFlow()
        override fun getStatus(): YtDlpInstallState = _state.value
        override fun getInstalledVersion(): String = "2026.03.17"
        override suspend fun installOrUpdate(force: Boolean): Result<String> = Result.success("2026.03.17")
        override suspend fun uninstall() = Unit
    }

    private class SingleVideoFakeExtractor(
        private val video: ExtractedVideo
    ) : MediaPageExtractor {
        override suspend fun extractSingleOrPlaylist(
            url: String,
            playlistStart: Int,
            playlistEnd: Int,
            headers: Map<String, String>
        ): Result<ExtractedPage> = Result.success(ExtractedPage.Single(video))

        override suspend fun extractVideoFormats(
            videoUrl: String,
            headers: Map<String, String>
        ): Result<ExtractedVideo> = Result.success(video)
    }
}

class TikTokRegressionMediaStoreProvider : ContentProvider() {
    companion object {
        @Volatile
        lateinit var exportDir: File
    }

    override fun onCreate(): Boolean = true

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val displayName = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: "download.bin"
        val outFile = File(exportDir, displayName)
        outFile.parentFile?.mkdirs()
        if (!outFile.exists()) outFile.createNewFile()
        return Uri.withAppendedPath(uri, outFile.name)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = uri.lastPathSegment ?: "download.bin"
        val outFile = File(exportDir, name)
        outFile.parentFile?.mkdirs()
        if (!outFile.exists()) outFile.createNewFile()
        val pfdMode = when {
            mode.contains("w") && mode.contains("t") ->
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            mode.contains("w") ->
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
            else -> ParcelFileDescriptor.MODE_READ_ONLY
        }
        return ParcelFileDescriptor.open(outFile, pfdMode)
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 1
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 1
    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null
    override fun getType(uri: Uri): String = "application/octet-stream"
}
