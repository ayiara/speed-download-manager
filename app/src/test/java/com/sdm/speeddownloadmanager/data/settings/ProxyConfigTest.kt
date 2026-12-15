package com.sdm.speeddownloadmanager.data.settings

import com.sdm.speeddownloadmanager.engine.ProxyOkHttpFactory
import com.sdm.speeddownloadmanager.engine.ProxyTestResult
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ProxyConfigTest {

    @Test
    fun noneProxy_isAlwaysValidAndReturnsNoProxy() {
        val cfg = ProxyConfig(type = ProxyType.NONE, host = "", port = 0)
        assertFalse(cfg.isEnabled)
        assertTrue(cfg.isValid)
        assertNull(cfg.validate())
        assertEquals(Proxy.NO_PROXY, cfg.toJavaProxy())

        val client = ProxyOkHttpFactory.applyProxy(OkHttpClient.Builder(), cfg).build()
        assertNull(client.proxy)
    }

    @Test
    fun httpProxy_validatesHostAndPortAndBuildsJavaHttpProxy() {
        val valid = ProxyConfig(
            type = ProxyType.HTTP,
            host = "proxy.example.com",
            port = 8080,
            username = "alice",
            password = "secret"
        )
        assertTrue(valid.isEnabled)
        assertTrue(valid.isHostValid)
        assertTrue(valid.isPortValid)
        assertTrue(valid.isValid)
        assertTrue(valid.hasCredentials)
        assertNull(valid.validate())

        val proxy = valid.toJavaProxy()
        assertNotNull(proxy)
        assertEquals(Proxy.Type.HTTP, proxy!!.type())
        val addr = proxy.address() as InetSocketAddress
        assertEquals("proxy.example.com", addr.hostString)
        assertEquals(8080, addr.port)

        val client = ProxyOkHttpFactory.applyProxy(OkHttpClient.Builder(), valid).build()
        assertEquals(proxy, client.proxy)
    }

    @Test
    fun httpProxyAuthenticator_buildsBasicCredentialsAndPreventsRetryLoops() {
        val cfg = ProxyConfig(
            type = ProxyType.HTTP,
            host = "127.0.0.1",
            port = 8080,
            username = "alice",
            password = "s3cr3t!Password"
        )
        val client = ProxyOkHttpFactory.applyProxy(OkHttpClient.Builder(), cfg).build()

        val initialRequest = Request.Builder().url("http://example.com/probe").build()
        val challenge407 = Response.Builder()
            .request(initialRequest)
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .header("Proxy-Authenticate", "Basic realm=\"SDM\"")
            .build()

        val authenticatedRequest = client.proxyAuthenticator.authenticate(null, challenge407)
        assertNotNull("Expected Proxy-Authenticator to return authenticated request", authenticatedRequest)
        assertEquals(
            Credentials.basic("alice", "s3cr3t!Password"),
            authenticatedRequest!!.header("Proxy-Authorization")
        )

        // Second 407 with Proxy-Authorization already present must return null to avoid infinite loops
        val secondChallenge = Response.Builder()
            .request(authenticatedRequest)
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .priorResponse(challenge407)
            .build()
        assertNull(
            "Authenticator must stop retrying after Proxy-Authorization was already rejected",
            client.proxyAuthenticator.authenticate(null, secondChallenge)
        )
    }

    @Test
    fun testProxyConnection_executesAuthenticatedChallengeAgainstLoopbackProxyStub() = runBlocking {
        val receivedAuthHeader = AtomicReference<String?>(null)
        val requestCount = AtomicInteger(0)
        val expectedCred = Credentials.basic("proxyuser", "proxypass")

        val serverSocket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newCachedThreadPool()
        val serverTask = executor.submit {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: Throwable) {
                    break
                }
                executor.submit {
                    socket.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                        val requestLine = reader.readLine() ?: return@use
                        if (requestLine.isBlank()) return@use
                        var proxyAuth: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Proxy-Authorization:", ignoreCase = true)) {
                                proxyAuth = line.substringAfter(':').trim()
                            }
                        }
                        requestCount.incrementAndGet()
                        val out = s.getOutputStream()
                        if (proxyAuth == null) {
                            val resp = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                                "Proxy-Authenticate: Basic realm=\"LocalStub\"\r\n" +
                                "Content-Length: 0\r\n" +
                                "Connection: close\r\n\r\n"
                            out.write(resp.toByteArray(Charsets.ISO_8859_1))
                        } else {
                            receivedAuthHeader.set(proxyAuth)
                            val resp = "HTTP/1.1 204 No Content\r\n" +
                                "Content-Length: 0\r\n" +
                                "Connection: close\r\n\r\n"
                            out.write(resp.toByteArray(Charsets.ISO_8859_1))
                        }
                        out.flush()
                    }
                }
            }
        }

        try {
            val cfg = ProxyConfig(
                type = ProxyType.HTTP,
                host = "127.0.0.1",
                port = serverSocket.localPort,
                username = "proxyuser",
                password = "proxypass"
            )
            val result = ProxyOkHttpFactory.testProxyConnection(
                baseClient = OkHttpClient(),
                config = cfg,
                probeUrl = "http://connectivitycheck.local.test/generate_204"
            )
            assertTrue("Expected ProxyTestResult.Success, got $result", result is ProxyTestResult.Success)
            val success = result as ProxyTestResult.Success
            assertEquals(204, success.statusCode)
            assertTrue("Expected positive latency, got ${success.latencyMs}", success.latencyMs >= 1L)
            assertEquals(expectedCred, receivedAuthHeader.get())
            assertTrue("Expected at least 2 proxy requests (407 challenge + authenticated retry)", requestCount.get() >= 2)
        } finally {
            runCatching { serverSocket.close() }
            serverTask.cancel(true)
            executor.shutdownNow()
        }
    }

    @Test
    fun socks5Proxy_buildsJavaSocksProxyForValidHostAndPort() {
        val valid = ProxyConfig(
            type = ProxyType.SOCKS5,
            host = "127.0.0.1",
            port = 1080
        )
        assertTrue(valid.isValid)
        assertFalse(valid.hasCredentials)

        val proxy = valid.toJavaProxy()
        assertNotNull(proxy)
        assertEquals(Proxy.Type.SOCKS, proxy!!.type())
        val addr = proxy.address() as InetSocketAddress
        assertEquals("127.0.0.1", addr.hostString)
        assertEquals(1080, addr.port)

        val client = ProxyOkHttpFactory.applyProxy(OkHttpClient.Builder(), valid).build()
        assertEquals(proxy, client.proxy)
    }

    @Test
    fun invalidHostOrPort_failsValidationAndReturnsNullProxy() {
        val blankHost = ProxyConfig(type = ProxyType.HTTP, host = "   ", port = 8080)
        assertFalse(blankHost.isHostValid)
        assertFalse(blankHost.isValid)
        assertEquals(ProxyValidationError.INVALID_HOST, blankHost.validate())
        assertNull(blankHost.toJavaProxy())

        val emptyHost = ProxyConfig(type = ProxyType.SOCKS5, host = "", port = 1080)
        assertFalse(emptyHost.isHostValid)
        assertEquals(ProxyValidationError.INVALID_HOST, emptyHost.validate())
        assertNull(emptyHost.toJavaProxy())

        val schemeInHost = ProxyConfig(type = ProxyType.HTTP, host = "http://127.0.0.1", port = 8080)
        assertFalse(schemeInHost.isHostValid)
        assertNull(schemeInHost.toJavaProxy())

        val hostWithPort = ProxyConfig(type = ProxyType.HTTP, host = "127.0.0.1:8080", port = 8080)
        assertFalse(hostWithPort.isHostValid)

        val hostWithCrLf = ProxyConfig(type = ProxyType.HTTP, host = "proxy.com\r\n", port = 8080)
        assertFalse(hostWithCrLf.isHostValid)

        val negativePort = ProxyConfig(type = ProxyType.HTTP, host = "127.0.0.1", port = -1)
        assertFalse(negativePort.isPortValid)
        assertEquals(ProxyValidationError.INVALID_PORT, negativePort.validate())
        assertNull(negativePort.toJavaProxy())

        val zeroPort = ProxyConfig(type = ProxyType.SOCKS5, host = "127.0.0.1", port = 0)
        assertFalse(zeroPort.isPortValid)
        assertEquals(ProxyValidationError.INVALID_PORT, zeroPort.validate())
        assertNull(zeroPort.toJavaProxy())

        val overflowPort = ProxyConfig(type = ProxyType.HTTP, host = "127.0.0.1", port = 65536)
        assertFalse(overflowPort.isPortValid)
        assertEquals(ProxyValidationError.INVALID_PORT, overflowPort.validate())
        assertNull(overflowPort.toJavaProxy())

        val hugePort = ProxyConfig(type = ProxyType.HTTP, host = "127.0.0.1", port = 70000)
        assertFalse(hugePort.isPortValid)
        assertEquals(ProxyValidationError.INVALID_PORT, hugePort.validate())
        assertNull(hugePort.toJavaProxy())

        val boundaryLow = ProxyConfig(type = ProxyType.HTTP, host = "127.0.0.1", port = 1)
        val boundaryHigh = ProxyConfig(type = ProxyType.SOCKS5, host = "[::1]", port = 65535)
        assertTrue(boundaryLow.isValid)
        assertTrue(boundaryHigh.isValid)
    }
}
