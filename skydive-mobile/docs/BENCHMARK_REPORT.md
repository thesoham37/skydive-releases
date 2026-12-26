# SKYDIVE MOBILE — Benchmark Report

> **Scientific Honesty Guarantee:** This report contains **ZERO fabricated performance numbers**. Every runtime inference metric (cold/warm load, TTFT, tokens/sec, peak PSS/native memory, `t0`–`t11` latencies, thermal throttling, battery drain, UI frame pacing) is **NOT YET MEASURED** because no physical Android device (e.g., Redmi 13 5G), Android emulator, or `.gguf` model weights were available inside the Linux build VM.

---

## 1. Actual Build VM Measurements & Verified Artifacts

All figures below were measured directly in the build VM.

### Toolchain & Pinned Runtime

| Component | Exact Value |
|---|---|
| Upstream `llama.cpp` release | `v1.2.0` (published `2026-12-16T10:52:54Z`) |
| Annotated tag object | `d05926e610eaa78888e7ef07e34e8c2d3faa8a6c` |
| **Pinned commit SHA** | **`7b923e60af99239b876f33c192b736623ab573cf`** |
| Android NDK / Compiler | `27.3.13750724` (r27d LTS, Clang 18) |
| CMake / Generator | `3.31.6` / Ninja |
| AGP / Gradle / Kotlin / KSP | `8.6.1` / `8.8` / `2.0.21` / `2.0.21-1.0.28` |
| `minSdk` / `compileSdk` / `targetSdk` | `26` / `35` / `35` |
| Native build mode | `Release` (`-O3`, CPU-only, `GGML_OPENMP=OFF`, `Vulkan=0`, `OpenCL=0`, `-Wl,-z,max-page-size=16384`, `-Wl,--no-undefined`) |

### Native Shared Library Measurements (`libskydive_llama.so`)

| ABI | Build Steps | Unstripped Size | Stripped Size (`llvm-strip --strip-unneeded`) | Packaged in `app-offline-debug.apk` | ELF `LOAD` Align | Exported JNI Symbols | `-Wall -Wextra` Warnings |
|---|---|---|---|---|---|---|---|
| `arm64-v8a` | `79/79` OK | `58 MB` | `6.0 MB` | `6,218,952 B` (+ `libc++_shared.so` `1,292,904 B`) | `0x4000` (16 KB) | `8/8` | `0` |
| `x86_64` | `79/79` OK | `58 MB` | `6.7 MB` | `6,956,928 B` (+ `libc++_shared.so` `1,252,080 B`) | `0x4000` (16 KB) | `8/8` | `0` |

Both ABIs link cleanly against `libandroid.so`, `liblog.so`, `libm.so`, `libdl.so`, `libc++_shared.so`, and `libc.so` (0 unresolved symbols).

### Current Debug APK Artifacts

| Artifact | Path | Current Size | Native `.so` Packaged? |
|---|---|---|---|
| `offlineDebug` | `app/build/outputs/apk/offline/debug/app-offline-debug.apk` | `36,522,273` B (`35M`) | Yes (`arm64-v8a`, `x86_64`) — end-to-end wired |
| `fullDebug` | `app/build/outputs/apk/full/debug/app-full-debug.apk` | `36,877,264` B (`36M`) | Yes (`arm64-v8a`, `x86_64`) — end-to-end wired |

### Verified Host JVM, Manifest & Robolectric Test Counts (Final Integrated Run)

Parsed from JUnit XML after `./gradlew :app:testOfflineDebugUnitTest :app:testFullDebugUnitTest --console=plain` (`BUILD SUCCESSFUL in 55s`):

| Test Suite | Passed | Failed / Errors / Skipped | Flavor |
|---|---|---|---|
| `ActionProposalParserAndBrokerTest` | `6` | `0 / 0 / 0` | `offline` & `full` |
| `CompatibilityEvaluatorTest` | `4` | `0 / 0 / 0` | `offline` & `full` |
| `ContextAssemblerTest` | `2` | `0 / 0 / 0` | `offline` & `full` |
| `DiagnosticRedactorTest` | `2` | `0 / 0 / 0` | `offline` & `full` |
| `LatencyTrackerTest` | `3` | `0 / 0 / 0` | `offline` & `full` |
| `LlamaCppRuntimeContractTest` | `4` | `0 / 0 / 0` | `offline` & `full` |
| `MemoryBudgetEstimatorTest` | `5` | `0 / 0 / 0` | `offline` & `full` |
| `ModelInstaller12StepTest` | `10` | `0 / 0 / 0` | `offline` & `full` |
| `OfflineManifestContractTest` | `1` | `0 / 0 / 0` | `offline` & `full` |
| `OrbPositionStoreTest` | `7` | `0 / 0 / 0` | `offline` & `full` |
| `PathSafetyAndHashVerifierTest` | `5` | `0 / 0 / 0` | `offline` & `full` |
| `ResourceAwareSchedulerTest` | `5` | `0 / 0 / 0` | `offline` & `full` |
| `SessionStateMachineTest` | `6` | `0 / 0 / 0` | `offline` & `full` |
| `SkydiveDatabaseIntegrationTest` (Robolectric) | `5` | `0 / 0 / 0` | `offline` & `full` |
| `HuggingFaceAdapterTest` (MockWebServer) | `8` | `0 / 0 / 0` | `full` only |
| `FullManifestContractTest` | `1` | `0 / 0 / 0` | `full` only |
| **`testOfflineDebugUnitTest` total (14 classes)** | **`65`** | **`0 / 0 / 0`** | `offlineDebug` |
| **`testFullDebugUnitTest` total (16 classes)** | **`74`** | **`0 / 0 / 0`** | `fullDebug` |

