// llama.cpp ↔ Kotlin 的 JNI 橋接層。
//
// 一個 handle 代表一個已載入的模型（model + context + chat template）。
//
// 翻譯是很多彼此獨立的短請求（畫面上的一塊字、一句字幕、一句對話）。
// 手機 CPU 上一次只算一個 token 時，大部分時間花在把幾 GB 的權重從記憶體讀出來；
// 同一趟一起算好幾個序列的 token，權重只要讀一次，總速度可以快上好幾倍。
// 所以 run() 是「連續批次」：有 N 個格子（slot），每個格子跑一個請求，
// 哪一格空了就向 Kotlin 要下一個請求補進來，直到沒有請求為止。
//
// KV cache 的用法（kv_unified：所有序列共用同一塊緩衝）：
//   序列 0        ：「前綴保管處」，放這類請求共同的開頭（例如同一段翻譯指示），本身不產生文字；
//   序列 1..N     ：N 個格子。
// 新請求的提示如果是以保管處的內容開頭，就把保管處整個共用過來，只算後面不同的部分。
// 保管處一律「整個」共用、不切一半：這樣連 Qwen3.5 這類含遞迴層（狀態無法倒回）的模型也適用。

#include <jni.h>
#include <android/log.h>
#include <dirent.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/syscall.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <set>
#include <string>
#include <vector>

#include "chat.h"
#include "common.h"
#include "ggml.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "llama.h"
#include "sampling.h"

#define TAG "LlamaJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr int kBatchSize = 512;

/** 格子數的上限（序列 0 另外留給前綴保管處）。 */
constexpr int kMaxSlots = 8;

/** 共同開頭比這個長就不放進「前綴保管處」，免得佔掉太多 context。 */
constexpr size_t kMaxHolderTokens = 512;

/** 和上一個請求至少有這麼多個相同的開頭 token，才值得建立前綴保管處。 */
constexpr size_t kMinShare = 4;

/** 已經有保管處時，新的共同開頭至少要多這麼多個 token 才值得重建。 */
constexpr size_t kMinGain = 8;

// 每個請求的結果碼（負數是錯誤；>= 0 是產生的 token 數）
constexpr jint kErrBadHandle = -1;
constexpr jint kErrPromptTooLong = -2;
constexpr jint kErrDecode = -3;
constexpr jint kErrCancelled = -4;
constexpr jint kErrCallback = -5;

/** run() 每個格子的參數個數（Kotlin 在 next() 裡填好）：maxTokens, temp, topK, topP, minP, repeatPenalty。 */
constexpr int kParamsPerSlot = 6;

/** run() 回報的統計欄位數：提示 token、產生 token、解碼次數、解碼微秒、總微秒、同時最多幾格。 */
constexpr int kStatsSize = 6;

// ── 效能提示（Android ADPF）──────────────────────────────────
// 告訴系統「這幾條執行緒正在趕工」，讓它不要太早降頻、也不要把它們排到慢的核心。
// 系統要知道是哪幾條執行緒，所以要用固定的執行緒池；llama.cpp 沒有指定時，每次解碼都會建一組新的再丟掉。
// 函式用 dlsym 拿：找不到（電腦上的測試、舊系統）就只是沒有提示，翻譯照常。
struct HintApi {
    void * (*manager)() = nullptr;
    void * (*create)(void *, const int32_t *, size_t, int64_t) = nullptr;
    int (*report)(void *, int64_t) = nullptr;
    void (*close)(void *) = nullptr;
    int (*prefer_power)(void *, bool) = nullptr;  // Android 15 起才有

    static const HintApi & get() {
        static const HintApi api = [] {
            HintApi a;
            void * lib = dlopen("libandroid.so", RTLD_NOW);
            if (!lib) return a;
            a.manager = (decltype(a.manager)) dlsym(lib, "APerformanceHint_getManager");
            a.create = (decltype(a.create)) dlsym(lib, "APerformanceHint_createSession");
            a.report = (decltype(a.report)) dlsym(lib, "APerformanceHint_reportActualWorkDuration");
            a.close = (decltype(a.close)) dlsym(lib, "APerformanceHint_closeSession");
            a.prefer_power = (decltype(a.prefer_power)) dlsym(lib, "APerformanceHint_setPreferPowerEfficiency");
            return a;
        }();
        return api;
    }
    bool ok() const { return manager && create && report && close; }
};

// ggml 的 CPU 後端是執行時才載入的，執行緒池的函式要向它問
struct PoolApi {
    decltype(ggml_threadpool_new) * create = nullptr;
    decltype(ggml_threadpool_free) * destroy = nullptr;
    decltype(ggml_threadpool_pause) * pause = nullptr;

