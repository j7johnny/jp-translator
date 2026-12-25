package tw.jptranslator

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.NpuGate
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.ocr.AccelOcr
import tw.jptranslator.engine.ocr.NpuOcr
import tw.jptranslator.engine.ocr.NpuOcr.Phase
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.ocr.paddle.OcrModel
import tw.jptranslator.engine.ocr.paddle.Tensor
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** 文字辨識放到 NPU：還沒準備好、讓給翻譯、出錯、沒有回應、存檔壞掉，結果都要照樣出得來。 */
class NpuOcrTest {
    private val root = File(System.getProperty("java.io.tmpdir"), "npuocr-${System.nanoTime()}").apply { mkdirs() }
    private val detFile = File(root, "det").apply { writeText("det") }
    private val recFile = File(root, "rec").apply { writeText("rec!") }
    private val cache = File(root, "cache")

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    /** 假的模型：找字是「輸入的第一個顏色 > 0 的地方有字」，讀字是「每 4 格一個位置，選第一列的值」。 */
    private open class Fake(val name: String, val runs: MutableList<String>) : OcrModel {
        @Volatile
        var closed = false

        override fun run(input: FloatArray, shape: IntArray): Tensor {
            check(!closed) { "$name 已經關掉" }
            runs += name
            val n = shape[2] * shape[3]
            return Tensor(intArrayOf(1, 1, shape[2], shape[3]), FloatArray(n) { if (input[it] > 0) 1f else 0f })
        }

        override fun runArgmax(input: FloatArray, shape: IntArray): Tensor {
            check(!closed) { "$name 已經關掉" }
            runs += "$name×${shape[0]}"
            val steps = shape[3] / 4
            val one = input.size / shape[0]
            return Tensor(intArrayOf(shape[0], steps, 2), FloatArray(shape[0] * steps * 2) { i ->
                val row = i / (steps * 2)
                val k = i % (steps * 2)
                if (k % 2 == 0) input[row * one + k / 2 * 4] else 1f
            })
        }

        override fun close() {
            closed = true
        }
    }

    private inner class FakeAccel : AccelOcr {
        override val version = "v1"
        val runs = CopyOnWriteArrayList<String>()
        val opened = CopyOnWriteArrayList<Fake>()
        val log = CopyOnWriteArrayList<String>()

        /** 編譯出來的模型要怎麼壞。 */
        var broken: (() -> Unit)? = null
        var wrong = false
        var savedBroken = false

        /** 接下來幾次載入會遇到 NPU 中斷。 */
        var interruptions = 0
        var compileInterrupted = false

        private fun make(): OcrModel = object : Fake("npu", runs) {
            override fun run(input: FloatArray, shape: IntArray): Tensor {
                broken?.invoke()
                return super.run(input, shape).also { if (wrong) it.data.fill(1f) }
            }

            override fun runArgmax(input: FloatArray, shape: IntArray): Tensor {
                broken?.invoke()
                return super.runArgmax(input, shape).also { if (wrong) it.data.fill(9f) }
            }
        }.also { opened += it }

        override fun open(model: File, shape: IntArray, strict: Boolean, saveTo: File?, bestOnly: Boolean): OcrModel {
            if (compileInterrupted) error("QNN finalize failed. Error code: 1007")
            assertEquals(model.name == "rec", bestOnly)
            log += "編譯 ${model.name} ${shape.joinToString("x")}"
            saveTo!!.writeText("m")
            File(saveTo.parentFile, "m_qnn.bin").writeText("weights")
            return make()
        }

        override fun openSaved(saved: File): OcrModel {
            log += "載入 ${saved.parentFile!!.name}"
            if (savedBroken) error("版本不合")
            if (interruptions > 0) {
                interruptions--
                error("LoadCachedQnnContextFromBuffer Failed to create context from binary. Error code: 1007")
            }
            check(File(saved.parentFile, "m_qnn.bin").isFile)
            return make()
        }
    }

    private val cpuRuns = CopyOnWriteArrayList<String>()
    private val cpu = Fake("cpu", cpuRuns)
    private val accel = FakeAccel()
    private var on = true
    private var translating = false
    private val gate = NpuGate()
    private var hungNote = ""
    private fun npu() = NpuOcr(accel, cache, { on }, { translating }, timeoutMs = 300, recoverMs = 10, quietMs = 0, gate = gate, onHung = { hungNote = it })
    private fun NpuOcr.start() = attach("manga", detFile, recFile, cpu, cpu)

    private val page = IntArray(4).also { it[0] = 1; it[1] = 3; it[2] = 64; it[3] = 32 }
    private val picture = FloatArray(3 * 64 * 32) { if (it % 5 == 0) 1f else -1f }
    private fun rows(n: Int, w: Int) = FloatArray(n * 3 * 48 * w) { 1f + it / (3 * 48 * w) * 10 + (it % w) / 4 }

