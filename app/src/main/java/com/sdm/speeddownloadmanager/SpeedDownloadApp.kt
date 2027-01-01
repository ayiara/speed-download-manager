package com.sdm.speeddownloadmanager

import android.app.Application
import android.content.ComponentCallbacks2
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
import com.sdm.speeddownloadmanager.engine.extractor.ExtractorCookieManager
import com.sdm.speeddownloadmanager.engine.extractor.PairedStreamTaskEngine
import com.sdm.speeddownloadmanager.engine.extractor.PythonRuntimeManager
import com.sdm.speeddownloadmanager.engine.extractor.SdmExtractorDownloadEnqueuer
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstallState
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstaller
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpProcessRunner
import com.sdm.speeddownloadmanager.engine.extractor.AndroidSilentWebViewMediaResolver
import com.sdm.speeddownloadmanager.engine.extractor.AndroidSilentWebViewPhotoGalleryResolver
import com.sdm.speeddownloadmanager.engine.extractor.SilentWebViewMediaResolver
import com.sdm.speeddownloadmanager.engine.extractor.SilentWebViewPhotoGalleryResolver
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpStreamFallback
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpWorkerStreamFallback
import com.sdm.speeddownloadmanager.engine.hls.HlsDownloadEngine
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.engine.hls.HlsSegmentMuxer
import com.sdm.speeddownloadmanager.engine.muxer.PairedStreamDownloadCoordinator
import com.sdm.speeddownloadmanager.engine.zip.RemoteZipDownloadEngine
import com.sdm.speeddownloadmanager.engine.zip.RemoteZipInspector
import com.sdm.speeddownloadmanager.ui.extractor.ExtractorThumbnailCache
import com.sdm.speeddownloadmanager.util.DomainRuleMatcher
import com.sdm.speeddownloadmanager.util.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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

    lateinit var adBlockFilterManager: AdBlockFilterManager
        private set

    lateinit var adBlockFilterRepository: AdBlockFilterRepository
        private set

    lateinit var startupRecoveryJob: Job
        private set

    // Lazy secondary engines & parsers — zero cold-start overhead until first use
    val hlsPlaylistParser: HlsPlaylistParser by lazy {
        HlsPlaylistParser(
            okHttpClient = okHttpClient,
            clientProvider = okHttpClientProvider::resolveClient
        )
    }

    val hlsDownloadEngine: HlsDownloadEngine by lazy {
        HlsDownloadEngine(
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
    }

    val dashManifestParser: DashManifestParser by lazy {
        DashManifestParser(
            okHttpClient = okHttpClient,
            clientProvider = okHttpClientProvider::resolveClient
        )
    }

    val dashDownloadEngine: DashDownloadEngine by lazy {
        DashDownloadEngine(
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
    }

    val remoteZipInspector: RemoteZipInspector by lazy {
        RemoteZipInspector(
            okHttpClient = okHttpClient,
            clientProvider = okHttpClientProvider::resolveClient
        )
    }

    val remoteZipDownloadEngine: RemoteZipDownloadEngine by lazy {
        RemoteZipDownloadEngine(
            context = applicationContext,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            clientProvider = okHttpClientProvider::resolveClient
        )
    }

    @Volatile
    private var isYtDlpRunnerInitialized = false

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
        isYtDlpRunnerInitialized = true
        YtDlpProcessRunner(
            runtimeManager = pythonRuntimeManager,
            installer = ytDlpInstaller
        )
    }

    val extractorCookieManager: ExtractorCookieManager by lazy {
        ExtractorCookieManager(applicationContext)
    }

    val ytDlpExtractor: YtDlpExtractor by lazy {
        YtDlpExtractor(
            processRunner = ytDlpProcessRunner,
            cookieCacheDir = cacheDir,
            silentPhotoGalleryResolverProvider = { silentPhotoGalleryResolver },
            enableUniversalBrowserCookies = { settingsRepository.currentSettings.universalBrowserCookieSync },
            customCookieSyncHostPredicate = { url ->
                runCatching {
                    val rules = runBlocking(Dispatchers.IO) { database.domainRuleDao().getEnabledRules() }
                    DomainRuleMatcher.findBestMatch(url, rules)?.useBrowserCookies == true
                }.getOrDefault(false)
            },
            importedCookieFileProvider = { extractorCookieManager.getImportedCookieFileIfPresent() }
        )
    }

    /**
     * Strictly lazy offscreen WebView fallback for TikTok Photo Mode & Instagram Photo/Carousel
     * posts when Python HTML extraction hits a JS challenge or login gate. Zero init in `onCreate()`.
     */
    val silentPhotoGalleryResolver: SilentWebViewPhotoGalleryResolver by lazy {
        AndroidSilentWebViewPhotoGalleryResolver(appContext = applicationContext)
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
            extractorProvider = { ytDlpExtractor },
            fileExporter = fileExporter,
            ytDlpStreamFallbackProvider = { ytDlpStreamFallback },
            silentWebViewResolverProvider = { silentWebViewMediaResolver }
        )
    }

    val extractorDownloadEnqueuer: SdmExtractorDownloadEnqueuer by lazy {
        SdmExtractorDownloadEnqueuer(
            appContext = applicationContext,
            repository = repository,
            settingsRepository = settingsRepository,
            clientProvider = okHttpClientProvider::resolveClient,
            fileExporter = fileExporter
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

    /**
     * Strictly lazy warm yt-dlp stream fallback used only when an initial TikTok CDN handoff
     * fails with HTTP 401/403 at 0 bytes in OkHttp (e.g. TLS/JA3 mismatch). Zero startup cost.
     */
    val ytDlpStreamFallback: YtDlpStreamFallback by lazy {
        YtDlpWorkerStreamFallback(
            extractorProvider = { ytDlpExtractor },
            isExtractorInstalled = { ytDlpInstaller.getStatus() is YtDlpInstallState.Ready }
        )
    }

    /**
     * Layer B strictly lazy offscreen WebView resolver triggered only when Layer A (`ytdlp_worker.py`)
     * still receives HTTP 401/403 on a TikTok download. Zero WebView initialization in `onCreate()`.
     */
    val silentWebViewMediaResolver: SilentWebViewMediaResolver by lazy {
        AndroidSilentWebViewMediaResolver(appContext = applicationContext)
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
            fileExporter = fileExporter,
            domainRuleDao = database.domainRuleDao(),
            onTaskCompletedObserver = { bytes ->
                val isWifi = isCurrentlyOnWifi()
                settingsRepository.recordDownloadCompletedStats(bytes, isWifi = isWifi)
                com.sdm.speeddownloadmanager.widget.SpeedDownloadWidgetProvider.requestUpdate(applicationContext)
            }
        )
        downloadEngine = MultiThreadDownloadEngine(
            context = applicationContext,
            okHttpClient = okHttpClient,
            repository = repository,
            fileExporter = fileExporter,
            settingsRepository = settingsRepository,
            bandwidthLimiter = bandwidthLimiter,
            clientProvider = okHttpClientProvider::resolveClient,
            ytDlpStreamFallbackProvider = { ytDlpStreamFallback },
            silentWebViewResolverProvider = { silentWebViewMediaResolver }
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
            runSuspendCatching { adBlockFilterManager.reloadFromStorage() }
            runSuspendCatching { adBlockFilterRepository.loadCachedListsIntoAdBlocker() }
        }

        // Ensure tasks interrupted by previous process death are marked PAUSED so they can be resumed cleanly.
        startupRecoveryJob = appScope.launch {
            runSuspendCatching {
                repository.recoverInterruptedTasks()
            }
        }
        // Async lightweight sweep of orphaned .part files and hls_task_* directories after recovery finishes.
        appScope.launch(Dispatchers.IO) {
            startupRecoveryJob.join()
            runSuspendCatching {
                repository.cleanupOrphanedTempFiles(
                    fileExporter.getTempDownloadsDir(applicationContext)
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            ExtractorThumbnailCache.clear()
            if (::okHttpClient.isInitialized) {
                runCatching { okHttpClient.connectionPool.evictAll() }
            }
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            if (isYtDlpRunnerInitialized) {
                runCatching { ytDlpProcessRunner.shutdownWorker("onTrimMemory($level)") }
            }
        }
    }

    internal fun isCurrentlyOnWifi(): Boolean {
        return runCatching {
            val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
        }.getOrDefault(false)
    }
}
