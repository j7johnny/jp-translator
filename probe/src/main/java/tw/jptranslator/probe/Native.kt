package tw.jptranslator.probe

/** probe_jni.cpp 的 JNI 介面。文字一律是 UTF-8 的 byte[]。 */
object Native {
    init {
        System.loadLibrary("probe-jni")
    }

    external fun cpuFeatures(): ByteArray
    external fun openclInfo(): ByteArray
    external fun vulkanInfo(): ByteArray
    external fun nnapiInfo(): ByteArray
    external fun qnnProbe(lib: String, adspPath: String): ByteArray

    external fun llamaInit(libDir: String, withOpencl: Boolean, abortFile: String, cacheDir: String): ByteArray
    external fun takeLog(): ByteArray
    external fun lastError(): ByteArray
    external fun benchLoad(path: String, gpu: Boolean, nCtx: Int, nBatch: Int): Long
    external fun benchFree(handle: Long)
    external fun benchRun(
        handle: Long, threads: Int, cpus: IntArray?, nPrompt: Int, nGen: Int, reps: Int, warmup: Boolean,
    ): DoubleArray?

    fun text(b: ByteArray?): String = b?.toString(Charsets.UTF_8).orEmpty()
}
