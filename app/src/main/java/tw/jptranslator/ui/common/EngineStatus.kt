package tw.jptranslator.ui.common

import tw.jptranslator.engine.asr.AsrStatus
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.models.shortModelName

enum class NoticeKind { LOADING, DONE, ERROR }

/**
 * 需要特別提醒使用者的模型狀態（載入中、切換中、剛載入完成、載入失敗）。
 * [since] 是開始載入的時間（毫秒），只有 [NoticeKind.LOADING] 會用到。
 */
data class EngineNotice(val kind: NoticeKind, val title: String, val detail: String, val since: Long = 0)

object EngineNotices {
    /** 「已就緒」的提示顯示多久（毫秒）。 */
    const val DONE_FLASH_MS = 3500L

    /**
     * 依翻譯模型與語音模型的狀態，決定引擎晶片要不要換成醒目的提示。
     * [localInUse] 為 false（只用雲端）時不顯示本機翻譯模型的錯誤。
     * [relevant]：這一頁要用的翻譯模型。別的用法的模型在背景載入（例如影片轉字幕在載它的模型）時不用在這一頁提醒。
     * [standIn]：背景載入期間先拿來翻譯的模型（沒有就是 null）。
     */
    fun of(
        llm: LlmStatus,
        asr: AsrStatus,
        now: Long,
        localInUse: Boolean = true,
        relevant: String? = null,
        standIn: String? = null,
    ): EngineNotice? {
        fun mine(name: String) = relevant == null || name == relevant
        val llmLoading = (llm as? LlmStatus.Loading)?.takeIf { !it.background || mine(it.name) }
        val asrLoading = asr as? AsrStatus.Loading
        return when {
            // 背景載入：這段時間照樣可以翻（用已經載入的模型），所以只是告知
            llmLoading != null && llmLoading.background && asrLoading == null -> EngineNotice(
                NoticeKind.LOADING, "背景載入翻譯模型",
                if (standIn != null) "${shortModelName(llmLoading.name)}・載好前先用 ${shortModelName(standIn)} 翻" else llmLoading.name,
                llmLoading.since,
            )
            llmLoading != null && asrLoading != null -> EngineNotice(
                NoticeKind.LOADING, "載入模型中",
                "翻譯：${llmLoading.name}｜語音：${asrLoading.name}",
                minOf(llmLoading.since, asrLoading.since),
            )
            llmLoading != null -> when (llmLoading.previous) {
                null -> EngineNotice(NoticeKind.LOADING, "載入翻譯模型中", llmLoading.name, llmLoading.since)
                llmLoading.name -> EngineNotice(NoticeKind.LOADING, "重新載入翻譯模型中", llmLoading.name, llmLoading.since)
                else -> EngineNotice(
                    NoticeKind.LOADING, "切換翻譯模型中",
                    "${llmLoading.previous} → ${llmLoading.name}", llmLoading.since,
                )
            }
            asrLoading != null -> EngineNotice(NoticeKind.LOADING, "載入語音模型中", asrLoading.name, asrLoading.since)
            llm is LlmStatus.Error && localInUse && (llm.name == null || mine(llm.name)) ->
                EngineNotice(NoticeKind.ERROR, "翻譯模型載入失敗", llm.message)
            asr is AsrStatus.Error -> EngineNotice(NoticeKind.ERROR, "語音模型載入失敗", asr.message)
            llm is LlmStatus.Ready && justNow(llm.at, now) && mine(llm.name) ->
                EngineNotice(NoticeKind.DONE, "翻譯模型已就緒", "${llm.name}（${seconds(llm.loadMs)}）")
            asr is AsrStatus.Ready && justNow(asr.at, now) ->
                EngineNotice(NoticeKind.DONE, "語音模型已就緒", "${asr.name}（${seconds(asr.loadMs)}）")
            else -> null
        }
    }

    private fun justNow(at: Long, now: Long) = at > 0 && now - at in 0 until DONE_FLASH_MS

    /** 1234 → 「1.2 秒」 */
    fun seconds(ms: Long): String = "${ms / 1000}.${(ms % 1000) / 100} 秒"
}

/**
 * 這次開 App 每個模型載入花了多久（專業模式的引擎面板用：每個模型一列，名稱、運算位置、載入多久、佔多少記憶體）。
 * 引擎只記得「最近載入的那一個」，所以由 AppGraph 觀察載入狀態時一筆一筆記下來。名稱用短名稱（去掉括號裡的說明）。
 */
object EngineLoads {
    private val llm = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val asr = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun noteLlm(name: String, loadMs: Long) {
        llm[shortModelName(name)] = loadMs
    }

    fun noteAsr(name: String, loadMs: Long) {
        asr[shortModelName(name)] = loadMs
    }

    /** 語音模型全部釋放了（刪除模型、改執行緒數之後）：下次用到會重新載入。 */
    fun asrReleased() = asr.clear()

    /** 翻譯模型 [name] 最近一次載入花了幾毫秒；這次開 App 沒載入過是 null。 */
    fun llmMs(name: String): Long? = llm[shortModelName(name)]

    /** 語音模型 [name] 載入花了幾毫秒；還沒載入（或已經釋放）是 null。 */
    fun asrMs(name: String): Long? = asr[shortModelName(name)]

    fun resetForTest() {
        llm.clear()
        asr.clear()
    }
}

/**
 * 引擎面板上一個模型的那一列。[where]：運算位置（「CPU」「NPU」「手機內建」…）。
 * [loaded]：現在在不在記憶體裡（系統提供的引擎、看不出來的是 null，那一段就不寫）；
 * [loadMs]、[memBytes]：載入花多久、佔多少（不知道是 null）。
 * [fallback]：原本要用 NPU、退回 CPU 的原因（沒有退回是 null）。[note]：其他要說的（例如文字辨識最近一次花多久）。
 */
data class EngineRow(
    val name: String,
    val where: String,
    val loaded: Boolean?,
    val loadMs: Long? = null,
    val memBytes: Long? = null,
    val fallback: String? = null,
    val note: String? = null,
) {
    /** 「Hy-MT3 1.8B・CPU」 */
    val headline: String get() = "$name・$where"

    /** 「載入 1.2 秒・佔 1.26 GB」「還沒載入」；[bytes] 是把大小寫成文字的函式。 */
    fun detail(bytes: (Long) -> String): String = listOfNotNull(
        when {
            loaded == null -> null
            !loaded -> "還沒載入"
            loadMs != null -> "載入 ${EngineNotices.seconds(loadMs)}"
            else -> "已載入"
        },
        memBytes?.takeIf { loaded == true && it > 0 }?.let { "佔 ${bytes(it)}" },
        note,
    ).joinToString("・")
}

/**
 * 退回 CPU 的原因（引擎面板、設定 → NPU 加速都用這一句）。
 * [hung]：NPU 這次沒有回應過；[error]：NPU 載入或翻譯失敗時記下的原因；[crashedLastTime]：上次用 NPU 時 App 被關掉。
 * 都沒有就是 null（照計畫在用，或本來就設定成 CPU）。
 */
fun npuFallbackReason(hung: Boolean, error: String?, crashedLastTime: Boolean): String? = when {
    hung -> "NPU 這次沒有回應，這次開 App 都用 CPU（重新開啟 App 會再試）"
    error != null -> "NPU 載入失敗：${error.trim().trimEnd('。', '.')}，這次開 App 都用 CPU"
    crashedLastTime -> "上次用 NPU 時 App 被關閉，這次先用 CPU"
    else -> null
}
