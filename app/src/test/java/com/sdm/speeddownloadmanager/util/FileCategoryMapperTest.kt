package com.sdm.speeddownloadmanager.util

import org.junit.Assert.assertEquals
import org.junit.Test

class FileCategoryMapperTest {

    @Test
    fun resolveCategory_mapsAllCategoriesCaseInsensitivelyByExtension() {
        assertEquals(FileCategory.VIDEO, FileCategoryMapper.resolveCategory("movie.MP4"))
        assertEquals(FileCategory.VIDEO, FileCategoryMapper.resolveCategory("clip.MkV"))
        assertEquals(FileCategory.AUDIO, FileCategoryMapper.resolveCategory("track.MP3"))
        assertEquals(FileCategory.AUDIO, FileCategoryMapper.resolveCategory("lossless.FLAC"))
        assertEquals(FileCategory.DOCUMENTS, FileCategoryMapper.resolveCategory("report.PDF"))
        assertEquals(FileCategory.DOCUMENTS, FileCategoryMapper.resolveCategory("notes.Docx"))
        assertEquals(FileCategory.ARCHIVES, FileCategoryMapper.resolveCategory("bundle.Zip"))
        assertEquals(FileCategory.ARCHIVES, FileCategoryMapper.resolveCategory("backup.7Z"))
        assertEquals(FileCategory.APKS, FileCategoryMapper.resolveCategory("app-release.APK"))
        assertEquals(FileCategory.APKS, FileCategoryMapper.resolveCategory("package.XAPK"))
        assertEquals(FileCategory.IMAGES, FileCategoryMapper.resolveCategory("photo.JPG"))
        assertEquals(FileCategory.IMAGES, FileCategoryMapper.resolveCategory("banner.WebP"))
        assertEquals(FileCategory.IMAGES, FileCategoryMapper.resolveCategory("icon.PNG"))
    }

    @Test
    fun resolveCategory_handlesMultiDotFilenamesAndQueryStringStripping() {
        assertEquals(FileCategory.ARCHIVES, FileCategoryMapper.resolveCategory("backup.tar.gz"))
        assertEquals(
            FileCategory.ARCHIVES,
            FileCategoryMapper.resolveCategory("ubuntu-26.04.1-desktop-arm64.iso")
        )
        assertEquals(
            FileCategory.APKS,
            FileCategoryMapper.resolveCategory("SpeedDownloadManager.v1.1.0-release.APK")
        )
        assertEquals(
            FileCategory.VIDEO,
            FileCategoryMapper.resolveCategory("clip.mp4?token=abc123&expires=999")
        )
        assertEquals(
            FileCategory.DOCUMENTS,
            FileCategoryMapper.resolveCategory("quarterly.report.2026.PDF?download=1#page=2")
        )
        assertEquals(
            FileCategory.ARCHIVES,
            FileCategoryMapper.resolveCategory("backup.tar.gz?sig=deadbeef")
        )
    }

    @Test
    fun resolveCategory_fallsBackToMimeTypeWhenExtensionMissingOrUnknown() {
        assertEquals(FileCategory.VIDEO, FileCategoryMapper.resolveCategory("download_123", "video/mp4"))
        assertEquals(FileCategory.AUDIO, FileCategoryMapper.resolveCategory("stream.bin", "audio/mpeg"))
        assertEquals(FileCategory.IMAGES, FileCategoryMapper.resolveCategory("avatar", "image/jpeg"))
        assertEquals(
            FileCategory.APKS,
            FileCategoryMapper.resolveCategory("installer_no_ext", "application/vnd.android.package-archive")
        )
        assertEquals(
            FileCategory.DOCUMENTS,
            FileCategoryMapper.resolveCategory("readme", "text/plain; charset=utf-8")
        )
        assertEquals(
            FileCategory.DOCUMENTS,
            FileCategoryMapper.resolveCategory("invoice", "application/pdf")
        )
        assertEquals(
            FileCategory.ARCHIVES,
            FileCategoryMapper.resolveCategory("payload", "application/x-7z-compressed")
        )
    }

