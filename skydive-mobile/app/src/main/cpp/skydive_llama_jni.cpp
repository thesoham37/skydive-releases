#include <jni.h>
#include <android/log.h>

#include "llama.h"
#include "gguf.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cinttypes>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <sys/stat.h>
#include <thread>
#include <unordered_map>
#include <vector>

#ifndef SKYDIVE_LLAMA_TAG
#define SKYDIVE_LLAMA_TAG "v1.2.0"
#endif

#ifndef SKYDIVE_LLAMA_COMMIT
#define SKYDIVE_LLAMA_COMMIT "unknown"
#endif

#ifndef SKYDIVE_ANDROID_ABI
#define SKYDIVE_ANDROID_ABI "unknown"
#endif

#ifndef SKYDIVE_SIMD_FLAGS
#define SKYDIVE_SIMD_FLAGS "default"
#endif

#ifndef SKYDIVE_BUILD_TYPE
#define SKYDIVE_BUILD_TYPE "Release"
#endif

#ifndef SKYDIVE_VULKAN_ENABLED
#define SKYDIVE_VULKAN_ENABLED 0
#endif

#ifndef SKYDIVE_OPENCL_ENABLED
#define SKYDIVE_OPENCL_ENABLED 0
#endif

#ifndef SKYDIVE_OPENMP_ENABLED
#define SKYDIVE_OPENMP_ENABLED 0
#endif

#ifndef SKYDIVE_KLEIDIAI_ENABLED
#define SKYDIVE_KLEIDIAI_ENABLED 0
#endif

namespace {

constexpr const char * kLogTag = "SkydiveLlamaJNI";

// Structured return codes matching LlamaCppNativeBridge.kt
constexpr jint kStatusOk = 0;
constexpr jint kStatusCancelled = 1;
constexpr jint kStatusContextFull = 2;
constexpr jint kStatusErrorInvalidHandle = -1;
constexpr jint kStatusErrorInvalidArg = -2;
constexpr jint kStatusErrorBusy = -3;
constexpr jint kStatusErrorDecode = -4;
constexpr jint kStatusErrorCallback = -5;
constexpr jint kStatusErrorTokenize = -6;
constexpr jint kStatusErrorInternal = -7;

constexpr size_t kMaxInspectChatTemplateBytes = 8192;
constexpr int32_t kMinCtx = 128;
constexpr int32_t kMaxCtx = 32768;
constexpr int32_t kDefaultCtx = 2048;
constexpr int32_t kDefaultBatch = 256;
constexpr int32_t kMaxBatch = 2048;
constexpr int32_t kMaxThreads = 16;
constexpr int32_t kPenaltyLastN = 64;

thread_local std::string g_last_error;

std::once_flag g_backend_init_flag;

void set_last_error(const std::string & msg) {
    g_last_error = msg;
    __android_log_print(ANDROID_LOG_ERROR, kLogTag, "%s", msg.c_str());
}

void clear_last_error() {
    g_last_error.clear();
}

void android_llama_log_callback(ggml_log_level level, const char * text, void * /*user_data*/) {
    if (!text) return;
    int prio = ANDROID_LOG_DEBUG;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case GGML_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
        case GGML_LOG_LEVEL_DEBUG:
        case GGML_LOG_LEVEL_CONT:
        default:                   prio = ANDROID_LOG_DEBUG; break;
    }
    __android_log_print(prio, "llama.cpp", "%s", text);
}

void ensure_backend_initialized() {
    std::call_once(g_backend_init_flag, []() {
        llama_log_set(android_llama_log_callback, nullptr);
        llama_backend_init();
    });
}

// -----------------------------------------------------------------------------
// UTF-8 safe JNI string helpers (avoids Modified UTF-8 crashes on 4-byte emoji)
// -----------------------------------------------------------------------------

jstring utf8_to_jstring(JNIEnv * env, const std::string & utf8) {
    if (!env) return nullptr;
    if (utf8.empty()) {
        return env->NewStringUTF("");
    }
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(utf8.size()));
    if (!bytes) {
        env->ExceptionClear();
        return env->NewStringUTF("");
    }
    env->SetByteArrayRegion(
        bytes,
        0,
        static_cast<jsize>(utf8.size()),
        reinterpret_cast<const jbyte *>(utf8.data()));

    jclass str_cls = env->FindClass("java/lang/String");
    if (!str_cls) {
        env->DeleteLocalRef(bytes);
        env->ExceptionClear();
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(str_cls, "<init>", "([BLjava/lang/String;)V");
    jstring charset = env->NewStringUTF("UTF-8");
    jstring result = nullptr;
    if (ctor && charset) {
        result = static_cast<jstring>(env->NewObject(str_cls, ctor, bytes, charset));
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        result = nullptr;
    }
    if (charset) env->DeleteLocalRef(charset);
    env->DeleteLocalRef(str_cls);
    env->DeleteLocalRef(bytes);
    return result;
}

bool jstring_to_utf8(JNIEnv * env, jstring jstr, std::string & out) {
    out.clear();
    if (!env || !jstr) return true;

    jclass str_cls = env->FindClass("java/lang/String");
    if (!str_cls) {
        env->ExceptionClear();
        return false;
    }
    jmethodID get_bytes = env->GetMethodID(str_cls, "getBytes", "(Ljava/lang/String;)[B");
    jstring charset = env->NewStringUTF("UTF-8");
    if (!get_bytes || !charset) {
        if (charset) env->DeleteLocalRef(charset);
        env->DeleteLocalRef(str_cls);
        env->ExceptionClear();
        return false;
    }
    auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(jstr, get_bytes, charset));
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(str_cls);
    if (env->ExceptionCheck() || !bytes) {
        env->ExceptionClear();
        return false;
    }

    jsize len = env->GetArrayLength(bytes);
    if (len > 0) {
        out.resize(static_cast<size_t>(len));
        env->GetByteArrayRegion(bytes, 0, len, reinterpret_cast<jbyte *>(&out[0]));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            env->DeleteLocalRef(bytes);
            out.clear();
            return false;
        }
    }
    env->DeleteLocalRef(bytes);
    return true;
}

