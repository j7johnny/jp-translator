package tw.jptranslator.engine.llm

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.models.Sampling
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** 本地 LLM 的狀態，給 UI 顯示用。 */
sealed interface LlmStatus {
    data object Idle : LlmStatus

    /**
     * 正在載入 [name]。[previous] 是原本在記憶體裡的模型：
     * null = 原本沒有載入任何模型；和 [name] 相同 = 同一個模型因為設定改變而重新載入；
     * 其他 = 從 [previous] 切換過來。[since] 是開始的時間（毫秒）。
     */
    data class Loading(val name: String, val previous: String? = null, val since: Long = 0) : LlmStatus

    /** [loadMs] 是載入花的時間，[at] 是載入完成的時間（毫秒）。 */
    data class Ready(val name: String, val info: String, val loadMs: Long = 0, val at: Long = 0) : LlmStatus
    data class Error(val message: String) : LlmStatus
}

class LlmException(message: String) : Exception(message)

/**
 * 包裝 llama.cpp：一次只載入一個模型，所有呼叫都排在同一條執行緒上依序執行
 * （對話、相機、字幕同時要翻譯時會自動排隊）。
 */
class LocalLlm(private val context: Context) {

    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        // 不用最高優先權：llama.cpp 的工作執行緒會繼承，並在 token 之間忙等，會搶走畫面與收音的 CPU
        Thread(r, "local-llm")
    }.asCoroutineDispatcher()

    private var handle = 0L
    private val cancelLock = Any()
    private var loadedKey: String? = null
    private var loadedName = ""

    private val _status = MutableStateFlow<LlmStatus>(LlmStatus.Idle)
    val status: StateFlow<LlmStatus> = _status.asStateFlow()

    private fun ensureNative() {
        LlamaNative.init(
            context.applicationInfo.nativeLibraryDir,
            CrashReporter.nativeAbortFile(context).path,
        )
    }

    /** 確認指定的模型已載入；換模型或改了設定時會先卸載舊的。 */
    suspend fun ensureLoaded(file: File, displayName: String, nCtx: Int, nThreads: Int) = withContext(dispatcher) {
        val key = "${file.path}|$nCtx|$nThreads"
        if (handle != 0L && loadedKey == key) return@withContext
        ensureNative()
        // 先公布「載入中／切換中」再卸載舊模型：釋放幾 GB 的記憶體也要時間，這段期間畫面上就要看得到
        val t0 = System.currentTimeMillis()
        _status.value = LlmStatus.Loading(displayName, loadedName.takeIf { handle != 0L }, t0)
        if (handle != 0L) {
            LlamaNative.nativeFree(handle)
            handle = 0L
            loadedKey = null
        }
        if (!file.exists()) {
            _status.value = LlmStatus.Error("找不到模型檔：${file.name}")
            throw LlmException("找不到模型檔：${file.name}")
        }
        val h = NativeGuard.step("llm", "載入翻譯模型 $displayName") {
            LlamaNative.nativeLoad(file.path, nCtx, nThreads)
        }
        if (h == 0L) {
            _status.value = LlmStatus.Error("無法載入 $displayName")
            throw LlmException("無法載入模型 $displayName（檔案可能損毀，或格式不支援）")
        }
        handle = h
        loadedKey = key
        loadedName = displayName
        val info = LlamaNative.nativeModelInfo(h)?.toString(Charsets.UTF_8).orEmpty()
        val now = System.currentTimeMillis()
        Log.i(TAG, "載入 $displayName 花了 ${now - t0} ms：$info")
        _status.value = LlmStatus.Ready(displayName, info, now - t0, now)
    }

    suspend fun unload() = withContext(dispatcher) { unloadLocked() }

    private fun unloadLocked() {
        if (handle != 0L) {
            LlamaNative.nativeFree(handle)
            handle = 0L
            loadedKey = null
            _status.value = LlmStatus.Idle
        }
    }

    /** 用模型內建的 chat template 組成提示；模型沒有模板時回傳 null。 */
    suspend fun applyTemplate(system: String?, user: String): String? = withContext(dispatcher) {
        check(handle != 0L) { "模型尚未載入" }
        if (!LlamaNative.nativeHasChatTemplate(handle)) return@withContext null
        LlamaNative.nativeApplyTemplate(handle, system?.toByteArray(), user.toByteArray(), false)
            ?.toString(Charsets.UTF_8)
    }

    /**
     * 產生文字。[onText] 會收到目前為止的完整輸出（不是增量），在 LLM 執行緒上呼叫。
     * [stop] 回傳 true 時提早結束（例如偵測到模型開始輸出多餘的說明）。
     */
    suspend fun generate(
        prompt: String,
        sampling: Sampling,
        maxTokens: Int,
        onText: (String) -> Unit = {},
        stop: (String) -> Boolean = { false },
    ): String = withContext(dispatcher) {
        val h = handle
        if (h == 0L) throw LlmException("模型尚未載入")
        coroutineScope {
            val job = coroutineContext[Job]
            // 協程被取消時（使用者換頁、開始下一句），通知原生端停止。
            // 原生呼叫會佔住這條執行緒，所以用另一個子協程等待取消。
            // finished 與 nativeCancel 用同一把鎖：產生結束後就不會再對這個 handle 呼叫取消
            // （否則可能在模型被釋放之後才寫入，或誤取消下一句）
            val finished = AtomicBoolean(false)
            val watcher = launch(Dispatchers.Default) {
                try {
                    awaitCancellation()
                } finally {
                    synchronized(cancelLock) {
                        if (!finished.get()) LlamaNative.nativeCancel(h)
                    }
                }
            }
            try {
                runGenerate(h, prompt, sampling, maxTokens, job, onText, stop)
            } finally {
                synchronized(cancelLock) { finished.set(true) }
                watcher.cancel()
            }
        }
    }

    private fun runGenerate(
        h: Long,
        prompt: String,
        sampling: Sampling,
        maxTokens: Int,
        job: Job?,
        onText: (String) -> Unit,
        stop: (String) -> Boolean,
    ): String {
        val bytes = ByteArrayOutputStream()
        val t0 = System.nanoTime()
        val n = NativeGuard.step("llm", "用 $loadedName 翻譯") {
            LlamaNative.nativeGenerate(
                h, prompt.toByteArray(), maxTokens,
                sampling.temperature, sampling.topK, sampling.topP, sampling.minP, sampling.repeatPenalty,
            ) { piece ->
                bytes.write(piece)
                val text = decodeComplete(bytes.toByteArray())
                onText(text)
                job?.isActive != false && !stop(text)
            }
        }
        when {
            n == LlamaNative.ERR_CANCELLED -> throw CancellationException("已取消")
            n == LlamaNative.ERR_PROMPT_TOO_LONG -> throw LlmException("內容太長，請分段翻譯")
            n < 0 -> throw LlmException("本地模型產生失敗（錯誤碼 $n）")
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        if (n > 0) Log.d(TAG, "產生 $n tokens，$ms ms（${n * 1000 / ms.coerceAtLeast(1)} tok/s）")
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }

    fun systemInfo(): String = runCatching {
        ensureNative()
        LlamaNative.nativeSystemInfo().toString(Charsets.UTF_8)
    }.getOrDefault("")

    companion object {
        private const val TAG = "LocalLlm"

        /** 只解碼完整的 UTF-8 字元，最後半個字元留到下一次。 */
        internal fun decodeComplete(bytes: ByteArray): String {
            var end = bytes.size
            // 從尾端往回找最後一個字元的起點，檢查它是否完整
            var i = end - 1
            var back = 0
            while (i >= 0 && back < 4 && (bytes[i].toInt() and 0xC0) == 0x80) {
                i--
                back++
            }
            if (i >= 0) {
                val lead = bytes[i].toInt() and 0xFF
                val need = when {
                    lead < 0x80 -> 1
                    lead shr 5 == 0x6 -> 2
                    lead shr 4 == 0xE -> 3
                    lead shr 3 == 0x1E -> 4
                    else -> 1
                }
                if (end - i < need) end = i
            }
            return String(bytes, 0, end, Charsets.UTF_8)
        }
    }
}
