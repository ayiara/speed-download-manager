package com.sdm.speeddownloadmanager

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.local.DomainRuleEntity
import com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity
import com.sdm.speeddownloadmanager.engine.DownloadPriority
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMigrationInstrumentedTest {

    @Test
    fun migration7To8_onDeviceNativeSqlite_preservesDataAndSupportsV110Schema() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "sdm_instrumented_migration_v7_to_v8_${System.currentTimeMillis()}.db"
        context.deleteDatabase(dbName)

        var migratedDb: AppDatabase? = null
        try {
            // 1. Create isolated v7 database on native Android SQLite and seed legacy rows + chunks
            val legacyHelper = LegacyV7SqliteHelper(context, dbName)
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
                        'https://cdn.example.com/movie.mp4',
                        'movie.mp4',
                        'video/mp4',
                        '',
                        'content://media/external/downloads/501',
                        'Download',
                        104857600,
                        104857600,
                        8,
                        1,
                        'COMPLETED',
                        NULL,
                        'sid=xyz',
                        'https://example.com/watch',
                        'SDM-Android/1.0',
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
                        1700000100000,
                        1700000105000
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
                        'https://files.example.com/dataset.zip',
                        'dataset.zip',
                        'application/zip',
                        '/data/local/tmp/task_2.part',
                        NULL,
                        NULL,
                        20971520,
                        8388608,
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
                        1700000200000,
                        1700000202000
                    )
                    """.trimIndent()
                )
                sqliteDb.execSQL(
                    """
                    INSERT INTO download_chunks (
                        id, taskId, chunkIndex, startByte, endByte, downloadedBytes, isCompleted
                    ) VALUES (1, 2, 0, 0, 10485759, 8388608, 0)
                    """.trimIndent()
                )
            }
            legacyHelper.close()

            // 2. Open with Room using chained migrations up to v13 (triggers Room's strict schema validation)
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

            val dao = db.downloadDao()
            val domainRuleDao = db.domainRuleDao()

            // Verify PRAGMA table_info reflects NOT NULL defaults for v8..v12 download_tasks columns
            val columns = mutableMapOf<String, Pair<Int, String?>>()
            db.openHelper.readableDatabase.query("PRAGMA table_info(download_tasks)").use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow("name")
                val notNullIdx = cursor.getColumnIndexOrThrow("notnull")
                val dfltIdx = cursor.getColumnIndexOrThrow("dflt_value")
                while (cursor.moveToNext()) {
                    columns[cursor.getString(nameIdx)] =
                        cursor.getInt(notNullIdx) to cursor.getString(dfltIdx)
                }
            }
            assertEquals(1, columns["category"]?.first)
            assertEquals(1, columns["targetSubdir"]?.first)
            assertEquals(1, columns["customHeadersJson"]?.first)
            assertEquals(1, columns["priority"]?.first)
            assertEquals(1, columns["speedLimitKbps"]?.first)
            assertEquals("''", columns["category"]?.second)
            assertEquals("''", columns["targetSubdir"]?.second)
            assertEquals("''", columns["customHeadersJson"]?.second)
            assertEquals("0", columns["priority"]?.second)
            assertEquals("0", columns["speedLimitKbps"]?.second)

            val bookmarkColumns = mutableMapOf<String, Pair<Int, String?>>()
            db.openHelper.readableDatabase.query("PRAGMA table_info(bookmarks)").use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow("name")
                val notNullIdx = cursor.getColumnIndexOrThrow("notnull")
                val dfltIdx = cursor.getColumnIndexOrThrow("dflt_value")
                while (cursor.moveToNext()) {
                    bookmarkColumns[cursor.getString(nameIdx)] =
                        cursor.getInt(notNullIdx) to cursor.getString(dfltIdx)
                }
            }
            assertEquals(1, bookmarkColumns["folder"]?.first)
            assertEquals("''", bookmarkColumns["folder"]?.second)

            // 3. Assert legacy COMPLETED & PAUSED rows and child chunk rows remain intact
            val completed = dao.getTaskById(1L)
            assertNotNull(completed)
            assertEquals("movie.mp4", completed!!.fileName)
            assertEquals(DownloadStatus.COMPLETED, completed.status)
            assertEquals(104857600L, completed.downloadedBytes)
            assertEquals("sid=xyz", completed.cookie)
            assertEquals(DownloadType.DIRECT, completed.downloadType)
            assertEquals("", completed.category)
            assertEquals("", completed.targetSubdir)
            assertEquals("", completed.customHeadersJson)
            assertEquals(DownloadPriority.NORMAL, completed.priority)
            assertEquals(0, completed.speedLimitKbps)

            val paused = dao.getTaskById(2L)
            assertNotNull(paused)
            assertEquals("dataset.zip", paused!!.fileName)
            assertEquals(DownloadStatus.PAUSED, paused.status)
            assertEquals(8388608L, paused.downloadedBytes)
            assertEquals("Paused by user", paused.errorMessage)
            assertEquals("", paused.category)
            assertEquals("", paused.targetSubdir)
            assertEquals("", paused.customHeadersJson)
            assertEquals(DownloadPriority.NORMAL, paused.priority)
            assertEquals(0, paused.speedLimitKbps)

            val chunks = dao.getChunksForTask(2L)
            assertEquals(1, chunks.size)
            assertEquals(8388608L, chunks.first().downloadedBytes)

            // 4. Insert and query a new v12 record with priority, speedLimitKbps & domain rule
            val headersJson = """{"X-Auth":"token"}"""
            val newId = dao.insertTask(
                DownloadTaskEntity(
                    url = "https://releases.example.com/app-v1.5.0.apk",
                    fileName = "app-v1.5.0.apk",
                    mimeType = "application/vnd.android.package-archive",
                    category = "APKs",
                    targetSubdir = "SpeedDownloadManager/APKs",
                    customHeadersJson = headersJson,
                    priority = DownloadPriority.HIGH,
                    speedLimitKbps = 2048,
                    status = DownloadStatus.QUEUED,
                    threadCount = 4
                )
            )
            val inserted = dao.getTaskById(newId)
            assertNotNull(inserted)
            assertEquals("app-v1.5.0.apk", inserted!!.fileName)
            assertEquals("APKs", inserted.category)
            assertEquals("SpeedDownloadManager/APKs", inserted.targetSubdir)
            assertEquals(headersJson, inserted.customHeadersJson)
            assertEquals(DownloadPriority.HIGH, inserted.priority)
            assertEquals(2048, inserted.speedLimitKbps)
            assertEquals(DownloadStatus.QUEUED, inserted.status)

            domainRuleDao.upsertRule(
                DomainRuleEntity(
                    hostPattern = "*.example.com",
                    threadCount = 6,
                    speedLimitKbps = 4096,
                    targetSubdir = "Mirror",
                    useBrowserCookies = true
                )
            )
            val savedRule = domainRuleDao.getRuleByPattern("*.example.com")
            assertNotNull(savedRule)
            assertEquals(6, savedRule!!.threadCount)
            assertEquals(4096, savedRule.speedLimitKbps)
            assertEquals("Mirror", savedRule.targetSubdir)
            assertEquals(true, savedRule.useBrowserCookies)
        } finally {
            migratedDb?.close()
            context.deleteDatabase(dbName)
            assertFalse(
                "Temporary migration test DB must be cleaned up",
                context.getDatabasePath(dbName).exists()
            )
        }
    }

    private class LegacyV7SqliteHelper(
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
