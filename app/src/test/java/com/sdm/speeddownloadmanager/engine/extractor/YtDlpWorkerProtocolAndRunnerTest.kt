package com.sdm.speeddownloadmanager.engine.extractor

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YtDlpWorkerProtocolAndRunnerTest {

    @Test
    fun buildPingVersionShutdownRequests_produceValidJsonFrames() {
        val ping = JSONObject(YtDlpWorkerProtocol.buildPingRequest("req-1"))
        assertEquals("req-1", ping.getString("id"))
        assertEquals("ping", ping.getString("action"))

        val version = JSONObject(YtDlpWorkerProtocol.buildVersionRequest("req-2"))
        assertEquals("req-2", version.getString("id"))
        assertEquals("version", version.getString("action"))

        val shutdown = JSONObject(YtDlpWorkerProtocol.buildShutdownRequest("req-3"))
        assertEquals("req-3", shutdown.getString("id"))
        assertEquals("shutdown", shutdown.getString("action"))
    }

    @Test
    fun buildExtractRequest_setsCacheDirForceIpv4QuickJsAndYouTubeSubtitleSkips() {
        val cacheDir = File("/data/user/0/com.sdm/cache/ytdlp_cache")
        val quickJs = File("/data/app/com.sdm/lib/arm64/libqjs.so")
        val options = YtDlpExtractor.buildSingleOrPlaylistOptions(
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ&start_radio=1",
            playlistStart = 1,
            playlistEnd = 20,
            headers = mapOf(
                "User-Agent" to "SDM-Test/1.0\r\nInjected: bad",
                "Referer" to "https://www.youtube.com/"
            )
        )

        val payload = JSONObject(
            YtDlpWorkerProtocol.buildExtractRequest(
                id = "req-42",
                options = options,
                cacheDir = cacheDir,
                quickJsExecutable = quickJs
            )
        )

        assertEquals("req-42", payload.getString("id"))
        assertEquals("extract", payload.getString("action"))
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ&start_radio=1",
            payload.getString("url")
        )
        assertTrue(payload.getBoolean("no_playlist"))
        assertFalse(payload.getBoolean("flat_playlist"))
        assertFalse(payload.has("playlist_start"))
        assertFalse(payload.has("playlist_end"))
        assertTrue(payload.getBoolean("force_ipv4"))
        assertEquals(10, payload.getInt("socket_timeout"))
        assertEquals(cacheDir.absolutePath, payload.getString("cache_dir"))
        assertEquals(quickJs.absolutePath, payload.getString("quickjs_path"))
        assertFalse(payload.getBoolean("write_subtitles"))
        assertFalse(payload.getBoolean("all_subtitles"))

        // Headers sanitized against CR/LF injection
        val headersObj = payload.getJSONObject("headers")
        assertEquals("SDM-Test/1.0Injected: bad", headersObj.getString("User-Agent"))
        assertEquals("https://www.youtube.com/", headersObj.getString("Referer"))

        // YouTube extractor_args skips translated_subs
        val extractorArgs = payload.getJSONObject("extractor_args")
        val youtubeArgs = extractorArgs.getJSONObject("youtube")
        val skipArray = youtubeArgs.getJSONArray("skip")
        assertEquals(1, skipArray.length())
        assertEquals("translated_subs", skipArray.getString(0))
    }

    @Test
    fun buildExtractRequest_forExplicitPlaylist_enablesFlatPlaylistAndPagination() {
        val cacheDir = File("/data/user/0/com.sdm/cache/ytdlp_cache")
        val quickJs = File("/data/app/com.sdm/lib/arm64/libqjs.so")
        val options = YtDlpExtractor.buildSingleOrPlaylistOptions(
            url = "https://www.youtube.com/playlist?list=PL123456",
            playlistStart = 21,
            playlistEnd = 40
        )

        val payload = JSONObject(
            YtDlpWorkerProtocol.buildExtractRequest(
                id = "req-43",
                options = options,
                cacheDir = cacheDir,
                quickJsExecutable = quickJs
            )
        )

        assertFalse(payload.getBoolean("no_playlist"))
        assertTrue(payload.getBoolean("flat_playlist"))
        assertEquals(21, payload.getInt("playlist_start"))
        assertEquals(40, payload.getInt("playlist_end"))
        assertTrue(payload.getBoolean("force_ipv4"))
        assertTrue(payload.has("extractor_args"))
    }

    @Test
    fun shouldUseNoPlaylistForLookup_distinguishesSingleVideoVsPlaylistUrls() {
        // Single-video YouTube URLs -> noplaylist = true (avoids RD auto-mix stalls)
        assertTrue(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(
            YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ&start_radio=1"
            )
        )
        assertTrue(
            YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup(
                "https://m.youtube.com/watch?v=abc123&list=PL999"
            )
        )
        assertTrue(
            YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup(
                "https://music.youtube.com/watch?v=xyz789&list=RDAMVMxyz789"
            )
        )
        assertTrue(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://youtu.be/dQw4w9WgXcQ"))
        assertTrue(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://youtu.be/dQw4w9WgXcQ?si=123&list=RDabc"))
        assertTrue(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://www.youtube.com/shorts/shortId123"))
        assertTrue(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://www.youtube.com/live/liveId456"))
        assertTrue(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://www.youtube-nocookie.com/embed/emb789"))

        // Explicit YouTube playlists / channels -> noplaylist = false
        assertFalse(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://www.youtube.com/playlist?list=PL123456"))
        assertFalse(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://m.youtube.com/playlist?list=PL123456"))
        assertFalse(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://music.youtube.com/playlist?list=OLAK5uy"))
        assertFalse(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://www.youtube.com/watch?list=PL123456"))
        assertFalse(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://www.youtube.com/@SomeCreator/videos"))

        // Non-YouTube platforms keep playlist support intact
        assertFalse(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://www.tiktok.com/@user/video/12345"))
        assertFalse(YtDlpWorkerProtocol.shouldUseNoPlaylistForLookup("https://soundcloud.com/artist/sets/album"))
    }

    @Test
    fun parseReadyAndResponseLines_handlesSuccessErrorAndMalformedPayloads() {
        val ready = YtDlpWorkerProtocol.parseReadyLine(
            """{"type":"ready","pid":4242,"ytdlp_loaded":true,"ytdlp_version":"2026.03.17","import_ms":310,"import_error":null}"""
        )
        assertEquals(4242, ready.pid)
        assertTrue(ready.ytdlpLoaded)
        assertEquals("2026.03.17", ready.ytdlpVersion)
        assertEquals(310L, ready.importMs)
        assertNull(ready.importError)

        val okResp = YtDlpWorkerProtocol.parseResponseLine(
            """{"id":"req-5","ok":true,"pid":4242,"extract_ms":612,"data":{"id":"abc","title":"Demo"}}"""
        )
        assertEquals("req-5", okResp.id)
        assertTrue(okResp.ok)
        assertEquals(4242, okResp.pid)
        assertEquals(612L, okResp.extractMs)
        assertNotNull(okResp.data)
        assertEquals("Demo", okResp.data!!.getString("title"))

        val errResp = YtDlpWorkerProtocol.parseResponseLine(
            """{"id":"req-6","ok":false,"pid":4242,"extract_ms":85,"error":"Video unavailable","error_type":"DownloadError","stderr":"ERROR: [youtube] Video unavailable"}"""
        )
        assertFalse(errResp.ok)
        assertEquals("Video unavailable", errResp.error)
        assertEquals("DownloadError", errResp.errorType)
        assertEquals("ERROR: [youtube] Video unavailable", errResp.stderr)

        var threwOnMalformed = false
        try {
            YtDlpWorkerProtocol.parseResponseLine("not-valid-json")
        } catch (_: IOException) {
            threwOnMalformed = true
        }
        assertTrue("Expected IOException on malformed JSON line", threwOnMalformed)
    }

    @Test
    fun buildIsolatedEnvironment_enablesPycachePrefixAndRemovesNoBytecodeFlag() {
        val paths = fakeRuntimePaths()
        val pkgDir = File("/data/user/0/com.sdm/files/ytdlp/pkg")
        val scriptFile = File("/data/user/0/com.sdm/files/ytdlp/yt-dlp")

        val env = YtDlpProcessRunner.buildIsolatedEnvironment(
            paths = paths,
            pkgDir = pkgDir,
            scriptFile = scriptFile
        )

        assertFalse(
            "PYTHONDONTWRITEBYTECODE must be removed to enable .pyc bytecode caching",
            env.containsKey("PYTHONDONTWRITEBYTECODE")
        )
        assertEquals(paths.pycacheDir.absolutePath, env["PYTHONPYCACHEPREFIX"])
        assertEquals(pkgDir.absolutePath, env["SDM_YTDLP_PKG_DIR"])
        assertEquals(scriptFile.absolutePath, env["SDM_YTDLP_SCRIPT"])
        assertTrue(
            "PYTHONPATH should prioritize unpacked pkg dir first",
            env["PYTHONPATH"]!!.startsWith(pkgDir.absolutePath + ":")
        )
    }

    @Test
    fun buildYtDlpCliCommand_usesCacheDirForceIpv4SocketTimeoutAndUnpackedModule() {
        val paths = fakeRuntimePaths()
        val pkgDir = File("/data/user/0/com.sdm/files/ytdlp/pkg")
        val scriptFile = File("/data/user/0/com.sdm/files/ytdlp/yt-dlp")

        val unpackedCmd = YtDlpProcessRunner.buildYtDlpCliCommand(
            paths = paths,
            scriptFile = scriptFile,
            pkgDir = pkgDir,
            ytDlpArgs = listOf("--version")
        )
        assertFalse("Must not pass --no-cache-dir", unpackedCmd.contains("--no-cache-dir"))
        assertTrue(unpackedCmd.contains("--cache-dir"))
        assertEquals(
            paths.cacheDir.absolutePath,
            unpackedCmd[unpackedCmd.indexOf("--cache-dir") + 1]
        )
        assertTrue(unpackedCmd.contains("--force-ipv4"))
        assertTrue(unpackedCmd.contains("--socket-timeout"))
        assertEquals("10", unpackedCmd[unpackedCmd.indexOf("--socket-timeout") + 1])
        assertEquals("-m", unpackedCmd[1])
        assertEquals("yt_dlp", unpackedCmd[2])

        val zipFallbackCmd = YtDlpProcessRunner.buildYtDlpCliCommand(
            paths = paths,
            scriptFile = scriptFile,
            pkgDir = null,
            ytDlpArgs = listOf("--version")
        )
        assertEquals(scriptFile.absolutePath, zipFallbackCmd[1])
    }

    @Test
    fun ytdlpWorkerScript_mergesCookieJarAndFormatCookiesIntoHttpHeadersWithoutOverwritingUserCookies() {
        val workerScript = listOf(
            File("src/main/assets/python/ytdlp_worker.py"),
            File("app/src/main/assets/python/ytdlp_worker.py")
        ).firstOrNull { it.isFile }
        assertNotNull("Expected ytdlp_worker.py asset to exist", workerScript)

        val tempPkgRoot = Files.createTempDirectory("fake_ytdlp_pkg").toFile()
        try {
            val ytDlpPkg = File(tempPkgRoot, "yt_dlp").apply { mkdirs() }
            File(ytDlpPkg, "__init__.py").writeText(
                """
                import http.cookiejar

                class version:
                    __version__ = "2026.03.17-test"

                def _make_cookie(name, value, domain):
                    return http.cookiejar.Cookie(
                        version=0,
                        name=name,
                        value=value,
                        port=None,
                        port_specified=False,
                        domain=domain,
                        domain_specified=True,
                        domain_initial_dot=domain.startswith("."),
                        path="/",
                        path_specified=True,
                        secure=True,
                        expires=None,
                        discard=True,
                        comment=None,
                        comment_url=None,
                        rest={},
                        rfc2109=False,
                    )

                class YoutubeDL:
                    def __init__(self, opts):
                        self.opts = opts
                        self.cookiejar = http.cookiejar.CookieJar()

                    def __enter__(self):
                        return self

                    def __exit__(self, exc_type, exc, tb):
                        return False

                    def extract_info(self, url, download=False):
                        self.cookiejar.set_cookie(_make_cookie("tt_chain_token", "jar_chain_123", ".tiktok.com"))
                        self.cookiejar.set_cookie(_make_cookie("ttwid", "jar_ttwid_456", ".tiktok.com"))
                        self.cookiejar.set_cookie(_make_cookie("msToken", "jar_ms_789", ".tiktokv.com"))
                        self.cookiejar.set_cookie(_make_cookie("user_pref", "jar_should_not_overwrite", ".tiktok.com"))
                        return {
                            "id": "740011223344",
                            "title": "TikTok Cookie Test",
                            "webpage_url": "https://www.tiktok.com/@creator/video/740011223344",
                            "original_url": url,
                            "cookies": "info_cookie=info_val",
                            "http_headers": {
                                "User-Agent": "Mozilla/5.0 TikTokExtractor/1.0",
                                "Referer": "https://www.tiktok.com/",
                                "Accept": "*/*",
                                "Cookie": "top_existing=top_val",
                            },
                            "formats": [
                                {
                                    "format_id": "cdn_diff_host",
                                    "url": "https://v16m-default.tiktokcdn.com/video/tos/v1.mp4",
                                    "ext": "mp4",
                                    "vcodec": "h264",
                                    "protocol": "https",
                                    "cookies": "odin_tt=fmt_odin_999",
                                    "http_headers": {
                                        "User-Agent": "Mozilla/5.0 TikTokExtractor/1.0",
                                        "Referer": "https://www.tiktok.com/",
                                        "Accept": "video/mp4,*/*",
                                    },
                                },
                                {
                                    "format_id": "same_tiktok_domain",
                                    "url": "https://v16-webapp-prime.tiktok.com/video/tos/v2.mp4",
                                    "ext": "mp4",
                                    "vcodec": "h264",
                                    "acodec": "aac",
                                    "protocol": "https",
                                    "http_headers": {
                                        "User-Agent": "Mozilla/5.0 TikTokExtractor/1.0",
                                        "Referer": "https://www.tiktok.com/",
                                        "Cookie": "existing_fmt=keep_fmt",
                                    },
                                },
                                {
                                    "format_id": "missing_format_headers",
                                    "url": "https://v16-webapp-prime.tiktokv.com/video/tos/v3.mp4",
                                    "ext": "mp4",
                                    "vcodec": "h264",
                                    "acodec": None,
                                    "protocol": "https",
                                    "cookies": "third_fmt_cookie=third_789",
                                },
                            ],
                        }

                    def sanitize_info(self, info):
                        return info
                """.trimIndent(),
                StandardCharsets.UTF_8
            )

            val pythonCmd = listOf("python3", "python").firstOrNull { cmd ->
                runCatching {
                    val probe = ProcessBuilder(cmd, "--version")
                        .redirectErrorStream(true)
                        .start()
                    probe.waitFor(5, TimeUnit.SECONDS) && probe.exitValue() == 0
                }.getOrDefault(false)
            }
            assertNotNull("Expected python3 or python on PATH to verify ytdlp_worker.py", pythonCmd)

            val pb = ProcessBuilder(pythonCmd!!, workerScript!!.absolutePath)
            pb.environment()["PYTHONPATH"] = tempPkgRoot.absolutePath
            pb.redirectErrorStream(false)
            val proc = pb.start()
            try {
                val writer = proc.outputStream.bufferedWriter(StandardCharsets.UTF_8)
                val reader = proc.inputStream.bufferedReader(StandardCharsets.UTF_8)

                val readyLine = reader.readLine()
                assertNotNull("Expected ready line from worker", readyLine)
                val ready = YtDlpWorkerProtocol.parseReadyLine(readyLine!!)
                assertTrue("Fake yt_dlp should load: ${ready.importError}", ready.ytdlpLoaded)

                val extractReq = JSONObject().apply {
                    put("id", "req-tiktok-1")
                    put("action", "extract")
                    put("url", "https://vt.tiktok.com/ZSGHNKEUk/")
                    put(
                        "headers",
                        JSONObject().apply {
                            put("Cookie", "user_pref=from_user_browser")
                        }
                    )
                }.toString()
                writer.write(extractReq + "\n")
                writer.flush()

                val respLine = reader.readLine()
                assertNotNull("Expected extract response line", respLine)
                val resp = YtDlpWorkerProtocol.parseResponseLine(respLine!!)
                assertTrue("Extract should succeed: ${resp.error}", resp.ok)

                val data = resp.data!!
                val topHeaders = data.getJSONObject("http_headers")
                val topCookie = topHeaders.getString("Cookie")
                assertTrue("Top cookie must keep user_pref=from_user_browser: $topCookie", topCookie.contains("user_pref=from_user_browser"))
                assertFalse("Top cookie must not overwrite user_pref: $topCookie", topCookie.contains("jar_should_not_overwrite"))
                assertTrue("Top cookie must contain tt_chain_token: $topCookie", topCookie.contains("tt_chain_token=jar_chain_123"))
                assertTrue("Top cookie must contain ttwid: $topCookie", topCookie.contains("ttwid=jar_ttwid_456"))
                assertTrue("Top cookie must contain msToken: $topCookie", topCookie.contains("msToken=jar_ms_789"))
                assertTrue("Top cookie must contain info_cookie: $topCookie", topCookie.contains("info_cookie=info_val"))
                assertTrue("Top cookie must contain existing http_headers.Cookie: $topCookie", topCookie.contains("top_existing=top_val"))
                assertEquals("Mozilla/5.0 TikTokExtractor/1.0", topHeaders.getString("User-Agent"))
                assertEquals("https://www.tiktok.com/", topHeaders.getString("Referer"))

                val formats = data.getJSONArray("formats")
                val cdnFmtHeaders = formats.getJSONObject(0).getJSONObject("http_headers")
                val cdnCookie = cdnFmtHeaders.getString("Cookie")
                assertTrue("CDN format cookie must preserve user_pref: $cdnCookie", cdnCookie.contains("user_pref=from_user_browser"))
                assertFalse("CDN format cookie must not overwrite user_pref: $cdnCookie", cdnCookie.contains("jar_should_not_overwrite"))
                assertTrue("CDN format cookie must include format['cookies']: $cdnCookie", cdnCookie.contains("odin_tt=fmt_odin_999"))
                assertTrue("CDN format cookie must include tt_chain_token via fallback domain match: $cdnCookie", cdnCookie.contains("tt_chain_token=jar_chain_123"))
                assertTrue("CDN format cookie must include ttwid: $cdnCookie", cdnCookie.contains("ttwid=jar_ttwid_456"))
                assertTrue("CDN format cookie must include msToken: $cdnCookie", cdnCookie.contains("msToken=jar_ms_789"))
                assertEquals("Mozilla/5.0 TikTokExtractor/1.0", cdnFmtHeaders.getString("User-Agent"))
                assertEquals("https://www.tiktok.com/", cdnFmtHeaders.getString("Referer"))
                assertEquals("video/mp4,*/*", cdnFmtHeaders.getString("Accept"))

                val sameDomainHeaders = formats.getJSONObject(1).getJSONObject("http_headers")
                val sameCookie = sameDomainHeaders.getString("Cookie")
                assertTrue("Same-domain format must preserve existing_fmt: $sameCookie", sameCookie.contains("existing_fmt=keep_fmt"))
                assertTrue("Same-domain format must preserve user_pref: $sameCookie", sameCookie.contains("user_pref=from_user_browser"))
                assertTrue("Same-domain format must include tt_chain_token: $sameCookie", sameCookie.contains("tt_chain_token=jar_chain_123"))

                val inheritedHeaders = formats.getJSONObject(2).getJSONObject("http_headers")
                val inheritedCookie = inheritedHeaders.getString("Cookie")
                assertEquals("Formats without their own headers must inherit the original User-Agent", "Mozilla/5.0 TikTokExtractor/1.0", inheritedHeaders.getString("User-Agent"))
                assertEquals("Formats without their own headers must inherit the original Referer", "https://www.tiktok.com/", inheritedHeaders.getString("Referer"))
                assertTrue("Inherited format cookie must include format['cookies']: $inheritedCookie", inheritedCookie.contains("third_fmt_cookie=third_789"))
                assertTrue("Inherited format cookie must include tt_chain_token: $inheritedCookie", inheritedCookie.contains("tt_chain_token=jar_chain_123"))
                assertTrue("Inherited format cookie must include top http_headers.Cookie: $inheritedCookie", inheritedCookie.contains("top_existing=top_val"))
                assertTrue("Inherited format cookie must include info cookies: $inheritedCookie", inheritedCookie.contains("info_cookie=info_val"))
                assertTrue("Inherited format cookie must preserve user_pref: $inheritedCookie", inheritedCookie.contains("user_pref=from_user_browser"))

                writer.write(YtDlpWorkerProtocol.buildShutdownRequest("req-stop") + "\n")
                writer.flush()
                proc.waitFor(5, TimeUnit.SECONDS)
            } finally {
                proc.destroyForcibly()
            }
        } finally {
            tempPkgRoot.deleteRecursively()
        }
    }

    private fun fakeRuntimePaths(): RuntimePaths = RuntimePaths(
        pythonExecutable = File("/data/app/lib/arm64/libpython_exec.so"),
        quickJsExecutable = File("/data/app/lib/arm64/libqjs.so"),
        nativeLibraryDir = File("/data/app/lib/arm64"),
        pythonHomeDir = File("/data/user/0/com.sdm/files/python_runtime"),
        stdlibZipFile = File("/data/user/0/com.sdm/files/python_runtime/stdlib.zip"),
        dynloadDir = File("/data/user/0/com.sdm/files/python_runtime/lib/python3.14/lib-dynload"),
        caCertFile = File("/data/user/0/com.sdm/files/python_runtime/cacert.pem"),
        workerScriptFile = File("/data/user/0/com.sdm/files/python_runtime/ytdlp_worker.py"),
        tempDir = File("/data/user/0/com.sdm/cache/ytdlp_tmp"),
        homeDir = File("/data/user/0/com.sdm/files/ytdlp_home"),
        cacheDir = File("/data/user/0/com.sdm/cache/ytdlp_cache"),
        pycacheDir = File("/data/user/0/com.sdm/cache/pycache")
    )
}
