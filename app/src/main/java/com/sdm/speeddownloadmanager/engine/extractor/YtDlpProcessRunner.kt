package com.sdm.speeddownloadmanager.engine.extractor

import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

/**
 * Thrown when `yt-dlp` has not been installed yet by the user.
 */
class YtDlpNotInstalledException(
    message: String = "yt-dlp is not installed. Install it first before extracting media."
) : IllegalStateException(message)

/**
 * Thrown when a `yt-dlp` / Python / QuickJS-NG subprocess exits with a non-zero exit code.
 */
class YtDlpExecutionException(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    message: String = buildMessage(exitCode, stderr)
) : IOException(message) {
    companion object {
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
 * and standalone `yt-dlp` script in strictly isolated, timeout-bounded subprocesses.
 *
 * Every execution is wrapped in `withTimeout(...)` and `try { ... } finally { process.destroyForcibly() }`
 * so zero orphan Python or QuickJS processes can survive cancellation or timeouts.
 */
class YtDlpProcessRunner(
    private val runtimeManager: PythonRuntimeManager,
    private val installer: YtDlpInstaller
) {

    /**
     * Runs `libpython_exec.so` with the given arguments in the isolated Python environment.
     */
    suspend fun runPython(
        args: List<String>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<ProcessExecutionResult> {
        val paths = runtimeManager.ensureRuntimeReady().getOrElse { return Result.failure(it) }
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
        return executeSubprocess(
            command = listOf(paths.quickJsExecutable.absolutePath) + args,
            environment = buildIsolatedEnvironment(paths),
            workingDir = paths.homeDir,
            timeoutMs = timeoutMs
        )
    }

    /**
     * Executes standalone `yt-dlp` through `libpython_exec.so` with QuickJS-NG configured via
     * `--js-runtimes quickjs:<libqjs.so>` and optional forwarded HTTP headers.
     */
    suspend fun runYtDlp(
        ytDlpArgs: List<String>,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<ProcessExecutionResult> {
        val paths = runtimeManager.ensureRuntimeReady().getOrElse { return Result.failure(it) }
        val scriptFile = installer.getInstalledScriptFile()
            ?: return Result.failure(YtDlpNotInstalledException())

        val command = buildList {
            add(paths.pythonExecutable.absolutePath)
            add(scriptFile.absolutePath)
            add("--js-runtimes")
            add("quickjs:${paths.quickJsExecutable.absolutePath}")
            add("--no-warnings")
            add("--no-color")
            add("--no-cache-dir")
            addAll(buildHeaderArgs(headers))
            addAll(ytDlpArgs)
        }

        return executeSubprocess(
            command = command,
            environment = buildIsolatedEnvironment(paths),
            workingDir = paths.homeDir,
            timeoutMs = timeoutMs
        )
    }

    /**
     * Queries the installed `yt-dlp` version by executing `yt-dlp --version`.
     */
    suspend fun getYtDlpVersion(timeoutMs: Long = VERSION_TIMEOUT_MS): Result<String> {
        val result = runYtDlp(
            ytDlpArgs = listOf("--version"),
            timeoutMs = timeoutMs
        ).getOrElse { return Result.failure(it) }

        if (result.exitCode != 0) {
            return Result.failure(
                YtDlpExecutionException(result.exitCode, result.stdout, result.stderr)
            )
        }
        val version = result.stdout.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        if (version.isEmpty()) {
            return Result.failure(IOException("yt-dlp --version returned empty output"))
        }
        return Result.success(version)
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
                        val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)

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

    companion object {
        private const val TAG = "SDM_YTDLP_RUNNER"
        const val DEFAULT_TIMEOUT_MS = 45_000L
        const val VERSION_TIMEOUT_MS = 15_000L
        private const val FORCE_KILL_WAIT_MS = 500L
        private const val STREAM_BUFFER_BYTES = 8 * 1024
        private const val MAX_STDOUT_BYTES = 16 * 1024 * 1024 // 16 MiB for large JSON dumps
        private const val MAX_STDERR_BYTES = 512 * 1024 // 512 KiB

        internal fun buildIsolatedEnvironment(paths: RuntimePaths): Map<String, String> =
            LinkedHashMap<String, String>().apply {
                put("PYTHONHOME", paths.pythonHomeDir.absolutePath)
                put("PYTHONPATH", paths.pythonPath)
                put("LD_LIBRARY_PATH", paths.nativeLibraryDir.absolutePath)
                put("TMPDIR", paths.tempDir.absolutePath)
                put("SSL_CERT_FILE", paths.caCertFile.absolutePath)
                put("PYTHONDONTWRITEBYTECODE", "1")
                put("PYTHONNOUSERSITE", "1")
                put("PYTHONIOENCODING", "utf-8")
                put("HOME", paths.homeDir.absolutePath)
                put("LANG", "C.UTF-8")
                put("LC_ALL", "C.UTF-8")
                System.getenv("PATH")?.takeIf { it.isNotBlank() }?.let { put("PATH", it) }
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

        private fun sanitizeSingleLine(value: String): String =
            value.replace("\r", "").replace("\n", "").trim()
    }
}
