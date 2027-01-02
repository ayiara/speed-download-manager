package com.sdm.speeddownloadmanager.ui.extractor

import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.extractor.ExportedSubtitleResult
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedFormat
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPage
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPhotoItem
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPlaylistItem
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedSubtitleTrack
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedVideo
import com.sdm.speeddownloadmanager.engine.extractor.ExtractorDownloadEnqueuer
import com.sdm.speeddownloadmanager.engine.extractor.MediaExtractorInstaller
import com.sdm.speeddownloadmanager.engine.extractor.MediaPageExtractor
import com.sdm.speeddownloadmanager.engine.extractor.MediaQualityPreset
import com.sdm.speeddownloadmanager.engine.extractor.PhotoGalleryResult
import com.sdm.speeddownloadmanager.engine.extractor.ResolvedDownloadPlan
import com.sdm.speeddownloadmanager.engine.extractor.SanitizedExtractorErrorKind
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExecutionException
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstallState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

@OptIn(ExperimentalCoroutinesApi::class)
class VideoExtractorViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun notInstalled_install_downloading_verifying_autoLookup_singleVideoReady() = runTest(testDispatcher) {
        val installer = FakeMediaExtractorInstaller(YtDlpInstallState.NotInstalled)
        val extractor = FakeMediaPageExtractor()
        val enqueuer = FakeDownloadEnqueuer()
        val sampleVideo = buildSampleVideo()
        extractor.nextPageResult = Result.success(ExtractedPage.Single(sampleVideo))

