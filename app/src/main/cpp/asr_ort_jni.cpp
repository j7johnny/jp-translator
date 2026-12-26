// sherpa-onnx 還不支援的語音辨識模型，直接用 ONNX Runtime 執行：
//   Haas-ja v1.5（FastConformer + TDT）、Cohere Transcribe 2.0 nano（FastConformer + Transformer 解碼器）。
//
// 這裡做的事：聲音 → 128 維 log-mel 特徵 → encoder → 一個一個解出 token。
// token 換成文字在 Kotlin（engine/asr/OrtAsr.kt）。
// 特徵的算法照 NeMo（兩個模型都是用它訓練的），和官方程式的輸出比對過（docs/抗噪與模型評估.md）。

#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

#include "ort_shared.h"

namespace {

constexpr int N_FFT = 512;
constexpr int WIN = 400;
constexpr int HOP = 160;
constexpr int BINS = N_FFT / 2 + 1;
constexpr int MELS = 128;
constexpr float PREEMPH = 0.97f;
constexpr float LOG_GUARD = 5.960464477539063e-08f;  // 2^-24
constexpr double STD_EPS = 1e-5;
constexpr double PI = 3.14159265358979323846;

const OrtApi* api() {
    std::string error;
    const OrtApi* a = sharedOrtApi(&error);
    if (a == nullptr) throw std::runtime_error(error);
    return a;
}

void check(OrtStatus* status, const char* what) {
    if (status == nullptr) return;
    std::string message = std::string(what) + ": " + api()->GetErrorMessage(status);
    api()->ReleaseStatus(status);
    throw std::runtime_error(message);
}

struct ValueDeleter {
    void operator()(OrtValue* v) const { api()->ReleaseValue(v); }
};
using Value = std::unique_ptr<OrtValue, ValueDeleter>;

// ── 特徵 ────────────────────────────────────────────────

struct MelTables {
    float window[N_FFT] = {};          // 400 點的 Hann 窗，放在 512 點的正中央
    int first[MELS] = {};              // 每一維的三角濾波器從第幾個頻率開始
    std::vector<float> weights[MELS];  // 各乘多少
    double cosines[N_FFT / 2];
    double sines[N_FFT / 2];

    MelTables() {
        for (int i = 0; i < WIN; i++) {
            window[(N_FFT - WIN) / 2 + i] = static_cast<float>(0.5 - 0.5 * std::cos(2 * PI * i / (WIN - 1)));
        }
        for (int i = 0; i < N_FFT / 2; i++) {
            cosines[i] = std::cos(2 * PI * i / N_FFT);
            sines[i] = std::sin(2 * PI * i / N_FFT);
        }
        // librosa 的 Slaney 刻度與面積正規化，0～8000 Hz
        const double logStep = std::log(6.4) / 27;
        auto toMel = [&](double hz) { return hz >= 1000 ? 15 + std::log(hz / 1000) / logStep : hz * 3 / 200; };
        auto toHz = [&](double mel) { return mel >= 15 ? 1000 * std::exp(logStep * (mel - 15)) : mel * 200 / 3; };
        const double top = toMel(8000);
        for (int m = 0; m < MELS; m++) {
            const double left = toHz(top * m / (MELS + 1));
            const double center = toHz(top * (m + 1) / (MELS + 1));
            const double right = toHz(top * (m + 2) / (MELS + 1));
            first[m] = -1;
            for (int k = 0; k < BINS; k++) {
                const double hz = k * 16000.0 / N_FFT;
                const double w = std::min((hz - left) / (center - left), (right - hz) / (right - center));
                if (w <= 0) continue;
                if (first[m] < 0) first[m] = k;
                weights[m].push_back(static_cast<float>(w * 2 / (right - left)));
            }
            if (first[m] < 0) first[m] = 0;
        }
    }
};

const MelTables& tables() {
    static const MelTables t;
    return t;
}

// 512 點 FFT（就地計算）
void fft(double* re, double* im, const MelTables& t) {
    for (int i = 1, j = 0; i < N_FFT; i++) {
        int bit = N_FFT >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) {
            std::swap(re[i], re[j]);
            std::swap(im[i], im[j]);
        }
    }
    for (int len = 2; len <= N_FFT; len <<= 1) {
        const int half = len / 2, step = N_FFT / len;
        for (int i = 0; i < N_FFT; i += len) {
            for (int k = 0; k < half; k++) {
                const double wr = t.cosines[k * step], wi = -t.sines[k * step];
                const double xr = re[i + k + half] * wr - im[i + k + half] * wi;
                const double xi = re[i + k + half] * wi + im[i + k + half] * wr;
                re[i + k + half] = re[i + k] - xr;
                im[i + k + half] = im[i + k] - xi;
                re[i + k] += xr;
                im[i + k] += xi;
            }
        }
    }
}

