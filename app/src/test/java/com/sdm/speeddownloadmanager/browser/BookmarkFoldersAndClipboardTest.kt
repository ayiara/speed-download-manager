package com.sdm.speeddownloadmanager.browser

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.util.BackupManager
import com.sdm.speeddownloadmanager.util.BackupParseResult
import com.sdm.speeddownloadmanager.util.ClipboardLinkHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BookmarkFoldersAndClipboardTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun clipboardLinkHelper_extractsDirectAndEmbeddedUrlsCleanly() {
        assertEquals(
            "https://youtu.be/dQw4w9WgXcQ",
            ClipboardLinkHelper.extractSupportedUrl("Check out this video! https://youtu.be/dQw4w9WgXcQ.")
        )
        assertEquals(
            "https://cdn.example.com/files/archive.zip?token=abc",
            ClipboardLinkHelper.extractSupportedUrl("  https://cdn.example.com/files/archive.zip?token=abc  ")
        )
        assertEquals(
            "https://www.tiktok.com/@user/video/123456",
            ClipboardLinkHelper.extractSupportedUrl("(https://www.tiktok.com/@user/video/123456)")
        )
        assertNull(ClipboardLinkHelper.extractSupportedUrl("Just normal copied text without links"))
        assertNull(ClipboardLinkHelper.extractSupportedUrl("ftp://unsupported.example.com/file.bin"))
        assertNull(ClipboardLinkHelper.extractSupportedUrl("   "))
    }

    @Test
    fun bookmarkFolders_persistSearchAndRoundTripThroughBackupManager() = runBlocking {
        val dao = db.browserDao()
        val id1 = dao.upsertBookmark(
            BookmarkEntity(title = "Kotlin Docs", url = "https://kotlinlang.org", folder = "Dev")
        )
        dao.upsertBookmark(
            BookmarkEntity(title = "Android Dev", url = "https://developer.android.com", folder = "")
        )

        dao.updateBookmarkFolder(id1, "Engineering")
        val folders = dao.observeBookmarkFolders().first()
        assertEquals(listOf("Engineering"), folders)

        val searchByFolder = dao.searchBookmarks("Engineering").first()
        assertEquals(1, searchByFolder.size)
        assertEquals("https://kotlinlang.org", searchByFolder.first().url)

        val json = BackupManager.serialize(
            settings = AppSettings(),
            bookmarks = dao.getAllBookmarks(),
            appVersion = "1.5.0"
        )
        val parsed = BackupManager.parse(json)
        assertTrue(parsed is BackupParseResult.Success)
        val payload = (parsed as BackupParseResult.Success).payload
        val restoredFolder = payload.bookmarks.first { it.url == "https://kotlinlang.org" }.folder
        assertEquals("Engineering", restoredFolder)

        // Restore into a fresh DB and verify folder survives
        val freshDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val summary = BackupManager.restoreToStorage(
                payload = payload,
                settingsRepository = SettingsRepository(context),
                browserDao = freshDb.browserDao()
            )
            assertEquals(2, summary.insertedBookmarksCount)
            assertEquals(
                "Engineering",
                freshDb.browserDao().getBookmarkByUrl("https://kotlinlang.org")?.folder
            )
        } finally {
            freshDb.close()
        }
    }
}
