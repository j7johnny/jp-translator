# 旅日翻譯：日文 ↔ 繁體中文即時翻譯 App

給台灣旅客在日本用的翻譯 App。它是一個 **PWA（網頁 App）**：iPhone 和 Android 用瀏覽器開啟後「加入主畫面」，就能像一般 App 一樣使用，不需要上架 App Store。

> **ROG Phone 9 原生版在 [`android/`](android/README.md)**：本地 AI 模型優先（沒網路也能翻）、Claude 雲端備援，並多了「手機播放影音時浮出中文字幕」和「相機即時翻譯」。在 Android 上建議用原生版；這個 PWA 版適合 iPhone 或其他手機。

## 功能

| 分頁 | 用途 |
|---|---|
| **對話** | 點「說中文」或「日本語で話す」開始說話，畫面即時顯示辨識到的文字。說完後自動翻譯，譯文逐字出現並自動朗讀。也可以打字輸入。 |
| **相機** | 對準菜單、招牌、點餐機或說明文字拍照（也可從相簿選照片）。譯文會直接蓋在照片上原文的位置，下方列出每一項的原文、讀音（平假名）、中文和補充說明，例如這道菜是什麼、有沒有含稅。 |
| **常用句** | 內建約 40 句旅遊常用句（基本、餐廳、購物、交通、住宿、緊急），**不用網路也能用**。對話中的譯文按 ☆ 可以收藏到這裡。 |

其他：
- 每則譯文都能 **放大顯示** 給對方看，也能「翻轉 180°」給坐在對面的人看。
- 翻譯時會參考前幾句對話，代名詞和省略的主詞翻得比較準。
- 中文一律用 **台灣用語、繁體字**；日文用有禮貌的です／ます體。
- 支援深色模式；對話紀錄只存在手機裡。

## 運作方式

| 功能 | 使用的技術 | 需要網路 |
|---|---|---|
| 語音辨識 | 手機瀏覽器內建 Web Speech API（ja-JP / zh-TW） | 需要（Android Chrome 和 iPhone 會把聲音送到 Google 或 Apple 辨識） |
| 翻譯、照片文字辨識 | Claude API（預設 Claude Opus 5.5） | 需要 |
| 朗讀 | 手機內建語音（speechSynthesis） | 不需要 |
| 常用句、App 本身 | Service Worker 離線快取 | 第一次開啟後就不需要 |

相機翻譯用 Claude 的視覺能力，一次完成「找出文字位置、辨識日文、翻譯、補充說明」，直書、手寫、斜拍的菜單也看得懂。照片會先縮到 Claude 實際處理的尺寸再送出，回傳的座標可以直接對到照片上。

## 開始使用

### 1. 取得 Claude API Key

