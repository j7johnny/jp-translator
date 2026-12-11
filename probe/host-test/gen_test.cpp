// 電腦上驗證探測 App 的文字生成（probe/src/main/cpp/gen.h）與提示格式（TranslateSet.kt 產生的 prompts.tsv）。
// 用法：gen_test <model.gguf> <STYLE> <prompts.tsv> [threads]
#include "../src/main/cpp/gen.h"

#include <cstdio>
#include <fstream>
#include <sstream>

static std::string unescape(const std::string & s) {
    std::string o;
    for (size_t i = 0; i < s.size(); i++) {
        if (s[i] == '\\' && i + 1 < s.size()) {
            char c = s[++i];
            o += c == 'n' ? '\n' : c == 't' ? '\t' : c;
        } else o += s[i];
    }
    return o;
}

int main(int argc, char ** argv) {
    if (argc < 4) { fprintf(stderr, "usage: gen_test model.gguf STYLE prompts.tsv [threads]\n"); return 1; }
    const int threads = argc > 4 ? atoi(argv[4]) : 4;
    llama_log_set([](ggml_log_level l, const char * t, void *) { if (l >= GGML_LOG_LEVEL_ERROR) fputs(t, stderr); }, nullptr);
    llama_backend_init();
    llama_model_params mp = llama_model_default_params();
    llama_model * model = llama_model_load_from_file(argv[1], mp);
    if (!model) { fprintf(stderr, "load failed\n"); return 1; }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = 2048; cp.n_batch = 512; cp.n_ubatch = 512; cp.n_seq_max = 1; cp.n_threads = threads; cp.n_threads_batch = threads;
    llama_context * ctx = llama_init_from_model(model, cp);
    char desc[256]; llama_model_desc(model, desc, sizeof desc);
    printf("model %s\n", desc);
    std::ifstream f(argv[3]);
    std::string line;
    GenParams gp;  // greedy，和探測 App 一樣
    while (std::getline(f, line)) {
        std::stringstream ss(line);
        std::string style, from, text, prompt;
        std::getline(ss, style, '\t'); std::getline(ss, from, '\t'); std::getline(ss, text, '\t'); std::getline(ss, prompt);
        if (style != argv[2]) continue;
        GenResult r = gen_run(ctx, 512, unescape(prompt), gp);
        if (!r.ok) { printf("FAIL %s | %s\n", r.error.c_str(), text.c_str()); continue; }
        std::string out = r.text; for (auto & c : out) if (c == '\n') c = ' ';
        printf("%.2fs ttft %.2fs p%d g%d [%s] %s -> %s\n", r.total_s, r.ttft_s, r.prompt_tokens, r.gen_tokens, r.stop.c_str(), text.c_str(), out.c_str());
    }
    llama_free(ctx); llama_model_free(model);
    return 0;
}
