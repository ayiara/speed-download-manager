package com.sdm.speeddownloadmanager.engine.dns

import com.sdm.speeddownloadmanager.util.AppLog
import okhttp3.Dns
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, loopback-only (`127.0.0.1`, ephemeral port) local HTTP + HTTPS `CONNECT` proxy
 * backed by [dns] (typically [DohDnsResolver]).
 *
 * Designed for Android `WebView` via `androidx.webkit.ProxyController`:
 * - Strictly bound to `127.0.0.1` so it is never exposed on LAN/Wi-Fi.
 * - `CONNECT host:port`: resolves `host` through [dns], opens a raw TCP tunnel, replies
 *   `HTTP/1.1 200 Connection Established`, and relays bytes bidirectionally with zero MITM.
 * - Plain HTTP (`GET`/`POST`/etc.): resolves target host via [dns] and forwards origin-form
 *   requests cleanly.
 * - Tracks every accepted and upstream socket so [stop] closes everything with zero port leaks.
 */
class LocalDohProxyServer(
    private val dns: Dns,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val headerReadTimeoutMs: Int = DEFAULT_HEADER_READ_TIMEOUT_MS,
    private val tunnelIdleTimeoutMs: Int = DEFAULT_TUNNEL_IDLE_TIMEOUT_MS,
    private val blockLocalUpstreams: Boolean = false
) : Closeable {

    private val lifecycleLock = Any()
    private val running = AtomicBoolean(false)
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var boundPort: Int = -1

    @Volatile
    private var workerExecutor: ExecutorService? = null

    @Volatile
    private var acceptThread: Thread? = null

    val isRunning: Boolean
        get() = running.get() && boundPort > 0 && serverSocket?.isClosed == false

    val port: Int
        get() = boundPort

    val activeSocketCount: Int
        get() = activeSockets.size

    /**
     * Starts the loopback proxy idempotently and returns the bound ephemeral port on `127.0.0.1`.
     */
    @Throws(IOException::class)
    fun start(): Int = synchronized(lifecycleLock) {
        val existing = serverSocket
        if (running.get() && existing != null && !existing.isClosed && boundPort > 0) {
            return boundPort
        }

        val loopback = InetAddress.getByName(LOOPBACK_ADDRESS)
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(loopback, 0), SERVER_BACKLOG)
        }
        val threadCounter = AtomicInteger(1)
        val executor = ThreadPoolExecutor(
            CORE_WORKER_THREADS,
            MAX_WORKER_THREADS,
            WORKER_KEEP_ALIVE_SEC,
            TimeUnit.SECONDS,
            SynchronousQueue(),
            { task ->
                Thread(task, "sdm-doh-proxy-${threadCounter.getAndIncrement()}").apply {
                    isDaemon = true
                }
            },
            ThreadPoolExecutor.AbortPolicy()
        ).apply {
            allowCoreThreadTimeOut(true)
        }

        serverSocket = ss
        boundPort = ss.localPort
        workerExecutor = executor
        running.set(true)

        val acceptor = Thread({ acceptLoop(ss, executor) }, "sdm-doh-proxy-accept").apply {
            isDaemon = true
            start()
        }
        acceptThread = acceptor

        logDebug("LocalDohProxyServer started on $LOOPBACK_ADDRESS:$boundPort")
        boundPort
    }

    /**
     * Stops the loopback proxy and tears down all active sockets and worker threads cleanly.
     */
    fun stop() = synchronized(lifecycleLock) {
        val wasRunning = running.getAndSet(false)
        val ss = serverSocket
        val executor = workerExecutor
        val acceptor = acceptThread

        serverSocket = null
        boundPort = -1
        workerExecutor = null
        acceptThread = null

        runCatching { ss?.close() }

        // Close every active client and upstream socket immediately to unblock relay threads.
        // Use toTypedArray() rather than Kotlin's toList() to avoid NoSuchElementException
        // when worker threads concurrently remove sockets from ConcurrentHashMap.KeySetView.
        val snapshot = activeSockets.toTypedArray()
        activeSockets.clear()
        for (sock in snapshot) {
            runCatching { sock.close() }
        }

        runCatching { executor?.shutdownNow() }
        if (acceptor != null && acceptor !== Thread.currentThread()) {
            runCatching { acceptor.interrupt() }
            runCatching { acceptor.join(500L) }
        }

        if (wasRunning) {
            logDebug("LocalDohProxyServer stopped cleanly")
        }
    }

    override fun close() {
        stop()
    }

    private fun acceptLoop(ss: ServerSocket, executor: ExecutorService) {
        while (running.get() && !ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (_: Throwable) {
                if (!running.get() || ss.isClosed) break
                continue
            }
            if (!running.get()) {
                runCatching { client.close() }
                break
            }
            if (activeSockets.size >= MAX_ACTIVE_SOCKETS) {
                runCatching { sendSimpleError(client.getOutputStream(), 503, "Service Unavailable") }
                runCatching { client.close() }
                continue
            }
            activeSockets.add(client)
            runCatching {
                executor.execute {
                    handleClientConnection(client, executor)
                }
            }.onFailure {
                activeSockets.remove(client)
                runCatching { client.close() }
            }
        }
    }

    private fun handleClientConnection(client: Socket, executor: ExecutorService) {
        try {
            client.tcpNoDelay = true
            client.soTimeout = headerReadTimeoutMs

            val clientIn = BufferedInputStream(client.getInputStream(), BUFFER_SIZE)
            val clientOut = client.getOutputStream()

            val headerBlock = readHttpHeaderBlock(clientIn) ?: return
            val lines = headerBlock.split("\r\n")
            if (lines.isEmpty()) return

            val requestLineParts = lines[0].trim().split(' ')
            if (requestLineParts.size < 2) {
                sendSimpleError(clientOut, 400, "Bad Request")
                return
            }

            val method = requestLineParts[0].uppercase(Locale.US)
            val target = requestLineParts[1]
            val httpVersion = if (requestLineParts.size >= 3 && requestLineParts[2].startsWith("HTTP/")) {
                requestLineParts[2]
            } else {
                "HTTP/1.1"
            }

            val headers = ArrayList<Pair<String, String>>(lines.size)
            for (i in 1 until lines.size) {
                val line = lines[i]
                if (line.isEmpty()) continue
                val colonIdx = line.indexOf(':')
                if (colonIdx <= 0) continue
                val name = line.substring(0, colonIdx).trim()
                val value = line.substring(colonIdx + 1).trim()
                headers.add(name to value)
            }

            if (method == "CONNECT") {
                handleConnectTunnel(
                    target = target,
                    client = client,
                    clientIn = clientIn,
                    clientOut = clientOut,
                    executor = executor
                )
            } else {
                handlePlainHttp(
                    method = method,
                    target = target,
                    httpVersion = httpVersion,
                    headers = headers,
                    client = client,
                    clientIn = clientIn,
                    clientOut = clientOut
                )
            }
        } catch (_: Throwable) {
            // Normal client disconnect, timeout, or server shutdown
        } finally {
            activeSockets.remove(client)
            runCatching { client.close() }
        }
    }

    private fun handleConnectTunnel(
        target: String,
        client: Socket,
        clientIn: BufferedInputStream,
        clientOut: OutputStream,
        executor: ExecutorService
    ) {
        val hostPort = parseAuthority(target, defaultPort = 443)
        if (hostPort == null || isSelfLoop(hostPort.first, hostPort.second)) {
            sendSimpleError(clientOut, 400, "Bad Request")
            return
        }

        val upstream = try {
            connectUpstream(hostPort.first, hostPort.second)
        } catch (t: Throwable) {
            logDebug("CONNECT upstream failed for ${hostPort.first}:${hostPort.second}: ${t.message}")
            sendSimpleError(clientOut, 502, "Bad Gateway")
            return
        }

        activeSockets.add(upstream)
        try {
            // Apply bounded idle read timeout so abandoned WebView video sockets close promptly
            // and stop occupying concurrent CDN connection slots alongside download engines.
            val effectiveTunnelTimeoutMs = tunnelIdleTimeoutMs.coerceAtLeast(0)
            client.soTimeout = effectiveTunnelTimeoutMs
            upstream.soTimeout = effectiveTunnelTimeoutMs
            upstream.tcpNoDelay = true

            clientOut.write(CONNECT_ESTABLISHED_RESPONSE)
            clientOut.flush()

            val upstreamIn = upstream.getInputStream()
            val upstreamOut = upstream.getOutputStream()
            val lastActivityNs = AtomicLong(System.nanoTime())

            val downToClient = executor.submit {
                try {
                    pumpTunnelStream(upstreamIn, clientOut, effectiveTunnelTimeoutMs, lastActivityNs)
                    runCatching { client.shutdownOutput() }
                } catch (_: Throwable) {
                    runCatching { client.close() }
                    runCatching { upstream.close() }
                }
            }

            try {
                pumpTunnelStream(clientIn, upstreamOut, effectiveTunnelTimeoutMs, lastActivityNs)
                runCatching { upstream.shutdownOutput() }
            } catch (_: Throwable) {
                runCatching { upstream.close() }
                runCatching { client.close() }
            }

            runCatching { downToClient.get() }
        } finally {
            activeSockets.remove(upstream)
            runCatching { upstream.close() }
        }
    }

    private fun handlePlainHttp(
        method: String,
        target: String,
        httpVersion: String,
        headers: List<Pair<String, String>>,
        client: Socket,
        clientIn: BufferedInputStream,
        clientOut: OutputStream
    ) {
        val parsedTarget = parsePlainHttpTarget(target, headers)
        if (parsedTarget == null || isSelfLoop(parsedTarget.host, parsedTarget.port)) {
            sendSimpleError(clientOut, 400, "Bad Request")
            return
        }

        val upstream = try {
            connectUpstream(parsedTarget.host, parsedTarget.port)
        } catch (t: Throwable) {
            logDebug("HTTP upstream failed for ${parsedTarget.host}:${parsedTarget.port}: ${t.message}")
            sendSimpleError(clientOut, 502, "Bad Gateway")
            return
        }

        activeSockets.add(upstream)
        try {
            upstream.tcpNoDelay = true
            upstream.soTimeout = PLAIN_HTTP_IO_TIMEOUT_MS
            client.soTimeout = PLAIN_HTTP_IO_TIMEOUT_MS

            var hasHostHeader = false
            var contentLength = 0L
            var isChunked = false

            val headerOut = StringBuilder(512)
            headerOut.append(method)
                .append(' ')
                .append(parsedTarget.originPath)
                .append(' ')
                .append(httpVersion)
                .append("\r\n")

            for ((name, value) in headers) {
                val lower = name.lowercase(Locale.US)
                when (lower) {
                    "proxy-connection",
                    "proxy-authorization",
                    "connection",
                    "keep-alive" -> continue
                    "host" -> hasHostHeader = true
                    "content-length" -> contentLength = value.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    "transfer-encoding" -> {
                        if (value.contains("chunked", ignoreCase = true)) {
                            isChunked = true
                        }
                    }
                }
                headerOut.append(name).append(": ").append(value).append("\r\n")
            }

            if (!hasHostHeader) {
                val hostVal = if (parsedTarget.port == 80) {
                    parsedTarget.hostHeader
                } else {
                    "${parsedTarget.hostHeader}:${parsedTarget.port}"
                }
                headerOut.append("Host: ").append(hostVal).append("\r\n")
            }
            headerOut.append("Connection: close\r\n\r\n")

            val upstreamOut = upstream.getOutputStream()
            upstreamOut.write(headerOut.toString().toByteArray(Charsets.ISO_8859_1))

            if (isChunked) {
                copyChunkedBody(clientIn, upstreamOut)
            } else if (contentLength > 0L) {
                copyExactBytes(clientIn, upstreamOut, contentLength)
            }
            upstreamOut.flush()

            // Relay full upstream HTTP response back to client until EOF
            pumpStream(upstream.getInputStream(), clientOut)
            clientOut.flush()
        } finally {
            activeSockets.remove(upstream)
            runCatching { upstream.close() }
        }
    }

    @Throws(IOException::class)
    private fun connectUpstream(host: String, port: Int): Socket {
        if (blockLocalUpstreams && isBlockedLocalHostName(host)) {
            throw IOException("Blocked local upstream host: $host")
        }
        val addresses = dns.lookup(host)
        if (addresses.isEmpty()) {
            throw IOException("No DNS addresses returned for $host")
        }
        val allowedAddresses = if (blockLocalUpstreams) {
            addresses.filterNot { isBlockedLocalOrPrivateAddress(it) }
        } else {
            addresses
        }
        if (allowedAddresses.isEmpty()) {
            throw IOException("Blocked local or private upstream address for $host")
        }

        var lastError: IOException? = null
        for (addr in allowedAddresses) {
            if (!running.get()) {
                throw IOException("Proxy server stopped")
            }
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(addr, port), connectTimeoutMs)
                return socket
            } catch (e: IOException) {
                lastError = e
                runCatching { socket.close() }
            }
        }
        throw lastError ?: IOException("Unable to connect to $host:$port")
    }

    private fun isSelfLoop(host: String, port: Int): Boolean {
        if (port != boundPort || boundPort <= 0) return false
        val lower = host.trim().lowercase(Locale.US)
        return lower == LOOPBACK_ADDRESS || lower == "localhost" || lower == "::1" || lower == "[::1]"
    }

    private data class PlainHttpTarget(
        val host: String,
        val hostHeader: String,
        val port: Int,
        val originPath: String
    )

    private fun parsePlainHttpTarget(
        rawTarget: String,
        headers: List<Pair<String, String>>
    ): PlainHttpTarget? {
        if (rawTarget.startsWith("http://", ignoreCase = true)) {
            val uri = runCatching { URI(rawTarget) }.getOrNull() ?: return null
            val rawHost = uri.host ?: return null
            val cleanHost = rawHost.removePrefix("[").removeSuffix("]")
            val port = if (uri.port > 0) uri.port else 80
            if (port !in 1..65_535) return null
            val pathPart = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
            val queryPart = uri.rawQuery?.let { "?$it" }.orEmpty()
            return PlainHttpTarget(
                host = cleanHost,
                hostHeader = rawHost,
                port = port,
                originPath = pathPart + queryPart
            )
        }

        // Origin-form request: derive host & port from Host header
        val hostHeaderVal = headers.firstOrNull { it.first.equals("Host", ignoreCase = true) }
            ?.second
            ?.trim()
            ?: return null
        val hostPort = parseAuthority(hostHeaderVal, defaultPort = 80) ?: return null
        val formattedHostHeader = if (hostPort.first.contains(':')) "[${hostPort.first}]" else hostPort.first
        val originPath = if (rawTarget.startsWith("/")) rawTarget else "/$rawTarget"
        return PlainHttpTarget(
            host = hostPort.first,
            hostHeader = formattedHostHeader,
            port = hostPort.second,
            originPath = originPath
        )
    }

    private fun parseAuthority(authority: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = authority.trim()
        if (trimmed.isEmpty()) return null

        val host: String
        val port: Int
        if (trimmed.startsWith('[')) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx <= 1) return null
            host = trimmed.substring(1, closeIdx)
            val rest = trimmed.substring(closeIdx + 1)
            port = when {
                rest.isEmpty() -> defaultPort
                rest.startsWith(':') -> rest.substring(1).toIntOrNull() ?: return null
                else -> return null
            }
        } else {
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx > 0 && trimmed.indexOf(':') == colonIdx) {
                host = trimmed.substring(0, colonIdx)
                port = trimmed.substring(colonIdx + 1).toIntOrNull() ?: return null
            } else {
                host = trimmed
                port = defaultPort
            }
        }

        if (host.isBlank() || port !in 1..65_535) return null
        return host to port
    }

    @Throws(IOException::class)
    private fun readHttpHeaderBlock(input: InputStream): String? {
        val out = ByteArrayOutputStream(512)
        var state = 0 // tracks \r\n\r\n
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else null
            }
            out.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> return out.toString(Charsets.ISO_8859_1.name())
                b == '\r'.code -> 1
                else -> 0
            }
        }
        throw IOException("HTTP header block exceeded $MAX_HEADER_BYTES bytes")
    }

    @Throws(IOException::class)
    private fun copyExactBytes(input: InputStream, output: OutputStream, byteCount: Long) {
        var remaining = byteCount
        val buffer = ByteArray(BUFFER_SIZE)
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val n = input.read(buffer, 0, toRead)
            if (n == -1) break
            output.write(buffer, 0, n)
            remaining -= n
        }
    }

    @Throws(IOException::class)
    private fun copyChunkedBody(input: InputStream, output: OutputStream) {
        while (true) {
            val sizeLine = readLineCrLf(input) ?: break
            output.write(sizeLine)
            val sizeText = String(sizeLine, Charsets.ISO_8859_1).trim().substringBefore(';').trim()
            val chunkSize = sizeText.toLongOrNull(16) ?: break
            if (chunkSize == 0L) {
                // Forward optional trailer headers until empty CRLF line
                while (true) {
                    val trailer = readLineCrLf(input) ?: break
                    output.write(trailer)
                    if (trailer.size <= 2 && String(trailer, Charsets.ISO_8859_1) == "\r\n") {
                        break
                    }
                }
                break
            }
            copyExactBytes(input, output, chunkSize + 2L) // chunk data + trailing CRLF
        }
    }

    @Throws(IOException::class)
    private fun readLineCrLf(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(64)
        var prev = -1
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toByteArray()
            }
            out.write(b)
            if (prev == '\r'.code && b == '\n'.code) {
                return out.toByteArray()
            }
            prev = b
        }
        throw IOException("Chunk line exceeded limit")
    }

    @Throws(IOException::class)
    private fun pumpStream(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            output.write(buffer, 0, read)
            output.flush()
        }
    }

    @Throws(IOException::class)
    private fun pumpTunnelStream(
        input: InputStream,
        output: OutputStream,
        idleTimeoutMs: Int,
        lastActivityNs: AtomicLong
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        val timeoutThresholdMs = if (idleTimeoutMs > 0) {
            idleTimeoutMs.toLong() - minOf(20L, (idleTimeoutMs / 10).toLong())
        } else {
            0L
        }
        while (true) {
            val read = try {
                input.read(buffer)
            } catch (e: SocketTimeoutException) {
                if (idleTimeoutMs <= 0) continue
                val idleMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastActivityNs.get())
                if (idleMs >= timeoutThresholdMs) {
                    throw e
                }
                continue
            }
            if (read == -1) break
            lastActivityNs.set(System.nanoTime())
            output.write(buffer, 0, read)
            output.flush()
        }
    }

    private fun sendSimpleError(out: OutputStream, statusCode: Int, reason: String) {
        runCatching {
            val payload = "HTTP/1.1 $statusCode $reason\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n"
            out.write(payload.toByteArray(Charsets.ISO_8859_1))
            out.flush()
        }
    }

    companion object {
        private const val TAG = "SDM_DOH_PROXY"
        const val LOOPBACK_ADDRESS = "127.0.0.1"
        private const val SERVER_BACKLOG = 64
        private const val CORE_WORKER_THREADS = 4
        private const val MAX_WORKER_THREADS = 64
        private const val WORKER_KEEP_ALIVE_SEC = 30L
        private const val MAX_ACTIVE_SOCKETS = 128
        private const val BUFFER_SIZE = 8_192
        private const val MAX_HEADER_BYTES = 64 * 1024
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val DEFAULT_HEADER_READ_TIMEOUT_MS = 15_000
        const val DEFAULT_TUNNEL_IDLE_TIMEOUT_MS = 60_000
        private const val PLAIN_HTTP_IO_TIMEOUT_MS = 30_000

        private val CONNECT_ESTABLISHED_RESPONSE =
            "HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1)

        internal fun isBlockedLocalHostName(host: String): Boolean {
            val lower = host.trim().trimEnd('.').lowercase(Locale.US)
            return lower == "localhost" ||
                lower.endsWith(".localhost") ||
                lower == "0.0.0.0" ||
                lower == "::1" ||
                lower == "[::1]" ||
                lower == "::" ||
                lower == "[::]"
        }

        internal fun isBlockedLocalOrPrivateAddress(address: InetAddress): Boolean {
            if (address.isLoopbackAddress ||
                address.isAnyLocalAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                return true
            }
            val bytes = address.address
            if (bytes.size == 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                // 0.0.0.0/8 ("this host"), 100.64.0.0/10 (CGNAT), 127.0.0.0/8, 169.254.0.0/16
                if (b0 == 0 || b0 == 127) return true
                if (b0 == 100 && (b1 and 0xC0) == 64) return true
                if (b0 == 169 && b1 == 254) return true
            } else if (bytes.size == 16) {
                val b0 = bytes[0].toInt() and 0xFF
                // Unique Local IPv6 addresses (fc00::/7)
                if ((b0 and 0xFE) == 0xFC) return true
            }
            return false
        }

        private fun logDebug(message: String) {
            runCatching { AppLog.d(TAG, message) }
        }
    }
}
