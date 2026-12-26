# SKYDIVE MOBILE

**SKYDIVE MOBILE** is a clean-room, local-first, privacy-first Android AI assistant and mobile agent built with Kotlin, Jetpack Compose, Material 3, Room, and an embedded `llama.cpp` + GGUF native inference engine. It combines a lightweight draggable floating status orb with full-app chat, persistent local memory, visible task execution, fail-closed user-approved action proposals, and an Adaptive Model Orchestrator (AMO) for discovering, verifying, installing, and scheduling local models.

> **Clean-Room Notice:** SKYDIVE MOBILE is an independent, clean-room Android implementation inspired by publicly documented interaction patterns of desktop computer-use assistants. It is **not** an official OpenAI product, is not affiliated with or endorsed by OpenAI, and contains no proprietary OpenAI source code, private protocols, API endpoints, trademarks, or visual assets.

> **Starter / Pack Provenance Note:** The referenced source attachments `SKYDIVE_MOBILE_Android_Starter.zip` and `SKYDIVE_MOBILE_AMO_v1_Engineering_Pack.zip` were **absent** from the build inputs. Accordingly, this project was scaffolded and implemented cleanly from scratch in `/home/antigravity/skydive-mobile` preserving the locked namespace **`com.soham.skydive`**, guided by `SKYDIVE_MOBILE_MASTER_BUILD_PROMPT-rv64hc.pdf` (v1.0, 17 pages) and `SKYDIVE_Mobile_Blueprint-q9blu5.pdf` (20 pages).

---

## Current Build & Test Status

| Artifact / Suite | Current Status | Notes |
|---|---|---|
| `offlineDebug` APK (`com.soham.skydive.offline`) | Built (`36,522,273` B / `35M`) with native `libskydive_llama.so` (`arm64-v8a`, `x86_64`) | `app/build/outputs/apk/offline/debug/app-offline-debug.apk` (end-to-end wired, `FloatingOrbService` registered) |
| `fullDebug` APK (`com.soham.skydive`) | Built (`36,877,264` B / `36M`) with native `libskydive_llama.so` (`arm64-v8a`, `x86_64`) | `app/build/outputs/apk/full/debug/app-full-debug.apk` (end-to-end wired, `FloatingOrbService` registered) |
| Native `llama.cpp v1.2.0` (`libskydive_llama.so`) | Cross-compiled & ELF-verified | `arm64-v8a` (`6.0M` stripped) & `x86_64` (`6.7M` stripped), 16 KB page-aligned, 8/8 JNI exports |
| Unit, manifest & Robolectric DB tests | `offline`: **`65/65`** passed (14 classes); `full`: **`74/74`** passed (16 classes) | `./gradlew :app:testOfflineDebugUnitTest :app:testFullDebugUnitTest` (0 fail, 0 err, 0 skip); includes `OfflineManifestContractTest`, `FullManifestContractTest`, and `SkydiveDatabaseIntegrationTest` |
| On-device / emulator inference test | Not yet run | No Android device/emulator or `.gguf` weights present in the build VM |

Allowed factual status labels used across this repository match Master Prompt §14:
`implemented and tested`, `implemented but not device-tested`, `partially implemented`, `planned`, `blocked`.

---

## Feature Matrix

