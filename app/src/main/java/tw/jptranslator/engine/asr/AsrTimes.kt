package tw.jptranslator.engine.asr

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tw.jptranslator.models.UseCase
import java.io.File

/** 一個語音模型在一種用法裡的運作時間（都是毫秒）。 */
@Serializable
data class AsrTime(
    val model: String,
    val useCase: UseCase,
    /** 整句的正式辨識：幾句、聲音共多長、共花多久、最久的一句花多久。 */
    val sentences: Int = 0,
    val audioMs: Long = 0,
    val decodeMs: Long = 0,
    val slowestMs: Long = 0,
    /** 最近幾句各花多久（算中位數用）。 */
    val recent: List<Long> = emptyList(),
    /** 說話途中的即時預覽：幾次、共花多久。 */
    val previews: Int = 0,
    val previewMs: Long = 0,
    /** 最近一次載入花多久。 */
    val loadMs: Long = 0,
    /** 說完（正式判斷停頓）到字出來、到譯文出來，各等多久。提前辨識和翻譯猜對的話會是 0。 */
    val heard: Int = 0,
    val heardMs: Long = 0,
    val translated: Int = 0,
    val translatedMs: Long = 0,
) {
    val medianMs: Long get() = recent.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }

    /** 一秒的聲音要算幾秒；越小越快，超過 1 就跟不上。 */
    val perSecond: Double get() = if (audioMs == 0L) 0.0 else decodeMs.toDouble() / audioMs
}

/**
 * 語音辨識實際使用時的運作時間：每個模型、每種用法各記一份，顯示在「設定 → 實驗」，可以複製。
 * 只記時間和次數，不記聲音和文字。寫進 [file]，關掉 App 也還在。
 */
class AsrTimes(private val file: File?) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _all = MutableStateFlow(read())
    val all: StateFlow<List<AsrTime>> = _all.asStateFlow()
    private var savedAt = 0L

    private fun read(): List<AsrTime> =
        runCatching { file?.takeIf { it.isFile }?.let { json.decodeFromString<List<AsrTime>>(it.readText()) } }.getOrNull().orEmpty()

    fun sentence(model: String, useCase: UseCase, audioMs: Long, ms: Long) = change(model, useCase) {
        it.copy(
            sentences = it.sentences + 1, audioMs = it.audioMs + audioMs, decodeMs = it.decodeMs + ms,
            slowestMs = maxOf(it.slowestMs, ms), recent = (it.recent + ms).takeLast(RECENT),
        )
    }

    fun preview(model: String, useCase: UseCase, ms: Long) = change(model, useCase) { it.copy(previews = it.previews + 1, previewMs = it.previewMs + ms) }

    fun loaded(model: String, useCase: UseCase, ms: Long) = change(model, useCase) { it.copy(loadMs = ms) }

    /** 字出來了；[endedAt] 是判斷說完的時間（System.nanoTime）。 */
    fun heard(model: String, useCase: UseCase, endedAt: Long) {
        val ms = since(endedAt)
        change(model, useCase) { it.copy(heard = it.heard + 1, heardMs = it.heardMs + ms) }
    }

    /** 譯文出來了。 */
    fun translated(model: String, useCase: UseCase, endedAt: Long) {
        val ms = since(endedAt)
        change(model, useCase) { it.copy(translated = it.translated + 1, translatedMs = it.translatedMs + ms) }
    }

    private fun since(nanos: Long) = ((System.nanoTime() - nanos) / 1_000_000).coerceAtLeast(0)

    @Synchronized
    private fun change(model: String, useCase: UseCase, edit: (AsrTime) -> AsrTime) {
        if (model.isEmpty()) return
        val list = _all.value
        val old = list.firstOrNull { it.model == model && it.useCase == useCase }
        _all.value = if (old == null) list + edit(AsrTime(model, useCase)) else list.map { if (it === old) edit(old) else it }
        // 一直在聽的時候不要每句都寫檔；最後幾句沒寫到也沒關係
        val now = System.currentTimeMillis()
        if (now - savedAt > SAVE_EVERY_MS) {
            savedAt = now
            save()
        }
    }

    @Synchronized
    fun save() {
        runCatching { file?.writeText(json.encodeToString(_all.value)) }
    }

    @Synchronized
    fun clear() {
        _all.value = emptyList()
        runCatching { file?.delete() }
    }

    /** 一個模型一種用法一段文字；[name]：模型 id → 顯示的名稱。 */
    fun report(name: (String) -> String): String = _all.value.joinToString("\n") { t -> "${name(t.model)}（${t.useCase.label}）：${line(t)}" }

    companion object {
        private const val RECENT = 100
        private const val SAVE_EVERY_MS = 5_000L

        private fun sec(ms: Long) = "%.2f 秒".format(ms / 1000.0)

        fun line(t: AsrTime): String = buildList {
            if (t.sentences > 0) {
                add("${t.sentences} 句，平均每句聲音 ${"%.1f".format(t.audioMs / 1000.0 / t.sentences)} 秒、辨識中位數 ${sec(t.medianMs)}、最久 ${sec(t.slowestMs)}")
                add("一秒聲音算 ${"%.3f".format(t.perSecond)} 秒")
            }
            if (t.previews > 0) add("即時預覽 ${t.previews} 次，平均 ${sec(t.previewMs / t.previews)}")
            if (t.heard > 0) add("說完到出字平均 ${sec(t.heardMs / t.heard)}")
            if (t.translated > 0) add("說完到譯文平均 ${sec(t.translatedMs / t.translated)}")
            if (t.loadMs > 0) add("載入 ${sec(t.loadMs)}")
        }.joinToString("；")
    }
}
