package tw.jptranslator.engine.experiment

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.roundToInt

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 「溫度比較」的一種跑法。照這裡的順序測：越不熱的越先，後面的才不用等很久的降溫。 */
enum class HeatWay(
    val label: String,
    /** NPU 的供電模式（GenieX 的 power_mode）；null 是這種跑法不用 NPU。 */
    val powerMode: String?,
    val cpu: Boolean = false,
    /** 沒動過選擇時要不要測。 */
    val byDefault: Boolean = false,
) {
    NPU_SAVER("NPU 省電", "power_saver", byDefault = true),
    NPU_BALANCED("NPU 平衡", "balanced", byDefault = true),
    NPU_HIGH("NPU 高效能", "high_performance", byDefault = true),
    CPU_FEW("CPU（少用幾顆核心）", null, cpu = true),
    CPU("CPU", null, cpu = true),

    /** GenieX 沒指定時就是這個：時脈鎖在最高。 */
    NPU_BURST("NPU 全速", "burst", byDefault = true),
    BOTH("CPU＋NPU 一起", "burst", cpu = true),
    ;

    val npu: Boolean get() = powerMode != null
}

/** 某一刻手機的狀況；讀不到的是 null。 */
data class PhoneSample(
    val batteryC: Float?,
    /** 整支手機的耗電（電池電流 × 電壓）。 */
    val watts: Double? = null,
    /** 接著電源：電池電流不代表耗電，而且充電本身會發熱。 */
    val plugged: Boolean = false,
    /** 系統的溫度狀態（PowerManager.THERMAL_STATUS_*）。 */
    val status: Int = 0,
    /** 系統估計的發熱程度，1 = 即將嚴重降速。 */
    val headroom: Float? = null,
    /** 晶片裡最熱的地方；大部分手機不給 App 讀。 */
    val chipC: Float? = null,
    /** 最快、最慢的核心現在的時脈（GHz）。 */
    val fastGhz: Float? = null,
    val slowGhz: Float? = null,
)

/** 測的時候手機的散熱條件：不同的不能互相比溫度。 */
@Serializable
data class HeatEnv(val case: Boolean = true, val fan: Boolean = false) {
    val label: String get() = (if (case) "裝著手機殼" else "沒有手機殼") + "・" + if (fan) "有風扇" else "沒有風扇"
}

/** 溫度曲線上的一點：開始量之後第幾秒。 */
@Serializable
data class HeatPoint(val s: Int, val c: Float?, val w: Double?, val n: Int, val head: Float? = null)

/** 一種跑法測完的結果。同一個模型、同一種跑法、同樣的散熱條件只留最近一次。 */
@Serializable
data class HeatRun(
    val model: String,
    val way: HeatWay,
    /** 測的時間（顯示用）。 */
    val at: String,
    val sentences: Int,
    val ms: Long,
    val startC: Float?,
    /** 最高到幾度（包含停下來之後餘熱傳到電池的那一下）。 */
    val peakC: Float?,
    val watts: Double?,
    /** 開始之前沒在翻譯時的耗電。 */
    val idleWatts: Double?,
    /** 前半段、後半段一句各幾秒：後半明顯變慢就是降速了。 */
    val firstHalf: Double,
    val secondHalf: Double,
    /** 從哪個基準溫度開始的。基準不同的不能互相比：手機越熱，散熱越快，升得越慢。 */
    val baseC: Int = 0,
    val note: String = "",
    val env: HeatEnv = HeatEnv(),
    /** 模型的名稱（回報時用，別人看不懂 id）。 */
    val name: String = model,
    /** 量的那幾分鐘的溫度曲線，和停下來之後的餘熱。 */
    val points: List<HeatPoint> = emptyList(),
    /** 回報過了。沒有這一項的舊結果當作回報過。 */
    val reported: Boolean = true,
) {
    val perSentence: Double get() = ms / 1000.0 / sentences
    val rise: Float? get() = if (startC != null && peakC != null) peakC - startC else null

    /** 每升 1 度翻幾句；升得太少時誤差比數字還大，不算。 */
    val perDegree: Double? get() = rise?.takeIf { it >= MIN_RISE_C }?.let { sentences / it.toDouble() }

    /** 翻一句整支手機用掉多少焦耳。 */
    val joules: Double? get() = watts?.let { it * perSentence }

    companion object {
        const val MIN_RISE_C = 0.8f
    }
}

