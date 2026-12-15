package com.sdm.speeddownloadmanager.browser.adblock

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AdBlockFilterManagerTest {

    private lateinit var app: Application
    private lateinit var tempListsDir: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        tempListsDir = File(app.filesDir, "test_adblock_lists_${System.nanoTime()}").apply {
            mkdirs()
        }
        AdBlocker.clearCustomFilterRules()
        AdBlocker.updateWhitelistedDomains(emptySet())
    }

    @After
    fun tearDown() {
        AdBlocker.clearCustomFilterRules()
        AdBlocker.updateWhitelistedDomains(emptySet())
        tempListsDir.deleteRecursively()
    }

    @Test
    fun ruleParser_parsesDomainHostsExceptionsAndIgnoresCommentsAndCosmetic() {
        val filterContent = """
            [Adblock Plus 2.0]
            ! Title: Test Filter List
            # Standard hosts comment
            
            ||ads.example.com^
            ||metrics.partner.io^${'$'}third-party
            @@||safe.ads.example.com^
            0.0.0.0 tracker.example.net
            127.0.0.1 telemetry.example.org # inline comment
            0.0.0.0 localhost
            127.0.0.1 localhost.localdomain
            example.com##.ad-banner
            example.com#@#.safe-banner
            ||path-only.example.com/ads/banner.js
        """.trimIndent()

        val parsed = AdBlockRuleParser.parse(filterContent)

        assertEquals(
            setOf(
                "ads.example.com",
                "metrics.partner.io",
                "tracker.example.net",
                "telemetry.example.org"
            ),
            parsed.blockedDomains
        )
        assertEquals(setOf("safe.ads.example.com"), parsed.exceptionDomains)
        assertEquals(5, parsed.totalRuleCount)
    }

    @Test
    fun subdomainMatchingAndExceptionPrecedence_workInAdBlocker() {
        val parsed = AdBlockRuleParser.parse(
            """
            ||ads.example.com^
            0.0.0.0 tracker.example.net
            @@||safe.ads.example.com^
            @@||doubleclick.net^
            """.trimIndent()
        )
        AdBlocker.updateCustomFilterRules(
            blockedDomains = parsed.blockedDomains,
            exceptionDomains = parsed.exceptionDomains
        )

        // Direct & subdomain blocking
        assertTrue(AdBlocker.shouldBlockResource("https://ads.example.com/script.js"))
        assertTrue(AdBlocker.shouldBlockResource("https://sub.deep.ads.example.com/pixel.gif"))
        assertTrue(AdBlocker.shouldBlockResource("https://a.tracker.example.net/collect"))

        // Non-matching domain stays allowed
        assertFalse(AdBlocker.shouldBlockResource("https://example.com/app.js"))

        // Exception rule takes precedence over custom block rule
        assertFalse(AdBlocker.shouldBlockResource("https://safe.ads.example.com/ok.js"))
        assertFalse(AdBlocker.shouldBlockResource("https://cdn.safe.ads.example.com/ok.js"))

        // Exception rule also takes precedence over built-in AD_HOSTS
        assertFalse(AdBlocker.shouldBlockResource("https://stats.doubleclick.net/beacon.js"))
    }

    @Test
    fun perSiteWhitelist_bypassesAdBlockOnWhitelistedHostOnly() {
        AdBlocker.updateCustomFilterRules(
            blockedDomains = setOf("ads.custom-network.test"),
            exceptionDomains = emptySet()
        )
        AdBlocker.updateWhitelistedDomains(setOf("trusted-news.example.com"))

        val adUrl = "https://cdn.ads.custom-network.test/banner.js"
        val builtInAdUrl = "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"

        // Whitelisted host & subdomains bypass AdBlock completely
        assertFalse(
            AdBlocker.shouldBlockResource(adUrl, pageUrl = "https://trusted-news.example.com/article/1")
        )
        assertFalse(
            AdBlocker.shouldBlockResource(builtInAdUrl, pageUrl = "https://www.trusted-news.example.com/home")
        )
        assertFalse(
            AdBlocker.shouldBlockResource(adUrl, pageUrl = "https://m.trusted-news.example.com/story")
        )

        // Non-whitelisted site still blocks both custom and built-in ads
        assertTrue(
            AdBlocker.shouldBlockResource(adUrl, pageUrl = "https://other-site.example.org/")
        )
        assertTrue(
            AdBlocker.shouldBlockResource(builtInAdUrl, pageUrl = "https://other-site.example.org/")
        )
    }

    @Test
    fun filterManager_addsTogglesDeletesSubscriptionsAndEnforcesSizeCap() = runTest {
        val settingsRepo = SettingsRepository(app)
        val filterBody = """
            ! Custom test list
            ||custom-ad.test^
            0.0.0.0 custom-tracker.test
            @@||allowed.custom-ad.test^
        """.trimIndent()

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.contains("oversized")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Length", (AdBlockFilterManager.MAX_FILTER_LIST_BYTES + 1024L).toString())
                        .body("x".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(filterBody.toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        val manager = AdBlockFilterManager(
            context = app,
            settingsRepository = settingsRepo,
            clientProvider = { fakeClient },
            listsDir = tempListsDir
        )

        // Oversized (> 5 MB) filter list must be rejected safely
        val oversizedResult = manager.addSubscription(
            name = "Too Big",
            url = "https://filters.example.com/oversized.txt"
        )
        assertTrue(oversizedResult is SubscriptionOperationResult.Failure)

        // Valid filter list downloads, caches, parses, and activates rules
        val addResult = manager.addSubscription(
            name = "My List",
            url = "https://filters.example.com/list.txt"
        )
        assertTrue(addResult is SubscriptionOperationResult.Success)
        val sub = (addResult as SubscriptionOperationResult.Success).subscription
        assertEquals(3, sub.ruleCount)
        assertTrue(File(tempListsDir, "${sub.id}.txt").exists())

        assertTrue(AdBlocker.shouldBlockResource("https://sub.custom-ad.test/a.js"))
        assertTrue(AdBlocker.shouldBlockResource("https://custom-tracker.test/pixel"))
        assertFalse(AdBlocker.shouldBlockResource("https://allowed.custom-ad.test/a.js"))

        // Disabling subscription removes its active rules without deleting cache
        manager.setSubscriptionEnabled(sub.id, enabled = false)
        assertFalse(AdBlocker.shouldBlockResource("https://sub.custom-ad.test/a.js"))

        // Re-enabling restores rules from cache
        manager.setSubscriptionEnabled(sub.id, enabled = true)
        assertTrue(AdBlocker.shouldBlockResource("https://sub.custom-ad.test/a.js"))

        // Deleting removes both cache file and active rules
        manager.deleteSubscription(sub.id)
        assertFalse(File(tempListsDir, "${sub.id}.txt").exists())
        assertFalse(AdBlocker.shouldBlockResource("https://sub.custom-ad.test/a.js"))
    }

    @Test
    fun filterManager_httpErrorAndStreamingOverflow_doNotCorruptExistingCachedRules() = kotlinx.coroutines.runBlocking {
        val settingsRepo = SettingsRepository(app)
        val mode = java.util.concurrent.atomic.AtomicReference("valid")

        val validBody = """
            ! Initial valid filter list
            ||cached-ad.example.com^
            0.0.0.0 cached-tracker.example.com
        """.trimIndent()

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                when (mode.get()) {
                    "valid" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(validBody.toResponseBody("text/plain".toMediaType()))
                        .build()
                    "http_500" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(500)
                        .message("Internal Server Error")
                        .body("server error".toResponseBody("text/plain".toMediaType()))
                        .build()
                    else -> {
                        // Oversized streaming payload without Content-Length header
                        val oversizedBytes = ByteArray((AdBlockFilterManager.MAX_FILTER_LIST_BYTES + 4096L).toInt()) { 'a'.code.toByte() }
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(oversizedBytes.toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                }
            }
            .build()

        val manager = AdBlockFilterManager(
            context = app,
            settingsRepository = settingsRepo,
            clientProvider = { fakeClient },
            listsDir = tempListsDir
        )

        try {
            val added = manager.addSubscription("Stable List", "https://filters.example.com/stable.txt")
            assertTrue(added is SubscriptionOperationResult.Success)
            val sub = (added as SubscriptionOperationResult.Success).subscription
            val cacheFile = File(tempListsDir, "${sub.id}.txt")
            assertTrue(cacheFile.exists())
            assertTrue(AdBlocker.shouldBlockResource("https://sub.cached-ad.example.com/banner.js"))

            // 1. Remote server returns HTTP 500 during refresh -> failure returned, cached rules untouched
            mode.set("http_500")
            val httpErrResult = manager.refreshSubscription(sub.id)
            assertTrue("Expected Failure on HTTP 500, got $httpErrResult", httpErrResult is SubscriptionOperationResult.Failure)
            assertEquals(validBody, cacheFile.readText())
            assertTrue(AdBlocker.shouldBlockResource("https://sub.cached-ad.example.com/banner.js"))

            // 2. Remote server streams > 5 MB body without Content-Length -> failure returned, cached rules untouched
            mode.set("stream_overflow")
            val overflowResult = manager.refreshSubscription(sub.id)
            assertTrue("Expected Failure on >5MB stream, got $overflowResult", overflowResult is SubscriptionOperationResult.Failure)
            assertEquals(validBody, cacheFile.readText())
            assertTrue(AdBlocker.shouldBlockResource("https://sub.cached-ad.example.com/banner.js"))

            // 3. Rapid back-to-back manual rule additions must not clobber earlier writes
            val addedBlockRule = manager.addManualRule("||manual-only.example.test^")
            val addedAllowRule = manager.addManualRule("@@||safe.manual-only.example.test^")
            assertEquals("||manual-only.example.test^", addedBlockRule)
            assertEquals("@@||safe.manual-only.example.test^", addedAllowRule)
            assertTrue(AdBlocker.shouldBlockResource("https://ads.manual-only.example.test/x.js"))
            assertFalse(AdBlocker.shouldBlockResource("https://safe.manual-only.example.test/ok.js"))
            manager.removeManualRule("||manual-only.example.test^")
            manager.removeManualRule("@@||safe.manual-only.example.test^")
            assertFalse(AdBlocker.shouldBlockResource("https://ads.manual-only.example.test/x.js"))
        } finally {
            settingsRepo.setAdBlockerSubscriptions(emptyList())
            settingsRepo.setAdBlockerManualRules(emptyList())
        }
    }
}