        val installGate = CompletableDeferred<Unit>()
        val verifyGate = CompletableDeferred<Unit>()
        installer.installHandler = {
            installer.emit(YtDlpInstallState.Checking)
            installer.emit(
                YtDlpInstallState.Downloading(
                    progress = 0.45f,
                    downloadedBytes = 1_400_000L,
                    totalBytes = 3_100_000L
                )
            )
            installGate.await()
            installer.emit(YtDlpInstallState.Verifying)
            verifyGate.await()
            installer.emit(YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L))
            Result.success("2026.03.17")
        }

        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = enqueuer,
            isAbiSupportedProvider = { true },
            apiLevelProvider = { 34 }
        )

        // 1. Open URL while yt-dlp is not installed -> InstallRequired
        vm.openForUrl("https://www.youtube.com/watch?v=abc123")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isVisible)
        assertEquals(ExtractorPhase.InstallRequired, vm.uiState.value.phase)
        assertEquals(YtDlpInstallState.NotInstalled, vm.uiState.value.installState)

        // 2. Tap Install yt-dlp -> Downloading progress emitted
        vm.installYtDlp()
        advanceUntilIdle()
        val downloading = vm.uiState.value.installState as? YtDlpInstallState.Downloading
        assertNotNull(downloading)
        assertEquals(1_400_000L, downloading!!.downloadedBytes)
        assertEquals(ExtractorPhase.InstallRequired, vm.uiState.value.phase)

        // 3. Advance to Verifying
        installGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(YtDlpInstallState.Verifying, vm.uiState.value.installState)

        // 4. Finish verification -> Ready triggers auto-lookup -> SingleVideoReady
        verifyGate.complete(Unit)
        advanceUntilIdle()

        val readyPhase = vm.uiState.value.phase as? ExtractorPhase.SingleVideoReady
        assertNotNull("Expected SingleVideoReady after auto-lookup", readyPhase)
        assertEquals(sampleVideo.title, readyPhase!!.video.title)
        assertEquals(MediaQualityPreset.BEST_QUALITY, readyPhase.selectedPreset)
        assertEquals(1, extractor.extractPageCalls.size)
        assertEquals("https://www.youtube.com/watch?v=abc123", extractor.extractPageCalls.first().url)
    }

    @Test
    fun qualityPresetSwitching_updatesFilenameExtensionAndEstimatedSize() = runTest(testDispatcher) {
        val installer = FakeMediaExtractorInstaller(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        val extractor = FakeMediaPageExtractor().apply {
            nextPageResult = Result.success(ExtractedPage.Single(buildSampleVideo()))
        }
        val enqueuer = FakeDownloadEnqueuer()

        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = enqueuer,
            isAbiSupportedProvider = { true },
            apiLevelProvider = { 34 }
        )

        vm.openForUrl("https://www.youtube.com/watch?v=abc123")
        advanceUntilIdle()

        val initial = vm.uiState.value.phase as ExtractorPhase.SingleVideoReady
        assertTrue(initial.editableFileName.endsWith(".mp4"))
        val bestEstimated = initial.resolvedPlan.estimatedBytes
        assertEquals(65_000_000L, bestEstimated) // 60 MB 1080p video + 5 MB AAC audio

        // User customizes base filename
        vm.updateFileName("My Custom Clip.mp4")

        // Switch to Audio only -> extension changes to .m4a and estimated size changes to 5 MB
        vm.selectQualityPreset(MediaQualityPreset.AUDIO_ONLY)
        val audioPhase = vm.uiState.value.phase as ExtractorPhase.SingleVideoReady
        assertEquals(MediaQualityPreset.AUDIO_ONLY, audioPhase.selectedPreset)
        assertEquals("My Custom Clip.m4a", audioPhase.editableFileName)
        assertEquals(5_000_000L, audioPhase.resolvedPlan.estimatedBytes)
        assertTrue(audioPhase.resolvedPlan is ResolvedDownloadPlan.SingleStream)

        // Switch to 720p cap -> extension switches back to .mp4 and size updates
        vm.selectQualityPreset(MediaQualityPreset.UP_TO_720P)
        val p720Phase = vm.uiState.value.phase as ExtractorPhase.SingleVideoReady
        assertEquals("My Custom Clip.mp4", p720Phase.editableFileName)
        assertEquals(25_000_000L, p720Phase.resolvedPlan.estimatedBytes)
    }

    @Test
    fun playlist_selectAll_deselectAll_loadMore_andBatchEnqueue() = runTest(testDispatcher) {
        val installer = FakeMediaExtractorInstaller(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        val extractor = FakeMediaPageExtractor()
        val enqueuer = FakeDownloadEnqueuer()

        val page1 = ExtractedPage.Playlist(
            id = "PL123",
            title = "Kotlin Coroutines Series",
            uploader = "Android Dev",
            webpageUrl = "https://www.youtube.com/playlist?list=PL123",
            totalCount = 4,
            items = listOf(
                ExtractedPlaylistItem("v1", "Episode 1", "https://youtube.com/watch?v=v1", "Android Dev", 300L, null, 1),
                ExtractedPlaylistItem("v2", "Episode 2", "https://youtube.com/watch?v=v2", "Android Dev", 420L, null, 2)
            ),
            nextStartIndex = 3,
            hasMore = true
        )
        val page2 = ExtractedPage.Playlist(
            id = "PL123",
            title = "Kotlin Coroutines Series",
            uploader = "Android Dev",
            webpageUrl = "https://www.youtube.com/playlist?list=PL123",
            totalCount = 4,
            items = listOf(
                ExtractedPlaylistItem("v3", "Episode 3", "https://youtube.com/watch?v=v3", "Android Dev", 510L, null, 3),
                ExtractedPlaylistItem("v4", "Episode 4", "https://youtube.com/watch?v=v4", "Android Dev", 615L, null, 4)
            ),
            nextStartIndex = 5,
            hasMore = false
        )

        extractor.pageHandler = { _, start, _ ->
            if (start == 1) Result.success(page1) else Result.success(page2)
        }

        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = enqueuer,
            isAbiSupportedProvider = { true }
        )

        vm.openForUrl("https://www.youtube.com/playlist?list=PL123")
        advanceUntilIdle()

        var playlist = vm.uiState.value.phase as ExtractorPhase.PlaylistReady
        assertEquals(2, playlist.items.size)
        assertEquals(2, playlist.selectedCount)
        assertTrue(playlist.hasMore)

        // Deselect all
        vm.deselectAllPlaylistItems()
        playlist = vm.uiState.value.phase as ExtractorPhase.PlaylistReady
        assertEquals(0, playlist.selectedCount)
        assertFalse(playlist.allSelected)

        // Select all
        vm.selectAllPlaylistItems()
        playlist = vm.uiState.value.phase as ExtractorPhase.PlaylistReady
        assertEquals(2, playlist.selectedCount)
        assertTrue(playlist.allSelected)

        // Load more pagination
        vm.loadMorePlaylistItems()
        advanceUntilIdle()
        playlist = vm.uiState.value.phase as ExtractorPhase.PlaylistReady
        assertEquals(4, playlist.items.size)
        assertEquals(4, playlist.selectedCount) // auto-selected since all previous were selected
        assertFalse(playlist.hasMore)

        // Toggle off one item and switch shared preset to 720p
        vm.togglePlaylistItem("v2")
        vm.selectQualityPreset(MediaQualityPreset.UP_TO_720P)
        playlist = vm.uiState.value.phase as ExtractorPhase.PlaylistReady
        assertEquals(3, playlist.selectedCount)
        assertEquals(MediaQualityPreset.UP_TO_720P, playlist.selectedPreset)

        // Enqueue selected 3 items
        vm.downloadSelectedPlaylistItems(startImmediately = true)
        advanceUntilIdle()

        assertEquals(1, enqueuer.playlistBatches.size)
        val batch = enqueuer.playlistBatches.first()
        assertEquals(listOf("v1", "v3", "v4"), batch.items.map { it.id })
        assertEquals(MediaQualityPreset.UP_TO_720P, batch.preset)
        assertFalse(vm.uiState.value.isVisible)
        val event = vm.uiState.value.pendingEvent as? VideoExtractorEvent.DownloadEnqueued
        assertNotNull(event)
        assertEquals(3, event!!.count)
    }

    @Test
    fun lookupFailure_exposesOpenInSpeedBrowserFallback() = runTest(testDispatcher) {
        val installer = FakeMediaExtractorInstaller(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        val extractor = FakeMediaPageExtractor().apply {
            nextPageResult = Result.failure(
                YtDlpExecutionException(
                    exitCode = 1,
                    stdout = "",
                    stderr = "ERROR: Unsupported URL: https://oppadrama.io/watch/ep-1"
                )
            )
        }
        val enqueuer = FakeDownloadEnqueuer()

        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = enqueuer,
            isAbiSupportedProvider = { true }
        )

        val targetUrl = "https://oppadrama.io/watch/ep-1"
        vm.openForUrl(targetUrl)
        advanceUntilIdle()

        val errorPhase = vm.uiState.value.phase as? ExtractorPhase.Error
        assertNotNull(errorPhase)
        assertTrue(errorPhase!!.canOpenInBrowser)
        assertFalse(
            "Sanitizer must strip raw Unsupported URL from UI state",
            errorPhase.message.contains("Unsupported URL", ignoreCase = true)
        )
        assertEquals(
            SanitizedExtractorErrorKind.UNSUPPORTED_URL,
            errorPhase.errorKind
        )
        assertFalse("Retry must be hidden for unsupported URLs", errorPhase.showRetry)

        // User taps Open in Speed Browser fallback
        vm.requestOpenInSpeedBrowser()
        assertFalse(vm.uiState.value.isVisible)
        assertEquals(ExtractorPhase.Idle, vm.uiState.value.phase)
        val browserEvent = vm.uiState.value.pendingEvent as? VideoExtractorEvent.OpenInBrowserRequested
        assertNotNull(browserEvent)
        assertEquals(targetUrl, browserEvent!!.url)
    }

    @Test
    fun cancelDuringLookup_cancelsExtractorCoroutineAndResetsState() = runTest(testDispatcher) {
        val installer = FakeMediaExtractorInstaller(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        val lookupStarted = CompletableDeferred<Unit>()
        val lookupBlocker = CompletableDeferred<Result<ExtractedPage>>()
        var wasCancelled = false

        val extractor = FakeMediaPageExtractor().apply {
            pageHandler = { _, _, _ ->
                lookupStarted.complete(Unit)
                try {
                    lookupBlocker.await()
                } finally {
                    wasCancelled = true
                }
            }
        }
        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = FakeDownloadEnqueuer(),
            isAbiSupportedProvider = { true }
        )

        vm.openForUrl("https://www.youtube.com/watch?v=slow")
        advanceUntilIdle()
        assertTrue(lookupStarted.isCompleted)
        assertTrue(vm.uiState.value.phase is ExtractorPhase.LookingUp)

        vm.cancelLookup()
        advanceUntilIdle()

        assertTrue("Expected extractor coroutine to be cancelled", wasCancelled)
        assertFalse(vm.uiState.value.isVisible)
        assertEquals(ExtractorPhase.Idle, vm.uiState.value.phase)
    }

    @Test
    fun unsupportedAbi_showsNonCrashingUnsupportedState() = runTest(testDispatcher) {
        val vm = VideoExtractorViewModel(
            installer = FakeMediaExtractorInstaller(YtDlpInstallState.NotInstalled),
            extractor = FakeMediaPageExtractor(),
            enqueuer = FakeDownloadEnqueuer(),
            isAbiSupportedProvider = { false }
        )

        vm.openForUrl("https://www.youtube.com/watch?v=abc123")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isVisible)
        assertEquals(ExtractorPhase.UnsupportedAbi, vm.uiState.value.phase)
    }

    @Test
    fun tiktokPhotoModeUrl_extractsPhotoGalleryReadyWithAllSlidesSelected() = runTest(testDispatcher) {
        val installer = FakeMediaExtractorInstaller(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        val gallery = com.sdm.speeddownloadmanager.engine.extractor.PhotoGalleryResult(
            id = "7345678901234567890",
            platform = "tiktok",
            title = "Sunset Trip",
            author = "creator",
            webpageUrl = "https://www.tiktok.com/@creator/photo/7345678901234567890",
            items = listOf(
                com.sdm.speeddownloadmanager.engine.extractor.ExtractedPhotoItem(
                    id = "s1",
                    imageUrl = "https://p16-sign.tiktokcdn.com/slide1.jpg",
                    extension = "jpg"
                ),
                com.sdm.speeddownloadmanager.engine.extractor.ExtractedPhotoItem(
                    id = "s2",
                    imageUrl = "https://p16-sign.tiktokcdn.com/slide2.jpg",
                    extension = "jpg"
                )
            )
        )
        val extractor = FakeMediaPageExtractor().apply {
            nextPageResult = Result.success(ExtractedPage.PhotoGallery(gallery))
        }
        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = FakeDownloadEnqueuer(),
            isAbiSupportedProvider = { true }
        )

        vm.openForUrl("https://www.tiktok.com/@creator/photo/7345678901234567890")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isVisible)
        val phase = vm.uiState.value.phase
        assertTrue("Expected PhotoGalleryReady phase, got $phase", phase is ExtractorPhase.PhotoGalleryReady)
        phase as ExtractorPhase.PhotoGalleryReady
        assertEquals(2, phase.gallery.items.size)
        assertEquals(2, phase.selectedCount)
        assertTrue(phase.allSelected)
        assertEquals(1, extractor.extractPageCalls.size)
    }

    @Test
    fun tiktokShortLinkUnsupportedUrlFailure_sanitizesRawMessageAndHidesRetry() = runTest(testDispatcher) {
        val extractor = FakeMediaPageExtractor().apply {
            nextPageResult = Result.failure(
                YtDlpExecutionException(
                    exitCode = 1,
                    stdout = "",
                    stderr = "ERROR: Unsupported URL: https://www.tiktok.com/@creator/photo/7345678901234567890",
                    message = "ERROR: Unsupported URL"
                )
            )
        }
        val vm = VideoExtractorViewModel(
            installer = FakeMediaExtractorInstaller(
                YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
            ),
            extractor = extractor,
            enqueuer = FakeDownloadEnqueuer(),
            isAbiSupportedProvider = { true }
        )

        vm.openForUrl("https://vt.tiktok.com/ZSlLg5DFL/")
        advanceUntilIdle()

        val phase = vm.uiState.value.phase as ExtractorPhase.Error
        assertEquals(
            com.sdm.speeddownloadmanager.engine.extractor.SanitizedExtractorErrorKind.UNSUPPORTED_URL,
            phase.errorKind
        )
        assertFalse("Raw Unsupported URL must never reach UI message", phase.message.contains("Unsupported URL", ignoreCase = true))
        assertFalse("Retry must be hidden for unsupported URLs", phase.showRetry)
        assertTrue(phase.canOpenInBrowser)
    }

    @Test
    fun looksLikeUnsupportedUrlMessage_matchesTypicalYtDlpWording() {
        assertTrue(
            VideoExtractorViewModel.looksLikeUnsupportedUrlMessage(
                "ERROR: Unsupported URL: https://www.tiktok.com/@u/photo/1"
            )
        )
        assertTrue(
            VideoExtractorViewModel.looksLikeUnsupportedUrlMessage(
                "ERROR: No suitable extractor found"
            )
        )
        assertFalse(
            VideoExtractorViewModel.looksLikeUnsupportedUrlMessage("ERROR: Video unavailable")
        )
    }

    @Test
    fun prewarmWorker_onlyRunsWhenAbiSupportedAndYtDlpReady() = runTest(testDispatcher) {
        val notInstalled = FakeMediaExtractorInstaller(YtDlpInstallState.NotInstalled)
        val extractor1 = FakeMediaPageExtractor()
        val vmNotInstalled = VideoExtractorViewModel(
            installer = notInstalled,
            extractor = extractor1,
            enqueuer = FakeDownloadEnqueuer(),
            isAbiSupportedProvider = { true }
        )
        vmNotInstalled.prewarmWorker()
        assertEquals(0, extractor1.prewarmCalls)

        val readyInstaller = FakeMediaExtractorInstaller(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        val extractor2 = FakeMediaPageExtractor()
        val vmUnsupportedAbi = VideoExtractorViewModel(
            installer = readyInstaller,
            extractor = extractor2,
            enqueuer = FakeDownloadEnqueuer(),
            isAbiSupportedProvider = { false }
        )
        vmUnsupportedAbi.prewarmWorker()
        assertEquals(0, extractor2.prewarmCalls)

        val extractor3 = FakeMediaPageExtractor()
        val vmReady = VideoExtractorViewModel(
            installer = readyInstaller,
            extractor = extractor3,
            enqueuer = FakeDownloadEnqueuer(),
            isAbiSupportedProvider = { true }
        )
        vmReady.prewarmWorker()
        assertEquals(1, extractor3.prewarmCalls)
    }

    @Test
    fun classifyMediaHint_mapsPhotoVideoAndAmbiguousUrlsAccurately() {
        // Explicit photo URLs -> PHOTO
        assertEquals(
            ExtractorMediaHint.PHOTO,
            VideoExtractorViewModel.classifyMediaHint("https://www.tiktok.com/@creator/photo/741234567890")
        )
        assertEquals(
            ExtractorMediaHint.PHOTO,
            VideoExtractorViewModel.classifyMediaHint("https://m.tiktok.com/@creator/slide/741234567890?is_from_webapp=1")
        )

        // Explicit video-only URLs -> VIDEO
        assertEquals(
            ExtractorMediaHint.VIDEO,
            VideoExtractorViewModel.classifyMediaHint("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        assertEquals(
            ExtractorMediaHint.VIDEO,
            VideoExtractorViewModel.classifyMediaHint("https://youtu.be/dQw4w9WgXcQ")
        )
        assertEquals(
            ExtractorMediaHint.VIDEO,
            VideoExtractorViewModel.classifyMediaHint("https://www.tiktok.com/@creator/video/741234567890")
        )
        assertEquals(
            ExtractorMediaHint.VIDEO,
            VideoExtractorViewModel.classifyMediaHint("https://www.instagram.com/reel/C8xyz999/")
        )
        assertEquals(
            ExtractorMediaHint.VIDEO,
            VideoExtractorViewModel.classifyMediaHint("https://www.instagram.com/reels/C8xyz999/")
        )
        assertEquals(
            ExtractorMediaHint.VIDEO,
            VideoExtractorViewModel.classifyMediaHint("https://vimeo.com/123456789")
        )
        assertEquals(
            ExtractorMediaHint.VIDEO,
            VideoExtractorViewModel.classifyMediaHint("https://www.twitch.tv/videos/987654321")
        )

        // Ambiguous / mixed-capable URLs -> MEDIA
        assertEquals(
            ExtractorMediaHint.MEDIA,
            VideoExtractorViewModel.classifyMediaHint("https://www.instagram.com/p/C8abc123/?igsh=xyz")
        )
        assertEquals(
            ExtractorMediaHint.MEDIA,
            VideoExtractorViewModel.classifyMediaHint("https://www.instagram.com/creator/p/C8abc123/")
        )
        assertEquals(
            ExtractorMediaHint.MEDIA,
            VideoExtractorViewModel.classifyMediaHint("https://vt.tiktok.com/ZSYabc123/")
        )
        assertEquals(
            ExtractorMediaHint.MEDIA,
            VideoExtractorViewModel.classifyMediaHint("https://vm.tiktok.com/ZMYabc123/")
        )
        assertEquals(
            ExtractorMediaHint.MEDIA,
            VideoExtractorViewModel.classifyMediaHint("https://x.com/user/status/123456789")
        )
        assertEquals(
            ExtractorMediaHint.MEDIA,
            VideoExtractorViewModel.classifyMediaHint("")
        )
    }

    @Test
    fun openForUrl_exposesContextAwareMediaHintDuringLookupAndError() = runTest(testDispatcher) {
        val installer = FakeMediaExtractorInstaller(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        val lookupGate = CompletableDeferred<Unit>()
        val extractor = FakeMediaPageExtractor().apply {
            pageHandler = { _, _, _ ->
                lookupGate.await()
                Result.failure(RuntimeException("unexpected failure"))
            }
        }
        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = FakeDownloadEnqueuer(),
            isAbiSupportedProvider = { true }
        )

        vm.openForUrl("https://www.instagram.com/p/C8carousel/")
        assertEquals(ExtractorMediaHint.MEDIA, vm.uiState.value.mediaHint)
        assertEquals(ExtractorMediaHint.MEDIA, resolveEffectiveMediaHint(vm.uiState.value))
        assertEquals(
            R.string.extractor_media_sheet_title,
            resolveExtractorHeaderTitleRes(resolveEffectiveMediaHint(vm.uiState.value))
        )
        assertEquals(
            R.string.extractor_lookup_media_title to R.string.extractor_lookup_media_subtitle,
            resolveLookingUpCopyRes(resolveEffectiveMediaHint(vm.uiState.value))
        )

        lookupGate.complete(Unit)
        advanceUntilIdle()

        val errorPhase = vm.uiState.value.phase as ExtractorPhase.Error
        assertEquals(SanitizedExtractorErrorKind.GENERIC, errorPhase.errorKind)
        assertEquals(
            R.string.extractor_error_generic_title,
            resolveExtractorErrorTitleRes(errorPhase, resolveEffectiveMediaHint(vm.uiState.value))
        )
    }

    @Test
    fun mixedCarouselGallery_usesMediaHeaderBadgeAndItemToastFlag() = runTest(testDispatcher) {
        val installer = FakeMediaExtractorInstaller(
            YtDlpInstallState.Ready(version = "2026.03.17", installedAtEpochMs = 1_000L)
        )
        val mixedGallery = PhotoGalleryResult(
            id = "ig_mixed_1",
            platform = "instagram",
            title = "Weekend Trip",
            author = "traveler",
            webpageUrl = "https://www.instagram.com/p/C8mixed123/",
            items = listOf(
                ExtractedPhotoItem(
                    id = "slide_1",
                    imageUrl = "https://cdn.example/photo1.jpg",
                    extension = "jpg",
                    isVideo = false
                ),
                ExtractedPhotoItem(
                    id = "slide_2",
                    imageUrl = "https://cdn.example/clip2.mp4",
                    thumbnailUrl = "https://cdn.example/clip2_thumb.jpg",
                    extension = "mp4",
                    isVideo = true
                )
            )
        )
        val extractor = FakeMediaPageExtractor().apply {
            nextPageResult = Result.success(ExtractedPage.PhotoGallery(mixedGallery))
        }
        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = FakeDownloadEnqueuer(),
            isAbiSupportedProvider = { true }
        )

        vm.openForUrl(mixedGallery.webpageUrl)
        advanceUntilIdle()

        val galleryPhase = vm.uiState.value.phase as ExtractorPhase.PhotoGalleryReady
        assertTrue(galleryPhase.includesVideoSlides)
        assertEquals(ExtractorMediaHint.MEDIA, resolveEffectiveMediaHint(vm.uiState.value))
        assertEquals(
            R.string.extractor_media_sheet_title,
            resolveExtractorHeaderTitleRes(resolveEffectiveMediaHint(vm.uiState.value))
        )
        assertEquals(
            R.string.extractor_media_count_plural,
            resolveGalleryCountBadgeRes(galleryPhase)
        )

        // Enqueue both slides (photo + video) -> includesVideoSlides = true
        vm.downloadSelectedPhotos(startImmediately = true)
        advanceUntilIdle()

        val mixedEvent = vm.uiState.value.pendingEvent as VideoExtractorEvent.DownloadEnqueued
        assertEquals(2, mixedEvent.count)
        assertTrue(mixedEvent.isPhotoGallery)
        assertTrue(mixedEvent.includesVideoSlides)

        // Re-open, deselect the video slide -> photo-only selection emits includesVideoSlides = false
        vm.consumeEvent()
        vm.openForUrl(mixedGallery.webpageUrl)
        advanceUntilIdle()
        vm.togglePhotoItem("slide_2")
        vm.downloadSelectedPhotos(startImmediately = true)
        advanceUntilIdle()

        val photoOnlySelectionEvent = vm.uiState.value.pendingEvent as VideoExtractorEvent.DownloadEnqueued
        assertEquals(1, photoOnlySelectionEvent.count)
        assertTrue(photoOnlySelectionEvent.isPhotoGallery)
        assertFalse(photoOnlySelectionEvent.includesVideoSlides)
    }

    @Test
    fun downloadSelectedSubtitleOnly_updatesInlineSavedSubtitleState_andClearsOnLanguageSwitch() = runTest {
        val installer = FakeMediaExtractorInstaller(YtDlpInstallState.Ready("2026.03.17", 1_000L))
        val extractor = FakeMediaPageExtractor()
        val enqueuer = FakeDownloadEnqueuer()
        val videoWithSubs = buildSampleVideo().copy(
            subtitles = listOf(
                ExtractedSubtitleTrack("en", "English", "https://cdn.example/sub_en.vtt", "vtt"),
                ExtractedSubtitleTrack("id", "Indonesian", "https://cdn.example/sub_id.vtt", "vtt")
            )
        )
        extractor.nextPageResult = Result.success(ExtractedPage.Single(videoWithSubs))

        val vm = VideoExtractorViewModel(
            installer = installer,
            extractor = extractor,
            enqueuer = enqueuer,
            isAbiSupportedProvider = { true },
            apiLevelProvider = { 34 }
        )
        vm.openForUrl(videoWithSubs.webpageUrl)
        advanceUntilIdle()

        vm.selectSubtitleTrack("en")
        enqueuer.subtitleResult = Result.success(
            ExportedSubtitleResult(
                fileName = "Sample_1080p60_Video.en.srt",
                displayPath = "Download/SpeedDownloadManager/Subtitles"
            )
        )

        vm.downloadSelectedSubtitleOnly()
        advanceUntilIdle()

        val savedPhase = vm.uiState.value.phase as ExtractorPhase.SingleVideoReady
        assertFalse(savedPhase.isDownloadingSubtitle)
        assertEquals("Sample_1080p60_Video.en.srt", savedPhase.savedSubtitleFileName)
        assertNull(savedPhase.subtitleError)

        // Switching subtitle language clears the previous inline banner state
        vm.selectSubtitleTrack("id")
        val switchedPhase = vm.uiState.value.phase as ExtractorPhase.SingleVideoReady
        assertEquals("id", switchedPhase.selectedSubtitleLanguageCode)
        assertNull(switchedPhase.savedSubtitleFileName)
        assertNull(switchedPhase.subtitleError)

        // Failure populates inline subtitleError and clears savedSubtitleFileName
        enqueuer.subtitleResult = Result.failure(IllegalStateException("Network timeout"))
        vm.downloadSelectedSubtitleOnly()
        advanceUntilIdle()

        val failedPhase = vm.uiState.value.phase as ExtractorPhase.SingleVideoReady
        assertFalse(failedPhase.isDownloadingSubtitle)
        assertNull(failedPhase.savedSubtitleFileName)
        assertEquals("Network timeout", failedPhase.subtitleError)
    }

    private fun buildSampleVideo(): ExtractedVideo {
        return ExtractedVideo(
            id = "abc123",
            title = "Sample 1080p60 Video",
            uploader = "Speed Channel",
            durationSec = 245L,
            thumbnailUrl = "https://img.example/thumb.jpg",
            webpageUrl = "https://www.youtube.com/watch?v=abc123",
            formats = listOf(
                ExtractedFormat(
                    formatId = "137",
                    url = "https://cdn.example/video_1080p60.mp4",
                    ext = "mp4",
                    vcodec = "avc1.64002a",
                    acodec = "none",
                    width = 1920,
                    height = 1080,
                    fps = 60.0,
                    tbrKbps = 4500.0,
                    filesizeBytes = 60_000_000L,
                    protocol = "https"
                ),
                ExtractedFormat(
                    formatId = "136",
                    url = "https://cdn.example/video_720p.mp4",
                    ext = "mp4",
                    vcodec = "avc1.4d401f",
                    acodec = "none",
                    width = 1280,
                    height = 720,
                    fps = 30.0,
                    tbrKbps = 2200.0,
                    filesizeBytes = 20_000_000L,
                    protocol = "https"
                ),
                ExtractedFormat(
                    formatId = "140",
                    url = "https://cdn.example/audio.m4a",
                    ext = "m4a",
                    vcodec = "none",
                    acodec = "mp4a.40.2",
                    width = null,
                    height = null,
                    fps = null,
                    tbrKbps = 128.0,
                    filesizeBytes = 5_000_000L,
                    protocol = "https"
                )
            ),
            httpHeaders = mapOf("User-Agent" to "TestAgent/1.0")
        )
    }

    private class FakeMediaExtractorInstaller(
        initialState: YtDlpInstallState
    ) : MediaExtractorInstaller {
        private val _state = MutableStateFlow(initialState)
        override val state: StateFlow<YtDlpInstallState> = _state.asStateFlow()

        var installHandler: (suspend () -> Result<String>)? = null

        fun emit(newState: YtDlpInstallState) {
            _state.value = newState
        }

        override fun getStatus(): YtDlpInstallState = _state.value

        override fun getInstalledVersion(): String? =
            (_state.value as? YtDlpInstallState.Ready)?.version

        override suspend fun installOrUpdate(force: Boolean): Result<String> {
            return installHandler?.invoke() ?: run {
                _state.value = YtDlpInstallState.Ready("2026.03.17", 1_000L)
                Result.success("2026.03.17")
            }
        }

        override suspend fun uninstall() {
            _state.value = YtDlpInstallState.NotInstalled
        }
    }

    private data class ExtractCall(
        val url: String,
        val start: Int,
        val end: Int
    )

    private class FakeMediaPageExtractor : MediaPageExtractor {
        var prewarmCalls = 0
        val extractPageCalls = mutableListOf<ExtractCall>()
        var nextPageResult: Result<ExtractedPage> = Result.failure(IllegalStateException("Not configured"))
        var pageHandler: (suspend (url: String, start: Int, end: Int) -> Result<ExtractedPage>)? = null

        override fun prewarm() {
            prewarmCalls++
        }

        override suspend fun extractSingleOrPlaylist(
            url: String,
            playlistStart: Int,
            playlistEnd: Int,
            headers: Map<String, String>
        ): Result<ExtractedPage> {
            extractPageCalls.add(ExtractCall(url, playlistStart, playlistEnd))
            return pageHandler?.invoke(url, playlistStart, playlistEnd) ?: nextPageResult
        }

        override suspend fun extractVideoFormats(
            videoUrl: String,
            headers: Map<String, String>
        ): Result<ExtractedVideo> = Result.failure(UnsupportedOperationException())
    }

    private data class EnqueuedPlaylistBatch(
        val items: List<ExtractedPlaylistItem>,
        val preset: MediaQualityPreset,
        val startImmediately: Boolean
    )

    private class FakeDownloadEnqueuer : ExtractorDownloadEnqueuer {
        val singlePlans = mutableListOf<ResolvedDownloadPlan>()
        val playlistBatches = mutableListOf<EnqueuedPlaylistBatch>()
        var subtitleResult: Result<ExportedSubtitleResult> =
            Result.failure(UnsupportedOperationException("Not configured"))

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
        ): Result<Int> {
            playlistBatches.add(EnqueuedPlaylistBatch(items, preset, startImmediately))
            return Result.success(items.size)
        }

        override suspend fun downloadSubtitleTrack(
            track: ExtractedSubtitleTrack,
            videoNameOrTitle: String,
            headers: Map<String, String>,
            sourcePageUrl: String
        ): Result<ExportedSubtitleResult> = subtitleResult
    }
}
