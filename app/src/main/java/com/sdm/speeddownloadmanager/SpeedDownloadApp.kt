package com.sdm.speeddownloadmanager

import android.app.Application
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.CrossDomainCookieStripInterceptor
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.engine.hls.HlsDownloadEngine
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.engine.hls.HlsSegmentMuxer
import com.sdm.speeddownloadmanager.engine.zip.RemoteZipDownloadEngine
import com.sdm.speeddownloadmanager.engine.zip.RemoteZipInspector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.TimeUnit

class SpeedDownloadApp : Application() {

    internal val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: AppDatabase
        private set

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var bandwidthLimiter: BandwidthLimiter
        private set

    lateinit var okHttpClient: OkHttpClient
        private set

    lateinit var fileExporter: FileExporter
        private set

    lateinit var repository: DownloadRepository
        private set

    lateinit var downloadEngine: MultiThreadDownloadEngine
        private set

    lateinit var hlsPlaylistParser: HlsPlaylistParser
        private set

    lateinit var hlsDownloadEngine: HlsDownloadEngine
        private set

    lateinit var remoteZipInspector: RemoteZipInspector
        private set

    lateinit var remoteZipDownloadEngine: RemoteZipDownloadEngine
        private set

    lateinit var startupRecoveryJob: Job
        private set

    override fun onCreate() {
        super.onCreate()
        BrowserUserAgentProvider.attachContext(applicationContext)
        appScope.launch(Dispatchers.IO) {
            BrowserUserAgentProvider.initialize(applicationContext)
        }
        database = AppDatabase.getInstance(this)
        settingsRepository = SettingsRepository(applicationContext)
        bandwidthLimiter = BandwidthLimiter(settingsRepository)

        val okHttpDispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 32
        }
        okHttpClient = OkHttpClient.Builder()
            .dispatcher(okHttpDispatcher)
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(32, 1, TimeUnit.MINUTES))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor(CrossDomainCookieStripInterceptor())
            .retryOnConnectionFailure(false)
            .build()

        fileExporter = FileExporter(settingsRepository)
        repository = DownloadRepository(
            downloadDao = database.downloadDao(),
            appContext = applicationContext,
            fileExporter = fileExporter
        )
        downloadEngine = MultiThreadDownloadEngine(
            context = applicationContext,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter
        )
        hlsPlaylistParser = HlsPlaylistParser(okHttpClient = okHttpClient)
        hlsDownloadEngine = HlsDownloadEngine(
            context = applicationContext,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            playlistParser = hlsPlaylistParser,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            segmentMuxer = HlsSegmentMuxer(applicationContext)
        )
        remoteZipInspector = RemoteZipInspector(okHttpClient = okHttpClient)
        remoteZipDownloadEngine = RemoteZipDownloadEngine(
            context = applicationContext,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter
        )

        // Ensure tasks interrupted by previous process death are marked PAUSED so they can be resumed cleanly.
        startupRecoveryJob = appScope.launch {
            repository.recoverInterruptedTasks()
        }
        // Async lightweight sweep of orphaned .part files and hls_task_* directories after recovery finishes.
        appScope.launch(Dispatchers.IO) {
            startupRecoveryJob.join()
            runCatching {
                repository.cleanupOrphanedTempFiles(
                    fileExporter.getTempDownloadsDir(applicationContext)
                )
            }
        }
    }
}
