package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.translate.Origin
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.Recommended
import tw.jptranslator.service.SilenceWatch
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.service.SubtitleLook
import tw.jptranslator.service.SubtitleTrace
import tw.jptranslator.ui.components.PermissionState
import tw.jptranslator.ui.subtitles.LiveFix
import tw.jptranslator.ui.subtitles.LivePermission
import tw.jptranslator.ui.subtitles.LivePerms
import tw.jptranslator.ui.subtitles.LiveText
import tw.jptranslator.ui.subtitles.asrMissingText
import tw.jptranslator.ui.subtitles.isLiveProblem
import tw.jptranslator.ui.subtitles.liveFix
import tw.jptranslator.ui.subtitles.recentLines

/** 即時字幕（設計規格 S5）：收不到聲音的判斷、每一句的除錯資訊、權限和缺模型的文字。 */
class LiveSubtitleTest {

    // ── 連續 10 秒收不到聲音 ─────────────────────────────────────

    /** 每 100 毫秒餵一段音量 [rms]，從 [from] 到 [to]（不含）；回傳最後一次的結果。 */
    private fun SilenceWatch.feed(rms: Float, from: Long, to: Long): Boolean {
        var last = false
        var t = from
        while (t < to) {
            last = onLevel(rms, t)
            t += 100
        }
        return last
    }

    @Test
    fun `完全沒有聲音滿 10 秒才提醒`() {
        val w = SilenceWatch()
        w.start(1_000)
        assertFalse(w.feed(0f, 1_000, 10_900))
        assertFalse("差一點還不算", w.onLevel(0f, 10_999))
        assertTrue(w.onLevel(0f, 11_000))
        assertTrue("之後一直沒有聲音就一直是", w.feed(0f, 11_100, 20_000))
    }

    @Test
    fun `有聲音就不提醒，而且從那裡重新算 10 秒`() {
        val w = SilenceWatch()
        w.start(0)
        assertFalse(w.feed(0f, 0, 9_000))
        assertFalse(w.onLevel(0.02f, 9_000))
        // 從 9 秒那一聲之後要再安靜 10 秒
        assertFalse(w.feed(0f, 9_100, 18_900))
        assertTrue(w.onLevel(0f, 19_000))
    }

    @Test
    fun `提醒出現之後一有聲音就收起來`() {
        val w = SilenceWatch()
        w.start(0)
        assertTrue(w.feed(0f, 0, 12_000))
        assertFalse(w.onLevel(0.05f, 12_000))
        assertFalse(w.silent(12_500))
        assertEquals(500, w.quietMs(12_500))
    }

    @Test
    fun `一直有聲音的影片不會提醒`() {
        val w = SilenceWatch()
        w.start(0)
        assertFalse(w.feed(0.01f, 0, 60_000))
    }

    @Test
    fun `被擋下來的擷取是完全的 0，很小的雜訊也算沒聲音；超過門檻才算有`() {
        val w = SilenceWatch()
        w.start(0)
        assertTrue(w.feed(SilenceWatch.FLOOR, 0, 10_100))
        assertFalse(w.onLevel(SilenceWatch.FLOOR * 2, 10_100))
        // 壞掉的數值不能被當成「有聲音」
        val bad = SilenceWatch()
        bad.start(0)
        assertTrue(bad.feed(Float.NaN, 0, 10_100))
    }

    @Test
    fun `聲音的事件整個沒來時，定時檢查也看得出來`() {
        val w = SilenceWatch()
        w.start(5_000)
        assertFalse(w.silent(14_999))
        assertTrue(w.silent(15_000))
    }

    @Test
    fun `還沒開始、已經停止（改用麥克風）都不提醒`() {
        val w = SilenceWatch()
        assertFalse(w.silent(1_000_000))
        assertEquals(0, w.quietMs(1_000_000))
        // 沒有 start 就收到聲音：從第一段開始算
        assertFalse(w.onLevel(0f, 2_000_000))
        assertTrue(w.onLevel(0f, 2_010_000))
        w.stop()
        assertFalse(w.silent(3_000_000))
        // 換來源之後重新開始：不會沿用之前安靜的時間
        w.start(3_000_000)
        assertFalse(w.silent(3_009_999))
        assertTrue(w.silent(3_010_000))
    }

    @Test
    fun `可以換成別的秒數`() {
        val w = SilenceWatch(afterMs = 3_000)
        w.start(0)
        assertFalse(w.onLevel(0f, 2_900))
        assertTrue(w.onLevel(0f, 3_000))
    }

    // ── 每一句的除錯資訊 ─────────────────────────────────────────

    @Test
    fun `新翻的一句：語音、辨識時間、翻譯模型和時間、新翻、延遲`() {
        val t = SubtitleTrace("Haas-ja v1.5・CPU", 470, TranslationInfo("PLaMo 3 Translate 0.8B", "CPU", ms = 140), delayMs = 920)
        assertEquals("Haas-ja v1.5・CPU｜辨識 0.47s｜PLaMo 3 Translate 0.8B・CPU｜翻譯 0.14s｜新翻｜延遲 0.92s", t.line())
    }

