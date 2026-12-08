// 呼叫 Claude API：文字翻譯（串流）與照片文字辨識＋翻譯（結構化輸出）。
import Anthropic from '@anthropic-ai/sdk';
import type { Lang } from './lang';
import { getSample, inClaude, sampleReady } from './host';
import {
  IMAGE_JSON_SHAPE,
  IMAGE_SCHEMA,
  TEXT_SYSTEM,
  imagePrompt,
  normalizeImageResult,
  parseImageResult,
  resizedSize,
  textUserPrompt,
  type ContextLine,
  type ImageResult,
} from './prompts';
import { getSettings, type ModelId, type Settings } from './store';

let client: Anthropic | null = null;
let clientKey = '';

function getClient(s: Settings): Anthropic {
  if (!s.apiKey) throw new TranslateError('auth', '請先到「設定」輸入 Claude API Key');
  if (!client || clientKey !== s.apiKey) {
    // 個人自用的 App：金鑰只存在這支手機，直接從瀏覽器呼叫 api.anthropic.com
    client = new Anthropic({ apiKey: s.apiKey, dangerouslyAllowBrowser: true, maxRetries: 2 });
    clientKey = s.apiKey;
  }
  return client;
}

/**
 * 被安全分類器擋下時，由伺服器自動改用建議的備援模型重跑（Opus / Sonnet 5.5 支援）。
 * Haiku 5.5 沒有伺服器端備援，所以不帶這個參數。
 */
function fallbackParams(model: ModelId) {
  if (model === 'claude-haiku-5-5') return {};
  return { betas: ['server-side-fallback-2026-07-01'], fallbacks: 'default' as const };
}

const effortOf = (s: Settings) => (s.quality === 'accurate' ? 'medium' : 'low');

export type ErrorKind = 'auth' | 'rate' | 'network' | 'refusal' | 'billing' | 'other';

export class TranslateError extends Error {
  constructor(public kind: ErrorKind, message: string) {
    super(message);
  }
}

function toTranslateError(err: unknown): unknown {
  if (err instanceof TranslateError) return err;
  if (err instanceof Anthropic.APIUserAbortError) return err;
  if (err instanceof Anthropic.AuthenticationError) return new TranslateError('auth', 'API Key 無效，請到「設定」重新輸入');
  if (err instanceof Anthropic.PermissionDeniedError) return new TranslateError('auth', '這把 API Key 沒有使用此模型的權限');
  if (err instanceof Anthropic.PaymentRequiredError) return new TranslateError('billing', 'API 帳戶額度不足，請到 Claude Console 儲值');
  if (err instanceof Anthropic.RateLimitError) return new TranslateError('rate', '請求太頻繁，請稍等幾秒再試');
  if (err instanceof Anthropic.BadRequestError) {
    const msg = err.message || '';
    if (/credit|balance|billing/i.test(msg)) return new TranslateError('billing', 'API 帳戶額度不足，請到 Claude Console 儲值');
    return new TranslateError('other', `請求被拒絕：${msg}`);
  }
  if (err instanceof Anthropic.APIConnectionError) return new TranslateError('network', '網路連線失敗，請確認手機有網路');
  if (err instanceof Anthropic.APIError) {
    if (err.status === 529 || (err.status ?? 0) >= 500) return new TranslateError('rate', 'Claude 服務暫時忙碌，請再試一次');
    return new TranslateError('other', `翻譯失敗（${err.status ?? '?'}）`);
  }
  return new TranslateError('other', err instanceof Error ? err.message : String(err));
}

export interface TextRequest {
  text: string;
  from: Lang;
  to: Lang;
  context: ContextLine[];
  onText?: (soFar: string) => void;
  signal?: AbortSignal;
}

export async function translateText(req: TextRequest): Promise<string> {
  if (inClaude) return translateTextInClaude(req);
  const s = getSettings();
  try {
    const stream = getClient(s).beta.messages.stream(
      {
        model: s.model,
        max_tokens: 8000,
        system: TEXT_SYSTEM,
        output_config: { effort: effortOf(s) },
        messages: [{ role: 'user', content: textUserPrompt(req.text, req.from, req.to, req.context) }],
        ...fallbackParams(s.model),
      },
      { signal: req.signal },
    );
    let acc = '';
    stream.on('text', (delta) => {
      acc += delta;
      req.onText?.(acc);
    });
    const msg = await stream.finalMessage();
    if (msg.stop_reason === 'refusal') throw new TranslateError('refusal', '這段內容無法翻譯');
    const out = msg.content
      .flatMap((b) => (b.type === 'text' ? [b.text] : []))
      .join('')
      .trim();
    if (!out) throw new TranslateError('other', '沒有收到翻譯結果，請再試一次');
    return out;
  } catch (err) {
    throw toTranslateError(err);
  }
}

export interface ImageRequest {
  /** 已縮放到 width×height 的 JPEG（base64，不含 data: 前綴） */
  base64: string;
  blob: Blob;
  width: number;
  height: number;
  /** 串流中目前已辨識出的文字段數，用來顯示進度 */
  onProgress?: (found: number) => void;
  signal?: AbortSignal;
}

