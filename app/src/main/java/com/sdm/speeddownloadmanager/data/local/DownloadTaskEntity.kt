package com.sdm.speeddownloadmanager.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.sdm.speeddownloadmanager.engine.DownloadPriority
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType

@Entity(
    tableName = "download_tasks",
    indices = [Index(value = ["groupId"])]
)
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val url: String,
    val fileName: String,
    val mimeType: String = "application/octet-stream",
    val tempFilePath: String = "",
    val exportedUri: String? = null,
    val exportedRelativePath: String? = null,
    val category: String = "",
    val targetSubdir: String = "",
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val threadCount: Int = 4,
    val supportsRange: Boolean = false,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val errorMessage: String? = null,
    val cookie: String? = null,
    val referer: String? = null,
    val userAgent: String? = null,
    val customHeadersJson: String = "",
    val downloadType: DownloadType = DownloadType.DIRECT,
    val totalSegments: Int = 0,
    val completedSegments: Int = 0,
    val audioPlaylistUrl: String? = null,
    val sourcePageUrl: String? = null,
    val trimStartSec: Double? = null,
    val trimEndSec: Double? = null,
    val remoteZipEntryName: String? = null,
    val remoteZipLocalHeaderOffset: Long? = null,
    val remoteZipCompressedSize: Long? = null,
    val remoteZipUncompressedSize: Long? = null,
    val remoteZipMethod: Int? = null,
    val remoteZipCrc32: Long? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val groupId: String? = null,
    val groupTitle: String? = null,
    val queueOrder: Int = 0,
    val priority: Int = DownloadPriority.NORMAL,
    val speedLimitKbps: Int = 0,
    val scheduledAt: Long? = null,
    val scheduleEndAt: Long? = null,
    val scheduleConstraints: Int = 0,
    val expectedChecksum: String? = null,
    val checksumStatus: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
