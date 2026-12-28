package com.sdm.speeddownloadmanager.ui

import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DownloadMultiSelectTest {

    @Test
    fun toggleSelection_addsAndRemovesItemsCleanly() {
        val afterFirst = DownloadMultiSelectPolicy.toggleSelection(emptySet(), 1L)
        assertEquals(setOf(1L), afterFirst)

        val afterSecond = DownloadMultiSelectPolicy.toggleSelection(afterFirst, 2L)
        assertEquals(setOf(1L, 2L), afterSecond)

        val afterUncheckFirst = DownloadMultiSelectPolicy.toggleSelection(afterSecond, 1L)
        assertEquals(setOf(2L), afterUncheckFirst)

        val afterUncheckLast = DownloadMultiSelectPolicy.toggleSelection(afterUncheckFirst, 2L)
        assertTrue(afterUncheckLast.isEmpty())
    }

    @Test
    fun toggleSelectAllVisible_scopesStrictlyToVisibleTabAndTogglesToClear() {
        val completedTabVisibleIds = listOf(10L, 11L, 12L)

        // Partial selection -> selects all visible items in active tab only
        val selectedAll = DownloadMultiSelectPolicy.toggleSelectAllVisible(
            selectedIds = setOf(10L),
            visibleIds = completedTabVisibleIds
        )
        assertEquals(setOf(10L, 11L, 12L), selectedAll)

        // All visible already selected -> clears selection
        val cleared = DownloadMultiSelectPolicy.toggleSelectAllVisible(
            selectedIds = selectedAll,
            visibleIds = completedTabVisibleIds
        )
        assertTrue(cleared.isEmpty())

        // Empty visible list -> preserves selection safely
        val unchanged = DownloadMultiSelectPolicy.toggleSelectAllVisible(
            selectedIds = setOf(10L),
            visibleIds = emptyList()
        )
        assertEquals(setOf(10L), unchanged)
    }

    @Test
    fun sanitizeSelection_removesDeletedTaskIds() {
        val sanitized = DownloadMultiSelectPolicy.sanitizeSelection(
            selectedIds = setOf(1L, 2L, 99L),
            validIds = setOf(1L, 3L)
        )
        assertEquals(setOf(1L), sanitized)
    }

    @Test
    fun computeBatchActions_onlyActiveSelection_enablesPauseAndDeleteOnly() {
        val items = listOf(
            sampleItem(id = 1L, status = DownloadStatus.DOWNLOADING),
            sampleItem(id = 2L, status = DownloadStatus.QUEUED),
            sampleItem(id = 3L, status = DownloadStatus.COMPLETED, exportedUri = "content://media/external/downloads/3")
        )

        val actions = DownloadMultiSelectPolicy.computeBatchActions(
            allItems = items,
            visibleItemIds = setOf(1L, 2L),
            selectedIds = setOf(1L, 2L)
        )

        assertEquals(2, actions.selectedCount)
        assertTrue(actions.allVisibleSelected)
        assertTrue(actions.canPause)
        assertEquals(listOf(1L, 2L), actions.pausableIds)
        assertFalse(actions.canResume)
        assertFalse(actions.canRetry)
        assertFalse(actions.canShare)
        assertTrue(actions.canDelete)
        assertFalse(actions.hasDeletableStorageFiles)
    }

    @Test
    fun computeBatchActions_onlyPausedSelection_enablesResumeAndDeleteOnly() {
        val items = listOf(
            sampleItem(id = 1L, status = DownloadStatus.PAUSED),
            sampleItem(id = 2L, status = DownloadStatus.PAUSED)
        )

        val actions = DownloadMultiSelectPolicy.computeBatchActions(
            allItems = items,
            visibleItemIds = setOf(1L, 2L),
            selectedIds = setOf(1L)
        )

        assertEquals(1, actions.selectedCount)
        assertFalse(actions.allVisibleSelected)
        assertFalse(actions.canPause)
        assertTrue(actions.canResume)
        assertEquals(listOf(1L), actions.resumableIds)
        assertFalse(actions.canRetry)
        assertFalse(actions.canShare)
        assertTrue(actions.canDelete)
    }

    @Test
    fun computeBatchActions_onlyFailedSelection_enablesRetryAndDeleteOnly() {
        val items = listOf(
            sampleItem(id = 1L, status = DownloadStatus.FAILED),
            sampleItem(id = 2L, status = DownloadStatus.FAILED)
        )

        val actions = DownloadMultiSelectPolicy.computeBatchActions(
            allItems = items,
            visibleItemIds = setOf(1L, 2L),
            selectedIds = setOf(1L, 2L)
        )

        assertFalse(actions.canPause)
        assertFalse(actions.canResume)
        assertTrue(actions.canRetry)
        assertEquals(listOf(1L, 2L), actions.retryableIds)
        assertFalse(actions.canShare)
        assertTrue(actions.canDelete)
    }

    @Test
    fun computeBatchActions_allCompletedWithValidUris_enablesShareAndStorageDelete() {
        val items = listOf(
            sampleItem(id = 1L, status = DownloadStatus.COMPLETED, exportedUri = "content://media/external/downloads/1"),
            sampleItem(id = 2L, status = DownloadStatus.COMPLETED, exportedUri = "content://media/external/downloads/2")
        )

        val actions = DownloadMultiSelectPolicy.computeBatchActions(
            allItems = items,
            visibleItemIds = setOf(1L, 2L),
            selectedIds = setOf(1L, 2L)
        )

        assertFalse(actions.canPause)
        assertFalse(actions.canResume)
        assertFalse(actions.canRetry)
        assertTrue(actions.canShare)
        assertEquals(listOf(1L, 2L), actions.shareableIds)
        assertTrue(actions.canDelete)
        assertTrue(actions.hasDeletableStorageFiles)
        assertEquals(2, actions.completedWithFileCount)
    }

    @Test
    fun computeBatchActions_completedWithMissingUri_disablesShare() {
        val items = listOf(
            sampleItem(id = 1L, status = DownloadStatus.COMPLETED, exportedUri = "content://media/external/downloads/1"),
            sampleItem(id = 2L, status = DownloadStatus.COMPLETED, exportedUri = null)
        )

        val actions = DownloadMultiSelectPolicy.computeBatchActions(
            allItems = items,
            visibleItemIds = setOf(1L, 2L),
            selectedIds = setOf(1L, 2L)
        )

        assertFalse("Share must be disabled when any selected item has no exportedUri", actions.canShare)
        assertTrue(actions.hasDeletableStorageFiles)
        assertEquals(1, actions.completedWithFileCount)
    }

    @Test
    fun computeBatchActions_mixedStatuses_enablesAdaptiveSubsetAndDisablesShare() {
        val items = listOf(
            sampleItem(id = 1L, status = DownloadStatus.DOWNLOADING),
            sampleItem(id = 2L, status = DownloadStatus.PAUSED),
            sampleItem(id = 3L, status = DownloadStatus.FAILED),
            sampleItem(id = 4L, status = DownloadStatus.COMPLETED, exportedUri = "content://media/external/downloads/4")
        )

        val actions = DownloadMultiSelectPolicy.computeBatchActions(
            allItems = items,
            visibleItemIds = setOf(1L, 2L, 3L, 4L),
            selectedIds = setOf(1L, 2L, 3L, 4L)
        )

        assertEquals(4, actions.selectedCount)
        assertTrue(actions.allVisibleSelected)
        assertTrue(actions.canPause)
        assertTrue(actions.canResume)
        assertTrue(actions.canRetry)
        assertFalse("Share must be disabled for mixed statuses", actions.canShare)
        assertTrue(actions.canDelete)
        assertTrue(actions.hasDeletableStorageFiles)
        assertEquals(1, actions.completedWithFileCount)
    }

    @Test
    fun resolveCommonShareMimeType_resolvesExactFamilyOrWildcard() {
        assertEquals(
            "video/mp4",
            DownloadMultiSelectPolicy.resolveCommonShareMimeType(listOf("video/mp4", "video/mp4"))
        )
        assertEquals(
            "image/*",
            DownloadMultiSelectPolicy.resolveCommonShareMimeType(listOf("image/jpeg", "image/png"))
        )
        assertEquals(
            "*/*",
            DownloadMultiSelectPolicy.resolveCommonShareMimeType(listOf("video/mp4", "application/pdf"))
        )
        assertEquals(
            "*/*",
            DownloadMultiSelectPolicy.resolveCommonShareMimeType(listOf(null, "", "application/octet-stream"))
        )
    }

    @Test
    fun batchActionDispatch_pauseResumeRetryTargetOnlyMatchingStatuses() = runBlocking {
        val tasks = mapOf(
            1L to BatchTaskSnapshot(1L, DownloadStatus.DOWNLOADING),
            2L to BatchTaskSnapshot(2L, DownloadStatus.QUEUED),
            3L to BatchTaskSnapshot(3L, DownloadStatus.PAUSED),
            4L to BatchTaskSnapshot(4L, DownloadStatus.FAILED),
            5L to BatchTaskSnapshot(5L, DownloadStatus.COMPLETED, "content://media/external/downloads/5")
        )

        val paused = mutableListOf<Long>()
        val pausedCount = DownloadMultiSelectPolicy.pauseSelectedTasks(
            selectedIds = tasks.keys,
            loadTask = { tasks[it] },
            onPauseTask = { paused.add(it) }
        )
        assertEquals(2, pausedCount)
        assertEquals(listOf(1L, 2L), paused)

        val resumed = mutableListOf<Long>()
        val resumedCount = DownloadMultiSelectPolicy.resumeSelectedTasks(
            selectedIds = tasks.keys,
            loadTask = { tasks[it] },
            onResumeTask = { resumed.add(it) }
        )
        assertEquals(1, resumedCount)
        assertEquals(listOf(3L), resumed)

        val retried = mutableListOf<Long>()
        val retriedCount = DownloadMultiSelectPolicy.retrySelectedTasks(
            selectedIds = tasks.keys,
            loadTask = { tasks[it] },
            onRetryTask = { retried.add(it) }
        )
        assertEquals(1, retriedCount)
        assertEquals(listOf(4L), retried)
    }

    @Test
    fun deleteSelectedTasks_respectsDeleteFilesFromStorageFlag() = runBlocking {
        val tasks = mapOf(
            1L to BatchTaskSnapshot(1L, DownloadStatus.DOWNLOADING),
            2L to BatchTaskSnapshot(2L, DownloadStatus.FAILED),
            3L to BatchTaskSnapshot(3L, DownloadStatus.COMPLETED, "content://media/external/downloads/3"),
            4L to BatchTaskSnapshot(4L, DownloadStatus.COMPLETED, "content://media/external/downloads/4")
        )

        // When deleteFilesFromStorage == false -> never touches storage files
        val activeDeletedNoFiles = mutableListOf<Long>()
        val inactiveDeletedNoFiles = mutableListOf<Long>()
        val storageDeletedNoFiles = mutableListOf<String>()

        val summaryNoFiles = DownloadMultiSelectPolicy.deleteSelectedTasks(
            selectedIds = tasks.keys,
            deleteFilesFromStorage = false,
            loadTask = { tasks[it] },
            onDeleteActiveTask = { activeDeletedNoFiles.add(it) },
            onDeleteInactiveTask = { inactiveDeletedNoFiles.add(it) },
            onDeleteExportedFile = { uri ->
                storageDeletedNoFiles.add(uri)
                true
            }
        )
        assertEquals(4, summaryNoFiles.deletedTaskCount)
        assertEquals(0, summaryNoFiles.deletedStorageFileCount)
        assertEquals(listOf(1L), activeDeletedNoFiles)
        assertEquals(listOf(2L, 3L, 4L), inactiveDeletedNoFiles)
        assertTrue(storageDeletedNoFiles.isEmpty())

        // When deleteFilesFromStorage == true -> deletes completed exported files, still removes all tasks
        val activeDeletedWithFiles = mutableListOf<Long>()
        val inactiveDeletedWithFiles = mutableListOf<Long>()
        val storageDeletedAttempted = mutableListOf<String>()

        val summaryWithFiles = DownloadMultiSelectPolicy.deleteSelectedTasks(
            selectedIds = tasks.keys,
            deleteFilesFromStorage = true,
            loadTask = { tasks[it] },
            onDeleteActiveTask = { activeDeletedWithFiles.add(it) },
            onDeleteInactiveTask = { inactiveDeletedWithFiles.add(it) },
            onDeleteExportedFile = { uri ->
                storageDeletedAttempted.add(uri)
                // Simulate file #4 already missing from storage
                uri.endsWith("/3")
            }
        )
        assertEquals(4, summaryWithFiles.deletedTaskCount)
        assertEquals(1, summaryWithFiles.deletedStorageFileCount)
        assertEquals(listOf(1L), activeDeletedWithFiles)
        assertEquals(listOf(2L, 3L, 4L), inactiveDeletedWithFiles)
        assertEquals(
            listOf("content://media/external/downloads/3", "content://media/external/downloads/4"),
            storageDeletedAttempted
        )
    }

    @Test
    fun multiSelectPlurals_existInBothEnglishAndIndonesian() {
        val enPlurals = parsePluralNames(resolveResFile("values/strings.xml"))
        val idPlurals = parsePluralNames(resolveResFile("values-in/strings.xml"))

        val expected = setOf(
            "selection_count_plural",
            "dialog_delete_selected_title_plural",
            "msg_selected_paused_plural",
            "msg_selected_resumed_plural",
            "msg_selected_retried_plural",
            "msg_selected_deleted_plural",
            "msg_selected_deleted_with_files_plural"
        )
        assertTrue("Missing EN plurals: ${expected - enPlurals}", enPlurals.containsAll(expected))
        assertTrue("Missing ID plurals: ${expected - idPlurals}", idPlurals.containsAll(expected))
        assertEquals("EN and ID plurals must stay in 1:1 parity", enPlurals, idPlurals)
    }

    private fun sampleItem(
        id: Long,
        status: DownloadStatus,
        exportedUri: String? = null,
        mimeType: String = "video/mp4"
    ): DownloadItemUiModel = DownloadItemUiModel(
        id = id,
        url = "https://example.com/file_$id.mp4",
        fileName = "file_$id.mp4",
        mimeType = mimeType,
        totalBytes = 10_000L,
        downloadedBytes = if (status == DownloadStatus.COMPLETED) 10_000L else 2_500L,
        configuredThreads = 4,
        activeThreads = if (status == DownloadStatus.DOWNLOADING) 4 else 0,
        supportsRange = true,
        status = status,
        downloadType = DownloadType.DIRECT,
        totalSegments = 0,
        completedSegments = 0,
        speedBytesPerSec = if (status == DownloadStatus.DOWNLOADING) 1_024L else 0L,
        etaSeconds = null,
        errorMessage = if (status == DownloadStatus.FAILED) "Network timeout" else null,
        exportedUri = exportedUri
    )

    private fun resolveResFile(relativeResPath: String): File {
        val candidates = listOf(
            File("src/main/res/$relativeResPath"),
            File("app/src/main/res/$relativeResPath")
        )
        return candidates.first { it.exists() }
    }

    private fun parsePluralNames(xmlFile: File): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
        val nodes = doc.getElementsByTagName("plurals")
        val names = LinkedHashSet<String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            val name = element.getAttribute("name")
            if (name.isNotBlank()) {
                names.add(name)
            }
        }
        return names
    }
}
