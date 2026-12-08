# 旅日翻譯 Android 版（ROG Phone 9 專用）

日文 ↔ 台灣繁體中文即時翻譯，**本地模型優先、Claude 雲端備援**。
只針對 ASUS ROG Phone 9（Snapdragon 8 Elite、Android 15、arm64）建置與調校。

和 PWA 版（專案根目錄）的差別：原生 App 才能 **擷取其他 App 播放的聲音做字幕**、**浮在其他 App 上面顯示字幕**，也能在手機上 **跑本地 AI 模型**，沒有網路也能用。

## 功能

| 分頁 | 用途 |
|---|---|
| **對話** | 按「說中文」說一句話，說完自動翻成日文並念出來；請對方按「日本語で話す」說日文，翻成中文。中間的按鈕是 **自動對話**：雙方輪流說，自動判斷語言。也能打字、用常用句（離線）。譯文可放大、翻轉 180° 給對面的人看。 |
| **相機** | **即時模式**：鏡頭對著招牌、菜單，譯文直接蓋在原文位置上（完全離線）。**按快門**：完整辨識整張照片並列出每一項。**雲端精翻**：把照片送給 Claude，一次完成辨識、翻譯、讀音、菜色說明。也能從相簿選照片。 |
| **字幕** | 播放 YouTube、TVer、Podcast 等日文影音時，畫面上浮出中文字幕（可拖曳、點一下切換顯示原文）。也可改用 **麥克風**，聽車站廣播、電視、導覽。 |
| **模型** | 下載、切換、刪除本地模型；匯入自己的 GGUF。 |
| **設定** | 翻譯模式（只用本地／本地優先／雲端優先／只用雲端）、Claude API Key 與模型、雲端語音辨識、執行緒數、語音。 |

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
                 OpenAI 相容 ASR（選用）              Claude API（Opus 5.5 / Sonnet 5.5 / Haiku 5.5）