    /** 看兩次畫面、讀一批字，等背景準備好。 */
    private fun NpuOcr.warm(a: NpuOcr.Attached) {
        repeat(2) { a.det.run(picture, page) }
        a.rec.runArgmax(rows(3, 320), intArrayOf(3, 3, 48, 320))
        awaitPrepared()
        accel.runs.clear()
        cpuRuns.clear()
    }

    @Test
    fun cpuFirstThenNpuWithSameResults() {
        val n = npu()
        val a = n.start()
        // 畫面大小只看過一次還不編譯
        a.det.run(picture, page)
        n.awaitPrepared()
        assertTrue(accel.log.isEmpty())
        assertEquals(8, a.rec.rowsPerRun)
        n.warm(a)
        assertEquals(Phase.READY, n.status.value.phase)
        assertEquals(1, accel.log.count { it.startsWith("編譯 det") })
        assertEquals(setOf("1x3x48x160", "1x3x48x320", "1x3x48x640", "1x3x48x1280"), accel.log.filter { "rec" in it }.map { it.substringAfterLast(' ') }.toSet())

        a.beginPage()
        assertEquals(1, a.rec.rowsPerRun)
        assertArrayEquals(cpu.run(picture, page).data, a.det.run(picture, page).data, 0f)
        // 寬 100 的一行放進 160 的
        val t = a.rec.runArgmax(rows(1, 100), intArrayOf(1, 3, 48, 100))
        assertEquals(40, t.shape[1])
        assertEquals(rows(1, 100)[96], t.data[24 * 2], 0f)
        assertEquals(0f, t.data[25 * 2], 0f)
        assertEquals("NPU", a.where())
        // 比最寬的還寬：CPU
        a.rec.runArgmax(rows(1, 1500), intArrayOf(1, 3, 48, 1500))
        assertEquals("NPU＋CPU", a.where())
    }

    @Test
    fun savedModelsAreReusedAndBrokenOnesAreRebuilt() {
        val first = npu()
        first.warm(first.start())
        accel.log.clear()
        // 下次開 App：直接載入，不用編譯
        val second = npu()
        val b = second.start()
        second.awaitPrepared()
        assertEquals(Phase.READY, second.status.value.phase)
        assertEquals(5, accel.log.size)
        assertTrue(accel.log.all { it.startsWith("載入") })
        b.beginPage()
        b.det.run(picture, page)
        assertEquals("NPU", b.where())
        // 系統更新後存檔不能用：重新編譯
        accel.savedBroken = true
        accel.log.clear()
        val third = npu()
        val c = third.start()
        third.awaitPrepared()
        assertEquals(Phase.WAITING, third.status.value.phase)
        third.warm(c)
        assertEquals(5, accel.log.count { it.startsWith("編譯") })
        assertEquals(Phase.READY, third.status.value.phase)
    }

    /** NPU 那端的程式中斷（錯誤 1007）多半不是檔案的錯：等一下再試，不要急著把存檔刪掉重新編譯。 */
    @Test
    fun interruptedNpuKeepsTheFilesAndTriesAgain() {
        val first = npu()
        first.warm(first.start())
        fun saved() = cache.walk().count { it.name == "ok" }
        // 中斷一次：等一下再試就好了
        accel.interruptions = 1
        val second = npu()
        second.start()
        second.awaitPrepared()
        assertEquals(Phase.READY, second.status.value.phase)
        assertEquals(1, second.history.count { "再試一次" in it })
        // 一直中斷：這次用 CPU，不再碰 NPU，存檔留著
        accel.interruptions = 2
        accel.log.clear()
        val third = npu()
        val c = third.start()
        third.warm(c)
        assertEquals(Phase.FAILED, third.status.value.phase)
        assertEquals(2, accel.log.size)
        assertEquals(5, saved())
        assertArrayEquals(cpu.run(picture, page).data, c.det.run(picture, page).data, 0f)
        // 下次開 App 同一個還是這樣：那個檔案才刪掉
        accel.interruptions = 2
        npu().apply { start(); awaitPrepared() }
        assertEquals(4, saved())
        // 再下次：其他四個直接用，少的那個重新編譯
        accel.log.clear()
        val last = npu()
        last.warm(last.start())
        assertEquals(Phase.READY, last.status.value.phase)
        assertEquals(1, accel.log.count { it.startsWith("編譯") })
        assertEquals(5, saved())
    }

