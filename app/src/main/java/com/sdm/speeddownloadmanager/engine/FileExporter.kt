package com.sdm.speeddownloadmanager.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.AutoOrganizeFolderHelper
import com.sdm.speeddownloadmanager.util.FileCategory
import com.sdm.speeddownloadmanager.util.FileCategoryMapper
import com.sdm.speeddownloadmanager.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

enum class ExportRouteType {
    SAF,
    MEDIA_STORE
}

data class ExportDestinationPlan(
    val routeType: ExportRouteType,
    val safTreeUri: String?,
    val safFolderLabel: String?,
    val safSubfolderName: String?,
    val mediaStoreRelativePath: String,
    val category: FileCategory,
    val targetSubdir: String,
    val safSubfolderSegments: List<String> = listOfNotNull(safSubfolderName)
)

data class ExportedFileInfo(
    val uriString: String,
    val actualFileName: String,
    val actualRelativePath: String,
    val category: String = FileCategory.OTHERS.folderName,
    val targetSubdir: String = "",
    val usedSafFallback: Boolean = false,
    val safFallbackReason: String? = null
)

/**
 * Parameters allowing [com.sdm.speeddownloadmanager.engine.hls.HlsSegmentMuxer] and
 * [com.sdm.speeddownloadmanager.engine.dash.DashSegmentMuxer] to export a locally remuxed
 * app-private `cacheDir` output file into `MediaStore.Downloads` (`IS_PENDING = 1 -> 0`) or a
 * custom SAF folder using a 4 MB bulk buffer (`FAST_CACHE_COPY`), avoiding tiny `MediaMuxer`
 * syscalls across Android's userspace FUSE daemon.
 */
data class DirectMuxExportRequest(
    val fileExporter: FileExporter,
    val rawFileName: String,
    val targetSubdir: String? = null,
    val groupTitle: String? = null,
    val resolveFileName: (rawName: String, extension: String) -> String
)

