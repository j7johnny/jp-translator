package tw.jptranslator

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.ModelPack
import tw.jptranslator.models.DownloadException
import tw.jptranslator.models.DownloadRetry
import tw.jptranslator.models.DownloadTrace
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.downloadFailureKey
import tw.jptranslator.models.downloadFailureMessage
import tw.jptranslator.ui.common.EngineLoads
import tw.jptranslator.ui.common.EngineRow
import tw.jptranslator.ui.common.npuFallbackReason
import tw.jptranslator.ui.engine.Feature
import tw.jptranslator.ui.engine.FeatureStatus
import tw.jptranslator.ui.engine.NeedText
import tw.jptranslator.ui.engine.PackPlan
import tw.jptranslator.ui.engine.SetupState
import tw.jptranslator.ui.engine.downloadsUi
import tw.jptranslator.ui.engine.featureLine
import tw.jptranslator.ui.engine.featureStatus
import tw.jptranslator.ui.engine.packChangeLines
import tw.jptranslator.ui.engine.setupState

/**
 * 下載內容、準備卡、第一次使用共用的計算：每個功能在每種組合裡要什麼、還缺什麼怎麼說、
 * 換組合要多下載多少；還有下載失敗的原因、引擎面板每一列的文字。
 */
class DownloadsPageTest {

    private val all = ModelCatalog.builtIn

    private fun spec(id: String): ModelSpec = all.first { it.id == id }
    private fun size(vararg ids: String): Long = ids.sumOf { spec(it).totalBytes }
    private fun fmt(bytes: Long): String = ModelManager.formatBytes(bytes)
    private fun installed(vararg ids: String): Map<String, InstallState> = ids.associateWith { InstallState.Installed }

    private val hy = Recommended.HY_MT3
    private val plamo = Recommended.PLAMO_08
    private val gal = Recommended.GALTRANSL
    private val haas = Recommended.HAAS
    private val sense = Recommended.SENSE_VOICE
    private val whisper = Recommended.WHISPER
    private val ocr = ModelCatalog.OCR_MANGA

    // ── 每個功能在每種組合裡要什麼 ───────────────────────────

    @Test
    fun featuresFollowThe20Split() {
        assertEquals(listOf("翻譯", "相機與螢幕", "即時字幕", "影片轉字幕"), Feature.entries.map { it.label })
        // 每個用法都要歸在某一個功能底下，不然它要的模型永遠不會被列出來
        assertEquals(UseCase.entries.toSet(), Feature.entries.flatMap { it.useCases }.toSet())
    }

    @Test
    fun standardPackModelsPerFeature() {
        val p = ModelPack.STANDARD
        assertEquals(setOf(hy, haas, sense), Feature.TRANSLATE.ids(p).toSet())
        assertEquals(setOf(hy, ocr), Feature.VISION.ids(p).toSet())
        assertEquals(setOf(plamo, haas, sense), Feature.LIVE.ids(p).toSet())
        assertEquals(setOf(hy, haas, whisper), Feature.VIDEO.ids(p).toSet())
    }

    @Test
    fun lightPackSharesOneTranslatorAndOneSpeechModel() {
        val p = ModelPack.LIGHT
        assertEquals(setOf(plamo, sense, ocr), Feature.ids(Feature.entries, p).toSet())
        assertEquals(size(plamo, sense, ocr), PackPlan.bytes(Feature.entries, p, all))
    }

    @Test
    fun mangaPackAddsTheOtherDirectionForOneWayModel() {
        val p = ModelPack.MANGA
        // GalTransl 只會日翻中：相機、螢幕切成中翻日時要用的 Hy-MT3 也算進去
        assertEquals(setOf(gal, hy, ocr), Feature.VISION.ids(p).toSet())
        val parts = PackPlan.parts(Feature.VISION, p, all)
        assertEquals(listOf("翻譯模型（日文 → 中文）", "翻譯模型（中文 → 日文）", "文字辨識模型"), parts.map { it.label })
        assertEquals(listOf(gal, hy, ocr), parts.map { it.spec.id })
    }