// 每一維減平均、除標準差之後的 log-mel，排成 [MELS, frames]。
// *peak：正規化之後絕對值的最大值（完全沒聲音時接近 0）。
std::vector<float> logMel(const std::vector<float>& x, int* framesOut, float* peak) {
    const MelTables& t = tables();
    const int frames = static_cast<int>(x.size() / HOP);
    *framesOut = frames;
    *peak = 0;
    std::vector<float> mel(static_cast<size_t>(MELS) * frames);
    if (frames == 0) return mel;
    // 預強調，前後各補半個窗的 0
    std::vector<float> sig(x.size() + N_FFT, 0.0f);
    sig[N_FFT / 2] = x[0];
    for (size_t i = 1; i < x.size(); i++) sig[N_FFT / 2 + i] = x[i] - PREEMPH * x[i - 1];

    double re[N_FFT], im[N_FFT];
    float power[BINS];
    for (int f = 0; f < frames; f++) {
        const float* s = sig.data() + static_cast<size_t>(f) * HOP;
        for (int i = 0; i < N_FFT; i++) {
            re[i] = s[i] * t.window[i];
            im[i] = 0;
        }
        fft(re, im, t);
        for (int k = 0; k < BINS; k++) power[k] = static_cast<float>(re[k] * re[k] + im[k] * im[k]);
        for (int m = 0; m < MELS; m++) {
            float sum = 0;
            const std::vector<float>& w = t.weights[m];
            for (size_t k = 0; k < w.size(); k++) sum += w[k] * power[t.first[m] + k];
            mel[static_cast<size_t>(m) * frames + f] = std::log(sum + LOG_GUARD);
        }
    }
    for (int m = 0; m < MELS; m++) {
        float* row = mel.data() + static_cast<size_t>(m) * frames;
        double mean = 0, var = 0;
        for (int f = 0; f < frames; f++) mean += row[f];
        mean /= frames;
        for (int f = 0; f < frames; f++) var += (row[f] - mean) * (row[f] - mean);
        const double sd = frames > 1 ? std::sqrt(var / (frames - 1)) : 0;
        for (int f = 0; f < frames; f++) {
            row[f] = static_cast<float>((row[f] - mean) / (sd + STD_EPS));
            *peak = std::max(*peak, std::fabs(row[f]));
        }
    }
    return mel;
}

// ── ONNX 模型 ───────────────────────────────────────────

class Net {
public:
    Net(const std::string& path, int threads) {
        OrtSessionOptions* o = nullptr;
        check(api()->CreateSessionOptions(&o), "CreateSessionOptions");
        std::unique_ptr<OrtSessionOptions, void (*)(OrtSessionOptions*)> hold(o, [](OrtSessionOptions* p) { api()->ReleaseSessionOptions(p); });
        check(api()->SetIntraOpNumThreads(o, std::max(threads, 1)), "SetIntraOpNumThreads");
        check(api()->SetInterOpNumThreads(o, 1), "SetInterOpNumThreads");
        check(api()->SetSessionGraphOptimizationLevel(o, ORT_ENABLE_ALL), "SetSessionGraphOptimizationLevel");
        // 每次推論之間不要讓執行緒空轉：會搶走同時在翻譯的 CPU
        check(api()->AddSessionConfigEntry(o, "session.intra_op.allow_spinning", "0"), "AddSessionConfigEntry");
        check(api()->CreateSession(sharedOrtEnv(), path.c_str(), o, &session_), "CreateSession");
    }
    ~Net() {
        if (session_ != nullptr) api()->ReleaseSession(session_);
    }
    Net(const Net&) = delete;
    Net& operator=(const Net&) = delete;

