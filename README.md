<p align="center">
  <img src="docs/images/banner.png" alt="翻譯飯糰：一顆不用連線的飯糰。日文和台灣繁體中文互譯，文字、相機、螢幕、聲音、影片都在手機上翻" width="100%">
</p>

<p align="center">
  <a href="https://github.com/j7johnny/rice-ball-translator/releases/latest"><img alt="最新正式版" src="https://img.shields.io/github/v/release/j7johnny/rice-ball-translator?label=%E6%AD%A3%E5%BC%8F%E7%89%88&color=c41e3a"></a>
  <img alt="Android 13 以上" src="https://img.shields.io/badge/Android-13%2B-3ddc84?logo=android&logoColor=white">
  <img alt="只支援 arm64" src="https://img.shields.io/badge/ABI-arm64--v8a-555">
  <a href="https://github.com/j7johnny/rice-ball-translator/actions/workflows/android.yml"><img alt="建置狀態" src="https://github.com/j7johnny/rice-ball-translator/actions/workflows/android.yml/badge.svg?branch=main"></a>
</p>

<p align="center">
  <b><a href="https://github.com/j7johnny/rice-ball-translator/releases/latest">下載 APK</a></b>　·
  <a href="#影片">影片</a>　·
  <a href="#畫面">畫面</a>　·
  <a href="#快速開始">快速開始</a>　·
  <a href="#功能">功能</a>　·
  <a href="https://j7johnny.github.io/rice-ball-translator/">推薦模型清單</a>　·
  <a href="#更多文件">更多文件</a>
</p>

# 翻譯飯糰

Android 上的日文 ⇄ 台灣繁體中文翻譯 App。它能翻你貼上的字、鏡頭和螢幕上的字、影片和現場的聲音，也能翻面對面說的話。

**翻譯、語音辨識、文字辨識都用手機上的模型，下載好之後沒有網路也能用。** 想要更好的品質，可以自己接上 Claude、Gemini、OpenAI 等雲端 AI。

- **離線**：山上、船上、飛機上都能翻，內容不用離開手機。
- **能翻別的 App**：譯文直接蓋在漫畫、遊戲、網頁的原文上，也能替正在播放的影片加上即時字幕。
- **台灣用語**：軟體、計程車、便利商店，不是软件、出租车、便利店。
- **不用懂模型**：選一種組合就能用。想自己挑，再打開專業模式。

## 影片

**介紹影片**（1 分 20 秒）：在沒有訊號的日本山裡，翻菜單、問路、看漫畫、看影片。

https://github.com/user-attachments/assets/3ddefb5c-9f01-4750-9648-ed458d350c6c

**操作教學**（3 分 08 秒）：從安裝、選組合開始，把每個功能走一遍。

https://github.com/user-attachments/assets/f63481a5-e114-4845-a4d4-7ff1a4b0a815

<details>
<summary><b>操作教學的章節</b></summary>

- 0:00　安裝與設定
- 0:36　翻譯
- 1:00　相機
- 1:18　螢幕翻譯
- 1:55　即時字幕
- 2:15　背景工具
- 2:33　先知道三件事
- 2:56　出發
</details>

<sub>影片裡的情境畫面、旁白和配樂由 AI 生成，人物為虛構。App 畫面取自 2.0 預覽版的介面，內容、進度和花費時間都是示範資料，實際速度依手機而定。</sub>

## 畫面

<table>
  <tr>
    <td align="center" width="25%"><img src="docs/images/screens/translate.png" alt="翻譯頁：中文和日文的對話卡片，下面有輸入框和三顆麥克風按鈕"><br><sub><b>翻譯</b><br>打字、貼上或用說的</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/camera.png" alt="相機頁：日文菜單上的字換成中文，例如今日推薦、天婦羅定食"><br><sub><b>相機</b><br>譯文蓋在原文上</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/screen.png" alt="螢幕頁：執行中，可以選四種翻譯方式"><br><sub><b>螢幕</b><br>翻譯其他 App 的畫面</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/subtitles.png" alt="字幕頁：正在聽手機播放的聲音，列出最近的日文和中文字幕"><br><sub><b>字幕</b><br>聽到什麼就翻什麼</sub></td>
  </tr>