| Capability | Status | Details |
|---|---|---|
| Clean-room Android project & `offline`/`full` flavors | `implemented and tested` | AGP `8.6.1`, Gradle `8.8`, Kotlin `2.0.21`, `minSdk 26`, `compileSdk`/`targetSdk 35`, version catalog (`gradle/libs.versions.toml`) |
| Native `llama.cpp v1.2.0` + GGUF JNI bridge | `implemented but not device-tested` | Pinned commit `7b923e60af99239b876f33c192b736623ab573cf`, static `llama`+`ggml`, CPU-only baseline, 16 KB aligned, no device inference run yet |
| Floating assistant orb (7 states, draggable, edge-snap) | `implemented but not device-tested` | `FloatingOrbService` + `FloatingOrbView` + `OrbPositionStore` (`7/7` unit tests passed; overlay UI not yet device-tested) |
| Local-first streaming chat UI & single Stop control | `implemented but not device-tested` | Compose `ChatScreen`, honest no-GGUF empty state, zero fake AI responses |
| Session engine (13 states → 7 orb states) & cancellation | `implemented and tested` | `DefaultSessionEngine`, `SessionStateMachine` (`6/6` tests), `CancellationCoordinator` |
| Persistent conversations, FTS4 memory & task journal | `implemented and tested` | 16 Room entities, exported schema v1, `SkydiveMigrations`, `ContextAssembler` (`2/2`), `SkydiveDatabaseIntegrationTest` (`5/5` Robolectric; on-device DB persistence not yet device-tested) |
| Fail-closed `ActionBroker` & `ActionProposal` v1 | `implemented and tested` | Strict JSON parser + approval gates (`6/6` tests); narrow official Android intents wired via `AndroidActionPlatformAdapter` in `SkydiveAppContainer` |
| AMO Discovery (Local SAF + Hugging Face + Generic HTTPS) | `implemented and tested` | `HuggingFaceAdapterTest` (`8/8` MockWebServer tests on `full`); `LocalSafRepositoryAdapter` in both flavors |
| 12-step secure installer & WorkManager recovery | `implemented and tested` | `ModelInstaller12StepTest` (`10/10` tests); WorkManager `ModelInstallWorker` wired with live `LlamaCppRuntime` test-load hook (not yet device-tested) |
| Device profiler, memory estimator & priority scheduler | `implemented and tested` | `MemoryBudgetEstimatorTest` (`5/5`), `CompatibilityEvaluatorTest` (`4/4`), `ResourceAwareSchedulerTest` (`5/5`), `LlamaCppRuntimeContractTest` (`4/4`) |
| 9-screen AMO Model Hub UI | `implemented but not device-tested` | Discover, Details, Compatibility, Install Review, 12-step Progress, Library, Runtime Controls, Scheduler, Diagnostics |
| Security: Keystore AES-256-GCM, redaction, path/hash/license checks | `implemented and tested` | `PathSafetyAndHashVerifierTest` (`5/5`), `DiagnosticRedactorTest` (`2/2`); `KeystoreCrypto` itself is `implemented but not device-tested` |
| Latency tracking (`t0`–`t11`) & redacted diagnostics export | `implemented and tested` | `LatencyTrackerTest` (`3/3`), `BenchmarkHarness` (sets `isMeasured = true` only on real native inference) |
| `offline` flavor zero-`INTERNET` isolation | `implemented and tested` | Verified by `OfflineManifestContractTest` (`1/1`) on merged `offlineDebug` manifest + `offlineDebugRuntimeClasspath` audit (zero OkHttp); `FullManifestContractTest` (`1/1`) verifies `fullDebug` |
| Brand logo & adaptive launcher icons | `implemented and tested` | `skydive_logo.png` + adaptive/legacy mipmaps visually verified |
| On-device voice input/output (ASR / TTS) | `planned` | Inactive contracts in `capture/CaptureContracts.kt`; disabled label in Settings |
| Screen understanding (`MediaProjection` + VLM/OCR) | `planned` | Inactive contract in `capture/CaptureContracts.kt`; disabled label in Settings |
| GPU/NPU acceleration (Vulkan / OpenCL / KleidiAI) | `planned` | Disabled in baseline build (`Vulkan=0`, `OpenCL=0`, `nGpuLayers` clamped to `0`) |
| `LiteRT-LM` & `ONNX Runtime` adapters | `planned` | Inactive `PlannedUnavailableRuntime` descriptors only |
| Real device benchmarks (Redmi 13 5G, 2GB–8GB+) | `blocked` | Blocked in build VM: no physical device, emulator, or `.gguf` weights available |

---

## Build Flavors: `offline` vs `full`

SKYDIVE MOBILE ships two distinct distribution flavors under dimension `"distribution"`:

