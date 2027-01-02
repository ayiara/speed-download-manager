# Changelog

All notable changes to **Speed Download Manager** are documented in this file.

## [1.6.0] - Unreleased

### Added
- **Backup Schema v2 (42 Settings + Domain Rules), Preview Share & QS Tile Smart Resume**
  - Upgraded JSON Backup/Restore to schema v2 preserving all 42 settings, bookmark folders, and Per-Domain Download Rules with backward-compatible v1 import.
  - Added direct **Share** action inside the In-App Universal File Preview (`FileProvider` content URI).
  - Upgraded Quick Settings Tile with **Smart Resume** when downloads are paused.
- **Local ZIP Extractor, Pre-Download Expected Checksum Auto-Verify & Room v13**
  - Added local ZIP archive extraction directly from the Downloads detail sheet & ZIP previewer with Zip Slip path-traversal protection and Zip Bomb ratio/size safeguards.
  - Added optional **Expected Checksum (MD5 / SHA-256)** input when creating a download task, automatically verifying integrity upon completion and storing `expectedChecksum` / `checksumStatus` in **Room schema v13**.
- **Speed Browser Pro Upgrade**
  - **Undo Close Tab** (LIFO stack for closed normal tabs; Private tabs excluded).
  - **Session Restore** for open normal tabs across app restarts (Private tabs never persisted).
  - **Search Engine Selection & Custom Search URL** (Google, DuckDuckGo, Bing, Brave Search, Startpage, Ecosia, plus validated public `https://` URL templates containing `%s`).
  - **Per-Site Settings** (pin Desktop Mode and toggle JavaScript per domain from Site Shield).
  - **Print / Save Page as PDF** directly from the Speed Browser grid menu.
- **`yt-dlp` Subtitle Downloader (`.srt`) & Long-Press `<video>` Context Menu**
  - Select and save standalone `.srt` subtitles or auto-bundle `.srt` subtitles alongside `yt-dlp` video downloads (with automatic `.vtt -> .srt` conversion).
  - Added HTML5 `<video>` hit-test & long-press context menu in Speed Browser to download directly with SDM or copy the video link.
- **Speed Browser Experience Upgrade & UI Polish**
  - **Smart Omnibox** combining instant local bookmark/history ranking with privacy-guarded live search suggestions (disabled in Private tabs, for URL inputs, and for Startpage/Custom engines).
  - **Quick Search Engine Switcher** chip (`SearchEnginePickerChip`) with MIT-safe monogram badges (`G`, `D`, `B`, `Br`, `S`, `E`, globe icon for Custom) in both the New Tab address bar and focused Omnibox, plus dynamic engine-aware Omnibox fallback labels.
  - **Slim Chrome/Firefox-Proportioned Toolbars**: `40.dp` top address pill (`RoundedCornerShape(20.dp)`), `48.dp` bottom toolbar, and `44.dp` focused Omnibox input (`RoundedCornerShape(22.dp)`).
  - **Pull-to-Refresh**, **Horizontal Address Bar Tab Swiping** (strictly within the active privacy segment), optional **Bottom Address Bar**, **Page Text Zoom (75%–200%, 5% steps)**, and **Granular Clear Browsing Data** (history, cache, cookies, saved session, per-site settings).

## [1.5.0]

- Fixed Android 13+ (API 33+) auto-update notification permission race condition and cooldown lockout.
- Added Universal Speed Browser → `yt-dlp` Cookie Sync, Netscape `cookies.txt` import, and Per-Domain Download Rules (**Room v12**).
- Added Priority Queue (`High`/`Normal`/`Low`), per-task live speed cap, and Scheduled Bandwidth Profiles.
- Added In-App Universal File Preview (Media3 video/audio, pinch-zoom image, native `PdfRenderer`, text/code/subtitles, local ZIP inspector), Home Screen Widget, and Quick Settings Tile.
- Added Speed Browser Bookmark Folders, Smart Clipboard Link Detector, Smart Duplicate Guard, Storage Breakdown Dashboard, Download Statistics, and Queue Export/Import (`.json` / `.txt`).
