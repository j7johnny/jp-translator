// 相機翻譯：拍下菜單 / 招牌 / 說明 → Claude 辨識文字位置並翻譯 → 譯文直接疊在照片上。
import { TranslateError, imageTargetSize, isAbort, translateImage } from './claude';
import { inClaude } from './host';
import type { ImageItem, ImageResult } from './prompts';
import { speak } from './tts';
import { copyText, h, icon, iconButton, langText, openSheet, showBig } from './ui';

interface Shot {
  dataUrl: string;
  base64: string;
  blob: Blob;
  width: number;
  height: number;
}

export function createCamera(openSettings: () => void) {
  let stream: MediaStream | null = null;
  let torchOn = false;
  let active = false;
  let pending: AbortController | null = null;
  let lastShot: Shot | null = null;
  let showTranslation = true;

  // ── 取景畫面 ─────────────────────────────────────────────
  const video = h('video', { class: 'cam-video', playsinline: true, muted: true, autoplay: true }) as HTMLVideoElement;
  video.muted = true;
  const fileInput = h('input', { type: 'file', accept: 'image/*', hidden: true }) as HTMLInputElement;
  const captureInput = h('input', { type: 'file', accept: 'image/*', capture: 'environment', hidden: true }) as HTMLInputElement;
  const torchBtn = iconButton('flash', '手電筒', () => toggleTorch(), 'cam-side');
  torchBtn.hidden = true;
  const shutter = h(
    'button',
    { class: 'shutter', type: 'button', 'aria-label': '拍照翻譯', onClick: () => capture() },
    h('span'),
  );
  const camMsg = h('div', { class: 'cam-msg', hidden: true });
  const liveView = h(
    'div',
    { class: 'cam-live' },
    video,
    h('div', { class: 'cam-hint' }, '對準日文菜單、招牌或說明，按下快門'),
    camMsg,
    h(
      'div',
      { class: 'cam-controls' },
      iconButton('image', '從相簿選照片', () => fileInput.click(), 'cam-side'),
      shutter,
      torchBtn,
    ),
  );

  // ── 結果畫面 ─────────────────────────────────────────────
  const shotImg = h('img', { class: 'shot-img', alt: '拍攝的照片' }) as HTMLImageElement;
  const layer = h('div', { class: 'ovl-layer' });
  const busy = h('div', { class: 'busy', hidden: true });
  const shotBox = h('div', { class: 'shot' }, shotImg, layer, busy);
  const toggleBtn = h('button', { class: 'pill small', type: 'button', onClick: () => setShowTranslation(!showTranslation) });
  const resultBody = h('div', { class: 'result-body' });
  const resultView = h(
    'div',
    { class: 'cam-result', hidden: true },
    h(
      'div',
      { class: 'result-bar' },
      h('button', { class: 'pill small', type: 'button', onClick: () => retake() }, icon('back', 16), '重拍'),
      toggleBtn,
    ),
    h('div', { class: 'result-scroll' }, shotBox, resultBody),
  );

  const el = h('section', { class: 'view view-cam', 'aria-label': '相機翻譯' }, liveView, resultView, fileInput, captureInput);

  function setShowTranslation(v: boolean) {
    showTranslation = v;
    layer.classList.toggle('hidden', !v);
    toggleBtn.replaceChildren(icon('eye', 16), v ? '看原文' : '看譯文');
  }
  setShowTranslation(true);

  // ── 相機控制 ─────────────────────────────────────────────
  async function startCamera() {
    if (stream || !active) return;
    camMsg.hidden = true;
    if (inClaude) {
      // Claude 頁面不能直接開相機：改用系統相機拍照
      showCamFallback('按「拍照」會開啟手機相機，拍好後自動翻譯');
      return;
    }
    if (!navigator.mediaDevices?.getUserMedia) {
      showCamFallback('這個瀏覽器無法直接開啟相機');
      return;
    }
    try {
      const s = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: { ideal: 'environment' }, width: { ideal: 1920 }, height: { ideal: 1080 } },
        audio: false,
      });
      if (!active) {
        s.getTracks().forEach((t) => t.stop());
        return;
      }
      stream = s;
      video.srcObject = s;
      await video.play().catch(() => {});
      const track = s.getVideoTracks()[0];
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      const caps = (track.getCapabilities?.() ?? {}) as any;
      torchBtn.hidden = !caps.torch;
    } catch (err) {
      const name = err instanceof DOMException ? err.name : '';
      showCamFallback(
        name === 'NotAllowedError'
          ? '沒有相機權限。請允許使用相機，或改用下方按鈕拍照'
          : '無法開啟相機，可以改用下方按鈕拍照或選擇照片',
      );
    }
  }

  function showCamFallback(msg: string) {
    camMsg.hidden = false;
    camMsg.replaceChildren(
      h('p', null, msg),
      h('button', { class: 'primary', type: 'button', onClick: () => captureInput.click() }, icon('camera', 18), '拍照'),
      h('button', { class: 'pill', type: 'button', onClick: () => fileInput.click() }, icon('image', 18), '選擇照片'),
    );
  }

  function stopCamera() {
    stream?.getTracks().forEach((t) => t.stop());
    stream = null;
    video.srcObject = null;
    torchOn = false;
    torchBtn.classList.remove('on');
  }

  async function toggleTorch() {
    const track = stream?.getVideoTracks()[0];
    if (!track) return;
    torchOn = !torchOn;
    try {
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      await track.applyConstraints({ advanced: [{ torch: torchOn } as any] });
      torchBtn.classList.toggle('on', torchOn);
    } catch {
      torchOn = false;
    }
  }

  // ── 拍照 / 選照片 ────────────────────────────────────────
  function capture() {
    if (!stream || !video.videoWidth) {
      captureInput.click();
      return;
    }
    process(video, video.videoWidth, video.videoHeight);
  }

  async function loadFile(input: HTMLInputElement) {
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    const url = URL.createObjectURL(file);
    try {
      const img = new Image();
      img.src = url;
      await img.decode();
      process(img, img.naturalWidth, img.naturalHeight);
    } catch {
      showError('無法讀取這張照片，請換一張試試');
    } finally {
      URL.revokeObjectURL(url);
    }
  }
  fileInput.addEventListener('change', () => loadFile(fileInput));
  captureInput.addEventListener('change', () => loadFile(captureInput));

  async function process(src: CanvasImageSource, w: number, hgt: number) {
    // 縮到 Claude 實際處理的大小，回傳的座標才能直接對應
    const [rw, rh] = imageTargetSize(w, hgt);
    const canvas = document.createElement('canvas');
    canvas.width = rw;
    canvas.height = rh;
    canvas.getContext('2d')!.drawImage(src, 0, 0, rw, rh);
    const dataUrl = canvas.toDataURL('image/jpeg', 0.85);
    const base64 = dataUrl.slice(dataUrl.indexOf(',') + 1);
    const bytes = Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
    const blob = new Blob([bytes], { type: 'image/jpeg' });
    lastShot = { dataUrl, base64, blob, width: rw, height: rh };
    stopCamera();
    liveView.hidden = true;
    resultView.hidden = false;
    shotImg.src = dataUrl;
    shotBox.style.aspectRatio = `${rw} / ${rh}`;
    layer.replaceChildren();
    resultBody.replaceChildren();
    analyze(lastShot);
  }

  async function analyze(shot: Shot) {
    pending?.abort();
    const ctrl = new AbortController();
    pending = ctrl;
    const status = h('p', null, '辨識照片中的文字…');
    busy.hidden = false;
    busy.replaceChildren(
      h('div', { class: 'spinner' }),
      status,
      h('button', { class: 'pill small', type: 'button', onClick: () => { ctrl.abort(); retake(); } }, '取消'),
    );
    try {
      const result = await translateImage({
        base64: shot.base64,
        blob: shot.blob,
        width: shot.width,
        height: shot.height,
        signal: ctrl.signal,
        onProgress: (n) => {
          if (n > 0) status.textContent = `翻譯中… 已找到 ${n} 段文字`;
        },
      });
      if (pending !== ctrl) return;
      busy.hidden = true;
      renderResult(result, shot);
    } catch (err) {
      if (isAbort(err) || pending !== ctrl) return;
      busy.hidden = true;
      showError(err instanceof TranslateError ? err.message : '翻譯失敗，請再試一次', err instanceof TranslateError && err.kind === 'auth');
    } finally {
      if (pending === ctrl) pending = null;
    }
  }

  function showError(msg: string, needsKey = false) {
    liveView.hidden = true;
    resultView.hidden = false;
    resultBody.replaceChildren(
      h(
        'div',
        { class: 'card error-card' },
        h('p', null, msg),
        h(
          'div',
          { class: 'row' },
          lastShot ? h('button', { class: 'primary', type: 'button', onClick: () => lastShot && analyze(lastShot) }, '重試') : null,
          needsKey ? h('button', { class: 'pill', type: 'button', onClick: openSettings }, '設定 API Key') : null,
          h('button', { class: 'pill', type: 'button', onClick: () => retake() }, '重拍'),
        ),
      ),
    );
  }

  // ── 顯示結果 ─────────────────────────────────────────────
  let boxes: { el: HTMLElement; item: ImageItem }[] = [];

  function renderResult(result: ImageResult, shot: Shot) {
    boxes = result.items.map((item, i) => {
      const { x1, y1, x2, y2 } = item.box;
      const box = h(
        'button',
        {
          class: 'ovl',
          type: 'button',
          lang: 'zh-Hant-TW',
          style: {
            left: `${(x1 / shot.width) * 100}%`,
            top: `${(y1 / shot.height) * 100}%`,
            width: `${(Math.max(x2 - x1, 1) / shot.width) * 100}%`,
            height: `${(Math.max(y2 - y1, 1) / shot.height) * 100}%`,
          },
          onClick: () => openDetail(item),
        },
        item.translation || item.original,
      );
      box.dataset.index = String(i);
      return { el: box, item };
    });
    layer.replaceChildren(...boxes.map((b) => b.el));
    fitText();

    const summary =
      result.scene || result.summary
        ? h(
            'div',
            { class: 'card summary' },
            result.scene ? h('p', { class: 'scene' }, result.scene) : null,
            result.summary ? h('p', null, result.summary) : null,
          )
        : null;

    const items = result.items.length
      ? h(
          'ol',
          { class: 'item-list' },
          result.items.map((item, i) =>
            h(
              'li',
              null,
              h(
                'button',
                {
                  class: 'item',
                  type: 'button',
                  onClick: () => {
                    highlight(i);
                    openDetail(item);
                  },
                },
                langText('p', item.translation, 'zh', 'item-dst'),
                h(
                  'p',
                  { class: 'item-src' },
                  langText('span', item.original, 'ja'),
                  item.reading ? langText('span', `（${item.reading}）`, 'ja', 'reading') : null,
                ),
                item.note ? langText('p', item.note, 'zh', 'item-note') : null,
              ),
            ),
          ),
        )
      : h('div', { class: 'card' }, h('p', null, '照片裡沒有找到可以翻譯的文字。拍近一點、讓文字清楚再試一次。'));

    resultBody.replaceChildren(...(summary ? [summary, items] : [items]));
  }

  function fitText() {
    if (!lastShot || !boxes.length) return;
    const scale = shotImg.clientWidth / lastShot.width;
    if (!scale) return;
    for (const { el, item } of boxes) {
      const bw = (item.box.x2 - item.box.x1) * scale;
      const bh = (item.box.y2 - item.box.y1) * scale;
      const len = Math.max([...(item.translation || item.original)].length, 1);
      // 中日文字大約是正方形：用面積估計能放下全部文字的字級
      const fs = Math.min(bh * 0.72, Math.sqrt((bw * bh) / len) * 0.85);
      el.style.fontSize = `${Math.max(8, Math.min(fs, 30))}px`;
    }
  }
  new ResizeObserver(fitText).observe(shotImg);

  function highlight(i: number) {
    const b = boxes[i]?.el;
    if (!b) return;
    if (!showTranslation) setShowTranslation(true);
    b.classList.remove('hl');
    void b.offsetWidth;
    b.classList.add('hl');
  }

  function openDetail(item: ImageItem) {
    const body = h(
      'div',
      { class: 'detail' },
      langText('p', item.original, 'ja', 'detail-src'),
      item.reading ? langText('p', item.reading, 'ja', 'reading') : null,
      langText('p', item.translation, 'zh', 'detail-dst'),
      item.note ? langText('p', item.note, 'zh', 'detail-note') : null,
      h(
        'div',
        { class: 'row wrap' },
        h('button', { class: 'pill', type: 'button', onClick: () => speak(item.original, 'ja') }, icon('volume', 18), '唸日文'),
        h('button', { class: 'pill', type: 'button', onClick: () => speak(item.translation, 'zh') }, icon('volume', 18), '唸中文'),
        h(
          'button',
          { class: 'pill', type: 'button', onClick: () => showBig(item.original, 'ja', { text: item.translation, lang: 'zh' }) },
          icon('expand', 18),
          '放大給店員看',
        ),
        h('button', { class: 'pill', type: 'button', onClick: () => copyText(`${item.original}\n${item.translation}`) }, icon('copy', 18), '複製'),
      ),
    );
    openSheet('文字內容', body);
  }

  function retake() {
    pending?.abort();
    pending = null;
    busy.hidden = true;
    resultView.hidden = true;
    liveView.hidden = false;
    startCamera();
  }

  return {
    el,
    activate() {
      active = true;
      if (!liveView.hidden) startCamera();
    },
    deactivate() {
      active = false;
      stopCamera();
    },
  };
}
