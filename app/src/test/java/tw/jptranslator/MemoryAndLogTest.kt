package tw.jptranslator

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.Lang
import tw.jptranslator.core.MemoryMode
import tw.jptranslator.core.ModelPack
import tw.jptranslator.core.NpuCheckState
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.translate.Origin
import tw.jptranslator.engine.translate.Translation
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.engine.translate.TranslationMemory
import tw.jptranslator.engine.translate.TranslationStore
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** 2.0 的基礎：記住翻過的句子（三段）、三種組合、紀錄檔、NPU 預設關。 */
class MemoryAndLogTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @After
    fun tearDown() = AppLog.resetForTest()

    private fun done(text: String, model: String = "Hy-MT3 1.8B") =
        Translation(text, "本機・$model", local = true, info = TranslationInfo(model, "CPU", ms = 500))

    private fun memory(mode: MemoryMode, file: File = File(tmp.root, "t.jsonl"), version: Int = 1): TranslationMemory {
        var m = mode
        return TranslationMemory(TranslationStore(file, version = version), { m })
    }

    // ── 記住翻過的句子 ──

    @Test
    fun offNeverRemembers() {
        val m = memory(MemoryMode.OFF)
        m.begin(UseCase.SCREEN)
        m.put(UseCase.SCREEN, "k", done("譯"))
        assertNull("不紀錄：同一次使用也要重翻", m.get(UseCase.SCREEN, "k"))
        assertEquals(0, m.sessionSize(UseCase.SCREEN))
        assertEquals(0, m.keptSize())
        assertEquals("新翻的還是要數", 1, m.counts(UseCase.SCREEN).fresh)
    }

    @Test
    fun sessionRemembersUntilEnd() {
        val m = memory(MemoryMode.SESSION)
        m.begin(UseCase.SCREEN)
        m.put(UseCase.SCREEN, "k", done("譯"))
        val hit = m.get(UseCase.SCREEN, "k")
        assertEquals("譯", hit?.text)
        assertEquals(Origin.SESSION, hit?.info?.origin)
        assertEquals(TranslationMemory.Counts(fresh = 1, session = 1, kept = 0), m.counts(UseCase.SCREEN))
        // 三個功能各記各的
        m.begin(UseCase.CAMERA)
        assertNull(m.get(UseCase.CAMERA, "k"))
        // 結束就清空：再開始一次要重翻
        m.end(UseCase.SCREEN)
        assertEquals(0, m.sessionSize(UseCase.SCREEN))
        m.begin(UseCase.SCREEN)
        assertNull(m.get(UseCase.SCREEN, "k"))
        // 這一次的紀錄不會寫進手機
        assertEquals(0, m.keptSize())
        assertFalse(File(tmp.root, "t.jsonl").exists())
    }

    @Test
    fun keepSurvivesSessionsAndRestarts() {
        val file = File(tmp.root, "t.jsonl")
        val m = memory(MemoryMode.KEEP, file)
        m.begin(UseCase.LIVE_SUBTITLE)
        // 即時字幕很短的狀聲詞也照樣記
        m.put(UseCase.LIVE_SUBTITLE, "k:わっ", done("哇"))
        m.end(UseCase.LIVE_SUBTITLE)
        m.begin(UseCase.LIVE_SUBTITLE)
        assertEquals(Origin.KEPT, m.get(UseCase.LIVE_SUBTITLE, "k:わっ")?.info?.origin)
        // 從檔案拿過一次之後，這一次使用中再拿就算「這一次」
        assertEquals(Origin.SESSION, m.get(UseCase.LIVE_SUBTITLE, "k:わっ")?.info?.origin)
        // 關掉 App 再開
        val again = memory(MemoryMode.KEEP, file)
        again.begin(UseCase.LIVE_SUBTITLE)
        val hit = again.get(UseCase.LIVE_SUBTITLE, "k:わっ")
        assertEquals("哇", hit?.text)
        assertEquals(Origin.KEPT, hit?.info?.origin)
        assertTrue(hit!!.local)
        assertEquals(1, again.keptSize())
        assertEquals(file.length(), again.keptBytes())
        // 別的功能存的不共用
        assertNull(again.get(UseCase.SCREEN, "k:わっ"))
        // 清除紀錄
        assertEquals(1, again.clearKept())
        assertEquals(0, again.keptSize())
        assertNull(again.get(UseCase.LIVE_SUBTITLE, "k:わっ"))
    }

    @Test
    fun keepRemembersCloudTranslationsTheSameWay() {
        val file = File(tmp.root, "t.jsonl")
        val m = memory(MemoryMode.KEEP, file)
        m.put(UseCase.CAMERA, "C:x", Translation("雲端譯", "雲端・Gemini", local = false, info = TranslationInfo("Gemini", null, origin = Origin.CLOUD)))
        val hit = memory(MemoryMode.KEEP, file).get(UseCase.CAMERA, "C:x")
        assertEquals("雲端譯", hit?.text)
        assertFalse("讀回來要知道不是本機翻的", hit!!.local)
        assertEquals("Gemini", hit.info?.model)
    }

    @Test
    fun appUpdateDropsKeptRecords() {
        val file = File(tmp.root, "t.jsonl")
        memory(MemoryMode.KEEP, file, version = 41).put(UseCase.SCREEN, "k", done("譯"))
        assertNotNull(memory(MemoryMode.KEEP, file, version = 41).get(UseCase.SCREEN, "k"))
        assertNull("換了版本：舊紀錄全部不算數", memory(MemoryMode.KEEP, file, version = 42).get(UseCase.SCREEN, "k"))
    }

    @Test
    fun blockTranslatorForgetsTextThatLeftTheScreenWhenNotRemembering(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var now = 0L
        val calls = AtomicInteger()
        val tr = BlockTranslator(scope, Lang.JA, clock = { now }, forget = { true }) { text, _ ->
            calls.incrementAndGet()
            "譯:$text"
        }
        try {
            tr.want(listOf("a"))
            withTimeout(5000) { tr.translations.first { "a" in it } }
            // 還在畫面上：不重翻
            now += 10_000
            tr.want(listOf("a"))
            assertEquals(1, calls.get())
            // 離開畫面一下子（辨識結果跳動）：還留著
            now += 500
            tr.want(listOf("b"))
            withTimeout(5000) { tr.translations.first { "b" in it } }
            assertTrue("a" in tr.translations.value)
            // 離開超過 FORGET_MS：忘記，再出現要重翻
            now += BlockTranslator.FORGET_MS + 1
            tr.want(listOf("b"))
            assertFalse("a" in tr.translations.value)
            tr.want(listOf("a", "b"))
            withTimeout(5000) { tr.translations.first { "a" in it } }
            assertEquals(3, calls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun translationInfoLine() {
        assertEquals("Hy-MT3 1.8B・CPU｜翻譯 0.58s｜新翻", TranslationInfo("Hy-MT3 1.8B", "CPU", ms = 580).line())
        assertEquals("Hy-MT3 1.8B・NPU→CPU｜翻譯 0.71s｜新翻", TranslationInfo("Hy-MT3 1.8B", "CPU", fellBack = "載入失敗", ms = 710).line())
        assertEquals("Hy-MT3 1.8B・CPU｜這一次", done("x").from(Origin.SESSION).info!!.line())
        assertEquals("Gemini｜翻譯 1.20s｜雲端", TranslationInfo("Gemini", null, ms = 1200, origin = Origin.CLOUD).line())
    }

    // ── 三種組合 ──

    private fun pickWith(pack: ModelPack, u: UseCase, slot: ModelSlot, from: Lang? = null) = ModePlan.choose(
        u, slot, ModelCatalog.builtIn,
        installed = { it.bundled || it.id in Recommended.allIds(pack) },
        accept = { from == null || it.promptStyle.onlyFrom == null || it.promptStyle.onlyFrom == from },
        preferId = Recommended.model(u, slot, pack),
    ).spec?.id

    @Test
    fun packsPickTheModelsInTheSpec() {
        val llm = ModelSlot.LLM
        // 輕量：全部最小的翻譯模型，語音只有 SenseVoice
        for (u in UseCase.entries) assertEquals("輕量 $u", "plamo-3-translate-0.8b", pickWith(ModelPack.LIGHT, u, llm))
        assertEquals("sensevoice", pickWith(ModelPack.LIGHT, UseCase.LIVE_SUBTITLE, ModelSlot.ASR_JA))
        assertEquals("sensevoice", pickWith(ModelPack.LIGHT, UseCase.VIDEO_SUBTITLE, ModelSlot.ASR_ZH))
        // 標準
        assertEquals("hy-mt3-1.8b", pickWith(ModelPack.STANDARD, UseCase.CONVERSATION, llm))
        assertEquals("hy-mt3-1.8b", pickWith(ModelPack.STANDARD, UseCase.SCREEN, llm))
        assertEquals("plamo-3-translate-0.8b", pickWith(ModelPack.STANDARD, UseCase.LIVE_SUBTITLE, llm))
        assertEquals("haas-ja-v1.5", pickWith(ModelPack.STANDARD, UseCase.LIVE_SUBTITLE, ModelSlot.ASR_JA))
        assertEquals("whisper-large-v3-turbo", pickWith(ModelPack.STANDARD, UseCase.VIDEO_SUBTITLE, ModelSlot.ASR_ZH))
        // 漫畫・動漫：螢幕、相機、影片用 GalTransl；翻譯頁 Hy-MT3；即時字幕維持最快的
        assertEquals("galtransl-v4-4b", pickWith(ModelPack.MANGA, UseCase.SCREEN, llm, Lang.JA))
        assertEquals("galtransl-v4-4b", pickWith(ModelPack.MANGA, UseCase.CAMERA, llm, Lang.JA))
        assertEquals("galtransl-v4-4b", pickWith(ModelPack.MANGA, UseCase.VIDEO_SUBTITLE, llm, Lang.JA))
        assertEquals("hy-mt3-1.8b", pickWith(ModelPack.MANGA, UseCase.CONVERSATION, llm))
        assertEquals("plamo-3-translate-0.8b", pickWith(ModelPack.MANGA, UseCase.LIVE_SUBTITLE, llm))
        assertEquals("sensevoice", pickWith(ModelPack.MANGA, UseCase.VIDEO_SUBTITLE, ModelSlot.ASR_ZH))
        // GalTransl 只會日翻中：方向切成中 → 日時自動改用 Hy-MT3
        assertEquals("hy-mt3-1.8b", pickWith(ModelPack.MANGA, UseCase.SCREEN, llm, Lang.ZH))
        assertEquals("hy-mt3-1.8b", pickWith(ModelPack.MANGA, UseCase.CAMERA, llm, Lang.ZH))
        // 每個組合都用 PP-OCRv6 漫畫版
        for (p in ModelPack.entries) assertEquals(ModelCatalog.OCR_MANGA, pickWith(p, UseCase.SCREEN, ModelSlot.OCR))
    }

    @Test
    fun packsFitATwelveGigabytePhone() {
        fun gb(pack: ModelPack) = Recommended.allIds(pack).sumOf { id -> ModelCatalog.builtIn.first { it.id == id }.totalBytes } / 1e9
        // 設計文件 S8 寫的大小
        assertEquals(0.8, gb(ModelPack.LIGHT), 0.1)
        assertEquals(3.9, gb(ModelPack.STANDARD), 0.1)
        assertEquals(5.7, gb(ModelPack.MANGA), 0.1)
        // 12 GB 的手機翻譯模型的預算約 4 GB（LlmBudget 的 35%）：組合裡每個翻譯模型都要放得下
        for (p in ModelPack.entries) for (id in Recommended.allIds(p)) {
            val spec = ModelCatalog.builtIn.first { it.id == id }
            assertTrue("$p $id", spec.totalBytes < 4_000_000_000L)
        }
    }

    // ── NPU 預設關 ──

    @Test
    fun npuIsOffUntilTheCheckPasses() {
        val fresh = Settings()
        assertFalse(fresh.npuEnabled)
        assertFalse(fresh.ocrNpu)
        for (u in UseCase.entries) assertFalse(fresh.npuAllowed(u))
        // 沒通過檢測，開關開著也不算數
        assertFalse(fresh.copy(npuEnabled = true).npuAllowed(UseCase.SCREEN))
        val on = fresh.copy(npuEnabled = true, npuCheck = NpuCheckState.PARTIAL, npuVisionOk = true, npuSpeechOk = false)
        // 只有一部分通過：通過的那幾種才用 NPU
        assertTrue(on.npuAllowed(UseCase.SCREEN))
        assertTrue(on.npuAllowed(UseCase.CAMERA))
        assertFalse(on.npuAllowed(UseCase.CONVERSATION))
        assertFalse(on.npuAllowed(UseCase.LIVE_SUBTITLE))
        // 簡易模式不顯示除錯資訊
        assertFalse(fresh.showDebug)
        assertTrue(fresh.copy(proMode = true).showDebug)
        assertFalse(fresh.copy(proMode = true, debugOverlay = false).showDebug)
        assertEquals(MemoryMode.SESSION, fresh.memoryMode)
        assertEquals(ModelPack.STANDARD, fresh.pack)
    }

    // ── 紀錄檔 ──

    @Test
    fun logHidesTextUnlessAskedTo() {
        assertEquals("5 字", AppLog.text("こんにちは"))
        AppLog.withText = { true }
        assertEquals("「こんにちは」", AppLog.text("こんにちは"))
    }

    @Test
    fun logKeepsTheLatestLinesAndFindsErrorDetails() {
        AppLog.ambient = { "溫度正常・可用記憶體 2.1 GB" }
        repeat(AppLog.MAX + 10) { AppLog.i("螢幕", "第 $it 行") }
        assertEquals(AppLog.MAX, AppLog.snapshot().size)
        assertEquals("第 10 行", AppLog.snapshot().first().text)
        val cause = IllegalStateException("llama_decode 沒有在時限內回來")
        AppLog.e("翻譯", "失敗：逾時", RuntimeException("逾時 20000 ms", cause), user = "翻譯花太久，先停下來了", where = "階段：翻譯（41 字）\n模型：GalTransl v4 4B・CPU")
        val line = AppLog.findError("翻譯花太久，先停下來了")
        assertNotNull(line)
        val detail = line!!.detail!!
        assertTrue(detail, detail.contains("階段：翻譯（41 字）"))
        assertTrue(detail, detail.contains("RuntimeException: 逾時 20000 ms"))
        assertTrue(detail, detail.contains("← IllegalStateException: llama_decode"))
        assertTrue(detail, detail.contains("當時：溫度正常"))
        assertNull(AppLog.findError("別的訊息"))
        assertTrue(AppLog.dump().contains("✕ 失敗：逾時"))
        AppLog.clear()
        assertTrue(AppLog.snapshot().isEmpty())
    }

    @Test
    fun logWritesToFileOnlyInProModeAndKeepsThePreviousRun() {
        val dir = File(tmp.root, "log")
        var pro = false
        AppLog.open(dir) { pro }
        AppLog.i("App", "簡易模式的第一行")
        Thread.sleep(100)
        assertFalse("簡易模式不寫檔", File(dir, "current.log").exists())
        // 打開專業模式：這次開 App 以來的都補寫進去
        pro = true
        AppLog.i("App", "專業模式的一行")
        val current = File(dir, "current.log")
        val deadline = System.currentTimeMillis() + 5000
        while ((!current.exists() || current.readLines().size < 2) && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(2, current.readLines().size)
        // 下次開 App：上一次的留在 previous
        AppLog.resetForTest()
        AppLog.open(dir) { true }
        assertEquals(2, AppLog.previousLines().size)
        assertTrue(AppLog.previousLines().last().contains("專業模式的一行"))
        assertTrue(AppLog.dump().contains("上一次開 App 的最後 2 行"))
    }
}
