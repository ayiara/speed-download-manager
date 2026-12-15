package com.sdm.speeddownloadmanager.engine.dns

import com.sdm.speeddownloadmanager.data.settings.DohConfig
import com.sdm.speeddownloadmanager.data.settings.DohMode
import com.sdm.speeddownloadmanager.util.AppLog
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.IDN
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class DnsRecordResult(
    val rcode: Int,
    val addresses: List<InetAddress>,
    val minTtlSec: Int
)

/**
 * Pure-Kotlin RFC 1035 / RFC 8484 (`application/dns-message`) DNS wire-format encoder & decoder
 * supporting `A` (IPv4) and `AAAA` (IPv6) records, including DNS name pointer compression.
 */
object DnsWireCodec {
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val CLASS_IN = 1

    const val RCODE_NOERROR = 0
    const val RCODE_FORMERR = 1
    const val RCODE_SERVFAIL = 2
    const val RCODE_NXDOMAIN = 3
    const val RCODE_NOTIMP = 4
    const val RCODE_REFUSED = 5

    private const val HEADER_SIZE = 12
    private const val MAX_LABEL_BYTES = 63
    private const val MAX_NAME_WIRE_BYTES = 255
    private const val MAX_COMPRESSION_JUMPS = 32

    fun encodeQuery(
        hostname: String,
        recordType: Int,
        transactionId: Int = 0
    ): ByteArray {
        val cleaned = hostname.trim().trimEnd('.')
        require(cleaned.isNotEmpty()) { "Hostname must not be blank" }
        val asciiHost = runCatching { IDN.toASCII(cleaned, IDN.ALLOW_UNASSIGNED) }
            .getOrDefault(cleaned)
        val labels = asciiHost.split('.')
        require(labels.isNotEmpty()) { "Hostname must have at least one label" }

        val out = ByteArrayOutputStream(64)
        // Header (12 bytes): ID, Flags (RD=1), QDCOUNT=1, ANCOUNT=0, NSCOUNT=0, ARCOUNT=0
        writeU16(out, transactionId and 0xFFFF)
        writeU16(out, 0x0100) // Standard query with Recursion Desired (RD=1)
        writeU16(out, 1) // QDCOUNT
        writeU16(out, 0) // ANCOUNT
        writeU16(out, 0) // NSCOUNT
        writeU16(out, 0) // ARCOUNT

        var totalWireNameBytes = 1 // include root 0x00 terminator
        for (label in labels) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.isNotEmpty() && bytes.size <= MAX_LABEL_BYTES) {
                "Invalid DNS label length (${bytes.size}) in hostname '$hostname'"
            }
            totalWireNameBytes += 1 + bytes.size
            require(totalWireNameBytes <= MAX_NAME_WIRE_BYTES) {
                "DNS QNAME exceeds 255 wire bytes for '$hostname'"
            }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0) // Root label terminator

        writeU16(out, recordType and 0xFFFF)
        writeU16(out, CLASS_IN)
        return out.toByteArray()
    }

    /**
     * Decodes a DNS wire-format response packet.
     *
     * @param packet Raw RFC 1035 DNS message bytes.
     * @param expectedRecordType Filter by [TYPE_A] or [TYPE_AAAA], or `0` to accept both.
     * @param hostname Optional hostname attached to returned [InetAddress] objects without DNS lookup.
     */
    @Throws(IOException::class)
    fun decodeResponse(
        packet: ByteArray,
        expectedRecordType: Int = 0,
        hostname: String? = null
    ): DnsRecordResult {
        if (packet.size < HEADER_SIZE) {
            throw IOException("Truncated DNS response header (${packet.size} bytes)")
        }

        val flags = readU16(packet, 2)
        val isResponse = (flags and 0x8000) != 0
        if (!isResponse) {
            throw IOException("DNS message does not have QR response bit set")
        }

        val rcode = flags and 0x000F
        val qdCount = readU16(packet, 4)
        val anCount = readU16(packet, 6)

        if (rcode != RCODE_NOERROR) {
            return DnsRecordResult(
                rcode = rcode,
                addresses = emptyList(),
                minTtlSec = 0
            )
        }

        var offset = HEADER_SIZE

        // Skip Question section
        repeat(qdCount) {
            offset = skipName(packet, offset)
            if (offset + 4 > packet.size) {
                throw IOException("Truncated DNS question section")
            }
            offset += 4 // QTYPE (2) + QCLASS (2)
        }

        val addresses = ArrayList<InetAddress>(anCount.coerceAtMost(32))
        var minTtl = Long.MAX_VALUE

        // Parse Answer section
        repeat(anCount) {
            offset = skipName(packet, offset)
            if (offset + 10 > packet.size) {
                throw IOException("Truncated DNS answer RR header")
            }
            val rrType = readU16(packet, offset)
            val rrClass = readU16(packet, offset + 2)
            val rrTtl = readU32(packet, offset + 4)
            val rdLength = readU16(packet, offset + 8)
            offset += 10

            if (offset + rdLength > packet.size) {
                throw IOException("Truncated DNS answer RDATA ($rdLength bytes)")
            }

            val matchesA = (expectedRecordType == 0 || expectedRecordType == TYPE_A) &&
                rrType == TYPE_A && rdLength == 4
            val matchesAAAA = (expectedRecordType == 0 || expectedRecordType == TYPE_AAAA) &&
                rrType == TYPE_AAAA && rdLength == 16

            if (rrClass == CLASS_IN && (matchesA || matchesAAAA)) {
                val rdata = packet.copyOfRange(offset, offset + rdLength)
                val addr = if (!hostname.isNullOrBlank()) {
                    InetAddress.getByAddress(hostname, rdata)
                } else {
                    InetAddress.getByAddress(rdata)
                }
                addresses.add(addr)
                if (rrTtl < minTtl) {
                    minTtl = rrTtl
                }
            }
            offset += rdLength
        }

        val resolvedMinTtl = if (minTtl == Long.MAX_VALUE) {
            0
        } else {
            minTtl.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        }
        return DnsRecordResult(
            rcode = rcode,
            addresses = addresses,
            minTtlSec = resolvedMinTtl
        )
    }

    /**
     * Reads a DNS domain name starting at [startOffset], following compression pointers (`0xC0`),
     * and returns `Pair(decodedName, nextOffsetAfterNameInStream)`.
     */
    @Throws(IOException::class)
    fun readName(packet: ByteArray, startOffset: Int): Pair<String, Int> {
        val labels = ArrayList<String>()
        var offset = startOffset
        var nextStreamOffset = -1
        var jumped = false
        var jumps = 0

        while (true) {
            if (offset < 0 || offset >= packet.size) {
                throw IOException("DNS name offset out of bounds ($offset)")
            }
            val len = packet[offset].toInt() and 0xFF
            when {
                len == 0 -> {
                    if (!jumped) {
                        nextStreamOffset = offset + 1
                    }
                    break
                }
                (len and 0xC0) == 0xC0 -> {
                    if (offset + 1 >= packet.size) {
                        throw IOException("Truncated DNS compression pointer")
                    }
                    if (!jumped) {
                        nextStreamOffset = offset + 2
                        jumped = true
                    }
                    val ptr = ((len and 0x3F) shl 8) or (packet[offset + 1].toInt() and 0xFF)
                    if (ptr >= packet.size) {
                        throw IOException("DNS compression pointer out of bounds ($ptr)")
                    }
                    jumps++
                    if (jumps > MAX_COMPRESSION_JUMPS) {
                        throw IOException("DNS compression pointer loop detected")
                    }
                    offset = ptr
                }
                (len and 0xC0) != 0 -> {
                    throw IOException("Unsupported DNS label type bits: 0x${len.toString(16)}")
                }
                else -> {
                    val labelStart = offset + 1
                    val labelEnd = labelStart + len
                    if (labelEnd > packet.size) {
                        throw IOException("Truncated DNS label ($len bytes)")
                    }
                    labels.add(String(packet, labelStart, len, Charsets.US_ASCII))
                    offset = labelEnd
                }
            }
        }
        return labels.joinToString(".") to nextStreamOffset
    }

    @Throws(IOException::class)
    fun skipName(packet: ByteArray, startOffset: Int): Int {
        // Validate pointer chains and label bounds while skipping the name
        return readName(packet, startOffset).second
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun readU16(packet: ByteArray, offset: Int): Int {
        return ((packet[offset].toInt() and 0xFF) shl 8) or
            (packet[offset + 1].toInt() and 0xFF)
    }

    private fun readU32(packet: ByteArray, offset: Int): Long {
        return ((packet[offset].toLong() and 0xFFL) shl 24) or
            ((packet[offset + 1].toLong() and 0xFFL) shl 16) or
            ((packet[offset + 2].toLong() and 0xFFL) shl 8) or
            (packet[offset + 3].toLong() and 0xFFL)
    }
}

