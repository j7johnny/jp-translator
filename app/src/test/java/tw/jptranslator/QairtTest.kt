package tw.jptranslator

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jptranslator.engine.experiment.HeatReport
import tw.jptranslator.engine.experiment.HeatRun
import tw.jptranslator.engine.experiment.HeatWay
import tw.jptranslator.engine.experiment.QairtCompare
import tw.jptranslator.engine.llm.LlamaNative
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.llm.NpuLlmBackend
import tw.jptranslator.engine.llm.QairtBundle
import tw.jptranslator.engine.llm.RoutingLlmBackend
import tw.jptranslator.models.PromptStyle
import tw.jptranslator.models.QairtStore
import tw.jptranslator.models.isQairt
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 編譯版模型：匯入、檢查、載入順序、比較的寫法。 */
class QairtTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun files(runtime: String = "qairt 2.51.0.260929", arch: String = "v79") = linkedMapOf(
        "genie_config.json" to """{"dialog":{"context":{"size":4096},"engine":{"model":{"binary":{"ctx-bins":["part1_of_2.bin","part2_of_2.bin"]}}}}}""".toByteArray(),
        "tokenizer.json" to "{}".toByteArray(),
        "tokenizer_config.json" to """{"eos_token":"<|im_end|>","chat_template":"{{ x }}"}""".toByteArray(),
        "metadata.json" to """{"model_id":"galtransl_v4_4b_Test","runtime":"$runtime"}""".toByteArray(),
        "htp_backend_ext_config.json" to """{"devices":[{"soc_model":69,"dsp_arch":"$arch"}]}""".toByteArray(),
        "part1_of_2.bin" to ByteArray(3_000_000) { it.toByte() },
        "part2_of_2.bin" to ByteArray(10) { 7 },
    )

    private fun sums(f: Map<String, ByteArray>) = f.entries.joinToString("\n") { (n, b) ->
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) } + "  $n"
    }.toByteArray()

    private fun zip(f: Map<String, ByteArray>, folder: String = ""): ByteArray = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z ->
            for ((n, b) in f) {
                z.putNextEntry(ZipEntry(folder + n))
                z.write(b)
            }
        }
    }.toByteArray()

    private fun good() = files().let { it + ("SHA256SUMS" to sums(it)) }
    private fun store() = QairtStore(tmp.root) { Long.MAX_VALUE }
    private fun QairtStore.add(b: ByteArray) = importZip(ByteArrayInputStream(b), b.size.toLong()) { true }

    private fun refuses(b: ByteArray, says: String) {
        val s = store()
        try {
            s.add(b)
            fail("應該要拒絕：$says")
        } catch (e: IOException) {
            assertTrue(e.message, says in e.message!!)
        }
        assertTrue(s.installed.isEmpty())
        assertNull(s.state.value.progress)
        assertEquals("不能留下解到一半的檔案", 0, tmp.root.listFiles()!!.size)
    }

    @Test
    fun importsAndFindsItAgain() {
        for (folder in listOf("", "bundle/")) {
            val spec = store().add(zip(good(), folder))
            assertEquals("qairt-galtransl_v4_4b_test", spec.id)
            assertEquals(PromptStyle.GALTRANSL, spec.promptStyle)
            assertTrue(spec.isQairt)
            assertEquals(good().values.sumOf { it.size.toLong() }, spec.totalBytes)
            // 重新打開 App 後還在
            val again = store()
            assertEquals(listOf(spec), again.installed)
            again.delete(spec.id)
            assertTrue(again.installed.isEmpty() && tmp.root.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun refusesBrokenOrWrongFiles() {
        refuses("not a zip".toByteArray(), "不是 zip")
        refuses(zip(files()), "SHA256SUMS")
        refuses(zip(good() + ("part2_of_2.bin" to ByteArray(10))), "內容不對")
        refuses(zip(good() - "part2_of_2.bin"), "少了 part2_of_2.bin")
        refuses(zip(good() + ("../evil" to ByteArray(1))), "同一層")
        refuses(zip(good() + ("a/b/evil" to ByteArray(1))), "同一層")
        val newer = files(runtime = "qairt 2.53.0")
        refuses(zip(newer + ("SHA256SUMS" to sums(newer))), "QAIRT 2.53.0")
        val v81 = files(arch = "v81")
        refuses(zip(v81 + ("SHA256SUMS" to sums(v81))), "v81")
        val extra = good() + ("extra.bin" to ByteArray(1))
        refuses(zip(extra), "extra.bin")
    }

    /** 換新的一份失敗時，原本那一份還在；沒有空間、按了停止也一樣。 */
    @Test
    fun aFailedImportKeepsTheOldOne() {
        val s = store()
        val old = s.add(zip(good()))
        val bad = zip(good() + ("part2_of_2.bin" to ByteArray(10)))
        assertTrue(runCatching { s.add(bad) }.isFailure)
        assertTrue(runCatching { s.importZip(ByteArrayInputStream(zip(good())), 10) { false } }.exceptionOrNull()!!.message!!.contains("停止"))
        assertEquals(listOf(old), s.installed)
        val full = QairtStore(tmp.root) { 1000 }
        assertTrue(runCatching { full.add(zip(good())) }.exceptionOrNull()!!.message!!.contains("空間"))
        assertEquals(listOf(old), full.installed)
    }

    /** Qualcomm 的工具把對話格式另外存成一個檔案，GenieX 卻只讀 tokenizer_config.json：匯入時放回去，已經匯入的載入前補。 */
    @Test
    fun putsTheChatTemplateWhereGenieXReadsIt() {
        val jinja = "{% for m in messages %}{{ '<|im_start|>' + m['role'] + '\n\"x\"' }}{% endfor %}\n"
        fun config(dir: File) = Json.parseToJsonElement(File(dir, "tokenizer_config.json").readText()).jsonObject
        val split = files() + ("tokenizer_config.json" to """{"eos_token":"<|im_end|>","n":1000000000000000019884624838656}""".toByteArray()) +
            ("chat_template.jinja" to jinja.toByteArray())
        val spec = store().add(zip(split + ("SHA256SUMS" to sums(split))))
        val dir = File(tmp.root, spec.id)
        assertEquals(jinja, config(dir).getValue("chat_template").jsonPrimitive.content)
        assertEquals("<|im_end|>", config(dir).getValue("eos_token").jsonPrimitive.content)
        assertEquals("1000000000000000019884624838656", config(dir).getValue("n").jsonPrimitive.content)

        // 舊版 App 匯入的：資料夾裡是沒補過的
        File(dir, "tokenizer_config.json").writeBytes(split.getValue("tokenizer_config.json"))
        QairtBundle.ensureTemplate(dir)
        val fixed = File(dir, "tokenizer_config.json").readText()
        assertEquals(jinja, config(dir).getValue("chat_template").jsonPrimitive.content)
        // 已經有的不動
        File(dir, "chat_template.jinja").writeText("別的")
        QairtBundle.ensureTemplate(dir)
        assertEquals(fixed, File(dir, "tokenizer_config.json").readText())
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") })
        store().delete(spec.id)

        val none = files() + ("tokenizer_config.json" to "{}".toByteArray())
        refuses(zip(none + ("SHA256SUMS" to sums(none))), "chat template")
    }

    /** 真正的原因在幾十行收尾的紀錄前面，也要看得到。 */
    @Test
    fun failureLogKeepsTheReason() {
        val t = "12-31 22:44:40.500"
        val why = "$t E/GenieXSdk(11728): LLMPipeline: tokenizer_config.json at '/x' has no chat_template"
        val last = "$t E/GenieXSdk(11728): [JNI] create() failed, error code: -100201"
        val lines = listOf("$t I/GenieXSdk(11728): loading", why) +
            List(80) { "$t E/tw.jptranslator.beta(11728): vendor/qcom/proprietary/adsprpc/src/fastrpc_apps_user.c:$it" } +
            listOf(last, "$t W/GenieX  (11728): java.lang.RuntimeException: x", "$t W/GenieX  (11728): \tat com.geniex.sdk.Llm.create(Native Method)")
        assertEquals(listOf(why, last, "$t W/GenieX  (11728): java.lang.RuntimeException: x"), QairtBundle.failureLog(lines))
        assertEquals(listOf(lines[0]), QairtBundle.failureLog(lines.take(1)))
        assertTrue(QairtBundle.failureLog(listOf("別的")).isEmpty())
    }

    private class Fake(first: Long) : NpuLlmBackend {
        private var next = first
        val live = HashSet<Long>()
        override val lastError: String? = null
        override fun init() {}
        override fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int) = next++.also { live += it }
        override fun free(handle: Long) { live -= handle }
        override fun setThreads(handle: Long, threads: Int, threadsBatch: Int) {}
        override fun modelInfo(handle: Long) = ""
        override fun hasChatTemplate(handle: Long) = false
        override fun applyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray? = null
        override fun systemInfo() = ""
        override fun devices() = ""
        override fun run(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: LlamaNative.RunCallback) = 0
    }

    /** 載過編譯版之後：GGUF 這次不能再放 NPU（會卡住），照自動的改用 CPU；編譯版自己可以換供電模式重載。 */
    @Test
    fun ggufStaysOffTheNpuAfterABundle() = runBlocking {
        val cpu = Fake(1000)
        val npu = Fake(1)
        val r = RoutingLlmBackend(cpu, npu, shared = { false }, sizeOf = { 1 })
        fun load(path: String, d: LlmDevice) = r.load(path, 4096, 4, 4, 1, 0, d)
        val gguf = load("/m/a.gguf", LlmDevice.NPU)
        assertTrue(gguf in npu.live)
        r.free(gguf)
        assertFalse(r.npuNeedsRestart)

        val b = "/m/qairt-x/genie_config.json"
        assertEquals("編譯版不能在 CPU 上跑", 0L, load(b, LlmDevice.CPU))
        assertEquals(0L, load(b, LlmDevice.AUTO))
        assertFalse(r.npuNeedsRestart)
        repeat(3) {
            val h = load(b, LlmDevice.NPU)
            assertTrue(h in npu.live)
            assertEquals(LlmDevice.NPU, r.placement(h))
            r.free(h)
            assertTrue(npu.live.isEmpty())
        }
        assertTrue(r.npuNeedsRestart)
        assertEquals(0L, load("/m/a.gguf", LlmDevice.NPU))
        assertTrue(load("/m/a.gguf", LlmDevice.AUTO) in cpu.live)
    }

    @Test
    fun showsTranslationsSideBySide() {
        fun side(name: String, vararg t: String) = QairtCompare.Side(name, t.toList(), 2000, 1500, 100, 30, t.count { it.isBlank() })
        val a = side("GGUF・NPU", "你好", "再見")
        val b = side("編譯版", "你好", "")
        val lines = QairtCompare.lines(listOf("こんにちは", "さようなら"), a, listOf(a, b))
        assertTrue("和「GGUF・NPU」一模一樣：編譯版 1／2 句" in lines)
        assertTrue("　都一樣：你好" in lines)
        assertTrue("　GGUF・NPU：再見" in lines && "　編譯版：（沒有譯文）" in lines)
        assertTrue("⚠ 1 句" in QairtCompare.summary(b))
        assertEquals(40, QairtCompare.LINES.distinct().size)
    }

    @Test
    fun comparesModelsWithinTheSameWay() {
        fun run(model: String, way: HeatWay, n: Int) = HeatRun(model, way, "", n, 180_000, 35f, 38f, 6.0, 1.0, 1.0, 1.0, baseC = 35)
        val lines = HeatReport.acrossModels(listOf(run("a", HeatWay.NPU_BURST, 100), run("a", HeatWay.CPU, 50), run("b", HeatWay.NPU_BURST, 200)))
        assertEquals(3, lines.size)
        assertEquals("NPU 全速：", lines[0])
        assertTrue(lines[2], "b：一句 0.90 秒、5.4 焦耳" in lines[2])
    }
}
