package tw.jptranslator.service

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.Flavors
import tw.jptranslator.ui.HomeActivity

/** 「打開 App 並直接開始」的 Intent：方塊和桌面捷徑共用。 */
private fun startIntent(context: Context, extra: String, value: String): Intent =
    Intent(context, HomeActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        // App 已經開著時送到原本的畫面（onNewIntent），不要另外再開一個，也不要清掉原本的內容
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(extra, value)
        .putExtra(HomeActivity.EXTRA_TOKEN, App.graph.settings.launchToken)

/**
 * 快速設定面板（從螢幕上方往下拉）裡的方塊：不用先打開 App、切分頁，
 * 在任何 App 裡拉下面板點一下就能開始或停止。
 *
 * 開始時還是要經過 App（系統規定螢幕擷取要在畫面上徵求同意），
 * 同意之後 App 會自己退到背景，回到原本的畫面。
 *
 * 方塊是「主動更新」的（manifest 裡的 ACTIVE_TILE）：系統不會每次拉下面板就把 App 叫起來，
 * 而是服務開始或停止時由 [QuickTiles.watch] 通知系統更新。
 */
abstract class StartTileService : TileService() {
    /** 要打開並直接開始的分頁（[HomeActivity.EXTRA_START] 的值）。 */
    protected abstract val tabKey: String
    protected abstract val running: StateFlow<Boolean>
    protected abstract fun stopFeature()

    override fun onStartListening() {
        super.onStartListening()
        render(running.value)
    }

    private fun render(on: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (on) "執行中・點一下停止" else "點一下開始"
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (running.value) {
            stopFeature()
            return
        }
        if (isLocked) unlockAndRun { open() } else open()
    }

    private fun open() {
        // 安全模式（上次一打開就閃退）沒有任何元件：只把 App 打開，讓它顯示原因
        val intent = if (App.ready) {
            startIntent(this, HomeActivity.EXTRA_START, tabKey)
        } else {
            Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this, tabKey.hashCode(), intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
    }
}

object QuickTiles {
    /** 服務開始或停止時，請系統更新方塊的樣子（行程剛啟動時也更新一次，以免停在舊的狀態）。 */
    fun watch(context: Context, scope: CoroutineScope) {
        val app = context.applicationContext
        fun refresh(service: Class<out TileService>) {
            runCatching { TileService.requestListeningState(app, ComponentName(app, service)) }
        }
        scope.launch(Dispatchers.Main) { ScreenTranslateBus.running.collect { refresh(ScreenTileService::class.java) } }
        scope.launch(Dispatchers.Main) { SubtitleBus.running.collect { refresh(SubtitleTileService::class.java) } }
    }

    /**
     * 請系統把方塊加到快速設定面板（系統會跳出確認視窗，使用者不用自己進編輯畫面拖曳）。
     * [onAdded]：方塊已經在面板裡了（剛加入，或本來就有）。
     */
    fun requestAdd(context: Context, screen: Boolean, onAdded: () -> Unit) {
        val manager = context.getSystemService(StatusBarManager::class.java) ?: return
        val service = if (screen) ScreenTileService::class.java else SubtitleTileService::class.java
        val label = context.getString(if (screen) R.string.tile_screen else R.string.tile_subtitles)
        val icon = Icon.createWithResource(context, if (screen) R.drawable.ic_tile_screen else R.drawable.ic_tile_subtitles)
        val manual = "無法自動加入，請下拉快速設定面板 → 編輯，把「$label」拖進去"
        runCatching {
            manager.requestAddTileService(ComponentName(context, service), label, icon, context.mainExecutor) { result ->
                when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> {
                        onAdded()
                        Toast.makeText(context, "已加入：從螢幕上方往下拉，就能看到「$label」", Toast.LENGTH_LONG).show()
                    }
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> {
                        onAdded()
                        Toast.makeText(context, "「$label」已經在快速設定面板裡了", Toast.LENGTH_SHORT).show()
                    }
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit // 使用者按了取消
                    else -> Toast.makeText(context, manual, Toast.LENGTH_LONG).show()
                }
            }
        }.onFailure { Toast.makeText(context, manual, Toast.LENGTH_LONG).show() }
    }
}

/**
 * 桌面長按 App 圖示出現的捷徑。用「動態捷徑」而不是寫在 XML 裡的靜態捷徑：
 * 靜態捷徑一定會把 App 原本的畫面整個清掉重開（對話紀錄、拍好的照片都會不見）。
 * 捷徑掛在現在的桌面入口上：換了口味，系統會停用掛在舊入口的捷徑，所以換完要重新 [publish]。
 */
object AppShortcuts {
    fun publish(context: Context) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        val entry = (Flavors.current(context) ?: return).component(context)
        fun shortcut(id: String, label: Int, icon: Int, extra: String, value: String, rank: Int) =
            ShortcutInfo.Builder(context, id)
                .setActivity(entry)
                .setShortLabel(context.getString(label))
                .setIcon(Icon.createWithResource(context, icon))
                .setIntent(startIntent(context, extra, value))
                .setRank(rank)
                .build()
        runCatching {
            manager.dynamicShortcuts = listOf(
                shortcut("start_screen", R.string.shortcut_screen, R.drawable.ic_shortcut_screen, HomeActivity.EXTRA_START, "screen", 0),
                shortcut("start_subtitles", R.string.shortcut_subtitles, R.drawable.ic_shortcut_subtitles, HomeActivity.EXTRA_START, "subtitles", 1),
                shortcut("tab_camera", R.string.shortcut_camera, R.drawable.ic_shortcut_camera, HomeActivity.EXTRA_TAB, "camera", 2),
                shortcut("tab_conversation", R.string.shortcut_conversation, R.drawable.ic_shortcut_conversation, HomeActivity.EXTRA_TAB, "conversation", 3),
            )
        }
    }
}

/** 快速設定方塊：螢幕翻譯。 */
class ScreenTileService : StartTileService() {
    override val tabKey = "screen"
    override val running get() = ScreenTranslateBus.running
    override fun stopFeature() = ScreenTranslateService.stop(this)
}

/** 快速設定方塊：即時字幕。 */
class SubtitleTileService : StartTileService() {
    override val tabKey = "subtitles"
    override val running get() = SubtitleBus.running
    override fun stopFeature() = SubtitleService.stop(this)
}