| Property | `offline` | `full` |
|---|---|---|
| Application ID | `com.soham.skydive.offline` | `com.soham.skydive` |
| Version Name | `0.1.0-alpha-offline` | `0.1.0-alpha` |
| `android.permission.INTERNET` | **Removed** (`tools:node="remove"`) | Declared (Model Hub only) |
| `android.permission.ACCESS_NETWORK_STATE` | **Removed** (`tools:node="remove"`) | Declared (Wi-Fi-only gating) |
| `android.permission.FOREGROUND_SERVICE_DATA_SYNC` | **Absent** | Declared (resumable downloads) |
| OkHttp / network SDK on classpath | **Excluded** (zero matches) | `fullImplementation` (`okhttp 4.12.0`) |
| Discovery adapters | `LOCAL_SAF` only | `LOCAL_SAF`, `HUGGING_FACE`, `GENERIC_REPOSITORY` |
| Downloader | `NoOpOfflineDownloader` | `OkHttpResumableDownloader` (TLS-only, HTTP `Range`) |
| Inference / chat / memory / tasks / orb | **100% local & offline** | **100% local & offline** |

Prompts, conversations, memory, task state, and diagnostics are **never** sent over the network in either flavor.

---

## Reproducible Build Instructions

### Prerequisites

- **JDK:** 21 (builds JVM 17 bytecode via Gradle toolchain)
- **Android SDK:** `compileSdk 35`, `build-tools` for API 35, `sdk.dir` configured in `local.properties` (VM uses `/opt/android-sdk`)
- **Android NDK:** `27.3.13750724` (r27d LTS, Clang 18)
- **CMake:** `3.31.6` (with Ninja)
- **Pinned `llama.cpp` checkout:** `third_party/llama.cpp/` at tag `v1.2.0`, commit `7b923e60af99239b876f33c192b736623ab573cf`

### 1. Fetch Pinned `llama.cpp` Source & Install Native SDK Packages

```bash
cd /home/antigravity/skydive-mobile

# Clone pinned llama.cpp v1.2.0 (skip if already present at the right commit)
git clone --depth 1 --branch v1.2.0 https://github.com/ggml-org/llama.cpp third_party/llama.cpp
git -C third_party/llama.cpp rev-parse HEAD
# Expected: 7b923e60af99239b876f33c192b736623ab573cf

# Install exact NDK and CMake versions (once)
sdkmanager "ndk;27.3.13750724" "cmake;3.31.6"
```

### 2. Standalone Native Cross-Compile Verification (Optional)

```bash
chmod +x scripts/build_llama_android.sh
./scripts/build_llama_android.sh arm64-v8a x86_64
```

Outputs are written to `build/native-llama/dist/<abi>/libskydive_llama.so`. See [docs/NATIVE_RUNTIME_PROVENANCE.md](docs/NATIVE_RUNTIME_PROVENANCE.md) for all CMake flags, ELF alignment checks, and license notices.

### 3. Build APKs (with Integrated Native `llama.cpp`)

`gradle.properties` sets `skydive.enableNativeLlama=true`, `skydive.cmakeVersion=3.31.6`, and `skydive.nativeAbis=arm64-v8a,x86_64` by default.

```bash
# Build both debug APKs
./gradlew :app:assembleOfflineDebug :app:assembleFullDebug --console=plain

# Expected output paths:
#   app/build/outputs/apk/offline/debug/app-offline-debug.apk
#   app/build/outputs/apk/full/debug/app-full-debug.apk
```

To build a quick Kotlin-only APK without compiling C++ (for UI iteration only; native inference will honestly report unavailable):

```bash
./gradlew :app:assembleOfflineDebug -Pskydive.enableNativeLlama=false
```

### 4. Run Unit & Manifest Tests

```bash
./gradlew :app:testOfflineDebugUnitTest :app:testFullDebugUnitTest --console=plain
```

> **Note:** `settings.gradle.kts` places Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) ahead of `mavenCentral()` to avoid HTTP 429 rate limits observed on `repo.maven.apache.org`.

---

## Redmi 13 5G Setup & Sideloading Guide

SKYDIVE MOBILE does **not** assume a fixed RAM SKU, Android version, or MIUI/HyperOS firmware revision for your Redmi 13 5G. The app detects physical RAM (`ActivityManager.MemoryInfo`), supported ABIs, CPU core count, thermal status, and free storage dynamically at runtime.

### Enable Developer Options & USB Debugging

1. Open **Settings → About phone**.
2. Tap **OS version** (HyperOS) or **MIUI version** 7 times until Developer options are unlocked.
3. Go to **Settings → Additional settings → Developer options**.
4. Enable **USB debugging** (and **Install via USB** if prompted by HyperOS/MIUI).
5. Connect the phone via USB and accept the RSA debugging fingerprint dialog.

