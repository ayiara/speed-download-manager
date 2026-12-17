package com.sdm.speeddownloadmanager.engine.dns

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class LocalDohProxyServerTest {

    @Test
    fun connectTunnel_resolvesViaCustomDnsAndRelaysRawBytesBidirectionally() {
        val resolvedHostRef = AtomicReference<String?>(null)
        val loopback = InetAddress.getByName("127.0.0.1")

        // Local mock upstream echo server simulating an HTTPS origin behind a blocked domain
        val upstreamServer = ServerSocket(0, 10, loopback)
        val executor = Executors.newCachedThreadPool()
        val upstreamTask = executor.submit {
            upstreamServer.accept().use { s ->
                val inp = s.getInputStream()
                val out = s.getOutputStream()
                val buf = ByteArray(1024)
                val n = inp.read(buf)
                if (n > 0) {
                    val received = String(buf, 0, n, Charsets.UTF_8)
                    out.write("ECHO:$received".toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }

        val fakeDohDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                resolvedHostRef.set(hostname)
                return if (hostname == "blocked-media.example.test") {
                    listOf(loopback)
                } else {
                    throw UnknownHostException(hostname)
                }
            }
        }

        val proxy = LocalDohProxyServer(dns = fakeDohDns)
        try {
            val proxyPort = proxy.start()
            assertTrue(proxy.isRunning)
            assertTrue(proxyPort in 1..65_535)
            // Idempotent start returns same bound port
            assertEquals(proxyPort, proxy.start())

            Socket().use { client ->
                client.soTimeout = 5_000
                client.connect(InetSocketAddress(loopback, proxyPort), 3_000)

                val out = client.getOutputStream()
                val connectReq = "CONNECT blocked-media.example.test:${upstreamServer.localPort} HTTP/1.1\r\n" +
                    "Host: blocked-media.example.test:${upstreamServer.localPort}\r\n\r\n"
                out.write(connectReq.toByteArray(Charsets.ISO_8859_1))
                out.flush()

                val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
                val statusLine = reader.readLine()
                assertEquals("HTTP/1.1 200 Connection Established", statusLine)
                // Consume empty line terminating CONNECT response headers
                assertEquals("", reader.readLine())

                // Now send raw bytes through the established tunnel
                out.write("HELLO_DOH_TUNNEL".toByteArray(Charsets.UTF_8))
                out.flush()

                val echoed = reader.readLine()
                assertEquals("ECHO:HELLO_DOH_TUNNEL", echoed)
            }

            assertEquals("blocked-media.example.test", resolvedHostRef.get())
        } finally {
            proxy.stop()
            runCatching { upstreamServer.close() }
            upstreamTask.cancel(true)
            executor.shutdownNow()
        }

        assertFalse(proxy.isRunning)
        assertEquals(-1, proxy.port)
        assertEquals(0, proxy.activeSocketCount)
    }

    @Test
    fun plainHttpForwarding_rewritesOriginPathStripsProxyHeadersAndForwardsBody() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val observedRequestLine = AtomicReference<String?>(null)
        val observedProxyHeader = AtomicReference<String?>(null)
        val observedBody = AtomicReference<String?>(null)

        val originServer = ServerSocket(0, 10, loopback)
        val executor = Executors.newCachedThreadPool()
        val originTask = executor.submit {
            originServer.accept().use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                val reqLine = reader.readLine()
                observedRequestLine.set(reqLine)

                var contentLen = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Proxy-Connection:", ignoreCase = true)) {
                        observedProxyHeader.set(line)
                    } else if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLen = line.substringAfter(':').trim().toIntOrNull() ?: 0
                    }
                }
                if (contentLen > 0) {
                    val chars = CharArray(contentLen)
                    var read = 0
                    while (read < contentLen) {
                        val n = reader.read(chars, read, contentLen - read)
                        if (n == -1) break
                        read += n
                    }
                    observedBody.set(String(chars, 0, read))
                }

                val responseBody = "OK_FROM_ORIGIN"
                val httpResp = "HTTP/1.1 200 OK\r\n" +
                    "Content-Length: ${responseBody.length}\r\n" +
                    "Connection: close\r\n\r\n" +
                    responseBody
                s.getOutputStream().write(httpResp.toByteArray(Charsets.ISO_8859_1))
                s.getOutputStream().flush()
            }
        }

        val fakeDohDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                return if (hostname == "plain.example.test") listOf(loopback) else throw UnknownHostException(hostname)
            }
        }

        val proxy = LocalDohProxyServer(dns = fakeDohDns)
        val boundPort: Int
        try {
            boundPort = proxy.start()
            Socket().use { client ->
                client.soTimeout = 5_000
                client.connect(InetSocketAddress(loopback, boundPort), 3_000)

                val body = "payload=12345"
                val req = "POST http://plain.example.test:${originServer.localPort}/api/probe?k=v HTTP/1.1\r\n" +
                    "Host: plain.example.test:${originServer.localPort}\r\n" +
                    "Proxy-Connection: keep-alive\r\n" +
                    "Content-Length: ${body.length}\r\n\r\n" +
                    body
                client.getOutputStream().write(req.toByteArray(Charsets.ISO_8859_1))
                client.getOutputStream().flush()

                val fullResponse = client.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
                assertTrue("Expected HTTP 200 OK, got: $fullResponse", fullResponse.startsWith("HTTP/1.1 200 OK"))
                assertTrue("Expected response body, got: $fullResponse", fullResponse.endsWith("OK_FROM_ORIGIN"))
            }

            assertEquals("POST /api/probe?k=v HTTP/1.1", observedRequestLine.get())
            assertEquals(null, observedProxyHeader.get())
            assertEquals("payload=12345", observedBody.get())
        } finally {
            proxy.stop()
            runCatching { originServer.close() }
            originTask.cancel(true)
            executor.shutdownNow()
        }

        // Verify port is released and no longer accepting connections after stop()
        var connectSucceeded = false
        try {
            Socket().use { probe ->
                probe.connect(InetSocketAddress(loopback, boundPort), 500)
                connectSucceeded = true
            }
        } catch (_: Throwable) {
            connectSucceeded = false
        }
        assertFalse("Stopped proxy port must not accept connections", connectSucceeded)
        assertEquals(0, proxy.activeSocketCount)
    }

    @Test
    fun connectTunnel_idleTunnelClosesCleanlyAfterConfiguredIdleTimeout() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val upstreamServer = ServerSocket(0, 10, loopback)
        val executor = Executors.newCachedThreadPool()
        val upstreamSocketRef = AtomicReference<Socket?>(null)
        val upstreamTask = executor.submit {
            val accepted = upstreamServer.accept()
            upstreamSocketRef.set(accepted)
            try {
                // Simulate an idle origin holding the socket open until peer closes
                accepted.soTimeout = 5_000
                accepted.getInputStream().read()
            } catch (_: Throwable) {
                // Expected once proxy closes idle tunnel
            } finally {
                runCatching { accepted.close() }
            }
        }

        val fakeDohDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = listOf(loopback)
        }

        val proxy = LocalDohProxyServer(
            dns = fakeDohDns,
            tunnelIdleTimeoutMs = 300
        )
        try {
            val proxyPort = proxy.start()
            Socket().use { client ->
                client.soTimeout = 5_000
                client.connect(InetSocketAddress(loopback, proxyPort), 3_000)

                val out = client.getOutputStream()
                val connectReq = "CONNECT idle-stream.example.test:${upstreamServer.localPort} HTTP/1.1\r\n" +
                    "Host: idle-stream.example.test:${upstreamServer.localPort}\r\n\r\n"
                out.write(connectReq.toByteArray(Charsets.ISO_8859_1))
                out.flush()

                val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
                assertEquals("HTTP/1.1 200 Connection Established", reader.readLine())
                assertEquals("", reader.readLine())

                // Stay completely idle; proxy must tear down the tunnel after ~300ms
                val idleStartMs = System.nanoTime()
                val nextByte = client.getInputStream().read()
                val elapsedMs = (System.nanoTime() - idleStartMs) / 1_000_000L

                assertEquals("Expected EOF when proxy closes idle CONNECT tunnel", -1, nextByte)
                assertTrue("Expected idle close around 300ms, got ${elapsedMs}ms", elapsedMs in 150L..2_500L)
            }

            // Wait briefly for proxy worker thread finally blocks to unregister both sockets
            val deadline = System.currentTimeMillis() + 2_000L
            while (proxy.activeSocketCount > 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(25L)
            }
            assertEquals("Expected zero active sockets after idle tunnel timeout", 0, proxy.activeSocketCount)
        } finally {
            proxy.stop()
            runCatching { upstreamSocketRef.get()?.close() }
            runCatching { upstreamServer.close() }
            upstreamTask.cancel(true)
            executor.shutdownNow()
        }
    }
}