    @Test
    fun partsLabelSpeechModelsByLanguageOnlyWhenThereAreTwo() {
        val std = PackPlan.parts(Feature.LIVE, ModelPack.STANDARD, all)
        assertEquals(listOf("翻譯模型", "語音辨識模型（日文）", "語音辨識模型（中文）"), std.map { it.label })
        assertEquals(listOf(plamo, haas, sense), std.map { it.spec.id })
        // 輕量：日文、中文是同一個模型，不用分
        val light = PackPlan.parts(Feature.LIVE, ModelPack.LIGHT, all)
        assertEquals(listOf("翻譯模型", "語音辨識模型"), light.map { it.label })
    }

    @Test
    fun partsCanBeLimitedToTheSlotsAPageUses() {
        // 只打字的地方只看翻譯模型
        val parts = PackPlan.parts(listOf(UseCase.CONVERSATION), ModelPack.STANDARD, all, listOf(ModelSlot.LLM))
        assertEquals(listOf(hy), parts.map { it.spec.id })
    }

    // ── 大小 ─────────────────────────────────────────────────

    @Test
    fun extraBytesFollowWhatIsAlreadyTicked() {
        val p = ModelPack.STANDARD
        fun total(fs: Collection<Feature>) = PackPlan.bytes(fs, p, all)
        // 什麼都沒勾：多勾一項就是那一項自己的大小
        Feature.entries.forEach { assertEquals(total(listOf(it)), PackPlan.extraBytes(it, emptySet(), p, all)) }
        // 已經勾的再算一次是 0
        assertEquals(0L, PackPlan.extraBytes(Feature.TRANSLATE, setOf(Feature.TRANSLATE), p, all))
        // 一項一項勾上去，每次的差額加起來剛好是合計（共用的不會算兩次）
        var picked = emptySet<Feature>()
        var sum = 0L
        for (f in Feature.entries) {
            val extra = PackPlan.extraBytes(f, picked, p, all)
            // 和別的功能共用的部分已經算過了：差額不會比它自己單獨的大小多
            assertTrue(extra <= total(listOf(f)))
            sum += extra
            picked = picked + f
        }
        assertEquals(total(Feature.entries), sum)
        // 各項自己的大小直接相加會比合計多（這就是不能直接相加的原因）
        assertTrue(Feature.entries.sumOf { total(listOf(it)) } > total(Feature.entries))
        // 已經下載好的不算
        assertEquals(0L, PackPlan.extraBytes(Feature.TRANSLATE, emptySet(), p, all, Feature.TRANSLATE.ids(p).toSet()))
    }

    @Test
    fun downloadRetriesWhatWaitingCanFix() {
        // 斷線、逾時：等一下再試有用
        assertTrue(DownloadRetry.retryable(SocketTimeoutException("timeout")))
        assertTrue(DownloadRetry.retryable(UnknownHostException("huggingface.co")))
        assertTrue(DownloadRetry.retryable(java.io.IOException("unexpected end of stream")))
        // 手機空間滿了：再試也沒用
        assertFalse(DownloadRetry.retryable(java.io.IOException("write failed: ENOSPC (No space left on device)")))
        assertFalse(DownloadRetry.retryable(java.io.IOException("wrapped", java.io.IOException("No space left on device"))))
        // 我們自己判斷的失敗：照它自己說的
        assertFalse(DownloadRetry.retryable(DownloadException("存不進手機")))
        assertTrue(DownloadRetry.retryable(DownloadException("檔案不完整", retry = true)))
        assertFalse(DownloadRetry.retryable(IllegalStateException("bug")))
        // 伺服器忙、限流可以等；找不到檔案、沒有權限不用等
        assertEquals(listOf(true, true, true, true, false, false, false), listOf(408, 429, 500, 503, 401, 403, 404).map(DownloadRetry::httpRetryable))
        // 越等越久，最長一分鐘；次數有上限
        val waits = (0 until DownloadRetry.MAX_STALLED).map(DownloadRetry::waitMs)
        assertEquals(waits.sorted(), waits)
        assertEquals(2_000L, waits.first())
        assertEquals(60_000L, waits.last())
        assertEquals(60_000L, DownloadRetry.waitMs(99))
    }

