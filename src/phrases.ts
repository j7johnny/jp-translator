// 常用句：內建旅遊常用句（離線可用）＋ 從對話收藏的句子。
import { loadFavs, saveFavs } from './store';
import { speak } from './tts';
import { h, icon, iconButton, langText, showBig, toast } from './ui';

interface Phrase {
  zh: string;
  ja: string;
  romaji: string;
}

const CATEGORIES: { name: string; items: Phrase[] }[] = [
  {
    name: '基本',
    items: [
      { zh: '你好', ja: 'こんにちは', romaji: 'konnichiwa' },
      { zh: '謝謝', ja: 'ありがとうございます', romaji: 'arigatou gozaimasu' },
      { zh: '不好意思／請問一下', ja: 'すみません', romaji: 'sumimasen' },
      { zh: '對不起', ja: 'ごめんなさい', romaji: 'gomen nasai' },
      { zh: '我不會說日文', ja: '日本語が話せません', romaji: 'nihongo ga hanasemasen' },
      { zh: '可以請您再說一次嗎？', ja: 'もう一度お願いします', romaji: 'mou ichido onegaishimasu' },
      { zh: '請說慢一點', ja: 'ゆっくり話してください', romaji: 'yukkuri hanashite kudasai' },
      { zh: '我是從台灣來的', ja: '台湾から来ました', romaji: 'taiwan kara kimashita' },
    ],
  },
  {
    name: '餐廳',
    items: [
      { zh: '兩位，請問有位子嗎？', ja: '二人です。空いている席はありますか？', romaji: 'futari desu. aite iru seki wa arimasu ka?' },
      { zh: '請給我菜單', ja: 'メニューをください', romaji: 'menyuu o kudasai' },
      { zh: '有中文菜單嗎？', ja: '中国語のメニューはありますか？', romaji: 'chuugokugo no menyuu wa arimasu ka?' },
      { zh: '請給我這個', ja: 'これをください', romaji: 'kore o kudasai' },
      { zh: '推薦哪一道？', ja: 'おすすめは何ですか？', romaji: 'osusume wa nan desu ka?' },
      { zh: '我對花生過敏', ja: 'ピーナッツアレルギーがあります', romaji: 'piinattsu arerugii ga arimasu' },
      { zh: '我不能吃牛肉', ja: '牛肉が食べられません', romaji: 'gyuuniku ga taberaremasen' },
      { zh: '請給我水', ja: 'お水をください', romaji: 'omizu o kudasai' },
      { zh: '麻煩結帳', ja: 'お会計をお願いします', romaji: 'okaikei o onegaishimasu' },
      { zh: '可以刷卡嗎？', ja: 'カードで払えますか？', romaji: 'kaado de haraemasu ka?' },
    ],
  },
  {
    name: '購物',
    items: [
      { zh: '這個多少錢？', ja: 'これはいくらですか？', romaji: 'kore wa ikura desu ka?' },
      { zh: '可以免稅嗎？', ja: '免税できますか？', romaji: 'menzei dekimasu ka?' },
      { zh: '可以試穿嗎？', ja: '試着してもいいですか？', romaji: 'shichaku shite mo ii desu ka?' },
      { zh: '有其他尺寸嗎？', ja: '他のサイズはありますか？', romaji: 'hoka no saizu wa arimasu ka?' },
      { zh: '不用袋子', ja: '袋は要りません', romaji: 'fukuro wa irimasen' },
      { zh: '我只是看看', ja: '見ているだけです', romaji: 'mite iru dake desu' },
    ],
  },
  {
    name: '交通',
    items: [
      { zh: '請問車站在哪裡？', ja: '駅はどこですか？', romaji: 'eki wa doko desu ka?' },
      { zh: '請問要在哪裡換車？', ja: 'どこで乗り換えればいいですか？', romaji: 'doko de norikaereba ii desu ka?' },
      { zh: '請載我到這個地址', ja: 'この住所までお願いします', romaji: 'kono juusho made onegaishimasu' },
      { zh: '洗手間在哪裡？', ja: 'トイレはどこですか？', romaji: 'toire wa doko desu ka?' },
      { zh: '走路大概要幾分鐘？', ja: '歩いて何分くらいですか？', romaji: 'aruite nanpun kurai desu ka?' },
      { zh: '置物櫃在哪裡？', ja: 'コインロッカーはどこですか？', romaji: 'koin rokkaa wa doko desu ka?' },
    ],
  },
  {
    name: '住宿',
    items: [
      { zh: '我要辦理入住', ja: 'チェックインをお願いします', romaji: 'chekkuin o onegaishimasu' },
      { zh: '我有預約', ja: '予約しています', romaji: 'yoyaku shite imasu' },
      { zh: '可以寄放行李嗎？', ja: '荷物を預かってもらえますか？', romaji: 'nimotsu o azukatte moraemasu ka?' },
      { zh: 'Wi-Fi 密碼是什麼？', ja: 'Wi-Fiのパスワードは何ですか？', romaji: 'waifai no pasuwaado wa nan desu ka?' },
      { zh: '幾點要退房？', ja: 'チェックアウトは何時ですか？', romaji: 'chekkuauto wa nanji desu ka?' },
    ],
  },
  {
    name: '緊急',
    items: [
      { zh: '請幫幫我', ja: '助けてください', romaji: 'tasukete kudasai' },
      { zh: '請叫救護車', ja: '救急車を呼んでください', romaji: 'kyuukyuusha o yonde kudasai' },
      { zh: '請叫警察', ja: '警察を呼んでください', romaji: 'keisatsu o yonde kudasai' },
      { zh: '我身體不舒服', ja: '体調が悪いです', romaji: 'taichou ga warui desu' },
      { zh: '附近有藥局嗎？', ja: '近くに薬局はありますか？', romaji: 'chikaku ni yakkyoku wa arimasu ka?' },
      { zh: '我的錢包掉了', ja: '財布をなくしました', romaji: 'saifu o nakushimashita' },
      { zh: '我迷路了', ja: '道に迷いました', romaji: 'michi ni mayoimashita' },
    ],
  },
];