/** 照片要先縮到的尺寸：讓 Claude 不再縮放，回傳座標才能直接對應 */
export function imageTargetSize(width: number, height: number): [number, number] {
  if (inClaude) {
    // Claude 頁面會把圖片縮到約 1.2 百萬像素，先自己縮到這個範圍內
    const k = Math.min(1, Math.sqrt(1_150_000 / (width * height)));
    return resizedSize(Math.max(1, Math.round(width * k)), Math.max(1, Math.round(height * k)));
  }
  return resizedSize(width, height);
}

export async function translateImage(req: ImageRequest): Promise<ImageResult> {
  if (inClaude) return translateImageInClaude(req);
  const s = getSettings();
  try {
    const stream = getClient(s).beta.messages.stream(
      {
        model: s.model,
        max_tokens: 32000,
        output_config: { effort: effortOf(s), format: { type: 'json_schema', schema: IMAGE_SCHEMA } },
        messages: [
          {
            role: 'user',
            content: [
              { type: 'image', source: { type: 'base64', media_type: 'image/jpeg', data: req.base64 } },
              { type: 'text', text: imagePrompt(req.width, req.height) },
            ],
          },
        ],
        ...fallbackParams(s.model),
      },
      { signal: req.signal },
    );
    let acc = '';
    stream.on('text', (delta) => {
      acc += delta;
      req.onProgress?.((acc.match(/"original"/g) ?? []).length);
    });
    const msg = await stream.finalMessage();
    if (msg.stop_reason === 'refusal') throw new TranslateError('refusal', '這張照片無法翻譯');
    if (msg.stop_reason === 'max_tokens') throw new TranslateError('other', '照片裡的文字太多，請拍近一點、分區拍攝');
    const text = msg.content.flatMap((b) => (b.type === 'text' ? [b.text] : [])).join('');
    return parseImageResult(text, req.width, req.height);
  } catch (err) {
    throw toTranslateError(err);
  }
}

/** 設定頁的「測試金鑰」：送一個極短的請求 */
export async function testKey(apiKey: string): Promise<void> {
  const s = { ...getSettings(), apiKey };
  try {
    await getClient(s).messages.create({
      model: s.model,
      max_tokens: 64,
      output_config: { effort: 'low' },
      messages: [{ role: 'user', content: 'Reply with: OK' }],
    });
  } catch (err) {
    throw toTranslateError(err);
  }
}

export const isAbort = (err: unknown) => err instanceof Anthropic.APIUserAbortError || err instanceof AbortedError;

// ── 在 Claude 裡執行：使用檢視者自己的 Claude 帳號，不需要 API Key ─────────────
class AbortedError extends Error {}

// eslint-disable-next-line @typescript-eslint/no-explicit-any
function fromSampleError(err: any): Error {
  const code = err && typeof err === 'object' ? String(err.code ?? '') : '';
  switch (code) {
    case 'cancelled':
      return new AbortedError('cancelled');
    case 'not_granted':
    case 'sampling_disabled':
    case 'not_declared':
    case 'capability_disabled':
    case 'capability_removed':
      return new TranslateError('auth', '這個頁面沒有被允許使用 Claude，請重新整理後按「允許」');
    case 'session_expired':
      return new TranslateError('auth', '請重新登入 Claude');
    case 'rate_limited':
      return new TranslateError('rate', err.reason === 'usage_limit' ? '已達 Claude 使用上限，請稍後再試' : '請求太頻繁，請稍等幾秒再試');
    case 'refused':
      return new TranslateError('refusal', '這段內容無法翻譯');
    case 'images_unavailable':
    case 'image_rejected':
      return new TranslateError('other', '這張照片無法送出，請換一張試試');
    case 'invalid_json':
      return new TranslateError('other', '辨識結果格式有誤，請再試一次');
    case 'prompt_too_large':
      return new TranslateError('other', '內容太長，請分段翻譯');
    default:
      return new TranslateError('other', '翻譯失敗，請再試一次');
  }
}

async function requireSample() {
  const sample = getSample() ?? (await sampleReady);
  if (!sample) throw new TranslateError('auth', '這個環境無法使用 Claude 翻譯');
  return sample;
}

async function translateTextInClaude(req: TextRequest): Promise<string> {
  const sample = await requireSample();
  const s = getSettings();
  try {
    const { text } = await sample(`${TEXT_SYSTEM}\n\n${textUserPrompt(req.text, req.from, req.to, req.context)}`, {
      modelTier: s.quality === 'accurate' ? 'default' : 'quick',
      signal: req.signal,
      onText: ({ text }: { text: string }) => req.onText?.(text),
    });
    const out = String(text).trim();
    if (!out) throw new TranslateError('other', '沒有收到翻譯結果，請再試一次');
    return out;
  } catch (err) {
    if (err instanceof TranslateError) throw err;
    throw fromSampleError(err);
  }
}

async function translateImageInClaude(req: ImageRequest): Promise<ImageResult> {
  const sample = await requireSample();
  const s = getSettings();
  try {
    const value = await sample.json(`${imagePrompt(req.width, req.height)}\n\n${IMAGE_JSON_SHAPE}`, {
      images: [req.blob],
      modelTier: s.quality === 'accurate' ? 'complex' : 'default',
      signal: req.signal,
      onText: ({ text }: { text: string }) => req.onProgress?.((text.match(/"original"/g) ?? []).length),
    });
    return normalizeImageResult(value, req.width, req.height);
  } catch (err) {
    if (err instanceof TranslateError) throw err;
    throw fromSampleError(err);
  }
}
