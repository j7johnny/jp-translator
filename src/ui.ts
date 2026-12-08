// 小型 DOM 工具與共用元件（圖示、底部面板、放大顯示、提示訊息）。
import { LANGS, type Lang } from './lang';
import { speak } from './tts';

type Child = Node | string | number | null | undefined | false | Child[];
type Attrs = Record<string, unknown>;

export function h<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  attrs?: Attrs | null,
  ...children: Child[]
): HTMLElementTagNameMap[K] {
  const el = document.createElement(tag);
  if (attrs) {
    for (const [k, v] of Object.entries(attrs)) {
      if (v == null || v === false) continue;
      if (k === 'class') el.className = String(v);
      else if (k === 'style' && typeof v === 'object') Object.assign(el.style, v);
      else if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2).toLowerCase(), v as EventListener);
      else if (v === true) el.setAttribute(k, '');
      else el.setAttribute(k, String(v));
    }
  }
  appendChildren(el, children);
  return el;
}

function appendChildren(el: Element, children: Child[]) {
  for (const c of children) {
    if (Array.isArray(c)) appendChildren(el, c);
    else if (c == null || c === false) continue;
    else el.append(c instanceof Node ? c : String(c));
  }
}

const ICONS: Record<string, string> = {
  mic: '<path d="M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3Z"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><path d="M12 19v3"/>',
  camera: '<path d="M14.5 4h-5L7 7H4a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-3l-2.5-3z"/><circle cx="12" cy="13" r="3"/>',
  volume: '<path d="M11 5 6 9H2v6h4l5 4V5z"/><path d="M15.54 8.46a5 5 0 0 1 0 7.07"/><path d="M19.07 4.93a10 10 0 0 1 0 14.14"/>',
  star: '<path d="m12 2 3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2z"/>',
  expand: '<path d="M8 3H5a2 2 0 0 0-2 2v3"/><path d="M21 8V5a2 2 0 0 0-2-2h-3"/><path d="M3 16v3a2 2 0 0 0 2 2h3"/><path d="M16 21h3a2 2 0 0 0 2-2v-3"/>',
  settings: '<path d="M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3M2 14h4M10 8h4M18 16h4"/>',
  send: '<path d="m22 2-7 20-4-9-9-4Z"/><path d="M22 2 11 13"/>',
  swap: '<path d="M8 3 4 7l4 4"/><path d="M4 7h16"/><path d="m16 21 4-4-4-4"/><path d="M20 17H4"/>',
  rotate: '<path d="M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8"/><path d="M21 3v5h-5"/>',
  x: '<path d="M18 6 6 18"/><path d="m6 6 12 12"/>',
  image: '<rect width="18" height="18" x="3" y="3" rx="2"/><circle cx="9" cy="9" r="2"/><path d="m21 15-3.09-3.09a2 2 0 0 0-2.82 0L6 21"/>',
  flash: '<path d="M13 2 3 14h9l-1 8 10-12h-9l1-8z"/>',
  back: '<path d="m12 19-7-7 7-7"/><path d="M19 12H5"/>',
  book: '<path d="M4 19.5v-15A2.5 2.5 0 0 1 6.5 2H20v20H6.5a2.5 2.5 0 0 1 0-5H20"/>',
  chat: '<path d="M7.9 20A9 9 0 1 0 4 16.1L2 22Z"/>',
  eye: '<path d="M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Z"/><circle cx="12" cy="12" r="3"/>',
  stop: '<rect width="12" height="12" x="6" y="6" rx="2"/>',
  copy: '<rect width="14" height="14" x="8" y="8" rx="2"/><path d="M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2"/>',
  trash: '<path d="M3 6h18"/><path d="M19 6v14c0 1-1 2-2 2H7c-1 0-2-1-2-2V6"/><path d="M8 6V4c0-1 1-2 2-2h4c1 0 2 1 2 2v2"/>',
  keyboard: '<rect width="20" height="14" x="2" y="5" rx="2"/><path d="M6 9h.01M10 9h.01M14 9h.01M18 9h.01M6 13h.01M18 13h.01M8 17h8"/>',
};