    @Test
    fun `從紀錄拿的標得出是這一次還是跨次，而且不寫翻譯時間`() {
        val info = TranslationInfo("PLaMo 3 Translate 0.8B", "CPU", ms = 140)
        val session = SubtitleTrace("SenseVoice・CPU", 220, info.copy(origin = Origin.SESSION), delayMs = 250).line()
        assertEquals("SenseVoice・CPU｜辨識 0.22s｜PLaMo 3 Translate 0.8B・CPU｜這一次｜延遲 0.25s", session)
        val kept = SubtitleTrace("SenseVoice・CPU", 220, TranslationInfo("PLaMo 3 Translate 0.8B", null, origin = Origin.KEPT), delayMs = 260).line()
        assertTrue(kept, "｜跨次｜" in kept)
        assertFalse(kept, "翻譯 " in kept)
    }

    @Test
    fun `退回 CPU、雲端、合併翻譯都寫得出來`() {
        val fell = SubtitleTrace("Haas-ja v1.5・CPU", 500, TranslationInfo("Hy-MT3 1.8B", "CPU", fellBack = "NPU 載入失敗", ms = 600), delayMs = 1300, merged = 3).line()
        assertTrue(fell, "Hy-MT3 1.8B・NPU→CPU" in fell)
        assertTrue(fell, "｜合併 3 句｜延遲 1.30s" in fell)
        val cloud = SubtitleTrace("雲端・gpt-transcribe", 800, TranslationInfo("Gemini・Gemini 2.5 Flash", null, ms = 900, origin = Origin.CLOUD), delayMs = 1900).line()
        assertEquals("雲端・gpt-transcribe｜辨識 0.80s｜Gemini・Gemini 2.5 Flash｜翻譯 0.90s｜雲端｜延遲 1.90s", cloud)
    }

    @Test
    fun `本來就是中文的不用翻譯；沒翻成的寫沒翻成`() {
        assertEquals("SenseVoice・CPU｜辨識 0.20s｜不用翻譯｜延遲 0.21s", SubtitleTrace("SenseVoice・CPU", 200, null, delayMs = 210).line())
        assertEquals(
            "Haas-ja v1.5・CPU｜辨識 0.47s｜沒翻成（點這裡看原因）｜延遲 3.00s",
            SubtitleTrace("Haas-ja v1.5・CPU", 470, null, delayMs = 3000, failed = true, errorId = 12).line(),
        )
        // 時鐘倒退之類的怪數字不要變成負的
        assertTrue(SubtitleTrace(delayMs = -5).line().endsWith("延遲 0.00s"))
    }

    @Test
    fun `字幕預設不帶除錯資訊（既有的建立方式照舊）`() {
        val line = SubtitleLine(1, Lang.JA, "こんにちは", "你好", true, false)
        assertEquals(null, line.trace)
    }

    // ── 浮動字幕的樣子 ───────────────────────────────────────────

    @Test
    fun `簡易模式的浮動字幕沒有選單也沒有除錯資訊，就算之前打開過`() {
        val look = SubtitleLook.of(Settings(proMode = false, subtitleDebugLine = true))
        assertFalse(look.debugMenu)
        assertFalse(look.debugLine)
    }

    @Test
    fun `專業模式有選單，打開才有那一行；關掉「在各頁顯示除錯資訊」就和簡易模式一樣`() {
        val off = SubtitleLook.of(Settings(proMode = true))
        assertTrue(off.debugMenu)
        assertFalse("預設不顯示，免得擋住畫面", off.debugLine)
        assertTrue(SubtitleLook.of(Settings(proMode = true, subtitleDebugLine = true)).debugLine)
        val clean = SubtitleLook.of(Settings(proMode = true, debugOverlay = false, subtitleDebugLine = true))
        assertFalse(clean.debugMenu)
        assertFalse(clean.debugLine)
    }

    @Test
    fun `樣子跟著字幕樣式的設定，別的設定變了不算變`() {
        val a = Settings(subtitleFontSp = 30, subtitleOpacity = 0.5f, subtitleShowOriginal = false)
        val look = SubtitleLook.of(a)
        assertEquals(30, look.fontSp)
        assertEquals(0.5f, look.opacity, 0f)
        assertFalse(look.showOriginal)
        assertEquals(look, SubtitleLook.of(a.copy(localTranslations = 99, subtitleUseMic = true)))
    }

    // ── 權限 ─────────────────────────────────────────────────────

    @Test
    fun `麥克風、顯示在上層、通知缺一項就不算齊；擷取螢幕是開始時詢問`() {
        assertTrue(LivePerms(mic = true, overlay = true, notify = true).allGranted)
        assertFalse(LivePerms(mic = false).allGranted)
        assertFalse(LivePerms(overlay = false).allGranted)
        assertFalse(LivePerms(notify = false).allGranted)
        val p = LivePerms(mic = false, overlay = true, notify = false)
        assertEquals(PermissionState.NEEDED, p.state(LivePermission.MIC))
        assertEquals(PermissionState.GRANTED, p.state(LivePermission.OVERLAY))
        assertEquals(PermissionState.NEEDED, p.state(LivePermission.NOTIFY))
        assertEquals(PermissionState.ASK_AT_START, p.state(LivePermission.CAPTURE))
        assertEquals(PermissionState.ASK_AT_START, LivePerms().state(LivePermission.CAPTURE))
    }

