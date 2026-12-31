package tw.jptranslator.engine.experiment

import java.io.File

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 「溫度比較」從頭到尾的紀錄：降溫、載入、回到基準、測量、餘熱，每 [SAMPLE_MS] 毫秒一筆，馬上寫進 [file]（CSV）。
 * 中途停止、App 被關掉，之前的都還在。
 */
class HeatTrace(private val file: File, private val now: () -> Long) {
    /** 正在做哪一段（寫在 CSV 的 phase 欄）。 */
    enum class Phase(val label: String) {
        COOL("降溫"),
        LOAD("載入"),
        BASE("回到基準"),
        RUN("測量"),
        AFTER("餘熱"),
    }

    class Row(val ms: Long, val phase: Phase, val sample: PhoneSample, val sentences: Int)

    private val start = now()
    private var model = ""
    private var way: HeatWay? = null
    private var phase = Phase.COOL
    private var sentences = 0

    /** 現在這一種跑法的每一筆。 */
    private val rows = ArrayList<Row>()

    init {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(HEADER + "\n")
        }
    }

    @Synchronized
    fun begin(model: String, way: HeatWay) {
        this.model = model
        this.way = way
        phase = Phase.COOL
        sentences = 0
        rows.clear()
    }

    @Synchronized
    fun phase(p: Phase) {
        phase = p
        if (p == Phase.RUN) sentences = 0
    }

    @Synchronized
    fun translated(total: Int) {
        sentences = total
    }

    @Synchronized
    fun add(s: PhoneSample) {
        val w = way ?: return
        val r = Row(now(), phase, s, sentences)
        rows += r
        val cells = listOf(
            "%.1f".format((r.ms - start) / 1000.0), model, w.name.lowercase(), phase.name.lowercase(), s.batteryC, s.watts?.let { "%.2f".format(it) },
            s.headroom?.let { "%.3f".format(it) }, s.status, s.chipC, s.fastGhz, s.slowGhz, if (s.plugged) 1 else 0, sentences,
        )
        runCatching { file.appendText(cells.joinToString(",") { it?.toString().orEmpty() } + "\n") }
    }

    /** 測量和餘熱的曲線，每 [EVERY_S] 秒取一點（中間的耗電取平均）；0 秒是開始量的時候。 */
    @Synchronized
    fun points(): List<HeatPoint> {
        val run = rows.filter { it.phase == Phase.RUN || it.phase == Phase.AFTER }
        val t0 = run.firstOrNull()?.ms ?: return emptyList()
        return run.groupBy { ((it.ms - t0) / 1000 / EVERY_S).toInt() }.map { (i, rs) ->
            val r = rs.first()
            HeatPoint(i * EVERY_S, r.sample.batteryC, rs.mapNotNull { it.sample.watts }.takeIf { it.isNotEmpty() }?.average(), r.sentences, r.sample.headroom)
        }
    }

    /** 開始量之前每一段花多久、從幾度到幾度。 */
    @Synchronized
    fun preparation(): String = listOf(Phase.COOL, Phase.LOAD, Phase.BASE).mapNotNull { p ->
        // 同一段可能做兩次（卸載重來）：時間加起來
        var ms = 0L
        rows.zipWithNext { a, b -> if (a.phase == p) ms += b.ms - a.ms }
        val rs = rows.filter { it.phase == p }
        val from = rs.firstOrNull()?.sample?.batteryC ?: return@mapNotNull null
        val i = rows.indexOfLast { it.phase == p }
        val to = (rows.getOrNull(i + 1) ?: rows[i]).sample.batteryC ?: from
        "${p.label} ${ms / 1000} 秒（${"%.1f".format(from)} → ${"%.1f".format(to)}°C）"
    }.joinToString("、")

    companion object {
        const val SAMPLE_MS = 2_000L
        const val EVERY_S = 15
        const val HEADER = "seconds,model,way,phase,battery_c,watts,headroom,thermal_status,chip_c,cpu_fast_ghz,cpu_slow_ghz,plugged,sentences"
    }
}
