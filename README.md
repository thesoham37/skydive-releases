# SKYDIVE MOBILE Android APK Releases

## Latest: SKYDIVE MOBILE v0.1.0-alpha (`llama.cpp` + `GGUF`)

Direct HTTPS downloads:

- **[Download SKYDIVE_MOBILE-v0.1.0-alpha-full-debug.apk](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.1.0-alpha-full-debug.apk)** (35.2 MiB — recommended for Model Hub discovery & resumable downloads)
- **[Download SKYDIVE_MOBILE-v0.1.0-alpha-offline-debug.apk](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.1.0-alpha-offline-debug.apk)** (34.8 MiB — strictly zero `INTERNET` permission; local SAF `.gguf` import only)
- **[Download SKYDIVE_MOBILE-v0.1.0-alpha-source.zip](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.1.0-alpha-source.zip)** (688 KiB — clean reproducible source & docs)
- **[Download SHA256SUMS.txt](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SHA256SUMS.txt)**

### Build Details
- **Packages:** `com.soham.skydive` (`full`) / `com.soham.skydive.offline` (`offline`)
- **Version:** `0.1.0-alpha` (`versionCode 1`)
- **Min / Target Android:** API 26 (Android 8.0) / API 35 (Android 15)
- **Native Runtime:** Pinned `llama.cpp v1.2.0` (`7b923e60af99239b876f33c192b736623ab573cf`, MIT license) — `arm64-v8a` & `x86_64`, 16 KB ELF page-aligned
- **Verification:** `offline` `65/65` unit tests, `full` `74/74` unit tests, Android Lint `0` errors / `0` fatals, v2 debug-signed, `zipalign -c -P 16 4` OK
- **Policy:** Zero `AccessibilityService`, zero `RECORD_AUDIO`, zero `CAMERA`, zero telemetry, zero hardcoded secrets, zero fake AI replies
- **SHA-256:**
  - `SKYDIVE_MOBILE-v0.1.0-alpha-full-debug.apk`: `b531db8bb08518739355a36b6b3e350cbec447074293f8fd3190e68b309f8d02`
  - `SKYDIVE_MOBILE-v0.1.0-alpha-offline-debug.apk`: `fdb8ed98b19ffde0a4d6bc41759abe44e6f19476bad78339e77aa5a766162375`
  - `SKYDIVE_MOBILE-v0.1.0-alpha-source.zip`: `88b2b66da47956534871e7bed88923f23359d2e8ae8ac2531867ea804a832364`

> **Install note:** Debug-signed alpha builds for sideload testing (primary target: Redmi 13 5G). On Android, allow **"Install unknown apps"** for your browser/file manager when opening the downloaded APK. No `.gguf` weights are bundled — import a compact quantized `.gguf` model via SAF (or Model Hub in `full`) for real local inference. On-device benchmarks are not yet measured (build VM has no physical device/emulator).

---

## Previous Build: SKYDIVE v0.1.0-alpha (`LiteRT-LM`)

- **[Download SKYDIVE-v0.1.0-alpha-debug.apk](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE-v0.1.0-alpha-debug.apk)** (~70 MB)
- **Package:** `com.skydive.assistant` | **Version:** `0.1.0-alpha` (`versionCode 1`)
- **SHA-256:** `82dc0451d8bc133453bb558036cebd41dd2efd2433d56b37bd168c97715c125a`
- **Native ABIs (LiteRT-LM 0.11.0):** `arm64-v8a`, `x86_64`
- **Unit Tests:** 74/74 passing
