#!/usr/bin/env bash
set -euo pipefail

# Reproducible standalone Android NDK cross-compile script for libskydive_llama.so
# Usage:
#   ./scripts/build_llama_android.sh              # builds arm64-v8a and x86_64
#   ./scripts/build_llama_android.sh arm64-v8a    # builds specific ABI(s)

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

ANDROID_SDK_DIR="${ANDROID_HOME:-/opt/android-sdk}"
NDK_VERSION="${SKYDIVE_NDK_VERSION:-27.3.13750724}"
CMAKE_VERSION="${SKYDIVE_CMAKE_VERSION:-3.31.6}"
ANDROID_API_LEVEL="${SKYDIVE_ANDROID_API_LEVEL:-26}"
BUILD_TYPE="${SKYDIVE_BUILD_TYPE:-Release}"

EXPECTED_LLAMA_COMMIT="7b923e60af99239b876f33c192b736623ab573cf"
LLAMA_DIR="${PROJECT_ROOT}/third_party/llama.cpp"
CPP_DIR="${PROJECT_ROOT}/app/src/main/cpp"
BUILD_ROOT="${PROJECT_ROOT}/build/native-llama"
DIST_ROOT="${BUILD_ROOT}/dist"

NDK_DIR="${ANDROID_SDK_DIR}/ndk/${NDK_VERSION}"
CMAKE_BIN="${ANDROID_SDK_DIR}/cmake/${CMAKE_VERSION}/bin/cmake"
TOOLCHAIN_FILE="${NDK_DIR}/build/cmake/android.toolchain.cmake"

if [[ ! -f "${TOOLCHAIN_FILE}" ]]; then
    echo "ERROR: Android NDK toolchain not found at ${TOOLCHAIN_FILE}" >&2
    exit 1
fi
if [[ ! -x "${CMAKE_BIN}" ]]; then
    echo "ERROR: Android SDK CMake not found at ${CMAKE_BIN}" >&2
    exit 1
fi
if ! command -v ninja >/dev/null 2>&1; then
    echo "ERROR: ninja not found on PATH" >&2
    exit 1
fi
if [[ ! -d "${LLAMA_DIR}" ]]; then
    echo "ERROR: Pinned llama.cpp source missing at ${LLAMA_DIR}" >&2
    exit 1
fi

ACTUAL_COMMIT="$(git -C "${LLAMA_DIR}" rev-parse HEAD)"
if [[ "${ACTUAL_COMMIT}" != "${EXPECTED_LLAMA_COMMIT}" ]]; then
    echo "WARNING: llama.cpp HEAD is ${ACTUAL_COMMIT}, expected pinned ${EXPECTED_LLAMA_COMMIT}" >&2
fi

if [[ $# -gt 0 ]]; then
    ABIS=("$@")
else
    ABIS=("arm64-v8a" "x86_64")
fi

JOBS="${SKYDIVE_JOBS:-$(nproc)}"

for ABI in "${ABIS[@]}"; do
    echo "=== Building libskydive_llama.so for ${ABI} (API ${ANDROID_API_LEVEL}, ${BUILD_TYPE}) ==="
    ABI_BUILD="${BUILD_ROOT}/${ABI}"
    ABI_DIST="${DIST_ROOT}/${ABI}"
    mkdir -p "${ABI_BUILD}" "${ABI_DIST}"

    "${CMAKE_BIN}" -S "${CPP_DIR}" -B "${ABI_BUILD}" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="${TOOLCHAIN_FILE}" \
        -DANDROID_ABI="${ABI}" \
        -DANDROID_PLATFORM="android-${ANDROID_API_LEVEL}" \
        -DANDROID_STL=c++_shared \
        -DCMAKE_BUILD_TYPE="${BUILD_TYPE}" \
        -DSKYDIVE_LLAMA_DIR="${LLAMA_DIR}"

    "${CMAKE_BIN}" --build "${ABI_BUILD}" --target skydive_llama --parallel "${JOBS}"

    SO_PATH="${ABI_BUILD}/libskydive_llama.so"
    if [[ ! -f "${SO_PATH}" ]]; then
        echo "ERROR: Expected output missing: ${SO_PATH}" >&2
        exit 1
    fi
    cp -f "${SO_PATH}" "${ABI_DIST}/libskydive_llama.so"

    echo "=== Output: ${ABI_DIST}/libskydive_llama.so ==="
    ls -lh "${ABI_DIST}/libskydive_llama.so"
done

echo "=== Build complete ==="
