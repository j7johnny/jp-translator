package tw.jptranslator.ui.screen

import java.util.Locale
import tw.jptranslator.core.BubbleSize
import tw.jptranslator.core.BubbleTuck
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.service.ScreenTranslateBus

/*
 * 螢幕頁不碰 Android 的判斷和文字：現在是哪一種狀態、狀態卡和速度面板上的字。
 * 畫面（ScreenPage.kt、ScreenPanels.kt）只負責把這裡算好的東西排出來。
 */

/** 按了「開始」之後、服務真的跑起來之前，停在哪一步。 */
internal enum class StartStep {
    IDLE,

    /** 系統正在問要不要讓這個 App 擷取螢幕。 */
    ASKING,

    /** 已經請服務啟動，還在等結果（通常不到一秒）。 */
    STARTING,
}

/** 螢幕頁狀態卡要顯示的那一種狀態。 */
internal enum class ScreenPhase { IDLE, ASKING, STARTING, RUNNING, PAUSED, TROUBLE }

/** 即時翻譯暫停中（使用者自己暫停，或手機太熱）。 */
internal fun screenPaused(running: Boolean, status: String): Boolean = running && status.startsWith("即時翻譯已暫停")

/**
 * 服務回報的狀態不是平常那幾句，就是出了問題：回傳那一句話，沒問題是 null。
 * 沒在執行時還留著的狀態文字，一定是「為什麼沒開始」或「為什麼被停掉」（正常結束時服務會清掉）。
 */
internal fun screenProblem(running: Boolean, status: String): String? {
    if (status.isBlank() || screenPaused(running, status)) return null
    val usual = status.startsWith("按住") || status.startsWith("點一下") || status.startsWith("即時翻譯中")
    return if (running && usual) null else status
}

/** 是被系統停掉的（鎖定螢幕、開始了別的螢幕擷取）：不是錯誤，提醒再開始一次就好。 */
internal fun stoppedBySystem(status: String): Boolean = status.startsWith("螢幕翻譯已停止")

internal fun screenPhase(running: Boolean, status: String, step: StartStep): ScreenPhase = when {
    screenPaused(running, status) -> ScreenPhase.PAUSED
    running && screenProblem(running, status) != null -> ScreenPhase.TROUBLE
    running -> ScreenPhase.RUNNING
    step == StartStep.ASKING -> ScreenPhase.ASKING
    step == StartStep.STARTING -> ScreenPhase.STARTING
    else -> ScreenPhase.IDLE
}

/** 還沒開始時的一句話：這個功能做什麼（依翻譯方式，浮動按鈕的用法不一樣）。 */
internal fun screenIntro(mode: ScreenMode): String = "在其他 App 上面放一顆浮動按鈕，" + when (mode) {
    ScreenMode.LIVE -> "畫面上的字會自動翻譯。"
    ScreenMode.TAP -> "點它就翻譯畫面上的字。"
    ScreenMode.HOLD -> "按住它就翻譯畫面上的字。"
    ScreenMode.TAP_HOLD -> "點它或按住它就翻譯畫面上的字。"
}

/** 執行中狀態卡最重要的一句：現在的翻譯方式、已經翻了幾次。 */
internal fun runningTitle(mode: ScreenMode, rounds: Int): String =
    if (rounds > 0) "${mode.label}・已翻 $rounds 次" else "${mode.label}・切到其他 App 就能翻譯"

/** 這種翻譯方式適合什麼時候用（接在名稱後面）。 */
internal val ScreenMode.suits: String
    get() = when (this) {
        ScreenMode.LIVE -> "適合網頁、漫畫、文章"
        ScreenMode.TAP -> "適合聊天、選單，也比較省電"
        ScreenMode.HOLD -> "適合遊戲、影片"
        ScreenMode.TAP_HOLD -> "適合有時想看一眼、有時想停下來慢慢看"
    }

/** 「浮動按鈕外觀」那一列第二行：現在選的樣子（「中・吃進一點」）。 */
internal fun lookSummary(size: BubbleSize, tuck: BubbleTuck): String = "${size.label}・${tuck.label}"

/**
 * 試用的浮動按鈕被點了（[hold]：按住了）：試用時不會翻譯，說明真的開始之後這個動作會做什麼。
 * 在某種翻譯方式下沒有作用的動作回傳 null（什麼都不說）。
 */
internal fun trialMessage(mode: ScreenMode, hold: Boolean): String? {
    val what = when {
        hold -> if (mode.holds) "按住會暫停畫面並翻譯，放開就收起來" else null
        mode == ScreenMode.LIVE -> "點一下是暫停、再點一下繼續"
        mode.taps -> "點一下會翻譯目前的畫面"
        else -> null
    } ?: return null
    return "試用中，不會翻譯。開始螢幕翻譯之後，$what。"
}

private fun seconds(ms: Long): String = String.format(Locale.US, "%.1f 秒", ms / 1000.0)

/** 最近一輪翻譯的一句話摘要（「14 句 3.9 秒」）；還沒翻過是 null。 */
internal fun speedSummary(timing: ScreenTranslateBus.Timing): String? =
    if (timing.translated > 0) "${timing.translated} 句 ${seconds(timing.totalMs)}" else null

/**
 * 「翻譯速度」面板的每一列（標題、內容）：最近一次看畫面、辨識、翻譯、疊圖各花多久，
 * 是哪個模型在哪裡算、有沒有退回 CPU，新翻和拿紀錄各幾句。還沒有的項目不列。
 * [localModel]：本機模型現在的速度（已經排成一句話），沒有就不列。
 */
internal fun speedLines(t: ScreenTranslateBus.Timing, localModel: String? = null): List<Pair<String, String>> = buildList {
    if (t.ocrMs > 0) {
        // 點一下、按住翻譯不用等畫面停下來，沒有這一步
        if (t.lookMs > 0) add("看一次畫面" to "${t.lookMs} 毫秒")
        val engine = when {
            t.ocrEngine.isBlank() -> ""
            t.detMs > 0 || t.recMs > 0 -> "・${t.ocrEngine}：找字 ${t.detMs}、讀字 ${t.recMs} 毫秒"
            else -> "・${t.ocrEngine}"
        }
        add("文字辨識" to "${t.ocrMs} 毫秒（${t.blocks} 塊文字$engine）")
    }
    if (t.translated > 0) {
        add("翻譯" to "第一句 ${seconds(t.firstMs)}，${t.translated} 句共 ${seconds(t.totalMs)}")
    }
    if (t.model.isNotBlank()) {
        add("翻譯模型" to t.model)
        add("運算位置" to (t.device ?: "不在這支手機上算（雲端，或直接拿紀錄）"))
        // 本來要用 NPU、結果在 CPU 上算：寫出原因
        if (t.device != null) add("退回 CPU" to (t.fellBack?.let { "有：$it" } ?: "沒有"))
    }
    if (t.drawMs > 0) add("疊圖" to "${t.drawMs} 毫秒")
    if (t.rounds > 0) {
        add("這一輪" to t.round.label())
        add("開始以來" to "${t.total.label()}（翻了 ${t.rounds} 輪）")
    }
    if (localModel != null) add("本機模型" to localModel)
}

/** 速度面板「複製」出去的文字。 */
internal fun speedReport(appName: String, lines: List<Pair<String, String>>, parallel: Int, threads: Int): String =
    "$appName 螢幕翻譯速度\n" + lines.joinToString("\n") { "${it.first}：${it.second}" } + "\n同時翻 $parallel 句・執行緒 $threads"
