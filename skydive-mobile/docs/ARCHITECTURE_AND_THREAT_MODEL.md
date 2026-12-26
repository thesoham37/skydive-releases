# SKYDIVE MOBILE — Architecture & Threat Model

This document describes the clean-room modular-monolith architecture, 17-package map, state machines, cancellation invariant, fail-closed `ActionBroker`, 12-step model installer transaction, `offline`/`full` network isolation boundary, threat model, and cryptographic/redaction protections implemented under `com.soham.skydive`.

---

## 1. High-Level Architecture Diagram

```mermaid
flowchart TD
    subgraph UI["Presentation & Overlay Layer (Main Thread Only)"]
        AppShell["ui/ — SkydiveAppShell & Compose Screens"]
        HubUI["modelhub/ — 9 AMO Model Hub Screens"]
        Orb["overlay/ — FloatingOrbService & FloatingOrbView"]
    end

    subgraph Core["Session, Task, Memory & Safety Layer"]
        Session["session/ — DefaultSessionEngine & CancellationCoordinator"]
        Task["task/ — TaskManager & TaskStateMachine"]
        Memory["memory/ — RoomMemoryRepository & ContextAssembler"]
        Actions["actions/ — ActionProposalParser & ActionBroker"]
        Capture["capture/ — Inactive Voice & MediaProjection Contracts"]
    end

    subgraph AMO["Adaptive Model Orchestrator (AMO)"]
        Orch["orchestration/ — AdaptiveModelOrchestrator & ResourceAwareScheduler"]
        Compat["compatibility/ — DeviceProfiler & MemoryBudgetEstimator"]
        Install["installation/ — 12-Step ModelInstaller & ModelInstallWorker"]
        Disc["discovery/ — ModelDiscoveryService & LocalSafRepositoryAdapter"]
        Bench["benchmark/ — LatencyTracker, BenchmarkHarness & DiagnosticsExporter"]
    end

    subgraph Runtime["Native Inference Boundary (Dedicated Dispatcher)"]
        Rt["runtime/ — LlamaCppRuntime & LlamaCppInferenceGateway"]
        JNI["cpp/ — skydive_llama_jni.cpp (libskydive_llama.so)"]
        Llama["third_party/llama.cpp v1.2.0 (static, CPU-only)"]
    end

    subgraph Data["Persistence & Security Boundary"]
        DB["storage/ — SkydiveDatabase (Room v1, 16 Entities, FTS4)"]
        Store["storage/ — ModelRootStorage (Canonical Path Guard)"]
        Prefs["storage/ — DataStoreUserPreferencesRepository"]
        Sec["security/ — KeystoreCrypto, HashVerifier, PathSafetyValidator, LicensePolicy, DiagnosticRedactor"]
    end

    subgraph FullOnly["full Flavor Only (Excluded from offline)"]
        HF["discovery/ — HuggingFaceRepositoryAdapter"]
        Gen["discovery/ — GenericCompatibleRepositoryAdapter"]
        DL["installation/ — OkHttpResumableDownloader (TLS-only)"]
    end

    AppShell --> Session
    AppShell --> Task
    AppShell --> Memory
    AppShell --> Actions
    HubUI --> Disc
    HubUI --> Install
    HubUI --> Orch
    HubUI --> Bench
    Session -->|OrbStateBridge| Orb
    Session --> Rt
    Session -.->|inactive| Capture
    Rt --> JNI --> Llama
    Orch --> Compat
    Orch --> Rt
    Install --> Disc
    Install --> Store
    Install --> DB
    Install --> Sec
    Disc --> FullOnly
    Install --> DL
    Task --> DB
    Memory --> DB
    Actions --> DB
    Bench --> DB
    Bench --> Sec
    Store --> Sec
    AppShell --> Prefs
    Orb --> Prefs
```

---

## 2. 17-Package Modular Monolith Map (`com.soham.skydive`)

Single `:app` Gradle module with strict package-level ownership and dependency boundaries:

