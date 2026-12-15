package com.sdm.speeddownloadmanager.engine.dash

import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.util.Locale
import kotlin.math.ceil

/**
 * MPEG-DASH (.mpd) manifest parser powered by Android/XmlPullParser.
 *
 * Supports:
 * - Hierarchical `<BaseURL>` resolution across MPD -> Period -> AdaptationSet -> Representation
 * - Video, Audio, and Text/Subtitle `<AdaptationSet>` and `<Representation>` extraction
 * - `<SegmentTemplate>` (`duration` + `startNumber`, `<SegmentTimeline>` with `r` repeats, and
 *   `$RepresentationID$`, `$Number$`, `$Number%0Nd$`, `$Time$`, `$Time%0Nd$`, `$Bandwidth$`)
 * - `<SegmentList>` (`<Initialization>` + `<SegmentURL>`)
 * - Single-file `<BaseURL>` representations
 * - `<ContentProtection>` DRM detection (Widevine, PlayReady, CENC, ClearKey, FairPlay, etc.)
 */
class DashManifestParser(
    private val okHttpClient: OkHttpClient,
    private val clientProvider: (() -> OkHttpClient)? = null
) {

    private fun resolveClient(): OkHttpClient = clientProvider?.invoke() ?: okHttpClient

    suspend fun fetchAndParse(
        url: String,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        customHeaders: Map<String, String> = emptyMap()
    ): DashManifest = withContext(Dispatchers.IO) {
        val effectiveUserAgent = userAgent?.trim()?.takeIf { it.isNotEmpty() }
            ?: BrowserUserAgentProvider.getMobileUserAgent()
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", effectiveUserAgent)
            .header("Accept", "application/dash+xml,application/xml,text/xml,*/*")

        cookie?.trim()?.takeIf { it.isNotEmpty() }?.let {
            requestBuilder.header("Cookie", it)
        }
        referer?.trim()?.takeIf { it.isNotEmpty() }?.let {
            requestBuilder.header("Referer", it)
        }
        CustomHeadersParser.applyToRequestBuilder(requestBuilder, customHeaders, skipProtectedHeaders = true)

        val response = resolveClient().newCall(requestBuilder.build()).execute()
        response.use { res ->
            if (!res.isSuccessful) {
                throw IOException("HTTP ${res.code} while fetching DASH manifest")
            }
            val finalUrl = res.request.url.toString()
            val body = res.body?.string()
                ?: throw IOException("Empty DASH manifest response body")
            if (body.length > MAX_MANIFEST_CHARS) {
                throw IOException("DASH manifest exceeds maximum supported size")
            }
            parse(mpdXml = body, manifestUrl = finalUrl)
        }
    }

    fun parse(mpdXml: String, manifestUrl: String): DashManifest {
        val cleanedXml = mpdXml.removePrefix("\uFEFF").trim()
        if (cleanedXml.isEmpty()) {
            throw IOException("DASH manifest is empty")
        }

        val parser = createPullParser()
        parser.setInput(StringReader(cleanedXml))

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG && parser.name.equals("MPD", ignoreCase = true)) {
                return parseMpdElement(parser, manifestUrl)
            }
            eventType = parser.next()
        }

        throw IOException("Invalid DASH manifest: missing <MPD> root element")
    }

    private fun parseMpdElement(parser: XmlPullParser, manifestUrl: String): DashManifest {
        val mpdType = parser.getAttr("type")?.lowercase(Locale.US) ?: "static"
        val isLiveStream = mpdType == "dynamic"
        val mpdDuration = parseIso8601DurationSeconds(parser.getAttr("mediaPresentationDuration"))

        val mpdBaseUrls = mutableListOf<String>()
        val rawPeriods = mutableListOf<RawPeriod>()

        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.lowercase(Locale.US)) {
                        "baseurl" -> {
                            val text = readElementText(parser).trim()
                            if (text.isNotEmpty()) mpdBaseUrls.add(text)
                        }
                        "period" -> {
                            rawPeriods.add(parsePeriodElement(parser))
                        }
                        else -> skipElement(parser)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("MPD", ignoreCase = true)) break
                }
            }
            eventType = parser.next()
        }

        val mpdEffectiveBase = resolveBaseUrl(manifestUrl, mpdBaseUrls.firstOrNull())

        val videoTracks = mutableListOf<DashVideoTrack>()
        val audioTracks = mutableListOf<DashAudioTrack>()
        val subtitleTracks = mutableListOf<DashSubtitleTrack>()
        val allDrmSchemes = linkedSetOf<String>()

        // Use the first period containing media tracks (standard VOD DASH has 1 primary period)
        val firstPeriod = rawPeriods.firstOrNull { period ->
            period.adaptationSets.any { it.representations.isNotEmpty() }
        } ?: rawPeriods.firstOrNull()

        val resolvedDuration = firstPeriod?.durationSeconds ?: mpdDuration

        if (firstPeriod != null) {
            val periodEffectiveBase = resolveBaseUrl(mpdEffectiveBase, firstPeriod.baseUrls.firstOrNull())
            val periodDuration = firstPeriod.durationSeconds ?: mpdDuration

            for (adaptationSet in firstPeriod.adaptationSets) {
                val adaptEffectiveBase = resolveBaseUrl(
                    periodEffectiveBase,
                    adaptationSet.baseUrls.firstOrNull()
                )
                allDrmSchemes.addAll(adaptationSet.drmSchemes)

                for (rep in adaptationSet.representations) {
                    val repEffectiveBase = resolveBaseUrl(
                        adaptEffectiveBase,
                        rep.baseUrls.firstOrNull()
                    )
                    val combinedMime = rep.mimeType ?: adaptationSet.mimeType
                    val combinedCodecs = rep.codecs ?: adaptationSet.codecs
                    val combinedWidth = rep.width ?: adaptationSet.width
                    val combinedHeight = rep.height ?: adaptationSet.height
                    val combinedFrameRate = rep.frameRate ?: adaptationSet.frameRate
                    val combinedDrmSchemes = (adaptationSet.drmSchemes + rep.drmSchemes).distinct()
                    allDrmSchemes.addAll(rep.drmSchemes)
                    val trackIsDrm = adaptationSet.hasContentProtection || rep.hasContentProtection

                    val mergedTemplate = mergeSegmentTemplates(
                        parent = adaptationSet.segmentTemplate,
                        child = rep.segmentTemplate
                    )
                    val mergedList = rep.segmentList ?: adaptationSet.segmentList

                    val kind = classifyTrack(
                        contentType = adaptationSet.contentType,
                        mimeType = combinedMime,
                        codecs = combinedCodecs,
                        width = combinedWidth,
                        height = combinedHeight,
                        baseUrl = repEffectiveBase
                    )

                    when (kind) {
                        TrackKind.SUBTITLE -> {
                            val subUrl = resolveSubtitleUrl(
                                repId = rep.id,
                                bandwidth = rep.bandwidth,
                                effectiveBase = repEffectiveBase,
                                template = mergedTemplate,
                                segmentList = mergedList
                            )
                            if (!subUrl.isNullOrBlank()) {
                                val formatExt = inferSubtitleExtension(combinedMime, subUrl)
                                subtitleTracks.add(
                                    DashSubtitleTrack(
                                        id = rep.id.ifBlank { "sub_${subtitleTracks.size + 1}" },
                                        language = adaptationSet.lang,
                                        label = adaptationSet.label,
                                        mimeType = combinedMime,
                                        url = subUrl,
                                        formatExtension = formatExt
                                    )
                                )
                            }
                        }

                        TrackKind.VIDEO -> {
                            val resolved = resolveTrackSegments(
                                repId = rep.id,
                                bandwidth = rep.bandwidth,
                                effectiveBase = repEffectiveBase,
                                template = mergedTemplate,
                                segmentList = mergedList,
                                periodDurationSec = periodDuration
                            )
                            val trackDuration = resolved.totalDurationSeconds ?: periodDuration
                            videoTracks.add(
                                DashVideoTrack(
                                    id = rep.id.ifBlank { "video_${videoTracks.size + 1}" },
                                    width = combinedWidth,
                                    height = combinedHeight,
                                    bandwidth = rep.bandwidth,
                                    codecs = combinedCodecs,
                                    frameRate = combinedFrameRate,
                                    mimeType = combinedMime,
                                    initSegmentUrl = resolved.initSegmentUrl,
                                    initByteRangeOffset = resolved.initByteRangeOffset,
                                    initByteRangeLength = resolved.initByteRangeLength,
                                    segments = resolved.segments,
                                    totalDurationSeconds = trackDuration,
                                    isDrmProtected = trackIsDrm,
                                    drmSchemes = combinedDrmSchemes
                                )
                            )
                        }

                        TrackKind.AUDIO -> {
                            val resolved = resolveTrackSegments(
                                repId = rep.id,
                                bandwidth = rep.bandwidth,
                                effectiveBase = repEffectiveBase,
                                template = mergedTemplate,
                                segmentList = mergedList,
                                periodDurationSec = periodDuration
                            )
                            val trackDuration = resolved.totalDurationSeconds ?: periodDuration
                            audioTracks.add(
                                DashAudioTrack(
                                    id = rep.id.ifBlank { "audio_${audioTracks.size + 1}" },
                                    language = adaptationSet.lang,
                                    label = adaptationSet.label,
                                    bandwidth = rep.bandwidth,
                                    codecs = combinedCodecs,
                                    mimeType = combinedMime,
                                    initSegmentUrl = resolved.initSegmentUrl,
                                    initByteRangeOffset = resolved.initByteRangeOffset,
                                    initByteRangeLength = resolved.initByteRangeLength,
                                    segments = resolved.segments,
                                    totalDurationSeconds = trackDuration,
                                    isDrmProtected = trackIsDrm,
                                    drmSchemes = combinedDrmSchemes
                                )
                            )
                        }

                        TrackKind.UNKNOWN -> Unit
                    }
                }
            }
        }

        val sortedVideos = videoTracks.sortedWith(
            compareByDescending<DashVideoTrack> { it.height ?: 0 }
                .thenByDescending { it.width ?: 0 }
                .thenByDescending { it.bandwidth }
        )
        val sortedAudios = audioTracks.sortedWith(
            compareByDescending<DashAudioTrack> { it.bandwidth }
                .thenBy { it.language.orEmpty() }
        )
        val dedupedSubtitles = subtitleTracks.distinctBy { it.url }

        val anyVideo = sortedVideos.isNotEmpty()
        val anyAudio = sortedAudios.isNotEmpty()
        val allVideoDrm = anyVideo && sortedVideos.all { it.isDrmProtected }
        val allAudioDrm = anyAudio && sortedAudios.all { it.isDrmProtected }
        val isManifestDrmProtected = when {
            anyVideo -> allVideoDrm
            anyAudio -> allAudioDrm
            else -> allDrmSchemes.isNotEmpty()
        }

        AppLog.d(
            DEBUG_TAG,
            "DashManifestParser parsed $manifestUrl: videos=${sortedVideos.size}, " +
                "audios=${sortedAudios.size}, subtitles=${dedupedSubtitles.size}, " +
                "drm=$isManifestDrmProtected ($allDrmSchemes), live=$isLiveStream, dur=${resolvedDuration}s"
        )

        return DashManifest(
            manifestUrl = manifestUrl,
            mediaPresentationDurationSeconds = resolvedDuration,
            isLiveStream = isLiveStream,
            isDrmProtected = isManifestDrmProtected,
            drmSchemes = allDrmSchemes.toList(),
            videoTracks = sortedVideos,
            audioTracks = sortedAudios,
            subtitleTracks = dedupedSubtitles
        )
    }

    private fun parsePeriodElement(parser: XmlPullParser): RawPeriod {
        val durationSec = parseIso8601DurationSeconds(parser.getAttr("duration"))
        val baseUrls = mutableListOf<String>()
        val adaptationSets = mutableListOf<RawAdaptationSet>()

        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.lowercase(Locale.US)) {
                        "baseurl" -> {
                            val text = readElementText(parser).trim()
                            if (text.isNotEmpty()) baseUrls.add(text)
                        }
                        "adaptationset" -> {
                            adaptationSets.add(parseAdaptationSetElement(parser))
                        }
                        else -> skipElement(parser)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("Period", ignoreCase = true)) break
                }
            }
            eventType = parser.next()
        }

        return RawPeriod(
            durationSeconds = durationSec,
            baseUrls = baseUrls,
            adaptationSets = adaptationSets
        )
    }

    private fun parseAdaptationSetElement(parser: XmlPullParser): RawAdaptationSet {
        val contentType = parser.getAttr("contentType")?.lowercase(Locale.US)
        val mimeType = parser.getAttr("mimeType")?.lowercase(Locale.US)
        val lang = parser.getAttr("lang")?.takeIf { it.isNotBlank() }
        val codecs = parser.getAttr("codecs")?.takeIf { it.isNotBlank() }
        val frameRate = parser.getAttr("frameRate")?.takeIf { it.isNotBlank() }
        val width = parser.getAttr("width")?.toIntOrNull()
        val height = parser.getAttr("height")?.toIntOrNull()
        var label = parser.getAttr("label")?.takeIf { it.isNotBlank() }

        val baseUrls = mutableListOf<String>()
        val drmSchemes = linkedSetOf<String>()
        var hasContentProtection = false
        var segmentTemplate: RawSegmentTemplate? = null
        var segmentList: RawSegmentList? = null
        val representations = mutableListOf<RawRepresentation>()

        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.lowercase(Locale.US)) {
                        "baseurl" -> {
                            val text = readElementText(parser).trim()
                            if (text.isNotEmpty()) baseUrls.add(text)
                        }
                        "label" -> {
                            val text = readElementText(parser).trim()
                            if (text.isNotEmpty() && label == null) label = text
                        }
                        "contentprotection" -> {
                            hasContentProtection = true
                            val scheme = identifyDrmScheme(
                                schemeIdUri = parser.getAttr("schemeIdUri"),
                                value = parser.getAttr("value")
                            )
                            drmSchemes.add(scheme)
                            skipElement(parser)
                        }
                        "segmenttemplate" -> {
                            segmentTemplate = parseSegmentTemplateElement(parser)
                        }
                        "segmentlist" -> {
                            segmentList = parseSegmentListElement(parser)
                        }
                        "representation" -> {
                            representations.add(parseRepresentationElement(parser))
                        }
                        else -> skipElement(parser)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("AdaptationSet", ignoreCase = true)) break
                }
            }
            eventType = parser.next()
        }

        return RawAdaptationSet(
            contentType = contentType,
            mimeType = mimeType,
            lang = lang,
            label = label,
            codecs = codecs,
            frameRate = frameRate,
            width = width,
            height = height,
            baseUrls = baseUrls,
            hasContentProtection = hasContentProtection,
            drmSchemes = drmSchemes.toList(),
            segmentTemplate = segmentTemplate,
            segmentList = segmentList,
            representations = representations
        )
    }

    private fun parseRepresentationElement(parser: XmlPullParser): RawRepresentation {
        val id = parser.getAttr("id").orEmpty()
        val width = parser.getAttr("width")?.toIntOrNull()
        val height = parser.getAttr("height")?.toIntOrNull()
        val bandwidth = parser.getAttr("bandwidth")?.toLongOrNull() ?: 0L
        val codecs = parser.getAttr("codecs")?.takeIf { it.isNotBlank() }
        val frameRate = parser.getAttr("frameRate")?.takeIf { it.isNotBlank() }
        val mimeType = parser.getAttr("mimeType")?.lowercase(Locale.US)

        val baseUrls = mutableListOf<String>()
        val drmSchemes = linkedSetOf<String>()
        var hasContentProtection = false
        var segmentTemplate: RawSegmentTemplate? = null
        var segmentList: RawSegmentList? = null

        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.lowercase(Locale.US)) {
                        "baseurl" -> {
                            val text = readElementText(parser).trim()
                            if (text.isNotEmpty()) baseUrls.add(text)
                        }
                        "contentprotection" -> {
                            hasContentProtection = true
                            val scheme = identifyDrmScheme(
                                schemeIdUri = parser.getAttr("schemeIdUri"),
                                value = parser.getAttr("value")
                            )
                            drmSchemes.add(scheme)
                            skipElement(parser)
                        }
                        "segmenttemplate" -> {
                            segmentTemplate = parseSegmentTemplateElement(parser)
                        }
                        "segmentlist" -> {
                            segmentList = parseSegmentListElement(parser)
                        }
                        else -> skipElement(parser)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("Representation", ignoreCase = true)) break
                }
            }
            eventType = parser.next()
        }

        return RawRepresentation(
            id = id,
            width = width,
            height = height,
            bandwidth = bandwidth,
            codecs = codecs,
            frameRate = frameRate,
            mimeType = mimeType,
            baseUrls = baseUrls,
            hasContentProtection = hasContentProtection,
            drmSchemes = drmSchemes.toList(),
            segmentTemplate = segmentTemplate,
            segmentList = segmentList
        )
    }

    private fun parseSegmentTemplateElement(parser: XmlPullParser): RawSegmentTemplate {
        val initialization = parser.getAttr("initialization")?.takeIf { it.isNotBlank() }
        val media = parser.getAttr("media")?.takeIf { it.isNotBlank() }
        val timescale = parser.getAttr("timescale")?.toLongOrNull()?.takeIf { it > 0L }
        val duration = parser.getAttr("duration")?.toLongOrNull()?.takeIf { it > 0L }
        val startNumber = parser.getAttr("startNumber")?.toLongOrNull()
        val timeline = mutableListOf<TimelineEntry>()

        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.lowercase(Locale.US)) {
                        "segmenttimeline" -> {
                            timeline.addAll(parseSegmentTimelineElement(parser))
                        }
                        else -> skipElement(parser)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("SegmentTemplate", ignoreCase = true)) break
                }
            }
            eventType = parser.next()
        }

        return RawSegmentTemplate(
            initialization = initialization,
            media = media,
            timescale = timescale,
            duration = duration,
            startNumber = startNumber,
            timeline = timeline
        )
    }

    private fun parseSegmentTimelineElement(parser: XmlPullParser): List<TimelineEntry> {
        val entries = mutableListOf<TimelineEntry>()
        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    if (parser.name.equals("S", ignoreCase = true)) {
                        val t = parser.getAttr("t")?.toLongOrNull()
                        val d = parser.getAttr("d")?.toLongOrNull() ?: 0L
                        val r = parser.getAttr("r")?.toLongOrNull() ?: 0L
                        if (d > 0L) {
                            entries.add(TimelineEntry(startTime = t, duration = d, repeatCount = r))
                        }
                        skipElement(parser)
                    } else {
                        skipElement(parser)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("SegmentTimeline", ignoreCase = true)) break
                }
            }
            eventType = parser.next()
        }
        return entries
    }

    private fun parseSegmentListElement(parser: XmlPullParser): RawSegmentList {
        val timescale = parser.getAttr("timescale")?.toLongOrNull()?.takeIf { it > 0L } ?: 1L
        val duration = parser.getAttr("duration")?.toLongOrNull()?.takeIf { it > 0L }
        var initSourceUrl: String? = null
        var initRange: String? = null
        val segmentUrls = mutableListOf<RawSegmentUrl>()

        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.lowercase(Locale.US)) {
                        "initialization" -> {
                            initSourceUrl = parser.getAttr("sourceURL")?.takeIf { it.isNotBlank() }
                            initRange = parser.getAttr("range")?.takeIf { it.isNotBlank() }
                            skipElement(parser)
                        }
                        "segmenturl" -> {
                            val media = parser.getAttr("media")?.takeIf { it.isNotBlank() }
                            val mediaRange = parser.getAttr("mediaRange")?.takeIf { it.isNotBlank() }
                            if (media != null || mediaRange != null) {
                                segmentUrls.add(RawSegmentUrl(media = media, mediaRange = mediaRange))
                            }
                            skipElement(parser)
                        }
                        else -> skipElement(parser)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("SegmentList", ignoreCase = true)) break
                }
            }
            eventType = parser.next()
        }

        return RawSegmentList(
            timescale = timescale,
            duration = duration,
            initSourceUrl = initSourceUrl,
            initRange = initRange,
            segmentUrls = segmentUrls
        )
    }

    private fun mergeSegmentTemplates(
        parent: RawSegmentTemplate?,
        child: RawSegmentTemplate?
    ): RawSegmentTemplate? {
        if (parent == null) return child
        if (child == null) return parent
        return RawSegmentTemplate(
            initialization = child.initialization ?: parent.initialization,
            media = child.media ?: parent.media,
            timescale = child.timescale ?: parent.timescale,
            duration = child.duration ?: parent.duration,
            startNumber = child.startNumber ?: parent.startNumber,
            timeline = if (child.timeline.isNotEmpty()) child.timeline else parent.timeline
        )
    }

    private fun resolveTrackSegments(
        repId: String,
        bandwidth: Long,
        effectiveBase: String,
        template: RawSegmentTemplate?,
        segmentList: RawSegmentList?,
        periodDurationSec: Double?
    ): ResolvedTrackSegments {
        // 1. <SegmentTemplate>
        if (template != null && !template.media.isNullOrBlank()) {
            val timescale = (template.timescale ?: 1L).coerceAtLeast(1L)
            val startNumber = template.startNumber ?: 1L
            val initUrl = template.initialization?.let { rawInit ->
                val expanded = expandTemplate(
                    template = rawInit,
                    repId = repId,
                    bandwidth = bandwidth,
                    number = startNumber,
                    time = 0L
                )
                resolveBaseUrl(effectiveBase, expanded)
            }

            val segments = mutableListOf<DashSegment>()
            var totalDurationSec = 0.0

            if (template.timeline.isNotEmpty()) {
                var currentTime = template.timeline.first().startTime ?: 0L
                var currentNumber = startNumber

                for ((entryIdx, entry) in template.timeline.withIndex()) {
                    if (entry.startTime != null) {
                        currentTime = entry.startTime
                    }
                    val totalReps: Long = when {
                        entry.repeatCount >= 0L -> entry.repeatCount + 1L
                        else -> {
                            // r = -1: repeat until next <S t=...> or periodDuration
                            val nextStart = template.timeline.getOrNull(entryIdx + 1)?.startTime
                            val endTime = nextStart
                                ?: periodDurationSec?.let { (it * timescale).toLong() }
                                ?: (currentTime + entry.duration)
                            val remaining = (endTime - currentTime).coerceAtLeast(entry.duration)
                            ceil(remaining.toDouble() / entry.duration.toDouble()).toLong().coerceAtLeast(1L)
                        }
                    }.coerceAtMost(MAX_SEGMENTS.toLong())

                    val segDurSec = entry.duration.toDouble() / timescale.toDouble()
                    var repIdx = 0L
                    while (repIdx < totalReps) {
                        repIdx++
                        if (segments.size >= MAX_SEGMENTS) break
                        val expandedMedia = expandTemplate(
                            template = template.media,
                            repId = repId,
                            bandwidth = bandwidth,
                            number = currentNumber,
                            time = currentTime
                        )
                        val resolvedSegUrl = resolveBaseUrl(effectiveBase, expandedMedia)
                        segments.add(
                            DashSegment(
                                index = segments.size,
                                url = resolvedSegUrl,
                                durationSeconds = segDurSec
                            )
                        )
                        totalDurationSec += segDurSec
                        currentTime += entry.duration
                        currentNumber++
                    }
                }
            } else if (template.duration != null && template.duration > 0L) {
                val segDurSec = template.duration.toDouble() / timescale.toDouble()
                val segCount = if (periodDurationSec != null && periodDurationSec > 0.0 && segDurSec > 0.0) {
                    ceil(periodDurationSec / segDurSec).toInt().coerceIn(1, MAX_SEGMENTS)
                } else {
                    1
                }
                for (i in 0 until segCount) {
                    val number = startNumber + i.toLong()
                    val time = i.toLong() * template.duration
                    val expandedMedia = expandTemplate(
                        template = template.media,
                        repId = repId,
                        bandwidth = bandwidth,
                        number = number,
                        time = time
                    )
                    val resolvedSegUrl = resolveBaseUrl(effectiveBase, expandedMedia)
                    segments.add(
                        DashSegment(
                            index = i,
                            url = resolvedSegUrl,
                            durationSeconds = segDurSec
                        )
                    )
                    totalDurationSec += segDurSec
                }
            }

            return ResolvedTrackSegments(
                initSegmentUrl = initUrl,
                segments = segments,
                totalDurationSeconds = totalDurationSec.takeIf { it > 0.0 } ?: periodDurationSec
            )
        }

        // 2. <SegmentList>
        if (segmentList != null && segmentList.segmentUrls.isNotEmpty()) {
            val initUrl = segmentList.initSourceUrl?.let { resolveBaseUrl(effectiveBase, it) }
                ?: if (segmentList.initRange != null) effectiveBase else null
            val initRangeParsed = parseByteRange(segmentList.initRange)
            val segDurSec = segmentList.duration?.let { it.toDouble() / segmentList.timescale.toDouble() } ?: 0.0

            val segments = segmentList.segmentUrls.mapIndexed { idx, segUrl ->
                val resolvedUrl = if (!segUrl.media.isNullOrBlank()) {
                    resolveBaseUrl(effectiveBase, segUrl.media)
                } else {
                    effectiveBase
                }
                val parsedRange = parseByteRange(segUrl.mediaRange)
                DashSegment(
                    index = idx,
                    url = resolvedUrl,
                    durationSeconds = segDurSec,
                    byteRangeOffset = parsedRange?.first,
                    byteRangeLength = parsedRange?.second
                )
            }
            val computedDuration = (segDurSec * segments.size).takeIf { it > 0.0 } ?: periodDurationSec
            return ResolvedTrackSegments(
                initSegmentUrl = initUrl,
                initByteRangeOffset = initRangeParsed?.first,
                initByteRangeLength = initRangeParsed?.second,
                segments = segments,
                totalDurationSeconds = computedDuration
            )
        }

        // 3. Single-file <BaseURL> representation
        return ResolvedTrackSegments(
            initSegmentUrl = null,
            segments = listOf(
                DashSegment(
                    index = 0,
                    url = effectiveBase,
                    durationSeconds = periodDurationSec ?: 0.0
                )
            ),
            totalDurationSeconds = periodDurationSec
        )
    }

    private fun resolveSubtitleUrl(
        repId: String,
        bandwidth: Long,
        effectiveBase: String,
        template: RawSegmentTemplate?,
        segmentList: RawSegmentList?
    ): String? {
        if (segmentList != null && segmentList.segmentUrls.isNotEmpty()) {
            val firstMedia = segmentList.segmentUrls.first().media
            return if (!firstMedia.isNullOrBlank()) resolveBaseUrl(effectiveBase, firstMedia) else effectiveBase
        }
        if (template != null && !template.media.isNullOrBlank()) {
            val expanded = expandTemplate(
                template = template.media,
                repId = repId,
                bandwidth = bandwidth,
                number = template.startNumber ?: 1L,
                time = template.timeline.firstOrNull()?.startTime ?: 0L
            )
            return resolveBaseUrl(effectiveBase, expanded)
        }
        return effectiveBase.takeIf { it.isNotBlank() }
    }

    private fun classifyTrack(
        contentType: String?,
        mimeType: String?,
        codecs: String?,
        width: Int?,
        height: Int?,
        baseUrl: String
    ): TrackKind {
        val ct = contentType?.lowercase(Locale.US)
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        val codec = codecs?.lowercase(Locale.US).orEmpty()
        val cleanUrl = baseUrl.substringBefore('#').substringBefore('?').lowercase(Locale.US)

        if (ct == "text" ||
            mime == "text/vtt" ||
            mime == "text/srt" ||
            mime == "application/x-subrip" ||
            mime == "text/x-subrip" ||
            codec.contains("wvtt") ||
            cleanUrl.endsWith(".vtt") ||
            cleanUrl.endsWith(".srt")
        ) {
            return TrackKind.SUBTITLE
        }
        if (ct == "video" || mime?.startsWith("video/") == true || (width != null && height != null)) {
            return TrackKind.VIDEO
        }
        if (ct == "audio" || mime?.startsWith("audio/") == true) {
            return TrackKind.AUDIO
        }
        if (codec.startsWith("avc") || codec.startsWith("hev") || codec.startsWith("hvc") ||
            codec.startsWith("vp0") || codec.startsWith("vp9") || codec.startsWith("av01")
        ) {
            return TrackKind.VIDEO
        }
        if (codec.startsWith("mp4a") || codec.startsWith("opus") || codec.startsWith("ac-3") ||
            codec.startsWith("ec-3") || codec.startsWith("flac")
        ) {
            return TrackKind.AUDIO
        }
        return TrackKind.UNKNOWN
    }

    private fun inferSubtitleExtension(mimeType: String?, url: String): String {
        val cleanUrl = url.substringBefore('#').substringBefore('?').lowercase(Locale.US)
        if (cleanUrl.endsWith(".srt")) return "srt"
        if (cleanUrl.endsWith(".vtt") || cleanUrl.endsWith(".webvtt")) return "vtt"
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        return when (mime) {
            "application/x-subrip", "text/x-subrip", "text/srt" -> "srt"
            else -> "vtt"
        }
    }

    private fun createPullParser(): XmlPullParser {
        return try {
            XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = true
            }.newPullParser()
        } catch (_: Throwable) {
            android.util.Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            }
        }
    }

    private fun XmlPullParser.getAttr(name: String): String? {
        for (i in 0 until attributeCount) {
            if (getAttributeName(i).equals(name, ignoreCase = true)) {
                return getAttributeValue(i)?.trim()
            }
        }
        return null
    }

    private fun readElementText(parser: XmlPullParser): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> sb.append(parser.text.orEmpty())
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return sb.toString()
    }

    private fun skipElement(parser: XmlPullParser) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }
    }

    private enum class TrackKind { VIDEO, AUDIO, SUBTITLE, UNKNOWN }

    private data class RawPeriod(
        val durationSeconds: Double?,
        val baseUrls: List<String>,
        val adaptationSets: List<RawAdaptationSet>
    )

    private data class RawAdaptationSet(
        val contentType: String?,
        val mimeType: String?,
        val lang: String?,
        val label: String?,
        val codecs: String?,
        val frameRate: String?,
        val width: Int?,
        val height: Int?,
        val baseUrls: List<String>,
        val hasContentProtection: Boolean,
        val drmSchemes: List<String>,
        val segmentTemplate: RawSegmentTemplate?,
        val segmentList: RawSegmentList?,
        val representations: List<RawRepresentation>
    )

    private data class RawRepresentation(
        val id: String,
        val width: Int?,
        val height: Int?,
        val bandwidth: Long,
        val codecs: String?,
        val frameRate: String?,
        val mimeType: String?,
        val baseUrls: List<String>,
        val hasContentProtection: Boolean,
        val drmSchemes: List<String>,
        val segmentTemplate: RawSegmentTemplate?,
        val segmentList: RawSegmentList?
    )

    private data class RawSegmentTemplate(
        val initialization: String?,
        val media: String?,
        val timescale: Long?,
        val duration: Long?,
        val startNumber: Long?,
        val timeline: List<TimelineEntry>
    )

    private data class TimelineEntry(
        val startTime: Long?,
        val duration: Long,
        val repeatCount: Long
    )

    private data class RawSegmentList(
        val timescale: Long,
        val duration: Long?,
        val initSourceUrl: String?,
        val initRange: String?,
        val segmentUrls: List<RawSegmentUrl>
    )

    private data class RawSegmentUrl(
        val media: String?,
        val mediaRange: String?
    )

    private data class ResolvedTrackSegments(
        val initSegmentUrl: String?,
        val initByteRangeOffset: Long? = null,
        val initByteRangeLength: Long? = null,
        val segments: List<DashSegment>,
        val totalDurationSeconds: Double?
    )

    companion object {
        private const val DEBUG_TAG = "SDM_DASH"
        private const val MAX_MANIFEST_CHARS = 8 * 1024 * 1024
        private const val MAX_SEGMENTS = 50_000

        private val WIDEVINE_UUID = "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"
        private val PLAYREADY_UUID = "9a04f079-9840-4286-ab92-e65be0885f95"
        private val CLEARKEY_UUID = "1077efec-c0b2-4d02-ace3-3c1e52e2fb4b"
        private val FAIRPLAY_UUID = "94ce86fb-07ff-4f43-adb8-93d2fa968ca2"

        private val ISO_DURATION_REGEX = Regex(
            """^P(?:(\d+)Y)?(?:(\d+)M)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?$""",
            RegexOption.IGNORE_CASE
        )

        private val TEMPLATE_TOKEN_REGEX = Regex(
            """\$\$|\$(RepresentationID|Bandwidth|Number(?:%0?\d*d)?|Time(?:%0?\d*d)?)\$"""
        )

        fun isDashUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (!trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return false
            }
            val withoutFragment = trimmed.substringBefore('#')
            val withoutQuery = withoutFragment.substringBefore('?')
            if (withoutQuery.endsWith(".mpd", ignoreCase = true)) {
                return true
            }
            return withoutFragment.contains(".mpd?", ignoreCase = true) ||
                withoutFragment.contains(".mpd/", ignoreCase = true) ||
                withoutFragment.contains(".mpd&", ignoreCase = true)
        }

        internal fun resolveBaseUrl(parentUrl: String, relativeOrAbsolute: String?): String {
            val rel = relativeOrAbsolute?.trim()?.takeIf { it.isNotEmpty() } ?: return parentUrl
            if (rel.startsWith("http://", ignoreCase = true) ||
                rel.startsWith("https://", ignoreCase = true)
            ) {
                return rel
            }
            val okResolved = parentUrl.toHttpUrlOrNull()?.resolve(rel)?.toString()
            if (okResolved != null) return okResolved

            return runCatching { URI(parentUrl).resolve(rel).toString() }.getOrDefault(rel)
        }

        internal fun expandTemplate(
            template: String,
            repId: String,
            bandwidth: Long,
            number: Long,
            time: Long
        ): String {
            return TEMPLATE_TOKEN_REGEX.replace(template) { match ->
                if (match.value == "$$") return@replace "$"
                val token = match.groupValues[1]
                when {
                    token == "RepresentationID" -> repId
                    token == "Bandwidth" -> bandwidth.toString()
                    token == "Number" -> number.toString()
                    token.startsWith("Number%") -> formatPrintfLong(token.removePrefix("Number"), number)
                    token == "Time" -> time.toString()
                    token.startsWith("Time%") -> formatPrintfLong(token.removePrefix("Time"), time)
                    else -> match.value
                }
            }
        }

        private fun formatPrintfLong(formatSpec: String, value: Long): String {
            return runCatching {
                String.format(Locale.US, formatSpec, value)
            }.getOrDefault(value.toString())
        }

        internal fun parseIso8601DurationSeconds(raw: String?): Double? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val match = ISO_DURATION_REGEX.matchEntire(trimmed) ?: return null
            val years = match.groupValues[1].toDoubleOrNull() ?: 0.0
            val months = match.groupValues[2].toDoubleOrNull() ?: 0.0
            val days = match.groupValues[3].toDoubleOrNull() ?: 0.0
            val hours = match.groupValues[4].toDoubleOrNull() ?: 0.0
            val minutes = match.groupValues[5].toDoubleOrNull() ?: 0.0
            val seconds = match.groupValues[6].toDoubleOrNull() ?: 0.0
            val total = (years * 365.0 * 86400.0) +
                (months * 30.0 * 86400.0) +
                (days * 86400.0) +
                (hours * 3600.0) +
                (minutes * 60.0) +
                seconds
            return total.takeIf { it > 0.0 }
        }

        internal fun parseByteRange(rawRange: String?): Pair<Long, Long>? {
            val trimmed = rawRange?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val parts = trimmed.split('-')
            if (parts.size != 2) return null
            val start = parts[0].trim().toLongOrNull() ?: return null
            val end = parts[1].trim().toLongOrNull() ?: return null
            if (start < 0L || end < start) return null
            return start to (end - start + 1L)
        }

        internal fun identifyDrmScheme(schemeIdUri: String?, value: String?): String {
            val lowerUri = schemeIdUri?.trim()?.lowercase(Locale.US).orEmpty()
            val lowerVal = value?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                lowerUri.contains(WIDEVINE_UUID) -> "Widevine"
                lowerUri.contains(PLAYREADY_UUID) -> "PlayReady"
                lowerUri.contains(CLEARKEY_UUID) -> "ClearKey"
                lowerUri.contains(FAIRPLAY_UUID) -> "FairPlay"
                lowerUri.contains("mp4protection") ||
                    lowerVal == "cenc" ||
                    lowerVal == "cbcs" ||
                    lowerVal == "cens" ||
                    lowerVal == "cbc1" -> "CENC"
                else -> "DRM"
            }
        }
    }
}
