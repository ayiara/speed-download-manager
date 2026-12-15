# Speed Download Manager

A fast, modern, open-source Android download manager and built-in media browser crafted with **Kotlin** and **Jetpack Compose (Material 3)**. Designed for high-throughput multi-threaded downloads, HLS/MPEG-DASH video & audio capture, remote ZIP inspection, and a clean ad-free browsing experience.

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![GitHub Release](https://img.shields.io/github/v/release/ayiara/speed-download-manager?label=Release)](https://github.com/ayiara/speed-download-manager/releases)
[![Android CI](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml/badge.svg)](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml)

---

## Key Features

- **High-Speed Multi-Thread Engine**
  - Dynamic chunk work-stealing across concurrent threads with automatic pause/resume, **Auto-Categorize**, and **Batch URL Import**.
  - **Custom Proxy & Headers** configuration, global bandwidth limiter, scheduled downloads via WorkManager, Wi-Fi only mode, and low-battery protection.
  - **Storage Access Framework (SAF)** custom download folder support and built-in SHA-256/MD5 checksum verification.
- **HLS, MPEG-DASH & Subtitle Downloader**
  - **In-Process Media3 Turbo Remux** for HLS (`.m3u8`) and MPEG-DASH (`.mpd`) streams with resolution selection, dual-track video + audio MP4 muxing, AES-128 decryption, and Smart Trim.
  - **Subtitle** grabber and automatic `.vtt -> .srt` converter alongside media downloads.
- **Remote ZIP Peek**
  - Inspect directory listings and extract individual files from remote ZIP/ZIP64 archives over HTTP Range requests without downloading the entire archive.
- **Built-in Speed Browser**
  - 4-layer AdBlocker with **Custom AdBlock** rules, **ServiceWorkerControllerCompat** request interception, and smart popup blocking.
  - Upgraded **iframe Media Grabber** (`ISO`, `ZIP`, `APK`, `PDF`, audio, video, subtitles, HLS & MPEG-DASH streams) and Multi-Profile Private Mode.
  - Dynamic native WebView User-Agent handling and one-tap **Smart Re-Auth** to refresh expired download links.
- **Modern Android Experience**
  - Material 3 design with Light, Dark, and **AMOLED Black** themes, Floating Pill Navigation Bar, and Predictive Back gestures.
  - System **Share Sheet** integration for instant link capture, **JSON Backup/Restore** for settings and bookmarks, and full English & Indonesian localization.
  - Built-in **In-App Update** via GitHub Releases with release notes and direct APK download.

---

## Screenshots

| Downloads | Speed Browser | Media & File Grabber |
| :---: | :---: | :---: |
| <img src="docs/screenshots/downloads.jpg" width="240" alt="Downloads" /> | <img src="docs/screenshots/browser.jpg" width="240" alt="Speed Browser" /> | <img src="docs/screenshots/media-grabber.jpg" width="240" alt="Media & File Grabber" /> |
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

Licensed under the [MIT License](LICENSE).

Created and maintained by **[Ayiara](https://github.com/ayiara)**.
