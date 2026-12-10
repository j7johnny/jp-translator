// v0.9：用真正的提示產生文字（翻譯測試用）。和正式版 llama_jni.cpp 同樣的做法：
// common_tokenize（add_special、parse_special 都開，模板已經含 BOS 時去掉重複的）、common_sampler（同樣的參數）、
// 遇到 EOG 或控制 token 停止、common_token_to_piece（special=false）。
// 另外照正式版 Prompts.localStop：譯文後面空一行（\n\n）就提早停（小模型常在後面加說明）。
// 沒有 JNI，電腦上也能編譯來驗證（probe/host-test/）。
#pragma once

#include "common.h"
#include "llama.h"
#include "sampling.h"

#include <chrono>
#include <string>
#include <vector>

struct GenParams {
    int max_tokens = 128;
    float temp = 0.0f;
    int top_k = 1;
    float top_p = 1.0f;
    float min_p = 0.0f;
    float repeat_penalty = 1.0f;
    uint32_t seed = 1234;
    bool stop_on_blank_line = true;
};

struct GenResult {
    bool ok = false;
    std::string error;
    std::string text;
    int prompt_tokens = 0;
    int gen_tokens = 0;
    double prefill_s = 0;  // 讀入提示（到可以取樣第一個字）
    double ttft_s = 0;     // 開始到第一個字（含取樣）
    double gen_s = 0;      // 第一個字之後到結束
    double total_s = 0;
    std::string stop;      // eog／control／blank_line／max_tokens／ctx_full
};

inline double gen_now() {
    return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

// 空一行就算翻完（跳過 <think>…</think>）
inline bool gen_blank_line(const std::string & text) {
    size_t from = 0;
    const size_t think_end = text.rfind("</think>");
    if (think_end != std::string::npos) from = think_end + 8;
    else if (text.find("<think>") != std::string::npos) return false;  // 還在思考
    size_t i = from;
    while (i < text.size() && (text[i] == ' ' || text[i] == '\n' || text[i] == '\r' || text[i] == '\t')) i++;
    return text.find("\n\n", i) != std::string::npos;
}

inline GenResult gen_run(llama_context * ctx, int n_batch, const std::string & prompt, const GenParams & gp) {
    GenResult r;
    llama_model * model = const_cast<llama_model *>(llama_get_model(ctx));
    const llama_vocab * vocab = llama_model_get_vocab(model);
    llama_memory_clear(llama_get_memory(ctx), true);

    std::vector<llama_token> toks = common_tokenize(ctx, prompt, /*add_special*/ true, /*parse_special*/ true);
    const llama_token bos = llama_vocab_bos(vocab);
    if (toks.size() >= 2 && toks[0] == bos && toks[1] == bos) toks.erase(toks.begin());
    r.prompt_tokens = (int) toks.size();
    const int n_ctx = (int) llama_n_ctx(ctx);
    if (toks.empty()) { r.error = "提示是空的"; return r; }
    if ((int) toks.size() + gp.max_tokens > n_ctx) { r.error = "提示太長（" + std::to_string(toks.size()) + " tokens）"; return r; }

    common_params_sampling sp;
    sp.temp = gp.temp;
    sp.top_k = gp.top_k;
    sp.top_p = gp.top_p;
    sp.min_p = gp.min_p;
    sp.penalty_repeat = gp.repeat_penalty;
    sp.penalty_last_n = 64;
    sp.seed = gp.seed;
    common_sampler * smpl = common_sampler_init(model, sp);
    if (!smpl) { r.error = "無法建立取樣器"; return r; }

    const double t0 = gen_now();
    common_batch batch(ctx);
    int pos = 0;
    int last_idx = 0;
    for (size_t i = 0; i < toks.size(); i += (size_t) n_batch) {
        const size_t n = std::min(toks.size() - i, (size_t) n_batch);
        batch.clear();
        for (size_t j = 0; j < n; j++) batch.add(toks[i + j], pos++, 0, i + j == toks.size() - 1);
        const int rc = llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (rc != 0) {
            r.error = "讀入提示時解碼失敗（" + std::to_string(rc) + "）";
            common_sampler_free(smpl);
            return r;
        }
        last_idx = (int) n - 1;
    }
    llama_synchronize(ctx);
    r.prefill_s = gen_now() - t0;

    llama_token tok = common_sampler_sample(smpl, ctx, last_idx);
    common_sampler_accept(smpl, tok, true);
    r.ttft_s = gen_now() - t0;
    const double t1 = gen_now();
    r.stop = "max_tokens";
    while (true) {
        if (llama_vocab_is_eog(vocab, tok)) { r.stop = "eog"; break; }
        if (llama_vocab_get_attr(vocab, tok) & LLAMA_TOKEN_ATTR_CONTROL) { r.stop = "control"; break; }
        r.text += common_token_to_piece(ctx, tok, /*special*/ false);
        r.gen_tokens++;
        if (gp.stop_on_blank_line && gen_blank_line(r.text)) { r.stop = "blank_line"; break; }
        if (r.gen_tokens >= gp.max_tokens) break;
        if (pos >= n_ctx) { r.stop = "ctx_full"; break; }
        batch.clear();
        batch.add(tok, pos++, 0, true);
        const int rc = llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (rc != 0) {
            r.error = "生成時解碼失敗（" + std::to_string(rc) + "）";
            common_sampler_free(smpl);
            return r;
        }
        tok = common_sampler_sample(smpl, ctx, 0);
        common_sampler_accept(smpl, tok, true);
    }
    r.gen_s = gen_now() - t1;
    r.total_s = gen_now() - t0;
    common_sampler_free(smpl);
    r.ok = true;
    return r;
}