相機預覽 ──► ML Kit 文字辨識（離線，日文/中文）──► 翻譯（同上，結果快取）
照片 ──► Claude 視覺（雲端精翻：結構化 JSON，含位置、讀音、說明）
```

| 元件 | 技術 | 授權 |
|---|---|---|
| 本地翻譯 | [llama.cpp](https://github.com/ggml-org/llama.cpp) b13044，CPU 後端在執行時自動選擇最適合的 ARM 指令集（armv8.0～armv9.2，8 Elite 會用 i8mm/dotprod） | MIT |
| 本地語音辨識、VAD | [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.3 + ONNX Runtime、Silero VAD | Apache-2.0 / MIT |
| 文字辨識 | Google ML Kit Text Recognition v2（日文、中文模型內建在 APK） | ML Kit 條款 |
| 簡轉繁 | [OpenCC](https://github.com/BYVoid/OpenCC) 字典（s2twp），Kotlin 實作 | Apache-2.0 |
| 雲端備援 | [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java)（串流、structured outputs） | MIT |
| 介面 | Kotlin、Jetpack Compose、CameraX | Apache-2.0 |

### 可選的本地模型

**翻譯（GGUF，Q4_K_M）**

| 模型 | 大小 | 說明 |
|---|---|---|
| **HY-MT1.5 1.8B** ⭐ | 1.1 GB | 騰訊翻譯專用模型，中日雙向都準、最快，預設推薦 |
| TranslateGemma 4B | 2.5 GB | Google 的翻譯專用 Gemma 3，用詞最自然，速度約 1.8B 的一半 |
| Qwen3.5 4B | 2.7 GB | 通用模型，會參考前幾句對話；日翻中好，中翻日偶爾漏譯 |
| HY-MT1.5 7B | 4.6 GB | 品質最好（過敏、乘車等句子都翻得精準），但速度約 1.8B 的 3～4 倍慢，適合不趕時間的菜單、說明文字 |
| 自訂 GGUF | — | 從檔案匯入，可選提示格式（一般聊天／HY-MT／TranslateGemma） |

**語音辨識（sherpa-onnx，int8）**

| 模型 | 大小 | 語言 | 說明 |
|---|---|---|---|
| **SenseVoice Small** ⭐ | 239 MB | 中、日（自動判斷） | 最快，自動對話模式需要它或 Qwen3-ASR |
| Qwen3-ASR 0.6B | 987 MB | 中、日 | 準確度較高、較慢 |
| ReazonSpeech k2 v2 | 169 MB | 日 | 日本電視節目語音訓練，字幕最準 |
| Moonshine Base ja | 141 MB | 日 | 最小最省電 |

日文、中文可以各自指定不同的辨識模型（例如日文用 ReazonSpeech、中文用 SenseVoice）。

### 實測紀錄（電腦 x86 CPU 4 執行緒，與 App 相同的 JNI、提示詞與後處理）

在手機上實測之前，先在電腦上用同一份 `llama_jni.cpp`、`Prompts`、`TaiwanTerms`、`OpenCC` 跑過整個翻譯流程，以及用 sherpa-onnx 2.0.3 跑過語音辨識。過程中發現並修正的問題：

- **本地模型看不懂台灣用語**：HY-MT 會把「便利商店」翻成「便利な店舗」，日翻中也會輸出「便利店」「早上好」。現在中翻日前先把台灣用語換成大陸說法、日翻中後再換回台灣說法（`core/TaiwanTerms.kt`），兩個方向都正確了。
- **SenseVoice 改用 2024-07-17 原版**：2025-09-09 版是粵語加強版，日文、國語都被判成粵語，就算指定語言也辨識錯誤。
- **拿掉 Qwen3.5 2B**：中翻日會把「請不要加花生」翻成相反的意思，過敏這類句子翻反太危險。
- **emoji 與罕用字**：JNI 改用 UTF-8 位元組傳遞，避免 Java 的 Modified UTF-8 把 🍣 之類的字弄壞。

| 項目 | 結果 |
|---|---|
| HY-MT1.5 1.8B | 載入 0.6 秒，一句 1.2～2.5 秒（手機 8 Elite 預期更快），中日雙向正確 |
| TranslateGemma 4B | 品質最好，速度約 1.8B 的一半 |
| Qwen3.5 4B | 日翻中好；中翻日「花生」有時沒翻出來 |
| HY-MT1.5 7B | 載入 9 秒，一句 3.5～9 秒；所有測試句都正確（「請不要加花生」→「ピーナッツを加えないでください」） |
| 對話上下文、KV 快取重用、取消後再翻 | 正常 |
| Qwen3-ASR、ReazonSpeech、Moonshine、SenseVoice（2024 版） | 日文、中文音檔辨識正確；Qwen3-ASR 中文直接輸出正體 |
| Silero VAD（字幕參數） | 連續語音正確切句 |

## 安裝

### 方法一：下載建置好的 APK
到 GitHub Actions 的「Build Android APK」執行結果下載 `jp-translator-android`，解壓後把 `app-release.apk` 傳到手機安裝（需要允許「安裝未知來源的應用程式」）。

### 方法二：自己編譯
需要 JDK 17 以上、Android SDK（platform 36、build-tools 36）、NDK 28.2.13676358、CMake 3.31.6。

```bash
cd android
```

```bash
./scripts/fetch-native-deps.sh
```

```bash
./gradlew :app:assembleRelease
```

APK 在 `app/build/outputs/apk/release/`。沒有設定 `keystore.properties` 時會用 debug 金鑰簽章（可以直接安裝）。

> 發行版預設不啟用 R8 縮減，因為 Anthropic SDK 依賴 Jackson 與 Kotlin 反射，縮減後只有在實機上才會發現問題。想試縮減可以加 `-PenableR8=true`（規則在 `app/proguard-rules.pro`）。

## 第一次使用

1. 打開 App → **模型** 分頁，下載 **SenseVoice Small**（語音）和 **HY-MT1.5 1.8B**（翻譯），共約 1.4 GB；常看日文影片的話再加 **ReazonSpeech**（169 MB），建議連 Wi-Fi。下載可以在背景進行、中斷後會續傳。
2. （選用）**設定** → 貼上 Claude API Key，按「測試連線」。沒有網路、或本地翻譯失敗時會自動改用 Claude；相機的「雲端精翻」也需要它。
3. 系統設定 → 文字轉語音 → 確認 Google 語音服務已下載 **日文** 和 **中文（台灣）** 語音資料（離線朗讀用）。
4. 字幕功能第一次使用時需要允許：麥克風、通知、「顯示在其他應用程式上層」、螢幕錄製（只錄聲音，不錄畫面）。

## 注意事項

- **有些 App 禁止擷取聲音**（例如 Netflix 等有版權保護的串流），字幕會收不到聲音，這時改用「麥克風」來源。
- 本地模型第一次載入需要幾秒；App 啟動時會在背景預先載入。
- ROG Phone 9 建議設定：翻譯 6 執行緒、語音 4 執行緒（預設值）。開著 X 模式效能最好。
- API Key 只存在手機上這個 App 的私有空間，只會送到對應的服務（Claude 金鑰只送到 Anthropic）。
- 雲端語音辨識（選用）支援任何相容 OpenAI `/audio/transcriptions` 的服務。

## 程式結構

```
android/
├── scripts/fetch-native-deps.sh      下載 llama.cpp 原始碼、sherpa-onnx 函式庫、VAD 模型、OpenCC 字典
└── app/src/main/
    ├── cpp/                          llama.cpp 的 JNI（llama_jni.cpp）
    ├── java/com/k2fsa/sherpa/onnx/   sherpa-onnx 官方 Kotlin API（原封不動）
    └── java/tw/jptranslator/
        ├── App.kt                    共用元件（AppGraph）
        ├── core/                     設定、語言、OpenCC、台灣用語對照、常用句
        ├── models/                   模型清單、下載／匯入／刪除、下載服務
        ├── engine/
        │   ├── llm/                  llama.cpp 包裝（單執行緒佇列、取消、UTF-8 串流）
        │   ├── asr/                  語音辨識（本地 sherpa-onnx + 雲端備援）
        │   ├── audio/                麥克風／播放擷取、VAD 切句管線
        │   ├── translate/            本地／雲端路由、提示詞、輸出清理
        │   ├── cloud/                Claude API（文字串流、照片 structured output）
        │   ├── ocr/                  ML Kit 文字辨識
        │   └── tts/                  系統語音合成
        ├── service/                  字幕前景服務與浮動視窗
        └── ui/                       Compose 畫面（對話、相機、字幕、模型、設定）
```
