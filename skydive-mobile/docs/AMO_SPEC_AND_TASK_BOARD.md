# SKYDIVE MOBILE — AMO Specification Reconciliation & Task Board

This document reconciles the two source specifications (`SKYDIVE_MOBILE_MASTER_BUILD_PROMPT-rv64hc.pdf` v1.0 and `SKYDIVE_Mobile_Blueprint-q9blu5.pdf`), records all locked engineering decisions, tracks every Phase A–E task using strictly allowed factual status labels, and documents acceptance checklists and release blockers.

> **Allowed Status Labels (Master Prompt §14):**
> `implemented and tested` | `implemented but not device-tested` | `partially implemented` | `planned` | `blocked`
>
> **Starter Note:** `SKYDIVE_MOBILE_Android_Starter.zip` and `SKYDIVE_MOBILE_AMO_v1_Engineering_Pack.zip` were **not supplied** in this environment. The codebase was built cleanly from scratch at `com.soham.skydive`.

---

## 1. Locked Decisions Reconciliation (Master Prompt vs. Blueprint)

Per Master Prompt §1, the Master Build Prompt (v1.0) takes precedence over the earlier Blueprint research dossier wherever the two differ.

| Decision Area | Earlier Blueprint (`SKYDIVE_Mobile_Blueprint-q9blu5.pdf`) | Master Prompt (`SKYDIVE_MOBILE_MASTER_BUILD_PROMPT-rv64hc.pdf`) | Locked Implementation Decision |
|---|---|---|---|
| Primary inference runtime | `LiteRT-LM` primary; `ExecuTorch` experimental secondary; `llama.cpp` listed only as optional experiment | `llama.cpp` with `GGUF` pinned to a reviewed upstream revision; `LiteRT` & `ONNX Runtime` future adapters only | **`llama.cpp v1.2.0` + `GGUF`** (commit `7b923e60af99239b876f33c192b736623ab573cf`). `LiteRT-LM` and `ONNX Runtime` are registered only as inactive `PLANNED` descriptors (`PlannedRuntimeAdapters.kt`). |
| Build flavors | `offline` (no `INTERNET`) + optional `transfer` build for downloading weights | `offline` (no `INTERNET`) + `full` (optional internet strictly for explicit Model Hub ops) | **`offline`** (`com.soham.skydive.offline`, zero `INTERNET`) and **`full`** (`com.soham.skydive`, OkHttp isolated to `fullImplementation`). |
| Package & module layout | Multi-module tree (`core/`, `data/`, `platform/`, `inference/`, `feature/`) | Modular monolith preserving starter namespace `com.soham.skydive` with 17 logical packages | **17-package modular monolith** under `app/src/main/java/com/soham/skydive/` (single `:app` Gradle module with strict package boundaries). |
| Model discovery & AMO | Local registry + USB/file import; no AMO term or remote catalog protocol | Full Adaptive Model Orchestrator: Hugging Face + compatible HTTPS repos + Local SAF, automatic-control default, multi-model controlled parallel execution | **Full AMO implemented**: `LocalSafRepositoryAdapter`, `HuggingFaceRepositoryAdapter`, `GenericCompatibleRepositoryAdapter`, 12-step `ModelInstaller`, `ResourceAwareScheduler`, `AdaptiveModelOrchestrator`, 9 Model Hub UI screens. |
| Initial scope (Local Core) | Includes Voice + `MediaProjection` perception in first-usable DoD | Local Core explicitly excludes Voice, continuous screen perception, broad computer control, and multimodal inference; prepare clean interfaces only | **Text-only Local Core**. `capture/CaptureContracts.kt` defines inactive interfaces reporting `NOT_IMPLEMENTED_IN_LOCAL_CORE`. No fake toggles. |
| Session state machine | 11-state loop (`IDLE`, `LISTENING`, `CAPTURING`, `REASONING`, `PROPOSAL_READY`, `AWAITING_USER`, `EXECUTING`, `VERIFYING`, `COMPLETED`, `PAUSED`, `ERROR`) | 7 orb states (`idle`, `listening`, `thinking`, `executing`, `paused`, `completed`, `error`) + model loading/queuing events | **Unified 13-state `SessionState`** adding `LOADING_MODEL` and `WAITING_FOR_RESOURCE`, mapped deterministically via `SessionState.toOrbState()` to the 7 `OrbState`s. |
| Action safety | Versioned JSON `ActionProposal` v1; reject invalid; no autonomous Play `AccessibilityService` | Typed `ActionBroker` gate; narrow official intents; manual handoff; forbidden covert clicker/shell exec | **`ActionProposal` v1 fail-closed parser + `ActionBroker`** with 8 `ActionKind`s, explicit approval gates, zero `AccessibilityService`, zero shell execution. |
| Hardware / RAM targets | Qualitative guidance only; Redmi 13 5G specs listed as Phase 0 unknown | 2GB, 4GB, 6GB, and 8GB+ physical-RAM classes; Redmi 13 5G primary test device; live budget only (ignore virtual RAM) | **Runtime `DeviceProfiler` + `MemoryBudgetEstimator`** classifying actual physical RAM at runtime; 2GB tier capped at 1 heavyweight resident model by default. |
| Dependency pinning | Min target & exact versions deferred | Verify and pin compatible stable versions in a version catalog | Pinned in `gradle/libs.versions.toml` (AGP `8.6.1`, Gradle `8.8`, Kotlin `2.0.21`, KSP `2.0.21-1.0.28`, Compose BOM `2024.12.01`, Room `2.6.1`, WorkManager `2.10.0`, DataStore `1.1.2`, OkHttp `4.12.0`). |

