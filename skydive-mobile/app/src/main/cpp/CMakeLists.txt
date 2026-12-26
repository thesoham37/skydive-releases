cmake_minimum_required(VERSION 3.22.1)

project(skydive_llama LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Pinned llama.cpp provenance metadata
set(SKYDIVE_LLAMA_TAG "v1.2.0" CACHE STRING "Pinned llama.cpp release tag")
set(SKYDIVE_LLAMA_COMMIT "7b923e60af99239b876f33c192b736623ab573cf" CACHE STRING "Pinned llama.cpp commit SHA")
set(SKYDIVE_LLAMA_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp" CACHE PATH "Path to pinned llama.cpp source tree")

if(NOT EXISTS "${SKYDIVE_LLAMA_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "Pinned llama.cpp source not found at ${SKYDIVE_LLAMA_DIR}")
endif()

# Minimal, reproducible, offline-safe static llama.cpp build options.
# We link llama + ggml statically into a single libskydive_llama.so so Android
# does not need extra runtime .so dependencies (e.g., libomp.so or libllama.so).
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_UI OFF CACHE BOOL "" FORCE)
set(LLAMA_USE_PREBUILT_UI OFF CACHE BOOL "" FORCE)
set(LLAMA_CONNECT OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD OFF CACHE BOOL "" FORCE)
set(LLAMA_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(LLAMA_TOOLS_INSTALL OFF CACHE BOOL "" FORCE)
set(LLAMA_TESTS_INSTALL OFF CACHE BOOL "" FORCE)

set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_CPU ON CACHE BOOL "" FORCE)
set(GGML_CPU_REPACK ON CACHE BOOL "" FORCE)

if(DEFINED ANDROID_ABI)
    set(SKYDIVE_ABI "${ANDROID_ABI}")
else()
    set(SKYDIVE_ABI "${CMAKE_SYSTEM_PROCESSOR}")
endif()

if(SKYDIVE_ABI STREQUAL "arm64-v8a")
    set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
    # Portable ARMv8-A + NEON baseline (avoids SIGILL on older ARMv8.0 devices
    # while running cleanly on Snapdragon 4 Gen 2 / Dimensity 6100+ Redmi 13 5G).
    set(SKYDIVE_SIMD_FLAGS "ARMv8-A NEON (baseline portable)" CACHE STRING "")
elseif(SKYDIVE_ABI STREQUAL "x86_64")
    set(GGML_SYSTEM_ARCH "x86" CACHE STRING "" FORCE)
    set(GGML_SSE42 ON CACHE BOOL "" FORCE)
    set(GGML_AVX OFF CACHE BOOL "" FORCE)
    set(GGML_AVX2 OFF CACHE BOOL "" FORCE)
    set(GGML_BMI2 OFF CACHE BOOL "" FORCE)
    set(GGML_AVX512 OFF CACHE BOOL "" FORCE)
    set(SKYDIVE_SIMD_FLAGS "x86_64 SSE4.2 (portable, AVX off)" CACHE STRING "")
else()
    message(FATAL_ERROR "Unsupported ABI for SKYDIVE native llama.cpp build: ${SKYDIVE_ABI}")
endif()

add_subdirectory("${SKYDIVE_LLAMA_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama.cpp" EXCLUDE_FROM_ALL)

add_library(skydive_llama SHARED
    skydive_llama_jni.cpp
)

target_include_directories(skydive_llama PRIVATE
    "${SKYDIVE_LLAMA_DIR}/include"
    "${SKYDIVE_LLAMA_DIR}/ggml/include"
)

target_compile_definitions(skydive_llama PRIVATE
    SKYDIVE_LLAMA_TAG="${SKYDIVE_LLAMA_TAG}"
    SKYDIVE_LLAMA_COMMIT="${SKYDIVE_LLAMA_COMMIT}"
    SKYDIVE_ANDROID_ABI="${SKYDIVE_ABI}"
    SKYDIVE_SIMD_FLAGS="${SKYDIVE_SIMD_FLAGS}"
    SKYDIVE_BUILD_TYPE="$<CONFIG>"
    SKYDIVE_VULKAN_ENABLED=0
    SKYDIVE_OPENCL_ENABLED=0
    SKYDIVE_OPENMP_ENABLED=0
    SKYDIVE_KLEIDIAI_ENABLED=0
)

target_compile_options(skydive_llama PRIVATE
    -O3
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -Wall
    -Wextra
    -Wno-unused-parameter
    -ffunction-sections
    -fdata-sections
)

if(ANDROID)
    # 16 KB page-size alignment for Android 15/16 compatibility.
    target_link_options(skydive_llama PRIVATE
        -Wl,-z,max-page-size=16384
        -Wl,--gc-sections
        -Wl,--no-undefined
    )
    find_library(ANDROID_LOG_LIB log REQUIRED)
    find_library(ANDROID_LIB android REQUIRED)
    target_link_libraries(skydive_llama PRIVATE
        llama
        ggml
        ${ANDROID_LIB}
        ${ANDROID_LOG_LIB}
    )
else()
    target_link_libraries(skydive_llama PRIVATE
        llama
        ggml
    )
endif()
