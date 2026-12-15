package com.sdm.speeddownloadmanager.engine.hls

import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class HlsPlaylistParser(
    private val okHttpClient: OkHttpClient,
    private val clientProvider: (() -> OkHttpClient)? = null
) {

    private fun resolveBaseClient(): OkHttpClient = clientProvider?.invoke() ?: okHttpClient

    private fun resolveShortTimeoutClient(): OkHttpClient {
        return resolveBaseClient().newBuilder()
            .connectTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    suspend fun inspect(
        url: String,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeaders: Map<String, String> = emptyMap(),
        includeMetrics: Boolean = true,
        knownBandwidthBps: Long? = null,
        knownAverageBandwidthBps: Long? = null
    ): HlsInspectionResult = withContext(Dispatchers.IO) {
        val (resolvedBaseUrl, body) = fetchPlaylistText(
            client = resolveBaseClient(),
            url = url,
            cookie = cookie,
            referer = referer,
            userAgent = userAgent,
            customHeaders = customHeaders
        )

        when (val parsed = parsePlaylist(resolvedBaseUrl, body)) {
            is HlsInspectionResult.MasterPlaylist -> {
                if (!includeMetrics) return@withContext parsed
                enrichMasterPlaylistWithDurationAndSizes(
                    master = parsed,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = customHeaders
                )
            }

            is HlsInspectionResult.MediaPlaylist -> {
                if (!includeMetrics || parsed.isLiveStream || parsed.segments.isEmpty()) {
                    return@withContext parsed.copy(
                        resolutionHint = parsed.resolutionHint ?: extractResolutionHintFromUrl(parsed.playlistUrl)
                    )
                }
                val metrics = estimateMediaPlaylistMetrics(
                    playlist = parsed,
                    knownBandwidthBps = knownBandwidthBps,
                    knownAverageBandwidthBps = knownAverageBandwidthBps,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = customHeaders
                )
                parsed.copy(
                    totalDurationSeconds = metrics.totalDurationSeconds,
                    estimatedSizeBytes = metrics.estimatedSizeBytes,
                    isEstimatedSize = metrics.isEstimatedSize,
                    resolutionHint = metrics.resolutionHint
                )
            }
        }
    }

    suspend fun resolveMediaPlaylist(
        url: String,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeaders: Map<String, String> = emptyMap()
    ): HlsInspectionResult.MediaPlaylist = withContext(Dispatchers.IO) {
        when (val result = inspect(url, cookie, referer, userAgent, customHeaders, includeMetrics = false)) {
            is HlsInspectionResult.MediaPlaylist -> result
            is HlsInspectionResult.MasterPlaylist -> {
                val bestVariant = result.variants.firstOrNull()
                    ?: throw IOException("Master playlist HLS tidak memiliki varian stream yang valid")
                AppLog.d(
                    DEBUG_TAG,
                    "resolveMediaPlaylist auto-selected highest variant: ${bestVariant.label} (${bestVariant.url})"
                )
                when (val subResult = inspect(bestVariant.url, cookie, referer, userAgent, customHeaders, includeMetrics = false)) {
                    is HlsInspectionResult.MediaPlaylist -> subResult
                    is HlsInspectionResult.MasterPlaylist ->
                        throw IOException("Playlist HLS bersarang terlalu dalam (nested master playlist)")
                }
            }
        }
    }

    suspend fun resolveMediaPlaylists(
        url: String,
        explicitAudioPlaylistUrl: String? = null,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeaders: Map<String, String> = emptyMap()
    ): HlsResolvedPlaylists = withContext(Dispatchers.IO) {
        val (videoPlaylist, resolvedAudioUrl) = when (
            val result = inspect(url, cookie, referer, userAgent, customHeaders, includeMetrics = false)
        ) {
            is HlsInspectionResult.MediaPlaylist -> {
                result to explicitAudioPlaylistUrl?.trim()?.takeIf { it.isNotEmpty() }
            }

            is HlsInspectionResult.MasterPlaylist -> {
                val bestVariant = result.variants.firstOrNull()
                    ?: throw IOException("Master playlist HLS tidak memiliki varian stream yang valid")
                val audioUrl = explicitAudioPlaylistUrl?.trim()?.takeIf { it.isNotEmpty() }
                    ?: bestVariant.audioPlaylistUrl
                AppLog.d(
                    DEBUG_TAG,
                    "resolveMediaPlaylists auto-selected highest variant: ${bestVariant.label} " +
                        "(video=${bestVariant.url}, audio=$audioUrl)"
                )
                val subVideo = when (
                    val subResult = inspect(bestVariant.url, cookie, referer, userAgent, customHeaders, includeMetrics = false)
                ) {
                    is HlsInspectionResult.MediaPlaylist -> subResult
                    is HlsInspectionResult.MasterPlaylist ->
                        throw IOException("Playlist HLS bersarang terlalu dalam (nested master playlist)")
                }
                subVideo to audioUrl
            }
        }

        val audioPlaylist = if (
            !resolvedAudioUrl.isNullOrBlank() &&
            resolvedAudioUrl != videoPlaylist.playlistUrl
        ) {
            try {
                val parsedAudio = resolveMediaPlaylist(
                    url = resolvedAudioUrl,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    customHeaders = customHeaders
                )
                if (parsedAudio.segments.isEmpty()) {
                    throw IOException("Audio playlist HLS tidak memiliki segmen ($resolvedAudioUrl)")
                }
                when {
                    parsedAudio.isLiveStream && videoPlaylist.isLiveStream -> null
                    parsedAudio.isLiveStream -> {
                        // Some CDNs omit #EXT-X-ENDLIST on the companion audio playlist while video is VOD;
                        // keep all audio segments instead of silently dropping audio.
                        parsedAudio.copy(isLiveStream = false)
                    }
                    else -> parsedAudio
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w(
                    DEBUG_TAG,
                    "resolveMediaPlaylists: gagal memuat audio playlist terpisah ($resolvedAudioUrl): ${e.message}"
                )
                throw IOException("Gagal memuat playlist audio HLS: ${e.message}", e)
            }
        } else {
            null
        }

        HlsResolvedPlaylists(
            videoPlaylist = videoPlaylist,
            audioPlaylist = audioPlaylist,
            audioPlaylistUrl = audioPlaylist?.playlistUrl ?: resolvedAudioUrl
        )
    }

    suspend fun estimateMediaPlaylistMetrics(
        playlist: HlsInspectionResult.MediaPlaylist,
        knownBandwidthBps: Long? = null,
        knownAverageBandwidthBps: Long? = null,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeaders: Map<String, String> = emptyMap(),
        samplePercentiles: DoubleArray = DEFAULT_SAMPLE_PERCENTILES
    ): HlsMediaMetrics = withContext(Dispatchers.IO) {
        val totalDuration = playlist.segments
            .sumOf { it.durationSeconds.coerceAtLeast(0.0) }
            .takeIf { it > 0.0 }
            ?: playlist.totalDurationSeconds.coerceAtLeast(0.0)

        val resolutionHint = playlist.resolutionHint ?: extractResolutionHintFromUrl(playlist.playlistUrl)

        if (playlist.isLiveStream || totalDuration <= 0.0 || playlist.segments.isEmpty()) {
            return@withContext HlsMediaMetrics(
                totalDurationSeconds = totalDuration,
                estimatedSizeBytes = null,
                resolutionHint = resolutionHint,
                isEstimatedSize = true
            )
        }

        // 1. Exact size from #EXT-X-BYTERANGE (plus #EXT-X-MAP if present)
        val allSegmentsHaveByteRange = playlist.segments.all { (it.byteRangeLength ?: 0L) > 0L }
        if (allSegmentsHaveByteRange) {
            var exactTotalBytes = playlist.segments.sumOf { it.byteRangeLength ?: 0L }
            val uniqueInitSegments = playlist.segments
                .mapNotNull { seg ->
                    seg.initSegmentUrl?.takeIf { it.isNotBlank() }?.let { url ->
                        url to seg.initSegmentByteRangeLength
                    }
                }
                .distinct()

            for ((initUrl, initRangeLen) in uniqueInitSegments) {
                currentCoroutineContext().ensureActive()
                exactTotalBytes += if (initRangeLen != null && initRangeLen > 0L) {
                    initRangeLen
                } else {
                    probeContentLengthWithFallback(
                        url = initUrl,
                        cookie = cookie,
                        referer = referer,
                        userAgent = userAgent,
                        customHeaders = customHeaders
                    ) ?: 0L
                }
            }

            if (exactTotalBytes > 0L) {
                return@withContext HlsMediaMetrics(
                    totalDurationSeconds = totalDuration,
                    estimatedSizeBytes = exactTotalBytes,
                    resolutionHint = resolutionHint,
                    isEstimatedSize = false
                )
            }
        }

        // 2. Primary estimation: Multi-point parallel HEAD (with GET Range: bytes=0-0 fallback) sampling
        val sampleSegments = selectSampleIndices(playlist.segments.size, samplePercentiles)
            .map { playlist.segments[it] }
            .filter { it.durationSeconds > 0.0 }

        val validSamples = if (sampleSegments.isNotEmpty()) {
            coroutineScope {
                sampleSegments.map { segment ->
                    async(Dispatchers.IO) {
                        currentCoroutineContext().ensureActive()
                        val length = probeContentLengthWithFallback(
                            url = segment.url,
                            cookie = cookie,
                            referer = referer,
                            userAgent = userAgent,
                            customHeaders = customHeaders
                        )
                        if (length != null && length > 0L) {
                            length to segment.durationSeconds
                        } else {
                            null
                        }
                    }
                }.awaitAll().filterNotNull()
            }
        } else {
            emptyList()
        }

        val minRequiredSamples = if (sampleSegments.size >= 2) 2 else 1
        val sampledBytes = if (validSamples.size >= minRequiredSamples) {
            val sumSampleBytes = validSamples.sumOf { it.first }
            val sumSampleDuration = validSamples.sumOf { it.second }
            if (sumSampleBytes > 0L && sumSampleDuration > 0.0) {
                val avgBytesPerSec = sumSampleBytes.toDouble() / sumSampleDuration
                (avgBytesPerSec * totalDuration).toLong().takeIf { it > 0L }
            } else {
                null
            }
        } else {
            null
        }

        // 3. Fallback when sampling fails: AVERAGE-BANDWIDTH, or BANDWIDTH * 0.75 conservative VBR factor
        val finalEstimatedBytes = sampledBytes ?: computeBandwidthFallbackBytes(
            totalDurationSeconds = totalDuration,
            knownAverageBandwidthBps = knownAverageBandwidthBps,
            knownBandwidthBps = knownBandwidthBps
        )

        HlsMediaMetrics(
            totalDurationSeconds = totalDuration,
            estimatedSizeBytes = finalEstimatedBytes,
            resolutionHint = resolutionHint,
            isEstimatedSize = true
        )
    }

    private suspend fun enrichMasterPlaylistWithDurationAndSizes(
        master: HlsInspectionResult.MasterPlaylist,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): HlsInspectionResult.MasterPlaylist {
        if (master.variants.isEmpty()) return master

        val semaphore = Semaphore(permits = MASTER_VARIANT_PROBE_CONCURRENCY)
        val samplePercentiles = if (master.variants.size > 3) {
            COMPACT_SAMPLE_PERCENTILES
        } else {
            DEFAULT_SAMPLE_PERCENTILES
        }

        val probeResults = coroutineScope {
            master.variants.map { variant ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        probeVariantMetrics(
                            variant = variant,
                            cookie = cookie,
                            referer = referer,
                            userAgent = userAgent,
                            customHeaders = customHeaders,
                            samplePercentiles = samplePercentiles
                        )
                    }
                }
            }.awaitAll()
        }

        val resolvedDuration = probeResults
            .firstOrNull { it.metrics != null && !it.isLiveStream && it.metrics.totalDurationSeconds > 0.0 }
            ?.metrics
            ?.totalDurationSeconds

        val isLiveStream = probeResults.any { it.isLiveStream } && resolvedDuration == null

        val enrichedVariants = master.variants.zip(probeResults).map { (variant, result) ->
            val inferredHeight = variant.height
                ?: result.metrics?.resolutionHint?.removeSuffix("p")?.toIntOrNull()
            val updatedLabel = if (inferredHeight != null && variant.height == null) {
                HlsVariant.buildLabel(
                    resolution = variant.resolution,
                    height = inferredHeight,
                    bandwidth = variant.bandwidth,
                    averageBandwidth = variant.averageBandwidth
                )
            } else {
                variant.label
            }
            when {
                isLiveStream || result.isLiveStream -> {
                    variant.copy(
                        height = inferredHeight,
                        label = updatedLabel,
                        durationSeconds = null,
                        estimatedSizeBytes = null,
                        isEstimatedSize = true,
                        probeSegment = result.probeSegment
                    )
                }

                result.metrics != null -> {
                    variant.copy(
                        height = inferredHeight,
                        label = updatedLabel,
                        durationSeconds = result.metrics.totalDurationSeconds.takeIf { it > 0.0 }
                            ?: resolvedDuration,
                        estimatedSizeBytes = result.metrics.estimatedSizeBytes,
                        isEstimatedSize = result.metrics.isEstimatedSize,
                        probeSegment = result.probeSegment
                    )
                }

                resolvedDuration != null -> {
                    val fallbackBytes = computeBandwidthFallbackBytes(
                        totalDurationSeconds = resolvedDuration,
                        knownAverageBandwidthBps = variant.averageBandwidth,
                        knownBandwidthBps = variant.bandwidth
                    )
                    variant.copy(
                        height = inferredHeight,
                        label = updatedLabel,
                        durationSeconds = resolvedDuration,
                        estimatedSizeBytes = fallbackBytes,
                        isEstimatedSize = true,
                        probeSegment = result.probeSegment
                    )
                }

                else -> variant.copy(
                    height = inferredHeight,
                    label = updatedLabel,
                    probeSegment = result.probeSegment
                )
            }
        }

        return master.copy(
            variants = enrichedVariants,
            totalDurationSeconds = if (!isLiveStream) resolvedDuration else null,
            isLiveStream = isLiveStream
        )
    }

    private suspend fun probeVariantMetrics(
        variant: HlsVariant,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap(),
        samplePercentiles: DoubleArray
    ): VariantProbeResult {
        val sampledMedia = try {
            val (subBaseUrl, subBody) = fetchPlaylistText(
                client = resolveShortTimeoutClient(),
                url = variant.url,
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                customHeaders = customHeaders
            )
            parsePlaylist(subBaseUrl, subBody) as? HlsInspectionResult.MediaPlaylist
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.d(
                DEBUG_TAG,
                "HlsPlaylistParser: probing varian ${variant.label} gagal (${e.message})"
            )
            null
        } ?: return VariantProbeResult(metrics = null, isLiveStream = false)

        val firstSegment = sampledMedia.segments.firstOrNull()
        if (sampledMedia.isLiveStream) {
            return VariantProbeResult(
                metrics = null,
                isLiveStream = true,
                probeSegment = firstSegment
            )
        }

        val metrics = estimateMediaPlaylistMetrics(
            playlist = sampledMedia,
            knownBandwidthBps = variant.bandwidth,
            knownAverageBandwidthBps = variant.averageBandwidth,
            cookie = cookie,
            referer = referer,
            userAgent = userAgent,
            customHeaders = customHeaders,
            samplePercentiles = samplePercentiles
        )
        return VariantProbeResult(
            metrics = metrics,
            isLiveStream = false,
            probeSegment = firstSegment
        )
    }

    private fun selectSampleIndices(
        segmentCount: Int,
        percentiles: DoubleArray
    ): List<Int> {
        if (segmentCount <= 0) return emptyList()
        if (segmentCount == 1) return listOf(0)
        if (segmentCount == 2) return listOf(0, 1)

        // Avoid index 0 (intro) and last index (outro) because they often skew average bitrate
        val minIdx = 1
        val maxIdx = segmentCount - 2
        val indices = LinkedHashSet<Int>()

        for (p in percentiles) {
            val rawIndex = (p * (segmentCount - 1)).roundToInt()
            indices.add(rawIndex.coerceIn(minIdx, maxIdx))
        }
        if (indices.size < 2 && maxIdx > minIdx) {
            indices.add(minIdx)
            indices.add(maxIdx)
        }
        return indices.sorted()
    }

    private fun computeBandwidthFallbackBytes(
        totalDurationSeconds: Double,
        knownAverageBandwidthBps: Long?,
        knownBandwidthBps: Long?
    ): Long? {
        if (totalDurationSeconds <= 0.0) return null
        return when {
            knownAverageBandwidthBps != null && knownAverageBandwidthBps > 0L ->
                ((knownAverageBandwidthBps / 8.0) * totalDurationSeconds)
                    .toLong()
                    .takeIf { it > 0L }

            knownBandwidthBps != null && knownBandwidthBps > 0L ->
                (((knownBandwidthBps * PEAK_VBR_CORRECTION_FACTOR) / 8.0) * totalDurationSeconds)
                    .toLong()
                    .takeIf { it > 0L }

            else -> null
        }
    }

    private suspend fun probeContentLengthWithFallback(
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Long? {
        val headLength = probeContentLengthHead(
            url = url,
            cookie = cookie,
            referer = referer,
            userAgent = userAgent,
            customHeaders = customHeaders
        )
        if (headLength != null && headLength > 0L) {
            return headLength
        }
        return probeContentLengthRangeZero(
            url = url,
            cookie = cookie,
            referer = referer,
            userAgent = userAgent,
            customHeaders = customHeaders
        )
    }

    private suspend fun probeContentLengthHead(
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Long? {
        currentCoroutineContext().ensureActive()

        val request = Request.Builder()
            .url(url.trim())
            .head()
            .applySessionHeaders(cookie, referer, userAgent, customHeaders)
            .build()

        val call = resolveShortTimeoutClient().newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }

        return try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                if (!response.isSuccessful) return@use null
                response.header("Content-Length")
                    ?.trim()
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.d(DEBUG_TAG, "HEAD probe segmen gagal ($url): ${e.message}")
            null
        } finally {
            cancelHandle.dispose()
        }
    }

    private suspend fun probeContentLengthRangeZero(
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Long? {
        currentCoroutineContext().ensureActive()

        val request = Request.Builder()
            .url(url.trim())
            .get()
            .applySessionHeaders(cookie, referer, userAgent, customHeaders)
            .header("Range", "bytes=0-0")
            .build()

        val call = resolveShortTimeoutClient().newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }

        return try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                when (response.code) {
                    206 -> parseTotalFromContentRange(response.header("Content-Range"))
                    200 -> response.header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it > 0L }
                    else -> null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.d(DEBUG_TAG, "Range 0-0 probe segmen gagal ($url): ${e.message}")
            null
        } finally {
            cancelHandle.dispose()
        }
    }

    private fun parseTotalFromContentRange(contentRange: String?): Long? {
        if (contentRange.isNullOrBlank()) return null
        val totalPart = contentRange.substringAfter('/', "").trim()
        if (totalPart.isEmpty() || totalPart == "*") return null
        return totalPart.toLongOrNull()?.takeIf { it > 0L }
    }

    private data class VariantProbeResult(
        val metrics: HlsMediaMetrics?,
        val isLiveStream: Boolean,
        val probeSegment: HlsSegmentInfo? = null
    )

    private suspend fun fetchPlaylistText(
        client: OkHttpClient,
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Pair<HttpUrl, String> {
        currentCoroutineContext().ensureActive()

        val requestBuilder = Request.Builder()
            .url(url.trim())
            .get()
            .header("Accept", "application/vnd.apple.mpegurl, application/x-mpegURL, */*")
            .applySessionHeaders(cookie, referer, userAgent, customHeaders)

        val call = client.newCall(requestBuilder.build())
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }

        return try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()

                if (!response.isSuccessful) {
                    val code = response.code
                    if (code == 401 || code == 403 || code == 404 || code == 410) {
                        throw IOException("Playlist HLS tidak dapat diakses (HTTP $code). Tautan mungkin kedaluwarsa atau memerlukan login.")
                    }
                    throw IOException("Gagal memuat playlist HLS (HTTP $code)")
                }

                val responseBody = response.body?.string()
                    ?: throw IOException("Respons playlist HLS kosong")

                val finalUrl = response.request.url
                finalUrl to responseBody
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            cancelHandle.dispose()
        }
    }

    internal fun parsePlaylist(
        baseUrl: HttpUrl,
        content: String
    ): HlsInspectionResult {
        val rawLines = content
            .removePrefix("\uFEFF")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        val hasM3uHeader = rawLines.any { it.startsWith("#EXTM3U") }
        val hasHlsTags = rawLines.any {
            it.startsWith("#EXT-X-STREAM-INF") || it.startsWith("#EXTINF")
        }
        if (!hasM3uHeader && !hasHlsTags) {
            throw IOException("Tautan bukan playlist HLS (.m3u8) yang valid")
        }

        val isMaster = rawLines.any { it.startsWith("#EXT-X-STREAM-INF") }
        return if (isMaster) {
            parseMasterPlaylist(baseUrl, rawLines)
        } else {
            parseMediaPlaylist(baseUrl, rawLines)
        }
    }

    private fun parseMasterPlaylist(
        baseUrl: HttpUrl,
        lines: List<String>
    ): HlsInspectionResult.MasterPlaylist {
        val rawVariants = mutableListOf<HlsVariant>()
        val audioRenditions = mutableListOf<HlsAudioRendition>()
        val subtitleRenditions = mutableListOf<HlsSubtitleRendition>()
        val seenUrls = hashSetOf<String>()

        var pendingStreamInf: Map<String, String>? = null

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttributeList(line.substringAfter("#EXT-X-MEDIA:"))
                    val mediaType = attrs["TYPE"]?.uppercase(Locale.US)?.trim()
                    if (mediaType == "AUDIO") {
                        val groupId = attrs["GROUP-ID"]?.trim().orEmpty()
                        val name = attrs["NAME"]?.trim().orEmpty()
                        val language = attrs["LANGUAGE"]?.trim()?.takeIf { it.isNotEmpty() }
                        val isDefault = attrs["DEFAULT"]?.equals("YES", ignoreCase = true) == true
                        val autoSelect = attrs["AUTOSELECT"]?.equals("YES", ignoreCase = true) == true
                        val uri = attrs["URI"]?.let { resolveRelativeUrl(baseUrl, it) }
                        if (groupId.isNotEmpty()) {
                            audioRenditions.add(
                                HlsAudioRendition(
                                    groupId = groupId,
                                    name = name.ifEmpty { language ?: groupId },
                                    language = language,
                                    isDefault = isDefault,
                                    autoSelect = autoSelect,
                                    uri = uri
                                )
                            )
                        }
                    } else if (mediaType == "SUBTITLES") {
                        val groupId = attrs["GROUP-ID"]?.trim().orEmpty()
                        val name = attrs["NAME"]?.trim().orEmpty()
                        val language = attrs["LANGUAGE"]?.trim()?.takeIf { it.isNotEmpty() }
                        val isDefault = attrs["DEFAULT"]?.equals("YES", ignoreCase = true) == true
                        val autoSelect = attrs["AUTOSELECT"]?.equals("YES", ignoreCase = true) == true
                        val uri = attrs["URI"]?.let { resolveRelativeUrl(baseUrl, it) }
                        if (!uri.isNullOrBlank()) {
                            subtitleRenditions.add(
                                HlsSubtitleRendition(
                                    groupId = groupId,
                                    name = name.ifEmpty { language ?: groupId.ifEmpty { "Subtitle" } },
                                    language = language,
                                    isDefault = isDefault,
                                    autoSelect = autoSelect,
                                    uri = uri
                                )
                            )
                        }
                    }
                }

                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    val attrString = line.substringAfter("#EXT-X-STREAM-INF:")
                    pendingStreamInf = parseAttributeList(attrString)
                }

                line.startsWith("#") -> {
                    // Other directive/comment; keep pendingStreamInf until URI line arrives
                }

                pendingStreamInf != null -> {
                    val attrs = pendingStreamInf
                    pendingStreamInf = null

                    val resolvedUrl = resolveRelativeUrl(baseUrl, line) ?: continue
                    if (!seenUrls.add(resolvedUrl)) continue

                    val parsedBandwidth = attrs["BANDWIDTH"]?.toLongOrNull()?.takeIf { it > 0L }
                    val averageBandwidth = attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()?.takeIf { it > 0L }
                    val bandwidth = parsedBandwidth ?: averageBandwidth ?: 0L
                    val resolution = attrs["RESOLUTION"]?.trim()?.takeIf { it.isNotEmpty() }
                    val (parsedWidth, parsedHeight) = parseResolution(resolution)
                    val inferredHeight = parsedHeight ?: extractResolutionHeightFromUrl(resolvedUrl)
                    val codecs = attrs["CODECS"]?.trim()?.takeIf { it.isNotEmpty() }
                    val frameRate = attrs["FRAME-RATE"]?.toDoubleOrNull()
                    val audioGroupId = attrs["AUDIO"]?.trim()?.takeIf { it.isNotEmpty() }

                    val label = HlsVariant.buildLabel(
                        resolution = resolution,
                        height = inferredHeight,
                        bandwidth = bandwidth,
                        averageBandwidth = averageBandwidth
                    )

                    rawVariants.add(
                        HlsVariant(
                            url = resolvedUrl,
                            resolution = resolution,
                            width = parsedWidth,
                            height = inferredHeight,
                            bandwidth = bandwidth,
                            averageBandwidth = averageBandwidth,
                            codecs = codecs,
                            frameRate = frameRate,
                            label = label,
                            audioGroupId = audioGroupId
                        )
                    )
                }
            }
        }

        if (rawVariants.isEmpty()) {
            throw IOException("Master playlist tidak berisi tautan kualitas video yang valid")
        }

        // Link default audio playlist URI from matching #EXT-X-MEDIA:TYPE=AUDIO group (may appear anywhere in playlist)
        val hasAnyExplicitAudioGroup = rawVariants.any { !it.audioGroupId.isNullOrBlank() }
        val linkedVariants = rawVariants.map { variant ->
            val matchedAudioUrl = resolveDefaultAudioPlaylistUrl(
                audioGroupId = variant.audioGroupId,
                audioRenditions = audioRenditions,
                variantCodecs = variant.codecs,
                allowFallbackWhenGroupMissing = !hasAnyExplicitAudioGroup
            )
            if (matchedAudioUrl != null) {
                variant.copy(audioPlaylistUrl = matchedAudioUrl)
            } else {
                variant
            }
        }

        if (audioRenditions.isNotEmpty()) {
            val linkedCount = linkedVariants.count { !it.audioPlaylistUrl.isNullOrBlank() }
            AppLog.d(
                DEBUG_TAG,
                "HlsPlaylistParser: menemukan ${audioRenditions.size} audio rendition (#EXT-X-MEDIA), " +
                    "$linkedCount/${linkedVariants.size} varian ditautkan ke audio playlist terpisah"
            )
        }

        // Sort highest resolution & bandwidth first
        val sortedVariants = linkedVariants.sortedWith(
            compareByDescending<HlsVariant> { it.height ?: 0 }
                .thenByDescending { it.width ?: 0 }
                .thenByDescending { it.bandwidth }
        )

        return HlsInspectionResult.MasterPlaylist(
            playlistUrl = baseUrl.toString(),
            variants = sortedVariants,
            audioRenditions = audioRenditions,
            subtitleRenditions = subtitleRenditions.distinctBy { it.uri }
        )
    }

    private fun parseMediaPlaylist(
        baseUrl: HttpUrl,
        lines: List<String>
    ): HlsInspectionResult.MediaPlaylist {
        var mediaSequence = 0L
        var hasEndList = false
        var currentEncryptionMethod = HlsEncryptionMethod.NONE
        var currentKeyUri: String? = null
        var currentIvHex: String? = null
        var currentInitSegmentUrl: String? = null
        var currentInitSegmentByteRangeOffset: Long? = null
        var currentInitSegmentByteRangeLength: Long? = null
        var pendingDuration: Double? = null
        var pendingByteRangeLength: Long? = null
        var pendingByteRangeOffset: Long? = null
        var lastByteRangeUrl: String? = null
        var lastByteRangeEnd: Long? = null
        var totalDuration = 0.0
        var hasEncryptedSegment = false

        val segments = mutableListOf<HlsSegmentInfo>()

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    val seqStr = line.substringAfter("#EXT-X-MEDIA-SEQUENCE:").trim()
                    mediaSequence = seqStr.toLongOrNull() ?: 0L
                }

                line.startsWith("#EXT-X-ENDLIST") -> {
                    hasEndList = true
                }

                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributeList(line.substringAfter("#EXT-X-KEY:"))
                    when (attrs["METHOD"]?.uppercase(Locale.US)?.trim().orEmpty()) {
                        "NONE", "" -> {
                            currentEncryptionMethod = HlsEncryptionMethod.NONE
                            currentKeyUri = null
                            currentIvHex = null
                        }
                        "AES-128" -> {
                            currentEncryptionMethod = HlsEncryptionMethod.AES_128
                            val rawKeyUri = attrs["URI"]
                            currentKeyUri = rawKeyUri?.let { resolveRelativeUrl(baseUrl, it) }
                            currentIvHex = attrs["IV"]?.trim()?.takeIf { it.isNotEmpty() }
                        }
                        else -> {
                            currentEncryptionMethod = HlsEncryptionMethod.UNSUPPORTED
                            currentKeyUri = attrs["URI"]?.let { resolveRelativeUrl(baseUrl, it) }
                            currentIvHex = attrs["IV"]?.trim()?.takeIf { it.isNotEmpty() }
                        }
                    }
                }

                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributeList(line.substringAfter("#EXT-X-MAP:"))
                    val rawMapUri = attrs["URI"]
                    currentInitSegmentUrl = rawMapUri?.let { resolveRelativeUrl(baseUrl, it) }
                    val (mapRangeLen, mapRangeOff) = parseByteRange(attrs["BYTERANGE"])
                    currentInitSegmentByteRangeLength = mapRangeLen
                    currentInitSegmentByteRangeOffset = if (mapRangeLen != null) (mapRangeOff ?: 0L) else null
                }

                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val (len, offset) = parseByteRange(line.substringAfter("#EXT-X-BYTERANGE:"))
                    pendingByteRangeLength = len
                    pendingByteRangeOffset = offset
                }

                line.startsWith("#EXTINF:") -> {
                    val value = line.substringAfter("#EXTINF:").substringBefore(',').trim()
                    pendingDuration = value.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                }

                line.startsWith("#") -> {
                    // Other tags (#EXT-X-TARGETDURATION, #EXT-X-DISCONTINUITY, #EXT-X-VERSION, etc.)
                }

                else -> {
                    // Segment URI line
                    val resolvedUrl = resolveRelativeUrl(baseUrl, line)
                    if (resolvedUrl != null) {
                        val segIndex = segments.size
                        val duration = pendingDuration ?: 0.0
                        totalDuration += duration
                        if (currentEncryptionMethod != HlsEncryptionMethod.NONE) {
                            hasEncryptedSegment = true
                        }
                        val resolvedByteRangeLength = pendingByteRangeLength
                        val resolvedByteRangeOffset = if (resolvedByteRangeLength != null) {
                            pendingByteRangeOffset
                                ?: if (resolvedUrl == lastByteRangeUrl) lastByteRangeEnd else 0L
                        } else {
                            null
                        }
                        if (resolvedByteRangeLength != null && resolvedByteRangeOffset != null) {
                            lastByteRangeUrl = resolvedUrl
                            lastByteRangeEnd = resolvedByteRangeOffset + resolvedByteRangeLength
                        }
                        segments.add(
                            HlsSegmentInfo(
                                index = segIndex,
                                mediaSequence = mediaSequence + segIndex,
                                url = resolvedUrl,
                                durationSeconds = duration,
                                keyUri = currentKeyUri,
                                ivHex = currentIvHex,
                                initSegmentUrl = currentInitSegmentUrl,
                                initSegmentByteRangeOffset = currentInitSegmentByteRangeOffset,
                                initSegmentByteRangeLength = currentInitSegmentByteRangeLength,
                                byteRangeLength = resolvedByteRangeLength,
                                byteRangeOffset = resolvedByteRangeOffset,
                                encryptionMethod = currentEncryptionMethod
                            )
                        )
                    }
                    pendingDuration = null
                    pendingByteRangeLength = null
                    pendingByteRangeOffset = null
                }
            }
        }

        val isLiveStream = !hasEndList
        val hasInitSegment = segments.any { !it.initSegmentUrl.isNullOrBlank() }
        val playlistUrl = baseUrl.toString()

        return HlsInspectionResult.MediaPlaylist(
            playlistUrl = playlistUrl,
            mediaSequence = mediaSequence,
            segments = segments,
            totalDurationSeconds = totalDuration,
            isLiveStream = isLiveStream,
            hasInitSegment = hasInitSegment,
            isEncrypted = hasEncryptedSegment,
            resolutionHint = extractResolutionHintFromUrl(playlistUrl)
        )
    }

    private fun resolveRelativeUrl(baseUrl: HttpUrl, rawReference: String): String? {
        val cleaned = rawReference.trim().trim('"')
        if (cleaned.isEmpty()) return null
        return baseUrl.resolve(cleaned)?.toString()
            ?: cleaned.toHttpUrlOrNull()?.toString()
    }

    private fun parseResolution(resolution: String?): Pair<Int?, Int?> {
        if (resolution.isNullOrBlank()) return null to null
        val parts = resolution.lowercase(Locale.US).split('x')
        if (parts.size != 2) return null to null
        val width = parts[0].trim().toIntOrNull()
        val height = parts[1].trim().toIntOrNull()
        return width to height
    }

    private fun parseByteRange(rawValue: String?): Pair<Long?, Long?> {
        if (rawValue.isNullOrBlank()) return null to null
        val cleaned = rawValue.trim().trim('"')
        val parts = cleaned.split('@')
        val length = parts.getOrNull(0)?.trim()?.toLongOrNull()?.takeIf { it > 0L }
        val offset = parts.getOrNull(1)?.trim()?.toLongOrNull()?.takeIf { it >= 0L }
        return length to offset
    }

    /**
     * Parses RFC 8216 HLS attribute lists, preserving commas inside quoted values (e.g. CODECS="avc1.640028,mp4a.40.2").
     */
    private fun parseAttributeList(input: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var i = 0
        val length = input.length

        while (i < length) {
            while (i < length && (input[i] == ',' || input[i].isWhitespace())) {
                i++
            }
            if (i >= length) break

            val keyStart = i
            while (i < length && input[i] != '=' && input[i] != ',') {
                i++
            }
            if (i >= length || input[i] != '=') {
                continue
            }
            val key = input.substring(keyStart, i).trim().uppercase(Locale.US)
            i++ // skip '='

            if (i >= length) {
                result[key] = ""
                break
            }

            val value = if (input[i] == '"') {
                i++ // skip opening quote
                val valStart = i
                while (i < length && input[i] != '"') {
                    i++
                }
                val extracted = input.substring(valStart, i)
                if (i < length && input[i] == '"') i++ // skip closing quote
                extracted
            } else {
                val valStart = i
                while (i < length && input[i] != ',') {
                    i++
                }
                input.substring(valStart, i).trim()
            }

            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    private fun Request.Builder.applySessionHeaders(
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Request.Builder {
        val sanitizedUserAgent = sanitizeHeaderValue(userAgent)
            ?: BrowserUserAgentProvider.getMobileUserAgent()
        header("User-Agent", sanitizedUserAgent)
        sanitizeHeaderValue(cookie)?.let { header("Cookie", it) }
        sanitizeHeaderValue(referer)?.let { header("Referer", it) }
        CustomHeadersParser.applyToRequestBuilder(this, customHeaders, skipProtectedHeaders = true)
        return this
    }

    private fun sanitizeHeaderValue(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = buildString(raw.length) {
            for (ch in raw.trim()) {
                if (ch == '\t' || ch in '\u0020'..'\u007E') {
                    append(ch)
                }
            }
        }.trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val DEBUG_TAG = "SDM_DEBUG"
        private const val PROBE_TIMEOUT_SECONDS = 5L
        private const val MASTER_VARIANT_PROBE_CONCURRENCY = 4
        private const val PEAK_VBR_CORRECTION_FACTOR = 0.75

        private val DEFAULT_SAMPLE_PERCENTILES = doubleArrayOf(0.15, 0.32, 0.50, 0.68, 0.85)
        private val COMPACT_SAMPLE_PERCENTILES = doubleArrayOf(0.20, 0.50, 0.80)

        private val STANDARD_RES_P_REGEX = Regex(
            pattern = "(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240|144)p(?:$|[^a-z0-9])",
            option = RegexOption.IGNORE_CASE
        )
        private val DIMENSION_RES_REGEX = Regex(
            pattern = "(?:^|[^0-9])(\\d{3,4})[x\\u00D7](\\d{3,4})(?:$|[^0-9])",
            option = RegexOption.IGNORE_CASE
        )
        private val HD_TAG_RES_REGEX = Regex(
            pattern = "(?:^|[^a-z0-9])(?:uhd|fhd|hd|sd)[_-]?(2160|1440|1080|720|540|480|360|240)(?:$|[^0-9])",
            option = RegexOption.IGNORE_CASE
        )

        fun extractResolutionHintFromUrl(url: String): String? {
            val withoutFragment = url.substringBefore('#')
            val cleanPath = withoutFragment.substringBefore('?')
            val rawQuery = withoutFragment.substringAfter('?', "")
            val decodedPath = runCatching { URLDecoder.decode(cleanPath, "UTF-8") }.getOrDefault(cleanPath)
            val fileNamePart = decodedPath.substringAfterLast('/', decodedPath)

            extractResolutionHintFromText(fileNamePart)?.let { return it }
            extractResolutionHintFromText(decodedPath)?.let { return it }
            if (rawQuery.isNotBlank()) {
                val decodedQuery = runCatching { URLDecoder.decode(rawQuery, "UTF-8") }.getOrDefault(rawQuery)
                extractResolutionHintFromText(decodedQuery)?.let { return it }
            }
            return null
        }

        fun extractResolutionHeightFromUrl(url: String): Int? {
            return extractResolutionHintFromUrl(url)?.removeSuffix("p")?.toIntOrNull()
        }

        private fun extractResolutionHintFromText(text: String): String? {
            if (text.isBlank()) return null

            STANDARD_RES_P_REGEX.find(text)?.let { match ->
                return "${match.groupValues[1]}p"
            }
            for (match in DIMENSION_RES_REGEX.findAll(text)) {
                val w = match.groupValues[1].toIntOrNull() ?: continue
                val h = match.groupValues[2].toIntOrNull() ?: continue
                val shortSide = minOf(w, h)
                val longSide = maxOf(w, h)
                if (shortSide in 144..2160 &&
                    longSide in 240..4096 &&
                    longSide.toDouble() / shortSide.toDouble() <= 3.5
                ) {
                    return HlsVariant.formatStandardResolutionLabel(w, h)
                }
            }
            HD_TAG_RES_REGEX.find(text)?.let { match ->
                return "${match.groupValues[1]}p"
            }
            return null
        }

        fun isHlsUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (!trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return false
            }
            val lower = trimmed.lowercase(Locale.US)
            val withoutFragment = lower.substringBefore('#')
            val pathOnly = withoutFragment.substringBefore('?')
            return pathOnly.endsWith(".m3u8") || lower.contains(".m3u8")
        }

        /**
         * Resolves the companion `#EXT-X-MEDIA:TYPE=AUDIO` URI for a video variant:
         * 1. Exact `GROUP-ID` match (preferring `DEFAULT=YES`, then `AUTOSELECT=YES`, then first).
         * 2. Case-insensitive `GROUP-ID` match (same preference order).
         * 3. Fallback to the master's default/first external audio rendition when a variant omits
         *    `AUDIO="..."` on a video-only codec or when no variant in the master specifies `AUDIO=`.
         */
        fun resolveDefaultAudioPlaylistUrl(
            audioGroupId: String?,
            audioRenditions: List<HlsAudioRendition>,
            variantCodecs: String? = null,
            allowFallbackWhenGroupMissing: Boolean = false
        ): String? {
            if (audioRenditions.isEmpty()) return null
            val allWithUri = audioRenditions.filter { !it.uri.isNullOrBlank() }
            if (allWithUri.isEmpty()) return null

            val trimmedGroup = audioGroupId?.trim()?.takeIf { it.isNotEmpty() }
            if (trimmedGroup != null) {
                val exactGroup = allWithUri.filter { it.groupId == trimmedGroup }
                if (exactGroup.isNotEmpty()) {
                    return pickPreferredAudioRenditionUri(exactGroup)
                }
                val caseInsensitiveGroup = allWithUri.filter {
                    it.groupId.equals(trimmedGroup, ignoreCase = true)
                }
                if (caseInsensitiveGroup.isNotEmpty()) {
                    return pickPreferredAudioRenditionUri(caseInsensitiveGroup)
                }
                return null
            }

            if (allowFallbackWhenGroupMissing && !codecsDeclareAudio(variantCodecs)) {
                return pickPreferredAudioRenditionUri(allWithUri)
            }
            if (codecsDeclareVideoOnly(variantCodecs)) {
                return pickPreferredAudioRenditionUri(allWithUri)
            }
            return null
        }

        private fun pickPreferredAudioRenditionUri(candidates: List<HlsAudioRendition>): String? {
            return candidates.firstOrNull { it.isDefault }?.uri
                ?: candidates.firstOrNull { it.autoSelect }?.uri
                ?: candidates.firstOrNull()?.uri
        }

        private fun codecsDeclareAudio(codecs: String?): Boolean {
            if (codecs.isNullOrBlank()) return false
            val tokens = codecs.split(',').map { it.trim().lowercase(Locale.US) }
            return tokens.any { token ->
                token.startsWith("mp4a") ||
                    token.startsWith("ac-3") ||
                    token.startsWith("ec-3") ||
                    token.startsWith("opus") ||
                    token.startsWith("flac") ||
                    token.startsWith("vorbis") ||
                    token.startsWith("alac") ||
                    token.startsWith("dtsc") ||
                    token.startsWith("dtse")
            }
        }

        private fun codecsDeclareVideoOnly(codecs: String?): Boolean {
            if (codecs.isNullOrBlank()) return false
            val tokens = codecs.split(',').map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return false
            val hasVideo = tokens.any { token ->
                token.startsWith("avc1") ||
                    token.startsWith("avc3") ||
                    token.startsWith("hvc1") ||
                    token.startsWith("hev1") ||
                    token.startsWith("vp09") ||
                    token.startsWith("vp9") ||
                    token.startsWith("av01")
            }
            return hasVideo && !codecsDeclareAudio(codecs)
        }
    }
}
