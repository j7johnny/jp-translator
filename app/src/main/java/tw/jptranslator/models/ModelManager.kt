package tw.jptranslator.models

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import tw.jptranslator.core.AppLog
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

sealed interface InstallState {
    data object NotInstalled : InstallState
    /** [waiting]：連線中斷，正在等一下自己接著下載（不用人按）。 */
    data class Downloading(val downloaded: Long, val total: Long, val waiting: Boolean = false) : InstallState {
        val fraction: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
    }
    data object Installed : InstallState
    data class Failed(val message: String) : InstallState
}

/** 使用者匯入的 GGUF 模型。 */
@Serializable
data class CustomModel(
    val id: String,
    val name: String,
    val fileName: String,
    val size: Long,
    val promptStyle: PromptStyle,
)

/**
 * 管理模型檔案：下載（可續傳）、匯入、刪除、查詢是否已安裝。
 *
 * 模型放在 App 專屬的外部儲存空間（Android/data/tw.jptranslator/files/models），
 * 不需要儲存權限，解除安裝 App 時會一併刪除。
 */
class ModelManager(
    private val context: Context,
    private val scope: CoroutineScope,
    /** 上次存下來的線上清單（之後換新的用 [applyCatalog]）。 */
    private var remote: RemoteCatalog? = null,
) {

    /**
     * 不用下載的模型這支手機能不能用（例如手機內建的語音辨識要有 Android System Intelligence）。
     * 由 AppGraph 設定；預設都能用。
     * 要宣告在最前面：建構時的 init 就會呼叫 [isInstalled]（宣告在後面的話那時還是 null，App 一打開就閃退）。
     */
    @Volatile
    var builtInAvailable: (ModelSpec) -> Boolean = { true }

    val rootDir: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "models").apply { mkdirs() }

    private val customIndex = File(rootDir, "custom-models.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private var custom: List<CustomModel> = loadCustom()

    private val jobs = ConcurrentHashMap<String, Job>()

    /** 開始、取消、結束一個下載時，登記和狀態要一起改：不然取消或重新下載剛好插在中間，舊的狀態會蓋掉新的。 */
    private val gate = Any()

    /** 同一個模型一次只有一個工作在寫檔案：取消後馬上又按下載時，新的要等舊的真的停下來，才不會兩個一起接著寫同一個暫存檔。 */
    private val writing = ConcurrentHashMap<String, Mutex>()

    /** 正在傳的連線：按取消時一起切斷，不用等它收到下一批資料（網路很慢時可能要一分鐘）。 */
    private val calls = ConcurrentHashMap<String, Call>()

    /** 正在傳檔案的模型：清單這時候換了也不能動它。 */
    private val transferring = ConcurrentHashMap<String, ModelSpec>()

    /**
     * 開始下載之前先做的事（讀最新的線上清單，拿到現在的下載點）。由 AppGraph 設定；失敗、逾時就照手上的清單。
     */
    @Volatile
    var beforeDownload: (suspend () -> Unit)? = null

    /** 這一份一定要和上一份「不相等」：只換了推薦、模型都沒變的時候，畫面也要重算。 */
    private class ModelList(list: List<ModelSpec>) : List<ModelSpec> by list

    private fun build(): List<ModelSpec> =
        ModelList(Catalogs.merge(remote, ModelCatalog.builtIn, recorded(), transferring.toMap(), ::isInstalled) + custom.map { it.toSpec() })

    private val _models = MutableStateFlow(build())

    /** 內建 + 自訂的所有模型。 */
    val models: StateFlow<List<ModelSpec>> = _models.asStateFlow()

    private val _states = MutableStateFlow<Map<String, InstallState>>(emptyMap())
    val states: StateFlow<Map<String, InstallState>> = _states.asStateFlow()

    /**
     * 開始下載、還沒下載完的模型（一行一個 id）。App 在下載途中被系統關掉時，下次打開靠它接著下載
     * （[resumePending]）。下載完、按了取消、試了很多次還是失敗，都會從這裡拿掉。
     */
    private val pendingFile = File(rootDir, "pending-downloads.txt")
    private val pendingLock = Any()

    private fun pendingIds(): Set<String> = synchronized(pendingLock) {
        runCatching { pendingFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() }.getOrDefault(emptySet())
    }

    private fun setPending(id: String, pending: Boolean) = synchronized(pendingLock) {
        val old = pendingIds()
        val new = if (pending) old + id else old - id
        if (new != old) runCatching { if (new.isEmpty()) pendingFile.delete() else pendingFile.writeText(new.joinToString("\n")) }
    }

    /**
     * 接著下載上次沒下載完的（App 被關掉、手機重開）。從已經下載好的地方接著傳。
     * 要在 App 回到前景時呼叫：背景不能啟動下載用的前景服務。
     */
    fun resumePending() {
        val ids = pendingIds()
        if (ids.isEmpty()) return
        for (id in ids) {
            val s = spec(id)
            when {
                s == null || isInstalled(s) -> setPending(id, false)
                !jobs.containsKey(id) -> {
                    AppLog.i("下載", "接著下載上次沒下載完的：${s.shortName}")
                    download(s)
                }
            }
        }
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    init {
        refreshStates()
    }

    /** 換成新的線上清單。已經下載的、正在下載的都不受影響（見 [Catalogs.merge]）。 */
    fun applyCatalog(catalog: RemoteCatalog?) {
        remote = catalog
        _models.value = build()
        refreshStates()
    }

    private fun recordFile(id: String) = File(File(rootDir, id), RECORD)

    /** 下載過的模型當時的樣子。1.9.9 以前下載的沒有記，用內建清單認。 */
    private fun recorded(): Map<String, ModelSpec> =
        rootDir.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { dir ->
            runCatching {
                recordFile(dir.name).takeIf { it.exists() }?.let { Catalogs.toSpec(json.decodeFromString<ModelDoc>(it.readText())) }?.takeIf { it.id == dir.name }
            }.getOrNull()
        }.associateBy { it.id }

    /** 線上清單的才記（內建的沒有 sha256，也不需要：App 裡就有）。 */
    private fun record(spec: ModelSpec) {
        if (spec.files.any { it.sha256.isEmpty() }) return
        runCatching { recordFile(spec.id).writeText(json.encodeToString(Catalogs.toDoc(spec))) }
            .onFailure { AppLog.w("下載", "記不下 ${spec.shortName} 的資料：$it") }
    }

    fun spec(id: String?): ModelSpec? = id?.let { i -> models.value.firstOrNull { it.id == i } }

    fun dirOf(spec: ModelSpec): File = File(rootDir, spec.id)

    fun fileOf(spec: ModelSpec, file: ModelFile): File = File(dirOf(spec), file.path)

    /** 主要的模型檔（GGUF 只有一個檔案）。 */
    fun primaryFile(spec: ModelSpec): File = fileOf(spec, spec.files.first())

    fun isInstalled(spec: ModelSpec): Boolean = if (spec.bundled) builtInAvailable(spec) else spec.files.all { f ->
        val file = fileOf(spec, f)
        file.exists() && (f.size <= 0 || file.length() == f.size)
    }

    fun isInstalled(id: String?): Boolean = spec(id)?.let { isInstalled(it) } ?: false

    fun installedModels(kind: ModelKind): List<ModelSpec> =
        models.value.filter { it.kind == kind && isInstalled(it) }

    fun refreshStates() {
        _states.update { old ->
            models.value.associate { spec ->
                val current = old[spec.id]
                spec.id to when {
                    current is InstallState.Downloading && jobs.containsKey(spec.id) -> current
                    isInstalled(spec) -> InstallState.Installed
                    current is InstallState.Failed -> current
                    else -> InstallState.NotInstalled
                }
            }
        }
    }

    val hasActiveDownloads: Boolean get() = jobs.isNotEmpty()

    /** [ids] 裡還沒下載好的模型（不用下載的、自己匯入的不算）。 */
    fun missing(ids: List<String>): List<ModelSpec> = ids.mapNotNull(::spec).filter { !it.bundled && !it.custom && !isInstalled(it) }

    /** 一鍵下載：[ids] 裡還沒下載的全部開始下載（已經在下載的不會重複）。 */
    fun downloadAll(ids: List<String>) = missing(ids).forEach(::download)

    fun freeBytes(): Long = runCatching { StatFs(rootDir.path).availableBytes }.getOrDefault(0L)

    // ── 下載 ────────────────────────────────────────────────────

    fun download(spec: ModelSpec) {
        if (spec.custom || jobs.containsKey(spec.id) || isInstalled(spec)) return
        val needed = spec.files.sumOf { f ->
            val done = fileOf(spec, f).takeIf { it.exists() }?.length()
                ?: File(fileOf(spec, f).path + ".part").takeIf { it.exists() }?.length() ?: 0L
            (f.size - done).coerceAtLeast(0)
        }
        // 同時在下載的也還要用掉空間：不先扣掉的話，「全部下載」時每一個都以為放得下，最後一起把手機塞滿
        val reserved = _states.value.entries.sumOf { (id, s) ->
            if (id != spec.id && s is InstallState.Downloading && jobs.containsKey(id)) (s.total - s.downloaded).coerceAtLeast(0) else 0L
        }
        if (needed + reserved + 200L * 1024 * 1024 > freeBytes()) {
            val message = "儲存空間不足：還需要 ${formatBytes(needed)}"
            AppLog.e(
                "下載", "${spec.shortName} 沒有開始下載：$message", user = downloadFailureKey(spec, message),
                where = "階段：下載前檢查空間\n模型：${spec.shortName}（${spec.id}）\n還要下載：${formatBytes(needed)}（另外保留 200 MB）\n其他正在下載的還要：${formatBytes(reserved)}\n手機可用：${formatBytes(freeBytes())}",
            )
            setPending(spec.id, false)
            setState(spec.id, InstallState.Failed(message))
            return
        }
        val start = InstallState.Downloading((spec.totalBytes - needed).coerceAtLeast(0), spec.totalBytes)
        AppLog.i("下載", "開始：${spec.shortName}・${formatBytes(spec.totalBytes)}・還要下載 ${formatBytes(needed)}")
        // 下載到哪裡（哪個檔案、伺服器回什麼、收到多少）：失敗時寫進紀錄檔，專業模式的「詳細」看得到
        val trace = DownloadTrace(spec.shortName, spec.id, spec.files.size)
        // 先登記再啟動（LAZY），結束時只移除自己這一筆，而且在更新狀態之前移除：
        // 下載服務看到狀態改變時，才不會以為還有下載在進行而一直不結束
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]!!
            // 只有還登記著的那一個可以更新狀態：取消之後又重新下載的話，舊的結果不能蓋到新的上面
            fun over() = jobs.remove(spec.id, self)
            try {
                runCatching { beforeDownload?.invoke() }.onFailure { if (it is CancellationException) throw it }
                writing.getOrPut(spec.id) { Mutex() }.withLock {
                    try {
                        // 清單可能剛換過：照最新的下載點
                        val now = spec(spec.id)?.takeIf { !it.custom } ?: spec
                        transferring[spec.id] = now
                        var base = 0L
                        for ((i, f) in now.files.withIndex()) {
                            downloadWithRetry(now, f, base, i, trace)
                            base += f.size
                        }
                        record(now)
                    } finally {
                        transferring.remove(spec.id)
                    }
                }
                synchronized(gate) {
                    if (over()) {
                        setPending(spec.id, false)
                        setState(spec.id, InstallState.Installed)
                        AppLog.i("下載", "完成：${spec.shortName}")
                    } else {
                        // 按取消時剛好全部傳完了：檔案是齊的，照實顯示
                        refreshStates()
                    }
                }
            } catch (e: CancellationException) {
                // cancel() 已經更新過狀態；這裡只處理其他原因的取消
                synchronized(gate) { if (over()) setState(spec.id, InstallState.NotInstalled) }
                throw e
            } catch (e: Throwable) {
                // 畫面上只有一句話（不帶檔名：檔名裡有模型名稱）；完整的經過和原始錯誤在紀錄檔
                val message = downloadFailureMessage(e)
                synchronized(gate) {
                    if (!over()) return@launch
                    AppLog.e("下載", "${spec.shortName} 下載失敗：$message", e, user = downloadFailureKey(spec, message), where = trace.describe())
                    setPending(spec.id, false)
                    setState(spec.id, InstallState.Failed(message))
                }
            }
        }
        synchronized(gate) {
            if (jobs.putIfAbsent(spec.id, job) != null) {
                job.cancel()
                return
            }
            setState(spec.id, start)
            setPending(spec.id, true)
        }
        job.start()
        DownloadService.start(context)
    }

    fun cancel(id: String) = synchronized(gate) {
        setPending(id, false)
        jobs.remove(id)?.cancel()
        calls.remove(id)?.cancel()
        // 剛好已經傳完的就照實顯示，不要說還沒下載
        setState(id, if (isInstalled(id)) InstallState.Installed else InstallState.NotInstalled)
    }

    /**
     * 下載一個檔案；中斷了就等一下自己從斷掉的地方接著下載（規則在 [DownloadRetry]）。
     * 只要比上一次多下載到東西就重新計算次數，所以網路時好時壞也能慢慢下載完。
     */
    private suspend fun downloadWithRetry(spec: ModelSpec, f: ModelFile, progressBase: Long, index: Int, trace: DownloadTrace) {
        val part = File(fileOf(spec, f).path + ".part")
        var stalled = 0
        while (true) {
            val before = if (part.exists()) part.length() else 0L
            try {
                downloadFile(spec, f, progressBase, index, trace)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // 按了取消、連線被切斷：不是網路的問題，不要重試
                coroutineContext.ensureActive()
                val have = if (part.exists()) part.length() else 0L
                if (have > before) stalled = 0
                if (!DownloadRetry.retryable(e) || stalled >= DownloadRetry.MAX_STALLED) throw e
                val wait = DownloadRetry.waitMs(stalled)
                stalled += 1
                AppLog.w(
                    "下載",
                    "${spec.shortName} 中斷：${downloadFailureMessage(e)}。${wait / 1000} 秒後自動接著下載（連續第 $stalled 次沒有進度）",
                    detail = trace.describe() + "\n原始錯誤：" + e,
                )
                setProgress(spec.id, coroutineContext[Job], InstallState.Downloading(progressBase + have, spec.totalBytes, waiting = true))
                delay(wait)
            }
        }
    }

    private suspend fun downloadFile(spec: ModelSpec, f: ModelFile, progressBase: Long, index: Int, trace: DownloadTrace) {
        val target = fileOf(spec, f)
        trace.begin(index, f, 0)
        if (target.exists() && (f.size <= 0 || target.length() == f.size)) {
            trace.alreadyThere()
            return
        }
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        var have = if (part.exists()) part.length() else 0L
        if (f.size > 0 && have > f.size) {
            part.delete()
            have = 0
        }
        trace.begin(index, f, have)
        if (f.size > 0 && have == f.size) {
            trace.checked(true, have)
            finish(f, part, target, trace)
            return
        }

        val request = Request.Builder()
            .url(f.url)
            .header("User-Agent", "JpTranslator-Android")
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()

        val call = http.newCall(request)
        calls[spec.id] = call
        // 剛好在登記之前按了取消的話，cancel() 沒有切到這一條
        if (coroutineContext[Job]?.isActive == false) calls.remove(spec.id, call)
        coroutineContext.ensureActive()
        call.execute().use { resp ->
            trace.responded(resp.code, resp.message, partial = resp.code == 206)
            if (resp.code == 416 && have > 0) {
                // 伺服器說「沒辦法從這裡接著傳」：留下來的那一半和伺服器上的對不起來，丟掉重新下載
                part.delete()
                throw DownloadException("上次下載到一半的檔案不能接著用，要重新下載。請再試一次", retry = true)
            }
            if (!resp.isSuccessful) {
                throw DownloadException("伺服器沒有給檔案（HTTP ${resp.code}）。過一下再試一次", retry = DownloadRetry.httpRetryable(resp.code))
            }
            val append = resp.code == 206
            if (!append) have = 0
            val body = resp.body ?: throw DownloadException("伺服器沒有給檔案（回應是空的）。過一下再試一次", retry = true)
            FileOutputStream(part, append).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    var lastReport = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        coroutineContext.ensureActive()
                        out.write(buf, 0, n)
                        have += n
                        trace.progress(have)
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 250) {
                            lastReport = now
                            setProgress(spec.id, coroutineContext[Job], InstallState.Downloading(progressBase + have, spec.totalBytes))
                        }
                    }
                }
            }
        }
        val ok = f.size <= 0 || part.length() == f.size
        trace.checked(ok, part.length())
        if (!ok) {
            // 比應該有的還大：這一份不能用了，丟掉。比較小：連線提早斷了，下次接著傳
            val tooBig = part.length() > f.size
            val got = part.length()
            if (tooBig) part.delete()
            throw DownloadException("下載下來的檔案不完整（${formatBytes(got)} / ${formatBytes(f.size)}）。請再試一次", retry = true)
        }
        finish(f, part, target, trace)
    }

    /** 收完了：清單有登記 sha256 的先核對，再換成正式的檔名。 */
    private suspend fun finish(f: ModelFile, part: File, target: File, trace: DownloadTrace) {
        if (f.sha256.isNotEmpty()) {
            val same = sha256(part) == f.sha256
            trace.verified(same)
            if (!same) {
                part.delete()
                throw DownloadException("下載下來的檔案和清單上登記的不一樣，已經刪掉。請晚一點再試一次")
            }
        }
        if (!part.renameTo(target)) throw DownloadException(CANNOT_SAVE)
    }

    private suspend fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ── 刪除 ────────────────────────────────────────────────────

    fun delete(spec: ModelSpec) {
        cancel(spec.id)
        dirOf(spec).deleteRecursively()
        if (spec.custom) setCustom(custom.filterNot { it.id == spec.id }) else _models.value = build()
        refreshStates()
    }

    // ── 匯入自訂 GGUF ──────────────────────────────────────────

    /** 從檔案選擇器選到的 .gguf 複製到 App 的模型資料夾。 */
    suspend fun importGguf(
        uri: Uri,
        promptStyle: PromptStyle?,
        onProgress: (Float) -> Unit,
    ): ModelSpec = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "custom.gguf"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0) ?: name
                size = if (c.isNull(1)) -1 else c.getLong(1)
            }
        }
        if (!name.endsWith(".gguf", ignoreCase = true)) throw IOException("請選擇 .gguf 格式的模型檔")
        if (size > 0 && size + 200L * 1024 * 1024 > freeBytes()) {
            throw IOException("儲存空間不足：需要 ${formatBytes(size)}")
        }

        val id = "custom-" + name.removeSuffix(".gguf").lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "-").take(60)
        val dir = File(rootDir, id).apply { mkdirs() }
        val target = File(dir, name)
        val part = File(dir, "$name.part")

        resolver.openInputStream(uri)?.use { input ->
            val magic = ByteArray(4)
            if (input.read(magic) != 4 || String(magic, Charsets.US_ASCII) != "GGUF") {
                throw IOException("這不是有效的 GGUF 模型檔")
            }
            FileOutputStream(part).use { out ->
                out.write(magic)
                val buf = ByteArray(1024 * 1024)
                var copied = 4L
                var lastReport = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    copied += n
                    val now = System.currentTimeMillis()
                    if (size > 0 && now - lastReport > 200) {
                        lastReport = now
                        onProgress(copied.toFloat() / size)
                    }
                }
            }
        } ?: throw IOException("無法讀取檔案")
        if (!part.renameTo(target)) throw IOException("無法儲存模型檔")

        val custom = CustomModel(
            id = id,
            name = name.removeSuffix(".gguf"),
            fileName = name,
            size = target.length(),
            promptStyle = promptStyle ?: ModelCatalog.guessPromptStyle(name),
        )
        setCustom(this@ModelManager.custom.filterNot { it.id == id } + custom)
        refreshStates()
        custom.toSpec()
    }

    fun setPromptStyle(id: String, style: PromptStyle) {
        setCustom(custom.map { if (it.id == id) it.copy(promptStyle = style) else it })
    }

    private fun CustomModel.toSpec() = ModelSpec(
        id = id,
        kind = ModelKind.LLM,
        name = name,
        description = "自訂匯入的模型（${promptStyle.label}格式）",
        files = listOf(ModelFile(fileName, "", size)),
        promptStyle = promptStyle,
        sampling = Sampling(),
        custom = true,
    )

    private fun loadCustom(): List<CustomModel> = runCatching {
        if (customIndex.exists()) json.decodeFromString<List<CustomModel>>(customIndex.readText()) else emptyList()
    }.getOrDefault(emptyList())

    private fun setCustom(list: List<CustomModel>) {
        custom = list
        _models.value = build()
        runCatching { customIndex.writeText(json.encodeToString(list)) }
    }

    private fun setState(id: String, state: InstallState) {
        _states.update { it + (id to state) }
    }

    /** 下載中的進度。[job] 已經被取消（或換成新的一次）就不更新，不然畫面會停在「下載中」。 */
    private fun setProgress(id: String, job: Job?, state: InstallState.Downloading) {
        _states.update { if (job != null && jobs[id] === job) it + (id to state) else it }
    }

    companion object {
        /** 每個模型的資料夾裡，記著下載時的樣子。 */
        private const val RECORD = ".model.json"

        private const val CANNOT_SAVE = "下載好了，但存不進手機。請確認儲存空間後再試一次"

        /**
         * 檔案大小給人看的寫法。用十進位（1 GB = 10 億位元組），和手機的儲存空間設定、規格裡寫的數字一致
         * （組合合計 0.8／3.9／5.7 GB）。
         */
        fun formatBytes(bytes: Long): String = when {
            bytes >= 1_000_000_000L -> String.format("%.2f GB", bytes / 1e9)
            bytes >= 1_000_000L -> String.format("%.0f MB", bytes / 1e6)
            bytes >= 1_000L -> String.format("%.0f KB", bytes / 1e3)
            else -> "$bytes B"
        }
    }
}
