package com.sdm.speeddownloadmanager.engine.zip

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.engine.BandwidthLimiter
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.NonRetryableDownloadException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.Deflater

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemoteZipInspectorTest {

    @Test
    fun inspect_validZip_normalizesWindowsPaths_skipsNulEntries_andDetectsEncryption() = runBlocking {
        val zipBytes = buildInMemoryZip(
            listOf(
                RawZipSpec(
                    name = "docs\\nested\\readme.txt",
                    data = "Hello Speed Download Manager!".toByteArray(StandardCharsets.UTF_8),
                    method = RemoteZipEntry.METHOD_DEFLATED
                ),
                RawZipSpec(
                    name = "docs\\nested\\",
                    data = ByteArray(0),
                    method = RemoteZipEntry.METHOD_STORED
                ),
                RawZipSpec(
                    name = "bad\u0000evil.txt",
                    data = "should-be-skipped".toByteArray(StandardCharsets.UTF_8),
                    method = RemoteZipEntry.METHOD_STORED
                ),
                RawZipSpec(
                    name = "vault\\secret.bin",
                    data = byteArrayOf(1, 2, 3, 4, 5, 6),
                    method = RemoteZipEntry.METHOD_STORED,
                    encrypted = true
                )
            )
        )

        val inspector = RemoteZipInspector(createRangeClient(zipBytes))
        val archive = inspector.inspect("https://example.com/archive.zip")

        assertEquals(zipBytes.size.toLong(), archive.totalArchiveBytes)
        // 4 entries written, 1 entry containing NUL must be skipped => 3 entries remaining
        assertEquals(3, archive.entries.size)
        assertTrue(archive.entries.none { it.entryName.contains('\u0000') })

        val readme = archive.entries.first { it.fileName == "readme.txt" }
        assertEquals("docs/nested/readme.txt", readme.entryName)
        assertFalse(readme.isDirectory)
        assertFalse(readme.isEncrypted)
        assertTrue(readme.isSupportedMethod)
        assertEquals(RemoteZipEntry.METHOD_DEFLATED, readme.compressionMethod)
        assertEquals("Hello Speed Download Manager!".length.toLong(), readme.uncompressedSize)

        val dirEntry = archive.entries.first { it.entryName == "docs/nested/" }
        assertTrue(dirEntry.isDirectory)

        val encryptedEntry = archive.entries.first { it.fileName == "secret.bin" }
        assertEquals("vault/secret.bin", encryptedEntry.entryName)
        assertTrue(encryptedEntry.isEncrypted)
        assertFalse(encryptedEntry.isSupportedMethod)

        // fileEntries excludes directories
        assertEquals(2, archive.fileEntries.size)
    }

    @Test
    fun inspect_rejectsOversizedCentralDirectoryExceedingSafetyLimit() = runBlocking {
        // Construct a synthetic ZIP whose EOCD claims a 40 MB Central Directory (> 32 MB limit)
        // inside a 64 MB total archive, without allocating 64 MB in memory.
        val fakeTotalSize = 64L * 1024L * 1024L
        val oversizedCdSize = 40L * 1024L * 1024L
        val eocd = ByteArray(22)
        writeIntLE(eocd, 0, 0x06054b50)
        writeUShortLE(eocd, 8, 1)
        writeUShortLE(eocd, 10, 1)
        writeUIntLE(eocd, 12, oversizedCdSize)
        writeUIntLE(eocd, 16, 1024L) // cdOffset

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val range = chain.request().header("Range").orEmpty()
                val payload = if (range == "bytes=0-15") {
                    byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
                } else {
                    eocd
                }
                val start = range.removePrefix("bytes=").substringBefore('-').toLongOrNull() ?: 0L
                val end = start + payload.size - 1L
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Type", "application/zip")
                    .header("Content-Range", "bytes $start-$end/$fakeTotalSize")
                    .body(payload.toResponseBody("application/zip".toMediaType()))
                    .build()
            }
            .build()

        val inspector = RemoteZipInspector(client)
        try {
            inspector.inspect("https://example.com/huge-cd.zip")
            fail("Expected ZipPeekException(CENTRAL_DIRECTORY_TOO_LARGE)")
        } catch (e: ZipPeekException) {
            assertEquals(ZipPeekError.CENTRAL_DIRECTORY_TOO_LARGE, e.error)
        }
    }

    @Test
    fun inspect_rejectsNonRange200AndHtmlResponses() = runBlocking {
        val validZip = buildInMemoryZip(
            listOf(RawZipSpec("hello.txt", "hello".toByteArray(), RemoteZipEntry.METHOD_STORED))
        )

        val noRangeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/zip")
                    .header("Content-Length", validZip.size.toString())
                    .body(validZip.toResponseBody("application/zip".toMediaType()))
                    .build()
            }
            .build()

        try {
            RemoteZipInspector(noRangeClient).inspect("https://example.com/no-range.zip")
            fail("Expected ZipPeekException(RANGE_NOT_SUPPORTED)")
        } catch (e: ZipPeekException) {
            assertEquals(ZipPeekError.RANGE_NOT_SUPPORTED, e.error)
        }

        val htmlClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val html = "<!DOCTYPE html><html><body>Login</body></html>".toByteArray()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/html; charset=utf-8")
                    .body(html.toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()

        try {
            RemoteZipInspector(htmlClient).inspect("https://example.com/login.zip")
            fail("Expected ZipPeekException(HTML_RESPONSE)")
        } catch (e: ZipPeekException) {
            assertEquals(ZipPeekError.HTML_RESPONSE, e.error)
        }
    }

    @Test
    fun remoteZipDownloadEngine_blocksZipBombWhenInflatedDataExceedsDeclaredSize() = runBlocking {
        // Craft a DEFLATE entry whose real decompressed payload is 8192 bytes,
        // while the ZIP header/metadata fraudulently declares only 64 bytes uncompressed.
        val bombPayload = ByteArray(8192) { 'A'.code.toByte() }
        val bombZip = buildInMemoryZip(
            listOf(
                RawZipSpec(
                    name = "bomb.txt",
                    data = bombPayload,
                    method = RemoteZipEntry.METHOD_DEFLATED,
                    overrideDeclaredUncompressedSize = 64L
                )
            )
        )

        val rangeClient = createRangeClient(bombZip)
        val archive = RemoteZipInspector(rangeClient).inspect("https://example.com/bomb.zip")
        val bombEntry = archive.fileEntries.single()
        assertEquals(64L, bombEntry.uncompressedSize)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            val tempDir = fileExporter.getTempDownloadsDir(context)
            // Register ample free space for Robolectric's StatFs shadow
            ShadowStatFs.registerStats(tempDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val bandwidthLimiter = BandwidthLimiter(settingsRepository)
            val engine = RemoteZipDownloadEngine(
                context = context,
                okHttpClient = rangeClient,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = bandwidthLimiter
            )

            val taskId = repository.createTask(
                url = archive.url,
                customFileName = bombEntry.fileName,
                threadCount = 1,
                downloadType = DownloadType.REMOTE_ZIP_ENTRY,
                remoteZipEntryName = bombEntry.entryName,
                remoteZipLocalHeaderOffset = bombEntry.localHeaderOffset,
                remoteZipCompressedSize = bombEntry.compressedSize,
                remoteZipUncompressedSize = bombEntry.uncompressedSize,
                remoteZipMethod = bombEntry.compressionMethod,
                remoteZipCrc32 = bombEntry.crc32
            )

            try {
                engine.downloadTask(taskId) { /* ignore progress snapshots */ }
                fail("Expected NonRetryableDownloadException for ZIP bomb entry")
            } catch (e: NonRetryableDownloadException) {
                assertFalse("Expected descriptive ZIP bomb error message", e.message.isNullOrBlank())
                val updatedTask = repository.getTask(taskId)
                assertEquals(DownloadStatus.FAILED, updatedTask?.status)
                assertFalse(
                    "Temp file should be deleted after ZIP bomb abort",
                    updatedTask?.tempFilePath?.let { java.io.File(it).exists() } == true
                )
            }
        } finally {
            db.close()
        }
    }

    private class RawZipSpec(
        val name: String,
        val data: ByteArray,
        val method: Int,
        val encrypted: Boolean = false,
        val overrideDeclaredUncompressedSize: Long? = null
    )

    private fun buildInMemoryZip(specs: List<RawZipSpec>): ByteArray {
        val out = ByteArrayOutputStream()
        val cdOut = ByteArrayOutputStream()

        for (spec in specs) {
            val localOffset = out.size()
            val nameBytes = spec.name.toByteArray(StandardCharsets.UTF_8)
            val compressedData = when (spec.method) {
                RemoteZipEntry.METHOD_STORED -> spec.data
                RemoteZipEntry.METHOD_DEFLATED -> deflateRaw(spec.data)
                else -> error("Unsupported method ${spec.method}")
            }
            val crc = CRC32().apply { update(spec.data) }.value
            val declaredUncompressed = spec.overrideDeclaredUncompressedSize ?: spec.data.size.toLong()
            val flags = 0x0800 or (if (spec.encrypted) 0x0001 else 0x0000)

            // Local File Header (30 bytes + name)
            val lfh = ByteArray(30)
            writeIntLE(lfh, 0, 0x04034b50)
            writeUShortLE(lfh, 4, 20) // version needed
            writeUShortLE(lfh, 6, flags)
            writeUShortLE(lfh, 8, spec.method)
            writeUIntLE(lfh, 14, crc)
            writeUIntLE(lfh, 18, compressedData.size.toLong())
            writeUIntLE(lfh, 22, declaredUncompressed)
            writeUShortLE(lfh, 26, nameBytes.size)
            writeUShortLE(lfh, 28, 0)
            out.write(lfh)
            out.write(nameBytes)
            out.write(compressedData)

            // Central Directory Header (46 bytes + name)
            val cdh = ByteArray(46)
            writeIntLE(cdh, 0, 0x02014b50)
            writeUShortLE(cdh, 4, 20) // version made by
            writeUShortLE(cdh, 6, 20) // version needed
            writeUShortLE(cdh, 8, flags)
            writeUShortLE(cdh, 10, spec.method)
            writeUIntLE(cdh, 16, crc)
            writeUIntLE(cdh, 20, compressedData.size.toLong())
            writeUIntLE(cdh, 24, declaredUncompressed)
            writeUShortLE(cdh, 28, nameBytes.size)
            writeUShortLE(cdh, 30, 0) // extra len
            writeUShortLE(cdh, 32, 0) // comment len
            writeUIntLE(cdh, 42, localOffset.toLong())
            cdOut.write(cdh)
            cdOut.write(nameBytes)
        }

        val cdOffset = out.size()
        val cdBytes = cdOut.toByteArray()
        out.write(cdBytes)

        // End of Central Directory (22 bytes)
        val eocd = ByteArray(22)
        writeIntLE(eocd, 0, 0x06054b50)
        writeUShortLE(eocd, 8, specs.size)
        writeUShortLE(eocd, 10, specs.size)
        writeUIntLE(eocd, 12, cdBytes.size.toLong())
        writeUIntLE(eocd, 16, cdOffset.toLong())
        out.write(eocd)

        return out.toByteArray()
    }

    private fun deflateRaw(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val count = deflater.deflate(buf)
                if (count > 0) out.write(buf, 0, count)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun createRangeClient(zipBytes: ByteArray): OkHttpClient {
        val rangeInterceptor = Interceptor { chain ->
            val request = chain.request()
            val rangeHeader = request.header("Range")
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val rangeSpec = rangeHeader.removePrefix("bytes=")
                val start = rangeSpec.substringBefore('-').toInt().coerceIn(0, zipBytes.lastIndex)
                val requestedEnd = rangeSpec.substringAfter('-').toIntOrNull() ?: zipBytes.lastIndex
                val end = requestedEnd.coerceIn(start, zipBytes.lastIndex)
                val slice = zipBytes.copyOfRange(start, end + 1)
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Type", "application/zip")
                    .header("Content-Range", "bytes $start-$end/${zipBytes.size}")
                    .header("Content-Length", slice.size.toString())
                    .body(slice.toResponseBody("application/zip".toMediaType()))
                    .build()
            } else {
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/zip")
                    .header("Content-Length", zipBytes.size.toString())
                    .body(zipBytes.toResponseBody("application/zip".toMediaType()))
                    .build()
            }
        }
        return OkHttpClient.Builder()
            .addInterceptor(rangeInterceptor)
            .build()
    }

    private fun writeUShortLE(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeIntLE(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeUIntLE(target: ByteArray, offset: Int, value: Long) {
        writeIntLE(target, offset, (value and 0xFFFFFFFFL).toInt())
    }
}