/** 選了哪些模型、哪些跑法：下次打開還在。 */
@Serializable
data class HeatPlan(
    val models: List<String> = emptyList(),
    val ways: List<HeatWay> = HeatWay.entries.filter { it.byDefault },
    /** 基準溫度：每一次都從這裡開始量。[HeatTrial.AUTO] 是照手機現在的狀況決定，這一輪都用同一個。 */
    val baseC: Int = HeatTrial.AUTO,
    val env: HeatEnv = HeatEnv(),
    /** 為了測試重新開啟 App 的時間；打開後接著開始。0 是沒有在等。 */
    val restartedAt: Long = 0,
) {
    /** 剛重新開啟的才算：開不起來、過了很久才自己打開 App 的，不要突然開始測。 */
    fun waiting(now: Long): Boolean = restartedAt > 0 && now - restartedAt in 0..RESTART_MS

    companion object {
        const val RESTART_MS = 2 * 60_000L
    }
}

class HeatPlanFile(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(): HeatPlan = runCatching { json.decodeFromString(HeatPlan.serializer(), file.readText()) }.getOrDefault(HeatPlan())

    fun write(plan: HeatPlan) {
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(HeatPlan.serializer(), plan))
    }
}

/** 測過的結果存在哪裡（可以分好幾次測，結果合在一起看）。 */
class HeatHistory(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val format = ListSerializer(HeatRun.serializer())

    fun all(): List<HeatRun> = runCatching { json.decodeFromString(format, file.readText()) }.getOrDefault(emptyList())

    fun of(model: String, env: HeatEnv): List<HeatRun> = all().filter { it.model == model && it.env == env }.sortedBy { it.way }

    /** 要回報的：還沒回報過的；都回報過了就是全部（上次可能沒有真的送出）。 */
    fun toReport(): List<HeatRun> = all().let { a -> a.filterNot { it.reported }.ifEmpty { a } }

    fun markReported(runs: List<HeatRun>) = write(all().map { if (it in runs) it.copy(reported = true) else it })

    fun put(run: HeatRun) =
        write(all().filterNot { it.model == run.model && it.way == run.way && it.env == run.env } + run)

    private fun write(runs: List<HeatRun>) {
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeText(json.encodeToString(format, runs))
        if (!part.renameTo(file)) {
            file.delete()
            part.renameTo(file)
        }
    }
}