/**
 * Built-in RFC 8484 DNS-over-HTTPS [Dns] resolver with:
 * - Zero-bloat pure-Kotlin DNS wire-format encoding/decoding (`application/dns-message`)
 * - Dedicated bootstrap [OkHttpClient] resolving preset DoH endpoints directly via bootstrap IPs
 * - Thread-safe bounded LRU TTL cache (clamped 30s–600s)
 * - Automatic bypass for literal IP addresses, `localhost`, `127.0.0.1`, and `.local`
 * - Graceful fallback to [systemDns] on timeout, network failure, or captive-portal errors
 */
class DohDnsResolver(
    private val configProvider: () -> DohConfig,
    private val systemDns: Dns = Dns.SYSTEM,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    private val minTtlSec: Int = DEFAULT_MIN_TTL_SEC,
    private val maxTtlSec: Int = DEFAULT_MAX_TTL_SEC,
    private val queryExecutor: ((endpointUrl: String, wireQuery: ByteArray) -> ByteArray?)? = null,
    private val aaaaGraceWaitMs: Long = DEFAULT_AAAA_GRACE_WAIT_MS
) : Dns {

    private data class CacheKey(
        val endpointUrl: String,
        val hostname: String
    )

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long
    )

    private val cacheLock = Any()
    private val lruCache = object : LinkedHashMap<CacheKey, CacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CacheEntry>?): Boolean {
            return size > maxCacheEntries
        }
    }
    private val inFlightLookups = ConcurrentHashMap<CacheKey, CompletableFuture<List<InetAddress>>>()

    @Volatile
    private var lastObservedEndpoint: String? = null

    private val parallelQueryPool: ExecutorService by lazy {
        val counter = AtomicInteger(1)
        Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "sdm-doh-${counter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    }

    private val bootstrapClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
            .connectTimeout(BOOTSTRAP_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(BOOTSTRAP_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(BOOTSTRAP_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(BOOTSTRAP_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .retryOnConnectionFailure(true)
            .dns(BootstrapDns(systemDns))
            .build()
    }

    @Throws(UnknownHostException::class)
    override fun lookup(hostname: String): List<InetAddress> {
        val trimmed = hostname.trim()
        if (shouldBypassDoh(trimmed)) {
            return systemDns.lookup(hostname)
        }

        val config = configProvider()
        val endpointUrl = config.effectiveEndpointUrl
        if (!config.isEnabled || endpointUrl == null) {
            return systemDns.lookup(hostname)
        }

        // Prevent circular lookup if the DoH host itself is somehow routed here
        val endpointHost = config.mode.endpointHost
        if (endpointHost != null && trimmed.equals(endpointHost, ignoreCase = true)) {
            val bootstrap = parseBootstrapAddresses(trimmed, config.bootstrapIps)
            if (bootstrap.isNotEmpty()) return bootstrap
            return systemDns.lookup(hostname)
        }

        if (lastObservedEndpoint != endpointUrl) {
            synchronized(cacheLock) {
                if (lastObservedEndpoint != endpointUrl) {
                    lruCache.clear()
                    lastObservedEndpoint = endpointUrl
                }
            }
        }

        val normalizedHost = trimmed.trimEnd('.').lowercase(Locale.US)
        val cacheKey = CacheKey(endpointUrl = endpointUrl, hostname = normalizedHost)

        getCachedAddresses(cacheKey, clockMillis())?.let { return it }

        // Single-flight deduplication per (endpointUrl, normalizedHost): concurrent callers
        // await the leader's lookup instead of issuing N redundant upstream DoH queries.
        val candidateFuture = CompletableFuture<List<InetAddress>>()
        val existingFuture = inFlightLookups.putIfAbsent(cacheKey, candidateFuture)
        if (existingFuture != null) {
            val sharedAddresses = try {
                existingFuture.get(IN_FLIGHT_WAIT_TIMEOUT_SEC, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            } catch (_: Throwable) {
                null
            }
            if (!sharedAddresses.isNullOrEmpty()) {
                return sharedAddresses
            }
            logDebug("Coalesced DoH lookup failed/empty for $normalizedHost via $endpointUrl; falling back to system DNS")
            return systemDns.lookup(hostname)
        }

        var leaderError: Throwable? = null
        try {
            // Re-check cache in case a previous leader populated it right before our putIfAbsent
            getCachedAddresses(cacheKey, clockMillis())?.let { cached ->
                candidateFuture.complete(cached)
                return cached
            }

            val resolved = resolveViaDoh(endpointUrl = endpointUrl, hostname = normalizedHost)
            if (resolved != null && resolved.addresses.isNotEmpty()) {
                val clampedTtlSec = (if (resolved.minTtlSec > 0) resolved.minTtlSec else DEFAULT_FALLBACK_TTL_SEC)
                    .coerceIn(minTtlSec, maxTtlSec)
                val expiresAtMs = clockMillis() + clampedTtlSec * 1_000L
                val immutableList = resolved.addresses.toList()
                synchronized(cacheLock) {
                    lruCache[cacheKey] = CacheEntry(
                        addresses = immutableList,
                        expiresAtMs = expiresAtMs
                    )
                }
                candidateFuture.complete(immutableList)
                return immutableList
            }
            candidateFuture.complete(emptyList())
        } catch (t: Throwable) {
            leaderError = t
            candidateFuture.completeExceptionally(t)
            logDebug("DoH lookup threw for $normalizedHost via $endpointUrl: ${t.message}; falling back to system DNS")
        } finally {
            inFlightLookups.remove(cacheKey, candidateFuture)
            if (!candidateFuture.isDone) {
                candidateFuture.completeExceptionally(
                    leaderError ?: IOException("DoH lookup aborted for $normalizedHost")
                )
            }
        }

        logDebug("DoH lookup failed/empty for $normalizedHost via $endpointUrl; falling back to system DNS")
        return systemDns.lookup(hostname)
    }

    private fun getCachedAddresses(cacheKey: CacheKey, nowMs: Long): List<InetAddress>? {
        synchronized(cacheLock) {
            val cached = lruCache[cacheKey]
            if (cached != null) {
                if (nowMs < cached.expiresAtMs) {
                    return cached.addresses
                } else {
                    lruCache.remove(cacheKey)
                }
            }
            return null
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            lruCache.clear()
        }
    }

    internal fun cacheSize(): Int {
        synchronized(cacheLock) {
            return lruCache.size
        }
    }

    internal fun inFlightCount(): Int = inFlightLookups.size

    private fun resolveViaDoh(endpointUrl: String, hostname: String): DnsRecordResult? {
        // Run AAAA query concurrently with primary A query so IPv4+IPv6 resolve in parallel
        val aaaaFuture = runCatching {
            parallelQueryPool.submit(
                Callable {
                    executeSingleRecordQuery(endpointUrl, hostname, DnsWireCodec.TYPE_AAAA)
                }
            )
        }.getOrNull()

        val aResult = executeSingleRecordQuery(endpointUrl, hostname, DnsWireCodec.TYPE_A)
        val hasValidIpv4 = aResult != null &&
            aResult.rcode == DnsWireCodec.RCODE_NOERROR &&
            aResult.addresses.isNotEmpty()

        // Once primary A returns valid IPv4 addresses, wait at most aaaaGraceWaitMs (default 300ms)
        // for AAAA so IPv4-only Wi-Fi connections never stall waiting on IPv6.
        // If A returned empty, allow AAAA up to the full normal timeout.
        val aaaaResult = if (aaaaFuture != null) {
            runCatching {
                if (hasValidIpv4) {
                    aaaaFuture.get(aaaaGraceWaitMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                } else {
                    aaaaFuture.get(BOOTSTRAP_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
                }
            }.onFailure {
                aaaaFuture.cancel(true)
            }.getOrNull()
        } else {
            null
        }

        val combined = LinkedHashSet<InetAddress>()
        var minPositiveTtl = Int.MAX_VALUE

        if (hasValidIpv4) {
            combined.addAll(aResult.addresses)
            if (aResult.minTtlSec > 0 && aResult.minTtlSec < minPositiveTtl) {
                minPositiveTtl = aResult.minTtlSec
            }
        }
        if (aaaaResult != null && aaaaResult.rcode == DnsWireCodec.RCODE_NOERROR && aaaaResult.addresses.isNotEmpty()) {
            combined.addAll(aaaaResult.addresses)
            if (aaaaResult.minTtlSec > 0 && aaaaResult.minTtlSec < minPositiveTtl) {
                minPositiveTtl = aaaaResult.minTtlSec
            }
        }

        if (combined.isEmpty()) {
            return null
        }

        return DnsRecordResult(
            rcode = DnsWireCodec.RCODE_NOERROR,
            addresses = combined.toList(),
            minTtlSec = if (minPositiveTtl == Int.MAX_VALUE) DEFAULT_FALLBACK_TTL_SEC else minPositiveTtl
        )
    }

    private fun executeSingleRecordQuery(
        endpointUrl: String,
        hostname: String,
        recordType: Int
    ): DnsRecordResult? {
        return try {
            val queryBytes = DnsWireCodec.encodeQuery(hostname = hostname, recordType = recordType)
            val responseBytes = if (queryExecutor != null) {
                queryExecutor.invoke(endpointUrl, queryBytes)
            } else {
                executeHttpDohPost(endpointUrl, queryBytes)
            } ?: return null

            DnsWireCodec.decodeResponse(
                packet = responseBytes,
                expectedRecordType = recordType,
                hostname = hostname
            )
        } catch (t: Throwable) {
            logDebug("DoH query (type=$recordType) error for $hostname: ${t.message}")
            null
        }
    }

    private fun executeHttpDohPost(endpointUrl: String, wireQuery: ByteArray): ByteArray? {
        val request = Request.Builder()
            .url(endpointUrl)
            .header("Accept", DNS_MESSAGE_MIME)
            .header("Cache-Control", "no-cache")
            .post(wireQuery.toRequestBody(DNS_MESSAGE_MEDIA_TYPE))
            .build()

        bootstrapClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                logDebug("DoH endpoint $endpointUrl returned HTTP ${response.code}")
                return null
            }
            val body = response.body ?: return null
            val bytes = body.bytes()
            if (bytes.isEmpty() || bytes.size > MAX_DNS_RESPONSE_BYTES) {
                return null
            }
            return bytes
        }
    }

    private class BootstrapDns(
        private val fallbackDns: Dns
    ) : Dns {
        private val presetBootstrapMap: Map<String, List<String>> = DohMode.entries
            .mapNotNull { mode ->
                val host = mode.endpointHost?.lowercase(Locale.US)
                if (host != null && mode.bootstrapIps.isNotEmpty()) {
                    host to mode.bootstrapIps
                } else {
                    null
                }
            }
            .toMap()

        @Throws(UnknownHostException::class)
        override fun lookup(hostname: String): List<InetAddress> {
            val normalized = hostname.trim().lowercase(Locale.US)
            val ips = presetBootstrapMap[normalized]
            if (!ips.isNullOrEmpty()) {
                val parsed = parseBootstrapAddresses(hostname, ips)
                if (parsed.isNotEmpty()) {
                    return parsed
                }
            }
            return fallbackDns.lookup(hostname)
        }
    }

    companion object {
        private const val TAG = "SDM_DOH"
        const val DNS_MESSAGE_MIME = "application/dns-message"
        private val DNS_MESSAGE_MEDIA_TYPE = DNS_MESSAGE_MIME.toMediaType()

        const val DEFAULT_MIN_TTL_SEC = 30
        const val DEFAULT_MAX_TTL_SEC = 600
        const val DEFAULT_FALLBACK_TTL_SEC = 60
        const val DEFAULT_MAX_CACHE_ENTRIES = 256
        const val DEFAULT_AAAA_GRACE_WAIT_MS = 300L

        private const val BOOTSTRAP_TIMEOUT_SEC = 4L
        private const val BOOTSTRAP_CALL_TIMEOUT_SEC = 5L
        private const val IN_FLIGHT_WAIT_TIMEOUT_SEC = 10L
        private const val MAX_DNS_RESPONSE_BYTES = 65_536

        private fun logDebug(message: String) {
            runCatching { AppLog.d(TAG, message) }
        }

        /**
         * Returns `true` when [hostname] must bypass DoH and go directly to system resolution:
         * - blank strings
         * - literal IPv4 or IPv6 addresses (`127.0.0.1`, `192.168.1.1`, `::1`, `[::1]`, etc.)
         * - `localhost`, `*.localhost`, `*.local`
         */
        fun shouldBypassDoh(hostname: String): Boolean {
            val trimmed = hostname.trim()
            if (trimmed.isEmpty()) return true

            val lower = trimmed.trimEnd('.').lowercase(Locale.US)
            if (lower == "localhost" ||
                lower.endsWith(".localhost") ||
                lower == "local" ||
                lower.endsWith(".local")
            ) {
                return true
            }

            if (isIpv4Literal(lower)) return true
            if (isIpv6Literal(lower)) return true

            return false
        }

        internal fun isIpv4Literal(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            for (part in parts) {
                if (part.isEmpty() || part.length > 3) return false
                if (!part.all { it in '0'..'9' }) return false
                val value = part.toIntOrNull() ?: return false
                if (value !in 0..255) return false
            }
            return true
        }

        internal fun isIpv6Literal(host: String): Boolean {
            val stripped = if (host.startsWith('[') && host.endsWith(']') && host.length >= 2) {
                host.substring(1, host.length - 1)
            } else {
                host
            }
            if (!stripped.contains(':')) return false
            // Allow hex digits, colons, dots (IPv4-mapped IPv6), and optional zone id (%eth0)
            val beforeZone = stripped.substringBefore('%')
            if (beforeZone.isEmpty()) return false
            return beforeZone.all { ch ->
                ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.'
            }
        }

        internal fun parseBootstrapAddresses(
            hostname: String,
            ipStrings: List<String>
        ): List<InetAddress> {
            return ipStrings.mapNotNull { ip ->
                val bytes = parseIpv4Bytes(ip) ?: return@mapNotNull null
                runCatching { InetAddress.getByAddress(hostname, bytes) }.getOrNull()
            }
        }

        private fun parseIpv4Bytes(ip: String): ByteArray? {
            val parts = ip.split('.')
            if (parts.size != 4) return null
            val out = ByteArray(4)
            for (i in 0 until 4) {
                val v = parts[i].toIntOrNull() ?: return null
                if (v !in 0..255) return null
                out[i] = v.toByte()
            }
            return out
        }
    }
}
