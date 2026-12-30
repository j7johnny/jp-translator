package tw.jptranslator

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import tw.jptranslator.core.ModelPack
import tw.jptranslator.models.CatalogDoc
import tw.jptranslator.models.CatalogUpdater
import tw.jptranslator.models.Catalogs
import tw.jptranslator.models.FileDoc
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.LiveCatalog
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelDoc
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import java.io.File
import java.io.RandomAccessFile

/** 線上模型清單在手機上：合併、更新推薦、下載核對（格式見 CatalogTest）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CatalogUpdateTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sha = "a".repeat(64)
    private val rev = Catalogs.BUILT_IN_REVISION
    private var now = 1_800_000_000_000L

    @Before
    fun start() {
        server.start()
        clear()
        // 假的手機預設沒有空間，下載會被擋下來
        val dir = RuntimeEnvironment.getApplication().getExternalFilesDir(null)!!
        ShadowStatFs.registerStats(File(dir, "models").apply { mkdirs() }, 10_000_000, 9_000_000, 9_000_000)
    }

    @After
    fun stop() {
        scope.cancel()
        server.shutdown()
        clear()
    }

    private fun clear() {
        LiveCatalog.remote = null
        LiveCatalog.held = emptyMap()
    }

    private fun site() = listOf(File("../site/models.json"), File("site/models.json")).first { it.exists() }.readText()

    private fun real(): CatalogDoc = Catalogs.json.decodeFromString(site())

    private fun CatalogDoc.text() = Catalogs.json.encodeToString(CatalogDoc.serializer(), this)

    private fun file(path: String = "m.gguf", url: String = "https://huggingface.co/a/b/resolve/main/m.gguf", size: Long = 1000) = FileDoc(path, url, size, sha)

    private fun llm(id: String = "new-llm", prompt: String = "CHAT", vararg files: FileDoc = arrayOf(file())) =
        ModelDoc(id = id, kind = "LLM", name = "新模型 $id（測試）", prompt = prompt, files = files.toList())

    /** 標準組合的翻譯模型換成 [id]，並加上 [extra]。 */
    private fun recommending(id: String, revision: Long, vararg extra: ModelDoc): CatalogDoc = real().let { d ->
        val std = d.packs.getValue("STANDARD")
        d.copy(
            revision = revision, updated = "2027-01-15", note = "新的比較好",
            packs = d.packs + ("STANDARD" to std + ("default" to std.getValue("default") + ("LLM" to id))),
            models = d.models + extra,
        )
    }

    private fun manager(updater: CatalogUpdater? = null) = ModelManager(RuntimeEnvironment.getApplication(), scope, updater?.remote)

    private fun updater(dir: File = tmp.root) = CatalogUpdater(dir, 999, scope, listOf(server.url("/pages").toString(), server.url("/raw").toString())) { now }

    /** 假裝下載好了（稀疏檔，不佔空間）。 */
    private fun install(m: ModelManager, spec: ModelSpec) {
        for (f in spec.files) m.fileOf(spec, f).apply { parentFile?.mkdirs() }.let { RandomAccessFile(it, "rw").use { r -> r.setLength(f.size) } }
        m.refreshStates()
    }

    // ── 合併 ──

    @Test
    fun downloadedModelsKeepWorkingWhateverTheListSays() {
        val m = manager()
        val hy = m.spec(Recommended.HY_MT3)!!
        install(m, hy)
        // 清單上同一個 id 換了檔案和提示格式：手機裡的不能變成「還沒下載」
        val swapped = real().let { d ->
            d.copy(revision = rev + 1, models = d.models.map { if (it.id == hy.id) it.copy(name = "改名了", prompt = "CHAT", files = listOf(file(size = 5))) else it })
        }
        m.applyCatalog(Catalogs.parse(swapped.text(), 999))
        assertTrue(m.isInstalled(hy.id))
        assertEquals("改名了", m.spec(hy.id)!!.name)
        assertEquals(hy.promptStyle, m.spec(hy.id)!!.promptStyle)
        assertEquals(InstallState.Installed, m.states.value[hy.id])
        // 整個拿掉：還是能用，只是不再推薦給別人
        m.applyCatalog(Catalogs.parse(real().let { d -> d.copy(models = d.models.filter { it.id != hy.id && it.id != "gemma-4-e4b" }) }.text(), 999))
        assertTrue(m.isInstalled(hy.id))
        assertTrue(m.spec(hy.id)!!.delisted)
        fun auto(id: String) = ModePlan.choose(UseCase.CONVERSATION, ModelSlot.LLM, m.models.value.filter { it.id == id }, m::isInstalled)
        assertEquals(hy.id, auto(hy.id).spec?.id)
        assertNull("拿掉又沒下載的，不能再建議下載", auto("gemma-4-e4b").better)
        // 不用下載的一定在
        assertTrue(ModelCatalog.builtIn.filter { it.bundled }.all { m.spec(it.id) != null })
        // 刪掉之後照清單的
        m.applyCatalog(Catalogs.parse(swapped.text(), 999))
        m.delete(m.spec(hy.id)!!)
        assertEquals(5L, m.spec(hy.id)!!.totalBytes)
    }

    @Test
    fun screensRecomputeWhenOnlyThePicksChange() {
        val m = manager()
        m.applyCatalog(Catalogs.parse(real().text(), 999))
        val before = m.models.value
        m.applyCatalog(Catalogs.parse(recommending("gemma-4-e4b", rev + 1).text(), 999))
        assertEquals(before.toList(), m.models.value.toList())
        assertFalse(before == m.models.value)
    }

    @Test
    fun theOnlineOrderComesFirst() {
        val d = real()
        LiveCatalog.remote = Catalogs.parse(d.copy(order = mapOf("LLM" to mapOf("default" to listOf("qwen3.5-4b")))).text(), 999)
        val order = ModePlan.preference(UseCase.CAMERA, ModelSlot.LLM)
        assertEquals("qwen3.5-4b", order.first())
        assertTrue(Recommended.HY_MT3 in order)
        assertEquals(order.size, order.toSet().size)
    }

    // ── 讀清單 ──

    private fun standardLlm() = Recommended.model(UseCase.CONVERSATION, ModelSlot.LLM, ModelPack.STANDARD)

    @Test
    fun readsTheListAndRemembersIt() = runBlocking {
        val u = updater()
        val m = manager(u)
        u.attach(m) { ModelPack.STANDARD }
        server.enqueue(MockResponse().setBody(recommending("new-llm", rev + 1, llm()).text()))
        u.refresh()
        assertEquals("/pages", server.takeRequest().path)
        assertEquals("2027-01-15", u.state.value.updated)
        assertNull(u.state.value.error)
        // 舊的還沒下載：直接照新的，不用問
        assertEquals("new-llm", standardLlm())
        assertNull(u.update.value)
        assertNotNull(m.spec("new-llm"))
        // 一小時內不再連
        u.refresh()
        assertEquals(1, server.requestCount)
        // 重新打開 App：不用連線就有
        clear()
        val again = updater()
        assertEquals(rev + 1, again.remote!!.revision)
        assertEquals("new-llm", standardLlm())
        assertNotNull(manager(again).spec("new-llm"))
    }

    @Test
    fun fallsBackToTheSecondAddressThenToWhatItHas() = runBlocking {
        val u = updater()
        u.attach(manager(u)) { ModelPack.STANDARD }
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody(recommending("new-llm", rev + 5, llm()).text()))
        u.refresh()
        assertEquals("new-llm", standardLlm())
        // 兩個都壞了：手上的照用，說明連不上
        repeat(2) { server.enqueue(MockResponse().setResponseCode(500)) }
        now += CatalogUpdater.PAGE_MS + 1
        u.refresh()
        assertEquals("連不上線上清單", u.state.value.error)
        assertEquals("new-llm", standardLlm())
        // 剛失敗過，開始下載時不要再等一次
        u.refresh(CatalogUpdater.BEFORE_DOWNLOAD_MS)
        assertEquals(4, server.requestCount)
        // 比較舊的清單（網站的快取）不能蓋掉新的
        repeat(2) { server.enqueue(MockResponse().setBody(real().text())) }
        u.refresh(0)
        assertEquals(rev + 5, u.remote!!.revision)
        assertNull(u.state.value.error)
        // 第一個網址還是舊的、第二個已經更新了：用第二個
        server.enqueue(MockResponse().setBody(real().text()))
        server.enqueue(MockResponse().setBody(recommending("new-llm", rev + 6, llm()).text()))
        u.refresh(0)
        assertEquals(rev + 6, u.remote!!.revision)
    }

    @Test
    fun aBrokenFileOnThePhoneIsIgnored() {
        File(tmp.root, "models.json").writeText("{壞掉")
        File(tmp.root, "state.json").writeText("壞掉")
        val u = updater()
        assertNull(u.remote)
        u.attach(manager(u)) { ModelPack.STANDARD }
        assertEquals(Recommended.HY_MT3, standardLlm())
    }

    // ── 推薦換了 ──

    @Test
    fun peopleWhoHaveTheOldModelAreAskedFirst() = runBlocking {
        val u = updater()
        val m = manager(u)
        u.attach(m) { ModelPack.STANDARD }
        val hy = m.spec(Recommended.HY_MT3)!!
        install(m, hy)
        val next = recommending("new-llm", rev + 1, llm())
        server.enqueue(MockResponse().setBody(next.text()))
        u.refresh()
        assertEquals("還沒按更新：照舊", hy.id, standardLlm())
        val ask = u.update.value!!
        assertEquals(listOf(hy.id to "new-llm"), ask.changes.map { it.from.id to it.to.id })
        assertTrue(UseCase.CONVERSATION in ask.changes[0].useCases && UseCase.LIVE_SUBTITLE !in ask.changes[0].useCases)
        assertEquals("新的比較好", ask.note)
        assertEquals("別的組合直接照新的", Recommended.PLAMO_08, Recommended.model(UseCase.CAMERA, ModelSlot.LLM, ModelPack.LIGHT))

        // 重新打開 App：還記得在照舊，提示也還在
        clear()
        val again = updater()
        again.attach(manager(again)) { ModelPack.STANDARD }
        assertEquals(hy.id, standardLlm())
        assertNotNull(again.update.value)

        // 先不要：不再提示；下一版清單才會再問
        again.later()
        assertNull(again.update.value)
        assertEquals(hy.id, standardLlm())
        server.enqueue(MockResponse().setBody(next.copy(revision = rev + 2).text()))
        again.refresh(0)
        assertNotNull(again.update.value)
        assertEquals(hy.id, standardLlm())
    }

    @Test
    fun acceptingSwitchesAndKeepsTheOldOneUntilDownloaded() = runBlocking {
        val u = updater()
        val m = manager(u)
        u.attach(m) { ModelPack.STANDARD }
        val hy = m.spec(Recommended.HY_MT3)!!
        install(m, hy)
        server.enqueue(MockResponse().setBody(recommending("new-llm", rev + 1, llm()).text()))
        u.refresh()
        u.accept()
        assertNull(u.update.value)
        assertEquals("new-llm", standardLlm())
        val choice = ModePlan.choose(UseCase.CONVERSATION, ModelSlot.LLM, m.models.value, m::isInstalled, preferId = standardLlm())
        assertEquals("下載完之前還是用舊的", hy.id, choice.spec?.id)
        m.cancel("new-llm")
    }

    // ── 下載 ──

    /** 下載點換成測試用的伺服器（清單只收 https，所以在 [ModelSpec] 上換）。 */
    private fun download(body: String, sha256: String): Pair<InstallState?, ModelManager> = runBlocking {
        val m = manager()
        val path = "/m.gguf"
        server.enqueue(MockResponse().setBody(body))
        val spec = Catalogs.toSpec(llm())!!.copy(files = listOf(tw.jptranslator.models.ModelFile("m.gguf", server.url(path).toString(), body.toByteArray().size.toLong(), sha256)))
        m.download(spec)
        withTimeout(20_000) { while (m.states.value[spec.id].let { it == null || it is InstallState.Downloading }) delay(20) }
        m.states.value[spec.id] to m
    }

    @Test
    fun aFileThatIsNotTheListedOneIsThrownAway() {
        val (state, m) = download("GGUF 假的", "b".repeat(64))
        assertTrue("$state", state is InstallState.Failed && "不一樣" in state.message)
        assertEquals(emptyList<String>(), File(m.rootDir, "new-llm").list().orEmpty().toList())
    }

    @Test
    fun aDownloadedModelRemembersHowToUseIt() {
        val body = "GGUF model"
        val good = java.security.MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).joinToString("") { "%02x".format(it) }
        val (state, m) = download(body, good)
        assertEquals(InstallState.Installed, state)
        val record = File(m.rootDir, "new-llm/.model.json")
        assertTrue(record.exists())
        // 紀錄的網址是測試伺服器，不能用；換成真的網址再讀一次，清單上沒有它也還在
        record.writeText(record.readText().replace(Regex("http://[^\"]+"), "https://huggingface.co/a/b/m.gguf"))
        val later = manager()
        assertTrue(later.isInstalled("new-llm"))
        assertTrue(later.spec("new-llm")!!.delisted)
    }

    /** 傳到一半按取消：馬上停（連線一起切斷），狀態不會再變；馬上重新下載也能完成。 */
    @Test
    fun cancellingHalfwayStopsAndCanStartAgain() = runBlocking {
        val m = manager()
        val body = "G".repeat(200_000)
        val good = java.security.MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).joinToString("") { "%02x".format(it) }
        val spec = Catalogs.toSpec(llm())!!.copy(files = listOf(tw.jptranslator.models.ModelFile("m.gguf", server.url("/m").toString(), body.length.toLong(), good)))
        // 每秒只給一點點：不切斷的話要傳一百多秒
        server.enqueue(MockResponse().setBody(body).throttleBody(1_000, 1, java.util.concurrent.TimeUnit.SECONDS))
        val part = File(m.fileOf(spec, spec.files[0]).path + ".part")
        m.download(spec)
        withTimeout(20_000) { while (part.length() == 0L) delay(20) }
        m.cancel(spec.id)
        assertEquals(InstallState.NotInstalled, m.states.value[spec.id])
        // 馬上又按下載：接著傳（伺服器不支援的話從頭來），不會和前一次的混在一起
        server.enqueue(MockResponse().setBody(body))
        m.download(spec)
        withTimeout(20_000) { while (m.states.value[spec.id] is InstallState.Downloading) delay(20) }
        assertEquals(InstallState.Installed, m.states.value[spec.id])
        assertEquals(body, m.fileOf(spec, spec.files[0]).readText())
        assertFalse(m.hasActiveDownloads)
    }

    /** 建議的翻譯模型只會日翻中時，中翻日用清單上指定的那一個（下載了的話），不是固定的順序。 */
    @Test
    fun theOtherDirectionFollowsTheList() {
        val d = real()
        val manga = d.packs.getValue("MANGA")
        val m = manager()
        LiveCatalog.remote = Catalogs.parse(d.copy(packs = d.packs + ("MANGA" to manga + ("default" to manga["default"].orEmpty() + (Catalogs.REVERSE to "gemma-4-e4b")))).text(), 999)
        val settings = tw.jptranslator.core.SettingsStore(RuntimeEnvironment.getApplication())
        settings.update { it.copy(pack = ModelPack.MANGA) }
        for (id in listOf(Recommended.GALTRANSL, Recommended.HY_MT3, "gemma-4-e4b")) install(m, m.spec(id)!!)
        val chooser = tw.jptranslator.models.ModelChooser(m, settings)
        assertEquals("gemma-4-e4b", Recommended.otherWay(UseCase.CAMERA, ModelPack.MANGA))
        assertEquals(Recommended.GALTRANSL, chooser.choose(UseCase.CAMERA, ModelSlot.LLM).spec?.id)
        assertEquals("gemma-4-e4b", chooser.choose(UseCase.CAMERA, ModelSlot.LLM) { it.promptStyle.onlyFrom == null }.spec?.id)
    }

    @Test
    fun theListIsReadAgainRightBeforeDownloading() = runBlocking {
        val m = manager()
        var asked = 0
        m.beforeDownload = { asked++; throw java.io.IOException("連不上") }
        server.enqueue(MockResponse().setBody("GGUF"))
        val spec = Catalogs.toSpec(llm())!!.copy(files = listOf(tw.jptranslator.models.ModelFile("m.gguf", server.url("/m").toString(), 4)))
        m.download(spec)
        withTimeout(20_000) { while (m.states.value[spec.id].let { it == null || it is InstallState.Downloading }) delay(20) }
        assertEquals("清單連不上也照樣下載", InstallState.Installed, m.states.value[spec.id])
        assertEquals(1, asked)
    }
}
