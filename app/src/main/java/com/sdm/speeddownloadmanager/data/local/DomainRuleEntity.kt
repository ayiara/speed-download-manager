package com.sdm.speeddownloadmanager.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Per-domain download override rule persisted in Room (`domain_rules`).
 *
 * - [hostPattern]: normalized lowercase host or wildcard pattern (e.g. `youtube.com`, `*.pixeldrain.com`).
 * - [threadCount]: `0` inherits the global default; `1..16` overrides concurrent threads.
 * - [speedLimitKbps]: `0` inherits the global/scheduled limit; `> 0` caps speed for matching hosts.
 * - [targetSubdir]: optional custom subfolder relative to the download root.
 * - [customHeadersJson]: optional JSON map of extra HTTP headers (merged with task headers).
 * - [useBrowserCookies]: when `true`, Speed Browser cookies for this host are forwarded to `yt-dlp` / HTTP downloads.
 */
@Entity(
    tableName = "domain_rules",
    indices = [Index(value = ["hostPattern"], unique = true)]
)
data class DomainRuleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val hostPattern: String,
    val threadCount: Int = 0,
    val speedLimitKbps: Int = 0,
    val targetSubdir: String = "",
    val customHeadersJson: String = "",
    val useBrowserCookies: Boolean = false,
    val enabled: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
)
