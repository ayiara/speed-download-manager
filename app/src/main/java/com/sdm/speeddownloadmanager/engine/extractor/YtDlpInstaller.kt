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
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipInputStream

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
    private val cacheDirProvider: () -> File = { context.cacheDir },
    private val clockProvider: () -> Long = { System.currentTimeMillis() },
    private val versionResolver: (suspend (File) -> String?)? = null
) : MediaExtractorInstaller {

    private data class StoredMetadata(
        val version: String,
        val sha256: String,
        val installedAtEpochMs: Long
    )

    private val opMutex = Mutex()
    private val pkgUnpackLock = Any()
    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()
    private val _state = MutableStateFlow<YtDlpInstallState>(readCurrentInstallStateFromDisk())
    override val state: StateFlow<YtDlpInstallState> = _state.asStateFlow()

    fun addChangeListener(listener: () -> Unit) {
        changeListeners.addIfAbsent(listener)
    }

    fun removeChangeListener(listener: () -> Unit) {
        changeListeners.remove(listener)
    }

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
     * Returns the unpacked `filesDir/ytdlp/pkg/` directory if it exists and contains `yt_dlp`.
     */
    fun getUnpackedPackageDir(): File? {
        val dir = packageDir()
        return if (File(dir, YTDLP_PACKAGE_SUBDIR).isDirectory) dir else null
    }

    /**
     * Ensures the installed `yt-dlp` zipimport is unpacked into `filesDir/ytdlp/pkg/` via atomic
     * swap so CPython can import `.py` modules with `PYTHONPYCACHEPREFIX` bytecode caching instead
     * of cold zipimport parsing. Safe to call lazily on first lookup.
     */
    fun ensurePackageUnpacked(): File? {
        val script = getInstalledScriptFile() ?: return null
        val expectedStamp = computePackageStamp(script, readMetadata()?.sha256)
        return ensurePackageUnpackedInternal(script, expectedStamp)
    }

    /**
     * Returns a lightweight fingerprint of the currently installed `yt-dlp` package so the warm
     * worker can detect updates or reinstalls across calls.
     */
    fun getInstalledFingerprint(): String? {
        val script = getInstalledScriptFile() ?: return null
        return computePackageStamp(script, readMetadata()?.sha256)
    }

    fun getYtDlpCacheDir(): File = File(cacheDirProvider(), PythonRuntimeManager.YTDLP_CACHE_DIR_NAME)

    fun getPycacheDir(): File = File(cacheDirProvider(), PythonRuntimeManager.PYCACHE_DIR_NAME)

    /**
     * Clears `cacheDir/ytdlp_cache` (YouTube player JS / n-sig cache) and `cacheDir/pycache`
     * (compiled `.pyc` bytecode cache) cleanly.
     */
    fun clearCaches() {
        clearDirectoryContents(getYtDlpCacheDir())
        clearDirectoryContents(getPycacheDir())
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
                    runCatching {
                        ensurePackageUnpackedInternal(
                            script = existingScript,
                            expectedStamp = computePackageStamp(existingScript, previousMetadata.sha256)
                        )
                    }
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

                val normalizedSha = expectedSha256.lowercase(Locale.ROOT)
                val installedAt = clockProvider()
                writeMetadataAtomically(
                    StoredMetadata(
                        version = resolvedVersion,
                        sha256 = normalizedSha,
                        installedAtEpochMs = installedAt
                    )
                )

                // Unpack zipimport into filesDir/ytdlp/pkg/ (atomic swap) for fast bytecode-cached imports
                runCatching {
                    unpackPackageAtomically(
                        archiveFile = existingScript,
                        stamp = computePackageStamp(existingScript, normalizedSha)
                    )
                }.onFailure { unpackErr ->
                    AppLog.w(TAG, "Failed to unpack yt-dlp package directory; will fallback to zipimport", unpackErr)
                }

                // Clear stale yt-dlp disk cache & bytecode cache on install/update and reset warm worker
                clearCaches()
                notifyPackageChanged()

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
     * Removes the locally installed `yt-dlp` binary, unpacked package directory, persisted metadata,
     * and associated disk/bytecode caches, and notifies listeners to terminate any warm worker.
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
            synchronized(pkgUnpackLock) {
                val pkg = packageDir()
                if (pkg.exists()) {
                    runCatching { pkg.deleteRecursively() }
                }
            }
            dir.listFiles()?.forEach { orphan ->
                if (orphan.name.contains(".tmp.") || orphan.name.contains(".bak.")) {
                    runCatching { orphan.deleteRecursively() }
                }
            }
            clearCaches()
            _state.value = YtDlpInstallState.NotInstalled
            notifyPackageChanged()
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

    private fun ensurePackageUnpackedInternal(script: File, expectedStamp: String): File? {
        val target = packageDir()
        if (isPackageUpToDate(target, expectedStamp)) {
            return target
        }
        return synchronized(pkgUnpackLock) {
            if (isPackageUpToDate(target, expectedStamp)) {
                return@synchronized target
            }
            runCatching {
                unpackPackageAtomically(script, expectedStamp)
                target
            }.onFailure { err ->
                AppLog.w(TAG, "Lazy yt-dlp package unpack failed; falling back to zipimport", err)
            }.getOrNull()
        }
    }

    private fun isPackageUpToDate(pkgDir: File, expectedStamp: String): Boolean {
        val stampFile = File(pkgDir, PKG_STAMP_FILENAME)
        if (!File(pkgDir, YTDLP_PACKAGE_SUBDIR).isDirectory || !stampFile.isFile) {
            return false
        }
        val currentStamp = runCatching { stampFile.readText(Charsets.UTF_8).trim() }.getOrDefault("")
        return currentStamp == expectedStamp
    }

    private fun unpackPackageAtomically(archiveFile: File, stamp: String) {
        synchronized(pkgUnpackLock) {
            val root = ytdlpDir()
            if (!root.exists() && !root.mkdirs()) {
                throw IOException("Unable to create yt-dlp directory: ${root.absolutePath}")
            }

            val stagingDir = File(root, "$PKG_DIR_NAME.tmp.${System.nanoTime()}")
            if (!stagingDir.mkdirs()) {
                throw IOException("Unable to create yt-dlp staging directory: ${stagingDir.absolutePath}")
            }

            val targetDir = packageDir()
            val backupDir = File(root, "$PKG_DIR_NAME.bak.${System.nanoTime()}")
            var backedUp = false

            try {
                val canonicalRoot = stagingDir.canonicalPath + File.separator
                val buffer = ByteArray(IO_BUFFER_BYTES)
                var extractedFiles = 0

                openZipImportInputStream(archiveFile).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val entryName = entry.name
                        if (entryName.isBlank()) {
                            zip.closeEntry()
                            continue
                        }

                        val destFile = File(stagingDir, entryName)
                        val canonicalDest = destFile.canonicalPath
                        if (!canonicalDest.startsWith(canonicalRoot)) {
                            throw SecurityException("Blocked zip-slip entry in yt-dlp archive: $entryName")
                        }

                        if (entry.isDirectory) {
                            if (!destFile.exists() && !destFile.mkdirs()) {
                                throw IOException("Unable to create directory: ${destFile.absolutePath}")
                            }
                        } else {
                            val parent = destFile.parentFile
                            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                                throw IOException("Unable to create parent directory: ${parent.absolutePath}")
                            }
                            destFile.outputStream().use { output ->
                                while (true) {
                                    val read = zip.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                }
                            }
                            extractedFiles++
                        }
                        zip.closeEntry()
                    }
                }

                if (extractedFiles == 0 || !File(stagingDir, YTDLP_PACKAGE_SUBDIR).isDirectory) {
                    throw IOException("Unpacked yt-dlp archive did not contain $YTDLP_PACKAGE_SUBDIR package")
                }

                File(stagingDir, PKG_STAMP_FILENAME).writeText(stamp, Charsets.UTF_8)

                if (targetDir.exists()) {
                    if (!targetDir.renameTo(backupDir)) {
                        throw IOException("Unable to stage existing yt-dlp pkg directory for atomic swap")
                    }
                    backedUp = true
                }
                if (!stagingDir.renameTo(targetDir)) {
                    throw IOException("Unable to atomically swap yt-dlp pkg directory into place")
                }
                if (backedUp) {
                    runCatching { backupDir.deleteRecursively() }
                }
            } catch (t: Throwable) {
                runCatching { stagingDir.deleteRecursively() }
                if (backedUp && !targetDir.exists() && backupDir.exists()) {
                    runCatching { backupDir.renameTo(targetDir) }
                }
                throw t
            }
        }
    }

    private fun computePackageStamp(script: File, sha256: String?): String =
        sha256?.takeIf { it.length == 64 }?.lowercase(Locale.ROOT)
            ?: "${script.length()}:${script.lastModified()}"

    private fun clearDirectoryContents(dir: File) {
        if (!dir.exists()) return
        runCatching {
            dir.listFiles()?.forEach { child ->
                runCatching { child.deleteRecursively() }
            }
        }
    }

    private fun notifyPackageChanged() {
        for (listener in changeListeners) {
            runCatching { listener() }
        }
    }

    private fun ytdlpDir(): File = File(filesDirProvider(), YTDLP_DIR_NAME)
    private fun scriptFile(): File = File(ytdlpDir(), SCRIPT_FILENAME)
    private fun packageDir(): File = File(ytdlpDir(), PKG_DIR_NAME)
    private fun metadataFile(): File = File(ytdlpDir(), METADATA_FILENAME)

    companion object {
        private const val TAG = "SDM_YTDLP_INSTALLER"
        const val DEFAULT_BASE_DOWNLOAD_URL =
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/"

        const val SCRIPT_FILENAME = "yt-dlp"
        const val CHECKSUMS_FILENAME = "SHA2-256SUMS"
        const val PKG_DIR_NAME = "pkg"
        private const val YTDLP_DIR_NAME = "ytdlp"
        private const val YTDLP_PACKAGE_SUBDIR = "yt_dlp"
        private const val PKG_STAMP_FILENAME = ".pkg_stamp"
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

        private const val ZIP_PREAMBLE_SCAN_BYTES = 4096

        /**
         * Opens a [ZipInputStream] positioned at the first ZIP Local File Header (`PK\x03\x04`)
         * so shebang-prefixed Python zipimport archives (e.g., `#!/usr/bin/env python3\nPK...`)
         * unpack reliably on Android 14–16 without hitting strict `ZipFile` preamble checks.
         */
        internal fun openZipImportInputStream(archiveFile: File): ZipInputStream {
            val headerProbe = ByteArray(ZIP_PREAMBLE_SCAN_BYTES)
            val probeRead = FileInputStream(archiveFile).use { fis ->
                fis.read(headerProbe)
            }
            var zipStartOffset = -1
            if (probeRead >= 4) {
                for (i in 0..(probeRead - 4)) {
                    if (headerProbe[i] == 0x50.toByte() &&
                        headerProbe[i + 1] == 0x4B.toByte() &&
                        headerProbe[i + 2] == 0x03.toByte() &&
                        headerProbe[i + 3] == 0x04.toByte()
                    ) {
                        zipStartOffset = i
                        break
                    }
                }
            }
            if (zipStartOffset < 0) {
                throw IOException("File is not a valid ZIP/zipimport archive: ${archiveFile.name}")
            }

            val fis = FileInputStream(archiveFile)
            try {
                var remaining = zipStartOffset.toLong()
                while (remaining > 0L) {
                    val skipped = fis.skip(remaining)
                    if (skipped <= 0L) {
                        if (fis.read() == -1) {
                            throw IOException("Unexpected EOF skipping zip preamble")
                        }
                        remaining--
                    } else {
                        remaining -= skipped
                    }
                }
                return ZipInputStream(BufferedInputStream(fis, IO_BUFFER_BYTES))
            } catch (t: Throwable) {
                runCatching { fis.close() }
                throw t
            }
        }

        /**
         * Reads `yt_dlp/version.py` directly from a standalone `yt-dlp` zipimport archive
         * without executing Python.
         */
        internal fun extractVersionFromZipImport(archiveFile: File): String? = runCatching {
            openZipImportInputStream(archiveFile).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: return@use null
                    if (entry.name == "yt_dlp/version.py") {
                        val content = zip.readBytes().toString(Charsets.UTF_8)
                        return@use VERSION_PY_REGEX.find(content)
                            ?.groupValues
                            ?.getOrNull(1)
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    }
                    zip.closeEntry()
                }
                @Suppress("UNREACHABLE_CODE")
                null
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
