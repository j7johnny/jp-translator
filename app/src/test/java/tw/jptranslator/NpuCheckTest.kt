package tw.jptranslator

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import tw.jptranslator.core.NpuCheckState
import tw.jptranslator.engine.npu.NpuBlocker
import tw.jptranslator.engine.npu.NpuCheck
import tw.jptranslator.engine.npu.NpuCheckEnv
import tw.jptranslator.engine.npu.NpuCheckReport
import tw.jptranslator.engine.npu.NpuCheckStore
import tw.jptranslator.engine.npu.NpuChip
import tw.jptranslator.engine.npu.NpuClip
import tw.jptranslator.engine.npu.NpuItem
import tw.jptranslator.engine.npu.NpuItemResult
import tw.jptranslator.engine.npu.NpuItemStatus
import tw.jptranslator.engine.npu.NpuJudge
import tw.jptranslator.engine.npu.NpuLimits
import tw.jptranslator.engine.npu.NpuLoad
import tw.jptranslator.engine.npu.NpuModel
import tw.jptranslator.engine.npu.NpuPage
import tw.jptranslator.engine.npu.NpuSaved
import tw.jptranslator.engine.npu.NpuText
import tw.jptranslator.engine.npu.NpuUse
import tw.jptranslator.engine.npu.NpuWhere

/**
 * NPU 檢測的流程和判定（設計規格 S10）：用假的手機和引擎跑，不需要 Android。
 * 假的引擎用自己的時鐘：每做一件事就把時鐘往前撥固定的時間，所以量到的時間每次都一樣。
 */
class NpuCheckTest {

    private class FakeStore(var saved: NpuSaved = NpuSaved(), var marker: Int? = null) : NpuCheckStore {
        val marks = ArrayList<Int>()
        val saves = ArrayList<NpuSaved>()
        override fun running(): Int? = marker
        override fun markRunning(number: Int) {
            marker = number
            marks += number
        }

        override fun clearRunning() {
            marker = null
        }

        override fun load(): NpuSaved = saved
        override fun save(saved: NpuSaved) {
            this.saved = saved
            saves += saved
        }

        val report: NpuCheckReport get() = NpuCheckReport.decode(saved.report)!!
    }

    private class FakeEnv(val store: FakeStore) : NpuCheckEnv {
        var clock = 0L
        var battery: Int? = 80
        var video = false
        var others = emptyList<String>()
        var chip = NpuChip("QTI SM8750", true)
        var models: Map<NpuUse, NpuModel> = NpuUse.entries.associateWith { NpuModel("a", "模型甲") }
        val missing = HashMap<NpuItem, String>()

        /** 放上 NPU 的結果。 */
        var npuLoad: (NpuModel) -> NpuLoad = { NpuLoad(NpuWhere.NPU) }

        /** 一句在 NPU／CPU 上各花多久。 */
        var npuMs = 300L
        var cpuMs = 600L
        var ocrMs = 100L
        var asrMs = 200L

        /** 第幾次（從 0 開始）語音辨識要多花幾倍的時間、聽到什麼。 */
        var asrSlow: (Int) -> Int = { 1 }
        var heard: (Int, NpuClip) -> String = { _, clip -> clip.anchors.joinToString("、") + "。" }
        var translation: (NpuWhere, NpuUse, String) -> String = { _, _, _ -> "好的，這句話已經翻譯成中文了。" }

        /** 實際在哪裡算的（預設就是要求的地方）。 */
        var actually: (NpuWhere) -> NpuWhere = { it }
        var accuracy = 0.97f

        /** 用的是手機內建的文字辨識（沒下載文字辨識模型）。 */
        var builtInOcr = false

        /** 一邊翻譯時的那一次辨識的正確率；null 是和 [accuracy] 一樣。 */
        var accuracyWhileTranslating: Float? = null
        private var reads = 0

        /** 做到這件事時卡住不動（例如 "translate:NPU:VISION"），直到被取消。 */
        var hangAt: String? = null
        val reached = CompletableDeferred<Unit>()

        val calls = ArrayList<String>()
        var asrCalls = 0
        var restored = 0
        var busyOpen = 0
        var busyMax = 0

        /** 每做一件事都檢查一次（預設：檢測期間 NPU 加速一定是關的、「正在跑」的記號一定在）。 */
        var check: (String) -> Unit = { op ->
            assertFalse("檢測期間不能讓其他功能用 NPU（$op）", store.saved.enabled)
            assertNotNull("做 $op 之前要先寫下正在跑第幾項", store.marker)
        }

        private suspend fun op(name: String) {
            calls += name
            check(name)
            if (name == hangAt) {
                reached.complete(Unit)
                awaitCancellation()
            }
        }

        override fun now(): Long = clock
        override fun batteryPercent(): Int? = battery
        override fun videoRunning(): Boolean = video
        override fun obstacles(): List<String> = others
        override fun chip(): NpuChip = chip
        override fun model(use: NpuUse): NpuModel? = models[use]
        override fun missing(item: NpuItem): String? = missing[item]
        override fun sentences(): List<String> = SENTENCES

        override suspend fun load(model: NpuModel, where: NpuWhere): NpuLoad {
            op("load:${where.name}")
            clock += 50
            return if (where == NpuWhere.NPU) npuLoad(model) else NpuLoad(NpuWhere.CPU)
        }

        override suspend fun translate(model: NpuModel, where: NpuWhere, text: String, use: NpuUse): NpuText {
            op("translate:${where.name}:${use.name}")
            clock += if (where == NpuWhere.NPU) npuMs else cpuMs
            return NpuText(translation(where, use, text), actually(where))
        }

        override suspend fun readTestImage(): NpuPage {
            op("ocr")
            clock += ocrMs
            val now = if (reads++ == 0) accuracy else accuracyWhileTranslating ?: accuracy
            return NpuPage(listOf("設定", "お知らせはありません", "もう一度お試しください"), now, "假的文字辨識・CPU", builtIn = builtInOcr)
        }