/** 測一種跑法：先降溫、再翻固定的時間，同時一直量溫度和耗電。 */
class HeatTrial(
    private val read: () -> PhoneSample,
    private val now: () -> Long,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /**
     * 模型還沒載入時：接著電源就先等人拔掉（最多 [PLUG_WAIT_MS]）；比 [atMostC] 熱就等降溫（null 是不用等）。
     * 最後停一下，量沒在翻譯時的耗電（讀不到是 null）。降不下去時丟 [CannotReach]。
     */
    suspend fun ready(atMostC: Float?, onWait: (PhoneSample, Waiting) -> Unit): Double? {
        val asked = now()
        while (true) {
            val s = read()
            if (!s.plugged) break
            check(now() - asked < PLUG_WAIT_MS) { PLUGGED }
            onWait(s, Waiting.PLUGGED)
            sleep(SAMPLE_MS)
        }
        if (atMostC != null) {
            val lowest = coolTo(atMostC, STUCK_MS) { onWait(it, Waiting.COOLING) }
            if (lowest != null) {
                throw CannotReach("手機停在 ${"%.1f".format(lowest)}°C 降不下去，到不了基準溫度。基準溫度改選「自動」，或 ${kotlin.math.ceil(lowest + 1).toInt()}°C 以上")
            }
        }
        val watts = ArrayList<Double>()
        repeat(IDLE_SAMPLES) {
            val s = read()
            battery(s)
            s.watts?.let(watts::add)
            onWait(s, Waiting.IDLE)
            sleep(SAMPLE_MS)
        }
        return watts.takeIf { it.isNotEmpty() }?.average()
    }

    private fun battery(s: PhoneSample): Float {
        check(!s.plugged) { PLUGGED }
        return s.batteryC ?: throw CannotReach("讀不到電池溫度，沒辦法從同一個溫度開始")
    }

    /**
     * 什麼都不做，等電池降到 [c]。[stuckMs] 這麼久都沒有再變低就是降不下去了。
     * @return 降到了是 null，降不下去是最低到幾度
     */
    suspend fun coolTo(c: Float, stuckMs: Long, onWait: (PhoneSample) -> Unit): Float? {
        var lowest = Float.MAX_VALUE
        var lowestAt = now()
        val since = now()
        while (true) {
            val s = read()
            val t = battery(s)
            if (t <= c) return null
            if (t < lowest) {
                lowest = t
                lowestAt = now()
            }
            if (now() - lowestAt >= stuckMs || now() - since >= COOL_MAX_MS) return lowest
            onWait(s)
            sleep(POLL_MS)
        }
    }

    /** [ready] 正在等什麼。 */
    enum class Waiting { PLUGGED, COOLING, IDLE }

    /** 到不了基準溫度：其他跑法也一樣，整個測試停下來。 */
    class CannotReach(message: String) : Exception(message)

    /**
     * 模型載好之後，用要測的跑法一直翻（不計分）到電池剛好升到 [baseC]，馬上接著量。
     * 還差很多時 [boost] 會打開：讓 CPU 同時全力跑，快一點到。@return 開始時幾度
     */
    suspend fun warmTo(baseC: Float, boost: (Boolean) -> Unit, work: suspend (Int, stop: () -> Boolean) -> Unit): Float {
        val t0 = now()
        val there = { (read().batteryC ?: Float.MAX_VALUE) >= baseC || now() - t0 >= WARM_MAX_MS }
        var n = 0
        try {
            while (!there()) {
                boost(baseC - (read().batteryC ?: baseC) > BOOST_C)
                work(n++, there)
            }
        } finally {
            boost(false)
        }
        val t = battery(read())
        check(t >= baseC) { "翻了 ${WARM_MAX_MS / 60_000} 分鐘還升不到基準溫度（停在 ${"%.1f".format(t)}°C）。基準溫度改選「自動」，或調低" }
        return t
    }

    class Measured(val samples: List<PhoneSample>, val rounds: List<Round>, val tooHot: Boolean)

    /** 一組：做完時是開始後幾毫秒、翻了幾句。 */
    data class Round(val endMs: Long, val sentences: Int)

    /** 一組一組翻到 [durationMs]；[work] 翻一組、回傳幾句。電池到 [STOP_C] 或系統說太熱就提早停。 */
    suspend fun measure(durationMs: Long, onRound: (PhoneSample, List<Round>) -> Unit, work: suspend (Int, stop: () -> Boolean) -> Int): Measured = coroutineScope {
        val samples = java.util.Collections.synchronizedList(ArrayList<PhoneSample>())
        samples += read()
        val meter = launch(Dispatchers.IO) {
            while (true) {
                delay(SAMPLE_MS)
                samples += read()
            }
        }
        val rounds = ArrayList<Round>()
        val t0 = now()
        var hot = false
        val stop = {
            val s = samples.last()
            hot = hot || (s.batteryC ?: 0f) >= STOP_C || s.status >= 3
            hot || s.plugged || now() - t0 >= durationMs
        }
        try {
            do {
                val n = work(rounds.size, stop)
                rounds += Round(now() - t0, n)
                onRound(samples.last(), rounds)
            } while (!stop())
        } finally {
            meter.cancel()
        }
        samples += read()
        val all = synchronized(samples) { samples.toList() }
        check(all.none { it.plugged }) { PLUGGED }
        Measured(all, rounds, hot)
    }

    /** 停下來之後，熱還會再傳到電池一下子：再看 [SETTLE_MS]，回傳這段時間最高幾度。 */
    suspend fun settle(): Float? {
        val t0 = now()
        var peak: Float? = null
        while (true) {
            read().batteryC?.let { peak = maxOf(peak ?: it, it) }
            if (now() - t0 >= SETTLE_MS) return peak
            sleep(5_000)
        }
    }

    companion object {
        const val RUN_MS = 3 * 60_000L

        /** 可以選的基準溫度。太低的話室溫高時降不下去，太高的話很快就到 [STOP_C]。 */
        val BASES = listOf(33, 34, 35, 36, 37, 38, 39)

        /** 照手機現在的狀況決定基準，見 [autoBase]。 */
        const val AUTO = 0

        /**
         * 自動決定的基準：第一次載好模型時是幾度，就往上取整數（至少留 0.3 度）。
         * 載入本來就會升溫，所以這是手機很快就回得去的溫度：裝殼、拆殼、冬天、夏天都不用等很久。
         */
        fun autoBase(loadedC: Float): Int = kotlin.math.ceil(loadedC + 0.3f).toInt().coerceAtMost(BASES.last())

        /** 載好模型之後比基準熱：降到比基準低這麼多，再翻到基準，每一次都是從下面升上來的。 */
        const val UNDER_C = 0.2f
        private const val BOOST_C = 0.4f

        /** 模型載著時等這麼久都沒有再變低：先卸載，涼一點再載。 */
        const val LOADED_STUCK_MS = 3 * 60_000L

        /** 這麼久都沒有再變低，就是降不下去了。 */
        const val STUCK_MS = 5 * 60_000L
        const val COOL_MAX_MS = 30 * 60_000L
        const val WARM_MAX_MS = 10 * 60_000L
        const val SETTLE_MS = 45_000L
        const val PLUG_WAIT_MS = 10 * 60_000L

        /** 一種跑法大約幾分鐘：降溫很快的時候，和很慢的時候。 */
        const val MINUTES_MIN = 5
        const val MINUTES_MAX = 12
        const val SAMPLE_MS = 1_000L

        /** 測試時的安全上限。 */
        const val STOP_C = 43f
        private const val POLL_MS = 2_000L
        private const val IDLE_SAMPLES = 10
        const val PLUGGED = "接著電源時量不準（充電本身會發熱）。請拔掉充電線再測"

        /** 電池電流（有的手機回報 µA，有的回報 mA）× 電壓；讀不到是 null。 */
        fun watts(current: Int, millivolts: Int): Double? {
            if (current == Int.MIN_VALUE || current == 0 || millivolts <= 0) return null
            val a = kotlin.math.abs(current.toLong())
            return (if (a < 20_000) a / 1e3 else a / 1e6) * millivolts / 1e3
        }

        private val MODE = Regex("""power mode: (\w+)""")

        fun powerModeIn(log: String): String? = MODE.findAll(log).lastOrNull()?.groupValues?.get(1)

        fun summarize(model: String, way: HeatWay, at: String, baseC: Int, m: Measured, settledC: Float?, idleWatts: Double?): HeatRun {
            val ms = m.rounds.last().endMs
            val sentences = m.rounds.sumOf { it.sentences }
            // 照時間切成兩半；只有一組時兩邊一樣
            val early = m.rounds.filter { it.endMs <= ms / 2 }.ifEmpty { m.rounds.take(1) }
            val cut = early.last().endMs
            val n1 = early.sumOf { it.sentences }
            val first = cut / 1000.0 / n1
            val second = if (sentences > n1) (ms - cut) / 1000.0 / (sentences - n1) else first
            val watts = m.samples.mapNotNull { it.watts }
            return HeatRun(
                model, way, at, sentences, ms,
                startC = m.samples.firstNotNullOfOrNull { it.batteryC },
                peakC = (m.samples.mapNotNull { it.batteryC } + listOfNotNull(settledC)).maxOrNull(),
                watts = watts.takeIf { it.isNotEmpty() }?.average(),
                idleWatts = idleWatts,
                firstHalf = first, secondHalf = second,
                baseC = baseC,
                note = if (m.tooHot) "太熱，提早停下來" else "",
            )
        }
    }
}

