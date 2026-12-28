package com.sdm.speeddownloadmanager.ui.extractor

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPhotoItem
import com.sdm.speeddownloadmanager.engine.extractor.PhotoGalleryResult
import com.sdm.speeddownloadmanager.engine.extractor.SanitizedExtractorErrorKind
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtractorSheetCopyFormattingTest {

    private fun localizedResources(languageTag: String): Resources {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val locale = Locale.forLanguageTag(languageTag)
        val config = Configuration(baseContext.resources.configuration).apply {
            setLocale(locale)
        }
        return baseContext.createConfigurationContext(config).resources
    }

    @Test
    fun loadingHeaderAndCopy_matchContextInEnglishAndIndonesian() {
        val en = localizedResources("en")
        val id = localizedResources("in")

        // PHOTO hint
        val (photoTitleRes, photoSubRes) = resolveLookingUpCopyRes(ExtractorMediaHint.PHOTO)
        assertEquals("Download Photos", en.getString(resolveExtractorHeaderTitleRes(ExtractorMediaHint.PHOTO)))
        assertEquals("Unduh Foto", id.getString(resolveExtractorHeaderTitleRes(ExtractorMediaHint.PHOTO)))
        assertEquals("Finding photos on page…", en.getString(photoTitleRes))
        assertEquals("Mencari foto di halaman…", id.getString(photoTitleRes))
        assertEquals("Checking available photos", en.getString(photoSubRes))
        assertEquals("Memeriksa foto yang tersedia", id.getString(photoSubRes))

        // MEDIA hint
        val (mediaTitleRes, mediaSubRes) = resolveLookingUpCopyRes(ExtractorMediaHint.MEDIA)
        assertEquals("Download Media", en.getString(resolveExtractorHeaderTitleRes(ExtractorMediaHint.MEDIA)))
        assertEquals("Unduh Media", id.getString(resolveExtractorHeaderTitleRes(ExtractorMediaHint.MEDIA)))
        assertEquals("Finding media on page…", en.getString(mediaTitleRes))
        assertEquals("Mencari media di halaman…", id.getString(mediaTitleRes))
        assertEquals("Checking available photos, videos, and audio", en.getString(mediaSubRes))
        assertEquals("Memeriksa foto, video, dan audio yang tersedia", id.getString(mediaSubRes))

        // VIDEO hint
        val (videoTitleRes, videoSubRes) = resolveLookingUpCopyRes(ExtractorMediaHint.VIDEO)
        assertEquals("Download Video", en.getString(resolveExtractorHeaderTitleRes(ExtractorMediaHint.VIDEO)))
        assertEquals("Unduh Video", id.getString(resolveExtractorHeaderTitleRes(ExtractorMediaHint.VIDEO)))
        assertEquals("Finding video on page…", en.getString(videoTitleRes))
        assertEquals("Mencari video di halaman…", id.getString(videoTitleRes))
        assertEquals("Checking available video qualities and audio options", en.getString(videoSubRes))
        assertEquals("Memeriksa kualitas video dan opsi audio", id.getString(videoSubRes))
    }

    @Test
    fun loadedGalleryHeaderBadgeAndToast_distinguishPhotoOnlyFromMixedCarousel() {
        val en = localizedResources("en")
        val id = localizedResources("in")

        val photoOnlyPhase = ExtractorPhase.PhotoGalleryReady(
            gallery = PhotoGalleryResult(
                id = "p1",
                platform = "instagram",
                title = "Sunset",
                author = "snapper",
                webpageUrl = "https://www.instagram.com/p/photo123/",
                items = listOf(
                    ExtractedPhotoItem("1", "https://cdn.example/1.jpg", isVideo = false),
                    ExtractedPhotoItem("2", "https://cdn.example/2.jpg", isVideo = false)
                )
            ),
            selectedIds = setOf("1", "2")
        )
        val photoOnlyState = VideoExtractorUiState(
            isVisible = true,
            sourceUrl = photoOnlyPhase.gallery.webpageUrl,
            phase = photoOnlyPhase
        )
        val photoHint = resolveEffectiveMediaHint(photoOnlyState)
        assertEquals(ExtractorMediaHint.PHOTO, photoHint)
        assertEquals("Download Photos", en.getString(resolveExtractorHeaderTitleRes(photoHint)))
        assertEquals("Unduh Foto", id.getString(resolveExtractorHeaderTitleRes(photoHint)))
        assertEquals("2 photos", en.getString(resolveGalleryCountBadgeRes(photoOnlyPhase), 2))
        assertEquals("2 foto", id.getString(resolveGalleryCountBadgeRes(photoOnlyPhase), 2))

        val mixedPhase = ExtractorPhase.PhotoGalleryReady(
            gallery = PhotoGalleryResult(
                id = "m1",
                platform = "instagram",
                title = "Trip",
                author = "traveler",
                webpageUrl = "https://www.instagram.com/p/mixed123/",
                items = listOf(
                    ExtractedPhotoItem("1", "https://cdn.example/1.jpg", isVideo = false),
                    ExtractedPhotoItem("2", "https://cdn.example/2.mp4", extension = "mp4", isVideo = true)
                )
            ),
            selectedIds = setOf("1", "2")
        )
        val mixedState = VideoExtractorUiState(
            isVisible = true,
            sourceUrl = mixedPhase.gallery.webpageUrl,
            phase = mixedPhase
        )
        val mixedHint = resolveEffectiveMediaHint(mixedState)
        assertEquals(ExtractorMediaHint.MEDIA, mixedHint)
        assertEquals("Download Media", en.getString(resolveExtractorHeaderTitleRes(mixedHint)))
        assertEquals("Unduh Media", id.getString(resolveExtractorHeaderTitleRes(mixedHint)))
        assertEquals("2 items", en.getString(resolveGalleryCountBadgeRes(mixedPhase), 2))
        assertEquals("2 item", id.getString(resolveGalleryCountBadgeRes(mixedPhase), 2))

        // Toast formatting: mixed carousel vs photo-only
        val mixedStartedEvent = VideoExtractorEvent.DownloadEnqueued(
            count = 2,
            startImmediately = true,
            firstFileName = "Trip",
            isPhotoGallery = true,
            includesVideoSlides = true
        )
        assertEquals("Queued 2 item(s) for download", formatExtractorEnqueuedMessage(en, mixedStartedEvent))
        assertEquals("2 item dimasukkan ke antrean unduhan", formatExtractorEnqueuedMessage(id, mixedStartedEvent))

        val mixedSavedEvent = mixedStartedEvent.copy(startImmediately = false)
        assertEquals("Saved 2 item(s) for later", formatExtractorEnqueuedMessage(en, mixedSavedEvent))
        assertEquals("2 item disimpan untuk nanti", formatExtractorEnqueuedMessage(id, mixedSavedEvent))

        val photosStartedEvent = VideoExtractorEvent.DownloadEnqueued(
            count = 3,
            startImmediately = true,
            firstFileName = "Sunset",
            isPhotoGallery = true,
            includesVideoSlides = false
        )
        assertEquals("Queued 3 photo(s) for download", formatExtractorEnqueuedMessage(en, photosStartedEvent))
        assertEquals("3 foto dimasukkan ke antrean unduhan", formatExtractorEnqueuedMessage(id, photosStartedEvent))
    }

    @Test
    fun errorHeadlineAndBrowserButton_matchHintInEnglishAndIndonesian() {
        val en = localizedResources("en")
        val id = localizedResources("in")

        val genericError = ExtractorPhase.Error(
            url = "https://www.instagram.com/p/abc/",
            message = "Generic error",
            errorKind = SanitizedExtractorErrorKind.GENERIC
        )

        assertEquals(
            "Couldn't load photos",
            en.getString(resolveExtractorErrorTitleRes(genericError, ExtractorMediaHint.PHOTO))
        )
        assertEquals(
            "Gagal memuat foto",
            id.getString(resolveExtractorErrorTitleRes(genericError, ExtractorMediaHint.PHOTO))
        )

        assertEquals(
            "Couldn't load media",
            en.getString(resolveExtractorErrorTitleRes(genericError, ExtractorMediaHint.MEDIA))
        )
        assertEquals(
            "Gagal memuat media",
            id.getString(resolveExtractorErrorTitleRes(genericError, ExtractorMediaHint.MEDIA))
        )

        assertEquals(
            "Couldn't load video",
            en.getString(resolveExtractorErrorTitleRes(genericError, ExtractorMediaHint.VIDEO))
        )
        assertEquals(
            "Gagal memuat video",
            id.getString(resolveExtractorErrorTitleRes(genericError, ExtractorMediaHint.VIDEO))
        )

        assertEquals("Open in Speed Browser", en.getString(R.string.extractor_error_open_browser))
        assertEquals("Buka di Speed Browser", id.getString(R.string.extractor_error_open_browser))
    }
}