    @Test
    fun `麥克風的原因寫了 Netflix 要靠麥克風這件事`() {
        assertTrue("Netflix" in LivePermission.MIC.why)
        assertTrue("喇叭" in LivePermission.MIC.why)
        assertEquals(listOf("麥克風", "顯示在其他 App 上層", "通知", "擷取螢幕"), LivePermission.entries.map { it.title })
    }

    @Test
    fun `Netflix 的說明照規格的原句`() {
        assertEquals(
            "Netflix、Disney+ 收不到聲音？有版權保護的 App 不讓別的 App 擷取聲音。請改選「麥克風」，把聲音從手機喇叭放出來（戴耳機會聽不到）。",
            LiveText.NETFLIX_TITLE + LiveText.NETFLIX_BODY,
        )
        assertEquals("收不到聲音？這個 App 可能不讓擷取", LiveText.SILENT_TITLE)
        assertEquals("改用麥克風", LiveText.USE_MIC)
    }

    // ── 狀態文字、最近的字幕 ─────────────────────────────────────

    @Test
    fun `正在聽不是問題，其他留下來的訊息才是`() {
        assertFalse(isLiveProblem(""))
        assertFalse(isLiveProblem("正在聽手機播放的聲音…"))
        assertFalse(isLiveProblem("正在聽麥克風…"))
        assertTrue(isLiveProblem("字幕停了：無法擷取手機播放的聲音。可以再按一次開始。"))
    }

    @Test
    fun `最近的字幕預設只有最後兩句，展開才是全部`() {
        val lines = (1L..5L).map { SubtitleLine(it, Lang.JA, "原文$it", "譯文$it", true) }
        assertEquals(listOf(4L, 5L), recentLines(lines, all = false).map { it.id })
        assertEquals(5, recentLines(lines, all = true).size)
        assertEquals(1, recentLines(lines.take(1), all = false).size)
        assertTrue(recentLines(emptyList(), all = false).isEmpty())
    }

    @Test
    fun `模型還沒齊時主要按鈕先處理那件事，齊了才是開始`() {
        assertEquals(null, liveFix(ready = true, cloudBlocked = false, missing = true, downloading = true))
        assertEquals(LiveFix.DOWNLOAD, liveFix(ready = false, cloudBlocked = false, missing = true, downloading = false))
        assertEquals("下載中不能再按一次", LiveFix.DOWNLOADING, liveFix(ready = false, cloudBlocked = false, missing = true, downloading = true))
        assertEquals("只用雲端時下載模型沒有用", LiveFix.CLOUD, liveFix(ready = false, cloudBlocked = true, missing = true, downloading = false))
        assertEquals(LiveFix.MANAGE, liveFix(ready = false, cloudBlocked = false, missing = false, downloading = false))
        // 簡易模式的按鈕上不能有模型名稱
        for (f in LiveFix.entries) assertFalse(f.label, Regex("[A-Za-z]").containsMatchIn(f.label))
    }

    // ── 缺語音辨識模型時怎麼說 ───────────────────────────────────

    private fun spec(id: String) = ModelCatalog.builtIn.first { it.id == id }

    @Test
    fun `簡易模式只說種類和大小，不出現任何模型名稱`() {
        val missing = listOf(spec(Recommended.HAAS), spec(Recommended.SENSE_VOICE))
        val text = asrMissingText(missing, pro = false)
        assertTrue(text, text.startsWith("還缺語音辨識模型（"))
        assertTrue(text, "GB" in text || "MB" in text)
        for (m in ModelCatalog.builtIn.filter { it.kind == ModelKind.ASR }) {
            assertFalse("簡易模式不能出現「${m.shortName}」：$text", m.shortName in text)
        }
        for (word in listOf("Haas", "SenseVoice", "Whisper", "ASR", "引擎")) assertFalse(text, word in text)
    }

    @Test
    fun `專業模式說是哪一個模型，加上出品者、大小、速度、特點和限制`() {
        val haas = spec(Recommended.HAAS)
        val one = asrMissingText(listOf(haas), pro = true)
        assertTrue(one, one.startsWith("還缺語音辨識模型：${haas.shortName}。"))
        assertTrue(one, haas.publisher in one)
        assertTrue(one, "10 秒語音約" in one)
        assertTrue(one, "只辨識日本語" in one)
        val sense = spec(Recommended.SENSE_VOICE)
        val two = asrMissingText(listOf(haas, sense), pro = true)
        assertTrue(two, "${haas.shortName}、${sense.shortName}。" in two)
        assertEquals("每個模型各一行", 3, two.lines().size)
    }

    @Test
    fun `不是下載就好的情況，兩種模式都不提模型名稱、說得出現在不能用`() {
        for (pro in listOf(false, true)) {
            val text = asrMissingText(emptyList(), pro)
            assertTrue(text, "語音辨識模型" in text)
            assertFalse(text, "還缺" in text)
        }
    }
}
