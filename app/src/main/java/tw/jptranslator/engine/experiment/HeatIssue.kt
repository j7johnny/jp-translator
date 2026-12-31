package tw.jptranslator.engine.experiment

import java.net.URLEncoder

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 把「溫度比較」的結果整理成一則 GitHub issue：打開瀏覽器、內容先填好，由使用者自己按送出。
 * App 不會自己送，也沒有任何 GitHub 的權杖。公開的內容只有這裡寫的這些。
 */
object HeatIssue {
    const val NEW_ISSUE = "https://github.com/j7johnny/rice-ball-translator/issues/new"

    /**
     * 網址太長時 GitHub 會拒絕（約 8 KB）。還沒登入的話，整個網址會再編碼一次放進登入頁的網址，
     * 所以照再編碼一次之後的長度算。
     */
    const val MAX_URL = 7_800

    data class Phone(val name: String, val chip: String, val android: String, val app: String)

    data class Draft(val title: String, val body: String) {
        val url: String get() = "$NEW_ISSUE?title=${enc(title)}&body=${enc(body)}"

        /** 登入後才轉回來時，網址有多長。 */
        val longest: Int get() = enc(url).length
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun n(x: Number?, digits: Int = 1) = x?.let { "%.${digits}f".format(it.toDouble()) } ?: "-"

    /** 放得下就連溫度曲線一起；放不下先把曲線變稀，再不行就不放曲線，最後只留比較新的幾筆。 */
    fun draft(runs: List<HeatRun>, phone: Phone): Draft {
        val title = "[溫度比較] ${phone.name}"
        var last = Draft(title, body(emptyList(), phone, 0))
        for (keep in runs.size downTo 1) {
            for (step in listOf(1, 2, 4, 0)) {
                last = Draft(title, body(runs.takeLast(keep), phone, step))
                if (last.longest <= MAX_URL) return last
            }
        }
        return last
    }

    private fun body(runs: List<HeatRun>, phone: Phone, step: Int): String = buildString {
        appendLine("${phone.name} / ${phone.chip} / Android ${phone.android} / App ${phone.app}")
        for ((env, group) in runs.groupBy { it.env }) {
            appendLine()
            appendLine("**${env.label}**")
            appendLine()
            appendLine("|model|way|base C|lines|s/line|start C|peak C|W|idle W|J/line|")
            appendLine("|-|-|-|-|-|-|-|-|-|-|")
            for (r in group) {
                appendLine(
                    "|${r.model}|${r.way.name}|${r.baseC}|${r.sentences}|${n(r.perSentence, 2)}|${n(r.startC)}|${n(r.peakC)}|" +
                        "${n(r.watts)}|${n(r.idleWatts)}|${n(r.joules)}|",
                )
            }
            if (step == 0) continue
            appendLine()
            appendLine("```")
            for (r in group.filter { it.points.isNotEmpty() }) {
                val ps = r.points.filterIndexed { i, _ -> i % step == 0 }
                appendLine("${r.model} ${r.way.name} /${step * HeatTrace.EVERY_S}s")
                appendLine("C " + ps.joinToString(" ") { n(it.c) })
                appendLine("W " + ps.joinToString(" ") { n(it.w) })
            }
            appendLine("```")
        }
    }.trim()
}