| # | Package | Key Classes / Responsibilities |
|---|---|---|
| 1 | `app/` | `SkydiveApplication`, `SkydiveAppContainer` (lazy DI wiring + `ModelInstallWorkerDependencies`), `SkydiveViewModel`, `MainActivity` (SAF `OpenDocument`, orb toggle, redacted share intent), `VariantConfig` (per flavor) |
| 2 | `ui/` | `SkydiveTheme`, `UiModels`, `SkydiveComponents`, `ChatScreen`, `TasksScreen`, `MemoryScreen`, `SettingsScreen`, `SkydiveAppShell` |
| 3 | `overlay/` | `OverlayPermissionHelper`, `OrbPositionStore`, `FloatingOrbView`, `FloatingOrbService` (`OrbStateBridge`) |
| 4 | `session/` | `SessionState`, `OrbState`, `SessionStateMachine`, `SessionEvent`, `LatencyTrace` (`t0`–`t11`), `CancellationCoordinator`, `InferenceGateway`, `DefaultSessionEngine` |
| 5 | `task/` | `TaskState`, `TaskStateMachine`, `RoomTaskRepository`, `TaskManager` (optimistic revision checks & durable event history) |
| 6 | `memory/` | `RoomMemoryRepository` (FTS4 keyword search, JSON export, clear controls), `TokenEstimator`, `ContextBudget`, `ContextAssembler` |
| 7 | `modelhub/` | `ModelHubModels`, `DiscoverScreen`, `ModelDetailsAndCompatScreens`, `InstallScreens`, `LibraryAndRuntimeScreens`, `SchedulerAndDiagnosticsScreens`, `ModelHubScreen` |
| 8 | `discovery/` | `DiscoveryModels`, `LocalSafRepositoryAdapter`, `ModelDiscoveryService`, `FlavorDiscoveryProvider`; `full` source set adds `HuggingFaceRepositoryAdapter`, `GenericCompatibleRepositoryAdapter` |
| 9 | `compatibility/` | `DeviceProfiler` (`RamClass`, live `ActivityManager.MemoryInfo`, thermal, ABIs, `StatFs`), `MemoryBudgetEstimator`, `CompatibilityEvaluator` |
| 10 | `installation/` | `DownloaderContract`, `NoOpOfflineDownloader`, `InstallerModels`, `ModelInstaller` (12 steps), `ModelInstallWorker`; `full` adds `OkHttpResumableDownloader` |
| 11 | `runtime/` | `RuntimeContracts`, `LlamaCppNativeBridge`, `LlamaCppRuntime`, `LlamaCppInferenceGateway`, `PlannedRuntimeAdapters` (`LiteRT-LM`, `ONNX Runtime` inactive) |
| 12 | `orchestration/` | `SchedulerModels`, `ResourceAwareScheduler`, `AdaptiveModelOrchestrator` (`onTrimMemory`, priority queue, manual override policy) |
| 13 | `storage/` | `StorageEnums`, `Entities` (16 entities incl. `MemoryFtsEntity`), `ModelDaos`, `WorkspaceDaos`, `Migrations`, `SkydiveDatabase`, `ModelRootStorage`, `DataStoreUserPreferencesRepository` |
| 14 | `benchmark/` | `LatencyTracker` (`p50`/`p95` nearest-rank), `BenchmarkHarness` (`isMeasured = true` only on real native run), `DiagnosticsExporter` |
| 15 | `actions/` | `ActionSchema` (`ActionProposal` v1, 8 `ActionKind`s), `ActionProposalParser` (fail-closed), `ActionBroker` |
| 16 | `capture/` | `CaptureContracts` (`InactiveScreenCaptureProvider`, `InactiveVoiceInputProvider`, `InactiveVoiceOutputProvider`) |
| 17 | `security/` | `HashVerifier`, `KeystoreCrypto`, `DiagnosticRedactor`, `PathSafetyValidator`, `LicensePolicy` |

---

## 3. Session State Machine (13 States → 7 Orb States)

Implemented in `session/SessionState.kt`. Invalid transitions fail explicitly via `SessionStateMachine.transition(from, to)`.

