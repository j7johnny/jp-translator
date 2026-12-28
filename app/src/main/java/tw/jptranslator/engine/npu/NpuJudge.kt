package tw.jptranslator.engine.npu

import tw.jptranslator.core.NpuCheckState
import tw.jptranslator.engine.selftest.SelfTestScore
import java.util.Locale

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 檢測裡所有「抓多少」的數字。這個 App 的 NPU 只在 ROG Phone 9（Snapdragon 8 Elite）上實際跑過，
 * 下面的值是照那支手機量到的時間抓的，**其他手機要實際跑過才知道合不合適**——所以全部有名字、放在同一個地方。
 * 單元測試會換成很小的值（不然測逾時要等好幾分鐘）。
 */
data class NpuLimits(
    /** 電量低於這個不開始：檢測會讓手機全速跑一兩分鐘，電量太低時系統會降速，量到的時間不準。 */
    val minBattery: Int = MIN_BATTERY,
    val loadMs: Long = LOAD_TIMEOUT_MS,
    val translateMs: Long = TRANSLATE_TIMEOUT_MS,
    val ocrMs: Long = OCR_TIMEOUT_MS,
    val pageMs: Long = PAGE_TIMEOUT_MS,
    val asrMs: Long = ASR_TIMEOUT_MS,
    val speechMs: Long = SPEECH_TIMEOUT_MS,
    val restoreMs: Long = RESTORE_TIMEOUT_MS,
    val ocrOk: Float = OCR_OK,
    val heardOk: Float = HEARD_OK,
    val heardDrop: Float = HEARD_DROP,
    val dragLimit: Double = DRAG_LIMIT,
    val dragSlackMs: Long = DRAG_SLACK_MS,
    val keepUp: Double = KEEP_UP,
    val speechRounds: Int = SPEECH_ROUNDS,
) {
    companion object {
        const val MIN_BATTERY = 20

        /**
         * 把翻譯模型放上 NPU 最久等多久。ROG Phone 9 上 1.8B 是 2～10 秒、4B（2.8 GB）約 20 秒；
         * NPU 的執行環境自己等 30 秒以上沒有回應就會放棄（NpuPlan.loadMs），這裡再多留排隊和第一次啟動驅動的時間。
         */
        const val LOAD_TIMEOUT_MS = 120_000L

        /**
         * 8 句最久等多久。正常 3～8 秒；手機很熱、或是 4B 的模型大約 20～30 秒。
         * NPU 卡住時執行環境自己會在 15 秒（第一個字）／8 秒（兩個字之間）放棄，所以正常不會等到這裡。
         */
        const val TRANSLATE_TIMEOUT_MS = 90_000L

        /** 辨識一張測試圖最久等多久。CPU 上約 1.3 秒；第一次要載入文字辨識模型，手機同時在忙時再慢幾倍。 */
        const val OCR_TIMEOUT_MS = 45_000L

        /** 整頁（測試圖上約 10 句）翻完最久等多久：同時還在辨識、還有假裝在忙的執行緒，4B 在 CPU 上實測過 24 秒。 */
        const val PAGE_TIMEOUT_MS = 120_000L

        /** 一段錄音最久等多久。10 秒的錄音正常 0.2～0.5 秒，最慢的模型約 5 秒；第一次要載入語音辨識模型。 */
        const val ASR_TIMEOUT_MS = 60_000L

        /** 「邊聽邊翻」整段最久等多久（6 句）。正常 2～5 秒。 */
        const val SPEECH_TIMEOUT_MS = 90_000L

        /** 檢測完把模型放回原位最久等多久（卸載卡住也不能讓檢測結束不了）。 */
        const val RESTORE_TIMEOUT_MS = 30_000L

        /** 測試圖是 App 自己畫的乾淨畫面，正常都在九成五以上；低於八成算「辨識出的字不對」。 */
        const val OCR_OK = 0.8f

        /** 錄音聽對的比例（只比不容易因為寫法不同而不一樣的幾段字，見 [NpuJudge.heardScore]）。 */
        const val HEARD_OK = 0.7f

        /** 一邊翻譯一邊聽，聽對的比例比單獨聽時掉超過這麼多，算是被翻譯拖累。 */
        const val HEARD_DROP = 0.15f

        /**
         * 「互相拖慢」：一起跑的時候，辨識或翻譯比各自單獨跑慢超過這個倍數。
         * 先前實測語音辨識和翻譯一起搶 NPU 時翻譯慢了四倍；各用各的硬體時應該接近 1 倍，抓 2 倍留一點誤差。
         */
        const val DRAG_LIMIT = 2.0

        /** 每一句容許的固定誤差：時間本來就很短（零點幾秒），差個幾十毫秒不能算拖慢。 */
        const val DRAG_SLACK_MS = 150L

        /**
         * 「跟不上」：邊聽邊翻處理完的時間超過聲音長度的這個比例。即時字幕在說話途中還要每 0.9 秒重新辨識一次來更新預覽，
         * 所以不能抓到 1（剛好即時）；正常大約是 0.1。
         */
        const val KEEP_UP = 0.5

        /** 內建的三段錄音輪幾次（次數多一點，辨識和翻譯重疊的機會才夠）。 */
        const val SPEECH_ROUNDS = 2
    }
}

