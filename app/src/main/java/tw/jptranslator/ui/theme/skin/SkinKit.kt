package tw.jptranslator.ui.theme.skin

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.UiSkin
import tw.jptranslator.ui.theme.DarkExtended
import tw.jptranslator.ui.theme.ExtendedColors
import tw.jptranslator.ui.theme.LightExtended

/** 換包裝時會換樣子的零件。 */
internal enum class Part {
    /** 卡片：我、對方、還沒定稿的。 */
    MINE, THEIRS, DRAFT,

    /** 按鈕：主要、次要、外框、停止；[ACTION]、[ACTION_STOP] 是貼在頁面底部的大按鈕，[SEND] 是送出。 */
    PRIMARY, TONAL, OUTLINED, STOP, ACTION, ACTION_STOP, SEND,

    /** 麥克風：我、對方。 */
    MIC_MINE, MIC_THEIRS,

    /** 一組設定的底、提醒橫幅、一般的卡片。 */
    GROUP, BANNER, CARD,

    /** 情境列：可以點開的、只是顯示的。 */
    CHIP, TAG,

    /** 單選的大卡片、翻譯方式的四格。 */
    CHOICE_ON, CHOICE_OFF, MODE_ON, MODE_OFF,

    /** 輸入框、底部操作區的底、情境列的底。 */
    FIELD, BAR, CONTEXT,

    /** 字幕：最新一句、前面的、還沒說完的；「聆聽中」。 */
    LATEST, RECENT, PARTIAL, STATUS,
}

/**
 * 一種包裝：配色、形狀、標題字體，和每個零件的樣子。
 * 原味沒有這個物件（LocalSkin 是 null），元件照原本的 Material 3 畫。
 */
internal abstract class SkinKit(val skin: UiSkin, val dark: Boolean) {
    abstract val scheme: ColorScheme
    val extended: ExtendedColors = if (dark) DarkExtended else LightExtended
    abstract val shapes: Shapes

    /** 標題用的字體和它有哪些字；字不齊的標題整句用系統字體，不會一句裡混兩種字。 */
    abstract val font: FontFamily
    protected abstract val glyphs: Set<Char>

    /** 標題列上的字多大（sp），大字體放大時不再跟著變大，不然標題列放不下。 */
    abstract val titleSize: Float

    /** 區段小標、底部大按鈕的字多大（sp）。 */
    abstract val sectionSize: Float
    abstract val actionSize: Float

    /** 文字按鈕、連結的顏色。 */
    abstract val link: Color

    /** 標題列、導覽列是深色底：系統狀態列、手勢列的圖示要用白的。 */
    open val darkHeader: Boolean = dark
    open val darkNav: Boolean = dark

    private val looks = arrayOfNulls<Look>(Part.entries.size)

    fun look(part: Part): Look = looks[part.ordinal] ?: make(part).also { looks[part.ordinal] = it }

    protected abstract fun make(part: Part): Look

    fun covers(text: String): Boolean = text.all { it.code < 0x7F || it in glyphs }

    companion object {
        private val kits = HashMap<Pair<UiSkin, Boolean>, SkinKit>()

        /** [skin] 的包裝；原味是 null。沒有深色的包裝，[dark] 不影響。 */
        fun of(skin: UiSkin, dark: Boolean): SkinKit? {
            val d = dark && skin.hasDark
            if (skin == UiSkin.PLAIN) return null
            return synchronized(kits) {
                kits.getOrPut(skin to d) {
                    when (skin) {
                        UiSkin.MANGA -> MangaKit(d)
                        UiSkin.AIZOME -> AizomeKit()
                        UiSkin.SUMI -> SumiKit(d)
                        else -> TileKit()
                    }
                }
            }
        }
    }
}

/** 目前的包裝；null 是原味。 */
internal val LocalSkin = staticCompositionLocalOf<SkinKit?> { null }

internal fun fontOf(id: Int) = FontFamily(Font(id))

internal fun pad(h: Float = 0f, v: Float = 0f) = PaddingValues(h.dp, v.dp)

internal fun shapesOf(small: CornerBasedShape, large: CornerBasedShape) = Shapes(small, small, small, large, large)

/** 一組配色要給的顏色；其他角色都從這些推出來。 */
internal class Ink(
    val bg: Color,
    val on: Color,
    val dim: Color,
    /** 主色和主色上的字。 */
    val main: Color,
    val onMain: Color,
    /** 淡的主色（選取、我這一方）。 */
    val soft: Color,
    val onSoft: Color,
    /** 第二種重點色。 */
    val second: Color,
    val onSecond: Color,
    /** 重點小記號（β）。 */
    val mark: Color,
    val onMark: Color,
    /** 卡片、選單的底，和再深一點、再深兩點的底。 */
    val box: Color,
    val high: Color,
    val highest: Color,
    val line: Color,
)

internal fun schemeOf(c: Ink, dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c.main, onPrimary = c.onMain, primaryContainer = c.soft, onPrimaryContainer = c.onSoft, inversePrimary = c.soft,
        secondary = c.main, onSecondary = c.onMain, secondaryContainer = c.second, onSecondaryContainer = c.onSecond,
        tertiary = c.mark, onTertiary = c.onMark, tertiaryContainer = c.mark, onTertiaryContainer = c.onMark,
        background = c.bg, onBackground = c.on, surface = c.bg, onSurface = c.on, surfaceVariant = c.high, onSurfaceVariant = c.dim,
        surfaceTint = c.main, inverseSurface = c.on, inverseOnSurface = c.bg,
        outline = c.dim, outlineVariant = c.line,
        surfaceBright = c.box, surfaceDim = c.high, surfaceContainerLowest = c.box, surfaceContainerLow = c.box,
        surfaceContainer = c.box, surfaceContainerHigh = c.high, surfaceContainerHighest = c.highest,
    )
}
