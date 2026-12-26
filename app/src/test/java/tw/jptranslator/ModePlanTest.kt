package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.translate.TranslationService
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase

/** 每種用法自動挑模型的規則。 */
class ModePlanTest {

    private val all = ModelCatalog.builtIn

    private fun pick(
        u: UseCase,
        slot: ModelSlot,
        installed: Set<String>,
        pinned: String? = null,
        accept: (ModelSpec) -> Boolean = { true },
    ) = ModePlan.choose(u, slot, all, { it.bundled || it.id in installed }, pinned, accept)

    @Test
    fun everyBuiltInModelIsRankedForEveryUseCaseThatNeedsIt() {
        // 新增模型時忘了排進偏好順序，它就永遠不會被自動挑到：這裡擋下來
        for (u in UseCase.entries) {
            for (slot in ModePlan.slots(u)) {
                val order = ModePlan.preference(u, slot)
                val fits = all.filter { !it.retired && it.kind == slot.kind && (slot.lang == null || slot.lang in it.languages) }.map { it.id }
                assertEquals("$u $slot 的順序要剛好包含所有適用的模型", fits.toSet(), order.toSet())
                assertEquals("$u $slot 沒有重複", order.size, order.toSet().size)
            }
        }
        assertEquals(listOf(ModelSlot.LLM, ModelSlot.OCR), ModePlan.slots(UseCase.CAMERA))
        assertEquals(listOf(ModelSlot.LLM, ModelSlot.ASR_JA, ModelSlot.ASR_ZH), ModePlan.slots(UseCase.CONVERSATION))
        assertEquals(UseCase.entries.toList(), ModePlan.useCases(ModelKind.LLM))
        assertEquals(listOf(UseCase.CAMERA, UseCase.SCREEN), ModePlan.useCases(ModelKind.OCR))
    }

    @Test
    fun withOnlyTheRecommendedModelEveryUseCaseUsesIt() {
        // 只下載了推薦的 Hy-MT3 1.8B：每種用法都用它（不會因為「最適合的沒下載」而沒有模型可用）
        val only = setOf("hy-mt3-1.8b", "sensevoice")
        for (u in UseCase.entries) {
            val c = pick(u, ModelSlot.LLM, only)
            assertEquals(u.name, "hy-mt3-1.8b", c.spec?.id)
            assertFalse(c.pinned)
        }
        // 對話最適合的就是它：不提建議；看漫畫最建議的是 GalTransl，提一下
        assertNull(pick(UseCase.CONVERSATION, ModelSlot.LLM, only).better)
        assertEquals("galtransl-v4-4b", pick(UseCase.SCREEN, ModelSlot.LLM, only).better?.id)
        assertNull(pick(UseCase.VIDEO_SUBTITLE, ModelSlot.LLM, only).better)
    }

    @Test
    fun eachUseCaseGetsItsOwnBestModel() {
        val many = setOf("hy-mt3-1.8b", "plamo-3-translate-0.8b", "galtransl-v4-4b", "gemma-4-e4b")
        assertEquals("hy-mt3-1.8b", pick(UseCase.CONVERSATION, ModelSlot.LLM, many).spec?.id)
        assertEquals("hy-mt3-1.8b", pick(UseCase.CAMERA, ModelSlot.LLM, many).spec?.id)
        assertEquals("galtransl-v4-4b", pick(UseCase.SCREEN, ModelSlot.LLM, many).spec?.id)
        assertEquals("plamo-3-translate-0.8b", pick(UseCase.LIVE_SUBTITLE, ModelSlot.LLM, many).spec?.id)
        assertEquals("hy-mt3-1.8b", pick(UseCase.VIDEO_SUBTITLE, ModelSlot.LLM, many).spec?.id)
        // 下載了 7B 來試，影片的「自動」不會因此換成只能在 CPU 上翻的（辨識和翻譯就不能同時進行了）
        assertEquals("hy-mt3-1.8b", pick(UseCase.VIDEO_SUBTITLE, ModelSlot.LLM, setOf("hy-mt3-7b", "hy-mt3-1.8b")).spec?.id)
        assertEquals("galtransl-v4-4b", pick(UseCase.VIDEO_SUBTITLE, ModelSlot.LLM, setOf("hy-mt3-7b", "galtransl-v4-4b")).spec?.id)
        // 都已經是最適合的：沒有建議
        assertTrue(UseCase.entries.all { pick(it, ModelSlot.LLM, many).better == null })
    }