    std::vector<Value> run(const std::vector<const char*>& inNames, const std::vector<const OrtValue*>& in,
                           const std::vector<const char*>& outNames) const {
        std::vector<OrtValue*> out(outNames.size(), nullptr);
        check(api()->Run(session_, nullptr, inNames.data(), in.data(), in.size(), outNames.data(), outNames.size(), out.data()), "Run");
        std::vector<Value> owned;
        for (OrtValue* v : out) owned.emplace_back(v);
        return owned;
    }

    // 第 index 個輸入的形狀（不固定的維度是 -1）
    std::vector<int64_t> inputShape(size_t index) const {
        OrtTypeInfo* type = nullptr;
        check(api()->SessionGetInputTypeInfo(session_, index, &type), "SessionGetInputTypeInfo");
        std::unique_ptr<OrtTypeInfo, void (*)(OrtTypeInfo*)> hold(type, [](OrtTypeInfo* p) { api()->ReleaseTypeInfo(p); });
        const OrtTensorTypeAndShapeInfo* info = nullptr;
        check(api()->CastTypeInfoToTensorInfo(type, &info), "CastTypeInfoToTensorInfo");
        if (info == nullptr) throw std::runtime_error("input is not a tensor");
        size_t rank = 0;
        check(api()->GetDimensionsCount(info, &rank), "GetDimensionsCount");
        std::vector<int64_t> dims(rank);
        check(api()->GetDimensions(info, dims.data(), rank), "GetDimensions");
        return dims;
    }

private:
    OrtSession* session_ = nullptr;
};

template <typename T>
struct Type;
template <>
struct Type<float> {
    static constexpr ONNXTensorElementDataType value = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT;
};
template <>
struct Type<int32_t> {
    static constexpr ONNXTensorElementDataType value = ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32;
};
template <>
struct Type<int64_t> {
    static constexpr ONNXTensorElementDataType value = ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64;
};

// 包住呼叫端的記憶體，不複製：data 要活得比回傳值久
template <typename T>
Value wrap(T* data, size_t count, const std::vector<int64_t>& shape) {
    static OrtMemoryInfo* memory = [] {
        OrtMemoryInfo* m = nullptr;
        check(api()->CreateCpuMemoryInfo(OrtDeviceAllocator, OrtMemTypeDefault, &m), "CreateCpuMemoryInfo");
        return m;
    }();
    OrtValue* v = nullptr;
    check(api()->CreateTensorWithDataAsOrtValue(memory, data, count * sizeof(T), shape.data(), shape.size(), Type<T>::value, &v),
          "CreateTensorWithDataAsOrtValue");
    return Value(v);
}

// 輸出的內容；型別不對丟例外
template <typename T>
T* dataOf(const Value& v, std::vector<int64_t>* shape = nullptr) {
    OrtTensorTypeAndShapeInfo* info = nullptr;
    check(api()->GetTensorTypeAndShape(v.get(), &info), "GetTensorTypeAndShape");
    std::unique_ptr<OrtTensorTypeAndShapeInfo, void (*)(OrtTensorTypeAndShapeInfo*)> hold(
        info, [](OrtTensorTypeAndShapeInfo* p) { api()->ReleaseTensorTypeAndShapeInfo(p); });
    ONNXTensorElementDataType type = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
    check(api()->GetTensorElementType(info, &type), "GetTensorElementType");
    if (type != Type<T>::value) throw std::runtime_error("unexpected output type");
    size_t rank = 0, total = 0;
    check(api()->GetDimensionsCount(info, &rank), "GetDimensionsCount");
    check(api()->GetTensorShapeElementCount(info, &total), "GetTensorShapeElementCount");
    if (total == 0) throw std::runtime_error("empty output");
    if (shape != nullptr) {
        shape->resize(rank);
        check(api()->GetDimensions(info, shape->data(), rank), "GetDimensions");
    }
    T* data = nullptr;
    check(api()->GetTensorMutableData(v.get(), reinterpret_cast<void**>(&data)), "GetTensorMutableData");
    return data;
}