object HeatReport {
    /** 詳細資料的行首：畫面上可以收起來，複製和回報時都在。 */
    const val DETAIL = "│"

    fun isDetail(line: String): Boolean = line.startsWith(DETAIL)

    /** 溫度曲線，每 [HeatTrace.EVERY_S] 秒一行。 */
    fun curve(points: List<HeatPoint>): List<String> {
        if (points.isEmpty()) return emptyList()
        return listOf("$DETAIL 秒　電池°C　耗電W　發熱指數　翻了幾句") + points.map { p ->
            "$DETAIL ${p.s}　${p.c?.let(::f1) ?: "—"}　${p.w?.let(::f1) ?: "—"}　${p.head?.let { "%.2f".format(it) } ?: "—"}　${p.n}"
        }
    }

    private fun f1(x: Number) = "%.1f".format(x.toDouble())
    private fun f2(x: Double) = "%.2f".format(x)
    private fun signed(x: Double) = (x * 100).roundToInt().let { if (it >= 0) "+$it%" else "−${-it}%" }

    fun lines(r: HeatRun): List<String> = buildList {
        add(
            "${r.way.label}：${f1(r.ms / 60_000.0)} 分鐘翻 ${r.sentences} 句，一句 ${f2(r.perSentence)} 秒" +
                "（前半 ${f2(r.firstHalf)}、後半 ${f2(r.secondHalf)}）" + if (r.note.isEmpty()) "" else "，${r.note}",
        )
        val rise = r.rise
        add(
            if (rise == null) "　溫度讀不到" else "　${f1(r.startC!!)} → ${f1(r.peakC!!)}°C（+${f1(rise)}），" +
                (r.perDegree?.let { "每升 1°C 翻 ${it.roundToInt()} 句" } ?: "升得太少，算不出每度幾句"),
        )
        add(r.joules?.let { "　平均 ${f1(r.watts!!)} W${r.idleWatts?.let { i -> "（沒在翻時 ${f1(i)} W）" }.orEmpty()}，一句 ${f1(it)} 焦耳" } ?: "　耗電讀不到")
    }

