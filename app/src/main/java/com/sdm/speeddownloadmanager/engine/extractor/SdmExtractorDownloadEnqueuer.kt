package com.sdm.speeddownloadmanager.engine.extractor

import android.content.Context
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.DownloadScheduleConfig
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.service.DownloadForegroundService
import com.sdm.speeddownloadmanager.service.ScheduledDownloadWorker
import com.sdm.speeddownloadmanager.util.FileCategory
import com.sdm.speeddownloadmanager.util.SubtitleConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Production [ExtractorDownloadEnqueuer] wiring resolved `yt-dlp` plans into SDM's
 * Zero-Merge Multi-Thread Engine (for [ResolvedDownloadPlan.SingleStream]) and
 * [PairedStreamTaskEngine] / [com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator]
 * (for [ResolvedDownloadPlan.PairedStreams] and lazy playlist items).
 */
class SdmExtractorDownloadEnqueuer(
    private val appContext: Context,
    private val repository: DownloadRepository,
    private val settingsRepository: SettingsRepository,
    private val clientProvider: (() -> OkHttpClient)? = null,
    private val fileExporter: FileExporter? = null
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
                val id = repository.createTask(
                    url = plan.url,
                    customFileName = plan.filename,
                    threadCount = defaultThreads,
                    cookie = headers.cookie,
                    referer = headers.referer,
                    userAgent = headers.userAgent,
                    customHeadersJson = headers.customHeadersJson,
                    downloadType = DownloadType.DIRECT,
                    audioPlaylistUrl = YtDlpDirectFormatDescriptor.encode(plan.format.formatId),
                    sourcePageUrl = sourcePageUrl.takeIf { it.isNotBlank() },
                    category = category
                )
                if (YtDlpExtractor.isTikTokHost(sourcePageUrl) || TikTokMediaCandidate.isTikTokHost(plan.url)) {
                    YtDlpExtractor.logTikTokDebug(
                        "Enqueuer: created DIRECT task#$id formatId=${plan.format.formatId} " +
                            "ext=${plan.ext} sourceHost=${YtDlpExtractor.hostOf(sourcePageUrl)} " +
                            "urlHost=${YtDlpExtractor.hostOf(plan.url)} hasCookie=${!headers.cookie.isNullOrBlank()} " +
                            "hasReferer=${!headers.referer.isNullOrBlank()} startImmediately=$startImmediately"
                    )
                }
                id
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
                    audioHeaders = audioHeaders,
                    videoFormatId = plan.videoFormat.formatId,
                    audioFormatId = plan.audioFormat.formatId
                )
                val id = repository.createTask(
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
                if (YtDlpExtractor.isTikTokHost(sourcePageUrl) || TikTokMediaCandidate.isTikTokHost(plan.videoUrl)) {
                    YtDlpExtractor.logTikTokDebug(
                        "Enqueuer: created PAIRED_STREAM task#$id videoFmt=${plan.videoFormat.formatId} " +
                            "audioFmt=${plan.audioFormat.formatId} sourceHost=${YtDlpExtractor.hostOf(sourcePageUrl)} " +
                            "videoHost=${YtDlpExtractor.hostOf(plan.videoUrl)} audioHost=${YtDlpExtractor.hostOf(plan.audioUrl)} " +
                            "hasCookie=${!videoHeaders.cookie.isNullOrBlank()} startImmediately=$startImmediately"
                    )
                }
                id
            }
        }

        if (startImmediately) {
            DownloadForegroundService.startOrResume(appContext, taskId)
        } else {
            repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)
        }
        taskId
    }

    override suspend fun enqueueSingleVideoScheduled(
        plan: ResolvedDownloadPlan,
        sourcePageUrl: String,
        scheduleConfig: DownloadScheduleConfig
    ): Result<Long> = enqueueSingleVideo(
        plan = plan,
        sourcePageUrl = sourcePageUrl,
        startImmediately = false
    ).mapCatching { taskId ->
        repository.updateTaskSchedule(
            taskId = taskId,
            scheduledAt = scheduleConfig.scheduledAtMs,
            scheduleEndAt = scheduleConfig.scheduleEndAtMs,
            scheduleConstraints = scheduleConfig.constraintsMask
        )
        ScheduledDownloadWorker.scheduleForTasks(
            context = appContext,
            scopeKey = ScheduledDownloadWorker.taskScopeKey(taskId),
            taskIds = listOf(taskId),
            config = scheduleConfig
        )
        taskId
    }

    override suspend fun enqueuePlaylistItems(
        items: List<ExtractedPlaylistItem>,
        preset: MediaQualityPreset,
        headers: Map<String, String>,
        startImmediately: Boolean
    ): Result<Int> = enqueuePlaylistItems(
        items = items,
        preset = preset,
        headers = headers,
        startImmediately = startImmediately,
        playlistTitle = null
    )

    override suspend fun enqueuePlaylistItems(
        items: List<ExtractedPlaylistItem>,
        preset: MediaQualityPreset,
        headers: Map<String, String>,
        startImmediately: Boolean,
        playlistTitle: String?
    ): Result<Int> = enqueuePlaylistItemsInternal(
        items = items,
        preset = preset,
        headers = headers,
        startImmediately = startImmediately,
        playlistTitle = playlistTitle,
        scheduleConfig = null
    )

    override suspend fun enqueuePlaylistItemsScheduled(
        items: List<ExtractedPlaylistItem>,
        preset: MediaQualityPreset,
        headers: Map<String, String>,
        playlistTitle: String?,
        scheduleConfig: DownloadScheduleConfig
    ): Result<Int> = enqueuePlaylistItemsInternal(
        items = items,
        preset = preset,
        headers = headers,
        startImmediately = false,
        playlistTitle = playlistTitle,
        scheduleConfig = scheduleConfig
    )

    private suspend fun enqueuePlaylistItemsInternal(
        items: List<ExtractedPlaylistItem>,
        preset: MediaQualityPreset,
        headers: Map<String, String>,
        startImmediately: Boolean,
        playlistTitle: String?,
        scheduleConfig: DownloadScheduleConfig?
    ): Result<Int> = runCatching {
        val validItems = items.filter { it.url.trim().isNotEmpty() }
        if (validItems.isEmpty()) return@runCatching 0

        val defaultThreads = settingsRepository.currentSettings.defaultThreadCount
            .coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        val split = PairedStreamTaskEngine.splitHeaders(headers)
        val fallbackExt = if (preset == MediaQualityPreset.AUDIO_ONLY) "m4a" else "mp4"
        val category = if (preset == MediaQualityPreset.AUDIO_ONLY) {
            FileCategory.AUDIO.folderName
        } else {
            FileCategory.VIDEO.folderName
        }

        val shouldGroup = validItems.size >= 2
        val sharedGroupId = if (shouldGroup) java.util.UUID.randomUUID().toString() else null
        val sharedGroupTitle = if (shouldGroup) {
            playlistTitle?.trim()?.takeIf { it.isNotEmpty() } ?: "Playlist"
        } else {
            null
        }

        val createdTaskIds = mutableListOf<Long>()
        validItems.forEachIndexed { idx, item ->
            val cleanUrl = item.url.trim()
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
                category = category,
                groupId = sharedGroupId,
                groupTitle = sharedGroupTitle,
                queueOrder = idx
            )
            if (scheduleConfig != null) {
                repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)
                repository.updateTaskSchedule(
                    taskId = taskId,
                    scheduledAt = scheduleConfig.scheduledAtMs,
                    scheduleEndAt = scheduleConfig.scheduleEndAtMs,
                    scheduleConstraints = scheduleConfig.constraintsMask
                )
            } else if (!startImmediately) {
                repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)
            }
            createdTaskIds += taskId
        }

        if (scheduleConfig != null && createdTaskIds.isNotEmpty()) {
            val scopeKey = if (sharedGroupId != null) {
                ScheduledDownloadWorker.groupScopeKey(sharedGroupId)
            } else {
                ScheduledDownloadWorker.taskScopeKey(createdTaskIds.first())
            }
            ScheduledDownloadWorker.scheduleForTasks(
                context = appContext,
                scopeKey = scopeKey,
                taskIds = createdTaskIds,
                config = scheduleConfig
            )
        } else if (startImmediately && createdTaskIds.isNotEmpty()) {
            DownloadForegroundService.dispatchQueue(appContext)
        }
        createdTaskIds.size
    }

    override suspend fun enqueuePhotoGalleryItems(
        gallery: PhotoGalleryResult,
        selectedItems: List<ExtractedPhotoItem>,
        startImmediately: Boolean
    ): Result<Int> = runCatching {
        val validItems = selectedItems.filter { it.imageUrl.trim().isNotEmpty() }
        if (validItems.isEmpty()) return@runCatching 0

        val defaultThreads = settingsRepository.currentSettings.defaultThreadCount
            .coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        val split = PairedStreamTaskEngine.splitHeaders(gallery.httpHeaders)
        val sourcePage = gallery.webpageUrl.takeIf { it.isNotBlank() }

        val shouldGroup = validItems.size >= 2
        val sharedGroupId = if (shouldGroup) java.util.UUID.randomUUID().toString() else null
        val sharedGroupTitle = if (shouldGroup) {
            com.sdm.speeddownloadmanager.ui.DownloadGroupingPolicy.resolveGalleryGroupTitle(gallery)
        } else {
            null
        }

        var created = 0
        validItems.forEachIndexed { idx, item ->
            val cleanUrl = item.imageUrl.trim()
            val fileName = PhotoGalleryHtmlParser.buildGalleryItemFileName(
                gallery = gallery,
                item = item,
                oneBasedIndex = idx + 1
            )
            val category = if (item.isVideo) {
                FileCategory.VIDEO.folderName
            } else {
                FileCategory.IMAGES.folderName
            }
            val taskId = repository.createTask(
                url = cleanUrl,
                customFileName = fileName,
                threadCount = defaultThreads,
                cookie = split.cookie,
                referer = split.referer,
                userAgent = split.userAgent,
                customHeadersJson = split.customHeadersJson,
                downloadType = DownloadType.DIRECT,
                sourcePageUrl = sourcePage,
                category = category,
                groupId = sharedGroupId,
                groupTitle = sharedGroupTitle,
                queueOrder = idx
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

    override suspend fun enqueueGalleryBackgroundAudio(
        gallery: PhotoGalleryResult,
        audio: ExtractedAudioItem,
        startImmediately: Boolean
    ): Result<Long> = runCatching {
        val cleanUrl = audio.url.trim()
        require(cleanUrl.isNotEmpty()) { "Background audio URL must not be blank" }

        val defaultThreads = settingsRepository.currentSettings.defaultThreadCount
            .coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        val mergedHeaders = YtDlpJsonParser.mergeHttpHeaders(gallery.httpHeaders, audio.httpHeaders)
        val split = PairedStreamTaskEngine.splitHeaders(mergedHeaders)
        val fileName = PhotoGalleryHtmlParser.buildGalleryAudioFileName(gallery, audio)

        val taskId = repository.createTask(
            url = cleanUrl,
            customFileName = fileName,
            threadCount = defaultThreads,
            cookie = split.cookie,
            referer = split.referer,
            userAgent = split.userAgent,
            customHeadersJson = split.customHeadersJson,
            downloadType = DownloadType.DIRECT,
            sourcePageUrl = gallery.webpageUrl.takeIf { it.isNotBlank() },
            category = FileCategory.AUDIO.folderName
        )

        if (startImmediately) {
            DownloadForegroundService.startOrResume(appContext, taskId)
        } else {
            repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, errorMessage = null)
        }
        taskId
    }

    override suspend fun downloadSubtitleTrack(
        track: ExtractedSubtitleTrack,
        videoNameOrTitle: String,
        headers: Map<String, String>,
        sourcePageUrl: String
    ): Result<ExportedSubtitleResult> = runCatching {
        val cleanUrl = track.url.trim()
        require(
            cleanUrl.startsWith("http://", ignoreCase = true) ||
                cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            "Subtitle URL must be HTTP or HTTPS"
        }

        val exporter = fileExporter ?: FileExporter(settingsRepository)
        val client = clientProvider?.invoke()
            ?: throw IOException("Network client unavailable for subtitle download")

        val srtFileName = YtDlpJsonParser.buildSubtitleFileName(
            videoNameOrTitle = videoNameOrTitle,
            languageCode = track.languageCode
        )

        withContext(Dispatchers.IO) {
            val split = PairedStreamTaskEngine.splitHeaders(headers)
            val effectiveUa = split.userAgent?.trim().takeUnless { it.isNullOrEmpty() }
                ?: BrowserUserAgentProvider.getMobileUserAgent()
            val reqBuilder = Request.Builder()
                .url(cleanUrl)
                .get()
                .header("User-Agent", effectiveUa)
            split.cookie?.trim()?.takeIf { it.isNotEmpty() }?.let {
                reqBuilder.header("Cookie", it)
            }
            val effectiveReferer = split.referer?.trim().takeUnless { it.isNullOrEmpty() }
                ?: sourcePageUrl.trim().takeIf {
                    it.startsWith("http://", ignoreCase = true) ||
                        it.startsWith("https://", ignoreCase = true)
                }
            if (effectiveReferer != null) {
                reqBuilder.header("Referer", effectiveReferer)
            }

            val rawSubtitleBody = client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}")
                }
                val body = response.body ?: throw IOException("Empty subtitle response")
                val bytes = body.bytes()
                if (bytes.isEmpty()) {
                    throw IOException("Empty subtitle response")
                }
                if (bytes.size > MAX_SUBTITLE_BYTES) {
                    throw IOException("Subtitle file too large")
                }
                bytes.toString(Charsets.UTF_8)
            }

            val isVtt = track.ext.equals("vtt", ignoreCase = true) ||
                rawSubtitleBody.removePrefix("\uFEFF").trimStart().startsWith("WEBVTT", ignoreCase = true)
            val finalSrtText = if (isVtt) {
                val converted = SubtitleConverter.convertVttToSrt(rawSubtitleBody)
                if (converted.isBlank()) {
                    throw IOException("No valid subtitle cues found")
                }
                converted
            } else {
                rawSubtitleBody.removePrefix("\uFEFF").trim().also {
                    if (it.isEmpty()) throw IOException("No valid subtitle cues found")
                }
            }

            val tempDir = exporter.getTempDownloadsDir(appContext)
            val tempFile = File(tempDir, "sub_${System.nanoTime()}_$srtFileName")
            try {
                tempFile.writeBytes(finalSrtText.toByteArray(Charsets.UTF_8))
                val exportInfo = exporter.exportToPublicDownloads(
                    context = appContext,
                    tempFile = tempFile,
                    fileName = srtFileName,
                    mimeType = "application/x-subrip"
                )
                val displayPath = FileExporter.resolveExportedDisplayPath(
                    context = appContext,
                    exportedUriString = exportInfo.uriString,
                    storedRelativePath = exportInfo.actualRelativePath,
                    storedFileName = exportInfo.actualFileName
                )
                ExportedSubtitleResult(
                    fileName = exportInfo.actualFileName,
                    displayPath = displayPath
                )
            } finally {
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }

    private companion object {
        const val MAX_SUBTITLE_BYTES = 10 * 1024 * 1024 // 10 MB safety cap
    }
}
