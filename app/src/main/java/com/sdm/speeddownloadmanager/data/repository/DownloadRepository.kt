package com.sdm.speeddownloadmanager.data.repository

import android.content.Context
import android.webkit.CookieManager
import androidx.core.net.toUri
import com.sdm.speeddownloadmanager.data.local.DomainRuleDao
import com.sdm.speeddownloadmanager.data.local.DomainRuleEntity
import com.sdm.speeddownloadmanager.data.local.DownloadChunkEntity
import com.sdm.speeddownloadmanager.data.local.DownloadDao
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.data.local.HlsSegmentEntity
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.DirectPositionalWriter
import com.sdm.speeddownloadmanager.engine.DownloadPriority
import com.sdm.speeddownloadmanager.engine.DownloadRuntimeMetrics
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.ThreadBlockProgress
import com.sdm.speeddownloadmanager.engine.media.FastStreamRemuxer
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.ChecksumParseResult
import com.sdm.speeddownloadmanager.util.ChecksumStatus
import com.sdm.speeddownloadmanager.util.ChecksumValidator
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.DomainRuleMatcher
import com.sdm.speeddownloadmanager.util.FileCategory
import com.sdm.speeddownloadmanager.util.FileCategoryMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.net.URLDecoder

class DownloadRepository(
    private val downloadDao: DownloadDao,
    private val appContext: Context? = null,
    private val fileExporter: FileExporter? = null,
    private val domainRuleDao: DomainRuleDao? = null,
    private val onTaskCompletedObserver: (suspend (Long) -> Unit)? = null
) {
    private val _runtimeMetrics = MutableStateFlow<Map<Long, DownloadRuntimeMetrics>>(emptyMap())
    val runtimeMetrics: StateFlow<Map<Long, DownloadRuntimeMetrics>> = _runtimeMetrics.asStateFlow()

    private val checksumVerificationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun observeAllTasks(): Flow<List<DownloadTaskEntity>> = downloadDao.observeAllTasks()

    fun observeTask(taskId: Long): Flow<DownloadTaskEntity?> = downloadDao.observeTaskById(taskId)

    suspend fun getTask(taskId: Long): DownloadTaskEntity? = downloadDao.getTaskById(taskId)

    suspend fun getAllTasks(): List<DownloadTaskEntity> = downloadDao.getAllTasks()

    suspend fun getTasksByStatuses(statuses: List<DownloadStatus>): List<DownloadTaskEntity> =
        downloadDao.getTasksByStatuses(statuses)

    suspend fun getTasksByGroupId(groupId: String): List<DownloadTaskEntity> =
        downloadDao.getTasksByGroupId(groupId)

    suspend fun getChunks(taskId: Long): List<DownloadChunkEntity> = downloadDao.getChunksForTask(taskId)

    suspend fun getHlsSegments(taskId: Long): List<HlsSegmentEntity> =
        downloadDao.getHlsSegmentsForTask(taskId)

    suspend fun createTask(
        url: String,
        customFileName: String?,
        threadCount: Int,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeadersJson: String = "",
        downloadType: DownloadType = DownloadType.DIRECT,
        totalSegments: Int = 0,
        audioPlaylistUrl: String? = null,
        sourcePageUrl: String? = null,
        trimStartSec: Double? = null,
        trimEndSec: Double? = null,
        remoteZipEntryName: String? = null,
        remoteZipLocalHeaderOffset: Long? = null,
        remoteZipCompressedSize: Long? = null,
        remoteZipUncompressedSize: Long? = null,
        remoteZipMethod: Int? = null,
        remoteZipCrc32: Long? = null,
        category: String? = null,
        targetSubdir: String? = null,
        groupId: String? = null,
        groupTitle: String? = null,
        queueOrder: Int = 0,
        priority: Int = DownloadPriority.NORMAL,
        speedLimitKbps: Int = 0,
        scheduledAt: Long? = null,
        scheduleEndAt: Long? = null,
        scheduleConstraints: Int = 0,
        expectedChecksum: String? = null
    ): Long {
        val cleanUrl = url.trim()
        val matchedRule = runCatching {
            val rules = domainRuleDao?.getEnabledRules().orEmpty()
            DomainRuleMatcher.findBestMatch(sourcePageUrl?.takeIf { it.isNotBlank() } ?: cleanUrl, rules)
                ?: DomainRuleMatcher.findBestMatch(cleanUrl, rules)
        }.getOrNull()
        val rawFileName = customFileName?.trim()?.takeIf { it.isNotEmpty() }
            ?: when (downloadType) {
                DownloadType.HLS -> inferHlsFileNameFromUrl(cleanUrl)
                DownloadType.DASH -> inferDashFileNameFromUrl(cleanUrl)
                DownloadType.REMOTE_ZIP_ENTRY -> remoteZipEntryName?.substringAfterLast('/')
                    ?.takeIf { it.isNotBlank() } ?: inferFileNameFromUrl(cleanUrl)
                DownloadType.PAIRED_STREAM -> "video.mp4"
                DownloadType.DIRECT -> inferFileNameFromUrl(cleanUrl)
            }
        val initialFileName = sanitizeFileName(rawFileName).let { sanitized ->
            when (downloadType) {
                DownloadType.HLS ->
                    if (!sanitized.endsWith(".mp4", ignoreCase = true) &&
                        !sanitized.endsWith(".m4a", ignoreCase = true)
                    ) {
                        "$sanitized.mp4"
                    } else {
                        sanitized
                    }
                DownloadType.DASH ->
                    if (!sanitized.endsWith(".mp4", ignoreCase = true) &&
                        !sanitized.endsWith(".m4a", ignoreCase = true)
                    ) {
                        "$sanitized.mp4"
                    } else {
                        sanitized
                    }
                else -> sanitized
            }
        }
        val effectiveThreadCount = if (downloadType == DownloadType.REMOTE_ZIP_ENTRY) {
            1
        } else {
            val ruleThreads = matchedRule?.threadCount?.takeIf { it > 0 }
            (ruleThreads ?: threadCount).coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        }
        val effectiveSpeedLimitKbps = (
            if (speedLimitKbps > 0) speedLimitKbps else (matchedRule?.speedLimitKbps ?: 0)
        ).coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
        val effectiveSubdir = targetSubdir?.trim()?.takeIf { it.isNotEmpty() }
            ?: matchedRule?.targetSubdir?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveCookie = cookie?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (matchedRule?.useBrowserCookies == true) {
                runCatching { CookieManager.getInstance().getCookie(cleanUrl) }
                    .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        val mergedHeadersJson = DomainRuleMatcher.mergeCustomHeadersJson(
            ruleHeadersJson = matchedRule?.customHeadersJson.orEmpty(),
            taskHeadersJson = customHeadersJson
        )
        val initialTotalBytes = if (downloadType == DownloadType.REMOTE_ZIP_ENTRY) {
            remoteZipUncompressedSize?.takeIf { it >= 0L } ?: -1L
        } else {
            -1L
        }
        val initialMimeType = when (downloadType) {
            DownloadType.HLS ->
                if (initialFileName.endsWith(".m4a", ignoreCase = true)) "audio/mp4" else "video/mp4"
            DownloadType.DASH ->
                if (initialFileName.endsWith(".m4a", ignoreCase = true)) "audio/mp4" else "video/mp4"
            DownloadType.PAIRED_STREAM ->
                when {
                    initialFileName.endsWith(".webm", ignoreCase = true) -> "video/webm"
                    initialFileName.endsWith(".m4a", ignoreCase = true) -> "audio/mp4"
                    else -> "video/mp4"
                }
            else -> "application/octet-stream"
        }
        val sanitizedSubdir = FileCategoryMapper.sanitizeTargetSubdir(effectiveSubdir)
        val resolvedCategory = category?.trim()?.takeIf { it.isNotEmpty() }
            ?: FileCategoryMapper.extractCategoryFromSubdir(sanitizedSubdir)?.folderName
            ?: when (downloadType) {
                DownloadType.HLS ->
                    if (initialFileName.endsWith(".m4a", ignoreCase = true)) {
                        FileCategory.AUDIO.folderName
                    } else {
                        FileCategory.VIDEO.folderName
                    }
                DownloadType.DASH ->
                    if (initialFileName.endsWith(".m4a", ignoreCase = true)) {
                        FileCategory.AUDIO.folderName
                    } else {
                        FileCategory.VIDEO.folderName
                    }
                DownloadType.PAIRED_STREAM ->
                    if (initialFileName.endsWith(".m4a", ignoreCase = true) ||
                        initialFileName.endsWith(".opus", ignoreCase = true) ||
                        initialFileName.endsWith(".mp3", ignoreCase = true)
                    ) {
                        FileCategory.AUDIO.folderName
                    } else {
                        FileCategory.VIDEO.folderName
                    }
                else -> FileCategoryMapper.resolveCategoryFromUrl(
                    url = cleanUrl,
                    customFileName = initialFileName,
                    mimeType = initialMimeType
                ).folderName
            }
        val parsedExpectedChecksum = when (val parsed = ChecksumValidator.parse(expectedChecksum)) {
            is ChecksumParseResult.Valid -> parsed.checksum.normalizedHex
            else -> null
        }
        val initialChecksumStatus = if (parsedExpectedChecksum != null) {
            ChecksumStatus.PENDING
        } else {
            null
        }
        val entity = DownloadTaskEntity(
            url = cleanUrl,
            fileName = initialFileName,
            mimeType = initialMimeType,
            category = resolvedCategory,
            targetSubdir = sanitizedSubdir,
            totalBytes = initialTotalBytes,
            threadCount = effectiveThreadCount,
            supportsRange = downloadType == DownloadType.HLS ||
                downloadType == DownloadType.DASH ||
                downloadType == DownloadType.REMOTE_ZIP_ENTRY ||
                downloadType == DownloadType.PAIRED_STREAM,
            status = DownloadStatus.QUEUED,
            cookie = effectiveCookie,
            referer = referer?.trim()?.takeIf { it.isNotEmpty() },
            userAgent = userAgent?.trim()?.takeIf { it.isNotEmpty() },
            customHeadersJson = mergedHeadersJson,
            downloadType = downloadType,
            totalSegments = totalSegments.coerceAtLeast(0),
            completedSegments = 0,
            audioPlaylistUrl = audioPlaylistUrl?.trim()?.takeIf { it.isNotEmpty() },
            sourcePageUrl = sourcePageUrl?.trim()?.takeIf { it.isNotEmpty() },
            trimStartSec = trimStartSec,
            trimEndSec = trimEndSec,
            remoteZipEntryName = remoteZipEntryName?.takeIf { it.isNotBlank() },
            remoteZipLocalHeaderOffset = remoteZipLocalHeaderOffset,
            remoteZipCompressedSize = remoteZipCompressedSize,
            remoteZipUncompressedSize = remoteZipUncompressedSize,
            remoteZipMethod = remoteZipMethod,
            remoteZipCrc32 = remoteZipCrc32,
            groupId = groupId?.trim()?.takeIf { it.isNotEmpty() },
            groupTitle = groupTitle?.trim()?.takeIf { it.isNotEmpty() },
            queueOrder = queueOrder,
            priority = DownloadPriority.normalize(priority),
            speedLimitKbps = effectiveSpeedLimitKbps,
            scheduledAt = scheduledAt,
            scheduleEndAt = scheduleEndAt,
            scheduleConstraints = scheduleConstraints,
            expectedChecksum = parsedExpectedChecksum,
            checksumStatus = initialChecksumStatus
        )
        return downloadDao.insertTask(entity)
    }

    suspend fun updateTaskChecksumStatus(taskId: Long, checksumStatus: String?) {
        downloadDao.updateTaskChecksumStatus(taskId = taskId, checksumStatus = checksumStatus)
    }

    suspend fun updateTaskChecksum(
        taskId: Long,
        expectedChecksum: String?,
        checksumStatus: String?
    ) {
        downloadDao.updateTaskChecksum(
            taskId = taskId,
            expectedChecksum = expectedChecksum,
            checksumStatus = checksumStatus
        )
    }

    suspend fun updateTaskPriority(taskId: Long, priority: Int) {
        downloadDao.updateTaskPriority(
            taskId = taskId,
            priority = DownloadPriority.normalize(priority)
        )
    }

    suspend fun updateTaskSpeedLimit(taskId: Long, speedLimitKbps: Int) {
        downloadDao.updateTaskSpeedLimit(
            taskId = taskId,
            speedLimitKbps = speedLimitKbps.coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
        )
    }

    suspend fun findPotentialDuplicates(url: String, fileName: String): List<DownloadTaskEntity> {
        return downloadDao.findPotentialDuplicates(
            url = url.trim(),
            fileName = fileName.trim()
        )
    }

    fun observeDomainRules(): Flow<List<DomainRuleEntity>> =
        domainRuleDao?.observeAllRules() ?: flowOf(emptyList())

    suspend fun getEnabledDomainRules(): List<DomainRuleEntity> =
        domainRuleDao?.getEnabledRules().orEmpty()

    suspend fun upsertDomainRule(rule: DomainRuleEntity): Long {
        val dao = domainRuleDao ?: return -1L
        val normalizedPattern = DomainRuleMatcher.normalizePattern(rule.hostPattern)
            ?: throw IllegalArgumentException("Invalid host pattern: ${rule.hostPattern}")
        val existing = dao.getRuleByPattern(normalizedPattern)
        val sanitized = rule.copy(
            id = if (rule.id > 0L) rule.id else (existing?.id ?: 0L),
            hostPattern = normalizedPattern,
            threadCount = rule.threadCount.coerceIn(0, AppSettings.MAX_THREADS),
            speedLimitKbps = rule.speedLimitKbps.coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS),
            targetSubdir = FileCategoryMapper.sanitizeTargetSubdir(rule.targetSubdir),
            customHeadersJson = CustomHeadersParser.normalizeJson(rule.customHeadersJson),
            updatedAt = System.currentTimeMillis()
        )
        return dao.upsertRule(sanitized)
    }

    suspend fun setDomainRuleEnabled(ruleId: Long, enabled: Boolean) {
        domainRuleDao?.setRuleEnabled(ruleId, enabled)
    }

    suspend fun deleteDomainRule(ruleId: Long) {
        domainRuleDao?.deleteRuleById(ruleId)
    }

    suspend fun updateTaskSchedule(
        taskId: Long,
        scheduledAt: Long?,
        scheduleEndAt: Long?,
        scheduleConstraints: Int
    ) {
        downloadDao.updateTaskSchedule(
            taskId = taskId,
            scheduledAt = scheduledAt,
            scheduleEndAt = scheduleEndAt,
            scheduleConstraints = scheduleConstraints
        )
    }

    suspend fun updateGroupSchedule(
        groupId: String,
        scheduledAt: Long?,
        scheduleEndAt: Long?,
        scheduleConstraints: Int
    ): Int {
        return downloadDao.updateGroupSchedule(
            groupId = groupId,
            scheduledAt = scheduledAt,
            scheduleEndAt = scheduleEndAt,
            scheduleConstraints = scheduleConstraints
        )
    }

    suspend fun clearTaskSchedule(taskId: Long) {
        downloadDao.clearTaskSchedule(taskId)
    }

    suspend fun clearGroupSchedule(groupId: String): Int {
        return downloadDao.clearGroupSchedule(groupId)
    }

    suspend fun getScheduledTasksDue(nowMs: Long): List<DownloadTaskEntity> {
        return downloadDao.getScheduledTasksDue(nowMs)
    }

    suspend fun getActiveTasksWithExpiredWindow(nowMs: Long): List<DownloadTaskEntity> {
        return downloadDao.getActiveTasksWithExpiredWindow(nowMs)
    }

    suspend fun updateTaskMetadata(
        taskId: Long,
        fileName: String,
        mimeType: String,
        tempFilePath: String,
        totalBytes: Long,
        supportsRange: Boolean,
        threadCount: Int,
        etag: String? = null,
        lastModified: String? = null
    ) {
        downloadDao.updateTaskMetadata(
            taskId = taskId,
            fileName = sanitizeFileName(fileName),
            mimeType = mimeType.ifBlank { "application/octet-stream" },
            tempFilePath = tempFilePath,
            totalBytes = totalBytes,
            supportsRange = supportsRange,
            threadCount = threadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS),
            etag = etag?.trim()?.takeIf { it.isNotEmpty() },
            lastModified = lastModified?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    suspend fun replaceChunks(taskId: Long, chunks: List<DownloadChunkEntity>): List<DownloadChunkEntity> {
        downloadDao.replaceChunksForTask(taskId, chunks)
        return downloadDao.getChunksForTask(taskId)
    }

    suspend fun insertSingleChunk(chunk: DownloadChunkEntity): Long {
        return downloadDao.insertSingleChunk(chunk)
    }

    suspend fun updateChunkProgress(
        chunkId: Long,
        downloadedBytes: Long,
        isCompleted: Boolean
    ) {
        downloadDao.updateChunkProgress(
            chunkId = chunkId,
            downloadedBytes = downloadedBytes,
            isCompleted = isCompleted
        )
    }

    suspend fun updateChunkBounds(
        chunkId: Long,
        endByte: Long,
        downloadedBytes: Long,
        isCompleted: Boolean
    ) {
        downloadDao.updateChunkBounds(
            chunkId = chunkId,
            endByte = endByte,
            downloadedBytes = downloadedBytes,
            isCompleted = isCompleted
        )
    }

    suspend fun splitChunkForWorkStealing(
        donorChunkId: Long,
        donorNewEndByte: Long,
        donorDownloadedBytes: Long,
        stolenChunk: DownloadChunkEntity
    ): Long {
        return downloadDao.splitChunkForWorkStealing(
            donorChunkId = donorChunkId,
            donorNewEndByte = donorNewEndByte,
            donorDownloadedBytes = donorDownloadedBytes,
            stolenChunk = stolenChunk
        )
    }

    suspend fun replaceHlsSegments(
        taskId: Long,
        segments: List<HlsSegmentEntity>
    ): List<HlsSegmentEntity> {
        downloadDao.replaceHlsSegmentsForTask(taskId, segments)
        return downloadDao.getHlsSegmentsForTask(taskId)
    }

    suspend fun markHlsSegmentCompleted(
        segmentId: Long,
        downloadedBytes: Long,
        isCompleted: Boolean = true
    ) {
        downloadDao.markHlsSegmentCompleted(
            segmentId = segmentId,
            downloadedBytes = downloadedBytes,
            isCompleted = isCompleted
        )
    }

    suspend fun updateTaskHlsMetadata(
        taskId: Long,
        totalSegments: Int,
        completedSegments: Int,
        tempDirPath: String,
        mimeType: String = "video/mp4"
    ) {
        downloadDao.updateTaskHlsMetadata(
            taskId = taskId,
            totalSegments = totalSegments,
            completedSegments = completedSegments,
            tempFilePath = tempDirPath,
            mimeType = mimeType
        )
    }

    suspend fun updateTaskHlsProgress(
        taskId: Long,
        completedSegments: Int,
        totalSegments: Int,
        downloadedBytes: Long
    ) {
        downloadDao.updateTaskHlsProgress(
            taskId = taskId,
            completedSegments = completedSegments,
            totalSegments = totalSegments,
            downloadedBytes = downloadedBytes
        )
    }

    suspend fun updateTaskFileNameAndMime(
        taskId: Long,
        fileName: String,
        mimeType: String
    ) {
        downloadDao.updateTaskFileNameAndMime(
            taskId = taskId,
            fileName = sanitizeFileName(fileName),
            mimeType = mimeType
        )
    }

    suspend fun updateTaskProgress(taskId: Long, downloadedBytes: Long) {
        downloadDao.updateTaskProgress(taskId = taskId, downloadedBytes = downloadedBytes)
    }

    suspend fun updateTaskStatus(
        taskId: Long,
        status: DownloadStatus,
        errorMessage: String? = null
    ) {
        downloadDao.updateTaskStatus(
            taskId = taskId,
            status = status,
            errorMessage = errorMessage
        )
        if (!status.isActive) {
            clearRuntimeMetrics(taskId)
        }
    }

    suspend fun refreshTaskUrl(taskId: Long, newUrl: String) {
        val task = downloadDao.getTaskById(taskId) ?: return
        val nextStatus = if (task.status == DownloadStatus.COMPLETED) {
            DownloadStatus.COMPLETED
        } else {
            DownloadStatus.PAUSED
        }
        val trimmedUrl = newUrl.trim()
        if (task.downloadType == DownloadType.HLS || task.downloadType == DownloadType.DASH) {
            // Always flush the cached segment plan for segment streams.
            //
            // Even when the URL is unchanged, tapping `Refresh link` on an HLS task means the
            // stored segment URLs / segment plan are the thing that went stale (signed segment
            // paths expire mid-download). Keeping the old rows would make `prepareSegments`
            // short-circuit on the cached copy and resume against the very URLs that were just
            // rejected, so the refresh would appear to do nothing.
            downloadDao.deleteHlsSegmentsForTask(taskId)
            deleteHlsTaskDirectoryContents(taskId, task.tempFilePath)
            downloadDao.updateTaskHlsProgress(taskId, 0, 0, 0L)
        }
        downloadDao.updateTaskUrl(
            taskId = taskId,
            newUrl = trimmedUrl,
            newStatus = nextStatus
        )
    }

    /**
     * Safely resets partial progress (chunks, HLS segments, temp staging file) and swaps in
     * [newUrl] when the user explicitly confirms restarting from 0% after a probe mismatch.
     */
    suspend fun restartTaskWithNewUrl(taskId: Long, newUrl: String) {
        val task = downloadDao.getTaskById(taskId) ?: return
        val trimmedUrl = newUrl.trim()
        val nextStatus = if (task.status == DownloadStatus.COMPLETED) {
            DownloadStatus.COMPLETED
        } else {
            DownloadStatus.PAUSED
        }
        downloadDao.deleteChunksForTask(taskId)
        downloadDao.deleteHlsSegmentsForTask(taskId)
        task.tempFilePath?.takeIf { it.isNotBlank() }?.let { path ->
            runCatching {
                val file = java.io.File(path)
                if (file.isDirectory) {
                    file.deleteRecursively()
                } else if (file.exists()) {
                    file.delete()
                }
            }
        }
        downloadDao.resetTaskForNewUrl(
            taskId = taskId,
            newUrl = trimmedUrl,
            newStatus = nextStatus
        )
        clearRuntimeMetrics(taskId)
    }

    suspend fun refreshTaskUrlAndSession(
        taskId: Long,
        newUrl: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeadersJson: String? = null
    ) {
        val task = downloadDao.getTaskById(taskId) ?: return
        val nextStatus = if (task.status == DownloadStatus.COMPLETED) {
            DownloadStatus.COMPLETED
        } else {
            DownloadStatus.PAUSED
        }
        val trimmedUrl = newUrl.trim()
        if (task.downloadType == DownloadType.HLS || task.downloadType == DownloadType.DASH) {
            // See refreshTaskUrl: an explicit refresh on a segment stream always drops the cached
            // segment plan, even when the URL itself is unchanged.
            downloadDao.deleteHlsSegmentsForTask(taskId)
            deleteHlsTaskDirectoryContents(taskId, task.tempFilePath)
            downloadDao.updateTaskHlsProgress(taskId, 0, 0, 0L)
        }
        val resolvedCustomHeaders = customHeadersJson
            ?.let { CustomHeadersParser.normalizeJson(it) }
            ?: task.customHeadersJson
        downloadDao.updateTaskUrlAndSession(
            taskId = taskId,
            newUrl = trimmedUrl,
            cookie = cookie?.trim()?.takeIf { it.isNotEmpty() },
            referer = referer?.trim()?.takeIf { it.isNotEmpty() },
            userAgent = userAgent?.trim()?.takeIf { it.isNotEmpty() },
            customHeadersJson = resolvedCustomHeaders,
            newStatus = nextStatus
        )
    }

    suspend fun markTaskCompleted(
        taskId: Long,
        downloadedBytes: Long,
        totalBytes: Long,
        exportedUri: String,
        fileName: String? = null,
        exportedRelativePath: String? = null,
        category: String? = null,
        targetSubdir: String? = null
    ) {
        val existingTask = downloadDao.getTaskById(taskId)
        val resolvedName = fileName?.takeIf { it.isNotBlank() }
            ?: existingTask?.fileName
            ?: "download_$taskId"
        val resolvedSubdir = FileCategoryMapper.sanitizeTargetSubdir(
            targetSubdir ?: existingTask?.targetSubdir
        )
        val resolvedCategory = category?.trim()?.takeIf { it.isNotEmpty() }
            ?: existingTask?.category?.takeIf { it.isNotBlank() }
            ?: FileCategoryMapper.resolveCategory(resolvedName, existingTask?.mimeType).folderName
        downloadDao.markTaskCompleted(
            taskId = taskId,
            fileName = resolvedName,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            exportedUri = exportedUri,
            exportedRelativePath = exportedRelativePath,
            category = resolvedCategory,
            targetSubdir = resolvedSubdir
        )
        clearRuntimeMetrics(taskId)
        val expectedHash = existingTask?.expectedChecksum?.takeIf { it.isNotBlank() }
        val ctx = appContext
        if (expectedHash != null && exportedUri.isNotBlank() && ctx != null) {
            // Auto-verify checksum asynchronously on Dispatchers.IO without ever deleting the file on MISMATCH
            checksumVerificationScope.launch {
                try {
                    val outcome = ChecksumValidator.verifyUri(
                        context = ctx,
                        exportedUri = exportedUri,
                        expectedChecksum = expectedHash
                    )
                    downloadDao.updateTaskChecksumStatus(
                        taskId = taskId,
                        checksumStatus = outcome.status
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    AppLog.w(TAG, "Auto checksum verification failed for task $taskId", t)
                    runCatching {
                        downloadDao.updateTaskChecksumStatus(
                            taskId = taskId,
                            checksumStatus = ChecksumStatus.ERROR
                        )
                    }
                }
            }
        }
        val finalBytes = maxOf(downloadedBytes, totalBytes).coerceAtLeast(0L)
        onTaskCompletedObserver?.let { observer ->
            runCatching { observer(finalBytes) }
        }
    }

    suspend fun deleteTask(taskId: Long) {
        val task = downloadDao.getTaskById(taskId)
        if (task != null && task.tempFilePath.isNotBlank()) {
            runCatching {
                val target = File(task.tempFilePath)
                if (target.exists()) {
                    if (target.isDirectory) {
                        target.deleteRecursively()
                    } else {
                        target.delete()
                    }
                }
            }
        }
        val ctx = appContext
        val exporter = fileExporter
        if (ctx != null && exporter != null) {
            runCatching {
                val staging = exporter.createDirectStagingFile(ctx, taskId)
                if (staging.exists()) {
                    staging.delete()
                }
            }
            DirectPositionalWriter.cleanupLegacyPartFiles(
                stagingDir = exporter.getTempDownloadsDir(ctx),
                taskId = taskId,
                tempFilePath = task?.tempFilePath
            )
        }
        deleteHlsTaskDirectory(taskId, task?.tempFilePath)
        downloadDao.deleteTaskById(taskId)
        clearRuntimeMetrics(taskId)
    }

    suspend fun cleanupOrphanedTempFiles(tempDownloadsDir: File) {
        if (!tempDownloadsDir.exists() || !tempDownloadsDir.isDirectory) return
        val tasks = downloadDao.getAllTasks()
        val validTaskIds = tasks.mapTo(HashSet(tasks.size)) { it.id }
        val validCanonicalPaths = tasks.mapNotNullTo(HashSet(tasks.size)) { task ->
            task.tempFilePath.takeIf { it.isNotBlank() }?.let { path ->
                runCatching { File(path).canonicalPath }.getOrNull()
            }
        }

        val entries = tempDownloadsDir.listFiles() ?: return
        var removedCount = 0
        for (entry in entries) {
            val canonical = runCatching { entry.canonicalPath }.getOrNull()
            if (canonical != null && canonical in validCanonicalPaths) continue

            val name = entry.name
            when {
                entry.isDirectory && name.startsWith("hls_task_") -> {
                    val taskId = name.removePrefix("hls_task_").toLongOrNull()
                    if (taskId == null || taskId !in validTaskIds) {
                        if (runCatching { entry.deleteRecursively() }.getOrDefault(false)) {
                            removedCount++
                        }
                    }
                }
                entry.isDirectory && name.startsWith("dash_task_") -> {
                    val taskId = name.removePrefix("dash_task_").toLongOrNull()
                    if (taskId == null || taskId !in validTaskIds) {
                        if (runCatching { entry.deleteRecursively() }.getOrDefault(false)) {
                            removedCount++
                        }
                    }
                }
                entry.isFile && (name.endsWith(".part") || name.endsWith(".tmp") || name.contains(".part_")) -> {
                    val taskId = extractTaskIdFromStagingFileName(name)
                    if (taskId == null || taskId !in validTaskIds) {
                        if (runCatching { entry.delete() }.getOrDefault(false)) {
                            removedCount++
                        }
                    }
                }
            }
        }

        if (removedCount > 0) {
            AppLog.d(TAG, "Auto-cleanup menghapus $removedCount file/folder yatim di temp_downloads")
        }
    }

    private fun deleteHlsTaskDirectoryContents(taskId: Long, tempFilePath: String?) {
        val candidates = LinkedHashSet<File>()
        if (!tempFilePath.isNullOrBlank()) {
            val target = File(tempFilePath)
            if (target.exists() && target.isDirectory) {
                candidates.add(target)
            }
        }
        val ctx = appContext
        val exporter = fileExporter
        if (ctx != null && exporter != null) {
            val hlsDir = exporter.getHlsTaskDir(ctx, taskId, createIfMissing = false)
            if (hlsDir.exists() && hlsDir.isDirectory) {
                candidates.add(hlsDir)
            }
            val dashDir = exporter.getDashTaskDir(ctx, taskId, createIfMissing = false)
            if (dashDir.exists() && dashDir.isDirectory) {
                candidates.add(dashDir)
            }
        }
        for (dir in candidates) {
            runCatching {
                dir.listFiles()?.forEach { child ->
                    if (child.isDirectory) child.deleteRecursively() else child.delete()
                }
            }
        }
    }

    private fun deleteHlsTaskDirectory(taskId: Long, tempFilePath: String?) {
        if (!tempFilePath.isNullOrBlank()) {
            runCatching {
                val target = File(tempFilePath)
                if (target.exists() && target.isDirectory) {
                    target.deleteRecursively()
                }
            }
        }
        val ctx = appContext
        val exporter = fileExporter
        if (ctx != null && exporter != null) {
            runCatching {
                val hlsDir = exporter.getHlsTaskDir(ctx, taskId, createIfMissing = false)
                if (hlsDir.exists()) {
                    hlsDir.deleteRecursively()
                }
            }
            runCatching {
                val dashDir = exporter.getDashTaskDir(ctx, taskId, createIfMissing = false)
                if (dashDir.exists()) {
                    dashDir.deleteRecursively()
                }
            }
        }
    }

    suspend fun deleteCompletedTasks(): Int {
        return downloadDao.deleteCompletedTasks()
    }

    suspend fun recoverInterruptedTasks() {
        val staleMerging = downloadDao.getTasksByStatuses(listOf(DownloadStatus.MERGING))
        if (staleMerging.isNotEmpty()) {
            FastStreamRemuxer.cleanupRemuxCacheDir(appContext)
        }
        for (task in staleMerging) {
            if (task.tempFilePath.isNotBlank()) {
                FastStreamRemuxer.cleanupMergeArtifacts(File(task.tempFilePath))
            }
            val ctx = appContext
            val exporter = fileExporter
            if (ctx != null && exporter != null) {
                FastStreamRemuxer.cleanupMergeArtifacts(
                    exporter.getHlsTaskDir(ctx, task.id, createIfMissing = false)
                )
                FastStreamRemuxer.cleanupMergeArtifacts(
                    exporter.getDashTaskDir(ctx, task.id, createIfMissing = false)
                )
            }
        }
        downloadDao.markInterruptedTasksPaused()
    }

    fun updateRuntimeMetrics(taskId: Long, metrics: DownloadRuntimeMetrics) {
        _runtimeMetrics.update { current ->
            val previous = current[taskId]
            val clampedSpeed = metrics.speedBytesPerSec.coerceAtLeast(0L)
            val nextHistory = if (metrics.speedHistoryBps.isNotEmpty()) {
                metrics.speedHistoryBps.takeLast(MAX_SPEED_HISTORY_SAMPLES)
            } else {
                val previousHistory = previous?.speedHistoryBps.orEmpty()
                val prevSize = previousHistory.size
                val targetSize = (prevSize + 1).coerceAtMost(MAX_SPEED_HISTORY_SAMPLES)
                val startOffset = (prevSize + 1 - targetSize).coerceAtLeast(0)
                ArrayList<Long>(targetSize).apply {
                    for (i in startOffset until prevSize) {
                        add(previousHistory[i])
                    }
                    add(clampedSpeed)
                }
            }
            val historyMax = nextHistory.maxOrNull()?.coerceAtLeast(0L) ?: 0L
            val nextPeak = maxOf(
                previous?.peakSpeedBytesPerSec ?: 0L,
                metrics.peakSpeedBytesPerSec.coerceAtLeast(0L),
                clampedSpeed,
                historyMax
            )
            val resolvedBlocks = when {
                metrics.threadBlocks.isNotEmpty() -> metrics.threadBlocks
                metrics.chunkProgresses.isNotEmpty() -> metrics.chunkProgresses.mapIndexed { idx, p ->
                    val clamped = p.coerceIn(0f, 1f)
                    ThreadBlockProgress(
                        index = idx,
                        progress = clamped,
                        isActive = metrics.activeThreads > 0 && clamped < 0.999f,
                        isCompleted = clamped >= 0.999f
                    )
                }
                else -> emptyList()
            }
            val resolvedProgresses = if (metrics.chunkProgresses.isNotEmpty()) {
                metrics.chunkProgresses
            } else {
                resolvedBlocks.map { it.progress }
            }
            current + (
                taskId to metrics.copy(
                    speedBytesPerSec = clampedSpeed,
                    peakSpeedBytesPerSec = nextPeak,
                    chunkProgresses = resolvedProgresses,
                    threadBlocks = resolvedBlocks,
                    speedHistoryBps = nextHistory
                )
                )
        }
    }

    fun clearRuntimeMetrics(taskId: Long) {
        _runtimeMetrics.update { current ->
            if (taskId in current) current - taskId else current
        }
    }

    companion object {
        private const val TAG = "SDM_REPO"
        private val PART_TASK_ID_REGEX = Regex("^task_(\\d+)_.*\\.(?:part|tmp)$")
        private val SDM_STAGING_TASK_ID_REGEX = Regex("^(\\d+)\\.sdm\\.part$")
        private val LEGACY_CHUNK_PART_REGEX = Regex("^(?:task_)?(\\d+)(?:_.*)?\\.part_\\d+$")
        const val MAX_SPEED_HISTORY_SAMPLES = 30

        internal fun extractTaskIdFromStagingFileName(name: String): Long? {
            PART_TASK_ID_REGEX.matchEntire(name)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            SDM_STAGING_TASK_ID_REGEX.matchEntire(name)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            LEGACY_CHUNK_PART_REGEX.matchEntire(name)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            return null
        }

        fun inferFileNameFromUrl(url: String): String {
            val parsed = runCatching { url.toUri() }.getOrNull()
            val lastSegment = parsed?.lastPathSegment
                ?.substringAfterLast('/')
                ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            return lastSegment ?: "download_${System.currentTimeMillis()}.bin"
        }

        fun inferHlsFileNameFromUrl(url: String): String {
            val parsed = runCatching { url.toUri() }.getOrNull()
            val segments = parsed?.pathSegments
                ?.mapNotNull { seg ->
                    runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
                        .trim()
                        .takeIf { it.isNotEmpty() }
                }
                .orEmpty()

            val last = segments.lastOrNull().orEmpty()
            val strippedLast = last
                .replace(Regex("\\.m3u8?$", RegexOption.IGNORE_CASE), "")
                .trim()

            val genericNames = setOf("index", "master", "playlist", "manifest", "chunklist", "stream", "video", "hls")
            val candidate = if (strippedLast.isNotBlank() && strippedLast.lowercase() !in genericNames) {
                strippedLast
            } else {
                segments.dropLast(1).lastOrNull { it.lowercase() !in genericNames }
                    ?: strippedLast.takeIf { it.isNotBlank() }
                    ?: "hls_video_${System.currentTimeMillis()}"
            }
            return "${sanitizeFileName(candidate)}.mp4"
        }

        fun inferDashFileNameFromUrl(url: String, audioOnly: Boolean = false): String {
            val parsed = runCatching { url.toUri() }.getOrNull()
            val segments = parsed?.pathSegments
                ?.mapNotNull { seg ->
                    runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
                        .trim()
                        .takeIf { it.isNotEmpty() }
                }
                .orEmpty()

            val last = segments.lastOrNull().orEmpty()
            val strippedLast = last
                .replace(Regex("\\.mpd$", RegexOption.IGNORE_CASE), "")
                .trim()

            val genericNames = setOf("index", "master", "playlist", "manifest", "stream", "video", "dash", "mpd")
            val candidate = if (strippedLast.isNotBlank() && strippedLast.lowercase() !in genericNames) {
                strippedLast
            } else {
                segments.dropLast(1).lastOrNull { it.lowercase() !in genericNames }
                    ?: strippedLast.takeIf { it.isNotBlank() }
                    ?: "dash_video_${System.currentTimeMillis()}"
            }
            val ext = if (audioOnly) "m4a" else "mp4"
            return "${sanitizeFileName(candidate)}.$ext"
        }

        fun sanitizeFileName(rawName: String): String {
            val cleaned = rawName
                .trim()
                .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), "_")
                .trim('.', ' ')
            return cleaned.ifEmpty { "download_${System.currentTimeMillis()}.bin" }
        }
    }
}
