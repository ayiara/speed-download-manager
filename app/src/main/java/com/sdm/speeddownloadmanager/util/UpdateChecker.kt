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
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

sealed interface UpdateCheckResult {
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class UpdateAvailable(
        val latestVersion: String,
        val changelog: String,
        val releasePageUrl: String,
        val apkDownloadUrl: String?,
        val expectedSha256: String? = null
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
                var apkAssetName: String? = null
                var apkSha256: String? = null
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name", "")
                        val downloadUrl = asset.optString("browser_download_url", "").trim()
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            if (isTrustedGitHubHttpsUrl(downloadUrl)) {
                                apkUrl = downloadUrl
                                apkAssetName = name
                                apkSha256 = parseSha256Digest(asset.optString("digest", ""))
                                break
                            } else if (downloadUrl.isNotEmpty()) {
                                AppLog.w(TAG, "Ignoring untrusted or non-HTTPS APK download URL")
                            }
                        }
                    }
                }
                if (apkSha256 == null) {
                    apkSha256 = extractSha256FromReleaseBody(changelog, apkAssetName)
                }

                val currentVersion = BuildConfig.VERSION_NAME
                AppLog.d(TAG, "Release check: current=$currentVersion, remote=$tagName, hasApk=${apkUrl != null}")

                if (isNewerVersion(remoteVersion = tagName, currentVersion = currentVersion)) {
                    UpdateCheckResult.UpdateAvailable(
                        latestVersion = tagName,
                        changelog = changelog,
                        releasePageUrl = htmlUrl,
                        apkDownloadUrl = apkUrl,
                        expectedSha256 = apkSha256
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

    /**
     * Streams a GitHub Releases APK asset directly to [destinationFile] while reporting
     * progress on [onProgress]. Validates the URL is a trusted GitHub HTTPS URL, enforces
     * exact byte length when `Content-Length` is known, and verifies SHA-256 when provided.
     */
    suspend fun downloadUpdateApk(
        apkUrl: String,
        destinationFile: File,
        expectedSha256: String? = null,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        if (!isTrustedGitHubHttpsUrl(apkUrl)) {
            throw IOException("Untrusted update APK URL")
        }
        val normalizedExpectedSha256 = parseSha256Digest(expectedSha256)
        if (!expectedSha256.isNullOrBlank() && normalizedExpectedSha256 == null) {
            throw IOException("Invalid expected SHA-256 digest format")
        }

        destinationFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val partFile = File(destinationFile.parentFile, "${destinationFile.name}.part")
        if (partFile.exists()) partFile.delete()
        if (destinationFile.exists()) destinationFile.delete()

        val request = Request.Builder()
            .url(apkUrl)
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
                    throw IOException("HTTP ${response.code}")
                }
                val body = response.body ?: throw IOException("Empty APK response")
                val totalBytes = body.contentLength()
                var downloadedBytes = 0L
                var lastReportTimeMs = 0L
                val digest = if (normalizedExpectedSha256 != null) {
                    MessageDigest.getInstance("SHA-256")
                } else {
                    null
                }

                onProgress(0L, totalBytes)

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(APK_BUFFER_SIZE)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            digest?.update(buffer, 0, read)
                            downloadedBytes += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportTimeMs >= PROGRESS_REPORT_INTERVAL_MS) {
                                lastReportTimeMs = now
                                onProgress(downloadedBytes, totalBytes)
                            }
                        }
                        output.flush()
                    }
                }

                if (downloadedBytes <= 0L || !partFile.exists() || partFile.length() <= 0L) {
                    throw IOException("Downloaded APK is empty")
                }
                if (totalBytes > 0L && downloadedBytes != totalBytes) {
                    throw IOException(
                        "Incomplete APK download (received $downloadedBytes of $totalBytes bytes)"
                    )
                }
                if (digest != null && normalizedExpectedSha256 != null) {
                    val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualSha256.equals(normalizedExpectedSha256, ignoreCase = true)) {
                        throw IOException("APK SHA-256 checksum mismatch")
                    }
                }

                onProgress(downloadedBytes, if (totalBytes > 0L) totalBytes else downloadedBytes)

                if (!partFile.renameTo(destinationFile)) {
                    partFile.copyTo(destinationFile, overwrite = true)
                    partFile.delete()
                }
                if (!destinationFile.exists() || destinationFile.length() <= 0L) {
                    throw IOException("Failed to finalize APK file")
                }

                destinationFile
            }
        } catch (ce: CancellationException) {
            runCatching { partFile.delete() }
            runCatching { destinationFile.delete() }
            throw ce
        } catch (e: Throwable) {
            runCatching { partFile.delete() }
            runCatching { destinationFile.delete() }
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            cancelHandle.dispose()
        }
    }

    companion object {
        private const val TAG = "SDM_UPDATE"
        private const val PLACEHOLDER_OWNER = "YOUR_USERNAME"
        private const val APK_BUFFER_SIZE = 32 * 1024
        private const val PROGRESS_REPORT_INTERVAL_MS = 100L
        private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val SHA256_INLINE_REGEX = Regex("""(?i)\b([0-9a-f]{64})\b""")

        internal fun parseSha256Digest(raw: String?): String? {
            val cleaned = raw?.trim()
                ?.removePrefix("sha256:")
                ?.removePrefix("SHA256:")
                ?.trim()
                ?: return null
            return cleaned.takeIf { SHA256_HEX_REGEX.matches(it) }?.lowercase(Locale.US)
        }

        /**
         * Extracts a 64-character hex SHA-256 checksum from a raw GitHub Release body
         * (e.g. under a `Verification (SHA-256)` section). Prefers a line mentioning
         * [apkAssetName] when provided, otherwise returns the first valid SHA-256 hash
         * found on a SHA-256/verification-related line.
         */
        fun extractSha256FromReleaseBody(
            body: String?,
            apkAssetName: String? = null
        ): String? {
            if (body.isNullOrBlank()) return null
            val lines = body.replace("\r\n", "\n").replace('\r', '\n').lines()
            val normalizedAsset = apkAssetName?.trim()?.takeIf { it.isNotEmpty() }

            if (normalizedAsset != null) {
                for (line in lines) {
                    if (line.contains(normalizedAsset, ignoreCase = true)) {
                        val match = SHA256_INLINE_REGEX.find(line)
                        if (match != null) {
                            return match.groupValues[1].lowercase(Locale.US)
                        }
                    }
                }
            }

            var inVerificationBlock = false
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("#")) {
                    inVerificationBlock = trimmed.contains("sha", ignoreCase = true) ||
                        trimmed.contains("verification", ignoreCase = true) ||
                        trimmed.contains("checksum", ignoreCase = true)
                    continue
                }
                if (inVerificationBlock ||
                    trimmed.contains("sha256", ignoreCase = true) ||
                    trimmed.contains("sha-256", ignoreCase = true) ||
                    trimmed.contains(".apk", ignoreCase = true)
                ) {
                    val match = SHA256_INLINE_REGEX.find(line)
                    if (match != null) {
                        return match.groupValues[1].lowercase(Locale.US)
                    }
                }
            }
            return null
        }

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
