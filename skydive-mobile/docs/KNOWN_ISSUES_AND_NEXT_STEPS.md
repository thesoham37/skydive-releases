# SKYDIVE MOBILE — Known Issues, Limitations & Next Steps

This document lists verified environment, runtime, testing, and scope limitations truthfully, followed by prioritized engineering steps once tested on a physical **Redmi 13 5G** and memory-constrained devices.

---

## 1. Environment & Build Limitations (Build VM)

1. **No physical Android device or emulator:** The build VM cannot install APKs, render Compose screens, exercise `SYSTEM_ALERT_WINDOW` overlays, test `KeystoreCrypto` key invalidation, or measure live thermal/LMK/PSS behavior.
2. **No `.gguf` model weights present:** Native `libskydive_llama.so` could not be exercised on real tensor weights inside the VM. Inference correctness, TTFT, throughput, and output quality remain unverified until tested on device.
3. **Absent starter ZIPs:** `SKYDIVE_MOBILE_Android_Starter.zip` and `SKYDIVE_MOBILE_AMO_v1_Engineering_Pack.zip` were not present; the project was created cleanly from scratch under `com.soham.skydive`.
4. **Repository mirror & AGP pinning:**
   - `repo.maven.apache.org` returned HTTP 429 rate limits during setup; `settings.gradle.kts` prioritizes Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`).
   - AGP is pinned at `8.6.1` (instead of `8.7.3`) because Gradle `8.8` is incompatible with AGP `8.7.3+`.
5. **Robolectric Maven mirror & incremental daemon note:**
   - `app/build.gradle.kts` sets `robolectric.dependency.repo.url` to Google's Maven Central mirror to avoid HTTP 429 when Robolectric fetches `android-all-instrumented:14-robolectric-10818077-i7`.
   - One stale Kotlin incremental daemon lookup lock (`lookups.tab`) occurred after prior concurrent builds; Gradle fell back cleanly without the daemon and built both final APKs (`offlineDebug` `35M`, `fullDebug` `36M`).

---

## 2. Runtime & Packaging Limitations

1. **CPU-only `llama.cpp` baseline:** `Vulkan` (`SKYDIVE_VULKAN_ENABLED=0`) and `OpenCL` (`SKYDIVE_OPENCL_ENABLED=0`) are disabled in `libskydive_llama.so`; `nGpuLayers` is clamped to `0`. GPU/NPU offload is not yet implemented or benchmarked.
2. **Portable SIMD baseline (conservative for compatibility):**
   - `arm64-v8a` builds baseline ARMv8-A + NEON (no mandatory `dotprod`/`fp16`/`i8mm` compile flags) to prevent `SIGILL` crashes on older devices. This leaves potential speedup on newer ARMv8.2+ SoCs untapped until runtime HWCAP dispatch or KleidiAI is enabled.
   - `x86_64` builds portable `SSE4.2` (`AVX`/`AVX2`/`AVX512` disabled) for emulator compatibility.
3. **No KleidiAI or OpenMP:** `GGML_CPU_KLEIDIAI=OFF` (prevents configure-time downloads) and `GGML_OPENMP=OFF` (uses built-in pthread pool; avoids shipping `libomp.so`).
4. **Minor Kotlin/Android deprecation warnings:** `ResourceAwareScheduler.onTrimMemory` emits 4 deprecation warnings on legacy `ComponentCallbacks2.TRIM_MEMORY_RUNNING_*` / `COMPLETE` / `MODERATE` constants — intentionally kept for Android <34 compatibility.
5. **Tiny extra ABI helper `.so`s:** Because `abiFilters` (`arm64-v8a`, `x86_64`) is scoped under `cmake` (not `ndk`), tiny AndroidX helper libraries (`libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`) also appear for `armeabi-v7a`/`x86` inside the APK. `libskydive_llama.so` itself is strictly packaged for `arm64-v8a` and `x86_64`.
6. **Debug signing only:** Release keystore signing and R8-minified release APK runtime verification (`proguard-rules.pro` keep rules for `LlamaCppNativeBridge`) have not yet been executed.

---

## 3. Verification & Testing Gaps

- **On-device native inference smoke test:** Not yet run (requires `.gguf` + device/emulator).
- **Floating orb & overlay permission flow:** Not yet tested across HyperOS/MIUI, One UI, or Pixel launchers (edge-snapping, cutout/IME insets, background restrictions, permission revocation mid-run).
- **Instrumented Room migration & `KeystoreCrypto` tests:** Not yet run on Android hardware.
- **Process-death recovery for `ModelInstallWorker`:** Unit-tested at the `ModelInstaller` layer (`10/10`), but Android OS process kill + WorkManager resume has not yet been tested end-to-end.
- **2GB physical-RAM validation:** Scheduler enforces `1` heavyweight resident model on `RAM_2GB`, but real 2GB-constrained hardware/emulator testing has not been performed. **Do not claim 2GB LLM compatibility until verified.**
- **Fault-injection matrix on device:** Airplane-mode verification, low-storage failure mid-download, corrupted `.gguf` header handling via SAF, and rapid repeated Stop taps during active native decode still need on-device verification.
- **PocketPal AI (`com.pocketpalai`, verified against `v1.25.1` source/docs):**
  - The official Local API Server (`GET /v1/models`, `POST /v1/chat/completions`, default `http://127.0.0.1:8080`, max tokens hard-capped at `2048`) is **text-only** and explicitly rejects images, audio, non-text content parts, and OpenAI `tools` with `HTTP 400`.
  - SKYDIVE honestly marks image, audio, and native tool-calling as `UNSUPPORTED` on the PocketPal HTTP adapter and never silently downgrades multimodal requests.
  - Because Android backgrounds PocketPal when SKYDIVE is open, users must disable **Auto Offload/Load** in PocketPal Settings so PocketPal does not return `503 no_model`.
  - PocketPal's private storage is never accessed; model download/loading uses explicit user-assisted handoff via `pocketpal://hub/run?repo_id=...&filename=...&source=skydive` followed by automatic reconnect.
  - Live end-to-end round-trip testing against a real PocketPal Android install has **not** yet been executed (no device/emulator in build VM).

