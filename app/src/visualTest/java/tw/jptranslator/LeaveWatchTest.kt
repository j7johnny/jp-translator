package tw.jptranslator

import android.app.Activity
import android.app.AlarmManager
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tw.jptranslator.core.LeaveMode
import tw.jptranslator.core.LeaveWatch
import tw.jptranslator.models.DownloadService
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.ScreenTranslateService
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.SubtitleService
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import java.time.Duration

/**
 * [LeaveWatch] 接到系統的部分：畫面、服務、鬧鐘。尤其是即時字幕、螢幕翻譯——它們執行時 App 本來就不在前景，絕對不能被收掉。
 * 真的系統怎麼凍結、叫醒、回來，在模擬器上測（scripts/leave-test.py）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LeaveWatchTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java))
    private var exits = 0
    private var saves = 0
    private var cached = true
    private var used = true
    private var recents = true
    private var diskFull = false
    private var mode = LeaveMode.MINUTE
    private val watch by lazy {
        LeaveWatch(
            app, App.graph.scope, { mode }, { used },
            running = {
                listOfNotNull("字幕".takeIf { SubtitleBus.running.value }, "螢幕".takeIf { ScreenTranslateBus.running.value }, "影片".takeIf { VideoSubtitleBus.running.value })
            },
            stuck = { false }, returning = { false }, save = { saves++; if (diskFull) error("空間不足") }, exit = { exits++ }, cached = { cached }, inRecents = { recents },
        ).also { it.start(SubtitleBus.running, ScreenTranslateBus.running, VideoSubtitleBus.running) }
    }

    @Before
    fun quiet() {
        App.graph.catalog.urls = emptyList()
        App.graph.exit = { exits += 100 }
        // 這裡只看 watch 這一個；App 自己的那個不要排鬧鐘
        App.graph.settings.update { it.copy(leaveMode = LeaveMode.SYSTEM) }
    }

    @After
    fun clean() {
        SubtitleBus._running.value = false
        ScreenTranslateBus._running.value = false
        VideoSubtitleBus._running.value = false
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    /** 鬧鐘響，等它做完（存檔在別的執行緒）。 */
    private fun ring() {
        watch.onAlarm()
        repeat(20) {
            pass(1)
            Thread.sleep(5)
        }
    }

    private fun due(): Long? = alarms.peekNextScheduledAlarm()?.triggerAtMs?.minus(SystemClock.elapsedRealtime())

    private fun visit(): org.robolectric.android.controller.ActivityController<Activity> {
        watch
        return Robolectric.buildActivity(Activity::class.java).create().start().resume().visible()
    }

    @Test
    fun leavesAfterAMinuteAndComesBack() {
        val a = visit()
        idle()
        assertNull(due())
        a.pause().stop()
        assertEquals(60_000L, due())
        pass(30)
        // 中途回來：取消，再離開時重新算
        a.restart().resume()
        assertNull(due())
        a.pause().stop()
        assertEquals(60_000L, due())
        pass(61)
        ring()
        assertEquals(1, saves)
        assertEquals(1, exits)
    }

    /** 鬧鐘響的時候剛好又有人在用、時間還沒到：不收。 */
    @Test
    fun alarmIsCheckedAgain() {
        val a = visit()
        a.pause().stop()
        pass(20)
        ring()
        assertEquals(0, exits)
        assertNotNull(due())
        pass(61)
        // 系統說還在用（有前景服務、浮動視窗、快速設定面板）
        cached = false
        ring()
        assertEquals(0, exits)
        assertTrue(due()!! > 0)
        cached = true
        pass(61)
        // 收到一半又打開了
        watch.onAlarm()
        pass(0)
        a.restart().resume()
        repeat(10) { pass(1); Thread.sleep(5) }
        assertEquals(0, exits)
        assertNull(due())
    }

    /** 三種背景功能各跑三個小時：一次都不收；停下來之後才開始算。 */
    @Test
    fun backgroundFeaturesKeepItAlive() {
        for (bus in listOf(SubtitleBus._running, ScreenTranslateBus._running, VideoSubtitleBus._running)) {
            exits = 0
            val a = visit()
            bus.value = true
            idle()
            a.pause().stop()
            assertNull(due())
            repeat(180) {
                pass(60)
                // 就算有以前留下的鬧鐘也不收
                watch.onAlarm()
                pass(7)
            }
            assertEquals(0, exits)
            assertNull(due())
            bus.value = false
            idle()
            assertEquals(60_000L, due())
            pass(61)
            ring()
            assertEquals(1, exits)
            a.destroy()
        }
    }

    /** 離開之後才從快速設定的方塊、通知開始：鬧鐘要取消；正在收的也要停下來。 */
    @Test
    fun startingLaterCancels() {
        val a = visit()
        a.pause().stop()
        pass(61)
        watch.onAlarm()
        pass(0)
        SubtitleBus._running.value = true
        repeat(10) { pass(1); Thread.sleep(5) }
        assertEquals(0, exits)
        assertNull(due())
    }

    /** 服務從建立到結束都登記著：還在等授權、還沒說「執行中」時也算。 */
    @Test
    fun servicesHoldFromCreateToDestroy() {
        val holds = App.graph.leave.holds
        for ((type, name) in listOf(
            SubtitleService::class.java to "即時字幕", ScreenTranslateService::class.java to "螢幕翻譯",
            VideoSubtitleService::class.java to "影片、文件", DownloadService::class.java to "下載",
        )) {
            val s = Robolectric.buildService(type, Intent(app, type)).create()
            assertTrue("$name 建立之後", name in holds.names.value)
            s.destroy()
            assertFalse("$name 結束之後", name in holds.names.value)
        }
    }

    /** 安全模式沒有建立任何元件，但留在通知列的按鈕還按得到：服務照樣會被建立，什麼都不做就結束，不能再當一次。 */
    @Test
    fun notificationButtonsInSafeModeDoNothing() {
        val field = App::class.java.getDeclaredField("graph").apply { isAccessible = true }
        val graph = field.get(null)
        field.set(null, null)
        try {
            assertFalse(App.ready)
            for ((type, action) in listOf(
                SubtitleService::class.java to SubtitleService.ACTION_STOP,
                ScreenTranslateService::class.java to ScreenTranslateService.ACTION_STOP,
                VideoSubtitleService::class.java to VideoSubtitleService.ACTION_CANCEL,
                VideoSubtitleService::class.java to VideoSubtitleService.ACTION_PAUSE,
                VideoSubtitleService::class.java to VideoSubtitleService.ACTION_RESUME,
            )) {
                val s = Robolectric.buildService(type, Intent(app, type).setAction(action)).create().startCommand(0, 1)
                assertTrue("$action 之後結束", shadowOf(s.get()).isStoppedBySelf)
                s.destroy()
            }
        } finally {
            field.set(null, graph)
        }
    }

    @Test
    fun otherScreensWaitLonger() {
        val a = visit()
        watch.openedOther()
        a.pause().stop()
        assertEquals(600_000L, due())
        // 回來過再離開：照平常的時間
        a.restart().resume()
        a.pause().stop()
        assertEquals(60_000L, due())
    }

    @Test
    fun leavesEvenIfSavingFails() {
        diskFull = true
        visit().pause().stop()
        pass(61)
        ring()
        assertEquals(1, exits)
    }

    /** 從最近使用的 App 滑掉：很快就收；但字幕還開著就不收。 */
    @Test
    fun swipedAway() {
        val a = visit()
        recents = false
        a.pause().stop().destroy()
        assertEquals(10_000L, due())
        ScreenTranslateBus._running.value = true
        idle()
        assertNull(due())
    }

    @Test
    fun settingAndUnused() {
        val a = visit()
        mode = LeaveMode.SYSTEM
        a.pause().stop()
        assertNull(due())
        mode = LeaveMode.TEN
        watch.refresh()
        assertEquals(600_000L, due())
        used = false
        watch.refresh()
        assertNull(due())
    }

    /** 真的 App：打開 → 離開 → 收掉，翻譯頁的卡片、字幕留下來。 */
    @Test
    fun realAppLeaves() {
        val g = App.graph
        g.settings.update { it.copy(leaveMode = LeaveMode.MINUTE) }
        g.warmUp()
        assertNotNull(g.leave)
        g.translatePage = { tw.jptranslator.core.LeftPage(input = "還沒送出") }
        val a = Robolectric.buildActivity(Activity::class.java).create().start().resume()
        a.pause().stop()
        idle()
        // Robolectric 裡沒有「最近使用的 App」清單：當作已經滑掉
        assertEquals(10_000L, due())
        pass(61)
        // Robolectric 說這個行程在前景：系統這一關要擋下來
        g.leave.onAlarm()
        repeat(10) { pass(1); Thread.sleep(5) }
        assertEquals(0, exits)
    }
}