// ── 兩種模型 ────────────────────────────────────────────

class Recognizer {
public:
    virtual ~Recognizer() = default;
    // prompt：Haas 是 [模式]（0 逐字）；Cohere 是整串提示 token
    virtual std::vector<int32_t> run(const std::vector<float>& samples, const std::vector<int32_t>& prompt) = 0;
};

// Haas-ja v1.5：照官方的貪婪 TDT 解碼（ondevice/common/decoder.py 的 greedy_chunk）
class Haas : public Recognizer {
    static constexpr int BLANK = 3072;
    static constexpr int MAX_SYMBOLS = 10;
    static constexpr int STATE = 48640;
    static constexpr int HIDDEN = 640;
    static constexpr int SPEAKER = 192;

public:
    Haas(const std::vector<std::string>& paths, int threads)
        // 解碼器很小，一條執行緒最快
        : encoder_(paths.at(0), threads), step_(paths.at(1), 1), joint_(paths.at(2), 1) {}

    std::vector<int32_t> run(const std::vector<float>& samples, const std::vector<int32_t>& prompt) override {
        int melFrames = 0;
        float peak = 0;
        std::vector<float> mel = logMel(samples, &melFrames, &peak);
        std::vector<int32_t> tokens;
        if (melFrames < 2 || peak < 1) return tokens;  // 完全沒聲音

        Value melValue = wrap(mel.data(), mel.size(), {1, MELS, melFrames});
        std::vector<float> speaker(SPEAKER, 0.0f);  // 不指定只聽誰說話
        float weight = 0;
        Value speakerValue = wrap(speaker.data(), speaker.size(), {1, SPEAKER});
        Value weightValue = wrap(&weight, 1, {1});
        std::vector<Value> encoded = encoder_.run({"mel", "speaker_embedding", "speaker_weight"},
                                                  {melValue.get(), speakerValue.get(), weightValue.get()},
                                                  {"encoded_projected", "encoded_length"});
        std::vector<int64_t> shape;
        float* hidden = dataOf<float>(encoded[0], &shape);
        if (shape.size() != 3 || shape[2] != HIDDEN) throw std::runtime_error("unexpected encoder output");
        const int frames = static_cast<int>(std::min<int64_t>(shape[1], length(encoded[1])));

        state_.assign(STATE, 0.0f);
        stateValue_.reset();
        mode_ = prompt.empty() ? 0 : prompt[0];
        std::pair<int, int> next = step(BLANK, hidden);
        bool pending = true;
        int t = 0, lastTime = -1, repeats = 0;
        while (t < frames) {
            int labelTime = t;
            std::pair<int, int> r = pending ? next : joint(hidden + static_cast<size_t>(t) * HIDDEN);
            pending = false;
            t += r.second;
            while (r.first == BLANK && t < frames) {
                labelTime = t;
                r = joint(hidden + static_cast<size_t>(t) * HIDDEN);
                t += r.second;
            }
            if (r.first == BLANK) break;
            tokens.push_back(r.first);
            repeats = lastTime == labelTime ? repeats + 1 : 1;
            lastTime = labelTime;
            if (t < frames && repeats >= MAX_SYMBOLS && lastTime == t) t++;
            next = step(r.first, hidden + static_cast<size_t>(std::min(t, frames - 1)) * HIDDEN);
            pending = true;
        }
        stateValue_.reset();
        predicted_.reset();
        return tokens;
    }

private:
    static int64_t length(const Value& v) {
        OrtTensorTypeAndShapeInfo* info = nullptr;
        check(api()->GetTensorTypeAndShape(v.get(), &info), "GetTensorTypeAndShape");
        ONNXTensorElementDataType type = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
        OrtStatus* status = api()->GetTensorElementType(info, &type);
        api()->ReleaseTensorTypeAndShapeInfo(info);
        check(status, "GetTensorElementType");
        return type == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64 ? *dataOf<int64_t>(v) : *dataOf<int32_t>(v);
    }

