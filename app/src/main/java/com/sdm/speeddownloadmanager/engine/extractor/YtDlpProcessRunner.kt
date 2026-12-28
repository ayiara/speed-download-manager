package com.sdm.speeddownloadmanager.engine.extractor

import android.util.Log
import com.sdm.speeddownloadmanager.BuildConfig
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds

/**
 * Thrown when `yt-dlp` has not been installed yet by the user.
 */
class YtDlpNotInstalledException(
    message: String = "yt-dlp is not installed. Install it first before extracting media."
) : IllegalStateException(message)

/**
 * Thrown when a `yt-dlp` / Python / QuickJS-NG subprocess or worker extraction fails.
 */
class YtDlpExecutionException(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    message: String = buildMessage(exitCode, stderr),
    val httpStatusCode: Int? = extractHttpStatus(stderr),
    val failedHost: String? = null,
    val hasTtChainToken: Boolean? = null,
    val targetMode: String? = null,
    val workerErrorType: String? = null,
    val fallbackPlatform: String? = null,
    val resolvedUrl: String? = null,
    val loginWallHint: Boolean = false
) : IOException(message) {
    companion object {
        private val HTTP_STATUS_REGEX = Regex("""\bHTTP\s+Error\s+(\d{3})\b""", RegexOption.IGNORE_CASE)

        internal fun extractHttpStatus(text: String): Int? =
            HTTP_STATUS_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

        private fun buildMessage(exitCode: Int, stderr: String): String {
            val snippet = stderr
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .lastOrNull()
                ?.take(300)
                ?: "Unknown error"
            return "Process exited with code $exitCode: $snippet"
        }
    }
}

/**
 * Output captured from a bounded native subprocess execution.
 */
data class ProcessExecutionResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long
)

/**
 * Executes the embedded CPython 3.14 (`libpython_exec.so`), QuickJS-NG (`libqjs.so`),
 * and standalone `yt-dlp` package in isolated, timeout-bounded processes.
 *
 * Maintains a strictly lazy, on-demand persistent Python worker (`ytdlp_worker.py`) that imports
 * `yt_dlp` once to eliminate cold-start overhead on subsequent lookups, auto-terminates after
 * [idleTimeoutMs] (default 90 seconds) of inactivity, and immediately SIGKILLs the process on
 * cancellation, timeout, crash, or `yt-dlp` update/uninstall.
 */
