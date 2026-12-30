package tw.jptranslator

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ThemeMode
import tw.jptranslator.engine.asr.AsrStatus
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.AppRoot
import tw.jptranslator.ui.nav.LocalUseCase
import tw.jptranslator.ui.nav.Tab
import tw.jptranslator.ui.theme.AppTheme
import java.io.File
import java.io.RandomAccessFile

/**
 * 畫面截圖測試共用的部分：把每個畫面畫成圖片存到 build/visual/，給人（和 AI）實際看排版。
 * 不比對像素——只確認畫面畫得出來、不會當掉；另外有一個真的斷言：**簡易模式的畫面上不能出現模型名稱和除錯資訊**
 * （見 [checkSimple]）。
 *
 * 執行（要加 -PvisualCheck 才會編這個資料夾）：
 *   ./gradlew :app:testDebugUnitTest -PvisualCheck --offline --tests 'tw.jptranslator.Visual*'
 *
 * 檔名：`S<設計規格的節>-<頁>-<狀態>-light|dark.png`。
 * 這台機器的 locale 是 POSIX，測試函式一律用英文名稱（中文名會產生中文檔名的 class，寫不出來）。
 */
abstract class VisualBase(protected val dark: Boolean) {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    protected val out = File("build/visual").apply { mkdirs() }
    protected val g get() = App.graph
    protected val suffix get() = if (dark) "dark" else "light"

    @Before
    fun cleanStart() {
        AppLog.resetForTest()
        clearVideoJobs()
        g.catalog.urls = emptyList()
    }

    /** 每一張畫完都回到簡易模式的預設值：專業模式的畫面不會影響下一張的簡易模式檢查。 */
    @After
    fun reset() {
        g.settings.update { it.copy(proMode = false, debugOverlay = true) }
        SubtitleBus._running.value = false
        SubtitleBus._status.value = ""
        SubtitleBus._partial.value = ""
        SubtitleBus._lines.value = emptyList()
        SubtitleBus._silent.value = false
        ScreenTranslateBus._running.value = false
        ScreenTranslateBus._status.value = ""
        ScreenTranslateBus._timing.value = ScreenTranslateBus.Timing()
        ScreenTranslateBus.source.value = Lang.JA
        VideoSubtitleBus._running.value = false
        clearVideoJobs()
        AppLog.resetForTest()
    }

    private fun clearVideoJobs() {
        val store = VideoSubtitleBus.store
        store.jobs.value.forEach { store.remove(it.id) }
    }

    // ── 假的狀態 ─────────────────────────────────────────────────

    /** 打開專業模式。[debug]：「在各頁顯示除錯資訊」開不開。 */
    protected fun pro(debug: Boolean = true) {
        g.settings.update { it.copy(proMode = true, debugOverlay = debug) }
    }

    /**
     * 假裝這些模型已經下載好（建立大小相同的空檔），並讓本機翻譯模型看起來已經載入。
     * 引擎的狀態是內部的，這裡用反射直接設定（只有截圖用）。
     */
    protected fun fakeModels(vararg ids: String, llmReady: Boolean = true) {
        for (id in ids) {
            val spec = g.models.spec(id) ?: error("沒有這個模型：$id")
            for (f in spec.files) {
                val file = g.models.fileOf(spec, f)
                file.parentFile?.mkdirs()
                RandomAccessFile(file, "rw").use { it.setLength(maxOf(f.size, 1L)) }
            }
        }
        g.models.refreshStates()
        // 有些狀態是別的執行緒跟著模型清單更新的：等它看得到翻譯模型（最多 1.5 秒）
        val deadline = System.currentTimeMillis() + 1500
        while (System.currentTimeMillis() < deadline && g.translator.localModel(UseCase.CONVERSATION) == null) Thread.sleep(50)
        Thread.sleep(200)
        val llm = g.translator.localModel(UseCase.CONVERSATION)
        setField(g.llm, "_status", if (llm != null && llmReady) LlmStatus.Ready(llm.name, "", 3200, 1) else LlmStatus.Idle)
        if (llm != null && llmReady) setLoaded(llm.name)
        setField(g.asr, "_status", AsrStatus.Idle)
    }

    /** 最常用的一組：標準組合全部下載好了。 */
    protected fun standardModels() = fakeModels("hy-mt3-1.8b", "plamo-3-translate-0.8b", "sensevoice", "haas-ja-v1.5", ModelCatalog.OCR_MANGA)

    /** 假裝這些翻譯模型已經載入記憶體。 */
    protected fun setLoaded(vararg names: String) {
        setField(g.llm, "_loaded", names.toList())
        val keys = names.mapNotNull { n -> g.models.models.value.firstOrNull { it.name == n } }
            .map { "${g.models.primaryFile(it).path}|${g.settings.current.llmContext}|${if (g.settings.current.llmGpu) 99 else 0}" }
            .toSet()
        g.llm.javaClass.getDeclaredField("readyKeys").apply { isAccessible = true }.set(g.llm, keys)
    }

    protected fun nameOf(id: String) = g.models.models.value.first { it.id == id }.name