</table>

<sub>README 裡的 App 畫面由專案的截圖測試產生（2.0.0-preview6），內容是示範資料，不是手機實拍。</sub>

## 功能

### 翻譯：打字、貼上，或用說的

像聊天一樣的一串卡片。停下來 0.5 秒就先翻一版，按送出才定稿。App 會自動判斷是中文還是日文。

- 按麥克風用說的（Beta），說完自動翻譯並念出來；開啟連續對話，雙方可以輪流說。
- 每張卡片可以複製、朗讀、分享、放大給對方看，或存成常用句。
- 在其他 App 選取文字後選「翻譯飯糰」，或用「分享」，也會送到這裡翻。

### 相機：譯文蓋在原文上

菜單、招牌、告示，對著拍就能看。按快門定格後，可以存成帶譯文的圖片、逐句對照，或用**雲端精翻**重翻一次（要先設定雲端 AI）。也可以從相簿選照片。

### 螢幕：翻譯其他 App 的畫面

開始後，螢幕邊上會出現一顆浮動按鈕「譯」。漫畫的直排文字會合成整句再翻，譯文也維持直排；畫在圖上的狀聲詞保留原圖，認得的在旁邊放小小的中文。

| 翻譯方式 | 怎麼運作 |
|---|---|
| **即時翻譯** | 畫面一停下來就自動翻 |
| **點一下翻譯** | 翻目前的畫面，畫面一動就清掉 |
| **按住翻譯** | 按著時暫停畫面看譯文，放開就收起 |
| **點一下＋按住** | 上面兩種都能用 |

<p align="center"><img src="docs/images/screens/overlay-manga.png" alt="漫畫直排對話框的原文和譯文對照，譯文也是直排" width="85%"></p>

<p align="center"><img src="docs/images/screens/overlay-app.png" alt="聊天和訂位畫面的原文和譯文對照，譯文保留原本的位置和顏色" width="85%"></p>

<p align="center"><sub>「按住翻譯」的效果。即時翻譯時，底下的原文會隱約透出一點，原因見<a href="#常見問題">常見問題</a>。</sub></p>

### 字幕：替正在播放的聲音加上中文

看 YouTube、聽 Podcast 時，中文字幕浮在畫面上，可以拖曳。聲音來源可以選「手機播放的聲音」或「麥克風」。

### 工具：放著讓它在背景做

都在「更多 → 工具」。

| 工具 | 可以選 | 做出來 |
|---|---|---|
| **影片轉字幕** | 手機裡的影片 | `.srt` 字幕檔，存在影片旁邊。可以用不同模型翻，再一句一句挑 |
| **字幕檔翻譯** | `.srt`、`.vtt`、`.ass` | `.srt`，時間不變，只翻文字 |
| **錄音轉逐字稿** | 現場錄音，或音檔 | 有時間、原文和譯文的文字檔 |
| **文件翻譯** | `txt`、`epub`、Word（`.docx`）、PDF | `epub` 和 Word 保留原本的圖片和版面；PDF 會存成 Word 或純文字 |

<table>
  <tr>
    <td align="center" width="25%"><img src="docs/images/screens/tools.png" alt="更多頁：影片轉字幕、字幕檔翻譯、錄音轉逐字稿、文件翻譯、常用句"><br><sub><b>更多</b><br>四種工具和常用句</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/video.png" alt="影片轉字幕：顯示辨識和翻譯進度、電池溫度和電量"><br><sub><b>影片轉字幕</b><br>邊辨識邊翻，看得到溫度</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/document.png" alt="文件翻譯：正在翻譯一本 epub，進度 37%"><br><sub><b>文件翻譯</b><br>整本小說在背景翻</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/recording.png" alt="錄音轉逐字稿：完成 142 句，可以看內容、匯出、聽錄音"><br><sub><b>錄音轉逐字稿</b><br>做好可以對照、匯出</sub></td>
  </tr>
</table>

### 換個口味：七款桌面圖示

在「更多 → 設定 → 換個口味」。後三款連桌面上的名稱也會一起換。

