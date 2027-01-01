package tw.jptranslator

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.UiSkin
import tw.jptranslator.ui.HomeActivity

/** 換個包裝：不管從哪一種換到哪一種，都要停在原本那一頁（真的打開主畫面，一層一層點進去）。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class SkinSwitchTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @Before
    fun ready() {
        App.graph.catalog.urls = emptyList()
        App.graph.settings.update { it.copy(onboardingDone = true, whatsNewSeen = true, skin = UiSkin.PLAIN) }
    }

    @Test
    fun staysOnTheSamePage() {
        val open = Intent(App.graph.app, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_TAB, "settings")
        ActivityScenario.launch<HomeActivity>(open).use {
            rule.onNodeWithText("換個包裝").performScrollTo().performClick()
            rule.waitForIdle()
            val all = UiSkin.entries
            // 每一種換到每一種（包括原味和其他之間）
            val route = all.flatMap { a -> all.filter { it != a }.flatMap { b -> listOf(a, b) } } + UiSkin.PLAIN
            for (skin in route) {
                rule.onNode(hasText(skin.label) and hasText(skin.note)).performScrollTo().performClick()
                rule.waitForIdle()
                assertEquals(skin, App.graph.settings.current.skin)
                rule.onNodeWithText("換個包裝").assertIsDisplayed()
                rule.onNode(hasText(skin.label) and hasText(skin.note)).assertIsSelected()
            }
        }
    }
}
