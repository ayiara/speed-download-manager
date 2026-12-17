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
