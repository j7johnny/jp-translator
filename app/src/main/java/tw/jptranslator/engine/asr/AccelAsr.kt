package tw.jptranslator.engine.asr

import java.io.File
import tw.jptranslator.core.Lang

/** SenseVoice NPU 版在哪裡算（設定頁「SenseVoice NPU 版的執行位置」）。 */
enum class AsrAccel(val label: String, val blurb: String) {
    AUTO("自動", "先試 NPU，不行改 GPU，再不行改 CPU"),
    NPU("NPU", "Hexagon NPU：10 秒語音約 0.13 秒。第一次要在手機上編譯約 2 分鐘，之後載入不到 1 秒"),
    GPU("GPU", "Adreno GPU：10 秒語音約 0.3 秒，不用編譯"),
    CPU("CPU", "比 NPU 版以外的 SenseVoice（int8）慢三倍，只當備援"),
}

/**
 * 用 ONNX Runtime（QNN 版）直接跑 SenseVoice 的固定形狀模型，可以放在 NPU／GPU 上（實作在 src/npu）。
 * 不經過 sherpa-onnx：前處理（fbank → LFR → CMVN）和 CTC 解碼自己做。
 */
interface AccelAsr {
    /** 載入（或確認已經載入）；[onCompile] 在需要花時間編譯 NPU 圖之前呼叫。回傳實際用的執行位置。 */
    fun load(model: File, tokens: File, accel: AsrAccel, threads: Int, onCompile: () -> Unit): AsrAccel

    /** 「自動」這次不要再用 [accel]（在上面失敗過、或上次用它時 App 被關掉）；指定要用的不受影響。 */
    fun avoid(accel: AsrAccel)

    /** 已經照 [accel] 載入好了。 */
    fun isLoaded(model: File, accel: AsrAccel): Boolean

    /** 辨識。[lang] 為 null 是自動判斷語言。回傳文字（還沒整理）與判斷出的語言。 */
    fun transcribe(samples: FloatArray, lang: Lang?): Pair<String, Lang?>

    /** 最近一次載入時，試過但失敗的執行位置與原因（都成功是 null）。 */
    val loadErrors: String?

    fun release()
}