1. 到 [Claude Console](https://platform.claude.com/) 註冊，並儲值少量額度（這和 claude.ai 的訂閱是分開的帳號）。
2. 在 **Settings › API Keys** 建立一把金鑰。
3. 建議在 **Settings › Limits** 設定每月花費上限，金鑰萬一外流也有上限保護。

### 2. 部署到 GitHub Pages（免費）

1. 在 GitHub 建立一個新的 repository，把這個資料夾的檔案推上去（main 分支）。
2. 到 repository 的 **Settings › Pages**，把 **Source** 設為 **GitHub Actions**。
3. 每次推到 main，`.github/workflows/deploy.yml` 會自動建置並發佈。網址是
   `https://<你的帳號>.github.io/<repo 名稱>/`。

相機和麥克風一定要在 **HTTPS** 網址才能用，GitHub Pages 已經是 HTTPS。也可以部署到 Netlify、Vercel 或 Cloudflare Pages：建置指令填 `npm run build`，輸出資料夾填 `dist`。

### 3. 安裝到手機

- **iPhone**：用 Safari 開啟網址，按「分享」→「加入主畫面」。
- **Android**：用 Chrome 開啟網址，按選單 →「安裝應用程式」（或「加到主畫面」）。

打開後點右上角 ⚙ 進入設定，貼上 API Key，按「測試」確認可以使用。

## 費用估算

以 Claude Opus 5.5（每百萬 token：輸入 US$4、輸出 US$20）、「快速」模式粗估：

| 動作 | 約略費用 |
|---|---|
| 翻譯一句話 | 約 US$0.005–0.01（約 NT$0.2–0.3） |
| 翻譯一張照片 | 約 US$0.03–0.10（約 NT$1–3，看文字多寡） |

一趟旅行每天講 100 句、拍 20 張照片，大約每天 NT$50–100。在設定裡改用 **Claude Haiku 5.5** 費用大約只要原本的 1/40，速度也更快，但翻譯和讀菜單的品質會差一些。實際費用以 Console 的用量頁為準。

## 使用小提醒

- **iPhone 語音辨識沒反應**：到「設定 › 一般 › 鍵盤」開啟「啟用聽寫」，並允許 Safari 使用麥克風。
- **日文朗讀聲音很怪**：iPhone 到「設定 › 輔助使用 › 朗讀內容 › 聲音 › 日文」下載 Kyoko 或 O-Ren 的「增強版」語音。Android 到「Google 文字轉語音」設定下載日文語音包。
- **對方說話**：把手機拿給對方前先按「日本語で話す」，按鈕上的日文讓對方也看得懂。
- **菜單字太多**：分區拍、拍近一點，辨識會更準。暗的居酒屋可以開手電筒（Android 相機畫面右下角）。
- **沒有網路時**：「常用句」仍可使用，也能朗讀。翻譯和語音辨識需要網路。

## 安全性

- API Key 只存在這支手機的瀏覽器（localStorage），只會傳給 `api.anthropic.com`，不會經過其他伺服器。
- 網站本身不包含金鑰，分享網址給朋友時，每個人要輸入自己的金鑰。
- 不要在別人的手機或共用電腦上輸入金鑰。
- 如果要做成給不特定多數人使用的公開服務，應改成由後端伺服器保管金鑰、代為呼叫 API，不要讓金鑰放在前端。

## 本機開發

需要 Node.js 22 以上。

```bash
npm install
```

```bash
npm run dev
```

用電腦瀏覽器開啟 `http://localhost:5173`（localhost 也可以使用相機和麥克風）。手機要測試的話，請部署到 HTTPS 網址，或用 Cloudflare Tunnel、ngrok 之類的工具開一個 HTTPS 網址。

```bash
npm run build
```

會做型別檢查並輸出到 `dist/`。

## 專案結構

```
src/
  main.ts          App 外框、分頁切換、註冊 Service Worker
  conversation.ts  對話翻譯畫面（語音 / 打字 → 串流翻譯 → 朗讀）
  camera.ts        相機翻譯畫面（取景、拍照、譯文疊圖、細節面板）
  phrases.ts       常用句與收藏
  settings.ts      設定面板
  claude.ts        Claude API 呼叫（文字串流、照片結構化輸出、錯誤處理）
  prompts.ts       翻譯指示、照片輸出格式（JSON Schema）、圖片縮放計算
  speech.ts        語音辨識（Web Speech API）
  tts.ts           朗讀（挑選日文 / 台灣中文語音）
  store.ts         設定、紀錄、收藏的本機儲存
  ui.ts            DOM 小工具、圖示、底部面板、放大顯示
public/
  manifest.webmanifest, sw.js, icons/   PWA 設定、離線快取、圖示
```

可以調整的地方：
- 翻譯語氣、用詞：`src/prompts.ts` 的 `TEXT_SYSTEM`。
- 相機要回傳哪些資訊（例如加上過敏原提示）：`src/prompts.ts` 的 `imagePrompt` 和 `IMAGE_SCHEMA`。
- 常用句：`src/phrases.ts` 的 `CATEGORIES`。

## 技術說明

- 文字翻譯用 `client.beta.messages.stream()` 串流，`output_config.effort` 依設定為 `low`（快速）或 `medium`（精準）。
- 照片翻譯用 Structured Outputs（`output_config.format` 的 JSON Schema），保證回傳的格式可以解析；串流過程中會即時顯示「已找到 N 段文字」。
- Opus 5.5 和 Sonnet 5.5 開啟伺服器端備援（`fallbacks: "default"`，beta `server-side-fallback-2026-07-01`）：萬一請求被安全分類器擋下，伺服器會自動改用建議的備援模型重跑。Haiku 5.5 沒有伺服器端備援，所以不帶這個參數。
- 瀏覽器直接呼叫 API 需要 `dangerouslyAllowBrowser: true`。這個設定適合「每個人用自己的金鑰」的個人 App。
