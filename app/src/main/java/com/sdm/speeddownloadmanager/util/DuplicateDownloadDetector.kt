package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.engine.DownloadStatus

enum class DuplicateMatchReason {
    EXACT_URL,
    SAME_FILENAME
}

data class DuplicateDownloadMatch(
    val existingTask: DownloadTaskEntity,
    val reason: DuplicateMatchReason
)

/**
 * Pure helper detecting duplicate downloads before enqueueing and generating clean
 * non-colliding copy filenames (`file (1).ext`, `file (2).ext`, ...).
 */
object DuplicateDownloadDetector {

    fun findBestDuplicate(
        candidateUrl: String,
        candidateFileName: String?,
        existingTasks: List<DownloadTaskEntity>
    ): DuplicateDownloadMatch? {
        val cleanUrl = candidateUrl.trim()
        val cleanFile = candidateFileName?.trim().orEmpty()
        val nonCancelled = existingTasks.filter { it.status != DownloadStatus.CANCELLED }
        if (nonCancelled.isEmpty()) return null

        val urlMatch = nonCancelled.firstOrNull { it.url.trim() == cleanUrl }
        if (urlMatch != null) {
            return DuplicateDownloadMatch(urlMatch, DuplicateMatchReason.EXACT_URL)
        }

        if (cleanFile.isNotEmpty()) {
            val fileMatch = nonCancelled.firstOrNull {
                it.fileName.equals(cleanFile, ignoreCase = true)
            }
            if (fileMatch != null) {
                return DuplicateDownloadMatch(fileMatch, DuplicateMatchReason.SAME_FILENAME)
            }
        }
        return null
    }

    fun buildCopyFileName(
        originalFileName: String,
        existingFileNames: Collection<String>
    ): String {
        val clean = originalFileName.trim().ifEmpty { "download.bin" }
        val existingLower = existingFileNames.mapTo(HashSet()) { it.trim().lowercase() }
        val dotIdx = clean.lastIndexOf('.')
        val hasExtension = dotIdx > 0 && dotIdx < clean.length - 1
        val stem = if (hasExtension) clean.substring(0, dotIdx) else clean
        val ext = if (hasExtension) clean.substring(dotIdx) else ""

        // Strip trailing " (N)" suffix if user already downloaded a numbered copy
        val baseStem = stem.replace(Regex("""\s*\(\d+\)$"""), "").ifEmpty { stem }

        var counter = 1
        while (counter <= 9_999) {
            val candidate = "$baseStem ($counter)$ext"
            if (candidate.lowercase() !in existingLower) {
                return candidate
            }
            counter++
        }
        return "${baseStem}_${System.currentTimeMillis()}$ext"
    }
}
