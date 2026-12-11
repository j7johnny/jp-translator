# 推論探測 App（probe）

這不是翻譯 App 的另一個版本，而是**技術探測工具**：在 ROG Phone 9（Snapdragon 8 Elite、Android 16）上
逐項測試各種推論方式能不能用、不能用時的錯誤訊息、能用時的速度，最後把結果匯出成**一個文字檔**。

- applicationId 是 `tw.jptranslator.probe`，可以和正式版（`tw.jptranslator`）同時安裝。
- 是獨立的 Gradle 專案：不修改 `app/`，也不影響正式版的建置、版本號和 CI 發佈流程。
- 不需要 root，不會更動手機的系統設定。

## 0.9.0：正式版的翻譯模型在手機上的實際速度，和其他翻譯方式比較

正式版 README 寫「還沒有在 ROG Phone 9 實機上測過」，模型清單上的速度都是電腦（x86、4 執行緒）量的。這一版直接在手機上量：

- `tr-cpu-*`：正式版的翻譯模型（Hy-MT3 1.8B、PLaMo 3 Translate 0.8B／2B、Index-Translate 2B，同一個 GGUF 檔）＋正式版的提示格式
  （`TranslateSet.kt` 照搬 `Prompts.kt`）＋16 句旅遊對話（日翻中 10、中翻日 6，依正式版 README 的說明重建），
  用探測 App 自己的 llama.cpp（和正式版同一版 b13044、同樣的 `common_tokenize`／`common_sampler`、遇到空一行就停）一句一句翻，
  寫出每句幾秒、首字幾秒、譯文，以及和正式版說明一樣格式的「一句中位數（最短～最長）」。一律 greedy。
- `tr-npu-*`：同樣的模型、提示、句子，改用 GenieX 內附的 llama.cpp 跑在 NPU；譯文應該和 CPU 一樣，不一樣代表 NPU 的數值有差，
  載入失敗代表 GenieX 的 llama.cpp 不認得這個架構（hunyuan-dense、plamo3、qwen35）。
- 同一組句子也在 `tr-qairt-*`（AI Hub 的 Qwen3，正式版一般聊天模型的系統提示）、Gemini Nano（`mlkit-prompt` 後半段）、
  經典版 ML Kit 翻譯（`tr-mlkit`）、Android 系統的裝置上翻譯（`tr-android`，Pixel 即時翻譯那一套）上跑。
- 耗電：每一項寫平均耗電（電池電流×電壓，只在沒充電時有意義），開頭先量閒置 20 秒當基準；連續測試每一行也有。
- 字幕模擬 `sub-*`：每 3 秒翻一句日文、連續 5 分鐘（Hy-MT3 CPU、Hy-MT3 NPU、QAIRT Qwen3），每分鐘寫延遲、來不及的句數、耗電、溫度，
  對照 NPU 連續滿載 10 分鐘的降速，看實際使用節奏會不會熱。
- QAIRT 連續測試改成 10 分鐘（v5：3 分鐘完全不降速）。
- 電腦上驗證過（`probe/host-test/gen_test.cpp` 用同一份 `gen.h`，提示用 `TranslateSet.kt` 實際產生的字串）：
  PLaMo 0.8B、Hy-MT3 1.8B、Index-Translate 2B 的譯文和正式版說明裡寫的一樣（「定休日→定期休息日」「退稅→税控除」「3 號軌道」）。
- 0.8.1：CI 改用 repo secrets 裡正式版的金鑰簽章，之後的探測 App 可以直接覆蓋安裝（模型、設定保留）。

## 0.8.0：手機內建的 AI 能不能從 App 調用

- `vendor-ai`：列出 ASUS／Google／Qualcomm 等 AI 相關 App（名稱、版本、對外開放的服務／提供者／畫面與所需權限、
  安裝檔裡像模型的檔案與大小）。只讀，不複製任何檔案。ROG Phone 9 與 Zenfone 12 Ultra 都可以跑來比對。