    static std::pair<int, int> pick(const Value& token, const Value& duration) {
        const int label = *dataOf<int32_t>(token);
        const int frames = *dataOf<int32_t>(duration);  // 第幾種長度，剛好就是 0～4 格
        return {label, label == BLANK && frames == 0 ? 1 : frames};
    }

    std::pair<int, int> step(int32_t label, float* frame) {
        Value labelValue = wrap(&label, 1, {1});
        Value modeValue = wrap(&mode_, 1, {1});
        Value frameValue = wrap(frame, HIDDEN, {1, HIDDEN});
        if (stateValue_ == nullptr) stateValue_ = wrap(state_.data(), state_.size(), {1, STATE});
        std::vector<Value> out = step_.run({"label", "decoder_state", "mode", "encoded_projected"},
                                           {labelValue.get(), stateValue_.get(), modeValue.get(), frameValue.get()},
                                           {"decoder_projected", "next_decoder_state", "token", "duration"});
        predicted_ = std::move(out[0]);
        stateValue_ = std::move(out[1]);
        return pick(out[2], out[3]);
    }

    std::pair<int, int> joint(float* frame) {
        Value frameValue = wrap(frame, HIDDEN, {1, HIDDEN});
        std::vector<Value> out = joint_.run({"encoded_projected", "decoder_projected"}, {frameValue.get(), predicted_.get()},
                                            {"token", "duration"});
        return pick(out[0], out[1]);
    }

    Net encoder_, step_, joint_;
    std::vector<float> state_;
    Value stateValue_, predicted_;
    int32_t mode_ = 0;
};

// Cohere Transcribe 2.0 nano：encoder 一次算出 cross attention，解碼器帶著固定大小的 KV cache 一個一個解
class Cohere : public Recognizer {
    static constexpr int END = 3;  // <|endoftext|>

public:
    Cohere(const std::vector<std::string>& paths, int threads) : encoder_(paths.at(0), threads), decoder_(paths.at(1), threads) {
        cacheShape_ = decoder_.inputShape(1);
        if (cacheShape_.size() != 5) throw std::runtime_error("unexpected decoder input");
        for (int64_t& d : cacheShape_) d = d > 0 ? d : 1;
    }

    std::vector<int32_t> run(const std::vector<float>& samples, const std::vector<int32_t>& prompt) override {
        int melFrames = 0;
        float peak = 0;
        std::vector<float> mel = logMel(samples, &melFrames, &peak);
        std::vector<int32_t> tokens;
        // 完全沒聲音時解碼器會自己編句子
        if (melFrames < 2 || peak < 1 || prompt.empty()) return tokens;

        Value melValue = wrap(mel.data(), mel.size(), {1, MELS, melFrames});
        std::vector<Value> cross = encoder_.run({"mel"}, {melValue.get()}, {"n_layer_cross_k", "n_layer_cross_v"});

        size_t cacheSize = 1;
        for (int64_t d : cacheShape_) cacheSize *= static_cast<size_t>(d);
        std::vector<float> zeroK(cacheSize, 0.0f), zeroV(cacheSize, 0.0f);
        Value k = wrap(zeroK.data(), zeroK.size(), cacheShape_);
        Value v = wrap(zeroV.data(), zeroV.size(), cacheShape_);

        std::vector<int64_t> input(prompt.begin(), prompt.end());
        int64_t offset = 0;
        // 一秒最多 12 個 token，很短的句子至少 32 個（和 sherpa-onnx 相同）
        const int64_t room = cacheShape_[3] - static_cast<int64_t>(prompt.size());
        const int64_t limit = std::min<int64_t>(std::max<int64_t>(32, melFrames * 12 / 100), room);
        while (true) {
            Value inputValue = wrap(input.data(), input.size(), {1, static_cast<int64_t>(input.size())});
            Value offsetValue = wrap(&offset, 1, {});
            std::vector<Value> out = decoder_.run(
                {"tokens", "in_n_layer_self_k_cache", "in_n_layer_self_v_cache", "n_layer_cross_k", "n_layer_cross_v", "offset"},
                {inputValue.get(), k.get(), v.get(), cross[0].get(), cross[1].get(), offsetValue.get()},
                {"logits", "out_n_layer_self_k_cache", "out_n_layer_self_v_cache"});
            std::vector<int64_t> shape;
            const float* logits = dataOf<float>(out[0], &shape);
            if (shape.size() != 3) throw std::runtime_error("unexpected decoder output");
            const float* last = logits + (shape[1] - 1) * shape[2];
            const int32_t best = static_cast<int32_t>(std::max_element(last, last + shape[2]) - last);
            if (best == END || static_cast<int64_t>(tokens.size()) >= limit) break;
            tokens.push_back(best);
            offset += static_cast<int64_t>(input.size());
            input.assign(1, best);
            k = std::move(out[1]);
            v = std::move(out[2]);
        }
        return tokens;
    }

private:
    Net encoder_, decoder_;
    std::vector<int64_t> cacheShape_;
};

