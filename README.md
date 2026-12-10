# 旅日翻譯（Android，ROG Phone 9 專用）

日文 ↔ 台灣繁體中文即時翻譯，**本地模型優先、雲端 AI 備援**。
只針對 ASUS ROG Phone 9（Snapdragon 8 Elite、Android 15、arm64）建置與調校。

原生 App 可以 **擷取其他 App 播放的聲音做字幕**、**浮在其他 App 上面顯示字幕**，也能在手機上 **跑本地 AI 模型**，沒有網路也能用。

**下載：** [GitHub Releases 最新版 APK](https://github.com/j7johnny/jp-translator/releases/latest)

## 功能

| 分頁 | 用途 |
|---|---|
| **相機** | 鏡頭對著招牌、菜單。**即時翻譯**：譯文直接蓋在原文位置上（完全離線）；按快門會完整辨識整張照片並列出每一項。**按住翻譯**：按住中間的按鈕，畫面暫停在當下並開始翻譯，放開就回到即時畫面。**雲端精翻**：把照片送給雲端 AI，一次完成辨識、翻譯、讀音、菜色說明。也能從相簿選照片。 |
| **螢幕** | 翻譯其他 App 的畫面（遊戲、漫畫、網頁、訂位 App）。開始後出現朱色的浮動按鈕「譯」：**即時翻譯** 時譯文會直接蓋在原文上、畫面變了自動更新（點一下暫停）；**按住翻譯** 時按住按鈕才暫停畫面並翻譯，放開繼續操作。點按鈕下面的標籤可以直接切換兩種方式。畫面上字很多時（漫畫、選單）會 **同時翻好幾句**；直排的日文會照「由右到左」的順序，同一個對話框的幾欄接成一句再翻。下面的「速度」可以看每個階段花了多久。 |
| **字幕** | **即時字幕**：播放 YouTube、TVer、Podcast 等日文影音時，畫面上浮出中文字幕（可拖曳、點一下切換顯示原文）。也可改用 **麥克風**，聽車站廣播、電視、導覽。會記住上次選的聲音來源與語言。**影片轉字幕**：選手機裡已經存好的影片（可以一次選很多部），在背景慢慢辨識、翻譯，做成和影片同名的 **.srt 字幕檔**（預設只有繁體中文，也可以選中日對照、或中日各一檔）。螢幕關掉也會繼續，進度在通知列；做完可以直接看影片、分享或另存字幕檔。 |
| **對話** | 按「說中文」說一句話，說完自動翻成日文並念出來（最上面可以開關自動朗讀）；請對方按「日本語」說日文，翻成中文。中間的按鈕是 **自動對話**：雙方輪流說，自動判斷語言。也能打字、用常用句（離線）。譯文可放大、翻轉 180° 給對面的人看。 |
| **設定** | 上面一排切換三頁：**翻譯模型**、**語音模型**（下載、切換、刪除本地模型；匯入自己的 GGUF）、**一般設定**（外觀、翻譯模式、雲端 AI 服務商與 API Key、雲端語音辨識、語音、執行緒數、同時翻幾句，以及 **測速**：在這支手機上實測幾種組合，一鍵套用最快的）。 |

操作上的設計：
- **每一頁最上面都是同一條狀態列**：顯示目前用的引擎；載入或切換模型時會變成醒目的提示（「切換翻譯模型中　A → B　…3 秒」「翻譯模型已就緒」「載入失敗」與原因）。**點一下狀態列** 會打開快速切換面板，直接換翻譯模式（只用本地／本地優先／雲端優先／只用雲端）、本地翻譯模型、日文與中文的語音模型，不用跑到設定分頁。
- 相機、螢幕頁的右上角有一顆 **「日 → 中 ⇄」**，點一下對調翻譯方向。
- **狀態的顏色在每一頁都一樣**：朱色＝正在進行（聆聽中、即時翻譯中），琥珀色＝處理中（辨識、翻譯、載入），綠色＝完成，紅色＝出錯或缺東西。螢幕翻譯、字幕在執行時，下方分頁列的圖示上會有一個朱色的點。
- 打開 App 會回到上次用的分頁。
- **不用先開 App 就能開始**：
  - 快速設定面板的方塊「螢幕翻譯」「影音字幕」（在螢幕、字幕頁按「加入」，或自己到面板的編輯畫面拖進去）：在任何 App 裡下拉面板點一下就能開始或停止。開始時會先跳到 App 徵求系統的螢幕擷取同意，同意後自動回到原本的 App。
  - 在桌面長按 App 圖示，有「開始螢幕翻譯」「開始影音字幕」「相機翻譯」「對話翻譯」四個捷徑（裝好後要先打開過一次 App 才會出現）。App 已經開著時，捷徑和方塊只會切到那一頁，不會清掉原本的對話紀錄或拍好的照片。
  - 「打開就直接開始」只認 App 自己的方塊和捷徑；其他 App 就算叫得出這個 App，也只能打開分頁，不能讓它自己開始收音或擷取螢幕。
- 外觀是 **和風**：藍染布條（青海波紋樣）、和紙底、朱色的題箋與印章、明體標題；可選淺色、深色或跟隨系統（設定 → 一般設定 → 外觀）。

其他：
- 中文一律轉成 **台灣正體字與台灣用語**（OpenCC s2twp：软件→軟體、出租车→計程車）。
- 日文以日文字形顯示（「直」「骨」等字中日字形不同）。
- 從其他 App 分享文字、或選取文字後選「旅日翻譯」，可以直接翻譯。

## 架構

```
麥克風 / 手機播放的聲音（AudioPlaybackCapture）
   │ 16 kHz
   ▼
Silero VAD 切句 ──► 語音辨識（sherpa-onnx，本地）──► 翻譯（llama.cpp，本地）──► OpenCC 台灣用語
                        │ 失敗或選雲端                     │ 失敗或選雲端
                        ▼                                  ▼
                 雲端語音辨識（選用）                雲端 AI（Claude、Gemini、OpenAI…擇一）

相機預覽 ──► ML Kit 文字辨識（離線，日文/中文）──► 翻譯（同上，結果快取；多段文字同時翻）
螢幕畫面（MediaProjection）──► 畫面有變化才辨識 ──► 同上 ──► 浮動視窗把譯文蓋在原文位置
手機裡的影片 ──► MediaCodec 解出聲音 ──► VAD 切句 ──► 語音辨識 ──► 翻譯（帶前一句當上下文）──► .srt
照片 ──► 雲端 AI 視覺（雲端精翻：結構化 JSON，含位置、讀音、說明）
```

| 元件 | 技術 | 授權 |
|---|---|---|
| 本地翻譯 | [llama.cpp](https://github.com/ggml-org/llama.cpp) b13044，CPU 後端在執行時自動選擇最適合的 ARM 指令集（armv8.0～armv9.2，8 Elite 會用 i8mm/dotprod）；依官方 Android 建議不使用 OpenMP，改用 ggml 內建執行緒池。JNI 層做了 **連續批次**：最多 8 句共用同一次運算，各句共用的提示開頭只算一次（電腦上 4 核實測，8 句同時約是一句一句翻的 2.2 倍） | MIT |
| 本地語音辨識、VAD | [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.3 + ONNX Runtime、Silero VAD | Apache-2.0 / MIT |
| 文字辨識 | Google ML Kit Text Recognition v2（日文、中文模型內建在 APK） | ML Kit 條款 |
| 簡轉繁 | [OpenCC](https://github.com/BYVoid/OpenCC) 字典（s2twp），Kotlin 實作 | Apache-2.0 |
| 雲端：Claude | [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java)（串流、structured outputs） | MIT |
| 雲端：其他服務商 | OkHttp，OpenAI 相容的 Chat Completions（串流、JSON Schema） | Apache-2.0 |
| 介面 | Kotlin、Jetpack Compose、CameraX | Apache-2.0 |
| 標題字型 | [Noto Serif TC](https://fonts.google.com/noto/specimen/Noto+Serif+TC)（只取 App 用到的字，`scripts/subset-fonts.py`） | SIL OFL 1.1（`licenses/NotoSerifTC-OFL.txt`） |

## 雲端 AI 備援（擇一）

在 **設定 → 一般設定 → 雲端備援 AI** 選服務商、貼上 API Key，按「測試連線」。每家的金鑰分開保存，切換服務商不會弄丟。
App 列出的是建議模型；服務商推出新模型時，可以按「載入模型清單」從服務商取得目前可用的模型，或直接在「其他模型」輸入模型 ID。

| 服務商 | 申請 API Key | 建議模型 | 備註 |
|---|---|---|---|
| **Claude**（Anthropic） | [platform.claude.com](https://platform.claude.com/settings/keys) | Opus 5.5／Sonnet 5.5／Haiku 5.5 | 翻譯最自然、照片精翻最準 |
| **Gemini**（Google） | [aistudio.google.com](https://aistudio.google.com/apikey) | Gemini 3.8 Flash／3.5 Flash-Lite／4 Neon | 有免費額度，照片辨識也很好 |
| **OpenAI**（GPT） | [platform.openai.com](https://platform.openai.com/api-keys) | GPT-6.1 Terra／GPT-6 Luna／GPT-6.2 Sol | 翻譯穩定 |
| **DeepSeek** | [platform.deepseek.com](https://platform.deepseek.com/api_keys) | DeepSeek Flash／V4 Pro | 價格很低；V4 Pro 不支援照片 |
| **Grok**（xAI） | [console.x.ai](https://console.x.ai/) | Grok 4.3／4.7 | |
| **Mistral** | [console.mistral.ai](https://console.mistral.ai/api-keys) | Mistral Small 4／Large 4／Ministral 14B | 資料留在歐盟 |
| **通義千問 Qwen**（阿里雲國際版） | [Model Studio](https://modelstudio.console.alibabacloud.com/) | Qwen3.8 Flash／Qwen3.7 Plus | 中日文都很強；Plus 不支援照片 |
| **Groq** | [console.groq.com](https://console.groq.com/keys) | GPT-OSS 120B／20B、Qwen3.8 27B | 推論極快，有免費額度；GPT-OSS 不支援照片 |
| **OpenRouter** | [openrouter.ai](https://openrouter.ai/settings/keys) | Gemini、GPT 等各家模型 | 一把金鑰用各家模型 |
| **自訂** | — | 自己輸入 | 任何相容 OpenAI 的服務或自架伺服器（Ollama、LM Studio、vLLM），金鑰可留空 |

**雲端語音辨識**（選用，相容 OpenAI `/audio/transcriptions`）內建三個預設：OpenAI `gpt-transcribe`、Groq `whisper-large-v3-turbo`、Mistral `voxtral-mini-latest`。金鑰留空時，會共用上面同一家服務商的金鑰。

> 各家模型名稱更新得很快，表中的建議模型是 2026 年 12 月整理的；如果「測試連線」顯示找不到模型，請按「載入模型清單」改選。

## 本地模型

**翻譯（llama.cpp GGUF）**

| 模型 | 大小 | 說明 |
|---|---|---|
| **Hy-MT3 1.8B** ⭐ | 1.3 GB | 騰訊 2026 年的翻譯專用模型，中日雙向都準、快，會參考前幾句，預設推薦（Apache-2.0） |
| PLaMo 3 Translate 2B | 1.7 GB | 日本 Preferred Networks 的翻譯模型，日文最自然、速度最快，中翻日一律用禮貌體（PLaMo Community License） |
| Index-Translate 2B | 1.3 GB | Bilibili 以 Qwen3.5 訓練的翻譯模型；大致正確，料理名稱偶爾較生硬 |
| TranslateGemma 4B | 2.5 GB | Google 的翻譯專用 Gemma 3，用詞自然，速度約 1.8B 的一半 |
| Qwen3.5 4B | 2.7 GB | 通用模型，會參考前幾句對話；日翻中好，中翻日偶爾漏譯 |
| Hy-MT3 7B | 5.1 GB | 品質最好，但速度約 1.8B 的 3～4 倍慢，適合不趕時間的菜單、說明文字 |
| 自訂 GGUF | — | 從檔案匯入，可選提示格式（一般聊天／HY-MT／Hy-MT3 1.8B／TranslateGemma／PLaMo／Index-Translate） |

**語音辨識（sherpa-onnx，int8）**

| 模型 | 大小 | 語言 | 說明 |
|---|---|---|---|
| **SenseVoice Small** ⭐ | 239 MB | 中、日（自動判斷） | 最快，自動對話模式需要雙語模型（它、Qwen3-ASR 或 Whisper） |
| Parakeet 0.6B 日文 | 656 MB | 日 | NVIDIA 的日文模型，比 SenseVoice 準很多，仍然很快 |
| FireRedASR2 中文 | 776 MB | 中 | 國語比 SenseVoice 準，可夾雜英文 |
| Whisper large-v3-turbo | 1.0 GB | 中、日（自動判斷） | 中日文都最準、有標點，但一句 1.5～3 秒，說話時不顯示即時預覽 |
| Qwen3-ASR 0.6B | 987 MB | 中、日 | 準確度較高、較慢 |
| ReazonSpeech k2 v2 | 169 MB | 日 | 日本電視節目語音訓練，適合字幕 |
| Moonshine Base ja | 141 MB | 日 | 最小最省電 |

日文、中文可以各自指定不同的辨識模型，例如日文用 Parakeet、中文用 FireRedASR2。

### 實測紀錄

還沒有在 ROG Phone 9 實機上測過。目前的數據是在電腦上（x86 CPU 4 執行緒）跑出來的：翻譯用同一份 `llama_jni.cpp`、`Prompts`、`TaiwanTerms`、`OpenCC`，語音辨識用與 App 相同版本的 sherpa-onnx 2.0.3。手機 8 Elite 預期會更快。

**翻譯**（12 句旅遊對話，含「我對花生過敏，請不要加花生。」「お会計は別々でお願いします」）

| 模型 | 速度（每句） | 結果 |
|---|---|---|
| Hy-MT3 1.8B | 0.4～2.5 秒 | 全對；「お会計は別々で」→「請各自付款。」 |
| PLaMo 3 Translate 2B | 0.3～1.6 秒 | 全對，最自然；「請分開結帳」「ピーナッツアレルギーがあるので、ピーナッツは入れないでください。」 |
| Index-Translate 2B | 0.6～2 秒 | 大致正確；チャーシュー翻成「叉肉」、「お会計は別々で」→「請分別支付費用」較生硬 |
| Hy-MT3 7B | 3～9 秒 | 全對 |
| 對話上下文、KV 快取重用、取消後再翻 | — | 正常 |

**同時翻好幾句（連續批次）**：同樣 12 句、電腦 4 核，數字是「每秒產生幾個 token（所有句子加起來）」

| 模型 | 一次 1 句 | 同時 4 句 | 同時 8 句 | 倍數 |
|---|---|---|---|---|
| Hy-MT3 1.8B | 17.1 | 29.5 | 37.4 | 2.2 倍 |
| Index-Translate 2B（Qwen3.5 架構） | 13.1 | 20.1 | 26.5 | 2.0 倍 |
| Qwen3.5 4B | 5.1 | 7.9 | 10.6 | 2.1 倍 |
| TranslateGemma 4B | 7.2 | 14.8 | 15.5 | 2.1 倍 |

- 每一句共用的提示開頭只算一次：Qwen3.5 4B 的翻譯指示有 120 個 token 左右，以前每一句都要重讀，現在只有第一次要讀。
- 譯文都正確。同時多句時部分句子的用字會和一句一句翻略有不同（同時運算的浮點誤差讓模型在兩個差不多的字之間選了另一個）：Qwen3.5 4B 12 句完全相同、Hy-MT3 與 Index-Translate 差 1～2 句、TranslateGemma 差 4～7 句，意思都一樣。同樣的設定重跑一次結果相同。
- 另外測了（Hy-MT3 1.8B）：中翻日和日翻中混在一起、太長的句子和正常句子混在一起（只有那一句回報太長）、翻到一半取消、取消後再翻、記憶體快滿時排隊，都正常。
- **手機上的實際倍數要用 App 裡的「測速」量**，核心數和記憶體頻寬不同，結果會不一樣。

沒收錄的候選：小米 MiLMMT-46 4B（比 1.8B 大且慢，チャーシュー翻成「豬肉」）、Qwen3.5 2B（中翻日把「請不要加花生」翻成相反意思）。

**語音辨識**（日文：ReazonSpeech、Parakeet 的測試音檔；中文：SenseVoice、FireRedASR2 的測試音檔）

| 模型 | 速度 | 結果 |
|---|---|---|
| SenseVoice | 10 秒語音 0.3 秒 | 「雪崩」聽成「名だれ」、「ヤンバルクイナ」聽成「ヤンマル クイナ」、「開放時間」聽成「開飯時間」 |
| Parakeet 0.6B 日文 | 10 秒語音約 0.6 秒 | 上面的日文錯誤全部正確 |
| FireRedASR2 CTC | 5 秒語音約 1.3 秒 | 「開放時間」正確 |
| Whisper large-v3-turbo | 一句 1.5～3 秒 | 中日文全對、有標點，自動判斷語言正確 |

過程中發現並修正的問題：

- **本地模型看不懂台灣用語**：會把「便利商店」翻成「便利な店舗」，日翻中也會輸出「便利店」「早上好」。現在中翻日前先把台灣用語換成大陸說法、日翻中後再換回台灣說法（`core/TaiwanTerms.kt`）。
- **Hy-MT3 1.8B 和 7B 的提示格式不同**：1.8B 的 chat template 會被 llama.cpp 誤判（順序相反），改成照官方格式自己組；7B 的 template 和 HY-MT1.5 7B 相同，直接套用。用錯格式時 7B 會開始回答問題而不是翻譯。
- **PLaMo 的特殊標記**：結束標記是控制 token、輸出是空字串，JNI 遇到控制 token 就停止生成。
- **SenseVoice 改用 2024-07-17 原版**：2025-09-09 版是粵語加強版，日文、國語都被判成粵語。
- **emoji 與罕用字**：JNI 改用 UTF-8 位元組傳遞，避免 Java 的 Modified UTF-8 把 🍣 之類的字弄壞。

## 安裝

### 下載 APK
到 [Releases](https://github.com/j7johnny/jp-translator/releases/latest) 下載 `jp-translator-v*.apk`，傳到手機安裝（需要允許「安裝未知來源的應用程式」）。之後的版本用同一把金鑰簽章，可以直接覆蓋安裝、保留模型與設定。

### 自己編譯
需要 JDK 17 以上、Android SDK（platform 36、build-tools 36）、NDK 28.2.13676358、CMake 3.31.6。

```bash
./scripts/fetch-native-deps.sh
```

```bash
./gradlew :app:assembleRelease
```

APK 在 `app/build/outputs/apk/release/`。沒有 `keystore.properties` 時會用 debug 金鑰簽章（可以直接安裝，但不能覆蓋 Releases 上的版本）。

> 發行版預設不啟用 R8 縮減，因為 Anthropic SDK 依賴 Jackson 與 Kotlin 反射，縮減後只有在實機上才會發現問題。想試縮減可以加 `-PenableR8=true`（規則在 `app/proguard-rules.pro`）。

### 發佈新版（維護者）
把 `app/build.gradle.kts` 的 `versionCode`、`versionName` 加一（可以另外寫 `.github/release-notes/v<版本>.md` 當作說明），推到 `main`。GitHub Actions 會跑單元測試、建置、簽章，建立 `v<版本>` 標籤與 Release 並附上 APK。版本號沒變的推送只會建置，不會重複發佈。

也可以直接推送 `v` 開頭的 tag，或在 Actions 頁面手動執行「Build Android APK」。

簽章需要在 repository 的 **Settings → Secrets and variables → Actions** 設定：

| Secret | 內容 |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | 簽章金鑰檔（`.jks`）的 base64，例如 `base64 -w0 release.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | 金鑰庫密碼 |
| `ANDROID_KEY_ALIAS`（選用） | 金鑰別名，預設 `jptranslator` |
| `ANDROID_KEY_PASSWORD`（選用） | 金鑰密碼，預設與金鑰庫密碼相同 |

沒設定 secrets 時仍會建置（可在 Actions 頁面下載），但不會上傳到 Releases。金鑰檔與密碼不要放進 repository（`.gitignore` 已排除 `*.jks` 與 `keystore.properties`）。

## 第一次使用

1. 打開 App → **設定** 分頁，在「翻譯模型」下載 **Hy-MT3 1.8B**、在「語音模型」下載 **SenseVoice Small**，共約 1.6 GB，建議連 Wi-Fi。（還沒有可用的翻譯引擎時，每一頁上面都會有「去下載」的提醒。）日文要更準可以加 **Parakeet 0.6B 日文**，中文加 **FireRedASR2**。下載可以在背景進行、中斷後會續傳。
2. （選用）**設定 → 一般設定 → 雲端備援 AI**：選服務商、貼上 API Key，按「測試連線」。沒有網路、或本地翻譯失敗時會自動改用雲端；相機的「雲端精翻」也需要它（要選支援照片的模型）。
3. 系統設定 → 文字轉語音 → 確認 Google 語音服務已下載 **日文** 和 **中文（台灣）** 語音資料（離線朗讀用）。
4. 字幕功能第一次使用時需要允許：麥克風、通知、「顯示在其他應用程式上層」、螢幕錄製（只錄聲音，不錄畫面）。
5. 螢幕翻譯第一次使用時需要允許：通知、「顯示在其他應用程式上層」、螢幕錄製（選「整個螢幕」）。畫面只在手機上辨識文字；只有在你設定使用雲端翻譯時，辨識出來的文字才會送到雲端。

## 注意事項

- **有些 App 禁止擷取聲音**（例如 Netflix 等有版權保護的串流），字幕會收不到聲音，這時改用「麥克風」來源。
- **螢幕翻譯：** 有版權保護的 App（部分影音串流、銀行 App）擷取到的畫面是黑的，無法翻譯。Android 同一時間只允許一個螢幕擷取，所以螢幕翻譯和「字幕（手機播放的聲音）」不能同時開，開其中一個會停掉另一個；字幕改用麥克風來源就可以同時使用。要關閉螢幕翻譯：按浮動按鈕下面的 ✕、通知列的「停止」，或快速設定面板的方塊。
- **即時螢幕翻譯的限制：** 為了讓你能照常點擊下面的 App，Android 規定蓋在上面的視窗必須半透明，所以譯文底下會隱約看到原文。一直在動的畫面（遊戲、影片）建議用「按住翻譯」。譯文顯示在畫面上時，有些 App 的付款、確認、安裝按鈕會基於安全考量不接受點擊；遇到按鈕點不動，先點一下浮動按鈕「譯」暫停再操作。
- **按住翻譯的暫停畫面** 放開按鈕就會消失；萬一沒有消失，點一下畫面（還是沒反應就連點兩下）即可關閉，最久 3 分鐘也會自動關閉。鎖定螢幕時系統會結束螢幕擷取，螢幕翻譯會跟著停止。
- 本地模型第一次載入需要幾秒；打開 App 的畫面、或開始螢幕翻譯／字幕時，會在背景預先載入（只是下拉快速設定面板不會載入）。如果上次是在載入或使用模型時閃退，下次開啟會先暫停預載，避免一開就又閃退。
- **App 閃退時：** 重新打開會自動跳出「上次 App 意外關閉」的紀錄（也可以在 設定 → 當機紀錄 查看），按「複製」或「分享」傳給開發者。紀錄包含 Java 錯誤堆疊、原生程式當機的 tombstone 摘要、被系統關閉的原因（記憶體不足、ANR），以及當時正在載入或使用哪個模型。
- ROG Phone 9 的預設值：翻譯 6 執行緒、同時翻 4 句、語音 4 執行緒。建議到 **設定 → 一般設定 → 測速** 實測一次（約 1～3 分鐘），再按「套用最快的組合」。開著 X 模式效能最好。
- **影片轉字幕：** 字幕檔會存在影片旁邊；系統不允許時改存到「下載／旅日翻譯字幕」。處理中可以照常用手機，但同時開即時字幕、螢幕翻譯會互相搶運算，兩邊都變慢。純音樂、歌曲的段落語音辨識可能會亂出字。手機太熱會自動暫停、降溫後繼續；電量低於 15% 且沒在充電會停下來；超過 5 分鐘沒有進展會當作卡住而自動停止。這幾種情況都可以按「繼續」從停下的地方接著做。
- Hy-MT3 7B 需要 12 GB 以上記憶體的機型。
- API Key 只存在手機上這個 App 的私有空間，只會送到對應服務商的網址。

## 程式結構

```
├── scripts/fetch-native-deps.sh      下載 llama.cpp 原始碼、sherpa-onnx 函式庫、VAD 模型、OpenCC 字典
├── scripts/subset-fonts.py           把 Noto Serif TC 縮成只含 App 用到的字（改了介面文字後要重跑）
├── .github/workflows/android.yml     測試、建置、簽章、發佈到 Releases
└── app/src/main/
    ├── cpp/                          llama.cpp 的 JNI（llama_jni.cpp：連續批次、共用提示開頭）
    ├── java/com/k2fsa/sherpa/onnx/   sherpa-onnx 官方 Kotlin API（原封不動，必須和 .so 同一版，見該資料夾的 README）
    └── java/tw/jptranslator/
        ├── App.kt                    共用元件（AppGraph）
        ├── core/                     設定、雲端服務商清單、語言、OpenCC、台灣用語對照、常用句
        ├── models/                   模型清單、下載／匯入／刪除、下載服務
        ├── engine/
        │   ├── llm/                  llama.cpp 包裝（單執行緒佇列、多句同時跑、取消、UTF-8 串流、測速）
        │   ├── asr/                  語音辨識（本地 sherpa-onnx + 雲端備援）
        │   ├── audio/                麥克風／播放擷取、VAD 切句管線
        │   ├── translate/            本地／雲端路由、各模型提示詞、輸出清理、多段文字的翻譯佇列（同時翻幾句）、測速
        │   ├── vision/               螢幕翻譯的畫面比對與追蹤（哪些文字要翻、譯文何時該撤掉）、直排文字的閱讀順序與合併
        │   ├── video/                影片轉字幕：解出聲音、切句辨識、斷句、翻譯、寫 .srt、工作清單
        │   ├── cloud/                Claude（官方 SDK）與 OpenAI 相容服務商（文字串流、照片 JSON）
        │   ├── ocr/                  ML Kit 文字辨識
        │   └── tts/                  系統語音合成
        ├── service/                  字幕、螢幕翻譯、影片轉字幕的前景服務與浮動視窗；快速設定面板的方塊
        └── ui/                       Compose 畫面
            ├── theme/                配色（和紙底、藍染、朱色＝進行中）、狀態顏色、字體；Wafu.kt 是和風的紋樣與元件（青海波、題箋、印章、家紋）
            ├── common/               每一頁共用的元件：狀態列、快速切換面板、狀態標示、大按鈕
            └── camera/ screen/ subtitles/ conversation/ settings/ models/   各個分頁
```

### 檢查畫面排版（開發用）

沒有手機也能看畫面長什麼樣子：

```bash
./gradlew :app:testDebugUnitTest -PvisualCheck --tests '*VisualCheck*'
```

會用 Robolectric + Roborazzi 把每個分頁（淺色、深色，含各種狀態）畫成 PNG 放在 `app/build/visual/`。測試程式在 `app/src/visualTest/`，只有加了 `-PvisualCheck` 才會編譯，平常建置與 CI 不會下載這些套件。