    @Test
    fun aDroppedConnectionIsShownAsWaitingNotStuck() {
        val parts = PackPlan.parts(Feature.TRANSLATE.useCases, ModelPack.LIGHT, all)
        val id = parts.first().spec.id
        val waiting = featureStatus(parts, mapOf(id to InstallState.Downloading(50, 100, waiting = true)))
        assertTrue(waiting is FeatureStatus.Downloading && waiting.waiting)
        assertEquals("連線中斷，會自動接著下載・50%", featureLine(Feature.TRANSLATE, waiting))
        val going = featureStatus(parts, mapOf(id to InstallState.Downloading(50, 100)))
        assertTrue(going is FeatureStatus.Downloading && !going.waiting)
    }

    @Test
    fun packTotalsCountSharedModelsOnce() {
        assertEquals(size(hy, plamo, haas, sense, whisper, ocr), PackPlan.bytes(Feature.entries, ModelPack.STANDARD, all))
        assertEquals(size(hy, plamo, gal, haas, sense, ocr), PackPlan.bytes(Feature.entries, ModelPack.MANGA, all))
        // 規格 S8 的合計（十進位）：輕量 0.8、標準 3.9、漫畫・動漫 5.7 GB
        fun gb(pack: ModelPack) = Math.round(PackPlan.bytes(Feature.entries, pack, all) / 1e8) / 10.0
        assertEquals(listOf(0.8, 3.9, 5.7), ModelPack.entries.map(::gb))
    }

    @Test
    fun sizeFollowsSelectedFeaturesAndPack() {
        val two = listOf(Feature.TRANSLATE, Feature.VISION)
        assertEquals(size(hy, haas, sense, ocr), PackPlan.bytes(two, ModelPack.STANDARD, all))
        assertEquals(size(plamo, sense, ocr), PackPlan.bytes(two, ModelPack.LIGHT, all))
        assertEquals(size(hy, haas, sense, gal, ocr), PackPlan.bytes(two, ModelPack.MANGA, all))
        assertEquals(0L, PackPlan.bytes(emptyList(), ModelPack.STANDARD, all))
        // 已經下載的不算
        assertEquals(size(haas, sense, ocr), PackPlan.bytes(two, ModelPack.STANDARD, all, setOf(hy)))
    }

    @Test
    fun fitsLeavesAMargin() {
        assertTrue(PackPlan.fits(0, 0))
        assertTrue(PackPlan.fits(1000, 1000 + PackPlan.SPACE_MARGIN))
        assertFalse(PackPlan.fits(1000, 999 + PackPlan.SPACE_MARGIN))
    }

    // ── 「還缺什麼」怎麼說 ───────────────────────────────────

    @Test
    fun simpleTextNamesKindsAndSizesButNoModels() {
        val one = PackPlan.needs(listOf(spec(hy)))
        assertEquals("還缺翻譯模型（${fmt(size(hy))}）", NeedText.missing(one))
        assertEquals("下載後不用網路也能翻", NeedText.after(one))
        assertEquals("還缺翻譯模型・${fmt(size(hy))}", NeedText.short(one))

        // 缺好幾種：都列出來，順序固定（翻譯 → 語音辨識 → 文字辨識），同一種的大小加在一起
        val many = PackPlan.needs(listOf(spec(ocr), spec(haas), spec(hy), spec(sense)))
        assertEquals(
            "還缺翻譯模型（${fmt(size(hy))}）、語音辨識模型（${fmt(size(haas, sense))}）、文字辨識模型（${fmt(size(ocr))}）",
            NeedText.missing(many),
        )
        assertEquals("還缺翻譯模型、語音辨識模型、文字辨識模型・${fmt(size(hy, haas, sense, ocr))}", NeedText.short(many))
        assertEquals("建議的翻譯模型、語音辨識模型、文字辨識模型還沒下載（${fmt(size(hy, haas, sense, ocr))}）", NeedText.suggest(many))
        for (text in listOf(NeedText.missing(many), NeedText.short(many), NeedText.suggest(many))) {
            all.forEach { assertFalse("簡易模式不出現模型名稱：$text", it.shortName in text) }
        }

        assertEquals("下載後不用網路也能聽", NeedText.after(PackPlan.needs(listOf(spec(haas)))))
        assertEquals("下載後直排、手寫的字也讀得準", NeedText.after(PackPlan.needs(listOf(spec(ocr)))))
    }