// Returns the length in bytes of the longest valid complete UTF-8 prefix of `s`.
// Incomplete trailing multi-byte sequences (e.g., split 4-byte emoji) stay buffered.
size_t valid_utf8_prefix_len(const std::string & s) {
    size_t i = 0;
    const size_t n = s.size();
    while (i < n) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        size_t need = 0;
        if (c < 0x80) {
            need = 1;
        } else if ((c & 0xE0) == 0xC0) {
            need = 2;
        } else if ((c & 0xF0) == 0xE0) {
            need = 3;
        } else if ((c & 0xF8) == 0xF0) {
            need = 4;
        } else {
            // Invalid lead byte: advance by 1 so we don't stall forever.
            ++i;
            continue;
        }
        if (i + need > n) {
            break; // Incomplete sequence at end of buffer.
        }
        bool valid_cont = true;
        for (size_t k = 1; k < need; ++k) {
            if ((static_cast<unsigned char>(s[i + k]) & 0xC0) != 0x80) {
                valid_cont = false;
                break;
            }
        }
        if (!valid_cont) {
            ++i;
            continue;
        }
        i += need;
    }
    return i;
}

// -----------------------------------------------------------------------------
// Minimal JSON serializer helpers
// -----------------------------------------------------------------------------

std::string json_escape(const std::string & s) {
    std::string out;
    out.reserve(s.size() + 8);
    for (unsigned char c : s) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b";  break;
            case '\f': out += "\\f";  break;
            case '\n': out += "\\n";  break;
            case '\r': out += "\\r";  break;
            case '\t': out += "\\t";  break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += static_cast<char>(c);
                }
                break;
        }
    }
    return out;
}

std::string json_quote(const std::string & s) {
    return "\"" + json_escape(s) + "\"";
}

bool stat_regular_file(const std::string & path, uint64_t & out_size, std::string & out_err) {
    if (path.empty()) {
        out_err = "Model path is empty";
        return false;
    }
    if (path.find('\0') != std::string::npos) {
        out_err = "Model path contains null byte";
        return false;
    }
    struct stat st {};
    if (::stat(path.c_str(), &st) != 0) {
        out_err = "Model file does not exist or cannot be accessed: " + path;
        return false;
    }
    if (!S_ISREG(st.st_mode)) {
        out_err = "Model path is not a regular file: " + path;
        return false;
    }
    if (st.st_size <= 0) {
        out_err = "Model file is empty: " + path;
        return false;
    }
    out_size = static_cast<uint64_t>(st.st_size);
    return true;
}

// -----------------------------------------------------------------------------
// Safe GGUF metadata helpers (type-checked to prevent gguf abort())
// -----------------------------------------------------------------------------

bool get_gguf_string(const gguf_context * ctx, const char * key, std::string & out) {
    const int64_t kid = gguf_find_key(ctx, key);
    if (kid < 0) return false;
    if (gguf_get_kv_type(ctx, kid) != GGUF_TYPE_STRING) return false;
    const char * val = gguf_get_val_str(ctx, kid);
    if (!val) return false;
    out = val;
    return true;
}

bool get_gguf_int64(const gguf_context * ctx, const char * key, int64_t & out) {
    const int64_t kid = gguf_find_key(ctx, key);
    if (kid < 0) return false;
    switch (gguf_get_kv_type(ctx, kid)) {
        case GGUF_TYPE_UINT8:  out = static_cast<int64_t>(gguf_get_val_u8(ctx, kid));  return true;
        case GGUF_TYPE_INT8:   out = static_cast<int64_t>(gguf_get_val_i8(ctx, kid));  return true;
        case GGUF_TYPE_UINT16: out = static_cast<int64_t>(gguf_get_val_u16(ctx, kid)); return true;
        case GGUF_TYPE_INT16:  out = static_cast<int64_t>(gguf_get_val_i16(ctx, kid)); return true;
        case GGUF_TYPE_UINT32: out = static_cast<int64_t>(gguf_get_val_u32(ctx, kid)); return true;
        case GGUF_TYPE_INT32:  out = static_cast<int64_t>(gguf_get_val_i32(ctx, kid)); return true;
        case GGUF_TYPE_UINT64: {
            uint64_t v = gguf_get_val_u64(ctx, kid);
            out = (v > static_cast<uint64_t>(std::numeric_limits<int64_t>::max()))
                ? std::numeric_limits<int64_t>::max()
                : static_cast<int64_t>(v);
            return true;
        }
        case GGUF_TYPE_INT64:  out = gguf_get_val_i64(ctx, kid); return true;
        default: return false;
    }
}

bool get_gguf_array_len(const gguf_context * ctx, const char * key, uint64_t & out) {
    const int64_t kid = gguf_find_key(ctx, key);
    if (kid < 0) return false;
    if (gguf_get_kv_type(ctx, kid) != GGUF_TYPE_ARRAY) return false;
    out = static_cast<uint64_t>(gguf_get_arr_n(ctx, kid));
    return true;
}

// -----------------------------------------------------------------------------
// Thread-safe model handle registry
// -----------------------------------------------------------------------------

