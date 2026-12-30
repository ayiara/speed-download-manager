# =============================================================================
# Speed Download Manager - R8 / ProGuard Rules (v1.4.0 Release Audit)
# Combined with AGP src/main/keepRules/rules.keep during release optimization.
# =============================================================================

# 1. WorkManager Workers (reflection-invoked (Context, WorkerParameters) constructors)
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

# 2. Room v11 Database, Entities, DAOs & TypeConverters
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep class com.sdm.speeddownloadmanager.data.local.AppDatabase { *; }
-keep class com.sdm.speeddownloadmanager.data.local.*_Impl { *; }
-keep class com.sdm.speeddownloadmanager.data.local.Converters { *; }
-keep @androidx.room.Entity class com.sdm.speeddownloadmanager.data.local.** { *; }
-keep @androidx.room.Dao interface com.sdm.speeddownloadmanager.data.local.** { *; }

# 3. Persisted Enums (stored by .name / restored via valueOf() or entries lookup)
# - DownloadStatus & DownloadType: Room TypeConverters
# - MediaQualityPreset: PairedStreamTaskDescriptor (lazy playlist & Audio Only)
# - ProxyType & DohMode: DataStore Preferences & BackupManager JSON
-keep enum com.sdm.speeddownloadmanager.engine.DownloadStatus { *; }
-keep enum com.sdm.speeddownloadmanager.engine.DownloadType { *; }
-keep enum com.sdm.speeddownloadmanager.engine.extractor.MediaQualityPreset { *; }
-keep enum com.sdm.speeddownloadmanager.data.settings.ProxyType { *; }
-keep enum com.sdm.speeddownloadmanager.data.settings.DohMode { *; }

# 4. Preserve classes and members annotated with @androidx.annotation.Keep
# Note: YouTube flat-playlist parser (YtDlpJsonParser), extractors, ExpiredLinkRefreshValidator,
# and DynamicSegmentSplitter use org.json / direct Kotlin calls without reflection, so they
# remain fully R8-optimizable without broad package keep rules.
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}
