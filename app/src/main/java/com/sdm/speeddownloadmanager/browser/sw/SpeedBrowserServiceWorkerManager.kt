package com.sdm.speeddownloadmanager.browser.sw

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewFeature
import com.sdm.speeddownloadmanager.util.AppLog
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Feature-guarded, idempotent singleton managing [ServiceWorkerControllerCompat] for Speed Browser.
 *
 * - Verifies both `SERVICE_WORKER_BASIC_USAGE` and `SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST`
 *   before touching `ServiceWorkerControllerCompat`.
 * - Wraps `shouldInterceptRequest` in a defensive `try / catch (Throwable)` so no WebView/OEM
 *   edge case can ever crash the app.
 */
object SpeedBrowserServiceWorkerManager {

    private const val TAG = "SDM_SW_MGR"

    val tabRegistry: BrowserTabRegistry = BrowserTabRegistry()

    private val initialized = AtomicBoolean(false)
    private val activeHandlerRef = AtomicReference<ServiceWorkerInterceptHandler?>(null)

    fun isSupported(): Boolean {
        return runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
        }.getOrDefault(false)
    }

    fun isInitialized(): Boolean = initialized.get()

    fun attachHandler(handler: ServiceWorkerInterceptHandler) {
        activeHandlerRef.set(handler)
    }

    fun detachHandler(handler: ServiceWorkerInterceptHandler) {
        activeHandlerRef.compareAndSet(handler, null)
    }

    /**
     * Idempotently registers Speed Browser's [ServiceWorkerClientCompat]. Safe to call repeatedly
     * from any lifecycle point (returns `true` if supported and registered).
     */
    fun ensureInitialized(context: Context): Boolean {
        // Anchor applicationContext defensively
        context.applicationContext
        val supported = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
        }.getOrDefault(false)
        if (!supported) {
            AppLog.d(TAG, "ServiceWorkerControllerCompat interception unsupported on this WebView")
            return false
        }
        if (!initialized.compareAndSet(false, true)) {
            return true
        }

        return try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) ||
                !WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
            ) {
                initialized.set(false)
                return false
            }
            val controller = ServiceWorkerControllerCompat.getInstance()
            controller.setServiceWorkerClient(
                object : ServiceWorkerClientCompat() {
                    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                        return try {
                            val handler = activeHandlerRef.get() ?: return null
                            val reqUrl = request.url?.toString() ?: return null
                            handler.handleIntercept(
                                ServiceWorkerRequestData(
                                    url = reqUrl,
                                    method = request.method,
                                    requestHeaders = request.requestHeaders ?: emptyMap(),
                                    isForMainFrame = request.isForMainFrame
                                )
                            )
                        } catch (t: Throwable) {
                            AppLog.w(TAG, "Defensive catch in SW shouldInterceptRequest: ${t.message}")
                            null
                        }
                    }
                }
            )
            AppLog.d(TAG, "ServiceWorkerControllerCompat initialized successfully")
            true
        } catch (t: Throwable) {
            initialized.set(false)
            AppLog.w(TAG, "Failed to initialize ServiceWorkerControllerCompat: ${t.message}")
            false
        }
    }
}
