package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.engine.DownloadPriority
import com.sdm.speeddownloadmanager.ui.FormatUtils
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class QueueExportEntry(
    val url: String,
    val fileName: String = "",
    val priority: Int = DownloadPriority.NORMAL,
    val speedLimitKbps: Int = 0,
    val targetSubdir: String = "",
    val groupTitle: String = ""
)

data class QueueImportResult(
    val entries: List<QueueExportEntry>,
    val skippedInvalidCount: Int
)

/**
 * Exports and imports download queues in either structured JSON (`sdm-queue-*.json`)
 * or plain newline-delimited `.txt` URL lists.
 */
object QueueExportImportManager {

    const val SCHEMA_VERSION = 1

    fun defaultExportFileName(epochMs: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("yyyyMMdd", Locale.US)
        return "sdm-queue-${formatter.format(Date(epochMs))}.json"
    }

    fun exportToJson(
        tasks: List<DownloadTaskEntity>,
        appVersion: String = "1.5.0",
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val itemsArray = JSONArray()
        for (task in tasks) {
            if (!FormatUtils.isValidHttpUrl(task.url)) continue
            itemsArray.put(
                JSONObject().apply {
                    put("url", task.url.trim())
                    put("fileName", task.fileName.trim())
                    put("priority", DownloadPriority.normalize(task.priority))
                    if (task.speedLimitKbps > 0) {
                        put("speedLimitKbps", task.speedLimitKbps)
                    }
                    if (task.targetSubdir.isNotBlank()) {
                        put("targetSubdir", task.targetSubdir.trim())
                    }
                    if (!task.groupTitle.isNullOrBlank()) {
                        put("groupTitle", task.groupTitle.trim())
                    }
                }
            )
        }
        return JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("appVersion", appVersion)
            put("exportedAtMs", exportedAtMs)
            put("items", itemsArray)
        }.toString(2)
    }

    fun exportToPlainText(tasks: List<DownloadTaskEntity>): String {
        val sb = StringBuilder()
        sb.appendLine("# Speed Download Manager Queue Export")
        for (task in tasks) {
            if (FormatUtils.isValidHttpUrl(task.url)) {
                sb.appendLine(task.url.trim())
            }
        }
        return sb.toString()
    }

    /**
     * Auto-detects JSON queue format vs plain-text URL list, validates all URLs, and deduplicates
     * by normalized URL while preserving original order.
     */
    fun importFromTextOrJson(rawContent: String): QueueImportResult {
        val trimmed = rawContent.trim()
        if (trimmed.isEmpty()) {
            return QueueImportResult(emptyList(), 0)
        }

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val jsonParsed = parseJsonQueue(trimmed)
            if (jsonParsed != null) {
                return jsonParsed
            }
        }

        // Plain-text fallback (1 URL per line, `#` comments ignored)
        val seen = LinkedHashSet<String>()
        val entries = ArrayList<QueueExportEntry>()
        var skipped = 0
        for (rawLine in trimmed.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (!FormatUtils.isValidHttpUrl(line)) {
                skipped++
                continue
            }
            if (seen.add(line)) {
                entries.add(QueueExportEntry(url = line))
            }
        }
        return QueueImportResult(entries, skipped)
    }

    private fun parseJsonQueue(trimmed: String): QueueImportResult? {
        val itemsArray: JSONArray = try {
            if (trimmed.startsWith("{")) {
                val root = JSONObject(trimmed)
                root.optJSONArray("items") ?: return null
            } else {
                JSONArray(trimmed)
            }
        } catch (_: Exception) {
            return null
        }

        val seen = LinkedHashSet<String>()
        val entries = ArrayList<QueueExportEntry>()
        var skipped = 0
        for (i in 0 until itemsArray.length()) {
            val obj = itemsArray.optJSONObject(i)
            if (obj == null) {
                skipped++
                continue
            }
            val url = obj.optString("url", "").trim()
            if (!FormatUtils.isValidHttpUrl(url)) {
                skipped++
                continue
            }
            if (!seen.add(url)) continue
            entries.add(
                QueueExportEntry(
                    url = url,
                    fileName = obj.optString("fileName", "").trim(),
                    priority = DownloadPriority.normalize(obj.optInt("priority", DownloadPriority.NORMAL)),
                    speedLimitKbps = obj.optInt("speedLimitKbps", 0).coerceAtLeast(0),
                    targetSubdir = FileCategoryMapper.sanitizeTargetSubdir(obj.optString("targetSubdir", "")),
                    groupTitle = obj.optString("groupTitle", "").trim()
                )
            )
        }
        return QueueImportResult(entries, skipped)
    }
}
