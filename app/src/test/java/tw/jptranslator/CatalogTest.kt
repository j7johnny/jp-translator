package tw.jptranslator

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.ModelPack
import tw.jptranslator.models.CatalogDoc
import tw.jptranslator.models.CatalogException
import tw.jptranslator.models.Catalogs
import tw.jptranslator.models.FileDoc
import tw.jptranslator.models.LiveCatalog
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelDoc
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import java.io.File

/** 線上模型清單的格式，還有放在網站上的那一份（site/models.json）寫得對不對。手機上的行為見 CatalogUpdateTest。 */
class CatalogTest {
    private val sha = "a".repeat(64)
    private val rev = Catalogs.BUILT_IN_REVISION

    @After
    fun clear() {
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

    // ── 放在網站上的那一份 ──

    @Test
    fun theCatalogOnTheSiteIsValid() {
        val c = Catalogs.parse(site(), BuildConfig.VERSION_CODE)
        assertEquals(emptyList<String>(), c.problems)
        assertTrue(c.revision >= rev)
        for (p in ModelPack.entries) for (u in UseCase.entries) for (s in ModePlan.slots(u)) {
            assertNotNull("$p $u $s", c.picks[Catalogs.pickKey(p, u, s.name)])
        }
        for (u in UseCase.entries) for (s in ModePlan.slots(u)) assertNotNull("$u $s", c.order[ModePlan.key(u, s)])
        // 內建清單裡有的模型，檔案要一樣：不然從內建清單下載的人和從線上下載的人拿到的不同
        for (own in ModelCatalog.builtIn) {
            val online = c.models.firstOrNull { it.id == own.id } ?: continue
            assertEquals(own.id, own.files.map { it.path to it.size }, online.files.map { it.path to it.size })
            assertEquals(own.id, own.promptStyle to own.asrArch, online.promptStyle to online.asrArch)
            assertEquals(own.id, own.mangaOcr, online.mangaOcr)
        }
    }

    // ── 格式 ──

    @Test
    fun badEntriesAreSkippedNotFatal() {
        val cases = listOf(
            "跳出資料夾" to llm(files = arrayOf(file(path = "../x.gguf"))),
            "絕對路徑" to llm(files = arrayOf(file(path = "/x.gguf"))),
            "隱藏檔" to llm(files = arrayOf(file(path = ".model.json"))),
            "不是 https" to llm(files = arrayOf(file(url = "http://huggingface.co/a/m.gguf"))),
            "別的網站" to llm(files = arrayOf(file(url = "https://example.com/m.gguf"))),
            "假裝的網址" to llm(files = arrayOf(file(url = "https://huggingface.co@example.com/m.gguf"))),
            "沒有大小" to llm(files = arrayOf(file(size = 0))),
            "沒有 sha256" to llm(files = arrayOf(file().copy(sha256 = ""))),
            "不認得的提示格式" to llm(prompt = "FUTURE"),
            "不認得的種類" to llm().copy(kind = "TTS"),
            "冒充匯入的" to llm(id = "custom-x"),
            "id 跳出資料夾" to llm(id = "../x"),
            "語音架構" to ModelDoc("new-asr", "ASR", "x", asr = "SYSTEM", files = listOf(file())),
        )
        for ((why, m) in cases) {
            val c = Catalogs.parse(real().copy(models = real().models + m).text(), 999)
            assertTrue(why, c.models.none { it.id == m.id })
            assertEquals(why, 1, c.problems.size)
        }
    }

    @Test
    fun modelsForANewerAppAreCounted() {
        val c = Catalogs.parse(real().copy(models = real().models + llm(prompt = "FUTURE").copy(minApp = 1000)).text(), 999)
        assertEquals(1, c.needsApp.size)
        assertEquals(emptyList<String>(), c.problems)
    }

    @Test
    fun aNewerFormatIsRefused() {
        for (text in listOf(real().copy(format = 2).text(), "<html>404</html>", "{}", real().copy(models = emptyList()).text())) {
            assertTrue(runCatching { Catalogs.parse(text, 999) }.exceptionOrNull() is CatalogException)
        }
    }

    @Test
    fun aPickThatCannotBeUsedFallsBackToTheBuiltIn() {
        LiveCatalog.remote = Catalogs.parse(recommending("nothing-here", rev + 1).text(), 999)
        assertTrue(LiveCatalog.remote!!.problems.isNotEmpty())
        assertEquals(Recommended.HY_MT3, Recommended.model(UseCase.CONVERSATION, ModelSlot.LLM, ModelPack.STANDARD))
    }

    @Test
    fun oneWayModelsNeedSomethingForTheOtherWay() {
        val c = Catalogs.parse(recommending("new-one-way", rev + 1, llm("new-one-way", "SAKURA")).text(), 999)
        assertTrue(c.problems.any { "LLM_REVERSE" in it })
        LiveCatalog.remote = c
        assertEquals("沒寫就用內建的", Recommended.HY_MT3, Recommended.otherWay(UseCase.CONVERSATION, ModelPack.STANDARD))
    }
}
