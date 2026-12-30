package tw.jptranslator

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.Flavor
import tw.jptranslator.core.Flavors
import tw.jptranslator.core.StartupGuard
import tw.jptranslator.service.AppShortcuts
import tw.jptranslator.ui.HomeActivity
import tw.jptranslator.ui.LauncherActivity

/** 換個口味：不管怎麼切換，桌面入口永遠剛好一個，名稱、圖示、打開的畫面都對。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33, 35])
class FlavorTest {
    /** 首次開啟的導引會去讀線上清單；測試不要真的連線。 */
    @org.junit.Before
    fun stayOffline() {
        App.graph.catalog.urls = emptyList()
    }

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val pm get() = context.packageManager

    private fun entries() = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName),
        PackageManager.ResolveInfoFlags.of(0),
    ).map { it.activityInfo }

    private fun check(flavor: Flavor) {
        val entry = entries().single()
        assertEquals(flavor.component(context).className, entry.name)
        assertEquals(context.getString(flavor.launcherName), entry.loadLabel(pm).toString())
        assertEquals(LauncherActivity::class.java.name, entry.targetActivity)
        assertEquals(flavor, Flavors.current(context))
        assertEquals(entry.name, pm.getLaunchIntentForPackage(context.packageName)?.component?.className)
    }

    @Test
    fun everySwitchLeavesExactlyOneEntry() {
        check(Flavor.PLUM)
        for (from in Flavor.entries) for (to in Flavor.entries) {
            Flavors.apply(context, from)
            Flavors.apply(context, to)
            check(to)
        }
        Flavors.apply(context, Flavor.DEFAULT)
        check(Flavor.PLUM)
    }

    /** 1.x、2.0 預覽版的桌面圖示綁在這個名稱上，改掉的話升級後會從桌面消失。 */
    @Test
    fun defaultEntryKeepsTheOldLauncherName() {
        assertEquals("tw.jptranslator.ui.MainActivity", Flavor.DEFAULT.component(context).className)
        assertEquals("tw.jptranslator.beta", context.packageName)
        assertEquals(
            listOf("Salmon", "Classic", "Grill", "Cake", "Bao", "Wagui").map { "tw.jptranslator.beta.launcher.$it" },
            Flavor.entries.drop(1).map { it.component(context).className },
        )
    }

    @Test
    fun labelsFollowTheFlavor() {
        assertEquals(
            listOf("翻譯飯糰", "翻譯飯糰", "翻譯飯糰", "翻譯飯糰", "翻譯綠豆糕", "翻譯小籠包", "翻譯碗粿"),
            Flavor.entries.map { context.getString(it.launcherName) },
        )
        assertEquals("翻譯飯糰", context.applicationInfo.loadLabel(pm).toString())
    }

    /** 每一款都是自適應圖示，而且有單色圖層（Android 主題圖示）。 */
    @Test
    fun everyIconHasAThemedLayer() {
        for (flavor in Flavor.entries) {
            Flavors.apply(context, flavor)
            val info = entries().single()
            val icon = context.getDrawable(info.iconResource) as AdaptiveIconDrawable
            assertNotNull("$flavor 沒有單色圖層", icon.monochrome)
            assertNotNull(icon.foreground)
            assertEquals(context.getColor(flavor.background), (icon.background as ColorDrawable).color)
        }
    }

    /** 入口不正常（全部關掉、開了兩個）：打開 App 時修回剛好一個，沒事時不動使用者選的。 */
    @Test
    fun repairFixesMissingAndDuplicateEntries() {
        fun set(flavor: Flavor, state: Int) = pm.setComponentEnabledSetting(flavor.component(context), state, PackageManager.DONT_KILL_APP)
        set(Flavor.PLUM, PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
        assertNull(Flavors.current(context))
        Flavors.repair(context)
        check(Flavor.PLUM)

        Flavors.apply(context, Flavor.BAO)
        set(Flavor.WAGUI, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        assertEquals(2, entries().size)
        Flavors.repair(context)
        check(Flavor.BAO)

        Flavors.repair(context)
        check(Flavor.BAO)
    }

    /** 長按圖示的捷徑要跟著掛到新的入口，而且打開的是真正的畫面（不是會被停用的入口）。 */
    @Test
    fun shortcutsMoveToTheNewEntry() {
        val manager = context.getSystemService(ShortcutManager::class.java)
        for (flavor in listOf(Flavor.PLUM, Flavor.WAGUI, Flavor.PLUM)) {
            Flavors.apply(context, flavor)
            AppShortcuts.publish(context)
            val list = manager.dynamicShortcuts
            assertEquals(4, list.size)
            list.forEach {
                assertEquals(flavor.component(context), it.activity)
                assertEquals(HomeActivity::class.java.name, it.intent?.component?.className)
            }
        }
    }

    /** 打開 App（含從換過的入口打開）不會動到使用者選的口味。 */
    @Test
    fun openingTheAppKeepsTheChoice() {
        Flavors.apply(context, Flavor.CAKE)
        repeat(2) { Robolectric.buildActivity(HomeActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().pause().stop().destroy() }
        check(Flavor.CAKE)
    }

    /** 桌面入口只轉一手：主畫面要直接用 HomeActivity 打開，換口味時才不會被系統關掉。 */
    @Test
    fun entryHandsOverToHomeActivity() {
        fun open(intent: Intent): Intent? {
            val activity = Robolectric.buildActivity(LauncherActivity::class.java, intent).create().get()
            assertTrue(activity.isFinishing)
            return shadowOf(activity).nextStartedActivity
        }
        val fromLauncher = open(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))!!
        assertEquals(HomeActivity::class.java.name, fromLauncher.component?.className)
        assertTrue("要在自己的一格工作裡", fromLauncher.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(context.packageName)
        val home = pm.queryIntentActivities(share, PackageManager.ResolveInfoFlags.of(0)).single().activityInfo
        assertNotEquals(entries().single().taskAffinity, home.taskAffinity)

        // 1.x 釘在桌面的捷徑：開哪個分頁要跟著轉過去
        val pinned = open(Intent(Intent.ACTION_VIEW).putExtra(HomeActivity.EXTRA_TAB, "camera"))!!
        assertEquals(HomeActivity::class.java.name, pinned.component?.className)
        assertEquals("camera", pinned.getStringExtra(HomeActivity.EXTRA_TAB))
    }

    /** 剛打開就重新開機不算閃退；同一次開機裡沒撐過啟動的才要看是不是閃退。 */
    @Test
    fun rebootRightAfterOpeningIsNotACrash() {
        val now = 1_000_000_000L
        assertTrue(StartupGuard.startedBeforeBoot("${now - 90_000}", now, sinceBoot = 60_000))
        assertFalse(StartupGuard.startedBeforeBoot("${now - 30_000}", now, sinceBoot = 60_000))
        assertFalse(StartupGuard.startedBeforeBoot("", now, sinceBoot = 60_000))
        assertFalse(StartupGuard.startedBeforeBoot(null, now, sinceBoot = 60_000))
    }

    /** 分享文字、選取文字的「翻譯」仍然只有一個，直接到真正的畫面。 */
    @Test
    fun sharingStillWorksAfterSwitching() {
        Flavors.apply(context, Flavor.SALMON)
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_PROCESS_TEXT)) {
            val found = pm.queryIntentActivities(Intent(action).setType("text/plain").setPackage(context.packageName), PackageManager.ResolveInfoFlags.of(0))
            assertEquals(HomeActivity::class.java.name, found.single().activityInfo.name)
        }
    }
}