| `SessionState` (13) | Mapped `OrbState` (7) | Orb Accessibility Label | Terminal? | Purpose |
|---|---|---|---|---|
| `IDLE` | `IDLE` | `"Skydive idle"` | No | No active session; animation loop stopped |
| `LISTENING` | `LISTENING` | `"Skydive listening"` | No | Reserved for future on-device voice ASR |
| `CAPTURING` | `LISTENING` | `"Skydive listening"` | No | Reserved for future per-session `MediaProjection` |
| `LOADING_MODEL` | `THINKING` | `"Skydive thinking"` | No | Off-main-thread native model initialization |
| `WAITING_FOR_RESOURCE` | `THINKING` | `"Skydive thinking"` | No | Queued in `ResourceAwareScheduler` behind active work |
| `REASONING` | `THINKING` | `"Skydive thinking"` | No | Local `llama.cpp` token generation / planning |
| `PROPOSAL_READY` | `THINKING` | `"Skydive thinking"` | No | Validated `ActionProposal` v1 parsed; nothing executed yet |
| `AWAITING_USER` | `PAUSED` | `"Skydive paused"` | No | Waiting for explicit user approval/edit/reject |
| `PAUSED` | `PAUSED` | `"Skydive paused"` | No | User-paused or memory-pressure-paused session |
| `EXECUTING` | `EXECUTING` | `"Skydive executing"` | No | Executing an approved narrow Android intent |
| `VERIFYING` | `EXECUTING` | `"Skydive executing"` | No | Reserved for post-action verification |
| `COMPLETED` | `COMPLETED` | `"Skydive completed"` | Yes | Task/reply outcome persisted; resources released |
| `ERROR` | `ERROR` | `"Skydive error"` | Yes | Explicit typed `SessionError` recorded; resources released |

`TaskStateMachine` (`task/TaskModels.kt`) independently enforces durable optimistic-concurrency transitions via `TaskEntity.revision` and forbids invalid shortcuts such as `DRAFT`/`QUEUED` → `COMPLETED`.

---

## 4. Single Stop Cancellation Invariant

A single user-visible **Stop** action (in the Chat composer, persistent `ActiveRunStopBanner`, or floating orb notification/long-press) executes `CancellationCoordinator`:

1. Cancels the active coroutine inference `Job`, triggering `LlamaCppRuntime`'s `Job.invokeOnCompletion` hook immediately.
2. Calls `LlamaCppNativeBridge.nativeRequestCancel(handle)` (wait-free `std::atomic<bool>` flag), which is polled per batch/token AND via `llama_set_abort_callback` inside `libskydive_llama.so`.
3. Invokes registered capture/audio stop hooks (no-op in Local Core; reserved for future `MediaProjection`/mic teardown).
4. Dismisses any pending unapproved `ActionProposal`s so nothing executes after manual interruption.
5. Releases held session/resource reservations back to `ResourceAwareScheduler`.
6. Transitions state cleanly to `IDLE` / `PAUSED` and records `stopToQuiescentMs` in diagnostics.

No generation or queued action continues after manual Stop. Native handles use a `std::shared_ptr` registry preventing double-free or use-after-free when cancel/close races with active generation.

---

## 5. `ActionProposal` v1 & Fail-Closed `ActionBroker`

Model output is **untrusted declarative text**, never executable authority.

```json
{
  "schema_version": 1,
  "task_id": "local-task-id",
  "action_id": "step-01",
  "kind": "open_app | open_url | share_text | draft_email | set_alarm | copy_text | wait | manual_handoff",
  "target": { "package_name": null, "url": null, "label": null },
  "arguments": {},
  "expected_state": "Target app is open",
  "risk": "low | elevated | sensitive",
  "approval_required": true,
  "human_summary": "Open the selected app"
}
```

- **Strict parsing (`ActionProposalParser.kt`):** rejects unknown `schema_version`, unknown `kind`, extra/unrecognized JSON keys, forbidden keys, and shell-injection patterns.
- **Broker gate (`ActionBroker.kt`):** checks action kind, required Android permissions, explicit user approval (mandatory for `ELEVATED`, `SENSITIVE`, or `approvalRequired == true`), app availability, and API support.
- **Execution surface:** narrow official Android intents / platform APIs (`ACTION_VIEW`, `ACTION_SEND`, `ACTION_SENDTO`, `ACTION_SET_ALARM`, `ClipboardManager`, `getLaunchIntentForPackage`). Anything unsupported returns `ActionExecutionOutcome.ManualHandoff` with clear user instructions.
- **Forbidden:** autonomous `AccessibilityService` clickers, shell/command execution, credential capture, hidden actions.