    @Test
    fun proTextNamesTheModelWithItsFacts() {
        val part = PackPlan.parts(Feature.VISION, ModelPack.STANDARD, all).first()
        assertEquals("還缺翻譯模型：Hy-MT3 1.8B", NeedText.title(part))
        assertEquals("中國 騰訊混元・${fmt(size(hy))}・一句約 0.54 秒", NeedText.facts(spec(hy)))
        assertEquals("速度、品質、大小最均衡；會參考前幾句", NeedText.traits(spec(hy)))
        assertEquals("中國 騰訊混元・${fmt(size(hy))}・一句約 0.54 秒。速度、品質、大小最均衡；會參考前幾句。", NeedText.paragraph(spec(hy)))
        assertEquals("10 秒語音約 0.47 秒", NeedText.speed(spec(haas)))
        // 只在 NPU 上量過的要註明
        assertEquals("一句約 0.8 秒（NPU）", NeedText.speed(spec(gal)))
    }

    @Test
    fun limitsComeFromTheCatalog() {
        assertTrue("只會日文翻中文" in NeedText.limits(spec(gal)))
        assertTrue("授權只限非商業用途" in NeedText.limits(spec(gal)))
        assertTrue("只辨識日文" in NeedText.limits(spec(haas)))
        assertEquals(emptyList<String>(), NeedText.limits(spec(hy)))
        // 特點裡已經講過「只會日翻中」，後面不再重複一次
        val traits = NeedText.traits(spec(gal))
        assertTrue(traits, traits.startsWith("漫畫、遊戲口語最自然；只會日翻中"))
        assertFalse(traits, "只會日文翻中文" in traits)
        assertTrue(traits, traits.endsWith("授權只限非商業用途"))
    }

    @Test
    fun suggestNamedCountsModels() {
        val parts = PackPlan.parts(Feature.VISION, ModelPack.STANDARD, all)
        assertEquals("建議再下載 Hy-MT3 1.8B（${fmt(size(hy))}）", NeedText.suggestNamed(parts.take(1)))
        assertEquals("建議再下載 Hy-MT3 1.8B 等 2 個模型（${fmt(size(hy, ocr))}）", NeedText.suggestNamed(parts))
    }

    // ── 下載內容：每個功能的狀態 ─────────────────────────────

    @Test
    fun featureStatusGoesFromMissingToReady() {
        val parts = PackPlan.parts(Feature.VISION, ModelPack.STANDARD, all)
        val missing = featureStatus(parts, emptyMap())
        assertEquals(listOf(ModelKind.LLM, ModelKind.OCR), (missing as FeatureStatus.Missing).needs.map { it.kind })
        assertEquals("還缺翻譯模型、文字辨識模型・${fmt(size(hy, ocr))}", featureLine(Feature.VISION, missing))

        val half = featureStatus(parts, installed(hy))
        assertEquals("還缺文字辨識模型・${fmt(size(ocr))}", featureLine(Feature.VISION, half))

        val downloading = featureStatus(parts, installed(hy) + (ocr to InstallState.Downloading(50, 200)))
        assertEquals(FeatureStatus.Downloading(listOf(ModelKind.OCR), 50, 200), downloading)
        assertEquals("正在下載文字辨識模型・25%", featureLine(Feature.VISION, downloading))

        val failed = featureStatus(parts, installed(hy) + (ocr to InstallState.Failed("連不上")))
        assertEquals("連不上", (failed as FeatureStatus.Failed).message)
        assertEquals("文字辨識模型下載失敗", featureLine(Feature.VISION, failed))

        assertEquals(FeatureStatus.Ready, featureStatus(parts, installed(hy, ocr)))
        assertEquals("已就緒", featureLine(Feature.VISION, FeatureStatus.Ready))
    }

    @Test
    fun translateFeatureSaysTypingWorksWhenOnlySpeechIsMissing() {
        val parts = PackPlan.parts(Feature.TRANSLATE, ModelPack.STANDARD, all)
        val status = featureStatus(parts, installed(hy))
        assertEquals("打字可以用；用說的還缺語音辨識模型・${fmt(size(haas, sense))}", featureLine(Feature.TRANSLATE, status))
    }

