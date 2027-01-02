package com.sdm.speeddownloadmanager.browser

import android.app.Application
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.net.http.SslError
import android.os.SystemClock
import android.util.LruCache
import android.webkit.CookieManager
import android.webkit.WebViewClient
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.browser.grabber.CandidateDecision
import com.sdm.speeddownloadmanager.browser.grabber.DisguisedMediaProber
import com.sdm.speeddownloadmanager.browser.grabber.ProbeRequestContext
import com.sdm.speeddownloadmanager.browser.sw.ServiceWorkerInterceptHandler
import com.sdm.speeddownloadmanager.browser.sw.SpeedBrowserServiceWorkerManager
import com.sdm.speeddownloadmanager.browser.sw.TabSnapshot
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.local.BrowserDao
import com.sdm.speeddownloadmanager.data.local.BrowserHistoryEntity
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine
import com.sdm.speeddownloadmanager.engine.dash.DashManifest
import com.sdm.speeddownloadmanager.engine.dash.DashManifestParser
import com.sdm.speeddownloadmanager.engine.dash.DashSubtitleTrack
import com.sdm.speeddownloadmanager.engine.hls.HlsEncryptionMethod
import com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.engine.hls.HlsSegmentInfo
import com.sdm.speeddownloadmanager.engine.hls.HlsSubtitleRendition
import com.sdm.speeddownloadmanager.engine.hls.HlsVariant
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.util.AppLog
import com.sdm.speeddownloadmanager.util.CustomHeadersParser
import com.sdm.speeddownloadmanager.util.LocaleHelper
import com.sdm.speeddownloadmanager.util.SubtitleConverter
import org.json.JSONArray
import org.json.JSONTokener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class BookmarkHistoryTab(@param:StringRes val labelRes: Int) {
    BOOKMARKS(R.string.browser_menu_bookmarks),
    HISTORY(R.string.browser_menu_history)
}

enum class BrowserErrorKind {
    NETWORK,
    SSL_INTERCEPTED,
    TIMEOUT,
    BLOCKED
}

@Immutable
data class BrowserPageError(
    val url: String,
    val kind: BrowserErrorKind,
    val errorCode: Int? = null,
    val detail: String? = null
)

@Immutable
data class BrowserTabState(
    val tabId: String,
    val url: String = "",
    val title: String = "",
    val progress: Float = 0f,
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val blockedAdsCount: Int = 0,
    val detectedLinks: List<DetectedMediaItem> = emptyList(),
    val isDesktopMode: Boolean = false,
    val isNewTabPage: Boolean = true,
    val isPrivate: Boolean = false,
    val isRendererCrashed: Boolean = false,
    val pageError: BrowserPageError? = null
)

data class PendingTabLoadCommand(
    val commandId: Long = System.nanoTime(),
    val tabId: String,
    val url: String,
    val bypassAdBlockOnce: Boolean = false
)

data class BrowserSnackbarEvent(
    val id: Long = System.nanoTime(),
    val message: String,
    val actionLabel: String? = null,
    val actionUrl: String? = null,
    val isAdBlockNotice: Boolean = false,
    val isUndoCloseTabAction: Boolean = false
)

