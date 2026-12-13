package com.sdm.speeddownloadmanager.data.local

import androidx.room.TypeConverter
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType

class Converters {
    @TypeConverter
    fun fromDownloadStatus(status: DownloadStatus): String = status.name

    @TypeConverter
    fun toDownloadStatus(value: String): DownloadStatus =
        runCatching { DownloadStatus.valueOf(value) }.getOrDefault(DownloadStatus.FAILED)

    @TypeConverter
    fun fromDownloadType(type: DownloadType): String = type.name

    @TypeConverter
    fun toDownloadType(value: String): DownloadType =
        runCatching { DownloadType.valueOf(value) }.getOrDefault(DownloadType.DIRECT)
}
