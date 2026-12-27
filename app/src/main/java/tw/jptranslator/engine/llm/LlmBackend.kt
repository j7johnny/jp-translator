package tw.jptranslator.engine.llm

/**
 * llama.cpp 的原生介面。手機上是 [JniLlmBackend]（呼叫 libllama-jni.so）；
 * 單元測試換成假的，用來測 [LocalLlm] 的排程（同時留幾個模型、背景載入、排隊）而不用真的模型。
 *
 * 除了 [load] 可以在載入用的執行緒上呼叫（同時另一個模型在別的執行緒上產生文字），
 * 其他函式都只在 [LocalLlm] 的翻譯執行緒上呼叫。
 */
interface LlmBackend {
    /** 載入原生函式庫、初始化後端；可以重複呼叫。 */
    fun init()

    /** 載入模型，回傳代號；失敗回傳 0。 */
    fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int): Long

    /** 照 [device] 載入（只有 [RoutingLlmBackend] 會分給 CPU／NPU；其他後端都照 [load]）。 */
    fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int, device: LlmDevice): Long =
        load(path, nCtx, threads, threadsBatch, slots, gpuLayers)

    /** 最近一次沒辦法在 NPU 上載入的原因；不支援 NPU 的後端是 null。 */
    val npuLoadError: String? get() = null

    /** 現在不能載入 [path] 的原因（[load] 會回傳 0）；沒有限制是 null。 */
    fun refusal(path: String): String? = null

    /** [handle] 實際在哪裡算（顯示用）。 */
    fun placement(handle: Long): LlmDevice = LlmDevice.CPU

    fun free(handle: Long)

    /** 記憶體吃緊：把已經沒在用、只是先留著的東西真的放掉（見 [RoutingLlmBackend]）。 */
    fun trim() {}
    fun setThreads(handle: Long, threads: Int, threadsBatch: Int)

    /** 效能提示（告訴系統這幾條執行緒正在趕工），只對 CPU 有用；下一次 [run] 生效。 */
    fun setPerfHint(handle: Long, on: Boolean) {}

    /** 效能提示目前的狀態（顯示、測試用）；沒有就是空的。 */
    fun perfHintInfo(handle: Long): String = ""
    fun modelInfo(handle: Long): String
    fun hasChatTemplate(handle: Long): Boolean
    fun applyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray?

    /** 見 [LlamaNative.nativeRun]。 */
    fun run(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: LlamaNative.RunCallback): Int
    fun systemInfo(): String
    fun devices(): String
}

/** 手機上用的：直接呼叫 [LlamaNative]。[init] 負責 [LlamaNative.init]（要知道 App 的資料夾）。 */
class JniLlmBackend(private val initNative: () -> Unit) : LlmBackend {
    override fun init() = initNative()

    override fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int): Long =
        LlamaNative.nativeLoad(path, nCtx, threads, threadsBatch, slots, gpuLayers)

    override fun free(handle: Long) = LlamaNative.nativeFree(handle)
    override fun setThreads(handle: Long, threads: Int, threadsBatch: Int) = LlamaNative.nativeSetThreads(handle, threads, threadsBatch)
    override fun setPerfHint(handle: Long, on: Boolean) = LlamaNative.nativeSetPerfHint(handle, on)
    override fun perfHintInfo(handle: Long): String = LlamaNative.nativePerfHintInfo(handle)?.toString(Charsets.UTF_8).orEmpty()
    override fun modelInfo(handle: Long): String = LlamaNative.nativeModelInfo(handle)?.toString(Charsets.UTF_8).orEmpty()
    override fun hasChatTemplate(handle: Long): Boolean = LlamaNative.nativeHasChatTemplate(handle)

    override fun applyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray? =
        LlamaNative.nativeApplyTemplate(handle, system, user, enableThinking)

    override fun run(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: LlamaNative.RunCallback): Int =
        LlamaNative.nativeRun(handle, maxSlots, params, stats, callback)

    override fun systemInfo(): String = LlamaNative.nativeSystemInfo().toString(Charsets.UTF_8)
    override fun devices(): String = LlamaNative.nativeDevices().toString(Charsets.UTF_8)
}