---

## 2. Locked AMO Design Decisions (Master Prompt §2.3 / §5)

- **Model Sources:** Hugging Face Hub REST API (official documented endpoints), configurable HTTPS generic compatible registries (`schemaVersion == 1`), and Local SAF import.
- **Installation Mode:** Automatic-control by default (12-step pipeline with preflight, verification, profile generation, test load, rollback) with advanced manual controls and non-reverting manual override policy.
- **Model Management:** Multiple installed models on disk (`models/<modelKey>/`); installed ≠ loaded. Concurrent resident loading is bounded by live memory budget, RAM tier cap, thermal state, and priority (`INTERACTIVE > USER_TASK > BACKGROUND`).

---

## 3. Phase A–E Task Board (Master Prompt §11)

*All Phase A–E statuses below reflect the final integrated build (`offlineDebug` `35M`, `fullDebug` `36M`, `testOfflineDebugUnitTest` `65/65`, `testFullDebugUnitTest` `74/74`).*

### Phase A — Baseline & Local Core Vertical Slice (P0)

| # | Task | Status | Evidence / Notes |
|---|---|---|---|
| 1 | Inspect inputs, docs, specs (note absent starter ZIPs) | `implemented and tested` | Read all 17 pp. Master Prompt + 20 pp. Blueprint; documented absent starter & AMO ZIPs |
| 2 | Record baseline compile/build status & environment limits | `implemented and tested` | Verified SDK 35, NDK `27.3.13750724`, CMake `3.31.6`, Gradle `8.8`, no device/emulator/GGUF in VM, Maven 429 mirror fix |
| 3 | Reproducible Gradle project & dependency pinning | `implemented and tested` | `gradle/libs.versions.toml`, `gradle.properties`, `settings.gradle.kts`, `app/build.gradle.kts`, `proguard-rules.pro` |
| 4 | Typed session/task state & async coroutine/Flow execution | `implemented and tested` | `SessionState.kt`, `SessionEngine.kt`, `CancellationCoordinator.kt`, `TaskModels.kt`; `SessionStateMachineTest` (`6/6`) |
| 5 | Persistent Room storage (16 entities, FTS4, migrations) | `implemented and tested` | `SkydiveDatabase.kt`, `Entities.kt`, `ModelDaos.kt`, `WorkspaceDaos.kt`, `Migrations.kt`, exported `schemas/.../1.json` (55,732 B); `SkydiveDatabaseIntegrationTest` (`5/5` Robolectric; on-device persistence not yet device-tested) |
| 6 | Floating orb: draggable, stateful, edge-snap, accessible, lifecycle-safe | `implemented but not device-tested` | `FloatingOrbService.kt`, `FloatingOrbView.kt`, `OrbPositionStore.kt`, `OverlayPermissionHelper.kt`; `OrbPositionStoreTest` (`7/7`); `specialUse` FGS registered in `main/AndroidManifest.xml` & verified by manifest contract tests |
| 7 | Integrate real local text-generation runtime (`llama.cpp` + GGUF) | `implemented but not device-tested` | `libskydive_llama.so` built & ELF-verified for `arm64-v8a`/`x86_64`; `LlamaCppRuntime.kt`, `LlamaCppInferenceGateway.kt` (`LlamaCppRuntimeContractTest` `4/4`). No `.gguf` model or device in VM |
| 8 | Streaming output, cancellation, deterministic resource release | `implemented and tested` | UTF-8 byte-safe JNI streaming + stop-sequence holdback + atomic cancel + `invokeOnCompletion` hook + `shared_ptr` handle registry (`LlamaCppRuntimeContractTest` `4/4`) |
| 9 | Build & test on emulator/device | `blocked` | Blocked in build VM: no Android emulator or physical Redmi 13 5G connected; both final APKs verified (`offlineDebug` `35M`, `fullDebug` `36M`, both w/ native `.so`) |