struct ModelSlot {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;

    std::string model_path;
    uint64_t file_size_bytes = 0;
    int32_t n_ctx = kDefaultCtx;
    int32_t n_batch = kDefaultBatch;
    int32_t n_threads = 2;

    std::atomic<bool> cancel_requested{false};
    std::atomic<bool> closing{false};

    // Serializes concurrent generate calls on the same handle without risking
    // use-after-free (ModelSlot lifetime is managed via shared_ptr).
    std::mutex gen_mutex;

    ~ModelSlot() {
        if (ctx) {
            llama_free(ctx);
            ctx = nullptr;
        }
        if (model) {
            llama_model_free(model);
            model = nullptr;
        }
        vocab = nullptr;
    }
};

std::mutex g_registry_mutex;
jlong g_next_handle_id = 1;
std::unordered_map<jlong, std::shared_ptr<ModelSlot>> g_models;

std::shared_ptr<ModelSlot> lookup_slot(jlong handle) {
    if (handle <= 0) return nullptr;
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    auto it = g_models.find(handle);
    if (it == g_models.end()) return nullptr;
    return it->second;
}

bool abort_callback_fn(void * data) {
    auto * flag = static_cast<std::atomic<bool> *>(data);
    return flag != nullptr && flag->load(std::memory_order_acquire);
}

int32_t default_thread_count() {
    unsigned hw = std::thread::hardware_concurrency();
    if (hw == 0) return 2;
    return static_cast<int32_t>(std::clamp<unsigned>(hw / 2, 1, 4));
}

std::string compiler_description() {
#if defined(__clang__)
    std::ostringstream oss;
    oss << "Clang " << __clang_major__ << "." << __clang_minor__ << "." << __clang_patchlevel__;
    return oss.str();
#elif defined(__GNUC__)
    std::ostringstream oss;
    oss << "GCC " << __GNUC__ << "." << __GNUC_MINOR__ << "." << __GNUC_PATCHLEVEL__;
    return oss.str();
#else
    return "unknown";
#endif
}

struct StopMatchResult {
    bool matched = false;
    size_t match_pos = std::string::npos;
};

StopMatchResult find_earliest_stop(const std::string & text, const std::vector<std::string> & stops) {
    StopMatchResult res;
    for (const auto & s : stops) {
        if (s.empty()) continue;
        const size_t pos = text.find(s);
        if (pos != std::string::npos && pos < res.match_pos) {
            res.matched = true;
            res.match_pos = pos;
        }
    }
    return res;
}

bool invoke_on_token(JNIEnv * env, jobject callback, jmethodID method, const std::string & text, bool & out_stop) {
    out_stop = false;
    if (text.empty()) return true;
    jstring jtext = utf8_to_jstring(env, text);
    if (!jtext) {
        return false;
    }
    jboolean cont = env->CallBooleanMethod(callback, method, jtext);
    env->DeleteLocalRef(jtext);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        set_last_error("Exception thrown inside TokenStreamCallback.onToken");
        return false;
    }
    if (cont == JNI_FALSE) {
        out_stop = true;
    }
    return true;
}

void invoke_on_stats(
    JNIEnv * env,
    jobject callback,
    jmethodID method,
    int32_t prompt_tokens,
    int32_t generated_tokens,
    int64_t ttft_ms,
    int64_t total_ms) {
    if (!method || !callback) return;
    env->CallVoidMethod(
        callback,
        method,
        static_cast<jint>(prompt_tokens),
        static_cast<jint>(generated_tokens),
        static_cast<jlong>(ttft_ms),
        static_cast<jlong>(total_ms));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

std::string token_to_piece_str(const llama_vocab * vocab, llama_token token) {
    std::string buf(64, '\0');
    int32_t n = llama_token_to_piece(vocab, token, buf.data(), static_cast<int32_t>(buf.size()), 0, false);
    if (n < 0) {
        buf.resize(static_cast<size_t>(-n));
        n = llama_token_to_piece(vocab, token, buf.data(), static_cast<int32_t>(buf.size()), 0, false);
    }
    if (n <= 0) return {};
    buf.resize(static_cast<size_t>(n));
    return buf;
}

} // namespace

// -----------------------------------------------------------------------------
// JNI exports for com.soham.skydive.runtime.LlamaCppNativeBridge
// -----------------------------------------------------------------------------

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_soham_skydive_runtime_LlamaCppNativeBridge_nativeGetRuntimeInfo(
    JNIEnv * env,
    jclass /*clazz*/) {
    ensure_backend_initialized();
    const char * sys_info = llama_print_system_info();
    std::ostringstream oss;
    oss << "{"
        << "\"engine\":\"llama.cpp\","
        << "\"versionTag\":" << json_quote(SKYDIVE_LLAMA_TAG) << ","
        << "\"commitSha\":" << json_quote(SKYDIVE_LLAMA_COMMIT) << ","
        << "\"compiler\":" << json_quote(compiler_description()) << ","
        << "\"abi\":" << json_quote(SKYDIVE_ANDROID_ABI) << ","
        << "\"buildType\":" << json_quote(SKYDIVE_BUILD_TYPE) << ","
        << "\"simdFlags\":" << json_quote(SKYDIVE_SIMD_FLAGS) << ","
        << "\"vulkanCompiled\":" << (SKYDIVE_VULKAN_ENABLED ? "true" : "false") << ","
        << "\"openclCompiled\":" << (SKYDIVE_OPENCL_ENABLED ? "true" : "false") << ","
        << "\"openmpCompiled\":" << (SKYDIVE_OPENMP_ENABLED ? "true" : "false") << ","
        << "\"kleidiaiCompiled\":" << (SKYDIVE_KLEIDIAI_ENABLED ? "true" : "false") << ","
        << "\"systemInfo\":" << json_quote(sys_info ? sys_info : "")
        << "}";
    return utf8_to_jstring(env, oss.str());
}

