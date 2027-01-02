# Speed Download Manager

<p>
  <a href="README.md">🇬🇧 English</a> · <strong>🇮🇩 Bahasa Indonesia</strong>
</p>

Pengelola unduhan (*download manager*) dan peramban media bawaan (*built-in browser*) yang cepat, modern, dan *open-source* untuk Android — dibangun dengan **Kotlin** dan **Jetpack Compose (Material 3)**. Dirancang untuk unduhan multi-koneksi berkecepatan tinggi, penangkapan video & audio HLS/MPEG-DASH, intip arsip ZIP jarak jauh, serta pengalaman menjelajah yang bersih tanpa iklan.

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![GitHub Release](https://img.shields.io/badge/Release-v1.6.0-blue?logo=github)](https://github.com/ayiara/speed-download-manager/releases)
[![Android CI](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml/badge.svg)](https://github.com/ayiara/speed-download-manager/actions/workflows/android.yml)

<p align="center">
  <img src="docs/screenshots/showcase-hero.png" width="100%" alt="Speed Download Manager — Tampilan Dark AMOLED" />
</p>

---

## Yang Baru di v1.6.0

- **Upgrade Speed Browser Pro & Experience:**
  - **Bilah Atas/Bawah Ramping Ala Chrome/Firefox & Quick Search Engine Switcher:** Proporsi bilah alamat `40.dp`, bilah bawah `48.dp`, dan Omnibox fokus `44.dp` yang lebih lega — dilengkapi chip **Quick Search Engine Switcher** (Google, DuckDuckGo, Bing, Brave Search, Startpage, Ecosia, serta URL Kustom HTTPS tervalidasi) dan label pencarian Omnibox dinamis.
  - **Smart Omnibox, Tarik untuk Muat Ulang & Geser Bilah Alamat:** Saran markah & riwayat lokal instan dipadukan saran pencarian langsung yang menjaga privasi (nonaktif di tab Privat), gestur tarik untuk memuat ulang, geser bilah alamat untuk berpindah tab sebelahnya, opsi **Bilah Alamat di Bawah**, **Zoom Teks Halaman (75%–200%)**, serta **Hapus Data Penjelajahan Granular** (riwayat, cache, cookie, sesi tab tersimpan, pengaturan per situs).
  - **Undo Close Tab, Session Restore, Pengaturan Per-Situs & Cetak/Simpan PDF:** Buka kembali tab normal yang baru ditutup, pulihkan tab normal otomatis antar sesi (tab Privat tidak pernah disimpan), sematkan Mode Desktop atau nonaktifkan JavaScript per domain, serta cetak/simpan halaman web sebagai PDF.
- **Pengunduh Subtitle `yt-dlp` (`.srt`) & Menu Tekan Lama `<video>`:** Pilih dan simpan subtitle `.srt` mandiri atau otomatis bersama video dari ekstraktor, serta tekan lama elemen `<video>` HTML5 di Speed Browser untuk mengunduh via SDM atau menyalin tautannya.
- **Ekstraktor ZIP Lokal, Auto-Verify Checksum Pra-Unduhan & Room v13:** Ekstrak arsip ZIP hasil unduhan secara lokal (dengan perlindungan *Zip Slip* & *Zip Bomb*), serta masukkan checksum MD5/SHA-256 yang diharapkan sebelum unduhan dimulai untuk verifikasi integritas otomatis setelah selesai (skema Room v13).
- **Backup v2 (42 Pengaturan + Aturan Domain), Bagikan dari Pratinjau & Smart Resume QS Tile:** Cadangkan/Pulihkan JSON v2 lengkap mencakup 42 pengaturan, folder bookmark, dan aturan unduhan per-domain, tombol **Bagikan** sekali ketuk di Pratinjau File, serta **Smart Resume** pada Quick Settings Tile.

---

## Fitur Utama

- **Mesin Unduhan Multi-Koneksi Berkecepatan Tinggi**
  - Mesin **Zero-Merge Direct Positional Write** dengan **Dynamic Segment Splitting** (*work-stealing* di banyak koneksi paralel), **Auto-Refresh Expired Link** beserta validasi integritas lanjutkan `Range`/`Content-Length`/`ETag`/`Last-Modified`, **Priority Queue (`Tinggi`/`Normal`/`Rendah`)**, **Batas Kecepatan Live per Tugas**, **Aturan Unduhan Per-Domain**, **Smart Duplicate Guard**, **Kartu Grup Lipat (Collapsible Group Cards)**, **Batch URL Queue & Ekspor/Impor Antrean (`.json`/`.txt`)**, **Auto-Organize Subfolder**, dan **Multi-Select (Aksi Massal)**.
  - Dilengkapi **DNS Pribadi (DoH)** dengan perlindungan SSRF, **Proxy & Header Kustom** (kredensial terenkripsi Android Keystore **AES-256-GCM**), pembatas kecepatan global & **Profil Batas Kecepatan Terjadwal** (termasuk lintas tengah malam), **Download Scheduler (`WorkManager`)** (jendela mulai/berhenti dengan syarat *khusus Wi-Fi*, *mengisi daya*, dan *baterai tidak lemah*), mode khusus Wi-Fi, dan perlindungan baterai lemah.
  - Dukungan folder unduhan kustom **Storage Access Framework (SAF)**, **Dasbor Rincian Penyimpanan**, **Statistik Unduhan** (Wi-Fi vs Seluler), serta **Verifikasi Checksum SHA-256/MD5** bawaan (manual & auto-verifikasi pra-unduhan).
- **Pengunduh Video, Foto & Karosel Bawaan (1.000+ Situs)**
  - Didukung oleh **`yt-dlp`** dengan runtime Python & QuickJS-NG 16KB-aligned tertanam, *warm worker caching*, **Universal Speed Browser → `yt-dlp` Cookie Sync** & impor `cookies.txt` (Netscape), **Pengunduh Subtitle `.srt`**, perutean tautan pintar (termasuk `pin.it`, `/share/r/`, dan `fb.watch`), pemilih *flat-playlist* YouTube cepat dengan unduhan massal selektif, ekstraksi 1-klik **Audio Only** format native **M4A/Opus** (tanpa FFmpeg), unduhan TikTok 1-klik (penyerahan sesi terpadu + *fallback* senyap otomatis), serta penggabungan video HD + audio MP4 secara lokal lewat `MediaMuxer`.
  - Pemilih galeri multi-slide bawaan untuk slideshow **TikTok Photo Mode**, foto atau karosel campuran foto + video **Instagram**, Image Pin **Pinterest**, serta Photo Tweet **X (Twitter)**—lengkap dengan pilih massal, *fallback* resolusi asli, penamaan file bernomor, audio latar TikTok (MP3) opsional, UI ekstraktor adaptif Foto/Media/Video, dan pesan galat ramah pengguna.
- **Pengunduh HLS, MPEG-DASH & Subtitel**
  - **In-Process Media3 Turbo Remux** untuk video streaming HLS (`.m3u8`) dan MPEG-DASH (`.mpd`) dengan pilihan kualitas, penggabungan trek video + audio ke MP4, dekripsi AES-128, *backoff* adaptif HTTP 429, dan *Smart Trim*.
  - Penangkap **Subtitel** serta konversi otomatis `.vtt -> .srt` bersamaan dengan unduhan media.
- **Intip ZIP Jarak Jauh, Ekstraktor ZIP Lokal & Pratinjau File Universal Dalam Aplikasi**
  - Lihat daftar isi dan ekstrak file tertentu langsung dari arsip ZIP/ZIP64 di server melalui permintaan *HTTP Range* tanpa perlu mengunduh seluruh arsip, atau ekstrak **arsip ZIP lokal** secara aman dengan perlindungan *Zip Slip* & *Zip Bomb*.
  - Pratinjau dan bagikan file unduhan langsung di aplikasi: pemutar video/audio **Media3 ExoPlayer**, penampil gambar *pinch-zoom*, penampil PDF native **`PdfRenderer`**, penampil teks/kode/subtitel hingga 256 KB, serta inspeksi isi arsip ZIP lokal.
- **Speed Browser Bawaan**
  - **AdBlocker 4 lapis** dengan aturan **AdBlock Kustom**, daftar filter **AdGuard DNS / OISD Small** yang dapat diperbarui, intersepsi **ServiceWorkerControllerCompat**, anti-popunder lintas domain, penghapus overlay tak terlihat, dan pemulihan ketukan pertama (*1st-tap link recovery*).
  - Bilah atas/bawah ramping bergaya Chrome/Firefox (dengan opsi **Bilah Alamat di Bawah**), **Quick Search Engine Switcher** (6 preset + URL HTTPS kustom), **Smart Omnibox** (markah/riwayat lokal + saran pencarian langsung ramah privasi), **Tarik untuk Muat Ulang**, **Geser Bilah Alamat untuk Pindah Tab**, **Zoom Teks Halaman (75%–200%)**, **Undo Close Tab**, **Session Restore**, **Pengaturan Per-Situs (Desktop/JS)**, **Cetak/Simpan ke PDF**, serta **Hapus Data Penjelajahan Granular**.
  - **Pengalih Tab Visual 2 kolom** bergaya Chrome/Firefox dengan pratinjau halaman, pemisahan tab Normal vs Privat, *WebView pool* LRU hemat memori, pencarian tab, geser untuk menutup, atur ulang urutan lewat *drag-and-drop*, **Folder Bookmark** (pencarian & Cadangkan/Pulihkan JSON), serta **Detektor Tautan Clipboard Pintar**.
  - **Penangkap Media & File** lintas iframe (`ISO`, `ZIP`, `APK`, `PDF`, audio, video, subtitel, streaming HLS & MPEG-DASH), **Menu Tekan Lama `<video>`**, Mode Privat Multi-Profil, serta **Perbarui Otomatis** (*Smart Re-Auth*) sekali ketuk.
- **Pengalaman Android Modern**
  - Desain Material 3 dengan tema Terang, Gelap, dan **Hitam AMOLED**, bilah navigasi mengambang **`3 + 1`**, **Widget Layar Beranda**, **Quick Settings Tile** (dengan **Smart Resume**), Panduan Cepat 3 langkah, halaman **Tentang** adaptif tema, serta gestur *Predictive Back*.
  - Integrasi menu **Bagikan (Share Sheet)** sistem untuk menangkap tautan secara instan, **Cadangkan & Pulihkan v2** (42 pengaturan, folder bookmark & aturan unduhan per-domain), serta dukungan penuh Bahasa Indonesia & Inggris yang mudah dipahami.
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
