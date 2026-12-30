package tw.jptranslator

import android.content.Intent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.StartupGuard
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.HomeActivity

/** 啟動檢查：建立 App（AppGraph）並打開主畫面，看會不會在 Java／Kotlin 層就出錯（原生函式庫在電腦上不會載入）。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class StartupCheckTest {
    /** 首次開啟的導引會去讀線上清單；測試不要真的連線。 */
    @org.junit.Before
    fun stayOffline() {
        App.graph.catalog.urls = emptyList()
    }

    @Test
    fun appAndHomeActivityStart() {
        Robolectric.buildActivity(HomeActivity::class.java).setup()
        StartupGuard.startupError?.let { throw AssertionError("建立 App 元件失敗：$it", it) }
        check(!StartupGuard.safeMode) { "進了安全模式（沒有錯誤紀錄）" }
        println("啟動成功：對話的翻譯在 ${App.graph.llmDevice(tw.jptranslator.models.UseCase.CONVERSATION, tw.jptranslator.models.ModelCatalog.llm.first())}")
    }

    /** 重新開啟 App 之後接著處理影片；不是 App 自己送來的 Intent 不能叫它開始。 */
    @Test
    fun restartContinuesThePausedVideo() {
        val store = VideoSubtitleBus.store
        fun open(id: String, token: String?): VideoJobPhase? {
            store.add(VideoJob(id = id, uri = "content://test/$id", displayName = id, options = VideoJobOptions(), createdAt = 1))
            store.update(id) { it.copy(phase = VideoJobPhase.PAUSED) }
            App.graph.needsRestart(store.get(id)!!)
            val intent = HomeActivity.continueVideo(Intent(App.graph.app, HomeActivity::class.java), id, restarted = true)
            if (token != null) intent.putExtra(HomeActivity.EXTRA_TOKEN, token)
            Robolectric.buildActivity(HomeActivity::class.java, intent).setup()
            return store.get(id)?.phase
        }
        check(open("aaaaaaaa-0000-0000-0000-000000000001", "別人") == VideoJobPhase.PAUSED)
        check(open("aaaaaaaa-0000-0000-0000-000000000002", null) == VideoJobPhase.QUEUED)
    }
}
