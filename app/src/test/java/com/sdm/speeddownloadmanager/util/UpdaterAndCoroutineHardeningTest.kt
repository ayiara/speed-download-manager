package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class UpdaterAndCoroutineHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun downloadUpdateApk_rejectsTruncatedBodyAndDeletesTempFiles() = runBlocking {
        val partialBytes = ByteArray(1024) { 0x42 }
        val declaredTotal = 4096L
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val truncatedBody = object : ResponseBody() {
                    override fun contentType() = ApkInstaller.APK_MIME_TYPE.toMediaType()
                    override fun contentLength() = declaredTotal
                    override fun source(): BufferedSource = Buffer().write(partialBytes)
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(truncatedBody)
                    .build()
            })
            .build()

        val checker = UpdateChecker(client)
        val destFile = File(tempFolder.root, "truncated.apk")

        var threw = false
        try {
            checker.downloadUpdateApk(
                apkUrl = "https://objects.githubusercontent.com/release/app.apk",
                destinationFile = destFile
            ) { _, _ -> }
        } catch (e: IOException) {
            threw = true
            assertTrue(e.message.orEmpty().contains("Incomplete", ignoreCase = true))
        }

        assertTrue("Expected IOException for truncated APK download", threw)
        assertFalse(destFile.exists())
        assertFalse(File(destFile.parentFile, "${destFile.name}.part").exists())
    }

    @Test
    fun downloadUpdateApk_verifiesSha256DigestWhenProvided() = runBlocking {
        val payload = "synthetic-apk-payload-bytes".toByteArray(Charsets.UTF_8)
        val expectedSha = MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it) }

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val body = object : ResponseBody() {
                    override fun contentType() = ApkInstaller.APK_MIME_TYPE.toMediaType()
                    override fun contentLength() = payload.size.toLong()
                    override fun source(): BufferedSource = Buffer().write(payload)
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            })
            .build()

        val checker = UpdateChecker(client)
        val goodDest = File(tempFolder.root, "good.apk")
        val downloaded = checker.downloadUpdateApk(
            apkUrl = "https://objects.githubusercontent.com/release/app.apk",
            destinationFile = goodDest,
            expectedSha256 = "sha256:$expectedSha"
        ) { _, _ -> }
        assertTrue(downloaded.exists())
        assertEquals(payload.size.toLong(), downloaded.length())

        val badDest = File(tempFolder.root, "bad.apk")
        var mismatchThrew = false
        try {
            checker.downloadUpdateApk(
                apkUrl = "https://objects.githubusercontent.com/release/app.apk",
                destinationFile = badDest,
                expectedSha256 = "0".repeat(64)
            ) { _, _ -> }
        } catch (e: IOException) {
            mismatchThrew = true
            assertTrue(e.message.orEmpty().contains("SHA-256", ignoreCase = true))
        }
        assertTrue("Expected IOException on SHA-256 mismatch", mismatchThrew)
        assertFalse(badDest.exists())
    }

    @Test
    fun apkInstaller_verifyApkSignatureCompatibility_rejectsMismatchedPackageOrCert() {
        val certA = setOf("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
        val certB = setOf("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")

        assertTrue(
            ApkInstaller.verifyApkSignatureCompatibility(
                archivePackageName = "com.sdm.speeddownloadmanager",
                installedPackageName = "com.sdm.speeddownloadmanager",
                archiveSignerDigests = certA,
                installedSignerDigests = certA
            )
        )
        assertFalse(
            ApkInstaller.verifyApkSignatureCompatibility(
                archivePackageName = "com.evil.otherapp",
                installedPackageName = "com.sdm.speeddownloadmanager",
                archiveSignerDigests = certA,
                installedSignerDigests = certA
            )
        )
        assertFalse(
            ApkInstaller.verifyApkSignatureCompatibility(
                archivePackageName = "com.sdm.speeddownloadmanager",
                installedPackageName = "com.sdm.speeddownloadmanager",
                archiveSignerDigests = certB,
                installedSignerDigests = certA
            )
        )
    }

    @Test
    fun runSuspendCatching_rethrowsCancellationAndCatchesOtherErrors() {
        val ioFailure = runSuspendCatching { throw IOException("boom") }
        assertTrue(ioFailure.isFailure)

        var caughtCancellation = false
        try {
            runSuspendCatching { throw CancellationException("cancelled") }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("runSuspendCatching must always rethrow CancellationException", caughtCancellation)
    }

    @Test
    fun writeNetscapeCookieFile_setsSecureFlagForHttpsUrls() {
        val httpsFile = YtDlpExtractor.writeNetscapeCookieFile(
            baseDir = tempFolder.root,
            url = "https://www.tiktok.com/@user/video/123",
            rawCookie = "sessionid=abc123",
            fileName = "cookies_https.txt"
        )
        assertNotNull(httpsFile)
        val httpsLine = httpsFile!!.readLines().first { !it.startsWith("#") && it.isNotBlank() }
        val httpsCols = httpsLine.split('\t')
        assertEquals("TRUE", httpsCols[3])

        val httpFile = YtDlpExtractor.writeNetscapeCookieFile(
            baseDir = tempFolder.root,
            url = "http://www.tiktok.com/@user/video/123",
            rawCookie = "sessionid=abc123",
            fileName = "cookies_http.txt"
        )
        assertNotNull(httpFile)
        val httpLine = httpFile!!.readLines().first { !it.startsWith("#") && it.isNotBlank() }
        val httpCols = httpLine.split('\t')
        assertEquals("FALSE", httpCols[3])
    }
}
