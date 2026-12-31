package tw.jptranslator.models

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import tw.jptranslator.engine.llm.QairtBundle
import java.io.File
import java.io.IOException
import java.io.InputStream

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 編譯版模型（見 [QairtBundle]），不是 GGUF：只能放 NPU，也只有測試會用到。 */
val ModelSpec.isQairt: Boolean get() = files.firstOrNull()?.path == QairtBundle.CONFIG

/**
 * 自己匯入的編譯版模型。和一般的翻譯模型分開管理：不會出現在模型庫，也不會被任何功能自動選到。
 * 放在同一個模型資料夾（[root]）裡，資料夾名稱就是 id，所以 ModelManager.primaryFile 找得到。
 */
class QairtStore(private val root: File, private val freeBytes: () -> Long) {
    /** [progress]：正在匯入，做到幾成（不知道總共多大時是 0）；null 是沒有在匯入。 */
    data class State(val installed: List<ModelSpec> = emptyList(), val progress: Float? = null)

    private val _state = MutableStateFlow(State(scan()))
    val state: StateFlow<State> = _state.asStateFlow()
    val installed: List<ModelSpec> get() = _state.value.installed

    init {
        // 上次匯入到一半 App 被關掉留下來的
        root.listFiles().orEmpty().filter { it.name.startsWith(PREFIX) && it.name.endsWith(PART) }.forEach { it.deleteRecursively() }
    }

    private fun scan(): List<ModelSpec> = root.listFiles().orEmpty()
        .filter { it.isDirectory && it.name.startsWith(PREFIX) && !it.name.endsWith(PART) }
        .mapNotNull { d -> runCatching { spec(d) }.getOrNull() }.sortedBy { it.id }

    private fun spec(dir: File): ModelSpec {
        val info = QairtBundle.read(dir)
        val files = dir.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name != QairtBundle.CONFIG }
        return ModelSpec(
            id = dir.name,
            kind = ModelKind.LLM,
            name = "$NAME ${info.modelId}",
            description = "QAIRT ${info.qairt.ifEmpty { "版本不明" }}・內容長度 ${info.nCtx}",
            files = files.map { ModelFile(it.name, "", it.length()) },
            promptStyle = ModelCatalog.guessPromptStyle(info.modelId),
            custom = true,
        )
    }

    /** 匯入 zip。[size]：zip 多大（不知道是 -1）；[active] 變成 false 就停。失敗時不留下任何檔案，原本同名的也還在。 */
    fun importZip(input: InputStream, size: Long, active: () -> Boolean): ModelSpec {
        if (size > 0 && size + SPARE > freeBytes()) throw IOException("儲存空間不足：需要 ${ModelManager.formatBytes(size + SPARE)}")
        if (!_state.compareAndSet(_state.value.copy(progress = null), _state.value.copy(progress = 0f))) throw IOException("正在匯入另一個模型")
        val part = File(root, "$PREFIX$PART")
        try {
            part.deleteRecursively()
            if (!part.mkdirs()) throw IOException("無法建立資料夾")
            var shown = 0L
            val info = QairtBundle.unzip(input, part) { n ->
                if (!active()) throw IOException("已停止匯入")
                if (size > 0 && n - shown >= STEP) {
                    shown = n
                    _state.update { it.copy(progress = (n.toFloat() / size).coerceIn(0f, 1f)) }
                }
            }
            val dir = File(root, PREFIX + info.modelId.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").take(60))
            dir.deleteRecursively()
            if (!part.renameTo(dir)) throw IOException("無法儲存模型")
            return spec(dir)
        } finally {
            part.deleteRecursively()
            _state.value = State(scan())
        }
    }

    fun delete(id: String) {
        installed.firstOrNull { it.id == id } ?: return
        File(root, id).deleteRecursively()
        _state.update { it.copy(installed = scan()) }
    }

    companion object {
        /** 顯示的名稱都從這裡開始；當機紀錄靠它認出是測試用的模型（見 AppGraph.avoidNpu）。 */
        const val NAME = "編譯版"
        private const val PREFIX = "qairt-"
        private const val PART = ".part"
        private const val SPARE = 300_000_000L
        private const val STEP = 16_000_000L
    }
}
