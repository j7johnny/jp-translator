package tw.jptranslator.ui.camera

import tw.jptranslator.engine.ocr.OcrTiming
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.engine.translate.TranslationMemory
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.LiveTextTracker
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.ui.components.StatusKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// 相機頁不碰 Android 的判斷和計算：要畫哪些譯文、狀態晶片寫什麼、除錯資訊的幾行字、存檔的檔名、
// 「這一次使用」什麼時候開始和結束。都可以直接用單元測試驗（CameraPageTest）。

/**
 * 畫面上的一塊譯文，座標是影像像素（即時是預覽畫面，定格是那張照片）。
 * [original] 是原文（點開放大時顯示，也用它找那一句的除錯資訊）；[ink] 是原文的樣子（底色、字色、大小、直排、霧）。
 * [number]：雲端精翻的編號，和清單上的對得起來。
 */
internal data class OverlayBlock(val box: Box, val text: String, val original: String, val ink: TextInk? = null, val number: Int? = null) {
    /** 畫出來的字：雲端精翻的橫排譯文前面帶編號（直排一格一個字，編號會斷成兩格，不加）。 */
    val label: String get() = if (number != null && ink?.vertical != true) "$number. $text" else text
}

/** 有譯文、而且和原文不一樣才要蓋上去（原文本來就是中文、或只有數字時，蓋一塊一樣的字沒有意義）。 */
internal fun overlayBlock(box: Box, original: String, translation: String?, ink: TextInk?): OverlayBlock? =
    if (translation == null || translation.isBlank() || translation.trim() == original.trim()) null else OverlayBlock(box, translation, original, ink)

/** 即時畫面上要畫的譯文：追蹤中的每一塊字，有譯文的才畫（[inks] 和 [items] 一一對應）。 */
internal fun liveOverlayBlocks(items: List<LiveTextTracker.Item>, inks: List<TextInk?>, translations: Map<String, String>): List<OverlayBlock> =
    items.mapIndexedNotNull { i, item ->
        // 這塊字被辨識成好幾種寫法時，用有譯文的那一種
        val key = item.texts.firstOrNull { it in translations } ?: return@mapIndexedNotNull null
        overlayBlock(item.box, key, translations[key], inks.getOrNull(i))
    }

/** 雲端精翻回傳的框（以送出去的那張縮圖為準）換算到原本的照片上。 */
internal fun cloudBox(x1: Int, y1: Int, x2: Int, y2: Int, sx: Float, sy: Float): Box =
    Box((x1 * sx).toInt(), (y1 * sy).toInt(), (x2 * sx).toInt(), (y2 * sy).toInt())

/**
 * 即時：每一塊字原本的樣子，和 [items] 一一對應。
 * 這一格辨識有看到的，[sample] 從這一格畫面重新取（顏色跟著光線變）；沒看到的（晃了一下，追蹤多留一輪、框跟著畫面移了）
 * [sample] 回傳 null，就沿用上一格取到的，霧跟著框一起搬——不然譯文會閃一下變成沒有底的樣子。
 * [previous] 是上一格的結果。
 */
internal fun carryInks(
    items: List<LiveTextTracker.Item>,
    previous: List<Pair<LiveTextTracker.Item, TextInk?>>,
    sample: (LiveTextTracker.Item) -> TextInk?,
): List<TextInk?> = items.map { item ->
    sample(item) ?: run {
        // 同一塊字：辨識成的寫法有交集、框一樣大（沒看到的那一輪只會平移）；有好幾塊符合就拿最近的
        val old = previous
            .filter { (p, ink) -> ink != null && p.box.width == item.box.width && p.box.height == item.box.height && p.texts.any { it in item.texts } }
            .minByOrNull { (p, _) -> kotlin.math.abs(p.box.left - item.box.left) + kotlin.math.abs(p.box.top - item.box.top) }
            ?: return@run null
        val ink = old.second ?: return@run null
        ink.copy(fog = ink.fog?.moved(item.box.left - old.first.box.left, item.box.top - old.first.box.top))
    }
}

/** 狀態晶片要寫什麼需要的數字（從畫面狀態算出來，判斷本身不碰 Android）。 */
internal data class CameraProgress(
    /** 定格（拍下來或從相簿選的），包含按住翻譯時暫停的那一格。 */
    val frozen: Boolean = false,
    val holding: Boolean = false,
    val analyzing: Boolean = false,
    val cloudBusy: Boolean = false,
    val cloudFound: Int = 0,
    /** 要翻的有幾塊、翻好幾塊。即時時只算已經確認（連續看到兩次）的字。 */
    val total: Int = 0,
    val done: Int = 0,
    /** 即時畫面上有沒有看到字（包含還沒確認的）。 */
    val seen: Boolean = false,
)

