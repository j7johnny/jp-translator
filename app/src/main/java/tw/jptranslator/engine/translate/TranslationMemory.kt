package tw.jptranslator.engine.translate

import tw.jptranslator.core.MemoryMode
import tw.jptranslator.models.UseCase
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「記住翻過的句子」：相機、螢幕、即時字幕會反覆看到、聽到同樣的字，翻過的要不要記、記多久由使用者決定（[MemoryMode]）。
 *
 * - 不紀錄：什麼都不記，每次都重新翻。
 * - 只在這一次使用：記在記憶體裡，那個功能「這一次使用」結束（[end]）就清空。三個功能各記各的。
 * - 跨次保留：另外寫進手機（[TranslationStore]），下次直接用。
 *
 * 「這一次使用」什麼時候開始、結束由各功能決定：相機是進入、離開相機分頁；螢幕和字幕是按開始、按停止。
 *
 * 鍵由 [TranslationService] 組，包含會影響譯文的所有東西：誰翻的（哪個本機模型或哪個雲端服務的哪個模型）、方向、
 * 要不要轉台灣用語、這一句用到的名詞表的詞。所以換了模型，同樣的字會重翻；換回來又能直接用。
 *
 * 純邏輯（[store] 之外不碰檔案），不碰 Android。
 */
class TranslationMemory(
    private val store: TranslationStore?,
    private val mode: () -> MemoryMode,
    /** 一個功能一次最多記幾句（滿了丟最久沒用到的）。 */
    private val sessionMax: Int = 2000,
) {
    /** 一個功能這一次使用以來：新翻了幾句、從這一次的紀錄拿了幾句、從跨次的紀錄拿了幾句。 */
    data class Counts(val fresh: Int = 0, val session: Int = 0, val kept: Int = 0) {
        val total: Int get() = fresh + session + kept

        /** 「新翻 1・這一次 2・跨次 1」。 */
        fun label(): String = "新翻 $fresh・這一次 $session・跨次 $kept"
    }

    private class Session(max: Int) {
        val map = object : LinkedHashMap<String, Translation>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Translation>?): Boolean = size > max
        }
        val fresh = AtomicInteger()
        val session = AtomicInteger()
        val kept = AtomicInteger()
    }

    private val sessions = ConcurrentHashMap<UseCase, Session>()

    private fun session(useCase: UseCase) = sessions.getOrPut(useCase) { Session(sessionMax) }

    /** [useCase] 的一次使用開始：之前留著的全部清掉，計數歸零。 */
    fun begin(useCase: UseCase) {
        sessions[useCase] = Session(sessionMax)
    }

    /** [useCase] 的這一次使用結束：記憶體裡的清空（跨次保留的在檔案裡，不受影響）。 */
    fun end(useCase: UseCase) {
        sessions.remove(useCase)
    }

    /** 記憶體裡現在替 [useCase] 記了幾句（測試、除錯資訊用）。 */
    fun sessionSize(useCase: UseCase): Int = sessions[useCase]?.let { s -> synchronized(s.map) { s.map.size } } ?: 0

    fun counts(useCase: UseCase): Counts = sessions[useCase]?.let { Counts(it.fresh.get(), it.session.get(), it.kept.get()) } ?: Counts()

    /** 這次開 App 以來從跨次的紀錄拿了幾次。 */
    val keptHits: Int get() = store?.hits ?: 0

    /**
     * 翻過了嗎？有就回傳（標上是從哪裡拿的）。會讀檔，要在背景執行緒呼叫。
     * [key]：見類別說明。
     */
    fun get(useCase: UseCase, key: String): Translation? {
        val m = mode()
        if (m == MemoryMode.OFF) return null
        val s = session(useCase)
        synchronized(s.map) { s.map[key] }?.let {
            s.session.incrementAndGet()
            return it.from(Origin.SESSION)
        }
        val store = store
        if (m != MemoryMode.KEEP || store == null) return null
        val e = runCatching { store.get(storeKey(useCase, key)) }.getOrNull() ?: return null
        val t = Translation(e.text, e.engine, local = !e.engine.startsWith(CLOUD_PREFIX), info = TranslationInfo(model = e.engine.removePrefix(CLOUD_PREFIX), device = null, origin = Origin.KEPT))
        synchronized(s.map) { s.map[key] = t }
        s.kept.incrementAndGet()
        return t
    }

    /** 記下剛翻好的一句。會寫檔，要在背景執行緒呼叫。 */
    fun put(useCase: UseCase, key: String, t: Translation) {
        val m = mode()
        val s = session(useCase)
        s.fresh.incrementAndGet()
        if (m == MemoryMode.OFF) return
        synchronized(s.map) { s.map[key] = t }
        val store = store
        if (m == MemoryMode.KEEP && store != null) {
            val name = (if (t.local) "" else CLOUD_PREFIX) + (t.info?.model ?: t.engineLabel)
            runCatching { store.put(storeKey(useCase, key), TranslationStore.Entry(t.text, name)) }
        }
    }

    /** 沒有經過紀錄、直接翻的也算一句新翻（不紀錄時的計數）。 */
    fun noteFresh(useCase: UseCase) {
        session(useCase).fresh.incrementAndGet()
    }

    /** 跨次的紀錄現在有幾句、佔多少位元組。會讀檔。 */
    fun keptSize(): Int = runCatching { store?.size() }.getOrNull() ?: 0

    fun keptBytes(): Long = runCatching { store?.bytes() }.getOrNull() ?: 0

    val keptMax: Int get() = store?.maxEntries ?: 0

    /** 把跨次的紀錄全部刪掉（按「清除紀錄」、或設定改成另外兩種時）；回傳刪了幾句。記憶體裡的也一起清。 */
    fun clearKept(): Int {
        val n = runCatching { store?.clear() }.getOrNull() ?: 0
        sessions.values.forEach { s -> synchronized(s.map) { s.map.clear() } }
        return n
    }

    private fun storeKey(useCase: UseCase, key: String) = "${useCase.name}|$key"

    private companion object {
        /** 存檔時雲端翻的在名稱前面加這個（讀回來才知道是不是本機翻的）。 */
        const val CLOUD_PREFIX = "雲端・"
    }
}
