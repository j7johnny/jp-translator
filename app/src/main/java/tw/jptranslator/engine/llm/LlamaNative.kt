package tw.jptranslator.engine.llm

/** llama.cpp 的 JNI 介面（實作在 src/main/cpp/llama_jni.cpp）。 */
internal object LlamaNative {

    fun interface TokenCallback {
        /** 每產生一個 token 呼叫一次；回傳 false 代表停止產生。 */
        fun onToken(bytes: ByteArray): Boolean
    }

    @Volatile
    private var initialized = false

    @Synchronized
    fun init(nativeLibDir: String) {
        if (initialized) return
        System.loadLibrary("llama-jni")
        nativeInit(nativeLibDir)
        initialized = true
    }

    external fun nativeInit(nativeLibDir: String)
    external fun nativeSystemInfo(): ByteArray
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): Long
    external fun nativeFree(handle: Long)
    external fun nativeModelInfo(handle: Long): ByteArray?
    external fun nativeHasChatTemplate(handle: Long): Boolean
    // 文字一律用 UTF-8 的 ByteArray 傳給原生端（jstring 是 modified UTF-8，emoji 會出錯）
    external fun nativeApplyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray?
    external fun nativeCancel(handle: Long)
    external fun nativeGenerate(
        handle: Long,
        prompt: ByteArray,
        maxTokens: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        minP: Float,
        repeatPenalty: Float,
        callback: TokenCallback,
    ): Int

    const val ERR_PROMPT_TOO_LONG = -2
    const val ERR_CANCELLED = -4
}
