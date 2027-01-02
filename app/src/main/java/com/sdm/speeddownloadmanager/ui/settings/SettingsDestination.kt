package com.sdm.speeddownloadmanager.ui.settings

import androidx.annotation.StringRes
import com.sdm.speeddownloadmanager.R

enum class SettingsDestination {
    HUB,
    CONNECTIONS,
    NETWORK_POWER,
    MEDIA_EXTRACTOR,
    DOMAIN_RULES,
    APPEARANCE_LANGUAGE,
    BROWSER_PRIVACY,
    ADBLOCK_FILTERS,
    STORAGE_DATA,
    ABOUT
}

data class SettingsSearchEntry(
    val key: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val categoryTitleRes: Int,
    val destination: SettingsDestination,
    val keywords: List<String>
)

object SettingsHighlightKeys {
    const val THREADS = "threads"
    const val CONCURRENT = "concurrent"
    const val SPEED_LIMIT = "speed_limit"
    const val PROXY = "proxy"
    const val ADVANCED_CONNECTION = "advanced_connection"
    const val MEDIA_EXTRACTOR = "media_extractor"
    const val BROWSER_COOKIE_SYNC = "browser_cookie_sync"
    const val DOMAIN_RULES = "domain_rules"
    const val WIFI_ONLY = "wifi_only"
    const val AUTO_RESUME = "auto_resume"
    const val LOW_BATTERY = "low_battery"
    const val DOH = "doh"
    const val BATTERY_OPTIMIZATION = "battery_optimization"
    const val THEME = "theme"
    const val AMOLED_BLACK = "amoled_black"
    const val DYNAMIC_COLOR = "dynamic_color"
    const val LANGUAGE = "language"
    const val ADBLOCK_DEFAULT = "adblock_default"
    const val ADBLOCK_FILTERS = "adblock_filters"
    const val ADBLOCK_WHITELIST = "adblock_whitelist"
    const val SEARCH_ENGINE = "search_engine"
    const val SEARCH_SUGGESTIONS = "search_suggestions"
    const val BROWSER_TOOLBAR_BOTTOM = "browser_toolbar_bottom"
    const val CLEAR_BROWSING_DATA = "clear_browsing_data"
    const val CLIPBOARD = "clipboard"
    const val NOTIFICATION_SOUND = "notification_sound"
    const val INTERNAL_STORAGE = "internal_storage"
    const val DOWNLOAD_FOLDER = "download_folder"
    const val AUTO_FOLDERS = "auto_folders"
    const val BACKUP_RESTORE = "backup_restore"
    const val CLEAR_CACHE = "clear_cache"
    const val RESET_DEFAULTS = "reset_defaults"
    const val CHECK_UPDATES = "check_updates"
    const val NOTIFY_UPDATES = "notify_updates"
    const val LICENSES = "licenses"
    const val GITHUB_REPO = "github_repo"
}