---

## 4. Deferred Features (Intentionally Out of Local Core Scope)

All items below are `planned` (clean interfaces or disabled UI entries only — never fake-enabled):

- **Alternate inference runtimes:** `LiteRT-LM` (`.litertlm`), `ONNX Runtime`, `ExecuTorch` (currently `PlannedUnavailableRuntime` descriptors only).
- **Voice input & output:** On-device ASR (no cloud fallback), offline TTS, push-to-talk, barge-in.
- **Screen understanding:** Per-session `MediaProjection` FGS, adaptive frame sampler (1 fps initial target), deduplication, OCR/VLM perception pipeline.
- **Multimodal & auxiliary model roles:** Embeddings + local vector RAG (currently keyword/FTS4 only), reranking, intent-router multi-model routing.
- **Broader app integrations:** Additional official intents/deep links/share sheets beyond the initial `ActionBroker` allowlist (always excluding covert `AccessibilityService` automation).
- **Repository auth token storage UX:** Secure Keystore-backed HF token entry UI for gated models (redaction and cross-origin strip logic are already in place).

---

## 5. Prioritized Next Steps (Post-Redmi 13 5G Handoff)

| Priority | Step | Exit Gate |
|---|---|---|
| **P0** | Complete final `integrator` build + verify `OfflineManifestContractTest`, `FullManifestContractTest`, `SkydiveDatabaseIntegrationTest` | Both native-linked debug APKs build cleanly; all JUnit XML suites green |
| **P0** | **Phase 0 Redmi 13 5G device audit:** capture real RAM, Android/HyperOS version, SoC, ABI, thermal baseline | Record exact values in `docs/BENCHMARK_REPORT.md` |
| **P0** | **First real `.gguf` inference run:** import compact quantized model via SAF in `offlineDebug`, chat, stream, test Stop cancel ×5 | Real streamed output, `stopToQuiescentMs` recorded, orb stays smooth |
| **P1** | **Overlay & HyperOS lifecycle QA:** test orb grant/revoke, drag, edge-snap, IME overlap, battery-saver kill/restart | Zero ANRs or leaked `WindowManager` views |
| **P1** | **End-to-end `fullDebug` Model Hub test:** HF search → compatibility → Wi-Fi/mobile-data gate → pause/resume/cancel download → Step 12 rollback | Prior working model survives forced checksum failure |
| **P1** | **Populate `docs/BENCHMARK_REPORT.md`** with real `p50`/`p95` metrics (`t0`–`t11`, cold/warm load, TTFT, tok/s, peak PSS, thermal, battery, jank) | Replace all `NOT YET MEASURED` slots with verified runs |
| **P2** | **2GB-constrained memory test** (2GB device or low-RAM emulator) | Confirm UI/memory/tasks remain usable and scheduler safely refuses over-budget models |
| **P2** | **CPU SIMD & GPU backend evaluation:** benchmark runtime HWCAP-dispatched `dotprod`/`i8mm`/`fp16` (or opt-in KleidiAI) and Vulkan/OpenCL vs portable CPU baseline | Keep only backends that show verified gains without instability |
| **P2** | **Release hardening:** scope `ndk.abiFilters` to `arm64-v8a` (or `arm64-v8a,x86_64`), test R8 release build with ProGuard keep rules, configure signing | Clean release APK smoke-tested on device |
| **P3** | **Deferred multimodal roadmap:** Voice (on-device ASR/TTS), `MediaProjection` perception (1 fps adaptive), `LiteRT-LM` adapter, local embeddings | Separate milestone gated on privacy/Play policy review and device headroom |
