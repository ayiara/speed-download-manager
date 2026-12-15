package com.sdm.speeddownloadmanager.util

import java.util.Locale

/**
 * Clean subfolder categories under `Download/SpeedDownloadManager/`.
 */
enum class FileCategory(val folderName: String) {
    VIDEO("Video"),
    AUDIO("Audio"),
    DOCUMENTS("Documents"),
    ARCHIVES("Archives"),
    APKS("APKs"),
    IMAGES("Images"),
    OTHERS("Others");

    companion object {
        fun fromFolderName(name: String?): FileCategory? {
            val normalized = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.folderName.equals(normalized, ignoreCase = true) }
        }
    }
}

/**
 * Pure Kotlin mapper from file extensions and MIME types to categorized destination folders
 * under `Download/SpeedDownloadManager/<Category>`.
 */
object FileCategoryMapper {

    const val ROOT_DOWNLOADS_DIR = "Download"
    const val APP_SUBFOLDER = "SpeedDownloadManager"
    const val EXPLICIT_ROOT_MARKER = "."

    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "webm", "mov", "avi", "ts", "m4v", "flv", "3gp", "wmv", "m3u8", "mpd"
    )
    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "m4a", "flac", "wav", "ogg", "aac", "opus", "wma", "amr", "mid", "midi"
    )
    private val DOCUMENT_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv",
        "epub", "md", "rtf", "odt", "ods", "odp", "json", "xml", "vtt", "srt"
    )
    private val ARCHIVE_EXTENSIONS = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "iso", "cab"
    )
    private val APK_EXTENSIONS = setOf(
        "apk", "xapk", "apkm", "apks", "aab"
    )
    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "heic", "heif",
        "ico", "avif", "tiff", "tif"
    )

    private val ALL_KNOWN_EXTENSIONS = VIDEO_EXTENSIONS +
        AUDIO_EXTENSIONS +
        DOCUMENT_EXTENSIONS +
        ARCHIVE_EXTENSIONS +
        APK_EXTENSIONS +
        IMAGE_EXTENSIONS

    /**
     * Resolves the [FileCategory] from [fileName] extension (case-insensitive) first,
     * falling back to [mimeType] if the extension is missing or unrecognized.
     */
    fun resolveCategory(fileName: String?, mimeType: String? = null): FileCategory {
        val extension = extractExtension(fileName)
        if (extension.isNotEmpty()) {
            when (extension) {
                in VIDEO_EXTENSIONS -> return FileCategory.VIDEO
                in AUDIO_EXTENSIONS -> return FileCategory.AUDIO
                in DOCUMENT_EXTENSIONS -> return FileCategory.DOCUMENTS
                in ARCHIVE_EXTENSIONS -> return FileCategory.ARCHIVES
                in APK_EXTENSIONS -> return FileCategory.APKS
                in IMAGE_EXTENSIONS -> return FileCategory.IMAGES
            }
        }

        val normalizedMime = mimeType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.US)
            .orEmpty()

        return when {
            normalizedMime.startsWith("video/") -> FileCategory.VIDEO
            normalizedMime.startsWith("audio/") -> FileCategory.AUDIO
            normalizedMime.startsWith("image/") -> FileCategory.IMAGES
            normalizedMime == "application/vnd.android.package-archive" -> FileCategory.APKS
            normalizedMime == "application/pdf" ||
                normalizedMime.startsWith("text/") ||
                normalizedMime.contains("word") ||
                normalizedMime.contains("excel") ||
                normalizedMime.contains("powerpoint") ||
                normalizedMime.contains("spreadsheet") ||
                normalizedMime.contains("presentation") ||
                normalizedMime.contains("document") ||
                normalizedMime.contains("epub") ||
                normalizedMime.contains("rtf") -> FileCategory.DOCUMENTS
            normalizedMime.contains("zip") ||
                normalizedMime.contains("rar") ||
                normalizedMime.contains("7z") ||
                normalizedMime.contains("tar") ||
                normalizedMime.contains("gzip") ||
                normalizedMime.contains("compressed") ||
                normalizedMime.contains("archive") -> FileCategory.ARCHIVES
            else -> FileCategory.OTHERS
        }
    }

    /**
     * Resolves the [FileCategory] from a user-provided [customFileName] or [url],
     * falling back to [mimeType].
     */
    fun resolveCategoryFromUrl(
        url: String?,
        customFileName: String? = null,
        mimeType: String? = null
    ): FileCategory {
        val nameCandidate = customFileName?.trim()?.takeIf { it.isNotEmpty() }
        if (nameCandidate != null && extractExtension(nameCandidate).isNotEmpty()) {
            val fromName = resolveCategory(nameCandidate, null)
            if (fromName != FileCategory.OTHERS) return fromName
        }

        val urlFileName = extractFileNameFromUrl(url)
        if (urlFileName != null && extractExtension(urlFileName).isNotEmpty()) {
            val fromUrl = resolveCategory(urlFileName, null)
            if (fromUrl != FileCategory.OTHERS) return fromUrl
        }

        return resolveCategory(nameCandidate ?: urlFileName, mimeType)
    }

    /**
     * Returns `true` when [fileNameOrUrl] ends with a recognized extension from any mapped category.
     */
    fun hasKnownExtension(fileNameOrUrl: String?): Boolean {
        val ext = extractExtension(fileNameOrUrl)
        return ext.isNotEmpty() && ext in ALL_KNOWN_EXTENSIONS
    }

    /**
     * Builds the clean subfolder relative to `Download/`, e.g. `SpeedDownloadManager/Video`.
     */
    fun buildTargetSubdir(category: FileCategory): String =
        "$APP_SUBFOLDER/${category.folderName}"

    /**
     * Builds the full MediaStore `RELATIVE_PATH` for a [category], respecting [autoCategorizeEnabled].
     */
    fun buildRelativePath(category: FileCategory, autoCategorizeEnabled: Boolean): String {
        return if (autoCategorizeEnabled) {
            "$ROOT_DOWNLOADS_DIR/${buildTargetSubdir(category)}"
        } else {
            ROOT_DOWNLOADS_DIR
        }
    }

    /**
     * Sanitizes a stored or custom target subdirectory relative to `Download/`.
     * Preserves [EXPLICIT_ROOT_MARKER] (`"."`) to represent an explicit user choice for root `Download/`.
     */
    fun sanitizeTargetSubdir(rawSubdir: String?): String {
        val trimmed = rawSubdir?.trim().orEmpty()
        if (trimmed == EXPLICIT_ROOT_MARKER) return EXPLICIT_ROOT_MARKER
        val normalized = trimmed
            .replace('\\', '/')
            .trim('/')
        if (normalized.isEmpty()) return ""

        val withoutRoot = when {
            normalized.equals("Download", ignoreCase = true) ||
                normalized.equals("Downloads", ignoreCase = true) -> ""
            normalized.startsWith("Download/", ignoreCase = true) ->
                normalized.substring("Download/".length)
            normalized.startsWith("Downloads/", ignoreCase = true) ->
                normalized.substring("Downloads/".length)
            else -> normalized
        }.trim('/')

        if (withoutRoot.isEmpty()) return ""
        val safeSegments = withoutRoot.split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        return safeSegments.joinToString("/")
    }

    /**
     * Resolves the final MediaStore `RELATIVE_PATH` (`Download` or `Download/<targetSubdir>`).
     *
     * - If [targetSubdir] is [EXPLICIT_ROOT_MARKER] (`"."`), forces root `Download`.
     * - If [targetSubdir] is non-blank (e.g. `SpeedDownloadManager/Video`), honors it directly.
     * - Otherwise, if [autoCategorizeEnabled] is `true`, routes to `Download/SpeedDownloadManager/<Category>`.
     * - Otherwise routes to root `Download`.
     */
    fun resolveRelativePath(
        fileName: String?,
        mimeType: String?,
        autoCategorizeEnabled: Boolean,
        targetSubdir: String? = null
    ): String {
        val sanitized = sanitizeTargetSubdir(targetSubdir)
        if (sanitized == EXPLICIT_ROOT_MARKER) {
            return ROOT_DOWNLOADS_DIR
        }
        if (sanitized.isNotEmpty()) {
            return "$ROOT_DOWNLOADS_DIR/$sanitized"
        }
        val category = resolveCategory(fileName, mimeType)
        return buildRelativePath(category, autoCategorizeEnabled)
    }

    /**
     * Extracts the [FileCategory] from a target subdir like `SpeedDownloadManager/Video`,
     * or returns `null` if it does not match a known category folder.
     */
    fun extractCategoryFromSubdir(targetSubdir: String?): FileCategory? {
        val sanitized = sanitizeTargetSubdir(targetSubdir)
        if (sanitized.isEmpty() || sanitized == EXPLICIT_ROOT_MARKER) return null
        val lastSegment = sanitized.substringAfterLast('/')
        return FileCategory.fromFolderName(lastSegment)
    }

    internal fun extractExtension(fileNameOrUrl: String?): String {
        val raw = fileNameOrUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return ""
        val withoutQuery = raw.substringBefore('#').substringBefore('?')
        val lastSegment = withoutQuery.substringAfterLast('/')
        if (lastSegment.isEmpty() || !lastSegment.contains('.')) return ""
        val ext = lastSegment.substringAfterLast('.', "").lowercase(Locale.US)
        return ext.takeIf { it.isNotEmpty() && it.length <= 10 && it.all { ch -> ch.isLetterOrDigit() } }
            .orEmpty()
    }

    private fun extractFileNameFromUrl(url: String?): String? {
        val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val withoutQuery = raw.substringBefore('#').substringBefore('?')
        val withoutScheme = withoutQuery.substringAfter("://", withoutQuery)
        if (!withoutScheme.contains('/')) return null
        return withoutScheme.substringAfterLast('/').takeIf { it.isNotEmpty() }
    }
}