    @Test
    fun downloadsUiSummarisesThePage() {
        val states = installed(hy, ocr, gal)
        val ui = downloadsUi(ModelPack.STANDARD, all, states, freeBytes = 5_000, pinned = emptyMap())
        assertEquals(Feature.entries.toList(), ui.features.map { it.feature })
        assertEquals(FeatureStatus.Ready, ui.features.first { it.feature == Feature.VISION }.status)
        assertEquals(3, ui.waiting)
        assertFalse(ui.downloading)
        assertEquals(size(plamo, haas, sense, whisper), ui.missingBytes)
        assertEquals(size(hy, ocr, gal), ui.usedBytes)
        assertEquals(5_000L, ui.freeBytes)
        // GalTransl 下載了，但標準組合用不到
        assertEquals(listOf(gal), ui.removable.map { it.id })
        assertEquals(2, ui.library[ModelKind.LLM])
        assertEquals(PackPlan.bytes(Feature.entries, ModelPack.LIGHT, all), ui.packBytes[ModelPack.LIGHT])
    }

    /** 換了組合、新的還沒下載：現在頂替的那幾個還在用，不能說可以刪。 */
    @Test
    fun modelsStillStandingInAreNotRemovable() {
        assertEquals(emptyList<String>(), PackPlan.removable(ModelPack.LIGHT, all, setOf(hy, sense, ocr)).map { it.id })
        assertEquals(listOf(hy), PackPlan.removable(ModelPack.LIGHT, all, setOf(hy, plamo, sense, ocr)).map { it.id })
        // 只有 Whisper 會自己判斷兩種語言：SenseVoice 下載好之前還要用它
        assertFalse(whisper in PackPlan.removable(ModelPack.MANGA, all, setOf(hy, gal, haas, whisper, ocr)).map { it.id })
        assertTrue(whisper in PackPlan.removable(ModelPack.MANGA, all, setOf(hy, gal, haas, whisper, sense, ocr)).map { it.id })
    }

    @Test
    fun downloadsUiKeepsPinnedModelsAndSaysSo() {
        val pinned = mapOf(ModePlan.key(UseCase.CAMERA, ModelSlot.LLM) to gal)
        val ui = downloadsUi(ModelPack.STANDARD, all, installed(hy, ocr, gal), 0, pinned)
        // 指定給功能用的不算「用不到」
        assertEquals(emptyList<String>(), ui.removable.map { it.id })
        assertEquals(listOf("相機的翻譯模型已指定 ${spec(gal).shortName}"), ui.features.first { it.feature == Feature.VISION }.pins)
    }

    // ── 換組合 ───────────────────────────────────────────────

    @Test
    fun packChangeDownloadsOnlyWhatReadyFeaturesNeed() {
        // 標準組合，翻譯、相機與螢幕已經準備好；字幕還沒下載
        val have = setOf(hy, haas, sense, ocr)
        val toManga = PackPlan.change(ModelPack.STANDARD, ModelPack.MANGA, all, have, hasPins = false)
        assertEquals(listOf(Feature.TRANSLATE, Feature.VISION), toManga.kept)
        assertEquals(listOf(gal), toManga.download.map { it.id })
        assertEquals(size(gal), toManga.downloadBytes)
        assertEquals(emptyList<String>(), toManga.removable.map { it.id })
        assertFalse(toManga.resetsPins)

        val toLight = PackPlan.change(ModelPack.STANDARD, ModelPack.LIGHT, all, have, hasPins = true)
        assertEquals(listOf(plamo), toLight.download.map { it.id })
        assertEquals(setOf(hy, haas), toLight.removable.map { it.id }.toSet())
        assertEquals(size(hy, haas), toLight.removableBytes)
        assertTrue(toLight.resetsPins)
    }

    @Test
    fun packChangeWithNothingReadyDownloadsNothing() {
        val change = PackPlan.change(ModelPack.STANDARD, ModelPack.MANGA, all, emptySet(), hasPins = false)
        assertEquals(emptyList<Feature>(), change.kept)
        assertEquals(0L, change.downloadBytes)
        assertEquals(listOf("現在還沒有準備好的功能。換了之後，各功能要下載的內容會跟著改變。"), packChangeLines(change, pro = false))
    }

