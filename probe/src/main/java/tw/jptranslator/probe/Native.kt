package tw.jptranslator.probe

/** probe_jni.cpp 的 JNI 介面。文字一律是 UTF-8 的 byte[]。 */
object Native {
    init {
        System.loadLibrary("probe-jni")
    }

    // llama.cpp／ggml 的函式庫在這個 APK 裡都改名成 libp*.so（避免和 GenieX 內建的撞名）
    const val OPENCL_LIB = "libpggml-opencl.so"
    const val VULKAN_LIB = "libpggml-vulkan.so"
    const val KLEIDI_LIB = "libpkleidi-cpu-android_armv8.6_1.so"

    // ggml 的 threadpool 優先權（GGML_SCHED_PRIO_*）
    const val PRIO_NORMAL = 0
    const val PRIO_HIGH = 2

    external fun cpuFeatures(): ByteArray
    external fun openclInfo(): ByteArray
    external fun vulkanInfo(): ByteArray
    external fun nnapiInfo(): ByteArray
    external fun qnnProbe(lib: String, adspPath: String): ByteArray

    /** 這個行程能用哪些核心、每顆核心綁得上嗎、實際跑多快。 */
    external fun coreDiag(msPerCore: Int, parThreads: Int, parMs: Int): ByteArray

    /** cpuLib 空字串 = 自動挑 CPU 版本；gpuLib 空字串 = 不載入 GPU 後端。 */
    external fun llamaInit(libDir: String, cpuLib: String, gpuLib: String, abortFile: String, cacheDir: String): ByteArray
    external fun takeLog(): ByteArray
    external fun lastError(): ByteArray
    external fun benchLoad(path: String, gpu: Boolean, nCtx: Int, nBatch: Int): Long
    external fun benchFree(handle: Long)
    external fun benchAttach(handle: Long, threads: Int, cpus: IntArray?, poll: Int, prio: Int): Boolean
    external fun benchDetach(handle: Long)

    /** poll：-1 = ggml 預設（50）；0 = 不忙等。回傳 [pp 平均, 最低, 最高, tg 平均, 最低, 最高]。 */
    external fun benchRun(
        handle: Long, threads: Int, cpus: IntArray?, poll: Int, prio: Int,
        nPrompt: Int, nGen: Int, reps: Int, warmup: Boolean,
    ): DoubleArray?

    /**
     * v0.9：用真正的提示產生文字（先 benchLoad、benchAttach）。params：[maxTokens, temperature, topK, topP, minP, repeatPenalty]；
     * stats（長度 7）：[提示 tokens, 讀入提示秒, 首字秒, 生成 tokens, 生成秒, 全部秒, 停止原因]。失敗回傳 null。
     */
    external fun genRun(handle: Long, prompt: ByteArray, params: FloatArray, stats: DoubleArray): ByteArray?

    /** GGUF 內建的 chat template（沒有就是空的）。 */
    external fun chatTemplate(handle: Long): ByteArray

    fun text(b: ByteArray?): String = b?.toString(Charsets.UTF_8).orEmpty()
}
