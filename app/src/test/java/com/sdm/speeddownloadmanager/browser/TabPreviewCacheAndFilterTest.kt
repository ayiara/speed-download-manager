package com.sdm.speeddownloadmanager.browser

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TabPreviewCacheAndFilterTest {

    private fun sampleThumbnail(width: Int = 32, height: Int = 44): Bitmap =
        createBitmap(width, height, Bitmap.Config.RGB_565)

    private fun sampleFavicon(size: Int = 32): Bitmap =
        createBitmap(size, size, Bitmap.Config.ARGB_8888)

    @Test
    fun putGetAndRemove_managesThumbnailsAndFaviconsAndBumpsVersion() {
        val cache = TabPreviewCache(maxThumbnails = 4, maxFavicons = 4)
        val initialVersion = cache.version.value

        val thumb = sampleThumbnail()
        val fav = sampleFavicon()

        cache.putThumbnail("tab_1", thumb, isPrivate = false)
        cache.putFavicon("tab_1", fav, isPrivate = false)

        assertEquals(thumb, cache.getThumbnail("tab_1"))
        assertEquals(fav, cache.getFavicon("tab_1"))
        assertEquals(1, cache.thumbnailCount())
        assertEquals(1, cache.faviconCount())
        assertTrue(cache.version.value > initialVersion)

        val versionBeforeRemove = cache.version.value
        cache.remove("tab_1")

        assertNull(cache.getThumbnail("tab_1"))
        assertNull(cache.getFavicon("tab_1"))
        assertEquals(0, cache.thumbnailCount())
        assertEquals(0, cache.faviconCount())
        assertTrue(cache.version.value > versionBeforeRemove)
    }

    @Test
    fun lruEviction_capsThumbnailAndFaviconCountsAndPreservesRecentlyAccessed() {
        val cache = TabPreviewCache(maxThumbnails = 3, maxFavicons = 2)

        cache.putThumbnail("tab_1", sampleThumbnail())
        cache.putThumbnail("tab_2", sampleThumbnail())
        cache.putThumbnail("tab_3", sampleThumbnail())

        // Touch tab_1 so tab_2 becomes the least-recently-used entry
        assertNotNull(cache.getThumbnail("tab_1"))

        cache.putThumbnail("tab_4", sampleThumbnail())

        assertEquals(3, cache.thumbnailCount())
        assertNotNull("Recently accessed tab_1 should remain cached", cache.getThumbnail("tab_1"))
        assertNull("Least-recently-used tab_2 should be evicted", cache.getThumbnail("tab_2"))
        assertNotNull(cache.getThumbnail("tab_3"))
        assertNotNull(cache.getThumbnail("tab_4"))

        cache.putFavicon("tab_1", sampleFavicon())
        cache.putFavicon("tab_2", sampleFavicon())
        cache.putFavicon("tab_3", sampleFavicon())

        assertEquals(2, cache.faviconCount())
        assertNull("Oldest favicon tab_1 should be evicted", cache.getFavicon("tab_1"))
        assertNotNull(cache.getFavicon("tab_2"))
        assertNotNull(cache.getFavicon("tab_3"))
    }

    @Test
    fun clearPrivateTabs_removesOnlyPrivateEntriesAndPreservesNormalTabs() {
        val cache = TabPreviewCache()

        cache.putThumbnail("normal_1", sampleThumbnail(), isPrivate = false)
        cache.putFavicon("normal_1", sampleFavicon(), isPrivate = false)
        cache.putThumbnail("priv_1", sampleThumbnail(), isPrivate = true)
        cache.putFavicon("priv_1", sampleFavicon(), isPrivate = true)
        cache.putThumbnail("priv_2", sampleThumbnail(), isPrivate = true)
        cache.putFavicon("priv_2", sampleFavicon(), isPrivate = true)

        assertEquals(3, cache.thumbnailCount())
        assertEquals(3, cache.faviconCount())

        cache.clearPrivateTabs()

        assertEquals(1, cache.thumbnailCount())
        assertEquals(1, cache.faviconCount())
        assertNotNull(cache.getThumbnail("normal_1"))
        assertNotNull(cache.getFavicon("normal_1"))
        assertNull(cache.getThumbnail("priv_1"))
        assertNull(cache.getFavicon("priv_1"))
        assertNull(cache.getThumbnail("priv_2"))
        assertNull(cache.getFavicon("priv_2"))
    }

    @Test
    fun computeThumbnailDimensions_preservesAspectRatioAndCapsMaxHeight() {
        // Standard 1080x2400 tall viewport -> width scales to 320, height capped to 440
        val tall = TabPreviewCache.computeThumbnailDimensions(1080, 2400)
        assertEquals(320 to 440, tall)

        // Landscape 1280x720 -> width scales to 320, height scales proportionally to 180
        val landscape = TabPreviewCache.computeThumbnailDimensions(1280, 720)
        assertEquals(320 to 180, landscape)

        // Smaller than target width -> never upscales
        val small = TabPreviewCache.computeThumbnailDimensions(200, 300)
        assertEquals(200 to 300, small)

        // Invalid dimensions -> null
        assertNull(TabPreviewCache.computeThumbnailDimensions(0, 800))
        assertNull(TabPreviewCache.computeThumbnailDimensions(800, 0))
    }

    @Test
    fun downscaleFavicon_downscalesLargeIconsAndPreservesSmallIcons() {
        val large = createBitmap(256, 128, Bitmap.Config.ARGB_8888)
        val scaledLarge = TabPreviewCache.downscaleFavicon(large, maxSizePx = 64)
        assertNotNull(scaledLarge)
        assertEquals(64, scaledLarge!!.width)
        assertEquals(32, scaledLarge.height)

        val small = createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val copiedSmall = TabPreviewCache.downscaleFavicon(small, maxSizePx = 64)
        assertNotNull(copiedSmall)
        assertEquals(32, copiedSmall!!.width)
        assertEquals(32, copiedSmall.height)

        assertNull(TabPreviewCache.downscaleFavicon(null))
    }

    @Test
    fun partitionTabsByPrivacy_splitsNormalAndPrivateTabsMaintainingOrder() {
        val tabs = listOf(
            BrowserTabState(tabId = "n1", title = "Home", isPrivate = false),
            BrowserTabState(tabId = "p1", title = "Secret 1", isPrivate = true),
            BrowserTabState(tabId = "n2", title = "Docs", isPrivate = false),
            BrowserTabState(tabId = "p2", title = "Secret 2", isPrivate = true)
        )

        val partition = partitionTabsByPrivacy(tabs)
        assertEquals(listOf("n1", "n2"), partition.normalTabs.map { it.tabId })
        assertEquals(listOf("p1", "p2"), partition.privateTabs.map { it.tabId })
    }

    @Test
    fun filterTabsBySearchQuery_matchesTitleAndUrlCaseInsensitively() {
        val tabs = listOf(
            BrowserTabState(
                tabId = "t1",
                title = "Android Developers",
                url = "https://developer.android.com/compose",
                isNewTabPage = false
            ),
            BrowserTabState(
                tabId = "t2",
                title = "GitHub - Speed Download Manager",
                url = "https://github.com/imecon/sdm",
                isNewTabPage = false
            ),
            BrowserTabState(
                tabId = "t3",
                title = "YouTube",
                url = "https://www.youtube.com/watch?v=abc",
                isNewTabPage = false
            )
        )

        // Blank query returns all tabs unchanged
        assertEquals(3, filterTabsBySearchQuery(tabs, "   ").size)

        // Case-insensitive title match
        val byTitle = filterTabsBySearchQuery(tabs, "SPEED download")
        assertEquals(listOf("t2"), byTitle.map { it.tabId })

        // Case-insensitive URL / path match
        val byUrl = filterTabsBySearchQuery(tabs, "COMPOSE")
        assertEquals(listOf("t1"), byUrl.map { it.tabId })

        // Host match
        val byHost = filterTabsBySearchQuery(tabs, "youtube.com")
        assertEquals(listOf("t3"), byHost.map { it.tabId })

        // Non-matching query returns empty list
        assertTrue(filterTabsBySearchQuery(tabs, "nonexistent-site-xyz").isEmpty())
    }
}
