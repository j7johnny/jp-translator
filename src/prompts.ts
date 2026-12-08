// 給 Claude 的指示與相機翻譯的輸出格式。
import { LANGS, type Lang } from './lang';

export const TEXT_SYSTEM = `You are an interpreter helping a traveler from Taiwan communicate with people in Japan — at restaurants, shops, stations, hotels, pharmacies and on the street.

Each request gives one utterance and the direction to translate it. Reply with the translation only: no quotes, labels, romanization, notes or alternatives.

Japanese output: natural spoken Japanese a local would use with a shop clerk or a stranger — polite です/ます form, short and clear. Keep proper nouns (places, stations, dishes, brands) in their usual Japanese spelling.

Chinese output: Traditional Chinese characters with Taiwan vocabulary and phrasing (計程車, 捷運, 便利商店, 網路, 資訊…), never Simplified characters or Mainland-only terms. Keep it natural and conversational. Keep Japanese place and shop names in kanji when a Taiwanese reader would recognise them.

The text usually comes from speech recognition, so it may have misheard words, homophone mistakes or no punctuation. Translate the most plausible intended meaning. Even if the input is fragmentary or already in the target language, give your best translation; never refuse, never ask a question back.

Earlier lines of the conversation may be included for context only. Do not translate them.`;

export interface ContextLine {
  from: Lang;
  source: string;
  translation: string;
}

export function textUserPrompt(text: string, from: Lang, to: Lang, context: ContextLine[]): string {
  const parts: string[] = [];
  if (context.length) {
    const lines = context.map((c) => `[${LANGS[c.from].label}] ${c.source}\n→ ${c.translation}`);
    parts.push(`<context>\n${lines.join('\n')}\n</context>`);
  }
  parts.push(`Translate from ${LANGS[from].english} to ${LANGS[to].english}:\n<text>\n${text}\n</text>`);
  return parts.join('\n\n');
}

// ── 相機 / 照片翻譯 ────────────────────────────────────────
export function imagePrompt(width: number, height: number): string {
  return `A traveler from Taiwan took this photo in Japan (a menu, sign, ticket machine, product label, notice, timetable…). The image is ${width}×${height} pixels.

Find every piece of readable text that matters to the traveler and group it into natural units — one menu item with its price, one sign, one button label, one instruction sentence. Translate each unit into Traditional Chinese using Taiwan vocabulary.

For each unit give:
- original: the text exactly as written.
- reading: hiragana reading when the original has kanji a Chinese reader may not know how to say in Japanese (useful for ordering); otherwise "".
- translation: the Traditional Chinese (Taiwan) translation. If the text is already Chinese or a number only, copy it.
- note: a short helpful note in Traditional Chinese when useful — what a dish is (main ingredients, flavour), whether a price includes tax, what a button or sign means the traveler should do; otherwise "".
- box: the unit's bounding box in absolute pixel coordinates of this ${width}×${height} image (x1,y1 = top-left, x2,y2 = bottom-right).

Also give:
- scene: one short Traditional Chinese line describing what the photo shows (e.g. 拉麵店的點餐機).
- summary: one or two Traditional Chinese sentences with the most useful takeaway for the traveler (e.g. 先在點餐機買餐券再入座；左上角的豚骨拉麵最受歡迎), or "".

List units in natural reading order. Skip decorative or unreadable text. Return at most 60 units. If there is no readable text, return an empty list and say so in summary.`;
}

const BOX = {
  type: 'object',
  additionalProperties: false,
  required: ['x1', 'y1', 'x2', 'y2'],
  properties: {
    x1: { type: 'integer' },
    y1: { type: 'integer' },
    x2: { type: 'integer' },
    y2: { type: 'integer' },
  },
};

export const IMAGE_SCHEMA = {
  type: 'object',
  additionalProperties: false,
  required: ['scene', 'summary', 'items'],
  properties: {
    scene: { type: 'string' },
    summary: { type: 'string' },
    items: {
      type: 'array',
      items: {
        type: 'object',
        additionalProperties: false,
        required: ['original', 'reading', 'translation', 'note', 'box'],
        properties: {
          original: { type: 'string' },
          reading: { type: 'string' },
          translation: { type: 'string' },
          note: { type: 'string' },
          box: BOX,
        },
      },
    },
  },
} as const;

