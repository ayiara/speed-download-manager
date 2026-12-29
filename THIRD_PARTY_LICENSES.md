# Third-Party Open-Source Licenses

Speed Download Manager is licensed under the [MIT License](LICENSE). All bundled runtime dependencies and optional on-demand components listed below have been audited for **100% MIT compatibility** (no GPL/LGPL libraries or FFmpeg binaries are bundled in the release APK).

This inventory matches the **Open-source licenses** screen in **Settings → About** (`OPEN_SOURCE_LIBRARIES`).

---

## Runtime & Bundled Components

| Component | Author / Maintainer | License | Repository / Reference |
| --- | --- | --- | --- |
| **Kotlin & Kotlinx Coroutines** | JetBrains s.r.o. | Apache License 2.0 (`Apache-2.0`) | https://github.com/JetBrains/kotlin · https://github.com/Kotlin/kotlinx.coroutines |
| **Jetpack Compose & Material 3** | Google / Android Open Source Project | Apache License 2.0 (`Apache-2.0`) | https://developer.android.com/jetpack/compose |
| **AndroidX Core, Activity, Lifecycle & Splashscreen** | Google / Android Open Source Project | Apache License 2.0 (`Apache-2.0`) | https://developer.android.com/jetpack/androidx |
| **AndroidX Room** | Google / Android Open Source Project | Apache License 2.0 (`Apache-2.0`) | https://developer.android.com/jetpack/androidx/releases/room |
| **AndroidX DataStore & DocumentFile** | Google / Android Open Source Project | Apache License 2.0 (`Apache-2.0`) | https://developer.android.com/jetpack/androidx/releases/datastore |
| **AndroidX WorkManager** | Google / Android Open Source Project | Apache License 2.0 (`Apache-2.0`) | https://developer.android.com/jetpack/androidx/releases/work |
| **AndroidX WebKit** | Google / Android Open Source Project | Apache License 2.0 (`Apache-2.0`) | https://developer.android.com/jetpack/androidx/releases/webkit |
| **Jetpack Media3 (Transformer & ExoPlayer HLS)** | Google / Android Open Source Project | Apache License 2.0 (`Apache-2.0`) | https://github.com/androidx/media |
| **OkHttp & Okio** | Square, Inc. | Apache License 2.0 (`Apache-2.0`) | https://github.com/square/okhttp · https://github.com/square/okio |
| **yt-dlp** *(on-demand Video Downloader plugin)* | yt-dlp contributors | The Unlicense (`Unlicense`) | https://github.com/yt-dlp/yt-dlp |
| **CPython (Python 3.14 Runtime & Stdlib)** | Python Software Foundation | PSF License 2.0 (`PSF-2.0`) | https://github.com/python/cpython |
| **QuickJS-NG** | QuickJS-NG Contributors / Fabrice Bellard & Charlie Gordon | MIT License (`MIT`) | https://github.com/quickjs-ng/quickjs |
| **OpenSSL (3.5)** *(bundled for CPython SSL/crypto)* | The OpenSSL Project | Apache License 2.0 (`Apache-2.0`) | https://github.com/openssl/openssl |
| **SQLite** *(bundled for CPython `sqlite3`)* | SQLite Contributors | Public Domain (`blessing`) | https://www.sqlite.org/copyright.html |
| **Speed Download Manager** | Ayiara | MIT License (`MIT`) | https://github.com/ayiara/speed-download-manager |

> **Note on CPython standard library native extensions:** The bundled `arm64-v8a` CPython runtime (`app/src/main/jniLibs/arm64-v8a/` & `app/src/main/assets/python/stdlib.zip`) includes standard permissive helper modules (`zlib` under the zlib License, `expat` under the MIT License, `bzip2` under the bzip2 BSD-style License, and `liblzma`/XZ under 0BSD/Public Domain). All are permissive and compatible with the MIT License.
>
> **Note on optional AdBlock filter lists:** Curated domain lists (AdGuard DNS Filter, OISD Small) are **not** bundled inside the APK; they are optionally fetched on demand by the user into app-private storage.

---

## License Notices & References

### The Unlicense (`Unlicense`)
Applies to: **yt-dlp** (`yt-dlp contributors`, downloaded on demand when the user enables Video Downloader).

- yt-dlp is released into the public domain under The Unlicense, waiving copyright and allowing free use, modification, and redistribution without restriction, provided "as is" without warranty.
- Full license text: https://github.com/yt-dlp/yt-dlp/blob/master/LICENSE · https://unlicense.org/

### Python Software Foundation License Version 2 (`PSF-2.0`)
Applies to: **CPython (Python 3.14 Runtime & Standard Library)** (`Copyright © 2001–2026 Python Software Foundation. All Rights Reserved.`).

- Grants a nonexclusive, royalty-free, worldwide license to reproduce, analyze, test, perform, display, prepare derivative works of, distribute, and otherwise use Python alone or in derivative versions, provided the PSF copyright notice and license terms are retained and changes are noted where applicable, distributed on an "AS IS" basis without warranty.
- Full license text: https://docs.python.org/3/license.html · https://github.com/python/cpython/blob/main/LICENSE

### Apache License, Version 2.0 (`Apache-2.0`)
Applies to: **Kotlin & Kotlinx Coroutines**, **Jetpack Compose & Material 3**, **AndroidX (Core, Activity, Lifecycle, Splashscreen, Room, DataStore, DocumentFile, WorkManager, WebKit)**, **Jetpack Media3**, **OkHttp & Okio**, and **OpenSSL 3.5**.

- Licensed under the Apache License, Version 2.0. You may not use these components except in compliance with the License. Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
- Full license text: https://www.apache.org/licenses/LICENSE-2.0

### MIT License (`MIT`)
Applies to: **QuickJS-NG** (`Copyright © 2017–2021 Fabrice Bellard, Charlie Gordon, and QuickJS-NG Contributors`) and **Speed Download Manager** (`Copyright © Ayiara`).

- Permission is granted free of charge to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the software subject to retaining the copyright notice and permission notice, provided "AS IS" without warranty of any kind.
- Full license text: [LICENSE](LICENSE) · https://github.com/quickjs-ng/quickjs/blob/master/LICENSE

### Public Domain (`SQLite`)
Applies to: **SQLite** (`SQLite Contributors`, bundled as `libsqlite3_python.so` for CPython's `sqlite3` module).

- The authors of SQLite have disclaimed copyright to the source code and dedicated it to the public domain.
- Reference: https://www.sqlite.org/copyright.html
