package com.sdm.speeddownloadmanager.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Regression guard for the plain-language copy polish:
 *
 * 1. The new TikTok photo-mode strings exist and stay in EN/ID parity.
 * 2. Simplification goals that were agreed upon are not accidentally reverted:
 *    - "Video Downloader" / "Pengunduh Video"
 *    - "Simultaneous downloads" / "Unduhan bersamaan"
 *    - "Private DNS (DoH)" / "DNS Pribadi (DoH)"
 *    - no jargon like ABP/hosts, false positives, or `.json` in the main descriptions.
 */
class CopyPolishParityTest {

    private val enStrings by lazy { parseStrings(resolveResFile("values/strings.xml")) }
    private val idStrings by lazy { parseStrings(resolveResFile("values-in/strings.xml")) }

    @Test
    fun newTikTokPhotoModeStringsExistInBothLocales() {
        val keys = listOf(
            "extractor_tiktok_photo_title",
            "extractor_tiktok_photo_desc"
        )
        for (key in keys) {
            val en = enStrings[key]
            val id = idStrings[key]
            assertTrue("Missing EN string: $key", en != null && en.isNotBlank())
            assertTrue("Missing ID string: $key", id != null && id.isNotBlank())
            assertTrue("$key should not be a raw technical error", !en!!.contains("Unsupported URL"))
        }
    }

    @Test
    fun photoModeErrorKeepsBrowserFallbackCta() {
        assertEquals("Open in Speed Browser", enStrings["extractor_error_open_browser"])
        assertEquals("Buka di Speed Browser", idStrings["extractor_error_open_browser"])
    }

    @Test
    fun videoDownloaderNamingIsPlainLanguage() {
        assertEquals("Video Downloader", enStrings["settings_hub_extractor_title"])
        assertEquals("Pengunduh Video", idStrings["settings_hub_extractor_title"])
    }

    @Test
    fun simultaneousDownloadsTerminologyIsPlainLanguage() {
        assertEquals("Simultaneous downloads", enStrings["settings_max_concurrent"])
        assertEquals("Unduhan bersamaan", idStrings["settings_max_concurrent"])
    }

    @Test
    fun privateDnsTerminologyReplacesDohJargon() {
        assertEquals("Private DNS (DoH)", enStrings["settings_doh_section"])
        assertEquals("DNS Pribadi (DoH)", idStrings["settings_doh_section"])
    }

    @Test
    fun jargonRemovedFromAdBlockFilterDescriptions() {
        val enAdguard = enStrings["settings_adblock_filter_lists_adguard_desc"].orEmpty()
        val enOisd = enStrings["settings_adblock_filter_lists_oisd_desc"].orEmpty()
        val idAdguard = idStrings["settings_adblock_filter_lists_adguard_desc"].orEmpty()
        val idOisd = idStrings["settings_adblock_filter_lists_oisd_desc"].orEmpty()

        assertFalse("ABP jargon should be gone from EN description", enAdguard.contains("ABP"))
        assertFalse("hosts jargon should be gone from EN description", enAdguard.contains("hosts"))
        assertFalse("ABP jargon should be gone from ID description", idAdguard.contains("ABP"))
        assertFalse("false positives should be gone from EN description", enOisd.contains("false positives"))
        assertFalse("salah blokir should be gone from ID description", idOisd.contains("salah blokir"))
    }

    @Test
    fun backupDescriptionsOmitJsonExtensionButKeepBackupWording() {
        val enDesc = enStrings["settings_backup_restore_desc"].orEmpty()
        val idDesc = idStrings["settings_backup_restore_desc"].orEmpty()
        assertFalse("`.json` should not appear in EN backup description", enDesc.contains(".json"))
        assertFalse("`.json` should not appear in ID backup description", idDesc.contains(".json"))
        assertTrue(
            "EN backup description must stay plain-language about saving/restoring",
            enDesc.contains("restore", ignoreCase = true) || enDesc.contains("backup", ignoreCase = true)
        )
        assertTrue(
            "ID backup description must stay plain-language about saving/restoring",
            idDesc.contains("pulihkan", ignoreCase = true) || idDesc.contains("cadangan", ignoreCase = true)
        )
    }

    @Test
    fun pairedStreamPausedSubtitleExistsInBothLocales() {
        assertEquals("Paused • Tap to resume", enStrings["paired_stream_paused_tap_to_resume"])
        assertTrue(
            idStrings["paired_stream_paused_tap_to_resume"].orEmpty()
                .contains("Ketuk untuk melanjutkan")
        )
    }

