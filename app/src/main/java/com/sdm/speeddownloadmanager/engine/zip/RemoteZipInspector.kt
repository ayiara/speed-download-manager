package com.sdm.speeddownloadmanager.engine.zip

import com.sdm.speeddownloadmanager.browser.BrowserUserAgentProvider
import com.sdm.speeddownloadmanager.engine.MultiThreadDownloadEngine
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Inspects a remote .zip archive over HTTP Range requests without downloading the whole archive.
 * Supports CDN redirect resolution, ZIP signature validation, strict HTTP 206 verification,
 * and standard ZIP + ZIP64 Central Directory structures.
 */
class RemoteZipInspector(
    private val okHttpClient: OkHttpClient,
    private val clientProvider: (() -> OkHttpClient)? = null
) {
    private fun resolveClient(): OkHttpClient = clientProvider?.invoke() ?: okHttpClient

    private data class InitialProbe(
        val finalUrl: String,
        val totalBytes: Long
    )

    suspend fun inspect(
        url: String,
        cookie: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        sourcePageUrl: String? = null
    ): RemoteZipArchive = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        val probe = probeInitialZipHeader(cleanUrl, cookie, referer, userAgent)
        val finalUrl = probe.finalUrl
        val totalSize = probe.totalBytes

        if (totalSize < EOCD_MIN_SIZE) {
            throw ZipPeekException(
                error = ZipPeekError.FILE_TOO_SMALL,
                detail = "totalSize=$totalSize < $EOCD_MIN_SIZE"
            )
        }

        // 1. Fetch tail bytes (up to 65,577 bytes to include ZIP64 EOCD Locator) to locate End of Central Directory (EOCD)
        val tailStart = (totalSize - MAX_EOCD_SEARCH_BYTES).coerceAtLeast(0L)
        val tailBytes = fetchStrictByteRange(
            url = finalUrl,
            start = tailStart,
            endInclusive = totalSize - 1L,
            cookie = cookie,
            referer = referer,
            userAgent = userAgent,
            stage = "EOCD_TAIL"
        )

        val eocdPos = findEocdOffset(tailBytes)
            ?: throw ZipPeekException(
                error = ZipPeekError.EOCD_NOT_FOUND,
                detail = "EOCD signature not found in last ${tailBytes.size} bytes of $finalUrl"
            )

        var cdSize = readUIntLE(tailBytes, eocdPos + 12)
        var cdOffset = readUIntLE(tailBytes, eocdPos + 16)

        // 2. Check for ZIP64 EOCD Locator immediately preceding EOCD (20 bytes before eocdPos)
        if (eocdPos >= ZIP64_LOCATOR_SIZE &&
            readIntLE(tailBytes, eocdPos - ZIP64_LOCATOR_SIZE) == SIG_ZIP64_EOCD_LOCATOR
        ) {
            val zip64EocdOffset = readLongLE(tailBytes, eocdPos - ZIP64_LOCATOR_SIZE + 8)
            if (zip64EocdOffset in 0L until totalSize) {
                val z64End = (zip64EocdOffset + ZIP64_EOCD_FIXED_SIZE - 1L).coerceAtMost(totalSize - 1L)
                val z64Bytes = fetchStrictByteRange(
                    url = finalUrl,
                    start = zip64EocdOffset,
                    endInclusive = z64End,
                    cookie = cookie,
                    referer = referer,
                    userAgent = userAgent,
                    stage = "ZIP64_EOCD"
                )
                if (z64Bytes.size >= ZIP64_EOCD_FIXED_SIZE &&
                    readIntLE(z64Bytes, 0) == SIG_ZIP64_EOCD
                ) {
                    cdSize = readLongLE(z64Bytes, 40)
                    cdOffset = readLongLE(z64Bytes, 48)
                }
            }
        }

        if (cdSize <= 0L || cdOffset < 0L || cdOffset + cdSize > totalSize) {
            throw ZipPeekException(
                error = ZipPeekError.INVALID_CENTRAL_DIRECTORY,
                detail = "Invalid CD bounds offset=$cdOffset size=$cdSize total=$totalSize"
            )
        }
        if (cdSize > MAX_CENTRAL_DIRECTORY_BYTES) {
            throw ZipPeekException(
                error = ZipPeekError.CENTRAL_DIRECTORY_TOO_LARGE,
                detail = "CD size=$cdSize exceeds limit=$MAX_CENTRAL_DIRECTORY_BYTES"
            )
        }

        // 3. Fetch the entire Central Directory block in a single strict HTTP 206 Range request
        val cdBytes = fetchStrictByteRange(
            url = finalUrl,
            start = cdOffset,
            endInclusive = cdOffset + cdSize - 1L,
            cookie = cookie,
            referer = referer,
            userAgent = userAgent,
            stage = "CENTRAL_DIRECTORY"
        )

        val entries = parseCentralDirectory(cdBytes)
        AppLog.d(
            TAG,
            "Inspected remote ZIP (finalUrl=$finalUrl): total=${totalSize}B, cdSize=${cdSize}B, entries=${entries.size}"
        )

        RemoteZipArchive(
            url = finalUrl,
            totalArchiveBytes = totalSize,
            entries = entries,
            cookie = cookie,
            referer = referer,
            userAgent = userAgent,
            sourcePageUrl = sourcePageUrl
        )
    }

    private suspend fun probeInitialZipHeader(
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?
    ): InitialProbe {
        currentCoroutineContext().ensureActive()
        val rangeReq = Request.Builder()
            .url(url)
            .get()
            .header("Range", "bytes=0-15")
            .applyHeaders(cookie, referer, userAgent)
            .build()

        val call = resolveClient().newCall(rangeReq)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                val httpCode = response.code
                val finalUrl = response.request.url.toString()
                val contentType = response.header("Content-Type").orEmpty()
                val contentRange = response.header("Content-Range")
                val parsedTotal = parseTotalFromContentRange(contentRange)
                    ?: response.header("Content-Length")?.toLongOrNull()

                // Read at most 16 bytes safely without ever draining a full 200 OK body
                val headBytes = if (httpCode == 206 || httpCode == 200) {
                    readAtMostBytes(response.body?.byteStream(), PROBE_BYTES_COUNT)
                } else {
                    ByteArray(0)
                }

                // Abort immediately if the server ignored Range and returned 200 OK
                if (httpCode == 200) {
                    call.cancel()
                }

                AppLog.d(
                    TAG,
                    "Probe bytes=0-15: code=$httpCode, finalUrl=$finalUrl, contentType=$contentType, " +
                        "contentRange=$contentRange, totalBytes=$parsedTotal, head4=${formatFirst4Hex(headBytes)}"
                )

                // 1. Detect HTML page response (Content-Type or leading HTML tags)
                if (isHtmlResponse(contentType, headBytes)) {
                    throw ZipPeekException(
                        error = ZipPeekError.HTML_RESPONSE,
                        httpCode = httpCode,
                        detail = "HTML response detected (contentType=$contentType, head4=${formatFirst4Hex(headBytes)})"
                    )
                }

                // 2. Non-2xx HTTP response
                if (!response.isSuccessful) {
                    throw ZipPeekException(
                        error = ZipPeekError.HTTP_ERROR,
                        httpCode = httpCode,
                        detail = "HTTP $httpCode during initial ZIP probe"
                    )
                }

                // 3. Validate ZIP magic signature (PK\x03\x04 or PK\x05\x06)
                if (headBytes.size < 4) {
                    if (parsedTotal != null && parsedTotal < EOCD_MIN_SIZE) {
                        throw ZipPeekException(
                            error = ZipPeekError.FILE_TOO_SMALL,
                            detail = "headBytes=${headBytes.size}, total=$parsedTotal"
                        )
                    }
                    throw ZipPeekException(
                        error = ZipPeekError.NOT_A_ZIP_ARCHIVE,
                        detail = "Fewer than 4 bytes returned (${headBytes.size})"
                    )
                }

                if (!hasValidZipSignature(headBytes)) {
                    throw ZipPeekException(
                        error = ZipPeekError.NOT_A_ZIP_ARCHIVE,
                        detail = "Invalid ZIP signature: ${formatFirst4Hex(headBytes)}"
                    )
                }

                // 4. Require HTTP 206 Partial Content for remote range peeking
                if (httpCode != 206) {
                    throw ZipPeekException(
                        error = ZipPeekError.RANGE_NOT_SUPPORTED,
                        httpCode = httpCode,
                        detail = "Expected HTTP 206 on initial probe, got HTTP $httpCode"
                    )
                }

                val totalBytes = parseTotalFromContentRange(contentRange)
                    ?: probeTotalViaHead(finalUrl, cookie, referer, userAgent)
                    ?: throw ZipPeekException(
                        error = ZipPeekError.RANGE_NOT_SUPPORTED,
                        httpCode = httpCode,
                        detail = "Missing total byte length in Content-Range ($contentRange)"
                    )

                return InitialProbe(
                    finalUrl = finalUrl,
                    totalBytes = totalBytes
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ZipPeekException) {
            throw e
        } catch (e: IOException) {
            AppLog.w(TAG, "Network error during ZIP probe: ${e.message}")
            throw ZipPeekException(
                error = ZipPeekError.NETWORK_ERROR,
                detail = e.message,
                cause = e
            )
        } finally {
            cancelHandle.dispose()
        }
    }

    private suspend fun probeTotalViaHead(
        url: String,
        cookie: String?,
        referer: String?,
        userAgent: String?
    ): Long? {
        currentCoroutineContext().ensureActive()
        val headReq = Request.Builder()
            .url(url)
            .head()
            .applyHeaders(cookie, referer, userAgent)
            .build()

        val call = resolveClient().newCall(headReq)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { response ->
                val length = response.header("Content-Length")?.toLongOrNull()
                AppLog.d(TAG, "HEAD fallback: code=${response.code}, contentLength=$length")
                length?.takeIf { it > 0L }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        } finally {
            cancelHandle.dispose()
        }
    }

    private suspend fun fetchStrictByteRange(
        url: String,
        start: Long,
        endInclusive: Long,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        stage: String
    ): ByteArray {
        currentCoroutineContext().ensureActive()
        val expectedBytes = (endInclusive - start + 1L).coerceAtLeast(1L)
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Range", "bytes=$start-$endInclusive")
            .applyHeaders(cookie, referer, userAgent)
            .build()

        val call = resolveClient().newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                val httpCode = response.code
                val contentRange = response.header("Content-Range")
                val totalFromRange = parseTotalFromContentRange(contentRange)

                AppLog.d(
                    TAG,
                    "$stage range bytes=$start-$endInclusive: code=$httpCode, " +
                        "contentRange=$contentRange, totalBytes=$totalFromRange"
                )

                // Strictly enforce HTTP 206: if server returns 200 OK (ignoring Range), abort immediately without reading body
                if (httpCode == 200) {
                    call.cancel()
                    throw ZipPeekException(
                        error = ZipPeekError.RANGE_NOT_SUPPORTED,
                        httpCode = httpCode,
                        detail = "$stage received HTTP 200 instead of 206"
                    )
                }

                if (httpCode != 206) {
                    call.cancel()
                    throw ZipPeekException(
                        error = ZipPeekError.HTTP_ERROR,
                        httpCode = httpCode,
                        detail = "$stage expected HTTP 206, received HTTP $httpCode"
                    )
                }

                val stream = response.body?.byteStream()
                    ?: throw ZipPeekException(
                        error = ZipPeekError.NETWORK_ERROR,
                        detail = "$stage returned empty response body"
                    )

                val data = readAtMostBytes(stream, expectedBytes.toInt())
                AppLog.d(
                    TAG,
                    "$stage read ${data.size}B (expected ${expectedBytes}B), head4=${formatFirst4Hex(data)}"
                )
                data
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ZipPeekException) {
            throw e
        } catch (e: IOException) {
            AppLog.w(TAG, "$stage network error: ${e.message}")
            throw ZipPeekException(
                error = ZipPeekError.NETWORK_ERROR,
                detail = e.message,
                cause = e
            )
        } finally {
            cancelHandle.dispose()
        }
    }

    private suspend fun readAtMostBytes(
        inputStream: java.io.InputStream?,
        maxBytes: Int
    ): ByteArray = withContext(Dispatchers.IO) {
        if (inputStream == null || maxBytes <= 0) return@withContext ByteArray(0)
        val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buffer = ByteArray(minOf(maxBytes, 16 * 1024))
        var remaining = maxBytes
        while (remaining > 0) {
            currentCoroutineContext().ensureActive()
            val read = inputStream.read(buffer, 0, minOf(buffer.size, remaining))
            if (read == -1) break
            out.write(buffer, 0, read)
            remaining -= read
        }
        out.toByteArray()
    }

    private fun isHtmlResponse(contentType: String, headBytes: ByteArray): Boolean {
        if (contentType.contains("text/html", ignoreCase = true) ||
            contentType.contains("application/xhtml+xml", ignoreCase = true)
        ) {
            return true
        }
        if (headBytes.size < 4) return false

        // Skip optional UTF-8 BOM and leading ASCII whitespace
        var idx = 0
        if ((headBytes[0].toInt() and 0xFF) == 0xEF &&
            (headBytes[1].toInt() and 0xFF) == 0xBB &&
            (headBytes[2].toInt() and 0xFF) == 0xBF
        ) {
            idx = 3
        }
        while (idx < headBytes.size) {
            val ch = headBytes[idx].toInt() and 0xFF
            if (ch == 0x20 || ch == 0x09 || ch == 0x0A || ch == 0x0D) {
                idx++
            } else {
                break
            }
        }
        if (headBytes.size - idx < 4) return false

        val prefix = String(headBytes, idx, 4, StandardCharsets.US_ASCII)
        return prefix.equals("<!DO", ignoreCase = true) ||
            prefix.equals("<htm", ignoreCase = true) ||
            prefix.startsWith("<HTM")
    }

    private fun hasValidZipSignature(headBytes: ByteArray): Boolean {
        if (headBytes.size < 4) return false
        val b0 = headBytes[0].toInt() and 0xFF
        val b1 = headBytes[1].toInt() and 0xFF
        val b2 = headBytes[2].toInt() and 0xFF
        val b3 = headBytes[3].toInt() and 0xFF
        val isLocalHeader = b0 == 0x50 && b1 == 0x4B && b2 == 0x03 && b3 == 0x04
        val isEmptyArchive = b0 == 0x50 && b1 == 0x4B && b2 == 0x05 && b3 == 0x06
        return isLocalHeader || isEmptyArchive
    }

    private fun formatFirst4Hex(bytes: ByteArray): String {
        if (bytes.isEmpty()) return "<empty>"
        val count = minOf(4, bytes.size)
        return buildString {
            for (i in 0 until count) {
                if (i > 0) append(' ')
                val v = bytes[i].toInt() and 0xFF
                append(HEX_DIGITS[v ushr 4])
                append(HEX_DIGITS[v and 0x0F])
            }
        }
    }

    private fun findEocdOffset(tail: ByteArray): Int? {
        if (tail.size < EOCD_MIN_SIZE) return null
        var fallbackMatch: Int? = null
        for (i in (tail.size - EOCD_MIN_SIZE) downTo 0) {
            if (readIntLE(tail, i) == SIG_EOCD) {
                val commentLen = readUShortLE(tail, i + 20)
                if (i + EOCD_MIN_SIZE + commentLen == tail.size) {
                    return i
                }
                if (fallbackMatch == null) {
                    fallbackMatch = i
                }
            }
        }
        return fallbackMatch
    }

    private fun parseCentralDirectory(cdBytes: ByteArray): List<RemoteZipEntry> {
        val entries = ArrayList<RemoteZipEntry>()
        var offset = 0

        while (offset + CD_HEADER_FIXED_SIZE <= cdBytes.size) {
            if (readIntLE(cdBytes, offset) != SIG_CD_HEADER) {
                break
            }

            val generalFlag = readUShortLE(cdBytes, offset + 8)
            val method = readUShortLE(cdBytes, offset + 10)
            val crc32 = readUIntLE(cdBytes, offset + 16)
            var compressedSize = readUIntLE(cdBytes, offset + 20)
            var uncompressedSize = readUIntLE(cdBytes, offset + 24)
            val nameLen = readUShortLE(cdBytes, offset + 28)
            val extraLen = readUShortLE(cdBytes, offset + 30)
            val commentLen = readUShortLE(cdBytes, offset + 32)
            var localHeaderOffset = readUIntLE(cdBytes, offset + 42)

            val nameStart = offset + CD_HEADER_FIXED_SIZE
            val extraStart = nameStart + nameLen
            val nextOffset = extraStart + extraLen + commentLen
            if (nextOffset > cdBytes.size) break

            val isUtf8 = (generalFlag and 0x0800) != 0
            val charset = if (isUtf8) StandardCharsets.UTF_8 else StandardCharsets.ISO_8859_1
            val rawName = String(cdBytes, nameStart, nameLen, charset)
            val normalizedName = rawName.replace('\\', '/')
            if (normalizedName.indexOf('\u0000') >= 0) {
                AppLog.w(TAG, "Skipping ZIP entry containing NUL character at CD offset=$offset")
                offset = nextOffset
                continue
            }

            // Parse ZIP64 extra field (0x0001) when any 32-bit field is 0xFFFFFFFF
            if (compressedSize == ZIP64_SENTINEL ||
                uncompressedSize == ZIP64_SENTINEL ||
                localHeaderOffset == ZIP64_SENTINEL
            ) {
                var exPos = extraStart
                val exEnd = extraStart + extraLen
                while (exPos + 4 <= exEnd) {
                    val headerId = readUShortLE(cdBytes, exPos)
                    val dataSize = readUShortLE(cdBytes, exPos + 2)
                    val dataStart = exPos + 4
                    if (dataStart + dataSize > exEnd) break
                    if (headerId == EXTRA_ID_ZIP64) {
                        var cursor = dataStart
                        val fieldEnd = dataStart + dataSize
                        if (uncompressedSize == ZIP64_SENTINEL && cursor + 8 <= fieldEnd) {
                            uncompressedSize = readLongLE(cdBytes, cursor)
                            cursor += 8
                        }
                        if (compressedSize == ZIP64_SENTINEL && cursor + 8 <= fieldEnd) {
                            compressedSize = readLongLE(cdBytes, cursor)
                            cursor += 8
                        }
                        if (localHeaderOffset == ZIP64_SENTINEL && cursor + 8 <= fieldEnd) {
                            localHeaderOffset = readLongLE(cdBytes, cursor)
                        }
                        break
                    }
                    exPos = dataStart + dataSize
                }
            }

            val isDirectory = normalizedName.endsWith("/")
            val isEncrypted = (generalFlag and 0x0001) != 0
            val displayFileName = normalizedName.trimEnd('/').substringAfterLast('/').ifBlank { normalizedName }

            entries.add(
                RemoteZipEntry(
                    entryName = normalizedName,
                    fileName = displayFileName,
                    compressedSize = compressedSize.coerceAtLeast(0L),
                    uncompressedSize = uncompressedSize.coerceAtLeast(0L),
                    compressionMethod = method,
                    crc32 = crc32,
                    localHeaderOffset = localHeaderOffset,
                    isDirectory = isDirectory,
                    isEncrypted = isEncrypted
                )
            )

            offset = nextOffset
        }

        return entries
    }

    private fun Request.Builder.applyHeaders(
        cookie: String?,
        referer: String?,
        userAgent: String?
    ): Request.Builder {
        val sanitizedUserAgent = MultiThreadDownloadEngine.sanitizeHeaderValue(userAgent)
            ?: BrowserUserAgentProvider.getMobileUserAgent()
        header("User-Agent", sanitizedUserAgent)
        header("Accept-Encoding", "identity")
        header("Cache-Control", "no-cache")
        MultiThreadDownloadEngine.sanitizeHeaderValue(cookie)?.let { header("Cookie", it) }
        MultiThreadDownloadEngine.sanitizeHeaderValue(referer)?.let { header("Referer", it) }
        return this
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slashIdx = header.lastIndexOf('/')
        if (slashIdx == -1 || slashIdx >= header.length - 1) return null
        val totalPart = header.substring(slashIdx + 1).trim()
        if (totalPart == "*") return null
        return totalPart.toLongOrNull()
    }

    companion object {
        private const val TAG = "RemoteZipInspector"
        private const val PROBE_BYTES_COUNT = 16
        private const val EOCD_MIN_SIZE = 22
        private const val MAX_EOCD_SEARCH_BYTES = 65_577L
        private const val MAX_CENTRAL_DIRECTORY_BYTES = 32L * 1024L * 1024L
        private const val ZIP64_LOCATOR_SIZE = 20
        private const val ZIP64_EOCD_FIXED_SIZE = 56
        private const val CD_HEADER_FIXED_SIZE = 46

        private const val SIG_EOCD = 0x06054b50
        private const val SIG_ZIP64_EOCD_LOCATOR = 0x07064b50
        private const val SIG_ZIP64_EOCD = 0x06064b50
        private const val SIG_CD_HEADER = 0x02014b50
        private const val EXTRA_ID_ZIP64 = 0x0001
        private const val ZIP64_SENTINEL = 0xFFFFFFFFL
        private const val HEX_DIGITS = "0123456789ABCDEF"

        internal fun readUShortLE(bytes: ByteArray, offset: Int): Int {
            return (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        }

        internal fun readIntLE(bytes: ByteArray, offset: Int): Int {
            return (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        }

        internal fun readUIntLE(bytes: ByteArray, offset: Int): Long {
            return readIntLE(bytes, offset).toLong() and 0xFFFFFFFFL
        }

        internal fun readLongLE(bytes: ByteArray, offset: Int): Long {
            var result = 0L
            for (i in 0 until 8) {
                result = result or ((bytes[offset + i].toLong() and 0xFFL) shl (8 * i))
            }
            return result
        }
    }
}
