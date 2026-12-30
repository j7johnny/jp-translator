# 線上模型清單

App 要下載模型時，會先讀這裡的 `models.json`，拿到**現在推薦哪些模型、去哪裡下載**。改這個檔案就好，不用發新版 App。

- App 讀的網址：<https://j7johnny.github.io/rice-ball-translator/models.json>（讀不到時改讀 `main` 分支上的同一個檔案）
- 給人看的網頁：<https://j7johnny.github.io/rice-ball-translator/>（每個模型的 Hugging Face 頁面、下載連結、大小、SHA-256，全部從 `models.json` 自動產生，不用另外改）
- 網頁上的「推論方式」：引擎、硬體、參數從 `models.json` 和 `inference.json` 產生。`inference.json` 裡的提示詞和預設參數來自 App 的程式碼，改了程式碼之後 `InferencePageTest` 會提醒要更新；語音模型的做法（`asr`）是手寫的

第一次要先打開 GitHub Pages：repo 的 **Settings → Pages → Build and deployment → Source** 選 **GitHub Actions**。

## 怎麼改

直接在 GitHub 網站上編輯 `site/models.json`，存到 `main`。接下來是自動的（`.github/workflows/catalog.yml`）：

1. 補上檔案大小、sha256，網址固定在現在的版本，`revision` 和 `updated` 往後推。
2. 檢查有沒有寫錯、每個下載點還在不在。有錯就停下來，**App 讀到的還是上一版**。
3. 發佈到 GitHub Pages。

### 換推薦的模型

改 `packs`。三種組合是 `LIGHT`（輕量）、`STANDARD`（標準）、`MANGA`（漫畫・動漫）；`default` 是全部功能共用，某個功能要不一樣才另外寫：

```json
"STANDARD": {
  "default": { "LLM": "hy-mt3-1.8b", "ASR_JA": "haas-ja-v1.5", "ASR_ZH": "sensevoice", "OCR": "pp-ocrv6-manga" },
  "LIVE_SUBTITLE": { "LLM": "plamo-3-translate-0.8b" }
}
```

| 種類 | | 功能 | |
|---|---|---|---|
| `LLM` | 翻譯 | `CONVERSATION` | 翻譯頁 |
| `LLM_REVERSE` | 翻譯模型只會日翻中時，中翻日用的 | `CAMERA`、`SCREEN` | 相機、螢幕 |
| `ASR_JA`、`ASR_ZH` | 日文、中文語音辨識 | `LIVE_SUBTITLE` | 即時字幕 |
| `OCR` | 文字辨識 | `VIDEO_SUBTITLE` | 影片轉字幕 |

`note` 寫一句這次為什麼換，專業模式的使用者會看到。

### 新增一個模型

在 `models` 加一段，檔案只要寫 `path` 和 `url`，大小和 sha256 會自動補：

```json
{
  "id": "new-model-2b",
  "kind": "LLM",
  "name": "New Model 2B（翻譯專用）",
  "publisher": "哪個國家 哪家公司",
  "released": "2027 年 1 月",
  "tagline": "一句話的特點",
  "description": "適合什麼、實測的優缺點、授權要注意的事。",
  "prompt": "CHAT",
  "files": [
    { "path": "new-model-2b-q4_k_m.gguf", "url": "https://huggingface.co/作者/專案/resolve/main/new-model-2b-q4_k_m.gguf" }
  ]
}
```

- 翻譯模型（`LLM`）一定是 GGUF。`prompt` 是提示格式：一般聊天模型用 `CHAT`；`HY_MT`、`HY_MT3`、`PLAMO`、`INDEX_TRANSLATE`、`TRANSLATE_GEMMA`、`GALTRANSL`、`SAKURA` 是各家翻譯模型的。
- 語音辨識（`ASR`）的 `asr` 是模型架構，檔名要和同架構的其他模型一樣，照抄一個現有的來改最快。
- `order` 是自動挑選時的先後順序。沒排進去的排最後。
- `phone` 是手機上實測的秒數，例如 `{ "CPU": 0.54, "NPU": 0.37 }`。**寫了 `NPU` 代表在 NPU 上測過可以跑**，沒測過不要寫。
- 要新版 App 才能用的模型，加 `"minApp": 版本編號`（`app/build.gradle.kts` 的 `versionCode`）。

### 注意

- **模型出了新版本，要用新的 `id`**，不能直接換掉舊的檔案。已經下載的人手機裡是舊檔案，檢查時會擋下來。
- 拿掉一個模型，已經下載的人還是能繼續用，只是別人看不到了。模型有問題、不希望任何人再用，才寫 `"retired": true`。
- 全新的模型架構（App 裡的 llama.cpp、sherpa-onnx 還不支援的）要更新 App 才能用，改清單沒有用。
- 上線之前最好自己先下載跑過一次：檢查只看得出檔案在不在，看不出翻得好不好。

## App 怎麼用這份清單

- 只在打開「下載內容」、模型庫、第一次使用的導引，或缺模型、要開始下載時才連線；平常不連。只是讀一個檔案，不會送出任何使用者的資料。
- 推薦換了，已經下載舊模型的人會看到「有更好的推薦」，按「更新」才會換；沒按就照舊。
- 連不上就用上次讀到的，從來沒讀到過就用 App 內建的。

## 在電腦上檢查

```sh
git show origin/main:site/models.json > /tmp/old.json
scripts/catalog.py fill  --base /tmp/old.json
scripts/catalog.py check --base /tmp/old.json --online
```
