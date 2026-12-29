package com.sdm.speeddownloadmanager.ui

import androidx.compose.runtime.Immutable
import com.sdm.speeddownloadmanager.engine.DownloadStatus

/**
 * Adaptive set of batch actions available for the currently selected download tasks.
 */
@Immutable
data class BatchSelectionActions(
    val selectedCount: Int = 0,
    val allVisibleSelected: Boolean = false,
    val pausableIds: List<Long> = emptyList(),
    val resumableIds: List<Long> = emptyList(),
    val retryableIds: List<Long> = emptyList(),
    val shareableIds: List<Long> = emptyList(),
    val completedWithFileCount: Int = 0
) {
    val canPause: Boolean
        get() = pausableIds.isNotEmpty()

    val canResume: Boolean
        get() = resumableIds.isNotEmpty()

    val canRetry: Boolean
        get() = retryableIds.isNotEmpty()

    /**
     * Share is enabled only when every selected item is COMPLETED and has a valid exported file URI.
     */
    val canShare: Boolean
        get() = selectedCount > 0 && shareableIds.size == selectedCount

    val canDelete: Boolean
        get() = selectedCount > 0

    val hasDeletableStorageFiles: Boolean
        get() = completedWithFileCount > 0
}

/**
 * Minimal snapshot of a task required to execute a batch action, decoupled from Android/Room types
 * so batch pause/resume/retry/delete orchestration can be unit-tested deterministically.
 */
data class BatchTaskSnapshot(
    val id: Long,
    val status: DownloadStatus,
    val exportedUri: String? = null
)

data class BatchDeleteSummary(
    val deletedTaskCount: Int,
    val deletedStorageFileCount: Int
)

enum class GroupSelectionState {
    NONE,
    PARTIAL,
    ALL
}

/**
 * Pure state-transition and eligibility rules for Downloads multi-select mode.
 */
object DownloadMultiSelectPolicy {

    fun toggleSelection(selectedIds: Set<Long>, taskId: Long): Set<Long> {
        return if (taskId in selectedIds) {
            selectedIds - taskId
        } else {
            selectedIds + taskId
        }
    }

    /**
     * Toggles selection for an entire group of tasks:
     * - If all items in [groupItemIds] are already selected -> removes all of them from selection.
     * - Otherwise -> adds all items in [groupItemIds] to selection.
     */
    fun toggleGroupSelection(
        selectedIds: Set<Long>,
        groupItemIds: Collection<Long>
    ): Set<Long> {
        if (groupItemIds.isEmpty()) return selectedIds
        val groupSet = groupItemIds.toCollection(LinkedHashSet())
        val allGroupSelected = groupSet.all { it in selectedIds }
        return if (allGroupSelected) {
            selectedIds - groupSet
        } else {
            selectedIds + groupSet
        }
    }

    fun resolveGroupSelectionState(
        selectedIds: Set<Long>,
        groupItemIds: Collection<Long>
    ): GroupSelectionState {
        if (groupItemIds.isEmpty() || selectedIds.isEmpty()) return GroupSelectionState.NONE
        var selectedCount = 0
        for (id in groupItemIds) {
            if (id in selectedIds) selectedCount++
        }
        return when {
            selectedCount == 0 -> GroupSelectionState.NONE
            selectedCount == groupItemIds.size -> GroupSelectionState.ALL
            else -> GroupSelectionState.PARTIAL
        }
    }

    /**
     * Selects all visible items in the active tab, or clears the selection when every visible item
     * is already selected. Never selects items hidden in other tabs/filters.
     */
    fun toggleSelectAllVisible(
        selectedIds: Set<Long>,
        visibleIds: Collection<Long>
    ): Set<Long> {
        if (visibleIds.isEmpty()) return selectedIds
        val visibleSet = visibleIds.toCollection(LinkedHashSet())
        val allVisibleAlreadySelected = visibleSet.all { it in selectedIds }
        return if (allVisibleAlreadySelected) {
            emptySet()
        } else {
            visibleSet
        }
    }

    fun sanitizeSelection(selectedIds: Set<Long>, validIds: Set<Long>): Set<Long> {
        if (selectedIds.isEmpty()) return emptySet()
        return selectedIds.filterTo(LinkedHashSet()) { it in validIds }
    }

