package tw.jptranslator.service

import tw.jptranslator.core.ScreenMode
import tw.jptranslator.engine.translate.TranslationInfo

/**
 * 螢幕翻譯「找問題用的資訊」的文字（設計規格 S14）：浮在別的 App 上的那一行、紀錄檔裡每一輪的一行。
 * 只是把 [ScreenTranslateBus.Timing] 排成字，不碰 Android，可以直接測。
 * 要不要顯示（專業模式、有沒有打開）由用它的地方決定。
 */
internal object ScreenDebug {

    private fun seconds(ms: Long) = TranslationInfo.seconds(ms)

    /** 「Hy-MT3 1.8B・CPU」「Hy-MT3 1.8B・NPU→CPU」；還不知道是誰翻的就是空的。 */
    fun where(t: ScreenTranslateBus.Timing): String =
        if (t.model.isBlank()) "" else TranslationInfo(t.model, t.device, t.fellBack).where

    /** 辨識：「PP-OCRv6 漫畫版・CPU 212ms（找字 80＋讀字 130）」。還沒辨識過是 null。 */
    fun ocr(t: ScreenTranslateBus.Timing): String? {
        if (t.ocrMs <= 0) return null
        return buildString {
            append(t.ocrEngine.ifBlank { "辨識" }).append(' ').append(t.ocrMs).append("ms")
            if (t.detMs > 0 || t.recMs > 0) append("（找字 ").append(t.detMs).append("＋讀字 ").append(t.recMs).append('）')
        }
    }

    /** 翻譯：「Hy-MT3 1.8B・CPU 第一句 0.64s・14 句 3.90s」。還沒翻過是 null。 */
    fun translation(t: ScreenTranslateBus.Timing): String? {
        if (t.translated <= 0) return null
        return "${where(t).ifBlank { "翻譯" }} 第一句 ${seconds(t.firstMs)}・${t.translated} 句 ${seconds(t.totalMs)}"
    }

    /** 疊圖：「疊圖 12ms」。還沒疊過是 null。 */
    fun draw(t: ScreenTranslateBus.Timing): String? = if (t.drawMs > 0) "疊圖 ${t.drawMs}ms" else null

    /**
     * 浮在別的 App 上、貼在螢幕最上緣的那一行（和相機那一塊同樣的內容）：
     * 辨識引擎與時間｜翻譯模型・運算位置・時間｜疊圖時間｜這一輪新翻、拿紀錄各幾句。
     */
    fun line(t: ScreenTranslateBus.Timing): String {
        val parts = listOfNotNull(ocr(t), translation(t), draw(t), if (t.rounds > 0) t.round.label() else null)
        return if (parts.isEmpty()) "還沒有資料，翻過一次畫面就會顯示" else parts.joinToString("｜")
    }

    /**
     * 紀錄檔裡每一輪翻譯的一行：看畫面、辨識、翻譯、疊圖各多久，幾塊，新翻幾句。
     * 退回 CPU 時最後多寫原因。裡面沒有原文和譯文。
     */
    fun roundLog(mode: ScreenMode, t: ScreenTranslateBus.Timing): String = buildString {
        append(mode.label).append("・第 ").append(t.rounds).append(" 輪")
        append("｜看畫面 ").append(t.lookMs).append("ms")
        append("｜辨識 ").append(t.ocrMs).append("ms・").append(t.blocks).append(" 塊")
        if (t.ocrEngine.isNotBlank()) append('（').append(t.ocrEngine).append('）')
        append("｜翻譯 ").append(t.translated).append(" 句・第一句 ").append(seconds(t.firstMs)).append("・共 ").append(seconds(t.totalMs))
        where(t).takeIf { it.isNotBlank() }?.let { append('（').append(it).append('）') }
        append("｜疊圖 ").append(t.drawMs).append("ms")
        append('｜').append(t.round.label())
        t.fellBack?.let { append("｜NPU→CPU：").append(it) }
    }
}
