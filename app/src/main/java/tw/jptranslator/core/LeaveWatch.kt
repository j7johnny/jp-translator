package tw.jptranslator.core

import android.app.Activity
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App

/** 離開 App、也沒有工作在跑之後，多久把 App 整個收掉（記憶體、NPU 都還給手機）。 */
enum class LeaveMode(val label: String, val waitMs: Long?) {
    MINUTE("1 分鐘", 60_000),
    TEN("10 分鐘", 10 * 60_000),
    SYSTEM("交給系統", null),
}

/** 正在做的事（名稱可以重複，開始一次、結束一次）。任何執行緒都可以叫。 */
class Holds {
    private val _names = MutableStateFlow<List<String>>(emptyList())
    val names: StateFlow<List<String>> = _names.asStateFlow()

    fun begin(name: String) = _names.update { it + name }

    fun end(name: String) = _names.update { it - name }

    inline fun <T> during(name: String, block: () -> T): T {
        begin(name)
        try {
            return block()
        } finally {
            end(name)
        }
    }
}

/** 決定要等多久時看的事。 */
data class LeaveFacts(
    /** 這次開 App 真的用過（打開過畫面、字幕或螢幕翻譯）。只是為了快速設定的方塊而啟動的不用收，本來就沒載入東西。 */
    val used: Boolean,
    /** App 的畫面在螢幕上。 */
    val visible: Boolean,
    /** 正在做的事：即時字幕、螢幕翻譯、影片、下載… 這些本來就是在背景做的。 */
    val busy: List<String> = emptyList(),
    /** 馬上會回來：從 App 打開檔案選擇器、系統設定、瀏覽器，或相機停在一張照片上。 */
    val returning: Boolean = false,
    /** 「最近使用的 App」裡還有這個 App。 */
    val inRecents: Boolean = true,
    /** NPU 沒有回應過：要重新啟動才會恢復，越早收越好。 */
    val stuck: Boolean = false,
)

object LeavePlan {
    /** NPU 卡住、從最近使用的 App 滑掉：等一下下就收。 */
    const val STUCK_MS = 15_000L
    const val GONE_MS = 10_000L

    /** 閒下來之後等多久收掉；現在不能收（在用、或設定成交給系統）是 null。 */
    fun waitMs(f: LeaveFacts, mode: LeaveMode): Long? {
        if (!f.used || f.visible || f.busy.isNotEmpty()) return null
        if (f.stuck) return STUCK_MS
        val wait = mode.waitMs ?: return null
        return when {
            !f.inRecents -> GONE_MS
            f.returning -> maxOf(wait, LeaveMode.TEN.waitMs!!)
            else -> wait
        }
    }
}

/**
 * 沒有在用的時候把 App 整個收掉：翻譯、語音、文字辨識的模型和 NPU 一次還給手機。
 * 只卸載模型不行：文字辨識用過 NPU 之後，翻譯模型全部關掉就要重新開啟 App 才能再用 NPU（見 RoutingLlmBackend）。
 *
 * 即時字幕、螢幕翻譯、影片、下載本來就不在前景，所以「看不到畫面」不代表沒在用。要三個地方都說閒著才收：
 * 1. [holds]：這些服務從建立到結束都登記著；匯入模型、存檔這種沒有服務的工作也登記。
 * 2. [running]：各個功能自己說正在執行。
 * 3. 系統看這個 App 是「快取」（沒有前景服務、沒有浮動視窗、沒有人在用）。
 *
 * 等的時間用系統的鬧鐘，不是自己倒數：Android 14 起 App 到背景約 10 秒就會被凍結，自己的計時器跟著停住。
 * 鬧鐘不用權限，時間不準（1 分鐘可能變成 1 分半），沒關係。
 *
 * 除了 [holds] 之外都在主執行緒上動。
 */