        override fun clips(): List<NpuClip> = CLIPS

        override suspend fun transcribe(clip: NpuClip): String {
            val n = asrCalls++
            op("asr")
            clock += asrMs * asrSlow(n)
            return heard(n, clip)
        }

        override fun busy(): AutoCloseable {
            busyOpen++
            busyMax = maxOf(busyMax, busyOpen)
            return AutoCloseable { busyOpen-- }
        }

        override suspend fun restore() {
            restored++
        }
    }

    private class Kit(saved: NpuSaved = NpuSaved(), marker: Int? = null, limits: NpuLimits = NpuLimits()) {
        val store = FakeStore(saved, marker)
        val env = FakeEnv(store)

        /** 用到 start() 的測試才需要真的執行緒；run() 直接在測試的執行緒上跑。 */
        val scope = CoroutineScope(Dispatchers.Default)
        val check by lazy { NpuCheck(env, store, scope, limits, version = "2.0.0-test", wallClock = { 1_000L }) }

        fun run(): NpuCheckReport = runBlocking { withTimeout(20_000) { check.run() } }

        fun status(item: NpuItem): NpuItemStatus = store.report.result(item)!!.status
        fun note(item: NpuItem): String = store.report.result(item)!!.note
    }

    // ── 整個流程 ────────────────────────────────────────────────

    /** 全部通過而且比較快 - 可以用，但不會自動打開 */
    @Test
    fun allPassAndFaster_usableButNotAutoEnabled() {
        val k = Kit()
        val report = k.run()

        assertEquals(NpuCheckState.PASSED, report.state)
        assertEquals(NpuCheckState.PASSED, k.store.saved.state)
        assertTrue(k.store.saved.visionOk)
        assertTrue(k.store.saved.speechOk)
        assertFalse("通過了也要使用者自己打開", k.store.saved.enabled)
        NpuItem.entries.forEach { assertEquals(it.title, NpuItemStatus.PASSED, k.status(it)) }

        // 3、4、5 都有兩邊的時間，而且 NPU 比較短
        for (item in listOf(NpuItem.TRANSLATE, NpuItem.VISION, NpuItem.SPEECH)) {
            val r = report.result(item)!!
            assertTrue("${item.title} 要有兩邊的時間", r.compared)
            assertTrue("${item.title}：NPU ${r.npuMs} 要比 CPU ${r.cpuMs} 短", r.npuMs < r.cpuMs)
        }
        // 只翻譯：8 句，一句 300／600 毫秒
        assertEquals(8 * 300L, report.result(NpuItem.TRANSLATE)!!.npuMs)
        assertEquals(8 * 600L, report.result(NpuItem.TRANSLATE)!!.cpuMs)

        // 每一項開始前都寫下「正在跑第幾項」，最後清掉
        assertEquals(listOf(1, 2, 3, 4, 5, NpuItem.CLEANUP), k.store.marks)
        assertNull(k.store.marker)
        assertEquals("檢測完要把模型放回原位", 1, k.env.restored)
        assertNull("跑完就不是進行中", k.check.progress.value)
        assertEquals(0, k.env.busyOpen)
        assertTrue("看圖那一項要同時放假負載", k.env.busyMax >= 1)

        // 存起來的報告讀得回來；原始輸出（譯文、時間）都在
        val saved = k.store.report
        assertEquals(report, saved)
        assertEquals("QTI SM8750", saved.chip)
        assertEquals("2.0.0-test", saved.version)
        val text = saved.text("離線蒟蒻")
        assertTrue(text, "好的，這句話已經翻譯成中文了。" in text)
        assertTrue(text, SENTENCES.first() in text)
        assertTrue(text, "アメリカで英語を" in text)
        assertTrue(text, "模型甲" in text)
    }

    /** 每一種用法用它自己的翻譯模型來測 */
    @Test
    fun eachUseIsCheckedWithItsOwnModel() {
        val k = Kit()
        k.env.models = mapOf(NpuUse.TEXT to NpuModel("t", "文字用"), NpuUse.VISION to NpuModel("v", "看圖用"), NpuUse.SPEECH to NpuModel("s", "聽聲音用"))
        val loaded = ArrayList<String>()
        k.env.npuLoad = { loaded += it.id; NpuLoad(NpuWhere.NPU) }
        val report = k.run()
        assertEquals(NpuCheckState.PASSED, report.state)
        assertEquals(listOf("t", "v", "s"), loaded)
        assertTrue("看圖用" in report.result(NpuItem.VISION)!!.detail.joinToString())
        assertTrue("聽聲音用" in report.result(NpuItem.SPEECH)!!.detail.joinToString())
    }

    /** 都通過但沒有比較快 - 可以開，結果是「沒有比較快」 */
    @Test
    fun allPassButNotFaster_isSlower() {
        val k = Kit()
        k.env.npuMs = 600
        k.env.cpuMs = 500
        val report = k.run()
        assertEquals(NpuCheckState.SLOWER, report.state)
        assertTrue(report.state.usable)
        assertTrue(k.store.saved.visionOk && k.store.saved.speechOk)
        assertFalse(k.store.saved.enabled)
    }

    /** 只快一點點不算比較快 */
    @Test
    fun slightlyFasterIsNotFaster() {
        val k = Kit()
        k.env.npuMs = 570 // 快不到一成
        k.env.cpuMs = 600
        assertEquals(NpuCheckState.SLOWER, k.run().state)
    }

