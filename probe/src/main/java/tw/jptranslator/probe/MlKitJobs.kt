package tw.jptranslator.probe

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import com.google.mlkit.genai.speechtranslation.SpeechTranslation
import com.google.mlkit.genai.speechtranslation.SpeechTranslatorOptions
import com.google.mlkit.genai.speechtranslation.SpeechTranslatorResponse
import com.google.mlkit.genai.speechtranslation.TranslationAudio
import com.google.mlkit.genai.speechtranslation.speechTranslatorRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * v0.8：手機（系統）內建的語音辨識、翻譯、文字模型能不能從 App 調用。
 * - android-asr：Android 平台的 SpeechRecognizer（含「只在手機上」的版本），把測試錄音直接餵進去。
 * - mlkit-asr：Google ML Kit GenAI 語音辨識，基本模式（傳統裝置端模型）與進階模式（Gemini Nano，官方列 SM8750）。
 * - mlkit-speech-translate：ML Kit GenAI 語音翻譯（alpha）：日語語音直接翻成中文。
 * - mlkit-prompt：ML Kit GenAI Prompt API（AICore 的 Gemini Nano）：拿同一段日文做翻譯，量速度。
 * - vendor-ai：列出 ASUS／Google／Qualcomm 的 AI 相關 App、對外開放的元件、安裝檔裡像模型的檔案（只讀，不複製）。
 */
object MlKitJobs {

    private val JA: Locale = Locale.JAPAN

    /** 0.9.3：ML Kit 只在主行程自動初始化（ContentProvider），測試跑在 :worker 子行程，要自己初始化。 */
    private fun initMlKit(context: Context, out: Out) {
        runCatching { com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(context) }
            .onFailure { out.line("!! MlKitContext 初始化失敗：$it") }
    }

    private fun status(s: Int) = when (s) {
        FeatureStatus.AVAILABLE -> "AVAILABLE（可以用）"
        FeatureStatus.DOWNLOADABLE -> "DOWNLOADABLE（要先下載）"
        FeatureStatus.DOWNLOADING -> "DOWNLOADING（下載中）"
        FeatureStatus.UNAVAILABLE -> "UNAVAILABLE（這支手機不支援）"
        else -> "代碼 $s"
    }

    private fun err(e: Throwable): String = if (e is GenAiException)
        "GenAiException（errorCode ${e.errorCode}，AICore 錯誤類型 ${e.aiCoreErrorType}、代碼 ${e.aiCoreErrorCode}）：${e.message}"
    else "$e"

    /** checkStatus；可以下載就下載（最多 maxMin 分鐘）。回傳最後的狀態。 */
    private suspend fun ensure(out: Out, label: String, check: suspend () -> Int, download: () -> kotlinx.coroutines.flow.Flow<DownloadStatus>, maxMin: Int): Int {
        var s = runCatching { check() }.getOrElse { out.line("$label checkStatus 失敗：${err(it)}"); return -1 }
        out.line("$label 狀態：${status(s)}")
        if (s == FeatureStatus.DOWNLOADABLE || s == FeatureStatus.DOWNLOADING) {
            val t0 = System.currentTimeMillis()
            var last = 0L
            val done = withTimeoutOrNull(maxMin * 60_000L) {
                runCatching {
                    download().collect { d ->
                        when (d) {
                            is DownloadStatus.DownloadStarted -> out.line("  開始下載：${SysInfo.mib(d.bytesToDownload)}")
                            is DownloadStatus.DownloadProgress -> if (System.currentTimeMillis() - last > 10_000) {
                                last = System.currentTimeMillis(); out.line("  已下載 ${SysInfo.mib(d.totalBytesDownloaded)}")
                            }
                            is DownloadStatus.DownloadCompleted -> out.line("  下載完成（${(System.currentTimeMillis() - t0) / 1000} 秒）")
                            is DownloadStatus.DownloadFailed -> out.line("  !! 下載失敗：${err(d.e)}")
                            else -> out.line("  下載狀態：$d")
                        }
                    }
                }.onFailure { out.line("  !! 下載例外：${err(it)}") }
                true
            }
            if (done == null) out.line("  !! 下載超過 $maxMin 分鐘，先不等了")
            s = runCatching { check() }.getOrDefault(s)
            out.line("$label 下載後狀態：${status(s)}")
        }
        return s
    }

    private fun pcm16(wav: String): ByteArray {
        val (f, rate) = Jobs.readWav(File(wav))
        require(rate == 16000) { "測試錄音不是 16 kHz（$rate）" }
        val b = ByteArray(f.size * 2)
        for (i in f.indices) {
            val v = (f[i] * 32767f).toInt().coerceIn(-32768, 32767)
            b[2 * i] = (v and 0xff).toByte(); b[2 * i + 1] = (v shr 8).toByte()
        }
        return b
    }

    // ── ML Kit 語音辨識 ──

