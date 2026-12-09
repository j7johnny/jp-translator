// llama.cpp ↔ Kotlin 的 JNI 橋接層。
//
// 一個 handle 代表一個已載入的模型（model + context + chat template）。
// 翻譯是一次一句、彼此獨立的短請求，所以每次 generate() 都送完整提示；
// 如果和上一次的提示有相同前綴（例如同樣的系統提示），會重用 KV cache，只算新的部分。

#include <jni.h>
#include <android/log.h>
#include <fcntl.h>
#include <unistd.h>

#include <atomic>
#include <cstdio>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include "chat.h"
#include "common.h"
#include "ggml.h"
#include "llama.h"
#include "sampling.h"

#define TAG "LlamaJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr int kBatchSize = 512;

// generate() 的錯誤碼（負數）
constexpr jint kErrBadHandle = -1;
constexpr jint kErrPromptTooLong = -2;
constexpr jint kErrDecode = -3;
constexpr jint kErrCancelled = -4;
constexpr jint kErrCallback = -5;

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    common_chat_templates_ptr templates;
    std::vector<llama_token> cached;  // 目前在 KV cache（序列 0）裡的 token
    int n_ctx = 0;
    std::atomic<bool> cancel{false};

    ~Session() {
        templates.reset();
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
    }
};

// llama.cpp / ggml 中止（GGML_ASSERT 失敗等）時，先把原因寫進檔案再結束，
// 讓 App 下次啟動時可以顯示給使用者（Android 上 stderr 看不到）。
char g_abort_path[1024] = {0};

void on_ggml_abort(const char * message) {
    __android_log_write(ANDROID_LOG_FATAL, "llama.cpp", message ? message : "(null)");
    if (g_abort_path[0] == '\0' || !message) return;
    int fd = open(g_abort_path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) return;
    const size_t n = strlen(message);
    ssize_t ignored = write(fd, message, n);
    (void) ignored;
    close(fd);
}

void android_log(ggml_log_level level, const char * text, void * /*user*/) {
    int prio = ANDROID_LOG_DEBUG;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case GGML_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
        default: break;
    }
    __android_log_write(prio, "llama.cpp", text);
}

