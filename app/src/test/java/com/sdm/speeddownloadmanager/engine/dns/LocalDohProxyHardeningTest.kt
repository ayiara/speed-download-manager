package com.sdm.speeddownloadmanager.engine.dns

import okhttp3.Dns
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

class LocalDohProxyHardeningTest {

    @Test
    fun isBlockedLocalOrPrivateAddress_blocksLoopbackPrivateLinkLocalAndAllowsPublic() {
        assertTrue(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("10.0.0.1")))
        assertTrue(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("172.16.0.1")))
        assertTrue(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("192.168.1.1")))
        assertTrue(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("169.254.169.254")))
        assertTrue(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("0.0.0.0")))
        assertTrue(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("::1")))
        assertTrue(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("fc00::1")))

        assertFalse(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("1.1.1.1")))
        assertFalse(LocalDohProxyServer.isBlockedLocalOrPrivateAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun blockLocalUpstreams_rejectsLoopbackTargetWithBadGateway() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val accepted = AtomicBoolean(false)
        val localServer = ServerSocket(0, 5, loopback)
        val acceptThread = Thread {
            runCatching {
                localServer.accept().use {
                    accepted.set(true)
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        val fakeDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = listOf(loopback)
        }

        val proxy = LocalDohProxyServer(
            dns = fakeDns,
            blockLocalUpstreams = true
        )
        try {
            val port = proxy.start()
            Socket().use { client ->
                client.soTimeout = 3_000
                client.connect(InetSocketAddress(loopback, port), 2_000)
                val out = client.getOutputStream()
                val req = "CONNECT internal.test:${localServer.localPort} HTTP/1.1\r\n" +
                    "Host: internal.test:${localServer.localPort}\r\n\r\n"
                out.write(req.toByteArray(Charsets.ISO_8859_1))
                out.flush()

                val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
                val statusLine = reader.readLine().orEmpty()
                assertTrue("Expected 502 Bad Gateway, got: $statusLine", statusLine.startsWith("HTTP/1.1 502"))
            }
            assertFalse("Local server must never receive a connection when SSRF guard is enabled", accepted.get())
        } finally {
            proxy.stop()
            runCatching { localServer.close() }
            runCatching { acceptThread.join(300L) }
        }
    }
}
