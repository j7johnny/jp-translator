package tw.jptranslator.engine.ocr

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tw.jptranslator.core.NpuGate
import tw.jptranslator.engine.ocr.paddle.OcrModel
import tw.jptranslator.engine.ocr.paddle.Tensor
import java.io.File
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * PP-OCR 放到 NPU 上算（手機實測整張畫面 1.32 秒 → 0.50 秒，也把 CPU 讓給別的事）。
 *
 * NPU 上的模型要先固定輸入大小並編譯（一種大小 1～6 秒），所以：
 *  - 一開始都用 CPU；第一次辨識時記下實際的影像，在背景編譯，編好、和 CPU 的結果對過一致才換過去。
 *  - 讀字固定成幾種寬度（[REC_WIDTHS]），每一行放進夠寬的裡面最窄的；太寬的用 CPU。
 *  - 找字照畫面大小編譯：同一種大小看到第 [DET_SEEN] 次才編（螢幕、鏡頭每次都一樣大；相簿的照片大小不一定，用 CPU）。
 *  - 編好的存在手機裡（[cacheDir]），下次開 App 直接載入。
 *
 * NPU 只是比較快的替身：NPU 正在翻譯（[npuBusy]）、還在準備、出錯、[timeoutMs] 沒有回應時，同一次辨識就用 CPU 算，
 * 結果照樣出得來。出錯或沒有回應之後，這次開 App 都不再用 NPU。
 */