export function icon(name: keyof typeof ICONS | string, size = 22): SVGSVGElement {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('width', String(size));
  svg.setAttribute('height', String(size));
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '2');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');
  svg.setAttribute('aria-hidden', 'true');
  svg.innerHTML = ICONS[name] ?? '';
  return svg;
}

export function iconButton(name: string, label: string, onClick: (e: MouseEvent) => void, cls = 'icon-btn') {
  return h('button', { class: cls, type: 'button', 'aria-label': label, title: label, onClick }, icon(name, 20));
}

/** 指定語言的文字節點（讓日文用日文字型、中文用繁中字型顯示） */
export function langText(tag: 'p' | 'span' | 'div', text: string, lang: Lang, cls?: string) {
  return h(tag, { lang: LANGS[lang].htmlLang, class: cls }, text);
}

// ── 提示訊息 ─────────────────────────────────────────────
let toastTimer = 0;
export function toast(msg: string, ms = 2600) {
  let el = document.getElementById('toast');
  if (!el) {
    el = h('div', { id: 'toast', role: 'status', 'aria-live': 'polite' });
    document.body.append(el);
  }
  el.textContent = msg;
  el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => el!.classList.remove('show'), ms);
}

// ── 底部面板 ─────────────────────────────────────────────
export function openSheet(title: string, body: Node, onClose?: () => void) {
  const close = () => {
    backdrop.classList.remove('open');
    setTimeout(() => backdrop.remove(), 220);
    document.removeEventListener('keydown', onKey);
    onClose?.();
  };
  const onKey = (e: KeyboardEvent) => e.key === 'Escape' && close();
  const sheet = h(
    'div',
    { class: 'sheet', role: 'dialog', 'aria-modal': 'true', 'aria-label': title },
    h('div', { class: 'sheet-head' }, h('h2', null, title), iconButton('x', '關閉', close)),
    h('div', { class: 'sheet-body' }, body),
  );
  const backdrop = h('div', { class: 'backdrop', onClick: (e: MouseEvent) => e.target === backdrop && close() }, sheet);
  document.body.append(backdrop);
  document.addEventListener('keydown', onKey);
  requestAnimationFrame(() => backdrop.classList.add('open'));
  return close;
}

// ── 放大顯示（拿給對方看） ─────────────────────────────────
export function showBig(text: string, lang: Lang, sub?: { text: string; lang: Lang }) {
  let flipped = false;
  const card = h(
    'div',
    { class: 'big-card' },
    langText('p', text, lang, 'big-main'),
    sub ? langText('p', sub.text, sub.lang, 'big-sub') : null,
  );
  const close = () => {
    overlay.remove();
    document.removeEventListener('keydown', onKey);
  };
  const onKey = (e: KeyboardEvent) => e.key === 'Escape' && close();
  const overlay = h(
    'div',
    { class: 'big-overlay', role: 'dialog', 'aria-modal': 'true' },
    card,
    h(
      'div',
      { class: 'big-actions' },
      h('button', { class: 'pill', type: 'button', onClick: () => speak(text, lang) }, icon('volume', 18), '朗讀'),
      h(
        'button',
        {
          class: 'pill',
          type: 'button',
          onClick: () => {
            flipped = !flipped;
            card.classList.toggle('flipped', flipped);
          },
        },
        icon('rotate', 18),
        '翻轉給對面看',
      ),
      h('button', { class: 'pill', type: 'button', onClick: close }, icon('x', 18), '關閉'),
    ),
  );
  document.body.append(overlay);
  document.addEventListener('keydown', onKey);
}

export async function copyText(text: string) {
  try {
    await navigator.clipboard.writeText(text);
    toast('已複製');
  } catch {
    toast('無法複製');
  }
}
