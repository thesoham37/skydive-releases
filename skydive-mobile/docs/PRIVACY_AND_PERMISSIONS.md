# SKYDIVE MOBILE — Privacy, Permissions & Legal Notices

SKYDIVE MOBILE is designed around a **local-first, privacy-first** guarantee: ordinary assistant use, local AI inference, conversations, memory, tasks, and diagnostics require **zero cloud services, zero user accounts, and zero telemetry**.

---

## 1. Zero Telemetry / Zero Cloud / Zero Account Guarantee

- **No analytics, crash-reporting, or advertising SDKs** are included in either flavor (`gradle/libs.versions.toml`).
- **No compulsory account login** or cloud AI endpoint exists.
- **No prompts, conversations, memory items, task records, or diagnostics** are ever uploaded to any server in either `offline` or `full`.
- **Optional networking (`full` only)** is strictly scoped to explicit, user-initiated Model Hub discovery, model metadata fetches, resumable downloads, and update checks over HTTPS/TLS.

---

## 2. Permission Comparison: `offline` vs `full`

| Permission | `offline` (`com.soham.skydive.offline`) | `full` (`com.soham.skydive`) | Source | Justification & Control |
|---|---|---|---|---|
| `android.permission.SYSTEM_ALERT_WINDOW` | Declared (opt-in) | Declared (opt-in) | `main/AndroidManifest.xml` | User-enabled visible floating assistant orb; transparent rationale shown before opening Android Settings; dismissible at any time. |
| `android.permission.FOREGROUND_SERVICE` | Declared | Declared | `main/AndroidManifest.xml` | Runs the user-visible orb overlay service cleanly on Android 8+. |
| `android.permission.FOREGROUND_SERVICE_SPECIAL_USE` | Declared | Declared | `main/AndroidManifest.xml` | Android 14/15 FGS type for user-enabled floating orb (`PROPERTY_SPECIAL_USE_FGS_SUBTYPE`). |
| `android.permission.POST_NOTIFICATIONS` | Declared (runtime) | Declared (runtime) | `main/AndroidManifest.xml` | Android 13+ notification showing active orb status with explicit **Open** and **Dismiss** controls. |
| `android.permission.WAKE_LOCK` | Transitive | Transitive | AndroidX WorkManager | Durable background job scheduling for model import/install worker. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Transitive | Transitive | AndroidX WorkManager | Reschedules pending WorkManager jobs after reboot. Does **not** auto-start capture or mic. |
| `<pkg>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Signature | Signature | AndroidX Core | Protects dynamic broadcast receivers from external apps. |
| `android.permission.INTERNET` | **STRIPPED (`tools:node="remove"`)** | Declared | `offline` removes / `full` adds | In `full`, solely for explicit Model Hub search, metadata, and downloads. Zero OkHttp in `offline`. |
| `android.permission.ACCESS_NETWORK_STATE` | **STRIPPED (`tools:node="remove"`)** | Declared | `offline` removes / `full` adds | In `full`, enforces `Wi-Fi only` download default before downloading large models. |
| `android.permission.FOREGROUND_SERVICE_DATA_SYNC` | **Not declared** | Declared | `full/AndroidManifest.xml` | Android 14/15 FGS type for user-initiated resumable model downloads. |
| `android.permission.BIND_ACCESSIBILITY_SERVICE` | **Not declared** | **Not declared** | — | Explicitly excluded; see §5 below. |
| `android.permission.RECORD_AUDIO` | Declared (runtime opt-in) | Declared (runtime opt-in) | `main/AndroidManifest.xml` | On-device `SpeechRecognizer` voice commands only; never uploads audio silently. |
| `android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION` | Declared (per-session consent) | Declared (per-session consent) | `main/AndroidManifest.xml` | User-initiated `ScreenCaptureService` (`mediaProjection` FGS); volatile RAM only, zero disk writes. |
| `android.permission.CAMERA` | **Not declared** | **Not declared** | — | Camera is never accessed. |

Transport policy: external hosts are **strictly TLS-only** (`<base-config cleartextTrafficPermitted="false">` in `res/xml/network_security_config.xml`). Plain HTTP cleartext is permitted **only** for loopback (`127.0.0.1` and `localhost`) in the `full` flavor to communicate with PocketPal AI's local API server on the same device. `offline` removes `INTERNET` entirely.

---

## 3. Local Data Storage, Backup Exclusions & Retention Controls

All app data resides strictly inside app-private storage:

| Location | Contents | Backup / Transfer Status |
|---|---|---|
| Room DB (`SkydiveDatabase`, v1) | Conversations, messages, memory items (+ FTS4 index), tasks, task events, action proposals/results, model registry, files, profiles, install jobs, runtimes, sessions, benchmarks, repositories | **Excluded** (`allowBackup="false"`, `backup_rules.xml`, `data_extraction_rules.xml`) |
| `files/models/` | Verified installed model weights & configs (relative paths under controlled root) | **Excluded** |
| `files/staging/` | Temporary resumable `.part` downloads and SAF import staging files | **Excluded** |
| DataStore (`datastore`) | Orb enabled/position, `InstallMode`, Wi-Fi-only flag, preferred model, privacy disclosure, `ThemeMode` | **Excluded** |
| `AndroidKeyStore` | AES-256-GCM key (`skydive_local_data_aes256_gcm`) for `KeystoreCrypto` | Hardware/OS Keystore managed (never exported) |

### User Retention & Delete Controls

Users have explicit, confirmation-gated controls in **Memory**, **Model Hub → Library**, and **Settings**:
- Delete individual conversations, memory items, tasks, or installed models.
- Export conversations/memory as local JSON via SAF.
- Export diagnostics **only after `DiagnosticRedactor` scrubbing** (removes paths, API keys, Bearer tokens, prompt/memory bodies, and private filenames).
- **Clear Caches**, **Clear History**, **Clear Memory**, and **Reset Workspace** with explicit confirmation dialogs.

---

## 4. Deferred Voice & Screen Understanding Disclosures

Neither capability is active in Local Core (`capture/CaptureContracts.kt` reports `NOT_IMPLEMENTED_IN_LOCAL_CORE`), and their controls remain disabled in **Settings**. When implemented in future phases, the following platform and privacy rules apply:

- **Screen Understanding (`MediaProjection`):**
  - Requires explicit OS consent **before every projection session** (Android 14+ treats consent tokens as one-use).
  - Must run inside a visible foreground service declaring `foregroundServiceType="mediaProjection"` with a persistent user-visible stop control.
  - Restricted from starting on `BOOT_COMPLETED` on Android 15+.
  - Captured frames stay in **volatile RAM only** and are discarded immediately after processing or Stop unless the user explicitly chooses to save an artifact.
- **Voice Input / Output (ASR / TTS):**
  - `RECORD_AUDIO` will be requested **only** when the user enables voice mode.
  - Visible listening/recording indicator and immediate Stop/mute cutoff.
  - On-device ASR/TTS only; **no silent fallback to cloud speech recognition** in `offline` mode.

---

## 5. Google Play `AccessibilityService` Policy Compliance

Google Play prohibits general-purpose apps from using `AccessibilityService` to autonomously initiate, plan, and execute decisions (exemption is restricted to apps whose core purpose is assisting people with disabilities). Accordingly:

- SKYDIVE MOBILE does **not** declare any `AccessibilityService` or `BIND_ACCESSIBILITY_SERVICE`.
- All app integrations run through `ActionBroker` using **narrow official Android intents** (`ACTION_VIEW`, `ACTION_SEND`, `ACTION_SENDTO`, `ACTION_SET_ALARM`, `ClipboardManager`, `getLaunchIntentForPackage`) with explicit user confirmation for elevated/sensitive actions.
- Unsupported actions return a transparent **Manual Handoff** instruction rather than attempting covert UI automation.

---

## 6. Clean-Room & Third-Party License Notices

### Clean-Room Notice
SKYDIVE MOBILE is an independent, clean-room Android application inspired by general interaction patterns documented in public technical sources. It is **not** affiliated with OpenAI, does not represent an official OpenAI product, and reuses no proprietary source code, trademarks, private protocols, endpoints, or artwork.

### Embedded Native Inference Runtime (`llama.cpp`, MIT License)
This app embeds `llama.cpp` (`https://github.com/ggml-org/llama.cpp`) pinned at tag `v1.2.0`, commit `7b923e60af99239b876f33c192b736623ab573cf`, statically linked into `libskydive_llama.so`. See [docs/NATIVE_RUNTIME_PROVENANCE.md](NATIVE_RUNTIME_PROVENANCE.md) and `third_party/llama.cpp/LICENSE`.

```text
MIT License

Copyright (c) 2023-2024 The ggml authors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### Downloaded / Imported Model Weights
No model weights are bundled in the APK. Users remain responsible for respecting each model's license terms. `LicensePolicy.kt` classifies permissive licenses (`apache-2.0`, `mit`, `bsd-*`) separately from terms requiring explicit acceptance (`llama` community license, `gemma` terms, `custom`, `unknown`). Public availability of a model does **not** imply unrestricted reuse rights.