    @Test
    fun resolveCategory_mapsUnknownExtensionAndNullOrUnknownMimeToOthers() {
        assertEquals(FileCategory.OTHERS, FileCategoryMapper.resolveCategory("firmware.bin", null))
        assertEquals(
            FileCategory.OTHERS,
            FileCategoryMapper.resolveCategory("mystery.xyz123", "application/octet-stream")
        )
        assertEquals(
            FileCategory.OTHERS,
            FileCategoryMapper.resolveCategory("blob.unknownext", "application/x-custom-binary")
        )
        assertEquals(FileCategory.OTHERS, FileCategoryMapper.resolveCategory(null, null))
        assertEquals(FileCategory.OTHERS, FileCategoryMapper.resolveCategory("", ""))
    }

    @Test
    fun resolveCategoryFromUrl_stripsQueryAndFragmentAndPrioritizesCustomFileName() {
        assertEquals(
            FileCategory.VIDEO,
            FileCategoryMapper.resolveCategoryFromUrl(
                url = "https://cdn.example.com/media/trailer.MKV?sig=xyz#t=10"
            )
        )
        assertEquals(
            FileCategory.DOCUMENTS,
            FileCategoryMapper.resolveCategoryFromUrl(
                url = "https://cdn.example.com/download?id=99",
                customFileName = "Manual.PDF"
            )
        )
        assertEquals(
            FileCategory.ARCHIVES,
            FileCategoryMapper.resolveCategoryFromUrl(
                url = "https://releases.ubuntu.com/26.04/ubuntu-26.04.1-desktop-arm64.iso?mirror=1"
            )
        )
    }

    @Test
    fun resolveRelativePath_enforcesAutoCategorizeAndManualOverridePrecedence() {
        // autoCategorizeEnabled = true -> Download/SpeedDownloadManager/<Category>
        assertEquals(
            "Download/SpeedDownloadManager/Video",
            FileCategoryMapper.resolveRelativePath(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                autoCategorizeEnabled = true
            )
        )
        assertEquals(
            "Download/SpeedDownloadManager/APKs",
            FileCategoryMapper.resolveRelativePath(
                fileName = "app.apk",
                mimeType = null,
                autoCategorizeEnabled = true
            )
        )
        assertEquals(
            "Download/SpeedDownloadManager/Others",
            FileCategoryMapper.resolveRelativePath(
                fileName = "unknown.dat",
                mimeType = null,
                autoCategorizeEnabled = true
            )
        )

        // autoCategorizeEnabled = false -> base Download directory
        assertEquals(
            "Download",
            FileCategoryMapper.resolveRelativePath(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                autoCategorizeEnabled = false
            )
        )

        // Explicit manual folder override ALWAYS wins over autoCategorizeEnabled = true
        assertEquals(
            "Download/Work/Projects",
            FileCategoryMapper.resolveRelativePath(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                autoCategorizeEnabled = true,
                targetSubdir = "Work/Projects"
            )
        )
        // Explicit manual folder override ALWAYS wins over autoCategorizeEnabled = false
        assertEquals(
            "Download/SpeedDownloadManager/Archives",
            FileCategoryMapper.resolveRelativePath(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                autoCategorizeEnabled = false,
                targetSubdir = "SpeedDownloadManager/Archives"
            )
        )
        // Explicit root marker "." forces base Download even when autoCategorizeEnabled = true
        assertEquals(
            "Download",
            FileCategoryMapper.resolveRelativePath(
                fileName = "movie.mp4",
                mimeType = "video/mp4",
                autoCategorizeEnabled = true,
                targetSubdir = FileCategoryMapper.EXPLICIT_ROOT_MARKER
            )
        )

        // Verify ".." path traversal segments and leading Download/ prefix are stripped
        assertEquals(
            "SpeedDownloadManager/Images",
            FileCategoryMapper.sanitizeTargetSubdir("../../SpeedDownloadManager/Images/")
        )
        assertEquals(
            "SpeedDownloadManager/Documents",
            FileCategoryMapper.sanitizeTargetSubdir("Download/SpeedDownloadManager/Documents")
        )
    }

    @Test
    fun folderNamesMatchExactSpecification() {
        assertEquals("Video", FileCategory.VIDEO.folderName)
        assertEquals("Audio", FileCategory.AUDIO.folderName)
        assertEquals("Documents", FileCategory.DOCUMENTS.folderName)
        assertEquals("Archives", FileCategory.ARCHIVES.folderName)
        assertEquals("APKs", FileCategory.APKS.folderName)
        assertEquals("Images", FileCategory.IMAGES.folderName)
        assertEquals("Others", FileCategory.OTHERS.folderName)
    }
}
