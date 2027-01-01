package com.sdm.speeddownloadmanager

import android.Manifest
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMigrationV9InstrumentedTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
    }

    @Test
    fun chainedMigration7To8To9_onNativeAndroidSqlite_preservesLegacyDataAndValidatesCustomHeadersSchema() =
        runBlocking {
            val dbName = "sdm_instrumented_migration_v7_to_v9_${System.nanoTime()}.db"
            context.deleteDatabase(dbName)

            var migratedDb: AppDatabase? = null
            try {
                // 1. Seed an isolated v7 SQLite database with legacy tasks, child chunks, and bookmarks
                val legacyHelper = LegacyV7DbHelper(context, dbName)
                legacyHelper.writableDatabase.use { db ->
                    db.execSQL(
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
                            10,
                            'https://cdn.example.com/videos/clip.mp4',
                            'clip.mp4',
                            'video/mp4',
                            '',
                            'content://media/external/downloads/910',
                            'Download',
                            52428800,
                            52428800,
                            8,
                            1,
                            'COMPLETED',
                            NULL,
                            'session=v7cookie',
                            'https://example.com/watch?v=10',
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
                            1700001000000,
                            1700001005000
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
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
                            20,
                            'https://files.example.com/archive.zip',
                            'archive.zip',
                            'application/zip',
                            '/data/local/tmp/v7_task_20.part',
                            NULL,
                            NULL,
                            16777216,
                            6291456,
                            4,
                            1,
                            'PAUSED',
                            'Paused before upgrade',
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
                            1700002000000,
                            1700002004000
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO download_chunks (
                            id, taskId, chunkIndex, startByte, endByte, downloadedBytes, isCompleted
                        ) VALUES
                            (1, 20, 0, 0, 8388607, 4194304, 0),
                            (2, 20, 1, 8388608, 16777215, 2097152, 0)
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO bookmarks (id, title, url, createdAt)
                        VALUES (1, 'Legacy Bookmark', 'https://legacy.example.org', 1700000000000)
                        """.trimIndent()
                    )
                }
                legacyHelper.close()

                // 2. Execute chained migrations up to v13 on native Android SQLite with Room validation
                val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
                    .addMigrations(
                        AppDatabase.MIGRATION_7_8,
                        AppDatabase.MIGRATION_8_9,
                        AppDatabase.MIGRATION_9_10,
                        AppDatabase.MIGRATION_10_11,
                        AppDatabase.MIGRATION_11_12,
                        AppDatabase.MIGRATION_12_13
                    )
                    .build()
                migratedDb = db

                // 3. Validate PRAGMA schema metadata for newly added v8..v12 columns
                val columnInfo = mutableMapOf<String, Pair<Int, String?>>()
                db.openHelper.readableDatabase.query("PRAGMA table_info(download_tasks)").use { cursor ->
                    val nameIdx = cursor.getColumnIndexOrThrow("name")
                    val notNullIdx = cursor.getColumnIndexOrThrow("notnull")
                    val dfltIdx = cursor.getColumnIndexOrThrow("dflt_value")
                    while (cursor.moveToNext()) {
                        columnInfo[cursor.getString(nameIdx)] =
                            cursor.getInt(notNullIdx) to cursor.getString(dfltIdx)
                    }
                }
                assertEquals(1, columnInfo["category"]?.first)
                assertEquals("''", columnInfo["category"]?.second)
                assertEquals(1, columnInfo["targetSubdir"]?.first)
                assertEquals("''", columnInfo["targetSubdir"]?.second)
                assertEquals(1, columnInfo["customHeadersJson"]?.first)
                assertEquals("''", columnInfo["customHeadersJson"]?.second)
                assertEquals(1, columnInfo["priority"]?.first)
                assertEquals("0", columnInfo["priority"]?.second)
                assertEquals(1, columnInfo["speedLimitKbps"]?.first)
                assertEquals("0", columnInfo["speedLimitKbps"]?.second)

                val dao = db.downloadDao()
                val browserDao = db.browserDao()

                // 4. Verify legacy rows, child chunks, and bookmarks remain completely intact
                val completedTask = dao.getTaskById(10L)
                assertNotNull(completedTask)
                assertEquals("clip.mp4", completedTask!!.fileName)
                assertEquals(DownloadStatus.COMPLETED, completedTask.status)
                assertEquals("session=v7cookie", completedTask.cookie)
                assertEquals("", completedTask.category)
                assertEquals("", completedTask.targetSubdir)
                assertEquals("", completedTask.customHeadersJson)
                assertEquals(0, completedTask.priority)
                assertEquals(0, completedTask.speedLimitKbps)

                val pausedTask = dao.getTaskById(20L)
                assertNotNull(pausedTask)
                assertEquals("archive.zip", pausedTask!!.fileName)
                assertEquals(DownloadStatus.PAUSED, pausedTask.status)
                assertEquals(6291456L, pausedTask.downloadedBytes)
                assertEquals("", pausedTask.category)
                assertEquals("", pausedTask.targetSubdir)
                assertEquals("", pausedTask.customHeadersJson)
                assertEquals(0, pausedTask.priority)
                assertEquals(0, pausedTask.speedLimitKbps)

                val chunks = dao.getChunksForTask(20L).sortedBy { it.chunkIndex }
                assertEquals(2, chunks.size)
                assertEquals(4194304L, chunks[0].downloadedBytes)
                assertEquals(2097152L, chunks[1].downloadedBytes)

                val bookmarks = browserDao.getAllBookmarks()
                assertEquals(1, bookmarks.size)
                assertEquals("https://legacy.example.org", bookmarks.single().url)
                assertEquals("", bookmarks.single().folder)

                // 5. Insert and read back a v9 task with serialized custom JSON headers
                val headersMap = linkedMapOf(
                    "Referer" to "https://portal.example.com/files",
                    "Cookie" to "auth=token_v9",
                    "X-Custom-Auth" to "Bearer secret-99"
                )
                val headersJson = CustomHeadersParser.serializeToJson(headersMap)
                val insertedId = dao.insertTask(
                    DownloadTaskEntity(
                        url = "https://cdn.example.com/v9/stream.mpd",
                        fileName = "stream.mp4",
                        mimeType = "video/mp4",
                        category = "Video",
                        targetSubdir = "SpeedDownloadManager/Video",
                        customHeadersJson = headersJson,
                        downloadType = DownloadType.DASH,
                        status = DownloadStatus.QUEUED,
                        threadCount = 4
                    )
                )

                val readBack = dao.getTaskById(insertedId)
                assertNotNull(readBack)
                assertEquals("Video", readBack!!.category)
                assertEquals("SpeedDownloadManager/Video", readBack.targetSubdir)
                assertEquals(DownloadType.DASH, readBack.downloadType)
                assertEquals(headersMap, CustomHeadersParser.parseJson(readBack.customHeadersJson))
            } finally {
                migratedDb?.close()
                context.deleteDatabase(dbName)
                assertFalse(
                    "Temporary migrated SQLite database must be deleted after test",
                    context.getDatabasePath(dbName).exists()
                )
                assertTrue(true)
            }
        }

    private class LegacyV7DbHelper(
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
