package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.engine.ExportRouteType
import com.sdm.speeddownloadmanager.engine.FileExporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoOrganizeFolderHelperTest {

    @Test
    fun `resolveCategory maps common file types to Videos Photos Audio Documents Archives Others`() {
        assertEquals(
            AutoOrganizeCategory.VIDEOS,
            AutoOrganizeFolderHelper.resolveCategory("clip.mp4", "video/mp4")
        )
        assertEquals(
            AutoOrganizeCategory.PHOTOS,
            AutoOrganizeFolderHelper.resolveCategory("slide_01.webp", "image/webp")
        )
        assertEquals(
            AutoOrganizeCategory.AUDIO,
            AutoOrganizeFolderHelper.resolveCategory("podcast.m4a", "audio/mp4")
        )
        assertEquals(
            AutoOrganizeCategory.DOCUMENTS,
            AutoOrganizeFolderHelper.resolveCategory("report.pdf", "application/pdf")
        )
        assertEquals(
            AutoOrganizeCategory.ARCHIVES,
            AutoOrganizeFolderHelper.resolveCategory("bundle.7z", "application/x-7z-compressed")
        )
        assertEquals(
            AutoOrganizeCategory.OTHERS,
            AutoOrganizeFolderHelper.resolveCategory("installer.apk", "application/vnd.android.package-archive")
        )
        assertEquals(
            AutoOrganizeCategory.OTHERS,
            AutoOrganizeFolderHelper.resolveCategory("blob.bin", "application/octet-stream")
        )
    }

    @Test
    fun `sanitizeFolderName strips illegal chars and blocks path traversal`() {
        val traversal = AutoOrganizeFolderHelper.sanitizeFolderName("../../etc/passwd")
        assertFalse(traversal.contains(".."))
        assertFalse(traversal.contains("/"))
        assertFalse(traversal.contains("\\"))
        assertEquals("etc passwd", traversal)

        val winIllegal = AutoOrganizeFolderHelper.sanitizeFolderName("My:Playlist*2026?\"<Best>|Mix\\Vol1")
        assertEquals("My Playlist 2026 Best Mix Vol1", winIllegal)
    }

    @Test
    fun `sanitizeFolderName handles reserved names dots and blank fallback`() {
        assertEquals(AutoOrganizeFolderHelper.DEFAULT_GROUP_FOLDER, AutoOrganizeFolderHelper.sanitizeFolderName(null))
        assertEquals(AutoOrganizeFolderHelper.DEFAULT_GROUP_FOLDER, AutoOrganizeFolderHelper.sanitizeFolderName("   "))
        assertEquals(AutoOrganizeFolderHelper.DEFAULT_GROUP_FOLDER, AutoOrganizeFolderHelper.sanitizeFolderName("...///\\\\"))
        assertEquals("_CON", AutoOrganizeFolderHelper.sanitizeFolderName("CON"))
        assertEquals("_nul.txt", AutoOrganizeFolderHelper.sanitizeFolderName("nul.txt"))
        assertEquals("hidden", AutoOrganizeFolderHelper.sanitizeFolderName("...hidden..."))
    }

    @Test
    fun `sanitizeFolderName strips bidi control chars and safely truncates surrogate pairs`() {
        val bidi = AutoOrganizeFolderHelper.sanitizeFolderName("Chill\u202EMix\u200B\u0007Live")
        assertEquals("ChillMixLive", bidi)

        // 49 ASCII chars + 2-char UTF-16 emoji surrogate pair -> cut at 50 must NOT leave dangling high surrogate
        val rawWithBoundaryEmoji = "a".repeat(49) + "\uD83D\uDE80" + "extra"
        val truncated = AutoOrganizeFolderHelper.sanitizeFolderName(rawWithBoundaryEmoji)
        assertTrue(truncated.length <= AutoOrganizeFolderHelper.MAX_FOLDER_NAME_LENGTH)
        assertFalse(Character.isHighSurrogate(truncated.last()))
        assertEquals("a".repeat(49), truncated)
    }

    @Test
    fun `resolveSubfolderSegments supports independent and combined toggles`() {
        assertEquals(
            emptyList<String>(),
            AutoOrganizeFolderHelper.resolveSubfolderSegments(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                organizeByFileType = false,
                organizeByGroup = false,
                groupTitle = "Watch Later"
            )
        )

        assertEquals(
            listOf("Videos"),
            AutoOrganizeFolderHelper.resolveSubfolderSegments(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                organizeByFileType = true,
                organizeByGroup = false,
                groupTitle = "Watch Later"
            )
        )

        assertEquals(
            listOf("Watch Later"),
            AutoOrganizeFolderHelper.resolveSubfolderSegments(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                organizeByFileType = false,
                organizeByGroup = true,
                groupTitle = "Watch Later"
            )
        )

        assertEquals(
            listOf("Videos", "Watch Later"),
            AutoOrganizeFolderHelper.resolveSubfolderSegments(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                organizeByFileType = true,
                organizeByGroup = true,
                groupTitle = "Watch Later"
            )
        )

        assertEquals(
            emptyList<String>(),
            AutoOrganizeFolderHelper.resolveSubfolderSegments(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                organizeByFileType = false,
                organizeByGroup = true,
                groupTitle = null
            )
        )
    }

    @Test
    fun `FileExporter resolveDestinationPlan routes MediaStore and SAF with Auto-Organize`() {
        val mediaStoreCombined = FileExporter.resolveDestinationPlan(
            fileName = "slide_01.jpg",
            mimeType = "image/jpeg",
            autoCategorize = true,
            autoOrganizeByFileType = true,
            autoOrganizeByGroup = true,
            groupTitle = "Tokyo Trip / 2026"
        )
        assertEquals(ExportRouteType.MEDIA_STORE, mediaStoreCombined.routeType)
        assertEquals(
            "Download/SpeedDownloadManager/Photos/Tokyo Trip 2026",
            mediaStoreCombined.mediaStoreRelativePath
        )

        val safCombined = FileExporter.resolveDestinationPlan(
            fileName = "track_01.m4a",
            mimeType = "audio/mp4",
            autoCategorize = false,
            customTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            customFolderLabel = "Music",
            autoOrganizeByFileType = true,
            autoOrganizeByGroup = true,
            groupTitle = "Lo-Fi Playlist"
        )
        assertEquals(ExportRouteType.SAF, safCombined.routeType)
        assertEquals(listOf("Audio", "Lo-Fi Playlist"), safCombined.safSubfolderSegments)
        assertEquals("Audio/Lo-Fi Playlist", safCombined.safSubfolderName)

        val safGroupOnly = FileExporter.resolveDestinationPlan(
            fileName = "video.mp4",
            mimeType = "video/mp4",
            autoCategorize = false,
            customTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMovies",
            customFolderLabel = "Movies",
            autoOrganizeByFileType = false,
            autoOrganizeByGroup = true,
            groupTitle = "../Bad:Name?"
        )
        assertEquals(listOf("Bad Name"), safGroupOnly.safSubfolderSegments)
        assertEquals("Bad Name", safGroupOnly.safSubfolderName)

        // Explicit root override still bypasses Auto-Organize
        val explicitRoot = FileExporter.resolveDestinationPlan(
            fileName = "video.mp4",
            mimeType = "video/mp4",
            autoCategorize = true,
            targetSubdir = FileCategoryMapper.EXPLICIT_ROOT_MARKER,
            autoOrganizeByFileType = true,
            autoOrganizeByGroup = true,
            groupTitle = "My Group"
        )
        assertEquals("Download", explicitRoot.mediaStoreRelativePath)
    }
}
