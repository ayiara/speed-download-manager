package com.sdm.speeddownloadmanager.util

import java.util.Locale

/**
 * Target subfolder categories for the v1.4.0 **Auto-Organize by file type** setting.
 *
 * Kept distinct from legacy [FileCategory] enum folder names so existing tests and
 * legacy auto-categorization paths remain 100% backwards-compatible.
 */
enum class AutoOrganizeCategory(val folderName: String) {
    VIDEOS("Videos"),
    PHOTOS("Photos"),
    AUDIO("Audio"),
    DOCUMENTS("Documents"),
    ARCHIVES("Archives"),
    OTHERS("Others")
}

/**
 * Resolves and sanitizes subfolder segments for **Auto-Organize Files** on both
 * Android `MediaStore` (`RELATIVE_PATH`) and custom SAF (`DocumentFile`) storage.
 */
object AutoOrganizeFolderHelper {

    const val DEFAULT_GROUP_FOLDER = "Downloads Group"
    const val MAX_FOLDER_NAME_LENGTH = 50

    private val RESERVED_DEVICE_NAMES = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    )

    private val ILLEGAL_FS_CHARS = Regex("""[\\/:*?"<>|\u0000]""")
    private val MULTI_WHITESPACE = Regex("""\s+""")
    private val TRAVERSAL_DOTS = Regex("""\.{2,}""")

    /**
     * Maps a download's filename and MIME type to its Auto-Organize category subfolder:
     * `Videos`, `Photos`, `Audio`, `Documents`, `Archives`, or `Others`.
     */
    fun resolveCategory(fileName: String, mimeType: String?): AutoOrganizeCategory {
        return resolveCategory(FileCategoryMapper.resolveCategory(fileName, mimeType))
    }

    /**
     * Maps a legacy [FileCategory] to its v1.4.0 Auto-Organize subfolder category.
     */
    fun resolveCategory(category: FileCategory): AutoOrganizeCategory {
        return when (category) {
            FileCategory.VIDEO -> AutoOrganizeCategory.VIDEOS
            FileCategory.IMAGES -> AutoOrganizeCategory.PHOTOS
            FileCategory.AUDIO -> AutoOrganizeCategory.AUDIO
            FileCategory.DOCUMENTS -> AutoOrganizeCategory.DOCUMENTS
            FileCategory.ARCHIVES -> AutoOrganizeCategory.ARCHIVES
            FileCategory.APKS, FileCategory.OTHERS -> AutoOrganizeCategory.OTHERS
        }
    }

    /**
     * Strictly sanitizes a raw group title or folder name so it is safe on Android
     * MediaStore (`RELATIVE_PATH`), FAT32/exFAT SD cards, and SAF `DocumentFile`:
     * - Strips ISO control characters, bidirectional override marks, and zero-width marks.
     * - Blocks path traversal (`..`, `/`, `\`) and illegal filesystem characters (`:*?"<>|`).
     * - Prevents hidden/trailing-dot names (`.foo`, `foo.`) and reserved DOS device names (`CON`, `NUL`, etc.).
     * - Truncates safely to [MAX_FOLDER_NAME_LENGTH] without splitting UTF-16 surrogate pairs (emojis).
     * - Falls back to [fallback] if the sanitized result is empty.
     */
    fun sanitizeFolderName(
        rawName: String?,
        fallback: String = DEFAULT_GROUP_FOLDER
    ): String {
        val cleanFallback = fallback.trim().ifEmpty { DEFAULT_GROUP_FOLDER }
        if (rawName.isNullOrBlank()) return cleanFallback

        val strippedControl = buildString(rawName.length) {
            for (ch in rawName) {
                val isHiddenFormat = ch.isISOControl() ||
                    ch in '\u200B'..'\u200F' ||
                    ch in '\u202A'..'\u202E' ||
                    ch in '\u2066'..'\u2069' ||
                    ch == '\uFEFF'
                if (!isHiddenFormat) {
                    append(ch)
                }
            }
        }

        val cleaned = strippedControl
            .replace(ILLEGAL_FS_CHARS, " ")
            .replace(TRAVERSAL_DOTS, " ")
            .replace(MULTI_WHITESPACE, " ")
            .trim { it.isWhitespace() || it == '.' || it == '_' || it == '-' }

        if (cleaned.isEmpty()) return cleanFallback

        val truncated = truncateUtf16Safely(cleaned, MAX_FOLDER_NAME_LENGTH)
            .trim { it.isWhitespace() || it == '.' }
        if (truncated.isEmpty()) return cleanFallback

        val upperBase = truncated.substringBefore('.').uppercase(Locale.US)
        if (upperBase in RESERVED_DEVICE_NAMES) {
            return truncateUtf16Safely("_$truncated", MAX_FOLDER_NAME_LENGTH)
        }

        return truncated
    }

    /**
     * Resolves ordered subfolder segments (0, 1, or 2 levels) based on the user's
     * **Auto-Organize Files** preferences:
     * - `organizeByFileType` only -> `["Videos"]`
     * - `organizeByGroup` only (when [groupTitle] is non-blank) -> `["My Playlist"]`
     * - Both enabled (when [groupTitle] is non-blank) -> `["Videos", "My Playlist"]`
     * - Neither applies -> `emptyList()`
     */
    fun resolveSubfolderSegments(
        fileName: String,
        mimeType: String?,
        organizeByFileType: Boolean,
        organizeByGroup: Boolean,
        groupTitle: String?
    ): List<String> {
        val segments = mutableListOf<String>()
        if (organizeByFileType) {
            segments += resolveCategory(fileName, mimeType).folderName
        }
        if (organizeByGroup && !groupTitle.isNullOrBlank()) {
            segments += sanitizeFolderName(groupTitle)
        }
        return segments
    }

    private fun truncateUtf16Safely(input: String, maxChars: Int): String {
        if (input.length <= maxChars) return input
        var cut = maxChars
        if (cut > 0 && Character.isHighSurrogate(input[cut - 1])) {
            cut--
        }
        return input.substring(0, cut.coerceAtLeast(0))
    }
}