- `android-asr`：Android 平台 SpeechRecognizer（一般版與「只在手機上」版），用 API 33 的 `EXTRA_AUDIO_SOURCE` 把測試錄音餵進去，
  順便查日文模型是否已安裝（沒有就要求下載）。需要麥克風權限（只餵錄音檔，不錄音）。
- `mlkit-asr`：ML Kit GenAI 語音辨識（1.0.0-beta1）基本模式與進階模式（Gemini Nano；官方支援清單有 SM8750），ONE_SHOT 三次＋即時串流一次。
- `mlkit-speech-translate`：ML Kit GenAI 語音翻譯（1.0.0-alpha1）日語語音 → zh-TW／zh-Hant-TW／zh-CN／en-US。
- `mlkit-prompt`：ML Kit Prompt API（AICore 的 Gemini Nano）用同一段日文做翻譯，量首字時間與速度。
- 選項 `systemAi`。ML Kit 第一次可能要下載 Google 的模型（由系統的 AICore／語音服務下載，不是這個 App）。

## 0.7.0：SenseVoice 在 NPU 上輸出空白的修正版

v5 查到原因：SenseVoice 匯出的 LayerNorm 拆成 ReduceMean／Sub／Pow／Sqrt／Div，142 處有 137 處的 Pow 輸出超過 fp16 上限
（最大 1.9×10⁹ ＞ 65504），QNN HTP 用 fp16 算就整個溢位，輸出變空白（「fp32 精度」選項在 HTP 上沒有效果，兩次結果完全相同）。
`../probe-models/sensevoice_fix.py` 產生兩種修正版（CI 發佈在 `probe-models` Release，App 自動下載，各約 900 MB）：

- `-ln`：每一處融合成 `LayerNormalization`（opset 17），交給 QNN 自己的 LayerNorm 實作。
- `-scaled`：Pow 之前先除以每一層的 2 的次方 k（用五段測試錄音校正，縮到 |x| ≤ 4），eps 也除以 k²，數學上等價。

兩者在電腦 CPU 上和原模型每一幀選到的字都相同（124/124）。新項目：`asr-ln-cpu／htp／gpu`、`asr-scaled-cpu／htp／gpu`。
另外設定頁新增「測試環境備註」（拆殼、風扇、接電源等），寫進結果檔、貼到 GitHub。

## 0.6.0：遠端試跑與查詢（接近接著 adb 的用法）

- `/probe try <代號> 參數=值 …`：用指定參數跑一次某一項（例如 `cfgThreads=5,6 cfgPin=1,1`）；測試中會在下一項之前插隊，
  閒置時（App 開在螢幕上、允許遠端開始）就只跑這一項。`/probe run <代號…>` 閒置時只跑這幾項。
  試跑、重跑的結果一律當重要事件回報（即時通知開著時會叫醒 Claude）。
- `/probe info freq|thermal|mem|cpu|process|models|logcat [行數]|last|part <代號>`：只讀的狀態查詢，
  `last`／`part` 讀手機上最新結果檔的摘要或某一項。不能執行任意指令。
- 0.5.1：測試中改成獨立畫面，停止、縮到背景固定在上方。

## 第五版（probe-0.5.0）

測試內容同第四版（v4 還沒在手機上跑過），加上讓長時間測試比較好用的功能：

- **進度與預估剩餘時間**：開始前先「試跑」一次流程（不執行）列出全部項目，依 v3 實測的速度估每一項的時間；
  主畫面、子行程畫面、通知列都顯示「第 n/N 項、預估還要約 X 分鐘（約幾點完成）」。
- **縮到背景**：NPU、語音辨識、QNN、下載這類可以在背景跑的項目，畫面上有「縮到背景」按鈕（預設仍在前景跑）。
  按下後之後能在背景跑的項目都改成子行程服務的方式跑；遇到需要前景的項目（CPU 測速、連續 CPU 測試）會發通知請使用者回來，
  最多等 60 分鐘。回到 App 就恢復前景。另外新增 `npu-Q4_0-svc`：同一個 NPU 測試改用服務方式跑，對照背景會不會變慢。
