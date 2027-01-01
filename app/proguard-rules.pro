# =============================================================================
# Speed Download Manager - R8 / ProGuard Rules (v1.5.0 Release Audit)
# Combined with AGP src/main/keepRules/rules.keep during release optimization.
# =============================================================================

# 1. Android App Components & WorkManager Workers
# Manifest-declared widgets/tiles and reflection-invoked (Context, WorkerParameters) workers
-keep class com.sdm.speeddownloadmanager.widget.SpeedDownloadWidgetProvider {
    public <init>();
}
-keep class com.sdm.speeddownloadmanager.service.DownloadQuickSettingsTileService {
    public <init>();
}
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.sdm.speeddownloadmanager.service.ScheduledDownloadWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.sdm.speeddownloadmanager.service.ScheduleWindowStopWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.sdm.speeddownloadmanager.service.UpdateCheckWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# 2. Room v13 Database, Entities, DAOs & TypeConverters
# Includes v12 schema additions: domain_rules, download_tasks.(priority, speedLimitKbps), bookmarks.folder
# Includes v13 schema additions: download_tasks.(expectedChecksum, checksumStatus)
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep class com.sdm.speeddownloadmanager.data.local.AppDatabase { *; }
-keep class com.sdm.speeddownloadmanager.data.local.*_Impl { *; }
-keep class com.sdm.speeddownloadmanager.data.local.Converters { *; }
-keep @androidx.room.Entity class com.sdm.speeddownloadmanager.data.local.** { *; }
-keep @androidx.room.Dao interface com.sdm.speeddownloadmanager.data.local.** { *; }
-keep class com.sdm.speeddownloadmanager.data.local.DownloadTaskEntity { *; }
-keep class com.sdm.speeddownloadmanager.data.local.BookmarkEntity { *; }
-keep class com.sdm.speeddownloadmanager.data.local.DomainRuleEntity { *; }
-keep interface com.sdm.speeddownloadmanager.data.local.DownloadDao { *; }
-keep interface com.sdm.speeddownloadmanager.data.local.BrowserDao { *; }
-keep interface com.sdm.speeddownloadmanager.data.local.DomainRuleDao { *; }

# 3. JSON Serialization Models (Queue Export/Import .json & Settings/Bookmark Folders Backup/Restore)
-keep class com.sdm.speeddownloadmanager.util.QueueExportEntry { *; }
-keep class com.sdm.speeddownloadmanager.util.QueueImportResult { *; }
-keep class com.sdm.speeddownloadmanager.util.BackupAdBlockSubscription { *; }
-keep class com.sdm.speeddownloadmanager.util.BackupSettings { *; }
-keep class com.sdm.speeddownloadmanager.util.BackupBookmark { *; }
-keep class com.sdm.speeddownloadmanager.util.BackupDomainRule { *; }
-keep class com.sdm.speeddownloadmanager.util.BackupPayload { *; }
-keep class com.sdm.speeddownloadmanager.util.BackupRestoreSummary { *; }
-keep interface com.sdm.speeddownloadmanager.util.BackupParseResult { *; }
-keep class com.sdm.speeddownloadmanager.util.BackupParseResult$* { *; }

# 4. Persisted Enums & Domain Constants (stored by .name / restored via valueOf() or entries lookup)
# - DownloadStatus & DownloadType: Room TypeConverters
# - DownloadPriority: Room download_tasks.priority & Queue Export/Import JSON
# - MediaQualityPreset: PairedStreamTaskDescriptor (lazy playlist & Audio Only)
# - AppThemeMode, AppLanguage, ProxyType & DohMode: DataStore Preferences & BackupManager JSON
# - MediaPreviewKind & QuickSettingsTileAction: In-app preview & QS tile state
-keep enum com.sdm.speeddownloadmanager.engine.DownloadStatus { *; }
-keep enum com.sdm.speeddownloadmanager.engine.DownloadType { *; }
-keep class com.sdm.speeddownloadmanager.engine.DownloadPriority { *; }
-keep enum com.sdm.speeddownloadmanager.engine.extractor.MediaQualityPreset { *; }
-keep enum com.sdm.speeddownloadmanager.data.settings.AppThemeMode { *; }
-keep enum com.sdm.speeddownloadmanager.data.settings.AppLanguage { *; }
-keep enum com.sdm.speeddownloadmanager.data.settings.ProxyType { *; }
-keep enum com.sdm.speeddownloadmanager.data.settings.DohMode { *; }
-keep enum com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine { *; }
-keep class com.sdm.speeddownloadmanager.browser.ClosedTabSnapshot { *; }
-keep class com.sdm.speeddownloadmanager.browser.SavedBrowserTab { *; }
-keep class com.sdm.speeddownloadmanager.browser.SavedBrowserSession { *; }
-keep enum com.sdm.speeddownloadmanager.ui.MediaPreviewKind { *; }
-keep enum com.sdm.speeddownloadmanager.service.QuickSettingsTileAction { *; }
-keep enum com.sdm.speeddownloadmanager.util.ChecksumAlgorithm { *; }
-keep class com.sdm.speeddownloadmanager.util.ChecksumStatus { *; }
-keep enum com.sdm.speeddownloadmanager.engine.zip.LocalZipErrorReason { *; }

# 5. Preserve classes and members annotated with @androidx.annotation.Keep
# Note: YouTube flat-playlist parser (YtDlpJsonParser), extractors, ExpiredLinkRefreshValidator,
# and DynamicSegmentSplitter use org.json / direct Kotlin calls without reflection, so they
# remain fully R8-optimizable without broad package keep rules.
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}
