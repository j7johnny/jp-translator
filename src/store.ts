// 本機儲存：設定、對話紀錄、收藏。全部只存在這支手機的 localStorage。
import type { Lang } from './lang';

export type ModelId = 'claude-opus-5-5' | 'claude-sonnet-5-5' | 'claude-haiku-5-5';

export const MODELS: { id: ModelId; label: string; desc: string }[] = [
  { id: 'claude-opus-5-5', label: 'Claude Opus 5.5', desc: '翻譯品質最好（預設）' },
  { id: 'claude-sonnet-5-5', label: 'Claude Sonnet 5.5', desc: '速度與品質平衡' },
  { id: 'claude-haiku-5-5', label: 'Claude Haiku 5.5', desc: '最快、最便宜' },
];

export interface Settings {
  apiKey: string;
  model: ModelId;
  /** fast = effort low；accurate = effort medium */
  quality: 'fast' | 'accurate';
  autoSpeak: boolean;
  rate: number;
}

const DEFAULTS: Settings = {
  apiKey: '',
  model: 'claude-opus-5-5',
  quality: 'fast',
  autoSpeak: true,
  rate: 1,
};

const K_SETTINGS = 'jpt.settings.v1';
const K_HISTORY = 'jpt.history.v1';
const K_FAVS = 'jpt.favs.v1';
const MAX_HISTORY = 200;

function readJSON<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key);
    return raw ? (JSON.parse(raw) as T) : fallback;
  } catch {
    return fallback;
  }
}

function writeJSON(key: string, value: unknown) {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch {
    /* 空間滿了或無痕模式：忽略 */
  }
}

let settings: Settings = { ...DEFAULTS, ...readJSON<Partial<Settings>>(K_SETTINGS, {}) };
if (!MODELS.some((m) => m.id === settings.model)) settings.model = DEFAULTS.model;

const listeners = new Set<(s: Settings) => void>();

export function getSettings(): Settings {
  return settings;
}

export function updateSettings(patch: Partial<Settings>) {
  settings = { ...settings, ...patch };
  writeJSON(K_SETTINGS, settings);
  listeners.forEach((fn) => fn(settings));
}

export function onSettingsChange(fn: (s: Settings) => void) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

// ── 對話紀錄 ──────────────────────────────────────────────
export interface Entry {
  id: string;
  from: Lang;
  source: string;
  translation: string;
  status: 'translating' | 'done' | 'error';
  error?: string;
  ts: number;
}

export function loadHistory(): Entry[] {
  return readJSON<Entry[]>(K_HISTORY, []).filter((e) => e.status === 'done');
}

export function saveHistory(entries: Entry[]) {
  writeJSON(
    K_HISTORY,
    entries.filter((e) => e.status === 'done').slice(-MAX_HISTORY),
  );
}

// ── 收藏 ─────────────────────────────────────────────────
export interface Fav {
  id: string;
  zh: string;
  ja: string;
}

export function loadFavs(): Fav[] {
  return readJSON<Fav[]>(K_FAVS, []);
}

export function saveFavs(favs: Fav[]) {
  writeJSON(K_FAVS, favs);
}

export function uid() {
  return Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
}
