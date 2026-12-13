package com.sdm.speeddownloadmanager.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Locale

data class ExportedFileInfo(
    val uriString: String,
    val actualFileName: String,
    val actualRelativePath: String
)

class FileExporter(
    private val settingsRepository: SettingsRepository? = null
) {

    fun getTempDownloadsDir(context: Context): File {
        val baseDir = context.getExternalFilesDir(TEMP_DIR_NAME)
            ?: File(context.filesDir, TEMP_DIR_NAME)
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
        return baseDir
    }

    fun createTempFile(context: Context, taskId: Long, fileName: String): File {
        val dir = getTempDownloadsDir(context)
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(80)
        return File(dir, "task_${taskId}_${safeName}.part")
    }

    fun getHlsTaskDir(context: Context, taskId: Long, createIfMissing: Boolean = true): File {
        val dir = File(getTempDownloadsDir(context), "hls_task_$taskId")
        if (createIfMissing && !dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    suspend fun exportToPublicDownloads(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String?
    ): ExportedFileInfo = withContext(Dispatchers.IO) {
        if (!tempFile.exists()) {
            throw IOException(
                LocaleHelper.localizedContext(context)
                    .getString(R.string.error_temp_file_missing, tempFile.absolutePath)
            )
        }

        // Pre-check available space on public Downloads storage before copying so tempFile stays intact on failure
        val publicCheckDir = resolvePublicDownloadsVolumeDir(context)
        StorageSpaceGuard.ensureSufficientSpace(context, publicCheckDir, tempFile.length())

        val resolvedMimeType = resolveMimeType(fileName, mimeType)
        val autoCategorize = settingsRepository?.currentSettings?.autoCategorizeFolders ?: false
        val relativePath = resolveRelativeDownloadsPath(
            fileName = fileName,
            mimeType = resolvedMimeType,
            autoCategorize = autoCategorize
        )

        exportViaMediaStore(context, tempFile, fileName, resolvedMimeType, relativePath)
    }

    fun resolveCategorySubfolder(fileName: String, mimeType: String?): String {
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (extension.isNotEmpty()) {
            when (extension) {
                in VIDEO_EXTENSIONS -> return CATEGORY_VIDEO
                in MUSIC_EXTENSIONS -> return CATEGORY_MUSIC
                in DOCUMENT_EXTENSIONS -> return CATEGORY_DOCUMENT
                in ARCHIVE_EXTENSIONS -> return CATEGORY_ARCHIVE
                in APP_EXTENSIONS -> return CATEGORY_APP
            }
        }

        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        return when {
            normalizedMime.startsWith("video/") -> CATEGORY_VIDEO
            normalizedMime.startsWith("audio/") -> CATEGORY_MUSIC
            normalizedMime == "application/vnd.android.package-archive" -> CATEGORY_APP
            normalizedMime == "application/pdf" ||
                normalizedMime.startsWith("text/") ||
                normalizedMime.contains("word") ||
                normalizedMime.contains("excel") ||
                normalizedMime.contains("powerpoint") ||
                normalizedMime.contains("spreadsheet") ||
                normalizedMime.contains("presentation") ||
                normalizedMime.contains("document") -> CATEGORY_DOCUMENT
            normalizedMime.contains("zip") ||
                normalizedMime.contains("rar") ||
                normalizedMime.contains("7z") ||
                normalizedMime.contains("tar") ||
                normalizedMime.contains("gzip") ||
                normalizedMime.contains("compressed") -> CATEGORY_ARCHIVE
            else -> CATEGORY_OTHER
        }
    }

    private fun resolvePublicDownloadsVolumeDir(context: Context): File {
        @Suppress("DEPRECATION")
        val publicDownloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        if (publicDownloads != null && (publicDownloads.exists() || publicDownloads.parentFile?.exists() == true)) {
            return publicDownloads
        }
        return context.getExternalFilesDir(null) ?: context.filesDir
    }

    private fun resolveRelativeDownloadsPath(
        fileName: String,
        mimeType: String,
        autoCategorize: Boolean
    ): String {
        if (!autoCategorize) {
            return Environment.DIRECTORY_DOWNLOADS
        }
        val category = resolveCategorySubfolder(fileName, mimeType)
        return "${Environment.DIRECTORY_DOWNLOADS}/$APP_FOLDER_NAME/$category"
    }

    private suspend fun exportViaMediaStore(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String,
        relativePath: String
    ): ExportedFileInfo {
        val resolver = context.contentResolver
        val contentValues = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val localizedCtx = LocaleHelper.localizedContext(context)
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = resolver.insert(collection, contentValues)
            ?: throw IOException(localizedCtx.getString(R.string.error_mediastore_create_failed))

        try {
            resolver.openOutputStream(itemUri)?.use { outputStream ->
                FileInputStream(tempFile).use { inputStream ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val bytesRead = inputStream.read(buffer)
                        if (bytesRead == -1) break
                        outputStream.write(buffer, 0, bytesRead)
                    }
                    outputStream.flush()
                }
            } ?: throw IOException(localizedCtx.getString(R.string.error_mediastore_open_stream_failed))

            val completeValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(itemUri, completeValues, null, null)

            // Query actual DISPLAY_NAME (e.g. "file (1).zip") and RELATIVE_PATH assigned by MediaStore
            val queried = queryMediaStoreDisplayMetadata(context, itemUri)
            val actualName = queried?.first?.takeIf { it.isNotBlank() } ?: fileName
            val actualRelPath = formatDisplayRelativePath(
                queried?.second?.takeIf { it.isNotBlank() } ?: relativePath
            )

            if (tempFile.exists()) {
                tempFile.delete()
            }
            return ExportedFileInfo(
                uriString = itemUri.toString(),
                actualFileName = actualName,
                actualRelativePath = actualRelPath
            )
        } catch (e: CancellationException) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw e
        } catch (e: Throwable) {
            runCatching { resolver.delete(itemUri, null, null) }
            StorageSpaceGuard.rethrowIfNoSpace(context, e)
            throw e
        }
    }

    private fun resolveMimeType(fileName: String, providedMimeType: String?): String {
        val cleaned = providedMimeType
            ?.substringBefore(';')
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != "application/octet-stream" }
        if (cleaned != null) return cleaned

        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (extension.isNotEmpty()) {
            val guessed = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            if (!guessed.isNullOrBlank()) return guessed
        }
        return "application/octet-stream"
    }

    companion object {
        private const val TEMP_DIR_NAME = "temp_downloads"
        private const val COPY_BUFFER_SIZE = 64 * 1024
        const val APP_FOLDER_NAME = "SpeedDownloadManager"

        const val CATEGORY_VIDEO = "Video"
        const val CATEGORY_MUSIC = "Musik"
        const val CATEGORY_DOCUMENT = "Dokumen"
        const val CATEGORY_ARCHIVE = "Arsip"
        const val CATEGORY_APP = "Aplikasi"
        const val CATEGORY_OTHER = "Lainnya"

        private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "avi", "ts")
        private val MUSIC_EXTENSIONS = setOf("mp3", "m4a", "flac", "wav", "ogg", "aac")
        private val DOCUMENT_EXTENSIONS = setOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv"
        )
        private val ARCHIVE_EXTENSIONS = setOf("zip", "rar", "7z", "tar", "gz")
        private val APP_EXTENSIONS = setOf("apk", "xapk", "apkm")

        fun formatDisplayRelativePath(rawRelativePath: String): String {
            val normalized = rawRelativePath
                .trim()
                .replace('\\', '/')
                .trim('/')
            return when {
                normalized.isEmpty() -> "Downloads"
                normalized.equals("Download", ignoreCase = true) -> "Downloads"
                normalized.startsWith("Download/", ignoreCase = true) ->
                    "Downloads/" + normalized.substring("Download/".length)
                else -> normalized
            }
        }

        fun queryMediaStoreDisplayMetadata(context: Context, uri: Uri): Pair<String?, String?>? {
            if (!uri.scheme.equals("content", ignoreCase = true)) return null
            val projection = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH
            )
            return runCatching {
                context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val pathIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    val displayName = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                    val relPath = if (pathIdx >= 0 && !cursor.isNull(pathIdx)) cursor.getString(pathIdx) else null
                    displayName to relPath
                }
            }.getOrNull()
        }

        suspend fun resolveExportedDisplayPath(
            context: Context,
            exportedUriString: String?,
            storedRelativePath: String?,
            storedFileName: String
        ): String = withContext(Dispatchers.IO) {
            if (!storedRelativePath.isNullOrBlank()) {
                val base = formatDisplayRelativePath(storedRelativePath)
                return@withContext "$base/$storedFileName"
            }
            if (!exportedUriString.isNullOrBlank()) {
                val uri = runCatching { exportedUriString.toUri() }.getOrNull()
                if (uri != null) {
                    val queried = queryMediaStoreDisplayMetadata(context, uri)
                    if (queried != null) {
                        val name = queried.first?.takeIf { it.isNotBlank() } ?: storedFileName
                        val rel = queried.second?.takeIf { it.isNotBlank() }
                        if (rel != null) {
                            return@withContext "${formatDisplayRelativePath(rel)}/$name"
                        }
                        return@withContext "Downloads/$name"
                    }
                    if (uri.scheme.equals("file", ignoreCase = true)) {
                        val path = uri.path
                        if (!path.isNullOrBlank()) {
                            val idx = path.indexOf("/Download/", ignoreCase = true)
                            if (idx >= 0) {
                                return@withContext "Downloads/" + path.substring(idx + "/Download/".length)
                            }
                        }
                    }
                }
            }
            "Downloads/$storedFileName"
        }
    }
}
