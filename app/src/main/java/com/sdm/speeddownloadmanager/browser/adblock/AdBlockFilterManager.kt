package com.sdm.speeddownloadmanager.browser.adblock

import android.content.Context
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import com.sdm.speeddownloadmanager.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

sealed interface SubscriptionOperationResult {
    data class Success(val subscription: AdBlockSubscription) : SubscriptionOperationResult
    data class Failure(val reason: String) : SubscriptionOperationResult
}

data class RefreshAllResult(
    val updatedCount: Int,
    val failedCount: Int,
    val totalRuleCount: Int
)

/**
 * Coordinates custom AdBlock filter subscriptions (cached under `filesDir/adblock_lists/`),
 * manual custom rules, and per-site whitelist synchronization into [AdBlocker].
 */
class AdBlockFilterManager(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val clientProvider: () -> OkHttpClient,
    private val listsDir: File = File(context.filesDir, LISTS_DIR_NAME)
) {

    private val mutex = Mutex()

    suspend fun reloadFromStorage(): ParsedFilterRules = withContext(Dispatchers.IO) {
        mutex.withLock {
            val settings = settingsRepository.readCurrentSettings()
            AdBlocker.updateWhitelistedDomains(settings.adBlockerWhitelistedDomains)
            compileAndApplyLocked(
                subscriptions = settings.adBlockerSubscriptions,
                manualRules = settings.adBlockerManualRules
            )
        }
    }

    suspend fun addSubscription(
        name: String,
        url: String
    ): SubscriptionOperationResult = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (!AdBlockSubscriptionCodec.isValidSubscriptionUrl(cleanUrl)) {
            return@withContext SubscriptionOperationResult.Failure("Invalid filter list URL")
        }

        val cleanName = name.trim().ifEmpty {
            AdBlocker.extractHost(cleanUrl) ?: cleanUrl
        }

        val existing = settingsRepository.readCurrentSettings().adBlockerSubscriptions
        if (existing.any { it.url.equals(cleanUrl, ignoreCase = true) }) {
            return@withContext SubscriptionOperationResult.Failure("Filter list URL already added")
        }

        val id = "sub_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val downloadResult = runCatching { downloadFilterText(cleanUrl) }
        val rawContent = downloadResult.getOrElse { error ->
            if (error is CancellationException) throw error
            return@withContext SubscriptionOperationResult.Failure(
                error.message ?: "Failed to download filter list"
            )
        }

        val parsed = AdBlockRuleParser.parse(rawContent)
        val newSub = AdBlockSubscription(
            id = id,
            name = cleanName,
            url = cleanUrl,
            enabled = true,
            ruleCount = parsed.totalRuleCount,
            lastUpdatedEpochMs = System.currentTimeMillis()
        )

        mutex.withLock {
            writeCachedList(id, rawContent)
            val current = settingsRepository.readCurrentSettings()
            val updatedList = current.adBlockerSubscriptions + newSub
            settingsRepository.setAdBlockerSubscriptions(updatedList)
            compileAndApplyLocked(updatedList, current.adBlockerManualRules)
        }

        SubscriptionOperationResult.Success(newSub)
    }

    suspend fun setSubscriptionEnabled(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = settingsRepository.readCurrentSettings()
            val updated = current.adBlockerSubscriptions.map { sub ->
                if (sub.id == id) sub.copy(enabled = enabled) else sub
            }
            settingsRepository.setAdBlockerSubscriptions(updated)
            compileAndApplyLocked(updated, current.adBlockerManualRules)
        }
    }

    suspend fun deleteSubscription(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = settingsRepository.readCurrentSettings()
            val updated = current.adBlockerSubscriptions.filterNot { it.id == id }
            settingsRepository.setAdBlockerSubscriptions(updated)
            runCatching { cacheFileFor(id).delete() }
            compileAndApplyLocked(updated, current.adBlockerManualRules)
        }
    }

    suspend fun refreshSubscription(id: String): SubscriptionOperationResult = withContext(Dispatchers.IO) {
        val target = settingsRepository.readCurrentSettings().adBlockerSubscriptions.firstOrNull { it.id == id }
            ?: return@withContext SubscriptionOperationResult.Failure("Filter list not found")

        val downloadResult = runCatching { downloadFilterText(target.url) }
        val rawContent = downloadResult.getOrElse { error ->
            if (error is CancellationException) throw error
            return@withContext SubscriptionOperationResult.Failure(
                error.message ?: "Failed to update filter list"
            )
        }

        val parsed = AdBlockRuleParser.parse(rawContent)
        val updatedSub = target.copy(
            ruleCount = parsed.totalRuleCount,
            lastUpdatedEpochMs = System.currentTimeMillis()
        )

        mutex.withLock {
            writeCachedList(target.id, rawContent)
            val current = settingsRepository.readCurrentSettings()
            val updatedList = current.adBlockerSubscriptions.map { sub ->
                if (sub.id == target.id) updatedSub else sub
            }
            settingsRepository.setAdBlockerSubscriptions(updatedList)
            compileAndApplyLocked(updatedList, current.adBlockerManualRules)
        }

        SubscriptionOperationResult.Success(updatedSub)
    }

    suspend fun refreshAllSubscriptions(): RefreshAllResult = withContext(Dispatchers.IO) {
        val subs = settingsRepository.readCurrentSettings().adBlockerSubscriptions
        if (subs.isEmpty()) {
            return@withContext RefreshAllResult(updatedCount = 0, failedCount = 0, totalRuleCount = 0)
        }

        var updatedCount = 0
        var failedCount = 0
        val refreshedById = HashMap<String, Pair<AdBlockSubscription, String>>()

        for (sub in subs) {
            currentCoroutineContext().ensureActive()
            val downloaded = runCatching { downloadFilterText(sub.url) }
            val text = downloaded.getOrNull()
            if (text != null) {
                val parsed = AdBlockRuleParser.parse(text)
                refreshedById[sub.id] = sub.copy(
                    ruleCount = parsed.totalRuleCount,
                    lastUpdatedEpochMs = System.currentTimeMillis()
                ) to text
                updatedCount++
            } else {
                val err = downloaded.exceptionOrNull()
                if (err is CancellationException) throw err
                AppLog.w(TAG, "Failed to refresh filter list '${sub.name}' (${sub.url})", err)
                failedCount++
            }
        }

        val compiled = mutex.withLock {
            for ((id, pair) in refreshedById) {
                writeCachedList(id, pair.second)
            }
            val current = settingsRepository.readCurrentSettings()
            val updatedList = current.adBlockerSubscriptions.map { sub ->
                refreshedById[sub.id]?.first ?: sub
            }
            settingsRepository.setAdBlockerSubscriptions(updatedList)
            compileAndApplyLocked(updatedList, current.adBlockerManualRules)
        }

        RefreshAllResult(
            updatedCount = updatedCount,
            failedCount = failedCount,
            totalRuleCount = compiled.totalRuleCount
        )
    }

    suspend fun addManualRule(rawInput: String): String? = withContext(Dispatchers.IO) {
        val normalized = AdBlockRuleParser.normalizeManualRule(rawInput) ?: return@withContext null
        mutex.withLock {
            val current = settingsRepository.readCurrentSettings()
            val updated = (current.adBlockerManualRules + normalized).distinct()
            settingsRepository.setAdBlockerManualRules(updated)
            compileAndApplyLocked(current.adBlockerSubscriptions, updated)
        }
        normalized
    }

    suspend fun removeManualRule(rule: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = settingsRepository.readCurrentSettings()
            val updated = current.adBlockerManualRules.filterNot { it == rule }
            settingsRepository.setAdBlockerManualRules(updated)
            compileAndApplyLocked(current.adBlockerSubscriptions, updated)
        }
    }

    suspend fun clearCachedLists() = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                if (listsDir.exists()) {
                    listsDir.listFiles()?.forEach { file ->
                        if (file.name.endsWith(".txt") || file.name.endsWith(".txt.tmp")) {
                            file.delete()
                        }
                    }
                }
            }
            AdBlocker.clearCustomFilterRules()
        }
    }

    internal fun compileRules(
        subscriptions: List<AdBlockSubscription>,
        manualRules: List<String>
    ): ParsedFilterRules {
        val blocked = LinkedHashSet<String>()
        val allowed = LinkedHashSet<String>()

        for (sub in subscriptions) {
            if (!sub.enabled) continue
            val file = cacheFileFor(sub.id)
            if (!file.exists() || !file.isFile) continue
            val text = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() ?: continue
            val parsed = AdBlockRuleParser.parse(text)
            blocked.addAll(parsed.blockedDomains)
            allowed.addAll(parsed.exceptionDomains)
        }

        val parsedManual = AdBlockRuleParser.parseLines(manualRules, allowBareDomains = true)
        blocked.addAll(parsedManual.blockedDomains)
        allowed.addAll(parsedManual.exceptionDomains)

        return ParsedFilterRules(
            blockedDomains = blocked,
            exceptionDomains = allowed
        )
    }

    private fun compileAndApplyLocked(
        subscriptions: List<AdBlockSubscription>,
        manualRules: List<String>
    ): ParsedFilterRules {
        val compiled = compileRules(subscriptions, manualRules)
        AdBlocker.updateCustomFilterRules(
            blockedDomains = compiled.blockedDomains,
            exceptionDomains = compiled.exceptionDomains
        )
        return compiled
    }

    private fun cacheFileFor(id: String): File = File(listsDir, "$id.txt")

    private fun writeCachedList(id: String, content: String) {
        if (!listsDir.exists()) {
            listsDir.mkdirs()
        }
        val target = cacheFileFor(id)
        val tmp = File(listsDir, "$id.txt.tmp")
        tmp.writeText(content, StandardCharsets.UTF_8)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private suspend fun downloadFilterText(url: String): String {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "text/plain, */*")
            .build()

        val call = clientProvider().newCall(request)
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
                if (declaredLength != null && declaredLength > MAX_FILTER_LIST_BYTES) {
                    throw IOException("Filter list exceeds maximum size limit (5 MB)")
                }
                val body = response.body ?: throw IOException("Empty filter list response")
                body.byteStream().use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > MAX_FILTER_LIST_BYTES) {
                            throw IOException("Filter list exceeds maximum size limit (5 MB)")
                        }
                        output.write(buffer, 0, read)
                    }
                    output.toString(StandardCharsets.UTF_8.name())
                }
            }
        } finally {
            cancelHandle.dispose()
        }
    }

    companion object {
        private const val TAG = "SDM_ADBLOCK_LISTS"
        const val LISTS_DIR_NAME = "adblock_lists"
        const val MAX_FILTER_LIST_BYTES = 5L * 1024L * 1024L // 5 MB safety cap
    }
}
