package com.sdm.speeddownloadmanager.engine.extractor

import android.content.Context
import android.os.Build
import android.system.Os
import com.sdm.speeddownloadmanager.BuildConfig
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Resolved paths for the lazily bootstrapped embedded CPython 3.14 + QuickJS-NG runtime.
 *
 * All native executables and shared libraries live strictly inside [nativeLibraryDir]
 * (Android 10–16 W^X compliant, 16 KB ELF aligned). Only pure-Python stdlib zip, CA root
 * certificates, and read-only symlinks into [nativeLibraryDir] are stored in [pythonHomeDir].
 */
data class RuntimePaths(
    val pythonExecutable: File,
    val quickJsExecutable: File,
    val nativeLibraryDir: File,
    val pythonHomeDir: File,
    val stdlibZipFile: File,
    val dynloadDir: File,
    val caCertFile: File,
    val workerScriptFile: File,
    val tempDir: File,
    val homeDir: File,
    val cacheDir: File,
    val pycacheDir: File
) {
    val pythonPath: String
        get() = "${stdlibZipFile.absolutePath}:${dynloadDir.absolutePath}"
}

/**
 * Thrown when the current device does not support the embedded `arm64-v8a` runtime.
 */
class UnsupportedDeviceAbiException(
    val supportedAbis: List<String>
) : UnsupportedOperationException(
    "Embedded media extractor requires an arm64-v8a (64-bit ARM) device. " +
        "Device ABIs: ${supportedAbis.joinToString(", ").ifEmpty { "unknown" }}"
)

/**
 * Strictly lazy bootstrapper for the embedded MIT/PSF-compatible Python 3.14 + QuickJS-NG
 * runtime.
 *
 * Never called during `SpeedDownloadApp.onCreate()` (0 ms startup impact). First invocation
 * copies `stdlib.zip` and `cacert.pem` from APK assets into `filesDir/python_runtime/`,
 * creates W^X-safe `lib-dynload` symlinks targeting `nativeLibraryDir/libpydyn_*.so`, and
 * stamps the directory with the active app version + native library path.
 */
