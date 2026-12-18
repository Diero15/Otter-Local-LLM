// JNI bridge between org.nehuatl.llamacpp.LlamaAndroid and upstream llama.cpp.
// Staging copy: _gpu_build/jni/otter_llama.cpp
//
// Uses:
//   llama_backend_init / llama_log_set / ggml_backend_load_all_from_path
//   llama_model_load_from_file / llama_init_from_model / llama_model_desc
//   llama_supports_gpu_offload / llama_vocab_is_eog / llama_tokenize
//   llama_process (LLAMA_PROCESS_TYPE_DECODE) with common_batch
//   common_sampler_init / common_sampler_sample / common_sampler_accept
//   llama_memory_seq_rm / llama_memory_seq_add (context shift)
//   llama_state_seq_save_file / llama_state_seq_load_file (sessions)

#include <jni.h>
#include <android/log.h>

#include "ggml-backend.h"
#include "llama.h"

#include "common.h"
#include "sampling.h"

#include <fcntl.h>
#include <unistd.h>
#include <dirent.h>
#include <dlfcn.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#define OTTER_TAG "otterllama"

#define LOGi(...) __android_log_print(ANDROID_LOG_INFO,  OTTER_TAG, __VA_ARGS__)
#define LOGw(...) __android_log_print(ANDROID_LOG_WARN,  OTTER_TAG, __VA_ARGS__)
#define LOGe(...) __android_log_print(ANDROID_LOG_ERROR, OTTER_TAG, __VA_ARGS__)

// ---------------------------------------------------------------------------
// Logging
// ---------------------------------------------------------------------------

static void otter_log_callback(enum ggml_log_level level, const char * text, void * /*user_data*/) {
    int prio = ANDROID_LOG_DEFAULT;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case GGML_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
        case GGML_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
        default:                  prio = ANDROID_LOG_DEFAULT; break;
    }
    __android_log_write(prio, OTTER_TAG, text);
}

// ---------------------------------------------------------------------------
// JNI helpers: Java strings, HashMap<String, Object> output, Map input
// ---------------------------------------------------------------------------

static jstring new_jstring(JNIEnv * env, const std::string & text) {
    // Build the String from raw UTF-8 bytes; NewStringUTF would reject 4-byte
    // sequences (emoji and other supplementary characters).
    jclass str_class = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(str_class, "<init>", "([BLjava/lang/String;)V");
    jbyteArray bytes = env->NewByteArray((jsize) text.size());
    if (bytes != nullptr && !text.empty()) {
        env->SetByteArrayRegion(bytes, 0, (jsize) text.size(),
                               reinterpret_cast<const jbyte *>(text.data()));
    }
    jstring charset = env->NewStringUTF("UTF-8");
    jstring result = (jstring) env->NewObject(str_class, ctor, bytes, charset);
    if (charset != nullptr) env->DeleteLocalRef(charset);
    if (bytes != nullptr) env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(str_class);
    return result;
}

