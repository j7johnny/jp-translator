// 語音朗讀：使用系統內建語音（speechSynthesis），離線也能用。
import { LANGS, type Lang } from './lang';
import { getSettings } from './store';

const synth: SpeechSynthesis | undefined = globalThis.speechSynthesis;
let voices: SpeechSynthesisVoice[] = [];

function loadVoices() {
  voices = synth?.getVoices() ?? [];
}
loadVoices();
synth?.addEventListener?.('voiceschanged', loadVoices);

export const ttsSupported = () => !!synth;

const norm = (tag: string) => tag.replace('_', '-').toLowerCase();

// 依偏好挑選比較自然的語音
const PREFERRED: Record<Lang, RegExp> = {
  ja: /kyoko|o-ren|otoya|google 日本語|nanami|haruka|ayumi/i,
  zh: /mei-jia|meijia|google 國語|hanhan|yating|zhiwei|hsiaochen/i,
};

function pickVoice(lang: Lang): SpeechSynthesisVoice | undefined {
  if (!voices.length) loadVoices();
  const want = norm(LANGS[lang].bcp47);
  let pool = voices.filter((v) => norm(v.lang) === want);
  if (!pool.length && lang === 'zh') {
    pool = voices.filter((v) => /^(zh|cmn)/.test(norm(v.lang)) && /tw|hant/.test(norm(v.lang)));
  }
  if (!pool.length) pool = voices.filter((v) => norm(v.lang).startsWith(lang === 'ja' ? 'ja' : 'zh'));
  return pool.find((v) => PREFERRED[lang].test(v.name)) ?? pool.find((v) => v.localService) ?? pool[0];
}

let unlocked = false;
/** iOS 需要在使用者點擊時先呼叫一次，之後才允許程式自動朗讀 */
export function unlockTTS() {
  if (!synth || unlocked) return;
  unlocked = true;
  const u = new SpeechSynthesisUtterance(' ');
  u.volume = 0;
  synth.speak(u);
}

export function speak(text: string, lang: Lang, onEnd?: () => void) {
  if (!synth || !text) return;
  synth.cancel();
  const u = new SpeechSynthesisUtterance(text);
  u.lang = LANGS[lang].bcp47;
  const v = pickVoice(lang);
  if (v) u.voice = v;
  u.rate = Math.min(Math.max(getSettings().rate, 0.5), 1.5) * (lang === 'ja' ? 0.95 : 1);
  if (onEnd) {
    u.onend = () => onEnd();
    u.onerror = () => onEnd();
  }
  synth.speak(u);
}

export function stopSpeaking() {
  synth?.cancel();
}
