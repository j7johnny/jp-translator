package tw.jptranslator

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.StartupGuard
import tw.jptranslator.ui.MainActivity

/** 啟動檢查：建立 App（AppGraph）並打開主畫面，看會不會在 Java／Kotlin 層就出錯（原生函式庫在電腦上不會載入）。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class StartupCheckTest {
    @Test
    fun appAndMainActivityStart() {
        Robolectric.buildActivity(MainActivity::class.java).setup()
        StartupGuard.startupError?.let { throw AssertionError("建立 App 元件失敗：$it", it) }
        check(!StartupGuard.safeMode) { "進了安全模式（沒有錯誤紀錄）" }
        println("啟動成功：對話的翻譯在 ${App.graph.llmDevice(tw.jptranslator.models.UseCase.CONVERSATION, tw.jptranslator.models.ModelCatalog.llm.first())}")
    }
}