class FileExporter(
    private val settingsRepository: SettingsRepository? = null,
    @get:VisibleForTesting
    internal val safTreeResolver: (Context, Uri) -> DocumentFile? = ::resolveAccessibleSafTree,
    @get:VisibleForTesting
    internal val mediaStoreExporterOverride: (
        suspend (Context, File, String, String, String, String, String) -> ExportedFileInfo
    )? = null,
    @get:VisibleForTesting
    internal val onMediaStoreChunkCopied: ((Uri) -> Unit)? = null
) {

    private val _safFallbackWarnings = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val safFallbackWarnings: SharedFlow<String> = _safFallbackWarnings.asSharedFlow()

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

    /**
     * Returns the single staging file (`<taskId>.sdm.part`) used by the Direct Positional Write
     * HTTP multi-thread engine inside app-private staging storage.
     */
    fun createDirectStagingFile(context: Context, taskId: Long): File {
        val dir = getTempDownloadsDir(context)
        return File(dir, "${taskId}.sdm.part")
    }

    fun getHlsTaskDir(context: Context, taskId: Long, createIfMissing: Boolean = true): File {
        val dir = File(getTempDownloadsDir(context), "hls_task_$taskId")
        if (createIfMissing && !dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun getDashTaskDir(context: Context, taskId: Long, createIfMissing: Boolean = true): File {
        val dir = File(getTempDownloadsDir(context), "dash_task_$taskId")
        if (createIfMissing && !dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    suspend fun exportToPublicDownloads(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String?,
        targetSubdir: String? = null,
        groupTitle: String? = null
    ): ExportedFileInfo = withContext(Dispatchers.IO) {
        if (!tempFile.exists()) {
            throw IOException(
                LocaleHelper.localizedContext(context)
                    .getString(R.string.error_temp_file_missing, tempFile.absolutePath)
            )
        }

        val resolvedMimeType = resolveMimeType(fileName, mimeType)
        val settings = settingsRepository?.readCurrentSettings()
        val autoCategorize = settings?.autoCategorizeEnabled ?: false
        val autoOrganizeByFileType = settings?.autoOrganizeByFileType ?: false
        val autoOrganizeByGroup = settings?.autoOrganizeByGroup ?: false
        val plan = resolveDestinationPlan(
            fileName = fileName,
            mimeType = resolvedMimeType,
            autoCategorize = autoCategorize,
            targetSubdir = targetSubdir,
            customTreeUri = settings?.customDownloadTreeUri,
            customFolderLabel = settings?.customDownloadFolderLabel,
            autoOrganizeByFileType = autoOrganizeByFileType,
            autoOrganizeByGroup = autoOrganizeByGroup,
            groupTitle = groupTitle
        )

        var safFallbackReason: String? = null
        if (plan.routeType == ExportRouteType.SAF && !plan.safTreeUri.isNullOrBlank()) {
            try {
                return@withContext exportViaSaf(
                    context = context,
                    tempFile = tempFile,
                    fileName = fileName,
                    mimeType = resolvedMimeType,
                    plan = plan
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: SafUnavailableException) {
                safFallbackReason = e.message ?: "Custom SAF folder unavailable"
                AppLog.w(
                    TAG,
                    "SAF export unavailable ($safFallbackReason); falling back to MediaStore Downloads",
                    e
                )
                val localizedCtx = LocaleHelper.localizedContext(context)
                _safFallbackWarnings.tryEmit(
                    localizedCtx.getString(R.string.settings_saf_fallback_warning)
                )
            } catch (e: SecurityException) {
                safFallbackReason = e.message ?: "SAF permission revoked"
                AppLog.w(
                    TAG,
                    "SAF permission revoked ($safFallbackReason); falling back to MediaStore Downloads",
                    e
                )
                val localizedCtx = LocaleHelper.localizedContext(context)
                _safFallbackWarnings.tryEmit(
                    localizedCtx.getString(R.string.settings_saf_fallback_warning)
                )
            }
        }

        val mediaStoreResult = exportViaMediaStoreInternal(
            context = context,
            tempFile = tempFile,
            fileName = fileName,
            mimeType = resolvedMimeType,
            relativePath = plan.mediaStoreRelativePath,
            category = plan.category.folderName,
            targetSubdir = plan.targetSubdir
        )
        if (safFallbackReason != null) {
            mediaStoreResult.copy(
                usedSafFallback = true,
                safFallbackReason = safFallbackReason
            )
        } else {
            mediaStoreResult
        }
    }

    fun resolveCategorySubfolder(fileName: String, mimeType: String?): String =
        FileCategoryMapper.resolveCategory(fileName, mimeType).folderName

    private suspend fun exportViaSaf(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String,
        plan: ExportDestinationPlan
    ): ExportedFileInfo {
        val treeUriString = plan.safTreeUri
            ?: throw SafUnavailableException("Missing custom SAF tree URI")
        val treeUri = runCatching { treeUriString.toUri() }.getOrNull()
            ?: throw SafUnavailableException("Invalid SAF tree URI: $treeUriString")

        val rootDir = safTreeResolver(context, treeUri)
            ?: throw SafUnavailableException("Custom folder is inaccessible or permission was revoked")
        if (!rootDir.exists() || !rootDir.isDirectory || !rootDir.canWrite()) {
            throw SafUnavailableException("Custom folder does not exist or is not writable")
        }

        val effectiveSegments = plan.safSubfolderSegments
            .ifEmpty { listOfNotNull(plan.safSubfolderName?.takeIf { it.isNotBlank() }) }
            .flatMap { it.split('/').map(String::trim).filter(String::isNotEmpty) }

        val targetDir = if (effectiveSegments.isNotEmpty()) {
            findOrCreateSubfolderPath(rootDir, effectiveSegments)
                ?: throw SafUnavailableException(
                    "Could not access or create subfolder '${effectiveSegments.joinToString("/")}'"
                )
        } else {
            rootDir
        }

        val existingNames = runCatching {
            targetDir.listFiles().mapNotNull { it.name }
        }.getOrElse { emptyList() }
        val uniqueFileName = resolveUniqueFileName(fileName, existingNames)

        // RawDocumentFile (file:// in unit tests) unconditionally appends a MIME-derived extension.
        // Passing an empty MIME type suppresses that extra suffix; real SAF content:// uses resolvedMimeType.
        val createMimeType = if (
            targetDir.uri.scheme.equals("file", ignoreCase = true) &&
            uniqueFileName.substringAfterLast('.', "").isNotEmpty()
        ) {
            ""
        } else {
            mimeType
        }

        val createdDoc = targetDir.createFile(createMimeType, uniqueFileName)
            ?: throw SafUnavailableException("Could not create document '$uniqueFileName' in custom folder")

        try {
            val rawOutStream = try {
                context.contentResolver.openOutputStream(createdDoc.uri, "w")
            } catch (fnf: FileNotFoundException) {
                throw SafUnavailableException("Unable to open SAF output stream: ${fnf.message}", fnf)
            }
            val outputStream = rawOutStream
                ?: throw SafUnavailableException("ContentResolver returned null stream for SAF document")

            copyTempFileToStreamHighSpeed(tempFile, outputStream)

            val actualName = createdDoc.name?.takeIf { it.isNotBlank() } ?: uniqueFileName
            val folderLabel = plan.safFolderLabel?.takeIf { it.isNotBlank() }
                ?: extractSafFolderLabel(treeUriString, rootDir.name)
            val displaySubfolder = effectiveSegments.joinToString("/").takeIf { it.isNotEmpty() }
            val displayPath = buildSafDisplayPath(folderLabel, displaySubfolder)

            if (tempFile.exists()) {
                tempFile.delete()
            }

            return ExportedFileInfo(
                uriString = createdDoc.uri.toString(),
                actualFileName = actualName,
                actualRelativePath = displayPath,
                category = plan.category.folderName,
                targetSubdir = plan.targetSubdir
            )
        } catch (ce: CancellationException) {
            runCatching { createdDoc.delete() }
            throw ce
        } catch (se: SecurityException) {
            runCatching { createdDoc.delete() }
            throw se
        } catch (sue: SafUnavailableException) {
            runCatching { createdDoc.delete() }
            throw sue
        } catch (e: Throwable) {
            runCatching { createdDoc.delete() }
            StorageSpaceGuard.rethrowIfNoSpace(context, e)
            throw e
        }
    }

    private fun findOrCreateSubfolderPath(
        root: DocumentFile,
        segments: List<String>
    ): DocumentFile? {
        var current: DocumentFile = root
        for (rawSegment in segments) {
            val safeSegment = AutoOrganizeFolderHelper.sanitizeFolderName(rawSegment, fallback = "")
                .takeIf { it.isNotEmpty() }
                ?: continue
            current = findOrCreateSubfolder(current, safeSegment) ?: return null
        }
        return current
    }

    private fun findOrCreateSubfolder(parent: DocumentFile, subfolderName: String): DocumentFile? {
        val exact = parent.findFile(subfolderName)
        if (exact != null && exact.isDirectory) {
            return exact
        }
        val caseInsensitiveMatch = runCatching {
            parent.listFiles().firstOrNull { child ->
                child.isDirectory && child.name.equals(subfolderName, ignoreCase = true)
            }
        }.getOrNull()
        if (caseInsensitiveMatch != null) {
            return caseInsensitiveMatch
        }
        return parent.createDirectory(subfolderName)
    }

    private suspend fun exportViaMediaStoreInternal(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String,
        relativePath: String,
        category: String,
        targetSubdir: String
    ): ExportedFileInfo {
        mediaStoreExporterOverride?.let { override ->
            return override(context, tempFile, fileName, mimeType, relativePath, category, targetSubdir)
        }
        // Pre-check available space on public Downloads storage before copying so tempFile stays intact on failure
        val publicCheckDir = resolvePublicDownloadsVolumeDir(context)
        StorageSpaceGuard.ensureSufficientSpace(context, publicCheckDir, tempFile.length())
        return exportViaMediaStore(
            context = context,
            tempFile = tempFile,
            fileName = fileName,
            mimeType = mimeType,
            relativePath = relativePath,
            category = category,
            targetSubdir = targetSubdir
        )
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

    private suspend fun exportViaMediaStore(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String,
        relativePath: String,
        category: String,
        targetSubdir: String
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
            val outputStream = resolver.openOutputStream(itemUri)
                ?: throw IOException(localizedCtx.getString(R.string.error_mediastore_open_stream_failed))
            copyTempFileToStreamHighSpeed(
                tempFile = tempFile,
                outputStream = outputStream,
                onChunkCopied = onMediaStoreChunkCopied?.let { cb -> { cb(itemUri) } }
            )

            val completeValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(itemUri, completeValues, null, null)

            // Query actual DISPLAY_NAME (e.g. "file (1).zip") and RELATIVE_PATH assigned by MediaStore
            val queried = queryMediaStoreDisplayMetadata(context, itemUri)
            val actualName = queried?.first?.takeIf { it.isNotBlank() } ?: fileName
            val rawActualRelPath = queried?.second?.takeIf { it.isNotBlank() } ?: relativePath
            val actualRelPath = formatDisplayRelativePath(rawActualRelPath)
            val actualSubdir = FileCategoryMapper.sanitizeTargetSubdir(rawActualRelPath)
                .ifBlank { targetSubdir }

            if (tempFile.exists()) {
                tempFile.delete()
            }
            return ExportedFileInfo(
                uriString = itemUri.toString(),
                actualFileName = actualName,
                actualRelativePath = actualRelPath,
                category = category,
                targetSubdir = actualSubdir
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

    /**
     * Bulk-copies [tempFile] into [outputStream] using a **4 MB (`4 * 1024 * 1024`) buffer**
     * (bounded down to 64 KB for tiny files) so MediaStore/SAF exports over Android's FUSE
     * filesystem execute in ~140 large sequential `write()` syscalls instead of thousands of
     * tiny writes, while checking coroutine cancellation on every chunk.
     */
    private suspend fun copyTempFileToStreamHighSpeed(
        tempFile: File,
        outputStream: OutputStream,
        onChunkCopied: (() -> Unit)? = null
    ) {
        outputStream.use { out ->
            FileInputStream(tempFile).use { input ->
                val fileSize = tempFile.length()
                if (fileSize <= 0L) {
                    out.flush()
                    return
                }

                val bufferBytes = fileSize
                    .coerceIn(MIN_COPY_BUFFER_SIZE.toLong(), HIGH_SPEED_COPY_BUFFER_SIZE.toLong())
                    .toInt()
                val buffer = ByteArray(bufferBytes)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val bytesRead = input.read(buffer)
                    if (bytesRead == -1) break
                    out.write(buffer, 0, bytesRead)
                    onChunkCopied?.invoke()
                }
                out.flush()
            }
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
            when (extension) {
                "vtt", "webvtt" -> return "text/vtt"
                "srt" -> return "application/x-subrip"
                "mpd" -> return "application/dash+xml"
            }
            val guessed = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            if (!guessed.isNullOrBlank()) return guessed
        }
        return "application/octet-stream"
    }

    private class SafUnavailableException(
        message: String,
        cause: Throwable? = null
    ) : IOException(message, cause)

    companion object {
        private const val TAG = "SDM_EXPORTER"
        private const val TEMP_DIR_NAME = "temp_downloads"
        private const val MIN_COPY_BUFFER_SIZE = 64 * 1024
        internal const val HIGH_SPEED_COPY_BUFFER_SIZE = 4 * 1024 * 1024
        const val APP_FOLDER_NAME = FileCategoryMapper.APP_SUBFOLDER

        const val CATEGORY_VIDEO = "Video"
        const val CATEGORY_AUDIO = "Audio"
        const val CATEGORY_DOCUMENT = "Documents"
        const val CATEGORY_ARCHIVE = "Archives"
        const val CATEGORY_APK = "APKs"
        const val CATEGORY_IMAGE = "Images"
        const val CATEGORY_OTHER = "Others"

        fun resolveSafSubfolderName(
            fileName: String,
            mimeType: String?,
            autoCategorize: Boolean,
            targetSubdir: String? = null
        ): String? {
            val sanitized = FileCategoryMapper.sanitizeTargetSubdir(targetSubdir)
            if (sanitized == FileCategoryMapper.EXPLICIT_ROOT_MARKER) {
                return null
            }
            if (sanitized.isNotEmpty()) {
                val explicitCategory = FileCategoryMapper.extractCategoryFromSubdir(sanitized)
                return explicitCategory?.folderName ?: sanitized.substringAfterLast('/')
            }
            if (!autoCategorize) {
                return null
            }
            return FileCategoryMapper.resolveCategory(fileName, mimeType).folderName
        }

        fun resolveDestinationPlan(
            fileName: String,
            mimeType: String?,
            autoCategorize: Boolean,
            targetSubdir: String? = null,
            customTreeUri: String? = null,
            customFolderLabel: String? = null,
            autoOrganizeByFileType: Boolean = false,
            autoOrganizeByGroup: Boolean = false,
            groupTitle: String? = null
        ): ExportDestinationPlan {
            val sanitizedExplicit = FileCategoryMapper.sanitizeTargetSubdir(targetSubdir)
            val autoOrganizeSegments = if (sanitizedExplicit.isEmpty()) {
                AutoOrganizeFolderHelper.resolveSubfolderSegments(
                    fileName = fileName,
                    mimeType = mimeType,
                    organizeByFileType = autoOrganizeByFileType,
                    organizeByGroup = autoOrganizeByGroup,
                    groupTitle = groupTitle
                )
            } else {
                emptyList()
            }

            val mediaStoreRelativePath = if (autoOrganizeSegments.isNotEmpty()) {
                "${FileCategoryMapper.ROOT_DOWNLOADS_DIR}/$APP_FOLDER_NAME/${autoOrganizeSegments.joinToString("/")}"
            } else {
                FileCategoryMapper.resolveRelativePath(
                    fileName = fileName,
                    mimeType = mimeType,
                    autoCategorizeEnabled = autoCategorize,
                    targetSubdir = targetSubdir
                )
            }
            val sanitizedSubdir = if (autoOrganizeSegments.isNotEmpty()) {
                autoOrganizeSegments.joinToString("/")
            } else {
                FileCategoryMapper.sanitizeTargetSubdir(mediaStoreRelativePath)
            }
            val resolvedCategory = FileCategoryMapper.extractCategoryFromSubdir(sanitizedSubdir)
                ?: FileCategoryMapper.resolveCategory(fileName, mimeType)

            val cleanTreeUri = customTreeUri?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanTreeUri != null) {
                val safSegments = if (autoOrganizeSegments.isNotEmpty()) {
                    autoOrganizeSegments
                } else {
                    listOfNotNull(
                        resolveSafSubfolderName(
                            fileName = fileName,
                            mimeType = mimeType,
                            autoCategorize = autoCategorize,
                            targetSubdir = targetSubdir
                        )
                    )
                }
                val safSubfolder = safSegments.joinToString("/").takeIf { it.isNotEmpty() }
                val cleanLabel = customFolderLabel?.trim()?.takeIf { it.isNotEmpty() }
                    ?: extractSafFolderLabel(cleanTreeUri)
                return ExportDestinationPlan(
                    routeType = ExportRouteType.SAF,
                    safTreeUri = cleanTreeUri,
                    safFolderLabel = cleanLabel,
                    safSubfolderName = safSubfolder,
                    mediaStoreRelativePath = mediaStoreRelativePath,
                    category = resolvedCategory,
                    targetSubdir = sanitizedSubdir,
                    safSubfolderSegments = safSegments
                )
            }

            return ExportDestinationPlan(
                routeType = ExportRouteType.MEDIA_STORE,
                safTreeUri = null,
                safFolderLabel = null,
                safSubfolderName = null,
                mediaStoreRelativePath = mediaStoreRelativePath,
                category = resolvedCategory,
                targetSubdir = sanitizedSubdir,
                safSubfolderSegments = emptyList()
            )
        }

        /**
         * Resolves filename collisions in SAF directories using MediaStore-style numbering:
         * `file.ext`, `file (1).ext`, `file (2).ext`, etc. (case-insensitive).
         */
        fun resolveUniqueFileName(
            desiredFileName: String,
            existingNames: Collection<String>
        ): String {
            val cleanDesired = desiredFileName.trim().ifEmpty { "download" }
            val existingLower = existingNames
                .mapNotNull { it.trim().takeIf(String::isNotEmpty)?.lowercase(Locale.US) }
                .toHashSet()

            if (cleanDesired.lowercase(Locale.US) !in existingLower) {
                return cleanDesired
            }

            val dotIndex = cleanDesired.lastIndexOf('.')
            val baseName: String
            val extensionWithDot: String
            if (dotIndex > 0 && dotIndex < cleanDesired.lastIndex) {
                baseName = cleanDesired.substring(0, dotIndex)
                extensionWithDot = cleanDesired.substring(dotIndex)
            } else {
                baseName = cleanDesired
                extensionWithDot = ""
            }

            var counter = 1
            while (true) {
                val candidate = "$baseName ($counter)$extensionWithDot"
                if (candidate.lowercase(Locale.US) !in existingLower) {
                    return candidate
                }
                counter++
            }
        }

        /**
         * Derives a clean human-readable folder path label from a SAF tree URI and optional
         * DocumentFile display name (e.g. `Download/MyMovies` or `1234-5678/SDM`).
         */
        fun extractSafFolderLabel(
            treeUriString: String?,
            documentDisplayName: String? = null
        ): String {
            val raw = treeUriString?.trim().orEmpty()
            val cleanDocName = documentDisplayName?.trim()?.takeIf { it.isNotEmpty() }
            if (raw.isEmpty()) return cleanDocName ?: "Custom Folder"

            val decoded = runCatching { Uri.decode(raw) }.getOrDefault(raw)
            val treeSegment = decoded.substringAfter("/tree/", missingDelimiterValue = "")
                .substringBefore("/document/")
                .trim('/')

            if (treeSegment.contains(':')) {
                val volume = treeSegment.substringBefore(':').trim()
                val relPath = treeSegment.substringAfter(':').replace('\\', '/').trim('/')
                return when {
                    volume.equals("primary", ignoreCase = true) ->
                        relPath.ifEmpty { cleanDocName ?: "Internal Storage" }
                    volume.equals("home", ignoreCase = true) ->
                        if (relPath.isEmpty()) "Documents" else "Documents/$relPath"
                    volume.isNotEmpty() ->
                        if (relPath.isEmpty()) {
                            cleanDocName ?: "SD Card ($volume)"
                        } else {
                            "$volume/$relPath"
                        }
                    else -> relPath.ifEmpty { cleanDocName ?: "Custom Folder" }
                }
            }

            if (cleanDocName != null) return cleanDocName

            val lastSegment = decoded.substringAfterLast('/').trim()
            return lastSegment.ifEmpty { "Custom Folder" }
        }

        fun buildSafDisplayPath(folderLabel: String, subfolderName: String?): String {
            val cleanBase = folderLabel
                .trim()
                .replace('\\', '/')
                .trim('/')
                .ifEmpty { "Custom Folder" }
            val cleanSub = subfolderName
                ?.trim()
                ?.replace('\\', '/')
                ?.trim('/')
                ?.takeIf { it.isNotEmpty() }
            return if (cleanSub != null) "$cleanBase/$cleanSub" else cleanBase
        }

        internal fun resolveAccessibleSafTree(context: Context, treeUri: Uri): DocumentFile? {
            if (treeUri.scheme.equals("content", ignoreCase = true)) {
                val hasGrant = runCatching {
                    context.contentResolver.persistedUriPermissions.any { perm ->
                        perm.uri == treeUri && perm.isReadPermission && perm.isWritePermission
                    }
                }.getOrDefault(false)
                if (!hasGrant) {
                    return null
                }
            }
            return runCatching { DocumentFile.fromTreeUri(context, treeUri) }
                .getOrNull()
                ?.takeIf { it.exists() && it.isDirectory && it.canWrite() }
        }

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

        /**
         * Safely deletes an exported file from public storage (MediaStore, SAF, or file:// URI).
         * Returns true if the file was deleted, or false if missing/inaccessible/protected.
         */
        fun deleteExportedFile(context: Context, exportedUriString: String?): Boolean {
            val cleanUri = exportedUriString?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val uri = runCatching { cleanUri.toUri() }.getOrNull() ?: return false

            if (uri.scheme.equals("file", ignoreCase = true)) {
                val path = uri.path?.takeIf { it.isNotBlank() } ?: return false
                return runCatching {
                    val target = File(path)
                    target.exists() && target.delete()
                }.getOrDefault(false)
            }

            if (uri.scheme.equals("content", ignoreCase = true)) {
                val contentDeleted = runCatching {
                    context.contentResolver.delete(uri, null, null) > 0
                }.getOrDefault(false)
                if (contentDeleted) return true

                return runCatching {
                    val doc = DocumentFile.fromSingleUri(context, uri)
                    doc != null && doc.exists() && doc.delete()
                }.getOrDefault(false)
            }

            return false
        }

        /**
         * Checks whether an exported file URI currently points to an existing, readable file.
         */
        fun isExportedFileReadable(context: Context, exportedUriString: String?): Boolean {
            val cleanUri = exportedUriString?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val uri = runCatching { cleanUri.toUri() }.getOrNull() ?: return false

            if (uri.scheme.equals("file", ignoreCase = true)) {
                val path = uri.path?.takeIf { it.isNotBlank() } ?: return false
                return runCatching {
                    val target = File(path)
                    target.exists() && target.isFile && target.canRead()
                }.getOrDefault(false)
            }

            if (uri.scheme.equals("content", ignoreCase = true)) {
                return runCatching {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                }.getOrDefault(false)
            }

            return false
        }
    }
}