    /**
     * 和基準（NPU 全速；沒測過就是第一個）比。溫度到頂之後，手機能散多少熱是固定的，
     * 所以長影片能翻多快看的是「一句多少焦耳」，不是一開始的速度。
     */
    fun compare(runs: List<HeatRun>): List<String> {
        if (runs.size < 2) return emptyList()
        val base = runs.firstOrNull { it.way == HeatWay.NPU_BURST } ?: runs.first()
        return listOf("和「${base.way.label}」比：") + runs.filter { it !== base }.map { r ->
            val speed = "一開始的速度 ${signed(base.firstHalf / r.firstHalf - 1)}"
            val a = base.joules
            val b = r.joules
            val heat = if (a != null && b != null) "同樣的電量（熱量）能翻的句數 ${signed(a / b - 1)}" else null
            // 開始的溫度不同時，升幾度不能比：手機越熱，散熱越快，升得越慢
            val x = base.perDegree?.takeIf { base.baseC == r.baseC }
            val y = r.perDegree
            val degree = if (x != null && y != null) "每升 1°C 的句數 ${signed(y / x - 1)}" else null
            "${r.way.label}：" + listOfNotNull(speed, heat, degree).joinToString("，")
        }
    }

    /** 測了好幾個模型時，同一種跑法放在一起比（例如 GGUF 和編譯版）。只有一個模型測過的跑法不列。 */
    fun acrossModels(runs: List<HeatRun>): List<String> = runs.groupBy { it.way }.toSortedMap().flatMap { (way, all) ->
        if (all.size < 2) return@flatMap emptyList()
        listOf("${way.label}：") + all.map { r ->
            "　${r.name}：一句 ${f2(r.perSentence)} 秒" +
                (r.joules?.let { "、${f1(it)} 焦耳，平均 ${f1(r.watts!!)} W" } ?: "，耗電讀不到") +
                (r.rise?.let { "，升 ${f1(it)}°C（從 ${r.baseC}°C 開始）" } ?: "")
        }
    }
}
