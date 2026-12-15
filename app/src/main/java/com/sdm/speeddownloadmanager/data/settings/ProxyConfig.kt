package com.sdm.speeddownloadmanager.data.settings

import java.net.InetSocketAddress
import java.net.Proxy

enum class ProxyType {
    NONE,
    HTTP,
    SOCKS5
}

enum class ProxyValidationError {
    INVALID_HOST,
    INVALID_PORT
}

data class ProxyConfig(
    val type: ProxyType = ProxyType.NONE,
    val host: String = "",
    val port: Int = 0,
    val username: String = "",
    val password: String = ""
) {
    val isEnabled: Boolean
        get() = type != ProxyType.NONE

    val normalizedHost: String
        get() = host.trim()

    val normalizedUsername: String
        get() = username.trim()

    val isHostValid: Boolean
        get() = isValidHost(host)

    val isPortValid: Boolean
        get() = port in MIN_PORT..MAX_PORT

    val isValid: Boolean
        get() = !isEnabled || (isHostValid && isPortValid)

    val hasCredentials: Boolean
        get() = normalizedUsername.isNotEmpty() || password.isNotEmpty()

    fun validate(): ProxyValidationError? {
        if (!isEnabled) return null
        if (!isHostValid) return ProxyValidationError.INVALID_HOST
        if (!isPortValid) return ProxyValidationError.INVALID_PORT
        return null
    }

    /**
     * Constructs a [java.net.Proxy] for this configuration without triggering blocking DNS
     * resolution on the calling thread.
     *
     * Returns [Proxy.NO_PROXY] when [type] is [ProxyType.NONE], or `null` when enabled with an
     * invalid host/port.
     */
    fun toJavaProxy(): Proxy? {
        return when (type) {
            ProxyType.NONE -> Proxy.NO_PROXY
            ProxyType.HTTP -> {
                if (!isHostValid || !isPortValid) return null
                Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(normalizedHost, port))
            }
            ProxyType.SOCKS5 -> {
                if (!isHostValid || !isPortValid) return null
                Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(normalizedHost, port))
            }
        }
    }

    fun sanitizedForStorage(): ProxyConfig {
        return if (type == ProxyType.NONE) {
            ProxyConfig(
                type = ProxyType.NONE,
                host = normalizedHost,
                port = port.coerceIn(0, MAX_PORT),
                username = normalizedUsername,
                password = password
            )
        } else {
            copy(
                host = normalizedHost,
                port = port.coerceIn(0, MAX_PORT),
                username = normalizedUsername
            )
        }
    }

    companion object {
        const val MIN_PORT = 1
        const val MAX_PORT = 65_535
        const val DEFAULT_HTTP_PORT = 8080
        const val DEFAULT_SOCKS_PORT = 1080

        private val HOST_REGEX = Regex("^[A-Za-z0-9._:\\[\\]-]+$")

        fun isValidHost(rawHost: String): Boolean {
            if (rawHost.any { it == '\r' || it == '\n' || it == '\u0000' }) return false
            val trimmed = rawHost.trim()
            if (trimmed.isEmpty() || trimmed.length > 253) return false
            if (trimmed.contains("://") || trimmed.contains('/') || trimmed.contains('@')) return false
            if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it == '\u007F' }) return false
            if (trimmed.startsWith('.') || trimmed.endsWith('.')) return false
            if (trimmed.contains("..")) return false
            // Bracketed IPv6 literal, e.g. [::1] or [2001:db8::1]
            if (trimmed.startsWith('[') || trimmed.endsWith(']')) {
                return trimmed.startsWith('[') &&
                    trimmed.endsWith(']') &&
                    trimmed.length >= 4 &&
                    trimmed.substring(1, trimmed.length - 1).contains(':') &&
                    HOST_REGEX.matches(trimmed)
            }
            // Reject host:port accidentally pasted into host field (unless bare IPv6 with >=2 colons)
            val colonCount = trimmed.count { it == ':' }
            if (colonCount == 1) return false
            return HOST_REGEX.matches(trimmed)
        }
    }
}