    @Test
    fun packChangeLinesHideModelNamesInSimpleMode() {
        val change = PackPlan.change(ModelPack.STANDARD, ModelPack.LIGHT, all, setOf(hy, haas, sense, ocr), hasPins = true)
        val simple = packChangeLines(change, pro = false)
        assertEquals(3, simple.size)
        assertTrue(simple[0], simple[0].startsWith("要多下載 ${fmt(size(plamo))}（翻譯模型）。"))
        assertTrue(simple[1], simple[1].startsWith("換了之後有 ${fmt(size(hy, haas))} 用不到（翻譯模型、語音辨識模型）。不會自動刪"))
        assertEquals("專業模式裡個別指定過的模型和運算位置會改回自動。", simple[2])
        simple.forEach { line -> all.forEach { assertFalse(line, it.shortName in line) } }

        val pro = packChangeLines(change, pro = true)
        assertTrue(pro[0], spec(plamo).shortName in pro[0])
        assertTrue(pro[1], spec(hy).shortName in pro[1] && spec(haas).shortName in pro[1])

        // 已經都有了：不用多下載
        val nothing = PackPlan.change(ModelPack.MANGA, ModelPack.STANDARD, all, setOf(hy, gal, ocr), hasPins = false)
        assertEquals("不用多下載：已經準備好的功能要用的，手機裡都有了。", packChangeLines(nothing, pro = false).first())
    }

    // ── 準備卡 ───────────────────────────────────────────────

    private fun card(
        states: Map<String, InstallState>,
        mode: EngineMode = EngineMode.LOCAL_FIRST,
        cloud: Boolean = false,
        hasLocal: Boolean = false,
        hintOff: Boolean = false,
        feature: Feature = Feature.VISION,
    ) = setupState(PackPlan.parts(feature, ModelPack.STANDARD, all), states, mode, cloud, hasLocal, hintOff)

    @Test
    fun setupCardBlocksUntilThereIsSomethingToTranslateWith() {
        val one = card(installed(ocr))
        assertEquals(listOf(hy), (one as SetupState.Blocked).parts.map { it.spec.id })
        assertTrue(one.canUseCloud)

        val many = card(emptyMap(), mode = EngineMode.LOCAL_ONLY)
        assertEquals(listOf(hy, ocr), (many as SetupState.Blocked).parts.map { it.spec.id })
        assertFalse(many.canUseCloud)

        // 這個組合要的都有了，卻還是沒有能用的翻譯模型
        assertEquals(SetupState.NoModel, card(installed(hy, ocr)))
        assertEquals(SetupState.CloudNotSet, card(emptyMap(), mode = EngineMode.CLOUD_ONLY))
    }

    @Test
    fun setupCardShowsProgressAndFailureFirst() {
        val downloading = card(mapOf(hy to InstallState.Downloading(10, 100)))
        assertEquals(listOf(hy), (downloading as SetupState.Downloading).items.map { it.part.spec.id })
        assertEquals(10L, downloading.items.single().downloaded)

        val failed = card(mapOf(hy to InstallState.Failed("伺服器太久沒有回應。請確認網路後再試一次")))
        assertEquals(hy, (failed as SetupState.Failed).part.spec.id)
        assertEquals("伺服器太久沒有回應。請確認網路後再試一次", failed.message)

        // 一個在下載、一個失敗：先顯示進度
        val both = card(mapOf(hy to InstallState.Downloading(1, 2), ocr to InstallState.Failed("x")))
        assertTrue(both is SetupState.Downloading)
    }

    @Test
    fun setupCardOnlySuggestsWhenAlreadyUsable() {
        val suggest = card(installed(hy), hasLocal = true)
        assertEquals(listOf(ocr), (suggest as SetupState.Suggest).parts.map { it.spec.id })
        // 關掉提醒、或都下載了：什麼都不顯示
        assertNull(card(installed(hy), hasLocal = true, hintOff = true))
        assertNull(card(installed(hy, ocr), hasLocal = true))
        // 有雲端可以用：缺本機模型也只是建議
        assertTrue(card(emptyMap(), cloud = true) is SetupState.Suggest)
        // 只用雲端而且設定好了：本機模型還是建議下載（沒網路時用）
        assertTrue(card(emptyMap(), mode = EngineMode.CLOUD_ONLY, cloud = true) is SetupState.Suggest)
    }

    // ── 下載失敗的原因 ───────────────────────────────────────

