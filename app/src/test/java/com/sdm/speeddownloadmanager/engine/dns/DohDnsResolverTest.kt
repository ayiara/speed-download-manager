package com.sdm.speeddownloadmanager.engine.dns

import com.sdm.speeddownloadmanager.data.settings.DohConfig
import com.sdm.speeddownloadmanager.data.settings.DohMode
import okhttp3.Dns
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DohDnsResolverTest {

    @Test
    fun encodeQuery_producesValidRfc8484WireMessageForAAndAaaa() {
        val queryA = DnsWireCodec.encodeQuery("media.example.com", DnsWireCodec.TYPE_A)
        // Header: ID=0x0000, Flags=0x0100 (RD=1), QDCOUNT=1, AN=0, NS=0, AR=0
        assertEquals(0x00, queryA[0].toInt() and 0xFF)
        assertEquals(0x00, queryA[1].toInt() and 0xFF)
        assertEquals(0x01, queryA[2].toInt() and 0xFF)
        assertEquals(0x00, queryA[3].toInt() and 0xFF)
        assertEquals(0x00, queryA[4].toInt() and 0xFF)
        assertEquals(0x01, queryA[5].toInt() and 0xFF)

        val (decodedName, afterName) = DnsWireCodec.readName(queryA, 12)
        assertEquals("media.example.com", decodedName)
        // QTYPE = 1 (A), QCLASS = 1 (IN)
        val qtype = ((queryA[afterName].toInt() and 0xFF) shl 8) or (queryA[afterName + 1].toInt() and 0xFF)
        val qclass = ((queryA[afterName + 2].toInt() and 0xFF) shl 8) or (queryA[afterName + 3].toInt() and 0xFF)
        assertEquals(DnsWireCodec.TYPE_A, qtype)
        assertEquals(DnsWireCodec.CLASS_IN, qclass)
        assertEquals(afterName + 4, queryA.size)

        val queryAaaa = DnsWireCodec.encodeQuery("media.example.com.", DnsWireCodec.TYPE_AAAA)
        val (decodedAaaaName, afterAaaaName) = DnsWireCodec.readName(queryAaaa, 12)
        assertEquals("media.example.com", decodedAaaaName)
        val aaaaType = ((queryAaaa[afterAaaaName].toInt() and 0xFF) shl 8) or
            (queryAaaa[afterAaaaName + 1].toInt() and 0xFF)
        assertEquals(DnsWireCodec.TYPE_AAAA, aaaaType)
    }

    @Test
    fun decodeResponse_parsesIpv4Ipv6CompressedPointersAndNxdomain() {
        // 1. IPv4 A record with standard 0xC00C name compression pointer
        val aPacket = buildDnsResponse(
            hostname = "cdn.example.org",
            qtype = DnsWireCodec.TYPE_A,
            rcode = DnsWireCodec.RCODE_NOERROR,
            answers = listOf(
                TestAnswer(type = DnsWireCodec.TYPE_A, ttlSec = 120, rdata = byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                TestAnswer(type = DnsWireCodec.TYPE_A, ttlSec = 45, rdata = byteArrayOf(1, 2, 3, 4))
            ),
            useCompressionPointer = true
        )
        val aResult = DnsWireCodec.decodeResponse(aPacket, DnsWireCodec.TYPE_A, "cdn.example.org")
        assertEquals(DnsWireCodec.RCODE_NOERROR, aResult.rcode)
        assertEquals(2, aResult.addresses.size)
        assertTrue(aResult.addresses[0] is Inet4Address)
        assertEquals("93.184.216.34", aResult.addresses[0].hostAddress)
        assertEquals("1.2.3.4", aResult.addresses[1].hostAddress)
        assertEquals(45, aResult.minTtlSec)

        // 2. IPv6 AAAA record with compressed label suffix
        val ipv6Bytes = byteArrayOf(
            0x26, 0x06, 0x28, 0x00, 0x02, 0x20, 0x00, 0x01,
            0x02, 0x48, 0x18, 0x93.toByte(), 0x25, 0xc8.toByte(), 0x19, 0x46
        )
        val aaaaPacket = buildDnsResponse(
            hostname = "ipv6.example.org",
            qtype = DnsWireCodec.TYPE_AAAA,
            rcode = DnsWireCodec.RCODE_NOERROR,
            answers = listOf(
                TestAnswer(type = DnsWireCodec.TYPE_AAAA, ttlSec = 300, rdata = ipv6Bytes)
            ),
            useCompressionPointer = true
        )
        val aaaaResult = DnsWireCodec.decodeResponse(aaaaPacket, DnsWireCodec.TYPE_AAAA, "ipv6.example.org")
        assertEquals(DnsWireCodec.RCODE_NOERROR, aaaaResult.rcode)
        assertEquals(1, aaaaResult.addresses.size)
        assertTrue(aaaaResult.addresses[0] is Inet6Address)
        assertArrayEquals(ipv6Bytes, aaaaResult.addresses[0].address)
        assertEquals(300, aaaaResult.minTtlSec)

        // 3. NXDOMAIN returns empty addresses and rcode=3
        val nxPacket = buildDnsResponse(
            hostname = "missing.example.invalid",
            qtype = DnsWireCodec.TYPE_A,
            rcode = DnsWireCodec.RCODE_NXDOMAIN,
            answers = emptyList(),
            useCompressionPointer = true
        )
        val nxResult = DnsWireCodec.decodeResponse(nxPacket, DnsWireCodec.TYPE_A)
        assertEquals(DnsWireCodec.RCODE_NXDOMAIN, nxResult.rcode)
        assertTrue(nxResult.addresses.isEmpty())
    }

    @Test(expected = IOException::class)
    fun decodeResponse_rejectsCompressionPointerLoop() {
        // Construct a packet where Question name points to itself (offset 12 -> 0xC0 0x0C)
        val loopPacket = byteArrayOf(
            0x00, 0x00, // ID
            0x81.toByte(), 0x80.toByte(), // Flags: QR=1, NOERROR
            0x00, 0x01, // QDCOUNT=1
            0x00, 0x00, // ANCOUNT=0
            0x00, 0x00, // NSCOUNT=0
            0x00, 0x00, // ARCOUNT=0
            0xC0.toByte(), 0x0C, // Pointer to offset 12 (infinite self-loop!)
            0x00, 0x01, // QTYPE=A
            0x00, 0x01  // QCLASS=IN
        )
        DnsWireCodec.decodeResponse(loopPacket, DnsWireCodec.TYPE_A)
    }

    @Test
    fun ttlCache_hitsBeforeExpiryClampsTtlAndRefreshesAfterExpiry() {
        val nowMs = AtomicLong(1_000_000L)
        val dohQueryCount = AtomicInteger(0)
        val resolver = DohDnsResolver(
            configProvider = { DohConfig(mode = DohMode.CLOUDFLARE) },
            systemDns = FailingDns(),
            clockMillis = { nowMs.get() },
            minTtlSec = 30,
            maxTtlSec = 600,
            queryExecutor = { _, wireQuery ->
                dohQueryCount.incrementAndGet()
                val (host, after) = DnsWireCodec.readName(wireQuery, 12)
                val qtype = ((wireQuery[after].toInt() and 0xFF) shl 8) or (wireQuery[after + 1].toInt() and 0xFF)
                if (qtype == DnsWireCodec.TYPE_A) {
                    // Upstream returns very short TTL=5s; resolver must clamp to minTtlSec=30s
                    buildDnsResponse(
                        hostname = host,
                        qtype = DnsWireCodec.TYPE_A,
                        rcode = DnsWireCodec.RCODE_NOERROR,
                        answers = listOf(TestAnswer(DnsWireCodec.TYPE_A, ttlSec = 5, rdata = byteArrayOf(10, 20, 30, 40)))
                    )
                } else {
                    buildDnsResponse(host, DnsWireCodec.TYPE_AAAA, DnsWireCodec.RCODE_NOERROR, emptyList())
                }
            }
        )

        // First lookup queries A + AAAA (2 wire queries)
        val first = resolver.lookup("stream.example.com")
        assertEquals(1, first.size)
        assertEquals("10.20.30.40", first[0].hostAddress)
        assertEquals(2, dohQueryCount.get())

        // 20 seconds later: still within clamped 30s TTL -> RAM cache hit (0 new DoH queries)
        nowMs.addAndGet(20_000L)
        val cached = resolver.lookup("STREAM.EXAMPLE.COM")
        assertEquals("10.20.30.40", cached[0].hostAddress)
        assertEquals(2, dohQueryCount.get())

        // 15 more seconds (total 35s >= 30s): expired -> re-queries DoH
        nowMs.addAndGet(15_000L)
        val refreshed = resolver.lookup("stream.example.com")
        assertEquals("10.20.30.40", refreshed[0].hostAddress)
        assertEquals(4, dohQueryCount.get())
    }

    @Test
    fun bypassRules_literalIpsAndLocalhostNeverTriggerDoh() {
        val dohQueryCount = AtomicInteger(0)
        val systemLookupHosts = mutableListOf<String>()
        val fakeSystemDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                systemLookupHosts.add(hostname)
                return listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
            }
        }

        val resolver = DohDnsResolver(
            configProvider = { DohConfig(mode = DohMode.GOOGLE) },
            systemDns = fakeSystemDns,
            queryExecutor = { _, _ ->
                dohQueryCount.incrementAndGet()
                null
            }
        )

        val bypassHosts = listOf(
            "127.0.0.1",
            "192.168.1.50",
            "::1",
            "[::1]",
            "2001:db8::1",
            "localhost",
            "sub.localhost",
            "nas.local",
            "printer.local."
        )
        for (h in bypassHosts) {
            assertTrue("Expected $h to bypass DoH", DohDnsResolver.shouldBypassDoh(h))
            resolver.lookup(h)
        }

        assertEquals("DoH executor must never be called for bypassed hosts", 0, dohQueryCount.get())
        assertEquals(bypassHosts.size, systemLookupHosts.size)
        assertFalse(DohDnsResolver.shouldBypassDoh("example.com"))
        assertFalse(DohDnsResolver.shouldBypassDoh("cdn.cloudflare.net"))
    }

    @Test
    fun fallbackToSystemDns_whenDohFailsOrModeIsOff() {
        val fallbackIp = InetAddress.getByAddress("portal.example.net", byteArrayOf(172.toByte(), 16, 0, 1))
        val systemCalls = AtomicInteger(0)
        val fakeSystemDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                systemCalls.incrementAndGet()
                return listOf(fallbackIp)
            }
        }

        // Case 1: DoH enabled, executor throws IOException -> safely falls back to systemDns
        val throwingResolver = DohDnsResolver(
            configProvider = { DohConfig(mode = DohMode.ADGUARD) },
            systemDns = fakeSystemDns,
            queryExecutor = { _, _ -> throw IOException("Simulated timeout") }
        )
        val recovered = throwingResolver.lookup("portal.example.net")
        assertEquals(listOf(fallbackIp), recovered)
        assertEquals(1, systemCalls.get())

        // Case 2: DoH OFF -> goes straight to systemDns without invoking DoH executor
        val dohCalls = AtomicInteger(0)
        val offResolver = DohDnsResolver(
            configProvider = { DohConfig(mode = DohMode.OFF) },
            systemDns = fakeSystemDns,
            queryExecutor = { _, _ ->
                dohCalls.incrementAndGet()
                null
            }
        )
        val direct = offResolver.lookup("portal.example.net")
        assertEquals(listOf(fallbackIp), direct)
        assertEquals(0, dohCalls.get())
        assertEquals(2, systemCalls.get())
    }

    @Test
    fun customDohUrlValidation_strictlyEnforcesHttps() {
        // Valid HTTPS DoH URLs
        assertTrue(DohConfig.isValidCustomDohUrl("https://dns.nextdns.io/abc123"))
        assertTrue(DohConfig.isValidCustomDohUrl("https://cloudflare-dns.com/dns-query"))
        assertTrue(DohConfig.isValidCustomDohUrl("https://1.1.1.1/dns-query"))
        assertTrue(DohConfig.isValidCustomDohUrl("https://[2606:4700:4700::1111]/dns-query"))
        assertTrue(DohConfig(DohMode.CUSTOM, "https://dns.quad9.net/dns-query").isValid)

        // Invalid URLs
        assertFalse(DohConfig.isValidCustomDohUrl(""))
        assertFalse(DohConfig.isValidCustomDohUrl("   "))
        assertFalse(DohConfig.isValidCustomDohUrl("http://cloudflare-dns.com/dns-query"))
        assertFalse(DohConfig.isValidCustomDohUrl("ftp://dns.example.com/dns-query"))
        assertFalse(DohConfig.isValidCustomDohUrl("dns.example.com/dns-query"))
        assertFalse(DohConfig.isValidCustomDohUrl("https://localhost/dns-query"))
        assertFalse(DohConfig.isValidCustomDohUrl("https://user:pass@dns.example.com/dns-query"))
        assertFalse(DohConfig.isValidCustomDohUrl("https://dns.example.com/dns-query#frag"))
        assertFalse(DohConfig.isValidCustomDohUrl("https://dns.example.com/dns query"))
        assertFalse(DohConfig.isValidCustomDohUrl("https://dns.example.com/dns-query\r\nX-Injected: 1"))
        assertFalse(DohConfig(DohMode.CUSTOM, "http://insecure.example.com/dns-query").isValid)
    }

    @Test
    fun singleFlightLookup_eightConcurrentThreadsIssueExactlyOneUpstreamAQuery() {
        val aQueryCount = AtomicInteger(0)
        val aaaaQueryCount = AtomicInteger(0)
        val resolver = DohDnsResolver(
            configProvider = { DohConfig(mode = DohMode.CLOUDFLARE) },
            systemDns = FailingDns(),
            queryExecutor = { _, wireQuery ->
                val (host, after) = DnsWireCodec.readName(wireQuery, 12)
                val qtype = ((wireQuery[after].toInt() and 0xFF) shl 8) or (wireQuery[after + 1].toInt() and 0xFF)
                if (qtype == DnsWireCodec.TYPE_A) {
                    aQueryCount.incrementAndGet()
                    Thread.sleep(150L)
                    buildDnsResponse(
                        hostname = host,
                        qtype = DnsWireCodec.TYPE_A,
                        rcode = DnsWireCodec.RCODE_NOERROR,
                        answers = listOf(
                            TestAnswer(
                                type = DnsWireCodec.TYPE_A,
                                ttlSec = 120,
                                rdata = byteArrayOf(203.toByte(), 0, 113, 42)
                            )
                        )
                    )
                } else {
                    aaaaQueryCount.incrementAndGet()
                    buildDnsResponse(host, DnsWireCodec.TYPE_AAAA, DnsWireCodec.RCODE_NOERROR, emptyList())
                }
            }
        )

        val threadCount = 8
        val readyLatch = CountDownLatch(threadCount)
        val goLatch = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threadCount)
        try {
            val futures = List(threadCount) {
                pool.submit(
                    Callable {
                        readyLatch.countDown()
                        assertTrue(goLatch.await(5, TimeUnit.SECONDS))
                        resolver.lookup("o13.so279tk.cc")
                    }
                )
            }
            assertTrue(readyLatch.await(5, TimeUnit.SECONDS))
            goLatch.countDown()

            val results = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals("Expected exactly 1 upstream A query across 8 concurrent threads", 1, aQueryCount.get())
            assertEquals("Expected exactly 1 upstream AAAA query across 8 concurrent threads", 1, aaaaQueryCount.get())
            val expected = results.first()
            assertEquals(1, expected.size)
            assertEquals("203.0.113.42", expected[0].hostAddress)
            for (result in results) {
                assertEquals(expected, result)
            }
            assertEquals("In-flight map must have zero leaked entries", 0, resolver.inFlightCount())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun singleFlightLookup_failurePropagatesCleanlyToSystemFallbackWithoutLeakingEntries() {
        val fallbackIp = InetAddress.getByAddress("broken.example.test", byteArrayOf(10, 0, 0, 99))
        val systemFallbackCount = AtomicInteger(0)
        val dohAttempts = AtomicInteger(0)
        val fakeSystemDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                systemFallbackCount.incrementAndGet()
                return listOf(fallbackIp)
            }
        }

        val resolver = DohDnsResolver(
            configProvider = { DohConfig(mode = DohMode.CLOUDFLARE) },
            systemDns = fakeSystemDns,
            queryExecutor = { _, wireQuery ->
                val (_, after) = DnsWireCodec.readName(wireQuery, 12)
                val qtype = ((wireQuery[after].toInt() and 0xFF) shl 8) or (wireQuery[after + 1].toInt() and 0xFF)
                if (qtype == DnsWireCodec.TYPE_A) {
                    dohAttempts.incrementAndGet()
                    Thread.sleep(100L)
                }
                throw IOException("Simulated upstream failure")
            }
        )

        val threadCount = 4
        val readyLatch = CountDownLatch(threadCount)
        val goLatch = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threadCount)
        try {
            val futures = List(threadCount) {
                pool.submit(
                    Callable {
                        readyLatch.countDown()
                        assertTrue(goLatch.await(5, TimeUnit.SECONDS))
                        resolver.lookup("broken.example.test")
                    }
                )
            }
            assertTrue(readyLatch.await(5, TimeUnit.SECONDS))
            goLatch.countDown()

            val results = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, dohAttempts.get())
            assertEquals(threadCount, systemFallbackCount.get())
            for (res in results) {
                assertEquals(listOf(fallbackIp), res)
            }
            assertEquals(0, resolver.inFlightCount())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun boundedIpv6Wait_slowAaaaDoesNotStallAlreadyResolvedAQuery() {
        val resolver = DohDnsResolver(
            configProvider = { DohConfig(mode = DohMode.CLOUDFLARE) },
            systemDns = FailingDns(),
            queryExecutor = { _, wireQuery ->
                val (host, after) = DnsWireCodec.readName(wireQuery, 12)
                val qtype = ((wireQuery[after].toInt() and 0xFF) shl 8) or (wireQuery[after + 1].toInt() and 0xFF)
                if (qtype == DnsWireCodec.TYPE_A) {
                    buildDnsResponse(
                        hostname = host,
                        qtype = DnsWireCodec.TYPE_A,
                        rcode = DnsWireCodec.RCODE_NOERROR,
                        answers = listOf(
                            TestAnswer(
                                type = DnsWireCodec.TYPE_A,
                                ttlSec = 120,
                                rdata = byteArrayOf(198.toByte(), 51, 100, 7)
                            )
                        )
                    )
                } else {
                    // Simulate a stalled/hanging AAAA lookup on IPv4-only Wi-Fi
                    Thread.sleep(3_000L)
                    buildDnsResponse(host, DnsWireCodec.TYPE_AAAA, DnsWireCodec.RCODE_NOERROR, emptyList())
                }
            }
        )

        val startNs = System.nanoTime()
        val addresses = resolver.lookup("ipv4-only.example.test")
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

        assertEquals(1, addresses.size)
        assertEquals("198.51.100.7", addresses[0].hostAddress)
        assertTrue(
            "Lookup stalled for ${elapsedMs}ms waiting on slow AAAA; expected <= 1200ms (300ms grace bound)",
            elapsedMs < 1_200L
        )
        assertEquals(0, resolver.inFlightCount())
    }

    private class TestAnswer(
        val type: Int,
        val ttlSec: Int,
        val rdata: ByteArray
    )

    private fun buildDnsResponse(
        hostname: String,
        qtype: Int,
        rcode: Int,
        answers: List<TestAnswer>,
        useCompressionPointer: Boolean = true
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // Header
        writeU16(out, 0x0000)
        val flags = 0x8180 or (rcode and 0x0F) // QR=1, RD=1, RA=1
        writeU16(out, flags)
        writeU16(out, 1) // QDCOUNT
        writeU16(out, answers.size) // ANCOUNT
        writeU16(out, 0) // NSCOUNT
        writeU16(out, 0) // ARCOUNT

        // Question at offset 12
        writeLabels(out, hostname)
        writeU16(out, qtype)
        writeU16(out, DnsWireCodec.CLASS_IN)

        // Answers
        for (ans in answers) {
            if (useCompressionPointer) {
                // Pointer to offset 12 (0xC00C)
                out.write(0xC0)
                out.write(0x0C)
            } else {
                writeLabels(out, hostname)
            }
            writeU16(out, ans.type)
            writeU16(out, DnsWireCodec.CLASS_IN)
            writeU32(out, ans.ttlSec.toLong())
            writeU16(out, ans.rdata.size)
            out.write(ans.rdata)
        }
        return out.toByteArray()
    }

    private fun writeLabels(out: ByteArrayOutputStream, hostname: String) {
        for (label in hostname.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    private class FailingDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            throw UnknownHostException("FailingDns: $hostname")
        }
    }
}