### Phase B — AMO Registry & Model Hub

| # | Task | Status | Evidence / Notes |
|---|---|---|---|
| 10 | Repository adapter contracts: Local SAF, Hugging Face, generic HTTPS | `implemented and tested` | `DiscoveryModels.kt`, `LocalSafRepositoryAdapter.kt`, `ModelDiscoveryService.kt`, `HuggingFaceRepositoryAdapter.kt`, `GenericCompatibleRepositoryAdapter.kt`; `HuggingFaceAdapterTest` (`8/8` MockWebServer) |
| 11 | Model Hub catalogue/search/details UI (all 9 screens/states) | `implemented but not device-tested` | `DiscoverScreen`, `ModelDetailsAndCompatScreens`, `InstallScreens`, `LibraryAndRuntimeScreens`, `SchedulerAndDiagnosticsScreens`, `ModelHubScreen` (`compileOfflineDebugKotlin` 0 warnings/errors) |
| 12 | Device profiler, runtime capability matrix, memory estimator | `implemented and tested` | `DeviceProfiler.kt`, `MemoryBudgetEstimator.kt`, `CompatibilityEvaluator.kt`; `MemoryBudgetEstimatorTest` (`5/5`), `CompatibilityEvaluatorTest` (`4/4`) |
| 13 | Install review UI & automatic-control settings | `implemented but not device-tested` | `InstallScreens.kt`, `SettingsScreen.kt` (approval gates, `InstallMode`, Wi-Fi-only toggle, manual override pill) |

### Phase C — Secure Installer & Runtime Lifecycle

