package com.sdm.speeddownloadmanager.engine.zip

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import com.sdm.speeddownloadmanager.engine.StorageSpaceGuard
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.AutoOrganizeFolderHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.util.Locale
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

enum class LocalZipErrorReason {
    ENCRYPTED_OR_UNSUPPORTED,
    CORRUPT_OR_INVALID,
    ZIP_BOMB_LIMIT_EXCEEDED,
    NO_EXTRACTABLE_ENTRIES,
    STORAGE_FULL,
    IO_ERROR
}

data class LocalZipExtractProgress(
    val completedFiles: Int,
    val totalFiles: Int,
    val currentEntryName: String,
    val extractedBytes: Long
)

sealed interface LocalZipExtractionResult {
    data class Success(
        val extractedCount: Int,
        val skippedUnsafeCount: Int,
        val totalBytesExtracted: Long,
        val destinationDisplayPath: String,
        val usedSafFallback: Boolean = false
    ) : LocalZipExtractionResult

    data class Error(
        val reason: LocalZipErrorReason,
        val message: String? = null
    ) : LocalZipExtractionResult
}

/**
 * Output sink abstraction so [LocalZipExtractor.extractStream] can be executed identically on
 * pure JVM unit tests (local [File] directory) and Android runtime (SAF [DocumentFile] or
 * [MediaStore.Downloads]).
 */
interface LocalZipOutputSink {
    val destinationDisplayPath: String
    val usedSafFallback: Boolean
        get() = false

    /**
     * Writes a single validated ZIP entry located at [relativeSegments] (e.g. `["docs", "readme.txt"]`)
     * by invoking [writeContent] with an open [OutputStream]. Returns the number of bytes written.
     */
    suspend fun writeEntry(
        relativeSegments: List<String>,
        writeContent: suspend (OutputStream) -> Long
    ): Long
}

/**
 * Secure, pure-Kotlin local ZIP extractor with strict defenses against:
 * - **Zip Slip (Path Traversal):** rejects entries containing `..`, absolute paths (`/` or `\`),
 *   Windows drive prefixes, null bytes, control characters, or illegal filesystem characters.
 * - **Zip Bombs:** enforces hard limits on total entry count ([DEFAULT_MAX_ENTRIES]) and actual
 *   decompressed byte count ([DEFAULT_MAX_TOTAL_BYTES]), independent of untrusted ZIP header sizes.
 * - **Cooperative cancellation:** checks coroutine liveness on every entry and copy chunk, and
 *   always propagates [CancellationException].
 */
object LocalZipExtractor {

    private const val TAG = "LocalZipExtractor"

    const val DEFAULT_MAX_ENTRIES = 2_000
    const val DEFAULT_MAX_TOTAL_BYTES = 2L * 1024L * 1024L * 1024L // 2 GiB
    const val EXTRACTED_ROOT_FOLDER = "Extracted"
    private const val COPY_BUFFER_SIZE = 64 * 1024

    private val ILLEGAL_SEGMENT_CHARS = Regex("""[:*?"<>|\u0000]""")
    private val WINDOWS_DRIVE_PREFIX = Regex("""^[A-Za-z]:""")

    private class ZipBombLimitException(message: String) : IOException(message)

    /**
     * Derives a safe destination folder name from an archive filename (e.g. `bundle.zip` -> `bundle`).
     */
    fun sanitizeArchiveFolderName(archiveFileName: String?): String {
        val trimmed = archiveFileName?.trim().orEmpty()
        val withoutExt = if (trimmed.endsWith(".zip", ignoreCase = true)) {
            trimmed.dropLast(4)
        } else {
            trimmed
        }
        return AutoOrganizeFolderHelper.sanitizeFolderName(withoutExt, fallback = "Archive")
    }