    fun asr(context: Context, args: Bundle, out: Out, result: Bundle) {
        initMlKit(context, out)
        val wav = args.getString("wav")!!
        val pcm = pcm16(wav)
        out.line("測試錄音：${File(wav).name}，${pcm.size / 32000.0} 秒；語言 ja-JP")
        for ((name, mode) in listOf("基本" to SpeechRecognizerOptions.Mode.MODE_BASIC, "進階（Gemini Nano）" to SpeechRecognizerOptions.Mode.MODE_ADVANCED)) {
            out.line()
            out.line("── $name 模式 ──")
            runCatching {
                val rec = SpeechRecognition.getClient(speechRecognizerOptions { locale = JA; preferredMode = mode })
                try {
                    runBlocking {
                        val s = ensure(out, "語音辨識", { rec.checkStatus() }, { rec.download() }, 15)
                        if (s != FeatureStatus.AVAILABLE) return@runBlocking
                        val w0 = System.nanoTime()
                        runCatching { rec.warmup() }.onFailure { out.line("warmup 失敗：${err(it)}") }
                        out.line("warmup：%.2f 秒".format((System.nanoTime() - w0) / 1e9))
                        for (rep in 1..3) {
                            // ONE_SHOT：盡快把整段寫進去（官方說會比即時快）
                            val pipe = ParcelFileDescriptor.createPipe()
                            val src = AudioSource.fromPfd(pipe[0], AudioSource.Mode.ONE_SHOT)
                            val writer = Thread {
                                runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(pcm) } }
                            }
                            val t0 = System.nanoTime()
                            writer.start()
                            val text = StringBuilder()
                            var first = -1.0
                            val ok = withTimeoutOrNull(60_000) {
                                rec.startRecognition(speechRecognizerRequest { audioSource = src }).collect { r ->
                                    val t = (System.nanoTime() - t0) / 1e9
                                    when (r) {
                                        is SpeechRecognizerResponse.PartialTextResponse -> if (first < 0) first = t
                                        is SpeechRecognizerResponse.FinalTextResponse -> { if (first < 0) first = t; text.append(r.text) }
                                        is SpeechRecognizerResponse.ErrorResponse -> out.line("  !! 錯誤：${err(r.e)}")
                                        else -> {}
                                    }
                                }
                                true
                            }
                            val total = (System.nanoTime() - t0) / 1e9
                            runCatching { src.close() }
                            out.line("第 $rep 次（ONE_SHOT）：%s，第一個結果 %.2f 秒，全部 %.2f 秒；結果：%s".format(
                                if (ok == null) "逾時" else "完成", first, total, text.toString().ifEmpty { "（空）" }))
                            if (text.isNotEmpty()) result.putBoolean(Jobs.R_OK, true)
                        }
                        // STREAMING：照即時速度寫（像擷取播放中的聲音），看延遲
                        val pipe = ParcelFileDescriptor.createPipe()
                        val src = AudioSource.fromPfd(pipe[0], AudioSource.Mode.STREAMING)
                        val t0 = System.nanoTime()
                        val writer = Thread {
                            runCatching {
                                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { os ->
                                    var i = 0
                                    while (i < pcm.size) {
                                        val n = minOf(3200, pcm.size - i)
                                        os.write(pcm, i, n); i += n
                                        Thread.sleep(100)
                                    }
                                    os.write(ByteArray(32000)) // 1 秒靜音，讓它收尾
                                }
                            }
                        }
                        writer.start()
                        val parts = mutableListOf<String>()
                        withTimeoutOrNull(60_000) {
                            rec.startRecognition(speechRecognizerRequest { audioSource = src }).collect { r ->
                                val t = (System.nanoTime() - t0) / 1e9
                                when (r) {
                                    is SpeechRecognizerResponse.PartialTextResponse -> if (parts.size < 40) parts += "%.1fs 部分：%s".format(t, r.text)
                                    is SpeechRecognizerResponse.FinalTextResponse -> parts += "%.1fs 最終：%s".format(t, r.text)
                                    is SpeechRecognizerResponse.ErrorResponse -> parts += "%.1fs !! 錯誤：%s".format(t, err(r.e))
                                    is SpeechRecognizerResponse.CompletedResponse -> parts += "%.1fs 結束".format(t)
                                    else -> {}
                                }
                            }
                        }
                        runCatching { src.close() }
                        out.line("STREAMING（照即時速度送 ${pcm.size / 32000.0} 秒錄音＋1 秒靜音）：")
                        parts.forEach { out.line("  $it") }
                    }
                } finally {
                    runCatching { rec.close() }
                }
            }.onFailure { out.line("!! $name 模式例外：${err(it)}") }
        }
    }

    // ── ML Kit 語音翻譯（alpha）──

    fun speechTranslate(context: Context, args: Bundle, out: Out, result: Bundle) {
        initMlKit(context, out)
        val pcm = pcm16(args.getString("wav")!!)
        for (target in listOf(Locale.forLanguageTag("zh-TW"), Locale.forLanguageTag("zh-Hant-TW"), Locale.forLanguageTag("zh-CN"), Locale.US)) {
            out.line()
            out.line("── 日語 → ${target.toLanguageTag()} ──")
            runCatching {
                val tr = SpeechTranslation.getClient(SpeechTranslatorOptions.builder(JA, target).build())
                try {
                    runBlocking {
                        val s = ensure(out, "語音翻譯", { tr.checkStatus() }, { tr.download() }, 15)
                        if (s != FeatureStatus.AVAILABLE) return@runBlocking
                        val t0 = System.nanoTime()
                        // 每 100 ms 送一段（照即時速度），最後補 1 秒靜音
                        val audio = flow {
                            var i = 0
                            while (i < pcm.size) {
                                val n = minOf(3200, pcm.size - i)
                                emit(TranslationAudio(JA, pcm.copyOfRange(i, i + n))); i += n
                                delay(100)
                            }
                            emit(TranslationAudio(JA, ByteArray(32000)))
                        }
                        val lines = mutableListOf<String>()
                        withTimeoutOrNull(60_000) {
                            tr.startTranslation(speechTranslatorRequest(audio) {}).collect { r ->
                                val t = (System.nanoTime() - t0) / 1e9
                                when (r) {
                                    is SpeechTranslatorResponse.Text -> lines += "%.1fs 文字（%s）：%s".format(t, r.locale.toLanguageTag(), r.translatedText)
                                    is SpeechTranslatorResponse.Audio -> lines += "%.1fs 語音（%s）：%d bytes".format(t, r.locale.toLanguageTag(), r.audioBytes.size)
                                    is SpeechTranslatorResponse.ErrorResponse -> lines += "%.1fs !! 錯誤：%s".format(t, err(r.e))
                                    is SpeechTranslatorResponse.CompletedResponse -> lines += "%.1fs 結束".format(t)
                                    else -> lines += "%.1fs %s".format(t, r)
                                }
                            }
                        } ?: lines.add("（60 秒逾時）")
                        lines.take(80).forEach { out.line("  $it") }
                        if (lines.any { "文字" in it }) result.putBoolean(Jobs.R_OK, true)
                    }
                } finally {
                    runCatching { tr.close() }
                }
            }.onFailure { out.line("!! 例外：${err(it)}") }
        }
    }

    // ── ML Kit Prompt API（AICore 的 Gemini Nano）──

    fun prompt(context: Context, args: Bundle, out: Out, result: Bundle) {
        initMlKit(context, out)
        runCatching {
            val model = Generation.getClient()
            try {
                runBlocking {
                    val s = ensure(out, "Gemini Nano", { model.checkStatus() }, { model.download() }, 20)
                    runCatching { out.line("模型：${model.getBaseModelName()}，token 上限 ${model.getTokenLimit()}") }
                        .onFailure { out.line("讀模型資訊失敗：${err(it)}") }
                    if (s != FeatureStatus.AVAILABLE) return@runBlocking
                    val w0 = System.nanoTime()
                    runCatching { model.warmup() }.onFailure { out.line("warmup 失敗：${err(it)}") }
                    out.line("warmup：%.2f 秒".format((System.nanoTime() - w0) / 1e9))
                    val text = GenieXJobs.INSTRUCTION + GenieXJobs.SOURCE_JA
                    for (rep in 1..3) {
                        val t0 = System.nanoTime()
                        var first = -1.0
                        val sb = StringBuilder()
                        var usage = ""
                        withTimeoutOrNull(120_000) {
                            model.generateContentStream(generateContentRequest(TextPart(text)) {
                                temperature = 0f; maxOutputTokens = 256
                            }).collect { r ->
                                if (first < 0) first = (System.nanoTime() - t0) / 1e9
                                r.candidates.firstOrNull()?.text?.let { sb.append(it) }
                                r.usageMetadata?.let { usage = it.toString() }
                            }
                        } ?: out.line("  （120 秒逾時）")
                        val total = (System.nanoTime() - t0) / 1e9
                        out.line("第 $rep 次：首字 %.2f 秒，全部 %.2f 秒，輸出 %d 字（約 %.1f 字/秒）".format(
                            first, total, sb.length, if (total > first && first >= 0) sb.length / (total - first) else 0.0))
                        if (usage.isNotEmpty()) out.line("  用量：$usage")
                        if (rep == 1) out.line("  輸出：${sb.toString().replace("\n", " ").take(400)}")
                        if (sb.isNotEmpty()) result.putBoolean(Jobs.R_OK, true)
                    }
                    // v0.9：正式版的 16 句（系統提示＝正式版一般聊天模型的系統提示）
                    val sys = runCatching { model.isSystemPromptAvailable() }.getOrDefault(false)
                    out.line()
                    out.line("── 16 句旅遊對話（系統提示：${if (sys) "用 SystemInstruction" else "這個模型不支援，改接在句子前面"}）──")
                    TranslateJobs.runSet(context, args, out, result, { true }) { st ->
                        runBlocking {
                            val system = TranslateSet.chatSystem(st.from, st.to)
                            val req = if (sys) generateContentRequest(SystemInstruction(system), TextPart(st.text)) { temperature = 0f; maxOutputTokens = 128 }
                            else generateContentRequest(TextPart(system + "\n\n" + st.text)) { temperature = 0f; maxOutputTokens = 128 }
                            val t0 = System.nanoTime()
                            var first = -1.0
                            val sb = StringBuilder()
                            var e: Throwable? = null
                            runCatching {
                                withTimeoutOrNull(60_000) {
                                    model.generateContentStream(req).collect { r ->
                                        if (first < 0) first = (System.nanoTime() - t0) / 1e9
                                        r.candidates.firstOrNull()?.text?.let { sb.append(it) }
                                    }
                                }
                            }.onFailure { e = it }
                            val total = (System.nanoTime() - t0) / 1e9
                            if (sb.isEmpty()) TranslateSet.Row(st, false, "", e?.let { err(it) } ?: "沒有輸出")
                            else TranslateSet.Row(st, true, TranslateSet.clean(sb.toString()), totalS = total, ttftS = if (first >= 0) first else total)
                        }
                    }
                }
            } finally {
                runCatching { model.close() }
            }
        }.onFailure { out.line("!! 例外：${err(it)}") }
    }

    // ── v0.9：經典版 ML Kit 翻譯（裝置上的翻譯模型，每種語言約 30 MB）──

    fun translateClassic(context: Context, args: Bundle, out: Out, result: Bundle) {
        initMlKit(context, out)
        val clients = mutableMapOf<String, com.google.mlkit.nl.translate.Translator>()
        fun client(from: String): com.google.mlkit.nl.translate.Translator = clients.getOrPut(from) {
            val o = com.google.mlkit.nl.translate.TranslatorOptions.Builder()
                .setSourceLanguage(if (from == "ja") com.google.mlkit.nl.translate.TranslateLanguage.JAPANESE else com.google.mlkit.nl.translate.TranslateLanguage.CHINESE)
                .setTargetLanguage(if (from == "ja") com.google.mlkit.nl.translate.TranslateLanguage.CHINESE else com.google.mlkit.nl.translate.TranslateLanguage.JAPANESE)
                .build()
            com.google.mlkit.nl.translate.Translation.getClient(o)
        }
        try {
            for (from in listOf("ja", "zh")) {
                val t0 = System.nanoTime()
                runCatching {
                    com.google.android.gms.tasks.Tasks.await(client(from).downloadModelIfNeeded(), 10, TimeUnit.MINUTES)
                }.onFailure { out.line("!! ${if (from == "ja") "日→中" else "中→日"} 模型下載失敗：$it"); return }
                out.line("${if (from == "ja") "日→中" else "中→日"} 模型就緒（%.1f 秒）".format((System.nanoTime() - t0) / 1e9))
            }
            out.line("（ML Kit 的中文是簡體；正式版會再用 OpenCC 轉成台灣用語）")
            TranslateJobs.runSet(context, args, out, result, { true }) { st ->
                val t0 = System.nanoTime()
                runCatching { com.google.android.gms.tasks.Tasks.await(client(st.from).translate(st.text), 30, TimeUnit.SECONDS) }
                    .fold(
                        { TranslateSet.Row(st, true, it, totalS = (System.nanoTime() - t0) / 1e9, ttftS = (System.nanoTime() - t0) / 1e9) },
                        { TranslateSet.Row(st, false, "", "$it") },
                    )
            }
        } finally {
            clients.values.forEach { runCatching { it.close() } }
        }
    }

    // ── v0.9：Android 系統的裝置上翻譯（android.view.translation，Pixel 的即時翻譯用的那一套）──

    fun translateAndroid(context: Context, args: Bundle, out: Out, result: Bundle) {
        val tm = context.getSystemService(android.view.translation.TranslationManager::class.java)
        if (tm == null) { out.line("這支手機沒有 TranslationManager 服務"); return }
        val fmt = android.view.translation.TranslationSpec.DATA_FORMAT_TEXT
        val caps = runCatching { tm.getOnDeviceTranslationCapabilities(fmt, fmt) }.getOrElse { out.line("!! 查詢能力失敗：$it"); return }
        out.line("裝置上翻譯能力：共 ${caps.size} 組語言")
        fun state(s: Int) = when (s) {
            android.view.translation.TranslationCapability.STATE_ON_DEVICE -> "已在手機上"
            android.view.translation.TranslationCapability.STATE_AVAILABLE_TO_DOWNLOAD -> "可下載"
            android.view.translation.TranslationCapability.STATE_DOWNLOADING -> "下載中"
            android.view.translation.TranslationCapability.STATE_NOT_AVAILABLE -> "不支援"
            else -> "代碼 $s"
        }
        caps.filter { c -> listOf(c.sourceSpec.locale.language, c.targetSpec.locale.language).let { "ja" in it && "zh" in it } }
            .forEach { c -> out.line("  ${c.sourceSpec.locale} → ${c.targetSpec.locale}：${state(c.state)}") }
        if (caps.isEmpty()) { out.line("沒有任何裝置上翻譯能力（系統沒有提供翻譯服務），略過"); return }
        val translators = mutableMapOf<String, android.view.translation.Translator?>()
        fun translator(from: String): android.view.translation.Translator? {
            if (translators.containsKey(from)) return translators[from]  // 失敗過（null）也記住，不要每句再等 30 秒
            val src = if (from == "ja") android.icu.util.ULocale.JAPANESE else android.icu.util.ULocale("zh", "TW")
            val dst = if (from == "ja") android.icu.util.ULocale("zh", "TW") else android.icu.util.ULocale.JAPANESE
            val tc = android.view.translation.TranslationContext.Builder(
                android.view.translation.TranslationSpec(src, fmt), android.view.translation.TranslationSpec(dst, fmt)).build()
            val latch = CountDownLatch(1)
            var t: android.view.translation.Translator? = null
            tm.createOnDeviceTranslator(tc, context.mainExecutor) { t = it; latch.countDown() }
            if (!latch.await(30, TimeUnit.SECONDS)) out.line("!! 建立翻譯器 30 秒沒有回應（${if (from == "ja") "日→中" else "中→日"}）")
            translators[from] = t
            return t
        }
        try {
            TranslateJobs.runSet(context, args, out, result, { true }) { st ->
                val tr = translator(st.from) ?: return@runSet TranslateSet.Row(st, false, "", "無法建立翻譯器")
                val latch = CountDownLatch(1)
                var text: String? = null
                val t0 = System.nanoTime()
                val req = android.view.translation.TranslationRequest.Builder()
                    .setTranslationRequestValues(listOf(android.view.translation.TranslationRequestValue.forText(st.text))).build()
                runCatching {
                    tr.translate(req, android.os.CancellationSignal(), context.mainExecutor) { resp ->
                        text = resp.translationResponseValues.get(0)?.text?.toString()
                        latch.countDown()
                    }
                }.onFailure { return@runSet TranslateSet.Row(st, false, "", "$it") }
                latch.await(30, TimeUnit.SECONDS)
                val t = (System.nanoTime() - t0) / 1e9
                text?.let { TranslateSet.Row(st, true, it, totalS = t, ttftS = t) } ?: TranslateSet.Row(st, false, "", "30 秒內沒有回應")
            }
        } finally {
            translators.values.forEach { runCatching { it?.destroy() } }
        }
    }

    // ── Android 平台的 SpeechRecognizer ──

    fun platformAsr(context: Context, args: Bundle, out: Out, result: Bundle) {
        val pm = context.packageManager
        out.line("預設語音辨識服務（voice_recognition_service）：${runCatching { android.provider.Settings.Secure.getString(context.contentResolver, "voice_recognition_service") }.getOrNull() ?: "讀不到"}")
        out.line("語音辨識服務（RecognitionService）：")
        val services = pm.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), PackageManager.GET_META_DATA)
        services.forEach {
            val v = runCatching { pm.getPackageInfo(it.serviceInfo.packageName, 0).versionName }.getOrNull()
            out.line("  ${it.serviceInfo.packageName}/${it.serviceInfo.name}（版本 $v，需要權限 ${it.serviceInfo.permission ?: "無"}）")
        }
        out.line("isRecognitionAvailable=${SpeechRecognizer.isRecognitionAvailable(context)}，" +
            "isOnDeviceRecognitionAvailable=${SpeechRecognizer.isOnDeviceRecognitionAvailable(context)}")
        val pcm = pcm16(args.getString("wav")!!)
        val main = Handler(Looper.getMainLooper())
        // 要測的辨識器：預設、每一個找到的服務（指定元件）、「只在手機上」
        val targets = buildList<Triple<String, Boolean, () -> SpeechRecognizer>> {
            add(Triple("預設（createSpeechRecognizer）", false) { SpeechRecognizer.createSpeechRecognizer(context) })
            for (sv in services) {
                val cn = android.content.ComponentName(sv.serviceInfo.packageName, sv.serviceInfo.name)
                if (cn.packageName == context.packageName || cn.packageName == "com.anthropic.claude") continue
                add(Triple("指定 ${cn.flattenToShortString()}", false) { SpeechRecognizer.createSpeechRecognizer(context, cn) })
            }
            if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
                add(Triple("只在手機上（createOnDeviceSpeechRecognizer）", true) { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) })
        }
        for ((label, onDevice, factory) in targets) {
            out.line()
            out.line("── $label ──")
            var rec: SpeechRecognizer? = null
            val created = CountDownLatch(1)
            main.post {
                rec = runCatching(factory).onFailure { out.line("!! 建立失敗：$it") }.getOrNull()
                created.countDown()
            }
            created.await(10, TimeUnit.SECONDS)
            val r = rec ?: continue
            val base = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ja-JP")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
            // 語言支援；只在手機上的辨識器沒有日文模型就要求下載，最多等 90 秒
            fun support(): RecognitionSupport? {
                val l = CountDownLatch(1)
                var res: RecognitionSupport? = null
                main.post {
                    runCatching {
                        r.checkRecognitionSupport(base, context.mainExecutor, object : RecognitionSupportCallback {
                            override fun onSupportResult(s: RecognitionSupport) { res = s; l.countDown() }
                            override fun onError(error: Int) { out.line("checkRecognitionSupport 錯誤：${errName(error)}"); l.countDown() }
                        })
                    }.onFailure { out.line("checkRecognitionSupport 例外：$it"); l.countDown() }
                }
                l.await(20, TimeUnit.SECONDS)
                return res
            }
            fun ja(s: RecognitionSupport) = "已安裝 ${s.installedOnDeviceLanguages.filter { it.startsWith("ja") }}，" +
                "等待下載 ${s.pendingOnDeviceLanguages.filter { it.startsWith("ja") }}，" +
                "可下載 ${s.supportedOnDeviceLanguages.filter { it.startsWith("ja") }}，線上 ${s.onlineLanguages.filter { it.startsWith("ja") }}"
            var sup = support()
            sup?.let { out.line("ja 支援：${ja(it)}；已安裝的全部語言：${it.installedOnDeviceLanguages.joinToString().ifEmpty { "（無）" }}") }
            if (onDevice && sup != null && sup.installedOnDeviceLanguages.none { it.startsWith("ja") } &&
                (sup.supportedOnDeviceLanguages + sup.pendingOnDeviceLanguages).any { it.startsWith("ja") }) {
                main.post {
                    runCatching { r.triggerModelDownload(base); out.line("已要求下載日文模型（triggerModelDownload）") }
                        .onFailure { out.line("triggerModelDownload 失敗：$it") }
                }
                var waited = 0
                while (waited < 90) {
                    Thread.sleep(5000); waited += 5
                    sup = support() ?: break
                    if (sup.installedOnDeviceLanguages.any { it.startsWith("ja") }) break
                }
                out.line("等了 $waited 秒：${sup?.let { ja(it) } ?: "查不到"}")
            }
            // 把錄音從 pipe 照即時速度餵進去（API 33 的 EXTRA_AUDIO_SOURCE），不經過麥克風、不經過畫面
            val pipe = ParcelFileDescriptor.createPipe()
            val intent = Intent(base)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
            val done = CountDownLatch(1)
            val t0 = System.nanoTime()
            fun t() = "%.2fs".format((System.nanoTime() - t0) / 1e9)
            var lastPartial = ""
            var firstText = -1.0
            main.post {
                r.setRecognitionListener(object : RecognitionListener {
                    var shown = 0
                    override fun onReadyForSpeech(p: Bundle?) { out.line("${t()} 準備好了") }
                    override fun onBeginningOfSpeech() { out.line("${t()} 偵測到開始說話") }
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() { out.line("${t()} 說話結束") }
                    override fun onError(e: Int) { out.line("${t()} !! 錯誤：${errName(e)}"); done.countDown() }
                    override fun onResults(b: Bundle?) {
                        val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        out.line("${t()} 最終結果：${text.ifEmpty { "（空）" }}")
                        if (text.isEmpty() && lastPartial.isNotEmpty()) out.line("  最後的部分結果：$lastPartial")
                        if (text.isNotEmpty() || lastPartial.isNotEmpty()) result.putBoolean(Jobs.R_OK, true)
                        done.countDown()
                    }
                    override fun onPartialResults(b: Bundle?) {
                        val p = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        if (p.isEmpty() || p == lastPartial) return
                        if (firstText < 0) firstText = (System.nanoTime() - t0) / 1e9
                        lastPartial = p
                        if (shown++ < 20) out.line("${t()} 部分：$p")
                    }
                    override fun onEvent(type: Int, p: Bundle?) {}
                })
                runCatching { r.startListening(intent) }.onFailure { out.line("!! startListening 例外：$it"); done.countDown() }
            }
            Thread {
                runCatching {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { os ->
                        var i = 0
                        while (i < pcm.size) { val n = minOf(3200, pcm.size - i); os.write(pcm, i, n); i += n; Thread.sleep(100) }
                        os.write(ByteArray(48000))
                    }
                }
            }.start()
            if (!done.await(45, TimeUnit.SECONDS)) out.line("（45 秒內沒有最終結果；最後的部分結果：${lastPartial.ifEmpty { "（無）" }}）")
            if (firstText >= 0) out.line("第一段文字出現：開始送錄音後 %.2f 秒（錄音 %.1f 秒，照即時速度送）".format(firstText, pcm.size / 32000.0))
            main.post { runCatching { r.destroy() } }
            Thread.sleep(800)
        }
    }

    private fun errName(e: Int) = when (e) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NETWORK -> "NETWORK"
        SpeechRecognizer.ERROR_AUDIO -> "AUDIO"
        SpeechRecognizer.ERROR_SERVER -> "SERVER"
        SpeechRecognizer.ERROR_CLIENT -> "CLIENT"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "INSUFFICIENT_PERMISSIONS（要麥克風權限）"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "LANGUAGE_NOT_SUPPORTED"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "LANGUAGE_UNAVAILABLE（語言模型還沒下載）"
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "SERVER_DISCONNECTED"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "TOO_MANY_REQUESTS"
        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "CANNOT_CHECK_SUPPORT"
        SpeechRecognizer.ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS -> "CANNOT_LISTEN_TO_DOWNLOAD_EVENTS"
        else -> "代碼 $e"
    }

    // ── v0.9.5：Android 即時字幕（Android System Intelligence）──

    /**
     * 即時字幕沒有給其他 App 呼叫的介面，所以用無障礙服務（[CaptionService]）讀它顯示在螢幕上的文字：
     * 在 App 裡播放日文測試錄音（重複 3 次），記錄字幕每次變化的時間與內容。
     * 需要使用者自己：開啟「即時字幕」、在「設定 → 無障礙」開啟「推論探測」的服務。
     */
    fun liveCaption(context: Context, args: Bundle, out: Out, result: Bundle) {
        val cr = context.contentResolver
        val odi = runCatching { android.provider.Settings.Secure.getString(cr, "odi_captions_enabled") }.getOrNull()
        out.line("即時字幕設定（odi_captions_enabled）：${odi ?: "讀不到"}（1＝開）")
        val asi = runCatching { context.packageManager.getApplicationInfo("com.google.android.as", 0).enabled }.getOrNull()
        out.line("Android System Intelligence：${when (asi) { true -> "已啟用"; false -> "已停用"; null -> "沒有安裝" }}")
        if (!CaptionService.enabled(context)) {
            out.line("!! 推論探測的無障礙服務沒有開：請到「設定 → 無障礙 → 已下載的應用程式（或已安裝的服務）→ 推論探測」開啟，再重跑這一項")
            return
        }
        val am = context.getSystemService(android.media.AudioManager::class.java)
        out.line("媒體音量：${am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)}/${am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)}")
        val wav = args.getString("wav")!!
        val log = File(context.filesDir, CaptionService.LOG_FILE).apply { delete() }
        val arm = File(context.filesDir, CaptionService.ARM_FILE).apply { writeText("1") }
        val starts = mutableListOf<Long>()
        try {
            Thread.sleep(1500)
            repeat(3) {
                val mp = android.media.MediaPlayer()
                try {
                    mp.setAudioAttributes(android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    mp.setDataSource(wav)
                    mp.prepare()
                    starts += System.currentTimeMillis()
                    mp.start()
                    val until = System.currentTimeMillis() + 15_000
                    while (mp.isPlaying && System.currentTimeMillis() < until) Thread.sleep(50)
                } finally {
                    runCatching { mp.release() }
                }
                Thread.sleep(1500)
            }
            Thread.sleep(3000)
        } finally {
            arm.delete()
        }
        val t0 = starts.firstOrNull() ?: return
        val lines = runCatching { log.readLines() }.getOrDefault(emptyList())
        out.line("播放 3 次測試錄音（${File(wav).name}，每次 7.2 秒），開始時間（秒）：${starts.joinToString { "%.1f".format((it - t0) / 1000.0) }}")
        val windows = lines.filter { it.split('\t').getOrNull(1) == "#window" }.map { it.split('\t')[2] }
        out.line("測試期間螢幕上的視窗（只記套件名稱）：${windows.joinToString().ifEmpty { "（沒有）" }}")
        val caps = lines.filter { it.split('\t').getOrNull(1) != "#window" }
        if (caps.isEmpty()) {
            out.line("!! 沒有讀到即時字幕的文字（即時字幕沒開？或字幕視窗不是 com.google.android.as 的？上面列了當時的視窗）")
            return
        }
        out.line("字幕變化（距離第一次開始播放的秒數｜文字）：")
        caps.take(120).forEach { l ->
            val p = l.split('\t')
            out.line("  %5.2f｜%s".format((p[0].toLong() - t0) / 1000.0, p.getOrElse(2) { "" }.take(200)))
        }
        val first = (caps.first().split('\t')[0].toLong() - t0) / 1000.0
        out.line("第一段字幕出現：播放後 %.2f 秒；共 %d 次變化；最後的字幕：%s".format(first, caps.size, caps.last().split('\t').getOrElse(2) { "" }.take(300)))
        result.putBoolean(Jobs.R_OK, true)
    }

    // ── 廠商 AI 盤點（只讀）──

    private val DETAIL_PKGS = setOf("com.google.android.as", "com.google.android.as.oss", "com.google.android.tts")
    private val SPEECHY = Regex("RECORD_AUDIO|CAPTURE_AUDIO|SPEECH|CAPTION|RECOGNI|HOTWORD|SOUND_TRIGGER", RegexOption.IGNORE_CASE)
    private val INTEREST = Regex("asus|aicore|android\\.as$|google\\.android\\.as|tts|speech|caption|transcri|translat|recorder|qti|qualcomm|snpe|llm|genie|nnapi|aiservice|ai\\.|\\.ai", RegexOption.IGNORE_CASE)
    private val MODEL_EXT = Regex("\\.(tflite|onnx|ort|bin|dlc|qnn|serialized|gguf|pte|mnn|ctx|model|pb|param|data|weights|safetensors|so)$", RegexOption.IGNORE_CASE)

    fun vendorAi(context: Context, args: Bundle, out: Out, result: Bundle) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SERVICES or PackageManager.GET_PROVIDERS or PackageManager.GET_ACTIVITIES or
            PackageManager.GET_RECEIVERS or PackageManager.GET_PERMISSIONS
        val pkgs = pm.getInstalledPackages(0).map { it.packageName }.filter { INTEREST.containsMatchIn(it) }.sorted()
        out.line("看得到的套件共 ${pm.getInstalledPackages(0).size} 個，名稱像 AI／語音／翻譯／ASUS／Qualcomm 的 ${pkgs.size} 個")
        for (p in pkgs) {
            val info = runCatching { pm.getPackageInfo(p, flags) }.getOrNull() ?: continue
            val ai = info.applicationInfo ?: continue
            val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault("")
            val sys = (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            out.line()
            out.line("■ $p「$label」版本 ${info.versionName}${if (sys) "（系統）" else ""}")
            if (p in DETAIL_PKGS) {
                // 0.9.5：這幾個連沒對外開放的元件也列出來（找語音辨識、字幕相關的）
                fun ex(e: Boolean) = if (e) "對外" else "不對外"
                info.services?.forEach { out.line("  服務（${ex(it.exported)}）${it.name}${it.permission?.let { p2 -> "（需要 $p2）" } ?: ""}") }
                info.providers?.forEach { out.line("  提供者（${ex(it.exported)}）${it.authority}${(it.readPermission ?: it.writePermission)?.let { p2 -> "（需要 $p2）" } ?: ""}") }
                info.receivers?.filter { it.exported }?.forEach { out.line("  接收器（對外）${it.name}${it.permission?.let { p2 -> "（需要 $p2）" } ?: ""}") }
                val req = info.requestedPermissions?.filter { SPEECHY.containsMatchIn(it) }.orEmpty()
                if (req.isNotEmpty()) out.line("  它要求的相關權限：${req.joinToString()}")
                for (action in listOf(RecognitionService.SERVICE_INTERFACE, "android.service.voice.VoiceInteractionService",
                    "android.service.voice.HotwordDetectionService", "android.service.contentcapture.ContentCaptureService")) {
                    pm.queryIntentServices(Intent(action).setPackage(p), 0).forEach { out.line("  實作 $action：${it.serviceInfo.name}") }
                }
            }
            val exported = buildList {
                info.services?.filter { it.exported }?.forEach { add("服務 ${it.name}${it.permission?.let { p2 -> "（需要 $p2）" } ?: ""}") }
                info.providers?.filter { it.exported }?.forEach { add("提供者 ${it.authority}${(it.readPermission ?: it.writePermission)?.let { p2 -> "（需要 $p2）" } ?: ""}") }
                info.activities?.filter { it.exported }?.forEach { add("畫面 ${it.name}${it.permission?.let { p2 -> "（需要 $p2）" } ?: ""}") }
            }
            exported.take(25).forEach { out.line("  對外：$it") }
            if (exported.size > 25) out.line("  對外：…另外 ${exported.size - 25} 個")
            info.permissions?.take(10)?.forEach { out.line("  定義權限：${it.name}（保護等級 ${it.protection}）") }
            val apks = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
            for (apk in apks) {
                val f = File(apk)
                if (!f.canRead()) { out.line("  安裝檔 ${f.name}：讀不到"); continue }
                runCatching {
                    ZipFile(f).use { z ->
                        val entries = z.entries().toList()
                        val models = entries.filter { !it.isDirectory && (MODEL_EXT.containsMatchIn(it.name) || it.size > 8_000_000) }
                            .filter { !it.name.endsWith(".so") || it.size > 2_000_000 }
                            .sortedByDescending { it.size }
                        out.line("  安裝檔 ${f.name}：${SysInfo.mib(f.length())}，${entries.size} 個檔案")
                        models.take(30).forEach { out.line("    ${it.name}  ${SysInfo.mib(it.size)}") }
                        val libs = entries.filter { it.name.startsWith("lib/arm64") }.map { it.name.substringAfterLast('/') }
                        if (libs.isNotEmpty()) out.line("    原生函式庫：${libs.take(40).joinToString()}")
                    }
                }.onFailure { out.line("  安裝檔 ${f.name}：$it") }
            }
        }
    }
}
