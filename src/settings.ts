// 設定面板：API Key、模型、翻譯模式、朗讀。
import { testKey, TranslateError } from './claude';
import { MODELS, getSettings, updateSettings, type ModelId } from './store';
import { speak } from './tts';
import { h, openSheet, toast } from './ui';

export function openSettingsSheet(onClearHistory: () => void) {
  const s = getSettings();

  const keyInput = h('input', {
    type: 'password',
    class: 'field',
    placeholder: 'sk-ant-…',
    autocomplete: 'off',
    autocapitalize: 'off',
    spellcheck: 'false',
    value: s.apiKey,
  }) as HTMLInputElement;
  const keyStatus = h('p', { class: 'muted small' });
  const saveKey = () => {
    const v = keyInput.value.trim();
    if (v !== getSettings().apiKey) updateSettings({ apiKey: v });
  };
  keyInput.addEventListener('change', saveKey);
  const testBtn = h('button', { class: 'pill', type: 'button' }, '測試');
  testBtn.addEventListener('click', async () => {
    saveKey();
    const key = keyInput.value.trim();
    if (!key) {
      keyStatus.textContent = '請先輸入 API Key';
      return;
    }
    testBtn.disabled = true;
    keyStatus.textContent = '測試中…';
    try {
      await testKey(key);
      keyStatus.textContent = '✓ 可以使用';
    } catch (err) {
      keyStatus.textContent = err instanceof TranslateError ? err.message : '測試失敗';
    } finally {
      testBtn.disabled = false;
    }
  });

  const modelSelect = h(
    'select',
    { class: 'field', onChange: () => updateSettings({ model: modelSelect.value as ModelId }) },
    MODELS.map((m) => h('option', { value: m.id, selected: m.id === s.model }, `${m.label}｜${m.desc}`)),
  ) as HTMLSelectElement;

  const segmented = h(
    'div',
    { class: 'segmented', role: 'radiogroup' },
    (
      [
        ['fast', '快速'],
        ['accurate', '精準'],
      ] as const
    ).map(([v, label]) =>
      h(
        'button',
        {
          type: 'button',
          role: 'radio',
          class: s.quality === v ? 'on' : '',
          'aria-checked': String(s.quality === v),
          onClick: (e: MouseEvent) => {
            updateSettings({ quality: v });
            segmented.querySelectorAll('button').forEach((b) => {
              const on = b === e.currentTarget;
              b.classList.toggle('on', on);
              b.setAttribute('aria-checked', String(on));
            });
          },
        },
        label,
      ),
    ),
  );

  const autoSpeak = h('input', {
    type: 'checkbox',
    checked: s.autoSpeak,
    onChange: () => updateSettings({ autoSpeak: autoSpeak.checked }),
  }) as HTMLInputElement;

  const rateLabel = h('span', null, `${s.rate.toFixed(1)}×`);
  const rate = h('input', {
    type: 'range',
    min: '0.6',
    max: '1.4',
    step: '0.1',
    value: String(s.rate),
    onInput: () => {
      updateSettings({ rate: Number(rate.value) });
      rateLabel.textContent = `${Number(rate.value).toFixed(1)}×`;
    },
    onChange: () => speak('ありがとうございます', 'ja'),
  }) as HTMLInputElement;

  const body = h(
    'div',
    { class: 'settings' },
    h(
      'div',
      { class: 'group' },
      h('label', { class: 'label' }, 'Claude API Key'),
      h('div', { class: 'row' }, keyInput, testBtn),
      keyStatus,
      h(
        'p',
        { class: 'muted small' },
        '到 ',
        h('a', { href: 'https://platform.claude.com/settings/keys', target: '_blank', rel: 'noopener' }, 'Claude Console'),
        ' 建立金鑰。金鑰只會存在這支手機，並且只會傳給 api.anthropic.com。建議在 Console 設定每月花費上限。',
      ),
    ),
    h('div', { class: 'group' }, h('label', { class: 'label' }, '翻譯模型'), modelSelect),
    h(
      'div',
      { class: 'group' },
      h('label', { class: 'label' }, '翻譯模式'),
      segmented,
      h('p', { class: 'muted small' }, '快速：回應較快，適合對話。精準：多想一下，適合菜單、說明文字。'),
    ),
    h(
      'div',
      { class: 'group' },
      h('label', { class: 'switch-row' }, h('span', null, '翻譯完自動朗讀'), autoSpeak),
      h('label', { class: 'label' }, '朗讀速度 ', rateLabel),
      rate,
    ),
    h(
      'div',
      { class: 'group' },
      h(
        'button',
        {
          class: 'pill danger',
          type: 'button',
          onClick: () => {
            if (confirm('確定要清除所有對話紀錄嗎？')) {
              onClearHistory();
              toast('已清除對話紀錄');
            }
          },
        },
        '清除對話紀錄',
      ),
    ),
  );

  openSheet('設定', body, saveKey);
}
