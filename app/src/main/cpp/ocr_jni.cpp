// 文字辨識（PP-OCR）用的 ONNX 推論橋接層：把 Kotlin 給的一塊浮點數丟進模型，拿回結果。
//
// 用的是 APK 裡的同一份 libonnxruntime.so（sherpa-onnx 也用它），不另外打包一份。
// 不直接連結：執行時用 dlopen／dlsym 拿 OrtGetApiBase，函式庫換版本（1.28 ↔ 1.29）也能載入。
// 只用 ONNX Runtime C API 裡很早就有的函式（API 版本 ORT_API_NEEDED 以前），
// 之後升級 sherpa-onnx、換了比較新的 ONNX Runtime 也不用改這裡。
//
// 影像的前處理、後處理都在 Kotlin（engine/ocr/paddle），這裡不碰影像。

#include <dlfcn.h>
#include <jni.h>

#include <cstdint>
#include <cstring>
#include <exception>
#include <mutex>
#include <string>
#include <vector>

#include "ort_shared.h"

namespace {

// libonnxruntime.so 的 OrtGetApiBase（找不到回傳 null）
const OrtApiBase* apiBase() {
    using Fn = const OrtApiBase* (*)();
    static Fn fn = [] {
        void* h = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_GLOBAL);
        return h != nullptr ? reinterpret_cast<Fn>(dlsym(h, "OrtGetApiBase")) : nullptr;
    }();
    return fn != nullptr ? fn() : nullptr;
}

// 用到的函式最晚是 AddSessionConfigEntry（API 7）；要求 12，比手上任何一版都舊
constexpr uint32_t ORT_API_NEEDED = 12;

const OrtApi* g_api = nullptr;
OrtEnv* g_env = nullptr;
std::once_flag g_once;
std::string g_init_error;

struct Session {
    OrtSession* session = nullptr;
    OrtMemoryInfo* memory = nullptr;
    std::string input;
    std::string output;
};

void throwJava(JNIEnv* env, const std::string& message) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls != nullptr) env->ThrowNew(cls, message.c_str());
}

// 有錯就丟 Java 例外並回傳 false
bool ok(JNIEnv* env, OrtStatus* status, const char* what) {
    if (status == nullptr) return true;
    std::string message = std::string(what) + ": " + g_api->GetErrorMessage(status);
    g_api->ReleaseStatus(status);
    throwJava(env, message);
    return false;
}

void initApi() {
    std::call_once(g_once, [] {
        const OrtApiBase* base = apiBase();
        if (base == nullptr) {
            g_init_error = "找不到 libonnxruntime.so 的 OrtGetApiBase";
            return;
        }
        const OrtApi* api = base->GetApi(ORT_API_NEEDED);
        if (api == nullptr) {
            g_init_error = std::string("ONNX Runtime is too old: ") + base->GetVersionString();
            return;
        }
        // 同一個行程裡 OrtEnv 是共用、計數的；sherpa-onnx 已經建過的話這裡拿到的是同一個
        OrtStatus* status = api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "jp-translator-ocr", &g_env);
        if (status != nullptr) {
            g_init_error = std::string("CreateEnv: ") + api->GetErrorMessage(status);
            api->ReleaseStatus(status);
            return;
        }
        g_api = api;
    });
}

bool ensureApi(JNIEnv* env) {
    initApi();
    if (g_api == nullptr) {
        throwJava(env, g_init_error.empty() ? "ONNX Runtime is not available" : g_init_error);
        return false;
    }
    return true;
}

void destroy(Session* s) {
    if (s == nullptr) return;
    if (s->session != nullptr) g_api->ReleaseSession(s->session);
    if (s->memory != nullptr) g_api->ReleaseMemoryInfo(s->memory);
    delete s;
}

// 模型第一個輸入或輸出的名字
bool firstName(JNIEnv* env, OrtSession* session, bool input, std::string* out) {
    OrtAllocator* allocator = nullptr;
    if (!ok(env, g_api->GetAllocatorWithDefaultOptions(&allocator), "GetAllocatorWithDefaultOptions")) return false;
    char* name = nullptr;
    OrtStatus* status = input ? g_api->SessionGetInputName(session, 0, allocator, &name)
                              : g_api->SessionGetOutputName(session, 0, allocator, &name);
    if (!ok(env, status, input ? "SessionGetInputName" : "SessionGetOutputName")) return false;
    *out = name;
    // 名字是用這個 allocator 配的，要用它釋放
    allocator->Free(allocator, name);
    return true;
}

}  // namespace

