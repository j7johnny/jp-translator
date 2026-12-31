package tw.jptranslator

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Settings
import tw.jptranslator.core.ThemeMode
import tw.jptranslator.core.UiSkin
import tw.jptranslator.ui.nav.Tab
import tw.jptranslator.ui.settings.appearanceLine
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.SkinGlyphs
import tw.jptranslator.ui.theme.skin.SkinKit
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/** 換個包裝：配色看得清楚、標題字體的字表和字型檔一致、沒有深色版的包裝不會變深色。 */
class SkinTest {
    private val kits = UiSkin.entries.filter { it != UiSkin.PLAIN }
        .flatMap { s -> listOf(false, true).filter { !it || s.hasDark }.map { SkinKit.of(s, it)!! } }

    private fun contrast(a: Color, b: Color): Float {
        val x = a.compositeOver(b).luminance()
        val y = b.luminance()
        return (max(x, y) + .05f) / (min(x, y) + .05f)
    }

    private fun SkinKit.assertReadable(what: String, text: Color, back: Color) {
        val c = contrast(text, back)
        assertTrue("${skin.label}（${if (dark) "深" else "淺"}）$what 對比只有 $c", c >= 4.5f)
    }

    @Test
    fun plainHasNoKitAndLightOnlySkinsStayLight() {
        assertNull(SkinKit.of(UiSkin.PLAIN, dark = false))
        assertNull(SkinKit.of(UiSkin.PLAIN, dark = true))
        for (s in UiSkin.entries.filter { it != UiSkin.PLAIN }) assertEquals(s.hasDark, SkinKit.of(s, dark = true)!!.dark)
        assertEquals(UiSkin.PLAIN, Settings().skin)
    }

    @Test
    fun textIsReadableOnEveryPart() {
        for (kit in kits) for (part in Part.entries) {
            val look = kit.look(part)
            // 底色是用花樣畫的（大按鈕的牌子、一筆墨），另外在下面檢查
            if (look.fill == Color.Transparent) continue
            kit.assertReadable("$part 的字", look.content, look.fill)
            // 進行中的次要色是圓點，不是字
            if (part != Part.STATUS) kit.assertReadable("$part 的次要的字", look.dim, look.fill)
        }
    }

    @Test
    fun textIsReadableOnEveryRole() {
        for (kit in kits) with(kit.scheme) {
            kit.assertReadable("內文", onSurface, surface)
            for ((name, back) in listOf("surface" to surface, "low" to surfaceContainerLow, "container" to surfaceContainer, "high" to surfaceContainerHigh, "highest" to surfaceContainerHighest)) {
                kit.assertReadable("$name 上的次要的字", onSurfaceVariant, back)
                kit.assertReadable("$name 上的字", onSurface, back)
            }
            kit.assertReadable("primary", onPrimary, primary)
            kit.assertReadable("primaryContainer", onPrimaryContainer, primaryContainer)
            kit.assertReadable("secondaryContainer", onSecondaryContainer, secondaryContainer)
            kit.assertReadable("tertiaryContainer", onTertiaryContainer, tertiaryContainer)
            kit.assertReadable("errorContainer", onErrorContainer, errorContainer)
            kit.assertReadable("連結", kit.link, surface)
            kit.assertReadable("卡片上的連結", kit.link, surfaceContainerLow)
        }
    }

    /** 每一頁最常看到的標題都要有自己的字體；湊不齊的整句用系統字體。 */
    @Test
    fun titlesUseTheSkinFont() {
        val titles = Tab.entries.map { it.label } +
            listOf("換個包裝", "換個口味", "設定", "外觀", "關於", "下載內容", "翻譯方式", "聲音來源", "最近的字幕", "工具", "管理", "開始字幕", "開始螢幕翻譯", "啟動中…", "停止", "飯糰", "溫度比較", "效能", "回報到 GitHub")
        for (kit in kits) for (t in titles) assertTrue("${kit.skin.label} 的字體缺「$t」的字", kit.covers(t))
        for (kit in kits) assertFalse(kit.covers("這句有罕見字𠮷"))
    }

    /** 讀字型檔的 cmap（格式 4），列出有哪些字。 */
    private fun charsIn(file: File): Set<Char> {
        val b = ByteBuffer.wrap(file.readBytes())
        fun u16(at: Int) = b.getShort(at).toInt() and 0xFFFF
        val cmap = (0 until u16(4)).map { 12 + it * 16 }.first { b.getInt(it) == 0x636D6170 }.let { b.getInt(it + 8) }
        val table = (0 until u16(cmap + 2)).map { cmap + b.getInt(cmap + 4 + it * 8 + 4) }.first { u16(it) == 4 }
        val segments = u16(table + 6) / 2
        return buildSet {
            for (i in 0 until segments) {
                val end = u16(table + 14 + i * 2)
                val start = u16(table + 16 + (segments + i) * 2)
                val delta = u16(table + 16 + (segments * 2 + i) * 2)
                val offsetAt = table + 16 + (segments * 3 + i) * 2
                val offset = u16(offsetAt)
                for (c in start..end) {
                    if (c == 0xFFFF) continue
                    val glyph = if (offset == 0) (c + delta) and 0xFFFF else u16(offsetAt + offset + (c - start) * 2)
                    if (glyph != 0) add(c.toChar())
                }
            }
        }
    }

    /** SkinGlyphs.kt 和 res/font 裡的字型檔要是同一次產生的（scripts/build-skin-fonts.py）。 */
    @Test
    fun glyphTableMatchesTheFontFiles() {
        val tables = mapOf(
            "skin_manga" to SkinGlyphs.MANGA, "skin_aizome" to SkinGlyphs.AIZOME, "skin_sumi" to SkinGlyphs.SUMI, "skin_tile" to SkinGlyphs.TILE,
        )
        for ((name, glyphs) in tables) {
            val inFont = charsIn(File("src/main/res/font/$name.ttf"))
            val lost = glyphs.filterNot { it in inFont }
            assertTrue("$name.ttf 沒有這些字：${lost.joinToString("")}", lost.isEmpty())
            assertTrue("$name.ttf 缺英數字", (' '..'~').all { it in inFont })
        }
    }

    @Test
    fun appearanceLineFollowsTheSkin() {
        val s = Settings(themeMode = ThemeMode.DARK, dynamicColor = true)
        assertEquals("深色・跟隨系統色彩", appearanceLine(s))
        // 包裝有自己的配色，不跟隨系統；只有淺色的寫淺色
        assertEquals("深色", appearanceLine(s.copy(skin = UiSkin.SUMI)))
        assertEquals("淺色", appearanceLine(s.copy(skin = UiSkin.TILE)))
    }
}
