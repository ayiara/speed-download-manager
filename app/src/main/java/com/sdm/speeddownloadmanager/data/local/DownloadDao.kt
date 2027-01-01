package com.sdm.speeddownloadmanager.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Query("SELECT * FROM download_tasks ORDER BY createdAt DESC")
    fun observeAllTasks(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE id = :taskId LIMIT 1")
    fun observeTaskById(taskId: Long): Flow<DownloadTaskEntity?>

    @Query("SELECT * FROM download_tasks WHERE id = :taskId LIMIT 1")
    suspend fun getTaskById(taskId: Long): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE status IN (:statuses) ORDER BY priority DESC, queueOrder ASC, createdAt ASC, id ASC")
    suspend fun getTasksByStatuses(statuses: List<DownloadStatus>): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: DownloadTaskEntity): Long

    @Update
    suspend fun updateTask(task: DownloadTaskEntity)

    @Query(
        """
        UPDATE download_tasks
        SET fileName = :fileName,
            mimeType = :mimeType,
            tempFilePath = :tempFilePath,
            totalBytes = :totalBytes,
            supportsRange = :supportsRange,
            threadCount = :threadCount,
            etag = :etag,
            lastModified = :lastModified,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskMetadata(
        taskId: Long,
        fileName: String,
        mimeType: String,
        tempFilePath: String,
        totalBytes: Long,
        supportsRange: Boolean,
        threadCount: Int,
        etag: String? = null,
        lastModified: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET downloadedBytes = :downloadedBytes,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskProgress(
        taskId: Long,
        downloadedBytes: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET status = :status,
            errorMessage = :errorMessage,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskStatus(
        taskId: Long,
        status: DownloadStatus,
        errorMessage: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET url = :newUrl,
            etag = NULL,
            lastModified = NULL,
            errorMessage = NULL,
            status = :newStatus,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskUrl(
        taskId: Long,
        newUrl: String,
        newStatus: DownloadStatus,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET url = :newUrl,
            downloadedBytes = 0,
            totalBytes = -1,
            supportsRange = 0,
            etag = NULL,
            lastModified = NULL,
            tempFilePath = NULL,
            errorMessage = NULL,
            status = :newStatus,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun resetTaskForNewUrl(
        taskId: Long,
        newUrl: String,
        newStatus: DownloadStatus,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET url = :newUrl,
            cookie = :cookie,
            referer = :referer,
            userAgent = :userAgent,
            customHeadersJson = :customHeadersJson,
            etag = NULL,
            lastModified = NULL,
            errorMessage = NULL,
            status = :newStatus,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskUrlAndSession(
        taskId: Long,
        newUrl: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeadersJson: String,
        newStatus: DownloadStatus,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET status = :status,
            fileName = :fileName,
            downloadedBytes = :downloadedBytes,
            totalBytes = :totalBytes,
            exportedUri = :exportedUri,
            exportedRelativePath = :exportedRelativePath,
            category = :category,
            targetSubdir = :targetSubdir,
            tempFilePath = '',
            errorMessage = NULL,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun markTaskCompleted(
        taskId: Long,
        fileName: String,
        status: DownloadStatus = DownloadStatus.COMPLETED,
        downloadedBytes: Long,
        totalBytes: Long,
        exportedUri: String,
        exportedRelativePath: String? = null,
        category: String = "",
        targetSubdir: String = "",
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET status = :pausedStatus,
            updatedAt = :updatedAt
        WHERE status IN (:activeStatuses)
        """
    )
    suspend fun markInterruptedTasksPaused(
        activeStatuses: List<DownloadStatus> = listOf(
            DownloadStatus.DOWNLOADING,
            DownloadStatus.QUEUED,
            DownloadStatus.MERGING
        ),
        pausedStatus: DownloadStatus = DownloadStatus.PAUSED,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM download_tasks WHERE id = :taskId")
    suspend fun deleteTaskById(taskId: Long)

    @Query("DELETE FROM download_tasks WHERE status = :completedStatus")
    suspend fun deleteCompletedTasks(
        completedStatus: DownloadStatus = DownloadStatus.COMPLETED
    ): Int

    @Query("SELECT * FROM download_tasks ORDER BY createdAt ASC")
    suspend fun getAllTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE groupId = :groupId ORDER BY queueOrder ASC, createdAt ASC, id ASC")
    suspend fun getTasksByGroupId(groupId: String): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE groupId = :groupId ORDER BY queueOrder ASC, createdAt ASC, id ASC")
    fun observeTasksByGroupId(groupId: String): Flow<List<DownloadTaskEntity>>

    @Query(
        """
        UPDATE download_tasks
        SET status = :newStatus,
            errorMessage = :errorMessage,
            updatedAt = :updatedAt
        WHERE groupId = :groupId AND status IN (:targetStatuses)
        """
    )
    suspend fun updateGroupTasksStatus(
        groupId: String,
        targetStatuses: List<DownloadStatus>,
        newStatus: DownloadStatus,
        errorMessage: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query("DELETE FROM download_tasks WHERE groupId = :groupId")
    suspend fun deleteTasksByGroupId(groupId: String): Int

    @Query(
        """
        UPDATE download_tasks
        SET scheduledAt = :scheduledAt,
            scheduleEndAt = :scheduleEndAt,
            scheduleConstraints = :scheduleConstraints,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskSchedule(
        taskId: Long,
        scheduledAt: Long?,
        scheduleEndAt: Long?,
        scheduleConstraints: Int,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET scheduledAt = :scheduledAt,
            scheduleEndAt = :scheduleEndAt,
            scheduleConstraints = :scheduleConstraints,
            updatedAt = :updatedAt
        WHERE groupId = :groupId AND status != :completedStatus
        """
    )
    suspend fun updateGroupSchedule(
        groupId: String,
        scheduledAt: Long?,
        scheduleEndAt: Long?,
        scheduleConstraints: Int,
        completedStatus: DownloadStatus = DownloadStatus.COMPLETED,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query(
        """
        UPDATE download_tasks
        SET scheduledAt = NULL,
            scheduleEndAt = NULL,
            scheduleConstraints = 0,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun clearTaskSchedule(
        taskId: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET scheduledAt = NULL,
            scheduleEndAt = NULL,
            scheduleConstraints = 0,
            updatedAt = :updatedAt
        WHERE groupId = :groupId
        """
    )
    suspend fun clearGroupSchedule(
        groupId: String,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query(
        """
        SELECT * FROM download_tasks
        WHERE scheduledAt IS NOT NULL
          AND scheduledAt <= :nowMs
          AND status IN (:eligibleStatuses)
        ORDER BY scheduledAt ASC, queueOrder ASC, id ASC
        """
    )
    suspend fun getScheduledTasksDue(
        nowMs: Long,
        eligibleStatuses: List<DownloadStatus> = listOf(
            DownloadStatus.PAUSED,
            DownloadStatus.QUEUED,
            DownloadStatus.FAILED
        )
    ): List<DownloadTaskEntity>

    @Query(
        """
        SELECT * FROM download_tasks
        WHERE scheduleEndAt IS NOT NULL
          AND scheduleEndAt <= :nowMs
          AND status IN (:activeStatuses)
        ORDER BY scheduleEndAt ASC, id ASC
        """
    )
    suspend fun getActiveTasksWithExpiredWindow(
        nowMs: Long,
        activeStatuses: List<DownloadStatus> = listOf(
            DownloadStatus.DOWNLOADING,
            DownloadStatus.QUEUED,
            DownloadStatus.MERGING
        )
    ): List<DownloadTaskEntity>

    // Direct Chunks
    @Query("SELECT * FROM download_chunks WHERE taskId = :taskId ORDER BY chunkIndex ASC")
    suspend fun getChunksForTask(taskId: Long): List<DownloadChunkEntity>

    @Query("SELECT * FROM download_chunks WHERE taskId = :taskId ORDER BY chunkIndex ASC")
    fun observeChunksForTask(taskId: Long): Flow<List<DownloadChunkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<DownloadChunkEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSingleChunk(chunk: DownloadChunkEntity): Long

    @Query(
        """
        UPDATE download_chunks
        SET downloadedBytes = :downloadedBytes,
            isCompleted = :isCompleted
        WHERE id = :chunkId
        """
    )
    suspend fun updateChunkProgress(
        chunkId: Long,
        downloadedBytes: Long,
        isCompleted: Boolean
    )

    @Query(
        """
        UPDATE download_chunks
        SET endByte = :endByte,
            downloadedBytes = :downloadedBytes,
            isCompleted = :isCompleted
        WHERE id = :chunkId
        """
    )
    suspend fun updateChunkBounds(
        chunkId: Long,
        endByte: Long,
        downloadedBytes: Long,
        isCompleted: Boolean
    )

    @Transaction
    suspend fun splitChunkForWorkStealing(
        donorChunkId: Long,
        donorNewEndByte: Long,
        donorDownloadedBytes: Long,
        stolenChunk: DownloadChunkEntity
    ): Long {
        updateChunkBounds(
            chunkId = donorChunkId,
            endByte = donorNewEndByte,
            downloadedBytes = donorDownloadedBytes,
            isCompleted = false
        )
        return insertSingleChunk(stolenChunk)
    }

    @Query("DELETE FROM download_chunks WHERE taskId = :taskId")
    suspend fun deleteChunksForTask(taskId: Long)

    @Transaction
    suspend fun replaceChunksForTask(taskId: Long, chunks: List<DownloadChunkEntity>) {
        deleteChunksForTask(taskId)
        insertChunks(chunks)
    }

    // HLS Segments & Progress
    @Query("SELECT * FROM hls_segments WHERE taskId = :taskId ORDER BY segmentIndex ASC")
    suspend fun getHlsSegmentsForTask(taskId: Long): List<HlsSegmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHlsSegments(segments: List<HlsSegmentEntity>)

    @Query(
        """
        UPDATE hls_segments
        SET downloadedBytes = :downloadedBytes,
            isCompleted = :isCompleted
        WHERE id = :segmentId
        """
    )
    suspend fun markHlsSegmentCompleted(
        segmentId: Long,
        downloadedBytes: Long,
        isCompleted: Boolean = true
    )

    @Query("DELETE FROM hls_segments WHERE taskId = :taskId")
    suspend fun deleteHlsSegmentsForTask(taskId: Long)

    @Transaction
    suspend fun replaceHlsSegmentsForTask(taskId: Long, segments: List<HlsSegmentEntity>) {
        deleteHlsSegmentsForTask(taskId)
        if (segments.isNotEmpty()) {
            insertHlsSegments(segments)
        }
    }

    @Query(
        """
        UPDATE download_tasks
        SET totalSegments = :totalSegments,
            completedSegments = :completedSegments,
            tempFilePath = :tempFilePath,
            mimeType = :mimeType,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskHlsMetadata(
        taskId: Long,
        totalSegments: Int,
        completedSegments: Int,
        tempFilePath: String,
        mimeType: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET completedSegments = :completedSegments,
            totalSegments = :totalSegments,
            downloadedBytes = :downloadedBytes,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskHlsProgress(
        taskId: Long,
        completedSegments: Int,
        totalSegments: Int,
        downloadedBytes: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET fileName = :fileName,
            mimeType = :mimeType,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskFileNameAndMime(
        taskId: Long,
        fileName: String,
        mimeType: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET priority = :priority,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskPriority(
        taskId: Long,
        priority: Int,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET speedLimitKbps = :speedLimitKbps,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskSpeedLimit(
        taskId: Long,
        speedLimitKbps: Int,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET checksumStatus = :checksumStatus,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskChecksumStatus(
        taskId: Long,
        checksumStatus: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE download_tasks
        SET expectedChecksum = :expectedChecksum,
            checksumStatus = :checksumStatus,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskChecksum(
        taskId: Long,
        expectedChecksum: String?,
        checksumStatus: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        SELECT * FROM download_tasks
        WHERE (url = :url OR (:fileName != '' AND LOWER(fileName) = LOWER(:fileName)))
          AND status != :canceledStatus
        ORDER BY updatedAt DESC
        LIMIT 5
        """
    )
    suspend fun findPotentialDuplicates(
        url: String,
        fileName: String,
        canceledStatus: DownloadStatus = DownloadStatus.CANCELLED
    ): List<DownloadTaskEntity>
}