    /**
     * Strictly validates and normalizes a ZIP entry name into safe relative path segments.
     *
     * Returns `null` if the entry is unsafe (path traversal, absolute path, null byte, drive letter,
     * control character, or illegal filesystem character).
     */
    fun sanitizeEntryPath(rawEntryName: String?): List<String>? {
        if (rawEntryName.isNullOrBlank()) return null
        if (rawEntryName.contains('\u0000')) return null
        if (rawEntryName.startsWith("/") || rawEntryName.startsWith("\\")) return null
        if (WINDOWS_DRIVE_PREFIX.containsMatchIn(rawEntryName)) return null
        if (rawEntryName.contains("..")) return null

        for (ch in rawEntryName) {
            if (ch.isISOControl()) return null
        }

        val normalized = rawEntryName.replace('\\', '/')
        val rawSegments = normalized.split('/')
        val cleanSegments = ArrayList<String>(rawSegments.size)
        for (segment in rawSegments) {
            if (segment.isEmpty()) continue
            if (segment == "." || segment == "..") return null
            if (ILLEGAL_SEGMENT_CHARS.containsMatchIn(segment)) return null
            val trimmed = segment.trim()
            if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return null
            cleanSegments.add(trimmed)
        }
        return cleanSegments.takeIf { it.isNotEmpty() }
    }

    /**
     * Pure JVM extraction into a local [destDir] with canonical-path containment verification.
     */
    suspend fun extractToDirectory(
        inputStream: InputStream,
        destDir: File,
        selectedEntries: Set<String>? = null,
        estimatedTotalFiles: Int = 0,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
        onProgress: (LocalZipExtractProgress) -> Unit = {}
    ): LocalZipExtractionResult = withContext(Dispatchers.IO) {
        if (!destDir.exists() && !destDir.mkdirs()) {
            return@withContext LocalZipExtractionResult.Error(
                reason = LocalZipErrorReason.IO_ERROR,
                message = "Unable to create destination directory: ${destDir.absolutePath}"
            )
        }
        val canonicalRoot = destDir.canonicalFile
        val canonicalRootPrefix = canonicalRoot.path.let { path ->
            if (path.endsWith(File.separator)) path else path + File.separator
        }

        val sink = object : LocalZipOutputSink {
            override val destinationDisplayPath: String = canonicalRoot.absolutePath

            override suspend fun writeEntry(
                relativeSegments: List<String>,
                writeContent: suspend (OutputStream) -> Long
            ): Long {
                var target = canonicalRoot
                for (segment in relativeSegments) {
                    target = File(target, segment)
                }
                val canonicalTarget = target.canonicalFile
                if (!canonicalTarget.path.startsWith(canonicalRootPrefix)) {
                    throw SecurityException("Zip Slip blocked: ${canonicalTarget.path}")
                }
                canonicalTarget.parentFile?.let { parent ->
                    if (!parent.exists() && !parent.mkdirs()) {
                        throw IOException("Unable to create parent folder: ${parent.absolutePath}")
                    }
                }
                return try {
                    FileOutputStream(canonicalTarget).use { fos ->
                        writeContent(fos)
                    }
                } catch (t: Throwable) {
                    runCatching { canonicalTarget.delete() }
                    throw t
                }
            }
        }

        extractStream(
            inputStream = inputStream,
            sink = sink,
            selectedEntries = selectedEntries,
            estimatedTotalFiles = estimatedTotalFiles,
            maxEntries = maxEntries,
            maxTotalBytes = maxTotalBytes,
            onProgress = onProgress
        )
    }

