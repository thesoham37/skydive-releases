# Native Runtime Provenance — `llama.cpp` + GGUF

This document records the exact pinned upstream source, toolchain, build configuration, license notice, and verification status for SKYDIVE MOBILE's native local inference engine (`libskydive_llama.so`).

## Upstream Source

| Field | Value |
|---|---|
| Project | `llama.cpp` |
| Official Repository | `https://github.com/ggml-org/llama.cpp` |
| Pinned Release Tag | `v1.2.0` (published `2026-12-16T10:52:54Z`) |
| Annotated Tag Object | `d05926e610eaa78888e7ef07e34e8c2d3faa8a6c` |
| **Pinned Commit SHA** | **`7b923e60af99239b876f33c192b736623ab573cf`** |
| Local Checkout Path | `third_party/llama.cpp/` |
| License | MIT License (see `third_party/llama.cpp/LICENSE`) |

### MIT License Notice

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

## Toolchain & Build Configuration

| Component | Version / Value |
|---|---|
| Android NDK | `27.3.13750724` (r27d LTS, Clang 18) |
| Android CMake | `3.31.6` |
| Generator | Ninja |
| Minimum Android API | `android-26` (Android 8.0) |
| STL | `c++_shared` |
| Build Type | `Release` (`-O3`, `-fvisibility=hidden`, `--gc-sections`, `--no-undefined`) |
| Page Alignment | `-Wl,-z,max-page-size=16384` (Android 15/16 16 KB page-size compatible) |
| Static Linkage | `BUILD_SHARED_LIBS=OFF` (links `llama` + `ggml` statically into `libskydive_llama.so`) |
| Target ABIs | `arm64-v8a` (primary), `x86_64` (emulator/verification) |

### Key Disabled / Offline-Safe Flags

- `LLAMA_BUILD_COMMON=OFF`, `LLAMA_BUILD_TESTS=OFF`, `LLAMA_BUILD_TOOLS=OFF`, `LLAMA_BUILD_EXAMPLES=OFF`, `LLAMA_BUILD_SERVER=OFF`, `LLAMA_BUILD_APP=OFF`, `LLAMA_BUILD_UI=OFF`, `LLAMA_USE_PREBUILT_UI=OFF`
- `LLAMA_OPENSSL=OFF`, `LLAMA_CURL=OFF`, `LLAMA_CONNECT=OFF`, `LLAMA_SUBPROCESS=OFF`, `LLAMA_BUILD_MTMD=OFF`
- `GGML_NATIVE=OFF`, `GGML_BACKEND_DL=OFF`, `GGML_CCACHE=OFF`, `GGML_BLAS=OFF`, `GGML_LLAMAFILE=OFF`
- `GGML_OPENMP=OFF` (uses `llama.cpp` built-in pthread worker pool; avoids bundling `libomp.so`)
- `GGML_CPU_KLEIDIAI=OFF` (prevents external network fetch during CMake configure)
- `GGML_CUDA=OFF`, `GGML_VULKAN=OFF`, `GGML_OPENCL=OFF`, `GGML_METAL=OFF`

### SIMD / Backend Notes & Known Limitations

- **`arm64-v8a`**: Built with portable baseline ARMv8-A + NEON (no mandatory `-march=armv8.2-a+dotprod+fp16` compile flag) to guarantee no `SIGILL` crashes across older ARMv8.0 devices while running cleanly on newer SoCs (e.g., Redmi 13 5G). Future optimization can add runtime HWCAP-dispatched dotprod/i8mm/fp16 variants or opt-in KleidiAI.
- **`x86_64`**: Built with portable `SSE4.2` (`AVX`/`AVX2`/`AVX512` disabled) for compatibility with standard Android emulators.
- **GPU Acceleration**: Vulkan and OpenCL are **not compiled** in this baseline (`SKYDIVE_VULKAN_ENABLED=0`, `SKYDIVE_OPENCL_ENABLED=0`). `nGpuLayers` is clamped to `0` at runtime until a verified GPU backend build is added and benchmarked on target hardware.
- **v1.2.0 API Alignment**: Uses `llama_load_mode` (`LLAMA_LOAD_MODE_MMAP`, `MLOCK`, `MMAP_MLOCK`, `NONE`) and the non-deprecated `llama_batch_ext_*` + `llama_process(..., LLAMA_PROCESS_TYPE_DECODE, ...)` API instead of deprecated `llama_decode` / `llama_batch_init`.

