package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.llm.NpuPlan
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind

class NpuPlanTest {
    private fun spec(id: String) = ModelCatalog.llm.first { it.id == id }

    @Test
    fun smallModelsKeepOneSession() {
        for (m in ModelCatalog.llm.filter { ModelFacts.npuTested(it) && !NpuPlan.isBig(it.totalBytes) }) {
            assertEquals("${m.id} 實測過的放法不能變", listOf("npu"), NpuPlan.devices(m.totalBytes))
            assertEquals(512, NpuPlan.microBatch(m.totalBytes))
            assertEquals(30_000L, NpuPlan.loadMs(m.totalBytes))
            assertNull(NpuPlan.memoryTrouble(m.totalBytes, 0))
        }
    }

    @Test
    fun bigModelsAreSplit() {
        val sakura = spec(ModelCatalog.SAKURA_14B_NPU).totalBytes
        assertEquals(listOf("HTP0,HTP1,HTP2,HTP3", "HTP0,HTP1,HTP2", "npu"), NpuPlan.devices(sakura))
        assertEquals(listOf(4, 3, 1), NpuPlan.devices(sakura).map(NpuPlan::sessions))
        assertEquals(listOf("HTP0,HTP1,HTP2", "HTP0,HTP1", "npu"), NpuPlan.devices(spec("hy-mt3-7b").totalBytes))
        assertTrue(NpuPlan.loadMs(sakura) in 120_000..180_000)
        // 影片工作超過 5 分鐘沒有進展會被當成卡住：載入的上限要比它短
        assertTrue(NpuPlan.loadMs(sakura) + 90_000 < 5 * 60_000)
    }

    @Test
    fun crashOfABigModelDoesNotBlockOthers() {
        val sakura = spec(ModelCatalog.SAKURA_14B_NPU).name
        val small = spec("hy-mt3-1.8b").name
        val mark = LocalLlm.NPU_MARK
        val big = ModelCatalog.llm.filter { NpuPlan.isBig(it.totalBytes) }.map { it.name }
        fun avoid(step: String, name: String) = NpuPlan.avoid(listOf(step), mark, name, big)
        assertTrue(avoid("用 $sakura 翻譯$mark（17:06:31 開始）", sakura))
        assertFalse(avoid("用 $sakura 翻譯$mark（17:06:31 開始）", small))
        // 小模型出的事：NPU 本身可能有問題，全部先不用
        assertTrue(avoid("用 $small 翻譯$mark（17:06:31 開始）", small))
        assertTrue(avoid("用 $small 翻譯$mark（17:06:31 開始）", sakura))
        // 不是在 NPU 上的不算
        assertFalse(avoid("用 $sakura 翻譯（17:06:31 開始）", sakura))
        // 順利翻了很多次才出事的是偶發：接著翻長片時照樣用 NPU
        assertFalse(avoid("用 $sakura 翻譯$mark${NpuPlan.runLabel(140)}（17:06:31 開始）", sakura))
        assertFalse(avoid("用 $small 翻譯$mark${NpuPlan.runLabel(140)}（17:06:31 開始）", small))
        assertTrue(avoid("用 $sakura 翻譯$mark${NpuPlan.runLabel(3)}（17:06:31 開始）", sakura))
        assertTrue(avoid("載入翻譯模型 $sakura$mark（17:06:31 開始）", sakura))
        assertEquals(256, NpuPlan.microBatch(spec(ModelCatalog.SAKURA_14B_NPU).totalBytes))
    }

    @Test
    fun memory() {
        val b = 9_001_751_840L
        assertNotNull(NpuPlan.memoryTrouble(b, 6_000_000_000))
        assertNull(NpuPlan.memoryTrouble(b, 12_000_000_000))
    }

    @Test
    fun formats() {
        assertEquals("IQ4_XS", NpuPlan.unsupportedFormat("Sakura-Galtransl-7B-v3.7-IQ4_XS.gguf"))
        assertEquals("IQ4XS", ModelFacts.npuUnsupported(spec("sakura-14b-v2")))
        assertNull(NpuPlan.unsupportedFormat("model-IQ4_NL.gguf"))
        assertNull(NpuPlan.unsupportedFormat("Qwen3.5-4B-Q4_K_M.gguf"))
        assertNull(ModelFacts.npuUnsupported(spec(ModelCatalog.SAKURA_14B_NPU)))
        // 除了兩個 IQ4_XS 的，清單裡的都可以放上 NPU
        assertEquals(
            listOf("galtransl-7b-v3.7", "sakura-14b-v2"),
            ModelCatalog.llm.filter { it.kind == ModelKind.LLM && ModelFacts.npuUnsupported(it) != null }.map { it.id },
        )
        // 兩個大的在 1.9.0-beta8 用實驗頁確認過；沒確認過的不自動放上去
        assertTrue(ModelFacts.npuTested(spec(ModelCatalog.SAKURA_14B_NPU)))
        assertTrue(ModelFacts.npuTested(spec("hy-mt3-7b")))
        assertFalse(ModelFacts.npuTested(spec("index-translate-9b")))
    }

    @Test
    fun bigModelStartsFreshAfterOcrOrAHang() {
        val big = 9_000_000_000L
        val small = 1_100_000_000L
        assertTrue(NpuPlan.freshStart(onNpu = true, hung = false, usedByOcr = true, bytes = big, loaded = false))
        assertTrue(NpuPlan.freshStart(onNpu = true, hung = true, usedByOcr = false, bytes = small, loaded = false))
        // 不用重新開啟：小模型、已經載好了、沒用過文字辨識、本來就用 CPU
        assertFalse(NpuPlan.freshStart(onNpu = true, hung = false, usedByOcr = true, bytes = small, loaded = false))
        assertFalse(NpuPlan.freshStart(onNpu = true, hung = false, usedByOcr = true, bytes = big, loaded = true))
        assertFalse(NpuPlan.freshStart(onNpu = true, hung = false, usedByOcr = false, bytes = big, loaded = false))
        assertFalse(NpuPlan.freshStart(onNpu = false, hung = true, usedByOcr = true, bytes = big, loaded = false))
    }
}
