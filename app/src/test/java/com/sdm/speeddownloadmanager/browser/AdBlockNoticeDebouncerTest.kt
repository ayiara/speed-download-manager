package com.sdm.speeddownloadmanager.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockNoticeDebouncerTest {

    @Test
    fun sameHostAndPageLoad_showsOnceAndSuppressesSubsequentTapsEvenAfterCooldown() {
        var nowMs = 1_000L
        val debouncer = AdBlockNoticeDebouncer(
            cooldownMs = 5_000L,
            clockMs = { nowMs }
        )

        debouncer.onPageLoadStarted("tab_1")

        // 1st tap -> shown
        assertTrue(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://oppadrama.io/series/foo",
                message = "Redirect eksternal diblokir"
            )
        )

        // 2nd tap 1s later -> suppressed by cooldown & per-page dedup
        nowMs += 1_000L
        assertFalse(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://oppadrama.io/series/foo",
                message = "Redirect eksternal diblokir"
            )
        )

        // 3rd tap 10s later on the exact same page load -> still suppressed (once per host per page load)
        nowMs += 10_000L
        assertFalse(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://www.oppadrama.io/series/foo",
                message = "Redirect eksternal diblokir"
            )
        )
    }

    @Test
    fun newPageLoad_allowsNoticeOnceAfterCooldown_butSuppressesWithinCooldown() {
        var nowMs = 10_000L
        val debouncer = AdBlockNoticeDebouncer(
            cooldownMs = 5_000L,
            clockMs = { nowMs }
        )

        debouncer.onPageLoadStarted("tab_1")
        assertTrue(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://oppadrama.io/episode-1",
                message = "Redirect eksternal diblokir"
            )
        )

        // Navigate to a new page 2 seconds later -> still within 5s global cooldown
        nowMs += 2_000L
        debouncer.onPageLoadStarted("tab_1")
        assertFalse(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://oppadrama.io/episode-2",
                message = "Redirect eksternal diblokir"
            )
        )

        // Advance past the 5s cooldown (total +5.5s since first notice) -> allowed once on new page load
        nowMs += 3_500L
        assertTrue(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://oppadrama.io/episode-2",
                message = "Redirect eksternal diblokir"
            )
        )

        // Subsequent tap on episode-2 -> suppressed again
        nowMs += 6_000L
        assertFalse(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://oppadrama.io/episode-2",
                message = "Redirect eksternal diblokir"
            )
        )
    }

    @Test
    fun differentHostsAndActionNotices_respectCooldownAndTabCleanup() {
        var nowMs = 1_000L
        val debouncer = AdBlockNoticeDebouncer(
            cooldownMs = 5_000L,
            clockMs = { nowMs }
        )

        debouncer.onPageLoadStarted("tab_1")
        debouncer.onPageLoadStarted("tab_2")

        assertTrue(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://site-a.example/page",
                message = "Redirect eksternal diblokir"
            )
        )

        // Different tab/host within 5s -> suppressed by cooldown
        nowMs += 4_999L
        assertFalse(
            debouncer.shouldShowNotice(
                tabId = "tab_2",
                hostOrUrl = "https://site-b.example/page",
                message = "Redirect eksternal diblokir"
            )
        )

        // Exactly at 5s boundary -> allowed on tab_2
        nowMs += 1L
        assertTrue(
            debouncer.shouldShowNotice(
                tabId = "tab_2",
                hostOrUrl = "https://site-b.example/page",
                message = "Redirect eksternal diblokir"
            )
        )

        // Action notice (e.g., "Open") respects 5s cooldown too, then can show again after 5s
        nowMs += 3_000L
        assertFalse(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://site-a.example/page",
                message = "Pengalihan iklan diblokir",
                hasAction = true
            )
        )
        nowMs += 2_000L
        assertTrue(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://site-a.example/page",
                message = "Pengalihan iklan diblokir",
                hasAction = true
            )
        )

        // Clearing tab resets per-page dedup for that tab
        debouncer.clearTab("tab_1")
        nowMs += 5_000L
        assertTrue(
            debouncer.shouldShowNotice(
                tabId = "tab_1",
                hostOrUrl = "https://site-a.example/page",
                message = "Redirect eksternal diblokir"
            )
        )
    }
}