## JNI Interface

Kotlin class: `com.soham.skydive.runtime.LlamaCppNativeBridge`

- `nativeGetRuntimeInfo(): String` — JSON provenance, ABI, compiler, SIMD, backend status
- `nativeInspectGgufMetadata(modelPath: String): String` — read-only GGUF header metadata JSON (`no_alloc = true`, zero tensor weight loading)
- `nativeLoadModel(modelPath, nCtx, nThreads, nBatch, useMmap, useMlock, nGpuLayers): Long` — returns opaque positive handle or `0L`
- `nativeGetLastError(): String` — thread-local error message
- `nativeGetModelMemoryEstimateBytes(handle): Long` — best-effort model + KV + overhead estimate
- `nativeGenerateStream(handle, prompt, maxTokens, temperature, topP, topK, repeatPenalty, stopSequences, callback): Int` — UTF-8 byte-safe streaming with multi-byte boundary buffering, stop-sequence holdback, per-batch/per-token atomic cancellation, abort callback, and TTFT/total timing stats
- `nativeRequestCancel(handle)` — wait-free atomic stop flag
- `nativeFreeModel(handle)` — idempotent detach + deterministic `shared_ptr` cleanup guarded against concurrent generation

Return status codes: `0=OK`, `1=CANCELLED`, `2=CONTEXT_FULL`, `<0=ERROR` (`-1` invalid handle, `-2` invalid arg, `-3` busy, `-4` decode error, `-5` callback error, `-6` tokenize error, `-7` internal error).

## Reproducible Build Steps

```bash
# 1. Ensure pinned llama.cpp checkout matches exact commit SHA
git clone --depth 1 --branch v1.2.0 https://github.com/ggml-org/llama.cpp third_party/llama.cpp
git -C third_party/llama.cpp rev-parse HEAD
# Expected: 7b923e60af99239b876f33c192b736623ab573cf

# 2. Install Android NDK & CMake (once)
sdkmanager "ndk;27.3.13750724" "cmake;3.31.6"

# 3. Cross-compile both ABIs
chmod +x scripts/build_llama_android.sh
./scripts/build_llama_android.sh arm64-v8a x86_64
```

Output binaries are copied to `build/native-llama/dist/<abi>/libskydive_llama.so`.

## Verified Cross-Compile Results

| ABI | Build | Unstripped Size | Stripped Size (`llvm-strip --strip-unneeded`) | ELF `LOAD` Align | Exported JNI Symbols | `NEEDED` Shared Libs |
|---|---|---|---|---|---|---|
| `arm64-v8a` | `79/79` OK | `58M` | `6.0M` | `0x4000` (16 KB) | 8/8 | `libandroid.so`, `liblog.so`, `libm.so`, `libdl.so`, `libc++_shared.so`, `libc.so` |
| `x86_64` | `79/79` OK | `58M` | `6.7M` | `0x4000` (16 KB) | 8/8 | `libandroid.so`, `liblog.so`, `libm.so`, `libdl.so`, `libc++_shared.so`, `libc.so` |

Both libraries linked with `-Wl,--no-undefined` (312 undefined symbols, all resolved against Android NDK Bionic `@LIBC`, `libc++_shared`, and Clang runtime). `skydive_llama_jni.cpp` compiled cleanly with zero warnings under `-Wall -Wextra`.

## Gradle Integration Snippet (`app/build.gradle.kts`)

```kotlin
android {
    ndkVersion = "27.3.13750724"

    defaultConfig {
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_PLATFORM=android-26",
                )
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }
}
```

## ProGuard / R8 Keep Rule (`app/proguard-rules.pro`)

```proguard
-keep class com.soham.skydive.runtime.LlamaCppNativeBridge { *; }
-keep interface com.soham.skydive.runtime.LlamaCppNativeBridge$TokenStreamCallback { *; }
-keep class * implements com.soham.skydive.runtime.LlamaCppNativeBridge$TokenStreamCallback {
    boolean onToken(java.lang.String);
    void onStats(int, int, long, long);
}
```

