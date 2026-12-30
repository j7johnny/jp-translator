package tw.jptranslator.engine.npu

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.NpuCheckState
import java.util.Locale

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試（測試裡換成假的 [NpuCheckEnv]、[NpuCheckStore]）。

/** 在哪裡算。 */
enum class NpuWhere(val label: String) { NPU("NPU"), CPU("CPU") }

/** 檢測裡的三種用法：各自用「那一種功能實際會用的翻譯模型」來測（組合不同，模型可能不一樣）。 */
enum class NpuUse {
    /** 翻譯頁打字（項目 2、3）。 */
    TEXT,

    /** 相機、螢幕（項目 4）。 */
    VISION,

    /** 翻譯頁用說的、字幕、影片（項目 5）。 */
    SPEECH,
}

/** 晶片。[supported] 是 false 時 [problem] 寫原因（給所有人看的一句話）。 */
data class NpuChip(val name: String, val supported: Boolean, val problem: String = "")

/** 一個翻譯模型（[name] 只會出現在專業模式的詳細資訊裡）。 */
data class NpuModel(val id: String, val name: String)

/**
 * 載入的結果。[where]：實際放在哪裡；null 是沒有載入成功。
 * [problem]：給所有人看的原因；[raw]：程式回報的原始錯誤（只進詳細資訊）。
 * [driver]：失敗的是 NPU 的執行環境本身（驅動啟動不了），不是這個模型——算在項目 1。
 */
data class NpuLoad(val where: NpuWhere?, val problem: String = "", val raw: String = "", val driver: Boolean = false)

/** 一句譯文，和它實際在哪裡算的。 */
data class NpuText(val text: String, val where: NpuWhere)

/**
 * 內建測試圖辨識的結果：[texts] 是要翻的每一塊字；[accuracy] 是和圖上原本寫的比對的正確率（0～1）；
 * [engine] 是用哪個引擎、在哪裡算（詳細資訊用）；[misread] 是讀錯的（「原本 → 讀成」）。
 * [builtIn]：沒下載文字辨識模型，用的是手機內建的文字辨識。它在這張測試圖上本來能讀對多少沒有標準，
 * 所以不拿固定的正確率當門檻，只看「一邊翻譯一邊辨識」有沒有讓它變差。
 */
data class NpuPage(
    val texts: List<String>,
    val accuracy: Float,
    val engine: String = "",
    val misread: List<String> = emptyList(),
    val builtIn: Boolean = false,
)

/** 一段內建的錄音：多長、裡面應該聽得到哪幾段字（見 [NpuJudge.heardScore]）。 */
data class NpuClip(val name: String, val audioMs: Long, val anchors: List<String>)

/**
 * 檢測要用到的手機和引擎：真的實作是 [NpuCheckDevice]（接翻譯、文字辨識、語音辨識），單元測試用假的。
 * 除了 [busy] 以外都不能卡住呼叫的執行緒太久；會花時間的都是 suspend，被取消時要儘快結束。
 */
interface NpuCheckEnv {
    /** 量時間用的時鐘（毫秒，只會往前）。 */
    fun now(): Long

    /** 電量（0～100）；讀不到是 null。 */
    fun batteryPercent(): Int?

    /** 正在處理影片（影片轉字幕會把語音辨識和翻譯用滿）。 */
    fun videoRunning(): Boolean

    /** 其他現在不能檢測的原因（螢幕翻譯、即時字幕正在執行…），每個一句話。 */
    fun obstacles(): List<String>

    /** 項目 1：是不是支援的晶片、這個版本有沒有 NPU 的執行環境。 */
    fun chip(): NpuChip

    /** [use] 實際會用的翻譯模型；還沒下載是 null。 */
    fun model(use: NpuUse): NpuModel?

    /**
     * 項目 4（[NpuItem.VISION]）、5（[NpuItem.SPEECH]）缺什麼而不能測（「還沒下載語音辨識模型」）；可以測是 null。
     * 沒下載文字辨識模型不算缺：相機、螢幕平常就會用手機內建的文字辨識，檢測也用它來測。
     */
    fun missing(item: NpuItem): String?

    /** 項目 3 固定要翻的句子。 */
    fun sentences(): List<String>

    /** 把 [model] 載入到 [where]（只能放那裡：放不上去就是失敗，不能偷偷改放別的地方）。已經載入就馬上回來。 */
    suspend fun load(model: NpuModel, where: NpuWhere): NpuLoad

    /** 用 [where] 上的 [model] 把一句日文翻成中文；失敗丟例外。 */
    suspend fun translate(model: NpuModel, where: NpuWhere, text: String, use: NpuUse): NpuText

    /** 在 CPU 上辨識內建的測試圖（相機、螢幕實際用的那個文字辨識引擎）。 */
    suspend fun readTestImage(): NpuPage

    /** 內建的日文錄音。 */
    fun clips(): List<NpuClip>

