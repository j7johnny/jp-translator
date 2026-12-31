package tw.jptranslator.ui.settings

import tw.jptranslator.core.UiSkin
import tw.jptranslator.core.ThemeMode
import tw.jptranslator.core.NpuCheckState
import tw.jptranslator.core.HeatMode
import tw.jptranslator.core.Settings
import java.util.Locale

/*
 * 設定首頁每一列的第二行：寫「現在的狀態」，不寫功能說明（設計規格 §7 設定清單）。
 * 都是從設定算出來的字，和畫面分開放，測試可以直接用。
 */

/** 翻譯引擎：「本機優先・雲端未設定」。雲端模型的名稱只在專業模式寫（[pro]）；簡易模式寫到哪一家為止。 */
internal fun engineLine(s: Settings, pro: Boolean): String = s.engineMode.label + when {
    !s.cloudReady -> "・雲端未設定"
    pro -> "・雲端：${s.cloudLabel}"
    else -> "・雲端：${s.cloudProvider.shortName}"
}

/** 語言與用語：「台灣用語：開・名詞表 2 份」。[glossaries]：名詞表有幾份；[active]：其中開著的。 */
internal fun languageLine(s: Settings, glossaries: Int, active: Int): String =
    "台灣用語：${onOff(s.forceTaiwanChinese)}・" + when {
        glossaries == 0 -> "沒有名詞表"
        active == glossaries -> "名詞表 $glossaries 份"
        else -> "名詞表 $glossaries 份（使用 $active 份）"
    }

/** 朗讀：「自動朗讀：開・語速 1.0×」。 */
internal fun speechLine(s: Settings): String = "自動朗讀：${onOff(s.autoSpeak)}・語速 ${rate(s.speechRate)}"

/** 語速的寫法：「1.0×」。固定用小數點（有些地區的格式會寫成逗號）。 */
internal fun rate(v: Float): String = String.format(Locale.US, "%.1f×", v)

/** 外觀：「跟隨系統・跟隨系統色彩」。用包裝的時候不跟隨系統色彩；只有淺色的包裝就寫淺色。 */
internal fun appearanceLine(s: Settings): String =
    (if (s.skin.hasDark) s.themeMode else ThemeMode.LIGHT).label + if (s.dynamicColor && s.skin == UiSkin.PLAIN) "・跟隨系統色彩" else ""

/** 效能：「執行緒 6・同時翻 4 句・過熱提醒：開」；簡易模式不說「執行緒」：「用 6 個核心・一次翻 4 句・變熱提醒：開」。 */
internal fun performanceLine(s: Settings): String =
    if (s.proMode) {
        "執行緒 ${s.llmThreads}・同時翻 ${s.llmParallel} 句・過熱提醒：${onOff(s.heatReminder)}" + (if (s.heatMode == HeatMode.STANDARD) "" else "・溫度：${s.heatMode.label}")
    } else {
        "用 ${s.llmThreads} 個核心・一次翻 ${s.llmParallel} 句・變熱提醒：${onOff(s.heatReminder)}" + (if (s.heatMode == HeatMode.RELAXED) "・允許更熱" else "")
    }

/**
 * 「幾條執行緒、同時翻幾句」這一組設定怎麼寫（測速的每一列、建議的組合）。
 * 簡易模式不出現「執行緒」這類工程用語，說成用幾個處理器核心、一次翻幾句。
 */
internal fun comboWords(threads: Int, parallel: Int, pro: Boolean): String =
    if (pro) "執行緒 $threads・同時 $parallel 句" else "$threads 個核心・一次 $parallel 句"

/**
 * NPU 加速：永遠寫現在的狀態（設計規格 S10 的引導）。
 * [maybeSupported]：這支手機有可能支援（有 NPU 執行環境、是支援的晶片廠）；不可能支援的不用等檢測就寫「不支援」。
 */
internal fun npuLine(s: Settings, maybeSupported: Boolean): String = when (s.npuCheck) {
    NpuCheckState.NONE -> if (maybeSupported) "還沒檢測" else "這支手機不支援"
    NpuCheckState.UNSUPPORTED -> "這支手機不支援"
    NpuCheckState.FAILED -> "檢測沒有通過"
    NpuCheckState.INTERRUPTED -> "上次檢測中斷，可以再試一次"
    NpuCheckState.PASSED, NpuCheckState.SLOWER, NpuCheckState.PARTIAL -> when {
        // 只有一部分通過：開著時說清楚用在哪幾個功能
        s.npuEnabled && !s.npuVisionOk && s.npuSpeechOk -> "已開啟（翻譯、字幕）"
        s.npuEnabled && s.npuVisionOk && !s.npuSpeechOk -> "已開啟（相機、螢幕）"
        s.npuEnabled -> "已開啟"
        s.npuCheck == NpuCheckState.SLOWER -> "已通過檢測，未開啟（沒有比較快）"
        // 檢測說開了會比較快、卻還沒開：在設定首頁就提醒
        s.npuCheck == NpuCheckState.PASSED -> "已通過檢測，開了會比較快"
        s.npuCheck == NpuCheckState.PARTIAL -> "一部分通過檢測，未開啟"
        else -> "已通過檢測，未開啟"
    }
}

/** 診斷與實驗：簡易模式沒有狀態可寫，寫裡面有什麼；專業模式寫除錯資訊和紀錄檔現在的設定。 */
internal fun diagnosticsLine(s: Settings): String = when {
    !s.proMode -> "測速、自我測試、實驗功能"
    else -> (if (s.debugOverlay) "各頁顯示除錯資訊" else "各頁不顯示除錯資訊") + if (s.logText) "・紀錄檔含原文和譯文" else ""
}

/** 專業模式的「各功能使用的模型」：有沒有另外指定。 */
internal fun pinnedLine(s: Settings): String {
    val n = s.modeModels.size + s.modeDevices.size
    return if (n == 0) "全部照「${s.pack.label}」組合" else "另外指定了 $n 項，其餘照「${s.pack.label}」組合"
}

/** 記住翻過的句子，跨次保留時：「已經記住 1,284 句」。 */
internal fun keptTitle(count: Int): String = "已經記住 ${String.format(Locale.US, "%,d", count)} 句"

/** 「0.5 MB・最多 5,000 句，滿了丟掉最久沒用到的」。很小的檔案用 KB，免得寫成 0.0 MB。 */
internal fun keptBody(bytes: Long, max: Int): String {
    val size = when {
        bytes >= 100L shl 10 -> String.format(Locale.US, "%.1f MB", bytes / (1L shl 20).toDouble())
        bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes / (1L shl 10).toDouble())
        else -> "$bytes B"
    }
    return if (max > 0) "$size・最多 ${String.format(Locale.US, "%,d", max)} 句，滿了丟掉最久沒用到的" else size
}

private fun onOff(b: Boolean) = if (b) "開" else "關"
