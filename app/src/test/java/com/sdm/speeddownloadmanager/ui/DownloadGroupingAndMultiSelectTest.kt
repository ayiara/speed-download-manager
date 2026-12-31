package com.sdm.speeddownloadmanager.ui

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.extractor.ExtractedPhotoItem
import com.sdm.speeddownloadmanager.engine.extractor.PhotoGalleryHtmlParser
import com.sdm.speeddownloadmanager.engine.extractor.PhotoGalleryResult
import com.sdm.speeddownloadmanager.engine.extractor.SdmExtractorDownloadEnqueuer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadGroupingAndMultiSelectTest {

    // -------------------------------------------------------------------------
    // 1. Auto-grouping during multi-item gallery/carousel enqueue
    // -------------------------------------------------------------------------

    @Test
    fun enqueuePhotoGalleryItems_assignsSharedUuidGroupIdForMultiItemAndNullForSingleItem() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repository = DownloadRepository(db.downloadDao(), app, FileExporter())
            val settingsRepository = SettingsRepository(app)
            val enqueuer = SdmExtractorDownloadEnqueuer(app, repository, settingsRepository)

            val carouselGallery = PhotoGalleryResult(
                id = "CxCarousel123",
                platform = PhotoGalleryHtmlParser.PLATFORM_INSTAGRAM,
                title = "Kyoto Autumn Walk",
                author = "traveler_jp",
                webpageUrl = "https://www.instagram.com/p/CxCarousel123/",
                items = listOf(
                    ExtractedPhotoItem("s1", "https://cdn.example.com/1.jpg", extension = "jpg"),
                    ExtractedPhotoItem("s2", "https://cdn.example.com/2.jpg", extension = "jpg"),
                    ExtractedPhotoItem("s3", "https://cdn.example.com/3.mp4", extension = "mp4", isVideo = true)
                )
            )

            // 3 items -> auto-grouped with shared UUID groupId, uniform title, sequential queueOrder
            val multiResult = enqueuer.enqueuePhotoGalleryItems(
                gallery = carouselGallery,
                selectedItems = carouselGallery.items,
                startImmediately = false
            )
            assertTrue(multiResult.isSuccess)
            assertEquals(3, multiResult.getOrThrow())

            val tasks = db.downloadDao().getAllTasks()
            assertEquals(3, tasks.size)
            val groupIds = tasks.map { it.groupId }.toSet()
            assertEquals("All 3 carousel items must share a single UUID groupId", 1, groupIds.size)
            val sharedGroupId = groupIds.single()
            assertNotNull(sharedGroupId)
            assertTrue(sharedGroupId!!.length >= 32)
            assertTrue(tasks.all { it.groupTitle == "Kyoto Autumn Walk" })
            assertEquals(listOf(0, 1, 2), tasks.map { it.queueOrder })

            val byGroup = db.downloadDao().getTasksByGroupId(sharedGroupId)
            assertEquals(3, byGroup.size)

            // Single item -> groupId must remain null so it displays as a regular card
            val singleGallery = PhotoGalleryResult(
                id = "singlePin99",
                platform = PhotoGalleryHtmlParser.PLATFORM_PINTEREST,
                title = "Single Wallpaper",
                author = "designer",
                webpageUrl = "https://www.pinterest.com/pin/999999/",
                items = listOf(
                    ExtractedPhotoItem("p1", "https://i.pinimg.com/originals/aa/bb/cc/wall.jpg")
                )
            )
            val singleResult = enqueuer.enqueuePhotoGalleryItems(
                gallery = singleGallery,
                selectedItems = singleGallery.items,
                startImmediately = false
            )
            assertTrue(singleResult.isSuccess)
            assertEquals(1, singleResult.getOrThrow())

            val allAfterSingle = db.downloadDao().getAllTasks()
            assertEquals(4, allAfterSingle.size)
            val singleTask = allAfterSingle.first { it.url == "https://i.pinimg.com/originals/aa/bb/cc/wall.jpg" }
            assertNull("Single-item download must keep groupId = null", singleTask.groupId)
            assertNull("Single-item download must keep groupTitle = null", singleTask.groupTitle)
        } finally {
            db.close()
        }
    }

    // -------------------------------------------------------------------------
    // 2. Collapsible Group Card building, filtering, and aggregate telemetry
    // -------------------------------------------------------------------------

    @Test
    fun buildEntries_groupsTwoOrMoreVisibleMembersAndFlattensSingletonGroup() {
        val items = listOf(
            sampleItem(
                id = 10L,
                groupId = "grp-ig",
                groupTitle = "IG Trip",
                queueOrder = 2,
                status = DownloadStatus.COMPLETED,
                totalBytes = 2_000L,
                downloadedBytes = 2_000L,
                exportedUri = "content://media/external/downloads/10"
            ),
            sampleItem(
                id = 11L,
                groupId = null,
                status = DownloadStatus.DOWNLOADING,
                speedBytesPerSec = 500_000L
            ),
            sampleItem(
                id = 12L,
                groupId = "grp-ig",
                groupTitle = "IG Trip",
                queueOrder = 0,
                status = DownloadStatus.DOWNLOADING,
                totalBytes = 4_000L,
                downloadedBytes = 2_000L,
                speedBytesPerSec = 1_500_000L
            ),
            sampleItem(
                id = 13L,
                groupId = "grp-ig",
                groupTitle = "IG Trip",
                queueOrder = 1,
                status = DownloadStatus.FAILED,
                totalBytes = 2_000L,
                downloadedBytes = 0L
            ),
            sampleItem(
                id = 14L,
                groupId = "grp-solo",
                groupTitle = "Solo Remaining",
                queueOrder = 0,
                status = DownloadStatus.PAUSED
            )
        )

        val entries = DownloadGroupingPolicy.buildEntries(
            sortedItems = items,
            expandedGroupIds = emptySet()
        )

        // Expected order: grp-ig (first seen at index 0), single task 11, single task 14 (only 1 visible member in grp-solo)
        assertEquals(3, entries.size)

        val group = entries[0] as DownloadListEntry.Group
        assertEquals("grp-ig", group.groupId)
        assertEquals("IG Trip", group.title)
        assertFalse("Group must be collapsed by default", group.isExpanded)
        assertEquals(3, group.totalCount)
        assertEquals(1, group.completedCount)
        assertEquals(1, group.activeCount)
        assertEquals(1, group.downloadingCount)
        assertEquals(1, group.failedCount)
        assertEquals(0, group.pausedCount)
        assertEquals(1_500_000L, group.aggregateSpeedBytesPerSec)
        assertEquals(0.5f, group.aggregateProgressFraction!!, 0.001f)
        assertTrue(group.canPauseAll)
        assertFalse(group.canResumeAll)
        assertTrue(group.canRetryFailed)
        assertTrue(group.hasDeletableStorageFiles)
        // Children ordered by queueOrder (0, 1, 2 -> ids 12, 13, 10)
        assertEquals(listOf(12L, 13L, 10L), group.itemIds)

        assertEquals(11L, (entries[1] as DownloadListEntry.SingleItem).item.id)
        assertEquals(14L, (entries[2] as DownloadListEntry.SingleItem).item.id)

        // When groupId is in expandedGroupIds -> isExpanded == true
        val expandedEntries = DownloadGroupingPolicy.buildEntries(
            sortedItems = items,
            expandedGroupIds = setOf("grp-ig")
        )
        assertTrue((expandedEntries[0] as DownloadListEntry.Group).isExpanded)
    }

    // -------------------------------------------------------------------------
    // 3. Multi-Select compatibility with Collapsible Group Cards
    // -------------------------------------------------------------------------

    @Test
    fun groupMultiSelect_longPressCollapsedGroupSelectsAndDeselectsAllMembersAndComputesBatchActions() {
        val groupItems = listOf(
            sampleItem(id = 1L, groupId = "grp-x", groupTitle = "X Photos", queueOrder = 0, status = DownloadStatus.COMPLETED, exportedUri = "content://media/external/downloads/1"),
            sampleItem(id = 2L, groupId = "grp-x", groupTitle = "X Photos", queueOrder = 1, status = DownloadStatus.COMPLETED, exportedUri = "content://media/external/downloads/2"),
            sampleItem(id = 3L, groupId = "grp-x", groupTitle = "X Photos", queueOrder = 2, status = DownloadStatus.COMPLETED, exportedUri = "content://media/external/downloads/3")
        )
        val standalone = sampleItem(id = 99L, groupId = null, status = DownloadStatus.PAUSED)
        val allItems = groupItems + standalone
        val visibleIds = allItems.map { it.id }.toSet()

        // 1. Long-press collapsed group -> enters multi-select with all 3 members selected
        val afterGroupLongPress = DownloadMultiSelectPolicy.toggleGroupSelection(
            selectedIds = emptySet(),
            groupItemIds = groupItems.map { it.id }
        )
        assertEquals(setOf(1L, 2L, 3L), afterGroupLongPress)
        assertEquals(
            GroupSelectionState.ALL,
            DownloadMultiSelectPolicy.resolveGroupSelectionState(afterGroupLongPress, listOf(1L, 2L, 3L))
        )

        // All 3 selected items are COMPLETED with valid URIs -> Share & storage delete enabled!
        val groupActions = DownloadMultiSelectPolicy.computeBatchActions(
            allItems = allItems,
            visibleItemIds = visibleIds,
            selectedIds = afterGroupLongPress
        )
        assertEquals(3, groupActions.selectedCount)
        assertTrue(groupActions.canShare)
        assertEquals(listOf(1L, 2L, 3L), groupActions.shareableIds)
        assertTrue(groupActions.hasDeletableStorageFiles)
        assertFalse(groupActions.allVisibleSelected)

        // 2. Deselect 1 child inside expanded group -> PARTIAL state
        val afterUncheckOneChild = DownloadMultiSelectPolicy.toggleSelection(afterGroupLongPress, 2L)
        assertEquals(setOf(1L, 3L), afterUncheckOneChild)
        assertEquals(
            GroupSelectionState.PARTIAL,
            DownloadMultiSelectPolicy.resolveGroupSelectionState(afterUncheckOneChild, listOf(1L, 2L, 3L))
        )

        // 3. Tapping group selection from PARTIAL selects all missing members in group -> ALL
        val backToAll = DownloadMultiSelectPolicy.toggleGroupSelection(afterUncheckOneChild, listOf(1L, 2L, 3L))
        assertEquals(setOf(1L, 2L, 3L), backToAll)

        // 4. Adding standalone paused item + toggling group off leaves standalone selected
        val withStandalone = DownloadMultiSelectPolicy.toggleSelection(backToAll, 99L)
        val mixedActions = DownloadMultiSelectPolicy.computeBatchActions(
            allItems = allItems,
            visibleItemIds = visibleIds,
            selectedIds = withStandalone
        )
        assertTrue(mixedActions.allVisibleSelected)
        assertTrue(mixedActions.canResume)
        assertFalse("Share must be off when paused item is mixed in", mixedActions.canShare)
        assertTrue(mixedActions.hasDeletableStorageFiles)

        val afterGroupOff = DownloadMultiSelectPolicy.toggleGroupSelection(withStandalone, listOf(1L, 2L, 3L))
        assertEquals(setOf(99L), afterGroupOff)
        assertEquals(
            GroupSelectionState.NONE,
            DownloadMultiSelectPolicy.resolveGroupSelectionState(afterGroupOff, listOf(1L, 2L, 3L))
        )
    }

    @Test
    fun resolveGalleryGroupTitle_sanitizesNewlinesAndFallsBackToAuthorOrPlatform() {
        val withTitle = PhotoGalleryResult(
            id = "1",
            platform = "x",
            title = "Line 1\nLine 2   with spaces",
            author = "alice",
            webpageUrl = "https://x.com/alice/status/1",
            items = emptyList()
        )
        assertEquals("Line 1 Line 2 with spaces", DownloadGroupingPolicy.resolveGalleryGroupTitle(withTitle))

        val blankTitleWithAuthor = withTitle.copy(title = "   ")
        assertEquals("@alice", DownloadGroupingPolicy.resolveGalleryGroupTitle(blankTitleWithAuthor))

        val blankBoth = withTitle.copy(title = "", author = null, platform = "instagram")
        assertEquals("Instagram Gallery", DownloadGroupingPolicy.resolveGalleryGroupTitle(blankBoth))
    }

    private fun sampleItem(
        id: Long,
        groupId: String?,
        groupTitle: String? = null,
        queueOrder: Int = 0,
        status: DownloadStatus = DownloadStatus.QUEUED,
        totalBytes: Long = 1_000L,
        downloadedBytes: Long = if (status == DownloadStatus.COMPLETED) 1_000L else 0L,
        speedBytesPerSec: Long = 0L,
        exportedUri: String? = null
    ): DownloadItemUiModel = DownloadItemUiModel(
        id = id,
        url = "https://example.com/file_$id.jpg",
        fileName = "file_$id.jpg",
        mimeType = "image/jpeg",
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        configuredThreads = 4,
        activeThreads = if (status == DownloadStatus.DOWNLOADING) 4 else 0,
        supportsRange = true,
        status = status,
        downloadType = DownloadType.DIRECT,
        totalSegments = 0,
        completedSegments = 0,
        speedBytesPerSec = speedBytesPerSec,
        etaSeconds = null,
        errorMessage = if (status == DownloadStatus.FAILED) "Network error" else null,
        exportedUri = exportedUri,
        groupId = groupId,
        groupTitle = groupTitle,
        queueOrder = queueOrder
    )
}