    static PoolApi get() {
        PoolApi a;
        ggml_backend_dev_t dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
        ggml_backend_reg_t reg = dev ? ggml_backend_dev_backend_reg(dev) : nullptr;
        if (!reg) return a;
        a.create = (decltype(a.create)) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new");
        a.destroy = (decltype(a.destroy)) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free");
        a.pause = (decltype(a.pause)) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_pause");
        return a;
    }
    bool ok() const { return create && destroy && pause; }
};

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    common_chat_templates_ptr templates;
    std::vector<llama_token> holder;       // 序列 0（前綴保管處）裡的 token
    std::vector<llama_token> last_prompt;  // 上一個請求的提示（只用來找共同的開頭，不在 KV cache 裡）
    int n_ctx = 0;
    int n_slots = 1;
    std::atomic<bool> cancel{false};

    // 效能提示（以下都只在 run() 的執行緒上動）
    bool hint_wanted = false;
    bool hint_failed = false;                   // 建立執行緒池失敗過：不再試，照原本的方式算
    ggml_threadpool * pool = nullptr;
    int pool_threads = 0;
    pid_t pool_owner = 0;                       // 建立時是哪一條執行緒在跑 run()（它自己也負責一份運算）
    std::vector<ggml_threadpool *> old_pools;   // 換下來的：CPU 後端還記著它，要等下一次解碼之後才能釋放
    void * hint = nullptr;
    int hint_tids = 0;
    int64_t best_us[kMaxSlots + 1] = {0};       // 同時跑幾格 → 產生一輪最快幾微秒
    std::string hint_info;

    ~Session() {
        if (hint) HintApi::get().close(hint);
        templates.reset();
        if (ctx) llama_free(ctx);  // 連同 CPU 後端一起釋放之後，才能釋放執行緒池
        const PoolApi api = PoolApi::get();
        if (api.destroy) {
            for (auto * p : old_pools) api.destroy(p);
            if (pool) api.destroy(pool);
        }
        if (model) llama_model_free(model);
    }
};

// 這個行程裡，名字和 [like] 這條執行緒一樣的執行緒（新執行緒會繼承建立者的名字）
std::set<pid_t> threads_named_like(pid_t like) {
    auto name_of = [](const std::string & tid) {
        std::string out;
        if (FILE * f = fopen(("/proc/self/task/" + tid + "/comm").c_str(), "r")) {
            char buf[64] = {0};
            if (fgets(buf, sizeof(buf), f)) out = buf;
            fclose(f);
        }
        return out;
    };
    std::set<pid_t> out;
    const std::string want = name_of(std::to_string(like));
    if (DIR * d = opendir("/proc/self/task")) {
        while (dirent * e = readdir(d)) {
            if (e->d_name[0] != '.' && name_of(e->d_name) == want) out.insert((pid_t) atoi(e->d_name));
        }
        closedir(d);
    }
    return out;
}

constexpr int64_t kHintTargetNs = 16'000'000;

void drop_hint(Session * s) {
    if (s->hint) HintApi::get().close(s->hint);
    s->hint = nullptr;
    s->hint_tids = 0;
    if (s->pool) {
        llama_detach_threadpool(s->ctx);
        s->old_pools.push_back(s->pool);
        s->pool = nullptr;
    }
}

// run() 開始時呼叫：要效能提示的話，準備好固定的執行緒池和 hint session（執行緒數、呼叫的執行緒變了就重建）
void prepare_hint(Session * s) {
    if (!s->hint_wanted) {
        if (s->pool || s->hint) drop_hint(s);
        s->hint_info = "關閉";
        return;
    }
    if (s->hint_failed) return;
    const int n = (int) llama_n_threads(s->ctx);
    const pid_t me = (pid_t) syscall(SYS_gettid);
    if (s->pool && s->pool_threads == n && s->pool_owner == me) return;
    drop_hint(s);
    std::fill(std::begin(s->best_us), std::end(s->best_us), 0);

    const PoolApi pools = PoolApi::get();
    if (!pools.ok()) {
        s->hint_failed = true;
        s->hint_info = "不能用：CPU 後端沒有執行緒池";
        return;
    }
    const std::set<pid_t> before = threads_named_like(me);
    ggml_threadpool_params params = ggml_threadpool_params_default(n);
    s->pool = pools.create(&params);
    if (!s->pool) {
        s->hint_failed = true;
        s->hint_info = "不能用：建立執行緒池失敗";
        return;
    }
    s->pool_threads = n;
    s->pool_owner = me;
    llama_attach_threadpool(s->ctx, s->pool, nullptr);

    std::vector<int32_t> tids = {(int32_t) me};
    for (pid_t t : threads_named_like(me)) if (!before.count(t)) tids.push_back((int32_t) t);
    const HintApi & api = HintApi::get();
    if (!api.ok()) {
        s->hint_info = "只有固定執行緒池（系統沒有效能提示）";
        return;
    }
    void * manager = api.manager();
    s->hint = manager ? api.create(manager, tids.data(), tids.size(), kHintTargetNs) : nullptr;
    if (!s->hint) {
        s->hint_info = "只有固定執行緒池（系統不接受效能提示）";
        return;
    }
    s->hint_tids = (int) tids.size();
    if (api.prefer_power) api.prefer_power(s->hint, false);
    s->hint_info = "使用中（" + std::to_string(tids.size()) + " 條執行緒）";
    LOGI("效能提示：%zu 條執行緒", tids.size());
}