    @Suppress("UNCHECKED_CAST")
    protected fun <T> setField(target: Any, name: String, value: T) {
        val field = target.javaClass.getDeclaredField(name).apply { isAccessible = true }
        (field.get(target) as MutableStateFlow<T>).value = value
    }

    /** 等背景讀檔的畫面（逐句內容、對照）讀完再往下。 */
    protected fun settle() {
        Thread.sleep(500)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
    }

    // ── 畫圖 ─────────────────────────────────────────────────────

    /**
     * 把 [content] 畫成一張圖。[before]：畫出來之後、截圖之前要做的事（點開選單、捲動…）。
     * [screen]：畫面上有對話框、選單這種另外開的視窗時設成 true（整個螢幕一起截）。
     * [allow]：簡易模式檢查的例外——文字裡包含這些字的那一段不檢查（每個例外都要在呼叫的地方寫為什麼）。
     */
    protected fun shot(
        name: String,
        before: () -> Unit = {},
        onboarded: Boolean = true,
        whatsNew: Boolean = false,
        screen: Boolean = false,
        allow: List<String> = emptyList(),
        content: @Composable () -> Unit,
    ) {
        val mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
        g.settings.update { it.copy(themeMode = mode, onboardingDone = onboarded, whatsNewSeen = !whatsNew) }
        // 有些畫面有轉圈的動畫，等不到「靜止」：自己控制時間
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(mode) { Surface(Modifier.fillMaxSize()) { content() } } }
        rule.mainClock.advanceTimeBy(600)
        before()
        rule.mainClock.advanceTimeBy(600)
        val path = File(out, "$name-$suffix.png").path
        if (screen) captureScreenRoboImage(path) else rule.onRoot().captureRoboImage(path)
        checkSimple(name, composeTexts(), allow)
    }

    /**
     * 把畫面往上捲 [dp]：慢慢拖、停一下才放開（不會甩出去，捲多少就是多少）。一次最多拖大半個畫面，多的分幾次。
     */
    protected fun scrollUp(dp: Int) {
        var left = dp
        while (left > 0) {
            val step = minOf(left, 500)
            rule.onRoot().performTouchInput {
                down(Offset(centerX, bottom * 0.85f))
                // 先越過「開始算拖曳」的距離，再拖要捲的量
                moveBy(Offset(0f, -viewConfiguration.touchSlop), delayMillis = 16)
                repeat(10) { moveBy(Offset(0f, -step.dp.toPx() / 10), delayMillis = 32) }
                repeat(4) { moveBy(Offset.Zero, delayMillis = 100) }
                up()
            }
            rule.mainClock.advanceTimeBy(300)
            left -= step
        }
    }

    /** 整個 App（含底部導覽）停在 [tab] 這一頁的樣子。[tab]："translate"、"camera"、"screen"、"subtitles"、"more"、"video"、"settings"、"models"。 */
    protected fun app(
        name: String,
        tab: String,
        before: () -> Unit = {},
        onboarded: Boolean = true,
        whatsNew: Boolean = false,
        screen: Boolean = false,
        allow: List<String> = emptyList(),
    ) {
        val requested = tab.takeIf { it == "video" || it.startsWith("tool-") || it == "settings" || it == "models" }
        if (requested == null) g.settings.update { it.copy(lastTab = tab) }
        shot(name, before, onboarded, whatsNew, screen, allow) {
            AppRoot(MutableStateFlow(null), MutableStateFlow(requested), MutableStateFlow(null))
        }
    }

    /**
     * 直接畫某一頁的內容，外面包一個和 App 一樣的底部導覽（沒辦法從整個 App 走到的狀態用）。
     * [running]：哪幾格有「執行中」的紅點。
     */
    protected fun shell(
        name: String,
        tab: Tab,
        running: Set<Tab> = emptySet(),
        before: () -> Unit = {},
        allow: List<String> = emptyList(),
        content: @Composable () -> Unit,
    ) = shot(name, before, allow = allow) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                CompositionLocalProvider(LocalUseCase provides useCaseOf(tab)) { content() }
            }
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = t == tab,
                        onClick = {},
                        icon = {
                            BadgedBox(badge = { if (t in running) Badge(Modifier.semantics { contentDescription = "執行中" }) }) {
                                Icon(if (t == tab) t.selectedIcon else t.icon, null)
                            }
                        },
                        label = { Text(t.label) },
                    )
                }
            }
        }
    }

    private fun useCaseOf(t: Tab): UseCase? = when (t) {
        Tab.TRANSLATE -> UseCase.CONVERSATION
        Tab.CAMERA -> UseCase.CAMERA
        Tab.SCREEN -> UseCase.SCREEN
        Tab.SUBTITLES -> UseCase.LIVE_SUBTITLE
        Tab.MORE -> null
    }

    /**
     * 下方滑出的面板的內容：畫在變暗的頁面上、貼著底部（真的面板是另一個視窗，直接畫內容比較穩）。
     */
    protected fun sheet(name: String, before: () -> Unit = {}, allow: List<String> = emptyList(), content: @Composable () -> Unit) =
        shot(name, before, allow = allow) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), contentAlignment = Alignment.BottomCenter) {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(Modifier.padding(top = 24.dp)) { content() }
                }
            }
        }

    /** 把一張自己畫的圖存起來（浮動視窗這種不是 Compose 的畫面）。只有一種樣子的圖 [themed] 設成 false，檔名不加深淺色。 */
    protected fun save(name: String, bitmap: Bitmap, themed: Boolean = false) {
        val file = File(out, if (themed) "$name-$suffix.png" else "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 量好、排好一個 Android View（寬度固定、高度看內容，或兩個都固定）。 */
    protected fun layout(view: View, width: Int, height: Int? = null) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            if (height != null) View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY) else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    protected fun draw(view: View, canvas: Canvas, left: Float, top: Float) {
        canvas.save()
        canvas.translate(left, top)
        view.draw(canvas)
        canvas.restore()
    }

    // ── 簡易模式的檢查 ───────────────────────────────────────────

    /** Compose 畫面上所有的字（含對話框）：文字、輸入框裡的字、圖示的說明。 */
    protected fun composeTexts(): List<String> {
        val found = ArrayList<String>()
        fun walk(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { found += it.text }
            n.config.getOrNull(SemanticsProperties.EditableText)?.let { found += it.text }
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { found += it }
            n.children.forEach(::walk)
        }
        rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach(::walk)
        return found
    }

    /**
     * Android View（浮動視窗）上看得到的字。藏起來的不算：
     * 例如字幕視窗的「除錯資訊」那一列在簡易模式是 GONE，View 還在樹裡但畫面上沒有。
     */
    protected fun viewTexts(root: View): List<String> {
        val found = ArrayList<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView && v.text.isNotBlank()) found += v.text.toString()
            v.contentDescription?.let { found += it.toString() }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return found
    }

    /**
     * 簡易模式（`settings.proMode == false`）的畫面上不能出現：
     *  1. 模型名稱——目錄裡每個要下載的模型的簡稱（[ModelCatalog.builtIn] 的 shortName），加上各家模型的系列名；
     *  2. 除錯資訊的記號——[DEBUG_MARKERS]。
     *
     * 專業模式的畫面不檢查。例外只有呼叫時用 [allow] 明講的那幾段文字（每一個都在呼叫的地方寫了原因）。
     * 違規會記到 build/visual/simple-mode-violations.txt（一次看得到全部），然後讓測試失敗。
     */
    protected fun checkSimple(name: String, texts: List<String>, allow: List<String> = emptyList()) {
        if (g.settings.current.proMode) return
        val bad = ArrayList<String>()
        for (t in texts) {
            if (allow.any { it in t }) continue
            val hit = MODEL_NAMES.firstOrNull { it in t } ?: DEBUG_MARKERS.firstOrNull { it.containsMatchIn(t) }?.pattern
            if (hit != null) bad += "「$hit」←「${t.replace('\n', '⏎').take(80)}」"
        }
        if (bad.isEmpty()) return
        val report = "$name-$suffix：\n" + bad.distinct().joinToString("\n") { "    $it" } + "\n"
        File(out, "simple-mode-violations.txt").appendText(report)
        throw AssertionError("簡易模式的畫面出現了不該有的字\n$report")
    }

    companion object {
        /**
         * 不算模型名稱的：
         *  - 「手機內建語音辨識」「Google ML Kit 語音辨識」「Google ML Kit」：不用下載、系統內建的，名稱本身就是白話的說明；
         *  - 太短、會誤判的（少於 5 個字）。
         */
        private val NOT_MODEL_NAMES = setOf("手機內建語音辨識", "Google ML Kit 語音辨識", "Google ML Kit")

        /** 各家模型的系列名：畫面上寫「Hy-MT3 7B・CPU」「SenseVoice」這種不完整的名稱也抓得到。 */
        private val MODEL_FAMILIES = listOf(
            "Hy-MT", "PLaMo", "Gemma", "Qwen", "GalTransl", "Sakura", "Index-Translate",
            "SenseVoice", "Whisper", "Haas", "ReazonSpeech", "Moonshine", "Parakeet", "FireRedASR", "X-ASR", "Cohere Transcribe", "PP-OCR",
        )

        val MODEL_NAMES: List<String> by lazy {
            (ModelCatalog.builtIn.filter { !it.bundled }.flatMap { listOf(it.name, it.shortName) }.filter { it.length >= 5 && it !in NOT_MODEL_NAMES } + MODEL_FAMILIES).distinct()
        }

        /**
         * 除錯資訊才會有的字：每句下面那一行（「｜翻譯 0.58s」「｜辨識 0.3s」「新翻」）、退回 CPU、紀錄檔、診斷資料、除錯資訊。
         * 「新翻」前面是「重」的不算（「重新翻一次」是一般的說明文字）。
         */
        val DEBUG_MARKERS = listOf("｜翻譯 ", "｜辨識 ", "(?<!重)新翻", "NPU→CPU", "紀錄檔", "匯出診斷資料", "除錯資訊").map { Regex(it) }
    }
}

/** 每個畫面畫兩次：淺色、深色。 */
internal fun bothThemes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
