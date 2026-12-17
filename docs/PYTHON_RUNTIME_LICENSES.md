# Embedded Python & QuickJS-NG Runtime — Licenses, Provenance & Reproducibility

Speed Download Manager (`v1.3.0+`) embeds a lightweight, **100% MIT/PSF-compatible** `arm64-v8a` runtime (**zero GPLv3, zero LGPL, zero FFmpeg**) to execute the user-installed standalone `yt-dlp` script in an isolated child process.

All packaged native binaries in `app/src/main/jniLibs/arm64-v8a/` are verified for **Android 15/16 16 KB ELF page alignment** (`LOAD` segment `p_align >= 0x4000`) and W^X compliance (executed from `ApplicationInfo.nativeLibraryDir`).

---

## Bundled Components & Open-Source Licenses

| Component | Version | License | Upstream Source |
| :--- | :--- | :--- | :--- |
| **CPython (Android `aarch64-linux-android`)** | `3.14.11` | **PSF License Version 2** (Zero-Clause BSD / PSF-2.0) | `https://www.python.org/ftp/python/3.14.11/python-3.14.11-aarch64-linux-android.tar.gz` |
| **OpenSSL** (bundled by CPython Android as `libcrypto_python.so`, `libssl_python.so`) | Bundled with CPython 3.14.11 | **Apache License 2.0** | Built by official CPython Android release pipeline |
| **SQLite** (bundled by CPython Android as `libsqlite3_python.so`) | Bundled with CPython 3.14.11 | **Public Domain** | Built by official CPython Android release pipeline |
| **QuickJS-NG (`libqjs.so`)** | `v0.18.0` | **MIT License** | `https://github.com/quickjs-ng/quickjs/archive/refs/tags/v0.18.0.tar.gz` |
| **Mozilla CA Certificate Bundle (`cacert.pem`)** | `2026-12-03` | **MPL-2.0** | `https://curl.se/ca/cacert.pem` |
| **`libpython_exec.so` launcher** | SDM `v1.3.0` | **MIT License** | Compiled from minimal C wrapper calling `Py_BytesMain(argc, argv)` |

### User-Installed On-Demand Script (Not Bundled in APK)

| Component | Version | License | Official Download & Verification |
| :--- | :--- | :--- | :--- |
| **`yt-dlp` standalone zipimport** | Latest release (user-managed) | **The Unlicense** (Public Domain) | `https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp` verified strictly against `SHA2-256SUMS` |

---

## Verified Artifact Checksums (SHA-256)

### Upstream Source Archives
- `python-3.14.11-aarch64-linux-android.tar.gz` (`22,998,098` bytes):
  `7D4EE7897A964D7045A4F0938D19491583A5E747165D69AD25DFA038189E8AB4`
- `quickjs-ng-v0.18.0.tar.gz` (`910,210` bytes):
  `28BCD89AA3683FD2A946537E5CE3F11CC46B5CBF3383C7561AAEF3DF5FF9F1DD`

### Packaged App Artifacts
- `app/src/main/jniLibs/arm64-v8a/libpython_exec.so` (`4,856` bytes):
  `2835F3A700DAA2847A35FD8072DD74C527E8BE0BCECDD5AEB7AD15C47171E614`
- `app/src/main/jniLibs/arm64-v8a/libqjs.so` (`1,225,992` bytes):
  `A9B5C06728C673CD7C48F53D9D9986CD413B53D915956479FF99A78F41B098D8`
- `app/src/main/jniLibs/arm64-v8a/libpython3.14.so` (`5,915,176` bytes):
  `03C7F943E761B966E46493D287C19E97A8B2B340D3ACD627152B7CC8727EED95`
- `app/src/main/jniLibs/arm64-v8a/libcrypto_python.so` (`4,547,000` bytes):
  `32164509DCCFB29FBCE7D9E026ABB672343766CF57A4F09C81725340016445FA`
- `app/src/main/jniLibs/arm64-v8a/libssl_python.so` (`965,640` bytes):
  `0A79A6D47992482B3B0969EBE29792FB766636D792AEEF47340209E8FC91650D`
- `app/src/main/jniLibs/arm64-v8a/libsqlite3_python.so` (`1,217,120` bytes):
  `E8C9C26012244A175013D17188A65300ABEDB946BD959B5B59FC19B63DFB92B9`
- `app/src/main/assets/python/stdlib.zip` (`2,444,715` bytes, 513 pruned `.py` modules):
  `9063A5C43DE5B0BA07BE4976E616235A7F23C4A98E06DD9A52ABB3974C6D465D`
- `app/src/main/assets/python/cacert.pem` (`189,475` bytes):
  `E356A5219F234DA64B8589947E3A6F1ED9FC0906358C8D354D804BF3C0FF2F12`

47 CPython `lib-dynload` extension modules from `python-3.14.11-aarch64-linux-android.tar.gz` are packaged as `app/src/main/jniLibs/arm64-v8a/libpydyn_<module>.so` (excluding test/debug/optional `_zstd` modules) and symlinked lazily into `filesDir/python_runtime/lib/python3.14/lib-dynload/` so every executable/shared object stays strictly inside Android's W^X-safe `nativeLibraryDir`.

---

## Reproducible Build Instructions

Toolchain used: **Android NDK `28.2.13676358`** + **CMake `3.22.1`** + **Ninja**.

### 1. Build `libqjs.so` (QuickJS-NG `v0.18.0`, `arm64-v8a`, 16 KB aligned)

```bash
cmake -S quickjs-0.18.0 -B qjs_build -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-29 \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=16384"

cmake --build qjs_build --target qjs_exe -j 8
cp qjs_build/qjs app/src/main/jniLibs/arm64-v8a/libqjs.so
"$ANDROID_NDK/toolchains/llvm/prebuilt/<host>/bin/llvm-strip" --strip-unneeded app/src/main/jniLibs/arm64-v8a/libqjs.so
```

### 2. Build `libpython_exec.so` (CPython `3.14.11` CLI Launcher, 16 KB aligned)

`python_exec.c`:
```c
#include <Python.h>
#include <signal.h>
#include <stddef.h>

int main(int argc, char **argv) {
    sigset_t empty_set;
    if (sigemptyset(&empty_set) == 0) {
        sigprocmask(SIG_SETMASK, &empty_set, NULL);
    }
    return Py_BytesMain(argc, argv);
}
```

Compile:
```bash
clang --target=aarch64-linux-android29 -O2 -fPIE -pie \
  -I cpython/prefix/include/python3.14 \
  -L cpython/prefix/lib \
  python_exec.c -lpython3.14 \
  -Wl,-z,max-page-size=16384 -Wl,--enable-new-dtags '-Wl,-rpath,$ORIGIN' \
  -o app/src/main/jniLibs/arm64-v8a/libpython_exec.so

llvm-strip --strip-unneeded app/src/main/jniLibs/arm64-v8a/libpython_exec.so
```

### 3. Verify 16 KB ELF Page Alignment

Every `.so` in `app/src/main/jniLibs/arm64-v8a/` must report `0x4000` (16384) or `0x10000` on all `PT_LOAD` program headers:

```bash
for f in app/src/main/jniLibs/arm64-v8a/*.so; do
  llvm-readelf -l "$f" | grep -E "^\s*LOAD"
done
```