class PythonRuntimeManager(
    context: Context,
    private val supportedAbisProvider: () -> Array<String> = { Build.SUPPORTED_ABIS },
    private val nativeLibDirProvider: () -> File = { File(context.applicationInfo.nativeLibraryDir) },
    private val filesDirProvider: () -> File = { context.filesDir },
    private val cacheDirProvider: () -> File = { context.cacheDir },
    private val appVersionStampProvider: () -> String = {
        "${BuildConfig.VERSION_CODE}:${BuildConfig.VERSION_NAME}:$RUNTIME_SCHEMA_VERSION"
    }
) {

    private val appContext = context.applicationContext
    private val initMutex = Mutex()

    @Volatile
    private var cachedPaths: RuntimePaths? = null

    fun isDeviceAbiSupported(): Boolean =
        isAbiListSupported(supportedAbisProvider())

    /**
     * Ensures the embedded Python + QuickJS-NG runtime is ready on disk and returns
     * its [RuntimePaths]. Safe to call concurrently from multiple coroutines.
     */
    suspend fun ensureRuntimeReady(): Result<RuntimePaths> = withContext(Dispatchers.IO) {
        val fastCached = cachedPaths
        if (fastCached != null && isRuntimeLayoutValid(fastCached)) {
            return@withContext Result.success(fastCached)
        }

        initMutex.withLock {
            val lockedCached = cachedPaths
            if (lockedCached != null && isRuntimeLayoutValid(lockedCached)) {
                return@withLock Result.success(lockedCached)
            }

            runCatching {
                prepareRuntimeLocked()
            }.onSuccess { paths ->
                cachedPaths = paths
            }.onFailure { error ->
                AppLog.w(TAG, "Failed to initialize embedded Python/QuickJS runtime", error)
            }
        }
    }

    /**
     * Clears any in-memory cached paths (useful after reinstall or in tests).
     */
    fun invalidateCache() {
        cachedPaths = null
    }

    private fun prepareRuntimeLocked(): RuntimePaths {
        val abis = supportedAbisProvider()
        if (!isAbiListSupported(abis)) {
            throw UnsupportedDeviceAbiException(abis.toList())
        }

        val nativeLibDir = nativeLibDirProvider()
        val pythonExec = File(nativeLibDir, PYTHON_EXECUTABLE_NAME)
        val quickJsExec = File(nativeLibDir, QUICKJS_EXECUTABLE_NAME)

        if (!pythonExec.isFile) {
            throw IOException(
                "Python runtime executable missing from nativeLibraryDir: ${pythonExec.absolutePath}"
            )
        }
        if (!quickJsExec.isFile) {
            throw IOException(
                "QuickJS-NG executable missing from nativeLibraryDir: ${quickJsExec.absolutePath}"
            )
        }
        if (!pythonExec.canExecute()) {
            throw IOException(
                "Python runtime executable is not executable: ${pythonExec.absolutePath}"
            )
        }
        if (!quickJsExec.canExecute()) {
            throw IOException(
                "QuickJS-NG executable is not executable: ${quickJsExec.absolutePath}"
            )
        }

        val filesRoot = filesDirProvider()
        val cacheRoot = cacheDirProvider()
        val pythonHomeDir = File(filesRoot, PYTHON_RUNTIME_DIR_NAME)
        val stdlibZipFile = File(pythonHomeDir, STDLIB_ZIP_NAME)
        val dynloadDir = File(pythonHomeDir, DYNLOAD_RELATIVE_PATH)
        val caCertFile = File(pythonHomeDir, CACERT_PEM_NAME)
        val workerScriptFile = File(pythonHomeDir, WORKER_SCRIPT_NAME)
        val tempDir = File(cacheRoot, YTDLP_TMP_DIR_NAME)
        val homeDir = File(filesRoot, YTDLP_HOME_DIR_NAME)
        val cacheDir = File(cacheRoot, YTDLP_CACHE_DIR_NAME)
        val pycacheDir = File(cacheRoot, PYCACHE_DIR_NAME)
        val markerFile = File(pythonHomeDir, VERSION_MARKER_NAME)

        ensureDir(pythonHomeDir)
        ensureDir(dynloadDir)
        ensureDir(tempDir)
        ensureDir(homeDir)
        ensureDir(cacheDir)
        ensureDir(pycacheDir)

        val expectedStamp = "${appVersionStampProvider()}|${nativeLibDir.absolutePath}"
        val currentStamp = runCatching {
            if (markerFile.isFile) markerFile.readText(Charsets.UTF_8).trim() else ""
        }.getOrDefault("")

        val needsExtraction = currentStamp != expectedStamp ||
            !stdlibZipFile.isFile ||
            stdlibZipFile.length() == 0L ||
            !caCertFile.isFile ||
            caCertFile.length() == 0L ||
            !workerScriptFile.isFile ||
            workerScriptFile.length() == 0L ||
            (dynloadDir.listFiles().isNullOrEmpty())

        if (needsExtraction) {
            extractAssetAtomically(ASSET_STDLIB_PATH, stdlibZipFile)
            extractAssetAtomically(ASSET_CACERT_PATH, caCertFile)
            extractAssetAtomically(ASSET_WORKER_SCRIPT_PATH, workerScriptFile)
            refreshDynloadSymlinks(nativeLibDir, dynloadDir)
            writeTextAtomically(markerFile, expectedStamp)
        }

        return RuntimePaths(
            pythonExecutable = pythonExec,
            quickJsExecutable = quickJsExec,
            nativeLibraryDir = nativeLibDir,
            pythonHomeDir = pythonHomeDir,
            stdlibZipFile = stdlibZipFile,
            dynloadDir = dynloadDir,
            caCertFile = caCertFile,
            workerScriptFile = workerScriptFile,
            tempDir = tempDir,
            homeDir = homeDir,
            cacheDir = cacheDir,
            pycacheDir = pycacheDir
        )
    }

    private fun isRuntimeLayoutValid(paths: RuntimePaths): Boolean =
        paths.pythonExecutable.isFile &&
            paths.quickJsExecutable.isFile &&
            paths.stdlibZipFile.isFile &&
            paths.stdlibZipFile.length() > 0L &&
            paths.caCertFile.isFile &&
            paths.caCertFile.length() > 0L &&
            paths.workerScriptFile.isFile &&
            paths.workerScriptFile.length() > 0L &&
            paths.dynloadDir.isDirectory &&
            paths.tempDir.isDirectory &&
            paths.homeDir.isDirectory &&
            paths.cacheDir.isDirectory &&
            paths.pycacheDir.isDirectory

    private fun extractAssetAtomically(assetPath: String, destination: File) {
        val parent = destination.parentFile
            ?: throw IOException("Destination has no parent directory: ${destination.absolutePath}")
        ensureDir(parent)

        val tempFile = File(parent, "${destination.name}.tmp.${System.nanoTime()}")
        try {
            appContext.assets.open(assetPath).use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = IO_BUFFER_BYTES)
                    output.flush()
                }
            }
            if (tempFile.length() <= 0L) {
                throw IOException("Extracted asset is empty: $assetPath")
            }
            tempFile.setReadable(true, true)
            if (destination.exists() && !destination.delete()) {
                throw IOException("Failed to replace existing file: ${destination.absolutePath}")
            }
            if (!tempFile.renameTo(destination)) {
                throw IOException(
                    "Failed to atomically move ${tempFile.absolutePath} to ${destination.absolutePath}"
                )
            }
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            throw t
        }
    }

    private fun refreshDynloadSymlinks(nativeLibDir: File, dynloadDir: File) {
        // Remove stale symlinks or files from previous app installs
        dynloadDir.listFiles()?.forEach { existing ->
            runCatching { existing.delete() }
        }

        val dynloadSoFiles = nativeLibDir.listFiles { file ->
            file.isFile &&
                file.name.startsWith(DYNLOAD_LIB_PREFIX) &&
                file.name.endsWith(SHARED_LIB_SUFFIX)
        }.orEmpty()

        for (soFile in dynloadSoFiles) {
            val moduleName = soFile.name
                .removePrefix(DYNLOAD_LIB_PREFIX)
                .removeSuffix(SHARED_LIB_SUFFIX)
            if (moduleName.isBlank()) continue

            val linkFile = File(dynloadDir, "$moduleName$PYTHON_EXT_SUFFIX")
            if (linkFile.exists()) {
                linkFile.delete()
            }
            try {
                Os.symlink(soFile.absolutePath, linkFile.absolutePath)
            } catch (e: Exception) {
                throw IOException(
                    "Failed to symlink Python C-extension $moduleName -> ${soFile.absolutePath}",
                    e
                )
            }
        }
    }

    private fun writeTextAtomically(destination: File, content: String) {
        val parent = destination.parentFile
            ?: throw IOException("No parent directory for ${destination.absolutePath}")
        ensureDir(parent)
        val tempFile = File(parent, "${destination.name}.tmp.${System.nanoTime()}")
        try {
            tempFile.writeText(content, Charsets.UTF_8)
            if (destination.exists() && !destination.delete()) {
                throw IOException("Could not replace marker file: ${destination.absolutePath}")
            }
            if (!tempFile.renameTo(destination)) {
                throw IOException("Could not atomically rename marker file: ${destination.absolutePath}")
            }
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            throw t
        }
    }

    private fun ensureDir(dir: File) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Could not create runtime directory: ${dir.absolutePath}")
        }
    }

    companion object {
        private const val TAG = "SDM_PY_RUNTIME"
        private const val REQUIRED_ABI = "arm64-v8a"
        private const val RUNTIME_SCHEMA_VERSION = "py3.14.11-qjs0.18.0-v2"
        private const val IO_BUFFER_BYTES = 64 * 1024

        const val PYTHON_EXECUTABLE_NAME = "libpython_exec.so"
        const val QUICKJS_EXECUTABLE_NAME = "libqjs.so"
        const val YTDLP_CACHE_DIR_NAME = "ytdlp_cache"
        const val PYCACHE_DIR_NAME = "pycache"
        private const val DYNLOAD_LIB_PREFIX = "libpydyn_"
        private const val SHARED_LIB_SUFFIX = ".so"
        private const val PYTHON_EXT_SUFFIX = ".cpython-314-aarch64-linux-android.so"

        private const val PYTHON_RUNTIME_DIR_NAME = "python_runtime"
        private const val STDLIB_ZIP_NAME = "stdlib.zip"
        private const val CACERT_PEM_NAME = "cacert.pem"
        private const val WORKER_SCRIPT_NAME = "ytdlp_worker.py"
        private const val VERSION_MARKER_NAME = ".runtime_version"
        private const val DYNLOAD_RELATIVE_PATH = "lib/python3.14/lib-dynload"
        private const val YTDLP_TMP_DIR_NAME = "ytdlp_tmp"
        private const val YTDLP_HOME_DIR_NAME = "ytdlp_home"

        private const val ASSET_STDLIB_PATH = "python/stdlib.zip"
        private const val ASSET_CACERT_PATH = "python/cacert.pem"
        private const val ASSET_WORKER_SCRIPT_PATH = "python/ytdlp_worker.py"

        fun isAbiListSupported(abis: Array<String>): Boolean =
            abis.any { it.equals(REQUIRED_ABI, ignoreCase = true) }
    }
}
