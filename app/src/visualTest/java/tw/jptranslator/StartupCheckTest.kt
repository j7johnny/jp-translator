package tw.jptranslator

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tw.jptranslator.ui.MainActivity

/** 啟動檢查：建立 App（AppGraph）並打開主畫面，看會不會在 Java／Kotlin 層就出錯（原生函式庫在電腦上不會載入）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StartupCheckTest {
    @Test
    fun appAndMainActivityStart() {
        Robolectric.buildActivity(MainActivity::class.java).setup()
        println("啟動成功：設定頁 ${App.graph.settings.current.llmDevice}")
    }
}