    /** 聽聲音被拖慢 - 是速度的事：寫成備註，這種用法還是可以用 NPU */
    @Test
    fun speechDragged_isARemarkNotAFailure() {
        val k = Kit()
        // 前四次是暖機和單獨辨識；之後（邊聽邊翻）語音辨識慢成五倍
        k.env.asrSlow = { n -> if (n >= 4) 5 else 1 }
        val report = k.run()
        assertTrue(report.state.usable)
        assertTrue(k.store.saved.visionOk)
        assertTrue(k.store.saved.speechOk)
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.VISION))
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.SPEECH))
        assertTrue(k.note(NpuItem.SPEECH), "語音辨識變慢了" in k.note(NpuItem.SPEECH))
    }

    /** 一邊翻譯一邊聽就聽錯 - 寫成備註，不算沒過 */
    @Test
    fun speechMisheardWhileTranslating_isARemark() {
        val k = Kit()
        k.env.heard = { n, clip -> if (n >= 4) "えーと" else clip.anchors.joinToString("、") }
        val report = k.run()
        assertTrue(report.state.usable)
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.SPEECH))
        assertTrue(k.note(NpuItem.SPEECH), "聽錯" in k.note(NpuItem.SPEECH))
    }

    /** 語音辨識和翻譯加起來跟不上聲音 - 寫成備註，不算沒過 */
    @Test
    fun speechCannotKeepUp_isARemark() {
        val k = Kit()
        // 單獨跑就這麼慢（不是互相拖慢），但處理的時間超過聲音長度的一半
        k.env.asrMs = 4_000
        val report = k.run()
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.SPEECH))
        assertTrue(k.note(NpuItem.SPEECH), "處理得比較慢" in k.note(NpuItem.SPEECH))
        assertTrue(report.state.usable)
        assertTrue(k.store.saved.speechOk)
    }

    /** 看圖的譯文不正常 - 部分通過，只有聽聲音放行 */
    @Test
    fun visionTranslationBroken_partialSpeechOnly() {
        val k = Kit()
        k.env.translation = { where, use, _ ->
            if (where == NpuWhere.NPU && use == NpuUse.VISION) "設定設定設定設定設定設定" else "好的，這句話已經翻譯成中文了。"
        }
        val report = k.run()
        assertEquals(NpuCheckState.PARTIAL, report.state)
        assertFalse(k.store.saved.visionOk)
        assertTrue(k.store.saved.speechOk)
        assertTrue(k.note(NpuItem.VISION), "重複" in k.note(NpuItem.VISION))
    }

    /** 沒下載文字辨識模型 - 用手機內建的測，正確率不高也不算沒過（只和它自己比） */
    @Test
    fun visionWithBuiltInOcr_isTestedNotSkipped() {
        val k = Kit()
        k.env.builtInOcr = true
        k.env.accuracy = 0.6f
        k.run()
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.VISION))
    }

    /** 手機內建的文字辨識，一邊翻譯時明顯變差 - 寫成備註 */
    @Test
    fun visionWithBuiltInOcr_remarksWhenTranslatingHurtsIt() {
        val k = Kit()
        k.env.builtInOcr = true
        k.env.accuracy = 0.9f
        k.env.accuracyWhileTranslating = 0.4f
        k.run()
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.VISION))
        assertTrue(k.note(NpuItem.VISION), "變差" in k.note(NpuItem.VISION))
    }

    /** 測試圖辨識錯太多 - 速度還是量得到，寫成備註 */
    @Test
    fun visionOcrWrong_isARemark() {
        val k = Kit()
        k.env.accuracy = 0.5f
        k.run()
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.VISION))
        assertTrue(k.note(NpuItem.VISION), "沒有全部辨識對" in k.note(NpuItem.VISION))
        assertTrue(k.store.saved.visionOk)
    }

    /** 整頁裡只有一句沒翻（實機上遇到的：第 10 句還是日文）- 不算沒過，寫成備註，速度照樣量 */
    @Test
    fun visionOneLineLeftUntranslated_passesWithRemark() {
        val k = Kit()
        k.env.translation = { where, use, text ->
            if (where == NpuWhere.NPU && use == NpuUse.VISION && text == "設定") "ご利用ありがとうございます" else "好的，這句話已經翻譯成中文了。"
        }
        val report = k.run()
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.VISION))
        assertTrue(k.note(NpuItem.VISION), "3 句裡有 1 句譯文不太對" in k.note(NpuItem.VISION))
        assertTrue(k.note(NpuItem.VISION), "同樣的句子 CPU 上都正常" in k.note(NpuItem.VISION))
        assertTrue(report.result(NpuItem.VISION)!!.compared)
        assertTrue(k.store.saved.visionOk)
    }

    /** CPU 上也一樣沒翻 - 是模型本身的問題，備註會說 */
    @Test
    fun lineUntranslatedOnCpuToo_isTheModelNotTheNpu() {
        val k = Kit()
        k.env.translation = { _, use, text ->
            if (use == NpuUse.VISION && text == "設定") "ご利用ありがとうございます" else "好的，這句話已經翻譯成中文了。"
        }
        k.run()
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.VISION))
        assertTrue(k.note(NpuItem.VISION), "CPU 上也一樣" in k.note(NpuItem.VISION))
    }

    /** 壞掉的門檻：兩句以上而且超過四分之一 */
    @Test
    fun tooManyBad_needsTwoAndMoreThanAQuarter() {
        assertFalse(NpuJudge.tooManyBad(0, 10))
        assertFalse(NpuJudge.tooManyBad(1, 10))
        assertFalse(NpuJudge.tooManyBad(1, 2))
        assertFalse(NpuJudge.tooManyBad(2, 8))
        assertTrue(NpuJudge.tooManyBad(3, 8))
        assertTrue(NpuJudge.tooManyBad(2, 3))
        assertTrue(NpuJudge.tooManyBad(8, 8))
    }

    /** 每一種用法開了有沒有比較快，一種一句 */
    @Test
    fun effectsSayHowEachUseCompares() {
        assertEquals("NPU 快 2.0 倍", NpuJudge.speedWords(1_000, 2_000))
        assertEquals("和 CPU 差不多", NpuJudge.speedWords(2_300, 2_500))
        assertEquals("NPU 比較慢（CPU 快 1.5 倍）", NpuJudge.speedWords(3_000, 2_000))
        assertNull(NpuJudge.speedWords(0, 2_000))
        val lines = NpuJudge.effects(
            listOf(
                NpuItemResult(NpuItem.CHIP, NpuItemStatus.PASSED),
                NpuItemResult(NpuItem.LOAD, NpuItemStatus.PASSED),
                NpuItemResult(NpuItem.TRANSLATE, NpuItemStatus.PASSED, npuMs = 4_000, cpuMs = 4_500),
                NpuItemResult(NpuItem.VISION, NpuItemStatus.FAILED, "超過 120 秒沒有完成"),
                NpuItemResult(NpuItem.SPEECH, NpuItemStatus.SKIPPED, "還沒下載語音辨識模型"),
            ),
        )
        assertEquals(
            listOf("翻譯頁打字：NPU 快 1.1 倍", "相機、螢幕：沒過，維持用 CPU", "翻譯頁用說的、字幕、影片：這次沒有量（還沒下載語音辨識模型）"),
            lines,
        )
    }

    /** 缺語音辨識模型 - 那一項略過（量不到速度），但 NPU 還是可以用在那種用法 */
    @Test
    fun missingAsrModel_speechSkippedButStillAllowed() {
        val k = Kit()
        k.env.missing[NpuItem.SPEECH] = "還沒下載語音辨識模型"
        val report = k.run()
        assertTrue(report.state == NpuCheckState.PASSED || report.state == NpuCheckState.SLOWER)
        assertEquals(NpuItemStatus.SKIPPED, k.status(NpuItem.SPEECH))
        assertEquals("還沒下載語音辨識模型", k.note(NpuItem.SPEECH))
        assertTrue(k.store.saved.visionOk)
        assertTrue(k.store.saved.speechOk)
        assertFalse("略過的那一項不能動到語音辨識", "asr" in k.env.calls)
        assertEquals(mapOf(NpuItem.SPEECH to "還沒下載語音辨識模型"), k.check.willSkip())
    }

    /** 看圖和聽聲音都略過 - 只翻譯通過了就可以開，只是這兩種用法的速度沒量到 */
    @Test
    fun visionAndSpeechBothSkipped_stillUsable() {
        val k = Kit()
        k.env.missing[NpuItem.VISION] = "還沒下載文字辨識模型"
        k.env.missing[NpuItem.SPEECH] = "還沒下載語音辨識模型"
        val report = k.run()
        assertTrue(report.state.usable)
        assertTrue(k.store.saved.visionOk && k.store.saved.speechOk)
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.TRANSLATE))
    }

    /** 載入失敗 - 沒有通過，寫原因，後面的不跑 */
    @Test
    fun loadFails_failedWithReasonAndStops() {
        val k = Kit(saved = NpuSaved(NpuCheckState.PASSED, enabled = true))
        k.env.npuLoad = { NpuLoad(null, "翻譯模型放不上 NPU", "模型甲 不能放上 NPU：記憶體不足") }
        val report = k.run()
        assertEquals(NpuCheckState.FAILED, report.state)
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.CHIP))
        assertEquals(NpuItemStatus.FAILED, k.status(NpuItem.LOAD))
        assertEquals("翻譯模型放不上 NPU", k.note(NpuItem.LOAD))
        assertTrue("原始錯誤要留在詳細資訊裡", report.result(NpuItem.LOAD)!!.detail.any { "記憶體不足" in it })
        listOf(NpuItem.TRANSLATE, NpuItem.VISION, NpuItem.SPEECH).forEach { assertEquals(NpuItemStatus.WAITING, k.status(it)) }
        assertFalse("沒有任何翻譯", k.env.calls.any { it.startsWith("translate") })
        assertFalse("原本開著的，沒過就要關掉", k.store.saved.enabled)
        assertFalse(k.store.saved.visionOk || k.store.saved.speechOk)
        assertNull(k.store.marker)
        assertEquals(1, k.env.restored)
    }

    /** 載入時退回 CPU 也算載入失敗 */
    @Test
    fun loadFallsBackToCpu_failed() {
        val k = Kit()
        k.env.npuLoad = { NpuLoad(NpuWhere.CPU) }
        assertEquals(NpuCheckState.FAILED, k.run().state)
        assertTrue(k.note(NpuItem.LOAD), "退回 CPU" in k.note(NpuItem.LOAD))
    }

    /** 說是在 NPU 上翻，實際不是 - 只翻譯沒過 */
    @Test
    fun translatedOnCpuInsteadOfNpu_fails() {
        val k = Kit()
        k.env.actually = { NpuWhere.CPU }
        val report = k.run()
        assertEquals(NpuCheckState.FAILED, report.state)
        assertEquals(NpuItemStatus.FAILED, k.status(NpuItem.TRANSLATE))
        assertTrue(k.note(NpuItem.TRANSLATE), "不是在 NPU 上算的" in k.note(NpuItem.TRANSLATE))
    }

    /** 只翻譯的譯文是空白 - 沒有通過，看圖和聽聲音不用試 */
    @Test
    fun blankTranslation_failedAndSkipsRest() {
        val k = Kit()
        k.env.translation = { where, _, _ -> if (where == NpuWhere.NPU) "  " else "好的，這句話已經翻譯成中文了。" }
        val report = k.run()
        assertEquals(NpuCheckState.FAILED, report.state)
        assertTrue(k.note(NpuItem.TRANSLATE), "譯文不正常（例如第 1 句譯文是空白的）" in k.note(NpuItem.TRANSLATE))
        assertEquals(NpuItemStatus.WAITING, k.status(NpuItem.VISION))
        assertFalse("ocr" in k.env.calls)
    }

    /** 晶片不支援 - 不支援，什麼都不載入 */
    @Test
    fun chipUnsupported_loadsNothing() {
        val k = Kit()
        k.env.chip = NpuChip("Mediatek MT6989", false, "這支手機的晶片不是 Snapdragon，NPU 加速只支援 Snapdragon")
        val report = k.run()
        assertEquals(NpuCheckState.UNSUPPORTED, report.state)
        assertEquals(NpuItemStatus.FAILED, k.status(NpuItem.CHIP))
        assertEquals(NpuItemStatus.WAITING, k.status(NpuItem.LOAD))
        assertTrue(k.env.calls.none { it.startsWith("load") })
        assertFalse(k.store.saved.enabled)
        assertEquals("Mediatek MT6989", report.chip)
    }

    /** 驅動啟動不了 - 算在第 1 項，結果是不支援 */
    @Test
    fun driverFailsToStart_countsAsUnsupported() {
        val k = Kit()
        k.env.npuLoad = { NpuLoad(null, "NPU 的驅動程式啟動不了", "NPU（GenieX）無法初始化：libQnnHtp.so not found", driver = true) }
        val report = k.run()
        assertEquals(NpuCheckState.UNSUPPORTED, report.state)
        assertEquals(NpuItemStatus.FAILED, k.status(NpuItem.CHIP))
        assertEquals("NPU 的驅動程式啟動不了", k.note(NpuItem.CHIP))
        assertTrue(report.result(NpuItem.CHIP)!!.detail.any { "libQnnHtp.so" in it })
        assertEquals(NpuItemStatus.WAITING, k.status(NpuItem.LOAD))
    }

    // ── 逾時 ────────────────────────────────────────────────────

    /** 載入一直沒有回應 - 超過時間就算沒過，不會卡住 */
    @Test
    fun loadHangs_timesOut() {
        val k = Kit(limits = NpuLimits(loadMs = 100))
        k.env.hangAt = "load:NPU"
        val report = k.run()
        assertEquals(NpuCheckState.FAILED, report.state)
        assertTrue(k.note(NpuItem.LOAD), "沒有完成" in k.note(NpuItem.LOAD))
        assertNull(k.store.marker)
        assertEquals(1, k.env.restored)
    }

    /** 看圖時 NPU 沒有回應 - 這一項沒過，後面的 NPU 項目不再試 */
    @Test
    fun visionHangs_laterNpuItemsNotTried() {
        val k = Kit(limits = NpuLimits(pageMs = 100))
        k.env.hangAt = "translate:NPU:VISION"
        val report = k.run()
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.TRANSLATE))
        assertEquals(NpuItemStatus.FAILED, k.status(NpuItem.VISION))
        assertEquals(NpuItemStatus.FAILED, k.status(NpuItem.SPEECH))
        assertTrue(k.note(NpuItem.SPEECH), "沒有再試" in k.note(NpuItem.SPEECH))
        assertFalse("asr" in k.env.calls)
        assertEquals(NpuCheckState.FAILED, report.state)
        assertEquals(0, k.env.busyOpen)
    }

    /** CPU 的比較沒做完不影響通過，只是沒有長條 */
    @Test
    fun cpuComparisonUnfinished_stillPasses() {
        val k = Kit(limits = NpuLimits(translateMs = 100))
        k.env.hangAt = "translate:CPU:TEXT"
        val report = k.run()
        val r = report.result(NpuItem.TRANSLATE)!!
        assertEquals(NpuItemStatus.PASSED, r.status)
        assertFalse(r.compared)
        assertEquals(8 * 300L, r.npuMs)
        // 看圖、聽聲音照常跑
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.VISION))
        assertEquals(NpuItemStatus.PASSED, k.status(NpuItem.SPEECH))
        assertEquals(NpuCheckState.PASSED, report.state)
    }

    /** 收尾卡住也要結束 */
    @Test
    fun restoreHangs_stillFinishes() {
        val k = Kit(limits = NpuLimits(restoreMs = 100))
        val store = k.store
        val env = object : NpuCheckEnv by k.env {
            override suspend fun restore() = awaitCancellation()
        }
        val check = NpuCheck(env, store, k.scope, NpuLimits(restoreMs = 100))
        val report = runBlocking { withTimeout(20_000) { check.run() } }
        assertEquals(NpuCheckState.PASSED, report.state)
        assertNull(store.marker)
    }

    // ── 取消 ────────────────────────────────────────────────────

    /** 檢測中取消 - 設定和上次的結果恢復原樣 */
    @Test
    fun cancel_restoresSettingsAndLastResult() {
        val before = NpuSaved(NpuCheckState.SLOWER, visionOk = true, speechOk = true, report = NpuCheckReport(state = NpuCheckState.SLOWER).encode(), enabled = true)
        val k = Kit(saved = before)
        k.env.hangAt = "translate:NPU:VISION"
        runBlocking {
            withTimeout(20_000) {
                assertTrue(k.check.start().isEmpty())
                k.env.reached.await()
                val progress = k.check.progress.value!!
                assertEquals(NpuItemStatus.RUNNING, progress.items[NpuItem.VISION.ordinal].status)
                assertEquals(NpuItemStatus.PASSED, progress.items[NpuItem.TRANSLATE.ordinal].status)
                assertEquals(NpuItemStatus.WAITING, progress.items[NpuItem.SPEECH.ordinal].status)
                assertTrue(k.check.running)
                assertNotNull(k.check.busyMessage())
                assertFalse("檢測期間 NPU 加速是關的", k.store.saved.enabled)
                assertEquals(4, k.store.marker)
                // 進行中再按一次不會跑兩遍
                val calls = k.env.calls.size
                assertTrue(k.check.start().isEmpty())
                assertEquals(calls, k.env.calls.size)

                k.check.cancel()
                k.check.progress.first { it == null }
            }
        }
        assertEquals("取消之後和檢測前一模一樣", before, k.store.saved)
        assertNull("正常取消不能留下「正在跑」的記號", k.store.marker)
        assertEquals(1, k.env.restored)
        assertEquals(0, k.env.busyOpen)
        assertFalse(k.check.running)
        assertNull(k.check.busyMessage())
    }

    /** run 被外面取消時丟 CancellationException */
    @Test
    fun runCancelledFromOutside_throwsCancellation() {
        val k = Kit()
        k.env.hangAt = "load:NPU"
        runBlocking {
            withTimeout(20_000) {
                var cancelled = false
                val job = launch(Dispatchers.Default) {
                    try {
                        k.check.run()
                    } catch (e: CancellationException) {
                        cancelled = true
                        throw e
                    }
                }
                k.env.reached.await()
                job.cancelAndJoin()
                assertTrue(cancelled)
            }
        }
        assertEquals(NpuSaved(), k.store.saved)
        assertNull(k.store.marker)
    }

    // ── 檢測中 App 被關掉 ────────────────────────────────────────

    /** 檢測到一半 App 被關掉 - 下次開啟記成中斷並鎖住，可以再試 */
    @Test
    fun killedMidCheck_nextLaunchIsInterruptedAndRetryable() {
        // 上次：原本開著，跑到第 4 項時整個 App 被關掉（記號還在、NPU 加速已經先關掉）
        val left = NpuSaved(NpuCheckState.PASSED, visionOk = true, speechOk = true, report = NpuCheckReport(chip = "QTI SM8750", state = NpuCheckState.PASSED).encode(), enabled = false)
        val k = Kit(saved = left, marker = 4)

        // 建立 NpuCheck（App 啟動）時就處理
        k.check
        assertEquals(NpuCheckState.INTERRUPTED, k.store.saved.state)
        assertFalse(k.store.saved.state.usable)
        assertFalse(k.store.saved.enabled)
        assertFalse(k.store.saved.visionOk || k.store.saved.speechOk)
        assertNull("記號要清掉，不然每次開 App 都當成中斷", k.store.marker)
        val report = k.store.report
        assertEquals(NpuCheckState.INTERRUPTED, report.state)
        assertEquals(4, report.interruptedAt)
        assertEquals("QTI SM8750", report.chip)
        assertEquals("第 4 項「看圖」", NpuItem.where(report.interruptedAt))
        assertTrue(report.text("離線蒟蒻"), "第 4 項「看圖」" in report.text("離線蒟蒻"))

        // 再試一次：可以跑，通過了就解鎖（但不自動開）
        val again = k.run()
        assertEquals(NpuCheckState.PASSED, again.state)
        assertEquals(0, again.interruptedAt)
        assertFalse(k.store.saved.enabled)
    }

    /** 真的在檢測中被關掉時，留下來的狀態是 NPU 關著、記號是那一項 */
    @Test
    fun stateLeftBehindWhenKilled_npuOffAndMarkerSet() {
        val k = Kit(saved = NpuSaved(NpuCheckState.PASSED, enabled = true))
        var snapshot: Pair<NpuSaved, Int?>? = null
        // 模擬「這一刻 App 被關掉」：看那一刻存著什麼
        k.env.check = { op -> if (op == "asr" && snapshot == null) snapshot = k.store.saved to k.store.marker }
        k.run()
        val (saved, marker) = snapshot!!
        assertFalse(saved.enabled)
        assertEquals(5, marker)
        // 用那一刻的狀態重開
        val next = Kit(saved = saved, marker = marker)
        next.check
        assertEquals(NpuCheckState.INTERRUPTED, next.store.saved.state)
        assertEquals("第 5 項「聽聲音」", NpuItem.where(next.store.report.interruptedAt))
    }

    /** 沒有留下記號就不是中斷 */
    @Test
    fun noMarker_notInterrupted() {
        val saved = NpuSaved(NpuCheckState.PASSED, enabled = true)
        val k = Kit(saved = saved)
        k.check
        assertEquals(saved, k.store.saved)
        assertTrue(k.store.saves.isEmpty())
    }

    // ── 開關的狀態 ───────────────────────────────────────────────

    /** 原本開著，再檢測又通過 - 照樣開著 */
    @Test
    fun enabledBeforeAndPassesAgain_staysEnabled() {
        val k = Kit(saved = NpuSaved(NpuCheckState.PASSED, enabled = true))
        k.run()
        assertEquals(NpuCheckState.PASSED, k.store.saved.state)
        assertTrue(k.store.saved.enabled)
        assertFalse("檢測一開始要先關掉", k.store.saves.first().enabled)
    }

    // ── 檢測前的條件 ─────────────────────────────────────────────

    /** 條件不符合時不開始，並說明缺什麼 */
    @Test
    fun blocked_doesNotStartAndSaysWhy() {
        val k = Kit()
        assertTrue(k.check.blockers().isEmpty())

        k.env.models = emptyMap()
        k.env.battery = 15
        k.env.video = true
        k.env.others = listOf("螢幕翻譯正在執行，先停止螢幕翻譯")
        val blockers = k.check.start()
        assertEquals(
            listOf(NpuBlocker.Kind.NO_MODEL, NpuBlocker.Kind.BATTERY, NpuBlocker.Kind.VIDEO, NpuBlocker.Kind.OTHER),
            blockers.map { it.kind },
        )
        assertTrue(blockers[1].text, "15%" in blockers[1].text && "20%" in blockers[1].text)
        assertNull("沒有開始", k.check.progress.value)
        assertTrue(k.env.calls.isEmpty())
        assertTrue(k.store.saves.isEmpty())
    }

    /** 電量讀不到、剛好 20 趴都可以開始 */
    @Test
    fun batteryUnknownOrExactlyMinimum_canStart() {
        val k = Kit()
        k.env.battery = null
        assertTrue(k.check.blockers().isEmpty())
        k.env.battery = 20
        assertTrue(k.check.blockers().isEmpty())
        k.env.battery = 19
        assertEquals(listOf(NpuBlocker.Kind.BATTERY), k.check.blockers().map { it.kind })
    }

    /** start 在背景跑完整個流程 */
    @Test
    fun start_runsWholeCheckInBackground() {
        val k = Kit()
        runBlocking {
            withTimeout(20_000) {
                assertTrue(k.check.start().isEmpty())
                k.check.progress.first { it == null }
            }
        }
        assertEquals(NpuCheckState.PASSED, k.store.saved.state)
        assertEquals(1, k.env.restored)
    }

    // ── 譯文正不正常（純函式）─────────────────────────────────────

    /** 正常的中文譯文 */
    @Test
    fun normalChineseTranslations() {
        val ok = listOf(
            "まもなく、3番線に電車が参ります。" to "3 號月台的電車即將進站。",
            "いらっしゃいませ。何名様ですか？" to "歡迎光臨，請問幾位？",
            "加油！" to "加油加油加油！",
            "うわあああああ" to "嗚哇啊啊啊啊啊",
            "……" to "這個嘛……",
            "ユニクロで買った" to "在 UNIQLO 買的",
            "ラーメンを食べた" to "吃了ラーメン（拉麵）",
            "設定" to "設定",
            // 地名、店名留著片假名：翻得好不好的問題，不是算壞了
            "東京スカイツリー" to "東京スカイツリー",
            "合計は100000000円です" to "總共是 100000000 日圓",
            "一行目\n二行目" to "第一行\n第二行",
        )
        for ((source, target) in ok) assertNull("$source → $target", NpuJudge.translationProblem(source, target))
    }

    /** 空白、亂碼、沒翻、一直重複、停不下來都抓得到 */
    @Test
    fun brokenTranslationsAreCaught() {
        fun problem(source: String, target: String): String =
            NpuJudge.translationProblem(source, target) ?: fail("「$target」應該不正常").let { "" }

        assertTrue("空白" in problem("こんにちは", ""))
        assertTrue("空白" in problem("こんにちは", " \n "))
        assertTrue("亂碼" in problem("こんにちは", "你\uFFFD\uFFFD好"))
        assertTrue("亂碼" in problem("こんにちは", "你好\u0000\u0001"))
        assertTrue("不是中文" in problem("こんにちは", "Hello, how are you?"))
        assertTrue("不是中文" in problem("こんにちは", "<|im_end|><|im_start|>assistant"))
        assertTrue("不是中文" in problem("こんにちは", "？？？！！"))
        assertTrue("沒有翻" in problem("お会計は現金のみとなっております。", "お会計は現金のみとなっております。"))
        assertTrue("重複" in problem("こんにちは", "你好你好你好你好你好你好"))
        assertTrue("重複" in problem("こんにちは", "的的的的的的的的的的的的"))
        assertTrue("重複" in problem("この先、工事中のため通行止めです。", "前方施工中，禁止通行。前方施工中，禁止通行。前方施工中，禁止通行。前方施工中，禁止通行。"))
        assertTrue("停不下來" in problem("はい", "好的。" + "接下來我要說明這句話的意思以及它在不同場合的用法還有各種相關的例句和文法重點".repeat(2)))
    }

    /** 重複的判斷 */
    @Test
    fun repetitionRule() {
        assertNull(NpuJudge.repeated("加油加油加油"))
        assertEquals("加油", NpuJudge.repeated("加油加油加油加油"))
        assertNull(NpuJudge.repeated("啊啊啊啊啊啊啊"))
        assertEquals("啊", NpuJudge.repeated("啊啊啊啊啊啊啊啊"))
        assertNull(NpuJudge.repeated("…………………………"))
        assertNull(NpuJudge.repeated("！！！！！！！！！！"))
        assertNull(NpuJudge.repeated("1000000000"))
        assertNull(NpuJudge.repeated("今天天氣很好，我們去公園散步吧。"))
    }

    // ── 語音：聽對多少、有沒有拖慢 ──────────────────────────────────

    /** 聽對多少 - 寫法不同的數字不影響，漏掉的照字數扣 */
    @Test
    fun heardScore_ignoresNumeralStyleAndWeighsByLength() {
        val anchors = listOf("アメリカで英語を", "勉強しました")
        assertEquals(1f, NpuJudge.heardScore("アメリカで英語を3ヶ月勉強しました。", anchors), 0.001f)
        assertEquals(1f, NpuJudge.heardScore("アメリカで 英語を 三か月 勉強しました", anchors), 0.001f)
        assertEquals(0f, NpuJudge.heardScore("", anchors), 0.001f)
        val half = NpuJudge.heardScore("アメリカで英語を", anchors)
        assertTrue("$half", half > 0.5f && half < 0.7f)
        // 好幾段合起來：短的那一段整段沒聽到，其他都對，還是過得了七成
        val all = NpuJudge.heardScore(
            listOf(
                "" to listOf("午後", "時です"),
                "アメリカで英語を3ヶ月勉強しました" to anchors,
                "うちの中学は弁当制で、持っていけない場合は50円の学校販売のパンを買う。昨日は8時間寝ました。" to listOf("うちの中学は", "弁当", "学校販売のパンを買う", "寝ました"),
            ),
        )
        assertTrue("$all", all > 0.7f && all < 1f)
    }

    /** 拖慢 - 超過兩倍才算，很短的時間有固定的誤差 */
    @Test
    fun dragged_onlyBeyondTwiceWithSlack() {
        val limits = NpuLimits()
        assertFalse(NpuJudge.dragged(1_000, 1_000, 5, limits).second)
        assertFalse(NpuJudge.dragged(1_900, 1_000, 5, limits).second)
        assertTrue(NpuJudge.dragged(3_000, 1_000, 5, limits).second)
        assertEquals(3.0, NpuJudge.dragged(3_000, 1_000, 5, limits).first, 0.001)
        // 30 毫秒變 120 毫秒是四倍，但都在誤差裡
        assertFalse(NpuJudge.dragged(120, 30, 1, limits).second)
        assertFalse(NpuJudge.dragged(500, 0, 0, limits).second)
    }

    // ── 結論 ────────────────────────────────────────────────────

    private fun items(
        chip: NpuItemStatus = NpuItemStatus.PASSED,
        load: NpuItemStatus = NpuItemStatus.PASSED,
        translate: NpuItemStatus = NpuItemStatus.PASSED,
        vision: NpuItemStatus = NpuItemStatus.PASSED,
        speech: NpuItemStatus = NpuItemStatus.PASSED,
        npuMs: Long = 1_000,
        cpuMs: Long = 2_000,
    ) = listOf(
        NpuItemResult(NpuItem.CHIP, chip),
        NpuItemResult(NpuItem.LOAD, load),
        NpuItemResult(NpuItem.TRANSLATE, translate, npuMs = npuMs, cpuMs = cpuMs),
        NpuItemResult(NpuItem.VISION, vision, npuMs = npuMs, cpuMs = cpuMs),
        NpuItemResult(NpuItem.SPEECH, speech, npuMs = npuMs, cpuMs = cpuMs),
    )

    /** 結論照規格的表 */
    @Test
    fun verdictFollowsSpecTable() {
        val failed = NpuItemStatus.FAILED
        val skipped = NpuItemStatus.SKIPPED
        assertEquals(NpuJudge.Verdict(NpuCheckState.PASSED, true, true), NpuJudge.verdict(items()))
        assertEquals(NpuJudge.Verdict(NpuCheckState.SLOWER, true, true), NpuJudge.verdict(items(npuMs = 2_000, cpuMs = 2_000)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.PARTIAL, true, false), NpuJudge.verdict(items(speech = failed)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.PARTIAL, false, true), NpuJudge.verdict(items(vision = failed)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.PASSED, true, true), NpuJudge.verdict(items(vision = skipped)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.PASSED, true, true), NpuJudge.verdict(items(vision = skipped, speech = skipped)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.FAILED, false, false), NpuJudge.verdict(items(vision = failed, speech = failed)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.PARTIAL, true, false), NpuJudge.verdict(items(vision = skipped, speech = failed)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.FAILED, false, false), NpuJudge.verdict(items(translate = failed)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.FAILED, false, false), NpuJudge.verdict(items(load = failed, translate = NpuItemStatus.WAITING)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.UNSUPPORTED, false, false), NpuJudge.verdict(items(chip = failed, load = NpuItemStatus.WAITING)))
        assertEquals(NpuJudge.Verdict(NpuCheckState.UNSUPPORTED, false, false), NpuJudge.verdict(emptyList()))
    }

    /** 比較快要看加起來的時間，沒過的項目不算 */
    @Test
    fun faster_usesTotalOfPassedItems() {
        // 只翻譯快很多、看圖和聽聲音慢一點：加起來還是快
        val mixed = listOf(
            NpuItemResult(NpuItem.TRANSLATE, NpuItemStatus.PASSED, npuMs = 3_000, cpuMs = 8_000),
            NpuItemResult(NpuItem.VISION, NpuItemStatus.PASSED, npuMs = 2_200, cpuMs = 2_000),
        )
        assertTrue(NpuJudge.faster(mixed))
        // 沒過的那一項再快也不算
        assertFalse(
            NpuJudge.faster(
                listOf(
                    NpuItemResult(NpuItem.TRANSLATE, NpuItemStatus.FAILED, npuMs = 100, cpuMs = 8_000),
                    NpuItemResult(NpuItem.VISION, NpuItemStatus.PASSED, npuMs = 2_000, cpuMs = 2_000),
                ),
            ),
        )
        // 沒有可以比的（CPU 的比較都沒做完）：不能說比較快
        assertFalse(NpuJudge.faster(listOf(NpuItemResult(NpuItem.TRANSLATE, NpuItemStatus.PASSED, npuMs = 100))))
    }

    /** 哪些功能用 NPU 要寫清楚 */
    @Test
    fun usageSaysWhichFeaturesUseNpu() {
        assertEquals("翻譯用 NPU，文字辨識和語音辨識留在 CPU。", NpuJudge.usage(visionOk = true, speechOk = true))
        assertEquals("只有相機、螢幕的翻譯用 NPU；翻譯頁、字幕、影片維持 CPU。", NpuJudge.usage(visionOk = true, speechOk = false))
        assertEquals("只有翻譯頁、字幕、影片的翻譯用 NPU；相機、螢幕維持 CPU。", NpuJudge.usage(visionOk = false, speechOk = true))
    }

    // ── 報告 ────────────────────────────────────────────────────

    /** 報告存成文字再讀回來一樣，讀不懂的當作沒有 */
    @Test
    fun reportRoundTripsAndUnreadableIsNull() {
        val report = NpuCheckReport(
            at = 1_766_900_000_000, version = "2.0.0", chip = "QTI SM8750", state = NpuCheckState.PARTIAL,
            items = items(speech = NpuItemStatus.FAILED).map { it.copy(note = "原因「引號」\n換行", detail = listOf("1. 原文 → 譯文（0.42s）")) },
        )
        assertEquals(report, NpuCheckReport.decode(report.encode()))
        assertNull(NpuCheckReport.decode(""))
        assertNull(NpuCheckReport.decode("不是 JSON"))
        // 以後的版本多了欄位：舊版照樣讀得懂
        assertEquals(NpuCheckState.PASSED, NpuCheckReport.decode("""{"state":"PASSED","以後才有的欄位":1}""")!!.state)

        val text = report.text("離線蒟蒻")
        assertTrue(text, text.startsWith("離線蒟蒻 NPU 檢測 v2.0.0"))
        assertTrue(text, "結果：只有一部分通過" in text)
        assertTrue(text, "【5. 聽聲音：辨識 CPU → 翻譯 NPU】沒過" in text)
        assertTrue(text, "NPU 1.0 秒／CPU 2.0 秒" in text)
        assertTrue(text, "1. 原文 → 譯文（0.42s）" in text)
    }

    private companion object {
        val SENTENCES = listOf(
            "まもなく、3番線に電車が参ります。",
            "いらっしゃいませ。何名様ですか？",
            "この先、工事中のため通行止めです。",
            "お会計は現金のみとなっております。",
            "本日は定休日です。",
            "お手洗いは二階にございます。",
            "次の角を右に曲がってください。",
            "ご注文はお決まりですか？",
        )
        val CLIPS = listOf(
            NpuClip("short", 2_900, listOf("午後", "時です")),
            NpuClip("middle", 5_000, listOf("アメリカで英語を", "勉強しました")),
            NpuClip("long", 10_800, listOf("うちの中学は", "弁当", "学校販売のパンを買う", "寝ました")),
        )
    }
}
