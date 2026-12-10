package tw.jptranslator.engine.ocr

/**
 * ONNX Runtime 的 JNI 介面（實作在 src/main/cpp/ocr_jni.cpp）。
 * 用的是 sherpa-onnx 帶進 APK 的那一份 libonnxruntime.so。
 */
internal object OrtNative {

    @Volatile
    private var loaded = false

    /** [path]：直接指定函式庫檔案（在電腦上跑測試時用）；手機上不用給。 */
    @Synchronized
    fun load(path: String? = null) {
        if (loaded) return
        // 載入失敗是 Error（UnsatisfiedLinkError），一般的 catch (Exception) 接不到，會讓 App 閃退
        try {
            if (path != null) System.load(path) else System.loadLibrary("ocr-jni")
        } catch (t: Throwable) {
            throw IllegalStateException("無法載入文字辨識引擎（${t.message}）", t)
        }
        loaded = true
    }

    external fun nativeVersion(): String

    /** 載入模型，回傳代號。失敗丟 IllegalStateException。 */
    external fun nativeCreate(modelPath: String, threads: Int): Long

    external fun nativeClose(handle: Long)

    /**
     * 執行一次推論。結果的形狀寫進 [outShape]：[0] 是維度數，後面是各維的大小。
     * [argmax]：只回傳最後一維的最大值（位置、機率兩兩一組），[outShape] 是去掉最後一維的形狀。
     */
    external fun nativeRun(handle: Long, input: FloatArray, shape: LongArray, outShape: LongArray, argmax: Boolean): FloatArray?
}
