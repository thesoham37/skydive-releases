# SKYDIVE MOBILE Android APK Releases & Source

## Latest: SKYDIVE MOBILE v0.5.0-alpha (`versionCode 6` — One-Click Universal Model Installer & Marketplace)

- **[GitHub Release v0.5.0-alpha](https://github.com/thesoham37/skydive-releases/releases/tag/v0.5.0-alpha)**
- **[Direct Download — Full Release APK (17.9 MiB, Recommended)](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.5.0-alpha-full-release.apk)**
- **[Direct Download — Offline Release APK (17.7 MiB, Zero `INTERNET`)](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.5.0-alpha-offline-release.apk)**
- **[Clean Source ZIP](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.5.0-alpha-source.zip)**
- **[SHA256SUMS-v0.5.0-alpha.txt](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SHA256SUMS-v0.5.0-alpha.txt)**

### What's New in `v0.5.0-alpha`
- **Universal 15-Category Hugging Face Marketplace:** Search across `Language`, `Reasoning`, `Coding`, `Vision`, `OCR`, `Audio / Speech`, `Video`, `Image Gen`, `Audio Gen`, `Embedding`, `Reranking`, `Classification`, `Translation`, `Scientific`, and `All` using real Hugging Face `pipeline_tag` / `filter` hints.
- **8-State Universal Compatibility Classifier:** Classifies every repo honestly into `Ready to install`, `Needs runtime` (ONNX/LiteRT-LM/LiteRT), `Needs conversion` (safetensors/PyTorch), `Hardware limit`, `Too much RAM`, `Missing deps` (e.g. VLM `mmproj`), `Gated / Private`, or `Unsupported`.
- **One-Click `Download & Install`:** Automatically fetches fresh `?blobs=true` metadata, picks the best mobile quantization (`Q4_K_M` → `Q4_K_S` → `Q4_0` → smallest fit), checks live RAM/storage/ABI/license, and either starts the full 12-step installer immediately (safe permissive models under `250 MiB`) or opens the pre-filled confirmation sheet (substantial downloads/licenses).
- **Modular Runtime Registry & Capability Router (`marketplace/`):** Honestly distinguishes bundled `llama.cpp v1.2.0` + external `PocketPal AI` (text-only) from planned `LiteRT-LM`, `LiteRT`, and `ONNX Runtime Mobile` adapters. Safe non-executable extension support (`onnx`, `tflite`, `task`) added to `PathSafetyValidator` (executables remain blocked).
- **Floating ORB & Signing Preserved:** Existing ORB untouched; signed with the exact same RSA-2048 release certificate (`faf3c2e2...fb443`) for seamless in-place upgrade from `v0.3.1-alpha` / `v0.4.0-alpha`.

### Verification & Checksums (`v0.5.0-alpha`)
- **Tests:** `offline` **85/85 passed** (18 classes), `full` **97/97 passed** (21 classes), `0` failures, `0` errors, `0` skipped
- `SKYDIVE_MOBILE-v0.5.0-alpha-full-release.apk`: `929bc428df26b42c43c210a5eb77e2c6cf5f1f9559f943ee1be60a479a6fd075`
- `SKYDIVE_MOBILE-v0.5.0-alpha-offline-release.apk`: `7a544657a0e2c1ec9b79424f92548b13cf032750155ba13e153c2bb783f75e5d`
- `SKYDIVE_MOBILE-v0.5.0-alpha-source.zip`: `0632098055f9e728a82e3dc48b6313a688690d98fa6b2bb14bc35cb86be06d0c`

---

## Previous: SKYDIVE MOBILE v0.4.0-alpha (`versionCode 5` — Master Repair & Autonomous AI Agent)

- **[GitHub Release v0.4.0-alpha](https://github.com/thesoham37/skydive-releases/releases/tag/v0.4.0-alpha)**
- **[Direct Download — Full Release APK (17.9 MiB, Recommended)](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.4.0-alpha-full-release.apk)**
- **[Direct Download — Offline Release APK (17.7 MiB, Zero `INTERNET`)](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.4.0-alpha-offline-release.apk)**
- **[Clean Source ZIP](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.4.0-alpha-source.zip)**
- **[SHA256SUMS-v0.4.0-alpha.txt](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SHA256SUMS-v0.4.0-alpha.txt)**

### Root Causes Fixed & New Capabilities in `v0.4.0-alpha`
- **Model Downloading & Auth Fixed:** `ModelDetails` & `InstallReview` now fetch Hugging Face `?blobs=true` metadata for verified sizes/hashes, offer **single-file `.gguf` quantization selection** (auto-picking `Q4_K_M` / best fit instead of downloading an entire multi-quant repo), display live download ETA, keep storage ownership explicit (`SKYDIVE Local Storage`), and forward `authTokenProvider` through `ModelInstaller` for gated/private HF repos.
- **PocketPal Sync & Model Identity Fixed:** `PocketPalProvider.health` now reactively syncs from `PocketPalHealthMonitor` (plus structured `PocketPalDiagnostics`), and Chat uses `effectiveActiveModelKey()` / `effectiveActiveModelLabel()` so PocketPal's loaded model shows accurately and respects the `2048` token cap.
- **Provider-Independent Autonomous Agent Loop (`agent/`):** Added strict `AgentProtocolParser` (`schema_version: "1"`, 12 registered tools, shell-injection rejection, loop detection), `AgentOrchestrator` (1 controlled JSON repair retry, confirmation gating for sensitive/external actions, post-execution verification, durable memory summaries), and offline TTS responses on explicit `pendingVoiceTurn` (stops immediately on Stop/Cancel).
- **Existing Floating ORB Preserved:** Appearance, animations, positioning, single-tap menu, and double-tap voice trigger remain intact.
- **Hardened Release Build:** Non-debuggable, R8-shrunk, `lintVital` passed, 16 KB page-aligned, signed with `CN=Soham, O=SKYDIVE MOBILE` (`faf3c2e2...fb443` — upgrades `v0.3.1-alpha` directly in place).

### Verification & Checksums (`v0.4.0-alpha`)
- **Tests:** `offline` **81/81 passed** (17 classes), `full` **93/93 passed** (20 classes), `0` failures, `0` errors, `0` skipped
- `SKYDIVE_MOBILE-v0.4.0-alpha-full-release.apk`: `f4fb5175acbcd68eac5d6729956ee75d22d5c470e9a6e06ade2e031d1ff74c80`
- `SKYDIVE_MOBILE-v0.4.0-alpha-offline-release.apk`: `7ef07524c440cce094de0cc742d6caea9249968fdd8fcdcf1c527d8520449178`
- `SKYDIVE_MOBILE-v0.4.0-alpha-source.zip`: `dd1d12ce10207d0f93378813f9071564897b91d6a0c964762f8d00f8e0518844`

---

## Previous: SKYDIVE MOBILE v0.3.1-alpha (`versionCode 4` — Hardened Release Build)

- **[GitHub Release v0.3.1-alpha](https://github.com/thesoham37/skydive-releases/releases/tag/v0.3.1-alpha)**
- **[Direct Download — Full Release APK (17.8 MiB, Recommended)](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.3.1-alpha-full-release.apk)**
- **[Direct Download — Offline Release APK (17.7 MiB, Zero `INTERNET`)](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.3.1-alpha-offline-release.apk)**
- **[Clean Source ZIP (785 KiB)](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.3.1-alpha-source.zip)**
- **[SHA256SUMS-v0.3.1-alpha.txt](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SHA256SUMS-v0.3.1-alpha.txt)**

### What Changed in `v0.3.1-alpha` (Fixes Debug/"Risk Data" Warning Triggers)
- **Non-debuggable release build:** `android:debuggable` removed completely (previously `true` in debug APKs).
- **Proper RSA-2048 release signature:** Signed with dedicated certificate `CN=Soham, OU=Mobile, O=SKYDIVE MOBILE, L=India, ST=India, C=IN` (SHA-256: `faf3c2e2c5a05d040181779640c3669d2030b81e5fe08af4807cd737549fb443`) instead of the publicly known `CN=Android Debug` test key.
- **R8 Minification & Resource Shrinking:** APK size cut in half (**35.4 MiB → 17.8 MiB**), with `lintVitalOfflineRelease` & `lintVitalFullRelease` passing cleanly.
- **Stripped debug/tooling exported activities:** `androidx.compose.ui.tooling.PreviewActivity` and `androidx.activity.ComponentActivity` removed from the APK; only `MainActivity` is exported.
- **First-time upgrade note:** Because the signing key changed from `CN=Android Debug` to our proper release key, **uninstall the previous debug build once** before installing `v0.3.1-alpha`.

### SHA-256 Checksums (`v0.3.1-alpha`)
- `SKYDIVE_MOBILE-v0.3.1-alpha-full-release.apk`: `3846a9d78504d3774d9777d7ab65f0e9862fa67bc089e27d398e295d7ac27535`
- `SKYDIVE_MOBILE-v0.3.1-alpha-offline-release.apk`: `8831b9f20128b11174ab89b56f5705c68403198ec26108f139cc1eca82622b19`
- `SKYDIVE_MOBILE-v0.3.1-alpha-source.zip`: `880b3cd828ad65512e174ec93a48f3199b98ff1f4e3388ba93c3ef3f1ff3fdc0`

---

## Previous: SKYDIVE MOBILE v0.3.0-alpha (`versionCode 3` — PocketPal AI Primary Engine Integration, Debug)

- **[GitHub Release v0.3.0-alpha](https://github.com/thesoham37/skydive-releases/releases/tag/v0.3.0-alpha)**
- **[Download SKYDIVE_MOBILE-v0.3.0-alpha-full-debug.apk](https://github.com/thesoham37/skydive-releases/releases/download/v0.3.0-alpha/SKYDIVE_MOBILE-v0.3.0-alpha-full-debug.apk)** (35.4 MiB — recommended; PocketPal AI primary engine + direct HF + Screen Perception + Voice + native `llama.cpp` backup)
- **[Download SKYDIVE_MOBILE-v0.3.0-alpha-offline-debug.apk](https://github.com/thesoham37/skydive-releases/releases/download/v0.3.0-alpha/SKYDIVE_MOBILE-v0.3.0-alpha-offline-debug.apk)** (35.0 MiB — strictly zero `INTERNET` / `ACCESS_NETWORK_STATE` / `okhttp3`; local SAF `.gguf` + Screen Perception + on-device Voice)
- **[Direct raw fallback — full APK](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.3.0-alpha-full-debug.apk)**
- **[Direct raw fallback — offline APK](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.3.0-alpha-offline-debug.apk)**
- **[Clean V3 Source ZIP](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.3.0-alpha-source.zip)** (785 KiB)
- **[SHA256SUMS-v0.3.0-alpha.txt](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SHA256SUMS-v0.3.0-alpha.txt)**

### What's New in `v0.3.0-alpha` (PocketPal AI Primary Engine)
- **PocketPal AI (`com.pocketpalai`, verified `v1.25.1` API) Primary Engine Layer:** `PocketPalIntegrationManager`, `PocketPalConnectionManager`, `PocketPalModelManager`, `PocketPalCapabilityRegistry`, `PocketPalHealthMonitor`, `PocketPalInferenceBridge`, and `PocketPalProvider`. Persistent pooled OkHttp SSE client (`full` flavor only; loopback-only `127.0.0.1`/`localhost` HTTP via `network_security_config.xml`), Android Keystore-encrypted optional API key, zero `Origin` header, `max_tokens` clamped to `2048`, separate `reasoning_content` parsing, and official `pocketpal://hub/run?repo_id=...&filename=...&source=skydive` deep link handoff.
- **Unified `InferenceProvider` & Controlled-Failover `ProviderRouter`:** Routes through `PocketPalProvider` (PRIMARY), fails over to `NativeInferenceProvider` (`llama.cpp`, BACKUP) when ready and modality-compatible, keeps `FutureCompatibleProvider` extensible, and **never** silently downgrades vision/audio requests to a text-only provider.
- **SAIE Orchestrator & Multimodal Gateway:** `SaieOrchestrator`, `RouterBackedInferenceGateway`, and `SkydiveMultimodalGateway` enforcing modality checks before dispatch.
- **Screen Perception (`MediaProjection` FGS):** `ScreenPerceptionEngine` + `ScreenCaptureService` (`foregroundServiceType="mediaProjection"`), per-session consent, 1 fps adaptive downscaled luma-fingerprint dedupe, volatile RAM only, Start/Pause/Resume/Stop controls, and persistent visible status pill.
- **Offline TTS & UI Wiring:** `AndroidOfflineTtsController` (prefers offline voices only), PocketPal/Active Provider status strip with `Sync` and `Screen ON` in Chat, image-attach capability check button, PocketPal Primary Engine card in Settings, and **Open in PocketPal AI Hub** button on Hugging Face model detail cards.
- **Honest PocketPal API Limitation:** Official PocketPal `v1.25.1` Local API Server (`GET /v1/models`, `POST /v1/chat/completions`) is text-only and rejects images, audio, and OpenAI `tools` with `HTTP 400`. Disable **Auto Offload/Load** in PocketPal Settings so Android backgrounding doesn't trigger `503 no_model`.

### `v0.3.0-alpha` Verification & Signing Compatibility
- **Packages:** `com.soham.skydive` (`full`) / `com.soham.skydive.offline` (`offline`), `versionCode = 3`, `minSdk = 26`, `targetSdk = 35`
- **Signing cert SHA-256 (identical to v0.1.0-alpha & v0.2.0-alpha — seamless in-place upgrade):** `5c8d91f9a700623cad77a0cea9d9f0f9bd8852c0ca74a64f245e13f1fba52912`
- **Tests:** `offline` **76/76 passed** (16 classes), `full` **88/88 passed** (19 classes; incl. `PocketPalAndProviderRouterTest` 5/5 & `FullPocketPalTransportTest` 3/3), `0` failures, `0` errors, `0` skipped
- **Lint & Alignment:** `lintOfflineDebug` **0 errors** (95 warnings); `zipalign -c -P 16 4` OK; zero `AccessibilityService` / `CAMERA` in either flavor; zero `INTERNET` / `okhttp3` in `offline`
- **SHA-256 Checksums:**
  - `SKYDIVE_MOBILE-v0.3.0-alpha-full-debug.apk`: `6ca742cc499ea25cde382da885bf47b311e01e269ab05c3e1cd4b54497157796`
  - `SKYDIVE_MOBILE-v0.3.0-alpha-offline-debug.apk`: `307bf504b0933b3db68875570ee2d937a7009e9e338a138e32d617dd246b2a18`
  - `SKYDIVE_MOBILE-v0.3.0-alpha-source.zip`: `9629d5e993d73ff98b022bae2a932cfcc58c0ccab69fb16e7d7ea9d38b88f46f`

---

## Previous: SKYDIVE MOBILE v0.2.0-alpha (`versionCode 2` — V2 Upgrade)

- **[GitHub Release v0.2.0-alpha](https://github.com/thesoham37/skydive-releases/releases/tag/v0.2.0-alpha)**
- **[Download SKYDIVE_MOBILE-v0.2.0-alpha-full-debug.apk](https://github.com/thesoham37/skydive-releases/releases/download/v0.2.0-alpha/SKYDIVE_MOBILE-v0.2.0-alpha-full-debug.apk)** (36M — recommended; direct Hugging Face discovery, resumable downloads, autonomous assistant, on-device voice)
- **[Download SKYDIVE_MOBILE-v0.2.0-alpha-offline-debug.apk](https://github.com/thesoham37/skydive-releases/releases/download/v0.2.0-alpha/SKYDIVE_MOBILE-v0.2.0-alpha-offline-debug.apk)** (35M — strictly zero `INTERNET` / `ACCESS_NETWORK_STATE`; local SAF `.gguf` import + on-device voice)
- **[Direct raw fallback — full APK](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.2.0-alpha-full-debug.apk)**
- **[Direct raw fallback — offline APK](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.2.0-alpha-offline-debug.apk)**
- **[Clean V2 Source ZIP](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.2.0-alpha-source.zip)** (732 KiB)
- **[SHA256SUMS-v0.2.0-alpha.txt](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SHA256SUMS-v0.2.0-alpha.txt)**

### What's New in V2 (`0.2.0-alpha`)
- **Hybrid Autonomous Execution:** Multi-step `NaturalLanguagePlanner` + `AutonomousExecutor` integrated with `TaskManager`, `MemoryRepository`, `ActionBroker`, and local `llama.cpp` inference. Runs ordinary low-risk steps automatically while pausing for explicit user approval on elevated/sensitive/external actions (`share`, `email`, `open_url`, manual handoff). Full Pause/Resume/Cancel + live step progress card.
- **Floating Orb & On-Device Voice Upgrade:** Single tap opens a compact floating interaction menu (`Assistant`, `Voice command`, `Stop active command`, `Dismiss orb`); double tap immediately launches on-device voice input (`IDLE → LISTENING → TRANSCRIBING → UNDERSTANDING → PLANNING → EXECUTING → COMPLETED`) with live RMS waveform animation and zero silent audio upload (`SpeechRecognizer.createOnDeviceSpeechRecognizer`, API 31+).
- **Direct Hugging Face Integration:** Public ungated GGUF models auto-browse immediately in `full` flavor with **zero auth token required**, mobile-friendly quick-filter chips (`SmolLM2`, `Qwen2.5`, `Gemma`, `Llama-3.2`, `Phi-3`, `TinyLlama`), explicit `private`/`gated` detection, and optional Android Keystore-encrypted HF token storage.
- **9-Stage Auto-Install Pipeline:** `DISCOVER → INSPECT → COMPATIBILITY → DOWNLOAD → VERIFY → INSTALL → CONFIGURE → TEST → ACTIVATE` mapped cleanly onto the 12-step transactional `ModelInstaller`, with automatic model activation upon verified `READY` status.
- **GitHub Actions CI/CD:** Automated checkout, pinned `llama.cpp v1.2.0`, Gradle build, unit/manifest contract tests, `aapt2`/`apksigner`/`zipalign` verification, artifact upload, and versioned GitHub Release publication ([.github/workflows/android-build-release.yml](.github/workflows/android-build-release.yml)).
- **Android 11+ `<queries>`:** Added narrow intent visibility declarations resolving V1 `QueryPermissionsNeeded` lint warnings.

### V2 Verification & Signing Compatibility
- **Packages:** `com.soham.skydive` (`full`) / `com.soham.skydive.offline` (`offline`), `versionCode = 2`, `minSdk = 26`, `targetSdk = 35`
- **Signing cert SHA-256 (identical to v0.1.0-alpha — seamless in-place upgrade):** `5c8d91f9a700623cad77a0cea9d9f0f9bd8852c0ca74a64f245e13f1fba52912`
- **Tests:** `offline` **71/71 passed** (15 classes), `full` **80/80 passed** (17 classes), `0` failures, `0` errors, `0` skipped
- **16 KB Alignment:** `zipalign -c -P 16 4` OK on both APKs
- **SHA-256 Checksums:**
  - `SKYDIVE_MOBILE-v0.2.0-alpha-full-debug.apk`: `e45bd893a5620d527e344f58e521eea39f9e05aadeea6f8fd7a8f63464652794`
  - `SKYDIVE_MOBILE-v0.2.0-alpha-offline-debug.apk`: `7eac36edface21252c541dc93bcf3034692d33a2b1ea1efd9375db4c3e82550a`
  - `SKYDIVE_MOBILE-v0.2.0-alpha-source.zip`: `e03105b3c3b16c7583e53ddf791167effe7a6f64c2787cfee3b30a144f4e8e62`

---

## Previous: SKYDIVE MOBILE v0.1.0-alpha (`llama.cpp` + `GGUF`)
- **[Download SKYDIVE_MOBILE-v0.1.0-alpha-full-debug.apk](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.1.0-alpha-full-debug.apk)** (SHA-256 `b531db8bb08518739355a36b6b3e350cbec447074293f8fd3190e68b309f8d02`)
- **[Download SKYDIVE_MOBILE-v0.1.0-alpha-offline-debug.apk](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.1.0-alpha-offline-debug.apk)** (SHA-256 `fdb8ed98b19ffde0a4d6bc41759abe44e6f19476bad78339e77aa5a766162375`)
- **[SKYDIVE_MOBILE-v0.1.0-alpha-source.zip](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE_MOBILE-v0.1.0-alpha-source.zip)**
- **[SHA256SUMS.txt](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SHA256SUMS.txt)**

## Earlier: SKYDIVE v0.1.0-alpha (`LiteRT-LM`)
- **[Download SKYDIVE-v0.1.0-alpha-debug.apk](https://raw.githubusercontent.com/thesoham37/skydive-releases/main/SKYDIVE-v0.1.0-alpha-debug.apk)** (`com.skydive.assistant`, SHA-256 `82dc0451d8bc133453bb558036cebd41dd2efd2433d56b37bd168c97715c125a`)
