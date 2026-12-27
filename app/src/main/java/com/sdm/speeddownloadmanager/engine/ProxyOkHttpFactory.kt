package com.sdm.speeddownloadmanager.engine

import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.data.settings.DohConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyConfig
import com.sdm.speeddownloadmanager.data.settings.ProxyType
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.dns.DohDnsResolver
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

sealed interface ProxyTestResult {
    data class Success(val latencyMs: Long, val statusCode: Int) : ProxyTestResult
    data class Failure(val errorMessage: String) : ProxyTestResult
}

/**
 * Applies [ProxyConfig] safely to an [OkHttpClient.Builder], supporting HTTP Basic
 * `Proxy-Authorization` and scoped SOCKS5 `java.net.Authenticator` credentials.
 */
object ProxyOkHttpFactory {

    private const val TAG = "SDM_PROXY"
    const val DEFAULT_TEST_PROBE_URL = "https://connectivitycheck.gstatic.com/generate_204"
    private const val PROXY_TEST_TIMEOUT_SEC = 10L
    private const val MAX_PROXY_AUTH_RETRIES = 2

    private val activeSocksAuthConfig = AtomicReference<ProxyConfig?>(null)
    private val authenticatorInstalled = AtomicBoolean(false)

    private val scopedSocksAuthenticator = object : Authenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? {
            val config = activeSocksAuthConfig.get() ?: return null
            if (config.type != ProxyType.SOCKS5 || !config.isValid || !config.hasCredentials) {
                return null
            }
            val protocol = requestingProtocol?.uppercase().orEmpty()
            val isSocksRequest = protocol.startsWith("SOCKS") ||
                requestorType == RequestorType.PROXY
            if (!isSocksRequest) return null

            val reqHost = requestingHost?.trim().orEmpty()
            val hostMatches = reqHost.isEmpty() ||
                reqHost.equals(config.normalizedHost, ignoreCase = true) ||
                requestingSite?.hostAddress?.equals(config.normalizedHost, ignoreCase = true) == true
            val portMatches = requestingPort <= 0 || requestingPort == config.port

            if (!hostMatches || !portMatches) {
                return null
            }
            return PasswordAuthentication(
                config.normalizedUsername,
                config.password.toCharArray()
            )
        }
    }

    fun updateSocksAuthenticator(config: ProxyConfig?) {
        if (config != null && config.type == ProxyType.SOCKS5 && config.isValid && config.hasCredentials) {
            activeSocksAuthConfig.set(config)
            if (authenticatorInstalled.compareAndSet(false, true)) {
                runCatching { Authenticator.setDefault(scopedSocksAuthenticator) }
                    .onFailure { AppLog.w(TAG, "Unable to install SOCKS5 Authenticator", it) }
            }
        } else {
            activeSocksAuthConfig.set(null)
        }
    }

    fun applyProxy(
        builder: OkHttpClient.Builder,
        config: ProxyConfig
    ): OkHttpClient.Builder {
        if (!config.isEnabled) {
            updateSocksAuthenticator(null)
            return builder
        }
        val javaProxy = config.toJavaProxy() ?: run {
            updateSocksAuthenticator(null)
            return builder
        }

        builder.proxy(javaProxy)
        when (config.type) {
            ProxyType.HTTP -> {
                updateSocksAuthenticator(null)
                if (config.hasCredentials) {
                    val credential = Credentials.basic(config.normalizedUsername, config.password)
                    builder.proxyAuthenticator { _, response ->
                        if (response.request.header("Proxy-Authorization") != null) {
                            return@proxyAuthenticator null
                        }
                        if (priorResponseCount(response) >= MAX_PROXY_AUTH_RETRIES) {
                            return@proxyAuthenticator null
                        }
                        response.request.newBuilder()
                            .header("Proxy-Authorization", credential)
                            .build()
                    }
                }
            }
            ProxyType.SOCKS5 -> {
                updateSocksAuthenticator(if (config.hasCredentials) config else null)
            }
            ProxyType.NONE -> {
                updateSocksAuthenticator(null)
            }
        }
        return builder
    }

    fun buildClient(
        baseClient: OkHttpClient,
        connectTimeoutSec: Int,
        proxyConfig: ProxyConfig,
        freshConnectionPool: Boolean = false
    ): OkHttpClient {
        val clampedTimeout = connectTimeoutSec.coerceIn(
            AppSettings.MIN_CONNECT_TIMEOUT_SEC,
            AppSettings.MAX_CONNECT_TIMEOUT_SEC
        )
        if (!proxyConfig.isEnabled && clampedTimeout == AppSettings.DEFAULT_CONNECT_TIMEOUT_SEC && !freshConnectionPool) {
            updateSocksAuthenticator(null)
            return baseClient
        }
        val builder = baseClient.newBuilder()
            .connectTimeout(clampedTimeout.toLong(), TimeUnit.SECONDS)
        if (freshConnectionPool) {
            builder.connectionPool(ConnectionPool(32, 1, TimeUnit.MINUTES))
        }
        applyProxy(builder, proxyConfig)
        return builder.build()
    }

    /**
     * Runs a lightweight HEAD (with GET fallback on HTTP 405) probe through the specified [config]
     * on [Dispatchers.IO] and reports round-trip latency or the exact error encountered.
     */
    suspend fun testProxyConnection(
        baseClient: OkHttpClient,
        config: ProxyConfig,
        probeUrl: String = DEFAULT_TEST_PROBE_URL
    ): ProxyTestResult = withContext(Dispatchers.IO) {
        if (config.isEnabled && !config.isValid) {
            return@withContext ProxyTestResult.Failure("Invalid proxy host or port")
        }

        val previousSocksConfig = activeSocksAuthConfig.get()
        val testPool = ConnectionPool(2, 15, TimeUnit.SECONDS)
        val client = baseClient.newBuilder()
            .connectionPool(testPool)
            .connectTimeout(PROXY_TEST_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(PROXY_TEST_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(PROXY_TEST_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(PROXY_TEST_TIMEOUT_SEC + 5L, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .apply {
                if (!config.isEnabled) {
                    proxy(Proxy.NO_PROXY)
                } else {
                    applyProxy(this, config)
                }
            }
            .build()

        val startNanos = System.nanoTime()
        try {
            currentCoroutineContext().ensureActive()
            val headRequest = Request.Builder()
                .url(probeUrl)
                .head()
                .header("Cache-Control", "no-cache")
                .build()

            val headCall = client.newCall(headRequest)
            val cancelHead = currentCoroutineContext().job.invokeOnCompletion { cause ->
                if (cause != null) headCall.cancel()
            }
            val headStatusCode = try {
                headCall.execute().use { response -> response.code }
            } finally {
                cancelHead.dispose()
            }

            if (headStatusCode == 405 || headStatusCode == 501) {
                currentCoroutineContext().ensureActive()
                val getRequest = Request.Builder()
                    .url(probeUrl)
                    .get()
                    .header("Range", "bytes=0-0")
                    .header("Cache-Control", "no-cache")
                    .build()
                val getCall = client.newCall(getRequest)
                val cancelGet = currentCoroutineContext().job.invokeOnCompletion { cause ->
                    if (cause != null) getCall.cancel()
                }
                val getCode = try {
                    getCall.execute().use { response -> response.code }
                } finally {
                    cancelGet.dispose()
                }
                val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
                return@withContext if (getCode in 200..399) {
                    ProxyTestResult.Success(latencyMs = latencyMs, statusCode = getCode)
                } else {
                    ProxyTestResult.Failure("HTTP $getCode")
                }
            }

            val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
            if (headStatusCode in 200..399) {
                ProxyTestResult.Success(latencyMs = latencyMs, statusCode = headStatusCode)
            } else {
                ProxyTestResult.Failure("HTTP $headStatusCode")
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            val detail = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            ProxyTestResult.Failure(detail)
        } finally {
            testPool.evictAll()
            updateSocksAuthenticator(previousSocksConfig)
        }
    }

    private fun priorResponseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}

/**
 * Thread-safe dynamic [OkHttpClient] provider that reflects the latest connect timeout,
 * [ProxyConfig], and [DohConfig] from [SettingsRepository] while caching the built client
 * across unchanged settings.
 */
class DynamicOkHttpClientProvider(
    private val baseClient: OkHttpClient,
    private val settingsRepository: SettingsRepository,
    private val dohResolver: DohDnsResolver? = null
) {
    private data class CacheKey(
        val connectTimeoutSec: Int,
        val proxyConfig: ProxyConfig,
        val dohConfig: DohConfig
    )

    private val lock = Any()

    @Volatile
    private var cachedKey: CacheKey? = null

    @Volatile
    private var cachedClient: OkHttpClient = baseClient

    fun resolveClient(): OkHttpClient {
        val settings = settingsRepository.currentSettings
        val key = CacheKey(
            connectTimeoutSec = settings.connectTimeoutSec.coerceIn(
                AppSettings.MIN_CONNECT_TIMEOUT_SEC,
                AppSettings.MAX_CONNECT_TIMEOUT_SEC
            ),
            proxyConfig = settings.proxyConfig,
            dohConfig = settings.dohConfig
        )
        if (cachedKey == key) {
            return cachedClient
        }
        synchronized(lock) {
            if (cachedKey == key) {
                return cachedClient
            }
            val previousKey = cachedKey
            val proxyChanged = previousKey?.proxyConfig != key.proxyConfig
            val dohChanged = previousKey != null && previousKey.dohConfig != key.dohConfig
            if (dohChanged) {
                dohResolver?.clearCache()
            }
            val built = ProxyOkHttpFactory.buildClient(
                baseClient = baseClient,
                connectTimeoutSec = key.connectTimeoutSec,
                proxyConfig = key.proxyConfig,
                freshConnectionPool = (proxyChanged && key.proxyConfig.isEnabled) || dohChanged
            )
            if (proxyChanged || dohChanged || (cachedClient !== baseClient && cachedClient.connectionPool !== built.connectionPool)) {
                runCatching { cachedClient.connectionPool.evictAll() }
            }
            cachedKey = key
            cachedClient = built
            return built
        }
    }
}
