package tw.jptranslator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.ModelPack
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.models.CatalogState
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.PickChange
import tw.jptranslator.models.PickUpdate
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.common.EngineNotice
import tw.jptranslator.ui.common.EngineRow
import tw.jptranslator.ui.common.NoticeKind
import tw.jptranslator.ui.engine.EngineHomeView
import tw.jptranslator.ui.engine.EngineSheetContent
import tw.jptranslator.ui.engine.EngineSlotUi
import tw.jptranslator.ui.engine.Feature
import tw.jptranslator.ui.engine.PackPlan
import tw.jptranslator.ui.engine.SetupCardView
import tw.jptranslator.ui.engine.SetupState
import tw.jptranslator.ui.engine.downloadsUi
import tw.jptranslator.ui.models.CleanUpDialog
import tw.jptranslator.ui.models.DownloadsContent
import tw.jptranslator.ui.models.ModelDetailScreen
import tw.jptranslator.ui.models.ModelLibraryScreen
import tw.jptranslator.ui.models.ModelsScreen
import tw.jptranslator.ui.models.PackChangeDialog

/** S8 下載內容：整頁、換組合的確認、準備卡、引擎面板、模型庫。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class VisualDownloadsTest(dark: Boolean) : VisualBase(dark) {

    private val catalog get() = g.models.models.value
    private val gb = 1L shl 30

    private fun installed(vararg features: Feature, pack: ModelPack = ModelPack.STANDARD): Map<String, InstallState> =
        Feature.ids(features.toList(), pack).associateWith { InstallState.Installed }

    private val all = Feature.entries.toTypedArray()

    /** 下載內容整頁：狀態直接給（不用真的有檔案）。[scroll]：先捲到最下面（看儲存空間那一組）。 */
    private fun downloads(
        name: String,
        states: Map<String, InstallState>,
        pack: ModelPack = ModelPack.STANDARD,
        pinned: Map<String, String> = emptyMap(),
        free: Long = 48 * gb,
        scroll: Boolean = false,
    ) = shot(name, before = {
        if (scroll) {
            // 整頁是可以捲的：往上滑到底
            rule.onRoot().performTouchInput { swipeUp(startY = bottom * 0.8f, endY = top, durationMillis = 200) }
            rule.mainClock.advanceTimeBy(1500)
        }
    }) {
        DownloadsContent(downloadsUi(pack, catalog, states, free, pinned), pro = g.settings.current.proMode)
    }

    // ── 線上的推薦清單 ───────────────────────────────────────────

    private val newPick = PickUpdate(
        listOf(PickChange(catalog.first { it.id == "hy-mt3-1.8b" }, catalog.first { it.id == "gemma-4-e4b" }, listOf(UseCase.CONVERSATION, UseCase.CAMERA, UseCase.SCREEN))),
        "Gemma 4 E4B 翻得比較準，12 GB 的手機也跑得動。",
    )

    private fun online(name: String, state: CatalogState, update: PickUpdate? = null, free: Long = 48 * gb) = shot(name) {
        DownloadsContent(downloadsUi(ModelPack.STANDARD, catalog, installed(*all), free), pro = g.settings.current.proMode, online = state, update = update)
    }

    @Test
    fun simpleNewPick() = online("S8-downloads-simple-new-pick", CatalogState("2027-01-15", checkedAt = 1), newPick)

    @Test
    fun simpleNewPickNoSpace() = online("S8-downloads-simple-new-pick-full", CatalogState("2027-01-15", checkedAt = 1), newPick, free = gb)

    @Test
    fun simpleOffline() = online("S8-downloads-simple-list-offline", CatalogState("2027-01-15", error = "連不上線上清單"))

    @Test
    fun proNewPick() {
        pro()
        online("S8-downloads-pro-new-pick", CatalogState("2027-01-15", checkedAt = 1, needsApp = 2), newPick)
    }

    // ── 簡易模式 ─────────────────────────────────────────────────

    /** 什麼都還沒下載：每個功能一列「還缺…」，下面一顆「全部下載」。 */
    @Test
    fun simpleMissing() = downloads("S8-downloads-simple-missing", emptyMap())

    @Test
    fun simpleMissingBottom() = downloads("S8-downloads-simple-missing-bottom", emptyMap(), scroll = true)

    @Test
    fun simpleReady() = downloads("S8-downloads-simple-ready", installed(*all))

    /** 有的好了、有的在下載、有的還缺。 */
    @Test
    fun simpleDownloading() {
        val llm = Feature.TRANSLATE.ids(ModelPack.STANDARD)
        downloads(
            "S8-downloads-simple-downloading",
            installed(Feature.VISION) + llm.filter { it !in Feature.VISION.ids(ModelPack.STANDARD) }.associateWith { InstallState.Downloading(380L shl 20, 900L shl 20) },
        )
    }

    @Test
    fun simpleFailed() {
        val first = Feature.TRANSLATE.ids(ModelPack.STANDARD).first()
        downloads("S8-downloads-simple-failed", installed(Feature.VISION) - first + (first to InstallState.Failed("網路中斷了，下載到一半")))
    }

    /** 換過組合：手機裡有目前的組合用不到的東西（儲存空間那一組多一列可以刪）。 */
    @Test
    fun simpleRemovable() = downloads(
        "S8-downloads-simple-removable",
        installed(*all, pack = ModelPack.LIGHT) + installed(Feature.TRANSLATE, pack = ModelPack.MANGA) + installed(*all),
        pack = ModelPack.LIGHT, scroll = true,
    )

    @Test
    fun simpleManga() = downloads("S8-downloads-simple-manga", installed(Feature.TRANSLATE), pack = ModelPack.MANGA)

    // ── 專業模式 ─────────────────────────────────────────────────

    @Test
    fun proMissing() {
        pro()
        downloads("S8-downloads-pro-missing", emptyMap())
    }

    @Test
    fun proReady() {
        pro()
        downloads("S8-downloads-pro-ready", installed(*all), pinned = mapOf(ModePlan.key(UseCase.SCREEN, ModelSlot.LLM) to "galtransl-v4-4b"))
    }

    @Test
    fun proReadyBottom() {
        pro()
        downloads("S8-downloads-pro-ready-bottom", installed(*all) + ("gemma-4-e4b" to InstallState.Installed), scroll = true)
    }

    @Test
    fun proDownloading() {
        pro()
        val ids = Feature.TRANSLATE.ids(ModelPack.STANDARD)
        downloads(
            "S8-downloads-pro-downloading",
            mapOf(ids.first() to InstallState.Downloading(380L shl 20, 900L shl 20)) + ids.drop(1).take(1).associateWith { InstallState.Failed("網路中斷了，下載到一半") },
        )
    }

    /** 真的整頁（從「更多」進來，讀真的狀態）。 */
    @Test
    fun pageReal() {
        standardModels()
        app("S8-downloads-page", "models")
    }

    // ── 換組合的確認視窗 ─────────────────────────────────────────

    private fun packChange(name: String, from: ModelPack, to: ModelPack, have: Map<String, InstallState>, free: Long = 48 * gb, hasPins: Boolean = false) =
        shot(name, screen = true) {
            // 後面是下載內容那一頁
            DownloadsContent(downloadsUi(from, catalog, have, free), pro = g.settings.current.proMode)
            PackChangeDialog(PackPlan.change(from, to, catalog, have.keys, hasPins), pro = g.settings.current.proMode, freeBytes = free, onConfirm = {}, onDismiss = {})
        }

    @Test
    fun packChangeSimple() = packChange("S8-dialog-pack-simple", ModelPack.STANDARD, ModelPack.MANGA, installed(*all))

    @Test
    fun packChangePro() {
        pro()
        packChange("S8-dialog-pack-pro", ModelPack.STANDARD, ModelPack.MANGA, installed(*all), hasPins = true)
    }

    /** 空間不夠：可以先換，之後再下載。 */
    @Test
    fun packChangeNoSpace() = packChange("S8-dialog-pack-nospace", ModelPack.LIGHT, ModelPack.STANDARD, installed(*all, pack = ModelPack.LIGHT), free = 600L shl 20)

    /** 還沒有準備好的功能：不用多下載。 */
    @Test
    fun packChangeNothingReady() = packChange("S8-dialog-pack-empty", ModelPack.STANDARD, ModelPack.LIGHT, emptyMap())

    private fun cleanUp(name: String) = shot(name, screen = true) {
        val have = installed(*all, pack = ModelPack.LIGHT) + installed(*all)
        DownloadsContent(downloadsUi(ModelPack.LIGHT, catalog, have, 48 * gb), pro = g.settings.current.proMode)
        CleanUpDialog(PackPlan.removable(ModelPack.LIGHT, catalog, have.keys), pro = g.settings.current.proMode, onConfirm = {}, onDismiss = {})
    }

    @Test
    fun cleanUpSimple() = cleanUp("S8-dialog-cleanup-simple")

    @Test
    fun cleanUpPro() {
        pro()
        cleanUp("S8-dialog-cleanup-pro")
    }

    // ── 準備卡（各功能頁最上面那一張）────────────────────────────

    @Composable
    private fun Labeled(label: String, content: @Composable () -> Unit) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            content()
        }
    }

    /** 準備卡的每一種樣子疊在一起看（上半）：缺一樣、缺好幾樣、正在下載。 */
    private fun setupCards(name: String, second: Boolean) = shot(name) {
        val pro = g.settings.current.proMode
        val one = PackPlan.parts(listOf(UseCase.CONVERSATION), ModelPack.STANDARD, catalog, listOf(ModelSlot.LLM))
        val many = PackPlan.parts(listOf(UseCase.LIVE_SUBTITLE), ModelPack.STANDARD, catalog) + PackPlan.parts(listOf(UseCase.CAMERA), ModelPack.STANDARD, catalog)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!second) {
                Labeled("缺一樣（可以改用雲端）") { SetupCardView(SetupState.Blocked(one, canUseCloud = true), pro, onChangeModel = {}) }
                Labeled("缺好幾樣（只用本機）") { SetupCardView(SetupState.Blocked(many.distinctBy { it.spec.id }, canUseCloud = false), pro, onChangeModel = {}) }
                Labeled("正在下載") {
                    SetupCardView(
                        SetupState.Downloading(many.distinctBy { it.spec.id }.take(2).mapIndexed { i, p -> SetupState.Downloading.Item(p, (200L + i * 300) shl 20, p.spec.totalBytes) }),
                        pro,
                    )
                }
            } else {
                Labeled("下載失敗") { SetupCardView(SetupState.Failed(one.first(), "網路中斷了，下載到一半"), pro) }
                Labeled("只用雲端，但雲端還沒設定") { SetupCardView(SetupState.CloudNotSet, pro) }
                Labeled("組合要的都下載了，還是不能翻") { SetupCardView(SetupState.NoModel, pro) }
                Labeled("已經能用，建議再下載（一樣）") { SetupCardView(SetupState.Suggest(one), pro) }
                Labeled("已經能用，建議再下載（好幾樣）") { SetupCardView(SetupState.Suggest(many.distinctBy { it.spec.id }), pro) }
            }
        }
    }

    @Test
    fun setupCardsSimple() = setupCards("S8-setup-cards-simple-1", second = false)

    @Test
    fun setupCardsSimpleMore() = setupCards("S8-setup-cards-simple-2", second = true)

    @Test
    fun setupCardsPro() {
        pro()
        setupCards("S8-setup-cards-pro-1", second = false)
    }

    @Test
    fun setupCardsProMore() {
        pro()
        setupCards("S8-setup-cards-pro-2", second = true)
    }

    // ── 引擎面板（專業模式才進得來）──────────────────────────────

    /** 第一層：每個模型一列；翻譯模型本來要用 NPU，退回 CPU 的原因接在下面。 */
    @Test
    fun engineSheetFallback() {
        pro()
        sheet("S8-engine-sheet-fallback") {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                EngineHomeView(
                    title = "螢幕的翻譯引擎",
                    notice = null,
                    now = 0,
                    sourceBody = "雲端：Gemini・gemini-flash",
                    sourceValue = "先用本機",
                    slots = listOf(
                        EngineSlotUi(
                            ModelSlot.LLM,
                            EngineRow("Hy-MT3 1.8B", "CPU", loaded = true, loadMs = 1240, memBytes = 1_260_000_000, fallback = "NPU 載入失敗，這次改用 CPU：QNN context 建立失敗（error 1002）"),
                            "自動",
                        ),
                        EngineSlotUi(ModelSlot.OCR, EngineRow("PP-OCRv6 漫畫版", "CPU", loaded = null, note = "最近一次辨識 212 毫秒"), "指定"),
                    ),
                    others = listOf(EngineRow("PLaMo 3 Translate 0.8B", "CPU", loaded = true, loadMs = 640, memBytes = 620_000_000)),
                )
            }
        }
    }

    /** 第一層：模型載入失敗的提示＋有一項還沒有模型。 */
    @Test
    fun engineSheetError() {
        pro()
        sheet("S8-engine-sheet-error") {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                EngineHomeView(
                    title = "字幕的翻譯引擎",
                    notice = EngineNotice(NoticeKind.ERROR, "翻譯模型載入失敗", "翻譯模型載入失敗，請到「下載內容」確認模型是否完整"),
                    now = 0,
                    sourceBody = "還沒設定雲端服務",
                    sourceValue = "先用本機",
                    slots = listOf(
                        EngineSlotUi(ModelSlot.LLM, EngineRow("PLaMo 3 Translate 0.8B", "CPU", loaded = false), "自動"),
                        EngineSlotUi(ModelSlot.ASR_JA, EngineRow("Haas-ja v1.5", "CPU", loaded = true, loadMs = 1200, memBytes = 480_000_000), "自動"),
                        EngineSlotUi(ModelSlot.ASR_ZH, null, "下載"),
                    ),
                    others = emptyList(),
                )
            }
        }
    }

    /** 真的面板（讀真的狀態）：螢幕翻譯，最適合的模型在背景載入。 */
    @Test
    fun engineSheetReal() {
        fakeModels("hy-mt3-1.8b", "galtransl-v4-4b", "sensevoice", "pp-ocrv6-manga")
        pro()
        setLoaded(nameOf("hy-mt3-1.8b"))
        setField(g.llm, "_status", LlmStatus.Loading(nameOf("galtransl-v4-4b"), nameOf("hy-mt3-1.8b"), System.currentTimeMillis() - 2300, background = true))
        sheet("S8-engine-sheet-screen") { EngineSheetContent(UseCase.SCREEN, onDismiss = {}) }
    }

    /** 第二層：選翻譯模型。 */
    @Test
    fun engineSheetPicker() {
        fakeModels("hy-mt3-1.8b", "plamo-3-translate-2b", "sensevoice", "haas-ja-v1.5")
        pro()
        sheet("S8-engine-sheet-picker") { EngineSheetContent(UseCase.CONVERSATION, onDismiss = {}, initialLevel = ModelSlot.LLM.name) }
    }

    /** 第二層：翻譯來源。 */
    @Test
    fun engineSheetMode() {
        standardModels()
        pro()
        sheet("S8-engine-sheet-mode") { EngineSheetContent(UseCase.CONVERSATION, onDismiss = {}, initialLevel = "MODE") }
    }

    // ── 專業模式：各功能使用的模型、模型庫、模型詳細 ──────────────

    @Test
    fun modelsPerFeature() {
        fakeModels("hy-mt3-1.8b", "galtransl-v4-4b", "plamo-3-translate-0.8b", "sensevoice", "haas-ja-v1.5", "pp-ocrv6-manga")
        pro()
        g.settings.update { it.withPinned(UseCase.SCREEN, ModelSlot.LLM, "galtransl-v4-4b") }
        setLoaded(nameOf("hy-mt3-1.8b"), nameOf("galtransl-v4-4b"))
        try {
            shot("S8-models-per-feature") { ModelsScreen() }
        } finally {
            g.settings.update { it.resetToRecommended() }
        }
    }

    @Test
    fun modelsPerFeatureEmpty() {
        pro()
        shot("S8-models-per-feature-empty") { ModelsScreen() }
    }

    @Test
    fun libraryLlm() {
        fakeModels("hy-mt3-1.8b", "plamo-3-translate-2b", "galtransl-v4-4b", "sensevoice")
        pro()
        shot("S8-library-llm") { ModelLibraryScreen(ModelKind.LLM) }
    }

    @Test
    fun libraryAsr() {
        fakeModels("hy-mt3-1.8b", "sensevoice", "haas-ja-v1.5")
        pro()
        shot("S8-library-asr") { ModelLibraryScreen(ModelKind.ASR) }
    }

    @Test
    fun libraryOcr() {
        fakeModels("hy-mt3-1.8b", "sensevoice", "pp-ocrv6-manga")
        pro()
        shot("S8-library-ocr") { ModelLibraryScreen(ModelKind.OCR) }
    }

    @Test
    fun detailInstalled() {
        fakeModels("hy-mt3-1.8b", "galtransl-v4-4b", "sensevoice")
        pro()
        g.settings.update { it.withPinned(UseCase.SCREEN, ModelSlot.LLM, "galtransl-v4-4b") }
        try {
            shot("S8-model-detail-installed") { ModelDetailScreen("galtransl-v4-4b") }
        } finally {
            g.settings.update { it.resetToRecommended() }
        }
    }

    @Test
    fun detailNotInstalled() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        pro()
        shot("S8-model-detail-download") { ModelDetailScreen("gemma-4-e4b") }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = bothThemes()
    }
}
