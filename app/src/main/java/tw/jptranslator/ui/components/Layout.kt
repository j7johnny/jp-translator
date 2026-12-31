package tw.jptranslator.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import tw.jptranslator.ui.theme.skin.look
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.LookBox
import tw.jptranslator.ui.theme.skin.LocalSkin
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.ui.nav.LocalAppNav

/*
 * 頁面骨架。規則見 docs/2.0-介面設計.md：
 * - 五個功能頁用 [FeaturePage]：標題列（右上角固定有「設定」）＋情境列＋內容＋貼底的主要按鈕。
 * - 推進去的頁面（設定、模型…）用 [SubPage]：有返回鍵、內容可捲動。
 */

/** 頁面左右的邊距。 */
val PagePadding = 16.dp

/** 標題列。[onBack] 有給就顯示返回鍵；[overContext]：下面緊接著情境列（有些包裝的標題列會延伸過去）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    overContext: Boolean = false,
    actions: @Composable RowScope.() -> Unit = NoActions,
) {
    LocalSkin.current?.let { kit ->
        SkinTopBar(kit, title, modifier, onBack, overContext, actions)
        return
    }
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = modifier,
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = containerColor, scrolledContainerColor = containerColor),
    )
}

/**
 * 功能頁的骨架（放在底部導覽列上面）。
 *
 * [actions]：標題列上這一頁自己的動作（設定在「更多」裡，功能頁上沒有齒輪）。
 * [context]：標題列下面的情境列，通常是 [ContextBar]。
 * [bottomBar]：貼在底部的主要按鈕，通常是 [PrimaryActionBar]。
 * 內容拿到的 [PaddingValues] 要自己套用（要捲動的內容套在 contentPadding）。
 */
@Composable
fun FeaturePage(
    title: String,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = NoActions,
    context: (@Composable () -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            Column {
                AppTopBar(title, actions = actions, overContext = context != null)
                context?.invoke()
            }
        },
        bottomBar = bottomBar,
        // 下面是底部導覽列（外層已經處理），這裡只留上面和左右
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        content = content,
    )
}

/**
 * 推進去的頁面：返回鍵＋標題，內容是一欄、可以捲動，項目之間隔 16dp。
 * 內容左右沒有邊距（[SettingsGroup] 自己有）；一般的文字、按鈕請自己加 `Modifier.padding(horizontal = PagePadding)`。
 */
@Composable
fun SubPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = NoActions,
    bottomBar: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = { AppTopBar(title, onBack = onBack, actions = actions) },
        bottomBar = bottomBar,
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

/**
 * 情境列：這一頁「翻什麼語言、用什麼引擎」。左邊放 [LanguagePair]（或這一頁自己的選項），右邊放引擎晶片。
 */
@Composable
fun ContextBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val look = LocalSkin.current?.look(Part.CONTEXT)
    Row(
        modifier
            .fillMaxWidth()
            .then(if (look == null) Modifier.padding(bottom = 8.dp) else Modifier.look(look).padding(look.pad))
            .padding(horizontal = PagePadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * 情境列右邊的那一項（通常是引擎晶片）：拿走左邊剩下的寬度、靠右對齊，放不下時由裡面的元件自己截字。
 * 不要用「Spacer(weight) + 晶片(weight)」：兩個會平分剩下的寬度，晶片只剩一半、名稱被擠掉。
 */
@Composable
fun RowScope.ContextEnd(content: @Composable () -> Unit) {
    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { content() }
}

/** 頁面底部操作區的底。[big]：裡面是貼底的大按鈕（包裝會把它們畫得大一點）。 */
@Composable
internal fun BottomBarSurface(modifier: Modifier = Modifier, big: Boolean = false, content: @Composable () -> Unit) {
    val kit = LocalSkin.current
    if (kit == null) {
        Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, content = content)
    } else {
        LookBox(kit.look(Part.BAR), modifier.fillMaxWidth()) { CompositionLocalProvider(LocalActionBar provides big, content = content) }
    }
}

/**
 * 貼在頁面底部的主要按鈕區。裡面放一顆 `Button`（最重要的動作，`Modifier.weight(1f)`）加上最多兩個次要的。
 * [aboveNavBar]：下面沒有底部導覽列（推進去的頁面）時設成 true，會避開系統的導覽列。
 */
@Composable
fun PrimaryActionBar(
    modifier: Modifier = Modifier,
    aboveNavBar: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    BottomBarSurface(modifier, big = true) {
        Row(
            Modifier
                .then(if (aboveNavBar) Modifier.windowInsetsPadding(WindowInsets.navigationBars) else Modifier)
                .padding(horizontal = PagePadding, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** 狀態列的高度（相機那種滿版的頁面自己要避開時用）。 */
val statusBarInsets: WindowInsets
    @Composable get() = WindowInsets.statusBars

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
