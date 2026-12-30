package tw.jptranslator.ui.models

import tw.jptranslator.App
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSpec

/**
 * 刪掉一個已下載的模型，並把它從記憶體放掉（模型詳情、下載內容的「刪除用不到的」共用）。
 * 先刪檔案再卸載：反過來的話，排隊中的翻譯會在刪除之前又把它載回來。
 * 已經載入的模型在卸載之前還能照常用（檔案的內容要等沒人用了才真的消失）。
 * 指定給它的功能不用改：沒下載的模型會自動跳過，重新下載後又會用它。
 */
internal suspend fun deleteModel(spec: ModelSpec) {
    val g = App.graph
    val file = if (spec.kind == ModelKind.LLM) g.models.primaryFile(spec) else null
    g.models.delete(spec)
    when (spec.kind) {
        ModelKind.ASR -> g.asr.releaseAll()
        ModelKind.LLM -> file?.let { g.llm.unload(it) }
        ModelKind.OCR -> g.ocr.release()
    }
}
