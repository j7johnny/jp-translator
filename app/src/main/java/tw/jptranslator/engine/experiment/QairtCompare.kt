package tw.jptranslator.engine.experiment

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 「編譯版模型測試」：同一批日文字幕，GGUF 和編譯版各翻一次，把譯文放在一起看。 */
object QairtCompare {
    /** 一種跑法翻完的結果；[texts] 和 [LINES] 一樣多。[broken]：沒有譯文、或吐出指令的句子有幾句。 */
    data class Side(
        val label: String,
        val texts: List<String>,
        val loadMs: Long,
        val wallMs: Long,
        val promptTokens: Int,
        val genTokens: Int,
        val broken: Int,
    )

    fun summary(s: Side): String =
        "${s.label}：載入 ${f1(s.loadMs / 1000.0)} 秒，${s.texts.size} 句共 ${f1(s.wallMs / 1000.0)} 秒" +
            "（一句 ${"%.2f".format(s.wallMs / 1000.0 / s.texts.size.coerceAtLeast(1))} 秒），" +
            "讀入 ${s.promptTokens}、產生 ${s.genTokens} 個 token" +
            if (s.broken > 0) "，⚠ ${s.broken} 句沒有正常譯文" else ""

    private fun f1(x: Double) = "%.1f".format(x)

    /** 和 [base] 比，有幾句一模一樣；再把每一句的譯文列出來（一樣的寫在一起）。 */
    fun lines(source: List<String>, base: Side, sides: List<Side>): List<String> = buildList {
        for (s in sides) if (s !== base) {
            add("和「${base.label}」一模一樣：${s.label} ${source.indices.count { s.texts[it] == base.texts[it] }}／${source.size} 句")
        }
        if (sides.size > 1) add("不一樣不代表翻錯，請看下面的內容判斷")
        source.forEachIndexed { i, ja ->
            add("${i + 1}. $ja")
            val groups = sides.groupBy { it.texts[i] }
            for ((text, who) in groups) {
                val label = if (groups.size == 1 && sides.size > 1) "都一樣" else who.joinToString("、") { it.label }
                add("　$label：${text.ifBlank { "（沒有譯文）" }}")
            }
        }
    }

    /** 考題：動畫、戲劇常見的台詞（自己寫的），包含敬語、使役、被動、省略主詞、慣用語、數字和人名。 */
    val LINES: List<String> = listOf(
        "ちょっと待って、まだ心の準備ができてないんだけど。",
        "部長に無理やり飲まされて、昨日のことは何も覚えていません。",
        "お前にだけは言われたくないな。",
        "雨、やみそうにないね。もう少しここにいようか。",
        "母に買い物を頼まれたのに、すっかり忘れてた。",
        "別に、あんたのために作ったわけじゃないんだからね。",
        "三日前から連絡が取れないんです。警察には届けました。",
        "これ以上近づいたら、本当に撃つぞ。",
        "弟に先に結婚されてしまって、親戚の集まりが気まずいんだ。",
        "申し訳ございませんが、当店は本日をもちまして閉店いたします。",
        "あの時、手を離さなければよかった。",
        "え、うそ、マジで？それ、いつの話？",
        "犯人はこの中にいる。誰も部屋を出ないでください。",
        "俺がいなくても、ちゃんと飯食えよ。",
        "彼女が笑ったところなんて、一度も見たことがない。",
        "先生、もう隠さないでください。僕はあとどれくらい生きられるんですか。",
        "終電逃しちゃったから、今夜泊めてくれない？",
        "そんなつもりで言ったんじゃない。誤解しないでくれ。",
        "この借りは必ず返す。覚えておけ。",
        "猫の手も借りたいくらい忙しいんだよ、こっちは。",
        "お言葉ですが社長、その計画には反対です。",
        "子供の頃、よく祖父に川へ連れて行ってもらいました。",
        "だから言ったじゃない、あの人は信用できないって。",
        "静かに。足音が聞こえる。二人、いや三人だ。",
        "気のせいかな、最近誰かに見られてる気がするんだよね。",
        "佐藤さんなら、さっき田中さんと一緒に出て行きましたよ。",
        "もしもし、聞こえる？電波が悪いみたい。",
        "謝って済む問題なら、警察はいらないんだよ。",
        "ずっと前から好きでした。付き合ってください。",
        "あれ？鍵が開いてる。ちゃんと閉めたはずなのに。",
        "泣くなよ。俺まで泣きたくなるだろ。",
        "午後三時までに五百万円用意しろ。さもないと娘の命はない。",
        "彼に行かせたのは私です。責任は私が取ります。",
        "お腹ぺこぺこ。何か食べるものない？",
        "この薬は一日二回、食後に飲んでください。",
        "まさか君が裏切るとは思わなかったよ。",
        "いい加減にしろ！何度同じことを言わせるんだ。",
        "故郷に帰っても、もう誰も待っていないんです。",
        "明日の試合、負けるわけにはいかない。",
        "ありがとう。あなたに会えて、本当によかった。",
    )
}
