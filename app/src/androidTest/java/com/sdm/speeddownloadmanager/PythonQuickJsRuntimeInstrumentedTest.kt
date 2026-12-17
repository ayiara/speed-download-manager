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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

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
                "ssl_cert_file": os.environ.get("SSL_CERT_FILE", "")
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
            val procStat = File("/proc/$childPid/stat")
            val stillRunning = procStat.exists() && runCatching {
                val content = procStat.readText()
                // Format: pid (comm) state ...; state 'Z' is dead zombie awaiting reap, not running
                val state = content.substringAfterLast(')').trim().firstOrNull()
                state != null && state != 'Z' && state != 'X'
            }.getOrDefault(false)
            assertTrue(
                "Child Python process PID $childPid should not still be alive after cancellation",
                !stillRunning
            )
        } finally {
            runCatching { pidFile.delete() }
        }
    }
}