void throwJava(JNIEnv* env, const std::string& message) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls != nullptr) env->ThrowNew(cls, message.c_str());
}

}  // namespace

extern "C" {

// kind：0 = Haas v1.5（encoder、decoder_step、decoder_joint），1 = Cohere 2.0（encoder、decoder）
JNIEXPORT jlong JNICALL
Java_tw_jptranslator_engine_asr_OrtAsrNative_nativeCreate(JNIEnv* env, jobject, jint kind, jobjectArray jpaths, jint threads) {
    try {
        std::vector<std::string> paths;
        for (jsize i = 0; i < env->GetArrayLength(jpaths); i++) {
            auto js = static_cast<jstring>(env->GetObjectArrayElement(jpaths, i));
            const char* s = js != nullptr ? env->GetStringUTFChars(js, nullptr) : nullptr;
            if (s == nullptr) throw std::runtime_error("bad path");
            paths.emplace_back(s);
            env->ReleaseStringUTFChars(js, s);
            env->DeleteLocalRef(js);
        }
        Recognizer* r = kind == 0 ? static_cast<Recognizer*>(new Haas(paths, threads)) : new Cohere(paths, threads);
        return reinterpret_cast<jlong>(r);
    } catch (const std::exception& e) {
        throwJava(env, e.what());
    } catch (...) {
        throwJava(env, "native error");
    }
    return 0;
}

JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_asr_OrtAsrNative_nativeClose(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Recognizer*>(handle);
}

JNIEXPORT jintArray JNICALL
Java_tw_jptranslator_engine_asr_OrtAsrNative_nativeRun(JNIEnv* env, jobject, jlong handle, jfloatArray jsamples, jintArray jprompt) {
    try {
        auto* r = reinterpret_cast<Recognizer*>(handle);
        if (r == nullptr) throw std::runtime_error("recognizer is closed");
        std::vector<float> samples(static_cast<size_t>(env->GetArrayLength(jsamples)));
        env->GetFloatArrayRegion(jsamples, 0, static_cast<jsize>(samples.size()), samples.data());
        std::vector<int32_t> prompt(static_cast<size_t>(env->GetArrayLength(jprompt)));
        env->GetIntArrayRegion(jprompt, 0, static_cast<jsize>(prompt.size()), prompt.data());
        const std::vector<int32_t> tokens = r->run(samples, prompt);
        jintArray out = env->NewIntArray(static_cast<jsize>(tokens.size()));
        if (out != nullptr) env->SetIntArrayRegion(out, 0, static_cast<jsize>(tokens.size()), tokens.data());
        return out;
    } catch (const std::exception& e) {
        throwJava(env, e.what());
    } catch (...) {
        throwJava(env, "native error");
    }
    return nullptr;
}

}  // extern "C"