    fun computeBatchActions(
        allItems: List<DownloadItemUiModel>,
        visibleItemIds: Set<Long>,
        selectedIds: Set<Long>
    ): BatchSelectionActions {
        if (selectedIds.isEmpty()) {
            return BatchSelectionActions()
        }

        val selectedItems = allItems.filter { it.id in selectedIds }
        if (selectedItems.isEmpty()) {
            return BatchSelectionActions()
        }

        val pausableIds = mutableListOf<Long>()
        val resumableIds = mutableListOf<Long>()
        val retryableIds = mutableListOf<Long>()
        val shareableIds = mutableListOf<Long>()
        var completedWithFileCount = 0

        for (item in selectedItems) {
            when (item.status) {
                DownloadStatus.DOWNLOADING,
                DownloadStatus.QUEUED,
                DownloadStatus.MERGING -> pausableIds.add(item.id)

                DownloadStatus.PAUSED,
                DownloadStatus.CANCELLED -> resumableIds.add(item.id)

                DownloadStatus.FAILED -> retryableIds.add(item.id)

                DownloadStatus.COMPLETED -> {
                    if (!item.exportedUri.isNullOrBlank()) {
                        shareableIds.add(item.id)
                        completedWithFileCount++
                    }
                }
            }
        }

        val allVisibleSelected = visibleItemIds.isNotEmpty() &&
            visibleItemIds.all { it in selectedIds }

        return BatchSelectionActions(
            selectedCount = selectedItems.size,
            allVisibleSelected = allVisibleSelected,
            pausableIds = pausableIds,
            resumableIds = resumableIds,
            retryableIds = retryableIds,
            shareableIds = shareableIds,
            completedWithFileCount = completedWithFileCount
        )
    }

    /**
     * Resolves the tightest shared MIME type for single or multi-file share intents:
     * - Identical concrete MIME types -> exact MIME type (e.g. `video/mp4`)
     * - Same primary family -> `<type>/\*` (e.g. `image/\*`)
     * - Mixed or unknown -> `\*\/\*`
     */
    fun resolveCommonShareMimeType(mimeTypes: Collection<String?>): String {
        val normalized = mimeTypes.mapNotNull { raw ->
            raw?.trim()
                ?.lowercase()
                ?.substringBefore(';')
                ?.takeIf { it.contains('/') && it != "*/*" && it != "application/octet-stream" }
        }
        if (normalized.isEmpty()) return "*/*"
        val first = normalized.first()
        if (normalized.all { it == first }) return first
        val primaryType = first.substringBefore('/')
        return if (primaryType.isNotBlank() && normalized.all { it.substringBefore('/') == primaryType }) {
            "$primaryType/*"
        } else {
            "*/*"
        }
    }

    suspend fun pauseSelectedTasks(
        selectedIds: Collection<Long>,
        loadTask: suspend (Long) -> BatchTaskSnapshot?,
        onPauseTask: suspend (Long) -> Unit
    ): Int {
        var count = 0
        for (taskId in selectedIds) {
            val task = loadTask(taskId) ?: continue
            if (task.status.isActive) {
                onPauseTask(taskId)
                count++
            }
        }
        return count
    }

    suspend fun resumeSelectedTasks(
        selectedIds: Collection<Long>,
        loadTask: suspend (Long) -> BatchTaskSnapshot?,
        onResumeTask: suspend (Long) -> Unit
    ): Int {
        var count = 0
        for (taskId in selectedIds) {
            val task = loadTask(taskId) ?: continue
            if (task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.CANCELLED) {
                onResumeTask(taskId)
                count++
            }
        }
        return count
    }

    suspend fun retrySelectedTasks(
        selectedIds: Collection<Long>,
        loadTask: suspend (Long) -> BatchTaskSnapshot?,
        onRetryTask: suspend (Long) -> Unit
    ): Int {
        var count = 0
        for (taskId in selectedIds) {
            val task = loadTask(taskId) ?: continue
            if (task.status == DownloadStatus.FAILED) {
                onRetryTask(taskId)
                count++
            }
        }
        return count
    }

    suspend fun deleteSelectedTasks(
        selectedIds: Collection<Long>,
        deleteFilesFromStorage: Boolean,
        loadTask: suspend (Long) -> BatchTaskSnapshot?,
        onDeleteActiveTask: suspend (Long) -> Unit,
        onDeleteInactiveTask: suspend (Long) -> Unit,
        onDeleteExportedFile: suspend (String) -> Boolean
    ): BatchDeleteSummary {
        var deletedTasks = 0
        var deletedFiles = 0
        for (taskId in selectedIds) {
            val task = loadTask(taskId) ?: continue
            if (task.status.isActive) {
                onDeleteActiveTask(taskId)
            } else {
                if (deleteFilesFromStorage &&
                    task.status == DownloadStatus.COMPLETED &&
                    !task.exportedUri.isNullOrBlank()
                ) {
                    if (onDeleteExportedFile(task.exportedUri)) {
                        deletedFiles++
                    }
                }
                onDeleteInactiveTask(taskId)
            }
            deletedTasks++
        }
        return BatchDeleteSummary(
            deletedTaskCount = deletedTasks,
            deletedStorageFileCount = deletedFiles
        )
    }
}
