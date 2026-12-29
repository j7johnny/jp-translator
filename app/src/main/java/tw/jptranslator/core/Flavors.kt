package tw.jptranslator.core

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import tw.jptranslator.R

/**
 * 「換個口味」的七種口味：桌面圖示和桌面名稱。順序就是畫面上的順序，第一個是預設。
 * 每一種對應 AndroidManifest.xml 裡的一個 activity-alias；[component] 發佈後永遠不能改（見那邊的說明）。
 */
enum class Flavor(
    @param:StringRes val title: Int,
    @param:StringRes val note: Int,
    /** 桌面上顯示的名稱。 */
    @param:StringRes val launcherName: Int,
    @param:ColorRes val background: Int,
    @param:DrawableRes val foreground: Int,
    private val alias: String? = null,
) {
    /** 櫻粉梅子：入口沿用舊版的名稱，升級時桌面上原本的圖示才不會消失。 */
    PLUM(R.string.bento_name_plum, R.string.bento_note_plum, R.string.bento_label_plum, R.color.bento_plum_bg, R.drawable.bento_plum_fg),
    SALMON(R.string.bento_name_salmon, R.string.bento_note_salmon, R.string.bento_label_salmon, R.color.bento_salmon_bg, R.drawable.bento_salmon_fg, "Salmon"),
    CLASSIC(R.string.bento_name_classic, R.string.bento_note_classic, R.string.bento_label_classic, R.color.bento_classic_bg, R.drawable.bento_classic_fg, "Classic"),
    GRILL(R.string.bento_name_grill, R.string.bento_note_grill, R.string.bento_label_grill, R.color.bento_grill_bg, R.drawable.bento_grill_fg, "Grill"),
    CAKE(R.string.bento_name_cake, R.string.bento_note_cake, R.string.bento_label_cake, R.color.bento_cake_bg, R.drawable.bento_cake_fg, "Cake"),
    BAO(R.string.bento_name_bao, R.string.bento_note_bao, R.string.bento_label_bao, R.color.bento_bao_bg, R.drawable.bento_bao_fg, "Bao"),
    WAGUI(R.string.bento_name_wagui, R.string.bento_note_wagui, R.string.bento_label_wagui, R.color.bento_wagui_bg, R.drawable.bento_wagui_fg, "Wagui"),
    ;

    fun component(context: Context) =
        ComponentName(context.packageName, if (alias == null) "tw.jptranslator.ui.MainActivity" else "${context.packageName}.launcher.$alias")

    companion object {
        val DEFAULT = PLUM
    }
}

/**
 * 切換桌面入口。選了哪一種由系統（PackageManager）記住，App 更新、重新開機都留著，
 * 所以這裡不另外存一份設定：以系統的狀態為準，兩邊才不會對不起來。
 */
object Flavors {
    /** 現在開著的入口。正常只會有一個。 */
    private fun active(context: Context): List<Flavor> = Flavor.entries.filter {
        when (context.packageManager.getComponentEnabledSetting(it.component(context))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            // 沒切換過：照 manifest，只有預設的開著
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> it == Flavor.DEFAULT
            else -> false
        }
    }

    /** 現在的口味；入口不是剛好一個（不正常）時是 null。 */
    fun current(context: Context): Flavor? = active(context).singleOrNull()

    /**
     * 換成 [next]。七個入口一次交給系統改（API 33 的批次版），中間不會有「全部關掉」或「同時開兩個」的瞬間；
     * 不關掉 App，正在做的翻譯不受影響。失敗會丟例外，畫面要重新讀 [current]。
     */
    @Synchronized
    fun apply(context: Context, next: Flavor) {
        if (active(context) == listOf(next)) return
        context.packageManager.setComponentEnabledSettings(
            Flavor.entries.map {
                PackageManager.ComponentEnabledSetting(
                    it.component(context),
                    if (it == next) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            },
        )
        check(current(context) == next) { "換成 ${next.name} 之後，系統回報的入口是 ${active(context)}" }
    }

    /** 入口不是剛好一個時修回來（留第一個開著的，都沒有就用預設）。平常什麼都不做。 */
    fun repair(context: Context) {
        val on = active(context)
        if (on.size == 1) return
        AppLog.w("設定", "桌面入口有 ${on.size} 個，修回一個")
        apply(context, on.firstOrNull() ?: Flavor.DEFAULT)
    }
}
