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