// 一次解碼花了 [us] 微秒。每一輪該花多久和同時跑幾格有關，所以和「同樣幾格時最快的一次」比，
// 換算成固定的目標時間：一直回報比目標慢一點（1.25 倍，探測時的做法），變慢時回報得更慢。
// [active] 是 0 代表這一輪有在讀提示（長短不一定），只回報「還在趕」。
void report_hint(Session * s, int64_t us, int active) {
    if (!s->hint) return;
    double ratio = 1.0;
    if (active > 0 && us > 0) {
        int64_t & best = s->best_us[std::min(active, kMaxSlots)];
        if (best == 0 || us < best) best = us;
        ratio = std::min(8.0, (double) us / (double) best);
    }
    HintApi::get().report(s->hint, (int64_t) (kHintTargetNs * 1.25 * ratio));
}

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

int64_t now_us() {
    return std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
}

bool abort_requested(void * data) {
    return static_cast<Session *>(data)->cancel.load();
}

/** 一個格子：跑一個請求。 */
struct Slot {
    // WAITING：還沒開始（等空間，或等別的格子把前綴保管處建好）
    // PREFIX ：這個請求負責建立前綴保管處，提示的前 prefix_len 個 token 先算進序列 0
    // PROMPT ：讀提示剩下的部分；GENERATE：產生譯文
    enum State { FREE, WAITING, PREFIX, PROMPT, GENERATE };
    State state = FREE;
    std::vector<llama_token> prompt;
    size_t lcp_prev = 0;          // 和上一個請求的提示有幾個相同的開頭 token
    size_t prefix_len = 0;        // PREFIX：要放進保管處的 token 數
    size_t n_done = 0;            // 提示已經在 KV cache 裡的 token 數（含共用的前綴）
    llama_pos pos = 0;            // 下一個要寫入的位置
    int budget = 0;               // 最多產生幾個 token
    int generated = 0;
    llama_token pending = 0;      // 已經取樣、還沒送進模型的 token
    int32_t i_batch = -1;         // 這一趟解碼裡，這個格子要取 logits 的位置
    bool prompt_ended = false;    // 這一趟解碼含有提示的最後一個 token
    bool wait_space = false;      // WAITING：在等 KV cache 的空間
    common_sampler * sampler = nullptr;
    common_params_sampling sparams;

    bool running() const { return state == PREFIX || state == PROMPT || state == GENERATE; }

    /** 這個請求最多會用掉多少 KV cache（保守估計：不算共用前綴省下的）。 */
    int need() const { return (int) prompt.size() + budget; }
};

// ggml 的函式庫改名成 libpggml-*.so（見 llama_rename.cmake，避免和 GenieX 內附的 libggml-*.so 撞名），
// ggml_backend_load_all_from_path() 只認 libggml-*，所以自己載入：
//   CPU 後端：libpggml-cpu-<指令集>.so 各版本問一次分數（ggml_backend_score），挑最高的（和 ggml_backend_load_best 相同）；
//   其他後端（libpggml-opencl.so 等，有編才有）：直接載入。
void load_backends(const std::string & dir) {
    DIR * d = opendir(dir.c_str());
    if (!d) {
        LOGE("無法開啟函式庫資料夾 %s", dir.c_str());
        return;
    }
    std::vector<std::string> cpu, others;
    while (dirent * ent = readdir(d)) {
        const std::string name = ent->d_name;
        if (name.size() < 4 || name.compare(name.size() - 3, 3, ".so") != 0) continue;
        if (name.rfind("libpggml-cpu-", 0) == 0) {
            cpu.push_back(name);
        } else if (name.rfind("libpggml-", 0) == 0 && name != "libpggml-base.so") {
            others.push_back(name);
        }
    }
    closedir(d);
    std::sort(cpu.begin(), cpu.end());
    std::string best;
    int best_score = 0;
    for (const std::string & name : cpu) {
        const std::string path = dir + "/" + name;
        void * h = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!h) {
            LOGE("CPU 後端 %s 載入失敗：%s", name.c_str(), dlerror());
            continue;
        }
        auto score_fn = (int (*)()) dlsym(h, "ggml_backend_score");
        const int score = score_fn ? score_fn() : 0;
        if (score > best_score) {
            best_score = score;
            best = path;
        }
        dlclose(h);
    }
    if (best.empty()) {
        LOGE("找不到這支手機能用的 CPU 後端（%zu 個版本）", cpu.size());
    } else {
        LOGI("CPU 後端：%s（分數 %d）", best.c_str() + best.rfind('/') + 1, best_score);
        ggml_backend_load(best.c_str());
    }
    for (const std::string & name : others) {
        LOGI("載入後端：%s", name.c_str());
        ggml_backend_load((dir + "/" + name).c_str());
    }
}

