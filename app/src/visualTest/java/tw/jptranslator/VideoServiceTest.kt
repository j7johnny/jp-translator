package tw.jptranslator

import android.app.NotificationManager
import android.content.Intent
import android.os.BatteryManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.video.RecognitionState
import tw.jptranslator.engine.video.RecognizedSegment
import tw.jptranslator.engine.video.TranslatedLine
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService

/** 影片服務整個跑一遍（不需要模型：已經辨識、翻譯好的中文影片，只剩整理和存檔）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoServiceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = VideoSubtitleBus.store

    private fun add(id: String, phase: VideoJobPhase) {
        store.add(VideoJob(id = id, uri = "content://x/$id", displayName = "$id.mp4", phase = phase, options = VideoJobOptions(sourceLang = Lang.ZH)))
        repeat(20) { store.appendSegment(id, RecognizedSegment(it * 2000L, it * 2000L + 1500, "第${it}句", "zh")) }
        // 1.9.1 起中文影片會翻成日文：先放好譯文，這裡只看暫停、繼續、停用
        repeat(20) { store.appendTranslation(id, TranslatedLine(it + 1, "第${it}句", "${it}番目")) }
        store.saveRecognitionState(id, RecognitionState(40_000, complete = true))
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) {
            check(System.currentTimeMillis() < end) { "$what 沒有發生：${store.jobs.value.map { it.id to it.phase to it.error }}" }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test
    fun pauseResumeAndLock() {
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_TEMPERATURE, 390))
        add("a", VideoJobPhase.QUEUED)
        add("b", VideoJobPhase.QUEUED)
        VideoSubtitleService.pause()
        assertEquals(listOf(VideoJobPhase.PAUSED, VideoJobPhase.PAUSED), store.jobs.value.map { it.phase })
        assertNull(VideoSubtitleBus.busyMessage())

        // 處理中：其他用法的翻譯一律擋下來
        VideoSubtitleBus._running.value = true
        val e = runCatching { runBlocking { App.graph.translator.translate("こんにちは", Lang.JA, Lang.ZH, useCase = UseCase.SCREEN) } }.exceptionOrNull()
        assertTrue("$e", "暫停" in e?.message.orEmpty())
        VideoSubtitleBus._running.value = false

        // 繼續其中一部：暫停的全部接著做，做完服務自己結束、解除停用
        assertTrue(VideoSubtitleService.resume(app, "a"))
        val service = Robolectric.buildService(VideoSubtitleService::class.java, Intent().setAction(VideoSubtitleService.ACTION_RUN)).create().startCommand(0, 1)
        waitFor("兩部都做完") { store.jobs.value.all { it.phase == VideoJobPhase.DONE } }
        waitFor("解除停用") { !VideoSubtitleBus.running.value }
        assertEquals(listOf(20, 20), store.jobs.value.map { it.translatedCues })
        assertEquals("0番目", store.loadCues("a")!!.first().translation)

        // 在通知上按暫停、繼續
        add("c", VideoJobPhase.PAUSED)
        service.withIntent(Intent().setAction(VideoSubtitleService.ACTION_PAUSE)).startCommand(0, 2)
        assertEquals(VideoJobPhase.PAUSED, store.get("c")!!.phase)
        service.withIntent(Intent().setAction(VideoSubtitleService.ACTION_RESUME)).startCommand(0, 3)
        waitFor("從通知繼續") { store.get("c")!!.phase == VideoJobPhase.DONE }
        waitFor("解除停用") { !VideoSubtitleBus.running.value }
        assertTrue(app.getSystemService(NotificationManager::class.java).activeNotifications.none { it.id == 2005 })
        service.destroy()
    }
}
