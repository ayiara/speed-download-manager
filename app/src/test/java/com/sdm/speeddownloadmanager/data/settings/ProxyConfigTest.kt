package com.sdm.speeddownloadmanager.data.settings

import com.sdm.speeddownloadmanager.engine.ProxyOkHttpFactory
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy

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

        val schemeInHost = ProxyConfig(type = ProxyType.HTTP, host = "http://127.0.0.1", port = 8080)
        assertFalse(schemeInHost.isHostValid)
        assertNull(schemeInHost.toJavaProxy())

        val hostWithPort = ProxyConfig(type = ProxyType.HTTP, host = "127.0.0.1:8080", port = 8080)
        assertFalse(hostWithPort.isHostValid)

        val hostWithCrLf = ProxyConfig(type = ProxyType.HTTP, host = "proxy.com\r\n", port = 8080)
        assertFalse(hostWithCrLf.isHostValid)

        val zeroPort = ProxyConfig(type = ProxyType.SOCKS5, host = "127.0.0.1", port = 0)
        assertFalse(zeroPort.isPortValid)
        assertEquals(ProxyValidationError.INVALID_PORT, zeroPort.validate())
        assertNull(zeroPort.toJavaProxy())

        val overflowPort = ProxyConfig(type = ProxyType.HTTP, host = "127.0.0.1", port = 65536)
        assertFalse(overflowPort.isPortValid)
        assertEquals(ProxyValidationError.INVALID_PORT, overflowPort.validate())
        assertNull(overflowPort.toJavaProxy())

        val boundaryLow = ProxyConfig(type = ProxyType.HTTP, host = "127.0.0.1", port = 1)
        val boundaryHigh = ProxyConfig(type = ProxyType.SOCKS5, host = "[::1]", port = 65535)
        assertTrue(boundaryLow.isValid)
        assertTrue(boundaryHigh.isValid)
    }
}