val SETTINGS_SEARCH_INDEX: List<SettingsSearchEntry> = listOf(
    // Connections & speed
    SettingsSearchEntry(
        key = SettingsHighlightKeys.THREADS,
        titleRes = R.string.settings_default_threads,
        categoryTitleRes = R.string.settings_hub_connections_title,
        destination = SettingsDestination.CONNECTIONS,
        keywords = listOf("thread", "threads", "connection", "connections", "koneksi", "parallel", "paralel", "chunk", "part")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.CONCURRENT,
        titleRes = R.string.settings_max_concurrent,
        categoryTitleRes = R.string.settings_hub_connections_title,
        destination = SettingsDestination.CONNECTIONS,
        keywords = listOf("concurrent", "max", "queue", "antrean", "bersamaan", "slot", "simultaneous", "maksimal", "simultan", "parallel", "paralel")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.SPEED_LIMIT,
        titleRes = R.string.settings_speed_limit,
        categoryTitleRes = R.string.settings_hub_connections_title,
        destination = SettingsDestination.CONNECTIONS,
        keywords = listOf(
            "speed", "kecepatan", "limit", "limiter", "batas", "bandwidth", "throttle",
            "kbps", "mbps", "unlimited", "scheduled", "terjadwal", "jadwal", "profil bandwidth"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.PROXY,
        titleRes = R.string.settings_proxy_title,
        categoryTitleRes = R.string.settings_hub_connections_title,
        destination = SettingsDestination.CONNECTIONS,
        keywords = listOf("proxy", "socks", "socks5", "http", "host", "port", "auth", "tunnel", "server")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.ADVANCED_CONNECTION,
        titleRes = R.string.settings_advanced_toggle,
        categoryTitleRes = R.string.settings_hub_connections_title,
        destination = SettingsDestination.CONNECTIONS,
        keywords = listOf("retry", "retries", "coba ulang", "timeout", "lanjutan", "advanced", "disconnect", "reconnect", "chunk", "segment", "terputus", "macet")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.MEDIA_EXTRACTOR,
        titleRes = R.string.settings_hub_extractor_title,
        categoryTitleRes = R.string.settings_hub_extractor_title,
        destination = SettingsDestination.MEDIA_EXTRACTOR,
        keywords = listOf(
            "yt-dlp", "ytdlp", "youtube", "tiktok", "instagram", "video",
            "extractor", "ekstraktor", "media", "playlist", "plugin", "install", "update",
            "video downloader", "pengunduh video", "pasang", "perbarui", "1,000+ sites"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.BROWSER_COOKIE_SYNC,
        titleRes = R.string.settings_extractor_cookie_sync_title,
        categoryTitleRes = R.string.settings_hub_extractor_title,
        destination = SettingsDestination.MEDIA_EXTRACTOR,
        keywords = listOf(
            "cookie", "cookies", "cookies.txt", "netscape", "login", "akun", "account",
            "masuk", "sign in", "session", "youtube", "age", "batas usia", "private",
            "pribadi", "sync", "sinkron", "yt-dlp", "speed browser", "impor", "import"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.DOMAIN_RULES,
        titleRes = R.string.settings_hub_domain_rules_title,
        categoryTitleRes = R.string.settings_hub_domain_rules_title,
        destination = SettingsDestination.DOMAIN_RULES,
        keywords = listOf(
            "domain", "host", "website", "websites", "site", "situs", "alamat situs",
            "rule", "rules", "aturan", "aturan khusus situs", "website rules",
            "wildcard", "per-domain", "headers", "threads", "koneksi", "speed", "kecepatan"
        )
    ),

    // Network & power
    SettingsSearchEntry(
        key = SettingsHighlightKeys.WIFI_ONLY,
        titleRes = R.string.settings_wifi_only,
        categoryTitleRes = R.string.settings_hub_network_title,
        destination = SettingsDestination.NETWORK_POWER,
        keywords = listOf("wifi", "wi-fi", "cellular", "mobile data", "seluler", "kuota", "jaringan", "network")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.AUTO_RESUME,
        titleRes = R.string.settings_auto_resume,
        categoryTitleRes = R.string.settings_hub_network_title,
        destination = SettingsDestination.NETWORK_POWER,
        keywords = listOf("resume", "auto", "lanjutkan", "otomatis", "reconnect", "pulih", "network", "internet")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.LOW_BATTERY,
        titleRes = R.string.settings_low_battery,
        categoryTitleRes = R.string.settings_hub_network_title,
        destination = SettingsDestination.NETWORK_POWER,
        keywords = listOf("battery", "baterai", "low", "lemah", "15%", "power", "daya", "pause", "jeda")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.DOH,
        titleRes = R.string.settings_doh_section,
        categoryTitleRes = R.string.settings_hub_network_title,
        destination = SettingsDestination.NETWORK_POWER,
        keywords = listOf(
            "dns", "doh", "https", "cloudflare", "1.1.1.1", "google", "8.8.8.8",
            "adguard", "quad9", "isp", "block", "blokir", "unblock", "buka blokir",
            "privacy", "privasi", "encrypted", "enkripsi", "jaringan",
            "private dns", "dns pribadi", "dns-over-https", "lindungi privasi"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.BATTERY_OPTIMIZATION,
        titleRes = R.string.settings_battery_opt_title,
        categoryTitleRes = R.string.settings_hub_network_title,
        destination = SettingsDestination.NETWORK_POWER,
        keywords = listOf("battery", "baterai", "optimization", "optimasi", "background", "latar belakang", "unrestricted", "doze", "daya")
    ),

    // Appearance & language
    SettingsSearchEntry(
        key = SettingsHighlightKeys.THEME,
        titleRes = R.string.settings_theme_label,
        categoryTitleRes = R.string.settings_hub_appearance_title,
        destination = SettingsDestination.APPEARANCE_LANGUAGE,
        keywords = listOf("theme", "tema", "dark", "gelap", "light", "terang", "mode", "appearance", "tampilan", "system", "sistem")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.AMOLED_BLACK,
        titleRes = R.string.settings_amoled_black,
        categoryTitleRes = R.string.settings_hub_appearance_title,
        destination = SettingsDestination.APPEARANCE_LANGUAGE,
        keywords = listOf("amoled", "oled", "black", "hitam", "pekat", "pure black", "dark", "gelap", "theme", "tema", "battery", "baterai")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.DYNAMIC_COLOR,
        titleRes = R.string.settings_dynamic_color,
        categoryTitleRes = R.string.settings_hub_appearance_title,
        destination = SettingsDestination.APPEARANCE_LANGUAGE,
        keywords = listOf("material you", "dynamic", "color", "warna", "dinamis", "wallpaper", "accent", "aksen", "monet")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.LANGUAGE,
        titleRes = R.string.settings_language_label,
        categoryTitleRes = R.string.settings_hub_appearance_title,
        destination = SettingsDestination.APPEARANCE_LANGUAGE,
        keywords = listOf("language", "bahasa", "english", "indonesia", "indonesian", "locale", "terjemahan")
    ),

    // Browser & privacy
    SettingsSearchEntry(
        key = SettingsHighlightKeys.ADBLOCK_DEFAULT,
        titleRes = R.string.settings_adblock_default,
        categoryTitleRes = R.string.settings_hub_browser_title,
        destination = SettingsDestination.BROWSER_PRIVACY,
        keywords = listOf("adblock", "adblocker", "ads", "iklan", "popup", "pop-up", "browser", "privacy", "privasi", "tracker")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.ADBLOCK_FILTERS,
        titleRes = R.string.settings_adblock_manage_title,
        categoryTitleRes = R.string.settings_hub_browser_title,
        destination = SettingsDestination.ADBLOCK_FILTERS,
        keywords = listOf(
            "adblock", "adguard", "oisd", "dns", "filter", "list", "lists",
            "subscription", "langganan", "easylist", "hosts", "rules", "manual",
            "custom", "kustom", "aturan", "daftar", "blokir", "iklan",
            "abp", "abpindo", "false positives", "salah blokir", "tracker", "pelacak"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.ADBLOCK_WHITELIST,
        titleRes = R.string.settings_whitelist_title,
        categoryTitleRes = R.string.settings_hub_browser_title,
        destination = SettingsDestination.ADBLOCK_FILTERS,
        keywords = listOf("whitelist", "adblock", "domain", "site", "situs", "exception", "pengecualian", "allow", "pause", "jeda")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.SEARCH_ENGINE,
        titleRes = R.string.settings_search_engine_title,
        categoryTitleRes = R.string.settings_hub_browser_title,
        destination = SettingsDestination.BROWSER_PRIVACY,
        keywords = listOf(
            "search", "engine", "mesin pencari", "pencarian", "browser",
            "google", "duckduckgo", "bing", "brave", "startpage", "ecosia", "custom", "kustom"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.SEARCH_SUGGESTIONS,
        titleRes = R.string.settings_search_suggestions_title,
        categoryTitleRes = R.string.settings_hub_browser_title,
        destination = SettingsDestination.BROWSER_PRIVACY,
        keywords = listOf(
            "search", "suggestions", "saran", "pencarian", "omnibox", "autocomplete",
            "browser", "address bar", "bilah alamat", "privacy", "privasi"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.BROWSER_TOOLBAR_BOTTOM,
        titleRes = R.string.settings_browser_toolbar_bottom_title,
        categoryTitleRes = R.string.settings_hub_browser_title,
        destination = SettingsDestination.BROWSER_PRIVACY,
        keywords = listOf(
            "toolbar", "address bar", "bilah alamat", "bottom", "bawah", "top", "atas",
            "position", "posisi", "one-handed", "satu tangan", "firefox", "browser"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.CLEAR_BROWSING_DATA,
        titleRes = R.string.settings_clear_browsing_data_title,
        categoryTitleRes = R.string.settings_hub_browser_title,
        destination = SettingsDestination.BROWSER_PRIVACY,
        keywords = listOf(
            "clear", "hapus", "browsing data", "data penjelajahan", "history", "riwayat",
            "cache", "cookies", "cookie", "session", "session restore", "saved open tabs",
            "tab terbuka", "tabs", "site settings", "pengaturan situs", "browser", "privacy", "privasi"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.CLIPBOARD,
        titleRes = R.string.settings_clipboard_monitor,
        categoryTitleRes = R.string.settings_hub_browser_title,
        destination = SettingsDestination.BROWSER_PRIVACY,
        keywords = listOf("clipboard", "papan klip", "copy", "salin", "link", "tautan", "url", "detect", "deteksi")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.NOTIFICATION_SOUND,
        titleRes = R.string.settings_sound_complete,
        categoryTitleRes = R.string.settings_hub_browser_title,
        destination = SettingsDestination.BROWSER_PRIVACY,
        keywords = listOf("notification", "notifikasi", "sound", "suara", "alert", "ringtone", "selesai", "complete")
    ),

    // Storage & cleanup
    SettingsSearchEntry(
        key = SettingsHighlightKeys.INTERNAL_STORAGE,
        titleRes = R.string.settings_storage_free,
        categoryTitleRes = R.string.settings_hub_storage_title,
        destination = SettingsDestination.STORAGE_DATA,
        keywords = listOf("storage", "penyimpanan", "disk", "space", "ruang", "free", "tersisa", "internal", "memory")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.DOWNLOAD_FOLDER,
        titleRes = R.string.settings_download_folder_title,
        categoryTitleRes = R.string.settings_hub_storage_title,
        destination = SettingsDestination.STORAGE_DATA,
        keywords = listOf("folder", "directory", "direktori", "saf", "sd card", "kartu sd", "custom", "kustom", "path", "lokasi", "download", "unduhan", "save", "simpan")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.AUTO_FOLDERS,
        titleRes = R.string.settings_auto_categorize,
        categoryTitleRes = R.string.settings_hub_storage_title,
        destination = SettingsDestination.STORAGE_DATA,
        keywords = listOf(
            "folder", "folders", "subfolder", "category", "categorize", "kategori",
            "organize", "auto-sort", "auto-organize", "file type", "jenis file",
            "playlist", "group", "grup", "downloads", "direktori", "otomatis"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.BACKUP_RESTORE,
        titleRes = R.string.settings_backup_restore_title,
        categoryTitleRes = R.string.settings_hub_storage_title,
        destination = SettingsDestination.STORAGE_DATA,
        keywords = listOf(
            "backup", "restore", "cadangkan", "cadangan", "pulihkan", "export", "ekspor",
            "import", "impor", "json", "txt", "queue", "antrean", "daftar unduhan",
            "download list", "bookmark", "bookmarks", "markah", "settings", "pengaturan",
            ".json", "file json", "simpan", "save"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.CLEAR_CACHE,
        titleRes = R.string.settings_clean_cache_button,
        categoryTitleRes = R.string.settings_hub_storage_title,
        destination = SettingsDestination.STORAGE_DATA,
        keywords = listOf(
            "cache", "temp", "temporary", "sementara", "orphan", "orphaned", "leftover",
            "sisa", "clear", "clean", "bersihkan", "hapus", "junk", "sampah",
            "breakdown", "rincian", "statistics", "statistik"
        )
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.RESET_DEFAULTS,
        titleRes = R.string.settings_reset_button,
        categoryTitleRes = R.string.settings_hub_storage_title,
        destination = SettingsDestination.STORAGE_DATA,
        keywords = listOf("reset", "default", "defaults", "factory", "awal", "restore", "kembalikan")
    ),

    // About & updates
    SettingsSearchEntry(
        key = SettingsHighlightKeys.CHECK_UPDATES,
        titleRes = R.string.settings_about_check_updates,
        categoryTitleRes = R.string.settings_about_title,
        destination = SettingsDestination.ABOUT,
        keywords = listOf("update", "updates", "pembaruan", "versi", "version", "release", "rilis", "apk", "check", "periksa")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.NOTIFY_UPDATES,
        titleRes = R.string.settings_about_notify_updates,
        categoryTitleRes = R.string.settings_about_title,
        destination = SettingsDestination.ABOUT,
        keywords = listOf("notify", "update", "pembaruan", "notifikasi", "alert", "beri tahu")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.LICENSES,
        titleRes = R.string.settings_about_licenses,
        categoryTitleRes = R.string.settings_about_title,
        destination = SettingsDestination.ABOUT,
        keywords = listOf("license", "licenses", "lisensi", "open source", "mit", "apache", "legal", "about", "tentang")
    ),
    SettingsSearchEntry(
        key = SettingsHighlightKeys.GITHUB_REPO,
        titleRes = R.string.settings_about_github,
        categoryTitleRes = R.string.settings_about_title,
        destination = SettingsDestination.ABOUT,
        keywords = listOf("github", "repo", "repository", "source", "code", "issues", "bug", "creator", "about", "tentang")
    )
)
