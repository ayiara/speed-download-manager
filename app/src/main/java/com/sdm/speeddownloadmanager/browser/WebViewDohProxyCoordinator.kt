package com.sdm.speeddownloadmanager.browser

import androidx.webkit.ProxyConfig as WebKitProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.sdm.speeddownloadmanager.data.settings.DohConfig
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.dns.DohDnsResolver
import com.sdm.speeddownloadmanager.engine.dns.LocalDohProxyServer
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates [LocalDohProxyServer] and `androidx.webkit.ProxyController` (`PROXY_OVERRIDE`)
 * for Speed Browser so WebView traffic resolves through [DohDnsResolver] without MITM.
 *
 * Policy & Lifecycle:
 * - Lazy: when DoH is `OFF` (the default), neither the loopback proxy nor WebView Chromium
 *   `ProxyController` is initialized.
 * - Custom Proxy precedence: when the user has a Custom Proxy enabled, DoH WebView override
 *   is cleared and the loopback server is stopped so existing Custom Proxy behavior is preserved.
 * - Clean teardown: turning DoH `OFF` clears `ProxyController` and stops all loopback sockets.
 */
class WebViewDohProxyCoordinator(
    private val dohDnsResolver: DohDnsResolver,
    private val settingsRepository: SettingsRepository,
    private val proxyServerFactory: (DohDnsResolver) -> LocalDohProxyServer = { resolver ->
        LocalDohProxyServer(dns = resolver, blockLocalUpstreams = true)
    }
) {
    private data class EffectiveState(
        val dohConfig: DohConfig,
        val customProxyEnabled: Boolean
    ) {
        val shouldEnableWebViewDoh: Boolean
            get() = dohConfig.isEnabled && dohConfig.isValid && !customProxyEnabled
    }

    private val syncMutex = Mutex()
    private val overrideApplied = AtomicBoolean(false)
    private val directExecutor = Executor { runnable -> runnable.run() }

    @Volatile
    private var proxyServer: LocalDohProxyServer? = null

    @Volatile
    private var appliedPort: Int = -1

    @Volatile
    private var observeJob: Job? = null

    val activeLoopbackPort: Int
        get() = proxyServer?.takeIf { it.isRunning }?.port ?: -1

    fun startObserving(scope: CoroutineScope) {
        if (observeJob?.isActive == true) return
        observeJob = scope.launch(Dispatchers.IO) {
            settingsRepository.settingsFlow
                .map { settings ->
                    EffectiveState(
                        dohConfig = settings.dohConfig,
                        customProxyEnabled = settings.proxyConfig.isEnabled
                    )
                }
                .distinctUntilChanged()
                .collect { state ->
                    syncState(state)
                }
        }
    }

    suspend fun syncNow() {
        val settings = settingsRepository.readCurrentSettings()
        syncState(
            EffectiveState(
                dohConfig = settings.dohConfig,
                customProxyEnabled = settings.proxyConfig.isEnabled
            )
        )
    }

    suspend fun shutdown() = syncMutex.withLock {
        observeJob?.cancel()
        observeJob = null
        clearOverrideIfApplied()
        stopServerLocked()
    }

    private suspend fun syncState(state: EffectiveState) = syncMutex.withLock {
        if (!state.shouldEnableWebViewDoh) {
            clearOverrideIfApplied()
            stopServerLocked()
            return
        }

        val supported = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        }.getOrDefault(false)
        if (!supported) {
            AppLog.d(TAG, "WebView PROXY_OVERRIDE feature unsupported; DoH remains active for OkHttp only")
            stopServerLocked()
            return
        }

        val server = proxyServer ?: proxyServerFactory(dohDnsResolver).also { proxyServer = it }
        val port = try {
            withContext(Dispatchers.IO) { server.start() }
        } catch (t: Throwable) {
            AppLog.w(TAG, "Failed to start LocalDohProxyServer: ${t.message}", t)
            clearOverrideIfApplied()
            stopServerLocked()
            return
        }

        if (overrideApplied.get() && appliedPort == port) {
            return
        }

        val applied = applyWebViewProxyOverride(port)
        if (applied) {
            overrideApplied.set(true)
            appliedPort = port
            AppLog.d(TAG, "WebView ProxyController configured for local DoH proxy on 127.0.0.1:$port")
        } else {
            overrideApplied.set(false)
            appliedPort = -1
            stopServerLocked()
        }
    }

    private suspend fun applyWebViewProxyOverride(port: Int): Boolean {
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                    return@runCatching false
                }
                val proxyRule = "${LocalDohProxyServer.LOOPBACK_ADDRESS}:$port"
                val config = WebKitProxyConfig.Builder()
                    .addProxyRule(proxyRule)
                    .addBypassRule("<local>")
                    .addBypassRule("localhost")
                    .addBypassRule("127.0.0.1")
                    .addBypassRule("[::1]")
                    .build()
                ProxyController.getInstance().setProxyOverride(
                    config,
                    directExecutor
                ) {
                    AppLog.d(TAG, "WebView ProxyController override active ($proxyRule)")
                }
                true
            }.onFailure { t ->
                AppLog.w(TAG, "Failed to apply WebView ProxyController override: ${t.message}", t)
            }.getOrDefault(false)
        }
    }

    private suspend fun clearOverrideIfApplied() {
        if (!overrideApplied.getAndSet(false)) {
            appliedPort = -1
            return
        }
        appliedPort = -1
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                    ProxyController.getInstance().clearProxyOverride(directExecutor) {
                        AppLog.d(TAG, "WebView ProxyController override cleared")
                    }
                }
            }.onFailure { t ->
                AppLog.w(TAG, "Failed to clear WebView ProxyController override: ${t.message}", t)
            }
        }
    }

    private fun stopServerLocked() {
        val server = proxyServer
        proxyServer = null
        appliedPort = -1
        if (server != null) {
            runCatching { server.stop() }
                .onFailure { AppLog.w(TAG, "Error stopping LocalDohProxyServer: ${it.message}") }
        }
    }

    companion object {
        private const val TAG = "SDM_WEBVIEW_DOH"
    }
}