bool starts_with(const std::vector<llama_token> & text, const std::vector<llama_token> & prefix) {
    return text.size() >= prefix.size() && std::equal(prefix.begin(), prefix.end(), text.begin());
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeInit(JNIEnv * env, jobject /*thiz*/, jstring jlib_dir,
                                                       jstring jabort_file, jstring jcache_dir) {
    const std::string abort_file = to_string(env, jabort_file);
    snprintf(g_abort_path, sizeof(g_abort_path), "%s", abort_file.c_str());
    ggml_set_abort_callback(on_ggml_abort);
    llama_log_set(android_log, nullptr);
    // GPU（OpenCL）後端第一次要編譯運算核心，很花時間；編好的放在 App 的快取資料夾，之後直接用
    const std::string cache_dir = to_string(env, jcache_dir);
    if (!cache_dir.empty()) setenv("GGML_OPENCL_KERNEL_CACHE_DIR", cache_dir.c_str(), 1);
    const std::string lib_dir = to_string(env, jlib_dir);
    LOGI("載入 ggml 後端：%s", lib_dir.c_str());
    load_backends(lib_dir);
    llama_backend_init();
}

// GenieX 內附的 libggml-hexagon.so 等 NPU 回覆的迴圈每一圈都會重讀 opt_oppoll：1 是不停地問（空轉），0 是一次睡最多 1 秒。
// 它是匯出的全域變數，所以可以在執行中改——NPU 不回覆時，那條執行緒從外面停不掉，但至少可以讓它不要空轉。
JNIEXPORT jint JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeNpuBusyWait(JNIEnv * /*env*/, jobject /*thiz*/, jboolean on) {
    void * lib = dlopen("libggml-hexagon.so", RTLD_NOW | RTLD_NOLOAD);
    if (!lib) return -1;
    auto * poll = (volatile int *) dlsym(lib, "opt_oppoll");
    jint old = -1;
    if (poll) {
        old = *poll;
        *poll = on ? 1 : 0;
    }
    dlclose(lib);
    return old;
}

// GenieX 內附的是另一份 ggml（libggml-base.so；我們自己的改名成 libpggml-base.so）：它中止時也把原因寫進同一個檔案。
// 沒有接的話，當機紀錄裡只有函式名稱，看不到錯誤碼。
JNIEXPORT jboolean JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeNpuWatchAbort(JNIEnv * env, jobject /*thiz*/, jstring jabort_file) {
    void * lib = dlopen("libggml-base.so", RTLD_NOW | RTLD_NOLOAD);
    if (!lib) return JNI_FALSE;
    using set_callback = ggml_abort_callback_t (*)(ggml_abort_callback_t);
    auto set = (set_callback) dlsym(lib, "ggml_set_abort_callback");
    if (set) {
        const std::string file = to_string(env, jabort_file);
        snprintf(g_abort_path, sizeof(g_abort_path), "%s", file.c_str());
        set(on_ggml_abort);
    }
    dlclose(lib);
    return set ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeSystemInfo(JNIEnv * env, jobject /*thiz*/) {
    return to_bytes(env, llama_print_system_info());
}

// 這支手機上可以用的運算裝置（GPU 等；不含 CPU），一行一個：「名稱\t說明」。沒有就回傳空字串。
JNIEXPORT jbyteArray JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeDevices(JNIEnv * env, jobject /*thiz*/) {
    std::string out;
    const size_t n = ggml_backend_dev_count();
    for (size_t i = 0; i < n; i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (ggml_backend_dev_type(dev) == GGML_BACKEND_DEVICE_TYPE_CPU ||
            ggml_backend_dev_type(dev) == GGML_BACKEND_DEVICE_TYPE_ACCEL) {
            continue;
        }
        const char * name = ggml_backend_dev_name(dev);
        const char * desc = ggml_backend_dev_description(dev);
        out += std::string(name ? name : "?") + "\t" + (desc ? desc : "") + "\n";
    }
    return to_bytes(env, out);
}

// n_slots：同時可以跑幾個請求（1–8）。n_gpu_layers：放到 GPU 的層數（0 = 全部用 CPU）。
JNIEXPORT jlong JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeLoad(JNIEnv * env, jobject /*thiz*/, jstring jpath,
                                                        jint n_ctx, jint n_threads, jint n_threads_batch,
                                                        jint n_slots, jint n_gpu_layers) {
    const std::string path = to_string(env, jpath);
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = std::max(0, (int) n_gpu_layers);

    llama_model * model = llama_model_load_from_file(path.c_str(), mparams);
    if (!model) {
        LOGE("無法載入模型：%s", path.c_str());
        return 0;
    }

    const int trained = llama_model_n_ctx_train(model);
    int ctx_size = n_ctx > 0 ? n_ctx : 4096;
    if (trained > 0 && ctx_size > trained) ctx_size = trained;
    const int slots = std::max(1, std::min(kMaxSlots, (int) n_slots));

    auto * s = new Session();
    s->model = model;
    s->n_slots = slots;

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = (uint32_t) ctx_size;
    cparams.n_batch = kBatchSize;
    cparams.n_ubatch = kBatchSize;
    cparams.n_seq_max = (uint32_t) slots + 1;  // 序列 0 是前綴保管處
    cparams.kv_unified = true;                 // 各序列共用同一塊 KV 緩衝，共用前綴不用複製資料
    cparams.n_threads = n_threads;
    cparams.n_threads_batch = n_threads_batch > 0 ? n_threads_batch : n_threads;
    cparams.abort_callback = abort_requested;
    cparams.abort_callback_data = s;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        LOGE("無法建立 context（n_ctx=%d）", ctx_size);
        delete s;
        return 0;
    }
    s->ctx = ctx;
    s->n_ctx = (int) llama_n_ctx(ctx);
    try {
        s->templates = common_chat_templates_init(model, "");
    } catch (const std::exception & e) {
        LOGW("讀取 chat template 失敗：%s", e.what());
    }

    // 暖機：先算一個 token，把權重從儲存空間讀進記憶體（GPU 則是把運算核心編好），
    // 第一次翻譯才不會特別慢
    {
        const llama_vocab * vocab = llama_model_get_vocab(model);
        llama_token tok = llama_vocab_bos(vocab);
        if (tok == LLAMA_TOKEN_NULL) tok = llama_vocab_eos(vocab);
        if (tok != LLAMA_TOKEN_NULL) {
            common_batch batch(ctx);
            batch.add(tok, 0, 0, true);
            if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) LOGW("暖機解碼失敗");
            llama_memory_clear(llama_get_memory(ctx), true);
        }
    }

    LOGI("模型已載入：%s（n_ctx=%d, threads=%d/%d, slots=%d, gpu_layers=%d）", path.c_str(), s->n_ctx,
         (int) cparams.n_threads, (int) cparams.n_threads_batch, slots, (int) mparams.n_gpu_layers);
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeFree(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    delete from_handle(handle);
}

// 執行中換執行緒數（不用重新載入模型）。不能在 run() 進行中呼叫。
JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeSetThreads(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle,
                                                             jint n_threads, jint n_threads_batch) {
    Session * s = from_handle(handle);
    if (!s || n_threads <= 0) return;
    llama_set_n_threads(s->ctx, n_threads, n_threads_batch > 0 ? n_threads_batch : n_threads);
}

// 要不要用效能提示（下一次 run() 開始時生效）。不能在 run() 進行中呼叫。
JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeSetPerfHint(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle, jboolean on) {
    if (Session * s = from_handle(handle)) s->hint_wanted = on == JNI_TRUE;
}

// 效能提示目前的狀態（顯示、診斷用）。
JNIEXPORT jbyteArray JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativePerfHintInfo(JNIEnv * env, jobject /*thiz*/, jlong handle) {
    Session * s = from_handle(handle);
    return s ? to_bytes(env, s->hint_info) : nullptr;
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
                       " | ctx " + std::to_string(s->n_ctx) +
                       " | " + std::to_string(s->n_slots) + " slots";
    return to_bytes(env, info);
}

JNIEXPORT jboolean JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeHasChatTemplate(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    Session * s = from_handle(handle);
    return (s && s->templates && common_chat_templates_was_explicit(s->templates.get())) ? JNI_TRUE : JNI_FALSE;
}

// 用模型內建的 chat template（Jinja）把 system / user 訊息組成提示。失敗時回傳 null。
// 只讀取模板、不碰 context，所以可以在 run() 的 callback 裡呼叫。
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

// 停掉正在進行的 run()：所有格子都以「已取消」結束。
JNIEXPORT void JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeCancel(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    Session * s = from_handle(handle);
    if (s) s->cancel.store(true);
}

// 連續批次產生文字，直到 Kotlin 沒有請求、所有格子也都跑完為止。
//
// callback：
//   byte[] next(int slot)                 有空格時呼叫：回傳下一個請求的提示（UTF-8），沒有就回傳 null。
//                                         回傳前要把這一格的參數填進 params[slot * 6 ..]。
//   boolean onToken(int slot, byte[] p)   這一格產生了一段文字；回傳 false 代表這個請求到此為止。
//   void onDone(int slot, int status)     這一格結束：status >= 0 是產生的 token 數，負數是錯誤碼。
//
// max_slots：這一趟最多同時用幾格。stats：統計（可以是 null）。回傳 0，或負數錯誤碼。
JNIEXPORT jint JNICALL
Java_tw_jptranslator_engine_llm_LlamaNative_nativeRun(JNIEnv * env, jobject /*thiz*/, jlong handle,
                                                       jint max_slots, jfloatArray jparams, jlongArray jstats,
                                                       jobject callback) {
    Session * s = from_handle(handle);
    if (!s) return kErrBadHandle;
    s->cancel.store(false);

    jclass cb_class = env->GetObjectClass(callback);
    jmethodID m_next = env->GetMethodID(cb_class, "next", "(I)[B");
    jmethodID m_token = env->GetMethodID(cb_class, "onToken", "(I[B)Z");
    jmethodID m_done = env->GetMethodID(cb_class, "onDone", "(II)V");
    if (!m_next || !m_token || !m_done) {
        env->ExceptionClear();
        return kErrCallback;
    }

    const int n_slots = std::max(1, std::min(s->n_slots, (int) max_slots));
    if (!jparams || env->GetArrayLength(jparams) < n_slots * kParamsPerSlot) return kErrCallback;

    prepare_hint(s);
    // 一開始就先說「來不及了」，讓頻率早點拉上來
    if (s->hint) HintApi::get().report(s->hint, kHintTargetNs * 2);

    const llama_vocab * vocab = llama_model_get_vocab(s->model);
    const llama_token bos = llama_vocab_bos(vocab);
    llama_memory_t mem = llama_get_memory(s->ctx);

    std::vector<Slot> slots((size_t) n_slots);
    common_batch batch(s->ctx);

    int64_t stat_prompt = 0, stat_gen = 0, stat_calls = 0, stat_decode_us = 0, stat_max_active = 0;
    const int64_t t_start = now_us();

    // 格子 i 用序列 i + 1（序列 0 是前綴保管處）
    auto seq_of = [](int slot) { return (llama_seq_id) (slot + 1); };

    auto finish = [&](int i, jint status) {
        Slot & sl = slots[(size_t) i];
        if (sl.state == Slot::FREE) return;
        if (sl.sampler) common_sampler_free(sl.sampler);
        sl = Slot();
        llama_memory_seq_rm(mem, seq_of(i), -1, -1);
        env->CallVoidMethod(callback, m_done, (jint) i, status);
        if (env->ExceptionCheck()) env->ExceptionClear();
    };

    // 整個重來：KV cache 的內容不可靠了（取消、解碼失敗）
    auto reset_all = [&](jint status) {
        for (int i = 0; i < n_slots; i++) finish(i, status);
        llama_memory_clear(mem, true);
        s->holder.clear();
    };

    auto n_running = [&]() {
        int n = 0;
        for (const Slot & sl : slots) if (sl.running()) n++;
        return n;
    };

    // 進行中的請求加上保管處，最多會用掉多少 KV cache
    auto in_use = [&]() {
        int total = (int) s->holder.size();
        for (const Slot & sl : slots) if (sl.running()) total += sl.need();
        return total;
    };

    auto building_holder = [&]() {
        for (const Slot & sl : slots) if (sl.state == Slot::PREFIX) return true;
        return false;
    };

    // 讓等待中的請求開始，並決定要不要共用（或建立）前綴保管處
    auto try_start = [&](int i) {
        Slot & sl = slots[(size_t) i];
        sl.wait_space = false;
        if (sl.need() > s->n_ctx) {
            LOGW("提示太長：%zu tokens + %d（n_ctx=%d）", sl.prompt.size(), sl.budget, s->n_ctx);
            finish(i, kErrPromptTooLong);
            return;
        }
        if (in_use() + sl.need() > s->n_ctx) {
            if (n_running() > 0) {
                // 等其他請求跑完、空間夠了再開始；這段期間不再收新的請求，免得它一直排不到
                sl.wait_space = true;
                return;
            }
            // 只剩保管處佔著空間：清掉它
            llama_memory_seq_rm(mem, 0, -1, -1);
            s->holder.clear();
        }

        // 這個請求最多可以拿幾個 token 當共同開頭（至少留一個 token 自己算，才拿得到 logits）
        const size_t shareable = std::min({sl.lcp_prev, sl.prompt.size() - 1, kMaxHolderTokens});
        const bool has_holder = !s->holder.empty() && sl.prompt.size() > s->holder.size() &&
                                starts_with(sl.prompt, s->holder);
        const bool want_build = has_holder ? shareable >= s->holder.size() + kMinGain : shareable >= kMinShare;

        llama_memory_seq_rm(mem, seq_of(i), -1, -1);
        sl.sampler = common_sampler_init(s->model, sl.sparams);
        if (!sl.sampler) {
            finish(i, kErrDecode);
            return;
        }

        if (want_build && !building_holder()) {
            // 由這個請求把共同開頭算進保管處（之後和它同類的請求都直接共用）
            llama_memory_seq_rm(mem, 0, -1, -1);
            s->holder.clear();
            sl.prefix_len = shareable;
            sl.n_done = 0;
            sl.pos = 0;
            sl.state = Slot::PREFIX;
        } else if (has_holder) {
            llama_memory_seq_cp(mem, 0, seq_of(i), -1, -1);
            sl.n_done = s->holder.size();
            sl.pos = (llama_pos) sl.n_done;
            sl.state = Slot::PROMPT;
        } else if (want_build) {
            // 別的格子正在建保管處（多半就是同一段開頭）：等它建好再共用
            common_sampler_free(sl.sampler);
            sl.sampler = nullptr;
        } else {
            sl.n_done = 0;
            sl.pos = 0;
            sl.state = Slot::PROMPT;
        }
    };

    // 向 Kotlin 要一個新請求放進空格。回傳 false 代表目前沒有請求了。
    auto admit = [&](int i) -> bool {
        jbyteArray jprompt = (jbyteArray) env->CallObjectMethod(callback, m_next, (jint) i);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        if (!jprompt) return false;
        const std::string prompt = from_bytes(env, jprompt);
        env->DeleteLocalRef(jprompt);

        jfloat p[kParamsPerSlot];
        env->GetFloatArrayRegion(jparams, i * kParamsPerSlot, kParamsPerSlot, p);

        Slot & sl = slots[(size_t) i];
        sl = Slot();
        sl.state = Slot::WAITING;
        sl.budget = std::max(16, (int) p[0]);
        sl.sparams.temp = p[1];
        sl.sparams.top_k = (int32_t) p[2];
        sl.sparams.top_p = p[3];
        sl.sparams.min_p = p[4];
        sl.sparams.penalty_repeat = p[5];
        sl.sparams.penalty_last_n = 64;
        sl.prompt = common_tokenize(s->ctx, prompt, /*add_special*/ true, /*parse_special*/ true);
        // 模板本身已經含有 BOS 時，tokenize 又會再加一個；去掉重複的
        if (sl.prompt.size() >= 2 && sl.prompt[0] == bos && sl.prompt[1] == bos) {
            sl.prompt.erase(sl.prompt.begin());
        }
        if (sl.prompt.empty()) {
            finish(i, kErrDecode);
            return true;
        }
        while (sl.lcp_prev < sl.prompt.size() && sl.lcp_prev < s->last_prompt.size() &&
               sl.prompt[sl.lcp_prev] == s->last_prompt[sl.lcp_prev]) {
            sl.lcp_prev++;
        }
        s->last_prompt = sl.prompt;
        try_start(i);
        return true;
    };

    jint result = 0;
    bool more = true;  // Kotlin 那邊可能還有請求

    while (true) {
        if (s->cancel.load()) {
            reset_all(kErrCancelled);
            result = kErrCancelled;
            break;
        }

        // 1. 等待中的看看能不能開始了；再補滿空格
        bool short_of_space = false;
        for (int i = 0; i < n_slots; i++) {
            Slot & sl = slots[(size_t) i];
            if (sl.state == Slot::WAITING) try_start(i);
            short_of_space = short_of_space || sl.wait_space;
        }
        // 上一輪說沒有請求了也還是每一輪問一次：可能有新的請求剛排進來
        more = true;
        for (int i = 0; i < n_slots && more && !short_of_space; i++) {
            Slot & sl = slots[(size_t) i];
            if (sl.state != Slot::FREE) continue;
            more = admit(i);
            short_of_space = sl.wait_space;
        }

        const int active = n_running();
        if (active == 0) {
            bool waiting = false;
            for (const Slot & sl : slots) waiting = waiting || sl.state == Slot::WAITING;
            // 沒有進行中的請求時，try_start 一定會讓等待中的開始（或以錯誤結束），下一輪就會處理
            if (waiting) continue;
            if (!more) break;
            continue;
        }
        stat_max_active = std::max<int64_t>(stat_max_active, active);

        // 2. 組這一趟的批次：先放各格已取樣的 token，剩下的空間分給還在讀提示的格子
        batch.clear();
        int room = kBatchSize;
        for (int i = 0; i < n_slots; i++) {
            Slot & sl = slots[(size_t) i];
            sl.i_batch = -1;
            sl.prompt_ended = false;
            if (sl.state != Slot::GENERATE) continue;
            sl.i_batch = batch.add(sl.pending, sl.pos, seq_of(i), true);
            sl.pos++;
            room--;
            stat_gen++;
        }
        const int batch_gen = kBatchSize - room;
        for (int i = 0; i < n_slots && room > 0; i++) {
            Slot & sl = slots[(size_t) i];
            if (sl.state == Slot::PREFIX) {
                // 共同開頭算進序列 0（保管處），不用取 logits
                while (room > 0 && sl.n_done < sl.prefix_len) {
                    batch.add(sl.prompt[sl.n_done], sl.pos, 0, false);
                    sl.n_done++;
                    sl.pos++;
                    room--;
                    stat_prompt++;
                }
                continue;
            }
            if (sl.state != Slot::PROMPT) continue;
            while (room > 0 && sl.n_done < sl.prompt.size()) {
                const bool last = sl.n_done + 1 == sl.prompt.size();
                const int32_t idx = batch.add(sl.prompt[sl.n_done], sl.pos, seq_of(i), last);
                if (last) {
                    sl.i_batch = idx;
                    sl.prompt_ended = true;
                }
                sl.n_done++;
                sl.pos++;
                room--;
                stat_prompt++;
            }
        }

        // 3. 解碼
        const int64_t t0 = now_us();
        const int32_t rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        const int64_t took = now_us() - t0;
        stat_decode_us += took;
        stat_calls++;
        if (rc != 0) {
            if (s->cancel.load()) {
                reset_all(kErrCancelled);
                result = kErrCancelled;
            } else {
                LOGE("解碼失敗（%d）", (int) rc);
                reset_all(kErrDecode);
                result = kErrDecode;
            }
            break;
        }

        // 這次解碼已經換成新的執行緒池，舊的可以放掉了
        if (!s->old_pools.empty()) {
            const PoolApi pools = PoolApi::get();
            for (auto * p : s->old_pools) if (pools.destroy) pools.destroy(p);
            s->old_pools.clear();
        }
        report_hint(s, took, room == kBatchSize - batch_gen ? batch_gen : 0);

        // 4. 保管處建好了：建立它的請求自己也共用過去，接著讀提示剩下的部分
        for (int i = 0; i < n_slots; i++) {
            Slot & sl = slots[(size_t) i];
            if (sl.state == Slot::PREFIX && sl.n_done == sl.prefix_len) {
                s->holder.assign(sl.prompt.begin(), sl.prompt.begin() + (long) sl.prefix_len);
                llama_memory_seq_cp(mem, 0, seq_of(i), -1, -1);
                sl.state = Slot::PROMPT;
            } else if (sl.prompt_ended) {
                sl.state = Slot::GENERATE;
            }
        }

        // 5. 每一格取樣下一個 token
        for (int i = 0; i < n_slots; i++) {
            Slot & sl = slots[(size_t) i];
            if (sl.state != Slot::GENERATE || sl.i_batch < 0) continue;

            const llama_token tok = common_sampler_sample(sl.sampler, s->ctx, sl.i_batch);
            common_sampler_accept(sl.sampler, tok, true);

            // 其他控制 token（例如 PLaMo 的 <|plamo:tag|>）代表譯文已經結束；轉成文字會是空字串，所以直接停
            if (llama_vocab_is_eog(vocab, tok) || (llama_vocab_get_attr(vocab, tok) & LLAMA_TOKEN_ATTR_CONTROL)) {
                finish(i, sl.generated);
                continue;
            }

            // 一個 token 可能只是半個 UTF-8 字元；Kotlin 端會累積位元組後再解碼
            const std::string piece = common_token_to_piece(s->ctx, tok, /*special*/ false);
            sl.generated++;
            jbyteArray bytes = to_bytes(env, piece);
            const jboolean keep_going = env->CallBooleanMethod(callback, m_token, (jint) i, bytes);
            env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                finish(i, kErrCallback);
                continue;
            }
            if (keep_going != JNI_TRUE || sl.generated >= sl.budget || sl.pos >= s->n_ctx) {
                finish(i, sl.generated);
                continue;
            }
            sl.pending = tok;
        }
    }

    // 翻完了就讓執行緒睡著：不暫停的話，它們會忙等一陣子，白白耗電、和收音搶處理器
    if (s->pool) {
        const PoolApi pools = PoolApi::get();
        if (pools.pause) pools.pause(s->pool);
    }

    // 只留保管處的前綴，其他序列都清掉
    for (int i = 0; i < n_slots; i++) llama_memory_seq_rm(mem, seq_of(i), -1, -1);

    if (jstats && env->GetArrayLength(jstats) >= kStatsSize) {
        const jlong stats[kStatsSize] = {
            (jlong) stat_prompt, (jlong) stat_gen, (jlong) stat_calls,
            (jlong) stat_decode_us, (jlong) (now_us() - t_start), (jlong) stat_max_active,
        };
        env->SetLongArrayRegion(jstats, 0, kStatsSize, stats);
    }
    return result;
}

}  // extern "C"
