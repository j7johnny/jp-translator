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

/** 「溫度比較」的一種跑法。 */
enum class HeatWay(
    val label: String,
    /** NPU 的供電模式（GenieX 的 power_mode）；null 是這種跑法不用 NPU。 */
    val powerMode: String?,
    val cpu: Boolean = false,
    /** 沒動過選擇時要不要測。 */
    val byDefault: Boolean = false,
) {
    /** GenieX 沒指定時就是這個：時脈鎖在最高。 */
    NPU_BURST("NPU 全速（現在的用法）", "burst", byDefault = true),
    NPU_HIGH("NPU 高效能", "high_performance", byDefault = true),
    NPU_BALANCED("NPU 平衡", "balanced", byDefault = true),
    NPU_SAVER("NPU 省電", "power_saver", byDefault = true),
    CPU("CPU", null, cpu = true),
    CPU_FEW("CPU（少用幾顆核心）", null, cpu = true),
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
)

/** 一種跑法測完的結果。同一個模型、同一種跑法只留最近一次。 */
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
    val note: String = "",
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

    fun of(model: String): List<HeatRun> = all().filter { it.model == model }.sortedBy { it.way }

    fun put(run: HeatRun) {
        val kept = all().filterNot { it.model == run.model && it.way == run.way }
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeText(json.encodeToString(format, kept + run))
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
    class Cooled(val sample: PhoneSample, val idleWatts: Double?, val reached: Boolean)

    /**
     * 接著電源的話先等人拔掉（最多 [PLUG_WAIT_MS]）。再等電池降到 [targetC] 以下，最多等 [COOL_MAX_MS]。順便量沒在翻譯時的耗電（最後 [IDLE_SAMPLES] 次的平均）。
     */
    suspend fun cool(targetC: Float, onWait: (PhoneSample, waitedMs: Long) -> Unit): Cooled {
        val asked = now()
        while (true) {
            val s = read()
            if (!s.plugged) break
            check(now() - asked < PLUG_WAIT_MS) { PLUGGED }
            onWait(s, 0)
            sleep(SAMPLE_MS)
        }
        val t0 = now()
        val watts = ArrayDeque<Double>()
        while (true) {
            val s = read()
            check(!s.plugged) { PLUGGED }
            s.watts?.let(watts::addLast)
            while (watts.size > IDLE_SAMPLES) watts.removeFirst()
            val waited = now() - t0
            val cool = s.batteryC == null || s.batteryC <= targetC
            // 剛停下來時還在收尾：至少量幾次，閒置的耗電才準
            if (waited >= IDLE_MS && (cool || waited >= COOL_MAX_MS)) {
                return Cooled(s, watts.takeIf { it.isNotEmpty() }?.average(), cool)
            }
            onWait(s, waited)
            sleep(IDLE_MS / IDLE_SAMPLES)
        }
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
        const val COOL_MAX_MS = 10 * 60_000L
        const val SETTLE_MS = 45_000L
        const val PLUG_WAIT_MS = 10 * 60_000L

        /** 一種跑法大約幾分鐘：不用等降溫的時候，和等到最久的時候。 */
        const val MINUTES_MIN = 5
        const val MINUTES_MAX = 15
        const val SAMPLE_MS = 1_000L

        /** 測試時的安全上限。 */
        const val STOP_C = 43f
        private const val IDLE_MS = 10_000L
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

        fun summarize(model: String, way: HeatWay, at: String, m: Measured, settledC: Float?, idleWatts: Double?): HeatRun {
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
                note = if (m.tooHot) "太熱，提早停下來" else "",
            )
        }
    }
}

object HeatReport {
    private fun f1(x: Number) = "%.1f".format(x.toDouble())
    private fun signed(x: Double) = (x * 100).roundToInt().let { if (it >= 0) "+$it%" else "−${-it}%" }

    fun lines(r: HeatRun): List<String> = buildList {
        add(
            "${r.way.label}：${f1(r.ms / 60_000.0)} 分鐘翻 ${r.sentences} 句，一句 ${f1(r.perSentence)} 秒" +
                "（前半 ${f1(r.firstHalf)}、後半 ${f1(r.secondHalf)}）" + if (r.note.isEmpty()) "" else "，${r.note}",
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
            val x = base.perDegree
            val y = r.perDegree
            val degree = if (x != null && y != null) "每升 1°C 的句數 ${signed(y / x - 1)}" else null
            "${r.way.label}：" + listOfNotNull(speed, heat, degree).joinToString("，")
        }
    }
}
