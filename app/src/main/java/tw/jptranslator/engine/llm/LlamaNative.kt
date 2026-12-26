package tw.jptranslator.engine.llm

/** llama.cpp 的 JNI 介面（實作在 src/main/cpp/llama_jni.cpp）。 */
object LlamaNative {

    /** [nativeRun] 向 Kotlin 要請求、回報結果用的介面；都在呼叫 nativeRun 的那條執行緒上被呼叫。 */
    interface RunCallback {
        /**
         * 第 [slot] 格空了：回傳下一個請求的提示（UTF-8），沒有請求就回傳 null。
         * 回傳前要把這一格的參數填進 params 的 [slot * PARAMS_PER_SLOT] 起的位置。
         */
        fun next(slot: Int): ByteArray?

        /** 第 [slot] 格產生了一段文字；回傳 false 代表這個請求到此為止。 */
        fun onToken(slot: Int, bytes: ByteArray): Boolean

        /** 第 [slot] 格結束：[status] >= 0 是產生的 token 數，負數是錯誤碼。 */
        fun onDone(slot: Int, status: Int)
    }

    @Volatile
    private var initialized = false

    @Synchronized
    fun init(nativeLibDir: String, abortFile: String, cacheDir: String) {
        if (initialized) return
        // 載入失敗是 Error（UnsatisfiedLinkError），一般的 catch (Exception) 接不到，會讓 App 閃退
        try {
            System.loadLibrary("llama-jni")
        } catch (t: Throwable) {
            throw IllegalStateException("無法載入本地翻譯引擎（${t.message}）", t)
        }
        nativeInit(nativeLibDir, abortFile, cacheDir)
        initialized = true
    }

    /**
     * [abortFile]：llama.cpp 中止（GGML_ASSERT）前把原因寫進這個檔案，下次啟動時顯示。
     * [cacheDir]：GPU 後端把編譯好的運算核心存在這裡，下次不用重編。
     */
    external fun nativeInit(nativeLibDir: String, abortFile: String, cacheDir: String)
    external fun nativeSystemInfo(): ByteArray

    /**
     * GenieX 等 NPU 回覆時要空轉（true，佔滿一顆核心）還是睡著等（false）；正在等的也馬上生效。
     * 回傳原本的值（1／0）；GenieX 還沒載入、或這一版沒有這個開關時回傳 -1。
     */
    external fun nativeNpuBusyWait(on: Boolean): Int

    /** GenieX 內附的那份 llama.cpp 中止時，也把原因寫進 [abortFile]。GenieX 還沒載入時回傳 false。 */
    external fun nativeNpuWatchAbort(abortFile: String): Boolean

    /** 可以用的 GPU 等運算裝置，一行一個「名稱\t說明」；沒有就是空的。 */
    external fun nativeDevices(): ByteArray

    /** [nSlots]：同時可以跑幾個請求（1–[MAX_SLOTS]）；[nGpuLayers]：放到 GPU 的層數，0 = 只用 CPU。 */
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int, nSlots: Int, nGpuLayers: Int): Long
    external fun nativeFree(handle: Long)

    /** 換執行緒數（不用重新載入）。不能在 [nativeRun] 進行中呼叫。 */
    external fun nativeSetThreads(handle: Long, nThreads: Int, nThreadsBatch: Int)

    /** 效能提示（ADPF）與固定的執行緒池，見 llama_jni.cpp。不能在 [nativeRun] 進行中呼叫，下一次執行時生效。 */
    external fun nativeSetPerfHint(handle: Long, on: Boolean)
    external fun nativePerfHintInfo(handle: Long): ByteArray?
    external fun nativeModelInfo(handle: Long): ByteArray?
    external fun nativeHasChatTemplate(handle: Long): Boolean
    // 文字一律用 UTF-8 的 ByteArray 傳給原生端（jstring 是 modified UTF-8，emoji 會出錯）
    external fun nativeApplyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray?

    /** 停掉正在進行的 [nativeRun]（可以從別的執行緒呼叫）：所有請求都以 [ERR_CANCELLED] 結束。 */
    external fun nativeCancel(handle: Long)

    /**
     * 連續批次產生文字：最多同時跑 [maxSlots] 個請求，哪一格空了就向 [callback] 要下一個，
     * 直到沒有請求、所有格子也都跑完為止。
     * [params]：每一格 [PARAMS_PER_SLOT] 個數字（maxTokens, temperature, topK, topP, minP, repeatPenalty）。
     * [stats]：這一趟的統計，見 [STATS_SIZE]。回傳 0，或負數錯誤碼。
     */
    external fun nativeRun(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: RunCallback): Int

    const val MAX_SLOTS = 8
    const val PARAMS_PER_SLOT = 6

    /** stats：提示 token 數、產生 token 數、解碼次數、解碼花的微秒、整趟的微秒、同時最多幾格。 */
    const val STATS_SIZE = 6

    const val ERR_PROMPT_TOO_LONG = -2
    const val ERR_CANCELLED = -4
}