const OrtApi* sharedOrtApi(std::string* error) {
    initApi();
    if (g_api == nullptr && error != nullptr) *error = g_init_error.empty() ? "ONNX Runtime is not available" : g_init_error;
    return g_api;
}

OrtEnv* sharedOrtEnv() { return g_env; }

extern "C" {

JNIEXPORT jstring JNICALL
Java_tw_jptranslator_engine_ocr_OrtNative_nativeVersion(JNIEnv* env, jobject) {
    const OrtApiBase* base = apiBase();
    return env->NewStringUTF(base != nullptr ? base->GetVersionString() : "");
}

// 載入模型。失敗丟 IllegalStateException。
static jlong createImpl(JNIEnv* env, jstring jpath, jint threads) {
    if (!ensureApi(env)) return 0;
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (path == nullptr) return 0;
    std::string modelPath(path);
    env->ReleaseStringUTFChars(jpath, path);

    OrtSessionOptions* options = nullptr;
    if (!ok(env, g_api->CreateSessionOptions(&options), "CreateSessionOptions")) return 0;
    Session* s = new Session();
    bool good =
        ok(env, g_api->SetIntraOpNumThreads(options, threads < 1 ? 1 : threads), "SetIntraOpNumThreads") &&
        ok(env, g_api->SetInterOpNumThreads(options, 1), "SetInterOpNumThreads") &&
        ok(env, g_api->SetSessionGraphOptimizationLevel(options, ORT_ENABLE_ALL), "SetSessionGraphOptimizationLevel") &&
        // 兩次推論之間不要讓執行緒空轉等工作：會白白佔住 CPU，拖慢同時在跑的翻譯模型
        ok(env, g_api->AddSessionConfigEntry(options, "session.intra_op.allow_spinning", "0"), "AddSessionConfigEntry") &&
        ok(env, g_api->CreateSession(g_env, modelPath.c_str(), options, &s->session), "CreateSession") &&
        ok(env, g_api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &s->memory), "CreateCpuMemoryInfo") &&
        firstName(env, s->session, true, &s->input) &&
        firstName(env, s->session, false, &s->output);
    g_api->ReleaseSessionOptions(options);
    if (!good) {
        destroy(s);
        return 0;
    }
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_ocr_OrtNative_nativeClose(JNIEnv*, jobject, jlong handle) {
    if (g_api == nullptr) return;
    destroy(reinterpret_cast<Session*>(handle));
}

// 執行一次推論。input 是 shape 形狀的 float32；結果的形狀寫進 outShape（[0] 是維度數，後面是各維的大小）。
// argmax = false：回傳整個輸出。
// argmax = true ：對最後一維取最大值，回傳「位置、機率」兩兩一組（文字辨識的輸出有一萬多類，
//                 整個搬回 Java 太大也太慢）；這時 outShape 是去掉最後一維之後的形狀。
static jfloatArray runImpl(JNIEnv* env, jlong handle, jfloatArray jinput, jlongArray jshape, jlongArray joutShape,
                           jboolean argmax) {
    if (!ensureApi(env)) return nullptr;
    Session* s = reinterpret_cast<Session*>(handle);
    if (s == nullptr || s->session == nullptr) {
        throwJava(env, "session is closed");
        return nullptr;
    }
    const jsize rank = env->GetArrayLength(jshape);
    const jsize outCapacity = env->GetArrayLength(joutShape);
    if (rank < 1 || rank > 8 || outCapacity < 2) {
        throwJava(env, "bad shape");
        return nullptr;
    }
    std::vector<int64_t> shape(rank);
    {
        std::vector<jlong> tmp(rank);
        env->GetLongArrayRegion(jshape, 0, rank, tmp.data());
        for (jsize i = 0; i < rank; i++) shape[i] = tmp[i];
    }
    int64_t count = 1;
    for (int64_t d : shape) {
        if (d <= 0 || count > INT32_MAX / d) {
            throwJava(env, "bad shape");
            return nullptr;
        }
        count *= d;
    }
    if (env->GetArrayLength(jinput) != count) {
        throwJava(env, "input size does not match shape");
        return nullptr;
    }
    std::vector<float> input(static_cast<size_t>(count));
    env->GetFloatArrayRegion(jinput, 0, static_cast<jsize>(count), input.data());

    OrtValue* in = nullptr;
    if (!ok(env,
            g_api->CreateTensorWithDataAsOrtValue(s->memory, input.data(), input.size() * sizeof(float), shape.data(),
                                                  shape.size(), ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in),
            "CreateTensorWithDataAsOrtValue")) {
        return nullptr;
    }
    const char* inputNames[] = {s->input.c_str()};
    const char* outputNames[] = {s->output.c_str()};
    OrtValue* out = nullptr;
    const bool ran = ok(env,
                        g_api->Run(s->session, nullptr, inputNames, (const OrtValue* const*)&in, 1, outputNames, 1, &out),
                        "Run");
    g_api->ReleaseValue(in);
    if (!ran) return nullptr;

    jfloatArray result = nullptr;
    OrtTensorTypeAndShapeInfo* info = nullptr;
    do {
        if (!ok(env, g_api->GetTensorTypeAndShape(out, &info), "GetTensorTypeAndShape")) break;
        ONNXTensorElementDataType type = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
        if (!ok(env, g_api->GetTensorElementType(info, &type), "GetTensorElementType")) break;
        if (type != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
            throwJava(env, "output is not float32");
            break;
        }
        size_t outRank = 0;
        if (!ok(env, g_api->GetDimensionsCount(info, &outRank), "GetDimensionsCount")) break;
        if (outRank < 1 || outRank > 8) {
            throwJava(env, "unexpected output rank");
            break;
        }
        std::vector<int64_t> dims(outRank);
        if (!ok(env, g_api->GetDimensions(info, dims.data(), outRank), "GetDimensions")) break;
        size_t total = 0;
        if (!ok(env, g_api->GetTensorShapeElementCount(info, &total), "GetTensorShapeElementCount")) break;
        float* data = nullptr;
        if (!ok(env, g_api->GetTensorMutableData(out, reinterpret_cast<void**>(&data)), "GetTensorMutableData")) break;

        const size_t shownRank = argmax ? outRank - 1 : outRank;
        if (static_cast<size_t>(outCapacity) < shownRank + 1) {
            throwJava(env, "outShape is too small");
            break;
        }
        std::vector<jlong> shown(outCapacity, 0);
        shown[0] = static_cast<jlong>(shownRank);
        for (size_t i = 0; i < shownRank; i++) shown[i + 1] = dims[i];
        env->SetLongArrayRegion(joutShape, 0, outCapacity, shown.data());

        if (!argmax) {
            if (total > static_cast<size_t>(INT32_MAX)) {
                throwJava(env, "output is too large");
                break;
            }
            result = env->NewFloatArray(static_cast<jsize>(total));
            if (result == nullptr) break;  // 記憶體不足：Java 那邊已經有 OutOfMemoryError
            env->SetFloatArrayRegion(result, 0, static_cast<jsize>(total), data);
        } else {
            const int64_t classes = dims[outRank - 1];
            if (classes <= 0) {
                throwJava(env, "unexpected output shape");
                break;
            }
            const size_t rows = total / static_cast<size_t>(classes);
            std::vector<float> pairs(rows * 2);
            for (size_t r = 0; r < rows; r++) {
                const float* row = data + r * classes;
                int64_t best = 0;
                float bestValue = row[0];
                for (int64_t c = 1; c < classes; c++) {
                    if (row[c] > bestValue) {
                        bestValue = row[c];
                        best = c;
                    }
                }
                pairs[r * 2] = static_cast<float>(best);
                pairs[r * 2 + 1] = bestValue;
            }
            result = env->NewFloatArray(static_cast<jsize>(pairs.size()));
            if (result == nullptr) break;
            env->SetFloatArrayRegion(result, 0, static_cast<jsize>(pairs.size()), pairs.data());
        }
    } while (false);
    if (info != nullptr) g_api->ReleaseTensorTypeAndShapeInfo(info);
    g_api->ReleaseValue(out);
    return result;
}

// ── JNI 進入點：C++ 例外（例如配置不到記憶體）不能穿過 JNI，不然整個 App 會被關掉；這裡攔下來改丟 Java 例外 ──

JNIEXPORT jlong JNICALL
Java_tw_jptranslator_engine_ocr_OrtNative_nativeCreate(JNIEnv* env, jobject, jstring jpath, jint threads) {
    try {
        return createImpl(env, jpath, threads);
    } catch (const std::exception& e) {
        throwJava(env, std::string("native error: ") + e.what());
    } catch (...) {
        throwJava(env, "native error");
    }
    return 0;
}

JNIEXPORT jfloatArray JNICALL
Java_tw_jptranslator_engine_ocr_OrtNative_nativeRun(JNIEnv* env, jobject, jlong handle, jfloatArray jinput,
                                                    jlongArray jshape, jlongArray joutShape, jboolean argmax) {
    try {
        return runImpl(env, handle, jinput, jshape, joutShape, argmax);
    } catch (const std::exception& e) {
        throwJava(env, std::string("native error: ") + e.what());
    } catch (...) {
        throwJava(env, "native error");
    }
    return nullptr;
}

}  // extern "C"
