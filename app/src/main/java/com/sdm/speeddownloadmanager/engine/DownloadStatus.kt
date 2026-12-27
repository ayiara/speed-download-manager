package com.sdm.speeddownloadmanager.engine

import androidx.compose.runtime.Immutable

enum class DownloadType {
    DIRECT,
    HLS,
    DASH,
    REMOTE_ZIP_ENTRY,
    PAIRED_STREAM
}

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    MERGING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isActive: Boolean
        get() = this == QUEUED || this == DOWNLOADING || this == MERGING

    val isResumable: Boolean
        get() = this == PAUSED || this == FAILED || this == CANCELLED

    val canRefreshUrl: Boolean
        get() = this == PAUSED || this == FAILED || this == CANCELLED
}

@Immutable
data class ThreadBlockProgress(
    val index: Int,
    val progress: Float,
    val isActive: Boolean = false,
    val isCompleted: Boolean = progress >= 0.999f
)

data class DownloadRuntimeMetrics(
    val speedBytesPerSec: Long = 0L,
    val peakSpeedBytesPerSec: Long = 0L,
    val etaSeconds: Long? = null,
    val activeThreads: Int = 0,
    val chunkProgresses: List<Float> = emptyList(),
    val threadBlocks: List<ThreadBlockProgress> = emptyList(),
    val speedHistoryBps: List<Long> = emptyList(),
    val mergeProgressPercent: Int? = null,
    val statusMessage: String? = null
)

data class ProbeResult(
    val totalBytes: Long,
    val supportsRange: Boolean,
    val suggestedFileName: String?,
    val mimeType: String?,
    val etag: String? = null,
    val lastModified: String? = null
)