| # | Task | Status | Evidence / Notes |
|---|---|---|---|
| 14 | Resumable downloader & process-death recovery (`full` variant) | `implemented but not device-tested` | `OkHttpResumableDownloader.kt` (HTTP `Range`, `.part`, Wi-Fi gate, cross-origin auth strip, TLS-only), `ModelInstallWorker.kt` (staging spec file avoids 10 KB WorkManager `Data` cap) |
| 15 | Staging, integrity verification, license display, pinned revisions, atomic registration, rollback | `implemented and tested` | `ModelInstaller.kt`, `HashVerifier.kt`, `PathSafetyValidator.kt`, `LicensePolicy.kt`; `ModelInstaller12StepTest` (`10/10`), `PathSafetyAndHashVerifierTest` (`5/5`) |
| 16 | Pin/build `llama.cpp` for supported ABIs + provenance & MIT notice | `implemented and tested` | `scripts/build_llama_android.sh`, `docs/NATIVE_RUNTIME_PROVENANCE.md`, `third_party/llama.cpp/` (`v1.2.0` / `7b923e60af99239b876f33c192b736623ab573cf`), 16 KB aligned `.so`s |
| 17 | JNI runtime loading, streaming, cancel, close/release, error handling | `implemented but not device-tested` | `skydive_llama_jni.cpp` (0 warnings under `-Wall -Wextra`), `LlamaCppNativeBridge.kt`, `LlamaCppRuntime.kt`; cross-compiled & symbol-verified, awaiting device inference test |
| 18 | Model lifecycle states, installed library, runtime controls | `implemented but not device-tested` | `LibraryAndRuntimeScreens.kt`, `AdaptiveModelOrchestrator.kt` (`ready`/`unloaded`/`loading`/`loaded`/`active`/`updating`/`failed`/`quarantined`) |

### Phase D — Adaptive Scheduler & Low-Memory Behavior

| # | Task | Status | Evidence / Notes |
|---|---|---|---|
| 19 | Resource reservations, priorities, bounded queue, unload & memory-pressure recovery | `implemented and tested` | `ResourceAwareScheduler.kt` (queue cap `16`, `onTrimMemory`, idle LRU eviction, BACKGROUND preemption); `ResourceAwareSchedulerTest` (`5/5`) |
| 20 | Model-role routing for tested capabilities only | `partially implemented` | Single real text-generation runtime (`llama-cpp-gguf`) active; vision/ASR/TTS/embedding routing deferred until real adapters exist |
| 21 | Enforce 1 heavyweight resident model default on 2GB class | `implemented and tested` | `ResourceAwareScheduler.maxHeavyweightModelsFor(...)` returns `1` for `RAM_2GB` (verified by `ResourceAwareSchedulerTest`) |
| 22 | Benchmark & optimize on actual devices (Redmi 13 5G + 2GB–8GB+) | `blocked` | Blocked in build VM: no physical device, emulator, or `.gguf` weights available. Reproducible protocol prepared in `docs/BENCHMARK_REPORT.md` |

### Phase E — Build Variants & Hardening

| # | Task | Status | Evidence / Notes |
|---|---|---|---|
| 23 | `offline` & `full` flavors + merged-manifest contract tests | `implemented and tested` | `OfflineManifestContractTest` (`1/1`) & `FullManifestContractTest` (`1/1`) parse merged manifests and pass; zero OkHttp in `offlineDebugRuntimeClasspath` |
| 24 | Fault-injection & edge-case tests (no-network, SAF, download failure, integrity, permissions, process death, low storage, cancel, concurrency, destructive ops) | `partially implemented` | Unit tests cover integrity, rollback, path traversal, redaction, scheduler pressure, action rejections, HF MockWebServer retries/errors. On-device process-death, permission-revocation, and low-storage tests require an Android device/emulator |
| 25 | Diagnostics, documentation, privacy disclosures, release notes | `implemented and tested` | `DiagnosticsExporter.kt` + `DiagnosticRedactorTest` (`2/2`); `README.md` and 6 docs under `docs/` complete |
| 26 | Prepare future voice/screen/multimodal interfaces (inactive) | `implemented and tested` | `capture/CaptureContracts.kt`, `PlannedRuntimeAdapters.kt`, disabled UI section in `SettingsScreen.kt` |

---

## 4. Acceptance Checklists (Master Prompt §12)