    @Test
    fun pairedBadgeNoLongerHardcodesMux() {
        assertEquals("HD • %1\$s", enStrings["card_paired_badge"])
        assertEquals("HD • %1\$s", idStrings["card_paired_badge"])
    }

    @Test
    fun updateNotConfiguredHasNoDeveloperLeak() {
        val enMsg = enStrings["update_not_configured"].orEmpty()
        val idMsg = idStrings["update_not_configured"].orEmpty()
        assertFalse("EN update message must not expose AppLinks.kt", enMsg.contains("AppLinks"))
        assertFalse("EN update message must not expose GITHUB_OWNER", enMsg.contains("GITHUB_OWNER"))
        assertFalse("ID update message must not expose AppLinks.kt", idMsg.contains("AppLinks"))
        assertFalse("ID update message must not expose GITHUB_OWNER", idMsg.contains("GITHUB_OWNER"))
    }

    @Test
    fun indonesianTerminologyIsConsistentForSettingsAndBookmarks() {
        assertEquals("Pengaturan", idStrings["nav_settings"])
        val backupKeys = listOf(
            "settings_backup_export_success",
            "settings_backup_restore_dialog_body",
            "settings_backup_restore_success",
            "settings_backup_restore_success_no_dups"
        )
        for (key in backupKeys) {
            val value = idStrings[key].orEmpty()
            assertFalse("$key should use 'bookmark' instead of 'markah'", value.contains("markah", ignoreCase = true))
            assertTrue("$key should mention 'bookmark'", value.contains("bookmark", ignoreCase = true))
        }
    }

    @Test
    fun everydayCopyAvoidsSnifferAndStreamingProtocolJargon() {
        val snifferKeys = listOf("source_browser_sniffer", "detected_empty_body")
        for (key in snifferKeys) {
            assertFalse("EN $key should avoid 'Sniffer'", enStrings[key].orEmpty().contains("sniffer", ignoreCase = true))
            assertFalse("ID $key should avoid 'Sniffer'", idStrings[key].orEmpty().contains("sniffer", ignoreCase = true))
        }
        val qualityTitleKeys = listOf("hls_choose_quality_title", "dash_choose_quality_title")
        for (key in qualityTitleKeys) {
            val en = enStrings[key].orEmpty()
            val id = idStrings[key].orEmpty()
            assertFalse("EN $key should avoid HLS/DASH jargon", en.contains("HLS") || en.contains("DASH"))
            assertFalse("ID $key should avoid HLS/DASH jargon", id.contains("HLS") || id.contains("DASH"))
        }
    }

    @Test
    fun emptyStateGuideAndExtractorBadgeExistInBothLocales() {
        val keys = listOf(
            "empty_guide_title",
            "empty_guide_step_share",
            "empty_guide_step_paste",
            "empty_guide_step_browser",
            "extractor_install_badge"
        )
        for (key in keys) {
            assertTrue("Missing EN string: $key", enStrings[key].orEmpty().isNotBlank())
            assertTrue("Missing ID string: $key", idStrings[key].orEmpty().isNotBlank())
        }
        assertFalse(enStrings["extractor_install_badge"].orEmpty().contains("SHA-256"))
        assertFalse(idStrings["extractor_install_badge"].orEmpty().contains("SHA-256"))
    }

    @Test
    fun checksumCopyUsesPlainFileIntegrityAndMismatchLanguage() {
        assertEquals("Verify File Integrity (Optional)", enStrings["dialog_add_checksum_label"])
        assertEquals("Cek Keaslian File (Opsional)", idStrings["dialog_add_checksum_label"])
        assertEquals("Verify File Integrity (Optional)", enStrings["checksum_title"])
        assertEquals("Cek Keaslian File (Opsional)", idStrings["checksum_title"])
        assertEquals("File Doesn\\'t Match", enStrings["checksum_badge_mismatch"])
        assertEquals("File Tidak Cocok", idStrings["checksum_badge_mismatch"])
        assertTrue(
            enStrings["dialog_add_checksum_helper"].orEmpty().contains("SHA-256") &&
                enStrings["dialog_add_checksum_helper"].orEmpty().contains("MD5")
        )
        assertTrue(
            idStrings["dialog_add_checksum_helper"].orEmpty().contains("SHA-256") &&
                idStrings["dialog_add_checksum_helper"].orEmpty().contains("MD5")
        )
    }

