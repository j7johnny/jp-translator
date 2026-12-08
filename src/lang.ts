export type Lang = 'ja' | 'zh';

export const LANGS: Record<Lang, { bcp47: string; htmlLang: string; label: string; english: string }> = {
  ja: { bcp47: 'ja-JP', htmlLang: 'ja', label: '日本語', english: 'Japanese' },
  zh: { bcp47: 'zh-TW', htmlLang: 'zh-Hant-TW', label: '中文', english: 'Traditional Chinese (Taiwan)' },
};

export const other = (l: Lang): Lang => (l === 'ja' ? 'zh' : 'ja');

// 有平假名 / 片假名就當成日文；純漢字預設當中文（打字輸入時可以手動切換方向）
const KANA = /[぀-ヿㇰ-ㇿｦ-ﾟ]/;
export function detectLang(text: string): Lang {
  return KANA.test(text) ? 'ja' : 'zh';
}