<p align="center"><img src="docs/images/flavors.png" alt="七款圖示：櫻粉梅子、夜藍鮭魚、原版朱紅、墨綠醬烤、綠豆糕、小籠包、碗粿" width="100%"></p>

### 換個包裝：五種介面風格

在「更多 → 設定 → 換個包裝」，點了馬上換。只換樣子，按鈕的位置和功能都不變。

| 包裝 | 樣子 | 深色 |
|---|---|:---:|
| 原味 | 原本的樣子，乾淨耐看 | 有 |
| 漫畫 | 墨線、網點、對話框 | 有 |
| 藍染 | 暖簾、青海波、白色縫線 | 只有淺色 |
| 水墨 | 遠山、墨塊、朱印；濃墨是送出的，淡墨是還沒送出的 | 有 |
| 花磚 | 老屋的磁磚和鐵窗花 | 只有淺色 |

<table>
  <tr>
    <td align="center" width="25%"><img src="docs/images/screens/skin-manga-translate.png" alt="漫畫包裝的翻譯頁：桃紅色對話泡泡、黑色墨線、網點標題列"><br><sub><b>漫畫</b><br>墨線、網點、對話框</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/skin-aizome-translate.png" alt="藍染包裝的翻譯頁：深藍色布塊、白色縫線、暖簾標題列"><br><sub><b>藍染</b><br>暖簾、青海波</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/skin-sumi-translate.png" alt="水墨包裝的翻譯頁：墨塊對話框、朱紅印章、遠山標題列"><br><sub><b>水墨</b><br>濃墨定稿、淡墨草稿</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/skin-tile-translate.png" alt="花磚包裝的翻譯頁：花磚標題列、四角內凹的牌子"><br><sub><b>花磚</b><br>磁磚、鐵窗花</sub></td>
  </tr>
  <tr>
    <td align="center" width="25%"><img src="docs/images/screens/skin-manga-screen.png" alt="漫畫包裝的螢幕頁：斜切的分鏡格子和集中線按鈕"><br><sub>漫畫的螢幕頁</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/skin-aizome-screen.png" alt="藍染包裝的螢幕頁：深藍色布塊和麻葉紋按鈕"><br><sub>藍染的螢幕頁</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/skin-sumi-screen.png" alt="水墨包裝的螢幕頁：毛筆筆觸的按鈕和遠山標題列"><br><sub>水墨的螢幕頁</sub></td>
    <td align="center" width="25%"><img src="docs/images/screens/skin-tile-screen.png" alt="花磚包裝的螢幕頁：花磚按鈕和鐵窗花分隔線"><br><sub>花磚的螢幕頁</sub></td>
  </tr>
</table>

### 其他順手的設計

- **名詞表**：角色名、地名、招式名可以固定翻法，也能分作品各開一份。
- **不用先開 App**：快速設定面板有「螢幕翻譯」和「即時字幕」兩個方塊，長按桌面圖示有四個捷徑。
- **注意溫度**：手機變熱時會放慢或暫停，電池到 45°C 一定停。
- **NPU 加速**（預設關閉）：Snapdragon 手機可以先跑約 3 分鐘的檢測，通過後再打開。翻影片用比較省電的供電模式，即時翻譯照溫度自動調整。
- **深色模式**：可以選淺色、深色或跟隨系統（藍染、花磚兩種包裝只有淺色）。

<table>
  <tr>
    <td align="center"><img width="250" src="docs/images/screens/translate-dark.png" alt="深色模式的翻譯頁"><br><sub><b>翻譯（深色）</b><br>跟隨系統或自己選</sub></td>
    <td align="center"><img width="250" src="docs/images/screens/screen-dark.png" alt="深色模式的螢幕頁"><br><sub><b>螢幕（深色）</b><br>還沒開始時的樣子</sub></td>
  </tr>
</table>

## 快速開始

**需要**：Android 13 以上、arm64 手機。三種組合以 12 GB 記憶體的手機為準；記憶體較少時，建議從「輕量」開始。

