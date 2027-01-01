package com.sdm.speeddownloadmanager.util

import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.ui.settings.OPEN_SOURCE_LIBRARIES
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OpenSourceLicensesAndAutoUpdateTest {

    @Test
    fun openSourceLicenses_includesYtDlpCpythonQuickJsOpenSslSqliteAndRuntimeDeps() {
        val byName = OPEN_SOURCE_LIBRARIES.associateBy { it.name }

        val ytDlp = byName["yt-dlp"]
        assertTrue("yt-dlp must be listed in About open-source licenses", ytDlp != null)
        assertEquals("yt-dlp contributors", ytDlp!!.author)
        assertEquals(R.string.license_unlicense, ytDlp.licenseRes)

        val cpython = OPEN_SOURCE_LIBRARIES.firstOrNull { it.name.contains("CPython", ignoreCase = true) }
        assertTrue("CPython runtime must be listed in About open-source licenses", cpython != null)
        assertEquals("Python Software Foundation", cpython!!.author)
        assertEquals(R.string.license_psf_2, cpython.licenseRes)

        val quickJs = OPEN_SOURCE_LIBRARIES.firstOrNull { it.name.contains("QuickJS", ignoreCase = true) }
        assertTrue("QuickJS-NG must be listed in About open-source licenses", quickJs != null)
        assertEquals(R.string.license_mit, quickJs!!.licenseRes)

        val openSsl = OPEN_SOURCE_LIBRARIES.firstOrNull { it.name.contains("OpenSSL", ignoreCase = true) }
        assertTrue("OpenSSL must be listed in About open-source licenses", openSsl != null)
        assertEquals(R.string.license_apache_2, openSsl!!.licenseRes)

        val sqlite = OPEN_SOURCE_LIBRARIES.firstOrNull { it.name.contains("SQLite", ignoreCase = true) }
        assertTrue("SQLite must be listed in About open-source licenses", sqlite != null)
        assertEquals(R.string.license_public_domain, sqlite!!.licenseRes)

        val requiredRuntimeFragments = listOf(
            "Kotlin",
            "Jetpack Compose",
            "AndroidX Core",
            "AndroidX Room",
            "AndroidX DataStore",
            "AndroidX WorkManager",
            "AndroidX WebKit",
            "Media3",
            "OkHttp",
            "Speed Download Manager"
        )
        for (fragment in requiredRuntimeFragments) {
            assertTrue(
                "Missing runtime dependency in OPEN_SOURCE_LIBRARIES: $fragment",
                OPEN_SOURCE_LIBRARIES.any { it.name.contains(fragment, ignoreCase = true) }
            )
        }
    }

    @Test
    fun thirdPartyLicensesMarkdown_matchesAboutScreenOpenSourceLibraries() {
        val candidates = listOf(
            File("THIRD_PARTY_LICENSES.md"),
            File("../THIRD_PARTY_LICENSES.md")
        )
        val docFile = candidates.firstOrNull { it.exists() }
        assertTrue("THIRD_PARTY_LICENSES.md must exist at repository root", docFile != null)
        val content = docFile!!.readText()

        for (lib in OPEN_SOURCE_LIBRARIES) {
            assertTrue(
                "THIRD_PARTY_LICENSES.md must list '${lib.name}'",
                content.contains(lib.name)
            )
            assertTrue(
                "THIRD_PARTY_LICENSES.md must credit '${lib.author}'",
                content.contains(lib.author)
            )
        }
        assertTrue(content.contains("The Unlicense"))
        assertTrue(content.contains("PSF License 2.0"))
        assertTrue(content.contains("Apache License 2.0"))
        assertTrue(content.contains("MIT License"))
    }

    @Test
    fun autoUpdatePolicy_enforcesCooldownAndToggleGating() {
        val cooldown = AutoUpdatePolicy.FOREGROUND_COOLDOWN_MS
        val t0 = 1_700_000_000_000L

        assertFalse(
            "Disabled toggle must never run passive checks",
            AutoUpdatePolicy.shouldRunPassiveCheck(
                notifyUpdates = false,
                lastAutoUpdateCheckMs = 0L,
                nowMs = t0
            )
        )
        assertTrue(
            "First check (lastAutoUpdateCheckMs == 0) must run when enabled",
            AutoUpdatePolicy.shouldRunPassiveCheck(
                notifyUpdates = true,
                lastAutoUpdateCheckMs = 0L,
                nowMs = t0
            )
        )
        assertFalse(
            "Check within cooldown window must be skipped",
            AutoUpdatePolicy.shouldRunPassiveCheck(
                notifyUpdates = true,
                lastAutoUpdateCheckMs = t0,
                nowMs = t0 + cooldown - 1L
            )
        )
        assertTrue(
            "Check at exact cooldown boundary must run",
            AutoUpdatePolicy.shouldRunPassiveCheck(
                notifyUpdates = true,
                lastAutoUpdateCheckMs = t0,
                nowMs = t0 + cooldown
            )
        )
        assertTrue(
            "Clock moving backwards should safely re-allow check instead of locking forever",
            AutoUpdatePolicy.shouldRunPassiveCheck(
                notifyUpdates = true,
                lastAutoUpdateCheckMs = t0,
                nowMs = t0 - 60_000L
            )
        )
    }

    @Test
    fun autoUpdatePolicy_deduplicatesLastNotifiedVersionRegardlessOfPrefix() {
        assertTrue(
            AutoUpdatePolicy.shouldNotifyVersion(
                remoteVersion = "v1.3.3",
                currentVersion = "1.3.2",
                lastNotifiedVersion = null
            )
        )
        assertFalse(
            "Already notified version (with or without v prefix) must not re-notify",
            AutoUpdatePolicy.shouldNotifyVersion(
                remoteVersion = "v1.3.3",
                currentVersion = "1.3.2",
                lastNotifiedVersion = "1.3.3"
            )
        )
        assertFalse(
            "Same or older version must not notify",
            AutoUpdatePolicy.shouldNotifyVersion(
                remoteVersion = "v1.3.2",
                currentVersion = "1.3.2",
                lastNotifiedVersion = null
            )
        )
        assertTrue(
            "A newer version after a previously notified one must notify again",
            AutoUpdatePolicy.shouldNotifyVersion(
                remoteVersion = "v1.4.0",
                currentVersion = "1.3.2",
                lastNotifiedVersion = "v1.3.3"
            )
        )
    }

    @Test
    fun autoUpdateCheckCoordinator_enforcesCooldownDeduplicationAndPermissionSuppression() = runBlocking {
        var nowMs = 1_700_000_000_000L
        var notifyEnabled = true
        var lastCheckMs = 0L
        var lastNotified: String? = null
        var hasPermission = false
        var networkCalls = 0
        var postedCount = 0
        var allowPost = false

        val sampleUpdate = UpdateCheckResult.UpdateAvailable(
            latestVersion = "v1.3.3",
            changelog = "## What's New\n- Improved reliability.",
            releasePageUrl = "https://github.com/ayiara/speed-download-manager/releases/tag/v1.3.3",
            apkDownloadUrl = "https://github.com/ayiara/speed-download-manager/releases/download/v1.3.3/sdm.apk"
        )

        val coordinator = AutoUpdateCheckCoordinator(
            currentVersionProvider = { "1.3.2" },
            clockMs = { nowMs },
            checkRelease = {
                networkCalls++
                sampleUpdate
            },
            readNotifyUpdates = { notifyEnabled },
            readLastAutoUpdateCheckMs = { lastCheckMs },
            readLastNotifiedVersion = { lastNotified },
            canPostNotifications = { hasPermission },
            persistCheckTimestamps = { ts -> lastCheckMs = ts },
            persistLastNotifiedVersion = { version -> lastNotified = version },
            postNotification = {
                if (allowPost) {
                    postedCount++
                    true
                } else {
                    false
                }
            }
        )

        // 1. Permission not granted yet -> skipped immediately without network call or cooldown lock
        assertEquals(AutoUpdateRunOutcome.SkippedNoPermission, coordinator.runCheck(enforceCooldown = true))
        assertEquals(0, networkCalls)
        assertEquals(0, postedCount)
        assertEquals(0L, lastCheckMs)
        assertEquals(null, lastNotified)

        // 2. Permission check passes, but posting still fails mid-flight -> suppressed,
        //    NEITHER cooldown NOR lastNotifiedVersion is locked so immediate retry can succeed
        hasPermission = true
        val suppressed = coordinator.runCheck(enforceCooldown = true)
        assertTrue(suppressed is AutoUpdateRunOutcome.NotificationSuppressed)
        assertEquals(1, networkCalls)
        assertEquals(0, postedCount)
        assertEquals(0L, lastCheckMs)
        assertEquals(null, lastNotified)

        // 3. Immediate retry 1s later (within 12h) once posting succeeds -> notifies immediately
        allowPost = true
        nowMs += 1_000L
        val notified = coordinator.runCheck(enforceCooldown = true)
        assertTrue(notified is AutoUpdateRunOutcome.Notified)
        assertEquals(2, networkCalls)
        assertEquals(1, postedCount)
        assertEquals(nowMs, lastCheckMs)
        assertEquals("v1.3.3", lastNotified)

        // 4. Immediate re-check within 12h cooldown after successful delivery -> skipped without hitting network
        nowMs += 1_000L
        assertEquals(AutoUpdateRunOutcome.SkippedCooldown, coordinator.runCheck(enforceCooldown = true))
        assertEquals(2, networkCalls)

        // 5. After cooldown expires for the same version -> deduplicated (no second notification)
        nowMs += AutoUpdatePolicy.FOREGROUND_COOLDOWN_MS
        val deduped = coordinator.runCheck(enforceCooldown = true)
        assertEquals(AutoUpdateRunOutcome.AlreadyNotified("v1.3.3"), deduped)
        assertEquals(3, networkCalls)
        assertEquals(1, postedCount)
        assertEquals(nowMs, lastCheckMs)

        // 6. Toggle disabled -> skipped immediately without network call
        notifyEnabled = false
        nowMs += AutoUpdatePolicy.FOREGROUND_COOLDOWN_MS
        assertEquals(AutoUpdateRunOutcome.SkippedDisabled, coordinator.runCheck(enforceCooldown = false))
        assertEquals(3, networkCalls)
    }

    @Test
    fun updateScheduleController_syncScheduleSchedulesWhenEnabledAndCancelsWhenDisabled() {
        var scheduledCalls = 0
        var cancelledCalls = 0
        val fakeController = object : UpdateScheduleController {
            override fun schedulePeriodicCheck() {
                scheduledCalls++
            }

            override fun cancelPeriodicCheck() {
                cancelledCalls++
            }
        }

        fakeController.syncSchedule(true)
        assertEquals(1, scheduledCalls)
        assertEquals(0, cancelledCalls)

        fakeController.syncSchedule(false)
        assertEquals(1, scheduledCalls)
        assertEquals(1, cancelledCalls)
    }
}
