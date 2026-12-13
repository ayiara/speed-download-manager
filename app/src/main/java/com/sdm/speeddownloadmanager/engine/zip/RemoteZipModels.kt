package com.sdm.speeddownloadmanager.engine.zip

import java.io.IOException

enum class ZipPeekError {
    HTML_RESPONSE,
    NOT_A_ZIP_ARCHIVE,
    RANGE_NOT_SUPPORTED,
    FILE_TOO_SMALL,
    EOCD_NOT_FOUND,
    INVALID_CENTRAL_DIRECTORY,
    CENTRAL_DIRECTORY_TOO_LARGE,
    HTTP_ERROR,
    NETWORK_ERROR,
    UNKNOWN
}

class ZipPeekException(
    val error: ZipPeekError,
    val httpCode: Int? = null,
    detail: String? = null,
    cause: Throwable? = null
) : IOException(detail ?: error.name, cause)

data class RemoteZipEntry(
    val entryName: String,
    val fileName: String,
    val compressedSize: Long,
    val uncompressedSize: Long,
    val compressionMethod: Int,
    val crc32: Long,
    val localHeaderOffset: Long,
    val isDirectory: Boolean,
    val isEncrypted: Boolean = false
) {
    val isSupportedMethod: Boolean
        get() = !isEncrypted && (compressionMethod == METHOD_STORED || compressionMethod == METHOD_DEFLATED)

    companion object {
        const val METHOD_STORED = 0
        const val METHOD_DEFLATED = 8
    }
}

data class RemoteZipArchive(
    val url: String,
    val totalArchiveBytes: Long,
    val entries: List<RemoteZipEntry>,
    val cookie: String? = null,
    val referer: String? = null,
    val userAgent: String? = null,
    val sourcePageUrl: String? = null
) {
    val fileEntries: List<RemoteZipEntry>
        get() = entries.filterNot { it.isDirectory }
}
