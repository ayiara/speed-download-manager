package com.sdm.speeddownloadmanager.util

import java.util.Locale

/**
 * Pure Kotlin WebVTT (.vtt) to SubRip (.srt) converter and subtitle metadata helper.
 */
object SubtitleConverter {

    private val VTT_TAG_REGEX = Regex("</?[^>]+>")
    private val TIMESTAMP_PATTERN = Regex(
        """^(?:(\d{1,3}):)?(\d{1,2}):(\d{2})(?:[.,](\d{1,3}))?$"""
    )
    private val LANGUAGE_CODE_REGEX = Regex("""^[a-zA-Z]{2,3}(?:[-_][a-zA-Z0-9]{2,4})?$""")
    private val KNOWN_LANG_TOKENS = setOf(
        "en", "eng", "id", "ind", "ms", "msa", "ja", "jpn", "ko", "kor",
        "zh", "zho", "es", "spa", "fr", "fra", "de", "deu", "it", "ita",
        "pt", "por", "ru", "rus", "ar", "ara", "hi", "hin", "th", "tha",
        "vi", "vie", "tr", "tur", "nl", "nld", "pl", "pol", "sv", "swe",
        "uk", "ukr", "fil", "tl"
    )

    private val SUBTITLE_MIME_TYPES = setOf(
        "text/vtt",
        "text/srt",
        "application/x-subrip",
        "text/x-subrip",
        "application/vtt"
    )

    /**
     * Converts WebVTT content to strict SubRip (.srt) format.
     *
     * - Strips UTF-8 BOM, `WEBVTT` header block, `NOTE`, `STYLE`, and `REGION` blocks.
     * - Strips VTT cue settings trailing after the end timestamp and inline tags (`<c>`, `<b>`, `<v>`, etc.).
     * - Normalizes `MM:SS.mmm` and `HH:MM:SS.mmm` timestamps to strict SRT `HH:MM:SS,mmm`.
     * - Assigns sequential 1-based cue numbers separated by blank lines.
     * - Returns an empty string for empty, header-only, or malformed input without throwing.
     */
    fun convertVttToSrt(vttContent: String): String {
        if (vttContent.isBlank()) return ""

        val cleanedInput = vttContent
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace("\r", "\n")

        val blocks = splitIntoBlocks(cleanedInput)
        if (blocks.isEmpty()) return ""

        val outputCues = mutableListOf<String>()
        var cueNumber = 1

        for ((blockIndex, rawLines) in blocks.withIndex()) {
            val lines = rawLines.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
            if (lines.isEmpty()) continue

            val firstLine = lines.first().trim()

            // Skip WEBVTT file header block (may include metadata lines like Kind: / Language:)
            if (blockIndex == 0 && firstLine.startsWith("WEBVTT", ignoreCase = true)) {
                // Only skip if it does not directly contain a cue timing arrow on line 0
                if (!firstLine.contains("-->")) {
                    continue
                }
            }

            // Skip metadata/comment/styling blocks
            if (isSkippedDirectiveBlock(firstLine)) {
                continue
            }

            // Locate timing line (either line 0, or line 1 after an optional cue identifier)
            val timingLineIndex = when {
                lines[0].contains("-->") -> 0
                lines.size >= 2 && lines[1].contains("-->") -> 1
                else -> -1
            }
            if (timingLineIndex < 0) continue

            val normalizedTiming = parseAndNormalizeTimingLine(lines[timingLineIndex]) ?: continue

            val payloadLines = lines
                .drop(timingLineIndex + 1)
                .map { stripInlineTagsAndDecode(it) }
                .dropWhile { it.isBlank() }
                .dropLastWhile { it.isBlank() }

            if (payloadLines.isEmpty()) continue

            val cueText = buildString {
                append(cueNumber)
                append('\n')
                append(normalizedTiming)
                for (textLine in payloadLines) {
                    append('\n')
                    append(textLine)
                }
            }
            outputCues.add(cueText)
            cueNumber++
        }

        return outputCues.joinToString(separator = "\n\n")
    }

