package tw.jptranslator

import tw.jptranslator.core.HeatLimits
import tw.jptranslator.core.Heat
import tw.jptranslator.engine.experiment.HeatWay
import tw.jptranslator.core.NpuPower
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.HeatMode
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.CloudProvider
import tw.jptranslator.core.DiagnosticsExport
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.MemoryMode
import tw.jptranslator.core.ModelPack
import tw.jptranslator.core.NpuCheckState
import tw.jptranslator.core.Settings
import tw.jptranslator.core.ThemeMode
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.settings.LogRow
import tw.jptranslator.ui.settings.PRO_MODE_OFF_MESSAGE
import tw.jptranslator.ui.settings.appearanceLine
import tw.jptranslator.ui.settings.currentRows
import tw.jptranslator.ui.settings.diagnosticsLine
import tw.jptranslator.ui.settings.engineLine
import tw.jptranslator.ui.settings.filterRows
import tw.jptranslator.ui.settings.keptBody
import tw.jptranslator.ui.settings.keptTitle
import tw.jptranslator.ui.settings.languageLine
import tw.jptranslator.ui.settings.logSummary
import tw.jptranslator.ui.settings.npuLine
import tw.jptranslator.ui.settings.performanceLine
import tw.jptranslator.ui.settings.pinnedLine
import tw.jptranslator.ui.settings.previousRows
import tw.jptranslator.ui.settings.speechLine
import tw.jptranslator.ui.settings.tagsOf
import java.lang.reflect.Modifier

/** 設定那一塊：匯出診斷資料（不能有金鑰、不能另外帶出原文譯文）、設定首頁每一列的狀態、紀錄檔頁的一行和篩選。 */
class SettingsPagesTest {

    @After
    fun tearDown() = AppLog.resetForTest()

    private val claudeKey = "sk-ant-api03-ZZZZtopsecretZZZZ1234567890"
    private val geminiKey = "AIzaSyD-ThisIsNotARealKey_0123456789abc"
    private val customKey = "my-home-server-pass"
    private val asrKey = "whisper-only-key-778899"

    private fun settingsWithKeys() = Settings(
        cloudProvider = CloudProvider.GEMINI,
        cloudKeys = mapOf(CloudProvider.ANTHROPIC to claudeKey, CloudProvider.GEMINI to geminiKey, CloudProvider.CUSTOM to customKey),
        cloudAsrEnabled = true,
        cloudAsrApiKey = asrKey,
        cloudCustomBaseUrl = "http://192.168.1.10:11434/v1",
        proMode = true,
    )

    private fun input(s: Settings, log: String = "", crashes: List<DiagnosticsExport.Crash> = emptyList()) = DiagnosticsExport.Input(
        appName = "翻譯飯糰",
        at = 0L,
        device = listOf("型號" to "samsung SM-S926B", "晶片" to "QTI SM8650", "記憶體" to "11.2 GB", "Android" to "15（API 35）"),
        app = listOf("版本" to "2.0.0-preview1（20001）"),
        settings = s,
        extra = listOf("名詞表" to "2 份（使用 1 份，共 5 條；內容不匯出）"),
        installed = listOf("Hy-MT3 1.8B（翻譯模型・1.35 GB・hy-mt3-1.8b）"),
        inUse = listOf("螢幕翻譯：翻譯模型 Hy-MT3 1.8B・CPU；文字辨識 PP-OCRv6 漫畫版"),
        npuNotes = listOf("這支手機可能支援：是"),
        speedTest = "模型：Hy-MT3 1.8B\n執行緒 6・同時 4 句：產生 41.2 tok/s",
        selfTest = "辨識正確率 96%",
        crashes = crashes,
        log = log,
    )

    // ── 匯出診斷資料 ──

