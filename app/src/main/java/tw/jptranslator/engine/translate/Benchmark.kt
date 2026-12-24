package tw.jptranslator.engine.translate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Settings
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.llm.LlmPerf

/** 測速的一列：用 [threads] 條執行緒、同時翻 [parallel] 句的結果。 */
data class BenchRow(val threads: Int, val parallel: Int, val perf: LlmPerf? = null, val error: String? = null) {
    /** 每秒產生幾個 token（所有同時在翻的句子加起來）。 */
    val speed: Double get() = perf?.genPerSec ?: 0.0
}

/**
 * 整頁翻譯（相機、螢幕：一次 [sentences] 句）的 CPU 和 NPU 比較。CPU 用測出來最快的組合、同時翻好幾句；NPU 一句一句翻。
 * 兩邊輪流各跑 [ROUNDS] 次取平均（手機越跑越熱，輪流跑才公平）。
 */
data class PageCompare(
    val sentences: Int,
    val threads: Int,
    val parallel: Int,
    /** 整頁翻完、第一句翻好各要幾毫秒。 */
    val cpuMs: Long = 0,
    val cpuFirstMs: Long = 0,
    val npuMs: Long = 0,
    val npuFirstMs: Long = 0,
    val error: String? = null,
) {
    /** 相機、螢幕用哪一個比較好：整頁快一成以上的那個；差不多就照建議組合。 */
    val winner: LlmDevice? get() = when {
        error != null || cpuMs <= 0 || npuMs <= 0 -> null
        npuMs < cpuMs * 0.9 -> LlmDevice.NPU
        cpuMs < npuMs * 0.9 -> LlmDevice.CPU
        else -> Recommended.llmDevice(UseCase.SCREEN)
    }

    companion object {
        const val ROUNDS = 2
    }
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
    /** 正在比較 CPU 和 NPU（最後一步）。 */
    val comparing: Boolean = false,
    val page: PageCompare? = null,
    /** 「SenseVoice NPU 版」實測的結果，和它一起載入之後翻譯還能不能在 NPU 上跑（只在有 NPU 的版本）。 */
    val asrCheck: String? = null,
    val together: String? = null,
    /** NPU 有失敗時的系統記錄（只放進複製的報告）。 */
    val log: String = "",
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
        page?.let { p ->
            appendLine("整頁 ${p.sentences} 句（相機、螢幕翻譯）：")
            if (p.error != null) {
                appendLine("NPU 不能比較：${p.error}")
            } else {
                appendLine("CPU（執行緒 ${p.threads}・同時 ${p.parallel} 句）：整頁 ${Benchmark.sec(p.cpuMs)}，第一句 ${Benchmark.sec(p.cpuFirstMs)}")
                appendLine("NPU（一次 1 句）：整頁 ${Benchmark.sec(p.npuMs)}，第一句 ${Benchmark.sec(p.npuFirstMs)}")
                appendLine("相機、螢幕建議用：${p.winner?.label}")
            }
        }
        asrCheck?.let { appendLine("SenseVoice NPU 版：$it") }
        together?.let { appendLine("翻譯和語音都載入後：$it") }
        if (log.isNotBlank()) appendLine("── NPU 相關記錄 ──\n$log")
        if (systemInfo.isNotBlank()) appendLine(systemInfo.trim())
    }
}

/**
 * 在這支手機上實測本地翻譯模型：試幾種「執行緒數 × 同時翻幾句」的組合，找出最快的。
 * 每支手機的核心配置不同，最快的組合要實際跑過才知道。
 * 執行緒數、同時翻幾句只對 CPU 有用，所以這些組合一律在 CPU 上測；最後再用最快的 CPU 組合和 NPU 比翻整頁（[PageCompare]）。
 */