    @Test
    fun oneWayModelIsSkippedForTheOtherDirection() {
        val many = setOf("hy-mt3-1.8b", "galtransl-v4-4b")
        val canZh = { s: ModelSpec -> s.promptStyle.onlyFrom.let { it == null || it == Lang.ZH } }
        // 螢幕翻譯中文畫面（中翻日）：GalTransl 只會日翻中，換下一個
        assertEquals("hy-mt3-1.8b", pick(UseCase.SCREEN, ModelSlot.LLM, many, accept = canZh).spec?.id)
        // 就算指定了 GalTransl 也一樣（指定的不能用就照自動挑）
        val pinned = pick(UseCase.SCREEN, ModelSlot.LLM, many, pinned = "galtransl-v4-4b", accept = canZh)
        assertEquals("hy-mt3-1.8b", pinned.spec?.id)
        assertFalse(pinned.pinned)
        // 只有只會日翻中的模型：中翻日沒有本地模型可用
        assertNull(pick(UseCase.SCREEN, ModelSlot.LLM, setOf("galtransl-v4-4b"), accept = canZh).spec)
    }

    @Test
    fun pinnedModelWinsUnlessItIsMissing() {
        val many = setOf("hy-mt3-1.8b", "plamo-3-translate-2b")
        val c = pick(UseCase.CONVERSATION, ModelSlot.LLM, many, pinned = "plamo-3-translate-2b")
        assertEquals("plamo-3-translate-2b", c.spec?.id)
        assertTrue(c.pinned)
        assertNull("指定的不提建議", c.better)
        // 指定的被刪掉了：照自動挑，不會沒有模型
        val gone = pick(UseCase.CONVERSATION, ModelSlot.LLM, setOf("hy-mt3-1.8b"), pinned = "plamo-3-translate-2b")
        assertEquals("hy-mt3-1.8b", gone.spec?.id)
        assertFalse(gone.pinned)
        // 指定了別種的模型（不該發生）：不理它
        assertEquals("hy-mt3-1.8b", pick(UseCase.CONVERSATION, ModelSlot.LLM, many, pinned = "sensevoice").spec?.id)
    }

    @Test
    fun speechModelsDifferByUseCaseAndLanguage() {
        val asr = setOf("sensevoice", "parakeet-tdt-ctc-0.6b-ja", "whisper-large-v3-turbo", "fire-red-asr2-aed")
        assertEquals("parakeet-tdt-ctc-0.6b-ja", pick(UseCase.CONVERSATION, ModelSlot.ASR_JA, asr).spec?.id)
        assertEquals("sensevoice", pick(UseCase.CONVERSATION, ModelSlot.ASR_ZH, asr).spec?.id)
        assertEquals("parakeet-tdt-ctc-0.6b-ja", pick(UseCase.VIDEO_SUBTITLE, ModelSlot.ASR_JA, asr).spec?.id)
        assertEquals("fire-red-asr2-aed", pick(UseCase.VIDEO_SUBTITLE, ModelSlot.ASR_ZH, asr).spec?.id)
        // 1.9.0：下載了 Haas v1.5 就都用它；只有對話版時，對話用它，字幕和影片還是用 Parakeet
        for (u in listOf(UseCase.CONVERSATION, UseCase.LIVE_SUBTITLE, UseCase.VIDEO_SUBTITLE)) {
            assertEquals("haas-ja-v1.5", pick(u, ModelSlot.ASR_JA, asr + "haas-ja-v1.5" + "haas-ja-v1.0-dialogue").spec?.id)
        }
        assertEquals("haas-ja-v1.0-dialogue", pick(UseCase.CONVERSATION, ModelSlot.ASR_JA, asr + "haas-ja-v1.0-dialogue").spec?.id)
        assertEquals("parakeet-tdt-ctc-0.6b-ja", pick(UseCase.LIVE_SUBTITLE, ModelSlot.ASR_JA, asr + "haas-ja-v1.0-dialogue").spec?.id)
        assertEquals("parakeet-tdt-ctc-0.6b-ja", pick(UseCase.VIDEO_SUBTITLE, ModelSlot.ASR_JA, asr + "haas-ja-v1.0-dialogue").spec?.id)
        // 中文模型不會被挑去辨識日文
        assertEquals("sensevoice", pick(UseCase.CONVERSATION, ModelSlot.ASR_JA, setOf("sensevoice", "fire-red-asr2-aed")).spec?.id)
        // 自動判斷中日文：只能用兩種語言都會、而且會自己判斷的
        val both = { s: ModelSpec -> s.languages.size > 1 && s.autoDetect }
        assertEquals("sensevoice", pick(UseCase.CONVERSATION, ModelSlot.ASR_JA, asr, accept = both).spec?.id)
        assertNull(pick(UseCase.CONVERSATION, ModelSlot.ASR_JA, setOf("parakeet-tdt-ctc-0.6b-ja", "cohere-transcribe"), accept = both).spec)
    }

