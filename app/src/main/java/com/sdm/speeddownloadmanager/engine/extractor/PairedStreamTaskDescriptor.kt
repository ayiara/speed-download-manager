package com.sdm.speeddownloadmanager.engine.extractor

import org.json.JSONObject

/**
 * Compact persisted descriptor stored inside `DownloadTaskEntity.audioPlaylistUrl` for
 * `DownloadType.PAIRED_STREAM` tasks without requiring any Room database schema changes.
 */
sealed interface PairedStreamTaskDescriptor {

    data class Paired(
        val audioUrl: String,
        val videoMimeType: String? = null,
        val audioMimeType: String? = null,
        val videoExpectedBytes: Long = -1L,
        val audioExpectedBytes: Long = -1L,
        val audioHeaders: Map<String, String> = emptyMap(),
        val videoFormatId: String? = null,
        val audioFormatId: String? = null
    ) : PairedStreamTaskDescriptor

    data class LazyPlaylistExtract(
        val pageUrl: String,
        val preset: MediaQualityPreset,
        val headers: Map<String, String> = emptyMap()
    ) : PairedStreamTaskDescriptor

    fun encode(): String = when (this) {
        is Paired -> {
            val json = JSONObject().apply {
                put(KEY_AUDIO_URL, audioUrl)
                videoMimeType?.let { put(KEY_VIDEO_MIME, it) }
                audioMimeType?.let { put(KEY_AUDIO_MIME, it) }
                if (videoExpectedBytes > 0L) put(KEY_VIDEO_BYTES, videoExpectedBytes)
                if (audioExpectedBytes > 0L) put(KEY_AUDIO_BYTES, audioExpectedBytes)
                if (audioHeaders.isNotEmpty()) {
                    val hdrs = JSONObject()
                    audioHeaders.forEach { (k, v) -> hdrs.put(k, v) }
                    put(KEY_AUDIO_HEADERS, hdrs)
                }
                videoFormatId?.takeIf { it.isNotBlank() }?.let { put(KEY_VIDEO_FORMAT_ID, it) }
                audioFormatId?.takeIf { it.isNotBlank() }?.let { put(KEY_AUDIO_FORMAT_ID, it) }
            }
            "$PREFIX_PAIRED$json"
        }

        is LazyPlaylistExtract -> {
            val json = JSONObject().apply {
                put(KEY_PAGE_URL, pageUrl)
                put(KEY_PRESET, preset.name)
                if (headers.isNotEmpty()) {
                    val hdrs = JSONObject()
                    headers.forEach { (k, v) -> hdrs.put(k, v) }
                    put(KEY_HEADERS, hdrs)
                }
            }
            "$PREFIX_EXTRACT$json"
        }
    }

    companion object {
        const val PREFIX_PAIRED = "paired:"
        const val PREFIX_EXTRACT = "extract:"

        private const val KEY_AUDIO_URL = "aUrl"
        private const val KEY_VIDEO_MIME = "vMime"
        private const val KEY_AUDIO_MIME = "aMime"
        private const val KEY_VIDEO_BYTES = "vBytes"
        private const val KEY_AUDIO_BYTES = "aBytes"
        private const val KEY_AUDIO_HEADERS = "aHdr"
        private const val KEY_VIDEO_FORMAT_ID = "vFmtId"
        private const val KEY_AUDIO_FORMAT_ID = "aFmtId"
        private const val KEY_PAGE_URL = "pageUrl"
        private const val KEY_PRESET = "preset"
        private const val KEY_HEADERS = "hdr"

        fun decode(raw: String?): PairedStreamTaskDescriptor? {
            val trimmed = raw?.trim() ?: return null
            return when {
                trimmed.startsWith(PREFIX_PAIRED) -> decodePaired(trimmed.removePrefix(PREFIX_PAIRED))
                trimmed.startsWith(PREFIX_EXTRACT) -> decodeExtract(trimmed.removePrefix(PREFIX_EXTRACT))
                else -> null
            }
        }

        private fun decodePaired(payload: String): Paired? = runCatching {
            val obj = JSONObject(payload)
            val audioUrl = obj.optString(KEY_AUDIO_URL, "").trim()
            if (audioUrl.isEmpty()) return null
            Paired(
                audioUrl = audioUrl,
                videoMimeType = obj.optString(KEY_VIDEO_MIME, "").takeIf { it.isNotBlank() },
                audioMimeType = obj.optString(KEY_AUDIO_MIME, "").takeIf { it.isNotBlank() },
                videoExpectedBytes = obj.optLong(KEY_VIDEO_BYTES, -1L),
                audioExpectedBytes = obj.optLong(KEY_AUDIO_BYTES, -1L),
                audioHeaders = parseStringMap(obj.optJSONObject(KEY_AUDIO_HEADERS)),
                videoFormatId = obj.optString(KEY_VIDEO_FORMAT_ID, "").takeIf { it.isNotBlank() },
                audioFormatId = obj.optString(KEY_AUDIO_FORMAT_ID, "").takeIf { it.isNotBlank() }
            )
        }.getOrNull()

        private fun decodeExtract(payload: String): LazyPlaylistExtract? = runCatching {
            val obj = JSONObject(payload)
            val pageUrl = obj.optString(KEY_PAGE_URL, "").trim()
            if (pageUrl.isEmpty()) return null
            val presetName = obj.optString(KEY_PRESET, MediaQualityPreset.BEST_QUALITY.name)
            val preset = runCatching { MediaQualityPreset.valueOf(presetName) }
                .getOrDefault(MediaQualityPreset.BEST_QUALITY)
            LazyPlaylistExtract(
                pageUrl = pageUrl,
                preset = preset,
                headers = parseStringMap(obj.optJSONObject(KEY_HEADERS))
            )
        }.getOrNull()

        private fun parseStringMap(obj: JSONObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optString(key, "").takeIf { it.isNotBlank() } ?: continue
                map[key] = value
            }
            return map
        }
    }
}
