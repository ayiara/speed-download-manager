package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale

sealed interface UpdateCheckResult {
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class UpdateAvailable(
        val latestVersion: String,
        val changelog: String,
        val releasePageUrl: String,
        val apkDownloadUrl: String?
    ) : UpdateCheckResult

    data object NotConfigured : UpdateCheckResult
    data class Error(val detail: String? = null) : UpdateCheckResult
}

class UpdateChecker(
    private val okHttpClient: OkHttpClient
) {

    suspend fun checkLatestRelease(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val owner = AppLinks.GITHUB_OWNER.trim()
        val repo = AppLinks.GITHUB_REPO.trim()
        if (owner.isEmpty() || owner == PLACEHOLDER_OWNER || repo.isEmpty()) {
            AppLog.d(TAG, "Update check skipped: GITHUB_OWNER is still placeholder")
            return@withContext UpdateCheckResult.NotConfigured
        }

        val apiUrl = "https://api.github.com/repos/$owner/$repo/releases/latest"
        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "SpeedDownloadManager/${BuildConfig.VERSION_NAME}")
            .get()
            .build()

        val call = okHttpClient.newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    AppLog.w(TAG, "GitHub release check failed with HTTP ${response.code}")
                    return@withContext UpdateCheckResult.Error("HTTP ${response.code}")
                }

                val rawBody = response.body?.string().orEmpty()
                if (rawBody.isBlank()) {
                    return@withContext UpdateCheckResult.Error("Empty response")
                }

                val json = JSONObject(rawBody)
                val tagName = json.optString("tag_name", "").trim()
                if (tagName.isEmpty()) {
                    return@withContext UpdateCheckResult.Error("Missing tag_name")
                }

                val rawHtmlUrl = json.optString("html_url", "").trim()
                val htmlUrl = when {
                    isTrustedGitHubHttpsUrl(rawHtmlUrl) -> rawHtmlUrl
                    else -> {
                        if (rawHtmlUrl.isNotEmpty()) {
                            AppLog.w(TAG, "Ignoring untrusted or non-HTTPS release html_url")
                        }
                        AppLinks.GITHUB_RELEASES_URL
                    }
                }
                val changelog = json.optString("body", "").trim()

                var apkUrl: String? = null
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name", "")
                        val downloadUrl = asset.optString("browser_download_url", "").trim()
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            if (isTrustedGitHubHttpsUrl(downloadUrl)) {
                                apkUrl = downloadUrl
                                break
                            } else if (downloadUrl.isNotEmpty()) {
                                AppLog.w(TAG, "Ignoring untrusted or non-HTTPS APK download URL")
                            }
                        }
                    }
                }

                val currentVersion = BuildConfig.VERSION_NAME
                AppLog.d(TAG, "Release check: current=$currentVersion, remote=$tagName, hasApk=${apkUrl != null}")

                if (isNewerVersion(remoteVersion = tagName, currentVersion = currentVersion)) {
                    UpdateCheckResult.UpdateAvailable(
                        latestVersion = tagName,
                        changelog = changelog,
                        releasePageUrl = htmlUrl,
                        apkDownloadUrl = apkUrl
                    )
                } else {
                    UpdateCheckResult.UpToDate(currentVersion = currentVersion)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            AppLog.w(TAG, "GitHub release check exception", e)
            UpdateCheckResult.Error(e.message)
        } finally {
            cancelHandle.dispose()
        }
    }

    companion object {
        private const val TAG = "SDM_UPDATE"
        private const val PLACEHOLDER_OWNER = "YOUR_USERNAME"

        /**
         * Validates that [rawUrl] is a strict HTTPS URL pointing to a trusted GitHub host
         * (`github.com`, `*.github.com`, or `*.githubusercontent.com`) with no embedded credentials.
         */
        fun isTrustedGitHubHttpsUrl(rawUrl: String?): Boolean {
            val trimmed = rawUrl?.trim() ?: return false
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            val parsed = trimmed.toHttpUrlOrNull() ?: return false
            if (!parsed.isHttps) return false
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
            val host = parsed.host.lowercase(Locale.US)
            return host == "github.com" ||
                host.endsWith(".github.com") ||
                host.endsWith(".githubusercontent.com")
        }

        /**
         * Parses a semantic version string such as "v1.2.3", "1.2.3-beta.1", or "2.0"
         * into a list of integer components for reliable numerical comparison.
         */
        fun parseSemVer(raw: String): List<Int> {
            val cleaned = raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore('-')
                .substringBefore('+')
            if (cleaned.isEmpty()) return listOf(0)
            return cleaned.split('.').map { part ->
                part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            }
        }

        fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
            val remote = parseSemVer(remoteVersion)
            val current = parseSemVer(currentVersion)
            val maxLen = maxOf(remote.size, current.size)
            for (i in 0 until maxLen) {
                val r = remote.getOrElse(i) { 0 }
                val c = current.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }
    }
}