/**
 * 右上角那顆狀態晶片（S3）：即時／定格／辨識中／翻譯中。只表達狀態，字要短（旁邊還有語言晶片）。
 * [holdMode]：相機設成「按住才翻」，平常不會自己辨識。
 */
internal fun cameraStatus(p: CameraProgress, holdMode: Boolean): Pair<StatusKind, String> = when {
    p.cloudBusy -> StatusKind.BUSY to if (p.cloudFound > 0) "雲端精翻中 ${p.cloudFound} 句" else "雲端精翻中"
    p.analyzing -> StatusKind.BUSY to "辨識中"
    p.frozen -> when {
        p.done < p.total -> StatusKind.BUSY to "翻譯中 ${p.done}/${p.total}"
        p.holding -> StatusKind.DONE to "放開繼續"
        else -> StatusKind.IDLE to "定格"
    }
    holdMode -> StatusKind.IDLE to "按住快門翻譯"
    // 只看到一次、還沒確認的字：晃動時認錯的字下一格就不見了，所以還不算進要翻的
    p.seen && p.total == 0 -> StatusKind.BUSY to "辨識中"
    p.done < p.total -> StatusKind.BUSY to "翻譯中 ${p.done}/${p.total}"
    else -> StatusKind.LIVE to "即時"
}

/**
 * 專業模式的除錯資訊（S14）：這一格畫面的每一步是誰做的、在哪裡算、花多久。
 * [translator] 是最近一句的「翻譯模型・運算位置」；[overlayMs] 是把譯文排好、畫上去花的時間，[overlayCount] 是畫了幾塊。
 */
internal data class CameraDebug(
    val ocr: OcrTiming? = null,
    val round: BlockTranslator.Round? = null,
    val translator: String? = null,
    val overlayMs: Float? = null,
    val overlayCount: Int = 0,
    val counts: TranslationMemory.Counts = TranslationMemory.Counts(),
)

/**
 * 語言晶片下面那一塊小字。一行只放一件事、寫短一點：這一塊只有畫面的四分之三寬，一行放不下會被截掉。
 * 還沒有數據的那一步不寫；最後一行（新翻／這一次／跨次各幾句）永遠有。
 */
internal fun CameraDebug.lines(): List<String> = buildList {
    ocr?.let { t ->
        add("辨識 ${t.engine}")
        val parts = if (t.detMs > 0 || t.recMs > 0) "＝找字 ${seconds(t.detMs)}＋讀字 ${seconds(t.recMs)}" else ""
        add("　${seconds(t.totalMs)}$parts・${t.lines} 行")
    }
    if (translator != null) add("翻譯 $translator")
    round?.let { add("　第一句 ${seconds(it.firstMs)}・整頁 ${seconds(it.totalMs)}・${it.count} 句") }
    overlayMs?.let { add("疊圖 ${String.format(Locale.US, "%.1f", it)}ms・$overlayCount 塊") }
    add(counts.label())
}

/** 寫進紀錄檔的一行：一輪翻譯完的時間和句數（沒有任何原文、譯文）。 */
internal fun CameraDebug.logLine(): String = buildString {
    round?.let { append("翻譯 ${it.count} 句・第一句 ${seconds(it.firstMs)}・整頁 ${seconds(it.totalMs)}") }
    translator?.let { append("・").append(it) }
    ocr?.let { append("｜辨識 ${seconds(it.totalMs)}・${it.lines} 行・${it.engine}") }
    overlayMs?.let { append("｜疊圖 ${String.format(Locale.US, "%.1f", it)}ms") }
    append("｜").append(counts.label())
}.trimStart('｜', '・')

/** 複製用的一句：上面原文、下面譯文。沒有原文、或兩個一樣（不用翻的字）時只留一行。 */
internal fun bilingual(original: String, translation: String): String {
    val from = original.trim()
    val to = translation.trim()
    return if (from.isEmpty() || from == to) to else "$from\n$to"
}

private fun seconds(ms: Long): String = TranslationInfo.seconds(ms)

