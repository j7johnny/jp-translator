package tw.jptranslator

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ModelPack
import tw.jptranslator.core.Phrases
import tw.jptranslator.engine.translate.Origin
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.ui.components.FailureCard
import tw.jptranslator.ui.engine.Feature
import tw.jptranslator.ui.engine.PackPlan
import tw.jptranslator.ui.onboarding.NetworkKind
import tw.jptranslator.ui.onboarding.OnboardingFeatures
import tw.jptranslator.ui.onboarding.OnboardingPack
import tw.jptranslator.ui.onboarding.WhatsNewContent
import tw.jptranslator.ui.translate.Draft
import tw.jptranslator.ui.translate.DraftPhase
import tw.jptranslator.ui.translate.Listening
import tw.jptranslator.ui.translate.MicPermissionContent
import tw.jptranslator.ui.translate.PhrasesContent
import tw.jptranslator.ui.translate.PhrasesScreen
import tw.jptranslator.ui.translate.SpeechInfo
import tw.jptranslator.ui.translate.SpeechIntroContent
import tw.jptranslator.ui.translate.SpeechModelContent
import tw.jptranslator.ui.translate.TranslateCard
import tw.jptranslator.ui.translate.TranslateContent
import tw.jptranslator.ui.translate.TranslateUi
import tw.jptranslator.ui.translate.TranslateViewModel

