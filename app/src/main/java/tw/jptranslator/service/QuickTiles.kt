package tw.jptranslator.service

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import tw.jptranslator.R
import tw.jptranslator.ui.MainActivity

/**
 * 快速設定面板（從螢幕上方往下拉）裡的方塊：不用先打開 App、切分頁，
 * 在任何 App 裡拉下面板點一下就能開始或停止。
 *
 * 開始時還是要經過 App（系統規定螢幕擷取要在畫面上徵求同意），
 * 同意之後 App 會自己退到背景，回到原本的畫面。
 */
abstract class StartTileService : TileService() {
    /** 要打開並直接開始的分頁（[MainActivity.EXTRA_START] 的值）。 */
    protected abstract val tabKey: String
    protected abstract val running: StateFlow<Boolean>
    protected abstract fun stopFeature()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        // 面板開著的時候，服務開始或停止都要馬上反映在方塊上
        watching?.cancel()
        watching = scope.launch { running.collect { render(it) } }
    }

    override fun onStopListening() {
        watching?.cancel()
        watching = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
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
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_START, tabKey)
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

/** 請系統把方塊加到快速設定面板（系統會跳出確認視窗，使用者不用自己進編輯畫面拖曳）。 */
object QuickTiles {
    /** [onAdded]：方塊已經在面板裡了（剛加入，或本來就有）。 */
    fun requestAdd(context: Context, screen: Boolean, onAdded: () -> Unit) {
        val manager = context.getSystemService(StatusBarManager::class.java) ?: return
        val service = if (screen) ScreenTileService::class.java else SubtitleTileService::class.java
        val label = context.getString(if (screen) R.string.tile_screen else R.string.tile_subtitles)
        val icon = Icon.createWithResource(context, if (screen) R.drawable.ic_tile_screen else R.drawable.ic_tile_subtitles)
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
                    else -> Toast.makeText(
                        context, "無法自動加入，請下拉快速設定面板 → 編輯，把「$label」拖進去", Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }.onFailure {
            Toast.makeText(context, "無法自動加入，請下拉快速設定面板 → 編輯，把「$label」拖進去", Toast.LENGTH_LONG).show()
        }
    }
}

/** 快速設定方塊：螢幕翻譯。 */
class ScreenTileService : StartTileService() {
    override val tabKey = "screen"
    override val running get() = ScreenTranslateBus.running
    override fun stopFeature() = ScreenTranslateService.stop(this)
}

/** 快速設定方塊：影音字幕。 */
class SubtitleTileService : StartTileService() {
    override val tabKey = "subtitles"
    override val running get() = SubtitleBus.running
    override fun stopFeature() = SubtitleService.stop(this)
}
