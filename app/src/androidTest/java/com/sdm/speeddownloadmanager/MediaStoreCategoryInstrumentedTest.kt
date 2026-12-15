package com.sdm.speeddownloadmanager

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.util.FileCategory
import com.sdm.speeddownloadmanager.util.FileCategoryMapper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class MediaStoreCategoryInstrumentedTest {

    @Test
    fun exportToPublicDownloads_routesAutoCategoryManualOverrideAndDisabledModeOnRealMediaStore() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as SpeedDownloadApp
        val settingsRepo = app.settingsRepository
        val fileExporter = FileExporter(settingsRepo)

        val originalAutoCategorize = settingsRepo.currentSettings.autoCategorizeEnabled
        val createdUris = mutableListOf<Uri>()
        val tempFiles = mutableListOf<File>()
        val stamp = System.currentTimeMillis()

        try {
            // 1. Auto-categorize enabled -> .mp4 routes to Download/SpeedDownloadManager/Video/
            setAutoCategorizeAndWait(settingsRepo, enabled = true)
            val mp4Bytes = "sdm-mp4-test-payload-$stamp".toByteArray(Charsets.UTF_8)
            val mp4Temp = createTempPayload(context, fileExporter, "sdm_android_test_${stamp}_video.part", mp4Bytes)
            tempFiles.add(mp4Temp)

            val mp4Export = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = mp4Temp,
                fileName = "sdm_android_test_${stamp}_sample.mp4",
                mimeType = "video/mp4",
                targetSubdir = null
            )
            val mp4Uri = mp4Export.uriString.toUri()
            createdUris.add(mp4Uri)

            assertEquals(
                "Download/SpeedDownloadManager/Video/",
                queryRelativePath(context, mp4Uri)
            )
            assertArrayEquals(mp4Bytes, readUriBytes(context, mp4Uri))

            // 2. Auto-categorize enabled -> .zip routes to Download/SpeedDownloadManager/Archives/
            val zipBytes = byteArrayOf(0x50, 0x4B, 0x05, 0x06) + ByteArray(18) { 0x00 }
            val zipTemp = createTempPayload(context, fileExporter, "sdm_android_test_${stamp}_archive.part", zipBytes)
            tempFiles.add(zipTemp)

            val zipExport = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = zipTemp,
                fileName = "sdm_android_test_${stamp}_bundle.zip",
                mimeType = "application/zip",
                targetSubdir = null
            )
            val zipUri = zipExport.uriString.toUri()
            createdUris.add(zipUri)

            assertEquals(
                "Download/SpeedDownloadManager/Archives/",
                queryRelativePath(context, zipUri)
            )
            assertArrayEquals(zipBytes, readUriBytes(context, zipUri))

            // 3. Manual folder override (Documents) always wins over .mp4 extension category
            val overrideBytes = "sdm-override-payload-$stamp".toByteArray(Charsets.UTF_8)
            val overrideTemp = createTempPayload(context, fileExporter, "sdm_android_test_${stamp}_override.part", overrideBytes)
            tempFiles.add(overrideTemp)

            val overrideExport = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = overrideTemp,
                fileName = "sdm_android_test_${stamp}_forced_doc.mp4",
                mimeType = "video/mp4",
                targetSubdir = FileCategoryMapper.buildTargetSubdir(FileCategory.DOCUMENTS)
            )
            val overrideUri = overrideExport.uriString.toUri()
            createdUris.add(overrideUri)

            assertEquals(
                "Download/SpeedDownloadManager/Documents/",
                queryRelativePath(context, overrideUri)
            )
            assertArrayEquals(overrideBytes, readUriBytes(context, overrideUri))

            // 4. Auto-categorize disabled -> saves to the base Download/ directory
            setAutoCategorizeAndWait(settingsRepo, enabled = false)
            val baseBytes = "sdm-base-dir-payload-$stamp".toByteArray(Charsets.UTF_8)
            val baseTemp = createTempPayload(context, fileExporter, "sdm_android_test_${stamp}_base.part", baseBytes)
            tempFiles.add(baseTemp)

            val baseExport = fileExporter.exportToPublicDownloads(
                context = context,
                tempFile = baseTemp,
                fileName = "sdm_android_test_${stamp}_base.mp4",
                mimeType = "video/mp4",
                targetSubdir = null
            )
            val baseUri = baseExport.uriString.toUri()
            createdUris.add(baseUri)

            assertEquals(
                "${FileCategoryMapper.ROOT_DOWNLOADS_DIR}/",
                queryRelativePath(context, baseUri)
            )
            assertArrayEquals(baseBytes, readUriBytes(context, baseUri))
        } finally {
            // Restore original user preference
            runCatching {
                setAutoCategorizeAndWait(settingsRepo, enabled = originalAutoCategorize)
            }
            // Delete any leftover temp files
            tempFiles.forEach { file ->
                if (file.exists()) file.delete()
            }
            // Delete every created MediaStore entry and verify cleanup succeeded
            val resolver = context.contentResolver
            for (uri in createdUris) {
                val deletedRows = resolver.delete(uri, null, null)
                assertTrue("Failed to delete MediaStore test entry $uri", deletedRows > 0)
                val remaining = resolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns._ID),
                    null,
                    null,
                    null
                )?.use { it.count } ?: 0
                assertEquals("MediaStore test entry $uri should no longer exist", 0, remaining)
            }
        }
    }

    private suspend fun setAutoCategorizeAndWait(
        settingsRepo: com.sdm.speeddownloadmanager.data.settings.SettingsRepository,
        enabled: Boolean
    ) {
        settingsRepo.setAutoCategorizeFolders(enabled)
        withTimeout(5.seconds) {
            settingsRepo.settingsFlow.first { it.autoCategorizeEnabled == enabled }
        }
    }

    private fun createTempPayload(
        context: Context,
        fileExporter: FileExporter,
        name: String,
        bytes: ByteArray
    ): File {
        val dir = fileExporter.getTempDownloadsDir(context)
        return File(dir, name).apply { writeBytes(bytes) }
    }

    private fun queryRelativePath(context: Context, uri: Uri): String {
        val relPath = context.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
            null,
            null,
            null
        )?.use { cursor ->
            assertTrue("Expected MediaStore row for $uri", cursor.moveToFirst())
            val idx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            cursor.getString(idx)
        }
        assertNotNull("Expected non-null RELATIVE_PATH for $uri", relPath)
        return relPath!!
    }

    private fun readUriBytes(context: Context, uri: Uri): ByteArray {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        assertNotNull("Expected readable InputStream for $uri", bytes)
        return bytes!!
    }
}
