package com.sdm.speeddownloadmanager.engine.extractor

import android.content.Context
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * State machine representing the local installation lifecycle of standalone `yt-dlp`.
 */
sealed interface YtDlpInstallState {
    data object NotInstalled : YtDlpInstallState
    data object Checking : YtDlpInstallState
    data class Downloading(
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : YtDlpInstallState

    data object Verifying : YtDlpInstallState
    data class Ready(
        val version: String,
        val installedAtEpochMs: Long
    ) : YtDlpInstallState

    data class Error(
        val message: String,
        val retryable: Boolean
    ) : YtDlpInstallState
}

/**
 * Manages downloading, strictly verifying (`SHA2-256SUMS`), updating, and uninstalling
 * the official standalone `yt-dlp` zipimport binary (~3 MB, Unlicense) on demand.
 *
 * Uses SDM's existing [OkHttpClient] provider so DoH and proxy settings are honored
 * automatically. Never spawns Python during status checks.
 */
class YtDlpInstaller(
    context: Context,
    private val clientProvider: () -> OkHttpClient,
    private val baseDownloadUrl: String = DEFAULT_BASE_DOWNLOAD_URL,
    private val filesDirProvider: () -> File = { context.filesDir },
    private val clockProvider: () -> Long = { System.currentTimeMillis() },
    private val versionResolver: (suspend (File) -> String?)? = null
) : MediaExtractorInstaller {

    private data class StoredMetadata(
        val version: String,
        val sha256: String,
        val installedAtEpochMs: Long
    )

    private val opMutex = Mutex()
    private val _state = MutableStateFlow<YtDlpInstallState>(readCurrentInstallStateFromDisk())
    override val state: StateFlow<YtDlpInstallState> = _state.asStateFlow()

    private val normalizedBaseUrl: String
        get() = if (baseDownloadUrl.endsWith('/')) baseDownloadUrl else "$baseDownloadUrl/"

    /**
     * Returns the current persisted status immediately without spawning Python or performing I/O
     * beyond checking the local script & metadata files.
     */
    override fun getStatus(): YtDlpInstallState {
        val current = _state.value
        if (current is YtDlpInstallState.Checking ||
            current is YtDlpInstallState.Downloading ||
            current is YtDlpInstallState.Verifying
        ) {
            return current
        }
        val diskState = readCurrentInstallStateFromDisk()
        _state.value = diskState
        return diskState
    }

    /**
     * Returns the persisted installed `yt-dlp` version, or `null` if not installed.
     */
    override fun getInstalledVersion(): String? =
        (getStatus() as? YtDlpInstallState.Ready)?.version

    /**
     * Returns the verified installed `yt-dlp` script file if present and non-empty.
     */
    fun getInstalledScriptFile(): File? {
        val file = scriptFile()
        return if (file.isFile && file.length() > 0L) file else null
    }

    /**
     * Downloads and strictly verifies the official `yt-dlp` standalone zipimport binary.
     *
     * When [force] is `false` and the locally installed binary already matches the latest
     * upstream SHA-256 from `SHA2-256SUMS`, the download is skipped cleanly.
     * On SHA-256 mismatch or network error, any previously installed binary remains intact.
     */
    override suspend fun installOrUpdate(force: Boolean): Result<String> = withContext(Dispatchers.IO) {
        opMutex.withLock {
            val previousMetadata = readMetadata()
            val existingScript = scriptFile()
            val hadValidInstall = existingScript.isFile && existingScript.length() > 0L && previousMetadata != null

            _state.value = YtDlpInstallState.Checking
            var tempFile: File? = null

            try {
                val client = clientProvider()
                val checksumsBody = fetchText(client, "${normalizedBaseUrl}$CHECKSUMS_FILENAME")
                val expectedSha256 = parseExpectedSha256(checksumsBody, SCRIPT_FILENAME)
                    ?: throw IOException(
                        "Official $CHECKSUMS_FILENAME did not contain a valid SHA-256 entry for $SCRIPT_FILENAME"
                    )

                if (!force &&
                    hadValidInstall &&
                    previousMetadata != null &&
                    previousMetadata.sha256.equals(expectedSha256, ignoreCase = true)
                ) {
                    val ready = YtDlpInstallState.Ready(
                        version = previousMetadata.version,
                        installedAtEpochMs = previousMetadata.installedAtEpochMs
                    )
                    _state.value = ready
                    return@withLock Result.success(previousMetadata.version)
                }

                val dir = ytdlpDir()
                if (!dir.exists() && !dir.mkdirs()) {
                    throw IOException("Unable to create yt-dlp directory: ${dir.absolutePath}")
                }
                tempFile = File(dir, "$SCRIPT_FILENAME.tmp.${System.nanoTime()}")

                val downloadResult = downloadAndHash(
                    client = client,
                    url = "${normalizedBaseUrl}$SCRIPT_FILENAME",
                    destination = tempFile
                )

                _state.value = YtDlpInstallState.Verifying
                currentCoroutineContext().ensureActive()

                if (!downloadResult.sha256Hex.equals(expectedSha256, ignoreCase = true)) {
                    throw SecurityException(
                        "yt-dlp SHA-256 verification failed. " +
                            "Expected $expectedSha256 but got ${downloadResult.sha256Hex}"
                    )
                }

                val resolvedVersion = resolveInstalledVersion(
                    scriptFile = tempFile,
                    finalUrl = downloadResult.finalUrl
                )

                installVerifiedTempFile(tempFile, existingScript)
                tempFile = null // moved atomically

                val installedAt = clockProvider()
                writeMetadataAtomically(
                    StoredMetadata(
                        version = resolvedVersion,
                        sha256 = expectedSha256.lowercase(Locale.ROOT),
                        installedAtEpochMs = installedAt
                    )
                )

                _state.value = YtDlpInstallState.Ready(
                    version = resolvedVersion,
                    installedAtEpochMs = installedAt
                )
                Result.success(resolvedVersion)
            } catch (ce: CancellationException) {
                tempFile?.let { runCatching { it.delete() } }
                _state.value = readCurrentInstallStateFromDisk()
                throw ce
            } catch (t: Throwable) {
                tempFile?.let { runCatching { it.delete() } }
                val message = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
                AppLog.w(TAG, "yt-dlp install/update failed: $message", t)
                _state.value = YtDlpInstallState.Error(
                    message = message,
                    retryable = true
                )
                Result.failure(t)
            }
        }
    }

    /**
     * Removes the locally installed `yt-dlp` binary and persisted metadata.
     */
    override suspend fun uninstall(): Unit = withContext(Dispatchers.IO) {
        opMutex.withLock {
            val dir = ytdlpDir()
            val script = scriptFile()
            if (script.exists()) {
                runCatching { script.setWritable(true, true) }
                runCatching { script.delete() }
            }
            val meta = metadataFile()
            if (meta.exists()) {
                runCatching { meta.delete() }
            }
            dir.listFiles()?.forEach { orphan ->
                if (orphan.name.contains(".tmp.")) {
                    runCatching { orphan.delete() }
                }
            }
            _state.value = YtDlpInstallState.NotInstalled
        }
    }

    private data class DownloadHashResult(
        val bytesWritten: Long,
        val sha256Hex: String,
        val finalUrl: String
    )

    private suspend fun fetchText(client: OkHttpClient, url: String): String {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Cache-Control", "no-cache")
            .build()

        return executeCancellable(client, request) { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} fetching $url")
            }
            val body = response.body ?: throw IOException("Empty response body from $url")
            body.string()
        }
    }

    private suspend fun downloadAndHash(
        client: OkHttpClient,
        url: String,
        destination: File
    ): DownloadHashResult {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Cache-Control", "no-cache")
            .build()

        return executeCancellable(client, request) { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} downloading $url")
            }
            val body = response.body ?: throw IOException("Empty response body downloading $url")
            val totalBytes = body.contentLength()
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(IO_BUFFER_BYTES)
            var downloaded = 0L
            var lastReportedProgress = -1f
            var lastEmitTimeMs = 0L

            _state.value = YtDlpInstallState.Downloading(
                progress = 0f,
                downloadedBytes = 0L,
                totalBytes = totalBytes
            )

            body.byteStream().use { input ->
                destination.outputStream().use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (read == 0) continue

                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read

                        val progress = if (totalBytes > 0L) {
                            (downloaded.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                        } else {
                            -1f
                        }
                        val now = System.currentTimeMillis()
                        val shouldEmit = lastReportedProgress < 0f ||
                            (progress >= 0f && progress - lastReportedProgress >= PROGRESS_EMIT_DELTA) ||
                            now - lastEmitTimeMs >= PROGRESS_EMIT_INTERVAL_MS
                        if (shouldEmit) {
                            lastReportedProgress = progress
                            lastEmitTimeMs = now
                            _state.value = YtDlpInstallState.Downloading(
                                progress = if (progress >= 0f) progress else 0f,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes
                            )
                        }
                    }
                    output.flush()
                }
            }

            if (downloaded <= 0L) {
                throw IOException("Downloaded yt-dlp binary was empty")
            }

            _state.value = YtDlpInstallState.Downloading(
                progress = 1f,
                downloadedBytes = downloaded,
                totalBytes = if (totalBytes > 0L) totalBytes else downloaded
            )

            DownloadHashResult(
                bytesWritten = downloaded,
                sha256Hex = digest.digest().toHexLower(),
                finalUrl = response.request.url.toString()
            )
        }
    }

    private suspend fun <T> executeCancellable(
        client: OkHttpClient,
        request: Request,
        block: suspend (okhttp3.Response) -> T
    ): T {
        val call = client.newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            currentCoroutineContext().ensureActive()
            return call.execute().use { response ->
                block(response)
            }
        } finally {
            cancelHandle.dispose()
        }
    }

    private suspend fun resolveInstalledVersion(scriptFile: File, finalUrl: String): String {
        extractVersionFromZipImport(scriptFile)?.let { return it }
        extractVersionFromReleaseUrl(finalUrl)?.let { return it }
        versionResolver?.invoke(scriptFile)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return UNKNOWN_VERSION
    }

    private fun installVerifiedTempFile(tempFile: File, targetFile: File) {
        tempFile.setReadable(true, true)
        tempFile.setWritable(false, false)

        val backupFile = File(targetFile.parentFile, "$SCRIPT_FILENAME.bak.${System.nanoTime()}")
        var backedUp = false
        try {
            if (targetFile.exists()) {
                runCatching { targetFile.setWritable(true, true) }
                if (!targetFile.renameTo(backupFile)) {
                    throw IOException("Unable to stage existing yt-dlp for atomic replacement")
                }
                backedUp = true
            }
            if (!tempFile.renameTo(targetFile)) {
                throw IOException("Unable to move verified yt-dlp into place: ${targetFile.absolutePath}")
            }
            targetFile.setReadable(true, true)
            targetFile.setWritable(false, false)
            if (backedUp) {
                runCatching { backupFile.setWritable(true, true) }
                runCatching { backupFile.delete() }
            }
        } catch (t: Throwable) {
            if (backedUp && !targetFile.exists() && backupFile.exists()) {
                runCatching {
                    backupFile.renameTo(targetFile)
                    targetFile.setReadable(true, true)
                    targetFile.setWritable(false, false)
                }
            }
            throw t
        }
    }

    private fun readCurrentInstallStateFromDisk(): YtDlpInstallState {
        val script = scriptFile()
        if (!script.isFile || script.length() <= 0L) {
            return YtDlpInstallState.NotInstalled
        }
        val meta = readMetadata()
        return if (meta != null) {
            YtDlpInstallState.Ready(
                version = meta.version,
                installedAtEpochMs = meta.installedAtEpochMs
            )
        } else {
            YtDlpInstallState.Ready(
                version = UNKNOWN_VERSION,
                installedAtEpochMs = script.lastModified()
            )
        }
    }

    private fun readMetadata(): StoredMetadata? {
        val file = metadataFile()
        if (!file.isFile) return null
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val version = json.optString(KEY_VERSION, "").trim()
            val sha256 = json.optString(KEY_SHA256, "").trim()
            val installedAt = json.optLong(KEY_INSTALLED_AT, 0L)
            if (version.isEmpty() || sha256.length != 64) {
                null
            } else {
                StoredMetadata(
                    version = version,
                    sha256 = sha256,
                    installedAtEpochMs = installedAt
                )
            }
        }.getOrNull()
    }

    private fun writeMetadataAtomically(metadata: StoredMetadata) {
        val file = metadataFile()
        val dir = file.parentFile ?: throw IOException("No parent directory for metadata")
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Unable to create metadata directory: ${dir.absolutePath}")
        }
        val payload = JSONObject().apply {
            put(KEY_VERSION, metadata.version)
            put(KEY_SHA256, metadata.sha256)
            put(KEY_INSTALLED_AT, metadata.installedAtEpochMs)
        }.toString()

        val temp = File(dir, "$METADATA_FILENAME.tmp.${System.nanoTime()}")
        try {
            temp.writeText(payload, Charsets.UTF_8)
            if (file.exists() && !file.delete()) {
                throw IOException("Could not replace metadata file")
            }
            if (!temp.renameTo(file)) {
                throw IOException("Could not atomically rename metadata file")
            }
        } catch (t: Throwable) {
            runCatching { temp.delete() }
            throw t
        }
    }

    private fun ytdlpDir(): File = File(filesDirProvider(), YTDLP_DIR_NAME)
    private fun scriptFile(): File = File(ytdlpDir(), SCRIPT_FILENAME)
    private fun metadataFile(): File = File(ytdlpDir(), METADATA_FILENAME)

    companion object {
        private const val TAG = "SDM_YTDLP_INSTALLER"
        const val DEFAULT_BASE_DOWNLOAD_URL =
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/"

        const val SCRIPT_FILENAME = "yt-dlp"
        const val CHECKSUMS_FILENAME = "SHA2-256SUMS"
        private const val YTDLP_DIR_NAME = "ytdlp"
        private const val METADATA_FILENAME = "metadata.json"
        private const val UNKNOWN_VERSION = "unknown"

        private const val KEY_VERSION = "version"
        private const val KEY_SHA256 = "sha256"
        private const val KEY_INSTALLED_AT = "installedAtEpochMs"

        private const val IO_BUFFER_BYTES = 32 * 1024
        private const val PROGRESS_EMIT_DELTA = 0.02f
        private const val PROGRESS_EMIT_INTERVAL_MS = 100L

        private val SHA256_LINE_REGEX = Regex("""^\s*([0-9a-fA-F]{64})\s+\*?(.+?)\s*$""")
        private val VERSION_PY_REGEX = Regex("""__version__\s*=\s*['"]([^'"]+)['"]""")
        private val RELEASE_TAG_URL_REGEX = Regex("""/releases/download/([^/]+)/""")

        /**
         * Parses an official `SHA2-256SUMS` document and returns the expected 64-character
         * lowercase hex SHA-256 digest matching [targetFilename] (e.g., `"yt-dlp"`), or `null`
         * if absent or malformed.
         */
        internal fun parseExpectedSha256(checksumsContent: String, targetFilename: String): String? {
            for (line in checksumsContent.lineSequence()) {
                val match = SHA256_LINE_REGEX.matchEntire(line) ?: continue
                val hash = match.groupValues[1].lowercase(Locale.ROOT)
                val name = match.groupValues[2].trim().removePrefix("./")
                if (name == targetFilename) {
                    return hash
                }
            }
            return null
        }

        /**
         * Reads `yt_dlp/version.py` directly from a standalone `yt-dlp` zipimport archive
         * without executing Python.
         */
        internal fun extractVersionFromZipImport(archiveFile: File): String? = runCatching {
            ZipFile(archiveFile).use { zip ->
                val entry = zip.getEntry("yt_dlp/version.py") ?: return@use null
                val content = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                VERSION_PY_REGEX.find(content)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()

        /**
         * Extracts the release version tag from a redirected GitHub release URL such as
         * `.../releases/download/2026.03.17/yt-dlp`.
         */
        internal fun extractVersionFromReleaseUrl(url: String): String? =
            RELEASE_TAG_URL_REGEX.find(url)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

        private fun ByteArray.toHexLower(): String {
            val chars = CharArray(size * 2)
            val hex = "0123456789abcdef"
            for (i in indices) {
                val b = this[i].toInt() and 0xFF
                chars[i * 2] = hex[b ushr 4]
                chars[i * 2 + 1] = hex[b and 0x0F]
            }
            return String(chars)
        }
    }
}