    fun isSubtitleMimeType(mimeType: String?): Boolean {
        val normalized = mimeType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.US)
            ?: return false
        return normalized in SUBTITLE_MIME_TYPES
    }

    fun isVttSubtitle(fileNameOrUrl: String?, mimeType: String? = null): Boolean {
        val normalizedMime = mimeType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.US)
        if (normalizedMime == "text/vtt" || normalizedMime == "application/vtt") {
            return true
        }
        val clean = fileNameOrUrl
            ?.substringBefore('#')
            ?.substringBefore('?')
            ?.trim()
            ?.lowercase(Locale.US)
            .orEmpty()
        return clean.endsWith(".vtt") || clean.endsWith(".webvtt")
    }

    fun toSrtFileName(originalFileName: String): String {
        val trimmed = originalFileName.trim().ifEmpty { "subtitle.srt" }
        val lower = trimmed.lowercase(Locale.US)
        return when {
            lower.endsWith(".srt") -> trimmed
            lower.endsWith(".webvtt") -> trimmed.dropLast(7) + ".srt"
            lower.endsWith(".vtt") -> trimmed.dropLast(4) + ".srt"
            else -> "$trimmed.srt"
        }
    }

    /**
     * Produces a concise display badge for a subtitle track (e.g. `EN`, `ID`, `ZH-CN`, or label).
     */
    fun extractLanguageBadge(
        language: String? = null,
        label: String? = null,
        fileName: String? = null,
        url: String? = null
    ): String? {
        val cleanLang = language?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanLang != null) {
            return normalizeLanguageCode(cleanLang)
        }

        val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanLabel != null) {
            if (LANGUAGE_CODE_REGEX.matches(cleanLabel)) {
                return normalizeLanguageCode(cleanLabel)
            }
            return cleanLabel.take(24)
        }

        // Check query parameters (?lang=en, ?srclang=id, ?locale=ja)
        if (!url.isNullOrBlank()) {
            val queryPart = url.substringAfter('?', "").substringBefore('#')
            if (queryPart.isNotEmpty()) {
                for (pair in queryPart.split('&')) {
                    val key = pair.substringBefore('=').lowercase(Locale.US)
                    val value = pair.substringAfter('=', "").trim()
                    if (key in setOf("lang", "language", "srclang", "locale", "sublang") &&
                        value.isNotEmpty() &&
                        LANGUAGE_CODE_REGEX.matches(value)
                    ) {
                        return normalizeLanguageCode(value)
                    }
                }
            }
        }

        // Check filename tokens (e.g. movie.en.vtt, subs_id.srt, track-zh-CN.vtt)
        val nameToInspect = fileName?.trim()?.takeIf { it.isNotEmpty() }
            ?: url?.substringBefore('#')?.substringBefore('?')?.substringAfterLast('/')
        if (!nameToInspect.isNullOrBlank()) {
            val stem = nameToInspect.substringBeforeLast('.', nameToInspect)
            val tokens = stem.split('.', '_', '-', ' ').filter { it.isNotBlank() }
            for (token in tokens.asReversed()) {
                val lower = token.lowercase(Locale.US)
                if (lower in KNOWN_LANG_TOKENS) {
                    return normalizeLanguageCode(lower)
                }
            }
        }

        return null
    }

    private fun normalizeLanguageCode(raw: String): String {
        val cleaned = raw.trim().replace('_', '-')
        val primary = cleaned.substringBefore('-').lowercase(Locale.US)
        val region = cleaned.substringAfter('-', "").takeIf { it.isNotEmpty() }
        val mappedPrimary = when (primary) {
            "eng" -> "EN"
            "ind", "in" -> "ID"
            "msa", "may" -> "MS"
            "jpn" -> "JA"
            "kor" -> "KO"
            "zho", "chi" -> "ZH"
            "spa" -> "ES"
            "fra", "fre" -> "FR"
            "deu", "ger" -> "DE"
            "ita" -> "IT"
            "por" -> "PT"
            "rus" -> "RU"
            "ara" -> "AR"
            "hin" -> "HI"
            "tha" -> "TH"
            "vie" -> "VI"
            "tur" -> "TR"
            "nld", "dut" -> "NL"
            "pol" -> "PL"
            "swe" -> "SV"
            "ukr" -> "UK"
            else -> primary.uppercase(Locale.US)
        }
        return if (region != null) {
            "$mappedPrimary-${region.uppercase(Locale.US)}"
        } else {
            mappedPrimary
        }
    }

    private fun splitIntoBlocks(normalizedText: String): List<List<String>> {
        val blocks = mutableListOf<List<String>>()
        val current = mutableListOf<String>()
        for (line in normalizedText.split('\n')) {
            if (line.isBlank()) {
                if (current.isNotEmpty()) {
                    blocks.add(current.toList())
                    current.clear()
                }
            } else {
                current.add(line)
            }
        }
        if (current.isNotEmpty()) {
            blocks.add(current.toList())
        }
        return blocks
    }

    private fun isSkippedDirectiveBlock(firstLine: String): Boolean {
        return firstLine.equals("NOTE", ignoreCase = true) ||
            firstLine.startsWith("NOTE ", ignoreCase = true) ||
            firstLine.startsWith("NOTE\t", ignoreCase = true) ||
            firstLine.equals("STYLE", ignoreCase = true) ||
            firstLine.startsWith("STYLE ", ignoreCase = true) ||
            firstLine.equals("REGION", ignoreCase = true) ||
            firstLine.startsWith("REGION ", ignoreCase = true)
    }

    private fun parseAndNormalizeTimingLine(line: String): String? {
        val arrowIdx = line.indexOf("-->")
        if (arrowIdx < 0) return null

        val rawStart = line.substring(0, arrowIdx).trim()
        val afterArrow = line.substring(arrowIdx + 3).trim()
        if (rawStart.isEmpty() || afterArrow.isEmpty()) return null

        // First whitespace-delimited token after '-->' is the end timestamp; anything after is VTT cue settings
        val rawEnd = afterArrow.split(Regex("\\s+"), limit = 2).firstOrNull()?.trim().orEmpty()
        if (rawEnd.isEmpty()) return null

        val normalizedStart = normalizeTimestamp(rawStart) ?: return null
        val normalizedEnd = normalizeTimestamp(rawEnd) ?: return null
        return "$normalizedStart --> $normalizedEnd"
    }

    private fun normalizeTimestamp(raw: String): String? {
        val match = TIMESTAMP_PATTERN.matchEntire(raw.trim()) ?: return null
        val hoursStr = match.groupValues[1]
        val minutesStr = match.groupValues[2]
        val secondsStr = match.groupValues[3]
        val millisRaw = match.groupValues[4]

        val hours = if (hoursStr.isEmpty()) 0 else (hoursStr.toIntOrNull() ?: return null)
        val minutes = minutesStr.toIntOrNull() ?: return null
        val seconds = secondsStr.toIntOrNull() ?: return null
        if (minutes !in 0..59 || seconds !in 0..59) return null

        val millis = when (millisRaw.length) {
            0 -> 0
            1 -> (millisRaw.toIntOrNull() ?: return null) * 100
            2 -> (millisRaw.toIntOrNull() ?: return null) * 10
            else -> millisRaw.take(3).toIntOrNull() ?: return null
        }

        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    private fun stripInlineTagsAndDecode(rawLine: String): String {
        val withoutTags = VTT_TAG_REGEX.replace(rawLine, "")
        return withoutTags
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&#39;", "'")
            .replace("&apos;", "'", ignoreCase = true)
            .replace("&lrm;", "", ignoreCase = true)
            .replace("&rlm;", "", ignoreCase = true)
            .replace("&amp;", "&", ignoreCase = true)
            .trimEnd()
    }
}
