package com.sdm.speeddownloadmanager.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun parseSemVer_parsesPrefixesPrereleaseAndNumericComponents() {
        assertEquals(listOf(1, 0, 1), UpdateChecker.parseSemVer("v1.0.1"))
        assertEquals(listOf(1, 0, 0), UpdateChecker.parseSemVer("1.0.0"))
        assertEquals(listOf(1, 10, 0), UpdateChecker.parseSemVer("V1.10.0"))
        assertEquals(listOf(2, 3, 4), UpdateChecker.parseSemVer("v2.3.4-beta.1+build.42"))
        assertEquals(listOf(0), UpdateChecker.parseSemVer("   "))
    }

    @Test
    fun isNewerVersion_comparesSemanticallyNotLexicographically() {
        assertTrue(UpdateChecker.isNewerVersion(remoteVersion = "v1.0.1", currentVersion = "1.0.0"))
        assertTrue(UpdateChecker.isNewerVersion(remoteVersion = "v1.10.0", currentVersion = "v1.2.0"))
        assertTrue(UpdateChecker.isNewerVersion(remoteVersion = "2.0", currentVersion = "1.9.9"))
        assertTrue(UpdateChecker.isNewerVersion(remoteVersion = "1.0.0.1", currentVersion = "1.0.0"))

        assertFalse(UpdateChecker.isNewerVersion(remoteVersion = "v1.0.0", currentVersion = "1.0.0"))
        assertFalse(UpdateChecker.isNewerVersion(remoteVersion = "1.0.0", currentVersion = "v1.0.1"))
        assertFalse(UpdateChecker.isNewerVersion(remoteVersion = "v1.2.0", currentVersion = "v1.10.0"))
    }

    @Test
    fun isTrustedGitHubHttpsUrl_acceptsGitHubHttpsAndRejectsHttpOrForeignHosts() {
        // Trusted GitHub HTTPS URLs
        assertTrue(
            UpdateChecker.isTrustedGitHubHttpsUrl(
                "https://github.com/owner/SpeedDownloadManager/releases/tag/v1.0.1"
            )
        )
        assertTrue(
            UpdateChecker.isTrustedGitHubHttpsUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-123/app-release.apk"
            )
        )
        assertTrue(
            UpdateChecker.isTrustedGitHubHttpsUrl(
                "https://release-assets.githubusercontent.com/download/app.apk"
            )
        )
        assertTrue(
            UpdateChecker.isTrustedGitHubHttpsUrl(
                "https://api.github.com/repos/owner/SpeedDownloadManager/releases/latest"
            )
        )

        // Rejected: HTTP (non-HTTPS)
        assertFalse(
            UpdateChecker.isTrustedGitHubHttpsUrl(
                "http://github.com/owner/SpeedDownloadManager/releases/tag/v1.0.1"
            )
        )
        assertFalse(
            UpdateChecker.isTrustedGitHubHttpsUrl(
                "http://objects.githubusercontent.com/app-release.apk"
            )
        )

        // Rejected: non-GitHub domains & spoofed suffixes
        assertFalse(UpdateChecker.isTrustedGitHubHttpsUrl("https://evil.com/app-release.apk"))
        assertFalse(UpdateChecker.isTrustedGitHubHttpsUrl("https://github.com.evil.com/app.apk"))
        assertFalse(UpdateChecker.isTrustedGitHubHttpsUrl("https://fakegithub.com/app.apk"))
        assertFalse(UpdateChecker.isTrustedGitHubHttpsUrl("https://evilgithubusercontent.com/app.apk"))

        // Rejected: embedded credentials or malformed/empty URLs
        assertFalse(
            UpdateChecker.isTrustedGitHubHttpsUrl(
                "https://user:pass@github.com/owner/repo/releases/latest"
            )
        )
        assertFalse(UpdateChecker.isTrustedGitHubHttpsUrl(null))
        assertFalse(UpdateChecker.isTrustedGitHubHttpsUrl(""))
        assertFalse(UpdateChecker.isTrustedGitHubHttpsUrl("javascript:alert(1)"))
    }
}