    @Test
    fun interruptedWhileCompilingStopsRightAway() {
        accel.compileInterrupted = true
        val n = npu()
        val a = n.start()
        n.warm(a)
        assertEquals(Phase.FAILED, n.status.value.phase)
        assertFalse(n.usable)
        // 只試一次，不會每一種大小都去撞
        assertEquals(1, n.history.count { "編譯失敗" in it })
        assertFalse(AccelOcr.interrupted(IllegalStateException("QNN graph execute error 1003")))
        assertFalse(AccelOcr.interrupted(IllegalStateException("shape 1007x48")))
    }

    @Test
    fun givesWayToTranslationAndRespectsTheSwitch() {
        val n = npu()
        val a = n.start()
        n.warm(a)
        translating = true
        assertEquals(8, a.rec.rowsPerRun)
        a.beginPage()
        a.det.run(picture, page)
        assertEquals("CPU", a.where())
        translating = false
        on = false
        a.beginPage()
        a.det.run(picture, page)
        assertEquals("CPU", a.where())
        assertTrue(accel.runs.isEmpty())
    }

    /** 正在載入翻譯模型：文字辨識不碰 NPU，等對方用完才準備；這段時間照樣用 CPU 讀得出來。 */
    @Test
    fun waitsForItsTurnBeforeTouchingTheNpu() {
        val n = npu()
        val a = n.start()
        assertTrue(gate.enter("載入翻譯模型", 0))
        repeat(2) { a.det.run(picture, page) }
        a.rec.runArgmax(rows(3, 320), intArrayOf(3, 3, 48, 320))
        Thread.sleep(200)
        assertTrue(accel.log.isEmpty())
        gate.leave()
        n.awaitPrepared()
        assertEquals(5, accel.log.size)
        // 準備好之後也一樣：輪不到就用 CPU，不等
        assertTrue(gate.enter("翻譯", 0))
        a.beginPage()
        a.det.run(picture, page)
        assertEquals("CPU", a.where())
        gate.leave()
        a.beginPage()
        a.det.run(picture, page)
        assertEquals("NPU", a.where())
        assertTrue(gate.report(), "文字辨識：編譯 det-32x64" in gate.report())
    }

    @Test
    fun resultsThatDifferFromCpuAreNeverUsed() {
        accel.wrong = true
        val n = npu()
        val a = n.start()
        n.warm(a)
        assertEquals(Phase.FAILED, n.status.value.phase)
        assertTrue(accel.opened.all { it.closed })
        a.beginPage()
        a.det.run(picture, page)
        assertEquals("CPU", a.where())
        // 沒有留下存檔，下次才會再試
        assertTrue(cache.walk().none { it.isFile })
    }

    @Test
    fun errorWhileRunningFallsBackInTheSameCall() {
        val n = npu()
        val a = n.start()
        n.warm(a)
        accel.broken = { error("QNN graph execute error 1003") }
        assertArrayEquals(cpu.run(picture, page).data, a.det.run(picture, page).data, 0f)
        assertEquals(Phase.FAILED, n.status.value.phase)
        assertFalse(n.usable)
        n.detach(a)
        n.awaitPrepared()
        assertTrue(accel.opened.all { it.closed })
    }

    @Test
    fun hungNpuIsAbandonedNotClosed() {
        val n = npu()
        val a = n.start()
        n.warm(a)
        val stuck = java.util.concurrent.CountDownLatch(1)
        accel.broken = { stuck.await() }
        val t0 = System.nanoTime()
        assertArrayEquals(cpu.run(picture, page).data, a.det.run(picture, page).data, 0f)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_000)
        assertEquals("找字", hungNote)
        // 卡住的執行緒還在用：不能關；按「再試一次」也沒用，要重新開 App
        n.detach(a)
        n.awaitPrepared()
        assertTrue(accel.opened.none { it.closed })
        n.retry()
        assertFalse(n.usable)
        stuck.countDown()
    }

    /** 在這一步當掉，下次只停用文字辨識的 NPU，不能連累 CPU 版和 NPU 翻譯。 */
    @Test
    fun crashMarkIsNotMistakenForOthers() {
        assertFalse(OcrEngine.OCR_STEP in OcrEngine.NPU_STEP)
        assertFalse(LocalLlm.NPU_MARK in OcrEngine.NPU_STEP)
    }

    @Test
    fun detachClosesEverythingAndKeepsTheFiles() {
        val n = npu()
        val a = n.start()
        n.warm(a)
        n.detach(a)
        n.awaitPrepared()
        assertEquals(5, accel.opened.size)
        assertTrue(accel.opened.all { it.closed })
        assertEquals(5, cache.walk().count { it.name == "ok" })
        // 關掉之後還在進行的那一次照樣出得來
        assertEquals(64 * 32, a.det.run(picture, page).data.size)
    }
}
