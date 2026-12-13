package com.sdm.speeddownloadmanager.data.local

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppDatabaseMigrationTest {

    private lateinit var context: Context
    private val testDbName = "migration_test_v7_to_v8.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(testDbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(testDbName)
    }

    @Test
    fun migration7To8_preservesLegacyRowsAddsDefaultsAndSupportsNewV110Inserts() = runBlocking {
        // 1. Seed a real SQLite database using the exact v1.0.0 (schema version 7) layout
        val legacyHelper = LegacyV7DatabaseHelper(context, testDbName)
        legacyHelper.writableDatabase.use { sqliteDb ->
            sqliteDb.execSQL(
                """
                INSERT INTO download_tasks (
                    id, url, fileName, mimeType, tempFilePath, exportedUri, exportedRelativePath,
                    totalBytes, downloadedBytes, threadCount, supportsRange, status, errorMessage,
                    cookie, referer, userAgent, downloadType, totalSegments, completedSegments,
                    audioPlaylistUrl, sourcePageUrl, trimStartSec, trimEndSec,
                    remoteZipEntryName, remoteZipLocalHeaderOffset, remoteZipCompressedSize,
                    remoteZipUncompressedSize, remoteZipMethod, remoteZipCrc32,
                    createdAt, updatedAt
                ) VALUES (
                    1,
                    'https://cdn.example.com/releases/movie.mp4',
                    'movie.mp4',
                    'video/mp4',
                    '',
                    'content://media/external/downloads/101',
                    'Download',
                    52428800,
                    52428800,
                    8,
                    1,
                    'COMPLETED',
                    NULL,
                    'session=abc',
                    'https://example.com/watch',
                    'SDM-Agent/1.0',
                    'DIRECT',
                    0,
                    0,
                    NULL,
                    'https://example.com/page',
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    1700000000000,
                    1700000005000
                )
                """.trimIndent()
            )
            sqliteDb.execSQL(
                """
                INSERT INTO download_tasks (
                    id, url, fileName, mimeType, tempFilePath, exportedUri, exportedRelativePath,
                    totalBytes, downloadedBytes, threadCount, supportsRange, status, errorMessage,
                    cookie, referer, userAgent, downloadType, totalSegments, completedSegments,
                    audioPlaylistUrl, sourcePageUrl, trimStartSec, trimEndSec,
                    remoteZipEntryName, remoteZipLocalHeaderOffset, remoteZipCompressedSize,
                    remoteZipUncompressedSize, remoteZipMethod, remoteZipCrc32,
                    createdAt, updatedAt
                ) VALUES (
                    2,
                    'https://files.example.com/archive.zip',
                    'archive.zip',
                    'application/zip',
                    '/data/user/0/com.sdm.speeddownloadmanager/files/temp/task_2_archive.zip.part',
                    NULL,
                    NULL,
                    10485760,
                    4194304,
                    4,
                    1,
                    'PAUSED',
                    'Paused by user',
                    NULL,
                    NULL,
                    NULL,
                    'DIRECT',
                    0,
                    0,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    1700000010000,
                    1700000012000
                )
                """.trimIndent()
            )
            sqliteDb.execSQL(
                """
                INSERT INTO download_chunks (
                    id, taskId, chunkIndex, startByte, endByte, downloadedBytes, isCompleted
                ) VALUES (1, 2, 0, 0, 5242879, 4194304, 0)
                """.trimIndent()
            )
        }
        legacyHelper.close()

        // 2. Open with Room at version 8 using MIGRATION_7_8 (also executes Room schema validation)
        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, testDbName)
            .addMigrations(AppDatabase.MIGRATION_7_8)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migratedDb.downloadDao()

            // Verify schema metadata contains NOT NULL category and targetSubdir columns with '' default
            val columns = mutableMapOf<String, Pair<Int, String?>>()
            migratedDb.openHelper.readableDatabase.query("PRAGMA table_info(download_tasks)").use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow("name")
                val notNullIdx = cursor.getColumnIndexOrThrow("notnull")
                val dfltIdx = cursor.getColumnIndexOrThrow("dflt_value")
                while (cursor.moveToNext()) {
                    columns[cursor.getString(nameIdx)] =
                        cursor.getInt(notNullIdx) to cursor.getString(dfltIdx)
                }
            }
            assertTrue("category column must exist after migration", columns.containsKey("category"))
            assertTrue("targetSubdir column must exist after migration", columns.containsKey("targetSubdir"))
            assertEquals(1, columns["category"]?.first)
            assertEquals(1, columns["targetSubdir"]?.first)
            assertEquals("''", columns["category"]?.second)
            assertEquals("''", columns["targetSubdir"]?.second)

            // 3. Assert all legacy rows survived intact with non-null default category & targetSubdir
            val completedTask = dao.getTaskById(1L)
            assertNotNull("Legacy COMPLETED task must survive migration", completedTask)
            assertEquals("https://cdn.example.com/releases/movie.mp4", completedTask!!.url)
            assertEquals("movie.mp4", completedTask.fileName)
            assertEquals("video/mp4", completedTask.mimeType)
            assertEquals("content://media/external/downloads/101", completedTask.exportedUri)
            assertEquals("Download", completedTask.exportedRelativePath)
            assertEquals(52428800L, completedTask.totalBytes)
            assertEquals(52428800L, completedTask.downloadedBytes)
            assertEquals(8, completedTask.threadCount)
            assertTrue(completedTask.supportsRange)
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertEquals("session=abc", completedTask.cookie)
            assertEquals("https://example.com/watch", completedTask.referer)
            assertEquals("SDM-Agent/1.0", completedTask.userAgent)
            assertEquals(DownloadType.DIRECT, completedTask.downloadType)
            assertEquals("https://example.com/page", completedTask.sourcePageUrl)
            assertEquals("", completedTask.category)
            assertEquals("", completedTask.targetSubdir)

            val pausedTask = dao.getTaskById(2L)
            assertNotNull("Legacy PAUSED task must survive migration", pausedTask)
            assertEquals("archive.zip", pausedTask!!.fileName)
            assertEquals(DownloadStatus.PAUSED, pausedTask.status)
            assertEquals(4194304L, pausedTask.downloadedBytes)
            assertEquals("Paused by user", pausedTask.errorMessage)
            assertEquals("", pausedTask.category)
            assertEquals("", pausedTask.targetSubdir)

            // Related child chunk row must remain intact
            val chunks = dao.getChunksForTask(2L)
            assertEquals(1, chunks.size)
            assertEquals(4194304L, chunks.first().downloadedBytes)

            // 4. Insert and read back a new v1.1.0 row with populated category and targetSubdir
            val insertedId = dao.insertTask(
                DownloadTaskEntity(
                    url = "https://releases.ubuntu.com/26.04/ubuntu-26.04.1-desktop-arm64.iso",
                    fileName = "ubuntu-26.04.1-desktop-arm64.iso",
                    mimeType = "application/octet-stream",
                    category = "Archives",
                    targetSubdir = "SpeedDownloadManager/Archives",
                    status = DownloadStatus.QUEUED,
                    threadCount = 8
                )
            )
            val newTask = dao.getTaskById(insertedId)
            assertNotNull(newTask)
            assertEquals("ubuntu-26.04.1-desktop-arm64.iso", newTask!!.fileName)
            assertEquals("Archives", newTask.category)
            assertEquals("SpeedDownloadManager/Archives", newTask.targetSubdir)
            assertEquals(DownloadStatus.QUEUED, newTask.status)
        } finally {
            migratedDb.close()
        }
    }

    private class LegacyV7DatabaseHelper(
        context: Context,
        dbName: String
    ) : SQLiteOpenHelper(context, dbName, null, 7) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `download_tasks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `url` TEXT NOT NULL,
                    `fileName` TEXT NOT NULL,
                    `mimeType` TEXT NOT NULL,
                    `tempFilePath` TEXT NOT NULL,
                    `exportedUri` TEXT,
                    `exportedRelativePath` TEXT,
                    `totalBytes` INTEGER NOT NULL,
                    `downloadedBytes` INTEGER NOT NULL,
                    `threadCount` INTEGER NOT NULL,
                    `supportsRange` INTEGER NOT NULL,
                    `status` TEXT NOT NULL,
                    `errorMessage` TEXT,
                    `cookie` TEXT,
                    `referer` TEXT,
                    `userAgent` TEXT,
                    `downloadType` TEXT NOT NULL,
                    `totalSegments` INTEGER NOT NULL,
                    `completedSegments` INTEGER NOT NULL,
                    `audioPlaylistUrl` TEXT,
                    `sourcePageUrl` TEXT,
                    `trimStartSec` REAL,
                    `trimEndSec` REAL,
                    `remoteZipEntryName` TEXT,
                    `remoteZipLocalHeaderOffset` INTEGER,
                    `remoteZipCompressedSize` INTEGER,
                    `remoteZipUncompressedSize` INTEGER,
                    `remoteZipMethod` INTEGER,
                    `remoteZipCrc32` INTEGER,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `download_chunks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `taskId` INTEGER NOT NULL,
                    `chunkIndex` INTEGER NOT NULL,
                    `startByte` INTEGER NOT NULL,
                    `endByte` INTEGER NOT NULL,
                    `downloadedBytes` INTEGER NOT NULL,
                    `isCompleted` INTEGER NOT NULL,
                    FOREIGN KEY(`taskId`) REFERENCES `download_tasks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_download_chunks_taskId` ON `download_chunks` (`taskId`)"
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `hls_segments` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `taskId` INTEGER NOT NULL,
                    `segmentIndex` INTEGER NOT NULL,
                    `segmentUrl` TEXT NOT NULL,
                    `durationSeconds` REAL NOT NULL,
                    `keyUri` TEXT,
                    `ivHex` TEXT,
                    `initSegmentUrl` TEXT,
                    `localFilePath` TEXT NOT NULL,
                    `downloadedBytes` INTEGER NOT NULL,
                    `isCompleted` INTEGER NOT NULL,
                    `trackType` TEXT NOT NULL,
                    `byteRangeOffset` INTEGER,
                    `byteRangeLength` INTEGER,
                    `initByteRangeOffset` INTEGER,
                    `initByteRangeLength` INTEGER,
                    FOREIGN KEY(`taskId`) REFERENCES `download_tasks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_hls_segments_taskId` ON `hls_segments` (`taskId`)"
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `bookmarks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `title` TEXT NOT NULL,
                    `url` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_bookmarks_url` ON `bookmarks` (`url`)"
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `browser_history` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `title` TEXT NOT NULL,
                    `url` TEXT NOT NULL,
                    `visitedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_browser_history_visitedAt` ON `browser_history` (`visitedAt`)"
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
