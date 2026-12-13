package com.sdm.speeddownloadmanager.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "hls_segments",
    foreignKeys = [
        ForeignKey(
            entity = DownloadTaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["taskId"])]
)
data class HlsSegmentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val taskId: Long,
    val segmentIndex: Int,
    val segmentUrl: String,
    val durationSeconds: Double,
    val keyUri: String? = null,
    val ivHex: String? = null,
    val initSegmentUrl: String? = null,
    val localFilePath: String,
    val downloadedBytes: Long = 0L,
    val isCompleted: Boolean = false,
    val trackType: String = TRACK_TYPE_VIDEO,
    val byteRangeOffset: Long? = null,
    val byteRangeLength: Long? = null,
    val initByteRangeOffset: Long? = null,
    val initByteRangeLength: Long? = null
) {
    companion object {
        const val TRACK_TYPE_VIDEO = "VIDEO"
        const val TRACK_TYPE_AUDIO = "AUDIO"
    }
}
