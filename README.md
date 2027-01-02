# Speed Download Manager

<p>
  <strong>🇬🇧 English</strong> · <a href="README.id.md">🇮🇩 Bahasa Indonesia</a>
</p>

A fast, modern, open-source Android download manager and built-in media browser crafted with **Kotlin** and **Jetpack Compose (Material 3)**. Designed for high-throughput multi-threaded downloads, HLS/MPEG-DASH video & audio capture, remote ZIP inspection, and a clean ad-free browsing experience.

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![GitHub Release](https://img.shields.io/badge/Release-v1.6.0-blue?logo=github)](https://github.com/ayiara/speed-download-manager/releases)
[![Android CI](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml/badge.svg)](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml)

<p align="center">
  <img src="docs/screenshots/showcase-hero.png" width="100%" alt="Speed Download Manager — Dark AMOLED Showcase" />
</p>

---

## What's New in v1.6.0

- **Speed Browser Pro & Experience Upgrade:**
  - **Slim Chrome/Firefox-Proportioned Toolbars & Quick Search Engine Switcher:** Refined `40.dp` address pill, `48.dp` bottom toolbar, and `44.dp` focused Omnibox with a built-in **Quick Search Engine Switcher** chip (Google, DuckDuckGo, Bing, Brave Search, Startpage, Ecosia, plus validated Custom HTTPS URLs) and dynamic Omnibox search labels.
  - **Smart Omnibox, Pull-to-Refresh & Swipe Tabs:** Instant local bookmark/history ranking paired with privacy-guarded live search suggestions (disabled in Private tabs), gesture pull-to-refresh, horizontal address-bar swipe to switch neighbor tabs, optional **Bottom Address Bar**, **Page Text Zoom (75%–200%)**, and **Granular Clear Browsing Data** (history, cache, cookies, saved session, per-site settings).
  - **Undo Close Tab, Session Restore, Per-Site Settings & Print/Save PDF:** Restore recently closed normal tabs, automatically reopen normal tabs across launches (Private tabs strictly excluded), pin Desktop Mode or disable JavaScript per domain, and print/save web pages as PDF.
- **`yt-dlp` Subtitle Downloader (`.srt`) & Long-Press `<video>` Menu:** Select and save standalone or bundled `.srt` subtitles directly from the video extractor, and long-press HTML5 `<video>` elements in Speed Browser to download or copy the video link.
- **Local ZIP Extractor, Pre-Download Checksum Auto-Verify & Room v13:** Extract downloaded local ZIP archives safely (Zip Slip & Zip Bomb protected) into the target folder, and supply an expected MD5/SHA-256 checksum before starting a download for automatic post-download integrity verification (Room schema v13).
- **Backup v2 (42 Settings + Domain Rules), Preview Share & QS Tile Smart Resume:** Full JSON Backup/Restore v2 covering all 42 settings, bookmark folders, and per-domain download rules, one-tap sharing from the In-App File Preview, and **Smart Resume** on the Quick Settings Tile.

---

## Key Features

- **High-Speed Multi-Thread Engine**
  - **Zero-Merge Direct Positional Write** engine with **Dynamic Segment Splitting** (*work-stealing* across concurrent threads), **Auto-Refresh Expired Links** with `Range`/`Content-Length`/`ETag`/`Last-Modified` resume integrity validation, **Priority Queue (`High`/`Normal`/`Low`)**, **Per-Task Live Speed Cap**, **Per-Domain Download Rules**, **Smart Duplicate Guard**, **Collapsible Group Cards**, **Batch URL Queue & Queue Export/Import (`.json`/`.txt`)**, **Auto-Organize Subfolders**, and **Multi-Select Batch Actions**.
  - Built-in **Private DNS (DoH)** with SSRF protection, **Custom Proxy & Headers** (credentials encrypted with Android Keystore **AES-256-GCM**), global & **Scheduled Bandwidth Profiles** (including cross-midnight windows), **WorkManager Download Scheduler** (start/stop time windows with *Wi-Fi only*, *charging*, and *battery not low* constraints), Wi-Fi only mode, and low-battery protection.
  - **Storage Access Framework (SAF)** custom download folder support, **Storage Breakdown Dashboard**, **Download Statistics** (Wi-Fi vs Cellular), and built-in **SHA-256/MD5 Checksum Verification** (manual & pre-download auto-verify).
- **Built-in Video, Photo & Carousel Downloader (1,000+ Sites)**
  - Powered by **`yt-dlp`** with an embedded 16KB-aligned Python & QuickJS-NG runtime, warm worker caching, **Universal Speed Browser → `yt-dlp` Cookie Sync** & Netscape `cookies.txt` import, **`.srt` Subtitle Downloader**, smart link routing (including `pin.it`, `/share/r/`, and `fb.watch`), fast YouTube *flat-playlist* picker with selective batch downloads, 1-click **Audio Only** native **M4A/Opus** extraction (zero FFmpeg), 1-click TikTok downloads (unified session handoff + automatic silent fallback), and native `MediaMuxer` paired HD video + audio MP4 merging.
  - Native multi-slide gallery picker for **TikTok Photo Mode** slideshows, **Instagram** photo or mixed photo + video carousels, **Pinterest** Image Pins, and **X (Twitter)** photo tweets—complete with batch selection, original-resolution fallback, numbered filenames, optional TikTok background audio (MP3), context-aware Photo/Media/Video UI, and plain-language error sanitization.
- **HLS, MPEG-DASH & Subtitle Downloader**
  - **In-Process Media3 Turbo Remux** for HLS (`.m3u8`) and MPEG-DASH (`.mpd`) streams with resolution selection, dual-track video + audio MP4 muxing, AES-128 decryption, adaptive HTTP 429 backoff, and Smart Trim.
  - **Subtitle** grabber and automatic `.vtt -> .srt` converter alongside media downloads.
- **Remote ZIP Peek, Local ZIP Extractor & In-App Universal File Preview**
  - Inspect directory listings and extract individual files from remote ZIP/ZIP64 archives over HTTP Range requests without downloading the entire archive, or extract downloaded **local ZIP archives** directly with Zip Slip/Zip Bomb protection.
  - Preview and share downloaded files directly in-app: **Media3 ExoPlayer** video/audio player, pinch-to-zoom image viewer, native **`PdfRenderer`** document viewer, 256 KB text/code/subtitle viewer, and local ZIP archive inspector.
- **Built-in Speed Browser**
  - 4-layer AdBlocker with **Custom AdBlock** rules, updatable **AdGuard DNS / OISD Small** filter lists, **ServiceWorkerControllerCompat** interception, cross-origin anti-popunder, overlay defuser, and 1st-tap link recovery.
  - Slim Chrome/Firefox-style toolbars (with optional **Bottom Address Bar**), **Quick Search Engine Switcher** (6 presets + custom HTTPS URL), **Smart Omnibox** (local bookmarks/history + privacy-guarded live suggestions), **Pull-to-Refresh**, **Swipe Address Bar Tab Switching**, **Page Text Zoom (75%–200%)**, **Undo Close Tab**, **Session Restore**, **Per-Site Desktop/JS Settings**, **Print/Save to PDF**, and **Granular Clear Browsing Data**.
  - **2-column Visual Tab Switcher** with page thumbnails, Normal vs Private tab separation, LRU-bounded WebView memory pool, tab search, swipe-to-close, drag-and-drop reordering, **Bookmark Folders** (with search & JSON Backup/Restore), and **Smart Clipboard Link Detector**.
  - Upgraded **iframe Media Grabber** (`ISO`, `ZIP`, `APK`, `PDF`, audio, video, subtitles, HLS & MPEG-DASH streams), **Long-Press `<video>` Context Menu**, Multi-Profile Private Mode, aligned native WebView headers/hints, and one-tap **Auto-refresh** (Smart Re-Auth).
- **Modern Android Experience**
  - Material 3 design with Light, Dark, and **AMOLED Black** themes, floating **`3 + 1` bottom navigation dock**, **Home Screen Widget**, **Quick Settings Tile** (with **Smart Resume**), 3-step Quick-Start Guide, theme-aware **About** screen, and Predictive Back gestures.
  - System **Share Sheet** integration for instant link capture, **Backup/Restore v2** (42 settings, bookmark folders & per-domain download rules), and plain-language English & Indonesian localization.
  - Built-in **In-App Update** via GitHub Releases with reliable notification delivery, Markdown release notes, direct APK download, and **SHA-256 + signing certificate verification**.

---

## Screenshots

<p align="center">
  <img src="docs/screenshots/showcase-downloads.png" width="31%" alt="Blazing Downloads — Multi-Thread Engine" />
  &nbsp;
  <img src="docs/screenshots/showcase-browser.png" width="31%" alt="Speed Browser — Ad-Free Browsing" />
  &nbsp;
  <img src="docs/screenshots/showcase-media-grabber.png" width="31%" alt="Media & Video Grabber — Auto Media Sniffer" />
</p>

---

## Tech Stack & Requirements

- **Minimum SDK:** Android 10 (API 29)
- **Target / Compile SDK:** API 37
- **Build Tools:** Android Gradle Plugin 9.5.3, Gradle 9.6.0, JDK 17+ (JDK 21 recommended)
- **Language & Concurrency:** Kotlin 2.2.10, Kotlinx Coroutines 1.11.0
- **UI:** Jetpack Compose (BOM `2026.02.01`), Material 3, AndroidX Core Splashscreen
- **Networking & Browser:** OkHttp 4.12.0, AndroidX WebKit 1.18.0
- **Media:** Jetpack Media3 1.11.1 (Transformer & ExoPlayer HLS)
- **Persistence, Storage & Background:** AndroidX Room 2.8.5 (KSP), DataStore Preferences 1.3.0, DocumentFile 1.1.0, WorkManager 2.12.0
- **Optimization:** R8 Full Mode enabled for release builds

---

## Building from Source

Clone the repository and run the Gradle tasks from the project root:

```bash
git clone https://github.com/ayiara/speed-download-manager.git
cd speed-download-manager

# Build debug APK
./gradlew :app:assembleDebug

# Run unit tests
./gradlew :app:testDebugUnitTest

# Run Android Lint checks
./gradlew :app:lintDebug
```

On Windows PowerShell, use `.\gradlew.bat` instead of `./gradlew`.

---

## Roadmap

### v2.0
- BitTorrent / Magnet link download engine support

---

## Contributing

Contributions, bug reports, and feature suggestions are welcome! Please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request.

## License & Author

Licensed under the [MIT License](LICENSE). See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) for third-party open-source licenses and attributions.

Created and maintained by **[Ayiara](https://github.com/ayiara)**.
