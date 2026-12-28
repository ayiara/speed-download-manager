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

    @Test
    fun buildDownloadRequest_andParseFrameLine_handlesProgressAndFinalResponseFrames() {
        val outputFile = File("/data/user/0/com.sdm/cache/temp_downloads/42.sdm.part")
        val cacheDir = File("/data/user/0/com.sdm/cache/ytdlp_cache")
        val quickJs = File("/data/app/com.sdm/lib/arm64/libqjs.so")

        val reqJson = JSONObject(
            YtDlpWorkerProtocol.buildDownloadRequest(
                id = "req-dl-1",
                options = YtDlpDownloadOptions(
                    url = "https://vt.tiktok.com/ZSGHNKEUk/",
                    outputFile = outputFile,
                    formatId = "h264_720p_0",
                    headers = mapOf("Referer" to "https://www.tiktok.com/")
                ),
                cacheDir = cacheDir,
                quickJsExecutable = quickJs
            )
        )

        assertEquals("req-dl-1", reqJson.getString("id"))
        assertEquals("download", reqJson.getString("action"))
        assertEquals("https://vt.tiktok.com/ZSGHNKEUk/", reqJson.getString("url"))
        assertEquals(outputFile.absolutePath, reqJson.getString("output_path"))
        assertEquals("h264_720p_0", reqJson.getString("format_id"))
        assertTrue(reqJson.getBoolean("force_ipv4"))
        assertEquals("https://www.tiktok.com/", reqJson.getJSONObject("headers").getString("Referer"))

        val progressFrame = YtDlpWorkerProtocol.parseFrameLine(
            """{"id":"req-dl-1","type":"progress","downloaded_bytes":524288,"total_bytes":1048576,"speed_bps":262144}"""
        )
        assertTrue(progressFrame is YtDlpWorkerFrame.Progress)
        progressFrame as YtDlpWorkerFrame.Progress
        assertEquals("req-dl-1", progressFrame.id)
        assertEquals(524288L, progressFrame.progress.downloadedBytes)
        assertEquals(1048576L, progressFrame.progress.totalBytes)
        assertEquals(262144L, progressFrame.progress.speedBytesPerSec)

        val responseFrame = YtDlpWorkerProtocol.parseFrameLine(
            """{"id":"req-dl-1","ok":true,"pid":9001,"extract_ms":420,"downloaded_bytes":1048576,"total_bytes":1048576,"file_path":"${outputFile.absolutePath.replace("\\", "\\\\")}","mime_type":"video/mp4","format_id":"h264_720p_0"}"""
        )
        assertTrue(responseFrame is YtDlpWorkerFrame.Response)
        responseFrame as YtDlpWorkerFrame.Response
        assertTrue(responseFrame.response.ok)
        assertEquals(1048576L, responseFrame.response.downloadedBytes)
        assertEquals(1048576L, responseFrame.response.totalBytes)
        assertEquals("video/mp4", responseFrame.response.mimeType)
        assertEquals("h264_720p_0", responseFrame.response.formatId)
    }

    @Test
    fun ytdlpWorkerScript_defaultsTikTokRefererAndStreamsDownloadWithProgressEvents() {
        val workerScript = listOf(
            File("src/main/assets/python/ytdlp_worker.py"),
            File("app/src/main/assets/python/ytdlp_worker.py")
        ).firstOrNull { it.isFile }
        assertNotNull("Expected ytdlp_worker.py asset to exist", workerScript)

        val tempPkgRoot = Files.createTempDirectory("fake_ytdlp_stream_pkg").toFile()
        val outputFile = File(tempPkgRoot, "tiktok_stream.sdm.part")
        try {
            val ytDlpPkg = File(tempPkgRoot, "yt_dlp").apply { mkdirs() }
            File(ytDlpPkg, "__init__.py").writeText(
                """
                import http.cookiejar
                import io

                class version:
                    __version__ = "2026.03.17-test"

                class utils:
                    std_headers = {"User-Agent": "Mozilla/5.0 FakeYtDlpUA/1.0"}

                class _FakeResp:
                    def __init__(self, payload, headers):
                        self._buf = io.BytesIO(payload)
                        self.headers = headers
                        self.status = 200

                    def read(self, n=-1):
                        return self._buf.read(n)

                    def close(self):
                        self._buf.close()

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
                        self.params = opts
                        self.cookiejar = http.cookiejar.CookieJar()

                    def __enter__(self):
                        return self

                    def __exit__(self, exc_type, exc, tb):
                        return False

                    def extract_info(self, url, download=False):
                        self.cookiejar.set_cookie(_make_cookie("tt_chain_token", "live_chain==1", ".tiktok.com"))
                        self.cookiejar.set_cookie(_make_cookie("ttwid", "live_ttwid_2", ".tiktok.com"))
                        return {
                            "id": "740099999",
                            "title": "TikTok Stream Test",
                            "webpage_url": "https://www.tiktok.com/@creator/video/740099999",
                            "original_url": url,
                            "formats": [
                                {
                                    "format_id": "h264_720p_0",
                                    "url": "https://v16-webapp-prime.tiktok.com/video/tos/clip.mp4",
                                    "ext": "mp4",
                                    "vcodec": "h264",
                                    "acodec": None,
                                    "height": 720,
                                    "protocol": "https",
                                    "filesize": 131072,
                                }
                            ],
                        }

                    def sanitize_info(self, info):
                        return info

                    def urlopen(self, req):
                        hdrs = {k.lower(): v for k, v in req.header_items()}
                        assert hdrs.get("referer") == "https://www.tiktok.com/", f"Missing Referer: {hdrs}"
                        assert "tt_chain_token=live_chain==1" in hdrs.get("cookie", ""), f"Missing tt_chain_token: {hdrs}"
                        assert "ttwid=live_ttwid_2" in hdrs.get("cookie", ""), f"Missing ttwid: {hdrs}"
                        assert hdrs.get("user-agent") == "Mozilla/5.0 FakeYtDlpUA/1.0", f"Missing UA: {hdrs}"
                        payload = b"ABCD" * 32768
                        return _FakeResp(
                            payload,
                            {"Content-Length": str(len(payload)), "Content-Type": "video/mp4"},
                        )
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

                val ready = YtDlpWorkerProtocol.parseReadyLine(reader.readLine()!!)
                assertTrue("Fake yt_dlp should load: ${ready.importError}", ready.ytdlpLoaded)

                // 1. Extract must default Referer=https://www.tiktok.com/, UA from std_headers, and verbatim cookies
                val extractReq = JSONObject().apply {
                    put("id", "req-tt-extract")
                    put("action", "extract")
                    put("url", "https://vt.tiktok.com/ZSGHNKEUk/")
                }.toString()
                writer.write(extractReq + "\n")
                writer.flush()

                val extractResp = YtDlpWorkerProtocol.parseResponseLine(reader.readLine()!!)
                assertTrue("Extract should succeed: ${extractResp.error}", extractResp.ok)
                val fmtHeaders = extractResp.data!!
                    .getJSONArray("formats")
                    .getJSONObject(0)
                    .getJSONObject("http_headers")
                assertEquals("https://www.tiktok.com/", fmtHeaders.getString("Referer"))
                assertEquals("Mozilla/5.0 FakeYtDlpUA/1.0", fmtHeaders.getString("User-Agent"))
                val cookie = fmtHeaders.getString("Cookie")
                assertTrue("Must preserve verbatim == padding in tt_chain_token: $cookie", cookie.contains("tt_chain_token=live_chain==1"))
                assertTrue("Must contain ttwid: $cookie", cookie.contains("ttwid=live_ttwid_2"))

                // 2. Warm worker download action streams directly to outputFile and emits progress events
                val downloadReq = JSONObject().apply {
                    put("id", "req-tt-stream")
                    put("action", "download")
                    put("url", "https://vt.tiktok.com/ZSGHNKEUk/")
                    put("output_path", outputFile.absolutePath)
                }.toString()
                writer.write(downloadReq + "\n")
                writer.flush()

                val progressFrames = mutableListOf<YtDlpStreamProgress>()
                var finalResponse: YtDlpWorkerResponse? = null
                while (finalResponse == null) {
                    val line = reader.readLine()
                    assertNotNull("Expected stream response line before EOF", line)
                    when (val frame = YtDlpWorkerProtocol.parseFrameLine(line!!)) {
                        is YtDlpWorkerFrame.Progress -> progressFrames.add(frame.progress)
                        is YtDlpWorkerFrame.Response -> finalResponse = frame.response
                    }
                }

                assertTrue("Stream download must succeed: ${finalResponse.error}", finalResponse.ok)
                assertTrue("Expected at least one progress event", progressFrames.isNotEmpty())
                assertEquals(131072L, progressFrames.last().downloadedBytes)
                assertEquals(131072L, progressFrames.last().totalBytes)
                assertEquals(131072L, finalResponse.downloadedBytes)
                assertEquals("video/mp4", finalResponse.mimeType)
                assertTrue("Output file must exist", outputFile.isFile)
                assertEquals(131072L, outputFile.length())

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

    @Test
    fun ytdlpWorkerScript_pairedVideoOnlyAndMp3_downloadsBothStreamsInSameSession() {
        val workerScript = listOf(
            File("src/main/assets/python/ytdlp_worker.py"),
            File("app/src/main/assets/python/ytdlp_worker.py")
        ).firstOrNull { it.isFile }
        assertNotNull("Expected ytdlp_worker.py asset to exist", workerScript)

        val tempPkgRoot = Files.createTempDirectory("fake_ytdlp_paired_pkg").toFile()
        val videoFile = File(tempPkgRoot, "video.part")
        val audioFile = File(tempPkgRoot, "audio.part")
        try {
            val ytDlpPkg = File(tempPkgRoot, "yt_dlp").apply { mkdirs() }
            File(ytDlpPkg, "__init__.py").writeText(
                """
                import http.cookiejar
                import io

                class version:
                    __version__ = "2026.03.17-test"

                class utils:
                    std_headers = {"User-Agent": "Mozilla/5.0 FakeYtDlpUA/1.0"}

                class _FakeResp:
                    def __init__(self, payload, headers):
                        self._buf = io.BytesIO(payload)
                        self.headers = headers
                        self.status = 200

                    def read(self, n=-1):
                        return self._buf.read(n)

                    def close(self):
                        self._buf.close()

                class YoutubeDL:
                    def __init__(self, opts):
                        self.opts = opts
                        self.params = dict(opts)
                        self.cookiejar = http.cookiejar.CookieJar()

                    def __enter__(self):
                        return self

                    def __exit__(self, exc_type, exc, tb):
                        return False

                    def extract_info(self, url, download=False):
                        return {
                            "id": "tt-paired-1",
                            "title": "Paired TikTok",
                            "webpage_url": "https://www.tiktok.com/@creator/video/7499988877766655599",
                            "formats": [
                                {
                                    "format_id": "h265_1280p",
                                    "url": "https://v16-webapp-prime.tiktok.com/video/tos/1280p.mp4",
                                    "ext": "mp4",
                                    "vcodec": "h265",
                                    "acodec": "none",
                                    "height": 1280,
                                    "filesize": 65536,
                                    "protocol": "https",
                                },
                                {
                                    "format_id": "sound_mp3",
                                    "url": "https://sf16-ies-music.tiktokcdn.com/obj/sound.mp3",
                                    "ext": "mp3",
                                    "vcodec": "none",
                                    "acodec": "mp3",
                                    "filesize": 16384,
                                    "protocol": "https",
                                },
                            ],
                        }

                    def sanitize_info(self, info):
                        return info

                    def urlopen(self, req):
                        req_url = getattr(req, "full_url", None) or getattr(req, "url", "")
                        if "sound.mp3" in req_url:
                            payload = b"A" * 16384
                            return _FakeResp(payload, {"Content-Type": "audio/mpeg", "Content-Length": str(len(payload))})
                        payload = b"V" * 65536
                        return _FakeResp(payload, {"Content-Type": "video/mp4", "Content-Length": str(len(payload))})
                """.trimIndent()
            )

            val pythonCmd = listOf("python3", "python").firstOrNull { candidate ->
                runCatching {
                    val p = ProcessBuilder(candidate, "--version").start()
                    p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
                }.getOrDefault(false)
            }
            assertNotNull("Expected python3 or python on PATH", pythonCmd)

            val pb = ProcessBuilder(pythonCmd!!, workerScript!!.absolutePath)
            pb.environment()["PYTHONPATH"] = tempPkgRoot.absolutePath
            pb.redirectErrorStream(false)
            val proc = pb.start()
            try {
                val writer = proc.outputStream.bufferedWriter(StandardCharsets.UTF_8)
                val reader = proc.inputStream.bufferedReader(StandardCharsets.UTF_8)

                val ready = YtDlpWorkerProtocol.parseReadyLine(reader.readLine()!!)
                assertTrue(ready.ytdlpLoaded)

                val downloadReq = JSONObject().apply {
                    put("id", "req-tt-paired")
                    put("action", "download")
                    put("url", "https://vt.tiktok.com/ZSlLg5DFL/")
                    put("output_path", videoFile.absolutePath)
                    put("format_id", "h265_1280p")
                    put("audio_output_path", audioFile.absolutePath)
                    put("audio_format_id", "sound_mp3")
                }.toString()
                writer.write(downloadReq + "\n")
                writer.flush()

                val progressFrames = mutableListOf<YtDlpStreamProgress>()
                var finalResponse: YtDlpWorkerResponse? = null
                while (finalResponse == null) {
                    val line = reader.readLine()
                    assertNotNull("Expected response before EOF", line)
                    when (val frame = YtDlpWorkerProtocol.parseFrameLine(line!!)) {
                        is YtDlpWorkerFrame.Progress -> progressFrames.add(frame.progress)
                        is YtDlpWorkerFrame.Response -> finalResponse = frame.response
                    }
                }

                assertTrue("Paired worker download must succeed: ${finalResponse.error}", finalResponse.ok)
                assertEquals(65536L + 16384L, finalResponse.downloadedBytes)
                assertEquals(16384L, finalResponse.audioBytes)
                assertEquals(audioFile.absolutePath, finalResponse.audioFilePath)
                assertEquals(65536L, videoFile.length())
                assertEquals(16384L, audioFile.length())
                assertTrue("Expected progress events", progressFrames.isNotEmpty())
                assertEquals(65536L + 16384L, progressFrames.last().downloadedBytes)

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

    @Test
    fun ytdlpWorkerScript_candidateFailureRecoversToNextCandidateWithoutNameError_andAstHasNoUndefinedSymbols() {
        val workerScript = listOf(
            File("src/main/assets/python/ytdlp_worker.py"),
            File("app/src/main/assets/python/ytdlp_worker.py")
        ).firstOrNull { it.isFile }
        assertNotNull("Expected ytdlp_worker.py asset to exist", workerScript)

        val pythonCmd = listOf("python3", "python").firstOrNull { candidate ->
            runCatching {
                val p = ProcessBuilder(candidate, "--version").start()
                p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
        }
        assertNotNull("Expected python3 or python on PATH", pythonCmd)

        // 1. Static AST audit: fail if ANY global/helper symbol referenced anywhere in ytdlp_worker.py
        //    is undefined (guards against regressions like `_host_from_url` NameError at runtime).
        val astAuditScript = """
            import ast, builtins, sys

            path = sys.argv[1]
            with open(path, "r", encoding="utf-8") as fh:
                tree = ast.parse(fh.read(), filename=path)

            module_defs = set(dir(builtins))
            for node in tree.body:
                if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                    module_defs.add(node.name)
                elif isinstance(node, ast.Assign):
                    for target in node.targets:
                        if isinstance(target, ast.Name):
                            module_defs.add(target.id)
                elif isinstance(node, (ast.Import, ast.ImportFrom)):
                    for alias in node.names:
                        module_defs.add(alias.asname or alias.name.split(".")[0])

            errors = []

            def collect_target_names(target, out):
                if isinstance(target, ast.Name):
                    out.add(target.id)
                elif isinstance(target, (ast.Tuple, ast.List)):
                    for elt in target.elts:
                        collect_target_names(elt, out)
                elif isinstance(target, ast.Starred):
                    collect_target_names(target.value, out)

            def collect_args(args_node):
                names = set()
                for a in args_node.posonlyargs + args_node.args + args_node.kwonlyargs:
                    names.add(a.arg)
                if args_node.vararg:
                    names.add(args_node.vararg.arg)
                if args_node.kwarg:
                    names.add(args_node.kwarg.arg)
                return names

            def audit_node(node, env, scope_name):
                if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                    fn_locals = set(env) | collect_args(node.args)
                    for sub in ast.walk(node):
                        if sub is node:
                            continue
                        if isinstance(sub, ast.Name) and isinstance(sub.ctx, ast.Store):
                            fn_locals.add(sub.id)
                        elif isinstance(sub, ast.ExceptHandler) and sub.name:
                            fn_locals.add(sub.name)
                        elif isinstance(sub, (ast.Import, ast.ImportFrom)):
                            for alias in sub.names:
                                fn_locals.add(alias.asname or alias.name.split(".")[0])
                        elif isinstance(sub, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                            fn_locals.add(sub.name)
                        elif isinstance(sub, ast.Lambda):
                            fn_locals |= collect_args(sub.args)
                    for child in ast.iter_child_nodes(node):
                        audit_node(child, fn_locals, node.name)
                    return
                if isinstance(node, ast.Lambda):
                    lam_env = set(env) | collect_args(node.args)
                    audit_node(node.body, lam_env, scope_name)
                    return
                if isinstance(node, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)):
                    comp_env = set(env)
                    for gen in node.generators:
                        audit_node(gen.iter, comp_env, scope_name)
                        collect_target_names(gen.target, comp_env)
                        for if_clause in gen.ifs:
                            audit_node(if_clause, comp_env, scope_name)
                    if isinstance(node, ast.DictComp):
                        audit_node(node.key, comp_env, scope_name)
                        audit_node(node.value, comp_env, scope_name)
                    else:
                        audit_node(node.elt, comp_env, scope_name)
                    return
                if isinstance(node, ast.Name) and isinstance(node.ctx, ast.Load):
                    if node.id not in env:
                        errors.append(f"{scope_name}:{node.lineno}: undefined name '{node.id}'")
                    return
                for child in ast.iter_child_nodes(node):
                    audit_node(child, env, scope_name)

            for top in tree.body:
                audit_node(top, module_defs, "<module>")

            if errors:
                print("\n".join(errors))
                sys.exit(1)
        """.trimIndent()

        val tempAuditFile = Files.createTempFile("ytdlp_worker_ast_audit_", ".py").toFile()
        try {
            tempAuditFile.writeText(astAuditScript, StandardCharsets.UTF_8)
            val astProc = ProcessBuilder(pythonCmd!!, tempAuditFile.absolutePath, workerScript!!.absolutePath)
                .redirectErrorStream(true)
                .start()
            val astOut = astProc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue("AST audit timed out", astProc.waitFor(5, TimeUnit.SECONDS))
            assertEquals("ytdlp_worker.py has undefined symbols:\n$astOut", 0, astProc.exitValue())
        } finally {
            tempAuditFile.delete()
        }

        // 2. Runtime subprocess execution: first TikTok candidate fails with HTTP 403 ->
        //    exercises `except Exception as candidate_exc:` + `_extract_host(media_url)` ->
        //    must cleanly fall over to candidate #2 without raising NameError.
        val tempPkgRoot = Files.createTempDirectory("fake_ytdlp_cand_retry_pkg").toFile()
        val outputFile = File(tempPkgRoot, "tiktok_retry.sdm.part")
        val failAllFile = File(tempPkgRoot, "tiktok_fail_all.sdm.part")
        try {
            val ytDlpPkg = File(tempPkgRoot, "yt_dlp").apply { mkdirs() }
            File(ytDlpPkg, "__init__.py").writeText(
                """
                import http.cookiejar
                import io
                import urllib.error

                class version:
                    __version__ = "2026.03.17-test"

                class utils:
                    std_headers = {"User-Agent": "Mozilla/5.0 FakeYtDlpUA/1.0"}

                class _FakeResp:
                    def __init__(self, payload, headers):
                        self._buf = io.BytesIO(payload)
                        self.headers = headers
                        self.status = 200

                    def read(self, n=-1):
                        return self._buf.read(n)

                    def close(self):
                        self._buf.close()

                class YoutubeDL:
                    def __init__(self, opts):
                        self.opts = opts
                        self.params = dict(opts)
                        self.cookiejar = http.cookiejar.CookieJar()

                    def __enter__(self):
                        return self

                    def __exit__(self, exc_type, exc, tb):
                        return False

                    def extract_info(self, url, download=False):
                        if "fail-all" in url:
                            return {
                                "id": "tt-fail-all",
                                "title": "All 403 TikTok",
                                "webpage_url": "https://www.tiktok.com/@creator/video/2",
                                "formats": [
                                    {
                                        "format_id": "bad_only",
                                        "url": "https://v16-webapp-prime.tiktok.com/video/tos/blocked1.mp4",
                                        "ext": "mp4",
                                        "vcodec": "h264",
                                        "acodec": "aac",
                                        "height": 1080,
                                        "protocol": "https",
                                    }
                                ],
                            }
                        return {
                            "id": "tt-retry-1",
                            "title": "Retry Candidate TikTok",
                            "webpage_url": "https://www.tiktok.com/@creator/video/1",
                            "formats": [
                                {
                                    "format_id": "primary_403",
                                    "url": "https://v16-webapp-prime.tiktok.com/video/tos/blocked1.mp4",
                                    "ext": "mp4",
                                    "vcodec": "h265",
                                    "acodec": "aac",
                                    "height": 1280,
                                    "filesize": 65536,
                                    "protocol": "https",
                                },
                                {
                                    "format_id": "backup_ok",
                                    "url": "https://v16m-default.tiktokcdn-us.com/video/tos/working2.mp4",
                                    "ext": "mp4",
                                    "vcodec": "h264",
                                    "acodec": "aac",
                                    "height": 1024,
                                    "filesize": 32768,
                                    "protocol": "https",
                                },
                            ],
                        }

                    def sanitize_info(self, info):
                        return info

                    def urlopen(self, req):
                        req_url = getattr(req, "full_url", None) or getattr(req, "url", "")
                        if "blocked1.mp4" in req_url:
                            raise urllib.error.HTTPError(req_url, 403, "Forbidden", {}, None)
                        payload = b"M" * 32768
                        return _FakeResp(
                            payload,
                            {"Content-Type": "video/mp4", "Content-Length": str(len(payload))},
                        )
                """.trimIndent()
            )

            val pb = ProcessBuilder(pythonCmd, workerScript.absolutePath)
            pb.environment()["PYTHONPATH"] = tempPkgRoot.absolutePath
            pb.redirectErrorStream(false)
            val proc = pb.start()
            try {
                val writer = proc.outputStream.bufferedWriter(StandardCharsets.UTF_8)
                val reader = proc.inputStream.bufferedReader(StandardCharsets.UTF_8)

                val ready = YtDlpWorkerProtocol.parseReadyLine(reader.readLine()!!)
                assertTrue(ready.ytdlpLoaded)

                // Request A: Candidate 1 returns HTTP 403 -> logs host via _extract_host -> Candidate 2 succeeds
                val reqA = JSONObject().apply {
                    put("id", "req-cand-retry")
                    put("action", "download")
                    put("url", "https://vt.tiktok.com/ZSlLg5DFL/")
                    put("output_path", outputFile.absolutePath)
                }.toString()
                writer.write(reqA + "\n")
                writer.flush()

                var respA: YtDlpWorkerResponse? = null
                while (respA == null) {
                    val line = reader.readLine()
                    assertNotNull(line)
                    val frame = YtDlpWorkerProtocol.parseFrameLine(line!!)
                    if (frame is YtDlpWorkerFrame.Response) respA = frame.response
                }
                assertTrue("Candidate #2 should succeed without NameError: ${respA.error}", respA.ok)
                assertEquals("backup_ok", respA.formatId)
                assertEquals(32768L, respA.downloadedBytes)
                assertEquals(32768L, outputFile.length())

                // Request B: All candidates fail with 403 -> error must be HTTPError 403 (NOT NameError) and stderr includes host
                val reqB = JSONObject().apply {
                    put("id", "req-fail-all")
                    put("action", "download")
                    put("url", "https://vt.tiktok.com/fail-all/")
                    put("output_path", failAllFile.absolutePath)
                }.toString()
                writer.write(reqB + "\n")
                writer.flush()

                var respB: YtDlpWorkerResponse? = null
                while (respB == null) {
                    val line = reader.readLine()
                    assertNotNull(line)
                    val frame = YtDlpWorkerProtocol.parseFrameLine(line!!)
                    if (frame is YtDlpWorkerFrame.Response) respB = frame.response
                }
                assertFalse(respB.ok)
                assertFalse("Must never fail with NameError: ${respB.error}", respB.error.orEmpty().contains("NameError"))
                assertTrue("Expected HTTP 403 error, got: ${respB.error}", respB.error.orEmpty().contains("403"))
                assertTrue(
                    "Expected candidate host in stderr diagnostics: ${respB.stderr}",
                    respB.stderr.orEmpty().contains("v16-webapp-prime.tiktok.com")
                )
                assertFalse("Failed download must clean up output file", failAllFile.exists())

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

    @Test
    fun ytdlpWorkerScript_singleSessionDownload_usesSourcePageUrlFormatIdProgressHooksAndPreservesCookieJar() {
        val workerScript = listOf(
            File("src/main/assets/python/ytdlp_worker.py"),
            File("app/src/main/assets/python/ytdlp_worker.py")
        ).firstOrNull { it.isFile }
        assertNotNull("Expected ytdlp_worker.py asset to exist", workerScript)

        val pythonCmd = listOf("python3", "python").firstOrNull { candidate ->
            runCatching {
                val p = ProcessBuilder(candidate, "--version").start()
                p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
        }
        assertNotNull("Expected python3 or python on PATH", pythonCmd)

        val tempPkgRoot = Files.createTempDirectory("fake_ytdlp_single_session_pkg").toFile()
        val outputFile = File(tempPkgRoot, "tiktok_single.sdm.part")
        val fail403File = File(tempPkgRoot, "tiktok_403.sdm.part")
        val directCdnFile = File(tempPkgRoot, "tiktok_direct_cdn.sdm.part")
        val seedCookieFile = File(tempPkgRoot, "seed_cookies.txt").apply {
            writeText("# Netscape HTTP Cookie File\n.tiktok.com\tTRUE\t/\tTRUE\t1999999999\tttwid\tseeded_val\n")
        }
        val stateRecordFile = File(tempPkgRoot, "recorded_opts.json")
        try {
            val ytDlpPkg = File(tempPkgRoot, "yt_dlp").apply { mkdirs() }
            File(ytDlpPkg, "__init__.py").writeText(
                """
                import http.cookiejar
                import json
                import os
                import urllib.error

                class version:
                    __version__ = "2026.03.17-single"

                class utils:
                    std_headers = {"User-Agent": "Mozilla/5.0 NativeYtDlp/1.0"}

                class YoutubeDL:
                    def __init__(self, opts):
                        self.opts = dict(opts)
                        self.params = dict(opts)
                        self.cookiejar = http.cookiejar.CookieJar()
                        self._hooks = list(opts.get("progress_hooks") or [])

                    def __enter__(self):
                        return self

                    def __exit__(self, exc_type, exc, tb):
                        return False

                    def download(self, urls):
                        target = urls[0]
                        # Simulate TikTok setting tt_chain_token in live ydl.cookiejar during extract_info
                        cookie = http.cookiejar.Cookie(
                            version=0,
                            name="tt_chain_token",
                            value="SUPER_SECRET_CHAIN_VALUE",
                            port=None,
                            port_specified=False,
                            domain=".tiktok.com",
                            domain_specified=True,
                            domain_initial_dot=True,
                            path="/",
                            path_specified=True,
                            secure=True,
                            expires=None,
                            discard=True,
                            comment=None,
                            comment_url=None,
                            rest={},
                        )
                        self.cookiejar.set_cookie(cookie)

                        record_path = os.environ.get("SDM_TEST_RECORD_FILE")
                        if record_path and "fail-403" not in target:
                            with open(record_path, "w", encoding="utf-8") as fh:
                                json.dump({
                                    "urls": urls,
                                    "format": self.opts.get("format"),
                                    "has_http_headers": "http_headers" in self.opts,
                                    "cookiefile": self.opts.get("cookiefile"),
                                    "skip_download": self.opts.get("skip_download"),
                                }, fh)

                        if "fail-403" in target:
                            raise urllib.error.HTTPError(
                                "https://v16-webapp-prime.tiktok.com/video/tos/blocked.mp4",
                                403,
                                "Forbidden",
                                {},
                                None,
                            )

                        out_path = str(self.opts["outtmpl"]).replace("%%", "%")
                        payload = b"T" * 40960
                        info = {
                            "format_id": "h264_540p_0",
                            "ext": "mp4",
                            "vcodec": "h264",
                            "acodec": "aac",
                            "url": "https://v16-webapp-prime.tiktok.com/video/tos/ok.mp4",
                        }
                        for hook in self._hooks:
                            hook({
                                "status": "downloading",
                                "filename": out_path,
                                "downloaded_bytes": 20480,
                                "total_bytes": len(payload),
                                "speed": 250000.0,
                                "info_dict": info,
                            })
                        with open(out_path, "wb") as out_fh:
                            out_fh.write(payload)
                        for hook in self._hooks:
                            hook({
                                "status": "finished",
                                "filename": out_path,
                                "downloaded_bytes": len(payload),
                                "total_bytes": len(payload),
                                "speed": 300000.0,
                                "info_dict": info,
                            })
                        return 0
                """.trimIndent()
            )

            val pb = ProcessBuilder(pythonCmd!!, workerScript!!.absolutePath)
            pb.environment()["PYTHONPATH"] = tempPkgRoot.absolutePath
            pb.environment()["SDM_TEST_RECORD_FILE"] = stateRecordFile.absolutePath
            pb.redirectErrorStream(false)
            val proc = pb.start()
            try {
                val writer = proc.outputStream.bufferedWriter(StandardCharsets.UTF_8)
                val reader = proc.inputStream.bufferedReader(StandardCharsets.UTF_8)

                val ready = YtDlpWorkerProtocol.parseReadyLine(reader.readLine()!!)
                assertTrue(ready.ytdlpLoaded)

                // 1. Single-session download on sourcePageUrl with format_id + seeded cookiefile + caller headers
                val reqOk = JSONObject().apply {
                    put("id", "req-single-ok")
                    put("action", "download")
                    put("url", "https://vt.tiktok.com/ZSlLg5DFL/")
                    put("output_path", outputFile.absolutePath)
                    put("format_id", "h264_540p_0")
                    put("cookie_file", seedCookieFile.absolutePath)
                    put("headers", JSONObject().put("User-Agent", "MismatchedWebViewUA").put("Cookie", "bad=1"))
                }.toString()
                writer.write(reqOk + "\n")
                writer.flush()

                val progressFrames = mutableListOf<YtDlpStreamProgress>()
                var respOk: YtDlpWorkerResponse? = null
                while (respOk == null) {
                    val frame = YtDlpWorkerProtocol.parseFrameLine(reader.readLine()!!)
                    when (frame) {
                        is YtDlpWorkerFrame.Progress -> progressFrames.add(frame.progress)
                        is YtDlpWorkerFrame.Response -> respOk = frame.response
                    }
                }

                assertTrue("Expected single-session download to succeed: ${respOk.error}", respOk.ok)
                assertTrue("Expected JSON progress events from progress_hooks", progressFrames.isNotEmpty())
                assertEquals("h264_540p_0", respOk.formatId)
                assertEquals("sourcePageUrl", respOk.targetMode)
                assertEquals(true, respOk.hasTtChainToken)
                assertEquals(200, respOk.httpStatus)
                assertEquals(40960L, respOk.downloadedBytes)
                assertEquals(40960L, outputFile.length())

                val recorded = JSONObject(stateRecordFile.readText())
                assertEquals("https://vt.tiktok.com/ZSlLg5DFL/", recorded.getJSONArray("urls").getString(0))
                assertTrue(
                    "Format selector must pin chosen format_id first",
                    recorded.getString("format").startsWith("h264_540p_0/")
                )
                assertFalse(
                    "TikTok download must NOT overwrite yt-dlp internal http_headers with caller headers",
                    recorded.getBoolean("has_http_headers")
                )
                assertEquals(seedCookieFile.absolutePath, recorded.getString("cookiefile"))
                assertFalse("Single-session download must set skip_download=False", recorded.getBoolean("skip_download"))

                // 2. Single-session 403 -> structured diagnostic response without leaking raw cookie value
                val req403 = JSONObject().apply {
                    put("id", "req-single-403")
                    put("action", "download")
                    put("url", "https://vt.tiktok.com/fail-403/")
                    put("output_path", fail403File.absolutePath)
                    put("format_id", "h264_540p_0")
                }.toString()
                writer.write(req403 + "\n")
                writer.flush()

                var resp403: YtDlpWorkerResponse? = null
                while (resp403 == null) {
                    val frame = YtDlpWorkerProtocol.parseFrameLine(reader.readLine()!!)
                    if (frame is YtDlpWorkerFrame.Response) resp403 = frame.response
                }
                assertFalse(resp403.ok)
                assertEquals(403, resp403.httpStatus)
                assertEquals("sourcePageUrl", resp403.targetMode)
                assertEquals("v16-webapp-prime.tiktok.com", resp403.failedHost)
                assertEquals(true, resp403.hasTtChainToken)
                assertFalse(
                    "Must never log raw cookie values in diagnostics",
                    resp403.stderr.orEmpty().contains("SUPER_SECRET_CHAIN_VALUE")
                )
                assertFalse("Failed download must clean up output file", fail403File.exists())

                // 3. Direct TikTok CDN URL must be rejected without running fresh session without cookiejar
                val reqDirect = JSONObject().apply {
                    put("id", "req-direct-cdn")
                    put("action", "download")
                    put("url", "https://v16-webapp-prime.tiktok.com/video/tos/stale.mp4")
                    put("output_path", directCdnFile.absolutePath)
                }.toString()
                writer.write(reqDirect + "\n")
                writer.flush()

                var respDirect: YtDlpWorkerResponse? = null
                while (respDirect == null) {
                    val frame = YtDlpWorkerProtocol.parseFrameLine(reader.readLine()!!)
                    if (frame is YtDlpWorkerFrame.Response) respDirect = frame.response
                }
                assertFalse(respDirect.ok)
                assertEquals("directUrl", respDirect.targetMode)
                assertEquals(403, respDirect.httpStatus)
                assertFalse(directCdnFile.exists())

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

    @Test
    fun directFormatDescriptor_roundTripsWithoutRoomSchemaChanges() {
        val encoded = YtDlpDirectFormatDescriptor.encode("h264_540p_0")
        assertEquals("ytdlp-fmt:h264_540p_0", encoded)
        assertEquals("h264_540p_0", YtDlpDirectFormatDescriptor.decode(encoded))
        assertNull(YtDlpDirectFormatDescriptor.decode("https://cdn.example.com/audio.m3u8"))
        assertNull(YtDlpDirectFormatDescriptor.encode("   "))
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