    /** NPU 供電：影片平衡，即時翻譯照溫度；自己選的只在專業模式有用。 */
    @Test
    fun npuPowerFollowsTheAdviceInSimpleMode() {
        val fresh = Settings()
        for (s in listOf(fresh, fresh.copy(proMode = true), fresh.copy(npuPowerVideo = NpuPower.HIGH, npuPowerLive = NpuPower.BALANCED))) {
            assertEquals(NpuPower.BALANCED to NpuPower.BALANCED, s.npuPower(true, warm = false) to s.npuPower(true, warm = true))
            assertEquals(NpuPower.FULL to NpuPower.HIGH, s.npuPower(false, warm = false) to s.npuPower(false, warm = true))
        }
        val pro = fresh.copy(proMode = true, npuPowerVideo = NpuPower.HIGH, npuPowerLive = NpuPower.BALANCED)
        assertEquals(NpuPower.HIGH to NpuPower.BALANCED, pro.npuPower(true, warm = false) to pro.npuPower(false, warm = false))
        assertEquals("自己選的不管溫度", NpuPower.BALANCED, pro.npuPower(false, warm = true))
        // 和「溫度比較」測的是同一組模式
        assertEquals(NpuPower.entries.map { it.mode }, listOf(HeatWay.NPU_BURST, HeatWay.NPU_HIGH, HeatWay.NPU_BALANCED, HeatWay.NPU_SAVER).map { it.powerMode })
    }

    /** 即時翻譯照溫度換供電：38 度換、36 度才換回來，中間不動；系統說熱了也換。 */
    @Test
    fun liveNpuPowerSwitchesWithHysteresis() {
        var warm = false
        val seen = listOf(35f, 37.9f, 38f, 37f, 36.1f, 36f, 37f, 38.5f).map { c ->
            warm = Heat.npuWarm(c, Heat.NORMAL, warm, HeatLimits.STANDARD)
            warm
        }
        assertEquals(listOf(false, false, true, true, true, false, false, true), seen)
        assertEquals(true, Heat.npuWarm(30f, Heat.WARM, false, HeatLimits.STANDARD))
        assertEquals(false, Heat.npuWarm(null, Heat.NORMAL, false, HeatLimits.STANDARD))
        // 在即時翻譯開始放慢之前就換
        for (l in listOf(HeatLimits.STANDARD, HeatLimits.RELAXED)) assertEquals(true, l.npuFullAt < l.npuSaveAt && l.npuSaveAt < l.liveSlow)
    }

    @Test
    fun exportNeverContainsApiKeys() {
        val s = settingsWithKeys()
        // 金鑰最容易漏出去的地方不是設定，是雲端服務回的錯誤訊息：它會進紀錄檔和當機紀錄
        AppLog.e("翻譯", "雲端翻譯失敗", IllegalStateException("401 Incorrect API key provided: $claudeKey"), user = "雲端翻譯失敗")
        AppLog.w("翻譯", "GET https://generativelanguage.googleapis.com/v1beta/models?key=$geminiKey → 403")
        AppLog.i("字幕", "雲端語音辨識 Authorization: Bearer $asrKey")
        val crash = DiagnosticsExport.Crash("程式錯誤", "java.io.IOException: x-api-key: $claudeKey rejected\n  at Foo.bar\nheader api_key=\"$customKey\"")
        val out = DiagnosticsExport.build(input(s, log = AppLog.dump(), crashes = listOf(crash)))

        for (key in listOf(claudeKey, geminiKey, customKey, asrKey)) {
            assertFalse("匯出的文字裡不能有金鑰：$key", out.contains(key))
            // 金鑰的一大段也不行（只遮掉開頭、後面還留著）
            assertFalse(out.contains(key.drop(8)))
        }
        // 遮掉的是金鑰，不是整句：前後文還在，才看得出發生什麼
        assertTrue(out.contains("401 Incorrect API key provided: ${DiagnosticsExport.MASK}"))
        assertTrue(out.contains("→ 403"))
        // 有沒有填看得出來，內容看不到
        val filled = listOf(CloudProvider.ANTHROPIC, CloudProvider.GEMINI, CloudProvider.CUSTOM).joinToString("、") { it.shortName }
        assertTrue(out.contains("cloudKeys=已填：$filled（內容不匯出）"))
        assertTrue(out.contains("cloudAsrApiKey=已填（內容不匯出）"))
        assertTrue(out.contains("這份資料不含 API 金鑰"))
    }

    @Test
    fun exportMasksKeysThatAreNoLongerInSettings() {
        // 換掉之前的那一把金鑰還留在紀錄檔裡：設定裡已經沒有它，要靠樣子認出來
        val old = "sk-proj-OLDKEYOLDKEYOLDKEY123456"
        val out = DiagnosticsExport.build(input(Settings(), log = "12:00:00 翻譯 ✕ 401 invalid key $old\n12:00:01 翻譯 重試 ?key=AIzaOLDOLDOLDOLDOLDOLD&alt=json\n"))
        assertFalse(out.contains(old))
        assertFalse(out.contains("AIzaOLDOLDOLDOLDOLDOLD"))
        assertTrue("網址其他的參數要留著", out.contains("&alt=json"))
    }