### Install the APK via `adb`

```bash
# Verify device connection and inspect actual hardware profile
adb devices
adb shell getprop ro.product.model
adb shell getprop ro.build.version.release
adb shell getprop ro.product.cpu.abilist
adb shell grep MemTotal /proc/meminfo

# Install the strict offline build (no INTERNET permission)
adb install -r app/build/outputs/apk/offline/debug/app-offline-debug.apk

# OR install the full build (includes Model Hub search & downloads)
adb install -r app/build/outputs/apk/full/debug/app-full-debug.apk
```

Both flavors use distinct `applicationId`s (`com.soham.skydive.offline` and `com.soham.skydive`), so you can install them side by side without conflicts.

### Post-Install Permissions on HyperOS / MIUI

- **Floating Orb (`SYSTEM_ALERT_WINDOW`):** Toggle the orb in **Settings** inside the app. Follow the rationale prompt to grant **Display over other apps** for SKYDIVE MOBILE.
- **Foreground Notification (`POST_NOTIFICATIONS`):** On Android 13+, grant notifications so the visible orb service can display its **Open** and **Dismiss** controls.
- **Battery Optimization:** If HyperOS aggressively kills the floating orb service while idle, set SKYDIVE MOBILE's battery saver policy to **No restrictions** (optional).

---

## Importing a `.gguf` Model via SAF (`offline` and `full`)

Because no model weights are bundled inside the APK, the assistant starts in an honest "no model loaded" state until you import or install a compatible `.gguf` model.

