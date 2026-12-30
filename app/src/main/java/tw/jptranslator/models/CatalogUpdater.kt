package tw.jptranslator.models

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.ModelPack
import tw.jptranslator.core.SettingsStore
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 線上模型清單現在的樣子（下載內容頁上顯示）。 */
data class CatalogState(
    /** 清單的日期；空的是用 App 內建的。 */
    val updated: String = "",
    val checking: Boolean = false,
    /** 最近一次檢查成功的時間，0 是還沒有過。 */
    val checkedAt: Long = 0,
    val error: String? = null,
    /** 清單上有幾個模型要更新 App 才能用。 */
    val needsApp: Int = 0,
)

/** 推薦換了：[from] 已經下載、還在用，[to] 還沒下載。 */
data class PickChange(val from: ModelSpec, val to: ModelSpec, val useCases: List<UseCase>)

/** 有新的推薦，等使用者決定。[note]：這次改了什麼。 */
data class PickUpdate(val changes: List<PickChange>, val note: String) {
    val bytes: Long get() = changes.map { it.to }.distinctBy { it.id }.sumOf { it.totalBytes }
}

/**
 * 從 GitHub Pages 讀推薦的模型和下載點（site/models.json），存在手機裡，連不上就用上次的；從來沒讀到過就用 App 內建的。
 *
 * 只在和下載有關的時候讀：打開「下載內容」、模型庫、第一次使用的導引，或真的要開始下載。平常不連線。
 *
 * 推薦換了的時候，已經下載舊的那一個的人先照舊（[LiveCatalog.held]），由 [update] 提示；按了更新才換過去。
 */
