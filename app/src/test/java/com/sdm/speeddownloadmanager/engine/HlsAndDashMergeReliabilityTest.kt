package com.sdm.speeddownloadmanager.engine

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.local.HlsSegmentEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.dash.DashDownloadEngine
import com.sdm.speeddownloadmanager.engine.dash.DashManifestParser
import com.sdm.speeddownloadmanager.engine.dash.DashMuxResult
import com.sdm.speeddownloadmanager.engine.dash.DashMuxer
import com.sdm.speeddownloadmanager.engine.hls.HlsDownloadEngine
import com.sdm.speeddownloadmanager.engine.hls.HlsLocalSegment
import com.sdm.speeddownloadmanager.engine.hls.HlsMuxResult
import com.sdm.speeddownloadmanager.engine.hls.HlsMuxer
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.engine.media.FastStreamRemuxer
import com.sdm.speeddownloadmanager.engine.media.MonotonicTimestampNormalizer
import com.sdm.speeddownloadmanager.engine.media.ThrottledProgressReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HlsAndDashMergeReliabilityTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var bandwidthLimiter: BandwidthLimiter
    private lateinit var fileExporter: FileExporter
    private lateinit var repository: DownloadRepository
    private lateinit var okHttpClient: OkHttpClient

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsRepository = SettingsRepository(context)
        bandwidthLimiter = BandwidthLimiter(settingsRepository)
        fileExporter = FileExporter(settingsRepository)
        repository = DownloadRepository(
            downloadDao = database.downloadDao(),
            appContext = context,
            fileExporter = fileExporter
        )
        okHttpClient = OkHttpClient()
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        runCatching { fileExporter.getTempDownloadsDir(context).deleteRecursively() }
    }

    @Test
    fun monotonicTimestampNormalizer_handlesDiscontinuitiesBackwardAndDuplicateTimestamps() {
        // 1. Audio track (strictly monotonic): non-zero start, discontinuity reset to 0, small backward jitter & duplicate
        val audioNorm = MonotonicTimestampNormalizer(strictMonotonic = true)
        val rawAudioPts = listOf(
            10_000_000L, // starts at 10s -> normalized to 0
            10_021_333L,
            10_042_666L,
            10_042_666L, // exact duplicate -> nudged forward
            10_030_000L, // small backward jitter -> nudged strictly monotonic
            0L,          // #EXT-X-DISCONTINUITY reset back to 0 -> continues cleanly forward
            21_333L,
            42_666L
        )
        val normalizedAudio = rawAudioPts.map { audioNorm.normalize(it) }
        assertEquals(0L, normalizedAudio.first())
        for (i in 1 until normalizedAudio.size) {
            assertTrue(
                "Audio PTS must be strictly monotonic at index $i: ${normalizedAudio[i - 1]} -> ${normalizedAudio[i]}",
                normalizedAudio[i] > normalizedAudio[i - 1]
            )
        }

        // 2. Video track (preserves B-frame reordering while shifting real >2s discontinuities)
        val videoNorm = MonotonicTimestampNormalizer(strictMonotonic = false)
        val rawVideoPts = listOf(
            5_000_000L, // I-frame at 5s -> 0
            5_100_000L, // P-frame -> 100ms
            5_033_333L, // B-frame -> 33.333ms (preserved!)
            5_066_666L, // B-frame -> 66.666ms (preserved!)
            8_000_000L, // later at 8s -> 3s
            0L,         // discontinuity reset to 0 (>2s backward) -> shifted past 3s!
            33_333L
        )
        val normalizedVideo = rawVideoPts.map { videoNorm.normalize(it) }
        assertEquals(0L, normalizedVideo[0])
        assertEquals(100_000L, normalizedVideo[1])
        assertEquals(33_333L, normalizedVideo[2])
        assertEquals(66_666L, normalizedVideo[3])
        assertEquals(3_000_000L, normalizedVideo[4])
        assertTrue(
            "Video discontinuity reset to 0 must shift forward past 3_000_000us (got ${normalizedVideo[5]})",
            normalizedVideo[5] > normalizedVideo[4]
        )
        assertTrue(
            "Post-discontinuity video frame must advance cleanly",
            normalizedVideo[6] > normalizedVideo[5]
        )

        // 3. Common A/V timeline base preserves small sync offset and isolates large epoch mismatches
        val (vClose, aClose) = MonotonicTimestampNormalizer.computeCommonTimelineBase(10_000_000L, 10_021_333L)
        assertEquals(10_000_000L, vClose)
        assertEquals(10_000_000L, aClose)

        val (vFar, aFar) = MonotonicTimestampNormalizer.computeCommonTimelineBase(90_000_000_000L, 0L)
        assertEquals(90_000_000_000L, vFar)
        assertEquals(0L, aFar)
    }

    @Test
    fun throttledProgressReporter_emitsMonotonicThrottledUpdatesFromZeroToHundred() {
        val clock = AtomicLong(1_000L)
        val emitted = mutableListOf<Int>()
        val reporter = ThrottledProgressReporter(
            minIntervalMs = 250L,
            minDeltaPercent = 2,
            clockMs = { clock.get() },
            onProgress = { emitted.add(it) }
        )

        reporter.report(0)
        reporter.report(1)   // delta < 2 and elapsed = 0 -> throttled
        reporter.report(1)   // duplicate -> ignored
        clock.addAndGet(300L)
        reporter.report(1)   // interval >= 250ms -> emitted!
        reporter.report(0)   // regression -> ignored!
        reporter.report(3)   // delta >= 2 -> emitted immediately
        reporter.report(42)
        reporter.report(10)  // regression -> ignored!
        reporter.complete()  // always emits 100
        reporter.complete()  // duplicate 100 -> ignored

        assertEquals(listOf(0, 1, 3, 42, 100), emitted)
    }

    @Test
    fun midMergeCancellation_exitsPromptlyCleansTempFilesAndNeverRemainsStuckInMerging() = runBlocking {
        val taskId = repository.createTask(
            url = "https://example.com/stream/video.m3u8",
            customFileName = "big_movie.mp4",
            threadCount = 4,
            downloadType = DownloadType.HLS,
            totalSegments = 2
        )
        val taskDir = fileExporter.getHlsTaskDir(context, taskId, createIfMissing = true)
        val seg0 = File(taskDir, "seg_000000.ts").apply { writeBytes(ByteArray(1024) { 1 }) }
        val seg1 = File(taskDir, "seg_000001.ts").apply { writeBytes(ByteArray(1024) { 2 }) }
        repository.replaceHlsSegments(
            taskId,
            listOf(
                HlsSegmentEntity(
                    taskId = taskId,
                    segmentIndex = 0,
                    segmentUrl = "https://example.com/stream/seg0.ts",
                    durationSeconds = 4.0,
                    localFilePath = seg0.absolutePath,
                    downloadedBytes = seg0.length(),
                    isCompleted = true
                ),
                HlsSegmentEntity(
                    taskId = taskId,
                    segmentIndex = 1,
                    segmentUrl = "https://example.com/stream/seg1.ts",
                    durationSeconds = 4.0,
                    localFilePath = seg1.absolutePath,
                    downloadedBytes = seg1.length(),
                    isCompleted = true
                )
            )
        )

        val mergeEntered = CompletableDeferred<Unit>()
        val tempOutputCreated = CompletableDeferred<File>()
        val progressUpdates = CopyOnWriteArrayList<Int>()

        val cancellableMuxer = object : HlsMuxer {
            override suspend fun mergeAndRemux(
                taskDir: File,
                initSegmentFile: File?,
                videoSegments: List<HlsLocalSegment>,
                audioInitSegmentFile: File?,
                audioSegments: List<HlsLocalSegment>,
                clipStartMs: Long?,
                clipEndMs: Long?,
                onProgress: ((Int) -> Unit)?
            ): HlsMuxResult {
                onProgress?.invoke(0)
                File(taskDir, "concat_video.ts").writeBytes(ByteArray(512))
                val partialOut = File(taskDir, "output_final.mp4").apply { writeBytes(ByteArray(256)) }
                onProgress?.invoke(35)
                tempOutputCreated.complete(partialOut)
                mergeEntered.complete(Unit)
                // Suspend until cancelled
                kotlinx.coroutines.awaitCancellation()
            }
        }

        val engine = HlsDownloadEngine(
            context = context,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            playlistParser = HlsPlaylistParser(okHttpClient),
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            segmentMuxer = cancellableMuxer
        )

        val job = launch(Dispatchers.IO) {
            engine.downloadTask(taskId) { snap ->
                snap.mergeProgressPercent?.let { progressUpdates.add(it) }
            }
        }

        mergeEntered.await()
        val partialOut = tempOutputCreated.await()
        assertTrue("Expected partial merge file while merging", partialOut.exists())
        assertTrue("Expected live merge progress > 0 before cancel", progressUpdates.any { it >= 35 })

        job.cancel(CancellationException("User paused during merge"))
        job.join()

        val updatedTask = repository.getTask(taskId)
        assertNotNull(updatedTask)
        assertEquals(
            "Task cancelled mid-merge must transition cleanly out of MERGING to PAUSED",
            DownloadStatus.PAUSED,
            updatedTask!!.status
        )
        assertFalse("Partial output_final.mp4 must be deleted on mid-merge cancel", partialOut.exists())
        assertFalse(
            "Intermediate concat_video.ts must be deleted on mid-merge cancel",
            File(taskDir, "concat_video.ts").exists()
        )
    }

    @Test
    fun muxerFailure_transitionsHlsAndDashTasksCleanlyToFailedWithErrorMessage() = runBlocking {
        // 1. HLS failure during MERGING
        val hlsTaskId = repository.createTask(
            url = "https://example.com/hls/video.m3u8",
            customFileName = "broken_hls.mp4",
            threadCount = 4,
            downloadType = DownloadType.HLS,
            totalSegments = 1
        )
        val hlsDir = fileExporter.getHlsTaskDir(context, hlsTaskId, createIfMissing = true)
        val hlsSeg = File(hlsDir, "seg_000000.ts").apply { writeBytes(ByteArray(512) { 7 }) }
        repository.replaceHlsSegments(
            hlsTaskId,
            listOf(
                HlsSegmentEntity(
                    taskId = hlsTaskId,
                    segmentIndex = 0,
                    segmentUrl = "https://example.com/hls/seg0.ts",
                    durationSeconds = 4.0,
                    localFilePath = hlsSeg.absolutePath,
                    downloadedBytes = hlsSeg.length(),
                    isCompleted = true
                )
            )
        )

        val failingHlsMuxer = object : HlsMuxer {
            override suspend fun mergeAndRemux(
                taskDir: File,
                initSegmentFile: File?,
                videoSegments: List<HlsLocalSegment>,
                audioInitSegmentFile: File?,
                audioSegments: List<HlsLocalSegment>,
                clipStartMs: Long?,
                clipEndMs: Long?,
                onProgress: ((Int) -> Unit)?
            ): HlsMuxResult {
                File(taskDir, "concat_video.ts").writeBytes(ByteArray(128))
                File(taskDir, "output_final.mp4").writeBytes(ByteArray(64))
                throw IOException("Simulated HLS remux IO failure")
            }
        }

        val hlsEngine = HlsDownloadEngine(
            context = context,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            playlistParser = HlsPlaylistParser(okHttpClient),
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            segmentMuxer = failingHlsMuxer
        )

        var hlsThrew = false
        try {
            hlsEngine.downloadTask(hlsTaskId)
        } catch (_: IOException) {
            hlsThrew = true
        }
        assertTrue(hlsThrew)

        val failedHls = repository.getTask(hlsTaskId)!!
        assertEquals(DownloadStatus.FAILED, failedHls.status)
        assertTrue(failedHls.errorMessage?.contains("Simulated HLS remux IO failure") == true)
        assertFalse(File(hlsDir, "concat_video.ts").exists())
        assertFalse(File(hlsDir, "output_final.mp4").exists())

        // 2. DASH failure during MERGING
        val dashTaskId = repository.createTask(
            url = "https://example.com/dash/manifest.mpd",
            customFileName = "broken_dash.mp4",
            threadCount = 4,
            downloadType = DownloadType.DASH,
            totalSegments = 1
        )
        val dashDir = fileExporter.getDashTaskDir(context, dashTaskId, createIfMissing = true)
        val dashSeg = File(dashDir, "v_seg_000000.m4s").apply { writeBytes(ByteArray(512) { 9 }) }
        repository.replaceHlsSegments(
            dashTaskId,
            listOf(
                HlsSegmentEntity(
                    taskId = dashTaskId,
                    segmentIndex = 0,
                    segmentUrl = "https://example.com/dash/v0.m4s",
                    durationSeconds = 4.0,
                    localFilePath = dashSeg.absolutePath,
                    downloadedBytes = dashSeg.length(),
                    isCompleted = true,
                    trackType = HlsSegmentEntity.TRACK_TYPE_VIDEO
                )
            )
        )

        val failingDashMuxer = object : DashMuxer {
            override suspend fun concatenateAndMux(
                taskDir: File,
                videoInitFile: File?,
                videoSegmentFiles: List<File>,
                audioInitFile: File?,
                audioSegmentFiles: List<File>
            ): DashMuxResult {
                File(taskDir, "concat_video.m4v").writeBytes(ByteArray(128))
                File(taskDir, "output_final.mp4").writeBytes(ByteArray(64))
                throw IOException("Simulated DASH remux failure")
            }
        }

        val dashEngine = DashDownloadEngine(
            context = context,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            manifestParser = DashManifestParser(okHttpClient),
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            segmentMuxer = failingDashMuxer
        )

        var dashThrew = false
        try {
            dashEngine.downloadTask(dashTaskId)
        } catch (_: IOException) {
            dashThrew = true
        }
        assertTrue(dashThrew)

        val failedDash = repository.getTask(dashTaskId)!!
        assertEquals(DownloadStatus.FAILED, failedDash.status)
        assertTrue(failedDash.errorMessage?.contains("Simulated DASH remux failure") == true)
        assertFalse(File(dashDir, "concat_video.m4v").exists())
        assertFalse(File(dashDir, "output_final.mp4").exists())
    }

    @Test
    fun startupOrphanRecovery_transitionsStaleMergingTasksToPausedAndCleansMergeArtifacts() = runBlocking {
        val hlsTaskId = repository.createTask(
            url = "https://example.com/orphaned/master.m3u8",
            customFileName = "orphan_hls.mp4",
            threadCount = 8,
            downloadType = DownloadType.HLS,
            totalSegments = 1511
        )
        val taskDir = fileExporter.getHlsTaskDir(context, hlsTaskId, createIfMissing = true)
        val rawSegment = File(taskDir, "seg_000000.ts").apply { writeBytes(ByteArray(256)) }
        val staleConcat = File(taskDir, "concat_video.ts").apply { writeBytes(ByteArray(512)) }
        val staleOutput = File(taskDir, "output_final.mp4").apply { writeBytes(ByteArray(128)) }

        repository.updateTaskHlsMetadata(
            taskId = hlsTaskId,
            totalSegments = 1511,
            completedSegments = 1511,
            tempDirPath = taskDir.absolutePath
        )
        repository.updateTaskStatus(hlsTaskId, DownloadStatus.MERGING, errorMessage = null)
        assertEquals(DownloadStatus.MERGING, repository.getTask(hlsTaskId)!!.status)

        // Simulate app/service startup recovery after process kill
        repository.recoverInterruptedTasks()

        val recovered = repository.getTask(hlsTaskId)!!
        assertEquals(DownloadStatus.PAUSED, recovered.status)
        assertFalse("Stale concat_video.ts must be cleaned during recovery", staleConcat.exists())
        assertFalse("Stale output_final.mp4 must be cleaned during recovery", staleOutput.exists())
        assertTrue("Downloaded raw segment should remain intact for clean resume", rawSegment.exists())
    }

    @Test
    fun assembleSegmentsToFile_deletesConsumedSegmentsAndIsCancellable() = runBlocking {
        val workDir = File(context.cacheDir, "assemble_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val segA = File(workDir, "seg_0.ts").apply { writeBytes("AAAA".toByteArray()) }
            val segB = File(workDir, "seg_1.ts").apply { writeBytes("BBBB".toByteArray()) }
            val out = File(workDir, "concat_video.ts")
            val progressBytes = mutableListOf<Long>()

            FastStreamRemuxer.assembleSegmentsToFile(
                initFile = null,
                segmentFiles = listOf(segA, segB),
                destinationFile = out,
                deleteConsumedSegments = true,
                missingSegmentError = { "missing ${it.name}" },
                onBytesCopied = { progressBytes.add(it) }
            )

            assertEquals("AAAABBBB", out.readText())
            assertFalse("Consumed segment A should be deleted immediately", segA.exists())
            assertFalse("Consumed segment B should be deleted immediately", segB.exists())
            assertTrue(progressBytes.last() == 8L)
        } finally {
            workDir.deleteRecursively()
        }
    }
}
