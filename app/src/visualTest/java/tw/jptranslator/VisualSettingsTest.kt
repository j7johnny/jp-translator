package tw.jptranslator

import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.onAllNodesWithText
import tw.jptranslator.ui.settings.NpuPowerGroup
import tw.jptranslator.core.NpuPower
import android.graphics.BitmapFactory
import androidx.compose.material3.Surface
import tw.jptranslator.ui.settings.HeatReportContent
import tw.jptranslator.engine.experiment.HeatIssue
import tw.jptranslator.engine.experiment.HeatPoint
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.engine.experiment.HeatReport
import tw.jptranslator.engine.experiment.HeatRun
import tw.jptranslator.engine.experiment.HeatWay
import tw.jptranslator.ui.settings.HeatContent
import tw.jptranslator.ui.settings.HeatModel
import tw.jptranslator.ui.settings.HeatPageState
import tw.jptranslator.ui.settings.HeatScreen
import tw.jptranslator.ui.theme.AppTheme
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import org.junit.Assert.assertTrue
import kotlin.math.abs
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.performTextInput
import tw.jptranslator.ui.settings.cloudStatus
import tw.jptranslator.core.CloudProvider
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performScrollTo
import org.robolectric.RuntimeEnvironment
import tw.jptranslator.core.Flavor
import tw.jptranslator.core.Flavors
import tw.jptranslator.ui.settings.FlavorPage
import tw.jptranslator.ui.settings.FlavorScreen
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.Glossary
import tw.jptranslator.core.MemoryMode
import tw.jptranslator.engine.llm.LlmPerf
import tw.jptranslator.engine.selftest.SelfTestBlock
import tw.jptranslator.engine.selftest.SelfTestCase
import tw.jptranslator.engine.selftest.SelfTestLine
import tw.jptranslator.engine.selftest.SelfTestRun
import tw.jptranslator.engine.selftest.SelfTestScenes
import tw.jptranslator.engine.selftest.SelfTestState
import tw.jptranslator.engine.translate.BenchRow
import tw.jptranslator.engine.translate.BenchState
import tw.jptranslator.engine.translate.PageCompare
import tw.jptranslator.engine.translate.TranslationMemory
import tw.jptranslator.ui.settings.AboutPage
import tw.jptranslator.ui.settings.AppearanceScreen
import tw.jptranslator.ui.settings.DiagnosticsScreen
import tw.jptranslator.ui.settings.EngineSettingsScreen
import tw.jptranslator.ui.settings.ExportDiagnosticsContent
import tw.jptranslator.ui.settings.KeptStats
import tw.jptranslator.ui.settings.LanguageSettingsScreen
import tw.jptranslator.ui.settings.LogPage
import tw.jptranslator.ui.settings.LogRow
import tw.jptranslator.ui.settings.LogScreen
import tw.jptranslator.ui.settings.MemorySettingsPage
import tw.jptranslator.ui.settings.MemoryUsage
import tw.jptranslator.core.HeatLimits
import tw.jptranslator.core.HeatMode
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.engine.experiment.QairtCompare
import tw.jptranslator.models.ModelFile
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.ui.settings.PerformanceScreen
import tw.jptranslator.ui.settings.QairtContent
import tw.jptranslator.ui.settings.QairtPageState
import tw.jptranslator.ui.settings.SelfTestSection
import tw.jptranslator.ui.settings.SpeechSettingsScreen
import tw.jptranslator.ui.settings.SpeedTestSection

