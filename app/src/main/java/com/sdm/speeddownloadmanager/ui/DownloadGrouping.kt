package com.sdm.speeddownloadmanager.ui

import androidx.compose.runtime.Immutable
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.extractor.PhotoGalleryResult
import java.util.Locale

/**
 * Display row in the Downloads list: either a standalone single download card or a collapsible
 * group card wrapping 2+ visible items that share the same [DownloadItemUiModel.groupId].
 */
@Immutable
sealed interface DownloadListEntry {
    val listKey: String

    @Immutable
    data class SingleItem(
        val item: DownloadItemUiModel
    ) : DownloadListEntry {
        override val listKey: String
            get() = "task_${item.id}"
    }

    @Immutable
    data class Group(
        val groupId: String,
        val title: String,
        val items: List<DownloadItemUiModel>,
        val isExpanded: Boolean,
        val totalCount: Int,
        val completedCount: Int,
        val activeCount: Int,
        val downloadingCount: Int,
        val queuedCount: Int,
        val pausedCount: Int,
        val failedCount: Int,
        val aggregateSpeedBytesPerSec: Long,
        val aggregateProgressFraction: Float?,
        val totalKnownBytes: Long,
        val totalDownloadedBytes: Long,
        val hasDeletableStorageFiles: Boolean,
        val scheduledAt: Long? = null,
        val scheduleEndAt: Long? = null,
        val scheduleConstraints: Int = 0
    ) : DownloadListEntry {
        override val listKey: String
            get() = "group_$groupId"

        val itemIds: List<Long>
            get() = items.map { it.id }

        val canPauseAll: Boolean
            get() = activeCount > 0

        val canResumeAll: Boolean
            get() = pausedCount > 0

        val canRetryFailed: Boolean
            get() = failedCount > 0

        val isAllCompleted: Boolean
            get() = totalCount > 0 && completedCount == totalCount

        val isActiveTransfer: Boolean
            get() = downloadingCount > 0 || queuedCount > 0

        val hasActiveSchedule: Boolean
            get() = !isAllCompleted && scheduledAt != null && scheduledAt > 0L
    }
}

/**
 * Pure grouping & aggregation helpers for Downloads Collapsible Group Cards.
 */
object DownloadGroupingPolicy {

    private const val MAX_GROUP_TITLE_LENGTH = 80

