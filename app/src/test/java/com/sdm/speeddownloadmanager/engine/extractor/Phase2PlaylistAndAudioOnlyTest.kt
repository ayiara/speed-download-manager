package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.ui.extractor.ExtractorPhase
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase2PlaylistAndAudioOnlyTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // -------------------------------------------------------------------------
    // 1. YouTube Playlist URL detection (pure playlist vs video + &list=)
    // -------------------------------------------------------------------------

    @Test
    fun youTubePlaylistUrlHelper_distinguishesPurePlaylistVideoInPlaylistAndSingleVideo() {
        // Pure playlist links
        val pureStandard = YouTubePlaylistUrlHelper.detect(
            "https://www.youtube.com/playlist?list=PL9tY0BWXOZFt8abc"
        )
        assertEquals(YouTubeUrlKind.PURE_PLAYLIST, pureStandard.kind)
        assertEquals("PL9tY0BWXOZFt8abc", pureStandard.playlistId)
        assertEquals("https://www.youtube.com/playlist?list=PL9tY0BWXOZFt8abc", pureStandard.canonicalPlaylistUrl)
        assertNull(pureStandard.videoId)
        assertFalse(pureStandard.isAutoMix)

        val pureMusic = YouTubePlaylistUrlHelper.detect(
            "https://music.youtube.com/playlist?list=OLAK5uy_music123"
        )
        assertEquals(YouTubeUrlKind.PURE_PLAYLIST, pureMusic.kind)
        assertEquals("https://music.youtube.com/playlist?list=OLAK5uy_music123", pureMusic.canonicalPlaylistUrl)

        val watchOnlyList = YouTubePlaylistUrlHelper.detect(
            "https://www.youtube.com/watch?list=PLonlylist99"
        )
        assertEquals(YouTubeUrlKind.PURE_PLAYLIST, watchOnlyList.kind)
        assertEquals("PLonlylist99", watchOnlyList.playlistId)

        // Single video carrying &list= parameter
        val watchWithList = YouTubePlaylistUrlHelper.detect(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PL9tY0BWXOZFt8abc&index=3"
        )
        assertEquals(YouTubeUrlKind.VIDEO_IN_PLAYLIST, watchWithList.kind)
        assertEquals("dQw4w9WgXcQ", watchWithList.videoId)
        assertEquals("PL9tY0BWXOZFt8abc", watchWithList.playlistId)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", watchWithList.canonicalVideoUrl)
        assertEquals("https://www.youtube.com/playlist?list=PL9tY0BWXOZFt8abc", watchWithList.canonicalPlaylistUrl)
        assertFalse(watchWithList.isAutoMix)

        val shortWithList = YouTubePlaylistUrlHelper.detect(
            "https://youtu.be/dQw4w9WgXcQ?si=xyz&list=PLshort99"
        )
        assertEquals(YouTubeUrlKind.VIDEO_IN_PLAYLIST, shortWithList.kind)
        assertEquals("dQw4w9WgXcQ", shortWithList.videoId)
        assertEquals("PLshort99", shortWithList.playlistId)
        assertEquals("https://youtu.be/dQw4w9WgXcQ", shortWithList.canonicalVideoUrl)
        assertEquals("https://www.youtube.com/playlist?list=PLshort99", shortWithList.canonicalPlaylistUrl)

        val mixVideo = YouTubePlaylistUrlHelper.detect(
            "https://music.youtube.com/watch?v=abc12345678&list=RDAMVMabc12345678"
        )
        assertEquals(YouTubeUrlKind.VIDEO_IN_PLAYLIST, mixVideo.kind)
        assertTrue(mixVideo.isAutoMix)

        // Pure single video links (no list param)
        val pureSingle = YouTubePlaylistUrlHelper.detect("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertEquals(YouTubeUrlKind.SINGLE_VIDEO, pureSingle.kind)
        assertFalse(pureSingle.hasPlaylistOption)

        val pureShort = YouTubePlaylistUrlHelper.detect("https://youtu.be/dQw4w9WgXcQ")
        assertEquals(YouTubeUrlKind.SINGLE_VIDEO, pureShort.kind)

        // Non-YouTube links stay NONE
        assertEquals(YouTubeUrlKind.NONE, YouTubePlaylistUrlHelper.detect("https://www.tiktok.com/@u/video/123").kind)
        assertEquals(YouTubeUrlKind.NONE, YouTubePlaylistUrlHelper.detect("https://www.instagram.com/reel/abc").kind)
        assertEquals(YouTubeUrlKind.NONE, YouTubePlaylistUrlHelper.detect("https://x.com/user/status/999").kind)
        assertEquals(YouTubeUrlKind.NONE, YouTubePlaylistUrlHelper.detect("https://example.com/video.mp4").kind)
    }

    // -------------------------------------------------------------------------
    // 2. Flat-Playlist JSON Parsing & Worker Option Verification
    // -------------------------------------------------------------------------

    @Test
    fun flatPlaylistJson_parsesEntriesMetadataAndPagination() {
        val flatJson = """
            {
              "_type": "playlist",
              "id": "PLcourse2026",
              "title": "Kotlin Coroutines Deep Dive",
              "uploader": "Android Dev Channel",
              "webpage_url": "https://www.youtube.com/playlist?list=PLcourse2026",
              "playlist_count": 45,
              "entries": [
                {
                  "id": "vid01",
                  "title": "01 - Structured Concurrency",
                  "url": "vid01",
                  "ie_key": "Youtube",
                  "uploader": "Android Dev Channel",
                  "duration": 612,
                  "thumbnails": [{"url": "https://i.ytimg.com/vi/vid01/hqdefault.jpg"}]
                },
                {
                  "id": "vid02",
                  "title": "02 - StateFlow vs SharedFlow",
                  "url": "https://www.youtube.com/watch?v=vid02",
                  "channel": "Android Dev Channel",
                  "duration": 845
                }
              ]
            }
        """.trimIndent()

        val page = YtDlpJsonParser.parsePage(flatJson, requestedStart = 1, requestedEnd = 20)
        assertTrue(page is ExtractedPage.Playlist)
        val playlist = page as ExtractedPage.Playlist
        assertEquals("PLcourse2026", playlist.id)
        assertEquals("Kotlin Coroutines Deep Dive", playlist.title)
        assertEquals("Android Dev Channel", playlist.uploader)
        assertEquals(45, playlist.totalCount)
        assertEquals(2, playlist.items.size)
        assertEquals("https://www.youtube.com/watch?v=vid01", playlist.items[0].url)
        assertEquals(612L, playlist.items[0].durationSec)
        assertEquals("https://www.youtube.com/watch?v=vid02", playlist.items[1].url)
        assertTrue(playlist.hasMore)
        assertEquals(3, playlist.nextStartIndex)

        // Pure playlist URL uses flatPlaylist=true and noPlaylist=false
        val opts = YtDlpExtractor.buildSingleOrPlaylistOptions(
            url = "https://www.youtube.com/playlist?list=PLcourse2026",
            playlistStart = 1,
            playlistEnd = 20
        )
        assertFalse(opts.noPlaylist)
        assertTrue(opts.flatPlaylist)
        assertEquals(1, opts.playlistStart)
        assertEquals(20, opts.playlistEnd)
    }

    // -------------------------------------------------------------------------
    // 3. VideoExtractorViewModel: Scope Choice, Cap, Playlist Group Enqueue
    // -------------------------------------------------------------------------

    @Test
    fun videoInPlaylistUrl_showsScopeChoiceAndSupportsBothSingleAndFullPlaylistFlows() = runTest(testDispatcher) {
        val installer = FakeInstaller(YtDlpInstallState.Ready("2026.03.17", 1_000L))
        val extractor = FakeExtractor()
        val enqueuer = RecordingEnqueuer()

        extractor.pageHandler = { url, _, _ ->
            if (url.contains("/playlist?list=")) {
                Result.success(
                    ExtractedPage.Playlist(
                        id = "PLdemo",
                        title = "Demo Playlist",
                        uploader = "Creator",
                        webpageUrl = "https://www.youtube.com/playlist?list=PLdemo",
                        totalCount = 2,
                        items = listOf(
                            ExtractedPlaylistItem("v1", "Track 1", "https://www.youtube.com/watch?v=v1", "Creator", 180L, null, 1),
                            ExtractedPlaylistItem("v2", "Track 2", "https://www.youtube.com/watch?v=v2", "Creator", 210L, null, 2)
                        ),
                        nextStartIndex = 3,
                        hasMore = false
                    )
                )
            } else {
                Result.success(ExtractedPage.Single(buildVideoWithM4aAndOpus()))
            }
        }

        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = enqueuer,
            isAbiSupportedProvider = { true },
            apiLevelProvider = { 34 }
        )

        // Opening watch?v=...&list=... enters PlaylistScopeChoice without calling extractor yet
        vm.openForUrl("https://www.youtube.com/watch?v=v1&list=PLdemo&index=1")
        advanceUntilIdle()
        val scopeChoice = vm.uiState.value.phase as? ExtractorPhase.PlaylistScopeChoice
        assertNotNull("Expected PlaylistScopeChoice for video+&list= URL", scopeChoice)
        assertEquals("https://www.youtube.com/watch?v=v1", scopeChoice!!.videoUrl)
        assertEquals("https://www.youtube.com/playlist?list=PLdemo", scopeChoice.playlistUrl)
        assertTrue("Must not trigger network lookup before user chooses", extractor.calledUrls.isEmpty())

        // User taps "This video only" -> single video extracted, associatedPlaylistUrl preserved
        vm.chooseSingleVideoFromPlaylistUrl()
        advanceUntilIdle()
        val singleReady = vm.uiState.value.phase as? ExtractorPhase.SingleVideoReady
        assertNotNull(singleReady)
        assertEquals("https://www.youtube.com/watch?v=v1", extractor.calledUrls.last())
        assertEquals("https://www.youtube.com/playlist?list=PLdemo", singleReady!!.associatedPlaylistUrl)

        // User changes mind and taps "Open full Playlist" from SingleVideoReady
        vm.chooseFullPlaylistFromUrl()
        advanceUntilIdle()
        val playlistReady = vm.uiState.value.phase as? ExtractorPhase.PlaylistReady
        assertNotNull(playlistReady)
        assertEquals("Demo Playlist", playlistReady!!.title)
        assertEquals(2, playlistReady.selectedCount)

        // Switch playlist preset to Audio Only and enqueue
        vm.selectQualityPreset(MediaQualityPreset.AUDIO_ONLY)
        vm.downloadSelectedPlaylistItems(startImmediately = true)
        advanceUntilIdle()

        assertEquals(1, enqueuer.playlistCalls.size)
        val recorded = enqueuer.playlistCalls.first()
        assertEquals("Demo Playlist", recorded.playlistTitle)
        assertEquals(MediaQualityPreset.AUDIO_ONLY, recorded.preset)
        assertEquals(2, recorded.items.size)
    }

    @Test
    fun playlistPagination_enforcesSafeUpperItemCap() = runTest(testDispatcher) {
        val installer = FakeInstaller(YtDlpInstallState.Ready("2026.03.17", 1_000L))
        val extractor = FakeExtractor()
        val enqueuer = RecordingEnqueuer()

        extractor.pageHandler = { _, start, end ->
            val items = (start..end).map { idx ->
                ExtractedPlaylistItem(
                    id = "v$idx",
                    title = "Video $idx",
                    url = "https://www.youtube.com/watch?v=v$idx",
                    uploader = "Channel",
                    durationSec = 100L,
                    thumbnailUrl = null,
                    index = idx
                )
            }
            Result.success(
                ExtractedPage.Playlist(
                    id = "PLhuge",
                    title = "Huge Playlist",
                    uploader = "Channel",
                    webpageUrl = "https://www.youtube.com/playlist?list=PLhuge",
                    totalCount = 500,
                    items = items,
                    nextStartIndex = end + 1,
                    hasMore = true
                )
            )
        }

        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = enqueuer,
            isAbiSupportedProvider = { true },
            apiLevelProvider = { 34 }
        )

        vm.openForUrl("https://www.youtube.com/playlist?list=PLhuge")
        advanceUntilIdle()

        // Load pages until cap (200) is reached
        repeat(12) {
            vm.loadMorePlaylistItems()
            advanceUntilIdle()
        }

        val playlist = vm.uiState.value.phase as ExtractorPhase.PlaylistReady
        assertEquals(VideoExtractorViewModel.MAX_PLAYLIST_ITEMS_LOADED, playlist.items.size)
        assertFalse(playlist.hasMore)
        assertTrue(playlist.reachedItemCap)
    }

    @Test
    fun sdmEnqueuer_playlistItemsGroupIntoSingleCollapsibleGroupWithPlaylistTitleAndQueueOrder() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repository = DownloadRepository(db.downloadDao())
            val settingsRepo = SettingsRepository(context)
            val enqueuer = SdmExtractorDownloadEnqueuer(context, repository, settingsRepo)

            val items = listOf(
                ExtractedPlaylistItem("a", "Intro Track", "https://www.youtube.com/watch?v=a", "Ch", 120L, null, 1),
                ExtractedPlaylistItem("b", "Main Track", "https://www.youtube.com/watch?v=b", "Ch", 240L, null, 2),
                ExtractedPlaylistItem("c", "Outro Track", "https://www.youtube.com/watch?v=c", "Ch", 180L, null, 3)
            )

            val result = enqueuer.enqueuePlaylistItems(
                items = items,
                preset = MediaQualityPreset.AUDIO_ONLY,
                headers = emptyMap(),
                startImmediately = false,
                playlistTitle = "Lo-Fi Study Beats"
            )
            assertTrue(result.isSuccess)
            assertEquals(3, result.getOrNull())

            val tasks = db.downloadDao().getAllTasks()
            assertEquals(3, tasks.size)
            val groupIds = tasks.map { it.groupId }.toSet()
            assertEquals(1, groupIds.size)
            assertNotNull(groupIds.first())
            assertTrue(tasks.all { it.groupTitle == "Lo-Fi Study Beats" })
            assertEquals(listOf(0, 1, 2), tasks.map { it.queueOrder })
            assertTrue(tasks.all { it.fileName.endsWith(".m4a") })
            assertTrue(tasks.all { it.category == "Audio" })
        } finally {
            db.close()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Native Audio Only Selection (M4A Priority vs Opus/WebM Fallback)
    // -------------------------------------------------------------------------

    @Test
    fun audioOnly_prioritizesM4aOverOpusAndFallsBackToOpusOrWebmWhenM4aAbsent() {
        val m4aAndOpusVideo = buildVideoWithM4aAndOpus()
        assertTrue(MediaQualityPresetSelector.hasNativeAudioOnlyStream(m4aAndOpusVideo))

        val m4aPlan = MediaQualityPresetSelector.select(
            video = m4aAndOpusVideo,
            preset = MediaQualityPreset.AUDIO_ONLY,
            apiLevel = 34
        ) as? ResolvedDownloadPlan.SingleStream
        assertNotNull(m4aPlan)
        assertEquals("140", m4aPlan!!.format.formatId)
        assertEquals("m4a", m4aPlan.ext)
        assertTrue(m4aPlan.filename.endsWith(".m4a"))

        val m4aUiModel = VideoExtractorViewModel.describeOption(MediaQualityPreset.AUDIO_ONLY, m4aPlan)
        assertEquals("Audio · M4A · 128 kbps", m4aUiModel.audioFormatLabel)
        assertEquals("Audio · M4A · 128 kbps", m4aUiModel.summaryBadge)
        assertTrue(m4aUiModel.isNativeAudioOnly)

        // When M4A is absent, falls back cleanly to Opus/WebM even on API 28 without FFmpeg
        val opusOnlyVideo = ExtractedVideo(
            id = "opusOnly",
            title = "Live Acoustic Session",
            uploader = "Studio",
            durationSec = 300L,
            thumbnailUrl = null,
            webpageUrl = "https://www.youtube.com/watch?v=opusOnly",
            formats = listOf(
                ExtractedFormat(
                    formatId = "248",
                    url = "https://cdn.example/video.webm",
                    ext = "webm",
                    vcodec = "vp9",
                    acodec = "none",
                    width = 1920,
                    height = 1080,
                    fps = 30.0,
                    tbrKbps = 2400.0,
                    filesizeBytes = 35_000_000L,
                    protocol = "https"
                ),
                ExtractedFormat(
                    formatId = "251",
                    url = "https://cdn.example/audio_opus.webm",
                    ext = "webm",
                    vcodec = "none",
                    acodec = "opus",
                    width = null,
                    height = null,
                    fps = null,
                    tbrKbps = 160.0,
                    filesizeBytes = 4_200_000L,
                    protocol = "https"
                ),
                ExtractedFormat(
                    formatId = "171",
                    url = "https://cdn.example/audio_vorbis.webm",
                    ext = "webm",
                    vcodec = "none",
                    acodec = "vorbis",
                    width = null,
                    height = null,
                    fps = null,
                    tbrKbps = 192.0,
                    filesizeBytes = 4_800_000L,
                    protocol = "https"
                )
            ),
            httpHeaders = emptyMap()
        )

        val opusPlanApi28 = MediaQualityPresetSelector.select(
            video = opusOnlyVideo,
            preset = MediaQualityPreset.AUDIO_ONLY,
            apiLevel = 28
        ) as? ResolvedDownloadPlan.SingleStream
        assertNotNull(opusPlanApi28)
        assertEquals("251", opusPlanApi28!!.format.formatId)
        assertEquals("webm", opusPlanApi28.ext)
        assertTrue(opusPlanApi28.filename.endsWith(".webm"))

        val opusUiModel = VideoExtractorViewModel.describeOption(MediaQualityPreset.AUDIO_ONLY, opusPlanApi28)
        assertEquals("Audio · Opus · 160 kbps", opusUiModel.audioFormatLabel)
        assertTrue(opusUiModel.isNativeAudioOnly)

        // Pure .opus container keeps .opus extension
        val rawOpusVideo = opusOnlyVideo.copy(
            formats = listOf(
                ExtractedFormat(
                    formatId = "opus-raw",
                    url = "https://cdn.example/track.opus",
                    ext = "opus",
                    vcodec = "none",
                    acodec = "opus",
                    width = null,
                    height = null,
                    fps = null,
                    tbrKbps = 128.0,
                    filesizeBytes = 3_000_000L,
                    protocol = "https"
                )
            )
        )
        val rawOpusPlan = MediaQualityPresetSelector.select(
            video = rawOpusVideo,
            preset = MediaQualityPreset.AUDIO_ONLY,
            apiLevel = 34
        ) as? ResolvedDownloadPlan.SingleStream
        assertNotNull(rawOpusPlan)
        assertEquals("opus", rawOpusPlan!!.ext)
        assertTrue(rawOpusPlan.filename.endsWith(".opus"))
    }

    @Test
    fun oneClickDownloadAudioOnlyNow_enqueuesNativeAudioPreservingCustomFilename() = runTest(testDispatcher) {
        val installer = FakeInstaller(YtDlpInstallState.Ready("2026.03.17", 1_000L))
        val extractor = FakeExtractor().apply {
            pageHandler = { _, _, _ -> Result.success(ExtractedPage.Single(buildVideoWithM4aAndOpus())) }
        }
        val enqueuer = RecordingEnqueuer()

        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = enqueuer,
            isAbiSupportedProvider = { true },
            apiLevelProvider = { 34 }
        )

        vm.openForUrl("https://www.youtube.com/watch?v=v1")
        advanceUntilIdle()

        val single = vm.uiState.value.phase as ExtractorPhase.SingleVideoReady
        assertEquals(MediaQualityPreset.BEST_QUALITY, single.selectedPreset)
        assertNotNull(single.nativeAudioOption)
        assertEquals("Audio · M4A · 128 kbps", single.nativeAudioOption!!.audioFormatLabel)

        vm.updateFileName("Podcast Episode 12.mp4")
        vm.downloadAudioOnlyNow(startImmediately = true)
        advanceUntilIdle()

        assertEquals(1, enqueuer.singlePlans.size)
        val enqueued = enqueuer.singlePlans.first() as ResolvedDownloadPlan.SingleStream
        assertEquals("140", enqueued.format.formatId)
        assertEquals("Podcast Episode 12.m4a", enqueued.filename)
        assertFalse(vm.uiState.value.isVisible)
    }

    private fun buildVideoWithM4aAndOpus(): ExtractedVideo = ExtractedVideo(
        id = "v1",
        title = "Sample Song",
        uploader = "Artist",
        durationSec = 200L,
        thumbnailUrl = null,
        webpageUrl = "https://www.youtube.com/watch?v=v1",
        formats = listOf(
            ExtractedFormat(
                formatId = "137",
                url = "https://cdn.example/video_1080p.mp4",
                ext = "mp4",
                vcodec = "avc1.64002a",
                acodec = "none",
                width = 1920,
                height = 1080,
                fps = 30.0,
                tbrKbps = 3200.0,
                filesizeBytes = 40_000_000L,
                protocol = "https"
            ),
            ExtractedFormat(
                formatId = "140",
                url = "https://cdn.example/audio_128.m4a",
                ext = "m4a",
                vcodec = "none",
                acodec = "mp4a.40.2",
                width = null,
                height = null,
                fps = null,
                tbrKbps = 128.0,
                filesizeBytes = 3_200_000L,
                protocol = "https"
            ),
            ExtractedFormat(
                formatId = "251",
                url = "https://cdn.example/audio_160.webm",
                ext = "webm",
                vcodec = "none",
                acodec = "opus",
                width = null,
                height = null,
                fps = null,
                tbrKbps = 160.0,
                filesizeBytes = 3_800_000L,
                protocol = "https"
            )
        ),
        httpHeaders = emptyMap()
    )

    private class FakeInstaller(initial: YtDlpInstallState) : MediaExtractorInstaller {
        private val _state = MutableStateFlow(initial)
        override val state: StateFlow<YtDlpInstallState> = _state.asStateFlow()
        override fun getStatus(): YtDlpInstallState = _state.value
        override fun getInstalledVersion(): String? = (_state.value as? YtDlpInstallState.Ready)?.version
        override suspend fun installOrUpdate(force: Boolean): Result<String> = Result.success("2026.03.17")
        override suspend fun uninstall() { _state.value = YtDlpInstallState.NotInstalled }
    }

    private class FakeExtractor : MediaPageExtractor {
        val calledUrls = mutableListOf<String>()
        var pageHandler: (suspend (url: String, start: Int, end: Int) -> Result<ExtractedPage>)? = null

        override suspend fun extractSingleOrPlaylist(
            url: String,
            playlistStart: Int,
            playlistEnd: Int,
            headers: Map<String, String>
        ): Result<ExtractedPage> {
            calledUrls.add(url)
            return pageHandler?.invoke(url, playlistStart, playlistEnd)
                ?: Result.failure(IllegalStateException("Unhandled"))
        }

        override suspend fun extractVideoFormats(
            videoUrl: String,
            headers: Map<String, String>
        ): Result<ExtractedVideo> = Result.failure(UnsupportedOperationException())
    }

    private data class RecordedPlaylistCall(
        val items: List<ExtractedPlaylistItem>,
        val preset: MediaQualityPreset,
        val startImmediately: Boolean,
        val playlistTitle: String?
    )

    private class RecordingEnqueuer : ExtractorDownloadEnqueuer {
        val singlePlans = mutableListOf<ResolvedDownloadPlan>()
        val playlistCalls = mutableListOf<RecordedPlaylistCall>()

        override suspend fun enqueueSingleVideo(
            plan: ResolvedDownloadPlan,
            sourcePageUrl: String,
            startImmediately: Boolean
        ): Result<Long> {
            singlePlans.add(plan)
            return Result.success(singlePlans.size.toLong())
        }

        override suspend fun enqueuePlaylistItems(
            items: List<ExtractedPlaylistItem>,
            preset: MediaQualityPreset,
            headers: Map<String, String>,
            startImmediately: Boolean
        ): Result<Int> = enqueuePlaylistItems(items, preset, headers, startImmediately, null)

        override suspend fun enqueuePlaylistItems(
            items: List<ExtractedPlaylistItem>,
            preset: MediaQualityPreset,
            headers: Map<String, String>,
            startImmediately: Boolean,
            playlistTitle: String?
        ): Result<Int> {
            playlistCalls.add(RecordedPlaylistCall(items, preset, startImmediately, playlistTitle))
            return Result.success(items.size)
        }
    }
}