export function createPhrases() {
  let current = '基本';
  const chips = h('div', { class: 'chips', role: 'tablist' });
  const listEl = h('div', { class: 'phrase-list' });
  const el = h(
    'section',
    { class: 'view view-phrases', 'aria-label': '常用句' },
    h('div', { class: 'phrases-head' }, h('p', { class: 'muted' }, '不用網路也能用。點一下放大並朗讀日文。'), chips),
    listEl,
  );

  const card = (p: { zh: string; ja: string; romaji?: string }, extra?: Node) =>
    h(
      'div',
      { class: 'phrase' },
      h(
        'button',
        {
          class: 'phrase-main',
          type: 'button',
          onClick: () => {
            speak(p.ja, 'ja');
            showBig(p.ja, 'ja', { text: p.zh, lang: 'zh' });
          },
        },
        langText('p', p.zh, 'zh', 'phrase-zh'),
        langText('p', p.ja, 'ja', 'phrase-ja'),
        p.romaji ? h('p', { class: 'phrase-romaji' }, p.romaji) : null,
      ),
      h('div', { class: 'phrase-side' }, iconButton('volume', '朗讀日文', () => speak(p.ja, 'ja')), extra),
    );

  function render() {
    const favs = loadFavs();
    const names = [...(favs.length ? ['★ 我的收藏'] : []), ...CATEGORIES.map((c) => c.name)];
    if (!names.includes(current)) current = names[0];
    chips.replaceChildren(
      ...names.map((n) =>
        h(
          'button',
          {
            class: n === current ? 'chip on' : 'chip',
            type: 'button',
            role: 'tab',
            'aria-selected': String(n === current),
            onClick: () => {
              current = n;
              render();
            },
          },
          n,
        ),
      ),
    );
    if (current === '★ 我的收藏') {
      listEl.replaceChildren(
        ...favs.map((f) =>
          card(
            f,
            iconButton('trash', '移除收藏', () => {
              saveFavs(loadFavs().filter((x) => x.id !== f.id));
              toast('已移除');
              render();
            }),
          ),
        ),
      );
    } else {
      const cat = CATEGORIES.find((c) => c.name === current)!;
      listEl.replaceChildren(...cat.items.map((p) => card(p)));
    }
    if (current !== '★ 我的收藏' && !favs.length) {
      listEl.append(h('p', { class: 'muted hint' }, icon('star', 14), ' 對話中的譯文可以按星號收藏到這裡'));
    }
  }

  window.addEventListener('favs-changed', render);
  render();
  return { el };
}