JNIEXPORT jstring JNICALL
Java_com_soham_skydive_runtime_LlamaCppNativeBridge_nativeGetLastError(
    JNIEnv * env,
    jclass /*clazz*/) {
    return utf8_to_jstring(env, g_last_error);
}

JNIEXPORT jstring JNICALL
Java_com_soham_skydive_runtime_LlamaCppNativeBridge_nativeInspectGgufMetadata(
    JNIEnv * env,
    jclass /*clazz*/,
    jstring jmodel_path) {
    try {
        std::string model_path;
        if (!jstring_to_utf8(env, jmodel_path, model_path)) {
            std::ostringstream err;
            err << "{\"ok\":false,\"error\":\"Failed to decode modelPath UTF-8\"}";
            return utf8_to_jstring(env, err.str());
        }

        uint64_t file_size = 0;
        std::string stat_err;
        if (!stat_regular_file(model_path, file_size, stat_err)) {
            std::ostringstream err;
            err << "{\"ok\":false,\"error\":" << json_quote(stat_err) << "}";
            return utf8_to_jstring(env, err.str());
        }

        struct gguf_init_params params {};
        params.no_alloc = true;
        params.ctx = nullptr;

        struct gguf_context * gctx = gguf_init_from_file(model_path.c_str(), params);
        if (!gctx) {
            std::ostringstream err;
            err << "{\"ok\":false,\"error\":\"Failed to parse GGUF header (invalid or unsupported file)\"}";
            return utf8_to_jstring(env, err.str());
        }

        std::string arch;
        get_gguf_string(gctx, "general.architecture", arch);

        std::string name;
        get_gguf_string(gctx, "general.name", name);

        std::string author;
        get_gguf_string(gctx, "general.author", author);

        std::string license;
        get_gguf_string(gctx, "general.license", license);

        int64_t file_type = -1;
        get_gguf_int64(gctx, "general.file_type", file_type);
        std::string file_type_name = "UNKNOWN";
        if (file_type >= 0 && file_type < 1000) {
            const char * ft = llama_ftype_name(static_cast<enum llama_ftype>(file_type));
            if (ft && ft[0] != '\0') {
                file_type_name = ft;
            }
        }

        int64_t context_length = 0;
        int64_t embedding_length = 0;
        int64_t block_count = 0;
        int64_t head_count = 0;
        int64_t head_count_kv = 0;
        int64_t vocab_size_kv = 0;

        if (!arch.empty()) {
            get_gguf_int64(gctx, (arch + ".context_length").c_str(), context_length);
            get_gguf_int64(gctx, (arch + ".embedding_length").c_str(), embedding_length);
            get_gguf_int64(gctx, (arch + ".block_count").c_str(), block_count);
            get_gguf_int64(gctx, (arch + ".attention.head_count").c_str(), head_count);
            get_gguf_int64(gctx, (arch + ".attention.head_count_kv").c_str(), head_count_kv);
            get_gguf_int64(gctx, (arch + ".vocab_size").c_str(), vocab_size_kv);
        }

        uint64_t vocab_size = 0;
        if (!get_gguf_array_len(gctx, "tokenizer.ggml.tokens", vocab_size) && vocab_size_kv > 0) {
            vocab_size = static_cast<uint64_t>(vocab_size_kv);
        }

        std::string chat_template;
        bool has_chat_template = get_gguf_string(gctx, "tokenizer.chat_template", chat_template);
        bool chat_template_truncated = false;
        if (chat_template.size() > kMaxInspectChatTemplateBytes) {
            chat_template.resize(kMaxInspectChatTemplateBytes);
            chat_template_truncated = true;
        }

        const uint32_t gguf_version = gguf_get_version(gctx);
        const int64_t n_tensors = gguf_get_n_tensors(gctx);

        // Estimate exact parameter count directly from tensor dimensions without loading weights.
        uint64_t param_count = 0;
        std::unordered_map<int, uint64_t> tensor_type_counts;
        for (int64_t i = 0; i < n_tensors; ++i) {
            const int64_t * ne = gguf_get_tensor_ne(gctx, i);
            if (ne) {
                uint64_t elems = 1;
                for (int d = 0; d < GGML_MAX_DIMS; ++d) {
                    if (ne[d] > 0) {
                        elems *= static_cast<uint64_t>(ne[d]);
                    }
                }
                param_count += elems;
            }
            const enum ggml_type ttype = gguf_get_tensor_type(gctx, i);
            tensor_type_counts[static_cast<int>(ttype)]++;
        }

        // If general.file_type was missing, report dominant tensor ggml type.
        if (file_type_name == "UNKNOWN" && !tensor_type_counts.empty()) {
            int dominant_type = 0;
            uint64_t dominant_count = 0;
            for (const auto & kv : tensor_type_counts) {
                if (kv.second > dominant_count) {
                    dominant_type = kv.first;
                    dominant_count = kv.second;
                }
            }
            const char * tname = ggml_type_name(static_cast<enum ggml_type>(dominant_type));
            if (tname) file_type_name = tname;
        }

        gguf_free(gctx);

        std::ostringstream oss;
        oss << "{"
            << "\"ok\":true,"
            << "\"ggufVersion\":" << gguf_version << ","
            << "\"fileSizeBytes\":" << file_size << ","
            << "\"architecture\":" << json_quote(arch) << ","
            << "\"name\":" << json_quote(name) << ","
            << "\"author\":" << json_quote(author) << ","
            << "\"license\":" << json_quote(license) << ","
            << "\"fileType\":" << file_type << ","
            << "\"quantization\":" << json_quote(file_type_name) << ","
            << "\"contextLength\":" << context_length << ","
            << "\"embeddingLength\":" << embedding_length << ","
            << "\"blockCount\":" << block_count << ","
            << "\"headCount\":" << head_count << ","
            << "\"headCountKv\":" << head_count_kv << ","
            << "\"vocabSize\":" << vocab_size << ","
            << "\"tensorCount\":" << n_tensors << ","
            << "\"parameterCountEstimate\":" << param_count << ","
            << "\"hasChatTemplate\":" << (has_chat_template ? "true" : "false") << ","
            << "\"chatTemplateTruncated\":" << (chat_template_truncated ? "true" : "false") << ","
            << "\"chatTemplate\":" << (has_chat_template ? json_quote(chat_template) : "null")
            << "}";
        return utf8_to_jstring(env, oss.str());
    } catch (const std::exception & e) {
        std::ostringstream err;
        err << "{\"ok\":false,\"error\":" << json_quote(e.what()) << "}";
        return utf8_to_jstring(env, err.str());
    } catch (...) {
        return utf8_to_jstring(env, "{\"ok\":false,\"error\":\"Unexpected native exception during GGUF inspection\"}");
    }
}

