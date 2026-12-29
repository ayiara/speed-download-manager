# Keep all WorkManager ListenableWorker / CoroutineWorker subclasses and their
# reflection-invoked (Context, WorkerParameters) constructors under R8 optimization.
-keep class * extends androidx.work.ListenableWorker {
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

# Preserve classes and members annotated with @androidx.annotation.Keep
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}