- **快速模式**：每組 1 次、CPU 掃描只測 4／5／6／8 執行緒 × 綁定與否、不測 Q4_K_M CPU、連續測試 1 分鐘（NPU 3 分鐘）、不測 ADPF。
- **GitHub 通道**（設定權杖後）：每一項做完把狀態、速度數字、錯誤摘要貼到結果 issue（#1）；
  「即時通知 Claude」開著時，重要事件（失敗、閃退、逾時、有「!!」警告、等使用者回到 App、跑完）另外貼到草稿 PR（#2），
  會叫醒有訂閱這個 PR 的 Claude 對話。每一項開始前重讀 `probe-plan/plan.json`（測試計畫，見 `../probe-plan/README.md`）。
  每 30 秒讀 issue／PR 的新留言，接受 repo 擁有者帳號、以 `/probe` 開頭的指令（status、stop、skip、pause、resume、reload、rerun、live、start）。
  repo 是公開的：只貼項目、數字、錯誤摘要，路徑只留檔名；權杖只存在手機（SharedPreferences）。網路錯誤不影響測試。
- 每一項有固定代號（結果檔裡每一段開頭會寫），測試計畫與指令都用代號指定。

## 第四版（probe-0.4.0）

第三版結果：NPU 跑 Qwen3 4B 可用（讀入提示約 900 t/s、生成 18.5 t/s，和 KleidiAI CPU 的 21.8 t/s 相近）；
SenseVoice 在 QNN GPU 上 0.18 秒且結果正確，在 HTP 上 0.05 秒但輸出是空的。第四版修正：

| 修正 | 內容 |
|---|---|
| CPU 不綁定的設定掉到 0.1 t/s、整項逾時 | 綁定（strict）時 ggml 也會把呼叫的執行緒綁在一顆核心（和調高優先權），之後不還原；下一組新建的執行緒繼承這個綁定，全部擠在同一顆核心。每一組開始前先還原。v3 綁定的那些數字仍然有效 |
| AI Hub 模型（QAIRT）仍然建立失敗 | `ModelConfig()` 的預設其實是 `n_ctx=2048`、`n_gpu_layers=-1`，qairt 外掛只要不是 0 就拒絕。改成明確給 0 |
| SenseVoice HTP 輸出空白 | 加 fp32 精度的版本；印出輸出裡 NaN／無限大的數量，並用 CPU 跑同一個模型對答案；把編好的圖存起來（v3 編譯花了 206 秒），記錄第二次載入要多久 |
| 連續測試 | v3 跑到後面手機已經很熱（充電中，電池 44～55°C，溫控「嚴重」）。每一項連續測試前先等電池降到 38°C 以下（最多 10 分鐘） |
| ELYZA-JP-8B | AI Hub 因授權限制沒有提供預編譯檔，拿掉 |

## 第三版（probe-0.3.0）

第二版的結論：NPU（GenieX 的 llama.cpp Hexagon 後端）讀入提示約是 CPU 的 10 倍、生成和 CPU 差不多且最穩定；
CPU 最快的是 KleidiAI 版；GPU（OpenCL／Vulkan）生成只有 CPU 的一半以下。第三版修掉第二版的三個失敗、
重測受低電量影響的連續測試，並試更大的模型。v2 已有結論的項目（核心診斷、GPU）預設不勾，需要時可以勾回來。