class NpuOcr(
    private val accel: AccelOcr,
    private val cacheDir: File,
    /** 設定有開、而且 NPU 目前可以用。 */
    private val enabled: () -> Boolean,
    /** NPU 正在翻譯或載入翻譯模型：文字辨識先用 CPU。 */
    private val npuBusy: () -> Boolean,
    /** 和翻譯輪流用：開、關、執行 NPU 模型都要先輪到。 */
    private val gate: NpuGate = NpuGate(),
    private val timeoutMs: Long = 4_000,
    /** NPU 那端的程式中斷後，等多久再試一次。 */
    private val recoverMs: Long = 1_500,
    /** 翻譯停下來多久才開始編譯（編譯要好幾秒，中間不能插隊）。 */
    private val quietMs: Long = 2_000,
    private val logTo: (String) -> Unit = {},
    /** NPU 沒有回應時呼叫（寫進當機紀錄）。 */
    private val onHung: (String) -> Unit = {},
    /** 在記錄「正在執行的原生步驟」裡執行（App 若在這一步被關掉，下次開啟就知道）。 */
    private val guarded: (String, () -> Unit) -> Unit = { _, block -> block() },
) {
    enum class Phase { WAITING, PREPARING, READY, FAILED }

    /** [text]：給人看的說明。 */
    data class Status(val phase: Phase, val text: String)

    private val _status = MutableStateFlow(IDLE)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** 最近做了什麼（附在實驗結果裡：下次開 App 有沒有直接載入、花多久，只有這裡看得到）。 */
    private val events = ArrayDeque<String>()
    val history: List<String> get() = synchronized(events) { events.toList() }

    private fun log(s: String) {
        synchronized(events) {
            events += "${LocalTime.now().truncatedTo(ChronoUnit.SECONDS)} $s"
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
        logTo("文字辨識 NPU：$s")
    }

    /** 這次開 App 不能再用 NPU 的原因。 */
    @Volatile
    private var dead: String? = null

    /** NPU 沒有回應：卡住的執行緒還在用那些模型，不能關。 */
    @Volatile
    private var hung = false

    /** 開、關模型都在這條執行緒上排隊做。 */
    private val prep = Executors.newSingleThreadExecutor { Thread(it, "ocr-npu-prep").apply { isDaemon = true } }

    /** 執行模型用的執行緒：NPU 沒有回應時，辨識的執行緒才走得掉。 */
    private val runner = Executors.newSingleThreadExecutor { Thread(it, "ocr-npu").apply { isDaemon = true } }

    val usable: Boolean get() = dead == null && enabled()

    /** 不要再用 NPU（例如上次在這裡被關掉）。 */
    fun disable(why: String) {
        dead = why
        _status.value = Status(Phase.FAILED, why)
    }

    /** 使用者按「再試一次」。沒有回應過的要重新開 App 才行。 */
    fun retry() {
        if (hung) return
        dead = null
        _status.value = IDLE
    }

    /** 等背景的準備工作做完（測試用）。 */
    internal fun awaitPrepared() {
        prep.submit {}.get(60, TimeUnit.SECONDS)
    }

    private fun fail(why: String) {
        dead = why
        _status.value = Status(Phase.FAILED, "$why，已改用 CPU；重新開啟 App 後會再試 NPU")
        log(why)
    }

    /** 在 NPU 上執行 [block]；不能用、出錯、沒有回應時回傳 null（呼叫端改用 CPU）。 */
    private fun <T> onNpu(what: String, block: () -> T): T? {
        if (!usable || npuBusy() || !gate.enter("文字辨識", 0)) return null
        try {
            return call(what, block)
        } finally {
            gate.leave()
        }
    }

    private fun <T> call(what: String, block: () -> T): T? {
        val f = runner.submit(Callable(block))
        return try {
            f.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            fail("NPU 執行失敗（$what）：${(e.cause ?: e).let { it.message ?: it.javaClass.simpleName }.take(200)}")
            null
        } catch (e: TimeoutException) {
            hung = true
            fail("NPU 沒有回應（$what，等了 ${timeoutMs / 1000} 秒）")
            onHung(what)
            null
        }
    }

    /** 一個 PP-OCR 模型：[det]、[rec] 用起來和 CPU 的一樣，裡面自己決定用 NPU 還是 CPU。 */
    inner class Attached internal constructor(
        id: String,
        private val detFile: File,
        private val recFile: File,
        private val cpuDet: OcrModel,
        private val cpuRec: OcrModel,
    ) {
        private val dir = File(cacheDir, "$id-${detFile.length()}-${recFile.length()}-${accel.version}")

        private val models: MutableMap<String, OcrModel> = ConcurrentHashMap()

        /** 編譯不了、或結果和 CPU 對不上的：這次開 App 都用 CPU。 */
        private val rejected: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val asked: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val detSeen = ConcurrentHashMap<String, Int>()
        private val detUsed = ConcurrentHashMap<String, Long>()

        @Volatile
        private var closed = false

        /** 這一次辨識在 NPU、CPU 上各執行了幾次。 */
        @Volatile
        private var npuRuns = 0

        @Volatile
        private var cpuRuns = 0

        fun beginPage() {
            npuRuns = 0
            cpuRuns = 0
        }

        /** 這一次辨識在哪裡算的。 */
        fun where(): String = if (npuRuns == 0) "CPU" else if (cpuRuns == 0) "NPU" else "NPU＋CPU"

        /** 任何一種大小已經準備好。 */
        val ready: Boolean get() = models.isNotEmpty() && usable

        val det: OcrModel = object : OcrModel {
            override fun run(input: FloatArray, shape: IntArray): Tensor {
                val key = "det-${shape[3]}x${shape[2]}"
                val m = models[key]
                if (m != null) {
                    detUsed[key] = System.nanoTime()
                    onNpu("找字") { m.run(input, shape) }?.let { npuRuns++; return it }
                } else if (usable && shape[2] * shape[3] <= MAX_DET_PIXELS) {
                    val seen = detSeen.merge(key, 1, Int::plus) ?: 1
                    if (seen >= DET_SEEN && asked.add(key)) prepare(key, detFile, shape, input.copyOf())
                }
                cpuRuns++
                return cpuDet.run(input, shape)
            }

            override fun runArgmax(input: FloatArray, shape: IntArray): Tensor = cpuDet.runArgmax(input, shape)
            override fun close() {}
        }

        val rec: OcrModel = object : OcrModel {
            override fun run(input: FloatArray, shape: IntArray): Tensor = cpuRec.run(input, shape)

            /** NPU 一次一行（每一行放進剛好夠寬的那一種）；用 CPU 時照原本的，一次好幾行。 */
            override val rowsPerRun: Int
                get() = if (usable && !npuBusy() && REC_WIDTHS.any { recKey(it) in models }) 1 else cpuRec.rowsPerRun

            override fun runArgmax(input: FloatArray, shape: IntArray): Tensor {
                if (shape[0] == 1) {
                    val width = REC_WIDTHS.firstOrNull { it >= shape[3] }
                    val m = width?.let { models[recKey(it)] }
                    if (m != null) {
                        val padded = padRow(input, 0, shape, width)
                        val fixed = intArrayOf(1, 3, shape[2], width)
                        onNpu("讀字") { m.runArgmax(padded, fixed) }?.let { npuRuns++; return it }
                        cpuRuns++
                        return cpuRec.runArgmax(padded, fixed)
                    }
                }
                if (usable) askRec(input, shape)
                cpuRuns++
                return cpuRec.runArgmax(input, shape)
            }

            override fun close() {}
        }

        private fun recKey(width: Int) = "rec-$width"

        /** 還沒準備的寬度：用這一行當對答案的樣本，在背景準備。 */
        private fun askRec(input: FloatArray, shape: IntArray) {
            val room = REC_WIDTHS.filter { it >= shape[3] }
            for (w in room) {
                if (recKey(w) in models || !asked.add(recKey(w))) continue
                prepare(recKey(w), recFile, intArrayOf(1, 3, shape[2], w), padRow(input, 0, shape, w))
            }
            // 比這一行還窄的：這一批裡如果有夠短的就不會走到這裡，用截掉右邊的當樣本（兩邊看到的一樣，一樣能對答案）
            for (w in REC_WIDTHS - room.toSet()) {
                if (recKey(w) in models || !asked.add(recKey(w))) continue
                prepare(recKey(w), recFile, intArrayOf(1, 3, shape[2], w), cutRow(input, shape, w))
            }
        }

        /** 把上次存好的載進來。 */
        internal fun loadSaved() = queue {
            // 舊版本留下來的刪掉
            cacheDir.listFiles().orEmpty().filter { it != dir }.forEach { it.deleteRecursively() }
            val saved = dir.listFiles().orEmpty().filter { File(it, DONE).isFile }
            val dets = saved.filter { it.name.startsWith("det-") }.sortedByDescending { it.lastModified() }
            dets.drop(MAX_DET_SAVED).forEach { it.deleteRecursively() }
            for (d in saved.filter { it.name.startsWith("rec-") } + dets.take(MAX_DET)) {
                if (closed || !usable) return@queue
                if (d.name in models) continue
                val m = openSaved(d) ?: continue
                asked += d.name
                models[d.name] = m
                detUsed[d.name] = System.nanoTime()
            }
            report()
        }

        /** 載不進來回傳 null。 */
        private fun openSaved(d: File): OcrModel? {
            val crashed = File(d, CRASHED)
            repeat(2) { again ->
                try {
                    return load(d).also { crashed.delete() }
                } catch (t: Throwable) {
                    if (!AccelOcr.interrupted(t)) {
                        // 檔案壞了或系統更新後不能用：刪掉，之後重新編譯
                        log("存好的 ${d.name} 不能用，會重新編譯（${t.message}）")
                        d.deleteRecursively()
                        return null
                    }
                    log("載入 ${d.name} 時 NPU 那端的程式中斷（錯誤 1007）${if (again == 0) "，等一下再試一次" else ""}")
                }
                if (again == 0) Thread.sleep(recoverMs)
            }
            // 多半不是檔案的錯，先留著；下次開 App 還是這樣才刪掉重新編譯
            if (crashed.isFile) d.deleteRecursively() else runCatching { crashed.writeText("1") }
            fail("NPU 那端的程式中斷（載入 ${d.name}，錯誤 1007）")
            return null
        }

        private fun load(d: File): OcrModel {
            val t0 = System.nanoTime()
            return locked("載入 ${d.name}") { accel.openSaved(File(d, MODEL)) }
                .also { log("${d.name} 從存檔載入 ${(System.nanoTime() - t0) / 1_000_000} ms") }
        }

        private fun prepare(key: String, model: File, shape: IntArray, sample: FloatArray) = queue {
            if (closed || !usable || key in models) return@queue
            _status.value = Status(Phase.PREPARING, "準備中（${label(key)}），先用 CPU")
            val d = File(dir, key)
            val m = (if (File(d, DONE).isFile) openSaved(d) else null) ?: if (usable) compile(key, d, model, shape, sample) else null
            if (m != null) {
                models[key] = m
                detUsed[key] = System.nanoTime()
                // 載在 NPU 上的找字模型太多：關掉最久沒用的（存檔還在）
                val loaded = models.keys.filter { it.startsWith("det-") }.sortedBy { detUsed[it] ?: 0 }
                for (old in loaded.dropLast(MAX_DET)) {
                    val o = models.remove(old) ?: continue
                    locked("關閉") { o.close() }
                    asked -= old
                }
            }
            report()
        }

        private fun compile(key: String, d: File, model: File, shape: IntArray, sample: FloatArray): OcrModel? {
            val tmp = File(dir, "$key.tmp")
            tmp.deleteRecursively()
            tmp.mkdirs()
            var m: OcrModel? = null
            try {
                gate.awaitQuiet(quietMs, 30_000)
                if (closed || !usable) return null
                val t0 = System.nanoTime()
                val opened = locked("編譯 $key") { accel.open(model, shape, strict = true, saveTo = File(tmp, MODEL), bestOnly = key.startsWith("rec-")) }
                m = opened
                val ms = (System.nanoTime() - t0) / 1_000_000
                val isDet = key.startsWith("det-")
                val want = if (isDet) cpuDet.run(sample, shape) else cpuRec.runArgmax(sample, shape)
                val got = mine("試跑 $key") {
                    call("試跑 $key") { if (isDet) opened.run(sample, shape) else opened.runArgmax(sample, shape) }
                } ?: return null.also { if (!hung) closeQuietly(opened) }
                val same = if (isDet) sameMap(want, got) else sameText(want, got)
                log("$key 編譯 $ms ms，和 CPU 一致 ${"%.0f".format(same * 100)}%")
                if (same < SAME) {
                    rejected += key
                    closeQuietly(opened)
                    return null
                }
                if (File(tmp, MODEL).isFile) {
                    File(tmp, DONE).writeText("ok")
                    d.deleteRecursively()
                    tmp.renameTo(d)
                }
                return opened
            } catch (t: Throwable) {
                log("$key 編譯失敗（${t.message}）")
                if (AccelOcr.interrupted(t)) fail("NPU 那端的程式中斷（編譯 $key，錯誤 1007）") else rejected += key
                m?.let(::closeQuietly)
                return null
            } finally {
                tmp.deleteRecursively()
            }
        }

        private fun closeQuietly(m: OcrModel) {
            runCatching { locked("關閉") { m.close() } }
        }

        private fun report() {
            if (dead != null || closed) return
            val ok = models.keys.sorted()
            val bad = rejected.sorted().joinToString("、", transform = ::label)
            _status.value = when {
                ok.isEmpty() && bad.isNotEmpty() -> Status(Phase.FAILED, "這支手機上不能用（$bad），用 CPU")
                ok.isEmpty() -> IDLE
                else -> {
                    val rec = ok.count { it.startsWith("rec-") }
                    val det = ok.count { it.startsWith("det-") }
                    Status(
                        Phase.READY,
                        "使用中（讀字 $rec 種寬度、找字 $det 種畫面大小）" + if (bad.isEmpty()) "" else "；用 CPU 的：$bad",
                    )
                }
            }
        }

        /** 不用了：排隊中的不做，已經開的都關掉。 */
        internal fun close() {
            closed = true
            queue(evenClosed = true) {
                if (!hung) models.values.forEach(::closeQuietly)
                models.clear()
            }
        }

        private fun queue(evenClosed: Boolean = false, block: () -> Unit) {
            prep.execute {
                if (closed && !evenClosed) return@execute
                try {
                    block()
                } catch (t: Throwable) {
                    log("背景準備失敗（$t）")
                }
            }
        }

        private fun <T> locked(what: String, block: () -> T): T = mine(what) {
            var out: Result<T>? = null
            guarded(what) { out = runCatching(block) }
            out!!.getOrThrow()
        }

        /** 等到輪到我們用 NPU（載入翻譯模型最久 [GATE_MS]）。 */
        private fun <T> mine(what: String, block: () -> T): T {
            check(gate.enter("文字辨識：$what", GATE_MS)) { "一直輪不到用 NPU" }
            try {
                return block()
            } finally {
                gate.leave()
            }
        }
    }

    /** [id] 這個模型的 CPU 版已經載入：準備它的 NPU 版。用完要 [detach]。 */
    fun attach(id: String, det: File, rec: File, cpuDet: OcrModel, cpuRec: OcrModel): Attached =
        Attached(id, det, rec, cpuDet, cpuRec).also { if (usable) it.loadSaved() }

    fun detach(a: Attached) {
        a.close()
        if (dead == null) _status.value = IDLE
    }

    companion object {
        /** 讀字的寬度（高 48）。一行字多半在 640 以內。電腦上比對：補到這些寬度和原本的結果只差全形／半形符號。 */
        val REC_WIDTHS = listOf(160, 320, 640, 1280)
        private const val DET_SEEN = 2

        /** 螢幕直的、橫的，加上鏡頭直的、橫的。關閉模型時 NPU 曾經中斷（見 docs/手機推論實測報告.md），所以盡量不要關。 */
        private const val MAX_DET = 4
        private const val MAX_DET_SAVED = 4
        private const val GATE_MS = 60_000L

        /** 找字的畫面最大多少像素（漫畫版最大 960×960；實測過 544×1248）。 */
        private const val MAX_DET_PIXELS = 960 * 960
        private const val MODEL = "m.onnx"
        private const val DONE = "ok"

        /** 上次開 App 時，載入它的時候 NPU 中斷了。 */
        private const val CRASHED = "crashed"
        private const val MAX_EVENTS = 24

        /** 和 CPU 的結果至少要這麼像才用。 */
        private const val SAME = 0.9

        private val IDLE = Status(Phase.WAITING, "還沒準備：第一次用相機或螢幕翻譯時會在背景準備（約 10 秒），之前先用 CPU")

        private fun label(key: String) = if (key.startsWith("det-")) "找字 ${key.removePrefix("det-")}" else "讀字 寬 ${key.removePrefix("rec-")}"

        /** 從一批裡拿出第 [row] 行，右邊補 0 到 [width]。 */
        internal fun padRow(input: FloatArray, row: Int, shape: IntArray, width: Int): FloatArray {
            val (_, c, h, w) = shape.toList()
            val out = FloatArray(c * h * width)
            for (y in 0 until c * h) System.arraycopy(input, (row * c * h + y) * w, out, y * width, w)
            return out
        }

        /** 第 0 行只留左邊 [width]。 */
        internal fun cutRow(input: FloatArray, shape: IntArray, width: Int): FloatArray {
            val (_, c, h, w) = shape.toList()
            val out = FloatArray(c * h * width)
            for (y in 0 until c * h) System.arraycopy(input, y * w, out, y * width, width)
            return out
        }

        /** 讀字：每一格選的字有多少一樣（0～1）。 */
        internal fun sameText(a: Tensor, b: Tensor): Double {
            if (!a.shape.contentEquals(b.shape)) return 0.0
            val steps = a.data.size / 2
            if (steps == 0) return 0.0
            return (0 until steps).count { a.data[it * 2] == b.data[it * 2] } / steps.toDouble()
        }

        /** 找字：兩張「這裡有字」的圖重疊多少（交集除以聯集）；都沒有字算一樣。 */
        internal fun sameMap(a: Tensor, b: Tensor): Double {
            if (a.data.size != b.data.size) return 0.0
            var both = 0
            var any = 0
            for (i in a.data.indices) {
                val x = a.data[i] > 0.2f
                val y = b.data[i] > 0.2f
                if (x && y) both++
                if (x || y) any++
            }
            return if (any < a.data.size / 5000) 1.0 else both / any.toDouble()
        }
    }
}