    @Test
    fun ocrUsesPaddleOnceDownloadedOtherwiseBuiltIn() {
        assertEquals(ModelCatalog.OCR_BUILT_IN, pick(UseCase.SCREEN, ModelSlot.OCR, emptySet()).spec?.id)
        assertEquals(ModelCatalog.OCR_MANGA, pick(UseCase.SCREEN, ModelSlot.OCR, emptySet()).better?.id)
        // 1.4.0 下載過官方版的人：繼續用它，同時建議漫畫版
        val old = pick(UseCase.CAMERA, ModelSlot.OCR, setOf("pp-ocrv6-small"))
        assertEquals("pp-ocrv6-small", old.spec?.id)
        assertEquals(ModelCatalog.OCR_MANGA, old.better?.id)
        assertEquals(ModelCatalog.OCR_MANGA, pick(UseCase.CAMERA, ModelSlot.OCR, setOf("pp-ocrv6-small", ModelCatalog.OCR_MANGA)).spec?.id)
        // 相機指定內建的、螢幕用自動
        assertEquals(ModelCatalog.OCR_BUILT_IN, pick(UseCase.CAMERA, ModelSlot.OCR, setOf(ModelCatalog.OCR_MANGA), pinned = ModelCatalog.OCR_BUILT_IN).spec?.id)
        assertEquals(ModelCatalog.OCR_MANGA, pick(UseCase.SCREEN, ModelSlot.OCR, setOf(ModelCatalog.OCR_MANGA), pinned = null).spec?.id)
    }

    @Test
    fun settingsKeepOnePinPerUseCase() {
        var s = Settings()
        assertNull(s.pinned(UseCase.SCREEN, ModelSlot.LLM))
        s = s.withPinned(UseCase.SCREEN, ModelSlot.LLM, "galtransl-v4-4b")
        s = s.withPinned(UseCase.CONVERSATION, ModelSlot.ASR_JA, "parakeet-tdt-ctc-0.6b-ja")
        assertEquals("galtransl-v4-4b", s.pinned(UseCase.SCREEN, ModelSlot.LLM))
        assertNull("別的用法不受影響", s.pinned(UseCase.CAMERA, ModelSlot.LLM))
        assertNull(s.pinned(UseCase.CONVERSATION, ModelSlot.ASR_ZH))
        s = s.withPinned(UseCase.SCREEN, ModelSlot.LLM, null)
        assertNull(s.pinned(UseCase.SCREEN, ModelSlot.LLM))
        assertEquals(1, s.modeModels.size)
    }

    @Test
    fun customModelsAreOnlyUsedWhenPinnedOrNothingElse() {
        val custom = ModelSpec("custom-1", ModelKind.LLM, "我的模型", "", emptyList(), custom = true)
        val withCustom = all + custom
        val installed = { s: ModelSpec -> s.id in setOf("hy-mt3-1.8b", "custom-1") }
        assertEquals("hy-mt3-1.8b", ModePlan.choose(UseCase.CONVERSATION, ModelSlot.LLM, withCustom, installed).spec?.id)
        assertEquals("custom-1", ModePlan.choose(UseCase.CONVERSATION, ModelSlot.LLM, withCustom, installed, "custom-1").spec?.id)
        assertEquals("custom-1", ModePlan.choose(UseCase.CONVERSATION, ModelSlot.LLM, withCustom, { it.id == "custom-1" }).spec?.id)
    }

    @Test
    fun recommendedCombosAreConsistent() {
        for (u in UseCase.entries) for (slot in ModePlan.slots(u)) {
            val id = tw.jptranslator.models.Recommended.model(u, slot)
            assertTrue("$u $slot", id != null && ModelCatalog.builtIn.any { it.id == id })
            // 一鍵下載全部之後，每種用法自動用的就是建議的那個
            assertEquals("$u $slot", id, pick(u, slot, tw.jptranslator.models.Recommended.allIds().toSet()).spec?.id)
            // 停用的模型就算下載了、指定了也不會被用到
            val retired = ModelCatalog.builtIn.filter { it.retired }.map { it.id }.toSet()
            assertTrue(retired.isNotEmpty() && id !in retired)
            for (r in retired) assertTrue(pick(u, slot, retired, pinned = r).spec?.id !in retired)
        }
        // 建議的翻譯模型都在手機的 NPU 上實測過
        for (u in UseCase.entries) {
            val spec = ModelCatalog.llm.first { it.id == tw.jptranslator.models.Recommended.model(u, ModelSlot.LLM) }
            assertTrue(tw.jptranslator.models.ModelFacts.npuTested(spec))
        }
        // GalTransl 4B 在 1.9.0-beta7 用實驗頁確認過
        assertTrue(tw.jptranslator.models.ModelFacts.npuTested(ModelCatalog.llm.first { it.id == "galtransl-v4-4b" }))
        assertFalse(tw.jptranslator.models.ModelFacts.npuTested(ModelCatalog.llm.first { it.id == "gemma-4-e4b" }))
    }