JNIEXPORT jlong JNICALL
Java_com_soham_skydive_runtime_LlamaCppNativeBridge_nativeLoadModel(
    JNIEnv * env,
    jclass /*clazz*/,
    jstring jmodel_path,
    jint jn_ctx,
    jint jn_threads,
    jint jn_batch,
    jboolean juse_mmap,
    jboolean juse_mlock,
    jint jn_gpu_layers) {
    clear_last_error();
    try {
        ensure_backend_initialized();

        std::string model_path;
        if (!jstring_to_utf8(env, jmodel_path, model_path)) {
            set_last_error("Failed to decode modelPath UTF-8");
            return 0;
        }

        uint64_t file_size = 0;
        std::string stat_err;
        if (!stat_regular_file(model_path, file_size, stat_err)) {
            set_last_error(stat_err);
            return 0;
        }

        const int32_t req_ctx = (jn_ctx > 0)
            ? std::clamp<int32_t>(static_cast<int32_t>(jn_ctx), kMinCtx, kMaxCtx)
            : kDefaultCtx;
        const int32_t req_threads = (jn_threads > 0)
            ? std::clamp<int32_t>(static_cast<int32_t>(jn_threads), 1, kMaxThreads)
            : default_thread_count();
        const int32_t req_batch = (jn_batch > 0)
            ? std::clamp<int32_t>(static_cast<int32_t>(jn_batch), 1, std::min(req_ctx, kMaxBatch))
            : std::min(req_ctx, kDefaultBatch);

        auto slot = std::make_shared<ModelSlot>();
        slot->model_path = model_path;
        slot->file_size_bytes = file_size;
        slot->n_threads = req_threads;

        struct llama_model_params mparams = llama_model_default_params();
        if (juse_mmap && juse_mlock) {
            mparams.load_mode = LLAMA_LOAD_MODE_MMAP_MLOCK;
        } else if (juse_mmap) {
            mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
        } else if (juse_mlock) {
            mparams.load_mode = LLAMA_LOAD_MODE_MLOCK;
        } else {
            mparams.load_mode = LLAMA_LOAD_MODE_NONE;
        }
        // Only offload layers to GPU if a GPU backend was actually compiled in.
#if SKYDIVE_VULKAN_ENABLED || SKYDIVE_OPENCL_ENABLED
        mparams.n_gpu_layers = std::max<int32_t>(0, static_cast<int32_t>(jn_gpu_layers));
#else
        (void) jn_gpu_layers;
        mparams.n_gpu_layers = 0;
#endif

        slot->model = llama_model_load_from_file(model_path.c_str(), mparams);
        if (!slot->model) {
            set_last_error("llama_model_load_from_file failed for: " + model_path);
            return 0;
        }

        slot->vocab = llama_model_get_vocab(slot->model);
        if (!slot->vocab) {
            set_last_error("llama_model_get_vocab returned null");
            return 0;
        }

        struct llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = static_cast<uint32_t>(req_ctx);
        cparams.n_batch = static_cast<uint32_t>(req_batch);
        cparams.n_ubatch = static_cast<uint32_t>(std::min<int32_t>(req_batch, 256));
        cparams.n_seq_max = 1;
        cparams.n_threads = req_threads;
        cparams.n_threads_batch = req_threads;
        cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        cparams.abort_callback = abort_callback_fn;
        cparams.abort_callback_data = &slot->cancel_requested;

        slot->ctx = llama_init_from_model(slot->model, cparams);
        if (!slot->ctx) {
            set_last_error("llama_init_from_model failed (check available memory and nCtx)");
            return 0;
        }

        slot->n_ctx = static_cast<int32_t>(llama_n_ctx(slot->ctx));
        slot->n_batch = static_cast<int32_t>(llama_n_batch(slot->ctx));

        jlong handle = 0;
        {
            std::lock_guard<std::mutex> lock(g_registry_mutex);
            handle = g_next_handle_id++;
            g_models.emplace(handle, std::move(slot));
        }
        return handle;
    } catch (const std::exception & e) {
        set_last_error(std::string("Exception loading model: ") + e.what());
        return 0;
    } catch (...) {
        set_last_error("Unexpected native exception loading model");
        return 0;
    }
}