/** S1 第一次使用、S2 翻譯頁，和共用的錯誤卡片。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class VisualTranslateTest(dark: Boolean) : VisualBase(dark) {

    // ── S1 第一次使用 ────────────────────────────────────────────

    @Test
    fun onboardingWelcome() = app("S1-onboarding-welcome", "translate", onboarded = false)

    @Test
    fun onboardingFeatures() = app("S1-onboarding-features", "translate", onboarded = false, before = {
        rule.onNodeWithText("開始設定").performClick()
        rule.mainClock.advanceTimeBy(600)
    })

    /** 已經勾了 [selected]，每個功能在 [pack] 裡再勾要多下載多少（什麼都還沒下載）。 */
    private fun extraBytes(selected: Set<Feature>, pack: ModelPack) =
        Feature.entries.associateWith { PackPlan.extraBytes(it, selected, pack, g.models.models.value) }

    private fun packBytes(selected: Set<Feature>) = ModelPack.entries.associateWith { PackPlan.bytes(selected, it, g.models.models.value) }

    /** 四個功能全選：合計最大的樣子（按鈕要還在第一個畫面裡）。 */
    @Test
    fun onboardingFeaturesAll() = shot("S1-onboarding-features-all") {
        val all = Feature.entries.toSet()
        OnboardingFeatures(all, emptySet(), extraBytes(all, ModelPack.STANDARD), PackPlan.bytes(all, ModelPack.STANDARD, g.models.models.value), ModelPack.STANDARD)
    }

    /** 只勾翻譯：沒勾的幾項寫的是再勾它要多下載多少（和翻譯共用的不重複算）。 */
    @Test
    fun onboardingFeaturesOne() = shot("S1-onboarding-features-one") {
        val one = setOf(Feature.TRANSLATE)
        OnboardingFeatures(one, emptySet(), extraBytes(one, ModelPack.STANDARD), PackPlan.bytes(one, ModelPack.STANDARD, g.models.models.value), ModelPack.STANDARD)
    }

    private val basic = setOf(Feature.TRANSLATE, Feature.VISION)

    @Test
    fun onboardingPack() = shot("S1-onboarding-pack") {
        OnboardingPack(ModelPack.STANDARD, packBytes(basic), freeBytes = 64L shl 30)
    }

    @Test
    fun onboardingPackManga() = shot("S1-onboarding-pack-manga") {
        OnboardingPack(ModelPack.MANGA, packBytes(Feature.entries.toSet()), freeBytes = 64L shl 30)
    }

    /** 空間不夠：說差多少，建議換輕量。 */
    @Test
    fun onboardingPackNoSpace() = shot("S1-onboarding-pack-nospace") {
        OnboardingPack(ModelPack.STANDARD, packBytes(Feature.entries.toSet()), freeBytes = 1200L shl 20)
    }

    /** 用行動網路：提醒會用到流量。 */
    @Test
    fun onboardingPackCellular() = shot("S1-onboarding-pack-cellular") {
        OnboardingPack(ModelPack.STANDARD, packBytes(basic), freeBytes = 64L shl 30, network = NetworkKind.CELLULAR)
    }

    @Test
    fun onboardingPackOffline() = shot("S1-onboarding-pack-offline") {
        OnboardingPack(ModelPack.LIGHT, packBytes(basic), freeBytes = 64L shl 30, network = NetworkKind.NONE)
    }

    /** 從 1.x 升級上來：看一次「2.0 改了什麼」（測試環境判斷不出 NPU，所以是沒有「去檢測」的樣子）。 */
    @Test
    fun whatsNew() {
        standardModels()
        app("S1-whatsnew", "translate", whatsNew = true, screen = true)
    }

    /** 手機可能支援 NPU：多一顆「去檢測」。 */
    @Test
    fun whatsNewWithNpu() = shot("S1-whatsnew-npu", screen = true) { WhatsNewContent(canCheckNpu = true) }

    // ── S2 翻譯 ──────────────────────────────────────────────────

    private val vm get() = ViewModelProvider(rule.activity)[TranslateViewModel::class.java]

    private fun info(ms: Long, origin: Origin = Origin.NEW) = TranslationInfo("Hy-MT3 1.8B", "CPU", ms = ms, origin = origin)

    /** 中日文混著的幾張卡片；[debug] 時每張帶著除錯資訊（專業模式才會畫出來）。 */
    private fun cards(debug: Boolean = true) = listOf(
        TranslateCard(1, Lang.ZH, "請問這附近有便利商店嗎？", "この近くにコンビニはありますか？", pending = false, info = info(580).takeIf { debug }),
        TranslateCard(
            2, Lang.JA, "はい、この道をまっすぐ行って、二つ目の信号を右に曲がるとあります。", "有的，沿著這條路直走，在第二個紅綠燈右轉就到了。", pending = false,
            info = info(910).takeIf { debug }, speech = SpeechInfo("Haas-ja v1.5", "CPU", 310, 4200).takeIf { debug },
        ),
        TranslateCard(3, Lang.ZH, "謝謝！走路大概要多久？", "ありがとうございます！歩いてどのくらいかかりますか？", pending = false, info = info(640).takeIf { debug }),
        TranslateCard(4, Lang.JA, "5分くらいです。", "大約 5 分鐘。", pending = false, info = info(220, Origin.SESSION).takeIf { debug }),
    )

    @Test
    fun translateEmpty() {
        standardModels()
        app("S2-translate-empty", "translate")
    }

    /** 還沒下載翻譯模型：準備卡。 */
    @Test
    fun translateNoModel() = app("S2-translate-nomodel", "translate")

    @Test
    fun translateCards() {
        standardModels()
        setField(vm, "_cards", cards())
        setField<Draft?>(vm, "_draft", Draft("可以用信用卡嗎", Lang.ZH, DraftPhase.DONE, "クレジットカードは使えますか"))
        app("S2-translate-cards", "translate")
    }

    /** 卡片正在翻、草稿還在等。 */
    @Test
    fun translatePending() {
        standardModels()
        setField(vm, "_cards", cards().take(2) + TranslateCard(3, Lang.ZH, "謝謝！走路大概要多久？", "ありがとうございます！歩いて", pending = true))
        setField<Draft?>(vm, "_draft", Draft("可以用", Lang.ZH, DraftPhase.WAITING))
        app("S2-translate-pending", "translate")
    }

    /** 鍵盤開著：麥克風列收起來，卡片和輸入框在鍵盤上面（下面那一塊是假的鍵盤）。 */
    @Test
    fun translateKeyboard() {
        standardModels()
        val typing = "可以用信用卡嗎"
        shot("S2-translate-keyboard") {
            Column(Modifier.fillMaxSize()) {
                TranslateContent(
                    TranslateUi(
                        cards = cards(),
                        draft = Draft(typing, Lang.ZH, DraftPhase.TRANSLATING, "クレジットカードは", stale = false),
                        input = TextFieldValue(typing, TextRange(typing.length)),
                        keyboardOpen = true,
                    ),
                    Modifier.weight(1f),
                )
                Box(Modifier.fillMaxWidth().height(290.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                    Text("（鍵盤）", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    /** 按了麥克風，正在聽：收音列、聽到的字進草稿卡。 */
    @Test
    fun translateListening() {
        standardModels()
        setField(vm, "_cards", cards().take(2))
        setField<Listening?>(vm, "_listening", Listening(Lang.JA, continuous = false, speaking = true, partial = "すみません、この電車は", level = 0.6f))
        app("S2-translate-listening", "translate")
    }

    /** 連續對話：自己判斷語言。 */
    @Test
    fun translateListeningContinuous() {
        standardModels()
        setField(vm, "_cards", cards().take(3))
        setField<Listening?>(vm, "_listening", Listening(null, continuous = true, speaking = false))
        app("S2-translate-listening-continuous", "translate")
    }

    /** 一張翻譯失敗的卡片。 */
    @Test
    fun translateFailed() {
        standardModels()
        val msg = "翻譯失敗：模型沒有回應"
        AppLog.e("翻譯", "翻譯失敗", IllegalStateException("llama_decode 回傳 -3"), user = msg, where = "翻譯頁")
        setField(vm, "_cards", cards().take(2) + TranslateCard(3, Lang.ZH, "謝謝！走路大概要多久？", pending = false, error = msg))
        app("S2-translate-failed", "translate")
    }

    /** 專業模式：每張卡片下面多一行除錯資訊。 */
    @Test
    fun translatePro() {
        standardModels()
        pro()
        setField(vm, "_cards", cards())
        setField<Draft?>(vm, "_draft", Draft("可以用信用卡嗎", Lang.ZH, DraftPhase.DONE, "クレジットカードは使えますか"))
        app("S2-translate-pro", "translate")
    }

    /** 專業模式但關掉「在各頁顯示除錯資訊」：和簡易模式一樣乾淨，只多引擎晶片。 */
    @Test
    fun translateProNoDebug() {
        standardModels()
        pro(debug = false)
        setField(vm, "_cards", cards())
        app("S2-translate-pro-nodebug", "translate")
    }

    /** 第一次按麥克風：語音輸入（Beta）的說明。 */
    @Test
    fun speechIntro() = sheet("S2-sheet-speech-intro") { SpeechIntroContent(micGranted = false, cloudSpeech = false, onLater = {}, onStart = {}) }

    /** 麥克風權限被拒絕之後的說明。 */
    @Test
    fun micPermission() = sheet("S2-sheet-mic-permission") { MicPermissionContent(cloudSpeech = false, onGrant = {}, onLater = {}) }

    /** 還沒下載語音辨識模型。 */
    @Test
    fun speechModel() = sheet("S2-sheet-speech-model") { SpeechModelContent(onDownloads = {}, onClose = {}) }

    @Test
    fun phrases() = shot("S2-phrases") { PhrasesScreen() }

    @Test
    fun phrasesLastCategory() = shot("S2-phrases-last") { PhrasesContent(Phrases.categories.last().name, onCategory = {}, onPick = {}) }

    // ── 共用：錯誤卡片 ───────────────────────────────────────────

    private fun failure(name: String) {
        val msg = "翻譯模型載入失敗，請到「下載內容」確認模型是否完整"
        AppLog.e("模型", "載入 hy-mt3-1.8b 失敗", IllegalStateException("llama_model_load: failed to mmap, errno=12"), user = msg, where = "翻譯頁")
        shot(name, before = {
            // 專業模式才有「詳細」：點開看得到錯誤原因
            if (g.settings.current.proMode) {
                // 時間停著的時候，點下去的結果要到下一次同步才看得到：這張卡片沒有一直轉的動畫，放心等它靜止
                rule.mainClock.autoAdvance = true
                rule.onNodeWithText("詳細").performClick()
                rule.waitForIdle()
                rule.onNodeWithText("收起詳細").assertExists()
                rule.mainClock.autoAdvance = false
            }
        }) {
            Column(Modifier.fillMaxSize()) { FailureCard(msg, onRetry = {}, onDismiss = {}) }
        }
    }

    @Test
    fun failureCardSimple() = failure("S0-failure-card-simple")

    @Test
    fun failureCardPro() {
        pro()
        failure("S0-failure-card-pro")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = bothThemes()
    }
}