    @Test
    fun diffAgainstRecommendedUsesPhoneNumbersWhenKnown() {
        val hy = ModelCatalog.llm.first { it.id == "hy-mt3-1.8b" }
        val plamo = ModelCatalog.llm.first { it.id == "plamo-3-translate-0.8b" }
        val gal = ModelCatalog.llm.first { it.id == "galtransl-v4-4b" }
        val npu = tw.jptranslator.models.Hardware.NPU
        val cpu = tw.jptranslator.models.Hardware.CPU
        // 兩個都有手機實測：PLaMo 0.8B 在 NPU 0.11 秒、Hy-MT3 0.37 秒
        assertTrue(tw.jptranslator.models.ModelFacts.diff(plamo, npu, hy, npu), "快約 3.4 倍（手機實測）" in tw.jptranslator.models.ModelFacts.diff(plamo, npu, hy, npu))
        // 只有電腦的數字、兩邊都在 CPU：用電腦的比；只會一個方向要寫出來
        val d = tw.jptranslator.models.ModelFacts.diff(gal, cpu, hy, cpu)
        assertTrue(d, "慢約 2." in d && "（電腦實測）" in d && "只會日本語翻中文" in d && "多 " in d)
    }
}

/** 最適合的翻譯模型還沒載入時，這一句用哪個模型（[TranslationService.decideLocal]）。 */
class StandInTest {
    private fun spec(id: String) = ModelCatalog.llm.first { it.id == id }
    private val hy = spec("hy-mt3-1.8b")
    private val gal = spec("galtransl-v4-4b")
    private val gemma = spec("gemma-4-e4b")
    private val plamo = spec("plamo-3-translate-0.8b")

    @Test
    fun borrowsALoadedModelWhileTheBestLoadsInBackground() {
        // 螢幕翻譯要 GalTransl，記憶體裡有 Hy-MT3，兩個放得下：先用 Hy-MT3、背景載入 GalTransl
        val p = TranslationService.decideLocal(gal, ready = listOf(hy), busy = emptyList(), fitsWithBusy = true, waitForBest = false) { true }
        assertEquals(hy, p.spec)
        assertTrue(p.standIn && p.prefetchBest)
    }

    @Test
    fun waitsWhenNothingCanStandInOrTheUseCaseWouldRatherWait() {
        assertEquals(TranslationService.Pick(gal, false), TranslationService.decideLocal(gal, emptyList(), emptyList(), true, false) { true })
        // 放不下兩個：背景載入會把頂替的卸掉，不如直接等
        assertEquals(TranslationService.Pick(gal, false), TranslationService.decideLocal(gal, listOf(hy), emptyList(), true, false) { false })
        // 影片轉字幕（或關掉了背景載入、用 GPU）：等最適合的
        assertEquals(TranslationService.Pick(gemma, false), TranslationService.decideLocal(gemma, listOf(hy), emptyList(), true, true) { true })
    }

    @Test
    fun neverEvictsAModelAnotherFeatureIsUsing() {
        // 12 GB 的手機：影片轉字幕正在用 Gemma 4 E4B（自己就超過預算），使用者在對話頁要用 Hy-MT3：
        // 不要把 Gemma 卸掉（不然兩邊輪流換、每一句都重新載入），借 Gemma 翻
        val conv = TranslationService.decideLocal(hy, ready = listOf(gemma), busy = listOf(gemma), fitsWithBusy = false, waitForBest = false) { false }
        assertEquals(gemma, conv.spec)
        assertTrue(conv.standIn)
        assertFalse(conv.prefetchBest)
        // 反過來：對話正在用 Hy-MT3，影片轉字幕要 Gemma、放不下：影片也先借 Hy-MT3（等前景閒下來才換）
        val video = TranslationService.decideLocal(gemma, ready = listOf(hy), busy = listOf(hy), fitsWithBusy = false, waitForBest = true) { false }
        assertEquals(hy, video.spec)
        assertFalse(video.prefetchBest)
        // 正在用的那個不會這個方向（GalTransl 只會日翻中）：有別的就借別的，沒有只好載入
        assertEquals(plamo, TranslationService.decideLocal(hy, ready = listOf(plamo), busy = listOf(gal), fitsWithBusy = false, waitForBest = false) { false }.spec)
        assertEquals(TranslationService.Pick(hy, false), TranslationService.decideLocal(hy, ready = emptyList(), busy = listOf(gal), fitsWithBusy = false, waitForBest = false) { false })
    }

}
