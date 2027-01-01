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

        // 2. Open with Room at latest version using chained migrations (executes strict schema validation)
        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, testDbName)
            .addMigrations(
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13
            )
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migratedDb.downloadDao()

            // Verify schema metadata contains NOT NULL category, targetSubdir, and customHeadersJson columns with '' default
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
            assertTrue("customHeadersJson column must exist after migration", columns.containsKey("customHeadersJson"))
            assertEquals(1, columns["category"]?.first)
            assertEquals(1, columns["targetSubdir"]?.first)
            assertEquals(1, columns["customHeadersJson"]?.first)
            assertEquals("''", columns["category"]?.second)
            assertEquals("''", columns["targetSubdir"]?.second)
            assertEquals("''", columns["customHeadersJson"]?.second)

            // 3. Assert all legacy rows survived intact with non-null default category, targetSubdir & customHeadersJson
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
            assertEquals("", completedTask.customHeadersJson)

            val pausedTask = dao.getTaskById(2L)
            assertNotNull("Legacy PAUSED task must survive migration", pausedTask)
            assertEquals("archive.zip", pausedTask!!.fileName)
            assertEquals(DownloadStatus.PAUSED, pausedTask.status)
            assertEquals(4194304L, pausedTask.downloadedBytes)
            assertEquals("Paused by user", pausedTask.errorMessage)
            assertEquals("", pausedTask.category)
            assertEquals("", pausedTask.targetSubdir)
            assertEquals("", pausedTask.customHeadersJson)

            // Related child chunk row must remain intact
            val chunks = dao.getChunksForTask(2L)
            assertEquals(1, chunks.size)
            assertEquals(4194304L, chunks.first().downloadedBytes)

            // 4. Insert and read back a new v9 row with populated category, targetSubdir & customHeadersJson
            val sampleHeadersJson = """{"Authorization":"Bearer tok123","X-Source":"test"}"""
            val insertedId = dao.insertTask(
                DownloadTaskEntity(
                    url = "https://releases.ubuntu.com/26.04/ubuntu-26.04.1-desktop-arm64.iso",
                    fileName = "ubuntu-26.04.1-desktop-arm64.iso",
                    mimeType = "application/octet-stream",
                    category = "Archives",
                    targetSubdir = "SpeedDownloadManager/Archives",
                    customHeadersJson = sampleHeadersJson,
                    status = DownloadStatus.QUEUED,
                    threadCount = 8
                )
            )
            val newTask = dao.getTaskById(insertedId)
            assertNotNull(newTask)
            assertEquals("ubuntu-26.04.1-desktop-arm64.iso", newTask!!.fileName)
            assertEquals("Archives", newTask.category)
            assertEquals("SpeedDownloadManager/Archives", newTask.targetSubdir)
            assertEquals(sampleHeadersJson, newTask.customHeadersJson)
            assertEquals(
                mapOf("Authorization" to "Bearer tok123", "X-Source" to "test"),
                com.sdm.speeddownloadmanager.util.CustomHeadersParser.parseJson(newTask.customHeadersJson)
            )
            assertEquals(DownloadStatus.QUEUED, newTask.status)
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun migration8To9_preservesV8RowsAndSetsCustomHeadersDefault() = runBlocking {
        val v8DbName = "migration_test_v8_to_v9.db"
        context.deleteDatabase(v8DbName)
        try {
            val v8Helper = LegacyV8DatabaseHelper(context, v8DbName)
            v8Helper.writableDatabase.use { sqliteDb ->
                sqliteDb.execSQL(
                    """
                    INSERT INTO download_tasks (
                        id, url, fileName, mimeType, tempFilePath, exportedUri, exportedRelativePath,
                        category, targetSubdir,
                        totalBytes, downloadedBytes, threadCount, supportsRange, status, errorMessage,
                        cookie, referer, userAgent, downloadType, totalSegments, completedSegments,
                        audioPlaylistUrl, sourcePageUrl, trimStartSec, trimEndSec,
                        remoteZipEntryName, remoteZipLocalHeaderOffset, remoteZipCompressedSize,
                        remoteZipUncompressedSize, remoteZipMethod, remoteZipCrc32,
                        createdAt, updatedAt
                    ) VALUES (
                        7,
                        'https://cdn.example.com/docs/spec.pdf',
                        'spec.pdf',
                        'application/pdf',
                        '',
                        'content://media/external/downloads/700',
                        'Download/SpeedDownloadManager/Documents',
                        'Documents',
                        'SpeedDownloadManager/Documents',
                        2048000,
                        2048000,
                        4,
                        1,
                        'COMPLETED',
                        NULL,
                        NULL,
                        'https://docs.example.com',
                        'SDM/1.1',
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
                        1710000000000,
                        1710000005000
                    )
                    """.trimIndent()
                )
            }
            v8Helper.close()

            val db = Room.databaseBuilder(context, AppDatabase::class.java, v8DbName)
                .addMigrations(
                    AppDatabase.MIGRATION_8_9,
                    AppDatabase.MIGRATION_9_10,
                    AppDatabase.MIGRATION_10_11,
                    AppDatabase.MIGRATION_11_12,
                    AppDatabase.MIGRATION_12_13
                )
                .allowMainThreadQueries()
                .build()
            try {
                val existing = db.downloadDao().getTaskById(7L)
                assertNotNull(existing)
                assertEquals("spec.pdf", existing!!.fileName)
                assertEquals("Documents", existing.category)
                assertEquals("SpeedDownloadManager/Documents", existing.targetSubdir)
                assertEquals("", existing.customHeadersJson)
                assertEquals(null, existing.etag)
                assertEquals(null, existing.lastModified)
                assertEquals(null, existing.groupId)
                assertEquals(null, existing.groupTitle)
                assertEquals(0, existing.queueOrder)
                assertEquals(null, existing.scheduledAt)
                assertEquals(null, existing.scheduleEndAt)
                assertEquals(0, existing.scheduleConstraints)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(v8DbName)
        }
    }

    @Test
    fun migration10To11_preservesV10RowsAddsFoundationColumnsAndGroupIndex() = runBlocking {
        val v10DbName = "migration_test_v10_to_v11.db"
        context.deleteDatabase(v10DbName)
        try {
            val v10Helper = LegacyV10DatabaseHelper(context, v10DbName)
            v10Helper.writableDatabase.use { sqliteDb ->
                sqliteDb.execSQL(
                    """
                    INSERT INTO download_tasks (
                        id, url, fileName, mimeType, tempFilePath, exportedUri, exportedRelativePath,
                        category, targetSubdir,
                        totalBytes, downloadedBytes, threadCount, supportsRange, status, errorMessage,
                        cookie, referer, userAgent, customHeadersJson, downloadType, totalSegments, completedSegments,
                        audioPlaylistUrl, sourcePageUrl, trimStartSec, trimEndSec,
                        remoteZipEntryName, remoteZipLocalHeaderOffset, remoteZipCompressedSize,
                        remoteZipUncompressedSize, remoteZipMethod, remoteZipCrc32,
                        etag, lastModified, createdAt, updatedAt
                    ) VALUES (
                        11,
                        'https://cdn.example.com/videos/clip.mp4',
                        'clip.mp4',
                        'video/mp4',
                        '',
                        'content://media/external/downloads/1100',
                        'Download/SpeedDownloadManager/Videos',
                        'Videos',
                        'SpeedDownloadManager/Videos',
                        15728640,
                        15728640,
                        8,
                        1,
                        'COMPLETED',
                        NULL,
                        NULL,
                        'https://example.com',
                        'SDM/1.3.3',
                        '',
                        'DIRECT',
                        0,
                        0,
                        NULL,
                        'https://example.com/post/11',
                        NULL,
                        NULL,
                        NULL,
                        NULL,
                        NULL,
                        NULL,
                        NULL,
                        NULL,
                        '"etag-v10"',
                        'Mon, 28 Dec 2026 10:00:00 GMT',
                        1735380000000,
                        1735380005000
                    )
                    """.trimIndent()
                )
            }
            v10Helper.close()

            val db = Room.databaseBuilder(context, AppDatabase::class.java, v10DbName)
                .addMigrations(
                    AppDatabase.MIGRATION_10_11,
                    AppDatabase.MIGRATION_11_12,
                    AppDatabase.MIGRATION_12_13
                )
                .allowMainThreadQueries()
                .build()
            try {
                // 1. Verify all 6 foundation columns exist with expected nullability & defaults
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
                assertTrue("groupId column must exist", columns.containsKey("groupId"))
                assertTrue("groupTitle column must exist", columns.containsKey("groupTitle"))
                assertTrue("queueOrder column must exist", columns.containsKey("queueOrder"))
                assertTrue("scheduledAt column must exist", columns.containsKey("scheduledAt"))
                assertTrue("scheduleEndAt column must exist", columns.containsKey("scheduleEndAt"))
                assertTrue("scheduleConstraints column must exist", columns.containsKey("scheduleConstraints"))
                assertEquals(0, columns["groupId"]?.first)
                assertEquals(0, columns["groupTitle"]?.first)
                assertEquals(1, columns["queueOrder"]?.first)
                assertEquals("0", columns["queueOrder"]?.second)
                assertEquals(0, columns["scheduledAt"]?.first)
                assertEquals(0, columns["scheduleEndAt"]?.first)
                assertEquals(1, columns["scheduleConstraints"]?.first)
                assertEquals("0", columns["scheduleConstraints"]?.second)

                // 2. Verify groupId index was created
                val indexes = mutableSetOf<String>()
                db.openHelper.readableDatabase.query("PRAGMA index_list(download_tasks)").use { cursor ->
                    val nameIdx = cursor.getColumnIndexOrThrow("name")
                    while (cursor.moveToNext()) {
                        indexes.add(cursor.getString(nameIdx))
                    }
                }
                assertTrue(
                    "index_download_tasks_groupId must exist after v10->v11 migration",
                    indexes.contains("index_download_tasks_groupId")
                )

                // 3. Verify legacy v10 row survived with safe v11 defaults
                val dao = db.downloadDao()
                val legacy = dao.getTaskById(11L)
                assertNotNull(legacy)
                assertEquals("clip.mp4", legacy!!.fileName)
                assertEquals("\"etag-v10\"", legacy.etag)
                assertEquals("Mon, 28 Dec 2026 10:00:00 GMT", legacy.lastModified)
                assertEquals(null, legacy.groupId)
                assertEquals(null, legacy.groupTitle)
                assertEquals(0, legacy.queueOrder)
                assertEquals(null, legacy.scheduledAt)
                assertEquals(null, legacy.scheduleEndAt)
                assertEquals(0, legacy.scheduleConstraints)

                // 4. Verify group DAO insert, ordered query, status update, and delete
                val groupId = "group-carousel-v11"
                val firstId = dao.insertTask(
                    DownloadTaskEntity(
                        url = "https://cdn.example.com/ig/photo_02.jpg",
                        fileName = "ig_02.jpg",
                        status = DownloadStatus.QUEUED,
                        groupId = groupId,
                        groupTitle = "Instagram Carousel",
                        queueOrder = 1,
                        scheduledAt = 1735400000000L,
                        scheduleEndAt = 1735403600000L,
                        scheduleConstraints = 3
                    )
                )
                val secondId = dao.insertTask(
                    DownloadTaskEntity(
                        url = "https://cdn.example.com/ig/photo_01.jpg",
                        fileName = "ig_01.jpg",
                        status = DownloadStatus.PAUSED,
                        groupId = groupId,
                        groupTitle = "Instagram Carousel",
                        queueOrder = 0
                    )
                )
                val groupTasks = dao.getTasksByGroupId(groupId)
                assertEquals(2, groupTasks.size)
                assertEquals(listOf(secondId, firstId), groupTasks.map { it.id })
                assertEquals("Instagram Carousel", groupTasks.first().groupTitle)
                assertEquals(1735400000000L, groupTasks[1].scheduledAt)
                assertEquals(1735403600000L, groupTasks[1].scheduleEndAt)
                assertEquals(3, groupTasks[1].scheduleConstraints)

                val updatedCount = dao.updateGroupTasksStatus(
                    groupId = groupId,
                    targetStatuses = listOf(DownloadStatus.PAUSED),
                    newStatus = DownloadStatus.QUEUED,
                    errorMessage = null
                )
                assertEquals(1, updatedCount)
                assertEquals(DownloadStatus.QUEUED, dao.getTaskById(secondId)?.status)

                val deletedCount = dao.deleteTasksByGroupId(groupId)
                assertEquals(2, deletedCount)
                assertTrue(dao.getTasksByGroupId(groupId).isEmpty())
                // Legacy ungrouped row remains untouched
                assertNotNull(dao.getTaskById(11L))
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(v10DbName)
        }
    }

    @Test
    fun migration11To12_preservesV11RowsAddsPrioritySpeedLimitBookmarkFolderAndDomainRules() = runBlocking {
        val v11DbName = "migration_test_v11_to_v12.db"
        context.deleteDatabase(v11DbName)
        try {
            val v11Helper = LegacyV11DatabaseHelper(context, v11DbName)
            v11Helper.writableDatabase.use { sqliteDb ->
                sqliteDb.execSQL(
                    """
                    INSERT INTO download_tasks (
                        id, url, fileName, mimeType, tempFilePath, exportedUri, exportedRelativePath,
                        category, targetSubdir,
                        totalBytes, downloadedBytes, threadCount, supportsRange, status, errorMessage,
                        cookie, referer, userAgent, customHeadersJson, downloadType, totalSegments, completedSegments,
                        audioPlaylistUrl, sourcePageUrl, trimStartSec, trimEndSec,
                        remoteZipEntryName, remoteZipLocalHeaderOffset, remoteZipCompressedSize,
                        remoteZipUncompressedSize, remoteZipMethod, remoteZipCrc32,
                        etag, lastModified, groupId, groupTitle, queueOrder, scheduledAt, scheduleEndAt,
                        scheduleConstraints, createdAt, updatedAt
                    ) VALUES (
                        21,
                        'https://cdn.example.com/v11/archive.tar.gz',
                        'archive.tar.gz',
                        'application/gzip',
                        '',
                        'content://media/external/downloads/2100',
                        'Download/SpeedDownloadManager/Archives',
                        'Archives',
                        'SpeedDownloadManager/Archives',
                        20971520,
                        20971520,
                        4,
                        1,
                        'COMPLETED',
                        NULL,
                        NULL,
                        NULL,
                        NULL,
                        '',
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
                        NULL,
                        NULL,
                        'grp-11',
                        'Release Bundle',
                        2,
                        NULL,
                        NULL,
                        0,
                        1735500000000,
                        1735500005000
                    )
                    """.trimIndent()
                )
                sqliteDb.execSQL(
                    """
                    INSERT INTO bookmarks (id, title, url, createdAt)
                    VALUES (5, 'SDM Repo', 'https://github.com/ayiara/speed-download-manager', 1735500001000)
                    """.trimIndent()
                )
            }
            v11Helper.close()

            val db = Room.databaseBuilder(context, AppDatabase::class.java, v11DbName)
                .addMigrations(AppDatabase.MIGRATION_11_12, AppDatabase.MIGRATION_12_13)
                .allowMainThreadQueries()
                .build()
            try {
                val task = db.downloadDao().getTaskById(21L)
                assertNotNull(task)
                assertEquals("archive.tar.gz", task!!.fileName)
                assertEquals(0, task.priority)
                assertEquals(0, task.speedLimitKbps)

                val bookmark = db.browserDao().getBookmarkByUrl("https://github.com/ayiara/speed-download-manager")
                assertNotNull(bookmark)
                assertEquals("", bookmark!!.folder)

                db.browserDao().updateBookmarkFolder(bookmark.id, "Dev")
                assertEquals("Dev", db.browserDao().getBookmarkByUrl(bookmark.url)?.folder)

                val ruleId = db.domainRuleDao().upsertRule(
                    DomainRuleEntity(
                        hostPattern = "*.youtube.com",
                        threadCount = 6,
                        speedLimitKbps = 2048,
                        targetSubdir = "YouTube",
                        useBrowserCookies = true
                    )
                )
                assertTrue(ruleId > 0L)
                val loadedRule = db.domainRuleDao().getRuleByPattern("*.youtube.com")
                assertNotNull(loadedRule)
                assertEquals(6, loadedRule!!.threadCount)
                assertEquals(2048, loadedRule.speedLimitKbps)
                assertEquals("YouTube", loadedRule.targetSubdir)
                assertTrue(loadedRule.useBrowserCookies)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(v11DbName)
        }
    }

    @Test
    fun migration12To13_preservesExistingTasksAndAddsChecksumColumns() = runBlocking {
        val v12DbName = "test_migration_v12_to_v13_${System.nanoTime()}.db"
        context.deleteDatabase(v12DbName)
        try {
            val v12Helper = LegacyV12DatabaseHelper(context, v12DbName)
            v12Helper.writableDatabase.use { sqliteDb ->
                sqliteDb.execSQL(
                    """
                    INSERT INTO download_tasks (
                        id, url, fileName, mimeType, tempFilePath, exportedUri, exportedRelativePath,
                        category, targetSubdir, totalBytes, downloadedBytes, threadCount, supportsRange,
                        status, errorMessage, cookie, referer, userAgent, customHeadersJson, downloadType,
                        totalSegments, completedSegments, audioPlaylistUrl, sourcePageUrl, trimStartSec,
                        trimEndSec, remoteZipEntryName, remoteZipLocalHeaderOffset, remoteZipCompressedSize,
                        remoteZipUncompressedSize, remoteZipMethod, remoteZipCrc32, etag, lastModified,
                        groupId, groupTitle, queueOrder, priority, speedLimitKbps,
                        scheduledAt, scheduleEndAt, scheduleConstraints, createdAt, updatedAt
                    ) VALUES (
                        33,
                        'https://cdn.example.com/firmware.zip',
                        'firmware.zip',
                        'application/zip',
                        '',
                        'content://media/external/downloads/33',
                        'Download/SpeedDownloadManager/Archives/',
                        'Archives',
                        'SpeedDownloadManager/Archives',
                        4096,
                        4096,
                        4,
                        1,
                        'COMPLETED',
                        NULL,
                        NULL,
                        NULL,
                        NULL,
                        '',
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
                        NULL,
                        NULL,
                        NULL,
                        NULL,
                        0,
                        1,
                        512,
                        NULL,
                        NULL,
                        0,
                        1735600000000,
                        1735600005000
                    )
                    """.trimIndent()
                )
            }
            v12Helper.close()

            val db = Room.databaseBuilder(context, AppDatabase::class.java, v12DbName)
                .addMigrations(AppDatabase.MIGRATION_12_13)
                .allowMainThreadQueries()
                .build()
            try {
                // Verify PRAGMA table_info has nullable expectedChecksum and checksumStatus columns
                val columns = mutableMapOf<String, Int>()
                db.openHelper.readableDatabase.query("PRAGMA table_info(download_tasks)").use { cursor ->
                    val nameIdx = cursor.getColumnIndexOrThrow("name")
                    val notNullIdx = cursor.getColumnIndexOrThrow("notnull")
                    while (cursor.moveToNext()) {
                        columns[cursor.getString(nameIdx)] = cursor.getInt(notNullIdx)
                    }
                }
                assertEquals(0, columns["expectedChecksum"])
                assertEquals(0, columns["checksumStatus"])

                // Existing v12 task survives intact with null checksum columns
                val task = db.downloadDao().getTaskById(33L)
                assertNotNull(task)
                assertEquals("firmware.zip", task!!.fileName)
                assertEquals(1, task.priority)
                assertEquals(512, task.speedLimitKbps)
                assertEquals(null, task.expectedChecksum)
                assertEquals(null, task.checksumStatus)

                // Verify new DAO update helpers persist expectedChecksum & checksumStatus cleanly
                val sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
                db.downloadDao().updateTaskChecksum(33L, sha256, "PENDING")
                val pending = db.downloadDao().getTaskById(33L)
                assertEquals(sha256, pending?.expectedChecksum)
                assertEquals("PENDING", pending?.checksumStatus)

                db.downloadDao().updateTaskChecksumStatus(33L, "VERIFIED")
                val verified = db.downloadDao().getTaskById(33L)
                assertEquals(sha256, verified?.expectedChecksum)
                assertEquals("VERIFIED", verified?.checksumStatus)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(v12DbName)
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

    private class LegacyV8DatabaseHelper(
        context: Context,
        dbName: String
    ) : SQLiteOpenHelper(context, dbName, null, 8) {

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
                    `category` TEXT NOT NULL DEFAULT '',
                    `targetSubdir` TEXT NOT NULL DEFAULT '',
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_chunks_taskId` ON `download_chunks` (`taskId`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_hls_segments_taskId` ON `hls_segments` (`taskId`)")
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
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_bookmarks_url` ON `bookmarks` (`url`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_history_visitedAt` ON `browser_history` (`visitedAt`)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private class LegacyV10DatabaseHelper(
        context: Context,
        dbName: String
    ) : SQLiteOpenHelper(context, dbName, null, 10) {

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
                    `category` TEXT NOT NULL,
                    `targetSubdir` TEXT NOT NULL,
                    `totalBytes` INTEGER NOT NULL,
                    `downloadedBytes` INTEGER NOT NULL,
                    `threadCount` INTEGER NOT NULL,
                    `supportsRange` INTEGER NOT NULL,
                    `status` TEXT NOT NULL,
                    `errorMessage` TEXT,
                    `cookie` TEXT,
                    `referer` TEXT,
                    `userAgent` TEXT,
                    `customHeadersJson` TEXT NOT NULL,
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
                    `etag` TEXT,
                    `lastModified` TEXT,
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_chunks_taskId` ON `download_chunks` (`taskId`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_hls_segments_taskId` ON `hls_segments` (`taskId`)")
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
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_bookmarks_url` ON `bookmarks` (`url`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_history_visitedAt` ON `browser_history` (`visitedAt`)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private class LegacyV11DatabaseHelper(
        context: Context,
        dbName: String
    ) : SQLiteOpenHelper(context, dbName, null, 11) {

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
                    `category` TEXT NOT NULL,
                    `targetSubdir` TEXT NOT NULL,
                    `totalBytes` INTEGER NOT NULL,
                    `downloadedBytes` INTEGER NOT NULL,
                    `threadCount` INTEGER NOT NULL,
                    `supportsRange` INTEGER NOT NULL,
                    `status` TEXT NOT NULL,
                    `errorMessage` TEXT,
                    `cookie` TEXT,
                    `referer` TEXT,
                    `userAgent` TEXT,
                    `customHeadersJson` TEXT NOT NULL,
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
                    `etag` TEXT,
                    `lastModified` TEXT,
                    `groupId` TEXT,
                    `groupTitle` TEXT,
                    `queueOrder` INTEGER NOT NULL DEFAULT 0,
                    `scheduledAt` INTEGER,
                    `scheduleEndAt` INTEGER,
                    `scheduleConstraints` INTEGER NOT NULL DEFAULT 0,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_tasks_groupId` ON `download_tasks` (`groupId`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_chunks_taskId` ON `download_chunks` (`taskId`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_hls_segments_taskId` ON `hls_segments` (`taskId`)")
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
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_bookmarks_url` ON `bookmarks` (`url`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_history_visitedAt` ON `browser_history` (`visitedAt`)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private class LegacyV12DatabaseHelper(
        context: Context,
        dbName: String
    ) : SQLiteOpenHelper(context, dbName, null, 12) {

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
                    `category` TEXT NOT NULL,
                    `targetSubdir` TEXT NOT NULL,
                    `totalBytes` INTEGER NOT NULL,
                    `downloadedBytes` INTEGER NOT NULL,
                    `threadCount` INTEGER NOT NULL,
                    `supportsRange` INTEGER NOT NULL,
                    `status` TEXT NOT NULL,
                    `errorMessage` TEXT,
                    `cookie` TEXT,
                    `referer` TEXT,
                    `userAgent` TEXT,
                    `customHeadersJson` TEXT NOT NULL,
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
                    `etag` TEXT,
                    `lastModified` TEXT,
                    `groupId` TEXT,
                    `groupTitle` TEXT,
                    `queueOrder` INTEGER NOT NULL DEFAULT 0,
                    `priority` INTEGER NOT NULL DEFAULT 0,
                    `speedLimitKbps` INTEGER NOT NULL DEFAULT 0,
                    `scheduledAt` INTEGER,
                    `scheduleEndAt` INTEGER,
                    `scheduleConstraints` INTEGER NOT NULL DEFAULT 0,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_tasks_groupId` ON `download_tasks` (`groupId`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_chunks_taskId` ON `download_chunks` (`taskId`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_hls_segments_taskId` ON `hls_segments` (`taskId`)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `bookmarks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `title` TEXT NOT NULL,
                    `url` TEXT NOT NULL,
                    `folder` TEXT NOT NULL DEFAULT '',
                    `createdAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_bookmarks_url` ON `bookmarks` (`url`)")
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
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_history_visitedAt` ON `browser_history` (`visitedAt`)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `domain_rules` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `hostPattern` TEXT NOT NULL,
                    `threadCount` INTEGER NOT NULL,
                    `speedLimitKbps` INTEGER NOT NULL,
                    `targetSubdir` TEXT NOT NULL,
                    `customHeadersJson` TEXT NOT NULL,
                    `useBrowserCookies` INTEGER NOT NULL,
                    `enabled` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_domain_rules_hostPattern` ON `domain_rules` (`hostPattern`)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
