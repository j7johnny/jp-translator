// 偵測是否在 Claude 的 artifact 頁面裡執行。
// 在 Claude 裡：翻譯改用檢視者自己的 Claude 帳號（sample），語音輸入改用 Claude 的聽寫（dictation），
// 不需要 API Key；但頁面不能直接開相機和麥克風，只能用拍照 / 選照片。

/* eslint-disable @typescript-eslint/no-explicit-any */
export type SampleFn = any;
export type Dictation = any;

const runtime = (globalThis as any).claude;

/** 是否在 Claude 的檢視器裡（window.claude 在頁面腳本執行前就存在） */
export const inClaude = typeof runtime?.use === 'function';

let sample: SampleFn | null = null;
let dictation: Dictation | null = null;

export const sampleReady: Promise<SampleFn | null> = inClaude
  ? Promise.resolve(runtime.use('sample'))
      .then((s: SampleFn | null) => (sample = s))
      .catch(() => null)
  : Promise.resolve(null);

export const dictationReady: Promise<Dictation | null> = inClaude
  ? Promise.resolve(runtime.use('dictation'))
      .then((d: Dictation | null) => (dictation = d))
      .catch(() => null)
  : Promise.resolve(null);

export const getSample = () => sample;
export const getDictation = () => dictation;
