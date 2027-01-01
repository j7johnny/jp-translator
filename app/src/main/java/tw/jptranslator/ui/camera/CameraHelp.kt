package tw.jptranslator.ui.camera

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.ui.components.HelpGuide
import tw.jptranslator.ui.components.HelpTopic

/** 最短的用法：照著做就能用。 */
private val STEPS = listOf(
    "把鏡頭對著字，譯文會直接疊在原來的位置。",
    "想停下來慢慢看，按中間的快門定格；相簿裡的照片按左邊的「相簿」。",
    "點一塊譯文可以放大，下面看得到原文，也可以複製（原文和譯文一起）、朗讀。",
)

private val NOTES = listOf(
    "字太小、模糊時容易認錯：靠近一點，或點一下畫面對焦。",
    "即時翻譯跟不上、手機變熱：按右上角的「即時翻譯」圖示改成「按住才翻」，按住快門時才翻。",
    "「雲端精翻」是灰的：要先定格，也要先設定自己的 API 金鑰。",
)

private val TOPICS = listOf(
    HelpTopic(
        "右上角的按鈕",
        listOf(
            "手電筒：太暗時補光，看照片時不會出現。",
            "即時翻譯／按住才翻：反白是即時翻譯，鏡頭對著字就會翻；點一下改成按住快門才翻，比較省電。",
        ),
    ),
    HelpTopic(
        "定格之後",
        listOf(
            "「存成圖片」把照片和疊好的譯文一起存進相簿。",
            "中間的返回鍵回到即時畫面。",
            "「雲端精翻」把整張照片送到你設定的雲端 AI 重新翻一次，通常比較準，但要網路，費用由那家服務向你收。",
        ),
    ),
    HelpTopic(
        "逐句清單和放大",
        listOf(
            "有譯文時，快門上方會出現「譯文 N 句」：點一下或往上拉，可以一句一句看、複製（原文和譯文一起），沒翻成功的可以重試。",
            "放大一句之後，可以轉 180° 給對面的人看。",
        ),
    ),
    HelpTopic(
        "隱私和發熱",
        listOf(
            "文字在手機上辨識，照片不會送出去；只有按「雲端精翻」才會送出那一張。設定使用雲端翻譯時，辨識出來的文字會送到雲端。",
            "手機有點熱時即時翻譯會放慢，很熱時先暫停，降溫後自動繼續；這時按快門定格照樣可以翻。",
        ),
    ),
)

/** 相機頁的使用說明：和其他頁一樣，先三個步驟和常遇到的事，詳細的收著。 */
@Composable
internal fun CameraHelpContent(expanded: Set<Int> = emptySet()) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        HelpGuide("使用說明", STEPS, NOTES, TOPICS, expanded = expanded)
    }
}