| 修正／新增 | 內容 |
|---|---|
| CPU Q4_0 掃描閃退 | 換下來的 threadpool 被馬上釋放，但 CPU 後端還記著它，下一組設定換新的時會先對舊的加鎖（`pthread_mutex_lock called on a destroyed mutex`）。改成等下一次計算後再釋放 |
| AI Hub 模型（QAIRT）建立失敗 | qairt 外掛不收 `n_ctx`、`n_gpu_layers`（「Parameter not supported by this plugin」）。改成只給執行緒數；仍失敗就全部用預設值，再試給模型資料夾 |
| SenseVoice 在 QNN NPU 上失敗 | 模型用 `x_length` 算遮罩，形狀推不出來（error 6001）。在手機上直接改寫 ONNX 檔，把 `x_length`、`language`、`text_norm` 改成常數（`OnnxStatic.kt`），整張圖形狀固定。已在電腦上驗證：輸出和原模型相同（最大差 4e-5），推不出形狀的張量從 77 個變 0 個。實際使用要把語音補到固定長度 |
| 大一號的模型 | Qwen3 4B Q4_0 GGUF（2.2 GB）跑 GenieX NPU 與 KleidiAI CPU；AI Hub 的 Qwen3-1.7B、Qwen3-4B；可選日文專用 Llama-v3-ELYZA-JP-8B（約 5 GB，預設不勾） |
| KleidiAI | 也掃綁定核心與高優先權 |
| 連續測試 | CPU 一般版、KleidiAI 版，各有無 ADPF 效能提示；NPU 預設連續 10 分鐘 |
| 電源記錄 | 每一項開始時記錄電量、是否充電、是否省電模式；摘要裡標出「省電模式開著／沒有接電源／電量低於 20%」 |
| 判斷畫面在不在最上層 | 改用「看得到」（onStart／onStop）判斷：低電量提示這類對話框蓋上來不再被當成切走。真的被切走時先等使用者回來（最多 5 分鐘）；子行程畫面在測試途中被切走也會標出來 |
| 記錄過濾 | 去掉每次都出現的雜訊（`llama_graph_n_input_tensors`、`CPU_Mapped`、ADPF、華碩設定例外等），連續重複的記錄合成一行 |

## 第二版（probe-0.2.0）新增了什麼

第一版的結果顯示：CPU 最快的 2 顆核心（4.32 GHz）在測試時一直停在 1 GHz、7～8 條執行緒時速度崩潰、
綁定核心沒有效果、連續跑 2.5 分鐘後頻率被壓低（溫控狀態仍是「正常」）。第二版針對這些，
並把能在這支手機上試的推論方式都做進來：

| # | 項目 | 做法 |
|---|------|------|
| A | 核心使用權診斷 | 在三個位置各測一次：主行程（畫面在最上層）、子行程（被綁定的服務，第一版的位置）、子行程（它自己的畫面在最上層）。列出行程重要性、`Cpus_allowed_list`、cgroup、cpuset、uclamp；每顆核心各自綁定忙迴圈，記錄綁不綁得上、實際跑在哪顆、速度和頻率；再不綁定同時跑 8 條，看排程器把執行緒放在哪 |
| 3 | llama.cpp CPU | Q4_0：執行緒 1～8 × poll（ggml 預設 50／0 = 不忙等）× 綁定（綁在最快的 n 顆）＋高優先權；Q4_K_M：4／6／8 條 × poll；再用第一版的位置（子行程服務）跑一組對照 |
| 3c | KleidiAI | 同一份 llama.cpp 另外編一份開啟 `GGML_CPU_KLEIDIAI` 的 CPU 後端（Arm 的 i8mm／dotprod 最佳化矩陣運算），Q4_0 4／6／8 條 |
| 4 | GPU | llama.cpp 的 OpenCL 後端與 **Vulkan 後端**（新），Q4_0／Q4_K_M |
| E | GenieX（Qualcomm）llama.cpp | Maven 上的 `com.qualcomm.qti:geniex-android` 內附預編譯的 llama.cpp，含 **Hexagon NPU 後端**（`libggml-hexagon.so`、`libggml-htp-v79.so`）。同一個 Qwen3 1.7B GGUF 分別跑 NPU（Q4_0、Q4_0＋high_performance、Q4_K_M）、GPU、CPU，並輸出一段日翻中的結果確認算得對 |
| E2 | GenieX＋AI Hub | 列出 Qualcomm AI Hub 上給這顆晶片預先編好的 LLM，挑一個小的下載（約 1～2 GB），用 QAIRT 執行環境跑在 NPU 上 |
| 5 | SenseVoice | sherpa-onnx（CPU，基準）；再直接用 **ONNX Runtime（QNN 版）** 跑同一個模型：int8 CPU、fp32 CPU、XNNPACK、NNAPI、**QNN NPU（HTP，fp16）**、QNN GPU。前處理（fbank → LFR → CMVN）和 CTC 解碼自己做，輸出辨識結果比對 |
| 6 | QNN 載入測試 | 同第一版：HTP 與 GPU 後端能不能建立 context |
| S | 連續測試（各 N 分鐘，中間休息讓手機降溫） | CPU 最快設定；CPU＋**ADPF 效能提示**（PerformanceHintManager，把 ggml 的執行緒交給系統調度）；CPU＋**持續效能模式**（`Window.setSustainedPerformanceMode`，手機有支援才跑）；GenieX NPU；GenieX AI Hub 模型（NPU） |

