# Speed Download Manager

<p>
  <a href="README.md">🇬🇧 English</a> · <strong>🇮🇩 Bahasa Indonesia</strong>
</p>

Pengelola unduhan (*download manager*) dan peramban media bawaan (*built-in browser*) yang cepat, modern, dan *open-source* untuk Android — dibangun dengan **Kotlin** dan **Jetpack Compose (Material 3)**. Dirancang untuk unduhan multi-koneksi berkecepatan tinggi, penangkapan video & audio HLS/MPEG-DASH, intip arsip ZIP jarak jauh, serta pengalaman menjelajah yang bersih tanpa iklan.

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![GitHub Release](https://img.shields.io/badge/Release-v1.5.0-blue?logo=github)](https://github.com/ayiara/speed-download-manager/releases)
[![Android CI](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml/badge.svg)](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml)

<p align="center">
  <img src="docs/screenshots/showcase-hero.png" width="100%" alt="Speed Download Manager — Tampilan Dark AMOLED" />
</p>

---

## Yang Baru di v1.5.0

- **Reliabilitas Notifikasi Auto-Update:** Memperbaiki *race condition* izin notifikasi Android 13+ (API 33+), menghilangkan *cooldown lockout* setelah izin diberikan, menambahkan pembuatan channel notifikasi lebih awal (*eager channel*), serta sinkronisasi ulang di `ON_RESUME`.
- **Universal Speed Browser → `yt-dlp` Cookie Sync, Impor `cookies.txt` & Aturan Per-Domain (Room v12):** Teruskan sesi login Speed Browser atau file `cookies.txt` (format Netscape) terimpor secara otomatis ke `yt-dlp` (dengan pembersihan salinan sementara), plus **Per-Domain Download Rules** (aturan jumlah koneksi, batas kecepatan, subfolder, header kustom, dan sinkronisasi cookie per domain/wildcard).
- **Priority Queue, Per-Task Live Speed Cap & Scheduled Bandwidth Profile:** Atur prioritas antrean (**Tinggi / Normal / Rendah**), batasi kecepatan tugas aktif secara langsung (*live*) tanpa mengulang, serta atur **Profil Batas Kecepatan Terjadwal** (termasuk lintas tengah malam).
- **Pratinjau File Universal Dalam Aplikasi, Home Screen Widget & Quick Settings Tile:** Buka dan pratinjau hasil unduhan langsung di dalam aplikasi — pemutar video/audio **Media3 ExoPlayer**, penampil gambar *pinch-zoom*, penampil PDF native **`PdfRenderer`**, penampil teks/kode/subtitel (hingga 256 KB), dan penampil arsip ZIP lokal — lengkap dengan **Widget Layar Beranda** dan **Quick Settings Tile**.
- **Peningkatan Speed Browser:** Kelola situs favorit lebih rapi dengan **Folder Bookmark** (pencarian + Cadangkan/Pulihkan JSON) dan tangkap tautan salinan lebih cepat lewat **Detektor Tautan Clipboard Pintar**.
- **Penyimpanan & Manajemen Antrean Pintar:** Dilengkapi **Smart Duplicate Guard**, **Dasbor Rincian Penyimpanan**, **Statistik Unduhan** (Wi-Fi vs Seluler), serta **Ekspor/Impor Antrean (`.json` / `.txt`)**.

---

## Fitur Utama

- **Mesin Unduhan Multi-Koneksi Berkecepatan Tinggi**
  - Mesin **Zero-Merge Direct Positional Write** dengan **Dynamic Segment Splitting** (*work-stealing* di banyak koneksi paralel), **Auto-Refresh Expired Link** beserta validasi integritas lanjutkan `Range`/`Content-Length`/`ETag`/`Last-Modified`, **Priority Queue (`Tinggi`/`Normal`/`Rendah`)**, **Batas Kecepatan Live per Tugas**, **Aturan Unduhan Per-Domain**, **Smart Duplicate Guard**, **Kartu Grup Lipat (Collapsible Group Cards)**, **Batch URL Queue & Ekspor/Impor Antrean (`.json`/`.txt`)**, **Auto-Organize Subfolder**, dan **Multi-Select (Aksi Massal)**.
  - Dilengkapi **DNS Pribadi (DoH)** dengan perlindungan SSRF, **Proxy & Header Kustom** (kredensial terenkripsi Android Keystore **AES-256-GCM**), pembatas kecepatan global & **Profil Batas Kecepatan Terjadwal** (termasuk lintas tengah malam), **Download Scheduler (`WorkManager`)** (jendela mulai/berhenti dengan syarat *khusus Wi-Fi*, *mengisi daya*, dan *baterai tidak lemah*), mode khusus Wi-Fi, dan perlindungan baterai lemah.
  - Dukungan folder unduhan kustom **Storage Access Framework (SAF)**, **Dasbor Rincian Penyimpanan**, **Statistik Unduhan** (Wi-Fi vs Seluler), serta verifikasi checksum SHA-256/MD5 bawaan.
- **Pengunduh Video, Foto & Karosel Bawaan (1.000+ Situs)**
  - Didukung oleh **`yt-dlp`** dengan runtime Python & QuickJS-NG 16KB-aligned tertanam, *warm worker caching*, **Universal Speed Browser → `yt-dlp` Cookie Sync** & impor `cookies.txt` (Netscape), perutean tautan pintar (termasuk `pin.it`, `/share/r/`, dan `fb.watch`), pemilih *flat-playlist* YouTube cepat dengan unduhan massal selektif, ekstraksi 1-klik **Audio Only** format native **M4A/Opus** (tanpa FFmpeg), unduhan TikTok 1-klik (penyerahan sesi terpadu + *fallback* senyap otomatis), serta penggabungan video HD + audio MP4 secara lokal lewat `MediaMuxer`.
  - Pemilih galeri multi-slide bawaan untuk slideshow **TikTok Photo Mode**, foto atau karosel campuran foto + video **Instagram**, Image Pin **Pinterest**, serta Photo Tweet **X (Twitter)**—lengkap dengan pilih massal, *fallback* resolusi asli, penamaan file bernomor, audio latar TikTok (MP3) opsional, UI ekstraktor adaptif Foto/Media/Video, dan pesan galat ramah pengguna.
- **Pengunduh HLS, MPEG-DASH & Subtitel**
  - **In-Process Media3 Turbo Remux** untuk video streaming HLS (`.m3u8`) dan MPEG-DASH (`.mpd`) dengan pilihan kualitas, penggabungan trek video + audio ke MP4, dekripsi AES-128, *backoff* adaptif HTTP 429, dan *Smart Trim*.
  - Penangkap **Subtitel** serta konversi otomatis `.vtt -> .srt` bersamaan dengan unduhan media.
- **Intip Isi ZIP Jarak Jauh & Pratinjau File Universal Dalam Aplikasi**
  - Lihat daftar isi dan ekstrak file tertentu langsung dari arsip ZIP/ZIP64 di server melalui permintaan *HTTP Range* tanpa perlu mengunduh seluruh arsip.
  - Pratinjau file unduhan langsung di aplikasi: pemutar video/audio **Media3 ExoPlayer**, penampil gambar *pinch-zoom*, penampil PDF native **`PdfRenderer`**, penampil teks/kode/subtitel hingga 256 KB, serta inspeksi isi arsip ZIP lokal.
- **Speed Browser Bawaan**
  - **AdBlocker 4 lapis** dengan aturan **AdBlock Kustom**, daftar filter **AdGuard DNS / OISD Small** yang dapat diperbarui, intersepsi **ServiceWorkerControllerCompat**, anti-popunder lintas domain, penghapus overlay tak terlihat, dan pemulihan ketukan pertama (*1st-tap link recovery*).
  - **Pengalih Tab Visual 2 kolom** bergaya Chrome/Firefox dengan pratinjau halaman, pemisahan tab Normal vs Privat, *WebView pool* LRU hemat memori, pencarian tab, geser untuk menutup, atur ulang urutan lewat *drag-and-drop*, **Folder Bookmark** (pencarian & Cadangkan/Pulihkan JSON), serta **Detektor Tautan Clipboard Pintar**.
  - **Penangkap Media & File** lintas iframe (`ISO`, `ZIP`, `APK`, `PDF`, audio, video, subtitel, streaming HLS & MPEG-DASH), Mode Privat Multi-Profil, serta **Perbarui Otomatis** (*Smart Re-Auth*) sekali ketuk.
- **Pengalaman Android Modern**
  - Desain Material 3 dengan tema Terang, Gelap, dan **Hitam AMOLED**, bilah navigasi mengambang **`3 + 1`**, **Widget Layar Beranda**, **Quick Settings Tile**, Panduan Cepat 3 langkah, halaman **Tentang** adaptif tema, serta gestur *Predictive Back*.
  - Integrasi menu **Bagikan (Share Sheet)** sistem untuk menangkap tautan secara instan, **Cadangkan & Pulihkan** untuk pengaturan dan folder bookmark, serta dukungan penuh Bahasa Indonesia & Inggris yang mudah dipahami.
  - **Pembaruan Dalam Aplikasi** bawaan via GitHub Releases dengan pengiriman notifikasi andal, catatan rilis Markdown, unduhan APK langsung, serta verifikasi **SHA-256 + sertifikat penanda tangan**.

---

## Tangkapan Layar

<p align="center">
  <img src="docs/screenshots/showcase-downloads.png" width="31%" alt="Blazing Downloads — Mesin Multi-Koneksi" />
  &nbsp;
  <img src="docs/screenshots/showcase-browser.png" width="31%" alt="Speed Browser — Jelajah Tanpa Iklan" />
  &nbsp;
  <img src="docs/screenshots/showcase-media-grabber.png" width="31%" alt="Media & Video Grabber — Deteksi Media Otomatis" />
</p>

---

## Teknologi & Persyaratan

- **Minimum SDK:** Android 10 (API 29)
- **Target / Compile SDK:** API 37
- **Build Tools:** Android Gradle Plugin 9.5.3, Gradle 9.6.0, JDK 17+ (disarankan JDK 21)
- **Bahasa & Konkurensi:** Kotlin 2.2.10, Kotlinx Coroutines 1.11.0
- **Antarmuka (UI):** Jetpack Compose (BOM `2026.02.01`), Material 3, AndroidX Core Splashscreen
- **Jaringan & Browser:** OkHttp 4.12.0, AndroidX WebKit 1.18.0
- **Media:** Jetpack Media3 1.11.1 (Transformer & ExoPlayer HLS)
- **Penyimpanan & Latar Belakang:** AndroidX Room 2.8.5 (KSP), DataStore Preferences 1.3.0, DocumentFile 1.1.0, WorkManager 2.12.0
- **Optimasi:** R8 Full Mode aktif untuk build rilis

---

## Membangun dari Kode Sumber

Clone repositori ini lalu jalankan perintah Gradle dari folder utama proyek:

```bash
git clone https://github.com/ayiara/speed-download-manager.git
cd speed-download-manager

# Build APK debug
./gradlew :app:assembleDebug

# Jalankan unit test
./gradlew :app:testDebugUnitTest

# Jalankan pemeriksaan Android Lint
./gradlew :app:lintDebug
```

Di Windows PowerShell, gunakan `.\gradlew.bat` sebagai pengganti `./gradlew`.

---

## Rencana Pengembangan (Roadmap)

### v2.0
- Dukungan mesin unduhan BitTorrent / tautan Magnet

---

## Berkontribusi

Kontribusi, laporan bug, dan saran fitur sangat disambut! Silakan baca [CONTRIBUTING.md](CONTRIBUTING.md) sebelum membuka *pull request*.

## Lisensi & Pembuat

Dirilis di bawah [Lisensi MIT](LICENSE). Lihat [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) untuk daftar lengkap lisensi dan atribusi komponen sumber terbuka pihak ketiga.

Dibuat dan dikelola oleh **[Ayiara](https://github.com/ayiara)**.
