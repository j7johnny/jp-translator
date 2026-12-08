// 對話翻譯：按住麥克風說話 → 即時顯示辨識文字 → 串流顯示翻譯 → 自動朗讀。
import { TranslateError, isAbort, translateText } from './claude';
import { LANGS, detectLang, other, type Lang } from './lang';
import { Recognizer, speechSupported } from './speech';
import {
  getSettings,
  loadFavs,
  loadHistory,
  onSettingsChange,
  saveFavs,
  saveHistory,
  uid,
  type Entry,
} from './store';
import { speak, stopSpeaking, unlockTTS } from './tts';
import { copyText, h, icon, iconButton, langText, showBig, toast } from './ui';

export function createConversation(openSettings: () => void) {
  const entries: Entry[] = loadHistory();
  const views = new Map<string, HTMLElement>();
  const controllers = new Map<string, AbortController>();
  const recognizer = new Recognizer();

  const list = h('div', { class: 'msg-list', 'aria-live': 'polite' });
  const empty = h('div', { class: 'empty' });
  const live = h('div', { class: 'live', hidden: true });
  const scroller = h('div', { class: 'scroller' }, empty, list, live);

  // ── 空白狀態 / 首次設定提示 ──────────────────────────────
  function renderEmpty() {
    const hasKey = !!getSettings().apiKey;
    empty.hidden = entries.length > 0;
    empty.replaceChildren();
    empty.append(
      h('div', { class: 'empty-icon' }, icon('chat', 40)),
      h('h2', null, '日中即時口譯'),
      h('p', null, '點下方按鈕開始說話，說完會自動翻譯並朗讀。'),
      h(
        'ul',
        { class: 'tips' },
        h('li', null, '「說中文」：你說中文 → 翻成日文唸給對方聽'),
        h('li', { lang: 'ja' }, '「日本語で話す」：相手が日本語で話す → 中国語に翻訳'),
        h('li', null, '譯文旁的 ', icon('expand', 14), ' 可以放大給對方看'),
      ),
    );
    if (!hasKey) empty.append(h('button', { class: 'primary', type: 'button', onClick: openSettings }, '先設定 Claude API Key'));
    if (!speechSupported()) empty.append(h('p', { class: 'warn' }, '這個瀏覽器不支援語音辨識，可以改用下方輸入框打字翻譯。'));
  }

  // ── 單則訊息 ─────────────────────────────────────────────
  function renderEntry(e: Entry) {
    const to = other(e.from);
    const isFav = loadFavs().some((f) => f.id === e.id);
    let body: Node;
    if (e.status === 'error') {
      body = h(
        'div',
        { class: 'msg-error' },
        h('span', null, e.error ?? '翻譯失敗'),
        h('button', { class: 'link', type: 'button', onClick: () => run(e) }, '重試'),
        /API Key/.test(e.error ?? '') ? h('button', { class: 'link', type: 'button', onClick: openSettings }, '設定') : null,
      );
    } else if (e.status === 'translating' && !e.translation) {
      body = h('p', { class: 'dst pending' }, h('span', { class: 'dots' }), '翻譯中');
    } else {
      body = langText('p', e.translation, to, e.status === 'translating' ? 'dst streaming' : 'dst');
    }
    const actions =
      e.status === 'done'
        ? h(
            'div',
            { class: 'msg-actions' },
            iconButton('volume', '朗讀譯文', () => speak(e.translation, to)),
            iconButton('expand', '放大給對方看', () =>
              showBig(e.translation, to, { text: e.source, lang: e.from }),
            ),
            iconButton('star', isFav ? '取消收藏' : '收藏到常用句', () => toggleFav(e), isFav ? 'icon-btn fav on' : 'icon-btn fav'),
            iconButton('copy', '複製譯文', () => copyText(e.translation)),
          )
        : null;
    const el = h(
      'div',
      { class: `msg from-${e.from}`, 'data-id': e.id },
      h(
        'div',
        { class: 'bubble' },
        langText('p', e.source, e.from, 'src'),
        body,
        actions,
      ),
      h('div', { class: 'who' }, e.from === 'zh' ? `我 · 中文 → 日本語` : `對方 · 日本語 → 中文`),
    );
    const old = views.get(e.id);
    if (old) old.replaceWith(el);
    else list.append(el);
    views.set(e.id, el);
  }

  function updateStreaming(e: Entry) {
    const el = views.get(e.id)?.querySelector('.dst');
    if (el && el.classList.contains('streaming')) el.textContent = e.translation;
    else renderEntry(e);
  }

  function toggleFav(e: Entry) {
    const favs = loadFavs();
    const i = favs.findIndex((f) => f.id === e.id);
    if (i >= 0) {
      favs.splice(i, 1);
      toast('已取消收藏');
    } else {
      favs.unshift({
        id: e.id,
        zh: e.from === 'zh' ? e.source : e.translation,
        ja: e.from === 'ja' ? e.source : e.translation,
      });
      toast('已加入「常用句」');
    }
    saveFavs(favs);
    window.dispatchEvent(new Event('favs-changed'));
    renderEntry(e);
  }

  const nearBottom = () => scroller.scrollHeight - scroller.scrollTop - scroller.clientHeight < 120;
  const scrollToBottom = (force = false) => {
    if (force || nearBottom()) requestAnimationFrame(() => scroller.scrollTo({ top: scroller.scrollHeight, behavior: 'smooth' }));
  };

  // ── 翻譯 ─────────────────────────────────────────────────
  async function run(e: Entry) {
    controllers.get(e.id)?.abort();
    const ctrl = new AbortController();
    controllers.set(e.id, ctrl);
    e.status = 'translating';
    e.translation = '';
    e.error = undefined;
    renderEntry(e);
    scrollToBottom(true);

    const idx = entries.indexOf(e);
    const context = entries
      .slice(0, idx < 0 ? entries.length : idx)
      .filter((x) => x.status === 'done')
      .slice(-3)
      .map(({ from, source, translation }) => ({ from, source, translation }));

    try {
      const out = await translateText({
        text: e.source,
        from: e.from,
        to: other(e.from),
        context,
        signal: ctrl.signal,
        onText: (t) => {
          e.translation = t;
          updateStreaming(e);
          scrollToBottom();
        },
      });
      e.translation = out;
      e.status = 'done';
      renderEntry(e);
      saveHistory(entries);
      scrollToBottom();
      if (getSettings().autoSpeak && !recognizer.active) speak(out, other(e.from));
    } catch (err) {
      if (isAbort(err)) return;
      e.status = 'error';
      e.error = err instanceof TranslateError ? err.message : '翻譯失敗，請再試一次';
      renderEntry(e);
    } finally {
      if (controllers.get(e.id) === ctrl) controllers.delete(e.id);
    }
  }

  function submit(text: string, from: Lang) {
    const clean = text.trim();
    if (!clean) return;
    const e: Entry = { id: uid(), from, source: clean, translation: '', status: 'translating', ts: Date.now() };
    entries.push(e);
    renderEmpty();
    run(e);
  }

  // ── 語音輸入 ─────────────────────────────────────────────
  const liveText = h('p', { class: 'live-text' });
  const liveLabel = h('span', { class: 'live-label' });
  live.append(h('div', { class: 'live-head' }, h('span', { class: 'rec-dot' }), liveLabel), liveText);

  function setListening(lang: Lang | null) {
    micJa.classList.toggle('listening', lang === 'ja');
    micZh.classList.toggle('listening', lang === 'zh');
    micJa.querySelector('.mic-sub')!.textContent = lang === 'ja' ? '聞いています…' : '對方說日文';
    micZh.querySelector('.mic-sub')!.textContent = lang === 'zh' ? '聆聽中，點一下結束' : '我要說中文';
    live.hidden = !lang;
    if (lang) {
      liveLabel.textContent = lang === 'ja' ? '日本語を聞いています' : '正在聽你說中文';
      liveText.textContent = '';
      liveText.lang = LANGS[lang].htmlLang;
      scrollToBottom(true);
    }
  }

  function toggleMic(lang: Lang) {
    unlockTTS();
    if (recognizer.active && recognizer.lang === lang) {
      recognizer.stop();
      return;
    }
    stopSpeaking();
    setListening(lang);
    recognizer.start(lang, {
      onInterim: (t) => {
        liveText.textContent = t;
        scrollToBottom();
      },
      onFinal: (t) => {
        setListening(null);
        submit(t, lang);
      },
      onNothing: () => {
        setListening(null);
        toast(lang === 'ja' ? '聞き取れませんでした。もう一度どうぞ' : '沒有聽到聲音，請再試一次');
      },
      onError: (msg) => {
        setListening(null);
        toast(msg, 4500);
      },
    });
  }

  const micButton = (lang: Lang, main: string, sub: string) =>
    h(
      'button',
      { class: `mic mic-${lang}`, type: 'button', onClick: () => toggleMic(lang) },
      h('span', { class: 'mic-icon' }, icon('mic', 26)),
      h('span', { class: 'mic-label' }, h('span', { class: 'mic-main', lang: LANGS[lang].htmlLang }, main), h('span', { class: 'mic-sub' }, sub)),
    );
  const micJa = micButton('ja', '日本語で話す', '對方說日文');
  const micZh = micButton('zh', '說中文', '我要說中文');

  // ── 打字輸入 ─────────────────────────────────────────────
  let dir: Lang = 'zh';
  let manualDir = false;
  const dirBtn = h('button', { class: 'dir-btn', type: 'button', 'aria-label': '切換翻譯方向' });
  const renderDir = () => {
    dirBtn.replaceChildren(dir === 'zh' ? '中' : '日', icon('swap', 14), dir === 'zh' ? '日' : '中');
  };
  dirBtn.addEventListener('click', () => {
    dir = other(dir);
    manualDir = true;
    renderDir();
  });
  renderDir();

  const input = h('textarea', {
    class: 'text-input',
    rows: 1,
    placeholder: '也可以打字…',
    enterkeyhint: 'send',
  }) as HTMLTextAreaElement;
  const autoGrow = () => {
    input.style.height = 'auto';
    input.style.height = Math.min(input.scrollHeight, 120) + 'px';
  };
  input.addEventListener('input', () => {
    autoGrow();
    if (!manualDir && input.value.trim()) {
      dir = detectLang(input.value);
      renderDir();
    }
  });
  const send = () => {
    unlockTTS();
    submit(input.value, dir);
    input.value = '';
    manualDir = false;
    autoGrow();
  };
  input.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
      e.preventDefault();
      send();
    }
  });

  const dock = h(
    'div',
    { class: 'dock' },
    h('div', { class: 'type-row' }, dirBtn, input, iconButton('send', '翻譯', send, 'icon-btn send-btn')),
    h('div', { class: 'mic-row' }, micJa, micZh),
  );

  const el = h('section', { class: 'view view-chat', 'aria-label': '對話翻譯' }, scroller, dock);

  entries.forEach(renderEntry);
  renderEmpty();
  onSettingsChange(renderEmpty);
  requestAnimationFrame(() => scroller.scrollTo({ top: scroller.scrollHeight }));

  return {
    el,
    deactivate() {
      recognizer.abort();
      setListening(null);
    },
    clearHistory() {
      controllers.forEach((c) => c.abort());
      controllers.clear();
      entries.length = 0;
      views.clear();
      list.replaceChildren();
      saveHistory(entries);
      renderEmpty();
    },
  };
}