/**
 * 存成圖片的檔名：「翻譯飯糰_20261228_153045.jpg」。[prefix] 通常是 App 的名稱；裡面不能當檔名的字元拿掉。
 * 同一秒存兩次檔名會一樣，相簿會自己在後面加編號，不會蓋掉前一張。
 */
internal fun savedPhotoName(prefix: String, at: Long, zone: TimeZone = TimeZone.getDefault()): String {
    val safe = prefix.filterNot { it in "\\/:*?\"<>|\n\r\t" || it.isISOControl() }.trim().ifEmpty { "photo" }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply { timeZone = zone }.format(Date(at))
    return "${safe}_$stamp.jpg"
}

/**
 * 相機的「這一次使用」什麼時候開始、什麼時候結束（設計規格 S13：「記住翻過的句子」設成只在這一次使用時，結束就清空）。
 *
 * - 開始：相機分頁在畫面上，而且 App 在前景。
 * - 結束：切到別的分頁（[tabHidden]），或 App 退到背景（[appStopped]）。
 * - **不算結束**：從相簿選照片、系統的權限視窗。這兩個都會蓋住 App（選照片時 App 甚至會收到「退到背景」），
 *   所以開之前先說一聲（[awayBegin]），回來時說一聲（[awayEnd]），中間那一次「退到背景」不算。
 *
 * 分不出來的情況：在選照片的畫面直接按 Home 走掉——對 App 來說和「還在選」一模一樣。
 * 所以離開超過 [awayLimitMs] 才回來的話，回來時當作已經結束、重新開始一次。
 *
 * 純邏輯：畫面把事件丟進來，要開始、結束時呼叫 [onEnter]、[onLeave]。
 */
internal class CameraSession(
    private val onEnter: () -> Unit,
    private val onLeave: () -> Unit,
    private val awayLimitMs: Long = AWAY_LIMIT_MS,
) {
    private var onTab = false
    private var foreground = false

    /** 正在系統的照片選擇器或權限視窗裡。 */
    private var away = false

    /** 在 [away] 期間 App 被蓋住的時間；0 = 沒有被蓋住。 */
    private var hiddenAt = 0L

    /** 選照片的結果比「回到前景」早送到：等回到前景再把 [away] 收掉。 */
    private var returned = false

    var active = false
        private set

    /** 相機分頁出現在畫面上。 */
    fun tabShown() {
        onTab = true
        sync()
    }

    /** 相機分頁不在畫面上了（切到別的分頁、推進別的頁面）：一定算離開。 */
    fun tabHidden() {
        onTab = false
        away = false
        returned = false
        hiddenAt = 0L
        sync()
    }

    /** App 回到前景（Activity 的 onStart）。 */
    fun appStarted(now: Long) {
        // 去選照片（或權限視窗）太久才回來：分不出中間是不是離開過，當作離開過
        if (away && hiddenAt != 0L && now - hiddenAt > awayLimitMs) end()
        if (returned) away = false
        returned = false
        hiddenAt = 0L
        foreground = true
        sync()
    }

    /** App 不在前景了（Activity 的 onStop）。 */
    fun appStopped(now: Long) {
        foreground = false
        if (away) {
            // 是我們自己開的選照片、權限視窗蓋住的：不算離開，只記下時間
            if (hiddenAt == 0L) hiddenAt = now
            return
        }
        sync()
    }

    /** 要開系統的照片選擇器、權限視窗了：接下來被蓋住不算離開。 */
    fun awayBegin() {
        away = true
        returned = false
        hiddenAt = 0L
    }

    /** 從照片選擇器、權限視窗回來了（不管有沒有選、有沒有允許）。 */
    fun awayEnd() {
        if (!foreground) {
            // 結果和「回到前景」哪個先到不一定：還沒回到前景就先不動，不然會在回來的那一瞬間被當成離開
            returned = true
            return
        }
        away = false
        hiddenAt = 0L
        sync()
    }

    private fun sync() {
        val want = onTab && (foreground || away)
        if (want && !active) {
            // 還在背景時不開始（例如畫面在背景被重建）：等回到前景
            if (!foreground) return
            active = true
            onEnter()
        } else if (!want && active) {
            end()
        }
    }

    private fun end() {
        if (!active) return
        active = false
        onLeave()
    }

    companion object {
        /** 去選照片最多離開多久還算同一次使用。 */
        const val AWAY_LIMIT_MS = 5 * 60_000L
    }
}
