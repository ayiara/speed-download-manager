package com.sdm.speeddownloadmanager.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DownloadTaskEntity::class,
        DownloadChunkEntity::class,
        HlsSegmentEntity::class,
        BookmarkEntity::class,
        BrowserHistoryEntity::class,
        DomainRuleEntity::class
    ],
    version = 13,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun downloadDao(): DownloadDao

    abstract fun browserDao(): BrowserDao

    abstract fun domainRuleDao(): DomainRuleDao

    companion object {
        private const val DATABASE_NAME = "speed_download_manager.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN cookie TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN referer TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN userAgent TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN downloadType TEXT NOT NULL DEFAULT 'DIRECT'")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN totalSegments INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN completedSegments INTEGER NOT NULL DEFAULT 0")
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
                        FOREIGN KEY(`taskId`) REFERENCES `download_tasks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_hls_segments_taskId` ON `hls_segments` (`taskId`)"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE hls_segments ADD COLUMN trackType TEXT NOT NULL DEFAULT 'VIDEO'")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN audioPlaylistUrl TEXT")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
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
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN sourcePageUrl TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN trimStartSec REAL")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN trimEndSec REAL")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN remoteZipEntryName TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN remoteZipLocalHeaderOffset INTEGER")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN remoteZipCompressedSize INTEGER")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN remoteZipUncompressedSize INTEGER")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN remoteZipMethod INTEGER")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN remoteZipCrc32 INTEGER")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE hls_segments ADD COLUMN byteRangeOffset INTEGER")
                db.execSQL("ALTER TABLE hls_segments ADD COLUMN byteRangeLength INTEGER")
                db.execSQL("ALTER TABLE hls_segments ADD COLUMN initByteRangeOffset INTEGER")
                db.execSQL("ALTER TABLE hls_segments ADD COLUMN initByteRangeLength INTEGER")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN exportedRelativePath TEXT")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN category TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN targetSubdir TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN customHeadersJson TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN etag TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN lastModified TEXT")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN groupId TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN groupTitle TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN queueOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN scheduledAt INTEGER")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN scheduleEndAt INTEGER")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN scheduleConstraints INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_download_tasks_groupId` ON `download_tasks` (`groupId`)"
                )
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN priority INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN speedLimitKbps INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE bookmarks ADD COLUMN folder TEXT NOT NULL DEFAULT ''")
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
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_domain_rules_hostPattern` ON `domain_rules` (`hostPattern`)"
                )
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN expectedChecksum TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN checksumStatus TEXT")
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        @Volatile
        private var instanceDbPath: String? = null

        fun getInstance(context: Context): AppDatabase {
            val appContext = context.applicationContext
            val targetPath = appContext.getDatabasePath(DATABASE_NAME).absolutePath
            val existing = instance
            if (existing != null && instanceDbPath == targetPath) {
                return existing
            }
            return synchronized(this) {
                val current = instance
                if (current != null && instanceDbPath == targetPath) {
                    current
                } else {
                    Room.databaseBuilder(
                        appContext,
                        AppDatabase::class.java,
                        DATABASE_NAME
                    )
                        .addMigrations(
                            MIGRATION_1_2,
                            MIGRATION_2_3,
                            MIGRATION_3_4,
                            MIGRATION_4_5,
                            MIGRATION_5_6,
                            MIGRATION_6_7,
                            MIGRATION_7_8,
                            MIGRATION_8_9,
                            MIGRATION_9_10,
                            MIGRATION_10_11,
                            MIGRATION_11_12,
                            MIGRATION_12_13
                        )
                        .build()
                        .also {
                            instance = it
                            instanceDbPath = targetPath
                        }
                }
            }
        }

        internal fun resetForTesting() {
            synchronized(this) {
                instance?.close()
                instance = null
                instanceDbPath = null
            }
        }
    }
}
