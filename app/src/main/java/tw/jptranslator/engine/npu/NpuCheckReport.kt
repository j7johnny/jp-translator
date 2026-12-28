package tw.jptranslator.engine.npu

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tw.jptranslator.core.NpuCheckState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * NPU 檢測的五個項目（設計規格 S10 的表），照順序跑。
 * [number] 會寫進「正在跑第幾項」的記號和報告裡，不要改。[does] 是「檢測會做什麼」清單上的那一行。
 */
@Serializable
enum class NpuItem(val number: Int, val title: String, val does: String) {
    CHIP(1, "晶片與驅動", "確認晶片和驅動程式"),
    LOAD(2, "載入", "把翻譯模型放到 NPU 上"),
    TRANSLATE(3, "只翻譯", "只翻譯：8 句固定的句子"),
    VISION(4, "看圖", "看圖：文字辨識用 CPU、翻譯用 NPU"),
    SPEECH(5, "聽聲音", "聽聲音：語音辨識用 CPU、翻譯用 NPU"),
    ;

    /** 結果卡片上的標題：4、5 把實際的搭配寫出來。 */
    val heading: String
        get() = when (this) {
            TRANSLATE -> "只翻譯（8 句）"
            VISION -> "看圖：辨識 CPU → 翻譯 NPU"
            SPEECH -> "聽聲音：辨識 CPU → 翻譯 NPU"
            else -> title
        }

    /** 這一項管的是哪些功能（部分通過時要寫清楚）；1～3 不對應單一功能。 */
    val features: String
        get() = when (this) {
            VISION -> "相機、螢幕"
            SPEECH -> "翻譯頁、字幕、影片"
            else -> ""
        }

    companion object {
        /** 所有項目都跑完之後「把模型放回原位」那一步的編號（只會出現在「檢測到哪裡被關掉」）。 */
        const val CLEANUP = 6

        fun of(number: Int): NpuItem? = entries.firstOrNull { it.number == number }

        /** 被關掉時正在做的事：「第 4 項「看圖」」「收尾」；記號讀不出來時是「不確定是哪一項」。 */
        fun where(number: Int): String = of(number)?.let { "第 ${it.number} 項「${it.title}」" }
            ?: if (number == CLEANUP) "收尾（把模型放回原位）" else "不確定是哪一項"
    }
}

@Serializable
enum class NpuItemStatus(val label: String) {
    WAITING("等待"),
    RUNNING("進行中"),
    PASSED("通過"),
    FAILED("沒過"),
    SKIPPED("略過"),
}

/**
 * 一個項目的結果。
 * [note]：給所有人看的一句話（沒過的原因、略過的原因），不能有模型名稱和工程用語。
 * [detail]：原始輸出，一行一行（辨識出的字、譯文、時間、程式回報的錯誤）；只有專業模式看得到、可以複製。
 * [npuMs]／[cpuMs]：同一件事在 NPU 和 CPU 上各花多久（畫兩條長條用）；沒量到是 0。
 */
@Serializable
data class NpuItemResult(
    val item: NpuItem,
    val status: NpuItemStatus = NpuItemStatus.WAITING,
    val note: String = "",
    val npuMs: Long = 0,
    val cpuMs: Long = 0,
    val detail: List<String> = emptyList(),
) {
    /** 兩邊都量到了，可以畫長條。 */
    val compared: Boolean get() = npuMs > 0 && cpuMs > 0
}

/**
 * 一次檢測的結果：存成 JSON 放在 `settings.npuCheckReport`，NPU 加速那一頁照它畫。
 * 實際放行的判斷不看這裡，看 `settings.npuCheck`、`npuVisionOk`、`npuSpeechOk`（三者由同一次檢測一起寫進去）。
 */
@Serializable
data class NpuCheckReport(
    /** 什麼時候做的（System.currentTimeMillis）。 */
    val at: Long = 0,
    /** 哪一版 App 做的。 */
    val version: String = "",
    /** 晶片的名稱（例如「QTI SM8750」）。 */
    val chip: String = "",
    val state: NpuCheckState = NpuCheckState.NONE,
    val items: List<NpuItemResult> = emptyList(),
    /** [NpuCheckState.INTERRUPTED]：App 被關掉時正在跑第幾項（[NpuItem.number]，或 [NpuItem.CLEANUP]）。 */
    val interruptedAt: Int = 0,
) {
    fun result(item: NpuItem): NpuItemResult? = items.firstOrNull { it.item == item }

    fun encode(): String = JSON.encodeToString(serializer(), this)

    /** 可以複製給開發者看的全文。 */
    fun text(appName: String): String = buildString {
        appendLine("$appName NPU 檢測 v$version")
        appendLine("${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(at))}・晶片：${chip.ifBlank { "不明" }}")
        appendLine("結果：${state.label}")
        if (state == NpuCheckState.INTERRUPTED) appendLine("App 被關掉時正在做：${NpuItem.where(interruptedAt)}")
        for (r in items) {
            append("\n【${r.item.number}. ${r.item.heading}】${r.status.label}")
            if (r.note.isNotBlank()) append("：${r.note}")
            if (r.compared) append("（NPU ${NpuJudge.seconds(r.npuMs)}／CPU ${NpuJudge.seconds(r.cpuMs)}）")
            append('\n')
            r.detail.forEach { append("  ").append(it).append('\n') }
        }
    }.trimEnd()

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        /** 讀不懂（空的、以後的版本改了格式）就是 null：當作沒有結果可以畫。 */
        fun decode(json: String): NpuCheckReport? =
            if (json.isBlank()) null else runCatching { JSON.decodeFromString(serializer(), json) }.getOrNull()
    }
}