class LeaveWatch(
    private val app: Application,
    private val scope: CoroutineScope,
    private val mode: () -> LeaveMode,
    private val used: () -> Boolean,
    private val running: () -> List<String>,
    private val stuck: () -> Boolean,
    private val returning: () -> Boolean,
    /** 收掉之前把回來要用的內容存好。 */
    private val save: suspend () -> Unit,
    private val exit: () -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val cached: () -> Boolean = ::systemSaysCached,
    private val inRecents: () -> Boolean = { app.getSystemService(ActivityManager::class.java).appTasks.isNotEmpty() },
) {
    val holds = Holds()

    private val shown = HashSet<Activity>()

    /** 從 App 打開了別的畫面（檔案選擇器、系統設定…），還沒回來。 */
    private var away = false

    /** 從什麼時候開始閒著；-1 是現在有在用。 */
    private var since = -1L
    private var due = -1L
    private var closing: Job? = null

    /** 開始看。[changes]：任何一個變了就重新判斷。 */
    fun start(vararg changes: Flow<*>) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                shown += activity
                refresh()
            }

            override fun onActivityResumed(activity: Activity) {
                away = false
            }

            override fun onActivityStopped(activity: Activity) {
                shown -= activity
                // 轉螢幕、換主題時是先停掉再重開，不算離開
                if (!activity.isChangingConfigurations) refresh()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        for (flow in listOf(holds.names, *changes)) scope.launch(Dispatchers.Main.immediate) { flow.collect { refresh() } }
    }

    /** 從 App 打開別的畫面：會回來，多等一下。 */
    fun openedOther() {
        away = true
    }

    private fun facts(): LeaveFacts {
        val busy = (holds.names.value + running()).distinct()
        return LeaveFacts(
            used = used(),
            visible = shown.isNotEmpty(),
            busy = busy,
            returning = away || returning(),
            // 要問系統，用得到才問（下載進度每次變了都會來這裡）
            inRecents = shown.isNotEmpty() || busy.isNotEmpty() || runCatching { inRecents() }.getOrDefault(true),
            stuck = stuck(),
        )
    }

    /** 在用就取消鬧鐘；閒著就從開始閒著的時候算。 */
    fun refresh() {
        check(Looper.myLooper() == Looper.getMainLooper())
        val wait = LeavePlan.waitMs(facts(), mode())
        if (wait == null) {
            since = -1
            closing?.cancel()
            closing = null
            if (due >= 0) alarm().cancel(intent())
            due = -1
            return
        }
        if (since < 0) since = now()
        // 正在收：不用再排
        if (closing?.isActive == true) return
        val at = since + wait
        if (at == due) return
        due = at
        alarm().set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent())
    }

    /** 鬧鐘響了（[LeaveReceiver]）。 */
    fun onAlarm() {
        if (closing?.isActive == true) return
        alarm().cancel(intent())
        due = -1
        val wait = LeavePlan.waitMs(facts(), mode())
        // 中間又用過，或還沒到（改了設定、剛結束一個工作）：重新排
        if (wait == null || since < 0 || now() < since + wait) {
            refresh()
            return
        }
        closing = scope.launch(Dispatchers.Main) {
            // 收到鬧鐘的當下系統會把 App 當成正在做事，等它恢復原狀再問
            var quiet = false
            for (i in 0 until ASK_TIMES) {
                delay(ASK_MS)
                quiet = cached()
                if (quiet) break
            }
            if (!quiet) {
                // 系統說還有人在用（例如快速設定面板開著）：再等一輪
                AppLog.i("App", "本來要收掉，系統說還在用，先不收")
                since = -1
                due = -1
                closing = null
                refresh()
                return@launch
            }
            // 存不起來（空間滿了）也要收：不收的話會一直佔著記憶體
            try {
                withContext(Dispatchers.IO) { save() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w("App", "收掉之前沒辦法把內容存起來：${e.message}")
            }
            // 存檔的時候又打開了、又開始字幕了：refresh 會把這裡取消；再看一次才放心
            if (LeavePlan.waitMs(facts(), mode()) == null || !cached()) {
                closing = null
                refresh()
                return@launch
            }
            exit()
        }
    }

    private fun alarm() = app.getSystemService(AlarmManager::class.java)

    private fun intent() = PendingIntent.getBroadcast(
        app, 0, Intent(app, LeaveReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        const val ASK_MS = 500L
        const val ASK_TIMES = 12
    }
}

/** 系統看現在的 App：沒有畫面、沒有前景服務、沒有浮動視窗。 */
private fun systemSaysCached(): Boolean {
    val me = ActivityManager.RunningAppProcessInfo()
    return runCatching { ActivityManager.getMyMemoryState(me) }.isSuccess &&
        me.importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
}

/** [LeaveWatch] 的鬧鐘。App 已經不在時系統會為了它把 App 叫起來：那時什麼都沒載入，什麼都不用做。 */
class LeaveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (App.ready) App.graph.leave.onAlarm()
    }
}