    /**
     * Derives a concise, single-line human-readable group title from a multi-item [PhotoGalleryResult].
     */
    fun resolveGalleryGroupTitle(gallery: PhotoGalleryResult): String {
        val rawTitle = gallery.title
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        if (rawTitle.isNotEmpty()) {
            return if (rawTitle.length > MAX_GROUP_TITLE_LENGTH) {
                rawTitle.take(MAX_GROUP_TITLE_LENGTH - 1).trimEnd() + "…"
            } else {
                rawTitle
            }
        }
        val cleanAuthor = gallery.author?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
        if (cleanAuthor != null) {
            return "@$cleanAuthor"
        }
        val platformLabel = gallery.platform.trim().replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
        }
        return if (platformLabel.isNotEmpty()) "$platformLabel Gallery" else "Download Group"
    }

    /**
     * Groups sorted visible download items into [DownloadListEntry] rows:
     * - Items sharing a non-blank `groupId` with at least 2 visible items become a single
     *   [DownloadListEntry.Group] positioned at the first member's slot in [sortedItems].
     * - Child items inside a group are ordered naturally by `(queueOrder ASC, createdAt ASC, id ASC)`.
     * - Standalone items (`groupId == null`) or groups with only 1 visible item in the current
     *   filtered tab render as regular [DownloadListEntry.SingleItem] cards.
     */
    fun buildEntries(
        sortedItems: List<DownloadItemUiModel>,
        expandedGroupIds: Set<String>
    ): List<DownloadListEntry> {
        if (sortedItems.isEmpty()) return emptyList()

        val membersByGroupId = LinkedHashMap<String, MutableList<DownloadItemUiModel>>()
        for (item in sortedItems) {
            val gid = item.groupId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            membersByGroupId.getOrPut(gid) { mutableListOf() }.add(item)
        }

        val emittedGroups = HashSet<String>()
        val entries = ArrayList<DownloadListEntry>(sortedItems.size)

        for (item in sortedItems) {
            val gid = item.groupId?.trim()?.takeIf { it.isNotEmpty() }
            if (gid == null) {
                entries.add(DownloadListEntry.SingleItem(item))
                continue
            }

            val groupMembers = membersByGroupId[gid]
            if (groupMembers == null || groupMembers.size < 2) {
                entries.add(DownloadListEntry.SingleItem(item))
                continue
            }

            if (!emittedGroups.add(gid)) {
                continue
            }

            val orderedChildren = groupMembers.sortedWith(
                compareBy<DownloadItemUiModel>(
                    { it.queueOrder },
                    { it.createdAt },
                    { it.id }
                )
            )
            entries.add(
                buildGroupEntry(
                    groupId = gid,
                    items = orderedChildren,
                    isExpanded = gid in expandedGroupIds
                )
            )
        }

        return entries
    }

    internal fun buildGroupEntry(
        groupId: String,
        items: List<DownloadItemUiModel>,
        isExpanded: Boolean
    ): DownloadListEntry.Group {
        var completedCount = 0
        var activeCount = 0
        var downloadingCount = 0
        var queuedCount = 0
        var pausedCount = 0
        var failedCount = 0
        var aggregateSpeed = 0L
        var totalKnownBytes = 0L
        var totalDownloadedBytes = 0L
        var allBytesKnown = items.isNotEmpty()
        var hasDeletableStorageFiles = false

        for (item in items) {
            when (item.status) {
                DownloadStatus.COMPLETED -> {
                    completedCount++
                    if (!item.exportedUri.isNullOrBlank()) {
                        hasDeletableStorageFiles = true
                    }
                }
                DownloadStatus.DOWNLOADING -> {
                    activeCount++
                    downloadingCount++
                    aggregateSpeed += item.speedBytesPerSec.coerceAtLeast(0L)
                }
                DownloadStatus.MERGING -> {
                    activeCount++
                    downloadingCount++
                }
                DownloadStatus.QUEUED -> {
                    activeCount++
                    queuedCount++
                }
                DownloadStatus.PAUSED,
                DownloadStatus.CANCELLED -> {
                    pausedCount++
                }
                DownloadStatus.FAILED -> {
                    failedCount++
                }
            }

            if (item.totalBytes > 0L) {
                totalKnownBytes += item.totalBytes
                totalDownloadedBytes += if (item.status == DownloadStatus.COMPLETED) {
                    item.totalBytes
                } else {
                    item.downloadedBytes.coerceIn(0L, item.totalBytes)
                }
            } else if (item.status == DownloadStatus.COMPLETED && item.downloadedBytes > 0L) {
                totalKnownBytes += item.downloadedBytes
                totalDownloadedBytes += item.downloadedBytes
            } else {
                allBytesKnown = false
                totalDownloadedBytes += item.downloadedBytes.coerceAtLeast(0L)
            }
        }

        val progressFraction: Float? = when {
            items.isEmpty() -> null
            completedCount == items.size -> 1f
            allBytesKnown && totalKnownBytes > 0L ->
                (totalDownloadedBytes.toDouble() / totalKnownBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            else -> {
                val sumFractions = items.sumOf { item ->
                    when (item.status) {
                        DownloadStatus.COMPLETED -> 1.0
                        else -> (item.progressFraction ?: 0f).toDouble()
                    }
                }
                (sumFractions / items.size.toDouble()).toFloat().coerceIn(0f, 1f)
            }
        }

        val title = items.firstNotNullOfOrNull { it.groupTitle?.trim()?.takeIf(String::isNotEmpty) }
            ?: items.firstOrNull()?.fileName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
            ?: "Download Group"

        val scheduledMember = items
            .filter { it.status != DownloadStatus.COMPLETED && it.scheduledAt != null && it.scheduledAt > 0L }
            .minByOrNull { it.scheduledAt ?: Long.MAX_VALUE }

        return DownloadListEntry.Group(
            groupId = groupId,
            title = title,
            items = items,
            isExpanded = isExpanded,
            totalCount = items.size,
            completedCount = completedCount,
            activeCount = activeCount,
            downloadingCount = downloadingCount,
            queuedCount = queuedCount,
            pausedCount = pausedCount,
            failedCount = failedCount,
            aggregateSpeedBytesPerSec = aggregateSpeed,
            aggregateProgressFraction = progressFraction,
            totalKnownBytes = totalKnownBytes,
            totalDownloadedBytes = totalDownloadedBytes,
            hasDeletableStorageFiles = hasDeletableStorageFiles,
            scheduledAt = scheduledMember?.scheduledAt,
            scheduleEndAt = scheduledMember?.scheduleEndAt,
            scheduleConstraints = scheduledMember?.scheduleConstraints ?: 0
        )
    }
}