    /**
     * Extracts a ZIP archive referenced by [zipUriString] into the user's configured export
     * destination under `Extracted/<archiveName>/`:
     * - Uses the custom SAF folder when configured & writable.
     * - Safely falls back to MediaStore `Download/SpeedDownloadManager/Extracted/<archiveName>/`.
     */
    suspend fun extractToPublicStorage(
        context: Context,
        zipUriString: String,
        archiveFileName: String,
        settingsRepository: SettingsRepository? = null,
        selectedEntries: Set<String>? = null,
        estimatedTotalFiles: Int = 0,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
        onProgress: (LocalZipExtractProgress) -> Unit = {}
    ): LocalZipExtractionResult = withContext(Dispatchers.IO) {
        val archiveFolderName = sanitizeArchiveFolderName(archiveFileName)
        val settings = runCatching { settingsRepository?.readCurrentSettings() }.getOrNull()
        val customTreeUri = settings?.customDownloadTreeUri?.takeIf { it.isNotBlank() }

        var sink: LocalZipOutputSink? = null
        var usedSafFallback = false

        if (customTreeUri != null) {
            val safSink = createSafSink(
                context = context,
                treeUriString = customTreeUri,
                customFolderLabel = settings.customDownloadFolderLabel,
                archiveFolderName = archiveFolderName
            )
            if (safSink != null) {
                sink = safSink
            } else {
                usedSafFallback = true
                AppLog.w(TAG, "SAF folder unavailable for ZIP extraction; falling back to MediaStore")
            }
        }

        if (sink == null) {
            // Pre-check available storage before writing to public Downloads
            val checkDir = resolvePublicDownloadsVolumeDir(context)
            try {
                StorageSpaceGuard.ensureSufficientSpace(
                    context = context,
                    targetDir = checkDir,
                    requiredBytes = 1L * 1024L * 1024L
                )
            } catch (e: NonRetryableDownloadException) {
                return@withContext LocalZipExtractionResult.Error(
                    reason = LocalZipErrorReason.STORAGE_FULL,
                    message = e.message
                )
            }
            sink = MediaStoreZipOutputSink(
                context = context,
                archiveFolderName = archiveFolderName,
                usedSafFallback = usedSafFallback
            )
        }

        val inputStream = runCatching {
            context.contentResolver.openInputStream(zipUriString.toUri())
        }.getOrNull()
            ?: return@withContext LocalZipExtractionResult.Error(
                reason = LocalZipErrorReason.IO_ERROR,
                message = "Unable to open archive URI"
            )

        inputStream.use { stream ->
            extractStream(
                inputStream = stream,
                sink = sink,
                selectedEntries = selectedEntries,
                estimatedTotalFiles = estimatedTotalFiles,
                maxEntries = maxEntries,
                maxTotalBytes = maxTotalBytes,
                onProgress = onProgress
            )
        }
    }

