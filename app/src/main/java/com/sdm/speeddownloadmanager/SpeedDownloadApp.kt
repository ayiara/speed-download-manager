package com.sdm.speeddownloadmanager

import android.app.Application
import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.browser.WebViewDohProxyCoordinator
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockFilterManager
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockFilterRepository
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.CrossDomainCookieStripInterceptor
import com.sdm.speeddownloadmanager.engine.DynamicOkHttpClientProvider
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.engine.dash.DashDownloadEngine
import com.sdm.speeddownloadmanager.engine.dash.DashManifestParser
import com.sdm.speeddownloadmanager.engine.dash.DashSegmentMuxer
import com.sdm.speeddownloadmanager.engine.dns.DohDnsResolver
import com.sdm.speeddownloadmanager.engine.extractor.ExpiredExtractorLinkRefresher
import com.sdm.speeddownloadmanager.engine.extractor.PairedStreamTaskEngine
import com.sdm.speeddownloadmanager.engine.extractor.PythonRuntimeManager
import com.sdm.speeddownloadmanager.engine.extractor.SdmExtractorDownloadEnqueuer
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstallState
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstaller
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpProcessRunner
import com.sdm.speeddownloadmanager.engine.hls.HlsDownloadEngine
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.engine.hls.HlsSegmentMuxer
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator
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

    lateinit var dohDnsResolver: DohDnsResolver
        private set

    lateinit var webViewDohProxyCoordinator: WebViewDohProxyCoordinator
        private set

    lateinit var okHttpClientProvider: DynamicOkHttpClientProvider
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

    lateinit var dashManifestParser: DashManifestParser
        private set

    lateinit var dashDownloadEngine: DashDownloadEngine
        private set

    lateinit var remoteZipInspector: RemoteZipInspector
        private set

    lateinit var remoteZipDownloadEngine: RemoteZipDownloadEngine
        private set

    lateinit var adBlockFilterManager: AdBlockFilterManager
        private set

    lateinit var adBlockFilterRepository: AdBlockFilterRepository
        private set

    lateinit var startupRecoveryJob: Job
        private set

    // Strictly lazy extractor & paired-stream components — 0 ms startup impact in onCreate()
    val pythonRuntimeManager: PythonRuntimeManager by lazy {
        PythonRuntimeManager(applicationContext)
    }

    val ytDlpInstaller: YtDlpInstaller by lazy {
        YtDlpInstaller(
            context = applicationContext,
            clientProvider = okHttpClientProvider::resolveClient
        )
    }

    val ytDlpProcessRunner: YtDlpProcessRunner by lazy {
        YtDlpProcessRunner(
            runtimeManager = pythonRuntimeManager,
            installer = ytDlpInstaller
        )
    }

    val ytDlpExtractor: YtDlpExtractor by lazy {
        YtDlpExtractor(
            processRunner = ytDlpProcessRunner,
            cookieCacheDir = cacheDir
        )
    }

    val pairedStreamDownloadCoordinator: PairedStreamDownloadCoordinator by lazy {
        PairedStreamDownloadCoordinator(
            context = applicationContext,
            okHttpClient = okHttpClient,
            fileExporter = fileExporter,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            clientProvider = okHttpClientProvider::resolveClient
        )
    }

    val pairedStreamTaskEngine: PairedStreamTaskEngine by lazy {
        PairedStreamTaskEngine(
            context = applicationContext,
            repository = repository,
            settingsRepository = settingsRepository,
            coordinator = pairedStreamDownloadCoordinator,
            directDownloadEngine = downloadEngine,
            extractorProvider = { ytDlpExtractor }
        )
    }

    val extractorDownloadEnqueuer: SdmExtractorDownloadEnqueuer by lazy {
        SdmExtractorDownloadEnqueuer(
            appContext = applicationContext,
            repository = repository,
            settingsRepository = settingsRepository
        )
    }

    /**
     * Re-resolves expired signed CDN URLs (TikTok, YouTube, ...) from a task's `sourcePageUrl`.
     * Strictly lazy so app startup pays nothing until a download actually fails with HTTP 401/403.
     */
    val expiredExtractorLinkRefresher: ExpiredExtractorLinkRefresher by lazy {
        ExpiredExtractorLinkRefresher(
            repository = repository,
            extractorProvider = { ytDlpExtractor },
            isExtractorInstalled = { ytDlpInstaller.getStatus() is YtDlpInstallState.Ready }
        )
    }

    override fun onCreate() {
        super.onCreate()
        BrowserUserAgentProvider.attachContext(applicationContext)
        appScope.launch(Dispatchers.IO) {
            BrowserUserAgentProvider.initialize(applicationContext)
        }
        database = AppDatabase.getInstance(this)
        settingsRepository = SettingsRepository(applicationContext)
        bandwidthLimiter = BandwidthLimiter(settingsRepository)

        dohDnsResolver = DohDnsResolver(
            configProvider = { settingsRepository.currentSettings.dohConfig }
        )

        val okHttpDispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 32
        }
        okHttpClient = OkHttpClient.Builder()
            .dispatcher(okHttpDispatcher)
            .dns(dohDnsResolver)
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

        okHttpClientProvider = DynamicOkHttpClientProvider(
            baseClient = okHttpClient,
            settingsRepository = settingsRepository,
            dohResolver = dohDnsResolver
        )

        webViewDohProxyCoordinator = WebViewDohProxyCoordinator(
            dohDnsResolver = dohDnsResolver,
            settingsRepository = settingsRepository
        )
        webViewDohProxyCoordinator.startObserving(appScope)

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
            bandwidthLimiter = bandwidthLimiter,
            clientProvider = okHttpClientProvider::resolveClient
        )
        hlsPlaylistParser = HlsPlaylistParser(
            okHttpClient = okHttpClient,
            clientProvider = okHttpClientProvider::resolveClient
        )
        hlsDownloadEngine = HlsDownloadEngine(
            context = applicationContext,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            playlistParser = hlsPlaylistParser,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            segmentMuxer = HlsSegmentMuxer(applicationContext),
            clientProvider = okHttpClientProvider::resolveClient
        )
        dashManifestParser = DashManifestParser(
            okHttpClient = okHttpClient,
            clientProvider = okHttpClientProvider::resolveClient
        )
        dashDownloadEngine = DashDownloadEngine(
            context = applicationContext,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            manifestParser = dashManifestParser,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            segmentMuxer = DashSegmentMuxer(applicationContext),
            clientProvider = okHttpClientProvider::resolveClient
        )
        remoteZipInspector = RemoteZipInspector(
            okHttpClient = okHttpClient,
            clientProvider = okHttpClientProvider::resolveClient
        )
        remoteZipDownloadEngine = RemoteZipDownloadEngine(
            context = applicationContext,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            clientProvider = okHttpClientProvider::resolveClient
        )

        adBlockFilterManager = AdBlockFilterManager(
            context = applicationContext,
            settingsRepository = settingsRepository,
            clientProvider = okHttpClientProvider::resolveClient
        )
        adBlockFilterRepository = AdBlockFilterRepository(
            context = applicationContext,
            settingsRepository = settingsRepository,
            clientProvider = okHttpClientProvider::resolveClient
        )
        appScope.launch(Dispatchers.IO) {
            runCatching { adBlockFilterManager.reloadFromStorage() }
            runCatching { adBlockFilterRepository.loadCachedListsIntoAdBlocker() }
        }

        // Ensure tasks interrupted by previous process death are marked PAUSED so they can be resumed cleanly.
        startupRecoveryJob = appScope.launch {
            runCatching {
                repository.recoverInterruptedTasks()
            }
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
