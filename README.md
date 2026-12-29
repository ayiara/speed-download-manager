# Speed Download Manager

<p>
  <strong>🇬🇧 English</strong> · <a href="README.id.md">🇮🇩 Bahasa Indonesia</a>
</p>

A fast, modern, open-source Android download manager and built-in media browser crafted with **Kotlin** and **Jetpack Compose (Material 3)**. Designed for high-throughput multi-threaded downloads, HLS/MPEG-DASH video & audio capture, remote ZIP inspection, and a clean ad-free browsing experience.

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![GitHub Release](https://img.shields.io/github/v/release/ayiara/speed-download-manager?label=Release)](https://github.com/ayiara/speed-download-manager/releases)
[![Android CI](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml/badge.svg)](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml)

<p align="center">
  <img src="docs/screenshots/showcase-hero.png" width="100%" alt="Speed Download Manager — Dark AMOLED Showcase" />
</p>

---

## What's New in v1.3.3

- **Multi-Select (Batch Actions) in Downloads:** Long-press any item to select multiple downloads at once with an adaptive action bar (*Pause, Resume, Retry, Share*, and *Delete* with an optional toggle to also remove exported files from storage).
- **X (Twitter), Facebook Reels & Pinterest Extractor Polish:** Full support for short/share links (`pin.it`, `/share/r/`, `fb.watch`), original-resolution photo gallery fallback for Pinterest Image Pins and X Photo Tweets (1–4+ images), and cleaner English & Indonesian error guidance.
- **Auto-Update Notifications ("Notify me of updates") Overhaul:** Dual-trigger check architecture (*foreground passive check* + periodic `WorkManager`), dedicated `App updates` notification channel, and release version deduplication.
- **Markdown Release Notes Formatting:** Cleaner rendered release notes inside the *Update available* dialog that hide technical SHA-256 checksum blocks from the UI while preserving full backend SHA-256 verification.
- **100% MIT-Compatible Open-Source License Audit:** Completed license inventory across the in-app **About** screen and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) covering `yt-dlp`, CPython 3.14, QuickJS-NG, OpenSSL 3.5, SQLite, and bundled AndroidX/Media3 libraries.

---

## Key Features

- **High-Speed Multi-Thread Engine**
  - **Zero-Merge Direct Positional Write** engine with dynamic chunk work-stealing across concurrent threads, `ETag`/`Last-Modified` resume integrity validation, automatic pause/resume, **Auto-Categorize**, **Batch Download**, and **Multi-Select Batch Actions**.
  - Built-in **Private DNS (DoH)** with SSRF protection, **Custom Proxy & Headers** (credentials encrypted with Android Keystore **AES-256-GCM**), global bandwidth limiter, scheduled downloads via WorkManager, Wi-Fi only mode, and low-battery protection.
  - **Storage Access Framework (SAF)** custom download folder support and built-in SHA-256/MD5 checksum verification.
- **Built-in Video, Photo & Carousel Downloader (1,000+ Sites)**
  - Powered by **`yt-dlp`** with an embedded 16KB-aligned Python & QuickJS-NG runtime, warm worker caching, smart link routing (including `pin.it`, `/share/r/`, and `fb.watch`), playlist batch selection, 1-click TikTok downloads (unified session handoff + automatic silent fallback), and native `MediaMuxer` paired HD video + audio MP4 merging.
  - Native multi-slide gallery picker for **TikTok Photo Mode** slideshows, **Instagram** photo or mixed photo + video carousels, **Pinterest** Image Pins, and **X (Twitter)** photo tweets—complete with batch selection, original-resolution fallback, numbered filenames, optional TikTok background audio (MP3), context-aware Photo/Media/Video UI, and plain-language error sanitization.
- **HLS, MPEG-DASH & Subtitle Downloader**
  - **In-Process Media3 Turbo Remux** for HLS (`.m3u8`) and MPEG-DASH (`.mpd`) streams with resolution selection, dual-track video + audio MP4 muxing, AES-128 decryption, adaptive HTTP 429 backoff, and Smart Trim.
  - **Subtitle** grabber and automatic `.vtt -> .srt` converter alongside media downloads.
- **Remote ZIP Peek**
  - Inspect directory listings and extract individual files from remote ZIP/ZIP64 archives over HTTP Range requests without downloading the entire archive.
- **Built-in Speed Browser**
  - 4-layer AdBlocker with **Custom AdBlock** rules, updatable **AdGuard DNS / OISD Small** filter lists, **ServiceWorkerControllerCompat** interception, cross-origin anti-popunder, overlay defuser, and 1st-tap link recovery.
  - Chrome/Firefox-style **2-column Visual Tab Switcher** with page thumbnails, Normal vs Private tab separation, LRU-bounded WebView memory pool, tab search, swipe-to-close, and drag-and-drop reordering.
  - Upgraded **iframe Media Grabber** (`ISO`, `ZIP`, `APK`, `PDF`, audio, video, subtitles, HLS & MPEG-DASH streams), Multi-Profile Private Mode, aligned native WebView headers/hints, and one-tap **Auto-refresh** (Smart Re-Auth).
- **Modern Android Experience**
  - Material 3 design with Light, Dark, and **AMOLED Black** themes, floating **`3 + 1` bottom navigation dock**, 3-step Quick-Start Guide, theme-aware **About** screen, and Predictive Back gestures.
  - System **Share Sheet** integration for instant link capture, **Backup/Restore** for settings and bookmarks, and plain-language English & Indonesian localization.
  - Built-in **In-App Update** via GitHub Releases with Markdown release notes, direct APK download, and **SHA-256 + signing certificate verification**.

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