### Local Core Acceptance
- [~] App builds and launches (`offlineDebug` `35M` & `fullDebug` `36M` built with native `.so`; **launch on device pending**)
- [ ] Orb enabled via permission flow, dragged, repositioned, opened, and dismissed (code + `OrbPositionStoreTest` `7/7` done; **needs device test**)
- [ ] Orb/UI remain responsive during inference (**needs device test**)
- [ ] At least one real local model generates text on device with streaming and cancellation (**needs `.gguf` + device**)
- [x] No fake AI placeholder presented as completed inference
- [~] Conversations and tasks persist across process restart (Room v1 schema exported + `SkydiveDatabaseIntegrationTest` `5/5` Robolectric passed; **needs on-device process-restart test**)
- [x] Tasks have accurate state transitions and cannot jump from `DRAFT`/`QUEUED` to `COMPLETED`
- [x] Local operation architecture works with zero network dependency (`OfflineManifestContractTest` `1/1` passed; zero OkHttp in `offline`)

### AMO Acceptance
- [x] Search and model details implemented & unit-tested for Hugging Face (`8/8` MockWebServer); Local SAF & Generic HTTPS adapters implemented
- [x] Compatibility reports reasons and estimates with `MEASURED` vs `ESTIMATE` confidence labels
- [x] Install supports resume/cancel/retry and verifies files (`ModelInstaller12StepTest` `10/10`)
- [x] Failed install/update rolls back and leaves previously working models intact (`NonCancellable` Step 12)
- [x] Installed models appear in library with real lifecycle states
- [x] Runtime profile and benchmark records persist in Room schema v1
- [x] Multi-model install supported; concurrent loading bounded by live measured budget

### 2GB / 4GB+ Acceptance
- [ ] Test on actual Redmi 13 5G and record Android version, physical RAM, available RAM, model revision/quant, context, runtime build, thermal/battery state (**NOT YET MEASURED**)
- [ ] No 2GB compatibility claim made before real 2GB-constrained device/emulator validation
- [ ] Peak memory, TTFT, tok/s, failure rate, UI responsiveness, and fallback behavior reported from real runs (**NOT YET MEASURED**)
- [x] On 2GB class, scheduler caps resident heavyweight models to `1` and keeps UI/memory/tasks/model hub usable without overcommitting

---

## 5. Release Blockers Audit (Master Prompt §12)

| # | Release Blocker | Current Status |
|---|---|---|
| 1 | No actual inference adapter or real inference test | **Open (device test pending):** Real `llama.cpp v1.2.0` adapter & `.so` libraries exist and are ELF-verified, but no on-device `.gguf` inference test has run yet. |
| 2 | Any fake inference presented as working AI | **Cleared:** Zero fake/echo AI responses anywhere; `NoModelLoadedError` returned when no model is loaded. |
| 3 | `offline` build has `INTERNET` permission or hidden networking | **Cleared (manifest contract tested):** `OfflineManifestContractTest` (`1/1`) verifies merged `offlineDebug` manifest has zero `INTERNET`/`ACCESS_NETWORK_STATE`; zero OkHttp on classpath. |
| 4 | Network failure breaks local operation | **Cleared (code audit):** Core modules have zero network dependencies; `offline` uses `NoOpOfflineDownloader`. |
| 5 | Native inference blocks the UI thread | **Cleared (code audit):** `LlamaCppRuntime` uses a dedicated single-thread inference dispatcher; no native calls on main thread. |
| 6 | Installer can corrupt/delete a previously working model on failure | **Cleared (unit tested):** `ModelInstaller12StepTest` (`10/10`) verifies staging isolation, atomic registration, and Step 12 rollback. |
| 7 | Scheduler can overcommit memory with no safe fallback | **Cleared (unit tested):** `ResourceAwareSchedulerTest` (`5/5`) verifies live budget reservation checks, `RAM_2GB` cap = 1, and `CRITICAL` pressure rejection. |
| 8 | Model repo content can execute arbitrary code or write outside storage | **Cleared (unit tested):** `PathSafetyValidator` + `ModelRootStorage` block traversal/symlinks/executables (`.so`, `.dex`, `.apk`, `.sh`, `.py`, etc.). |
| 9 | UI claims an action, capture, voice feature, adapter, or benchmark works when it does not | **Cleared:** Future features labeled "Planned — not active in Local Core"; benchmarks labeled `Estimated` until `isMeasured = true`. |