    @Test
    fun websiteRulesAvoidPerDomainAndWildcardJargon() {
        assertEquals("Website Rules", enStrings["settings_hub_domain_rules_title"])
        assertEquals("Aturan Khusus Situs", idStrings["settings_hub_domain_rules_title"])

        val enHostLabel = enStrings["settings_domain_rules_host_label"].orEmpty()
        val idHostLabel = idStrings["settings_domain_rules_host_label"].orEmpty()
        assertFalse("EN host label must avoid 'wildcard'", enHostLabel.contains("wildcard", ignoreCase = true))
        assertFalse("ID host label must avoid 'wildcard'", idHostLabel.contains("wildcard", ignoreCase = true))
        assertTrue(enHostLabel.contains("youtube.com") && enHostLabel.contains("*.drive.google.com"))
        assertTrue(idHostLabel.contains("youtube.com") && idHostLabel.contains("*.drive.google.com"))
    }

    @Test
    fun videoDownloaderLoginAvoidsYtDlpAndNetscapeInPrimaryTitles() {
        assertEquals("Use Speed Browser Login", enStrings["settings_extractor_cookie_sync_title"])
        assertEquals("Pakai Login dari Speed Browser", idStrings["settings_extractor_cookie_sync_title"])
        assertEquals("Import Login File (cookies.txt)", enStrings["settings_extractor_cookies_txt_title"])
        assertEquals("Impor File Login (cookies.txt)", idStrings["settings_extractor_cookies_txt_title"])

        val primaryTitles = listOf(
            "settings_extractor_cookie_sync_card_title",
            "settings_extractor_cookie_sync_title",
            "settings_extractor_cookies_txt_title",
            "settings_extractor_status_active"
        )
        for (key in primaryTitles) {
            assertFalse("EN $key must not expose yt-dlp/Netscape", enStrings[key].orEmpty().contains("yt-dlp", ignoreCase = true))
            assertFalse("EN $key must not expose Netscape", enStrings[key].orEmpty().contains("netscape", ignoreCase = true))
            assertFalse("ID $key must not expose yt-dlp/Netscape", idStrings[key].orEmpty().contains("yt-dlp", ignoreCase = true))
            assertFalse("ID $key must not expose Netscape", idStrings[key].orEmpty().contains("netscape", ignoreCase = true))
        }
    }

    @Test
    fun browserPrivacyAndConnectionsUsePlainExplanations() {
        assertEquals("Saved open tabs", enStrings["clear_browsing_data_session"])
        assertEquals("Tab yang sedang terbuka", idStrings["clear_browsing_data_session"])
        assertFalse(enStrings["clear_browsing_data_session"].orEmpty().contains("Session Restore", ignoreCase = true))
        assertFalse(idStrings["clear_browsing_data_session"].orEmpty().contains("Session Restore", ignoreCase = true))

        assertTrue(enStrings["settings_doh_desc"].orEmpty().contains("privacy", ignoreCase = true))
        assertTrue(idStrings["settings_doh_desc"].orEmpty().contains("privasi", ignoreCase = true))
        assertTrue(enStrings["settings_default_threads_desc"].orEmpty().contains("faster", ignoreCase = true))
        assertTrue(idStrings["settings_default_threads_desc"].orEmpty().contains("cepat", ignoreCase = true))
    }

    @Test
    fun noResidualMarkahInIndonesianStrings() {
        val offendingKeys = idStrings.filterValues { it.contains("markah", ignoreCase = true) }.keys
        assertTrue("Expected all ID strings to use 'bookmark' instead of 'markah', found: $offendingKeys", offendingKeys.isEmpty())
    }

    private fun resolveResFile(relativeResPath: String): File {
        val candidates = listOf(
            File("src/main/res/$relativeResPath"),
            File("app/src/main/res/$relativeResPath")
        )
        val found = candidates.firstOrNull { it.exists() }
        assertTrue(
            "Could not locate $relativeResPath (checked ${candidates.map { it.absolutePath }})",
            found != null
        )
        return found!!
    }

    private fun parseStrings(xmlFile: File): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
        val doc = factory.newDocumentBuilder().parse(xmlFile)
        val nodes = doc.getElementsByTagName("string")
        val result = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            val name = element.getAttribute("name").trim()
            if (name.isEmpty()) continue
            result[name] = element.textContent.orEmpty()
        }
        return result
    }
}
