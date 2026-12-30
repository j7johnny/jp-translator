package tw.jptranslator

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.NpuCheckState
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.npu.NpuCheckReport
import tw.jptranslator.engine.npu.NpuItem
import tw.jptranslator.engine.npu.NpuItemResult
import tw.jptranslator.engine.npu.NpuItemStatus
import tw.jptranslator.engine.npu.NpuProgress
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.settings.NpuPage
import tw.jptranslator.ui.settings.NpuPageState
import tw.jptranslator.ui.settings.NpuScreen

/** S10 設定 → NPU 加速：檢測前、進行中、每一種結論。畫面只看 [NpuPageState]，全部用假資料畫。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class VisualNpuTest(dark: Boolean) : VisualBase(dark) {

    /** [scrollDp]：先往上捲多少再拍（整頁比一個畫面長）。 */
    private fun page(name: String, state: NpuPageState, scrollDp: Int = 0) = shot(name, before = { scrollUp(scrollDp) }) { NpuPage(state) }

    private fun passed(item: NpuItem, npu: Long = 0, cpu: Long = 0, detail: List<String> = emptyList()) =
        NpuItemResult(item, NpuItemStatus.PASSED, npuMs = npu, cpuMs = cpu, detail = detail)

    private fun failed(item: NpuItem, note: String, detail: List<String> = emptyList()) = NpuItemResult(item, NpuItemStatus.FAILED, note, detail = detail)

    private fun skipped(item: NpuItem, note: String) = NpuItemResult(item, NpuItemStatus.SKIPPED, note)

    private fun report(state: NpuCheckState, items: List<NpuItemResult>, interruptedAt: Int = 0) =
        NpuCheckReport(at = 1_766_900_000_000, version = "2.0.0-preview1", chip = "QTI SM8750", state = state, items = items, interruptedAt = interruptedAt)

    private val allPassed = listOf(
        passed(NpuItem.CHIP, detail = listOf("SoC：QTI SM8750", "QNN HTP 2.31")),
        passed(NpuItem.LOAD, detail = listOf("載入 4.2 秒")),
        passed(NpuItem.TRANSLATE, npu = 2100, cpu = 5200, detail = listOf("NPU：8 句 2.1 秒", "CPU：8 句 5.2 秒")),
        passed(NpuItem.VISION, npu = 2600, cpu = 4400),
        passed(NpuItem.SPEECH, npu = 1900, cpu = 3100),
    )

    /** 還沒檢測。 */
    @Test
    fun notChecked() = page("S10-npu-none", NpuPageState())

    /** 現在不能開始（正在處理影片…）、有的項目會略過。 */
    @Test
    fun blocked() = page(
        "S10-npu-blocked",
        NpuPageState(blockers = listOf("影片轉字幕正在處理，先暫停再檢測。", "電量只剩 12%，先充電。"), willSkip = mapOf(NpuItem.SPEECH to "還沒下載語音辨識模型")),
    )

    /** 進行中：做到第 3 項。 */
    @Test
    fun running() = page(
        "S10-npu-running",
        NpuPageState(
            progress = NpuProgress(
                listOf(
                    passed(NpuItem.CHIP), passed(NpuItem.LOAD),
                    NpuItemResult(NpuItem.TRANSLATE, NpuItemStatus.RUNNING), NpuItemResult(NpuItem.VISION), NpuItemResult(NpuItem.SPEECH),
                ),
                step = "第 5／8 句",
            ),
        ),
    )

    /** 全部通過：兩條長條比較，開關可以打開。 */
    @Test
    fun passedAll() = page("S10-npu-passed", NpuPageState(NpuCheckState.PASSED, enabled = true, report = report(NpuCheckState.PASSED, allPassed)))

    @Test
    fun passedAllBottom() = page("S10-npu-passed-bottom", NpuPageState(NpuCheckState.PASSED, enabled = true, report = report(NpuCheckState.PASSED, allPassed)), scrollDp = 640)

    /** 通過，但沒有比較快。 */
    @Test
    fun slower() = page(
        "S10-npu-slower",
        NpuPageState(
            NpuCheckState.SLOWER,
            report = report(
                NpuCheckState.SLOWER,
                listOf(passed(NpuItem.CHIP), passed(NpuItem.LOAD), passed(NpuItem.TRANSLATE, 5400, 5200), passed(NpuItem.VISION, 4700, 4400), passed(NpuItem.SPEECH, 3300, 3100)),
            ),
        ),
        scrollDp = 420,
    )

    private val partial = listOf(
        passed(NpuItem.CHIP), passed(NpuItem.LOAD), passed(NpuItem.TRANSLATE, 2100, 5200), passed(NpuItem.VISION, 2600, 4400),
        failed(NpuItem.SPEECH, "聽聲音的時候翻譯慢了很多，這個功能繼續用 CPU。", listOf("NPU：3 句 9.8 秒（上限 6 秒）")),
    )

    /** 只有一部分通過：聽聲音沒過。 */
    @Test
    fun partialResult() = page("S10-npu-partial", NpuPageState(NpuCheckState.PARTIAL, enabled = true, speechOk = false, report = report(NpuCheckState.PARTIAL, partial)), scrollDp = 420)

    /** 這支手機不支援。 */
    @Test
    fun unsupported() = page(
        "S10-npu-unsupported",
        NpuPageState(
            NpuCheckState.UNSUPPORTED, maybeSupported = false,
            report = report(
                NpuCheckState.UNSUPPORTED,
                listOf(
                    failed(NpuItem.CHIP, "這支手機的晶片不是支援的型號。"),
                    skipped(NpuItem.LOAD, "前面沒過"), skipped(NpuItem.TRANSLATE, "前面沒過"), skipped(NpuItem.VISION, "前面沒過"), skipped(NpuItem.SPEECH, "前面沒過"),
                ),
            ),
        ),
    )

    private val loadFailed = listOf(
        passed(NpuItem.CHIP),
        failed(NpuItem.LOAD, "模型放不上 NPU。", listOf("QNN context 建立失敗（error 1002）", "libQnnHtpV79Skel.so：not found")),
        skipped(NpuItem.TRANSLATE, "前面沒過"), skipped(NpuItem.VISION, "前面沒過"), skipped(NpuItem.SPEECH, "前面沒過"),
    )

    /** 載入失敗。 */
    @Test
    fun loadFailed() = page("S10-npu-load-failed", NpuPageState(NpuCheckState.FAILED, report = report(NpuCheckState.FAILED, loadFailed), npuError = "QNN context 建立失敗（error 1002）"))

    /** 檢測到一半 App 被關掉。 */
    @Test
    fun interrupted() = page(
        "S10-npu-interrupted",
        NpuPageState(
            NpuCheckState.INTERRUPTED, crashedLastTime = true,
            report = report(
                NpuCheckState.INTERRUPTED,
                listOf(passed(NpuItem.CHIP), passed(NpuItem.LOAD), NpuItemResult(NpuItem.TRANSLATE), NpuItemResult(NpuItem.VISION), NpuItemResult(NpuItem.SPEECH)),
                interruptedAt = 3,
            ),
        ),
    )

    /** 專業模式：每個功能各自選運算位置、文字辨識也用 NPU，結果下面多「詳細」。 */
    private fun proState(detailOpen: Boolean) = NpuPageState(
        NpuCheckState.PARTIAL, enabled = true, speechOk = false, report = report(NpuCheckState.PARTIAL, partial),
        pro = true, debug = true, detailOpen = detailOpen, devices = mapOf(UseCase.SCREEN to LlmDevice.CPU), ocrNpuAvailable = true, ocrNpu = true,
    )

    @Test
    fun proTop() {
        pro()
        page("S10-npu-pro", proState(false))
    }

    @Test
    fun proMiddle() {
        pro()
        page("S10-npu-pro-2", proState(true), scrollDp = 640)
    }

    @Test
    fun proBottom() {
        pro()
        page("S10-npu-pro-3", proState(true), scrollDp = 1280)
    }

    @Test
    fun proEnd() {
        pro()
        page("S10-npu-pro-4", proState(true), scrollDp = 1920)
    }

    @Test
    fun proLoadFailed() {
        pro()
        page(
            "S10-npu-pro-load-failed",
            NpuPageState(NpuCheckState.FAILED, report = report(NpuCheckState.FAILED, loadFailed), pro = true, debug = true, detailOpen = true, npuError = "QNN context 建立失敗（error 1002）"),
            scrollDp = 420,
        )
    }

    /** 真的那一頁（讀真的設定；測試環境沒有 NPU）。 */
    @Test
    fun realPage() {
        standardModels()
        shot("S10-npu-real") { NpuScreen() }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = bothThemes()
    }
}
