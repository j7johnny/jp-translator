package tw.jptranslator.core

/** 內建旅遊常用句（離線可用），從 PWA 版移植。 */
data class Phrase(val zh: String, val ja: String, val romaji: String)

data class PhraseCategory(val name: String, val items: List<Phrase>)

object Phrases {
    val categories: List<PhraseCategory> = listOf(
        PhraseCategory(
            "基本",
            listOf(
                Phrase("你好", "こんにちは", "konnichiwa"),
                Phrase("謝謝", "ありがとうございます", "arigatou gozaimasu"),
                Phrase("不好意思／請問一下", "すみません", "sumimasen"),
                Phrase("對不起", "ごめんなさい", "gomen nasai"),
                Phrase("我不會說日文", "日本語が話せません", "nihongo ga hanasemasen"),
                Phrase("可以請您再說一次嗎？", "もう一度お願いします", "mou ichido onegaishimasu"),
                Phrase("請說慢一點", "ゆっくり話してください", "yukkuri hanashite kudasai"),
                Phrase("我是從台灣來的", "台湾から来ました", "taiwan kara kimashita"),
            ),
        ),
        PhraseCategory(
            "餐廳",
            listOf(
                Phrase("兩位，請問有位子嗎？", "二人です。空いている席はありますか？", "futari desu. aite iru seki wa arimasu ka?"),
                Phrase("請給我菜單", "メニューをください", "menyuu o kudasai"),
                Phrase("有中文菜單嗎？", "中国語のメニューはありますか？", "chuugokugo no menyuu wa arimasu ka?"),
                Phrase("請給我這個", "これをください", "kore o kudasai"),
                Phrase("推薦哪一道？", "おすすめは何ですか？", "osusume wa nan desu ka?"),
                Phrase("我對花生過敏", "ピーナッツアレルギーがあります", "piinattsu arerugii ga arimasu"),
                Phrase("我不能吃牛肉", "牛肉が食べられません", "gyuuniku ga taberaremasen"),
                Phrase("請給我水", "お水をください", "omizu o kudasai"),
                Phrase("麻煩結帳", "お会計をお願いします", "okaikei o onegaishimasu"),
                Phrase("可以刷卡嗎？", "カードで払えますか？", "kaado de haraemasu ka?"),
            ),
        ),
        PhraseCategory(
            "購物",
            listOf(
                Phrase("這個多少錢？", "これはいくらですか？", "kore wa ikura desu ka?"),
                Phrase("可以免稅嗎？", "免税できますか？", "menzei dekimasu ka?"),
                Phrase("可以試穿嗎？", "試着してもいいですか？", "shichaku shite mo ii desu ka?"),
                Phrase("有其他尺寸嗎？", "他のサイズはありますか？", "hoka no saizu wa arimasu ka?"),
                Phrase("不用袋子", "袋は要りません", "fukuro wa irimasen"),
                Phrase("我只是看看", "見ているだけです", "mite iru dake desu"),
            ),
        ),
        PhraseCategory(
            "交通",
            listOf(
                Phrase("請問車站在哪裡？", "駅はどこですか？", "eki wa doko desu ka?"),
                Phrase("請問要在哪裡換車？", "どこで乗り換えればいいですか？", "doko de norikaereba ii desu ka?"),
                Phrase("請載我到這個地址", "この住所までお願いします", "kono juusho made onegaishimasu"),
                Phrase("洗手間在哪裡？", "トイレはどこですか？", "toire wa doko desu ka?"),
                Phrase("走路大概要幾分鐘？", "歩いて何分くらいですか？", "aruite nanpun kurai desu ka?"),
                Phrase("置物櫃在哪裡？", "コインロッカーはどこですか？", "koin rokkaa wa doko desu ka?"),
            ),
        ),
        PhraseCategory(
            "住宿",
            listOf(
                Phrase("我要辦理入住", "チェックインをお願いします", "chekkuin o onegaishimasu"),
                Phrase("我有預約", "予約しています", "yoyaku shite imasu"),
                Phrase("可以寄放行李嗎？", "荷物を預かってもらえますか？", "nimotsu o azukatte moraemasu ka?"),
                Phrase("Wi-Fi 密碼是什麼？", "Wi-Fiのパスワードは何ですか？", "waifai no pasuwaado wa nan desu ka?"),
                Phrase("幾點要退房？", "チェックアウトは何時ですか？", "chekkuauto wa nanji desu ka?"),
            ),
        ),
        PhraseCategory(
            "緊急",
            listOf(
                Phrase("請幫幫我", "助けてください", "tasukete kudasai"),
                Phrase("請叫救護車", "救急車を呼んでください", "kyuukyuusha o yonde kudasai"),
                Phrase("請叫警察", "警察を呼んでください", "keisatsu o yonde kudasai"),
                Phrase("我身體不舒服", "体調が悪いです", "taichou ga warui desu"),
                Phrase("附近有藥局嗎？", "近くに薬局はありますか？", "chikaku ni yakkyoku wa arimasu ka?"),
                Phrase("我的錢包掉了", "財布をなくしました", "saifu o nakushimashita"),
                Phrase("我迷路了", "道に迷いました", "michi ni mayoimashita"),
            ),
        ),
    )
}