data class BrowserUiState(
    val tabs: List<BrowserTabState> = listOf(BrowserTabState(tabId = "tab_1")),
    val activeTabId: String = "tab_1",
    val isAdBlockerEnabled: Boolean = true,
    val whitelistedDomains: Set<String> = emptySet(),
    val desktopModeDomains: Set<String> = emptySet(),
    val jsDisabledDomains: Set<String> = emptySet(),
    val browserSearchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    val customSearchEngineUrl: String = "",
    val searchSuggestionsEnabled: Boolean = true,
    val browserToolbarAtBottom: Boolean = false,
    val browserTextZoomPercent: Int = BrowserTextZoomHelper.DEFAULT_PERCENT,
    val liveSearchSuggestions: List<OmniboxSuggestion> = emptyList(),
    val canUndoCloseTab: Boolean = false,
    val isWebDarkModeEnabled: Boolean = false,
    val isFullscreenVideo: Boolean = false,
    val isDetectedSheetVisible: Boolean = false,
    val isTabSwitcherVisible: Boolean = false,
    val isGridMenuVisible: Boolean = false,
    val isSiteShieldVisible: Boolean = false,
    val bookmarkHistorySheetTab: BookmarkHistoryTab? = null,
    val bookmarks: List<BookmarkEntity> = emptyList(),
    val history: List<BrowserHistoryEntity> = emptyList(),
    val historySearchQuery: String = "",
    val pendingLoadCommand: PendingTabLoadCommand? = null,
    val snackbarEvent: BrowserSnackbarEvent? = null,
    val privateSessionCleanupVersion: Long = 0L
) {
    val activeTab: BrowserTabState
        get() = tabs.firstOrNull { it.tabId == activeTabId } ?: tabs.first()

    val currentUrl: String
        get() = activeTab.url

    val pageTitle: String
        get() = activeTab.title

    val loadingProgress: Float
        get() = activeTab.progress

    val isLoading: Boolean
        get() = activeTab.isLoading

    val activePageError: BrowserPageError?
        get() = activeTab.pageError

    val canGoBack: Boolean
        get() = activeTab.canGoBack

    val canGoForward: Boolean
        get() = activeTab.canGoForward

    val detectedLinks: List<DetectedMediaItem>
        get() = activeTab.detectedLinks

    val currentHostDomain: String?
        get() = if (activeTab.isNewTabPage) {
            null
        } else {
            AdBlocker.normalizeWhitelistDomain(activeTab.url)
        }

    val isCurrentSiteWhitelisted: Boolean
        get() {
            val host = currentHostDomain ?: return false
            if (host in whitelistedDomains) return true
            var dotIndex = host.indexOf('.')
            while (dotIndex != -1 && dotIndex < host.length - 1) {
                if (host.substring(dotIndex + 1) in whitelistedDomains) return true
                dotIndex = host.indexOf('.', dotIndex + 1)
            }
            return false
        }

    val isAdBlockerEffectiveForCurrentSite: Boolean
        get() = isAdBlockerEnabled && !isCurrentSiteWhitelisted

    val isCurrentSiteDesktopModePinned: Boolean
        get() = currentHostDomain?.let {
            PerSiteBrowserPolicy.isDesktopModeEnabledForSite(it, desktopModeDomains)
        } == true

    val isCurrentSiteJsEnabled: Boolean
        get() = currentHostDomain?.let {
            PerSiteBrowserPolicy.isJavaScriptEnabledForSite(it, jsDisabledDomains)
        } ?: true

    val normalTabsCount: Int
        get() = tabs.count { !it.isPrivate }

    val privateTabsCount: Int
        get() = tabs.count { it.isPrivate }

    val isCurrentPageBookmarked: Boolean
        get() {
            val tab = activeTab
            if (tab.isNewTabPage || tab.url.isBlank()) return false
            val normalizedCurrent = normalizeUrlKey(tab.url)
            return bookmarks.any { normalizeUrlKey(it.url) == normalizedCurrent }
        }

    companion object {
        fun normalizeUrlKey(url: String): String = url.trim().trimEnd('/')
    }
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class BrowserViewModel(application: Application) : AndroidViewModel(application) {

    private val app: SpeedDownloadApp = application as SpeedDownloadApp
    private val browserDao: BrowserDao = app.database.browserDao()
    private val hlsPlaylistParser: HlsPlaylistParser = app.hlsPlaylistParser
    private val dashManifestParser: DashManifestParser = app.dashManifestParser
    private val disguisedMediaProber: DisguisedMediaProber = DisguisedMediaProber(
        okHttpClient = app.okHttpClient,
        clientProvider = app.okHttpClientProvider::resolveClient
    )
    private val probeClientLock = Any()

    @Volatile
    private var lastBaseProbeClient: OkHttpClient? = null

    @Volatile
    private var cachedProbeOkHttpClient: OkHttpClient? = null

    private fun resolveProbeOkHttpClient(): OkHttpClient {
        val base = app.okHttpClientProvider.resolveClient()
        val existing = cachedProbeOkHttpClient
        if (existing != null && lastBaseProbeClient === base) {
            return existing
        }
        synchronized(probeClientLock) {
            val recheck = cachedProbeOkHttpClient
            if (recheck != null && lastBaseProbeClient === base) {
                return recheck
            }
            val built = base.newBuilder()
                .connectTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
            lastBaseProbeClient = base
            cachedProbeOkHttpClient = built
            return built
        }
    }

    private val tabIdCounter = AtomicLong(1L)
    private val initialTabId = "tab_1"
    val tabPreviewCache = TabPreviewCache()
    private val initialSettings = app.settingsRepository.currentSettings
    private val initialAdBlockerEnabled: Boolean = initialSettings.adBlockerDefaultEnabled

    private val _uiState = MutableStateFlow(
        BrowserUiState(
            tabs = listOf(BrowserTabState(tabId = initialTabId)),
            activeTabId = initialTabId,
            isAdBlockerEnabled = initialAdBlockerEnabled,
            whitelistedDomains = initialSettings.adBlockerWhitelistedDomains,
            desktopModeDomains = initialSettings.desktopModeDomains,
            jsDisabledDomains = initialSettings.jsDisabledDomains,
            browserSearchEngine = initialSettings.browserSearchEngine,
            customSearchEngineUrl = initialSettings.customSearchEngineUrl,
            searchSuggestionsEnabled = initialSettings.searchSuggestionsEnabled,
            browserToolbarAtBottom = initialSettings.browserToolbarAtBottom,
            browserTextZoomPercent = initialSettings.browserTextZoomPercent,
            isWebDarkModeEnabled = initialSettings.webDarkModeEnabled
        )
    )
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    private val historySearchQueryFlow = MutableStateFlow("")
    private var liveSuggestionsJob: Job? = null
    private var lastOmniboxQuery: String = ""
    private var lastOmniboxIsPrivate: Boolean = false

    // Lock-free snapshots for WebViewClient.shouldInterceptRequest (background IO threads)
    private val adBlockerEnabledRef = AtomicBoolean(initialAdBlockerEnabled)
    private val searchEngineRef = AtomicReference(
        initialSettings.browserSearchEngine to initialSettings.customSearchEngineUrl
    )
    private val desktopModeDomainsRef = AtomicReference(initialSettings.desktopModeDomains)
    private val jsDisabledDomainsRef = AtomicReference(initialSettings.jsDisabledDomains)
    private val undoCloseTabStack = UndoCloseTabStack()
    private val sessionRestoreCompleted = AtomicBoolean(false)
    private val tabUrlById = ConcurrentHashMap<String, String>()
    private val tabTitleById = ConcurrentHashMap<String, String>()
    private val tabPrivateById = ConcurrentHashMap<String, Boolean>()
    private val activeTabIdRef = AtomicReference(initialTabId)

    // Throttle rapid duplicate snackbars from aggressive ad redirect loops
    private val lastSnackbarAtMs = AtomicLong(0L)
    private val lastSnackbarMessage = AtomicReference<String?>(null)
    private val adBlockNoticeDebouncer = AdBlockNoticeDebouncer(
        cooldownMs = AD_BLOCK_SNACKBAR_COOLDOWN_MS,
        clockMs = { SystemClock.elapsedRealtime() }
    )

    // Bounded metadata LRU cache (max 200 entries; skipped for private tabs), tab-scoped Master->Variant correlation map, and concurrency throttle
    private val metadataCache = LruCache<String, ProbedMediaMetadata>(MAX_METADATA_CACHE_ENTRIES)
    private val variantMetaByTabId = ConcurrentHashMap<String, ConcurrentHashMap<String, VariantHint>>()
    internal val hlsMasterChildTracker = HlsMasterChildTracker()
    private val probeSemaphore = Semaphore(permits = MAX_CONCURRENT_PROBES)
    private val activeProbeJobs = ConcurrentHashMap<String, Job>()
    private val activeDisguisedProbeJobs = ConcurrentHashMap<String, Job>()

    // Debounced history recording & protection against gestureless redirect spam
    private val pendingHistoryJobs = ConcurrentHashMap<String, Job>()
    private val suppressedHistoryUrlByTab = ConcurrentHashMap<String, String>()

    // Per-tab ISP blackhole / stalled-load timeout watchdog and navigation lifecycle tracking
    internal var loadWatchdogTimeoutMs: Long = DEFAULT_LOAD_WATCHDOG_TIMEOUT_MS
    private val loadWatchdogJobs = ConcurrentHashMap<String, Job>()
    private val failedNavigationUrlByTab = ConcurrentHashMap<String, String>()
    private val userInitiatedNavigationByTab = ConcurrentHashMap<String, Boolean>()
    private val committedNavigationByTab = ConcurrentHashMap<String, Boolean>()
    private val tabStoppedByUserOrError = ConcurrentHashMap<String, Boolean>()
    private val _stopLoadingTabEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val stopLoadingTabEvents: SharedFlow<String> = _stopLoadingTabEvents.asSharedFlow()

    // Service Worker interception handler wired to SpeedBrowserServiceWorkerManager
    private val serviceWorkerInterceptHandler = ServiceWorkerInterceptHandler(
        tabRegistry = SpeedBrowserServiceWorkerManager.tabRegistry,
        isGlobalAdBlockEnabled = { adBlockerEnabledRef.get() },
        disguisedMediaProber = disguisedMediaProber,
        cookieProvider = { reqUrl ->
            runCatching { CookieManager.getInstance().getCookie(reqUrl) }.getOrNull()
        },
        defaultUserAgentProvider = { BrowserUserAgentProvider.getMobileUserAgent(app) },
        isHlsChildSuppressed = { tabId, url -> hlsMasterChildTracker.isSuppressedChild(tabId, url) },
        onAdBlocked = { tabId, _ -> onAdBlocked(tabId) },
        onMediaVerified = { tabId, item, _ -> onMediaDetected(tabId, item) },
        probeScope = viewModelScope
    )

    init {
        if (app.settingsRepository.isLoaded) {
            AdBlocker.updateWhitelistedDomains(initialSettings.adBlockerWhitelistedDomains)
            app.adBlockFilterRepository.triggerBackgroundSyncIfNeeded(
                scope = app.appScope,
                adBlockEnabled = initialAdBlockerEnabled
            )
        } else {
            viewModelScope.launch {
                val loaded = app.settingsRepository.readCurrentSettings()
                AdBlocker.updateWhitelistedDomains(loaded.adBlockerWhitelistedDomains)
                adBlockerEnabledRef.set(loaded.adBlockerDefaultEnabled)
                searchEngineRef.set(loaded.browserSearchEngine to loaded.customSearchEngineUrl)
                desktopModeDomainsRef.set(loaded.desktopModeDomains)
                jsDisabledDomainsRef.set(loaded.jsDisabledDomains)
                _uiState.update { current ->
                    current.copy(
                        isAdBlockerEnabled = loaded.adBlockerDefaultEnabled,
                        whitelistedDomains = loaded.adBlockerWhitelistedDomains,
                        desktopModeDomains = loaded.desktopModeDomains,
                        jsDisabledDomains = loaded.jsDisabledDomains,
                        browserSearchEngine = loaded.browserSearchEngine,
                        customSearchEngineUrl = loaded.customSearchEngineUrl,
                        searchSuggestionsEnabled = loaded.searchSuggestionsEnabled,
                        browserToolbarAtBottom = loaded.browserToolbarAtBottom,
                        browserTextZoomPercent = loaded.browserTextZoomPercent,
                        isWebDarkModeEnabled = loaded.webDarkModeEnabled
                    )
                }
                app.adBlockFilterRepository.triggerBackgroundSyncIfNeeded(
                    scope = app.appScope,
                    adBlockEnabled = loaded.adBlockerDefaultEnabled
                )
            }
        }
        syncServiceWorkerTabRegistry(_uiState.value)
        SpeedBrowserServiceWorkerManager.attachHandler(serviceWorkerInterceptHandler)

        // Restore persisted normal-tab session safely (Private tabs are never stored on disk)
        viewModelScope.launch {
            try {
                val rawSession = app.settingsRepository.readSavedBrowserSessionJson()
                val restored = BrowserSessionCodec.parse(rawSession)
                if (restored != null) {
                    val desktopDomains = desktopModeDomainsRef.get()
                    _uiState.update { current ->
                        val isStillPristineNtp = current.tabs.size == 1 &&
                            current.tabs[0].isNewTabPage &&
                            !current.tabs[0].isPrivate
                        if (!isStillPristineNtp) {
                            current
                        } else {
                            val restoredTabs = restored.tabs.map { saved ->
                                val id = "tab_${tabIdCounter.incrementAndGet()}"
                                tabPrivateById[id] = false
                                tabUrlById[id] = saved.url
                                tabTitleById[id] = saved.title
                                BrowserTabState(
                                    tabId = id,
                                    url = saved.url,
                                    title = saved.title,
                                    isDesktopMode = saved.isDesktopMode ||
                                        PerSiteBrowserPolicy.isDesktopModeEnabledForSite(saved.url, desktopDomains),
                                    isNewTabPage = false,
                                    isPrivate = false
                                )
                            }
                            val targetActive = restoredTabs[restored.activeIndex.coerceIn(0, restoredTabs.lastIndex)]
                            activeTabIdRef.set(targetActive.tabId)
                            current.copy(
                                tabs = restoredTabs,
                                activeTabId = targetActive.tabId
                            )
                        }
                    }
                }
            } finally {
                sessionRestoreCompleted.set(true)
            }
        }

        // Persist normal open tabs (max 20) to DataStore with light debounce; Private tabs excluded
        viewModelScope.launch {
            _uiState
                .map { state -> BrowserSessionCodec.serialize(state.tabs, state.activeTabId) }
                .distinctUntilChanged()
                .debounce(SESSION_SAVE_DEBOUNCE_MS)
                .collect { serialized ->
                    if (sessionRestoreCompleted.get()) {
                        app.settingsRepository.saveBrowserSessionJson(serialized)
                    }
                }
        }

        viewModelScope.launch {
            app.settingsRepository.settingsFlow
                .map { it.browserSearchEngine to it.customSearchEngineUrl }
                .distinctUntilChanged()
                .collect { pair ->
                    searchEngineRef.set(pair)
                    _uiState.update { current ->
                        current.copy(
                            browserSearchEngine = pair.first,
                            customSearchEngineUrl = pair.second
                        )
                    }
                }
        }

        viewModelScope.launch {
            app.settingsRepository.settingsFlow
                .map { it.desktopModeDomains }
                .distinctUntilChanged()
                .collect { domains ->
                    desktopModeDomainsRef.set(domains)
                    _uiState.update { current -> current.copy(desktopModeDomains = domains) }
                }
        }

        viewModelScope.launch {
            app.settingsRepository.settingsFlow
                .map { it.jsDisabledDomains }
                .distinctUntilChanged()
                .collect { domains ->
                    jsDisabledDomainsRef.set(domains)
                    _uiState.update { current -> current.copy(jsDisabledDomains = domains) }
                }
        }

        viewModelScope.launch {
            app.settingsRepository.settingsFlow
                .map { Triple(it.searchSuggestionsEnabled, it.browserToolbarAtBottom, it.browserTextZoomPercent) }
                .distinctUntilChanged()
                .collect { (suggestionsEnabled, toolbarAtBottom, textZoomPercent) ->
                    _uiState.update { current ->
                        current.copy(
                            searchSuggestionsEnabled = suggestionsEnabled,
                            browserToolbarAtBottom = toolbarAtBottom,
                            browserTextZoomPercent = textZoomPercent,
                            liveSearchSuggestions = if (suggestionsEnabled) {
                                current.liveSearchSuggestions
                            } else {
                                emptyList()
                            }
                        )
                    }
                }
        }

        viewModelScope.launch {
            _uiState
                .map { state ->
                    state.activeTabId to state.tabs.map { tab ->
                        Triple(tab.tabId, if (tab.isNewTabPage) "" else tab.url, tab.isPrivate)
                    }
                }
                .distinctUntilChanged()
                .collect {
                    syncServiceWorkerTabRegistry(_uiState.value)
                }
        }

        viewModelScope.launch {
            app.settingsRepository.settingsFlow
                .map { it.adBlockerDefaultEnabled }
                .distinctUntilChanged()
                .drop(1)
                .collect { defaultEnabled ->
                    adBlockerEnabledRef.set(defaultEnabled)
                    _uiState.update { current -> current.copy(isAdBlockerEnabled = defaultEnabled) }
                }
        }

        viewModelScope.launch {
            app.settingsRepository.settingsFlow
                .map { it.adBlockerWhitelistedDomains }
                .distinctUntilChanged()
                .collect { whitelisted ->
                    AdBlocker.updateWhitelistedDomains(whitelisted)
                    _uiState.update { current -> current.copy(whitelistedDomains = whitelisted) }
                }
        }

        viewModelScope.launch {
            app.settingsRepository.settingsFlow
                .map { it.webDarkModeEnabled }
                .distinctUntilChanged()
                .collect { darkWeb ->
                    _uiState.update { current -> current.copy(isWebDarkModeEnabled = darkWeb) }
                }
        }

        viewModelScope.launch {
            browserDao.observeBookmarks().collect { bookmarks ->
                _uiState.update { current -> current.copy(bookmarks = bookmarks) }
            }
        }

        viewModelScope.launch {
            historySearchQueryFlow
                .flatMapLatest { rawQuery ->
                    val clean = rawQuery.trim()
                    if (clean.isEmpty()) {
                        browserDao.observeHistory(limit = 250)
                    } else {
                        browserDao.searchHistory(query = clean, limit = 120)
                    }
                }
                .collect { history ->
                    _uiState.update { current -> current.copy(history = history) }
                }
        }
    }

    fun isAdBlockerEnabledSnapshot(): Boolean = adBlockerEnabledRef.get()

    fun isAdBlockerEffectiveForTab(tabId: String, pageUrlOverride: String? = null): Boolean {
        if (!adBlockerEnabledRef.get()) return false
        val targetUrl = pageUrlOverride?.takeIf { it.isNotBlank() } ?: tabUrlById[tabId]
        return !AdBlocker.isDomainWhitelisted(targetUrl)
    }

    fun pageUrlSnapshot(tabId: String): String = tabUrlById[tabId].orEmpty()

    fun blockedAdsCountSnapshot(tabId: String): Int =
        _uiState.value.tabs.firstOrNull { it.tabId == tabId }?.blockedAdsCount ?: 0

    fun currentPageUrlSnapshot(): String = tabUrlById[activeTabIdRef.get()].orEmpty()

    // =========================================================================
    // Multi-Tab Lifecycle & Navigation
    // =========================================================================

    fun createNewTab(
        initialUrl: String? = null,
        switchToTab: Boolean = true,
        bypassAdBlockOnce: Boolean = false,
        isPrivate: Boolean = false
    ): String {
        val cleanUrl = initialUrl?.trim()?.takeIf { it.isNotEmpty() }
        val currentState = _uiState.value

        if (currentState.tabs.size >= MAX_TABS) {
            val activeId = currentState.activeTabId
            if (cleanUrl != null) {
                navigateTab(activeId, cleanUrl, bypassAdBlockOnce = bypassAdBlockOnce)
                showSnackbar(app.getString(R.string.browser_max_tabs_opened_active, MAX_TABS))
            } else {
                showSnackbar(app.getString(R.string.browser_max_tabs_reached, MAX_TABS))
            }
            return activeId
        }

        val newTabId = "tab_${tabIdCounter.incrementAndGet()}"
        tabPrivateById[newTabId] = isPrivate
        val newTab = if (cleanUrl != null) {
            tabUrlById[newTabId] = cleanUrl
            BrowserTabState(
                tabId = newTabId,
                url = cleanUrl,
                title = AdBlocker.extractHost(cleanUrl) ?: cleanUrl,
                progress = 0.1f,
                isLoading = true,
                isDesktopMode = PerSiteBrowserPolicy.isDesktopModeEnabledForSite(
                    cleanUrl,
                    desktopModeDomainsRef.get()
                ),
                isNewTabPage = false,
                isPrivate = isPrivate
            )
        } else {
            BrowserTabState(
                tabId = newTabId,
                isNewTabPage = true,
                isPrivate = isPrivate
            )
        }

        if (switchToTab) {
            activeTabIdRef.set(newTabId)
        }

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs + newTab,
                activeTabId = if (switchToTab) newTabId else current.activeTabId,
                isTabSwitcherVisible = false,
                isGridMenuVisible = false,
                pendingLoadCommand = if (cleanUrl != null) {
                    PendingTabLoadCommand(
                        tabId = newTabId,
                        url = cleanUrl,
                        bypassAdBlockOnce = bypassAdBlockOnce
                    )
                } else {
                    current.pendingLoadCommand
                }
            )
        }

        if (cleanUrl != null) {
            userInitiatedNavigationByTab[newTabId] = true
            failedNavigationUrlByTab.remove(newTabId)
            tabStoppedByUserOrError.remove(newTabId)
            startLoadWatchdog(newTabId, cleanUrl)
        }

        if (!switchToTab && cleanUrl != null) {
            showSnackbar(app.getString(R.string.browser_opened_bg_tab))
        }

        AppLog.d(DEBUG_TAG, "Tab baru dibuat: $newTabId (private=$isPrivate, total=${currentState.tabs.size + 1})")
        return newTabId
    }

    fun selectTab(tabId: String) {
        val exists = _uiState.value.tabs.any { it.tabId == tabId }
        if (!exists) return
        activeTabIdRef.set(tabId)
        _uiState.update { current ->
            current.copy(
                activeTabId = tabId,
                isTabSwitcherVisible = false,
                isGridMenuVisible = false,
                isSiteShieldVisible = false
            )
        }
    }

    /**
     * Switches to the previous ([direction] < 0) or next ([direction] > 0) tab within the same
     * privacy segment (Normal <-> Normal, Private <-> Private).
     */
    fun switchToNeighborTab(direction: Int): Boolean {
        val current = _uiState.value
        val targetTabId = BrowserTabSwipeHelper.findNeighborTabId(
            tabs = current.tabs,
            activeTabId = current.activeTabId,
            direction = direction
        ) ?: return false
        selectTab(targetTabId)
        return true
    }

    /**
     * Debounced live search suggestion fetcher for the focused Omnibox.
     * Enforces strict privacy guardrails: immediately clears and skips network fetch in Private
     * tabs, when disabled in settings, for URL/domain-like input, or for STARTPAGE/CUSTOM engines.
     */
    fun updateOmniboxQuery(query: String, isPrivate: Boolean) {
        liveSuggestionsJob?.cancel()
        liveSuggestionsJob = null
        lastOmniboxQuery = query
        lastOmniboxIsPrivate = isPrivate

        val state = _uiState.value
        val (engine, _) = searchEngineRef.get()
        if (!OmniboxSuggestionEngine.shouldFetchLiveSuggestions(
                query = query,
                engine = engine,
                isPrivate = isPrivate,
                searchSuggestionsEnabled = state.searchSuggestionsEnabled
            )
        ) {
            if (state.liveSearchSuggestions.isNotEmpty()) {
                _uiState.update { it.copy(liveSearchSuggestions = emptyList()) }
            }
            return
        }

        val capturedQuery = query.trim()
        liveSuggestionsJob = viewModelScope.launch {
            delay(OmniboxSuggestionEngine.LIVE_SUGGESTION_DEBOUNCE_MS)
            val fetched = OmniboxSuggestionEngine.fetchLiveSuggestions(
                query = capturedQuery,
                engine = engine,
                isPrivate = isPrivate,
                searchSuggestionsEnabled = _uiState.value.searchSuggestionsEnabled,
                clientProvider = app.okHttpClientProvider::resolveClient
            )
            _uiState.update { it.copy(liveSearchSuggestions = fetched) }
        }
    }

    fun selectSearchEngine(engine: BrowserSearchEngine) {
        val currentCustomUrl = searchEngineRef.get().second
        if (
            engine == BrowserSearchEngine.CUSTOM &&
            !BrowserSearchEngine.isValidCustomUrl(currentCustomUrl)
        ) {
            return
        }
        searchEngineRef.set(engine to currentCustomUrl)
        _uiState.update { current ->
            current.copy(
                browserSearchEngine = engine,
                customSearchEngineUrl = currentCustomUrl
            )
        }
        viewModelScope.launch {
            app.settingsRepository.setBrowserSearchEngine(engine, currentCustomUrl)
        }
        if (lastOmniboxQuery.isNotBlank()) {
            updateOmniboxQuery(lastOmniboxQuery, lastOmniboxIsPrivate)
        }
    }

    fun clearLiveSuggestions() {
        liveSuggestionsJob?.cancel()
        liveSuggestionsJob = null
        lastOmniboxQuery = ""
        if (_uiState.value.liveSearchSuggestions.isNotEmpty()) {
            _uiState.update { it.copy(liveSearchSuggestions = emptyList()) }
        }
    }

    fun increaseTextZoom() {
        setTextZoomPercent(BrowserTextZoomHelper.stepUp(_uiState.value.browserTextZoomPercent))
    }

    fun decreaseTextZoom() {
        setTextZoomPercent(BrowserTextZoomHelper.stepDown(_uiState.value.browserTextZoomPercent))
    }

    fun resetTextZoom() {
        setTextZoomPercent(BrowserTextZoomHelper.reset())
    }

    fun setTextZoomPercent(percent: Int) {
        val clamped = BrowserTextZoomHelper.clamp(percent)
        if (_uiState.value.browserTextZoomPercent == clamped) return
        _uiState.update { it.copy(browserTextZoomPercent = clamped) }
        viewModelScope.launch {
            app.settingsRepository.setBrowserTextZoomPercent(clamped)
        }
    }

    fun clearBrowsingData(
        options: ClearBrowsingDataOptions,
        activeWebViews: List<android.webkit.WebView> = emptyList()
    ) {
        if (!options.hasAnySelection) return
        viewModelScope.launch {
            BrowserDataCleaner.clear(
                context = app,
                browserDao = browserDao,
                settingsRepository = app.settingsRepository,
                options = options,
                activeWebViews = activeWebViews
            )
            if (options.clearPerSiteSettings) {
                desktopModeDomainsRef.set(emptySet())
                jsDisabledDomainsRef.set(emptySet())
                _uiState.update {
                    it.copy(
                        desktopModeDomains = emptySet(),
                        jsDisabledDomains = emptySet()
                    )
                }
            }
            showSnackbar(app.getString(R.string.clear_browsing_data_done))
        }
    }

    /**
     * Reorders tabs within the same privacy segment (Normal with Normal, Private with Private).
     * Active tab ID, WebView instances, and preview cache entries stay strictly keyed by `tabId`.
     */
    fun reorderTab(fromTabId: String, toTabId: String) {
        if (fromTabId == toTabId) return
        _uiState.update { current ->
            val reordered = reorderTabsById(
                tabs = current.tabs,
                fromId = fromTabId,
                toId = toTabId
            )
            if (reordered === current.tabs) {
                current
            } else {
                current.copy(tabs = reordered)
            }
        }
    }

    fun closeTab(tabId: String) {
        tabUrlById.remove(tabId)
        tabTitleById.remove(tabId)
        tabPrivateById.remove(tabId)
        tabPreviewCache.remove(tabId)
        suppressedHistoryUrlByTab.remove(tabId)
        adBlockNoticeDebouncer.clearTab(tabId)
        cancelPendingHistorySave(tabId)
        cancelActiveProbesForTab(tabId)
        clearTabNavigationTracking(tabId)

        var shouldNotifyPrivateCleanup = false
        var pushedUndoSnapshot = false

        _uiState.update { current ->
            val index = current.tabs.indexOfFirst { it.tabId == tabId }
            if (index == -1) return@update current

            val closingTab = current.tabs[index]
            pushedUndoSnapshot = undoCloseTabStack.pushIfEligible(
                url = closingTab.url,
                title = closingTab.title,
                isDesktopMode = closingTab.isDesktopMode,
                isPrivate = closingTab.isPrivate,
                isNewTabPage = closingTab.isNewTabPage,
                previousIndex = index
            )

            val hadPrivateTabs = current.tabs.any { it.isPrivate }
            val remaining = current.tabs.filterNot { it.tabId == tabId }
            val hasPrivateAfter = remaining.any { it.isPrivate }
            if (hadPrivateTabs && !hasPrivateAfter) {
                shouldNotifyPrivateCleanup = true
            }

            if (remaining.isEmpty()) {
                val freshTabId = "tab_${tabIdCounter.incrementAndGet()}"
                tabPrivateById[freshTabId] = false
                activeTabIdRef.set(freshTabId)
                current.copy(
                    tabs = listOf(BrowserTabState(tabId = freshTabId, isNewTabPage = true, isPrivate = false)),
                    activeTabId = freshTabId,
                    isTabSwitcherVisible = false,
                    canUndoCloseTab = !undoCloseTabStack.isEmpty(),
                    privateSessionCleanupVersion = if (shouldNotifyPrivateCleanup) {
                        current.privateSessionCleanupVersion + 1
                    } else {
                        current.privateSessionCleanupVersion
                    }
                )
            } else {
                val nextActiveId = if (current.activeTabId == tabId) {
                    remaining[(index - 1).coerceAtLeast(0)].tabId
                } else {
                    current.activeTabId
                }
                activeTabIdRef.set(nextActiveId)
                current.copy(
                    tabs = remaining,
                    activeTabId = nextActiveId,
                    canUndoCloseTab = !undoCloseTabStack.isEmpty(),
                    privateSessionCleanupVersion = if (shouldNotifyPrivateCleanup) {
                        current.privateSessionCleanupVersion + 1
                    } else {
                        current.privateSessionCleanupVersion
                    }
                )
            }
        }

        if (shouldNotifyPrivateCleanup) {
            tabPreviewCache.clearPrivateTabs()
            showSnackbar(app.getString(R.string.browser_private_session_cleared))
        } else if (pushedUndoSnapshot) {
            showSnackbar(
                message = app.getString(R.string.browser_tab_closed_undo_msg),
                actionLabel = app.getString(R.string.browser_action_undo),
                isUndoCloseTabAction = true
            )
        }
    }

    fun closeAllTabs(onlyPrivate: Boolean? = null) {
        var shouldNotifyPrivateCleanup = false
        var pushedUndoCount = 0

        _uiState.update { current ->
            val hadPrivateTabs = current.tabs.any { it.isPrivate }
            val toCloseIndexed = current.tabs.withIndex().filter { (_, tab) ->
                when (onlyPrivate) {
                    null -> true
                    true -> tab.isPrivate
                    false -> !tab.isPrivate
                }
            }
            if (toCloseIndexed.isEmpty()) return@update current
            val toClose = toCloseIndexed.map { it.value }

            if (onlyPrivate != true) {
                for ((origIdx, tab) in toCloseIndexed) {
                    if (undoCloseTabStack.pushIfEligible(
                            url = tab.url,
                            title = tab.title,
                            isDesktopMode = tab.isDesktopMode,
                            isPrivate = tab.isPrivate,
                            isNewTabPage = tab.isNewTabPage,
                            previousIndex = origIdx
                        )
                    ) {
                        pushedUndoCount++
                    }
                }
            }

            toClose.forEach { tab ->
                cancelActiveProbesForTab(tab.tabId)
                cancelPendingHistorySave(tab.tabId)
                clearTabNavigationTracking(tab.tabId)
                suppressedHistoryUrlByTab.remove(tab.tabId)
                adBlockNoticeDebouncer.clearTab(tab.tabId)
                tabUrlById.remove(tab.tabId)
                tabTitleById.remove(tab.tabId)
                tabPrivateById.remove(tab.tabId)
                tabPreviewCache.remove(tab.tabId)
            }
            if (onlyPrivate == null) {
                variantMetaByTabId.clear()
                tabPreviewCache.clearAll()
            } else if (onlyPrivate) {
                tabPreviewCache.clearPrivateTabs()
            }

            val remaining = current.tabs.filterNot { tab -> toClose.any { it.tabId == tab.tabId } }
            val hasPrivateAfter = remaining.any { it.isPrivate }
            if (hadPrivateTabs && !hasPrivateAfter) {
                shouldNotifyPrivateCleanup = true
            }

            if (remaining.isEmpty()) {
                val freshTabId = "tab_${tabIdCounter.incrementAndGet()}"
                tabPrivateById[freshTabId] = false
                activeTabIdRef.set(freshTabId)
                current.copy(
                    tabs = listOf(BrowserTabState(tabId = freshTabId, isNewTabPage = true, isPrivate = false)),
                    activeTabId = freshTabId,
                    isTabSwitcherVisible = false,
                    isDetectedSheetVisible = false,
                    canUndoCloseTab = !undoCloseTabStack.isEmpty(),
                    privateSessionCleanupVersion = if (shouldNotifyPrivateCleanup) {
                        current.privateSessionCleanupVersion + 1
                    } else {
                        current.privateSessionCleanupVersion
                    }
                )
            } else {
                val nextActiveId = if (remaining.any { it.tabId == current.activeTabId }) {
                    current.activeTabId
                } else {
                    remaining.first().tabId
                }
                activeTabIdRef.set(nextActiveId)
                current.copy(
                    tabs = remaining,
                    activeTabId = nextActiveId,
                    isTabSwitcherVisible = false,
                    canUndoCloseTab = !undoCloseTabStack.isEmpty(),
                    privateSessionCleanupVersion = if (shouldNotifyPrivateCleanup) {
                        current.privateSessionCleanupVersion + 1
                    } else {
                        current.privateSessionCleanupVersion
                    }
                )
            }
        }

        if (shouldNotifyPrivateCleanup) {
            tabPreviewCache.clearPrivateTabs()
            showSnackbar(app.getString(R.string.browser_private_session_cleared))
        } else if (pushedUndoCount > 0) {
            showSnackbar(
                message = app.getString(R.string.browser_tab_closed_undo_msg),
                actionLabel = app.getString(R.string.browser_action_undo),
                isUndoCloseTabAction = true
            )
        }
    }

    fun reopenLastClosedTab(): Boolean {
        val snapshot = undoCloseTabStack.popLast() ?: return false
        val currentState = _uiState.value

        if (currentState.tabs.size >= MAX_TABS) {
            navigateTab(currentState.activeTabId, snapshot.url)
            _uiState.update { it.copy(canUndoCloseTab = !undoCloseTabStack.isEmpty()) }
            showSnackbar(app.getString(R.string.browser_max_tabs_opened_active, MAX_TABS))
            return true
        }

        val newTabId = "tab_${tabIdCounter.incrementAndGet()}"
        tabPrivateById[newTabId] = false
        tabUrlById[newTabId] = snapshot.url
        tabTitleById[newTabId] = snapshot.title
        activeTabIdRef.set(newTabId)

        val effectiveDesktop = snapshot.isDesktopMode ||
            PerSiteBrowserPolicy.isDesktopModeEnabledForSite(snapshot.url, desktopModeDomainsRef.get())

        val restoredTab = BrowserTabState(
            tabId = newTabId,
            url = snapshot.url,
            title = snapshot.title,
            progress = 0.1f,
            isLoading = true,
            isDesktopMode = effectiveDesktop,
            isNewTabPage = false,
            isPrivate = false
        )

        _uiState.update { current ->
            val isSingleEmptyNormalNtp = current.tabs.size == 1 &&
                current.tabs[0].isNewTabPage &&
                !current.tabs[0].isPrivate
            val updatedTabs = if (isSingleEmptyNormalNtp) {
                listOf(restoredTab)
            } else {
                current.tabs.toMutableList().apply {
                    val insertIdx = snapshot.previousIndex.coerceIn(0, size)
                    add(insertIdx, restoredTab)
                }
            }
            current.copy(
                tabs = updatedTabs,
                activeTabId = newTabId,
                isTabSwitcherVisible = false,
                isGridMenuVisible = false,
                canUndoCloseTab = !undoCloseTabStack.isEmpty(),
                pendingLoadCommand = PendingTabLoadCommand(
                    tabId = newTabId,
                    url = snapshot.url
                )
            )
        }

        userInitiatedNavigationByTab[newTabId] = true
        failedNavigationUrlByTab.remove(newTabId)
        tabStoppedByUserOrError.remove(newTabId)
        startLoadWatchdog(newTabId, snapshot.url)
        return true
    }

    fun goHomeActiveTab() {
        returnToNewTab()
    }

    fun returnToNewTab() {
        val activeId = _uiState.value.activeTabId
        tabUrlById.remove(activeId)
        tabTitleById.remove(activeId)
        tabPreviewCache.remove(activeId)
        suppressedHistoryUrlByTab.remove(activeId)
        cancelPendingHistorySave(activeId)
        cancelActiveProbesForTab(activeId)
        clearTabNavigationTracking(activeId)
        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == activeId) {
                        tab.copy(
                            url = "",
                            title = app.getString(R.string.browser_new_tab_title),
                            progress = 0f,
                            isLoading = false,
                            canGoBack = false,
                            canGoForward = false,
                            detectedLinks = emptyList(),
                            isNewTabPage = true,
                            isRendererCrashed = false,
                            pageError = null
                        )
                    } else {
                        tab
                    }
                },
                isSiteShieldVisible = false,
                isGridMenuVisible = false
            )
        }
    }

    fun navigateActiveTab(rawInput: String, bypassAdBlockOnce: Boolean = false) {
        val (engine, customUrl) = searchEngineRef.get()
        val targetUrl = resolveAddressInput(rawInput, engine, customUrl)
        navigateTab(_uiState.value.activeTabId, targetUrl, bypassAdBlockOnce = bypassAdBlockOnce)
    }

    fun navigateTab(tabId: String, url: String, bypassAdBlockOnce: Boolean = false) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return

        suppressedHistoryUrlByTab.remove(tabId)
        cancelPendingHistorySave(tabId)
        failedNavigationUrlByTab.remove(tabId)
        tabStoppedByUserOrError.remove(tabId)
        userInitiatedNavigationByTab[tabId] = true
        val previousUrl = tabUrlById[tabId]
        val shouldClearDetected = shouldResetDetectedLinks(previousUrl, cleanUrl)
        tabUrlById[tabId] = cleanUrl
        if (shouldClearDetected) {
            tabTitleById.remove(tabId)
            cancelActiveProbesForTab(tabId)
        }

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        val syncedDesktop = resolveDesktopModeForNavigation(
                            previousUrl = previousUrl,
                            nextUrl = cleanUrl,
                            currentDesktopMode = tab.isDesktopMode
                        )
                        tab.copy(
                            url = cleanUrl,
                            title = AdBlocker.extractHost(cleanUrl) ?: cleanUrl,
                            isDesktopMode = syncedDesktop,
                            isNewTabPage = false,
                            isLoading = true,
                            progress = 0.1f,
                            isRendererCrashed = false,
                            pageError = null,
                            detectedLinks = if (shouldClearDetected) emptyList() else tab.detectedLinks
                        )
                    } else {
                        tab
                    }
                },
                bookmarkHistorySheetTab = null,
                isTabSwitcherVisible = false,
                isGridMenuVisible = false,
                isSiteShieldVisible = false,
                pendingLoadCommand = PendingTabLoadCommand(
                    tabId = tabId,
                    url = cleanUrl,
                    bypassAdBlockOnce = bypassAdBlockOnce
                )
            )
        }

        startLoadWatchdog(tabId, cleanUrl)
    }

    fun consumePendingLoadCommand(commandId: Long) {
        _uiState.update { current ->
            if (current.pendingLoadCommand?.commandId == commandId) {
                current.copy(pendingLoadCommand = null)
            } else {
                current
            }
        }
    }

    fun toggleDesktopModeForActiveTab() {
        val activeId = _uiState.value.activeTabId
        var nextDesktopState = false
        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == activeId) {
                        nextDesktopState = !tab.isDesktopMode
                        tab.copy(isDesktopMode = nextDesktopState)
                    } else {
                        tab
                    }
                }
            )
        }
        showSnackbar(
            if (nextDesktopState) {
                app.getString(R.string.browser_desktop_on)
            } else {
                app.getString(R.string.browser_desktop_off)
            }
        )
    }

    fun toggleAdBlocker() {
        val nextEnabled = !adBlockerEnabledRef.get()
        adBlockerEnabledRef.set(nextEnabled)
        _uiState.update { current ->
            current.copy(isAdBlockerEnabled = nextEnabled)
        }
        if (nextEnabled) {
            app.adBlockFilterRepository.triggerBackgroundSyncIfNeeded(
                scope = app.appScope,
                adBlockEnabled = true
            )
        }
        showSnackbar(
            if (nextEnabled) {
                app.getString(R.string.browser_adblock_enabled)
            } else {
                app.getString(R.string.browser_adblock_disabled)
            }
        )
    }

    fun toggleCurrentSiteWhitelist(onToggled: () -> Unit = {}) {
        val host = _uiState.value.currentHostDomain
        if (host.isNullOrBlank()) {
            showSnackbar(app.getString(R.string.browser_whitelist_need_page))
            return
        }
        viewModelScope.launch {
            val nowWhitelisted = app.settingsRepository.toggleAdBlockerWhitelistDomain(host)
            val updatedSet = if (nowWhitelisted) {
                _uiState.value.whitelistedDomains + host
            } else {
                _uiState.value.whitelistedDomains - host
            }
            AdBlocker.updateWhitelistedDomains(updatedSet)
            _uiState.update { it.copy(whitelistedDomains = updatedSet) }
            showSnackbar(
                if (nowWhitelisted) {
                    app.getString(R.string.browser_whitelist_added, host)
                } else {
                    app.getString(R.string.browser_whitelist_removed, host)
                }
            )
            onToggled()
        }
    }

    fun isJavaScriptEnabledForUrl(url: String?): Boolean {
        return PerSiteBrowserPolicy.isJavaScriptEnabledForSite(url, jsDisabledDomainsRef.get())
    }

    private fun resolveDesktopModeForNavigation(
        previousUrl: String?,
        nextUrl: String,
        currentDesktopMode: Boolean
    ): Boolean {
        val domains = desktopModeDomainsRef.get()
        val nextHost = PerSiteBrowserPolicy.normalizeDomain(nextUrl) ?: return currentDesktopMode
        val prevHost = PerSiteBrowserPolicy.normalizeDomain(previousUrl)
        if (nextHost == prevHost) return currentDesktopMode
        if (PerSiteBrowserPolicy.isDesktopModeEnabledForSite(nextHost, domains)) return true
        if (prevHost != null && PerSiteBrowserPolicy.isDesktopModeEnabledForSite(prevHost, domains)) {
            return false
        }
        return currentDesktopMode
    }

    fun setCurrentSiteDesktopMode(enabled: Boolean, onUpdated: () -> Unit = {}) {
        val host = _uiState.value.currentHostDomain
        if (host.isNullOrBlank()) {
            showSnackbar(app.getString(R.string.browser_whitelist_need_page))
            return
        }
        val activeId = _uiState.value.activeTabId
        viewModelScope.launch {
            app.settingsRepository.setDesktopModeDomain(host, enabled)
            val updatedSet = if (enabled) {
                desktopModeDomainsRef.get() + host
            } else {
                desktopModeDomainsRef.get() - host
            }
            desktopModeDomainsRef.set(updatedSet)
            _uiState.update { current ->
                current.copy(
                    desktopModeDomains = updatedSet,
                    tabs = current.tabs.map { tab ->
                        if (tab.tabId == activeId) tab.copy(isDesktopMode = enabled) else tab
                    }
                )
            }
            showSnackbar(
                if (enabled) {
                    app.getString(R.string.browser_site_desktop_enabled_msg, host)
                } else {
                    app.getString(R.string.browser_site_desktop_disabled_msg, host)
                }
            )
            onUpdated()
        }
    }

    fun setCurrentSiteJavaScriptEnabled(enabled: Boolean, onUpdated: () -> Unit = {}) {
        val host = _uiState.value.currentHostDomain
        if (host.isNullOrBlank()) {
            showSnackbar(app.getString(R.string.browser_whitelist_need_page))
            return
        }
        viewModelScope.launch {
            app.settingsRepository.setJsDisabledDomain(host, disabled = !enabled)
            val updatedSet = if (!enabled) {
                jsDisabledDomainsRef.get() + host
            } else {
                jsDisabledDomainsRef.get() - host
            }
            jsDisabledDomainsRef.set(updatedSet)
            _uiState.update { it.copy(jsDisabledDomains = updatedSet) }
            showSnackbar(
                if (enabled) {
                    app.getString(R.string.browser_site_js_enabled_msg, host)
                } else {
                    app.getString(R.string.browser_site_js_disabled_msg, host)
                }
            )
            onUpdated()
        }
    }

    fun toggleWebDarkMode() {
        val next = !_uiState.value.isWebDarkModeEnabled
        _uiState.update { it.copy(isWebDarkModeEnabled = next) }
        viewModelScope.launch {
            app.settingsRepository.setWebDarkModeEnabled(next)
        }
        showSnackbar(
            if (next) {
                app.getString(R.string.browser_web_dark_on)
            } else {
                app.getString(R.string.browser_web_dark_off)
            }
        )
    }

    fun setFullscreenVideo(active: Boolean) {
        _uiState.update { current ->
            if (current.isFullscreenVideo == active) current else current.copy(isFullscreenVideo = active)
        }
    }

    fun openGridMenu() {
        _uiState.update { current -> current.copy(isGridMenuVisible = true) }
    }

    fun closeGridMenu() {
        _uiState.update { current -> current.copy(isGridMenuVisible = false) }
    }

    fun openSiteShield() {
        _uiState.update { current -> current.copy(isSiteShieldVisible = true) }
    }

    fun closeSiteShield() {
        _uiState.update { current -> current.copy(isSiteShieldVisible = false) }
    }

    // =========================================================================
    // WebView Callbacks (Scoped Per Tab)
    // =========================================================================

    fun markGesturelessRedirect(tabId: String, url: String) {
        val normalized = BrowserUiState.normalizeUrlKey(url)
        if (normalized.isNotEmpty()) {
            suppressedHistoryUrlByTab[tabId] = normalized
            cancelPendingHistorySave(tabId)
        }
    }

    fun onExplicitUserNavigation(tabId: String) {
        suppressedHistoryUrlByTab.remove(tabId)
    }

    fun isUserInitiatedNavigationPending(tabId: String): Boolean =
        userInitiatedNavigationByTab[tabId] == true

    fun isTabLoadingSnapshot(tabId: String): Boolean =
        _uiState.value.tabs.firstOrNull { it.tabId == tabId }?.isLoading == true

    fun onTabRenderProcessGone(tabId: String) {
        tabPreviewCache.remove(tabId)
        cancelPendingHistorySave(tabId)
        cancelActiveProbesForTab(tabId)
        cancelLoadWatchdog(tabId)
        userInitiatedNavigationByTab.remove(tabId)
        failedNavigationUrlByTab.remove(tabId)
        tabStoppedByUserOrError[tabId] = true
        var wasActiveTab = false
        _uiState.update { current ->
            var changed = false
            val updatedTabs = current.tabs.map { tab ->
                if (tab.tabId == tabId) {
                    changed = true
                    wasActiveTab = current.activeTabId == tabId
                    tab.copy(
                        isLoading = false,
                        progress = 0f,
                        isRendererCrashed = true,
                        pageError = null
                    )
                } else {
                    tab
                }
            }
            if (changed) current.copy(tabs = updatedTabs) else current
        }
        if (wasActiveTab) {
            showSnackbar(
                message = app.getString(R.string.browser_renderer_crashed_snackbar),
                throttleDuplicates = true
            )
        }
    }

    fun recoverCrashedTab(tabId: String) {
        val target = _uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return
        val reloadUrl = target.url.trim()
        if (reloadUrl.isEmpty() || target.isNewTabPage) {
            _uiState.update { current ->
                current.copy(
                    tabs = current.tabs.map { tab ->
                        if (tab.tabId == tabId) {
                            tab.copy(isRendererCrashed = false, pageError = null)
                        } else {
                            tab
                        }
                    }
                )
            }
            return
        }
        failedNavigationUrlByTab.remove(tabId)
        tabStoppedByUserOrError.remove(tabId)
        userInitiatedNavigationByTab[tabId] = true
        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        tab.copy(
                            isRendererCrashed = false,
                            pageError = null,
                            isLoading = true,
                            progress = 0.1f
                        )
                    } else {
                        tab
                    }
                },
                pendingLoadCommand = PendingTabLoadCommand(
                    tabId = tabId,
                    url = reloadUrl
                )
            )
        }
        startLoadWatchdog(tabId, reloadUrl)
    }

    fun onStopLoading(tabId: String) {
        cancelLoadWatchdog(tabId)
        userInitiatedNavigationByTab.remove(tabId)
        tabStoppedByUserOrError[tabId] = true
        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        tab.copy(
                            isLoading = false,
                            progress = 0f
                        )
                    } else {
                        tab
                    }
                }
            )
        }
    }

    fun onReloadStarted(tabId: String) {
        val target = _uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return
        if (target.isNewTabPage) return
        val reloadUrl = target.url.trim()
        failedNavigationUrlByTab.remove(tabId)
        tabStoppedByUserOrError.remove(tabId)
        userInitiatedNavigationByTab[tabId] = true
        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        tab.copy(
                            pageError = null,
                            isLoading = true,
                            progress = 0.1f
                        )
                    } else {
                        tab
                    }
                }
            )
        }
        if (reloadUrl.isNotEmpty()) {
            startLoadWatchdog(tabId, reloadUrl)
        }
    }

    fun retryTabError(tabId: String, bypassAdBlockOnce: Boolean = false) {
        val target = _uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return
        val retryUrl = target.pageError?.url?.trim()?.takeIf { it.isNotEmpty() }
            ?: target.url.trim()
        if (retryUrl.isEmpty() || target.isNewTabPage) {
            _uiState.update { current ->
                current.copy(
                    tabs = current.tabs.map { tab ->
                        if (tab.tabId == tabId) tab.copy(pageError = null) else tab
                    }
                )
            }
            return
        }
        failedNavigationUrlByTab.remove(tabId)
        tabStoppedByUserOrError.remove(tabId)
        userInitiatedNavigationByTab[tabId] = true
        tabUrlById[tabId] = retryUrl
        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        tab.copy(
                            url = retryUrl,
                            isNewTabPage = false,
                            isRendererCrashed = false,
                            pageError = null,
                            isLoading = true,
                            progress = 0.1f
                        )
                    } else {
                        tab
                    }
                },
                pendingLoadCommand = PendingTabLoadCommand(
                    tabId = tabId,
                    url = retryUrl,
                    bypassAdBlockOnce = bypassAdBlockOnce
                )
            )
        }
        startLoadWatchdog(tabId, retryUrl)
    }

    fun clearTabErrorForBackNavigation(tabId: String) {
        cancelLoadWatchdog(tabId)
        failedNavigationUrlByTab.remove(tabId)
        tabStoppedByUserOrError.remove(tabId)
        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId && tab.pageError != null) {
                        tab.copy(pageError = null)
                    } else {
                        tab
                    }
                }
            )
        }
    }

    fun onPageStarted(tabId: String, url: String?, canGoBack: Boolean, canGoForward: Boolean) {
        val nextUrl = url?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (isIgnoredInternalUrl(nextUrl)) return

        // Any new navigation immediately cancels a pending debounced history write for the previous hop
        cancelPendingHistorySave(tabId)
        failedNavigationUrlByTab.remove(tabId)
        tabStoppedByUserOrError.remove(tabId)
        adBlockNoticeDebouncer.onPageLoadStarted(tabId)

        val previousUrl = tabUrlById[tabId]
        val shouldClearDetected = shouldResetDetectedLinks(previousUrl, nextUrl)
        tabUrlById[tabId] = nextUrl

        if (shouldClearDetected) {
            tabTitleById.remove(tabId)
            cancelActiveProbesForTab(tabId)
        }

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        val syncedDesktop = resolveDesktopModeForNavigation(
                            previousUrl = previousUrl,
                            nextUrl = nextUrl,
                            currentDesktopMode = tab.isDesktopMode
                        )
                        tab.copy(
                            url = nextUrl,
                            isDesktopMode = syncedDesktop,
                            isNewTabPage = false,
                            isLoading = true,
                            progress = if (tab.progress <= 0f || tab.progress >= 1f) 0.1f else tab.progress,
                            canGoBack = canGoBack,
                            canGoForward = canGoForward,
                            isRendererCrashed = false,
                            pageError = null,
                            detectedLinks = if (shouldClearDetected) emptyList() else tab.detectedLinks
                        )
                    } else {
                        tab
                    }
                }
            )
        }

        startLoadWatchdog(tabId, nextUrl)
    }

    fun onPageCommitVisible(tabId: String, url: String?) {
        val cleanUrl = url?.trim()
        if (!cleanUrl.isNullOrEmpty() && isIgnoredInternalUrl(cleanUrl)) return

        cancelLoadWatchdog(tabId)

        // Chromium often fires onPageCommitVisible for its built-in error page immediately after
        // onReceivedError/onReceivedSslError/BLOCKED; preserve the tab's error overlay in that case.
        if (failedNavigationUrlByTab.containsKey(tabId)) return

        userInitiatedNavigationByTab.remove(tabId)
        committedNavigationByTab[tabId] = true

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId && tab.pageError != null) {
                        tab.copy(pageError = null)
                    } else {
                        tab
                    }
                }
            )
        }
    }

    fun onPageFinished(
        tabId: String,
        url: String?,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean
    ) {
        cancelLoadWatchdog(tabId)
        userInitiatedNavigationByTab.remove(tabId)

        val rawUrl = url?.trim()
        val isFailedNavigation =
            (!rawUrl.isNullOrEmpty() && isInternalErrorUrl(rawUrl)) ||
                failedNavigationUrlByTab.containsKey(tabId)

        if (isFailedNavigation) {
            _uiState.update { current ->
                current.copy(
                    tabs = current.tabs.map { tab ->
                        if (tab.tabId == tabId) {
                            tab.copy(
                                isLoading = false,
                                progress = 0f,
                                canGoBack = canGoBack,
                                canGoForward = canGoForward
                            )
                        } else {
                            tab
                        }
                    }
                )
            }
            return
        }

        val resolvedUrl = rawUrl?.takeIf { it.isNotEmpty() } ?: tabUrlById[tabId].orEmpty()
        if (resolvedUrl.isBlank() || isIgnoredInternalUrl(resolvedUrl)) {
            _uiState.update { current ->
                current.copy(
                    tabs = current.tabs.map { tab ->
                        if (tab.tabId == tabId && tab.isLoading) {
                            tab.copy(isLoading = false, progress = 0f)
                        } else {
                            tab
                        }
                    }
                )
            }
            return
        }

        tabUrlById[tabId] = resolvedUrl
        committedNavigationByTab[tabId] = true
        tabStoppedByUserOrError.remove(tabId)

        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() && !it.equals("about:blank", ignoreCase = true) }
        if (cleanTitle != null) {
            tabTitleById[tabId] = cleanTitle
        }

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        val effectiveTitle = cleanTitle ?: tab.title
                        val enrichedLinks = if (cleanTitle != null) {
                            tab.detectedLinks.map { media ->
                                if (media.suggestedTitle == null) {
                                    media.copy(
                                        suggestedTitle = MediaSniffer.buildSmartTitleFromPage(cleanTitle, media)
                                    )
                                } else {
                                    media
                                }
                            }
                        } else {
                            tab.detectedLinks
                        }
                        tab.copy(
                            url = resolvedUrl,
                            title = effectiveTitle,
                            isNewTabPage = false,
                            isLoading = false,
                            progress = 1f,
                            canGoBack = canGoBack,
                            canGoForward = canGoForward,
                            pageError = null,
                            detectedLinks = enrichedLinks
                        )
                    } else {
                        tab
                    }
                }
            )
        }

        if (tabPrivateById[tabId] != true) {
            scheduleDebouncedHistoryVisit(
                tabId = tabId,
                url = resolvedUrl,
                title = cleanTitle
            )
        }
    }

    fun onReceivedError(
        tabId: String,
        requestUrl: String?,
        isForMainFrame: Boolean,
        errorCode: Int,
        description: String?,
        canGoBack: Boolean = false,
        canGoForward: Boolean = false
    ) {
        // Never let broken sub-resources (images/trackers/scripts) wipe out a working page.
        if (!isForMainFrame) return

        // Ignore SafeBrowsing unsafe-resource callback if surfaced separately.
        if (errorCode == WebViewClient.ERROR_UNSAFE_RESOURCE) return

        val cleanDetail = description?.trim()?.takeIf { it.isNotEmpty() }

        // ERR_ABORTED can fire when the user taps Stop or a download/redirect cancels a previous load.
        // Always ensure loading clears without flashing a spurious error screen.
        if (cleanDetail?.contains("ERR_ABORTED", ignoreCase = true) == true) {
            cancelLoadWatchdog(tabId)
            userInitiatedNavigationByTab.remove(tabId)
            _uiState.update { current ->
                current.copy(
                    tabs = current.tabs.map { tab ->
                        if (tab.tabId == tabId && tab.isLoading) {
                            tab.copy(isLoading = false, progress = 0f)
                        } else {
                            tab
                        }
                    }
                )
            }
            return
        }

        cancelLoadWatchdog(tabId)
        cancelPendingHistorySave(tabId)
        userInitiatedNavigationByTab.remove(tabId)

        val failingUrl = requestUrl?.trim()?.takeIf { it.isNotEmpty() && !isIgnoredInternalUrl(it) }
            ?: tabUrlById[tabId].orEmpty()
        val errorKind = classifyWebViewErrorKind(errorCode, cleanDetail)
        failedNavigationUrlByTab[tabId] = BrowserUiState.normalizeUrlKey(failingUrl)
        tabStoppedByUserOrError[tabId] = true

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        val effectiveUrl = failingUrl.ifBlank { tab.url }
                        tab.copy(
                            url = effectiveUrl,
                            isNewTabPage = false,
                            isLoading = false,
                            progress = 0f,
                            canGoBack = canGoBack,
                            canGoForward = canGoForward,
                            pageError = BrowserPageError(
                                url = effectiveUrl,
                                kind = errorKind,
                                errorCode = errorCode,
                                detail = cleanDetail
                            )
                        )
                    } else {
                        tab
                    }
                }
            )
        }
    }

    /**
     * Evaluates an SSL error for [tabId] after the caller has already invoked `handler.cancel()`.
     * Returns `true` when the error matches the tab's main frame (so the caller should stop loading),
     * or `false` when it came from a third-party sub-resource and was safely ignored.
     */
    fun onReceivedSslError(
        tabId: String,
        errorUrl: String?,
        primaryError: Int?,
        webViewUrl: String? = null,
        canGoBack: Boolean = false,
        canGoForward: Boolean = false
    ): Boolean {
        val currentTab = _uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return false
        val isMainFrame = isMainFrameSslError(
            errorUrl = errorUrl,
            tabUrl = tabUrlById[tabId] ?: currentTab.url,
            webViewUrl = webViewUrl,
            isTabLoading = currentTab.isLoading,
            hasCommittedPage = committedNavigationByTab[tabId] == true
        )
        if (!isMainFrame) return false

        cancelLoadWatchdog(tabId)
        cancelPendingHistorySave(tabId)
        userInitiatedNavigationByTab.remove(tabId)

        val failingUrl = errorUrl?.trim()?.takeIf { it.isNotEmpty() && !isIgnoredInternalUrl(it) }
            ?: tabUrlById[tabId]?.takeIf { it.isNotBlank() }
            ?: webViewUrl?.trim()?.takeIf { it.isNotEmpty() && !isIgnoredInternalUrl(it) }
            ?: currentTab.url

        failedNavigationUrlByTab[tabId] = BrowserUiState.normalizeUrlKey(failingUrl)
        tabStoppedByUserOrError[tabId] = true

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        val effectiveUrl = failingUrl.ifBlank { tab.url }
                        tab.copy(
                            url = effectiveUrl,
                            isNewTabPage = false,
                            isLoading = false,
                            progress = 0f,
                            canGoBack = canGoBack,
                            canGoForward = canGoForward,
                            pageError = BrowserPageError(
                                url = effectiveUrl,
                                kind = BrowserErrorKind.SSL_INTERCEPTED,
                                errorCode = primaryError,
                                detail = formatSslErrorDetail(primaryError)
                            )
                        )
                    } else {
                        tab
                    }
                }
            )
        }
        return true
    }

    /**
     * Called when `shouldInterceptRequest` explicitly blocks a top-level main-frame request
     * via AdBlock/malware rules. Clears `isLoading` immediately and shows the per-tab BLOCKED card.
     */
    fun onMainFrameBlocked(
        tabId: String,
        blockedUrl: String,
        canGoBack: Boolean? = null,
        canGoForward: Boolean? = null
    ) {
        cancelLoadWatchdog(tabId)
        cancelPendingHistorySave(tabId)
        userInitiatedNavigationByTab.remove(tabId)

        val cleanUrl = blockedUrl.trim()
        failedNavigationUrlByTab[tabId] = BrowserUiState.normalizeUrlKey(cleanUrl)
        tabStoppedByUserOrError[tabId] = true

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        val effectiveUrl = cleanUrl.ifBlank { tab.url }
                        tab.copy(
                            url = effectiveUrl,
                            isNewTabPage = false,
                            isLoading = false,
                            progress = 0f,
                            canGoBack = canGoBack ?: tab.canGoBack,
                            canGoForward = canGoForward ?: tab.canGoForward,
                            pageError = BrowserPageError(
                                url = effectiveUrl,
                                kind = BrowserErrorKind.BLOCKED,
                                errorCode = null,
                                detail = null
                            )
                        )
                    } else {
                        tab
                    }
                }
            )
        }
    }

    /**
     * Called whenever `shouldOverrideUrlLoading` blocks a main-frame redirect/popunder/external URL.
     * Always clears `isLoading` and cancels the watchdog so the toolbar progress bar never sticks.
     * Shows the BLOCKED error card only if the tab has no committed working page to remain on.
     * Returns `true` if a BLOCKED error card was displayed (caller should also call `stopLoading()`).
     */
    fun onMainFrameNavigationBlocked(
        tabId: String,
        blockedUrl: String,
        canGoBack: Boolean = false,
        canGoForward: Boolean = false
    ): Boolean {
        cancelLoadWatchdog(tabId)
        val shouldShowBlockedCard =
            committedNavigationByTab[tabId] != true || userInitiatedNavigationByTab[tabId] == true
        userInitiatedNavigationByTab.remove(tabId)
        tabStoppedByUserOrError[tabId] = true

        val cleanUrl = blockedUrl.trim()
        if (shouldShowBlockedCard) {
            cancelPendingHistorySave(tabId)
            failedNavigationUrlByTab[tabId] = BrowserUiState.normalizeUrlKey(cleanUrl)
        }

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        if (shouldShowBlockedCard) {
                            val effectiveUrl = cleanUrl.ifBlank { tab.url }
                            tab.copy(
                                url = effectiveUrl,
                                isNewTabPage = false,
                                isLoading = false,
                                progress = 0f,
                                canGoBack = canGoBack,
                                canGoForward = canGoForward,
                                pageError = BrowserPageError(
                                    url = effectiveUrl,
                                    kind = BrowserErrorKind.BLOCKED,
                                    errorCode = null,
                                    detail = null
                                )
                            )
                        } else {
                            tab.copy(
                                isLoading = false,
                                progress = if (tab.progress in 0.01f..0.99f) 0f else tab.progress
                            )
                        }
                    } else {
                        tab
                    }
                }
            )
        }
        return shouldShowBlockedCard
    }

    fun onVisitedHistoryUpdated(
        tabId: String,
        url: String?,
        canGoBack: Boolean,
        canGoForward: Boolean
    ) {
        val resolvedUrl = url?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (isIgnoredInternalUrl(resolvedUrl)) return

        val previousUrl = tabUrlById[tabId]
        val shouldClear = shouldResetDetectedLinks(previousUrl, resolvedUrl)
        tabUrlById[tabId] = resolvedUrl

        if (shouldClear) {
            tabTitleById.remove(tabId)
            cancelActiveProbesForTab(tabId)
        }

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId) {
                        tab.copy(
                            url = resolvedUrl,
                            isNewTabPage = false,
                            canGoBack = canGoBack,
                            canGoForward = canGoForward,
                            detectedLinks = if (shouldClear) emptyList() else tab.detectedLinks
                        )
                    } else {
                        tab
                    }
                }
            )
        }
    }

    fun onProgressChanged(tabId: String, progressPercent: Int) {
        val clamped = progressPercent.coerceIn(0, 100)
        if (clamped >= WATCHDOG_CANCEL_PROGRESS_THRESHOLD) {
            cancelLoadWatchdog(tabId)
        }
        val normalized = clamped / 100f
        val isStoppedOrErrored = tabStoppedByUserOrError[tabId] == true
        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId && !tab.isNewTabPage) {
                        if (tab.pageError != null || isStoppedOrErrored) {
                            if (tab.isLoading) {
                                tab.copy(isLoading = false, progress = 0f)
                            } else {
                                tab
                            }
                        } else {
                            tab.copy(
                                progress = normalized,
                                isLoading = clamped in 1..99
                            )
                        }
                    } else {
                        tab
                    }
                }
            )
        }
    }

    fun onTitleReceived(tabId: String, title: String?) {
        val cleanTitle = title?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals("about:blank", ignoreCase = true)
        } ?: return

        tabTitleById[tabId] = cleanTitle

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId && !tab.isNewTabPage) {
                        val enrichedLinks = tab.detectedLinks.map { media ->
                            if (media.suggestedTitle == null) {
                                media.copy(
                                    suggestedTitle = MediaSniffer.buildSmartTitleFromPage(cleanTitle, media)
                                )
                            } else {
                                media
                            }
                        }
                        tab.copy(
                            title = cleanTitle,
                            detectedLinks = enrichedLinks
                        )
                    } else {
                        tab
                    }
                }
            )
        }
    }

    /**
     * Thread-safe: dapat dipanggil dari WebViewClient.shouldInterceptRequest pada IO thread.
     */
    fun onAdBlocked(tabId: String) {
        _uiState.update { current ->
            var changed = false
            val updatedTabs = current.tabs.map { tab ->
                if (tab.tabId == tabId) {
                    changed = true
                    tab.copy(blockedAdsCount = tab.blockedAdsCount + 1)
                } else {
                    tab
                }
            }
            if (changed) current.copy(tabs = updatedTabs) else current
        }
    }

    /**
     * Thread-safe, non-blocking candidate handoff from `WebViewClient.shouldInterceptRequest`.
     * Immediately returns without blocking WebView network threads; queues a bounded 8 KB
     * async probe on [Dispatchers.IO] only for high-signal disguised/extensionless candidates.
     */
    fun enqueueDisguisedMediaProbe(
        tabId: String,
        requestContext: ProbeRequestContext,
        allowUpgradeForBinaryExtension: Boolean = false
    ) {
        val trimmedUrl = requestContext.url.trim()
        if (trimmedUrl.isEmpty()) return

        if (!allowUpgradeForBinaryExtension &&
            disguisedMediaProber.evaluateCandidate(tabId, requestContext) != CandidateDecision.PROBE
        ) {
            return
        }

        val jobKey = probeJobKey(tabId, trimmedUrl)
        if (activeDisguisedProbeJobs[jobKey]?.isActive == true) {
            return
        }

        val enrichedContext = if (requestContext.pageTitle.isNullOrBlank()) {
            requestContext.copy(url = trimmedUrl, pageTitle = tabTitleById[tabId])
        } else {
            requestContext.copy(url = trimmedUrl)
        }

        val job = viewModelScope.launch(Dispatchers.IO) {
            try {
                val detected = disguisedMediaProber.probe(
                    tabId = tabId,
                    context = enrichedContext,
                    bypassCandidateFilter = allowUpgradeForBinaryExtension
                )
                if (detected != null) {
                    onMediaDetected(tabId, detected)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                AppLog.d(DEBUG_TAG, "Disguised media probe skipped/failed for $trimmedUrl: ${e.message}")
            } finally {
                activeDisguisedProbeJobs.remove(jobKey)
            }
        }
        activeDisguisedProbeJobs[jobKey] = job
    }

    /**
     * Thread-safe: dapat dipanggil dari WebViewClient.shouldInterceptRequest pada background thread.
     */
    fun onMediaDetected(tabId: String, item: DetectedMediaItem) {
        // Proactive suppression: ignore child video/audio HLS playlists already owned by a captured master.m3u8
        if (hlsMasterChildTracker.shouldSuppressItem(tabId, item)) {
            activeProbeJobs.remove(probeJobKey(tabId, item.url))?.cancel()
            return
        }
        if (item.detectedType != DetectedMediaType.OTHER) {
            disguisedMediaProber.markKnown(tabId, item)
        }
        val pageTitle = tabTitleById[tabId]
        val smartTitle = item.suggestedTitle ?: MediaSniffer.buildSmartTitleFromPage(pageTitle, item)
        val enrichedItem = applyImmediateHints(
            tabId = tabId,
            item = if (smartTitle != null) item.copy(suggestedTitle = smartTitle) else item
        )
        var shouldProbeNow = false
        var backgroundHlsProbeCandidate: DetectedMediaItem? = null

        _uiState.update { current ->
            var changed = false
            val updatedTabs = current.tabs.map { tab ->
                if (tab.tabId != tabId) {
                    tab
                } else {
                    val existing = tab.detectedLinks.firstOrNull { it.url == enrichedItem.url }
                    if (existing != null) {
                        val shouldUpgradeType =
                            existing.detectedType == DetectedMediaType.OTHER &&
                                enrichedItem.detectedType != DetectedMediaType.OTHER
                        val mergedHeaders = if (enrichedItem.headers.isNotEmpty()) {
                            LinkedHashMap(existing.headers).apply { putAll(enrichedItem.headers) }
                        } else {
                            existing.headers
                        }
                        val hasNewMetadata = shouldUpgradeType ||
                            mergedHeaders != existing.headers ||
                            (enrichedItem.isMasterPlaylist && !existing.isMasterPlaylist) ||
                            (existing.fileSizeBytes == null && enrichedItem.fileSizeBytes != null)
                        if (!hasNewMetadata) {
                            tab
                        } else {
                            changed = true
                            val upgraded = if (shouldUpgradeType) {
                                enrichedItem.copy(
                                    detectedAt = existing.detectedAt,
                                    headers = mergedHeaders,
                                    suggestedTitle = enrichedItem.suggestedTitle
                                        ?: MediaSniffer.buildSmartTitleFromPage(tab.title, enrichedItem)
                                )
                            } else {
                                existing.copy(
                                    headers = mergedHeaders,
                                    referer = enrichedItem.referer ?: existing.referer,
                                    cookie = enrichedItem.cookie ?: existing.cookie,
                                    isMasterPlaylist = existing.isMasterPlaylist || enrichedItem.isMasterPlaylist,
                                    fileSizeBytes = existing.fileSizeBytes ?: enrichedItem.fileSizeBytes
                                )
                            }
                            if (current.activeTabId == tabId && current.isDetectedSheetVisible && !upgraded.metadataLoaded) {
                                shouldProbeNow = true
                            } else if (upgraded.isHls && !upgraded.isSubtitle && !upgraded.metadataLoaded) {
                                backgroundHlsProbeCandidate = upgraded
                            }
                            tab.copy(
                                detectedLinks = MediaSniffer.sortDetectedMediaItems(
                                    tab.detectedLinks.map { if (it.url == existing.url) upgraded else it }
                                )
                            )
                        }
                    } else {
                        changed = true
                        val finalItem = if (enrichedItem.suggestedTitle == null) {
                            val fallbackTitle = MediaSniffer.buildSmartTitleFromPage(tab.title, enrichedItem)
                            if (fallbackTitle != null) enrichedItem.copy(suggestedTitle = fallbackTitle) else enrichedItem
                        } else {
                            enrichedItem
                        }
                        if (current.activeTabId == tabId && current.isDetectedSheetVisible && !finalItem.metadataLoaded) {
                            shouldProbeNow = true
                        } else if (finalItem.isHls && !finalItem.isSubtitle && !finalItem.metadataLoaded) {
                            backgroundHlsProbeCandidate = finalItem
                        }
                        tab.copy(
                            detectedLinks = MediaSniffer.sortDetectedMediaItems(
                                listOf(finalItem) + tab.detectedLinks
                            )
                        )
                    }
                }
            }
            if (changed) current.copy(tabs = updatedTabs) else current
        }

        if (shouldProbeNow) {
            probeDetectedMediaMetadata()
        } else {
            backgroundHlsProbeCandidate?.let { candidate ->
                scheduleSingleMediaProbe(tabId, candidate)
            }
        }
    }

    /**
     * Parses JSON returned by `evaluateJavascript(MediaSniffer.SUBTITLE_TRACK_EXTRACTION_JS)`
     * and registers discovered HTML `<track kind="subtitles|captions" src="...">` items.
     */
    fun onDomSubtitleTracksExtracted(
        tabId: String,
        rawJsResult: String?,
        referer: String?,
        cookie: String?,
        userAgent: String
    ) {
        val raw = rawJsResult?.trim() ?: return
        if (raw.isEmpty() || raw == "null" || raw == "[]" || raw == "\"[]\"") return
        val jsonArray = runCatching {
            val parsed = JSONTokener(raw).nextValue()
            when (parsed) {
                is JSONArray -> parsed
                is String -> JSONArray(parsed)
                else -> null
            }
        }.getOrNull() ?: return

        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.optJSONObject(i) ?: continue
            val url = obj.optString("url").trim()
            if (!url.startsWith("http://", ignoreCase = true) &&
                !url.startsWith("https://", ignoreCase = true)
            ) {
                continue
            }
            val srclang = obj.optString("srclang").trim().takeIf { it.isNotEmpty() }
            val label = obj.optString("label").trim().takeIf { it.isNotEmpty() }
            val badge = SubtitleConverter.extractLanguageBadge(
                language = srclang,
                label = label,
                url = url
            )
            val inspected = MediaSniffer.inspect(
                url = url,
                cookie = cookie,
                referer = referer,
                userAgent = userAgent,
                mimeType = if (url.substringBefore('?').endsWith(".srt", ignoreCase = true)) {
                    "application/x-subrip"
                } else {
                    "text/vtt"
                },
                languageLabel = badge
            ) ?: continue

            val titleHint = label?.takeIf { it.isNotBlank() }?.let { cleanLabel ->
                val ext = inspected.extension
                val safeBase = DownloadRepository.sanitizeFileName(cleanLabel)
                if (safeBase.endsWith(".$ext", ignoreCase = true)) safeBase else "$safeBase.$ext"
            }

            onMediaDetected(
                tabId = tabId,
                item = inspected.copy(
                    suggestedTitle = titleHint ?: inspected.suggestedTitle,
                    languageLabel = badge ?: inspected.languageLabel
                )
            )
        }
    }

    fun clearDetectedLinks() {
        val activeId = _uiState.value.activeTabId
        cancelActiveProbesForTab(activeId)
        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == activeId) tab.copy(detectedLinks = emptyList()) else tab
                }
            )
        }
    }

    // =========================================================================
    // Sheets & Snackbar Helpers
    // =========================================================================

    fun openDetectedSheet() {
        _uiState.update { current -> current.copy(isDetectedSheetVisible = true) }
    }

    fun closeDetectedSheet() {
        _uiState.update { current -> current.copy(isDetectedSheetVisible = false) }
    }

    fun openTabSwitcher() {
        _uiState.update { current -> current.copy(isTabSwitcherVisible = true) }
    }

    fun closeTabSwitcher() {
        _uiState.update { current -> current.copy(isTabSwitcherVisible = false) }
    }

    fun openBookmarkHistorySheet(tab: BookmarkHistoryTab) {
        _uiState.update { current -> current.copy(bookmarkHistorySheetTab = tab) }
    }

    fun closeBookmarkHistorySheet() {
        historySearchQueryFlow.value = ""
        _uiState.update { current ->
            current.copy(
                bookmarkHistorySheetTab = null,
                historySearchQuery = ""
            )
        }
    }

    fun updateHistorySearchQuery(query: String) {
        historySearchQueryFlow.value = query
        _uiState.update { current -> current.copy(historySearchQuery = query) }
    }

    fun showSnackbar(
        message: String,
        actionLabel: String? = null,
        actionUrl: String? = null,
        throttleDuplicates: Boolean = false,
        isAdBlockNotice: Boolean = false,
        isUndoCloseTabAction: Boolean = false,
        tabId: String? = null,
        hostOrUrl: String? = null
    ) {
        if (isAdBlockNotice) {
            val resolvedTabId = tabId ?: activeTabIdRef.get()
            val resolvedHostOrUrl = hostOrUrl?.takeIf { it.isNotBlank() }
                ?: resolvedTabId?.let { tabUrlById[it] }
            if (!adBlockNoticeDebouncer.shouldShowNotice(
                    tabId = resolvedTabId,
                    hostOrUrl = resolvedHostOrUrl,
                    message = message,
                    hasAction = actionUrl != null
                )
            ) {
                return
            }
        } else if (throttleDuplicates) {
            val now = SystemClock.elapsedRealtime()
            val prevMsg = lastSnackbarMessage.get()
            val prevAt = lastSnackbarAtMs.get()
            if (prevMsg == message && actionUrl == null && !isUndoCloseTabAction && (now - prevAt) < SNACKBAR_THROTTLE_MS) {
                return
            }
            lastSnackbarMessage.set(message)
            lastSnackbarAtMs.set(now)
        }

        _uiState.update { current ->
            current.copy(
                snackbarEvent = BrowserSnackbarEvent(
                    message = message,
                    actionLabel = actionLabel,
                    actionUrl = actionUrl,
                    isAdBlockNotice = isAdBlockNotice,
                    isUndoCloseTabAction = isUndoCloseTabAction
                )
            )
        }
    }

    fun consumeSnackbar(eventId: Long) {
        _uiState.update { current ->
            if (current.snackbarEvent?.id == eventId) {
                current.copy(snackbarEvent = null)
            } else {
                current
            }
        }
    }

    // =========================================================================
    // Bookmarks & History (Room)
    // =========================================================================

    fun toggleCurrentPageBookmark() {
        val active = _uiState.value.activeTab
        val cleanUrl = active.url.trim()
        if (active.isNewTabPage ||
            (!cleanUrl.startsWith("http://", ignoreCase = true) &&
                !cleanUrl.startsWith("https://", ignoreCase = true))
        ) {
            showSnackbar(app.getString(R.string.browser_bookmark_need_page))
            return
        }

        val newTabLabel = LocaleHelper.localizedContext(app).getString(R.string.browser_new_tab_title)
        val cleanTitle = active.title.trim()
            .takeIf { it.isNotEmpty() && !it.equals(newTabLabel, ignoreCase = true) }
            ?: AdBlocker.extractHost(cleanUrl)
            ?: cleanUrl

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val existing = browserDao.getBookmarkByUrl(cleanUrl)
                    ?: _uiState.value.bookmarks.firstOrNull {
                        BrowserUiState.normalizeUrlKey(it.url) == BrowserUiState.normalizeUrlKey(cleanUrl)
                    }
                if (existing != null) {
                    browserDao.deleteBookmarkById(existing.id)
                    showSnackbar(app.getString(R.string.browser_bookmark_removed))
                } else {
                    browserDao.upsertBookmark(
                        BookmarkEntity(
                            title = cleanTitle,
                            url = cleanUrl,
                            createdAt = System.currentTimeMillis()
                        )
                    )
                    showSnackbar(app.getString(R.string.browser_bookmark_saved))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w(DEBUG_TAG, "Gagal mengubah bookmark: ${e.message}")
            }
        }
    }

    fun deleteBookmark(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                browserDao.deleteBookmarkById(id)
                showSnackbar(app.getString(R.string.browser_bookmark_removed))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w(DEBUG_TAG, "Gagal menghapus bookmark #$id: ${e.message}")
            }
        }
    }

    fun updateBookmarkFolder(id: Long, folder: String) {
        val cleanFolder = folder.trim().take(48)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                browserDao.updateBookmarkFolder(id, cleanFolder)
                showSnackbar(app.getString(R.string.browser_bookmark_folder_updated))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w(DEBUG_TAG, "Gagal memperbarui folder bookmark #$id: ${e.message}")
            }
        }
    }

    fun deleteHistoryItem(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                browserDao.deleteHistoryById(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w(DEBUG_TAG, "Gagal menghapus riwayat #$id: ${e.message}")
            }
        }
    }

    fun deleteHistoryEntry(id: Long) {
        deleteHistoryItem(id)
    }

    fun clearAllHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                browserDao.clearHistory()
                showSnackbar(app.getString(R.string.browser_history_cleared))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w(DEBUG_TAG, "Gagal membersihkan riwayat: ${e.message}")
            }
        }
    }

    private fun cancelPendingHistorySave(tabId: String) {
        pendingHistoryJobs.remove(tabId)?.cancel()
    }

    private fun cancelAllPendingHistorySaves() {
        val jobs = pendingHistoryJobs.values.toList()
        pendingHistoryJobs.clear()
        jobs.forEach { it.cancel() }
    }

    private fun scheduleDebouncedHistoryVisit(tabId: String, url: String, title: String?) {
        cancelPendingHistorySave(tabId)

        val cleanUrl = url.trim()
        if (tabPrivateById[tabId] == true) return
        if (AdBlocker.shouldExcludeFromHistory(cleanUrl)) return

        val normalizedUrl = BrowserUiState.normalizeUrlKey(cleanUrl)
        val suppressed = suppressedHistoryUrlByTab[tabId]
        if (suppressed != null && suppressed.equals(normalizedUrl, ignoreCase = true)) {
            return
        }

        lateinit var job: Job
        job = viewModelScope.launch(Dispatchers.IO) {
            try {
                // Debounce (~1500ms) so intermediate redirect hops never pollute History
                delay(HISTORY_RECORD_DEBOUNCE_MS)
                currentCoroutineContext().ensureActive()

                if (tabPrivateById[tabId] == true) return@launch
                val currentTab = _uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return@launch
                if (currentTab.isPrivate || currentTab.isNewTabPage) return@launch

                val latestUrl = tabUrlById[tabId]?.trim().orEmpty()
                if (!BrowserUiState.normalizeUrlKey(latestUrl).equals(normalizedUrl, ignoreCase = true)) {
                    return@launch
                }
                if (AdBlocker.shouldExcludeFromHistory(cleanUrl)) return@launch

                val latestSuppressed = suppressedHistoryUrlByTab[tabId]
                if (latestSuppressed != null && latestSuppressed.equals(normalizedUrl, ignoreCase = true)) {
                    return@launch
                }

                val resolvedTitle = (tabTitleById[tabId] ?: title)?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals("about:blank", ignoreCase = true) }
                    ?: AdBlocker.extractHost(cleanUrl)
                    ?: cleanUrl

                browserDao.deleteHistoryByUrl(cleanUrl)
                browserDao.insertHistory(
                    BrowserHistoryEntity(
                        title = resolvedTitle,
                        url = cleanUrl,
                        visitedAt = System.currentTimeMillis()
                    )
                )
                browserDao.trimHistory(keepCount = MAX_HISTORY_ENTRIES)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w(DEBUG_TAG, "Gagal menyimpan riwayat: ${e.message}")
            } finally {
                pendingHistoryJobs.remove(tabId, job)
            }
        }
        pendingHistoryJobs[tabId] = job
    }

    // =========================================================================
    // Lightweight Media & HLS Metadata Probing (Active Tab Scoped)
    // =========================================================================

    fun probeDetectedMediaMetadata() {
        val activeTab = _uiState.value.activeTab
        val tabId = activeTab.tabId
        val currentItems = activeTab.detectedLinks
        if (currentItems.isEmpty()) return

        val orderedCandidates = currentItems
            .filter {
                val jobKey = probeJobKey(tabId, it.url)
                !it.metadataLoaded && !it.isMetadataLoading && activeProbeJobs[jobKey]?.isActive != true
            }
            .sortedByDescending { candidate ->
                val lower = candidate.url.lowercase(Locale.US)
                when {
                    candidate.isHls && !candidate.isAudioHls && (lower.contains("master") || lower.contains("playlist") || lower.contains("manifest")) -> 3
                    candidate.isDash -> 3
                    candidate.isHls && !candidate.isAudioHls -> 2
                    candidate.isAudioHls -> 1
                    else -> 0
                }
            }

        for (item in orderedCandidates) {
            scheduleSingleMediaProbe(tabId, item)
        }
    }

    private fun scheduleSingleMediaProbe(tabId: String, item: DetectedMediaItem) {
        if (hlsMasterChildTracker.shouldSuppressItem(tabId, item)) return
        val jobKey = probeJobKey(tabId, item.url)
        if (item.metadataLoaded || item.isMetadataLoading || activeProbeJobs[jobKey]?.isActive == true) {
            return
        }
        val isPrivateTab = tabPrivateById[tabId] == true

        val cached = if (!isPrivateTab) metadataCache.get(item.url) else null
        if (cached != null) {
            if (cached.suppressedChildUrls.isNotEmpty()) {
                pruneSuppressedChildrenFromTab(tabId, cached.suppressedChildUrls)
            }
            applyMetadataToItem(tabId, item.url, cached)
            return
        }

        val existingHint = if (item.isHls) findVariantHint(tabId, item.url) else null
        if (existingHint != null && isVariantHintComplete(existingHint)) {
            val hintMeta = buildMetadataFromVariantHint(existingHint)
            if (!isPrivateTab) {
                metadataCache.put(item.url, hintMeta)
            }
            applyMetadataToItem(tabId, item.url, hintMeta)
            return
        }

        markItemLoading(tabId, item.url, isLoading = true)

        val job = viewModelScope.launch(Dispatchers.IO) {
            try {
                probeSemaphore.withPermit {
                    currentCoroutineContext().ensureActive()
                    if (hlsMasterChildTracker.shouldSuppressItem(tabId, item)) {
                        return@withPermit
                    }
                    val probed = when {
                        item.isHls -> probeHlsMetadata(tabId, item)
                        item.isDash -> probeDashMetadata(tabId, item)
                        else -> probeDirectFileMetadata(item)
                    }
                    if (probed != null) {
                        if (!isPrivateTab && tabPrivateById[tabId] != true) {
                            metadataCache.put(item.url, probed)
                        }
                        applyMetadataToItem(tabId, item.url, probed)
                    } else {
                        markItemFinishedWithoutData(tabId, item.url)
                    }
                }
            } catch (e: CancellationException) {
                markItemLoading(tabId, item.url, isLoading = false)
                throw e
            } catch (e: Throwable) {
                AppLog.d(DEBUG_TAG, "Metadata probe gagal untuk ${item.url}: ${e.message}")
                markItemFinishedWithoutData(tabId, item.url)
            } finally {
                activeProbeJobs.remove(jobKey)
            }
        }

        activeProbeJobs[jobKey] = job
    }

    private fun pruneSuppressedChildrenFromTab(tabId: String, suppressedNormalizedUrls: Set<String>) {
        if (suppressedNormalizedUrls.isEmpty()) return
        hlsMasterChildTracker.registerSuppressedUrls(tabId, suppressedNormalizedUrls)
        val removedUrls = mutableListOf<String>()
        _uiState.update { current ->
            var changed = false
            val updatedTabs = current.tabs.map { tab ->
                if (tab.tabId != tabId) {
                    tab
                } else {
                    val filtered = tab.detectedLinks.filterNot { existing ->
                        val match = existing.isHls && !existing.isSubtitle &&
                            HlsMasterChildTracker.normalizePlaylistUrl(existing.url) in suppressedNormalizedUrls
                        if (match) removedUrls.add(existing.url)
                        match
                    }
                    if (filtered.size != tab.detectedLinks.size) {
                        changed = true
                        tab.copy(detectedLinks = filtered)
                    } else {
                        tab
                    }
                }
            }
            if (changed) current.copy(tabs = updatedTabs) else current
        }
        for (removedUrl in removedUrls) {
            activeProbeJobs.remove(probeJobKey(tabId, removedUrl))?.cancel()
        }
    }

    private suspend fun probeHlsMetadata(tabId: String, item: DetectedMediaItem): ProbedMediaMetadata {
        val hintBefore = findVariantHint(tabId, item.url)
        if (hintBefore != null && isVariantHintComplete(hintBefore)) {
            return buildMetadataFromVariantHint(hintBefore)
        }

        val inspection = hlsPlaylistParser.inspect(
            url = item.url,
            cookie = item.cookie,
            referer = item.referer,
            userAgent = item.userAgent,
            customHeaders = item.headers,
            includeMetrics = true,
            knownBandwidthBps = hintBefore?.bandwidthBps,
            knownAverageBandwidthBps = hintBefore?.averageBandwidthBps
        )

        return when (inspection) {
            is HlsInspectionResult.MasterPlaylist -> {
                val enrichedMaster = resolveSingleVariantFallbackIfNeeded(
                    master = inspection,
                    item = item
                )
                registerAndPropagateMasterVariants(tabId, enrichedMaster.master)
                registerHlsSubtitleRenditions(tabId, enrichedMaster.master.subtitleRenditions, item)
                buildMasterPlaylistMetadata(
                    master = enrichedMaster.master,
                    isAudioOnly = enrichedMaster.isAudioOnly
                )
            }

            is HlsInspectionResult.MediaPlaylist -> {
                val hintAfter = findVariantHint(tabId, item.url) ?: hintBefore
                var isAudioOnly = item.isAudioHls || (hintAfter?.isAudioOnly == true)

                val resolvedDuration = if (inspection.isLiveStream) {
                    null
                } else {
                    inspection.totalDurationSeconds.takeIf { it > 0.0 }
                        ?: hintAfter?.durationSeconds
                }

                val (resolvedSize, resolvedIsEstimated) = if (inspection.isLiveStream) {
                    null to false
                } else {
                    when {
                        inspection.estimatedSizeBytes != null && inspection.estimatedSizeBytes > 0L ->
                            inspection.estimatedSizeBytes to inspection.isEstimatedSize

                        hintAfter?.estimatedSizeBytes != null && hintAfter.estimatedSizeBytes > 0L ->
                            hintAfter.estimatedSizeBytes to hintAfter.isEstimatedSize

                        resolvedDuration != null && hintAfter?.averageBandwidthBps != null && hintAfter.averageBandwidthBps > 0L ->
                            ((hintAfter.averageBandwidthBps / 8.0) * resolvedDuration).toLong().takeIf { it > 0L } to true

                        resolvedDuration != null && hintAfter != null && hintAfter.bandwidthBps > 0L ->
                            (((hintAfter.bandwidthBps * 0.75) / 8.0) * resolvedDuration).toLong().takeIf { it > 0L } to true

                        else -> null to false
                    }
                }

                // Tier 1: Master hint or URL resolution hint (skip for audio-only playlists)
                var resolvedRes: String? = if (!isAudioOnly) {
                    mergeResolutionLabels(
                        preferred = hintAfter?.resolutionLabel,
                        existing = inspection.resolutionHint ?: HlsPlaylistParser.extractResolutionHintFromUrl(item.url)
                    )
                } else {
                    null
                }

                // Tier 2: Lightweight first-segment / EXT-X-MAP header probe via MediaExtractor (unencrypted only)
                var segmentProbeBitrateBps: Long? = null
                if (!isAudioOnly && !hasActualVideoResolution(resolvedRes)) {
                    val firstSegment = inspection.segments.firstOrNull()
                    if (firstSegment != null && firstSegment.encryptionMethod == HlsEncryptionMethod.NONE) {
                        val segProbe = probeHlsSegmentHeader(
                            segment = firstSegment,
                            cookie = item.cookie,
                            referer = item.referer,
                            userAgent = item.userAgent
                        )
                        if (segProbe != null) {
                            segmentProbeBitrateBps = segProbe.bitrateBps
                            if (segProbe.isAudioOnly) {
                                isAudioOnly = true
                                resolvedRes = null
                            } else if (segProbe.resolutionLabel != null) {
                                resolvedRes = segProbe.resolutionLabel
                            }
                        }
                    }
                }

                // Tier 3: Bitrate fallback (friendly readable e.g. 1.6 Mbps / 128 Kbps)
                if (resolvedRes == null) {
                    val fallbackBitrateBps = hintAfter?.averageBandwidthBps?.takeIf { it > 0L }
                        ?: hintAfter?.bandwidthBps?.takeIf { it > 0L }
                        ?: segmentProbeBitrateBps?.takeIf { it > 0L }
                        ?: computeAverageBitrateBps(resolvedSize, resolvedDuration)
                    val bitrateLabel = fallbackBitrateBps?.let { HlsVariant.formatBitrate(it) }
                    resolvedRes = if (inspection.isLiveStream) {
                        bitrateLabel ?: LocaleHelper.localizedContext(app).getString(R.string.hls_live_stream_label)
                    } else {
                        bitrateLabel
                    }
                }

                ProbedMediaMetadata(
                    resolutionLabel = resolvedRes,
                    fileSizeBytes = resolvedSize,
                    isEstimatedSize = resolvedSize != null && resolvedIsEstimated,
                    durationSeconds = resolvedDuration,
                    isAudioOnly = isAudioOnly
                )
            }
        }
    }

    private suspend fun probeDashMetadata(tabId: String, item: DetectedMediaItem): ProbedMediaMetadata {
        val manifest = dashManifestParser.fetchAndParse(
            url = item.url,
            cookie = item.cookie,
            referer = item.referer,
            userAgent = item.userAgent,
            customHeaders = item.headers
        )
        registerDashSubtitleTracks(tabId, manifest.subtitleTracks, item)
        return buildDashManifestMetadata(manifest)
    }

    private fun buildDashManifestMetadata(manifest: DashManifest): ProbedMediaMetadata {
        val localized = LocaleHelper.localizedContext(app)
        val playableVideos = manifest.playableVideoTracks
        val allVideos = manifest.videoTracks
        val videosForLabel = playableVideos.ifEmpty { allVideos }

        val resolutionLabel = when {
            manifest.isLiveStream -> localized.getString(R.string.hls_live_stream_label)
            videosForLabel.size == 1 -> {
                val only = videosForLabel.first()
                only.shortResolutionLabel ?: only.bitrateLabel
            }
            videosForLabel.size > 1 -> {
                val distinctHeights = videosForLabel.mapNotNull { it.height?.takeIf { h -> h > 0 } }.distinct().sorted()
                when {
                    distinctHeights.size >= 2 -> {
                        val minLabel = HlsVariant.formatStandardResolutionLabel(null, distinctHeights.first())
                            ?: "${distinctHeights.first()}p"
                        val maxLabel = HlsVariant.formatStandardResolutionLabel(null, distinctHeights.last())
                            ?: "${distinctHeights.last()}p"
                        "$minLabel \u2013 $maxLabel"
                    }
                    distinctHeights.size == 1 ->
                        HlsVariant.formatStandardResolutionLabel(null, distinctHeights.first())
                            ?: "${distinctHeights.first()}p"
                    else -> "${videosForLabel.size} ${localized.getString(R.string.media_category_dash)}"
                }
            }
            manifest.audioTracks.isNotEmpty() -> localized.getString(R.string.dash_audio_only_title)
            else -> null
        }

        val estimatedSizes = videosForLabel.mapNotNull { it.estimatedSizeBytes?.takeIf { s -> s > 0L } }
        val minSize = estimatedSizes.minOrNull()
        val maxSize = estimatedSizes.maxOrNull()
        val sizeRange = if (minSize != null && maxSize != null && maxSize > minSize) {
            "~${FormatUtils.formatBytes(minSize)} \u2013 ${FormatUtils.formatBytes(maxSize)}"
        } else {
            null
        }
        val singleSize = if (sizeRange == null) maxSize else null

        return ProbedMediaMetadata(
            resolutionLabel = resolutionLabel,
            fileSizeBytes = singleSize,
            isEstimatedSize = singleSize != null,
            sizeRangeLabel = sizeRange,
            durationSeconds = if (manifest.isLiveStream) null else manifest.mediaPresentationDurationSeconds,
            isMasterPlaylist = true,
            hasSeparateAudio = manifest.audioTracks.isNotEmpty(),
            isDrmProtected = manifest.isDrmProtected
        )
    }

    private fun registerHlsSubtitleRenditions(
        tabId: String,
        renditions: List<HlsSubtitleRendition>,
        parentItem: DetectedMediaItem
    ) {
        for (sub in renditions) {
            val uri = sub.uri?.takeIf { it.isNotBlank() } ?: continue
            val cleanLower = uri.substringBefore('#').substringBefore('?').lowercase(Locale.US)
            val ext = when {
                cleanLower.endsWith(".srt") -> "srt"
                cleanLower.endsWith(".vtt") || cleanLower.endsWith(".webvtt") -> "vtt"
                else -> "vtt"
            }
            val badge = SubtitleConverter.extractLanguageBadge(
                language = sub.language,
                label = sub.name,
                url = uri
            )
            val displayBase = sub.name.takeIf { it.isNotBlank() }
                ?: badge
                ?: "subtitle"
            val sanitizedFileName = DownloadRepository.sanitizeFileName(
                if (displayBase.endsWith(".$ext", ignoreCase = true)) displayBase else "$displayBase.$ext"
            )
            val host = runCatching { Uri.parse(uri).host }.getOrNull()?.lowercase(Locale.US)
                ?: parentItem.domain
            onMediaDetected(
                tabId = tabId,
                item = DetectedMediaItem(
                    url = uri,
                    fileName = sanitizedFileName,
                    extension = ext,
                    category = MediaCategory.SUBTITLE,
                    domain = host,
                    cookie = parentItem.cookie,
                    referer = parentItem.referer,
                    userAgent = parentItem.userAgent,
                    suggestedTitle = sanitizedFileName,
                    languageLabel = badge,
                    detectedType = DetectedMediaType.SUBTITLE,
                    headers = parentItem.headers
                )
            )
        }
    }

    private fun registerDashSubtitleTracks(
        tabId: String,
        tracks: List<DashSubtitleTrack>,
        parentItem: DetectedMediaItem
    ) {
        for (sub in tracks) {
            val badge = sub.displayLanguageBadge
            val ext = sub.formatExtension.ifBlank { "vtt" }
            val displayBase = sub.label?.takeIf { it.isNotBlank() }
                ?: badge
                ?: sub.id.takeIf { it.isNotBlank() }
                ?: "subtitle"
            val sanitizedFileName = DownloadRepository.sanitizeFileName(
                if (displayBase.endsWith(".$ext", ignoreCase = true)) displayBase else "$displayBase.$ext"
            )
            val host = runCatching { Uri.parse(sub.url).host }.getOrNull()?.lowercase(Locale.US)
                ?: parentItem.domain
            onMediaDetected(
                tabId = tabId,
                item = DetectedMediaItem(
                    url = sub.url,
                    fileName = sanitizedFileName,
                    extension = ext,
                    category = MediaCategory.SUBTITLE,
                    domain = host,
                    cookie = parentItem.cookie,
                    referer = parentItem.referer,
                    userAgent = parentItem.userAgent,
                    suggestedTitle = sanitizedFileName,
                    languageLabel = badge,
                    detectedType = DetectedMediaType.SUBTITLE,
                    headers = parentItem.headers
                )
            )
        }
    }

    private data class ResolvedMasterInspection(
        val master: HlsInspectionResult.MasterPlaylist,
        val isAudioOnly: Boolean = false
    )

    private suspend fun resolveSingleVariantFallbackIfNeeded(
        master: HlsInspectionResult.MasterPlaylist,
        item: DetectedMediaItem
    ): ResolvedMasterInspection {
        if (master.variants.size != 1) return ResolvedMasterInspection(master)
        val onlyVariant = master.variants.first()
        if (onlyVariant.shortResolutionLabel != null) {
            return ResolvedMasterInspection(master)
        }

        // Fallback 1: check master playlist URL itself (variant URL was already checked by parser)
        val masterUrlHeight = HlsPlaylistParser.extractResolutionHeightFromUrl(master.playlistUrl)
        if (masterUrlHeight != null) {
            val updated = onlyVariant.copy(
                height = masterUrlHeight,
                label = HlsVariant.buildLabel(
                    resolution = onlyVariant.resolution,
                    height = masterUrlHeight,
                    bandwidth = onlyVariant.bandwidth,
                    averageBandwidth = onlyVariant.averageBandwidth
                )
            )
            return ResolvedMasterInspection(master.copy(variants = listOf(updated)))
        }

        // Fallback 2: lightweight first-segment / EXT-X-MAP header probe (skip if AES-128 encrypted)
        val probeSegment = onlyVariant.probeSegment
        if (probeSegment != null && probeSegment.encryptionMethod == HlsEncryptionMethod.NONE) {
            val segProbe = probeHlsSegmentHeader(
                segment = probeSegment,
                cookie = item.cookie,
                referer = item.referer,
                userAgent = item.userAgent
            )
            if (segProbe != null) {
                if (segProbe.isAudioOnly) {
                    return ResolvedMasterInspection(master = master, isAudioOnly = true)
                }
                if (segProbe.width != null || segProbe.height != null) {
                    val updatedWidth = segProbe.width ?: onlyVariant.width
                    val updatedHeight = segProbe.height ?: onlyVariant.height
                    val updatedResolution = if (updatedWidth != null && updatedHeight != null) {
                        "${updatedWidth}x${updatedHeight}"
                    } else {
                        onlyVariant.resolution
                    }
                    val updatedVariant = onlyVariant.copy(
                        resolution = updatedResolution,
                        width = updatedWidth,
                        height = updatedHeight,
                        label = HlsVariant.buildLabel(
                            resolution = updatedResolution,
                            height = updatedHeight,
                            bandwidth = onlyVariant.bandwidth,
                            averageBandwidth = onlyVariant.averageBandwidth
                        )
                    )
                    return ResolvedMasterInspection(master.copy(variants = listOf(updatedVariant)))
                }
            }
        }

        return ResolvedMasterInspection(master)
    }

    private suspend fun probeHlsSegmentHeader(
        segment: HlsSegmentInfo,
        cookie: String?,
        referer: String?,
        userAgent: String?
    ): SegmentHeaderProbeResult? = withContext(Dispatchers.IO) {
        if (segment.encryptionMethod != HlsEncryptionMethod.NONE) {
            return@withContext null
        }

        val initUrl = segment.initSegmentUrl?.takeIf { it.isNotBlank() }
        val useInitSegment = initUrl != null
        val targetUrl = initUrl ?: segment.url
        val rangeHeader = if (useInitSegment) {
            buildSegmentRangeHeader(
                offset = segment.initSegmentByteRangeOffset,
                length = segment.initSegmentByteRangeLength
            )
        } else {
            buildSegmentRangeHeader(
                offset = segment.byteRangeOffset,
                length = segment.byteRangeLength
            )
        }

        currentCoroutineContext().ensureActive()
        val request = Request.Builder()
            .url(targetUrl.trim())
            .get()
            .header("Range", rangeHeader)
            .applySessionHeaders(cookie, referer, userAgent)
            .build()

        val call = resolveProbeOkHttpClient().newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        val suffix = inferSegmentProbeTempSuffix(targetUrl, useInitSegment)
        val tempFile = runCatching {
            File.createTempFile("hls_hdr_", suffix, app.cacheDir)
        }.getOrNull() ?: run {
            cancelHandle.dispose()
            return@withContext null
        }

        try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                if (!response.isSuccessful && response.code != 206) {
                    return@withContext null
                }
                val body = response.body ?: return@withContext null
                var totalWritten = 0
                body.byteStream().use { input ->
                    tempFile.outputStream().use { output ->
                        val buffer = ByteArray(8 * 1024)
                        while (totalWritten < MAX_SEGMENT_PROBE_BYTES) {
                            currentCoroutineContext().ensureActive()
                            val maxRead = minOf(buffer.size, MAX_SEGMENT_PROBE_BYTES - totalWritten)
                            val read = input.read(buffer, 0, maxRead)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            totalWritten += read
                        }
                    }
                }
                if (totalWritten >= MAX_SEGMENT_PROBE_BYTES) {
                    call.cancel()
                }
                if (totalWritten < MIN_SEGMENT_PROBE_BYTES) {
                    return@withContext null
                }
            }

            currentCoroutineContext().ensureActive()
            extractMediaTrackInfo(tempFile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.d(DEBUG_TAG, "Segment header probe gagal untuk $targetUrl: ${e.message}")
            null
        } finally {
            cancelHandle.dispose()
            runCatching {
                if (tempFile.exists()) tempFile.delete()
            }
        }
    }

    private fun extractMediaTrackInfo(file: File): SegmentHeaderProbeResult? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var width: Int? = null
            var height: Int? = null
            var hasVideo = false
            var hasAudio = false
            var videoBitrate: Long? = null
            var audioBitrate: Long? = null

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.US).orEmpty()
                val trackBitrate = if (format.containsKey(MediaFormat.KEY_BIT_RATE)) {
                    runCatching { format.getInteger(MediaFormat.KEY_BIT_RATE).toLong() }
                        .getOrNull()
                        ?.takeIf { it > 0L }
                } else {
                    null
                }
                when {
                    mime.startsWith("video/") -> {
                        hasVideo = true
                        if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                            width = runCatching { format.getInteger(MediaFormat.KEY_WIDTH) }
                                .getOrNull()
                                ?.takeIf { it > 0 }
                                ?: width
                        }
                        if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                            height = runCatching { format.getInteger(MediaFormat.KEY_HEIGHT) }
                                .getOrNull()
                                ?.takeIf { it > 0 }
                                ?: height
                        }
                        if (videoBitrate == null) videoBitrate = trackBitrate
                    }

                    mime.startsWith("audio/") -> {
                        hasAudio = true
                        if (audioBitrate == null) audioBitrate = trackBitrate
                    }
                }
            }

            if (!hasVideo && !hasAudio) return null
            SegmentHeaderProbeResult(
                width = width,
                height = height,
                hasVideoTrack = hasVideo,
                hasAudioTrack = hasAudio,
                bitrateBps = if (hasVideo) videoBitrate else audioBitrate
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun buildSegmentRangeHeader(offset: Long?, length: Long?): String {
        val start = (offset ?: 0L).coerceAtLeast(0L)
        val span = if (length != null && length > 0L) {
            minOf(length, MAX_SEGMENT_PROBE_BYTES.toLong())
        } else {
            MAX_SEGMENT_PROBE_BYTES.toLong()
        }
        val end = start + span - 1L
        return "bytes=$start-$end"
    }

    private fun inferSegmentProbeTempSuffix(url: String, isInitSegment: Boolean): String {
        val cleanPath = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return when {
            isInitSegment || cleanPath.endsWith(".mp4") || cleanPath.endsWith(".m4s") || cleanPath.endsWith(".m4a") -> ".mp4"
            cleanPath.endsWith(".aac") -> ".aac"
            else -> ".ts"
        }
    }

    private fun registerAndPropagateMasterVariants(
        tabId: String,
        master: HlsInspectionResult.MasterPlaylist
    ) {
        val isPrivateTab = tabPrivateById[tabId] == true
        val localHints = buildMasterVariantHints(master)
        val tabHintMap = variantMetaByTabId.computeIfAbsent(tabId) { ConcurrentHashMap() }
        tabHintMap.putAll(localHints)

        // Register all child video & audio playlists owned by this master so they are hidden
        hlsMasterChildTracker.registerMasterPlaylist(tabId, master)

        if (!isPrivateTab) {
            for (variant in master.variants) {
                val hint = localHints[variant.url] ?: continue
                if (isVariantHintComplete(hint)) {
                    metadataCache.put(variant.url, buildMetadataFromVariantHint(hint))
                }
            }
        }

        val completedChildUrls = mutableListOf<String>()
        _uiState.update { current ->
            var tabChanged = false
            val updatedTabs = current.tabs.map { tab ->
                if (tab.tabId != tabId) {
                    tab
                } else {
                    var changed = false
                    val updatedLinks = ArrayList<DetectedMediaItem>(tab.detectedLinks.size)
                    for (existing in tab.detectedLinks) {
                        // Retroactive cleanup: drop already-captured child video/audio playlists
                        if (existing.url != master.playlistUrl &&
                            hlsMasterChildTracker.shouldSuppressItem(tabId, existing)
                        ) {
                            changed = true
                            completedChildUrls.add(existing.url)
                            continue
                        }
                        if (!existing.isHls || existing.url == master.playlistUrl) {
                            updatedLinks.add(existing)
                        } else {
                            val hint = localHints[existing.url]
                                ?: normalizedPathKey(existing.url)?.let { localHints[it] }
                                ?: findVariantHint(tabId, existing.url)
                            if (hint != null) {
                                val nextCategory = if (hint.isAudioOnly) {
                                    MediaCategory.HLS_AUDIO
                                } else {
                                    existing.category
                                }
                                val mergedResolution = if (hint.isAudioOnly) {
                                    existing.resolutionLabel?.takeIf { !hasActualVideoResolution(it) }
                                } else {
                                    val hintRes = hint.resolutionLabel ?: HlsVariant.formatBitrate(
                                        hint.averageBandwidthBps?.takeIf { it > 0L } ?: hint.bandwidthBps
                                    )
                                    mergeResolutionLabels(
                                        preferred = hintRes,
                                        existing = existing.resolutionLabel
                                    )
                                }
                                val mergedDuration = hint.durationSeconds ?: existing.durationSeconds
                                val mergedSize = hint.estimatedSizeBytes ?: existing.fileSizeBytes
                                val mergedIsEstimated = if (hint.estimatedSizeBytes != null) {
                                    hint.isEstimatedSize
                                } else {
                                    existing.isEstimatedSize
                                }
                                val hasFullInfo = mergedSize != null &&
                                    mergedDuration != null &&
                                    (hint.isAudioOnly || hasActualVideoResolution(mergedResolution))
                                if (hasFullInfo) {
                                    completedChildUrls.add(existing.url)
                                    if (!isPrivateTab) {
                                        metadataCache.put(
                                            existing.url,
                                            ProbedMediaMetadata(
                                                resolutionLabel = mergedResolution,
                                                fileSizeBytes = mergedSize,
                                                isEstimatedSize = mergedIsEstimated,
                                                durationSeconds = mergedDuration,
                                                isAudioOnly = hint.isAudioOnly
                                            )
                                        )
                                    }
                                }
                                if (nextCategory != existing.category ||
                                    mergedResolution != existing.resolutionLabel ||
                                    mergedDuration != existing.durationSeconds ||
                                    mergedSize != existing.fileSizeBytes ||
                                    mergedIsEstimated != existing.isEstimatedSize ||
                                    (hasFullInfo && (!existing.metadataLoaded || existing.isMetadataLoading))
                                ) {
                                    changed = true
                                    updatedLinks.add(
                                        existing.copy(
                                            category = nextCategory,
                                            resolutionLabel = mergedResolution,
                                            durationSeconds = mergedDuration,
                                            fileSizeBytes = mergedSize,
                                            isEstimatedSize = mergedSize != null && mergedIsEstimated,
                                            isMetadataLoading = if (hasFullInfo) false else existing.isMetadataLoading,
                                            metadataLoaded = if (hasFullInfo) true else existing.metadataLoaded
                                        )
                                    )
                                } else {
                                    updatedLinks.add(existing)
                                }
                            } else {
                                updatedLinks.add(existing)
                            }
                        }
                    }
                    if (changed) {
                        tabChanged = true
                        tab.copy(detectedLinks = MediaSniffer.sortDetectedMediaItems(updatedLinks))
                    } else {
                        tab
                    }
                }
            }
            if (tabChanged) current.copy(tabs = updatedTabs) else current
        }

        for (childUrl in completedChildUrls) {
            activeProbeJobs.remove(probeJobKey(tabId, childUrl))?.cancel()
        }
    }

    private fun buildMasterPlaylistMetadata(
        master: HlsInspectionResult.MasterPlaylist,
        isAudioOnly: Boolean = false
    ): ProbedMediaMetadata {
        val localizedCtx = LocaleHelper.localizedContext(app)
        val activeLocale = LocaleHelper.resolveActiveLocale(app)
        val variants = master.variants

        val resolutionLabel = if (isAudioOnly) {
            variants.mapNotNull { resolveVariantBitrateBps(it, master.totalDurationSeconds) }
                .maxOrNull()
                ?.let { HlsVariant.formatBitrate(it) }
        } else {
            formatMasterResolutionChip(localizedCtx, master)
        }

        val sizedVariants = variants.filter { (it.estimatedSizeBytes ?: 0L) > 0L }
        val maxSize = sizedVariants.maxOfOrNull { it.estimatedSizeBytes!! }
        val minSize = sizedVariants.minOfOrNull { it.estimatedSizeBytes!! }
        val allExact = sizedVariants.isNotEmpty() && sizedVariants.all { !it.isEstimatedSize }
        val sizePrefix = if (allExact) "" else "~"
        val sizeRangeLabel = if (minSize != null && maxSize != null && minSize < maxSize) {
            "$sizePrefix${FormatUtils.formatBytes(minSize, activeLocale)} – ${FormatUtils.formatBytes(maxSize, activeLocale)}"
        } else {
            null
        }

        return ProbedMediaMetadata(
            resolutionLabel = resolutionLabel,
            fileSizeBytes = maxSize,
            isEstimatedSize = maxSize != null && !allExact,
            sizeRangeLabel = sizeRangeLabel,
            durationSeconds = master.totalDurationSeconds,
            isAudioOnly = isAudioOnly,
            isMasterPlaylist = !isAudioOnly,
            hasSeparateAudio = master.audioRenditions.isNotEmpty(),
            suppressedChildUrls = HlsMasterChildTracker.extractSuppressedChildUrls(master)
        )
    }

    private suspend fun probeDirectFileMetadata(item: DetectedMediaItem): ProbedMediaMetadata? {
        val sizeBytes = item.fileSizeBytes?.takeIf { it > 0L }
            ?: probeDirectContentLength(
                url = item.url,
                cookie = item.cookie,
                referer = item.referer,
                userAgent = item.userAgent,
                customHeaders = item.headers
            )
        val resHint = if (item.category == MediaCategory.VIDEO) {
            HlsPlaylistParser.extractResolutionHintFromUrl(item.url)
        } else {
            null
        }
        if (sizeBytes == null && resHint == null) return null

        return ProbedMediaMetadata(
            resolutionLabel = resHint,
            fileSizeBytes = sizeBytes,
            isEstimatedSize = false,
            durationSeconds = null
        )
    }

    private suspend fun probeDirectContentLength(
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Long? = withContext(Dispatchers.IO) {
        val headLength = executeHeadProbe(url, cookie, referer, userAgent, customHeaders)
        if (headLength != null && headLength > 0L) {
            return@withContext headLength
        }
        executeRangeZeroProbe(url, cookie, referer, userAgent, customHeaders)
    }

    private suspend fun executeHeadProbe(
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Long? {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder()
            .url(url.trim())
            .head()
            .applySessionHeaders(cookie, referer, userAgent, customHeaders)
            .build()

        val call = resolveProbeOkHttpClient().newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                if (!response.isSuccessful) return@use null
                response.header("Content-Length")
                    ?.trim()
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            cancelHandle.dispose()
        }
    }

    private suspend fun executeRangeZeroProbe(
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Long? {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder()
            .url(url.trim())
            .get()
            .header("Range", "bytes=0-0")
            .applySessionHeaders(cookie, referer, userAgent, customHeaders)
            .build()

        val call = resolveProbeOkHttpClient().newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                when (response.code) {
                    206 -> parseTotalFromContentRange(response.header("Content-Range"))
                    200 -> response.header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it > 0L }
                    else -> null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            cancelHandle.dispose()
        }
    }

    private fun parseTotalFromContentRange(contentRange: String?): Long? {
        if (contentRange.isNullOrBlank()) return null
        val totalPart = contentRange.substringAfter('/', "").trim()
        if (totalPart.isEmpty() || totalPart == "*") return null
        return totalPart.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun applyImmediateHints(tabId: String, item: DetectedMediaItem): DetectedMediaItem {
        val isPrivateTab = tabPrivateById[tabId] == true

        if (!isPrivateTab) {
            val cached = metadataCache.get(item.url)
            if (cached != null) {
                val nextCategory = if (cached.isAudioOnly) MediaCategory.HLS_AUDIO else item.category
                return item.copy(
                    category = nextCategory,
                    resolutionLabel = if (cached.isAudioOnly) {
                        cached.resolutionLabel?.takeIf { !hasActualVideoResolution(it) }
                    } else {
                        mergeResolutionLabels(cached.resolutionLabel, item.resolutionLabel)
                    },
                    fileSizeBytes = cached.fileSizeBytes,
                    isEstimatedSize = cached.isEstimatedSize,
                    sizeRangeLabel = cached.sizeRangeLabel,
                    durationSeconds = cached.durationSeconds,
                    isMetadataLoading = false,
                    metadataLoaded = true,
                    isMasterPlaylist = cached.isMasterPlaylist || item.isMasterPlaylist,
                    hasSeparateAudio = cached.hasSeparateAudio || item.hasSeparateAudio
                )
            }
        }

        if (item.isHls) {
            val hint = findVariantHint(tabId, item.url)
            if (hint != null) {
                val nextCategory = if (hint.isAudioOnly) MediaCategory.HLS_AUDIO else item.category
                val resolvedRes = if (hint.isAudioOnly) {
                    null
                } else {
                    mergeResolutionLabels(hint.resolutionLabel, item.resolutionLabel)
                }
                val hasFull = isVariantHintComplete(hint)
                return item.copy(
                    category = nextCategory,
                    resolutionLabel = resolvedRes,
                    fileSizeBytes = hint.estimatedSizeBytes,
                    isEstimatedSize = hint.estimatedSizeBytes != null && hint.isEstimatedSize,
                    durationSeconds = hint.durationSeconds,
                    isMetadataLoading = false,
                    metadataLoaded = hasFull
                )
            }
        }
        return item
    }

    private fun findVariantHint(tabId: String, url: String): VariantHint? {
        val tabHints = variantMetaByTabId[tabId] ?: return null
        tabHints[url]?.let { return it }
        val pathKey = normalizedPathKey(url) ?: return null
        return tabHints[pathKey]
    }

    private fun isVariantHintComplete(hint: VariantHint): Boolean {
        if (hint.estimatedSizeBytes == null || hint.durationSeconds == null) return false
        return hint.isAudioOnly || hasActualVideoResolution(hint.resolutionLabel)
    }

    private fun buildMetadataFromVariantHint(hint: VariantHint): ProbedMediaMetadata {
        val label = if (hint.isAudioOnly) {
            computeAverageBitrateBps(hint.estimatedSizeBytes, hint.durationSeconds)
                ?.let { HlsVariant.formatBitrate(it) }
        } else {
            hint.resolutionLabel
                ?: HlsVariant.formatBitrate(
                    hint.averageBandwidthBps?.takeIf { it > 0L }
                        ?: hint.bandwidthBps.takeIf { it > 0L }
                        ?: computeAverageBitrateBps(hint.estimatedSizeBytes, hint.durationSeconds)
                        ?: 0L
                )
        }
        return ProbedMediaMetadata(
            resolutionLabel = label,
            fileSizeBytes = hint.estimatedSizeBytes,
            isEstimatedSize = hint.isEstimatedSize,
            durationSeconds = hint.durationSeconds,
            isAudioOnly = hint.isAudioOnly
        )
    }

    private fun markItemLoading(tabId: String, url: String, isLoading: Boolean) {
        updateTabDetectedItem(tabId, url) { item ->
            if (item.isMetadataLoading != isLoading) item.copy(isMetadataLoading = isLoading) else item
        }
    }

    private fun applyMetadataToItem(tabId: String, url: String, meta: ProbedMediaMetadata) {
        updateTabDetectedItem(tabId, url, resortAfterUpdate = true) { item ->
            val nextCategory = if (meta.isAudioOnly && item.isHls) {
                MediaCategory.HLS_AUDIO
            } else {
                item.category
            }
            val nextResolution = if (meta.isAudioOnly) {
                meta.resolutionLabel?.takeIf { !hasActualVideoResolution(it) }
            } else {
                mergeResolutionLabels(meta.resolutionLabel, item.resolutionLabel)
            }
            item.copy(
                category = nextCategory,
                resolutionLabel = nextResolution,
                fileSizeBytes = meta.fileSizeBytes ?: item.fileSizeBytes,
                isEstimatedSize = if (meta.fileSizeBytes != null) meta.isEstimatedSize else item.isEstimatedSize,
                sizeRangeLabel = meta.sizeRangeLabel ?: item.sizeRangeLabel,
                durationSeconds = meta.durationSeconds ?: item.durationSeconds,
                isMetadataLoading = false,
                metadataLoaded = true,
                isMasterPlaylist = meta.isMasterPlaylist || item.isMasterPlaylist,
                hasSeparateAudio = meta.hasSeparateAudio || item.hasSeparateAudio,
                isDrmProtected = meta.isDrmProtected || item.isDrmProtected
            )
        }
    }

    private fun markItemFinishedWithoutData(tabId: String, url: String) {
        updateTabDetectedItem(tabId, url) { item ->
            item.copy(
                isMetadataLoading = false,
                metadataLoaded = true
            )
        }
    }

    private fun updateTabDetectedItem(
        tabId: String,
        url: String,
        resortAfterUpdate: Boolean = false,
        transform: (DetectedMediaItem) -> DetectedMediaItem
    ) {
        _uiState.update { current ->
            var anyChanged = false
            val updatedTabs = current.tabs.map { tab ->
                if (tab.tabId != tabId) {
                    tab
                } else {
                    var itemChanged = false
                    val updatedLinks = tab.detectedLinks.map { item ->
                        if (item.url == url) {
                            val next = transform(item)
                            if (next != item) itemChanged = true
                            next
                        } else {
                            item
                        }
                    }
                    if (itemChanged) {
                        anyChanged = true
                        val finalLinks = if (resortAfterUpdate) {
                            MediaSniffer.sortDetectedMediaItems(updatedLinks)
                        } else {
                            updatedLinks
                        }
                        tab.copy(detectedLinks = finalLinks)
                    } else {
                        tab
                    }
                }
            }
            if (anyChanged) current.copy(tabs = updatedTabs) else current
        }
    }

    private fun probeJobKey(tabId: String, url: String): String = "$tabId|$url"

    private fun cancelActiveProbesForTab(tabId: String) {
        val prefix = "$tabId|"
        val keys = activeProbeJobs.keys.filter { it.startsWith(prefix) }
        for (key in keys) {
            activeProbeJobs.remove(key)?.cancel()
        }
        val disguisedKeys = activeDisguisedProbeJobs.keys.filter { it.startsWith(prefix) }
        for (key in disguisedKeys) {
            activeDisguisedProbeJobs.remove(key)?.cancel()
        }
        disguisedMediaProber.clearTabCache(tabId)
        variantMetaByTabId.remove(tabId)
        hlsMasterChildTracker.clearTab(tabId)
        serviceWorkerInterceptHandler.cancelTabProbes(tabId)
    }

    private fun cancelAllActiveProbes() {
        val snapshot = activeProbeJobs.values.toList()
        activeProbeJobs.clear()
        val disguisedSnapshot = activeDisguisedProbeJobs.values.toList()
        activeDisguisedProbeJobs.clear()
        disguisedMediaProber.clearAllCaches()
        variantMetaByTabId.clear()
        hlsMasterChildTracker.clearAll()
        serviceWorkerInterceptHandler.cancelAllProbes()
        snapshot.forEach { it.cancel() }
        disguisedSnapshot.forEach { it.cancel() }
    }

    private fun syncServiceWorkerTabRegistry(state: BrowserUiState) {
        val snapshots = state.tabs.map { tab ->
            val effectiveUrl = if (tab.isNewTabPage) "" else tab.url.trim()
            TabSnapshot(
                tabId = tab.tabId,
                currentUrl = effectiveUrl,
                currentHost = TabSnapshot.normalizeHost(effectiveUrl),
                isPrivate = tab.isPrivate,
                isActive = tab.tabId == state.activeTabId,
                updatedAtMs = 0L
            )
        }
        SpeedBrowserServiceWorkerManager.tabRegistry.syncTabs(snapshots)
    }

    private fun shouldResetDetectedLinks(previousUrl: String?, nextUrl: String): Boolean {
        if (previousUrl.isNullOrBlank()) {
            return false
        }
        if (nextUrl.startsWith("about:", ignoreCase = true) ||
            nextUrl.startsWith("javascript:", ignoreCase = true) ||
            nextUrl.startsWith("data:", ignoreCase = true) ||
            nextUrl.startsWith("blob:", ignoreCase = true)
        ) {
            return false
        }
        val prevBase = previousUrl.substringBefore('#').trimEnd('/')
        val nextBase = nextUrl.substringBefore('#').trimEnd('/')
        return prevBase != nextBase
    }

    private fun Request.Builder.applySessionHeaders(
        cookie: String?,
        referer: String?,
        userAgent: String?,
        customHeaders: Map<String, String> = emptyMap()
    ): Request.Builder {
        val sanitizedUserAgent = sanitizeHeaderValue(userAgent)
            ?: BrowserUserAgentProvider.getMobileUserAgent(getApplication())
        header("User-Agent", sanitizedUserAgent)
        sanitizeHeaderValue(cookie)?.let { header("Cookie", it) }
        sanitizeHeaderValue(referer)?.let { header("Referer", it) }
        CustomHeadersParser.applyToRequestBuilder(this, customHeaders, skipProtectedHeaders = true)
        return this
    }

    private fun sanitizeHeaderValue(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = buildString(raw.length) {
            for (ch in raw.trim()) {
                if (ch == '\t' || ch in '\u0020'..'\u007E') {
                    append(ch)
                }
            }
        }.trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    private fun startLoadWatchdog(tabId: String, targetUrl: String) {
        loadWatchdogJobs.remove(tabId)?.cancel()
        val timeoutMs = loadWatchdogTimeoutMs
        if (timeoutMs <= 0L) return

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            delay(timeoutMs)
            val currentJob = coroutineContext.job
            val trackedJob = loadWatchdogJobs[tabId]
            if (trackedJob !== currentJob) return@launch
            loadWatchdogJobs.remove(tabId, currentJob)
            onLoadWatchdogExpired(tabId, targetUrl)
        }
        loadWatchdogJobs.put(tabId, job)?.cancel()
        job.start()
    }

    private fun cancelLoadWatchdog(tabId: String) {
        loadWatchdogJobs.remove(tabId)?.cancel()
    }

    private fun cancelAllLoadWatchdogs() {
        loadWatchdogJobs.values.forEach { it.cancel() }
        loadWatchdogJobs.clear()
    }

    private fun clearTabNavigationTracking(tabId: String) {
        cancelLoadWatchdog(tabId)
        failedNavigationUrlByTab.remove(tabId)
        userInitiatedNavigationByTab.remove(tabId)
        committedNavigationByTab.remove(tabId)
        tabStoppedByUserOrError.remove(tabId)
    }

    private fun onLoadWatchdogExpired(tabId: String, fallbackUrl: String) {
        val targetTab = _uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return
        if (targetTab.isNewTabPage || !targetTab.isLoading || targetTab.isRendererCrashed || targetTab.pageError != null) {
            return
        }

        val failingUrl = targetTab.url.trim().takeIf { it.isNotEmpty() && !isIgnoredInternalUrl(it) }
            ?: fallbackUrl.trim()

        userInitiatedNavigationByTab.remove(tabId)
        failedNavigationUrlByTab[tabId] = BrowserUiState.normalizeUrlKey(failingUrl)
        tabStoppedByUserOrError[tabId] = true

        _uiState.update { current ->
            current.copy(
                tabs = current.tabs.map { tab ->
                    if (tab.tabId == tabId && tab.isLoading && !tab.isNewTabPage && tab.pageError == null) {
                        tab.copy(
                            isLoading = false,
                            progress = 0f,
                            pageError = BrowserPageError(
                                url = failingUrl.ifBlank { tab.url },
                                kind = BrowserErrorKind.TIMEOUT,
                                errorCode = WebViewClient.ERROR_TIMEOUT,
                                detail = "ERR_TIMED_OUT"
                            )
                        )
                    } else {
                        tab
                    }
                }
            )
        }

        _stopLoadingTabEvents.tryEmit(tabId)
    }

    override fun onCleared() {
        super.onCleared()
        tabPreviewCache.clearAll()
        SpeedBrowserServiceWorkerManager.detachHandler(serviceWorkerInterceptHandler)
        SpeedBrowserServiceWorkerManager.tabRegistry.clear()
        cancelAllPendingHistorySaves()
        cancelAllActiveProbes()
        cancelAllLoadWatchdogs()
    }

    private data class ProbedMediaMetadata(
        val resolutionLabel: String? = null,
        val fileSizeBytes: Long? = null,
        val isEstimatedSize: Boolean = false,
        val sizeRangeLabel: String? = null,
        val durationSeconds: Double? = null,
        val isAudioOnly: Boolean = false,
        val isMasterPlaylist: Boolean = false,
        val hasSeparateAudio: Boolean = false,
        val isDrmProtected: Boolean = false,
        val suppressedChildUrls: Set<String> = emptySet()
    )

    internal data class VariantHint(
        val resolutionLabel: String?,
        val bandwidthBps: Long,
        val averageBandwidthBps: Long? = null,
        val durationSeconds: Double?,
        val estimatedSizeBytes: Long?,
        val isEstimatedSize: Boolean = true,
        val isAudioOnly: Boolean = false
    )

    internal data class SegmentHeaderProbeResult(
        val width: Int? = null,
        val height: Int? = null,
        val hasVideoTrack: Boolean = false,
        val hasAudioTrack: Boolean = false,
        val bitrateBps: Long? = null
    ) {
        val isAudioOnly: Boolean
            get() = hasAudioTrack && !hasVideoTrack

        val resolutionLabel: String?
            get() = if (hasVideoTrack || (width != null && height != null)) {
                HlsVariant.formatStandardResolutionLabel(width, height)
            } else {
                null
            }
    }

    companion object {
        const val MAX_TABS = 8
        const val PRIVATE_PROFILE_NAME = "sdm_private_profile"
        const val DEFAULT_HOME_URL = "https://www.google.com"
        private const val DEBUG_TAG = "SDM_DEBUG"
        private const val MAX_CONCURRENT_PROBES = 3
        private const val MAX_METADATA_CACHE_ENTRIES = 200
        private const val PROBE_TIMEOUT_SECONDS = 5L
        private const val MAX_SEGMENT_PROBE_BYTES = 262_144 // 256 KB cap
        private const val MIN_SEGMENT_PROBE_BYTES = 64
        private const val MAX_HISTORY_ENTRIES = 300
        private const val HISTORY_RECORD_DEBOUNCE_MS = 1_500L
        private const val SNACKBAR_THROTTLE_MS = 1_800L
        private const val AD_BLOCK_SNACKBAR_COOLDOWN_MS = AdBlockNoticeDebouncer.DEFAULT_COOLDOWN_MS
        internal const val DEFAULT_LOAD_WATCHDOG_TIMEOUT_MS = 20_000L
        internal const val WATCHDOG_CANCEL_PROGRESS_THRESHOLD = 80

        internal fun isInternalErrorUrl(url: String?): Boolean {
            val clean = url?.trim() ?: return false
            return clean.startsWith("chrome-error://", ignoreCase = true) ||
                clean.startsWith("data:text/html;charset=utf-8;base64,", ignoreCase = true)
        }

        internal fun isIgnoredInternalUrl(url: String?): Boolean {
            val clean = url?.trim() ?: return true
            return clean.equals("about:blank", ignoreCase = true) || isInternalErrorUrl(clean)
        }

        internal fun classifyWebViewErrorKind(
            errorCode: Int,
            description: String?
        ): BrowserErrorKind {
            val upper = description?.uppercase(Locale.US).orEmpty()
            return when {
                errorCode == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE ||
                    upper.contains("ERR_SSL") ||
                    upper.contains("ERR_CERT") -> BrowserErrorKind.SSL_INTERCEPTED
                errorCode == WebViewClient.ERROR_TIMEOUT ||
                    upper.contains("ERR_TIMED_OUT") ||
                    upper.contains("ERR_CONNECTION_TIMED_OUT") -> BrowserErrorKind.TIMEOUT
                else -> BrowserErrorKind.NETWORK
            }
        }

        internal fun formatSslErrorDetail(primaryError: Int?): String = when (primaryError) {
            SslError.SSL_UNTRUSTED -> "SSL_UNTRUSTED"
            SslError.SSL_IDMISMATCH -> "SSL_IDMISMATCH"
            SslError.SSL_EXPIRED -> "SSL_EXPIRED"
            SslError.SSL_NOTYETVALID -> "SSL_NOTYETVALID"
            SslError.SSL_DATE_INVALID -> "SSL_DATE_INVALID"
            SslError.SSL_INVALID -> "SSL_INVALID"
            else -> "SSL_ERROR"
        }

        private fun normalizeComparableHost(url: String?): String? {
            val host = AdBlocker.extractHost(url) ?: return null
            return host.removePrefix("www.")
        }

        private fun looksLikeStaticSubresourceUrl(url: String): Boolean {
            val path = runCatching { url.toUri().path?.lowercase(Locale.US) }.getOrNull().orEmpty()
            return path.endsWith(".js") ||
                path.endsWith(".css") ||
                path.endsWith(".png") ||
                path.endsWith(".jpg") ||
                path.endsWith(".jpeg") ||
                path.endsWith(".gif") ||
                path.endsWith(".webp") ||
                path.endsWith(".svg") ||
                path.endsWith(".ico") ||
                path.endsWith(".woff") ||
                path.endsWith(".woff2") ||
                path.endsWith(".ttf")
        }

        internal fun isMainFrameSslError(
            errorUrl: String?,
            tabUrl: String?,
            webViewUrl: String?,
            isTabLoading: Boolean,
            hasCommittedPage: Boolean
        ): Boolean {
            val cleanErrorUrl = errorUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanErrorUrl == null) {
                return isTabLoading && !hasCommittedPage
            }
            val normalizedError = BrowserUiState.normalizeUrlKey(cleanErrorUrl)
            val errorHost = normalizeComparableHost(cleanErrorUrl)

            val candidates = listOfNotNull(
                tabUrl?.trim()?.takeIf { it.isNotEmpty() },
                webViewUrl?.trim()?.takeIf { it.isNotEmpty() }
            )
            for (candidate in candidates) {
                if (BrowserUiState.normalizeUrlKey(candidate).equals(normalizedError, ignoreCase = true)) {
                    return true
                }
                val candidateHost = normalizeComparableHost(candidate)
                if (errorHost != null && candidateHost != null && errorHost.equals(candidateHost, ignoreCase = true)) {
                    return true
                }
            }
            return isTabLoading && !hasCommittedPage && !looksLikeStaticSubresourceUrl(cleanErrorUrl)
        }

        private val RESOLUTION_LABEL_REGEX = Regex("\\b\\d{3,4}p\\b", RegexOption.IGNORE_CASE)

        internal fun normalizedPathKey(url: String): String? {
            val parsed = url.toHttpUrlOrNull() ?: return null
            return "${parsed.host.lowercase(Locale.US)}${parsed.encodedPath}"
        }

        internal fun hasActualVideoResolution(label: String?): Boolean {
            if (label.isNullOrBlank()) return false
            return RESOLUTION_LABEL_REGEX.containsMatchIn(label)
        }

        internal fun mergeResolutionLabels(preferred: String?, existing: String?): String? {
            val cleanPreferred = preferred?.takeIf { it.isNotBlank() }
            val cleanExisting = existing?.takeIf { it.isNotBlank() }
            return when {
                cleanPreferred == null -> cleanExisting
                cleanExisting == null -> cleanPreferred
                hasActualVideoResolution(cleanPreferred) -> cleanPreferred
                hasActualVideoResolution(cleanExisting) -> cleanExisting
                else -> cleanPreferred
            }
        }

        internal fun computeAverageBitrateBps(sizeBytes: Long?, durationSeconds: Double?): Long? {
            if (sizeBytes == null || sizeBytes <= 0L || durationSeconds == null || durationSeconds <= 0.0) {
                return null
            }
            return ((sizeBytes.toDouble() * 8.0) / durationSeconds).toLong().takeIf { it > 0L }
        }

        internal fun resolveVariantBitrateBps(
            variant: HlsVariant,
            masterDurationSeconds: Double? = null
        ): Long? {
            return variant.averageBandwidth?.takeIf { it > 0L }
                ?: variant.bandwidth.takeIf { it > 0L }
                ?: computeAverageBitrateBps(
                    sizeBytes = variant.estimatedSizeBytes,
                    durationSeconds = variant.durationSeconds ?: masterDurationSeconds
                )
        }

        internal fun buildMasterVariantHints(
            master: HlsInspectionResult.MasterPlaylist
        ): Map<String, VariantHint> {
            val hints = HashMap<String, VariantHint>()
            for (variant in master.variants) {
                val hint = VariantHint(
                    resolutionLabel = variant.shortResolutionLabel,
                    bandwidthBps = variant.bandwidth,
                    averageBandwidthBps = variant.averageBandwidth,
                    durationSeconds = variant.durationSeconds ?: master.totalDurationSeconds,
                    estimatedSizeBytes = variant.estimatedSizeBytes,
                    isEstimatedSize = variant.isEstimatedSize,
                    isAudioOnly = false
                )
                hints[variant.url] = hint
                normalizedPathKey(variant.url)?.let { pathKey ->
                    hints[pathKey] = hint
                }
            }
            for (audio in master.audioRenditions) {
                val audioUri = audio.uri?.takeIf { it.isNotBlank() } ?: continue
                val audioHint = VariantHint(
                    resolutionLabel = null,
                    bandwidthBps = 0L,
                    averageBandwidthBps = null,
                    durationSeconds = master.totalDurationSeconds,
                    estimatedSizeBytes = null,
                    isEstimatedSize = true,
                    isAudioOnly = true
                )
                hints[audioUri] = audioHint
                normalizedPathKey(audioUri)?.let { pathKey ->
                    hints[pathKey] = audioHint
                }
            }
            return hints
        }

        internal fun formatMasterResolutionChip(
            context: Context,
            master: HlsInspectionResult.MasterPlaylist
        ): String? {
            val variants = master.variants
            if (variants.isEmpty()) return null

            val resLabels = variants.mapNotNull { it.shortResolutionLabel }.distinct()
            val highestRes = resLabels.firstOrNull()
            val lowestRes = resLabels.lastOrNull()
            val bestBitrateLabel = variants
                .mapNotNull { resolveVariantBitrateBps(it, master.totalDurationSeconds) }
                .maxOrNull()
                ?.let { HlsVariant.formatBitrate(it) }

            return when {
                master.isLiveStream && variants.size == 1 && highestRes != null ->
                    context.getString(R.string.hls_meta_live_res, highestRes)
                master.isLiveStream ->
                    context.getString(R.string.hls_meta_live_qualities, variants.size)
                variants.size == 1 && highestRes != null ->
                    highestRes
                variants.size == 1 && bestBitrateLabel != null ->
                    bestBitrateLabel
                variants.size == 1 ->
                    context.getString(R.string.hls_meta_single_quality)
                highestRes != null && lowestRes != null && highestRes != lowestRes ->
                    "$lowestRes\u2013$highestRes"
                highestRes != null ->
                    context.getString(R.string.hls_meta_qualities_single_res, highestRes, variants.size)
                bestBitrateLabel != null ->
                    context.getString(R.string.hls_meta_qualities_single_res, bestBitrateLabel, variants.size)
                else ->
                    context.getString(R.string.hls_meta_qualities_only, variants.size)
            }
        }

        private val DOMAIN_LIKE_REGEX = Regex(
            pattern = "^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d+)?(/.*)?$"
        )
        private val IP_LIKE_REGEX = Regex(
            pattern = "^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/.*)?$"
        )

        private const val SESSION_SAVE_DEBOUNCE_MS = 800L

        fun resolveAddressInput(
            rawInput: String,
            searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
            customSearchEngineUrl: String = ""
        ): String {
            val trimmed = BrowserUrlInputSanitizer.normalizeBeforeNavigation(rawInput)
            if (trimmed.isEmpty()) return DEFAULT_HOME_URL

            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return trimmed
            }

            if (!trimmed.contains(' ') &&
                (DOMAIN_LIKE_REGEX.matches(trimmed) ||
                    IP_LIKE_REGEX.matches(trimmed) ||
                    trimmed.startsWith("localhost", ignoreCase = true))
            ) {
                return "https://$trimmed"
            }

            return BrowserSearchEngine.buildSearchUrl(
                query = trimmed,
                engine = searchEngine,
                customUrl = customSearchEngineUrl
            )
        }
    }
}