std::string to_string(JNIEnv * env, jstring s) {
    if (!s) return {};
    const char * chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

// Kotlin 傳來的文字一律是標準 UTF-8 的 byte[]（jstring 是 "modified UTF-8"，emoji 會變成代理對）
std::string from_bytes(JNIEnv * env, jbyteArray arr) {
    if (!arr) return {};
    const jsize n = env->GetArrayLength(arr);
    std::string out((size_t) n, '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

// Java 的 NewStringUTF 只吃 "modified UTF-8"，遇到 emoji 等 4 位元組字元會出錯，
// 所以字串一律用 byte[] 傳回 Kotlin，再用標準 UTF-8 解碼。
jbyteArray to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray arr = env->NewByteArray((jsize) s.size());
    if (arr && !s.empty()) {
        env->SetByteArrayRegion(arr, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    }
    return arr;
}

Session * from_handle(jlong handle) {
    return reinterpret_cast<Session *>(handle);
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeInit(JNIEnv * env, jobject /*thiz*/, jstring jlib_dir,
                                                       jstring jabort_file) {
    const std::string abort_file = to_string(env, jabort_file);
    snprintf(g_abort_path, sizeof(g_abort_path), "%s", abort_file.c_str());
    ggml_set_abort_callback(on_ggml_abort);
    llama_log_set(android_log, nullptr);
    const std::string lib_dir = to_string(env, jlib_dir);
    LOGI("載入 ggml 後端：%s", lib_dir.c_str());
    ggml_backend_load_all_from_path(lib_dir.c_str());
    llama_backend_init();
}

JNIEXPORT jbyteArray JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeSystemInfo(JNIEnv * env, jobject /*thiz*/) {
    return to_bytes(env, llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeLoad(JNIEnv * env, jobject /*thiz*/, jstring jpath,
                                                        jint n_ctx, jint n_threads) {
    const std::string path = to_string(env, jpath);
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;  // ROG Phone 9 上 CPU（Oryon）跑 1–4B 量化模型已經夠快

    llama_model * model = llama_model_load_from_file(path.c_str(), mparams);
    if (!model) {
        LOGE("無法載入模型：%s", path.c_str());
        return 0;
    }

    const int trained = llama_model_n_ctx_train(model);
    int ctx_size = n_ctx > 0 ? n_ctx : 4096;
    if (trained > 0 && ctx_size > trained) ctx_size = trained;

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = (uint32_t) ctx_size;
    cparams.n_batch = kBatchSize;
    cparams.n_ubatch = kBatchSize;
    cparams.n_threads = n_threads;
    cparams.n_threads_batch = n_threads;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        LOGE("無法建立 context（n_ctx=%d）", ctx_size);
        llama_model_free(model);
        return 0;
    }

    auto * s = new Session();
    s->model = model;
    s->ctx = ctx;
    s->n_ctx = ctx_size;
    try {
        s->templates = common_chat_templates_init(model, "");
    } catch (const std::exception & e) {
        LOGW("讀取 chat template 失敗：%s", e.what());
    }
    LOGI("模型已載入：%s（n_ctx=%d, threads=%d）", path.c_str(), ctx_size, n_threads);
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeFree(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    delete from_handle(handle);
}

JNIEXPORT jbyteArray JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeModelInfo(JNIEnv * env, jobject /*thiz*/, jlong handle) {
    Session * s = from_handle(handle);
    if (!s) return nullptr;
    char desc[256] = {0};
    llama_model_desc(s->model, desc, sizeof(desc));
    std::string info = std::string(desc) +
                       " | " + std::to_string(llama_model_size(s->model) / (1024 * 1024)) + " MiB" +
                       " | " + std::to_string(llama_model_n_params(s->model) / 1000000) + "M params" +
                       " | ctx " + std::to_string(s->n_ctx);
    return to_bytes(env, info);
}

JNIEXPORT jboolean JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeHasChatTemplate(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    Session * s = from_handle(handle);
    return (s && s->templates && common_chat_templates_was_explicit(s->templates.get())) ? JNI_TRUE : JNI_FALSE;
}

// 用模型內建的 chat template（Jinja）把 system / user 訊息組成提示。失敗時回傳 null。
JNIEXPORT jbyteArray JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeApplyTemplate(JNIEnv * env, jobject /*thiz*/, jlong handle,
                                                                 jbyteArray jsystem, jbyteArray juser,
                                                                 jboolean enable_thinking) {
    Session * s = from_handle(handle);
    if (!s || !s->templates) return nullptr;

    common_chat_templates_inputs inputs;
    const std::string system = from_bytes(env, jsystem);
    if (!system.empty()) {
        common_chat_msg msg;
        msg.role = "system";
        msg.content = system;
        inputs.messages.push_back(msg);
    }
    common_chat_msg user;
    user.role = "user";
    user.content = from_bytes(env, juser);
    inputs.messages.push_back(user);
    inputs.add_generation_prompt = true;
    inputs.enable_thinking = enable_thinking == JNI_TRUE;
    inputs.chat_template_kwargs["enable_thinking"] = enable_thinking == JNI_TRUE ? "true" : "false";

    for (bool jinja : {true, false}) {
        inputs.use_jinja = jinja;
        try {
            common_chat_params params = common_chat_templates_apply(s->templates.get(), inputs);
            return to_bytes(env, params.prompt.str());
        } catch (const std::exception & e) {
            LOGW("套用 chat template 失敗（jinja=%d）：%s", (int) jinja, e.what());
        }
    }
    return nullptr;
}

JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeCancel(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    Session * s = from_handle(handle);
    if (s) s->cancel.store(true);
}

// 產生文字。每產生一段就呼叫 callback.onToken(byte[])；回傳 false 代表停止。
// 回傳值：產生的 token 數（>= 0），或負數錯誤碼。
JNIEXPORT jint JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeGenerate(JNIEnv * env, jobject /*thiz*/, jlong handle,
                                                            jbyteArray jprompt, jint max_tokens,
                                                            jfloat temp, jint top_k, jfloat top_p,
                                                            jfloat min_p, jfloat repeat_penalty,
                                                            jobject callback) {
    Session * s = from_handle(handle);
    if (!s) return kErrBadHandle;
    s->cancel.store(false);

    jclass cb_class = env->GetObjectClass(callback);
    jmethodID on_token = env->GetMethodID(cb_class, "onToken", "([B)Z");
    if (!on_token) return kErrCallback;

    const llama_vocab * vocab = llama_model_get_vocab(s->model);
    const std::string prompt = from_bytes(env, jprompt);
    std::vector<llama_token> tokens = common_tokenize(s->ctx, prompt, /*add_special*/ true, /*parse_special*/ true);

    // 模板本身已經含有 BOS 時，tokenize 又會再加一個；去掉重複的
    const llama_token bos = llama_vocab_bos(vocab);
    if (tokens.size() >= 2 && tokens[0] == bos && tokens[1] == bos) {
        tokens.erase(tokens.begin());
    }
    if (tokens.empty()) return kErrDecode;

    const int budget = std::max(16, (int) max_tokens);
    if ((int) tokens.size() + budget > s->n_ctx) {
        LOGW("提示太長：%zu tokens（n_ctx=%d）", tokens.size(), s->n_ctx);
        return kErrPromptTooLong;
    }

    // 找出和 KV cache 相同的前綴，只計算後面的 token
    llama_memory_t mem = llama_get_memory(s->ctx);
    size_t n_past = 0;
    while (n_past < s->cached.size() && n_past < tokens.size() && s->cached[n_past] == tokens[n_past]) {
        n_past++;
    }
    if (n_past == tokens.size()) n_past--;  // 至少重算最後一個 token，才拿得到 logits
    if (!llama_memory_seq_rm(mem, 0, (llama_pos) n_past, -1)) {
        // 遞迴式架構（Mamba / DeltaNet 等）無法部分刪除，整個清掉重算
        llama_memory_clear(mem, true);
        n_past = 0;
    }
    s->cached.resize(n_past);

    common_batch batch(s->ctx);
    for (size_t i = n_past; i < tokens.size(); i += kBatchSize) {
        if (s->cancel.load()) {
            s->cached.clear();
            llama_memory_clear(mem, true);
            return kErrCancelled;
        }
        const size_t end = std::min(tokens.size(), i + kBatchSize);
        batch.clear();
        for (size_t j = i; j < end; j++) {
            batch.add(tokens[j], (llama_pos) j, 0, j == tokens.size() - 1);
        }
        if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            LOGE("提示解碼失敗");
            s->cached.clear();
            llama_memory_clear(mem, true);
            return kErrDecode;
        }
        s->cached.insert(s->cached.end(), tokens.begin() + (long) i, tokens.begin() + (long) end);
    }

    common_params_sampling sparams;
    sparams.temp = temp;
    sparams.top_k = top_k;
    sparams.top_p = top_p;
    sparams.min_p = min_p;
    sparams.penalty_repeat = repeat_penalty;
    sparams.penalty_last_n = 64;
    common_sampler * sampler = common_sampler_init(s->model, sparams);
    if (!sampler) return kErrDecode;

    int generated = 0;
    jint result = 0;
    // 一個 token 可能只是半個 UTF-8 字元；Kotlin 端會累積位元組後再解碼
    llama_pos pos = (llama_pos) tokens.size();

    while (generated < budget) {
        if (s->cancel.load()) { result = kErrCancelled; break; }
        if (pos >= s->n_ctx) break;

        const llama_token tok = common_sampler_sample(sampler, s->ctx, -1);
        common_sampler_accept(sampler, tok, true);
        if (llama_vocab_is_eog(vocab, tok)) break;
        // 其他控制 token（例如 PLaMo 的 <|plamo:tag|>）代表譯文已經結束；轉成文字會是空字串，所以直接停
        if (llama_vocab_get_attr(vocab, tok) & LLAMA_TOKEN_ATTR_CONTROL) break;

        const std::string piece = common_token_to_piece(s->ctx, tok, /*special*/ false);
        generated++;

        jbyteArray bytes = to_bytes(env, piece);
        const jboolean keep_going = env->CallBooleanMethod(callback, on_token, bytes);
        env->DeleteLocalRef(bytes);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            result = kErrCallback;
            break;
        }
        if (keep_going != JNI_TRUE) break;

        batch.clear();
        batch.add(tok, pos, 0, true);
        if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            LOGE("產生 token 時解碼失敗");
            result = kErrDecode;
            break;
        }
        s->cached.push_back(tok);
        pos++;
    }

    common_sampler_free(sampler);
    if (result < 0) {
        if (result != kErrCancelled) {
            s->cached.clear();
            llama_memory_clear(mem, true);
        }
        return result;
    }
    return generated;
}

}  // extern "C"