### Configured Memory Policy Constants (NOT Measured Device Benchmarks)

`MemoryBudgetEstimator.kt` uses the following conservative policy constants until real device measurements replace them (`ConfidenceLabel.ESTIMATE`):

| RAM Class | OS Reserve Floor | Model Budget Cap Ratio | Runtime Overhead | App UI & State | Max Heavyweight Resident (`NORMAL` / `cool`) |
|---|---|---|---|---|---|
| `RAM_2GB` | `384 MiB` (or system threshold) | `55%` of physical RAM | `72 MiB` | `110 MiB` | `1` |
| `RAM_4GB` | `640 MiB` (or system threshold) | `65%` of physical RAM | `96 MiB` | `140 MiB` | `2` (gated by live budget) |
| `RAM_6GB` | `896 MiB` (or system threshold) | `70%` of physical RAM | `112 MiB` | `160 MiB` | `2` (gated by live budget) |
| `RAM_8GB_PLUS` | `1024 MiB` (or system threshold) | `75%` of physical RAM | `128 MiB` | `180 MiB` | `3` (gated by live budget) |

---

## 2. Reproducible Device Benchmark Protocol (Redmi 13 5G + 2GB/4GB/6GB/8GB+)

Once an APK and a licensed `.gguf` model are loaded onto a physical device:

### Pre-Run Device Audit (record exact values — do not assume SKU)

```bash
adb shell getprop ro.product.model
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
adb shell getprop ro.product.cpu.abilist
adb shell grep -E "MemTotal|MemAvailable" /proc/meminfo
adb shell dumpsys battery | grep -E "level|temperature"
adb shell dumpsys thermalservice | head -n 40
```

### Standard Test Procedure

1. Disable network (Airplane mode) for repeatability; close background apps; wait until thermal status is `NONE`/`LIGHT`.
2. Record **model identity**: repo ID, exact commit SHA, filename, quantization, file size (bytes), publisher vs local SHA-256 status.
3. Configure runtime profile: `nCtx` (e.g., `1024` / `2048`), `nBatch` (`256`), `nThreads`, `useMmap`, `useMlock=false`, `nGpuLayers=0`.
4. Run **1 cold load** (after force-stop) and **3 warm loads** (after unload/reload). Record `BenchmarkHarness` output (`isMeasured = true`) from **Model Hub → Diagnostics**.
5. Run a standardized 3-prompt suite (short QA, structured JSON `ActionProposal`, sustained 256-token output) and capture:
   - `adb shell dumpsys meminfo com.soham.skydive.offline` (peak PSS, native heap, graphics, swap)
   - `adb shell dumpsys gfxinfo com.soham.skydive.offline framestats` while dragging the floating orb during active generation
   - Battery delta & temperature before/after a 10-minute sustained run
   - `DiagnosticRedactor`-scrubbed JSON export from **Model Hub → Diagnostics**
6. Repeat Stop-mid-generation test 5 times and record `stopToQuiescentMs` (`p50`/`p95`).

---

## 3. Device Benchmark Results Table (NOT YET MEASURED)

| Metric | Redmi 13 5G (SKU TBD) | 2GB Class | 4GB Class | 6GB Class | 8GB+ Class |
|---|---|---|---|---|---|
| Device / SoC / Android / Firmware | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Physical RAM / Initial `MemAvailable` | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Model / Revision / Quant / Size | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Runtime (`llama.cpp` SHA / ABI / threads / `nCtx`) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Cold load latency (ms) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Warm load latency (ms) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| TTFT (`p50` / `p95` ms) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Decode throughput (tokens/sec, `p50` / `p95`) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Peak process PSS / Native heap (MiB) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| `stopToQuiescentMs` (`p50` / `p95` ms) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Thermal status / throttling onset (s) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Battery impact (%/10 min sustained) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| UI / Floating orb frame pacing (jank %, `p95` ms) | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |
| Failure / OOM / LMK rate | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** | **NOT YET MEASURED** |

---

## 4. End-to-End `t0`–`t11` Latency Instrumentation Table (`LatencyTracker.kt`)

All stages are instrumented as nearest-rank `p50`/`p95` deltas per `(modelKey, deviceProfileKey)`.

| Stage | Event Name | Active in Local Core? | `p50` / `p95` (ms) |
|---|---|---|---|
| `t0` | `user_submit` | Yes | **NOT YET MEASURED** |
| `t1` | `speech_final / text_received` | Text only (`speech_final` planned) | **NOT YET MEASURED** |
| `t2` | `capture_request` | Deferred (`MediaProjection` planned) | **NOT YET MEASURED** |
| `t3` | `frame_ready` | Deferred | **NOT YET MEASURED** |
| `t4` | `perception_done` | Deferred | **NOT YET MEASURED** |
| `t5` | `model_first_token` | Yes | **NOT YET MEASURED** |
| `t6` | `plan_validated` | Yes (when proposal emitted) | **NOT YET MEASURED** |
| `t7` | `user_approved` | Yes (when approval gated) | **NOT YET MEASURED** |
| `t8` | `action_started` | Yes (when approved) | **NOT YET MEASURED** |
| `t9` | `action_finished` | Yes | **NOT YET MEASURED** |
| `t10` | `verification_frame_ready` | Deferred | **NOT YET MEASURED** |
| `t11` | `task_completed` | Yes | **NOT YET MEASURED** |
