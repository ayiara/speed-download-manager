package com.sdm.speeddownloadmanager.browser.adblock

import android.content.Context
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.browser.SubscribedFilterSnapshot
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class FilterListUpdateResult(
    val updatedListsCount: Int,
    val failedListsCount: Int,
    val totalBlockedDomains: Int,
    val totalAllowedDomains: Int,
    val errorMessage: String? = null
) {
    val isSuccess: Boolean
        get() = failedListsCount == 0 && updatedListsCount > 0
}

data class FilterListSyncState(
    val isSyncing: Boolean = false,
    val activeBlockedDomains: Int = 0,
    val activeAllowedDomains: Int = 0
)

/**
 * Manages curated updatable domain filter lists (AdGuard DNS Filter & OISD Small)
 * with zero APK bloat:
 * - Downloads filter lists on demand / lazy weekly background sync into `filesDir/adblock_lists/<id>.domains`
 * - Uses streaming [FilterListParser] with 12 MB response safety cap and atomic file replacement
 * - Loads compiled `.domains` files into [AdBlocker]'s lock-free `@Volatile` [SubscribedFilterSnapshot]
 * - Guards concurrent background refreshes with single-flight protection
 */
class AdBlockFilterRepository(
    context: Context,
    private val settingsRepository: SettingsRepository,
    private val clientProvider: () -> OkHttpClient,
    private val listsDir: File = File(context.filesDir, LISTS_DIR_NAME),
    private val catalog: List<AdBlockFilterList> = AdBlockFilterListCatalog.ALL,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    private val storageMutex = Mutex()
    private val syncMutex = Mutex()
    private val backgroundSyncInFlight = AtomicBoolean(false)

    private val _syncState = MutableStateFlow(FilterListSyncState())
    val syncState: StateFlow<FilterListSyncState> = _syncState.asStateFlow()

    /**
     * Loads all currently enabled cached `.domains` files from internal storage and swaps them
     * atomically into [AdBlocker]. Safe to call on startup on [Dispatchers.IO].
     */
    suspend fun loadCachedListsIntoAdBlocker(): SubscribedFilterSnapshot = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val enabledIds = settingsRepository.readCurrentSettings().enabledFilterLists
            compileAndApplyLocked(enabledIds)
        }
    }

    /**
     * Toggles a curated filter list ON or OFF.
     * - Immediately rebuilds and hot-swaps the in-memory [AdBlocker] snapshot from cached files.
     * - If toggled ON and the list has never been downloaded (or cache is missing), schedules a
     *   non-blocking background download on [backgroundScope] (when provided).
     */
    suspend fun setListEnabled(
        listId: String,
        enabled: Boolean,
        backgroundScope: CoroutineScope? = null
    ): SubscribedFilterSnapshot = withContext(Dispatchers.IO) {
        val targetList = catalog.firstOrNull { it.id == listId }
            ?: return@withContext compileAndApplyFromCurrentSettings()

        val (snapshot, needsDownload) = storageMutex.withLock {
            val current = settingsRepository.readCurrentSettings()
            val nextEnabled = if (enabled) {
                current.enabledFilterLists + targetList.id
            } else {
                current.enabledFilterLists - targetList.id
            }
            settingsRepository.setEnabledFilterLists(nextEnabled)
            val compiled = compileAndApplyLocked(nextEnabled)

            val shouldDownload = if (!enabled) {
                false
            } else {
                val meta = current.filterListMetadata[targetList.id]
                (meta == null || meta.lastUpdatedEpochMs == 0L || !cacheFileFor(targetList.id).isFile)
            }
            compiled to shouldDownload
        }

        if (needsDownload && backgroundScope != null) {
            backgroundScope.launch(Dispatchers.IO) {
                runCatching {
                    syncStaleListsIfNeeded(adBlockEnabled = true)
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    AppLog.w(TAG, "Background fetch after enabling ${targetList.id} failed: ${err.message}")
                }
            }
        }

        snapshot
    }

    /**
     * Triggers a single-flight non-blocking background sync when Speed Browser opens with AdBlock
     * enabled and any enabled list has never been downloaded or is older than 7 days.
     */
    fun triggerBackgroundSyncIfNeeded(scope: CoroutineScope, adBlockEnabled: Boolean) {
        if (!adBlockEnabled) return
        if (!backgroundSyncInFlight.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                syncStaleListsIfNeeded(adBlockEnabled = true)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                AppLog.w(TAG, "Silent background filter sync failed: ${t.message}")
            } finally {
                backgroundSyncInFlight.set(false)
            }
        }
    }

    /**
     * Checks enabled lists and downloads only those that have never been fetched (`lastUpdatedEpochMs == 0L`),
     * have a missing cache file, or are older than [REFRESH_INTERVAL_MS] (7 days).
     *
     * Returns `null` if AdBlock is disabled, no enabled list is stale, or another sync is already running.
     * Failures are handled gracefully without throwing or corrupting previously cached lists.
     */
    suspend fun syncStaleListsIfNeeded(adBlockEnabled: Boolean = true): FilterListUpdateResult? =
        withContext(Dispatchers.IO) {
            if (!adBlockEnabled) return@withContext null
            if (!syncMutex.tryLock()) return@withContext null
            try {
                val settings = settingsRepository.readCurrentSettings()
                val now = clock()
                val staleLists = catalog.filter { list ->
                    if (list.id !in settings.enabledFilterLists) return@filter false
                    val meta = settings.filterListMetadata[list.id]
                    val lastUpdated = meta?.lastUpdatedEpochMs ?: 0L
                    lastUpdated == 0L ||
                        !cacheFileFor(list.id).isFile ||
                        (now - lastUpdated) >= REFRESH_INTERVAL_MS
                }
                if (staleLists.isEmpty()) {
                    return@withContext null
                }
                downloadAndApplyListsLocked(staleLists)
            } finally {
                syncMutex.unlock()
            }
        }

    /**
     * Manually downloads all currently enabled filter lists, atomically persists `.domains` files,
     * updates metadata, and immediately hot-swaps [AdBlocker]'s active snapshot in memory.
     */
    suspend fun updateEnabledLists(): FilterListUpdateResult = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val enabledIds = settingsRepository.readCurrentSettings().enabledFilterLists
            val targetLists = catalog.filter { it.id in enabledIds }
            if (targetLists.isEmpty()) {
                val snapshot = storageMutex.withLock { compileAndApplyLocked(enabledIds) }
                return@withLock FilterListUpdateResult(
                    updatedListsCount = 0,
                    failedListsCount = 0,
                    totalBlockedDomains = snapshot.blockedHosts.size,
                    totalAllowedDomains = snapshot.allowedHosts.size
                )
            }
            downloadAndApplyListsLocked(targetLists)
        }
    }

    suspend fun clearCachedLists() = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            runCatching {
                if (listsDir.exists()) {
                    listsDir.listFiles()?.forEach { file ->
                        if (file.name.endsWith(COMPILED_EXT) || file.name.endsWith(TMP_EXT)) {
                            file.delete()
                        }
                    }
                }
            }
            AdBlocker.clearSubscribedSnapshot()
            _syncState.update {
                it.copy(activeBlockedDomains = 0, activeAllowedDomains = 0)
            }
        }
    }

    internal fun cacheFileFor(listId: String): File = File(listsDir, "$listId$COMPILED_EXT")

    private suspend fun compileAndApplyFromCurrentSettings(): SubscribedFilterSnapshot {
        return storageMutex.withLock {
            val enabledIds = settingsRepository.readCurrentSettings().enabledFilterLists
            compileAndApplyLocked(enabledIds)
        }
    }

    private suspend fun downloadAndApplyListsLocked(
        targetLists: List<AdBlockFilterList>
    ): FilterListUpdateResult {
        _syncState.update { it.copy(isSyncing = true) }
        try {
            var updatedCount = 0
            var failedCount = 0
            var firstError: String? = null
            val parsedByListId = LinkedHashMap<String, ParsedDomainFilterList>()

            for (list in targetLists) {
                currentCoroutineContext().ensureActive()
                val fetchResult = runCatching { downloadAndParseList(list.url) }
                val parsed = fetchResult.getOrNull()
                if (parsed != null) {
                    parsedByListId[list.id] = parsed
                    updatedCount++
                } else {
                    val err = fetchResult.exceptionOrNull()
                    if (err is CancellationException) throw err
                    AppLog.w(TAG, "Failed to fetch filter list '${list.name}' (${list.url}): ${err?.message}")
                    if (firstError == null) {
                        firstError = err?.message ?: "Network error"
                    }
                    failedCount++
                }
            }

            val activeSnapshot = storageMutex.withLock {
                val now = clock()
                val current = settingsRepository.readCurrentSettings()
                val updatedMeta = current.filterListMetadata.toMutableMap()

                for ((listId, parsed) in parsedByListId) {
                    writeCompiledFileAtomically(
                        listId = listId,
                        blockedDomains = parsed.blockedDomains,
                        exceptionDomains = parsed.exceptionDomains
                    )
                    updatedMeta[listId] = FilterListMetadata(
                        lastUpdatedEpochMs = now,
                        ruleCount = parsed.blockedDomains.size
                    )
                }

                if (parsedByListId.isNotEmpty()) {
                    settingsRepository.setFilterListMetadata(updatedMeta)
                }

                compileAndApplyLocked(current.enabledFilterLists)
            }

            return FilterListUpdateResult(
                updatedListsCount = updatedCount,
                failedListsCount = failedCount,
                totalBlockedDomains = activeSnapshot.blockedHosts.size,
                totalAllowedDomains = activeSnapshot.allowedHosts.size,
                errorMessage = firstError
            )
        } finally {
            _syncState.update { it.copy(isSyncing = false) }
        }
    }

    private fun compileAndApplyLocked(enabledIds: Set<String>): SubscribedFilterSnapshot {
        val snapshot = readCombinedSnapshotLocked(enabledIds)
        AdBlocker.updateSubscribedSnapshot(snapshot, preNormalized = true)
        _syncState.update {
            it.copy(
                activeBlockedDomains = snapshot.blockedHosts.size,
                activeAllowedDomains = snapshot.allowedHosts.size
            )
        }
        return snapshot
    }

    private fun readCombinedSnapshotLocked(enabledIds: Set<String>): SubscribedFilterSnapshot {
        if (enabledIds.isEmpty()) {
            return SubscribedFilterSnapshot(emptySet(), emptySet())
        }
        val blocked = HashSet<String>()
        val allowed = HashSet<String>()

        for (list in catalog) {
            if (list.id !in enabledIds) continue
            val file = cacheFileFor(list.id)
            if (!file.exists() || !file.isFile) continue
            runCatching {
                BufferedReader(
                    InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8),
                    READ_BUFFER_BYTES
                ).use { reader ->
                    FilterListParser.readCompiledFile(
                        reader = reader,
                        blockedOut = blocked,
                        allowedOut = allowed,
                        maxBlockedDomains = MAX_COMBINED_BLOCKED_DOMAINS,
                        maxExceptionDomains = MAX_COMBINED_EXCEPTION_DOMAINS
                    )
                }
            }.onFailure { err ->
                AppLog.w(TAG, "Failed reading cached filter list ${file.name}: ${err.message}")
            }
        }

        return SubscribedFilterSnapshot(
            blockedHosts = blocked,
            allowedHosts = allowed
        )
    }

    private fun writeCompiledFileAtomically(
        listId: String,
        blockedDomains: Set<String>,
        exceptionDomains: Set<String>
    ) {
        if (!listsDir.exists()) {
            listsDir.mkdirs()
        }
        val target = cacheFileFor(listId)
        val tmp = File(listsDir, "$listId$TMP_EXT")
        try {
            BufferedWriter(
                OutputStreamWriter(FileOutputStream(tmp), StandardCharsets.UTF_8),
                WRITE_BUFFER_BYTES
            ).use { writer ->
                FilterListParser.writeCompiledFile(
                    writer = writer,
                    blockedDomains = blockedDomains,
                    exceptionDomains = exceptionDomains
                )
            }
            if (!tmp.renameTo(target)) {
                if (target.exists() && !target.delete()) {
                    throw IOException("Could not replace existing cache file ${target.name}")
                }
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    private suspend fun downloadAndParseList(url: String): ParsedDomainFilterList {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "text/plain, */*")
            .build()

        val client = clientProvider()
            .newBuilder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

        val call = client.newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}")
                }
                val declaredLength = response.header("Content-Length")?.toLongOrNull()
                if (declaredLength != null && declaredLength > FilterListParser.MAX_RESPONSE_BYTES) {
                    throw IOException("Filter list exceeds 12 MB limit")
                }
                val body = response.body ?: throw IOException("Empty response body")
                body.byteStream().use { rawStream ->
                    val limitedStream = ByteLimitInputStream(
                        delegate = rawStream,
                        maxBytes = FilterListParser.MAX_RESPONSE_BYTES
                    )
                    BufferedReader(
                        InputStreamReader(limitedStream, StandardCharsets.UTF_8),
                        READ_BUFFER_BYTES
                    ).use { reader ->
                        FilterListParser.parse(
                            reader = reader,
                            maxBlockedDomains = FilterListParser.DEFAULT_MAX_BLOCKED_DOMAINS,
                            maxExceptionDomains = FilterListParser.DEFAULT_MAX_EXCEPTION_DOMAINS
                        )
                    }
                }
            }
        } finally {
            cancelHandle.dispose()
        }
    }

    private class ByteLimitInputStream(
        delegate: InputStream,
        private val maxBytes: Long
    ) : FilterInputStream(delegate) {

        private var bytesRead: Long = 0L

        override fun read(): Int {
            val value = super.read()
            if (value != -1) {
                bytesRead++
                checkLimit()
            }
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                bytesRead += count.toLong()
                checkLimit()
            }
            return count
        }

        private fun checkLimit() {
            if (bytesRead > maxBytes) {
                throw IOException("Filter list exceeds 12 MB limit")
            }
        }
    }

    companion object {
        private const val TAG = "SDM_FILTER_REPO"
        const val LISTS_DIR_NAME = "adblock_lists"
        const val COMPILED_EXT = ".domains"
        private const val TMP_EXT = ".domains.tmp"

        const val REFRESH_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L // 7 days
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val READ_TIMEOUT_SECONDS = 30L
        private const val READ_BUFFER_BYTES = 16 * 1024
        private const val WRITE_BUFFER_BYTES = 16 * 1024

        private const val MAX_COMBINED_BLOCKED_DOMAINS =
            FilterListParser.DEFAULT_MAX_BLOCKED_DOMAINS * 2
        private const val MAX_COMBINED_EXCEPTION_DOMAINS =
            FilterListParser.DEFAULT_MAX_EXCEPTION_DOMAINS * 2
    }
}
