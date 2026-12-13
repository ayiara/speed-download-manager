package com.sdm.speeddownloadmanager.util

/**
 * Centralized project identity, public links, and GitHub Releases configuration.
 * Update GITHUB_OWNER, GITHUB_REPO, and CREATOR_NAME before publishing a public release.
 */
object AppLinks {
    const val GITHUB_OWNER = "ayiara"
    const val GITHUB_REPO = "speed-download-manager"
    const val GITHUB_PROFILE_URL = "https://github.com/$GITHUB_OWNER"
    const val GITHUB_REPO_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO"
    const val GITHUB_ISSUES_URL = "$GITHUB_REPO_URL/issues"
    const val GITHUB_RELEASES_URL = "$GITHUB_REPO_URL/releases"

    const val CREATOR_NAME = "Ayiara"
    const val LICENSE_NAME = "MIT License"
}