JNIEXPORT jlong JNICALL
Java_com_soham_skydive_runtime_LlamaCppNativeBridge_nativeGetModelMemoryEstimateBytes(
    JNIEnv * /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto slot = lookup_slot(handle);
    if (!slot || !slot->model || !slot->ctx) {
        return -1;
    }
    const uint64_t model_bytes = std::max<uint64_t>(llama_model_size(slot->model), slot->file_size_bytes);
    const int64_t n_layer = std::max<int32_t>(1, llama_model_n_layer(slot->model));
    const int64_t n_embd = std::max<int32_t>(64, llama_model_n_embd(slot->model));
    // Best-effort FP16 KV cache estimate (2 tensors K+V * 2 bytes) + conservative compute buffer.
    const uint64_t kv_bytes = static_cast<uint64_t>(slot->n_ctx)
        * static_cast<uint64_t>(n_layer)
        * static_cast<uint64_t>(n_embd)
        * 4ULL;
    const uint64_t overhead_bytes = std::max<uint64_t>(64ULL * 1024ULL * 1024ULL, model_bytes / 10ULL);
    const uint64_t total = model_bytes + kv_bytes + overhead_bytes;
    return static_cast<jlong>(std::min<uint64_t>(total, static_cast<uint64_t>(std::numeric_limits<jlong>::max())));
}