    @Test
    fun failureMessagesSayWhatToDo() {
        assertEquals("連不上下載的伺服器。請確認網路後再試一次", downloadFailureMessage(UnknownHostException("huggingface.co")))
        assertEquals("伺服器太久沒有回應。請確認網路後再試一次", downloadFailureMessage(SocketTimeoutException("timeout")))
        assertEquals("伺服器沒有給檔案（HTTP 503）。過一下再試一次", downloadFailureMessage(DownloadException("伺服器沒有給檔案（HTTP 503）。過一下再試一次")))
        assertEquals("下載到一半斷線了，自動重試了幾次還是連不上。再試一次會從斷掉的地方接著下載", downloadFailureMessage(java.io.IOException("unexpected end of stream")))
        assertEquals("下載失敗，請再試一次", downloadFailureMessage(IllegalStateException("boom")))
    }

    @Test
    fun failureKeyCarriesTheModelNameSoTheLogCanBeFound() {
        val key = downloadFailureKey(spec(hy), "連不上下載的伺服器。請確認網路後再試一次")
        assertEquals("Hy-MT3 1.8B：連不上下載的伺服器。請確認網路後再試一次", key)
    }

    @Test
    fun traceDescribesWhereTheDownloadBroke() {
        val s = spec(hy)
        val f = s.files.first()
        val trace = DownloadTrace(s.shortName, s.id, s.files.size)
        trace.begin(0, f, have = 0)
        trace.responded(200, "OK", partial = false)
        trace.progress(f.size / 2)
        val text = trace.describe()
        assertTrue(text, "模型：Hy-MT3 1.8B（$hy）" in text)
        assertTrue(text, "（第 1／${s.files.size} 個）" in text)
        assertTrue(text, "伺服器回應：HTTP 200" in text)
        assertTrue(text, "（50%）" in text)
        assertTrue(text, f.url in text)
    }

    // ── 引擎面板 ─────────────────────────────────────────────

    @Test
    fun engineRowDescribesLoadTimeAndMemory() {
        val row = EngineRow("Hy-MT3 1.8B", "CPU", loaded = true, loadMs = 1234, memBytes = size(hy))
        assertEquals("Hy-MT3 1.8B・CPU", row.headline)
        assertEquals("載入 1.2 秒・佔 ${fmt(size(hy))}", row.detail(::fmt))
        assertEquals("還沒載入", EngineRow("Hy-MT3 1.8B", "CPU", loaded = false, memBytes = size(hy)).detail(::fmt))
        assertEquals("已載入・佔 ${fmt(size(hy))}", EngineRow("Hy-MT3 1.8B", "CPU", loaded = true, memBytes = size(hy)).detail(::fmt))
        // 系統提供的引擎看不出載入了沒：只寫備註
        assertEquals("不用載入", EngineRow("手機內建", "手機內建", loaded = null, note = "不用載入").detail(::fmt))
    }

    @Test
    fun npuFallbackReasonIsSpelledOut() {
        assertNull(npuFallbackReason(hung = false, error = null, crashedLastTime = false))
        assertEquals("NPU 載入失敗：記憶體不足，重新開啟 App 前都用 CPU", npuFallbackReason(false, "記憶體不足", false))
        assertTrue(npuFallbackReason(true, "x", false)!!.startsWith("NPU 這次沒有回應"))
        assertEquals("上次用 NPU 時 App 被關閉，這次先用 CPU", npuFallbackReason(false, null, true))
    }

    @Test
    fun engineLoadsRememberHowLongLoadingTook() {
        EngineLoads.resetForTest()
        assertNull(EngineLoads.llmMs("Hy-MT3 1.8B（翻譯專用）"))
        EngineLoads.noteLlm("Hy-MT3 1.8B（翻譯專用）", 900)
        // 用完整名稱或短名稱都查得到
        assertEquals(900L, EngineLoads.llmMs("Hy-MT3 1.8B"))
        EngineLoads.noteAsr("Haas-ja v1.5", 300)
        assertEquals(300L, EngineLoads.asrMs("Haas-ja v1.5"))
        EngineLoads.asrReleased()
        assertNull(EngineLoads.asrMs("Haas-ja v1.5"))
        EngineLoads.resetForTest()
    }
}
