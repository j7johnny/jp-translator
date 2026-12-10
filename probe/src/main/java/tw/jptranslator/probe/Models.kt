package tw.jptranslator.probe

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** 測試要用的模型檔。sha256 為 null 的是小檔案，只檢查大小。 */
data class ModelFile(val name: String, val url: String, val size: Long, val sha256: String?)

object Models {
    private fun hf(repo: String, path: String, size: Long, sha: String?) =
        ModelFile(path.substringAfterLast('/'), "https://huggingface.co/$repo/resolve/main/$path", size, sha)

    // 同一個轉檔者的 Q4_0 和 Q4_K_M（同一個模型），比較兩種量化格式才公平。
    // 正式版預設的 Hy-MT3 1.8B 官方只有 Q4_K_M，所以用大小相近、架構常見的 Qwen3 1.7B。
    val QUANTS = listOf("Q4_0", "Q4_K_M")
    val gguf = mapOf(
        "Q4_0" to hf("unsloth/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q4_0.gguf", 1_056_782_912,
            "c876f159707a4e4f70e045106c69db15bfc935a4981706fd4f65c6e7ea1e81c5"),
        "Q4_K_M" to hf("unsloth/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q4_K_M.gguf", 1_107_409_472,
            "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897"),
    )

    // v3：大一號的 Qwen3 4B（2.2 GB）。v2 發現 NPU 讀入提示是 CPU 的 10 倍，看 4B 在 NPU 上能不能用
    val gguf4b = hf("unsloth/Qwen3-4B-GGUF", "Qwen3-4B-Q4_0.gguf", 2_375_773_472,
        "92f4a83cdfe691b216a949f915e47f35f0ed85b833aa03490c719160ac5cdf7a")

    // 和正式版相同的 SenseVoice（2024-07-17 原版）；ja.wav 是同一個 repo 附的日文測試錄音
    private const val SENSE_VOICE = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17"
    val senseVoice = listOf(
        hf(SENSE_VOICE, "model.int8.onnx", 239_233_841, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
        hf(SENSE_VOICE, "tokens.txt", 315_894, null),
        hf(SENSE_VOICE, "test_wavs/ja.wav", 230_444, null),
    )

    // 同一個模型的 fp32 版（900 MB）：QNN 的 NPU／GPU 不能跑 int8 動態量化的模型，要用這個（在 NPU 上以 fp16 計算）
    val senseVoiceFp32 = hf(SENSE_VOICE, "model.onnx", 937_617_178, "977016bd9c79f9eb343430b5cc305e07ab64d5212dff41b0dcfa1694bee9a8cb")

    // v0.7：修正 LayerNorm 在 fp16 溢位的兩種版本（repo 的 probe-models/ 腳本產生，CI 發佈在 probe-models Release）
    private const val PROBE_MODELS = "https://github.com/j7johnny/jp-translator/releases/download/probe-models"
    val senseVoiceLn = ModelFile("sensevoice-ln.onnx", "$PROBE_MODELS/sensevoice-ln.onnx", 937_411_926,
        "f7685c6e77702d29cf0f03d918520e5b6b4d9c786340573fe31550b0e3d33c0f")
    val senseVoiceScaled = ModelFile("sensevoice-scaled.onnx", "$PROBE_MODELS/sensevoice-scaled.onnx", 937_653_054,
        "d6f4adc7432258b9e2b0575c39edd250b934147d0230b829b5a443b99f286044")

    fun dir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "models").apply { mkdirs() }

    fun file(context: Context, m: ModelFile) = File(dir(context), m.name)

    fun ready(context: Context, m: ModelFile): Boolean = file(context, m).let { it.isFile && it.length() == m.size }

    /**
     * 下載（可續傳）並檢查大小與 SHA-256。成功回傳 null，失敗回傳錯誤訊息。
     * 檔案已經在而且大小正確就不重新下載（使用者也可以自己用 adb 把檔案放進模型資料夾）。
     */
    fun download(context: Context, m: ModelFile, progress: (String) -> Unit, cancelled: () -> Boolean): String? {
        val dest = file(context, m)
        if (ready(context, m)) return null
        val part = File(dest.path + ".part")
        try {
            var attempt = 0
            while (part.length() < m.size) {
                if (cancelled()) return "已取消"
                attempt++
                val have = part.length()
                val conn = URL(m.url).openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000
                conn.readTimeout = 60_000
                conn.instanceFollowRedirects = true
                if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
                val code = try { conn.responseCode } catch (e: Exception) {
                    if (attempt >= 5) return "連線失敗：$e"
                    Thread.sleep(3000L * attempt)
                    continue
                }
                if (code != 200 && code != 206) {
                    conn.disconnect()
                    if (attempt >= 5) return "HTTP $code"
                    Thread.sleep(3000L * attempt)
                    continue
                }
                val append = code == 206
                RandomAccessFile(part, "rw").use { raf ->
                    if (append) raf.seek(have) else raf.setLength(0)
                    var done = if (append) have else 0L
                    var lastReport = 0L
                    try {
                        conn.inputStream.use { input ->
                            val buf = ByteArray(1 shl 16)
                            while (true) {
                                if (cancelled()) return "已取消"
                                val n = input.read(buf)
                                if (n < 0) break
                                raf.write(buf, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - lastReport > 1000) {
                                    lastReport = now
                                    progress("下載 ${m.name}：${done * 100 / m.size}%（${done shr 20} / ${m.size shr 20} MiB）")
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (attempt >= 5) return "下載中斷：$e"
                    }
                }
                conn.disconnect()
            }
            if (part.length() != m.size) return "檔案大小不符：${part.length()}，應為 ${m.size}"
            if (m.sha256 != null) {
                progress("檢查 ${m.name} 的 SHA-256…")
                val actual = sha256(part)
                if (!actual.equals(m.sha256, ignoreCase = true)) {
                    part.delete()
                    return "SHA-256 不符：$actual（應為 ${m.sha256}）"
                }
            }
            if (!part.renameTo(dest)) return "無法改名為 ${dest.name}"
            return null
        } catch (e: Exception) {
            return "下載失敗：$e"
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