    @Test
    fun settingsDumpCoversEveryFieldAndHidesSecretOnes() {
        val s = settingsWithKeys().copy(
            modeModels = mapOf("SCREEN.LLM" to "galtransl-v4-4b", "CAMERA.OCR" to "pp-ocrv6-manga"),
            modeDevices = mapOf("SCREEN" to LlmDevice.CPU),
            setupHintsOff = setOf("CAMERA", "SCREEN"),
            npuCheckReport = """{"items":[{"name":"只翻譯","ok":true,"ms":812}],"note":"a, b=c"}""",
        )
        val lines = DiagnosticsExport.settingsLines(s)
        val names = lines.map { it.substringBefore('=') }
        // 所有設定：Settings 每一個欄位都要有一行（之後加了新的設定也會自動出現）
        val declared = Settings::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.map { it.name }
        assertEquals(declared.sorted(), names.sorted())
        assertTrue(lines.contains("engineMode=LOCAL_FIRST"))
        assertTrue(lines.contains("modeModels={SCREEN.LLM=galtransl-v4-4b, CAMERA.OCR=pp-ocrv6-manga}"))
        assertTrue(lines.contains("setupHintsOff=[CAMERA, SCREEN]"))
        assertTrue(lines.contains("cloudCustomBaseUrl=http://192.168.1.10:11434/v1"))
        // NPU 檢測的原始結果另外放一段，不擠在設定裡（裡面的逗號、等號也不會把欄位拆壞）
        assertTrue(lines.contains("npuCheckReport=（見下面「NPU 檢測」）"))
        for (line in lines) for (key in listOf(claudeKey, geminiKey, customKey, asrKey)) assertFalse(line, line.contains(key))
        // 沒填的寫沒填
        assertTrue(DiagnosticsExport.settingsLines(Settings()).containsAll(listOf("cloudKeys=沒填", "cloudAsrApiKey=沒填", "npuCheckReport=（沒有）")))
    }

    @Test
    fun secretLookingNames() {
        for (name in listOf("cloudKeys", "cloudAsrApiKey", "accessToken", "clientSecret", "password")) assertTrue(name, DiagnosticsExport.looksSecret(name))
        for (name in listOf("engineMode", "llmThreads", "pack", "memoryMode")) assertFalse(name, DiagnosticsExport.looksSecret(name))
        // 很短的值不逐字遮（不然「1」會把整份文字遮光），也不算進要遮的清單
        assertEquals(emptyList<String>(), DiagnosticsExport.secretsOf(Settings(cloudKeys = mapOf(CloudProvider.CUSTOM to "1"))))
        assertEquals("執行緒 1・同時 1 句", DiagnosticsExport.scrub("執行緒 1・同時 1 句", listOf("1")))
    }

    @Test
    fun exportHasNoSourceOrTranslationUnlessLogTextIsOn() {
        val source = "お会計お願いします"
        val target = "麻煩結帳"
        fun logOnce() {
            AppLog.i("螢幕", "翻譯 ${AppLog.text(source)} → ${AppLog.text(target)}・0.58s・新翻")
            AppLog.e("螢幕", "這一句沒有翻成功", RuntimeException("逾時 20000 ms"), user = "這一句沒有翻成功", where = "階段：翻譯（第 3 句，${AppLog.text(source)}）")
        }

        // 預設：只記長度。組合診斷資料時也沒有另外把文字塞進去
        logOnce()
        val plain = DiagnosticsExport.build(input(Settings(proMode = true), log = AppLog.dump()))
        assertFalse(plain.contains(source))
        assertFalse(plain.contains(target))
        assertTrue(plain.contains("${source.length} 字"))
        assertTrue(plain.contains("紀錄檔包含原文和譯文：否"))
        assertTrue("錯誤的完整原因要在", plain.contains("逾時 20000 ms"))

        // 自己打開「紀錄檔包含原文和譯文」之後才有，而且檔案開頭寫明
        AppLog.resetForTest()
        AppLog.withText = { true }
        logOnce()
        val withText = DiagnosticsExport.build(input(Settings(proMode = true, logText = true), log = AppLog.dump()))
        assertTrue(withText.contains(source))
        assertTrue(withText.contains("紀錄檔包含原文和譯文：是"))
    }