    /**
     * Core streaming extractor operating on any [LocalZipOutputSink].
     */
    suspend fun extractStream(
        inputStream: InputStream,
        sink: LocalZipOutputSink,
        selectedEntries: Set<String>? = null,
        estimatedTotalFiles: Int = 0,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
        onProgress: (LocalZipExtractProgress) -> Unit = {}
    ): LocalZipExtractionResult = withContext(Dispatchers.IO) {
        val safeMaxEntries = maxEntries.coerceAtLeast(1)
        val safeMaxTotalBytes = maxTotalBytes.coerceAtLeast(1L)

        // Peek magic bytes so non-ZIP/corrupt streams fail deterministically instead of looking empty
        val pushback = PushbackInputStream(inputStream, 4)
        val header = ByteArray(4)
        val headerRead = readFully(pushback, header)
        if (headerRead < 4 || !isValidZipMagic(header)) {
            return@withContext LocalZipExtractionResult.Error(
                reason = LocalZipErrorReason.CORRUPT_OR_INVALID,
                message = "Invalid ZIP header"
            )
        }
        pushback.unread(header, 0, headerRead)

        val expectedTotal = when {
            selectedEntries != null -> selectedEntries.size
            estimatedTotalFiles > 0 -> estimatedTotalFiles
            else -> 0
        }

        var seenEntries = 0
        var extractedFiles = 0
        var skippedUnsafe = 0
        var totalExtractedBytes = 0L

        try {
            ZipInputStream(pushback).use { zis ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zis.nextEntry ?: break
                    seenEntries++
                    if (seenEntries > safeMaxEntries) {
                        throw ZipBombLimitException(
                            "Archive exceeds safe entry limit ($safeMaxEntries)"
                        )
                    }

                    val rawName = entry.name
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }

                    if (selectedEntries != null && rawName !in selectedEntries) {
                        zis.closeEntry()
                        continue
                    }

                    val safeSegments = sanitizeEntryPath(rawName)
                    if (safeSegments == null) {
                        skippedUnsafe++
                        zis.closeEntry()
                        continue
                    }

                    val entryWritten = sink.writeEntry(safeSegments) { output ->
                        var entryBytes = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            totalExtractedBytes += read
                            if (totalExtractedBytes > safeMaxTotalBytes) {
                                throw ZipBombLimitException(
                                    "Archive exceeds safe uncompressed size limit ($safeMaxTotalBytes bytes)"
                                )
                            }
                            output.write(buffer, 0, read)
                            entryBytes += read
                        }
                        output.flush()
                        entryBytes
                    }

                    zis.closeEntry()
                    extractedFiles++
                    val reportedTotal = maxOf(expectedTotal, extractedFiles)
                    onProgress(
                        LocalZipExtractProgress(
                            completedFiles = extractedFiles,
                            totalFiles = reportedTotal,
                            currentEntryName = safeSegments.joinToString("/"),
                            extractedBytes = totalExtractedBytes
                        )
                    )
                    // Keep entryWritten referenced to avoid unused warning
                    if (entryWritten < 0L) break
                }
            }

            if (extractedFiles == 0) {
                LocalZipExtractionResult.Error(
                    reason = LocalZipErrorReason.NO_EXTRACTABLE_ENTRIES,
                    message = if (skippedUnsafe > 0) {
                        "All entries were skipped due to unsafe paths"
                    } else {
                        "No files extracted"
                    }
                )
            } else {
                LocalZipExtractionResult.Success(
                    extractedCount = extractedFiles,
                    skippedUnsafeCount = skippedUnsafe,
                    totalBytesExtracted = totalExtractedBytes,
                    destinationDisplayPath = sink.destinationDisplayPath,
                    usedSafFallback = sink.usedSafFallback
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ZipBombLimitException) {
            LocalZipExtractionResult.Error(
                reason = LocalZipErrorReason.ZIP_BOMB_LIMIT_EXCEEDED,
                message = e.message
            )
        } catch (e: NonRetryableDownloadException) {
            LocalZipExtractionResult.Error(
                reason = LocalZipErrorReason.STORAGE_FULL,
                message = e.message
            )
        } catch (e: ZipException) {
            val msg = e.message.orEmpty()
            val reason = if (isEncryptedOrUnsupportedError(msg)) {
                LocalZipErrorReason.ENCRYPTED_OR_UNSUPPORTED
            } else {
                LocalZipErrorReason.CORRUPT_OR_INVALID
            }
            LocalZipExtractionResult.Error(reason = reason, message = msg)
        } catch (e: EOFException) {
            LocalZipExtractionResult.Error(
                reason = LocalZipErrorReason.CORRUPT_OR_INVALID,
                message = e.message
            )
        } catch (e: SecurityException) {
            LocalZipExtractionResult.Error(
                reason = LocalZipErrorReason.IO_ERROR,
                message = e.message
            )
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            val reason = when {
                isEncryptedOrUnsupportedError(msg) -> LocalZipErrorReason.ENCRYPTED_OR_UNSUPPORTED
                StorageSpaceGuard.isNoSpaceLeftError(e) -> LocalZipErrorReason.STORAGE_FULL
                else -> LocalZipErrorReason.IO_ERROR
            }
            LocalZipExtractionResult.Error(reason = reason, message = msg)
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read <= 0) break
            offset += read
        }
        return offset
    }

    private fun isValidZipMagic(header: ByteArray): Boolean {
        if (header.size < 4) return false
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        // PK\x03\x04 (local file header), PK\x05\x06 (empty archive), PK\x07\x08 (spanned)
        return b0 == 0x50 && b1 == 0x4B && (
            (b2 == 0x03 && b3 == 0x04) ||
                (b2 == 0x05 && b3 == 0x06) ||
                (b2 == 0x07 && b3 == 0x08)
            )
    }

    private fun isEncryptedOrUnsupportedError(message: String): Boolean {
        val lower = message.lowercase(Locale.ROOT)
        return lower.contains("encrypted") ||
            lower.contains("password") ||
            lower.contains("only deflated") ||
            lower.contains("unsupported") ||
            lower.contains("compression method")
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

    private fun createSafSink(
        context: Context,
        treeUriString: String,
        customFolderLabel: String?,
        archiveFolderName: String
    ): LocalZipOutputSink? {
        val treeUri = runCatching { treeUriString.toUri() }.getOrNull() ?: return null
        val rootDir = FileExporter.resolveAccessibleSafTree(context, treeUri) ?: return null
        if (!rootDir.exists() || !rootDir.isDirectory || !rootDir.canWrite()) return null

        val extractedDir = findOrCreateSafSubdir(rootDir, EXTRACTED_ROOT_FOLDER) ?: return null
        val archiveDir = findOrCreateSafSubdir(extractedDir, archiveFolderName) ?: return null

        val rootLabel = FileExporter.extractSafFolderLabel(treeUriString, customFolderLabel)
        val displayPath = "$rootLabel/$EXTRACTED_ROOT_FOLDER/$archiveFolderName"

        return SafZipOutputSink(
            context = context,
            archiveRootDir = archiveDir,
            destinationDisplayPath = displayPath
        )
    }

    private fun findOrCreateSafSubdir(parent: DocumentFile, name: String): DocumentFile? {
        val exact = parent.findFile(name)
        if (exact != null && exact.isDirectory) return exact
        val caseInsensitive = runCatching {
            parent.listFiles().firstOrNull { child ->
                child.isDirectory && child.name.equals(name, ignoreCase = true)
            }
        }.getOrNull()
        if (caseInsensitive != null) return caseInsensitive
        return parent.createDirectory(name)
    }

    private class SafZipOutputSink(
        private val context: Context,
        private val archiveRootDir: DocumentFile,
        override val destinationDisplayPath: String
    ) : LocalZipOutputSink {

        private val dirCache = HashMap<List<String>, DocumentFile>()

        override suspend fun writeEntry(
            relativeSegments: List<String>,
            writeContent: suspend (OutputStream) -> Long
        ): Long {
            val dirSegments = relativeSegments.dropLast(1)
            val rawFileName = relativeSegments.last()
            val targetDir = resolveOrCreateDir(dirSegments)
                ?: throw IOException("Unable to create SAF subfolder for $rawFileName")

            val existingNames = runCatching {
                targetDir.listFiles().mapNotNull { it.name }
            }.getOrDefault(emptyList())
            val uniqueName = FileExporter.resolveUniqueFileName(rawFileName, existingNames)
            val mimeType = resolveMimeFromFileName(uniqueName)

            val docFile = targetDir.createFile(mimeType, uniqueName)
                ?: throw IOException("Unable to create SAF file: $uniqueName")

            return try {
                val out = context.contentResolver.openOutputStream(docFile.uri)
                    ?: throw IOException("Unable to open SAF output stream for $uniqueName")
                out.use { stream ->
                    writeContent(stream)
                }
            } catch (t: Throwable) {
                runCatching { docFile.delete() }
                throw t
            }
        }

        private fun resolveOrCreateDir(dirSegments: List<String>): DocumentFile? {
            if (dirSegments.isEmpty()) return archiveRootDir
            dirCache[dirSegments]?.let { return it }

            var current = archiveRootDir
            val built = ArrayList<String>(dirSegments.size)
            for (segment in dirSegments) {
                built.add(segment)
                val key = built.toList()
                val cached = dirCache[key]
                if (cached != null) {
                    current = cached
                } else {
                    val next = findOrCreateSafSubdir(current, segment) ?: return null
                    dirCache[key] = next
                    current = next
                }
            }
            return current
        }
    }

    private class MediaStoreZipOutputSink(
        private val context: Context,
        archiveFolderName: String,
        override val usedSafFallback: Boolean
    ) : LocalZipOutputSink {

        private val baseRelativePath =
            "${Environment.DIRECTORY_DOWNLOADS}/${FileExporter.APP_FOLDER_NAME}/$EXTRACTED_ROOT_FOLDER/$archiveFolderName"

        override val destinationDisplayPath: String =
            "Download/${FileExporter.APP_FOLDER_NAME}/$EXTRACTED_ROOT_FOLDER/$archiveFolderName"

        override suspend fun writeEntry(
            relativeSegments: List<String>,
            writeContent: suspend (OutputStream) -> Long
        ): Long {
            val dirSegments = relativeSegments.dropLast(1)
            val fileName = relativeSegments.last()
            val relativePath = if (dirSegments.isEmpty()) {
                "$baseRelativePath/"
            } else {
                "$baseRelativePath/${dirSegments.joinToString("/")}/"
            }

            val resolver = context.contentResolver
            val contentValues = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, resolveMimeFromFileName(fileName))
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val itemUri = resolver.insert(collection, contentValues)
                ?: throw IOException("Failed to create MediaStore entry for $fileName")

            return try {
                val out = resolver.openOutputStream(itemUri)
                    ?: throw IOException("Failed to open MediaStore stream for $fileName")
                val written = out.use { stream ->
                    writeContent(stream)
                }
                val completeValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(itemUri, completeValues, null, null)
                written
            } catch (ce: CancellationException) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw ce
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                StorageSpaceGuard.rethrowIfNoSpace(context, t)
                throw t
            }
        }
    }

    private fun resolveMimeFromFileName(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "txt", "log", "md", "csv" -> "text/plain"
            "json" -> "application/json"
            "xml" -> "application/xml"
            "html", "htm" -> "text/html"
            "pdf" -> "application/pdf"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            else -> "application/octet-stream"
        }
    }
}