class CatalogUpdater(
    private val dir: File,
    private val appVersion: Int,
    private val scope: CoroutineScope,
    /** 清單的網址，照順序試。截圖測試會清空，才不會真的連線。 */
    internal var urls: List<String> = URLS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 和清單一起存的：哪幾樣先照舊、哪一版的提示按過「先不要」。 */
    @Serializable
    private data class Saved(val checkedAt: Long = 0, val held: Map<String, String> = emptyMap(), val dismissed: Long = 0)

    private val file = File(dir, "models.json")
    private val savedFile = File(dir, "state.json")
    private var saved = runCatching { Catalogs.json.decodeFromString<Saved>(savedFile.readText()) }.getOrDefault(Saved())

    /** 手上的清單（App 打開時是上次存的）。比 App 內建的舊就不用：更新 App 之後內建的可能比較新。 */
    var remote: RemoteCatalog? = runCatching { Catalogs.parse(file.readText(), appVersion) }.getOrNull()?.takeIf { it.revision >= Catalogs.BUILT_IN_REVISION }
        private set

    private val _state = MutableStateFlow(stateOf(remote))
    val state: StateFlow<CatalogState> = _state.asStateFlow()

    private val _update = MutableStateFlow<PickUpdate?>(null)
    val update: StateFlow<PickUpdate?> = _update.asStateFlow()

    private lateinit var models: ModelManager
    private lateinit var pack: () -> ModelPack
    private val lock = Mutex()
    private var triedAt = 0L

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()

    init {
        LiveCatalog.remote = remote
        LiveCatalog.held = saved.held
    }

    /** 接上模型和設定（[ModelManager] 建構時就要用到 [remote]，所以分兩步）。 */
    fun attach(models: ModelManager, settings: SettingsStore) {
        attach(models) { settings.current.pack }
        // 換了組合：新的組合直接照最新的推薦，之前先照舊的不算了
        scope.launch { settings.state.map { it.pack }.distinctUntilChanged().collect { settle(emptyMap()) } }
        // 下載或刪除之後重新看一次：舊的刪掉了、新的已經下載了，就不用再提示
        scope.launch { models.states.map { s -> s.filterValues { it == InstallState.Installed }.keys }.distinctUntilChanged().collect { settle(emptyMap()) } }
    }

    internal fun attach(models: ModelManager, pack: () -> ModelPack) {
        this.models = models
        this.pack = pack
        models.beforeDownload = { refresh(BEFORE_DOWNLOAD_MS) }
        settle(emptyMap())
    }

    /** 超過 [maxAgeMs] 沒檢查才檢查（0 是馬上）。不丟例外，結果在 [state]。 */
    suspend fun refresh(maxAgeMs: Long = PAGE_MS) = lock.withLock {
        val now = clock()
        // 手機的時間被往回調過的話，算出來是負的：當作要檢查
        if (maxAgeMs > 0 && (now - saved.checkedAt in 0 until maxAgeMs || now - triedAt in 0 until RETRY_MS)) return@withLock
        triedAt = now
        _state.update { it.copy(checking = true, error = null) }
        try {
            val newest = maxOf(remote?.revision ?: 0, Catalogs.BUILT_IN_REVISION)
            val (text, next) = withContext(Dispatchers.IO) { fetch(newest) }
            saved = saved.copy(checkedAt = now)
            if (next.revision >= newest) {
                if (next.revision != remote?.revision) AppLog.i("模型清單", "更新到 ${next.revision}・${next.models.size} 個模型")
                next.problems.forEach { AppLog.w("模型清單", "略過：$it") }
                withContext(Dispatchers.IO) { writeSafely(file, text) }
                apply(next)
            }
            save()
            _state.value = stateOf(remote)
        } catch (e: CancellationException) {
            _state.update { it.copy(checking = false) }
            throw e
        } catch (e: Exception) {
            AppLog.w("模型清單", "讀不到線上清單：$e")
            _state.update { it.copy(checking = false, error = if (e is CatalogException) e.message else "連不上線上清單") }
        }
    }

    fun refreshAsync(maxAgeMs: Long = PAGE_MS) {
        scope.launch { refresh(maxAgeMs) }
    }

    /** 換成新的推薦，並下載還沒有的。下載完之前照樣用舊的。 */
    fun accept() {
        val ids = _update.value?.changes?.map { it.to.id }.orEmpty()
        setHeld(emptyMap())
        // 推薦的模型只會一個方向時，另一個方向要用的也要有
        val pack = pack()
        val also = ids.filter(LiveCatalog::oneWay).flatMap { UseCase.entries.mapNotNull { u -> Recommended.otherWay(u, pack) } }
        models.downloadAll((ids + also).distinct())
    }

    /** 先不要：這一版的推薦不再提示，繼續用現在的。 */
    fun later() {
        saved = saved.copy(dismissed = remote?.revision ?: 0)
        save()
        _update.value = null
    }

    private fun apply(next: RemoteCatalog) {
        val before = current()
        remote = next
        LiveCatalog.remote = next
        models.applyCatalog(next)
        settle(before)
    }

    /** 現在的組合每一樣用的是哪一個（還在照舊的也算）。 */
    private fun current(): Map<String, String> {
        val pack = pack()
        return UseCase.entries.flatMap { u ->
            ModePlan.slots(u).mapNotNull { slot -> Recommended.model(u, slot, pack)?.let { Catalogs.pickKey(pack, u, slot.name) to it } }
        }.toMap()
    }

    /**
     * 決定哪幾樣先照舊：原本推薦的（[before]，或已經在照舊的）下載過、還能用，新推薦的還沒下載。
     * 其他的直接照新的——反正都還沒下載，或兩個都有了。
     */
    @Synchronized
    private fun settle(before: Map<String, String>) {
        val prefix = pack().name + "."
        val old = before + LiveCatalog.held
        val keep = old.filter { (key, id) ->
            val latest = LiveCatalog.latest(key) ?: return@filter false
            val spec = models.spec(id)
            key.startsWith(prefix) && latest != id && spec != null && !spec.retired && models.isInstalled(spec) && !models.isInstalled(latest)
        }
        setHeld(keep)
    }

    private fun setHeld(held: Map<String, String>) {
        if (held != saved.held || held != LiveCatalog.held) {
            LiveCatalog.held = held
            saved = saved.copy(held = held)
            save()
            // 建議變了：畫面要重算
            models.applyCatalog(remote)
        }
        val r = remote
        _update.value = if (r == null || held.isEmpty() || r.revision == saved.dismissed) null else {
            val changes = held.entries.groupBy({ it.value to LiveCatalog.latest(it.key) }, { it.key.split('.')[1] }).mapNotNull { (ids, uses) ->
                val from = models.spec(ids.first) ?: return@mapNotNull null
                val to = models.spec(ids.second) ?: return@mapNotNull null
                PickChange(from, to, uses.map(UseCase::valueOf).sorted())
            }
            changes.takeIf { it.isNotEmpty() }?.let { PickUpdate(it, r.note) }
        }
    }

    /** 照順序試每一個網址，第一個讀得懂的就用；比手上的（[newest]）舊的話（網頁剛更新、還沒散佈完）再試下一個。 */
    private fun fetch(newest: Long): Pair<String, RemoteCatalog> {
        var last: Exception? = null
        var old: Pair<String, RemoteCatalog>? = null
        for (url in urls) {
            try {
                val request = Request.Builder().url(url).header("User-Agent", "JpTranslator-Android").build()
                val text = http.newCall(request).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    val source = r.body?.source() ?: throw IOException("沒有內容")
                    if (source.request(MAX_BYTES + 1)) throw IOException("清單太大")
                    source.readUtf8()
                }
                val found = text to Catalogs.parse(text, appVersion)
                if (found.second.revision >= newest) return found
                if (old == null) old = found
            } catch (e: CatalogException) {
                last = e
            } catch (e: IOException) {
                if (last !is CatalogException) last = e
            }
        }
        return old ?: throw last ?: IOException("沒有網址")
    }

    private fun save() {
        runCatching { writeSafely(savedFile, Catalogs.json.encodeToString(Saved.serializer(), saved)) }.onFailure { AppLog.w("模型清單", "存不下來：$it") }
    }

    /** 先寫到旁邊再換過去：寫到一半被關掉，也不會留下壞掉的檔案。 */
    @Synchronized
    private fun writeSafely(target: File, text: String) {
        dir.mkdirs()
        val tmp = File(dir, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) throw IOException("不能寫入 ${target.name}")
    }

    private fun stateOf(r: RemoteCatalog?) = CatalogState(updated = r?.updated.orEmpty(), checkedAt = saved.checkedAt, needsApp = r?.needsApp?.size ?: 0)

    companion object {
        /** 給人看的網頁（site/index.html）。 */
        const val PAGE_URL = "https://j7johnny.github.io/rice-ball-translator/"

        /** 先讀 GitHub Pages；還沒開、或暫時掛掉就直接讀 main 分支上的同一個檔案。 */
        val URLS = listOf(
            "https://j7johnny.github.io/rice-ball-translator/models.json",
            "https://raw.githubusercontent.com/j7johnny/rice-ball-translator/main/site/models.json",
        )

        /** 打開和模型有關的頁面時，一小時內檢查過就不再連。 */
        const val PAGE_MS = 60 * 60_000L

        /** 開始下載之前，十分鐘內檢查過就不再連。 */
        const val BEFORE_DOWNLOAD_MS = 10 * 60_000L

        /** 剛剛才失敗過：不要每一個檔案都等一次逾時。 */
        private const val RETRY_MS = 60_000L
        private const val MAX_BYTES = 2L * 1024 * 1024
    }
}