/** 檢測的判定（純邏輯）。 */
object NpuJudge {

    /** NPU 至少要比 CPU 快一成才算「比較快」（測速的整頁比較也是抓一成）。 */
    const val FASTER_RATIO = 0.9

    /**
     * 譯文裡平假名佔字母超過這個比例（而且不只一個字）：沒翻、照抄了日文。
     * 中文裡不會有平假名；偶爾引用原文的一個「の」不算。
     */
    private const val HIRAGANA_MAX = 0.2

    /** 譯文裡假名（平假名加片假名）佔超過這個比例也算沒翻。片假名抓寬一點：譯文有時會保留片假名的店名、人名。 */
    private const val KANA_MAX = 0.5

    /** 譯文裡漢字至少要佔字母的這個比例，不然就不是中文（一堆英文、符號）。 */
    private const val HAN_MIN = 0.3

    /** 同一個字連續這麼多次算「一直重複」（漫畫的「啊啊啊啊啊」是正常的，所以抓寬一點）。 */
    private const val SAME_CHAR_RUN = 8

    /** 同一段字（2 個字以上）連續這麼多次算「一直重複」（「加油加油加油」三次是正常的）。 */
    private const val SAME_PHRASE_RUN = 4

    /**
     * [target] 不是正常的中文譯文時回傳原因（空白、亂碼、沒有翻、一直重複、停不下來），正常是 null。
     * 這裡不判斷翻得對不對，只抓「NPU 上算出來的東西壞掉了」的樣子。
     */
    fun translationProblem(source: String, target: String): String? {
        val t = target.trim()
        if (t.isEmpty()) return "譯文是空白的"
        val cps = t.codePoints().toArray()
        if (cps.any { it == 0xFFFD || (Character.isISOControl(it) && it != '\n'.code && it != '\r'.code && it != '\t'.code) || Character.getType(it) == Character.PRIVATE_USE.toInt() }) {
            return "譯文是亂碼"
        }
        val letters = cps.count { Character.isLetter(it) }
        val han = cps.count { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
        val hiragana = cps.count { Character.UnicodeScript.of(it) == Character.UnicodeScript.HIRAGANA }
        val katakana = cps.count { Character.UnicodeScript.of(it) == Character.UnicodeScript.KATAKANA }
        // 一定要有平假名才算沒翻：只留著片假名的店名、地名（「東京スカイツリー」）是翻得好不好的問題，不是 NPU 算壞了
        if (hiragana >= 2 && (hiragana > letters * HIRAGANA_MAX || hiragana + katakana > letters * KANA_MAX)) return "譯文還是日文，沒有翻"
        // 留著的片假名（店名、地名）和漢字算在一起：要抓的是整句變成英文、符號
        if (han == 0 || han + katakana < letters * HAN_MIN) return "譯文不是中文"
        repeated(t)?.let { return "譯文一直重複「$it」" }
        // 譯文通常和原文差不多長；長好幾倍就是停不下來（一直寫說明、一直接下去）
        if (t.length > source.trim().length * 4 + 40) return "譯文長得不合理，停不下來"
        return null
    }

    /**
     * [total] 句裡有 [bad] 句譯文不正常，算不算「NPU 上算出來的東西壞掉了」。
     * 一兩句沒翻好是模型本身偶爾會有的事（同一個模型在 CPU 上也會），不能因為這樣就說 NPU 不能用；
     * 要兩句以上、而且超過四分之一才算。
     */
    fun tooManyBad(bad: Int, total: Int): Boolean = bad >= 2 && bad * 4 > total

    /** NPU 和 CPU 做同一件事誰快。差不到一成算差不多。 */
    enum class Speed { FASTER, SAME, SLOWER }

    /** [npuMs]、[cpuMs]：同一件事各花多久；有一邊沒量到是 null。 */
    fun speed(npuMs: Long, cpuMs: Long): Speed? = when {
        npuMs <= 0 || cpuMs <= 0 -> null
        npuMs <= cpuMs * FASTER_RATIO -> Speed.FASTER
        cpuMs <= npuMs * FASTER_RATIO -> Speed.SLOWER
        else -> Speed.SAME
    }

    /** 「NPU 快 1.4 倍」「和 CPU 差不多」「NPU 比較慢（CPU 快 1.3 倍）」；沒量到是 null。 */
    fun speedWords(npuMs: Long, cpuMs: Long): String? = when (speed(npuMs, cpuMs)) {
        Speed.FASTER -> "NPU 快 ${times(cpuMs, npuMs)} 倍"
        Speed.SLOWER -> "NPU 比較慢（CPU 快 ${times(npuMs, cpuMs)} 倍）"
        Speed.SAME -> "和 CPU 差不多"
        null -> null
    }

    private fun times(slow: Long, fast: Long): String = String.format(Locale.US, "%.1f", slow.toDouble() / fast.coerceAtLeast(1))

    /**
     * 開了 NPU 之後每一種用法的效果，一種一行（檢測完主動告訴使用者，不用自己看長條）：
     * 「翻譯頁打字：NPU 快 1.1 倍」「相機、螢幕：和 CPU 差不多」「翻譯頁用說的、字幕、影片：這次沒有量（還沒下載語音辨識模型）」。
     */
    fun effects(items: List<NpuItemResult>): List<String> =
        listOf(NpuItem.TRANSLATE to "翻譯頁打字", NpuItem.VISION to NpuItem.VISION.features, NpuItem.SPEECH to "翻譯頁用說的、字幕、影片").mapNotNull { (item, name) ->
            val r = items.firstOrNull { it.item == item } ?: return@mapNotNull null
            when (r.status) {
                NpuItemStatus.PASSED -> "$name：${speedWords(r.npuMs, r.cpuMs) ?: "可以用，這次沒有量到速度"}"
                NpuItemStatus.SKIPPED -> "$name：這次沒有量（${r.note}）"
                NpuItemStatus.FAILED -> "$name：沒過，維持用 CPU"
                else -> null
            }
        }

    /** [text] 裡一直重複的那一段；沒有是 null。標點、符號、數字不算（「……」「！！！」「100000000」是正常的）。 */
    fun repeated(text: String): String? {
        val cps = text.codePoints().toArray()
        val n = cps.size
        for (unit in 1..12) {
            val need = if (unit == 1) SAME_CHAR_RUN else SAME_PHRASE_RUN
            var i = 0
            while (i + unit * need <= n) {
                var count = 1
                while (i + unit * (count + 1) <= n && (0 until unit).all { cps[i + it] == cps[i + unit * count + it] }) count++
                val piece = String(cps, i, unit)
                // 一段字自己就是同一個字重複的（「啊啊」），交給 unit = 1 判斷
                val real = piece.any { Character.isLetter(it) } && (unit == 1 || piece.toSet().size > 1)
                if (count >= need && real) return piece
                i++
            }
        }
        return null
    }

    /**
     * 語音辨識聽出的 [heard] 裡，[anchors]（這段錄音裡應該出現的幾段字）對了多少（0～1，照字數加權）。
     * 不比整句：數字、漢字和假名的寫法每個模型不一樣（「7時」「七時」「３か月」），比整句會冤枉它。
     */
    fun heardScore(heard: String, anchors: List<String>): Float {
        val total = anchors.sumOf { SelfTestScore.normalize(it).length }
        if (total == 0) return if (heard.isBlank()) 0f else 1f
        return anchors.sumOf { (SelfTestScore.accuracy(heard, it) * SelfTestScore.normalize(it).length).toDouble() }.toFloat() / total
    }

    /** 好幾段錄音合起來聽對的比例（照每一段要比的字數加權）。 */
    fun heardScore(heard: List<Pair<String, List<String>>>): Float {
        val total = heard.sumOf { (_, anchors) -> anchors.sumOf { SelfTestScore.normalize(it).length } }
        if (total == 0) return if (heard.all { it.first.isBlank() }) 0f else 1f
        return heard.sumOf { (text, anchors) ->
            (heardScore(text, anchors) * anchors.sumOf { SelfTestScore.normalize(it).length }).toDouble()
        }.toFloat() / total
    }

    /**
     * 一起跑的時候有沒有被拖慢：[busyMs] 是一起跑時花的時間、[aloneMs] 是單獨跑同樣那幾句花的時間（共 [count] 句）。
     * 回傳慢了幾倍（給報告看）和算不算拖慢。
     */
    fun dragged(busyMs: Long, aloneMs: Long, count: Int, limits: NpuLimits): Pair<Double, Boolean> {
        if (count <= 0 || aloneMs <= 0) return 1.0 to false
        return busyMs.toDouble() / aloneMs to (busyMs > aloneMs * limits.dragLimit + limits.dragSlackMs * count)
    }

    /**
     * 整體有沒有比較快：通過而且兩邊都量到的項目，NPU 的時間加起來比 CPU 少一成以上；
     * 或是至少有一種用法明顯比較快，而且加起來沒有比 CPU 慢。
     * 要看加起來的：打開之後每一種用法都會換到 NPU，只有一項快、其他慢很多就不值得。
     */
    fun faster(items: List<NpuItemResult>): Boolean {
        val both = items.filter { it.status == NpuItemStatus.PASSED && it.compared }
        if (both.isEmpty()) return false
        val npu = both.sumOf { it.npuMs }
        val cpu = both.sumOf { it.cpuMs }
        return npu <= cpu * FASTER_RATIO || (npu <= cpu && both.any { speed(it.npuMs, it.cpuMs) == Speed.FASTER })
    }

    /** 檢測的結論，以及看圖、聽聲音兩種用法各自能不能用 NPU。 */
    data class Verdict(val state: NpuCheckState, val visionOk: Boolean, val speechOk: Boolean)

    /**
     * 1～3 是門檻：1 沒過 → 不支援；2 沒過 → 檢測沒有通過；3 沒過（NPU 上翻出來的東西不正常）也算沒有通過，任何功能都不該用。
     * 4、5 是量速度（各自的用法開了 NPU 有沒有比較快），不是門檻：量得出來、或因為還沒下載模型而略過，那種用法都可以用 NPU；
     * 只有在 NPU 上真的跑不起來（卡住、放不上去、大部分譯文不正常）才不放行。
     * 兩個都跑不起來 → 沒有通過；只有一個 → 部分通過；其他 → 看有沒有比較快。
     */
    fun verdict(items: List<NpuItemResult>): Verdict {
        fun status(item: NpuItem) = items.firstOrNull { it.item == item }?.status
        fun passed(item: NpuItem) = status(item) == NpuItemStatus.PASSED
        if (!passed(NpuItem.CHIP)) return Verdict(NpuCheckState.UNSUPPORTED, visionOk = false, speechOk = false)
        if (!passed(NpuItem.LOAD) || !passed(NpuItem.TRANSLATE)) return Verdict(NpuCheckState.FAILED, visionOk = false, speechOk = false)
        fun usable(item: NpuItem) = status(item).let { it == NpuItemStatus.PASSED || it == NpuItemStatus.SKIPPED }
        val vision = usable(NpuItem.VISION)
        val speech = usable(NpuItem.SPEECH)
        val state = when {
            !vision && !speech -> NpuCheckState.FAILED
            vision != speech -> NpuCheckState.PARTIAL
            faster(items) -> NpuCheckState.PASSED
            else -> NpuCheckState.SLOWER
        }
        return Verdict(state, vision, speech)
    }

    /** 「看圖通過；聽聲音沒過」：4、5 兩項各一句。 */
    fun partialSummary(items: List<NpuItemResult>): String =
        listOf(NpuItem.VISION, NpuItem.SPEECH).mapNotNull { item ->
            items.firstOrNull { it.item == item }?.let { "${item.title}${it.status.label}" }
        }.joinToString("；")

    /**
     * 打開之後哪些功能的翻譯會用 NPU、哪些維持 CPU：「相機、螢幕的翻譯用 NPU；翻譯頁、字幕、影片維持 CPU。」
     * 兩種都可以時只說「翻譯用 NPU」。
     */
    fun usage(visionOk: Boolean, speechOk: Boolean): String = when {
        visionOk && speechOk -> "翻譯用 NPU，文字辨識和語音辨識留在 CPU。"
        visionOk -> "只有${NpuItem.VISION.features}的翻譯用 NPU；${NpuItem.SPEECH.features}維持 CPU。"
        speechOk -> "只有${NpuItem.SPEECH.features}的翻譯用 NPU；${NpuItem.VISION.features}維持 CPU。"
        else -> "沒有功能會用到 NPU。"
    }

    /** 「3.6 秒」。 */
    fun seconds(ms: Long): String = String.format(Locale.US, "%.1f 秒", ms / 1000.0)

    /** 「0.42s」（詳細資訊用）。 */
    fun s(ms: Long): String = String.format(Locale.US, "%.2fs", ms / 1000.0)

    fun percent(f: Float): String = "${(f * 100).toInt()}%"
}
