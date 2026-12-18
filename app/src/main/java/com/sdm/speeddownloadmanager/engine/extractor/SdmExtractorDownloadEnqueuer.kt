package com.sdm.speeddownloadmanager.engine.extractor

import android.content.Context
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.service.DownloadForegroundService
import com.sdm.speeddownloadmanager.util.FileCategory

/**
 * Production [ExtractorDownloadEnqueuer] wiring resolved `yt-dlp` plans into SDM's
 * Zero-Merge Multi-Thread Engine (for [ResolvedDownloadPlan.SingleStream]) and
 * [PairedStreamTaskEngine] / [com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator]
 * (for [ResolvedDownloadPlan.PairedStreams] and lazy playlist items).
 */
class SdmExtractorDownloadEnqueuer(
    private val appContext: Context,
    private val repository: DownloadRepository,
    private val settingsRepository: SettingsRepository
) : ExtractorDownloadEnqueuer {

    override suspend fun enqueueSingleVideo(
        plan: ResolvedDownloadPlan,
        sourcePageUrl: String,
        startImmediately: Boolean
    ): Result<Long> = runCatching {
        val defaultThreads = settingsRepository.currentSettings.defaultThreadCount
            .coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)

        val taskId = when (plan) {
            is ResolvedDownloadPlan.SingleStream -> {
                val headers = PairedStreamTaskEngine.splitHeaders(plan.headers)
                val category = if (plan.format.isAudioOnly) {
                    FileCategory.AUDIO.folderName
                } else {
                    FileCategory.VIDEO.folderName
                }
                repository.createTask(
                    url = plan.url,
                    customFileName = plan.filename,
                    threadCount = defaultThreads,
                    cookie = headers.cookie,
                    referer = headers.referer,
                    userAgent = headers.userAgent,
                    customHeadersJson = headers.customHeadersJson,
                    downloadType = DownloadType.DIRECT,
                    sourcePageUrl = sourcePageUrl.takeIf { it.isNotBlank() },
                    category = category
                )
            }

            is ResolvedDownloadPlan.PairedStreams -> {
                val videoHeaders = PairedStreamTaskEngine.splitHeaders(
                    YtDlpJsonParser.mergeHttpHeaders(plan.headers, plan.videoFormat.httpHeaders)
                )
                val audioHeaders = YtDlpJsonParser.mergeHttpHeaders(
                    plan.headers,
                    plan.audioFormat.httpHeaders
                )
                val descriptor = PairedStreamTaskDescriptor.Paired(
                    audioUrl = plan.audioUrl,
                    videoMimeType = plan.videoMimeType,
                    audioMimeType = plan.audioMimeType,
                    videoExpectedBytes = plan.videoFormat.filesizeBytes ?: -1L,
                    audioExpectedBytes = plan.audioFormat.filesizeBytes ?: -1L,
                    audioHeaders = audioHeaders
                )
                repository.createTask(
                    url = plan.videoUrl,
                    customFileName = plan.filename,
                    threadCount = defaultThreads,
                    cookie = videoHeaders.cookie,
                    referer = videoHeaders.referer,
                    userAgent = videoHeaders.userAgent,
                    customHeadersJson = videoHeaders.customHeadersJson,
                    downloadType = DownloadType.PAIRED_STREAM,
                    audioPlaylistUrl = descriptor.encode(),
                    sourcePageUrl = sourcePageUrl.takeIf { it.isNotBlank() },
                    category = FileCategory.VIDEO.folderName
                )
            }
        }

        if (startImmediately) {
            DownloadForegroundService.startOrResume(appContext, taskId)
        } else {
            repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)
        }
        taskId
    }

    override suspend fun enqueuePlaylistItems(
        items: List<ExtractedPlaylistItem>,
        preset: MediaQualityPreset,
        headers: Map<String, String>,
        startImmediately: Boolean
    ): Result<Int> = runCatching {
        if (items.isEmpty()) return@runCatching 0

        val defaultThreads = settingsRepository.currentSettings.defaultThreadCount
            .coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        val split = PairedStreamTaskEngine.splitHeaders(headers)
        val fallbackExt = if (preset == MediaQualityPreset.AUDIO_ONLY) "m4a" else "mp4"
        val category = if (preset == MediaQualityPreset.AUDIO_ONLY) {
            FileCategory.AUDIO.folderName
        } else {
            FileCategory.VIDEO.folderName
        }

        var created = 0
        for (item in items) {
            val cleanUrl = item.url.trim()
            if (cleanUrl.isEmpty()) continue
            val descriptor = PairedStreamTaskDescriptor.LazyPlaylistExtract(
                pageUrl = cleanUrl,
                preset = preset,
                headers = headers
            )
            val safeName = MediaQualityPresetSelector.buildSafeFilename(item.title, fallbackExt)
            val taskId = repository.createTask(
                url = cleanUrl,
                customFileName = safeName,
                threadCount = defaultThreads,
                cookie = split.cookie,
                referer = split.referer,
                userAgent = split.userAgent,
                customHeadersJson = split.customHeadersJson,
                downloadType = DownloadType.PAIRED_STREAM,
                audioPlaylistUrl = descriptor.encode(),
                sourcePageUrl = cleanUrl,
                category = category
            )
            if (!startImmediately) {
                repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)
            }
            created++
        }

        if (startImmediately && created > 0) {
            DownloadForegroundService.dispatchQueue(appContext)
        }
        created
    }
}