static std::string jstring_to_string(JNIEnv * env, jstring value) {
    if (value == nullptr) return {};
    const char * chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

struct hash_map_cache {
    jclass    clazz = nullptr;
    jmethodID ctor  = nullptr;
    jmethodID put   = nullptr;
};

static hash_map_cache & hash_map_cache_for(JNIEnv * env) {
    static hash_map_cache cache;
    static std::once_flag once;
    std::call_once(once, [env]() {
        jclass local = env->FindClass("java/util/HashMap");
        cache.clazz = (jclass) env->NewGlobalRef(local);
        env->DeleteLocalRef(local);
        cache.ctor = env->GetMethodID(cache.clazz, "<init>", "()V");
        cache.put  = env->GetMethodID(cache.clazz, "put",
                                     "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
    });
    return cache;
}

static jobject make_hash_map(JNIEnv * env) {
    hash_map_cache & cache = hash_map_cache_for(env);
    return env->NewObject(cache.clazz, cache.ctor);
}

static void map_put(JNIEnv * env, jobject map, const char * key, jobject value) {
    hash_map_cache & cache = hash_map_cache_for(env);
    jstring jkey = env->NewStringUTF(key);
    jobject old = env->CallObjectMethod(map, cache.put, jkey, value);
    if (old != nullptr) env->DeleteLocalRef(old);
    env->DeleteLocalRef(jkey);
}

static void map_put_int(JNIEnv * env, jobject map, const char * key, jint value) {
    jclass cls = env->FindClass("java/lang/Integer");
    jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(I)Ljava/lang/Integer;");
    jobject boxed = env->CallStaticObjectMethod(cls, mid, value);
    map_put(env, map, key, boxed);
    env->DeleteLocalRef(boxed);
    env->DeleteLocalRef(cls);
}

static void map_put_bool(JNIEnv * env, jobject map, const char * key, jboolean value) {
    jclass cls = env->FindClass("java/lang/Boolean");
    jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(Z)Ljava/lang/Boolean;");
    jobject boxed = env->CallStaticObjectMethod(cls, mid, value);
    map_put(env, map, key, boxed);
    env->DeleteLocalRef(boxed);
    env->DeleteLocalRef(cls);
}

static void map_put_string(JNIEnv * env, jobject map, const char * key, const std::string & value) {
    jstring jvalue = new_jstring(env, value);
    map_put(env, map, key, jvalue);
    env->DeleteLocalRef(jvalue);
}

static jobject make_error_map(JNIEnv * env, const char * message) {
    jobject map = make_hash_map(env);
    map_put_string(env, map, "error", message);
    return map;
}

static jobject map_get(JNIEnv * env, jobject map, const char * key) {
    jclass map_class = env->FindClass("java/util/Map");
    jmethodID get = env->GetMethodID(map_class, "get", "(Ljava/lang/Object;)Ljava/lang/Object;");
    jstring jkey = env->NewStringUTF(key);
    jobject value = env->CallObjectMethod(map, get, jkey);
    env->DeleteLocalRef(jkey);
    env->DeleteLocalRef(map_class);
    return value;
}

static bool map_has(JNIEnv * env, jobject map, const char * key) {
    jobject value = map_get(env, map, key);
    if (value == nullptr) return false;
    env->DeleteLocalRef(value);
    return true;
}

static int map_get_int(JNIEnv * env, jobject map, const char * key, int def) {
    jobject value = map_get(env, map, key);
    if (value == nullptr) return def;
    int result = def;
    jclass number_class = env->FindClass("java/lang/Number");
    if (env->IsInstanceOf(value, number_class)) {
        jmethodID mid = env->GetMethodID(number_class, "intValue", "()I");
        result = env->CallIntMethod(value, mid);
    }
    env->DeleteLocalRef(number_class);
    env->DeleteLocalRef(value);
    return result;
}

static float map_get_float(JNIEnv * env, jobject map, const char * key, float def) {
    jobject value = map_get(env, map, key);
    if (value == nullptr) return def;
    float result = def;
    jclass number_class = env->FindClass("java/lang/Number");
    if (env->IsInstanceOf(value, number_class)) {
        jmethodID mid = env->GetMethodID(number_class, "floatValue", "()F");
        result = env->CallFloatMethod(value, mid);
    }
    env->DeleteLocalRef(number_class);
    env->DeleteLocalRef(value);
    return result;
}

static bool map_get_bool(JNIEnv * env, jobject map, const char * key, bool def) {
    jobject value = map_get(env, map, key);
    if (value == nullptr) return def;
    bool result = def;
    jclass bool_class = env->FindClass("java/lang/Boolean");
    if (env->IsInstanceOf(value, bool_class)) {
        jmethodID mid = env->GetMethodID(bool_class, "booleanValue", "()Z");
        result = env->CallBooleanMethod(value, mid);
    } else {
        jclass number_class = env->FindClass("java/lang/Number");
        if (env->IsInstanceOf(value, number_class)) {
            jmethodID mid = env->GetMethodID(number_class, "intValue", "()I");
            result = env->CallIntMethod(value, mid) != 0;
        }
        env->DeleteLocalRef(number_class);
    }
    env->DeleteLocalRef(bool_class);
    env->DeleteLocalRef(value);
    return result;
}

static std::string map_get_string(JNIEnv * env, jobject map, const char * key,
                                  const std::string & def) {
    jobject value = map_get(env, map, key);
    if (value == nullptr) return def;
    std::string result = def;
    jclass str_class = env->FindClass("java/lang/String");
    if (env->IsInstanceOf(value, str_class)) {
        result = jstring_to_string(env, (jstring) value);
    }
    env->DeleteLocalRef(str_class);
    env->DeleteLocalRef(value);
    return result;
}

static std::vector<std::string> map_get_string_list(JNIEnv * env, jobject map, const char * key) {
    std::vector<std::string> result;
    jobject value = map_get(env, map, key);
    if (value == nullptr) return result;
    jclass list_class = env->FindClass("java/util/List");
    if (env->IsInstanceOf(value, list_class)) {
        jmethodID size_mid = env->GetMethodID(list_class, "size", "()I");
        jmethodID get_mid  = env->GetMethodID(list_class, "get", "(I)Ljava/lang/Object;");
        jint n = env->CallIntMethod(value, size_mid);
        for (jint i = 0; i < n; i++) {
            jobject item = env->CallObjectMethod(value, get_mid, i);
            if (item == nullptr) continue;
            jclass str_class = env->FindClass("java/lang/String");
            if (env->IsInstanceOf(item, str_class)) {
                result.push_back(jstring_to_string(env, (jstring) item));
            }
            env->DeleteLocalRef(str_class);
            env->DeleteLocalRef(item);
        }
    }
    env->DeleteLocalRef(list_class);
    env->DeleteLocalRef(value);
    return result;
}

static void throw_java(JNIEnv * env, const char * class_name, const char * message) {
    jclass cls = env->FindClass(class_name);
    if (cls != nullptr) {
        env->ThrowNew(cls, message);
        env->DeleteLocalRef(cls);
    }
}

// ---------------------------------------------------------------------------
// Small utilities
// ---------------------------------------------------------------------------

static std::string uri_to_path(const std::string & uri) {
    std::string s = uri;
    if (s.rfind("file://", 0) == 0) {
        s = s.substr(7);
    } else if (s.rfind("file:", 0) == 0) {
        s = s.substr(5);
    }
    // Minimal percent-decoding (%20 and friends); Android file URIs escape spaces.
    std::string out;
    out.reserve(s.size());
    auto hex = [](char c) -> int {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    };
    for (size_t i = 0; i < s.size(); i++) {
        if (s[i] == '%' && i + 2 < s.size()) {
            const int hi = hex(s[i + 1]);
            const int lo = hex(s[i + 2]);
            if (hi >= 0 && lo >= 0) {
                out += (char) ((hi << 4) | lo);
                i += 2;
                continue;
            }
        }
        out += s[i];
    }
    return out;
}

static int default_thread_count() {
    const unsigned hw = std::thread::hardware_concurrency();
    if (hw == 0) return 4;
    return (int) std::min<unsigned>(hw, 8);
}

static bool is_valid_utf8(const std::string & text) {
    const unsigned char * bytes = (const unsigned char *) text.data();
    const size_t len = text.size();
    size_t i = 0;
    while (i < len) {
        const unsigned char c = bytes[i];
        size_t n = 0;
        if ((c & 0x80) == 0x00) n = 1;
        else if ((c & 0xE0) == 0xC0) n = 2;
        else if ((c & 0xF0) == 0xE0) n = 3;
        else if ((c & 0xF8) == 0xF0) n = 4;
        else return false;
        if (i + n > len) return false;
        for (size_t k = 1; k < n; k++) {
            if ((bytes[i + k] & 0xC0) != 0x80) return false;
        }
        i += n;
    }
    return true;
}

// Length of the longest prefix that ends on a complete UTF-8 code point.
static size_t utf8_complete_len(const char * data, size_t len) {
    size_t i = 0;
    while (i < len) {
        const unsigned char c = (unsigned char) data[i];
        size_t n = 0;
        if ((c & 0x80) == 0x00) n = 1;
        else if ((c & 0xE0) == 0xC0) n = 2;
        else if ((c & 0xF0) == 0xE0) n = 3;
        else if ((c & 0xF8) == 0xF0) n = 4;
        else return i;
        if (i + n > len) return i;
        for (size_t k = 1; k < n; k++) {
            if (((unsigned char) data[i + k] & 0xC0) != 0x80) return i;
        }
        i += n;
    }
    return i;
}

static std::vector<llama_token> tokenize_text(const llama_vocab * vocab,
                                             const std::string & text,
                                             bool add_special,
                                             bool parse_special) {
    int32_t n = llama_tokenize(vocab, text.data(), (int32_t) text.size(),
                               nullptr, 0, add_special, parse_special);
    if (n < 0) n = -n;
    if (n == 0) return {};
    std::vector<llama_token> tokens((size_t) n);
    const int32_t n2 = llama_tokenize(vocab, text.data(), (int32_t) text.size(),
                                     tokens.data(), n, add_special, parse_special);
    if (n2 < 0) return {};
    tokens.resize((size_t) n2);
    return tokens;
}

static bool parse_ggml_type(JNIEnv * env, jobject map, const char * key, enum ggml_type & out) {
    jobject value = map_get(env, map, key);
    if (value == nullptr) return false;
    bool parsed = true;
    jclass number_class = env->FindClass("java/lang/Number");
    jclass str_class    = env->FindClass("java/lang/String");
    if (env->IsInstanceOf(value, number_class)) {
        jmethodID mid = env->GetMethodID(number_class, "intValue", "()I");
        out = (enum ggml_type) env->CallIntMethod(value, mid);
    } else if (env->IsInstanceOf(value, str_class)) {
        std::string name = jstring_to_string(env, (jstring) value);
        std::transform(name.begin(), name.end(), name.begin(),
                       [](unsigned char c) { return (char) std::tolower(c); });
        if      (name == "f32")  out = GGML_TYPE_F32;
        else if (name == "f16")  out = GGML_TYPE_F16;
        else if (name == "bf16") out = GGML_TYPE_BF16;
        else if (name == "q8_0") out = GGML_TYPE_Q8_0;
        else if (name == "q4_0") out = GGML_TYPE_Q4_0;
        else if (name == "q4_1") out = GGML_TYPE_Q4_1;
        else if (name == "q5_0") out = GGML_TYPE_Q5_0;
        else if (name == "q5_1") out = GGML_TYPE_Q5_1;
        else {
            LOGw("Unknown cache type '%s', keeping default", name.c_str());
            parsed = false;
        }
    } else {
        parsed = false;
    }
    env->DeleteLocalRef(str_class);
    env->DeleteLocalRef(number_class);
    env->DeleteLocalRef(value);
    return parsed;
}

static bool parse_flash_attn(JNIEnv * env, jobject map, enum llama_flash_attn_type & out) {
    jobject value = map_get(env, map, "flash_attn");
    if (value == nullptr) return false;
    bool parsed = true;
    jclass bool_class   = env->FindClass("java/lang/Boolean");
    jclass number_class = env->FindClass("java/lang/Number");
    if (env->IsInstanceOf(value, bool_class)) {
        jmethodID mid = env->GetMethodID(bool_class, "booleanValue", "()Z");
        out = env->CallBooleanMethod(value, mid) ? LLAMA_FLASH_ATTN_TYPE_ENABLED
                                                : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    } else if (env->IsInstanceOf(value, number_class)) {
        jmethodID mid = env->GetMethodID(number_class, "intValue", "()I");
        const int v = env->CallIntMethod(value, mid);
        out = v < 0 ? LLAMA_FLASH_ATTN_TYPE_AUTO
                    : (v > 0 ? LLAMA_FLASH_ATTN_TYPE_ENABLED : LLAMA_FLASH_ATTN_TYPE_DISABLED);
    } else {
        parsed = false;
    }
    env->DeleteLocalRef(bool_class);
    env->DeleteLocalRef(number_class);
    env->DeleteLocalRef(value);
    return parsed;
}

// ---------------------------------------------------------------------------
// Context registry
// ---------------------------------------------------------------------------

struct llama_android_context {
    int id = 0;

    llama_model   * model = nullptr;
    llama_context * ctx   = nullptr;

    jobject   token_callback        = nullptr; // global ref to kotlin Function1
    jmethodID token_callback_invoke = nullptr;

    std::mutex gen_mutex;       // one completion / session op at a time
    std::atomic<bool> stop_flag{false};
    std::atomic<bool> predicting{false};

    std::vector<llama_token> tokens; // tokens currently present in the KV cache
    int n_past = 0;
};

static std::mutex g_registry_mutex;
static std::map<int, std::shared_ptr<llama_android_context>> g_contexts;

static int next_context_id() {
    static std::atomic<int> counter{0};
    int id = ++counter;
    if (id <= 0) {
        counter.store(1);
        id = 1;
    }
    return id;
}

static std::shared_ptr<llama_android_context> find_context(int id) {
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    auto it = g_contexts.find(id);
    if (it == g_contexts.end()) return nullptr;
    return it->second;
}

static void shift_context(llama_context * ctx, std::vector<llama_token> & tokens, int & n_past) {
    if (n_past <= 0) return;
    const int n_discard = n_past / 2;
    if (n_discard <= 0) return;

    llama_memory_t mem = llama_get_memory(ctx);
    LOGw("Context shift: discarding %d of %d tokens", n_discard, n_past);
    if (!llama_memory_seq_rm(mem, 0, 0, n_discard)) {
        // Memory that cannot remove a partial sequence: reset it.
        llama_memory_clear(mem, false);
        tokens.clear();
        n_past = 0;
        return;
    }
    llama_memory_seq_add(mem, 0, n_discard, n_past, -n_discard);
    tokens.erase(tokens.begin(), tokens.begin() + n_discard);
    n_past -= n_discard;
}

static void emit_token(JNIEnv * env, llama_android_context * wrapper, const std::string & piece) {
    if (piece.empty() || wrapper->token_callback == nullptr ||
        wrapper->token_callback_invoke == nullptr) {
        return;
    }
    jstring jpiece = new_jstring(env, piece);
    jobject ignored = env->CallObjectMethod(wrapper->token_callback,
                                            wrapper->token_callback_invoke, jpiece);
    if (ignored != nullptr) env->DeleteLocalRef(ignored);
    env->DeleteLocalRef(jpiece);
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        wrapper->stop_flag.store(true);
    }
}

// ---------------------------------------------------------------------------
// Carga de backends (Vulkan + variantes de CPU) y diagnóstico
// ---------------------------------------------------------------------------

static std::mutex g_backend_mutex;
static std::string g_backend_info = "backend nativo sin inicializar";
static bool g_gpu_backend_loaded = false;

static const char * dev_type_label(enum ggml_backend_dev_type t) {
    switch (t) {
        case GGML_BACKEND_DEVICE_TYPE_CPU:   return "CPU";
        case GGML_BACKEND_DEVICE_TYPE_GPU:   return "GPU";
        case GGML_BACKEND_DEVICE_TYPE_IGPU:  return "iGPU";
        case GGML_BACKEND_DEVICE_TYPE_ACCEL: return "ACCEL";
        case GGML_BACKEND_DEVICE_TYPE_META:  return "META";
        default:                             return "?";
    }
}

static std::string describe_devices() {
    std::string out;
    const size_t n = ggml_backend_dev_count();
    for (size_t i = 0; i < n; i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (dev == nullptr) continue;
        if (!out.empty()) out += " | ";
        const char * desc = ggml_backend_dev_description(dev);
        if (desc == nullptr || desc[0] == '\0') desc = ggml_backend_dev_name(dev);
        out += std::string("[") + dev_type_label(ggml_backend_dev_type(dev)) + "] ";
        out += (desc != nullptr && desc[0] != '\0') ? desc : "?";
    }
    return out.empty() ? "sin dispositivos" : out;
}

// ggml_backend_load_all_from_path() solo busca archivos llamados
// "libggml-vulkan-<variante>.so"; el nuestro es "libggml-vulkan.so", así que
// se carga explícitamente por ruta absoluta.
static void load_gpu_backend_from_dir(const char * dir) {
    if (dir == nullptr || dir[0] == '\0') return;
    DIR * d = opendir(dir);
    if (d == nullptr) {
        LOGw("No se pudo abrir %s para cargar backends", dir);
        return;
    }
    std::vector<std::string> candidates;
    struct dirent * entry;
    while ((entry = readdir(d)) != nullptr) {
        const std::string name = entry->d_name;
        if (name.rfind("libggml-vulkan", 0) == 0 && name.size() > 3 &&
            name.compare(name.size() - 3, 3, ".so") == 0) {
            candidates.push_back(std::string(dir) + "/" + name);
        }
    }
    closedir(d);

    if (candidates.empty()) {
        LOGw("No se encontro libggml-vulkan*.so en %s", dir);
        return;
    }
    for (const auto & path : candidates) {
        ggml_backend_reg_t reg = ggml_backend_load(path.c_str());
        if (reg != nullptr) {
            g_gpu_backend_loaded = true;
            const char * reg_name = ggml_backend_reg_name(reg);
            LOGi("Backend Vulkan cargado: %s (%s)", path.c_str(), reg_name ? reg_name : "?");
        } else {
            const char * err = dlerror();
            LOGw("Backend Vulkan NO cargado: %s (%s)", path.c_str(), err ? err : "sin detalle");
        }
    }
}

// ---------------------------------------------------------------------------
// JNI entry points
// ---------------------------------------------------------------------------

extern "C" JNIEXPORT void JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_init(JNIEnv * env, jobject /*thiz*/,
                                                 jstring jnative_lib_dir) {
    static std::once_flag once;
    std::call_once(once, [&]() {
        llama_log_set(otter_log_callback, nullptr);

        const char * dir = nullptr;
        if (jnative_lib_dir != nullptr) {
            dir = env->GetStringUTFChars(jnative_lib_dir, nullptr);
        }
        LOGi("ggml_backend_load_all_from_path(%s)", (dir != nullptr && dir[0] != '\0') ? dir : "nullptr");
        ggml_backend_load_all_from_path((dir != nullptr && dir[0] != '\0') ? dir : nullptr);
        // Vulkan no cumple el patron "libggml-vulkan-<variante>.so": carga explícita.
        load_gpu_backend_from_dir(dir);
        if (dir != nullptr) {
            env->ReleaseStringUTFChars(jnative_lib_dir, dir);
        }

        llama_backend_init();

        {
            std::lock_guard<std::mutex> lock(g_backend_mutex);
            g_backend_info = std::string(g_gpu_backend_loaded ? "Vulkan OK" : "Vulkan no disponible") +
                             " | " + describe_devices();
        }
        LOGi("llama backend initialized (gpu offload: %d) -> %s",
             (int) llama_supports_gpu_offload(), g_backend_info.c_str());
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_backendInfoNative(JNIEnv * env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_backend_mutex);
    return new_jstring(env, g_backend_info);
}

extern "C" JNIEXPORT jobject JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_startEngineNative(JNIEnv * env, jobject /*thiz*/,
                                                         jobject jparams, jobject jcallback) {
    const std::string model_ref  = map_get_string(env, jparams, "model", "");
    const std::string model_path = uri_to_path(model_ref);
    if (model_path.empty()) {
        throw_java(env, "java/lang/IllegalArgumentException", "Missing required parameter: model");
        return nullptr;
    }

    const int  n_ctx       = map_get_int(env, jparams, "n_ctx", 512);
    const int  n_batch     = map_get_int(env, jparams, "n_batch", 512);
    const int  n_threads   = map_get_int(env, jparams, "n_threads", default_thread_count());
    const int  n_gpu_layers = map_get_int(env, jparams, "n_gpu_layers", 0);
    const bool use_mmap    = map_get_bool(env, jparams, "use_mmap", true);
    const bool use_mlock   = map_get_bool(env, jparams, "use_mlock", false);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = n_gpu_layers;
    if (use_mmap && use_mlock)      mparams.load_mode = LLAMA_LOAD_MODE_MMAP_MLOCK;
    else if (use_mmap)             mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    else if (use_mlock)            mparams.load_mode = LLAMA_LOAD_MODE_MLOCK;
    else                           mparams.load_mode = LLAMA_LOAD_MODE_NONE;

    LOGi("Loading model %s (n_ctx=%d n_batch=%d n_threads=%d n_gpu_layers=%d mmap=%d mlock=%d)",
         model_path.c_str(), n_ctx, n_batch, n_threads, n_gpu_layers, (int) use_mmap, (int) use_mlock);

    const auto t_load_start = std::chrono::steady_clock::now();
    llama_model * model = llama_model_load_from_file(model_path.c_str(), mparams);
    const auto t_model_loaded = std::chrono::steady_clock::now();
    if (model == nullptr) {
        throw_java(env, "java/lang/IllegalStateException", "Failed to load model");
        return nullptr;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx           = (uint32_t) std::max(0, n_ctx);
    cparams.n_batch         = (uint32_t) std::max(1, n_batch);
    cparams.n_ubatch        = (uint32_t) std::max(1, n_batch);
    cparams.n_threads       = n_threads;
    cparams.n_threads_batch = n_threads;

    enum ggml_type type_k;
    if (parse_ggml_type(env, jparams, "cache_type_k", type_k)) cparams.type_k = type_k;
    enum ggml_type type_v;
    if (parse_ggml_type(env, jparams, "cache_type_v", type_v)) cparams.type_v = type_v;
    enum llama_flash_attn_type flash_attn;
    if (parse_flash_attn(env, jparams, flash_attn)) cparams.flash_attn_type = flash_attn;

    llama_context * ctx = llama_init_from_model(model, cparams);
    const auto t_ctx_ready = std::chrono::steady_clock::now();
    if (ctx == nullptr) {
        llama_model_free(model);
        throw_java(env, "java/lang/IllegalStateException", "Failed to initialize llama context");
        return nullptr;
    }

    auto wrapper = std::make_shared<llama_android_context>();
    wrapper->id    = next_context_id();
    wrapper->model = model;
    wrapper->ctx   = ctx;

    if (jcallback != nullptr) {
        wrapper->token_callback = env->NewGlobalRef(jcallback);
        jclass cb_class = env->GetObjectClass(jcallback);
        wrapper->token_callback_invoke = env->GetMethodID(cb_class, "invoke",
                                                          "(Ljava/lang/Object;)Ljava/lang/Object;");
        env->DeleteLocalRef(cb_class);
        if (wrapper->token_callback_invoke == nullptr) {
            env->ExceptionClear();
            env->DeleteGlobalRef(wrapper->token_callback);
            wrapper->token_callback = nullptr;
            LOGw("Token callback has no invoke(Object) method; streaming disabled");
        }
    }

    {
        std::lock_guard<std::mutex> lock(g_registry_mutex);
        g_contexts[wrapper->id] = wrapper;
    }

    const bool gpu = llama_supports_gpu_offload();
    char desc[256] = {0};
    llama_model_desc(model, desc, sizeof(desc));

    // Diagnóstico: dispositivos de cómputo registrados y tiempos reales de carga.
    std::string devices;
    const size_t device_count = ggml_backend_dev_count();
    for (size_t i = 0; i < device_count; i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (dev == nullptr) continue;
        if (!devices.empty()) devices += ", ";
        const char * dev_desc = ggml_backend_dev_description(dev);
        devices += (dev_desc != nullptr && dev_desc[0] != '\0')
            ? dev_desc
            : ggml_backend_dev_name(dev);
    }

    const auto ms_between = [](std::chrono::steady_clock::time_point a,
                               std::chrono::steady_clock::time_point b) {
        return (jint) std::chrono::duration_cast<std::chrono::milliseconds>(b - a).count();
    };
    LOGi("Devices (%zu): %s | model load %d ms | context %d ms | gpu_offload=%d",
         device_count, devices.c_str(),
         ms_between(t_load_start, t_model_loaded),
         ms_between(t_model_loaded, t_ctx_ready),
         (int) gpu);

    jobject result = make_hash_map(env);
    map_put_int(env, result, "contextId", wrapper->id);
    map_put_bool(env, result, "gpu", gpu);
    std::string backend_info_snapshot;
    {
        std::lock_guard<std::mutex> lock(g_backend_mutex);
        backend_info_snapshot = g_backend_info;
    }
    if (!gpu) {
        map_put_string(env, result, "reasonNoGPU", ("No GPU backend loaded (" + backend_info_snapshot + ")").c_str());
    }
    map_put_string(env, result, "devices", devices);
    map_put_string(env, result, "backendInfo", backend_info_snapshot.c_str());
    map_put_int(env, result, "deviceCount", (jint) device_count);
    map_put_int(env, result, "loadMs", ms_between(t_load_start, t_model_loaded));
    map_put_int(env, result, "ctxMs", ms_between(t_model_loaded, t_ctx_ready));
    map_put_string(env, result, "model", desc);
    return result;
}

extern "C" JNIEXPORT jobject JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_launchCompletionNative(JNIEnv * env, jobject /*thiz*/,
                                                              jint id, jobject jparams) {
    auto wrapper = find_context((int) id);
    if (wrapper == nullptr) {
        return make_error_map(env, "Context not found");
    }

    std::unique_lock<std::mutex> lock(wrapper->gen_mutex, std::try_to_lock);
    if (!lock.owns_lock()) {
        return make_error_map(env, "Context is busy");
    }
    // The mutex already guarantees exclusivity; the flag is informational only.
    wrapper->predicting.store(true);

    struct predicting_guard {
        llama_android_context * wrapper;
        ~predicting_guard() { wrapper->predicting.store(false); }
    } guard{wrapper.get()};

    wrapper->stop_flag.store(false);

    if (!map_has(env, jparams, "prompt")) {
        return make_error_map(env, "Missing required parameter: prompt");
    }

    const std::string prompt = map_get_string(env, jparams, "prompt", "");
    const llama_vocab * vocab = llama_model_get_vocab(wrapper->model);
    const int n_ctx   = (int) llama_n_ctx(wrapper->ctx);
    const int n_batch = std::max(1, (int) llama_n_batch(wrapper->ctx));
    if (n_ctx < 16) {
        return make_error_map(env, "Context is too small");
    }

    // --- tokenize (add_special = false: the app already built the ChatML prompt)
    std::vector<llama_token> prompt_tokens = tokenize_text(vocab, prompt, false, true);
    if (prompt_tokens.empty()) {
        const llama_token bos = llama_vocab_bos(vocab);
        if (bos != LLAMA_TOKEN_NULL) prompt_tokens.push_back(bos);
    }
    if (prompt_tokens.empty()) {
        return make_error_map(env, "Empty prompt");
    }

    const int max_prompt_tokens = std::max(1, n_ctx - 8);
    bool truncated = false;
    if ((int) prompt_tokens.size() > max_prompt_tokens) {
        const int drop = (int) prompt_tokens.size() - max_prompt_tokens;
        prompt_tokens.erase(prompt_tokens.begin(), prompt_tokens.begin() + drop);
        truncated = true;
        LOGw("Prompt too long: dropped %d leading tokens", drop);
    }
    const int n_prompt_tokens = (int) prompt_tokens.size();

    // --- decode the prompt in batches
    common_batch batch(wrapper->ctx);
    int n_processed = 0;
    while (n_processed < (int) prompt_tokens.size()) {
        if (wrapper->stop_flag.load()) break;
        if (wrapper->n_past >= n_ctx - 4) {
            shift_context(wrapper->ctx, wrapper->tokens, wrapper->n_past);
        }
        int chunk = std::min(n_batch, (int) prompt_tokens.size() - n_processed);
        const int room = n_ctx - 4 - wrapper->n_past;
        if (room <= 0) {
            if (wrapper->n_past == 0) {
                return make_error_map(env, "Prompt does not fit in the context");
            }
            shift_context(wrapper->ctx, wrapper->tokens, wrapper->n_past);
            continue;
        }
        chunk = std::min(chunk, room);

        batch.clear();
        for (int i = 0; i < chunk; i++) {
            const bool want_logits = (n_processed + i == (int) prompt_tokens.size() - 1);
            batch.add(prompt_tokens[n_processed + i], wrapper->n_past + i, 0, want_logits);
        }
        const int rc = llama_process(wrapper->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (rc != 0) {
            LOGw("llama_process(prompt) returned %d", rc);
            return make_error_map(env, "llama_decode failed while processing the prompt");
        }
        wrapper->n_past += chunk;
        wrapper->tokens.insert(wrapper->tokens.end(),
                               prompt_tokens.begin() + n_processed,
                               prompt_tokens.begin() + n_processed + chunk);
        n_processed += chunk;
    }

    // --- sampling parameters
    if (wrapper->stop_flag.load()) {
        jobject result = make_hash_map(env);
        map_put_string(env, result, "content", "");
        map_put_int(env, result, "tokens_predicted", 0);
        map_put_bool(env, result, "stopped_user", true);
        return result;
    }

    common_params_sampling sparams;
    const int seed = map_get_int(env, jparams, "seed", -1);
    sparams.seed          = seed < 0 ? LLAMA_DEFAULT_SEED : (uint32_t) seed;
    sparams.temp          = map_get_float(env, jparams, "temperature", 0.7f);
    sparams.top_k         = map_get_int(env, jparams, "top_k", 40);
    sparams.top_p         = map_get_float(env, jparams, "top_p", 0.95f);
    sparams.min_p         = map_get_float(env, jparams, "min_p", 0.05f);
    sparams.penalty_last_n = map_get_int(env, jparams, "penalty_last_n", 64);
    sparams.penalty_repeat = map_get_float(env, jparams, "penalty_repeat", 1.0f);
    sparams.penalty_freq   = map_get_float(env, jparams, "penalty_freq", 0.0f);
    sparams.penalty_present = map_get_float(env, jparams, "penalty_present", 0.0f);
    sparams.mirostat      = map_get_int(env, jparams, "mirostat", 0);
    sparams.mirostat_tau  = map_get_float(env, jparams, "mirostat_tau", 5.0f);
    sparams.mirostat_eta  = map_get_float(env, jparams, "mirostat_eta", 0.1f);
    sparams.ignore_eos    = map_get_bool(env, jparams, "ignore_eos", false);
    sparams.n_prev        = std::max(64, sparams.penalty_last_n);

    const int n_threads_completion = map_get_int(env, jparams, "n_threads", 0);
    if (n_threads_completion > 0) {
        llama_set_n_threads(wrapper->ctx, n_threads_completion, n_threads_completion);
    }

    const bool ignore_eos = sparams.ignore_eos;
    const int  n_predict  = map_get_int(env, jparams, "n_predict", -1);
    const int  max_new    = n_predict < 0 ? std::max(1, n_ctx - wrapper->n_past) : n_predict;

    const std::vector<std::string> stops = map_get_string_list(env, jparams, "stop");
    size_t max_stop_len = 0;
    for (const auto & s : stops) max_stop_len = std::max(max_stop_len, s.size());

    common_sampler * sampler = common_sampler_init(wrapper->model, sparams);
    if (sampler == nullptr) {
        return make_error_map(env, "Failed to initialize sampler");
    }
    struct sampler_guard {
        common_sampler * sampler;
        ~sampler_guard() { if (sampler != nullptr) common_sampler_free(sampler); }
    } sampler_owner{sampler};

    // --- generation loop
    int  n_generated  = 0;
    bool stopped_eos   = false;
    bool stopped_word  = false;
    bool stopped_limit = false;
    bool stopped_user  = false;
    std::string stopping_word;
    std::string full_text;   // complete UTF-8 text produced so far
    std::string cached_bytes; // pending partial UTF-8 sequence
    size_t emitted   = 0;
    size_t stop_pos  = std::string::npos;

    auto flush = [&](bool final) {
        size_t limit = full_text.size();
        if (!final) {
            size_t best = std::string::npos;
            for (const auto & s : stops) {
                if (s.empty()) continue;
                const size_t pos = full_text.find(s, emitted);
                if (pos != std::string::npos && (best == std::string::npos || pos < best)) {
                    best = pos;
                    stopping_word = s;
                }
            }
            if (best != std::string::npos) {
                stopped_word = true;
                stop_pos = best;
                limit = best;
            } else if (max_stop_len > 1) {
                const size_t hold = max_stop_len - 1;
                limit = full_text.size() > hold ? full_text.size() - hold : 0;
            }
        } else if (stopped_word && stop_pos != std::string::npos) {
            limit = stop_pos;
        }

        if (limit <= emitted) return;
        const size_t n = utf8_complete_len(full_text.data() + emitted, limit - emitted);
        if (n == 0) return;
        emit_token(env, wrapper.get(), full_text.substr(emitted, n));
        emitted += n;
    };

    for (int i = 0; i < max_new; i++) {
        if (wrapper->stop_flag.load()) {
            stopped_user = true;
            break;
        }
        if (wrapper->n_past >= n_ctx - 4) {
            shift_context(wrapper->ctx, wrapper->tokens, wrapper->n_past);
        }

        const llama_token token = common_sampler_sample(sampler, wrapper->ctx, -1);
        if (token < 0) break;
        common_sampler_accept(sampler, token, true);

        if (!ignore_eos && llama_vocab_is_eog(vocab, token)) {
            stopped_eos = true;
            break;
        }

        cached_bytes += common_token_to_piece(wrapper->ctx, token, true);
        if (is_valid_utf8(cached_bytes)) {
            full_text += cached_bytes;
            cached_bytes.clear();
        }

        flush(false);
        if (stopped_word) break;

        batch.clear();
        batch.add(token, wrapper->n_past, 0, true);
        const int rc = llama_process(wrapper->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (rc != 0) {
            LOGw("llama_process(token) returned %d", rc);
            break;
        }
        wrapper->n_past += 1;
        wrapper->tokens.push_back(token);
        n_generated += 1;
    }

    if (!stopped_eos && !stopped_word && !stopped_user && n_generated >= max_new) {
        stopped_limit = true;
    }

    full_text += cached_bytes;
    cached_bytes.clear();
    flush(true);

    const std::string content =
        (stopped_word && stop_pos != std::string::npos)
            ? full_text.substr(0, std::min(stop_pos, full_text.size()))
            : full_text;

    jobject result = make_hash_map(env);
    map_put_string(env, result, "content", content);
    map_put_int(env, result, "tokens_predicted", n_generated);
    map_put_int(env, result, "tokens_evaluated", n_prompt_tokens);
    map_put_bool(env, result, "stopped_eos", stopped_eos);
    map_put_bool(env, result, "stopped_word", stopped_word);
    map_put_string(env, result, "stopping_word", stopping_word);
    map_put_bool(env, result, "stopped_limit", stopped_limit);
    map_put_bool(env, result, "stopped_user", stopped_user);
    map_put_bool(env, result, "truncated", truncated);
    map_put_int(env, result, "n_past", wrapper->n_past);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_stopCompletionNative(JNIEnv * /*env*/, jobject /*thiz*/,
                                                            jint id) {
    auto wrapper = find_context((int) id);
    if (wrapper != nullptr) {
        wrapper->stop_flag.store(true);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_saveSessionNative(JNIEnv * env, jobject /*thiz*/,
                                                         jint id, jstring jpath, jint size) {
    auto wrapper = find_context((int) id);
    if (wrapper == nullptr) return 0;

    std::lock_guard<std::mutex> lock(wrapper->gen_mutex);
    if (wrapper->n_past <= 0 || wrapper->tokens.empty()) return 0;

    size_t n_tokens = wrapper->tokens.size();
    if (size > 0) {
        n_tokens = std::min(n_tokens, (size_t) size);
    }

    const char * path = env->GetStringUTFChars(jpath, nullptr);
    if (path == nullptr) return 0;
    const size_t written = llama_state_seq_save_file(wrapper->ctx, path, 0,
                                                     wrapper->tokens.data(), n_tokens);
    env->ReleaseStringUTFChars(jpath, path);

    LOGi("saveSession: %zu bytes for %zu tokens", written, n_tokens);
    return written > 0 ? 1 : 0;
}

extern "C" JNIEXPORT jobject JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_loadSessionNative(JNIEnv * env, jobject /*thiz*/,
                                                         jint id, jstring jpath) {
    auto wrapper = find_context((int) id);
    if (wrapper == nullptr) return make_error_map(env, "Context not found");

    std::lock_guard<std::mutex> lock(wrapper->gen_mutex);

    const char * path = env->GetStringUTFChars(jpath, nullptr);
    if (path == nullptr) return make_error_map(env, "Invalid session path");

    size_t n_tokens = 0;
    llama_state_seq_load_file(wrapper->ctx, path, 0, nullptr, 0, &n_tokens);
    if (n_tokens == 0) {
        env->ReleaseStringUTFChars(jpath, path);
        return make_error_map(env, "Session file is empty or invalid");
    }

    std::vector<llama_token> tokens(n_tokens);
    size_t loaded = 0;
    const size_t rc = llama_state_seq_load_file(wrapper->ctx, path, 0,
                                                tokens.data(), tokens.size(), &loaded);
    env->ReleaseStringUTFChars(jpath, path);
    if (rc == 0 || loaded == 0) {
        return make_error_map(env, "Failed to load session state");
    }

    tokens.resize(loaded);
    wrapper->tokens = std::move(tokens);
    wrapper->n_past = (int) loaded;

    LOGi("loadSession: restored %d tokens", wrapper->n_past);
    jobject result = make_hash_map(env);
    map_put_int(env, result, "n_past", wrapper->n_past);
    map_put_int(env, result, "tokens", wrapper->n_past);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_releaseContextNative(JNIEnv * env, jobject /*thiz*/,
                                                            jint id) {
    std::shared_ptr<llama_android_context> wrapper;
    {
        std::lock_guard<std::mutex> lock(g_registry_mutex);
        auto it = g_contexts.find((int) id);
        if (it == g_contexts.end()) return;
        wrapper = it->second;
        g_contexts.erase(it);
    }

    wrapper->stop_flag.store(true);
    std::lock_guard<std::mutex> lock(wrapper->gen_mutex);

    if (wrapper->token_callback != nullptr) {
        env->DeleteGlobalRef(wrapper->token_callback);
        wrapper->token_callback = nullptr;
    }
    if (wrapper->ctx != nullptr) {
        llama_free(wrapper->ctx);
        wrapper->ctx = nullptr;
    }
    if (wrapper->model != nullptr) {
        llama_model_free(wrapper->model);
        wrapper->model = nullptr;
    }
    LOGi("Released context %d", (int) id);
}

// ---------------------------------------------------------------------------
// Page cache control: decide how much of the model file stays in RAM
// ---------------------------------------------------------------------------

extern "C" JNIEXPORT jboolean JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_dropModelPageCacheNative(JNIEnv * /*env*/, jobject /*thiz*/,
                                                                jint fd, jlong length) {
    if (fd < 0) return JNI_FALSE;
    // POSIX_FADV_DONTNEED: el kernel puede descartar las páginas limpias del archivo.
    // El mapeo mmap sigue válido; se releerán desde el almacenamiento al usarse.
    const int rc = posix_fadvise((int) fd, 0, (off_t) length, POSIX_FADV_DONTNEED);
    LOGi("dropModelPageCache: fd=%d length=%lld rc=%d", (int) fd, (long long) length, rc);
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_nehuatl_llamacpp_LlamaAndroid_prefetchModelNative(JNIEnv * /*env*/, jobject /*thiz*/,
                                                           jint fd, jlong length) {
    if (fd < 0) return JNI_FALSE;
    // WILLNEED: pide al kernel que traiga el archivo a la caché de páginas por adelantado.
    const int rc = posix_fadvise((int) fd, 0, (off_t) length, POSIX_FADV_WILLNEED);
    LOGi("prefetchModel: fd=%d length=%lld rc=%d", (int) fd, (long long) length, rc);
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}
