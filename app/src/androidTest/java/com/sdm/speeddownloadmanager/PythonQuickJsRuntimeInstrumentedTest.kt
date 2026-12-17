package com.sdm.speeddownloadmanager

import android.content.Context
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.engine.extractor.PythonRuntimeManager
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpInstaller
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpProcessRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class PythonQuickJsRuntimeInstrumentedTest {

    private lateinit var context: Context
    private lateinit var runtimeManager: PythonRuntimeManager
    private lateinit var processRunner: YtDlpProcessRunner

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        runtimeManager = PythonRuntimeManager(context)
        val installer = YtDlpInstaller(
            context = context,
            clientProvider = { OkHttpClient() }
        )
        processRunner = YtDlpProcessRunner(
            runtimeManager = runtimeManager,
            installer = installer
        )
    }

    @After
    fun tearDown() {
        processRunner.shutdownWorker("test teardown")
    }

    @Test
    fun ensureRuntimeReady_succeedsAndExecutesPython313PlusWithStdlibAndSsl() = runBlocking {
        val readyResult = runtimeManager.ensureRuntimeReady()
        assertTrue(
            "ensureRuntimeReady() failed: ${readyResult.exceptionOrNull()}",
            readyResult.isSuccess
        )
        val paths = readyResult.getOrThrow()
        assertTrue("libpython_exec.so missing", paths.pythonExecutable.isFile && paths.pythonExecutable.canExecute())
        assertTrue("libqjs.so missing", paths.quickJsExecutable.isFile && paths.quickJsExecutable.canExecute())
        assertTrue("stdlib.zip missing", paths.stdlibZipFile.isFile && paths.stdlibZipFile.length() > 1_000_000L)
        assertTrue("cacert.pem missing", paths.caCertFile.isFile && paths.caCertFile.length() > 50_000L)
        assertTrue("ytdlp_worker.py missing", paths.workerScriptFile.isFile && paths.workerScriptFile.length() > 500L)
        assertTrue("ytdlp_cache dir missing", paths.cacheDir.isDirectory)
        assertTrue("pycache dir missing", paths.pycacheDir.isDirectory)
        assertTrue(
            "Expected lib-dynload symlinks to exist",
            (paths.dynloadDir.listFiles()?.size ?: 0) >= 20
        )

        val pyScript = """
            import os, sys, ssl, json, sqlite3, zlib
            ctx = ssl.create_default_context()
            stats = ctx.cert_store_stats()
            payload = {
                "version": sys.version,
                "major": sys.version_info.major,
                "minor": sys.version_info.minor,
                "zlib_ok": zlib.decompress(zlib.compress(b"sdm")) == b"sdm",
                "sqlite_version": sqlite3.sqlite_version,
                "ca_certs": stats.get("x509_ca", 0),
                "ssl_cert_file": os.environ.get("SSL_CERT_FILE", ""),
                "pycache_prefix": os.environ.get("PYTHONPYCACHEPREFIX", ""),
                "dont_write_bytecode": "PYTHONDONTWRITEBYTECODE" in os.environ
            }
            print(json.dumps(payload))
        """.trimIndent()

        val execResult = processRunner.runPython(listOf("-c", pyScript))
        assertTrue(
            "runPython failed: ${execResult.exceptionOrNull()}",
            execResult.isSuccess
        )
        val output = execResult.getOrThrow()
        assertEquals(
            "Python exited with ${output.exitCode}; stderr=${output.stderr}; stdout=${output.stdout}",
            0,
            output.exitCode
        )
        assertTrue(
            "Expected Python 3.13+ version output, got: ${output.stdout}",
            output.stdout.contains("\"major\": 3") &&
                (output.stdout.contains("\"minor\": 13") || output.stdout.contains("\"minor\": 14"))
        )
        assertTrue("Expected zlib_ok=true in ${output.stdout}", output.stdout.contains("\"zlib_ok\": true"))
        assertTrue(
            "Expected bundled CA roots loaded in SSL context: ${output.stdout}",
            !output.stdout.contains("\"ca_certs\": 0")
        )
        assertTrue(
            "Expected PYTHONPYCACHEPREFIX to be set in ${output.stdout}",
            output.stdout.contains(paths.pycacheDir.name)
        )
        assertTrue(
            "Expected PYTHONDONTWRITEBYTECODE to be absent in ${output.stdout}",
            output.stdout.contains("\"dont_write_bytecode\": false")
        )
    }

    @Test
    fun quickJsRuntime_executesVersionAndEvaluatesExpression() = runBlocking {
        val versionResult = processRunner.runQuickJs(listOf("--version")).getOrThrow()
        assertEquals(
            "libqjs.so --version failed: exit=${versionResult.exitCode}, stderr=${versionResult.stderr}",
            0,
            versionResult.exitCode
        )
        assertTrue(
            "Expected non-empty QuickJS-NG version, got stdout='${versionResult.stdout}' stderr='${versionResult.stderr}'",
            (versionResult.stdout + versionResult.stderr).trim().isNotEmpty()
        )

        val evalResult = processRunner.runQuickJs(listOf("-e", "print(1+2)")).getOrThrow()
        assertEquals(
            "libqjs.so -e failed: exit=${evalResult.exitCode}, stderr=${evalResult.stderr}",
            0,
            evalResult.exitCode
        )
        assertEquals("3", evalResult.stdout.trim())
    }

    @Test
    fun persistentWorker_startsLazilyReusesPidForSequentialRequestsAndTerminatesCleanly() = runBlocking {
        val sandboxRoot = File(context.cacheDir, "sdm_worker_test_${System.nanoTime()}").apply { mkdirs() }
        val isolatedFiles = File(sandboxRoot, "files").apply { mkdirs() }
        val isolatedCache = File(sandboxRoot, "cache").apply { mkdirs() }

        val isolatedRuntime = PythonRuntimeManager(
            context = context,
            filesDirProvider = { isolatedFiles },
            cacheDirProvider = { isolatedCache }
        )
        val isolatedInstaller = YtDlpInstaller(
            context = context,
            clientProvider = { OkHttpClient() },
            filesDirProvider = { isolatedFiles },
            cacheDirProvider = { isolatedCache }
        )
        val isolatedRunner = YtDlpProcessRunner(
            runtimeManager = isolatedRuntime,
            installer = isolatedInstaller,
            idleTimeoutMs = 90_000L
        )

        try {
            // Place a lightweight valid yt-dlp zipimport archive into isolated files/ytdlp/yt-dlp
            val ytdlpDir = File(isolatedFiles, "ytdlp").apply { mkdirs() }
            val fakeScript = File(ytdlpDir, YtDlpInstaller.SCRIPT_FILENAME)
            fakeScript.writeBytes(buildFakeYtDlpZipImport("2026.99.01-test"))

            // Strictly lazy: no worker process should exist prior to first request
            assertNull("Worker must not start before first request", isolatedRunner.activeWorkerPid())

            // 1st request: cold start lazily unpacks pkg/ and boots warm worker
            val ping1 = isolatedRunner.pingWorker().getOrThrow()
            assertTrue("Expected positive worker PID, got ${ping1.pid}", ping1.pid > 0)
            assertFalse("First request should cold-start worker", ping1.timing.workerWarm)
            assertTrue("Worker should have loaded yt_dlp", ping1.ytdlpLoaded)
            assertEquals("2026.99.01-test", ping1.ytdlpVersion)
            assertEquals(ping1.pid, isolatedRunner.activeWorkerPid())
            assertTrue(
                "Expected lazy unpack of files/ytdlp/pkg/yt_dlp",
                File(isolatedFiles, "ytdlp/pkg/yt_dlp/version.py").isFile
            )

            // 2nd request (version): must reuse the exact same warm worker PID
            val version = isolatedRunner.getYtDlpVersion().getOrThrow()
            assertEquals("2026.99.01-test", version)
            assertEquals(
                "Expected version request to reuse warm worker PID ${ping1.pid}",
                ping1.pid,
                isolatedRunner.activeWorkerPid()
            )

            // 3rd request (ping): confirm workerWarm=true, pythonReadyMs=0, identical PID
            val ping2 = isolatedRunner.pingWorker().getOrThrow()
            assertEquals("Expected 2nd ping to reuse same worker PID", ping1.pid, ping2.pid)
            assertTrue("Expected 2nd ping to report workerWarm=true", ping2.timing.workerWarm)
            assertEquals(0L, ping2.timing.pythonReadyMs)

            // Shutdown must kill worker cleanly in < 2s without leaving a live process
            val stopStartMs = SystemClock.elapsedRealtime()
            isolatedRunner.shutdownWorker("instrumented test shutdown")
            val stopElapsedMs = SystemClock.elapsedRealtime() - stopStartMs
            assertTrue(
                "Expected worker shutdown within 2000ms, took ${stopElapsedMs}ms",
                stopElapsedMs < 2_000L
            )
            assertNull(isolatedRunner.activeWorkerPid())

            delay(150L)
            assertFalse(
                "Worker PID ${ping1.pid} should not remain running after shutdown",
                isPidAlive(ping1.pid)
            )

            // Respawn worker, start a blocking extraction, cancel mid-flight -> killed in < 2s, then recovers
            val pingAfterShutdown = isolatedRunner.pingWorker().getOrThrow()
            val workerPidBeforeCancel = pingAfterShutdown.pid
            assertTrue(workerPidBeforeCancel > 0)

            val slowExtractJob = launch(Dispatchers.IO) {
                isolatedRunner.extractInfoJson(
                    com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractOptions(
                        url = "https://www.youtube.com/watch?v=slow_cancel_test",
                        noPlaylist = true,
                        flatPlaylist = false
                    ),
                    timeoutMs = 45_000L
                )
            }
            // Give the worker a moment to enter extract_info sleep
            delay(250L)

            val cancelStartMs = SystemClock.elapsedRealtime()
            slowExtractJob.cancel()
            slowExtractJob.join()
            val cancelElapsedMs = SystemClock.elapsedRealtime() - cancelStartMs
            assertTrue(
                "Expected worker cancellation to terminate within 2000ms, took ${cancelElapsedMs}ms",
                cancelElapsedMs < 2_000L
            )
            assertNull(isolatedRunner.activeWorkerPid())

            delay(150L)
            assertFalse(
                "Cancelled worker PID $workerPidBeforeCancel should not remain alive",
                isPidAlive(workerPidBeforeCancel)
            )

            // Next request transparently respawns a fresh worker with a new PID
            val recoveredPing = isolatedRunner.pingWorker().getOrThrow()
            assertTrue("Expected recovered worker PID > 0", recoveredPing.pid > 0)
            assertFalse("Recovered worker should be cold-started", recoveredPing.timing.workerWarm)
        } finally {
            isolatedRunner.shutdownWorker("cleanup")
            runCatching { sandboxRoot.deleteRecursively() }
        }
    }

    @Test
    fun pycachePrefixAndYtDlpCacheDirs_compileBytecodeAndCleanUpOnAndroid16() = runBlocking {
        val sandboxRoot = File(context.cacheDir, "sdm_cache_test_${System.nanoTime()}").apply { mkdirs() }
        val isolatedFiles = File(sandboxRoot, "files").apply { mkdirs() }
        val isolatedCache = File(sandboxRoot, "cache").apply { mkdirs() }

        val isolatedRuntime = PythonRuntimeManager(
            context = context,
            filesDirProvider = { isolatedFiles },
            cacheDirProvider = { isolatedCache }
        )
        val isolatedInstaller = YtDlpInstaller(
            context = context,
            clientProvider = { OkHttpClient() },
            filesDirProvider = { isolatedFiles },
            cacheDirProvider = { isolatedCache }
        )
        val isolatedRunner = YtDlpProcessRunner(
            runtimeManager = isolatedRuntime,
            installer = isolatedInstaller
        )

        try {
            val paths = isolatedRuntime.ensureRuntimeReady().getOrThrow()
            assertTrue("ytdlp_cache directory should exist", paths.cacheDir.isDirectory)
            assertTrue("pycache directory should exist", paths.pycacheDir.isDirectory)

            val ytdlpDir = File(isolatedFiles, "ytdlp").apply { mkdirs() }
            File(ytdlpDir, YtDlpInstaller.SCRIPT_FILENAME)
                .writeBytes(buildFakeYtDlpZipImport("2026.99.02-cache"))

            // Pre-compile unpacked yt_dlp bytecode into PYTHONPYCACHEPREFIX
            val compileResult = isolatedRunner.precompileYtDlpBytecode().getOrThrow()
            assertEquals(
                "compileall failed: stderr=${compileResult.stderr}",
                0,
                compileResult.exitCode
            )
            val pycFiles = paths.pycacheDir.walkTopDown().filter { it.isFile && it.extension == "pyc" }.toList()
            assertTrue(
                "Expected compiled .pyc files in ${paths.pycacheDir.absolutePath}",
                pycFiles.isNotEmpty()
            )

            // Verify Python can read/write inside ytdlp_cache
            val cacheProbeScript = """
                import os
                p = os.path.join(${"\"${paths.cacheDir.absolutePath}\""}, "youtube-nsig", "probe.json")
                os.makedirs(os.path.dirname(p), exist_ok=True)
                with open(p, "w") as f:
                    f.write('{"ok":true}')
                print("CACHE_OK")
            """.trimIndent()
            val probeResult = isolatedRunner.runPython(listOf("-c", cacheProbeScript)).getOrThrow()
            assertEquals(0, probeResult.exitCode)
            assertEquals("CACHE_OK", probeResult.stdout.trim())
            val probeFile = File(paths.cacheDir, "youtube-nsig/probe.json")
            assertTrue("Expected cache probe file to exist", probeFile.isFile)

            // Verify uninstall cleans both ytdlp_cache and pycache cleanly
            isolatedInstaller.uninstall()
            assertFalse("Expected ytdlp_cache probe file to be cleared", probeFile.exists())
            val remainingPyc = paths.pycacheDir.walkTopDown().filter { it.isFile && it.extension == "pyc" }.toList()
            assertTrue("Expected pycache to be cleared on uninstall", remainingPyc.isEmpty())
        } finally {
            isolatedRunner.shutdownWorker("cleanup")
            runCatching { sandboxRoot.deleteRecursively() }
        }
    }

    @Test
    fun coroutineCancellation_terminatesLongRunningPythonProcessPromptlyWithoutLeak() = runBlocking {
        assertTrue(runtimeManager.ensureRuntimeReady().isSuccess)

        val pidFile = File(context.cacheDir, "sdm_cancel_test_${System.nanoTime()}.pid")
        try {
            val sleepScript = """
                import os, time
                with open(${"\"${pidFile.absolutePath}\""}, "w") as f:
                    f.write(str(os.getpid()))
                time.sleep(30)
            """.trimIndent()

            val job = launch(Dispatchers.IO) {
                processRunner.runPython(listOf("-c", sleepScript), timeoutMs = 45_000L)
            }

            // Wait until the child Python process has actually started and written its PID
            val waitDeadline = SystemClock.elapsedRealtime() + 5_000L
            while (!pidFile.exists() || pidFile.length() == 0L) {
                if (SystemClock.elapsedRealtime() > waitDeadline) {
                    break
                }
                delay(50L)
            }
            assertTrue("Python child did not write PID file before cancellation test", pidFile.isFile && pidFile.length() > 0L)
            val childPid = pidFile.readText().trim().toInt()
            assertTrue("Expected positive child PID, got $childPid", childPid > 0)

            val cancelStartMs = SystemClock.elapsedRealtime()
            job.cancel()
            job.join()
            val cancelElapsedMs = SystemClock.elapsedRealtime() - cancelStartMs

            assertTrue(
                "Expected cancellation to terminate child within 2000ms, took ${cancelElapsedMs}ms",
                cancelElapsedMs < 2_000L
            )

            // Confirm no surviving process with childPid remains in /proc (or is zombie/dead)
            delay(150L)
            assertFalse(
                "Child Python process PID $childPid should not still be alive after cancellation",
                isPidAlive(childPid)
            )
        } finally {
            runCatching { pidFile.delete() }
        }
    }

    private fun isPidAlive(pid: Int): Boolean {
        val procStat = File("/proc/$pid/stat")
        if (!procStat.exists()) return false
        return runCatching {
            val content = procStat.readText()
            // Format: pid (comm) state ...; state 'Z' is dead zombie awaiting reap, not running
            val state = content.substringAfterLast(')').trim().firstOrNull()
            state != null && state != 'Z' && state != 'X'
        }.getOrDefault(false)
    }

    private fun buildFakeYtDlpZipImport(version: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("#!/usr/bin/env python3\n".toByteArray(Charsets.UTF_8))
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("yt_dlp/__init__.py"))
            zos.write(
                """
                import time
                from . import version
                __version__ = version.__version__

                class YoutubeDL:
                    def __init__(self, params=None):
                        self.params = params or {}
                    def __enter__(self):
                        return self
                    def __exit__(self, exc_type, exc, tb):
                        return False
                    def extract_info(self, url, download=False):
                        if "slow_cancel_test" in url:
                            time.sleep(30)
                        return {"id": "test123", "title": "Test Video", "url": url, "formats": []}
                    def sanitize_info(self, info):
                        return info
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("yt_dlp/version.py"))
            zos.write("__version__ = '$version'\n".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return out.toByteArray()
    }
}