class Benchmark(
    private val scope: CoroutineScope,
    private val translator: TranslationService,
    private val settings: SettingsStore,
    /** 這個版本有 NPU 執行環境：最後加測 CPU 和 NPU 翻整頁的比較。 */
    private val npuBundled: Boolean = false,
    /** NPU 翻譯最近一次失敗的原因。 */
    private val npuError: () -> String? = { null },
    /** 實測 SenseVoice NPU 版（AsrEngine.checkAccel）；還沒下載時是 null。 */
    private val asrCheck: suspend () -> String? = { null },
    /** 這個 App 最近和 NPU 有關的 logcat。 */
    private val npuLog: () -> String = { "" },
    private val systemInfo: () -> String = { "" },
) {
    private val _state = MutableStateFlow(BenchState())
    val state: StateFlow<BenchState> = _state.asStateFlow()

    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        val model = translator.localModel(UseCase.SCREEN, Lang.JA)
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
                        combo.copy(perf = translator.benchmark(combo.threads, combo.parallel, LlmDevice.CPU))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        combo.copy(error = e.message ?: e.javaClass.simpleName)
                    }
                    _state.update { it.copy(rows = it.rows + row) }
                }
                val best = _state.value.best
                if (npuBundled && best != null) {
                    _state.update { it.copy(current = null, comparing = true) }
                    val page = comparePage(best)
                    _state.update { it.copy(page = page) }
                    val asr = asrCheck()
                    _state.update { it.copy(asrCheck = asr ?: "還沒下載，沒有測") }
                    // 語音也佔用 NPU 之後，翻譯還能不能在 NPU 上跑（對話、即時字幕就是這樣用）
                    if (asr != null && page.error == null) {
                        val t = try {
                            val p = translator.benchmark(best.threads, 1, LlmDevice.AUTO)
                            if (p.device == LlmDevice.NPU) "翻譯在 NPU 上正常，整頁 ${sec(p.wallMs)}" +
                                if (p.wallMs > page.npuMs * 1.5) "（互搶、變慢：用 NPU 版語音時，翻譯會自動改用 CPU）" else "" else "翻譯退到 CPU（${npuError() ?: "原因不明"}）"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            "翻譯失敗：${e.message ?: e}（${npuError() ?: ""}）"
                        }
                        _state.update { it.copy(together = t) }
                    }
                    val st = _state.value
                    val bad = page.error != null || st.together?.contains("正常") == false || asr?.contains("失敗") == true
                    if (bad) _state.update { it.copy(log = npuLog()) }
                }
            } finally {
                _state.update { it.copy(running = false, current = null, comparing = false, systemInfo = systemInfo()) }
            }
        }
    }

    private suspend fun comparePage(best: BenchRow): PageCompare {
        val base = PageCompare(TranslationService.BENCH_TEXTS.size, best.threads, best.parallel)
        return try {
            val cpu = ArrayList<LlmPerf>()
            val npu = ArrayList<LlmPerf>()
            repeat(PageCompare.ROUNDS) {
                cpu += translator.benchmark(best.threads, best.parallel, LlmDevice.CPU)
                npu += translator.benchmark(best.threads, 1, LlmDevice.AUTO)
                if (npu.last().device != LlmDevice.NPU) return base.copy(error = npuError() ?: "這個模型在 NPU 上載入失敗")
            }
            fun avg(l: List<LlmPerf>, f: (LlmPerf) -> Long) = l.sumOf(f) / l.size
            base.copy(
                cpuMs = avg(cpu) { it.wallMs }, cpuFirstMs = avg(cpu) { it.firstDoneMs },
                npuMs = avg(npu) { it.wallMs }, npuFirstMs = avg(npu) { it.firstDoneMs },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            base.copy(error = listOfNotNull(e.message ?: e.javaClass.simpleName, npuError()).joinToString("；"))
        }
    }

    /** 停止測速（正在跑的那一組跑完才會停）。 */
    fun cancel() {
        job?.cancel()
    }

    /** 把設定改成測出來最快的組合；有比較 CPU 和 NPU 的話，相機、螢幕也改用比較快的那個。 */
    fun applyBest() {
        val st = _state.value
        val best = st.best ?: return
        settings.update { applied(it, best, st.page?.winner) }
    }

    companion object {
        /** 套用之後的設定。[winner] 是 null（沒有比較、或 NPU 不能用）時不動相機、螢幕的執行位置。 */
        fun applied(s: Settings, best: BenchRow, winner: LlmDevice?): Settings {
            val base = s.copy(llmThreads = best.threads, llmParallel = best.parallel)
            if (winner == null) return base
            return listOf(UseCase.CAMERA, UseCase.SCREEN).fold(base) { acc, u ->
                // 和建議組合一樣就不用指定
                acc.withDevice(u, winner.takeIf { it != Recommended.llmDevice(u) })
            }
        }

        fun sec(ms: Long): String = "%.1f 秒".format(ms / 1000.0)

        /** 要測的組合：[cores] 是這支手機的核心數。 */
        fun combos(cores: Int): List<BenchRow> {
            val threads = listOf(4, 6, 8).filter { it <= cores.coerceAtLeast(4) }
            return threads.flatMap { t -> listOf(1, 4, 8).map { p -> BenchRow(t, p) } }
        }
    }
}
