package com.sdm.speeddownloadmanager.engine

import android.app.Application
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CrossDomainCookieStripInterceptorTest {

    @Test
    fun shouldStripSensitiveHeaders_retainsSameRegistrableDomainAndStripsCrossDomain() {
        // Same host -> keep
        assertFalse(
            CrossDomainCookieStripInterceptor.shouldStripSensitiveHeaders(
                "https://files.example.com/a".toHttpUrl(),
                "https://files.example.com/b".toHttpUrl()
            )
        )
        // Different subdomain of same registrable domain -> keep
        assertFalse(
            CrossDomainCookieStripInterceptor.shouldStripSensitiveHeaders(
                "https://auth.example.com/download".toHttpUrl(),
                "https://cdn-01.example.com/payload.bin".toHttpUrl()
            )
        )
        // Second-level TLD subdomain (co.id) -> keep
        assertFalse(
            CrossDomainCookieStripInterceptor.shouldStripSensitiveHeaders(
                "https://portal.kampus.co.id/file".toHttpUrl(),
                "https://cdn.kampus.co.id/file.pdf".toHttpUrl()
            )
        )

        // Different registrable domain -> strip
        assertTrue(
            CrossDomainCookieStripInterceptor.shouldStripSensitiveHeaders(
                "https://auth.example.com/download".toHttpUrl(),
                "https://storage.thirdparty-cdn.net/payload.bin".toHttpUrl()
            )
        )
        // Different second-level TLD domain -> strip
        assertTrue(
            CrossDomainCookieStripInterceptor.shouldStripSensitiveHeaders(
                "https://site-a.co.id/file".toHttpUrl(),
                "https://site-b.co.id/file".toHttpUrl()
            )
        )
        assertTrue(
            CrossDomainCookieStripInterceptor.shouldStripCookie(
                "https://site-a.co.id/file".toHttpUrl(),
                "https://site-b.co.id/file".toHttpUrl()
            )
        )

        // TikTok sibling CDN domains -> preserve Cookie across 302 CDN hops, strip Authorization
        assertFalse(
            CrossDomainCookieStripInterceptor.shouldStripCookie(
                "https://v16-webapp-prime.tiktok.com/video.mp4".toHttpUrl(),
                "https://v16m-default.tiktokcdn.com/video.mp4".toHttpUrl()
            )
        )
        assertFalse(
            CrossDomainCookieStripInterceptor.shouldStripCookie(
                "https://v16-webapp-prime.tiktokv.com/video.mp4".toHttpUrl(),
                "https://pull-f5.byteoversea.com/video.mp4".toHttpUrl()
            )
        )
        assertTrue(
            CrossDomainCookieStripInterceptor.shouldStripSensitiveHeaders(
                "https://v16-webapp-prime.tiktok.com/video.mp4".toHttpUrl(),
                "https://v16m-default.tiktokcdn.com/video.mp4".toHttpUrl()
            )
        )
    }

    @Test
    fun okHttpRedirect_stripsCookieAndAuthorizationAcrossDomains_butKeepsOnSameRegistrableSubdomain() {
        val capturedRequests = CopyOnWriteArrayList<CapturedHttpRequest>()
        val serverSocket = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        val port = serverSocket.localPort
        val serverReady = CountDownLatch(1)

        val serverThread = thread(isDaemon = true) {
            serverReady.countDown()
            try {
                repeat(6) {
                    val socket = serverSocket.accept()
                    socket.use { client ->
                        val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                        val requestLine = reader.readLine() ?: return@use
                        val path = requestLine.split(" ").getOrElse(1) { "/" }
                        val headers = mutableMapOf<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                headers[line.substring(0, idx).trim().lowercase()] =
                                    line.substring(idx + 1).trim()
                            }
                        }
                        capturedRequests.add(CapturedHttpRequest(path = path, headers = headers))

                        val out = client.getOutputStream()
                        val responseBytes = when (path) {
                            "/to-thirdparty" -> (
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: http://cdn.thirdparty.net:$port/final-thirdparty\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(StandardCharsets.UTF_8)
                            "/to-subdomain" -> (
                                "HTTP/1.1 307 Temporary Redirect\r\n" +
                                    "Location: http://cdn.example.com:$port/final-subdomain\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(StandardCharsets.UTF_8)
                            "/to-tiktok-cdn" -> (
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: http://v16m-default.tiktokcdn.com:$port/final-tiktok-cdn\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(StandardCharsets.UTF_8)
                            else -> (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: 2\r\n" +
                                    "Connection: close\r\n\r\nOK"
                                ).toByteArray(StandardCharsets.UTF_8)
                        }
                        out.write(responseBytes)
                        out.flush()
                    }
                }
            } catch (_: Exception) {
                // Server socket closed on teardown
            }
        }

        try {
            assertTrue(serverReady.await(3, TimeUnit.SECONDS))

            val loopbackDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getLoopbackAddress())
            }
            val client = OkHttpClient.Builder()
                .dns(loopbackDns)
                .followRedirects(true)
                .addNetworkInterceptor(CrossDomainCookieStripInterceptor())
                .build()

            // 1. Cross-domain 302 redirect: Cookie & Authorization MUST be stripped on thirdparty.net
            val crossDomainReq = Request.Builder()
                .url("http://origin.example.com:$port/to-thirdparty")
                .header("Cookie", "session=secret-token-123")
                .header("Authorization", "Bearer top-secret")
                .build()
            client.newCall(crossDomainReq).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("OK", resp.body?.string())
            }

            // 2. Same registrable domain subdomain 307 redirect: Cookie MUST be retained on cdn.example.com
            val sameDomainReq = Request.Builder()
                .url("http://origin.example.com:$port/to-subdomain")
                .header("Cookie", "session=secret-token-123")
                .header("Authorization", "Bearer top-secret")
                .build()
            client.newCall(sameDomainReq).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("OK", resp.body?.string())
            }

            // 3. TikTok CDN-family 302 redirect: Cookie survives the hop, Authorization does not.
            val tiktokCdnReq = Request.Builder()
                .url("http://v16-webapp-prime.tiktok.com:$port/to-tiktok-cdn")
                .header("Cookie", "ttwid=session-cookie")
                .header("Authorization", "Bearer tiktok-secret")
                .header("Referer", "https://www.tiktok.com/")
                .header("User-Agent", "Mozilla/5.0 TikTokTest")
                .build()
            client.newCall(tiktokCdnReq).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("OK", resp.body?.string())
            }

            val reqToOriginCross = capturedRequests.first { it.path == "/to-thirdparty" }
            assertEquals("session=secret-token-123", reqToOriginCross.headers["cookie"])
            assertEquals("Bearer top-secret", reqToOriginCross.headers["authorization"])

            val reqToThirdParty = capturedRequests.first { it.path == "/final-thirdparty" }
            assertNull("Cookie MUST be stripped on cross-domain redirect", reqToThirdParty.headers["cookie"])
            assertNull("Authorization MUST be stripped on cross-domain redirect", reqToThirdParty.headers["authorization"])

            val reqToSubdomain = capturedRequests.first { it.path == "/final-subdomain" }
            assertEquals("Cookie MUST be preserved for same-registrable-domain subdomain", "session=secret-token-123", reqToSubdomain.headers["cookie"])

            val reqToTikTokCdn = capturedRequests.first { it.path == "/final-tiktok-cdn" }
            assertEquals(
                "TikTok session cookie MUST be preserved across TikTok CDN sibling domains",
                "ttwid=session-cookie",
                reqToTikTokCdn.headers["cookie"]
            )
            assertNull(
                "Authorization MUST still be stripped across TikTok CDN sibling domains",
                reqToTikTokCdn.headers["authorization"]
            )
            assertEquals("https://www.tiktok.com/", reqToTikTokCdn.headers["referer"])
            assertEquals("Mozilla/5.0 TikTokTest", reqToTikTokCdn.headers["user-agent"])
        } finally {
            runCatching { serverSocket.close() }
            serverThread.join(1_000L)
        }
    }

    private data class CapturedHttpRequest(
        val path: String,
        val headers: Map<String, String>
    )
}