    @Test
    fun exportListsEverythingTheSpecAsksFor() {
        val s = Settings(pack = ModelPack.MANGA, npuCheck = NpuCheckState.PARTIAL, npuEnabled = true, npuSpeechOk = false,
            // 存的是檢測報告的 JSON；匯出時換成給人看的全文
            npuCheckReport = tw.jptranslator.engine.npu.NpuCheckReport(version = "2.0.0", chip = "QTI SM8650", state = NpuCheckState.PARTIAL).encode(),
        )
        val out = DiagnosticsExport.build(
            input(s, log = "12:00:00 App 啟動\n", crashes = List(12) { DiagnosticsExport.Crash("當機 $it", "x".repeat(if (it == 0) 30_000 else 10)) }),
        )
        // 手機、App 版本、設定、模型和組合、NPU 檢測、測速、自我測試、當機紀錄、紀錄檔，照這個順序
        val order = listOf(
            "翻譯飯糰 診斷資料", "── 手機 ──", "型號：samsung SM-S926B", "晶片：QTI SM8650", "記憶體：11.2 GB", "Android：15（API 35）",
            "── App ──", "版本：2.0.0-preview1（20001）", "── 設定 ──", "pack=MANGA", "名詞表：2 份",
            "── 模型 ──", "組合：漫畫・動漫", "Hy-MT3 1.8B（翻譯模型・1.35 GB・hy-mt3-1.8b）", "螢幕翻譯：翻譯模型 Hy-MT3 1.8B・CPU",
            "── NPU 檢測 ──", "結果：只有一部分通過", "開關：開", "聽聲音（翻譯頁、字幕、影片）：沒過，用 CPU", "晶片：QTI SM8650",
            "── 最近一次測速 ──", "41.2 tok/s", "── 最近一次自我測試 ──", "辨識正確率 96%",
            "── 當機紀錄（12 筆，列出最近 10 筆） ──", "【當機 0】", "…（太長，以下省略）", "【當機 9】", "── 紀錄檔 ──", "12:00:00 App 啟動",
        )
        var at = 0
        for (part in order) {
            val i = out.indexOf(part, at)
            assertTrue("少了或順序不對：$part", i >= 0)
            at = i + part.length
        }
        assertFalse("只列最近 10 筆", out.contains("【當機 10】"))

        // 什麼都還沒有的時候也說清楚，不留空白
        val empty = DiagnosticsExport.build(input(Settings()).copy(installed = emptyList(), speedTest = null, selfTest = null))
        for (part in listOf("已下載：沒有", "結果：還沒檢測", "這次開 App 還沒有測過", "還沒有測過", "── 當機紀錄 ──\n沒有", "沒有紀錄")) {
            assertTrue(part, empty.contains(part))
        }
    }

    // ── 設定首頁每一列的狀態 ──

    @Test
    fun npuRowAlwaysSaysTheCurrentState() {
        val s = Settings()
        assertEquals("還沒檢測", npuLine(s, maybeSupported = true))
        assertEquals("這支手機不支援", npuLine(s, maybeSupported = false))
        assertEquals("這支手機不支援", npuLine(s.copy(npuCheck = NpuCheckState.UNSUPPORTED), true))
        assertEquals("檢測沒有通過", npuLine(s.copy(npuCheck = NpuCheckState.FAILED), true))
        assertEquals("上次檢測中斷，可以再試一次", npuLine(s.copy(npuCheck = NpuCheckState.INTERRUPTED), true))
        assertEquals("已通過檢測，開了會比較快", npuLine(s.copy(npuCheck = NpuCheckState.PASSED), true))
        assertEquals("已通過檢測，未開啟（沒有比較快）", npuLine(s.copy(npuCheck = NpuCheckState.SLOWER), true))
        assertEquals("一部分通過檢測，未開啟", npuLine(s.copy(npuCheck = NpuCheckState.PARTIAL, npuSpeechOk = false), true))
        assertEquals("已開啟", npuLine(s.copy(npuCheck = NpuCheckState.PASSED, npuEnabled = true), true))
        assertEquals("已開啟（相機、螢幕）", npuLine(s.copy(npuCheck = NpuCheckState.PARTIAL, npuEnabled = true, npuSpeechOk = false), true))
        assertEquals("已開啟（翻譯、字幕）", npuLine(s.copy(npuCheck = NpuCheckState.PARTIAL, npuEnabled = true, npuVisionOk = false), true))
        // 開關留著、但檢測結果已經不算數（重新檢測沒過）：不能寫已開啟
        assertEquals("檢測沒有通過", npuLine(s.copy(npuCheck = NpuCheckState.FAILED, npuEnabled = true), true))
    }