    /** 在 CPU 上辨識一段錄音（字幕實際用的那個語音辨識模型），回傳聽出的字；什麼都沒聽到是空字串。 */
    suspend fun transcribe(clip: NpuClip): String

    /** 放幾條一直在算的執行緒，假裝手機同時在忙；關掉就停。 */
    fun busy(): AutoCloseable

    /** 檢測結束（或取消）：把檢測載入的模型放掉，之後各功能照設定重新載入到該在的地方。 */
    suspend fun restore()
}

/** 存在設定裡的那幾樣（`settings.npuCheck`、`npuVisionOk`、`npuSpeechOk`、`npuCheckReport`、`npuEnabled`）。 */
data class NpuSaved(
    val state: NpuCheckState = NpuCheckState.NONE,
    val visionOk: Boolean = true,
    val speechOk: Boolean = true,
    val report: String = "",
    val enabled: Boolean = false,
)

/**
 * 結果存哪裡，以及「正在跑第幾項」的記號。
 * 記號要**馬上寫到磁碟上**（[markRunning] 回來時就已經寫好）：NPU 的驅動把整個 App 弄掛時，來不及做任何事。
 */
interface NpuCheckStore {
    /** 上次留下來的記號（檢測到一半 App 被關掉）；沒有是 null。 */
    fun running(): Int?
    fun markRunning(number: Int)
    fun clearRunning()
    fun load(): NpuSaved
    fun save(saved: NpuSaved)
}

/** 現在不能開始檢測的一個原因。 */
data class NpuBlocker(val kind: Kind, val text: String) {
    enum class Kind { NO_MODEL, BATTERY, VIDEO, OTHER }
}

/** 檢測進行中：五個項目各自的狀態，和現在這一項做到哪裡。 */
data class NpuProgress(val items: List<NpuItemResult>, val step: String = "")

/**
 * NPU 檢測（設計規格 S10）：照順序跑五個項目，決定這支手機能不能、值不值得把翻譯放到 NPU 上。
 *
 * 保護：
 *  - 開始時先把 NPU 的總開關關掉，結束才照結果決定（原本開著而且又通過了才恢復）：檢測期間、或檢測到一半出事，都不會有功能用到 NPU。
 *  - 每一項開始前把「正在跑第幾項」寫進 [store]，正常結束才清掉。下次建立這個物件時發現還在（[recover]）：
 *    上次是檢測到一半 App 被關掉 → 結果記成 [NpuCheckState.INTERRUPTED]，鎖住，可以再試。
 *  - 每一步都有時間上限（[NpuLimits]）：超過就算這一項沒過，之後和 NPU 有關的也不再試，不會卡在某一項。
 *  - 取消：設定恢復成檢測前的樣子（上一次的結果還在）。
 */