---

## 6. 12-Step Installer Transaction & Rollback Flow

Implemented in `installation/ModelInstaller.kt` (`InstallStep` enum, Master Prompt §5.3):

1. **`RESOLVE_REVISION`** — Require exact pinned revision (40-char commit SHA for remote repos).
2. **`CHECK_LICENSE_AND_PROVENANCE`** — Classify via `LicensePolicy` (`APACHE_2_0`, `MIT`, `BSD`, `LLAMA_COMMUNITY`, `GEMMA_TERMS`, `CUSTOM_REVIEW_REQUIRED`, `UNKNOWN`); enforce `LICENSE_ACCEPTANCE` gate when required.
3. **`PREFLIGHT_CHECKS`** — Verify free storage (`StatFs`), ABI compatibility, live memory budget (ignoring virtual RAM), `LARGE_DOWNLOAD` (default 250 MiB), `MOBILE_DATA`, and `DESTRUCTIVE_REPLACE` approval gates.
4. **`SELECT_RUNTIME_ADAPTER`** — Match only bundled, trusted runtime adapters (`llama-cpp-gguf`); never download runtime code.
5. **`STAGE_FILES`** — Download (`OkHttpResumableDownloader` `.part` resume) or SAF-copy into isolated `staging/` directory.
6. **`VERIFY_INTEGRITY`** — Streaming SHA-256 via `HashVerifier` (constant-time compare). Distinguishes `PUBLISHER_VERIFIED` vs `LOCAL_COMPUTED_ONLY` vs `MISMATCH` vs `MISSING`.
7. **`VALIDATE_PATHS_AND_SIZES`** — Validate canonical path containment under model root, reject symlinks/traversal/executables, verify file sizes and GGUF magic header.
8. **`REGISTER_ATOMICALLY`** — Back up any prior working model record, atomically move verified files from `staging/` → `models/<modelKey>/`, and run `SkydiveDatabase.registerModelAtomically(...)`.
9. **`GENERATE_PROFILE`** — Compute safe runtime config within live memory budget while preserving `isUserOverridden == true` settings.
10. **`TEST_LOAD_AND_BENCHMARK`** — Execute bounded `ModelTestLoadHook` load + short inference check when native runtime is available; collect real metrics.
11. **`ACTIVATE_READY`** — Mark model `READY` only if all prior checks pass.
12. **`ROLLBACK`** — Executed in `NonCancellable` context on any failure: deletes staged files, cleans up partial moves, and restores any previously working model intact.

---

## 7. `offline` vs `full` Network Isolation Boundary

| Boundary Layer | `offline` | `full` |
|---|---|---|
| Gradle dependencies | Zero OkHttp (`fullImplementation` only) | `com.squareup.okhttp3:okhttp:4.12.0` |
| `AndroidManifest.xml` | `tools:node="remove"` on `INTERNET` & `ACCESS_NETWORK_STATE` | Declares `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE_DATA_SYNC` |
| Transport security | No network sockets at all | `network_security_config.xml` (`cleartextTrafficPermitted="false"`, system CAs only) |
| `VariantConfig` | `IS_NETWORK_ALLOWED = false`, `[LOCAL_SAF]` | `IS_NETWORK_ALLOWED = true`, `[LOCAL_SAF, HUGGING_FACE, GENERIC_REPOSITORY]` |
| `FlavorDiscoveryFactory` | `LocalSafRepositoryAdapter` + `NoOpOfflineDownloader` | Adds HF + Generic HTTPS adapters + `OkHttpResumableDownloader` |
| Redirect / auth handling | N/A | Manual redirects strictly blocking HTTPS→HTTP downgrades; strips auth headers cross-origin |

