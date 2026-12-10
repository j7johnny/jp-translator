# 推論探測 App（probe）

這不是翻譯 App 的另一個版本，而是**技術探測工具**：在 ROG Phone 9（Snapdragon 8 Elite、Android 16）上
逐項測試各種推論方式能不能用、不能用時的錯誤訊息、能用時的速度，最後把結果匯出成**一個文字檔**。

- applicationId 是 `tw.jptranslator.probe`，可以和正式版（`tw.jptranslator`）同時安裝。
- 是獨立的 Gradle 專案：不修改 `app/`，也不影響正式版的建置、版本號和 CI 發佈流程。
- 不需要 root，不會更動手機的系統設定。

## 測試項目

| # | 項目 | 做法 |
|---|------|------|
| 1 | CPU 指令集、各核心頻率、記憶體 | `getauxval(AT_HWCAP/HWCAP2)` 列出 dotprod、i8mm、bf16、fp16、SVE/SVE2、SME；`/sys/.../cpufreq` 各核心最高／最低／目前頻率；`/proc/meminfo` 與 `ActivityManager`；llama.cpp 各 CPU 版本的分數與實際選用的版本 |
| 2 | OpenCL、Vulkan | 用 dlopen 載入手機內建的 `libOpenCL.so`、`libvulkan.so`，列出平台、裝置、驅動版本、擴充功能；OpenCL 另外實際編譯並執行一個小 kernel 確認結果正確 |
| 3 | llama.cpp CPU 測速 | 專案現有的 llama.cpp（b13044），Q4_0 與 Q4_K_M（同一個轉檔者的 Qwen3 1.7B），執行緒 1～8 × 有無綁定核心，分開記錄「讀入提示」與「生成」每秒幾個 token，每一筆附上當時的溫控狀態與頻率 |
| 3b | 連續 5 分鐘看降頻 | 用第 3 項生成最快的設定連續跑，每一輪記錄速度、各頻率群目前的頻率、溫控狀態、thermal headroom、電池溫度；最後算出第一分鐘和最後一分鐘差多少。排在所有項目最後，避免手機變熱影響其他數字 |
| 4 | llama.cpp OpenCL 後端 | 全部層放到 GPU，Q4_0／Q4_K_M 各測一次，同樣記錄讀入提示與生成速度，並附上 OpenCL 後端初始化的記錄。可在畫面上取消勾選，或建置時用 `-PprobeOpencl=false` 完全不編入 |
| 5 | sherpa-onnx 的 NNAPI／NPU | 先列出 NNAPI 裝置（有沒有硬體加速驅動），再用 provider = cpu、nnapi、xnnpack、qnn 各載入一次 SenseVoice，辨識附帶的日文測試錄音，記錄載入時間、RTF、辨識結果與 sherpa-onnx 的記錄（看有沒有偷偷改用 CPU） |
| 6 | Qualcomm QNN HTP | 載入 `libQnnHtp.so`，依序呼叫 backendCreate → deviceCreate → contextCreate（HTP 在這一步才真的連上 NPU），記錄每一步的結果、錯誤碼與 QNN 自己的記錄。順便測 QNN GPU 後端 |

**每一項都在獨立的子行程（`:worker`）裡跑。** 原生程式崩潰（SIGSEGV、llama.cpp 的 GGML_ASSERT 等）
只會結束那個子行程；主畫面會把系統記錄的結束原因（`ApplicationExitInfo`）與子行程的 logcat 寫進結果檔，
接著跑下一項。每一項也有時間上限，卡住時會被強制結束並記為「逾時」。

### QNN 函式庫從哪裡來

不需要 QNN SDK：Qualcomm 在 Maven Central 發佈了 `com.qualcomm.qti:qnn-runtime`（這裡用 2.53.0），
裡面有 `libQnnHtp.so`、`libQnnHtpV79Stub.so`、`libQnnHtpV79Skel.so` 等執行時需要的檔案。
只打包 8 Elite 用得到的 Hexagon V79 版本。授權是「Qualcomm AI Hub Model License」（見 AAR 裡的 LICENSE.pdf），
所以這個 APK 只建議自己測試用，不要公開散布。不想打包可以用 `-PprobeQnn=false`，結果檔會寫「沒有 QNN 函式庫」。

## 建置

需要 Android SDK（platform 36、build-tools 36.0.0、NDK 28.2.13676358、CMake 3.31.6），和正式版一樣。
在**專案根目錄**執行：

```bash
./probe/scripts/fetch-probe-deps.sh
```

```bash
./gradlew -p probe assembleRelease
```

APK 在 `probe/build/outputs/apk/release/JpTranslatorProbe-release.apk`（用 debug 金鑰簽章，可以直接安裝）。
推送到 GitHub 後，`.github/workflows/probe.yml` 也會自動建置，APK 在 Actions 頁面的 Artifacts。

建置選項：

- `-PprobeOpencl=false`：不編 llama.cpp 的 OpenCL 後端
- `-PprobeQnn=false`：不打包 QNN 執行函式庫

## 使用

1. 安裝後開啟「推論探測」，勾選要測的項目（預設全選），按「開始」。
2. 第一次會下載約 2.4 GB 的模型（Qwen3 1.7B 的 Q4_0、Q4_K_M 各約 1 GB，SenseVoice 約 240 MB），建議用 Wi-Fi。
   下載可以續傳，下載完會核對 SHA-256。也可以自己用 adb 把同名檔案放進
   `/sdcard/Android/data/tw.jptranslator.probe/files/models/`。
3. 全部跑完約 20～40 分鐘（不含下載）。測試時請留在這個畫面（螢幕會保持開啟）並接上電源。
4. 完成後按「分享結果檔」或「另存結果檔」，把 `probe-result-日期-時間.txt` 傳回來。
   檔案也留在 `/sdcard/Android/data/tw.jptranslator.probe/files/results/`。

## 已知的限制

- 測速用 Qwen3 1.7B，而不是正式版預設的 Hy-MT3 1.8B：Hy-MT3 官方只有 Q4_K_M，沒有同一來源的 Q4_0，
  兩種量化格式的比較就不公平。兩者大小、架構相近，速度可以互相參考。
- QNN 只測到「能不能載入並建立 context」，沒有實際跑模型（那需要針對 8 Elite 預先編譯好的 QNN 模型）。
- sherpa-onnx 的 `qnn` provider 需要另外編譯的 sherpa-onnx 與 QNN 專用模型；用正式版這份函式庫大概會失敗或改用 CPU，
  結果檔會照實記錄。
- NNAPI 從 Android 15 起已被 Google 標為淘汰，結果僅供參考。
