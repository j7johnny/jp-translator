package tw.jptranslator

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.Lang
import tw.jptranslator.core.LeftPage
import tw.jptranslator.ui.HomeActivity
import tw.jptranslator.ui.translate.TranslateCard

/** App 自己收掉之後又打開：翻譯頁的卡片、還沒送出的字放回來；全新打開的不放。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class LeftPageTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val left = LeftPage(listOf(TranslateCard(7, Lang.JA, "終電は何時ですか", "末班車是幾點？", pending = false)), "還沒送出")

    @Before
    fun ready() {
        App.graph.catalog.urls = emptyList()
        App.graph.settings.update { it.copy(onboardingDone = true, whatsNewSeen = true) }
    }

    private fun open() = ActivityScenario.launch<HomeActivity>(Intent(App.graph.app, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_TAB, "translate"))

    @Test
    fun cardsComeBackWhenRestored() {
        App.graph.leftPage = left
        open().use {
            rule.waitForIdle()
            // 全新打開：不放回去
            assertEquals(0, rule.onAllNodesWithText("末班車是幾點？").fetchSemanticsNodes().size)
            assertNotNull(App.graph.leftPage)
            it.recreate()
            rule.waitForIdle()
            rule.onNodeWithText("末班車是幾點？").assertIsDisplayed()
            rule.onNodeWithText("還沒送出").assertIsDisplayed()
            assertNull(App.graph.leftPage)
            // 下次收掉時留下的就是現在的內容
            assertEquals(left, App.graph.translatePage!!())
        }
        assertNull(App.graph.translatePage)
    }
}