Static `rg` audit confirmed zero `okhttp`, `HttpURLConnection`, `URLConnection`, `Socket`, `Retrofit`, or `Ktor` references in `main/` and `offline/` discovery/installation packages.

---

## 8. Threat Model

| Asset / Untrusted Input | Threat | Implemented Mitigation |
|---|---|---|
| **Repository metadata & model cards** | Oversized JSON DoS, control-char injection, spoofed URLs, fake compatibility claims | 4 MiB body cap, strict non-lenient JSON, control-char stripping & length caps, HTTPS-only URL checks, explicit `VERIFIED` / `ESTIMATED` / `UNKNOWN` provenance labels |
| **Model weight files (`.gguf`)** | Corrupt/tampered weights, forged hashes, malicious metadata, OOM crash | Constant-time SHA-256 (`HashVerifier`), `PUBLISHER_VERIFIED` vs `LOCAL_COMPUTED_ONLY` labels, GGUF magic + `no_alloc` header inspection, live memory preflight & rollback |
| **Downloaded archives / filenames** | Zip-slip, path traversal (`../`), symlink escape, hidden executables (`.so`, `.dex`, `.apk`, `.sh`, `.py`, `.bin`) | `PathSafetyValidator` allowlist/denylist + `ModelRootStorage` canonical path & symlink check; zero downloaded code execution |
| **Network downloads (`full`)** | MITM downgrade, token leakage on redirect, unbounded retries, cellular bill shock | TLS-only `network_security_config.xml`, manual HTTPS-only redirects, cross-origin auth stripping, `429`/`Retry-After` backoff, `Wi-Fi only` default + `MOBILE_DATA` gate |
| **User prompts & local memory** | Accidental leakage via backups, diagnostics, or cloud telemetry | Zero telemetry/cloud; `allowBackup="false"` + `backup_rules.xml` + `data_extraction_rules.xml`; `DiagnosticRedactor` scrubs prompt/memory bodies before export |
| **Model outputs (action proposals)** | Prompt injection triggering arbitrary intents, shell commands, or silent actions | `ActionProposalParser` strict fail-closed JSON v1, forbidden-key/shell-injection checks, `ActionBroker` risk + explicit user approval gate, no `AccessibilityService` |
| **Task payloads & sensitive artifacts** | Unencrypted local data at rest, key invalidation crashes | `KeystoreCrypto` AES-256-GCM helper (hardware-backed Android Keystore when available) with explicit `KeyInvalidated` & `AEADBadTagException` handling |
| **Local logs & exported diagnostics** | Leaking paths, `hf_`/`sk-`/`AIza`/`ghp_` keys, Bearer tokens, private `.gguf`/`.db` filenames | `DiagnosticRedactor` regex + field-key redaction applied in `DiagnosticsExporter` |

---

## 9. Keystore Encryption, Backup Exclusions & Redaction

- **`KeystoreCrypto` (`security/KeystoreCrypto.kt`):** Uses `AndroidKeyStore` with alias `skydive_local_data_aes256_gcm`, `AES/GCM/NoPadding`, 256-bit key, randomized encryption, 12-byte GCM IV prepended to ciphertext + 128-bit auth tag, optional AAD support, and typed `CryptoResult` (`Success`, `KeyInvalidated`, `Failure`). Note: Keystore runtime behavior is `implemented but not device-tested` (not yet exercised on Android hardware).
- **Backup & Extraction Exclusions:** `android:allowBackup="false"` in `app/src/main/AndroidManifest.xml`, backed by both `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` (cloud-backup and device-transfer), excluding `database`, `file/models`, `file/staging`, `sharedpref`, and `root/datastore`.
- **`DiagnosticRedactor` (`security/DiagnosticRedactor.kt`):** Scrubs Bearer headers, secret key-value fields, known API key prefixes (`hf_`, `sk-`, `AIza`, `ghp_`, `gho_`), prompt/memory bodies, absolute filesystem paths, and private model/keystore/DB filenames (`.gguf`, `.safetensors`, `.litertlm`, `.pem`, `.key`, `.jks`, `.keystore`, `.db`, `.sqlite`, `.sqlite3`, `.env`). Verified by `DiagnosticRedactorTest` (`2/2`).
