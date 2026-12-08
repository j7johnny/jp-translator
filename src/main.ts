import './styles.css';
import { createCamera } from './camera';
import { createConversation } from './conversation';
import { createPhrases } from './phrases';
import { openSettingsSheet } from './settings';
import { getSettings, onSettingsChange } from './store';
import { h, icon, iconButton } from './ui';

type Tab = 'chat' | 'camera' | 'phrases';

const openSettings = () => openSettingsSheet(() => chat.clearHistory());

const chat = createConversation(openSettings);
const camera = createCamera(openSettings);
const phrases = createPhrases();

const keyBadge = h('span', { class: 'badge', hidden: true }, '未設定金鑰');
const header = h(
  'header',
  { class: 'topbar' },
  h('div', { class: 'brand' }, h('span', { class: 'logo', 'aria-hidden': 'true' }, '訳'), h('h1', null, '旅日翻譯'), keyBadge),
  iconButton('settings', '設定', openSettings),
);
const refreshBadge = () => (keyBadge.hidden = !!getSettings().apiKey);
onSettingsChange(refreshBadge);
refreshBadge();

const views: Record<Tab, HTMLElement> = { chat: chat.el, camera: camera.el, phrases: phrases.el };
const main = h('main', { class: 'views' }, Object.values(views));

const tabs: { id: Tab; label: string; icon: string }[] = [
  { id: 'chat', label: '對話', icon: 'chat' },
  { id: 'camera', label: '相機', icon: 'camera' },
  { id: 'phrases', label: '常用句', icon: 'book' },
];
const tabButtons = new Map<Tab, HTMLButtonElement>();
const nav = h(
  'nav',
  { class: 'tabbar', role: 'tablist' },
  tabs.map((t) => {
    const b = h(
      'button',
      { class: 'tab', type: 'button', role: 'tab', onClick: () => switchTab(t.id) },
      icon(t.icon, 22),
      h('span', null, t.label),
    );
    tabButtons.set(t.id, b);
    return b;
  }),
);

let currentTab: Tab | null = null;
function switchTab(tab: Tab) {
  if (tab === currentTab) return;
  if (currentTab === 'chat') chat.deactivate();
  if (currentTab === 'camera') camera.deactivate();
  currentTab = tab;
  for (const [id, el] of Object.entries(views)) el.hidden = id !== tab;
  tabButtons.forEach((b, id) => {
    b.classList.toggle('on', id === tab);
    b.setAttribute('aria-selected', String(id === tab));
  });
  if (tab === 'camera') camera.activate();
  history.replaceState(null, '', `#${tab}`);
}

document.getElementById('app')!.append(header, main, nav);
const initial = location.hash.slice(1) as Tab;
switchTab(tabs.some((t) => t.id === initial) ? initial : 'chat');

// 背景時停止相機與收音，省電也避免佔用麥克風
document.addEventListener('visibilitychange', () => {
  if (document.hidden) {
    chat.deactivate();
    camera.deactivate();
  } else if (currentTab === 'camera') {
    camera.activate();
  }
});

// PWA：離線可開啟（只在正式部署、且不是嵌在其他頁面時註冊）
if ('serviceWorker' in navigator && import.meta.env.PROD && window.top === window) {
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('./sw.js').catch(() => {});
  });
}