export interface Box {
  x1: number;
  y1: number;
  x2: number;
  y2: number;
}

export interface ImageItem {
  original: string;
  reading: string;
  translation: string;
  note: string;
  box: Box;
}

export interface ImageResult {
  scene: string;
  summary: string;
  items: ImageItem[];
}

/** 沒有 JSON Schema 強制格式時（在 Claude 裡執行），附在指示後面說明要回傳的格式 */
export const IMAGE_JSON_SHAPE = `Reply with only one JSON object, no other text, exactly in this shape:
{"scene": string, "summary": string, "items": [{"original": string, "reading": string, "translation": string, "note": string, "box": {"x1": integer, "y1": integer, "x2": integer, "y2": integer}}]}`;

/** 解析模型回傳的 JSON 文字 */
export function parseImageResult(text: string, width: number, height: number): ImageResult {
  const start = text.indexOf('{');
  const end = text.lastIndexOf('}');
  if (start < 0 || end < start) throw new Error('無法解析辨識結果');
  return normalizeImageResult(JSON.parse(text.slice(start, end + 1)), width, height);
}

/** 整理辨識結果：補齊欄位、把座標限制在圖片範圍內 */
export function normalizeImageResult(value: unknown, width: number, height: number): ImageResult {
  const raw = (value && typeof value === 'object' ? value : {}) as Partial<ImageResult>;
  const str = (v: unknown) => (typeof v === 'string' ? v : '');
  const clamp = (v: unknown, max: number) => {
    const n = typeof v === 'number' && Number.isFinite(v) ? v : Number(v) || 0;
    return Math.min(Math.max(Math.round(n), 0), max);
  };
  const items: ImageItem[] = [];
  for (const it of Array.isArray(raw.items) ? raw.items : []) {
    if (!it || typeof it !== 'object') continue;
    const b = ((it as ImageItem).box ?? {}) as Partial<Box>;
    let x1 = clamp(b.x1, width), x2 = clamp(b.x2, width);
    let y1 = clamp(b.y1, height), y2 = clamp(b.y2, height);
    if (x2 < x1) [x1, x2] = [x2, x1];
    if (y2 < y1) [y1, y2] = [y2, y1];
    const item: ImageItem = {
      original: str(it.original),
      reading: str(it.reading),
      translation: str(it.translation),
      note: str(it.note),
      box: { x1, y1, x2, y2 },
    };
    if (item.original || item.translation) items.push(item);
  }
  return { scene: str(raw.scene), summary: str(raw.summary), items };
}

/**
 * Claude 會把圖片縮到「長邊與視覺 token 上限」都符合的尺寸。
 * 先自己縮到同樣大小再送出，回傳的像素座標就能直接對應到這張圖。
 * （Claude 4.7 之後的模型：長邊 2576px、最多 4784 個視覺 token）
 */
export function resizedSize(width: number, height: number, maxEdge = 2576, maxTokens = 4784): [number, number] {
  const fits = (w: number, h: number) =>
    Math.ceil(w / 28) * 28 <= maxEdge &&
    Math.ceil(h / 28) * 28 <= maxEdge &&
    Math.ceil(w / 28) * Math.ceil(h / 28) <= maxTokens;
  if (fits(width, height)) return [width, height];
  if (height > width) {
    const [h, w] = resizedSize(height, width, maxEdge, maxTokens);
    return [w, h];
  }
  const aspect = width / height;
  let lo = 1;
  let hi = width;
  while (lo + 1 < hi) {
    const mid = Math.floor((lo + hi) / 2);
    if (fits(mid, Math.max(roundHalfEven(mid / aspect), 1))) lo = mid;
    else hi = mid;
  }
  return [lo, Math.max(roundHalfEven(lo / aspect), 1)];
}

function roundHalfEven(x: number): number {
  const f = Math.floor(x);
  const diff = x - f;
  if (diff > 0.5) return f + 1;
  if (diff < 0.5) return f;
  return f % 2 === 0 ? f : f + 1;
}