/** S9 設定：首頁和每一個主題、診斷、記住翻過的句子、紀錄檔、關於。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class VisualSettingsTest(dark: Boolean) : VisualBase(dark) {

    /** 整頁可以捲的畫面：往上滑到底。 */
    private val toBottom: () -> Unit = {
        repeat(3) {
            rule.onRoot().performTouchInput { swipeUp(startY = bottom * 0.8f, endY = top, durationMillis = 200) }
            rule.mainClock.advanceTimeBy(1200)
        }
    }

    // ── 設定首頁 ─────────────────────────────────────────────────

    /**
     * 例外：「專業模式」那個開關自己的說明是「選模型、看除錯資訊」——這是在告訴人專業模式有什麼，
     * 不是畫面上出現了除錯資訊。
     */
    private val proSwitch = listOf("選模型、看除錯資訊")

    @Test
    fun homeSimple() {
        standardModels()
        app("S9-settings-home-simple", "settings", allow = proSwitch)
    }

    @Test
    fun homePro() {
        standardModels()
        pro()
        app("S9-settings-home-pro", "settings")
    }

    // ── 各個主題 ─────────────────────────────────────────────────

    /** 例外：雲端服務的名字（通義千問 Qwen）裡有模型的名字。這是人自己要選的服務，簡易模式也要看得到。 */
    private val cloudNames = CloudProvider.entries.flatMap { listOf(it.label, it.label.substringBefore("（")) }

    @Test
    fun engine() {
        standardModels()
        shot("S9-settings-engine", allow = cloudNames) { EngineSettingsScreen() }
    }

    /** 填過兩家雲端：收著時就看得到哪一家在用、選了哪個模型。 */
    private fun withClouds(block: () -> Unit) {
        val before = g.settings.current
        g.settings.update {
            it.copy(
                cloudProvider = CloudProvider.GEMINI,
                cloudKeys = mapOf(CloudProvider.GEMINI to "test-key", CloudProvider.OPENAI to "test-key"),
                cloudAsrEnabled = true,
            )
        }
        try {
            block()
        } finally {
            g.settings.update { before }
        }
    }

    @Test
    fun engineClouds() {
        standardModels()
        withClouds { shot("S9-settings-engine-clouds", before = toBottom, allow = cloudNames) { EngineSettingsScreen() } }
    }

    @Test
    fun engineCloudOpen() {
        standardModels()
        withClouds { shot("S9-settings-engine-cloud-open", before = toBottom, allow = cloudNames) { EngineSettingsScreen(CloudProvider.CUSTOM.name) } }
    }

    @Test
    fun engineSourceOpen() {
        standardModels()
        pro()
        shot("S9-settings-engine-source-open") { EngineSettingsScreen("mode") }
    }

    /** 第一次填金鑰的那一家直接開始用；已經有在用的，填別家不會被換掉。 */
    @Test
    fun fillingTheFirstKeyStartsUsingIt() {
        if (dark) return
        val before = g.settings.current
        try {
            rule.setContent { AppTheme { EngineSettingsScreen(CloudProvider.GEMINI.name) } }
            rule.onNodeWithText("Gemini API 金鑰").performScrollTo().performTextInput("k1")
            rule.waitForIdle()
            assertEquals(CloudProvider.GEMINI, g.settings.current.cloudProvider)
            assertEquals("使用中", cloudStatus(g.settings.current, CloudProvider.GEMINI))
            // 換展開 OpenAI：Gemini 收起來
            rule.onNodeWithText("OpenAI（GPT）").performScrollTo().performClick()
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(1000)
            rule.onNodeWithText("Gemini API 金鑰").assertDoesNotExist()
            rule.onNodeWithText("OpenAI API 金鑰").performScrollTo().performTextInput("k2")
            rule.waitForIdle()
            assertEquals(CloudProvider.GEMINI, g.settings.current.cloudProvider)
            assertEquals("已設定", cloudStatus(g.settings.current, CloudProvider.OPENAI))
            rule.onNodeWithText("改用這一家").performScrollTo().performClick()
            rule.waitForIdle()
            assertEquals(CloudProvider.OPENAI, g.settings.current.cloudProvider)
        } finally {
            g.settings.update { before }
        }
    }

    private fun withGlossaries(block: () -> Unit) {
        val before = g.glossary.lists.value
        g.glossary.update {
            listOf(
                Glossary("a", "轉生史萊姆", true, "リムル=利姆路 #主角\nテンペスト=坦派斯特\nヴェルドラ=維爾德拉"),
                Glossary("b", "鬼滅之刃", false, "炭治郎=炭治郎\n禰豆子=禰豆子"),
            )
        }
        try {
            block()
        } finally {
            g.glossary.update { before }
        }
    }

    @Test
    fun language() {
        standardModels()
        withGlossaries { shot("S9-settings-language") { LanguageSettingsScreen() } }
    }

    @Test
    fun speech() = shot("S9-settings-speech") { SpeechSettingsScreen() }

    @Test
    fun appearance() = shot("S9-settings-appearance") { AppearanceScreen() }

    /** 手指按著拖滑桿、還沒放開，示意圖就要跟著變；往左拖看得出原文、往右拖糊成一片。 */
    @Test
    fun previewFollowsTheSlider() {
        shot("S9-settings-appearance-drag-start") { AppearanceScreen() }
        val slider = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))[0]
        // 示意圖上面那一行，譯文右邊還看得到原文的地方：相鄰的點差多少
        val at = rule.onNodeWithContentDescription("譯文蓋在畫面上的樣子").fetchSemanticsNode().boundsInRoot
        fun texture(shot: File): Int {
            val px = BitmapFactory.decodeFile(shot.path)
            fun light(x: Int, y: Int) = (px.getPixel(x, y) shr 8) and 0xFF
            val xs = (at.left + at.width * 0.70f).toInt() until (at.left + at.width * 0.88f).toInt()
            val y = (at.top + at.height * 0.76f).toInt()
            return xs.maxOf { x -> (y - 6..y + 6).maxOf { abs(light(x, it) - light(x - 6, it)) } }
        }
        val seen = mutableListOf<Int>()
        slider.performTouchInput { down(Offset(width * 0.6f, centerY)) }
        for ((i, x) in listOf(0.02f, 0.3f, 0.6f, 0.98f).withIndex()) {
            slider.performTouchInput { moveTo(Offset(width * x, centerY)) }
            rule.mainClock.advanceTimeBy(200)
            val file = File(out, "S9-settings-appearance-drag$i-$suffix.png")
            rule.onRoot().captureRoboImage(file.path)
            seen += texture(file)
        }
        slider.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200)
        println("拖動時示意圖上原文的清楚程度：$seen")
        assertTrue("$seen", seen[0] > seen[1] + 20 && seen[1] > seen[2] + 5 && seen[2] >= seen[3])
        assertEquals("放開才存", 95f, g.settings.current.overlayBlur.toFloat(), 5f)
        g.settings.update { it.copy(overlayBlur = 60, overlayTint = 40) }
    }

    @Test
    fun flavor() = shot("S9-flavor") { FlavorPage(Flavor.PLUM, Flavor.PLUM, busy = false, onPick = {}, onApply = {}, onReset = {}, onBack = {}) }

    @Test
    fun flavorPicked() = shot("S9-flavor-picked", before = toBottom) {
        FlavorPage(Flavor.PLUM, Flavor.BAO, busy = false, onPick = {}, onApply = {}, onReset = {}, onBack = {})
    }

    /** 真的操作一次：只選不套用不會換、套用才換、一鍵恢復預設。 */
    @Test
    fun flavorSwitching() {
        val context = RuntimeEnvironment.getApplication()
        fun waitFor(flavor: Flavor) {
            rule.waitUntil(5_000) { Flavors.current(context) == flavor }
            rule.waitUntil(5_000) { rule.onAllNodes(hasText("使用中") and hasText(context.getString(flavor.title))).fetchSemanticsNodes().size == 1 }
        }
        shot("S9-flavor-switched", before = {
            // 這一頁沒有停不下來的動畫：讓時間自己走，捲動、等待才會完成
            rule.mainClock.autoAdvance = true
            waitFor(Flavor.PLUM)
            rule.onNodeWithText("恢復櫻粉梅子").assertIsNotEnabled()
            rule.onNodeWithText("套用").assertIsNotEnabled()
            rule.onNode(hasText("碗粿") and isSelectable()).performScrollTo().performClick()
            rule.waitForIdle()
            check(Flavors.current(context) == Flavor.PLUM) { "還沒按套用就換了" }
            rule.onNodeWithText("套用").performClick()
            waitFor(Flavor.WAGUI)
            rule.onNodeWithText("恢復櫻粉梅子").performClick()
            waitFor(Flavor.PLUM)
            rule.onNode(hasText("綠豆糕") and isSelectable()).performScrollTo().performClick()
            rule.onNodeWithText("套用").performClick()
            waitFor(Flavor.CAKE)
        }) { FlavorScreen() }
    }

    @Test
    fun performance() {
        standardModels()
        shot("S9-settings-performance") { PerformanceScreen() }
    }

    @Test
    fun performancePro() {
        standardModels()
        pro()
        shot("S9-settings-performance-pro") { PerformanceScreen() }
    }

    /** 簡易模式：打開之前先說風險，按了同意才算；取消就沒開。 */
    @Test
    fun hotterNeedsConsent() {
        standardModels()
        val title = "允許手機更熱一點"
        fun tap(text: String) {
            rule.onNodeWithText(text).performClick()
            rule.mainClock.advanceTimeBy(500)
            rule.waitForIdle()
        }
        shot("S9-settings-heat-ask", screen = true, before = { tap(title) }) { PerformanceScreen() }
        // 這一頁沒有停不下來的動畫：讓時間自己走，對話框才會開完、關完
        rule.mainClock.autoAdvance = true
        assertEquals(HeatMode.STANDARD, g.settings.current.heatMode)
        tap("取消")
        assertEquals(HeatMode.STANDARD, g.settings.current.heatMode)
        tap(title)
        tap("我了解，開啟")
        assertEquals(HeatLimits.RELAXED, g.settings.current.heatLimits)
        tap(title)
        assertEquals("關掉不用問", HeatMode.STANDARD, g.settings.current.heatMode)
    }

    /** 專業模式的自訂：拉到最右邊也只到 45 度，鄰居跟著推開。 */
    @Test
    fun heatCustom() {
        standardModels()
        pro()
        g.settings.update { it.copy(heatMode = HeatMode.CUSTOM) }
        shot("S9-settings-heat-custom") { PerformanceScreen() }
        val slider = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))[0]
        slider.performTouchInput { down(Offset(width * 0.3f, centerY)); moveTo(Offset(width * 1f, centerY)); up() }
        rule.mainClock.advanceTimeBy(500)
        val h = g.settings.current.heatLimits
        assertEquals("$h", listOf(43f, 44f, 45f), listOf(h.slow, h.half, h.stop))
        g.settings.update { it.copy(proMode = false) }
        assertEquals("簡易模式看不到這些數字，照標準", HeatLimits.STANDARD, g.settings.current.heatLimits)
    }

    /** 語音辨識的金鑰連同「是替哪個網址填的」一起存；舊版沒記的，當作是替當時的網址填的。 */
    @Test
    fun speechKeyServerIsSaved() {
        val context = RuntimeEnvironment.getApplication()
        SettingsStore(context).apply { update { it.copy(cloudAsrBaseUrl = "https://a.example/v1").withAsrKey("ka") }; flush() }
        val back = SettingsStore(context).current
        assertEquals("ka", back.cloudAsrKey)
        assertEquals("", back.copy(cloudAsrBaseUrl = "https://b.example/v1").cloudAsrKey)
        context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).edit().remove("cloudAsrKeyFor").commit()
        val old = SettingsStore(context).current
        assertEquals("升級後照樣能用", "ka", old.cloudAsrKey)
        assertEquals("", old.copy(cloudAsrBaseUrl = "https://b.example/v1").cloudAsrKey)
    }

    /** 手動改網址：金鑰那格變空、說明原因；改回來就恢復。 */
    @Test
    fun speechKeyFieldFollowsTheServer() {
        standardModels()
        val before = g.settings.current
        try {
            g.settings.update { it.copy(cloudAsrEnabled = true, cloudAsrBaseUrl = "https://a.example/v1").withAsrKey("ka").copy(cloudAsrBaseUrl = "https://b.example/v1") }
            shot("S9-settings-asr-key-moved", allow = cloudNames) {
                androidx.compose.foundation.layout.Column { tw.jptranslator.ui.settings.CloudAsrSection(g.settings.current, "asr") {} }
            }
        } finally {
            g.settings.update { before }
        }
    }

    @Test
    fun heatLimitsAreSaved() {
        val context = RuntimeEnvironment.getApplication()
        val custom = HeatLimits.STANDARD.with(HeatLimits.Item.STOP, 44.5f).with(HeatLimits.Item.LIVE_SLOW, 43f)
        SettingsStore(context).apply { update { it.copy(proMode = true, heatMode = HeatMode.CUSTOM, heatCustom = custom) }; flush() }
        val back = SettingsStore(context).current
        assertEquals(custom, back.heatLimits)
        assertEquals("簡易模式不用自訂的", HeatLimits.STANDARD, back.copy(proMode = false).heatLimits)
    }

    // ── 診斷與實驗 ───────────────────────────────────────────────

    /**
     * 例外：測速和自我測試的結果可以出現模型名稱（設計規格 §6：診斷頁是給人比較、回報問題用的，
     * 結果裡寫的是「測的是哪一個」）。除錯資訊的記號照樣檢查。
     */
    private val resultsMayNameModels get() = MODEL_NAMES

    @Test
    fun diagnosticsSimple() {
        standardModels()
        shot("S9-diagnostics-simple", allow = resultsMayNameModels) { DiagnosticsScreen() }
    }

    @Test
    fun diagnosticsSimpleBottom() {
        standardModels()
        shot("S9-diagnostics-simple-bottom", before = toBottom, allow = resultsMayNameModels) { DiagnosticsScreen() }
    }

    /** 溫度比較：選模型、選跑法、開始、看結果都在同一頁。 */
    private val heat = HeatPageState(
        listOf(HeatModel("a", "Sakura 14B NPU 版", true), HeatModel("b", "GalTransl v4 4B", false)), setOf("a", "b"),
        HeatWay.entries.filter { it.byDefault }.toSet() + HeatWay.BOTH,
    )

    private fun heatRuns(): List<HeatRun> {
        fun run(way: HeatWay, sentences: Int, peak: Float, watts: Double) = HeatRun(
            "sakura-14b-v2-npu", way, "12-30 10:00", sentences, 180_000, 35.1f, peak, watts, 2.1, 180.0 / sentences, 180.0 / sentences, baseC = 35,
            points = List(16) { HeatPoint(it * 15, 35.1f + (peak - 35.1f) * minOf(it, 12) / 12, if (it < 12) watts else 2.4, minOf(it, 12) * sentences / 12, 0.6f) },
        )
        return listOf(run(HeatWay.NPU_BURST, 88, 39.6f, 13.1), run(HeatWay.NPU_SAVER, 56, 36.4f, 6.2))
    }

    private fun heatResult(): String = (
        listOf("翻譯飯糰 ${BuildConfig.VERSION_NAME} 實驗：溫度比較") +
            heatRuns().flatMap { HeatReport.lines(it) + "　準備：降溫 95 秒（37.2 → 35.0°C）、載入 16 秒（35.0 → 35.9°C）、回到基準 40 秒（35.9 → 35.1°C）" + HeatReport.curve(it.points) } +
            HeatReport.compare(heatRuns())
        ).joinToString("\n")

    /** 回報到 GitHub 的同意畫面。 */
    @Test
    fun heatReport() = shot("S9-heat-report", allow = resultsMayNameModels) {
        val phone = HeatIssue.Phone("asus ASUSAI2501C", "SM8750", "16", BuildConfig.VERSION_NAME)
        Surface { HeatReportContent(HeatIssue.draft(heatRuns(), phone), {}, {}) }
    }

    /** 沒有勾選同意，就不能打開 GitHub。 */
    @Test
    fun heatReportNeedsConsent() {
        var opened = 0
        val phone = HeatIssue.Phone("asus ASUSAI2501C", "SM8750", "16", BuildConfig.VERSION_NAME)
        shot(
            "S9-heat-report-agreed", allow = resultsMayNameModels,
            before = {
                rule.onNodeWithText("打開 GitHub").assertIsNotEnabled()
                rule.onNodeWithText("我同意公開上面的內容").performClick()
                rule.waitForIdle()
                rule.mainClock.advanceTimeBy(500)
                rule.onNodeWithText("打開 GitHub").performClick()
                rule.waitForIdle()
                assertEquals(1, opened)
            },
        ) { Surface { HeatReportContent(HeatIssue.draft(heatRuns(), phone), {}, { opened++ }) } }
    }

    // ── 編譯版模型測試 ───────────────────────────────────────────

    private val bundle = ModelSpec(
        "qairt-galtransl", ModelKind.LLM, "編譯版 galtransl_v4_4b_2601_q4ksim", "QAIRT 2.51.0.260929・內容長度 4096",
        listOf(ModelFile("genie_config.json", "", 3_638_916_331)),
    )

    private fun qairtShot(name: String, state: QairtPageState, before: () -> Unit = {}) =
        shot(name, before = before, allow = resultsMayNameModels) { SubPage("編譯版模型測試", onBack = {}) { QairtContent(state) } }

    @Test
    fun qairtEmpty() = qairtShot("S9-qairt-empty", QairtPageState(npuOn = false, hasGguf = false))

    @Test
    fun qairtImporting() = qairtShot("S9-qairt-importing", QairtPageState(importing = 0.42f))

    @Test
    fun qairtReady() = qairtShot("S9-qairt-ready", QairtPageState(listOf(bundle), restart = true))

    @Test
    fun qairtResult() {
        fun side(label: String, last: String) = QairtCompare.Side(label, listOf("等一下，我還沒做好心理準備。", last), 9_300, 21_000, 3_900, 820, 0)
        val sides = listOf(side("GGUF・CPU", "只有你沒資格這麼說。"), side("GGUF・NPU", "只有你沒資格這麼說。"), side("編譯版", "我可不想被你這麼說。"))
        val text = (listOf("翻譯飯糰 ${BuildConfig.VERSION_NAME} 實驗：編譯版模型測試") + sides.map(QairtCompare::summary) +
            QairtCompare.lines(listOf("ちょっと待って、まだ心の準備ができてないんだけど。", "お前にだけは言われたくないな。"), sides[1], sides)).joinToString("\n")
        qairtShot("S9-qairt-result", QairtPageState(listOf(bundle), result = text), toBottom)
    }

    private fun heatShot(name: String, state: HeatPageState, before: () -> Unit = {}) =
        shot(name, before = before, allow = resultsMayNameModels) { SubPage("溫度比較", onBack = {}) { HeatContent(state) } }

    @Test
    fun heatReady() = heatShot("S9-heat-ready", heat.copy(plugged = true, restart = true))

    @Test
    fun heatReadyBottom() = heatShot("S9-heat-ready-bottom", heat.copy(plugged = true, restart = true), toBottom)

    @Test
    fun heatNpuOff() = heatShot("S9-heat-npu-off", heat.copy(npuOn = false))

    @Test
    fun heatRunning() = heatShot(
        "S9-heat-running", heat.copy(running = true, step = "模型 1／2・NPU 平衡（3／4）：等手機降到 34.0°C，現在 37.1°C", result = heatResult()),
    )

    @Test
    fun heatDone() = heatShot("S9-heat-done", heat.copy(result = heatResult()), toBottom)

    /** NPU 供電：專業模式才有，選了會存起來；簡易模式沒有這一組。 */
    @Test
    fun npuPower() {
        pro()
        shot(
            "S9-settings-npu-power",
            before = {
                rule.onNodeWithText("自動").assertExists()
                rule.onNodeWithText("省電").performClick()
                rule.onAllNodesWithText("高效能")[1].performClick()
                rule.waitForIdle()
            },
        ) {
            val s by g.settings.state.collectAsState()
            Surface {
                NpuPowerGroup(s.npuPowerVideo, s.npuPowerLive, s.heatLimits, { p -> g.settings.update { it.copy(npuPowerVideo = p) } }, { p -> g.settings.update { it.copy(npuPowerLive = p) } })
            }
        }
        assertEquals(NpuPower.HIGH, g.settings.current.npuPowerLive)
        assertEquals(NpuPower.SAVER, g.settings.current.npuPowerVideo)
        val context = RuntimeEnvironment.getApplication()
        g.settings.flush()
        assertEquals(NpuPower.HIGH, SettingsStore(context).current.npuPowerLive)
    }

    /** 溫度變化平常收著，按了才展開。 */
    @Test
    fun heatCurve() = heatShot("S9-heat-curve", heat.copy(result = heatResult())) {
        toBottom()
        rule.waitForIdle()
        rule.onNodeWithText("看每 15 秒的溫度變化").performClick()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("收起溫度變化").assertExists()
    }

    /** 按鈕能按、NPU 沒開時選了 NPU 也不算、大模型不算「一起」。 */
    @Test
    fun heatCounts() {
        assertEquals(4 + 5, heat.runs)
        assertEquals(0, heat.copy(npuOn = false, ways = HeatWay.entries.filter { it.npu }.toSet()).runs)
        assertEquals(1, heat.copy(chosen = setOf("a"), ways = setOf(HeatWay.CPU, HeatWay.BOTH)).runs)
    }

    /** 真的頁面接得起來（還沒下載會日翻中的模型時也打得開）。 */
    @Test
    fun heatScreen() {
        standardModels()
        shot("S9-heat-screen", allow = resultsMayNameModels) { HeatScreen() }
    }

    @Test
    fun diagnosticsPro() {
        standardModels()
        pro()
        AppLog.i("螢幕", "開始：即時翻譯")
        AppLog.w("模型", "NPU 載入失敗，改用 CPU", "QNN context 建立失敗（error 1002）")
        AppLog.e("翻譯", "翻譯失敗", IllegalStateException("llama_decode 回傳 -3"), user = "翻譯失敗：模型沒有回應")
        shot("S9-diagnostics-pro") { DiagnosticsScreen() }
    }

    /** 測速有結果（簡易模式也看得到這一塊；結果裡有模型名稱是白名單）。 */
    private fun speedTest(name: String) {
        fun perf(gen: Int, ms: Long) = LlmPerf(199, gen, ms - 80, ms, 60, 4, 8)
        val rows = listOf(
            BenchRow(4, 1, perf(300, 9100)), BenchRow(4, 4, perf(300, 4700)), BenchRow(4, 8, perf(300, 4100)),
            BenchRow(6, 1, perf(300, 7800)), BenchRow(6, 4, perf(300, 3600)), BenchRow(6, 8, perf(300, 3300)),
            BenchRow(8, 1, perf(300, 8900)), BenchRow(8, 4, perf(300, 4400)), BenchRow(8, 8, null, "記憶體不足"),
        )
        setField(g.benchmark, "_state", BenchState(false, "Hy-MT3 1.8B", rows, null, 9, page = PageCompare(8, 6, 8, 2400, 900, 3000, 400)))
        try {
            shot(name, allow = resultsMayNameModels) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SpeedTestSection()
                }
            }
        } finally {
            setField(g.benchmark, "_state", BenchState())
        }
    }

    @Test
    fun speedTestSimple() {
        standardModels()
        speedTest("S9-diagnostics-speedtest-simple")
    }

    @Test
    fun speedTestPro() {
        standardModels()
        pro()
        speedTest("S9-diagnostics-speedtest-pro")
    }

    /** 自我測試有結果。 */
    @Test
    fun selfTest() {
        standardModels()
        val sel = g.selfTest
        @Suppress("UNCHECKED_CAST")
        val flow = sel.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(sel) as MutableStateFlow<SelfTestState>
        val old = flow.value
        fun case(id: String, acc: Float, ocr: Long, tr: Long, n: Int) = SelfTestCase(
            id, SelfTestScenes.title(id), ocr, n, acc,
            listOf(SelfTestBlock("本当に？嘘でしょ…", "本当に？嘘でしょ・", 0.9f)), listOf(SelfTestLine("本日休業", "本日公休", 520)), tr, 520,
        )
        val latest = SelfTestRun(
            1_765_400_000_000, "2.0.0", "PP-OCRv6 漫畫版", "本機・Hy-MT3 1.8B", 2100,
            listOf(case("app", 1f, 402, 3900, 10), case("manga", 0.96f, 280, 2600, 4), case("signs", 1f, 173, 2100, 5), case("subtitle", 1f, 126, 900, 2)),
        )
        val prev = latest.copy(at = 1_765_300_000_000, version = "1.9.1", cases = latest.cases.map { it.copy(ocrMs = it.ocrMs + 60, accuracy = 0.94f) })
        flow.value = SelfTestState(latest = latest, previous = prev, history = listOf(prev, latest))
        try {
            shot("S9-diagnostics-selftest", allow = resultsMayNameModels) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SelfTestSection()
                }
            }
        } finally {
            flow.value = old
        }
    }

    /** 匯出診斷資料的面板（專業模式才有入口）。 */
    @Test
    fun exportDiagnostics() {
        pro()
        sheet("S9-sheet-export-diagnostics") { ExportDiagnosticsContent(withText = false, busy = false, onShare = {}, onSave = {}) }
    }

    @Test
    fun exportDiagnosticsWithText() {
        pro()
        sheet("S9-sheet-export-diagnostics-text") { ExportDiagnosticsContent(withText = true, busy = true, onShare = {}, onSave = {}) }
    }

    // ── 記住翻過的句子 ───────────────────────────────────────────

    private fun memory(name: String, mode: MemoryMode, kept: KeptStats? = null, usage: MemoryUsage? = null, before: () -> Unit = {}) =
        shot(name, before = before) { MemorySettingsPage(mode, kept, usage, onBack = {}, onMode = {}, onClear = {}) }

    @Test
    fun memoryOff() = memory("S9-memory-off", MemoryMode.OFF)

    @Test
    fun memorySession() = memory("S9-memory-session", MemoryMode.SESSION)

    /** 跨次保留：寫已經記住幾句、可以清除。 */
    @Test
    fun memoryKeep() = memory("S9-memory-keep", MemoryMode.KEEP, KeptStats(1284, 356_000, 20_000))

    /** 專業模式：最下面多一組「這次用了幾次紀錄」。 */
    @Test
    fun memoryPro() {
        pro()
        memory(
            "S9-memory-pro", MemoryMode.KEEP, KeptStats(1284, 356_000, 20_000),
            MemoryUsage(listOf("相機" to TranslationMemory.Counts(), "螢幕" to TranslationMemory.Counts(41, 96, 5), "即時字幕" to TranslationMemory.Counts(3, 1, 0)), 12),
            before = toBottom,
        )
    }

    // ── 紀錄檔（專業模式）────────────────────────────────────────

    private val rows = listOf(
        LogRow(1, "12:01:03", "設定", AppLog.Level.INFO, "專業模式：開"),
        LogRow(2, "12:01:10", "螢幕", AppLog.Level.INFO, "開始：即時翻譯，日文 → 中文"),
        LogRow(3, "12:01:11", "模型", AppLog.Level.INFO, "載入 Hy-MT3 1.8B（NPU）"),
        LogRow(4, "12:01:14", "模型", AppLog.Level.WARN, "NPU 載入失敗，改用 CPU", "QNN context 建立失敗（error 1002）\n裝置：Snapdragon 8 Gen 2"),
        LogRow(5, "12:01:16", "模型", AppLog.Level.INFO, "載入 Hy-MT3 1.8B（CPU）花了 1.2 秒"),
        LogRow(6, "12:01:20", "螢幕", AppLog.Level.INFO, "第 1 輪：辨識 212 毫秒・14 塊；翻譯 3.9 秒（新翻 14）"),
        LogRow(
            7, "12:01:31", "翻譯", AppLog.Level.ERROR, "翻譯失敗（41 字）",
            "java.lang.IllegalStateException: llama_decode 回傳 -3\n  at tw.jptranslator.engine.llm.LocalLlm.generate(LocalLlm.kt:412)\n  at tw.jptranslator.engine.translate.TranslationService.translate(TranslationService.kt:188)\n當時：螢幕翻譯・即時・電池 39.2°C",
        ),
        LogRow(8, "12:01:40", "螢幕", AppLog.Level.INFO, "第 2 輪：辨識 198 毫秒・12 塊；翻譯 1.1 秒（新翻 2・這一次 10）"),
        LogRow(9, "12:02:05", "字幕", AppLog.Level.WARN, "10 秒沒有聲音"),
        LogRow(10, "12:02:30", "螢幕", AppLog.Level.INFO, "停止：使用者按了通知列的「停止」"),
    )

    private val previous = listOf(
        LogRow(-1, "09:14:02", "影片", AppLog.Level.INFO, "開始辨識：旅番組_京都の朝ごはん.mkv"),
        LogRow(-2, "09:20:44", "影片", AppLog.Level.ERROR, "NPU 沒有回應，App 重新開啟"),
    )

    private fun log(name: String, focus: Long? = null, withText: Boolean = false, rows: List<LogRow>? = this.rows, before: () -> Unit = {}) {
        pro()
        shot(name, before = before) { LogPage(rows, previous, focus, withText, onBack = {}, onCopyAll = {}, onCopyRow = {}, onExport = {}, onClear = {}) }
    }

    /** 警告和錯誤混在一般的紀錄裡（不能只靠顏色分）。 */
    @Test
    fun logMixed() = log("S9-log")

    /** 從錯誤卡片的「看紀錄檔」跳過來：那一行展開詳細資訊。 */
    @Test
    fun logExpanded() = log("S9-log-expanded", focus = 7, withText = true)

    @Test
    fun logErrorsOnly() = log("S9-log-errors-only", before = {
        rule.onNodeWithText("只看錯誤").performClick()
        rule.mainClock.advanceTimeBy(600)
    })

    @Test
    fun logEmpty() = log("S9-log-empty", rows = emptyList())

    /**
     * 簡易模式進到紀錄檔（舊的連結、通知）：只有一句說明。
     * 例外：這一頁的標題和說明本來就要寫「紀錄檔」三個字，告訴人這裡為什麼是空的。
     */
    @Test
    fun logLocked() = shot("S9-log-locked", allow = listOf("紀錄檔")) { LogScreen() }

    // ── 關於 ─────────────────────────────────────────────────────

    @Test
    fun aboutTop() = shot("S9-about") { AboutPage("翻譯飯糰", "2.0.0-preview1（200）", systemInfo = "", onBack = {}) }

    /**
     * 捲到最下面、展開授權清單。
     * 例外：開放原始碼授權的清單就是在列用到的模型和它們的授權，一定有模型名稱。
     */
    @Test
    fun aboutLicenses() = shot("S9-about-licenses", before = toBottom, allow = MODEL_NAMES) {
        AboutPage("翻譯飯糰", "2.0.0-preview1（200）", systemInfo = "", onBack = {}, licensesOpen = true)
    }

    @Test
    fun aboutPro() {
        pro()
        shot("S9-about-pro", before = toBottom) {
            AboutPage("翻譯飯糰", "2.0.0-preview1（200）", systemInfo = "llama.cpp b6123・NEON・dotprod・i8mm｜QNN 2.31", onBack = {})
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = bothThemes()
    }
}