第一版的項目（CPU 指令集、OpenCL／Vulkan 資訊、NNAPI 裝置）照舊保留。

### 執行位置：子行程的畫面放到最上層

Android 依「行程在做什麼」決定它能用哪些核心（cpuset）和排程優先權：顯示最上層畫面的行程在 `top-app` 群組，
只是被綁定的服務常常在 `foreground` 之類的群組，不一定能用到最快的核心。第二版預設讓測試用的子行程
開一個自己的畫面（「測試進行中」）蓋在主畫面上，這樣子行程就是 top-app；主行程同時開一個前景服務
（通知列會出現「推論探測進行中」），避免被系統凍結。這只是一般 App 的行為，不改任何系統設定。

- 子行程的畫面出現、消失是正常的（每一項開始和結束各一次）。
- 測試時主畫面被蓋住，要停止請按子行程畫面上的「停止全部測試」。
- 可以取消勾選「測試時把子行程的畫面放到最上層」，改回第一版的方式。

**每一項仍然都在獨立的子行程（`:worker`）裡跑。** 原生程式崩潰（SIGSEGV、llama.cpp 的 GGML_ASSERT、
GenieX／ONNX Runtime 的錯誤）只會結束那個子行程；主行程會把系統記錄的結束原因（`ApplicationExitInfo`）
與子行程的 logcat 寫進結果檔，接著跑下一項。每一項也有時間上限，卡住時會被強制結束並記為「逾時」。

### 函式庫從哪裡來（都不需要 SDK 或帳號）

| 元件 | 來源 | 備註 |
|------|------|------|
| llama.cpp b13044（CPU 各版本、OpenCL、Vulkan、KleidiAI） | 專案 vendored 的原始碼，自己編 | 為了和 GenieX 內建的 `libllama.so`、`libggml*.so` 共存，全部改名為 `libpllama.so`、`libpggml-*.so`（見 `src/main/cpp/probe_rename.cmake`） |
| GenieX 0.12.0 | Maven Central `com.qualcomm.qti:geniex-android` | BSD-3-Clause＋Qualcomm 使用條款；內附 QNN 2.51 的 HTP 函式庫，這版的 QNN 測試、ONNX Runtime 的 QNN 都用這一份 |
| QNN GPU 後端 | Maven Central `com.qualcomm.qti:qnn-runtime` 2.53.0 | 只取 `libQnnGpu.so`（GenieX 沒有附） |
| ONNX Runtime 1.29.0（QNN 版） | Maven Central `com.microsoft.onnxruntime:onnxruntime-android-qnn` | 取代 sherpa-onnx 自帶的 ONNX Runtime 1.28.2（兩者檔名相同只能留一份）。sherpa-onnx 的函式庫要求符號版本 `VERS_1.28.2`，建置時把它改寫成 `VERS_1.29.0`（見 `build.gradle.kts` 的 `patchVerneed`）；第 5 項的 sherpa 基準測試會顯示這樣是否正常 |

