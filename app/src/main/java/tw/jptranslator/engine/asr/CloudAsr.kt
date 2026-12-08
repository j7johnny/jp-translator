package tw.jptranslator.engine.asr

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tw.jptranslator.core.ASR_PRESETS
import tw.jptranslator.core.Lang
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * 雲端語音辨識（選用）：任何相容 OpenAI `/audio/transcriptions` 的服務都可以，
 * 例如 OpenAI、Groq、Mistral，或自架的 faster-whisper-server。
 * 只有在設定裡開啟、而且本地辨識失敗或使用者選擇雲端優先時才會用到。
 */
class CloudAsr {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun transcribe(
        baseUrl: String,
        apiKey: String,
        model: String,
        samples: FloatArray,
        lang: Lang?,
    ): String = withContext(Dispatchers.IO) {
        val wav = toWav(samples, AudioFormat.SAMPLE_RATE)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .apply { if (lang != null && sendsLanguage(model)) addFormDataPart("language", lang.code) }
            .build()
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/audio/transcriptions")
            .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
            .post(body)
            .build()
        http.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException(
                    when (resp.code) {
                        401, 403 -> "雲端語音辨識的 API Key 無效"
                        429 -> "雲端語音辨識請求太頻繁，請稍後再試"
                        else -> "雲端語音辨識失敗（HTTP ${resp.code}）"
                    },
                )
            }
            runCatching {
                json.parseToJsonElement(text).jsonObject["text"]?.jsonPrimitive?.content
            }.getOrNull()?.trim() ?: text.trim()
        }
    }

    companion object {
        /** 有些模型不收 language 欄位（例如 OpenAI gpt-transcribe），交給它自動判斷。 */
        fun sendsLanguage(model: String) = ASR_PRESETS.none { it.model == model && !it.sendLanguage }

        /** 16-bit PCM 單聲道 WAV。 */
        fun toWav(samples: FloatArray, sampleRate: Int): ByteArray {
            val dataLen = samples.size * 2
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + dataLen); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
                putInt(sampleRate); putInt(sampleRate * 2); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(dataLen)
            }
            val out = ByteArrayOutputStream(44 + dataLen)
            out.write(header.array())
            val pcm = ByteBuffer.allocate(dataLen).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) pcm.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            out.write(pcm.array())
            return out.toByteArray()
        }
    }
}