1. Copy a licensed, quantized `.gguf` text-generation model (for example, a compact Q4_K_M / Q4_0 model appropriate for your device's measured free RAM) onto your phone's internal storage or USB OTG drive.
2. Open **SKYDIVE MOBILE** and go to **Model Hub → Discover** (or tap **Import GGUF** on the Chat empty state).
3. Tap **Import Local `.gguf` (SAF)** and select the file using Android's system document picker.
4. `LocalSafRepositoryAdapter` streams the file into app-private staging while computing a local SHA-256 checksum (`LOCAL_COMPUTED_ONLY` — clearly distinguished from publisher-provided hashes).
5. The 12-step installer validates the path, extension (`.gguf`), size, GGUF magic header, and memory budget, registers the model atomically in Room, generates a conservative runtime profile, and runs a bounded test load.
6. Once marked `READY`, activate the model in **Model Hub → Library** and start chatting offline.

---

## Using Model Hub (`full` Flavor Only)

1. Open **Model Hub → Discover** and search compatible `.gguf` models via the **Hugging Face** adapter or a configured HTTPS **Generic Compatible Registry** (`schemaVersion == 1`).
2. Tap any model to open **Model Details** (pinned 40-char commit SHA, publisher, plain-text model card, file sizes, license classification, and provenance confidence labels).
3. Review **Compatibility** (`COMPATIBLE`, `CONDITIONAL`, or `INCOMPATIBLE`) with the full working-set memory breakdown (`modelWeights + kvCache + runtimeOverhead + scratchBuffers + appUiAndState + safetyHeadroom`).
4. Proceed to **Install Review** to confirm download size, required free storage, network policy (`Wi-Fi only` default; explicit gate for mobile data), license acceptance (when required by `LicensePolicy`), and destructive replace (if updating an existing model).
5. Track all 12 transactional steps in **Install Progress**, with pause, resume, cancel, retry, and separate `Publisher SHA-256` vs `Local SHA-256` verification status.
6. Manage loaded vs installed models in **Library**, tune context/output/thread limits in **Runtime Controls** (manual overrides are never silently reverted), monitor memory reservations and priority queues in **Scheduler**, and export `DiagnosticRedactor`-scrubbed logs in **Diagnostics**.

---

## Permissions Summary

| Permission | `offline` | `full` | Purpose |
|---|---|---|---|
| `SYSTEM_ALERT_WINDOW` | Yes (opt-in) | Yes (opt-in) | Visible, draggable floating assistant orb |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` | Yes | Yes | Android 14/15 foreground service for user-enabled orb |
| `POST_NOTIFICATIONS` | Yes (runtime) | Yes (runtime) | Visible service notification with **Open** / **Dismiss** controls |
| `WAKE_LOCK` / `RECEIVE_BOOT_COMPLETED` | Transitive (WorkManager) | Transitive (WorkManager) | Resumable installer worker scheduling |
| `INTERNET` | **No (stripped)** | Yes | Explicit Model Hub search/metadata/downloads only |
| `ACCESS_NETWORK_STATE` | **No (stripped)** | Yes | Enforce `Wi-Fi only` download policy |
| `FOREGROUND_SERVICE_DATA_SYNC` | **No** | Yes | Android 14/15 foreground resumable model downloads |
| `BIND_ACCESSIBILITY_SERVICE` / `RECORD_AUDIO` / `CAMERA` | **No** | **No** | Not declared in either flavor |

See [docs/PRIVACY_AND_PERMISSIONS.md](docs/PRIVACY_AND_PERMISSIONS.md) for full disclosures, backup exclusions, and retention controls.

---

## Troubleshooting

- **"No model loaded" / Chat does not reply:** This is expected until a real `.gguf` file is imported (SAF) or installed (`full` Model Hub). SKYDIVE MOBILE never simulates AI replies.
- **Model install fails at Step 3 (Preflight) or is marked `INCOMPATIBLE`:** Free storage or **live** available RAM is too low for the conservative working-set formula (virtual RAM / "Memory Extension" is intentionally ignored). Close background apps, pick a smaller quantization, or lower `nCtx`.
- **Orb does not appear when toggled on:** Verify **Display over other apps** is granted in Android Settings and notifications are enabled (Android 13+). On HyperOS/MIUI, check **Other permissions → Display pop-up windows while running in the background**.
- **Download paused waiting for Wi-Fi (`full` flavor):** Downloads default to unmetered Wi-Fi. Explicitly approve **Allow mobile data** on the Install Review gate if you want to download on cellular.
- **Model checksum mismatch at Step 6:** The installer automatically rolls back at Step 12 and keeps any previously working model intact. Retry the download or verify the file source.
- **Gradle HTTP 429 errors when resolving dependencies:** Confirm `settings.gradle.kts` retains Google's Maven Central mirror ahead of `mavenCentral()`.
- **Slow inference or warm phone:** Baseline `libskydive_llama.so` is CPU-only (`Vulkan=0`, `OpenCL=0`). Reduce `nCtx`, cap threads, or switch to a smaller quantized model. See [docs/KNOWN_ISSUES_AND_NEXT_STEPS.md](docs/KNOWN_ISSUES_AND_NEXT_STEPS.md).
- **Native crash / `UnsatisfiedLinkError`:** Ensure the APK includes `lib/<abi>/libskydive_llama.so` (`arm64-v8a` for Redmi 13 5G, `x86_64` for standard emulators) and `libc++_shared.so`. Check `docs/NATIVE_RUNTIME_PROVENANCE.md` for ProGuard/R8 keep rules on release builds.

---

## Documentation Index

- [docs/AMO_SPEC_AND_TASK_BOARD.md](docs/AMO_SPEC_AND_TASK_BOARD.md) — Locked decisions reconciliation, Phase A–E task board, acceptance checklists, release blockers
- [docs/ARCHITECTURE_AND_THREAT_MODEL.md](docs/ARCHITECTURE_AND_THREAT_MODEL.md) — Architecture diagram, 17-package map, state machines, cancellation invariant, `ActionBroker`, 12-step installer, threat model
- [docs/NATIVE_RUNTIME_PROVENANCE.md](docs/NATIVE_RUNTIME_PROVENANCE.md) — Pinned `llama.cpp v1.2.0` commit, build flags, JNI contract, ELF verification, MIT license notice
- [docs/BENCHMARK_REPORT.md](docs/BENCHMARK_REPORT.md) — Actual VM artifact/test measurements and reproducible device benchmark protocol (zero fabricated metrics)
- [docs/PRIVACY_AND_PERMISSIONS.md](docs/PRIVACY_AND_PERMISSIONS.md) — Flavor permission diff, local-only data retention, deferred Voice/MediaProjection & Play policy disclosures
- [docs/KNOWN_ISSUES_AND_NEXT_STEPS.md](docs/KNOWN_ISSUES_AND_NEXT_STEPS.md) — Environment/runtime limits, deferred capabilities, prioritized Redmi 13 5G roadmap
