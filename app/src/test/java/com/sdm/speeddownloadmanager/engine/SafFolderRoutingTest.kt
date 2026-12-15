package com.sdm.speeddownloadmanager.engine

import android.app.Application
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.util.FileCategory
import com.sdm.speeddownloadmanager.util.FileCategoryMapper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SafFolderRoutingTest {

    private lateinit var app: Application
    private lateinit var tempWorkspaceDir: File
    private lateinit var safRootDir: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        tempWorkspaceDir = File(app.cacheDir, "saf_routing_test_${System.nanoTime()}").apply { mkdirs() }
        safRootDir = File(tempWorkspaceDir, "custom_saf_root").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempWorkspaceDir.deleteRecursively()
    }

    @Test
    fun resolveDestinationPlan_prefersSafOverMediaStoreWhenCustomTreeUriIsSet() {
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FMyMovies"

        val safPlan = FileExporter.resolveDestinationPlan(
            fileName = "trailer.mp4",
            mimeType = "video/mp4",
            autoCategorize = true,
            targetSubdir = null,
            customTreeUri = treeUri,
            customFolderLabel = "Download/MyMovies"
        )
        assertEquals(ExportRouteType.SAF, safPlan.routeType)
        assertEquals(treeUri, safPlan.safTreeUri)
        assertEquals("Download/MyMovies", safPlan.safFolderLabel)
        assertEquals("Video", safPlan.safSubfolderName)
        assertEquals(FileCategory.VIDEO, safPlan.category)

        val mediaStorePlan = FileExporter.resolveDestinationPlan(
            fileName = "trailer.mp4",
            mimeType = "video/mp4",
            autoCategorize = true,
            targetSubdir = null,
            customTreeUri = null,
            customFolderLabel = null
        )
        assertEquals(ExportRouteType.MEDIA_STORE, mediaStorePlan.routeType)
        assertNull(mediaStorePlan.safTreeUri)
        assertEquals("Download/SpeedDownloadManager/Video", mediaStorePlan.mediaStoreRelativePath)
    }

    @Test
    fun resolveDestinationPlan_handlesAutoCategorizeOffManualOverrideAndExplicitRootForSaf() {
        val treeUri = "content://com.android.externalstorage.documents/tree/1234-5678%3ASDM"

        // Auto-categorize OFF -> saves directly in selected SAF folder
        val flatPlan = FileExporter.resolveDestinationPlan(
            fileName = "song.mp3",
            mimeType = "audio/mpeg",
            autoCategorize = false,
            targetSubdir = null,
            customTreeUri = treeUri,
            customFolderLabel = "1234-5678/SDM"
        )
        assertEquals(ExportRouteType.SAF, flatPlan.routeType)
        assertNull(flatPlan.safSubfolderName)

        // Manual category override while auto-categorize OFF -> honors override category subfolder
        val overridePlan = FileExporter.resolveDestinationPlan(
            fileName = "mystery.bin",
            mimeType = "application/octet-stream",
            autoCategorize = false,
            targetSubdir = FileCategoryMapper.buildTargetSubdir(FileCategory.ARCHIVES),
            customTreeUri = treeUri,
            customFolderLabel = "1234-5678/SDM"
        )
        assertEquals(ExportRouteType.SAF, overridePlan.routeType)
        assertEquals("Archives", overridePlan.safSubfolderName)
        assertEquals(FileCategory.ARCHIVES, overridePlan.category)

        // Explicit root marker "." while auto-categorize ON -> saves directly in selected SAF folder
        val explicitRootPlan = FileExporter.resolveDestinationPlan(
            fileName = "movie.mkv",
            mimeType = "video/x-matroska",
            autoCategorize = true,
            targetSubdir = FileCategoryMapper.EXPLICIT_ROOT_MARKER,
            customTreeUri = treeUri,
            customFolderLabel = "1234-5678/SDM"
        )
        assertEquals(ExportRouteType.SAF, explicitRootPlan.routeType)
        assertNull(explicitRootPlan.safSubfolderName)
    }

    @Test
    fun resolveUniqueFileName_handlesCollisionsExtensionsDotfilesAndCaseInsensitivity() {
        val existing = listOf(
            "movie.mp4",
            "MOVIE (1).MP4",
            "notes",
            "notes (1)",
            ".nomedia"
        )

        // Skips both "movie.mp4" and case-insensitive "MOVIE (1).MP4"
        assertEquals(
            "movie (2).mp4",
            FileExporter.resolveUniqueFileName("movie.mp4", existing)
        )
        // No collision returns desired name unchanged
        assertEquals(
            "fresh.zip",
            FileExporter.resolveUniqueFileName("fresh.zip", existing)
        )
        // File without extension
        assertEquals(
            "notes (2)",
            FileExporter.resolveUniqueFileName("notes", existing)
        )
        // Leading dotfile
        assertEquals(
            ".nomedia (1)",
            FileExporter.resolveUniqueFileName(".nomedia", existing)
        )
    }

    @Test
    fun extractSafFolderLabel_formatsPrimarySdCardHomeAndGenericProviderUris() {
        assertEquals(
            "Download/MyMovies",
            FileExporter.extractSafFolderLabel(
                "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FMyMovies"
            )
        )
        assertEquals(
            "1234-5678/SDM/Videos",
            FileExporter.extractSafFolderLabel(
                "content://com.android.externalstorage.documents/tree/1234-5678%3ASDM%2FVideos"
            )
        )
        assertEquals(
            "Documents/Invoices",
            FileExporter.extractSafFolderLabel(
                "content://com.android.externalstorage.documents/tree/home%3AInvoices"
            )
        )
        assertEquals(
            "CloudDownloads",
            FileExporter.extractSafFolderLabel(
                "content://com.example.cloud.documents/tree/root-folder-id",
                documentDisplayName = "CloudDownloads"
            )
        )
    }

    @Test
    fun exportToPublicDownloads_writesToSafTreeCreatesCategorySubfolderAndHandlesCollisions() = runTest {
        val settingsRepo = SettingsRepository(app)
        settingsRepo.setAutoCategorizeFolders(true)
        val fakeTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMyCustomDir"
        settingsRepo.setCustomDownloadFolder(fakeTreeUri, "MyCustomDir")

        // Pre-seed Video/clip.mp4 inside SAF root to verify collision handling
        val videoDir = File(safRootDir, "Video").apply { mkdirs() }
        File(videoDir, "clip.mp4").writeText("existing-video-content")

        val tempSource = File(tempWorkspaceDir, "download_part.part").apply {
            writeBytes("new-video-payload-12345".toByteArray())
        }

        val exporter = FileExporter(
            settingsRepository = settingsRepo,
            safTreeResolver = { _, _ -> DocumentFile.fromFile(safRootDir) }
        )

        val result = exporter.exportToPublicDownloads(
            context = app,
            tempFile = tempSource,
            fileName = "clip.mp4",
            mimeType = "video/mp4",
            targetSubdir = null
        )

        assertFalse(result.usedSafFallback)
        assertNull(result.safFallbackReason)
        assertEquals("clip (1).mp4", result.actualFileName)
        assertEquals("MyCustomDir/Video", result.actualRelativePath)
        assertEquals("Video", result.category)
        assertFalse("Temp file should be deleted after export", tempSource.exists())

        val exportedFile = File(videoDir, "clip (1).mp4")
        assertTrue("Expected collision-renamed file in SAF Video subfolder", exportedFile.exists())
        assertEquals("new-video-payload-12345", exportedFile.readText())
        assertEquals("existing-video-content", File(videoDir, "clip.mp4").readText())

        // Clean up persisted test setting
        settingsRepo.clearCustomDownloadFolder()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun exportToPublicDownloads_fallsBackCleanlyToMediaStoreWhenSafTreeIsInaccessible() = runTest {
        val settingsRepo = SettingsRepository(app)
        settingsRepo.setAutoCategorizeFolders(true)
        settingsRepo.setCustomDownloadFolder(
            treeUri = "content://com.android.externalstorage.documents/tree/SDCARD-REMOVED%3ASDM",
            folderLabel = "SDCARD-REMOVED/SDM"
        )

        val tempSource = File(tempWorkspaceDir, "fallback_test.part").apply {
            writeText("fallback-payload")
        }

        var mediaStoreCalled = false
        var mediaStoreReceivedRelPath: String? = null

        val exporter = FileExporter(
            settingsRepository = settingsRepo,
            // Simulate revoked permission or unmounted SD card
            safTreeResolver = { _, _ -> null },
            mediaStoreExporterOverride = { _, _, fileName, _, relPath, category, targetSubdir ->
                mediaStoreCalled = true
                mediaStoreReceivedRelPath = relPath
                ExportedFileInfo(
                    uriString = "content://media/external/downloads/999",
                    actualFileName = fileName,
                    actualRelativePath = FileExporter.formatDisplayRelativePath(relPath),
                    category = category,
                    targetSubdir = targetSubdir
                )
            }
        )

        val warnings = mutableListOf<String>()
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            warnings.add(exporter.safFallbackWarnings.first())
        }

        val result = exporter.exportToPublicDownloads(
            context = app,
            tempFile = tempSource,
            fileName = "archive.zip",
            mimeType = "application/zip",
            targetSubdir = null
        )

        collectJob.cancel()

        assertTrue("Expected fallback to MediaStore exporter", mediaStoreCalled)
        assertEquals("Download/SpeedDownloadManager/Archives", mediaStoreReceivedRelPath)
        assertTrue(result.usedSafFallback)
        assertTrue(!result.safFallbackReason.isNullOrBlank())
        assertEquals("content://media/external/downloads/999", result.uriString)
        assertEquals("Downloads/SpeedDownloadManager/Archives", result.actualRelativePath)
        assertEquals(1, warnings.size)

        settingsRepo.clearCustomDownloadFolder()
    }

    @Test
    fun exportToPublicDownloads_fallsBackToMediaStoreWhenSafThrowsSecurityException() = runTest {
        val settingsRepo = SettingsRepository(app)
        settingsRepo.setAutoCategorizeFolders(false)
        settingsRepo.setCustomDownloadFolder(
            treeUri = "content://com.android.externalstorage.documents/tree/primary%3ARevoked",
            folderLabel = "Revoked"
        )

        val tempSource = File(tempWorkspaceDir, "revoked_test.part").apply {
            writeText("revoked-payload")
        }

        val exporter = FileExporter(
            settingsRepository = settingsRepo,
            safTreeResolver = { _, _: Uri -> throw SecurityException("Permission revoked by user") },
            mediaStoreExporterOverride = { _, _, fileName, _, relPath, category, targetSubdir ->
                ExportedFileInfo(
                    uriString = "content://media/external/downloads/1000",
                    actualFileName = fileName,
                    actualRelativePath = FileExporter.formatDisplayRelativePath(relPath),
                    category = category,
                    targetSubdir = targetSubdir
                )
            }
        )

        val result = exporter.exportToPublicDownloads(
            context = app,
            tempFile = tempSource,
            fileName = "document.pdf",
            mimeType = "application/pdf",
            targetSubdir = null
        )

        assertTrue(result.usedSafFallback)
        assertEquals("content://media/external/downloads/1000", result.uriString)
        assertEquals("Downloads", result.actualRelativePath)

        settingsRepo.clearCustomDownloadFolder()
    }

    @Test
    fun exportToPublicDownloads_handlesMultiLevelCollisionSuffixingAndFlatSafRoot() = runBlocking {
        val settingsRepo = SettingsRepository(app)
        try {
            settingsRepo.setAutoCategorizeFolders(false)
            val fakeTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AFlatRoot"
            settingsRepo.setCustomDownloadFolder(fakeTreeUri, "FlatRoot")
            withTimeout(5.seconds) {
                settingsRepo.settingsFlow.first {
                    !it.autoCategorizeFolders && it.customDownloadTreeUri == fakeTreeUri
                }
            }

            // Seed file.zip directly in SAF root
            File(safRootDir, "file.zip").writeText("v0-original")

            val exporter = FileExporter(
                settingsRepository = settingsRepo,
                safTreeResolver = { _, _ -> DocumentFile.fromFile(safRootDir) }
            )

            val temp1 = File(tempWorkspaceDir, "dl1.part").apply { writeText("v1-second") }
            val export1 = exporter.exportToPublicDownloads(
                context = app,
                tempFile = temp1,
                fileName = "file.zip",
                mimeType = "application/zip",
                targetSubdir = null
            )
            assertFalse(export1.usedSafFallback)
            assertEquals("file (1).zip", export1.actualFileName)
            assertEquals("FlatRoot", export1.actualRelativePath)
            assertEquals("v1-second", File(safRootDir, "file (1).zip").readText())

            val temp2 = File(tempWorkspaceDir, "dl2.part").apply { writeText("v2-third") }
            val export2 = exporter.exportToPublicDownloads(
                context = app,
                tempFile = temp2,
                fileName = "file.zip",
                mimeType = "application/zip",
                targetSubdir = null
            )
            assertFalse(export2.usedSafFallback)
            assertEquals("file (2).zip", export2.actualFileName)
            assertEquals("FlatRoot", export2.actualRelativePath)
            assertEquals("v2-third", File(safRootDir, "file (2).zip").readText())
            assertEquals("v0-original", File(safRootDir, "file.zip").readText())
        } finally {
            settingsRepo.clearCustomDownloadFolder()
        }
    }

    @Test
    fun exportToPublicDownloads_manualOverrideWinsOverAutoCategorizeInsideSafAndNullUriUsesMediaStore() = runBlocking {
        val settingsRepo = SettingsRepository(app)
        try {
            settingsRepo.setAutoCategorizeFolders(true)
            val fakeTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ASafOverride"
            settingsRepo.setCustomDownloadFolder(fakeTreeUri, "SafOverride")
            withTimeout(5.seconds) {
                settingsRepo.settingsFlow.first {
                    it.autoCategorizeFolders && it.customDownloadTreeUri == fakeTreeUri
                }
            }

            val exporter = FileExporter(
                settingsRepository = settingsRepo,
                safTreeResolver = { _, _ -> DocumentFile.fromFile(safRootDir) },
                mediaStoreExporterOverride = { _, tempFile, fileName, _, relPath, category, targetSubdir ->
                    tempFile.delete()
                    ExportedFileInfo(
                        uriString = "content://media/external/downloads/2001",
                        actualFileName = fileName,
                        actualRelativePath = FileExporter.formatDisplayRelativePath(relPath),
                        category = category,
                        targetSubdir = targetSubdir
                    )
                }
            )

            // Manual override to Archives wins over .mp4 auto-categorize Video inside SAF
            val tempOverride = File(tempWorkspaceDir, "override.part").apply { writeText("override-video") }
            val overrideResult = exporter.exportToPublicDownloads(
                context = app,
                tempFile = tempOverride,
                fileName = "clip.mp4",
                mimeType = "video/mp4",
                targetSubdir = FileCategoryMapper.buildTargetSubdir(FileCategory.ARCHIVES)
            )
            assertFalse(overrideResult.usedSafFallback)
            assertEquals("SafOverride/Archives", overrideResult.actualRelativePath)
            assertTrue(File(File(safRootDir, "Archives"), "clip.mp4").exists())
            assertFalse(File(File(safRootDir, "Video"), "clip.mp4").exists())

            // Null customDownloadTreeUri routes straight to MediaStore without fallback flag
            settingsRepo.clearCustomDownloadFolder()
            withTimeout(5.seconds) {
                settingsRepo.settingsFlow.first { it.customDownloadTreeUri == null }
            }
            val tempNull = File(tempWorkspaceDir, "null_saf.part").apply { writeText("mediastore-direct") }
            val nullResult = exporter.exportToPublicDownloads(
                context = app,
                tempFile = tempNull,
                fileName = "song.mp3",
                mimeType = "audio/mpeg",
                targetSubdir = null
            )
            assertFalse(nullResult.usedSafFallback)
            assertNull(nullResult.safFallbackReason)
            assertEquals("Downloads/SpeedDownloadManager/Audio", nullResult.actualRelativePath)
        } finally {
            settingsRepo.clearCustomDownloadFolder()
        }
    }
}