    @Test
    fun homeRowsShowStateNotDescriptions() {
        val s = Settings()
        assertEquals("本機優先・雲端未設定", engineLine(s, pro = false))
        val cloud = s.copy(engineMode = EngineMode.CLOUD_FIRST, cloudProvider = CloudProvider.GEMINI, cloudKeys = mapOf(CloudProvider.GEMINI to "k"))
        // 簡易模式寫到哪一家為止；雲端模型的名稱專業模式才寫
        assertEquals("雲端優先・雲端：${CloudProvider.GEMINI.shortName}", engineLine(cloud, pro = false))
        assertEquals("雲端優先・雲端：${cloud.cloudLabel}", engineLine(cloud, pro = true))

        assertEquals("台灣用語：開・沒有名詞表", languageLine(s, glossaries = 0, active = 0))
        assertEquals("台灣用語：開・名詞表 2 份", languageLine(s, 2, 2))
        assertEquals("台灣用語：關・名詞表 2 份（使用 1 份）", languageLine(s.copy(forceTaiwanChinese = false), 2, 1))

        assertEquals("自動朗讀：開・語速 1.0×", speechLine(s))
        assertEquals("自動朗讀：關・語速 0.8×", speechLine(s.copy(autoSpeak = false, speechRate = 0.8f)))
        assertEquals("跟隨系統", appearanceLine(s))
        assertEquals("深色・跟隨系統色彩", appearanceLine(s.copy(themeMode = ThemeMode.DARK, dynamicColor = true)))
        assertEquals("執行緒 6・同時翻 4 句・過熱提醒：開", performanceLine(s.copy(proMode = true)))
        // 簡易模式不說「執行緒」
        assertEquals("用 6 個核心・一次翻 4 句・變熱提醒：開", performanceLine(s.copy(proMode = false)))
        assertEquals("用 6 個核心・一次翻 4 句・變熱提醒：開・允許更熱", performanceLine(s.copy(proMode = false, heatMode = HeatMode.RELAXED)))
        assertEquals("執行緒 6・同時翻 4 句・過熱提醒：開・溫度：自訂", performanceLine(s.copy(proMode = true, heatMode = HeatMode.CUSTOM)))
        assertEquals("只在這一次使用", s.memoryMode.label)
        assertEquals(MemoryMode.SESSION, s.memoryMode)

        assertEquals("全部照「標準」組合", pinnedLine(s))
        val pinned = s.withPinned(UseCase.SCREEN, ModelSlot.LLM, "galtransl-v4-4b").withDevice(UseCase.SCREEN, LlmDevice.CPU)
        assertEquals("另外指定了 2 項，其餘照「標準」組合", pinnedLine(pinned))
    }

    @Test
    fun simpleModeRowsNeverMentionDebugThings() {
        // 簡易模式：設定裡沒有「紀錄檔」「匯出診斷資料」和那兩個開關，首頁那一列的字也不能提
        val simple = diagnosticsLine(Settings(debugOverlay = true, logText = true))
        for (word in listOf("紀錄檔", "除錯", "匯出")) assertFalse(simple, simple.contains(word))
        assertEquals("各頁顯示除錯資訊", diagnosticsLine(Settings(proMode = true)))
        assertEquals("各頁不顯示除錯資訊・紀錄檔含原文和譯文", diagnosticsLine(Settings(proMode = true, debugOverlay = false, logText = true)))
        // 設計規格 §8「關掉專業模式」那一句，照抄
        assertEquals("已經指定的模型會繼續生效，只是不再顯示。", PRO_MODE_OFF_MESSAGE)
    }

    @Test
    fun keptRecordsLine() {
        assertEquals("已經記住 1,284 句", keptTitle(1284))
        assertEquals("已經記住 0 句", keptTitle(0))
        assertEquals("0.5 MB・最多 5,000 句，滿了丟掉最久沒用到的", keptBody(524_288, 5000))
        assertEquals("12 KB・最多 5,000 句，滿了丟掉最久沒用到的", keptBody(12_288, 5000))
        assertEquals("0 B", keptBody(0, 0))
    }

