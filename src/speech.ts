// 語音辨識：使用手機瀏覽器內建的 Web Speech API（iPhone Safari / Android Chrome 都支援）。
import { LANGS, type Lang } from './lang';

// eslint-disable-next-line @typescript-eslint/no-explicit-any
type AnyRecognition = any;

const SR: (new () => AnyRecognition) | undefined =
  (globalThis as AnyRecognition).SpeechRecognition ?? (globalThis as AnyRecognition).webkitSpeechRecognition;

export const speechSupported = () => !!SR;

export interface ListenHandlers {
  onInterim: (text: string) => void;
  onFinal: (text: string) => void;
  /** 結束但沒有聽到內容 */
  onNothing: () => void;
  onError: (message: string) => void;
}

const ERROR_TEXT: Record<string, string> = {
  'not-allowed': '沒有麥克風權限，請到瀏覽器設定允許使用麥克風',
  'service-not-allowed': '語音辨識被系統停用（iPhone 請到「設定 › 一般 › 鍵盤」開啟「聽寫」）',
  'audio-capture': '找不到麥克風',
  network: '語音辨識需要網路連線',
  'language-not-supported': '這台裝置不支援此語言的語音辨識',
};

export class Recognizer {
  private rec: AnyRecognition | null = null;
  lang: Lang | null = null;

  get active() {
    return !!this.rec;
  }

  start(lang: Lang, h: ListenHandlers) {
    if (!SR) {
      h.onError('這個瀏覽器不支援語音辨識，請改用打字，或用 Chrome / Safari 開啟');
      return;
    }
    this.abort();
    const rec = new SR();
    rec.lang = LANGS[lang].bcp47;
    rec.interimResults = true;
    rec.continuous = false; // 講完一句停頓後自動結束
    rec.maxAlternatives = 1;
    let finalText = '';
    let interim = '';
    let failed = false;

    rec.onresult = (e: AnyRecognition) => {
      let fin = '';
      let tmp = '';
      for (let i = 0; i < e.results.length; i++) {
        const r = e.results[i];
        if (r.isFinal) fin += r[0].transcript;
        else tmp += r[0].transcript;
      }
      finalText = fin;
      interim = tmp;
      h.onInterim((fin + tmp).trim());
    };
    rec.onerror = (e: AnyRecognition) => {
      if (e.error === 'no-speech' || e.error === 'aborted') return;
      failed = true;
      h.onError(ERROR_TEXT[e.error] ?? `語音辨識錯誤：${e.error}`);
    };
    rec.onend = () => {
      if (this.rec === rec) {
        this.rec = null;
        this.lang = null;
      }
      if (failed) return;
      // iOS 有時不會標記 isFinal，結束時就把最後的暫定結果當成最終結果
      const text = (finalText || interim).trim();
      if (text) h.onFinal(text);
      else h.onNothing();
    };

    this.rec = rec;
    this.lang = lang;
    try {
      rec.start();
    } catch (err) {
      this.rec = null;
      this.lang = null;
      h.onError(err instanceof Error ? err.message : '無法啟動語音辨識');
    }
  }

  /** 停止收音，並把已聽到的內容送出翻譯 */
  stop() {
    this.rec?.stop();
  }

  /** 放棄這次收音 */
  abort() {
    if (!this.rec) return;
    const rec = this.rec;
    this.rec = null;
    this.lang = null;
    rec.onresult = rec.onerror = rec.onend = null;
    try {
      rec.abort();
    } catch {
      /* ignore */
    }
  }
}
