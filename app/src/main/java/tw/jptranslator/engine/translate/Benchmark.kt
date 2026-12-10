package tw.jptranslator.engine.translate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.jptranslator.models.UseCase
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.engine.llm.LlmPerf

/** 測速的一列：用 [threads] 條執行緒、同時翻 [parallel] 句的結果。 */
data class BenchRow(val threads: Int, val parallel: Int, val perf: LlmPerf? = null, val error: String? = null) {
    /** 每秒產生幾個 token（所有同時在翻的句子加起來）。 */
    val speed: Double get() = perf?.genPerSec ?: 0.0
}

data class BenchState(
    val running: Boolean = false,
    val model: String = "",
    val rows: List<BenchRow> = emptyList(),
    /** 正在測的組合。 */
    val current: BenchRow? = null,
    val total: Int = 0,
    val error: String? = null,
    val systemInfo: String = "",
) {
    val best: BenchRow? get() = rows.filter { it.perf != null }.maxByOrNull { it.speed }

    /** 一句一句翻（同時 1 句）裡最快的，用來算「快了幾倍」。 */
    val bestSingle: BenchRow? get() = rows.filter { it.perf != null && it.parallel == 1 }.maxByOrNull { it.speed }

    /** 可以複製給開發者看的文字報告。 */
    fun report(): String = buildString {
        appendLine("旅日翻譯 本地模型測速")
        appendLine("模型：$model")
        for (r in rows) {
            val p = r.perf
            if (p == null) {
                appendLine("執行緒 ${r.threads}・同時 ${r.parallel} 句：失敗（${r.error.orEmpty()}）")
            } else {
                appendLine(
                    "執行緒 ${r.threads}・同時 ${r.parallel} 句：產生 ${"%.1f".format(p.genPerSec)} tok/s" +
                        "（含讀提示 ${"%.1f".format(p.tokensPerSec)} tok/s；${p.requests} 句 ${"%.1f".format(p.wallMs / 1000.0)} 秒，" +
                        "提示 ${p.promptTokens}／產生 ${p.genTokens} tokens，解碼 ${p.decodeCalls} 次）",
                )
            }
        }
        best?.let { appendLine("最快：執行緒 ${it.threads}・同時 ${it.parallel} 句") }
        if (systemInfo.isNotBlank()) appendLine(systemInfo.trim())
    }
}

/**
 * 在這支手機上實測本地翻譯模型：試幾種「執行緒數 × 同時翻幾句」的組合，找出最快的。
 * 每支手機的核心配置不同，最快的組合要實際跑過才知道。
 */
class Benchmark(
    private val scope: CoroutineScope,
    private val translator: TranslationService,
    private val settings: SettingsStore,
    private val systemInfo: () -> String = { "" },
) {
    private val _state = MutableStateFlow(BenchState())
    val state: StateFlow<BenchState> = _state.asStateFlow()

    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        val model = translator.localModel(UseCase.CONVERSATION)
        if (model == null) {
            _state.value = BenchState(error = "還沒有下載本地翻譯模型")
            return
        }
        val combos = combos(Runtime.getRuntime().availableProcessors())
        _state.value = BenchState(running = true, model = model.name, total = combos.size)
        job = scope.launch {
            try {
                for (combo in combos) {
                    _state.update { it.copy(current = combo) }
                    val row = try {
                        combo.copy(perf = translator.benchmark(combo.threads, combo.parallel))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        combo.copy(error = e.message ?: e.javaClass.simpleName)
                    }
                    _state.update { it.copy(rows = it.rows + row) }
                }
            } finally {
                _state.update { it.copy(running = false, current = null, systemInfo = systemInfo()) }
            }
        }
    }

    /** 停止測速（正在跑的那一組跑完才會停）。 */
    fun cancel() {
        job?.cancel()
    }

    /** 把設定改成測出來最快的組合。 */
    fun applyBest() {
        val best = _state.value.best ?: return
        settings.update { it.copy(llmThreads = best.threads, llmParallel = best.parallel) }
    }

    companion object {
        /** 要測的組合：[cores] 是這支手機的核心數。 */
        fun combos(cores: Int): List<BenchRow> {
            val threads = listOf(4, 6, 8).filter { it <= cores.coerceAtLeast(4) }
            return threads.flatMap { t -> listOf(1, 4, 8).map { p -> BenchRow(t, p) } }
        }
    }
}
