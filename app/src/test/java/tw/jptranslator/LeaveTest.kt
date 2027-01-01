package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Holds
import tw.jptranslator.core.Lang
import tw.jptranslator.core.LeaveFacts
import tw.jptranslator.core.LeaveMode
import tw.jptranslator.core.LeavePlan
import tw.jptranslator.core.LeftContent
import tw.jptranslator.core.LeftPage
import tw.jptranslator.core.LeftStore
import tw.jptranslator.engine.translate.Origin
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.service.SubtitleTrace
import tw.jptranslator.ui.translate.SpeechInfo
import tw.jptranslator.ui.translate.TranslateCard
import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread

/** 沒在用的時候收掉 App：什麼時候可以收、要等多久、收掉前留下的內容。接到系統的部分在 LeaveWatchTest。 */
class LeaveTest {
    private val idle = LeaveFacts(used = true, visible = false)

    @Test
    fun neverWhileInUse() {
        for (mode in LeaveMode.entries) for (returning in listOf(false, true)) for (recents in listOf(false, true)) for (stuck in listOf(false, true)) {
            val f = idle.copy(returning = returning, inRecents = recents, stuck = stuck)
            assertNull(LeavePlan.waitMs(f.copy(visible = true), mode))
            // 在背景做事的（字幕、螢幕翻譯…）：不管其他條件是什麼都不收
            assertNull(LeavePlan.waitMs(f.copy(busy = listOf("即時字幕")), mode))
            assertNull(LeavePlan.waitMs(f.copy(used = false), mode))
        }
    }

    @Test
    fun waits() {
        assertEquals(60_000L, LeavePlan.waitMs(idle, LeaveMode.MINUTE))
        assertEquals(600_000L, LeavePlan.waitMs(idle, LeaveMode.TEN))
        assertNull(LeavePlan.waitMs(idle, LeaveMode.SYSTEM))
        // 會回來的多等一下
        assertEquals(600_000L, LeavePlan.waitMs(idle.copy(returning = true), LeaveMode.MINUTE))
        // 已經從最近使用的 App 滑掉：不用等
        assertEquals(LeavePlan.GONE_MS, LeavePlan.waitMs(idle.copy(inRecents = false, returning = true), LeaveMode.TEN))
        assertNull(LeavePlan.waitMs(idle.copy(inRecents = false), LeaveMode.SYSTEM))
        // NPU 卡住：選「交給系統」也要收，不然不會恢復
        assertEquals(LeavePlan.STUCK_MS, LeavePlan.waitMs(idle.copy(stuck = true), LeaveMode.SYSTEM))
    }

    /** 同一個名稱開始兩次、結束一次，還算在做；好幾條執行緒一起來也不會算錯。 */
    @Test
    fun holdsCount() {
        val h = Holds()
        h.begin("下載"); h.begin("下載"); h.end("下載")
        assertEquals(listOf("下載"), h.names.value)
        h.end("下載")
        (1..8).map { thread { repeat(500) { h.during("影片") {} } } }.forEach { it.join() }
        assertTrue(h.names.value.isEmpty())
        runCatching { h.during("影片") { error("失敗") } }
        assertTrue(h.names.value.isEmpty())
    }

    @Test
    fun leftContentComesBackOnce() {
        val file = File(Files.createTempDirectory("left").toFile(), "left.json")
        val store = LeftStore(file)
        val info = TranslationInfo("模型", "NPU", fellBack = "原因", ms = 580, origin = Origin.KEPT)
        val content = LeftContent(
            LeftPage(
                listOf(
                    TranslateCard(3, Lang.JA, "こんにちは\n「元気？」", "你好", pending = false, info = info, speech = SpeechInfo("語音", "CPU", 60)),
                    TranslateCard(4, Lang.ZH, "還在翻", pending = true),
                    TranslateCard(5, Lang.ZH, "壞了", pending = false, error = "翻譯失敗"),
                ),
                "還沒送出",
            ),
            listOf(SubtitleLine(9, Lang.JA, "電車", "電車", done = true, trace = SubtitleTrace("語音", 30, info, 900))),
        )
        store.write(content)
        assertEquals(content, store.take())
        // 讀過就刪掉
        assertFalse(file.exists())
        assertTrue(store.take().isEmpty)
        // 沒有內容就不留檔案；壞掉的檔案當作沒有
        store.write(content)
        store.write(LeftContent())
        assertFalse(file.exists())
        file.writeText("{壞掉")
        assertTrue(store.take().isEmpty)
        assertFalse(file.exists())
    }
}