只打包 8 Elite 用得到的 Hexagon V79 版本。Qualcomm 的元件有自己的授權條款，這個 APK 只建議自己測試用，不要公開散布。

## 建置

需要 Android SDK（platform 36、build-tools 36.0.0、NDK 28.2.13676358、CMake 3.31.6），和正式版一樣；
另外需要主機上的 C++ 編譯器（gcc／clang，編 Vulkan 著色器產生器用）。在**專案根目錄**執行：

```bash
./probe/scripts/fetch-probe-deps.sh
```

```bash
./gradlew -p probe assembleRelease
```

APK 在 `probe/build/outputs/apk/release/JpTranslatorProbe-release.apk`（約 100 MB，用 debug 金鑰簽章，可以直接安裝）。
推送到 GitHub 後，`.github/workflows/probe.yml` 也會自動建置，APK 在 Actions 頁面的 Artifacts。

建置選項（預設全部開啟）：

- `-PprobeOpencl=false`：不編 llama.cpp 的 OpenCL 後端
- `-PprobeVulkan=false`：不編 llama.cpp 的 Vulkan 後端（編著色器要比較久）
- `-PprobeKleidiai=false`：不另外編 KleidiAI 版的 CPU 後端（建置時會從 GitHub 下載 KleidiAI 原始碼）
- `-PprobeGeniex=false`：不打包 GenieX
- `-PprobeOrtQnn=false`：不打包 ONNX Runtime（QNN 版），sherpa-onnx 改回用自帶的 ONNX Runtime
- `-PprobeQnn=false`：不打包任何 QNN 函式庫（GenieX、ONNX Runtime QNN 版也一起關掉）

## 使用

1. 安裝後開啟「推論探測」，勾選要測的項目（第三版預設只勾還沒有答案的項目），按「開始」。
2. 第一次會下載模型（建議用 Wi-Fi）：Qwen3 1.7B 的 Q4_0、Q4_K_M 各約 1 GB，SenseVoice int8 約 240 MB、fp32 約 900 MB，
   AI Hub 的模型約 1～3 GB 一個（GenieX 自己下載）；第三版另外要 Qwen3 4B Q4_0（2.2 GB）。已經下載過的檔案不會重新下載。
   下載可以續傳，下載完會核對 SHA-256。也可以自己用 adb 把同名檔案放進
   `/sdcard/Android/data/tw.jptranslator.probe/files/models/`。
3. 全部跑完約 1.5～2 小時（不含下載；CPU 連續測試每種 3 分鐘、NPU 10 分鐘，中間休息 2 分鐘）。
   請全程接上電源、不要切換 App 或鎖螢幕（不小心切走時回到 App，測試會自己繼續）。
4. 完成後按「分享結果檔」或「另存結果檔」，把 `probe-result-日期-時間.txt` 傳回來。
   檔案也留在 `/sdcard/Android/data/tw.jptranslator.probe/files/results/`。

## 已知的限制

- 測速用 Qwen3 1.7B，而不是正式版預設的 Hy-MT3 1.8B：Hy-MT3 官方只有 Q4_K_M，沒有同一來源的 Q4_0，
  兩種量化格式的比較就不公平。兩者大小、架構相近，速度可以互相參考。
- llama.cpp 的 Hexagon（NPU）後端要 Hexagon SDK 才能自己編，這裡改用 GenieX 內附的預編譯版本（版本和 b13044 不同）。
- GenieX 的數字是它自己回報的（prefill／decode 速度），算法和 llama.cpp 測速不完全一樣；提示長度也不同（約 150 tokens）。
- ONNX Runtime 的 QNN NPU 第一次建立 session 要在手機上編譯整個圖，會比較久；不支援的運算會自動退回 CPU，
  結果檔附上的 logcat 會寫有多少節點真的跑在 NPU 上。
- 持續效能模式、ADPF 是否有效完全看廠商實作，這裡只照實記錄數字。
- NNAPI 從 Android 15 起已被 Google 標為淘汰，結果僅供參考。