1. 到 [Releases](https://github.com/j7johnny/rice-ball-translator/releases/latest) 下載 `jp-translator-v*.apk`，傳到手機安裝。系統會要你允許「安裝未知來源的應用程式」。
2. 打開 App，勾選想用的功能，再選一種組合。
3. 等模型下載完（建議用 Wi-Fi），就可以離線使用。

權限等你用到那個功能時才會要，而且會先說明原因。需要離線朗讀的話，請在系統的文字轉語音設定裡下載日文和中文（台灣）語音。

### 選哪一種組合？

| | 輕量 | **標準（建議）** | 漫畫・動漫 |
|---|---|---|---|
| **下載大小** | 0.8 GB | 3.9 GB | 5.7 GB |
| **適合** | 空間不多、想要最快 | 一般使用 | 看漫畫、玩遊戲、追動畫 |
| **特色** | 長句翻得比較直 | 速度和品質最均衡 | 口語台詞最自然，比較慢 |
| **主要翻譯模型** | PLaMo 3 Translate 0.8B | Hy-MT3 1.8B | GalTransl v4 4B |

大小是所有功能都勾選時的總量，之後隨時可以在「更多 → 下載內容」更換。

> [!NOTE]
> PLaMo 3 Translate 和 GalTransl v4 **只限非商業用途**。三種組合的即時字幕都用 PLaMo 0.8B。

<table>
  <tr>
    <td align="center"><img width="250" src="docs/images/screens/setup-features.png" alt="首次使用：勾選翻譯、相機與螢幕、即時字幕、影片轉字幕"><br><sub><b>1. 勾選功能</b><br>只下載需要的內容</sub></td>
    <td align="center"><img width="250" src="docs/images/screens/setup-pack.png" alt="首次使用：選擇輕量、標準或漫畫・動漫組合"><br><sub><b>2. 選一種組合</b><br>會先算好要下載多少</sub></td>
  </tr>
</table>

### 從舊版更新

1.9.2 以後的正式版、2.0 的預覽版和測試版都是同一個 App，直接覆蓋安裝 2.0.0 就好，模型和設定都會留著。1.9.1 以前的正式版是另一個 App，要另外移除。每一版改了什麼見 [Releases](https://github.com/j7johnny/rice-ball-translator/releases)。

## 隱私：什麼時候會連線？

| 情況 | 會送出什麼 |
|---|---|
| 只用本機模型 | 不送出你的文字、聲音或畫面 |
| 下載模型、讀取推薦清單 | 只下載檔案，不送出翻譯內容 |
| 你設定了雲端 AI | 需要用雲端時，把那一段文字送到你選的服務商 |
| 用雲端語音辨識或雲端精翻 | 把那段錄音或那張照片送到你選的服務商 |

預設是「本機優先」：本機翻譯失敗或沒有模型時，才會改用你設定的雲端服務。不想讓 App 自動用雲端，可以改成「只用本機」：之後只有你自己按「雲端精翻」、替影片字幕選雲端重翻，或在設定裡測試連線、載入模型清單時，才會連到雲端。API 金鑰存在 App 的私有空間，只會送到對應的服務商。

## 運作方式

```mermaid
flowchart LR
    A["麥克風<br>手機播放的聲音<br>影片、錄音"] --> B["切句<br>VAD"] --> C["語音辨識<br>sherpa-onnx"]
    D["相機<br>照片<br>螢幕畫面"] --> E["文字辨識<br>PP-OCRv6／ML Kit"]
    F["打字、貼上<br>字幕檔、文件"] --> G
    C --> G["翻譯<br>llama.cpp"]
    E --> G
    G --> H["台灣用語<br>OpenCC＋對照表"]
    H --> I["卡片、朗讀<br>疊在原文上<br>浮動字幕<br>.srt、文件"]
    B -. "選用" .-> K(["雲端語音辨識"]) -.-> G
    G -. "選用" .-> J(["雲端 AI"]) -.-> H
```

| 部分 | 使用的技術 |
|---|---|
| 翻譯 | [llama.cpp](https://github.com/ggml-org/llama.cpp)，最多 8 句共用一次運算；NPU 使用 Qualcomm GenieX |
| 語音辨識 | [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)、ONNX Runtime、Silero VAD、FireRedVAD |
| 文字辨識 | [PP-OCRv6](https://github.com/PaddlePaddle/PaddleOCR)（漫畫版或官方版）、內建的 Google ML Kit |
| 簡轉繁 | [OpenCC](https://github.com/BYVoid/OpenCC)（s2twp）加上自己的台灣用語對照 |
| 介面 | Kotlin、Jetpack Compose（Material 3）、CameraX |

### 有多快？

在 ROG Phone 9（Snapdragon 8 Elite）上，用標準組合的 Hy-MT3 1.8B 翻一句：

| | 一句的時間 | 第一個字出現 |
|---|---|---|
| CPU | 0.54～0.62 秒 | 0.23～0.27 秒 |
| NPU | 0.37～0.43 秒 | 0.04 秒 |

其他手機會不一樣，可以用「設定 → 診斷與實驗 → 測速」自己量。完整數據在[手機推論實測報告](docs/手機推論實測報告.md)。

### 可以換哪些模型？

打開專業模式後，每個功能都能各自指定模型，也能匯入自己的 GGUF 翻譯模型。

- **翻譯**：Hy-MT3、PLaMo 3 Translate、Index-Translate、Gemma 4、TranslateGemma、Qwen3.5、GalTransl、Sakura
- **語音辨識**：SenseVoice、Haas-ja、Whisper、Qwen3-ASR、Parakeet、Cohere Transcribe、FireRedASR2 等
- **文字辨識**：PP-OCRv6 漫畫版、PP-OCRv6 small、ML Kit

每個模型的大小、速度和優缺點見[模型與實測](docs/模型與實測.md)；下載連結和 SHA-256 見[線上清單](https://j7johnny.github.io/rice-ball-translator/)。

## 接上雲端 AI（選用）

到「更多 → 設定 → 翻譯引擎」選一家、貼上 API 金鑰，再按「測試連線」。費用由各服務商向你收取。

| 服務商 | 申請金鑰 | 特點 |
|---|---|---|
| **Claude** | [platform.claude.com](https://platform.claude.com/settings/keys) | 翻譯自然，照片精翻準 |
| **Gemini** | [aistudio.google.com](https://aistudio.google.com/apikey) | 有免費額度，支援照片 |
| **OpenAI** | [platform.openai.com](https://platform.openai.com/api-keys) | 翻譯穩定 |
| **DeepSeek** | [platform.deepseek.com](https://platform.deepseek.com/api_keys) | 價格低；V4 Pro 不支援照片 |
| **Grok** | [console.x.ai](https://console.x.ai/) | |
| **Mistral** | [console.mistral.ai](https://console.mistral.ai/api-keys) | 資料留在歐盟 |
| **通義千問 Qwen** | [Model Studio](https://modelstudio.console.alibabacloud.com/) | 中日文強；Plus 不支援照片 |
| **Groq** | [console.groq.com](https://console.groq.com/keys) | 速度快，有免費額度；GPT-OSS 不支援照片 |
| **OpenRouter** | [openrouter.ai](https://openrouter.ai/settings/keys) | 一把金鑰用各家模型 |
| **自訂** | 不一定需要 | 相容 OpenAI 的服務，例如 Ollama、LM Studio、vLLM |

建議的模型會列在 App 裡。找不到模型時，按「載入模型清單」重新選。

## 常見問題

<details>
<summary><b>字幕收不到聲音</b></summary>

Netflix 等有版權保護的 App 不讓別的 App 擷取聲音。請把聲音來源改成「麥克風」。
</details>

<details>
<summary><b>螢幕翻譯看到的是黑畫面</b></summary>

部分影音串流和銀行 App 禁止擷取畫面，這種畫面無法翻譯。
</details>

<details>
<summary><b>螢幕翻譯和字幕不能同時開</b></summary>

Android 同一時間只允許一個螢幕擷取，「手機播放的聲音」也算。把字幕的來源改成「麥克風」，就能同時使用。
</details>

<details>
<summary><b>即時翻譯時，底下的原文隱約看得到</b></summary>

Android 規定可以穿透點擊的視窗最多 80% 不透明。可以在「設定 → 外觀」打開「即時翻譯完全蓋住原文」，代價是淺色的底會暗一塊；也可以改用「按住翻譯」。
</details>

<details>
<summary><b>譯文顯示時，付款或安裝按鈕點不動</b></summary>

有些 App 的畫面被別的視窗蓋住時，會基於安全拒絕點擊。先點一下「譯」暫停或收起譯文，再操作。
</details>

<details>
<summary><b>PDF 或電子書讀不了</b></summary>

掃描的 PDF 沒有文字可以讀，請改用相機頁翻譯。有 DRM 的 epub 和舊的 <code>.doc</code> 也不支援；<code>.doc</code> 請先另存成 <code>.docx</code>。
</details>

<details>
<summary><b>App 閃退了</b></summary>

重新打開會跳出「上次 App 意外關閉」的紀錄，可以複製或分享。<a href="https://github.com/j7johnny/rice-ball-translator/issues">回報問題</a>時請附上這份紀錄和手機型號，貼出前先看過內容。
</details>

更多操作細節和限制見[使用細節](docs/使用細節.md)。

## 自己編譯

需要 JDK 17 以上、Android SDK（platform 36、build-tools 36）、NDK 28.2.13676358、CMake 3.31.6，以及能執行 bash 的環境。

```bash
git clone https://github.com/j7johnny/rice-ball-translator.git
cd rice-ball-translator
./scripts/fetch-native-deps.sh      # 下載 llama.cpp、sherpa-onnx、VAD 模型、OpenCC 字典
./gradlew :app:assembleRelease      # APK 在 app/build/outputs/apk/release/
```

沒有 `keystore.properties` 時會用 debug 金鑰簽章，不能直接覆蓋從 Releases 安裝的版本。

```bash
./gradlew :app:testDebugUnitTest      # 單元測試
./gradlew :app:testDebugUnitTest -PvisualCheck --tests 'tw.jptranslator.Visual*'      # 畫出每個畫面，放在 app/build/visual/
```

```text
app/src/main/cpp/                    llama.cpp、文字辨識、語音辨識的 JNI
app/src/main/java/tw/jptranslator/
├── core/                            設定、語言、台灣用語、圖示口味
├── models/                          模型清單、下載、三種組合
├── engine/                          翻譯、語音、文字辨識、影片、文件、雲端、NPU
├── service/                         浮動視窗與前景服務
└── ui/                              Compose 畫面
site/                                線上模型清單（GitHub Pages）
docs/                                設計與實測文件
```

發佈新版、簽章、更新推薦模型的方法見[開發指南](docs/開發指南.md)。

## 更多文件

| 文件 | 內容 |
|---|---|
| [使用細節](docs/使用細節.md) | 每一頁的操作、浮動按鈕的手勢、溫度、限制 |
| [模型與實測](docs/模型與實測.md) | 每個模型的比較、自動挑選的規則、測試紀錄 |
| [開發指南](docs/開發指南.md) | 編譯、發佈、圖示口味、程式結構、開發用測試 |
| [線上模型清單](site/README.md) | 怎麼更換或新增推薦的模型 |
| [2.0 介面設計](docs/2.0-介面設計.md) | 每一頁的規格、文案和驗收條件 |
| [手機推論實測報告](docs/手機推論實測報告.md) | ROG Phone 9 上 CPU、GPU、NPU 的數據 |
| [抗噪與模型評估](docs/抗噪與模型評估.md) | 噪音下的語音辨識比較 |
| [英文韓文可行性評估](docs/英文韓文可行性評估.md) | 之後加入英文、韓文的評估 |

## 授權與致謝

這個專案目前沒有附上授權條款檔案。使用到的程式和模型各有自己的授權，完整清單在 App 的「更多 → 關於 → 開放原始碼授權」。

**只限非商業用途的模型**：PLaMo 3 Translate（輕量組合，以及所有組合的即時字幕）、GalTransl（漫畫・動漫組合）、Sakura 和 Moonshine 日文（自己選用時）。

感謝 llama.cpp、sherpa-onnx、ONNX Runtime、PaddleOCR、OpenCC、Silero VAD、FireRedVAD，以及所有公開模型的團隊。

<p align="center"><sub>把它帶著吧。到訊號到不了的地方去。</sub></p>