JNIEXPORT jint JNICALL
Java_com_soham_skydive_runtime_LlamaCppNativeBridge_nativeGenerateStream(
    JNIEnv * env,
    jclass /*clazz*/,
    jlong handle,
    jstring jprompt,
    jint jmax_tokens,
    jfloat jtemperature,
    jfloat jtop_p,
    jint jtop_k,
    jfloat jrepeat_penalty,
    jobjectArray jstop_sequences,
    jobject jcallback) {
    clear_last_error();

    auto slot = lookup_slot(handle);
    if (!slot || slot->closing.load(std::memory_order_acquire)) {
        set_last_error("Invalid or freed model handle");
        return kStatusErrorInvalidHandle;
    }
    if (!jprompt || !jcallback) {
        set_last_error("prompt and callback must not be null");
        return kStatusErrorInvalidArg;
    }

    std::unique_lock<std::mutex> gen_lock(slot->gen_mutex, std::try_to_lock);
    if (!gen_lock.owns_lock()) {
        set_last_error("Model handle is already busy generating");
        return kStatusErrorBusy;
    }
    if (slot->closing.load(std::memory_order_acquire) || !slot->ctx || !slot->vocab) {
        set_last_error("Model handle is closing");
        return kStatusErrorInvalidHandle;
    }

    const auto t_start = std::chrono::steady_clock::now();
    int64_t ttft_ms = -1;
    int32_t prompt_token_count = 0;
    int32_t generated_token_count = 0;

    jclass cb_cls = env->GetObjectClass(jcallback);
    if (!cb_cls) {
        env->ExceptionClear();
        set_last_error("Failed to resolve TokenStreamCallback class");
        return kStatusErrorCallback;
    }
    jmethodID on_token_mid = env->GetMethodID(cb_cls, "onToken", "(Ljava/lang/String;)Z");
    jmethodID on_stats_mid = env->GetMethodID(cb_cls, "onStats", "(IIJJ)V");
    env->DeleteLocalRef(cb_cls);
    if (!on_token_mid) {
        env->ExceptionClear();
        set_last_error("TokenStreamCallback.onToken(String): Boolean method not found");
        return kStatusErrorCallback;
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        on_stats_mid = nullptr;
    }

    struct llama_batch_ext * batch = nullptr;
    struct llama_sampler * sampler = nullptr;
    jint final_status = kStatusOk;

    auto finish = [&](jint status) -> jint {
        if (sampler) {
            llama_sampler_free(sampler);
            sampler = nullptr;
        }
        if (batch) {
            llama_batch_ext_free(batch);
            batch = nullptr;
        }
        const auto t_end = std::chrono::steady_clock::now();
        const int64_t total_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_end - t_start).count();
        if (status != kStatusErrorCallback) {
            invoke_on_stats(env, jcallback, on_stats_mid, prompt_token_count, generated_token_count, ttft_ms, total_ms);
        }
        return status;
    };

    try {
        std::string prompt;
        if (!jstring_to_utf8(env, jprompt, prompt)) {
            set_last_error("Failed to decode prompt UTF-8");
            return finish(kStatusErrorInvalidArg);
        }

        std::vector<std::string> stop_sequences;
        size_t max_stop_len = 0;
        if (jstop_sequences) {
            const jsize n_stops = env->GetArrayLength(jstop_sequences);
            stop_sequences.reserve(static_cast<size_t>(std::max<jsize>(0, n_stops)));
            for (jsize i = 0; i < n_stops; ++i) {
                auto js = static_cast<jstring>(env->GetObjectArrayElement(jstop_sequences, i));
                if (js) {
                    std::string s;
                    if (jstring_to_utf8(env, js, s) && !s.empty()) {
                        max_stop_len = std::max(max_stop_len, s.size());
                        stop_sequences.push_back(std::move(s));
                    }
                    env->DeleteLocalRef(js);
                }
            }
        }

        slot->cancel_requested.store(false, std::memory_order_release);
        if (slot->closing.load(std::memory_order_acquire)) {
            return finish(kStatusCancelled);
        }

        // Reset KV/recurrent memory cleanly for each prompt generation.
        llama_memory_t mem = llama_get_memory(slot->ctx);
        if (mem) {
            llama_memory_clear(mem, true);
        }
        llama_set_abort_callback(slot->ctx, abort_callback_fn, &slot->cancel_requested);

        // Tokenize prompt (two-pass exact sizing).
        const int32_t approx_max = static_cast<int32_t>(prompt.size()) + 16;
        std::vector<llama_token> prompt_tokens(static_cast<size_t>(approx_max));
        int32_t n_prompt = llama_tokenize(
            slot->vocab,
            prompt.data(),
            static_cast<int32_t>(prompt.size()),
            prompt_tokens.data(),
            static_cast<int32_t>(prompt_tokens.size()),
            true,
            true);
        if (n_prompt == std::numeric_limits<int32_t>::min()) {
            set_last_error("Prompt tokenization overflow");
            return finish(kStatusErrorTokenize);
        }
        if (n_prompt < 0) {
            const int32_t needed = -n_prompt;
            prompt_tokens.resize(static_cast<size_t>(needed));
            n_prompt = llama_tokenize(
                slot->vocab,
                prompt.data(),
                static_cast<int32_t>(prompt.size()),
                prompt_tokens.data(),
                needed,
                true,
                true);
        }
        if (n_prompt <= 0) {
            set_last_error("Prompt tokenized to 0 tokens");
            return finish(kStatusErrorTokenize);
        }
        prompt_tokens.resize(static_cast<size_t>(n_prompt));
        prompt_token_count = n_prompt;

        if (n_prompt >= slot->n_ctx) {
            set_last_error("Prompt exceeds model context length");
            return finish(kStatusContextFull);
        }

        // Evaluate prompt in batches using v1.2.0 extended batch + llama_process API.
        batch = llama_batch_ext_init(slot->ctx);
        if (!batch) {
            set_last_error("llama_batch_ext_init failed");
            return finish(kStatusErrorInternal);
        }

        int32_t last_prompt_logit_idx = 0;
        for (int32_t offset = 0; offset < n_prompt; offset += slot->n_batch) {
            if (slot->cancel_requested.load(std::memory_order_acquire)
                || slot->closing.load(std::memory_order_acquire)) {
                return finish(kStatusCancelled);
            }

            const int32_t chunk = std::min<int32_t>(slot->n_batch, n_prompt - offset);
            llama_batch_ext_clear(batch);
            for (int32_t i = 0; i < chunk; ++i) {
                const int32_t idx = llama_batch_ext_add_token(batch, 0, prompt_tokens[static_cast<size_t>(offset + i)]);
                if (idx < 0) {
                    set_last_error("llama_batch_ext_add_token failed during prompt eval");
                    return finish(kStatusErrorDecode);
                }
                const llama_pos pos = static_cast<llama_pos>(offset + i);
                llama_batch_ext_set_pos(batch, idx, &pos);
                const bool want_logits = (offset + i == n_prompt - 1);
                llama_batch_ext_set_output_logits(batch, idx, want_logits);
                if (want_logits) {
                    last_prompt_logit_idx = idx;
                }
            }

            const int32_t rc = llama_process(slot->ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
            if (slot->cancel_requested.load(std::memory_order_acquire) || rc == 2) {
                return finish(kStatusCancelled);
            }
            if (rc == 1) {
                set_last_error("Context KV cache full during prompt evaluation");
                return finish(kStatusContextFull);
            }
            if (rc < 0) {
                set_last_error("llama_process failed during prompt evaluation with code " + std::to_string(rc));
                return finish(kStatusErrorDecode);
            }
        }

        // Configure sampler chain.
        auto sparams = llama_sampler_chain_default_params();
        sampler = llama_sampler_chain_init(sparams);
        if (!sampler) {
            set_last_error("llama_sampler_chain_init failed");
            return finish(kStatusErrorInternal);
        }

        const int32_t n_vocab = llama_vocab_n_tokens(slot->vocab);
        const bool use_repeat_penalty = std::isfinite(jrepeat_penalty) && jrepeat_penalty > 0.0f && std::fabs(jrepeat_penalty - 1.0f) > 1e-4f;
        const bool greedy = (!std::isfinite(jtemperature) || jtemperature <= 0.0f);

        if (greedy) {
            if (use_repeat_penalty) {
                llama_sampler_chain_add(sampler, llama_sampler_init_penalties(n_vocab, kPenaltyLastN, jrepeat_penalty, 0.0f, 0.0f));
            }
            llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
        } else {
            if (jtop_k > 0) {
                llama_sampler_chain_add(sampler, llama_sampler_init_top_k(static_cast<int32_t>(jtop_k)));
            }
            if (std::isfinite(jtop_p) && jtop_p > 0.0f && jtop_p < 1.0f) {
                llama_sampler_chain_add(sampler, llama_sampler_init_top_p(jtop_p, 1));
            }
            if (use_repeat_penalty) {
                llama_sampler_chain_add(sampler, llama_sampler_init_penalties(n_vocab, kPenaltyLastN, jrepeat_penalty, 0.0f, 0.0f));
            }
            llama_sampler_chain_add(sampler, llama_sampler_init_temp(jtemperature));
            llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
        }

        const int32_t max_new_tokens = (jmax_tokens > 0)
            ? static_cast<int32_t>(jmax_tokens)
            : std::max<int32_t>(1, slot->n_ctx - n_prompt);

        std::string utf8_pending;
        std::string stop_holdback;
        int32_t current_pos = n_prompt;
        int32_t sample_idx = last_prompt_logit_idx;

        const size_t holdback_limit = (max_stop_len > 1) ? (max_stop_len - 1) : 0;

        auto flush_emit = [&](const std::string & text, bool & stopped_by_callback) -> bool {
            if (text.empty()) return true;
            return invoke_on_token(env, jcallback, on_token_mid, text, stopped_by_callback);
        };

        for (int32_t step = 0; step < max_new_tokens; ++step) {
            if (slot->cancel_requested.load(std::memory_order_acquire)
                || slot->closing.load(std::memory_order_acquire)) {
                final_status = kStatusCancelled;
                break;
            }
            if (current_pos >= slot->n_ctx) {
                final_status = kStatusContextFull;
                break;
            }

            const llama_token next_token = llama_sampler_sample(sampler, slot->ctx, sample_idx);
            if (llama_vocab_is_eog(slot->vocab, next_token)) {
                final_status = kStatusOk;
                break;
            }

            if (ttft_ms < 0) {
                const auto t_first = std::chrono::steady_clock::now();
                ttft_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_first - t_start).count();
            }
            generated_token_count++;

            utf8_pending += token_to_piece_str(slot->vocab, next_token);
            const size_t complete_len = valid_utf8_prefix_len(utf8_pending);
            if (complete_len > 0) {
                std::string piece = utf8_pending.substr(0, complete_len);
                utf8_pending.erase(0, complete_len);

                if (stop_sequences.empty()) {
                    bool cb_stop = false;
                    if (!flush_emit(piece, cb_stop)) {
                        return finish(kStatusErrorCallback);
                    }
                    if (cb_stop) {
                        final_status = kStatusCancelled;
                        break;
                    }
                } else {
                    stop_holdback += piece;
                    const StopMatchResult m = find_earliest_stop(stop_holdback, stop_sequences);
                    if (m.matched) {
                        if (m.match_pos > 0) {
                            bool cb_stop = false;
                            if (!flush_emit(stop_holdback.substr(0, m.match_pos), cb_stop)) {
                                return finish(kStatusErrorCallback);
                            }
                        }
                        stop_holdback.clear();
                        final_status = kStatusOk;
                        break;
                    }
                    if (stop_holdback.size() > holdback_limit) {
                        const size_t emit_len = stop_holdback.size() - holdback_limit;
                        std::string safe_prefix = stop_holdback.substr(0, emit_len);
                        stop_holdback.erase(0, emit_len);
                        bool cb_stop = false;
                        if (!flush_emit(safe_prefix, cb_stop)) {
                            return finish(kStatusErrorCallback);
                        }
                        if (cb_stop) {
                            final_status = kStatusCancelled;
                            break;
                        }
                    }
                }
            }

            if (slot->cancel_requested.load(std::memory_order_acquire)
                || slot->closing.load(std::memory_order_acquire)) {
                final_status = kStatusCancelled;
                break;
            }

            if (step + 1 >= max_new_tokens) {
                final_status = kStatusOk;
                break;
            }

            llama_batch_ext_clear(batch);
            const int32_t idx = llama_batch_ext_add_token(batch, 0, next_token);
            if (idx < 0) {
                set_last_error("llama_batch_ext_add_token failed during token decode");
                return finish(kStatusErrorDecode);
            }
            const llama_pos pos = static_cast<llama_pos>(current_pos);
            llama_batch_ext_set_pos(batch, idx, &pos);
            llama_batch_ext_set_output_logits(batch, idx, true);
            sample_idx = idx;

            const int32_t rc = llama_process(slot->ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
            if (slot->cancel_requested.load(std::memory_order_acquire) || rc == 2) {
                final_status = kStatusCancelled;
                break;
            }
            if (rc == 1) {
                final_status = kStatusContextFull;
                break;
            }
            if (rc < 0) {
                set_last_error("llama_process failed during generation with code " + std::to_string(rc));
                return finish(kStatusErrorDecode);
            }
            current_pos++;
        }

        // Flush any non-stop trailing holdback bytes if generation ended normally (not cancelled).
        if (final_status == kStatusOk && !stop_holdback.empty()) {
            const StopMatchResult m = find_earliest_stop(stop_holdback, stop_sequences);
            const size_t emit_len = m.matched ? m.match_pos : stop_holdback.size();
            if (emit_len > 0) {
                bool cb_stop = false;
                if (!flush_emit(stop_holdback.substr(0, emit_len), cb_stop)) {
                    return finish(kStatusErrorCallback);
                }
            }
        }

        return finish(final_status);
    } catch (const std::exception & e) {
        set_last_error(std::string("Exception during generation: ") + e.what());
        return finish(kStatusErrorInternal);
    } catch (...) {
        set_last_error("Unexpected native exception during generation");
        return finish(kStatusErrorInternal);
    }
}

JNIEXPORT void JNICALL
Java_com_soham_skydive_runtime_LlamaCppNativeBridge_nativeRequestCancel(
    JNIEnv * /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto slot = lookup_slot(handle);
    if (slot) {
        slot->cancel_requested.store(true, std::memory_order_release);
    }
}

JNIEXPORT void JNICALL
Java_com_soham_skydive_runtime_LlamaCppNativeBridge_nativeFreeModel(
    JNIEnv * /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    if (handle <= 0) return;
    std::shared_ptr<ModelSlot> slot;
    {
        std::lock_guard<std::mutex> lock(g_registry_mutex);
        auto it = g_models.find(handle);
        if (it == g_models.end()) {
            return; // Idempotent double-free protection.
        }
        slot = std::move(it->second);
        g_models.erase(it);
    }
    if (slot) {
        // Signal any in-flight generation to abort immediately.
        // Model resources are freed deterministically as soon as the last shared_ptr drops.
        slot->closing.store(true, std::memory_order_release);
        slot->cancel_requested.store(true, std::memory_order_release);
    }
}

} // extern "C"