class YtDlpProcessRunner(
    private val runtimeManager: PythonRuntimeManager,
    private val installer: YtDlpInstaller,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS
) {

    private class WorkerSession(
        val process: Process,
        val pid: Int,
        val ytdlpLoaded: Boolean,
        val ytdlpFingerprint: String?,
        val stdin: BufferedWriter,
        val stdout: BufferedReader,
        private val stderrTail: ArrayDeque<String>,
        private val stderrLock: Any
    ) {
        fun isAlive(): Boolean = process.isAlive

        fun clearStderrTail() {
            synchronized(stderrLock) { stderrTail.clear() }
        }

        fun snapshotStderrTail(): String =
            synchronized(stderrLock) { stderrTail.joinToString("\n") }
    }

    private data class WorkerCallOutcome(
        val response: YtDlpWorkerResponse,
        val timing: YtDlpWorkerTiming
    )

    private val workerMutex = Mutex()
    private val workerStateLock = Any()
    private val requestIdCounter = AtomicLong(0L)
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeWorker: WorkerSession? = null

    @Volatile
    private var idleShutdownJob: Job? = null

    @Volatile
    private var prewarmJob: Job? = null

    init {
        installer.addChangeListener {
            shutdownWorker("yt-dlp updated or uninstalled")
        }
    }

    /**
     * Returns the OS PID of the currently alive warm worker process, or `null` if no worker is
     * running. Never starts a worker.
     */
    fun activeWorkerPid(): Int? {
        val current = activeWorker ?: return null
        return if (current.isAlive()) current.pid else null
    }

    /**
     * Lazily pre-warms the persistent Python worker in the background when `yt-dlp` is already
     * installed (e.g., when opening `VideoExtractorSheet`). Never called during app startup.
     */
    fun prewarmWorkerInBackground() {
        if (!runtimeManager.isDeviceAbiSupported()) return
        if (installer.getInstalledScriptFile() == null) return
        if (activeWorker?.isAlive() == true) return
        if (prewarmJob?.isActive == true) return

        prewarmJob = lifecycleScope.launch {
            com.sdm.speeddownloadmanager.util.runSuspendCatching {
                pingWorker(timeoutMs = VERSION_TIMEOUT_MS)
            }
        }
    }

    /**
     * Immediately terminates any active persistent worker process and cancels pending idle timers.
     */
    fun shutdownWorker(reason: String = "manual") {
        cancelIdleTimer()
        prewarmJob?.cancel()
        prewarmJob = null
        val previous = synchronized(workerStateLock) {
            val w = activeWorker
            activeWorker = null
            w
        }
        if (previous != null) {
            AppLog.d(TAG, "Shutting down warm yt-dlp worker pid=${previous.pid} (reason=$reason)")
            terminateWorkerSessionSafely(previous)
        }
    }

    /**
     * Sends a lightweight `ping` request to the persistent worker (lazily starting it if needed)
     * and returns its PID, `yt_dlp` load status, and startup/request timing.
     */
    suspend fun pingWorker(timeoutMs: Long = VERSION_TIMEOUT_MS): Result<YtDlpWorkerPingResult> {
        val outcome = executeWorkerRequest(
            action = YtDlpWorkerProtocol.ACTION_PING,
            requireYtDlp = false,
            timeoutMs = timeoutMs
        ) { reqId, _ ->
            YtDlpWorkerProtocol.buildPingRequest(reqId)
        }.getOrElse { return Result.failure(it) }

        val resp = outcome.response
        if (!resp.ok) {
            return Result.failure(
                IOException(resp.error ?: "yt-dlp worker ping failed")
            )
        }
        return Result.success(
            YtDlpWorkerPingResult(
                pid = resp.pid,
                ytdlpLoaded = resp.ytdlpLoaded,
                ytdlpVersion = resp.ytdlpVersion,
                timing = outcome.timing
            )
        )
    }

    /**
     * Queries the installed `yt-dlp` version through the persistent warm worker.
     */
    suspend fun getYtDlpVersion(timeoutMs: Long = VERSION_TIMEOUT_MS): Result<String> {
        val outcome = executeWorkerRequest(
            action = YtDlpWorkerProtocol.ACTION_VERSION,
            requireYtDlp = true,
            timeoutMs = timeoutMs
        ) { reqId, _ ->
            YtDlpWorkerProtocol.buildVersionRequest(reqId)
        }.getOrElse { return Result.failure(it) }

        val resp = outcome.response
        if (!resp.ok) {
            return Result.failure(
                YtDlpExecutionException(
                    exitCode = 1,
                    stdout = "",
                    stderr = resp.stderr?.takeIf { it.isNotBlank() }
                        ?: resp.error
                        ?: "yt-dlp version query failed"
                )
            )
        }
        val version = resp.version?.trim().orEmpty()
        if (version.isEmpty()) {
            return Result.failure(IOException("yt-dlp worker returned empty version"))
        }
        return Result.success(version)
    }

    /**
     * Executes an in-process `yt_dlp.YoutubeDL(opts).extract_info(url, download=False)` request
     * inside the persistent warm worker with disk cache, IPv4 forcing, QuickJS runtime, and
     * YouTube subtitle-skip optimizations enabled.
     */
    suspend fun extractInfoJson(
        options: YtDlpExtractOptions,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<YtDlpWorkerExtractResult> {
        val outcome = executeWorkerRequest(
            action = YtDlpWorkerProtocol.ACTION_EXTRACT,
            requireYtDlp = true,
            timeoutMs = timeoutMs
        ) { reqId, paths ->
            YtDlpWorkerProtocol.buildExtractRequest(
                id = reqId,
                options = options,
                cacheDir = paths.cacheDir,
                quickJsExecutable = paths.quickJsExecutable
            )
        }.getOrElse { return Result.failure(it) }

        val resp = outcome.response
        if (!resp.ok) {
            val errDetail = buildString {
                val mainError = resp.error?.trim().orEmpty()
                val errTail = resp.stderr?.trim().orEmpty()
                if (errTail.isNotEmpty() && errTail != mainError) {
                    append(errTail)
                    if (mainError.isNotEmpty()) {
                        append('\n')
                    }
                }
                if (mainError.isNotEmpty()) {
                    append(mainError)
                }
            }.ifBlank { "yt-dlp extraction failed" }

            return Result.failure(
                YtDlpExecutionException(
                    exitCode = 1,
                    stdout = "",
                    stderr = errDetail,
                    workerErrorType = resp.errorType,
                    fallbackPlatform = resp.fallbackPlatform,
                    resolvedUrl = resp.resolvedUrl,
                    loginWallHint = resp.loginWallHint
                )
            )
        }

        val infoJson = resp.data
            ?: return Result.failure(IOException("yt-dlp worker returned empty extraction payload"))

        return Result.success(
            YtDlpWorkerExtractResult(
                infoJson = infoJson,
                pid = resp.pid,
                timing = outcome.timing
            )
        )
    }

    /**
     * Streams the selected progressive MP4 format directly inside the warm `ytdlp_worker.py`
     * process (reusing Python's TLS stack and live `ydl.cookiejar`), writing directly to
     * [YtDlpDownloadOptions.outputFile] and forwarding structured JSON progress events to
     * [onProgress]. Coroutine cancellation immediately terminates the active worker stream.
     */
    suspend fun downloadToFile(
        options: YtDlpDownloadOptions,
        timeoutMs: Long = DEFAULT_STREAM_TIMEOUT_MS,
        onProgress: (YtDlpStreamProgress) -> Unit = {}
    ): Result<YtDlpWorkerDownloadResult> {
        val targetMode = classifyDownloadTargetMode(options.url)
        if (targetMode == TARGET_MODE_DIRECT_URL && TikTokMediaCandidate.isTikTokHost(options.url)) {
            val host = YtDlpExtractor.hostOf(options.url)
            YtDlpExtractor.logTikTokDebug(
                "YtDlpProcessRunner.downloadToFile: rejected targetMode=$targetMode " +
                    "formatId=${options.formatId.orEmpty()} hasTtChainToken=false httpStatus=403 host=$host"
            )
            return Result.failure(
                YtDlpExecutionException(
                    exitCode = 1,
                    stdout = "",
                    stderr = "Refusing direct TikTok CDN URL download without sourcePageUrl session",
                    httpStatusCode = 403,
                    failedHost = host,
                    hasTtChainToken = false,
                    targetMode = targetMode
                )
            )
        }

        val outcome = executeWorkerRequest(
            action = YtDlpWorkerProtocol.ACTION_DOWNLOAD,
            requireYtDlp = true,
            timeoutMs = timeoutMs,
            retryOnceOnBrokenWarmPipe = false,
            onProgress = onProgress
        ) { reqId, paths ->
            YtDlpWorkerProtocol.buildDownloadRequest(
                id = reqId,
                options = options,
                cacheDir = paths.cacheDir,
                quickJsExecutable = paths.quickJsExecutable
            )
        }.getOrElse { return Result.failure(it) }

        val resp = outcome.response
        val resolvedTargetMode = resp.targetMode ?: targetMode
        val resolvedFormatId = resp.formatId ?: options.formatId.orEmpty()
        val resolvedHost = resp.failedHost ?: YtDlpExtractor.hostOf(options.url)

        if (!resp.ok) {
            val errDetail = buildString {
                val mainError = resp.error?.trim().orEmpty()
                val errTail = resp.stderr?.trim().orEmpty()
                if (errTail.isNotEmpty() && errTail != mainError) {
                    append(errTail)
                    if (mainError.isNotEmpty()) {
                        append('\n')
                    }
                }
                if (mainError.isNotEmpty()) {
                    append(mainError)
                }
            }.ifBlank { "yt-dlp stream download failed" }

            val httpStatus = resp.httpStatus ?: YtDlpExecutionException.extractHttpStatus(errDetail)
            YtDlpExtractor.logTikTokDebug(
                "YtDlpProcessRunner.downloadToFile: FAILED targetMode=$resolvedTargetMode " +
                    "formatId=$resolvedFormatId hasTtChainToken=${resp.hasTtChainToken} " +
                    "httpStatus=${httpStatus ?: -1} host=$resolvedHost"
            )

            return Result.failure(
                YtDlpExecutionException(
                    exitCode = 1,
                    stdout = "",
                    stderr = errDetail,
                    httpStatusCode = httpStatus,
                    failedHost = resolvedHost?.takeIf { it.isNotEmpty() },
                    hasTtChainToken = resp.hasTtChainToken,
                    targetMode = resolvedTargetMode
                )
            )
        }

        YtDlpExtractor.logTikTokDebug(
            "YtDlpProcessRunner.downloadToFile: OK targetMode=$resolvedTargetMode " +
                "formatId=$resolvedFormatId hasTtChainToken=${resp.hasTtChainToken} " +
                "httpStatus=${resp.httpStatus ?: 200} host=$resolvedHost bytes=${resp.downloadedBytes}"
        )

        val resolvedPath = resp.filePath?.takeIf { it.isNotBlank() } ?: options.outputFile.absolutePath
        return Result.success(
            YtDlpWorkerDownloadResult(
                filePath = resolvedPath,
                downloadedBytes = resp.downloadedBytes,
                totalBytes = resp.totalBytes,
                mimeType = resp.mimeType,
                formatId = resp.formatId,
                pid = resp.pid,
                timing = outcome.timing,
                audioFilePath = resp.audioFilePath,
                audioBytes = resp.audioBytes,
                hasTtChainToken = resp.hasTtChainToken,
                targetMode = resolvedTargetMode
            )
        )
    }

    /**
     * Pre-compiles core unpacked `yt-dlp` Python modules into `PYTHONPYCACHEPREFIX` using Python's
     * built-in `compileall` module so subsequent cold starts skip source parsing.
     */
    suspend fun precompileYtDlpBytecode(
        timeoutMs: Long = VERSION_TIMEOUT_MS
    ): Result<ProcessExecutionResult> {
        val paths = runtimeManager.ensureRuntimeReady().getOrElse { return Result.failure(it) }
        val pkgDir = installer.ensurePackageUnpacked()
            ?: return Result.failure(YtDlpNotInstalledException())

        ensureCacheDirs(paths)
        val targets = buildList {
            val ytDlpRoot = File(pkgDir, "yt_dlp")
            if (ytDlpRoot.isDirectory) {
                add(ytDlpRoot.absolutePath)
            } else {
                add(pkgDir.absolutePath)
            }
        }

        // Compile top-level yt_dlp + core packages (utils, networking, extractor/youtube) quickly
        val script = """
            import compileall, os
            root = ${"\"${targets.first().replace("\\", "\\\\")}\""}
            compileall.compile_dir(root, maxlevels=0, quiet=1, force=False)
            for sub in ("utils", "networking", "downloader", os.path.join("extractor", "youtube")):
                sub_path = os.path.join(root, sub)
                if os.path.isdir(sub_path):
                    compileall.compile_dir(sub_path, maxlevels=2, quiet=1, force=False)
            common_py = os.path.join(root, "extractor", "common.py")
            if os.path.isfile(common_py):
                compileall.compile_file(common_py, quiet=1, force=False)
        """.trimIndent()

        return executeSubprocess(
            command = listOf(paths.pythonExecutable.absolutePath, "-c", script),
            environment = buildIsolatedEnvironment(
                paths = paths,
                pkgDir = pkgDir,
                scriptFile = installer.getInstalledScriptFile()
            ),
            workingDir = paths.homeDir,
            timeoutMs = timeoutMs
        )
    }

    /**
     * Runs `libpython_exec.so` with the given arguments in the isolated Python environment.
     */
    suspend fun runPython(
        args: List<String>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<ProcessExecutionResult> {
        val paths = runtimeManager.ensureRuntimeReady().getOrElse { return Result.failure(it) }
        ensureCacheDirs(paths)
        return executeSubprocess(
            command = listOf(paths.pythonExecutable.absolutePath) + args,
            environment = buildIsolatedEnvironment(paths),
            workingDir = paths.homeDir,
            timeoutMs = timeoutMs
        )
    }

    /**
     * Runs `libqjs.so` (QuickJS-NG) with the given arguments.
     */
    suspend fun runQuickJs(
        args: List<String>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<ProcessExecutionResult> {
        val paths = runtimeManager.ensureRuntimeReady().getOrElse { return Result.failure(it) }
        ensureCacheDirs(paths)
        return executeSubprocess(
            command = listOf(paths.quickJsExecutable.absolutePath) + args,
            environment = buildIsolatedEnvironment(paths),
            workingDir = paths.homeDir,
            timeoutMs = timeoutMs
        )
    }

    /**
     * Executes standalone `yt-dlp` via CLI subprocess with persistent disk cache (`--cache-dir`),
     * IPv4 forcing (`--force-ipv4`), bounded socket timeout, QuickJS-NG runtime, and unpacked
     * bytecode-cached package support.
     */
    suspend fun runYtDlp(
        ytDlpArgs: List<String>,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<ProcessExecutionResult> {
        val paths = runtimeManager.ensureRuntimeReady().getOrElse { return Result.failure(it) }
        val scriptFile = installer.getInstalledScriptFile()
            ?: return Result.failure(YtDlpNotInstalledException())
        val pkgDir = installer.ensurePackageUnpacked()
        ensureCacheDirs(paths)

        val command = buildYtDlpCliCommand(
            paths = paths,
            scriptFile = scriptFile,
            pkgDir = pkgDir,
            ytDlpArgs = ytDlpArgs,
            headers = headers
        )

        return executeSubprocess(
            command = command,
            environment = buildIsolatedEnvironment(
                paths = paths,
                pkgDir = pkgDir,
                scriptFile = scriptFile
            ),
            workingDir = paths.homeDir,
            timeoutMs = timeoutMs
        )
    }

    private suspend fun executeWorkerRequest(
        action: String,
        requireYtDlp: Boolean,
        timeoutMs: Long,
        retryOnceOnBrokenWarmPipe: Boolean = true,
        onProgress: ((YtDlpStreamProgress) -> Unit)? = null,
        requestBuilder: (requestId: String, paths: RuntimePaths) -> String
    ): Result<WorkerCallOutcome> = withContext(Dispatchers.IO) {
        if (requireYtDlp && installer.getInstalledScriptFile() == null) {
            return@withContext Result.failure(YtDlpNotInstalledException())
        }
        val paths = runtimeManager.ensureRuntimeReady().getOrElse { return@withContext Result.failure(it) }

        workerMutex.withLock {
            cancelIdleTimer()
            ensureCacheDirs(paths)

            val scriptFile = installer.getInstalledScriptFile()
            if (requireYtDlp && scriptFile == null) {
                return@withLock Result.failure(YtDlpNotInstalledException())
            }
            val pkgDir = if (scriptFile != null) installer.ensurePackageUnpacked() else null
            val fingerprint = installer.getInstalledFingerprint()
            val totalStartNanos = System.nanoTime()

            try {
                val outcome = withTimeout(timeoutMs.milliseconds) {
                    var attempt = 0
                    while (true) {
                        attempt++
                        val existing = synchronized(workerStateLock) { activeWorker }
                        val canReuse = existing != null &&
                            existing.isAlive() &&
                            existing.ytdlpFingerprint == fingerprint &&
                            (!requireYtDlp || existing.ytdlpLoaded)

                        val session: WorkerSession
                        val workerWarm: Boolean
                        val pythonReadyMs: Long

                        if (canReuse) {
                            session = existing
                            workerWarm = true
                            pythonReadyMs = 0L
                        } else {
                            if (existing != null) {
                                invalidateAndKillWorker(existing)
                            }
                            val spawnStartNanos = System.nanoTime()
                            session = spawnWorkerWithCancellationGuard(
                                paths = paths,
                                pkgDir = pkgDir,
                                scriptFile = scriptFile,
                                fingerprint = fingerprint
                            )
                            pythonReadyMs = elapsedMsSince(spawnStartNanos)
                            workerWarm = false
                        }

                        val requestId = "req-${requestIdCounter.incrementAndGet()}"
                        val requestJson = requestBuilder(requestId, paths)
                        session.clearStderrTail()

                        try {
                            val response = sendAndReceiveWithCancellationGuard(
                                session = session,
                                requestId = requestId,
                                requestJson = requestJson,
                                onProgress = onProgress
                            )
                            val totalMs = elapsedMsSince(totalStartNanos)
                            val timing = YtDlpWorkerTiming(
                                workerWarm = workerWarm,
                                pythonReadyMs = pythonReadyMs,
                                extractMs = response.extractMs,
                                totalMs = totalMs
                            )
                            return@withTimeout WorkerCallOutcome(
                                response = response,
                                timing = timing
                            )
                        } catch (ioe: IOException) {
                            // Worker died or pipe broke; kill it and transparently respawn once
                            // if we were attempting to reuse a previously warm worker.
                            invalidateAndKillWorker(session)
                            if (retryOnceOnBrokenWarmPipe && workerWarm && attempt == 1) {
                                AppLog.w(TAG, "Warm yt-dlp worker died mid-request; respawning fresh worker", ioe)
                                continue
                            }
                            throw ioe
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    error("Unreachable")
                }

                // Worker completed cleanly — keep it warm until idle timeout expires
                synchronized(workerStateLock) { activeWorker }?.let { liveSession ->
                    if (liveSession.isAlive()) {
                        scheduleIdleShutdown(liveSession)
                    }
                }
                logPerf(action, outcome.timing)
                Result.success(outcome)
            } catch (tce: TimeoutCancellationException) {
                shutdownWorker("timeout after ${timeoutMs}ms")
                AppLog.w(TAG, "yt-dlp worker timed out after ${timeoutMs}ms on action=$action", tce)
                Result.failure(IOException("yt-dlp worker timed out after ${timeoutMs}ms", tce))
            } catch (ce: CancellationException) {
                shutdownWorker("coroutine cancelled")
                throw ce
            } catch (t: Throwable) {
                shutdownWorker("error: ${t.message}")
                AppLog.w(TAG, "yt-dlp worker failed on action=$action: ${t.message}", t)
                Result.failure(t)
            }
        }
    }

    private suspend fun spawnWorkerWithCancellationGuard(
        paths: RuntimePaths,
        pkgDir: File?,
        scriptFile: File?,
        fingerprint: String?
    ): WorkerSession = coroutineScope {
        val command = listOf(
            paths.pythonExecutable.absolutePath,
            "-u",
            paths.workerScriptFile.absolutePath
        )
        val envMap = buildIsolatedEnvironment(
            paths = paths,
            pkgDir = pkgDir,
            scriptFile = scriptFile
        )

        val builder = ProcessBuilder(command).apply {
            directory(paths.homeDir)
            redirectErrorStream(false)
            val env = environment()
            env.clear()
            env.putAll(envMap)
        }

        val spawned = builder.start()
        val stderrTail = ArrayDeque<String>()
        val stderrLock = Any()
        startStderrDrainer(spawned.errorStream, stderrTail, stderrLock)

        val completedNormally = AtomicBoolean(false)
        val cancelWatcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!completedNormally.get()) {
                    terminateProcessSafely(spawned)
                }
            }
        }

        try {
            val stdin = BufferedWriter(OutputStreamWriter(spawned.outputStream, Charsets.UTF_8))
            val stdout = BufferedReader(InputStreamReader(spawned.inputStream, Charsets.UTF_8))

            val readyLine = runInterruptible(Dispatchers.IO) {
                stdout.readLine()
            } ?: throw IOException(
                "yt-dlp worker exited before ready handshake: ${
                    synchronized(stderrLock) { stderrTail.joinToString("\n") }.ifBlank { "no stderr" }
                }"
            )

            val ready = YtDlpWorkerProtocol.parseReadyLine(readyLine)
            completedNormally.set(true)
            cancelWatcher.cancel()

            val session = WorkerSession(
                process = spawned,
                pid = ready.pid,
                ytdlpLoaded = ready.ytdlpLoaded,
                ytdlpFingerprint = fingerprint,
                stdin = stdin,
                stdout = stdout,
                stderrTail = stderrTail,
                stderrLock = stderrLock
            )
            synchronized(workerStateLock) {
                activeWorker = session
            }
            session
        } catch (t: Throwable) {
            cancelWatcher.cancel()
            terminateProcessSafely(spawned)
            throw t
        }
    }

    private suspend fun sendAndReceiveWithCancellationGuard(
        session: WorkerSession,
        requestId: String,
        requestJson: String,
        onProgress: ((YtDlpStreamProgress) -> Unit)? = null
    ): YtDlpWorkerResponse = coroutineScope {
        val completedNormally = AtomicBoolean(false)
        val cancelWatcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!completedNormally.get()) {
                    invalidateAndKillWorker(session)
                }
            }
        }

        try {
            val response = runInterruptible(Dispatchers.IO) {
                session.stdin.write(requestJson)
                session.stdin.newLine()
                session.stdin.flush()

                while (true) {
                    val line = session.stdout.readLine()
                        ?: throw IOException(
                            "yt-dlp worker closed stdout unexpectedly: ${
                                session.snapshotStderrTail().ifBlank { "EOF" }
                            }"
                        )
                    if (line.isBlank()) continue
                    when (val frame = YtDlpWorkerProtocol.parseFrameLine(line)) {
                        is YtDlpWorkerFrame.Progress -> {
                            if (frame.id.isEmpty() || frame.id == requestId) {
                                onProgress?.invoke(frame.progress)
                            }
                        }

                        is YtDlpWorkerFrame.Response -> {
                            if (frame.id.isEmpty() || frame.id == requestId) {
                                return@runInterruptible frame.response
                            }
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                error("Unreachable")
            }
            completedNormally.set(true)
            cancelWatcher.cancel()
            response
        } catch (t: Throwable) {
            cancelWatcher.cancel()
            if (t is CancellationException) {
                invalidateAndKillWorker(session)
            }
            throw t
        }
    }

    private fun startStderrDrainer(
        errorStream: InputStream,
        stderrTail: ArrayDeque<String>,
        stderrLock: Any
    ) {
        Thread(
            {
                try {
                    BufferedReader(InputStreamReader(errorStream, Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            val trimmed = line.take(MAX_STDERR_LINE_CHARS)
                            synchronized(stderrLock) {
                                if (stderrTail.size >= MAX_STDERR_TAIL_LINES) {
                                    stderrTail.removeFirst()
                                }
                                stderrTail.addLast(trimmed)
                            }
                        }
                    }
                } catch (_: IOException) {
                    // Expected when worker is terminated
                }
            },
            "sdm-ytdlp-worker-stderr"
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun scheduleIdleShutdown(targetSession: WorkerSession) {
        cancelIdleTimer()
        if (idleTimeoutMs <= 0L) return
        idleShutdownJob = lifecycleScope.launch {
            delay(idleTimeoutMs.milliseconds)
            if (workerMutex.tryLock()) {
                try {
                    val shouldKill = synchronized(workerStateLock) {
                        if (activeWorker === targetSession) {
                            activeWorker = null
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldKill) {
                        AppLog.d(
                            TAG,
                            "Auto-shutting down idle yt-dlp worker pid=${targetSession.pid} after ${idleTimeoutMs}ms"
                        )
                        terminateWorkerSessionSafely(targetSession)
                    }
                } finally {
                    workerMutex.unlock()
                }
            }
        }
    }

    private fun cancelIdleTimer() {
        idleShutdownJob?.cancel()
        idleShutdownJob = null
    }

    private fun invalidateAndKillWorker(session: WorkerSession) {
        synchronized(workerStateLock) {
            if (activeWorker === session) {
                activeWorker = null
            }
        }
        terminateWorkerSessionSafely(session)
    }

    private fun terminateWorkerSessionSafely(session: WorkerSession) {
        terminateProcessSafely(session.process)
        runCatching { session.stdin.close() }
        runCatching { session.stdout.close() }
    }

    private suspend fun executeSubprocess(
        command: List<String>,
        environment: Map<String, String>,
        workingDir: File,
        timeoutMs: Long
    ): Result<ProcessExecutionResult> = withContext(Dispatchers.IO) {
        val startNanos = System.nanoTime()
        var process: Process? = null
        try {
            val result = withTimeout(timeoutMs.milliseconds) {
                val builder = ProcessBuilder(command).apply {
                    directory(workingDir)
                    redirectErrorStream(false)
                    val env = environment()
                    env.clear()
                    env.putAll(environment)
                }

                val spawned = builder.start()
                process = spawned
                runCatching { spawned.outputStream.close() }

                try {
                    coroutineScope {
                        // Immediately SIGKILL the child process the moment this scope enters
                        // cancellation/timeout so stdout/stderr pipes close and reader coroutines
                        // unblock without deadlocking structured concurrency.
                        val cancelWatcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                            try {
                                awaitCancellation()
                            } finally {
                                terminateProcessSafely(spawned)
                            }
                        }

                        val stdoutDeferred = async(Dispatchers.IO) {
                            readBoundedStream(spawned.inputStream, MAX_STDOUT_BYTES)
                        }
                        val stderrDeferred = async(Dispatchers.IO) {
                            readBoundedStream(spawned.errorStream, MAX_STDERR_BYTES)
                        }

                        val exitCode = runInterruptible(Dispatchers.IO) {
                            spawned.waitFor()
                        }
                        val stdout = stdoutDeferred.await()
                        val stderr = stderrDeferred.await()
                        cancelWatcher.cancel()
                        val durationMs = elapsedMsSince(startNanos)

                        ProcessExecutionResult(
                            exitCode = exitCode,
                            stdout = stdout,
                            stderr = stderr,
                            durationMs = durationMs
                        )
                    }
                } finally {
                    terminateProcessSafely(spawned)
                }
            }
            Result.success(result)
        } catch (tce: TimeoutCancellationException) {
            terminateProcessSafely(process)
            AppLog.w(TAG, "Subprocess timed out after ${timeoutMs}ms", tce)
            Result.failure(IOException("Subprocess timed out after ${timeoutMs}ms", tce))
        } catch (ce: CancellationException) {
            terminateProcessSafely(process)
            throw ce
        } catch (t: Throwable) {
            terminateProcessSafely(process)
            AppLog.w(TAG, "Subprocess execution failed: ${t.message}", t)
            Result.failure(t)
        } finally {
            terminateProcessSafely(process)
        }
    }

    private fun terminateProcessSafely(process: Process?) {
        if (process == null) return
        runCatching {
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(FORCE_KILL_WAIT_MS, TimeUnit.MILLISECONDS)
            }
        }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
        runCatching { process.outputStream.close() }
    }

    private fun readBoundedStream(input: InputStream, maxBytes: Int): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var total = 0
        try {
            input.use { stream ->
                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    if (read == 0) continue
                    val remaining = maxBytes - total
                    if (remaining > 0) {
                        val toWrite = minOf(read, remaining)
                        output.write(buffer, 0, toWrite)
                        total += toWrite
                    }
                    // Continue draining pipe even after cap so child process never blocks on SIGPIPE/full pipe
                }
            }
        } catch (_: IOException) {
            // Expected when process is forcefully destroyed on cancellation/timeout
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun ensureCacheDirs(paths: RuntimePaths) {
        if (!paths.cacheDir.exists()) {
            runCatching { paths.cacheDir.mkdirs() }
        }
        if (!paths.pycacheDir.exists()) {
            runCatching { paths.pycacheDir.mkdirs() }
        }
    }

    private fun elapsedMsSince(startNanos: Long): Long =
        ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)

    private fun logPerf(action: String, timing: YtDlpWorkerTiming) {
        if (BuildConfig.DEBUG) {
            runCatching {
                Log.d(
                    PERF_TAG,
                    "action=$action workerWarm=${timing.workerWarm} " +
                        "pythonReadyMs=${timing.pythonReadyMs} " +
                        "extractMs=${timing.extractMs} " +
                        "totalMs=${timing.totalMs}"
                )
            }
        }
    }

    companion object {
        private const val TAG = "SDM_YTDLP_RUNNER"
        const val PERF_TAG = "YtDlpPerf"
        const val DEFAULT_TIMEOUT_MS = 45_000L
        const val DEFAULT_STREAM_TIMEOUT_MS = 10 * 60 * 1000L
        const val VERSION_TIMEOUT_MS = 15_000L
        const val DEFAULT_IDLE_TIMEOUT_MS = 90_000L
        const val DEFAULT_SOCKET_TIMEOUT_SEC = YtDlpExtractOptions.DEFAULT_SOCKET_TIMEOUT_SEC
        private const val FORCE_KILL_WAIT_MS = 500L
        private const val STREAM_BUFFER_BYTES = 8 * 1024
        private const val MAX_STDOUT_BYTES = 16 * 1024 * 1024 // 16 MiB for large JSON dumps
        private const val MAX_STDERR_BYTES = 512 * 1024 // 512 KiB
        private const val MAX_STDERR_TAIL_LINES = 128
        private const val MAX_STDERR_LINE_CHARS = 2048

        internal fun buildIsolatedEnvironment(
            paths: RuntimePaths,
            pkgDir: File? = null,
            scriptFile: File? = null
        ): Map<String, String> =
            LinkedHashMap<String, String>().apply {
                val pythonPathParts = buildList {
                    if (pkgDir != null) add(pkgDir.absolutePath)
                    add(paths.pythonPath)
                    if (scriptFile != null) add(scriptFile.absolutePath)
                }
                put("PYTHONHOME", paths.pythonHomeDir.absolutePath)
                put("PYTHONPATH", pythonPathParts.joinToString(":"))
                put("LD_LIBRARY_PATH", paths.nativeLibraryDir.absolutePath)
                put("TMPDIR", paths.tempDir.absolutePath)
                put("SSL_CERT_FILE", paths.caCertFile.absolutePath)
                put("PYTHONPYCACHEPREFIX", paths.pycacheDir.absolutePath)
                put("PYTHONNOUSERSITE", "1")
                put("PYTHONIOENCODING", "utf-8")
                put("HOME", paths.homeDir.absolutePath)
                put("LANG", "C.UTF-8")
                put("LC_ALL", "C.UTF-8")
                if (pkgDir != null) {
                    put("SDM_YTDLP_PKG_DIR", pkgDir.absolutePath)
                }
                if (scriptFile != null) {
                    put("SDM_YTDLP_SCRIPT", scriptFile.absolutePath)
                }
                System.getenv("PATH")?.takeIf { it.isNotBlank() }?.let { put("PATH", it) }
            }

        internal fun buildYtDlpCliCommand(
            paths: RuntimePaths,
            scriptFile: File,
            pkgDir: File?,
            ytDlpArgs: List<String>,
            headers: Map<String, String> = emptyMap()
        ): List<String> = buildList {
            add(paths.pythonExecutable.absolutePath)
            if (pkgDir != null) {
                add("-m")
                add("yt_dlp")
            } else {
                add(scriptFile.absolutePath)
            }
            add("--js-runtimes")
            add("quickjs:${paths.quickJsExecutable.absolutePath}")
            add("--no-warnings")
            add("--no-color")
            add("--cache-dir")
            add(paths.cacheDir.absolutePath)
            add("--force-ipv4")
            add("--socket-timeout")
            add(DEFAULT_SOCKET_TIMEOUT_SEC.toString())
            addAll(buildHeaderArgs(headers))
            addAll(ytDlpArgs)
        }

        internal fun buildHeaderArgs(headers: Map<String, String>): List<String> {
            if (headers.isEmpty()) return emptyList()
            val args = mutableListOf<String>()
            for ((rawKey, rawValue) in headers) {
                val key = sanitizeSingleLine(rawKey)
                val value = sanitizeSingleLine(rawValue)
                if (key.isEmpty() || value.isEmpty()) continue
                when (key.lowercase(Locale.ROOT)) {
                    "user-agent" -> {
                        args.add("--user-agent")
                        args.add(value)
                    }

                    "referer" -> {
                        args.add("--referer")
                        args.add(value)
                    }

                    else -> {
                        args.add("--add-header")
                        args.add("$key:$value")
                    }
                }
            }
            return args
        }

        private const val TARGET_MODE_SOURCE_PAGE = "sourcePageUrl"
        private const val TARGET_MODE_DIRECT_URL = "directUrl"
        private val DIRECT_MEDIA_PATH_REGEX = Regex(
            pattern = """\.(?:mp4|m4v|webm|mov|m4a|mp3|opus|aac|ogg)(?:$|[?#])""",
            option = RegexOption.IGNORE_CASE
        )

        internal fun classifyDownloadTargetMode(url: String): String {
            val trimmed = url.trim()
            val lower = trimmed.lowercase(Locale.ROOT)
            return if (lower.contains("/video/tos/") || DIRECT_MEDIA_PATH_REGEX.containsMatchIn(trimmed)) {
                TARGET_MODE_DIRECT_URL
            } else {
                TARGET_MODE_SOURCE_PAGE
            }
        }

        private fun sanitizeSingleLine(value: String): String =
            value.replace("\r", "").replace("\n", "").trim()
    }
}
