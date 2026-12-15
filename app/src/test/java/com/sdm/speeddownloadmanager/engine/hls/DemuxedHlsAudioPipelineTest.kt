package com.sdm.speeddownloadmanager.engine.hls

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.ExportedFileInfo
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.dash.DashSegmentMuxer
import com.sdm.speeddownloadmanager.engine.media.FastStreamRemuxer
import com.sdm.speeddownloadmanager.engine.media.RemuxTrackSummary
import com.sdm.speeddownloadmanager.ui.resolveHlsMasterSelection
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DemuxedHlsAudioPipelineTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var bandwidthLimiter: BandwidthLimiter
    private lateinit var exportedDir: File
    private lateinit var fileExporter: FileExporter
    private lateinit var repository: DownloadRepository
    private lateinit var okHttpClient: OkHttpClient
    private var server: SimpleLoopbackHttpServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsRepository = SettingsRepository(context)
        bandwidthLimiter = BandwidthLimiter(settingsRepository)
        exportedDir = File(context.cacheDir, "hls_demux_exports_${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
        fileExporter = FileExporter(
            settingsRepository = settingsRepository,
            mediaStoreExporterOverride = { _, tempFile, fileName, _, relativePath, category, targetSubdir ->
                val dest = File(exportedDir, fileName)
                tempFile.copyTo(dest, overwrite = true)
                ExportedFileInfo(
                    uriString = dest.toURI().toString(),
                    actualFileName = dest.name,
                    actualRelativePath = relativePath,
                    category = category,
                    targetSubdir = targetSubdir
                )
            }
        )
        repository = DownloadRepository(
            downloadDao = database.downloadDao(),
            appContext = context,
            fileExporter = fileExporter
        )
        okHttpClient = OkHttpClient()
    }

    @After
    fun tearDown() {
        runCatching { server?.close() }
        server = null
        runCatching { database.close() }
        runCatching { exportedDir.deleteRecursively() }
        runCatching { fileExporter.getTempDownloadsDir(context).deleteRecursively() }
    }

    // =========================================================================
    // 1. Quality Picker / Master Parser audio rendition preservation tests
    // =========================================================================

    @Test
    fun qualityPickerSelection_preservesPairedAudioWithDefaultYesWithoutDefaultYesAndAudioOnly() {
        val parser = HlsPlaylistParser(okHttpClient)

        // Case A: AUDIO="group" + DEFAULT=YES
        val masterWithDefault = parser.parsePlaylist(
            baseUrl = "https://cdn.example.com/hls/master.m3u8".toHttpUrl(),
            content = """
                #EXTM3U
                #EXT-X-VERSION:7
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud-hi",NAME="Japanese",LANGUAGE="ja",DEFAULT=NO,AUTOSELECT=YES,URI="audio/ja.m3u8"
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud-hi",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="audio/en.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080,AUDIO="aud-hi"
                video/1080p.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,AUDIO="aud-hi"
                video/720p.m3u8
            """.trimIndent()
        ) as HlsInspectionResult.MasterPlaylist

        val sel1080 = resolveHlsMasterSelection(
            master = masterWithDefault,
            selectedVariantIndex = 0,
            selectedAudioOnlyUrl = null,
            requestedFileName = "movie.mp4"
        )
        assertFalse(sel1080.isAudioOnly)
        assertEquals("https://cdn.example.com/hls/video/1080p.m3u8", sel1080.mediaUrl)
        assertEquals("https://cdn.example.com/hls/audio/en.m3u8", sel1080.audioPlaylistUrl)
        assertEquals("movie.mp4", sel1080.fileName)

        // Switching from Audio only back to 720p still preserves paired audio URL & restores .mp4
        val selAudioOnly = resolveHlsMasterSelection(
            master = masterWithDefault,
            selectedVariantIndex = 0,
            selectedAudioOnlyUrl = "https://cdn.example.com/hls/audio/ja.m3u8",
            requestedFileName = "movie.mp4"
        )
        assertTrue(selAudioOnly.isAudioOnly)
        assertEquals("https://cdn.example.com/hls/audio/ja.m3u8", selAudioOnly.mediaUrl)
        assertNull(selAudioOnly.audioPlaylistUrl)
        assertEquals("movie.m4a", selAudioOnly.fileName)

        val sel720Back = resolveHlsMasterSelection(
            master = masterWithDefault,
            selectedVariantIndex = 1,
            selectedAudioOnlyUrl = null,
            requestedFileName = "movie.m4a"
        )
        assertFalse(sel720Back.isAudioOnly)
        assertEquals("https://cdn.example.com/hls/video/720p.m3u8", sel720Back.mediaUrl)
        assertEquals("https://cdn.example.com/hls/audio/en.m3u8", sel720Back.audioPlaylistUrl)
        assertEquals("movie.mp4", sel720Back.fileName)

        // Case B: AUDIO="group" WITHOUT DEFAULT=YES (falls back to first available audio rendition)
        val masterWithoutDefault = parser.parsePlaylist(
            baseUrl = "https://cdn.example.com/hls/no_default.m3u8".toHttpUrl(),
            content = """
                #EXTM3U
                #EXT-X-VERSION:6
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="grp1",NAME="Track 1",URI="audio/track1.m3u8"
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="grp1",NAME="Track 2",URI="audio/track2.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080,AUDIO="grp1"
                video/1080p.m3u8
            """.trimIndent()
        ) as HlsInspectionResult.MasterPlaylist

        val selNoDefault = resolveHlsMasterSelection(
            master = masterWithoutDefault,
            selectedVariantIndex = 0,
            selectedAudioOnlyUrl = null,
            requestedFileName = "clip.mp4"
        )
        assertEquals("https://cdn.example.com/hls/video/1080p.m3u8", selNoDefault.mediaUrl)
        assertEquals("https://cdn.example.com/hls/audio/track1.m3u8", selNoDefault.audioPlaylistUrl)

        // Case C: Non-standard master where #EXT-X-STREAM-INF omits AUDIO= on video-only codec
        val masterOmittedAudioAttr = parser.parsePlaylist(
            baseUrl = "https://cdn.example.com/hls/omitted_attr.m3u8".toHttpUrl(),
            content = """
                #EXTM3U
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Main",DEFAULT=YES,URI="audio/main.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080,CODECS="avc1.640028"
                video/1080p.m3u8
            """.trimIndent()
        ) as HlsInspectionResult.MasterPlaylist

        val selOmittedAttr = resolveHlsMasterSelection(
            master = masterOmittedAudioAttr,
            selectedVariantIndex = 0,
            selectedAudioOnlyUrl = null,
            requestedFileName = "omitted.mp4"
        )
        assertEquals("https://cdn.example.com/hls/audio/main.m3u8", selOmittedAttr.audioPlaylistUrl)
    }

    @Test
    fun resolveMediaPlaylists_preservesAudioPlaylistEvenWhenAudioOmitsEndlist() = runBlocking {
        val videoPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.0,
            v0.ts
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray()

        // Companion audio playlist intentionally omits #EXT-X-ENDLIST (sloppy CDN quirk)
        val audioPlaylistNoEndList = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.0,
            a0.aac
            #EXTINF:4.0,
            a1.aac
        """.trimIndent().toByteArray()

        val srv = SimpleLoopbackHttpServer(
            routes = mapOf(
                "/hls/video.m3u8" to MockRoute(200, "application/vnd.apple.mpegurl", videoPlaylist),
                "/hls/audio.m3u8" to MockRoute(200, "application/vnd.apple.mpegurl", audioPlaylistNoEndList)
            )
        ).also { server = it }

        val parser = HlsPlaylistParser(okHttpClient)
        val resolved = parser.resolveMediaPlaylists(
            url = srv.url("/hls/video.m3u8"),
            explicitAudioPlaylistUrl = srv.url("/hls/audio.m3u8")
        )

        val audioPlaylist = resolved.audioPlaylist
        assertNotNull("Companion audio playlist must NOT be silently dropped", audioPlaylist)
        assertEquals(2, audioPlaylist!!.segments.size)
        assertFalse(audioPlaylist.isLiveStream)
    }

    // =========================================================================
    // 2. HlsDownloadEngine work-stealing downloads video + audio + #EXT-X-MAP
    // =========================================================================

    @Test
    fun hlsDownloadEngine_workStealingDownloadsAllVideoAndAudioSegmentsPlusInitMaps() = runBlocking {
        val videoInitBytes = "FTYP_VIDEO_INIT_BOX".toByteArray()
        val audioInitBytes = "FTYP_AUDIO_INIT_BOX".toByteArray()
        val videoSegPayloads = (0 until 5).map { idx -> "VIDEO_SEGMENT_PAYLOAD_$idx".toByteArray() }
        val audioSegPayloads = (0 until 5).map { idx -> "AUDIO_SEGMENT_PAYLOAD_$idx".toByteArray() }

        val videoM3u8 = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:7")
            appendLine("#EXT-X-TARGETDURATION:4")
            appendLine("#EXT-X-MAP:URI=\"init_video.mp4\"")
            for (i in 0 until 5) {
                appendLine("#EXTINF:4.0,")
                appendLine("vseg_$i.m4s")
            }
            appendLine("#EXT-X-ENDLIST")
        }.toByteArray()

        val audioM3u8 = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:7")
            appendLine("#EXT-X-TARGETDURATION:4")
            appendLine("#EXT-X-MAP:URI=\"init_audio.mp4\"")
            for (i in 0 until 5) {
                appendLine("#EXTINF:4.0,")
                appendLine("aseg_$i.m4s")
            }
            appendLine("#EXT-X-ENDLIST")
        }.toByteArray()

        val routes = mutableMapOf<String, MockRoute>(
            "/stream/video.m3u8" to MockRoute(200, "application/vnd.apple.mpegurl", videoM3u8),
            "/stream/audio.m3u8" to MockRoute(200, "application/vnd.apple.mpegurl", audioM3u8),
            "/stream/init_video.mp4" to MockRoute(200, "video/mp4", videoInitBytes),
            "/stream/init_audio.mp4" to MockRoute(200, "audio/mp4", audioInitBytes)
        )
        for (i in 0 until 5) {
            routes["/stream/vseg_$i.m4s"] = MockRoute(200, "video/iso.segment", videoSegPayloads[i])
            routes["/stream/aseg_$i.m4s"] = MockRoute(200, "audio/iso.segment", audioSegPayloads[i])
        }

        val srv = SimpleLoopbackHttpServer(routes).also { server = it }

        val taskId = repository.createTask(
            url = srv.url("/stream/video.m3u8"),
            customFileName = "demuxed_movie.mp4",
            threadCount = 4,
            downloadType = DownloadType.HLS,
            audioPlaylistUrl = srv.url("/stream/audio.m3u8")
        )
        registerAmpleDisk(fileExporter.getHlsTaskDir(context, taskId, createIfMissing = true))

        var capturedVideoInitBytes: ByteArray? = null
        var capturedAudioInitBytes: ByteArray? = null
        var capturedVideoPayloads: List<ByteArray> = emptyList()
        var capturedAudioPayloads: List<ByteArray> = emptyList()

        val capturingMuxer = object : HlsMuxer {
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
                capturedVideoInitBytes = initSegmentFile?.readBytes()
                capturedAudioInitBytes = audioInitSegmentFile?.readBytes()
                capturedVideoPayloads = videoSegments.map { it.file.readBytes() }
                capturedAudioPayloads = audioSegments.map { it.file.readBytes() }
                val out = File(taskDir, "output_final.mp4").apply {
                    writeBytes("MUXED_MP4_WITH_AUDIO".toByteArray())
                }
                onProgress?.invoke(100)
                return HlsMuxResult(
                    outputFile = out,
                    mimeType = "video/mp4",
                    fileExtension = "mp4",
                    usedFallback = false
                )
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
            segmentMuxer = capturingMuxer
        )

        engine.downloadTask(taskId)

        val finished = repository.getTask(taskId)!!
        assertEquals(DownloadStatus.COMPLETED, finished.status)
        assertArrayEquals("Video #EXT-X-MAP init segment must match", videoInitBytes, capturedVideoInitBytes)
        assertArrayEquals("Audio #EXT-X-MAP init segment must match", audioInitBytes, capturedAudioInitBytes)
        assertEquals(5, capturedVideoPayloads.size)
        assertEquals(5, capturedAudioPayloads.size)
        for (i in 0 until 5) {
            assertArrayEquals(videoSegPayloads[i], capturedVideoPayloads[i])
            assertArrayEquals(audioSegPayloads[i], capturedAudioPayloads[i])
        }
    }

    // =========================================================================
    // 3. FastStreamRemuxer ADTS/ID3 helpers + HlsSegmentMuxer / DashSegmentMuxer
    //    audio verification guard & safe Media3 fallback with intact inputs
    // =========================================================================

    @Test
    fun fastStreamRemuxer_parsesAdtsBuildsCsd0AndStripsId3v2OnAssembly() = runBlocking {
        // Construct a valid 7-byte ADTS header for AAC-LC (profile=1 -> AOT=2), 48kHz (idx=3), stereo (ch=2)
        // Frame length = 7 header + 16 payload = 23 bytes
        val payload = ByteArray(16) { (0xA0 + it).toByte() }
        val adtsFrame = buildSyntheticAdtsFrame(
            audioObjectType = 2,
            samplingFreqIndex = 3,
            channelConfig = 2,
            payload = payload
        )

        val parsed = FastStreamRemuxer.parseAdtsHeader(adtsFrame)
        assertNotNull("Valid ADTS header must parse", parsed)
        assertEquals(7, parsed!!.headerLength)
        assertEquals(23, parsed.frameLength)
        assertEquals(2, parsed.audioObjectType)
        assertEquals(3, parsed.samplingFreqIndex)
        assertEquals(2, parsed.channelConfig)

        val csd0 = FastStreamRemuxer.buildAacAudioSpecificConfig(
            audioObjectType = parsed.audioObjectType,
            samplingFreqIndex = parsed.samplingFreqIndex,
            channelConfig = parsed.channelConfig
        )
        // AAC-LC (2) + 48kHz (3) + stereo (2) -> 0x11 0x90
        assertArrayEquals(byteArrayOf(0x11.toByte(), 0x90.toByte()), csd0)

        // Wrap two ADTS segments with HLS ID3v2 PRIV tags and verify stripLeadingId3v2 removes BOTH tags cleanly
        val id3Tag = buildSyntheticId3v2Tag(payloadSize = 18)
        assertEquals(28, FastStreamRemuxer.computeLeadingId3v2Size(id3Tag))

        val workDir = File(context.cacheDir, "adts_id3_${System.nanoTime()}").apply { mkdirs() }
        try {
            val seg0 = File(workDir, "aud_0.aac").apply { writeBytes(id3Tag + adtsFrame) }
            val seg1 = File(workDir, "aud_1.aac").apply { writeBytes(id3Tag + adtsFrame) }
            val concat = File(workDir, "concat_audio.aac")

            assertTrue("ID3-prefixed ADTS segment must be recognized as raw ADTS AAC", FastStreamRemuxer.isRawAdtsAacFile(seg0))

            FastStreamRemuxer.assembleSegmentsToFile(
                initFile = null,
                segmentFiles = listOf(seg0, seg1),
                destinationFile = concat,
                deleteConsumedSegments = false,
                stripLeadingId3v2 = true,
                missingSegmentError = { "missing ${it.name}" }
            )

            assertArrayEquals(adtsFrame + adtsFrame, concat.readBytes())
            assertTrue("Raw segment 0 must remain intact before remux verification", seg0.exists())
            assertTrue("Raw segment 1 must remain intact before remux verification", seg1.exists())
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun hlsSegmentMuxer_rejectsMutedPrimaryOutputAndFallsBackToMedia3WithIntactInputs() = runBlocking {
        val taskDir = File(context.cacheDir, "hls_guard_fallback_${System.nanoTime()}").apply { mkdirs() }
        registerAmpleDisk(taskDir)

        try {
            val videoInit = File(taskDir, "init_segment.mp4").apply { writeBytes("VIDEO_INIT".toByteArray()) }
            val audioInit = File(taskDir, "init_audio_segment.mp4").apply { writeBytes("AUDIO_INIT".toByteArray()) }
            val videoSeg = File(taskDir, "seg_000000.m4s").apply { writeBytes("VIDEO_SEG_DATA".toByteArray()) }
            val audioSeg = File(taskDir, "aud_seg_000000.m4s").apply { writeBytes("AUDIO_SEG_DATA".toByteArray()) }

            val primaryCalls = AtomicInteger(0)
            val fallbackCalls = AtomicInteger(0)
            val verifierCalls = AtomicInteger(0)
            var rawInputsIntactDuringFallback = false
            var localMasterReferencedVideoAndAudio = false
            var localVideoReferencedInitMap = false
            var localAudioReferencedInitMap = false

            val muxer = HlsSegmentMuxer(
                context = context,
                fastRemuxRunner = { _, _, outputFile, _, _, onProgress ->
                    primaryCalls.incrementAndGet()
                    onProgress?.invoke(0.8f)
                    // Simulate FastStreamRemuxer producing a MUTED mp4 (audio missing!)
                    outputFile.writeBytes("MUTED_PRIMARY_MP4".toByteArray())
                    RemuxTrackSummary(
                        hasVideo = true,
                        hasAudio = false,
                        sampleCount = 30,
                        durationUs = 1_000_000L,
                        videoSampleCount = 30,
                        audioSampleCount = 0
                    )
                },
                outputVerifier = { outputFile, expectVideo, expectAudio ->
                    verifierCalls.incrementAndGet()
                    assertTrue("Dual-track HLS must assert expectVideo=true", expectVideo)
                    assertTrue("Dual-track HLS must assert expectAudio=true", expectAudio)
                    val content = outputFile.readText()
                    if (content == "MUTED_PRIMARY_MP4") {
                        throw IOException("Post-remux verification failed: output MP4 is missing expected audio track")
                    }
                    assertEquals("MEDIA3_SYNCED_AV_MP4", content)
                    RemuxTrackSummary(
                        hasVideo = true,
                        hasAudio = true,
                        sampleCount = 60,
                        durationUs = 1_000_000L,
                        videoSampleCount = 30,
                        audioSampleCount = 30,
                        firstVideoPtsUs = 0L,
                        firstAudioPtsUs = 0L
                    )
                },
                media3PlaylistFallbackRunner = { playlistFile, outputFile, _, _, onProgress ->
                    fallbackCalls.incrementAndGet()
                    // CRITICAL: Raw segments + #EXT-X-MAP init files MUST still be intact on disk during fallback!
                    rawInputsIntactDuringFallback =
                        videoSeg.exists() && videoSeg.length() > 0L &&
                        audioSeg.exists() && audioSeg.length() > 0L &&
                        videoInit.exists() && videoInit.length() > 0L &&
                        audioInit.exists() && audioInit.length() > 0L

                    val masterText = playlistFile.readText()
                    val localVideoText = File(taskDir, "local_video.m3u8").readText()
                    val localAudioText = File(taskDir, "local_audio.m3u8").readText()
                    localMasterReferencedVideoAndAudio =
                        masterText.contains("TYPE=AUDIO") &&
                        masterText.contains("local_audio.m3u8") &&
                        masterText.contains("local_video.m3u8")
                    localVideoReferencedInitMap = localVideoText.contains("#EXT-X-MAP:URI=\"init_segment.mp4\"")
                    localAudioReferencedInitMap = localAudioText.contains("#EXT-X-MAP:URI=\"init_audio_segment.mp4\"")

                    onProgress(50)
                    outputFile.writeBytes("MEDIA3_SYNCED_AV_MP4".toByteArray())
                    onProgress(100)
                }
            )

            val result = muxer.mergeAndRemux(
                taskDir = taskDir,
                initSegmentFile = videoInit,
                videoSegments = listOf(HlsLocalSegment(videoSeg, 4.0)),
                audioInitSegmentFile = audioInit,
                audioSegments = listOf(HlsLocalSegment(audioSeg, 4.0))
            )

            assertEquals(1, primaryCalls.get())
            assertEquals(1, fallbackCalls.get())
            assertEquals(2, verifierCalls.get())
            assertTrue("Raw segments and init maps MUST remain intact for Media3 fallback", rawInputsIntactDuringFallback)
            assertTrue("local_master.m3u8 must link local_video.m3u8 + local_audio.m3u8", localMasterReferencedVideoAndAudio)
            assertTrue("local_video.m3u8 must preserve #EXT-X-MAP", localVideoReferencedInitMap)
            assertTrue("local_audio.m3u8 must preserve #EXT-X-MAP", localAudioReferencedInitMap)
            assertEquals("MEDIA3_SYNCED_AV_MP4", result.outputFile.readText())
            assertEquals("mp4", result.fileExtension)

            // Only AFTER verified completion should raw segments & temp playlists be cleaned up
            assertFalse("Raw video segment should be deleted after verified success", videoSeg.exists())
            assertFalse("Raw audio segment should be deleted after verified success", audioSeg.exists())
            assertFalse("Video init segment should be deleted after verified success", videoInit.exists())
            assertFalse("Audio init segment should be deleted after verified success", audioInit.exists())
            assertFalse("local_master.m3u8 must be deleted in finally", File(taskDir, "local_master.m3u8").exists())
        } finally {
            taskDir.deleteRecursively()
        }
    }

    @Test
    fun hlsAndDashMuxers_failCleanlyWithoutExportingMutedMp4WhenFallbackAlsoLacksAudio() = runBlocking {
        // 1. HLS dual-track: primary + both Media3 fallbacks fail audio verification -> throws NonRetryableDownloadException
        val hlsDir = File(context.cacheDir, "hls_fail_muted_${System.nanoTime()}").apply { mkdirs() }
        registerAmpleDisk(hlsDir)
        try {
            val vSeg = File(hlsDir, "seg_000000.ts").apply { writeBytes("VIDEO".toByteArray()) }
            val aSeg = File(hlsDir, "aud_seg_000000.aac").apply { writeBytes("AUDIO".toByteArray()) }

            val hlsMuxer = HlsSegmentMuxer(
                context = context,
                fastRemuxRunner = { _, _, out, _, _, _ ->
                    out.writeBytes("MUTED_1".toByteArray())
                    RemuxTrackSummary(hasVideo = true, hasAudio = false, sampleCount = 10, durationUs = 1_000_000L)
                },
                outputVerifier = { _, _, _ ->
                    throw IOException("Missing audio track in output MP4")
                },
                media3PlaylistFallbackRunner = { _, out, _, _, _ ->
                    out.writeBytes("MUTED_2".toByteArray())
                },
                media3ConcatFallbackRunner = { _, _, out, _, _, _ ->
                    out.writeBytes("MUTED_3".toByteArray())
                }
            )

            var hlsFailedCleanly = false
            try {
                hlsMuxer.mergeAndRemux(
                    taskDir = hlsDir,
                    initSegmentFile = null,
                    videoSegments = listOf(HlsLocalSegment(vSeg, 4.0)),
                    audioInitSegmentFile = null,
                    audioSegments = listOf(HlsLocalSegment(aSeg, 4.0))
                )
            } catch (_: NonRetryableDownloadException) {
                hlsFailedCleanly = true
            }
            assertTrue("HLS must refuse to export muted MP4 when audio was expected", hlsFailedCleanly)
            assertFalse("Muted output_final.mp4 must be deleted", File(hlsDir, "output_final.mp4").exists())
            assertTrue("Raw video segment must remain intact on failed merge", vSeg.exists())
            assertTrue("Raw audio segment must remain intact on failed merge", aSeg.exists())
        } finally {
            hlsDir.deleteRecursively()
        }

        // 2. DASH dual-track: primary muted -> fallback succeeds with intact concat/raw inputs
        val dashDir = File(context.cacheDir, "dash_guard_fallback_${System.nanoTime()}").apply { mkdirs() }
        registerAmpleDisk(dashDir)
        try {
            val vSeg = File(dashDir, "vseg_000000.m4s").apply { writeBytes("DASH_V".toByteArray()) }
            val aSeg = File(dashDir, "aseg_000000.m4s").apply { writeBytes("DASH_A".toByteArray()) }
            var inputsIntactForDashFallback = false

            val dashMuxer = DashSegmentMuxer(
                context = context,
                fastRemuxRunner = { _, _, out, _ ->
                    out.writeBytes("DASH_MUTED".toByteArray())
                    RemuxTrackSummary(hasVideo = true, hasAudio = false, sampleCount = 10, durationUs = 1_000_000L)
                },
                outputVerifier = { out, expectVideo, expectAudio ->
                    assertTrue(expectVideo && expectAudio)
                    if (out.readText() == "DASH_MUTED") {
                        throw IOException("DASH output missing audio track")
                    }
                    RemuxTrackSummary(hasVideo = true, hasAudio = true, sampleCount = 20, durationUs = 1_000_000L)
                },
                media3FallbackRunner = { vFile, aFile, out, onProgress ->
                    inputsIntactForDashFallback =
                        vSeg.exists() && aSeg.exists() &&
                        vFile != null && vFile.exists() &&
                        aFile != null && aFile.exists()
                    onProgress(100)
                    out.writeBytes("DASH_SYNCED_AV".toByteArray())
                }
            )

            val res = dashMuxer.concatenateAndMux(
                taskDir = dashDir,
                videoInitFile = null,
                videoSegmentFiles = listOf(vSeg),
                audioInitFile = null,
                audioSegmentFiles = listOf(aSeg)
            )
            assertTrue("DASH inputs must stay intact for Media3 fallback", inputsIntactForDashFallback)
            assertEquals("DASH_SYNCED_AV", res.outputFile.readText())
            assertFalse("DASH raw video segment deleted after verified success", vSeg.exists())
            assertFalse("DASH raw audio segment deleted after verified success", aSeg.exists())
        } finally {
            dashDir.deleteRecursively()
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun registerAmpleDisk(dir: File) {
        dir.mkdirs()
        ShadowStatFs.registerStats(dir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        ShadowStatFs.registerStats(context.cacheDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        ShadowStatFs.registerStats(context.filesDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
    }

    private fun buildSyntheticAdtsFrame(
        audioObjectType: Int,
        samplingFreqIndex: Int,
        channelConfig: Int,
        payload: ByteArray
    ): ByteArray {
        val frameLength = 7 + payload.size
        val profile = (audioObjectType - 1) and 0x03
        val header = ByteArray(7)
        header[0] = 0xFF.toByte()
        header[1] = 0xF1.toByte() // MPEG-4, Layer 0, protection_absent=1 (7-byte header)
        header[2] = ((profile shl 6) or ((samplingFreqIndex and 0x0F) shl 2) or ((channelConfig shr 2) and 0x01)).toByte()
        header[3] = (((channelConfig and 0x03) shl 6) or ((frameLength shr 11) and 0x03)).toByte()
        header[4] = ((frameLength shr 3) and 0xFF).toByte()
        header[5] = (((frameLength and 0x07) shl 5) or 0x1F).toByte()
        header[6] = 0xFC.toByte()
        return header + payload
    }

    private fun buildSyntheticId3v2Tag(payloadSize: Int): ByteArray {
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            4, 0, // ID3v2.4
            0,    // flags
            ((payloadSize shr 21) and 0x7F).toByte(),
            ((payloadSize shr 14) and 0x7F).toByte(),
            ((payloadSize shr 7) and 0x7F).toByte(),
            (payloadSize and 0x7F).toByte()
        )
        return header + ByteArray(payloadSize) { 0x42 }
    }

    private class MockRoute(
        val statusCode: Int,
        val contentType: String,
        val body: ByteArray
    )

    private class SimpleLoopbackHttpServer(
        private val routes: Map<String, MockRoute>
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val executor: ExecutorService = Executors.newCachedThreadPool()

        init {
            executor.submit {
                while (running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    executor.submit { handleClient(client) }
                }
            }
        }

        fun url(path: String): String = "http://127.0.0.1:${socket.localPort}$path"

        private fun handleClient(client: Socket) {
            client.use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val requestLine = reader.readLine() ?: return
                while (true) {
                    val line = reader.readLine()
                    if (line.isNullOrEmpty()) break
                }
                val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?').orEmpty()
                val route = routes[path] ?: MockRoute(404, "text/plain", "Not Found".toByteArray())
                val out = ByteArrayOutputStream()
                val header = "HTTP/1.1 ${route.statusCode} OK\r\n" +
                    "Content-Type: ${route.contentType}\r\n" +
                    "Content-Length: ${route.body.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(header.toByteArray(Charsets.US_ASCII))
                out.write(route.body)
                sock.getOutputStream().write(out.toByteArray())
                sock.getOutputStream().flush()
            }
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            executor.shutdownNow()
        }
    }
}