class NpuCheck(
    private val env: NpuCheckEnv,
    private val store: NpuCheckStore,
    private val scope: CoroutineScope,
    private val limits: NpuLimits = NpuLimits(),
    /** App 的版本（寫進報告）。 */
    private val version: String = "",
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private val _progress = MutableStateFlow<NpuProgress?>(null)

    /** 檢測進行中的進度；沒有在跑是 null。結果跑完之後從設定讀（[NpuCheckReport.decode]）。 */
    val progress: StateFlow<NpuProgress?> = _progress.asStateFlow()

    private var job: Job? = null

    init {
        recover()
    }

    val running: Boolean get() = _progress.value != null

    /** 檢測進行中，其他翻譯功能要顯示的說明；沒有在檢測是 null（和 VideoSubtitleBus.busyMessage 同樣的用法）。 */
    fun busyMessage(): String? = if (running) BUSY_MESSAGE else null

    /** 上次檢測到一半 App 被關掉：記成「中斷」並鎖住。 */
    private fun recover() {
        val number = store.running() ?: return
        val before = store.load()
        val report = NpuCheckReport(
            at = wallClock(), version = version, chip = NpuCheckReport.decode(before.report)?.chip.orEmpty(),
            state = NpuCheckState.INTERRUPTED, interruptedAt = number,
        )
        store.save(NpuSaved(NpuCheckState.INTERRUPTED, visionOk = false, speechOk = false, report = report.encode(), enabled = false))
        store.clearRunning()
        AppLog.w(TAG, "上次檢測到一半 App 被關掉了（當時在做：${NpuItem.where(number)}）：NPU 加速維持關閉，可以再檢測一次")
    }

    /** 現在不能開始的原因（空的就是可以開始）。 */
    fun blockers(): List<NpuBlocker> = buildList {
        if (env.model(NpuUse.TEXT) == null) add(NpuBlocker(NpuBlocker.Kind.NO_MODEL, "還沒下載翻譯模型"))
        env.batteryPercent()?.takeIf { it < limits.minBattery }?.let {
            add(NpuBlocker(NpuBlocker.Kind.BATTERY, "電量 $it%，要 ${limits.minBattery}% 以上才能檢測"))
        }
        if (env.videoRunning()) add(NpuBlocker(NpuBlocker.Kind.VIDEO, "正在處理影片，先暫停影片或等它做完"))
        env.obstacles().forEach { add(NpuBlocker(NpuBlocker.Kind.OTHER, it)) }
    }

    /** 這次檢測會略過哪幾項、為什麼（開始之前就先告訴使用者）。 */
    fun willSkip(): Map<NpuItem, String> =
        listOf(NpuItem.VISION, NpuItem.SPEECH).mapNotNull { item -> env.missing(item)?.let { item to it } }.toMap()

    /** 開始檢測。條件不符合時不開始，回傳原因。 */
    fun start(): List<NpuBlocker> {
        if (job?.isActive == true) return emptyList()
        val blocked = blockers()
        if (blocked.isNotEmpty()) return blocked
        // 先公布「進行中」再開始：按鈕按下去畫面就要有反應
        _progress.value = NpuProgress(NpuItem.entries.map { NpuItemResult(it) }, "準備中")
        job = scope.launch {
            try {
                run()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                AppLog.e(TAG, "檢測本身出錯：${t.message ?: t.javaClass.simpleName}", t)
            }
        }
        return emptyList()
    }

    /** 取消（正在跑的那一步一停下來就結束；設定恢復成檢測前的樣子）。 */
    fun cancel() {
        job?.cancel()
    }

    // ── 流程 ─────────────────────────────────────────────────────

    /** 這一項沒過。[note] 給所有人看；[raw] 是原始錯誤，只進詳細資訊。 */
    private class Failed(val note: String, val raw: String = "") : Exception(note)

    /** 這一步超過時間上限。 */
    private class TimedOut(val ms: Long) : Exception("超過 ${ms / 1000} 秒")

    /** 一句翻譯：原文、譯文、花多久、哪裡不正常（正常是 null）。 */
    private class Line(val source: String, val target: String, val ms: Long, val problem: String?, val wrongPlace: Boolean = false)

    /** 一次檢測用的狀態。 */
    private inner class Run(val before: NpuSaved) {
        val items = NpuItem.entries.map { NpuItemResult(it) }.toMutableList()
        var chip = ""

        /** 有一步超過時間上限：NPU 可能卡住了，之後和它有關的都不再試。 */
        var stuck = false

        /** 項目 2 載入時發現是 NPU 的執行環境本身啟動不了（算在項目 1）。 */
        var driver: NpuLoad? = null

        fun set(r: NpuItemResult, step: String = "") {
            items[r.item.ordinal] = r
            _progress.value = NpuProgress(items.toList(), step)
        }

        fun step(text: String) {
            _progress.value = NpuProgress(items.toList(), text)
        }

        fun passed(item: NpuItem) = items[item.ordinal].status == NpuItemStatus.PASSED
    }

    /** 整個跑一遍（等它跑完），回傳結果；結果也已經存進 [store]。被取消時丟 CancellationException。 */
    suspend fun run(): NpuCheckReport {
        val run = Run(store.load())
        // 檢測期間不讓任何功能用 NPU；跑到一半 App 被關掉，下次也是關著的
        store.save(run.before.copy(enabled = false))
        run.step("準備中")
        AppLog.i(TAG, "開始檢測")
        try {
            run.steps()
            return run.finish()
        } catch (c: CancellationException) {
            withContext(NonCancellable) {
                restore()
                store.clearRunning()
                store.save(run.before)
            }
            AppLog.i(TAG, "檢測取消了，設定和上次的結果維持原樣")
            throw c
        } catch (t: Throwable) {
            // 不應該發生（每一項自己會接住錯誤）：當作沒有通過，不要留下「正在跑」的記號
            AppLog.e(TAG, "檢測本身出錯：${t.message ?: t.javaClass.simpleName}", t)
            val at = run.items.firstOrNull { it.status == NpuItemStatus.RUNNING } ?: run.items.firstOrNull { it.status == NpuItemStatus.WAITING } ?: run.items.last()
            run.set(at.copy(status = NpuItemStatus.FAILED, note = "檢測這一項時出錯", detail = at.detail + "原始錯誤：${t.message ?: t.javaClass.simpleName}"))
            return withContext(NonCancellable) { run.finish() }
        } finally {
            _progress.value = null
        }
    }

    /** 把模型放回原位；卡住、出錯都不能讓檢測結束不了。 */
    private suspend fun restore() {
        try {
            withTimeoutOrNull(limits.restoreMs) {
                env.restore()
                true
            } ?: AppLog.w(TAG, "把模型放回原位超過 ${limits.restoreMs / 1000} 秒沒有完成")
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            AppLog.w(TAG, "把模型放回原位時出錯：${t.message ?: t.javaClass.simpleName}")
        }
    }

    private suspend fun Run.steps() {
        // 1. 晶片與驅動
        item(NpuItem.CHIP) { detail ->
            val c = env.chip()
            chip = c.name
            detail += "晶片：${c.name.ifBlank { "不明" }}"
            if (!c.supported) throw Failed(c.problem)
        }
        if (!passed(NpuItem.CHIP)) return

        // 2. 載入：只有這一步真的把模型放上去時，NPU 的執行環境（驅動）才會啟動
        val main = env.model(NpuUse.TEXT)
        item(NpuItem.LOAD) { detail ->
            main ?: throw Failed("還沒下載翻譯模型")
            detail += "翻譯模型：${main.name}"
            val t0 = env.now()
            val load = limited(limits.loadMs) { env.load(main, NpuWhere.NPU) }
            detail += "載入 ${NpuJudge.s(env.now() - t0)}"
            when {
                load.where == NpuWhere.NPU -> Unit
                load.driver -> {
                    driver = load
                    throw Failed(load.problem, load.raw)
                }
                load.where == NpuWhere.CPU -> throw Failed("翻譯模型放不上 NPU，退回 CPU 了", load.raw)
                else -> throw Failed(load.problem.ifBlank { "翻譯模型放不上 NPU" }, load.raw)
            }
        }
        driver?.let { d ->
            // 驅動啟動不了是「這支手機不能用」，不是「這個模型載入失敗」
            val chipResult = items[NpuItem.CHIP.ordinal]
            set(chipResult.copy(status = NpuItemStatus.FAILED, note = d.problem, detail = chipResult.detail + listOfNotNull(d.raw.takeIf { it.isNotBlank() }?.let { "原始錯誤：$it" })))
            set(NpuItemResult(NpuItem.LOAD))
            return
        }
        if (!passed(NpuItem.LOAD) || main == null) return

        // 3. 只翻譯：一句一句翻（翻譯頁的用法），NPU 翻完同樣的句子在 CPU 上再翻一次
        item(NpuItem.TRANSLATE) { detail ->
            val sentences = env.sentences()
            val npu = limited(limits.translateMs) { oneByOne(main, NpuWhere.NPU, sentences, NpuUse.TEXT, NpuItem.TRANSLATE) }
            detail += "NPU：${npu.size} 句 ${NpuJudge.seconds(npu.sumOf { it.ms })}"
            detail += npu.describe()
            npu.broken()?.let { throw it }
            var cpuBad = 0
            val cpuMs = compareOnCpu(detail) {
                step("CPU：載入")
                loadCpu(main)
                val cpu = limited(limits.translateMs) { oneByOne(main, NpuWhere.CPU, sentences, NpuUse.TEXT, NpuItem.TRANSLATE) }
                detail += "CPU：${cpu.size} 句 ${NpuJudge.seconds(cpu.sumOf { it.ms })}"
                detail += cpu.describe()
                cpuBad = cpu.count { it.problem != null }
                cpu.sumOf { it.ms }
            }
            items[NpuItem.TRANSLATE.ordinal].copy(npuMs = npu.sumOf { it.ms }, cpuMs = cpuMs, note = remarks(npu.remark(cpuBad.takeIf { cpuMs > 0 })))
        }
        // NPU 上翻出來的東西不正常：後面兩項不用試了，任何功能都不該用
        if (!passed(NpuItem.TRANSLATE)) return

        // 4. 看圖：辨識 CPU → 翻譯 NPU
        if (!stuck) vision(main)
        // 5. 聽聲音：辨識 CPU → 翻譯 NPU
        if (!stuck) speech(main)
        if (stuck) {
            for (r in items.filter { it.status == NpuItemStatus.WAITING }) {
                set(r.copy(status = NpuItemStatus.FAILED, note = "前一項沒有回應，這一項沒有再試"))
            }
        }
    }

    private suspend fun Run.vision(main: NpuModel) {
        env.missing(NpuItem.VISION)?.let { return skip(NpuItem.VISION, it) }
        item(NpuItem.VISION) { detail ->
            val model = env.model(NpuUse.VISION) ?: main
            detail += "翻譯模型：${model.name}"
            step("載入")
            loadNpu(model)
            // 同時放幾條執行緒假裝手機在忙：實際用的時候 CPU 還要顧鏡頭、播影片、跑遊戲
            val (first, again, lines, wallMs) = env.busy().use {
                step("辨識測試圖")
                val t0 = env.now()
                val first = limited(limits.ocrMs) { env.readTestImage() }
                detail += "文字辨識（${first.engine.ifBlank { "CPU" }}）：${NpuJudge.s(env.now() - t0)}，${first.texts.size} 塊，正確率 ${NpuJudge.percent(first.accuracy)}"
                first.misread.forEach { detail += "　讀錯：$it" }
                if (first.texts.isEmpty()) throw Failed("測試圖上一個字都沒有辨識到")
                step("翻譯 ${first.texts.size} 句，同時繼續辨識")
                // 即時模式實際的樣子：上一格畫面的句子在 NPU 上翻，CPU 同時在辨識下一格
                val (again, lines, wallMs) = limited(limits.pageMs) { pageWhileReading(model, NpuWhere.NPU, first.texts) }
                Vision(first, again, lines, wallMs)
            }
            detail += "NPU：${lines.size} 句 ${NpuJudge.seconds(wallMs)}（同時辨識的那一次正確率 ${NpuJudge.percent(again.accuracy)}）"
            detail += lines.describe()
            // 這一項量的是速度。辨識的正確率、一兩句沒翻好只寫成備註；NPU 上真的跑不起來（大部分譯文不正常、不是在 NPU 上算的）才算沒過
            val accuracy = minOf(first.accuracy, again.accuracy)
            val ocrRemark = when {
                first.builtIn -> {
                    detail += "用的是手機內建的文字辨識：正確率只和它自己比（一邊翻譯時有沒有變差）"
                    if (again.accuracy < first.accuracy * limits.ocrOk) {
                        "一邊翻譯時文字辨識變差了（正確率 ${NpuJudge.percent(first.accuracy)} → ${NpuJudge.percent(again.accuracy)}）"
                    } else {
                        null
                    }
                }
                accuracy < limits.ocrOk -> "測試圖的字沒有全部辨識對（正確率 ${NpuJudge.percent(accuracy)}），量到的時間只供參考"
                else -> null
            }
            lines.broken()?.let { throw it }
            var cpuBad = 0
            val cpuMs = compareOnCpu(detail) {
                step("CPU：載入")
                loadCpu(model)
                step("CPU：翻譯 ${first.texts.size} 句，同時繼續辨識")
                val (_, cpu, ms) = env.busy().use { limited(limits.pageMs) { pageWhileReading(model, NpuWhere.CPU, first.texts) } }
                detail += "CPU：${cpu.size} 句 ${NpuJudge.seconds(ms)}"
                detail += cpu.describe()
                cpuBad = cpu.count { it.problem != null }
                ms
            }
            items[NpuItem.VISION.ordinal].copy(npuMs = wallMs, cpuMs = cpuMs, note = remarks(lines.remark(cpuBad.takeIf { cpuMs > 0 }), ocrRemark))
        }
    }

    private data class Vision(val first: NpuPage, val again: NpuPage, val lines: List<Line>, val wallMs: Long)

    /** 一邊把 [texts] 全部交給 [where] 翻（像相機、螢幕那樣一次全部送出去），一邊再辨識一次測試圖。回傳那次辨識、譯文、翻完花多久。 */
    private suspend fun pageWhileReading(model: NpuModel, where: NpuWhere, texts: List<String>): Triple<NpuPage, List<Line>, Long> = coroutineScope {
        val t0 = env.now()
        val translating = async {
            val lines = texts.map { async { translateLine(model, where, it, NpuUse.VISION) } }.awaitAll()
            lines to env.now() - t0
        }
        val again = env.readTestImage()
        val (lines, ms) = translating.await()
        lines.forEachIndexed { i, l -> log(NpuItem.VISION, where, i, l) }
        Triple(again, lines, ms)
    }

    private suspend fun Run.speech(main: NpuModel) {
        env.missing(NpuItem.SPEECH)?.let { return skip(NpuItem.SPEECH, it) }
        item(NpuItem.SPEECH) { detail ->
            val model = env.model(NpuUse.SPEECH) ?: main
            detail += "翻譯模型：${model.name}"
            step("載入")
            loadNpu(model)
            val clips = env.clips()
            if (clips.isEmpty()) throw Failed("沒有內建的錄音可以測")

            // 先各自單獨跑一次：之後一起跑的時候和它比，才知道有沒有互相拖慢
            step("單獨辨識")
            limited(limits.asrMs) { env.transcribe(clips.first()) } // 暖機（載入語音辨識模型），不算時間
            val aloneMs = ArrayList<Long>()
            val alone = clips.map { clip ->
                val t0 = env.now()
                limited(limits.asrMs) { env.transcribe(clip) }.also { aloneMs += env.now() - t0 }
            }
            val aloneScore = NpuJudge.heardScore(alone.zip(clips) { text, clip -> text to clip.anchors })
            clips.forEachIndexed { i, clip ->
                detail += "${clip.name}（${NpuJudge.seconds(clip.audioMs)}）單獨辨識 ${NpuJudge.s(aloneMs[i])}：${alone[i].ifBlank { "（沒有聽到）" }}"
                AppLog.i(TAG, "聽聲音・單獨辨識 ${clip.name}：${AppLog.text(alone[i])}・${NpuJudge.s(aloneMs[i])}")
            }
            detail += "單獨辨識聽對 ${NpuJudge.percent(aloneScore)}"
            // 這一項量的是速度：聽對多少、有沒有互相拖慢只寫成備註，不因為這樣就不讓這種用法用 NPU
            val notes = ArrayList<String?>()
            if (aloneScore < limits.heardOk) notes += "語音辨識單獨跑就沒有全部聽對（聽對 ${NpuJudge.percent(aloneScore)}），量到的時間只供參考"
            step("單獨翻譯")
            val translatedAlone: List<Line?> = limited(limits.translateMs) {
                alone.mapIndexed { i, text ->
                    if (text.isBlank()) null else translateLine(model, NpuWhere.NPU, text, NpuUse.SPEECH).also { log(NpuItem.SPEECH, NpuWhere.NPU, i, it) }
                }
            }
            detail += "單獨翻譯（NPU）：${NpuJudge.seconds(translatedAlone.filterNotNull().sumOf { it.ms })}"
            detail += translatedAlone.filterNotNull().describe()
            translatedAlone.filterNotNull().broken()?.let { throw it }

            // 邊聽邊翻：這一句在 CPU 上辨識的同時，上一句在 NPU 上翻（翻譯頁用說的、字幕實際的走法）
            step("邊聽邊翻")
            val live = limited(limits.speechMs) { listenAndTranslate(model, NpuWhere.NPU, clips) }
            val audioMs = clips.sumOf { it.audioMs } * limits.speechRounds
            detail += "邊聽邊翻（NPU）：${live.heard.size} 句、聲音共 ${NpuJudge.seconds(audioMs)}，處理 ${NpuJudge.seconds(live.wallMs)}"
            live.heard.forEachIndexed { i, text ->
                detail += "${i + 1}. 辨識 ${NpuJudge.s(live.asrMs[i])}：${text.ifBlank { "（沒有聽到）" }}" +
                    (live.lines[i]?.let { " → ${it.target}（翻譯 ${NpuJudge.s(it.ms)}${it.problem?.let { p -> "；$p" } ?: ""}）" } ?: "")
            }
            val n = clips.size
            val liveScore = NpuJudge.heardScore(live.heard.mapIndexed { i, text -> text to clips[i % n].anchors })
            if (aloneScore >= limits.heardOk && (liveScore < limits.heardOk || liveScore < aloneScore - limits.heardDrop)) {
                notes += "一邊翻譯一邊聽的時候聽錯比較多（聽對 ${NpuJudge.percent(liveScore)}，單獨聽是 ${NpuJudge.percent(aloneScore)}）"
            }
            live.lines.filterNotNull().broken()?.let { throw it }
            // 第一句的辨識沒有和翻譯重疊、最後一句的翻譯沒有和辨識重疊：不拿來比
            val asrIdx = (1 until live.heard.size)
            val (asrTimes, asrDragged) = NpuJudge.dragged(asrIdx.sumOf { live.asrMs[it] }, asrIdx.sumOf { aloneMs[it % n] }, asrIdx.count(), limits)
            val trIdx = (0 until live.heard.size - 1).filter { live.lines[it] != null && translatedAlone[it % n] != null }
            val (trTimes, trDragged) = NpuJudge.dragged(trIdx.sumOf { live.lines[it]!!.ms }, trIdx.sumOf { translatedAlone[it % n]!!.ms }, trIdx.size, limits)
            detail += String.format(Locale.US, "和單獨跑比：辨識 %.1f 倍、翻譯 %.1f 倍的時間", asrTimes, trTimes)
            if (asrDragged) notes += String.format(Locale.US, "翻譯的時候語音辨識變慢了（花了 %.1f 倍的時間）", asrTimes)
            if (trDragged) notes += String.format(Locale.US, "語音辨識的時候翻譯變慢了（花了 %.1f 倍的時間）", trTimes)
            if (live.wallMs > audioMs * limits.keepUp) {
                notes += "處理得比較慢：${NpuJudge.seconds(audioMs)}的聲音處理了 ${NpuJudge.seconds(live.wallMs)}，即時字幕可能會慢半拍"
            }
            var cpuBad = 0
            val cpuMs = compareOnCpu(detail) {
                step("CPU：載入")
                loadCpu(model)
                step("CPU：邊聽邊翻")
                val cpu = limited(limits.speechMs) { listenAndTranslate(model, NpuWhere.CPU, clips) }
                detail += "邊聽邊翻（CPU）：處理 ${NpuJudge.seconds(cpu.wallMs)}"
                detail += cpu.lines.filterNotNull().describe()
                cpuBad = cpu.lines.filterNotNull().count { it.problem != null }
                cpu.wallMs
            }
            notes.add(0, live.lines.filterNotNull().remark(cpuBad.takeIf { cpuMs > 0 }))
            items[NpuItem.SPEECH.ordinal].copy(npuMs = live.wallMs, cpuMs = cpuMs, note = remarks(*notes.toTypedArray()))
        }
    }

    /** 邊聽邊翻跑一遍的結果：每一句聽到什麼、辨識花多久、譯文（沒聽到字的那一句是 null）、整段花多久。 */
    private class Live(val heard: List<String>, val asrMs: List<Long>, val lines: List<Line?>, val wallMs: Long)

    /**
     * 內建的錄音輪 [NpuLimits.speechRounds] 次，像即時字幕那樣處理：辨識這一句的同時，上一句正在翻。
     * 上一句翻完才交下一句（一次只有一句在翻）：這樣量到的是翻譯本身的時間，不是排隊的時間。
     */
    private suspend fun listenAndTranslate(model: NpuModel, where: NpuWhere, clips: List<NpuClip>): Live = coroutineScope {
        val heard = ArrayList<String>()
        val asrMs = ArrayList<Long>()
        val lines = ArrayList<Deferred<Line>?>()
        val t0 = env.now()
        var previous: Deferred<Line>? = null
        repeat(limits.speechRounds) {
            for (clip in clips) {
                val a0 = env.now()
                val text = limited(limits.asrMs) { env.transcribe(clip) }
                asrMs += env.now() - a0
                heard += text
                previous?.await()
                previous = if (text.isBlank()) null else async { translateLine(model, where, text, NpuUse.SPEECH) }
                lines += previous
            }
        }
        val done = lines.map { it?.await() }
        done.forEachIndexed { i, l -> if (l != null) log(NpuItem.SPEECH, where, i, l) }
        Live(heard, asrMs, done, env.now() - t0)
    }

    // ── 共用的小步驟 ─────────────────────────────────────────────

    /**
     * 跑一個項目：先把「正在跑第幾項」寫下來，再執行 [block]。[block] 丟 [Failed]／[TimedOut]／其他例外都算這一項沒過；
     * 回傳值是這一項的結果（Unit 就是單純通過）。[block] 拿到的清單是詳細資訊，沒過時寫到一半的也會留著。
     */
    private suspend fun Run.item(item: NpuItem, block: suspend (MutableList<String>) -> Any?) {
        store.markRunning(item.number)
        set(NpuItemResult(item, NpuItemStatus.RUNNING))
        AppLog.i(TAG, "第 ${item.number} 項「${item.title}」開始")
        val detail = ArrayList<String>()
        val result = try {
            val r = block(detail) as? NpuItemResult ?: items[item.ordinal]
            r.copy(status = NpuItemStatus.PASSED, detail = detail.toList())
        } catch (e: Failed) {
            if (e.raw.isNotBlank()) detail += "原始錯誤：${e.raw}"
            NpuItemResult(item, NpuItemStatus.FAILED, e.note, detail = detail.toList())
        } catch (e: TimedOut) {
            stuck = true
            NpuItemResult(item, NpuItemStatus.FAILED, "超過 ${e.ms / 1000} 秒沒有完成", detail = detail.toList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            detail += "原始錯誤：${e.message ?: e.javaClass.simpleName}"
            NpuItemResult(item, NpuItemStatus.FAILED, "在 NPU 上執行失敗", detail = detail.toList())
        }
        set(result)
        val times = if (result.compared) "・NPU ${NpuJudge.s(result.npuMs)}／CPU ${NpuJudge.s(result.cpuMs)}" else ""
        if (result.status == NpuItemStatus.PASSED) {
            AppLog.i(TAG, "第 ${item.number} 項「${item.title}」通過$times" + if (result.note.isBlank()) "" else "・備註：${result.note}")
        } else {
            AppLog.w(TAG, "第 ${item.number} 項「${item.title}」沒過：${result.note}", detail.joinToString("\n").ifBlank { null })
        }
    }

    private fun Run.skip(item: NpuItem, why: String) {
        set(NpuItemResult(item, NpuItemStatus.SKIPPED, why))
        AppLog.i(TAG, "第 ${item.number} 項「${item.title}」略過：$why")
    }

    /** 全部跑完：把模型放回原位，照結果寫進設定。 */
    private suspend fun Run.finish(): NpuCheckReport {
        store.markRunning(NpuItem.CLEANUP)
        step("把模型放回原位")
        restore()
        val verdict = NpuJudge.verdict(items)
        val report = NpuCheckReport(wallClock(), version, chip, verdict.state, items.toList())
        store.clearRunning()
        // 原本就開著、這次又通過：照新的結果繼續用。第一次通過不自動開，由使用者自己按
        store.save(NpuSaved(verdict.state, verdict.visionOk, verdict.speechOk, report.encode(), enabled = before.enabled && verdict.state.usable))
        AppLog.i(TAG, "檢測結束：${verdict.state.label}（看圖 ${if (verdict.visionOk) "可以" else "不行"}、聽聲音 ${if (verdict.speechOk) "可以" else "不行"}）")
        return report
    }

    /** 有時間上限地執行；超過就丟 [TimedOut]（外面取消時照常丟 CancellationException）。 */
    private suspend fun <T> limited(ms: Long, block: suspend CoroutineScope.() -> T): T =
        try {
            withTimeout(ms, block)
        } catch (e: TimeoutCancellationException) {
            throw TimedOut(ms)
        }

    /** 把 [model] 放上 NPU；放不上去這一項就沒過。 */
    private suspend fun loadNpu(model: NpuModel) {
        val load = limited(limits.loadMs) { env.load(model, NpuWhere.NPU) }
        if (load.where != NpuWhere.NPU) throw Failed(load.problem.ifBlank { "這個功能用的翻譯模型放不上 NPU" }, load.raw)
    }

    private suspend fun loadCpu(model: NpuModel) {
        val load = limited(limits.loadMs) { env.load(model, NpuWhere.CPU) }
        if (load.where != NpuWhere.CPU) throw Failed(load.problem.ifBlank { "翻譯模型在 CPU 上載入失敗" }, load.raw)
    }

    /**
     * 同一件事在 CPU 上再做一次，只是為了比速度：做不完不影響這一項通不通過（回傳 0，畫面上就沒有長條）。
     */
    private suspend fun compareOnCpu(detail: MutableList<String>, block: suspend () -> Long): Long =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            detail += "CPU 的比較沒有完成：${e.message ?: e.javaClass.simpleName}"
            AppLog.w(TAG, "CPU 的比較沒有完成：${e.message ?: e.javaClass.simpleName}")
            0L
        }

    private suspend fun Run.oneByOne(model: NpuModel, where: NpuWhere, texts: List<String>, use: NpuUse, item: NpuItem): List<Line> =
        texts.mapIndexed { i, text ->
            step("${where.label}：第 ${i + 1}／${texts.size} 句")
            translateLine(model, where, text, use).also { log(item, where, i, it) }
        }

    private suspend fun translateLine(model: NpuModel, where: NpuWhere, text: String, use: NpuUse): Line {
        val t0 = env.now()
        val r = env.translate(model, where, text, use)
        val ms = env.now() - t0
        // 要求在 NPU 上算、實際卻不是：這正是要抓的「退回 CPU」
        val wrongPlace = r.where != where
        val problem = if (wrongPlace) "不是在 ${where.label} 上算的（實際是 ${r.where.label}）" else NpuJudge.translationProblem(text, r.text)
        return Line(text, r.text, ms, problem, wrongPlace)
    }

    private fun log(item: NpuItem, where: NpuWhere, index: Int, line: Line) {
        val text = "${item.title}・${where.label} 第 ${index + 1} 句：${AppLog.text(line.source)} → ${AppLog.text(line.target)}・${NpuJudge.s(line.ms)}"
        if (line.problem == null) AppLog.i(TAG, text) else AppLog.w(TAG, "$text・${line.problem}")
    }

    private fun List<Line>.describe(): List<String> = mapIndexed { i, l ->
        "${i + 1}. ${l.source} → ${l.target.ifBlank { "（空白）" }}（${NpuJudge.s(l.ms)}${l.problem?.let { "；$it" } ?: ""}）"
    }

    /**
     * NPU 上翻出來的這幾句是不是「壞掉了」（是的話這一項沒過）：有一句根本不是在 NPU 上算的，
     * 或不正常的句子太多（[NpuJudge.tooManyBad]）。只有一兩句沒翻好不算，寫成備註（[remark]）。
     */
    private fun List<Line>.broken(): Failed? {
        withIndex().firstOrNull { it.value.wrongPlace }?.let { (i, l) -> return Failed("第 ${i + 1} 句${l.problem}") }
        val bad = withIndex().filter { it.value.problem != null }
        if (!NpuJudge.tooManyBad(bad.size, size)) return null
        val (i, first) = bad.first()
        return Failed("$size 句裡有 ${bad.size} 句譯文不正常（例如第 ${i + 1} 句${first.problem}）")
    }

    /**
     * 有一兩句譯文不太對時的備註（通過的項目也會顯示）；都正常是 null。
     * [cpuBad]：同樣的句子在 CPU 上有幾句不正常（沒比是 null）——CPU 上也一樣的話是模型本身的問題，和 NPU 無關。
     */
    private fun List<Line>.remark(cpuBad: Int?): String? {
        val bad = withIndex().filter { it.value.problem != null }
        if (bad.isEmpty()) return null
        val (i, first) = bad.first()
        val compare = when {
            cpuBad == null -> ""
            cpuBad >= bad.size -> "；CPU 上也一樣，是翻譯模型本身的問題"
            cpuBad == 0 -> "；同樣的句子 CPU 上都正常"
            else -> "；CPU 上也有 $cpuBad 句"
        }
        return "$size 句裡有 ${bad.size} 句譯文不太對（第 ${i + 1} 句${first.problem}）$compare"
    }

    /** 好幾句備註接成一句（沒有的跳過）。 */
    private fun remarks(vararg notes: String?): String = notes.filterNotNull().joinToString("；")

    companion object {
        const val TAG = "NPU 檢測"
        const val BUSY_MESSAGE = "正在做 NPU 檢測，其他翻譯先暫停。到「設定 → NPU 加速」可以取消"
    }
}
