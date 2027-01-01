package com.sdm.speeddownloadmanager.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface BrowserDao {

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun observeBookmarks(): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    suspend fun getAllBookmarks(): List<BookmarkEntity>

    @Query(
        """
        SELECT DISTINCT folder FROM bookmarks
        WHERE folder != ''
        ORDER BY folder COLLATE NOCASE ASC
        """
    )
    fun observeBookmarkFolders(): Flow<List<String>>

    @Query(
        """
        SELECT * FROM bookmarks
        WHERE title LIKE '%' || :query || '%'
           OR url LIKE '%' || :query || '%'
           OR folder LIKE '%' || :query || '%'
        ORDER BY createdAt DESC
        """
    )
    fun searchBookmarks(query: String): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks WHERE url = :url LIMIT 1")
    suspend fun getBookmarkByUrl(url: String): BookmarkEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBookmark(bookmark: BookmarkEntity): Long

    @Query("UPDATE bookmarks SET folder = :folder WHERE id = :id")
    suspend fun updateBookmarkFolder(id: Long, folder: String)

    @Query("UPDATE bookmarks SET folder = :newFolder WHERE folder = :oldFolder")
    suspend fun renameBookmarkFolder(oldFolder: String, newFolder: String)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteBookmarkById(id: Long)

    @Query("DELETE FROM bookmarks WHERE url = :url")
    suspend fun deleteBookmarkByUrl(url: String)

    @Query("SELECT * FROM browser_history ORDER BY visitedAt DESC LIMIT :limit")
    fun observeHistory(limit: Int = 250): Flow<List<BrowserHistoryEntity>>

    @Query(
        """
        SELECT * FROM browser_history
        WHERE title LIKE '%' || :query || '%' OR url LIKE '%' || :query || '%'
        ORDER BY visitedAt DESC
        LIMIT :limit
        """
    )
    fun searchHistory(query: String, limit: Int = 100): Flow<List<BrowserHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistory(entry: BrowserHistoryEntity): Long

    @Query("DELETE FROM browser_history WHERE url = :url")
    suspend fun deleteHistoryByUrl(url: String)

    @Query("DELETE FROM browser_history WHERE id = :id")
    suspend fun deleteHistoryById(id: Long)

    @Query("DELETE FROM browser_history")
    suspend fun clearHistory()

    @Query(
        """
        DELETE FROM browser_history
        WHERE id NOT IN (
            SELECT id FROM browser_history ORDER BY visitedAt DESC LIMIT :keepCount
        )
        """
    )
    suspend fun trimHistory(keepCount: Int = 300)
}