    // ── 紀錄檔頁 ──

    @Test
    fun logRowsFromThisSessionAndFilters() {
        AppLog.clock = { 0L }
        AppLog.i("螢幕", "開始・即時翻譯")
        AppLog.w("模型", "NPU 載入失敗 → 改用 CPU", detail = "QNN context 1002")
        val err = AppLog.e("翻譯", "這一句沒有翻成功", RuntimeException("逾時"), user = "這一句沒有翻成功", where = "階段：翻譯")
        AppLog.i("螢幕", "停止")

        val rows = currentRows(AppLog.snapshot())
        assertEquals(4, rows.size)
        assertEquals(listOf("螢幕", "模型", "翻譯"), tagsOf(rows))
        assertEquals(AppLog.Level.WARN, rows[1].level)
        assertEquals("QNN context 1002", rows[1].detail)
        assertEquals(err.id, rows[2].id)
        assertNull(rows[0].detail)
        // 複製一行的樣子和紀錄檔寫進檔案的一樣
        assertEquals(AppLog.snapshot().map { it.format() }, rows.map { it.format() })

        assertEquals(rows, filterRows(rows, tag = null, errorsOnly = false))
        assertEquals(listOf("開始・即時翻譯", "停止"), filterRows(rows, "螢幕", false).map { it.text })
        assertEquals(listOf(err.id), filterRows(rows, null, true).map { it.id })
        assertEquals(emptyList<LogRow>(), filterRows(rows, "螢幕", true))
        // 從錯誤卡片跳過來的那一行，篩選把它濾掉時也要留著
        assertEquals(listOf(rows[0].id, err.id, rows[3].id), filterRows(rows, "螢幕", false, keepId = err.id).map { it.id })
    }

    @Test
    fun previousSessionLinesAreParsedBack() {
        AppLog.clock = { 0L }
        AppLog.i("字幕", "開始・手機聲音")
        AppLog.e("字幕", "辨識失敗", IllegalStateException("模型壞了", RuntimeException("讀不到檔案")), where = "階段：辨識\n模型：SenseVoice・CPU")
        AppLog.w("溫度", "有點熱 → 即時翻譯放慢")
        // 檔案裡就是 format() 的樣子，一筆可能佔好幾行
        val written = AppLog.snapshot().flatMap { it.format().lines() }
        val rows = previousRows(written + listOf("", "不是紀錄檔的格式"))

        assertEquals(4, rows.size)
        assertEquals(listOf("字幕", "字幕", "溫度", ""), rows.map { it.tag })
        assertEquals(listOf(AppLog.Level.INFO, AppLog.Level.ERROR, AppLog.Level.WARN, AppLog.Level.INFO), rows.map { it.level })
        assertEquals("辨識失敗", rows[1].text)
        assertEquals(AppLog.snapshot()[1].detail, rows[1].detail)
        assertTrue(rows[1].detail!!.contains("讀不到檔案"))
        assertEquals("不是紀錄檔的格式", rows[3].text)
        // 編號是負的而且不重複：不會和這一次的撞在一起（清單用它當 key）
        assertTrue(rows.all { it.id < 0 })
        assertEquals(rows.size, rows.map { it.id }.toSet().size)
        // 拆回來再組回去是同一份文字
        assertEquals(written, rows.take(3).flatMap { it.format().lines() })
        assertEquals(listOf("字幕", "溫度"), tagsOf(rows))
    }

    @Test
    fun logSummaryLine() {
        assertEquals("還沒有紀錄", logSummary(0, 0))
        assertEquals("312 行", logSummary(312, 0))
        assertEquals("312 行・2 個錯誤", logSummary(312, 2))
    }

    @Test
    fun twoThousandLinesStayCheap() {
        // 紀錄檔最多 2,000 行：轉成畫面用的樣子、篩選都要在一瞬間做完（不能卡捲動）
        repeat(AppLog.MAX + 100) { AppLog.i(if (it % 3 == 0) "螢幕" else "字幕", "第 $it 行") }
        val t0 = System.nanoTime()
        val rows = currentRows(AppLog.snapshot())
        val shown = filterRows(rows, "螢幕", false)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(AppLog.MAX, rows.size)
        assertTrue(shown.size in 600..700)
        assertTrue("花了 $ms ms", ms < 500)
    }
}
