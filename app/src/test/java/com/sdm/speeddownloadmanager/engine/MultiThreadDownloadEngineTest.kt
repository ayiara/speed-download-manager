package com.sdm.speeddownloadmanager.engine

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sdm.speeddownloadmanager.data.local.AppDatabase
import com.sdm.speeddownloadmanager.data.repository.DownloadRepository
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MultiThreadDownloadEngineTest {

    private lateinit var exportedFilesDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        exportedFilesDir = File(context.cacheDir, "fake_mediastore_exports").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeMediaStoreProvider.exportDir = exportedFilesDir
        Robolectric.setupContentProvider(FakeMediaStoreProvider::class.java, MediaStore.AUTHORITY)
    }

    @Test
    fun nonRangeRetry_knownSize_resetsOffsetToZeroAndProducesIntactBytes() = runBlocking {
        val payload = ByteArray(100_000) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val partialDropBytes = 42_000
        val downloadAttempt = AtomicInteger(0)
        val sawRangeOnDownload = mutableListOf<String?>()

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val rangeHeader = req.header("Range")
                if (req.method.equals("HEAD", ignoreCase = true) || rangeHeader == "bytes=0-0") {
                    // Server reports Content-Length but does NOT support HTTP Range (returns 200)
                    return@Interceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Length", payload.size.toString())
                        .header("Content-Type", "application/octet-stream")
                        .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }

                sawRangeOnDownload.add(rangeHeader)
                val currentAttempt = downloadAttempt.incrementAndGet()
                val body = if (currentAttempt == 1) {
                    failingResponseBody(
                        prefixBytes = payload.copyOfRange(0, partialDropBytes),
                        declaredLength = payload.size.toLong()
                    )
                } else {
                    payload.toResponseBody("application/octet-stream".toMediaType())
                }

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", payload.size.toString())
                    .header("Content-Type", "application/octet-stream")
                    .body(body)
                    .build()
            })
            .build()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            )

            val taskId = repository.createTask(
                url = "https://files.example.org/non-range-known.bin",
                customFileName = "non-range-known.bin",
                threadCount = 4
            )

            engine.downloadTask(taskId)

            assertEquals("Expected exactly 2 download GET attempts (1 fail + 1 retry)", 2, downloadAttempt.get())
            assertTrue("Non-Range download must never send Range header on retry", sawRangeOnDownload.all { it == null })

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertFalse(completedTask.supportsRange)
            assertEquals(payload.size.toLong(), completedTask.downloadedBytes)
            assertEquals(payload.size.toLong(), completedTask.totalBytes)

            val exportedFile = File(exportedFilesDir, completedTask.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            val actualBytes = exportedFile.readBytes()
            assertEquals("Exported size must match payload exactly", payload.size, actualBytes.size)
            assertArrayEquals("Exported content must be 100% intact without offset corruption", payload, actualBytes)
        } finally {
            db.close()
        }
    }

    @Test
    fun nonRangeRetry_unknownSize_truncatesStaleBytesAndProducesIntactContent() = runBlocking {
        // Attempt 1 writes 64 KB then drops; attempt 2 returns the true 48 KB stream without Content-Length.
        // Without raf.setLength(0L), the file would remain 64 KB with 16 KB of stale garbage at the tail!
        val staleAttemptBytes = ByteArray(64_000) { 0x5A.toByte() }
        val finalPayload = ByteArray(48_000) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
        val downloadAttempt = AtomicInteger(0)

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val rangeHeader = req.header("Range")
                if (req.method.equals("HEAD", ignoreCase = true) || rangeHeader == "bytes=0-0") {
                    // Server omits Content-Length and does not support Range
                    return@Interceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "application/octet-stream")
                        .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }

                assertNull("Unknown-size non-Range download should not send Range header", rangeHeader)
                val currentAttempt = downloadAttempt.incrementAndGet()
                val body = if (currentAttempt == 1) {
                    failingResponseBody(
                        prefixBytes = staleAttemptBytes,
                        declaredLength = -1L
                    )
                } else {
                    streamingResponseBody(finalPayload)
                }

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/octet-stream")
                    .body(body)
                    .build()
            })
            .build()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val settingsRepository = SettingsRepository(context)
            val fileExporter = FileExporter(settingsRepository)
            registerAmpleDiskSpace(context, fileExporter)

            val repository = DownloadRepository(
                downloadDao = db.downloadDao(),
                appContext = context,
                fileExporter = fileExporter
            )
            val engine = MultiThreadDownloadEngine(
                context = context,
                okHttpClient = client,
                repository = repository,
                fileExporter = fileExporter,
                settingsRepository = settingsRepository,
                bandwidthLimiter = BandwidthLimiter(settingsRepository)
            )

            val taskId = repository.createTask(
                url = "https://files.example.org/non-range-unknown.bin",
                customFileName = "non-range-unknown.bin",
                threadCount = 4
            )

            engine.downloadTask(taskId)

            assertEquals("Expected 2 download attempts", 2, downloadAttempt.get())

            val completedTask = repository.getTask(taskId)!!
            assertEquals(DownloadStatus.COMPLETED, completedTask.status)
            assertEquals(finalPayload.size.toLong(), completedTask.downloadedBytes)
            assertEquals(finalPayload.size.toLong(), completedTask.totalBytes)

            val exportedFile = File(exportedFilesDir, completedTask.fileName)
            assertTrue("Exported file must exist", exportedFile.exists())
            val actualBytes = exportedFile.readBytes()
            assertEquals("Unknown-size retry must truncate stale tail bytes", finalPayload.size, actualBytes.size)
            assertArrayEquals("Exported unknown-size content must match 100%", finalPayload, actualBytes)
        } finally {
            db.close()
        }
    }

    private fun registerAmpleDiskSpace(context: Context, fileExporter: FileExporter) {
        val tempDir = fileExporter.getTempDownloadsDir(context)
        ShadowStatFs.registerStats(tempDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        val extDir = context.getExternalFilesDir(null)
        if (extDir != null) {
            ShadowStatFs.registerStats(extDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        }
        ShadowStatFs.registerStats(context.filesDir.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        @Suppress("DEPRECATION")
        val publicDownloads = runCatching {
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        if (publicDownloads != null) {
            ShadowStatFs.registerStats(publicDownloads.absolutePath, 1_000_000, 1_000_000, 1_000_000)
        }
    }

    private fun failingResponseBody(
        prefixBytes: ByteArray,
        declaredLength: Long
    ): ResponseBody {
        val source = object : Source {
            private var offset = 0
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (offset < prefixBytes.size) {
                    val toWrite = minOf(byteCount.toInt(), prefixBytes.size - offset, 8_192)
                    sink.write(prefixBytes, offset, toWrite)
                    offset += toWrite
                    return toWrite.toLong()
                }
                throw IOException("Simulated mid-stream network drop after $offset bytes")
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        return object : ResponseBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = declaredLength
            override fun source(): BufferedSource = source.buffer()
        }
    }

    private fun streamingResponseBody(data: ByteArray): ResponseBody {
        val source = object : Source {
            private var offset = 0
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (offset >= data.size) return -1L
                val toWrite = minOf(byteCount.toInt(), data.size - offset, 8_192)
                sink.write(data, offset, toWrite)
                offset += toWrite
                return toWrite.toLong()
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        return object : ResponseBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = -1L
            override fun source(): BufferedSource = source.buffer()
        }
    }

    class FakeMediaStoreProvider : ContentProvider() {
        private val uriToFile = HashMap<Uri, File>()
        private val idCounter = AtomicInteger(0)

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = idCounter.incrementAndGet()
            val fileName = values?.getAsString(MediaStore.Downloads.DISPLAY_NAME) ?: "download_$id.bin"
            val outFile = File(exportDir, fileName)
            outFile.parentFile?.mkdirs()
            outFile.createNewFile()
            val itemUri = Uri.withAppendedPath(uri, id.toString())
            uriToFile[itemUri] = outFile
            return itemUri
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = uriToFile[uri] ?: throw IOException("Unknown fake MediaStore URI: $uri")
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            } else {
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null

        override fun getType(uri: Uri): String = "application/octet-stream"

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            val removed = uriToFile.remove(uri)
            return if (removed?.delete() == true) 1 else 0
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 1

        companion object {
            lateinit var exportDir: File
        }
    }
}
