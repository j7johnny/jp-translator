# 推論探測的測試計畫

探測 App（`probe/`，第五版起）在設定了 GitHub 權杖、勾了「照 GitHub 上的測試計畫跑」時，
會從 `claude/zealous-johnson-negk4u` 分支讀 `plan.json`：開始時套用 `options`，之後**每一項開始前重讀**，
所以改了 `only`／`skip`／`params` 不用重開 App。這個資料夾不在 `probe/` 底下，改它不會觸發 APK 建置。

```json
{
  "note": "這一輪的說明（會貼到結果 issue）",
  "options": { "quick": true, "reps": 3, "sustained": false },
  "only": ["npu-*", "asr-htp-fp32"],
  "skip": ["cpu-Q4_K_M"],
  "params": { "npu-Q4_0": { "reps": 5, "maxTokens": 128 } }
}
```

- `options`：覆寫畫面上的設定，欄位名稱同 `Options`（`Runner.kt`）：`sys diag gpuInfo cpuBench kleidi gpuBench geniex big geniexHub asr asrFix systemAi translate translateLarge qnn sustained top quick`
  （true/false）、`pp tg reps cooldown maxThreads minutes npuMinutes rest subMinutes subInterval`（整數）。只在開始時套用。
- `only`／`skip`：項目代號，可以用 `*` 結尾當萬用字元。`only` 空的＝全部。
- `params`：個別項目送給子行程的參數（整數、小數、布林、字串、整數陣列），例如 llama-bench 的
  `cfgThreads`、`cfgPoll`、`cfgPin`、`cfgPrio`（四個陣列要一樣長）。

## 項目代號

| 代號 | 項目 |
|---|---|
| `sys` | CPU、記憶體、電源資訊 |
| `diag-main` `diag-svc` `diag-top` | 核心使用權診斷 |
| `opencl-info` `vulkan-info` | GPU 資訊 |
| `download` | 模型下載（不能略過，已下載的不會重抓） |
| `cpu-Q4_0` `cpu-Q4_K_M` | llama.cpp CPU 掃描 |
| `kleidi-Q4_0` `kleidi-4b` | KleidiAI 版 CPU |
| `gpu-opencl-Q4_0` … `gpu-vulkan-Q4_K_M` | GPU 後端 |
| `geniex-info` | GenieX SDK 與 AI Hub 模型清單 |
| `npu-Q4_0` `npu-Q4_0-svc` `npu-Q4_K_M` `npu-4b` | GenieX llama.cpp NPU（`-svc`＝不是 top-app 的對照） |
| `hub-pull-Qwen3-1.7B` `hub-Qwen3-1.7B` `hub-pull-Qwen3-4B` `hub-Qwen3-4B` | AI Hub 預編譯模型（QAIRT） |
| `asr-sherpa` `ort-info` `asr-int8-cpu` `asr-fp32-cpu` `asr-htp-fp16` `asr-htp-fp32` `asr-gpu` | SenseVoice |
| `asr-ln-cpu` `asr-ln-htp` `asr-ln-gpu` `asr-scaled-cpu` `asr-scaled-htp` `asr-scaled-gpu` | SenseVoice 修正版（0.7.0） |
| `vendor-ai` `android-asr` `mlkit-asr` `mlkit-speech-translate` `mlkit-prompt` | 手機內建的 AI（0.8.0） |
| `power-idle` | 耗電基準：閒置 20 秒（0.9.0） |
| `tr-cpu-<模型>` `tr-npu-<模型>` | 翻譯 16 句：正式版模型在 CPU（探測 App 的 llama.cpp＝正式版引擎）／GenieX NPU；模型代號 `hymt3` `plamo08` `plamo2` `index2` `qwen3`（4B：`tgemma4` `galtransl4`）（0.9.0） |
| `tr-qairt-Qwen3-1.7B` `tr-qairt-Qwen3-4B` | 翻譯 16 句：AI Hub 預編譯模型（QAIRT NPU）（0.9.0） |
| `tr-mlkit` `tr-android` | 翻譯 16 句：經典版 ML Kit 翻譯、Android 系統的裝置上翻譯（0.9.0） |
| `sub-cpu` `sub-npu` `sub-qairt` | 字幕模擬：每幾秒翻一句、連續幾分鐘（0.9.0） |
| `qnn` | QNN HTP 後端載入 |
| `s-cpu` `s-cpu-adpf` `s-kleidi` `s-kleidi-adpf` `s-sus` `s-npu` `s-qairt` | 連續測試 |

## 指令

在結果 issue（#1）或草稿 PR（#2）留言，開頭是 `/probe`，只接受 repo 擁有者的帳號，App 每 30 秒讀一次：
`status`、`stop`、`skip [代號…]`、`unskip 代號…`、`pause`、`resume`、`reload`、`rerun 代號…`、`try 代號 參數=值 …`、`run 代號…`、`info …`、`live on|off`、`start`、`help`（0.6.0 起有 try／run／info）。
